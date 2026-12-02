package app.zorik.player.data.epg

import android.content.Context
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.core.net.AppHttp
import app.zorik.player.core.security.Fingerprint
import app.zorik.player.epg.DecodedEpgSnapshot
import app.zorik.player.epg.EpgData
import app.zorik.player.epg.EpgDocumentPipeline
import app.zorik.player.log.AppLog
import java.io.InputStream
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import app.zorik.player.data.cache.CachePaths
import app.zorik.player.data.cache.CacheSizeUtils

sealed interface EpgOutcome {
    data class Loaded(val data: EpgData) : EpgOutcome
    data object SizeLimitExceeded : EpgOutcome
    data class HttpError(val code: Int) : EpgOutcome
    /** @param cause an exception class name, never a message - see [EpgDownloadResult.ReadError]. */
    data class ReadError(val cause: String?) : EpgOutcome
}

/**
 * A guide read back from disk, with the day it was written.
 *
 * The timestamp is the point: it was already in every snapshot's header and nothing read it, which
 * is how the cached guide came to have no expiry at all. See [EpgRefreshPolicy].
 */
data class RestoredEpg(val outcome: EpgOutcome, val savedAtMillis: Long)

private const val TAG = "EpgRepository"

class EpgRepository(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = AppDispatchers.io,
    httpClient: OkHttpClient = AppHttp.client(connectTimeoutSeconds = 15, readTimeoutSeconds = 60),
) {

    private val appContext = context.applicationContext
    private val downloader = EpgDownloader(httpClient, appContext.filesDir, ioDispatcher)
    private val snapshotStore = EpgSnapshotStore(appContext, ioDispatcher)
    private val snapshotMutations = EpgSnapshotMutationCoordinator()

    /** Loads only a user-configured or user-playlist-provided guide. */
    suspend fun loadFromUrl(url: String): EpgOutcome = load(url)

    @Suppress("TooGenericExceptionCaught")
    private suspend fun load(url: String): EpgOutcome {
        // Captured before download/parse. A source selected later retires this writer even if its
        // AtomicFile encode is already in non-cancellable IO by the time the coroutine is cancelled.
        val snapshotLease = snapshotMutations.begin()
        return when (val result = downloader.download(url)) {
            is EpgDownloadResult.Success -> {
                try {
                    val data = withEpgCpuCancellable { checkCancellation ->
                        result.documentFile.inputStream().use {
                            parseDocument(it, checkCancellation)
                        }
                    }
                    persist(snapshotLease, Fingerprint.of(url), data)
                    EpgOutcome.Loaded(data)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    // HTTP success does not imply a valid XML/gzip document. Retain the previous
                    // guide and expose a recoverable failure instead of escaping viewModelScope.
                    EpgOutcome.ReadError(error.javaClass.simpleName)
                } finally {
                    result.documentFile.delete()
                }
            }
            EpgDownloadResult.SizeLimitExceeded -> EpgOutcome.SizeLimitExceeded
            is EpgDownloadResult.HttpError -> EpgOutcome.HttpError(result.code)
            is EpgDownloadResult.ReadError -> EpgOutcome.ReadError(result.cause)
        }
    }

    /**
     * Reclaims temp files stranded by a previous process death - see
     * [EpgDownloader.deleteStaleDownloads] for how they accumulate and why nothing else removes them.
     *
     * Called at startup rather than only before a download, because the common case is that no
     * download happens at all: the EPG is restored from its snapshot, so a device carrying half a
     * gigabyte of orphans would keep carrying it until the cache happened to expire.
     */
    suspend fun deleteStaleDownloads() = withContext(ioDispatcher) { downloader.deleteStaleDownloads() }

    suspend fun clearSnapshots() = snapshotMutations.invalidateAndDelete {
        withContext(ioDispatcher) { CacheSizeUtils.clear(CachePaths.epgSnapshots(appContext.filesDir)) }
    }

    // A corrupt/truncated cached snapshot (any parse failure, not one specific type) should just
    // fall back to null - the caller re-fetches live - not crash startup over stale disk state.
    suspend fun restoreSnapshot(expectedSourceUrl: String? = null): RestoredEpg? {
        val snapshotLease = snapshotMutations.begin()
        return snapshotStore.open()?.let { snapshot ->
            restoreDecodedSnapshot(snapshot, snapshotLease, expectedSourceUrl)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun restoreDecodedSnapshot(
        snapshot: DecodedEpgSnapshot,
        snapshotLease: EpgSnapshotMutationCoordinator.WriteLease,
        expectedSourceUrl: String?,
    ): RestoredEpg? {
        val expectedFingerprint = expectedSourceUrl?.let(Fingerprint::of)
        if (expectedFingerprint != null && snapshot.header.sourceFingerprint != expectedFingerprint) {
            // A v1 snapshot owns an open stream after decode; a mismatch returns before the normal
            // upgrade path's use{} can close it.
            if (snapshot is DecodedEpgSnapshot.Document) snapshot.documentStream.close()
            snapshotMutations.invalidateAndDelete(snapshotStore::delete)
            AppLog.d(TAG) { "Discarded EPG snapshot belonging to a different configured source" }
            return null
        }
        return try {
            val data = when (snapshot) {
                is DecodedEpgSnapshot.Parsed -> snapshot.data
                is DecodedEpgSnapshot.Document -> upgradeFromDocument(snapshot, snapshotLease)
            }
            RestoredEpg(EpgOutcome.Loaded(data), snapshot.header.savedAtEpochMillis)
        } catch (e: CancellationException) {
            // Not a failure and not this catch's business: the upgrade below suspends for as long
            // as a real feed takes to parse, so the scope ending mid-restore used to arrive here
            // and be reported as an absent snapshot, leaving the caller running inside a cancelled
            // scope. Same rule as DlnaSessionRepository.discoverDevices.
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG) { "Failed to read cached EPG snapshot: ${e.javaClass.simpleName}" }
            null
        }
    }

    /**
     * Reads a snapshot written by an older version, which stored the raw XMLTV document, and
     * rewrites it in the parsed form straight away.
     *
     * This is the slow path the format change exists to eliminate - on a real device against a real
     * feed it took 53 seconds of background CPU, against 6.6s for the parsed format. Paying it once,
     * on the first launch after the upgrade, is still far better than discarding a guide the user
     * already has, which would leave them with no EPG at all until a fresh download finished -
     * offline or not.
     */
    private suspend fun upgradeFromDocument(
        snapshot: DecodedEpgSnapshot.Document,
        snapshotLease: EpgSnapshotMutationCoordinator.WriteLease,
    ): EpgData {
        val data = snapshot.documentStream.use { stream ->
            withEpgCpuCancellable { checkCancellation ->
                parseDocument(stream, checkCancellation)
            }
        }
        AppLog.w(TAG) { "Upgraded EPG snapshot from the document format; this happens once" }
        persist(snapshotLease, snapshot.header.sourceFingerprint, data)
        return data
    }

    // Best-effort cache write: the EPG data this session already loaded is usable either way,
    // so any persist failure (disk full, I/O error) should just skip the cache, not fail the load.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun persist(
        snapshotLease: EpgSnapshotMutationCoordinator.WriteLease,
        sourceFingerprint: String,
        data: EpgData,
    ) {
        try {
            val persisted = snapshotMutations.runWriteIfCurrent(snapshotLease) {
                snapshotStore.save(sourceFingerprint, System.currentTimeMillis(), data)
            }
            if (!persisted) AppLog.d(TAG) { "Skipped stale EPG snapshot write for superseded source" }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.w(TAG) { "Failed to persist EPG snapshot: ${e.javaClass.simpleName}" }
        }
    }

    /** Delegates the Android-free CPU pipeline while retaining repository-owned diagnostics. */
    private fun parseDocument(rawInput: InputStream, checkCancellation: () -> Unit): EpgData {
        val data = EpgDocumentPipeline.parse(
            rawInput = rawInput,
            nowMillis = System.currentTimeMillis(),
            zoneId = ZoneId.systemDefault(),
            maxHeapBytes = Runtime.getRuntime().maxMemory(),
            checkCancellation = checkCancellation,
        )
        val truncation = data.truncation
        if (truncation.any) {
            AppLog.w(TAG) {
                "EPG feed exceeded the parser's caps and was cut short " +
                    "(channels=${truncation.channelsDropped}, programmes=${truncation.programmesDropped})"
            }
        }
        return data
    }
}

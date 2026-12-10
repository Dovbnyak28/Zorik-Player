package app.zorik.player.data.icons

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.zorik.player.core.security.Fingerprint
import app.zorik.player.icons.FailureRecord
import app.zorik.player.icons.IconFailurePolicy
import app.zorik.player.icons.IconFailureStoreMigration
import java.util.concurrent.ConcurrentHashMap

/**
 * Permanent failures (404s etc.) persist across restarts; transient ones (network hiccups) live
 * only in memory for the current process, per [IconFailurePolicy].
 */
class IconFailureStore(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("zorik_icon_failures", Context.MODE_PRIVATE)
    private val transientFailures = ConcurrentHashMap<String, Long>()

    init {
        // Permanent records from before the icon fetch request carried a browser User-Agent (see
        // IconRepository.fetchAndValidate) may have blacklisted URLs that only 403'd because of
        // that missing header - clear them once per schema bump so those channels get a fresh
        // chance. See IconFailureStoreMigration for the stored-vs-current version decision.
        synchronized(permanentRecordLock) {
            val storedVersion = if (prefs.contains(KEY_SCHEMA_VERSION)) prefs.getInt(KEY_SCHEMA_VERSION, 0) else null
            if (IconFailureStoreMigration.shouldClearPermanentFailures(storedVersion, SCHEMA_VERSION)) {
                prefs.edit {
                    for (key in prefs.all.keys) {
                        if (key != KEY_SCHEMA_VERSION) remove(key)
                    }
                    putInt(KEY_SCHEMA_VERSION, SCHEMA_VERSION)
                }
            }
        }
    }

    fun shouldSkip(url: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val key = Fingerprint.of(url)
        val skipPermanent = synchronized(permanentRecordLock) {
            val permanentAt = if (prefs.contains(key)) prefs.getLong(key, 0L) else null
            storedFailureShouldSkip(permanentAt, isPermanent = true, nowMillis) {
                prefs.edit { remove(key) }
            }
        }
        if (skipPermanent) return true
        val transientAt = transientFailures[key]
        return storedFailureShouldSkip(transientAt, isPermanent = false, nowMillis) {
            // Expiring one snapshot must not remove a newer network failure for the same URL.
            transientFailures.remove(key, transientAt)
        }
    }

    private inline fun storedFailureShouldSkip(
        recordedAt: Long?,
        isPermanent: Boolean,
        nowMillis: Long,
        onExpired: () -> Unit,
    ): Boolean {
        if (recordedAt == null) return false
        val isActive = !IconFailurePolicy.isExpired(FailureRecord(recordedAt, isPermanent), nowMillis)
        if (!isActive) onExpired()
        return isActive
    }

    fun recordFailure(url: String, isPermanent: Boolean, nowMillis: Long = System.currentTimeMillis()) {
        val key = Fingerprint.of(url)
        if (isPermanent) {
            synchronized(permanentRecordLock) {
                prefs.edit { putLong(key, nowMillis) }
            }
        } else {
            transientFailures[key] = nowMillis
        }
    }

    /**
     * Allows a fresh attempt after connectivity recovery. Permanent HTTP failures stay on disk;
     * only in-memory network/error records are reset because their origin may be healthy again.
     */
    fun clearTransientFailures() {
        transientFailures.clear()
    }

    /**
     * Forgets every record, permanent ones included. Only for an explicit user reset: a 404 is
     * usually fixed by the pack owner adding the file, and nothing else lifts a permanent record
     * before its [IconFailurePolicy.PERMANENT_TTL_MILLIS] is up.
     */
    fun clearAllFailures() {
        transientFailures.clear()
        synchronized(permanentRecordLock) {
            val keys = prefs.all.keys.filter { it != KEY_SCHEMA_VERSION }
            if (keys.isNotEmpty()) prefs.edit { keys.forEach(::remove) }
        }
    }

    /**
     * Drops every expired record, transient and permanent alike. Call once per playlist
     * load/refresh.
     *
     * Neither side shrinks on its own: [shouldSkip] only removes a record when that exact URL is
     * looked up again after expiring, and an icon URL stops being looked up the moment its channel
     * leaves the playlist - which is precisely when the user switches or edits a playlist source.
     *
     * For the transient map that just wastes a little heap. For the persisted side it is worse:
     * dead logo URLs number in the hundreds on a typical IPTV playlist, SharedPreferences parses
     * its whole file into memory on first access (blocking), and rewrites the whole file on every
     * apply(). Left alone the file only ever grows, so cold start gets slower over the months and
     * every new icon failure pays to rewrite a bigger file. The 7-day TTL was already there (see
     * [IconFailurePolicy.PERMANENT_TTL_MILLIS]) - nothing was enforcing it.
     */
    fun pruneExpiredFailures(nowMillis: Long = System.currentTimeMillis()) {
        transientFailures.forEach { (key, recordedAt) ->
            if (IconFailurePolicy.isExpired(FailureRecord(recordedAt, isPermanent = false), nowMillis)) {
                transientFailures.remove(key, recordedAt)
            }
        }
        prunePersistedFailures(nowMillis)
    }

    private fun prunePersistedFailures(nowMillis: Long) {
        val expired = prefs.all
            // Anything that is not a Long is not a failure record this class wrote - skipped rather
            // than assumed, so a future key of another type here can never be deleted by accident.
            .filter { (key, value) ->
                key != KEY_SCHEMA_VERSION && value is Long &&
                    IconFailurePolicy.isExpired(FailureRecord(value, isPermanent = true), nowMillis)
            }
        if (expired.isEmpty()) return
        // Snapshot/filter maintenance stays off the record lock. A fetch can renew a key while
        // that work runs; re-check it atomically with removal instead of deleting the fresh value.
        synchronized(permanentRecordLock) {
            val unchangedKeys = expired.keys.filter { key ->
                prefs.contains(key) && prefs.getLong(key, 0L) == expired[key]
            }
            if (unchangedKeys.isNotEmpty()) prefs.edit { unchangedKeys.forEach(::remove) }
        }
    }

    private companion object {
        // All owners write the same prefs file. This lock retains no Context and covers only
        // timestamp metadata, never HTTP, icon bytes, or the maintenance snapshot scan.
        val permanentRecordLock = Any()

        // Not a URL fingerprint (see Fingerprint.of) - namespaced so it can't collide with one.
        const val KEY_SCHEMA_VERSION = "__schema_version__"

        // Bump whenever a change means existing permanent records should be re-validated - e.g.
        // this value's introduction, for the browser User-Agent fix (see the init block above).
        const val SCHEMA_VERSION = 1
    }
}

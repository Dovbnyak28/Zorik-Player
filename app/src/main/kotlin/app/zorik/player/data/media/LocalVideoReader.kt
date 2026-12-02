package app.zorik.player.data.media

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import androidx.core.net.toUri
import app.zorik.player.core.concurrent.AppDispatchers
import app.zorik.player.core.concurrent.runCatchingNonFatal
import app.zorik.player.data.cancelProviderSafely
import app.zorik.player.media.LocalVideo
import app.zorik.player.media.LocalVideoFormats
import java.io.FileNotFoundException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

fun interface LocalVideoReader {
    suspend fun read(uri: String, persist: Boolean): LocalVideo
}

/** Metadata/permission work is on IO. Cancellation reaches the provider, not just the UI result. */
class AndroidLocalVideoReader(context: Context) : LocalVideoReader {
    private val resolver = context.applicationContext.contentResolver

    override suspend fun read(uri: String, persist: Boolean): LocalVideo = withContext(AppDispatchers.io) {
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancelProviderSafely() }
            runCatchingNonFatal { readMetadata(uri, persist, cancellation) }
                .onSuccess { continuation.resume(it) }
                .onFailure { continuation.resumeWithException(it) }
        }
    }

    private fun readMetadata(value: String, persist: Boolean, signal: CancellationSignal): LocalVideo {
        require(value.length <= LocalVideo.MAX_URI_LENGTH)
        val uri = value.toUri()
        require(uri.scheme.equals("content", true) && !uri.authority.isNullOrBlank())
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
            val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (cursor.moveToFirst() && index >= 0) cursor.getString(index) else null
        }?.filterNot(Char::isISOControl)?.trim()?.take(LocalVideo.MAX_NAME_LENGTH)?.takeIf(String::isNotBlank)
            ?: "Video"
        signal.throwIfCanceled()
        val declaredMime = resolver.getType(uri)
        signal.throwIfCanceled()
        val mime = requireNotNull(LocalVideoFormats.mimeType(name, declaredMime)) { "Not a video document" }
        resolver.openAssetFileDescriptor(uri, "r", signal)?.use { asset ->
            require(asset.declaredLength != 0L) { "Empty video document" }
        } ?: throw FileNotFoundException("Video is unavailable")
        signal.throwIfCanceled()
        val persisted = persist && retainReadPermission(uri)
        return LocalVideo(value, name, mime, persisted)
    }

    private fun retainReadPermission(uri: Uri): Boolean = try {
        resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (_: SecurityException) {
        // Some providers supply only a session grant. Playback is still allowed, restoration is not.
        false
    }
}

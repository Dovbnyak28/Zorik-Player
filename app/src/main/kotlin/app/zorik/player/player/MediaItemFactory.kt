package app.zorik.player.player

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import app.zorik.player.core.media.StreamMimeClassifier
import app.zorik.player.core.media.StreamType
import app.zorik.player.playlist.M3uChannel
import app.zorik.player.playlist.streamRequest

object MediaItemFactory {

    fun forChannel(channel: M3uChannel): MediaItem = channel.localVideo?.let { video ->
        MediaItem.Builder().setUri(video.uri).setMimeType(video.mimeType).build()
    } ?: forChannel(channel.streamRequest().url)

    fun forChannel(streamUrl: String, progressive: Boolean = false): MediaItem {
        val mimeType = if (progressive) null else when (StreamMimeClassifier.classify(streamUrl)) {
            StreamType.HLS -> MimeTypes.APPLICATION_M3U8
            StreamType.DASH -> MimeTypes.APPLICATION_MPD
            StreamType.MPEG_TS, StreamType.PROGRESSIVE -> null
        }
        return MediaItem.Builder()
            .setUri(streamUrl)
            .setMimeType(mimeType)
            .build()
    }

    /** One fallback for ambiguous provider URLs; the replacement has no HLS MIME, so this
     * cannot oscillate between parsers. Explicit adaptive manifests retain their real errors. */
    fun progressiveFallback(item: MediaItem?, errorCode: Int): MediaItem? {
        val config = item?.localConfiguration ?: return null
        val canFallback = errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED &&
            config.mimeType == MimeTypes.APPLICATION_M3U8 &&
            !config.uri.path.orEmpty().endsWith(".m3u8", ignoreCase = true)
        return if (canFallback) forChannel(config.uri.toString(), progressive = true) else null
    }
}

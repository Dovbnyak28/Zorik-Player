package app.zorik.player.ui.components

import android.util.LruCache
import app.zorik.player.icons.LogoPlate
import app.zorik.player.icons.LogoPlatePolicy
import java.io.File

/** About three screens of a dense grid, so scrolling back never decodes a logo twice. */
private const val PLATE_CACHE_ENTRIES = 512

private val plateCache = LruCache<String, LogoPlate>(PLATE_CACHE_ENTRIES)

/**
 * The plate [file]'s logo sits on. Blocking: it decodes a small thumbnail of the file, so call it
 * off the main thread. A file that cannot be sampled (an SVG, a half-written file) gets the light
 * plate, as most logos do.
 *
 * Remembered by path, size and modification time. The disk cache names a file after its URL, so a
 * refreshed logo keeps its path, and only the other two say the picture changed.
 */
internal fun logoPlateFor(file: File): LogoPlate {
    val key = "${file.path}|${file.length()}|${file.lastModified()}"
    return plateCache.get(key)
        ?: (samplePixels(file)?.let(LogoPlatePolicy::of) ?: LogoPlate.LIGHT).also { plateCache.put(key, it) }
}

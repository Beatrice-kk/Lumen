package com.subhashh.lumen.data

import android.content.Context
import android.util.LruCache
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/** Checks the still's XMP. Media3's JPEG extractor resolves the video range when playing it. */
internal object MotionPhotos {
    private val enabled = Regex("""\b(?:G?Camera):(?:MotionPhoto|MicroVideo)\s*=\s*["']1["']""")
    private val legacyOffset = Regex("""\b(?:G?Camera):MicroVideoOffset\s*=\s*["']([0-9]{1,19})["']""")
    private val videoItem = Regex("""\b(?:Item|GContainerItem):Mime\s*=\s*["']video/(?:mp4|quicktime)["']""")

    fun canPlayJpeg(xmp: String?): Boolean {
        if (xmp == null || xmp.length > 65_535 || !enabled.containsMatchIn(xmp)) return false
        return videoItem.containsMatchIn(xmp) ||
            (legacyOffset.find(xmp)?.groupValues?.get(1)?.toLongOrNull() ?: 0) > 0
    }

    private data class Stamp(val uri: android.net.Uri, val modified: Long, val size: Long)
    private val results = LruCache<Stamp, Boolean>(4096)
    private val reads = Semaphore(2)

    suspend fun canPlay(context: Context, item: MediaItem): Boolean {
        if (item.isVideo || item.mimeType != "image/jpeg" || item.uri.scheme !in listOf("content", "file")) {
            return false
        }
        val stamp = Stamp(item.uri, item.modified, item.size)
        results.get(stamp)?.let { return it }
        return reads.withPermit {
            results.get(stamp) ?: withContext(Dispatchers.IO) {
                try {
                    (context.contentResolver.openInputStream(item.uri)?.use {
                        canPlayJpeg(ExifInterface(it).getAttribute(ExifInterface.TAG_XMP))
                    } == true).also { results.put(stamp, it) }
                } catch (_: IOException) {
                    false
                } catch (_: SecurityException) {
                    false
                }
            }
        }
    }
}

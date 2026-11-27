package com.subhashh.lumen.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal fun readVideoLocation(
    context: Context,
    uri: Uri,
    mimeType: String,
    retriever: MediaMetadataRetriever,
): MediaLocation {
    val platform = parseVideoLocation(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
    if (platform.status != LocationStatus.Absent || mimeType !in locationContainers) return platform
    if (ExternalMedia.isMediaStore(uri) && !MediaStore.getRequireOriginal(uri)) {
        logLocationStage(context, "videoLocation=original-unavailable")
        return platform
    }
    return try {
        val box = context.contentResolver.openFileDescriptor(uri, "r")?.let { descriptor ->
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { readLocationBox(it.channel) }
        }
        logLocationStage(context, "videoLocation=${box?.status ?: "no-location-box"}")
        box ?: platform
    } catch (error: IOException) {
        logLocationStage(context, "videoLocation=${error.javaClass.simpleName}")
        platform
    }
}

private val locationContainers = setOf("video/mp4", "video/quicktime", "video/3gpp", "video/3gpp2")

/** 3GPP TS 26.244 Location Information Box. Android's retriever misses this in some MP4 files. */
internal fun readLocationBox(channel: FileChannel): MediaLocation? {
    val movie = channel.findBox(0, channel.size(), 0x6d6f6f76) ?: return null // moov
    val userData = channel.findBox(movie.body, movie.end, 0x75647461) ?: return null // udta
    val location = channel.findBox(userData.body, userData.end, 0x6c6f6369) ?: return null // loci
    val invalid = MediaLocation.missing(LocationStatus.Invalid)
    val payload = channel.bufferAt(location.body, (location.end - location.body).coerceAtMost(4096).toInt())
        ?: return invalid
    if (payload.remaining() < 20 || payload.int ushr 24 != 0) return invalid
    payload.short // ISO-639 language.
    while (payload.hasRemaining() && payload.get() != 0.toByte()) {
        // The UTF-8 place name precedes the coordinate fields.
    }
    if (payload.remaining() < 13) return invalid
    payload.get() // Location role.
    val lon = payload.int / 65_536.0
    val lat = payload.int / 65_536.0
    return MediaLocation.fromCoordinates(lat, lon)
}

private data class BoxRange(val body: Long, val end: Long)

private fun FileChannel.findBox(start: Long, end: Long, wanted: Int): BoxRange? {
    var offset = start
    repeat(4_096) {
        val remaining = end - offset
        if (remaining < 8) return null
        val header = bufferAt(offset, 8) ?: return null
        val size32 = header.int.toLong() and 0xffffffffL
        val type = header.int
        val headerSize = if (size32 == 1L) 16L else 8L
        val size = when (size32) {
            0L -> remaining
            1L -> if (remaining >= 16) bufferAt(offset + 8, 8)?.long ?: return null else return null
            else -> size32
        }
        if (size < headerSize || size > remaining) return null
        val next = offset + size
        if (type == wanted) return BoxRange(offset + headerSize, next)
        offset = next
    }
    return null
}

private fun FileChannel.bufferAt(position: Long, size: Int): ByteBuffer? {
    val data = ByteBuffer.allocate(size)
    while (data.hasRemaining()) {
        if (read(data, position + data.position()) <= 0) return null
    }
    data.flip()
    return data
}

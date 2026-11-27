package com.subhashh.lumen.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.runtime.Immutable
import androidx.exifinterface.media.ExifInterface
import com.subhashh.lumen.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

@Immutable
data class CameraInfo(
    val device: String?,
    val lens: String?,
    val aperture: Double?,
    /** Seconds. */
    val exposure: Double?,
    val iso: Int?,
    val focalLengthMm: Double?,
    /** The same focal length on a 35 mm film camera: how wide or tight the shot is. */
    val focal35mm: Int? = null,
    /** Exposure compensation, in stops. */
    val exposureBias: Double? = null,
    val flashFired: Boolean? = null,
    val whiteBalanceManual: Boolean? = null,
)

/** What's inside a video file: its streams' formats. */
@Immutable
data class VideoInfo(
    /** "HEVC", "H.264", "AV1"… */
    val codec: String?,
    /** Bits per second, all streams. */
    val bitrate: Long?,
    /** "HDR10", "HLG", "Dolby Vision", or null for SDR. */
    val hdr: String?,
    /** Frames per second it was shot at, when that differs from playback (slow motion). */
    val captureFps: Float?,
    val audioCodec: String?,
    val audioChannels: Int?,
    val sampleRate: Int?,
)

@Immutable
data class MediaDetails(
    val fileName: String,
    val folder: String,
    val sizeBytes: Long,
    val width: Int,
    val height: Int,
    val mimeType: String,
    val camera: CameraInfo?,
    val location: GeoPoint?,
    val locationStatus: LocationStatus,
    val frameRate: Float?,
    /** The time zone the photo was taken in, from EXIF, e.g. "+02:00". */
    val offset: String? = null,
    val captureDate: LocalDateTime? = null,
    /** Metres above sea level, from GPS. */
    val altitude: Double? = null,
    /** Compass direction the camera faced, degrees from north. */
    val direction: Double? = null,
    /** "Display P3", "sRGB", "BT.2020"… (photos). */
    val colorSpace: String? = null,
    /** Bits per colour channel, when more than 8 (photos). */
    val bitDepth: Int? = null,
    /** "Ultra HDR" for photos with a gain map. */
    val hdr: String? = null,
    /** A photo with a short video inside (Google and Samsung Motion Photos). */
    val motionPhoto: Boolean = false,
    val video: VideoInfo? = null,
    /** Where the file is, as a full path, and the storage it's on ("Internal storage", an SD card's name). */
    val path: String? = null,
    val volume: String? = null,
    /** Epoch milliseconds. */
    val dateAdded: Long? = null,
    val dateModified: Long? = null,
)

/** Reads per-item details on demand; too slow to do for every grid item. */
object MediaDetailsLoader {

    suspend fun load(context: Context, item: MediaItem): MediaDetails = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = item.name
        val folder = item.relativePath
        var size = item.size
        var width = item.width
        var height = item.height
        var storedDimensions: Pair<Int, Int>? = null
        var storeOrientation = 0
        var path: String? = null
        var volumeName: String? = null
        var dateAdded: Long? = null
        var dateModified: Long? = null
        var foundMediaRecord = false
        if (item.uri.scheme == "content" && !ExternalMedia.isMediaStore(item.uri)) {
            // Opened from another app: only what that app's provider offers.
            runCatching {
                resolver.query(item.uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        name = c.getString(0) ?: name
                        if (!c.isNull(1)) size = c.getLong(1)
                    }
                }
            }
        } else if (item.uri.scheme == "content") {
            // Keep the item's actual URI and any grants it carries, including externally opened media.
            val columns = arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.WIDTH,
                    MediaStore.MediaColumns.HEIGHT,
                    MediaStore.MediaColumns.ORIENTATION,
                    // Deprecated for file access, still the simplest way to show where a file is.
                    @Suppress("DEPRECATION") MediaStore.MediaColumns.DATA,
                    MediaStore.MediaColumns.VOLUME_NAME,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.DATE_MODIFIED,
            )
            runCatching {
                resolver.query(item.uri, columns, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        foundMediaRecord = true
                        name = c.getString(0) ?: name
                        if (!c.isNull(1)) size = c.getLong(1)
                        val w = c.getInt(2)
                        val h = c.getInt(3)
                        if (w > 0 && h > 0) storedDimensions = w to h
                        storeOrientation = c.getInt(4)
                        path = c.getString(5)
                        volumeName = c.getString(6)
                        dateAdded = c.getLong(7).takeIf { it > 0 }?.times(1000)
                        dateModified = c.getLong(8).takeIf { it > 0 }?.times(1000)
                    }
                }
            }
        } else {
            // Hidden files aren't in MediaStore: read what we need from the file itself; vault
            // items carry it in their encrypted header.
            if (com.subhashh.lumen.data.vault.Vault.isVault(item)) {
                name = item.name
                size = item.size
            } else HiddenMedia.file(item)?.let { file ->
                name = file.name
                size = file.length()
                path = file.path
                dateModified = file.lastModified().takeIf { it > 0 }
            }
        }
        logLocationStage(context, "mediaRecord=$foundMediaRecord video=${item.isVideo}")

        var camera: CameraInfo? = null
        var location: MediaLocation
        var frameRate: Float? = null
        var offset: String? = null
        var captureDate: LocalDateTime? = null
        var altitude: Double? = null
        var direction: Double? = null
        var colorSpace: String? = null
        var bitDepth: Int? = null
        var motionPhoto = false
        var video: VideoInfo? = null
        var rotation = storeOrientation

        if (item.isVideo) {
            val source = readMetadataSource(context, item.uri) { uri ->
                MediaMetadataRetriever().use { retriever ->
                    retriever.setDataSource(context, uri)
                    val point = readVideoLocation(context, uri, item.mimeType, retriever)
                    val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                        ?.toLongOrNull()
                    if (frames != null && item.durationMs > 0) frameRate = frames * 1000f / item.durationMs
                    val bitrate = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()
                    val capture = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
                    rotation = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: rotation
                    video = readTracks(context, uri, item, bitrate)
                        .copy(captureFps = capture?.takeIf { c -> frameRate?.let { c > it * 1.5f } ?: (c > 60f) })
                    point
                }
            }
            location = source.locationFailure?.let { MediaLocation.missing(it) } ?: checkNotNull(source.value)
        } else {
            val source = readMetadataSource(context, item.uri) { uri -> openExif(context, uri) }
            val exif = source.value
            location = source.locationFailure?.let { MediaLocation.missing(it) } ?: checkNotNull(exif).readLocation(context)
            if (exif != null) {
                offset = (exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME))
                    ?.trim()?.takeIf { it.isNotEmpty() }
                captureDate = exifCaptureDate(exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
                if (exif.getAttribute(ExifInterface.TAG_ORIENTATION) != null) rotation = exif.rotationDegrees
                if (location.point != null) {
                    altitude = exifAlt(exif)
                    direction = exif.getAttributeDouble(ExifInterface.TAG_GPS_IMG_DIRECTION, Double.NaN)
                        .takeIf { it >= 0 && it < 360 }
                }
                motionPhoto = MotionPhotos.canPlayJpeg(exif.getAttribute(ExifInterface.TAG_XMP))
                camera = readCamera(exif)
            }
        }
        val modified = dateModified
        if ((location.status == LocationStatus.IncompleteOriginal || location.status == LocationStatus.OriginalUnavailable) && modified != null) {
            val cached = try {
                PhotoLocationCache(context).use { it.cachedPosition(item.copy(modified = modified / 1000, size = size)) }
            } catch (_: android.database.sqlite.SQLiteException) {
                null
            }
            if (cached != null) location = MediaLocation(cached, LocationStatus.Available)
        }
        logLocationStage(context, "coordinates=${location.status}")
        storedDimensions?.let { (w, h) ->
            val rotated = rotation % 180 != 0
            width = if (rotated) h else w
            height = if (rotated) w else h
        }

        if (!item.isVideo) {
            // The header alone says how the pixels are stored.
            runCatching {
                resolver.openInputStream(item.uri)?.use { stream ->
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(stream, null, options)
                    if ((width <= 0 || height <= 0) && options.outWidth > 0 && options.outHeight > 0) {
                        val rotated = rotation % 180 != 0
                        width = if (rotated) options.outHeight else options.outWidth
                        height = if (rotated) options.outWidth else options.outHeight
                    }
                    colorSpace = options.outColorSpace?.let(::colorSpaceName)
                    bitDepth = when (options.outConfig) {
                        Bitmap.Config.RGBA_F16 -> 16
                        Bitmap.Config.RGBA_1010102 -> 10
                        else -> null
                    }
                }
            }
        }
        if (item.mimeType == "image/jxl" && (width <= 0 || height <= 0)) {
            // Android can't read a JPEG XL's size, so MediaStore has none: the bundled decoder can.
            runCatching {
                resolver.openInputStream(item.uri)?.use { it.readBytes() }
                    ?.let(com.awxkee.jxlcoder.JxlCoder::getSize)
                    ?.let { width = it.width; height = it.height }
            }
        }
        val hdr = if (item.isVideo) null else UltraHdr.fullHdrRatio(context, item)?.let { "Ultra HDR" }

        MediaDetails(
            fileName = name,
            folder = folder,
            sizeBytes = size,
            width = width,
            height = height,
            mimeType = item.mimeType,
            camera = camera,
            location = location.point,
            locationStatus = location.status,
            frameRate = frameRate,
            offset = offset,
            captureDate = captureDate,
            altitude = altitude,
            direction = direction,
            colorSpace = colorSpace,
            bitDepth = bitDepth,
            hdr = hdr,
            motionPhoto = motionPhoto,
            video = video,
            path = path,
            volume = volumeLabel(context, volumeName),
            dateAdded = dateAdded,
            dateModified = dateModified,
        )
    }

    internal fun readCamera(exif: ExifInterface): CameraInfo? {
        fun positive(tag: String) = exif.getAttributeDouble(tag, Double.NaN).takeIf { it.isFinite() && it > 0 }
        val camera = CameraInfo(
            device = deviceName(
                exif.getAttribute(ExifInterface.TAG_MAKE),
                exif.getAttribute(ExifInterface.TAG_MODEL),
            ),
            lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() },
            aperture = positive(ExifInterface.TAG_F_NUMBER),
            exposure = positive(ExifInterface.TAG_EXPOSURE_TIME),
            iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 },
            focalLengthMm = positive(ExifInterface.TAG_FOCAL_LENGTH),
            focal35mm = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it > 0 },
            exposureBias = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, Double.NaN).takeIf { it.isFinite() },
            flashFired = exif.getAttributeInt(ExifInterface.TAG_FLASH, -1).takeIf { it >= 0 }?.let { it and 1 == 1 },
            whiteBalanceManual = exif.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, -1).takeIf { it in 0..1 }?.let { it == 1 },
        )
        return camera.takeIf {
            it.device != null || it.lens != null || it.aperture != null || it.exposure != null ||
                it.iso != null || it.focalLengthMm != null || it.focal35mm != null ||
                it.exposureBias != null || it.flashFired != null || it.whiteBalanceManual != null
        }
    }

    /** Each stream's format, from the file's track list. */
    private fun readTracks(context: Context, uri: Uri, item: MediaItem, bitrate: Long?): VideoInfo {
        var codec: String? = null
        var hdr: String? = null
        var audio: String? = null
        var channels: Int? = null
        var rate: Int? = null
        runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, null)
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                    if (mime.startsWith("video/") && codec == null) {
                        codec = codecName(mime)
                        if (mime == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) hdr = "Dolby Vision"
                        else if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
                            hdr = when (format.getInteger(MediaFormat.KEY_COLOR_TRANSFER)) {
                                MediaFormat.COLOR_TRANSFER_ST2084 -> "HDR10"
                                MediaFormat.COLOR_TRANSFER_HLG -> "HLG"
                                else -> null
                            }
                        }
                    } else if (mime.startsWith("audio/") && audio == null) {
                        audio = codecName(mime)
                        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    }
                }
            } finally {
                extractor.release()
            }
        }
        // The library already spotted HDR video some other way (Dolby Vision's HEVC base layer).
        if (hdr == null && item.hdrVideo) hdr = "HDR"
        return VideoInfo(codec, bitrate, hdr, null, audio, channels, rate)
    }

    private fun codecName(mime: String) = when (mime) {
        MediaFormat.MIMETYPE_VIDEO_HEVC -> "HEVC"
        MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264"
        MediaFormat.MIMETYPE_VIDEO_AV1 -> "AV1"
        MediaFormat.MIMETYPE_VIDEO_VP9 -> "VP9"
        MediaFormat.MIMETYPE_VIDEO_VP8 -> "VP8"
        MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION -> "Dolby Vision"
        MediaFormat.MIMETYPE_VIDEO_MPEG4 -> "MPEG-4"
        MediaFormat.MIMETYPE_VIDEO_H263 -> "H.263"
        MediaFormat.MIMETYPE_AUDIO_AAC -> "AAC"
        MediaFormat.MIMETYPE_AUDIO_OPUS -> "Opus"
        MediaFormat.MIMETYPE_AUDIO_AC3 -> "Dolby Digital"
        MediaFormat.MIMETYPE_AUDIO_EAC3 -> "Dolby Digital Plus"
        MediaFormat.MIMETYPE_AUDIO_AMR_NB, MediaFormat.MIMETYPE_AUDIO_AMR_WB -> "AMR"
        MediaFormat.MIMETYPE_AUDIO_MPEG -> "MP3"
        MediaFormat.MIMETYPE_AUDIO_FLAC -> "FLAC"
        MediaFormat.MIMETYPE_AUDIO_VORBIS -> "Vorbis"
        else -> mime.substringAfter('/').uppercase()
    }

    private fun colorSpaceName(space: ColorSpace): String = when (space) {
        ColorSpace.get(ColorSpace.Named.SRGB) -> "sRGB"
        ColorSpace.get(ColorSpace.Named.DISPLAY_P3) -> "Display P3"
        ColorSpace.get(ColorSpace.Named.ADOBE_RGB) -> "Adobe RGB"
        ColorSpace.get(ColorSpace.Named.BT2020) -> "BT.2020"
        ColorSpace.get(ColorSpace.Named.PRO_PHOTO_RGB) -> "ProPhoto RGB"
        ColorSpace.get(ColorSpace.Named.DCI_P3) -> "DCI-P3"
        else -> space.name
    }

    /** "Internal storage", or the SD card's own name, for a MediaStore volume. */
    private fun volumeLabel(context: Context, volume: String?): String? {
        if (volume == null) return null
        if (volume == MediaStore.VOLUME_EXTERNAL_PRIMARY) return context.getString(R.string.data_internal_storage)
        val storage = context.getSystemService(android.os.storage.StorageManager::class.java)
        return storage.storageVolumes.firstOrNull { it.mediaStoreVolumeName == volume }?.getDescription(context) ?: volume
    }

    /** "Google Pixel 9" rather than "Google Google Pixel 9" when the model repeats the make. */
    private fun deviceName(make: String?, model: String?): String? {
        val m = make?.trim().orEmpty()
        val d = model?.trim().orEmpty()
        return when {
            d.isEmpty() -> m.ifEmpty { null }
            m.isEmpty() || d.startsWith(m, ignoreCase = true) -> d
            else -> "$m $d"
        }
    }

    private val exifDateFormat = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss", java.util.Locale.ROOT)
        .withResolverStyle(ResolverStyle.STRICT)

    internal fun exifCaptureDate(value: String?): LocalDateTime? {
        if (value.isNullOrBlank()) return null
        return try {
            LocalDateTime.parse(value.trim(), exifDateFormat).takeIf { it.year > 0 }
        } catch (_: DateTimeParseException) {
            null
        }
    }

    internal fun exifAlt(exif: ExifInterface): Double? {
        val sign = when (exif.getAttributeInt(ExifInterface.TAG_GPS_ALTITUDE_REF, -1)) {
            0 -> 1
            1 -> -1
            else -> return null
        }
        return exif.getAttributeDouble(ExifInterface.TAG_GPS_ALTITUDE, Double.NaN)
            .takeIf { it.isFinite() && it >= 0 }?.times(sign)
    }
}

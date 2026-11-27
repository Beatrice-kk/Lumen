package com.subhashh.lumen.data

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.Immutable
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import kotlinx.coroutines.CancellationException

@Immutable
data class GeoPoint(val latitude: Double, val longitude: Double)

enum class LocationStatus { Available, Absent, PermissionRequired, OriginalUnavailable, IncompleteOriginal, ReadFailed, Invalid }

internal data class MediaLocation(val point: GeoPoint?, val status: LocationStatus) {
    companion object {
        fun fromCoordinates(latitude: Double, longitude: Double): MediaLocation =
            if (latitude in -90.0..90.0 && longitude in -180.0..180.0) {
                MediaLocation(GeoPoint(latitude, longitude), LocationStatus.Available)
            } else {
                missing(LocationStatus.Invalid)
            }

        fun missing(status: LocationStatus) = MediaLocation(null, status)
    }
}

/** A fallback can provide camera/file facts but cannot establish the original's location. */
internal data class MetadataSource<T>(val value: T?, val locationFailure: LocationStatus?)

internal fun hasMediaLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION) ==
        PackageManager.PERMISSION_GRANTED

internal fun logLocationStage(context: Context, stage: String) {
    if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
        android.util.Log.i("LumenPhotoLocation", stage)
    }
}

internal fun <T : Any> readMetadataSource(context: Context, uri: Uri, read: (Uri) -> T): MetadataSource<T> {
    val mediaStore = ExternalMedia.isMediaStore(uri)
    val allowed = hasMediaLocationPermission(context)
    var requireOriginalReturned = false
    val result = readMetadataSource(uri, mediaStore, allowed, { source ->
        MediaStore.setRequireOriginal(source).also { requireOriginalReturned = true }
    }, read)
    logLocationStage(context, "mediaStore=$mediaStore locationPermission=$allowed originalUri=$requireOriginalReturned " +
        "metadataReadable=${result.value != null} sourceFailure=${result.locationFailure ?: "none"}")
    return result
}

internal fun readLocationOnly(context: Context, item: MediaItem): MediaLocation {
    if (!hasMediaLocationPermission(context)) return MediaLocation.missing(LocationStatus.PermissionRequired)
    val result = tryMetadataRead {
        val original = MediaStore.setRequireOriginal(item.uri)
        readLocationFromUri(context, item, original)
    }
    return result.value ?: MediaLocation.missing(
        if (result.locationFailure == LocationStatus.Invalid) LocationStatus.Invalid else LocationStatus.OriginalUnavailable,
    )
}

/** Uses the location format for the media on either an original MediaStore URI or a SAF document. */
internal fun readLocationFromUri(context: Context, item: MediaItem, source: Uri): MediaLocation =
    if (item.isVideo) {
        MediaMetadataRetriever().use { retriever ->
            retriever.setDataSource(context, source)
            readVideoLocation(context, source, item.mimeType, retriever)
        }
    } else openExif(context, source).readLocation()

internal fun <T : Any> readMetadataSource(
    uri: Uri,
    mediaStore: Boolean,
    locationAllowed: Boolean,
    original: (Uri) -> Uri,
    read: (Uri) -> T,
): MetadataSource<T> {
    if (mediaStore && locationAllowed) {
        val full = tryMetadataRead { read(original(uri)) }
        if (full.value != null) return full
        val fallback = tryMetadataRead { read(uri) }
        val failure = if (full.locationFailure == LocationStatus.Invalid) LocationStatus.Invalid else LocationStatus.OriginalUnavailable
        return MetadataSource(fallback.value, failure)
    }
    val result = tryMetadataRead { read(uri) }
    return if (mediaStore) MetadataSource(result.value, LocationStatus.PermissionRequired) else result
}

internal fun openExif(context: Context, uri: Uri): ExifInterface {
    val resolver = context.contentResolver
    if (ExternalMedia.isMediaStore(uri) && MediaStore.getRequireOriginal(uri)) {
        return resolver.openFileDescriptor(uri, "r")?.use { file ->
            parseExif { ExifInterface(file.fileDescriptor) }
        } ?: throw IOException("No original image descriptor")
    }
    return resolver.openInputStream(uri)?.use { stream ->
        parseExif { ExifInterface(stream) }
    } ?: throw IOException("No image stream")
}

private inline fun parseExif(read: () -> ExifInterface): ExifInterface = try {
    read()
} catch (error: IOException) {
    throw InvalidMetadataException(error)
} catch (error: IllegalArgumentException) {
    throw InvalidMetadataException(error)
}

private class InvalidMetadataException(cause: Exception) : IOException(cause)

private fun <T : Any> tryMetadataRead(read: () -> T): MetadataSource<T> = try {
    MetadataSource(read(), null)
} catch (error: CancellationException) {
    throw error
} catch (_: InvalidMetadataException) {
    MetadataSource(null, LocationStatus.Invalid)
} catch (_: IOException) {
    MetadataSource(null, LocationStatus.ReadFailed)
} catch (_: RuntimeException) {
    // Content providers and MediaMetadataRetriever also surface open failures as runtime exceptions.
    MetadataSource(null, LocationStatus.ReadFailed)
}

internal fun ExifInterface.readLocation(diagnosticContext: Context? = null): MediaLocation {
    val latRef = getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF)?.trim()?.uppercase(java.util.Locale.ROOT)
    val lonRef = getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF)?.trim()?.uppercase(java.util.Locale.ROOT)
    val lat = getAttribute(ExifInterface.TAG_GPS_LATITUDE)
    val lon = getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
    if (lat == null && lon == null && latRef == null && lonRef == null) return MediaLocation.missing(LocationStatus.Absent)
    val latRefValid = latRef == "N" || latRef == "S"
    val lonRefValid = lonRef == "E" || lonRef == "W"
    val latIssue = gpsAngleIssue(lat, 90.0)
    val lonIssue = gpsAngleIssue(lon, 180.0)
    if (diagnosticContext != null) {
        logLocationStage(diagnosticContext, "gpsTags latRef=${refState(latRef, latRefValid)} lonRef=${refState(lonRef, lonRefValid)} " +
            "lat=${latIssue ?: "valid"} lon=${lonIssue ?: "valid"} exifInterfaceParsed=${latLong != null}")
    }
    if (latRef.isNullOrEmpty() && lonRef.isNullOrEmpty() && latIssue == null && lonIssue == null) {
        // These angles cannot identify either hemisphere when both direction fields are blank.
        return MediaLocation.missing(LocationStatus.IncompleteOriginal)
    }
    if (!latRefValid || !lonRefValid || latIssue != null || lonIssue != null) {
        return MediaLocation.missing(LocationStatus.Invalid)
    }
    val coordinates = latLong ?: return MediaLocation.missing(LocationStatus.Invalid)
    return MediaLocation.fromCoordinates(coordinates[0], coordinates[1])
}

private fun refState(value: String?, valid: Boolean): String = when {
    valid -> "valid"
    value == null -> "missing"
    value.isEmpty() -> "empty"
    '\u0000' in value -> "nul-padding"
    else -> "unrecognized"
}

private fun gpsAngleIssue(raw: String?, maximum: Double): String? {
    val rationals = raw?.split(',') ?: return "missing"
    if (rationals.size != 3) return "component-count"
    val (degrees, minutes, seconds) = rationals.map { rational ->
        val parts = rational.split('/')
        if (parts.size != 2) return "rational"
        val numerator = parts[0].trim().toDoubleOrNull() ?: return "numerator"
        val denominator = parts[1].trim().toDoubleOrNull() ?: return "denominator"
        if (numerator < 0 || !numerator.isFinite()) return "numerator"
        if (denominator <= 0 || !denominator.isFinite()) return "denominator"
        numerator / denominator
    }
    return when {
        degrees !in 0.0..maximum -> "degree-range"
        minutes == 60.0 -> "minute-carry"
        minutes !in 0.0..<60.0 -> "minute-range"
        seconds == 60.0 -> "second-carry"
        seconds !in 0.0..<60.0 -> "second-range"
        else -> null
    }
}

// Android's video metadata uses signed decimal degrees, optional altitude and a terminal slash.
private val videoLocation = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)(?:[+-]\d+(?:\.\d+)?)?/?""")

internal fun parseVideoLocation(value: String?): MediaLocation {
    if (value.isNullOrBlank()) return MediaLocation.missing(LocationStatus.Absent)
    val match = videoLocation.matchEntire(value.trim()) ?: return MediaLocation.missing(LocationStatus.Invalid)
    return MediaLocation.fromCoordinates(match.groupValues[1].toDouble(), match.groupValues[2].toDouble())
}

package com.subhashh.lumen.data

import android.Manifest
import android.content.Context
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

enum class LocationStatus { Available, Absent, PermissionRequired, OriginalUnavailable, ReadFailed, Invalid }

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

internal fun <T : Any> readMetadataSource(context: Context, uri: Uri, read: (Uri) -> T): MetadataSource<T> =
    readMetadataSource(uri, ExternalMedia.isMediaStore(uri), hasMediaLocationPermission(context), MediaStore::setRequireOriginal, read)

internal fun readLocationOnly(context: Context, item: MediaItem): MediaLocation {
    if (!hasMediaLocationPermission(context)) return MediaLocation.missing(LocationStatus.PermissionRequired)
    val result = tryMetadataRead {
        val original = MediaStore.setRequireOriginal(item.uri)
        if (item.isVideo) {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(context, original)
                parseVideoLocation(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
            }
        } else {
            openExif(context, original).readLocation()
        }
    }
    return result.value ?: MediaLocation.missing(
        if (result.locationFailure == LocationStatus.Invalid) LocationStatus.Invalid else LocationStatus.OriginalUnavailable,
    )
}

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

internal fun openExif(context: Context, uri: Uri): ExifInterface =
    context.contentResolver.openInputStream(uri)?.use { stream ->
        try {
            ExifInterface(stream)
        } catch (error: IOException) {
            throw InvalidMetadataException(error)
        } catch (error: IllegalArgumentException) {
            throw InvalidMetadataException(error)
        }
    } ?: throw IOException("No image stream")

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

internal fun ExifInterface.readLocation(): MediaLocation {
    val latRef = getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF)?.trim()?.uppercase(java.util.Locale.ROOT)
    val lonRef = getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF)?.trim()?.uppercase(java.util.Locale.ROOT)
    val lat = getAttribute(ExifInterface.TAG_GPS_LATITUDE)
    val lon = getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
    if (lat == null && lon == null && latRef == null && lonRef == null) return MediaLocation.missing(LocationStatus.Absent)
    if ((latRef != "N" && latRef != "S") || (lonRef != "E" && lonRef != "W") ||
        !validGpsAngle(lat, 90.0) || !validGpsAngle(lon, 180.0)
    ) return MediaLocation.missing(LocationStatus.Invalid)
    val coordinates = latLong ?: return MediaLocation.missing(LocationStatus.Invalid)
    return MediaLocation.fromCoordinates(coordinates[0], coordinates[1])
}

private fun validGpsAngle(raw: String?, maximum: Double): Boolean {
    val rationals = raw?.split(',') ?: return false
    if (rationals.size != 3) return false
    val (degrees, minutes, seconds) = rationals.map { rational ->
        val parts = rational.split('/')
        if (parts.size != 2) return false
        val numerator = parts[0].trim().toDoubleOrNull() ?: return false
        val denominator = parts[1].trim().toDoubleOrNull() ?: return false
        if (numerator < 0 || denominator <= 0 || !numerator.isFinite() || !denominator.isFinite()) return false
        numerator / denominator
    }
    return degrees in 0.0..maximum && minutes in 0.0..<60.0 && seconds in 0.0..<60.0
}

// Android's video metadata uses signed decimal degrees, optional altitude and a terminal slash.
private val videoLocation = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)(?:[+-]\d+(?:\.\d+)?)?/?""")

internal fun parseVideoLocation(value: String?): MediaLocation {
    if (value.isNullOrBlank()) return MediaLocation.missing(LocationStatus.Absent)
    val match = videoLocation.matchEntire(value.trim()) ?: return MediaLocation.missing(LocationStatus.Invalid)
    return MediaLocation.fromCoordinates(match.groupValues[1].toDouble(), match.groupValues[2].toDouble())
}

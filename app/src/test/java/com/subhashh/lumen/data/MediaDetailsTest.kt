package com.subhashh.lumen.data

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowMediaMetadataRetriever
import org.robolectric.shadows.util.DataSource
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.time.LocalDateTime
import javax.imageio.ImageIO

@RunWith(RobolectricTestRunner::class)
class MediaDetailsTest {
    @get:Rule val temp = TemporaryFolder()

    private val context: Context = RuntimeEnvironment.getApplication()
    private val mediaUri = Uri.parse("content://media/external/images/media/42")
    private val originalUri = mediaUri.buildUpon().appendQueryParameter("requireOriginal", "1").build()

    @Test fun signedCoordinatesAndCameraFactsComeFromJpegExif() = runBlocking {
        val photo = jpeg {
            setLatLong(-33.8568, -70.6506)
            setAltitude(-12.5)
            setAttribute(ExifInterface.TAG_MAKE, "Test Camera")
            setAttribute(ExifInterface.TAG_MODEL, "Test Camera 1")
            setAttribute(ExifInterface.TAG_LENS_MODEL, "Test Lens")
            setAttribute(ExifInterface.TAG_F_NUMBER, "2.8")
            setAttribute(ExifInterface.TAG_EXPOSURE_TIME, "0.008")
            setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, "200")
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "6/1")
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "28")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2024:02:29 19:40:35")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "-03:00")
        }
        val details = MediaDetailsLoader.load(context, item(photo))
        val point = checkNotNull(details.location)
        assertEquals(LocationStatus.Available, details.locationStatus)
        assertEquals(-33.8568, point.latitude, 0.000001)
        assertEquals(-70.6506, point.longitude, 0.000001)
        assertEquals(-12.5, checkNotNull(details.altitude), 0.001)
        assertEquals(LocalDateTime.of(2024, 2, 29, 19, 40, 35), details.captureDate)
        assertEquals("-03:00", details.offset)
        assertEquals(CameraInfo("Test Camera 1", "Test Lens", 2.8, 0.008, 200, 6.0, 28), details.camera)
        assertFalse(details.motionPhoto)
    }

    @Test fun motionPhotoKeepsGpsAndUsesDisplayOrientation() = runBlocking {
        val jpeg = jpeg {
            setLatLong(0.0, 0.0)
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
        }
        val motion = addMotionClip(jpeg)
        val details = MediaDetailsLoader.load(context, item(motion))
        assertTrue(MotionPhotos.canPlay(context, item(motion)))
        assertTrue(details.motionPhoto)
        assertEquals(GeoPoint(0.0, 0.0), details.location)
        assertEquals(24, details.width)
        assertEquals(32, details.height)
        assertNull(details.altitude)
    }

    @Test fun absentGpsAndPartialCameraExifRemainSeparate() = runBlocking {
        val bare = MediaDetailsLoader.load(context, item(jpeg {}))
        assertEquals(LocationStatus.Absent, bare.locationStatus)
        assertNull(bare.camera)
        val photo = jpeg {
            setAttribute(ExifInterface.TAG_LENS_MODEL, "Test Lens")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2025:02:29 03:04:05")
        }
        val details = MediaDetailsLoader.load(context, item(photo))
        assertEquals(LocationStatus.Absent, details.locationStatus)
        assertEquals("Test Lens", details.camera?.lens)
        assertNull(details.captureDate)
        assertNull(details.camera?.aperture)
    }

    @Test fun malformedGpsIsDifferentFromAbsentGps() {
        val invalid = jpeg {
            setLatLong(30.0, 120.0)
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "30/1,75/1,0/1")
        }
        val missingRef = jpeg { setAttribute(ExifInterface.TAG_GPS_LATITUDE, "30/1,0/1,0/1") }
        for (photo in listOf(invalid, missingRef)) {
            val location = ExifInterface(photo).readLocation()
            assertEquals(LocationStatus.Invalid, location.status)
            assertNull(location.point)
        }
    }

    @Test fun permissionAndOriginalOpenFailuresRetainNonLocationMetadata() {
        val reads = mutableListOf<Uri>()
        val denied = readMetadataSource(mediaUri, true, false, { error("Permission denied") }) {
            reads.add(it)
            "fallback camera"
        }
        assertEquals(LocationStatus.PermissionRequired, denied.locationFailure)
        assertEquals("fallback camera", denied.value)
        assertEquals(listOf(mediaUri), reads)

        reads.clear()
        val failed = readMetadataSource(mediaUri, true, true, { originalUri }) {
            reads.add(it)
            if (it == originalUri) throw FileNotFoundException()
            "fallback camera"
        }
        assertEquals(LocationStatus.OriginalUnavailable, failed.locationFailure)
        assertEquals("fallback camera", failed.value)
        assertEquals(listOf(originalUri, mediaUri), reads)
        val granted = readMetadataSource(mediaUri, true, true, { originalUri }) { it }
        assertEquals(originalUri, granted.value)
        assertNull(granted.locationFailure)
    }

    @Test fun videoUsesSignedMetadataWithAltitudeAndPreservesZero() = runBlocking {
        val file = temp.newFile("synthetic.mp4").also { it.writeBytes(clipBytes()) }
        val media = item(file, video = true)
        // Robolectric replaces the platform decoder. The MP4 carries this same location tag.
        ShadowMediaMetadataRetriever.addMetadata(
            DataSource.toDataSource(context, media.uri),
            MediaMetadataRetriever.METADATA_KEY_LOCATION,
            "-33.8568+151.2153/",
        )
        assertEquals(GeoPoint(-33.8568, 151.2153), MediaDetailsLoader.load(context, media).location)
        assertEquals(GeoPoint(0.0, 0.0), parseVideoLocation("+0.0000+0.0000+001.0/").point)
        assertEquals(LocationStatus.Invalid, parseVideoLocation("x+91.0-70.0/").status)
        assertEquals(LocationStatus.Invalid, parseVideoLocation("+91.0-70.0/").status)
        assertEquals(LocationStatus.Absent, parseVideoLocation(null).status)
    }

    private fun jpeg(tags: ExifInterface.() -> Unit): File = temp.newFile().also { file ->
        check(ImageIO.write(BufferedImage(32, 24, BufferedImage.TYPE_INT_RGB), "jpeg", file))
        ExifInterface(file).apply { tags(); saveAttributes() }
    }

    private fun addMotionClip(photo: File): File {
        val clip = clipBytes()
        val xmp = """
            <x:xmpmeta xmlns:x="adobe:ns:meta/">
              <rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
                <rdf:Description xmlns:Camera="http://ns.google.com/photos/1.0/camera/"
                  Camera:MicroVideo="1" Camera:MicroVideoOffset="${clip.size}"/>
              </rdf:RDF>
            </x:xmpmeta>
        """.trimIndent()
        val payload = ("http://ns.adobe.com/xap/1.0/\u0000" + xmp).toByteArray()
        val still = photo.readBytes()
        val output = ByteArrayOutputStream()
        DataOutputStream(output).use {
            it.write(still, 0, 2)
            it.writeShort(0xffe1)
            it.writeShort(payload.size + 2)
            it.write(payload)
            it.write(still, 2, still.size - 2)
            it.write(clip)
        }
        return temp.newFile("motion.jpg").also { it.writeBytes(output.toByteArray()) }
    }

    private fun clipBytes() = checkNotNull(javaClass.getResourceAsStream("/metadata/synthetic-location.mp4"))
        .use { it.readBytes() }

    private fun item(file: File, video: Boolean = false) = MediaItem(
        1, Uri.fromFile(file), if (video) "video/mp4" else "image/jpeg", video,
        1, if (video) 400L else 0L, false, "", 0, "", 0, 0, 1, file.name, file.length(),
    )
}

package com.subhashh.lumen.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.ByteBuffer

class VideoLocationTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun signedLociCoordinatesAreReadFromTheMovieUserData() {
        val lat = (-33.8568 * 65_536).toInt()
        val lon = (151.2153 * 65_536).toInt()
        val location = ByteBuffer.allocate(20)
            .putInt(0).putShort(0).put(0).put(0).putInt(lon).putInt(lat).putInt(0).array()
        val movie = box("free", ByteArray(24)) + box("moov", box("udta", box("loci", location)))
        val path = temp.newFile().apply { writeBytes(movie) }
        path.inputStream().use {
            val result = checkNotNull(readLocationBox(it.channel))
            val point = checkNotNull(result.point)
            assertEquals(-33.8568, point.latitude, 0.0001)
            assertEquals(151.2153, point.longitude, 0.0001)
        }
    }

    @Test fun aLocationBoxCannotReadPastTheParent() {
        val malformed = box("loci", ByteArray(20))
        malformed[0] = 1
        val path = temp.newFile().apply { writeBytes(box("moov", box("udta", malformed))) }
        path.inputStream().use { assertNull(readLocationBox(it.channel)) }
    }

    private fun box(type: String, data: ByteArray): ByteArray =
        ByteBuffer.allocate(data.size + 8).putInt(data.size + 8).put(type.toByteArray()).put(data).array()
}

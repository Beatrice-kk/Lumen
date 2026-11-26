package com.subhashh.lumen.ui.map

import android.net.Uri
import com.subhashh.lumen.data.GeoPoint
import com.subhashh.lumen.data.LocatedMedia
import com.subhashh.lumen.data.MediaItem
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PhotoClustersTest {
    @Test fun nearbyPhotosSplitWithZoomWhileIdenticalCoordinatesStayTogether() {
        val beijing = listOf(photo(1, 39.9042, 116.4074), photo(2, 39.905, 116.409), photo(3, 39.9042, 116.4074))
        val shanghai = photo(4, 31.2304, 121.4737)
        val photos = beijing + shanghai
        val wide = clusterPhotos(photos, 5.0, 116.4)
        assertEquals(2, wide.size)
        assertEquals(3L, wide.first().cover.item.id)
        assertEquals(beijing, wide.first().members)
        val close = clusterPhotos(photos, 17.0, 116.4)
        assertEquals(3, close.size)
        assertEquals(listOf(1L, 3L), close.first().members.map { it.item.id })
    }

    @Test fun closestLongitudesAcrossTheDateLineDoNotCenterOnTheOtherSideOfEarth() {
        val cluster = clusterPhotos(listOf(photo(1, 0.0, 179.999), photo(2, 0.0, -179.999)), 3.0, 180.0).single()
        assertEquals(2, cluster.members.size)
        assertEquals(180.0, abs(cluster.point.longitude), 0.001)
    }

    @Test fun largeSyntheticLibraryKeepsEveryMember() {
        val photos = (1L..50_000L).map { id ->
            photo(id, (id % 141 - 70).toDouble(), (id % 359 - 179).toDouble())
        }
        val result = clusterPhotos(photos, 4.0, 0.0)
        assertEquals(photos.size, result.sumOf { it.members.size })
        assertTrue(result.size > 1)
    }

    private fun photo(id: Long, lat: Double, lon: Double) = LocatedMedia(
        MediaItem(id, Uri.EMPTY, "image/jpeg", false, id, 0, false, "", 0, "", 1, 1, 1),
        GeoPoint(lat, lon),
    )
}

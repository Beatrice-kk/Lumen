package com.subhashh.lumen.ui.map

import com.subhashh.lumen.data.GeoPoint
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoMapTest {
    @Test fun openFreeMapUsesWgs84EvenInChina() {
        val locations = listOf(GeoPoint(39.9042, 116.4074), GeoPoint(-33.8568, 151.2153), GeoPoint(0.0, 0.0))
        for (location in locations) {
            val rendered = OpenFreeMap.coordinate(location)
            assertEquals(location.latitude, rendered.latitude, 0.0)
            assertEquals(location.longitude, rendered.longitude, 0.0)
        }
    }
}

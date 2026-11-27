package com.subhashh.lumen.data

import android.content.Context
import android.content.res.Configuration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class ChinaPlacesTest {
    private val base: Context = RuntimeEnvironment.getApplication()
    private val zh = base.createConfigurationContext(Configuration(base.resources.configuration).apply {
        setLocale(Locale.SIMPLIFIED_CHINESE)
    })

    @Test fun namesIncludeTheDistrictAndKnownParentJurisdictions() = runBlocking {
        val locations = mapOf(
            GeoPoint(39.9055, 116.3976) to "北京市 · 东城区",
            GeoPoint(39.9997, 116.3200) to "北京市 · 海淀区",
            GeoPoint(31.2304, 121.4737) to "上海市 · 黄浦区",
            GeoPoint(30.2472, 120.1451) to "浙江省 · 杭州市 · 西湖区",
            GeoPoint(30.6448, 104.0473) to "四川省 · 成都市 · 武侯区",
            GeoPoint(22.5422, 114.0593) to "广东省 · 深圳市 · 福田区",
        )
        for ((point, expected) in locations) assertEquals(expected, PlaceLookup.describe(zh, point))
    }

    @Test fun nearbyPointsOnDifferentSidesOfTheBeijingHebeiBoundaryUseTheirOwnRegions() = runBlocking {
        assertEquals("北京市 · 通州区", PlaceLookup.describe(zh, GeoPoint(39.903, 116.658)))
        assertEquals("河北省 · 廊坊市 · 三河市", PlaceLookup.describe(zh, GeoPoint(39.951, 116.804)))
    }

    @Test fun placesOutsideTheChineseBoundaryUseTheGlobalSourceOrRemainUnknown() = runBlocking {
        val sydney = PlaceLookup.describe(zh, GeoPoint(-33.8568, 151.2153))
        assertTrue(sydney.orEmpty(), sydney.orEmpty().contains("澳大利亚"))
        assertNull(PlaceLookup.describe(zh, GeoPoint(0.0, 0.0)))
        assertNull(PlaceLookup.describe(zh, GeoPoint(31.2573, 121.7921)))
    }

    @Test fun detailLabelKeepsProvinceSeparateAndUsesBundledOutlines() = runBlocking {
        val hangzhou = GeoPoint(30.2472, 120.1451)
        val label = checkNotNull(PlaceLookup.label(zh, hangzhou))
        assertEquals("杭州市 · 西湖区", label.title)
        assertEquals("浙江省", label.subtitle)
        assertTrue(checkNotNull(PlaceLookup.localOutlines(zh, hangzhou)).contains("MultiLineString"))
        assertNull(PlaceLookup.localOutlines(zh, GeoPoint(-33.8568, 151.2153)))
    }
}

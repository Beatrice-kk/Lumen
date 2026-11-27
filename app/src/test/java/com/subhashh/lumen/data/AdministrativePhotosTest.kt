package com.subhashh.lumen.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdministrativePhotosTest {
    private val hangzhou = ChinaPlaces.Name("浙江省", "杭州市", "西湖区")
    private val nanchang = ChinaPlaces.Name("江西省", "南昌市", "西湖区")

    @Test fun matchesNamesAndSuffixesAtEveryKnownLevel() {
        for (query in listOf("杭州", "杭州市", "浙江", "浙江省", "西湖区", "浙江 · 西湖区", "杭州市西湖区")) {
            assertTrue(query, hangzhou.matchesPlaceQuery(query))
        }
        assertTrue(ChinaPlaces.Name("内蒙古自治区", "", "").matchesPlaceQuery("内蒙古"))
        assertTrue(ChinaPlaces.Name("北京市", "", "东城区").matchesPlaceQuery("北京"))
    }

    @Test fun ambiguousDistrictsRequireAParentToDistinguishAndDoNotMatchSubstrings() {
        assertTrue(hangzhou.matchesPlaceQuery("西湖区"))
        assertTrue(nanchang.matchesPlaceQuery("西湖区"))
        assertFalse(nanchang.matchesPlaceQuery("杭州 西湖区"))
        assertFalse(hangzhou.matchesPlaceQuery("杭州的猫"))
        assertFalse(hangzhou.matchesPlaceQuery("西湖景区"))
        assertFalse(hangzhou.matchesPlaceQuery("杭"))
    }
}

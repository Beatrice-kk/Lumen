package com.subhashh.lumen.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchLanguageTest {
    @Test fun identifiesHanQueriesTheEnglishModelCannotInterpret() {
        assertTrue(isHanQueryWithoutLatin("穿红色衣服的人"))
        assertTrue(isHanQueryWithoutLatin("貓！"))
        assertTrue(isHanQueryWithoutLatin("𠀀 2026"))
        assertFalse(isHanQueryWithoutLatin(""))
        assertFalse(isHanQueryWithoutLatin("2026 🐱"))
        assertFalse(isHanQueryWithoutLatin("football"))
        assertFalse(isHanQueryWithoutLatin("机器人 robot"))
    }
}

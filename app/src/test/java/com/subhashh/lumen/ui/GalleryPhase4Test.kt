package com.subhashh.lumen.ui

import android.net.Uri
import com.subhashh.lumen.R
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.ui.search.SearchSection
import com.subhashh.lumen.ui.search.SearchSourceFilter
import com.subhashh.lumen.ui.search.resultsForSource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class GalleryPhase4Test {
    @Test
    fun sourceViewsRetainOverlapsAndKeepTheirOwnOrder() {
        val both = media(1, 300)
        val visual = media(2, 100)
        val ocr = media(3, 500)
        val name = media(4, 600)
        val relatedOnly = media(5, 700)
        val sources = listOf(
            SearchSection(SearchSection.Names, 0, listOf(name, both)),
            SearchSection(SearchSection.Text, 0, listOf(both, ocr)),
            SearchSection(SearchSection.Related, 0, listOf(relatedOnly, both)),
            SearchSection(SearchSection.Smart, 0, listOf(both, visual), mapOf(1L to 0.26f, 2L to 0.32f)),
        )
        assertEquals(listOf(4L, 1L, 3L, 5L, 2L), resultsForSource(sources, SearchSourceFilter.All).items.map { it.id })
        assertEquals(listOf(2L, 1L), resultsForSource(sources, SearchSourceFilter.Visual).items.map { it.id })
        assertEquals(listOf(3L, 1L), resultsForSource(sources, SearchSourceFilter.Ocr).items.map { it.id })
    }

    @Test
    fun chineseHolidaysUseLunarDatesAndRangesUseDeviceTime() {
        val date = LocalDate.of(2026, 11, 27)
        val ranges = galleryDateRanges(date)
        assertEquals(LocalDate.of(2026, 2, 17), ranges.first { it.title == R.string.phase4_spring_festival }.start)
        assertEquals(LocalDate.of(2026, 3, 3), ranges.first { it.title == R.string.phase4_lantern_festival }.start)
        val shanghai = ZoneId.of("Asia/Shanghai")
        val range = GalleryDateRange(0, date, date)
        val before = media(1, Instant.parse("2026-11-26T15:59:59Z").toEpochMilli())
        val first = media(2, Instant.parse("2026-11-26T16:00:00Z").toEpochMilli())
        val next = media(3, Instant.parse("2026-11-27T16:00:00Z").toEpochMilli())
        assertEquals(listOf(2L), range.photos(listOf(before, first, next), shanghai).map { it.id })
    }

    @Test
    fun memorySamplingDropsBurstsAndScreenshotsAndSpansLongerSets() {
        val first = media(1, 0)
        val burst = media(2, 500)
        val shot = media(3, 3500, "Pictures/Screenshots/")
        val keep = media(4, 6000)
        assertEquals(listOf(1L, 4L), representativePhotos(listOf(keep, burst, first, shot, first)).map { it.id })

        val long = (1L..100L).map { media(it, it * 5000) }
        val sampled = representativePhotos(long)
        assertEquals(24, sampled.size)
        assertEquals(1L, sampled.first().id)
        assertEquals(100L, sampled.last().id)
    }

    @Test
    fun cameraAndScreenRecordingClassificationsUsePathsAndMediaType() {
        val camera = media(1, 0, "DCIM/Camera/", video = true)
        val record = media(2, 0, "Movies/Screen recordings/", video = true)
        val image = media(3, 0, "Movies/Screen recordings/")
        assertTrue(camera.isGalleryCamera())
        assertFalse(camera.isScreenRecording())
        assertTrue(record.isScreenRecording())
        assertFalse(record.isGalleryCamera())
        assertFalse(image.isScreenRecording())
    }

    private fun media(id: Long, time: Long, path: String = "DCIM/Camera/", video: Boolean = false) = MediaItem(
        id = id, uri = Uri.parse("content://media/gallery/$id"), mimeType = if (video) "video/mp4" else "image/jpeg",
        isVideo = video, takenAt = time, durationMs = 0, isFavorite = false, relativePath = path, bucketId = 1,
        bucketName = "Camera", width = 1600, height = 1200, modified = 0,
    )
}

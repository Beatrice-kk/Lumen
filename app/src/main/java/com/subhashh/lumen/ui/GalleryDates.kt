package com.subhashh.lumen.ui

import android.icu.util.Calendar
import android.icu.util.ChineseCalendar
import android.icu.util.TimeZone
import androidx.annotation.StringRes
import com.subhashh.lumen.R
import com.subhashh.lumen.data.MediaItem
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

internal data class GalleryDateRange(@StringRes val title: Int, val start: LocalDate, val end: LocalDate) {
    fun photos(items: List<MediaItem>, zone: ZoneId): List<MediaItem> {
        val from = start.atStartOfDay(zone).toInstant().toEpochMilli()
        val until = end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return items.filter { it.takenAt >= from && it.takenAt < until }
    }
}

internal fun galleryDateRanges(today: LocalDate): List<GalleryDateRange> {
    val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val monthStart = today.withDayOfMonth(1)
    val yearStart = today.withDayOfYear(1)
    val festivals = listOf(R.string.phase4_spring_festival to 1, R.string.phase4_lantern_festival to 15)
    return listOf(
        GalleryDateRange(R.string.phase4_last_week, weekStart.minusWeeks(1), weekStart.minusDays(1)),
        GalleryDateRange(R.string.phase4_last_month, monthStart.minusMonths(1), monthStart.minusDays(1)),
        GalleryDateRange(R.string.phase4_this_year, yearStart, today),
        GalleryDateRange(R.string.phase4_last_year, yearStart.minusYears(1), yearStart.minusDays(1)),
    ) + festivals.mapNotNull { (label, lunarDay) ->
        val date = lunarNewYearDay(today.year, lunarDay)?.takeIf { !it.isAfter(today) }
            ?: lunarNewYearDay(today.year - 1, lunarDay)
        date?.let { GalleryDateRange(label, it, it) }
    }
}

private fun lunarNewYearDay(year: Int, day: Int): LocalDate? {
    // Use the Chinese calendar's civil date in China even when the device is in another zone.
    val china = ZoneId.of("Asia/Shanghai")
    val calendar = ChineseCalendar(TimeZone.getTimeZone(china.id))
    val first = LocalDate.of(year, 1, 1)
    for (offset in 0L..89L) {
        val date = first.plusDays(offset)
        calendar.timeInMillis = date.atTime(LocalTime.NOON).atZone(china).toInstant().toEpochMilli()
        if (calendar.get(Calendar.MONTH) == 0 && calendar.get(Calendar.DAY_OF_MONTH) == day &&
            calendar.get(Calendar.IS_LEAP_MONTH) == 0) {
            return date
        }
    }
    return null
}

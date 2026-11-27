package com.subhashh.lumen.ui

import android.content.Context
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.ModelCatalog
import com.subhashh.lumen.ai.ModelDownloads
import com.subhashh.lumen.ai.Person
import com.subhashh.lumen.ai.SmartSearch
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.isScreenshot
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

internal data class GalleryMemory(val key: String, val title: String, val items: List<MediaItem>)

private fun MediaItem.memoryCandidate() = !isVideo && !isScreenshot && width > 0 && height > 0 &&
    mimeType.startsWith("image/") && mimeType != "image/gif"

internal fun representativePhotos(items: List<MediaItem>): List<MediaItem> {
    val timed = items.asSequence().filter { it.memoryCandidate() }.distinctBy { it.id }.sortedBy { it.takenAt }.toList()
    val picked = ArrayList<MediaItem>()
    for (item in timed) {
        val previous = picked.lastOrNull()
        // Same-size captures seconds apart commonly belong to one burst.
        if (previous != null && item.takenAt - previous.takenAt < 2_000 &&
            item.width == previous.width && item.height == previous.height) continue
        picked += item
    }
    val maxPhotos = 24
    if (picked.size <= maxPhotos) return picked
    return List(maxPhotos) { slot -> picked[(slot * (picked.lastIndex.toFloat() / (maxPhotos - 1))).roundToInt()] }
}

internal fun buildMemories(
    context: Context,
    library: List<MediaItem>,
    cities: List<GalleryPlace>,
    people: List<Pair<Person, MediaItem>>,
    themes: Map<String, List<MediaItem>>,
): List<GalleryMemory> {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val candidates = library.filter { it.memoryCandidate() }
    val byId = candidates.associateBy { it.id }
    val memories = ArrayList<GalleryMemory>()
    val seen = HashSet<Set<Long>>()
    fun add(key: String, title: String, items: List<MediaItem>) {
        val selected = representativePhotos(items.filter { byId[it.id]?.modified == it.modified && byId[it.id]?.uri == it.uri })
        if (selected.size >= 3 && seen.add(selected.mapTo(HashSet()) { it.id })) memories += GalleryMemory(key, title, selected)
    }
    fun period(key: String, label: Int, start: LocalDate, end: LocalDate) {
        add(key, context.getString(label), GalleryDateRange(label, start, end).photos(candidates, zone))
    }
    val lastYear = today.minusYears(1)
    period("anniversary", R.string.phase4_memory_last_today, lastYear, lastYear)
    period("last-year-month", R.string.phase4_memory_last_month, lastYear.withDayOfMonth(1), lastYear.withDayOfMonth(lastYear.lengthOfMonth()))
    period("week", R.string.phase4_memory_this_week, today.minusDays(6), today)
    val monthFormat = DateTimeFormatter.ofPattern(
        android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMMyyyy"), Locale.getDefault(),
    )
    candidates.asReversed().groupBy { LocalDate.ofEpochDay(captureDay(it, zone)).withDayOfMonth(1) }
        .entries.take(3).forEach { (month, items) -> add("month:$month", monthFormat.format(month), items) }
    for (city in cities.take(5)) {
        add("city:${city.title}", context.getString(R.string.phase4_memory_city, city.title), city.photos.map { it.item })
    }
    for ((person, _) in people.filter { !it.first.hidden && !it.first.name.isNullOrBlank() }.take(5)) {
        add("person:${person.id}", context.getString(R.string.phase4_memory_person, person.name), person.mediaIds.mapNotNull(byId::get))
    }
    val home = cities.firstOrNull()?.title
    for (city in cities.filter { it.title != home }.take(4)) {
        val days = city.photos.groupBy { captureDay(it.item, zone) }.toSortedMap()
        val trip = days.entries.zipWithNext().lastOrNull { (first, second) -> second.key - first.key == 1L }
        if (trip != null) add("trip:${city.title}", context.getString(R.string.phase4_memory_trip, city.title),
            (trip.first.value + trip.second.value).map { it.item })
    }
    for ((label, term) in galleryKinds.distinctBy { it.second }) {
        if (term in memoryThemeWords) add("theme:$term", context.getString(label), themes[term].orEmpty())
    }
    return memories
}

private val memoryThemeWords = mapOf(
    "food" to listOf("food", "美食", "料理"),
    "campus" to listOf("campus", "校园", "学校"),
    "pets" to listOf("pets", "宠物"),
    "landscape" to listOf("landscape", "风景"),
)

internal suspend fun describedMemory(
    context: Context,
    description: String,
    library: List<MediaItem>,
    cities: List<GalleryPlace>,
    people: List<Pair<Person, MediaItem>>,
    themes: Map<String, List<MediaItem>>,
): GalleryMemory? {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val query = description.trim().lowercase(Locale.ROOT)
    if (query.isEmpty()) return null
    val candidates = library.filter { it.memoryCandidate() }
    var remaining = " $query "
    val date = galleryDateRanges(today).firstOrNull { range ->
        val label = context.getString(range.title).lowercase(Locale.ROOT)
        val matches = remaining.contains(label)
        if (matches) remaining = remaining.replace(label, " ")
        matches
    }
    val recent = Regex("""最近|\brecent(?:ly)?\b|\bpast week\b""")
    val isRecent = date == null && recent.containsMatchIn(remaining)
    if (isRecent) remaining = recent.replace(remaining, " ")
    val city = cities.firstOrNull { place ->
        val name = place.title.lowercase(Locale.ROOT)
        val alias = name.removeSuffix("市").removeSuffix("地区")
        val found = remaining.contains(name) || (alias.length >= 2 && remaining.contains(alias))
        if (found) remaining = remaining.replace(name, " ").replace(alias, " ")
        found
    }
    val named = people.mapNotNull { (person, _) -> person.name?.lowercase(Locale.ROOT)?.let { it to person } }
        .sortedByDescending { it.first.length }.filter { (name, _) ->
            val found = name.isNotBlank() && (if (isHanQueryWithoutLatin(name)) name in remaining
                else Regex("""\b${Regex.escape(name)}\b""").containsMatchIn(remaining))
            if (found) remaining = remaining.replace(name, " ")
            found
        }.map { it.second }
    val theme = memoryThemeWords.entries.firstOrNull { (_, words) ->
        val match = words.firstOrNull { it in remaining }
        if (match != null) remaining = remaining.replace(match, " ")
        match != null
    }?.key
    val understood = date != null || isRecent || city != null || named.isNotEmpty() || theme != null
    val leftover = remaining.replace(
        Regex("""\b(?:me|my|and|with|photos?|in|at|from|of|the|taken|trip|memories|memory)\b|我和|我|在|的|照片|回忆|旅行|拍摄|[\p{P}\s]"""), "",
    )
    if (understood && leftover.isNotEmpty()) return null
    var matches = when {
        date != null -> date.photos(candidates, zone)
        isRecent -> GalleryDateRange(0, today.minusDays(6), today).photos(candidates, zone)
        else -> candidates
    }
    if (city != null) {
        val ids = city.photos.mapTo(HashSet()) { it.item.id }
        matches = matches.filter { it.id in ids }
    }
    if (named.isNotEmpty()) matches = matches.filter { item -> named.all { item.id in it.mediaIds } }
    if (theme != null || !understood) {
        val term = theme ?: query
        val cached = themes[term]
        val ids = if (cached != null) cached.mapTo(HashSet()) { it.id } else {
            val model = ModelDownloads.installed(context) ?: return null
            if (model == ModelCatalog.Fast && isHanQueryWithoutLatin(term)) return null
            SmartSearch.searchSources(context, term, refineSubjects = false)?.visualHits.orEmpty().mapTo(HashSet()) { it.mediaId }
        }
        matches = matches.filter { it.id in ids }
    }
    val selected = representativePhotos(matches)
    return if (selected.size >= 3) GalleryMemory("custom", description.trim(), selected) else null
}

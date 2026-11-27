package com.subhashh.lumen.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.subhashh.lumen.data.AdministrativePhotos
import com.subhashh.lumen.data.LocatedMedia
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.PlaceLookup
import com.subhashh.lumen.data.hasMediaLocationPermission
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class GalleryPlace(val title: String, val photos: List<LocatedMedia>, val otherCities: Int = 0)

internal fun captureDay(item: MediaItem, zone: ZoneId): Long =
    Instant.ofEpochMilli(item.takenAt).atZone(zone).toLocalDate().toEpochDay()

@Composable
internal fun MainState.cachedAdministrativePhotos(
    library: List<MediaItem>?,
    enabled: Boolean,
): List<AdministrativePhotos> {
    var allowed by remember { mutableStateOf(hasMediaLocationPermission(context)) }
    LifecycleResumeEffect(Unit) {
        allowed = hasMediaLocationPermission(context)
        onPauseOrDispose { allowed = false }
    }
    val revision by photoLocationCache.folderChanges.collectAsState()
    val groups by key(library, allowed, revision, enabled) {
        produceState(emptyList<AdministrativePhotos>()) {
            if (!enabled || !allowed || library == null) return@produceState
            value = try {
                PlaceLookup.groupChineseMedia(context, photoLocationCache.cached(library).located)
            } catch (_: java.io.IOException) {
                emptyList()
            } catch (_: android.database.sqlite.SQLiteException) {
                emptyList()
            }
        }
    }
    return groups
}

internal fun cityGroups(groups: List<AdministrativePhotos>): List<GalleryPlace> =
    groups.groupBy { it.name.city.ifBlank { it.name.province } }
        .filterKeys { it.isNotBlank() }
        .map { (city, areas) ->
            GalleryPlace(city, areas.flatMap { it.photos }.sortedByDescending { it.item.takenAt })
        }
        .sortedByDescending { it.photos.size }

@Composable
internal fun timelinePlaces(groups: List<AdministrativePhotos>, items: List<MediaItem>, enabled: Boolean): Map<Long, GalleryPlace> {
    val locations by key(groups, items, enabled) {
        produceState(emptyMap<Long, GalleryPlace>()) {
            if (!enabled || groups.isEmpty()) return@produceState
            value = withContext(Dispatchers.Default) {
                val zone = ZoneId.systemDefault()
                val visible = items.mapTo(HashSet()) { it.id }
                val days = HashMap<Long, MutableMap<String, MutableList<LocatedMedia>>>()
                for ((city, photos) in cityGroups(groups)) {
                    for (photo in photos) {
                        if (photo.item.id !in visible) continue
                        days.getOrPut(captureDay(photo.item, zone), ::linkedMapOf)
                            .getOrPut(city, ::arrayListOf).add(photo)
                    }
                }
                days.mapValues { (_, places) ->
                    val top = places.maxBy { it.value.size }
                    GalleryPlace(top.key, top.value, places.size - 1)
                }
            }
        }
    }
    return locations
}

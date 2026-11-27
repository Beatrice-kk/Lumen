package com.subhashh.lumen.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.subhashh.lumen.R
import com.subhashh.lumen.ai.Person
import com.subhashh.lumen.data.CollectionKeys
import com.subhashh.lumen.data.MediaCollection
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.MediaThumbnail
import com.subhashh.lumen.data.isScreenshot
import com.subhashh.lumen.ui.collections.DocumentKinds
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.people.FaceAvatar
import com.subhashh.lumen.ui.theme.Lumen
import java.util.Locale

internal const val AllPhotosAlbum = "cn-photos"
internal const val DateAlbum = "cn-date"
internal const val CameraAlbum = "cn-camera"
internal const val RecordingsAlbum = "cn-recordings"
internal const val MotionAlbum = "cn-motion"
internal const val AllFolders = "cn-albums"
internal const val AppFolders = "cn-app-albums"
internal const val ThingGroups = "cn-things"

internal val galleryKinds = listOf(
    R.string.phase4_food to "food",
    R.string.phase4_animals to "animals",
    R.string.phase4_plants to "plants",
    R.string.phase4_landscapes to "landscape",
    R.string.phase4_buildings to "buildings",
    R.string.phase4_vehicles to "vehicles",
    R.string.phase4_documents to "document",
    R.string.phase4_ids to "identity document",
    R.string.phase4_bank_card to "bank card",
    R.string.phase4_business_card to "business card",
    R.string.phase4_campus to "campus",
    R.string.phase4_pets to "pets",
) + DocumentKinds

internal fun MediaItem.isScreenRecording(): Boolean = isVideo && relativePath
    .lowercase(Locale.ROOT).split('/').any { part ->
        part.replace(" ", "").replace("_", "").replace("-", "") in
            setOf("screenrecord", "screenrecords", "screenrecording", "screenrecordings", "screenrecorder") ||
            part == "屏幕录制"
    }

internal fun MediaItem.isGalleryCamera(): Boolean = !isScreenshot && !isScreenRecording() &&
    relativePath.lowercase(Locale.ROOT).split('/').let { parts ->
        parts.firstOrNull() == "dcim" && parts.getOrNull(1) in setOf("", "camera", "live", "opencamera", "100andro")
    }

internal fun MediaCollection.isAppAlbum(managed: Set<String>): Boolean {
    if (pinned || customCover || relativePath in managed) return false
    val parts = relativePath.lowercase(Locale.ROOT).trim('/').split('/')
    if (parts.take(2) == listOf("android", "media")) return parts.getOrNull(2)?.contains('.') == true
    return parts.firstOrNull() in setOf("tencent", "netease") ||
        (parts.firstOrNull() in setOf("pictures", "movies", "download", "dcim") &&
            parts.getOrNull(1) in setOf("weixin", "wechat", "douyin", "tiktok", "baidunetdisk", "baiduyun", "chrome", "browser", "qq"))
}

@Composable
internal fun GalleryCover(item: MediaItem?, modifier: Modifier = Modifier) {
    Box(modifier.background(Lumen.colors.field), contentAlignment = Alignment.Center) {
        if (item == null) {
            Icon(LumenIcons.Image, contentDescription = null, tint = Lumen.colors.secondary)
        } else {
            AsyncImage(
                model = MediaThumbnail(item.uri),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
internal fun GalleryAlbums(
    all: MediaCollection,
    utilities: List<MediaCollection>,
    camera: MediaCollection,
    recordings: MediaCollection,
    folders: List<MediaCollection>,
    apps: List<MediaCollection>,
    people: List<Pair<Person, MediaItem>>,
    places: List<GalleryPlace>,
    things: Map<String, List<MediaItem>>,
    motionCount: Int?,
    lockSet: Boolean,
    state: LazyListState,
    contentPadding: PaddingValues,
    onOpen: (String) -> Unit,
    toolbar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val favorite = utilities.first { it.key == CollectionKeys.Favorites }
    val video = utilities.first { it.key == CollectionKeys.Videos }
    val screenshots = utilities.first { it.key == CollectionKeys.Screenshots }
    val trash = utilities.first { it.key == CollectionKeys.RecentlyDeleted }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item("toolbar") { toolbar() }
        item("covers") {
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HeroAlbum(all, Modifier.weight(1.18f), onOpen)
                HeroAlbum(favorite, Modifier.weight(1f), onOpen)
            }
        }
        item("quick") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AlbumShortcut(camera, LumenIcons.Camera, Modifier.weight(1f), onOpen)
                    AlbumShortcut(video, LumenIcons.Video, Modifier.weight(1f), onOpen)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AlbumShortcut(screenshots, LumenIcons.Screenshot, Modifier.weight(1f), onOpen)
                    AlbumShortcut(recordings, LumenIcons.LiveText, Modifier.weight(1f), onOpen)
                }
            }
        }
        item("folders") { AlbumStrip(R.string.phase4_my_albums, folders, { onOpen(AllFolders) }, onOpen) }
        if (apps.isNotEmpty()) item("apps") { AlbumStrip(R.string.phase4_app_albums, apps, { onOpen(AppFolders) }, onOpen) }
        item("smart") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GallerySectionHeading(R.string.phase4_classes)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(
                        Modifier.weight(1f).clip(Lumen.shapes.card).background(Lumen.colors.card)
                            .clickable { onOpen(CollectionKeys.People) }.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.main_people), fontWeight = Lumen.type.emphasis)
                        Text("${people.size}", color = Lumen.colors.secondary, fontSize = 13.sp)
                        people.take(6).chunked(3).forEach { faces ->
                            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                faces.forEach { (person, cover) -> FaceAvatar(person, cover, Modifier.weight(1f, fill = false).size(34.dp)) }
                            }
                        }
                    }
                    Column(Modifier.weight(1.35f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmartTile(R.string.phase4_things, things.size.takeIf { it > 0 },
                            things.values.firstOrNull()?.firstOrNull(), LumenIcons.Filters) { onOpen(ThingGroups) }
                        SmartTile(R.string.collections_places, places.size,
                            places.firstOrNull()?.photos?.firstOrNull()?.item, LumenIcons.Location) { onOpen(CollectionKeys.Places) }
                    }
                }
            }
        }
        item("utilities") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GallerySectionHeading(R.string.phase4_more)
                Column(Modifier.clip(Lumen.shapes.card).background(Lumen.colors.card)) {
                    GalleryUtility(LumenIcons.Repeat, stringResource(R.string.phase4_motion), motionCount) { onOpen(MotionAlbum) }
                    GalleryUtility(if (lockSet) LumenIcons.Lock else LumenIcons.Hide, stringResource(R.string.main_hidden), null) {
                        onOpen(CollectionKeys.Hidden)
                    }
                    GalleryUtility(LumenIcons.Delete, trash.title, trash.count) { onOpen(trash.key) }
                }
            }
        }
    }
}

@Composable
internal fun GallerySectionHeading(@StringRes title: Int, modifier: Modifier = Modifier) {
    Text(stringResource(title), style = Lumen.type.sectionTitle.copy(fontSize = 19.sp), modifier = modifier)
}

@Composable
private fun HeroAlbum(album: MediaCollection, modifier: Modifier, onOpen: (String) -> Unit) {
    Box(modifier.heightIn(min = 142.dp).clip(RoundedCornerShape(22.dp)).clickable { onOpen(album.key) }) {
        GalleryCover(album.cover, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCE10131A)))))
        Column(Modifier.align(Alignment.BottomStart).padding(12.dp)) {
            Text(album.title, color = Color.White, fontWeight = Lumen.type.strong)
            Text("${album.count}", color = Color(0xFFE7E9EF), fontSize = 13.sp)
        }
    }
}

@Composable
private fun AlbumShortcut(album: MediaCollection, icon: ImageVector, modifier: Modifier, onOpen: (String) -> Unit) {
    Box(modifier.clip(Lumen.shapes.card).background(Lumen.colors.card)) {
        GalleryUtility(icon, album.title, album.count) { onOpen(album.key) }
    }
}

@Composable
private fun GalleryUtility(icon: ImageVector, title: String, count: Int?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Lumen.colors.accent, modifier = Modifier.size(21.dp))
        Text(title, modifier = Modifier.weight(1f), fontSize = 14.sp)
        if (count != null) Text(count.toString(), color = Lumen.colors.secondary, fontSize = 12.sp)
    }
}

@Composable
private fun AlbumStrip(
    @StringRes title: Int,
    albums: List<MediaCollection>,
    onAll: () -> Unit,
    onOpen: (String) -> Unit,
) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            GallerySectionHeading(title, Modifier.weight(1f))
            TextButton(onClick = onAll) { Text(stringResource(R.string.phase4_manage_albums)) }
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(albums, key = { it.key }) { album ->
                Column(Modifier.width(112.dp).clickable { onOpen(album.key) }, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    GalleryCover(album.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(Lumen.shapes.cover))
                    Text(album.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(album.count.toString(), color = Lumen.colors.secondary, fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun SmartTile(@StringRes title: Int, count: Int?, cover: MediaItem?, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(Lumen.shapes.card).background(Lumen.colors.card).clickable(onClick = onClick).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(title), fontWeight = Lumen.type.emphasis)
            if (count != null) Text(count.toString(), color = Lumen.colors.secondary, fontSize = 13.sp)
        }
        if (cover == null) Icon(icon, null, tint = Lumen.colors.accent, modifier = Modifier.size(34.dp))
        else GalleryCover(cover, Modifier.size(40.dp).clip(Lumen.shapes.field))
    }
}

@Composable
internal fun GalleryThings(
    things: Map<String, List<MediaItem>>,
    contentPadding: PaddingValues,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
) {
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { GallerySectionHeading(R.string.phase4_things) }
        if (things.isEmpty()) {
            item {
                Text(stringResource(R.string.phase4_things_empty), color = Lumen.colors.secondary)
                TextButton(onClick = onSettings) { Text(stringResource(R.string.common_settings)) }
            }
        }
        items(galleryKinds.distinctBy { it.second }.filter { it.second in things }, key = { it.second }) { (label, query) ->
            val media = things.getValue(query)
            SmartTile(label, media.size, media.firstOrNull(), LumenIcons.Filters) { onOpen(query) }
        }
    }
}

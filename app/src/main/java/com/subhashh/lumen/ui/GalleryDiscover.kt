package com.subhashh.lumen.ui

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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.subhashh.lumen.R
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.MediaThumbnail
import com.subhashh.lumen.data.edit.PhotoEdit
import com.subhashh.lumen.data.edit.PhotoFilter
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.Lumen

internal const val CutoutAlbum = "cn-cutout"
internal const val EditPhotosAlbum = "cn-edit-photos"
internal const val EditVideosAlbum = "cn-edit-videos"

@Composable
internal fun GalleryDiscover(
    memories: List<GalleryMemory>,
    preview: MediaItem?,
    state: LazyListState,
    contentPadding: PaddingValues,
    description: String,
    onDescriptionChange: (String) -> Unit,
    pending: Boolean,
    failed: Boolean,
    onPlay: (GalleryMemory) -> Unit,
    onGenerate: () -> Unit,
    onCollection: (String) -> Unit,
    onFilterEdit: (MediaItem, PhotoFilter) -> Unit,
    toolbar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val generate = {
        keyboard?.hide()
        onGenerate()
    }
    val inset = PaddingValues(horizontal = 16.dp)
    LazyColumn(
        modifier.fillMaxSize().imePadding(), state = state, contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item("toolbar") { toolbar() }
        item("memories") { GallerySectionHeading(R.string.phase4_memories, Modifier.padding(horizontal = 16.dp)) }
        if (memories.isNotEmpty()) item("cards") {
            LazyRow(contentPadding = inset, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(memories, key = { it.key }) { memory ->
                    Box(
                        Modifier.fillParentMaxWidth(0.86f).aspectRatio(1.35f).clip(RoundedCornerShape(22.dp))
                            .clickable { onPlay(memory) },
                    ) {
                        GalleryCover(memory.items[memory.items.lastIndex / 2], Modifier.matchParentSize())
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE0161820)))))
                        Row(
                            Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                                Icon(LumenIcons.Play, stringResource(R.string.viewer_play), tint = Color(0xFF252932))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(memory.title, color = Color.White, fontSize = 19.sp, fontWeight = Lumen.type.strong, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(pluralStringResource(R.plurals.main_item_count, memory.items.size, memory.items.size), color = Color(0xFFE1E3EC), fontSize = 13.sp)
                            }
                        }
                    }
                }
            }
        } else item("empty") {
            Text(stringResource(R.string.phase4_memory_empty), color = Lumen.colors.secondary, modifier = Modifier.padding(horizontal = 16.dp))
        }
        item("describe") {
            Column(
                Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(Lumen.shapes.card)
                    .background(Lumen.colors.card).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = description,
                    onValueChange = { onDescriptionChange(it.take(120)) },
                    label = { Text(stringResource(R.string.phase4_describe)) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { if (description.isNotBlank() && !pending) generate() }),
                    singleLine = true,
                    shape = Lumen.shapes.field,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (pending || failed) Text(
                        stringResource(if (pending) R.string.phase4_memory_working else R.string.phase4_memory_no_match),
                        color = Lumen.colors.secondary, modifier = Modifier.weight(1f), fontSize = 13.sp,
                    ) else Box(Modifier.weight(1f))
                    Button(onClick = generate, enabled = description.isNotBlank() && !pending, shape = Lumen.shapes.field) {
                        Text(stringResource(R.string.phase4_generate_memory))
                    }
                }
            }
        }
        item("tools") {
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GallerySectionHeading(R.string.phase4_tools)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiscoverTool(R.string.phase4_edit_photos, LumenIcons.Edit, Modifier.weight(1f)) { onCollection(EditPhotosAlbum) }
                    DiscoverTool(R.string.phase4_edit_videos, LumenIcons.Video, Modifier.weight(1f)) { onCollection(EditVideosAlbum) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DiscoverTool(R.string.phase4_motion, LumenIcons.Repeat, Modifier.weight(1f)) { onCollection(MotionAlbum) }
                    DiscoverTool(R.string.phase4_cutout, LumenIcons.Crop, Modifier.weight(1f)) { onCollection(CutoutAlbum) }
                }
            }
        }
        if (preview != null) item("filter") {
            var selected by rememberSaveable { mutableStateOf(PhotoFilter.None) }
            val presets = listOf(
                PhotoFilter.None to R.string.phase4_filter_original,
                PhotoFilter.Mono to R.string.phase4_filter_mono,
                PhotoFilter.Warm to R.string.editor_filter_warm,
                PhotoFilter.Vivid to R.string.phase4_filter_vivid,
            )
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                GallerySectionHeading(R.string.phase4_filters)
                Column(Modifier.clip(Lumen.shapes.card).background(Lumen.colors.card)) {
                    FilterPhoto(preview, selected, Modifier.fillMaxWidth().aspectRatio(1.7f))
                    LazyRow(
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        items(presets, key = { it.first.name }) { (filter, label) ->
                            Column(
                                Modifier.clip(Lumen.shapes.field).clickable { selected = filter }.padding(4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                FilterPhoto(preview, filter, Modifier.size(50.dp).clip(Lumen.shapes.field))
                                Text(stringResource(label), color = if (filter == selected) Lumen.colors.accent else Lumen.colors.text, fontSize = 12.sp)
                            }
                        }
                    }
                    TextButton(onClick = { onFilterEdit(preview, selected) }, modifier = Modifier.align(Alignment.End)) {
                        Text(stringResource(R.string.phase4_edit_photos))
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscoverTool(title: Int, icon: ImageVector, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.clip(Lumen.shapes.card).background(Lumen.colors.card).clickable(onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Lumen.colors.accent, modifier = Modifier.size(22.dp))
        Text(stringResource(title), fontSize = 14.sp)
    }
}

@Composable
private fun FilterPhoto(item: MediaItem, filter: PhotoFilter, modifier: Modifier) {
    val color = remember(filter) { PhotoEdit(filter = filter).colorMatrix()?.let { ColorFilter.colorMatrix(ColorMatrix(it)) } }
    AsyncImage(MediaThumbnail(item.uri), null, modifier, contentScale = ContentScale.Crop, colorFilter = color)
}

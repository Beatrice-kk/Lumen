package com.subhashh.lumen.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subhashh.lumen.R
import com.subhashh.lumen.ui.components.LumenTab
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.library.ZoomLevel
import com.subhashh.lumen.ui.theme.Lumen

@Composable
internal fun GalleryTabBar(selected: LumenTab, onSelect: (LumenTab) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(Lumen.colors.card).navigationBarsPadding()) {
        HorizontalDivider(color = Lumen.colors.divider)
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for (tab in LumenTab.entries) {
                val active = tab == selected
                val tint = if (active) Lumen.colors.accent else Lumen.colors.secondary
                Column(
                    Modifier.weight(1f).selectable(active, role = Role.Tab, onClick = { onSelect(tab) })
                        .padding(vertical = 8.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
                    Text(stringResource(tab.galleryLabel), color = tint, fontSize = 12.sp)
                    Box(Modifier.size(width = 18.dp, height = 2.dp)
                        .background(if (active) tint else Color.Transparent, RoundedCornerShape(1.dp)))
                }
            }
        }
    }
}

private val LumenTab.galleryLabel: Int get() = when (this) {
    LumenTab.Library -> R.string.phase4_photos
    LumenTab.Collections -> R.string.phase4_albums
    LumenTab.Discover -> R.string.phase4_discover
}

@Composable
internal fun MainState.GalleryToolbar(onSearch: () -> Unit, modifier: Modifier = Modifier) {
    var showMenu by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().heightIn(min = 62.dp).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(tab.galleryLabel), style = Lumen.type.screenTitle, modifier = Modifier.weight(1f))
        if (tab == LumenTab.Collections) {
            IconButton(onClick = { albumNameRequest = AlbumNameRequest(album = null) }) {
                Icon(LumenIcons.Add, stringResource(R.string.main_new_album_ellipsis))
            }
        }
        IconButton(onClick = onSearch) {
            Icon(LumenIcons.Search, stringResource(R.string.common_search))
        }
        Box {
            IconButton(onClick = { showMenu = true }) {
                Icon(LumenIcons.More, stringResource(R.string.main_view_options))
            }
            DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                if (tab == LumenTab.Library) {
                    val dateOptions = listOf(
                        ZoomLevel.All to R.string.phase4_date_all,
                        ZoomLevel.Months to R.string.main_section_months,
                        ZoomLevel.Years to R.string.phase4_browse_dates,
                    )
                    for ((level, label) in dateOptions) {
                        DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                            zoomLevel = level
                            showMenu = false
                        })
                    }
                }
                if (tab == LumenTab.Collections) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.main_album_options)) }, onClick = {
                        showMenu = false
                        collectionsMenuOpen = true
                    })
                }
                DropdownMenuItem(text = { Text(stringResource(R.string.common_settings)) }, onClick = {
                    showMenu = false
                    settingsPage = SettingsMain
                })
            }
        }
    }
}

internal fun MainState.openGallerySearch() {
    searchQuery = ""
    searchFilter = com.subhashh.lumen.ui.search.SearchSourceFilter.All
    focusSearch = false
    searching = true
}

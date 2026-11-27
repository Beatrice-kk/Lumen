package com.subhashh.lumen.ui.map

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.subhashh.lumen.R
import com.subhashh.lumen.data.GeoPoint
import com.subhashh.lumen.data.GridThumbnail
import com.subhashh.lumen.data.LocatedMedia
import com.subhashh.lumen.data.LocationFolder
import com.subhashh.lumen.data.MediaItem
import com.subhashh.lumen.data.PhotoLocationCache
import com.subhashh.lumen.data.PhotoLocationSnapshot
import com.subhashh.lumen.data.PlaceLookup
import com.subhashh.lumen.data.hasMediaLocationPermission
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.theme.LocalDarkTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun PhotoPlacesScreen(
    library: List<MediaItem>?,
    cache: PhotoLocationCache,
    active: Boolean,
    onlineMaps: Boolean,
    initialCamera: CameraPosition?,
    onCamera: (CameraPosition) -> Unit,
    onOpen: (List<LocatedMedia>) -> Unit,
    top: Dp,
    bottom: Dp,
) {
    val context = LocalContext.current
    var foreground by remember { mutableStateOf(false) }
    var allowed by remember { mutableStateOf(hasMediaLocationPermission(context)) }
    var folders by remember { mutableStateOf(LocationFolder.granted(context)) }
    var folderRevision by remember { mutableIntStateOf(0) }
    var addedFolder by remember { mutableStateOf(false) }
    var manageFolders by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    var clearFailed by remember { mutableStateOf(false) }
    var folderError by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        foreground = true
        allowed = hasMediaLocationPermission(context)
        folders = LocationFolder.granted(context)
        onPauseOrDispose { foreground = false }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = hasMediaLocationPermission(context)
    }
    val chooseFolder = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { response ->
        val uri = response.data?.data
        if (uri != null) {
            val saved = runCatching { LocationFolder.remember(context, uri) }.getOrDefault(false)
            folderError = !saved
            if (saved) {
                folders = LocationFolder.granted(context)
                addedFolder = true
                folderRevision++
            }
        }
    }
    val addFolder = {
        manageFolders = false
        chooseFolder.launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
        ))
    }
    val title = stringResource(R.string.collections_places)
    Column(
        Modifier.fillMaxSize().padding(top = top, bottom = bottom),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(vertical = 8.dp))
        if (active && foreground) {
            if (allowed && library != null) {
                key(library, folderRevision) {
                    PlacesContent(library, cache, onlineMaps, initialCamera, onCamera, onOpen,
                        folders.isNotEmpty(), addedFolder, { addedFolder = false }, { manageFolders = true })
                }
            } else if (!allowed) {
                PlacesMessage(stringResource(R.string.places_location_needed)) {
                    Button(onClick = { permission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
                        Text(stringResource(R.string.common_allow))
                    }
                    TextButton(onClick = { manageFolders = true }) {
                        Text(stringResource(R.string.places_recover))
                    }
                }
            } else {
                CircularProgressIndicator(Modifier.padding(24.dp))
            }
        }
    }
    if (manageFolders) AlertDialog(
        onDismissRequest = { manageFolders = false },
        title = { Text(stringResource(R.string.places_recover)) },
        text = {
            Column {
                Text(stringResource(R.string.places_recover_description))
                if (folderError) Text(stringResource(R.string.places_folder_unsupported))
                for (folder in folders) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(folder.label, Modifier.weight(1f))
                        TextButton(onClick = {
                            runCatching {
                                context.contentResolver.releasePersistableUriPermission(folder.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                            folders = LocationFolder.granted(context)
                            folderRevision++
                        }) { Text(stringResource(R.string.common_remove)) }
                    }
                }
                TextButton(onClick = {
                    manageFolders = false
                    clearFailed = false
                    confirmClear = true
                }) { Text(stringResource(R.string.places_clear_recovery)) }
            }
        },
        confirmButton = {
            if (allowed) TextButton(onClick = addFolder) {
                Text(stringResource(R.string.places_authorize_folder))
            }
        },
        dismissButton = { TextButton(onClick = { manageFolders = false }) { Text(stringResource(R.string.common_cancel)) } },
    )
    if (confirmClear) AlertDialog(
        onDismissRequest = { if (!clearing) confirmClear = false },
        title = { Text(stringResource(R.string.places_clear_recovery)) },
        text = {
            Column {
                Text(stringResource(R.string.places_clear_recovery_description))
                if (clearFailed) Text(stringResource(R.string.places_clear_recovery_failed))
            }
        },
        confirmButton = {
            TextButton(enabled = !clearing, onClick = {
                clearing = true
                clearFailed = false
                scope.launch {
                    try {
                        cache.clearFolderRecovery()
                        addedFolder = false
                        folderRevision++
                        confirmClear = false
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: android.database.sqlite.SQLiteException) {
                        clearFailed = true
                    } finally {
                        clearing = false
                    }
                }
            }) { Text(stringResource(R.string.places_clear_recovery_confirm)) }
        },
        dismissButton = {
            TextButton(enabled = !clearing, onClick = { confirmClear = false }) {
                Text(stringResource(R.string.common_cancel))
            }
        },
    )
}

@Composable
private fun PlacesContent(
    library: List<MediaItem>,
    cache: PhotoLocationCache,
    onlineMaps: Boolean,
    initialCamera: CameraPosition?,
    onCamera: (CameraPosition) -> Unit,
    onOpen: (List<LocatedMedia>) -> Unit,
    hasFolders: Boolean,
    recoverOnEntry: Boolean,
    onRecoveryStarted: () -> Unit,
    onManageFolders: () -> Unit,
) {
    var listing by remember { mutableStateOf(false) }
    var request by remember { mutableIntStateOf(0) }
    var scanning by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var failed by remember { mutableStateOf(false) }
    val recovery by cache.recoveryReport.collectAsState()
    var recovering by remember { mutableStateOf(false) }
    var recoveryFailed by remember { mutableStateOf(false) }
    var showReport by remember { mutableStateOf(false) }
    val startRecovery = {
        request = 0
        recoveryFailed = false
        recovering = true
    }
    if (recoverOnEntry) LaunchedEffect(Unit) {
        startRecovery()
        onRecoveryStarted()
    }
    LaunchedEffect(recovering) {
        if (recovering) {
            try {
                cache.recoverFolders(library) {}
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                recoveryFailed = true
            }
            recovering = false
        }
    }
    val folderChanges by cache.folderChanges.collectAsState()
    val snapshot by produceState<PhotoLocationSnapshot?>(null, request, folderChanges.takeIf { request == 0 }) {
        try {
            failed = false
            value = if (request == 0) cache.cached(library)
            else cache.scan(library) { done, total -> scanning = done to total }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failed = true
        } finally {
            scanning = null
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        TextButton(onClick = onManageFolders, enabled = !recovering) { Text(stringResource(R.string.places_recover)) }
        if (hasFolders && !recovering && scanning == null) {
            TextButton(onClick = startRecovery) { Text(stringResource(R.string.places_recover_start)) }
        }
    }
    if (recoveryFailed) {
        Text(stringResource(R.string.places_scan_failed), modifier = Modifier.padding(horizontal = 16.dp))
    }
    val report = recovery
    if (recovering || report != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val progress = if (report == null) stringResource(R.string.places_loading)
            else stringResource(R.string.places_recover_progress, report.processed, report.candidates, report.recovered)
            Text(progress, Modifier.weight(1f))
            if (recovering) TextButton(onClick = { recovering = false }) { Text(stringResource(R.string.common_cancel)) }
            else TextButton(onClick = { showReport = true }) { Text(stringResource(R.string.common_details)) }
        }
        if (showReport && report != null && !recovering) AlertDialog(
            onDismissRequest = { showReport = false },
            title = { Text(stringResource(R.string.places_recover)) },
            text = { Text(stringResource(R.string.places_recover_report, report.existing, report.absent, report.incomplete,
                report.denied, report.unmatched, report.failed)) },
            confirmButton = { TextButton(onClick = { showReport = false }) { Text(stringResource(R.string.common_done)) } },
        )
    }
    val result = snapshot
    if (result == null || result.located.isEmpty()) {
        val progress = scanning
        val body = when {
            failed -> stringResource(R.string.places_scan_failed)
            progress != null -> stringResource(R.string.places_scan_progress, progress.first, progress.second)
            result == null -> stringResource(R.string.places_loading)
            result.remaining > 0 -> stringResource(R.string.places_scan_description)
            else -> stringResource(R.string.places_empty)
        }
        PlacesMessage(body) {
            if (progress != null || (result == null && !failed)) {
                CircularProgressIndicator()
                if (progress != null) TextButton(onClick = { request = 0 }) {
                    Text(stringResource(R.string.common_cancel))
                }
            } else if (!recovering && (failed || (result?.remaining ?: 0) > 0)) {
                Button(onClick = { request++ }) { Text(stringResource(R.string.places_scan)) }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !listing, onClick = { listing = false }, label = { Text(stringResource(R.string.viewer_map)) })
            FilterChip(selected = listing, onClick = { listing = true }, label = { Text(stringResource(R.string.places_by_area)) })
        }
        val region = Modifier.fillMaxWidth().weight(1f)
        if (listing) {
            PlacesList(result.located, onOpen, region)
        } else {
            PlacesMap(result.located, onlineMaps, initialCamera, onCamera, { onOpen(it.members) }, region)
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val progress = scanning
            val status = when {
                failed -> stringResource(R.string.places_scan_failed)
                progress != null -> stringResource(R.string.places_scan_progress, progress.first, progress.second)
                else -> pluralStringResource(R.plurals.places_photo_count, result.located.size, result.located.size)
            }
            Text(status, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (progress != null) {
                TextButton(onClick = { request = 0 }) { Text(stringResource(R.string.common_cancel)) }
            } else if (!recovering && (result.remaining > 0 || failed)) {
                TextButton(onClick = { request++ }) { Text(stringResource(R.string.places_scan)) }
            }
        }
    }
}

@Composable
private fun PlacesMessage(message: String, action: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
            action()
        }
    }
}

private enum class AreaLevel(val title: Int) {
    Province(R.string.places_province), City(R.string.places_city), District(R.string.places_district),
}

private val municipalities = setOf("北京市", "天津市", "上海市", "重庆市")

@Composable
private fun PlacesList(photos: List<LocatedMedia>, onOpen: (List<LocatedMedia>) -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    var level by remember { mutableStateOf(AreaLevel.City) }
    val groups by key(photos) {
        produceState<List<com.subhashh.lumen.data.AdministrativePhotos>?>(null) {
            value = try {
                PlaceLookup.groupChineseMedia(context, photos)
            } catch (_: java.io.IOException) {
                emptyList()
            }
        }
    }
    val rows = remember(groups, level) {
        val buckets = LinkedHashMap<String, MutableList<LocatedMedia>>()
        for ((name, items) in groups.orEmpty()) {
            val path = when (level) {
                AreaLevel.Province -> listOf(name.province)
                AreaLevel.City -> when {
                    name.city.isNotEmpty() -> listOf(name.city, name.province)
                    name.province in municipalities -> listOf(name.province)
                    else -> emptyList()
                }
                AreaLevel.District -> if (name.county.isNotEmpty()) listOf(name.county, name.city, name.province) else emptyList()
            }
            val title = path.filter(String::isNotEmpty).distinct().joinToString(" · ")
            if (title.isNotEmpty()) buckets.getOrPut(title, ::ArrayList).addAll(items)
        }
        buckets.entries.sortedWith(compareByDescending<Map.Entry<String, List<LocatedMedia>>> { it.value.size }.thenBy { it.key })
    }
    Column(modifier.padding(horizontal = 16.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in AreaLevel.entries) {
                FilterChip(selected = level == option, onClick = { level = option },
                    label = { Text(stringResource(option.title)) })
            }
        }
        if (groups == null) {
            CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally).padding(16.dp))
        } else if (rows.isEmpty()) {
            Text(stringResource(R.string.places_no_admin_matches), Modifier.padding(vertical = 16.dp))
        } else {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(rows, key = { it.key }) { (title, media) ->
                    Row(
                        Modifier.fillMaxWidth().pressable({ onOpen(media) }, pressedScale = 0.98f)
                            .padding(vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.size(8.dp))
                        Text(pluralStringResource(R.plurals.places_photo_count, media.size, media.size),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun PlacesMap(
    photos: List<LocatedMedia>,
    onlineMaps: Boolean,
    initialCamera: CameraPosition?,
    onCamera: (CameraPosition) -> Unit,
    onOpen: (PhotoCluster) -> Unit,
    modifier: Modifier,
) {
    var onlineFailed by remember(onlineMaps) { mutableStateOf(false) }
    var camera by remember { mutableStateOf(initialCamera) }
    val online = onlineMaps && !onlineFailed
    Box(modifier.clip(RoundedCornerShape(20.dp))) {
        key(online) {
            ClusterMap(
                photos, online, camera,
                onCamera = { camera = it; onCamera(it) },
                onFailure = { onlineFailed = true },
                onOpen = onOpen,
            )
        }
        if (!online) {
            if (onlineFailed) {
                TextButton(
                    onClick = { onlineFailed = false },
                    modifier = Modifier.align(Alignment.BottomStart).background(MaterialTheme.colorScheme.surface),
                ) { Text(stringResource(R.string.viewer_map_retry)) }
            } else {
                Text(
                    stringResource(R.string.places_local_map),
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp)
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp)).padding(8.dp),
                )
            }
        }
    }
}

@Composable
private fun ClusterMap(
    photos: List<LocatedMedia>,
    online: Boolean,
    initialCamera: CameraPosition?,
    onCamera: (CameraPosition) -> Unit,
    onFailure: () -> Unit,
    onOpen: (PhotoCluster) -> Unit,
) {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val latestCameraCallback by rememberUpdatedState(onCamera)
    val latestFailureCallback by rememberUpdatedState(onFailure)
    val entryCamera = remember { initialCamera }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var camera by remember { mutableStateOf(initialCamera) }
    var moving by remember { mutableStateOf(false) }
    var fullyRendered by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val view = remember {
        MapLibre.getInstance(context.applicationContext)
        val first = entryCamera ?: CameraPosition.Builder().target(OpenFreeMap.coordinate(photos.first().point)).zoom(11.0).build()
        MapView(context, MapLibreMapOptions.createFromAttributes(context).textureMode(true)
            .localIdeographFontFamily("sans-serif").camera(first),
        ).apply {
            onCreate(null)
            if (online) {
                addOnDidFailLoadingMapListener { latestFailureCallback() }
                addOnDidFinishRenderingMapListener { fully -> if (fully) fullyRendered = true }
            }
            getMapAsync { controller ->
                controller.uiSettings.isLogoEnabled = false
                controller.uiSettings.isAttributionEnabled = online
                controller.uiSettings.isTiltGesturesEnabled = false
                controller.uiSettings.isRotateGesturesEnabled = false
                controller.addOnCameraMoveStartedListener { moving = true }
                controller.addOnCameraIdleListener {
                    camera = controller.cameraPosition
                    latestCameraCallback(controller.cameraPosition)
                    moving = false
                }
                controller.setStyle(if (online) OpenFreeMap.style(dark) else localLandStyle(dark)) {
                    camera = controller.cameraPosition
                    map = controller
                }
            }
        }
    }
    val initialized = map
    LaunchedEffect(initialized) {
        if (entryCamera != null || initialized == null || photos.size < 2) return@LaunchedEffect
        val extremes = withContext(Dispatchers.Default) {
            photos.minMaxPositions()
        }
        val (first, last) = extremes
        if (first == last) return@LaunchedEffect
        val bounds = LatLngBounds.Builder()
            .include(OpenFreeMap.coordinate(first))
            .include(OpenFreeMap.coordinate(last)).build()
        val padding = (view.resources.displayMetrics.density * 48).roundToInt()
        view.post {
            if (view.isAttachedToWindow && view.width > padding * 2 && view.height > padding * 2) {
                initialized.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, padding))
            }
        }
    }
    LaunchedEffect(view) {
        if (online) {
            delay(12_000)
            if (!fullyRendered) latestFailureCallback()
        }
    }
    val position = camera
    val clusters by key(photos, position?.zoom?.toInt(), position?.target?.longitude) {
        produceState(emptyList<PhotoCluster>()) {
            if (position != null) value = withContext(Dispatchers.Default) {
                clusterPhotos(photos, position.zoom, position.target?.longitude ?: 0.0)
            }
        }
    }
    val markerPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    Box(Modifier.fillMaxHeight().fillMaxWidth().onSizeChanged { size = it }) {
        MapViewHost(view, Modifier.fillMaxSize())
        val projection = map?.projection
        if (!moving && projection != null && size != IntSize.Zero) {
            val shown = remember(clusters, camera, size) {
                val bounds = projection.visibleRegion.latLngBounds
                val center = camera?.target?.longitude ?: 0.0
                clusters.asSequence().filter { cluster ->
                    cluster.point.latitude in bounds.latitudeSouth..bounds.latitudeNorth &&
                        abs(wrapLongitude(cluster.point.longitude - center)) <= bounds.longitudeSpan
                }.mapNotNull { cluster ->
                    val at = projection.toScreenLocation(OpenFreeMap.coordinate(cluster.point))
                    if (at.x !in 0f..size.width.toFloat() || at.y !in 0f..size.height.toFloat()) null
                    else cluster to IntOffset(at.x.roundToInt() - markerPx / 2, at.y.roundToInt() - markerPx / 2)
                }.take(120).toList()
            }
            for ((cluster, at) in shown) key(cluster.cover.item.uri) {
                ClusterMarker(cluster, onClick = { onOpen(cluster) }, modifier = Modifier.offset { at })
            }
        }
    }
}

private fun List<LocatedMedia>.minMaxPositions(): Pair<GeoPoint, GeoPoint> {
    var south = 90.0
    var north = -90.0
    var west = 180.0
    var east = -180.0
    for ((_, point) in this) {
        south = minOf(south, point.latitude)
        north = maxOf(north, point.latitude)
        west = minOf(west, point.longitude)
        east = maxOf(east, point.longitude)
    }
    return GeoPoint(south, west) to GeoPoint(north, east)
}

@Composable
private fun ClusterMarker(cluster: PhotoCluster, onClick: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current
    val item = cluster.cover.item
    val request = remember(item.uri, item.modified) {
        ImageRequest.Builder(context).data(GridThumbnail(item, 128)).size(128).build()
    }
    val count = cluster.members.size
    Box(
        modifier.size(48.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surface)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .pressable(onClick, pressedScale = 0.95f, shape = CircleShape),
        contentAlignment = Alignment.BottomCenter,
    ) {
        AsyncImage(
            request, contentDescription = pluralStringResource(R.plurals.places_photo_count, count, count),
            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
        )
        if (count > 1) {
            Text(
                count.toString(), color = Color.White, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.background(Color.Black.copy(alpha = 0.72f), CircleShape).padding(horizontal = 5.dp),
            )
        }
    }
}

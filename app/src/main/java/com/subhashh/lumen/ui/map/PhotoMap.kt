package com.subhashh.lumen.ui.map

import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.subhashh.lumen.R
import com.subhashh.lumen.data.GeoPoint
import com.subhashh.lumen.ui.components.GlassIconButton
import com.subhashh.lumen.ui.components.glass
import com.subhashh.lumen.ui.components.pressable
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.LocalDarkTheme
import com.subhashh.lumen.ui.theme.LocalGlassColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMapOptions
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point
import kotlin.coroutines.resume

/** A provider owns the style and the conversion from stored GPS to its render coordinates. */
internal object OpenFreeMap {
    fun style(dark: Boolean): Style.Builder = Style.Builder().fromUri(
        "https://tiles.openfreemap.org/styles/" + if (dark) "dark" else "liberty",
    )

    // OpenFreeMap and MapLibre's geographic API use WGS-84 degrees, including in China.
    fun coordinate(point: GeoPoint) = LatLng(point.latitude, point.longitude)
}

private enum class MapLoad { Loading, Ready, Failed }

/**
 * Maps for where photos were taken: MapLibre Native (open source, no telemetry) drawing
 * OpenFreeMap's vector tiles (OpenStreetMap data, free, no key, no account). Only used when
 * Settings → Photos & Videos → Maps is on; the tile server sees which area is shown.
 */
object PhotoMaps {
    /** How close the map starts: a few streets around the spot. */
    private const val Zoom = 14.5

    /** MapLibre needs setting up once per process before any map or snapshot. */
    private fun ready(context: Context) {
        MapLibre.getInstance(context.applicationContext)
    }

    /** Rendered previews, so scrolling back to a photo doesn't fetch and draw again. */
    private val previews = LruCache<String, Bitmap>(12)

    private fun key(p: GeoPoint, dark: Boolean, w: Int, h: Int) = "${p.latitude},${p.longitude},$dark,$w,$h"

    fun cached(p: GeoPoint, dark: Boolean, w: Int, h: Int): Bitmap? = previews.get(key(p, dark, w, h))

    /** A still map of [p], [w]×[h] pixels; null when it can't be drawn (offline). */
    suspend fun preview(context: Context, p: GeoPoint, dark: Boolean, w: Int, h: Int, density: Float): Bitmap? =
        withContext(Dispatchers.Main) {
            ready(context)
            val options = MapSnapshotter.Options((w / density).toInt().coerceAtLeast(1), (h / density).toInt().coerceAtLeast(1))
                .withStyleBuilder(OpenFreeMap.style(dark))
                .withCameraPosition(CameraPosition.Builder().target(OpenFreeMap.coordinate(p)).zoom(Zoom - 1).build())
                .withPixelRatio(density)
                .withLogo(false)
                .withAttribution(true)
                .withLocalIdeographFontFamily("sans-serif")
            val snapshotter = MapSnapshotter(context, options)
            try {
                suspendCancellableCoroutine { cont ->
                    cont.invokeOnCancellation { snapshotter.cancel() }
                    snapshotter.start(
                        { snapshot -> if (cont.isActive) cont.resume(snapshot.bitmap) },
                        { _ -> if (cont.isActive) cont.resume(null) },
                    )
                }
            } finally {
                snapshotter.cancel()
            }?.also { previews.put(key(p, dark, w, h), it) }
        }

    /** An interactive map of [p] with a pin; it follows Lumen's lifecycle. */
    @Composable
    fun Interactive(p: GeoPoint, dark: Boolean, pin: Color, modifier: Modifier = Modifier) {
        var attempt by remember(p, dark) { mutableIntStateOf(0) }
        Box(modifier) {
            key(p, dark, attempt) {
                InteractiveMap(p, dark, pin, onRetry = { attempt++ })
            }
        }
    }

    @Composable
    private fun InteractiveMap(p: GeoPoint, dark: Boolean, pin: Color, onRetry: () -> Unit) {
        val context = LocalContext.current
        var load by remember { mutableStateOf(MapLoad.Loading) }
        val map = remember {
            ready(context)
            // Texture mode: the map draws into the view hierarchy, so the glass buttons above it
            // can refract it.
            MapView(context, MapLibreMapOptions.createFromAttributes(context)
                .textureMode(true)
                .localIdeographFontFamily("sans-serif"),
            ).apply {
                onCreate(null)
                addOnDidFailLoadingMapListener { load = MapLoad.Failed }
                addOnDidFinishRenderingMapListener { fully -> if (fully) load = MapLoad.Ready }
                getMapAsync { m ->
                    m.uiSettings.isLogoEnabled = false
                    m.uiSettings.isAttributionEnabled = true
                    val target = OpenFreeMap.coordinate(p)
                    m.cameraPosition = CameraPosition.Builder().target(target).zoom(Zoom).build()
                    val here = Point.fromLngLat(target.longitude, target.latitude)
                    m.setStyle(
                        OpenFreeMap.style(dark)
                            .withSource(GeoJsonSource("photo", here.toJson()))
                            .withLayer(
                                CircleLayer("photo-pin", "photo").withProperties(
                                    PropertyFactory.circleRadius(9f),
                                    PropertyFactory.circleColor(String.format("#%06X", pin.toArgb() and 0xFFFFFF)),
                                    PropertyFactory.circleStrokeWidth(3f),
                                    PropertyFactory.circleStrokeColor("#FFFFFF"),
                                ),
                            ),
                    )
                }
            }
        }
        LaunchedEffect(map) {
            delay(12_000)
            if (load == MapLoad.Loading) load = MapLoad.Failed
        }
        MapViewHost(map, Modifier.fillMaxSize())
        if (load != MapLoad.Ready) {
            Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                if (load == MapLoad.Failed) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.viewer_map_retry)) }
                } else {
                    Text(stringResource(R.string.viewer_map_loading))
                }
            }
        }
    }
}

@Composable
internal fun MapViewHost(map: MapView, modifier: Modifier = Modifier) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, map) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> map.onStart()
                Lifecycle.Event.ON_RESUME -> map.onResume()
                Lifecycle.Event.ON_PAUSE -> map.onPause()
                Lifecycle.Event.ON_STOP -> map.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            map.onPause()
            map.onStop()
            map.onDestroy()
        }
    }
    AndroidView(factory = { map }, modifier = modifier)
}

/**
 * The map in a photo's details: a still of the spot with a pin, tap to open the full map.
 * Keeps a loading or failure message separate from the locally resolved location.
 */
@Composable
fun MapPreview(point: GeoPoint, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val dark = LocalDarkTheme.current
    val density = LocalDensity.current.density
    BoxWithConstraints(modifier) {
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        var attempt by remember(point, dark) { mutableIntStateOf(0) }
        val result by key(point, dark, w, h, density, attempt) {
            produceState<Result<Bitmap?>?>(PhotoMaps.cached(point, dark, w, h)?.let { Result.success(it) }) {
                if (value == null && w > 0 && h > 0) {
                    value = try {
                        Result.success(withTimeoutOrNull(12_000) { PhotoMaps.preview(context, point, dark, w, h, density) })
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                }
            }
        }
        val image = result?.getOrNull()
        if (image != null) {
            Box(Modifier.fillMaxSize().pressable(onOpen, pressedScale = 0.97f)) {
                Image(image.asImageBitmap(), contentDescription = stringResource(R.string.viewer_map), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                Pin(Modifier.align(Alignment.Center))
            }
        } else {
            Box(Modifier.fillMaxSize().background(LocalGlassColors.current.selection), contentAlignment = Alignment.Center) {
                if (result == null) {
                    Text(stringResource(R.string.viewer_map_loading))
                } else {
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.viewer_map_retry)) }
                }
            }
        }
    }
}

@Composable
private fun Pin(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .border(3.dp, Color.White, CircleShape),
    )
}

/** Full-screen map of where a photo was taken, with glass Back and Open in Maps. */
@Composable
fun PhotoMapScreen(point: GeoPoint, title: String?, onBack: () -> Unit, onOpenInMaps: () -> Unit) {
    BackHandler(onBack = onBack)
    val backdrop = rememberLayerBackdrop()
    val glass = LocalGlassColors.current
    Box(Modifier.fillMaxSize()) {
        PhotoMaps.Interactive(
            point,
            LocalDarkTheme.current,
            MaterialTheme.colorScheme.primary,
            Modifier.fillMaxSize().layerBackdrop(backdrop),
        )
        Row(
            Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!com.subhashh.lumen.ui.theme.Lumen.material) GlassIconButton(backdrop, LumenIcons.Back, stringResource(R.string.common_back), onClick = onBack)
            if (title != null) {
                Text(
                    title,
                    color = glass.content,
                    fontSize = 15.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 10.dp)
                        .glass(backdrop, CircleShape)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        Text(
            stringResource(R.string.viewer_open_in_maps),
            color = glass.content,
            fontSize = 15.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 24.dp)
                .glass(backdrop, CircleShape)
                .pressable(onOpenInMaps, pressedScale = 0.94f, shape = CircleShape)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        )
    }
}

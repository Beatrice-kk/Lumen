package com.subhashh.lumen.ui.map

import android.content.Context
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.subhashh.lumen.data.GeoPoint
import com.subhashh.lumen.data.PlaceLookup
import com.subhashh.lumen.data.logLocationStage
import com.subhashh.lumen.ui.theme.LocalDarkTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos

/** A local overview using the bundled land and district outlines. No tile fetch or GL snapshot. */
@Composable
internal fun OfflinePhotoMap(point: GeoPoint, interactive: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val geometry by key(point) {
        produceState<OfflineGeometry?>(geometries.get(point)) {
            if (value != null) return@produceState
            value = withContext(Dispatchers.IO) {
                try {
                    val land = worldPath(context)
                    val outlines = PlaceLookup.localOutlines(context, point)
                    val districts = outlines?.let {
                        Path().apply { addLines(JSONObject(it).getJSONArray("coordinates"), close = false) }
                    }
                    OfflineGeometry(land, districts).also { geometries.put(point, it) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
            }
            logLocationStage(context, "mapPreview online=false ready=${value != null}")
        }
    }
    val district = geometry?.districts != null
    val dark = LocalDarkTheme.current
    val water = if (dark) Color(0xff182733) else Color(0xffdbe9f4)
    val land = if (dark) Color(0xff344443) else Color(0xffe9eee2)
    val coast = if (dark) Color(0xff566563) else Color(0xffaabcb1)
    val boundary = if (dark) Color(0xff81918d) else Color(0xff8da098)
    val pin = MaterialTheme.colorScheme.primary
    val longitudeRatio = cos(Math.toRadians(point.latitude)).toFloat().coerceAtLeast(0.25f)
    val verticalSpan = if (district) 0.95f else 48f
    var camera by remember(point, district) { mutableStateOf(LocalPhotoCamera(point)) }
    val gestures = if (interactive) Modifier.pointerInput(point, district) {
        detectTransformGestures { centroid, pan, zoom, _ ->
            val baseScale = minOf(size.width, size.height) / verticalSpan
            if (baseScale == 0f) return@detectTransformGestures
            val old = camera
            val newZoom = (old.zoom * zoom).coerceIn(0.35f, 12f)
            val newScale = baseScale * newZoom
            val zoomDelta = 1f / (baseScale * old.zoom) - 1f / newScale
            val x = (centroid.x - size.width / 2f) * zoomDelta - pan.x / newScale
            val y = (centroid.y - size.height / 2f) * zoomDelta - pan.y / newScale
            camera = LocalPhotoCamera(
                GeoPoint((old.center.latitude - y).coerceIn(-90.0, 90.0),
                    (old.center.longitude + x / longitudeRatio).coerceIn(-180.0, 180.0)),
                newZoom,
            )
        }
    } else Modifier
    Box(modifier.clipToBounds().then(gestures)) {
        Canvas(Modifier.fillMaxSize()) {
            drawRect(water)
            val scale = size.minDimension / verticalSpan * camera.zoom
            if (scale <= 0f) return@Canvas
            val sx = scale * longitudeRatio
            val cx = camera.center.longitude.toFloat()
            val cy = -camera.center.latitude.toFloat()
            geometry?.let { scene ->
                withTransform({
                    translate(center.x - cx * sx, center.y - cy * scale)
                    scale(sx, scale, pivot = Offset.Zero)
                }) {
                    drawPath(scene.land, land)
                    drawPath(scene.land, coast, style = Stroke(0.7.dp.toPx() / scale))
                    scene.districts?.let { drawPath(it, boundary, style = Stroke(1.1.dp.toPx() / scale)) }
                }
            }
            val marker = Offset(center.x + (point.longitude.toFloat() - cx) * sx, center.y + (-point.latitude.toFloat() - cy) * scale)
            drawCircle(Color.White, 9.dp.toPx(), center = marker)
            drawCircle(pin, 6.dp.toPx(), center = marker)
        }
        if (geometry != null) {
            val credit = if (district) "Natural Earth · geoBoundaries · © OpenStreetMap" else "Natural Earth"
            Text(
                credit, fontSize = 8.sp, lineHeight = 10.sp, color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomEnd)
                    .then(if (interactive) Modifier.navigationBarsPadding() else Modifier)
                    .padding(4.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.84f), RoundedCornerShape(3.dp))
                    .padding(horizontal = 3.dp, vertical = 1.dp),
            )
        }
    }
}

private class OfflineGeometry(val land: Path, val districts: Path?)
private data class LocalPhotoCamera(val center: GeoPoint, val zoom: Float = 1f)
private val worldLock = Mutex()
private val geometries = LruCache<GeoPoint, OfflineGeometry>(6)
private var world: Path? = null

private suspend fun worldPath(context: Context): Path = worldLock.withLock {
    world ?: Path().apply {
        fillType = PathFillType.EvenOdd
        val text = context.assets.open("places-world.geojson").bufferedReader().use { it.readText() }
        val features = JSONObject(text).getJSONArray("features")
        for (i in 0 until features.length()) {
            val geometry = features.getJSONObject(i).getJSONObject("geometry")
            val rings = geometry.getJSONArray("coordinates")
            when (geometry.getString("type")) {
                "Polygon" -> addLines(rings, close = true)
                "MultiPolygon" -> for (n in 0 until rings.length()) addLines(rings.getJSONArray(n), close = true)
            }
        }
    }.also { world = it }
}

private fun Path.addLines(rings: JSONArray, close: Boolean) {
    for (i in 0 until rings.length()) {
        val ring = rings.getJSONArray(i)
        for (n in 0 until ring.length()) {
            val pair = ring.getJSONArray(n)
            val x = pair.getDouble(0).toFloat()
            val y = -pair.getDouble(1).toFloat()
            if (n == 0) moveTo(x, y) else lineTo(x, y)
        }
        if (close) close()
    }
}

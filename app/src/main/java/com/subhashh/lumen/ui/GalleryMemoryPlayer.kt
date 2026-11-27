package com.subhashh.lumen.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import android.os.SystemClock
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.allowHardware
import com.subhashh.lumen.R
import com.subhashh.lumen.ui.icons.LumenIcons
import com.subhashh.lumen.ui.theme.LocalMotion
import com.subhashh.lumen.ui.theme.Lumen
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val SlideMs = 3500

@Composable
internal fun GalleryMemoryPlayer(memory: GalleryMemory, onClose: () -> Unit) {
    var index by remember(memory) { mutableIntStateOf(0) }
    var playing by remember(memory) { mutableStateOf(true) }
    var ended by remember(memory) { mutableStateOf(false) }
    val fraction = remember(memory, index) { mutableFloatStateOf(0f) }
    val decode = remember(memory, index) { mutableIntStateOf(0) }
    val item = memory.items[index]
    val reduce = LocalMotion.current.reduce
    val white = Color(0xFFF5F6FA)
    val muted = Color(0xFFB5B6C1)
    val context = LocalContext.current

    fun show(target: Int) {
        if (target in memory.items.indices) {
            index = target
            ended = false
        }
    }
    LifecycleResumeEffect(memory) {
        onPauseOrDispose { playing = false }
    }
    BackHandler(onBack = onClose)
    LaunchedEffect(memory, index, playing) {
        if (!playing) return@LaunchedEffect
        val loaded = withTimeoutOrNull(5500) { snapshotFlow { decode.intValue }.first { it != 0 } }
        if (loaded == 1) {
            val started = SystemClock.elapsedRealtime() - (fraction.floatValue * SlideMs).toLong()
            while (fraction.floatValue < 1f) {
                delay(if (reduce) 100 else 40)
                fraction.floatValue = ((SystemClock.elapsedRealtime() - started).toFloat() / SlideMs).coerceAtMost(1f)
            }
        } else delay(180)
        if (index < memory.items.lastIndex) show(index + 1) else {
            playing = false
            ended = true
        }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF101116)).safeDrawingPadding()) {
        Crossfade(
            targetState = item, animationSpec = if (reduce) snap() else tween(400),
            modifier = Modifier.fillMaxSize().padding(top = 56.dp, bottom = 88.dp).clipToBounds(),
            label = "memory-photo",
        ) { slide ->
            val load = remember(slide.id) { decode }
            val progress = remember(slide.id) { fraction }
            AsyncImage(
                model = remember(slide.uri, slide.modified) {
                    ImageRequest.Builder(context).data(slide.uri).allowHardware(true).build()
                },
                contentDescription = null,
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    val zoom = if (reduce) 1f else 1f + 0.035f * progress.floatValue
                    scaleX = zoom
                    scaleY = zoom
                },
                contentScale = ContentScale.Fit,
                onSuccess = { load.intValue = 1 },
                onError = { load.intValue = -1 },
            )
        }
        if (decode.intValue == -1) Text(stringResource(R.string.phase4_memory_issue), color = muted, modifier = Modifier.align(Alignment.Center))
        Row(
            Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) { Icon(LumenIcons.Close, stringResource(R.string.common_cancel), tint = white) }
            Text(memory.title, color = white, style = Lumen.type.sectionTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(stringResource(R.string.phase4_memory_position, index + 1, memory.items.size), color = muted)
            LinearProgressIndicator(
                progress = { (index + fraction.floatValue) / memory.items.size },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                color = Color(0xFFFF898B),
                trackColor = Color(0xFF3B3D47),
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = { show(index - 1) }, enabled = index > 0) {
                    Text(stringResource(R.string.phase4_memory_prev), color = if (index > 0) white else muted)
                }
                IconButton(onClick = {
                    if (ended) show(0)
                    playing = !playing
                }) {
                    val label = if (ended) R.string.phase4_memory_replay else if (playing) R.string.viewer_pause else R.string.viewer_play
                    Icon(if (ended) LumenIcons.Repeat else if (playing) LumenIcons.Pause else LumenIcons.Play, stringResource(label), tint = white)
                }
                TextButton(onClick = { show(index + 1) }, enabled = index < memory.items.lastIndex) {
                    Text(stringResource(R.string.phase4_memory_next), color = if (index < memory.items.lastIndex) white else muted)
                }
            }
        }
    }
}

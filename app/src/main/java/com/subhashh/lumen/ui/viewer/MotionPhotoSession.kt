package com.subhashh.lumen.ui.viewer

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import java.util.concurrent.atomic.AtomicLong

internal enum class MotionPlayMode { Automatic, Held, Button }

internal data class MotionPlayback(val mode: MotionPlayMode, val mediaId: String)
internal data class MotionHold(val finger: Long, val fraction: Offset?, val at: Offset, val bounds: Rect)

/** Missing weights and touches outside the image go straight to held playback. */
internal suspend fun MotionHold.hitsMotionSubject(
    available: () -> Boolean,
    hit: suspend (Offset) -> Boolean,
): Boolean {
    val point = fraction ?: return false
    return available() && hit(point)
}

/** One visit to a photo. UI and player callbacks use the same press and playback identities. */
@Stable
internal class MotionPhotoSession {
    var playback by mutableStateOf<MotionPlayback?>(null)
        private set
    var pending by mutableStateOf<MotionHold?>(null)
        private set
    var fullPhoto by mutableStateOf(false)
    var autoHandled by mutableStateOf(false)
        private set

    private var finger: Long? = null

    fun down(): Long = nextId.incrementAndGet().also {
        finger = it
        autoHandled = true
        playback = null
        pending = null
    }

    fun hold(fraction: Offset?, at: Offset, bounds: Rect): Boolean {
        val held = finger ?: return false
        pending = MotionHold(held, fraction, at, bounds)
        return true
    }

    fun resolve(hold: MotionHold, subject: Boolean): Boolean {
        if (pending !== hold || finger != hold.finger) return false
        pending = null
        if (!subject) play(MotionPlayMode.Held)
        return true
    }

    fun release(id: Long) {
        if (finger != id) return
        finger = null
        pending = null
        if (playback?.mode == MotionPlayMode.Held) playback = null
    }

    fun play(mode: MotionPlayMode) {
        if (mode == MotionPlayMode.Automatic && autoHandled) return
        autoHandled = true
        playback = MotionPlayback(mode, MediaPrefix + nextId.incrementAndGet())
    }

    fun end(request: MotionPlayback) {
        if (playback === request) playback = null
    }

    fun cancel() {
        finger = null
        pending = null
        playback = null
    }

    companion object {
        const val MediaPrefix = "lumen-motion-photo:"
        private val nextId = AtomicLong()
    }
}

/**
 * Telephoto still owns taps, double taps and the long-press timeout. This observer also sees
 * release, drag, second pointers and cancellation, which its long-click callback doesn't expose.
 * Observe in Initial so Telephoto's consume-until-up doesn't hide the release or second finger.
 */
internal fun Modifier.watchMotionPress(
    session: MotionPhotoSession,
    onDown: () -> Long?,
    onEnd: (Long, cancelled: Boolean) -> Unit,
): Modifier = pointerInput(session) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val finger = onDown() ?: return@awaitEachGesture
        var cancelled = true
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (event.changes.any { it.id != down.id && it.pressed }) break
                if (!change.pressed) {
                    // Compose reports platform ACTION_CANCEL as a consumed synthetic up.
                    cancelled = change.isConsumed
                    break
                }
                if (change.isConsumed ||
                    (change.position - down.position).getDistance() > viewConfiguration.touchSlop
                ) break
            }
        } finally {
            onEnd(finger, cancelled)
        }
    }
}

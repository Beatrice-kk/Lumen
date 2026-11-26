package com.subhashh.lumen.ui.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionPhotoSessionTest {
    @Test fun missingCutoutModelPlaysMotionWithoutInference() = runBlocking {
        val session = MotionPhotoSession()
        val finger = session.down()
        session.hold(Offset(0.5f, 0.5f), Offset.Zero, Rect.Zero)
        val hold = checkNotNull(session.pending)

        val subject = hold.hitsMotionSubject({ false }) { error("No model is installed") }

        assertTrue(session.resolve(hold, subject))
        assertEquals(MotionPlayMode.Held, session.playback?.mode)
        session.release(finger)
        assertNull(session.playback)
    }

    @Test fun autoplayOnlyRunsOncePerVisit() {
        val session = MotionPhotoSession()
        session.play(MotionPlayMode.Automatic)
        val first = checkNotNull(session.playback)
        session.end(first)

        session.play(MotionPlayMode.Automatic)

        assertNull(session.playback)
        assertTrue(session.autoHandled)
    }

    @Test fun releaseBeforeMaskCompletesRejectsBothDecisions() {
        val session = MotionPhotoSession()
        val finger = session.down()
        session.hold(Offset(0.3f, 0.2f), Offset.Zero, Rect.Zero)
        val oldHold = checkNotNull(session.pending)
        session.release(finger)

        assertFalse(session.resolve(oldHold, true))
        assertFalse(session.resolve(oldHold, false))
        assertNull(session.playback)
    }

    @Test fun heldPlaybackStopsOnReleaseAndNextHoldUsesANewRequest() {
        val session = MotionPhotoSession()
        val firstFinger = session.down()
        session.hold(null, Offset.Zero, Rect.Zero)
        session.resolve(checkNotNull(session.pending), subject = false)
        val first = checkNotNull(session.playback)
        assertEquals(MotionPlayMode.Held, first.mode)
        session.release(firstFinger)
        assertNull(session.playback)

        session.down()
        session.hold(null, Offset.Zero, Rect.Zero)
        session.resolve(checkNotNull(session.pending), subject = false)
        val next = checkNotNull(session.playback)
        assertNotEquals(first.mediaId, next.mediaId)
        session.end(first)
        session.release(firstFinger)
        assertEquals(next, session.playback)
    }

    @Test fun aSubjectResolvesTheHoldWithoutStartingPlayback() {
        val session = MotionPhotoSession()
        session.down()
        session.hold(Offset(0.5f, 0.5f), Offset.Zero, Rect.Zero)
        val hold = checkNotNull(session.pending)

        assertTrue(session.resolve(hold, true))
        assertFalse(session.resolve(hold, false))
        assertNull(session.playback)
        assertNull(session.pending)
    }

    @Test fun leavingThePageInvalidatesBothWorkAndFrameRequests() {
        val session = MotionPhotoSession()
        session.down()
        session.hold(null, Offset.Zero, Rect.Zero)
        val hold = checkNotNull(session.pending)
        session.cancel()
        assertFalse(session.resolve(hold, false))
        assertNull(session.playback)

        session.play(MotionPlayMode.Button)
        val old = checkNotNull(session.playback)
        session.cancel()
        session.play(MotionPlayMode.Button)
        session.end(old)
        assertNotEquals(old, session.playback)
    }
}

package com.convx.music.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import com.convx.music.ui.player.computeVideoSyncTargetMs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryAndVideoPolicyTest {

    @Test
    fun `detects premature end even inside the final quarter of a track`() {
        // 3 minute track cutting off with 25s or 15s left must still trigger recovery
        // (regression check against old duration * 3 / 4 cap at 135s).
        assertTrue(isPrematureTrackEnd(endedAtMs = 155_000L, durationMs = 180_000L))
        assertTrue(isPrematureTrackEnd(endedAtMs = 171_000L, durationMs = 180_000L))
        // 4 minute track cutting at 3:40.
        assertTrue(isPrematureTrackEnd(endedAtMs = 220_000L, durationMs = 240_000L))
    }

    @Test
    fun `ignores legitimate endings within tolerance and ultra short tracks`() {
        assertFalse(isPrematureTrackEnd(endedAtMs = 174_000L, durationMs = 180_000L))
        assertFalse(isPrematureTrackEnd(endedAtMs = 180_000L, durationMs = 180_000L))
        assertFalse(isPrematureTrackEnd(endedAtMs = 0L, durationMs = 180_000L))
        assertFalse(isPrematureTrackEnd(endedAtMs = 5_000L, durationMs = 12_000L))
    }

    @Test
    fun `standard youtube audio does not restart when toggling video mode`() {
        assertFalse(shouldRestartAudioForVideoToggle(enabled = true, isAlternateAudio = false, inVideoModeAudio = false))
        assertFalse(shouldRestartAudioForVideoToggle(enabled = false, isAlternateAudio = false, inVideoModeAudio = false))
    }

    @Test
    fun `alternate audio restarts only when switching to and from synced video audio`() {
        assertTrue(shouldRestartAudioForVideoToggle(enabled = true, isAlternateAudio = true, inVideoModeAudio = false))
        assertFalse(shouldRestartAudioForVideoToggle(enabled = true, isAlternateAudio = true, inVideoModeAudio = true))
        assertTrue(shouldRestartAudioForVideoToggle(enabled = false, isAlternateAudio = true, inVideoModeAudio = true))
    }

    @Test
    fun `video sync skips seeking once a shorter official video reaches STATE_ENDED`() {
        assertNull(
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_ENDED,
                videoPositionMs = 180_000L,
                videoDurationMs = 180_000L,
                audioPositionMs = 195_000L,
            )
        )
        // Scrubbing backward inside the video's duration should re-sync and resume.
        assertEquals(
            60_000L,
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_ENDED,
                videoPositionMs = 180_000L,
                videoDurationMs = 180_000L,
                audioPositionMs = 60_000L,
            )
        )
    }

    @Test
    fun `video sync suppresses micro-seeks within drift threshold and ignores end tail`() {
        assertNull(
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_READY,
                videoPositionMs = 10_000L,
                videoDurationMs = 180_000L,
                audioPositionMs = 10_700L,
            )
        )
        assertEquals(
            12_000L,
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_READY,
                videoPositionMs = 10_000L,
                videoDurationMs = 180_000L,
                audioPositionMs = 12_000L,
            )
        )
        assertNull(
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_READY,
                videoPositionMs = 179_000L,
                videoDurationMs = 180_000L,
                audioPositionMs = 179_800L,
            )
        )
        assertEquals(
            15_000L,
            computeVideoSyncTargetMs(
                videoPlaybackState = Player.STATE_READY,
                videoPositionMs = 10_000L,
                videoDurationMs = C.TIME_UNSET,
                audioPositionMs = 15_000L,
            )
        )
    }
}

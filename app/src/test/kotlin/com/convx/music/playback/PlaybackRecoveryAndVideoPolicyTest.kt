package com.convx.music.playback

import org.junit.Assert.assertFalse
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
}

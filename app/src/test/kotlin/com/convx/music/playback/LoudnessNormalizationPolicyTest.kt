/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoudnessNormalizationPolicyTest {

    @Test
    fun `attenuates hot tracks cleanly down to -15 dB floor`() {
        assertEquals(-450, computeNormalizationGainMb(loudnessDb = 4.5, perceptualLoudnessDb = null))
        assertEquals(-1200, computeNormalizationGainMb(loudnessDb = null, perceptualLoudnessDb = 12.0))
        assertEquals(NORMALIZATION_MIN_GAIN_MB, computeNormalizationGainMb(loudnessDb = 22.0, perceptualLoudnessDb = null))
    }

    @Test
    fun `never applies positive LoudnessEnhancer gain on quiet or neutral tracks`() {
        assertEquals(0, computeNormalizationGainMb(loudnessDb = 0.0, perceptualLoudnessDb = null))
        assertEquals(0, computeNormalizationGainMb(loudnessDb = -5.5, perceptualLoudnessDb = null))
        assertEquals(0, computeNormalizationGainMb(loudnessDb = null, perceptualLoudnessDb = -11.0))
    }

    @Test
    fun `handles missing or non-finite loudness safely`() {
        assertNull(computeNormalizationGainMb(loudnessDb = null, perceptualLoudnessDb = null))
        assertNull(computeNormalizationGainMb(loudnessDb = Double.NaN, perceptualLoudnessDb = Double.POSITIVE_INFINITY))
        assertEquals(-300, computeNormalizationGainMb(loudnessDb = Double.NaN, perceptualLoudnessDb = 3.0))
    }
}

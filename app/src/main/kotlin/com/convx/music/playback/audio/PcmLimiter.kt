/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback.audio

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Transparent soft-knee peak limiter for PCM16 audio processing.
 * Samples within [-0.90, 0.90] pass through untouched; peaks above 0.90
 * smoothly saturate toward unity instead of hard-clipping at full volume.
 */
internal object PcmLimiter {
    const val THRESHOLD = 0.90
    private const val KNEE_RANGE = 1.0 - THRESHOLD
    private const val PCM16_SCALE = 32768.0

    fun softLimitNormalized(sample: Double): Double {
        if (!sample.isFinite()) return 0.0
        val magnitude = abs(sample)
        if (magnitude <= THRESHOLD) return sample
        val limited = THRESHOLD + KNEE_RANGE * tanh((magnitude - THRESHOLD) / KNEE_RANGE)
        return if (sample < 0.0) -limited else limited
    }

    fun softLimitPcm16(sample: Double): Short {
        if (!sample.isFinite()) return 0
        val limited = softLimitNormalized(sample / PCM16_SCALE)
        return (limited * PCM16_SCALE)
            .roundToInt()
            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
            .toShort()
    }
}

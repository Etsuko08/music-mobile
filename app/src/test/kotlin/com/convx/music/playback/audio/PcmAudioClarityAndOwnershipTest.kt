/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback.audio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.convx.music.eq.audio.CustomEqualizerAudioProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PcmAudioClarityAndOwnershipTest {

    @Test
    fun `idle audio processors own their output buffer so decoder buffer reuse cannot corrupt audio`() {
        val format = AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT)
        val processors: List<AudioProcessor> = listOf(
            CustomEqualizerAudioProcessor(),
            SilenceDetectorAudioProcessor(onLongSilence = {}),
            LosslessStallWatchdogAudioProcessor(onStallDetected = {}),
            TrackAnalyzerAudioProcessor(onAnalysisReady = {}),
            SpatialAudioProcessor(),
            VocalSuppressionAudioProcessor(),
            DjFilterAudioProcessor(),
            DjTailAudioProcessor(),
            DelayAudioProcessor(),
            DjAmbienceAudioProcessor(),
        )

        for (processor in processors) {
            processor.configure(format)
            processor.flush()
            assertTrue("${processor::class.simpleName} should be active", processor.isActive)

            val input = ByteBuffer.allocateDirect(512 * 2 * 2).order(ByteOrder.nativeOrder())
            repeat(512 * 2) { index ->
                input.putShort(((index * 137) - 16_000).toShort())
            }
            input.flip()
            val expected = ByteArray(input.remaining()).also { input.duplicate().get(it) }

            processor.queueInput(input)
            assertFalse("${processor::class.simpleName} must consume inputBuffer", input.hasRemaining())

            // Simulate MediaCodec reclaiming and overwriting the released decoder output buffer
            // before DefaultAudioSink finishes draining processor.output.
            input.clear()
            while (input.hasRemaining()) input.put(0x5A.toByte())

            val output = processor.output
            val actual = ByteArray(output.remaining()).also { output.get(it) }
            assertArrayEquals(
                "${processor::class.simpleName} aliased inputBuffer instead of owning its output",
                expected,
                actual,
            )
            processor.reset()
        }
    }

    @Test
    fun `soft limiter preserves sub-threshold samples and smoothly caps hot peaks`() {
        assertEquals(0.0, PcmLimiter.softLimitNormalized(0.0), 1e-9)
        assertEquals(0.5, PcmLimiter.softLimitNormalized(0.5), 1e-9)
        assertEquals(-0.85, PcmLimiter.softLimitNormalized(-0.85), 1e-9)
        assertEquals(0.90, PcmLimiter.softLimitNormalized(0.90), 1e-9)

        val hotPositive = PcmLimiter.softLimitNormalized(1.15)
        val hotterPositive = PcmLimiter.softLimitNormalized(1.4)
        assertTrue(hotPositive > 0.90 && hotPositive < 1.0)
        assertTrue(hotterPositive > hotPositive && hotterPositive < 1.0)
        assertTrue(PcmLimiter.softLimitNormalized(3.0) in 0.99..1.0)

        val hotNegative = PcmLimiter.softLimitNormalized(-2.0)
        assertTrue(hotNegative < -0.90 && hotNegative > -1.0)
        assertEquals(0.0, PcmLimiter.softLimitNormalized(Double.NaN), 1e-9)
        assertEquals(0, PcmLimiter.softLimitPcm16(Double.POSITIVE_INFINITY).toInt())
    }

    @Test
    fun `active DJ delay and ambience processors stay smooth without hard clipping on full-scale input`() {
        val delay = DelayAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            flush()
            wetMix = 0.7f
        }
        val ambience = DjAmbienceAudioProcessor().apply {
            configure(AudioProcessor.AudioFormat(48_000, 2, C.ENCODING_PCM_16BIT))
            flush()
            wetMix = 0.55f
        }

        for (processor in listOf(delay, ambience)) {
            val hot = ByteBuffer.allocateDirect(2048 * 2 * 2).order(ByteOrder.nativeOrder())
            repeat(2048) { frame ->
                val sample = if (frame % 2 == 0) 32_000 else -32_000
                hot.putShort(sample.toShort())
                hot.putShort((-sample).toShort())
            }
            hot.flip()
            processor.queueInput(hot)
            val out = processor.output.order(ByteOrder.nativeOrder()).asShortBuffer()
            assertEquals(2048 * 2, out.remaining())
            while (out.hasRemaining()) {
                val sample = out.get().toInt()
                assertTrue(
                    "${processor::class.simpleName} hard-clipped sample=$sample",
                    sample in -32767..32767,
                )
            }
            processor.reset()
        }
    }
}

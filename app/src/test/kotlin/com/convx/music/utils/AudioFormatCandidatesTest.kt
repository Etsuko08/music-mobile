package com.convx.music.utils

import com.convx.music.constants.AudioQuality
import com.music.innertube.models.response.PlayerResponse.StreamingData.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFormatCandidatesTest {
    private fun format(
        itag: Int,
        bitrate: Int,
        mime: String = "audio/mp4",
        dub: Boolean? = null,
        contentLength: Long? = 3_000_000L,
        approxDurationMs: String? = "180000",
    ) = Format(
        itag = itag, url = null, mimeType = mime, bitrate = bitrate, width = null, height = null,
        contentLength = contentLength, quality = "tiny", fps = null, qualityLabel = null, averageBitrate = null,
        audioQuality = null, approxDurationMs = approxDurationMs, audioSampleRate = null, audioChannels = null,
        loudnessDb = null, lastModified = null, signatureCipher = null, cipher = null,
        audioTrack = dub?.let { Format.AudioTrack(null, null, it) },
    )

    @Test fun explicitOriginalTrackKeepsPriority() {
        val original = format(1, 128000, dub = false)
        val dub = format(2, 256000, dub = true)
        assertTrue(original.isOriginal)
        assertEquals(listOf(original, dub), rankedAudioFormats(listOf(dub, original), AudioQuality.HIGH, false, false))
    }

    @Test fun autoOnMeteredEnforces128kHardwareAacFloorUnlessDataSaverIsOn() {
        val ultraLow = format(599, 31000, contentLength = 700_000L)
        val low = format(139, 64000, contentLength = 1_500_000L)
        val targetAac = format(140, 128000, contentLength = 3_000_000L)
        val highOpus = format(251, 160000, mime = "audio/webm", contentLength = 3_800_000L)
        val highAac = format(141, 256000, contentLength = 6_000_000L)

        // Metered AUTO with Data Saver OFF: ~128 kbps hardware AAC wins, ultra-low < 1 MiB excluded.
        val autoMetered = rankedAudioFormats(
            listOf(ultraLow, low, highOpus, highAac, targetAac),
            quality = AudioQuality.AUTO,
            metered = true,
            preferAac = false,
            dataSaverEnabled = false,
        )
        assertFalse(autoMetered.contains(ultraLow))
        assertEquals(targetAac, autoMetered.first())
        assertEquals(listOf(targetAac, highAac, highOpus, low), autoMetered)

        // Metered AUTO with Data Saver ON allows ultra-low/lowest-bitrate saving mode.
        val autoDataSaver = rankedAudioFormats(
            listOf(targetAac, low, ultraLow),
            quality = AudioQuality.AUTO,
            metered = true,
            preferAac = false,
            dataSaverEnabled = true,
        )
        assertEquals(listOf(ultraLow, low, targetAac), autoDataSaver)

        // Unmetered AUTO picks highest weighted quality.
        val autoWifi = rankedAudioFormats(
            listOf(low, highOpus, targetAac, highAac),
            quality = AudioQuality.AUTO,
            metered = false,
            preferAac = false,
            dataSaverEnabled = false,
        )
        assertEquals(highAac, autoWifi.first())
    }

    @Test fun rejectsTruncatedSubOneMiBFormatsOnNormalTracksWhileAllowingShortInterludes() {
        val truncatedPreview = format(140, 128000, contentLength = 900_000L, approxDurationMs = "180000")
        val reliableOpus = format(251, 160000, mime = "audio/webm", contentLength = 3_500_000L, approxDurationMs = "180000")

        val ranked = rankedAudioFormats(
            listOf(truncatedPreview, reliableOpus),
            quality = AudioQuality.AUTO,
            metered = true,
            preferAac = false,
            dataSaverEnabled = false,
        )
        assertEquals(listOf(reliableOpus), ranked)

        val shortClip = format(140, 128000, contentLength = 400_000L, approxDurationMs = "25000")
        assertEquals(
            listOf(shortClip),
            rankedAudioFormats(listOf(shortClip), AudioQuality.AUTO, metered = true, preferAac = false),
        )
    }

    @Test fun rejectsVideoEvenWithoutDimensions() {
        val video = format(3, 256000, "video/mp4")
        assertFalse(video.isAudio)
        assertTrue(rankedAudioFormats(listOf(video), AudioQuality.HIGH, false, false).isEmpty())
    }

    @Test fun aacPreferenceFiltersOpusAndKeepsDubOnlyResponsesPlayable() {
        val aac = format(1, 128000, dub = true)
        val opus = format(2, 160000, "audio/webm")
        assertEquals(listOf(aac), rankedAudioFormats(listOf(opus, aac), AudioQuality.HIGH, false, true))
    }

    @Test fun hardwareAacBeatsComparableOpus() {
        val aac = format(1, 128000)
        val opus = format(2, 160000, "audio/webm")
        assertEquals(listOf(aac, opus), rankedAudioFormats(listOf(opus, aac), AudioQuality.HIGH, false, false))
    }

    @Test fun highBitrateOpusStillBeatsLowBitrateAac() {
        val lowAac = format(1, 48000)
        val opus = format(2, 160000, "audio/webm")
        assertEquals(listOf(opus, lowAac), rankedAudioFormats(listOf(lowAac, opus), AudioQuality.HIGH, false, false))
    }
}

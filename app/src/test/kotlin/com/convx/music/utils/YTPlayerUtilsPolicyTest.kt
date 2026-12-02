package com.convx.music.utils

import com.music.innertube.models.YouTubeClient
import com.music.innertube.models.response.PlayerResponse.StreamingData.Format
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YTPlayerUtilsPolicyTest {

    private fun videoFormat(
        itag: Int,
        height: Int,
        fps: Int = 30,
        bitrate: Int = 1_500_000,
        mime: String = "video/mp4; codecs=\"avc1.4d401f\"",
    ) = Format(
        itag = itag,
        url = "https://example.com/$itag",
        mimeType = mime,
        bitrate = bitrate,
        width = height * 16 / 9,
        height = height,
        contentLength = 10_000_000L,
        quality = "${height}p",
        fps = fps,
        qualityLabel = "${height}p",
        averageBitrate = bitrate,
        audioQuality = null,
        approxDurationMs = "180000",
        audioSampleRate = null,
        audioChannels = null,
        loudnessDb = null,
        lastModified = null,
        signatureCipher = null,
        cipher = null,
        audioTrack = null,
    )

    @Test
    fun `selectVideoFormats caps to smooth hardware h264 720p at 30fps`() {
        val f1080Avc = videoFormat(137, height = 1080, fps = 30, bitrate = 3_000_000)
        val f720Vp9 = videoFormat(247, height = 720, fps = 30, bitrate = 1_200_000, mime = "video/webm; codecs=\"vp9\"")
        val f720Fps60Avc = videoFormat(298, height = 720, fps = 60, bitrate = 2_400_000)
        val f720Avc = videoFormat(136, height = 720, fps = 30, bitrate = 1_400_000)
        val f480Avc = videoFormat(135, height = 480, fps = 30, bitrate = 700_000)
        val fAv1 = videoFormat(398, height = 720, fps = 30, bitrate = 900_000, mime = "video/mp4; codecs=\"av01.0.05M.08\"")

        val selected = YTPlayerUtils.selectVideoFormats(
            listOf(f1080Avc, f720Vp9, f720Fps60Avc, f480Avc, f720Avc, fAv1),
        )

        assertFalse(selected.contains(f1080Avc))
        assertEquals(f720Avc, selected.first())
        assertTrue(selected.indexOf(f480Avc) < selected.indexOf(f720Fps60Avc))
        assertTrue(selected.indexOf(f720Fps60Avc) < selected.indexOf(f720Vp9))
    }

    @Test
    fun `buildGooglevideoHeaders matches client identity and avoids web origin on mobile clients`() {
        val visionHeaders = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=VISIONOS&itag=136")
        assertEquals(YouTubeClient.VISIONOS.userAgent, visionHeaders["User-Agent"])
        assertFalse(visionHeaders.containsKey("Origin"))
        assertFalse(visionHeaders.containsKey("Referer"))

        val iosHeaders = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=IOS&itag=140")
        assertEquals(YouTubeClient.IOS.userAgent, iosHeaders["User-Agent"])
        assertFalse(iosHeaders.containsKey("Origin"))
        assertFalse(iosHeaders.containsKey("Referer"))

        val vrHeaders = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&itag=140")
        assertEquals(YouTubeClient.ANDROID_VR_1_43_32.userAgent, vrHeaders["User-Agent"])
        assertFalse(vrHeaders.containsKey("Origin"))

        val vr161Headers = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&cver=1.61.48&itag=140")
        assertEquals(YouTubeClient.ANDROID_VR_1_61_48.userAgent, vr161Headers["User-Agent"])

        val ipadHeaders = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=IOS&cver=21.03.3&itag=140")
        assertEquals(YouTubeClient.IPADOS.userAgent, ipadHeaders["User-Agent"])

        val webHeaders = YTPlayerUtils.buildGooglevideoHeaders("https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&itag=140")
        assertEquals(YouTubeClient.USER_AGENT_WEB, webHeaders["User-Agent"])
        assertEquals(YouTubeClient.ORIGIN_YOUTUBE_MUSIC, webHeaders["Origin"])
        assertEquals(YouTubeClient.REFERER_YOUTUBE_MUSIC, webHeaders["Referer"])
    }

    @Test
    fun `bot challenge retry only repeats guest resolution when visitorData actually rotated`() {
        assertTrue(
            YTPlayerUtils.shouldRetryPlaybackResolution(
                isFailure = true,
                isGeoRestricted = false,
                isBotChallenge = true,
                isLoggedIn = false,
                guestSessionRotated = true,
            )
        )
        assertFalse(
            YTPlayerUtils.shouldRetryPlaybackResolution(
                isFailure = true,
                isGeoRestricted = false,
                isBotChallenge = true,
                isLoggedIn = false,
                guestSessionRotated = false,
            )
        )
        assertFalse(
            YTPlayerUtils.shouldRetryPlaybackResolution(
                isFailure = true,
                isGeoRestricted = false,
                isBotChallenge = true,
                isLoggedIn = true,
                guestSessionRotated = false,
            )
        )
        assertFalse(
            YTPlayerUtils.shouldRetryPlaybackResolution(
                isFailure = true,
                isGeoRestricted = true,
                isBotChallenge = false,
                isLoggedIn = false,
                guestSessionRotated = true,
            )
        )
    }

    @Test
    fun `video and audio client lists contain no duplicate clients`() {
        val videoClients = YTPlayerUtils.VIDEO_STREAM_CLIENTS
        assertEquals(videoClients.distinct().size, videoClients.size)
        assertTrue(videoClients.none { it.useWebPoTokens })

        val audioClients = YTPlayerUtils.allStreamClients
        assertEquals(audioClients.distinct().size, audioClients.size)
    }
}

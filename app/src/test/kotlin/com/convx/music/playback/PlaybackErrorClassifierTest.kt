/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.playback

import androidx.media3.common.PlaybackException
import com.music.innertube.InnerTubeRateLimitException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaybackErrorClassifierTest {

    private fun errorOf(code: Int, cause: Throwable? = null, message: String = "") =
        PlaybackException(message, cause, code)

    @Test
    fun `classifies decoder reclaim before generic decoder init failure`() {
        val reclaim = errorOf(
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            cause = RuntimeException("codec reclaimed by resource manager")
        )
        assertEquals(PlaybackErrorType.DecoderReclaim, PlaybackErrorClassifier.classify(reclaim, isNetworkConnected = true))

        val ordinaryInitFailure = errorOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, cause = RuntimeException("no codec found"))
        assertEquals(PlaybackErrorType.Other, PlaybackErrorClassifier.classify(ordinaryInitFailure, isNetworkConnected = true))
    }

    @Test
    fun `classifies audio renderer before network when both could apply`() {
        val audioTrack = errorOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED)
        assertEquals(PlaybackErrorType.AudioRenderer, PlaybackErrorClassifier.classify(audioTrack, isNetworkConnected = false))
    }

    @Test
    fun `falls back to network type when offline regardless of error code`() {
        val unrelated = errorOf(PlaybackException.ERROR_CODE_REMOTE_ERROR)
        assertEquals(PlaybackErrorType.Network, PlaybackErrorClassifier.classify(unrelated, isNetworkConnected = false))
        assertEquals(PlaybackErrorType.Other, PlaybackErrorClassifier.classify(unrelated, isNetworkConnected = true))
    }

    @Test
    fun `detects page reload error via message keyword across languages`() {
        val reload = errorOf(PlaybackException.ERROR_CODE_REMOTE_ERROR, message = "The page needs to be reloaded")
        assertEquals(PlaybackErrorType.PageReload, PlaybackErrorClassifier.classify(reload, isNetworkConnected = true))
    }

    @Test
    fun `classifies wrapped bot detection and rate limit errors without IO retry storm`() {
        val remoteBot = errorOf(
            PlaybackException.ERROR_CODE_REMOTE_ERROR,
            message = "Stream was refused beyond YouTube's preview window; sign in to confirm that you're not a bot",
        )
        val wrappedByResolvingSource = errorOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            cause = IOException("Could not resolve playback source", remoteBot),
            message = "Source error",
        )
        assertEquals(PlaybackErrorType.BotDetection, PlaybackErrorClassifier.classify(wrappedByResolvingSource, isNetworkConnected = true))
        assertEquals(PlaybackErrorType.Network, PlaybackErrorClassifier.classify(wrappedByResolvingSource, isNetworkConnected = false))
        assertTrue(PlaybackErrorClassifier.hasRemoteResolutionFailure(wrappedByResolvingSource))

        val rateLimited = errorOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            cause = IOException("Could not resolve playback source", InnerTubeRateLimitException(5_000L)),
        )
        assertEquals(PlaybackErrorType.BotDetection, PlaybackErrorClassifier.classify(rateLimited, isNetworkConnected = true))
        assertFalse(PlaybackErrorClassifier.hasRemoteResolutionFailure(errorOf(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, cause = IOException("timeout"))))

        val loginRequired = errorOf(
            PlaybackException.ERROR_CODE_REMOTE_ERROR,
            message = "LOGIN_REQUIRED",
        )
        assertEquals(PlaybackErrorType.BotDetection, PlaybackErrorClassifier.classify(loginRequired, isNetworkConnected = true))
    }
}

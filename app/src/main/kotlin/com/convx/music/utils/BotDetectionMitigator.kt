/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.utils

import androidx.datastore.preferences.core.edit
import com.music.innertube.YouTube
import com.convx.music.constants.VisitorDataKey
import com.convx.music.utils.cipher.CipherDeobfuscator
import com.convx.music.utils.PlaybackLogManager
import com.convx.music.utils.PlaybackLogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Refreshes guest session metadata conservatively, preserving the existing identity
 * when a refresh fails. Authenticated sessions are handled by the account login flow.
 */
object BotDetectionMitigator {
    private const val TAG = "BotDetectionMitigator"

    // Serialize token refreshes so concurrent failures cannot overwrite newer visitor data.
    private val rotationMutex = Mutex()
    private const val REFRESH_COOLDOWN_MS = 5 * 60 * 1000L
    private const val BOT_CHALLENGE_COOLDOWN_MS = 20_000L
    private const val BOT_PREFETCH_BACKOFF_MS = 30_000L
    private const val NANOS_PER_MILLISECOND = 1_000_000L
    private const val REFRESH_COOLDOWN_NANOS = REFRESH_COOLDOWN_MS * NANOS_PER_MILLISECOND
    private const val BOT_CHALLENGE_COOLDOWN_NANOS = BOT_CHALLENGE_COOLDOWN_MS * NANOS_PER_MILLISECOND
    private const val BOT_PREFETCH_BACKOFF_NANOS = BOT_PREFETCH_BACKOFF_MS * NANOS_PER_MILLISECOND
    @Volatile
    private var lastRefreshNanos: Long? = null
    @Volatile
    private var lastBotChallengeNanos: Long? = null

    // Error reasons that indicate geographic restriction – NOT a bot signal.
    // Keep these specific to avoid false positives.
    private val GEO_ERROR_SIGNATURES = listOf(
        "not available in your country",
        "not available in your region",
        "not available in this country",
        "not available in this region",
        "geo-restricted",
        "GEO_RESTRICTED",
        "NOT_AVAILABLE_IN_THIS_COUNTRY",
        "only available in certain countries",
        "country restriction",
        "region restriction",
    )

    // Error reasons that strongly suggest bot / IP flagging by YouTube.
    private val BOT_ERROR_SIGNATURES = listOf(
        "Sign in to confirm",
        "confirm you're not a bot",
        "confirm that you're not a bot",
        "automated queries",
        "Error 2000",
        "This content isn't available on this device",
        "preview window",
        "LOGIN_REQUIRED",
        "rate limit active",
    )

    /**
     * Call this when a playback error occurs.
     * Returns true if rotation might help (all non-geo guest failures).
     */
    fun notifyPlaybackFailure(isLoggedIn: Boolean, errorMessage: String? = null): Boolean {
        if (isLoggedIn) return false
        return !isGeoError(errorMessage)
    }

    /** Records an explicit bot challenge / 429 so background prefetches pause briefly. */
    fun recordBotChallenge(nowNanos: Long = System.nanoTime()) {
        lastBotChallengeNanos = nowNanos
    }

    fun isRecentlyChallenged(nowNanos: Long = System.nanoTime()): Boolean {
        val last = lastBotChallengeNanos ?: return false
        return nowNanos - last < BOT_PREFETCH_BACKOFF_NANOS
    }

    internal fun resetForTest() {
        lastRefreshNanos = null
        lastBotChallengeNanos = null
    }

    /**
     * Rotates the guest session by obtaining a fresh visitorData token while preserving locale.
     * Explicit bot-detection challenges bypass the 5-minute generic cooldown (using a short 20s
     * floor instead) so flagged guest tokens do not keep looping for minutes.
     */
    suspend fun rotateGuestSession(forceOnBotChallenge: Boolean = false): Boolean = rotationMutex.withLock {
        if (!YouTube.cookie.isNullOrBlank()) return@withLock false
        val now = System.nanoTime()
        val lastRefreshAtNanos = lastRefreshNanos
        val cooldownNanos = if (forceOnBotChallenge) BOT_CHALLENGE_COOLDOWN_NANOS else REFRESH_COOLDOWN_NANOS
        if (!YouTube.visitorData.isNullOrBlank() &&
            lastRefreshAtNanos != null &&
            now - lastRefreshAtNanos < cooldownNanos
        ) {
            return@withLock false
        }
        Timber.tag(TAG).i("Refreshing guest session metadata (forceOnBotChallenge=$forceOnBotChallenge)")
        PlaybackLogManager.log(
            PlaybackLogLevel.BOT,
            "Refreshing guest session",
            "Preserving current visitorData until replacement succeeds"
        )

        val previousVisitorData = YouTube.visitorData
        var rotated = false
        withContext(Dispatchers.IO) {
            // Snapshot locale so the new token is issued for the user's actual region.
            val currentLocale = YouTube.locale

            YouTube.refreshVisitorData().onSuccess { newData ->
                lastRefreshNanos = System.nanoTime()
                rotated = previousVisitorData.isNullOrBlank() || newData != previousVisitorData
                Timber.tag(TAG).i(
                    "New visitorData obtained successfully for region ${currentLocale.gl} (changed=$rotated)."
                )

                // Keep the replacement token across process restarts.
                CipherDeobfuscator.appContext.dataStore.edit { settings ->
                    settings[VisitorDataKey] = newData
                }
            }.onFailure { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                Timber.tag(TAG).e(e, "Failed to refresh visitorData during rotation")
            }
        }
        rotated
    }

    fun isGeoError(message: String?): Boolean =
        message != null && GEO_ERROR_SIGNATURES.any { message.contains(it, ignoreCase = true) }

    fun isBotDetectionError(message: String?): Boolean {
        return message != null && BOT_ERROR_SIGNATURES.any { message.contains(it, ignoreCase = true) }
    }
}

package com.convx.music.utils.potoken

import android.webkit.CookieManager
import com.convx.music.utils.cipher.CipherDeobfuscator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

class PoTokenGenerator {
    private val TAG = "PoTokenGenerator"

    private val webViewSupported by lazy { runCatching { CookieManager.getInstance() }.isSuccess }
    private var webViewBadImpl = false // whether the system has a bad WebView implementation

    private val webPoTokenGenLock = Mutex()
    private var webPoTokenSessionId: String? = null
    private var webPoTokenStreamingPot: String? = null
    private var webPoTokenGenerator: PoTokenWebView? = null

    // Sync wrapper kept: some callers resolve playback off a suspend context.
    // Prefer getWebClientPoTokenSuspend from coroutines — same logic, no thread block.
    fun getWebClientPoToken(videoId: String, sessionId: String): PoTokenResult? {
        return try {
            runBlocking { getWebClientPoTokenSuspend(videoId, sessionId) }
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "poToken generation exception: ${e.javaClass.simpleName}: ${e.message}")
            when (e) {
                is BadWebViewException -> {
                    Timber.tag(TAG).e(e, "Could not obtain poToken because WebView is broken")
                    webViewBadImpl = true
                    null
                }
                else -> throw e // includes PoTokenException
            }
        }
    }

    suspend fun getWebClientPoTokenSuspend(videoId: String, sessionId: String): PoTokenResult? {
        Timber.tag(TAG).d("getWebClientPoToken called: videoId=$videoId, sessionId=$sessionId")
        Timber.tag(TAG).d("WebView state: supported=$webViewSupported, badImpl=$webViewBadImpl")
        if (!webViewSupported || webViewBadImpl) {
            Timber.tag(TAG).d("WebView not available: supported=$webViewSupported, badImpl=$webViewBadImpl")
            return null
        }

        return try {
            getWebClientPoToken(videoId, sessionId, forceRecreate = false)
        } catch (e: Exception) {
            Timber.tag(TAG).e(e, "poToken generation exception: ${e.javaClass.simpleName}: ${e.message}")
            when (e) {
                is BadWebViewException -> {
                    Timber.tag(TAG).e(e, "Could not obtain poToken because WebView is broken")
                    webViewBadImpl = true
                    null
                }
                else -> throw e // includes PoTokenException
            }
        }
    }

    suspend fun invalidateSession() {
        webPoTokenGenLock.withLock {
            val stale = webPoTokenGenerator
            webPoTokenGenerator = null
            webPoTokenSessionId = null
            webPoTokenStreamingPot = null
            if (stale != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    runCatching { stale.close() }
                }
            }
        }
    }

    /**
     * @param forceRecreate whether to force the recreation of [webPoTokenGenerator], to be used in
     * case the current [webPoTokenGenerator] threw an error last time
     * [PoTokenWebView.generatePoToken] was called
     */
    private suspend fun getWebClientPoToken(videoId: String, sessionId: String, forceRecreate: Boolean): PoTokenResult {
        Timber.tag(TAG).d("Web poToken requested: videoId=$videoId, sessionId=$sessionId")

        val (poTokenGenerator, streamingPot, hasBeenRecreated) =
            webPoTokenGenLock.withLock {
                val currentGenerator = webPoTokenGenerator
                val currentStreamingPot = webPoTokenStreamingPot
                val shouldRecreate =
                    forceRecreate ||
                        currentGenerator == null ||
                        currentGenerator.isExpired ||
                        webPoTokenSessionId != sessionId ||
                        currentStreamingPot == null

                if (shouldRecreate) {
                    Timber.tag(TAG).d("Creating new PoTokenWebView (forceRecreate=$forceRecreate)")
                    val staleGenerator = webPoTokenGenerator
                    webPoTokenGenerator = null
                    webPoTokenSessionId = null
                    webPoTokenStreamingPot = null

                    if (staleGenerator != null) {
                        withContext(NonCancellable + Dispatchers.Main) {
                            runCatching { staleGenerator.close() }
                        }
                    }

                    val newGenerator = PoTokenWebView.getNewPoTokenGenerator(CipherDeobfuscator.appContext)
                    val newStreamingPot = try {
                        // The streaming poToken must succeed before committing the session;
                        // otherwise a timeout leaves a half-initialized generator cached.
                        newGenerator.generatePoToken(sessionId)
                    } catch (t: Throwable) {
                        withContext(NonCancellable + Dispatchers.Main) {
                            runCatching { newGenerator.close() }
                        }
                        throw t
                    }
                    webPoTokenSessionId = sessionId
                    webPoTokenGenerator = newGenerator
                    webPoTokenStreamingPot = newStreamingPot
                    Timber.tag(TAG).d("Streaming poToken generated for sessionId=${webPoTokenSessionId?.take(20)}...")

                    Triple(newGenerator, newStreamingPot, true)
                } else {
                    Triple(currentGenerator, currentStreamingPot, false)
                }
            }

        val playerPot = try {
            poTokenGenerator.generatePoToken(videoId)
        } catch (throwable: Throwable) {
            if (hasBeenRecreated) {
                // the poTokenGenerator has just been recreated (and possibly this is already the
                // second time we try), so there is likely nothing we can do
                throw throwable
            } else {
                // retry, this time recreating the [webPoTokenGenerator] from scratch;
                // this might happen for example if the app goes in the background and the WebView
                // content is lost
                Timber.tag(TAG).e(throwable, "Failed to obtain poToken, retrying")
                return getWebClientPoToken(videoId = videoId, sessionId = sessionId, forceRecreate = true)
            }
        }

        Timber.tag(TAG).d("poToken generated successfully: player=${playerPot.take(20)}..., streaming=${streamingPot.take(20)}...")

        return PoTokenResult(playerPot, streamingPot)
    }
}

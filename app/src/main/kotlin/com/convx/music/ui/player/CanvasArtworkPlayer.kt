/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
// Apple Music player UI adapted from an open-source (GPL-3.0) base.

package com.convx.music.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import com.convx.music.LocalDownloadUtil
import com.convx.music.playback.ChunkedDataSource
import com.convx.music.utils.YTPlayerUtils
import okhttp3.OkHttpClient
import java.util.Locale
import android.view.ViewGroup
import android.view.TextureView
import android.view.ViewGroup.LayoutParams.MATCH_PARENT

@Composable
fun CanvasArtworkPlayer(
    primaryUrl: String?,
    fallbackUrl: String?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    // Matches the "$mediaId#canvas" key DownloadUtil.kt pre-caches the canvas
    // video under. Without it, this player has no way to hit that cache entry
    // even when one exists — it always re-fetches over the network, which
    // fails outright offline and can flicker/drop the overlay on a hiccup.
    mediaId: String? = null,
    onExhausted: () -> Unit = {},
    onReady: () -> Unit = {},
) {
    val context = LocalContext.current
    val primary = primaryUrl?.takeIf { it.isNotBlank() }
    val fallback = fallbackUrl?.takeIf { it.isNotBlank() }
    val initial = primary ?: fallback ?: return

    // Stop the decorative video when the app is backgrounded to save battery and heat.
    val lifecycleOwner = LocalLifecycleOwner.current
    var inForeground by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> inForeground = true
                Lifecycle.Event.ON_STOP -> inForeground = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val shouldPlay = isPlaying && inForeground
    var currentUrl by remember(initial) { mutableStateOf(initial) }
    var isVideoReady by remember(initial) { mutableStateOf(false) }
    val currentOnExhausted by rememberUpdatedState(onExhausted)
    val currentOnReady by rememberUpdatedState(onReady)

    val downloadUtil = LocalDownloadUtil.current.get()
    val mediaSourceFactory = rememberCanvasMediaSourceFactory()
    val exoPlayer =
        remember(initial) {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(mediaSourceFactory)
                .setLoadControl(createVideoLoadControl())
                .build()
                .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setMaxVideoFrameRate(30)
                    .setMaxVideoBitrate(2_500_000)
                    .build()
                setAudioAttributes(
                    AudioAttributes
                        .Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    false,
                )
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                playWhenReady = false
            }
        }

    LaunchedEffect(shouldPlay) {
        if (exoPlayer.playWhenReady != shouldPlay) {
            exoPlayer.playWhenReady = shouldPlay
        }
    }

    DisposableEffect(exoPlayer, primary, fallback) {
        val listener =
            object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    val next =
                        when (currentUrl) {
                            primary -> fallback
                            else -> null
                        }
                    if (!next.isNullOrBlank() && next != currentUrl) {
                        currentUrl = next
                        isVideoReady = false
                    } else {
                        // Both this artwork's own URLs are dead — let the caller
                        // try a different candidate (a different provider's match)
                        // instead of just leaving the screen blank.
                        currentOnExhausted()
                    }
                }

                override fun onRenderedFirstFrame() {
                    isVideoReady = true
                    currentOnReady()
                }
            }
        exoPlayer.addListener(listener)
        onDispose { exoPlayer.removeListener(listener) }
    }

    LaunchedEffect(currentUrl, exoPlayer) {
        val normalized = currentUrl.trim()
        val mimeType = canvasMimeType(normalized, primary, fallback)

        val mediaItem =
            MediaItem.Builder()
                .setUri(normalized)
                .setMimeType(mimeType)
                .apply {
                    // Same key DownloadUtil.kt pre-caches this canvas video
                    // under — without it CacheDataSource has no way to find
                    // an already-downloaded copy and always hits the network.
                    // Avoid writing HLS manifests under the shared MP4 canvas key.
                    val cacheKey = if (!mediaId.isNullOrBlank() &&
                        (mimeType != MimeTypes.APPLICATION_M3U8 || downloadUtil.downloadCache.isCached("$mediaId#canvas", 0, 1))
                    ) "$mediaId#canvas" else null
                    if (cacheKey != null) setCustomCacheKey(cacheKey)
                }
                .build()

        exoPlayer.stop()
        isVideoReady = false
        exoPlayer.setMediaItem(mediaItem)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = shouldPlay
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (isVideoReady) 1f else 0f,
        // Use a longer fade to blend the loop into the still.
        animationSpec = tween(durationMillis = 650, easing = SeamlessEasing),
        label = "canvasAlpha"
    )

    AndroidView(
        factory = { viewContext ->
            AspectRatioFrameLayout(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                
                val textureView = TextureView(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                }
                addView(textureView)
                exoPlayer.setVideoTextureView(textureView)
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
            }
        },
        update = { view ->
            // AspectRatioFrameLayout handles itself, no specific update needed here
        },
        modifier = modifier.graphicsLayer { this.alpha = alpha },
    )
}


/**
 * Shared OkHttp client for Video Mode and Canvas playback, inheriting IPv4-first DNS,
 * dynamic proxy/auth, pooling, and timeouts from [YTPlayerUtils.httpClient] while matching
 * googlevideo client headers (`VISIONOS`, `IOS`, `ANDROID_VR_*`, `WEB*`, etc.).
 */
internal fun buildCanvasOkHttpClient(): OkHttpClient =
    YTPlayerUtils.httpClient.newBuilder()
        .addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host.lowercase(Locale.ROOT)
            val isYouTubeMediaHost =
                host == "googlevideo.com" ||
                    host.endsWith(".googlevideo.com") ||
                    host == "googleusercontent.com" ||
                    host.endsWith(".googleusercontent.com") ||
                    host == "youtube.com" ||
                    host.endsWith(".youtube.com") ||
                    host == "youtube-nocookie.com" ||
                    host.endsWith(".youtube-nocookie.com") ||
                    host == "ytimg.com" ||
                    host.endsWith(".ytimg.com")

            if (!isYouTubeMediaHost) return@addInterceptor chain.proceed(request)

            val builder = request.newBuilder()
            YTPlayerUtils.buildGooglevideoHeaders(request.url.toString()).forEach { (name, value) ->
                builder.header(name, value)
            }
            chain.proceed(builder.build())
        }
        .build()

internal fun createVideoLoadControl(): DefaultLoadControl =
    DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            15_000,
            30_000,
            750,
            2_000,
        )
        .setBackBuffer(10_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

private val sharedCanvasOkHttpClient: OkHttpClient by lazy { buildCanvasOkHttpClient() }

/** Canvas loops and Video Mode streams share client headers, chunked googlevideo transport, and LRU caching. */
@Composable
internal fun rememberCanvasMediaSourceFactory(): DefaultMediaSourceFactory {
    val context = LocalContext.current
    val downloadUtil = LocalDownloadUtil.current.get()
    val okHttpClient = remember { sharedCanvasOkHttpClient }
    return remember(okHttpClient, downloadUtil) {
        val upstreamFactory = DefaultDataSource.Factory(
            context,
            ChunkedDataSource.Factory(OkHttpDataSource.Factory(okHttpClient)),
        )
        val playerCacheFactory = CacheDataSource.Factory()
            .setCache(downloadUtil.playerCache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        DefaultMediaSourceFactory(
            CacheDataSource.Factory()
                .setCache(downloadUtil.downloadCache)
                .setUpstreamDataSourceFactory(playerCacheFactory)
                .setCacheWriteDataSinkFactory(null)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR),
        )
    }
}

/** HLS vs MP4 for a canvas URL; unknown extensions on the primary default to HLS (Apple). */
internal fun canvasMimeType(normalized: String, primary: String?, fallback: String?): String =
    when {
        normalized.contains(".m3u8", ignoreCase = true) ||
            normalized.lowercase(Locale.ROOT).split('?').first().endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
        normalized.lowercase(Locale.ROOT).contains(".mp4") -> MimeTypes.VIDEO_MP4
        primary != null && normalized == primary.trim() ->
            if (normalized.contains("apple.com") || normalized.contains("music.apple") || !normalized.contains(".mp4")) {
                MimeTypes.APPLICATION_M3U8
            } else {
                MimeTypes.VIDEO_MP4
            }
        fallback != null && normalized == fallback.trim() -> MimeTypes.VIDEO_MP4
        else -> MimeTypes.APPLICATION_M3U8
    }

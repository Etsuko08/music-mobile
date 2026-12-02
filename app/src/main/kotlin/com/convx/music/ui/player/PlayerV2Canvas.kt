/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */
// Apple Music player UI adapted from an open-source (GPL-3.0) base.

package com.convx.music.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.view.TextureView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.Gravity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import com.convx.music.applecanvas.AppleMusicCanvasProvider
import com.convx.music.canvas.CanvasArtwork
import com.convx.music.canvas.TidalCanvasProvider
import com.convx.music.constants.CanvasSource
import com.convx.music.constants.CanvasSourceKey
import com.convx.music.constants.CanvasThumbnailAnimationKey
import com.convx.music.models.MediaMetadata
import com.convx.music.utils.rememberEnumPreference
import com.convx.music.utils.rememberPreference
import com.convx.music.convxcanvas.ConvxCanvasProvider
import com.convx.music.utils.SpotifyCanvasLookup
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.Locale

/*
 * One muted canvas player and decoder are shared by the cover and lyrics/queue surfaces.
 * The latest attached surface receives video; each surface fades in on its first frame.
 * Track changes fade out the current loop before loading and fading in the next one.
 */

/** A canvas video's colour identity: a few small frames sampled once, stitched. */
@Immutable
class CanvasVideoLook(
    val mediaId: String,
    /** 2x2 grid of sampled frames -- palette extraction reads the whole clip's colours. */
    val stitched: Bitmap,
    /** One representative frame, for the blurred-artwork backgrounds. */
    val representative: Bitmap,
    val liveFrameVersion: Long = 0L,
)

/**
 * Per-track video looks. Colours are extracted ONCE per video from [SAMPLE_COUNT] tiny
 * readbacks spread over its first seconds -- never per frame -- and cached, so a replay or
 * a revisit is instant and the background eases between two fixed palettes.
 */
object CanvasVideoLooks {
    private val cache = android.util.LruCache<String, CanvasVideoLook>(24)
    private val latest = mutableStateOf<CanvasVideoLook?>(null)

    /** Composition-safe: re-reads when a new look lands, never per frame. */
    fun forMedia(mediaId: String?): CanvasVideoLook? {
        if (mediaId == null) return null
        val newest = latest.value
        return if (newest?.mediaId == mediaId) newest else cache.get(mediaId)
    }

    internal fun has(mediaId: String): Boolean = cache.get(mediaId) != null

    internal fun publish(look: CanvasVideoLook) {
        cache.put(look.mediaId, look)
        latest.value = look
    }

    internal fun publishLiveFrame(mediaId: String, frame: Bitmap, stitched: Bitmap) {
        val look = CanvasVideoLook(mediaId, stitched, frame, android.os.SystemClock.uptimeMillis())
        cache.put(mediaId, look)
        latest.value = look
    }
}

private const val SAMPLE_COUNT = 4
private const val SAMPLE_SIZE_PX = 96
private const val SAMPLE_START_MS = 450L
private const val SAMPLE_GAP_MS = 1_100L

/**
 * Samples [mediaId]'s look off [texture]. Main thread (TextureView.getBitmap), but only
 * four 96px readbacks across ~4s; the stitch runs on Default.
 */
internal suspend fun sampleCanvasVideoLook(mediaId: String, texture: () -> TextureView?) {
    if (CanvasVideoLooks.has(mediaId)) return
    val frames = ArrayList<Bitmap>(SAMPLE_COUNT)
    delay(SAMPLE_START_MS)
    for (i in 0 until SAMPLE_COUNT) {
        if (i > 0) delay(SAMPLE_GAP_MS)
        val view = texture()?.takeIf { it.isAvailable } ?: break
        view.getBitmap(SAMPLE_SIZE_PX, SAMPLE_SIZE_PX)?.let(frames::add)
    }
    if (frames.isEmpty()) return
    val stitched = withContext(Dispatchers.Default) {
        val out = Bitmap.createBitmap(SAMPLE_SIZE_PX * 2, SAMPLE_SIZE_PX * 2, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(out)
        // Short clips or an early stop repeat frames rather than leave black quadrants,
        // which would drag every palette toward black.
        for (slot in 0 until 4) {
            canvas.drawBitmap(
                frames[slot % frames.size],
                (slot % 2) * SAMPLE_SIZE_PX.toFloat(),
                (slot / 2) * SAMPLE_SIZE_PX.toFloat(),
                null,
            )
        }
        out
    }
    CanvasVideoLooks.publish(CanvasVideoLook(mediaId, stitched, frames[frames.size / 2]))
}

private const val LIVE_FRAME_SAMPLE_MS = 1_200L
private const val LIVE_FRAME_SAMPLE_PX = 48

internal suspend fun sampleLiveCanvasVideoLook(mediaId: String, texture: () -> TextureView?) {
    while (currentCoroutineContext().isActive) {
        delay(LIVE_FRAME_SAMPLE_MS)
        val frame = texture()?.takeIf { it.isAvailable }?.getBitmap(LIVE_FRAME_SAMPLE_PX, LIVE_FRAME_SAMPLE_PX) ?: continue
        val stitched = withContext(Dispatchers.Default) {
            Bitmap.createBitmap(LIVE_FRAME_SAMPLE_PX * 2, LIVE_FRAME_SAMPLE_PX * 2, Bitmap.Config.ARGB_8888).also { bitmap ->
                val canvas = android.graphics.Canvas(bitmap)
                for (y in 0..1) for (x in 0..1) {
                    canvas.drawBitmap(frame, x * LIVE_FRAME_SAMPLE_PX.toFloat(), y * LIVE_FRAME_SAMPLE_PX.toFloat(), null)
                }
            }
        }
        CanvasVideoLooks.publishLiveFrame(mediaId, frame, stitched)
    }
}

/**
 * The morph's hook into the live video: at flight start the overlay grabs one poster of
 * the frame on screen (paused while collapsed, so it is also the frame the open lands on)
 * and dissolves the travelling cover into it, so mini -> player lands ON the video.
 */
internal object CanvasPosterSource {
    @JvmField var controller: CanvasVideoController? = null
    // Called from composition at flight start; reads nothing into the caller's snapshot
    // scope, so the overlay does not recompose along with the video's fades.
    fun capture(mediaId: String?): Bitmap? =
        androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { controller?.capturePoster(mediaId) }
}

@Stable
class CanvasVideoController internal constructor(
    internal val exoPlayer: ExoPlayer,
    private val scope: CoroutineScope,
    private val hasDownloadedCanvas: (String) -> Boolean = { false },
    private val evictVideoStreamCache: (String) -> Unit = {},
) {
    /** Loop-level dissolve: out on a track change, in on the first frame. */
    internal val fade = Animatable(0f)
    internal var videoAspect by mutableFloatStateOf(1f)
        private set
    /** The texture that has received a frame since it was bound; surfaces dissolve on it. */
    internal var surfaceWithFrame by mutableStateOf<TextureView?>(null)
        private set

    private var loadingMediaId: String? = null
    private var loadingUrl: String? = null
    private var primary: String? = null
    private var fallback: String? = null
    private var loadingVideoStream: com.convx.music.utils.YTPlayerUtils.VideoStream? = null
    private var frameMediaId: String? = null
    private var boundTexture: TextureView? = null
    private val attached = ArrayList<Pair<Any, TextureView>>()
    private var fadeInJob: Job? = null
    private var liveSampleJob: Job? = null
    private var videoLoadTimeoutJob: Job? = null
    private var lastSyncSeekElapsedMs = 0L
    internal var videoReady by mutableStateOf(false)
        private set
    internal var videoFailed by mutableStateOf(false)
        private set
    internal var videoLoading by mutableStateOf(false)
        private set
    /** True while the decoder holds a song video (not the cover canvas loop). */
    internal var showingVideo by mutableStateOf(false)
        private set

    internal fun attach(token: Any, view: TextureView) {
        attached.removeAll { it.first === token }
        attached.add(token to view)
        bind(view)
    }

    internal fun detach(token: Any) {
        val wasTop = attached.lastOrNull()?.first === token
        attached.removeAll { it.first === token }
        if (wasTop) bind(attached.lastOrNull()?.second)
    }

    internal fun onSurfaceFrame(view: TextureView) {
        if (boundTexture === view && surfaceWithFrame !== view) surfaceWithFrame = view
    }

    private fun bind(view: TextureView?) {
        if (boundTexture === view) return
        boundTexture = view
        surfaceWithFrame = null
        if (view == null) exoPlayer.clearVideoSurface() else exoPlayer.setVideoTextureView(view)
    }

    internal fun onFirstFrame() {
        frameMediaId = loadingMediaId
        surfaceWithFrame = boundTexture
        if (loadingVideoStream != null) {
            videoLoadTimeoutJob?.cancel()
            videoReady = true
            videoFailed = false
            videoLoading = false
        }
        fadeInJob?.cancel()
        fadeInJob = scope.launch { fade.animateTo(1f, tween(VIDEO_FADE_IN_MS, easing = SeamlessEasing)) }
        val id = loadingMediaId ?: return
        // Skip continuous live GPU frame sampling during YouTube Video Mode so hardware video
        // decoding does not compete with Main-thread TextureView readbacks and backdrop re-blurs.
        if (loadingVideoStream == null) {
            scope.launch { sampleCanvasVideoLook(id) { boundTexture } }
        }
    }

    internal fun onVideoSize(size: VideoSize) {
        if (size.width > 0 && size.height > 0) videoAspect = size.width.toFloat() / size.height
    }

    internal fun onError() {
        val failedStream = loadingVideoStream
        if (failedStream != null) {
            videoLoadTimeoutJob?.cancel()
            videoReady = false
            videoFailed = true
            videoLoading = false
            runCatching { com.convx.music.utils.YTPlayerUtils.forceRefreshForVideo(failedStream.videoId) }
            runCatching { evictVideoStreamCache(failedStream.videoId) }
            return
        }
        val next = if (loadingUrl == primary) fallback else null
        val id = loadingMediaId
        if (id != null && !next.isNullOrBlank() && next != loadingUrl) {
            loadingUrl = next
            exoPlayer.setMediaItem(mediaItem(id, next))
            exoPlayer.prepare()
        }
    }

    internal fun onVideoEnded() {
        if (loadingVideoStream != null) {
            videoLoadTimeoutJob?.cancel()
            videoLoading = false
            videoFailed = false
            // Shorter OMVs opened past their end reach STATE_ENDED without rendering a frame;
            // keep the surface non-failed instead of spinning until the 20s load timeout.
            videoReady = true
        }
    }

    internal fun beginStreamReload() {
        val stream = loadingVideoStream ?: return
        videoLoadTimeoutJob?.cancel()
        videoLoadTimeoutJob = null
        loadingVideoStream = null
        loadingUrl = null
        videoReady = false
        videoFailed = false
        videoLoading = true
        lastSyncSeekElapsedMs = 0L
        runCatching { evictVideoStreamCache(stream.videoId) }
        runCatching { exoPlayer.stop() }
        runCatching { exoPlayer.clearMediaItems() }
    }

    internal suspend fun load(mediaId: String?, primary: String?, fallback: String?, fadeOutMillis: Int) {
        showingVideo = false
        if (loadingVideoStream != null) {
            loadingVideoStream = null
            liveSampleJob?.cancel()
            liveSampleJob = null
        }
        val url = primary ?: fallback
        if (mediaId == loadingMediaId && url == loadingUrl) return
        fadeInJob?.cancel()
        if (fade.value > 0f) fade.animateTo(0f, tween(fadeOutMillis, easing = SeamlessEasing))
        loadingMediaId = mediaId
        loadingUrl = url
        videoReady = false
        videoFailed = false
        videoLoading = false
        this.primary = primary
        this.fallback = fallback
        frameMediaId = null
        surfaceWithFrame = null
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        if (mediaId == null || url == null) return
        exoPlayer.setMediaItem(mediaItem(mediaId, url))
        exoPlayer.repeatMode = Player.REPEAT_MODE_ONE
        exoPlayer.prepare()
    }

    internal suspend fun loadVideo(
        stream: com.convx.music.utils.YTPlayerUtils.VideoStream,
        startPositionMs: Long,
        fadeOutMillis: Int,
        startPositionProvider: () -> Long = { startPositionMs },
    ) {
        if (loadingVideoStream?.videoId == stream.videoId && loadingVideoStream?.url == stream.url) return
        fadeInJob?.cancel()
        liveSampleJob?.cancel()
        liveSampleJob = null
        val switchFadeOutMs = fadeOutMillis.coerceIn(0, VIDEO_SWITCH_FADE_OUT_MS)
        if (fade.value > 0f) {
            if (switchFadeOutMs > 0) {
                fadeInJob = scope.launch { fade.animateTo(0f, tween(switchFadeOutMs, easing = SeamlessEasing)) }
            } else {
                fade.snapTo(0f)
            }
        }
        showingVideo = true
        loadingVideoStream = stream
        loadingMediaId = stream.mediaId
        loadingUrl = stream.url
        primary = stream.url
        fallback = null
        frameMediaId = null
        surfaceWithFrame = null
        videoReady = false
        videoFailed = false
        videoLoading = true
        lastSyncSeekElapsedMs = 0L
        videoLoadTimeoutJob?.cancel()
        videoLoadTimeoutJob = scope.launch {
            kotlinx.coroutines.delay(VIDEO_LOAD_TIMEOUT_MS)
            if (loadingVideoStream?.videoId == stream.videoId && !videoReady && videoLoading) {
                Timber.tag(VIDEO_TAG).w("Video load timed out for ${stream.videoId}")
                videoLoading = false
                videoFailed = true
            }
        }
        exoPlayer.repeatMode = Player.REPEAT_MODE_OFF
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        val resolvedStartMs = startPositionProvider().coerceAtLeast(0L)
        exoPlayer.setMediaItem(
            MediaItem.Builder()
                .setUri(stream.url.trim())
                .setMimeType(stream.mimeType)
                .setCustomCacheKey("$VIDEO_CACHE_PREFIX${stream.videoId}")
                .build(),
            resolvedStartMs,
        )
        exoPlayer.prepare()
    }

    /**
     * Stops and clears the decoder without loading a replacement.
     *
     * Leaving video mode used to rely on the following canvas load, which could
     * early-return and leave the picture (and the hardware decoder) running under
     * the song UI. This is unconditional and cheap, so callers can always run it
     * before deciding what to play next.
     */
    internal fun stopVideo() {
        if (!showingVideo && loadingVideoStream == null) return
        videoLoadTimeoutJob?.cancel()
        videoLoadTimeoutJob = null
        liveSampleJob?.cancel()
        liveSampleJob = null
        fadeInJob?.cancel()
        showingVideo = false
        loadingVideoStream = null
        loadingMediaId = null
        loadingUrl = null
        primary = null
        fallback = null
        frameMediaId = null
        surfaceWithFrame = null
        videoReady = false
        videoFailed = false
        videoLoading = false
        lastSyncSeekElapsedMs = 0L
        runCatching { exoPlayer.stop() }
        runCatching { exoPlayer.clearMediaItems() }
        // Deliberately keep the TextureView bound: the canvas loop that loads next
        // reuses this surface, and un-binding here would blank it until the pane
        // re-attaches. stop()/clearMediaItems() already release the video decoder.
        scope.launch { runCatching { fade.snapTo(0f) } }
    }

    internal fun seekTo(positionMs: Long) {
        if (loadingVideoStream != null) {
            lastSyncSeekElapsedMs = android.os.SystemClock.elapsedRealtime()
            exoPlayer.seekTo(positionMs.coerceAtLeast(0L))
        }
    }

    internal fun synchronizeTo(audioPlayer: Player) {
        if (loadingVideoStream == null || videoFailed) return
        val shouldPlay = audioPlayer.isPlaying
        if (exoPlayer.playWhenReady != shouldPlay) {
            exoPlayer.playWhenReady = shouldPlay
        }
        val targetSpeed = audioPlayer.playbackParameters.speed
        if (exoPlayer.playbackParameters.speed != targetSpeed) {
            exoPlayer.setPlaybackSpeed(targetSpeed)
        }
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (exoPlayer.playbackState == Player.STATE_READY &&
            nowMs - lastSyncSeekElapsedMs < VIDEO_SYNC_SEEK_COOLDOWN_MS
        ) {
            return
        }
        computeVideoSyncTargetMs(
            videoPlaybackState = exoPlayer.playbackState,
            videoPositionMs = exoPlayer.currentPosition,
            videoDurationMs = exoPlayer.duration,
            audioPositionMs = audioPlayer.currentPosition,
        )?.let { targetMs ->
            lastSyncSeekElapsedMs = nowMs
            exoPlayer.seekTo(targetMs)
        }
    }

    internal fun retryVideo() {
        val stream = loadingVideoStream ?: return
        videoReady = false
        videoFailed = false
        videoLoading = true
        lastSyncSeekElapsedMs = 0L
        videoLoadTimeoutJob?.cancel()
        videoLoadTimeoutJob = scope.launch {
            kotlinx.coroutines.delay(VIDEO_LOAD_TIMEOUT_MS)
            if (!videoReady && videoLoading) {
                Timber.tag(VIDEO_TAG).w("Video retry timed out for ${stream.videoId}")
                videoLoading = false
                videoFailed = true
            }
        }
        exoPlayer.setMediaItem(
            MediaItem.Builder()
                .setUri(stream.url.trim())
                .setMimeType(stream.mimeType)
                .setCustomCacheKey("$VIDEO_CACHE_PREFIX${stream.videoId}")
                .build(),
            exoPlayer.currentPosition.coerceAtLeast(0L),
        )
        exoPlayer.prepare()
    }

    private fun mediaItem(mediaId: String, url: String): MediaItem {
        val normalized = url.trim()
        val mimeType = canvasMimeType(normalized, primary, fallback)
        return MediaItem.Builder()
            .setUri(normalized)
            .setMimeType(mimeType)
            .apply {
                // Same key DownloadUtil pre-caches canvas loops under; skip for online
                // HLS manifests so they cannot poison the MP4 canvas cache key.
                if (mimeType != androidx.media3.common.MimeTypes.APPLICATION_M3U8 || hasDownloadedCanvas(mediaId)) {
                    setCustomCacheKey("$mediaId#canvas")
                }
            }
            .build()
    }

    /** A still of the frame on screen, <= 720px, or null when no video is showing. */
    internal fun capturePoster(mediaId: String?): Bitmap? {
        if (mediaId == null || frameMediaId != mediaId || fade.value < 0.99f) return null
        val view = boundTexture?.takeIf { it.isAvailable && it === surfaceWithFrame } ?: return null
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return null
        val scale = minOf(1f, POSTER_MAX_PX / maxOf(w, h))
        return runCatching {
            view.getBitmap((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
        }.getOrNull()
    }
}

private const val VIDEO_FADE_IN_MS = 750
private const val VIDEO_FADE_OUT_MAX_MS = 1_400
private const val VIDEO_SWITCH_FADE_OUT_MS = 160
internal const val VIDEO_SYNC_THRESHOLD_MS = 1_200L
internal const val VIDEO_END_MARGIN_MS = 500L
private const val VIDEO_SYNC_SEEK_COOLDOWN_MS = 2_000L
private const val POSTER_MAX_PX = 720f
private const val VIDEO_TAG = "CanvasVideo"
private const val VIDEO_CACHE_PREFIX = "etsuko-video-picture:"
/** A dead googlevideo connection can otherwise buffer forever with no error. */
private const val VIDEO_LOAD_TIMEOUT_MS = 20_000L

internal fun computeVideoSyncTargetMs(
    videoPlaybackState: Int,
    videoPositionMs: Long,
    videoDurationMs: Long,
    audioPositionMs: Long,
    syncThresholdMs: Long = VIDEO_SYNC_THRESHOLD_MS,
    endMarginMs: Long = VIDEO_END_MARGIN_MS,
): Long? {
    if (videoPlaybackState != Player.STATE_READY && videoPlaybackState != Player.STATE_ENDED) {
        return null
    }
    val safeAudioPos = audioPositionMs.coerceAtLeast(0L)
    val safeVideoPos = videoPositionMs.coerceAtLeast(0L)
    val validDuration = videoDurationMs.takeIf { it != C.TIME_UNSET && it > 0L }
    if (videoPlaybackState == Player.STATE_ENDED) {
        if (validDuration == null) return null
        return if (safeAudioPos < validDuration - syncThresholdMs) safeAudioPos else null
    }
    if (validDuration != null && safeAudioPos >= validDuration - endMarginMs) {
        return null
    }
    return if (kotlin.math.abs(safeVideoPos - safeAudioPos) > syncThresholdMs) {
        safeAudioPos
    } else {
        null
    }
}

/**
 * V2's single canvas decoder. [isPlaying] should already fold in "sheet not collapsed";
 * [trackFadeMillis] is the ambient transition length (the DJ crossfade while one runs).
 */
@Composable
fun rememberCanvasVideoController(
    mediaMetadata: MediaMetadata?,
    isPlaying: Boolean,
    trackFadeMillis: Int,
    videoStream: com.convx.music.utils.YTPlayerUtils.VideoStream? = null,
    videoStartPositionMs: Long = 0L,
    videoStartPositionProvider: () -> Long = { videoStartPositionMs },
): CanvasVideoController {
    val context = LocalContext.current
    val downloadUtil = com.convx.music.LocalDownloadUtil.current.get()
    val mediaSourceFactory = rememberCanvasMediaSourceFactory()
    val scope = rememberCoroutineScope()
    val latestStartPositionProvider by rememberUpdatedState(videoStartPositionProvider)
    val controller = remember {
        val player = ExoPlayer.Builder(context)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(createVideoLoadControl())
            .build()
            .apply {
                trackSelectionParameters = trackSelectionParameters
                    .buildUpon()
                    .setMaxVideoFrameRate(30)
                    .setMaxVideoBitrate(2_500_000)
                    // A 1080p+ surface buys nothing on a phone and costs a decoder
                    // slot on the SoCs that only have one or two (many MediaTek
                    // devices). 720p landscape and portrait stays allowed.
                    .setMaxVideoSize(1280, 1280)
                    .build()
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    false,
                )
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                playWhenReady = false
            }
        CanvasVideoController(
            exoPlayer = player,
            scope = scope,
            hasDownloadedCanvas = { id -> downloadUtil.downloadCache.isCached("$id#canvas", 0, 1) },
            evictVideoStreamCache = { videoId ->
                runCatching { downloadUtil.playerCache.removeResource("$VIDEO_CACHE_PREFIX$videoId") }
            },
        )
    }
    DisposableEffect(controller) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = controller.onFirstFrame()
            override fun onVideoSizeChanged(videoSize: VideoSize) = controller.onVideoSize(videoSize)
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) controller.onVideoEnded()
            }
            override fun onPlayerError(error: PlaybackException) = controller.onError()
        }
        controller.exoPlayer.addListener(listener)
        CanvasPosterSource.controller = controller
        onDispose {
            if (CanvasPosterSource.controller === controller) CanvasPosterSource.controller = null
            controller.exoPlayer.removeListener(listener)
            controller.exoPlayer.release()
        }
    }

    // Decorative: never decode with the app in the background.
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
    LaunchedEffect(shouldPlay) { controller.exoPlayer.playWhenReady = shouldPlay }

    val enableCanvas by rememberPreference(CanvasThumbnailAnimationKey, defaultValue = true)
    val (canvasSource) = rememberEnumPreference(CanvasSourceKey, defaultValue = CanvasSource.AUTO)
    val mediaId = mediaMetadata?.id
    val latestMetadata by rememberUpdatedState(mediaMetadata)
    // produceState keeps its previous value while keys change, so tag each result with its track ID.
    val fetched by produceState<Pair<String?, CanvasArtwork?>?>(null, mediaId, canvasSource, enableCanvas) {
        val metadata = latestMetadata
        value = mediaId to if (!enableCanvas || metadata == null) null else fetchCanvasArtwork(context, metadata, canvasSource)
    }
    val artwork = fetched?.takeIf { it.first == mediaId }?.second
    val fadeOut = trackFadeMillis.coerceAtMost(VIDEO_FADE_OUT_MAX_MS)
    val primary = artwork?.preferredAnimationUrl?.takeIf { it.isNotBlank() }
    val fallback = artwork?.animated?.takeIf { it.isNotBlank() }
    LaunchedEffect(mediaId, primary, fallback, videoStream) {
        if (videoStream != null) {
            controller.loadVideo(
                stream = videoStream,
                startPositionMs = latestStartPositionProvider(),
                fadeOutMillis = fadeOut,
                startPositionProvider = { latestStartPositionProvider() },
            )
        } else {
            // Leaving video mode: stop the picture straight away so a video can
            // never keep playing under the song UI, then load the canvas loop.
            controller.stopVideo()
            controller.load(mediaId, primary, fallback, fadeOut)
        }
    }
    return controller
}

/**
 * A surface showing [controller]'s video. Crop-fills its bounds (the poster the morph
 * captures is drawn the same way), and dissolves in on its own first frame.
 */
@Composable
fun CanvasVideoSurface(
    controller: CanvasVideoController?,
    modifier: Modifier = Modifier,
    crop: Boolean = true,
    onFrame: (() -> Unit)? = null,
) {
    if (controller == null) return
    val token = remember { Any() }
    var texture by remember { mutableStateOf<TextureView?>(null) }
    val surfaceAlpha = remember { Animatable(0f) }
    val hasFrame = texture != null && controller.surfaceWithFrame === texture
    LaunchedEffect(hasFrame) {
        // Only ever dissolves IN: a surface that loses the output keeps its last frame
        // (TextureView retains it), and loop-level fades belong to controller.fade.
        if (hasFrame) surfaceAlpha.animateTo(1f, tween(SURFACE_FADE_IN_MS, easing = SeamlessEasing))
    }
    DisposableEffect(token) { onDispose { controller.detach(token) } }
    val aspect = controller.videoAspect
    AndroidView(
        factory = { viewContext ->
            FrameLayout(viewContext).apply {
                clipChildren = true
                clipToPadding = true
                addView(AspectRatioFrameLayout(viewContext).apply {
                    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    resizeMode = if (crop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    val view = com.convx.music.artistvideo.VideoFrameTextureView(viewContext).apply {
                        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                    view.onFrame = {
                        controller.onSurfaceFrame(view)
                        onFrame?.invoke()
                    }
                    addView(view)
                    texture = view
                    controller.attach(token, view)
                }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
            }
        },
        update = {
            val frame = it.getChildAt(0) as AspectRatioFrameLayout
            frame.setAspectRatio(aspect)
            frame.resizeMode = if (crop) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT
            val frameView = frame.getChildAt(0) as? com.convx.music.artistvideo.VideoFrameTextureView
            frameView?.let { view ->
                view.onFrame = {
                    controller.onSurfaceFrame(view)
                    onFrame?.invoke()
                }
            }
        },
        modifier = modifier.graphicsLayer {
            clip = true
            alpha = controller.fade.value * surfaceAlpha.value
        },
    )
}

private const val SURFACE_FADE_IN_MS = 420

private suspend fun fetchCanvasArtwork(context: Context, metadata: MediaMetadata, canvasSource: CanvasSource): CanvasArtwork? {
    val cacheKey = "${metadata.id}:${canvasSource.name}"
    CanvasArtworkPlaybackCache.get(cacheKey)?.let { return it }
    val countryCode = Locale.getDefault().country
    val storefront = if (countryCode.length == 2) countryCode.lowercase(Locale.ROOT) else "us"
    val fetched = withContext(Dispatchers.IO) {
        runCatching {
            val songTitle = metadata.title
            val artistName = metadata.artists.firstOrNull()?.name ?: ""
            val albumName = metadata.album?.title ?: ""
            when (canvasSource) {
                CanvasSource.AUTO ->
                    SpotifyCanvasLookup.getBySongArtist(context, songTitle, artistName)
                        ?: AppleMusicCanvasProvider.getBySongArtist(songTitle, artistName, albumName, storefront)
                        ?.takeIf { !it.animated.isNullOrBlank() }
                        ?: TidalCanvasProvider.getBySongArtist(songTitle, artistName, albumName)
                            ?.takeIf { !it.animated.isNullOrBlank() }
                        ?: ConvxCanvasProvider.getBySongArtist(songTitle, artistName)
                            ?.takeIf { !it.animated.isNullOrBlank() }
                CanvasSource.APPLE_MUSIC ->
                    AppleMusicCanvasProvider.getBySongArtist(songTitle, artistName, albumName, storefront)
                        ?.takeIf { !it.animated.isNullOrBlank() }
                CanvasSource.CONVX ->
                    ConvxCanvasProvider.getBySongArtist(songTitle, artistName)
                        ?.takeIf { !it.animated.isNullOrBlank() }
                CanvasSource.TIDAL ->
                    TidalCanvasProvider.getBySongArtist(songTitle, artistName, albumName)
                        ?.takeIf { !it.animated.isNullOrBlank() }
                CanvasSource.SPOTIFY ->
                    SpotifyCanvasLookup.getBySongArtist(context, songTitle, artistName)
            }
        }.getOrNull()
    }
    if (fetched != null) CanvasArtworkPlaybackCache.put(cacheKey, fetched)
    return fetched
}

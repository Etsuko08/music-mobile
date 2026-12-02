package com.convx.music.utils

import com.convx.music.constants.AudioQuality
import com.music.innertube.models.response.PlayerResponse.StreamingData.Format

/**
 * True when Android can decode this format on the SoC (AAC in an MP4 container),
 * as opposed to Opus/Vorbis in WebM, which Media3 decodes in software on virtually
 * every phone. Software Opus decoding is the first thing to starve on a weak
 * MediaTek device once the canvas/video decoder and the UI are also busy, and a
 * starved audio thread is heard as "the song stops after a few seconds".
 */
internal fun Format.isHardwareAudio(): Boolean =
    mimeType.contains("mp4", true) || mimeType.contains("aac", true)

/**
 * Ultra-low (< 64 kbps) or preview-sized (< 1 MiB on a full-length track) streams
 * frequently trigger YouTube preview cutoffs and premature end-of-track failures.
 */
internal fun Format.isUltraLowAudioFormat(hasLargerFormats: Boolean): Boolean {
    if (bitrate in 1 until ULTRA_LOW_BITRATE_BPS) return true
    val length = contentLength ?: return false
    if (length !in 1L until MIN_RELIABLE_FULL_TRACK_BYTES) return false
    val durationMs = approxDurationMs?.toLongOrNull()
    return when {
        durationMs != null -> durationMs > SHORT_TRACK_DURATION_MS
        else -> hasLargerFormats
    }
}

/**
 * Ranks the audio formats returned by YouTube.
 *
 * The original/dub track always wins. Within [AudioQuality.AUTO] on metered mobile
 * data (with Data Saver off), enforces a ~128 kbps hardware-AAC reliability floor
 * and avoids ultra-low (< 64 kbps / < 1 MiB) formats. When Data Saver is on or
 * [AudioQuality.LOW] is selected, lowest bitrate formats win. On Wi-Fi AUTO and
 * [AudioQuality.HIGH], the highest hardware-weighted bitrate wins.
 */
internal fun rankedAudioFormats(
    formats: List<Format>,
    quality: AudioQuality,
    metered: Boolean,
    preferAac: Boolean,
    dataSaverEnabled: Boolean = false,
): List<Format> {
    val base = formats.filter { it.isAudio && (!preferAac || it.isHardwareAudio()) }
    if (base.isEmpty()) return emptyList()

    val dataSaverActive = quality == AudioQuality.LOW || (quality == AudioQuality.AUTO && dataSaverEnabled)
    val hasLargerFormats = base.any { (it.contentLength ?: 0L) >= MIN_RELIABLE_FULL_TRACK_BYTES }

    val candidates = if (quality == AudioQuality.AUTO && !dataSaverEnabled) {
        base.filterNot { it.isUltraLowAudioFormat(hasLargerFormats) }
            .ifEmpty {
                // Keep genuinely short tracks (< 65s) or formats without tiny < 1 MiB content-length
                // if all streams are sub-64 kbps, while still avoiding truncated < 1 MiB previews.
                base.filter {
                    val length = it.contentLength ?: return@filter true
                    val durationMs = it.approxDurationMs?.toLongOrNull()
                    length >= MIN_RELIABLE_FULL_TRACK_BYTES ||
                        (durationMs != null && durationMs <= SHORT_TRACK_DURATION_MS)
                }
            }
    } else {
        base
    }

    if (dataSaverActive) {
        return candidates.sortedWith(
            compareByDescending<Format> { it.isOriginal }
                .thenBy { it.weightedBitrate() }
                .thenBy { it.bitrate },
        )
    }

    if (quality == AudioQuality.AUTO && metered) {
        return candidates.sortedWith(
            compareByDescending<Format> { it.isOriginal }
                .thenByDescending { it.bitrate == 0 || it.bitrate >= AUTO_RELIABILITY_FLOOR_BITRATE_BPS }
                .thenByDescending { it.isHardwareAudio() }
                .thenByDescending { it.bitrate >= AUTO_MOBILE_TARGET_BITRATE_BPS }
                .thenBy {
                    if (it.bitrate > 0) kotlin.math.abs(it.bitrate - AUTO_MOBILE_TARGET_BITRATE_BPS)
                    else Int.MAX_VALUE
                }
                .thenByDescending { it.bitrate },
        )
    }

    return candidates.sortedWith(
        compareByDescending<Format> { it.isOriginal }
            .thenByDescending { !it.isTruncatedSubOneMiB(hasLargerFormats) }
            .thenByDescending { it.weightedBitrate() }
            .thenByDescending { it.bitrate },
    )
}

private fun Format.isTruncatedSubOneMiB(hasLargerFormats: Boolean): Boolean {
    val length = contentLength ?: return false
    if (length !in 1L until MIN_RELIABLE_FULL_TRACK_BYTES) return false
    val durationMs = approxDurationMs?.toLongOrNull()
    return when {
        durationMs != null -> durationMs > SHORT_TRACK_DURATION_MS
        else -> hasLargerFormats
    }
}

private fun Format.weightedBitrate(): Long =
    bitrate.toLong() * (if (isHardwareAudio()) HARDWARE_AUDIO_WEIGHT_PERCENT else 100L) / 100L

/** 135% keeps comparable AAC above Opus, without promoting a 48 kbps AAC over it. */
private const val HARDWARE_AUDIO_WEIGHT_PERCENT = 135L
private const val AUTO_MOBILE_TARGET_BITRATE_BPS = 128_000
private const val AUTO_RELIABILITY_FLOOR_BITRATE_BPS = 96_000
private const val ULTRA_LOW_BITRATE_BPS = 64_000
private const val MIN_RELIABLE_FULL_TRACK_BYTES = 1_048_576L
private const val SHORT_TRACK_DURATION_MS = 65_000L

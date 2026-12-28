package dev.njzy.purevideo.player

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

const val CINEMA_VOD_MIN_BUFFER_MS = 25_000
const val CINEMA_VOD_MAX_BUFFER_MS = 60_000
const val CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS = 1_500
const val CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 4_000
const val CINEMA_VOD_BACK_BUFFER_DURATION_MS = 15_000
const val CINEMA_VOD_TARGET_BUFFER_BYTES = 160 * 1024 * 1024

const val CINEMA_LIVE_MIN_BUFFER_MS = 5_000
const val CINEMA_LIVE_MAX_BUFFER_MS = 15_000
const val CINEMA_LIVE_BUFFER_FOR_PLAYBACK_MS = 1_000
const val CINEMA_LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_000
const val CINEMA_LIVE_BACK_BUFFER_DURATION_MS = 0

data class CinemaBufferConfig(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val backBufferDurationMs: Int,
    val retainBackBufferFromKeyframe: Boolean,
    val targetBufferBytes: Int,
    val prioritizeTimeOverSizeThresholds: Boolean,
)

/**
 * Pure JVM cinema buffer policy shared across all ExoPlayer sources (Bilibili, Emby, Jellyfin,
 * WebDAV, SMB, and local/offline):
 * - VOD (`isLive = false`): deep high-bitrate jitter reservoir (25–60s, 160 MiB cap on B3110,
 *   4s rebuffer hysteresis, 15s keyframe-retained back buffer for zero-network -10s rewind).
 * - Live (`isLive = true`): low-latency live profile with zero back-buffer overhead.
 */
fun resolveCinemaBufferConfig(isLive: Boolean): CinemaBufferConfig =
    if (isLive) {
        CinemaBufferConfig(
            minBufferMs = CINEMA_LIVE_MIN_BUFFER_MS,
            maxBufferMs = CINEMA_LIVE_MAX_BUFFER_MS,
            bufferForPlaybackMs = CINEMA_LIVE_BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = CINEMA_LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            backBufferDurationMs = CINEMA_LIVE_BACK_BUFFER_DURATION_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = C.LENGTH_UNSET,
            prioritizeTimeOverSizeThresholds = false,
        )
    } else {
        CinemaBufferConfig(
            minBufferMs = CINEMA_VOD_MIN_BUFFER_MS,
            maxBufferMs = CINEMA_VOD_MAX_BUFFER_MS,
            bufferForPlaybackMs = CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            backBufferDurationMs = CINEMA_VOD_BACK_BUFFER_DURATION_MS,
            retainBackBufferFromKeyframe = true,
            targetBufferBytes = CINEMA_VOD_TARGET_BUFFER_BYTES,
            prioritizeTimeOverSizeThresholds = false,
        )
    }

fun buildCinemaLoadControl(isLive: Boolean): LoadControl {
    val cfg = resolveCinemaBufferConfig(isLive)
    return DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            cfg.minBufferMs,
            cfg.maxBufferMs,
            cfg.bufferForPlaybackMs,
            cfg.bufferForPlaybackAfterRebufferMs,
        )
        .setBackBuffer(cfg.backBufferDurationMs, cfg.retainBackBufferFromKeyframe)
        .setTargetBufferBytes(cfg.targetBufferBytes)
        .setPrioritizeTimeOverSizeThresholds(cfg.prioritizeTimeOverSizeThresholds)
        .build()
}

package dev.njzy.purevideo.player

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl

const val CINEMA_VOD_MIN_BUFFER_MS = 25_000
const val CINEMA_VOD_MAX_BUFFER_MS = 50_000
const val CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS = 1_500
const val CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_500
const val CINEMA_VOD_BACK_BUFFER_DURATION_MS = 10_000
const val CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_DURATION_MS = 5_000
const val CINEMA_VOD_MIN_TARGET_BUFFER_BYTES = 32 * 1024 * 1024
const val CINEMA_VOD_MAX_TARGET_BUFFER_BYTES = 144 * 1024 * 1024
const val CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_THRESHOLD_BYTES = 96 * 1024 * 1024
const val CINEMA_VOD_REMUX_BITRATE_THRESHOLD_BPS = 45_000_000L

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
 * Pure JVM heap- and bitrate-adaptive cinema buffer policy shared across all ExoPlayer sources
 * (Bilibili, Emby, Jellyfin, WebDAV, SMB, and local/offline):
 * - VOD (`isLive = false`): adapts `targetBufferBytes = (maxHeapBytes / 4)` clamped to `[32, 144] MiB`
 *   (144 MiB on 576 MiB `largeHeap`, 48 MiB on 192 MiB standard heap) so fast 36+ MB/s downloads
 *   never OOM ART heap; trims `backBufferDurationMs` to `5s` under tight heaps (`< 96 MiB`) or
 *   45 Mbps+ 4K UHD Remux streams, otherwise keeps `10s` for zero-network `-10s` rewind.
 * - Live (`isLive = true`): low-latency live profile with zero back-buffer overhead.
 */
fun resolveCinemaBufferConfig(
    isLive: Boolean,
    maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    targetBitrateBps: Long = 0L,
): CinemaBufferConfig {
    if (isLive) {
        return CinemaBufferConfig(
            minBufferMs = CINEMA_LIVE_MIN_BUFFER_MS,
            maxBufferMs = CINEMA_LIVE_MAX_BUFFER_MS,
            bufferForPlaybackMs = CINEMA_LIVE_BUFFER_FOR_PLAYBACK_MS,
            bufferForPlaybackAfterRebufferMs = CINEMA_LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            backBufferDurationMs = CINEMA_LIVE_BACK_BUFFER_DURATION_MS,
            retainBackBufferFromKeyframe = false,
            targetBufferBytes = C.LENGTH_UNSET,
            prioritizeTimeOverSizeThresholds = false,
        )
    }
    val safeHeap = maxHeapBytes.coerceAtLeast(0L)
    val targetBytes =
        (safeHeap / 4L)
            .coerceIn(
                CINEMA_VOD_MIN_TARGET_BUFFER_BYTES.toLong(),
                CINEMA_VOD_MAX_TARGET_BUFFER_BYTES.toLong(),
            )
            .toInt()
    val backBufferMs =
        if (
            targetBytes < CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_THRESHOLD_BYTES ||
                targetBitrateBps >= CINEMA_VOD_REMUX_BITRATE_THRESHOLD_BPS
        ) {
            CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_DURATION_MS
        } else {
            CINEMA_VOD_BACK_BUFFER_DURATION_MS
        }
    return CinemaBufferConfig(
        minBufferMs = CINEMA_VOD_MIN_BUFFER_MS,
        maxBufferMs = CINEMA_VOD_MAX_BUFFER_MS,
        bufferForPlaybackMs = CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS,
        bufferForPlaybackAfterRebufferMs = CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        backBufferDurationMs = backBufferMs,
        retainBackBufferFromKeyframe = true,
        targetBufferBytes = targetBytes,
        prioritizeTimeOverSizeThresholds = false,
    )
}

fun buildCinemaLoadControl(
    isLive: Boolean,
    maxHeapBytes: Long = Runtime.getRuntime().maxMemory(),
    targetBitrateBps: Long = 0L,
): LoadControl {
    val cfg = resolveCinemaBufferConfig(isLive, maxHeapBytes, targetBitrateBps)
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

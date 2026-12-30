package dev.njzy.purevideo.player

import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe 1-second sliding-window network throughput meter (real bytes/sec, zero fabrication).
 */
class TransferSpeedMeter(
    private val windowMs: Long = 1000L,
    private val bucketMs: Long = 50L,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private val bucketCount = ((windowMs / bucketMs).toInt()).coerceAtLeast(1)
    private val bucketStart = LongArray(bucketCount) { Long.MIN_VALUE }
    private val bucketBytes = LongArray(bucketCount)
    private val total = AtomicLong(0L)
    private val lock = Any()

    fun onBytes(count: Int, nowMs: Long = clockMs()) {
        if (count <= 0) return
        total.addAndGet(count.toLong())
        val start = nowMs - Math.floorMod(nowMs, bucketMs)
        val idx = Math.floorMod(start / bucketMs, bucketCount.toLong()).toInt()
        synchronized(lock) {
            if (bucketStart[idx] != start) {
                bucketStart[idx] = start
                bucketBytes[idx] = count.toLong()
            } else {
                bucketBytes[idx] += count.toLong()
            }
        }
    }

    fun bytesPerSec(nowMs: Long = clockMs()): Long {
        val cutoff = nowMs - windowMs
        var sum = 0L
        synchronized(lock) {
            for (i in 0 until bucketCount) {
                val ts = bucketStart[i]
                if (ts != Long.MIN_VALUE && ts > cutoff && ts <= nowMs) {
                    sum += bucketBytes[i]
                }
            }
        }
        return if (windowMs == 1000L) sum else (sum * 1000L) / windowMs
    }

    fun totalBytes(): Long = total.get()

    fun reset() {
        total.set(0L)
        synchronized(lock) {
            bucketStart.fill(Long.MIN_VALUE)
            bucketBytes.fill(0L)
        }
    }
}

/**
 * Unified transfer speed formatter:
 * - < 1 KiB/s: "0 KB/s" (or "连接中…" when [showConnectingWhenZero] is true)
 * - 1 KiB/s .. 1023 KiB/s: "XXX KB/s"
 * - >= 1 MiB/s: "XX.X MB/s"
 */
fun formatSpeed(bytesPerSec: Long, showConnectingWhenZero: Boolean = false): String {
    val bps = bytesPerSec.coerceAtLeast(0L)
    return when {
        bps < 1024L -> if (showConnectingWhenZero) "连接中…" else "0 KB/s"
        bps < 1024L * 1024L -> "${bps / 1024L} KB/s"
        else -> String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0))
    }
}

enum class RetryPhase {
    IDLE,
    WAITING_BACKOFF,
    REFRESHING_LINK,
    RECONNECTING,
    EXHAUSTED,
}

sealed interface RetryDecision {
    data class Retry(
        val attempt: Int,
        val maxAttempts: Int,
        val delayMs: Long,
        val resumePosMs: Long,
    ) : RetryDecision

    data class Exhausted(
        val errorMessage: String,
        val resumePosMs: Long,
    ) : RetryDecision
}

/**
 * Unified recoverable playback error auto-retry state machine:
 * - Up to 3 exponential backoff retries: 800 ms, 1600 ms, 3000 ms
 * - Preserves furthest known resume position across failures
 * - Resets retry counter after >5 seconds of stable active playback post-first-frame
 * - Transitions to EXHAUSTED only after 3 consecutive failed recovery attempts
 */
class PlaybackRetryController(
    val maxAttempts: Int = 3,
    private val backoffScheduleMs: LongArray = longArrayOf(800L, 1600L, 3000L),
    private val stableResetMs: Long = 5000L,
) {
    var attempts: Int = 0
        private set
    var phase: RetryPhase = RetryPhase.IDLE
        private set
    var resumePosMs: Long = 0L
        private set
    var lastError: String = ""
        private set
    private var stableSinceMs: Long? = null

    fun notePosition(posMs: Long) {
        if (posMs > resumePosMs) resumePosMs = posMs
    }

    fun setSeekPosition(posMs: Long) {
        resumePosMs = posMs.coerceAtLeast(0L)
    }

    fun onFailure(errorMessage: String, currentPosMs: Long): RetryDecision {
        resumePosMs = maxOf(resumePosMs, currentPosMs.coerceAtLeast(0L))
        lastError = errorMessage
        stableSinceMs = null
        return if (attempts < maxAttempts) {
            attempts++
            val idx = (attempts - 1).coerceIn(0, backoffScheduleMs.lastIndex)
            phase = RetryPhase.WAITING_BACKOFF
            RetryDecision.Retry(
                attempt = attempts,
                maxAttempts = maxAttempts,
                delayMs = backoffScheduleMs[idx],
                resumePosMs = resumePosMs,
            )
        } else {
            phase = RetryPhase.EXHAUSTED
            RetryDecision.Exhausted(errorMessage = errorMessage, resumePosMs = resumePosMs)
        }
    }

    fun markRefreshingLink() {
        phase = RetryPhase.REFRESHING_LINK
    }

    fun markReconnecting() {
        phase = RetryPhase.RECONNECTING
    }

    fun onFirstFrame(nowMs: Long) {
        phase = RetryPhase.IDLE
        if (stableSinceMs == null) stableSinceMs = nowMs
    }

    /** Returns true if retry counter was reset after >5s stable playback. */
    fun onPlaybackTick(nowMs: Long, isActivelyPlaying: Boolean): Boolean {
        if (!isActivelyPlaying) {
            stableSinceMs = null
            return false
        }
        val since = stableSinceMs
        if (since == null) {
            stableSinceMs = nowMs
            return false
        }
        if (attempts > 0 && nowMs - since >= stableResetMs) {
            attempts = 0
            phase = RetryPhase.IDLE
            lastError = ""
            return true
        }
        return false
    }

    fun resetForManualRetry(currentPosMs: Long = resumePosMs) {
        attempts = 0
        phase = RetryPhase.IDLE
        lastError = ""
        stableSinceMs = null
        resumePosMs = maxOf(resumePosMs, currentPosMs.coerceAtLeast(0L))
    }
}

/**
 * Pure JVM rolling-window limiter for lightweight in-place `ERROR_CODE_BEHIND_LIVE_WINDOW`
 * recoveries (`player.seekToDefaultPosition() + player.prepare()`). Prevents full ExoPlayer
 * teardown on transient HLS live window drift while still escalating to line/format failover
 * if drift repeats excessively within [windowMs].
 */
class BehindLiveWindowRecoveryTracker(
    private val maxRecoveriesInWindow: Int = 3,
    private val windowMs: Long = 30_000L,
) {
    private val recentRecoveryTimestamps = ArrayDeque<Long>()

    fun allowInPlaceRecovery(nowMs: Long): Boolean {
        while (recentRecoveryTimestamps.isNotEmpty() && nowMs - recentRecoveryTimestamps.first() > windowMs) {
            recentRecoveryTimestamps.removeFirst()
        }
        if (recentRecoveryTimestamps.size >= maxRecoveriesInWindow) return false
        recentRecoveryTimestamps.addLast(nowMs)
        return true
    }

    fun reset() {
        recentRecoveryTimestamps.clear()
    }
}

/**
 * Pure JVM optimistic seek anchoring state machine (shared by 2D ExoPlayer and 3D MVC ISO):
 * - Locks displayed playhead on [targetMs] immediately upon user seek commit so slow disc/network
 *   ISO keyframe seeks NEVER snap the timeline thumb back to the old position.
 * - Unlocks cleanly once the decoder reports arrival near [targetMs], emits a seek discontinuity
 *   into READY state, advances steadily from a distant GOP keyframe closer to [targetMs], or
 *   reaches the safety timeout ([timeoutMs]).
 */
class PendingSeekTracker(
    private val arrivalToleranceMs: Long = 2_500L,
    private val timeoutMs: Long = 15_000L,
    private val shortSeekMinSettleMs: Long = 120L,
) {
    var isPending: Boolean = false
        private set
    var targetMs: Long = 0L
        private set
    var originMs: Long = 0L
        private set
    var issuedAtMs: Long = 0L
        private set
    var seq: Long = 0L
        private set
    var sawSeekDiscontinuity: Boolean = false
        private set

    private var initialMvcRenderedPairs: Long = -1L
    private var lastNearTargetSampleMs: Long = -1L
    private var forwardProgressSamples: Int = 0
    private var firstFrameAfterSeek: Boolean = false

    fun beginSeek(
        targetMs: Long,
        originMs: Long,
        nowMs: Long,
        mvcRenderedPairs: Long = -1L,
    ): Long {
        val safeTarget = targetMs.coerceAtLeast(0L)
        val safeOrigin = if (isPending) this.originMs else originMs.coerceAtLeast(0L)
        this.isPending = true
        this.targetMs = safeTarget
        this.originMs = safeOrigin
        this.issuedAtMs = nowMs
        this.seq++
        this.sawSeekDiscontinuity = false
        this.initialMvcRenderedPairs = mvcRenderedPairs
        this.lastNearTargetSampleMs = -1L
        this.forwardProgressSamples = 0
        this.firstFrameAfterSeek = false
        return this.seq
    }

    fun onSeekDiscontinuity() {
        if (isPending) {
            sawSeekDiscontinuity = true
        }
    }

    fun onFirstFrameRendered() {
        if (isPending) {
            firstFrameAfterSeek = true
        }
    }

    fun resolveReportedPosition(
        reportedMs: Long,
        nowMs: Long,
        isPlayerReady: Boolean = true,
        mvcRenderedPairs: Long = -1L,
    ): Long {
        val safeReported = reportedMs.coerceAtLeast(0L)
        if (!isPending) return safeReported

        val elapsed = (nowMs - issuedAtMs).coerceAtLeast(0L)
        if (elapsed >= timeoutMs) {
            unlock()
            return safeReported
        }

        val distToTarget = kotlin.math.abs(safeReported - targetMs)
        val distToOrigin = kotlin.math.abs(safeReported - originMs)
        val jumpDistance = kotlin.math.abs(targetMs - originMs)
        val hasNewMvcFrame =
            initialMvcRenderedPairs >= 0L &&
                mvcRenderedPairs > initialMvcRenderedPairs
        val isShortSeek = jumpDistance <= arrivalToleranceMs

        if (isPlayerReady) {
            // 1. Direct arrival within tolerance of target
            if (distToTarget <= arrivalToleranceMs) {
                val movedTowardTarget =
                    if (isShortSeek) {
                        sawSeekDiscontinuity ||
                            firstFrameAfterSeek ||
                            hasNewMvcFrame ||
                            elapsed >= shortSeekMinSettleMs
                    } else {
                        distToTarget < distToOrigin
                    }
                if (movedTowardTarget) {
                    unlock()
                    return safeReported
                }
            }

            // 2. Explicit ExoPlayer seek discontinuity settled into READY state away from stale origin
            if (sawSeekDiscontinuity) {
                val clearedOrigin =
                    isShortSeek ||
                        (distToOrigin > 1_500L && distToTarget < jumpDistance * 0.65)
                if (clearedOrigin) {
                    unlock()
                    return safeReported
                }
            }

            // 3. Distant GOP keyframe landing (common on Blu-ray ISO where keyframes sit 4-10s apart):
            // unlock once reported position is clearly closer to target than origin and advances steadily
            if (!isShortSeek && jumpDistance > 4_000L && distToOrigin > 2_000L && distToTarget < jumpDistance * 0.55) {
                if (lastNearTargetSampleMs >= 0L && safeReported > lastNearTargetSampleMs + 40L) {
                    forwardProgressSamples++
                }
                lastNearTargetSampleMs = safeReported
                val mvcSettled =
                    initialMvcRenderedPairs >= 0L &&
                        mvcRenderedPairs >= initialMvcRenderedPairs + 2L
                if (forwardProgressSamples >= 2 || mvcSettled || firstFrameAfterSeek) {
                    unlock()
                    return safeReported
                }
            }
        }

        return targetMs
    }

    fun cancel() {
        unlock()
    }

    fun reset() {
        unlock()
        seq = 0L
    }

    private fun unlock() {
        isPending = false
        sawSeekDiscontinuity = false
        initialMvcRenderedPairs = -1L
        lastNearTargetSampleMs = -1L
        forwardProgressSamples = 0
        firstFrameAfterSeek = false
    }
}

/**
 * Pure JVM sliding-window bandwidth sampler fed by cumulative process RX counters
 * (e.g. `TrafficStats.getUidRxBytes(Process.myUid())`) at 400–500 ms intervals.
 * Naturally covers HTTP/Emby/Jellyfin/Bilibili/WebDAV/SMB/3D MVC ISO streams uniformly.
 */
class BandwidthMeterSampler(
    private val windowMs: Long = 1_200L,
    private val staleTimeoutMs: Long = 2_000L,
) {
    private data class Sample(val nowMs: Long, val totalBytes: Long)

    private val samples = ArrayDeque<Sample>(8)
    private var lastNonZeroAtMs: Long = Long.MIN_VALUE
    var lastBytesPerSec: Long = 0L
        private set

    fun recordSample(totalRxBytes: Long, nowMs: Long): Long {
        if (totalRxBytes < 0L) {
            reset()
            return 0L
        }
        val prev = samples.lastOrNull()
        if (prev == null) {
            samples.addLast(Sample(nowMs, totalRxBytes))
            lastBytesPerSec = 0L
            return 0L
        }
        if (nowMs <= prev.nowMs) return lastBytesPerSec
        if (totalRxBytes < prev.totalBytes) {
            // Counter wrapped or reset
            samples.clear()
            samples.addLast(Sample(nowMs, totalRxBytes))
            lastBytesPerSec = 0L
            return 0L
        }
        if (totalRxBytes > prev.totalBytes) {
            lastNonZeroAtMs = nowMs
        }
        samples.addLast(Sample(nowMs, totalRxBytes))
        while (samples.size > 2 && nowMs - samples.first().nowMs > windowMs) {
            samples.removeFirst()
        }
        val oldest = samples.first()
        val deltaMs = (nowMs - oldest.nowMs).coerceAtLeast(1L)
        val deltaBytes = (totalRxBytes - oldest.totalBytes).coerceAtLeast(0L)
        if (deltaBytes == 0L && (lastNonZeroAtMs == Long.MIN_VALUE || nowMs - lastNonZeroAtMs >= staleTimeoutMs)) {
            lastBytesPerSec = 0L
            return 0L
        }
        val bps = (deltaBytes * 1_000L) / deltaMs
        lastBytesPerSec = bps
        return bps
    }

    fun reset() {
        samples.clear()
        lastNonZeroAtMs = Long.MIN_VALUE
        lastBytesPerSec = 0L
    }
}

const val BUFFERING_HUD_DEBOUNCE_MS = 350L

enum class BufferingHudKind {
    NONE,
    SEEKING,
    BUFFERING,
    RETRYING,
}

/**
 * Pure JVM 350 ms anti-flicker debounce tracker for the playback buffering/seeking HUD:
 * - Local instant opens and sub-350 ms seeks never flash the capsule.
 * - Immediately hides as soon as waiting ends.
 */
class BufferingHudDebounceTracker(
    private val delayMs: Long = BUFFERING_HUD_DEBOUNCE_MS,
) {
    private var waitingSinceMs: Long? = null

    fun update(isWaiting: Boolean, nowMs: Long, immediate: Boolean = false): Boolean {
        if (!isWaiting) {
            waitingSinceMs = null
            return false
        }
        if (immediate) {
            if (waitingSinceMs == null) waitingSinceMs = nowMs
            return true
        }
        val start = waitingSinceMs
        if (start == null) {
            waitingSinceMs = nowMs
            return delayMs <= 0L
        }
        return (nowMs - start) >= delayMs
    }

    fun reset() {
        waitingSinceMs = null
    }
}

/**
 * Compact speed formatter for buffering HUD:
 * - >= 1 MiB/s -> `%.1f MB/s` (e.g. `18.4 MB/s`)
 * - 1 KiB/s .. < 1 MiB/s -> `%d KB/s` (e.g. `640 KB/s`)
 * - < 1 KiB/s (zero/idle) -> empty string (never displays awkward `0 KB/s`)
 */
fun formatBandwidthSpeedCompact(bytesPerSec: Long): String {
    val bps = bytesPerSec.coerceAtLeast(0L)
    return when {
        bps < 1024L -> ""
        bps < 1024L * 1024L -> "${bps / 1024L} KB/s"
        else -> String.format(Locale.US, "%.1f MB/s", bps / (1024.0 * 1024.0))
    }
}

/** Builds restrained buffering/seeking capsule text, omitting speed for local/offline sources or idle traffic. */
fun formatBufferingHudLabel(
    kind: BufferingHudKind,
    bytesPerSec: Long,
    isLocalPlayback: Boolean,
    retryStatus: String = "",
): String =
    when (kind) {
        BufferingHudKind.NONE -> ""
        BufferingHudKind.RETRYING -> retryStatus.ifBlank { "正在重连" }
        BufferingHudKind.SEEKING,
        BufferingHudKind.BUFFERING -> {
            val prefix = if (kind == BufferingHudKind.SEEKING) "正在定位" else "正在缓冲"
            val speedText = if (isLocalPlayback) "" else formatBandwidthSpeedCompact(bytesPerSec)
            if (speedText.isNotEmpty()) "$prefix · $speedText" else prefix
        }
    }

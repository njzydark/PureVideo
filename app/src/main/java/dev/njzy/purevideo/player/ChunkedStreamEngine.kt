package dev.njzy.purevideo.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import dev.njzy.purevideo.core.source.bili.extractUrlHost
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

const val VIDEO_REGULAR_CHUNK_BYTES = 8L * 1024L * 1024L
const val VIDEO_HIGH_BITRATE_CHUNK_BYTES = 12L * 1024L * 1024L
const val VIDEO_HIGH_BITRATE_THRESHOLD_BPS = 12_000_000L

const val AUDIO_DEFAULT_CHUNK_BYTES = 2L * 1024L * 1024L
const val AUDIO_HIGH_BITRATE_CHUNK_BYTES = 4L * 1024L * 1024L
const val AUDIO_HIGH_BITRATE_THRESHOLD_BPS = 1_000_000L

const val MAX_VIDEO_PREFETCH_BYTES = 16L * 1024L * 1024L
const val MAX_AUDIO_PREFETCH_BYTES = 2L * 1024L * 1024L

const val DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC = 1_200_000L
const val LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC = 450_000L
const val LOW_BITRATE_VIDEO_THRESHOLD_BPS = 8_000_000L
const val DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC = 96_000L
const val SLOW_NODE_BITRATE_HEADROOM_FACTOR = 1.15
const val LOW_BITRATE_VIDEO_HEADROOM_FACTOR = 1.35

const val DEFAULT_VIDEO_SLOW_MIN_BYTES = 512L * 1024L
const val DEFAULT_AUDIO_SLOW_MIN_BYTES = 128L * 1024L
const val DEFAULT_SLOW_MIN_ELAPSED_MS = 2_500L
const val DEFAULT_SLOW_HIGH_TTFB_MS = 2_000L
const val DEFAULT_SLOW_COOLDOWN_MS = 50_000L

enum class ChunkTrackKind {
    VIDEO,
    AUDIO,
}

data class ChunkStreamTrackPolicy(
    val trackKind: ChunkTrackKind,
    val targetBitrateBps: Long,
    val chunkSizeBytes: Long,
    val prefetchEnabled: Boolean,
    val maxPrefetchBytes: Long,
    val slowNodeThresholdBytesPerSec: Long,
    val slowNodeMinBytesSampled: Long,
    val slowNodeMinElapsedMs: Long,
    val slowNodeHighTtfbMs: Long,
    val slowNodeCooldownMs: Long,
)

/**
 * Pure JVM policy computing adaptive chunk size, bounded ahead-prefetch budget, and slow-node
 * failover threshold from the selected track's declared bitrate.
 */
fun resolveChunkStreamTrackPolicy(
    isAudioTrack: Boolean,
    targetBitrateBps: Long = 0L,
): ChunkStreamTrackPolicy {
    val safeBitrateBps = targetBitrateBps.coerceAtLeast(0L)
    val chunkSizeBytes =
        if (isAudioTrack) {
            if (safeBitrateBps >= AUDIO_HIGH_BITRATE_THRESHOLD_BPS) {
                AUDIO_HIGH_BITRATE_CHUNK_BYTES
            } else {
                AUDIO_DEFAULT_CHUNK_BYTES
            }
        } else {
            if (safeBitrateBps >= VIDEO_HIGH_BITRATE_THRESHOLD_BPS) {
                VIDEO_HIGH_BITRATE_CHUNK_BYTES
            } else {
                VIDEO_REGULAR_CHUNK_BYTES
            }
        }
    val targetBytesPerSec = safeBitrateBps / 8L
    val slowThreshold =
        when {
            isAudioTrack -> {
                val req = (targetBytesPerSec.toDouble() * SLOW_NODE_BITRATE_HEADROOM_FACTOR).toLong()
                maxOf(DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC, req)
            }
            safeBitrateBps in 1L until LOW_BITRATE_VIDEO_THRESHOLD_BPS -> {
                // Respect Bilibili's bitrate-proportional per-connection pacing on 1–7 Mbps streams
                // while still failing over quickly on genuinely stalled nodes.
                val req = (targetBytesPerSec.toDouble() * LOW_BITRATE_VIDEO_HEADROOM_FACTOR).toLong()
                maxOf(LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, req)
            }
            else -> {
                val req = (targetBytesPerSec.toDouble() * SLOW_NODE_BITRATE_HEADROOM_FACTOR).toLong()
                maxOf(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, req)
            }
        }

    return ChunkStreamTrackPolicy(
        trackKind = if (isAudioTrack) ChunkTrackKind.AUDIO else ChunkTrackKind.VIDEO,
        targetBitrateBps = safeBitrateBps,
        chunkSizeBytes = chunkSizeBytes,
        prefetchEnabled = !isAudioTrack,
        maxPrefetchBytes = if (isAudioTrack) 0L else minOf(chunkSizeBytes, MAX_VIDEO_PREFETCH_BYTES),
        slowNodeThresholdBytesPerSec = slowThreshold,
        slowNodeMinBytesSampled =
            if (isAudioTrack) DEFAULT_AUDIO_SLOW_MIN_BYTES else DEFAULT_VIDEO_SLOW_MIN_BYTES,
        slowNodeMinElapsedMs = DEFAULT_SLOW_MIN_ELAPSED_MS,
        slowNodeHighTtfbMs = DEFAULT_SLOW_HIGH_TTFB_MS,
        slowNodeCooldownMs = DEFAULT_SLOW_COOLDOWN_MS,
    )
}

/**
 * Pure JVM status exception for testable/protocol-agnostic chunked streaming failover.
 */
class ChunkHttpStatusException(
    val responseCode: Int,
    message: String = "HTTP $responseCode",
) : IOException(message)

data class ChunkOpenResult(
    val bytesReturned: Long,
    val responseHeaders: Map<String, List<String>>,
)

interface ChunkStreamUpstream {
    fun open(url: String, position: Long, length: Long): ChunkOpenResult

    fun read(buffer: ByteArray, offset: Int, length: Int): Int

    fun close()

    /** Optional thread-safe abort hook invoked on cancel/seek to unblock in-flight open/read. */
    fun abort() {}
}

private val FAILOVER_HTTP_CODES = setOf(403, 404, 410, 416, 500, 502, 503, 504, 567)

fun isChunkFailoverEligible(error: Throwable): Boolean {
    var cur: Throwable? = error
    var depth = 0
    while (cur != null && depth < 5) {
        when (cur) {
            is HttpDataSource.InvalidResponseCodeException ->
                return cur.responseCode in FAILOVER_HTTP_CODES
            is ChunkHttpStatusException ->
                return cur.responseCode in FAILOVER_HTTP_CODES
            is SocketTimeoutException,
            is ConnectException,
            is UnknownHostException,
            is SSLHandshakeException,
            is SSLException,
            is ProtocolException,
            is EOFException,
            is SocketException -> return true
            is HttpDataSource.HttpDataSourceException -> {
                // Any non-InvalidResponseCode HttpDataSourceException (e.g. HTTP/2 stream reset, TLS/IO failure) is eligible
                if (cur.cause == null || cur.cause !is HttpDataSource.InvalidResponseCodeException) {
                    return true
                }
            }
        }
        cur = cur.cause
        depth++
    }
    return false
}

data class ChunkNodeHealthSnapshot(
    val index: Int,
    val lastTtfbMs: Long,
    val highTtfbStreak: Int,
    val lastThroughputBytesPerSec: Long,
    val ewmaThroughputBytesPerSec: Long,
    val sampleCount: Int,
    val cooldownUntilMs: Long,
    val consecutiveHardFailures: Int,
)

/**
 * Thread-safe per-track CDN node health tracker recording measured TTFB, effective throughput,
 * cooldown windows, and best-measured fallback when every candidate is slow.
 */
class ChunkNodeHealthTracker(candidateCount: Int) {
    private class NodeState {
        var lastTtfbMs: Long = 0L
        var highTtfbStreak: Int = 0
        var lastThroughputBytesPerSec: Long = 0L
        var ewmaThroughputBytesPerSec: Long = 0L
        var sampleCount: Int = 0
        var cooldownUntilMs: Long = Long.MIN_VALUE
        var consecutiveHardFailures: Int = 0
    }

    private val lock = Any()
    private val nodes = Array(candidateCount.coerceAtLeast(1)) { NodeState() }

    val size: Int
        get() = nodes.size

    fun recordSample(
        idx: Int,
        bytes: Long,
        activeIoMs: Long,
        ttfbMs: Long,
        highTtfbThresholdMs: Long,
    ): Int =
        synchronized(lock) {
            if (idx !in nodes.indices) return@synchronized 0
            val s = nodes[idx]
            s.lastTtfbMs = ttfbMs.coerceAtLeast(0L)
            s.highTtfbStreak =
                if (highTtfbThresholdMs > 0L && s.lastTtfbMs >= highTtfbThresholdMs) {
                    s.highTtfbStreak + 1
                } else {
                    0
                }
            if (bytes > 0L && activeIoMs > 0L) {
                val bps = (bytes * 1_000L) / activeIoMs
                s.lastThroughputBytesPerSec = bps
                s.ewmaThroughputBytesPerSec =
                    if (s.sampleCount == 0) bps
                    else (s.ewmaThroughputBytesPerSec * 7L + bps * 3L) / 10L
                s.sampleCount++
            }
            s.consecutiveHardFailures = 0
            s.highTtfbStreak
        }

    fun markSlowCooldown(
        idx: Int,
        nowMs: Long,
        cooldownMs: Long,
        measuredBytesPerSec: Long,
        ttfbMs: Long,
    ) =
        synchronized(lock) {
            if (idx !in nodes.indices) return@synchronized
            val s = nodes[idx]
            val safeBps = measuredBytesPerSec.coerceAtLeast(0L)
            s.lastTtfbMs = ttfbMs.coerceAtLeast(0L)
            s.lastThroughputBytesPerSec = safeBps
            s.ewmaThroughputBytesPerSec =
                if (s.sampleCount == 0) safeBps
                else (s.ewmaThroughputBytesPerSec + safeBps) / 2L
            s.sampleCount++
            s.consecutiveHardFailures = 0
            s.cooldownUntilMs = maxOf(s.cooldownUntilMs, nowMs + cooldownMs.coerceAtLeast(0L))
        }

    fun markHardFailure(idx: Int, nowMs: Long, cooldownMs: Long) =
        synchronized(lock) {
            if (idx !in nodes.indices) return@synchronized
            val s = nodes[idx]
            s.consecutiveHardFailures++
            val shift = (s.consecutiveHardFailures - 1).coerceIn(0, 2)
            val baseHardCooldown = maxOf(cooldownMs.coerceAtLeast(0L) * 2L, 120_000L)
            val hardCooldown = minOf(300_000L, baseHardCooldown * (1L shl shift))
            s.cooldownUntilMs = maxOf(s.cooldownUntilMs, nowMs + hardCooldown)
        }

    fun isInCooldown(idx: Int, nowMs: Long): Boolean =
        synchronized(lock) {
            if (idx !in nodes.indices) return@synchronized false
            nowMs < nodes[idx].cooldownUntilMs
        }

    fun snapshot(idx: Int): ChunkNodeHealthSnapshot? =
        synchronized(lock) {
            if (idx !in nodes.indices) return@synchronized null
            val s = nodes[idx]
            ChunkNodeHealthSnapshot(
                index = idx,
                lastTtfbMs = s.lastTtfbMs,
                highTtfbStreak = s.highTtfbStreak,
                lastThroughputBytesPerSec = s.lastThroughputBytesPerSec,
                ewmaThroughputBytesPerSec = s.ewmaThroughputBytesPerSec,
                sampleCount = s.sampleCount,
                cooldownUntilMs = s.cooldownUntilMs,
                consecutiveHardFailures = s.consecutiveHardFailures,
            )
        }

    /**
     * Selects the next node after [currentIdx] triggers a slow-node circuit break:
     * 1. Prefer the first candidate after [currentIdx] that has never hard-failed and is NOT in cooldown.
     * 2. Otherwise pick the historically fastest working (non-hard-failed) node — never proactively
     *    abandon a working node to jump back onto a node with active hard failures.
     * 3. If that best node is already [currentIdx], return null to avoid thrashing the active stream.
     */
    fun selectBestSlowSwitchTarget(currentIdx: Int, nowMs: Long): Int? =
        synchronized(lock) {
            val n = nodes.size
            if (n <= 1) return@synchronized null
            val cur = Math.floorMod(currentIdx, n)
            for (step in 1 until n) {
                val candidate = (cur + step) % n
                val state = nodes[candidate]
                if (state.consecutiveHardFailures == 0 && nowMs >= state.cooldownUntilMs) {
                    return@synchronized candidate
                }
            }
            val best = pickBestMeasuredLocked(preferredStartIdx = cur)
            if (best == cur) null else best
        }

    /**
     * Builds the ordered candidate attempt list for opening a chunk:
     * 1. Clean healthy nodes (`consecutiveHardFailures == 0` and not in cooldown), preserving ring order.
     * 2. Working nodes in slow cooldown (`consecutiveHardFailures == 0`), highest measured throughput first.
     * 3. Previously hard-failed nodes (`consecutiveHardFailures > 0`) as last-resort failover so dead
     *    nodes never preempt a working node once their cooldown elapses.
     */
    fun buildAttemptOrder(
        preferredIdx: Int,
        excludeFirstIdx: Int,
        nowMs: Long,
    ): List<Int> =
        synchronized(lock) {
            val n = nodes.size
            if (n == 0) return@synchronized emptyList()
            val start = Math.floorMod(preferredIdx, n)
            val ring =
                buildList(n) {
                    for (step in 0 until n) {
                        val candidate = (start + step) % n
                        if (excludeFirstIdx in 0 until n && n > 1 && candidate == excludeFirstIdx) {
                            continue
                        }
                        add(candidate)
                    }
                }
            val healthyClean =
                ring.filter { nodes[it].consecutiveHardFailures == 0 && nowMs >= nodes[it].cooldownUntilMs }
            val coolingWorking =
                ring
                    .filter { nodes[it].consecutiveHardFailures == 0 && nowMs < nodes[it].cooldownUntilMs }
                    .sortedWith(
                        compareByDescending<Int> { rankingThroughputLocked(it) }
                            .thenBy { it }
                    )
            val hardFailed =
                ring
                    .filter { nodes[it].consecutiveHardFailures > 0 }
                    .sortedWith(
                        compareBy<Int> { nowMs < nodes[it].cooldownUntilMs }
                            .thenBy { nodes[it].consecutiveHardFailures }
                            .thenByDescending { rankingThroughputLocked(it) }
                            .thenBy { it }
                    )
            healthyClean + coolingWorking + hardFailed
        }

    private fun rankingThroughputLocked(idx: Int): Long {
        val s = nodes[idx]
        return when {
            s.ewmaThroughputBytesPerSec > 0L -> s.ewmaThroughputBytesPerSec
            s.lastThroughputBytesPerSec > 0L -> s.lastThroughputBytesPerSec
            else -> 0L
        }
    }

    private fun pickBestMeasuredLocked(preferredStartIdx: Int): Int {
        var bestIdx = preferredStartIdx
        for (i in nodes.indices) {
            val curBest = nodes[bestIdx]
            val cand = nodes[i]
            val curHardFail = curBest.consecutiveHardFailures > 0
            val candHardFail = cand.consecutiveHardFailures > 0
            if (curHardFail != candHardFail) {
                if (!candHardFail) bestIdx = i
                continue
            }
            val candScore = rankingThroughputLocked(i)
            val bestScore = rankingThroughputLocked(bestIdx)
            if (candScore > bestScore) {
                bestIdx = i
            } else if (candScore == bestScore && i < bestIdx) {
                bestIdx = i
            }
        }
        return bestIdx
    }
}

data class ChunkTrackState(
    val urls: List<String>,
    val activeIndexHolder: AtomicInteger = AtomicInteger(0),
    val policy: ChunkStreamTrackPolicy =
        resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L),
    val healthTracker: ChunkNodeHealthTracker = ChunkNodeHealthTracker(urls.size.coerceAtLeast(1)),
)

internal val defaultChunkPrefetchExecutor: ExecutorService by lazy {
    val seq = AtomicInteger(1)
    val pool =
        ThreadPoolExecutor(
            2,
            4,
            30L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(32),
            { r ->
                Thread(r, "pv-chunk-prefetch-${seq.getAndIncrement()}").apply {
                    isDaemon = true
                }
            },
            ThreadPoolExecutor.AbortPolicy(),
        )
    pool.allowCoreThreadTimeOut(true)
    pool
}

/**
 * Pure JVM bounded-Range chunking, ahead-prefetch & multi-CDN slow/error hot-failover engine:
 * - Adaptive chunk sizing driven by track bitrate (8 MiB / 12 MiB for video, 2-4 MiB for audio).
 * - Immediate streaming return on `open()` (never waits for full chunk download); `close()`/seek
 *   immediately aborts in-flight HTTP calls and cancels/releases ahead prefetch buffers.
 * - Background single-chunk ahead prefetch on an isolated upstream instance (strictly capped at
 *   <= 16 MiB video / <= 2 MiB audio), seamlessly streaming bytes to the consumer with zero TTFB gap.
 * - Per-node TTFB & active-I/O throughput circuit breaker: detects throttled slow nodes without
 *   false triggers during playback pause/backpressure, places slow nodes into cooldown (50s),
 *   hot-switches at exact `currentPos`, and falls back to the fastest historically measured node
 *   when all candidates are in cooldown.
 * - Preserves HTTP 200 `Content-Length` total-size fallback and HTTP 403/5xx/socket hot failover.
 */
class ResilientChunkedStreamEngine(
    private val upstream: ChunkStreamUpstream,
    private val candidateUrls: List<String>,
    private val chunkSizeBytes: Long = VIDEO_REGULAR_CHUNK_BYTES,
    private val activeIndexHolder: AtomicInteger = AtomicInteger(0),
    private val trackPolicy: ChunkStreamTrackPolicy? = null,
    private val nodeHealthTracker: ChunkNodeHealthTracker? = null,
    private val prefetchUpstreamFactory: (() -> ChunkStreamUpstream)? = null,
    private val prefetchExecutor: Executor? = null,
    private val clockNs: () -> Long = { System.nanoTime() },
) {
    private var urls: List<String> = candidateUrls.filter { it.isNotBlank() }
    private val effectivePolicy: ChunkStreamTrackPolicy =
        trackPolicy
            ?: resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L).let { base ->
                val safeChunk = chunkSizeBytes.coerceAtLeast(1L)
                base.copy(
                    chunkSizeBytes = safeChunk,
                    prefetchEnabled = prefetchUpstreamFactory != null,
                    maxPrefetchBytes =
                        if (prefetchUpstreamFactory != null) {
                            minOf(safeChunk, MAX_VIDEO_PREFETCH_BYTES)
                        } else {
                            0L
                        },
                )
            }
    private val effectiveChunkSizeBytes: Long = effectivePolicy.chunkSizeBytes.coerceAtLeast(1L)
    private val effectiveMaxPrefetchBytes: Long =
        if (!effectivePolicy.prefetchEnabled || prefetchUpstreamFactory == null) {
            0L
        } else {
            val hardCap =
                if (effectivePolicy.trackKind == ChunkTrackKind.AUDIO) MAX_AUDIO_PREFETCH_BYTES
                else MAX_VIDEO_PREFETCH_BYTES
            effectivePolicy.maxPrefetchBytes.coerceIn(0L, hardCap)
        }
    private val healthTracker: ChunkNodeHealthTracker =
        nodeHealthTracker?.takeIf { it.size >= urls.size.coerceAtLeast(1) }
            ?: ChunkNodeHealthTracker(urls.size.coerceAtLeast(1))

    private var sessionGeneration: Long = 0L
    private var currentPos: Long = 0L
    private var totalResourceSize: Long = C.LENGTH_UNSET.toLong()
    private var remainingRequested: Long = C.LENGTH_UNSET.toLong()
    private var upstreamOpen: Boolean = false
    private var chunkBytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var chunkStartPos: Long = 0L
    private var chunkExpectedBytes: Long = 0L
    private var chunkBytesRead: Long = 0L
    private var chunkTtfbMs: Long = 0L
    private var chunkActiveIoNs: Long = 0L
    private var chunkSlowHandled: Boolean = false
    private var activeCandidateIdx: Int = 0
    private var lastResponseHeaders: Map<String, List<String>> = emptyMap()
    private var activeUrl: String = urls.firstOrNull().orEmpty()

    private var activePrefetch: PrefetchTask? = null
    private var consumingPrefetch: PrefetchTask? = null
    private var consumingPrefetchBytesRead: Long = 0L
    private var consumingPrefetchSlowHandled: Boolean = false

    val currentActiveUrl: String
        get() = activeUrl

    val responseHeaders: Map<String, List<String>>
        get() = lastResponseHeaders

    val resolvedChunkSizeBytes: Long
        get() = effectiveChunkSizeBytes

    val resolvedMaxPrefetchBytes: Long
        get() = effectiveMaxPrefetchBytes

    fun nodeHealthSnapshot(index: Int): ChunkNodeHealthSnapshot? = healthTracker.snapshot(index)

    private fun nowMs(): Long = clockNs() / 1_000_000L

    fun open(primaryUrl: String, position: Long, length: Long): Long {
        close()
        sessionGeneration++
        if (urls.isEmpty() && primaryUrl.isNotBlank()) {
            urls = listOf(primaryUrl)
        }
        currentPos = position.coerceAtLeast(0L)
        totalResourceSize = C.LENGTH_UNSET.toLong()
        remainingRequested = length
        chunkBytesRemaining = C.LENGTH_UNSET.toLong()

        val openedLen = openNextChunkWithFailover()
        if (openedLen == 0L) return 0L
        runCatching {
            val host = extractUrlHost(activeUrl)
            Log.i(
                "PureVideoChunk",
                "open host=$host(#$activeCandidateIdx/${urls.size}) pos=$currentPos chunkKB=${effectiveChunkSizeBytes / 1024} " +
                    "bitrateKbps=${effectivePolicy.targetBitrateBps / 1000} prefetch=${effectiveMaxPrefetchBytes > 0L} " +
                    "ttfb=${chunkTtfbMs}ms",
            )
        }
        return if (remainingRequested != C.LENGTH_UNSET.toLong()) {
            remainingRequested
        } else if (totalResourceSize != C.LENGTH_UNSET.toLong()) {
            (totalResourceSize - currentPos).coerceAtLeast(0L)
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    private fun parseContentRangeTotal(headers: Map<String, List<String>>): Long {
        val header =
            headers.entries
                .firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?: return C.LENGTH_UNSET.toLong()
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= header.length) return C.LENGTH_UNSET.toLong()
        return header.substring(slash + 1).trim().toLongOrNull() ?: C.LENGTH_UNSET.toLong()
    }

    private fun parseContentLength(headers: Map<String, List<String>>): Long {
        val header =
            headers.entries
                .firstOrNull { it.key.equals("Content-Length", ignoreCase = true) }
                ?.value
                ?.firstOrNull()
                ?: return C.LENGTH_UNSET.toLong()
        return header.trim().toLongOrNull()?.takeIf { it >= 0L } ?: C.LENGTH_UNSET.toLong()
    }

    private fun computeChunkRequestLength(atPos: Long = currentPos, maxLen: Long = effectiveChunkSizeBytes): Long {
        if (totalResourceSize != C.LENGTH_UNSET.toLong() && atPos >= totalResourceSize) {
            return 0L
        }
        if (remainingRequested == 0L) return 0L
        var reqLen = maxLen
        if (remainingRequested != C.LENGTH_UNSET.toLong()) {
            val requestEnd = currentPos + remainingRequested
            if (atPos >= requestEnd) return 0L
            reqLen = minOf(reqLen, requestEnd - atPos)
        }
        if (totalResourceSize != C.LENGTH_UNSET.toLong()) {
            reqLen = minOf(reqLen, (totalResourceSize - atPos).coerceAtLeast(0L))
        }
        return reqLen.coerceAtLeast(0L)
    }

    private fun openNextChunkWithFailover(excludeFirstIdx: Int = -1): Long {
        if (upstreamOpen) {
            runCatching { upstream.close() }
            upstreamOpen = false
        }
        val reqLen = computeChunkRequestLength()
        if (reqLen <= 0L) return 0L
        if (urls.isEmpty()) throw IOException("No stream URL available")

        val totalCandidates = urls.size
        val preferredIdx = Math.floorMod(activeIndexHolder.get(), totalCandidates)
        val attemptOrder =
            healthTracker.buildAttemptOrder(
                preferredIdx = preferredIdx,
                excludeFirstIdx = excludeFirstIdx,
                nowMs = nowMs(),
            )
        if (attemptOrder.isEmpty()) throw IOException("No stream URL available")

        var lastError: IOException? = null
        val maxAttempts = attemptOrder.size

        for (attempt in 0 until maxAttempts) {
            val candidateIdx = attemptOrder[attempt]
            val url = urls[candidateIdx]
            try {
                val openStartNs = clockNs()
                val res = upstream.open(url, currentPos, reqLen)
                val openElapsedNs = (clockNs() - openStartNs).coerceAtLeast(0L)
                upstreamOpen = true
                activeCandidateIdx = candidateIdx
                activeUrl = url
                activeIndexHolder.set(candidateIdx)
                lastResponseHeaders = res.responseHeaders

                val rangeTotal = parseContentRangeTotal(res.responseHeaders)
                if (rangeTotal > 0L) {
                    totalResourceSize = rangeTotal
                } else if (totalResourceSize == C.LENGTH_UNSET.toLong()) {
                    // HTTP 200 fallback: server omitted Content-Range -> derive total from Content-Length
                    val contentLen = parseContentLength(res.responseHeaders)
                    if (contentLen > 0L) {
                        totalResourceSize = currentPos + contentLen
                    }
                }

                if (totalResourceSize != C.LENGTH_UNSET.toLong() && remainingRequested != C.LENGTH_UNSET.toLong()) {
                    val avail = (totalResourceSize - currentPos).coerceAtLeast(0L)
                    remainingRequested = minOf(remainingRequested, avail)
                }

                val chunkLen =
                    when {
                        res.bytesReturned != C.LENGTH_UNSET.toLong() -> res.bytesReturned
                        totalResourceSize != C.LENGTH_UNSET.toLong() ->
                            minOf(reqLen, (totalResourceSize - currentPos).coerceAtLeast(0L))
                        else -> reqLen
                    }
                chunkBytesRemaining = chunkLen
                chunkStartPos = currentPos
                chunkExpectedBytes = chunkLen
                chunkBytesRead = 0L
                chunkTtfbMs = openElapsedNs / 1_000_000L
                chunkActiveIoNs = openElapsedNs
                chunkSlowHandled = false
                return chunkLen
            } catch (e: IOException) {
                runCatching { upstream.close() }
                upstreamOpen = false
                lastError = e
                healthTracker.markHardFailure(candidateIdx, nowMs(), effectivePolicy.slowNodeCooldownMs)
                runCatching {
                    val host = extractUrlHost(url)
                    val codeTag =
                        (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode?.let { " HTTP $it" }
                            ?: (e as? ChunkHttpStatusException)?.responseCode?.let { " HTTP $it" }
                            ?: ""
                    Log.w(
                        "PureVideoChunk",
                        "chunk fail host=$host pos=$currentPos req=$reqLen attempt=${attempt + 1}/$maxAttempts$codeTag err=${e.javaClass.simpleName}",
                    )
                }
                val hasNext = attempt + 1 < maxAttempts
                if (!hasNext || !isChunkFailoverEligible(e)) {
                    throw e
                }
            }
        }
        throw lastError ?: IOException("All CDN candidates failed")
    }

    private fun maybeStartAheadPrefetch() {
        if (effectiveMaxPrefetchBytes <= 0L) return
        val factory = prefetchUpstreamFactory ?: return
        if (activePrefetch != null || consumingPrefetch != null) return
        if (!upstreamOpen || chunkBytesRemaining <= 0L) return
        if (totalResourceSize == C.LENGTH_UNSET.toLong()) return
        // Avoid launching a prefetch for tiny container header probes (e.g. 4 KiB ftyp/sidx)
        val triggerBytes = minOf(64L * 1024L, maxOf(1L, effectiveChunkSizeBytes / 8L))
        if (chunkBytesRead < triggerBytes) return

        val nextOffset = currentPos + chunkBytesRemaining
        if (nextOffset <= currentPos || nextOffset >= totalResourceSize) return
        val nextLen = computeChunkRequestLength(atPos = nextOffset, maxLen = minOf(effectiveChunkSizeBytes, effectiveMaxPrefetchBytes))
        if (nextLen <= 0L) return

        val candidateIdx = Math.floorMod(activeIndexHolder.get(), urls.size)
        val targetUrl = urls.getOrNull(candidateIdx) ?: return
        val task =
            PrefetchTask(
                generation = sessionGeneration,
                startOffset = nextOffset,
                requestedLength = nextLen,
                maxBufferBytes = effectiveMaxPrefetchBytes,
                candidateIdx = candidateIdx,
                url = targetUrl,
                clockNs = clockNs,
            )
        val executor = prefetchExecutor ?: defaultChunkPrefetchExecutor
        val runnable = Runnable { task.runWith(factory) }
        try {
            if (executor is ExecutorService) {
                task.future = executor.submit(runnable)
            } else {
                executor.execute(runnable)
            }
            activePrefetch = task
        } catch (_: RejectedExecutionException) {
            task.cancel()
        }
    }

    private fun cancelActivePrefetch() {
        val task = activePrefetch ?: return
        activePrefetch = null
        task.cancel()
    }

    private fun cancelConsumingPrefetch() {
        val task = consumingPrefetch ?: return
        consumingPrefetch = null
        consumingPrefetchBytesRead = 0L
        consumingPrefetchSlowHandled = false
        task.cancel()
    }

    private fun attachMatchingPrefetchIfReady(): Boolean {
        val task = activePrefetch ?: return false
        if (task.generation != sessionGeneration || task.startOffset != currentPos) {
            cancelActivePrefetch()
            return false
        }
        activePrefetch = null
        consumingPrefetch = task
        consumingPrefetchBytesRead = 0L
        consumingPrefetchSlowHandled = false
        activeCandidateIdx = task.candidateIdx
        activeUrl = task.url
        if (task.responseHeadersSnapshot().isNotEmpty()) {
            lastResponseHeaders = task.responseHeadersSnapshot()
        }
        return true
    }

    private fun handleSlowNodeSwitch(
        fromIdx: Int,
        measuredBytesPerSec: Long,
        ttfbMs: Long,
        reason: String,
    ): Boolean {
        if (urls.size <= 1) return false
        val now = nowMs()
        healthTracker.markSlowCooldown(
            idx = fromIdx,
            nowMs = now,
            cooldownMs = effectivePolicy.slowNodeCooldownMs,
            measuredBytesPerSec = measuredBytesPerSec,
            ttfbMs = ttfbMs,
        )
        val nextIdx = healthTracker.selectBestSlowSwitchTarget(fromIdx, now) ?: return false
        activeIndexHolder.set(nextIdx)
        runCatching {
            val fromHost = extractUrlHost(urls[fromIdx])
            val toHost = extractUrlHost(urls[nextIdx])
            Log.w(
                "PureVideoChunk",
                "slow failover reason=$reason from=$fromHost(#$fromIdx) to=$toHost(#$nextIdx) " +
                    "pos=$currentPos speed=${measuredBytesPerSec / 1024}KB/s<${effectivePolicy.slowNodeThresholdBytesPerSec / 1024}KB/s " +
                    "ttfb=${ttfbMs}ms",
            )
        }
        return true
    }

    private fun checkMidChunkSlowAndMaybeSwitch() {
        if (urls.size <= 1 || chunkSlowHandled) return
        val activeIoMs = chunkActiveIoNs / 1_000_000L
        if (activeIoMs <= 0L) return
        val effectiveBps = (chunkBytesRead * 1_000L) / activeIoMs
        val standardTrigger =
            chunkBytesRead >= effectivePolicy.slowNodeMinBytesSampled &&
                activeIoMs >= effectivePolicy.slowNodeMinElapsedMs &&
                effectiveBps < effectivePolicy.slowNodeThresholdBytesPerSec
        val severeTrickleTrigger =
            chunkExpectedBytes >= effectivePolicy.slowNodeMinBytesSampled &&
                activeIoMs >= effectivePolicy.slowNodeMinElapsedMs + 1_000L &&
                effectiveBps < effectivePolicy.slowNodeThresholdBytesPerSec / 2L
        if (!standardTrigger && !severeTrickleTrigger) return

        chunkSlowHandled = true
        val reason = if (severeTrickleTrigger && !standardTrigger) "stall" else "slow_mid_chunk"
        val switched =
            handleSlowNodeSwitch(
                fromIdx = activeCandidateIdx,
                measuredBytesPerSec = effectiveBps,
                ttfbMs = chunkTtfbMs,
                reason = reason,
            )
        if (switched) {
            cancelActivePrefetch()
            if (upstreamOpen) {
                runCatching { upstream.close() }
                upstreamOpen = false
            }
            chunkBytesRemaining = C.LENGTH_UNSET.toLong()
        }
    }

    private fun recordCompletedChunkHealth(
        candidateIdx: Int,
        bytesRead: Long,
        activeIoNs: Long,
        ttfbMs: Long,
        alreadySlowHandled: Boolean,
    ) {
        if (bytesRead <= 0L) return
        val activeIoMs = (activeIoNs / 1_000_000L).coerceAtLeast(1L)
        val effectiveBps = (bytesRead * 1_000L) / activeIoMs
        if (alreadySlowHandled) return

        val highTtfbStreak =
            healthTracker.recordSample(
                idx = candidateIdx,
                bytes = bytesRead,
                activeIoMs = activeIoMs,
                ttfbMs = ttfbMs,
                highTtfbThresholdMs = effectivePolicy.slowNodeHighTtfbMs,
            )
        if (urls.size <= 1) return
        if (Math.floorMod(activeIndexHolder.get(), urls.size) != candidateIdx) return

        val substantialSlow =
            bytesRead >= effectivePolicy.slowNodeMinBytesSampled &&
                activeIoMs >= 1_000L &&
                effectiveBps < effectivePolicy.slowNodeThresholdBytesPerSec
        val highTtfbSlow =
            highTtfbStreak >= 2 &&
                bytesRead >= minOf(128L * 1024L, effectivePolicy.slowNodeMinBytesSampled) &&
                effectiveBps < effectivePolicy.slowNodeThresholdBytesPerSec

        if (substantialSlow || highTtfbSlow) {
            val switched =
                handleSlowNodeSwitch(
                    fromIdx = candidateIdx,
                    measuredBytesPerSec = effectiveBps,
                    ttfbMs = ttfbMs,
                    reason = if (highTtfbSlow && !substantialSlow) "high_ttfb" else "slow_chunk_avg",
                )
            if (switched) {
                val pending = activePrefetch
                if (pending != null && pending.candidateIdx == candidateIdx && !pending.isFinishedCleanly()) {
                    cancelActivePrefetch()
                }
            }
        }
    }

    private fun readFromConsumingPrefetch(
        task: PrefetchTask,
        buffer: ByteArray,
        offset: Int,
        maxRead: Int,
    ): Int {
        val readResult =
            task.readAvailableOrWait(
                dst = buffer,
                dstOffset = offset,
                maxLen = maxRead,
                shouldAbortForSlowWait = { bytesDownloaded, liveIoMs, ttfbMs ->
                    if (urls.size <= 1 || consumingPrefetchSlowHandled) {
                        false
                    } else if (
                        liveIoMs >= effectivePolicy.slowNodeMinElapsedMs &&
                            (
                                bytesDownloaded >= effectivePolicy.slowNodeMinBytesSampled ||
                                    (task.requestedLength >= effectivePolicy.slowNodeMinBytesSampled &&
                                        liveIoMs >= effectivePolicy.slowNodeMinElapsedMs + 1_000L)
                            )
                    ) {
                        val effectiveBps =
                            if (liveIoMs > 0L) (bytesDownloaded * 1_000L) / liveIoMs else Long.MAX_VALUE
                        val threshold =
                            if (bytesDownloaded >= effectivePolicy.slowNodeMinBytesSampled) {
                                effectivePolicy.slowNodeThresholdBytesPerSec
                            } else {
                                effectivePolicy.slowNodeThresholdBytesPerSec / 2L
                            }
                        if (effectiveBps < threshold) {
                            consumingPrefetchSlowHandled = true
                            handleSlowNodeSwitch(
                                fromIdx = task.candidateIdx,
                                measuredBytesPerSec = effectiveBps,
                                ttfbMs = ttfbMs,
                                reason = "slow_prefetch",
                            )
                        } else {
                            false
                        }
                    } else {
                        false
                    }
                },
            )

        if (readResult > 0) {
            if (task.responseHeadersSnapshot().isNotEmpty()) {
                lastResponseHeaders = task.responseHeadersSnapshot()
            }
            currentPos += readResult
            consumingPrefetchBytesRead += readResult
            if (remainingRequested != C.LENGTH_UNSET.toLong()) {
                remainingRequested = (remainingRequested - readResult).coerceAtLeast(0L)
            }
            return readResult
        }

        // Prefetch finished, aborted for slow switch, or encountered an error
        val stats = task.snapshotStats()
        consumingPrefetch = null
        val bytesFromPrefetch = consumingPrefetchBytesRead
        consumingPrefetchBytesRead = 0L
        val wasSlowHandled = consumingPrefetchSlowHandled
        consumingPrefetchSlowHandled = false
        task.cancel()

        if (readResult == PREFETCH_SLOW_ABORTED) {
            return PREFETCH_RETRY_AT_CURRENT_POS
        }

        val err = stats.error
        if (err != null) {
            healthTracker.markHardFailure(task.candidateIdx, nowMs(), effectivePolicy.slowNodeCooldownMs)
            runCatching {
                val host = extractUrlHost(task.url)
                Log.w(
                    "PureVideoChunk",
                    "prefetch fail host=$host pos=$currentPos err=${err.javaClass.simpleName}",
                )
            }
            if (urls.size > 1 && isChunkFailoverEligible(err)) {
                return PREFETCH_FAILOVER_EXCLUDE_BASE - task.candidateIdx
            }
            if (bytesFromPrefetch == 0L && isChunkFailoverEligible(err)) {
                return PREFETCH_RETRY_AT_CURRENT_POS
            }
            throw err
        }

        val truncated =
            stats.expectedBytes > 0L &&
                stats.writtenBytes < stats.expectedBytes &&
                (totalResourceSize == C.LENGTH_UNSET.toLong() || currentPos < totalResourceSize)
        if (truncated && urls.size > 1) {
            healthTracker.markHardFailure(task.candidateIdx, nowMs(), effectivePolicy.slowNodeCooldownMs)
            return PREFETCH_FAILOVER_EXCLUDE_BASE - task.candidateIdx
        }

        recordCompletedChunkHealth(
            candidateIdx = task.candidateIdx,
            bytesRead = stats.writtenBytes,
            activeIoNs = stats.activeIoNs,
            ttfbMs = stats.ttfbMs,
            alreadySlowHandled = wasSlowHandled,
        )
        return PREFETCH_DRAINED_CLEANLY
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remainingRequested == 0L) return C.RESULT_END_OF_INPUT
        if (totalResourceSize != C.LENGTH_UNSET.toLong() && currentPos >= totalResourceSize) {
            return C.RESULT_END_OF_INPUT
        }

        var readFailovers = 0
        while (true) {
            val maxRead =
                if (remainingRequested != C.LENGTH_UNSET.toLong())
                    minOf(length.toLong(), remainingRequested).toInt()
                else length
            if (maxRead <= 0) return C.RESULT_END_OF_INPUT

            val pref = consumingPrefetch
            if (pref != null) {
                val res = readFromConsumingPrefetch(pref, buffer, offset, maxRead)
                if (res > 0) return res
                if (res == PREFETCH_RETRY_AT_CURRENT_POS) {
                    val opened = openNextChunkWithFailover()
                    if (opened <= 0L) return C.RESULT_END_OF_INPUT
                    continue
                }
                if (res <= PREFETCH_FAILOVER_EXCLUDE_BASE) {
                    val failedIdx = PREFETCH_FAILOVER_EXCLUDE_BASE - res
                    if (urls.size > 1 && readFailovers + 1 < urls.size) {
                        readFailovers++
                        val opened = openNextChunkWithFailover(excludeFirstIdx = failedIdx)
                        if (opened <= 0L) return C.RESULT_END_OF_INPUT
                        continue
                    }
                    val opened = openNextChunkWithFailover()
                    if (opened <= 0L) return C.RESULT_END_OF_INPUT
                    continue
                }
                // PREFETCH_DRAINED_CLEANLY: check EOF or continue to next chunk
                if (remainingRequested == 0L) return C.RESULT_END_OF_INPUT
                if (totalResourceSize != C.LENGTH_UNSET.toLong() && currentPos >= totalResourceSize) {
                    return C.RESULT_END_OF_INPUT
                }
                continue
            }

            if (!upstreamOpen) {
                if (attachMatchingPrefetchIfReady()) {
                    continue
                }
                val opened = openNextChunkWithFailover()
                if (opened <= 0L) return C.RESULT_END_OF_INPUT
            }

            val readStartNs = clockNs()
            val n =
                try {
                    upstream.read(buffer, offset, maxRead)
                } catch (e: IOException) {
                    runCatching { upstream.close() }
                    upstreamOpen = false
                    healthTracker.markHardFailure(
                        activeCandidateIdx,
                        nowMs(),
                        effectivePolicy.slowNodeCooldownMs,
                    )
                    if (urls.size > 1 && readFailovers + 1 < urls.size && isChunkFailoverEligible(e)) {
                        val failedIdx = activeCandidateIdx
                        cancelActivePrefetch()
                        readFailovers++
                        val opened = openNextChunkWithFailover(excludeFirstIdx = failedIdx)
                        if (opened <= 0L) return C.RESULT_END_OF_INPUT
                        continue
                    }
                    throw e
                }
            val readElapsedNs = (clockNs() - readStartNs).coerceAtLeast(0L)
            chunkActiveIoNs += readElapsedNs

            if (n > 0) {
                currentPos += n
                chunkBytesRead += n
                if (remainingRequested != C.LENGTH_UNSET.toLong()) {
                    remainingRequested = (remainingRequested - n).coerceAtLeast(0L)
                }
                if (chunkBytesRemaining != C.LENGTH_UNSET.toLong()) {
                    chunkBytesRemaining = (chunkBytesRemaining - n).coerceAtLeast(0L)
                }
                checkMidChunkSlowAndMaybeSwitch()
                if (upstreamOpen) {
                    maybeStartAheadPrefetch()
                }
                return n
            }

            // Current chunk drained — detect unexpected mid-chunk truncation on a dying CDN node
            val truncatedMidChunk =
                chunkBytesRemaining > 0L &&
                    (totalResourceSize == C.LENGTH_UNSET.toLong() || currentPos < totalResourceSize)
            val completedIdx = activeCandidateIdx
            val completedBytes = chunkBytesRead
            val completedIoNs = chunkActiveIoNs
            val completedTtfbMs = chunkTtfbMs
            val alreadySlowHandled = chunkSlowHandled

            runCatching { upstream.close() }
            upstreamOpen = false
            if (truncatedMidChunk && urls.size > 1 && readFailovers + 1 < urls.size) {
                healthTracker.markHardFailure(
                    completedIdx,
                    nowMs(),
                    effectivePolicy.slowNodeCooldownMs,
                )
                cancelActivePrefetch()
                readFailovers++
                val opened = openNextChunkWithFailover(excludeFirstIdx = completedIdx)
                if (opened <= 0L) return C.RESULT_END_OF_INPUT
                continue
            }

            recordCompletedChunkHealth(
                candidateIdx = completedIdx,
                bytesRead = completedBytes,
                activeIoNs = completedIoNs,
                ttfbMs = completedTtfbMs,
                alreadySlowHandled = alreadySlowHandled,
            )

            if (remainingRequested == 0L) return C.RESULT_END_OF_INPUT
            if (totalResourceSize != C.LENGTH_UNSET.toLong() && currentPos >= totalResourceSize) {
                return C.RESULT_END_OF_INPUT
            }
            if (totalResourceSize == C.LENGTH_UNSET.toLong() && remainingRequested == C.LENGTH_UNSET.toLong()) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    fun close() {
        sessionGeneration++
        cancelActivePrefetch()
        cancelConsumingPrefetch()
        if (upstreamOpen) {
            runCatching { upstream.abort() }
            runCatching { upstream.close() }
            upstreamOpen = false
        }
        chunkBytesRemaining = C.LENGTH_UNSET.toLong()
    }

    private data class PrefetchStats(
        val writtenBytes: Long,
        val expectedBytes: Long,
        val ttfbMs: Long,
        val activeIoNs: Long,
        val error: IOException?,
    )

    private class PrefetchTask(
        val generation: Long,
        val startOffset: Long,
        val requestedLength: Long,
        val maxBufferBytes: Long,
        val candidateIdx: Int,
        val url: String,
        private val clockNs: () -> Long,
    ) {
        private val lock = Object()
        private val blocks = ArrayDeque<ByteArray>()
        private var frontOffset: Int = 0
        private var bufferedBytes: Long = 0L
        private var writtenBytes: Long = 0L
        private var expectedBytes: Long = minOf(requestedLength, maxBufferBytes)
        private var responseHeaders: Map<String, List<String>> = emptyMap()
        private var ttfbMs: Long = 0L
        private var activeIoNs: Long = 0L
        private var finished: Boolean = false
        private var error: IOException? = null

        @Volatile private var cancelled: Boolean = false
        @Volatile private var inFlightIoStartNs: Long = 0L
        @Volatile private var activeUpstream: ChunkStreamUpstream? = null
        @Volatile var future: Future<*>? = null

        fun isFinishedCleanly(): Boolean =
            synchronized(lock) { finished && !cancelled && error == null }

        fun responseHeadersSnapshot(): Map<String, List<String>> =
            synchronized(lock) { responseHeaders }

        fun snapshotStats(): PrefetchStats =
            synchronized(lock) {
                PrefetchStats(
                    writtenBytes = writtenBytes,
                    expectedBytes = expectedBytes,
                    ttfbMs = ttfbMs,
                    activeIoNs = activeIoNs,
                    error = error,
                )
            }

        fun runWith(factory: () -> ChunkStreamUpstream) {
            if (cancelled) return
            val u =
                try {
                    factory()
                } catch (e: Exception) {
                    synchronized(lock) {
                        if (!cancelled) {
                            error = e as? IOException ?: IOException(e)
                        }
                        finished = true
                        lock.notifyAll()
                    }
                    return
                }
            activeUpstream = u
            if (cancelled) {
                activeUpstream = null
                runCatching { u.abort() }
                runCatching { u.close() }
                synchronized(lock) {
                    finished = true
                    lock.notifyAll()
                }
                return
            }

            try {
                val openStart = clockNs()
                inFlightIoStartNs = openStart
                val res = u.open(url, startOffset, requestedLength)
                val openElapsedNs = (clockNs() - openStart).coerceAtLeast(0L)
                inFlightIoStartNs = 0L

                val targetBytes =
                    if (res.bytesReturned != C.LENGTH_UNSET.toLong() && res.bytesReturned >= 0L) {
                        minOf(res.bytesReturned, requestedLength, maxBufferBytes)
                    } else {
                        minOf(requestedLength, maxBufferBytes)
                    }

                synchronized(lock) {
                    if (cancelled) return
                    responseHeaders = res.responseHeaders
                    expectedBytes = targetBytes
                    ttfbMs = openElapsedNs / 1_000_000L
                    activeIoNs = openElapsedNs
                    lock.notifyAll()
                }

                val scratch = ByteArray(PREFETCH_SLICE_BYTES)
                while (!cancelled) {
                    val remaining =
                        synchronized(lock) { (targetBytes - writtenBytes).coerceAtLeast(0L) }
                    if (remaining <= 0L) break
                    val toRead = minOf(scratch.size.toLong(), remaining).toInt()
                    val readStart = clockNs()
                    inFlightIoStartNs = readStart
                    val n = u.read(scratch, 0, toRead)
                    val readElapsedNs = (clockNs() - readStart).coerceAtLeast(0L)
                    inFlightIoStartNs = 0L
                    if (n <= 0) break
                    val slice = scratch.copyOf(n)
                    synchronized(lock) {
                        if (cancelled) return
                        activeIoNs += readElapsedNs
                        blocks.addLast(slice)
                        bufferedBytes += n
                        writtenBytes += n
                        lock.notifyAll()
                    }
                }
            } catch (e: IOException) {
                synchronized(lock) {
                    if (!cancelled) error = e
                }
            } catch (e: Exception) {
                synchronized(lock) {
                    if (!cancelled) error = IOException(e)
                }
            } finally {
                inFlightIoStartNs = 0L
                activeUpstream = null
                runCatching { u.close() }
                synchronized(lock) {
                    finished = true
                    lock.notifyAll()
                }
            }
        }

        fun readAvailableOrWait(
            dst: ByteArray,
            dstOffset: Int,
            maxLen: Int,
            shouldAbortForSlowWait: (bytesDownloaded: Long, liveIoMs: Long, ttfbMs: Long) -> Boolean,
        ): Int {
            synchronized(lock) {
                while (true) {
                    if (cancelled) return PREFETCH_SLOW_ABORTED
                    if (blocks.isNotEmpty()) {
                        val first = blocks.first()
                        val avail = first.size - frontOffset
                        val toCopy = minOf(maxLen, avail)
                        System.arraycopy(first, frontOffset, dst, dstOffset, toCopy)
                        frontOffset += toCopy
                        bufferedBytes -= toCopy
                        if (frontOffset >= first.size) {
                            blocks.removeFirst()
                            frontOffset = 0
                        }
                        return toCopy
                    }
                    if (finished) return C.RESULT_END_OF_INPUT

                    val liveExtraNs =
                        inFlightIoStartNs.takeIf { it > 0L }?.let { (clockNs() - it).coerceAtLeast(0L) }
                            ?: 0L
                    val liveIoMs = (activeIoNs + liveExtraNs) / 1_000_000L
                    if (shouldAbortForSlowWait(writtenBytes, liveIoMs, ttfbMs)) {
                        return PREFETCH_SLOW_ABORTED
                    }

                    try {
                        lock.wait(100L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("Interrupted while waiting for prefetch")
                    }
                }
            }
        }

        fun cancel() {
            cancelled = true
            val u = activeUpstream
            val f = future
            synchronized(lock) {
                blocks.clear()
                frontOffset = 0
                bufferedBytes = 0L
                finished = true
                lock.notifyAll()
            }
            runCatching { u?.abort() }
            runCatching { f?.cancel(true) }
        }
    }

    companion object {
        private const val PREFETCH_SLICE_BYTES = 64 * 1024
        private const val PREFETCH_DRAINED_CLEANLY = -1
        private const val PREFETCH_SLOW_ABORTED = -2
        private const val PREFETCH_RETRY_AT_CURRENT_POS = -3
        private const val PREFETCH_FAILOVER_EXCLUDE_BASE = -100
    }
}

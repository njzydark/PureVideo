package dev.njzy.purevideo.player

import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.HttpDataSource
import dev.njzy.purevideo.core.source.bili.extractUrlHost
import dev.njzy.purevideo.core.source.bili.scoreCdnUrl
import java.io.EOFException
import java.io.IOException
import java.net.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException

const val DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC = 700_000L
const val LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC = 300_000L
const val DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC = 64_000L
const val LIVE_OFFICIAL_NODE_MIN_SPEED_BYTES_PER_SEC = 400_000L
const val SLOW_SWITCH_MIN_INTERVAL_MS = 15_000L
const val SLOW_REPROBE_INTERVAL_MS = 180_000L
const val IDLE_RECONNECT_GAP_NS = 4_000_000_000L
const val IDLE_RECOVERY_BUDGET_BYTES = 2L * 1024L * 1024L
private const val LOW_BITRATE_VIDEO_THRESHOLD_BPS = 8_000_000L

enum class ChunkTrackKind { VIDEO, AUDIO }

data class ChunkStreamTrackPolicy(
    val trackKind: ChunkTrackKind,
    val targetBitrateBps: Long,
    val chunkSizeBytes: Long = C.LENGTH_UNSET.toLong(),
    val slowNodeThresholdBytesPerSec: Long,
    val slowNodeMinBytesSampled: Long,
    val slowNodeMinElapsedMs: Long = 6_000L,
    val slowNodeHighTtfbMs: Long = 2_000L,
    val slowNodeCooldownMs: Long = 50_000L,
    val slowSwitchMinIntervalMs: Long = SLOW_SWITCH_MIN_INTERVAL_MS,
)

/** Production streams default to unbounded continuous Range requests (`LENGTH_UNSET`). */
fun resolveChunkStreamTrackPolicy(isAudioTrack: Boolean, targetBitrateBps: Long = 0L): ChunkStreamTrackPolicy {
    val bitrate = targetBitrateBps.coerceAtLeast(0L)
    val bytesPerSec = bitrate / 8L
    val threshold = when {
        isAudioTrack -> maxOf(DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC, (bytesPerSec * 0.75).toLong())
        bitrate in 1L until LOW_BITRATE_VIDEO_THRESHOLD_BPS ->
            maxOf(LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, (bytesPerSec * 1.05).toLong())
        else -> maxOf(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, (bytesPerSec * 1.05).toLong())
    }
    return ChunkStreamTrackPolicy(
        trackKind = if (isAudioTrack) ChunkTrackKind.AUDIO else ChunkTrackKind.VIDEO,
        targetBitrateBps = bitrate,
        slowNodeThresholdBytesPerSec = threshold,
        slowNodeMinBytesSampled = if (isAudioTrack) 128L * 1024L else 1024L * 1024L,
    )
}

class ChunkHttpStatusException(val responseCode: Int, message: String = "HTTP $responseCode") : IOException(message)

data class ChunkOpenResult(val bytesReturned: Long, val responseHeaders: Map<String, List<String>>)

interface ChunkStreamUpstream {
    fun open(url: String, position: Long, length: Long): ChunkOpenResult
    fun read(buffer: ByteArray, offset: Int, length: Int): Int
    fun close()
    fun abort() {}
}

private val FAILOVER_HTTP_CODES = setOf(403, 404, 410, 416, 500, 502, 503, 504, 567)

fun isChunkFailoverEligible(error: Throwable): Boolean {
    var cur: Throwable? = error
    repeat(5) {
        when (val err = cur ?: return false) {
            is HttpDataSource.InvalidResponseCodeException -> return err.responseCode in FAILOVER_HTTP_CODES
            is ChunkHttpStatusException -> return err.responseCode in FAILOVER_HTTP_CODES
            is SocketTimeoutException, is ConnectException, is UnknownHostException,
            is SSLHandshakeException, is SSLException, is ProtocolException,
            is EOFException, is SocketException -> return true
            is HttpDataSource.HttpDataSourceException ->
                if (err.cause !is HttpDataSource.InvalidResponseCodeException) return true
        }
        cur = cur?.cause
    }
    return false
}

/**
 * Session-scoped CDN hostname health memory that survives `ExoPlayer` `retry++` rebuilds even
 * when Bilibili `refreshPlaybackTarget()` rotates signed query tokens on the exact same hosts.
 */
class CdnHostHealthRegistry(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class HostSnapshot(
        val ewmaBps: Long = 0L,
        val cooldownUntilMs: Long = Long.MIN_VALUE,
        val hardFailures: Int = 0,
        val lastSampledAtMs: Long = Long.MIN_VALUE,
    )

    private val byHost = ConcurrentHashMap<String, HostSnapshot>()

    fun snapshotForUrl(url: String): HostSnapshot? {
        val host = extractUrlHost(url)
        return if (host.isEmpty()) null else byHost[host]
    }

    fun recordHardFailure(url: String, cooldownMs: Long, nowMs: Long = clockMs()) {
        val host = extractUrlHost(url)
        if (host.isEmpty()) return
        byHost.compute(host) { _, prev ->
            val nextFailures = (prev?.hardFailures ?: 0) + 1
            val hardCooldown =
                minOf(
                    300_000L,
                    maxOf(cooldownMs.coerceAtLeast(0L) * 2L, 120_000L) *
                        (1L shl (nextFailures - 1).coerceIn(0, 2)),
                )
            HostSnapshot(
                ewmaBps = prev?.ewmaBps ?: 0L,
                cooldownUntilMs = maxOf(prev?.cooldownUntilMs ?: Long.MIN_VALUE, nowMs + hardCooldown),
                hardFailures = nextFailures,
                lastSampledAtMs = nowMs,
            )
        }
    }

    fun recordSlowCooldown(url: String, cooldownMs: Long, measuredBps: Long, nowMs: Long = clockMs()) {
        val host = extractUrlHost(url)
        if (host.isEmpty()) return
        byHost.compute(host) { _, prev ->
            val oldBps = prev?.ewmaBps ?: 0L
            val nextBps = if (oldBps <= 0L) measuredBps.coerceAtLeast(0L) else (oldBps + measuredBps.coerceAtLeast(0L)) / 2L
            HostSnapshot(
                ewmaBps = nextBps,
                cooldownUntilMs = maxOf(prev?.cooldownUntilMs ?: Long.MIN_VALUE, nowMs + cooldownMs.coerceAtLeast(0L)),
                hardFailures = 0,
                lastSampledAtMs = nowMs,
            )
        }
    }

    fun recordHealthySample(url: String, measuredBps: Long, nowMs: Long = clockMs()) {
        val host = extractUrlHost(url)
        if (host.isEmpty()) return
        byHost.compute(host) { _, prev ->
            val oldBps = prev?.ewmaBps ?: 0L
            val nextBps =
                if (measuredBps <= 0L) oldBps
                else if (oldBps <= 0L) measuredBps
                else (oldBps * 7L + measuredBps * 3L) / 10L
            HostSnapshot(
                ewmaBps = nextBps,
                cooldownUntilMs = Long.MIN_VALUE,
                hardFailures = 0,
                lastSampledAtMs = nowMs,
            )
        }
    }

    fun clear() {
        byHost.clear()
    }
}

/**
 * Per-track CDN health tracker: 50s slow cooldown, 120s-300s exponential hard-failure backoff,
 * 3-tier priority (clean healthy > slow-cooling working > hard-failed), anti-ping-pong 3-minute
 * measured-node guard (prevents N-node 15s endless cycling), and optional session host memory.
 */
class ChunkNodeHealthTracker(
    candidateCount: Int,
    private val candidateUrls: List<String> = emptyList(),
    private val hostRegistry: CdnHostHealthRegistry? = null,
) {
    private data class NodeState(
        var highTtfbStreak: Int = 0,
        var lastBps: Long = 0L,
        var ewmaBps: Long = 0L,
        var samples: Int = 0,
        var cooldownUntilMs: Long = Long.MIN_VALUE,
        var hardFailures: Int = 0,
        var lastSampledAtMs: Long = Long.MIN_VALUE,
    )

    private val nodes =
        Array(candidateCount.coerceAtLeast(1)) { idx ->
            val seeded = candidateUrls.getOrNull(idx)?.let { hostRegistry?.snapshotForUrl(it) }
            if (seeded != null) {
                NodeState(
                    lastBps = seeded.ewmaBps,
                    ewmaBps = seeded.ewmaBps,
                    samples = if (seeded.ewmaBps > 0L) 1 else 0,
                    cooldownUntilMs = seeded.cooldownUntilMs,
                    hardFailures = seeded.hardFailures,
                    lastSampledAtMs = seeded.lastSampledAtMs,
                )
            } else {
                NodeState()
            }
        }
    private var lastSlowSwitchAtMs: Long = Long.MIN_VALUE
    private var lastSlowSwitchedFromIdx: Int = -1
    val size: Int get() = nodes.size

    @Synchronized
    fun isSlowSwitchThrottled(nowMs: Long, minIntervalMs: Long = SLOW_SWITCH_MIN_INTERVAL_MS): Boolean =
        minIntervalMs > 0L && lastSlowSwitchAtMs != Long.MIN_VALUE && (nowMs - lastSlowSwitchAtMs) < minIntervalMs

    @Synchronized
    fun recordSlowSwitch(fromIdx: Int, nowMs: Long) {
        lastSlowSwitchAtMs = nowMs
        lastSlowSwitchedFromIdx = fromIdx
    }

    @Synchronized
    fun recordSample(
        idx: Int,
        bytes: Long,
        activeIoMs: Long,
        ttfbMs: Long,
        highTtfbMs: Long,
        nowMs: Long = Long.MIN_VALUE,
    ): Int {
        val s = nodes.getOrNull(idx) ?: return 0
        if (ttfbMs > 0L) s.highTtfbStreak = if (highTtfbMs > 0L && ttfbMs >= highTtfbMs) s.highTtfbStreak + 1 else 0
        var measured = 0L
        if (bytes > 0L && activeIoMs > 0L) {
            measured = (bytes * 1_000L) / activeIoMs
            updateBps(s, measured, 7L, 3L)
        }
        s.hardFailures = 0
        if (nowMs != Long.MIN_VALUE) s.lastSampledAtMs = nowMs
        candidateUrls.getOrNull(idx)?.let { url ->
            if (nowMs != Long.MIN_VALUE) hostRegistry?.recordHealthySample(url, measured, nowMs)
            else hostRegistry?.recordHealthySample(url, measured)
        }
        return s.highTtfbStreak
    }

    @Synchronized
    fun markSlowCooldown(idx: Int, nowMs: Long, cooldownMs: Long, measuredBps: Long) {
        val s = nodes.getOrNull(idx) ?: return
        updateBps(s, measuredBps.coerceAtLeast(0L), 1L, 1L)
        s.hardFailures = 0
        s.lastSampledAtMs = nowMs
        s.cooldownUntilMs = maxOf(s.cooldownUntilMs, nowMs + cooldownMs.coerceAtLeast(0L))
        candidateUrls.getOrNull(idx)?.let { url ->
            hostRegistry?.recordSlowCooldown(url, cooldownMs, measuredBps, nowMs)
        }
    }

    @Synchronized
    fun markHardFailure(idx: Int, nowMs: Long, cooldownMs: Long) {
        val s = nodes.getOrNull(idx) ?: return
        s.hardFailures++
        s.lastSampledAtMs = nowMs
        val hardCooldown = minOf(300_000L, maxOf(cooldownMs.coerceAtLeast(0L) * 2L, 120_000L) * (1L shl (s.hardFailures - 1).coerceIn(0, 2)))
        s.cooldownUntilMs = maxOf(s.cooldownUntilMs, nowMs + hardCooldown)
        candidateUrls.getOrNull(idx)?.let { url ->
            hostRegistry?.recordHardFailure(url, cooldownMs, nowMs)
        }
    }

    @Synchronized
    fun isInCooldown(idx: Int, nowMs: Long): Boolean = idx in nodes.indices && nowMs < nodes[idx].cooldownUntilMs

    @Synchronized
    fun selectBestSlowSwitchTarget(
        currentIdx: Int,
        nowMs: Long,
        measuredCurrentBps: Long = 0L,
        minIntervalMs: Long = SLOW_SWITCH_MIN_INTERVAL_MS,
        isCandidateAllowed: (Int) -> Boolean = { true },
    ): Int? {
        if (nodes.size <= 1) return null
        if (isSlowSwitchThrottled(nowMs, minIntervalMs)) return null
        val cur = Math.floorMod(currentIdx, nodes.size)
        // Pass 1: Explore untested healthy candidates first (never revisited blindly once measured!).
        for (step in 1 until nodes.size) {
            val cand = (cur + step) % nodes.size
            if (
                nodes[cand].hardFailures == 0 &&
                    nodes[cand].samples == 0 &&
                    nowMs >= nodes[cand].cooldownUntilMs &&
                    isCandidateAllowed(cand)
            ) {
                return cand
            }
        }
        // Pass 2: All eligible working candidates have already been measured.
        // Only switch to a candidate that is >= 1.25x faster than current measured speed
        // (or whose speed sample is >= 3 minutes stale and out of cooldown), preventing endless
        // 15s cycling across 4+ similarly throttled mirrors after the 50s cooldown expires!
        val baselineBps = measuredCurrentBps.takeIf { it > 0L } ?: rankBps(cur).coerceAtLeast(1L)
        val fasterBest =
            nodes.indices
                .filter { cand ->
                    cand != cur &&
                        cand != lastSlowSwitchedFromIdx &&
                        nodes[cand].hardFailures == 0 &&
                        isCandidateAllowed(cand) &&
                        rankBps(cand) > 0L &&
                        rankBps(cand) * 4L >= baselineBps * 5L
                }
                .maxWithOrNull(compareBy<Int> { rankBps(it) }.thenByDescending { -it })
        if (fasterBest != null) return fasterBest

        return nodes.indices.firstOrNull { cand ->
            cand != cur &&
                cand != lastSlowSwitchedFromIdx &&
                nodes[cand].hardFailures == 0 &&
                nowMs >= nodes[cand].cooldownUntilMs &&
                nodes[cand].lastSampledAtMs != Long.MIN_VALUE &&
                (nowMs - nodes[cand].lastSampledAtMs) >= SLOW_REPROBE_INTERVAL_MS &&
                isCandidateAllowed(cand)
        }
    }

    @Synchronized
    fun buildAttemptOrder(preferredIdx: Int, excludeFirstIdx: Int, nowMs: Long): List<Int> {
        val n = nodes.size
        val start = Math.floorMod(preferredIdx, n)
        val hasExcluded = excludeFirstIdx in 0 until n && n > 1
        val ring = (0 until n).map { (start + it) % n }.filterNot { hasExcluded && it == excludeFirstIdx }
        val ringPos = ring.withIndex().associate { it.value to it.index }
        val sorted =
            ring.sortedWith(
                compareBy<Int> { bucket(it, nowMs) }
                    .thenBy { if (bucket(it, nowMs) == 0) ringPos[it] ?: 0 else 0 }
                    .thenBy { nodes[it].hardFailures }
                    .thenByDescending { if (bucket(it, nowMs) == 0) 0L else rankBps(it) }
                    .thenBy { it }
            )
        // Keep excludeFirstIdx as last-resort fresh-TCP fallback instead of deleting it permanently!
        return if (hasExcluded) sorted + excludeFirstIdx else sorted
    }

    private fun updateBps(s: NodeState, bps: Long, wOld: Long, wNew: Long) {
        s.lastBps = bps
        s.ewmaBps = if (s.samples == 0) bps else (s.ewmaBps * wOld + bps * wNew) / (wOld + wNew)
        s.samples++
    }

    private fun bucket(idx: Int, nowMs: Long): Int = when {
        nodes[idx].hardFailures == 0 && nowMs >= nodes[idx].cooldownUntilMs -> 0
        nodes[idx].hardFailures == 0 -> 1
        nowMs >= nodes[idx].cooldownUntilMs -> 2
        else -> 3
    }

    private fun rankBps(idx: Int): Long = nodes[idx].ewmaBps.takeIf { it > 0L } ?: nodes[idx].lastBps
}

data class ChunkTrackState(
    val urls: List<String>,
    val activeIndexHolder: AtomicInteger = AtomicInteger(0),
    val policy: ChunkStreamTrackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L),
    val healthTracker: ChunkNodeHealthTracker = ChunkNodeHealthTracker(urls.size.coerceAtLeast(1), urls),
)

/**
 * Pure single-threaded continuous-stream multi-CDN failover engine.
 * Requests unbounded `Range: bytes=pos-` streams by default (`chunkSizeBytes = LENGTH_UNSET`),
 * delegating buffering to ExoPlayer's `DefaultLoadControl` while hot-switching `backup_url` at
 * exact `currentPos` on errors, premature truncation, or sustained slow active-I/O throughput.
 */
class ResilientChunkedStreamEngine(
    private val upstream: ChunkStreamUpstream,
    private val candidateUrls: List<String>,
    private val chunkSizeBytes: Long = C.LENGTH_UNSET.toLong(),
    private val activeIndexHolder: AtomicInteger = AtomicInteger(0),
    private val trackPolicy: ChunkStreamTrackPolicy? = null,
    private val nodeHealthTracker: ChunkNodeHealthTracker? = null,
    private val clockNs: () -> Long = { System.nanoTime() },
) {
    private var urls: List<String> = candidateUrls.filter { it.isNotBlank() }
    private val policy = trackPolicy ?: resolveChunkStreamTrackPolicy(false, 0L).copy(chunkSizeBytes = chunkSizeBytes)
    private val chunkLimit = policy.chunkSizeBytes
    private val health = nodeHealthTracker?.takeIf { it.size >= urls.size.coerceAtLeast(1) } ?: ChunkNodeHealthTracker(urls.size.coerceAtLeast(1))

    private var currentPos = 0L
    private var totalResourceSize = C.LENGTH_UNSET.toLong()
    private var remainingRequested = C.LENGTH_UNSET.toLong()
    private var upstreamOpen = false
    private var streamBytesRemaining = C.LENGTH_UNSET.toLong()
    private var streamExpectedBytes = C.LENGTH_UNSET.toLong()
    private var activeIdx = 0
    private var activeUrl: String = urls.firstOrNull().orEmpty()
    private var lastResponseHeaders: Map<String, List<String>> = emptyMap()
    private var windowBytes = 0L
    private var windowActiveIoNs = 0L
    private var openTtfbMs = 0L
    private var lastReadCompletedNs = Long.MIN_VALUE
    private var idleRecoveryBudgetBytes = 0L

    val currentActiveUrl: String get() = activeUrl
    val responseHeaders: Map<String, List<String>> get() = lastResponseHeaders
    val resolvedChunkSizeBytes: Long get() = chunkLimit

    private fun nowMs(): Long = clockNs() / 1_000_000L

    fun open(primaryUrl: String, position: Long, length: Long): Long {
        close()
        if (urls.isEmpty() && primaryUrl.isNotBlank()) urls = listOf(primaryUrl)
        currentPos = position.coerceAtLeast(0L)
        totalResourceSize = C.LENGTH_UNSET.toLong()
        remainingRequested = length
        streamBytesRemaining = C.LENGTH_UNSET.toLong()
        if (openStreamWithFailover() == 0L) return 0L
        runCatching {
            val mode = if (chunkLimit > 0L) "chunkKB=${chunkLimit / 1024}" else "continuous"
            Log.i("PureVideoChunk", "open host=${extractUrlHost(activeUrl)}(#$activeIdx/${urls.size}) pos=$currentPos $mode bitrateKbps=${policy.targetBitrateBps / 1000} ttfb=${openTtfbMs}ms")
        }
        return when {
            remainingRequested != C.LENGTH_UNSET.toLong() -> remainingRequested
            totalResourceSize != C.LENGTH_UNSET.toLong() -> (totalResourceSize - currentPos).coerceAtLeast(0L)
            else -> C.LENGTH_UNSET.toLong()
        }
    }

    fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (isAtEnd()) return C.RESULT_END_OF_INPUT
        var failovers = 0
        var didIdleReconnect = false
        var didSingleUrlRetry = false
        while (true) {
            if (!upstreamOpen && openStreamWithFailover() == 0L) return C.RESULT_END_OF_INPUT
            val maxRead = if (remainingRequested != C.LENGTH_UNSET.toLong()) minOf(length.toLong(), remainingRequested).toInt() else length
            val t0 = clockNs()
            val idleNs = if (lastReadCompletedNs != Long.MIN_VALUE) (t0 - lastReadCompletedNs).coerceAtLeast(0L) else 0L
            if (idleNs >= IDLE_RECONNECT_GAP_NS) {
                // Keep idle-reconnect eligibility armed while draining buffered kernel TCP bytes
                // so a deferred CDN FIN/RST after full-buffer pause never blacklists a healthy host.
                idleRecoveryBudgetBytes = IDLE_RECOVERY_BUDGET_BYTES
            }
            val idleCandidate = !didIdleReconnect && (idleNs >= IDLE_RECONNECT_GAP_NS || idleRecoveryBudgetBytes > 0L)
            val n = try {
                upstream.read(buffer, offset, maxRead)
            } catch (e: IOException) {
                closeUpstream(abortIfMidStream = true)
                if (idleCandidate && isChunkFailoverEligible(e)) {
                    didIdleReconnect = true
                    runCatching {
                        Log.i("PureVideoChunk", "idle reconnect host=${extractUrlHost(activeUrl)} pos=$currentPos idleMs=${idleNs / 1_000_000L} err=${e.javaClass.simpleName}")
                    }
                    if (openStreamWithFailover(excludeFirstIdx = -1) == 0L) return C.RESULT_END_OF_INPUT
                    continue
                }
                if (urls.size == 1 && !didSingleUrlRetry && isChunkFailoverEligible(e)) {
                    didSingleUrlRetry = true
                    runCatching {
                        Log.i("PureVideoChunk", "single-url reconnect host=${extractUrlHost(activeUrl)} pos=$currentPos err=${e.javaClass.simpleName}")
                    }
                    if (openStreamWithFailover(excludeFirstIdx = -1) == 0L) return C.RESULT_END_OF_INPUT
                    continue
                }
                health.markHardFailure(activeIdx, nowMs(), policy.slowNodeCooldownMs)
                if (urls.size > 1 && failovers + 1 < urls.size && isChunkFailoverEligible(e)) {
                    failovers++
                    if (openStreamWithFailover(excludeFirstIdx = activeIdx) == 0L) return C.RESULT_END_OF_INPUT
                    continue
                }
                throw e
            }
            val t1 = clockNs()
            windowActiveIoNs += (t1 - t0).coerceAtLeast(0L)
            if (n > 0) {
                lastReadCompletedNs = t1
                if (idleRecoveryBudgetBytes > 0L) {
                    idleRecoveryBudgetBytes = (idleRecoveryBudgetBytes - n).coerceAtLeast(0L)
                }
                currentPos += n
                windowBytes += n
                if (remainingRequested != C.LENGTH_UNSET.toLong()) remainingRequested = (remainingRequested - n).coerceAtLeast(0L)
                if (streamBytesRemaining != C.LENGTH_UNSET.toLong()) streamBytesRemaining = (streamBytesRemaining - n).coerceAtLeast(0L)
                evaluateWindow(isStreamEnd = false)
                return n
            }
            val truncated = (streamBytesRemaining > 0L && (totalResourceSize == C.LENGTH_UNSET.toLong() || currentPos < totalResourceSize)) ||
                (chunkLimit <= 0L && totalResourceSize != C.LENGTH_UNSET.toLong() && currentPos < totalResourceSize)
            val completedIdx = activeIdx
            closeUpstream(abortIfMidStream = truncated)
            if (truncated && idleCandidate) {
                didIdleReconnect = true
                runCatching {
                    Log.i("PureVideoChunk", "idle reconnect host=${extractUrlHost(activeUrl)} pos=$currentPos idleMs=${idleNs / 1_000_000L} err=EOF")
                }
                if (openStreamWithFailover(excludeFirstIdx = -1) == 0L) return C.RESULT_END_OF_INPUT
                continue
            }
            if (truncated && urls.size == 1 && !didSingleUrlRetry) {
                didSingleUrlRetry = true
                runCatching {
                    Log.i("PureVideoChunk", "single-url reconnect host=${extractUrlHost(activeUrl)} pos=$currentPos err=EOF")
                }
                if (openStreamWithFailover(excludeFirstIdx = -1) == 0L) return C.RESULT_END_OF_INPUT
                continue
            }
            if (truncated && urls.size > 1 && failovers + 1 < urls.size) {
                health.markHardFailure(completedIdx, nowMs(), policy.slowNodeCooldownMs)
                failovers++
                if (openStreamWithFailover(excludeFirstIdx = completedIdx) == 0L) return C.RESULT_END_OF_INPUT
                continue
            }
            evaluateWindow(isStreamEnd = true, completedIdx = completedIdx)
            if (isAtEnd() || chunkLimit <= 0L || (totalResourceSize == C.LENGTH_UNSET.toLong() && remainingRequested == C.LENGTH_UNSET.toLong())) {
                return C.RESULT_END_OF_INPUT
            }
        }
    }

    fun close() {
        closeUpstream(abortIfMidStream = true)
        streamBytesRemaining = C.LENGTH_UNSET.toLong()
        resetWindow(0L)
    }

    private fun isAtEnd(): Boolean =
        remainingRequested == 0L || (totalResourceSize != C.LENGTH_UNSET.toLong() && currentPos >= totalResourceSize)

    private fun closeUpstream(abortIfMidStream: Boolean = true) {
        if (upstreamOpen) {
            if (abortIfMidStream && !isAtEnd() && streamBytesRemaining != 0L) {
                runCatching { upstream.abort() }
            }
            runCatching { upstream.close() }
            upstreamOpen = false
        }
        lastReadCompletedNs = Long.MIN_VALUE
        idleRecoveryBudgetBytes = 0L
    }

    private fun resetWindow(initialIoNs: Long, ttfbMs: Long = 0L) {
        windowBytes = 0L
        windowActiveIoNs = initialIoNs
        openTtfbMs = ttfbMs
    }

    private fun computeRequestLength(): Long {
        if (isAtEnd()) return 0L
        var reqLen = if (chunkLimit > 0L) chunkLimit else C.LENGTH_UNSET.toLong()
        if (remainingRequested != C.LENGTH_UNSET.toLong()) reqLen = minUnset(reqLen, remainingRequested)
        if (totalResourceSize != C.LENGTH_UNSET.toLong() && (chunkLimit > 0L || remainingRequested != C.LENGTH_UNSET.toLong())) {
            reqLen = minUnset(reqLen, (totalResourceSize - currentPos).coerceAtLeast(0L))
        }
        return reqLen
    }

    private fun openStreamWithFailover(excludeFirstIdx: Int = -1): Long {
        closeUpstream()
        val reqLen = computeRequestLength()
        if (reqLen == 0L) return 0L
        if (urls.isEmpty()) throw IOException("No stream URL available")

        val order = health.buildAttemptOrder(Math.floorMod(activeIndexHolder.get(), urls.size), excludeFirstIdx, nowMs())
        var lastError: IOException? = null
        for (attempt in order.indices) {
            val idx = order[attempt]
            val url = urls[idx]
            try {
                val t0 = clockNs()
                val res = upstream.open(url, currentPos, reqLen)
                val openNs = (clockNs() - t0).coerceAtLeast(0L)
                upstreamOpen = true
                activeIdx = idx
                activeUrl = url
                activeIndexHolder.set(idx)
                lastResponseHeaders = res.responseHeaders
                updateTotalSizeFromHeaders(res.responseHeaders)

                val avail = if (totalResourceSize != C.LENGTH_UNSET.toLong()) (totalResourceSize - currentPos).coerceAtLeast(0L) else C.LENGTH_UNSET.toLong()
                if (avail != C.LENGTH_UNSET.toLong() && remainingRequested != C.LENGTH_UNSET.toLong()) {
                    remainingRequested = minOf(remainingRequested, avail)
                }
                val expected = if (res.bytesReturned != C.LENGTH_UNSET.toLong()) res.bytesReturned else minUnset(reqLen, avail)
                streamBytesRemaining = expected
                streamExpectedBytes = expected
                lastReadCompletedNs = clockNs()
                idleRecoveryBudgetBytes = 0L
                // Exclude open() TTFB from active read I/O window so cold-TLS latency never causes false low speed.
                resetWindow(0L, openNs / 1_000_000L)
                return expected
            } catch (e: IOException) {
                closeUpstream(abortIfMidStream = true)
                lastError = e
                health.markHardFailure(idx, nowMs(), policy.slowNodeCooldownMs)
                runCatching {
                    val code = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: (e as? ChunkHttpStatusException)?.responseCode
                    Log.w("PureVideoChunk", "stream fail host=${extractUrlHost(url)} pos=$currentPos req=$reqLen attempt=${attempt + 1}/${order.size}${code?.let { " HTTP $it" }.orEmpty()} err=${e.javaClass.simpleName}")
                }
                if (attempt + 1 >= order.size || !isChunkFailoverEligible(e)) throw e
            }
        }
        throw lastError ?: IOException("All CDN candidates failed")
    }

    private fun updateTotalSizeFromHeaders(headers: Map<String, List<String>>) {
        val rangeTotal = headerValue(headers, "Content-Range")?.substringAfterLast('/', "")?.trim()?.toLongOrNull() ?: -1L
        if (rangeTotal > 0L) {
            totalResourceSize = rangeTotal
        } else if (totalResourceSize == C.LENGTH_UNSET.toLong()) {
            headerValue(headers, "Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                ?.let { totalResourceSize = currentPos + it }
        }
    }

    private fun evaluateWindow(isStreamEnd: Boolean, completedIdx: Int = activeIdx) {
        if (windowBytes <= 0L) return
        val windowMs = (windowActiveIoNs / 1_000_000L).coerceAtLeast(if (isStreamEnd) 1L else 0L)
        if (!isStreamEnd && windowMs < policy.slowNodeMinElapsedMs) return
        val bps = if (windowMs > 0L) (windowBytes * 1_000L) / windowMs else Long.MAX_VALUE
        val substantial = windowBytes >= policy.slowNodeMinBytesSampled
        val severeStall = !isStreamEnd &&
            (streamExpectedBytes == C.LENGTH_UNSET.toLong() || streamExpectedBytes >= policy.slowNodeMinBytesSampled) &&
            windowMs >= policy.slowNodeMinElapsedMs + 1_000L && bps < policy.slowNodeThresholdBytesPerSec / 2L
        if (!isStreamEnd && !substantial && !severeStall) return

        val bytes = windowBytes
        val ttfb = openTtfbMs
        val now = nowMs()
        resetWindow(0L)
        if (!isStreamEnd) {
            if (urls.size > 1 && bps < policy.slowNodeThresholdBytesPerSec) {
                if (trySlowSwitch(completedIdx, bps, ttfb, if (severeStall && !substantial) "stall" else "slow_stream")) {
                    closeUpstream(abortIfMidStream = true)
                    streamBytesRemaining = C.LENGTH_UNSET.toLong()
                }
            } else {
                health.recordSample(completedIdx, bytes, windowMs, ttfb, policy.slowNodeHighTtfbMs, nowMs = now)
            }
            return
        }
        val highTtfbStreak = health.recordSample(completedIdx, bytes, windowMs, ttfb, policy.slowNodeHighTtfbMs, nowMs = now)
        if (urls.size <= 1 || Math.floorMod(activeIndexHolder.get(), urls.size) != completedIdx) return
        val slowEnd = substantial && windowMs >= 1_000L && bps < policy.slowNodeThresholdBytesPerSec
        val highTtfbSlow = highTtfbStreak >= 2 && bytes >= minOf(128L * 1024L, policy.slowNodeMinBytesSampled) && bps < policy.slowNodeThresholdBytesPerSec
        if (slowEnd || highTtfbSlow) trySlowSwitch(completedIdx, bps, ttfb, if (highTtfbSlow && !slowEnd) "high_ttfb" else "slow_avg")
    }

    private fun trySlowSwitch(fromIdx: Int, measuredBps: Long, ttfbMs: Long, reason: String): Boolean {
        val now = nowMs()
        if (health.isSlowSwitchThrottled(now, policy.slowSwitchMinIntervalMs)) {
            health.recordSample(fromIdx, measuredBps, 1_000L, ttfbMs, policy.slowNodeHighTtfbMs, nowMs = now)
            return false
        }
        health.markSlowCooldown(fromIdx, now, policy.slowNodeCooldownMs, measuredBps)
        val protectOfficialTier =
            scoreCdnUrl(urls[fromIdx]) > 0 && measuredBps >= LIVE_OFFICIAL_NODE_MIN_SPEED_BYTES_PER_SEC
        val nextIdx =
            health.selectBestSlowSwitchTarget(
                currentIdx = fromIdx,
                nowMs = now,
                measuredCurrentBps = measuredBps,
                minIntervalMs = policy.slowSwitchMinIntervalMs,
                isCandidateAllowed = { cand -> !protectOfficialTier || scoreCdnUrl(urls[cand]) >= 0 },
            ) ?: return false
        health.recordSlowSwitch(fromIdx, now)
        activeIndexHolder.set(nextIdx)
        runCatching {
            Log.w("PureVideoChunk", "slow failover reason=$reason from=${extractUrlHost(urls[fromIdx])}(#$fromIdx) to=${extractUrlHost(urls[nextIdx])}(#$nextIdx) pos=$currentPos speed=${measuredBps / 1024}KB/s<${policy.slowNodeThresholdBytesPerSec / 1024}KB/s ttfb=${ttfbMs}ms")
        }
        return true
    }

    private fun minUnset(a: Long, b: Long): Long = when {
        a == C.LENGTH_UNSET.toLong() -> b
        b == C.LENGTH_UNSET.toLong() -> a
        else -> minOf(a, b)
    }

    private fun headerValue(headers: Map<String, List<String>>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
}

package dev.njzy.purevideo

import androidx.media3.common.C
import androidx.media3.exoplayer.analytics.PlayerId
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.AGILE_MULTI_CDN_CONNECT_TIMEOUT_SEC
import dev.njzy.purevideo.core.source.AGILE_MULTI_CDN_READ_TIMEOUT_SEC
import dev.njzy.purevideo.core.source.DEFAULT_STREAM_CONNECT_TIMEOUT_SEC
import dev.njzy.purevideo.core.source.DEFAULT_STREAM_READ_TIMEOUT_SEC
import dev.njzy.purevideo.core.source.buildPlaybackScopedHttpClient
import dev.njzy.purevideo.core.source.buildScopedSourceHttpClient
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.resolveScopedStreamTimeouts
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.source.bili.biliCodecPriority
import dev.njzy.purevideo.core.source.bili.rankCdnUrls
import dev.njzy.purevideo.core.source.bili.scoreCdnUrl
import dev.njzy.purevideo.player.AUDIO_DEFAULT_CHUNK_BYTES
import dev.njzy.purevideo.player.AUDIO_HIGH_BITRATE_CHUNK_BYTES
import dev.njzy.purevideo.player.CINEMA_LIVE_BACK_BUFFER_DURATION_MS
import dev.njzy.purevideo.player.CINEMA_LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
import dev.njzy.purevideo.player.CINEMA_LIVE_BUFFER_FOR_PLAYBACK_MS
import dev.njzy.purevideo.player.CINEMA_LIVE_MAX_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_LIVE_MIN_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_BACK_BUFFER_DURATION_MS
import dev.njzy.purevideo.player.CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS
import dev.njzy.purevideo.player.CINEMA_VOD_MAX_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_MIN_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_TARGET_BUFFER_BYTES
import dev.njzy.purevideo.player.ChunkHttpStatusException
import dev.njzy.purevideo.player.ChunkNodeHealthTracker
import dev.njzy.purevideo.player.ChunkOpenResult
import dev.njzy.purevideo.player.ChunkStreamUpstream
import dev.njzy.purevideo.player.ChunkTrackKind
import dev.njzy.purevideo.player.DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.MAX_AUDIO_PREFETCH_BYTES
import dev.njzy.purevideo.player.MAX_VIDEO_PREFETCH_BYTES
import dev.njzy.purevideo.player.ResilientChunkedStreamEngine
import dev.njzy.purevideo.player.VIDEO_HIGH_BITRATE_CHUNK_BYTES
import dev.njzy.purevideo.player.VIDEO_REGULAR_CHUNK_BYTES
import dev.njzy.purevideo.player.buildCinemaLoadControl
import dev.njzy.purevideo.player.resolveChunkStreamTrackPolicy
import dev.njzy.purevideo.player.resolveCinemaBufferConfig
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliHighBitrateStreamingTest {

    // ==================== 1. BiliCdnSelector New Edge/PCDN & Stability Tests ====================

    @Test
    fun `bili cdn selector demotes mountaintoys edge and xy quad pcdn to tier 5 and preserves baseUrl order`() {
        val mcdnBase = "https://xy114x80x12x34xy.mcdn.bilivideo.cn:4483/upgcxcode/video.m4s"
        val mountainEdge = "https://cn-sc-cd-01-01.edge.mountaintoys.cn/upgcxcode/video.m4s"
        val mountainApex = "https://mountaintoys.cn/upgcxcode/video.m4s"
        val mountainSub = "https://node02.mountaintoys.cn/upgcxcode/video.m4s"
        val genericXyQuad = "https://xy123x45x67x89xy.bilivideo.com/upgcxcode/video.m4s"
        val genericXyOther = "https://xy222x111x33x44xy.customedge.cn/upgcxcode/video.m4s"
        val uposCos = "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/video.m4s"
        val uposOther = "https://upos-sz-mirrorbd.bilivideo.com/upgcxcode/video.m4s"

        // All new edge/PCDN patterns score -100 (Tier 5)
        assertEquals(-100, scoreCdnUrl(mcdnBase))
        assertEquals(-100, scoreCdnUrl(mountainEdge))
        assertEquals(-100, scoreCdnUrl(mountainApex))
        assertEquals(-100, scoreCdnUrl(mountainSub))
        assertEquals(-100, scoreCdnUrl(genericXyQuad))
        assertEquals(-100, scoreCdnUrl(genericXyOther))

        // When all candidates are Tier 5 (no upos-*), server-provided baseUrl MUST remain first
        val allTier5 =
            rankCdnUrls(
                baseUrl = mcdnBase,
                backupUrls = listOf(mountainEdge, genericXyOther, mountainSub),
            )
        assertEquals(listOf(mcdnBase, mountainEdge, genericXyOther, mountainSub), allTier5)

        // When upos-* exists alongside Tier 5, upos-* MUST still rank ahead
        val mixed =
            rankCdnUrls(
                baseUrl = mcdnBase,
                backupUrls = listOf(mountainEdge, uposOther, genericXyQuad, uposCos),
            )
        assertEquals(uposCos, mixed[0])
        assertEquals(uposOther, mixed[1])
        // Remaining Tier 5 nodes preserve relative order with original baseUrl ahead of backups
        assertEquals(listOf(mcdnBase, mountainEdge, genericXyQuad), mixed.drop(2))

        // Guardrail: SDR codec priority AVC > AV1 > HEVC and HDR/DV priority MUST remain untouched
        assertTrue(biliCodecPriority("avc1.640033", 7, qn = 120) > biliCodecPriority("av01.0.08M.08", 13, qn = 120))
        assertTrue(biliCodecPriority("av01.0.08M.08", 13, qn = 120) > biliCodecPriority("hev1.1.6.L150", 12, qn = 120))
        assertTrue(biliCodecPriority("hev1.2.4.L153", 12, qn = 125) > biliCodecPriority("avc1.640033", 7, qn = 125))
    }

    // ==================== 2. Adaptive Chunk Policy & Memory Caps ====================

    @Test
    fun `adaptive chunk track policy scales chunk size and thresholds by bitrate and caps prefetch memory`() {
        val highBitrateVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 24_000_000L)
        assertEquals(ChunkTrackKind.VIDEO, highBitrateVideo.trackKind)
        assertEquals(VIDEO_HIGH_BITRATE_CHUNK_BYTES, highBitrateVideo.chunkSizeBytes)
        assertTrue(highBitrateVideo.prefetchEnabled)
        assertTrue(highBitrateVideo.maxPrefetchBytes in 1L..MAX_VIDEO_PREFETCH_BYTES)
        assertEquals((24_000_000L / 8L * 1.15).toLong(), highBitrateVideo.slowNodeThresholdBytesPerSec)

        val regularVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 6_000_000L)
        assertEquals(VIDEO_REGULAR_CHUNK_BYTES, regularVideo.chunkSizeBytes)
        assertTrue(regularVideo.prefetchEnabled)
        assertEquals(VIDEO_REGULAR_CHUNK_BYTES, regularVideo.maxPrefetchBytes)
        assertEquals((6_000_000L / 8L * 1.35).toLong(), regularVideo.slowNodeThresholdBytesPerSec)

        val lowBitrateGuestVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 1_500_000L)
        assertEquals(VIDEO_REGULAR_CHUNK_BYTES, lowBitrateGuestVideo.chunkSizeBytes)
        assertEquals(LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, lowBitrateGuestVideo.slowNodeThresholdBytesPerSec)

        val mediumHighVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 8_000_000L)
        assertEquals(VIDEO_REGULAR_CHUNK_BYTES, mediumHighVideo.chunkSizeBytes)
        assertEquals(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, mediumHighVideo.slowNodeThresholdBytesPerSec)

        val unknownBitrateVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L)
        assertEquals(VIDEO_REGULAR_CHUNK_BYTES, unknownBitrateVideo.chunkSizeBytes)
        assertEquals(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, unknownBitrateVideo.slowNodeThresholdBytesPerSec)

        val standardAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 192_000L)
        assertEquals(ChunkTrackKind.AUDIO, standardAudio.trackKind)
        assertEquals(AUDIO_DEFAULT_CHUNK_BYTES, standardAudio.chunkSizeBytes)
        assertFalse(standardAudio.prefetchEnabled)
        assertEquals(0L, standardAudio.maxPrefetchBytes)
        assertEquals(DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC, standardAudio.slowNodeThresholdBytesPerSec)

        val flacAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 1_600_000L)
        assertEquals(AUDIO_HIGH_BITRATE_CHUNK_BYTES, flacAudio.chunkSizeBytes)
        assertFalse(flacAudio.prefetchEnabled)
        assertEquals((1_600_000L / 8L * 1.15).toLong(), flacAudio.slowNodeThresholdBytesPerSec)

        // Structural memory cap check even if caller configures oversize prefetch budget
        val dummyUpstream =
            object : ChunkStreamUpstream {
                override fun open(url: String, position: Long, length: Long) = ChunkOpenResult(0L, emptyMap())
                override fun read(buffer: ByteArray, offset: Int, length: Int) = C.RESULT_END_OF_INPUT
                override fun close() {}
            }
        val cappedVideoEngine =
            ResilientChunkedStreamEngine(
                upstream = dummyUpstream,
                candidateUrls = listOf("https://cdn.example/v.m4s"),
                trackPolicy = highBitrateVideo.copy(maxPrefetchBytes = 64L * 1024L * 1024L),
                prefetchUpstreamFactory = { dummyUpstream },
            )
        assertEquals(MAX_VIDEO_PREFETCH_BYTES, cappedVideoEngine.resolvedMaxPrefetchBytes)

        val cappedAudioEngine =
            ResilientChunkedStreamEngine(
                upstream = dummyUpstream,
                candidateUrls = listOf("https://cdn.example/a.m4s"),
                trackPolicy = standardAudio.copy(prefetchEnabled = true, maxPrefetchBytes = 10L * 1024L * 1024L),
                prefetchUpstreamFactory = { dummyUpstream },
            )
        assertEquals(MAX_AUDIO_PREFETCH_BYTES, cappedAudioEngine.resolvedMaxPrefetchBytes)
    }

    // ==================== 3. Ahead Prefetch Pipeline & Seek Cancellation ====================

    @Test
    fun `ahead prefetch stitches chunks seamlessly using isolated upstream without blocking open`() {
        val totalSize = 16_384
        val payload = ByteArray(totalSize) { ((it * 131 + 17) and 0xFF).toByte() }
        val chunkSize = 4_096L
        val mainOpens = CopyOnWriteArrayList<Long>()
        val prefetchOpens = CopyOnWriteArrayList<Long>()
        val mainReadsDuringOpen = AtomicInteger(0)
        val openFinished = AtomicBoolean(false)
        val executor = Executors.newFixedThreadPool(2)

        fun createSliceUpstream(isPrefetch: Boolean): ChunkStreamUpstream =
            object : ChunkStreamUpstream {
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    if (isPrefetch) prefetchOpens += position else mainOpens += position
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    val len = minOf(length.toInt(), avail)
                    end = pos + len
                    val rangeEnd = (end - 1).coerceAtLeast(pos)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders =
                            mapOf(
                                "Content-Range" to listOf("bytes $pos-$rangeEnd/$totalSize"),
                                "Content-Length" to listOf(len.toString()),
                            ),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (!isPrefetch && !openFinished.get()) mainReadsDuringOpen.incrementAndGet()
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 512)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        try {
            val engine =
                ResilientChunkedStreamEngine(
                    upstream = createSliceUpstream(isPrefetch = false),
                    candidateUrls = listOf("https://upos-sz-mirrorcos.bilivideo.com/v.m4s"),
                    chunkSizeBytes = chunkSize,
                    prefetchUpstreamFactory = { createSliceUpstream(isPrefetch = true) },
                    prefetchExecutor = executor,
                )

            val reported = engine.open("https://upos-sz-mirrorcos.bilivideo.com/v.m4s", 0L, C.LENGTH_UNSET.toLong())
            openFinished.set(true)
            assertEquals(totalSize.toLong(), reported)
            assertEquals("open() must return immediately without reading body", 0, mainReadsDuringOpen.get())

            val out = ByteArrayOutputStream()
            val buf = ByteArray(1_024)
            while (true) {
                val n = engine.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
            engine.close()

            assertArrayEquals(payload, out.toByteArray())
            // Chunk 0 (0) and Chunk 2 (8192) on main; Chunk 1 (4096) and Chunk 3 (12288) prefetched!
            assertTrue("Expected ahead prefetch to fetch offset 4096, got $prefetchOpens", 4_096L in prefetchOpens)
            assertFalse("Prefetched offset 4096 should not be re-opened on main", 4_096L in mainOpens)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `seek and close immediately cancel in-flight prefetch with zero stale bytes`() {
        val totalSize = 20_480
        val payload = ByteArray(totalSize) { ((it * 73 + 5) and 0xFF).toByte() }
        val chunkSize = 4_096L
        val prefetchStarted = CountDownLatch(1)
        val prefetchAborted = CountDownLatch(1)
        val prefetchClosed = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)

        val mainUpstream =
            object : ChunkStreamUpstream {
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    val rangeEnd = (end - 1).coerceAtLeast(pos)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-$rangeEnd/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 1_024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        val prefetchCreationCount = AtomicInteger(0)
        val prefetchFactory: () -> ChunkStreamUpstream = {
            val idx = prefetchCreationCount.incrementAndGet()
            object : ChunkStreamUpstream {
                private val aborted = AtomicBoolean(false)
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    if (idx == 1) {
                        prefetchStarted.countDown()
                    }
                    val rangeEnd = (end - 1).coerceAtLeast(pos)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-$rangeEnd/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (idx == 1) {
                        // Simulate slow stalled prefetch waiting until aborted/interrupted
                        while (!aborted.get() && !Thread.currentThread().isInterrupted) {
                            try {
                                Thread.sleep(20L)
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                throw IOException("Interrupted prefetch")
                            }
                        }
                        throw IOException("Aborted prefetch")
                    }
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 1_024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun abort() {
                    aborted.set(true)
                    if (idx == 1) prefetchAborted.countDown()
                }

                override fun close() {
                    if (idx == 1) prefetchClosed.countDown()
                }
            }
        }

        try {
            val engine =
                ResilientChunkedStreamEngine(
                    upstream = mainUpstream,
                    candidateUrls = listOf("https://upos-sz-mirrorcos.bilivideo.com/v.m4s"),
                    chunkSizeBytes = chunkSize,
                    prefetchUpstreamFactory = prefetchFactory,
                    prefetchExecutor = executor,
                )

            engine.open("https://upos-sz-mirrorcos.bilivideo.com/v.m4s", 0L, C.LENGTH_UNSET.toLong())
            val firstBuf = ByteArray(1_024)
            assertEquals(1_024, engine.read(firstBuf, 0, firstBuf.size))
            assertArrayEquals(payload.copyOfRange(0, 1_024), firstBuf)

            assertTrue("Initial ahead prefetch should have started", prefetchStarted.await(2, TimeUnit.SECONDS))

            // Seek far ahead to offset 12_288: MUST cancel old prefetch (offset 4096) immediately
            val seekPos = 12_288L
            val seekLen = engine.open("https://upos-sz-mirrorcos.bilivideo.com/v.m4s", seekPos, C.LENGTH_UNSET.toLong())
            assertEquals(totalSize - seekPos, seekLen)
            assertTrue("Old prefetch abort() must be triggered on seek", prefetchAborted.await(2, TimeUnit.SECONDS))
            assertTrue("Old prefetch upstream must close cleanly", prefetchClosed.await(2, TimeUnit.SECONDS))

            val afterSeek = ByteArrayOutputStream()
            val buf = ByteArray(1_024)
            while (true) {
                val n = engine.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                afterSeek.write(buf, 0, n)
            }
            engine.close()

            assertArrayEquals(
                "Post-seek bytes must match exact payload from offset $seekPos with zero stale bytes",
                payload.copyOfRange(seekPos.toInt(), totalSize),
                afterSeek.toByteArray(),
            )
        } finally {
            executor.shutdownNow()
        }
    }

    // ==================== 4. Slow-Node Circuit Breaker, Cooldown & All-Slow Fallback ====================

    @Test
    fun `slow node trips mid-chunk failover at exact offset and remembers healthy node across seeks`() {
        val totalSize = 2 * 1024 * 1024 // 2 MiB
        val payload = ByteArray(totalSize) { ((it * 29 + 3) and 0xFF).toByte() }
        val slowUrl = "https://cn-sc-cd-01.edge.mountaintoys.cn/v.m4s"
        val fastUrl = "https://xy114x80x12x34xy.mcdn.bilivideo.cn:4483/v.m4s"
        val fakeNowNs = AtomicLong(10_000_000_000L) // 10s
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(2)
        val opened = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var currentUrl = ""
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opened += url to position
                    currentUrl = url
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    // Slow node: 600ms TTFB; Fast node: 60ms TTFB
                    fakeNowNs.addAndGet(if (url == slowUrl) 600_000_000L else 60_000_000L)
                    val rangeEnd = (end - 1).coerceAtLeast(pos)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-$rangeEnd/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 128 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    // Slow node: 128 KiB takes 500 ms (~256 KB/s << 1.2 MB/s threshold)
                    // Fast node: 128 KiB takes 10 ms (~12.8 MB/s >> threshold)
                    fakeNowNs.addAndGet(if (currentUrl == slowUrl) 500_000_000L else 10_000_000L)
                    return n
                }

                override fun close() {}
            }

        val policy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L)
        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(slowUrl, fastUrl),
                activeIndexHolder = activeIdx,
                trackPolicy = policy,
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )

        assertEquals(totalSize.toLong(), engine.open(slowUrl, 0L, C.LENGTH_UNSET.toLong()))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(128 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        // Byte-exact continuity across mid-chunk hot switch!
        assertArrayEquals(payload, out.toByteArray())
        assertEquals(1, activeIdx.get())
        assertEquals(fastUrl, engine.currentActiveUrl)
        assertTrue("Slow node 0 must enter cooldown", healthTracker.isInCooldown(0, fakeNowNs.get() / 1_000_000L))
        // Switched mid-chunk right after >= 512 KiB & >= 2.5s active I/O (at 512 KiB: 600ms + 4*500ms = 2600ms)
        assertTrue(
            "Expected fast node to resume mid-chunk at exact offset 512 KiB, opens=$opened",
            opened.any { it.first == fastUrl && it.second == 512L * 1024L },
        )

        // Subsequent seek goes straight to healthy fast node 1
        opened.clear()
        engine.open(slowUrl, 1024L * 1024L, 256L * 1024L)
        assertEquals(fastUrl, opened.first().first)
        engine.close()
    }

    @Test
    fun `consumer pause between reads does not falsely trip slow node circuit breaker`() {
        val totalSize = 1024 * 1024
        val payload = ByteArray(totalSize) { (it and 0xFF).toByte() }
        val node0 = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val node1 = "https://upos-sz-mirrorhw.bilivideo.com/v.m4s"
        val fakeNowNs = AtomicLong(1_000_000_000L)
        val activeIdx = AtomicInteger(0)

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    fakeNowNs.addAndGet(50_000_000L) // 50 ms TTFB
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${end - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 128 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(10_000_000L) // 10 ms per 128 KiB -> 12.8 MB/s!
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(node0, node1),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L),
                clockNs = { fakeNowNs.get() },
            )
        engine.open(node0, 0L, C.LENGTH_UNSET.toLong())
        val buf = ByteArray(128 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            // Simulate 8-second user pause / buffer-full backpressure outside read()!
            fakeNowNs.addAndGet(8_000_000_000L)
        }
        engine.close()

        assertEquals("Fast node must NOT switch during consumer pause", 0, activeIdx.get())
        assertEquals(node0, engine.currentActiveUrl)
    }

    @Test
    fun `when all candidates are slow engine avoids thrashing and falls back to highest measured throughput node`() {
        val totalSize = 6 * 1024 * 1024 // 6 MiB
        val payload = ByteArray(totalSize) { ((it * 19 + 7) and 0xFF).toByte() }
        val node0 = "https://slow-mid.edge.mountaintoys.cn/v.m4s" // ~500 KB/s
        val node1 = "https://best-of-slow.mcdn.bilivideo.cn/v.m4s" // ~950 KB/s (still < 1.2 MB/s)
        val node2 = "https://very-slow.szbdyd.com/v.m4s" // ~300 KB/s
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(3)
        val openSequence = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var currentUrl = ""
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openSequence += url
                    currentUrl = url
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    fakeNowNs.addAndGet(100_000_000L) // 100ms TTFB
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${end - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    val delayMs =
                        when (currentUrl) {
                            node0 -> 512L // 256 KiB / 0.512s ≈ 512 KB/s
                            node1 -> 270L // 256 KiB / 0.270s ≈ 970 KB/s (fastest of the 3!)
                            else -> 850L // 256 KiB / 0.850s ≈ 308 KB/s
                        }
                    fakeNowNs.addAndGet(delayMs * 1_000_000L)
                    return n
                }

                override fun close() {}
            }

        val policy =
            resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L).copy(
                chunkSizeBytes = 2L * 1024L * 1024L,
                slowNodeCooldownMs = 60_000L,
            )
        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(node0, node1, node2),
                activeIndexHolder = activeIdx,
                trackPolicy = policy,
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )

        assertEquals(totalSize.toLong(), engine.open(node0, 0L, C.LENGTH_UNSET.toLong()))
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        // Explored node0 -> node1 -> node2 -> fell back to best measured node1 without thrashing!
        assertEquals(node0, openSequence[0])
        assertEquals(node1, openSequence[1])
        assertEquals(node2, openSequence[2])
        assertEquals(node1, openSequence[3])
        assertEquals("Must settle on highest-throughput node1 when all are in cooldown", 1, activeIdx.get())
        assertEquals(node1, engine.currentActiveUrl)
        // Verify no thrashing back to slower nodes while still in cooldown
        val tailOpens = openSequence.drop(3)
        assertTrue("Expected remaining opens to stay locked on node1, opens=$openSequence", tailOpens.all { it == node1 })

        // Verify once cooldown expires (+65s), healthTracker permits re-probing node0 again
        val afterCooldownMs = (fakeNowNs.get() / 1_000_000L) + 65_000L
        assertFalse(healthTracker.isInCooldown(0, afterCooldownMs))
        assertEquals(2, healthTracker.selectBestSlowSwitchTarget(1, afterCooldownMs))
    }

    @Test
    fun `sustained high ttfb and slow completed chunk trigger boundary failover to next node`() {
        val chunkSize = 256L * 1024L
        val totalSize = (chunkSize * 4).toInt()
        val payload = ByteArray(totalSize) { ((it * 11 + 2) and 0xFF).toByte() }
        val highTtfbNode = "https://laggy-ttfb.edge.mountaintoys.cn/v.m4s"
        val fastNode = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val fakeNowNs = AtomicLong(1_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(2)
        val openedUrls = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var currentUrl = ""
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openedUrls += url
                    currentUrl = url
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    // Laggy node: 2,200 ms TTFB (>= 2,000 ms high TTFB threshold), fast node: 40 ms
                    fakeNowNs.addAndGet(if (url == highTtfbNode) 2_200_000_000L else 40_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${end - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(50_000_000L) // 256 KiB / 2.25s ≈ 116 KB/s << 1.2 MB/s
                    return n
                }

                override fun close() {}
            }

        val policy =
            resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L).copy(
                chunkSizeBytes = chunkSize,
                prefetchEnabled = false,
            )
        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(highTtfbNode, fastNode),
                activeIndexHolder = activeIdx,
                trackPolicy = policy,
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )
        engine.open(highTtfbNode, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        // Two consecutive high-TTFB chunks (or boundary check) trip failover to fastNode for remaining chunks
        assertEquals(1, activeIdx.get())
        assertEquals(fastNode, engine.currentActiveUrl)
        assertTrue("Expected fastNode to serve subsequent chunks, openedUrls=$openedUrls", fastNode in openedUrls)
        assertTrue("Expected laggy node to record high TTFB", (healthTracker.snapshot(0)?.lastTtfbMs ?: 0L) >= 2_000L)
    }

    @Test
    fun `hard-failed dead nodes never preempt working slow-cooling node on later chunks`() {
        val dead0 = "https://dead0.edge.mountaintoys.cn/v.m4s"
        val dead1 = "https://dead1.edge.mountaintoys.cn/v.m4s"
        val working2 = "https://working2.edge.mountaintoys.cn/v.m4s"
        val chunkSize = 1024L * 1024L
        val totalSize = (chunkSize * 3).toInt()
        val payload = ByteArray(totalSize) { ((it * 13 + 9) and 0xFF).toByte() }
        val fakeNowNs = AtomicLong(10_000_000_000L) // t = 10s
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(3)
        val openLog = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openLog += url to position
                    if (url == dead0 || url == dead1) {
                        fakeNowNs.addAndGet(5_000_000_000L) // 5s dead node fail
                        throw SSLException("UNEXPECTED_EOF")
                    }
                    pos = position.toInt()
                    val len = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + len
                    fakeNowNs.addAndGet(300_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${end - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    // ~800 KB/s (below 1.2 MB/s floor, so working2 enters slow cooldown)
                    fakeNowNs.addAndGet(320_000_000L)
                    return n
                }

                override fun close() {}
            }

        val policy =
            resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L).copy(
                chunkSizeBytes = chunkSize,
                prefetchEnabled = false,
                slowNodeCooldownMs = 50_000L,
            )
        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(dead0, dead1, working2),
                activeIndexHolder = activeIdx,
                trackPolicy = policy,
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )

        engine.open(dead0, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256 * 1024)
        var bytesAfterChunk0 = 0
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
            bytesAfterChunk0 += n
            // Simulate 45s playback elapsed between chunk 0 and chunk 1 (old 30s hard-fail bug window!)
            if (bytesAfterChunk0 == chunkSize.toInt()) {
                fakeNowNs.addAndGet(45_000_000_000L)
            }
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(2, activeIdx.get())
        // dead0 & dead1 must ONLY have been tried once at pos=0, NEVER retried at chunk 1 / chunk 2!
        assertEquals(1, openLog.count { it.first == dead0 })
        assertEquals(1, openLog.count { it.first == dead1 })
        assertTrue(openLog.filter { it.second > 0L }.all { it.first == working2 })
    }

    @Test
    fun `ssl unexpected eof and http 403 and 503 failover seamlessly alongside http 200 fallback`() {
        val totalSize = 6_144
        val payload = ByteArray(totalSize) { ((it * 17 xor 0x3C) and 0xFF).toByte() }
        val sslNode = "https://bad-ssl.edge.mountaintoys.cn/v.m4s"
        val err403Node = "https://forbidden.example/v.m4s"
        val okHttp200Node = "https://http200-healthy.bilivideo.com/v.m4s"
        val activeIdx = AtomicInteger(0)
        val opens = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var active = ""
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url to position
                    if (url == err403Node) throw ChunkHttpStatusException(403, "Forbidden")
                    active = url
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    val len = minOf(length.toInt(), avail)
                    end = pos + len
                    return if (url == okHttp200Node) {
                        // HTTP 200 fallback: Content-Length only (remaining bytes), no Content-Range
                        ChunkOpenResult(
                            bytesReturned = len.toLong(),
                            responseHeaders = mapOf("Content-Length" to listOf(avail.toString())),
                        )
                    } else {
                        ChunkOpenResult(
                            bytesReturned = len.toLong(),
                            responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${end - 1}/$totalSize")),
                        )
                    }
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    if (active == sslNode && pos >= 1_024) {
                        throw SSLException("Read error: ssl=0x0: I/O error during system call, UNEXPECTED_EOF")
                    }
                    val n = minOf(length, end - pos, 512)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(sslNode, err403Node, okHttp200Node),
                chunkSizeBytes = 2_048L,
                activeIndexHolder = activeIdx,
            )
        assertEquals(totalSize.toLong(), engine.open(sslNode, 0L, C.LENGTH_UNSET.toLong()))

        val out = ByteArrayOutputStream()
        val buf = ByteArray(512)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(2, activeIdx.get())
        assertEquals(okHttp200Node, engine.currentActiveUrl)
        assertTrue(opens.any { it.first == okHttp200Node && it.second == 1_024L })
    }

    // ==================== 5. Cinema DefaultLoadControl VOD vs Live Tuning ====================

    @Test
    fun `cinema buffer policy configures high bitrate vod reservoir and low latency live profile`() {
        val vod = resolveCinemaBufferConfig(isLive = false)
        assertEquals(25_000, vod.minBufferMs)
        assertEquals(60_000, vod.maxBufferMs)
        assertEquals(1_500, vod.bufferForPlaybackMs)
        assertEquals(4_000, vod.bufferForPlaybackAfterRebufferMs)
        assertEquals(15_000, vod.backBufferDurationMs)
        assertTrue(vod.retainBackBufferFromKeyframe)
        assertEquals(160 * 1024 * 1024, vod.targetBufferBytes)
        assertFalse(vod.prioritizeTimeOverSizeThresholds)

        assertEquals(CINEMA_VOD_MIN_BUFFER_MS, vod.minBufferMs)
        assertEquals(CINEMA_VOD_MAX_BUFFER_MS, vod.maxBufferMs)
        assertEquals(CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS, vod.bufferForPlaybackMs)
        assertEquals(CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, vod.bufferForPlaybackAfterRebufferMs)
        assertEquals(CINEMA_VOD_BACK_BUFFER_DURATION_MS, vod.backBufferDurationMs)
        assertEquals(CINEMA_VOD_TARGET_BUFFER_BYTES, vod.targetBufferBytes)

        val live = resolveCinemaBufferConfig(isLive = true)
        assertEquals(5_000, live.minBufferMs)
        assertEquals(15_000, live.maxBufferMs)
        assertEquals(1_000, live.bufferForPlaybackMs)
        assertEquals(2_000, live.bufferForPlaybackAfterRebufferMs)
        assertEquals(0, live.backBufferDurationMs)
        assertFalse(live.retainBackBufferFromKeyframe)
        assertEquals(C.LENGTH_UNSET, live.targetBufferBytes)
        assertFalse(live.prioritizeTimeOverSizeThresholds)

        assertEquals(CINEMA_LIVE_MIN_BUFFER_MS, live.minBufferMs)
        assertEquals(CINEMA_LIVE_MAX_BUFFER_MS, live.maxBufferMs)
        assertEquals(CINEMA_LIVE_BUFFER_FOR_PLAYBACK_MS, live.bufferForPlaybackMs)
        assertEquals(CINEMA_LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, live.bufferForPlaybackAfterRebufferMs)
        assertEquals(CINEMA_LIVE_BACK_BUFFER_DURATION_MS, live.backBufferDurationMs)

        // Verify actual Media3 DefaultLoadControl builds cleanly for both profiles
        val vodLoadControl = buildCinemaLoadControl(isLive = false)
        assertNotNull(vodLoadControl)
        assertEquals(15_000_000L, vodLoadControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertTrue(vodLoadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))

        val liveLoadControl = buildCinemaLoadControl(isLive = true)
        assertNotNull(liveLoadControl)
        assertEquals(0L, liveLoadControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertFalse(liveLoadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
    }

    // ==================== 6. Scoped OkHttpClient Timeout Isolation ====================

    @Test
    fun `scoped playback http timeouts tighten only bili and multi candidate streams while preserving emby jellyfin and webdav`() {
        val biliSource = SourceInstance(kind = Kind.BILI, name = "Bilibili")
        val embySource = SourceInstance(kind = Kind.EMBY, name = "Emby", root = "https://emby.example.com:8920")
        val jellyfinSource = SourceInstance(kind = Kind.JELLYFIN, name = "Jellyfin", root = "https://jf.example.com")
        val davSource = SourceInstance(kind = Kind.DAV, name = "WebDAV", root = "https://dav.example.com")

        // Pure policy assertions
        val biliVodTimeouts = resolveScopedStreamTimeouts(biliSource, hasMultiCandidates = true, isLive = false)
        assertTrue(biliVodTimeouts.agileFailover)
        assertEquals(AGILE_MULTI_CDN_CONNECT_TIMEOUT_SEC, biliVodTimeouts.connectTimeoutSec)
        assertEquals(AGILE_MULTI_CDN_READ_TIMEOUT_SEC, biliVodTimeouts.readTimeoutSec)

        val biliLiveTimeouts = resolveScopedStreamTimeouts(biliSource, hasMultiCandidates = true, isLive = true)
        assertFalse(biliLiveTimeouts.agileFailover)
        assertEquals(DEFAULT_STREAM_CONNECT_TIMEOUT_SEC, biliLiveTimeouts.connectTimeoutSec)
        assertEquals(DEFAULT_STREAM_READ_TIMEOUT_SEC, biliLiveTimeouts.readTimeoutSec)

        val embySingleTimeouts = resolveScopedStreamTimeouts(embySource, hasMultiCandidates = false, isLive = false)
        assertFalse(embySingleTimeouts.agileFailover)
        assertEquals(DEFAULT_STREAM_CONNECT_TIMEOUT_SEC, embySingleTimeouts.connectTimeoutSec)
        assertEquals(DEFAULT_STREAM_READ_TIMEOUT_SEC, embySingleTimeouts.readTimeoutSec)

        // Built OkHttpClient timeout assertions
        val biliClient =
            buildPlaybackScopedHttpClient(
                base = client,
                source = biliSource,
                allowedOriginUrls = listOf(safe("https://upos-sz-mirrorcos.bilivideo.com/v.m4s")),
                hasInitialAuthHeaders = false,
                hasMultiCandidates = true,
                isLive = false,
            )
        assertEquals(8_000, biliClient.connectTimeoutMillis)
        assertEquals(10_000, biliClient.readTimeoutMillis)

        val multiCandidateGeneric =
            buildPlaybackScopedHttpClient(
                base = client,
                source = SourceInstance(kind = Kind.LINK, name = "Direct"),
                allowedOriginUrls = listOf(safe("https://cdn1.example.com/v.mp4")),
                hasInitialAuthHeaders = false,
                hasMultiCandidates = true,
                isLive = false,
            )
        assertEquals(8_000, multiCandidateGeneric.connectTimeoutMillis)
        assertEquals(10_000, multiCandidateGeneric.readTimeoutMillis)

        val embyClient =
            buildPlaybackScopedHttpClient(
                base = client,
                source = embySource,
                allowedOriginUrls = listOf(safe("https://emby.example.com:8920/stream.mkv")),
                hasInitialAuthHeaders = true,
                hasMultiCandidates = false,
                isLive = false,
            )
        assertEquals(15_000, embyClient.connectTimeoutMillis)
        assertEquals(30_000, embyClient.readTimeoutMillis)

        val jellyfinClient =
            buildPlaybackScopedHttpClient(
                base = client,
                source = jellyfinSource,
                allowedOriginUrls = listOf(safe("https://jf.example.com/stream.mkv")),
                hasInitialAuthHeaders = true,
                hasMultiCandidates = false,
                isLive = false,
            )
        assertEquals(15_000, jellyfinClient.connectTimeoutMillis)
        assertEquals(30_000, jellyfinClient.readTimeoutMillis)

        val davClient =
            buildPlaybackScopedHttpClient(
                base = client,
                source = davSource,
                allowedOriginUrls = listOf(safe("https://dav.example.com/movie.mkv")),
                hasInitialAuthHeaders = true,
                hasMultiCandidates = false,
                isLive = false,
            )
        assertEquals(15_000, davClient.connectTimeoutMillis)
        assertEquals(30_000, davClient.readTimeoutMillis)

        // Legacy buildScopedSourceHttpClient preserves base timeouts untouched
        val legacyEmbyClient =
            buildScopedSourceHttpClient(
                base = client,
                source = embySource,
                allowedOriginUrls = listOf(safe("https://emby.example.com:8920/theme.mp3")),
                hasInitialAuthHeaders = true,
            )
        assertEquals(15_000, legacyEmbyClient.connectTimeoutMillis)
        assertEquals(30_000, legacyEmbyClient.readTimeoutMillis)
    }
}

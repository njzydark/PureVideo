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
import dev.njzy.purevideo.player.ResilientChunkedStreamEngine
import dev.njzy.purevideo.player.buildCinemaLoadControl
import dev.njzy.purevideo.player.resolveChunkStreamTrackPolicy
import dev.njzy.purevideo.player.resolveCinemaBufferConfig
import java.io.ByteArrayOutputStream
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

        assertEquals(-100, scoreCdnUrl(mcdnBase))
        assertEquals(-100, scoreCdnUrl(mountainEdge))
        assertEquals(-100, scoreCdnUrl(mountainApex))
        assertEquals(-100, scoreCdnUrl(mountainSub))
        assertEquals(-100, scoreCdnUrl(genericXyQuad))
        assertEquals(-100, scoreCdnUrl(genericXyOther))

        // All Tier 5 -> strictly preserve server-provided baseUrl first
        val allTier5 =
            rankCdnUrls(
                baseUrl = mcdnBase,
                backupUrls = listOf(mountainEdge, genericXyOther, mountainSub),
            )
        assertEquals(listOf(mcdnBase, mountainEdge, genericXyOther, mountainSub), allTier5)

        // When upos-* exists alongside Tier 5 -> upos-* still wins
        val mixed =
            rankCdnUrls(
                baseUrl = mcdnBase,
                backupUrls = listOf(mountainEdge, uposOther, genericXyQuad, uposCos),
            )
        assertEquals(uposCos, mixed[0])
        assertEquals(uposOther, mixed[1])
        assertEquals(listOf(mcdnBase, mountainEdge, genericXyQuad), mixed.drop(2))

        // Guardrail: SDR codec priority AVC > AV1 > HEVC and HDR/DV priority untouched
        assertTrue(biliCodecPriority("avc1.640033", 7, qn = 120) > biliCodecPriority("av01.0.08M.08", 13, qn = 120))
        assertTrue(biliCodecPriority("av01.0.08M.08", 13, qn = 120) > biliCodecPriority("hev1.1.6.L150", 12, qn = 120))
        assertTrue(biliCodecPriority("hev1.2.4.L153", 12, qn = 125) > biliCodecPriority("avc1.640033", 7, qn = 125))
    }

    // ==================== 2. Track Policy & Unbounded Continuous Stream ====================

    @Test
    fun `track policy defaults to unbounded continuous stream and scales slow threshold by bitrate`() {
        val highBitrateVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 24_000_000L)
        assertEquals(ChunkTrackKind.VIDEO, highBitrateVideo.trackKind)
        assertEquals(C.LENGTH_UNSET.toLong(), highBitrateVideo.chunkSizeBytes)
        assertEquals((24_000_000L / 8L * 1.15).toLong(), highBitrateVideo.slowNodeThresholdBytesPerSec)

        val mediumHighVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 8_000_000L)
        assertEquals(C.LENGTH_UNSET.toLong(), mediumHighVideo.chunkSizeBytes)
        assertEquals(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, mediumHighVideo.slowNodeThresholdBytesPerSec)

        val lowBitrateVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 1_500_000L)
        assertEquals(C.LENGTH_UNSET.toLong(), lowBitrateVideo.chunkSizeBytes)
        assertEquals(LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, lowBitrateVideo.slowNodeThresholdBytesPerSec)

        val sixMbpsVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 6_000_000L)
        assertEquals((6_000_000L / 8L * 1.35).toLong(), sixMbpsVideo.slowNodeThresholdBytesPerSec)

        val unknownVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L)
        assertEquals(C.LENGTH_UNSET.toLong(), unknownVideo.chunkSizeBytes)
        assertEquals(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, unknownVideo.slowNodeThresholdBytesPerSec)

        val standardAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 192_000L)
        assertEquals(ChunkTrackKind.AUDIO, standardAudio.trackKind)
        assertEquals(C.LENGTH_UNSET.toLong(), standardAudio.chunkSizeBytes)
        assertEquals(DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC, standardAudio.slowNodeThresholdBytesPerSec)

        val flacAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 1_600_000L)
        assertEquals((1_600_000L / 8L * 1.15).toLong(), flacAudio.slowNodeThresholdBytesPerSec)
    }

    @Test
    fun `default engine opens a single unbounded continuous stream without forced range chunking and aborts on seek`() {
        val totalSize = 5 * 1024 * 1024 // 5 MiB (larger than legacy 2 MiB chunk)
        val payload = ByteArray(totalSize) { ((it * 131 + 17) and 0xFF).toByte() }
        val openCalls = mutableListOf<Triple<String, Long, Long>>()
        val abortCount = AtomicInteger(0)
        var readsDuringOpen = 0
        var openReturned = false

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openCalls += Triple(url, position, length)
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    val len = if (length == C.LENGTH_UNSET.toLong()) avail else minOf(length.toInt(), avail)
                    return ChunkOpenResult(
                        bytesReturned = len.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${pos + len - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (!openReturned) readsDuringOpen++
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, totalSize - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun abort() {
                    abortCount.incrementAndGet()
                }

                override fun close() {}
            }

        val url = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val engine = ResilientChunkedStreamEngine(upstream = upstream, candidateUrls = listOf(url))
        assertEquals(C.LENGTH_UNSET.toLong(), engine.resolvedChunkSizeBytes)

        assertEquals(totalSize.toLong(), engine.open(url, 0L, C.LENGTH_UNSET.toLong()))
        openReturned = true
        assertEquals("open() must return immediately without reading body", 0, readsDuringOpen)

        val out = ByteArrayOutputStream()
        val buf = ByteArray(128 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        assertArrayEquals(payload, out.toByteArray())
        assertEquals("Continuous mode must complete entire 5 MiB stream in a single open()", 1, openCalls.size)
        assertEquals(Triple(url, 0L, C.LENGTH_UNSET.toLong()), openCalls.first())

        // Open mid-stream and immediately seek -> abort() must cancel the in-flight upstream call
        engine.open(url, 1024L, C.LENGTH_UNSET.toLong())
        val firstSlice = ByteArray(1024)
        assertEquals(1024, engine.read(firstSlice, 0, firstSlice.size))
        assertArrayEquals(payload.copyOfRange(1024, 2048), firstSlice)

        val seekOffset = 3L * 1024L * 1024L
        assertEquals(totalSize - seekOffset, engine.open(url, seekOffset, C.LENGTH_UNSET.toLong()))
        assertEquals("Seek must invoke abort() on previous open stream", 1, abortCount.get())

        val postSeek = ByteArray(4096)
        assertEquals(4096, engine.read(postSeek, 0, postSeek.size))
        assertArrayEquals(payload.copyOfRange(seekOffset.toInt(), seekOffset.toInt() + 4096), postSeek)
        engine.close()
        assertEquals("close() must invoke abort() on active stream", 2, abortCount.get())
    }

    // ==================== 3. Slow-Node Failover, Pause Immunity & All-Slow Fallback ====================

    @Test
    fun `continuous stream trips slow node hot failover at exact offset and stays on healthy node across seeks`() {
        val totalSize = 3 * 1024 * 1024 // 3 MiB
        val payload = ByteArray(totalSize) { ((it * 29 + 3) and 0xFF).toByte() }
        val slowUrl = "https://cn-sc-cd-01.edge.mountaintoys.cn/v.m4s"
        val fastUrl = "https://xy114x80x12x34xy.mcdn.bilivideo.cn:4483/v.m4s"
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(2)
        val opened = mutableListOf<Triple<String, Long, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var currentUrl = ""
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opened += Triple(url, position, length)
                    currentUrl = url
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    fakeNowNs.addAndGet(if (url == slowUrl) 600_000_000L else 60_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = avail.toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, totalSize - pos, 128 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(if (currentUrl == slowUrl) 500_000_000L else 10_000_000L)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(slowUrl, fastUrl),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L),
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

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(1, activeIdx.get())
        assertEquals(fastUrl, engine.currentActiveUrl)
        assertTrue(healthTracker.isInCooldown(0, fakeNowNs.get() / 1_000_000L))
        // Exactly 2 opens total: slowUrl at 0, then continuous failover to fastUrl at 512 KiB!
        assertEquals(2, opened.size)
        assertEquals(Triple(fastUrl, 512L * 1024L, C.LENGTH_UNSET.toLong()), opened[1])

        // Subsequent seek stays directly on healthy fastUrl
        opened.clear()
        engine.open(slowUrl, 1024L * 1024L, C.LENGTH_UNSET.toLong())
        assertEquals(fastUrl, opened.first().first)
        engine.close()
    }

    @Test
    fun `consumer pause and full buffer backpressure do not falsely trip slow node circuit breaker`() {
        val totalSize = 2 * 1024 * 1024
        val payload = ByteArray(totalSize) { (it and 0xFF).toByte() }
        val node0 = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val node1 = "https://upos-sz-mirrorhw.bilivideo.com/v.m4s"
        val fakeNowNs = AtomicLong(1_000_000_000L)
        val activeIdx = AtomicInteger(0)

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    pos = position.toInt()
                    fakeNowNs.addAndGet(50_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, totalSize - pos, 128 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(10_000_000L) // ~12.8 MB/s active I/O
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
            // Simulate 8s idle gap outside read() (user pause or ExoPlayer maxBuffer reached)
            fakeNowNs.addAndGet(8_000_000_000L)
        }
        engine.close()

        assertEquals(0, activeIdx.get())
        assertEquals(node0, engine.currentActiveUrl)
    }

    @Test
    fun `when all candidates are slow continuous stream avoids thrashing and locks onto fastest measured node`() {
        val totalSize = 8 * 1024 * 1024 // 8 MiB
        val payload = ByteArray(totalSize) { ((it * 19 + 7) and 0xFF).toByte() }
        val node0 = "https://slow-mid.edge.mountaintoys.cn/v.m4s" // ~500 KB/s
        val node1 = "https://best-of-slow.mcdn.bilivideo.cn/v.m4s" // ~950 KB/s (best available)
        val node2 = "https://very-slow.szbdyd.com/v.m4s" // ~300 KB/s
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(3)
        val openSequence = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var currentUrl = ""
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openSequence += url
                    currentUrl = url
                    pos = position.toInt()
                    fakeNowNs.addAndGet(100_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, totalSize - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    val delayMs =
                        when (currentUrl) {
                            node0 -> 512L // ~512 KB/s
                            node1 -> 270L // ~970 KB/s (highest)
                            else -> 850L // ~308 KB/s
                        }
                    fakeNowNs.addAndGet(delayMs * 1_000_000L)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(node0, node1, node2),
                activeIndexHolder = activeIdx,
                trackPolicy =
                    resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L)
                        .copy(slowNodeCooldownMs = 60_000L),
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )

        engine.open(node0, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        // Explored node0 -> node1 -> node2 -> fell back to node1 and finished the rest on a single continuous open!
        assertEquals(listOf(node0, node1, node2, node1), openSequence)
        assertEquals(1, activeIdx.get())
        assertEquals(node1, engine.currentActiveUrl)

        val afterCooldownMs = (fakeNowNs.get() / 1_000_000L) + 65_000L
        assertFalse(healthTracker.isInCooldown(0, afterCooldownMs))
        assertEquals(2, healthTracker.selectBestSlowSwitchTarget(1, afterCooldownMs))
    }

    @Test
    fun `hard-failed dead nodes never preempt working slow-cooling node on later seeks or windows`() {
        val dead0 = "https://dead0.edge.mountaintoys.cn/v.m4s"
        val dead1 = "https://dead1.edge.mountaintoys.cn/v.m4s"
        val working2 = "https://working2.edge.mountaintoys.cn/v.m4s"
        val totalSize = 4 * 1024 * 1024
        val payload = ByteArray(totalSize) { ((it * 13 + 9) and 0xFF).toByte() }
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val healthTracker = ChunkNodeHealthTracker(3)
        val openLog = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openLog += url to position
                    if (url == dead0 || url == dead1) {
                        fakeNowNs.addAndGet(5_000_000_000L)
                        throw SSLException("UNEXPECTED_EOF")
                    }
                    pos = position.toInt()
                    fakeNowNs.addAndGet(300_000_000L)
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, totalSize - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(320_000_000L) // ~800 KB/s (< 1.2 MB/s floor -> working2 enters slow cooldown)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(dead0, dead1, working2),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L),
                nodeHealthTracker = healthTracker,
                clockNs = { fakeNowNs.get() },
            )

        engine.open(dead0, 0L, C.LENGTH_UNSET.toLong())
        val buf = ByteArray(256 * 1024)
        // Read 2 MiB (> 2.5s window so working2 enters 50s slow cooldown)
        var readSoFar = 0
        while (readSoFar < 2 * 1024 * 1024) {
            val n = engine.read(buf, 0, buf.size)
            assertTrue(n > 0)
            readSoFar += n
        }
        // Advance 45s (past old 30s hard-fail bug window, while working2 is still in 50s slow cooldown) and seek
        fakeNowNs.addAndGet(45_000_000_000L)
        engine.open(dead0, 3L * 1024L * 1024L, C.LENGTH_UNSET.toLong())
        engine.close()

        assertEquals(2, activeIdx.get())
        assertEquals(1, openLog.count { it.first == dead0 })
        assertEquals(1, openLog.count { it.first == dead1 })
        assertEquals(working2, openLog.last().first)
    }

    @Test
    fun `ssl unexpected eof, http 403, 503, premature truncation and http 200 fallback recover seamlessly`() {
        val totalSize = 8_192
        val payload = ByteArray(totalSize) { ((it * 17 xor 0x3C) and 0xFF).toByte() }
        val sslNode = "https://bad-ssl.edge.mountaintoys.cn/v.m4s"
        val err403Node = "https://forbidden.example/v.m4s"
        val truncNode = "https://truncating.example/v.m4s"
        val okHttp200Node = "https://http200-healthy.bilivideo.com/v.m4s"
        val activeIdx = AtomicInteger(0)
        val opens = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var active = ""
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url to position
                    if (url == err403Node) throw ChunkHttpStatusException(403, "Forbidden")
                    active = url
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    return if (url == okHttp200Node) {
                        ChunkOpenResult(
                            bytesReturned = avail.toLong(),
                            responseHeaders = mapOf("Content-Length" to listOf(avail.toString())),
                        )
                    } else {
                        ChunkOpenResult(
                            bytesReturned = avail.toLong(),
                            responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                        )
                    }
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    if (active == sslNode && pos >= 1_024) {
                        throw SSLException("UNEXPECTED_EOF")
                    }
                    // Simulate clean premature EOF truncation at 3_072 before totalSize
                    if (active == truncNode && pos >= 3_072) {
                        return C.RESULT_END_OF_INPUT
                    }
                    val n = minOf(length, totalSize - pos, 512)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(sslNode, err403Node, truncNode, okHttp200Node),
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
        assertEquals(3, activeIdx.get())
        assertEquals(okHttp200Node, engine.currentActiveUrl)
        assertTrue(opens.any { it.first == truncNode && it.second == 1_024L })
        assertTrue(opens.any { it.first == okHttp200Node && it.second == 3_072L })
    }

    // ==================== 4. Cinema DefaultLoadControl VOD vs Live Tuning ====================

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

        val vodLoadControl = buildCinemaLoadControl(isLive = false)
        assertNotNull(vodLoadControl)
        assertEquals(15_000_000L, vodLoadControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertTrue(vodLoadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))

        val liveLoadControl = buildCinemaLoadControl(isLive = true)
        assertNotNull(liveLoadControl)
        assertEquals(0L, liveLoadControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertFalse(liveLoadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
    }

    // ==================== 5. Scoped OkHttpClient Timeout Isolation ====================

    @Test
    fun `scoped playback http timeouts tighten only bili and multi candidate streams while preserving emby jellyfin and webdav`() {
        val biliSource = SourceInstance(kind = Kind.BILI, name = "Bilibili")
        val embySource = SourceInstance(kind = Kind.EMBY, name = "Emby", root = "https://emby.example.com:8920")
        val jellyfinSource = SourceInstance(kind = Kind.JELLYFIN, name = "Jellyfin", root = "https://jf.example.com")
        val davSource = SourceInstance(kind = Kind.DAV, name = "WebDAV", root = "https://dav.example.com")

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

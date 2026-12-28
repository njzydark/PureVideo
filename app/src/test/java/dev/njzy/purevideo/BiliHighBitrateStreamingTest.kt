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
import dev.njzy.purevideo.core.source.bili.expandDomesticUposMirrors
import dev.njzy.purevideo.core.source.bili.extractRankedStreamUrls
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
import dev.njzy.purevideo.player.CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_DURATION_MS
import dev.njzy.purevideo.player.CINEMA_VOD_MAX_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_MAX_TARGET_BUFFER_BYTES
import dev.njzy.purevideo.player.CINEMA_VOD_MIN_BUFFER_MS
import dev.njzy.purevideo.player.CINEMA_VOD_MIN_TARGET_BUFFER_BYTES
import dev.njzy.purevideo.player.ChunkHttpStatusException
import dev.njzy.purevideo.player.ChunkNodeHealthTracker
import dev.njzy.purevideo.player.ChunkOpenResult
import dev.njzy.purevideo.player.ChunkStreamUpstream
import dev.njzy.purevideo.player.ChunkTrackKind
import dev.njzy.purevideo.player.DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.IDLE_RECONNECT_GAP_NS
import dev.njzy.purevideo.player.LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC
import dev.njzy.purevideo.player.ResilientChunkedStreamEngine
import dev.njzy.purevideo.player.SLOW_SWITCH_MIN_INTERVAL_MS
import dev.njzy.purevideo.player.buildCinemaLoadControl
import dev.njzy.purevideo.player.resolveChunkStreamTrackPolicy
import dev.njzy.purevideo.player.resolveCinemaBufferConfig
import java.io.ByteArrayOutputStream
import java.net.SocketException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLException
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

        val allTier5 =
            rankCdnUrls(
                baseUrl = mcdnBase,
                backupUrls = listOf(mountainEdge, genericXyOther, mountainSub),
            )
        assertEquals(listOf(mcdnBase, mountainEdge, genericXyOther, mountainSub), allTier5)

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

    @Test
    fun `bili cdn selector demotes yirujs pcdn, bare mirrorhw and mirrorhwo1 while keeping mirrorhwb in tier 1`() {
        val yirujsNode = "https://zz12.yirujs.com/upgcxcode/01/02/video.m4s?os=hwbv"
        val yirujsNode13 = "https://zz13.yirujs.com/upgcxcode/01/02/audio.m4s?os=hwbv"
        val yirujsApex = "https://yirujs.com/upgcxcode/01/02/video.m4s"
        val bareMirrorHw = "https://upos-sz-mirrorhw.bilivideo.com/upgcxcode/01/02/video.m4s?os=hwbv"
        val bareMirrorHwPort = "https://upos-sz-mirrorhw.bilivideo.com:443/upgcxcode/01/02/video.m4s?os=hwbv"
        val mirrorHwo1 = "https://upos-sz-mirrorhwo1.bilivideo.com/upgcxcode/01/02/audio.m4s?os=hwbv"
        val mirrorBd = "https://upos-sz-mirrorbd.bilivideo.com/upgcxcode/01/02/video.m4s?os=bdbv"
        val mirrorHwb = "https://upos-sz-mirrorhwb.bilivideo.com/upgcxcode/01/02/video.m4s?os=hwbv"

        assertEquals(-100, scoreCdnUrl(yirujsNode))
        assertEquals(-100, scoreCdnUrl(yirujsNode13))
        assertEquals(-100, scoreCdnUrl(yirujsApex))
        assertEquals(70, scoreCdnUrl(bareMirrorHw))
        assertEquals(70, scoreCdnUrl(bareMirrorHwPort))
        assertEquals(70, scoreCdnUrl(mirrorHwo1))
        assertEquals(70, scoreCdnUrl(mirrorBd))
        assertEquals(100, scoreCdnUrl(mirrorHwb))

        val ranked = rankCdnUrls(baseUrl = mirrorHwo1, backupUrls = listOf(yirujsNode13, bareMirrorHw, mirrorHwb, mirrorBd))
        assertEquals(listOf(mirrorHwb, mirrorHwo1, bareMirrorHw, mirrorBd, yirujsNode13), ranked)
    }

    @Test
    fun `expandDomesticUposMirrors interleaves tier 1 mirrors round-robin by cloud vendor and preserves safe guardrails`() {
        val pathAndQuery = "/upgcxcode/88/99/123456-1-100026.m4s?e=ig8eux%2B1&uipk=5&os=bdbv&oi=1001&trid=abc"

        // Case 0: Real BV1QqKn6FESP 3x Tencent COS list -> round-robin puts ALI (#1) and HWb (#2) immediately after #0 COS
        val cosPath = "/upgcxcode/12/34/bv1qq-4k120.m4s?e=sig&os=cosbv&oi=7"
        val cosO1 = "https://upos-sz-mirrorcoso1.bilivideo.com$cosPath"
        val cos = "https://upos-sz-mirrorcos.bilivideo.com$cosPath"
        val cosB = "https://upos-sz-mirrorcosb.bilivideo.com$cosPath"
        val expandedCos =
            extractRankedStreamUrls(
                JSONObject(
                    """{
                        "baseUrl": "$cosO1",
                        "backupUrl": ["$cos", "$cosB"]
                    }"""
                )
            )
        assertEquals(
            listOf(
                cosO1,
                "https://upos-sz-mirrorali.bilivideo.com$cosPath",
                "https://upos-sz-mirrorhwb.bilivideo.com$cosPath",
                cos,
                "https://upos-sz-mirroralib.bilivideo.com$cosPath",
                cosB,
                "https://upos-sz-estgoss.bilivideo.com$cosPath",
            ),
            expandedCos,
        )

        // Case 1: Single-vendor Baidu mirrorbd / mirrorbdb (with non-443 port) -> synthesized Tier-1 hosts round-robin (ALI -> COS -> HW -> ALI -> ALI) ahead of originals
        val mirrorBdPort = "http://upos-sz-mirrorbd.bilivideo.com:4483$pathAndQuery"
        val mirrorBdb = "https://upos-sz-mirrorbdb.bilivideo.com$pathAndQuery"
        val expandedBd =
            extractRankedStreamUrls(
                JSONObject(
                    """{
                        "baseUrl": "$mirrorBdPort",
                        "backupUrl": ["$mirrorBdPort", "$mirrorBdb"]
                    }"""
                )
            )
        assertEquals(
            listOf(
                "https://upos-sz-mirrorali.bilivideo.com$pathAndQuery",
                "https://upos-sz-mirrorcoso1.bilivideo.com$pathAndQuery",
                "https://upos-sz-mirrorhwb.bilivideo.com$pathAndQuery",
                "https://upos-sz-mirroralib.bilivideo.com$pathAndQuery",
                "https://upos-sz-estgoss.bilivideo.com$pathAndQuery",
                mirrorBdPort,
                mirrorBdb,
            ),
            expandedBd,
        )

        // Case 2: All Tier-2 mirrorhwo1 + bare mirrorhw (+ mcdn backup) -> round-robin synthesized Tier-1 leads, 302-prone HW nodes demoted to tail
        val hwPathQuery = "/upgcxcode/88/99/123456-1-30280.m4s?e=sig&os=hwbv&deadline=1770000000"
        val mirrorHwo1 = "https://upos-sz-mirrorhwo1.bilivideo.com$hwPathQuery"
        val bareHw = "https://upos-sz-mirrorhw.bilivideo.com$hwPathQuery"
        val mcdnBackup = "https://xy114x80x12x34xy.mcdn.bilivideo.cn:4483$hwPathQuery"
        val expandedBareHw = expandDomesticUposMirrors(rankCdnUrls(mirrorHwo1, listOf(bareHw, mcdnBackup)))
        assertEquals("https://upos-sz-mirrorali.bilivideo.com$hwPathQuery", expandedBareHw[0])
        assertEquals("https://upos-sz-mirrorcoso1.bilivideo.com$hwPathQuery", expandedBareHw[1])
        assertEquals("https://upos-sz-mirrorhwb.bilivideo.com$hwPathQuery", expandedBareHw[2])
        assertEquals("https://upos-sz-mirroralib.bilivideo.com$hwPathQuery", expandedBareHw[3])
        assertEquals("https://upos-sz-estgoss.bilivideo.com$hwPathQuery", expandedBareHw[4])
        assertEquals(listOf(mirrorHwo1, bareHw, mcdnBackup), expandedBareHw.drop(5))

        // Case 3: Existing mixed Tier-1 (estgcos + mirrorali) starts with #0's vendor (COS), interleaves ALI & HW without host duplication
        val cosPathQuery = "/upgcxcode/12/34/video.m4s?e=sig&os=estgcos&oi=9"
        val estgcos = "https://upos-sz-estgcos.bilivideo.com$cosPathQuery"
        val existingAli = "https://upos-sz-mirrorali.bilivideo.com$cosPathQuery"
        val tailBd = "https://upos-sz-mirrorbd.bilivideo.com$cosPathQuery"
        val expandedTier1 = expandDomesticUposMirrors(listOf(estgcos, existingAli, tailBd))
        assertEquals(
            listOf(
                estgcos,
                existingAli,
                "https://upos-sz-mirrorhwb.bilivideo.com$cosPathQuery",
                "https://upos-sz-mirrorcoso1.bilivideo.com$cosPathQuery",
                "https://upos-sz-mirroralib.bilivideo.com$cosPathQuery",
                "https://upos-sz-estgoss.bilivideo.com$cosPathQuery",
                tailBd,
            ),
            expandedTier1,
        )

        // Case 4: Audio track with [mirrorhwo1, mirrorhwb] promotes direct-206 mirrorhwb (#0) -> ALI (#1) -> COS (#2), pushing mirrorhwo1 to tail
        val mirrorHwb = "https://upos-sz-mirrorhwb.bilivideo.com$hwPathQuery"
        val expandedAudioHw = expandDomesticUposMirrors(rankCdnUrls(mirrorHwo1, listOf(mirrorHwb)))
        assertEquals(
            listOf(
                mirrorHwb,
                "https://upos-sz-mirrorali.bilivideo.com$hwPathQuery",
                "https://upos-sz-mirrorcoso1.bilivideo.com$hwPathQuery",
                "https://upos-sz-mirroralib.bilivideo.com$hwPathQuery",
                "https://upos-sz-estgoss.bilivideo.com$hwPathQuery",
                mirrorHwo1,
            ),
            expandedAudioHw,
        )

        // Case 5: Negative safety guardrails -> NEVER synthesize rewritten mirrors for os=mcdn, os=bcache, 302, overseas, Akamai, or non-/upgcxcode/
        val osMcdn = listOf("https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/a/b.m4s?e=1&os=mcdn&oi=2")
        val osBcache = listOf("https://upos-sz-mirrorbd.bilivideo.com/upgcxcode/a/b.m4s?e=1&os=bcache&oi=2")
        val upos302 = listOf("https://upos-sz-302mirrorcos.bilivideo.com/upgcxcode/a/b.m4s?e=1&os=cosbv")
        val overseasAli = listOf("https://upos-sz-mirroraliov.bilivideo.com/upgcxcode/a/b.m4s?e=1&os=aliv")
        val akamai = listOf("https://upos-hz-mirrorakam.akamaized.net/upgcxcode/a/b.m4s?e=1&os=akam")
        val nonUpgcx = listOf("https://upos-sz-mirrorbd.bilivideo.com/live-bvc/123/stream.m4s?os=bdbv")

        assertEquals(osMcdn, expandDomesticUposMirrors(osMcdn))
        assertEquals(osBcache, expandDomesticUposMirrors(osBcache))
        assertEquals(upos302, expandDomesticUposMirrors(upos302))
        assertEquals(overseasAli, expandDomesticUposMirrors(overseasAli))
        assertEquals(akamai, expandDomesticUposMirrors(akamai))
        assertEquals(nonUpgcx, expandDomesticUposMirrors(nonUpgcx))
    }

    // ==================== 2. Track Policy & Unbounded Continuous Stream ====================

    @Test
    fun `track policy defaults to unbounded continuous stream with 1_05x video slow thresholds and 6s window`() {
        val fourK13M = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 13_875_000L)
        assertEquals(ChunkTrackKind.VIDEO, fourK13M.trackKind)
        assertEquals(C.LENGTH_UNSET.toLong(), fourK13M.chunkSizeBytes)
        assertEquals(6_000L, fourK13M.slowNodeMinElapsedMs)
        assertEquals(1024L * 1024L, fourK13M.slowNodeMinBytesSampled)
        assertEquals(SLOW_SWITCH_MIN_INTERVAL_MS, fourK13M.slowSwitchMinIntervalMs)
        assertEquals((13_875_000L / 8L * 1.05).toLong(), fourK13M.slowNodeThresholdBytesPerSec)

        val fourK120Fps24M = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 24_560_000L)
        assertEquals((24_560_000L / 8L * 1.05).toLong(), fourK120Fps24M.slowNodeThresholdBytesPerSec) // 3,223,500 B/s

        val highBitrate20M = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L)
        assertEquals(2_625_000L, highBitrate20M.slowNodeThresholdBytesPerSec)

        val eightMbpsVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 8_000_000L)
        assertEquals(1_050_000L, eightMbpsVideo.slowNodeThresholdBytesPerSec)

        val lowBitrateVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 1_500_000L)
        assertEquals(LOW_BITRATE_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, lowBitrateVideo.slowNodeThresholdBytesPerSec)

        val sixMbpsVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 6_000_000L)
        assertEquals((6_000_000L / 8L * 1.05).toLong(), sixMbpsVideo.slowNodeThresholdBytesPerSec)

        val unknownVideo = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 0L)
        assertEquals(DEFAULT_VIDEO_SLOW_FLOOR_BYTES_PER_SEC, unknownVideo.slowNodeThresholdBytesPerSec)

        val standardAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 192_000L)
        assertEquals(ChunkTrackKind.AUDIO, standardAudio.trackKind)
        assertEquals(C.LENGTH_UNSET.toLong(), standardAudio.chunkSizeBytes)
        assertEquals(DEFAULT_AUDIO_SLOW_FLOOR_BYTES_PER_SEC, standardAudio.slowNodeThresholdBytesPerSec)

        val flacAudio = resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = 1_600_000L)
        assertEquals((1_600_000L / 8L * 0.75).toLong(), flacAudio.slowNodeThresholdBytesPerSec)
    }

    @Test
    fun `default engine opens a single unbounded continuous stream without forced range chunking and aborts on seek`() {
        val totalSize = 5 * 1024 * 1024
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

        // Open mid-stream and seek -> abort() cancels the in-flight call immediately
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

    // ==================== 3. Live-4K Regression Tests: TTFB Isolation, Ping-Pong & Tier Protection ====================

    @Test
    fun `high open ttfb never pollutes pure read throughput and healthy above-1_05x 4K stream stays locked on primary`() {
        val totalSize = 24 * 1024 * 1024 // 24 MiB (~14s of 13.88 Mbps 4K video)
        val payload = ByteArray(totalSize) { (it and 0xFF).toByte() }
        val upos0 = "https://upos-sz-mirrorcoso1.bilivideo.com/v.m4s"
        val upos1 = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val pcdn2 = "https://xy113x207x85x211xy.edge.mountaintoys.cn/v.m4s"
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val opens = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url
                    pos = position.toInt()
                    // Simulate severe 2,794 ms cold-TLS TTFB that previously caused fake 168 KB/s switch!
                    fakeNowNs.addAndGet(2_794_000_000L)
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
                    // 256 KiB in 130 ms -> ~2,016 KB/s (> 1,821 KB/s = 1.05x of 13.875 Mbps)
                    fakeNowNs.addAndGet(130_000_000L)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(upos0, upos1, pcdn2),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 13_875_000L),
                clockNs = { fakeNowNs.get() },
            )
        engine.open(upos0, 0L, C.LENGTH_UNSET.toLong())
        val buf = ByteArray(256 * 1024)
        var totalRead = 0
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            totalRead += n
        }
        engine.close()

        assertEquals(totalSize, totalRead)
        assertEquals("Healthy 4K stream with high open TTFB must never switch nodes", listOf(upos0), opens)
        assertEquals(0, activeIdx.get())
        assertEquals(upos0, engine.currentActiveUrl)
    }

    @Test
    fun `high-bitrate 24_56M stream running below 1_05x switches cross-vendor to faster upos mirror before buffer drains`() {
        val totalSize = 24 * 1024 * 1024 // 24 MiB
        val payload = ByteArray(totalSize) { ((it * 19 + 5) and 0xFF).toByte() }
        val slowCos = "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/1/2/v.m4s?os=cosbv"
        val fastAli = "https://upos-sz-mirrorali.bilivideo.com/upgcxcode/1/2/v.m4s?os=cosbv"
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val opens = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var cur = ""
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url to position
                    cur = url
                    pos = position.toInt()
                    fakeNowNs.addAndGet(50_000_000L)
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
                    // slowCos: 256 KiB in 93 ms -> ~2.82 MB/s (< 3.22 MB/s = 1.05x of 24.56 Mbps)
                    // fastAli: 256 KiB in 36 ms -> ~7.28 MB/s
                    fakeNowNs.addAndGet(if (cur == slowCos) 93_000_000L else 36_000_000L)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(slowCos, fastAli),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 24_560_000L),
                clockNs = { fakeNowNs.get() },
            )
        engine.open(slowCos, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(1, activeIdx.get())
        assertEquals(fastAli, engine.currentActiveUrl)
        assertEquals(2, opens.size)
        assertEquals(slowCos, opens[0].first)
        assertEquals(fastAli, opens[1].first)
        assertTrue("Switch must occur at exact offset after 6s window", opens[1].second in (15L * 1024 * 1024)..(18L * 1024 * 1024))
    }

    @Test
    fun `genuine slow 20M node switches cleanly after 6s active read and remembers healthy node across seeks`() {
        val totalSize = 6 * 1024 * 1024 // 6 MiB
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
                    fakeNowNs.addAndGet(if (url == slowUrl) 600_000_000L else 60_000_000L)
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
                    // Slow node: 256 KiB takes 750 ms (~349 KB/s << 1,875 KB/s threshold for 20 Mbps)
                    // 8 reads = 2 MiB (>= 1 MiB) in 6,000 ms (exact 6s pure read window!)
                    // Fast node: 256 KiB takes 20 ms (~13.1 MB/s)
                    fakeNowNs.addAndGet(if (currentUrl == slowUrl) 750_000_000L else 20_000_000L)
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
        val buf = ByteArray(256 * 1024)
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
        // Switched right after 6s pure read (8 * 256 KiB = 2 MiB)
        assertEquals(2, opened.size)
        assertEquals(Triple(fastUrl, 2L * 1024L * 1024L, C.LENGTH_UNSET.toLong()), opened[1])

        // Subsequent seek stays directly on healthy fastUrl
        opened.clear()
        engine.open(slowUrl, 3L * 1024L * 1024L, C.LENGTH_UNSET.toLong())
        assertEquals(fastUrl, opened.first().first)
        engine.close()
    }

    @Test
    fun `live official upos node above 400 KBps never proactively downgrades to tier 5 pcdn while stall or error falls back`() {
        val upos0 = "https://upos-sz-mirrorcoso1.bilivideo.com/v.m4s"
        val pcdn1 = "https://xy113x207x85x211xy.edge.mountaintoys.cn/v.m4s"
        val totalSize = 10 * 1024 * 1024
        val payload = ByteArray(totalSize) { (it and 0xFF).toByte() }

        // Case A: Live UPOS at ~900 KB/s (< 1,875 KB/s 20M threshold, but >= 400 KB/s live floor) -> MUST NOT jump to Tier-5 PCDN
        run {
            val fakeNowNs = AtomicLong(10_000_000_000L)
            val activeIdx = AtomicInteger(0)
            val opens = mutableListOf<String>()
            val upstream =
                object : ChunkStreamUpstream {
                    private var pos = 0
                    override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                        opens += url
                        pos = position.toInt()
                        fakeNowNs.addAndGet(100_000_000L)
                        return ChunkOpenResult((totalSize - pos).toLong(), mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")))
                    }
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                        val n = minOf(length, totalSize - pos, 256 * 1024)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        fakeNowNs.addAndGet(290_000_000L) // ~904 KB/s (>= 400 KB/s)
                        return n
                    }
                    override fun close() {}
                }
            val engine =
                ResilientChunkedStreamEngine(
                    upstream = upstream,
                    candidateUrls = listOf(upos0, pcdn1),
                    activeIndexHolder = activeIdx,
                    trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L),
                    clockNs = { fakeNowNs.get() },
                )
            engine.open(upos0, 0L, C.LENGTH_UNSET.toLong())
            val buf = ByteArray(256 * 1024)
            while (engine.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) {}
            engine.close()

            assertEquals("Live UPOS >= 400 KB/s must not proactively downgrade to Tier-5 edge.mountaintoys.cn", listOf(upos0), opens)
            assertEquals(0, activeIdx.get())
        }

        // Case B: Truly stalled UPOS at ~200 KB/s (< 400 KB/s) -> DOES fall back to Tier-5 PCDN after 6s window
        run {
            val fakeNowNs = AtomicLong(10_000_000_000L)
            val activeIdx = AtomicInteger(0)
            val opens = mutableListOf<String>()
            val upstream =
                object : ChunkStreamUpstream {
                    private var cur = ""
                    private var pos = 0
                    override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                        opens += url
                        cur = url
                        pos = position.toInt()
                        return ChunkOpenResult((totalSize - pos).toLong(), mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")))
                    }
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                        val n = minOf(length, totalSize - pos, 256 * 1024)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        // UPOS stalled at ~200 KB/s (< 400 KB/s), PCDN healthy at 5 MB/s
                        fakeNowNs.addAndGet(if (cur == upos0) 1_300_000_000L else 50_000_000L)
                        return n
                    }
                    override fun close() {}
                }
            val engine =
                ResilientChunkedStreamEngine(
                    upstream = upstream,
                    candidateUrls = listOf(upos0, pcdn1),
                    activeIndexHolder = activeIdx,
                    trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L),
                    clockNs = { fakeNowNs.get() },
                )
            engine.open(upos0, 0L, C.LENGTH_UNSET.toLong())
            val buf = ByteArray(256 * 1024)
            while (engine.read(buf, 0, buf.size) != C.RESULT_END_OF_INPUT) {}
            engine.close()

            assertEquals("Stalled UPOS < 400 KB/s must fall back to Tier-5 candidate", listOf(upos0, pcdn1), opens)
            assertEquals(1, activeIdx.get())
        }
    }

    @Test
    fun `all-cooling nodes respect 15s throttle and 1_25x speedup guard with zero ping-pong`() {
        val upos0 = "https://upos-sz-mirrorcoso1.bilivideo.com/v.m4s"
        val upos1 = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val totalSize = 36 * 1024 * 1024 // 36 MiB (~36s of ~1 MB/s reading)
        val payload = ByteArray(totalSize) { (it and 0xFF).toByte() }
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val openSequence = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var cur = ""
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openSequence += url
                    cur = url
                    pos = position.toInt()
                    fakeNowNs.addAndGet(150_000_000L)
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
                    // Two similar-speed cooling nodes below 20M threshold (1,875 KB/s):
                    // upos0 ≈ 1,050 KB/s, upos1 ≈ 1,000 KB/s (ratio 1.05x < 1.25x -> MUST NOT ping-pong!)
                    fakeNowNs.addAndGet(if (cur == upos0) 250_000_000L else 262_000_000L)
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(upos0, upos1),
                activeIndexHolder = activeIdx,
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 20_000_000L),
                clockNs = { fakeNowNs.get() },
            )
        engine.open(upos0, 0L, C.LENGTH_UNSET.toLong())
        val buf = ByteArray(256 * 1024)
        var readBytes = 0
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            readBytes += n
        }
        engine.close()

        assertEquals(totalSize, readBytes)
        // Only ONE exploratory switch (upos0 -> upos1), then zero ping-pong while upos0 is cooling!
        assertEquals(listOf(upos0, upos1), openSequence)

        // Direct tracker check: 15s global throttle + >= 1.25x speedup + not-just-exited guard
        val tracker = ChunkNodeHealthTracker(3)
        tracker.markSlowCooldown(0, nowMs = 10_000L, cooldownMs = 50_000L, measuredBps = 500_000L)
        tracker.recordSlowSwitch(fromIdx = 0, nowMs = 10_000L)
        // Within 15s -> throttled (null)
        assertNull(tracker.selectBestSlowSwitchTarget(currentIdx = 1, nowMs = 20_000L, measuredCurrentBps = 200_000L))
        // After 15s, all 3 in cooldown: node0 = 500k (just exited), node1 = 200k (cur), node2 = 900k (>= 1.25x & not just exited)
        tracker.markSlowCooldown(1, nowMs = 26_000L, cooldownMs = 50_000L, measuredBps = 200_000L)
        tracker.markSlowCooldown(2, nowMs = 26_000L, cooldownMs = 50_000L, measuredBps = 900_000L)
        assertEquals(2, tracker.selectBestSlowSwitchTarget(currentIdx = 1, nowMs = 26_000L, measuredCurrentBps = 200_000L))
        // If current node is 800k and node2 is 900k (1.125x < 1.25x) -> blocked (null)
        assertNull(tracker.selectBestSlowSwitchTarget(currentIdx = 1, nowMs = 26_000L, measuredCurrentBps = 800_000L))
    }

    @Test
    fun `consumer pause and full buffer backpressure do not falsely trip slow node circuit breaker`() {
        val totalSize = 4 * 1024 * 1024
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
                    val n = minOf(length, totalSize - pos, 256 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(20_000_000L) // ~13 MB/s active I/O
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
        val buf = ByteArray(256 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            fakeNowNs.addAndGet(8_000_000_000L) // 8s pause / buffer-full gap
        }
        engine.close()

        assertEquals(0, activeIdx.get())
        assertEquals(node0, engine.currentActiveUrl)
    }

    @Test
    fun `hard-failed dead nodes never preempt working slow-cooling node on later seeks or windows`() {
        val dead0 = "https://dead0.edge.mountaintoys.cn/v.m4s"
        val dead1 = "https://dead1.edge.mountaintoys.cn/v.m4s"
        val working2 = "https://working2.edge.mountaintoys.cn/v.m4s"
        val totalSize = 6 * 1024 * 1024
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
                    fakeNowNs.addAndGet(650_000_000L) // ~403 KB/s (< 700 KB/s floor -> working2 enters slow cooldown at 6s)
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
        var readSoFar = 0
        while (readSoFar < 3 * 1024 * 1024) {
            val n = engine.read(buf, 0, buf.size)
            assertTrue(n > 0)
            readSoFar += n
        }
        assertTrue(healthTracker.isInCooldown(2, fakeNowNs.get() / 1_000_000L))
        // Advance 45s while working2 is still in 50s slow cooldown and seek
        fakeNowNs.addAndGet(45_000_000_000L)
        engine.open(dead0, 4L * 1024L * 1024L, C.LENGTH_UNSET.toLong())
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
                    if (active == sslNode && pos >= 1_024) throw SSLException("UNEXPECTED_EOF")
                    if (active == truncNode && pos >= 3_072) return C.RESULT_END_OF_INPUT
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

    @Test
    fun `idle socket eof or socket exception after 4s gap reconnects in-place without blacklisting fast node`() {
        val totalSize = 6 * 1024
        val payload = ByteArray(totalSize) { ((it * 41 + 11) and 0xFF).toByte() }
        val fastUpos = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val backupNode = "https://upos-sz-mirrorhw.bilivideo.com/v.m4s"

        // Case A: Multi-URL idle >= 4s -> UPOS closes idle TCP (EOF) AND later SocketException -> stays on fastUpos, never blacklists, never touches backup
        run {
            val fakeNowNs = AtomicLong(10_000_000_000L)
            val activeIdx = AtomicInteger(0)
            val health = ChunkNodeHealthTracker(2)
            val opens = mutableListOf<Pair<String, Long>>()
            var dropMode = 0 // 0 -> drop with EOF at 2048; 1 -> drop with SocketException at 4096; 2 -> finish

            val upstream =
                object : ChunkStreamUpstream {
                    private var pos = 0

                    override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                        opens += url to position
                        pos = position.toInt()
                        fakeNowNs.addAndGet(40_000_000L)
                        return ChunkOpenResult(
                            bytesReturned = (totalSize - pos).toLong(),
                            responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                        )
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                        if (dropMode == 0 && pos == 2_048) {
                            dropMode = 1
                            return C.RESULT_END_OF_INPUT // Server closed idle TCP cleanly (EOF)
                        }
                        if (dropMode == 1 && pos == 4_096) {
                            dropMode = 2
                            throw SocketException("Connection reset by peer")
                        }
                        val n = minOf(length, totalSize - pos, 1_024)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        fakeNowNs.addAndGet(5_000_000L)
                        return n
                    }

                    override fun close() {}
                }

            val engine =
                ResilientChunkedStreamEngine(
                    upstream = upstream,
                    candidateUrls = listOf(fastUpos, backupNode),
                    activeIndexHolder = activeIdx,
                    nodeHealthTracker = health,
                    clockNs = { fakeNowNs.get() },
                )
            assertEquals(totalSize.toLong(), engine.open(fastUpos, 0L, C.LENGTH_UNSET.toLong()))

            val out = ByteArrayOutputStream()
            val buf = ByteArray(1_024)
            var bytesRead = 0
            while (true) {
                if (bytesRead == 2_048 || bytesRead == 4_096) {
                    // Simulate 25s full-buffer ExoPlayer idle pause (>= IDLE_RECONNECT_GAP_NS)
                    fakeNowNs.addAndGet(25_000_000_000L)
                }
                val n = engine.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
                bytesRead += n
            }
            engine.close()

            assertArrayEquals("Byte-exact payload across idle EOF + SocketException reconnects", payload, out.toByteArray())
            assertEquals(0, activeIdx.get())
            assertFalse("Healthy node must NOT be blacklisted on idle socket drop", health.isInCooldown(0, fakeNowNs.get() / 1_000_000L))
            assertEquals(listOf(fastUpos to 0L, fastUpos to 2_048L, fastUpos to 4_096L), opens)
        }

        // Case B: Single-URL (urls.size == 1) idle >= 4s -> EOF and SocketException reconnect seamlessly instead of premature end
        run {
            val fakeNowNs = AtomicLong(10_000_000_000L)
            val opens = mutableListOf<Long>()
            var droppedEof = false
            var droppedSock = false

            val upstream =
                object : ChunkStreamUpstream {
                    private var pos = 0

                    override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                        opens += position
                        pos = position.toInt()
                        return ChunkOpenResult(
                            bytesReturned = (totalSize - pos).toLong(),
                            responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                        )
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                        if (!droppedEof && pos == 2_048) {
                            droppedEof = true
                            return C.RESULT_END_OF_INPUT
                        }
                        if (!droppedSock && pos == 4_096) {
                            droppedSock = true
                            throw SocketException("Broken pipe")
                        }
                        val n = minOf(length, totalSize - pos, 1_024)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        fakeNowNs.addAndGet(5_000_000L)
                        return n
                    }

                    override fun close() {}
                }

            val engine =
                ResilientChunkedStreamEngine(
                    upstream = upstream,
                    candidateUrls = listOf(fastUpos),
                    clockNs = { fakeNowNs.get() },
                )
            engine.open(fastUpos, 0L, C.LENGTH_UNSET.toLong())
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1_024)
            var bytesRead = 0
            while (true) {
                if (bytesRead == 2_048 || bytesRead == 4_096) {
                    fakeNowNs.addAndGet(IDLE_RECONNECT_GAP_NS + 1_000_000_000L)
                }
                val n = engine.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
                bytesRead += n
            }
            engine.close()

            assertArrayEquals("Single-URL stream must recover from idle EOF & SocketException", payload, out.toByteArray())
            assertEquals(listOf(0L, 2_048L, 4_096L), opens)
        }

        // Case C: If idle-reconnected stream immediately fails again on the same read(), escalate to hard-failure failover
        run {
            val fakeNowNs = AtomicLong(10_000_000_000L)
            val activeIdx = AtomicInteger(0)
            val health = ChunkNodeHealthTracker(2)
            val opens = mutableListOf<Pair<String, Long>>()

            val upstream =
                object : ChunkStreamUpstream {
                    private var activeUrl = ""
                    private var pos = 0

                    override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                        opens += url to position
                        activeUrl = url
                        pos = position.toInt()
                        return ChunkOpenResult(
                            bytesReturned = (totalSize - pos).toLong(),
                            responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                        )
                    }

                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                        // fastUpos truly dies at offset 2048 even after idle reconnect
                        if (activeUrl == fastUpos && pos == 2_048) {
                            throw SocketException("Connection reset")
                        }
                        val n = minOf(length, totalSize - pos, 1_024)
                        System.arraycopy(payload, pos, buffer, offset, n)
                        pos += n
                        fakeNowNs.addAndGet(5_000_000L)
                        return n
                    }

                    override fun close() {}
                }

            val engine =
                ResilientChunkedStreamEngine(
                    upstream = upstream,
                    candidateUrls = listOf(fastUpos, backupNode),
                    activeIndexHolder = activeIdx,
                    nodeHealthTracker = health,
                    clockNs = { fakeNowNs.get() },
                )
            engine.open(fastUpos, 0L, C.LENGTH_UNSET.toLong())
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1_024)
            var bytesRead = 0
            while (true) {
                if (bytesRead == 2_048) fakeNowNs.addAndGet(10_000_000_000L)
                val n = engine.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
                bytesRead += n
            }
            engine.close()

            assertArrayEquals(payload, out.toByteArray())
            assertEquals(1, activeIdx.get())
            assertTrue("Node failing immediately after idle reconnect must be marked hard-failed", health.isInCooldown(0, fakeNowNs.get() / 1_000_000L))
            assertEquals(listOf(fastUpos to 0L, fastUpos to 2_048L, backupNode to 2_048L), opens)
        }
    }

    // ==================== 4. Cinema DefaultLoadControl Adaptive Heap & Bitrate Tuning ====================

    @Test
    fun `cinema buffer policy adapts targetBufferBytes to ART heap and trims backBuffer for tight heaps or 45M+ remux`() {
        val mib = 1024L * 1024L

        // 192 MiB standard ART heap -> 48 MiB targetBufferBytes (< 96 MiB -> 5s backBuffer, never OOM!)
        val heap192 = resolveCinemaBufferConfig(isLive = false, maxHeapBytes = 192L * mib, targetBitrateBps = 20_000_000L)
        assertEquals(25_000, heap192.minBufferMs)
        assertEquals(50_000, heap192.maxBufferMs)
        assertEquals(1_500, heap192.bufferForPlaybackMs)
        assertEquals(3_500, heap192.bufferForPlaybackAfterRebufferMs)
        assertEquals(48 * 1024 * 1024, heap192.targetBufferBytes)
        assertEquals(CINEMA_VOD_CONSERVATIVE_BACK_BUFFER_DURATION_MS, heap192.backBufferDurationMs)
        assertTrue(heap192.retainBackBufferFromKeyframe)
        assertFalse(heap192.prioritizeTimeOverSizeThresholds)

        // 576 MiB largeHeap (PICO Space OS) + normal 4K (20 Mbps) -> 144 MiB targetBufferBytes + 10s backBuffer
        val heap576Bili4K = resolveCinemaBufferConfig(isLive = false, maxHeapBytes = 576L * mib, targetBitrateBps = 20_000_000L)
        assertEquals(144 * 1024 * 1024, heap576Bili4K.targetBufferBytes)
        assertEquals(CINEMA_VOD_BACK_BUFFER_DURATION_MS, heap576Bili4K.backBufferDurationMs)
        assertEquals(CINEMA_VOD_MIN_BUFFER_MS, heap576Bili4K.minBufferMs)
        assertEquals(CINEMA_VOD_MAX_BUFFER_MS, heap576Bili4K.maxBufferMs)
        assertEquals(CINEMA_VOD_BUFFER_FOR_PLAYBACK_MS, heap576Bili4K.bufferForPlaybackMs)
        assertEquals(CINEMA_VOD_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS, heap576Bili4K.bufferForPlaybackAfterRebufferMs)

        // 576 MiB largeHeap + 60 Mbps 4K UHD Remux (>= 45 Mbps) -> 144 MiB targetBufferBytes + 5s conservative backBuffer
        val heap576Remux = resolveCinemaBufferConfig(isLive = false, maxHeapBytes = 576L * mib, targetBitrateBps = 60_000_000L)
        assertEquals(144 * 1024 * 1024, heap576Remux.targetBufferBytes)
        assertEquals(5_000, heap576Remux.backBufferDurationMs)

        // 1024 MiB large-RAM device -> capped at 144 MiB max ceiling; tiny 64 MiB heap -> floored at 32 MiB
        val heap1024 = resolveCinemaBufferConfig(isLive = false, maxHeapBytes = 1024L * mib, targetBitrateBps = 20_000_000L)
        assertEquals(CINEMA_VOD_MAX_TARGET_BUFFER_BYTES, heap1024.targetBufferBytes)
        assertEquals(10_000, heap1024.backBufferDurationMs)

        val heap64 = resolveCinemaBufferConfig(isLive = false, maxHeapBytes = 64L * mib, targetBitrateBps = 0L)
        assertEquals(CINEMA_VOD_MIN_TARGET_BUFFER_BYTES, heap64.targetBufferBytes)
        assertEquals(5_000, heap64.backBufferDurationMs)

        // Live profile stays low-latency with zero backBuffer regardless of heap/bitrate
        val live = resolveCinemaBufferConfig(isLive = true, maxHeapBytes = 576L * mib, targetBitrateBps = 20_000_000L)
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

        val vod4kControl = buildCinemaLoadControl(isLive = false, maxHeapBytes = 576L * mib, targetBitrateBps = 20_000_000L)
        assertNotNull(vod4kControl)
        assertEquals(10_000_000L, vod4kControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertTrue(vod4kControl.retainBackBufferFromKeyframe(PlayerId.UNSET))

        val remuxControl = buildCinemaLoadControl(isLive = false, maxHeapBytes = 576L * mib, targetBitrateBps = 60_000_000L)
        assertEquals(5_000_000L, remuxControl.getBackBufferDurationUs(PlayerId.UNSET))
        assertTrue(remuxControl.retainBackBufferFromKeyframe(PlayerId.UNSET))

        val liveLoadControl = buildCinemaLoadControl(isLive = true, maxHeapBytes = 576L * mib, targetBitrateBps = 20_000_000L)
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

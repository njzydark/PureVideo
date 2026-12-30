package dev.njzy.purevideo

import dev.njzy.purevideo.core.plugin.PluginFormatSpec
import dev.njzy.purevideo.core.plugin.PluginSabrSpec
import dev.njzy.purevideo.player.sabr.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

class SabrTransportTest {

    @Test
    fun umpVarInt_roundTripsAll1To5ByteRanges() {
        val values = listOf(0, 1, 127, 128, 16_383, 16_384, 2_097_151, 2_097_152, 268_435_455, 268_435_456, 1_000_000_000)
        for (v in values) {
            val out = ByteArrayOutputStream()
            UmpVarInt.write(out, v)
            val bytes = out.toByteArray()
            val decoded = UmpVarInt.read(bytes, 0, bytes.size)
            assertNotNull("Failed to decode $v", decoded)
            assertEquals("Mismatch for $v", v, decoded!!.first)
            assertEquals("Full buffer consumed for $v", bytes.size, decoded.second)
        }
    }

    @Test
    fun umpParser_reassemblesPartsSplitAcrossArbitraryByteChunks() {
        val p1 = byteArrayOf(1, 2, 3, 4, 5)
        val p2 = ByteArray(300) { (it % 251).toByte() }
        val stream =
            UmpWriter()
                .writePart(UmpPartId.MEDIA_HEADER, p1)
                .writePart(UmpPartId.MEDIA, p2)
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(7))
                .toByteArray()

        val received = mutableListOf<UmpPart>()
        val parser = UmpParser { received.add(it) }
        // Feed 1 byte at a time to stress every boundary condition
        for (i in stream.indices) {
            parser.feed(stream, i, 1)
        }
        assertEquals(3, received.size)
        assertEquals(UmpPartId.MEDIA_HEADER, received[0].type)
        assertArrayEquals(p1, received[0].data)
        assertEquals(UmpPartId.MEDIA, received[1].type)
        assertArrayEquals(p2, received[1].data)
        assertEquals(UmpPartId.MEDIA_END, received[2].type)
        assertArrayEquals(byteArrayOf(7), received[2].data)
    }

    @Test
    fun sabrProto_roundTripsMediaHeaderInitMetaPolicyRedirectContextAndError() {
        val fid = SabrFormatId(itag = 399, lastModified = 1710000000L, xtags = "lang=en")
        val mh =
            SabrMediaHeader(
                headerId = 4,
                videoId = "dQw4w9WgXcQ",
                itag = 399,
                lmt = 1710000000L,
                isInitializationSegment = false,
                segmentNum = 12,
                startMs = 60_000L,
                durationMs = 5_000L,
                formatId = fid,
                timeRange = SabrTimeRange(60_000L, 5_000L, 1000),
            )
        val decodedMh = SabrMediaHeader.decode(mh.encode())
        assertEquals(4, decodedMh.headerId)
        assertEquals(399, decodedMh.itag)
        assertEquals(12, decodedMh.segmentNum)
        assertEquals(60_000L, decodedMh.resolvedStartMs())
        assertEquals(5_000L, decodedMh.resolvedDurationMs())
        assertEquals(fid, decodedMh.resolvedFormatId())

        val initMeta =
            SabrFormatInitMetadata(
                videoId = "abc",
                formatId = fid,
                endTimeMs = 180_000L,
                endSegmentNum = 36L,
                mimeType = "video/mp4",
            )
        val decInit = SabrFormatInitMetadata.decode(initMeta.encode())
        assertEquals(180_000L, decInit.resolvedDurationMs())
        assertEquals(36L, decInit.endSegmentNum)

        val policy = SabrNextRequestPolicy(backoffTimeMs = 500, playbackCookie = byteArrayOf(9, 8, 7))
        val decPolicy = SabrNextRequestPolicy.decode(policy.encode())
        assertEquals(500, decPolicy.backoffTimeMs)
        assertArrayEquals(byteArrayOf(9, 8, 7), decPolicy.playbackCookie)

        val redir = SabrRedirect.decode(SabrRedirect("https://rr2.googlevideo.com/videoplayback").encode())
        assertEquals("https://rr2.googlevideo.com/videoplayback", redir.url)

        val err = SabrError.decode(SabrError("INVALID_REQUEST", 400).encode())
        assertEquals("INVALID_REQUEST", err.type)
        assertEquals(400, err.code)

        val ctxUpd = SabrContextUpdate.decode(SabrContextUpdate(type = 7, scope = 1, value = byteArrayOf(1, 2), sendByDefault = true).encode())
        assertEquals(7, ctxUpd.type)
        assertTrue(ctxUpd.sendByDefault)
        val sendPol = SabrContextSendingPolicy.decode(SabrContextSendingPolicy(startPolicy = listOf(7), stopPolicy = listOf(3), discardPolicy = listOf(9)).encode())
        assertEquals(listOf(7), sendPol.startPolicy)
        assertEquals(listOf(3), sendPol.stopPolicy)
        assertEquals(listOf(9), sendPol.discardPolicy)
    }

    @Test
    fun selectSabrTrackPair_supportsAv1Vp9AvcHdr4kAndAacOpus() {
        val videos =
            listOf(
                PluginFormatSpec(itag = 137, mimeType = "video/mp4", codecs = "avc1.640028", width = 1920, height = 1080, fps = 30, bitrate = 4_000_000L),
                PluginFormatSpec(itag = 315, mimeType = "video/webm", codecs = "vp09.02.51.10.01.09.16.09.00", width = 3840, height = 2160, fps = 60, bitrate = 18_000_000L, isHdr = true, hdrTag = "HDR10"),
                PluginFormatSpec(itag = 701, mimeType = "video/mp4", codecs = "av01.0.13M.10.0.110.09.16.09.0", width = 3840, height = 2160, fps = 60, bitrate = 16_000_000L, isHdr = true, hdrTag = "HDR10"),
            )
        val audios =
            listOf(
                PluginFormatSpec(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true),
                PluginFormatSpec(itag = 140, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true),
            )
        // Default prefers 4K HDR AV1 + AAC
        val auto = selectSabrTrackPair(videos, audios)
        assertEquals(701, auto.video?.itag)
        assertEquals(140, auto.audio?.itag)

        // Explicit VP9 HDR & Opus selection
        val explicitVp9Opus = selectSabrTrackPair(videos, audios, preferredVideoItag = 315, preferredAudioItag = 251)
        assertEquals(315, explicitVp9Opus.video?.itag)
        assertEquals(251, explicitVp9Opus.audio?.itag)

        // Explicit H.264/AVC selection
        val explicitAvc = selectSabrTrackPair(videos, audios, preferredVideoItag = 137)
        assertEquals(137, explicitAvc.video?.itag)
    }

    @Test
    fun sabrSession_handlesRedirectPolicyCookieContextUpdatesSegmentsAndSeek() {
        val vFmt = PluginFormatSpec(itag = 401, lastModified = 100L, mimeType = "video/mp4", codecs = "av01.0.12M.08", width = 3840, height = 2160, fps = 60, bitrate = 14_000_000L)
        val aFmt = PluginFormatSpec(itag = 140, lastModified = 200L, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=1",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(0x0A, 0x0B)),
                durationMs = 120_000L,
                videoFormats = listOf(vFmt),
                audioFormats = listOf(aFmt),
                selectedVideoItag = 401,
                selectedAudioItag = 140,
            )

        val seenUrls = mutableListOf<String>()
        val seenBodies = mutableListOf<ByteArray>()
        var callCount = 0

        val mockHttp =
            object : SabrHttpClient {
                override fun postAbr(
                    url: String,
                    body: ByteArray,
                    headers: Map<String, String>,
                    onStream: (InputStream) -> Unit,
                ) {
                    seenUrls.add(url)
                    seenBodies.add(body)
                    val payload =
                        when (callCount++) {
                            0 -> {
                                // First response: SABR_REDIRECT + context update + policy cookie
                                UmpWriter()
                                    .writePart(UmpPartId.SABR_REDIRECT, SabrRedirect("https://rr2.googlevideo.com/videoplayback?id=1").encode())
                                    .writePart(UmpPartId.NEXT_REQUEST_POLICY, SabrNextRequestPolicy(playbackCookie = byteArrayOf(42, 43)).encode())
                                    .writePart(UmpPartId.SABR_CONTEXT_UPDATE, SabrContextUpdate(type = 5, value = byteArrayOf(7, 8), sendByDefault = true).encode())
                                    .toByteArray()
                            }
                            1 -> {
                                // Second response (after following redirect): init + segment 1 for video
                                val vFid = SabrFormatId(401, 100L)
                                UmpWriter()
                                    .writePart(UmpPartId.FORMAT_INITIALIZATION_METADATA, SabrFormatInitMetadata("v1", vFid, endTimeMs = 180_000L, endSegmentNum = 2).encode())
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 401, lmt = 100L, isInitializationSegment = true, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x00, 0x00, 0x00, 0x18))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 2, itag = 401, lmt = 100L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(2, 0x11, 0x22, 0x33))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(2))
                                    .toByteArray()
                            }
                            else -> {
                                // Post-seek response at 60_000 ms
                                val vFid = SabrFormatId(401, 100L)
                                UmpWriter()
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 3, itag = 401, lmt = 100L, segmentNum = 2, startMs = 60_000L, durationMs = 5_000L, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(3, 0x44, 0x55))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(3))
                                    .writePart(UmpPartId.END_OF_TRACK, ByteArray(0))
                                    .toByteArray()
                            }
                        }
                    onStream(ByteArrayInputStream(payload))
                }
            }

        val session = SabrSession(spec, httpClient = mockHttp)
        val batch1 = session.fetchNextBatch()
        assertEquals(2, seenUrls.size)
        assertTrue(seenUrls[0].startsWith("https://rr1.googlevideo.com/"))
        assertTrue(seenUrls[1].startsWith("https://rr2.googlevideo.com/"))
        assertEquals(2, batch1.segments.size)
        assertTrue(batch1.segments[0].isInit)
        assertEquals(1, batch1.segments[1].segmentNumber)
        assertEquals(180_000L, session.durationMs)
        assertNotNull(session.cachedInitSegment(isVideo = true))

        // Seek to 60s preserves cached init segment and requests from 60s
        session.seekTo(60_000L)
        assertNotNull(session.cachedInitSegment(isVideo = true))
        val batch2 = session.fetchNextBatch()
        assertEquals(1, batch2.segments.size)
        assertEquals(60_000L, batch2.segments[0].startMs)
        assertTrue(batch2.reachedEndOfStream)
    }

    @Test
    fun sabrProto_encodesMediaCapabilitiesForAv1Vp9AvcAndAacOpus() {
        val av1Aac =
            buildSabrMediaCapabilities(
                videoWidth = 3840,
                videoHeight = 2160,
                videoFps = 60,
                videoBitrate = 20_000_000L,
                videoCodecs = "av01.0.13M.10.0.110.09.16.09.0",
                videoIsHdr = true,
                audioBitrate = 128_000L,
                audioCodecs = "mp4a.40.2",
            )
        assertNotNull(av1Aac)
        assertEquals(8, av1Aac!!.videoFormatCapabilities.single().videoCodec)
        assertTrue(av1Aac.videoFormatCapabilities.single().is10BitSupported)
        assertEquals(1, av1Aac.audioFormatCapabilities.single().audioCodec)
        assertEquals(3, av1Aac.hdrModeBitmask)

        val vp9Opus =
            buildSabrMediaCapabilities(
                videoWidth = 3840,
                videoHeight = 2160,
                videoFps = 60,
                videoBitrate = 18_000_000L,
                videoCodecs = "vp09.02.51.10",
                videoIsHdr = true,
                audioBitrate = 160_000L,
                audioCodecs = "opus",
            )
        assertEquals(4, vp9Opus!!.videoFormatCapabilities.single().videoCodec)
        assertEquals(3, vp9Opus.audioFormatCapabilities.single().audioCodec)

        val avc = resolveSabrVideoCodecId("avc1.640028")
        assertEquals(2, avc)

        val abrBytes =
            SabrClientAbrState(
                playerTimeMs = 120_000L,
                mediaCapabilities = av1Aac,
                visibility = 2,
                supportsChangeType = false,
            ).encode()
        val r = ProtoReader(abrBytes)
        var sawMediaCaps = false
        var sawVisibility = -1
        var sawPlayerTime = -1L
        while (r.hasMore()) {
            val tag = r.readTag()
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when (field) {
                28 -> sawPlayerTime = r.readInt64()
                34 -> sawVisibility = r.readInt32()
                38 -> {
                    assertTrue(r.readBytes().isNotEmpty())
                    sawMediaCaps = true
                }
                else -> r.skipField(wire)
            }
        }
        assertTrue("Expected media_capabilities (field 38) in ClientAbrState", sawMediaCaps)
        assertEquals(2, sawVisibility)
        assertEquals(120_000L, sawPlayerTime)
    }

    @Test
    fun sabrSession_initializationFormatIdsEmptyOnReq0AndPopulatedAfterInitMetadata() {
        val vFmt = PluginFormatSpec(itag = 401, lastModified = 100L, mimeType = "video/mp4", codecs = "av01.0.12M.08", width = 3840, height = 2160, fps = 60, bitrate = 14_000_000L)
        val aFmt = PluginFormatSpec(itag = 140, lastModified = 200L, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=init",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(1, 2)),
                videoFormats = listOf(vFmt),
                audioFormats = listOf(aFmt),
                selectedVideoItag = 401,
                selectedAudioItag = 140,
            )

        fun extractField2Itags(reqBytes: ByteArray): List<Int> {
            val r = ProtoReader(reqBytes)
            val itags = mutableListOf<Int>()
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                if (field == 2 && wire == 2) {
                    itags.add(SabrFormatId.decode(r.readBytes()).itag)
                } else {
                    r.skipField(wire)
                }
            }
            return itags
        }

        val capturedInitItags = mutableListOf<List<Int>>()
        val mockHttp =
            object : SabrHttpClient {
                override fun postAbr(
                    url: String,
                    body: ByteArray,
                    headers: Map<String, String>,
                    onStream: (InputStream) -> Unit,
                ) {
                    capturedInitItags.add(extractField2Itags(body))
                    val vFid = SabrFormatId(401, 100L)
                    val aFid = SabrFormatId(140, 200L)
                    val payload =
                        UmpWriter()
                            .writePart(UmpPartId.FORMAT_INITIALIZATION_METADATA, SabrFormatInitMetadata("v1", vFid, endTimeMs = 300_000L, endSegmentNum = 60).encode())
                            .writePart(UmpPartId.FORMAT_INITIALIZATION_METADATA, SabrFormatInitMetadata("v1", aFid, endTimeMs = 300_000L, endSegmentNum = 30).encode())
                            .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 401, lmt = 100L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                            .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x0A, 0x0B))
                            .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                            .toByteArray()
                    onStream(ByteArrayInputStream(payload))
                }
            }

        val session = SabrSession(spec, httpClient = mockHttp)
        session.fetchNextBatch()
        session.fetchNextBatch()

        assertEquals(2, capturedInitItags.size)
        assertTrue("Request 0 initializationFormatIds must be empty", capturedInitItags[0].isEmpty())
        assertEquals(listOf(401, 140), capturedInitItags[1])
    }

    @Test
    fun sabrSession_handlesUint8HeaderIdsAbove127PoTokenRefreshAndLongSeeks() {
        val vFmt = PluginFormatSpec(itag = 299, lastModified = 55L, mimeType = "video/mp4", codecs = "avc1.64002a", width = 1920, height = 1080, fps = 60, bitrate = 6_000_000L)
        val aFmt = PluginFormatSpec(itag = 140, lastModified = 66L, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=long",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(0x01)),
                poToken = Base64.getUrlEncoder().encodeToString("initial-pot-token-bytes".toByteArray()),
                durationMs = 300_000L,
                videoFormats = listOf(vFmt),
                audioFormats = listOf(aFmt),
                selectedVideoItag = 299,
                selectedAudioItag = 140,
            )

        val refreshCalls = mutableListOf<Boolean>()
        var reqCount = 0
        val mockHttp =
            object : SabrHttpClient {
                override fun postAbr(
                    url: String,
                    body: ByteArray,
                    headers: Map<String, String>,
                    onStream: (InputStream) -> Unit,
                ) {
                    val vFid = SabrFormatId(299, 55L)
                    val payload =
                        when (reqCount++) {
                            0 -> {
                                // Handshake hop 0: SPS status=2 (attestation pending) + context update
                                val sps = ProtoWriter().apply { writeInt32(1, 2); writeInt32(2, 3) }.toByteArray()
                                UmpWriter()
                                    .writePart(UmpPartId.STREAM_PROTECTION_STATUS, sps)
                                    .writePart(UmpPartId.SABR_CONTEXT_UPDATE, SabrContextUpdate(type = 5, value = byteArrayOf(9, 9), sendByDefault = true).encode())
                                    .toByteArray()
                            }
                            1 -> {
                                // Handshake hop 1 after PoToken refresh: headerId = 200 (0xC8 >= 128!)
                                val spsOk = ProtoWriter().apply { writeInt32(1, 1) }.toByteArray()
                                UmpWriter()
                                    .writePart(UmpPartId.STREAM_PROTECTION_STATUS, spsOk)
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 200, itag = 299, lmt = 55L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(200.toByte(), 0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(200.toByte()))
                                    .toByteArray()
                            }
                            2 -> {
                                // Seek past 02:00 (120_000 ms)
                                UmpWriter()
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 201, itag = 299, lmt = 55L, segmentNum = 25, startMs = 120_000L, durationMs = 5_000L, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(201.toByte(), 0x12, 0x34))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(201.toByte()))
                                    .toByteArray()
                            }
                            else -> {
                                // Seek past 03:30 (210_000 ms)
                                UmpWriter()
                                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 202, itag = 299, lmt = 55L, segmentNum = 43, startMs = 210_000L, durationMs = 5_000L, formatId = vFid).encode())
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(202.toByte(), 0x56, 0x78))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(202.toByte()))
                                    .toByteArray()
                            }
                        }
                    onStream(ByteArrayInputStream(payload))
                }
            }

        val session =
            SabrSession(
                initialSpec = spec,
                httpClient = mockHttp,
                onRefreshPoToken = { force ->
                    refreshCalls.add(force)
                    Base64.getUrlEncoder().encodeToString("refreshed-pot-token-12345".toByteArray())
                },
            )

        val b1 = session.fetchNextBatch()
        assertEquals(listOf(false), refreshCalls)
        assertEquals(1, b1.segments.size)
        assertArrayEquals(byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte()), b1.segments[0].data)

        session.seekTo(120_000L)
        val b2 = session.fetchNextBatch()
        assertEquals(120_000L, b2.segments.single().startMs)
        assertEquals(25, b2.segments.single().segmentNumber)

        session.seekTo(210_000L)
        val b3 = session.fetchNextBatch()
        assertEquals(210_000L, b3.segments.single().startMs)
        assertEquals(43, b3.segments.single().segmentNumber)
    }

    @Test
    fun stripWebmLiveChunkToCluster_removesRepeatedEbmlSegmentHeaders() {
        val ebmlAndSegment =
            byteArrayOf(
                0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x86.toByte(),
                0x18, 0x53, 0x80.toByte(), 0x67, 0x01, 0xFF.toByte(),
            )
        val clusterPayload = byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75, 0x01, 0x02, 0x03)
        val liveChunk = ebmlAndSegment + clusterPayload

        assertTrue(startsWithWebmSegmentOrEbml(liveChunk))
        assertArrayEquals(clusterPayload, stripWebmLiveChunkToCluster(liveChunk))

        // Standard VOD cluster passes through untouched
        assertFalse(startsWithWebmSegmentOrEbml(clusterPayload))
        assertArrayEquals(clusterPayload, stripWebmLiveChunkToCluster(clusterPayload))
    }

    @Test
    fun sabrSession_liveHandshakePopulatesInitFormatIdsFollowsSabrSeekAndDoesNotPrematurelyEnd() {
        val vFmt = PluginFormatSpec(itag = 315, lastModified = 0L, mimeType = "video/webm", codecs = "vp9", width = 3840, height = 2160, fps = 60, bitrate = 18_000_000L)
        val aFmt = PluginFormatSpec(itag = 140, lastModified = 0L, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val serverVFid = SabrFormatId(itag = 315, lastModified = 1798541000L)
        val serverAFid = SabrFormatId(itag = 140, lastModified = 1798541000L)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=live315",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(7, 8)),
                videoFormats = listOf(vFmt),
                audioFormats = listOf(aFmt),
                selectedVideoItag = 315,
                selectedAudioItag = 140,
                isLive = true,
            )

        fun extractField2FormatIds(reqBytes: ByteArray): List<SabrFormatId> {
            val r = ProtoReader(reqBytes)
            val ids = mutableListOf<SabrFormatId>()
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                if (field == 2 && wire == 2) {
                    ids.add(SabrFormatId.decode(r.readBytes()))
                } else {
                    r.skipField(wire)
                }
            }
            return ids
        }

        val seenInitIds = mutableListOf<List<SabrFormatId>>()
        var callCount = 0
        val mockHttp =
            object : SabrHttpClient {
                override fun postAbr(
                    url: String,
                    body: ByteArray,
                    headers: Map<String, String>,
                    onStream: (InputStream) -> Unit,
                ) {
                    seenInitIds.add(extractField2FormatIds(body))
                    val payload =
                        when (callCount++) {
                            0 ->
                                UmpWriter()
                                    .writePart(
                                        UmpPartId.FORMAT_INITIALIZATION_METADATA,
                                        SabrFormatInitMetadata(videoId = "live315", formatId = serverVFid, endTimeMs = 637_622_671L, endSegmentNum = 127_525L).encode(),
                                    )
                                    .writePart(
                                        UmpPartId.FORMAT_INITIALIZATION_METADATA,
                                        SabrFormatInitMetadata(videoId = "live315", formatId = serverAFid, endTimeMs = 637_622_671L, endSegmentNum = 127_525L).encode(),
                                    )
                                    .writePart(
                                        UmpPartId.SABR_SEEK,
                                        ProtoWriter().apply {
                                            writeInt64(1, 637_622_671L)
                                            writeInt32(2, 1000)
                                        }.toByteArray(),
                                    )
                                    .writePart(
                                        UmpPartId.NEXT_REQUEST_POLICY,
                                        SabrNextRequestPolicy(playbackCookie = byteArrayOf(1, 2, 3)).encode(),
                                    )
                                    .toByteArray()
                            else ->
                                UmpWriter()
                                    .writePart(
                                        UmpPartId.MEDIA_HEADER,
                                        SabrMediaHeader(headerId = 10, itag = 315, lmt = 1798541000L, segmentNum = 127_525, startMs = 637_622_671L, durationMs = 5_000L, formatId = serverVFid).encode(),
                                    )
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(10, 0x1F, 0x43, 0xB6.toByte(), 0x75))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(10))
                                    .writePart(
                                        UmpPartId.MEDIA_HEADER,
                                        SabrMediaHeader(headerId = 11, itag = 140, lmt = 1798541000L, segmentNum = 127_525, startMs = 637_622_671L, durationMs = 5_000L, formatId = serverAFid).encode(),
                                    )
                                    .writePart(UmpPartId.MEDIA, byteArrayOf(11, 0x6D, 0x6F, 0x6F, 0x66))
                                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(11))
                                    .toByteArray()
                        }
                    onStream(ByteArrayInputStream(payload))
                }
            }

        val session = SabrSession(spec, httpClient = mockHttp)
        val batch = session.fetchNextBatch()
        assertEquals("Live rn=0 SABR_SEEK + FORMAT_INIT should immediately follow up with rn=1", 2, callCount)
        assertTrue("rn=0 must send empty initialization_format_ids", seenInitIds[0].isEmpty())
        assertEquals(listOf(serverVFid, serverAFid), seenInitIds[1])
        assertEquals(2, batch.segments.size)
        assertFalse("Live stream must NOT end at initial head segment number", batch.reachedEndOfStream)
        assertEquals(0L, session.durationMs)
    }

    @Test
    fun umpParser_streamsMultiMegabyteMediaChunksLinearlyAndSabrDeduplicatesStreamingSegments() {
        // 1. Verify O(N) streaming onMediaChunk handles a 2 MiB MEDIA part fed in 4 KiB slices cleanly
        val payloadSize = 2 * 1024 * 1024
        val raw = ByteArray(payloadSize + 1)
        raw[0] = 7 // headerId = 7
        for (i in 1 until raw.size) raw[i] = (i and 0xFF).toByte()
        val encoded = UmpWriter().writePart(UmpPartId.MEDIA, raw).toByteArray()

        val received = java.io.ByteArrayOutputStream(payloadSize)
        var chunkCallbacks = 0
        val parser =
            UmpParser(
                onPart = { error("MEDIA part should stream via onMediaChunk without allocating UmpPart") },
                onMediaChunk = { headerId, data, offset, length ->
                    assertEquals(7, headerId)
                    received.write(data, offset, length)
                    chunkCallbacks++
                },
            )
        var pos = 0
        while (pos < encoded.size) {
            val step = minOf(4096, encoded.size - pos)
            parser.feed(encoded, pos, step)
            pos += step
        }
        assertTrue("Expected incremental chunk callbacks", chunkCallbacks > 400)
        assertEquals(payloadSize, received.size())
        val out = received.toByteArray()
        assertEquals(raw[1], out[0])
        assertEquals(raw[raw.size - 1], out[out.size - 1])

        // 2. Verify SabrSession delivers segments incrementally via onSegmentReady and skips duplicate segment numbers
        val vFmt = PluginFormatSpec(itag = 337, lastModified = 10L, mimeType = "video/webm", codecs = "vp9.2", width = 3840, height = 2160, fps = 30, bitrate = 24_000_000L, isHdr = true, hdrTag = "HLG")
        val aFmt = PluginFormatSpec(itag = 251, lastModified = 10L, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true)
        val vFid = SabrFormatId(337, 10L)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=stream",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(1)),
                videoFormats = listOf(vFmt),
                audioFormats = listOf(aFmt),
                selectedVideoItag = 337,
                selectedAudioItag = 251,
            )
        val wire =
            UmpWriter()
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 337, lmt = 10L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid, segmentLengthBytes = 4L).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x1F, 0x43, 0xB6.toByte(), 0x75))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                // Duplicate segment #1 re-sent by server must be ignored
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 2, itag = 337, lmt = 10L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid, segmentLengthBytes = 4L).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(2, 0x1F, 0x43, 0xB6.toByte(), 0x75))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(2))
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 3, itag = 337, lmt = 10L, segmentNum = 2, startMs = 5_000L, durationMs = 5_000L, formatId = vFid, segmentLengthBytes = 4L).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(3, 0x1F, 0x43, 0xB6.toByte(), 0x76))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(3))
                .toByteArray()

        val streamedSegNums = mutableListOf<Int>()
        val session =
            SabrSession(
                initialSpec = spec,
                httpClient =
                    object : SabrHttpClient {
                        override fun postAbr(url: String, body: ByteArray, headers: Map<String, String>, onStream: (InputStream) -> Unit) {
                            onStream(ByteArrayInputStream(wire))
                        }
                    },
            )
        val batch = session.fetchNextBatch { seg -> streamedSegNums.add(seg.segmentNumber) }
        assertEquals(listOf(1, 2), streamedSegNums)
        assertEquals(2, batch.deliveredSegmentCount)
        assertTrue("Streamed segments should not be duplicated in batch.segments list", batch.segments.isEmpty())

        // 3. Verify ChunkedSegmentBuffer produces exact fixed-size slabs without doubling copies
        val chunked = ChunkedSegmentBuffer(slabSize = 1024)
        val probe = ByteArray(2500) { (it * 7 and 0xFF).toByte() }
        chunked.write(probe, 0, 700)
        chunked.write(probe, 700, 1100)
        chunked.write(probe, 1800, 700)
        assertEquals(2500, chunked.totalBytes)
        val slabs = chunked.toTrimmedChunks()
        assertEquals(listOf(1024, 1024, 452), slabs.map { it.size })
        assertArrayEquals(probe, chunked.toContiguousByteArray())
    }

    @Test
    fun selectSabrTrackPair_prefersHardwareVp9OverSoftwareAv1OnXr2Profile() {
        val av1Hdr = PluginFormatSpec(itag = 701, mimeType = "video/mp4", codecs = "av01.0.12M.10.0.110.09.18.09.0", width = 3840, height = 2160, fps = 30, bitrate = 28_702_196L, isHdr = true, hdrTag = "HLG")
        val vp9Hdr = PluginFormatSpec(itag = 337, mimeType = "video/webm", codecs = "vp9.2", width = 3840, height = 2160, fps = 30, bitrate = 24_461_269L, isHdr = true, hdrTag = "HLG")
        val opus = PluginFormatSpec(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true)

        val noHwAv1 = dev.njzy.purevideo.core.plugin.DeviceHardwareCodecCaps(av1 = false, av1TenBit = false, vp9 = true, vp9TenBit = true, hevc = true, hevcTenBit = true, avc = true)
        val pickedB3110 = selectSabrTrackPair(listOf(av1Hdr, vp9Hdr), listOf(opus), hardwareCodecs = noHwAv1)
        assertEquals(337, pickedB3110.video!!.itag)

        val withHwAv1 = dev.njzy.purevideo.core.plugin.DeviceHardwareCodecCaps(av1 = true, av1TenBit = true, vp9 = true, vp9TenBit = true, hevc = true, hevcTenBit = true, avc = true)
        val pickedHwAv1 = selectSabrTrackPair(listOf(av1Hdr, vp9Hdr), listOf(opus), hardwareCodecs = withHwAv1)
        assertEquals(701, pickedHwAv1.video!!.itag)
    }

    @Test
    fun sabrStreamingSink_pipesChunksIncrementallyDeduplicatesAbortsAndDedupesTimeline() {
        // 1. Timeline publish dedup prevents refreshSourceInfo storms on steady-state rn=1..N
        assertTrue(shouldPublishSabrTimeline(hasPublished = false, lastDurationUs = Long.MIN_VALUE, newDurationUs = 1_521_000_000L))
        assertFalse(shouldPublishSabrTimeline(hasPublished = true, lastDurationUs = 1_521_000_000L, newDurationUs = 1_521_000_000L))
        assertTrue(shouldPublishSabrTimeline(hasPublished = true, lastDurationUs = -9223372036854775807L, newDurationUs = 1_521_000_000L))

        // 2. Pooled StreamingChunkPipe transfers multi-chunk data and signals DrainBarrier accurately
        val pool = ByteSlabPool(slabSize = 1024, maxSlabs = 8)
        val pipe = StreamingChunkPipe(pool, capacity = 8)
        val payload = ByteArray(10_000) { (it * 13 and 0xFF).toByte() }
        val readOut = ByteArrayOutputStream(payload.size)
        val readerThread =
            Thread {
                val buf = ByteArray(333)
                while (true) {
                    val n = pipe.read(buf, 0, buf.size)
                    if (n < 0) break
                    readOut.write(buf, 0, n)
                }
            }.apply { start() }
        assertTrue(pipe.write(payload, 0, 4_500))
        assertTrue(pipe.write(payload, 4_500, 5_500))
        assertTrue("DrainBarrier must complete once reader consumes segment", pipe.drain(2_000L))
        pipe.finishEof()
        readerThread.join(2_000L)
        assertArrayEquals(payload, readOut.toByteArray())

        // 3. SabrSession routes media chunks directly through SabrStreamingSink, skips duplicates,
        //    and invokes onSegmentAborted when an HTTP stream terminates mid-segment before MEDIA_END.
        val vFmt = PluginFormatSpec(itag = 337, lastModified = 20L, mimeType = "video/webm", codecs = "vp9.2", width = 3840, height = 2160, fps = 30, bitrate = 24_000_000L, isHdr = true, hdrTag = "HLG")
        val vFid = SabrFormatId(337, 20L)
        val spec =
            PluginSabrSpec(
                serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=sink",
                videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(1)),
                videoFormats = listOf(vFmt),
                selectedVideoItag = 337,
            )
        var call = 0
        val wire1 =
            UmpWriter()
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 337, lmt = 20L, isInitializationSegment = true, formatId = vFid).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 2, itag = 337, lmt = 20L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(2, 0x1F, 0x43, 0xB6.toByte(), 0x75))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(2))
                // Duplicate segment #1 must be ignored without invoking onSegmentStart/Chunk
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 3, itag = 337, lmt = 20L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(3, 0x99.toByte()))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(3))
                .toByteArray()
        val wire2Truncated =
            UmpWriter()
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 4, itag = 337, lmt = 20L, segmentNum = 2, startMs = 5_000L, durationMs = 5_000L, formatId = vFid).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(4, 0xAA.toByte(), 0xBB.toByte()))
                // Intentionally missing MEDIA_END to simulate mid-segment network drop
                .toByteArray()

        val startedSegs = mutableListOf<Int>()
        val completedSegs = mutableListOf<Int>()
        val abortedFids = mutableListOf<Int>()
        val streamedPayload = ByteArrayOutputStream()
        val initSegs = mutableListOf<ByteArray>()

        val sink =
            object : SabrStreamingSink {
                override fun onSegmentStart(formatId: SabrFormatId, segmentNumber: Int, startMs: Long, durationMs: Long, cachedInitSegment: ByteArray?): Boolean {
                    startedSegs.add(segmentNumber)
                    return true
                }

                override fun onSegmentChunk(formatId: SabrFormatId, data: ByteArray, offset: Int, length: Int) {
                    streamedPayload.write(data, offset, length)
                }

                override fun onSegmentComplete(formatId: SabrFormatId, segmentNumber: Int) {
                    completedSegs.add(segmentNumber)
                }

                override fun onSegmentAborted(formatId: SabrFormatId, cachedInitSegment: ByteArray?) {
                    abortedFids.add(formatId.itag)
                }
            }

        val session =
            SabrSession(
                initialSpec = spec,
                httpClient =
                    object : SabrHttpClient {
                        override fun postAbr(url: String, body: ByteArray, headers: Map<String, String>, onStream: (InputStream) -> Unit) {
                            onStream(ByteArrayInputStream(if (call++ == 0) wire1 else wire2Truncated))
                        }
                    },
            )
        val b1 = session.fetchNextBatch(onSegmentReady = { if (it.isInit) initSegs.add(it.data) }, streamingSink = sink)
        assertEquals(2, b1.deliveredSegmentCount)
        assertEquals(1, initSegs.size)
        assertEquals(listOf(1), startedSegs)
        assertEquals(listOf(1), completedSegs)
        assertArrayEquals(byteArrayOf(0x1F, 0x43, 0xB6.toByte(), 0x75), streamedPayload.toByteArray())
        assertTrue(abortedFids.isEmpty())

        val b2 = session.fetchNextBatch(onSegmentReady = {}, streamingSink = sink)
        assertEquals(0, b2.deliveredSegmentCount)
        assertEquals(listOf(1, 2), startedSegs)
        assertEquals(listOf(1), completedSegs)
        assertEquals(listOf(337), abortedFids)
    }

    @Test
    fun sabrFormatEnrichmentInjectsMissingFpsAndDecoderDiagnosticsFormatCleanly() {
        val videoSpec =
            PluginFormatSpec(
                itag = 337,
                mimeType = "video/webm",
                codecs = "vp09.02.51.10",
                width = 3840,
                height = 2160,
                fps = 60,
                bitrate = 25_000_000L,
                isHdr = true,
                hdrTag = "HLG",
            )
        // FragmentedMp4Extractor / MatroskaExtractor frequently emits frameRate = NO_VALUE (-1f)
        val rawNoFps =
            androidx.media3.common.Format.Builder()
                .setSampleMimeType("video/x-vnd.on2.vp9")
                .setWidth(3840)
                .setHeight(2160)
                .build()
        val enriched = enrichSabrExtractedFormat(rawNoFps, videoSpec, isVideo = true)
        assertEquals(60f, enriched.frameRate, 0.01f)
        assertEquals("vp09.02.51.10", enriched.codecs)
        assertEquals(25_000_000, enriched.averageBitrate)

        // Existing valid extractor fps (e.g. 59.94) must be preserved verbatim
        val rawWithFps =
            androidx.media3.common.Format.Builder()
                .setSampleMimeType("video/x-vnd.on2.vp9")
                .setWidth(3840)
                .setHeight(2160)
                .setFrameRate(59.94f)
                .setCodecs("vp09.02.51.10")
                .setAverageBitrate(24_000_000)
                .build()
        val preserved = enrichSabrExtractedFormat(rawWithFps, videoSpec, isVideo = true)
        assertEquals(59.94f, preserved.frameRate, 0.001f)

        // Audio tracks never receive a synthetic video frameRate
        val audioSpec = PluginFormatSpec(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true)
        val rawAudio = androidx.media3.common.Format.Builder().setSampleMimeType("audio/opus").build()
        val enrichedAudio = enrichSabrExtractedFormat(rawAudio, audioSpec, isVideo = false)
        assertEquals(androidx.media3.common.Format.NO_VALUE.toFloat(), enrichedAudio.frameRate, 0.01f)
        assertEquals("opus", enrichedAudio.codecs)

        // Diagnostic formatters for Right Wing 诊断 tab
        assertEquals("硬解", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("c2.qti.vp9.decoder"))
        assertEquals("软解", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("c2.android.av1-dav1d.decoder"))
        assertEquals(
            "c2.qti.vp9.decoder · 硬解",
            dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("c2.qti.vp9.decoder", true),
        )
        assertEquals(
            "c2.android.av1-dav1d.decoder · 软解",
            dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("c2.android.av1-dav1d.decoder", false),
        )
        assertEquals(
            "vp09.02.51.10 · itag 337 · 60 fps",
            dev.njzy.purevideo.player.formatVideoFormatDiagnostic("vp09.02.51.10", "video/x-vnd.on2.vp9", 337, 60f),
        )
        assertEquals(
            "直通 Surface · 2D · 零拷贝 P010",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(false, "2D", null, false),
        )
        assertEquals(
            "Eyes GPU · 2D · RGBA16F",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(false, "2D", "RGBA16F", false),
        )
    }

    @Test
    fun sabrContinueLoading_returnsFalseWhileInFlightPreventingCompositeSequenceableLoaderBusySpin() {
        // Reproduces the exact B3110 MergingMediaPeriod + WebVTT CompositeSequenceableLoader
        // busy-spin trap: while an async SABR HTTP fetch is in flight, continueLoading() MUST
        // return false so CompositeSequenceableLoader's `do { ... } while (madeProgressThisIteration)`
        // exits immediately instead of spinning ExoPlayer:Playback at 100% CPU for 200-486 ms.
        val loadingFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val pendingReloadFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        var continueLoadingCalls = 0
        val sabrLikeLoader =
            object : androidx.media3.exoplayer.source.SequenceableLoader {
                override fun getBufferedPositionUs(): Long = 25_000_000L
                override fun getNextLoadPositionUs(): Long = 25_000_000L
                override fun isLoading(): Boolean = loadingFlag.get()
                override fun reevaluateBuffer(positionUs: Long) {}
                override fun continueLoading(loadingInfo: androidx.media3.exoplayer.LoadingInfo): Boolean {
                    continueLoadingCalls++
                    return tryAcquireSabrFetchSlot(
                        released = false,
                        loadingFinished = false,
                        loadingFlag = loadingFlag,
                        pendingReloadFlag = pendingReloadFlag,
                        queuePendingIfBusy = false,
                    )
                }
            }
        val composite =
            androidx.media3.exoplayer.source.CompositeSequenceableLoader(
                listOf(sabrLikeLoader),
                listOf(listOf(androidx.media3.common.C.TRACK_TYPE_VIDEO)),
            )
        val info = androidx.media3.exoplayer.LoadingInfo.Builder().setPlaybackPositionUs(0L).build()
        val madeProgress = composite.continueLoading(info)
        assertTrue("First call while idle launches async fetch and reports progress", madeProgress)
        assertEquals(
            "CompositeSequenceableLoader must exit after exactly 2 calls (1st starts load -> true, 2nd sees in-flight -> false)",
            2,
            continueLoadingCalls,
        )
        assertFalse(
            "Duplicate continueLoading while in-flight must NOT set pendingReload",
            pendingReloadFlag.get(),
        )
        assertFalse(
            "Subsequent continueLoading while in-flight must return false immediately",
            composite.continueLoading(info),
        )
        assertEquals(3, continueLoadingCalls)
        // Explicit seek while busy queues pendingReload while still returning false
        assertFalse(
            tryAcquireSabrFetchSlot(
                released = false,
                loadingFinished = false,
                loadingFlag = loadingFlag,
                pendingReloadFlag = pendingReloadFlag,
                queuePendingIfBusy = true,
            )
        )
        assertTrue("Seek while busy must queue pendingReload", pendingReloadFlag.get())

        // Verify SabrSession.isTrackEnded() zero-allocation fast-path & seek reset
        val vFmt = PluginFormatSpec(itag = 701, lastModified = 99L, mimeType = "video/mp4", codecs = "av01.0.12M.10", width = 3840, height = 2160, fps = 30, bitrate = 28_000_000L, isHdr = true, hdrTag = "HLG")
        val aFmt = PluginFormatSpec(itag = 140, lastModified = 99L, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val vFid = SabrFormatId(701, 99L)
        val aFid = SabrFormatId(140, 99L)
        val wire =
            UmpWriter()
                .writePart(UmpPartId.FORMAT_INITIALIZATION_METADATA, SabrFormatInitMetadata(videoId = "vid", formatId = vFid, endTimeMs = 5_000L, endSegmentNum = 1L).encode())
                .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 701, lmt = 99L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x00, 0x00))
                .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                .toByteArray()
        val session =
            SabrSession(
                initialSpec =
                    PluginSabrSpec(
                        serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=end",
                        videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(1)),
                        videoFormats = listOf(vFmt),
                        audioFormats = listOf(aFmt),
                        selectedVideoItag = 701,
                        selectedAudioItag = 140,
                    ),
                httpClient =
                    object : SabrHttpClient {
                        override fun postAbr(url: String, body: ByteArray, headers: Map<String, String>, onStream: (InputStream) -> Unit) {
                            onStream(ByteArrayInputStream(wire))
                        }
                    },
            )
        assertFalse(session.isTrackEnded(vFid))
        assertFalse(session.isTrackEnded(aFid))
        session.fetchNextBatch()
        assertTrue("Video tracker fast-path must reflect endOfTrack=true", session.isTrackEnded(vFid))
        assertFalse("Audio tracker fast-path must stay false", session.isTrackEnded(aFid))
        session.seekTo(0L)
        assertFalse("seekTo() must reset endOfTrack on fast-path tracker", session.isTrackEnded(vFid))
    }

    @Test
    fun sabrAudioFilter_rejectsIamfItag773AndPairsPlayableAudio() {
        val v701 =
            PluginFormatSpec(
                itag = 701,
                mimeType = "video/mp4",
                codecs = "av01.0.12M.10.0.110.09.16.09.0",
                width = 3840,
                height = 2160,
                fps = 30,
                bitrate = 20_435_242L,
                isHdr = true,
                hdrTag = "HDR10",
            )
        val a773Iamf =
            PluginFormatSpec(
                itag = 773,
                mimeType = "audio/mp4",
                codecs = "opus",
                bitrate = 512_000L,
                isAudio = true,
            )
        val aIamfCodec =
            PluginFormatSpec(
                itag = 779,
                mimeType = "audio/mp4",
                codecs = "iamf.000.000.Opus",
                bitrate = 512_000L,
                isAudio = true,
            )
        val a140 =
            PluginFormatSpec(
                itag = 140,
                mimeType = "audio/mp4",
                codecs = "mp4a.40.2",
                bitrate = 138_150L,
                isAudio = true,
            )
        val a251 =
            PluginFormatSpec(
                itag = 251,
                mimeType = "audio/webm",
                codecs = "opus",
                bitrate = 132_729L,
                isAudio = true,
            )

        assertFalse("itag 773 IAMF must be rejected", isSabrPlayableAudioFormat(a773Iamf))
        assertFalse("iamf codec must be rejected", isSabrPlayableAudioFormat(aIamfCodec))
        assertTrue("itag 140 MP4 AAC must be playable", isSabrPlayableAudioFormat(a140))
        assertTrue("itag 251 WebM Opus must be playable", isSabrPlayableAudioFormat(a251))

        val pair =
            selectSabrTrackPair(
                videoFormats = listOf(v701),
                audioFormats = listOf(a773Iamf, aIamfCodec, a251, a140),
                preferredVideoItag = 701,
                preferredAudioItag = 773,
            )
        assertEquals(701, pair.video?.itag)
        assertEquals("Even when preferredAudioItag=773, must pair playable MP4 AAC 140", 140, pair.audio?.itag)
    }

    @Test
    fun sabrFallbackPlan_swapsAudioFirstThenNext4kCodecAndClearsSelectionOnDirectFallback() {
        val v701 =
            PluginFormatSpec(
                itag = 701,
                qualityId = "701",
                label = "4K · 2160p HDR10 · AV1",
                mimeType = "video/mp4",
                codecs = "av01.0.12M.10",
                width = 3840,
                height = 2160,
                fps = 30,
                bitrate = 20_400_000L,
                isHdr = true,
                hdrTag = "HDR10",
            )
        val v337 =
            PluginFormatSpec(
                itag = 337,
                qualityId = "337",
                label = "4K · 2160p HDR10 · VP9",
                mimeType = "video/webm",
                codecs = "vp9.2",
                width = 3840,
                height = 2160,
                fps = 30,
                bitrate = 22_900_000L,
                isHdr = true,
                hdrTag = "HDR10",
            )
        val a140 = PluginFormatSpec(itag = 140, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true)
        val a251 = PluginFormatSpec(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true)
        val desc =
            dev.njzy.purevideo.core.plugin.PluginPlaybackDescriptor(
                transport = dev.njzy.purevideo.core.plugin.PluginStreamTransport.UMP_SABR,
                selectedQualityId = "701",
                videoOptions = listOf(v701, v337),
                audioOptions = listOf(a140, a251),
                fallbackVideoUrl = "https://cdn.example/itag18_360p.mp4",
                sabr =
                    PluginSabrSpec(
                        serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback",
                        videoPlaybackUstreamerConfig = "AQ==",
                        videoFormats = listOf(v701, v337),
                        audioFormats = listOf(a140, a251),
                        selectedVideoItag = 701,
                        selectedAudioItag = 140,
                    ),
            )

        // Tier 1: sabr.no_audio_selected keeps 4K AV1 701 and swaps ONLY audio to Opus 251
        val audioPlan =
            selectNextPluginSabrFallback(
                currentDesc = desc,
                errorMessage = "SABR error 3: sabr.no_audio_selected",
                isAudioError = false,
                triedVideoItags = emptySet(),
                triedAudioItags = emptySet(),
                alreadyTriedDirectFallback = false,
            )
        assertNotNull(audioPlan)
        assertFalse(audioPlan!!.usedDirectFallback)
        assertEquals(701, audioPlan.updatedDescriptor.sabr?.selectedVideoItag)
        assertEquals(251, audioPlan.updatedDescriptor.sabr?.selectedAudioItag)
        assertEquals("701", audioPlan.updatedDescriptor.selectedQualityId)

        // Tier 2: video error steps from 4K AV1 701 -> 4K VP9 337 (updating selectedQualityId so Quality panel matches!)
        val videoPlan =
            selectNextPluginSabrFallback(
                currentDesc = desc,
                errorMessage = "ERROR_CODE_DECODING_FAILED",
                isAudioError = false,
                triedVideoItags = emptySet(),
                triedAudioItags = emptySet(),
                alreadyTriedDirectFallback = false,
            )
        assertNotNull(videoPlan)
        assertFalse(videoPlan!!.usedDirectFallback)
        assertEquals(337, videoPlan.updatedDescriptor.sabr?.selectedVideoItag)
        assertEquals(251, videoPlan.updatedDescriptor.sabr?.selectedAudioItag)
        assertEquals("337", videoPlan.updatedDescriptor.selectedQualityId)

        // Tier 3: last-resort direct fallback clears selectedQualityId & HDR colorHint so Quality panel never lies
        val directPlan =
            selectNextPluginSabrFallback(
                currentDesc = desc,
                errorMessage = "SABR stream protection rejected request (status=3)",
                isAudioError = false,
                triedVideoItags = emptySet(),
                triedAudioItags = emptySet(),
                alreadyTriedDirectFallback = false,
            )
        assertNotNull(directPlan)
        assertTrue(directPlan!!.usedDirectFallback)
        assertEquals("", directPlan.updatedDescriptor.selectedQualityId)
        val builtTarget =
            dev.njzy.purevideo.core.plugin.buildPluginPlaybackTarget(
                source = dev.njzy.purevideo.core.model.SourceInstance(id = "src_yt", kind = dev.njzy.purevideo.core.model.Kind.PLUGIN, name = "YouTube", pluginId = "youtube"),
                item = dev.njzy.purevideo.core.model.Entry(id = "9bw5-HNF5qI", name = "HDR10 Test"),
                desc = directPlan.updatedDescriptor,
            )
        assertEquals(0, builtTarget.selectedVideoQn)
        assertNull("360p direct fallback must clear stale 4K HDR10 colorHint", builtTarget.item.colorHint)
    }

    @Test
    fun videoBitrateDiagnosticAndPluginActionFeedbackFormatting() {
        assertEquals(
            "20.4 Mbps · 音频 138 kbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(20_435_242L, 138_150L),
        )
        assertEquals(
            "4.5 Mbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(4_543_000L, 0L),
        )
        assertEquals(
            "850 kbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(850_000L, 0L),
        )
        assertEquals(
            "未确认",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(0L, 0L),
        )
        assertEquals(
            "",
            dev.njzy.purevideo.ui.resolvePluginActionFeedbackMessage("like", ok = true, requiresAuth = false, rawMessage = "已点赞"),
        )
        assertEquals(
            "",
            dev.njzy.purevideo.ui.resolvePluginActionFeedbackMessage("like", ok = true, requiresAuth = false, rawMessage = "已取消点赞"),
        )
        assertEquals(
            "请先登录账号",
            dev.njzy.purevideo.ui.resolvePluginActionFeedbackMessage("like", ok = false, requiresAuth = true, rawMessage = "请先登录账号"),
        )
        assertEquals(
            "网络异常",
            dev.njzy.purevideo.ui.resolvePluginActionFeedbackMessage("save", ok = false, requiresAuth = false, rawMessage = "网络异常"),
        )
    }

    @Test
    fun sabrFallbackPlan_blocksFormatTraversalOnHttpAndTransportErrorsAndCapsVideoSwaps() {
        val formats =
            listOf(
                PluginFormatSpec(itag = 701, qualityId = "701", label = "4K AV1", mimeType = "video/mp4", codecs = "av01.0.12M.10", width = 3840, height = 2160, bitrate = 20_000_000L),
                PluginFormatSpec(itag = 399, qualityId = "399", label = "1080p AV1", mimeType = "video/mp4", codecs = "av01.0.08M.08", width = 1920, height = 1080, bitrate = 4_000_000L),
                PluginFormatSpec(itag = 337, qualityId = "337", label = "4K VP9", mimeType = "video/webm", codecs = "vp9.2", width = 3840, height = 2160, bitrate = 22_000_000L),
                PluginFormatSpec(itag = 248, qualityId = "248", label = "1080p VP9", mimeType = "video/webm", codecs = "vp9", width = 1920, height = 1080, bitrate = 3_500_000L),
                PluginFormatSpec(itag = 137, qualityId = "137", label = "1080p AVC", mimeType = "video/mp4", codecs = "avc1.640028", width = 1920, height = 1080, bitrate = 3_000_000L),
                PluginFormatSpec(itag = 136, qualityId = "136", label = "720p AVC", mimeType = "video/mp4", codecs = "avc1.4d401f", width = 1280, height = 720, bitrate = 1_500_000L),
            )
        val audios =
            listOf(
                PluginFormatSpec(itag = 140, mimeType = "audio/mp4", codecs = "mp4a.40.2", bitrate = 128_000L, isAudio = true),
                PluginFormatSpec(itag = 251, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true),
            )
        val baseDesc =
            dev.njzy.purevideo.core.plugin.PluginPlaybackDescriptor(
                transport = dev.njzy.purevideo.core.plugin.PluginStreamTransport.UMP_SABR,
                selectedQualityId = "701",
                videoOptions = formats,
                audioOptions = audios,
                fallbackVideoUrl = "",
                sabr =
                    PluginSabrSpec(
                        serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback",
                        videoPlaybackUstreamerConfig = "AQ==",
                        videoFormats = formats,
                        audioFormats = audios,
                        selectedVideoItag = 701,
                        selectedAudioItag = 140,
                    ),
            )

        // 1. HTTP 403/400/429, network timeouts, and non-track SABR errors MUST stop immediately (zero 24-itag storm!)
        for (err in listOf(
            "SABR HTTP 403",
            "SABR HTTP 400",
            "SABR HTTP 429",
            "SocketTimeoutException: timeout",
            "SABR error 5: sabr.playback_rejected",
        )) {
            assertEquals(SabrFailureKind.SESSION_OR_TRANSPORT, classifySabrFallbackFailure(err, false))
            assertNull(
                "Error '$err' must NOT loop across video formats when no direct fallback exists",
                selectNextPluginSabrFallback(baseDesc, err, false, emptySet(), emptySet(), false),
            )
        }

        // 2. When a direct fallback URL exists, HTTP 403 jumps straight to direct fallback (skipping all 6 video formats)
        val withFallback = baseDesc.copy(fallbackVideoUrl = "https://cdn.example/360p.mp4")
        val directPlan = selectNextPluginSabrFallback(withFallback, "SABR HTTP 403", false, emptySet(), emptySet(), false)
        assertNotNull(directPlan)
        assertTrue(directPlan!!.usedDirectFallback)
        assertEquals("", directPlan.updatedDescriptor.selectedQualityId)

        // 3. Real video decoder error prefers switching codec family (AV1 701 -> VP9 337 -> AVC 137) and caps at 2 swaps!
        val triedVideo = mutableSetOf<Int>()
        var cur = baseDesc
        val swappedItags = mutableListOf<Int>()
        repeat(10) {
            val plan = selectNextPluginSabrFallback(cur, "ERROR_CODE_DECODING_FAILED", false, triedVideo, emptySet(), true) ?: return@repeat
            plan.triedVideoItag?.let { triedVideo += it }
            cur = plan.updatedDescriptor
            swappedItags += cur.sabr!!.selectedVideoItag
        }
        assertEquals(
            "Codec failure must switch codec family (VP9 -> AVC) and cap strictly at MAX_SABR_VIDEO_FALLBACKS",
            listOf(337, 137),
            swappedItags,
        )
    }

    @Test
    fun sabrSession_http403TriggersSingleReloadAndPersistsSanitizedDiagLog() {
        val tempDir = java.nio.file.Files.createTempDirectory("pv_diag_test").toFile()
        try {
            dev.njzy.purevideo.core.plugin.PlaybackDiagLog.init(tempDir)
            val vFmt = PluginFormatSpec(itag = 337, lastModified = 10L, mimeType = "video/webm", codecs = "vp9.2", width = 3840, height = 2160, bitrate = 20_000_000L)
            val aFmt = PluginFormatSpec(itag = 251, lastModified = 10L, mimeType = "audio/webm", codecs = "opus", bitrate = 160_000L, isAudio = true)
            val vFid = SabrFormatId(337, 10L)
            val okWire =
                UmpWriter()
                    .writePart(UmpPartId.MEDIA_HEADER, SabrMediaHeader(headerId = 1, itag = 337, lmt = 10L, segmentNum = 1, startMs = 0L, durationMs = 5_000L, formatId = vFid).encode())
                    .writePart(UmpPartId.MEDIA, byteArrayOf(1, 0x1F, 0x43, 0xB6.toByte(), 0x75))
                    .writePart(UmpPartId.MEDIA_END, byteArrayOf(1))
                    .toByteArray()

            var postCount = 0
            var reloadCount = 0
            val seenUrls = mutableListOf<String>()
            val session =
                SabrSession(
                    initialSpec =
                        PluginSabrSpec(
                            serverAbrStreamingUrl = "https://rr1.googlevideo.com/videoplayback?id=old",
                            videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(1)),
                            videoFormats = listOf(vFmt),
                            audioFormats = listOf(aFmt),
                            selectedVideoItag = 337,
                            selectedAudioItag = 251,
                        ),
                    httpClient =
                        object : SabrHttpClient {
                            override fun postAbr(url: String, body: ByteArray, headers: Map<String, String>, onStream: (InputStream) -> Unit) {
                                seenUrls += url
                                postCount++
                                if (postCount == 1) throw SabrHttpException(403)
                                onStream(ByteArrayInputStream(okWire))
                            }
                        },
                    onReloadRequested = { token ->
                        reloadCount++
                        assertEquals("http_403", token)
                        PluginSabrSpec(
                            serverAbrStreamingUrl = "https://rr2.googlevideo.com/videoplayback?id=fresh",
                            videoPlaybackUstreamerConfig = Base64.getEncoder().encodeToString(byteArrayOf(2)),
                            videoFormats = listOf(vFmt),
                            audioFormats = listOf(aFmt),
                            selectedVideoItag = 337,
                            selectedAudioItag = 251,
                        )
                    },
                )

            val batch = session.fetchNextBatch()
            assertEquals(1, reloadCount)
            assertEquals(2, postCount)
            assertTrue(seenUrls[1].startsWith("https://rr2.googlevideo.com/videoplayback"))
            assertEquals(1, batch.segments.size)

            // Verify PlaybackDiagLog persisted events and strictly strips sensitive tokens/URL query params
            dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                category = "test",
                event = "secret_scrub_check",
                fields =
                    mapOf(
                        "accessToken" to "ya29.MUST_BE_DROPPED",
                        "msg" to "failed with ya29.abc123 and 1//refreshXYZ at https://api.example/x?api_key=secret",
                    ),
            )
            val recent = dev.njzy.purevideo.core.plugin.PlaybackDiagLog.readRecent(10)
            assertTrue(recent.any { it.get("ev")?.asString == "sabr_http_error" && it.get("http")?.asInt == 403 })
            assertTrue(recent.any { it.get("ev")?.asString == "sabr_http_reload" && it.get("ok")?.asBoolean == true })
            val scrubEntry = recent.first { it.get("ev")?.asString == "secret_scrub_check" }
            assertFalse("Sensitive key accessToken must be omitted", scrubEntry.has("accessToken"))
            val scrubbedMsg = scrubEntry.get("msg")?.asString.orEmpty()
            assertFalse(scrubbedMsg.contains("ya29.abc123"))
            assertFalse(scrubbedMsg.contains("1//refreshXYZ"))
            assertFalse(scrubbedMsg.contains("api_key=secret"))
        } finally {
            dev.njzy.purevideo.core.plugin.PlaybackDiagLog.resetForTest()
            tempDir.deleteRecursively()
        }
    }
}

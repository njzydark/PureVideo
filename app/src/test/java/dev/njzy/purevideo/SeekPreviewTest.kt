package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.core.source.bili.BILI_HOME
import dev.njzy.purevideo.core.source.bili.BILI_USER_AGENT
import dev.njzy.purevideo.core.source.bili.selectNextDecodeFallback
import dev.njzy.purevideo.player.refreshPlaybackTarget
import dev.njzy.purevideo.ui.GESTURE_ABOVE_DANMAKU_DIM_ALPHA
import dev.njzy.purevideo.ui.GestureHudAnchor
import dev.njzy.purevideo.ui.GestureHudPlacement
import dev.njzy.purevideo.ui.GestureHudAvoidance
import dev.njzy.purevideo.ui.computeBufferedTrackFraction
import dev.njzy.purevideo.ui.computePreviewCardLeftPx
import dev.njzy.purevideo.ui.computeTimelinePreviewCardSize
import dev.njzy.purevideo.ui.isLocalOrOfflinePlaybackUrl
import dev.njzy.purevideo.ui.resolveAboveScreenDanmakuAlphaMultiplier
import dev.njzy.purevideo.ui.resolveBufferedPositionMs
import dev.njzy.purevideo.ui.resolveGestureHudBottomPinnedOffsetYDp
import dev.njzy.purevideo.ui.resolvePreviewChapterTitle
import dev.njzy.purevideo.ui.shouldRenderSeekPreviewThumbnail
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class SeekPreviewTest {

    @Before
    fun resetCaches() {
        clearSeekPreviewNegativeCache()
    }

    private data class RawHttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
    )

    private fun readHttpRequest(input: InputStream): RawHttpRequest? {
        val reader = BufferedReader(InputStreamReader(input, Charsets.ISO_8859_1))
        val reqLine = reader.readLine() ?: return null
        if (reqLine.isBlank()) return null
        val parts = reqLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val target = parts.getOrNull(1).orEmpty()
        val headers = linkedMapOf<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0) {
                headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
        }
        return RawHttpRequest(method, target, headers)
    }

    private fun startMockServer(
        handler: (RawHttpRequest, OutputStream) -> Unit,
    ): ServerSocket {
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        Thread {
            while (!server.isClosed) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val req =
                            runCatching { readHttpRequest(s.getInputStream()) }.getOrNull()
                                ?: return@use
                        runCatching { handler(req, s.getOutputStream()) }
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            }
        }.apply {
            isDaemon = true
            start()
        }
        return server
    }

    private fun writeHttpBytes(
        out: OutputStream,
        status: String,
        body: ByteArray,
        contentType: String = "application/octet-stream",
        extraHeaders: Map<String, String> = emptyMap(),
    ) {
        val head =
            buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(body.size).append("\r\n")
                extraHeaders.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
                append("Connection: close\r\n\r\n")
            }
        out.write(head.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    private fun writeUInt32LE(out: ByteArrayOutputStream, value: Long) {
        out.write((value and 0xFFL).toInt())
        out.write(((value ushr 8) and 0xFFL).toInt())
        out.write(((value ushr 16) and 0xFFL).toInt())
        out.write(((value ushr 24) and 0xFFL).toInt())
    }

    /** Synthesizes a spec-compliant Roku BIF archive with exact 64-byte header + N+1 index entries. */
    private fun buildSyntheticBif(
        frames: List<Pair<Long, ByteArray>>,
        version: Long = 0L,
        multiplierMs: Long = 1000L,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(BIF_MAGIC)
        writeUInt32LE(out, version)
        writeUInt32LE(out, frames.size.toLong())
        writeUInt32LE(out, multiplierMs)
        out.write(ByteArray(BIF_HEADER_SIZE - 20)) // 44 reserved bytes -> total 64 bytes (0x40)

        var offset = BIF_HEADER_SIZE.toLong() + (frames.size + 1L) * 8L
        for ((ts, data) in frames) {
            writeUInt32LE(out, ts)
            writeUInt32LE(out, offset)
            offset += data.size.toLong()
        }
        // End sentinel
        writeUInt32LE(out, 0xFFFFFFFFL)
        writeUInt32LE(out, offset)

        for ((_, data) in frames) {
            out.write(data)
        }
        return out.toByteArray()
    }

    private fun fakeJpeg(tag: Int): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xD8.toByte(), tag.toByte(), 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte())

    // ==================== 1. Roku BIF Binary Format & HTTP Range Loader ====================

    @Test
    fun parseFullBifDecodes64ByteHeaderBinarySearchAndJpegSlices() {
        val j0 = fakeJpeg(1)
        val j1 = fakeJpeg(2) + byteArrayOf(0x33, 0x44)
        val j2 = fakeJpeg(3) + byteArrayOf(0x55)
        // multiplierMs = 0 must default to 1000 ms per official Roku BIF spec
        val bifBytes =
            buildSyntheticBif(
                frames = listOf(0L to j0, 10L to j1, 25L to j2),
                version = 0L,
                multiplierMs = 0L,
            )

        val header = parseBifHeader(bifBytes)
        assertNotNull(header)
        assertEquals(0L, header!!.version)
        assertEquals(3, header.imageCount)
        assertEquals(1000L, header.timestampMultiplierMs)
        assertEquals(32, header.indexTableByteSize)
        assertEquals(96L, header.dataStartOffset)

        val doc = parseFullBif(bifBytes)
        assertNotNull(doc)
        assertEquals(3, doc!!.frameCount)
        assertEquals(0, doc.findFrameIndex(0L))
        assertEquals(0, doc.findFrameIndex(9_999L))
        assertEquals(1, doc.findFrameIndex(10_000L))
        assertEquals(1, doc.findFrameIndex(24_999L))
        assertEquals(2, doc.findFrameIndex(25_000L))
        assertEquals(2, doc.findFrameIndex(999_999L))

        assertArrayEquals(j0, doc.sliceFrameBytes(0))
        assertArrayEquals(j1, doc.sliceFrameBytes(1))
        assertArrayEquals(j2, doc.sliceFrameBytes(2))
        assertNull(doc.sliceFrameBytes(3))
    }

    @Test
    fun parseBifRejectsInvalidMagicOversizedCountMissingSentinelAndOutOfBounds() {
        // 1. Invalid magic
        val badMagic = buildSyntheticBif(listOf(0L to fakeJpeg(1)))
        badMagic[0] = 0x00
        assertNull(parseBifHeader(badMagic))
        assertNull(parseFullBif(badMagic))

        // 2. Truncated header (< 64 bytes)
        assertNull(parseBifHeader(BIF_MAGIC + ByteArray(20)))

        // 3. Zero count & > 50_000 count
        val zeroCount = ByteArrayOutputStream().apply {
            write(BIF_MAGIC)
            writeUInt32LE(this, 0L)
            writeUInt32LE(this, 0L)
            writeUInt32LE(this, 1000L)
            write(ByteArray(44))
        }.toByteArray()
        assertNull(parseBifHeader(zeroCount))

        val hugeCount = ByteArrayOutputStream().apply {
            write(BIF_MAGIC)
            writeUInt32LE(this, 0L)
            writeUInt32LE(this, (MAX_BIF_IMAGE_COUNT + 1).toLong())
            writeUInt32LE(this, 1000L)
            write(ByteArray(44))
        }.toByteArray()
        assertNull(parseBifHeader(hugeCount))

        // 4. Corrupt sentinel (timestamp != 0xFFFFFFFF)
        val badSentinel = buildSyntheticBif(listOf(0L to fakeJpeg(1)))
        val sentinelOffset = BIF_HEADER_SIZE + 8
        badSentinel[sentinelOffset] = 0x01
        assertNull(parseFullBif(badSentinel))

        // 5. Out-of-bounds offset exceeding file length
        val truncatedPayload = buildSyntheticBif(listOf(0L to fakeJpeg(1), 10L to fakeJpeg(2)))
        assertNull(parseFullBif(truncatedPayload.copyOf(truncatedPayload.size - 2)))

        // 6. Offset pointing inside index table (< dataStartOffset)
        val hdr = BifHeader(version = 0L, imageCount = 1, timestampMultiplierMs = 1000L)
        val badIdx = ByteArrayOutputStream().apply {
            writeUInt32LE(this, 0L)
            writeUInt32LE(this, 32L) // inside header!
            writeUInt32LE(this, 0xFFFFFFFFL)
            writeUInt32LE(this, 100L)
        }.toByteArray()
        assertNull(parseBifIndex(hdr, badIdx, knownFileSize = 200L))
    }

    @Test
    fun bifRemoteLoaderSupportsHttpRangeOnDemandRequests() {
        val j0 = fakeJpeg(10)
        val j1 = fakeJpeg(20)
        val j2 = fakeJpeg(30)
        val bifBytes =
            buildSyntheticBif(
                frames = listOf(0L to j0, 5L to j1, 12L to j2),
                multiplierMs = 2000L, // 0ms, 10_000ms, 24_000ms
            )
        val seenRanges = CopyOnWriteArrayList<String>()
        val seenTokens = CopyOnWriteArrayList<String>()

        val server =
            startMockServer { req, out ->
                seenTokens += req.headers["x-emby-token"].orEmpty()
                val range = req.headers["range"].orEmpty()
                seenRanges += range
                val m = Regex("""bytes=(\d+)-(\d+)""").find(range)
                if (m != null) {
                    val start = m.groupValues[1].toInt()
                    val end = m.groupValues[2].toInt().coerceAtMost(bifBytes.lastIndex)
                    val slice = bifBytes.copyOfRange(start, end + 1)
                    writeHttpBytes(
                        out = out,
                        status = "206 Partial Content",
                        body = slice,
                        extraHeaders = mapOf("Content-Range" to "bytes $start-$end/${bifBytes.size}"),
                    )
                } else {
                    writeHttpBytes(out, "200 OK", bifBytes)
                }
            }
        try {
            val spec =
                SeekPreviewSpec.EmbyBif(
                    bifUrl = "http://127.0.0.1:${server.localPort}/Videos/mv1/index.bif?MediaSourceId=ms1&Width=320",
                    headers = mapOf("X-Emby-Token" to "emby-secret-token"),
                )
            val loader = BifRemoteLoader()
            val doc = loader.loadDocument(spec, trackKey = "emby:range:1")
            assertNotNull(doc)
            assertNull(doc!!.fullBytes) // stayed pure Range without downloading full file
            assertEquals(3, doc.frameCount)
            assertEquals(listOf("bytes=0-63", "bytes=64-95"), seenRanges)

            val frameIdx = doc.findFrameIndex(15_000L) // hits 10_000ms (index 1)
            assertEquals(1, frameIdx)
            val jpeg = loader.loadFrameJpeg(spec, doc, frameIdx, trackKey = "emby:range:1")
            assertArrayEquals(j1, jpeg)
            assertEquals(3, seenRanges.size)
            assertTrue(seenTokens.all { it == "emby-secret-token" })
        } finally {
            server.close()
        }
    }

    @Test
    fun bifRemoteLoaderFallsBackTo200FullFileAndSlicesInMemoryWithoutExtraRequests() {
        val j0 = fakeJpeg(41)
        val j1 = fakeJpeg(42)
        val bifBytes = buildSyntheticBif(listOf(0L to j0, 10L to j1))
        val hits = AtomicInteger(0)

        val server =
            startMockServer { _, out ->
                hits.incrementAndGet()
                // Ignore Range header and return full 200 OK
                writeHttpBytes(out, "200 OK", bifBytes)
            }
        try {
            val spec =
                SeekPreviewSpec.EmbyBif(
                    bifUrl = "http://127.0.0.1:${server.localPort}/Videos/mv2/index.bif?Width=320",
                )
            val loader = BifRemoteLoader()
            val doc = loader.loadDocument(spec, trackKey = "emby:200:1")
            assertNotNull(doc)
            assertNotNull(doc!!.fullBytes)
            assertEquals(1, hits.get())

            assertArrayEquals(j0, loader.loadFrameJpeg(spec, doc, 0, "emby:200:1"))
            assertArrayEquals(j1, loader.loadFrameJpeg(spec, doc, 1, "emby:200:1"))
            // Zero extra HTTP requests after full 200 fallback cached in memory
            assertEquals(1, hits.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun bifRemoteLoaderCaches404NonBifAndRejectsOversized200() {
        val hits404 = AtomicInteger(0)
        val hitsHtml = AtomicInteger(0)
        val hitsBig = AtomicInteger(0)

        val server =
            startMockServer { req, out ->
                when {
                    req.target.contains("/missing/") -> {
                        hits404.incrementAndGet()
                        writeHttpBytes(out, "404 Not Found", ByteArray(0), "text/plain")
                    }
                    req.target.contains("/html/") -> {
                        hitsHtml.incrementAndGet()
                        writeHttpBytes(
                            out,
                            "200 OK",
                            "<html><body>Not a BIF</body></html>".toByteArray(),
                            "text/html",
                        )
                    }
                    req.target.contains("/oversized/") -> {
                        hitsBig.incrementAndGet()
                        // Advertise 13 MiB Content-Length (> 12 MiB OOM guard)
                        val fakeLen = MAX_BIF_FULL_FILE_BYTES + 1024 * 1024
                        val head =
                            "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Length: $fakeLen\r\n" +
                                "Connection: close\r\n\r\n"
                        out.write(head.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
            }
        try {
            val loader = BifRemoteLoader()

            // 1. 404 cached for trackKey
            val spec404 = SeekPreviewSpec.EmbyBif("http://127.0.0.1:${server.localPort}/missing/index.bif")
            assertNull(loader.loadDocument(spec404, "track:404"))
            assertTrue(isSeekPreviewUnavailable("track:404"))
            assertNull(loader.loadDocument(spec404, "track:404"))
            assertEquals(1, hits404.get())

            // 2. Non-BIF HTML response cached as unavailable
            val specHtml = SeekPreviewSpec.EmbyBif("http://127.0.0.1:${server.localPort}/html/index.bif")
            assertNull(loader.loadDocument(specHtml, "track:html"))
            assertTrue(isSeekPreviewUnavailable("track:html"))
            assertNull(loader.loadDocument(specHtml, "track:html"))
            assertEquals(1, hitsHtml.get())

            // 3. Oversized > 12 MiB safely rejected & cached unavailable
            val specBig = SeekPreviewSpec.EmbyBif("http://127.0.0.1:${server.localPort}/oversized/index.bif")
            assertNull(loader.loadDocument(specBig, "track:big"))
            assertTrue(isSeekPreviewUnavailable("track:big"))
            assertEquals(1, hitsBig.get())
        } finally {
            server.close()
        }
    }

    // ==================== 2. Jellyfin 10.9+ Trickplay Parsing & Sprite Coordinates ====================

    @Test
    fun selectPreferredTrickplayWidthPrioritizes320ThenClosestIn240To480ElseSmallest() {
        assertEquals(320, selectPreferredTrickplayWidth(listOf(160, 240, 320, 480, 640)))
        assertEquals(300, selectPreferredTrickplayWidth(listOf(240, 300, 420)))
        // Tie-break at equal distance from 320 (280 vs 360 -> lighter 280)
        assertEquals(280, selectPreferredTrickplayWidth(listOf(280, 360)))
        assertEquals(480, selectPreferredTrickplayWidth(listOf(160, 480, 640)))
        // All outside [240, 480] -> smallest available valid width
        assertEquals(160, selectPreferredTrickplayWidth(listOf(160, 640, 960)))
        assertEquals(640, selectPreferredTrickplayWidth(listOf(640, 960)))
        assertNull(selectPreferredTrickplayWidth(listOf(0, -10)))
    }

    @Test
    fun parseJellyfinTrickplayAndLocateSpriteFramesAcrossSheets() {
        val itemJson =
            JSONObject(
                """{
                    "Id": "item_abc",
                    "Trickplay": {
                        "ms_primary": {
                            "480": {"Width": 480, "Height": 270, "TileWidth": 10, "TileHeight": 10, "ThumbnailCount": 250, "Interval": 10000},
                            "320": {"Width": 320, "Height": 180, "TileWidth": 10, "TileHeight": 10, "ThumbnailCount": 250, "Interval": 10000}
                        },
                        "ms_alt": {
                            "280": {"Width": 280, "Height": 158, "TileWidth": 5, "TileHeight": 5, "ThumbnailCount": 60, "Interval": 5000}
                        }
                    }
                }"""
            )

        val grid =
            parseJellyfinTrickplaySpec(
                baseUrl = "https://jf.example.com/jellyfin/",
                itemId = "item_abc",
                mediaSourceId = "ms_primary",
                itemObj = itemJson,
                headers = mapOf("Authorization" to "MediaBrowser Token=\"tok\""),
            )
        assertNotNull(grid)
        assertEquals(10, grid!!.tileWidth)
        assertEquals(10, grid.tileHeight)
        assertEquals(320, grid.cellWidth)
        assertEquals(180, grid.cellHeight)
        assertEquals(10_000L, grid.intervalMs)
        assertEquals(250, grid.thumbnailCount)
        assertEquals(
            "https://jf.example.com/jellyfin/Videos/item_abc/Trickplay/320/{index}.jpg?mediaSourceId=ms_primary",
            grid.sheetUrlTemplate,
        )

        // Frame 0 -> sheet 0, col 0, row 0
        val f0 = locateSpriteFrame(grid, 0L)!!
        assertEquals(0, f0.frameIndex)
        assertEquals(0, f0.sheetIndex)
        assertEquals(0, f0.col)
        assertEquals(0, f0.row)
        assertEquals(
            "https://jf.example.com/jellyfin/Videos/item_abc/Trickplay/320/0.jpg?mediaSourceId=ms_primary",
            f0.sheetUrl,
        )

        // Frame 123 (1235s) -> sheet 1, local 23 -> col 3, row 2 -> pixel (960, 360)
        val f123 = locateSpriteFrame(grid, 1_235_000L)!!
        assertEquals(123, f123.frameIndex)
        assertEquals(1, f123.sheetIndex)
        assertEquals(23, f123.localIndex)
        assertEquals(3, f123.col)
        assertEquals(2, f123.row)
        assertEquals(960, f123.cropLeftPx)
        assertEquals(360, f123.cropTopPx)
        assertEquals(
            "https://jf.example.com/jellyfin/Videos/item_abc/Trickplay/320/1.jpg?mediaSourceId=ms_primary",
            f123.sheetUrl,
        )

        // Past-end timestamp clamps cleanly to thumbnailCount - 1 = 249 (sheet 2, col 9, row 4)
        val fLast = locateSpriteFrame(grid, 99_999_000L)!!
        assertEquals(249, fLast.frameIndex)
        assertEquals(2, fLast.sheetIndex)
        assertEquals(9, fLast.col)
        assertEquals(4, fLast.row)

        // Missing mediaSourceId falls back to a valid available key (and skips empty/broken keys)
        val fallbackItemJson =
            JSONObject(
                """{
                    "Id": "item_abc",
                    "Trickplay": {
                        "ms_empty": {},
                        "ms_only": {
                            "280": {"Width": 280, "Height": 158, "TileWidth": 5, "TileHeight": 5, "ThumbnailCount": 60, "Interval": 5000}
                        }
                    }
                }"""
            )
        val fallbackGrid =
            parseJellyfinTrickplaySpec(
                baseUrl = "https://jf.example.com",
                itemId = "item_abc",
                mediaSourceId = "ms_nonexistent",
                itemObj = fallbackItemJson,
            )
        assertNotNull(fallbackGrid)
        assertEquals(
            "https://jf.example.com/Videos/item_abc/Trickplay/280/{index}.jpg?mediaSourceId=ms_only",
            fallbackGrid!!.sheetUrlTemplate,
        )
    }

    @Test
    fun embyAndJellyfinPlayAttachExpectedSeekPreviewAndPreserveAcrossRefresh() {
        val server =
            startMockServer { req, out ->
                when {
                    req.target.startsWith("/Users/u1/Items/jf_movie") ->
                        writeHttpBytes(
                            out,
                            "200 OK",
                            """{
                                "Id": "jf_movie",
                                "Type": "Movie",
                                "Name": "Jellyfin Demo",
                                "MediaSources": [{"Id": "ms_jf_1", "Container": "mkv", "Path": "/media/demo.mkv"}],
                                "Trickplay": {
                                    "ms_jf_1": {
                                        "320": {"Width": 320, "Height": 180, "TileWidth": 10, "TileHeight": 10, "ThumbnailCount": 120, "Interval": 10000}
                                    }
                                }
                            }""".toByteArray(),
                            "application/json",
                        )
                    req.target.startsWith("/Users/u1/Items/emby_movie") ->
                        writeHttpBytes(
                            out,
                            "200 OK",
                            """{
                                "Id": "emby_movie",
                                "Type": "Movie",
                                "Name": "Emby Demo",
                                "MediaSources": [{"Id": "ms_emby_1", "Container": "mp4", "Path": "/media/emby.mp4"}]
                            }""".toByteArray(),
                            "application/json",
                        )
                    req.target.startsWith("/Users/u1/Items/emby_live") ->
                        writeHttpBytes(
                            out,
                            "200 OK",
                            """{
                                "Id": "emby_live",
                                "Type": "TvChannel",
                                "Name": "Live TV",
                                "MediaSources": [{"Id": "ms_live", "IsInfiniteStream": true}]
                            }""".toByteArray(),
                            "application/json",
                        )
                    req.target.contains("/PlaybackInfo") ->
                        writeHttpBytes(
                            out,
                            "200 OK",
                            """{"PlaySessionId": "ps_1", "MediaSources": []}""".toByteArray(),
                            "application/json",
                        )
                    else -> writeHttpBytes(out, "404 Not Found", ByteArray(0), "text/plain")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val jfSource = SourceInstance(Kind.JELLYFIN, "JF", base, "u", "jf_tok", "u1")
            val jfTarget = Emby(jfSource).play(Entry(id = "jf_movie", name = "Jellyfin Demo"))
            val jfPreview = jfTarget.seekPreview as? SeekPreviewSpec.SpriteGrid
            assertNotNull(jfPreview)
            assertEquals("$base/Videos/jf_movie/Trickplay/320/{index}.jpg?mediaSourceId=ms_jf_1", jfPreview!!.sheetUrlTemplate)
            assertEquals("jf_tok", jfPreview.headers["X-Emby-Token"])

            val embySource = SourceInstance(Kind.EMBY, "Emby", base, "u", "emby_tok", "u1")
            val embyTarget = Emby(embySource).play(Entry(id = "emby_movie", name = "Emby Demo"))
            val embyPreview = embyTarget.seekPreview as? SeekPreviewSpec.EmbyBif
            assertNotNull(embyPreview)
            assertEquals("$base/Videos/emby_movie/index.bif?MediaSourceId=ms_emby_1&Width=320", embyPreview!!.bifUrl)
            assertEquals("emby_tok", embyPreview.headers["X-Emby-Token"])

            // Live channel must NEVER attach seek preview
            val liveTarget = Emby(embySource).play(Entry(id = "emby_live", name = "Live TV"))
            assertNull(liveTarget.seekPreview)

            // refreshPlaybackTarget preserves seekPreview
            val refreshed =
                refreshPlaybackTarget(
                    current = embyTarget,
                    embyFetcher = { _, _ ->
                        PlaybackTarget(
                            source = embySource,
                            item = embyTarget.item,
                            url = "$base/Videos/emby_movie/stream.mp4",
                            seekPreview = null,
                        )
                    },
                )
            assertEquals(embyPreview, refreshed.seekPreview)
        } finally {
            server.close()
        }
    }

    // ==================== 3. Bilibili Videoshot Parsing, Double-Zero Sentinel & Fetch ====================

    @Test
    fun parseBiliVideoshotNormalizesProtocolFixesDoubleZeroSentinelAndMapsMultiSheetCoords() {
        val indexEntries =
            buildList {
                add(0)
                add(0) // Bilibili empirical leading double-zero sentinel
                for (i in 1..109) add(i * 5) // 110 real frames: [0, 5, 10, ..., 545]
            }
        val json =
            """{
                "code": 0,
                "data": {
                    "img_x_len": 10,
                    "img_y_len": 10,
                    "img_x_size": 160,
                    "img_y_size": 90,
                    "image": [
                        "//i0.hdslb.com/bfs/videoshot/p1.jpg",
                        "//i0.hdslb.com/bfs/videoshot/p2.jpg"
                    ],
                    "index": [${indexEntries.joinToString(",")}]
                }
            }"""

        val grid = parseBiliVideoshotResponse(json)
        assertNotNull(grid)
        assertEquals(2, grid!!.sheetUrls.size)
        assertEquals("https://i0.hdslb.com/bfs/videoshot/p1.jpg", grid.sheetUrls[0])
        assertEquals("https://i0.hdslb.com/bfs/videoshot/p2.jpg", grid.sheetUrls[1])
        assertEquals(BILI_HOME, grid.headers["Referer"])
        assertEquals(BILI_USER_AGENT, grid.headers["User-Agent"])
        assertEquals(110, grid.frameTimestampsMs.size)
        assertEquals(0L, grid.frameTimestampsMs[0])
        assertEquals(5_000L, grid.frameTimestampsMs[1])
        assertEquals(500_000L, grid.frameTimestampsMs[100])

        // Binary search hits frame 0 at 0ms and 4999ms, frame 1 at 5000ms
        assertEquals(0, locateSpriteFrame(grid, 0L)!!.frameIndex)
        assertEquals(0, locateSpriteFrame(grid, 4_999L)!!.frameIndex)
        assertEquals(1, locateSpriteFrame(grid, 5_000L)!!.frameIndex)

        // Frame 105 (525_000 ms) -> sheet 1, local 5, col 5, row 0, pixel (800, 0)
        val f105 = locateSpriteFrame(grid, 526_500L)!!
        assertEquals(105, f105.frameIndex)
        assertEquals(1, f105.sheetIndex)
        assertEquals("https://i0.hdslb.com/bfs/videoshot/p2.jpg", f105.sheetUrl)
        assertEquals(5, f105.col)
        assertEquals(0, f105.row)
        assertEquals(800, f105.cropLeftPx)
        assertEquals(0, f105.cropTopPx)
    }

    @Test
    fun parseBiliVideoshotEmptyIndexFallsBackToUniformDurationMapping() {
        val json =
            """{
                "code": 0,
                "data": {
                    "img_x_len": 10,
                    "img_y_len": 10,
                    "img_x_size": 160,
                    "img_y_size": 90,
                    "image": ["//i0.hdslb.com/bfs/videoshot/uniform.jpg"],
                    "index": []
                }
            }"""

        // Parsed before durationMs is known -> locateSpriteFrame uses live durationMs
        val grid = parseBiliVideoshotResponse(json, durationMs = 0L)
        assertNotNull(grid)
        assertTrue(grid!!.frameTimestampsMs.isEmpty())
        assertEquals(100, grid.thumbnailCount)

        val mid = locateSpriteFrame(grid, positionMs = 50_000L, durationMs = 100_000L)!!
        assertEquals(50, mid.frameIndex)
        assertEquals(0, mid.col)
        assertEquals(5, mid.row)

        val end = locateSpriteFrame(grid, positionMs = 100_000L, durationMs = 100_000L)!!
        assertEquals(99, end.frameIndex)
        assertEquals(9, end.col)
        assertEquals(9, end.row)
    }

    @Test
    fun fetchBiliVideoshotGridUsesBvidOrAidWithoutCredentialsAndCachesEmptyFailures() {
        val seenTargets = CopyOnWriteArrayList<String>()
        val seenHeaders = CopyOnWriteArrayList<Map<String, String>>()
        val hits = AtomicInteger(0)

        val server =
            startMockServer { req, out ->
                hits.incrementAndGet()
                seenTargets += req.target
                seenHeaders += req.headers
                if (req.target.contains("cid=999")) {
                    writeHttpBytes(
                        out,
                        "200 OK",
                        """{"code":0,"data":{"img_x_len":10,"img_y_len":10,"img_x_size":160,"img_y_size":90,"image":[]}}""".toByteArray(),
                        "application/json",
                    )
                } else {
                    writeHttpBytes(
                        out,
                        "200 OK",
                        """{"code":0,"data":{"img_x_len":10,"img_y_len":10,"img_x_size":160,"img_y_size":90,"image":["//i0.hdslb.com/v.jpg"],"index":[0,0,6,14]}}""".toByteArray(),
                        "application/json",
                    )
                }
            }
        try {
            val apiBase = "http://127.0.0.1:${server.localPort}/x/player/videoshot"

            val bvidSpec = buildBiliVideoshotSpec(bvid = "BV1xx411c7mD", aid = 12345L, cid = 67890L)!!
            val grid = fetchBiliVideoshotGrid(bvidSpec, "bili:ok:1", apiBaseUrl = apiBase)
            assertNotNull(grid)
            assertEquals("/x/player/videoshot?bvid=BV1xx411c7mD&cid=67890&index=1", seenTargets[0])
            assertEquals(BILI_HOME, seenHeaders[0]["referer"])
            assertEquals(BILI_USER_AGENT, seenHeaders[0]["user-agent"])
            assertFalse(seenHeaders[0].containsKey("cookie"))
            assertFalse(seenHeaders[0].containsKey("authorization"))

            // Fallback to aid when bvid is empty (e.g. PGC bangumi)
            val aidSpec = buildBiliVideoshotSpec(bvid = "", aid = 54321L, cid = 11111L)!!
            assertEquals(
                "$apiBase?aid=54321&cid=11111&index=1",
                buildBiliVideoshotRequestUrl(aidSpec, apiBase),
            )

            // Empty image array caches unavailable for trackKey
            val emptySpec = buildBiliVideoshotSpec(bvid = "BV1empty", aid = 0L, cid = 999L)!!
            assertNull(fetchBiliVideoshotGrid(emptySpec, "bili:empty:1", apiBaseUrl = apiBase))
            assertTrue(isSeekPreviewUnavailable("bili:empty:1"))
            val hitsBeforeRetry = hits.get()
            assertNull(fetchBiliVideoshotGrid(emptySpec, "bili:empty:1", apiBaseUrl = apiBase))
            assertEquals(hitsBeforeRetry, hits.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun biliStreamSwitchAndCodecFallbackPreserveSeekPreview() {
        val src = SourceInstance(Kind.BILI, "Bili", id = "b1")
        val spec = SeekPreviewSpec.BiliVideoshot(bvid = "BV1test", aid = 100L, cid = 200L)
        val altVariant =
            BiliCodecVariant(
                codecs = "avc1.640028",
                codecLabel = "AVC",
                codecId = 7,
                bandwidth = 2_000_000L,
                urls = listOf("https://cdn.example.com/avc.m4s"),
            )
        val vOpt =
            BiliVideoOption(
                qn = 80,
                label = "1080P",
                shortLabel = "1080P",
                width = 1920,
                height = 1080,
                fps = "30fps",
                codecs = "hev1",
                codecLabel = "HEVC",
                bandwidth = 3_000_000L,
                url = "https://cdn.example.com/hevc.m4s",
                fallbackVariants = listOf(altVariant),
            )
        val target =
            PlaybackTarget(
                source = src,
                item = Entry(id = "BV1test", name = "Demo", version = "200"),
                url = vOpt.url,
                videoOptions = listOf(vOpt),
                selectedVideoQn = 80,
                seekPreview = spec,
            )

        assertEquals(spec, target.withBiliStreams(vOpt, null).seekPreview)
        val fallback =
            selectNextDecodeFallback(
                current = target,
                triedVideoUrls = emptySet(),
                triedAudioIds = emptySet(),
                isAudioError = false,
            )
        assertNotNull(fallback)
        assertEquals(spec, fallback!!.target.seekPreview)
    }

    // ==================== 4. Buffered Progress Clamping & Source Guards ====================

    @Test
    fun resolveBufferedPositionMsClampsQuantizesAndDisablesLocalOfflineLiveAndMvc() {
        // Online stream: quantizes down to 500ms step and clamps to durationMs
        assertEquals(
            12_500L,
            resolveBufferedPositionMs(
                rawBufferedMs = 12_890L,
                durationMs = 60_000L,
                isLive = false,
                isLocalPlayback = false,
                isMvc = false,
            ),
        )
        // Snaps cleanly to exact durationMs when buffered reaches end
        assertEquals(
            60_320L,
            resolveBufferedPositionMs(
                rawBufferedMs = 65_000L,
                durationMs = 60_320L,
                isLive = false,
                isLocalPlayback = false,
                isMvc = false,
            ),
        )
        // Non-positive raw / duration returns 0L
        assertEquals(0L, resolveBufferedPositionMs(-100L, 60_000L, false, false, false))
        assertEquals(0L, resolveBufferedPositionMs(10_000L, 0L, false, false, false))
        // Disabled on live, local/offline, and 3D MVC
        assertEquals(0L, resolveBufferedPositionMs(20_000L, 60_000L, isLive = true, isLocalPlayback = false, isMvc = false))
        assertEquals(0L, resolveBufferedPositionMs(20_000L, 60_000L, isLive = false, isLocalPlayback = true, isMvc = false))
        assertEquals(0L, resolveBufferedPositionMs(20_000L, 60_000L, isLive = false, isLocalPlayback = false, isMvc = true))

        // Local/offline URL detector
        assertTrue(isLocalOrOfflinePlaybackUrl(Kind.LOCAL, "https://ignored"))
        assertTrue(isLocalOrOfflinePlaybackUrl(Kind.OFFLINE, "https://ignored"))
        assertTrue(isLocalOrOfflinePlaybackUrl(Kind.EMBY, "file:///sdcard/movie.mkv"))
        assertTrue(isLocalOrOfflinePlaybackUrl(Kind.LINK, "content://media/external/video/1"))
        assertTrue(isLocalOrOfflinePlaybackUrl(Kind.LINK, "/data/user/0/cache/a.mp4"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.EMBY, "https://emby.local/Videos/1/stream.mkv"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.JELLYFIN, "https://jf.local/Videos/1/stream"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.BILI, "https://upos.bilivideo.com/a.m4s"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.SMB, "smb://nas/movies/a.mkv"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.DAV, "https://dav.local/a.mkv"))
        assertFalse(isLocalOrOfflinePlaybackUrl(Kind.PLUGIN, "https://rr1---sn.googlevideo.com/videoplayback"))

        // Fraction clamp
        assertEquals(0f, computeBufferedTrackFraction(0L, 60_000L), 1e-6f)
        assertEquals(0f, computeBufferedTrackFraction(10_000L, 0L), 1e-6f)
        assertEquals(0.5f, computeBufferedTrackFraction(30_000L, 60_000L), 1e-6f)
        assertEquals(1f, computeBufferedTrackFraction(90_000L, 60_000L), 1e-6f)
    }

    // ==================== 5. Preview Card Sizing, Clamping, Chapters & Fallback Guard ====================

    @Test
    fun timelinePreviewCardAspectClampingFallbackAndChapterMatching() {
        // 16:9 -> 168 / 1.7778 = 94.5 dp
        val hd = computeTimelinePreviewCardSize(320, 180)
        assertEquals(168f, hd.widthDp, 0.01f)
        assertEquals(94.5f, hd.heightDp, 0.1f)

        // 2.39:1 scope -> ~70.35 dp (within [70, 112])
        val scope = computeTimelinePreviewCardSize(320, 134)
        assertTrue(scope.heightDp in 70f..71f)

        // 2.76:1 ultra-panavision -> clamped at min 70 dp
        val ultra = computeTimelinePreviewCardSize(320, 116)
        assertEquals(70f, ultra.heightDp, 0.01f)

        // 4:3 & 9:16 portrait -> clamped at max 112 dp
        assertEquals(112f, computeTimelinePreviewCardSize(320, 240).heightDp, 0.01f)
        assertEquals(112f, computeTimelinePreviewCardSize(180, 320).heightDp, 0.01f)

        // Invalid dimensions -> default 95 dp
        assertEquals(95f, computeTimelinePreviewCardSize(0, 0).heightDp, 0.01f)
        assertEquals(95f, computeTimelinePreviewCardSize(-320, 180).heightDp, 0.01f)

        // No-image / live / zero-duration fallback predicate -> pure time pill
        assertFalse(shouldRenderSeekPreviewThumbnail(hasPreviewImage = false, isLive = false, durationMs = 60_000L))
        assertFalse(shouldRenderSeekPreviewThumbnail(hasPreviewImage = true, isLive = true, durationMs = 60_000L))
        assertFalse(shouldRenderSeekPreviewThumbnail(hasPreviewImage = true, isLive = false, durationMs = 0L))
        assertTrue(shouldRenderSeekPreviewThumbnail(hasPreviewImage = true, isLive = false, durationMs = 60_000L))

        // Horizontal clamping inside barWidth
        assertEquals(8, computePreviewCardLeftPx(centerXPx = 0f, cardWidthPx = 168, containerWidthPx = 700, marginPx = 8))
        assertEquals(524, computePreviewCardLeftPx(centerXPx = 700f, cardWidthPx = 168, containerWidthPx = 700, marginPx = 8))
        assertEquals(266, computePreviewCardLeftPx(centerXPx = 350f, cardWidthPx = 168, containerWidthPx = 700, marginPx = 8))

        // Chapter title resolution skips generic unnamed placeholders
        val chapters =
            listOf(
                Chapter("第 1 章", 0L),
                Chapter("序幕：星海", 30_000L),
                Chapter("Chapter 3", 90_000L),
                Chapter("高潮决战", 180_000L),
            )
        assertNull(resolvePreviewChapterTitle(10_000L, chapters))
        assertEquals("序幕：星海", resolvePreviewChapterTitle(45_000L, chapters))
        assertNull(resolvePreviewChapterTitle(100_000L, chapters))
        assertEquals("高潮决战", resolvePreviewChapterTitle(200_000L, chapters))
        assertNull(resolvePreviewChapterTitle(10_000L, emptyList()))
    }

    @Test
    fun resolveSeekPreviewRequestKeyQuantizesContinuousScrubIntoDiscreteCells() {
        val grid =
            SeekPreviewSpec.SpriteGrid(
                tileWidth = 10,
                tileHeight = 10,
                cellWidth = 160,
                cellHeight = 90,
                intervalMs = 10_000L,
                thumbnailCount = 150,
                sheetUrlTemplate = "https://jf.local/Videos/1/Trickplay/320/{index}.jpg",
            )
        // Continuous 60-90Hz scrub ticks within the same 10-second cell collapse to ONE discrete key
        val k1 = resolveSeekPreviewRequestKey(12_100L, grid, null, 1_500_000L)
        val k2 = resolveSeekPreviewRequestKey(12_116L, grid, null, 1_500_000L)
        val k3 = resolveSeekPreviewRequestKey(19_950L, grid, null, 1_500_000L)
        val kNext = resolveSeekPreviewRequestKey(20_050L, grid, null, 1_500_000L)
        assertEquals("sp:0:1:0", k1)
        assertEquals(k1, k2)
        assertEquals(k1, k3)
        assertEquals("sp:0:2:0", kNext)

        // BIF document quantizes by frame index
        val bifBytes =
            buildSyntheticBif(
                frames = listOf(0L to fakeJpeg(1), 10L to fakeJpeg(2), 20L to fakeJpeg(3)),
            )
        val bifDoc = parseFullBif(bifBytes)!!
        assertEquals("bif:1", resolveSeekPreviewRequestKey(12_000L, null, bifDoc, 60_000L))
        assertEquals("bif:1", resolveSeekPreviewRequestKey(19_999L, null, bifDoc, 60_000L))
        assertEquals("bif:2", resolveSeekPreviewRequestKey(20_000L, null, bifDoc, 60_000L))

        // Before async metadata arrives, coarse 1-second buckets prevent 60Hz starvation
        assertEquals("ms:12", resolveSeekPreviewRequestKey(12_010L, null, null, 60_000L))
        assertEquals("ms:12", resolveSeekPreviewRequestKey(12_990L, null, null, 60_000L))
        assertEquals("ms:13", resolveSeekPreviewRequestKey(13_000L, null, null, 60_000L))

        // BottomCenter-pinned Y offsets keep the Mini progress bar rock-solid (zero jump) when an
        // async preview thumbnail fades in directly above it across ALL 4 spatial anchors
        assertEquals(
            80f,
            resolveGestureHudBottomPinnedOffsetYDp(
                GestureHudPlacement(GestureHudAnchor.BELOW_SCREEN, 14f, 28f, GestureHudAvoidance.NONE)
            ),
            0.01f,
        )
        assertEquals(
            2f,
            resolveGestureHudBottomPinnedOffsetYDp(
                GestureHudPlacement(GestureHudAnchor.ABOVE_BOTTOM_BAR, 2f, 42f, GestureHudAvoidance.SHIFTED_ABOVE_BOTTOM_BAR)
            ),
            0.01f,
        )
        assertEquals(
            -10f,
            resolveGestureHudBottomPinnedOffsetYDp(
                GestureHudPlacement(GestureHudAnchor.ABOVE_SCREEN, -10f, 36f, GestureHudAvoidance.LIFTED_OVER_ABOVE_DANMAKU)
            ),
            0.01f,
        )
        assertEquals(
            33f,
            resolveGestureHudBottomPinnedOffsetYDp(
                GestureHudPlacement(GestureHudAnchor.CENTER_SCREEN, 0f, 24f, GestureHudAvoidance.NONE)
            ),
            0.01f,
        )

        // ABOVE_SCREEN HUD overlays and dims overhead 3D danmaku only while visible
        assertEquals(
            GESTURE_ABOVE_DANMAKU_DIM_ALPHA,
            resolveAboveScreenDanmakuAlphaMultiplier(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                hudVisible = true,
                aboveScreenDanmakuActive = true,
            ),
            0.001f,
        )
        assertEquals(
            1f,
            resolveAboveScreenDanmakuAlphaMultiplier(
                preferredPosition = GestureHudPosition.ABOVE_SCREEN,
                hudVisible = false,
                aboveScreenDanmakuActive = true,
            ),
            0.001f,
        )
        assertEquals(
            1f,
            resolveAboveScreenDanmakuAlphaMultiplier(
                preferredPosition = GestureHudPosition.BELOW_SCREEN,
                hudVisible = true,
                aboveScreenDanmakuActive = true,
            ),
            0.001f,
        )
    }
}

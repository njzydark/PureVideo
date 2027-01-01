package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.player.refreshPlaybackTarget
import dev.njzy.purevideo.ui.SkipSegment
import dev.njzy.purevideo.ui.detectActiveSkipSegment
import dev.njzy.purevideo.ui.resolveNamedIntroStartCapMs
import dev.njzy.purevideo.ui.resolveSkipSegments
import dev.njzy.purevideo.ui.shouldSkipOutroAdvanceToNextEpisode
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MediaSkipSegmentsTest {

    private data class RawHttpRequest(
        val method: String,
        val target: String,
        val headers: Map<String, String>,
        val body: String,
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
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
        val bodyChars = CharArray(contentLength)
        var read = 0
        while (read < contentLength) {
            val n = reader.read(bodyChars, read, contentLength - read)
            if (n <= 0) break
            read += n
        }
        return RawHttpRequest(method, target, headers, String(bodyChars, 0, read))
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

    private fun writeHttp(
        out: OutputStream,
        status: String,
        body: String = "",
        contentType: String = "application/json",
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head =
            buildString {
                append("HTTP/1.1 ").append(status).append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(bytes.size).append("\r\n")
                append("Connection: close\r\n\r\n")
            }
        out.write(head.toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) out.write(bytes)
        out.flush()
    }

    // ==================== 1. Emby Chapters & Series ProviderIds Backfill ====================

    @Test
    fun parseEmbyChaptersExtractsMarkersFallbackNamesAndThumbnails() {
        val itemJson =
            JSONObject(
                """{
                    "Id": "ep_42",
                    "Chapters": [
                        {"Name": "Previously", "StartPositionTicks": 0, "MarkerType": "RecapStart", "ImageTag": "tag0"},
                        {"Name": "", "StartPositionTicks": 300000000, "MarkerType": "RecapEnd"},
                        {"Name": "Opening", "StartPositionTicks": 350000000, "MarkerType": "IntroStart"},
                        {"Name": null, "StartPositionTicks": 1250000000, "MarkerType": "IntroEnd"},
                        {"Name": "Ending", "StartPositionTicks": 12600000000, "MarkerType": "CreditsStart"}
                    ]
                }"""
            )

        val chapters = parseEmbyChapters("https://emby.local/emby/", "ep_42", itemJson)
        assertEquals(5, chapters.size)
        assertEquals("Previously", chapters[0].name)
        assertEquals(0L, chapters[0].at)
        assertEquals("RecapStart", chapters[0].markerType)
        assertEquals("https://emby.local/emby/Items/ep_42/Images/Chapter/0?maxWidth=360&tag=tag0", chapters[0].art)

        assertEquals("第 2 章", chapters[1].name)
        assertEquals(30_000L, chapters[1].at)
        assertEquals("RecapEnd", chapters[1].markerType)
        assertEquals("https://emby.local/emby/Items/ep_42/Images/Chapter/1?maxWidth=360", chapters[1].art)

        assertEquals("IntroStart", chapters[2].markerType)
        assertEquals(35_000L, chapters[2].at)

        assertEquals("第 4 章", chapters[3].name)
        assertEquals("IntroEnd", chapters[3].markerType)
        assertEquals(125_000L, chapters[3].at)

        assertEquals("CreditsStart", chapters[4].markerType)
        assertEquals(1_260_000L, chapters[4].at)
    }

    @Test
    fun embyPlayBackfillsChaptersAndCachesSeriesProviderIdsWhileIgnoringEpisodeIds() {
        clearEmbySeriesProviderIdsCache()
        val seenTargets = CopyOnWriteArrayList<String>()
        val seriesFetches = AtomicInteger(0)
        val server =
            startMockServer { req, out ->
                seenTargets += "${req.method} ${req.target}"
                when {
                    req.target.startsWith("/Users/u1/Items/ep101") -> {
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "ep101",
                                "Type": "Episode",
                                "SeriesId": "ser1",
                                "SeasonId": "sea1",
                                "ParentIndexNumber": 1,
                                "IndexNumber": 1,
                                "Name": "第一集",
                                "RunTimeTicks": 14400000000,
                                "ProviderIds": {"Imdb": "tt9999999", "Tmdb": "8888888"},
                                "MediaSources": [{"Id": "ms1", "Container": "mkv", "Path": "/media/s01e01.mkv", "Size": 1048576}],
                                "Chapters": [
                                    {"Name": "Intro", "StartPositionTicks": 150000000, "MarkerType": "IntroStart"},
                                    {"Name": "Main", "StartPositionTicks": 1050000000, "MarkerType": "IntroEnd"},
                                    {"Name": "Credits", "StartPositionTicks": 13200000000, "MarkerType": "CreditsStart"}
                                ]
                            }""",
                        )
                    }
                    req.target.startsWith("/Users/u1/Items/ep102") -> {
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "ep102",
                                "Type": "Episode",
                                "SeriesId": "ser1",
                                "SeasonId": "sea1",
                                "ParentIndexNumber": 1,
                                "IndexNumber": 2,
                                "Name": "第二集",
                                "RunTimeTicks": 14400000000,
                                "ProviderIds": {"Imdb": "tt7777777"},
                                "MediaSources": [{"Id": "ms2", "Container": "mkv", "Path": "/media/s01e02.mkv", "Size": 1048576}],
                                "Chapters": []
                            }""",
                        )
                    }
                    req.target.startsWith("/Users/u1/Items/ser1") -> {
                        seriesFetches.incrementAndGet()
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "ser1",
                                "Type": "Series",
                                "Name": "梦响年代",
                                "ProviderIds": {"imdb": "TT32550101", "TMDB": "254321"}
                            }""",
                        )
                    }
                    req.target.startsWith("/Users/u1/Items/mv201") -> {
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "mv201",
                                "Type": "Movie",
                                "Name": "星际穿越",
                                "ProviderIds": {"Imdb": "tt0816692", "Tmdb": "157336"},
                                "MediaSources": [{"Id": "ms_mv", "Container": "mkv", "Path": "/media/interstellar.mkv", "Size": 2048576}]
                            }""",
                        )
                    }
                    req.target.startsWith("/Users/u1/Items/ep_broken_series") -> {
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "ep_broken_series",
                                "Type": "Episode",
                                "SeriesId": "ser_500",
                                "ParentIndexNumber": 1,
                                "IndexNumber": 3,
                                "MediaSources": [{"Id": "ms3", "Container": "mkv", "Path": "/media/s01e03.mkv"}]
                            }""",
                        )
                    }
                    req.target.startsWith("/Users/u1/Items/ser_500") -> {
                        writeHttp(out, "500 Internal Server Error", "boom")
                    }
                    req.target.contains("/PlaybackInfo") -> {
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "PlaySessionId": "ps_emby_1",
                                "MediaSources": [{"Id": "ms1", "Container": "mkv", "DirectStreamUrl": "/Videos/ep101/stream.mkv?Static=true"}]
                            }""",
                        )
                    }
                    req.target.startsWith("/Shows/ser1/Seasons") -> {
                        writeHttp(out, "200 OK", """{"Items": [{"Id": "sea1", "Name": "第 1 季", "IndexNumber": 1}]}""")
                    }
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val embySrc = SourceInstance(Kind.EMBY, "Emby", base, "alice", "tok_e", "u1")
            val listEntry = Entry(id = "ep101", name = "第一集", itemType = "Episode", seriesId = "ser1", chapters = emptyList())
            val ep2Entry =
                Entry(
                    id = "ep102",
                    name = "第二集",
                    itemType = "Episode",
                    seriesId = "ser1",
                    chapters = listOf(Chapter("Existing OP", 10_000L, markerType = "IntroStart")),
                )

            // 1. Episode 1 backfills chapters + reads Series ProviderIds (NOT episode's own tt9999999!)
            val target1 = Emby(embySrc).play(listEntry, knownQueue = listOf(listEntry, ep2Entry))
            assertEquals(3, target1.item.chapters.size)
            assertEquals("IntroStart", target1.item.chapters[0].markerType)
            assertEquals(15_000L, target1.item.chapters[0].at)
            assertEquals("IntroEnd", target1.item.chapters[1].markerType)
            assertEquals(105_000L, target1.item.chapters[1].at)
            assertEquals("CreditsStart", target1.item.chapters[2].markerType)
            assertEquals(1_320_000L, target1.item.chapters[2].at)
            assertTrue("Emby must not populate Jellyfin skipSegments", target1.skipSegments.isEmpty())
            assertTrue(
                "Emby must never call Jellyfin MediaSegments/IntroSkipper endpoints",
                seenTargets.none { "/MediaSegments/" in it || "/IntroSkipperSegments" in it },
            )
            assertEquals(
                ExternalMediaIds(
                    imdbId = "tt32550101",
                    tmdbId = "254321",
                    isEpisode = true,
                    season = 1,
                    episode = 1,
                ),
                target1.externalIds,
            )
            assertEquals(1, seriesFetches.get())

            // 2. Episode 2 of the SAME Series hits memory cache -> zero additional /Items/ser1 requests!
            val target2 = Emby(embySrc).play(ep2Entry, knownQueue = listOf(listEntry, ep2Entry))
            assertEquals(1, target2.item.chapters.size)
            assertEquals("Existing OP", target2.item.chapters[0].name)
            assertEquals(
                ExternalMediaIds(
                    imdbId = "tt32550101",
                    tmdbId = "254321",
                    isEpisode = true,
                    season = 1,
                    episode = 2,
                ),
                target2.externalIds,
            )
            assertEquals("Second episode in same series must reuse cached Series ProviderIds", 1, seriesFetches.get())

            // 3. Movie reads ProviderIds directly from full item with isEpisode=false
            val movieTarget = Emby(embySrc).play(Entry("mv201", "星际穿越", itemType = "Movie"))
            assertEquals(
                ExternalMediaIds(
                    imdbId = "tt0816692",
                    tmdbId = "157336",
                    isEpisode = false,
                ),
                movieTarget.externalIds,
            )

            // 4. Series endpoint 500 degrades silently to externalIds = null without failing play()
            val brokenTarget =
                Emby(embySrc).play(Entry("ep_broken_series", "第三集", itemType = "Episode", seriesId = "ser_500"))
            assertNull(brokenTarget.externalIds)
            assertTrue(brokenTarget.url.isNotBlank())
        } finally {
            server.close()
        }
    }

    // ==================== 2. Jellyfin 10.10+ MediaSegments & Legacy Intro Skipper Parsing ====================

    @Test
    fun parseJellyfinMediaSegmentsMapsTypesFiltersInvalidAndToleratesMalformedInput() {
        val raw =
            """{
                "Items": [
                    {"Id": "s1", "Type": "Outro", "StartTicks": 12600000000, "EndTicks": 13500000000},
                    {"Id": "s2", "Type": "Intro", "StartTicks": 150000000, "EndTicks": 1050000000},
                    {"Id": "s3", "Type": "Recap", "StartTicks": 0, "EndTicks": 140000000},
                    {"Id": "s4", "Type": "Commercial", "StartTicks": 6000000000, "EndTicks": 6300000000},
                    {"Id": "s5", "Type": "Unknown", "StartTicks": 7000000000, "EndTicks": 7300000000},
                    {"Id": "s6", "Type": "Intro", "StartTicks": 10000000, "EndTicks": 40000000},
                    {"Id": "s7", "Type": "Intro", "StartTicks": 50000000, "EndTicks": 40000000},
                    {"Id": "s8", "Type": "Intro", "StartTicks": -10000, "EndTicks": 90000000},
                    {"Id": "s9", "Type": "Intro", "StartTicks": 150000000, "EndTicks": 1050000000}
                ],
                "TotalRecordCount": 9
            }"""

        val parsed = parseJellyfinMediaSegments(raw)
        assertEquals(3, parsed.size)

        assertEquals(SkipSegmentKind.RECAP, parsed[0].kind)
        assertEquals(0L, parsed[0].startMs)
        assertEquals(14_000L, parsed[0].endMs)
        assertEquals("跳过前情提要", parsed[0].label)
        assertEquals("jellyfin_media_segments", parsed[0].source)

        assertEquals(SkipSegmentKind.INTRO, parsed[1].kind)
        assertEquals(15_000L, parsed[1].startMs)
        assertEquals(105_000L, parsed[1].endMs)
        assertEquals("跳过片头", parsed[1].label)

        assertEquals(SkipSegmentKind.OUTRO, parsed[2].kind)
        assertEquals(1_260_000L, parsed[2].startMs)
        assertEquals(1_350_000L, parsed[2].endMs)
        assertEquals("跳过片尾", parsed[2].label)

        assertTrue(parseJellyfinMediaSegments("").isEmpty())
        assertTrue(parseJellyfinMediaSegments("<html>404</html>").isEmpty())
        assertTrue(parseJellyfinMediaSegments("""{"Items":[]}""").isEmpty())
        assertTrue(parseJellyfinMediaSegments("""{"Items":[{"Type":"Intro","StartTicks":null,"EndTicks":"bad"}]}""").isEmpty())
    }

    @Test
    fun parseJellyfinIntroSkipperSegmentsHandlesStandardAliasesValidFlagAndMalformedInput() {
        val standard =
            """{
                "Introduction": {"EpisodeId": "e1", "Valid": true, "IntroStart": 12.25, "IntroEnd": 102.75},
                "Recap": {"EpisodeId": "e1", "Valid": true, "IntroStart": 0.0, "IntroEnd": 11.5},
                "Credits": {"EpisodeId": "e1", "Valid": true, "IntroStart": 1280.5, "IntroEnd": 1370.0}
            }"""
        val segs1 = parseJellyfinIntroSkipperSegments(standard)
        assertEquals(3, segs1.size)
        assertEquals(SkipSegmentKind.RECAP, segs1[0].kind)
        assertEquals(0L, segs1[0].startMs)
        assertEquals(11_500L, segs1[0].endMs)
        assertEquals("jellyfin_intro_skipper", segs1[0].source)

        assertEquals(SkipSegmentKind.INTRO, segs1[1].kind)
        assertEquals(12_250L, segs1[1].startMs)
        assertEquals(102_750L, segs1[1].endMs)

        assertEquals(SkipSegmentKind.OUTRO, segs1[2].kind)
        assertEquals(1_280_500L, segs1[2].startMs)
        assertEquals(1_370_000L, segs1[2].endMs)

        val aliases =
            """{
                "Intro": {"Start": 20.0, "End": 110.0},
                "Recap": {"Valid": false, "Start": 0.0, "End": 18.0},
                "Outro": {"Start": 1200.0, "End": 1203.0}
            }"""
        val segs2 = parseJellyfinIntroSkipperSegments(aliases)
        assertEquals(1, segs2.size)
        assertEquals(SkipSegmentKind.INTRO, segs2[0].kind)
        assertEquals(20_000L, segs2[0].startMs)
        assertEquals(110_000L, segs2[0].endMs)

        assertTrue(parseJellyfinIntroSkipperSegments("").isEmpty())
        assertTrue(parseJellyfinIntroSkipperSegments("not-json").isEmpty())
        assertTrue(parseJellyfinIntroSkipperSegments("{}").isEmpty())
    }

    @Test
    fun jellyfinPlayPrefersOfficialMediaSegmentsFallsBackToIntroSkipperAndPreservesExternalIds() {
        clearEmbySeriesProviderIdsCache()
        val requests = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        val server =
            startMockServer { req, out ->
                requests += req.target to req.headers
                when {
                    req.target.startsWith("/Users/u1/Items/jf_official") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Id":"jf_official","Type":"Episode","SeriesId":"jf_ser1","ParentIndexNumber":1,"IndexNumber":1,"MediaSources":[{"Id":"ms1","Container":"mkv","DirectStreamUrl":"/Videos/jf_official/stream.mkv"}]}""",
                        )
                    req.target.startsWith("/Users/u1/Items/jf_ser1") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Id":"jf_ser1","Type":"Series","ProviderIds":{"Imdb":"tt1234567","Tmdb":"765432"}}""",
                        )
                    req.target.startsWith("/Users/u1/Items/jf_legacy") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Id":"jf_legacy","Type":"Episode","MediaSources":[{"Id":"ms2","Container":"mkv","DirectStreamUrl":"/Videos/jf_legacy/stream.mkv"}]}""",
                        )
                    req.target.startsWith("/Users/u1/Items/jf_empty_404") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Id":"jf_empty_404","Type":"Episode","MediaSources":[{"Id":"ms3","Container":"mkv","DirectStreamUrl":"/Videos/jf_empty_404/stream.mkv"}]}""",
                        )
                    req.target.startsWith("/Users/u1/Items/jf_live") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Id":"jf_live","Type":"TvChannel","MediaSources":[{"Id":"ms4","Container":"ts","IsInfiniteStream":true,"DirectStreamUrl":"/Videos/jf_live/stream.ts"}]}""",
                        )
                    req.target.contains("/PlaybackInfo") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"PlaySessionId":"ps_jf","MediaSources":[{"Id":"ms1","Container":"mkv","DirectStreamUrl":"/Videos/v/stream.mkv"}]}""",
                        )
                    req.target == "/MediaSegments/jf_official" ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Items":[{"Type":"Intro","StartTicks":100000000,"EndTicks":950000000}]}""",
                        )
                    req.target == "/MediaSegments/jf_legacy" -> writeHttp(out, "404 Not Found", "{}")
                    req.target == "/Episode/jf_legacy/IntroSkipperSegments" ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Introduction":{"IntroStart":18.0,"IntroEnd":108.0},"Credits":{"IntroStart":1200.0,"IntroEnd":1290.0}}""",
                        )
                    req.target == "/MediaSegments/jf_empty_404" -> writeHttp(out, "200 OK", """{"Items":[]}""")
                    req.target == "/Episode/jf_empty_404/IntroSkipperSegments" -> writeHttp(out, "500 Internal Server Error", "err")
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val jfSrc = SourceInstance(Kind.JELLYFIN, "Jellyfin", base, "bob", "tok_jf", "u1")

            val officialTarget = Emby(jfSrc).play(Entry("jf_official", "EP1", itemType = "Episode"))
            assertEquals(1, officialTarget.skipSegments.size)
            assertEquals(SkipSegmentKind.INTRO, officialTarget.skipSegments[0].kind)
            assertEquals(10_000L, officialTarget.skipSegments[0].startMs)
            assertEquals(95_000L, officialTarget.skipSegments[0].endMs)
            assertEquals(
                ExternalMediaIds("tt1234567", "765432", isEpisode = true, season = 1, episode = 1),
                officialTarget.externalIds,
            )
            val officialReq = requests.firstOrNull { it.first == "/MediaSegments/jf_official" }
            assertNotNull(officialReq)
            assertEquals("tok_jf", officialReq!!.second["x-emby-token"])
            assertTrue(requests.none { it.first == "/Episode/jf_official/IntroSkipperSegments" })

            val legacyTarget = Emby(jfSrc).play(Entry("jf_legacy", "EP2", itemType = "Episode"))
            assertEquals(2, legacyTarget.skipSegments.size)
            assertEquals(18_000L, legacyTarget.skipSegments[0].startMs)
            assertEquals(1_200_000L, legacyTarget.skipSegments[1].startMs)
            assertTrue(requests.any { it.first == "/MediaSegments/jf_legacy" })
            assertTrue(requests.any { it.first == "/Episode/jf_legacy/IntroSkipperSegments" })

            val degradedTarget = Emby(jfSrc).play(Entry("jf_empty_404", "EP3", itemType = "Episode"))
            assertTrue(degradedTarget.skipSegments.isEmpty())
            assertTrue(degradedTarget.url.isNotBlank())

            requests.clear()
            val liveTarget = Emby(jfSrc).play(Entry("jf_live", "CCTV", itemType = "TvChannel"))
            assertTrue(liveTarget.skipSegments.isEmpty())
            assertNull(liveTarget.externalIds)
            assertTrue(requests.none { "/MediaSegments/" in it.first || "/IntroSkipperSegments" in it.first })

            val refreshed =
                refreshPlaybackTarget(
                    current = officialTarget,
                    embyFetcher = { src, item ->
                        PlaybackTarget(src, item, "http://127.0.0.1/new.mkv", skipSegments = emptyList(), externalIds = null)
                    },
                )
            assertEquals(officialTarget.skipSegments, refreshed.skipSegments)
            assertEquals(officialTarget.externalIds, refreshed.externalIds)
        } finally {
            server.close()
        }
    }

    // ==================== 3. Community DB Parsers (IntroDB & TheIntroDB v2) ====================

    @Test
    fun parseIntroDbSegmentsHandlesRealShowPayloadNullBoundsSecFallbackPostCreditsAndErrors() {
        val durationMs = 2_743_000L // 45:43

        // 1. Real《梦响年代》style payload (00:00–00:30.6 intro + 38:32–45:43 outro)
        val realShowJson =
            """{
                "imdb_id": "tt32550101",
                "season": 1,
                "episode": 1,
                "intro": {"start_sec": 0.0, "end_sec": 30.6, "start_ms": 0, "end_ms": 30600, "confidence": 1.0},
                "recap": null,
                "outro": {"start_sec": 2312.0, "end_sec": 2743.0, "start_ms": 2312000, "end_ms": 2743000, "confidence": 1.0}
            }"""
        val realSegs = parseIntroDbSegments(realShowJson, durationMs)
        assertEquals(2, realSegs.size)
        assertEquals(SkipSegmentKind.INTRO, realSegs[0].kind)
        assertEquals(0L, realSegs[0].startMs)
        assertEquals(30_600L, realSegs[0].endMs)
        assertEquals(COMMUNITY_SOURCE_INTRODB, realSegs[0].source)

        assertEquals(SkipSegmentKind.OUTRO, realSegs[1].kind)
        assertEquals(2_312_000L, realSegs[1].startMs)
        assertEquals(2_743_000L, realSegs[1].endMs)

        // 2. Full intro/recap/outro with start_ms=null, start_sec/end_sec fallback, and outro.end_ms=null
        val mixedJson =
            """{
                "recap": {"start_ms": null, "end_ms": 25000},
                "intro": {"start_sec": 26.5, "end_sec": 88.25},
                "outro": {"start_ms": 2312000, "end_ms": null}
            }"""
        val mixedWithDuration = parseIntroDbSegments(mixedJson, durationMs)
        assertEquals(3, mixedWithDuration.size)
        assertEquals(SkipSegmentKind.RECAP, mixedWithDuration[0].kind)
        assertEquals(0L, mixedWithDuration[0].startMs)
        assertEquals(25_000L, mixedWithDuration[0].endMs)
        assertEquals(SkipSegmentKind.INTRO, mixedWithDuration[1].kind)
        assertEquals(26_500L, mixedWithDuration[1].startMs)
        assertEquals(88_250L, mixedWithDuration[1].endMs)
        assertEquals(SkipSegmentKind.OUTRO, mixedWithDuration[2].kind)
        assertEquals(2_312_000L, mixedWithDuration[2].startMs)
        assertEquals(durationMs, mixedWithDuration[2].endMs)

        // When durationMs == 0L, outro.end_ms == null stays OPEN_ENDED_SKIP_SEGMENT_END_MS (-1L)
        val mixedDeferred = parseIntroDbSegments(mixedJson, durationMs = 0L)
        assertEquals(OPEN_ENDED_SKIP_SEGMENT_END_MS, mixedDeferred.last().endMs)

        // 3. post_credits sets outro.endMs so hasPostCredits activates cleanly even when outro.end_ms is null
        val postCreditsJson =
            """{
                "intro": {"start_ms": 0, "end_ms": 30600},
                "outro": {"start_ms": 2312000, "end_ms": null},
                "post_credits": {"start_ms": 2660000, "end_ms": 2743000}
            }"""
        val pcSegs = parseIntroDbSegments(postCreditsJson, durationMs)
        val pcOutro = pcSegs.first { it.kind == SkipSegmentKind.OUTRO }
        assertEquals(2_660_000L, pcOutro.endMs)
        val resolvedPcOutro = detectActiveSkipSegment(2_350_000L, durationMs, emptyList(), communitySegments = pcSegs)
        assertNotNull(resolvedPcOutro)
        assertTrue("post_credits must activate hasPostCredits=true", resolvedPcOutro!!.hasPostCredits)
        assertEquals(2_660_000L, resolvedPcOutro.targetMs)
        assertFalse(shouldSkipOutroAdvanceToNextEpisode(resolvedPcOutro, hasAutoNextCandidate = true))

        // 4. Short / invalid / 404 / malformed inputs degrade cleanly
        val invalidShort =
            """{
                "intro": {"start_ms": null, "end_ms": 3000},
                "recap": {"start_ms": 1000, "end_ms": 3500},
                "outro": {"start_ms": 2741000, "end_ms": null}
            }"""
        assertTrue(parseIntroDbSegments(invalidShort, durationMs).isEmpty())
        assertTrue(parseIntroDbSegments("", durationMs).isEmpty())
        assertTrue(parseIntroDbSegments("404 Not Found", durationMs).isEmpty())
        assertTrue(parseIntroDbSegments("""{"error":"not_found"}""", durationMs).isEmpty())
    }

    @Test
    fun parseTheIntroDbV2SegmentsHandlesRealShowPayloadNullBoundsCreditsAndDeferredDuration() {
        val durationMs = 2_743_000L // 45:43

        // Real《梦响年代》TheIntroDB v2 payload: intro.start_ms=null, credits.end_ms=null
        val realV2Json =
            """{
                "tmdb_id": 254321,
                "type": "tv",
                "season": 1,
                "episode": 1,
                "intro": [{"start_ms": null, "end_ms": 30600, "confidence": 1.0}],
                "recap": [],
                "credits": [{"start_ms": 2312000, "end_ms": null, "confidence": 1.0}],
                "preview": []
            }"""

        // 1. Parsed with durationMs = 0L (before ExoPlayer probes duration) -> credits keeps endMs = -1L
        val deferred = parseTheIntroDbV2Segments(realV2Json, durationMs = 0L)
        assertEquals(2, deferred.size)
        assertEquals(SkipSegmentKind.INTRO, deferred[0].kind)
        assertEquals(0L, deferred[0].startMs)
        assertEquals(30_600L, deferred[0].endMs)
        assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, deferred[0].source)

        assertEquals(SkipSegmentKind.OUTRO, deferred[1].kind)
        assertEquals(2_312_000L, deferred[1].startMs)
        assertEquals(OPEN_ENDED_SKIP_SEGMENT_END_MS, deferred[1].endMs)
        assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, deferred[1].source)

        // When resolveSkipSegments later receives actual durationMs, endMs = -1L automatically maps to durationMs - 1s!
        val resolvedDeferred = resolveSkipSegments(durationMs, emptyList(), communitySegments = deferred)
        assertEquals(2, resolvedDeferred.size)
        assertEquals(0L, resolvedDeferred[0].startMs)
        assertEquals(30_600L, resolvedDeferred[0].targetMs)
        assertEquals(SkipSegmentKind.OUTRO, resolvedDeferred[1].kind)
        assertEquals(2_312_000L, resolvedDeferred[1].startMs)
        assertEquals(2_742_000L, resolvedDeferred[1].targetMs)
        assertFalse(resolvedDeferred[1].hasPostCredits)

        // 2. Parsed with known durationMs -> credits endMs directly resolves to durationMs
        val materialized = parseTheIntroDbV2Segments(realV2Json, durationMs = durationMs)
        assertEquals(durationMs, materialized[1].endMs)

        // 3. Supports `outro[]` alias, rejects credits with null start_ms & short <= 3000ms
        val aliasJson =
            """{
                "recap": [{"start_ms": null, "end_ms": 18000}],
                "outro": [
                    {"start_ms": null, "end_ms": 2743000},
                    {"start_ms": 2741000, "end_ms": 2743000},
                    {"start_ms": 2400000, "end_ms": 2650000}
                ]
            }"""
        val aliasSegs = parseTheIntroDbV2Segments(aliasJson, durationMs)
        assertEquals(2, aliasSegs.size)
        assertEquals(SkipSegmentKind.RECAP, aliasSegs[0].kind)
        assertEquals(0L, aliasSegs[0].startMs)
        assertEquals(18_000L, aliasSegs[0].endMs)
        assertEquals(SkipSegmentKind.OUTRO, aliasSegs[1].kind)
        assertEquals(2_400_000L, aliasSegs[1].startMs)
        assertEquals(2_650_000L, aliasSegs[1].endMs)

        // 4. Malformed inputs degrade cleanly
        assertTrue(parseTheIntroDbV2Segments("", durationMs).isEmpty())
        assertTrue(parseTheIntroDbV2Segments("not-json", durationMs).isEmpty())
        assertTrue(parseTheIntroDbV2Segments("{}", durationMs).isEmpty())
    }

    @Test
    fun communityDualSourceMergeAsyncFetchPrivacyAndCacheWorkEndToEnd() {
        clearCommunitySkipDbCache()

        // 1. Pure merge: IntroDB wins on INTRO; TheIntroDB v2 complements missing OUTRO & RECAP
        val introDb =
            listOf(
                MediaSkipSegment(SkipSegmentKind.INTRO, 0L, 30_600L, "跳过片头", COMMUNITY_SOURCE_INTRODB),
            )
        val theIntroDbV2 =
            listOf(
                MediaSkipSegment(SkipSegmentKind.RECAP, 0L, 12_000L, "跳过前情提要", COMMUNITY_SOURCE_THEINTRODB_V2),
                MediaSkipSegment(SkipSegmentKind.INTRO, 500L, 31_000L, "跳过片头", COMMUNITY_SOURCE_THEINTRODB_V2),
                MediaSkipSegment(SkipSegmentKind.OUTRO, 2_312_000L, OPEN_ENDED_SKIP_SEGMENT_END_MS, "跳过片尾", COMMUNITY_SOURCE_THEINTRODB_V2),
            )
        val merged = mergeCommunitySkipSegments(introDb, theIntroDbV2)
        assertEquals(3, merged.size)
        val mergedIntro = merged.first { it.kind == SkipSegmentKind.INTRO }
        assertEquals(COMMUNITY_SOURCE_INTRODB, mergedIntro.source)
        assertEquals(30_600L, mergedIntro.endMs)
        val mergedRecap = merged.first { it.kind == SkipSegmentKind.RECAP }
        assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, mergedRecap.source)
        val mergedOutro = merged.first { it.kind == SkipSegmentKind.OUTRO }
        assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, mergedOutro.source)
        assertEquals(OPEN_ENDED_SKIP_SEGMENT_END_MS, mergedOutro.endMs)

        // 2. End-to-end async HTTP fetch with strict privacy + complementary merge + cache
        val received = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()
        val server =
            startMockServer { req, out ->
                received += req.target to req.headers
                when {
                    req.target == "/segments?imdb_id=tt32550101&season=1&episode=1" ->
                        // IntroDB returns INTRO only (no outro)
                        writeHttp(
                            out,
                            "200 OK",
                            """{"intro":{"start_ms":0,"end_ms":30600},"outro":null}""",
                        )
                    req.target == "/v2/media?tmdb_id=254321&season=1&episode=1" ->
                        // TheIntroDB v2 returns both intro + open-ended credits -> fills missing OUTRO!
                        writeHttp(
                            out,
                            "200 OK",
                            """{"intro":[{"start_ms":1000,"end_ms":32000}],"credits":[{"start_ms":2312000,"end_ms":null}]}""",
                        )
                    req.target == "/segments?imdb_id=tt0816692" ->
                        writeHttp(out, "404 Not Found", """{"error":"not found"}""")
                    req.target == "/v2/media?tmdb_id=157336" ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"credits":[{"start_ms":9720000,"end_ms":null}]}""",
                        )
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val epIds = ExternalMediaIds("TT32550101", "254321", isEpisode = true, season = 1, episode = 1)
            val first =
                runBlocking {
                    fetchCommunitySkipSegments(
                        externalIds = epIds,
                        durationMs = 0L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                    )
                }
            assertEquals(2, first.size)
            assertEquals(COMMUNITY_SOURCE_INTRODB, first[0].source)
            assertEquals(30_600L, first[0].endMs)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, first[1].source)
            assertEquals(OPEN_ENDED_SKIP_SEGMENT_END_MS, first[1].endMs)

            // Privacy assertion: only catalog IDs in query, zero auth/cookie headers
            assertEquals(2, received.size)
            for ((target, headers) in received) {
                assertFalse("Must never leak auth token", headers.containsKey("x-emby-token"))
                assertFalse("Must never leak authorization header", headers.containsKey("authorization"))
                assertFalse("Must never leak cookies", headers.containsKey("cookie"))
                assertFalse("Must never leak filenames", target.contains(".mkv", ignoreCase = true))
            }

            // Second call hits memory cache (zero new HTTP requests) and materializes open-ended outro for durationMs
            val cached =
                runBlocking {
                    fetchCommunitySkipSegments(
                        externalIds = epIds,
                        durationMs = 2_743_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                    )
                }
            assertEquals("Cached lookup must not fire extra HTTP requests", 2, received.size)
            assertEquals(2_743_000L, cached.first { it.kind == SkipSegmentKind.OUTRO }.endMs)

            // Movie lookup: IntroDB 404 silently falls back to TheIntroDB v2
            val movieIds = ExternalMediaIds("tt0816692", "157336", isEpisode = false)
            val movieSegs =
                runBlocking {
                    fetchCommunitySkipSegments(
                        externalIds = movieIds,
                        durationMs = 10_140_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                    )
                }
            assertEquals(1, movieSegs.size)
            assertEquals(SkipSegmentKind.OUTRO, movieSegs[0].kind)
            assertEquals(9_720_000L, movieSegs[0].startMs)
            assertEquals(10_140_000L, movieSegs[0].endMs)
            assertTrue(received.any { it.first == "/segments?imdb_id=tt0816692" })
            assertTrue(received.any { it.first == "/v2/media?tmdb_id=157336" })
        } finally {
            server.close()
        }
    }

    // ==================== 4. Corrupted MKV Chapters Guard + Tier 4 Fallback & Long Cold Open ====================

    @Test
    fun corruptedMkvChaptersAreFilteredAndSafelyFallbackToCommunityDb() {
        val durationMs = 2_743_000L // 45:43《梦响年代》
        val corruptedChapters =
            listOf(
                Chapter(name = "Recap", at = 0L),
                Chapter(name = "Credits", at = 2_600L), // corrupted 00:02.6 credits chapter!
            )

        // Local chapter layer MUST reject both corrupted segments
        assertTrue(resolveSkipSegments(durationMs, corruptedChapters).isEmpty())
        assertNull(detectActiveSkipSegment(1_000L, durationMs, corruptedChapters))
        assertNull(detectActiveSkipSegment(5_000L, durationMs, corruptedChapters))

        // With Tier 4 community DB fallback (from TheIntroDB v2 deferred endMs = -1L):
        val communitySegs =
            parseTheIntroDbV2Segments(
                """{
                    "intro": [{"start_ms": null, "end_ms": 30600}],
                    "credits": [{"start_ms": 2312000, "end_ms": null}]
                }""",
                durationMs = 0L,
            )

        val activeIntro =
            detectActiveSkipSegment(
                positionMs = 4_000L,
                durationMs = durationMs,
                chapters = corruptedChapters,
                communitySegments = communitySegs,
            )
        assertNotNull(activeIntro)
        assertEquals(SkipSegmentKind.INTRO, activeIntro!!.kind)
        assertEquals("跳过片头", activeIntro.label)
        assertEquals(0L, activeIntro.startMs)
        assertEquals(30_600L, activeIntro.targetMs)

        // Mid-episode -> nothing shown
        assertNull(
            detectActiveSkipSegment(
                positionMs = 600_000L,
                durationMs = durationMs,
                chapters = corruptedChapters,
                communitySegments = communitySegs,
            )
        )

        // Outro at 38:32–45:43 -> accurately detected!
        val activeOutro =
            detectActiveSkipSegment(
                positionMs = 2_320_000L,
                durationMs = durationMs,
                chapters = corruptedChapters,
                communitySegments = communitySegs,
            )
        assertNotNull(activeOutro)
        assertEquals(SkipSegmentKind.OUTRO, activeOutro!!.kind)
        assertEquals("跳过片尾", activeOutro.label)
        assertEquals(2_312_000L, activeOutro.startMs)
        assertEquals(2_742_000L, activeOutro.targetMs)
        assertFalse(activeOutro.hasPostCredits)
    }

    @Test
    fun longColdOpenIntroChapterAtNineMinutesIsRecognizedWithinDynamicCap() {
        val duration66Min = 66L * 60_000L // 3_960_000L (《杀人者的购物中心》S02E03)
        assertEquals(900_000L, resolveNamedIntroStartCapMs(duration66Min))
        assertEquals(630_000L, resolveNamedIntroStartCapMs(30L * 60_000L))
        assertEquals(360_000L, resolveNamedIntroStartCapMs(10L * 60_000L))
        assertEquals(360_000L, resolveNamedIntroStartCapMs(0L))

        val chapters =
            listOf(
                Chapter(name = "Prologue", at = 0L),
                Chapter(name = "Intro", at = 545_000L), // 09:05
                Chapter(name = "Part 1", at = 605_000L), // 10:05
                Chapter(name = "Credits", at = 3_780_000L), // 63:00
            )
        val active = detectActiveSkipSegment(555_000L, duration66Min, chapters)
        assertNotNull("09:05 cold-open Intro must be recognized on 66 min episode", active)
        assertEquals(SkipSegmentKind.INTRO, active!!.kind)
        assertEquals(545_000L, active.startMs)
        assertEquals(605_000L, active.targetMs)

        // Beyond 15 min cap (900_000L) is still rejected
        val tooLateChapters =
            listOf(
                Chapter(name = "Intro", at = 960_000L), // 16:00
                Chapter(name = "Part 2", at = 1_020_000L),
            )
        assertNull(detectActiveSkipSegment(970_000L, duration66Min, tooLateChapters))

        // On a 30-min episode (35% cap = 630s), an Intro at 12:00 (720s) is rejected
        val shortEpDuration = 30L * 60_000L
        val midEpisodeIntro =
            listOf(
                Chapter(name = "Intro", at = 720_000L),
                Chapter(name = "Act 2", at = 780_000L),
            )
        assertNull(detectActiveSkipSegment(730_000L, shortEpDuration, midEpisodeIntro))
    }

    // ==================== 5. Strict 4-Tier Priority Merge & Post-Credits Protection ====================

    @Test
    fun resolveSkipSegmentsEnforcesStrictFourTierPriorityAndPostCredits() {
        val durationMs = 1_440_000L
        val chapters =
            listOf(
                Chapter("Previously On", 0L, markerType = "RecapStart"),
                Chapter("Intro", 20_000L, markerType = "RecapEnd"),
                Chapter("OP", 22_000L, markerType = "IntroStart"),
                Chapter("Main", 112_000L, markerType = "IntroEnd"),
            )
        val mediaSegments =
            listOf(
                MediaSkipSegment(SkipSegmentKind.INTRO, 30_000L, 120_000L, "跳过片头", "jellyfin_media_segments"),
            )
        val communitySegments =
            listOf(
                MediaSkipSegment(SkipSegmentKind.INTRO, 5_000L, 60_000L, "跳过片头", COMMUNITY_SOURCE_INTRODB),
                MediaSkipSegment(SkipSegmentKind.RECAP, 0L, 15_000L, "跳过前情提要", COMMUNITY_SOURCE_INTRODB),
                MediaSkipSegment(SkipSegmentKind.OUTRO, 1_300_000L, 1_439_000L, "跳过片尾", COMMUNITY_SOURCE_THEINTRODB_V2),
            )

        // Tier 1 (mediaSegments) wins INTRO over Tier 2 & Tier 4
        assertNull(detectActiveSkipSegment(25_000L, durationMs, chapters, mediaSegments, communitySegments))
        val intro = detectActiveSkipSegment(35_000L, durationMs, chapters, mediaSegments, communitySegments)
        assertNotNull(intro)
        assertEquals(30_000L, intro!!.startMs)
        assertEquals(120_000L, intro.targetMs)

        // Tier 2 (RecapStart/RecapEnd) wins RECAP over Tier 4
        val recap = detectActiveSkipSegment(5_000L, durationMs, chapters, mediaSegments, communitySegments)
        assertNotNull(recap)
        assertEquals(SkipSegmentKind.RECAP, recap!!.kind)
        assertEquals(20_000L, recap.targetMs)

        // Tier 4 (communitySegments) fills missing OUTRO because Tiers 1–3 had no OUTRO
        val outro = detectActiveSkipSegment(1_310_000L, durationMs, chapters, mediaSegments, communitySegments)
        assertNotNull(outro)
        assertEquals(SkipSegmentKind.OUTRO, outro!!.kind)
        assertEquals(1_300_000L, outro.startMs)
        assertFalse(outro.hasPostCredits)

        // Tier 3 (valid named MKV chapters) still beats Tier 4 community DB!
        val validMkv =
            listOf(
                Chapter("片头曲", 25_000L),
                Chapter("正片", 115_000L),
                Chapter("片尾曲", 1_260_000L),
                Chapter("下集预告", 1_350_000L),
            )
        val mkvIntro = detectActiveSkipSegment(40_000L, durationMs, validMkv, communitySegments = communitySegments)
        assertEquals(25_000L, mkvIntro?.startMs)
        assertEquals(115_000L, mkvIntro?.targetMs)

        val mkvOutro = detectActiveSkipSegment(1_270_000L, durationMs, validMkv, communitySegments = communitySegments)
        assertNotNull(mkvOutro)
        assertTrue("90s post-credits preview must set hasPostCredits=true", mkvOutro!!.hasPostCredits)
        assertEquals(1_350_000L, mkvOutro.targetMs)
    }

    @Test
    fun postCreditsProtectionDecidesSeekVsNextEpisodeCleanly() {
        val durationMs = 1_440_000L

        val outroWithStinger =
            listOf(MediaSkipSegment(SkipSegmentKind.OUTRO, 1_260_000L, 1_350_000L, "跳过片尾"))
        val stingerSeg = detectActiveSkipSegment(1_280_000L, durationMs, emptyList(), outroWithStinger)!!
        assertTrue(stingerSeg.hasPostCredits)
        assertEquals(1_350_000L, stingerSeg.targetMs)
        assertFalse(shouldSkipOutroAdvanceToNextEpisode(stingerSeg, hasAutoNextCandidate = true))

        val outroAtEnd =
            listOf(MediaSkipSegment(SkipSegmentKind.OUTRO, 1_300_000L, 1_435_000L, "跳过片尾"))
        val endSeg = detectActiveSkipSegment(1_320_000L, durationMs, emptyList(), outroAtEnd)!!
        assertFalse(endSeg.hasPostCredits)
        assertTrue(shouldSkipOutroAdvanceToNextEpisode(endSeg, hasAutoNextCandidate = true))
        assertFalse(shouldSkipOutroAdvanceToNextEpisode(endSeg, hasAutoNextCandidate = false))

        val creditsPair =
            listOf(
                Chapter("Credits", 1_300_000L, markerType = "CreditsStart"),
                Chapter("Post-Credits", 1_395_000L, markerType = "CreditsEnd"),
            )
        val embyStinger = detectActiveSkipSegment(1_310_000L, durationMs, creditsPair)!!
        assertTrue(embyStinger.hasPostCredits)
        assertEquals(1_395_000L, embyStinger.targetMs)
        assertNull(detectActiveSkipSegment(1_400_000L, durationMs, creditsPair))

        val introOnly = SkipSegment("intro:0:90000", "跳过片头", 0L, 90_000L, SkipSegmentKind.INTRO, false)
        assertFalse(shouldSkipOutroAdvanceToNextEpisode(introOnly, hasAutoNextCandidate = true))
    }

    // ==================== 6. Progressive Emission, Partial-Failure Resilience, Retry & Next-Episode Prefetch ====================

    @Test
    fun communityFetchEmitsFasterSourceProgressivelyBeforeSlowerSourceCompletes() {
        clearCommunitySkipDbCache()
        val theIntroEmittedLatch = CountDownLatch(1)
        val introSawFirstEmission = AtomicBoolean(false)
        val server =
            startMockServer { req, out ->
                when (req.target) {
                    "/v2/media?tmdb_id=254321&season=1&episode=1" ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "recap": [{"start_ms": 0, "end_ms": 15000}],
                                "intro": [{"start_ms": 500, "end_ms": 31000}],
                                "credits": []
                            }""",
                        )
                    "/segments?imdb_id=tt32550101&season=1&episode=1" -> {
                        val released = theIntroEmittedLatch.await(3, TimeUnit.SECONDS)
                        introSawFirstEmission.set(released)
                        Thread.sleep(60)
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "intro": {"start_ms": 0, "end_ms": 30600},
                                "outro": {"start_ms": 2312000, "end_ms": 2743000}
                            }""",
                        )
                    }
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val epIds = ExternalMediaIds("tt32550101", "254321", isEpisode = true, season = 1, episode = 1)
            val emissions = CopyOnWriteArrayList<List<MediaSkipSegment>>()

            val result =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_743_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                        onProgress = { partial ->
                            emissions += partial
                            if (partial.any { it.source == COMMUNITY_SOURCE_THEINTRODB_V2 }) {
                                theIntroEmittedLatch.countDown()
                            }
                        },
                    )
                }

            assertTrue(
                "TheIntroDB v2 emission must arrive before IntroDB finishes responding",
                introSawFirstEmission.get(),
            )
            assertTrue(result.allSourcesCompleted)
            assertEquals("Expected 2 progressive emissions (fast source, then merged)", 2, emissions.size)

            // Emission 1: TheIntroDB v2 arrived immediately with RECAP + INTRO
            val first = emissions[0]
            assertEquals(2, first.size)
            assertEquals(SkipSegmentKind.RECAP, first[0].kind)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, first[0].source)
            assertEquals(SkipSegmentKind.INTRO, first[1].kind)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, first[1].source)
            assertEquals(31_000L, first[1].endMs)

            // Emission 2: IntroDB finished and upgraded INTRO + added OUTRO while preserving RECAP
            val second = emissions[1]
            assertEquals(3, second.size)
            assertEquals(SkipSegmentKind.INTRO, second[0].kind)
            assertEquals(COMMUNITY_SOURCE_INTRODB, second[0].source)
            assertEquals(0L, second[0].startMs)
            assertEquals(30_600L, second[0].endMs)
            assertEquals(SkipSegmentKind.RECAP, second[1].kind)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, second[1].source)
            assertEquals(SkipSegmentKind.OUTRO, second[2].kind)
            assertEquals(COMMUNITY_SOURCE_INTRODB, second[2].source)
            assertEquals(2_312_000L, second[2].startMs)
            assertEquals(2_743_000L, second[2].endMs)

            assertEquals(second, result.segments)
        } finally {
            server.close()
        }
    }

    @Test
    fun partialTransientFailureNeverPoisonsCacheAndRecoversMissingSourceWithoutRefetchingHealthySource() {
        clearCommunitySkipDbCache()
        val introHits = AtomicInteger(0)
        val theIntroHits = AtomicInteger(0)
        val server =
            startMockServer { req, out ->
                when (req.target) {
                    "/segments?imdb_id=tt32550101&season=1&episode=1" -> {
                        when (val hit = introHits.incrementAndGet()) {
                            1 -> writeHttp(out, "503 Service Unavailable", """{"error":"busy"}""")
                            2 -> writeHttp(out, "429 Too Many Requests", """{"error":"rate_limited"}""")
                            else ->
                                writeHttp(
                                    out,
                                    "200 OK",
                                    """{
                                        "intro": {"start_ms": 0, "end_ms": 30600},
                                        "outro": {"start_ms": 2312000, "end_ms": 2743000}
                                    }""",
                                )
                        }
                    }
                    "/v2/media?tmdb_id=254321&season=1&episode=1" -> {
                        theIntroHits.incrementAndGet()
                        writeHttp(
                            out,
                            "200 OK",
                            """{"intro": [{"start_ms": null, "end_ms": 30600}], "credits": []}""",
                        )
                    }
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val epIds = ExternalMediaIds("tt32550101", "254321", isEpisode = true, season = 1, episode = 1)

            // Call 1: IntroDB fails 503 then 429; TheIntroDB v2 succeeds with [INTRO] only
            val call1 =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_743_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertEquals(1, call1.segments.size)
            assertEquals(SkipSegmentKind.INTRO, call1.segments[0].kind)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, call1.segments[0].source)
            assertFalse("Transient failure on IntroDB must report allSourcesCompleted=false", call1.allSourcesCompleted)
            assertEquals("IntroDB must attempt once + 1 backoff retry", 2, introHits.get())
            assertEquals("TheIntroDB v2 must be fetched once", 1, theIntroHits.get())

            // Call 2: TheIntroDB v2 is served from per-source cache (0 HTTP calls), IntroDB recovers with [INTRO, OUTRO]
            val call2Progress = CopyOnWriteArrayList<List<MediaSkipSegment>>()
            val call2 =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_743_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                        onProgress = { call2Progress += it },
                    )
                }
            assertEquals("Healthy TheIntroDB v2 must come from cache with ZERO new HTTP requests", 1, theIntroHits.get())
            assertEquals("Only missing IntroDB should be retried", 3, introHits.get())
            assertTrue("Call 2 must complete cleanly once IntroDB succeeds", call2.allSourcesCompleted)
            assertEquals(2, call2.segments.size)
            assertEquals(SkipSegmentKind.INTRO, call2.segments[0].kind)
            assertEquals(COMMUNITY_SOURCE_INTRODB, call2.segments[0].source)
            assertEquals(SkipSegmentKind.OUTRO, call2.segments[1].kind)
            assertEquals(COMMUNITY_SOURCE_INTRODB, call2.segments[1].source)
            assertEquals("Should emit cached TheIntroDB v2 first, then merged IntroDB result", 2, call2Progress.size)
            assertEquals(COMMUNITY_SOURCE_THEINTRODB_V2, call2Progress[0].single().source)
            assertEquals(2, call2Progress[1].size)

            // Call 3: Both sources are now hot in per-source caches -> ZERO HTTP requests to either source
            val call3 =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_743_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertEquals("Call 3 must make zero requests to IntroDB", 3, introHits.get())
            assertEquals("Call 3 must make zero requests to TheIntroDB v2", 1, theIntroHits.get())
            assertTrue(call3.allSourcesCompleted)
            assertEquals(call2.segments, call3.segments)
        } finally {
            server.close()
        }
    }

    @Test
    fun singleRetryWithinOneCallRecoversFromTransient503() {
        clearCommunitySkipDbCache()
        val introHits = AtomicInteger(0)
        val server =
            startMockServer { req, out ->
                when (req.target) {
                    "/segments?imdb_id=tt32550101&season=1&episode=2" -> {
                        if (introHits.incrementAndGet() == 1) {
                            writeHttp(out, "503 Service Unavailable", """{"error":"upstream"}""")
                        } else {
                            writeHttp(
                                out,
                                "200 OK",
                                """{
                                    "intro": {"start_ms": 0, "end_ms": 30600},
                                    "outro": {"start_ms": 2300000, "end_ms": 2700000}
                                }""",
                            )
                        }
                    }
                    "/v2/media?tmdb_id=254321&season=1&episode=2" ->
                        writeHttp(out, "200 OK", """{"intro": [], "credits": []}""")
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val epIds = ExternalMediaIds("tt32550101", "254321", isEpisode = true, season = 1, episode = 2)

            val res =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_700_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertEquals(2, introHits.get())
            assertTrue(res.allSourcesCompleted)
            assertEquals(2, res.segments.size)
            assertEquals(SkipSegmentKind.INTRO, res.segments[0].kind)
            assertEquals(SkipSegmentKind.OUTRO, res.segments[1].kind)
            assertEquals(COMMUNITY_SOURCE_INTRODB, res.segments[0].source)
            assertEquals(COMMUNITY_SOURCE_INTRODB, res.segments[1].source)

            // Subsequent lookup is served from cache
            val cached =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        durationMs = 2_700_000L,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertEquals(2, introHits.get())
            assertTrue(cached.allSourcesCompleted)
            assertEquals(res.segments, cached.segments)
        } finally {
            server.close()
        }
    }

    @Test
    fun definitive404IsCachedWithoutRetryOrRepeatRequests() {
        clearCommunitySkipDbCache()
        val introHits = AtomicInteger(0)
        val theIntroHits = AtomicInteger(0)
        val server =
            startMockServer { req, out ->
                when (req.target) {
                    "/segments?imdb_id=tt0000404&season=1&episode=9" -> {
                        introHits.incrementAndGet()
                        writeHttp(out, "404 Not Found", """{"error":"not_found"}""")
                    }
                    "/v2/media?tmdb_id=404404&season=1&episode=9" -> {
                        theIntroHits.incrementAndGet()
                        writeHttp(out, "404 Not Found", """{"error":"not_found"}""")
                    }
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val epIds = ExternalMediaIds("tt0000404", "404404", isEpisode = true, season = 1, episode = 9)

            val first =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertTrue(first.segments.isEmpty())
            assertTrue("Definitive 404 must complete without retry", first.allSourcesCompleted)
            assertEquals(1, introHits.get())
            assertEquals(1, theIntroHits.get())

            val second =
                runBlocking {
                    fetchCommunitySkipSegmentsDetailed(
                        externalIds = epIds,
                        introDbBaseUrl = base,
                        theIntroDbV2BaseUrl = "$base/v2",
                        retryDelayMs = 10L,
                    )
                }
            assertTrue(second.segments.isEmpty())
            assertTrue(second.allSourcesCompleted)
            assertEquals("Cached 404 must fire zero repeat requests to IntroDB", 1, introHits.get())
            assertEquals("Cached 404 must fire zero repeat requests to TheIntroDB v2", 1, theIntroHits.get())
        } finally {
            server.close()
        }
    }

    @Test
    fun deriveNextEpisodeExternalIdsCoversSameSeasonCrossSeasonSkippedFallbackAndInvalidCases() {
        val baseIds = ExternalMediaIds("tt32550101", "254321", isEpisode = true, season = 1, episode = 1)
        val ep1 = Entry(id = "ep1", name = "第一集", subtitle = "S01E01", itemType = "Episode", seriesId = "ser1")

        // 1. Same-season S01E01 -> S01E02 from subtitle
        val ep2 = Entry(id = "ep2", name = "第二集", subtitle = "S01E02", itemType = "Episode", seriesId = "ser1")
        assertEquals(
            baseIds.copy(season = 1, episode = 2),
            deriveNextEpisodeExternalIds(baseIds, ep1, ep2),
        )

        // 2. Cross-season S01E08 -> S02E01 (from subtitle and from name fallback)
        val ep8Ids = baseIds.copy(season = 1, episode = 8)
        val ep8 = Entry(id = "ep8", name = "第八集", subtitle = "S01E08", itemType = "Episode", seriesId = "ser1")
        val s2e1Sub = Entry(id = "ep9", name = "新起点", subtitle = "s02e01", itemType = "Episode", seriesId = "ser1")
        assertEquals(
            baseIds.copy(season = 2, episode = 1),
            deriveNextEpisodeExternalIds(ep8Ids, ep8, s2e1Sub),
        )
        val s2e1Name = Entry(id = "ep9b", name = "梦响年代 · S02E01 启程", subtitle = "第 1 集", itemType = "Episode", seriesId = "ser1")
        assertEquals(
            baseIds.copy(season = 2, episode = 1),
            deriveNextEpisodeExternalIds(ep8Ids, ep8, s2e1Name),
        )

        // 3. Skipped episode S01E02 -> S01E04
        val ep2Ids = baseIds.copy(season = 1, episode = 2)
        val ep4 = Entry(id = "ep4", name = "第四集", subtitle = "S01E04", itemType = "Episode", seriesId = "ser1")
        assertEquals(
            baseIds.copy(season = 1, episode = 4),
            deriveNextEpisodeExternalIds(ep2Ids, ep2, ep4),
        )

        // 4. Fallback to episode + 1 when no SxxExx code is present
        val plainNext = Entry(id = "ep3", name = "第三集", subtitle = "第 3 集", itemType = "Episode", seriesId = "ser1")
        assertEquals(
            baseIds.copy(season = 1, episode = 3),
            deriveNextEpisodeExternalIds(ep2Ids, ep2, plainNext),
        )

        // 5. Invalid / ineligible cases return null
        val movieIds = ExternalMediaIds("tt0816692", "157336", isEpisode = false)
        assertNull(deriveNextEpisodeExternalIds(movieIds, ep1, ep2))
        assertNull(deriveNextEpisodeExternalIds(null, ep1, ep2))
        assertNull(deriveNextEpisodeExternalIds(baseIds, ep1, null))
        assertNull(deriveNextEpisodeExternalIds(baseIds, ep1, ep1))
        assertNull(deriveNextEpisodeExternalIds(baseIds, ep1, ep2.copy(id = " ")))
        assertNull(
            deriveNextEpisodeExternalIds(
                baseIds,
                ep1,
                ep2.copy(seriesId = "ser_other"),
            )
        )
    }

    @Test
    fun embyEmptySeriesProviderIdsAreNotNegativeCachedAndBestEffortOfflineMetadataDegradesSafely() {
        clearEmbySeriesProviderIdsCache()
        val seriesFetches = AtomicInteger(0)
        val server =
            startMockServer { req, out ->
                when {
                    req.target.startsWith("/Users/u1/Items/ep_nc1") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{
                                "Id": "ep_nc1",
                                "Type": "Episode",
                                "SeriesId": "ser_nc",
                                "SeasonId": "sea_nc",
                                "ParentIndexNumber": 1,
                                "IndexNumber": 1,
                                "Name": "第一集",
                                "MediaSources": [{"Id": "ms1", "Container": "mkv", "DirectStreamUrl": "/Videos/ep_nc1/stream.mkv"}],
                                "Chapters": [
                                    {"Name": "OP", "StartPositionTicks": 100000000, "MarkerType": "IntroStart"},
                                    {"Name": "Main", "StartPositionTicks": 1000000000, "MarkerType": "IntroEnd"}
                                ]
                            }""",
                        )
                    req.target.startsWith("/Users/u1/Items/ser_nc") -> {
                        if (seriesFetches.incrementAndGet() == 1) {
                            writeHttp(
                                out,
                                "200 OK",
                                """{"Id": "ser_nc", "Type": "Series", "Name": "梦响年代", "ProviderIds": {}}""",
                            )
                        } else {
                            writeHttp(
                                out,
                                "200 OK",
                                """{"Id": "ser_nc", "Type": "Series", "Name": "梦响年代", "ProviderIds": {"Imdb": "tt32550101", "Tmdb": "254321"}}""",
                            )
                        }
                    }
                    req.target.contains("/PlaybackInfo") ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"PlaySessionId": "ps_nc", "MediaSources": [{"Id": "ms1", "Container": "mkv", "DirectStreamUrl": "/Videos/ep_nc1/stream.mkv"}]}""",
                        )
                    req.target == "/MediaSegments/ep_nc1" ->
                        writeHttp(
                            out,
                            "200 OK",
                            """{"Items": [{"Type": "Intro", "StartTicks": 100000000, "EndTicks": 1000000000}]}""",
                        )
                    else -> writeHttp(out, "404 Not Found", "{}")
                }
            }
        try {
            val base = "http://127.0.0.1:${server.localPort}"
            val jfSrc = SourceInstance(Kind.JELLYFIN, "Jellyfin", base, "alice", "tok_nc", "u1")
            val entry = Entry(id = "ep_nc1", name = "第一集", itemType = "Episode", seriesId = "ser_nc")

            // Call 1: Series has empty ProviderIds -> resolves null and MUST NOT negative-cache
            val first = Emby(jfSrc).play(entry, knownQueue = listOf(entry, entry.copy(id = "ep_nc2")))
            assertNull(first.externalIds)
            assertEquals(1, seriesFetches.get())

            // Call 2: Series now returns valid Imdb/Tmdb -> fetches fresh and caches non-empty pair
            val second = Emby(jfSrc).play(entry, knownQueue = listOf(entry, entry.copy(id = "ep_nc2")))
            assertEquals(
                ExternalMediaIds("tt32550101", "254321", isEpisode = true, season = 1, episode = 1),
                second.externalIds,
            )
            assertEquals(2, seriesFetches.get())

            // Call 3: Best-effort offline-override helper backfills chapters, Jellyfin skipSegments & cached externalIds
            val (chapters, skipSegments, externalIds) = Emby(jfSrc).fetchSkipMetadataBestEffort(entry)
            assertEquals(2, chapters.size)
            assertEquals("IntroStart", chapters[0].markerType)
            assertEquals(1, skipSegments.size)
            assertEquals(SkipSegmentKind.INTRO, skipSegments[0].kind)
            assertEquals(second.externalIds, externalIds)
            assertEquals("Non-empty Series ProviderIds must stay cached on subsequent call", 2, seriesFetches.get())
        } finally {
            server.close()
        }

        // Unreachable server: fetchSkipMetadataBestEffort never throws and preserves entry chapters
        val closedPort = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val offlineSrc =
            SourceInstance(Kind.JELLYFIN, "OfflineJF", "http://127.0.0.1:$closedPort", "alice", "tok", "u1")
        val existingChapters = listOf(Chapter("Existing", 12_000L))
        val (offChapters, offSegments, offIds) =
            Emby(offlineSrc).fetchSkipMetadataBestEffort(
                Entry(id = "ep_off", name = "Offline", itemType = "Episode", chapters = existingChapters)
            )
        assertEquals(existingChapters, offChapters)
        assertTrue(offSegments.isEmpty())
        assertNull(offIds)
    }
}

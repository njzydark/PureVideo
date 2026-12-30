package dev.njzy.purevideo

import androidx.media3.common.MimeTypes
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.offline.OfflineIndexStore
import dev.njzy.purevideo.core.offline.OfflineStatus
import dev.njzy.purevideo.core.offline.OfflineTask
import dev.njzy.purevideo.core.offline.stripSensitiveUrlQueryParams
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.player.*
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.charset.Charset
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Credentials
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import probe.AuthReader

class EmbyJellyfinCompatTest {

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

    private fun startMockHttpServer(
        handler: (RawHttpRequest, java.io.OutputStream) -> Unit,
    ): Pair<ServerSocket, Thread> {
        val server = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
        val worker =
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
        return server to worker
    }

    private fun writeHttpResponse(
        out: java.io.OutputStream,
        status: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append("\r\n")
        if (headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
            sb.append("Content-Length: ").append(body.size).append("\r\n")
        }
        sb.append("Connection: close\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
    }

    // ==================== 1. Subpath Preservation & Root Normalization ====================

    @Test
    fun `resolveEmbyRelativeUrl preserves reverse proxy subpaths avoids duplication and cleans web noise`() {
        // Reverse-proxy subpaths (/emby, /jellyfin, /secret/emby) preserved on leading '/'
        assertEquals(
            "https://media.example.com/emby/Videos/101/stream.mkv?Static=true",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "/Videos/101/stream.mkv?Static=true"),
        )
        assertEquals(
            "https://media.example.com/jellyfin/Videos/101/master.m3u8?api_key=k",
            resolveEmbyRelativeUrl("https://media.example.com/jellyfin/", "/Videos/101/master.m3u8?api_key=k"),
        )
        assertEquals(
            "https://media.example.com/secret/emby/Videos/101/ms1/Subtitles/3/Stream.ass",
            resolveEmbyRelativeUrl("https://media.example.com/secret/emby", "/Videos/101/ms1/Subtitles/3/Stream.ass"),
        )

        // Already prefixed with basePath -> resolved against origin (NEVER /emby/emby/...)
        assertEquals(
            "https://media.example.com/emby/Videos/101/stream.mkv?Static=true",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "/emby/Videos/101/stream.mkv?Static=true"),
        )
        assertEquals(
            "https://media.example.com/EMBY/Videos/101/stream.mkv",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "/EMBY/Videos/101/stream.mkv"),
        )
        assertEquals(
            "https://media.example.com/jellyfin/Audio/5/stream.mp3",
            resolveEmbyRelativeUrl("https://media.example.com/jellyfin", "/jellyfin/Audio/5/stream.mp3"),
        )
        // Non-matching sibling prefix (/emby2) is NOT swallowed
        assertEquals(
            "https://media.example.com/emby/emby2/Videos/1",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "/emby2/Videos/1"),
        )

        // Absolute http(s) (case-insensitive) returned verbatim; scheme-relative '//' inherits scheme
        assertEquals(
            "HTTPS://cdn.example.net/v.mkv?sign=1",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "HTTPS://cdn.example.net/v.mkv?sign=1"),
        )
        assertEquals(
            "http://cdn.example.net/v.mkv",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "http://cdn.example.net/v.mkv"),
        )
        assertEquals(
            "https://cdn.example.net/v.mkv",
            resolveEmbyRelativeUrl("https://media.example.com/emby", "//cdn.example.net/v.mkv"),
        )
        assertEquals(
            "http://cdn.example.net/v.mkv",
            resolveEmbyRelativeUrl("http://media.example.com:8096/emby", "//cdn.example.net/v.mkv"),
        )

        // External subtitles preserve subpaths & append same-origin api_key + PlaySessionId, never cross-origin
        val msSub =
            JSONObject(
                """{
                    "Id": "ms1",
                    "MediaStreams": [
                        {
                            "Type": "Subtitle", "Index": 2, "Codec": "ass", "IsExternal": true,
                            "DeliveryUrl": "/Videos/101/ms1/Subtitles/2/0/Stream.ass"
                        },
                        {
                            "Type": "Subtitle", "Index": 3, "Codec": "srt", "IsExternal": true,
                            "DeliveryUrl": "https://cdn-sub.example.net/ext/3.srt"
                        }
                    ]
                }"""
            )
        val subs =
            parseEmbyExternalSubtitles(
                base = "https://media.example.com/emby",
                itemId = "101",
                mediaSource = msSub,
                apiKey = "tok_sub",
                playSessionId = "ps_sub_1",
            )
        assertEquals(2, subs.size)
        assertEquals(
            "https://media.example.com/emby/Videos/101/ms1/Subtitles/2/0/Stream.ass?api_key=tok_sub",
            subs[0].url,
        )
        assertEquals(
            "https://cdn-sub.example.net/ext/3.srt",
            subs[1].url,
        )

        // Theme audio preserves subpath and ignores private Docker Path
        val themeJson =
            JSONObject(
                """{
                    "ThemeSongsResult": {
                        "Items": [{
                            "Id": "song1",
                            "MediaSources": [{
                                "Id": "ms_t",
                                "Path": "http://alist:5244/d/theme.mp3",
                                "DirectStreamUrl": "/Audio/song1/stream.mp3?static=true"
                            }]
                        }]
                    }
                }"""
            )
        assertEquals(
            "https://media.example.com/jellyfin/Audio/song1/stream.mp3?static=true",
            parseEmbyThemeAudioUrl("https://media.example.com/jellyfin", themeJson),
        )

        // Root URL normalization strips trailing /web/index.html & /web/ without harming custom subpaths
        assertEquals("https://emby.example.com", normalizeEmbyServerRoot("https://emby.example.com/web/index.html#!/home"))
        assertEquals("https://emby.example.com/emby", normalizeEmbyServerRoot("https://emby.example.com/emby/web/index.html"))
        assertEquals("https://emby.example.com/jellyfin", normalizeEmbyServerRoot("https://emby.example.com/jellyfin/web/"))
        assertEquals("https://emby.example.com/secret", normalizeEmbyServerRoot("https://emby.example.com/secret/"))
        assertEquals("https://emby.example.com/myweb", normalizeEmbyServerRoot("https://emby.example.com/myweb/"))
    }

    // ==================== 2. Wildcard DeviceProfile & Full SubtitleProfiles ====================

    @Test
    fun `buildEmbyPlaybackInfoRequestBody uses wildcard DirectPlayProfiles omits AutoOpenLiveStream and declares full subtitle profiles`() {
        val body = buildEmbyPlaybackInfoRequestBody(mediaSourceId = "ms_99")
        assertEquals(140_000_000L, body.getLong("MaxStreamingBitrate"))
        assertEquals("ms_99", body.getString("MediaSourceId"))
        assertTrue(body.getBoolean("EnableDirectPlay"))
        assertTrue(body.getBoolean("EnableDirectStream"))
        assertFalse("Must NOT set AutoOpenLiveStream to prevent leaked live streams", body.optBoolean("AutoOpenLiveStream", false))

        val profile = body.getJSONObject("DeviceProfile")
        assertEquals(DEFAULT_PUREVIDEO_CLIENT, profile.getString("Name"))
        assertEquals(140_000_000L, profile.getLong("MaxStreamingBitrate"))

        // Blank profileName falls back to DEFAULT_PUREVIDEO_CLIENT; compat/custom modes follow resolveMediaServerIdentity
        val blankBody = buildEmbyPlaybackInfoRequestBody(mediaSourceId = "ms_99", profileName = "   ")
        assertEquals(DEFAULT_PUREVIDEO_CLIENT, blankBody.getJSONObject("DeviceProfile").getString("Name"))

        val compatSrc =
            SourceInstance(
                kind = Kind.EMBY,
                name = "CompatEmby",
                root = "https://emby.example.com",
                user = "u",
                secret = "tok",
                accountScope = "u1",
                identityMode = ClientIdentityMode.COMPAT.id,
                compatPresetId = "infuse",
            )
        val compatClientName = resolveMediaServerIdentity(compatSrc).clientName
        assertEquals("Infuse-Direct", compatClientName)
        val compatBody = buildEmbyPlaybackInfoRequestBody(profileName = compatClientName)
        assertEquals(compatClientName, compatBody.getJSONObject("DeviceProfile").getString("Name"))

        val customSrc =
            SourceInstance(
                kind = Kind.EMBY,
                name = "CustomEmby",
                root = "https://emby.example.com",
                user = "u",
                secret = "tok",
                accountScope = "u1",
                identityMode = ClientIdentityMode.CUSTOM.id,
                customClientName = "SenPlayer",
            )
        val customClientName = resolveMediaServerIdentity(customSrc).clientName
        assertEquals("SenPlayer", customClientName)
        val customBody = buildEmbyPlaybackInfoRequestBody(profileName = customClientName)
        assertEquals("SenPlayer", customBody.getJSONObject("DeviceProfile").getString("Name"))

        val dp = profile.getJSONArray("DirectPlayProfiles")
        assertEquals(2, dp.length())
        assertEquals("Video", dp.getJSONObject(0).getString("Type"))
        assertFalse("Wildcard Video DirectPlayProfile must not restrict Container", dp.getJSONObject(0).has("Container"))
        assertFalse("Wildcard Video DirectPlayProfile must not restrict VideoCodec", dp.getJSONObject(0).has("VideoCodec"))
        assertEquals("Audio", dp.getJSONObject(1).getString("Type"))
        assertFalse("Wildcard Audio DirectPlayProfile must not restrict Container", dp.getJSONObject(1).has("Container"))

        val subs = profile.getJSONArray("SubtitleProfiles")
        val subPairs =
            (0 until subs.length()).map { i ->
                val o = subs.getJSONObject(i)
                o.getString("Format").lowercase() to o.getString("Method")
            }.toSet()
        for (embedFmt in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "ttml", "mov_text", "tx3g", "pgssub", "dvdsub", "dvbsub")) {
            assertTrue("Missing Embed SubtitleProfile for $embedFmt", (embedFmt to "Embed") in subPairs)
        }
        for (extFmt in listOf("srt", "subrip", "ass", "ssa", "vtt", "webvtt", "ttml", "pgssub")) {
            assertTrue("Missing External SubtitleProfile for $extFmt", (extFmt to "External") in subPairs)
        }
    }

    // ==================== 3. 3-Tier Stream Selection Priority & Private Path Guard ====================

    @Test
    fun `resolveEmbyPlaybackStream enforces 3-tier priority DirectStreamUrl over public Path over stream fallback and blocks private Path`() {
        val serverRoot = "https://pub.emby.example.com/emby"
        val src =
            SourceInstance(
                kind = Kind.EMBY,
                name = "PublicEmby",
                root = serverRoot,
                user = "u",
                secret = "emby_secret_key",
                accountScope = "uid1",
                id = "dev-prio",
            )

        // Private / loopback / dotless hosts are filtered out; same-host or public HTTPS hosts allowed
        for (priv in listOf(
            "http://127.0.0.1:5244/d/movie.mkv",
            "http://localhost:8080/movie.mkv",
            "http://192.168.1.5:5244/d/movie.mkv",
            "http://10.0.0.8:5244/d/movie.mkv",
            "http://172.16.0.9:5244/d/movie.mkv",
            "http://169.254.1.2/d/movie.mkv",
            "http://100.64.0.10/d/movie.mkv",
            "http://alist:5244/d/movie.mkv",
            "http://openlist.local:5244/d/movie.mkv",
            "http://nas.internal/d/movie.mkv",
            "http://[::1]:5244/d/movie.mkv",
            "http://[fe80::1]/d/movie.mkv",
            "http://[fc00::1]/d/movie.mkv",
        )) {
            assertTrue("Expected $priv to be flagged private/unreachable", isPrivateOrUnreachableDirectPathUrl(priv, serverRoot))
        }
        assertFalse(isPrivateOrUnreachableDirectPathUrl("https://cdn.public-cloud.example/v.mkv", serverRoot))
        assertFalse(isPrivateOrUnreachableDirectPathUrl("https://pub.emby.example.com/direct/v.mkv", serverRoot))
        // Local LAN Emby server allows Path pointing to the SAME LAN host
        assertFalse(isPrivateOrUnreachableDirectPathUrl("http://192.168.1.50:5244/d/v.mkv", "http://192.168.1.50:8096"))
        // Loopback on a different port is still unreachable even if serverRoot is loopback
        assertTrue(isPrivateOrUnreachableDirectPathUrl("http://127.0.0.1:9999/private.mkv", "http://127.0.0.1:8096"))
        assertFalse(isPrivateOrUnreachableDirectPathUrl("http://127.0.0.1:8096/direct/v.mkv", "http://127.0.0.1:8096"))

        // Tier 1: DirectStreamUrl beats both private Path and public Path
        val mediaWithDirectAndPublicPath =
            JSONObject(
                """{
                    "Id": "ms_1",
                    "Container": "mkv",
                    "SupportsDirectPlay": true,
                    "Path": "https://cdn.example.net/public/movie.mkv",
                    "DirectStreamUrl": "/Videos/101/stream.mkv?Static=true&MediaSourceId=ms_1&Tag=abc",
                    "RequiredHttpHeaders": { "Referer": "https://emby.ref.test/" }
                }"""
            )
        val tier1 =
            resolveEmbyPlaybackStream(
                source = src,
                itemId = "101",
                media = mediaWithDirectAndPublicPath,
                fallbackContainer = "mkv",
                mediaId = "ms_1",
                isIso = false,
                playSessionId = "ps_101",
            )
        assertEquals(
            "https://pub.emby.example.com/emby/Videos/101/stream.mkv?Static=true&MediaSourceId=ms_1&Tag=abc&PlaySessionId=ps_101&api_key=emby_secret_key",
            tier1.url,
        )
        assertEquals("https://emby.ref.test/", tier1.headers["Referer"])
        assertEquals("emby_secret_key", tier1.headers["X-Emby-Token"])

        // Tier 2: Without DirectStreamUrl, reachable public Path (e.g. self-hosted public .strm) is used directly
        // with RequiredHttpHeaders preserved and ZERO Emby credentials leaked cross-origin
        val mediaPublicStrm =
            JSONObject(
                """{
                    "Id": "ms_2",
                    "Container": "mp4",
                    "SupportsDirectPlay": true,
                    "Path": "https://cdn.example.net/public/movie.mp4?sign=ok",
                    "RequiredHttpHeaders": {
                        "Referer": "https://ref.example.net/",
                        "User-Agent": "CloudCDN/2.0",
                        "X-Emby-Token": "should_never_leak_cross_origin",
                        "X-Emby-Authorization": "MediaBrowser Token=leak"
                    }
                }"""
            )
        val tier2 =
            resolveEmbyPlaybackStream(
                source = src,
                itemId = "102",
                media = mediaPublicStrm,
                fallbackContainer = "mp4",
                mediaId = "ms_2",
                isIso = false,
                playSessionId = "ps_102",
            )
        assertEquals("https://cdn.example.net/public/movie.mp4?sign=ok", tier2.url)
        assertEquals("https://ref.example.net/", tier2.headers["Referer"])
        assertEquals("CloudCDN/2.0", tier2.headers["User-Agent"])
        assertNull("Cross-origin public Path MUST NOT receive X-Emby-Token", tier2.headers["X-Emby-Token"])
        assertNull("Cross-origin public Path MUST NOT receive X-Emby-Authorization", tier2.headers["X-Emby-Authorization"])
        assertFalse("Cross-origin public Path MUST NOT receive api_key query", "api_key=" in tier2.url)

        // Tier 3a: Without DirectStreamUrl, private Docker/LAN Path (e.g. http://alist:5244/...) is blocked -> /Videos/{id}/stream.{ext}
        val mediaPrivateStrm =
            JSONObject(
                """{
                    "Id": "ms_3",
                    "Container": "mkv",
                    "SupportsDirectPlay": true,
                    "Path": "http://alist:5244/d/115/movie.mkv"
                }"""
            )
        val tier3a =
            resolveEmbyPlaybackStream(
                source = src,
                itemId = "103",
                media = mediaPrivateStrm,
                fallbackContainer = "mkv",
                mediaId = "ms_3",
                isIso = false,
                playSessionId = "ps_103",
            )
        assertEquals(
            "https://pub.emby.example.com/emby/Videos/103/stream.mkv?Static=true&MediaSourceId=ms_3&PlaySessionId=ps_103&api_key=emby_secret_key",
            tier3a.url,
        )
        assertFalse("Private alist URL must never leak into resolved playback URL", "alist:5244" in tier3a.url)

        // Tier 3b: Even public Path is ignored when SupportsDirectPlay == false -> /Videos/{id}/stream.{ext}
        val mediaNoDirectPlay = JSONObject(mediaPublicStrm.toString()).put("SupportsDirectPlay", false)
        val tier3b =
            resolveEmbyPlaybackStream(
                source = src,
                itemId = "102",
                media = mediaNoDirectPlay,
                fallbackContainer = "mp4",
                mediaId = "ms_2",
                isIso = false,
                playSessionId = "ps_102",
            )
        assertEquals(
            "https://pub.emby.example.com/emby/Videos/102/stream.mp4?Static=true&MediaSourceId=ms_2&PlaySessionId=ps_102&api_key=emby_secret_key",
            tier3b.url,
        )

        // ISO stays on /Items/{downloadId}/Download?Static=true&MediaSourceId=...&api_key=... (no PlaySessionId)
        val isoStream =
            resolveEmbyPlaybackStream(
                source = src,
                itemId = "200",
                media = JSONObject("""{"Id":"ms_iso","Container":"iso"}"""),
                fallbackContainer = "iso",
                mediaId = "ms_iso",
                isIso = true,
                playSessionId = "ps_iso",
            )
        assertEquals(
            "https://pub.emby.example.com/emby/Items/ms_iso/Download?Static=true&MediaSourceId=ms_iso&api_key=emby_secret_key",
            isoStream.url,
        )
        assertFalse("ISO download URL must not append PlaySessionId", "PlaySessionId=" in isoStream.url)
    }

    // ==================== 4. Local Socket Mock Server: POST PlaybackInfo, 403/405/500->GET Fallback, 401 No Fallback, /Users 403->/Users/Me ====================

    @Test
    fun `mock server verifies POST PlaybackInfo fallback on 403 405 500 not 401 PlaySessionId report and Users Me fallback`() {
        val seenRequests = CopyOnWriteArrayList<RawHttpRequest>()
        val postModeStatus = AtomicInteger(200)
        val getPlaybackInfoCount = AtomicInteger(0)

        val (server, worker) =
            startMockHttpServer { req, out ->
                seenRequests += req
                val pathOnly = req.target.substringBefore('?')
                when {
                    req.method == "GET" && pathOnly == "/emby/Users" ->
                        writeHttpResponse(out, "403 Forbidden", body = "forbidden".toByteArray())

                    req.method == "GET" && pathOnly == "/emby/Users/Me" ->
                        writeHttpResponse(
                            out,
                            "200 OK",
                            mapOf("Content-Type" to "application/json"),
                            """{"Id":"uid_nonadmin","Name":"Viewer"}""".toByteArray(),
                        )

                    req.method == "GET" && pathOnly == "/emby/Users/uid_nonadmin/Items/item42" ->
                        writeHttpResponse(
                            out,
                            "200 OK",
                            mapOf("Content-Type" to "application/json"),
                            """{
                                "Id": "item42", "Name": "沙丘2", "Type": "Movie",
                                "MediaSources": [{ "Id": "ms42", "Container": "mkv", "Path": "http://127.0.0.1:9999/private.mkv" }]
                            }""".toByteArray(),
                        )

                    req.method == "POST" && pathOnly == "/emby/Items/item42/PlaybackInfo" -> {
                        when (val code = postModeStatus.get()) {
                            200 ->
                                writeHttpResponse(
                                    out,
                                    "200 OK",
                                    mapOf("Content-Type" to "application/json"),
                                    """{
                                        "PlaySessionId": "sess_from_post_42",
                                        "MediaSources": [{
                                            "Id": "ms42",
                                            "Container": "mkv",
                                            "Path": "http://alist:5244/internal/dune2.mkv",
                                            "DirectStreamUrl": "/Videos/item42/stream.mkv?Static=true&MediaSourceId=ms42&Tag=p1",
                                            "RequiredHttpHeaders": { "Referer": "https://emby.ref.test/" }
                                        }]
                                    }""".toByteArray(),
                                )
                            401 -> writeHttpResponse(out, "401 Unauthorized", body = "unauth".toByteArray())
                            403 -> writeHttpResponse(out, "403 Forbidden", body = "waf blocked post".toByteArray())
                            405 -> writeHttpResponse(out, "405 Method Not Allowed", body = "use get".toByteArray())
                            500 -> writeHttpResponse(out, "500 Internal Server Error", body = "err".toByteArray())
                            else -> writeHttpResponse(out, "$code Error")
                        }
                    }

                    req.method == "GET" && pathOnly == "/emby/Items/item42/PlaybackInfo" -> {
                        getPlaybackInfoCount.incrementAndGet()
                        writeHttpResponse(
                            out,
                            "200 OK",
                            mapOf("Content-Type" to "application/json"),
                            """{
                                "PlaySessionId": "sess_from_get_fallback",
                                "MediaSources": [{
                                    "Id": "ms42",
                                    "Container": "mkv",
                                    "DirectStreamUrl": "/Videos/item42/stream.mkv?Static=true&MediaSourceId=ms42&Tag=g1"
                                }]
                            }""".toByteArray(),
                        )
                    }

                    req.method == "POST" && pathOnly.startsWith("/emby/Sessions/Playing") ->
                        writeHttpResponse(out, "204 No Content")

                    else ->
                        writeHttpResponse(out, "404 Not Found")
                }
            }

        try {
            val rootUrl = "http://127.0.0.1:${server.localPort}/emby/web/index.html"
            // Non-admin API key gets 403 on /Users -> succeeds via /Users/Me, case-insensitive username match, cleans /web/index.html
            val src = connectEmby("TestProxy", rootUrl, "viewer", "", "non_admin_api_key")
            assertEquals("http://127.0.0.1:${server.localPort}/emby", src.root)
            assertEquals("uid_nonadmin", src.accountScope)
            assertEquals("non_admin_api_key", src.secret)

            // POST PlaybackInfo with wildcard DeviceProfile, PlaySessionId, RequiredHttpHeaders, api_key
            val emby = Emby(src)
            val target = emby.play(Entry("item42", "沙丘2", version = "ms42"))
            val postReq = seenRequests.first { it.method == "POST" && it.target.startsWith("/emby/Items/item42/PlaybackInfo") }
            assertTrue(postReq.target.contains("IsPlayback=true"))
            assertFalse("Query must NOT include AutoOpenLiveStream=true", postReq.target.contains("AutoOpenLiveStream=true"))
            assertTrue(postReq.target.contains("MaxStreamingBitrate=140000000"))
            val postJson = JSONObject(postReq.body)
            val profile = postJson.getJSONObject("DeviceProfile")
            assertEquals(DEFAULT_PUREVIDEO_CLIENT, profile.getString("Name"))
            assertEquals(2, profile.getJSONArray("DirectPlayProfiles").length())
            assertTrue(profile.getJSONArray("SubtitleProfiles").length() >= 18)

            // Compat / custom client identity keeps DeviceProfile.Name aligned with X-Emby-Authorization & User-Agent
            val compatSrc =
                SourceInstance(
                    kind = src.kind,
                    name = src.name,
                    root = src.root,
                    user = src.user,
                    secret = src.secret,
                    accountScope = src.accountScope,
                    id = src.id,
                    identityMode = ClientIdentityMode.COMPAT.id,
                    compatPresetId = "infuse",
                )
            Emby(compatSrc).play(Entry("item42", "沙丘2", version = "ms42"))
            val compatPostReq =
                seenRequests.last { it.method == "POST" && it.target.startsWith("/emby/Items/item42/PlaybackInfo") }
            val compatProfileName =
                JSONObject(compatPostReq.body).getJSONObject("DeviceProfile").getString("Name")
            val expectedCompatName = resolveMediaServerIdentity(compatSrc).clientName
            assertEquals(expectedCompatName, compatProfileName)
            assertTrue(
                "X-Emby-Authorization Client must match DeviceProfile.Name",
                compatPostReq.headers["x-emby-authorization"].orEmpty().contains("Client=\"$expectedCompatName\""),
            )

            val customSrc =
                SourceInstance(
                    kind = src.kind,
                    name = src.name,
                    root = src.root,
                    user = src.user,
                    secret = src.secret,
                    accountScope = src.accountScope,
                    id = src.id,
                    identityMode = ClientIdentityMode.CUSTOM.id,
                    customClientName = "YambyClient",
                )
            Emby(customSrc).play(Entry("item42", "沙丘2", version = "ms42"))
            val customPostReq =
                seenRequests.last { it.method == "POST" && it.target.startsWith("/emby/Items/item42/PlaybackInfo") }
            assertEquals(
                "YambyClient",
                JSONObject(customPostReq.body).getJSONObject("DeviceProfile").getString("Name"),
            )

            assertEquals("sess_from_post_42", target.session)
            assertTrue(target.url.contains("/emby/Videos/item42/stream.mkv"))
            assertTrue(target.url.contains("api_key=non_admin_api_key"))
            assertTrue(target.url.contains("PlaySessionId=sess_from_post_42"))
            assertEquals("https://emby.ref.test/", target.headers["Referer"])
            assertEquals("MKV", target.item.versionSpec?.container)
            assertTrue("Emby target must keep Bili videoUrls empty", target.videoUrls.isEmpty())

            // Report sends PlaySessionId & DirectPlay
            emby.report(target, "/Stopped", 12_000L, paused = true)
            val stopReport = seenRequests.first { it.method == "POST" && it.target == "/emby/Sessions/Playing/Stopped" }
            val stopJson = JSONObject(stopReport.body)
            assertEquals("DirectPlay", stopJson.getString("PlayMethod"))
            assertEquals("sess_from_post_42", stopJson.getString("PlaySessionId"))

            // POST returning 403 / 405 / 500 ALL seamlessly fall back to GET PlaybackInfo
            for (errCode in listOf(403, 405, 500)) {
                val beforeGets = getPlaybackInfoCount.get()
                postModeStatus.set(errCode)
                val fb = emby.play(Entry("item42", "沙丘2", version = "ms42"))
                assertEquals("Expected GET fallback on POST HTTP $errCode", beforeGets + 1, getPlaybackInfoCount.get())
                assertEquals("sess_from_get_fallback", fb.session)
                assertTrue(fb.url.contains("Tag=g1"))
            }

            // POST returning 401 does NOT fall back to GET PlaybackInfo
            val before401Gets = getPlaybackInfoCount.get()
            postModeStatus.set(401)
            val unauthFallback = emby.play(Entry("item42", "沙丘2", version = "ms42"))
            assertEquals("POST HTTP 401 must NOT trigger GET PlaybackInfo fallback", before401Gets, getPlaybackInfoCount.get())
            assertTrue(unauthFallback.url.contains("/emby/Videos/item42/stream.mkv"))
        } finally {
            runCatching { server.close() }
            worker.join(1000)
        }
    }

    // ==================== 5. Redirects: 8 Hops, Chinese/Space Location, Origin CookieJar, HTTP->HTTPS Upgrade, 303->GET & v1.0.48 Gap #1 ====================

    @Test
    fun `redirect hardening handles 8 hops Chinese space Location origin-scoped cookies HTTP to HTTPS upgrade 303 to GET and v1048 gap1`() {
        val originACookiesSeen = CopyOnWriteArrayList<String?>()
        val originBCookiesSeen = CopyOnWriteArrayList<String?>()
        val originBAuthSeen = CopyOnWriteArrayList<String?>()

        // Origin B (final cross-origin CDN receiving hop 8 & verifying zero cookie/auth leak)
        val (serverB, workerB) =
            startMockHttpServer { req, out ->
                originBCookiesSeen += req.headers["cookie"]
                originBAuthSeen += req.headers["authorization"]
                writeHttpResponse(
                    out,
                    "200 OK",
                    mapOf("Content-Type" to "video/x-matroska"),
                    "MKV_OK_8HOPS".toByteArray(),
                )
            }

        // Origin A (8-hop 302 chain with raw spaces, Chinese chars, and same-origin Set-Cookie gate)
        val (serverA, workerA) =
            startMockHttpServer { req, out ->
                val target = req.target
                when {
                    target == "/hop/0" ->
                        writeHttpResponse(
                            out,
                            "302 Found",
                            mapOf(
                                "Location" to "/hop/1",
                                "Set-Cookie" to "cf_gate=pass123; Path=/",
                            ),
                        )
                    target.startsWith("/hop/") -> {
                        originACookiesSeen += req.headers["cookie"]
                        val n = target.removePrefix("/hop/").toInt()
                        if (req.headers["cookie"]?.contains("cf_gate=pass123") != true) {
                            writeHttpResponse(out, "302 Found", mapOf("Location" to "/hop/0"))
                        } else if (n < 6) {
                            writeHttpResponse(out, "302 Found", mapOf("Location" to "/hop/${n + 1}"))
                        } else if (n == 6) {
                            // Hop 7: raw spaces + Chinese filename in Location!
                            writeHttpResponse(
                                out,
                                "302 Found",
                                mapOf("Location" to "/电影 库/第 1 集 [4K].mkv?sign=ok"),
                            )
                        } else {
                            writeHttpResponse(out, "404 Not Found")
                        }
                    }
                    target.startsWith("/%E7%94%B5%E5%BD%B1%20%E5%BA%93/") -> {
                        originACookiesSeen += req.headers["cookie"]
                        // Hop 8: cross-origin redirect to Server B
                        writeHttpResponse(
                            out,
                            "302 Found",
                            mapOf("Location" to "http://127.0.0.1:${serverB.localPort}/final/video.mkv"),
                        )
                    }
                    target == "/loop" ->
                        writeHttpResponse(out, "302 Found", mapOf("Location" to "/loop"))
                    else -> writeHttpResponse(out, "404 Not Found")
                }
            }

        try {
            val embySrc =
                SourceInstance(
                    kind = Kind.EMBY,
                    name = "EmbyA",
                    root = "http://127.0.0.1:${serverA.localPort}",
                    user = "u",
                    secret = "secret_emby_tok",
                    accountScope = "u1",
                    id = "dev-redir",
                )
            val playbackClient =
                buildPlaybackScopedHttpClient(
                    base = client,
                    source = embySrc,
                    allowedOriginUrls = listOf(safe("http://127.0.0.1:${serverA.localPort}/hop/0")),
                    hasInitialAuthHeaders = true,
                    hasMultiCandidates = false,
                    isLive = false,
                )

            // 8-hop chain with same-origin cookie + Chinese/space Location -> succeeds cleanly!
            val req =
                Request.Builder()
                    .url("http://127.0.0.1:${serverA.localPort}/hop/0")
                    .apply { embySrc.auth().forEach { (k, v) -> header(k, v) } }
                    .build()
            playbackClient.newCall(req).execute().use { r ->
                assertEquals(200, r.code)
                assertEquals("MKV_OK_8HOPS", r.body!!.string())
            }
            assertTrue("Expected >= 6 origin A follow-up hops", originACookiesSeen.size >= 6)
            assertTrue("Origin A must receive its own Set-Cookie on follow-up hops", originACookiesSeen.all { it?.contains("cf_gate=pass123") == true })
            assertTrue("Cross-origin B MUST NEVER receive Origin A's cookie", originBCookiesSeen.all { it == null })
            assertTrue("Cross-origin B MUST NEVER receive Emby auth", originBAuthSeen.all { it == null })

            // > 12 hops throws clear IOException reason
            try {
                playbackClient.newCall(Request.Builder().url("http://127.0.0.1:${serverA.localPort}/loop").build()).execute().close()
                fail("Expected redirect limit IOException")
            } catch (e: IOException) {
                assertTrue("Expected clear hop limit message, got: ${e.message}", e.message.orEmpty().contains("Too many redirects (12)"))
            }

            // Same-host HTTP -> HTTPS upgrade permitted on POST (login & POST PlaybackInfo)
            val seenUpgradeReqs = mutableListOf<Request>()
            val apiInterceptor = createRedirectInterceptor(allowHttpsToHttpMediaDowngrade = false)
            val postUpgradeReq =
                Request.Builder()
                    .url("http://emby.upgrade.test/Items/1/PlaybackInfo")
                    .header("X-Emby-Token", "tok_up")
                    .post("""{"EnableDirectPlay":true}""".toRequestBody("application/json".toMediaType()))
                    .build()
            val upgradeChain =
                object : Interceptor.Chain {
                    private var step = 0
                    override fun request(): Request = postUpgradeReq
                    override fun proceed(request: Request): Response {
                        seenUpgradeReqs += request
                        val code = if (step++ == 0) 301 else 200
                        return Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message(if (code == 301) "Moved Permanently" else "OK")
                            .apply { if (code == 301) header("Location", "https://emby.upgrade.test/Items/1/PlaybackInfo") }
                            .body("{}".toResponseBody("application/json".toMediaType()))
                            .build()
                    }
                    override fun connection() = null
                    override fun call() = error("unused")
                    override fun connectTimeoutMillis() = 1000
                    override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun readTimeoutMillis() = 1000
                    override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun writeTimeoutMillis() = 1000
                    override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                }
            apiInterceptor.intercept(upgradeChain).close()
            assertEquals(2, seenUpgradeReqs.size)
            assertEquals("POST", seenUpgradeReqs[1].method)
            assertEquals("https://emby.upgrade.test/Items/1/PlaybackInfo", seenUpgradeReqs[1].url.toString())
            assertEquals("tok_up", seenUpgradeReqs[1].header("X-Emby-Token"))

            // 303 See Other converts POST to GET
            val seen303Reqs = mutableListOf<Request>()
            val post303Req =
                Request.Builder()
                    .url("https://emby.upgrade.test/post")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
            val chain303 =
                object : Interceptor.Chain {
                    private var step = 0
                    override fun request(): Request = post303Req
                    override fun proceed(request: Request): Response {
                        seen303Reqs += request
                        val code = if (step++ == 0) 303 else 200
                        return Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message(if (code == 303) "See Other" else "OK")
                            .apply { if (code == 303) header("Location", "https://emby.upgrade.test/result") }
                            .body("ok".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    override fun connection() = null
                    override fun call() = error("unused")
                    override fun connectTimeoutMillis() = 1000
                    override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun readTimeoutMillis() = 1000
                    override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun writeTimeoutMillis() = 1000
                    override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                }
            apiInterceptor.intercept(chain303).close()
            assertEquals(2, seen303Reqs.size)
            assertEquals("GET", seen303Reqs[1].method)

            // v1.0.48 Gap #1: Emby -> 302 http://u:p@alist/a -> 302 http://alist/b -> 302 http://cdn2/c
            // Same-origin alist/a -> alist/b MUST preserve ScopedRedirectBasicAuthTag & Authorization,
            // while cross-origin alist/b -> cdn2/c MUST strip Authorization!
            val alistAuthHops = CopyOnWriteArrayList<String?>()
            val alistTokenHops = CopyOnWriteArrayList<String?>()
            val (alistServer, alistWorker) =
                startMockHttpServer { req, out ->
                    alistAuthHops += req.headers["authorization"]
                    alistTokenHops += req.headers["x-emby-token"]
                    when (req.target) {
                        "/a" -> writeHttpResponse(out, "302 Found", mapOf("Location" to "/b"))
                        "/b" -> writeHttpResponse(out, "302 Found", mapOf("Location" to "http://127.0.0.1:${serverB.localPort}/from-alist.mkv"))
                        else -> writeHttpResponse(out, "404 Not Found")
                    }
                }
            val (embyToAlistServer, embyToAlistWorker) =
                startMockHttpServer { _, out ->
                    writeHttpResponse(
                        out,
                        "302 Found",
                        mapOf("Location" to "http://alice:p%40ss@127.0.0.1:${alistServer.localPort}/a"),
                    )
                }
            try {
                originBAuthSeen.clear()
                val srcGap1 =
                    SourceInstance(
                        kind = Kind.EMBY,
                        name = "Gap1",
                        root = "http://127.0.0.1:${embyToAlistServer.localPort}",
                        user = "u",
                        secret = "emby_tok_gap1",
                        accountScope = "u1",
                        id = "dev-gap1",
                    )
                val gap1Client =
                    buildPlaybackScopedHttpClient(
                        base = client,
                        source = srcGap1,
                        allowedOriginUrls = listOf(safe("http://127.0.0.1:${embyToAlistServer.localPort}/stream.mkv")),
                        hasInitialAuthHeaders = true,
                        hasMultiCandidates = false,
                    )
                val gap1Req =
                    Request.Builder()
                        .url("http://127.0.0.1:${embyToAlistServer.localPort}/stream.mkv")
                        .apply { srcGap1.auth().forEach { (k, v) -> header(k, v) } }
                        .build()
                gap1Client.newCall(gap1Req).execute().use { assertEquals(200, it.code) }
                val expectedBasic = Credentials.basic("alice", "p@ss", Charsets.UTF_8)
                assertEquals(listOf(expectedBasic, expectedBasic), alistAuthHops.toList())
                assertTrue("alist must never receive X-Emby-Token", alistTokenHops.all { it == null })
                assertTrue("cross-origin cdn2 must strip alist Basic Auth", originBAuthSeen.all { it == null })
            } finally {
                runCatching { alistServer.close() }
                runCatching { embyToAlistServer.close() }
                alistWorker.join(1000)
                embyToAlistWorker.join(1000)
            }
        } finally {
            runCatching { serverA.close() }
            runCatching { serverB.close() }
            workerA.join(1000)
            workerB.join(1000)
        }
    }

    // ==================== 6. v1.0.48 Gap #2: AuthReader 302 userinfo Basic Auth, 8 Hops & disablePrefetch ====================

    @Test
    fun `v1048 gap2 AuthReader supports 302 userinfo Basic Auth same-origin retention cross-origin stripping 8 hops and disablePrefetch`() {
        val payload = ByteArray(1024 * 1024) { (it % 241).toByte() }
        val alistAuths = CopyOnWriteArrayList<String?>()
        val alistTokens = CopyOnWriteArrayList<String?>()
        val cdnAuths = CopyOnWriteArrayList<String?>()
        val cdnReqCount = AtomicInteger(0)

        val (cdnSrv, cdnWorker) =
            startMockHttpServer { req, out ->
                cdnReqCount.incrementAndGet()
                cdnAuths += req.headers["authorization"]
                val range = req.headers["range"] ?: "bytes=0-65535"
                val parts = range.removePrefix("bytes=").split("-")
                val start = parts[0].toInt()
                val end = minOf(parts[1].toInt(), payload.size - 1)
                val len = end - start + 1
                writeHttpResponse(
                    out,
                    "206 Partial Content",
                    mapOf(
                        "Content-Type" to "application/octet-stream",
                        "Content-Range" to "bytes $start-$end/${payload.size}",
                        "Content-Length" to len.toString(),
                    ),
                    payload.copyOfRange(start, start + len),
                )
            }

        val (alistSrv, alistWorker) =
            startMockHttpServer { req, out ->
                alistAuths += req.headers["authorization"]
                alistTokens += req.headers["x-emby-token"]
                when {
                    req.target == "/step1" ->
                        writeHttpResponse(out, "302 Found", mapOf("Location" to "/step2/中文 文件.iso"))
                    req.target == "/step2/%E4%B8%AD%E6%96%87%20%E6%96%87%E4%BB%B6.iso" -> {
                        val range = req.headers["range"] ?: "bytes=0-65535"
                        val parts = range.removePrefix("bytes=").split("-")
                        val start = parts[0].toInt()
                        val end = minOf(parts[1].toInt(), payload.size - 1)
                        val len = end - start + 1
                        writeHttpResponse(
                            out,
                            "206 Partial Content",
                            mapOf(
                                "Content-Type" to "application/octet-stream",
                                "Content-Range" to "bytes $start-$end/${payload.size}",
                                "Content-Length" to len.toString(),
                            ),
                            payload.copyOfRange(start, start + len),
                        )
                    }
                    req.target == "/to-cdn" ->
                        writeHttpResponse(out, "302 Found", mapOf("Location" to "http://127.0.0.1:${cdnSrv.localPort}/blob.iso"))
                    else -> writeHttpResponse(out, "404 Not Found")
                }
            }

        val (originSrv, originWorker) =
            startMockHttpServer { req, out ->
                when {
                    req.target.startsWith("/chain/") -> {
                        val hop = req.target.removePrefix("/chain/").toInt()
                        if (hop < 6) {
                            writeHttpResponse(out, "302 Found", mapOf("Location" to "/chain/${hop + 1}"))
                        } else {
                            writeHttpResponse(
                                out,
                                "302 Found",
                                mapOf("Location" to "http://u1:pw1@127.0.0.1:${alistSrv.localPort}/step1"),
                            )
                        }
                    }
                    req.target == "/cross" ->
                        writeHttpResponse(
                            out,
                            "302 Found",
                            mapOf("Location" to "http://u1:pw1@127.0.0.1:${alistSrv.localPort}/to-cdn"),
                        )
                    else -> writeHttpResponse(out, "404 Not Found")
                }
            }

        try {
            val expectedBasic = Credentials.basic("u1", "pw1", Charsets.UTF_8)
            val reader =
                AuthReader(
                    "http://127.0.0.1:${originSrv.localPort}/chain/0",
                    mapOf("X-Emby-Token" to "emby_tok_ar", "User-Agent" to "PureVideo/Test"),
                    /* disablePrefetch = */ true,
                )
            val buf = ByteArray(1024)
            assertEquals(1024, reader.readAt(0L, buf, buf.size))
            assertEquals(1024, reader.readAt(512L * 1024L, buf, buf.size))
            reader.cancelPending()

            assertTrue("Expected at least 3 alist hits (step1, step2, cached step2)", alistAuths.size >= 3)
            assertTrue("Alist must keep scoped Basic Auth on same-origin hops & cached reads", alistAuths.all { it == expectedBasic })
            assertTrue("Alist must never receive X-Emby-Token", alistTokens.all { it == null })

            val readerCross =
                AuthReader(
                    "http://127.0.0.1:${originSrv.localPort}/cross",
                    mapOf("X-Emby-Token" to "emby_tok_ar"),
                    /* disablePrefetch = */ true,
                )
            assertEquals(1024, readerCross.readAt(0L, buf, buf.size))
            Thread.sleep(150)
            readerCross.cancelPending()
            assertEquals("disablePrefetch=true must issue strictly 1 CDN request (no 12 MiB background read-ahead)", 1, cdnReqCount.get())
            assertTrue("Cross-origin CDN must strip userinfo Basic Auth", cdnAuths.all { it == null })
        } finally {
            runCatching { originSrv.close() }
            runCatching { alistSrv.close() }
            runCatching { cdnSrv.close() }
            originWorker.join(1000)
            alistWorker.join(1000)
            cdnWorker.join(1000)
        }
    }

    // ==================== 7. v1.0.48 Gap #3: External Subtitle Redirects & Fetch Cache ====================

    @Test
    fun `v1048 gap3 fetchExternalSubtitleHttpUtf8 follows cross-origin 302 strips auth and reuses first fetch cache`() {
        ExternalSubtitleFetchCache.clear()
        val gbkAssText = "[Script Info]\nTitle: 空间影院字幕\nDialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,你好世界\n"
        val gbkBytes = gbkAssText.toByteArray(Charset.forName("GB18030"))
        val cdnHits = AtomicInteger(0)
        val cdnAuths = CopyOnWriteArrayList<String?>()
        val cdnUas = CopyOnWriteArrayList<String?>()

        val (cdnSrv, cdnWorker) =
            startMockHttpServer { req, out ->
                cdnHits.incrementAndGet()
                cdnAuths += req.headers["x-emby-token"]
                cdnUas += req.headers["user-agent"]
                writeHttpResponse(out, "200 OK", mapOf("Content-Type" to "text/plain"), gbkBytes)
            }
        val (embySrv, embyWorker) =
            startMockHttpServer { _, out ->
                writeHttpResponse(
                    out,
                    "302 Found",
                    mapOf("Location" to "http://127.0.0.1:${cdnSrv.localPort}/sub.ass"),
                )
            }
        try {
            val src =
                SourceInstance(
                    kind = Kind.EMBY,
                    name = "SubEmby",
                    root = "http://127.0.0.1:${embySrv.localPort}",
                    user = "u",
                    secret = "sub_secret_tok",
                    accountScope = "u1",
                    id = "src-sub-cache",
                    identityMode = ClientIdentityMode.COMPAT.id,
                    compatPresetId = "infuse",
                )
            val target = PlaybackTarget(src, Entry("1", "Movie"), "http://127.0.0.1:${embySrv.localPort}/Videos/1/stream.mkv")
            val subUrl = "http://127.0.0.1:${embySrv.localPort}/Videos/1/ms1/Subtitles/2/Stream.ass"

            val first = fetchExternalSubtitleHttpUtf8(target, subUrl)
            val second = fetchExternalSubtitleHttpUtf8(target, subUrl)
            assertEquals(gbkAssText, String(first, Charsets.UTF_8))
            assertEquals(gbkAssText, String(second, Charsets.UTF_8))
            assertEquals("Second fetch must reuse cached UTF-8 bytes with 0 extra HTTP calls", 1, cdnHits.get())
            assertTrue("Cross-origin subtitle CDN must strip X-Emby-Token", cdnAuths.all { it == null })
            assertEquals(listOf("Infuse-Direct/8.1"), cdnUas.toList())

            // Verify subtitle client's redirect interceptor allows HTTPS Emby -> HTTP CDN .ass downgrade
            val httpsEmby =
                SourceInstance(
                    kind = Kind.EMBY,
                    name = "HttpsSubEmby",
                    root = "https://emby.example.com:8920",
                    user = "u",
                    secret = "sub_https_secret",
                    accountScope = "u1",
                    id = "src-https-sub",
                )
            val subScopedClient =
                buildSubtitleScopedHttpClient(
                    base = client,
                    source = httpsEmby,
                    allowedOriginUrls = listOf(safe("https://emby.example.com:8920/Videos/1/ms1/Subtitles/2/Stream.ass")),
                    hasInitialAuthHeaders = true,
                )
            val subRedirectInterceptor = subScopedClient.interceptors.first()
            val subHopSeen = mutableListOf<Request>()
            val initSubReq =
                Request.Builder()
                    .url("https://emby.example.com:8920/Videos/1/ms1/Subtitles/2/Stream.ass")
                    .header("User-Agent", "PureVideo/1.0.52")
                    .header("X-Emby-Token", "sub_https_secret")
                    .build()
            val subChain =
                object : Interceptor.Chain {
                    private var step = 0
                    override fun request(): Request = initSubReq
                    override fun proceed(request: Request): Response {
                        subHopSeen += request
                        val code = if (step++ == 0) 302 else 200
                        return Response.Builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .code(code)
                            .message(if (code == 302) "Found" else "OK")
                            .apply { if (code == 302) header("Location", "http://cdn-sub.example.net/sub.ass") }
                            .body("[Script Info]\n".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                    override fun connection() = null
                    override fun call() = error("unused")
                    override fun connectTimeoutMillis() = 1000
                    override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun readTimeoutMillis() = 1000
                    override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun writeTimeoutMillis() = 1000
                    override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                }
            subRedirectInterceptor.intercept(subChain).close()
            assertEquals(2, subHopSeen.size)
            assertEquals("http://cdn-sub.example.net/sub.ass", subHopSeen[1].url.toString())
            assertNull(subHopSeen[1].header("X-Emby-Token"))
            assertEquals("PureVideo/1.0.52", subHopSeen[1].header("User-Agent"))
        } finally {
            ExternalSubtitleFetchCache.clear()
            runCatching { embySrv.close() }
            runCatching { cdnSrv.close() }
            embyWorker.join(1000)
            cdnWorker.join(1000)
        }
    }

    // ==================== 8. resolveDisc Zero Probes for Emby MKV/MP4 & Disc.totalBytesRead SMB ====================

    @Test
    fun `shouldProbeDiscUdf skips all standard Emby Jellyfin containers with zero HTTP requests and Disc totalBytesRead covers SMB`() {
        val embySrc = SourceInstance(Kind.EMBY, "Emby", "http://127.0.0.1:8096", "u", "tok", "u1")
        val jfSrc = SourceInstance(Kind.JELLYFIN, "JF", "http://127.0.0.1:8096", "u", "tok", "u1")

        for (ext in listOf("mkv", "mp4", "mov", "ts", "m2ts", "webm", "avi", "flv", "m3u8")) {
            val tByUrl = PlaybackTarget(embySrc, Entry("1", "Movie"), "http://127.0.0.1:8096/Videos/1/stream.$ext?Static=true")
            assertFalse("Emby .$ext URL must NOT probe UDF", shouldProbeDiscUdf(tByUrl))

            val tByMeta =
                PlaybackTarget(
                    jfSrc,
                    Entry("2", "Movie", versionSpec = VersionSpec(container = ext.uppercase())),
                    "http://127.0.0.1:8096/Videos/2/stream?Static=true",
                )
            assertFalse("Jellyfin container=$ext must NOT probe UDF", shouldProbeDiscUdf(tByMeta))
        }

        val strmTarget =
            PlaybackTarget(
                embySrc,
                Entry("3", "Cloud Movie", versionSpec = VersionSpec(container = "", path = "/strm/movie.strm")),
                "http://127.0.0.1:8096/Videos/3/stream?Static=true",
            )
        assertFalse("Emby STRM must NOT trigger hidden AuthReader UDF probe", shouldProbeDiscUdf(strmTarget))

        // Genuine ISO / Blu-ray disc targets STILL probe UDF
        assertTrue(shouldProbeDiscUdf(PlaybackTarget(embySrc, Entry("5", "Aquaman", iso = true), "http://127.0.0.1:8096/Items/5/Download")))
        assertTrue(shouldProbeDiscUdf(PlaybackTarget(embySrc, Entry("6", "Avatar"), "http://127.0.0.1:8096/dl/avatar.iso?sign=1")))
        assertTrue(
            shouldProbeDiscUdf(
                PlaybackTarget(
                    embySrc,
                    Entry("7", "BDMV", versionSpec = VersionSpec(container = "bluray")),
                    "http://127.0.0.1:8096/Items/7/Download",
                )
            )
        )

        // Disc.totalBytesRead fallback covers SMB when remote is null
        assertEquals(42_000L, resolveDiscTotalBytesRead(remoteBytes = 42_000L, smbBytes = 99_000L))
        assertEquals(99_000L, resolveDiscTotalBytesRead(remoteBytes = null, smbBytes = 99_000L))
        assertEquals(0L, resolveDiscTotalBytesRead(remoteBytes = null, smbBytes = null))

        // End-to-end live local Socket Mock Server verification: resolveDisc executes strictly 0 HTTP requests for Emby MKV & MP4
        val serverHits = AtomicInteger(0)
        val (srv, worker) =
            startMockHttpServer { _, out ->
                serverHits.incrementAndGet()
                writeHttpResponse(out, "200 OK", body = "NOT_UDF".toByteArray())
            }
        try {
            val liveEmby = SourceInstance(Kind.EMBY, "LiveEmby", "http://127.0.0.1:${srv.localPort}", "u", "tok", "u1")
            val mkvTarget =
                PlaybackTarget(
                    liveEmby,
                    Entry("1", "Movie"),
                    "http://127.0.0.1:${srv.localPort}/Videos/1/stream.mkv?Static=true",
                    session = "ps_keep",
                )
            val mp4Target =
                PlaybackTarget(
                    liveEmby,
                    Entry("2", "Movie2", versionSpec = VersionSpec(container = "MP4")),
                    "http://127.0.0.1:${srv.localPort}/Videos/2/stream?Static=true",
                )
            val resMkv = resolveDiscInternal(mkvTarget, blockSourceOpener = { t -> AuthReaderMvcBlockSource(t.url, t.headers) })
            val resMp4 = resolveDiscInternal(mp4Target, blockSourceOpener = { t -> AuthReaderMvcBlockSource(t.url, t.headers) })
            assertSame(mkvTarget, resMkv)
            assertSame(mp4Target, resMp4)
            assertEquals("ps_keep", resMkv.session)
            assertEquals("resolveDisc must issue strictly 0 HTTP requests for Emby MKV & MP4", 0, serverHits.get())
        } finally {
            runCatching { srv.close() }
            worker.join(1000)
        }
    }

    // ==================== 9. Binary .sup Subtitle Protection & Subtitle Header Isolation ====================

    @Test
    fun `SubtitleCharset protects binary sup PGS bytes and resolves subtitle client headers without CDN credential cross-contamination`() {
        val supUrl = "https://emby.example.com/Videos/1/ms1/Subtitles/3/Stream.sup"
        val assUrl = "https://emby.example.com/Videos/1/ms1/Subtitles/2/Stream.ass"
        val videoInSubtitlesDir = "https://emby.example.com/media/subtitles/movie.mkv"

        assertTrue(SubtitleCharset.isBinarySubtitleUrl(supUrl, MimeTypes.APPLICATION_PGS, "pgssub"))
        assertFalse(SubtitleCharset.isTextSubtitleUrl(supUrl, MimeTypes.APPLICATION_PGS, "pgssub"))
        assertFalse(SubtitleCharset.isTextSubtitleUrl(videoInSubtitlesDir))
        assertTrue(SubtitleCharset.isTextSubtitleUrl(assUrl, MimeTypes.TEXT_SSA, "ass"))

        val rawPgsBytes =
            byteArrayOf(
                0x50, 0x47, 0x00, 0x01, 0xFF.toByte(), 0xFE.toByte(),
                0x80.toByte(), 0x90.toByte(), 0xC0.toByte(), 0xAF.toByte(), 0x16, 0x00,
            )
        val gbkSrtBytes = "1\n00:00:01,000 --> 00:00:03,000\n中文字幕测试\n".toByteArray(Charset.forName("GB18030"))
        assertFalse(
            "Sanity check: transcodeToUtf8 would corrupt raw PGS binary bytes if .sup wasn't excluded",
            rawPgsBytes.contentEquals(SubtitleCharset.transcodeToUtf8(rawPgsBytes)),
        )
        assertEquals("1\n00:00:01,000 --> 00:00:03,000\n中文字幕测试\n", String(SubtitleCharset.transcodeToUtf8(gbkSrtBytes), Charsets.UTF_8))

        val explicitTextSet = setOf(assUrl)
        val excludedMedia = setOf(videoInSubtitlesDir)
        assertFalse(SubtitleCharset.shouldTranscodeSubtitleUrl(supUrl, explicitTextSet, excludedMedia))
        assertFalse(SubtitleCharset.shouldTranscodeSubtitleUrl(supUrl, setOf(supUrl), excludedMedia))
        assertFalse(SubtitleCharset.shouldTranscodeSubtitleUrl(videoInSubtitlesDir, explicitTextSet, excludedMedia))
        assertFalse(SubtitleCharset.shouldTranscodeSubtitleUrl(videoInSubtitlesDir, null, excludedMedia))
        assertTrue(SubtitleCharset.shouldTranscodeSubtitleUrl(assUrl, explicitTextSet, excludedMedia))
        assertTrue(
            SubtitleCharset.shouldTranscodeSubtitleUrl(
                "https://aisubtitle.hdslb.com/bfs/ai_subtitle/prod/111.json",
                explicitTextSet,
                excludedMedia,
            )
        )

        // Emby subtitle HTTP client config MUST isolate from primary video cross-origin CDN headers
        val embySrc =
            SourceInstance(
                kind = Kind.EMBY,
                name = "EmbyIso",
                root = "https://emby.example.com/emby",
                user = "u",
                secret = "emby_tok_iso",
                accountScope = "u1",
                id = "dev-sub-iso",
            )
        val cdnEffectiveHeaders =
            mapOf(
                "User-Agent" to "CDN-UA/1.0",
                "Authorization" to "Bearer cdn_secret_bearer",
                "Cookie" to "cdn_sess=xyz",
                "Referer" to "https://cdn-ref.example.net/",
            )
        val embySubCfg =
            resolveSubtitleClientConfig(
                source = embySrc,
                effectiveHeaders = cdnEffectiveHeaders,
                parsedAllowedUrls = listOf(safe("https://cdn.example.net/video.mkv"), safe("https://emby.example.com/emby/sub.srt")),
            )
        assertEquals(listOf(safe("https://emby.example.com/emby")), embySubCfg.allowedOriginUrls)
        assertEquals("emby_tok_iso", embySubCfg.headers["X-Emby-Token"])
        assertNotNull(embySubCfg.headers["X-Emby-Authorization"])
        assertNull("Emby subtitle client MUST NOT inherit CDN Authorization", embySubCfg.headers["Authorization"])
        assertNull("Emby subtitle client MUST NOT inherit CDN Cookie", embySubCfg.headers["Cookie"])
        assertNull("Emby subtitle client MUST NOT inherit CDN Referer", embySubCfg.headers["Referer"])

        // Live mock server verification: Emby subtitle request receives Emby auth & NO CDN auth,
        // while a cross-origin external subtitle strips Emby auth and keeps only User-Agent
        val embySubAuthSeen = CopyOnWriteArrayList<String?>()
        val embySubEmbyTokSeen = CopyOnWriteArrayList<String?>()
        val crossSubEmbyTokSeen = CopyOnWriteArrayList<String?>()
        val crossSubUaSeen = CopyOnWriteArrayList<String?>()

        val (embySubSrv, embySubWorker) =
            startMockHttpServer { req, out ->
                embySubAuthSeen += req.headers["authorization"]
                embySubEmbyTokSeen += req.headers["x-emby-token"]
                writeHttpResponse(out, "200 OK", mapOf("Content-Type" to "text/plain"), "WEBVTT\n".toByteArray())
            }
        val (crossSubSrv, crossSubWorker) =
            startMockHttpServer { req, out ->
                crossSubEmbyTokSeen += req.headers["x-emby-token"]
                crossSubUaSeen += req.headers["user-agent"]
                writeHttpResponse(out, "200 OK", mapOf("Content-Type" to "text/plain"), "WEBVTT\n".toByteArray())
            }
        try {
            val liveEmby =
                SourceInstance(
                    kind = Kind.EMBY,
                    name = "LiveSubIso",
                    root = "http://127.0.0.1:${embySubSrv.localPort}/emby",
                    user = "u",
                    secret = "emby_live_tok",
                    accountScope = "u1",
                    id = "dev-live-sub-iso",
                )
            val cfg =
                resolveSubtitleClientConfig(
                    source = liveEmby,
                    effectiveHeaders = cdnEffectiveHeaders,
                    parsedAllowedUrls = listOf(safe("http://127.0.0.1:${crossSubSrv.localPort}/video.mkv")),
                )
            val subClient =
                buildSubtitleScopedHttpClient(
                    base = client,
                    source = liveEmby,
                    allowedOriginUrls = cfg.allowedOriginUrls,
                    hasInitialAuthHeaders = cfg.headers.isNotEmpty(),
                )
            // Same-origin Emby subtitle
            val reqSame =
                Request.Builder()
                    .url("http://127.0.0.1:${embySubSrv.localPort}/emby/Videos/1/Subtitles/2/Stream.srt")
                    .apply { cfg.headers.forEach { (k, v) -> header(k, v) } }
                    .build()
            subClient.newCall(reqSame).execute().use { assertEquals(200, it.code) }
            assertEquals(listOf("emby_live_tok"), embySubEmbyTokSeen.toList())
            assertTrue("Emby subtitle server must NEVER receive CDN Authorization header", embySubAuthSeen.all { it == null })

            // Cross-origin subtitle
            val reqCross =
                Request.Builder()
                    .url("http://127.0.0.1:${crossSubSrv.localPort}/ext/sub.srt")
                    .apply { cfg.headers.forEach { (k, v) -> header(k, v) } }
                    .build()
            subClient.newCall(reqCross).execute().use { assertEquals(200, it.code) }
            assertTrue("Cross-origin subtitle server must NEVER receive X-Emby-Token", crossSubEmbyTokSeen.all { it == null })
            assertTrue("Cross-origin subtitle server must retain User-Agent", crossSubUaSeen.single()?.startsWith("PureVideo/") == true)
        } finally {
            runCatching { embySubSrv.close() }
            runCatching { crossSubSrv.close() }
            embySubWorker.join(1000)
            crossSubWorker.join(1000)
        }

        // Bilibili subtitle config preserves full effectiveHeaders (Referer / Origin / User-Agent)
        val biliSrc = SourceInstance(Kind.BILI, "Bili", "https://api.bilibili.com", "u", "", "123")
        val biliHeaders = mapOf("Referer" to "https://www.bilibili.com/", "Origin" to "https://www.bilibili.com", "User-Agent" to "Mozilla/5.0")
        val biliAllowed = listOf(safe("https://upos.bilivideo.com/v.m4s"))
        val biliSubCfg = resolveSubtitleClientConfig(biliSrc, biliHeaders, biliAllowed)
        assertEquals(biliHeaders, biliSubCfg.headers)
        assertEquals(biliAllowed, biliSubCfg.allowedOriginUrls)
    }

    // ==================== 10. Secret Scrubbing: PureAssJni Log & OfflineModels Persistence ====================

    @Test
    fun `sanitizeSubtitleTrackKeyForLog and OfflineModels strip api_key PlaySessionId and userinfo before logging or disk persistence`() {
        // PureAssJni log sanitization
        assertEquals(
            "https://emby.example.com/emby/Videos/101/ms1/Subtitles/2/Stream.ass",
            sanitizeSubtitleTrackKeyForLog(
                "https://alice:topsecret@emby.example.com/emby/Videos/101/ms1/Subtitles/2/Stream.ass?PlaySessionId=ps1&api_key=SECRET_KEY#frag"
            ),
        )
        assertEquals("ass_0", sanitizeSubtitleTrackKeyForLog("ass_0"))

        // stripSensitiveUrlQueryParams scrubs sensitive query params & userinfo while preserving safe query args
        val scrubbedVideo =
            stripSensitiveUrlQueryParams(
                "https://u:pw@emby.example.com/emby/Videos/101/stream.mkv?Static=true&MediaSourceId=ms1&PlaySessionId=ps_99&api_key=TOP_SECRET&Tag=v1"
            )
        assertFalse("api_key must be stripped", "TOP_SECRET" in scrubbedVideo || "api_key" in scrubbedVideo.lowercase())
        assertFalse("PlaySessionId must be stripped", "ps_99" in scrubbedVideo || "playsessionid" in scrubbedVideo.lowercase())
        assertFalse("userinfo must be stripped", "pw@" in scrubbedVideo)
        assertTrue(scrubbedVideo.startsWith("https://emby.example.com/emby/Videos/101/stream.mkv?"))
        assertTrue("Static=true" in scrubbedVideo)
        assertTrue("MediaSourceId=ms1" in scrubbedVideo)
        assertTrue("Tag=v1" in scrubbedVideo)

        // Non-HTTP URLs remain untouched
        assertEquals("smb://nas/share/movie.mkv", stripSensitiveUrlQueryParams("smb://nas/share/movie.mkv"))
        assertEquals("file:///sdcard/movie.mkv", stripSensitiveUrlQueryParams("file:///sdcard/movie.mkv"))

        // OfflineIndexStore.saveTaskIndex writes index.json with zero api_key / PlaySessionId in remoteUrl, remotePosterUrl, remoteSubs
        val tmpDir = Files.createTempDirectory("pv_offline_scrub_test").toFile()
        try {
            val task =
                OfflineTask(
                    taskId = "task_scrub_1",
                    sourceId = "src_emby",
                    sourceName = "MyEmby",
                    sourceKind = Kind.EMBY.name,
                    itemId = "item_1",
                    title = "Test Movie",
                    remoteUrl = "https://emby.example.com/emby/Videos/1/stream.mkv?Static=true&PlaySessionId=ps_secret&api_key=EMBY_API_KEY_123",
                    remotePosterUrl = "https://emby.example.com/emby/Items/1/Images/Primary?maxWidth=520&api_key=EMBY_API_KEY_123",
                    remoteSubs =
                        listOf(
                            ExternalSubtitle(
                                url = "https://emby.example.com/emby/Videos/1/ms1/Subtitles/2/Stream.ass?PlaySessionId=ps_secret&api_key=EMBY_API_KEY_123",
                                label = "简体中文",
                                language = "chi",
                                mimeType = MimeTypes.TEXT_SSA,
                                codec = "ass",
                            )
                        ),
                    status = OfflineStatus.QUEUED,
                )
            OfflineIndexStore.saveTaskIndex(tmpDir, task)
            val diskText = File(tmpDir, "index.json").readText()
            assertFalse("index.json MUST NOT contain api_key", "EMBY_API_KEY_123" in diskText || "api_key" in diskText.lowercase())
            assertFalse("index.json MUST NOT contain PlaySessionId", "ps_secret" in diskText || "playsessionid" in diskText.lowercase())

            val loaded = OfflineIndexStore.loadTaskIndex(tmpDir)!!
            assertEquals("https://emby.example.com/emby/Videos/1/stream.mkv?Static=true", loaded.remoteUrl)
            assertEquals("https://emby.example.com/emby/Items/1/Images/Primary?maxWidth=520", loaded.remotePosterUrl)
            assertEquals(
                "https://emby.example.com/emby/Videos/1/ms1/Subtitles/2/Stream.ass",
                loaded.remoteSubs.single().url,
            )
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ==================== 11. Dedicated Playback Pool, Timeouts & refreshPlaybackTarget Session ====================

    @Test
    fun `Emby preserves 15s 30s timeouts uses dedicated playback pool and refreshPlaybackTarget preserves session`() {
        val embySrc = SourceInstance(Kind.EMBY, "Emby", "https://emby.example.com", "u", "tok", "u1")
        val target =
            PlaybackTarget(
                source = embySrc,
                item = Entry("1", "Movie"),
                url = "https://emby.example.com/Videos/1/stream.mkv?Static=true",
                session = "old_session_id",
            )

        val timeouts = resolveScopedStreamTimeouts(embySrc, hasMultiCandidates = false, isLive = false)
        assertFalse(timeouts.agileFailover)
        assertEquals(15L, timeouts.connectTimeoutSec)
        assertEquals(30L, timeouts.readTimeoutSec)

        val playbackClient =
            buildPlaybackScopedHttpClient(
                base = client,
                source = embySrc,
                allowedOriginUrls = listOf(safe(target.url)),
                hasInitialAuthHeaders = true,
                hasMultiCandidates = false,
            )
        assertEquals(15_000, playbackClient.connectTimeoutMillis)
        assertEquals(30_000, playbackClient.readTimeoutMillis)
        assertNotSame("Playback must use dedicated Dispatcher isolated from API client", client.dispatcher, playbackClient.dispatcher)
        assertNotSame("Playback must use dedicated ConnectionPool isolated from API client", client.connectionPool, playbackClient.connectionPool)
        assertEquals(64, playbackClient.dispatcher.maxRequests)
        assertEquals(16, playbackClient.dispatcher.maxRequestsPerHost)
        assertTrue(playbackClient.cookieJar is OriginScopedMemoryCookieJar)

        val refreshedEmby =
            refreshPlaybackTarget(
                current = target,
                embyFetcher = { src, item ->
                    PlaybackTarget(
                        source = src,
                        item = item,
                        url = "https://emby.example.com/Videos/1/stream.mkv?Static=true&refreshed=1",
                        session = "fresh_session_id",
                    )
                },
            )
        assertEquals("fresh_session_id", refreshedEmby.session)

        val davSrc = SourceInstance(Kind.DAV, "Dav", "https://dav.example.com", "u", "pw", "")
        val davTarget = PlaybackTarget(davSrc, Entry("2", "File"), "https://dav.example.com/a.mkv", session = "dav_sess")
        val refreshedDav = refreshPlaybackTarget(current = davTarget)
        assertEquals("dav_sess", refreshedDav.session)
    }
}

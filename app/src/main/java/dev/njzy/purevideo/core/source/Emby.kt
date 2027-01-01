package dev.njzy.purevideo.core.source

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.njzy.purevideo.core.model.*
import java.net.URLEncoder
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.round
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*

private const val EMBY_FIELDS =
    "Overview,MediaSources,MediaStreams,Chapters,Path,ImageTags,BackdropImageTags," +
        "ParentBackdropItemId,ParentBackdropImageTags,ParentThumbItemId,ParentThumbImageTag," +
        "ParentLogoItemId,ParentLogoImageTag," +
        "SeriesPrimaryImageTag,SeriesName,ParentIndexNumber,IndexNumber,ProductionYear," +
        "CommunityRating,ChildCount,RecursiveItemCount"

private const val EMBY_EPISODE_FIELDS =
    "Overview,MediaSources,MediaStreams,Path,ImageTags,ParentThumbItemId,ParentThumbImageTag," +
        "ParentBackdropItemId,ParentBackdropImageTags,SeriesPrimaryImageTag,SeriesName," +
        "ParentIndexNumber,IndexNumber,ProductionYear,CommunityRating"

private const val EMBY_SEASON_ART_FIELDS =
    "Overview,ImageTags,SeriesPrimaryImageTag,ParentBackdropItemId,ParentBackdropImageTags," +
        "ParentLogoItemId,ParentLogoImageTag"

private val TOKEN_3D_REGEX =
    Regex("""(?i)(?:^|[.\s_\-\[\(/])(3D|MVC|HSBS|FSBS|HOU|FOU)(?:[.\s_\-\]\)/]|$)""")

private const val MIN_MEDIA_SKIP_SEGMENT_MS = 3_000L
private const val MAX_SERIES_PROVIDER_CACHE_ENTRIES = 128

private val embySeriesProviderIdsCache: MutableMap<String, Pair<String, String>> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, Pair<String, String>>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Pair<String, String>>?,
            ): Boolean = size > MAX_SERIES_PROVIDER_CACHE_ENTRIES
        }
    )

internal fun clearEmbySeriesProviderIdsCache() {
    embySeriesProviderIdsCache.clear()
}

private fun seriesProviderCacheKey(sourceId: String, seriesId: String): String =
    "${sourceId.trim()}|${seriesId.trim()}"

/**
 * Extracts normalized public catalog IDs (`Imdb` / `Tmdb`, case-insensitive keys) from an
 * Emby/Jellyfin item's `ProviderIds` object.
 */
fun parseEmbyProviderImdbAndTmdb(itemObj: JSONObject): Pair<String, String> {
    val providerKey = optCaseInsensitiveKey(itemObj, "ProviderIds") ?: return "" to ""
    val providers = itemObj.optJSONObject(providerKey) ?: return "" to ""
    val imdbKey = optCaseInsensitiveKey(providers, "Imdb")
    val tmdbKey = optCaseInsensitiveKey(providers, "Tmdb")
    val imdb = if (imdbKey != null) normalizeImdbId(providers.optString(imdbKey)) else ""
    val tmdb = if (tmdbKey != null) normalizeTmdbId(providers.optString(tmdbKey)) else ""
    return imdb to tmdb
}

private val jellyfinSkipSegmentsClient by lazy {
    client
        .newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .build()
}

fun defaultSkipSegmentLabel(kind: SkipSegmentKind): String =
    when (kind) {
        SkipSegmentKind.INTRO -> "跳过片头"
        SkipSegmentKind.RECAP -> "跳过前情提要"
        SkipSegmentKind.OUTRO -> "跳过片尾"
    }

/**
 * Pure Emby/Jellyfin chapter parser shared between list/detail parsing and `Emby.play()` full-item
 * backfill so native `MarkerType` (`IntroStart` / `IntroEnd` / `RecapStart` / `RecapEnd` /
 * `CreditsStart` / `CreditsEnd`) and MKV chapters are never dropped on episode playback.
 */
fun parseEmbyChapters(
    base: String,
    itemId: String,
    itemObj: JSONObject,
): List<Chapter> {
    val cleanBase = base.trimEnd('/')
    val cleanId = itemId.trim().ifBlank { itemObj.optString("Id").trim() }
    return itemObj.rows("Chapters").mapIndexed { i, c ->
        val rawName = if (c.isNull("Name")) "" else c.optString("Name").trim()
        val name = rawName.ifBlank { "第 ${i + 1} 章" }
        val at = (c.optLong("StartPositionTicks", 0L) / 10_000L).coerceAtLeast(0L)
        val markerType = if (c.isNull("MarkerType")) "" else c.optString("MarkerType").trim()
        val imgTag = if (c.isNull("ImageTag")) "" else c.optString("ImageTag").trim()
        val art =
            if (cleanBase.isNotBlank() && cleanId.isNotBlank()) {
                val tagSuffix =
                    if (imgTag.isNotBlank()) "&tag=${URLEncoder.encode(imgTag, "UTF-8")}" else ""
                "$cleanBase/Items/$cleanId/Images/Chapter/$i?maxWidth=360$tagSuffix"
            } else {
                ""
            }
        Chapter(
            name = name,
            at = at,
            art = art,
            markerType = markerType,
        )
    }
}

private fun optCaseInsensitiveKey(obj: JSONObject, vararg candidates: String): String? {
    val keys = obj.keys().asSequence().toList()
    for (wanted in candidates) {
        val hit = keys.firstOrNull { it.equals(wanted, ignoreCase = true) }
        if (hit != null && !obj.isNull(hit)) return hit
    }
    return null
}

private fun optStrictLong(obj: JSONObject, vararg keys: String): Long? {
    val hit = optCaseInsensitiveKey(obj, *keys) ?: return null
    return when (val raw = obj.opt(hit)) {
        is Number -> {
            val d = raw.toDouble()
            if (d.isFinite()) raw.toLong() else null
        }
        is String -> raw.trim().toLongOrNull()
        else -> null
    }
}

private fun optStrictDouble(obj: JSONObject, vararg keys: String): Double? {
    val hit = optCaseInsensitiveKey(obj, *keys) ?: return null
    return when (val raw = obj.opt(hit)) {
        is Number -> raw.toDouble().takeIf { it.isFinite() }
        is String -> raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        else -> null
    }
}

private fun parseJellyfinMediaSegmentsArray(arr: JSONArray): List<MediaSkipSegment> {
    val seen = LinkedHashSet<Triple<SkipSegmentKind, Long, Long>>()
    val out = ArrayList<MediaSkipSegment>(arr.length())
    for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val typeKey = optCaseInsensitiveKey(obj, "Type") ?: continue
        val kind =
            when (obj.optString(typeKey).trim().lowercase(Locale.ROOT)) {
                "intro",
                "introduction" -> SkipSegmentKind.INTRO
                "recap" -> SkipSegmentKind.RECAP
                "outro",
                "credits" -> SkipSegmentKind.OUTRO
                else -> continue
            }
        val startTicks = optStrictLong(obj, "StartTicks") ?: continue
        val endTicks = optStrictLong(obj, "EndTicks") ?: continue
        if (startTicks < 0L || endTicks <= startTicks) continue
        val startMs = startTicks / 10_000L
        val endMs = endTicks / 10_000L
        if (endMs <= startMs + MIN_MEDIA_SKIP_SEGMENT_MS) continue
        if (seen.add(Triple(kind, startMs, endMs))) {
            out +=
                MediaSkipSegment(
                    kind = kind,
                    startMs = startMs,
                    endMs = endMs,
                    label = defaultSkipSegmentLabel(kind),
                    source = "jellyfin_media_segments",
                )
        }
    }
    return out.sortedBy { it.startMs }
}

/**
 * Pure JVM parser for Jellyfin 10.10+ official `GET /MediaSegments/{itemId}` payloads.
 * Maps `Intro`/`Recap`/`Outro` (`StartTicks`/`EndTicks` in 100 ns ticks) and ignores
 * `Commercial`/`Preview`/`Unknown` or invalid intervals (`endMs <= startMs + 3_000L`).
 */
fun parseJellyfinMediaSegments(payload: JSONObject): List<MediaSkipSegment> {
    val itemsKey = optCaseInsensitiveKey(payload, "Items")
    val arr = if (itemsKey != null) payload.optJSONArray(itemsKey) else null
    return if (arr != null) parseJellyfinMediaSegmentsArray(arr) else emptyList()
}

fun parseJellyfinMediaSegments(rawJson: String): List<MediaSkipSegment> {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return emptyList()
    return runCatching {
        when {
            trimmed.startsWith("[") -> parseJellyfinMediaSegmentsArray(JSONArray(trimmed))
            trimmed.startsWith("{") -> parseJellyfinMediaSegments(JSONObject(trimmed))
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}

private fun parseIntroSkipperSlot(
    kind: SkipSegmentKind,
    segObj: JSONObject,
): MediaSkipSegment? {
    val validKey = optCaseInsensitiveKey(segObj, "Valid")
    if (validKey != null && !segObj.optBoolean(validKey, true)) return null
    val startSec = optStrictDouble(segObj, "IntroStart", "Start") ?: return null
    val endSec = optStrictDouble(segObj, "IntroEnd", "End") ?: return null
    if (startSec < 0.0 || endSec <= startSec) return null
    val startMs = round(startSec * 1000.0).toLong()
    val endMs = round(endSec * 1000.0).toLong()
    if (endMs <= startMs + MIN_MEDIA_SKIP_SEGMENT_MS) return null
    return MediaSkipSegment(
        kind = kind,
        startMs = startMs,
        endMs = endMs,
        label = defaultSkipSegmentLabel(kind),
        source = "jellyfin_intro_skipper",
    )
}

/**
 * Pure JVM parser for legacy Jellyfin Intro Skipper plugin `GET /Episode/{itemId}/IntroSkipperSegments`.
 * Supports `Introduction`/`Intro`, `Recap`, and `Credits`/`Outro` objects with `IntroStart`/`IntroEnd`
 * or `Start`/`End` float-second fields (plus flat legacy single-intro payloads).
 */
fun parseJellyfinIntroSkipperSegments(payload: JSONObject): List<MediaSkipSegment> {
    val slots =
        listOf(
            SkipSegmentKind.INTRO to arrayOf("Introduction", "Intro"),
            SkipSegmentKind.RECAP to arrayOf("Recap"),
            SkipSegmentKind.OUTRO to arrayOf("Credits", "Outro"),
        )
    val seen = LinkedHashSet<Triple<SkipSegmentKind, Long, Long>>()
    val out = ArrayList<MediaSkipSegment>(3)
    for ((kind, keys) in slots) {
        val hitKey = optCaseInsensitiveKey(payload, *keys) ?: continue
        val segObj = payload.optJSONObject(hitKey) ?: continue
        val parsed = parseIntroSkipperSlot(kind, segObj) ?: continue
        if (seen.add(Triple(parsed.kind, parsed.startMs, parsed.endMs))) {
            out += parsed
        }
    }
    // Backwards-compatible fallback for older flat Intro Skipper objects returning top-level IntroStart/IntroEnd
    if (out.isEmpty()) {
        parseIntroSkipperSlot(SkipSegmentKind.INTRO, payload)?.let { out += it }
    }
    return out.sortedBy { it.startMs }
}

fun parseJellyfinIntroSkipperSegments(rawJson: String): List<MediaSkipSegment> {
    val trimmed = rawJson.trim()
    if (!trimmed.startsWith("{")) return emptyList()
    return runCatching { parseJellyfinIntroSkipperSegments(JSONObject(trimmed)) }
        .getOrDefault(emptyList())
}

fun connectEmby(
    name: String,
    base: String,
    user: String,
    pw: String,
    key: String,
    existingId: String? = null,
    existingSecret: String = "",
    existingAccountScope: String = "",
    identityMode: String? = null,
    compatPresetId: String? = null,
    customClientName: String? = null,
    customDeviceName: String? = null,
    customClientVersion: String? = null,
    customUserAgent: String? = null,
): SourceInstance =
    connectMediaServer(
        kind = Kind.EMBY,
        name = name,
        base = base,
        user = user,
        pw = pw,
        key = key,
        existingId = existingId,
        existingSecret = existingSecret,
        existingAccountScope = existingAccountScope,
        identityMode = identityMode,
        compatPresetId = compatPresetId,
        customClientName = customClientName,
        customDeviceName = customDeviceName,
        customClientVersion = customClientVersion,
        customUserAgent = customUserAgent,
    )

fun connectJellyfin(
    name: String,
    base: String,
    user: String,
    pw: String,
    key: String,
    existingId: String? = null,
    existingSecret: String = "",
    existingAccountScope: String = "",
    identityMode: String? = null,
    compatPresetId: String? = null,
    customClientName: String? = null,
    customDeviceName: String? = null,
    customClientVersion: String? = null,
    customUserAgent: String? = null,
): SourceInstance =
    connectMediaServer(
        kind = Kind.JELLYFIN,
        name = name,
        base = base,
        user = user,
        pw = pw,
        key = key,
        existingId = existingId,
        existingSecret = existingSecret,
        existingAccountScope = existingAccountScope,
        identityMode = identityMode,
        compatPresetId = compatPresetId,
        customClientName = customClientName,
        customDeviceName = customDeviceName,
        customClientVersion = customClientVersion,
        customUserAgent = customUserAgent,
    )

private val TRAILING_WEB_NOISE_REGEX =
    Regex("""(?i)/web(?:/index\.html)?/?$""")

/**
 * Normalizes a user-pasted Emby / Jellyfin server root URL:
 * - Strips URL fragments (`#!/home`) and browser web-client suffixes (`/web/index.html`, `/web/`, `/web`)
 * - Preserves legitimate reverse-proxy custom subpaths such as `/emby`, `/jellyfin`, `/secret`
 * - Preserves `safe()` validation (rejecting embedded credentials or query strings)
 */
fun normalizeEmbyServerRoot(rawBase: String): String {
    val trimmed = rawBase.trim().substringBefore('#').trimEnd('/')
    val parsed = safe(trimmed)
    require(parsed.query == null)
    val cleanedPath =
        parsed.encodedPath
            .trimEnd('/')
            .replace(TRAILING_WEB_NOISE_REGEX, "")
            .trimEnd('/')
    val rebuilt =
        parsed
            .newBuilder()
            .encodedPath(if (cleanedPath.isEmpty()) "/" else cleanedPath)
            .fragment(null)
            .build()
            .toString()
            .trimEnd('/')
    return rebuilt
}

/**
 * Subpath-preserving relative URL resolver for Emby / Jellyfin reverse proxies (e.g. `/emby`,
 * `/jellyfin`, `/secret`).
 *
 * - Absolute `http://` / `https://` (case-insensitive) URLs are returned verbatim.
 * - Scheme-relative `//host/...` inherits `baseRoot`'s scheme.
 * - Root-relative `/...`:
 *   - If `baseRoot` carries a non-empty subpath `basePath` and `raw` does NOT already start with
 *     `$basePath/` (or exact `$basePath` / `$basePath?`, case-insensitive), preserves `$basePath`.
 *   - If `raw` ALREADY starts with `$basePath/`, resolves against origin to prevent `/emby/emby/...`.
 */
fun resolveEmbyRelativeUrl(baseRoot: String, rawPathOrUrl: String): String {
    val raw = rawPathOrUrl.trim()
    if (raw.isEmpty()) return ""
    if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
        return raw
    }
    val cleanBase = baseRoot.trim().trimEnd('/')
    val baseHttp =
        runCatching { safe(cleanBase) }.getOrNull()
            ?: cleanBase.toHttpUrlOrNull()
            ?: return if (raw.startsWith("/")) "$cleanBase$raw" else "$cleanBase/$raw"
    if (raw.startsWith("//")) {
        return "${baseHttp.scheme}:$raw"
    }
    if (raw.startsWith("/")) {
        val origin =
            baseHttp
                .newBuilder()
                .encodedPath("/")
                .query(null)
                .fragment(null)
                .build()
                .toString()
                .trimEnd('/')
        val basePath = baseHttp.encodedPath.trimEnd('/').let { if (it == "/") "" else it }
        if (basePath.isEmpty()) {
            return "$origin$raw"
        }
        val alreadyPrefixed =
            raw.equals(basePath, ignoreCase = true) ||
                raw.startsWith("$basePath/", ignoreCase = true) ||
                raw.startsWith("$basePath?", ignoreCase = true)
        return if (alreadyPrefixed) "$origin$raw" else "$origin$basePath$raw"
    }
    return "$cleanBase/$raw"
}

/**
 * Appends same-origin Emby / Jellyfin `api_key` and optional `PlaySessionId` query parameters
 * without duplicating existing keys and strictly NEVER appending credentials onto cross-origin URLs.
 */
fun appendEmbyQueryAuth(
    rawUrl: String,
    baseRoot: String,
    apiKey: String = "",
    playSessionId: String = "",
    includePlaySessionId: Boolean = true,
): String {
    if (rawUrl.isBlank()) return rawUrl
    val parsed = rawUrl.toHttpUrlOrNull() ?: return rawUrl
    val rootHttp = baseRoot.trim().trimEnd('/').toHttpUrlOrNull() ?: return rawUrl
    if (!parsed.same(rootHttp)) return rawUrl
    val existingLower = parsed.queryParameterNames.mapTo(HashSet()) { it.lowercase() }
    val builder = parsed.newBuilder()
    var changed = false
    if (includePlaySessionId && playSessionId.isNotBlank() && "playsessionid" !in existingLower) {
        builder.addQueryParameter("PlaySessionId", playSessionId)
        changed = true
    }
    if (apiKey.isNotBlank() && "api_key" !in existingLower && "apikey" !in existingLower) {
        builder.addQueryParameter("api_key", apiKey)
        changed = true
    }
    return if (changed) builder.build().toString() else rawUrl
}

private val IPV4_REGEX = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

/**
 * Returns true when a `MediaSource.Path` HTTP(S) URL points to a loopback, RFC1918/CGNAT/link-local
 * private address, or dotless/local internal hostname (e.g. `http://alist:5244/...`, `127.0.0.1`,
 * `192.168.x.x`, `10.x.x.x`, `172.16-31.x.x`) whose host differs from `serverRoot`.
 * Prevents unreachable container-internal STRM paths from preempting `DirectStreamUrl` or proxy 302.
 */
fun isPrivateOrUnreachableDirectPathUrl(rawUrl: String, serverRoot: String): Boolean {
    val sanitized = runCatching { sanitizeMediaUrl(rawUrl).url }.getOrNull() ?: return true
    val rootHttp = runCatching { safe(serverRoot.trim().trimEnd('/')) }.getOrNull()
    val host = sanitized.host.lowercase().trim('[', ']')
    if (host.isEmpty()) return true
    val isLoopback =
        host == "localhost" ||
            host == "localhost.localdomain" ||
            host == "::1" ||
            host == "0:0:0:0:0:0:0:1" ||
            host == "::" ||
            host == "0.0.0.0" ||
            host.startsWith("127.")
    if (rootHttp != null && sanitized.host.equals(rootHttp.host, ignoreCase = true)) {
        if (!isLoopback || sanitized.port == rootHttp.port) {
            return false
        }
    }
    if (isLoopback) {
        return true
    }
    val ipv4 = IPV4_REGEX.matchEntire(host)
    if (ipv4 != null) {
        val a = ipv4.groupValues[1].toIntOrNull() ?: return true
        val b = ipv4.groupValues[2].toIntOrNull() ?: return true
        val c = ipv4.groupValues[3].toIntOrNull() ?: return true
        val d = ipv4.groupValues[4].toIntOrNull() ?: return true
        if (a !in 0..255 || b !in 0..255 || c !in 0..255 || d !in 0..255) return true
        return a == 0 ||
            a == 10 ||
            a == 127 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127)
    }
    // IPv6 link-local (fe80::/10) or unique-local (fc00::/7)
    if (':' in host) {
        val firstHex = host.substringBefore(':').toIntOrNull(16)
        if (firstHex != null) {
            if ((firstHex and 0xFFC0) == 0xFE80) return true // fe80::/10
            if ((firstHex and 0xFE00) == 0xFC00) return true // fc00::/7
        }
        return false
    }
    // Single-label internal Docker/LAN hostname (e.g. `alist`, `openlist`, `nas`) or local TLDs
    if ('.' !in host) return true
    if (
        host.endsWith(".local") ||
            host.endsWith(".internal") ||
            host.endsWith(".lan") ||
            host.endsWith(".home.arpa")
    ) {
        return true
    }
    return false
}

/**
 * Builds the lightweight wildcard `DeviceProfile` JSON body for `POST /Items/{id}/PlaybackInfo`:
 * - Uses wildcard `{ "Type": "Video" }` / `{ "Type": "Audio" }` `DirectPlayProfiles` so official
 *   Emby / Jellyfin servers never reject DirectPlay due to a narrow codec/container allowlist.
 * - Declares all common embedded and external subtitle formats (`srt`, `subrip`, `ass`, `ssa`,
 *   `vtt`, `webvtt`, `ttml`, `mov_text`, `tx3g`, `pgssub`, `dvdsub`, `dvbsub`) so servers do not
 *   force subtitle burn-in transcoding.
 * - Intentionally omits `AutoOpenLiveStream = true` so backing out before playback never leaves
 *   dangling server-side live streams.
 */
fun buildEmbyPlaybackInfoRequestBody(
    mediaSourceId: String = "",
    maxStreamingBitrate: Long = 140_000_000L,
    profileName: String = DEFAULT_PUREVIDEO_CLIENT,
): JSONObject {
    val resolvedProfileName = profileName.trim().ifBlank { DEFAULT_PUREVIDEO_CLIENT }
    val directPlayProfiles =
        JSONArray()
            .put(JSONObject().put("Type", "Video"))
            .put(JSONObject().put("Type", "Audio"))
    val subtitleProfiles =
        JSONArray()
            .put(JSONObject().put("Format", "srt").put("Method", "External"))
            .put(JSONObject().put("Format", "subrip").put("Method", "External"))
            .put(JSONObject().put("Format", "ass").put("Method", "External"))
            .put(JSONObject().put("Format", "ssa").put("Method", "External"))
            .put(JSONObject().put("Format", "vtt").put("Method", "External"))
            .put(JSONObject().put("Format", "webvtt").put("Method", "External"))
            .put(JSONObject().put("Format", "ttml").put("Method", "External"))
            .put(JSONObject().put("Format", "pgssub").put("Method", "External"))
            .put(JSONObject().put("Format", "srt").put("Method", "Embed"))
            .put(JSONObject().put("Format", "subrip").put("Method", "Embed"))
            .put(JSONObject().put("Format", "ass").put("Method", "Embed"))
            .put(JSONObject().put("Format", "ssa").put("Method", "Embed"))
            .put(JSONObject().put("Format", "vtt").put("Method", "Embed"))
            .put(JSONObject().put("Format", "webvtt").put("Method", "Embed"))
            .put(JSONObject().put("Format", "ttml").put("Method", "Embed"))
            .put(JSONObject().put("Format", "mov_text").put("Method", "Embed"))
            .put(JSONObject().put("Format", "tx3g").put("Method", "Embed"))
            .put(JSONObject().put("Format", "pgssub").put("Method", "Embed"))
            .put(JSONObject().put("Format", "dvdsub").put("Method", "Embed"))
            .put(JSONObject().put("Format", "dvbsub").put("Method", "Embed"))
    val deviceProfile =
        JSONObject()
            .put("Name", resolvedProfileName)
            .put("MaxStreamingBitrate", maxStreamingBitrate)
            .put("DirectPlayProfiles", directPlayProfiles)
            .put("SubtitleProfiles", subtitleProfiles)
    val body =
        JSONObject()
            .put("MaxStreamingBitrate", maxStreamingBitrate)
            .put("EnableDirectPlay", true)
            .put("EnableDirectStream", true)
            .put("AllowVideoStreamCopy", true)
            .put("AllowAudioStreamCopy", true)
            .put("DeviceProfile", deviceProfile)
    if (mediaSourceId.isNotBlank()) {
        body.put("MediaSourceId", mediaSourceId)
    }
    return body
}

/**
 * Merges `MediaSource.RequiredHttpHeaders` onto candidate request headers while strictly enforcing
 * origin isolation: Emby server credentials (`X-Emby-Token`, `X-Emby-Authorization`) are NEVER
 * leaked to cross-origin direct links, while target-declared headers (such as `Referer`,
 * `User-Agent`, `Origin`, or custom CDN tokens) are preserved strictly on that target.
 */
fun mergeMediaSourceRequiredHeaders(
    baseHeaders: Map<String, String>,
    media: JSONObject?,
    targetUrl: HttpUrl,
    sourceRoot: HttpUrl?,
    basicAuthHeader: String? = null,
): Map<String, String> {
    val merged = LinkedHashMap<String, String>(baseHeaders)
    val sameAsServer = sourceRoot != null && targetUrl.same(sourceRoot)
    val reqHeaders = media?.optJSONObject("RequiredHttpHeaders")
    if (reqHeaders != null) {
        val keys = reqHeaders.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()?.trim().orEmpty()
            val cleanKey = sanitizeHttpHeaderValue(rawKey)
            val cleanVal = sanitizeHttpHeaderValue(reqHeaders.optString(rawKey))
            if (cleanKey.isBlank() || cleanVal.isBlank()) continue
            if (
                !sameAsServer &&
                    (cleanKey.equals("X-Emby-Token", ignoreCase = true) ||
                        cleanKey.equals("X-Emby-Authorization", ignoreCase = true))
            ) {
                continue
            }
            // Replace case-insensitively to avoid duplicate headers (e.g. User-Agent / user-agent)
            val existingKey = merged.keys.firstOrNull { it.equals(cleanKey, ignoreCase = true) }
            if (existingKey != null && existingKey != cleanKey) {
                merged.remove(existingKey)
            }
            merged[cleanKey] = cleanVal
        }
    }
    if (!basicAuthHeader.isNullOrBlank()) {
        val existingAuthKey = merged.keys.firstOrNull { it.equals("Authorization", ignoreCase = true) }
        if (existingAuthKey != null && existingAuthKey != "Authorization") {
            merged.remove(existingAuthKey)
        }
        merged["Authorization"] = basicAuthHeader
    }
    return merged
}

data class ResolvedEmbyPlaybackStream(
    val url: String,
    val headers: Map<String, String>,
)

/**
 * Pure JVM primary playback stream resolver for Emby / Jellyfin:
 * - ISO: `/Items/{downloadId}/Download?Static=true&MediaSourceId=...` (+ same-origin `api_key`).
 * - Non-ISO (3-tier priority):
 *   1. `DirectStreamUrl` (subpath-safe via `resolveEmbyRelativeUrl`, same-origin `PlaySessionId` & `api_key`)
 *   2. Public reachable `http(s)://` `MediaSource.Path` when `SupportsDirectPlay != false` and
 *      `!isPrivateOrUnreachableDirectPathUrl` (preserves direct public `.strm` playback without NAS proxy)
 *   3. Fallback `/Videos/{id}/stream.{ext}?Static=true&MediaSourceId=...&PlaySessionId=...&api_key=...`
 */
fun resolveEmbyPlaybackStream(
    source: SourceInstance,
    itemId: String,
    media: JSONObject?,
    fallbackContainer: String,
    mediaId: String,
    isIso: Boolean,
    playSessionId: String,
    appVersion: String = pureVideoAppVersion,
): ResolvedEmbyPlaybackStream {
    val b = source.root.trimEnd('/')
    val rootHttp = runCatching { safe(b) }.getOrNull()

    fun finalizeStream(
        rawHref: String,
        appendAuthQuery: Boolean,
        includePlaySessionId: Boolean,
    ): ResolvedEmbyPlaybackStream? {
        if (rawHref.isBlank()) return null
        val withAuth =
            if (appendAuthQuery) {
                appendEmbyQueryAuth(
                    rawUrl = rawHref,
                    baseRoot = b,
                    apiKey = source.secret,
                    playSessionId = playSessionId,
                    includePlaySessionId = includePlaySessionId,
                )
            } else {
                rawHref
            }
        val sanitized = runCatching { sanitizeMediaUrl(withAuth) }.getOrNull() ?: return null
        val baseHeaders = source.headersForUrl(sanitized.url, appVersion = appVersion)
        val mergedHeaders =
            mergeMediaSourceRequiredHeaders(
                baseHeaders = baseHeaders,
                media = media,
                targetUrl = sanitized.url,
                sourceRoot = rootHttp,
                basicAuthHeader = sanitized.basicAuthHeader,
            )
        return ResolvedEmbyPlaybackStream(
            url = sanitized.url.toString(),
            headers = mergedHeaders,
        )
    }

    if (isIso) {
        val isoPath =
            buildEmbyStreamPath(
                base = b,
                itemId = itemId,
                mediaSourceId = mediaId,
                isIso = true,
                container = fallbackContainer,
            )
        val isoUrl = url(isoPath, "Static" to true, "MediaSourceId" to mediaId)
        return finalizeStream(isoUrl, appendAuthQuery = true, includePlaySessionId = false)
            ?: ResolvedEmbyPlaybackStream(isoUrl, source.auth(appVersion))
    }

    val direct = media?.optString("DirectStreamUrl").orEmpty().trim()
    if (direct.isNotBlank()) {
        val resolvedDirect = resolveEmbyRelativeUrl(b, direct)
        finalizeStream(resolvedDirect, appendAuthQuery = true, includePlaySessionId = true)?.let {
            return it
        }
    }

    val original = media?.optString("Path").orEmpty().trim()
    val supportsDirectPlay = media?.optBoolean("SupportsDirectPlay", true) ?: true
    if (
        supportsDirectPlay &&
            (original.startsWith("http://", ignoreCase = true) ||
                original.startsWith("https://", ignoreCase = true)) &&
            !isPrivateOrUnreachableDirectPathUrl(original, b)
    ) {
        finalizeStream(original, appendAuthQuery = false, includePlaySessionId = false)?.let {
            return it
        }
    }

    val streamPath =
        buildEmbyStreamPath(
            base = b,
            itemId = itemId,
            mediaSourceId = mediaId,
            isIso = false,
            container = fallbackContainer,
        )
    val streamUrl = url(streamPath, "Static" to true, "MediaSourceId" to mediaId)
    return finalizeStream(streamUrl, appendAuthQuery = true, includePlaySessionId = true)
        ?: ResolvedEmbyPlaybackStream(streamUrl, source.auth(appVersion))
}

fun connectMediaServer(
    kind: Kind,
    name: String,
    base: String,
    user: String,
    pw: String,
    key: String,
    existingId: String? = null,
    existingSecret: String = "",
    existingAccountScope: String = "",
    identityMode: String? = null,
    compatPresetId: String? = null,
    customClientName: String? = null,
    customDeviceName: String? = null,
    customClientVersion: String? = null,
    customUserAgent: String? = null,
): SourceInstance {
    require(kind == Kind.EMBY || kind == Kind.JELLYFIN)
    val b = normalizeEmbyServerRoot(base)
    require(safe(b).query == null)
    val resolvedId = existingId?.takeIf { it.isNotBlank() } ?: java.util.UUID.randomUUID().toString()
    val normMode = ClientIdentityMode.fromId(identityMode).id
    val normPreset = if (normMode == ClientIdentityMode.COMPAT.id) compatPresetId?.trim()?.takeIf { it.isNotBlank() } else null
    val normClient = if (normMode == ClientIdentityMode.CUSTOM.id) sanitizeMediaBrowserParam(customClientName).ifBlank { null } else null
    val normDevice = if (normMode == ClientIdentityMode.CUSTOM.id) sanitizeMediaBrowserParam(customDeviceName).ifBlank { null } else null
    val normVer = if (normMode == ClientIdentityMode.CUSTOM.id) sanitizeMediaBrowserParam(customClientVersion).ifBlank { null } else null
    val normUa = if (normMode == ClientIdentityMode.CUSTOM.id) sanitizeHttpHeaderValue(customUserAgent).ifBlank { null } else null

    fun buildSource(secretValue: String, scopeValue: String) =
        SourceInstance(
            kind = kind,
            name = name,
            root = b,
            user = user,
            secret = secretValue,
            accountScope = scopeValue,
            id = resolvedId,
            identityMode = normMode,
            compatPresetId = normPreset,
            customClientName = normClient,
            customDeviceName = normDevice,
            customClientVersion = normVer,
            customUserAgent = normUa,
        )

    // Editing an existing source without re-typing password or API key reuses the stored token & DeviceId
    if (
        pw.isBlank() &&
            key.isBlank() &&
            existingSecret.isNotBlank() &&
            existingAccountScope.isNotBlank() &&
            existingAccountScope != "guest"
    ) {
        return buildSource(existingSecret, existingAccountScope)
    }

    val probe = buildSource(key, "guest")
    if (key.isBlank()) {
        val j =
            json(
                "$b/Users/AuthenticateByName",
                probe.auth(),
                JSONObject().put("Username", user).put("Pw", pw),
            )
        return buildSource(
            secretValue = j.getString("AccessToken"),
            scopeValue = j.getJSONObject("User").getString("Id"),
        )
    }
    val usersReqBuilder = Request.Builder().url(safe("$b/Users"))
    probe.auth().forEach { (k, v) -> usersReqBuilder.header(k, v) }
    val usersResp = client.newCall(usersReqBuilder.build()).execute()
    val usersCode = usersResp.code
    val usersBody = usersResp.use { if (it.isSuccessful) it.body?.string().orEmpty() else "" }
    if (usersCode == 403) {
        // Non-admin API keys return 403 on GET /Users; fall back cleanly to GET /Users/Me
        val me =
            runCatching { json("$b/Users/Me", probe.auth()) }.getOrNull()
                ?: throw Failure("认证失败或无访问权限")
        val meId = me.optString("Id").trim()
        val meName = me.optString("Name").trim()
        if (meId.isBlank()) throw Failure("认证失败或无访问权限")
        if (user.isNotBlank() && meName.isNotBlank() && !meName.equals(user, ignoreCase = true)) {
            throw Failure("请指定此密钥对应的用户名")
        }
        return buildSource(secretValue = key, scopeValue = meId)
    }
    if (usersCode !in 200..299) {
        throw Failure(
            when (usersCode) {
                401,
                403 -> "认证失败或无访问权限"
                404 -> "资源不存在"
                412 -> "访问受限，请稍后再试"
                else -> "连接失败 · HTTP $usersCode"
            }
        )
    }
    val users = JSONArray(usersBody)
    val userObjects = (0 until users.length()).map { users.getJSONObject(it) }
    val account =
        userObjects.singleOrNull { user.isBlank() || it.getString("Name") == user }
            ?: userObjects.singleOrNull { it.optString("Name").equals(user, ignoreCase = true) }
            ?: throw Failure("请指定此密钥对应的用户名")
    return buildSource(secretValue = key, scopeValue = account.getString("Id"))
}

private val NON_VIDEO_COLLECTION_TYPES =
    setOf("music", "books", "audiobooks", "photos", "playlists", "livetv")

fun parseEmbyViews(j: JSONObject): List<NavigationNode> {
    val order = mapOf("movies" to 0, "tvshows" to 1, "boxsets" to 3)
    return j.rows("Items")
        .map {
            NavigationNode(
                id = it.getString("Id"),
                name = it.optString("Name"),
                type = it.optString("CollectionType").lowercase(),
            )
        }
        .filterNot { it.type in NON_VIDEO_COLLECTION_TYPES }
        .sortedBy { order[it.type] ?: 2 }
}

fun embySortQuery(sort: Int): String =
    when (sort) {
        1 -> "SortBy=SortName&SortOrder=Ascending"
        2 -> "SortBy=CommunityRating,SortName&SortOrder=Descending"
        else -> "SortBy=DateCreated,SortName&SortOrder=Descending"
    }

fun embyItemsQuery(
    nodeId: String,
    collectionType: String,
    sort: Int = 0,
    startIndex: Int = 0,
    limit: Int = 60,
    fields: String = EMBY_FIELDS,
): String {
    val sortParams = embySortQuery(sort)
    val filter =
        when {
            nodeId == "fav" ->
                "Recursive=true&Filters=IsFavorite&IncludeItemTypes=Movie,Series,Episode,BoxSet&$sortParams"
            nodeId.startsWith("q:") ->
                "Recursive=true&IncludeItemTypes=Movie,Series,Episode,BoxSet&SearchTerm=" +
                    URLEncoder.encode(nodeId.drop(2), "UTF-8")
            collectionType == "movies" ->
                "ParentId=$nodeId&Recursive=true&IncludeItemTypes=Movie&$sortParams"
            collectionType == "tvshows" ->
                "ParentId=$nodeId&Recursive=true&IncludeItemTypes=Series&$sortParams"
            collectionType == "boxsets" ->
                "ParentId=$nodeId&Recursive=true&IncludeItemTypes=BoxSet&SortBy=SortName&SortOrder=Ascending"
            else -> "ParentId=$nodeId&SortBy=IsFolder,SortName&SortOrder=Ascending"
        }
    return "$filter&Limit=$limit&StartIndex=$startIndex&Fields=$fields&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb,Logo"
}

fun parseEmbyTags(item: JSONObject, source: JSONObject): List<String> {
    val tags = LinkedHashSet<String>()
    val streams = source.rows("MediaStreams")
    val video = streams.find { it.optString("Type") == "Video" } ?: JSONObject()
    val audioStreams = streams.filter { it.optString("Type") == "Audio" }
    val sourceName = source.optString("Name")
    val sourcePath = source.optString("Path")
    val container = source.optString("Container")
    val videoType = source.optString("VideoType")

    val iso =
        container.equals("iso", true) ||
            sourcePath.endsWith(".iso", true) ||
            videoType.equals("Iso", true) ||
            sourceName.endsWith("/ISO", true)
    if (iso) tags += "BD ISO"

    val has3d =
        (item.has("Video3DFormat") &&
            !item.isNull("Video3DFormat") &&
            item.optString("Video3DFormat").isNotBlank()) ||
            TOKEN_3D_REGEX.containsMatchIn(sourceName) ||
            TOKEN_3D_REGEX.containsMatchIn(sourcePath)
    if (has3d) tags += "3D"

    if (video.optInt("Width") >= 3800 || item.optInt("Width") >= 3800) tags += "4K"

    val range =
        listOf(
            video.optString("VideoRangeType"),
            video.optString("VideoRange"),
            video.optString("DisplayTitle"),
            video.optString("Title"),
            sourceName,
            sourcePath,
        ).joinToString(" ")
    if (
        range.contains("Dolby Vision", true) ||
            range.contains("DOVI", true) ||
            Regex("""(?i)(?:^|[^a-z0-9])DV(?:$|[^a-z0-9])""").containsMatchIn(range)
    ) {
        tags += "DV"
    } else if (
        range.contains("HDR Vivid", true) ||
            range.contains("HDRVivid", true) ||
            range.contains("HDR.Vivid", true) ||
            range.contains("HDR_Vivid", true) ||
            range.contains("CUVA", true)
    ) {
        tags += "HDR Vivid"
    } else if (range.contains("HDR10+", true) || range.contains("HDR10Plus", true)) {
        tags += "HDR10+"
    } else if (
        range.contains("HDR10", true) ||
            Regex("""(?i)(?:^|[.\s_\-])hdr(?:$|[.\s_\-])""").containsMatchIn(range)
    ) {
        tags += "HDR10"
    } else if (range.contains("HLG", true)) {
        tags += "HLG"
    }

    val audioBlob =
        buildString {
            append(sourceName)
            append(' ')
            append(sourcePath)
            audioStreams.forEach { st ->
                append(' ')
                append(st.optString("Codec"))
                append(' ')
                append(st.optString("Profile"))
                append(' ')
                append(st.optString("DisplayTitle"))
                append(' ')
                append(st.optString("Title"))
            }
        }
    val hasTrueHd =
        audioStreams.any { it.optString("Codec").equals("truehd", true) } ||
            audioBlob.contains("TrueHD", true)
    val hasAtmos =
        audioBlob.contains("Atmos", true) ||
            item.optString("Name").contains("杜比全景声") ||
            item.optString("Name").contains("Atmos", true)
    val hasDtsHd =
        audioBlob.contains("DTS-HD", true) || audioBlob.contains("DTSHD", true)
    val hasDtsX = audioBlob.contains("DTS:X", true) || audioBlob.contains("DTS-X", true)
    val maxCh = audioStreams.maxOfOrNull { it.optInt("Channels", 0) } ?: 0

    if (hasTrueHd) {
        val chTag =
            when {
                maxCh >= 8 || audioBlob.contains("7.1") -> "TrueHD 7.1"
                maxCh >= 6 || audioBlob.contains("5.1") -> "TrueHD 5.1"
                else -> "TrueHD"
            }
        tags += chTag
    } else if (hasDtsHd) {
        tags += "DTS-HD"
    }
    if (hasAtmos) tags += "Atmos"
    else if (hasDtsX) tags += "DTS:X"

    return tags.toList()
}

private val EDITION_PATTERNS: List<Pair<Regex, String>> =
    listOf(
        Regex("""(?i)导演剪辑版|导剪版|director'?s?[\s._-]*cut""") to "导演剪辑版",
        Regex("""(?i)终极剪辑版|终极版|ultimate[\s._-]*(?:cut|edition)""") to "终极剪辑版",
        Regex("""(?i)加长版|extended[\s._-]*(?:cut|edition)?""") to "加长版",
        Regex("""(?i)剧场版|theatrical[\s._-]*(?:cut|edition)?""") to "剧场版",
        Regex("""(?i)imax[\s._-]*enhanced|imax[\s._-]*版|(?:^|[.\s_\-\[(])imax(?:$|[.\s_\-\])])""") to "IMAX 版",
        Regex("""(?i)未删减版?|uncut|unrated""") to "未删减版",
        Regex("""(?i)重制版|remastered""") to "重制版",
    )

private val LANGUAGE_PATTERNS: List<Pair<Regex, String>> =
    listOf(
        Regex("""(?i)国粤双语""") to "国粤双语",
        Regex("""(?i)国英双语|中英双语""") to "国英双语",
        Regex("""(?i)国语配音|国语版?|国配|中配|mandarin""") to "国语配音",
        Regex("""(?i)粤语版?|粤配|cantonese""") to "粤语",
        Regex("""(?i)原声版?|原音版?""") to "原声版",
    )

private fun normalizeVideoCodecLabel(rawCodec: String, fallbackBlob: String): String {
    val c = rawCodec.trim().lowercase()
    return when {
        c in setOf("hevc", "h265", "hvc1", "hev1") -> "HEVC"
        c in setOf("av1", "av01") -> "AV1"
        c in setOf("h264", "avc", "avc1") -> "H.264"
        c == "vp9" -> "VP9"
        c == "vc1" -> "VC-1"
        c == "mpeg2video" -> "MPEG-2"
        Regex("""(?i)(?:^|[.\s_\-])(hevc|h\.?265|x265)(?:$|[.\s_\-])""").containsMatchIn(fallbackBlob) -> "HEVC"
        Regex("""(?i)(?:^|[.\s_\-])(av1)(?:$|[.\s_\-])""").containsMatchIn(fallbackBlob) -> "AV1"
        Regex("""(?i)(?:^|[.\s_\-])(h\.?264|x264|avc)(?:$|[.\s_\-])""").containsMatchIn(fallbackBlob) -> "H.264"
        else -> ""
    }
}

private fun formatVersionSize(bytes: Long): String =
    when {
        bytes >= 1073741824L -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
        bytes >= 1048576L -> "${bytes / 1048576L} MB"
        else -> ""
    }

private fun formatVersionBitrate(bps: Long): String =
    when {
        bps >= 1_000_000L -> String.format(java.util.Locale.US, "%.0f Mbps", bps / 1_000_000.0)
        bps >= 100_000L -> String.format(java.util.Locale.US, "%.1f Mbps", bps / 1_000_000.0)
        else -> ""
    }

fun parseEmbyVersionSpec(item: JSONObject, source: JSONObject): VersionSpec {
    val streams = source.rows("MediaStreams")
    val video = streams.find { it.optString("Type").equals("Video", true) } ?: JSONObject()
    val audioStreams = streams.filter { it.optString("Type").equals("Audio", true) }
    val rawName = source.optString("Name").trim()
    val path = source.optString("Path").trim()
    val container =
        source.optString("Container").trim().uppercase().ifBlank {
            path.substringAfterLast('/', "").substringAfterLast('.', "").uppercase()
        }.let { if (it == "STRM") "" else it }
    val videoType = source.optString("VideoType")
    val isIso =
        container.equals("ISO", true) ||
            path.endsWith(".iso", true) ||
            videoType.equals("Iso", true) ||
            rawName.endsWith("/ISO", true)
    val blob = "$rawName $path ${video.optString("DisplayTitle")} ${video.optString("Title")}"
    val is3d =
        (item.has("Video3DFormat") &&
            !item.isNull("Video3DFormat") &&
            item.optString("Video3DFormat").isNotBlank()) ||
            TOKEN_3D_REGEX.containsMatchIn(rawName) ||
            TOKEN_3D_REGEX.containsMatchIn(path)

    val vw = video.optInt("Width", 0).takeIf { it > 0 } ?: item.optInt("Width", 0)
    val vh = video.optInt("Height", 0).takeIf { it > 0 } ?: item.optInt("Height", 0)
    val resolution =
        when {
            vw >= 7000 || vh >= 4000 || Regex("""(?i)(?:^|[.\s_\-])(8k|4320p)(?:$|[.\s_\-])""").containsMatchIn(blob) -> "8K"
            vw >= 3600 || vh >= 2000 || Regex("""(?i)(?:^|[.\s_\-])(4k|2160p|uhd)(?:$|[.\s_\-])""").containsMatchIn(blob) -> "4K"
            vw >= 1800 || vh >= 1000 || Regex("""(?i)(?:^|[.\s_\-])(1080p|1080i|fhd)(?:$|[.\s_\-])""").containsMatchIn(blob) -> "1080P"
            vw >= 1200 || vh >= 700 || Regex("""(?i)(?:^|[.\s_\-])(720p)(?:$|[.\s_\-])""").containsMatchIn(blob) -> "720P"
            else -> ""
        }

    val colorHint = parseEmbyVideoColorHint(source)
    val tags = parseEmbyTags(item, source)
    val hdrTag = colorHint?.hdrFormatTag.orEmpty().ifBlank {
        tags.firstOrNull { it in setOf("DV", "HDR Vivid", "HDR10+", "HDR10", "HLG") }.orEmpty()
    }
    val hasGenericHdrInName =
        hdrTag.isBlank() && Regex("""(?i)(?:^|[.\s_\-])hdr(?:$|[.\s_\-])""").containsMatchIn(blob)
    val hdrLabel =
        when {
            hdrTag == "DV" -> "杜比视界"
            hdrTag == "HDR Vivid" -> "HDR Vivid"
            hdrTag == "HDR10+" -> "HDR10+"
            hdrTag == "HDR10" -> "HDR10"
            hdrTag == "HLG" -> "HLG"
            hasGenericHdrInName -> "HDR"
            else -> ""
        }

    val videoCodec = normalizeVideoCodecLabel(video.optString("Codec"), blob)

    val audioBlob =
        buildString {
            append(rawName)
            append(' ')
            append(path)
            audioStreams.forEach { st ->
                append(' ')
                append(st.optString("Codec"))
                append(' ')
                append(st.optString("Profile"))
                append(' ')
                append(st.optString("DisplayTitle"))
                append(' ')
                append(st.optString("Title"))
            }
        }
    val maxCh = audioStreams.maxOfOrNull { it.optInt("Channels", 0) } ?: 0
    val chSuffix =
        when {
            maxCh >= 8 || audioBlob.contains("7.1") -> " 7.1"
            maxCh >= 6 || audioBlob.contains("5.1") -> " 5.1"
            else -> ""
        }
    val audioLabel =
        when {
            audioBlob.contains("Atmos", true) -> "Atmos"
            audioBlob.contains("DTS:X", true) || audioBlob.contains("DTS-X", true) -> "DTS:X"
            audioStreams.any { it.optString("Codec").equals("truehd", true) } || audioBlob.contains("TrueHD", true) ->
                "TrueHD$chSuffix"
            audioBlob.contains("DTS-HD MA", true) || audioBlob.contains("DTS-HD.MA", true) ->
                "DTS-HD MA$chSuffix"
            audioBlob.contains("DTS-HD", true) || audioBlob.contains("DTSHD", true) ->
                "DTS-HD$chSuffix"
            audioStreams.any { it.optString("Codec").equals("dts", true) || it.optString("Codec").equals("dca", true) } ->
                "DTS$chSuffix"
            audioStreams.any { it.optString("Codec").equals("eac3", true) } ->
                "EAC3$chSuffix"
            audioStreams.any { it.optString("Codec").equals("ac3", true) } ->
                "AC-3$chSuffix"
            audioStreams.any { it.optString("Codec").equals("flac", true) } -> "FLAC"
            audioStreams.any { it.optString("Codec").equals("aac", true) } -> "AAC"
            else -> ""
        }

    return VersionSpec(
        rawName = rawName,
        path = path,
        resolution = resolution,
        hdrLabel = hdrLabel,
        is3d = is3d,
        isIso = isIso,
        videoCodec = videoCodec,
        audioLabel = audioLabel,
        container = container,
        sizeBytes = source.optLong("Size", 0L),
        bitrateBps = source.optLong("Bitrate", 0L),
    )
}

private fun stripCommonEdges(names: List<String>): List<String> {
    if (names.size <= 1) return names.map { it.trim() }
    val cleaned =
        names.map { raw ->
            raw.substringAfterLast('/')
                .replace(Regex("""(?i)\.(mkv|mp4|iso|m2ts|ts|mov|avi|webm)$"""), "")
                .trim()
        }
    var prefixLen = cleaned.minOf { it.length }
    for (i in 1 until cleaned.size) {
        var j = 0
        while (j < prefixLen && cleaned[0][j].equals(cleaned[i][j], ignoreCase = true)) j++
        prefixLen = j
    }
    // Snap prefix back to separator boundary so we never chop a word in half
    val first = cleaned[0]
    while (prefixLen > 0 && first[prefixLen - 1].isLetterOrDigit()) {
        // Keep full boundary if the next char is a separator across all strings
        val allAtSep = cleaned.all { it.length == prefixLen || !it[prefixLen].isLetterOrDigit() }
        if (allAtSep) break
        prefixLen--
    }
    val afterPrefix = cleaned.map { it.drop(prefixLen).trimStart('.', '_', '-', ' ', '[', '(', '/') }
    var suffixLen = afterPrefix.minOf { it.length }
    for (i in 1 until afterPrefix.size) {
        var j = 0
        val a = afterPrefix[0]
        val b = afterPrefix[i]
        while (j < suffixLen && a[a.length - 1 - j].equals(b[b.length - 1 - j], ignoreCase = true)) j++
        suffixLen = j
    }
    val firstPost = afterPrefix[0]
    while (suffixLen > 0 && firstPost[firstPost.length - suffixLen].isLetterOrDigit()) {
        val allAtSep =
            afterPrefix.all { it.length == suffixLen || !it[it.length - suffixLen - 1].isLetterOrDigit() }
        if (allAtSep) break
        suffixLen--
    }
    return afterPrefix.map { s ->
        s.dropLast(suffixLen)
            .trim('.', '_', '-', ' ', '[', ']', '(', ')', '/')
            .replace(Regex("""[._]+"""), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
    }
}

private fun inferSpecForEntry(e: Entry): VersionSpec {
    e.versionSpec?.let { return it }
    val raw = e.name.trim()
    val tags = e.tags
    val isIso = e.iso || tags.any { it.equals("BD ISO", true) } || raw.endsWith(".iso", true)
    val is3d =
        tags.any { it.equals("3D", true) || it.equals("3D MVC", true) } ||
            TOKEN_3D_REGEX.containsMatchIn(raw)
    val res =
        when {
            tags.any { it.equals("4K", true) } || Regex("""(?i)(?:^|[.\s_\-])(4k|2160p|uhd)(?:$|[.\s_\-])""").containsMatchIn(raw) -> "4K"
            Regex("""(?i)(?:^|[.\s_\-])(1080p|fhd)(?:$|[.\s_\-])""").containsMatchIn(raw) -> "1080P"
            Regex("""(?i)(?:^|[.\s_\-])(720p)(?:$|[.\s_\-])""").containsMatchIn(raw) -> "720P"
            else -> ""
        }
    val hdr =
        when {
            tags.any { it.equals("DV", true) } || Regex("""(?i)dolby[\s._-]*vision|dovi|(?:^|[.\s_\-])dv(?:$|[.\s_\-])""").containsMatchIn(raw) -> "杜比视界"
            tags.any { it.equals("HDR Vivid", true) } || raw.contains("HDR Vivid", true) -> "HDR Vivid"
            tags.any { it.equals("HDR10+", true) } || raw.contains("HDR10+", true) -> "HDR10+"
            tags.any { it.equals("HDR10", true) || it.equals("HDR", true) } || Regex("""(?i)(?:^|[.\s_\-])hdr(?:10)?(?:$|[.\s_\-])""").containsMatchIn(raw) -> "HDR10"
            tags.any { it.equals("HLG", true) } || Regex("""(?i)(?:^|[.\s_\-])hlg(?:$|[.\s_\-])""").containsMatchIn(raw) -> "HLG"
            else -> ""
        }
    val codec = normalizeVideoCodecLabel("", raw)
    val audio =
        when {
            tags.any { it.equals("Atmos", true) } || raw.contains("Atmos", true) -> "Atmos"
            tags.any { it.equals("DTS:X", true) } || raw.contains("DTS:X", true) -> "DTS:X"
            tags.any { it.startsWith("TrueHD", true) } -> tags.first { it.startsWith("TrueHD", true) }
            tags.any { it.startsWith("DTS-HD", true) } -> tags.first { it.startsWith("DTS-HD", true) }
            raw.contains("TrueHD", true) -> "TrueHD"
            raw.contains("DTS-HD", true) -> "DTS-HD"
            else -> ""
        }
    val container = raw.substringAfterLast('.', "").uppercase().takeIf { it in setOf("ISO", "MKV", "MP4", "M2TS", "TS") }.orEmpty()
    return VersionSpec(
        rawName = raw,
        resolution = res,
        hdrLabel = hdr,
        is3d = is3d,
        isIso = isIso,
        videoCodec = codec,
        audioLabel = audio,
        container = container,
        sizeBytes = e.size,
    )
}

/**
 * Compares all media versions of a title and synthesizes ultra-clear, non-truncated two-line labels
 * (`primary` + `secondary` + optional `diffBadge`) that highlight the exact differences between
 * versions (e.g., 4K 杜比视界 vs 3D MVC 原盘, 导演剪辑版 vs 剧场版, 62.5 GB Remux vs 18.2 GB,
 * or stripped unique filename fragments when technical specs are otherwise identical).
 */
fun buildDistinctVersionLabels(versions: List<Entry>): List<DistinctVersionLabel> {
    if (versions.isEmpty()) return emptyList()
    val specs = versions.map { inferSpecForEntry(it) }
    val rawNames = specs.mapIndexed { idx, sp -> sp.rawName.ifBlank { versions[idx].name } }
    val uniqueFrags = stripCommonEdges(rawNames)

    val editions =
        specs.mapIndexed { idx, sp ->
            val blob = "${sp.rawName} ${sp.path} ${versions[idx].name}"
            EDITION_PATTERNS.firstOrNull { (rx, _) -> rx.containsMatchIn(blob) }?.second.orEmpty()
        }
    val languages =
        specs.mapIndexed { idx, sp ->
            val blob = "${sp.rawName} ${sp.path} ${versions[idx].name}"
            LANGUAGE_PATTERNS.firstOrNull { (rx, _) -> rx.containsMatchIn(blob) }?.second.orEmpty()
        }
    val isRemuxFlags =
        specs.mapIndexed { idx, sp ->
            val blob = "${sp.rawName} ${sp.path} ${versions[idx].name}"
            !sp.isIso && Regex("""(?i)(?:^|[.\s_\-])remux(?:$|[.\s_\-])""").containsMatchIn(blob)
        }

    val hasAnyHdrSameRes =
        specs.groupBy { it.resolution }.mapValues { (_, list) -> list.any { it.hdrLabel.isNotBlank() } }

    val basePrimaries =
        specs.mapIndexed { idx, sp ->
            when {
                sp.isIso && sp.is3d ->
                    if (sp.resolution == "4K") "4K 3D 原盘" else "3D MVC 原盘"
                sp.isIso ->
                    if (sp.resolution.isNotBlank()) "${sp.resolution} 蓝光原盘" else "蓝光原盘"
                sp.is3d ->
                    listOf(sp.resolution, "3D").filter { it.isNotBlank() }.joinToString(" ")
                sp.resolution.isNotBlank() && sp.hdrLabel.isNotBlank() ->
                    "${sp.resolution} ${sp.hdrLabel}"
                sp.resolution.isNotBlank() ->
                    if (hasAnyHdrSameRes[sp.resolution] == true) "${sp.resolution} SDR"
                    else sp.resolution
                sp.hdrLabel.isNotBlank() -> sp.hdrLabel
                uniqueFrags[idx].isNotBlank() -> uniqueFrags[idx].take(20)
                else -> "版本 ${idx + 1}"
            }
        }

    // Group indices with identical base primary labels to highlight exact differentiators
    val primaries = basePrimaries.toMutableList()
    val diffBadges = MutableList(versions.size) { "" }
    val groups = basePrimaries.indices.groupBy { basePrimaries[it] }

    // Even without primary collision, surface notable edition cues (e.g. 导演剪辑版 / 剧场版) when editions vary
    val distinctEditions = editions.toSet()
    if (distinctEditions.size > 1) {
        editions.forEachIndexed { idx, ed ->
            if (ed.isNotBlank()) diffBadges[idx] = ed
        }
    }

    for ((_, indices) in groups) {
        if (indices.size <= 1) continue

        // Try differentiators in descending human clarity order
        val edSet = indices.map { editions[it] }.toSet()
        if (edSet.size == indices.size && edSet.all { it.isNotBlank() }) {
            indices.forEach { i -> diffBadges[i] = editions[i] }
            continue
        }
        val langSet = indices.map { languages[it] }.toSet()
        if (langSet.size == indices.size && langSet.all { it.isNotBlank() }) {
            indices.forEach { i -> diffBadges[i] = languages[i] }
            continue
        }
        val remuxSet = indices.map { isRemuxFlags[it] }.toSet()
        if (remuxSet.size == indices.size) {
            indices.forEach { i ->
                diffBadges[i] = if (isRemuxFlags[i]) "Remux" else formatVersionSize(specs[i].sizeBytes).ifBlank { "精压版" }
            }
            continue
        }
        val codecSet = indices.map { specs[it].videoCodec }.toSet()
        if (codecSet.size == indices.size && codecSet.all { it.isNotBlank() }) {
            indices.forEach { i -> diffBadges[i] = specs[i].videoCodec }
            continue
        }
        val audioSet = indices.map { specs[it].audioLabel }.toSet()
        if (audioSet.size == indices.size && audioSet.all { it.isNotBlank() }) {
            indices.forEach { i -> diffBadges[i] = specs[i].audioLabel }
            continue
        }
        val sizeLabels = indices.map { formatVersionSize(specs[it].sizeBytes) }
        if (sizeLabels.toSet().size == indices.size && sizeLabels.all { it.isNotBlank() }) {
            indices.forEachIndexed { pos, i -> diffBadges[i] = sizeLabels[pos] }
            continue
        }
        val brLabels = indices.map { formatVersionBitrate(specs[it].bitrateBps) }
        if (brLabels.toSet().size == indices.size && brLabels.all { it.isNotBlank() }) {
            indices.forEachIndexed { pos, i -> diffBadges[i] = brLabels[pos] }
            continue
        }
        val fragLabels = indices.map { uniqueFrags[it] }
        if (fragLabels.toSet().size == indices.size && fragLabels.all { it.isNotBlank() }) {
            indices.forEachIndexed { pos, i -> diffBadges[i] = fragLabels[pos].take(16) }
            continue
        }
        // Mixed partial diffs (e.g. one has edition/language/remux, others differ by size/frag)
        val used = HashSet<String>()
        indices.forEachIndexed { pos, i ->
            val candidate =
                listOf(
                    editions[i],
                    languages[i],
                    if (isRemuxFlags[i]) "Remux" else "",
                    formatVersionSize(specs[i].sizeBytes),
                    formatVersionBitrate(specs[i].bitrateBps),
                    uniqueFrags[i].take(16),
                ).firstOrNull { it.isNotBlank() && used.add(it) } ?: "版本 ${pos + 1}"
            diffBadges[i] = candidate
        }
    }

    return versions.indices.map { i ->
        val sp = specs[i]
        val sizeText = formatVersionSize(sp.sizeBytes)
        val brText = formatVersionBitrate(sp.bitrateBps)
        val badge = diffBadges[i]
        val secParts = LinkedHashSet<String>()
        if (sp.isIso && sp.resolution.isNotBlank() && sp.resolution !in primaries[i]) {
            secParts += sp.resolution
        }
        if (editions[i].isNotBlank() && editions[i] != badge) secParts += editions[i]
        if (languages[i].isNotBlank() && languages[i] != badge) secParts += languages[i]
        if (sp.videoCodec.isNotBlank() && sp.videoCodec != badge) secParts += sp.videoCodec
        if (sp.audioLabel.isNotBlank() && sp.audioLabel != badge) secParts += sp.audioLabel
        if (sizeText.isNotBlank() && sizeText != badge) {
            secParts += sizeText
        } else if (brText.isNotBlank() && brText != badge) {
            secParts += brText
        }
        if (secParts.isEmpty() && sp.container.isNotBlank() && !sp.isIso) {
            secParts += sp.container
        }
        if (secParts.isEmpty() && uniqueFrags[i].isNotBlank() && uniqueFrags[i] != primaries[i] && uniqueFrags[i] != badge) {
            secParts += uniqueFrags[i].take(24)
        }
        if (secParts.isEmpty() && sizeText.isNotBlank()) {
            secParts += sizeText
        }
        if (secParts.isEmpty() && brText.isNotBlank()) {
            secParts += brText
        }
        DistinctVersionLabel(
            primary = primaries[i],
            secondary = secParts.take(3).joinToString(" · ").ifBlank { sp.container.ifBlank { "默认流" } },
            diffBadge = badge,
        )
    }
}

/**
 * Extracts authoritative ffprobe-derived HDR / Dolby Vision / colorimetry metadata from an Emby
 * MediaSource so Frame 0 enters the right GPU tone-mapping pipeline even when Matroska omits EBML
 * Colour elements (0x55B0) and carries transfer/primaries solely in HEVC SPS VUI.
 */
fun parseEmbyVideoColorHint(source: JSONObject): VideoColorHint? {
    val video =
        source.rows("MediaStreams").firstOrNull { it.optString("Type").equals("Video", true) }
            ?: return null
    val codec = video.optString("Codec").trim().lowercase()
    val rangeType = video.optString("VideoRangeType").trim()
    val range = video.optString("VideoRange").trim()
    val title = video.optString("DisplayTitle").trim()
    val videoTitle = video.optString("Title").trim()
    val sourceName = source.optString("Name").trim()
    val sourcePath = source.optString("Path").trim()
    val colorTransferStr = video.optString("ColorTransfer").trim().lowercase()
    val colorSpaceStr = video.optString("ColorSpace").trim().lowercase()
    val colorPrimariesStr = video.optString("ColorPrimaries").trim().lowercase()
    val colorRangeStr = video.optString("ColorRange").trim().lowercase()
    val dvProfile = video.optInt("DvProfile", 0)
    val rangeBlob = "$rangeType $range $title $videoTitle"
    val extendedBlob = "$rangeBlob $sourceName $sourcePath"

    val isDv =
        dvProfile > 0 ||
            rangeBlob.contains("Dolby Vision", true) ||
            rangeBlob.contains("DOVI", true) ||
            Regex("""(?i)\bDV\b""").containsMatchIn(rangeBlob)

    val isHdrVivid =
        !isDv &&
            (extendedBlob.contains("HDR Vivid", true) ||
                extendedBlob.contains("HDRVivid", true) ||
                extendedBlob.contains("HDR-Vivid", true) ||
                extendedBlob.contains("HDR.Vivid", true) ||
                extendedBlob.contains("HDR_Vivid", true) ||
                extendedBlob.contains("CUVA", true) ||
                extendedBlob.contains("菁彩", true))

    val isHdr10Plus =
        !isDv &&
            !isHdrVivid &&
            (extendedBlob.contains("HDR10+", true) || extendedBlob.contains("HDR10Plus", true))

    val isHlg =
        colorTransferStr.contains("arib-std-b67") ||
            colorTransferStr.contains("hlg") ||
            rangeBlob.contains("HLG", true)

    val isPq =
        colorTransferStr.contains("smpte2084") ||
            colorTransferStr.contains("2084") ||
            colorTransferStr == "pq" ||
            isHdrVivid ||
            isHdr10Plus ||
            rangeBlob.contains("HDR10", true) ||
            (!isHlg && (rangeType.contains("HDR", true) || range.equals("HDR", true)))

    val hdrFormatTag =
        when {
            isDv -> "DV"
            isHdrVivid -> "HDR Vivid"
            isHdr10Plus -> "HDR10+"
            isHlg -> "HLG"
            isPq -> "HDR10"
            else -> ""
        }

    val sampleMime =
        when {
            isDv -> MimeTypes.VIDEO_DOLBY_VISION
            codec in setOf("hevc", "h265", "hvc1", "hev1") -> MimeTypes.VIDEO_H265
            codec in setOf("h264", "avc", "avc1") -> MimeTypes.VIDEO_H264
            codec == "av1" || codec == "av01" -> MimeTypes.VIDEO_AV1
            codec == "vp9" -> MimeTypes.VIDEO_VP9
            else -> ""
        }

    val codecsStr =
        if (isDv && dvProfile > 0) "dvhe.%02d.06".format(dvProfile)
        else ""

    val colorTransfer =
        when {
            isHlg -> C.COLOR_TRANSFER_HLG
            isPq || isDv -> C.COLOR_TRANSFER_ST2084
            colorTransferStr.contains("bt709") ||
                colorTransferStr.contains("smpte170m") ||
                colorTransferStr.contains("bt470") ||
                range.equals("SDR", true) -> C.COLOR_TRANSFER_SDR
            else -> Format.NO_VALUE
        }

    val colorSpace =
        when {
            colorSpaceStr.contains("bt2020") || colorPrimariesStr.contains("bt2020") ->
                C.COLOR_SPACE_BT2020
            colorSpaceStr.contains("bt709") || colorPrimariesStr.contains("bt709") ->
                C.COLOR_SPACE_BT709
            colorSpaceStr.contains("smpte170m") ||
                colorSpaceStr.contains("bt470") ||
                colorSpaceStr.contains("bt601") -> C.COLOR_SPACE_BT601
            colorTransfer == C.COLOR_TRANSFER_ST2084 || colorTransfer == C.COLOR_TRANSFER_HLG ->
                C.COLOR_SPACE_BT2020
            else -> Format.NO_VALUE
        }

    val colorRange =
        when {
            colorRangeStr == "pc" || colorRangeStr == "full" || colorRangeStr == "jpeg" ->
                C.COLOR_RANGE_FULL
            colorRangeStr == "tv" || colorRangeStr == "limited" || colorRangeStr == "mpeg" ->
                C.COLOR_RANGE_LIMITED
            else -> Format.NO_VALUE
        }

    if (sampleMime.isBlank() && colorTransfer == Format.NO_VALUE && colorSpace == Format.NO_VALUE) {
        return null
    }
    return VideoColorHint(
        sampleMimeType = sampleMime,
        codecs = codecsStr,
        colorSpace = colorSpace,
        colorTransfer = colorTransfer,
        colorRange = colorRange,
        hdrFormatTag = hdrFormatTag,
    )
}

private fun embyImageUrl(
    base: String,
    itemId: String,
    imageType: String,
    tag: String,
    maxWidth: Int,
    index: Int? = null,
): String {
    if (itemId.isBlank()) return ""
    val path =
        if (index != null) "$base/Items/$itemId/Images/$imageType/$index"
        else "$base/Items/$itemId/Images/$imageType"
    val suffix = if (tag.isNotBlank()) "&tag=${URLEncoder.encode(tag, "UTF-8")}" else ""
    return "$path?maxWidth=$maxWidth&quality=90$suffix"
}

fun parseEmbyEntry(base: String, j: JSONObject, forEpisodeList: Boolean = false): Entry {
    val id = j.getString("Id")
    val itemType = j.optString("Type")
    val v = j.rows("MediaSources").firstOrNull() ?: j
    val tags = parseEmbyTags(j, v)
    val streams = v.rows("MediaStreams")

    val iso =
        v.optString("Container").equals("iso", true) ||
            v.optString("Path").endsWith(".iso", true) ||
            v.optString("VideoType").equals("Iso", true) ||
            v.optString("Name").endsWith("/ISO", true)

    val imgTags = j.child("ImageTags")
    val primaryTag = imgTags.optString("Primary").ifBlank { j.optString("PrimaryImageTag") }
    val thumbTag = imgTags.optString("Thumb")
    val ownBackTag = j.optJSONArray("BackdropImageTags")?.optString(0).orEmpty()
    val parentBackId = j.optString("ParentBackdropItemId")
    val parentBackTag = j.optJSONArray("ParentBackdropImageTags")?.optString(0).orEmpty()
    val parentThumbId = j.optString("ParentThumbItemId")
    val parentThumbTag = j.optString("ParentThumbImageTag")
    val seriesId = j.optString("SeriesId")
    val seriesPrimaryTag = j.optString("SeriesPrimaryImageTag")

    val art =
        if (itemType == "Episode") {
            when {
                primaryTag.isNotBlank() -> embyImageUrl(base, id, "Primary", primaryTag, 640)
                thumbTag.isNotBlank() -> embyImageUrl(base, id, "Thumb", thumbTag, 640)
                parentThumbId.isNotBlank() ->
                    embyImageUrl(base, parentThumbId, "Thumb", parentThumbTag, 640)
                parentBackId.isNotBlank() ->
                    embyImageUrl(base, parentBackId, "Backdrop", parentBackTag, 640, 0)
                seriesId.isNotBlank() ->
                    embyImageUrl(base, seriesId, "Primary", seriesPrimaryTag, 520)
                else -> ""
            }
        } else {
            when {
                primaryTag.isNotBlank() -> embyImageUrl(base, id, "Primary", primaryTag, 520)
                seriesId.isNotBlank() && seriesPrimaryTag.isNotBlank() ->
                    embyImageUrl(base, seriesId, "Primary", seriesPrimaryTag, 520)
                thumbTag.isNotBlank() -> embyImageUrl(base, id, "Thumb", thumbTag, 520)
                ownBackTag.isNotBlank() -> embyImageUrl(base, id, "Backdrop", ownBackTag, 640, 0)
                parentThumbId.isNotBlank() ->
                    embyImageUrl(base, parentThumbId, "Thumb", parentThumbTag, 520)
                parentBackId.isNotBlank() ->
                    embyImageUrl(base, parentBackId, "Backdrop", parentBackTag, 640, 0)
                else -> ""
            }
        }

    val banner =
        if (itemType == "Episode") {
            when {
                thumbTag.isNotBlank() -> embyImageUrl(base, id, "Thumb", thumbTag, 720)
                primaryTag.isNotBlank() -> embyImageUrl(base, id, "Primary", primaryTag, 720)
                parentThumbId.isNotBlank() ->
                    embyImageUrl(base, parentThumbId, "Thumb", parentThumbTag, 720)
                parentBackId.isNotBlank() ->
                    embyImageUrl(base, parentBackId, "Backdrop", parentBackTag, 1280, 0)
                seriesId.isNotBlank() -> embyImageUrl(base, seriesId, "Backdrop", "", 1280, 0)
                else -> art
            }
        } else {
            when {
                ownBackTag.isNotBlank() -> embyImageUrl(base, id, "Backdrop", ownBackTag, 1600, 0)
                parentBackId.isNotBlank() ->
                    embyImageUrl(base, parentBackId, "Backdrop", parentBackTag, 1600, 0)
                thumbTag.isNotBlank() -> embyImageUrl(base, id, "Thumb", thumbTag, 1280)
                parentThumbId.isNotBlank() ->
                    embyImageUrl(base, parentThumbId, "Thumb", parentThumbTag, 1280)
                else -> art
            }
        }

    val ownLogoTag = imgTags.optString("Logo")
    val parentLogoId = j.optString("ParentLogoItemId")
    val parentLogoTag = j.optString("ParentLogoImageTag")
    val logo =
        when {
            ownLogoTag.isNotBlank() -> embyImageUrl(base, id, "Logo", ownLogoTag, 720)
            parentLogoId.isNotBlank() && parentLogoTag.isNotBlank() ->
                embyImageUrl(base, parentLogoId, "Logo", parentLogoTag, 720)
            else -> ""
        }

    val rawName = j.optString("Name")
    val seriesName = j.optString("SeriesName")
    val seasonNum = j.optInt("ParentIndexNumber", 0)
    val epNum = j.optInt("IndexNumber", 0)
    val seCode =
        when {
            seasonNum > 0 && epNum > 0 -> "S%02dE%02d".format(seasonNum, epNum)
            epNum > 0 -> "E%02d".format(epNum)
            else -> ""
        }
    val year = j.optInt("ProductionYear", 0)
    val ratingRaw = j.optDouble("CommunityRating", 0.0)
    val rating = if (ratingRaw > 0.0) "%.1f".format(ratingRaw) else ""
    val childCount = j.optInt("ChildCount", 0)

    val displayName =
        if (itemType == "Episode" && !forEpisodeList && seriesName.isNotBlank()) {
            if (seCode.isNotBlank()) "$seriesName · $seCode $rawName" else "$seriesName · $rawName"
        } else {
            rawName
        }

    val subtitle =
        when (itemType) {
            "Episode" ->
                if (forEpisodeList) {
                    seCode.ifBlank { "第 ${epNum.coerceAtLeast(1)} 集" }
                } else {
                    listOfNotNull(seriesName.takeIf { it.isNotBlank() }, seCode.takeIf { it.isNotBlank() })
                        .joinToString(" · ")
                }
            "Series" ->
                listOfNotNull(
                        year.takeIf { it > 0 }?.toString(),
                        childCount.takeIf { it > 0 }?.let { "$it 季" },
                        rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
                    )
                    .joinToString(" · ")
            "BoxSet" ->
                listOfNotNull(childCount.takeIf { it > 0 }?.let { "共 $it 部" }).joinToString(" · ")
            else ->
                listOfNotNull(
                        year.takeIf { it > 0 }?.toString(),
                        rating.takeIf { it.isNotBlank() }?.let { "★ $it" },
                    )
                    .joinToString(" · ")
        }

    val info = j.child("UserData")
    val tracks =
        streams
            .filter { it.optString("Type") in listOf("Audio", "Subtitle") }
            .map { it.optString("DisplayTitle").ifBlank { it.optString("Codec") } }
            .filter { it.isNotBlank() }

    val isGenericFolder = j.optBoolean("IsFolder") && itemType !in setOf("Series", "BoxSet", "Season")

    return Entry(
        id = id,
        name = displayName,
        art = art,
        banner = banner,
        note = j.optString("Overview"),
        folder = isGenericFolder,
        version = v.optString("Id"),
        progress = info.optLong("PlaybackPositionTicks") / 10000L,
        duration = j.optLong("RunTimeTicks") / 10000L,
        tags = tags,
        subs = tracks,
        chapters = parseEmbyChapters(base, id, j),
        iso = iso,
        size = v.optLong("Size", 0L),
        fav = info.optBoolean("IsFavorite"),
        itemType = itemType,
        subtitle = subtitle,
        seriesId = seriesId,
        year = year,
        rating = rating,
        colorHint = parseEmbyVideoColorHint(v),
        versionSpec = parseEmbyVersionSpec(j, v),
        logo = logo,
    )
}

/** Extracts Director & top Cast members with portrait URLs from Emby/Jellyfin item People array. */
fun parseEmbyCast(base: String, item: JSONObject, limit: Int = 12): List<CastMember> {
    val people = item.rows("People")
    if (people.isEmpty()) return emptyList()
    val ordered =
        people.sortedBy { p ->
            when (p.optString("Type").lowercase()) {
                "director" -> 0
                "actor" -> 1
                "writer" -> 2
                else -> 3
            }
        }
    return ordered
        .filter { it.optString("Name").isNotBlank() }
        .distinctBy { it.optString("Id").ifBlank { it.optString("Name") } }
        .take(limit)
        .map { p ->
            val pid = p.optString("Id")
            val tag = p.optString("PrimaryImageTag")
            val typeLabel =
                when (p.optString("Type").lowercase()) {
                    "director" -> "导演"
                    "writer" -> "编剧"
                    else -> p.optString("Role").trim()
                }
            CastMember(
                id = pid.ifBlank { p.optString("Name") },
                name = p.optString("Name").trim(),
                role = typeLabel,
                art = if (pid.isNotBlank() && tag.isNotBlank()) embyImageUrl(base, pid, "Primary", tag, 240) else "",
            )
        }
}

private val EMBY_SAFE_AUDIO_CONTAINERS =
    setOf("mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "webm", "wma")

private val EMBY_THEME_AUDIO_FILE_REGEX =
    Regex("""(?i)(?:^|[/\\])theme\.(?:strm|mp3|flac|m4a|aac|ogg|opus|wav|wma)$""")

/**
 * Resolves a Series entry whose top-level `ImageTags` were omitted (e.g. Emby multi-folder series
 * merge under `SortBy=DateCreated` returning the newer folder's Series ID with empty `ImageTags`,
 * while its merged Seasons carry the twin Series' `SeriesId` + `SeriesPrimaryImageTag` +
 * `ParentBackdropItemId` / Season Primary poster).
 */
fun resolveEmbySeriesFallbackArtwork(
    base: String,
    entry: Entry,
    seasons: List<JSONObject>,
): Entry {
    if (seasons.isEmpty()) return entry
    var art = entry.art
    var banner = entry.banner
    var logo = entry.logo

    if (art.isBlank()) {
        val withSeriesTag =
            seasons.firstOrNull {
                it.optString("SeriesId").isNotBlank() &&
                    it.optString("SeriesPrimaryImageTag").isNotBlank()
            }
        if (withSeriesTag != null) {
            art =
                embyImageUrl(
                    base,
                    withSeriesTag.optString("SeriesId"),
                    "Primary",
                    withSeriesTag.optString("SeriesPrimaryImageTag"),
                    520,
                )
        }
    }
    if (art.isBlank()) {
        val regularSeason =
            seasons.firstOrNull { sObj ->
                sObj.optInt("IndexNumber", 0) > 0 &&
                    sObj.child("ImageTags").optString("Primary").isNotBlank()
            }
                ?: seasons.firstOrNull { sObj ->
                    sObj.child("ImageTags").optString("Primary").isNotBlank()
                }
        if (regularSeason != null) {
            art =
                embyImageUrl(
                    base,
                    regularSeason.optString("Id"),
                    "Primary",
                    regularSeason.child("ImageTags").optString("Primary"),
                    520,
                )
        }
    }
    if (art.isBlank()) {
        val withParentBack =
            seasons.firstOrNull { it.optString("ParentBackdropItemId").isNotBlank() }
        if (withParentBack != null) {
            val tag = withParentBack.optJSONArray("ParentBackdropImageTags")?.optString(0).orEmpty()
            art =
                embyImageUrl(
                    base,
                    withParentBack.optString("ParentBackdropItemId"),
                    "Backdrop",
                    tag,
                    640,
                    0,
                )
        }
    }

    if (banner.isBlank() || banner == entry.art) {
        val withParentBack =
            seasons.firstOrNull { it.optString("ParentBackdropItemId").isNotBlank() }
        if (withParentBack != null) {
            val tag = withParentBack.optJSONArray("ParentBackdropImageTags")?.optString(0).orEmpty()
            banner =
                embyImageUrl(
                    base,
                    withParentBack.optString("ParentBackdropItemId"),
                    "Backdrop",
                    tag,
                    1600,
                    0,
                )
        } else if (banner.isBlank() && art.isNotBlank()) {
            banner = art
        }
    }

    if (logo.isBlank()) {
        val withParentLogo =
            seasons.firstOrNull {
                it.optString("ParentLogoItemId").isNotBlank() &&
                    it.optString("ParentLogoImageTag").isNotBlank()
            }
        if (withParentLogo != null) {
            logo =
                embyImageUrl(
                    base,
                    withParentLogo.optString("ParentLogoItemId"),
                    "Logo",
                    withParentLogo.optString("ParentLogoImageTag"),
                    720,
                )
        }
    }

    return if (art == entry.art && banner == entry.banner && logo == entry.logo) entry
    else entry.copy(art = art, banner = banner, logo = logo)
}

/**
 * Returns true when an episode row in Emby is actually a `theme.strm` / `theme.mp3` sidecar file
 * mis-indexed as an unnumbered Episode (common on Emby 4.10+ with cloud `.strm` libraries).
 */
fun isEmbyFauxThemeEpisode(item: JSONObject): Boolean {
    val name = item.optString("Name").trim()
    if (!name.equals("theme", ignoreCase = true)) return false
    if (item.optInt("IndexNumber", 0) > 0) return false
    val path = item.optString("Path").trim()
    val ms = item.rows("MediaSources").firstOrNull()
    val msPath = ms?.optString("Path").orEmpty().trim()
    val container = ms?.optString("Container").orEmpty().trim().lowercase()
    return EMBY_THEME_AUDIO_FILE_REGEX.containsMatchIn(path) ||
        EMBY_THEME_AUDIO_FILE_REGEX.containsMatchIn(msPath) ||
        container == "strm"
}

/**
 * Extracts a playable theme audio stream URL from any faux `"theme"` episode (`theme.strm` /
 * `theme.mp3`) while filtering it out of the visible episode list.
 */
fun extractEmbyThemeFromRawEpisodes(
    base: String,
    rawEpisodes: List<JSONObject>,
): Pair<String, List<JSONObject>> {
    val cleanBase = base.trimEnd('/')
    var themeUrl = ""
    val filtered = ArrayList<JSONObject>(rawEpisodes.size)
    for (item in rawEpisodes) {
        if (isEmbyFauxThemeEpisode(item)) {
            if (themeUrl.isBlank()) {
                val id = item.optString("Id").trim()
                if (id.isNotBlank()) {
                    val ms = item.rows("MediaSources").firstOrNull()
                    val msId = ms?.optString("Id").orEmpty().trim()
                    val encId = URLEncoder.encode(id, "UTF-8")
                    themeUrl =
                        if (msId.isNotBlank()) {
                            val encMs = URLEncoder.encode(msId, "UTF-8")
                            "$cleanBase/Audio/$encId/stream?Static=true&MediaSourceId=$encMs"
                        } else {
                            "$cleanBase/Audio/$encId/stream?Static=true"
                        }
                }
            }
        } else {
            filtered += item
        }
    }
    return themeUrl to filtered
}

/**
 * Extracts the first direct-playable theme/soundtrack audio stream URL from Emby/Jellyfin
 * `ThemeMedia` or `ThemeSongs` responses (`ThemeSongsResult`, top-level `Items`,
 * `SoundtrackSongsResult`, and `ThemeVideosResult`).
 */
fun parseEmbyThemeAudioUrl(base: String, themeMedia: JSONObject): String {
    val cleanBase = base.trimEnd('/')
    val audioCandidates =
        themeMedia.child("ThemeSongsResult").rows("Items") +
            themeMedia.rows("Items") +
            themeMedia.child("SoundtrackSongsResult").rows("Items")
    val videoCandidates = themeMedia.child("ThemeVideosResult").rows("Items")
    val (item, isVideoTheme) =
        audioCandidates.firstOrNull { it.optString("Id").isNotBlank() }?.let { it to false }
            ?: videoCandidates.firstOrNull { it.optString("Id").isNotBlank() }?.let { it to true }
            ?: return ""

    val ms = item.rows("MediaSources").firstOrNull()
    val originalPath = ms?.optString("Path").orEmpty().trim()
    val directUrl = ms?.optString("DirectStreamUrl").orEmpty().trim()
    if (directUrl.isNotBlank()) {
        return resolveEmbyRelativeUrl(cleanBase, directUrl)
    }
    if (
        (originalPath.startsWith("https://", true) || originalPath.startsWith("http://", true)) &&
            !isPrivateOrUnreachableDirectPathUrl(originalPath, cleanBase)
    ) {
        val remoteUrl = runCatching { sanitizeMediaUrl(originalPath) }.getOrNull()
        if (remoteUrl != null) {
            return originalPath
        }
    }

    val itemId = URLEncoder.encode(item.optString("Id").trim(), "UTF-8")
    val msId = ms?.optString("Id").orEmpty().trim()
    val rawContainer =
        ms?.optString("Container").orEmpty().ifBlank { item.optString("Container") }.trim().lowercase()
    val msSuffix = if (msId.isNotBlank()) "&MediaSourceId=${URLEncoder.encode(msId, "UTF-8")}" else ""

    if (isVideoTheme) {
        val vExt = normalizeEmbyStreamContainer(rawContainer)
        val extSuffix = if (vExt != null) ".$vExt" else ""
        return "$cleanBase/Videos/$itemId/stream$extSuffix?static=true$msSuffix"
    }

    val aExt =
        rawContainer.takeIf {
            it.isNotBlank() && ',' !in it && '/' !in it && '.' !in it && it in EMBY_SAFE_AUDIO_CONTAINERS
        }
    val extSuffix = if (aExt != null) ".$aExt" else ""
    return "$cleanBase/Audio/$itemId/stream$extSuffix?static=true$msSuffix"
}

fun parseEmbyItemsArray(base: String, arr: JSONArray, forEpisodeList: Boolean = false): List<Entry> =
    (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { parseEmbyEntry(base, it, forEpisodeList) }
    }

fun embyIsoDownloadId(itemId: String, mediaSourceId: String): String =
    mediaSourceId.removePrefix("mediasource_").ifBlank { itemId }

private val EMBY_SAFE_STREAM_CONTAINERS =
    setOf("mkv", "mp4", "m4v", "mov", "ts", "m2ts", "webm", "avi", "flv", "mpg", "mpeg", "wmv")

/**
 * Returns a lowercase whitelisted single container extension suitable for `/Videos/{id}/stream.{ext}`,
 * explicitly rejecting blank values, `strm`, `iso`, composite comma-separated containers (e.g.
 * `mov,mp4,m4a`), or any path-like / unexpected tokens.
 */
fun normalizeEmbyStreamContainer(rawContainer: String?): String? {
    val trimmed = rawContainer?.trim()?.lowercase().orEmpty()
    if (trimmed.isBlank() || trimmed == "strm" || trimmed == "iso") return null
    if (',' in trimmed || '/' in trimmed || '\\' in trimmed || ' ' in trimmed || '.' in trimmed) {
        return null
    }
    return trimmed.takeIf { it in EMBY_SAFE_STREAM_CONTAINERS }
}

/**
 * Builds the fallback playback URL path for Emby/Jellyfin items:
 * - ISO titles stay 100% on `/Items/{downloadId}/Download`.
 * - Non-ISO titles append `.{ext}` to `/Videos/{id}/stream` when `container` is a single
 *   whitelisted video extension (improving compatibility with `.strm` / 302 proxies such as emby2alist).
 */
fun buildEmbyStreamPath(
    base: String,
    itemId: String,
    mediaSourceId: String,
    isIso: Boolean,
    container: String?,
): String {
    val cleanBase = base.trimEnd('/')
    if (isIso) {
        return "$cleanBase/Items/${embyIsoDownloadId(itemId, mediaSourceId)}/Download"
    }
    val ext = normalizeEmbyStreamContainer(container)
    return if (ext != null) "$cleanBase/Videos/$itemId/stream.$ext"
    else "$cleanBase/Videos/$itemId/stream"
}

/**
 * Picks the preferred MediaSource for playback by matching `preferredVersionId` against fresh
 * `/Items/{id}/PlaybackInfo` sources first (to pick up dynamic `DirectStreamUrl`, `MediaSourceId`,
 * and real `Container` from 302 reverse proxies), falling back cleanly to `/Items/{id}` sources.
 */
fun selectPreferredEmbyMediaSource(
    itemSources: List<JSONObject>,
    playbackInfoSources: List<JSONObject>,
    preferredVersionId: String,
): JSONObject? {
    val wanted = preferredVersionId.trim()
    if (wanted.isNotBlank()) {
        playbackInfoSources.firstOrNull { it.optString("Id") == wanted }?.let { return it }
        itemSources.firstOrNull { it.optString("Id") == wanted }?.let { return it }
    }
    return playbackInfoSources.firstOrNull() ?: itemSources.firstOrNull()
}

private fun mapExternalSubtitleFormat(codecRaw: String, pathRaw: String): Pair<String, String>? {
    val codec = codecRaw.trim().lowercase()
    val pathExt = pathRaw.substringBefore('?').substringAfterLast('.', "").lowercase()
    return when {
        codec in setOf("ass", "ssa") || pathExt in setOf("ass", "ssa") ->
            (if (codec == "ssa" || pathExt == "ssa") "ssa" else "ass") to MimeTypes.TEXT_SSA
        codec in setOf("subrip", "srt") || pathExt == "srt" ->
            "srt" to MimeTypes.APPLICATION_SUBRIP
        codec in setOf("vtt", "webvtt") || pathExt == "vtt" ->
            "vtt" to MimeTypes.TEXT_VTT
        codec in setOf("ttml", "dfxp") || pathExt in setOf("ttml", "dfxp") ->
            "ttml" to MimeTypes.APPLICATION_TTML
        codec in setOf("hdmv_pgs_subtitle", "pgssub", "pgs") || pathExt == "sup" ->
            "sup" to MimeTypes.APPLICATION_PGS
        else -> null
    }
}

/**
 * Extracts downloadable external text/ASS subtitle tracks advertised by Emby/Jellyfin in a
 * MediaSource's `MediaStreams` array so Media3 & PureVideo's libass engine mount them seamlessly.
 */
fun parseEmbyExternalSubtitles(
    base: String,
    itemId: String,
    mediaSource: JSONObject,
    apiKey: String = "",
    playSessionId: String = "",
): List<ExternalSubtitle> {
    val mediaSourceId = mediaSource.optString("Id").ifBlank { itemId }
    val cleanBase = base.trimEnd('/')
    val encItem = URLEncoder.encode(itemId, "UTF-8")
    val encSource = URLEncoder.encode(mediaSourceId, "UTF-8")
    val result = ArrayList<ExternalSubtitle>()
    for (st in mediaSource.rows("MediaStreams")) {
        if (!st.optString("Type").equals("Subtitle", ignoreCase = true)) continue
        val isExternal =
            st.optBoolean("IsExternal", false) ||
                st.optString("DeliveryMethod").equals("External", ignoreCase = true)
        if (!isExternal) continue
        val codec = st.optString("Codec").trim()
        val path = st.optString("Path").trim()
        val (ext, mime) = mapExternalSubtitleFormat(codec, path) ?: continue
        val index = st.optInt("Index", -1)
        val delivery = st.optString("DeliveryUrl").trim()
        val resolvedRaw =
            when {
                delivery.isNotBlank() -> resolveEmbyRelativeUrl(cleanBase, delivery)
                index >= 0 -> "$cleanBase/Videos/$encItem/$encSource/Subtitles/$index/Stream.$ext"
                else -> continue
            }
        val resolvedUrl =
            appendEmbyQueryAuth(
                rawUrl = resolvedRaw,
                baseRoot = cleanBase,
                apiKey = apiKey,
                playSessionId = playSessionId,
                includePlaySessionId = false,
            )
        val lang = st.optString("Language").trim()
        val label =
            st.optString("DisplayTitle").trim()
                .ifBlank { st.optString("Title").trim() }
                .ifBlank { listOfNotNull(lang.takeIf { it.isNotBlank() }, ext.uppercase()).joinToString(" · ") }
                .ifBlank { "外挂字幕 (${ext.uppercase()})" }
        result +=
            ExternalSubtitle(
                url = resolvedUrl,
                label = label,
                language = lang,
                mimeType = mime,
                codec = codec.lowercase().ifBlank { ext },
                isDefault = st.optBoolean("IsDefault", false),
                isForced = st.optBoolean("IsForced", false),
            )
    }
    return result
}

/**
 * Returns true when an Entry carries genuine widescreen backdrop/thumb/episode-still artwork
 * rather than falling back to a vertical portrait primary poster.
 */
fun hasWideBackdropArt(entry: Entry): Boolean {
    val banner = entry.banner.trim()
    if (banner.isBlank()) return false
    if ("/Backdrop" in banner || "/Thumb" in banner) return true
    if (entry.itemType == "Episode" && "/Primary" in banner) {
        val fellBackToSeriesPoster =
            entry.seriesId.isNotBlank() && "/Items/${entry.seriesId}/Images/Primary" in banner
        return !fellBackToSeriesPoster
    }
    if ("/Primary" in banner) return false
    return banner != entry.art || entry.art.isBlank()
}

/**
 * Determines whether the Hero banner should use the cinematic portrait fallback composition
 * (softly blurred darkened backdrop + proportional right-side portrait card) instead of
 * stretching a portrait poster full-bleed across 16:9.
 */
fun shouldUsePortraitHeroLayout(
    entry: Entry,
    bannerWidth: Int = 0,
    bannerHeight: Int = 0,
): Boolean {
    if (entry.banner.isBlank() && entry.art.isBlank()) return false
    if (bannerWidth > 0 && bannerHeight > 0) {
        return bannerHeight.toFloat() > bannerWidth.toFloat() * 1.05f
    }
    return !hasWideBackdropArt(entry)
}

/** Canonical deduplication key for Home Hero showcase items (merges Episode with its parent Series). */
fun heroDedupKey(entry: Entry): String =
    when {
        entry.itemType == "Episode" && entry.seriesId.isNotBlank() -> "series:${entry.seriesId}"
        entry.itemType == "Series" -> "series:${entry.id}"
        else -> "item:${entry.id}"
    }

/**
 * Curates a deduplicated list of 3–5 Home Hero showcase entries (or fewer if the library has <3 items):
 * 1. Prioritizes Continue Watching + Latest Movies/Series that carry widescreen Backdrops & ClearLogos.
 * 2. Interleaves Movies & TV/Anime so even an empty Continue Watching shelf yields a rich showcase.
 * 3. Gracefully falls back to Thumb / portrait-only entries when a server lacks Backdrop artwork.
 */
fun selectHomeHeroEntries(
    resume: List<Entry>,
    latestMovies: List<Entry>,
    allLatest: List<Entry>,
    maxCount: Int = 5,
): List<Entry> {
    val limit = maxCount.coerceAtLeast(1)
    val picked = ArrayList<Entry>(limit)
    val seen = HashSet<String>()

    fun tryAdd(candidate: Entry): Boolean {
        if (picked.size >= limit) return false
        val key = heroDedupKey(candidate)
        if (!seen.add(key)) return false
        picked += candidate
        return true
    }

    val hasBackdrop: (Entry) -> Boolean = { "/Backdrop/" in it.banner }
    val heroRankComparator =
        compareByDescending<Entry> { hasBackdrop(it) }
            .thenByDescending { it.logo.isNotBlank() }
            .thenByDescending { it.itemType == "Movie" }

    val movieKeys = latestMovies.mapTo(HashSet()) { heroDedupKey(it) }
    val otherLatest = allLatest.filterNot { heroDedupKey(it) in movieKeys }

    // 1. Up to 2 Continue Watching items with true widescreen Backdrop (Movie + ClearLogo first)
    val resumeBackdrop = resume.filter(hasBackdrop).sortedWith(heroRankComparator)
    var resumeAdded = 0
    for (item in resumeBackdrop) {
        if (resumeAdded >= 2 || picked.size >= limit) break
        if (tryAdd(item)) resumeAdded++
    }

    // 2. Interleave Latest Movies & Latest TV/Anime with Backdrop (ClearLogo preferred)
    val moviesBackdrop = latestMovies.filter(hasBackdrop).sortedWith(heroRankComparator)
    val otherBackdrop = otherLatest.filter(hasBackdrop).sortedWith(heroRankComparator)
    val maxSide = maxOf(moviesBackdrop.size, otherBackdrop.size)
    for (i in 0 until maxSide) {
        if (picked.size >= limit) break
        if (i < moviesBackdrop.size) tryAdd(moviesBackdrop[i])
        if (picked.size >= limit) break
        if (i < otherBackdrop.size) tryAdd(otherBackdrop[i])
    }

    // 3. Fill any remaining slots with additional Resume Backdrop entries
    if (picked.size < limit) {
        for (item in resumeBackdrop) {
            if (picked.size >= limit) break
            tryAdd(item)
        }
    }

    // 4. Fill with other widescreen art (Thumb / 16:9 Episode stills)
    if (picked.size < limit) {
        val widePool =
            (resume + latestMovies + otherLatest)
                .filter { hasWideBackdropArt(it) }
                .sortedWith(heroRankComparator)
        for (item in widePool) {
            if (picked.size >= limit) break
            tryAdd(item)
        }
    }

    // 5. Final fallback: portrait-only entries (triggers blurred-backdrop + right-poster layout)
    if (picked.size < limit) {
        val fallbackPool =
            (resume + latestMovies + otherLatest)
                .sortedWith(
                    compareByDescending<Entry> { it.art.isNotBlank() || it.banner.isNotBlank() }
                        .thenByDescending { it.logo.isNotBlank() }
                )
        for (item in fallbackPool) {
            if (picked.size >= limit) break
            tryAdd(item)
        }
    }

    return picked
}

class Emby(val s: SourceInstance) {
    val b = s.root
    val u = "$b/Users/${s.accountScope}"

    private fun get(path: String) = json(path, s.auth())

    private fun getArray(path: String) = jsonArray(path, s.auth())

    fun views(): List<NavigationNode> = parseEmbyViews(get("$u/Views"))

    fun page(
        n: String,
        p: Int,
        collectionType: String = "",
        sort: Int = 0,
        viewPref: EmbyLibraryDisplayPref = EmbyLibraryDisplayPref(),
    ): Page {
        fun list(path: String) = get(path).rows("Items").map { parseEmbyEntry(b, it) }

        if (n == "home") {
            val rawViews = parseEmbyViews(get("$u/Views"))
            val visibleViews = applyEmbyViewPreferences(rawViews, viewPref)
            val resume =
                list(
                    "$u/Items/Resume?Limit=15&MediaTypes=Video&Fields=$EMBY_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb,Logo"
                )

            val sections = mutableListOf<Section>()
            if (resume.isNotEmpty()) {
                sections += Section("继续观看", resume, wide = true)
            }

            val latestByView = mutableListOf<Pair<NavigationNode, List<Entry>>>()
            visibleViews
                .filter { it.type != "boxsets" }
                .forEach { view ->
                    val items =
                        runCatching {
                                fillMissingSeriesArtwork(
                                    parseEmbyItemsArray(
                                        b,
                                        getArray(
                                            "$u/Items/Latest?ParentId=${view.id}&Limit=15&Fields=$EMBY_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb,Logo"
                                        ),
                                    )
                                )
                            }
                            .getOrDefault(emptyList())
                    if (items.isNotEmpty()) {
                        latestByView += view to items
                        sections += Section("最近添加 · ${view.name}", items, wide = false)
                    }
                }

            val allLatest = latestByView.flatMap { it.second }
            val latestMovies = latestByView.firstOrNull { it.first.type == "movies" }?.second.orEmpty()
            val heroes =
                selectHomeHeroEntries(
                    resume = resume,
                    latestMovies = latestMovies,
                    allLatest = allLatest,
                    maxCount = 5,
                )

            return Page(
                sections = sections,
                hero = heroes.firstOrNull(),
                heroes = heroes,
                nodes = visibleViews,
                rawViews = rawViews,
            )
        }

        val limit = 60
        val startIndex = (p - 1) * limit
        val query = embyItemsQuery(n, collectionType, sort, startIndex, limit, EMBY_FIELDS)
        val payload = get("$u/Items?$query")
        val total = payload.optInt("TotalRecordCount", 0)
        val rows = fillMissingSeriesArtwork(payload.rows("Items").map { parseEmbyEntry(b, it) })
        val isSortable =
            collectionType in setOf("movies", "tvshows") || n == "fav"
        val hasMore =
            if (total > 0) startIndex + rows.size < total else rows.size == limit
        return Page(
            sections = listOf(Section("", rows, wide = false, total = total)),
            next = hasMore,
            sortable = isSortable,
            total = total.coerceAtLeast(rows.size),
        )
    }

    private fun fillMissingSeriesArtwork(entries: List<Entry>): List<Entry> {
        if (entries.none { it.itemType == "Series" && it.art.isBlank() }) return entries
        return entries.map { entry ->
            if (entry.itemType != "Series" || entry.art.isNotBlank()) {
                entry
            } else {
                runCatching {
                    val seasons =
                        get("$b/Shows/${entry.id}/Seasons?UserId=${s.accountScope}&Fields=$EMBY_SEASON_ART_FIELDS")
                            .rows("Items")
                    resolveEmbySeriesFallbackArtwork(b, entry, seasons)
                }.getOrDefault(entry)
            }
        }
    }

    private fun fetchThemeAudioUrl(itemId: String): String {
        val fromThemeMedia =
            runCatching {
                parseEmbyThemeAudioUrl(
                    b,
                    get(
                        "$b/Items/$itemId/ThemeMedia?UserId=${s.accountScope}&InheritFromParent=true&EnableThemeSongs=true&EnableThemeVideos=true"
                    ),
                )
            }.getOrDefault("")
        if (fromThemeMedia.isNotBlank()) return fromThemeMedia
        return runCatching {
            parseEmbyThemeAudioUrl(
                b,
                get("$b/Items/$itemId/ThemeSongs?UserId=${s.accountScope}&InheritFromParent=true"),
            )
        }.getOrDefault("")
    }

    private fun loadSeriesDetail(
        seriesId: String,
        seriesObj: JSONObject?,
        requestedSeasonId: String = "",
        focusEpisodeId: String = "",
    ): Page {
        val j = seriesObj ?: get("$u/Items/$seriesId")
        if (seriesId.isNotBlank()) {
            runCatching {
                val parsed = parseEmbyProviderImdbAndTmdb(j)
                if (parsed.first.isNotBlank() || parsed.second.isNotBlank()) {
                    embySeriesProviderIdsCache[seriesProviderCacheKey(s.id, seriesId)] = parsed
                }
            }
        }
        val seasonRows =
            get("$b/Shows/$seriesId/Seasons?UserId=${s.accountScope}&Fields=$EMBY_SEASON_ART_FIELDS")
                .rows("Items")
        val hero = resolveEmbySeriesFallbackArtwork(b, parseEmbyEntry(b, j), seasonRows)
        val seasons =
            seasonRows.map { sObj ->
                NavigationNode(
                    id = sObj.getString("Id"),
                    name = sObj.optString("Name").ifBlank { "第 ${sObj.optInt("IndexNumber", 1)} 季" },
                    type = "season",
                )
            }
        val selectedSeason =
            requestedSeasonId.takeIf { id -> seasons.any { it.id == id } }
                ?: seasonRows
                    .firstOrNull { it.optInt("IndexNumber", 0) > 0 }
                    ?.optString("Id")
                ?: seasons.firstOrNull()?.id.orEmpty()

        val rawEpisodes =
            if (selectedSeason.isNotBlank()) {
                get(
                        "$b/Shows/$seriesId/Episodes?SeasonId=$selectedSeason&UserId=${s.accountScope}&Fields=$EMBY_EPISODE_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb"
                    )
                    .rows("Items")
            } else {
                emptyList()
            }
        val (strmThemeUrl, cleanRawEpisodes) = extractEmbyThemeFromRawEpisodes(b, rawEpisodes)
        val episodes = cleanRawEpisodes.map { parseEmbyEntry(b, it, forEpisodeList = true) }
        val resolvedFocusId =
            focusEpisodeId.takeIf { id -> id.isNotBlank() && episodes.any { it.id == id } }.orEmpty()
        val cast = parseEmbyCast(b, j)
        val themeUrl = fetchThemeAudioUrl(seriesId).ifBlank { strmThemeUrl }
        return Page(
            sections = listOf(Section("剧集", episodes, wide = true, action = "play", grid = true)),
            hero = hero,
            seasons = seasons,
            selectedSeasonId = selectedSeason,
            focusEpisodeId = resolvedFocusId,
            themeAudioUrl = themeUrl,
            cast = cast,
        )
    }

    fun detail(e: Entry, seasonId: String = ""): Page {
        val j = get("$u/Items/${e.id}")
        val itemType = j.optString("Type").ifBlank { e.itemType }

        if (itemType == "Series") {
            return loadSeriesDetail(seriesId = e.id, seriesObj = j, requestedSeasonId = seasonId)
        }

        // Entering detail from "继续观看" or ungrouped "最近添加" TV Episode / Season:
        // resolve the parent Series so users get the full Series backdrop, seasons switcher,
        // and episode grid while keeping the clicked Episode focused as the primary resume target.
        if (itemType == "Episode" || itemType == "Season") {
            val parentSeriesId = j.optString("SeriesId").ifBlank { e.seriesId }
            if (parentSeriesId.isNotBlank()) {
                val ownSeasonId =
                    if (itemType == "Season") e.id else j.optString("SeasonId")
                val targetSeasonId = seasonId.ifBlank { ownSeasonId }
                val focusEp =
                    if (itemType == "Episode" && (seasonId.isBlank() || seasonId == ownSeasonId)) e.id
                    else ""
                return loadSeriesDetail(
                    seriesId = parentSeriesId,
                    seriesObj = null,
                    requestedSeasonId = targetSeasonId,
                    focusEpisodeId = focusEp,
                )
            }
        }

        val hero = parseEmbyEntry(b, j)

        if (itemType == "BoxSet") {
            val movies =
                get(
                        "$u/Items?ParentId=${e.id}&SortBy=PremiereDate,ProductionYear,SortName&SortOrder=Ascending&Fields=$EMBY_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb"
                    )
                    .rows("Items")
                    .map { parseEmbyEntry(b, it) }
            return Page(
                sections = listOf(Section("合集影片", movies, wide = false, action = "detail", grid = true)),
                hero = hero,
                total = movies.size,
            )
        }

        val sources = j.rows("MediaSources")
        val versions =
            sources.map { v ->
                parseEmbyEntry(b, JSONObject(j.toString()).put("MediaSources", JSONArray().put(v)))
                    .copy(name = v.optString("Name").ifEmpty { v.optString("Container") })
            }
        val sections = mutableListOf<Section>()
        if (versions.size > 1) {
            sections += Section("版本", versions, action = "version")
        }
        val similar =
            runCatching {
                get(
                        "$b/Items/${e.id}/Similar?UserId=${s.accountScope}&Limit=12&Fields=$EMBY_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb"
                    )
                    .rows("Items")
                    .map { parseEmbyEntry(b, it) }
            }.getOrDefault(emptyList())
        if (similar.isNotEmpty()) {
            sections += Section("更多类似影片", similar, wide = false, action = "detail")
        }
        val cast = parseEmbyCast(b, j)
        val themeUrl = fetchThemeAudioUrl(e.id)
        return Page(sections = sections, hero = hero, themeAudioUrl = themeUrl, cast = cast)
    }

    private fun fetchPlaybackInfo(itemId: String, preferredVersionId: String): JSONObject? {
        val params =
            mutableListOf<Pair<String, Any>>(
                "UserId" to s.accountScope,
                "IsPlayback" to true,
                "MaxStreamingBitrate" to 140_000_000L,
            )
        if (preferredVersionId.isNotBlank()) {
            params += "MediaSourceId" to preferredVersionId
        }
        val postUrl = url("$b/Items/$itemId/PlaybackInfo", *params.toTypedArray())
        val reqBodyJson =
            buildEmbyPlaybackInfoRequestBody(
                mediaSourceId = preferredVersionId,
                maxStreamingBitrate = 140_000_000L,
                profileName = resolveMediaServerIdentity(s).clientName,
            ).toString()
        val postReq =
            Request.Builder()
                .url(safe(postUrl))
                .apply {
                    (s.auth() + ("Content-Type" to "application/json")).forEach { (k, v) ->
                        header(k, v)
                    }
                }
                .post(reqBodyJson.toRequestBody())
                .build()
        val postResult =
            runCatching {
                client.newCall(postReq).execute().use { r ->
                    if (r.isSuccessful) {
                        val txt = r.body?.string().orEmpty()
                        if (txt.isNotBlank()) JSONObject(txt) to r.code else null to r.code
                    } else {
                        null to r.code
                    }
                }
            }.getOrNull()
        if (postResult?.first != null) return postResult.first
        val postCode = postResult?.second ?: 0
        // Fall back to legacy GET PlaybackInfo on all non-2xx / network / parse errors except 401
        if (postCode != 401) {
            return runCatching {
                get("$b/Items/$itemId/PlaybackInfo?UserId=${s.accountScope}")
            }.getOrNull()
        }
        return null
    }

    private fun getOptionalSkipSegmentResponse(path: String): Pair<Int, String>? =
        runCatching {
            val req =
                Request.Builder()
                    .url(safe(path))
                    .apply { s.auth().forEach { (k, v) -> header(k, v) } }
                    .get()
                    .build()
            jellyfinSkipSegmentsClient.newCall(req).execute().use { r ->
                val body = if (r.isSuccessful) r.body?.string().orEmpty() else ""
                r.code to body
            }
        }.getOrNull()

    private fun getOptionalJsonFast(path: String): JSONObject? {
        val resp = getOptionalSkipSegmentResponse(path) ?: return null
        if (resp.first !in 200..299 || resp.second.isBlank()) return null
        return runCatching { JSONObject(resp.second) }.getOrNull()
    }

    private fun fetchJellyfinSkipSegments(itemId: String): List<MediaSkipSegment> {
        val cleanId = itemId.trim()
        if (cleanId.isBlank()) return emptyList()
        val encId = URLEncoder.encode(cleanId, "UTF-8")
        // 1. Prefer Jellyfin 10.10+ official Media Segments API
        val official = getOptionalSkipSegmentResponse("$b/MediaSegments/$encId")
        if (official != null && official.first in 200..299 && official.second.isNotBlank()) {
            val parsed = parseJellyfinMediaSegments(official.second)
            if (parsed.isNotEmpty()) return parsed
        }
        // 2. Fall back to legacy Intro Skipper plugin endpoint on empty response or 404/error
        if (official?.first == 401) return emptyList()
        val legacy = getOptionalSkipSegmentResponse("$b/Episode/$encId/IntroSkipperSegments")
        if (legacy != null && legacy.first in 200..299 && legacy.second.isNotBlank()) {
            return parseJellyfinIntroSkipperSegments(legacy.second)
        }
        return emptyList()
    }

    private fun resolveExternalMediaIds(
        full: JSONObject,
        itemType: String,
        seriesId: String,
        fetchSeriesJson: (String) -> JSONObject? = { id ->
            runCatching { get("$u/Items/$id") }.getOrNull()
        },
    ): ExternalMediaIds? =
        runCatching {
            when {
                itemType.equals("Episode", ignoreCase = true) -> {
                    val season = optStrictLong(full, "ParentIndexNumber")?.toInt()?.takeIf { it >= 0 }
                    val episode = optStrictLong(full, "IndexNumber")?.toInt()?.takeIf { it > 0 }
                    val cleanSeriesId = seriesId.trim()
                    if (season == null || episode == null || cleanSeriesId.isBlank()) {
                        return@runCatching null
                    }
                    val cacheKey = seriesProviderCacheKey(s.id, cleanSeriesId)
                    val (imdb, tmdb) =
                        embySeriesProviderIdsCache[cacheKey]
                            ?.takeIf { it.first.isNotBlank() || it.second.isNotBlank() }
                            ?: fetchSeriesJson(cleanSeriesId)?.let { seriesObj ->
                                parseEmbyProviderImdbAndTmdb(seriesObj).also { parsed ->
                                    if (parsed.first.isNotBlank() || parsed.second.isNotBlank()) {
                                        embySeriesProviderIdsCache[cacheKey] = parsed
                                    }
                                }
                            }
                            ?: return@runCatching null
                    if (imdb.isBlank() && tmdb.isBlank()) null
                    else
                        ExternalMediaIds(
                            imdbId = imdb,
                            tmdbId = tmdb,
                            isEpisode = true,
                            season = season,
                            episode = episode,
                        )
                }
                itemType.equals("Movie", ignoreCase = true) -> {
                    val (imdb, tmdb) = parseEmbyProviderImdbAndTmdb(full)
                    if (imdb.isBlank() && tmdb.isBlank()) null
                    else
                        ExternalMediaIds(
                            imdbId = imdb,
                            tmdbId = tmdb,
                            isEpisode = false,
                        )
                }
                else -> null
            }
        }.getOrNull()

    /**
     * Best-effort short-timeout skip metadata lookup for locally cached Emby/Jellyfin playback so
     * offline-override targets preserve chapters, Jellyfin MediaSegments, and external catalog IDs
     * when the server is reachable, and fail fast without throwing when truly offline.
     */
    fun fetchSkipMetadataBestEffort(
        e: Entry,
    ): Triple<List<Chapter>, List<MediaSkipSegment>, ExternalMediaIds?> =
        runCatching {
            val cleanId = e.id.trim()
            if (cleanId.isBlank() || !s.isMediaServer) {
                return@runCatching Triple(e.chapters, emptyList(), null)
            }
            val full = getOptionalJsonFast("$u/Items/$cleanId")
            val itemType = full?.optString("Type").orEmpty().ifBlank { e.itemType }
            val isLiveItem =
                itemType.equals("TvChannel", ignoreCase = true) ||
                    itemType.equals("LiveTvChannel", ignoreCase = true) ||
                    full?.rows("MediaSources")?.firstOrNull()?.optBoolean("IsInfiniteStream", false) == true
            if (isLiveItem) {
                return@runCatching Triple(e.chapters, emptyList(), null)
            }
            val chapters =
                full?.let { parseEmbyChapters(b, cleanId, it) }.orEmpty().ifEmpty { e.chapters }
            val skipSegments =
                if (s.kind == Kind.JELLYFIN && full != null) {
                    fetchJellyfinSkipSegments(cleanId)
                } else {
                    emptyList()
                }
            val seriesId = full?.optString("SeriesId").orEmpty().ifBlank { e.seriesId }
            val externalIds =
                full?.let {
                    resolveExternalMediaIds(
                        full = it,
                        itemType = itemType,
                        seriesId = seriesId,
                        fetchSeriesJson = { sid -> getOptionalJsonFast("$u/Items/$sid") },
                    )
                }
            Triple(chapters, skipSegments, externalIds)
        }.getOrElse {
            Triple(e.chapters, emptyList(), null)
        }

    fun play(e: Entry, knownQueue: List<Entry> = emptyList()): PlaybackTarget {
        val full = get("$u/Items/${e.id}")
        val sources = full.rows("MediaSources")
        val itemMedia =
            sources.firstOrNull { it.optString("Id") == e.version } ?: sources.firstOrNull()
        val prelimIso =
            e.iso ||
                itemMedia?.optString("Container").equals("iso", true) ||
                itemMedia?.optString("Path").orEmpty().endsWith(".iso", true) ||
                itemMedia?.optString("VideoType").equals("Iso", true)
        val playbackInfo =
            if (!prelimIso) fetchPlaybackInfo(e.id, e.version) else null
        val playbackInfoSources = playbackInfo?.rows("MediaSources").orEmpty()
        val media =
            if (!prelimIso) {
                selectPreferredEmbyMediaSource(
                    itemSources = sources,
                    playbackInfoSources = playbackInfoSources,
                    preferredVersionId = e.version,
                )
            } else {
                itemMedia
            }
        val streamMetaSource =
            if (media != null && media.rows("MediaStreams").isNotEmpty()) media else itemMedia
        val mediaId = media?.optString("Id").orEmpty().ifBlank { e.version }
        val original = media?.optString("Path").orEmpty()
        val container =
            media?.optString("Container").orEmpty().ifBlank {
                itemMedia?.optString("Container").orEmpty()
            }
        val isIso =
            prelimIso ||
                container.equals("iso", true) ||
                original.endsWith(".iso", true) ||
                media?.optString("VideoType").equals("Iso", true)
        val resolvedSize =
            media?.optLong("Size", 0L)?.takeIf { it > 0L }
                ?: itemMedia?.optLong("Size", e.size)
                ?: e.size
        val playSessionId =
            playbackInfo?.optString("PlaySessionId").orEmpty().trim().ifBlank {
                UUID.randomUUID().toString()
            }
        val resolvedVersionSpec =
            when {
                media != null -> parseEmbyVersionSpec(full, media)
                itemMedia != null -> parseEmbyVersionSpec(full, itemMedia)
                else -> e.versionSpec
            }
        val resolvedChapters = parseEmbyChapters(b, e.id, full).ifEmpty { e.chapters }
        val updatedEntry =
            e.copy(
                version = mediaId,
                iso = isIso,
                size = resolvedSize,
                itemType = full.optString("Type").ifBlank { e.itemType },
                seriesId = full.optString("SeriesId").ifBlank { e.seriesId },
                chapters = resolvedChapters,
                colorHint = streamMetaSource?.let { parseEmbyVideoColorHint(it) } ?: e.colorHint,
                versionSpec = resolvedVersionSpec ?: e.versionSpec,
            )
        val externalSubs =
            if (!isIso && streamMetaSource != null) {
                parseEmbyExternalSubtitles(
                    base = b,
                    itemId = e.id,
                    mediaSource = streamMetaSource,
                    apiKey = s.secret,
                    playSessionId = playSessionId,
                )
            } else {
                emptyList()
            }
        val episodeQueue =
            resolveEpisodeQueue(
                item = updatedEntry,
                fullObj = full,
                knownQueue = knownQueue,
            )
        val (seriesSeasons, selectedSeasonId) =
            resolveSeriesSeasonsForPlayback(
                item = updatedEntry,
                fullObj = full,
            )
        val resolvedStream =
            resolveEmbyPlaybackStream(
                source = s,
                itemId = e.id,
                media = media,
                fallbackContainer = container,
                mediaId = mediaId,
                isIso = isIso,
                playSessionId = playSessionId,
            )
        val isLiveItem =
            updatedEntry.itemType.equals("TvChannel", ignoreCase = true) ||
                updatedEntry.itemType.equals("LiveTvChannel", ignoreCase = true) ||
                media?.optBoolean("IsInfiniteStream", false) == true
        val skipSegments =
            if (s.kind == Kind.JELLYFIN && !isLiveItem) {
                fetchJellyfinSkipSegments(e.id)
            } else {
                emptyList()
            }
        val externalIds =
            if (s.isMediaServer && !isLiveItem) {
                resolveExternalMediaIds(
                    full = full,
                    itemType = updatedEntry.itemType,
                    seriesId = updatedEntry.seriesId,
                )
            } else {
                null
            }
        val seekPreview =
            if (isLiveItem) {
                null
            } else {
                when (s.kind) {
                    Kind.JELLYFIN ->
                        buildJellyfinTrickplaySpec(
                            source = s,
                            itemId = e.id,
                            mediaSourceId = mediaId,
                            itemObj = full,
                        )
                    Kind.EMBY ->
                        buildEmbyBifSpec(
                            source = s,
                            itemId = e.id,
                            mediaSourceId = mediaId,
                        )
                    else -> null
                }
            }
        return PlaybackTarget(
            source = s,
            item = updatedEntry,
            url = resolvedStream.url,
            headers = resolvedStream.headers,
            session = playSessionId,
            externalSubs = externalSubs,
            episodeQueue = episodeQueue,
            seriesSeasons = seriesSeasons,
            selectedSeasonId = selectedSeasonId,
            skipSegments = skipSegments,
            externalIds = externalIds,
            seekPreview = seekPreview,
        )
    }

    fun episodesForSeason(seriesId: String, seasonId: String): List<Entry> {
        if (seriesId.isBlank() || seasonId.isBlank()) return emptyList()
        return runCatching {
            val raw =
                get(
                        "$b/Shows/$seriesId/Episodes?SeasonId=$seasonId&UserId=${s.accountScope}&Fields=$EMBY_EPISODE_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb"
                    )
                    .rows("Items")
            extractEmbyThemeFromRawEpisodes(b, raw).second.map {
                parseEmbyEntry(b, it, forEpisodeList = true)
            }
        }.getOrDefault(emptyList())
    }

    private fun resolveSeriesSeasonsForPlayback(
        item: Entry,
        fullObj: JSONObject,
    ): Pair<List<NavigationNode>, String> {
        if (item.itemType != "Episode") return emptyList<NavigationNode>() to ""
        val seriesId = fullObj.optString("SeriesId").ifBlank { item.seriesId }
        val seasonId = fullObj.optString("SeasonId")
        if (seriesId.isBlank()) return emptyList<NavigationNode>() to seasonId
        val seasons =
            runCatching {
                get("$b/Shows/$seriesId/Seasons?UserId=${s.accountScope}&Fields=Overview,ImageTags")
                    .rows("Items")
                    .map { sObj ->
                        NavigationNode(
                            id = sObj.getString("Id"),
                            name = sObj.optString("Name").ifBlank { "第 ${sObj.optInt("IndexNumber", 1)} 季" },
                            type = "season",
                        )
                    }
            }.getOrDefault(emptyList())
        return seasons to seasonId
    }

    private fun resolveEpisodeQueue(
        item: Entry,
        fullObj: JSONObject,
        knownQueue: List<Entry>,
    ): List<Entry> {
        if (item.itemType != "Episode") return emptyList()
        if (knownQueue.size > 1 && knownQueue.any { it.id == item.id }) {
            return knownQueue
        }
        val seriesId = fullObj.optString("SeriesId").ifBlank { item.seriesId }
        val seasonId = fullObj.optString("SeasonId")
        if (seriesId.isBlank() || seasonId.isBlank()) return emptyList()
        return runCatching {
            val raw =
                get(
                        "$b/Shows/$seriesId/Episodes?SeasonId=$seasonId&UserId=${s.accountScope}&Fields=$EMBY_EPISODE_FIELDS&ImageTypeLimit=1&EnableImageTypes=Primary,Backdrop,Thumb"
                    )
                    .rows("Items")
            extractEmbyThemeFromRawEpisodes(b, raw).second.map {
                parseEmbyEntry(b, it, forEpisodeList = true)
            }
        }.getOrDefault(emptyList())
    }

    fun favorite(e: Entry) {
        request("$u/FavoriteItems/${e.id}", s.auth(), if (e.fav) "DELETE" else "POST").close()
    }

    fun report(t: PlaybackTarget, event: String, ms: Long, paused: Boolean) {
        val body =
            JSONObject()
                .put("ItemId", t.item.id)
                .put("MediaSourceId", t.item.version)
                .put("PlaySessionId", t.session)
                .put("PositionTicks", ms * 10000)
                .put("IsPaused", paused)
                .put("CanSeek", true)
                .put("PlayMethod", "DirectPlay")
        request(
                "$b/Sessions/Playing$event",
                s.auth() + ("Content-Type" to "application/json"),
                "POST",
                body.toString(),
            )
            .close()
    }
}

package dev.njzy.purevideo.core.source

import dev.njzy.purevideo.core.model.ExternalMediaIds
import dev.njzy.purevideo.core.model.MediaSkipSegment
import dev.njzy.purevideo.core.model.OPEN_ENDED_SKIP_SEGMENT_END_MS
import dev.njzy.purevideo.core.model.SkipSegmentKind
import java.io.IOException
import java.util.Collections
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.round
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

const val INTRODB_BASE_URL = "https://api.introdb.app"
const val THEINTRODB_V2_BASE_URL = "https://api.theintrodb.org/v2"
const val COMMUNITY_SOURCE_INTRODB = "introdb"
const val COMMUNITY_SOURCE_THEINTRODB_V2 = "theintrodb_v2"

private const val MIN_COMMUNITY_SKIP_SEGMENT_MS = 3_000L
private const val MAX_COMMUNITY_CACHE_ENTRIES = 128

private val IMDB_ID_REGEX = Regex("""^tt\d+$""", RegexOption.IGNORE_CASE)
private val TMDB_ID_REGEX = Regex("""^\d+$""")

/**
 * Isolated read-only OkHttpClient strictly for anonymous public community skip-segment lookups
 * (IntroDB / TheIntroDB v2):
 * - No shared CookieJar, no auth interceptors, no Emby/Jellyfin headers, no filenames or URLs.
 * - Tight short timeouts so community fallback is always zero-blocking and cancels cleanly.
 */
private val communitySkipHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(3000, TimeUnit.MILLISECONDS)
        .callTimeout(4000, TimeUnit.MILLISECONDS)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

private val communitySkipCache: MutableMap<String, List<MediaSkipSegment>> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, List<MediaSkipSegment>>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, List<MediaSkipSegment>>?,
            ): Boolean = size > MAX_COMMUNITY_CACHE_ENTRIES
        }
    )

internal fun clearCommunitySkipDbCache() {
    communitySkipCache.clear()
}

fun normalizeImdbId(raw: String): String {
    val clean = raw.trim().lowercase(Locale.ROOT)
    return if (IMDB_ID_REGEX.matches(clean)) clean else ""
}

fun normalizeTmdbId(raw: String): String {
    val clean = raw.trim()
    return if (TMDB_ID_REGEX.matches(clean) && (clean.toLongOrNull() ?: 0L) > 0L) clean else ""
}

fun buildIntroDbRequestUrl(
    externalIds: ExternalMediaIds,
    baseUrl: String = INTRODB_BASE_URL,
): String? {
    val imdb = normalizeImdbId(externalIds.imdbId)
    if (imdb.isEmpty()) return null
    val cleanBase = baseUrl.trimEnd('/')
    if (cleanBase.isEmpty()) return null
    return if (externalIds.isEpisode) {
        val season = externalIds.season ?: return null
        val episode = externalIds.episode ?: return null
        if (season < 0 || episode <= 0) return null
        "$cleanBase/segments?imdb_id=$imdb&season=$season&episode=$episode"
    } else {
        "$cleanBase/segments?imdb_id=$imdb"
    }
}

fun buildTheIntroDbV2RequestUrl(
    externalIds: ExternalMediaIds,
    baseUrl: String = THEINTRODB_V2_BASE_URL,
): String? {
    val tmdb = normalizeTmdbId(externalIds.tmdbId)
    if (tmdb.isEmpty()) return null
    val cleanBase = baseUrl.trimEnd('/')
    if (cleanBase.isEmpty()) return null
    return if (externalIds.isEpisode) {
        val season = externalIds.season ?: return null
        val episode = externalIds.episode ?: return null
        if (season < 0 || episode <= 0) return null
        "$cleanBase/media?tmdb_id=$tmdb&season=$season&episode=$episode"
    } else {
        "$cleanBase/media?tmdb_id=$tmdb"
    }
}

private fun communityCacheKey(externalIds: ExternalMediaIds): String {
    val imdb = normalizeImdbId(externalIds.imdbId)
    val tmdb = normalizeTmdbId(externalIds.tmdbId)
    val scope =
        if (externalIds.isEpisode) "ep:${externalIds.season}:${externalIds.episode}" else "mv"
    return "$imdb|$tmdb|$scope"
}

private fun optKeyIgnoreCase(obj: JSONObject, vararg candidates: String): String? {
    val keys = obj.keys().asSequence().toList()
    for (wanted in candidates) {
        val hit = keys.firstOrNull { it.equals(wanted, ignoreCase = true) }
        if (hit != null && !obj.isNull(hit)) return hit
    }
    return null
}

private fun parseNonNegativeRoundedLong(raw: Any?): Long? =
    when (raw) {
        is Long -> raw.takeIf { it >= 0L }
        is Int -> raw.toLong().takeIf { it >= 0L }
        is Number -> raw.toDouble().takeIf { it.isFinite() && it >= 0.0 }?.let { round(it).toLong() }
        is String -> {
            val s = raw.trim()
            s.toLongOrNull()?.takeIf { it >= 0L }
                ?: s.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let { round(it).toLong() }
        }
        else -> null
    }

private fun parseNonNegativeSecondsToMs(raw: Any?): Long? =
    when (raw) {
        is Number ->
            raw.toDouble().takeIf { it.isFinite() && it >= 0.0 }?.let { round(it * 1000.0).toLong() }
        is String ->
            raw.trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }?.let {
                round(it * 1000.0).toLong()
            }
        else -> null
    }

private data class ParsedMsField(
    val present: Boolean,
    val valueMs: Long?,
)

private fun parseMsOrSecField(obj: JSONObject, msKey: String, secKey: String): ParsedMsField {
    val hitMs = optKeyIgnoreCase(obj, msKey)
    if (hitMs != null) {
        return ParsedMsField(present = true, valueMs = parseNonNegativeRoundedLong(obj.opt(hitMs)))
    }
    val hitSec = optKeyIgnoreCase(obj, secKey)
    if (hitSec != null) {
        return ParsedMsField(present = true, valueMs = parseNonNegativeSecondsToMs(obj.opt(hitSec)))
    }
    return ParsedMsField(present = false, valueMs = null)
}

private fun parsePostCreditsStartMs(payload: JSONObject, durationMs: Long): Long? {
    val pcKey = optKeyIgnoreCase(payload, "post_credits", "postCredits") ?: return null
    val pcObj =
        payload.optJSONObject(pcKey)
            ?: payload.optJSONArray(pcKey)?.let { arr ->
                (0 until arr.length()).firstNotNullOfOrNull { idx -> arr.optJSONObject(idx) }
            }
            ?: return null
    val start = parseMsOrSecField(pcObj, "start_ms", "start_sec")
    val startMs = start.valueMs ?: return null
    if (startMs <= 0L) return null
    val end = parseMsOrSecField(pcObj, "end_ms", "end_sec")
    if (end.present) {
        val endMs = end.valueMs ?: return null
        if (endMs <= startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) return null
    } else if (durationMs > 0L && durationMs <= startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) {
        return null
    }
    return startMs
}

/**
 * Pure JVM parser for `IntroDB` (`GET https://api.introdb.app/segments?...`).
 * Parses top-level `intro`, `recap`, `outro` objects (`start_ms`/`end_ms` with `start_sec`/`end_sec`
 * fallback). Missing `start_ms` on `intro`/`recap` defaults to `0L`; missing `outro.end_ms` resolves
 * to `post_credits.start_ms` (if valid), else `durationMs` (when `> startMs + 3_000L`), else
 * `OPEN_ENDED_SKIP_SEGMENT_END_MS (-1L)` for deferred resolution once playback duration is known.
 */
@JvmOverloads
fun parseIntroDbSegments(
    rawJson: String,
    durationMs: Long = 0L,
): List<MediaSkipSegment> {
    val trimmed = rawJson.trim()
    if (!trimmed.startsWith("{")) return emptyList()
    val payload = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
    val postCreditsStartMs = parsePostCreditsStartMs(payload, durationMs)
    val seen = LinkedHashSet<Triple<SkipSegmentKind, Long, Long>>()
    val out = ArrayList<MediaSkipSegment>(3)

    fun parseEarlySlot(kind: SkipSegmentKind, keyName: String) {
        val hitKey = optKeyIgnoreCase(payload, keyName) ?: return
        val obj = payload.optJSONObject(hitKey) ?: return
        val start = parseMsOrSecField(obj, "start_ms", "start_sec")
        if (start.present && start.valueMs == null) return
        val startMs = start.valueMs ?: 0L
        val end = parseMsOrSecField(obj, "end_ms", "end_sec")
        val endMs = end.valueMs ?: return
        if (endMs <= startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) return
        if (seen.add(Triple(kind, startMs, endMs))) {
            out +=
                MediaSkipSegment(
                    kind = kind,
                    startMs = startMs,
                    endMs = endMs,
                    label = defaultSkipSegmentLabel(kind),
                    source = COMMUNITY_SOURCE_INTRODB,
                )
        }
    }

    parseEarlySlot(SkipSegmentKind.INTRO, "intro")
    parseEarlySlot(SkipSegmentKind.RECAP, "recap")

    val outroKey = optKeyIgnoreCase(payload, "outro")
    val outroObj = if (outroKey != null) payload.optJSONObject(outroKey) else null
    if (outroObj != null) {
        val start = parseMsOrSecField(outroObj, "start_ms", "start_sec")
        val startMs = if (start.present) start.valueMs else null
        val end = parseMsOrSecField(outroObj, "end_ms", "end_sec")
        if (startMs != null && !(end.present && end.valueMs == null)) {
            var resolvedEnd: Long? = end.valueMs
            if (postCreditsStartMs != null && postCreditsStartMs > startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) {
                if (resolvedEnd == null || resolvedEnd > postCreditsStartMs) {
                    resolvedEnd = postCreditsStartMs
                }
            }
            val finalEndMs =
                when {
                    resolvedEnd != null ->
                        resolvedEnd.takeIf { it > startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS }
                    durationMs > 0L ->
                        durationMs.takeIf { it > startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS }
                    startMs > 0L -> OPEN_ENDED_SKIP_SEGMENT_END_MS
                    else -> null
                }
            if (finalEndMs != null && seen.add(Triple(SkipSegmentKind.OUTRO, startMs, finalEndMs))) {
                out +=
                    MediaSkipSegment(
                        kind = SkipSegmentKind.OUTRO,
                        startMs = startMs,
                        endMs = finalEndMs,
                        label = defaultSkipSegmentLabel(SkipSegmentKind.OUTRO),
                        source = COMMUNITY_SOURCE_INTRODB,
                    )
            }
        }
    }

    return out.sortedBy { it.startMs }
}

private fun extractObjectList(payload: JSONObject, vararg keys: String): List<JSONObject> {
    val hitKey = optKeyIgnoreCase(payload, *keys) ?: return emptyList()
    val arr: JSONArray? = payload.optJSONArray(hitKey)
    if (arr != null) {
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
    }
    return payload.optJSONObject(hitKey)?.let(::listOf) ?: emptyList()
}

/**
 * Pure JVM parser for `TheIntroDB v2` (`GET https://api.theintrodb.org/v2/media?...`).
 * Parses `intro[]`, `recap[]`, and `credits[]` (falling back to `outro[]`):
 * - `intro`/`recap`: `start_ms == null` defaults to `0L`; `end_ms` must be non-null and `> startMs + 3_000L`.
 * - `credits`/`outro`: `start_ms` must be non-null; `end_ms == null` resolves to `durationMs` when
 *   `durationMs > startMs + 3_000L`, or preserves `OPEN_ENDED_SKIP_SEGMENT_END_MS (-1L)` when
 *   `durationMs <= 0L` so `resolveSkipSegments()` maps it once playback duration is known.
 */
@JvmOverloads
fun parseTheIntroDbV2Segments(
    rawJson: String,
    durationMs: Long = 0L,
): List<MediaSkipSegment> {
    val trimmed = rawJson.trim()
    if (!trimmed.startsWith("{")) return emptyList()
    val payload = runCatching { JSONObject(trimmed) }.getOrNull() ?: return emptyList()
    val seen = LinkedHashSet<Triple<SkipSegmentKind, Long, Long>>()
    val out = ArrayList<MediaSkipSegment>(4)

    fun parseEarlyArray(kind: SkipSegmentKind, keyName: String) {
        for (obj in extractObjectList(payload, keyName)) {
            val start = parseMsOrSecField(obj, "start_ms", "start_sec")
            if (start.present && start.valueMs == null) continue
            val startMs = start.valueMs ?: 0L
            val end = parseMsOrSecField(obj, "end_ms", "end_sec")
            val endMs = end.valueMs ?: continue
            if (endMs <= startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) continue
            if (seen.add(Triple(kind, startMs, endMs))) {
                out +=
                    MediaSkipSegment(
                        kind = kind,
                        startMs = startMs,
                        endMs = endMs,
                        label = defaultSkipSegmentLabel(kind),
                        source = COMMUNITY_SOURCE_THEINTRODB_V2,
                    )
            }
        }
    }

    parseEarlyArray(SkipSegmentKind.INTRO, "intro")
    parseEarlyArray(SkipSegmentKind.RECAP, "recap")

    val creditsObjs =
        extractObjectList(payload, "credits").ifEmpty { extractObjectList(payload, "outro") }
    for (obj in creditsObjs) {
        val start = parseMsOrSecField(obj, "start_ms", "start_sec")
        val startMs = if (start.present) start.valueMs else null
        if (startMs == null) continue
        val end = parseMsOrSecField(obj, "end_ms", "end_sec")
        if (end.present && end.valueMs == null) continue
        val finalEndMs =
            when {
                end.valueMs != null ->
                    end.valueMs.takeIf { it > startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS }
                durationMs > 0L ->
                    durationMs.takeIf { it > startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS }
                startMs > 0L -> OPEN_ENDED_SKIP_SEGMENT_END_MS
                else -> null
            }
                ?: continue
        if (seen.add(Triple(SkipSegmentKind.OUTRO, startMs, finalEndMs))) {
            out +=
                MediaSkipSegment(
                    kind = SkipSegmentKind.OUTRO,
                    startMs = startMs,
                    endMs = finalEndMs,
                    label = defaultSkipSegmentLabel(SkipSegmentKind.OUTRO),
                    source = COMMUNITY_SOURCE_THEINTRODB_V2,
                )
        }
    }

    return out.sortedBy { it.startMs }
}

/**
 * Dual-source complementary merge: prefers `IntroDB` for any `SkipSegmentKind` it provides,
 * and fills missing kinds from `TheIntroDB v2`.
 */
fun mergeCommunitySkipSegments(
    introDbSegments: List<MediaSkipSegment>,
    theIntroDbV2Segments: List<MediaSkipSegment>,
): List<MediaSkipSegment> {
    if (introDbSegments.isEmpty()) return theIntroDbV2Segments.sortedBy { it.startMs }
    if (theIntroDbV2Segments.isEmpty()) return introDbSegments.sortedBy { it.startMs }
    val coveredKinds = introDbSegments.mapTo(HashSet()) { it.kind }
    val merged = ArrayList<MediaSkipSegment>(introDbSegments.size + theIntroDbV2Segments.size)
    merged.addAll(introDbSegments)
    for (seg in theIntroDbV2Segments) {
        if (seg.kind !in coveredKinds) {
            merged += seg
        }
    }
    return merged.sortedBy { it.startMs }
}

private data class CommunityHttpOutcome(
    val body: String?,
    val completed: Boolean,
)

private suspend fun fetchOptionalCommunityJson(
    httpClient: OkHttpClient,
    url: String,
): CommunityHttpOutcome =
    suspendCancellableCoroutine { cont ->
        val req =
            runCatching {
                Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", "PureVideo")
                    .get()
                    .build()
            }.getOrNull()
        if (req == null) {
            if (cont.isActive) cont.resume(CommunityHttpOutcome(body = null, completed = true))
            return@suspendCancellableCoroutine
        }
        val call = httpClient.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resume(CommunityHttpOutcome(body = null, completed = false))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val body =
                        runCatching {
                            response.use { r ->
                                if (r.isSuccessful) r.body?.string()?.takeIf { it.isNotBlank() } else null
                            }
                        }.getOrNull()
                    if (cont.isActive) {
                        cont.resume(CommunityHttpOutcome(body = body, completed = true))
                    }
                }
            }
        )
    }

private fun materializeOpenEndedSegments(
    segments: List<MediaSkipSegment>,
    durationMs: Long,
): List<MediaSkipSegment> {
    if (durationMs <= 0L || segments.none { it.endMs == OPEN_ENDED_SKIP_SEGMENT_END_MS }) {
        return segments
    }
    return segments.mapNotNull { seg ->
        if (seg.endMs == OPEN_ENDED_SKIP_SEGMENT_END_MS) {
            if (durationMs > seg.startMs + MIN_COMMUNITY_SKIP_SEGMENT_MS) {
                seg.copy(endMs = durationMs)
            } else {
                null
            }
        } else {
            seg
        }
    }
}

/**
 * Asynchronously fetches public crowd-sourced skip segments from `IntroDB` and `TheIntroDB v2`
 * using only public catalog IDs (`imdb_id` / `tmdb_id` + `season` + `episode`), cancelling cleanly
 * on episode switch or player exit and caching results in memory by `ExternalMediaIds`.
 */
suspend fun fetchCommunitySkipSegments(
    externalIds: ExternalMediaIds?,
    durationMs: Long = 0L,
    introDbBaseUrl: String = INTRODB_BASE_URL,
    theIntroDbV2BaseUrl: String = THEINTRODB_V2_BASE_URL,
    httpClient: OkHttpClient = communitySkipHttpClient,
    useCache: Boolean = true,
): List<MediaSkipSegment> {
    if (externalIds == null) return emptyList()
    val introUrl = buildIntroDbRequestUrl(externalIds, introDbBaseUrl)
    val theIntroUrl = buildTheIntroDbV2RequestUrl(externalIds, theIntroDbV2BaseUrl)
    if (introUrl == null && theIntroUrl == null) return emptyList()

    val cacheKey = communityCacheKey(externalIds)
    if (useCache) {
        communitySkipCache[cacheKey]?.let { cached ->
            return materializeOpenEndedSegments(cached, durationMs)
        }
    }

    return withContext(Dispatchers.IO) {
        coroutineScope {
            val introDeferred =
                introUrl?.let { url ->
                    async { fetchOptionalCommunityJson(httpClient, url) }
                }
            val theIntroDeferred =
                theIntroUrl?.let { url ->
                    async { fetchOptionalCommunityJson(httpClient, url) }
                }
            val introOutcome = introDeferred?.await()
            val theIntroOutcome = theIntroDeferred?.await()

            // Parse duration-agnostically (durationMs = 0L) so open-ended outros stay cached as
            // OPEN_ENDED_SKIP_SEGMENT_END_MS (-1L) and materialize accurately for any durationMs.
            val introSegments =
                introOutcome?.body?.let { parseIntroDbSegments(it, durationMs = 0L) }.orEmpty()
            val theIntroSegments =
                theIntroOutcome?.body?.let { parseTheIntroDbV2Segments(it, durationMs = 0L) }.orEmpty()
            val merged = mergeCommunitySkipSegments(introSegments, theIntroSegments)

            val allCompleted =
                (introOutcome == null || introOutcome.completed) &&
                    (theIntroOutcome == null || theIntroOutcome.completed)
            if (useCache && (merged.isNotEmpty() || allCompleted)) {
                communitySkipCache[cacheKey] = merged
            }
            materializeOpenEndedSegments(merged, durationMs)
        }
    }
}

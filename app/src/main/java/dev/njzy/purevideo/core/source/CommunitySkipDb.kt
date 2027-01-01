package dev.njzy.purevideo.core.source

import dev.njzy.purevideo.core.model.Entry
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
private val SEASON_EPISODE_CODE_REGEX = Regex("""(?i)\bS(\d{1,3})E(\d{1,4})\b""")

/**
 * Isolated read-only OkHttpClient strictly for anonymous public community skip-segment lookups
 * (IntroDB / TheIntroDB v2):
 * - No shared CookieJar, no auth interceptors, no Emby/Jellyfin headers, no filenames or URLs.
 * - Tolerant timeouts for single-origin IntroDB latency under Wi-Fi jitter while remaining cleanly
 *   cancellable on episode switch or player exit.
 */
private val communitySkipHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(5000, TimeUnit.MILLISECONDS)
        .readTimeout(6000, TimeUnit.MILLISECONDS)
        .callTimeout(8000, TimeUnit.MILLISECONDS)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
}

private fun newBoundedCommunitySkipCache(): MutableMap<String, List<MediaSkipSegment>> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, List<MediaSkipSegment>>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, List<MediaSkipSegment>>?,
            ): Boolean = size > MAX_COMMUNITY_CACHE_ENTRIES
        }
    )

private val introDbSkipCache: MutableMap<String, List<MediaSkipSegment>> =
    newBoundedCommunitySkipCache()

private val theIntroDbSkipCache: MutableMap<String, List<MediaSkipSegment>> =
    newBoundedCommunitySkipCache()

internal fun clearCommunitySkipDbCache() {
    introDbSkipCache.clear()
    theIntroDbSkipCache.clear()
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

private fun communityScopeKey(externalIds: ExternalMediaIds): String =
    if (externalIds.isEpisode) "ep:${externalIds.season}:${externalIds.episode}" else "mv"

private fun introDbCacheKey(externalIds: ExternalMediaIds): String? {
    val imdb = normalizeImdbId(externalIds.imdbId)
    if (imdb.isEmpty()) return null
    if (externalIds.isEpisode) {
        val season = externalIds.season ?: return null
        val episode = externalIds.episode ?: return null
        if (season < 0 || episode <= 0) return null
    }
    return "$imdb|${communityScopeKey(externalIds)}"
}

private fun theIntroDbCacheKey(externalIds: ExternalMediaIds): String? {
    val tmdb = normalizeTmdbId(externalIds.tmdbId)
    if (tmdb.isEmpty()) return null
    if (externalIds.isEpisode) {
        val season = externalIds.season ?: return null
        val episode = externalIds.episode ?: return null
        if (season < 0 || episode <= 0) return null
    }
    return "$tmdb|${communityScopeKey(externalIds)}"
}

/**
 * Pure JVM helper deriving the next episode's [ExternalMediaIds] from the current episode's
 * catalog IDs and the upcoming queue [Entry] so community skip segments can be silently prefetched
 * before auto-next switches episodes.
 */
fun deriveNextEpisodeExternalIds(
    currentIds: ExternalMediaIds?,
    currentEntry: Entry,
    nextEntry: Entry?,
): ExternalMediaIds? {
    if (
        currentIds == null ||
            !currentIds.isEpisode ||
            nextEntry == null ||
            nextEntry.id.isBlank() ||
            nextEntry.id == currentEntry.id
    ) {
        return null
    }
    if (
        normalizeImdbId(currentIds.imdbId).isEmpty() &&
            normalizeTmdbId(currentIds.tmdbId).isEmpty()
    ) {
        return null
    }
    if (
        currentEntry.seriesId.isNotBlank() &&
            nextEntry.seriesId.isNotBlank() &&
            currentEntry.seriesId != nextEntry.seriesId
    ) {
        return null
    }

    fun parseSeasonEpisode(text: String): Pair<Int, Int>? {
        if (text.isBlank()) return null
        val match = SEASON_EPISODE_CODE_REGEX.find(text) ?: return null
        val season = match.groupValues[1].toIntOrNull() ?: return null
        val episode = match.groupValues[2].toIntOrNull() ?: return null
        return if (season >= 0 && episode > 0) season to episode else null
    }

    val parsed = parseSeasonEpisode(nextEntry.subtitle) ?: parseSeasonEpisode(nextEntry.name)
    if (parsed != null) {
        return currentIds.copy(
            isEpisode = true,
            season = parsed.first,
            episode = parsed.second,
        )
    }

    val curSeason = currentIds.season ?: return null
    val curEpisode = currentIds.episode ?: return null
    if (curSeason < 0 || curEpisode < 0) return null
    return currentIds.copy(
        isEpisode = true,
        season = curSeason,
        episode = curEpisode + 1,
    )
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

data class CommunitySkipFetchResult(
    val segments: List<MediaSkipSegment>,
    val allSourcesCompleted: Boolean,
)

private data class CommunityHttpOutcome(
    val body: String?,
    val completed: Boolean,
    val statusCode: Int,
    val elapsedMs: Long,
)

private data class CommunitySourceFetchOutcome(
    val segments: List<MediaSkipSegment>,
    val completed: Boolean,
    val fromCache: Boolean,
    val statusCode: Int,
    val elapsedMs: Long,
    val attempts: Int,
)

private fun isTerminalCommunityHttpStatus(code: Int): Boolean =
    code in 200..299 || code == 400 || code == 404 || code == 410 || code == 422

private suspend fun fetchOptionalCommunityJson(
    httpClient: OkHttpClient,
    url: String,
): CommunityHttpOutcome =
    suspendCancellableCoroutine { cont ->
        val startedNs = System.nanoTime()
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
            if (cont.isActive) {
                cont.resume(
                    CommunityHttpOutcome(
                        body = null,
                        completed = true,
                        statusCode = -1,
                        elapsedMs = 0L,
                    )
                )
            }
            return@suspendCancellableCoroutine
        }
        val call = httpClient.newCall(req)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(
            object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                    if (cont.isActive) {
                        cont.resume(
                            CommunityHttpOutcome(
                                body = null,
                                completed = false,
                                statusCode = -1,
                                elapsedMs = elapsedMs,
                            )
                        )
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    val code = response.code
                    var body: String? = null
                    var readFailed = false
                    try {
                        response.use { r ->
                            if (r.isSuccessful) {
                                body = r.body?.string()?.takeIf { it.isNotBlank() }
                            }
                        }
                    } catch (_: IOException) {
                        readFailed = true
                    } catch (_: Throwable) {
                        readFailed = true
                    }
                    val elapsedMs = ((System.nanoTime() - startedNs) / 1_000_000L).coerceAtLeast(0L)
                    val completed = !readFailed && isTerminalCommunityHttpStatus(code)
                    if (cont.isActive) {
                        cont.resume(
                            CommunityHttpOutcome(
                                body = if (completed) body else null,
                                completed = completed,
                                statusCode = code,
                                elapsedMs = elapsedMs,
                            )
                        )
                    }
                }
            }
        )
    }

private suspend fun fetchSingleSourceWithRetry(
    url: String,
    cacheKey: String?,
    cache: MutableMap<String, List<MediaSkipSegment>>,
    httpClient: OkHttpClient,
    useCache: Boolean,
    retryDelayMs: Long,
    parser: (String) -> List<MediaSkipSegment>,
): CommunitySourceFetchOutcome {
    if (useCache && cacheKey != null) {
        cache[cacheKey]?.let { cached ->
            return CommunitySourceFetchOutcome(
                segments = cached,
                completed = true,
                fromCache = true,
                statusCode = 200,
                elapsedMs = 0L,
                attempts = 0,
            )
        }
    }

    var lastOutcome = fetchOptionalCommunityJson(httpClient, url)
    var totalElapsedMs = lastOutcome.elapsedMs
    var attempts = 1

    if (!lastOutcome.completed) {
        if (retryDelayMs > 0L) {
            delay(retryDelayMs)
        }
        lastOutcome = fetchOptionalCommunityJson(httpClient, url)
        totalElapsedMs += lastOutcome.elapsedMs
        attempts = 2
    }

    val parsed =
        if (lastOutcome.completed) {
            lastOutcome.body?.let(parser).orEmpty()
        } else {
            emptyList()
        }
    if (useCache && cacheKey != null && lastOutcome.completed) {
        cache[cacheKey] = parsed
    }
    return CommunitySourceFetchOutcome(
        segments = parsed,
        completed = lastOutcome.completed,
        fromCache = false,
        statusCode = lastOutcome.statusCode,
        elapsedMs = totalElapsedMs,
        attempts = attempts,
    )
}

private fun formatCommunitySourceDiag(
    label: String,
    outcome: CommunitySourceFetchOutcome?,
): String {
    if (outcome == null) return "$label=skip"
    if (outcome.fromCache) return "$label=cache(${outcome.segments.size})"
    val status = if (outcome.statusCode >= 0) "http${outcome.statusCode}" else "netErr"
    return "$label=$status/${outcome.elapsedMs}ms/a${outcome.attempts}(${outcome.segments.size})"
}

private fun logCommunitySkipSummary(
    externalIds: ExternalMediaIds,
    introOutcome: CommunitySourceFetchOutcome?,
    theIntroOutcome: CommunitySourceFetchOutcome?,
    merged: List<MediaSkipSegment>,
    allCompleted: Boolean,
) {
    runCatching {
        val imdb = normalizeImdbId(externalIds.imdbId).ifEmpty { "-" }
        val tmdb = normalizeTmdbId(externalIds.tmdbId).ifEmpty { "-" }
        val scope =
            if (externalIds.isEpisode) {
                "s=${externalIds.season ?: -1} e=${externalIds.episode ?: -1}"
            } else {
                "movie"
            }
        val kinds =
            if (merged.isEmpty()) "none"
            else merged.joinToString(",") { it.kind.name }
        android.util.Log.i(
            "PureVideoSkip",
            "imdb=$imdb tmdb=$tmdb $scope " +
                "${formatCommunitySourceDiag("introdb", introOutcome)} " +
                "${formatCommunitySourceDiag("theintrodb", theIntroOutcome)} " +
                "merged=${merged.size}[$kinds] complete=$allCompleted",
        )
    }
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
 * using only public catalog IDs (`imdb_id` / `tmdb_id` + `season` + `episode`):
 * - Uses per-source bounded LRU caches so partial transient failures never poison cached results.
 * - Retries transiently-failed sources once with backoff (`retryDelayMs`).
 * - Progressively emits partial/merged non-empty segments via [onProgress] as soon as either
 *   source finishes, then re-merges with strict `IntroDB > TheIntroDB v2` precedence when the
 *   slower source arrives.
 */
suspend fun fetchCommunitySkipSegmentsDetailed(
    externalIds: ExternalMediaIds?,
    durationMs: Long = 0L,
    introDbBaseUrl: String = INTRODB_BASE_URL,
    theIntroDbV2BaseUrl: String = THEINTRODB_V2_BASE_URL,
    httpClient: OkHttpClient = communitySkipHttpClient,
    useCache: Boolean = true,
    retryDelayMs: Long = 1_200L,
    onProgress: ((List<MediaSkipSegment>) -> Unit)? = null,
): CommunitySkipFetchResult {
    if (externalIds == null) {
        return CommunitySkipFetchResult(emptyList(), allSourcesCompleted = true)
    }
    val introUrl = buildIntroDbRequestUrl(externalIds, introDbBaseUrl)
    val theIntroUrl = buildTheIntroDbV2RequestUrl(externalIds, theIntroDbV2BaseUrl)
    if (introUrl == null && theIntroUrl == null) {
        return CommunitySkipFetchResult(emptyList(), allSourcesCompleted = true)
    }

    val introKey = introUrl?.let { introDbCacheKey(externalIds) }
    val theIntroKey = theIntroUrl?.let { theIntroDbCacheKey(externalIds) }
    val introCached = if (useCache && introKey != null) introDbSkipCache[introKey] else null
    val theIntroCached = if (useCache && theIntroKey != null) theIntroDbSkipCache[theIntroKey] else null

    val introNeedsNet = introUrl != null && introCached == null
    val theIntroNeedsNet = theIntroUrl != null && theIntroCached == null

    // Fast-path when every applicable source is already warm in its per-source cache.
    if (!introNeedsNet && !theIntroNeedsNet) {
        val introOutcome =
            introUrl?.let {
                CommunitySourceFetchOutcome(
                    segments = introCached.orEmpty(),
                    completed = true,
                    fromCache = true,
                    statusCode = 200,
                    elapsedMs = 0L,
                    attempts = 0,
                )
            }
        val theIntroOutcome =
            theIntroUrl?.let {
                CommunitySourceFetchOutcome(
                    segments = theIntroCached.orEmpty(),
                    completed = true,
                    fromCache = true,
                    statusCode = 200,
                    elapsedMs = 0L,
                    attempts = 0,
                )
            }
        val merged = mergeCommunitySkipSegments(introCached.orEmpty(), theIntroCached.orEmpty())
        val materialized = materializeOpenEndedSegments(merged, durationMs)
        logCommunitySkipSummary(
            externalIds = externalIds,
            introOutcome = introOutcome,
            theIntroOutcome = theIntroOutcome,
            merged = materialized,
            allCompleted = true,
        )
        if (materialized.isNotEmpty()) {
            onProgress?.invoke(materialized)
        }
        return CommunitySkipFetchResult(
            segments = materialized,
            allSourcesCompleted = true,
        )
    }

    return withContext(Dispatchers.IO) {
        coroutineScope {
            val progressMutex = Mutex()
            var latestIntro: List<MediaSkipSegment> = introCached.orEmpty()
            var latestTheIntro: List<MediaSkipSegment> = theIntroCached.orEmpty()
            var lastEmitted: List<MediaSkipSegment> = emptyList()

            suspend fun emitLocked() {
                val merged = mergeCommunitySkipSegments(latestIntro, latestTheIntro)
                val materialized = materializeOpenEndedSegments(merged, durationMs)
                if (materialized.isNotEmpty() && materialized != lastEmitted) {
                    lastEmitted = materialized
                    onProgress?.invoke(materialized)
                }
            }

            // If one source is already cached with segments, emit it immediately before waiting on network.
            if (latestIntro.isNotEmpty() || latestTheIntro.isNotEmpty()) {
                progressMutex.withLock { emitLocked() }
            }

            // Parse duration-agnostically (durationMs = 0L) so open-ended outros stay cached as
            // OPEN_ENDED_SKIP_SEGMENT_END_MS (-1L) and materialize accurately for any durationMs.
            val introDeferred =
                if (introNeedsNet) {
                    async {
                        val outcome =
                            fetchSingleSourceWithRetry(
                                url = introUrl,
                                cacheKey = introKey,
                                cache = introDbSkipCache,
                                httpClient = httpClient,
                                useCache = useCache,
                                retryDelayMs = retryDelayMs,
                                parser = { parseIntroDbSegments(it, durationMs = 0L) },
                            )
                        if (outcome.segments.isNotEmpty()) {
                            progressMutex.withLock {
                                latestIntro = outcome.segments
                                emitLocked()
                            }
                        }
                        outcome
                    }
                } else {
                    null
                }

            val theIntroDeferred =
                if (theIntroNeedsNet) {
                    async {
                        val outcome =
                            fetchSingleSourceWithRetry(
                                url = theIntroUrl,
                                cacheKey = theIntroKey,
                                cache = theIntroDbSkipCache,
                                httpClient = httpClient,
                                useCache = useCache,
                                retryDelayMs = retryDelayMs,
                                parser = { parseTheIntroDbV2Segments(it, durationMs = 0L) },
                            )
                        if (outcome.segments.isNotEmpty()) {
                            progressMutex.withLock {
                                latestTheIntro = outcome.segments
                                emitLocked()
                            }
                        }
                        outcome
                    }
                } else {
                    null
                }

            val introOutcome =
                introDeferred?.await()
                    ?: introUrl?.let {
                        CommunitySourceFetchOutcome(
                            segments = introCached.orEmpty(),
                            completed = true,
                            fromCache = true,
                            statusCode = 200,
                            elapsedMs = 0L,
                            attempts = 0,
                        )
                    }
            val theIntroOutcome =
                theIntroDeferred?.await()
                    ?: theIntroUrl?.let {
                        CommunitySourceFetchOutcome(
                            segments = theIntroCached.orEmpty(),
                            completed = true,
                            fromCache = true,
                            statusCode = 200,
                            elapsedMs = 0L,
                            attempts = 0,
                        )
                    }

            val merged =
                mergeCommunitySkipSegments(
                    introOutcome?.segments.orEmpty(),
                    theIntroOutcome?.segments.orEmpty(),
                )
            val materialized = materializeOpenEndedSegments(merged, durationMs)
            val allCompleted =
                (introOutcome == null || introOutcome.completed) &&
                    (theIntroOutcome == null || theIntroOutcome.completed)

            logCommunitySkipSummary(
                externalIds = externalIds,
                introOutcome = introOutcome,
                theIntroOutcome = theIntroOutcome,
                merged = materialized,
                allCompleted = allCompleted,
            )

            CommunitySkipFetchResult(
                segments = materialized,
                allSourcesCompleted = allCompleted,
            )
        }
    }
}

/**
 * Backward-compatible helper returning only the final merged [MediaSkipSegment] list.
 */
suspend fun fetchCommunitySkipSegments(
    externalIds: ExternalMediaIds?,
    durationMs: Long = 0L,
    introDbBaseUrl: String = INTRODB_BASE_URL,
    theIntroDbV2BaseUrl: String = THEINTRODB_V2_BASE_URL,
    httpClient: OkHttpClient = communitySkipHttpClient,
    useCache: Boolean = true,
    retryDelayMs: Long = 1_200L,
    onProgress: ((List<MediaSkipSegment>) -> Unit)? = null,
): List<MediaSkipSegment> =
    fetchCommunitySkipSegmentsDetailed(
        externalIds = externalIds,
        durationMs = durationMs,
        introDbBaseUrl = introDbBaseUrl,
        theIntroDbV2BaseUrl = theIntroDbV2BaseUrl,
        httpClient = httpClient,
        useCache = useCache,
        retryDelayMs = retryDelayMs,
        onProgress = onProgress,
    ).segments

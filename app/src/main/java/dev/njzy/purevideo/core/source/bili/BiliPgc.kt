package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.buildBiliVideoshotSpec
import dev.njzy.purevideo.core.source.child
import dev.njzy.purevideo.core.source.rows
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

private val REDIRECT_EP_REGEX = Regex("""/bangumi/play/ep(\d+)""")

/**
 * Extracts `ep_id` from a UGC `web-interface/view` `data.redirect_url` (e.g.
 * `https://www.bilibili.com/bangumi/play/ep123456`) to seamlessly route copyrighted BV items to PGC.
 */
fun extractRedirectEpId(redirectUrl: String): String? =
    REDIRECT_EP_REGEX.find(redirectUrl.trim())?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }

private fun parsePgcEpisodeObject(ep: JSONObject, seasonId: String): Entry? {
    val epId = ep.optLong("id", 0L).takeIf { it > 0L } ?: ep.optLong("ep_id", 0L)
    if (epId <= 0L) return null
    val titleNum = ep.optString("title").trim()
    val longTitle = ep.optString("long_title").trim()
    val badge = ep.optString("badge").trim()
    val displayTitle =
        when {
            titleNum.isNotBlank() && longTitle.isNotBlank() ->
                if (titleNum.all(Char::isDigit)) "第${titleNum}话 · $longTitle" else "$titleNum · $longTitle"
            longTitle.isNotBlank() -> longTitle
            titleNum.isNotBlank() -> if (titleNum.all(Char::isDigit)) "第${titleNum}话" else titleNum
            else -> "正片"
        }
    val subtitle =
        if (titleNum.isNotBlank() && titleNum.all(Char::isDigit)) "第${titleNum}话"
        else titleNum.ifBlank { longTitle }
    val cid = ep.optLong("cid", 0L).takeIf { it > 0L }?.toString().orEmpty()
    val aid = ep.optLong("aid", 0L).takeIf { it > 0L }?.toString().orEmpty()
    val cover = normalizeBiliPic(ep.optString("cover"))
    // pgc/view/web/season reports episode durations in milliseconds, including short previews.
    val durMs = ep.optLong("duration", 0L).coerceAtLeast(0L)
    return Entry(
        id = "ep:$epId",
        name = stripHtmlTags(displayTitle),
        art = cover,
        banner = cover,
        note = badge,
        version = cid,
        aid = aid,
        duration = durMs,
        subtitle = subtitle,
        seriesId = seasonId,
        itemType = "bili_pgc_ep",
    )
}

/**
 * Pure JVM parser for `GET /pgc/view/web/season` (`result` root object).
 */
fun parsePgcSeasonDetail(result: JSONObject, focusEpId: String = ""): BiliPgcDetail {
    val seasonId = result.optLong("season_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
    val seasonType = result.optInt("type", 1)
    val title = stripHtmlTags(result.optString("title"))
    val cover = normalizeBiliPic(result.optString("cover"))
    val evaluate = result.optString("evaluate").trim()
    val statusDesc = result.child("new_ep").optString("desc").trim()
    val ratingScore = result.child("rating").optDouble("score", 0.0)
    val rating = if (ratingScore > 0.0) String.format(java.util.Locale.US, "%.1f", ratingScore) else ""

    val areas = result.rows("areas").mapNotNull { it.optString("name").trim().takeIf(String::isNotEmpty) }
    val styles =
        result.optJSONArray("styles")?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
        }.orEmpty()
    val tags = (listOfNotNull(statusDesc.takeIf { it.isNotBlank() }) + areas + styles).distinct().take(6)

    val seasons =
        result.rows("seasons").mapNotNull { s ->
            val sid = s.optLong("season_id", 0L)
            if (sid <= 0L) return@mapNotNull null
            val sTitle =
                s.optString("season_title").ifBlank { s.optString("title") }.trim().ifBlank { "第 $sid 季" }
            NavigationNode("ss:$sid", sTitle, type = "bili_pgc_season")
        }

    val userStatus = result.child("user_status")
    val followed =
        userStatus.optInt("follow", 0) == 1 || userStatus.optBoolean("follow", false)
    val progressObj = userStatus.child("progress")
    val lastEpId = progressObj.optLong("last_ep_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
    val lastTimeMs = progressObj.optLong("last_time", 0L).coerceAtLeast(0L) * 1000L

    val rawEpisodes = result.rows("episodes").mapNotNull { parsePgcEpisodeObject(it, seasonId) }
    val episodes =
        rawEpisodes.map { ep ->
            if (lastEpId.isNotBlank() && ep.id == "ep:$lastEpId" && lastTimeMs > 0L) {
                ep.copy(progress = lastTimeMs)
            } else ep
        }

    val bonusSections =
        result.rows("section").mapNotNull { sec ->
            val secTitle = sec.optString("title").trim().ifBlank { "番外 / 花絮" }
            val secEps = sec.rows("episodes").mapNotNull { parsePgcEpisodeObject(it, seasonId) }
            if (secEps.isEmpty()) null else Section(secTitle, secEps, wide = true, action = "play")
        }

    val effectiveFocus =
        when {
            focusEpId.isNotBlank() && episodes.any { it.id == "ep:$focusEpId" } -> "ep:$focusEpId"
            lastEpId.isNotBlank() && episodes.any { it.id == "ep:$lastEpId" } -> "ep:$lastEpId"
            else -> episodes.firstOrNull()?.id.orEmpty()
        }

    return BiliPgcDetail(
        seasonId = seasonId,
        seasonType = seasonType,
        title = title,
        cover = cover,
        desc = evaluate.ifBlank { statusDesc },
        statusDesc = statusDesc,
        rating = rating,
        tags = tags,
        seasons = seasons,
        episodes = episodes,
        bonusSections = bonusSections,
        followed = followed,
        focusEpisodeId = effectiveFocus,
        lastProgressMs = lastTimeMs,
    )
}

/**
 * Pure JVM merger for `GET /pgc/view/web/season/user/status?season_id=<sid>` (`result` object).
 * Because `/pgc/view/web/season` is CDN-cached and frequently omits per-user `follow`/`progress`,
 * this authoritative overlay reconciles `followed`, `lastProgressMs`, `focusEpisodeId`, and
 * episode resume timestamps for logged-in accounts.
 */
fun mergePgcUserStatus(
    detail: BiliPgcDetail,
    userStatus: JSONObject,
    explicitFocusEpId: String = "",
): BiliPgcDetail {
    val followRaw = userStatus.opt("follow")
    val followed =
        when (followRaw) {
            is Number -> followRaw.toInt() == 1
            is Boolean -> followRaw
            is String -> followRaw == "1" || followRaw.equals("true", ignoreCase = true)
            else -> detail.followed
        }
    val progressObj = userStatus.child("progress")
    val lastEpId = progressObj.optLong("last_ep_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
    val lastTimeSec = progressObj.optLong("last_time", -1L)
    val lastTimeMs = if (lastTimeSec > 0L) lastTimeSec * 1000L else detail.lastProgressMs

    val updatedEpisodes =
        if (lastEpId.isNotBlank() && lastTimeMs > 0L) {
            detail.episodes.map { ep ->
                if (ep.id == "ep:$lastEpId") ep.copy(progress = lastTimeMs) else ep
            }
        } else {
            detail.episodes
        }

    val updatedFocus =
        when {
            explicitFocusEpId.isNotBlank() && updatedEpisodes.any { it.id == "ep:$explicitFocusEpId" } ->
                "ep:$explicitFocusEpId"
            lastEpId.isNotBlank() && updatedEpisodes.any { it.id == "ep:$lastEpId" } ->
                "ep:$lastEpId"
            else -> detail.focusEpisodeId
        }

    return detail.copy(
        followed = followed,
        episodes = updatedEpisodes,
        focusEpisodeId = updatedFocus,
        lastProgressMs = lastTimeMs,
    )
}

fun buildPgcDetailPage(detail: BiliPgcDetail): Page {
    val hero =
        Entry(
            id = "ss:${detail.seasonId}",
            name = detail.title,
            art = detail.cover,
            banner = detail.cover,
            note = detail.desc,
            tags = detail.tags,
            rating = detail.rating,
            seriesId = detail.seasonId,
            itemType = "bili_pgc_season",
            fav = detail.followed,
        )
    val mainSection =
        if (detail.episodes.isNotEmpty()) listOf(Section("正片", detail.episodes, wide = true, action = "play"))
        else emptyList()
    return Page(
        sections = mainSection + detail.bonusSections,
        hero = hero,
        seasons = detail.seasons,
        selectedSeasonId = if (detail.seasonId.isNotBlank()) "ss:${detail.seasonId}" else "",
        focusEpisodeId = detail.focusEpisodeId,
    )
}

class BiliPgc(private val client: BiliClient) {
    private val seasonCache = ConcurrentHashMap<String, Pair<Long, BiliPgcDetail>>()
    private val epToSeason = ConcurrentHashMap<String, String>()
    private val cacheTtlMs = 5L * 60L * 1000L

    fun seasonTypeFor(seasonId: String): Int =
        seasonCache[seasonId]?.second?.seasonType ?: 1

    fun invalidateSeasonCache(seasonId: String) {
        val cleanSid = seasonId.removePrefix("ss:").trim()
        if (cleanSid.isNotBlank()) {
            seasonCache.remove(cleanSid)
        }
    }

    fun fetchSeasonDetail(
        seasonId: String = "",
        epId: String = "",
        useCache: Boolean = true,
        fallbackFollowed: Boolean = false,
    ): BiliPgcDetail {
        val cleanSid = seasonId.removePrefix("ss:").trim()
        val cleanEpId = epId.removePrefix("ep:").trim()
        val now = System.currentTimeMillis()
        val lookupSid = cleanSid.ifBlank { epToSeason[cleanEpId].orEmpty() }
        if (useCache && lookupSid.isNotBlank()) {
            val cached = seasonCache[lookupSid]
            if (cached != null && now - cached.first < cacheTtlMs) {
                val base = cached.second
                return if (cleanEpId.isNotBlank() && base.episodes.any { it.id == "ep:$cleanEpId" }) {
                    base.copy(focusEpisodeId = "ep:$cleanEpId")
                } else base
            }
        }

        val params =
            when {
                cleanSid.isNotBlank() -> mapOf("season_id" to cleanSid)
                cleanEpId.isNotBlank() -> mapOf("ep_id" to cleanEpId)
                else -> throw Failure("缺少番剧/剧集编号")
            }
        val ref =
            if (cleanEpId.isNotBlank()) "${BILI_HOME}bangumi/play/ep$cleanEpId"
            else "${BILI_HOME}bangumi/play/ss$cleanSid"
        val raw = client.pgcRaw("view/web/season", params, ref)
        val result = raw.optJSONObject("result") ?: throw Failure("未能读取番剧详情")
        var detail = parsePgcSeasonDetail(result, focusEpId = cleanEpId)

        // `/pgc/view/web/season` is CDN-cached and omits per-user follow/progress; query authoritative
        // `/pgc/view/web/season/user/status` for logged-in accounts.
        var mergedUserStatus = false
        if (client.isLoggedIn && detail.seasonId.isNotBlank()) {
            val statusResult =
                runCatching {
                    client
                        .pgcRaw(
                            "view/web/season/user/status",
                            mapOf("season_id" to detail.seasonId),
                            ref,
                        )
                        .optJSONObject("result")
                }.getOrNull()
            if (statusResult != null && statusResult.optInt("login", 0) == 1) {
                detail = mergePgcUserStatus(detail, statusResult, explicitFocusEpId = cleanEpId)
                mergedUserStatus = true
            }
        }
        if (!mergedUserStatus && fallbackFollowed && !detail.followed) {
            detail = detail.copy(followed = true)
        }

        if (detail.seasonId.isNotBlank()) {
            seasonCache[detail.seasonId] = now to detail
            detail.episodes.forEach { ep ->
                val idNum = ep.id.removePrefix("ep:")
                if (idNum.isNotBlank()) epToSeason[idNum] = detail.seasonId
            }
            detail.bonusSections.flatMap { it.entries }.forEach { ep ->
                val idNum = ep.id.removePrefix("ep:")
                if (idNum.isNotBlank()) epToSeason[idNum] = detail.seasonId
            }
        }
        return detail
    }

    fun detailPage(e: Entry, selectedSeasonId: String = ""): Page {
        val targetSid =
            selectedSeasonId.removePrefix("ss:").ifBlank {
                if (e.id.startsWith("ss:")) e.id.removePrefix("ss:") else ""
            }
        val targetEpId = if (e.id.startsWith("ep:")) e.id.removePrefix("ep:") else ""
        val detail =
            fetchSeasonDetail(
                seasonId = targetSid,
                epId = targetEpId,
                useCache = false,
                fallbackFollowed = e.fav,
            )
        return buildPgcDetailPage(detail)
    }

    fun fetchSeasonEpisodes(seasonId: String): List<Entry> =
        runCatching { fetchSeasonDetail(seasonId = seasonId).episodes }.getOrDefault(emptyList())

    fun playPgc(
        e: Entry,
        preferredQn: Int = 0,
        preferredAudioId: Int = 0,
    ): PlaybackTarget {
        val initialSid =
            if (e.id.startsWith("ss:")) e.id.removePrefix("ss:")
            else e.seriesId.removePrefix("ss:")
        val initialEpId = if (e.id.startsWith("ep:")) e.id.removePrefix("ep:") else ""

        val seasonDetail =
            runCatching {
                fetchSeasonDetail(
                    seasonId = if (initialEpId.isBlank()) initialSid else "",
                    epId = initialEpId,
                    useCache = true,
                )
            }.getOrNull()

        val allEps =
            seasonDetail?.let { it.episodes + it.bonusSections.flatMap { sec -> sec.entries } }.orEmpty()
        val matchedEp =
            when {
                initialEpId.isNotBlank() -> allEps.firstOrNull { it.id == "ep:$initialEpId" }
                seasonDetail?.focusEpisodeId?.isNotBlank() == true ->
                    allEps.firstOrNull { it.id == seasonDetail.focusEpisodeId }
                else -> seasonDetail?.episodes?.firstOrNull()
            }

        val epId =
            initialEpId.ifBlank { matchedEp?.id?.removePrefix("ep:").orEmpty() }
        if (epId.isBlank()) throw Failure("当前剧集暂无可播放正片")

        val cid = e.version.ifBlank { matchedEp?.version.orEmpty() }
        val aid = e.aid.ifBlank { matchedEp?.aid.orEmpty() }
        val sid = seasonDetail?.seasonId?.ifBlank { initialSid } ?: initialSid
        val epName =
            matchedEp?.name?.ifBlank { e.name } ?: e.name.ifBlank { seasonDetail?.title ?: "番剧" }
        val epArt = e.art.ifBlank { matchedEp?.art.orEmpty() }.ifBlank { seasonDetail?.cover.orEmpty() }
        val epDur = e.duration.takeIf { it > 0L } ?: (matchedEp?.duration ?: 0L)
        val epSub = e.subtitle.ifBlank { matchedEp?.subtitle.orEmpty() }

        val ref = "${BILI_HOME}bangumi/play/ep$epId"
        val params =
            buildMap<String, Any> {
                put("ep_id", epId)
                if (cid.isNotBlank()) put("cid", cid)
                put("qn", 127)
                put("fnver", 0)
                put("fnval", 4048)
                put("fourk", 1)
                put("from_client", "BROWSER")
                put("is_main_page", "true")
                put("need_fragment", "true")
                put("support_multi_audio", "true")
                if (!client.isVip) put("try_look", 1)
            }

        // Primary: pgc/player/web/v2/playurl; fallback to v1 on non-auth/non-region/non-404 errors or empty streams
        val rawResponse = fetchPgcPlayUrlWithFallback(params, ref)
        val sel =
            selectBiliStreams(
                d = rawResponse,
                m = JSONObject(),
                preferredQn = preferredQn,
                preferredAudioId = preferredAudioId,
            )

        val resolvedItem =
            e.copy(
                id = "ep:$epId",
                name = epName,
                art = epArt,
                banner = epArt,
                version = cid,
                aid = aid,
                duration = epDur,
                subtitle = epSub,
                seriesId = sid,
                itemType = "bili_pgc_ep",
                colorHint = sel.colorHint ?: e.colorHint,
                chapters = sel.chapters.ifEmpty { e.chapters },
            )

        val episodeQueue =
            if (seasonDetail != null && seasonDetail.episodes.any { it.id == "ep:$epId" }) {
                seasonDetail.episodes
            } else {
                allEps.filter { it.seriesId == sid }.ifEmpty { listOf(resolvedItem) }
            }

        val externalSubs =
            fetchBiliSubtitles(
                client = client,
                aid = aid,
                cid = cid,
                epId = epId,
                referer = ref,
            )

        val seekPreview =
            buildBiliVideoshotSpec(
                bvid = "",
                aid = aid.toLongOrNull() ?: 0L,
                cid = cid.toLongOrNull() ?: 0L,
            )

        return PlaybackTarget(
            source = client.source,
            item = resolvedItem,
            url = sel.videoUrl,
            headers = BILI_BROWSER_HEADERS + mapOf("Referer" to ref, "Origin" to BILI_ORIGIN),
            audio = sel.audioUrl,
            videoOptions = sel.videoOptions,
            audioOptions = sel.audioOptions,
            selectedVideoQn = sel.selectedQn,
            selectedAudioId = sel.selectedAudioId,
            externalSubs = externalSubs,
            episodeQueue = episodeQueue,
            seriesSeasons = seasonDetail?.seasons.orEmpty(),
            selectedSeasonId = if (sid.isNotBlank()) "ss:$sid" else "",
            videoUrls = sel.videoUrls,
            audioUrls = sel.audioUrls,
            videoSegments = sel.videoSegments,
            chunkedRange = true,
            isPreview = sel.isPreview,
            previewNotice = sel.previewNotice,
            seekPreview = seekPreview,
        )
    }

    private fun fetchPgcPlayUrlWithFallback(params: Map<String, Any>, ref: String): JSONObject {
        val nonFallbackCodes = setOf(-10403, -404, -101, 62002, 62004, 62012)
        val v2Result =
            try {
                client.pgcRaw("player/web/v2/playurl", params, ref)
            } catch (ex: BiliApiException) {
                if (ex.code in nonFallbackCodes) throw ex
                null
            } catch (_: Exception) {
                null
            }
        if (v2Result != null) {
            val payload = extractPlayUrlPayload(v2Result)
            val hasStreams =
                parseBiliVideoOptions(payload.child("dash")).isNotEmpty() ||
                    parseDurlSegments(payload).first.isNotEmpty()
            if (hasStreams) return v2Result
        }
        return client.pgcRaw("player/web/playurl", params, ref)
    }
}

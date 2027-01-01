package dev.njzy.purevideo.core.source.bili

import androidx.media3.common.C
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.buildBiliVideoshotSpec
import dev.njzy.purevideo.core.source.child
import dev.njzy.purevideo.core.source.rows
import java.util.Locale
import org.json.JSONObject

fun biliQualityLabels(qn: Int): Pair<String, String> =
    when (qn) {
        127 -> "8K 超高清" to "8K"
        126 -> "杜比视界" to "杜比视界"
        125 -> "HDR 真彩" to "HDR"
        120 -> "4K 超清" to "4K"
        116 -> "1080P60" to "1080P60"
        112 -> "1080P+" to "1080P+"
        80 -> "1080P" to "1080P"
        64 -> "720P" to "720P"
        32 -> "480P" to "480P"
        16 -> "360P" to "360P"
        else -> "${qn}P" to "${qn}P"
    }

private fun formatBitrate(bps: Long): String =
    when {
        bps >= 1_000_000L -> String.format(Locale.US, "%.1f Mbps", bps / 1_000_000.0)
        bps >= 1_000L -> "${bps / 1_000L} kbps"
        else -> ""
    }

private fun parseFpsLabel(obj: JSONObject): String {
    val fpsRaw = obj.optString("frameRate").ifBlank { obj.optString("frame_rate") }
    return fpsRaw.toDoubleOrNull()?.let { f ->
        when {
            f >= 55.0 -> "60fps"
            f >= 45.0 -> "50fps"
            f >= 28.0 -> "30fps"
            f >= 22.0 -> "24fps"
            else -> "${f.toInt()}fps"
        }
    } ?: ""
}

/**
 * Injects Frame-0 HDR/Dolby Vision color hints for Bilibili qn=125 (HDR10/PQ) and qn=126 (Dolby Vision)
 * so the player can pre-lock the HDR pipeline before MediaCodec emits its first format callback.
 */
fun biliColorHintForOption(opt: BiliVideoOption?): VideoColorHint? {
    if (opt == null) return null
    return when (opt.qn) {
        126 ->
            VideoColorHint(
                sampleMimeType = "video/dolby-vision",
                codecs = opt.codecs.ifBlank { "dvh1.05.06" },
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                hdrFormatTag = "Dolby Vision",
            )
        125 ->
            VideoColorHint(
                sampleMimeType = "video/hevc",
                codecs = opt.codecs.ifBlank { "hev1.2.4.L153.B0" },
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                hdrFormatTag = "HDR10",
            )
        else -> null
    }
}

/**
 * Parses all DASH video streams grouped by quality tier (`qn`):
 * - Ranks `baseUrl` + all `backupUrl` via [extractRankedStreamUrls] (domestic UPOS first, PCDN last)
 * - Selects best XR2+ Gen 2 codec (`HEVC/DV > AVC > AV1`) as primary
 * - Preserves alternative codecs of the same `qn` inside `fallbackVariants` for automatic decode fallback
 */
fun parseBiliVideoOptions(dash: JSONObject): List<BiliVideoOption> {
    val raw =
        dash.rows("video").filter {
            extractRankedStreamUrls(it).isNotEmpty() && it.optInt("id") > 0
        }
    if (raw.isEmpty()) return emptyList()
    return raw
        .groupBy { it.optInt("id") }
        .mapNotNull { (qn, candidates) ->
            val ordered =
                candidates.sortedWith(
                    compareByDescending<JSONObject> {
                            biliCodecPriority(it.optString("codecs"), it.optInt("codecid"), qn)
                        }
                        .thenByDescending { it.optLong("bandwidth") }
                )
            val best = ordered.firstOrNull() ?: return@mapNotNull null
            val bestUrls = extractRankedStreamUrls(best)
            if (bestUrls.isEmpty()) return@mapNotNull null

            val (label, shortLabel) = biliQualityLabels(qn)
            val codecs = best.optString("codecs")
            val codecId = best.optInt("codecid")
            val bestCodecLabel = biliCodecLabel(codecs, codecId)

            val seenVariantKey = HashSet<String>().apply { add("$bestCodecLabel:${bestUrls.first()}") }
            val fallbacks =
                ordered.drop(1).mapNotNull { alt ->
                    val altUrls = extractRankedStreamUrls(alt)
                    if (altUrls.isEmpty()) return@mapNotNull null
                    val altCodecs = alt.optString("codecs")
                    val altCodecId = alt.optInt("codecid")
                    val altCodecLabel = biliCodecLabel(altCodecs, altCodecId)
                    val key = "$altCodecLabel:${altUrls.first()}"
                    if (!seenVariantKey.add(key)) return@mapNotNull null
                    BiliCodecVariant(
                        codecs = altCodecs,
                        codecLabel = altCodecLabel,
                        codecId = altCodecId,
                        bandwidth = alt.optLong("bandwidth"),
                        urls = altUrls,
                        width = alt.optInt("width"),
                        height = alt.optInt("height"),
                        fps = parseFpsLabel(alt),
                    )
                }

            BiliVideoOption(
                qn = qn,
                label = label,
                shortLabel = shortLabel,
                width = best.optInt("width"),
                height = best.optInt("height"),
                fps = parseFpsLabel(best),
                codecs = codecs,
                codecLabel = bestCodecLabel,
                bandwidth = best.optLong("bandwidth"),
                url = bestUrls.first(),
                urls = bestUrls,
                fallbackVariants = fallbacks,
            )
        }
        .sortedByDescending { it.qn }
}

fun parseBiliAudioOptions(dash: JSONObject): List<BiliAudioOption> {
    val out = mutableListOf<BiliAudioOption>()

    // 1. Hi-Res lossless FLAC (`dash.flac.audio`)
    val flacAudio = dash.optJSONObject("flac")?.optJSONObject("audio")
    if (flacAudio != null) {
        val urls = extractRankedStreamUrls(flacAudio)
        if (urls.isNotEmpty()) {
            val bw = flacAudio.optLong("bandwidth")
            val id = flacAudio.optInt("id", 30251)
            val br = formatBitrate(bw)
            out +=
                BiliAudioOption(
                    id = id,
                    label = "Hi-Res 无损",
                    detail = listOf("FLAC", br).filter { it.isNotBlank() }.joinToString(" · "),
                    codecs = flacAudio.optString("codecs", "fLaC"),
                    bandwidth = bw,
                    url = urls.first(),
                    urls = urls,
                )
        }
    }

    // 2. Dolby Atmos / Digital Plus (`dash.dolby.audio`)
    val dolbyAudio =
        dash.optJSONObject("dolby")
            ?.rows("audio")
            ?.filter { extractRankedStreamUrls(it).isNotEmpty() }
            ?.maxByOrNull { it.optLong("bandwidth") }
    if (dolbyAudio != null) {
        val urls = extractRankedStreamUrls(dolbyAudio)
        val bw = dolbyAudio.optLong("bandwidth")
        val id = dolbyAudio.optInt("id", 30250)
        val codecs = dolbyAudio.optString("codecs", "ec-3")
        val br = formatBitrate(bw)
        out +=
            BiliAudioOption(
                id = id,
                label = "杜比全景声",
                detail =
                    listOf(
                            if ("ec-3" in codecs.lowercase(Locale.US)) "E-AC-3"
                            else codecs.uppercase(Locale.US),
                            br,
                        )
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                codecs = codecs,
                bandwidth = bw,
                url = urls.first(),
                urls = urls,
            )
    }

    // 3. Standard DASH AAC streams (30280 / 30232 / 30216)
    val aacRows = dash.rows("audio").filter { extractRankedStreamUrls(it).isNotEmpty() }
    val groupedAac =
        aacRows
            .groupBy { it.optInt("id", 30280) }
            .mapValues { (_, list) -> list.maxBy { it.optLong("bandwidth") } }
            .values
            .sortedWith(
                compareByDescending<JSONObject> { it.optInt("id") }
                    .thenByDescending { it.optLong("bandwidth") }
            )
    groupedAac.forEachIndexed { idx, a ->
        val urls = extractRankedStreamUrls(a)
        val id = a.optInt("id", 30280 - idx)
        val bw = a.optLong("bandwidth")
        val label =
            when (id) {
                30280 -> "高码率 AAC"
                30232 -> "标准 AAC"
                30216 -> "流畅 AAC"
                else -> if (idx == 0) "高码率 AAC" else "AAC"
            }
        val br = formatBitrate(bw)
        out +=
            BiliAudioOption(
                id = id,
                label = label,
                detail = listOf("AAC", br).filter { it.isNotBlank() }.joinToString(" · "),
                codecs = a.optString("codecs", "mp4a.40.2"),
                bandwidth = bw,
                url = urls.first(),
                urls = urls,
            )
    }

    return out.distinctBy { it.id }
}

/**
 * Maps PGC `clip_info_list` OP/ED markers to PureVideo's protocol-agnostic `Chapter(markerType)`
 * so the existing skip-intro / skip-credits spatial capsule activates automatically for bangumi!
 */
fun parsePgcClipChapters(videoInfo: JSONObject): List<Chapter> {
    val clips = videoInfo.rows("clip_info_list")
    if (clips.isEmpty()) return emptyList()
    val out = mutableListOf<Chapter>()
    for (clip in clips) {
        val type = clip.optString("clipType").uppercase(Locale.US)
        val startSec = clip.optLong("start", -1L)
        val endSec = clip.optLong("end", -1L)
        when (type) {
            "CLIP_TYPE_OP" -> {
                if (startSec >= 0L && endSec > startSec + 3L) {
                    out += Chapter("片头", startSec * 1000L, markerType = "IntroStart")
                    out += Chapter("正片", endSec * 1000L, markerType = "IntroEnd")
                }
            }
            "CLIP_TYPE_ED" -> {
                if (startSec > 0L) {
                    out += Chapter("片尾", startSec * 1000L, markerType = "CreditsStart")
                }
            }
        }
    }
    return out.sortedBy { it.at }
}

/**
 * Unwraps UGC (`data`), PGC v2 (`result.video_info`), PGC v1 (`result`), or already-unwrapped JSON
 * uniformly into the stream payload object containing `dash` / `durl` / `clip_info_list`.
 */
fun extractPlayUrlPayload(raw: JSONObject): JSONObject {
    raw.optJSONObject("result")?.let { result ->
        result.optJSONObject("video_info")?.let { return it }
        return result
    }
    raw.optJSONObject("video_info")?.let { return it }
    raw.optJSONObject("data")?.let { return it }
    return raw
}

/**
 * Extracts single or multi-segment `durl` (and PGC v2 `durls`) ranked candidate URL lists.
 */
fun parseDurlSegments(payload: JSONObject): Pair<List<List<String>>, Int> {
    val directDurl = payload.rows("durl")
    if (directDurl.isNotEmpty()) {
        val segs = directDurl.mapNotNull { seg -> extractRankedStreamUrls(seg).takeIf { it.isNotEmpty() } }
        if (segs.isNotEmpty()) return segs to payload.optInt("quality")
    }
    val durls = payload.rows("durls")
    if (durls.isNotEmpty()) {
        val bestGroup = durls.maxByOrNull { it.optInt("quality") } ?: durls.first()
        val segs =
            bestGroup.rows("durl").mapNotNull { seg ->
                extractRankedStreamUrls(seg).takeIf { it.isNotEmpty() }
            }
        if (segs.isNotEmpty()) return segs to bestGroup.optInt("quality", payload.optInt("quality"))
    }
    return emptyList<List<String>>() to 0
}

/**
 * Unified stream selector for UGC & PGC playurl payloads:
 * - Supports silent videos (`dash.audio` empty -> `audioUrl = ""` plays cleanly without throwing!)
 * - Supports multi-segment `durl` fallback (never drops `durl.size > 1`)
 * - Preserves ranked primary + backup CDN lists (`videoUrls`, `audioUrls`)
 * - Injects Frame-0 `VideoColorHint` for HDR10 (`125`) and Dolby Vision (`126`)
 * - Extracts PGC OP/ED `clip_info_list` chapters & preview flag
 */
fun selectBiliStreams(
    d: JSONObject,
    m: JSONObject = JSONObject(),
    preferredQn: Int = 0,
    preferredAudioId: Int = 0,
): BiliStreamSelection {
    val dPayload = extractPlayUrlPayload(d)
    val mPayload = extractPlayUrlPayload(m)

    val dash = dPayload.child("dash")
    val videoOptions = parseBiliVideoOptions(dash)
    val audioOptions = parseBiliAudioOptions(dash)
    val chapters = parsePgcClipChapters(dPayload)
    val isPreview =
        dPayload.optInt("is_preview", 0) == 1 ||
            d.optInt("is_preview", 0) == 1 ||
            d.optJSONObject("result")?.optInt("is_preview", 0) == 1
    val previewNotice =
        if (isPreview) "当前为试看片段（需大会员/充电解锁完整版）" else ""

    val (mSegments, mQn) = parseDurlSegments(mPayload)
    val (dSegments, dQn) = parseDurlSegments(dPayload)

    val chosenVideo =
        if (videoOptions.isEmpty()) null
        else if (preferredQn > 0) {
            videoOptions.firstOrNull { it.qn == preferredQn }
                ?: videoOptions.firstOrNull { it.qn <= preferredQn }
                ?: videoOptions.first()
        } else {
            videoOptions.first()
        }

    val chosenAudio =
        if (audioOptions.isEmpty()) null
        else if (preferredAudioId > 0) {
            audioOptions.firstOrNull { it.id == preferredAudioId } ?: audioOptions.first()
        } else {
            audioOptions.first()
        }

    // Explicit higher-or-equal-quality MP4 argument `m` (backward compatible with CoreTest.tracks)
    if (
        mSegments.isNotEmpty() &&
            (chosenVideo == null || (preferredQn == 0 && mQn >= chosenVideo.qn))
    ) {
        return buildDurlSelection(
            segments = mSegments,
            qn = mQn,
            existingVideoOptions = videoOptions,
            audioOptions = audioOptions,
            chapters = chapters,
            isPreview = isPreview,
            previewNotice = previewNotice,
        )
    }

    // Primary DASH path: allow silent videos (`chosenAudio == null`) cleanly!
    if (chosenVideo != null) {
        return BiliStreamSelection(
            videoUrl = chosenVideo.url,
            audioUrl = chosenAudio?.url.orEmpty(),
            selectedQn = chosenVideo.qn,
            selectedAudioId = chosenAudio?.id ?: 0,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            videoUrls = chosenVideo.urls,
            audioUrls = chosenAudio?.urls.orEmpty(),
            colorHint = biliColorHintForOption(chosenVideo),
            chapters = chapters,
            isPreview = isPreview,
            previewNotice = previewNotice,
        )
    }

    // Fallback to durl present inside `dPayload` (or `mPayload` if any)
    val fallbackSegments = dSegments.ifEmpty { mSegments }
    val fallbackQn = if (dSegments.isNotEmpty()) dQn else mQn
    if (fallbackSegments.isNotEmpty()) {
        return buildDurlSelection(
            segments = fallbackSegments,
            qn = fallbackQn,
            existingVideoOptions = videoOptions,
            audioOptions = audioOptions,
            chapters = chapters,
            isPreview = isPreview,
            previewNotice = previewNotice,
        )
    }

    throw Failure("当前账号没有可用的音视频轨（视频可能暂未转码或无权播放）")
}

private fun buildDurlSelection(
    segments: List<List<String>>,
    qn: Int,
    existingVideoOptions: List<BiliVideoOption>,
    audioOptions: List<BiliAudioOption>,
    chapters: List<Chapter>,
    isPreview: Boolean,
    previewNotice: String,
): BiliStreamSelection {
    val firstSegUrls = segments.first()
    val (lbl, shortLbl) = biliQualityLabels(qn)
    val fallbackOpt =
        BiliVideoOption(
            qn = qn,
            label = lbl,
            shortLabel = shortLbl,
            width = 0,
            height = 0,
            fps = "",
            codecs = "avc1",
            codecLabel = if (segments.size > 1) "MP4 (${segments.size}段)" else "MP4",
            bandwidth = 0L,
            url = firstSegUrls.first(),
            urls = firstSegUrls,
        )
    val mergedOptions =
        when {
            existingVideoOptions.isEmpty() -> listOf(fallbackOpt)
            existingVideoOptions.any { it.qn == qn } -> existingVideoOptions
            else -> (existingVideoOptions + fallbackOpt).sortedByDescending { it.qn }
        }
    return BiliStreamSelection(
        videoUrl = firstSegUrls.first(),
        audioUrl = "",
        selectedQn = qn,
        selectedAudioId = 0,
        videoOptions = mergedOptions,
        audioOptions = audioOptions,
        videoUrls = firstSegUrls,
        audioUrls = emptyList(),
        videoSegments = if (segments.size > 1) segments else emptyList(),
        colorHint = biliColorHintForOption(fallbackOpt),
        chapters = chapters,
        isPreview = isPreview,
        previewNotice = previewNotice,
    )
}

/**
 * Orchestrates UGC + PGC playback URL resolution:
 * - Routes `ss:` / `ep:` / `bili_pgc_*` and `redirect_url` PGC videos seamlessly to [BiliPgc]
 * - Uses single DASH request by default (`fnval=4048`), only falling back to `fnval=1` MP4 when DASH is empty
 * - Sends `try_look=1` for guest / non-VIP accounts
 * - Preserves translated business error codes instead of swallowing failures
 */
class BiliPlayUrl(
    private val client: BiliClient,
    private val pgc: BiliPgc,
    private val live: BiliLive = BiliLive(client),
) {
    fun play(
        e: Entry,
        preferredQn: Int = 0,
        preferredAudioId: Int = 0,
    ): PlaybackTarget {
        if (
            e.id.startsWith("live:") ||
                e.itemType == "bili_live" ||
                e.liveRoomId > 0L
        ) {
            return live.playLive(e, preferredQn)
        }
        if (
            e.id.startsWith("ss:") ||
                e.id.startsWith("ep:") ||
                e.itemType == "bili_pgc_ep" ||
                e.itemType == "bili_pgc_season"
        ) {
            return pgc.playPgc(e, preferredQn, preferredAudioId)
        }

        val isAv = e.id.startsWith("av", ignoreCase = true)
        var viewJson: JSONObject? = null
        var resolved = e

        if (isAv || e.version.isBlank() || e.aid.isBlank() || e.name.isBlank()) {
            val viewParams =
                if (isAv) mapOf("aid" to e.id.drop(2)) else mapOf("bvid" to e.id)
            viewJson = client.apiData("web-interface/view", viewParams)
            val redirectEpId = extractRedirectEpId(viewJson.optString("redirect_url"))
            if (redirectEpId != null) {
                return pgc.playPgc(
                    Entry(
                        id = "ep:$redirectEpId",
                        name = e.name.ifBlank { stripHtmlTags(viewJson.optString("title")) },
                        art = e.art.ifBlank { normalizeBiliPic(viewJson.optString("pic")) },
                        version = e.version.ifBlank { viewJson.optString("cid") },
                        aid = e.aid.ifBlank { viewJson.optString("aid") },
                        progress = e.progress,
                        duration = e.duration.takeIf { it > 0L } ?: (viewJson.optLong("duration") * 1000L),
                        itemType = "bili_pgc_ep",
                    ),
                    preferredQn = preferredQn,
                    preferredAudioId = preferredAudioId,
                )
            }
            resolved =
                e.copy(
                    id = viewJson.optString("bvid").ifBlank { e.id },
                    name = e.name.ifBlank { stripHtmlTags(viewJson.optString("title")) },
                    art = e.art.ifBlank { normalizeBiliPic(viewJson.optString("pic")) },
                    version = e.version.ifBlank { viewJson.optString("cid") },
                    aid = e.aid.ifBlank { viewJson.optString("aid") },
                    duration = e.duration.takeIf { it > 0L } ?: (viewJson.optLong("duration") * 1000L),
                )
        }

        val ref = BILI_HOME + "video/" + resolved.id
        val baseParams =
            buildMap<String, Any> {
                put("bvid", resolved.id)
                put("cid", resolved.version)
                put("qn", 127)
                put("fourk", 1)
                put("fnver", 0)
                put("fnval", 4048)
                if (!client.isVip) put("try_look", 1)
            }

        val dashData =
            try {
                client.apiData("player/wbi/playurl", baseParams, ref)
            } catch (ex: BiliApiException) {
                // If caller had cached cid/aid without calling view, check if this BV redirects to PGC
                if (viewJson == null && ex.code in setOf(-404, -10403, -403)) {
                    val probeView =
                        runCatching { client.apiData("web-interface/view", mapOf("bvid" to resolved.id)) }
                            .getOrNull()
                    val redirectEpId = probeView?.let { extractRedirectEpId(it.optString("redirect_url")) }
                    if (redirectEpId != null) {
                        return pgc.playPgc(
                            resolved.copy(id = "ep:$redirectEpId", itemType = "bili_pgc_ep"),
                            preferredQn = preferredQn,
                            preferredAudioId = preferredAudioId,
                        )
                    }
                    if (probeView?.optBoolean("is_upower_exclusive", false) == true) {
                        throw BiliApiException(
                            ex.code,
                            ex.rawMessage,
                            translateBiliError(ex.code, ex.rawMessage, client.isLoggedIn, isUpowerExclusive = true),
                        )
                    }
                }
                throw ex
            }

        val hasDashVideo = parseBiliVideoOptions(dashData.child("dash")).isNotEmpty()
        val hasDirectDurl = parseDurlSegments(dashData).first.isNotEmpty()

        // Only make a secondary durl request if DASH AND embedded durl are both empty
        val mp4Fallback =
            if (!hasDashVideo && !hasDirectDurl) {
                runCatching {
                    client.apiData(
                        "player/wbi/playurl",
                        mapOf(
                            "bvid" to resolved.id,
                            "cid" to resolved.version,
                            "qn" to 80,
                            "fnver" to 0,
                            "fnval" to 1,
                            "platform" to "html5",
                            "high_quality" to 1,
                        ),
                        ref,
                    )
                }.getOrDefault(JSONObject())
            } else {
                JSONObject()
            }

        val isUpower = viewJson?.optBoolean("is_upower_exclusive", false) == true
        val sel =
            try {
                selectBiliStreams(
                    d = dashData,
                    m = mp4Fallback,
                    preferredQn = preferredQn,
                    preferredAudioId = preferredAudioId,
                )
            } catch (ex: Failure) {
                if (isUpower) {
                    throw BiliApiException(
                        -403,
                        "upower_exclusive",
                        translateBiliError(-403, "", client.isLoggedIn, isUpowerExclusive = true),
                    )
                }
                throw ex
            }

        val effectivePreview = sel.isPreview || isUpower
        val effectiveNotice =
            when {
                isUpower && sel.videoUrl.isNotBlank() -> "当前为充电专属试看片段"
                sel.previewNotice.isNotBlank() -> sel.previewNotice
                else -> ""
            }

        val externalSubs =
            fetchBiliSubtitles(
                client = client,
                aid = resolved.aid,
                bvid = resolved.id,
                cid = resolved.version,
                referer = ref,
            )

        val finalItem =
            resolved.copy(
                colorHint = sel.colorHint ?: resolved.colorHint,
                chapters = sel.chapters.ifEmpty { resolved.chapters },
            )
        val seekPreview =
            buildBiliVideoshotSpec(
                bvid = resolved.id,
                aid = resolved.aid.toLongOrNull() ?: 0L,
                cid = resolved.version.toLongOrNull() ?: 0L,
            )
        return PlaybackTarget(
            source = client.source,
            item = finalItem,
            url = sel.videoUrl,
            headers = BILI_BROWSER_HEADERS + mapOf("Referer" to ref, "Origin" to BILI_ORIGIN),
            audio = sel.audioUrl,
            videoOptions = sel.videoOptions,
            audioOptions = sel.audioOptions,
            selectedVideoQn = sel.selectedQn,
            selectedAudioId = sel.selectedAudioId,
            externalSubs = externalSubs,
            videoUrls = sel.videoUrls,
            audioUrls = sel.audioUrls,
            videoSegments = sel.videoSegments,
            chunkedRange = true,
            isPreview = effectivePreview,
            previewNotice = effectiveNotice,
            seekPreview = seekPreview,
        )
    }
}

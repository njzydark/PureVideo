package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.child
import dev.njzy.purevideo.core.source.rows
import dev.njzy.purevideo.core.source.safe
import java.net.URLDecoder
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

data class Dan(val at: Long, val mode: Int, val size: Int, val color: Int, val text: String)

data class DanmakuStreamWindow(
    val items: List<Dan>,
    val activeIndex: Int,
)

data class CommentSegment(
    val text: String,
    val timestampMs: Long? = null,
)

private val COMMENT_TIMESTAMP_REGEX =
    Regex("""(?<![0-9A-Za-z])(?:(\d{1,2})[:：])?(\d{1,2})[:：](\d{2})(?![0-9A-Za-z])""")

private val HTML_TAG_REGEX = Regex("<[^>]*>")
private val BV_EXACT_REGEX = Regex("^BV[a-zA-Z0-9]{10}$")
private val AV_EXACT_REGEX = Regex("^(?i)av(\\d+)$")
private val EP_EXACT_REGEX = Regex("^(?i)ep:?(\\d+)$")
private val SS_EXACT_REGEX = Regex("^(?i)ss:?(\\d+)$")
private val BANGUMI_EP_PATH_REGEX = Regex("/bangumi/play/ep(\\d+)")
private val BANGUMI_SS_PATH_REGEX = Regex("/bangumi/play/ss(\\d+)")

/**
 * Fault-tolerant Bilibili DmSegMobileReply protobuf parser:
 * Safely returns an empty list on empty payload, JSON/HTML risk-control responses,
 * truncated frames, or unknown wire types instead of throwing.
 */
fun parseDanmakuProtobuf(bytes: ByteArray): List<Dan> {
    if (bytes.isEmpty()) return emptyList()
    // Guard against JSON (`{"code":-352...}`) or HTML WAF error pages masquerading as seg.so
    val first = bytes[0].toInt() and 0xFF
    if (first == '{'.code || first == '['.code || first == '<'.code) {
        return emptyList()
    }
    return runCatching {
        var p = 0
        fun number(end: Int): Long {
            var n = 0L
            for (i in 0..63 step 7) {
                if (p >= end) error("eof")
                val b = bytes[p++].toInt()
                n = n or ((b.toLong() and 127L) shl i)
                if (b >= 0) return n
            }
            error("varint")
        }

        fun fields(end: Int, visit: (Int, Long, Int, Int) -> Unit) {
            while (p < end) {
                val tag = number(end).toInt()
                val wire = tag and 7
                val value = if (wire == 0) number(end) else 0L
                val len =
                    when (wire) {
                        0 -> 0
                        1 -> 8
                        2 -> number(end).toInt()
                        5 -> 4
                        else -> error("wire")
                    }
                if (len < 0 || len > end - p) error("bounds")
                val stop = p + len
                visit(tag ushr 3, value, p, stop)
                p = stop
            }
        }

        val out = mutableListOf<Dan>()
        fields(bytes.size) { f, _, _, end ->
            if (f == 1) {
                var at = 0L
                var mode = 1
                var size = 25
                var color = 0xffffff
                var text = ""
                fields(end) { k, v, start, last ->
                    when (k) {
                        2 -> at = v
                        3 -> mode = v.toInt()
                        4 -> size = v.toInt()
                        5 -> color = v.toInt()
                        7 -> text = String(bytes, start, last - start, Charsets.UTF_8)
                    }
                }
                if (mode in 1..5 && text.isNotBlank() && at >= 0L) {
                    out += Dan(at, mode, size, color, text.take(150))
                }
            }
        }
        out.sortedBy { it.at }
    }.getOrDefault(emptyList())
}

fun computeDanmakuStreamWindow(
    danmaku: List<Dan>,
    currentTimeMs: Long,
    lookBehindMs: Long = 180_000L,
    lookAheadMs: Long = 2_000L,
    maxItems: Int = 180,
): DanmakuStreamWindow {
    if (danmaku.isEmpty()) return DanmakuStreamWindow(emptyList(), -1)
    val cutoffHi = currentTimeMs + lookAheadMs.coerceAtLeast(0L)
    val cutoffLo = (currentTimeMs - lookBehindMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    var lo = 0
    var hi = danmaku.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (danmaku[mid].at <= cutoffHi) lo = mid + 1 else hi = mid
    }
    val endExclusive = lo
    if (endExclusive == 0) {
        val preview = danmaku.take(minOf(maxItems, 24))
        return DanmakuStreamWindow(preview, -1)
    }

    lo = 0
    hi = endExclusive
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (danmaku[mid].at < cutoffLo) lo = mid + 1 else hi = mid
    }
    val startInclusive = maxOf(lo, (endExclusive - maxItems).coerceAtLeast(0))
    val slice = danmaku.subList(startInclusive, endExclusive)
    val activeIdx = slice.indexOfLast { it.at <= currentTimeMs }
    return DanmakuStreamWindow(slice, activeIdx)
}

fun parseCommentTimestamps(text: String, maxDurationMs: Long = 0L): List<CommentSegment> {
    if (text.isEmpty()) return emptyList()
    val out = mutableListOf<CommentSegment>()
    var cursor = 0
    for (match in COMMENT_TIMESTAMP_REGEX.findAll(text)) {
        val hStr = match.groupValues[1]
        val mStr = match.groupValues[2]
        val sStr = match.groupValues[3]
        val hours = if (hStr.isNotEmpty()) hStr.toLongOrNull() ?: continue else 0L
        val mins = mStr.toLongOrNull() ?: continue
        val secs = sStr.toLongOrNull() ?: continue
        val valid =
            if (hStr.isNotEmpty()) mins in 0..59 && secs in 0..59 && hours in 0..23
            else secs in 0..59 && mins in 0..599
        if (!valid) continue
        val ms = ((hours * 3600L) + (mins * 60L) + secs) * 1000L
        if (maxDurationMs > 0L && ms > maxDurationMs) continue

        if (match.range.first > cursor) {
            out += CommentSegment(text.substring(cursor, match.range.first), null)
        }
        out += CommentSegment(match.value, ms)
        cursor = match.range.last + 1
    }
    if (cursor < text.length) {
        out += CommentSegment(text.substring(cursor), null)
    }
    return out
}

fun parseBiliDurationText(text: String): Long {
    val parts = text.trim().split(':').mapNotNull { it.trim().toLongOrNull() }
    val secs =
        when (parts.size) {
            2 -> parts[0] * 60L + parts[1]
            3 -> parts[0] * 3600L + parts[1] * 60L + parts[2]
            else -> 0L
        }
    return secs.coerceAtLeast(0L) * 1000L
}

fun normalizeBiliPic(raw: String): String {
    val https = raw.trim().replaceFirst("http://", "https://")
    return if (https.startsWith("//")) "https:$https" else https
}

fun formatBiliViewsCount(v: Long): String =
    when {
        v >= 100_000_000L -> String.format(Locale.US, "%.1f亿播放", v / 100_000_000.0)
        v >= 10_000L -> String.format(Locale.US, "%.1f万播放", v / 10_000.0)
        v > 0L -> "${v}播放"
        else -> ""
    }

fun formatBiliWatchCount(v: Long): String =
    when {
        v >= 100_000_000L -> String.format(Locale.US, "%.1f亿观看", v / 100_000_000.0)
        v >= 10_000L -> String.format(Locale.US, "%.1f万观看", v / 10_000.0)
        v > 0L -> "${v}观看"
        else -> ""
    }

fun formatBiliDanmakuCount(v: Long): String =
    when {
        v >= 100_000_000L -> String.format(Locale.US, "%.1f亿弹幕", v / 100_000_000.0)
        v >= 10_000L -> String.format(Locale.US, "%.1f万弹幕", v / 10_000.0)
        v > 0L -> "${v}弹幕"
        else -> ""
    }

fun formatBiliWatchText(raw: String): String {
    val clean = raw.trim()
    if (clean.isBlank()) return ""
    clean.toLongOrNull()?.let { return formatBiliWatchCount(it) }
    val stripped = clean.removeSuffix("播放").removeSuffix("观看")
    return "${stripped}观看"
}

fun formatBiliDanmakuText(raw: String): String {
    val clean = raw.trim()
    if (clean.isBlank()) return ""
    clean.toLongOrNull()?.let { return formatBiliDanmakuCount(it) }
    return if (clean.endsWith("弹幕")) clean else "${clean}弹幕"
}

fun formatBiliPlayText(raw: String): String {
    val clean = raw.trim()
    if (clean.isBlank()) return ""
    clean.toLongOrNull()?.let { return formatBiliViewsCount(it) }
    return if (clean.endsWith("播放")) clean else "${clean}播放"
}

fun formatBiliShortClock(ms: Long): String {
    val s = ms.coerceAtLeast(0L) / 1000L
    return if (s < 3600L) String.format(Locale.US, "%02d:%02d", s / 60L, s % 60L)
    else String.format(Locale.US, "%d:%02d:%02d", s / 3600L, (s / 60L) % 60L, s % 60L)
}

fun stripHtmlTags(raw: String): String = raw.replace(HTML_TAG_REGEX, "").trim()

/**
 * Parses a card from recommend / popular / region / search feeds, admitting BOTH UGC (`BV...`)
 * and PGC (`ogv` / `bangumi` / `/bangumi/play/ep|ss`) items instead of silently dropping PGC.
 */
fun parseBiliFeedCard(j: JSONObject): Entry? {
    val gotoType = j.optString("goto", "").lowercase(Locale.US)
    val uri = j.optString("uri")
    val bvid = j.optString("bvid")

    // Check explicit PGC / OGV card first
    if (gotoType in setOf("ogv", "bangumi", "pgc") || (!bvid.startsWith("BV") && "/bangumi/play/" in uri)) {
        val epMatch = BANGUMI_EP_PATH_REGEX.find(uri)?.groupValues?.getOrNull(1)
        val ssMatch = BANGUMI_SS_PATH_REGEX.find(uri)?.groupValues?.getOrNull(1)
        val ogvInfo = j.optJSONObject("ogv_info")
        val seasonId =
            ssMatch
                ?: ogvInfo?.optString("season_id")?.takeIf { it.isNotBlank() && it != "0" }
                ?: j.optString("season_id").takeIf { it.isNotBlank() && it != "0" }
                ?: j.optString("param").takeIf { gotoType == "ogv" && it.all(Char::isDigit) && it.isNotBlank() }
        val entryId =
            when {
                !epMatch.isNullOrBlank() -> "ep:$epMatch"
                !seasonId.isNullOrBlank() -> "ss:$seasonId"
                else -> return null
            }
        val itemType = if (entryId.startsWith("ep:")) "bili_pgc_ep" else "bili_pgc_season"
        val pic = normalizeBiliPic(j.optString("pic").ifEmpty { j.optString("cover") })
        val badge = j.child("rcmd_reason").optString("content").ifBlank { j.optString("badge") }
        val stat = j.child("stat")
        val views = stat.optLong("view").takeIf { it > 0L } ?: j.optLong("play")
        val dm = stat.optLong("danmaku").takeIf { it > 0L } ?: j.optLong("danmaku")
        val note = listOf(badge, formatBiliViewsCount(views)).filter { it.isNotBlank() }.joinToString(" · ")
        return Entry(
            id = entryId,
            name = stripHtmlTags(j.optString("title")),
            art = pic,
            note = note,
            seriesId = seasonId.orEmpty(),
            itemType = itemType,
            viewText = formatBiliWatchCount(views),
            danmakuText = formatBiliDanmakuCount(dm),
            badge = badge.ifBlank { "番剧" },
        )
    }

    if (!bvid.startsWith("BV")) return null
    val pic = normalizeBiliPic(j.optString("pic").ifEmpty { j.optString("cover") })
    val owner = j.child("owner")
    val who =
        owner.optString("name").ifBlank {
            j.child("author").optString("name").ifBlank { j.optString("author") }
        }
    val face =
        normalizeBiliPic(
            owner.optString("face").ifBlank { j.optString("upic") }
        )
    val mid =
        owner.optLong("mid", 0L).takeIf { it > 0L }?.toString()
            ?: j.optLong("mid", 0L).takeIf { it > 0L }?.toString()
            ?: owner.optString("mid")
    val stat = j.child("stat")
    val views = stat.optLong("view").takeIf { it > 0L } ?: j.optLong("play")
    val danmakuCount =
        stat.optLong("danmaku").takeIf { it > 0L }
            ?: j.optLong("video_review").takeIf { it > 0L }
            ?: j.optLong("danmaku")
    val meta = listOf(who, formatBiliViewsCount(views)).filter { it.isNotBlank() }.joinToString(" · ")
    val durVal = j.opt("duration")
    val durationMs =
        when (durVal) {
            is Number -> durVal.toLong().coerceAtLeast(0L) * 1000L
            is String -> parseBiliDurationText(durVal)
            else -> 0L
        }
    return Entry(
        id = bvid,
        name = stripHtmlTags(j.optString("title")),
        art = pic,
        note = meta,
        aid = j.optString("aid", j.optString("id")),
        duration = durationMs,
        authorName = who,
        authorAvatar = face,
        authorMid = mid,
        viewText = formatBiliWatchCount(views),
        danmakuText = formatBiliDanmakuCount(danmakuCount),
        badge = j.child("rcmd_reason").optString("content").takeIf { it.length <= 8 }.orEmpty(),
    )
}

/**
 * Parses Bilibili dynamic feed (`polymer/web-dynamic/v1/feed/all`), supporting BOTH UGC `major.archive`
 * and PGC `major.pgc` updates.
 */
fun parseBiliDynamicFeed(data: JSONObject): Pair<List<Entry>, String> {
    val items = data.rows("items")
    val entries =
        items.mapNotNull { item ->
            val mods = item.child("modules")
            val author = mods.child("module_author")
            val major = mods.child("module_dynamic").child("major")
            val who = author.optString("name")
            val face = normalizeBiliPic(author.optString("face"))
            val mid = author.optLong("mid", 0L).takeIf { it > 0L }?.toString() ?: author.optString("mid")
            val pub = author.optString("pub_time")

            val archive = major.optJSONObject("archive")
            if (archive != null && archive.optString("bvid").startsWith("BV")) {
                val bvid = archive.optString("bvid")
                val st = archive.child("stat")
                val playRaw = st.optString("play")
                val dmRaw = st.optString("danmaku")
                val play = formatBiliPlayText(playRaw)
                val rightMeta = listOf(play, pub).filter { it.isNotBlank() }.joinToString(" · ")
                val note = listOf(who, rightMeta).filter { it.isNotBlank() }.joinToString(" · ")
                return@mapNotNull Entry(
                    id = bvid,
                    name = stripHtmlTags(archive.optString("title")),
                    art = normalizeBiliPic(archive.optString("cover")),
                    note = note,
                    aid = archive.optString("aid"),
                    duration = parseBiliDurationText(archive.optString("duration_text")),
                    authorName = who,
                    authorAvatar = face,
                    authorMid = mid,
                    viewText = formatBiliWatchText(playRaw),
                    danmakuText = formatBiliDanmakuText(dmRaw),
                    subtitle = pub,
                )
            }

            val pgc = major.optJSONObject("pgc")
            if (pgc != null) {
                val epid = pgc.optLong("epid", 0L).takeIf { it > 0L }?.toString().orEmpty()
                val jumpUrl = pgc.optString("jump_url")
                val resolvedEpId =
                    epid.ifBlank { BANGUMI_EP_PATH_REGEX.find(jumpUrl)?.groupValues?.getOrNull(1).orEmpty() }
                if (resolvedEpId.isNotBlank()) {
                    val seasonId = pgc.optLong("season_id", 0L).takeIf { it > 0L }?.toString().orEmpty()
                    val st = pgc.child("stat")
                    val playRaw = st.optString("play")
                    val dmRaw = st.optString("danmaku")
                    val play = formatBiliPlayText(playRaw)
                    val badge = pgc.child("badge").optString("text")
                    val rightMeta = listOf(badge, play, pub).filter { it.isNotBlank() }.joinToString(" · ")
                    val note = listOf(who, rightMeta).filter { it.isNotBlank() }.joinToString(" · ")
                    return@mapNotNull Entry(
                        id = "ep:$resolvedEpId",
                        name = stripHtmlTags(pgc.optString("title")),
                        art = normalizeBiliPic(pgc.optString("cover")),
                        note = note,
                        seriesId = seasonId,
                        itemType = "bili_pgc_ep",
                        authorName = who,
                        authorAvatar = face,
                        authorMid = mid,
                        viewText = formatBiliWatchText(playRaw),
                        danmakuText = formatBiliDanmakuText(dmRaw),
                        badge = badge.ifBlank { "番剧" },
                        subtitle = pub,
                    )
                }
            }
            null
        }
    val hasMore = data.optBoolean("has_more", false)
    val nextOffset = if (hasMore) data.optString("offset") else ""
    return entries to nextOffset
}

/**
 * Parses Bilibili cloud history (`web-interface/history/cursor`), supporting BOTH UGC `archive`
 * and PGC `pgc` entries with accurate resume progress.
 */
fun parseBiliHistoryFeed(data: JSONObject): Pair<List<Entry>, String> {
    val list = data.rows("list")
    val entries =
        list.mapNotNull { item ->
            val hist = item.child("history")
            val business = hist.optString("business", "archive")
            val bvid = hist.optString("bvid")
            val epid = hist.optLong("epid", 0L)
            val durSec = item.optLong("duration").coerceAtLeast(0L)
            val rawProg = item.optLong("progress", 0L)
            val finished = rawProg < 0L
            val progMs = if (rawProg > 0L) rawProg * 1000L else 0L
            val durMs = durSec * 1000L
            val resumeLabel =
                when {
                    finished -> "已看完"
                    progMs > 0L -> "续播 ${formatBiliShortClock(progMs)}"
                    else -> ""
                }

            if (business == "pgc" || (!bvid.startsWith("BV") && epid > 0L)) {
                if (epid <= 0L) return@mapNotNull null
                val seasonId = hist.optString("oid").takeIf { it != "0" }.orEmpty()
                val showTitle = item.optString("show_title").trim()
                val baseTitle = stripHtmlTags(item.optString("title"))
                val fullTitle =
                    if (showTitle.isNotBlank() && showTitle !in baseTitle) "$baseTitle · $showTitle"
                    else baseTitle
                val badge = item.optString("badge").ifBlank { item.optString("tag_name") }
                val note = listOf(badge, resumeLabel).filter { it.isNotBlank() }.joinToString(" · ")
                return@mapNotNull Entry(
                    id = "ep:$epid",
                    name = fullTitle,
                    art = normalizeBiliPic(item.optString("cover")),
                    note = note,
                    version = hist.optString("cid").takeIf { it != "0" }.orEmpty(),
                    progress = progMs,
                    duration = durMs,
                    seriesId = seasonId,
                    subtitle = resumeLabel,
                    itemType = "bili_pgc_ep",
                )
            }

            if (!bvid.startsWith("BV")) return@mapNotNull null
            val who = item.optString("author_name")
            val face = normalizeBiliPic(item.optString("author_face"))
            val mid = item.optLong("author_mid", 0L).takeIf { it > 0L }?.toString().orEmpty()
            val note = listOf(who, resumeLabel).filter { it.isNotBlank() }.joinToString(" · ")
            Entry(
                id = bvid,
                name = stripHtmlTags(item.optString("title")),
                art = normalizeBiliPic(item.optString("cover")),
                note = note,
                version = hist.optString("cid").takeIf { it != "0" }.orEmpty(),
                progress = progMs,
                duration = durMs,
                aid = hist.optString("oid").takeIf { it != "0" }.orEmpty(),
                subtitle = resumeLabel,
                authorName = who,
                authorAvatar = face,
                authorMid = mid,
            )
        }
    val cur = data.child("cursor")
    val max = cur.optLong("max", 0L)
    val viewAt = cur.optLong("view_at", 0L)
    val business = cur.optString("business", "archive").ifBlank { "archive" }
    val nextCursor = if (entries.isNotEmpty() && max > 0L) "$max|$viewAt|$business" else ""
    return entries to nextCursor
}

fun parseBiliFavFolders(data: JSONObject): List<NavigationNode> {
    val folders =
        data.rows("list").mapNotNull { f ->
            val id = f.optLong("id", 0L)
            val title = f.optString("title").trim()
            if (id <= 0L || title.isBlank()) null
            else {
                val count = f.optInt("media_count", 0)
                val label = if (count > 0) "$title ($count)" else title
                NavigationNode("fav:$id", label, type = if (count > 0) "nonempty" else "empty")
            }
        }
    return listOf(NavigationNode("toview", "稍后再看")) + folders
}

/**
 * Parses Bilibili favorite folder resources (`v3/fav/resource/list`), supporting BOTH UGC videos
 * and OGV/PGC bangumi/movie entries (`type == 24` or `ogv.season_id` or `/bangumi/play/` link).
 */
fun parseBiliFavResources(data: JSONObject): Pair<List<Entry>, Boolean> {
    val entries =
        data.rows("medias").mapNotNull { m ->
            val attr = m.optInt("attr", 0)
            val title = m.optString("title")
            if (attr == 9 || title == "已失效视频") return@mapNotNull null

            val bvid = m.optString("bvid")
            val upper = m.child("upper")
            val who = upper.optString("name")
            val face = normalizeBiliPic(upper.optString("face"))
            val mid = upper.optLong("mid", 0L).takeIf { it > 0L }?.toString().orEmpty()
            val cnt = m.child("cnt_info")
            val playCount = cnt.optLong("play", 0L)
            val dmCount = cnt.optLong("danmaku", 0L)
            val play = formatBiliViewsCount(playCount)
            val note = listOf(who, play).filter { it.isNotBlank() }.joinToString(" · ")

            if (bvid.startsWith("BV")) {
                return@mapNotNull Entry(
                    id = bvid,
                    name = stripHtmlTags(title),
                    art = normalizeBiliPic(m.optString("cover")),
                    note = note,
                    aid = m.optString("id"),
                    duration = m.optLong("duration", 0L) * 1000L,
                    authorName = who,
                    authorAvatar = face,
                    authorMid = mid,
                    viewText = formatBiliWatchCount(playCount),
                    danmakuText = formatBiliDanmakuCount(dmCount),
                )
            }

            // OGV / PGC favorite entry
            val ogv = m.optJSONObject("ogv")
            val link = m.optString("link")
            val ogvSeasonId =
                ogv?.optLong("season_id", 0L)?.takeIf { it > 0L }?.toString()
                    ?: BANGUMI_SS_PATH_REGEX.find(link)?.groupValues?.getOrNull(1)
            val ogvEpId = BANGUMI_EP_PATH_REGEX.find(link)?.groupValues?.getOrNull(1)
            val entryId =
                when {
                    !ogvEpId.isNullOrBlank() -> "ep:$ogvEpId"
                    !ogvSeasonId.isNullOrBlank() -> "ss:$ogvSeasonId"
                    m.optInt("type", 0) == 24 && m.optLong("id", 0L) > 0L -> "ep:${m.optLong("id")}"
                    else -> return@mapNotNull null
                }
            val itemType = if (entryId.startsWith("ep:")) "bili_pgc_ep" else "bili_pgc_season"
            Entry(
                id = entryId,
                name = stripHtmlTags(title),
                art = normalizeBiliPic(m.optString("cover")),
                note = note.ifBlank { ogv?.optString("type_name").orEmpty() },
                seriesId = ogvSeasonId.orEmpty(),
                duration = m.optLong("duration", 0L) * 1000L,
                itemType = itemType,
            )
        }
    return entries to data.optBoolean("has_more", false)
}

fun parseBiliToView(data: JSONObject): List<Entry> =
    data.rows("list").mapNotNull { item ->
        val bvid = item.optString("bvid")
        if (!bvid.startsWith("BV")) return@mapNotNull null
        val owner = item.child("owner")
        val who = owner.optString("name")
        val face = normalizeBiliPic(owner.optString("face"))
        val mid = owner.optLong("mid", 0L).takeIf { it > 0L }?.toString().orEmpty()
        val progSec = item.optLong("progress", 0L)
        val progMs = if (progSec > 0L) progSec * 1000L else 0L
        val st = item.child("stat")
        val views = st.optLong("view", 0L)
        val dm = st.optLong("danmaku", 0L)
        val play = formatBiliViewsCount(views)
        val right = if (progMs > 0L) "续播 ${formatBiliShortClock(progMs)}" else play
        val note = listOf(who, right).filter { it.isNotBlank() }.joinToString(" · ")
        Entry(
            id = bvid,
            name = stripHtmlTags(item.optString("title")),
            art = normalizeBiliPic(item.optString("pic")),
            note = note,
            version = item.optString("cid").takeIf { it != "0" }.orEmpty(),
            progress = progMs,
            duration = item.optLong("duration", 0L) * 1000L,
            aid = item.optString("aid"),
            authorName = who,
            authorAvatar = face,
            authorMid = mid,
            viewText = formatBiliWatchCount(views),
            danmakuText = formatBiliDanmakuCount(dm),
            subtitle = if (progMs > 0L) "续播 ${formatBiliShortClock(progMs)}" else "",
        )
    }

private fun formatReplyTime(ctimeSec: Long, timeDesc: String): String {
    if (timeDesc.isNotBlank()) return timeDesc.removeSuffix("发布")
    if (ctimeSec <= 0L) return ""
    val diff = (System.currentTimeMillis() / 1000L - ctimeSec).coerceAtLeast(0L)
    return when {
        diff < 60L -> "刚刚"
        diff < 3600L -> "${diff / 60L}分钟前"
        diff < 86400L -> "${diff / 3600L}小时前"
        diff < 30L * 86400L -> "${diff / 86400L}天前"
        else -> SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(ctimeSec * 1000L))
    }
}

fun parseBiliReply(j: JSONObject, pinned: Boolean = false): BiliReply? {
    val rpid = j.optLong("rpid", 0L)
    val content = j.child("content")
    val msg = content.optString("message").trim()
    if (rpid <= 0L || msg.isBlank()) return null
    val member = j.child("member")
    val rc = j.child("reply_control")
    val upAction = j.child("up_action")
    val previews =
        j.rows("replies").mapNotNull { sub -> parseBiliReply(sub, pinned = false) }.take(2)
    return BiliReply(
        rpid = rpid,
        uname = member.optString("uname").ifBlank { "B站用户" },
        avatar = normalizeBiliPic(member.optString("avatar")),
        timeDesc = formatReplyTime(j.optLong("ctime", 0L), rc.optString("time_desc")),
        location = rc.optString("location").removePrefix("IP属地："),
        likes = j.optInt("like", 0),
        message = msg,
        replyCount = j.optInt("rcount", 0).coerceAtLeast(j.optInt("count", 0)),
        pinned = pinned,
        upLiked = upAction.optBoolean("like", false),
        liked = j.optInt("action", 0) == 1,
        previewReplies = previews,
    )
}

fun parseBiliReplyPage(
    data: JSONObject,
    includePinned: Boolean = true,
): BiliReplyPage {
    val seen = HashSet<Long>()
    val list = mutableListOf<BiliReply>()
    fun addReply(obj: JSONObject?, pinned: Boolean) {
        if (obj == null) return
        val parsed = parseBiliReply(obj, pinned) ?: return
        if (seen.add(parsed.rpid)) list += parsed
    }

    if (includePinned) {
        data.rows("top_replies").forEach { addReply(it, pinned = true) }
        data.optJSONObject("top")?.optJSONObject("upper")?.let { addReply(it, pinned = true) }
    }
    data.rows("replies").forEach { addReply(it, pinned = false) }

    val cursor = data.child("cursor")
    val totalCount = cursor.optInt("all_count", list.size)
    val isEnd = cursor.optBoolean("is_end", list.isEmpty())
    val nextOffset = cursor.child("pagination_reply").optString("next_offset")
    return BiliReplyPage(
        totalCount = totalCount,
        replies = list,
        nextOffset = if (isEnd) "" else nextOffset,
        isEnd = isEnd || nextOffset.isBlank(),
    )
}

fun parseBiliSubReplies(data: JSONObject): Pair<List<BiliReply>, Boolean> {
    val list = data.rows("replies").mapNotNull { parseBiliReply(it, pinned = false) }
    val page = data.child("page")
    val num = page.optInt("num", 1)
    val size = page.optInt("size", 10).coerceAtLeast(1)
    val count = page.optInt("count", list.size)
    val hasMore = num * size < count && list.isNotEmpty()
    return list to hasMore
}

fun parseBiliRelated(arr: JSONArray): List<Entry> =
    (0 until arr.length()).mapNotNull { idx ->
        val j = arr.optJSONObject(idx) ?: return@mapNotNull null
        val bvid = j.optString("bvid")
        if (!bvid.startsWith("BV")) return@mapNotNull null
        val owner = j.child("owner")
        val who = owner.optString("name")
        val face = normalizeBiliPic(owner.optString("face"))
        val mid = owner.optLong("mid", 0L).takeIf { it > 0L }?.toString().orEmpty()
        val st = j.child("stat")
        val views = st.optLong("view")
        val dm = st.optLong("danmaku")
        val meta = listOf(who, formatBiliViewsCount(views)).filter { it.isNotBlank() }.joinToString(" · ")
        Entry(
            id = bvid,
            name = stripHtmlTags(j.optString("title")),
            art = normalizeBiliPic(j.optString("pic")),
            note = meta,
            version = j.optString("cid").takeIf { it != "0" }.orEmpty(),
            aid = j.optString("aid"),
            duration = j.optLong("duration", 0L) * 1000L,
            authorName = who,
            authorAvatar = face,
            authorMid = mid,
            viewText = formatBiliWatchCount(views),
            danmakuText = formatBiliDanmakuCount(dm),
        )
    }

/**
 * Pure JVM parser for `polymer/web-dynamic/v1/portal` (top followed UP avatar row on Dynamic tab).
 */
fun parseBiliDynamicPortal(data: JSONObject): List<BiliUpBrief> =
    data.rows("up_list").mapNotNull { u ->
        val mid = u.optLong("mid", 0L).takeIf { it > 0L }?.toString() ?: u.optString("mid")
        val uname = u.optString("uname").trim()
        if (mid.isBlank() || uname.isBlank()) return@mapNotNull null
        BiliUpBrief(
            mid = mid,
            name = uname,
            avatar = normalizeBiliPic(u.optString("face")),
            hasUpdate = u.optBoolean("has_update", false),
        )
    }

/**
 * Pure JVM parser for `pgc/season/index/condition` (sort orders + multi-dimensional filter metadata).
 */
fun parseBiliPgcIndexCondition(
    data: JSONObject,
    seasonType: Int = 0,
): BiliPgcIndexCondition {
    val orders =
        data.rows("order").mapNotNull { item ->
            val field = item.optString("field").trim()
            val name = item.optString("name").trim()
            if (field.isBlank() || name.isBlank()) null
            else BiliPgcIndexOrderOption(
                field = field,
                name = name,
                sort = item.optString("sort").trim().ifBlank { "0" },
            )
        }
    val filters =
        data.rows("filter").mapNotNull { group ->
            val field = group.optString("field").trim()
            val name = group.optString("name").trim()
            val values =
                group.rows("values").mapNotNull { v ->
                    val keyword = v.optString("keyword").trim()
                    val vName = v.optString("name").trim()
                    if (keyword.isBlank() || vName.isBlank()) null
                    else BiliPgcIndexFilterValue(keyword = keyword, name = vName)
                }
            if (field.isBlank() || name.isBlank() || values.isEmpty()) null
            else BiliPgcIndexFilterGroup(field = field, name = name, values = values)
        }
    return BiliPgcIndexCondition(
        seasonType = seasonType,
        orders = orders,
        filters = filters,
    )
}

/**
 * Resolves the canonical default `order` field for a PGC index `season_type`:
 * prefers the first official order returned by `pgc/season/index/condition`, falling back to
 * `"3"` (追番人数) for Bangumi(1)/Guochuang(4) and `"2"` (播放数量) for Movie(2)/Doc(3)/TV(5).
 */
fun resolveDefaultPgcIndexOrder(
    seasonType: Int,
    condition: BiliPgcIndexCondition? = null,
): String =
    condition?.orders?.firstOrNull()?.field?.takeIf { it.isNotBlank() }
        ?: if (seasonType in setOf(1, 4)) "3" else "2"

private fun isPgcIndexDefaultFilterValue(keyword: String?): Boolean =
    keyword.isNullOrBlank() || keyword.trim() == "-1"

/**
 * Canonicalizes & encodes [BiliPgcIndexSelection] into `Frame.filterId` so `Library.selectFilter`,
 * `refresh()`, and `load(more = true)` pagination keep multi-dimensional filters seamlessly intact.
 * Returns `""` when every order & filter matches the default state.
 */
fun encodePgcIndexFilterId(
    selection: BiliPgcIndexSelection,
    seasonType: Int,
    condition: BiliPgcIndexCondition? = null,
): String {
    val defaultOrder = resolveDefaultPgcIndexOrder(seasonType, condition)
    val allowedOrders = condition?.orders?.map { it.field }?.toSet().orEmpty()
    val rawOrder = selection.order.trim()
    val effectiveOrder =
        when {
            rawOrder.isBlank() -> defaultOrder
            allowedOrders.isNotEmpty() && rawOrder !in allowedOrders -> defaultOrder
            else -> rawOrder
        }
    val allowedFields = condition?.filters?.map { it.field }?.toSet().orEmpty()
    val cleanFilters =
        selection.filters
            .entries
            .mapNotNull { (rawKey, rawVal) ->
                val k = rawKey.trim()
                val v = rawVal.trim()
                if (k.isBlank() || k == "order" || isPgcIndexDefaultFilterValue(v)) return@mapNotNull null
                if (allowedFields.isNotEmpty() && k !in allowedFields) return@mapNotNull null
                k to v
            }
            .sortedBy { it.first }

    if (effectiveOrder == defaultOrder && cleanFilters.isEmpty()) return ""
    val parts = ArrayList<String>(cleanFilters.size + 1)
    if (effectiveOrder != defaultOrder) {
        parts += "order=${URLEncoder.encode(effectiveOrder, "UTF-8")}"
    }
    cleanFilters.forEach { (k, v) ->
        parts += "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
    }
    return parts.joinToString("&")
}

/** Decodes `Frame.filterId` back into a sanitized [BiliPgcIndexSelection]. */
fun decodePgcIndexFilterId(
    filterId: String,
    seasonType: Int,
    condition: BiliPgcIndexCondition? = null,
): BiliPgcIndexSelection {
    val defaultOrder = resolveDefaultPgcIndexOrder(seasonType, condition)
    if (filterId.isBlank()) {
        return BiliPgcIndexSelection(order = defaultOrder, filters = emptyMap())
    }
    val allowedOrders = condition?.orders?.map { it.field }?.toSet().orEmpty()
    val allowedFields = condition?.filters?.map { it.field }?.toSet().orEmpty()
    var parsedOrder = defaultOrder
    val parsedFilters = LinkedHashMap<String, String>()
    filterId.split('&').forEach { token ->
        val eq = token.indexOf('=')
        if (eq <= 0) return@forEach
        val k = runCatching { URLDecoder.decode(token.substring(0, eq), "UTF-8") }.getOrDefault("").trim()
        val v = runCatching { URLDecoder.decode(token.substring(eq + 1), "UTF-8") }.getOrDefault("").trim()
        if (k.isBlank() || v.isBlank()) return@forEach
        if (k == "order") {
            if (allowedOrders.isEmpty() || v in allowedOrders) parsedOrder = v
        } else if (!isPgcIndexDefaultFilterValue(v)) {
            if (allowedFields.isEmpty() || k in allowedFields) parsedFilters[k] = v
        }
    }
    return BiliPgcIndexSelection(order = parsedOrder, filters = parsedFilters)
}

/** Counts active non-default sort/filter selections (used for the `筛选 · N` badge and `重置` visibility). */
fun countActivePgcIndexFilters(
    selection: BiliPgcIndexSelection,
    seasonType: Int,
    condition: BiliPgcIndexCondition? = null,
): Int {
    val defaultOrder = resolveDefaultPgcIndexOrder(seasonType, condition)
    val orderActive =
        selection.order.trim().let { it.isNotBlank() && it != defaultOrder }
    val allowedFields = condition?.filters?.map { it.field }?.toSet().orEmpty()
    val filterCount =
        selection.filters.count { (k, v) ->
            val key = k.trim()
            val value = v.trim()
            key.isNotBlank() &&
                !isPgcIndexDefaultFilterValue(value) &&
                (allowedFields.isEmpty() || key in allowedFields)
        }
    return filterCount + if (orderActive) 1 else 0
}

/**
 * Builds the exact query map sent to `pgc/season/index/result` (via `BiliClient.pgcRaw` / OkHttp
 * `addQueryParameter`, which safely percent-encodes brackets, spaces, commas, and colons in
 * `release_date` and `year` range tokens).
 */
fun buildBiliPgcIndexResultParams(
    seasonType: Int,
    page: Int,
    selection: BiliPgcIndexSelection = BiliPgcIndexSelection(),
    condition: BiliPgcIndexCondition? = null,
    pageSize: Int = 20,
): Map<String, Any> {
    val defaultOrder = resolveDefaultPgcIndexOrder(seasonType, condition)
    val allowedOrders = condition?.orders?.map { it.field }?.toSet().orEmpty()
    val rawOrder = selection.order.trim()
    val order =
        when {
            rawOrder.isBlank() -> defaultOrder
            allowedOrders.isNotEmpty() && rawOrder !in allowedOrders -> defaultOrder
            else -> rawOrder
        }
    val params = LinkedHashMap<String, Any>()
    params["st"] = seasonType
    params["season_type"] = seasonType
    params["type"] = 1
    params["order"] = order
    params["sort"] = 0
    if (condition != null && condition.filters.isNotEmpty()) {
        condition.filters.forEach { group ->
            val selected = selection.filters[group.field]?.trim().takeIf { !it.isNullOrBlank() } ?: "-1"
            params[group.field] = selected
        }
    }
    selection.filters.forEach { (k, v) ->
        val key = k.trim()
        val value = v.trim()
        if (key.isNotBlank() && key !in params && !isPgcIndexDefaultFilterValue(value)) {
            params[key] = value
        }
    }
    params["page"] = page.coerceAtLeast(1)
    params["pagesize"] = pageSize.coerceIn(1, 50)
    return params
}

/**
 * Formats an index option label so each dimension's default `-1` ("全部") pill reads clearly as
 * `"全部地区"` / `"全部风格"` / `"全部年份"` / `"全部付费"` when stacked vertically without row titles.
 */
fun formatPgcIndexOptionLabel(
    groupName: String,
    value: BiliPgcIndexFilterValue,
): String {
    val cleanGroup = groupName.trim()
    val cleanName = value.name.trim()
    return if (value.keyword.trim() == "-1" && (cleanName.isBlank() || cleanName == "全部") && cleanGroup.isNotBlank()) {
        "全部$cleanGroup"
    } else {
        cleanName.ifBlank { value.keyword }
    }
}

private val PGC_INDEX_CORE_FILTER_FIELDS =
    listOf("area", "style_id", "release_date", "year", "season_status")

/**
 * Splits PGC index filter dimensions into primary (always shown when panel expanded) and secondary
 * (collapsed behind `更多筛选` when a category exposes >5 dimensions such as Bangumi's 9 dims).
 */
fun partitionPgcIndexFilterGroups(
    filters: List<BiliPgcIndexFilterGroup>,
): Pair<List<BiliPgcIndexFilterGroup>, List<BiliPgcIndexFilterGroup>> {
    if (filters.size <= 5) return filters to emptyList()
    val primary = ArrayList<BiliPgcIndexFilterGroup>(4)
    val used = HashSet<String>(4)
    PGC_INDEX_CORE_FILTER_FIELDS.forEach { field ->
        if (primary.size < 4) {
            val match = filters.firstOrNull { it.field == field }
            if (match != null && used.add(match.field)) {
                primary += match
            }
        }
    }
    filters.forEach { g ->
        if (primary.size < 4 && used.add(g.field)) {
            primary += g
        }
    }
    val extra = filters.filterNot { it.field in used }
    return primary to extra
}

/**
 * Pure JVM parser for `pgc/season/index/result` (Discovery Index vertical poster wall).
 */
fun parseBiliPgcIndexResult(data: JSONObject): Pair<List<Entry>, Boolean> {
    val entries =
        data.rows("list").mapNotNull { item ->
            val sid = item.optLong("season_id", 0L)
            if (sid <= 0L) return@mapNotNull null
            val title = stripHtmlTags(item.optString("title"))
            if (title.isBlank()) return@mapNotNull null
            val cover = normalizeBiliPic(item.optString("cover"))
            val indexShow = item.optString("index_show").trim()
            val score = item.optString("score").trim()
            val badge = item.optString("badge").trim()
            val orderText = item.optString("order").trim()
            val subtitle = listOf(indexShow, score.takeIf { it.isNotBlank() }?.let { "${it}分" })
                .filterNotNull()
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifBlank { orderText }
            Entry(
                id = "ss:$sid",
                name = title,
                art = cover,
                banner = cover,
                note = subtitle,
                subtitle = subtitle,
                rating = score,
                badge = badge,
                seriesId = sid.toString(),
                itemType = "bili_pgc_season",
            )
        }
    val hasNext = data.optInt("has_next", 0) == 1
    return entries to hasNext
}

/**
 * Pure JVM parser extracting latest weekly series number from `x/web-interface/popular/series/list`.
 */
fun parseBiliWeeklyLatestNumber(data: JSONObject): Int =
    data.rows("list").maxOfOrNull { it.optInt("number", 0) } ?: 0

/**
 * Pure JVM parser for `x/web-interface/popular`, `series/one`, `precious`, and `ranking/v2`.
 */
fun parseBiliPopularList(data: JSONObject): Pair<List<Entry>, Boolean> {
    val entries = data.rows("list").mapNotNull { parseBiliFeedCard(it) }
    val noMore = data.optBoolean("no_more", false)
    return entries to (!noMore && entries.isNotEmpty())
}

/**
 * Pure JVM parser for `x/tag/archive/tags`.
 */
fun parseBiliArchiveTags(arr: JSONArray): List<BiliTagItem> =
    (0 until arr.length()).mapNotNull { idx ->
        val obj = arr.optJSONObject(idx) ?: return@mapNotNull null
        val name = obj.optString("tag_name").trim()
        if (name.isBlank()) null
        else BiliTagItem(id = obj.optLong("tag_id", 0L), name = name)
    }

/**
 * Pure JVM parser for `wbi/search/type` with `search_type = media_bangumi` or `media_ft`.
 */
fun parseBiliSearchMediaResults(data: JSONObject): Pair<List<Entry>, Boolean> {
    val entries =
        data.rows("result").mapNotNull { item ->
            val sid = item.optLong("season_id", 0L)
            if (sid <= 0L) return@mapNotNull null
            val title = stripHtmlTags(item.optString("title"))
            if (title.isBlank()) return@mapNotNull null
            val cover = normalizeBiliPic(item.optString("cover"))
            val areas = item.optString("areas").trim()
            val styles = item.optString("styles").trim()
            val indexShow = item.optString("index_show").trim()
            val score = item.child("media_score").optDouble("score", 0.0)
            val scoreText = if (score > 0.0) String.format(Locale.US, "%.1f分", score) else ""
            val badge =
                item.optString("season_type_name").trim()
                    .ifBlank { item.optJSONArray("display_info")?.optJSONObject(0)?.optString("text").orEmpty() }
            val subtitle =
                listOf(indexShow, scoreText, areas, styles)
                    .filter { it.isNotBlank() }
                    .take(2)
                    .joinToString(" · ")
            Entry(
                id = "ss:$sid",
                name = title,
                art = cover,
                banner = cover,
                note = subtitle,
                subtitle = subtitle,
                rating = if (score > 0.0) String.format(Locale.US, "%.1f", score) else "",
                badge = badge,
                seriesId = sid.toString(),
                itemType = "bili_pgc_season",
            )
        }
    val page = data.optInt("page", 1)
    val numPages = data.optInt("numPages", 1)
    return entries to (entries.isNotEmpty() && page < numPages)
}

/**
 * Pure JVM parser for `wbi/search/type` with `search_type = bili_user`.
 */
fun parseBiliSearchUserResults(data: JSONObject): Pair<List<Entry>, Boolean> {
    val entries =
        data.rows("result").mapNotNull { item ->
            val mid = item.optLong("mid", 0L)
            val uname = stripHtmlTags(item.optString("uname"))
            if (mid <= 0L || uname.isBlank()) return@mapNotNull null
            val face = normalizeBiliPic(item.optString("upic"))
            val fans = item.optLong("fans", 0L)
            val videos = item.optInt("videos", 0)
            val usign = item.optString("usign").trim()
            val stats =
                listOfNotNull(
                    if (fans > 0L) "${formatBiliCompactCount(fans)}粉丝" else null,
                    if (videos > 0) "${videos}投稿" else null,
                ).joinToString(" · ")
            Entry(
                id = "up:$mid",
                name = uname,
                art = face,
                banner = face,
                note = usign,
                subtitle = stats,
                folder = true,
                authorName = uname,
                authorAvatar = face,
                authorMid = mid.toString(),
                itemType = "bili_up",
            )
        }
    val page = data.optInt("page", 1)
    val numPages = data.optInt("numPages", 1)
    return entries to (entries.isNotEmpty() && page < numPages)
}

/**
 * Pure JVM parser for `wbi/search/all/v2` (综合 multi-section search results):
 * Combines `media_bangumi` + `media_ft` (vertical posters row), `bili_user` (creators row),
 * and `video` (main 16:9 video grid).
 */
fun parseBiliSearchAllV2(data: JSONObject): List<Section> {
    val groups = data.rows("result")
    val mediaEntries = mutableListOf<Entry>()
    val userEntries = mutableListOf<Entry>()
    val videoEntries = mutableListOf<Entry>()

    for (g in groups) {
        val type = g.optString("result_type")
        val innerData = g.optJSONArray("data") ?: continue
        val wrapper = JSONObject().put("result", innerData)
        when (type) {
            "media_bangumi",
            "media_ft" -> mediaEntries += parseBiliSearchMediaResults(wrapper).first
            "bili_user" -> userEntries += parseBiliSearchUserResults(wrapper).first
            "video" -> {
                for (i in 0 until innerData.length()) {
                    innerData.optJSONObject(i)?.let { parseBiliFeedCard(it) }?.let { videoEntries += it }
                }
            }
        }
    }

    return buildList {
        if (mediaEntries.isNotEmpty()) {
            add(Section("番剧与影视", mediaEntries.distinctBy { it.id }, wide = false, action = "detail", grid = false))
        }
        if (userEntries.isNotEmpty()) {
            add(Section("相关 UP 主", userEntries.distinctBy { it.id }, wide = true, action = "detail", grid = false))
        }
        if (videoEntries.isNotEmpty()) {
            add(Section("相关视频", videoEntries.distinctBy { it.id }, wide = true, action = "detail", grid = true))
        }
    }
}

/**
 * Pure JVM parser for direct Bilibili IDs and canonical web URLs (UGC BV/av + PGC ep/ss).
 */
fun parseBiliDirectRef(input: String): Entry? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    if (BV_EXACT_REGEX.matches(trimmed)) return Entry(trimmed, "")
    AV_EXACT_REGEX.matchEntire(trimmed)?.let { m ->
        val aid = m.groupValues[1]
        return Entry("av$aid", "", aid = aid)
    }
    EP_EXACT_REGEX.matchEntire(trimmed)?.let { m ->
        val epId = m.groupValues[1]
        return Entry("ep:$epId", "", itemType = "bili_pgc_ep")
    }
    SS_EXACT_REGEX.matchEntire(trimmed)?.let { m ->
        val ssId = m.groupValues[1]
        return Entry("ss:$ssId", "", seriesId = ssId, itemType = "bili_pgc_season")
    }

    val link = Regex("https?://[^\\s]+").find(trimmed)?.value ?: return null
    val u = runCatching { safe(link) }.getOrNull() ?: return null
    if (!u.isHttps) return null
    if (u.host !in setOf("www.bilibili.com", "bilibili.com", "m.bilibili.com")) return null

    val segs = u.pathSegments.filter { it.isNotBlank() }
    if (segs.size >= 2 && segs[0] == "video") {
        val target = segs[1]
        val p = u.queryParameter("p").orEmpty()
        if (BV_EXACT_REGEX.matches(target)) {
            return Entry(target, "", version = p)
        }
        AV_EXACT_REGEX.matchEntire(target)?.let { m ->
            val aid = m.groupValues[1]
            return Entry("av$aid", "", version = p, aid = aid)
        }
    }
    if (segs.size >= 3 && segs[0] == "bangumi" && segs[1] == "play") {
        val target = segs[2]
        EP_EXACT_REGEX.matchEntire(target)?.let { m ->
            val epId = m.groupValues[1]
            return Entry("ep:$epId", "", itemType = "bili_pgc_ep")
        }
        SS_EXACT_REGEX.matchEntire(target)?.let { m ->
            val ssId = m.groupValues[1]
            return Entry("ss:$ssId", "", seriesId = ssId, itemType = "bili_pgc_season")
        }
    }
    return null
}

/**
 * Resolves Bilibili direct IDs, full URLs, and `b23.tv` / `bili2233.cn` short links for both
 * UGC (`BV`, `av`) and PGC (`ep`, `ss`) targets.
 */
fun resolveBiliShareInput(input: String): Entry? {
    val trimmed = input.trim()
    if (trimmed.isEmpty()) return null
    parseBiliDirectRef(trimmed)?.let { return it }

    val link = Regex("https?://[^\\s]+").find(trimmed)?.value ?: return null
    var u = safe(link)
    if (!u.isHttps) return null
    val isShort = u.host in setOf("b23.tv", "bili2233.cn")
    if (!isShort) return null

    val c = OkHttpClient.Builder().followRedirects(false).build()
    c.newCall(
            Request.Builder()
                .url(u)
                .headers(
                    Headers.Builder().apply { BILI_BROWSER_HEADERS.forEach { (k, v) -> add(k, v) } }.build()
                )
                .build()
        )
        .execute()
        .use { resp ->
            val location = resp.header("Location") ?: throw Failure("短链已失效")
            u = u.resolve(location) ?: throw Failure("无效短链")
        }
    return parseBiliDirectRef(u.toString()) ?: throw Failure("短链未指向有效视频或番剧")
}

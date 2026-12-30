package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.child
import dev.njzy.purevideo.core.source.rows
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

val BILI_DEFAULT_LIVE_PARENT_AREAS: List<BiliLiveParentArea> =
    listOf(
        BiliLiveParentArea(0, "推荐"),
        BiliLiveParentArea(2, "网游"),
        BiliLiveParentArea(3, "手游"),
        BiliLiveParentArea(6, "单机游戏"),
        BiliLiveParentArea(1, "娱乐"),
        BiliLiveParentArea(5, "电台"),
        BiliLiveParentArea(9, "虚拟主播"),
        BiliLiveParentArea(14, "聊天室"),
        BiliLiveParentArea(10, "生活"),
        BiliLiveParentArea(11, "知识"),
    )

data class BiliLivePlaySelection(
    val roomId: Long,
    val currentQn: Int,
    val urls: List<String>,
    val qualityOptions: List<BiliVideoOption>,
    val protocolName: String,
    val formatName: String,
    val codecName: String,
    val fallbackUrls: List<String> = emptyList(),
)

fun formatLiveOnlineCount(online: Int): String =
    when {
        online >= 10_000 -> String.format(Locale.US, "%.1f万", online / 10_000.0)
        online > 0 -> "$online"
        else -> ""
    }

fun biliLiveQualityLabel(qn: Int): Pair<String, String> =
    when (qn) {
        30000 -> "杜比" to "杜比"
        25000 -> "4K 原画" to "4K"
        20000 -> "4K" to "4K"
        10000 -> "原画" to "原画"
        400 -> "蓝光" to "蓝光"
        250 -> "超清" to "超清"
        150 -> "高清" to "高清"
        80 -> "流畅" to "流畅"
        else -> "${qn}P" to "${qn}P"
    }

/**
 * Pure JVM parser for `xlive/web-ucenter/v1/xfetter/GetWebList` (正在直播的关注 UP 主).
 */
fun parseBiliFollowedLiveList(data: JSONObject): List<BiliUpBrief> =
    data.rows("list").mapNotNull { item ->
        val roomId = item.optLong("roomid", 0L).takeIf { it > 0L } ?: item.optLong("room_id", 0L)
        val liveStatus = item.optInt("live_status", 1)
        if (roomId <= 0L || liveStatus != 1) return@mapNotNull null
        val uid = item.optLong("uid", 0L).takeIf { it > 0L }?.toString() ?: item.optString("uid")
        val uname = item.optString("uname").trim()
        if (uname.isBlank()) return@mapNotNull null
        BiliUpBrief(
            mid = uid,
            name = uname,
            avatar = normalizeBiliPic(item.optString("face")),
            isLive = true,
            liveRoomId = roomId,
            liveTitle = stripHtmlTags(item.optString("title")),
            areaName = item.optString("area_name_v2").ifBlank { item.optString("area_name") },
            onlineCount = item.optInt("online", 0),
        )
    }

/**
 * Pure JVM parser for `xlive/web-interface/v1/index/getWebAreaList?source_id=2`.
 * Always prepends the virtual `0 -> 推荐` parent area.
 */
fun parseBiliLiveAreaList(data: JSONObject): List<BiliLiveParentArea> {
    val parsed =
        data.rows("data").mapNotNull { parent ->
            val pid = parent.optInt("id", 0)
            val name = parent.optString("name").trim()
            if (pid <= 0 || name.isBlank()) return@mapNotNull null
            val subs =
                parent.rows("list").mapNotNull { sub ->
                    val sid = sub.optString("id").toIntOrNull() ?: sub.optInt("id", 0)
                    val sName = sub.optString("name").trim()
                    if (sid <= 0 || sName.isBlank()) null
                    else BiliLiveSubArea(id = sid, parentId = pid, name = sName)
                }
            BiliLiveParentArea(id = pid, name = name, subAreas = subs)
        }
    if (parsed.isEmpty()) return BILI_DEFAULT_LIVE_PARENT_AREAS
    return listOf(BiliLiveParentArea(0, "推荐")) + parsed
}

/**
 * Pure JVM parser for `second/getList` and `second/getUserRecommend` live room grids.
 */
fun parseBiliLiveRoomList(data: JSONObject): Pair<List<Entry>, Boolean> {
    val rawList =
        data.rows("list").ifEmpty { data.rows("recommend_room_list") }
    val entries =
        rawList.mapNotNull { item ->
            val roomId = item.optLong("roomid", 0L).takeIf { it > 0L } ?: item.optLong("room_id", 0L)
            if (roomId <= 0L) return@mapNotNull null
            val title = stripHtmlTags(item.optString("title"))
            val uname = item.optString("uname").trim()
            val cover =
                normalizeBiliPic(
                    item.optString("cover")
                        .ifBlank { item.optString("user_cover") }
                        .ifBlank { item.optString("show_cover") }
                        .ifBlank { item.optString("system_cover") }
                        .ifBlank { item.optString("keyframe") }
                )
            val face = normalizeBiliPic(item.optString("face"))
            val areaName =
                item.optString("area_name")
                    .ifBlank { item.optString("area_v2_name") }
                    .ifBlank { item.optString("parent_name") }
            val online =
                item.optInt("online", 0).takeIf { it > 0 }
                    ?: item.child("watched_show").optInt("num", 0)
            val watchedText =
                item.child("watched_show").optString("text_small").ifBlank { formatLiveOnlineCount(online) }
            Entry(
                id = "live:$roomId",
                name = title.ifBlank { "${uname}的直播间" },
                art = cover,
                banner = cover,
                note = listOf(uname, areaName).filter { it.isNotBlank() }.joinToString(" · "),
                subtitle = watchedText,
                authorName = uname,
                authorAvatar = face,
                authorMid = item.optString("uid"),
                badge = "LIVE",
                liveRoomId = roomId,
                onlineCount = online,
                areaName = areaName,
                itemType = "bili_live",
            )
        }
    val hasMore = data.optInt("has_more", 0) == 1 || entries.size >= 16
    return entries to hasMore
}

/**
 * Pure JVM parser for `xlive/web-room/v2/index/getRoomPlayInfo`:
 * - Enforces `live_status == 1` (throws clear message when offline/round-robin)
 * - Prefers `http_hls` (`fmp4` -> `ts`), falls back to `http_stream` (`flv`)
 * - Extracts ALL `url_info[]` entries (`host + base_url + extra`) ranked for multi-node failover
 * - Exposes all `accept_qn` quality options for live stream quality switching
 */
fun parseBiliLivePlayInfo(data: JSONObject, preferredQn: Int = 10000): BiliLivePlaySelection {
    val roomId = data.optLong("room_id", 0L)
    val liveStatus = data.optInt("live_status", 0)
    if (liveStatus != 1) {
        throw Failure(if (liveStatus == 2) "主播正在轮播，暂未开播" else "主播暂未开播")
    }

    val playurl = data.child("playurl_info").child("playurl")
    val qnDescMap = LinkedHashMap<Int, String>()
    playurl.rows("g_qn_desc").forEach { item ->
        val qn = item.optInt("qn", 0)
        val desc = item.optString("desc").trim()
        if (qn > 0 && desc.isNotBlank()) qnDescMap[qn] = desc
    }

    val streams = playurl.rows("stream")
    if (streams.isEmpty()) throw Failure("当前直播间暂无可用播放流")

    // Prefer http_hls over http_stream
    val orderedStreams =
        streams.sortedByDescending { s ->
            when (s.optString("protocol_name").lowercase(Locale.US)) {
                "http_hls" -> 2
                "http_stream" -> 1
                else -> 0
            }
        }

    data class LiveCandidate(
        val protocol: String,
        val format: String,
        val codec: String,
        val currentQn: Int,
        val acceptQn: List<Int>,
        val urls: List<String>,
        val score: Int,
    )

    val candidates = mutableListOf<LiveCandidate>()
    for (s in orderedStreams) {
        val proto = s.optString("protocol_name").lowercase(Locale.US)
        val protoScore = if (proto == "http_hls") 1000 else if (proto == "http_stream") 200 else 0
        for (fmt in s.rows("format")) {
            val fmtName = fmt.optString("format_name").lowercase(Locale.US)
            val fmtScore =
                when (fmtName) {
                    "fmp4" -> 300
                    "ts" -> 200
                    "flv" -> 100
                    else -> 0
                }
            for (codec in fmt.rows("codec")) {
                val codecName = codec.optString("codec_name").lowercase(Locale.US)
                val codecScore =
                    when (codecName) {
                        "avc" -> 60
                        "hevc" -> 50
                        "av1" -> 20
                        else -> 10
                    }
                val baseUrl = codec.optString("base_url").trim()
                val urlInfos = codec.rows("url_info")
                val assembled =
                    urlInfos.mapNotNull { info ->
                        val host = info.optString("host").trim()
                        val extra = info.optString("extra").trim()
                        if (host.isBlank() || baseUrl.isBlank()) null
                        else host + baseUrl + extra
                    }
                val rankedUrls =
                    if (assembled.isEmpty()) emptyList()
                    else rankCdnUrls(assembled.first(), assembled.drop(1))
                if (rankedUrls.isEmpty()) continue

                val curQn = codec.optInt("current_qn", preferredQn.takeIf { it > 0 } ?: 10000)
                val acceptArr = codec.optJSONArray("accept_qn") ?: JSONArray()
                val acceptList =
                    (0 until acceptArr.length())
                        .mapNotNull { idx -> acceptArr.optInt(idx, 0).takeIf { it > 0 } }
                        .distinct()
                        .sortedDescending()
                candidates +=
                    LiveCandidate(
                        protocol = proto,
                        format = fmtName,
                        codec = codecName,
                        currentQn = curQn,
                        acceptQn = acceptList.ifEmpty { listOf(curQn) },
                        urls = rankedUrls,
                        score = protoScore + fmtScore + codecScore,
                    )
            }
        }
    }

    val sortedCandidates = candidates.sortedByDescending { it.score }
    val best = sortedCandidates.firstOrNull() ?: throw Failure("未能解析直播 HLS 播放线路")
    val primaryUrlSet = best.urls.toHashSet()
    val fallbackUrls =
        sortedCandidates
            .drop(1)
            .flatMap { it.urls }
            .filter { it.isNotBlank() && primaryUrlSet.add(it) }
    val qualityOptions =
        best.acceptQn.map { qn ->
            val (defaultLong, defaultShort) = biliLiveQualityLabel(qn)
            val desc = qnDescMap[qn].orEmpty().ifBlank { defaultLong }
            val shortLbl = desc.take(4).ifBlank { defaultShort }
            BiliVideoOption(
                qn = qn,
                label = desc,
                shortLabel = shortLbl,
                width = 0,
                height = 0,
                fps = "",
                codecs = best.codec,
                codecLabel =
                    "${best.format.uppercase(Locale.US)} · ${best.codec.uppercase(Locale.US)}",
                bandwidth = 0L,
                url = if (qn == best.currentQn) best.urls.first() else "",
                urls = if (qn == best.currentQn) best.urls else emptyList(),
            )
        }

    return BiliLivePlaySelection(
        roomId = roomId,
        currentQn = best.currentQn,
        urls = best.urls,
        qualityOptions = qualityOptions,
        protocolName = best.protocol,
        formatName = best.format,
        codecName = best.codec,
        fallbackUrls = fallbackUrls,
    )
}

class BiliLive(private val client: BiliClient) {
    @Volatile private var cachedAreas: List<BiliLiveParentArea>? = null

    fun fetchAreas(forceRefresh: Boolean = false): List<BiliLiveParentArea> {
        if (!forceRefresh) {
            cachedAreas?.let { return it }
        }
        return runCatching {
            val raw =
                client.liveRaw(
                    "xlive/web-interface/v1/index/getWebAreaList",
                    mapOf("source_id" to 2),
                )
            parseBiliLiveAreaList(raw).also { cachedAreas = it }
        }.getOrElse { BILI_DEFAULT_LIVE_PARENT_AREAS }
    }

    fun fetchFollowedLive(): List<BiliUpBrief> {
        if (!client.isLoggedIn) return emptyList()
        return runCatching {
            val data =
                client.liveData(
                    "xlive/web-ucenter/v1/xfetter/GetWebList",
                    mapOf("page" to 1, "page_size" to 30),
                )
            parseBiliFollowedLiveList(data)
        }.getOrDefault(emptyList())
    }

    /**
     * Loads the Live channel page.
     * `filterId` format: `"<parentAreaId>:<subAreaId>"` (default `"0:0"` = 推荐).
     *
     * Endpoint selection is hardened against `-352` risk verification:
     * - All live requests carry `Origin: https://live.bilibili.com` & `Referer: https://live.bilibili.com/`.
     * - Recommended (`0:0`): WBI-signed `second/getUserRecommend` (`web_location=444.8`) ->
     *   fallback `room/v3/area/getRoomList` (online hot list) -> fallback `webMain/getMoreRecList`.
     * - Area / Sub-area (`parent > 0` or `sub > 0`): `room/v3/area/getRoomList` ->
     *   fallback WBI-signed `second/getList` (`web_location=444.8`).
     * - Followed live list (`GetWebList`) runs inside independent `runCatching` and never breaks the page.
     */
    fun livePage(page: Int, filterId: String = ""): Page {
        val parts = filterId.split(':')
        val parentAreaId = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val subAreaId = parts.getOrNull(1)?.toIntOrNull() ?: 0

        val areas = fetchAreas()
        val followedLive = if (page == 1) fetchFollowedLive() else emptyList()

        val (rooms, hasMore) =
            if (parentAreaId == 0 && subAreaId == 0) {
                val recParsed =
                    runCatching {
                        val recData =
                            client.liveData(
                                "xlive/web-interface/v1/second/getUserRecommend",
                                mapOf(
                                    "page" to page,
                                    "page_size" to 20,
                                    "platform" to "web",
                                    "web_location" to "444.8",
                                ),
                                useWbi = true,
                            )
                        parseBiliLiveRoomList(recData)
                    }.getOrNull()

                if (recParsed != null && recParsed.first.isNotEmpty()) {
                    recParsed
                } else {
                    val hotParsed =
                        runCatching {
                            val hotData =
                                client.liveData(
                                    "room/v3/area/getRoomList",
                                    mapOf(
                                        "platform" to "web",
                                        "parent_area_id" to 0,
                                        "cate_id" to 0,
                                        "area_id" to 0,
                                        "sort_type" to "online",
                                        "page" to page,
                                        "page_size" to 20,
                                    ),
                                )
                            parseBiliLiveRoomList(hotData)
                        }.getOrNull()

                    if (hotParsed != null && hotParsed.first.isNotEmpty()) {
                        hotParsed
                    } else if (page == 1) {
                        val moreRecData =
                            client.liveData(
                                "xlive/web-interface/v1/webMain/getMoreRecList",
                                mapOf("platform" to "web"),
                            )
                        parseBiliLiveRoomList(moreRecData)
                    } else {
                        hotParsed ?: (emptyList<Entry>() to false)
                    }
                }
            } else {
                val areaParsed =
                    runCatching {
                        val data =
                            client.liveData(
                                "room/v3/area/getRoomList",
                                mapOf(
                                    "platform" to "web",
                                    "parent_area_id" to parentAreaId,
                                    "cate_id" to 0,
                                    "area_id" to subAreaId,
                                    "sort_type" to "online",
                                    "page" to page,
                                    "page_size" to 20,
                                ),
                            )
                        parseBiliLiveRoomList(data)
                    }.getOrNull()

                if (areaParsed != null) {
                    areaParsed
                } else {
                    val fallbackData =
                        client.liveData(
                            "xlive/web-interface/v1/second/getList",
                            mapOf(
                                "platform" to "web",
                                "parent_area_id" to parentAreaId,
                                "area_id" to subAreaId,
                                "sort_type" to "online",
                                "page" to page,
                                "page_size" to 20,
                                "web_location" to "444.8",
                            ),
                            useWbi = true,
                        )
                    parseBiliLiveRoomList(fallbackData)
                }
            }

        return Page(
            sections = listOf(Section("", rooms, wide = true, action = "play", grid = true)),
            next = hasMore,
            selectedFilterId = "$parentAreaId:$subAreaId",
            upList = followedLive,
            liveAreas = areas,
            selectedLiveParentAreaId = parentAreaId,
            selectedLiveSubAreaId = subAreaId,
        )
    }

    fun playLive(entry: Entry, preferredQn: Int = 0): PlaybackTarget {
        val rawRoomId =
            entry.liveRoomId.takeIf { it > 0L }
                ?: entry.id.removePrefix("live:").toLongOrNull()
                ?: throw Failure("无效的直播间号：${entry.id}")
        val targetQn = if (preferredQn > 0) preferredQn else 10000
        val ref = "${BILI_LIVE_HOME}$rawRoomId"

        val data =
            client.liveData(
                "xlive/web-room/v2/index/getRoomPlayInfo",
                mapOf(
                    "room_id" to rawRoomId,
                    "protocol" to "0,1",
                    "format" to "0,1,2",
                    "codec" to "0,1,2",
                    "qn" to targetQn,
                    "platform" to "web",
                    "ptype" to 8,
                    "dolby" to 5,
                    "panorama" to 1,
                ),
                referer = ref,
            )
        val sel = parseBiliLivePlayInfo(data, preferredQn = targetQn)
        val resolvedRoomId = sel.roomId.takeIf { it > 0L } ?: rawRoomId

        var resolvedEntry = entry
        if (resolvedEntry.name.isBlank() || resolvedEntry.art.isBlank()) {
            runCatching {
                val roomInfo =
                    client.liveData(
                        "xlive/web-room/v1/room/get_info",
                        mapOf("room_id" to resolvedRoomId),
                        referer = ref,
                    )
                resolvedEntry =
                    resolvedEntry.copy(
                        name = resolvedEntry.name.ifBlank { stripHtmlTags(roomInfo.optString("title")) },
                        art =
                            resolvedEntry.art.ifBlank {
                                normalizeBiliPic(roomInfo.optString("user_cover").ifBlank { roomInfo.optString("keyframe") })
                            },
                        areaName = resolvedEntry.areaName.ifBlank { roomInfo.optString("area_name") },
                        onlineCount = resolvedEntry.onlineCount.takeIf { it > 0 } ?: roomInfo.optInt("online", 0),
                    )
            }
        }

        val liveHeaders =
            buildMap {
                putAll(BILI_BROWSER_HEADERS)
                put("Referer", ref)
                put("Origin", BILI_LIVE_ORIGIN)
                val cookie = client.currentCookieHeader()
                if (cookie.isNotBlank()) put("Cookie", cookie)
            }

        val finalItem =
            resolvedEntry.copy(
                id = "live:$resolvedRoomId",
                liveRoomId = resolvedRoomId,
                badge = "LIVE",
                itemType = "bili_live",
            )

        return PlaybackTarget(
            source = client.source,
            item = finalItem,
            url = sel.urls.first(),
            headers = liveHeaders,
            videoOptions = sel.qualityOptions,
            selectedVideoQn = sel.currentQn,
            videoUrls = (sel.urls + sel.fallbackUrls).distinct(),
            chunkedRange = false,
            isLive = true,
            liveRoomId = resolvedRoomId,
        )
    }
}

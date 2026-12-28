package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.child
import dev.njzy.purevideo.core.source.rows
import dev.njzy.purevideo.core.source.url
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

val BILI_SEARCH_FILTERS: List<NavigationNode> =
    listOf(
        NavigationNode("all", "综合"),
        NavigationNode("video", "视频"),
        NavigationNode("media_bangumi", "番剧"),
        NavigationNode("media_ft", "影视"),
        NavigationNode("bili_user", "UP 主"),
    )

val BILI_POPULAR_PRIMARY_NAV: List<NavigationNode> =
    listOf(
        NavigationNode("popular", "综合热门"),
        NavigationNode("weekly", "每周必看"),
        NavigationNode("precious", "入站必刷"),
    )

val BILI_POPULAR_RANK_NAV: List<NavigationNode> =
    listOf(
        NavigationNode("rank:0", "全站"),
        NavigationNode("rank:1", "动画"),
        NavigationNode("rank:3", "音乐"),
        NavigationNode("rank:4", "游戏"),
        NavigationNode("rank:36", "知识"),
        NavigationNode("rank:188", "科技"),
        NavigationNode("rank:234", "运动"),
        NavigationNode("rank:160", "生活"),
        NavigationNode("rank:119", "鬼畜"),
        NavigationNode("rank:181", "影视"),
    )

val BILI_POPULAR_NAV_ITEMS: List<NavigationNode> =
    BILI_POPULAR_PRIMARY_NAV + BILI_POPULAR_RANK_NAV

data class BiliDiscoverItem(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val iconKey: String = "",
)

val BILI_DISCOVER_COMMON_ITEMS: List<BiliDiscoverItem> =
    listOf(
        BiliDiscoverItem("discover:weekly", "精选", "每周必看佳作", "featured"),
        BiliDiscoverItem("me:bangumi", "追番", "我的追番列表", "bangumi"),
        BiliDiscoverItem("me:cinema", "追剧", "影视纪录片订阅", "cinema"),
        BiliDiscoverItem("me:toview", "稍后再看", "待看视频清单", "toview"),
    )

val BILI_DISCOVER_INDEX_ITEMS: List<BiliDiscoverItem> =
    listOf(
        BiliDiscoverItem("pgc_index:2", "电影", "高分院线与口碑佳片", "movie"),
        BiliDiscoverItem("pgc_index:5", "电视剧", "热播剧集与经典剧作", "tv"),
        BiliDiscoverItem("pgc_index:3", "纪录片", "人文自然与科技纪实", "doc"),
        BiliDiscoverItem("pgc_index:1", "番剧", "新番连载与完结动画", "anime"),
        BiliDiscoverItem("pgc_index:4", "国创", "国产原创动画精选", "guochuang"),
    )

val BILI_DISCOVER_ZONE_ITEMS: List<BiliDiscoverItem> =
    listOf(
        // Row 1
        BiliDiscoverItem("zone:13", "番剧", iconKey = "anime"),
        BiliDiscoverItem("zone:181", "影视", iconKey = "movie"),
        BiliDiscoverItem("zone:1", "动画", iconKey = "animation"),
        BiliDiscoverItem("zone:167", "国创", iconKey = "guochuang"),
        BiliDiscoverItem("zone:3", "音乐", iconKey = "music"),
        // Row 2
        BiliDiscoverItem("zone:129", "舞蹈", iconKey = "dance"),
        BiliDiscoverItem("zone:4", "游戏", iconKey = "game"),
        BiliDiscoverItem("zone:36", "知识", iconKey = "knowledge"),
        BiliDiscoverItem("zone:188", "科技", iconKey = "tech"),
        BiliDiscoverItem("zone:202", "资讯", iconKey = "info"),
        // Row 3
        BiliDiscoverItem("zone:223", "汽车", iconKey = "car"),
        BiliDiscoverItem("zone:234", "运动", iconKey = "sports"),
        BiliDiscoverItem("zone:160", "生活", iconKey = "life"),
        BiliDiscoverItem("zone:211", "美食", iconKey = "food"),
        BiliDiscoverItem("zone:217", "动物圈", iconKey = "animal"),
        // Row 4
        BiliDiscoverItem("zone:119", "鬼畜", iconKey = "kichiku"),
        BiliDiscoverItem("zone:155", "时尚", iconKey = "fashion"),
        BiliDiscoverItem("zone:5", "娱乐", iconKey = "ent"),
        BiliDiscoverItem("zone:177", "纪录片", iconKey = "doc"),
        BiliDiscoverItem("zone:23", "电影", iconKey = "film"),
    )

class BiliFeed(
    private val client: BiliClient,
    private val pgc: BiliPgc,
    private val personal: BiliPersonal,
    private val live: BiliLive,
) {
    @Volatile private var cachedFavFolders: List<NavigationNode>? = null
    @Volatile private var cachedWeeklyNumber: Int = 0
    private val pgcIndexConditionCache = ConcurrentHashMap<Int, BiliPgcIndexCondition>()

    fun clearFavCache() {
        cachedFavFolders = null
        personal.clearCaches()
    }

    private fun fetchPgcIndexCondition(st: Int): BiliPgcIndexCondition? {
        pgcIndexConditionCache[st]?.let { return it }
        return runCatching {
            val raw =
                client.pgcRaw(
                    "season/index/condition",
                    mapOf("season_type" to st, "type" to 1),
                    "${BILI_HOME}anime/index/",
                )
            val data = raw.optJSONObject("data") ?: raw.optJSONObject("result") ?: JSONObject()
            parseBiliPgcIndexCondition(data, seasonType = st).also { cond ->
                if (cond.orders.isNotEmpty() || cond.filters.isNotEmpty()) {
                    pgcIndexConditionCache[st] = cond
                }
            }
        }.getOrNull()
    }

    private fun fetchLatestWeeklyNumber(): Int {
        if (cachedWeeklyNumber > 0) return cachedWeeklyNumber
        return runCatching {
            val data = client.apiData("web-interface/popular/series/list")
            parseBiliWeeklyLatestNumber(data).also { if (it > 0) cachedWeeklyNumber = it }
        }.getOrDefault(0)
    }

    private fun fetchWeeklyEntries(): List<Entry> {
        val latest = fetchLatestWeeklyNumber()
        if (latest <= 0) {
            return parseBiliPopularList(
                client.apiData("web-interface/popular", mapOf("pn" to 1, "ps" to 20))
            ).first
        }
        val data = client.apiData("web-interface/popular/series/one", mapOf("number" to latest))
        return parseBiliPopularList(data).first
    }

    fun feed(
        n: String,
        page: Int,
        previous: List<Entry>,
        cursor: String = "",
        filterId: String = "",
        refreshSeq: Int = 0,
    ): Page {
        val web = "web-interface/"

        // 1. Discover Hub (`发现`) — static structured page rendered by `BiliDiscoverView`
        if (n == "discover") {
            return Page(sections = emptyList(), next = false)
        }

        // 2. Discover -> Weekly Featured (`精选`)
        if (n == "discover:weekly") {
            val entries = fetchWeeklyEntries()
            return Page(
                sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                next = false,
            )
        }

        // 3. Discover -> PGC Index Wall (`pgc_index:<season_type>`) with dynamic multi-dimensional filters
        if (n.startsWith("pgc_index:")) {
            val st = n.removePrefix("pgc_index:").toIntOrNull() ?: 1
            val condition = fetchPgcIndexCondition(st)
            val selection = decodePgcIndexFilterId(filterId, seasonType = st, condition = condition)
            val params =
                buildBiliPgcIndexResultParams(
                    seasonType = st,
                    page = page,
                    selection = selection,
                    condition = condition,
                    pageSize = 20,
                )
            val raw =
                client.pgcRaw(
                    "season/index/result",
                    params,
                    "${BILI_HOME}anime/index/",
                )
            val data = raw.optJSONObject("data") ?: raw.optJSONObject("result") ?: JSONObject()
            val (entries, hasNext) = parseBiliPgcIndexResult(data)
            val totalCount = data.optInt("total", 0)
            val canonicalFilterId = encodePgcIndexFilterId(selection, seasonType = st, condition = condition)
            return Page(
                sections = listOf(Section("", entries, wide = false, action = "detail", grid = true)),
                next = hasNext,
                total = totalCount,
                selectedFilterId = canonicalFilterId,
                pgcIndexCondition = condition,
            )
        }

        // 4. Live Channel (`直播`)
        if (n == "live") {
            return live.livePage(page = page, filterId = filterId)
        }

        // 5. Personal Center (`我的`) + Direct shortcuts from Discover (`me:bangumi`, `me:cinema`, `me:toview`)
        if (n == "me") {
            return personal.personalPage(
                page = page,
                cursor = cursor,
                filterId = filterId,
                forceRefreshProfile = refreshSeq > 0,
            )
        }
        if (n == "me:bangumi" || n == "me:cinema" || n == "me:toview") {
            val subKey = n.removePrefix("me:")
            return personal.personalPage(
                page = page,
                cursor = cursor,
                filterId = subKey,
                forceRefreshProfile = false,
            )
        }

        // 6. Popular Channel (`热门` — left nav column + right 3-col grid)
        if (n == "hot") {
            val activeBoard =
                filterId.takeIf { id -> BILI_POPULAR_NAV_ITEMS.any { it.id == id } } ?: "popular"
            return when {
                activeBoard == "weekly" -> {
                    val entries = fetchWeeklyEntries()
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = false,
                        filters = BILI_POPULAR_NAV_ITEMS,
                        selectedFilterId = activeBoard,
                    )
                }
                activeBoard == "precious" -> {
                    val data =
                        client.apiData(
                            web + "popular/precious",
                            mapOf("page_size" to 40, "page" to 1),
                        )
                    val (entries, _) = parseBiliPopularList(data)
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = false,
                        filters = BILI_POPULAR_NAV_ITEMS,
                        selectedFilterId = activeBoard,
                    )
                }
                activeBoard.startsWith("rank:") -> {
                    val rid = activeBoard.removePrefix("rank:").toIntOrNull() ?: 0
                    val data =
                        client.apiData(
                            web + "ranking/v2",
                            mapOf("rid" to rid, "type" to "all"),
                            "${BILI_HOME}v/popular/rank/all",
                        )
                    val (entries, _) = parseBiliPopularList(data)
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = false,
                        filters = BILI_POPULAR_NAV_ITEMS,
                        selectedFilterId = activeBoard,
                    )
                }
                else -> {
                    val data = client.apiData(web + "popular", mapOf("pn" to page, "ps" to 18))
                    val (entries, hasMore) = parseBiliPopularList(data)
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = hasMore,
                        filters = BILI_POPULAR_NAV_ITEMS,
                        selectedFilterId = activeBoard,
                    )
                }
            }
        }

        // 7. Dynamic Feed (`动态` — top followed UP avatar row + 4-col UGC/PGC video grid)
        if (n == "dynamic") {
            if (!client.isLoggedIn) {
                return Page(
                    sections = emptyList(),
                    next = false,
                    profileHeader = AccountProfileHeader(isLoggedIn = false),
                )
            }
            val portalUps =
                if (page == 1) {
                    runCatching {
                        val portalData =
                            client.apiData(
                                "polymer/web-dynamic/v1/portal",
                                emptyMap(),
                                "https://t.bilibili.com/",
                            )
                        parseBiliDynamicPortal(portalData)
                    }.getOrDefault(emptyList())
                } else emptyList()

            val hostMid = filterId.removePrefix("up:").takeIf { filterId.startsWith("up:") && it.isNotBlank() }
            val params =
                buildMap<String, Any> {
                    put("type", "video")
                    if (hostMid != null) put("host_mid", hostMid)
                    if (page > 1 && cursor.isNotBlank()) put("offset", cursor)
                }
            val data = client.apiData("polymer/web-dynamic/v1/feed/all", params, "https://t.bilibili.com/")
            val (entries, nextOffset) = parseBiliDynamicFeed(data)
            return Page(
                sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                next = nextOffset.isNotBlank(),
                cursor = nextOffset,
                selectedFilterId = if (hostMid != null) "up:$hostMid" else "",
                upList = portalUps,
            )
        }

        // 8. Legacy direct `history` / `fav` routes (kept intact for backward compatibility)
        if (n == "history") {
            return personal.personalPage(page = page, cursor = cursor, filterId = "history")
        }
        if (n == "fav") {
            val folders =
                cachedFavFolders
                    ?: runCatching {
                            val mid = client.mid
                            parseBiliFavFolders(
                                client.apiData("v3/fav/folder/created/list-all", mapOf("up_mid" to mid))
                            )
                        }
                        .getOrDefault(listOf(NavigationNode("toview", "稍后再看")))
                        .also { cachedFavFolders = it }
            val activeFilter =
                filterId.takeIf { id -> id.isNotBlank() && folders.any { it.id == id } }
                    ?: folders.firstOrNull { it.id.startsWith("fav:") && it.type == "nonempty" }?.id
                    ?: folders.firstOrNull { it.id.startsWith("fav:") }?.id
                    ?: "toview"
            return if (activeFilter == "toview") {
                val entries = parseBiliToView(client.apiData("v2/history/toview/web"))
                Page(
                    sections = listOf(Section("", entries)),
                    next = false,
                    filters = folders,
                    selectedFilterId = activeFilter,
                )
            } else {
                val mediaId = activeFilter.removePrefix("fav:")
                val data =
                    client.apiData(
                        "v3/fav/resource/list",
                        mapOf("media_id" to mediaId, "pn" to page, "ps" to 12),
                    )
                val (entries, hasMore) = parseBiliFavResources(data)
                Page(
                    sections = listOf(Section("", entries)),
                    next = hasMore,
                    filters = folders,
                    selectedFilterId = activeFilter,
                )
            }
        }

        // 9. UP Space (`up:<mid>`)
        if (n.startsWith("up:")) {
            return personal.upSpacePage(mid = n.drop(3), page = page, order = filterId)
        }

        // 10. 5-Category Multi-Tab Search (`q:<keyword>`)
        if (n.startsWith("q:")) {
            val keyword = n.drop(2).trim()
            val activeTab =
                filterId.takeIf { id -> BILI_SEARCH_FILTERS.any { it.id == id } } ?: "all"
            val searchRef = "https://search.bilibili.com/"
            return when (activeTab) {
                "all" -> {
                    val data =
                        client.apiData(
                            web + "wbi/search/all/v2",
                            mapOf("keyword" to keyword),
                            searchRef,
                        )
                    val sections = parseBiliSearchAllV2(data)
                    Page(
                        sections = sections,
                        next = false,
                        filters = BILI_SEARCH_FILTERS,
                        selectedFilterId = "all",
                    )
                }
                "media_bangumi",
                "media_ft" -> {
                    val data =
                        client.apiData(
                            web + "wbi/search/type",
                            mapOf(
                                "keyword" to keyword,
                                "search_type" to activeTab,
                                "page" to page,
                            ),
                            searchRef,
                        )
                    val (entries, hasMore) = parseBiliSearchMediaResults(data)
                    Page(
                        sections = listOf(Section("", entries, wide = false, action = "detail", grid = true)),
                        next = hasMore,
                        filters = BILI_SEARCH_FILTERS,
                        selectedFilterId = activeTab,
                    )
                }
                "bili_user" -> {
                    val data =
                        client.apiData(
                            web + "wbi/search/type",
                            mapOf(
                                "keyword" to keyword,
                                "search_type" to "bili_user",
                                "page" to page,
                            ),
                            searchRef,
                        )
                    val (entries, hasMore) = parseBiliSearchUserResults(data)
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = hasMore,
                        filters = BILI_SEARCH_FILTERS,
                        selectedFilterId = activeTab,
                    )
                }
                else -> {
                    val data =
                        client.apiData(
                            web + "wbi/search/type",
                            mapOf(
                                "keyword" to keyword,
                                "search_type" to "video",
                                "page" to page,
                            ),
                            searchRef,
                        )
                    val rows = data.rows("result")
                    val entries = rows.mapNotNull { parseBiliFeedCard(it) }
                    val numPages = data.optInt("numPages", 1)
                    Page(
                        sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                        next = entries.isNotEmpty() && page < numPages,
                        filters = BILI_SEARCH_FILTERS,
                        selectedFilterId = "video",
                    )
                }
            }
        }

        // 11. Zone Feed (`zone:<rid>`) — live-verified dual-endpoint resolver:
        // `x/web-interface/dynamic/region` was deprecated by Bilibili (returns -404 across all zones).
        // Page 1 prefers `ranking/v2` (hot curated list, supports 18/20 zones incl. 影视/汽车/运动/动物圈)
        // and falls back to `newlist` (paginated, supports 番剧/国创 & page 2+ across 16/20 zones).
        if (n.startsWith("zone:")) {
            val ridStr = n.substringAfter(':')
            val ridInt = ridStr.toIntOrNull() ?: 1
            val rankingOnlyRids = setOf(181, 223, 234, 217)
            val useRankingPrimary = page == 1 && refreshSeq == 0 && ridInt !in setOf(13, 167)
            var entries: List<Entry> = emptyList()
            var hasMore = false

            if (useRankingPrimary) {
                val ranked =
                    runCatching {
                        val rankData =
                            client.apiData(
                                web + "ranking/v2",
                                mapOf("rid" to ridInt, "type" to "all"),
                                "${BILI_HOME}v/popular/rank/all",
                            )
                        parseBiliPopularList(rankData).first
                    }.getOrDefault(emptyList())
                if (ranked.isNotEmpty()) {
                    entries = ranked.take(40)
                    hasMore = ridInt !in rankingOnlyRids
                }
            }

            if (entries.isEmpty()) {
                val effectivePn =
                    if (useRankingPrimary) (page + refreshSeq).coerceAtLeast(1)
                    else (page + refreshSeq).coerceAtLeast(1)
                val newlistEntries =
                    runCatching {
                        client.apiData(
                                web + "newlist",
                                mapOf(
                                    "rid" to ridInt,
                                    "pn" to effectivePn,
                                    "ps" to 16,
                                ),
                            )
                            .rows("archives")
                            .mapNotNull { parseBiliFeedCard(it) }
                    }.getOrDefault(emptyList())
                if (newlistEntries.isNotEmpty()) {
                    entries = newlistEntries
                    hasMore = true
                } else if (!useRankingPrimary) {
                    // Refresh or fallback on ranking-only zones (影视 181 / 汽车 223 / 运动 234 / 动物圈 217)
                    val ranked =
                        runCatching {
                            val rankData =
                                client.apiData(
                                    web + "ranking/v2",
                                    mapOf("rid" to ridInt, "type" to "all"),
                                    "${BILI_HOME}v/popular/rank/all",
                                )
                            parseBiliPopularList(rankData).first
                        }.getOrDefault(emptyList())
                    entries = ranked.take(40)
                    hasMore = false
                }
            }

            return Page(
                sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
                next = hasMore,
            )
        }

        // 12. Default Home Recommend (`推荐`)
        val freshIdx = (page + refreshSeq).coerceAtLeast(1)
        val prevAids = previous.filter { it.aid.isNotBlank() }.takeLast(12)
        val rawRows =
            client.apiData(
                    web + "wbi/index/top/feed/rcmd",
                    mapOf(
                        "fresh_type" to if (page == 1 && refreshSeq > 0) 4 else 3,
                        "feed_version" to "V8",
                        "ps" to 16,
                        "fresh_idx" to freshIdx,
                        "fresh_idx_1h" to freshIdx,
                    ) +
                        if ((page > 1 || refreshSeq > 0) && prevAids.isNotEmpty())
                            mapOf(
                                "last_showlist" to
                                    prevAids.joinToString(",") { "av_" + it.aid }
                            )
                        else emptyMap(),
                )
                .rows("item")
        val entries = rawRows.mapNotNull { parseBiliFeedCard(it) }
        return Page(
            sections = listOf(Section("", entries, wide = true, action = "detail", grid = true)),
            next = rawRows.isNotEmpty(),
        )
    }

    /**
     * Resolves UGC (`BV...` / `av<aid>`) and PGC (`ss:<id>` / `ep:<id>` / `redirect_url`) detail pages.
     * For UGC videos, populates full [BiliVideoDetailMeta] (UP fans, real counts, tags, related videos,
     * and top hot comments preview) for the spatial `BiliDetail` view.
     */
    fun detail(e: Entry, selectedSeasonId: String = ""): Page {
        if (
            selectedSeasonId.startsWith("ss:") ||
                e.id.startsWith("ss:") ||
                e.id.startsWith("ep:") ||
                e.itemType == "bili_pgc_season" ||
                e.itemType == "bili_pgc_ep"
        ) {
            return pgc.detailPage(e, selectedSeasonId)
        }

        val isAv = e.id.startsWith("av", ignoreCase = true)
        val params =
            when {
                isAv -> mapOf("aid" to e.id.drop(2))
                Regex("BV[a-zA-Z0-9]{10}").matches(e.id) -> mapOf("bvid" to e.id)
                else -> throw Failure("无效的 B 站视频编号：${e.id}")
            }

        val d = client.apiData("web-interface/view", params)
        // Seamlessly route copyrighted BV items that redirect to PGC bangumi/movies/docs
        val redirectEpId = extractRedirectEpId(d.optString("redirect_url"))
        if (redirectEpId != null) {
            return pgc.detailPage(Entry("ep:$redirectEpId", e.name, itemType = "bili_pgc_ep"))
        }

        val resolvedBvid = d.optString("bvid").ifBlank { e.id }
        val resolvedAid = d.optString("aid").ifBlank { e.aid }
        val resolvedCid = d.optString("cid")
        val videoRef = "${BILI_HOME}video/$resolvedBvid"

        val baseCard =
            parseBiliFeedCard(d)
                ?: Entry(
                    id = resolvedBvid,
                    name = stripHtmlTags(d.optString("title")),
                    art = normalizeBiliPic(d.optString("pic")),
                    aid = resolvedAid,
                    duration = d.optLong("duration", 0L) * 1000L,
                )
        val hero =
            baseCard.copy(
                note = d.optString("desc"),
                version = resolvedCid,
                progress = e.progress,
            )
        val parts =
            d.rows("pages").map {
                hero.copy(
                    version = it.optString("cid"),
                    name = "P${it.optInt("page")}  ${it.optString("part")}",
                    duration = it.optLong("duration", 0L) * 1000L,
                    progress = 0L,
                )
            }
        val season =
            d.child("ugc_season").rows("sections").map { group ->
                Section(
                    group.optString("title"),
                    group
                        .rows("episodes")
                        .filter { it.optString("bvid").startsWith("BV") }
                        .map {
                            Entry(
                                id = it.optString("bvid"),
                                name = stripHtmlTags(it.optString("title")),
                                art = normalizeBiliPic(it.child("arc").optString("pic")),
                                version = it.optString("cid").takeIf { c -> c != "0" }.orEmpty(),
                                aid = it.optString("aid"),
                                duration = it.child("arc").optLong("duration", 0L) * 1000L,
                            )
                        },
                )
            }
        val up = d.child("owner")
        val upMid = up.optLong("mid", 0L).takeIf { it > 0L }?.toString() ?: up.optString("mid")
        val upName = up.optString("name")
        val upAvatar = normalizeBiliPic(up.optString("face"))
        val stat = d.child("stat")

        // Enrich UGC detail metadata cleanly (each auxiliary call fault-isolated so detail never fails)
        val tags =
            runCatching {
                val raw = client.apiRaw("tag/archive/tags", mapOf("bvid" to resolvedBvid), videoRef)
                parseBiliArchiveTags(raw.optJSONArray("data") ?: JSONArray())
            }.getOrDefault(emptyList())

        val relatedVideos =
            runCatching { related(resolvedBvid).filter { it.id != resolvedBvid }.take(16) }
                .getOrDefault(emptyList())

        val replyPreview =
            runCatching { replies(resolvedAid, resolvedBvid, mode = 3, nextOffset = "") }
                .getOrNull()

        val upFans =
            if (upMid.isNotBlank()) {
                runCatching {
                    client.apiData("relation/stat", mapOf("vmid" to upMid), videoRef)
                        .optLong("follower", 0L)
                }.getOrDefault(0L)
            } else 0L

        val relState =
            if (client.isLoggedIn) {
                runCatching {
                    parseBiliArchiveRelation(
                        client.apiData("web-interface/archive/relation", mapOf("bvid" to resolvedBvid), videoRef)
                    )
                }.getOrDefault(EntryInteractionState())
            } else EntryInteractionState()

        val detailMeta =
            BiliVideoDetailMeta(
                bvid = resolvedBvid,
                aid = resolvedAid,
                cid = resolvedCid,
                upMid = upMid,
                upName = upName,
                upAvatar = upAvatar,
                upFansCount = upFans,
                pubdateSec = d.optLong("pubdate", 0L),
                viewCount = stat.optLong("view", 0L),
                danmakuCount = stat.optLong("danmaku", 0L),
                likeCount = stat.optLong("like", 0L),
                coinCount = stat.optLong("coin", 0L),
                favCount = stat.optLong("favorite", 0L),
                liked = relState.liked,
                coined = relState.coined,
                coins = relState.coins,
                favorited = relState.favorited,
                following = relState.following,
                tags = tags,
                related = relatedVideos,
                hotReplies = replyPreview?.replies?.take(4).orEmpty(),
                totalReplies = replyPreview?.totalCount ?: stat.optInt("reply", 0),
            )

        return Page(
            sections =
                listOf(Section("分 P", parts, action = "play")) +
                    season +
                    Section(
                        "UP 主",
                        listOf(
                            Entry(
                                id = "up:$upMid",
                                name = upName,
                                art = upAvatar,
                                folder = true,
                                itemType = "bili_up",
                            )
                        ),
                    ),
            hero =
                hero.copy(
                    version =
                        parts.getOrNull(e.version.toIntOrNull()?.minus(1) ?: 0)?.version
                            ?: e.version.takeIf { it.length > 4 }
                            ?: hero.version
                ),
            biliDetailMeta = detailMeta,
        )
    }

    fun comments(e: Entry, segmentIndex: Long): List<Dan> {
        if (e.version.isBlank()) return emptyList()
        val segUrl =
            url(
                BILI_API + "v2/dm/web/seg.so",
                "type" to 1,
                "oid" to e.version,
                "pid" to e.aid,
                "segment_index" to segmentIndex,
            )
        val ref =
            if (e.id.startsWith("ep:")) "${BILI_HOME}bangumi/play/ep${e.id.removePrefix("ep:")}"
            else "${BILI_HOME}video/${e.id}"
        return parseDanmakuProtobuf(client.rawBytes(segUrl, ref))
    }

    fun replies(
        aid: String,
        bvid: String,
        mode: Int = 3,
        nextOffset: String = "",
    ): BiliReplyPage {
        if (aid.isBlank()) return BiliReplyPage(0, emptyList(), "", true)
        val pag = JSONObject().put("offset", nextOffset).toString()
        val ref =
            if (bvid.startsWith("ep:")) "${BILI_HOME}bangumi/play/ep${bvid.removePrefix("ep:")}"
            else "${BILI_HOME}video/$bvid"
        val data =
            client.apiData(
                "v2/reply/wbi/main",
                mapOf(
                    "type" to 1,
                    "oid" to aid,
                    "mode" to mode,
                    "pagination_str" to pag,
                ),
                ref,
            )
        return parseBiliReplyPage(data, includePinned = mode != 2)
    }

    fun subReplies(
        aid: String,
        bvid: String,
        rootRpid: Long,
        page: Int = 1,
    ): Pair<List<BiliReply>, Boolean> {
        if (aid.isBlank() || rootRpid <= 0L) return emptyList<BiliReply>() to false
        val ref =
            if (bvid.startsWith("ep:")) "${BILI_HOME}bangumi/play/ep${bvid.removePrefix("ep:")}"
            else "${BILI_HOME}video/$bvid"
        val data =
            client.apiData(
                "v2/reply/reply",
                mapOf(
                    "type" to 1,
                    "oid" to aid,
                    "root" to rootRpid,
                    "pn" to page,
                    "ps" to 10,
                ),
                ref,
            )
        return parseBiliSubReplies(data)
    }

    fun related(bvid: String): List<Entry> {
        if (bvid.isBlank() || !bvid.startsWith("BV")) return emptyList()
        val raw =
            client.apiRaw(
                "web-interface/archive/related",
                mapOf("bvid" to bvid),
                "${BILI_HOME}video/$bvid",
            )
        val arr = raw.optJSONArray("data") ?: JSONArray()
        return parseBiliRelated(arr)
    }

    /**
     * Unified UGC + PGC progress heartbeat (`x/click-interface/web/heartbeat`):
     * - UGC: `type=3`, `aid`, `bvid`, `cid`, `played_time` (-1 when finished)
     * - PGC: `type=4`, `sub_type`, `sid`, `epid`, `aid`, `cid`, `played_time`
     */
    fun reportProgress(e: Entry, progressSec: Long, finished: Boolean = false) {
        if (!client.isLoggedIn) return
        if (e.id.startsWith("live:") || e.itemType == "bili_live") return
        val csrf = client.csrf
        if (csrf.isBlank() || e.version.isBlank()) return
        val isPgc = e.id.startsWith("ep:") || e.itemType == "bili_pgc_ep"
        val played = if (finished) -1L else progressSec.coerceAtLeast(0L)
        val nowSec = System.currentTimeMillis() / 1000L
        val form =
            buildMap {
                if (e.aid.isNotBlank()) put("aid", e.aid)
                if (!isPgc && e.id.startsWith("BV")) put("bvid", e.id)
                put("cid", e.version)
                put("played_time", played.toString())
                put("realtime", progressSec.coerceAtLeast(0L).toString())
                put("start_ts", nowSec.toString())
                put("dt", "2")
                put("play_type", "0")
                put("csrf", csrf)
                if (isPgc) {
                    val epId = e.id.removePrefix("ep:")
                    val sid = e.seriesId.removePrefix("ss:")
                    put("type", "4")
                    put("sub_type", pgc.seasonTypeFor(sid).toString())
                    if (sid.isNotBlank()) put("sid", sid)
                    if (epId.isNotBlank()) put("epid", epId)
                } else {
                    put("type", "3")
                }
            }
        val ref =
            if (isPgc) "${BILI_HOME}bangumi/play/ep${e.id.removePrefix("ep:")}"
            else "${BILI_HOME}video/${e.id}"
        runCatching {
            client.postForm(BILI_API + "click-interface/web/heartbeat", form, ref)
        }
    }
}

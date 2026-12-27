package dev.njzy.purevideo.core.source

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.bili.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Thin compatibility facade over `dev.njzy.purevideo.core.source.bili.*`.
 * Keeps existing call sites and `CoreTest` imports 100% intact while keeping all Bilibili
 * protocol internals cleanly isolated inside `core/source/bili/`.
 */
val browser: Map<String, String> = BILI_BROWSER_HEADERS

val BILI_HOME_FILTERS: List<NavigationNode> = BILI_DEFAULT_HOME_FILTERS

typealias BiliStreamSelection = dev.njzy.purevideo.core.source.bili.BiliStreamSelection
typealias Dan = dev.njzy.purevideo.core.source.bili.Dan
typealias DanmakuStreamWindow = dev.njzy.purevideo.core.source.bili.DanmakuStreamWindow
typealias CommentSegment = dev.njzy.purevideo.core.source.bili.CommentSegment

fun mix(k: String): String = mixWbiKey(k)

fun signed(
    params: Map<String, Any>,
    key: String,
    time: Long = System.currentTimeMillis() / 1000L,
): String = signWbi(params, key, timeSec = time, includeDmParams = false)

fun JSONObject.stream(): String = extractRankedStreamUrls(this).firstOrNull().orEmpty()

fun extractCookieValue(cookie: String, name: String): String =
    extractCookieValueFromSecret(cookie, name)

fun biliQualityLabels(qn: Int): Pair<String, String> =
    dev.njzy.purevideo.core.source.bili.biliQualityLabels(qn)

fun parseBiliVideoOptions(dash: JSONObject): List<BiliVideoOption> =
    dev.njzy.purevideo.core.source.bili.parseBiliVideoOptions(dash)

fun parseBiliAudioOptions(dash: JSONObject): List<BiliAudioOption> =
    dev.njzy.purevideo.core.source.bili.parseBiliAudioOptions(dash)

fun selectBiliStreams(
    d: JSONObject,
    m: JSONObject = JSONObject(),
    preferredQn: Int = 0,
    preferredAudioId: Int = 0,
): BiliStreamSelection =
    dev.njzy.purevideo.core.source.bili.selectBiliStreams(d, m, preferredQn, preferredAudioId)

fun selectTracks(d: JSONObject, m: JSONObject): Triple<String, String, Int> {
    val sel = selectBiliStreams(d, m)
    return Triple(sel.videoUrl, sel.audioUrl, sel.selectedQn)
}

fun danmaku(bytes: ByteArray): List<Dan> = parseDanmakuProtobuf(bytes)

fun computeDanmakuStreamWindow(
    danmaku: List<Dan>,
    currentTimeMs: Long,
    lookBehindMs: Long = 180_000L,
    lookAheadMs: Long = 2_000L,
    maxItems: Int = 180,
): DanmakuStreamWindow =
    dev.njzy.purevideo.core.source.bili.computeDanmakuStreamWindow(
        danmaku,
        currentTimeMs,
        lookBehindMs,
        lookAheadMs,
        maxItems,
    )

fun parseCommentTimestamps(text: String, maxDurationMs: Long = 0L): List<CommentSegment> =
    dev.njzy.purevideo.core.source.bili.parseCommentTimestamps(text, maxDurationMs)

fun parseBiliDurationText(text: String): Long =
    dev.njzy.purevideo.core.source.bili.parseBiliDurationText(text)

fun parseBiliDynamicFeed(data: JSONObject): Pair<List<Entry>, String> =
    dev.njzy.purevideo.core.source.bili.parseBiliDynamicFeed(data)

fun parseBiliHistoryFeed(data: JSONObject): Pair<List<Entry>, String> =
    dev.njzy.purevideo.core.source.bili.parseBiliHistoryFeed(data)

fun parseBiliFavFolders(data: JSONObject): List<NavigationNode> =
    dev.njzy.purevideo.core.source.bili.parseBiliFavFolders(data)

fun parseBiliFavResources(data: JSONObject): Pair<List<Entry>, Boolean> =
    dev.njzy.purevideo.core.source.bili.parseBiliFavResources(data)

fun parseBiliToView(data: JSONObject): List<Entry> =
    dev.njzy.purevideo.core.source.bili.parseBiliToView(data)

fun parseBiliReply(j: JSONObject, pinned: Boolean = false): BiliReply? =
    dev.njzy.purevideo.core.source.bili.parseBiliReply(j, pinned)

fun parseBiliReplyPage(data: JSONObject, includePinned: Boolean = true): BiliReplyPage =
    dev.njzy.purevideo.core.source.bili.parseBiliReplyPage(data, includePinned)

fun parseBiliSubReplies(data: JSONObject): Pair<List<BiliReply>, Boolean> =
    dev.njzy.purevideo.core.source.bili.parseBiliSubReplies(data)

fun parseBiliRelated(arr: JSONArray): List<Entry> =
    dev.njzy.purevideo.core.source.bili.parseBiliRelated(arr)

class Bili(
    val s: SourceInstance,
    onCredentialsUpdated: ((String) -> Unit)? = null,
) {
    private val biliClient = BiliClient(s, onCredentialsUpdated)
    private val pgc = BiliPgc(biliClient)
    private val personal = BiliPersonal(biliClient)
    private val live = BiliLive(biliClient)
    private val actions = BiliActions(biliClient)
    private val playUrl = BiliPlayUrl(biliClient, pgc, live)
    private val feedImpl = BiliFeed(biliClient, pgc, personal, live)

    fun clearFavCache() = feedImpl.clearFavCache()

    fun refreshLoginStatus(): Pair<CookieRefreshOutcome, AccountProfileHeader> =
        personal.refreshLoginStatus()

    fun addToView(bvid: String): Boolean = personal.addToView(bvid)

    fun removeFromToView(bvid: String): Boolean = personal.removeFromToView(bvid)

    fun fetchArchiveRelation(bvid: String, aid: String = ""): EntryInteractionState =
        actions.fetchArchiveRelation(bvid, aid)

    fun fetchArchiveRelationOrNull(bvid: String, aid: String = ""): EntryInteractionState? =
        actions.fetchArchiveRelationOrNull(bvid, aid)

    fun fetchFavoriteFolders(aid: String): List<FavoriteFolderOption> =
        actions.fetchFavoriteFolders(aid)

    fun likeArchive(bvid: String, like: Boolean, aid: String = ""): BiliActionResult =
        actions.likeArchive(bvid, like, aid)

    fun coinArchive(
        bvid: String,
        multiply: Int = 1,
        selectLike: Boolean = true,
        aid: String = "",
    ): BiliActionResult = actions.coinArchive(bvid, multiply, selectLike, aid)

    fun dealFavorite(
        aid: String,
        bvid: String,
        addMediaIds: List<String>,
        delMediaIds: List<String>,
    ): BiliActionResult = actions.dealFavorite(aid, bvid, addMediaIds, delMediaIds)

    fun tripleArchive(bvid: String, aid: String = ""): BiliActionResult =
        actions.tripleArchive(bvid, aid)

    fun modifyRelation(mid: String, follow: Boolean): BiliActionResult =
        actions.modifyRelation(mid, follow)

    fun followPgcSeason(seasonId: String, follow: Boolean): BiliActionResult =
        actions.followPgcSeason(seasonId, follow).also { res ->
            if (res.ok) pgc.invalidateSeasonCache(seasonId)
        }

    fun likeReply(aid: String, bvid: String, rpid: Long, like: Boolean): BiliActionResult =
        actions.likeReply(aid, bvid, rpid, like)

    fun createLiveDanmakuClient(
        roomId: Long,
        timestampProvider: () -> Long,
        onDanmaku: (List<Dan>) -> Unit,
    ): BiliLiveDanmakuClient =
        BiliLiveDanmakuClient(
            biliClient = biliClient,
            roomId = roomId,
            timestampProvider = timestampProvider,
            onDanmaku = onDanmaku,
        )

    fun feed(
        n: String,
        page: Int,
        previous: List<Entry>,
        cursor: String = "",
        filterId: String = "",
        refreshSeq: Int = 0,
    ): Page = feedImpl.feed(n, page, previous, cursor, filterId, refreshSeq)

    fun detail(e: Entry, selectedSeasonId: String = ""): Page =
        feedImpl.detail(e, selectedSeasonId)

    fun fetchPgcSeasonEpisodes(seasonId: String): List<Entry> =
        pgc.fetchSeasonEpisodes(seasonId)

    fun play(
        e: Entry,
        preferredQn: Int = 0,
        preferredAudioId: Int = 0,
    ): PlaybackTarget = playUrl.play(e, preferredQn, preferredAudioId)

    fun comments(e: Entry, i: Long): List<Dan> = feedImpl.comments(e, i)

    fun replies(
        aid: String,
        bvid: String,
        mode: Int = 3,
        nextOffset: String = "",
    ): BiliReplyPage = feedImpl.replies(aid, bvid, mode, nextOffset)

    fun subReplies(
        aid: String,
        bvid: String,
        rootRpid: Long,
        page: Int = 1,
    ): Pair<List<BiliReply>, Boolean> = feedImpl.subReplies(aid, bvid, rootRpid, page)

    fun related(bvid: String): List<Entry> = feedImpl.related(bvid)

    fun reportProgress(e: Entry, progressSec: Long, finished: Boolean = false) =
        feedImpl.reportProgress(e, progressSec, finished)
}

fun share(input: String): Entry? = resolveBiliShareInput(input)

fun qr(): JSONObject = BiliAuth.generateQr()

fun poll(key: String): Pair<Int, SourceInstance?> = BiliAuth.pollQr(key)

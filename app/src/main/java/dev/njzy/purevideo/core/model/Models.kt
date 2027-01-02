package dev.njzy.purevideo.core.model

import java.security.MessageDigest
import java.util.UUID

enum class Kind {
    EMBY,
    JELLYFIN,
    BILI,
    LOCAL,
    DAV,
    SMB,
    LINK,
    OFFLINE,
    PLUGIN,
}

const val DEFAULT_PUREVIDEO_VERSION = "1.0.58"
const val DEFAULT_PUREVIDEO_CLIENT = "PureVideo"
const val DEFAULT_PUREVIDEO_DEVICE = "PICO Space Pro"

enum class ClientIdentityMode(val id: String, val label: String) {
    DEFAULT("default", "默认"),
    COMPAT("compat", "兼容"),
    CUSTOM("custom", "自定义");

    companion object {
        fun fromId(raw: String?): ClientIdentityMode =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

data class ClientCompatPreset(
    val id: String,
    val label: String,
    val clientName: String,
    val deviceName: String,
    val clientVersion: String,
    val userAgent: String,
)

val MEDIA_SERVER_COMPAT_PRESETS: List<ClientCompatPreset> =
    listOf(
        ClientCompatPreset(
            id = "infuse",
            label = "Infuse",
            clientName = "Infuse-Direct",
            deviceName = "Apple TV",
            clientVersion = "8.1",
            userAgent = "Infuse-Direct/8.1",
        ),
        ClientCompatPreset(
            id = "senplayer",
            label = "SenPlayer",
            clientName = "SenPlayer",
            deviceName = "Apple TV",
            clientVersion = "5.5",
            userAgent = "SenPlayer/5.5",
        ),
        ClientCompatPreset(
            id = "vidhub",
            label = "VidHub",
            clientName = "VidHub",
            deviceName = "Android",
            clientVersion = "1.7",
            userAgent = "VidHub/1.7",
        ),
        ClientCompatPreset(
            id = "yamby",
            label = "Yamby",
            clientName = "Yamby",
            deviceName = "Android",
            clientVersion = "1.0",
            userAgent = "Yamby/1.0",
        ),
        ClientCompatPreset(
            id = "hills",
            label = "Hills",
            clientName = "Hills",
            deviceName = "Android",
            clientVersion = "1.8",
            userAgent = "Hills/1.8",
        ),
    )

fun findClientCompatPreset(id: String?): ClientCompatPreset? =
    MEDIA_SERVER_COMPAT_PRESETS.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) }

data class ResolvedClientIdentity(
    val mode: ClientIdentityMode,
    val presetId: String?,
    val clientName: String,
    val deviceName: String,
    val clientVersion: String,
    val userAgent: String,
)

/** Strips CR/LF and non-printable/non-ASCII characters so OkHttp header values are always valid. */
fun sanitizeHttpHeaderValue(raw: String?): String {
    if (raw.isNullOrBlank()) return ""
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        if (ch == '\r' || ch == '\n') continue
        if (ch.code in 0x20..0x7E) sb.append(ch)
    }
    return sb.toString().trim()
}

/** Sanitizes quoted MediaBrowser Authorization parameters (strips quotes, backslashes, CR/LF). */
fun sanitizeMediaBrowserParam(raw: String?): String =
    sanitizeHttpHeaderValue(raw).replace("\"", "").replace("\\", "").trim()

private fun extractClientAndVersionFromUa(ua: String): Pair<String, String> {
    val firstToken = ua.trim().substringBefore(' ').trim()
    if (firstToken.isEmpty()) return "" to ""
    val slashIdx = firstToken.indexOf('/')
    return if (slashIdx > 0) {
        val client = sanitizeMediaBrowserParam(firstToken.substring(0, slashIdx))
        val ver = sanitizeMediaBrowserParam(firstToken.substring(slashIdx + 1))
        client to ver
    } else {
        sanitizeMediaBrowserParam(firstToken) to ""
    }
}

fun defaultPureVideoUserAgent(appVersion: String = DEFAULT_PUREVIDEO_VERSION): String {
    val cleanVer =
        sanitizeMediaBrowserParam(appVersion.substringBefore('-')).ifBlank {
            DEFAULT_PUREVIDEO_VERSION
        }
    return "$DEFAULT_PUREVIDEO_CLIENT/$cleanVer (Android; $DEFAULT_PUREVIDEO_DEVICE)"
}

fun resolveMediaServerIdentity(
    identityMode: String? = null,
    compatPresetId: String? = null,
    customClientName: String? = null,
    customDeviceName: String? = null,
    customClientVersion: String? = null,
    customUserAgent: String? = null,
    appVersion: String = DEFAULT_PUREVIDEO_VERSION,
): ResolvedClientIdentity {
    val cleanAppVer =
        sanitizeMediaBrowserParam(appVersion.substringBefore('-')).ifBlank {
            DEFAULT_PUREVIDEO_VERSION
        }
    val defaultIdentity =
        ResolvedClientIdentity(
            mode = ClientIdentityMode.DEFAULT,
            presetId = null,
            clientName = DEFAULT_PUREVIDEO_CLIENT,
            deviceName = DEFAULT_PUREVIDEO_DEVICE,
            clientVersion = cleanAppVer,
            userAgent = defaultPureVideoUserAgent(cleanAppVer),
        )
    return when (ClientIdentityMode.fromId(identityMode)) {
        ClientIdentityMode.DEFAULT -> defaultIdentity
        ClientIdentityMode.COMPAT -> {
            val preset = findClientCompatPreset(compatPresetId) ?: return defaultIdentity
            ResolvedClientIdentity(
                mode = ClientIdentityMode.COMPAT,
                presetId = preset.id,
                clientName = preset.clientName,
                deviceName = preset.deviceName,
                clientVersion = preset.clientVersion,
                userAgent = preset.userAgent,
            )
        }
        ClientIdentityMode.CUSTOM -> {
            val cleanClient = sanitizeMediaBrowserParam(customClientName)
            val cleanDevice =
                sanitizeMediaBrowserParam(customDeviceName).ifBlank { DEFAULT_PUREVIDEO_DEVICE }
            val cleanVersion = sanitizeMediaBrowserParam(customClientVersion)
            val cleanUa = sanitizeHttpHeaderValue(customUserAgent)
            if (cleanClient.isBlank() && cleanUa.isBlank() && customDeviceName.isNullOrBlank() && cleanVersion.isBlank()) {
                return defaultIdentity
            }
            val (uaClient, uaVersion) =
                if (cleanUa.isNotBlank()) extractClientAndVersionFromUa(cleanUa) else "" to ""
            val resolvedClient =
                cleanClient.ifBlank { uaClient }.ifBlank { DEFAULT_PUREVIDEO_CLIENT }
            val resolvedVersion =
                cleanVersion.ifBlank { uaVersion }.ifBlank { cleanAppVer }
            val resolvedUa =
                cleanUa.ifBlank {
                    if (resolvedClient.equals(DEFAULT_PUREVIDEO_CLIENT, ignoreCase = true)) {
                        "$resolvedClient/$resolvedVersion (Android; $cleanDevice)"
                    } else {
                        "$resolvedClient/$resolvedVersion"
                    }
                }
            ResolvedClientIdentity(
                mode = ClientIdentityMode.CUSTOM,
                presetId = null,
                clientName = resolvedClient,
                deviceName = cleanDevice,
                clientVersion = resolvedVersion,
                userAgent = resolvedUa,
            )
        }
    }
}

fun resolveMediaServerIdentity(
    source: SourceInstance,
    appVersion: String = DEFAULT_PUREVIDEO_VERSION,
): ResolvedClientIdentity =
    resolveMediaServerIdentity(
        identityMode = source.identityMode,
        compatPresetId = source.compatPresetId,
        customClientName = source.customClientName,
        customDeviceName = source.customDeviceName,
        customClientVersion = source.customClientVersion,
        customUserAgent = source.customUserAgent,
        appVersion = appVersion,
    )

class SourceInstance(
    val kind: Kind,
    val name: String,
    val root: String = "",
    val user: String = "",
    val secret: String = "",
    val accountScope: String = "guest",
    val id: String = UUID.randomUUID().toString(),
    // Optional per-source client identity (EMBY / JELLYFIN only); null when deserialized from legacy Vault JSON
    val identityMode: String? = null,
    val compatPresetId: String? = null,
    val customClientName: String? = null,
    val customDeviceName: String? = null,
    val customClientVersion: String? = null,
    val customUserAgent: String? = null,
    // Dynamic JS plugin identifier (`Kind.PLUGIN` only); null for built-in sources and legacy Vault JSON
    val pluginId: String? = null,
) {
    val isMediaServer: Boolean
        get() = kind == Kind.EMBY || kind == Kind.JELLYFIN

    val isPlugin: Boolean
        get() = kind == Kind.PLUGIN && !pluginId.isNullOrBlank()

    val resolvedIdentityMode: ClientIdentityMode
        get() = ClientIdentityMode.fromId(identityMode)

    fun identitySummaryLabel(): String =
        when (resolvedIdentityMode) {
            ClientIdentityMode.DEFAULT -> "默认"
            ClientIdentityMode.COMPAT -> {
                val preset = findClientCompatPreset(compatPresetId)
                if (preset != null) "兼容 · ${preset.label}" else "默认"
            }
            ClientIdentityMode.CUSTOM -> {
                val idInfo = resolveMediaServerIdentity(this)
                if (idInfo.mode == ClientIdentityMode.DEFAULT) "默认"
                else "自定义 · ${idInfo.clientName}"
            }
        }

    val caps
        get() =
            Capabilities(
                isMediaServer || kind == Kind.BILI || kind == Kind.PLUGIN,
                isMediaServer || (kind == Kind.BILI && secret.isNotBlank()) || kind == Kind.PLUGIN,
                kind == Kind.BILI,
                kind == Kind.LOCAL || kind == Kind.DAV || kind == Kind.SMB,
            )

    val isLoggedInBili: Boolean
        get() = kind == Kind.BILI && secret.isNotBlank()
}

data class Capabilities(
    val search: Boolean,
    val serverProgress: Boolean,
    val comments: Boolean,
    val files: Boolean,
)

data class NavigationNode(val id: String, val name: String, val type: String = "")

data class Chapter(val name: String, val at: Long, val art: String = "", val markerType: String = "")

enum class SkipSegmentKind {
    INTRO,
    RECAP,
    OUTRO,
}

const val OPEN_ENDED_SKIP_SEGMENT_END_MS: Long = -1L

data class MediaSkipSegment(
    val kind: SkipSegmentKind,
    val startMs: Long,
    val endMs: Long,
    val label: String,
    val source: String = "",
)

data class ExternalMediaIds(
    val imdbId: String = "",
    val tmdbId: String = "",
    val isEpisode: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
)

/**
 * Unified server-side seekbar thumbnail preview specification (zero on-device video decoding):
 * - [SpriteGrid]: Jellyfin 10.9+ Trickplay (fixed interval + URL template) or Bilibili `videoshot`
 *   (variable frame timestamps + concrete sprite sheet URLs).
 * - [EmbyBif]: Emby Roku BIF binary archive loaded on demand via HTTP `Range` requests.
 * - [BiliVideoshot]: Lightweight handle resolved asynchronously after playback start into [SpriteGrid].
 */
sealed class SeekPreviewSpec {
    data class SpriteGrid(
        val tileWidth: Int,
        val tileHeight: Int,
        val cellWidth: Int,
        val cellHeight: Int,
        val intervalMs: Long = 0L,
        val thumbnailCount: Int = 0,
        val frameTimestampsMs: List<Long> = emptyList(),
        val sheetUrls: List<String> = emptyList(),
        val sheetUrlTemplate: String = "",
        val headers: Map<String, String> = emptyMap(),
    ) : SeekPreviewSpec()

    data class EmbyBif(
        val bifUrl: String,
        val headers: Map<String, String> = emptyMap(),
        val aspectRatio: Float? = null,
    ) : SeekPreviewSpec()

    data class BiliVideoshot(
        val bvid: String = "",
        val aid: Long = 0L,
        val cid: Long = 0L,
    ) : SeekPreviewSpec()
}

data class CastMember(
    val id: String,
    val name: String,
    val role: String = "",
    val art: String = "",
)

data class VideoColorHint(
    val sampleMimeType: String = "",
    val codecs: String = "",
    val colorSpace: Int = -1,
    val colorTransfer: Int = -1,
    val colorRange: Int = -1,
    val hdrFormatTag: String = "",
)

enum class FileViewMode(val prefValue: String, val label: String) {
    LIST("list", "列表"),
    GRID("grid", "网格");

    companion object {
        fun fromPref(value: String?): FileViewMode =
            entries.firstOrNull { it.prefValue.equals(value, ignoreCase = true) } ?: LIST
    }
}

data class VersionSpec(
    val rawName: String = "",
    val path: String = "",
    val resolution: String = "",
    val hdrLabel: String = "",
    val is3d: Boolean = false,
    val isIso: Boolean = false,
    val videoCodec: String = "",
    val audioLabel: String = "",
    val container: String = "",
    val sizeBytes: Long = 0L,
    val bitrateBps: Long = 0L,
)

data class DistinctVersionLabel(
    val primary: String,
    val secondary: String,
    val diffBadge: String = "",
)

data class AccountProfileHeader(
    val mid: String = "",
    val name: String = "",
    val avatar: String = "",
    val sign: String = "",
    val level: Int = 0,
    val vipLabel: String = "",
    val coins: String = "",
    val followingCount: Long = 0L,
    val followerCount: Long = 0L,
    val isLoggedIn: Boolean = false,
    val loginExpired: Boolean = false,
    val isUpSpace: Boolean = false,
    val isFollowing: Boolean = false,
)

enum class InteractionAction {
    LIKE,
    UNLIKE,
    COIN,
    FAVORITE,
    TRIPLE,
    FOLLOW_CREATOR,
    UNFOLLOW_CREATOR,
    FOLLOW_SERIES,
    UNFOLLOW_SERIES,
    LIKE_COMMENT,
    UNLIKE_COMMENT,
}

data class EntryInteractionState(
    val liked: Boolean = false,
    val coins: Int = 0,
    val favorited: Boolean = false,
    val following: Boolean = false,
    val followedSeries: Boolean = false,
    val likeCount: Long = 0L,
    val coinCount: Long = 0L,
    val favCount: Long = 0L,
) {
    val coined: Boolean
        get() = coins > 0
}

data class FavoriteFolderOption(
    val id: String,
    val title: String,
    val count: Int = 0,
    val selected: Boolean = false,
)

data class BiliUpBrief(
    val mid: String,
    val name: String,
    val avatar: String = "",
    val hasUpdate: Boolean = false,
    val isLive: Boolean = false,
    val liveRoomId: Long = 0L,
    val liveTitle: String = "",
    val areaName: String = "",
    val onlineCount: Int = 0,
)

data class BiliTagItem(
    val id: Long = 0L,
    val name: String,
)

data class BiliLiveSubArea(
    val id: Int,
    val parentId: Int,
    val name: String,
)

data class BiliLiveParentArea(
    val id: Int,
    val name: String,
    val subAreas: List<BiliLiveSubArea> = emptyList(),
)

data class BiliPgcIndexOrderOption(
    val field: String,
    val name: String,
    val sort: String = "0",
)

data class BiliPgcIndexFilterValue(
    val keyword: String,
    val name: String,
)

data class BiliPgcIndexFilterGroup(
    val field: String,
    val name: String,
    val values: List<BiliPgcIndexFilterValue> = emptyList(),
)

data class BiliPgcIndexCondition(
    val seasonType: Int,
    val orders: List<BiliPgcIndexOrderOption> = emptyList(),
    val filters: List<BiliPgcIndexFilterGroup> = emptyList(),
)

data class BiliPgcIndexSelection(
    val order: String = "",
    val filters: Map<String, String> = emptyMap(),
)

/**
 * Per-source Emby / Jellyfin library menu customization persisted in `Vault` (`emby_views_pref:<id>`).
 * - `order`: preferred display order of library IDs (newly added server views auto-append at tail).
 * - `hiddenIds`: library IDs hidden from both TopNavBar and Home "最近添加 · XX" sections.
 */
data class EmbyLibraryDisplayPref(
    val order: List<String> = emptyList(),
    val hiddenIds: Set<String> = emptySet(),
) {
    val isDefault: Boolean
        get() = order.isEmpty() && hiddenIds.isEmpty()
}

fun sanitizeEmbyLibraryDisplayPref(pref: EmbyLibraryDisplayPref): EmbyLibraryDisplayPref {
    val cleanOrder =
        pref.order
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    val cleanHidden =
        pref.hiddenIds
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toCollection(LinkedHashSet())
    return EmbyLibraryDisplayPref(order = cleanOrder, hiddenIds = cleanHidden)
}

fun parseEmbyLibraryDisplayPref(raw: String?): EmbyLibraryDisplayPref {
    if (raw.isNullOrBlank()) return EmbyLibraryDisplayPref()
    return runCatching {
        val elem = com.google.gson.JsonParser.parseString(raw)
        if (!elem.isJsonObject) return EmbyLibraryDisplayPref()
        val obj = elem.asJsonObject
        val order =
            obj.get("order")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { e ->
                    if (e != null && e.isJsonPrimitive && e.asJsonPrimitive.isString) {
                        e.asString.trim().takeIf { it.isNotEmpty() }
                    } else null
                }
                ?.distinct()
                .orEmpty()
        val hidden =
            obj.get("hiddenIds")
                ?.takeIf { it.isJsonArray }
                ?.asJsonArray
                ?.mapNotNull { e ->
                    if (e != null && e.isJsonPrimitive && e.asJsonPrimitive.isString) {
                        e.asString.trim().takeIf { it.isNotEmpty() }
                    } else null
                }
                ?.toCollection(LinkedHashSet())
                ?: emptySet()
        EmbyLibraryDisplayPref(order = order, hiddenIds = hidden)
    }.getOrDefault(EmbyLibraryDisplayPref())
}

fun encodeEmbyLibraryDisplayPref(pref: EmbyLibraryDisplayPref): String {
    val clean = sanitizeEmbyLibraryDisplayPref(pref)
    if (clean.isDefault) return ""
    val root = com.google.gson.JsonObject()
    val orderArr = com.google.gson.JsonArray()
    clean.order.forEach { orderArr.add(it) }
    val hiddenArr = com.google.gson.JsonArray()
    clean.hiddenIds.forEach { hiddenArr.add(it) }
    root.add("order", orderArr)
    root.add("hiddenIds", hiddenArr)
    return root.toString()
}

/**
 * Orders all server-reported Emby / Jellyfin views for the management sheet:
 * retains every view (including hidden ones), honors `pref.order`, and appends newly added
 * server views at the tail in their original server order.
 */
fun orderEmbyViewsForManagement(
    rawViews: List<NavigationNode>,
    pref: EmbyLibraryDisplayPref,
): List<NavigationNode> {
    if (rawViews.isEmpty()) return emptyList()
    val byId = LinkedHashMap<String, NavigationNode>(rawViews.size)
    rawViews.forEach { node ->
        if (node.id.isNotBlank() && !byId.containsKey(node.id)) {
            byId[node.id] = node
        }
    }
    if (byId.isEmpty()) return emptyList()
    val out = ArrayList<NavigationNode>(byId.size)
    val placed = HashSet<String>(byId.size)
    pref.order.forEach { id ->
        val node = byId[id]
        if (node != null && placed.add(id)) {
            out += node
        }
    }
    byId.values.forEach { node ->
        if (placed.add(node.id)) {
            out += node
        }
    }
    return out
}

/**
 * Applies user-customized order & visibility to Emby / Jellyfin views for both TopNavBar and
 * Home "最近添加 · XX" sections. Newly added server views auto-append at the tail and default visible.
 */
fun applyEmbyViewPreferences(
    rawViews: List<NavigationNode>,
    pref: EmbyLibraryDisplayPref,
): List<NavigationNode> =
    orderEmbyViewsForManagement(rawViews, pref).filterNot { it.id in pref.hiddenIds }

data class BiliVideoDetailMeta(
    val bvid: String = "",
    val aid: String = "",
    val cid: String = "",
    val upMid: String = "",
    val upName: String = "",
    val upAvatar: String = "",
    val upFansCount: Long = 0L,
    val pubdateSec: Long = 0L,
    val viewCount: Long = 0L,
    val danmakuCount: Long = 0L,
    val likeCount: Long = 0L,
    val coinCount: Long = 0L,
    val favCount: Long = 0L,
    val liked: Boolean = false,
    val coined: Boolean = false,
    val coins: Int = if (coined) 1 else 0,
    val favorited: Boolean = false,
    val inToView: Boolean = false,
    val following: Boolean = false,
    val tags: List<BiliTagItem> = emptyList(),
    val related: List<Entry> = emptyList(),
    val hotReplies: List<BiliReply> = emptyList(),
    val totalReplies: Int = 0,
) {
    fun toInteractionState(): EntryInteractionState =
        EntryInteractionState(
            liked = liked,
            coins = coins.coerceIn(0, 2),
            favorited = favorited,
            following = following,
            likeCount = likeCount,
            coinCount = coinCount,
            favCount = favCount,
        )
}

data class Entry(
    val id: String,
    val name: String,
    val art: String = "",
    val banner: String = art,
    val artFallback: String = "",
    val note: String = "",
    val folder: Boolean = false,
    val version: String = "",
    val progress: Long = 0,
    val duration: Long = 0,
    val tags: List<String> = emptyList(),
    val subs: List<String> = emptyList(),
    val chapters: List<Chapter> = emptyList(),
    val iso: Boolean = false,
    val aid: String = "",
    val size: Long = 0,
    val time: Long = 0,
    val fav: Boolean = false,
    val itemType: String = "",
    val subtitle: String = "",
    val seriesId: String = "",
    val year: Int = 0,
    val rating: String = "",
    val colorHint: VideoColorHint? = null,
    val versionSpec: VersionSpec? = null,
    val logo: String = "",
    val authorName: String = "",
    val authorAvatar: String = "",
    val authorMid: String = "",
    val viewText: String = "",
    val danmakuText: String = "",
    val badge: String = "",
    val liveRoomId: Long = 0L,
    val onlineCount: Int = 0,
    val areaName: String = "",
)

data class Section(
    val name: String,
    val entries: List<Entry>,
    val wide: Boolean = true,
    val action: String = "detail",
    val grid: Boolean = false,
    val total: Int = 0,
)

data class Page(
    val sections: List<Section>,
    val hero: Entry? = null,
    val next: Boolean = false,
    val nodes: List<NavigationNode> = emptyList(),
    val seasons: List<NavigationNode> = emptyList(),
    val selectedSeasonId: String = "",
    val sortable: Boolean = false,
    val total: Int = 0,
    val cursor: String = "",
    val filters: List<NavigationNode> = emptyList(),
    val selectedFilterId: String = "",
    val focusEpisodeId: String = "",
    val themeAudioUrl: String = "",
    val cast: List<CastMember> = emptyList(),
    val heroes: List<Entry> = emptyList(),
    val profileHeader: AccountProfileHeader? = null,
    val upList: List<BiliUpBrief> = emptyList(),
    val biliDetailMeta: BiliVideoDetailMeta? = null,
    val liveAreas: List<BiliLiveParentArea> = emptyList(),
    val selectedLiveParentAreaId: Int = 0,
    val selectedLiveSubAreaId: Int = 0,
    val pgcIndexCondition: BiliPgcIndexCondition? = null,
    val rawViews: List<NavigationNode> = emptyList(),
    val leftRailItems: List<NavigationNode> = emptyList(),
    val pluginInteractions: dev.njzy.purevideo.core.plugin.PluginInteractionState? = null,
)

data class BiliCodecVariant(
    val codecs: String,
    val codecLabel: String,
    val codecId: Int,
    val bandwidth: Long,
    val urls: List<String>,
    val width: Int = 0,
    val height: Int = 0,
    val fps: String = "",
) {
    val url: String
        get() = urls.firstOrNull().orEmpty()
}

data class BiliVideoOption(
    val qn: Int,
    val label: String,
    val shortLabel: String,
    val width: Int,
    val height: Int,
    val fps: String,
    val codecs: String,
    val codecLabel: String,
    val bandwidth: Long,
    val url: String,
    val urls: List<String> = listOf(url).filter { it.isNotBlank() },
    val fallbackVariants: List<BiliCodecVariant> = emptyList(),
)

data class BiliAudioOption(
    val id: Int,
    val label: String,
    val detail: String,
    val codecs: String,
    val bandwidth: Long,
    val url: String,
    val urls: List<String> = listOf(url).filter { it.isNotBlank() },
)

data class BiliReply(
    val rpid: Long,
    val uname: String,
    val avatar: String,
    val timeDesc: String,
    val location: String,
    val likes: Int,
    val message: String,
    val replyCount: Int,
    val pinned: Boolean = false,
    val upLiked: Boolean = false,
    val liked: Boolean = false,
    val previewReplies: List<BiliReply> = emptyList(),
)

data class BiliReplyPage(
    val totalCount: Int,
    val replies: List<BiliReply>,
    val nextOffset: String,
    val isEnd: Boolean,
)

enum class DanmakuDisplayMode(val prefValue: Int, val label: String) {
    OVERLAY(0, "画面弹幕"),
    SIDEBAR(1, "仅侧边流"),
    BOTH(2, "双显");

    companion object {
        fun fromPref(value: Int): DanmakuDisplayMode =
            entries.firstOrNull { it.prefValue == value } ?: OVERLAY
    }
}

data class DiscTrack(
    val pid: Int,
    val codingType: Int,
    val language: String,
    val codecLabel: String,
) {
    val label: String
        get() =
            listOf(codecLabel, language.takeIf { it.isNotBlank() && it != "und" } ?: "默认")
                .joinToString(" · ")
}

data class Title(
    val index: Int,
    val id: String,
    val duration: Long,
    val main: Boolean,
    val stereo: Boolean,
    val chapters: List<Chapter>,
    val tracks: String,
    val ssif: Boolean = false,
    val mvcLayout: String = "",
    val baseRight: Boolean = false,
    val audioTracks: List<DiscTrack> = emptyList(),
    val pgsTracks: List<DiscTrack> = emptyList(),
)

data class ExternalSubtitle(
    val url: String,
    val label: String,
    val language: String = "",
    val mimeType: String = "",
    val codec: String = "",
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
)

class PlaybackTarget(
    val source: SourceInstance,
    val item: Entry,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val audio: String = "",
    val titles: List<Title> = emptyList(),
    val title: Title? = null,
    val session: String = UUID.randomUUID().toString(),
    val videoOptions: List<BiliVideoOption> = emptyList(),
    val audioOptions: List<BiliAudioOption> = emptyList(),
    val selectedVideoQn: Int = 0,
    val selectedAudioId: Int = 0,
    val externalSubs: List<ExternalSubtitle> = emptyList(),
    val episodeQueue: List<Entry> = emptyList(),
    val prewarmToken: String = "",
    val seriesSeasons: List<NavigationNode> = emptyList(),
    val selectedSeasonId: String = "",
    val videoUrls: List<String> = emptyList(),
    val audioUrls: List<String> = emptyList(),
    val videoSegments: List<List<String>> = emptyList(),
    val chunkedRange: Boolean = false,
    val isPreview: Boolean = false,
    val previewNotice: String = "",
    val isLive: Boolean = false,
    val liveRoomId: Long = 0L,
    val skipSegments: List<MediaSkipSegment> = emptyList(),
    val externalIds: ExternalMediaIds? = null,
    val seekPreview: SeekPreviewSpec? = null,
    val pluginPlayback: dev.njzy.purevideo.core.plugin.PluginPlaybackDescriptor? = null,
) {
    val key
        get() =
            historyKey(source.id, source.accountScope, item.id, item.version, title?.id.orEmpty())

    val activeVideoOption: BiliVideoOption?
        get() = videoOptions.firstOrNull { it.qn == selectedVideoQn } ?: videoOptions.firstOrNull()

    val activeAudioOption: BiliAudioOption?
        get() = audioOptions.firstOrNull { it.id == selectedAudioId } ?: audioOptions.firstOrNull()

    val prevEpisode: Entry?
        get() {
            if (episodeQueue.size <= 1) return null
            val idx = episodeQueue.indexOfFirst { it.id == item.id }
            return if (idx > 0) episodeQueue[idx - 1] else null
        }

    val nextEpisode: Entry?
        get() {
            if (episodeQueue.size <= 1) return null
            val idx = episodeQueue.indexOfFirst { it.id == item.id }
            return if (idx in 0 until episodeQueue.lastIndex) episodeQueue[idx + 1] else null
        }

    fun withBiliStreams(
        video: BiliVideoOption?,
        audioOpt: BiliAudioOption?,
        itemOverride: Entry = item,
    ): PlaybackTarget =
        PlaybackTarget(
            source = source,
            item = itemOverride,
            url = video?.url ?: url,
            headers = headers,
            audio = audioOpt?.url ?: audio,
            titles = titles,
            title = title,
            videoOptions = videoOptions,
            audioOptions = audioOptions,
            selectedVideoQn = video?.qn ?: selectedVideoQn,
            selectedAudioId = audioOpt?.id ?: selectedAudioId,
            externalSubs = externalSubs,
            episodeQueue = episodeQueue,
            seriesSeasons = seriesSeasons,
            selectedSeasonId = selectedSeasonId,
            videoUrls =
                video?.urls?.takeIf { it.isNotEmpty() }
                    ?: video?.url?.takeIf { it.isNotBlank() }?.let(::listOf)
                    ?: videoUrls,
            audioUrls =
                audioOpt?.urls?.takeIf { it.isNotEmpty() }
                    ?: audioOpt?.url?.takeIf { it.isNotBlank() }?.let(::listOf)
                    ?: audioUrls,
            videoSegments = if (video != null) emptyList() else videoSegments,
            chunkedRange = chunkedRange,
            isPreview = isPreview,
            previewNotice = previewNotice,
            isLive = isLive,
            liveRoomId = liveRoomId,
            skipSegments = skipSegments,
            externalIds = externalIds,
            seekPreview = seekPreview,
            pluginPlayback = pluginPlayback,
        )
}

enum class AutoNextKind {
    EPISODE_QUEUE,
    BILI_PART,
    BILI_SEASON_EPISODE,
    BILI_RELATED,
    PLUGIN_RELATED,
}

data class AutoNextCandidate(
    val entry: Entry,
    val kind: AutoNextKind,
    val countdownTitlePrefix: String,
    val preserveEpisodeQueue: Boolean,
)

/**
 * Pure JVM auto-next candidate resolver following strict priority order:
 * 1. Live streams never auto-next (`null`).
 * 2. Explicit `target.nextEpisode` (Emby/Jellyfin series, Bilibili PGC bangumi/drama, or plugin playlists).
 * 3. Bilibili multi-part (`分 P`) next part matched by `version`/`cid`.
 * 4. Bilibili UGC collection/season (`合集`) next episode matched by `item.id`.
 * 5. First non-self Bilibili related recommendation (`相关推荐`).
 * 6. First non-self non-live `Kind.PLUGIN` related recommendation (`相关推荐`).
 */
fun resolveAutoNextCandidate(
    target: PlaybackTarget,
    biliParts: List<Entry> = emptyList(),
    biliSeasonEpisodes: List<Entry> = emptyList(),
    biliRelated: List<Entry> = emptyList(),
    pluginRelated: List<Entry> = emptyList(),
): AutoNextCandidate? {
    if (target.isLive) return null

    target.nextEpisode?.let { nextEp ->
        val sameEntry =
            nextEp.id == target.item.id && nextEp.version.trim() == target.item.version.trim()
        if (nextEp.id.isNotBlank() && !sameEntry) {
            return AutoNextCandidate(
                entry = nextEp,
                kind = AutoNextKind.EPISODE_QUEUE,
                countdownTitlePrefix = "即将播放下一集",
                preserveEpisodeQueue = true,
            )
        }
    }

    if (target.source.kind == Kind.PLUGIN) {
        val nextPluginRelated =
            pluginRelated.firstOrNull { cand ->
                cand.id.isNotBlank() &&
                    cand.id != target.item.id &&
                    !cand.itemType.equals("Live", ignoreCase = true)
            }
        if (nextPluginRelated != null) {
            return AutoNextCandidate(
                entry = nextPluginRelated,
                kind = AutoNextKind.PLUGIN_RELATED,
                countdownTitlePrefix = "即将播放相关推荐",
                preserveEpisodeQueue = false,
            )
        }
        return null
    }

    if (target.source.kind != Kind.BILI) return null

    if (biliParts.size > 1) {
        val currentCid = target.item.version.trim()
        val curPartIdx =
            if (currentCid.isNotBlank()) {
                biliParts.indexOfFirst { it.version.trim() == currentCid }
            } else {
                if (biliParts.first().id == target.item.id) 0 else -1
            }
        if (curPartIdx in 0 until biliParts.lastIndex) {
            val activeCid = currentCid.ifBlank { biliParts[curPartIdx].version.trim() }
            val nextPart =
                biliParts.subList(curPartIdx + 1, biliParts.size).firstOrNull { cand ->
                    val candCid = cand.version.trim()
                    cand.id.isNotBlank() &&
                        ((candCid.isNotBlank() && candCid != activeCid) || cand.id != target.item.id)
                }
            if (nextPart != null) {
                return AutoNextCandidate(
                    entry = nextPart,
                    kind = AutoNextKind.BILI_PART,
                    countdownTitlePrefix = "即将播放下一 P",
                    preserveEpisodeQueue = false,
                )
            }
        }
    }

    if (biliSeasonEpisodes.size > 1) {
        val curSeasonIdx = biliSeasonEpisodes.indexOfFirst { it.id == target.item.id }
        if (curSeasonIdx in 0 until biliSeasonEpisodes.lastIndex) {
            val nextSeasonEp =
                biliSeasonEpisodes
                    .subList(curSeasonIdx + 1, biliSeasonEpisodes.size)
                    .firstOrNull { cand -> cand.id.isNotBlank() && cand.id != target.item.id }
            if (nextSeasonEp != null) {
                return AutoNextCandidate(
                    entry = nextSeasonEp,
                    kind = AutoNextKind.BILI_SEASON_EPISODE,
                    countdownTitlePrefix = "即将播放合集下一集",
                    preserveEpisodeQueue = false,
                )
            }
        }
    }

    val nextRelated =
        biliRelated.firstOrNull { cand ->
            cand.id.isNotBlank() && cand.id != target.item.id
        }
    if (nextRelated != null) {
        return AutoNextCandidate(
            entry = nextRelated,
            kind = AutoNextKind.BILI_RELATED,
            countdownTitlePrefix = "即将播放相关推荐",
            preserveEpisodeQueue = false,
        )
    }

    return null
}

fun digest(s: String, algorithm: String = "SHA-256") =
    MessageDigest.getInstance(algorithm).digest(s.toByteArray()).joinToString("") {
        "%02x".format(it)
    }

fun historyKey(vararg parts: String) = digest(parts.joinToString("") { "${it.length}:$it" })

data class History(
    val id: String,
    val version: String,
    val aid: String,
    val name: String,
    val parent: String,
    val key: String,
    val pos: Long,
    val title: String,
)

enum class CinemaEnvMode(val prefIndex: Int, val label: String) {
    PASSTHROUGH(0, "透视"),
    DIMMED(1, "柔暗"),
    PURE_BLACK(2, "纯黑影院");

    companion object {
        fun fromIndex(index: Int): CinemaEnvMode =
            entries.firstOrNull { it.prefIndex == index } ?: PASSTHROUGH
    }
}

fun resolveCinemaEnvMode(pureBlack: Boolean, envDim: Float): CinemaEnvMode =
    when {
        pureBlack -> CinemaEnvMode.PURE_BLACK
        envDim > 0.01f -> CinemaEnvMode.DIMMED
        else -> CinemaEnvMode.PASSTHROUGH
    }

data class Prefs(
    // --- Tier 2: Per-video persisted state (stored per `t.key`, never leaks across videos) ---
    val pos: Long = 0,
    val audio: String = "",
    val text: String = "",
    // --- Tier 1: Session-only state (ALWAYS reset / auto-detected on open, NEVER persisted) ---
    val mode: String = "2D",
    val swap: Boolean = false,
    val native: Boolean = false,
    val aspect: Int = 0,
    val delay: Float = 0f,
    val colorMap: Int = DEFAULT_COLOR_MAP_PREF,
    // 0 = auto-crop symmetric black bars ON, 1 = OFF (2D default OFF preserves 100% zero-copy P010 HDR passthrough)
    val autoCrop: Int = DEFAULT_AUTO_CROP_PREF,
    // Dedicated 3D MVC Blu-ray letterbox auto-crop (0 = ON default, 1 = OFF; resets on every open)
    val mvcAutoCrop: Int = DEFAULT_MVC_AUTO_CROP_PREF,
    // Fine stereo convergence / parallax comfort adjustment for PICO VideoComponent.setStereoDisparity
    // Safe micro-range [-MAX_SAFE_STEREO_DISPARITY, +MAX_SAFE_STEREO_DISPARITY] (±0.15f ≈ ±32 px/eye)
    val stereoDisparity: Float = 0f,
    // Playback rate (0.5x..2.5x, default 1.0x; never persisted, only carried in-memory across episode switches)
    val playSpeed: Float = 1.0f,
    // Real-time 2D-to-3D (B3110 native Mono2Stereo); Tier 1 session-only (always resets OFF on open)
    val aiStereoEnabled: Boolean = false,
    // --- Tier 3: Global persisted preferences (`GlobalCinemaPrefs`, shared across videos & restarts) ---
    val aiStereoFeatureEnabled: Boolean = false,
    val aiStereoStrength: Float = 0.50f,
    val size: Float = DEFAULT_SUBTITLE_SIZE_SP,
    val color: Int = 0,
    val outline: Boolean = true,
    val bg: Boolean = false,
    val height: Float = .1f,
    val dim: Float = DEFAULT_SUBTITLE_DIM,
    val depth: Float = 0f,
    val opacity: Float = 1f,
    val assRichRender: Boolean = true,
    val dm: Boolean = false,
    val dmMode: Int = 0,
    val dmPosition: Int = 0,
    val dmDepth: Float = 0f,
    val dmTilt: Float = 0f,
    val dmScale: Float = 1f,
    val dmAlpha: Float = .85f,
    val speed: Float = 1f,
    val area: Float = .5f,
    val dmDim: Float = 1f,
    val spatial: Int = 0,
    val feather: Int = 0,
    val glow: Float = 0f,
    val glowEnabled: Boolean = false,
    val envDim: Float = 0f,
    val envTint: Boolean = true,
    // Pure Black Void Cinema (single-stage opaque #000000 seal; globally persisted)
    val pureBlack: Boolean = false,
    // Stored as hide-flag (default false = hands VISIBLE) so Gson deserializing legacy prefs defaults to visible hands
    val pureBlackHideHands: Boolean = false,
    // Unified CinemaScenePlugin SPI persistence (replaces per-theater hardcoded flags; "" derives from legacy pureBlack/envDim)
    val activeSceneId: String = "",
    val sceneParams: Map<String, Map<String, String>> = emptyMap(),
    // Movie & timeline dynamic scene director master toggle (Tier 3 global pref, default true)
    val sceneDirectorEnabled: Boolean = true,
    val corner: Int = 0,
    // Auto-advance to the next TV episode after a short countdown when current episode finishes
    val autoPlayNext: Boolean = true,
    // Auto-pause playback when headset is removed / screen turns off (Tier 3 global pref, default true)
    val autoPauseOnDoff: Boolean = true,
    // Dedicated spatial Cinema window (Tier 3 global pref, default true; falls back to single window when false)
    val separateCinemaWindow: Boolean = true,
    // Default spatial placement for Browse window when summoned during independent Cinema playback
    val browseWindowPlacement: String = DEFAULT_BROWSE_WINDOW_PLACEMENT,
    // Bilibili VOD one-tap dual-wing mode (Left = Detail/Playlist, Right = Comments; Tier 3 persisted across videos)
    val biliDualWings: Boolean = false,
    // Plugin VOD one-tap dual-wing mode (Left = Detail/Related, Right = Comments; Tier 3 persisted across videos)
    val pluginDualWings: Boolean = false,
    // Spatial screen shortcut gestures (Tier 3 global prefs, persisted via GlobalCinemaPrefs)
    val gestureHudPosition: Int = GestureHudPosition.BELOW_SCREEN.prefValue,
    val gestureDoubleTapPlayPause: Boolean = true,
    val gestureLongPressSpeed: Float = DEFAULT_GESTURE_LONG_PRESS_SPEED,
    val gestureHorizontalScrub: Boolean = true,
    val gestureLongPressDelayMs: Int = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
    val gestureScrubMode: Int = GestureScrubMode.ADAPTIVE.prefValue,
    val gestureScrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
    val gestureDoubleTapWindowMs: Int = GestureDoubleTapWindow.STANDARD.windowMs,
    val gestureSpeedBreakoutMode: Int = GestureSpeedBreakoutMode.STANDARD.prefValue,
    val gesturePersistentPauseHud: Boolean = true,
)

enum class GestureHudPosition(val prefValue: Int, val label: String) {
    BELOW_SCREEN(0, "银幕下方"),
    ABOVE_SCREEN(1, "银幕上方"),
    CENTER_SCREEN(2, "银幕中央");

    companion object {
        fun fromPref(value: Int): GestureHudPosition =
            entries.firstOrNull { it.prefValue == value } ?: BELOW_SCREEN
    }
}

enum class GestureScrubMode(val prefValue: Int, val label: String) {
    ADAPTIVE(0, "自适应变速"),
    FULL_DURATION(1, "全片比例");

    companion object {
        fun fromPref(value: Int): GestureScrubMode =
            entries.firstOrNull { it.prefValue == value } ?: ADAPTIVE
    }
}

enum class GestureDoubleTapWindow(val windowMs: Int, val label: String) {
    FAST(180, "敏捷 0.18s"),
    STANDARD(230, "标准 0.23s"),
    RELAXED(320, "宽松 0.32s");

    companion object {
        fun fromPref(value: Int): GestureDoubleTapWindow =
            entries.firstOrNull { it.windowMs == value } ?: STANDARD
    }
}

enum class GestureSpeedBreakoutMode(
    val prefValue: Int,
    val label: String,
    val thresholdDp: Float,
) {
    OFF(0, "关闭", 0f),
    STANDARD(1, "标准", 52f),
    GUARDED(2, "防误触", 80f);

    companion object {
        fun fromPref(value: Int): GestureSpeedBreakoutMode =
            entries.firstOrNull { it.prefValue == value } ?: STANDARD
    }
}

const val DEFAULT_GESTURE_LONG_PRESS_SPEED = 2.0f
val GESTURE_LONG_PRESS_SPEED_OPTIONS = listOf(0f, 1.5f, 2.0f, 2.5f, 3.0f)

const val DEFAULT_GESTURE_LONG_PRESS_DELAY_MS = 350
const val MIN_GESTURE_LONG_PRESS_DELAY_MS = 200
const val MAX_GESTURE_LONG_PRESS_DELAY_MS = 700
const val GESTURE_LONG_PRESS_DELAY_STEP_MS = 50

const val DEFAULT_GESTURE_SCRUB_SENSITIVITY = 1.0f
const val MIN_GESTURE_SCRUB_SENSITIVITY = 0.5f
const val MAX_GESTURE_SCRUB_SENSITIVITY = 3.0f
const val GESTURE_SCRUB_SENSITIVITY_STEP = 0.1f

const val DEFAULT_GESTURE_DOUBLE_TAP_WINDOW_MS = 230

/**
 * Normalizes persisted long-press temporary speed preference to `{0f (OFF), 1.5f, 2.0f, 2.5f, 3.0f}`.
 * Non-finite or negative values fall back to [DEFAULT_GESTURE_LONG_PRESS_SPEED] (`2.0f`),
 * while explicit `0f` cleanly disables long-press temporary speed.
 */
fun sanitizeGestureLongPressSpeed(raw: Float): Float {
    if (!raw.isFinite() || raw < -0.01f) return DEFAULT_GESTURE_LONG_PRESS_SPEED
    if (raw <= 0.1f) return 0f
    return when {
        raw < 1.75f -> 1.5f
        raw < 2.25f -> 2.0f
        raw < 2.75f -> 2.5f
        else -> 3.0f
    }
}

/**
 * Normalizes long-press trigger delay to `[200, 700]` ms in `50` ms steps (`<= 0` falls back to
 * [DEFAULT_GESTURE_LONG_PRESS_DELAY_MS] `350` ms for legacy Gson compatibility).
 */
fun sanitizeGestureLongPressDelayMs(raw: Int): Int {
    if (raw <= 0) return DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
    val clamped = raw.coerceIn(MIN_GESTURE_LONG_PRESS_DELAY_MS, MAX_GESTURE_LONG_PRESS_DELAY_MS)
    val snapped =
        kotlin.math.round(clamped / GESTURE_LONG_PRESS_DELAY_STEP_MS.toFloat()).toInt() *
            GESTURE_LONG_PRESS_DELAY_STEP_MS
    return snapped.coerceIn(MIN_GESTURE_LONG_PRESS_DELAY_MS, MAX_GESTURE_LONG_PRESS_DELAY_MS)
}

/**
 * Normalizes horizontal scrub sensitivity to `[0.5f, 3.0f]` in `0.1f` steps (`<= 0f` or non-finite
 * falls back to [DEFAULT_GESTURE_SCRUB_SENSITIVITY] `1.0f` for legacy Gson compatibility).
 */
fun sanitizeGestureScrubSensitivity(raw: Float): Float {
    if (!raw.isFinite() || raw <= 0f) return DEFAULT_GESTURE_SCRUB_SENSITIVITY
    val clamped = raw.coerceIn(MIN_GESTURE_SCRUB_SENSITIVITY, MAX_GESTURE_SCRUB_SENSITIVITY)
    return (kotlin.math.round(clamped * 10f) / 10f).coerceIn(
        MIN_GESTURE_SCRUB_SENSITIVITY,
        MAX_GESTURE_SCRUB_SENSITIVITY,
    )
}

fun sanitizeGestureDoubleTapWindowMs(raw: Int): Int =
    GestureDoubleTapWindow.fromPref(raw).windowMs

fun sanitizeGestureSpeedBreakoutMode(raw: Int): Int =
    GestureSpeedBreakoutMode.fromPref(raw).prefValue

/** Returns `true` when any gesture feel fine-tuning control differs from factory defaults. */
fun hasCustomGestureFeel(
    longPressDelayMs: Int,
    scrubMode: GestureScrubMode,
    scrubSensitivity: Float,
    doubleTapWindow: GestureDoubleTapWindow,
    speedBreakoutMode: GestureSpeedBreakoutMode,
    persistentPauseHud: Boolean = true,
): Boolean =
    sanitizeGestureLongPressDelayMs(longPressDelayMs) != DEFAULT_GESTURE_LONG_PRESS_DELAY_MS ||
        scrubMode != GestureScrubMode.ADAPTIVE ||
        kotlin.math.abs(sanitizeGestureScrubSensitivity(scrubSensitivity) - DEFAULT_GESTURE_SCRUB_SENSITIVITY) > 0.01f ||
        doubleTapWindow != GestureDoubleTapWindow.STANDARD ||
        speedBreakoutMode != GestureSpeedBreakoutMode.STANDARD ||
        !persistentPauseHud

/**
 * Resolves effective playback rate combining session [baseSpeed] (`0.5x..2.5x`) and an optional
 * active long-press temporary boost (`1.5x / 2.0x / 2.5x / 3.0x`) without mutating persisted/session speed.
 */
fun resolveEffectivePlaybackSpeed(baseSpeed: Float, tempBoostSpeed: Float?): Float {
    if (tempBoostSpeed != null && tempBoostSpeed.isFinite() && tempBoostSpeed > 0.1f) {
        return tempBoostSpeed.coerceIn(0.5f, 3.0f)
    }
    return sanitizePlaybackSpeed(baseSpeed)
}

const val DEFAULT_COLOR_MAP_PREF = 2 // ColorMappingMode.PASSTHROUGH.prefValue
const val SQUARE_CORNER_LEVEL = 3 // 0–2 are the existing rounded presets; 3 is explicit 90° square screen.
const val DEFAULT_AUTO_CROP_PREF = 1 // 1 = OFF (guarantees default 100% zero-copy P010 HDR passthrough)
const val DEFAULT_MVC_AUTO_CROP_PREF = 0 // 0 = ON (crops baked-in 2.39:1 Blu-ray bars for 3D MVC)
const val DEFAULT_SUBTITLE_SIZE_SP = 34f // Crisp cinema subtitle size matching PICO OS 6 system cinema
const val DEFAULT_SUBTITLE_DIM = 0.96f // Luminous pure-white default (replacing dim 0.70 gray)
const val CURRENT_SUBTITLE_STYLE_VERSION = 1
const val DEFAULT_BROWSE_WINDOW_PLACEMENT = "right"
private val VALID_BROWSE_WINDOW_PLACEMENTS = setOf("right", "left", "bottom", "top")

/** Normalizes persisted Browse window placement to one of the 4 non-occluding directions (`right` default). */
fun sanitizeBrowseWindowPlacement(raw: String?): String {
    val norm = raw?.trim()?.lowercase().orEmpty()
    return if (norm in VALID_BROWSE_WINDOW_PLACEMENTS) norm else DEFAULT_BROWSE_WINDOW_PLACEMENT
}

/**
 * Tier 2 per-video persisted record stored under `t.key`.
 * Strictly persists ONLY resume position and selected audio/subtitle tracks (`pos`, `audio`, `text`).
 * All Tier 1 session-only overrides and Tier 3 global preferences are omitted.
 */
data class PersistedVideoPrefs(
    val pos: Long = 0L,
    val audio: String = "",
    val text: String = "",
)

fun extractPersistedVideoPrefs(p: Prefs): PersistedVideoPrefs =
    PersistedVideoPrefs(
        pos = p.pos.coerceAtLeast(0L),
        audio = p.audio,
        text = p.text,
    )

val PLAYBACK_SPEED_PRESETS = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

fun sanitizePlaybackSpeed(raw: Float): Float {
    if (!raw.isFinite() || raw <= 0.1f) return 1.0f
    return raw.coerceIn(0.5f, 2.5f)
}

/**
 * Safe PICO OS 6 VideoComponent.setStereoDisparity comfort bound.
 * Measured on PICO 6.3.1 spatial compositor: 1.0 unit ≈ 214 px per-eye horizontal offset,
 * so ±0.15f spans ±32 px/eye (±64 px binocular convergence, ~±3% of active screen width)
 * without ever shifting the cinema frame off-center or colliding with floating side drawers.
 */
const val MAX_SAFE_STEREO_DISPARITY = 0.15f

fun sanitizeStereoDisparity(raw: Float): Float {
    if (!raw.isFinite()) return 0f
    if (kotlin.math.abs(raw) > 0.5f) return 0f
    val clamped = raw.coerceIn(-MAX_SAFE_STEREO_DISPARITY, MAX_SAFE_STEREO_DISPARITY)
    return if (kotlin.math.abs(clamped) < 0.008f) 0f else clamped
}

/**
 * Strips ALL Tier 1 session-only overrides (and deprecated `native`) before per-video persistence,
 * keeping strictly Tier 2 per-video fields (`pos`, `audio`, `text`) with all Tier 1 fields reset.
 */
fun sanitizePrefsForPersistence(p: Prefs): Prefs =
    Prefs(
        pos = p.pos.coerceAtLeast(0L),
        audio = p.audio,
        text = p.text,
    )

/**
 * Resolves effective automatic black-bar crop state:
 * - 3D Blu-ray MVC (`isMvc3d == true`): controlled by `mvcAutoCrop` (default ON = 0, zero HDR cost).
 * - 2D / non-MVC Media3: controlled by `autoCrop` (default OFF = 1 to preserve 100% zero-copy P010 HDR).
 */
fun isAutoCropEnabledForMode(p: Prefs, isMvc3d: Boolean): Boolean =
    if (isMvc3d) p.mvcAutoCrop == 0 else p.autoCrop == 0

/** Human-friendly Chinese labels for non-MVC 3D stereo layout modes (replacing opaque HSBS/FSBS/HOU/FOU). */
data class StereoLayoutOption(
    val modeKey: String,
    val label: String,
    val shortTag: String,
)

val NON_MVC_STEREO_LAYOUT_OPTIONS =
    listOf(
        StereoLayoutOption("2D", "2D", "2D"),
        StereoLayoutOption("HSBS", "左右半宽", "3D 左右半宽"),
        StereoLayoutOption("FSBS", "左右全宽", "3D 左右全宽"),
        StereoLayoutOption("HOU", "上下半高", "3D 上下半高"),
        StereoLayoutOption("FOU", "上下全高", "3D 上下全高"),
    )

fun stereoModeDisplayLabel(modeKey: String): String =
    when (modeKey) {
        "3D MVC" -> "3D MVC"
        else -> NON_MVC_STEREO_LAYOUT_OPTIONS.firstOrNull { it.modeKey == modeKey }?.label ?: "2D"
    }

/** Extensible spatial cinema scene descriptor driving the bottom Scene Popover & Screen drawer. */
data class CinemaSceneDescriptor(
    val id: String,
    val mode: CinemaEnvMode,
    val title: String,
    val subtitle: String,
)

val CINEMA_SCENE_CATALOG =
    listOf(
        CinemaSceneDescriptor("passthrough", CinemaEnvMode.PASSTHROUGH, "透视", "真实空间"),
        CinemaSceneDescriptor("dimmed", CinemaEnvMode.DIMMED, "柔暗", "沉浸压暗"),
        CinemaSceneDescriptor("pure_black", CinemaEnvMode.PURE_BLACK, "纯黑影院", "无光虚空"),
    )

/** Per-open automatic 3D stereo layout & eye-order detection result (never persisted). */
data class StereoAutoDetect(
    val mode: String,
    val swapEyes: Boolean,
    val autoRightFirst: Boolean,
    val detectedFromMetadata: Boolean,
)

private val STEREO_FSBS_REGEX =
    Regex("""(?i)(?:^|[^a-z0-9])(f[-_. ]?sbs|full[-_. ]?sbs|sbs[-_. ]?full|3d[-_. ]?fsbs)(?:$|[^a-z0-9])""")
private val STEREO_HSBS_REGEX =
    Regex("""(?i)(?:^|[^a-z0-9])(h[-_. ]?sbs|half[-_. ]?sbs|sbs[-_. ]?half|3d[-_. ]?hsbs|3d[-_. ]?sbs|sbs[-_. ]?3d|sbs)(?:$|[^a-z0-9])""")
private val STEREO_FOU_REGEX =
    Regex("""(?i)(?:^|[^a-z0-9])(f[-_. ]?ou|f[-_. ]?tab|full[-_. ]?(?:ou|tb|tab)|3d[-_. ]?fou)(?:$|[^a-z0-9])""")
private val STEREO_HOU_REGEX =
    Regex("""(?i)(?:^|[^a-z0-9])(h[-_. ]?ou|h[-_. ]?tab|half[-_. ]?(?:ou|tb|tab)|3d[-_. ]?(?:hou|ou|tb|tab)|(?:ou|tab)[-_. ]?3d|htab)(?:$|[^a-z0-9])""")
private val STEREO_RL_REGEX =
    Regex("""(?i)(?:^|[^a-z0-9])(rl|r-l|right[-_. ]?left|right[-_. ]?first|(?:h|f)?(?:sbs|ou|tab)[-_. ]?r)(?:$|[^a-z0-9])""")

/**
 * Automatically detects 3D layout and eye order every time a video opens:
 * - 3D Blu-ray MVC discs: always authoritative from MPLS `mvc_base_view_r_flag` (`swapEyes = false`).
 * - Non-MVC 3D videos: detects FSBS/HSBS/FOU/HOU from filename/tags or container `stereoMode`
 *   (Media3 C.STEREO_MODE_LEFT_RIGHT=2, C.STEREO_MODE_TOP_BOTTOM=1) and detects RL (Right-First).
 */
fun detectStereoOnOpen(
    isMvc3d: Boolean,
    name: String,
    url: String = "",
    tags: List<String> = emptyList(),
    containerStereoMode: Int = -1,
    videoWidth: Int = 0,
    videoHeight: Int = 0,
    seiLayout: String? = null,
    seiRightFirst: Boolean = false,
): StereoAutoDetect {
    if (isMvc3d) {
        return StereoAutoDetect(
            mode = "3D MVC",
            swapEyes = false,
            autoRightFirst = false,
            detectedFromMetadata = true,
        )
    }
    val rawPath = url.substringBefore('?')
    val decodedLeaf =
        runCatching { java.net.URLDecoder.decode(rawPath.substringAfterLast('/'), "UTF-8") }
            .getOrDefault(rawPath.substringAfterLast('/'))
    val haystack = listOf(name, decodedLeaf, tags.joinToString(" ")).joinToString(" ")
    val aspect = if (videoWidth > 0 && videoHeight > 0) videoWidth.toFloat() / videoHeight else 0f

    val validSeiLayout = seiLayout?.takeIf { it in setOf("HSBS", "FSBS", "HOU", "FOU") }
    val mode =
        when {
            validSeiLayout != null -> validSeiLayout
            STEREO_FSBS_REGEX.containsMatchIn(haystack) -> "FSBS"
            STEREO_HSBS_REGEX.containsMatchIn(haystack) -> "HSBS"
            STEREO_FOU_REGEX.containsMatchIn(haystack) -> "FOU"
            STEREO_HOU_REGEX.containsMatchIn(haystack) -> "HOU"
            containerStereoMode == 2 -> if (aspect >= 2.8f) "FSBS" else "HSBS"
            containerStereoMode == 1 -> if (aspect in 0.2f..1.1f) "FOU" else "HOU"
            else -> "2D"
        }
    val rightFirst =
        mode != "2D" &&
            (if (validSeiLayout != null) seiRightFirst else STEREO_RL_REGEX.containsMatchIn(haystack))
    return StereoAutoDetect(
        mode = mode,
        swapEyes = rightFirst,
        autoRightFirst = rightFirst,
        detectedFromMetadata = mode != "2D",
    )
}

/**
 * Tier 3 global spatial cinema preferences persisted across all videos and cold restarts:
 * - Spatial atmosphere & screen look: `pureBlack`, `pureBlackHideHands`, `envDim`, `envTint`,
 *   `feather`, `glowEnabled`, `glow`, `corner`
 * - Spatial audio & series habit: `spatial`, `autoPlayNext`
 * - Subtitle appearance: `size`, `color`, `outline`, `bg`, `height`, `dim`, `depth`, `opacity`, `assRichRender`
 * - Bilibili danmaku preferences: `dmMode`, `dmScale`, `dmAlpha`, `speed`, `dmDim`, `biliArea`, `biliDm`
 *
 * Tier 1 session-only controls (`colorMap`, `autoCrop`, `mvcAutoCrop`, `aspect`, `mode`, `swap`,
 * `stereoDisparity`, `delay`, `playSpeed`, `native`) are NEVER persisted here; legacy JSON keys
 * are ignored on deserialization and removed on rewrite.
 */
enum class DanmakuPosition(val prefValue: Int, val label: String) {
    ON_SCREEN(0, "银幕内"),
    ABOVE_SCREEN(1, "银幕上方");

    companion object {
        fun fromPref(value: Int): DanmakuPosition =
            entries.firstOrNull { it.prefValue == value } ?: ON_SCREEN
    }
}

/**
 * Minimum +Z elevation (dp) keeping subtitles cleanly ahead of both `videoEntity` (`z = 0.0000 m`,
 * `depthWrite = true` in default opaque mode) and `vignetteEntity` (`z = +0.0015 m`) to eliminate
 * PICO OS 6.4.0+ coplanar Z-fighting (`3 dp ≈ 2.4 mm`, `< 0.0006 D` at 2 m viewing distance).
 */
const val CAPTION_ANTI_Z_FIGHT_FLOOR_DP = 3f

/**
 * Minimum +Z elevation (dp) for on-screen Bilibili danmaku (`2.5 dp ≈ 2.0 mm`): cleanly ahead of
 * `videoEntity` and `vignetteEntity` while remaining `0.5 dp` behind subtitles so subtitles always
 * layer above danmaku with zero inter-layer Z-fighting.
 */
const val ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP = 2.5f

/**
 * Resolves subtitle Z-offset in dp:
 * - 2D videos always sit at [CAPTION_ANTI_Z_FIGHT_FLOOR_DP] (`3 dp`), ignoring 3D `userDepthDp`.
 * - 3D stereo videos apply the user's explicit depth clamped to `[CAPTION_ANTI_Z_FIGHT_FLOOR_DP, 48 dp]`.
 */
fun resolveCaptionZOffsetDp(isStereo3d: Boolean, userDepthDp: Float): Float {
    if (!isStereo3d) return CAPTION_ANTI_Z_FIGHT_FLOOR_DP
    return (if (userDepthDp.isFinite()) userDepthDp else 0f)
        .coerceIn(CAPTION_ANTI_Z_FIGHT_FLOOR_DP, 48f)
}

/**
 * Resolves independent Bilibili danmaku Z-offset in dp (`0..24 dp`, default `0 dp` coplanar with
 * the video plane), fully decoupled from 3D movie subtitle `Prefs.depth`.
 * Used by above-screen Augment placement, slider state, and `SpatialGestureHud` avoidance.
 */
fun resolveDanmakuZOffsetDp(dmDepthDp: Float): Float =
    if (dmDepthDp.isFinite()) dmDepthDp.coerceIn(0f, 24f) else 0f

/**
 * Resolves on-screen Bilibili danmaku Z-offset in dp, enforcing
 * [ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP] (`2.5 dp`) while preserving user depths up to `24 dp`.
 */
fun resolveOnScreenDanmakuZOffsetDp(dmDepthDp: Float): Float =
    resolveDanmakuZOffsetDp(dmDepthDp).coerceAtLeast(ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP)

/**
 * Resolves overhead tilt angle in degrees (`0°..35°`, default `0°` vertical & coplanar with screen)
 * for above-screen floating danmaku so users who want a downward-angled canopy can dial it in.
 */
fun resolveDanmakuTiltDeg(dmTiltDeg: Float): Float =
    if (dmTiltDeg.isFinite()) dmTiltDeg.coerceIn(0f, 35f) else 0f

data class GlobalCinemaPrefs(
    val size: Float = DEFAULT_SUBTITLE_SIZE_SP,
    val color: Int = 0,
    val outline: Boolean = true,
    val bg: Boolean = false,
    val height: Float = .1f,
    val dim: Float = DEFAULT_SUBTITLE_DIM,
    val depth: Float = 0f,
    val opacity: Float = 1f,
    val dmAlpha: Float = .85f,
    val speed: Float = 1f,
    val dmDim: Float = 1f,
    val spatial: Int = 0,
    val feather: Int = 0,
    val glow: Float = 0f,
    val glowEnabled: Boolean = false,
    val envDim: Float = 0f,
    val envTint: Boolean = true,
    val pureBlack: Boolean = false,
    val pureBlackHideHands: Boolean = false,
    val activeSceneId: String = "",
    val sceneParams: Map<String, Map<String, String>> = emptyMap(),
    val sceneDirectorEnabled: Boolean = true,
    val corner: Int = 0,
    val dmMode: Int = 0,
    val dmPosition: Int = 0,
    val dmDepth: Float = 0f,
    val dmTilt: Float = 0f,
    val dmScale: Float = 1f,
    val biliArea: Float? = null,
    val biliDm: Boolean? = null,
    val autoPlayNext: Boolean = true,
    val assRichRender: Boolean = true,
    val autoPauseOnDoff: Boolean = true,
    val subtitleStyleVersion: Int = CURRENT_SUBTITLE_STYLE_VERSION,
    val aiStereoFeatureEnabled: Boolean = false,
    val aiStereoStrength: Float = 0.50f,
    val separateCinemaWindow: Boolean = true,
    val browseWindowPlacement: String = DEFAULT_BROWSE_WINDOW_PLACEMENT,
    val biliDualWings: Boolean = false,
    val pluginDualWings: Boolean = false,
    val gestureHudPosition: Int = GestureHudPosition.BELOW_SCREEN.prefValue,
    val gestureDoubleTapPlayPause: Boolean = true,
    val gestureLongPressSpeed: Float = DEFAULT_GESTURE_LONG_PRESS_SPEED,
    val gestureHorizontalScrub: Boolean = true,
    val gestureLongPressDelayMs: Int = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
    val gestureScrubMode: Int = GestureScrubMode.ADAPTIVE.prefValue,
    val gestureScrubSensitivity: Float = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
    val gestureDoubleTapWindowMs: Int = GestureDoubleTapWindow.STANDARD.windowMs,
    val gestureSpeedBreakoutMode: Int = GestureSpeedBreakoutMode.STANDARD.prefValue,
    val gesturePersistentPauseHud: Boolean = true,
)

/**
 * Backward-compatible Gson parser for `GlobalCinemaPrefs`.
 * Guarantees newly introduced default-`true` flags (such as `autoPauseOnDoff`) stay `true`
 * when deserializing legacy JSON saved by older app versions (or explicit `null`), and smoothly
 * upgrades untouched legacy subtitle defaults (`dim = 0.7`, `size = 28`) to crisp cinema defaults
 * (`dim = 0.96`, `size = 34`) without overriding custom user settings.
 */
fun parseGlobalCinemaPrefsJson(
    raw: String,
    gson: com.google.gson.Gson = com.google.gson.Gson(),
): GlobalCinemaPrefs? {
    if (raw.isBlank()) return null
    val jsonObj =
        runCatching { com.google.gson.JsonParser.parseString(raw).asJsonObject }.getOrNull()
            ?: return null
    val parsed =
        runCatching { gson.fromJson(jsonObj, GlobalCinemaPrefs::class.java) }.getOrNull()
            ?: return null
    val rawStyleVer =
        if (jsonObj.has("subtitleStyleVersion") && !jsonObj.get("subtitleStyleVersion").isJsonNull)
            parsed.subtitleStyleVersion
        else 0
    val hasDim = jsonObj.has("dim") && !jsonObj.get("dim").isJsonNull
    val hasSize = jsonObj.has("size") && !jsonObj.get("size").isJsonNull
    val upgradedDim =
        when {
            !hasDim -> DEFAULT_SUBTITLE_DIM
            rawStyleVer < CURRENT_SUBTITLE_STYLE_VERSION && kotlin.math.abs(parsed.dim - 0.7f) < 0.015f ->
                DEFAULT_SUBTITLE_DIM
            else -> parsed.dim
        }
    val upgradedSize =
        when {
            !hasSize -> DEFAULT_SUBTITLE_SIZE_SP
            rawStyleVer < CURRENT_SUBTITLE_STYLE_VERSION && kotlin.math.abs(parsed.size - 28f) < 0.5f ->
                DEFAULT_SUBTITLE_SIZE_SP
            else -> parsed.size
        }
    val rawSceneParams =
        runCatching {
            val spObj = jsonObj.get("sceneParams")?.takeIf { it.isJsonObject }?.asJsonObject
            if (spObj != null) {
                val out = LinkedHashMap<String, Map<String, String>>()
                for ((sceneKey, sceneEl) in spObj.entrySet()) {
                    val innerObj = sceneEl?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                    val innerMap = LinkedHashMap<String, String>()
                    for ((k, v) in innerObj.entrySet()) {
                        if (v != null && !v.isJsonNull) {
                            runCatching { v.asString }.getOrNull()?.let { innerMap[k] = it }
                        }
                    }
                    if (innerMap.isNotEmpty()) {
                        out[dev.njzy.purevideo.core.scene.normalizeSceneId(sceneKey)] = innerMap
                    }
                }
                out
            } else emptyMap()
        }.getOrDefault(emptyMap())
    val hasExplicitActiveScene =
        jsonObj.has("activeSceneId") &&
            !jsonObj.get("activeSceneId").isJsonNull &&
            runCatching { jsonObj.get("activeSceneId").asString.isNotBlank() }.getOrDefault(false)
    val migratedSceneParams = LinkedHashMap(rawSceneParams)
    val resolvedActiveSceneId =
        if (hasExplicitActiveScene) {
            dev.njzy.purevideo.core.scene.normalizeSceneId(jsonObj.get("activeSceneId").asString)
        } else {
            // Backward compatibility for legacy JSON saved before CinemaScenePlugin SPI:
            // never promote legacy pureBlack-only prefs into a Stage theater; map legacy fields losslessly.
            val legacyGrandCinema =
                parsed.pureBlack &&
                    jsonObj.has("grandCinema") &&
                    !jsonObj.get("grandCinema").isJsonNull &&
                    runCatching { jsonObj.get("grandCinema").asBoolean }.getOrDefault(false)
            if (legacyGrandCinema) {
                val rowIdx =
                    if (jsonObj.has("cinemaRow") && !jsonObj.get("cinemaRow").isJsonNull)
                        runCatching { jsonObj.get("cinemaRow").asInt }.getOrDefault(1)
                    else 1
                val balcony =
                    jsonObj.has("cinemaBalcony") &&
                        !jsonObj.get("cinemaBalcony").isJsonNull &&
                        runCatching { jsonObj.get("cinemaBalcony").asBoolean }.getOrDefault(false)
                val dynLight =
                    if (jsonObj.has("dynamicCinemaLight") && !jsonObj.get("dynamicCinemaLight").isJsonNull)
                        runCatching { jsonObj.get("dynamicCinemaLight").asBoolean }.getOrDefault(true)
                    else true
                val rowValue = when (rowIdx) { 0 -> "front"; 2 -> "back"; else -> "middle" }
                migratedSceneParams.putIfAbsent(
                    dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA,
                    mapOf(
                        "row" to rowValue,
                        "level" to if (balcony) "balcony" else "floor",
                        "dynamic_light" to dynLight.toString(),
                        dev.njzy.purevideo.core.scene.PARAM_SHOW_HANDS to (!parsed.pureBlackHideHands).toString(),
                    ),
                )
                dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
            } else {
                when (resolveCinemaEnvMode(parsed.pureBlack, parsed.envDim)) {
                    CinemaEnvMode.PURE_BLACK -> {
                        migratedSceneParams.putIfAbsent(
                            dev.njzy.purevideo.core.scene.SCENE_ID_PURE_BLACK,
                            mapOf(dev.njzy.purevideo.core.scene.PARAM_SHOW_HANDS to (!parsed.pureBlackHideHands).toString()),
                        )
                        dev.njzy.purevideo.core.scene.SCENE_ID_PURE_BLACK
                    }
                    CinemaEnvMode.DIMMED -> {
                        val safeDim = clampFinite(parsed.envDim, 0.60f, 0.05f, 0.90f)
                        val safeTint =
                            if (jsonObj.has("envTint") && !jsonObj.get("envTint").isJsonNull)
                                parsed.envTint
                            else true
                        migratedSceneParams.putIfAbsent(
                            dev.njzy.purevideo.core.scene.SCENE_ID_DIMMED,
                            mapOf(
                                dev.njzy.purevideo.core.scene.PARAM_DIM_LEVEL to String.format(java.util.Locale.US, "%.4f", safeDim).trimEnd('0').trimEnd('.'),
                                dev.njzy.purevideo.core.scene.PARAM_DIM_TINT to safeTint.toString(),
                            ),
                        )
                        dev.njzy.purevideo.core.scene.SCENE_ID_DIMMED
                    }
                    CinemaEnvMode.PASSTHROUGH -> dev.njzy.purevideo.core.scene.SCENE_ID_PASSTHROUGH
                }
            }
        }
    val resolved =
        parsed.copy(
            size = upgradedSize,
            dim = upgradedDim,
            subtitleStyleVersion = CURRENT_SUBTITLE_STYLE_VERSION,
            activeSceneId = resolvedActiveSceneId,
            sceneParams = migratedSceneParams,
            sceneDirectorEnabled =
                if (jsonObj.has("sceneDirectorEnabled") && !jsonObj.get("sceneDirectorEnabled").isJsonNull)
                    parsed.sceneDirectorEnabled
                else true,
            dmAlpha =
                if (jsonObj.has("dmAlpha") && !jsonObj.get("dmAlpha").isJsonNull)
                    parsed.dmAlpha
                else 0.85f,
            dmDim =
                if (jsonObj.has("dmDim") && !jsonObj.get("dmDim").isJsonNull)
                    parsed.dmDim
                else 1.0f,
            dmTilt =
                if (jsonObj.has("dmTilt") && !jsonObj.get("dmTilt").isJsonNull)
                    parsed.dmTilt
                else 0f,
            autoPauseOnDoff =
                if (jsonObj.has("autoPauseOnDoff") && !jsonObj.get("autoPauseOnDoff").isJsonNull)
                    parsed.autoPauseOnDoff
                else true,
            aiStereoFeatureEnabled =
                if (jsonObj.has("aiStereoFeatureEnabled") && !jsonObj.get("aiStereoFeatureEnabled").isJsonNull)
                    parsed.aiStereoFeatureEnabled
                else false,
            aiStereoStrength =
                if (jsonObj.has("aiStereoStrength") && !jsonObj.get("aiStereoStrength").isJsonNull)
                    parsed.aiStereoStrength
                else 0.50f,
            separateCinemaWindow =
                if (jsonObj.has("separateCinemaWindow") && !jsonObj.get("separateCinemaWindow").isJsonNull)
                    parsed.separateCinemaWindow
                else true,
            browseWindowPlacement =
                if (jsonObj.has("browseWindowPlacement") && !jsonObj.get("browseWindowPlacement").isJsonNull)
                    sanitizeBrowseWindowPlacement(parsed.browseWindowPlacement)
                else DEFAULT_BROWSE_WINDOW_PLACEMENT,
            biliDualWings =
                if (jsonObj.has("biliDualWings") && !jsonObj.get("biliDualWings").isJsonNull)
                    parsed.biliDualWings
                else false,
            pluginDualWings =
                if (jsonObj.has("pluginDualWings") && !jsonObj.get("pluginDualWings").isJsonNull)
                    parsed.pluginDualWings
                else false,
            gestureHudPosition =
                if (jsonObj.has("gestureHudPosition") && !jsonObj.get("gestureHudPosition").isJsonNull)
                    GestureHudPosition.fromPref(parsed.gestureHudPosition).prefValue
                else GestureHudPosition.BELOW_SCREEN.prefValue,
            gestureDoubleTapPlayPause =
                if (jsonObj.has("gestureDoubleTapPlayPause") && !jsonObj.get("gestureDoubleTapPlayPause").isJsonNull)
                    parsed.gestureDoubleTapPlayPause
                else true,
            gestureLongPressSpeed =
                if (jsonObj.has("gestureLongPressSpeed") && !jsonObj.get("gestureLongPressSpeed").isJsonNull)
                    sanitizeGestureLongPressSpeed(parsed.gestureLongPressSpeed)
                else DEFAULT_GESTURE_LONG_PRESS_SPEED,
            gestureHorizontalScrub =
                if (jsonObj.has("gestureHorizontalScrub") && !jsonObj.get("gestureHorizontalScrub").isJsonNull)
                    parsed.gestureHorizontalScrub
                else true,
            gestureLongPressDelayMs =
                if (jsonObj.has("gestureLongPressDelayMs") && !jsonObj.get("gestureLongPressDelayMs").isJsonNull)
                    sanitizeGestureLongPressDelayMs(parsed.gestureLongPressDelayMs)
                else DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
            gestureScrubMode =
                if (jsonObj.has("gestureScrubMode") && !jsonObj.get("gestureScrubMode").isJsonNull)
                    GestureScrubMode.fromPref(parsed.gestureScrubMode).prefValue
                else GestureScrubMode.ADAPTIVE.prefValue,
            gestureScrubSensitivity =
                if (jsonObj.has("gestureScrubSensitivity") && !jsonObj.get("gestureScrubSensitivity").isJsonNull)
                    sanitizeGestureScrubSensitivity(parsed.gestureScrubSensitivity)
                else DEFAULT_GESTURE_SCRUB_SENSITIVITY,
            gestureDoubleTapWindowMs =
                if (jsonObj.has("gestureDoubleTapWindowMs") && !jsonObj.get("gestureDoubleTapWindowMs").isJsonNull)
                    sanitizeGestureDoubleTapWindowMs(parsed.gestureDoubleTapWindowMs)
                else GestureDoubleTapWindow.STANDARD.windowMs,
            gestureSpeedBreakoutMode =
                if (jsonObj.has("gestureSpeedBreakoutMode") && !jsonObj.get("gestureSpeedBreakoutMode").isJsonNull)
                    sanitizeGestureSpeedBreakoutMode(parsed.gestureSpeedBreakoutMode)
                else GestureSpeedBreakoutMode.STANDARD.prefValue,
            gesturePersistentPauseHud =
                if (jsonObj.has("gesturePersistentPauseHud") && !jsonObj.get("gesturePersistentPauseHud").isJsonNull)
                    parsed.gesturePersistentPauseHud
                else true,
        )
    return sanitizeGlobalCinemaPrefs(resolved)
}

private fun clampFinite(v: Float, fallback: Float, min: Float, max: Float): Float =
    if (v.isFinite()) v.coerceIn(min, max) else fallback

fun sanitizeGlobalCinemaPrefs(g: GlobalCinemaPrefs): GlobalCinemaPrefs =
    GlobalCinemaPrefs(
        size = clampFinite(g.size, DEFAULT_SUBTITLE_SIZE_SP, 18f, 52f),
        color = g.color.coerceIn(0, 2),
        outline = g.outline,
        bg = g.bg,
        height = clampFinite(g.height, 0.1f, 0f, 0.7f),
        dim = clampFinite(g.dim, DEFAULT_SUBTITLE_DIM, 0.4f, 1f),
        depth = clampFinite(g.depth, 0f, 0f, 48f),
        opacity = clampFinite(g.opacity, 1f, 0f, 1f),
        dmAlpha = clampFinite(g.dmAlpha, 0.85f, 0f, 1f),
        speed = clampFinite(g.speed, 1f, 0.5f, 2f),
        dmDim = clampFinite(g.dmDim, 1.0f, 0.4f, 1f),
        spatial = g.spatial.coerceIn(0, 3),
        feather = g.feather.coerceIn(0, 2),
        glow = clampFinite(g.glow, 0f, 0f, 1f),
        glowEnabled = g.glowEnabled,
        envDim = clampFinite(g.envDim, 0f, 0f, 0.90f),
        envTint = g.envTint,
        pureBlack = g.pureBlack,
        pureBlackHideHands = g.pureBlackHideHands,
        activeSceneId =
            if (g.activeSceneId.isNotBlank()) dev.njzy.purevideo.core.scene.normalizeSceneId(g.activeSceneId)
            else when (resolveCinemaEnvMode(g.pureBlack, g.envDim)) {
                CinemaEnvMode.PURE_BLACK -> dev.njzy.purevideo.core.scene.SCENE_ID_PURE_BLACK
                CinemaEnvMode.DIMMED -> dev.njzy.purevideo.core.scene.SCENE_ID_DIMMED
                CinemaEnvMode.PASSTHROUGH -> dev.njzy.purevideo.core.scene.SCENE_ID_PASSTHROUGH
            },
        sceneParams = dev.njzy.purevideo.core.scene.sanitizeRawSceneParamsMap(g.sceneParams),
        sceneDirectorEnabled = g.sceneDirectorEnabled,
        corner = g.corner.coerceIn(0, SQUARE_CORNER_LEVEL),
        dmMode = g.dmMode.coerceIn(0, 2),
        dmPosition = g.dmPosition.coerceIn(0, 1),
        dmDepth = clampFinite(g.dmDepth, 0f, 0f, 24f),
        dmTilt = clampFinite(g.dmTilt, 0f, 0f, 35f),
        dmScale =
            if (!g.dmScale.isFinite() || g.dmScale <= 0f) 1f else g.dmScale.coerceIn(0.65f, 1.6f),
        biliArea = g.biliArea?.takeIf { it.isFinite() }?.coerceIn(0.2f, 1f),
        biliDm = g.biliDm,
        autoPlayNext = g.autoPlayNext,
        assRichRender = g.assRichRender,
        autoPauseOnDoff = g.autoPauseOnDoff,
        subtitleStyleVersion = CURRENT_SUBTITLE_STYLE_VERSION,
        aiStereoFeatureEnabled = g.aiStereoFeatureEnabled,
        aiStereoStrength = clampFinite(g.aiStereoStrength, 0.50f, 0.10f, 1.0f),
        separateCinemaWindow = g.separateCinemaWindow,
        browseWindowPlacement = sanitizeBrowseWindowPlacement(g.browseWindowPlacement),
        biliDualWings = g.biliDualWings,
        pluginDualWings = g.pluginDualWings,
        gestureHudPosition = GestureHudPosition.fromPref(g.gestureHudPosition).prefValue,
        gestureDoubleTapPlayPause = g.gestureDoubleTapPlayPause,
        gestureLongPressSpeed = sanitizeGestureLongPressSpeed(g.gestureLongPressSpeed),
        gestureHorizontalScrub = g.gestureHorizontalScrub,
        gestureLongPressDelayMs = sanitizeGestureLongPressDelayMs(g.gestureLongPressDelayMs),
        gestureScrubMode = GestureScrubMode.fromPref(g.gestureScrubMode).prefValue,
        gestureScrubSensitivity = sanitizeGestureScrubSensitivity(g.gestureScrubSensitivity),
        gestureDoubleTapWindowMs = sanitizeGestureDoubleTapWindowMs(g.gestureDoubleTapWindowMs),
        gestureSpeedBreakoutMode = sanitizeGestureSpeedBreakoutMode(g.gestureSpeedBreakoutMode),
        gesturePersistentPauseHud = g.gesturePersistentPauseHud,
    )

fun extractGlobalCinemaPrefs(
    p: Prefs,
    isBili: Boolean = false,
    previousBiliArea: Float? = null,
    previousBiliDm: Boolean? = null,
    previousBiliDualWings: Boolean = false,
    isPlugin: Boolean = false,
    previousPluginDualWings: Boolean = false,
): GlobalCinemaPrefs =
    sanitizeGlobalCinemaPrefs(
        GlobalCinemaPrefs(
            size = p.size,
            color = p.color,
            outline = p.outline,
            bg = p.bg,
            height = p.height,
            dim = p.dim,
            depth = p.depth,
            opacity = p.opacity,
            dmAlpha = p.dmAlpha,
            speed = p.speed,
            dmDim = p.dmDim,
            spatial = p.spatial,
            feather = p.feather,
            glow = p.glow,
            glowEnabled = p.glowEnabled,
            envDim = p.envDim,
            envTint = p.envTint,
            pureBlack = p.pureBlack,
            pureBlackHideHands = p.pureBlackHideHands,
            activeSceneId = dev.njzy.purevideo.core.scene.resolveRequestedSceneId(p),
            sceneParams = dev.njzy.purevideo.core.scene.sanitizeRawSceneParamsMap(p.sceneParams),
            sceneDirectorEnabled = p.sceneDirectorEnabled,
            corner = p.corner,
            dmMode = p.dmMode,
            dmPosition = p.dmPosition,
            dmDepth = p.dmDepth,
            dmTilt = p.dmTilt,
            dmScale = p.dmScale,
            biliArea = if (isBili) p.area else previousBiliArea,
            biliDm = if (isBili) p.dm else previousBiliDm,
            autoPlayNext = p.autoPlayNext,
            assRichRender = p.assRichRender,
            autoPauseOnDoff = p.autoPauseOnDoff,
            aiStereoFeatureEnabled = p.aiStereoFeatureEnabled,
            aiStereoStrength = p.aiStereoStrength,
            separateCinemaWindow = p.separateCinemaWindow,
            browseWindowPlacement = sanitizeBrowseWindowPlacement(p.browseWindowPlacement),
            biliDualWings = if (isBili) p.biliDualWings else previousBiliDualWings,
            pluginDualWings = if (isPlugin) p.pluginDualWings else previousPluginDualWings,
            gestureHudPosition = GestureHudPosition.fromPref(p.gestureHudPosition).prefValue,
            gestureDoubleTapPlayPause = p.gestureDoubleTapPlayPause,
            gestureLongPressSpeed = sanitizeGestureLongPressSpeed(p.gestureLongPressSpeed),
            gestureHorizontalScrub = p.gestureHorizontalScrub,
            gestureLongPressDelayMs = sanitizeGestureLongPressDelayMs(p.gestureLongPressDelayMs),
            gestureScrubMode = GestureScrubMode.fromPref(p.gestureScrubMode).prefValue,
            gestureScrubSensitivity = sanitizeGestureScrubSensitivity(p.gestureScrubSensitivity),
            gestureDoubleTapWindowMs = sanitizeGestureDoubleTapWindowMs(p.gestureDoubleTapWindowMs),
            gestureSpeedBreakoutMode = sanitizeGestureSpeedBreakoutMode(p.gestureSpeedBreakoutMode),
            gesturePersistentPauseHud = p.gesturePersistentPauseHud,
        )
    )

/**
 * Applies Tier 3 `GlobalCinemaPrefs` onto a per-video `base` while:
 * - Preserving ONLY Tier 2 per-video state (`pos`, `audio`, `text`) from `base`;
 * - Guaranteeing ALL Tier 1 session-only fields are reset to clean defaults / `detectedStereo`;
 * - Scoping Bilibili danmaku toggle (`biliDm`) & area (`biliArea`) strictly to Bilibili sources
 *   so Emby/Jellyfin/Local/SMB/WebDAV always keep `dm = false`.
 */
fun applyGlobalCinemaPrefs(
    base: Prefs,
    global: GlobalCinemaPrefs,
    isBili: Boolean = false,
    detectedStereo: StereoAutoDetect? = null,
    isPlugin: Boolean = false,
    sceneRegistry: dev.njzy.purevideo.core.scene.CinemaSceneRegistry = dev.njzy.purevideo.core.scene.CinemaSceneRegistry.default,
): Prefs {
    val g = sanitizeGlobalCinemaPrefs(global)
    val resolvedPlugin = sceneRegistry.resolveOrFallback(g.activeSceneId, nativeSurface = false)
    val unknownPersistedScene =
        g.activeSceneId.isNotBlank() && sceneRegistry.find(g.activeSceneId) == null
    val effectiveSceneId = resolvedPlugin.id
    val effectivePureBlack = if (unknownPersistedScene) false else g.pureBlack
    val effectiveEnvDim = if (unknownPersistedScene) 0f else g.envDim
    return Prefs(
        // Tier 2: per-video persisted state
        pos = base.pos.coerceAtLeast(0L),
        audio = base.audio,
        text = base.text,
        // Tier 1: always reset / auto-detected on open (never inherited from legacy JSON)
        mode = detectedStereo?.mode ?: "2D",
        swap = detectedStereo?.swapEyes ?: false,
        native = false,
        aspect = 0,
        delay = 0f,
        colorMap = DEFAULT_COLOR_MAP_PREF,
        autoCrop = DEFAULT_AUTO_CROP_PREF,
        mvcAutoCrop = DEFAULT_MVC_AUTO_CROP_PREF,
        stereoDisparity = 0f,
        playSpeed = 1.0f,
        aiStereoEnabled = false,
        // Tier 3: global cinema preferences
        aiStereoFeatureEnabled = g.aiStereoFeatureEnabled,
        aiStereoStrength = g.aiStereoStrength,
        size = g.size,
        color = g.color,
        outline = g.outline,
        bg = g.bg,
        height = g.height,
        dim = g.dim,
        depth = g.depth,
        opacity = g.opacity,
        assRichRender = g.assRichRender,
        dm = if (isBili) (g.biliDm ?: true) else false,
        dmMode = g.dmMode,
        dmPosition = g.dmPosition,
        dmDepth = g.dmDepth,
        dmTilt = g.dmTilt,
        dmScale = g.dmScale,
        dmAlpha = g.dmAlpha,
        speed = g.speed,
        area = if (isBili) (g.biliArea ?: 0.35f) else 0.5f,
        dmDim = g.dmDim,
        spatial = g.spatial,
        feather = g.feather,
        glow = g.glow,
        glowEnabled = g.glowEnabled,
        envDim = effectiveEnvDim,
        envTint = g.envTint,
        pureBlack = effectivePureBlack,
        pureBlackHideHands = g.pureBlackHideHands,
        activeSceneId = effectiveSceneId,
        sceneParams = g.sceneParams,
        sceneDirectorEnabled = g.sceneDirectorEnabled,
        corner = g.corner,
        autoPlayNext = g.autoPlayNext,
        autoPauseOnDoff = g.autoPauseOnDoff,
        separateCinemaWindow = g.separateCinemaWindow,
        browseWindowPlacement = g.browseWindowPlacement,
        biliDualWings = if (isBili) g.biliDualWings else false,
        pluginDualWings = if (isPlugin) g.pluginDualWings else false,
        gestureHudPosition = g.gestureHudPosition,
        gestureDoubleTapPlayPause = g.gestureDoubleTapPlayPause,
        gestureLongPressSpeed = g.gestureLongPressSpeed,
        gestureHorizontalScrub = g.gestureHorizontalScrub,
        gestureLongPressDelayMs = g.gestureLongPressDelayMs,
        gestureScrubMode = g.gestureScrubMode,
        gestureScrubSensitivity = g.gestureScrubSensitivity,
        gestureDoubleTapWindowMs = g.gestureDoubleTapWindowMs,
        gestureSpeedBreakoutMode = g.gestureSpeedBreakoutMode,
        gesturePersistentPauseHud = g.gesturePersistentPauseHud,
    )
}

/** Returns true when a newly opened video should immediately auto-open Bilibili dual wings. */
fun shouldAutoOpenBiliDualWings(
    isBili: Boolean,
    isLive: Boolean,
    biliDualWingsPref: Boolean,
): Boolean = isBili && !isLive && biliDualWingsPref

/** Returns true when a newly opened `Kind.PLUGIN` VOD should immediately auto-open dual wings. */
fun shouldAutoOpenPluginDualWings(
    isPlugin: Boolean,
    isLive: Boolean,
    supportsDualWings: Boolean,
    pluginDualWingsPref: Boolean,
): Boolean = isPlugin && !isLive && supportsDualWings && pluginDualWingsPref

/**
 * Pure toggle resolver for the single bottom-left Plugin Dual Wings button (100% parity with Bilibili):
 * - When both wings are currently open -> collapses both wings and persists `pluginDualWings = false`.
 * - Otherwise -> opens Left Wing (`"详情"`) + Right Wing (`"评论"` / `"画质"` / `"银幕"`) and persists `pluginDualWings = true`.
 */
fun resolvePluginDualWingsToggle(
    currentLeftPanel: String,
    currentRightPanel: String,
    hasComments: Boolean,
    hasQuality: Boolean,
): Triple<String, String, Boolean> =
    if (currentLeftPanel.isNotEmpty() && currentRightPanel.isNotEmpty()) {
        Triple("", "", false)
    } else {
        val right =
            when {
                hasComments -> "评论"
                hasQuality -> "画质"
                else -> "银幕"
            }
        Triple("详情", right, true)
    }

/**
 * Pure toggle resolver for the single bottom-left Bilibili Dual Wings button:
 * - When both wings are currently open -> collapses both wings and persists `biliDualWings = false`.
 * - Otherwise -> opens Left Wing (`"详情"`) + Right Wing (`"评论"`) and persists `biliDualWings = true`.
 */
fun resolveBiliDualWingsToggle(
    currentLeftPanel: String,
    currentRightPanel: String,
): Triple<String, String, Boolean> =
    if (currentLeftPanel.isNotEmpty() && currentRightPanel.isNotEmpty()) {
        Triple("", "", false)
    } else {
        Triple("详情", "评论", true)
    }

/** Clears persisted Bilibili/Plugin dual-wing preference when the user manually closes both wings. */
fun shouldClearBiliDualWingsOnWingClose(
    remainingLeftPanel: String,
    remainingRightPanel: String,
): Boolean = remainingLeftPanel.isEmpty() && remainingRightPanel.isEmpty()

/**
 * Pure JVM 3-tier opener invoked by `Vault.read()` so every open guarantees:
 * - Tier 1: reset / auto-detected (`colorMap`, `autoCrop`, `mvcAutoCrop`, `aspect`, `mode`, `swap`,
 *   `stereoDisparity`, `delay`, `playSpeed`, `native`);
 * - Tier 2: per-video `pos`, `audio`, `text` (falling back to `defaultPos` when unseen);
 * - Tier 3: `GlobalCinemaPrefs` overlay when present (or clean source defaults).
 */
fun resolveOpenedVideoPrefs(
    savedVideo: PersistedVideoPrefs?,
    global: GlobalCinemaPrefs?,
    isBili: Boolean,
    defaultPos: Long,
    detectedStereo: StereoAutoDetect,
    isPlugin: Boolean = false,
): Prefs {
    val safePos = (savedVideo?.pos ?: defaultPos).coerceAtLeast(0L)
    val safeAudio = savedVideo?.audio.orEmpty()
    val safeText = savedVideo?.text.orEmpty()
    val base =
        Prefs(
            pos = safePos,
            audio = safeAudio,
            text = safeText,
            mode = detectedStereo.mode,
            swap = detectedStereo.swapEyes,
            native = false,
            aspect = 0,
            delay = 0f,
            colorMap = DEFAULT_COLOR_MAP_PREF,
            autoCrop = DEFAULT_AUTO_CROP_PREF,
            mvcAutoCrop = DEFAULT_MVC_AUTO_CROP_PREF,
            stereoDisparity = 0f,
            playSpeed = 1.0f,
            dm = isBili,
            area = if (isBili) 0.35f else 0.5f,
        )
    return if (global != null) {
        applyGlobalCinemaPrefs(
            base = base,
            global = global,
            isBili = isBili,
            detectedStereo = detectedStereo,
            isPlugin = isPlugin,
        )
    } else {
        base
    }
}

/**
 * Resolves initial playback speed for a new `Session`:
 * - Normal open (`carriedPlaySpeed == null`): always `1.0f` (never restored from disk).
 * - In-memory series transition (`Library.pendingPlaySpeed` from auto-next / prev / next): carries speed.
 */
fun resolveSessionInitialPrefs(loaded: Prefs, carriedPlaySpeed: Float?): Prefs =
    loaded.copy(
        playSpeed =
            if (carriedPlaySpeed != null) sanitizePlaybackSpeed(carriedPlaySpeed)
            else 1.0f,
    )

class Generation {
    private var current = 0L

    fun next() = ++current

    fun valid(n: Long) = current == n
}

class Timeline {
    var candidate: Long? = null
    var delta = 0L
    var due = 0L

    fun tap(ms: Long, now: Long) {
        if (candidate == null) {
            delta += ms
            due = now + 350
        }
    }

    fun tick(now: Long): Long? = if (delta != 0L && now >= due) delta.also { delta = 0 } else null

    fun hold(ms: Long) {
        delta = 0
        candidate = ms
    }

    fun release(cancel: Boolean = false) = candidate.also { candidate = null }.takeUnless { cancel }
}

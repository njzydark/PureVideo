package dev.njzy.purevideo.core.plugin

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.InetAddress
import java.security.MessageDigest
import java.util.Locale

const val CURRENT_PLUGIN_API_VERSION = 1

data class PluginCapabilities(
    val tabs: Boolean = true,
    val search: Boolean = false,
    val detail: Boolean = true,
    val channel: Boolean = false,
    val auth: Boolean = false,
    val guestBrowse: Boolean = true,
    val progressSync: Boolean = false,
    val qualitySwitch: Boolean = false,
    val leftRail: Boolean = false,
    val live: Boolean = false,
    val interactions: Boolean = false,
    val comments: Boolean = false,
    val liveChat: Boolean = false,
    val authMethods: List<String> = emptyList(),
)

data class PluginManifest(
    val id: String = "",
    val name: String = "",
    val version: String = "0.0.0",
    val apiVersion: Int = CURRENT_PLUGIN_API_VERSION,
    val description: String = "",
    val author: String = "",
    val accentColor: String = "#4C9AFF",
    val icon: String = "plugin",
    val allowedDomains: List<String> = emptyList(),
    val capabilities: PluginCapabilities = PluginCapabilities(),
    val updateUrl: String = "",
    val sha256: String = "",
    val entry: String = "plugin.js",
    val minAppVersion: String = "",
    val maxAppVersion: String = "",
    val requiredHostCapabilities: List<String> = emptyList(),
) {
    fun accentColorLong(): Long {
        val clean = accentColor.trim().removePrefix("#")
        return when (clean.length) {
            6 -> runCatching { (0xFF000000L or clean.toLong(16)) }.getOrDefault(0xFF4C9AFFL)
            8 -> runCatching { clean.toLong(16) }.getOrDefault(0xFF4C9AFFL)
            else -> 0xFF4C9AFFL
        }
    }
}

data class InstalledPluginRecord(
    val manifest: PluginManifest,
    val scriptPath: String,
    val installedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val installSource: String = "local",
    val sourceUrl: String = "",
    val scriptSha256: String = "",
)

data class PluginCatalogItem(
    val assetPath: String,
    val manifest: PluginManifest,
    val script: String,
)

data class PluginPackageBundle(
    val manifest: PluginManifest,
    val script: String,
    val sourceUrl: String = "",
)

data class PluginUpdateCheckResult(
    val pluginId: String,
    val currentVersion: String,
    val remoteVersion: String,
    val hasUpdate: Boolean,
    val remoteManifest: PluginManifest? = null,
    val message: String = "",
    val compatible: Boolean = true,
    val compatibility: PluginCompatibilityResult? = null,
) {
    val canApplyUpdate: Boolean
        get() = hasUpdate && compatible
}

data class PluginTabSpec(
    val id: String,
    val name: String,
    val type: String = "",
    val hasLeftRail: Boolean = false,
    val refreshLabel: String = "",
)

data class PluginRailItemSpec(
    val id: String,
    val label: String,
    val icon: String = "",
)

data class PluginTabsResult(
    val tabs: List<PluginTabSpec>,
    val personalRail: List<PluginRailItemSpec> = emptyList(),
)

data class PluginAuthState(
    val isLoggedIn: Boolean = false,
    val accountId: String = "",
    val accountName: String = "",
    val avatar: String = "",
    val subtitle: String = "",
    val loginExpired: Boolean = false,
    val authMethod: String = "",
)

data class PluginAuthSession(
    val method: String = "webview",
    val sessionId: String = "",
    val loginUrl: String = "",
    val successCookieNames: List<String> = emptyList(),
    val targetCookieDomains: List<String> = emptyList(),
    val verificationUrl: String = "",
    val userCode: String = "",
    val pollIntervalMs: Long = 5000L,
    val expiresInSec: Int = 600,
    val instructions: String = "",
    val alternateMethod: String = "",
)

data class PluginAuthPollResult(
    val status: String = "pending", // pending | authorized | expired | error
    val message: String = "",
    val authState: PluginAuthState? = null,
    val pollIntervalMs: Long = 0L,
)

/**
 * Platform-agnostic social interaction state for a plugin video or channel
 * (like, subscribe/follow, save/watch-later).
 */
data class PluginInteractionState(
    val liked: Boolean = false,
    val likeCountText: String = "",
    val subscribed: Boolean = false,
    val subscriberCountText: String = "",
    val saved: Boolean = false,
    val saveLabel: String = "稍后再看",
    val channelId: String = "",
    val channelName: String = "",
    val canLike: Boolean = true,
    val canSubscribe: Boolean = true,
    val canSave: Boolean = true,
    val requiresAuth: Boolean = false,
    val message: String = "",
)

data class PluginActionResult(
    val ok: Boolean = false,
    val requiresAuth: Boolean = false,
    val message: String = "",
    val state: PluginInteractionState? = null,
)

data class PluginSortOption(
    val id: String,
    val label: String,
)

data class PluginComment(
    val id: String,
    val authorName: String,
    val authorAvatar: String = "",
    val authorId: String = "",
    val authorBadge: String = "",
    val isCreator: Boolean = false,
    val isPinned: Boolean = false,
    val content: String,
    val publishedText: String = "",
    val likeCountText: String = "",
    val liked: Boolean = false,
    val replyCount: Int = 0,
    val replyCursor: String = "",
)

data class PluginCommentsPage(
    val items: List<PluginComment> = emptyList(),
    val totalText: String = "",
    val cursor: String = "",
    val hasMore: Boolean = false,
    val sortOptions: List<PluginSortOption> = emptyList(),
    val activeSort: String = "top",
    val commentsDisabled: Boolean = false,
    val message: String = "",
)

/**
 * Platform-agnostic live chat / real-time danmaku message emitted by `pollLiveChat()`.
 * Maps cleanly onto PureVideo's 90 Hz VSync [dev.njzy.purevideo.ui.DanmakuEngine] AND
 * spatial live-chat sidebar with optional paid/pinned highlight metadata.
 */
data class PluginLiveChatMessage(
    val id: String,
    val authorName: String,
    val authorAvatar: String = "",
    val authorBadge: String = "",
    val text: String,
    val color: Int = 0xFFFFFF,
    val highlightLabel: String = "",
    val highlightColor: Int = 0,
    val timestampMs: Long = 0L,
    val mode: Int = 1,
)

data class PluginLiveChatBatch(
    val messages: List<PluginLiveChatMessage> = emptyList(),
    val nextCursor: String = "",
    val pollIntervalMs: Long = 3_000L,
    val ended: Boolean = false,
    val message: String = "",
)

enum class PluginStreamTransport {
    PROGRESSIVE,
    DUAL_STREAM,
    HLS,
    DASH,
    UMP_SABR;

    companion object {
        fun parse(raw: String?): PluginStreamTransport =
            when (raw?.trim()?.uppercase(Locale.US)) {
                "DUAL_STREAM", "DUAL", "SEPARATE" -> DUAL_STREAM
                "HLS" -> HLS
                "DASH" -> DASH
                "UMP_SABR", "SABR", "UMP" -> UMP_SABR
                else -> PROGRESSIVE
            }
    }
}

data class PluginFormatSpec(
    val itag: Int = 0,
    val lastModified: Long = 0L,
    val xtags: String = "",
    val mimeType: String = "",
    val codecs: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val bitrate: Long = 0L,
    val qualityId: String = "",
    val label: String = "",
    val shortLabel: String = "",
    val url: String = "",
    val urls: List<String> = emptyList(),
    val isAudio: Boolean = false,
    val isHdr: Boolean = false,
    val hdrTag: String = "",
    val colorSpace: Int = -1,
    val colorTransfer: Int = -1,
    val colorRange: Int = -1,
    val audioTrackId: String = "",
    val initRangeStart: Long = -1L,
    val initRangeEnd: Long = -1L,
    val indexRangeStart: Long = -1L,
    val indexRangeEnd: Long = -1L,
    val durationMs: Long = 0L,
)

data class PluginSabrClientInfo(
    val clientName: Int = 1,
    val clientVersion: String = "2.20250401.01.00",
    val osName: String = "Android",
    val osVersion: String = "15",
    val deviceMake: String = "",
    val deviceModel: String = "",
    val hl: String = "zh-CN",
)

data class PluginSabrSpec(
    val serverAbrStreamingUrl: String = "",
    val videoPlaybackUstreamerConfig: String = "",
    val poToken: String = "",
    val durationMs: Long = 0L,
    val videoFormats: List<PluginFormatSpec> = emptyList(),
    val audioFormats: List<PluginFormatSpec> = emptyList(),
    val selectedVideoItag: Int = 0,
    val selectedAudioItag: Int = 0,
    val clientInfo: PluginSabrClientInfo = PluginSabrClientInfo(),
    val isLive: Boolean = false,
)

data class PluginSubtitleSpec(
    val url: String,
    val label: String,
    val language: String = "",
    val mimeType: String = "",
    val isDefault: Boolean = false,
)

data class PluginPlaybackDescriptor(
    val transport: PluginStreamTransport = PluginStreamTransport.PROGRESSIVE,
    val videoUrl: String = "",
    val audioUrl: String = "",
    val videoUrls: List<String> = emptyList(),
    val audioUrls: List<String> = emptyList(),
    val headers: Map<String, String> = emptyMap(),
    val durationMs: Long = 0L,
    val isLive: Boolean = false,
    val selectedQualityId: String = "",
    val videoOptions: List<PluginFormatSpec> = emptyList(),
    val audioOptions: List<PluginFormatSpec> = emptyList(),
    val subtitles: List<PluginSubtitleSpec> = emptyList(),
    val sabr: PluginSabrSpec? = null,
    val fallbackVideoUrl: String = "",
    val fallbackAudioUrl: String = "",
    val trackingToken: String = "",
    val chunkedRange: Boolean = false,
)

private val PLUGIN_ID_REGEX = Regex("^[a-z0-9][a-z0-9._-]{1,47}$")
private val SHA256_HEX_REGEX = Regex("^[0-9a-fA-F]{64}$")
private val DOMAIN_RULE_REGEX = Regex("^(\\*\\.)?[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

fun computeSha256Hex(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

fun computeSha256Hex(text: String): String = computeSha256Hex(text.toByteArray(Charsets.UTF_8))

/**
 * Validates plugin manifest integrity before installation or hot-update.
 * Returns `null` when valid, or a human-readable validation error string.
 */
fun validatePluginManifest(manifest: PluginManifest): String? {
    val id = manifest.id.trim()
    if (!PLUGIN_ID_REGEX.matches(id)) {
        return "插件 ID 非法（需为 2-48 位小写字母、数字、点、横杠或下划线）"
    }
    if (manifest.name.isBlank()) return "插件名称不能为空"
    if (manifest.version.isBlank()) return "插件版本号不能为空"
    if (manifest.apiVersion != CURRENT_PLUGIN_API_VERSION) {
        return "不兼容的插件 API 版本：v${manifest.apiVersion}（当前仅支持 v$CURRENT_PLUGIN_API_VERSION）"
    }
    if (manifest.allowedDomains.isEmpty()) {
        return "插件必须声明 allowedDomains 域名白名单"
    }
    manifest.allowedDomains.forEach { raw ->
        val norm = raw.trim().lowercase(Locale.US)
        if (!DOMAIN_RULE_REGEX.matches(norm)) {
            return "非法域名白名单规则：$raw"
        }
    }
    if (manifest.sha256.isNotBlank() && !SHA256_HEX_REGEX.matches(manifest.sha256.trim())) {
        return "插件 sha256 校验格式无效"
    }
    if (manifest.updateUrl.isNotBlank()) {
        val lower = manifest.updateUrl.trim().lowercase(Locale.US)
        if (!lower.startsWith("https://") && !lower.startsWith("http://")) {
            return "插件 updateUrl 必须为 http(s) 地址"
        }
    }
    if (manifest.minAppVersion.isNotBlank() && parseStrictSemver(manifest.minAppVersion) == null) {
        return "插件 minAppVersion 格式无效：${manifest.minAppVersion}"
    }
    if (manifest.maxAppVersion.isNotBlank() && parseStrictSemver(manifest.maxAppVersion) == null) {
        return "插件 maxAppVersion 格式无效：${manifest.maxAppVersion}"
    }
    if (
        manifest.minAppVersion.isNotBlank() &&
            manifest.maxAppVersion.isNotBlank() &&
            compareStrictSemver(manifest.minAppVersion, manifest.maxAppVersion) > 0
    ) {
        return "插件版本兼容区间无效（minAppVersion 高于 maxAppVersion）"
    }
    return null
}

/**
 * Strict dot-boundary domain allowlist check for sandboxed plugin HTTP/WebView requests:
 * - Rejects empty hosts, raw IP literals, localhost, and `.local` hosts.
 * - Rule `example.com` or `*.example.com` permits `example.com` and `sub.example.com`,
 *   while strictly rejecting suffix-spoofed hosts like `evil-example.com`.
 */
fun isHostAllowedByPluginManifest(host: String, allowedDomains: List<String>): Boolean {
    val cleanHost = host.trim().lowercase(Locale.US).trimEnd('.')
    if (cleanHost.isEmpty() || allowedDomains.isEmpty()) return false
    if (cleanHost == "localhost" || cleanHost.endsWith(".localhost") || cleanHost.endsWith(".local")) {
        return false
    }
    // Reject IPv4/IPv6 literals so plugins cannot probe LAN/loopback addresses
    if (cleanHost.startsWith("[") || cleanHost.contains(':') || cleanHost.all { it.isDigit() || it == '.' }) {
        return false
    }
    val maybeIp = runCatching {
        if (cleanHost.split('.').size == 4 && cleanHost.split('.').all { part -> part.toIntOrNull() in 0..255 }) {
            InetAddress.getByName(cleanHost)
        } else null
    }.getOrNull()
    if (maybeIp != null) return false

    return allowedDomains.any { rawRule ->
        val rule = rawRule.trim().lowercase(Locale.US).trimEnd('.')
        val base = rule.removePrefix("*.")
        if (base.isEmpty() || !DOMAIN_RULE_REGEX.matches(base)) {
            false
        } else {
            cleanHost == base || cleanHost.endsWith(".$base")
        }
    }
}

/** Compares semantic version strings (`1.2.10` > `1.2.3`, `1.0.0` > `1.0.0-beta.1`). Returns >0 if `a > b`. */
fun compareSemver(a: String, b: String): Int = compareStrictSemver(a, b)

private val REDACT_HEADER_REGEX =
    Regex("""(?i)\b(cookie|set-cookie|authorization|x-goog-authuser|sapisid|sapisidhash|access_token|refresh_token|device_code|user_code|client_secret|po_token|pot|token|secret|apikey|api_key)\b\s*[:=]\s*[^\s,;}"']+""")

/** Strips credential/cookie/token values before emitting any plugin diagnostic log. */
fun redactSensitiveForPluginLog(raw: String): String {
    if (raw.isBlank()) return raw
    return REDACT_HEADER_REGEX.replace(raw) { m -> "${m.groupValues[1]}=<redacted>" }
}

private val pluginGson = Gson()

fun parsePluginManifestJson(raw: String): PluginManifest {
    val obj = JsonParser.parseString(raw).asJsonObject
    return parsePluginManifestObject(obj)
}

fun parsePluginManifestObject(obj: JsonObject): PluginManifest {
    val capsObj = obj.get("capabilities")?.takeIf { it.isJsonObject }?.asJsonObject
    val caps =
        if (capsObj != null) {
            PluginCapabilities(
                tabs = capsObj.optBool("tabs", true),
                search = capsObj.optBool("search", false),
                detail = capsObj.optBool("detail", true),
                channel = capsObj.optBool("channel", false),
                auth = capsObj.optBool("auth", false),
                guestBrowse = capsObj.optBool("guestBrowse", true),
                progressSync = capsObj.optBool("progressSync", false),
                qualitySwitch = capsObj.optBool("qualitySwitch", false),
                leftRail = capsObj.optBool("leftRail", false),
                live = capsObj.optBool("live", false),
                interactions = capsObj.optBool("interactions", false),
                comments = capsObj.optBool("comments", false),
                liveChat = capsObj.optBool("liveChat", false),
                authMethods = capsObj.optStringList("authMethods"),
            )
        } else {
            PluginCapabilities()
        }
    return PluginManifest(
        id = obj.optStr("id"),
        name = obj.optStr("name"),
        version = obj.optStr("version", "0.0.0"),
        apiVersion = obj.optInt("apiVersion", CURRENT_PLUGIN_API_VERSION),
        description = obj.optStr("description"),
        author = obj.optStr("author"),
        accentColor = obj.optStr("accentColor", "#4C9AFF"),
        icon = obj.optStr("icon", "plugin"),
        allowedDomains = obj.optStringList("allowedDomains"),
        capabilities = caps,
        updateUrl = obj.optStr("updateUrl"),
        sha256 = obj.optStr("sha256"),
        entry = obj.optStr("entry", "plugin.js"),
        minAppVersion = obj.optStr("minAppVersion"),
        maxAppVersion = obj.optStr("maxAppVersion"),
        requiredHostCapabilities = obj.optStringList("requiredHostCapabilities"),
    )
}

/**
 * Parses a `.pvplugin.json` bundle (either `{ manifest: {...}, script: "..." }` or a flat
 * manifest object with an inline `"script"` field).
 */
fun parsePluginBundleJson(raw: String, sourceUrl: String = ""): PluginPackageBundle {
    val root = JsonParser.parseString(raw).asJsonObject
    val manifestObj =
        root.get("manifest")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
    val manifest = parsePluginManifestObject(manifestObj)
    val script = root.optStr("script")
    require(script.isNotBlank()) { "插件包缺少可执行脚本字段 script" }
    if (manifest.sha256.isNotBlank()) {
        val actual = computeSha256Hex(script)
        require(actual.equals(manifest.sha256.trim(), ignoreCase = true)) {
            "插件脚本 SHA-256 校验失败（期望 ${manifest.sha256.take(12)}…，实际 ${actual.take(12)}…）"
        }
    }
    val err = validatePluginManifest(manifest)
    require(err == null) { err ?: "无效的插件清单" }
    return PluginPackageBundle(manifest = manifest, script = script, sourceUrl = sourceUrl)
}

private val JS_HEADER_MANIFEST_REGEX =
    Regex("""/\*\s*@purevideo-plugin\s*(\{[\s\S]*?\})\s*\*/""")

/** Parses a standalone `.js` plugin file carrying a leading `/* @purevideo-plugin { ... } */` header. */
fun parsePluginJsHeaderBundle(rawJs: String, sourceUrl: String = ""): PluginPackageBundle {
    val match =
        JS_HEADER_MANIFEST_REGEX.find(rawJs)
            ?: throw IllegalArgumentException("JS 文件缺少 /* @purevideo-plugin { ... } */ 清单头")
    val manifest = parsePluginManifestJson(match.groupValues[1])
    val err = validatePluginManifest(manifest)
    require(err == null) { err ?: "无效的插件清单" }
    return PluginPackageBundle(manifest = manifest, script = rawJs, sourceUrl = sourceUrl)
}

fun encodePluginBundleJson(manifest: PluginManifest, script: String): String {
    val root = JsonObject()
    val manifestTree = pluginGson.toJsonTree(manifest.copy(sha256 = computeSha256Hex(script)))
    root.add("manifest", manifestTree)
    root.addProperty("script", script)
    return pluginGson.toJson(root)
}

internal fun JsonObject.optStr(key: String, default: String = ""): String {
    val el: JsonElement = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asString }.getOrDefault(default)
}

internal fun JsonObject.optInt(key: String, default: Int = 0): Int {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asInt }.getOrDefault(default)
}

internal fun JsonObject.optLong(key: String, default: Long = 0L): Long {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asLong }.getOrDefault(default)
}

internal fun JsonObject.optBool(key: String, default: Boolean = false): Boolean {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asBoolean }.getOrDefault(default)
}

internal fun JsonObject.optStringList(key: String): List<String> {
    val arr = get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
    return arr.mapNotNull { el ->
        if (el != null && !el.isJsonNull) runCatching { el.asString.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        else null
    }
}

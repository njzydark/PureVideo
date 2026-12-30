package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import org.json.JSONObject

const val BILI_HOME = "https://www.bilibili.com/"
const val BILI_ORIGIN = "https://www.bilibili.com"
const val BILI_API = "https://api.bilibili.com/x/"
const val BILI_APP_API = "https://app.bilibili.com/"
const val BILI_PGC_API = "https://api.bilibili.com/pgc/"
const val BILI_LIVE_HOME = "https://live.bilibili.com/"
const val BILI_LIVE_ORIGIN = "https://live.bilibili.com"
const val BILI_LIVE_API = "https://api.live.bilibili.com/"
const val BILI_PASSPORT_API = "https://passport.bilibili.com/x/passport-login/web/"
const val BILI_QR_API = "https://passport.bilibili.com/x/passport-login/web/qrcode/"
const val BILI_TV_QR_API = "https://passport.bilibili.com/x/passport-tv-login/qrcode/"
const val BILI_OAUTH2_INFO_API = "https://passport.bilibili.com/x/passport-login/oauth2/info"
const val BILI_OAUTH2_REFRESH_API = "https://passport.bilibili.com/x/passport-login/oauth2/refresh_token"
const val BILI_OAUTH2_REFRESH_LEGACY_API = "https://passport.bilibili.com/api/v2/oauth2/refresh_token"

const val BILI_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"

val BILI_BROWSER_HEADERS: Map<String, String> =
    mapOf(
        "User-Agent" to BILI_USER_AGENT,
        "Accept-Language" to "zh-CN,zh;q=0.9",
        "Referer" to BILI_HOME,
    )

val BILI_DEFAULT_HOME_FILTERS: List<NavigationNode> =
    listOf(
        NavigationNode("home", "全部推荐"),
        NavigationNode("zone:1012", "科技"),
        NavigationNode("zone:1001", "影视"),
        NavigationNode("zone:1010", "知识"),
        NavigationNode("zone:1005", "动画"),
        NavigationNode("zone:1008", "游戏"),
        NavigationNode("zone:1003", "音乐"),
    )

/**
 * Structured Bilibili credentials persisted inside `SourceInstance.secret` (AES-GCM encrypted via Vault).
 * 100% backward-compatible with legacy raw cookie strings from older app versions.
 */
data class BiliCredentials(
    val cookie: String = "",
    val refreshToken: String = "",
    val accessKey: String = "",
    val accessKeyExpiresSec: Long = 0L,
    val buvid3: String = "",
    val buvid4: String = "",
    val buvidFp: String = "",
    val bNut: String = "",
    val bLsid: String = "",
    val uuid: String = "",
    val biliTicket: String = "",
    val biliTicketExpiresSec: Long = 0L,
    val lastCookieCheckMs: Long = 0L,
) {
    val isLoggedIn: Boolean
        get() =
            (cookie.isNotBlank() && extractCookieValueRaw(cookie, "SESSDATA").isNotBlank()) ||
                accessKey.isNotBlank()

    fun fingerprintCookie(): String {
        val parts = mutableListOf<String>()
        if (buvid3.isNotBlank()) parts += "buvid3=$buvid3"
        if (buvid4.isNotBlank()) parts += "buvid4=$buvid4"
        if (buvidFp.isNotBlank()) parts += "buvid_fp=$buvidFp"
        if (bNut.isNotBlank()) parts += "b_nut=$bNut"
        if (bLsid.isNotBlank()) parts += "b_lsid=$bLsid"
        if (uuid.isNotBlank()) parts += "_uuid=$uuid"
        if (biliTicket.isNotBlank()) parts += "bili_ticket=$biliTicket"
        if (biliTicketExpiresSec > 0L) parts += "bili_ticket_expires=$biliTicketExpiresSec"
        return parts.joinToString("; ")
    }

    fun encodeSecret(): String {
        val hasExtra =
            refreshToken.isNotBlank() ||
                accessKey.isNotBlank() ||
                accessKeyExpiresSec > 0L ||
                buvid3.isNotBlank() ||
                buvid4.isNotBlank() ||
                buvidFp.isNotBlank() ||
                bNut.isNotBlank() ||
                bLsid.isNotBlank() ||
                uuid.isNotBlank() ||
                biliTicket.isNotBlank() ||
                biliTicketExpiresSec > 0L ||
                lastCookieCheckMs > 0L
        if (!hasExtra) return cookie
        return JSONObject()
            .put("v", 2)
            .put("cookie", cookie)
            .apply {
                if (refreshToken.isNotBlank()) put("refresh_token", refreshToken)
                if (accessKey.isNotBlank()) put("access_key", accessKey)
                if (accessKeyExpiresSec > 0L) put("access_key_expires", accessKeyExpiresSec)
                if (buvid3.isNotBlank()) put("buvid3", buvid3)
                if (buvid4.isNotBlank()) put("buvid4", buvid4)
                if (buvidFp.isNotBlank()) put("buvid_fp", buvidFp)
                if (bNut.isNotBlank()) put("b_nut", bNut)
                if (bLsid.isNotBlank()) put("b_lsid", bLsid)
                if (uuid.isNotBlank()) put("uuid", uuid)
                if (biliTicket.isNotBlank()) put("bili_ticket", biliTicket)
                if (biliTicketExpiresSec > 0L) put("bili_ticket_expires", biliTicketExpiresSec)
                if (lastCookieCheckMs > 0L) put("last_check_ms", lastCookieCheckMs)
            }
            .toString()
    }

    companion object {
        fun decodeSecret(rawSecret: String): BiliCredentials {
            val trimmed = rawSecret.trim()
            if (trimmed.isEmpty()) return BiliCredentials()
            if (trimmed.startsWith("{")) {
                val parsed = runCatching { JSONObject(trimmed) }.getOrNull()
                if (parsed != null && (parsed.has("cookie") || parsed.has("refresh_token") || parsed.has("access_key") || parsed.has("v"))) {
                    return BiliCredentials(
                        cookie = parsed.optString("cookie"),
                        refreshToken = parsed.optString("refresh_token"),
                        accessKey = parsed.optString("access_key"),
                        accessKeyExpiresSec = parsed.optLong("access_key_expires", 0L),
                        buvid3 = parsed.optString("buvid3"),
                        buvid4 = parsed.optString("buvid4"),
                        buvidFp = parsed.optString("buvid_fp"),
                        bNut = parsed.optString("b_nut"),
                        bLsid = parsed.optString("b_lsid"),
                        uuid = parsed.optString("uuid"),
                        biliTicket = parsed.optString("bili_ticket"),
                        biliTicketExpiresSec = parsed.optLong("bili_ticket_expires", 0L),
                        lastCookieCheckMs = parsed.optLong("last_check_ms", 0L),
                    )
                }
            }
            return BiliCredentials(cookie = trimmed)
        }
    }
}

data class BiliStreamSelection(
    val videoUrl: String,
    val audioUrl: String,
    val selectedQn: Int,
    val selectedAudioId: Int,
    val videoOptions: List<BiliVideoOption>,
    val audioOptions: List<BiliAudioOption>,
    val videoUrls: List<String> = listOf(videoUrl).filter { it.isNotBlank() },
    val audioUrls: List<String> = listOf(audioUrl).filter { it.isNotBlank() },
    val videoSegments: List<List<String>> = emptyList(),
    val colorHint: VideoColorHint? = null,
    val chapters: List<Chapter> = emptyList(),
    val isPreview: Boolean = false,
    val previewNotice: String = "",
)

data class BiliPgcDetail(
    val seasonId: String,
    val seasonType: Int,
    val title: String,
    val cover: String,
    val desc: String,
    val statusDesc: String,
    val rating: String,
    val tags: List<String>,
    val seasons: List<NavigationNode>,
    val episodes: List<Entry>,
    val bonusSections: List<Section>,
    val followed: Boolean,
    val focusEpisodeId: String,
    val lastProgressMs: Long,
)

class BiliApiException(
    val code: Int,
    val rawMessage: String,
    label: String,
) : Failure(label)

/**
 * Translates Bilibili API business error codes into clear, actionable human-readable Chinese messages
 * instead of silently swallowing errors into a generic "no tracks" exception.
 */
fun translateBiliError(
    code: Int,
    message: String = "",
    isLoggedIn: Boolean = false,
    isUpowerExclusive: Boolean = false,
): String {
    val msg = message.trim()
    val lower = msg.lowercase()
    if (isUpowerExclusive) {
        return "该视频为 UP 主充电专属内容（当前账号无权限）"
    }
    return when (code) {
        -10403 ->
            when {
                "地区" in msg || "区域" in msg || "版权" in msg || "area" in lower || "region" in lower ->
                    "抱歉，当前所在地区受版权限制无法观看"
                "付费" in msg || "单片" in msg || "券" in msg || "购买" in msg || "pay" in lower ->
                    "该影片为付费点播内容，请在 B 站解锁后观看"
                "大会员" in msg || "会员" in msg || "vip" in lower ->
                    if (isLoggedIn) "该内容需要哔哩哔哩大会员观看"
                    else "该内容需要哔哩哔哩大会员观看（请先扫码登录）"
                else -> "当前账号无权播放该版权内容（可能需要大会员或受地区限制）"
            }
        -404,
        62002,
        62004,
        62012 -> "视频已失效、被删除或正在审核中"
        -403 -> "该视频为 UP 主充电专属内容或受访问权限限制"
        -101 -> "账号登录已失效，请重新扫码登录"
        -352,
        -412 -> "触发 B 站访问频率校验，请稍后再试"
        -400,
        87007,
        87008 -> "该视频不支持当前播放模式或需在客户端解锁"
        else -> if (msg.isNotBlank() && msg.length <= 48) "B 站暂不可用：$msg ($code)" else "B 站暂不可用 · $code"
    }
}

package dev.njzy.purevideo.core.source.bili

import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.source.url
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.Locale
import java.util.TreeMap
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import javax.crypto.spec.SecretKeySpec
import okhttp3.Cookie
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Bilibili official Web RSA-2048 public key for `correspondPath` cookie refresh. */
private const val BILI_CORRESPOND_PUBLIC_KEY_B64 =
    "MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQDLgd2OAkcGVtoE3ThUREbio0Eg" +
        "Uc/prcajMKXvkCKFCWhJYJcLkcM2DKKcSeFpD/j6Boy538YXnR6VhcuUJOhH2x71" +
        "nzPjfdTcqMz7djHum0qSZA0AyCBDABUqCrfNgCiJ00Ra7GmRj+YCK1NJEuewlb40" +
        "JNrRuoEUXpabUzGB8QIDAQAB"

private val REFRESH_CSRF_HTML_REGEX = Regex("""<div\s+id="1-name">([a-zA-Z0-9]+)</div>""")
private val SECURE_RANDOM = SecureRandom()

fun parseCookieMap(raw: String): LinkedHashMap<String, String> {
    val map = LinkedHashMap<String, String>()
    if (raw.isBlank()) return map
    for (part in raw.split(';')) {
        val trimmed = part.trim()
        if (trimmed.isEmpty()) continue
        val eq = trimmed.indexOf('=')
        if (eq <= 0) continue
        val key = trimmed.substring(0, eq).trim()
        val value = trimmed.substring(eq + 1).trim()
        if (key.isNotEmpty()) {
            map[key] = value
        }
    }
    return map
}

fun formatCookieMap(map: Map<String, String>): String =
    map.entries
        .filter { (k, v) -> k.isNotBlank() && v.isNotBlank() }
        .joinToString("; ") { (k, v) -> "$k=$v" }

/**
 * Merges multiple cookie strings into a single deduplicated `Cookie` header.
 * Later non-blank values override earlier keys while preserving order.
 */
fun mergeCookies(vararg cookieStrings: String): String {
    val merged = LinkedHashMap<String, String>()
    for (raw in cookieStrings) {
        if (raw.isBlank()) continue
        for ((k, v) in parseCookieMap(raw)) {
            if (v.isNotBlank() || k !in merged) {
                merged[k] = v
            }
        }
    }
    return formatCookieMap(merged)
}

/**
 * Extracts `name=value` pairs from HTTP `Set-Cookie` headers and merges them over [existing].
 */
fun mergeCookiesWithSetCookie(existing: String, setCookieHeaders: List<String>): String {
    val updates =
        setCookieHeaders
            .mapNotNull { header ->
                val pair = header.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq > 0) pair else null
            }
            .joinToString("; ")
    return mergeCookies(existing, updates)
}

fun extractCookieValueRaw(cookie: String, name: String): String {
    if (cookie.isBlank() || name.isBlank()) return ""
    return parseCookieMap(cookie)[name].orEmpty()
}

/**
 * Supports both legacy raw cookie strings AND JSON-encoded [BiliCredentials] secrets.
 */
fun extractCookieValueFromSecret(secret: String, name: String): String {
    if (secret.isBlank() || name.isBlank()) return ""
    val creds = BiliCredentials.decodeSecret(secret)
    return extractCookieValueRaw(creds.cookie, name)
}

/**
 * Generates Bilibili's `b_lsid` anti-risk fingerprint: `${8 uppercase hex}_${uppercase hex timestamp}`.
 */
fun generateBiliLsid(
    nowMs: Long = System.currentTimeMillis(),
    randomHex8: String? = null,
): String {
    val prefix =
        randomHex8?.take(8)?.uppercase(Locale.US)?.padStart(8, '0')
            ?: buildString(8) {
                repeat(8) {
                    append(Integer.toHexString(SECURE_RANDOM.nextInt(16)).uppercase(Locale.US))
                }
            }
    val tsHex = java.lang.Long.toHexString(nowMs.coerceAtLeast(0L)).uppercase(Locale.US)
    return "${prefix}_$tsHex"
}

/**
 * Generates Bilibili's `_uuid` browser fingerprint (`8-4-4-4-12` + 5-digit ms + `infoc`).
 */
fun generateBiliUuid(nowMs: Long = System.currentTimeMillis()): String {
    val base = UUID.randomUUID().toString().uppercase(Locale.US)
    val suffix = String.format(Locale.US, "%05d", Math.floorMod(nowMs, 100_000L))
    return "${base}${suffix}infoc"
}

fun generateFallbackBuvid3(): String = "${UUID.randomUUID().toString().uppercase(Locale.US)}infoc"

/** Public Android-HD / TV OAuth client credentials used by open-source Bilibili clients (PiliPlus / BV). */
internal const val BILI_APP_KEY = "dfca71928277209b"
internal const val BILI_APP_SEC = "b5475a8825547a4fc26c7d518eaaa02e"

private fun percentEncodeRfc3986(raw: String): String =
    URLEncoder.encode(raw, "UTF-8")
        .replace("+", "%20")
        .replace("*", "%2A")
        .replace("%7E", "~")

/**
 * Pure JVM Bilibili App API parameter signer (`appkey` + `ts` + `md5(sorted_query + appsec)`).
 * Returns a deterministic sorted map containing the original parameters plus `appkey`, `ts`, and `sign`.
 */
fun signBiliAppParams(
    params: Map<String, String>,
    appKey: String = BILI_APP_KEY,
    appSec: String = BILI_APP_SEC,
    nowSec: Long = System.currentTimeMillis() / 1000L,
): LinkedHashMap<String, String> {
    val base = TreeMap<String, String>()
    params.forEach { (k, v) -> if (k != "sign") base[k] = v }
    base["appkey"] = appKey
    base["ts"] = nowSec.toString()
    val encodedQuery =
        base.entries.joinToString("&") { (k, v) ->
            "${percentEncodeRfc3986(k)}=${percentEncodeRfc3986(v)}"
        }
    val digest = MessageDigest.getInstance("MD5").digest((encodedQuery + appSec).toByteArray(Charsets.UTF_8))
    val sign = digest.joinToString("") { "%02x".format(it) }
    val out = LinkedHashMap<String, String>(base.size + 1)
    out.putAll(base)
    out["sign"] = sign
    return out
}

/** Pure JVM parser for `data.cookie_info.cookies` returned by `/x/passport-tv-login/qrcode/poll`. */
fun parseTvQrCookies(cookieInfo: JSONObject?): String {
    val arr = cookieInfo?.optJSONArray("cookies") ?: return ""
    val pairs = mutableListOf<String>()
    for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        val name = obj.optString("name").trim()
        val value = obj.optString("value").trim()
        if (name.isNotEmpty() && value.isNotEmpty()) {
            pairs += "$name=$value"
        }
    }
    return mergeCookies(pairs.joinToString("; "))
}

/**
 * Computes Bilibili's official `GenWebTicket` HMAC-SHA256 `hexsign` (`key = "XgwSnGZ1p"`, `msg = "ts$tsSec"`).
 */
fun computeBiliTicketHexSign(timestampSec: Long): String {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec("XgwSnGZ1p".toByteArray(Charsets.UTF_8), "HmacSHA256"))
    val digest = mac.doFinal("ts$timestampSec".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

/** Deterministic 32-char lowercase hex `buvid_fp` derived from `buvid3` + browser UA. */
fun generateBuvidFp(buvid3: String): String {
    val md = MessageDigest.getInstance("MD5")
    val bytes = md.digest("$buvid3|$BILI_USER_AGENT".toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

/**
 * Encrypts `"refresh_<timestampMs>"` with Bilibili's RSA-OAEP (SHA-256 + MGF1-SHA256) public key
 * and returns the lowercase hex `correspondPath`.
 */
fun generateCorrespondPath(timestampMs: Long): String {
    val keyBytes = Base64.getDecoder().decode(BILI_CORRESPOND_PUBLIC_KEY_B64)
    val publicKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
    val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
    val oaepSpec =
        OAEPParameterSpec(
            "SHA-256",
            "MGF1",
            MGF1ParameterSpec.SHA256,
            PSource.PSpecified.DEFAULT,
        )
    cipher.init(Cipher.ENCRYPT_MODE, publicKey, oaepSpec)
    val encrypted = cipher.doFinal("refresh_$timestampMs".toByteArray(Charsets.UTF_8))
    return buildString(encrypted.size * 2) {
        for (b in encrypted) {
            append(String.format(Locale.US, "%02x", b.toInt() and 0xFF))
        }
    }
}

fun parseRefreshCsrfFromHtml(html: String): String =
    REFRESH_CSRF_HTML_REGEX.find(html)?.groupValues?.getOrNull(1).orEmpty()

sealed interface CookieRefreshOutcome {
    data object Skipped : CookieRefreshOutcome
    data class Valid(
        val checkedAtMs: Long,
        val accessKeyExpiresSec: Long = 0L,
    ) : CookieRefreshOutcome
    data class Refreshed(val updatedCredentials: BiliCredentials) : CookieRefreshOutcome
    data object Expired : CookieRefreshOutcome
    data class Failed(val reason: String) : CookieRefreshOutcome
}

sealed interface AppOAuthInfoStatus {
    data class Active(
        val expiresAtSec: Long,
        val needsRefresh: Boolean,
    ) : AppOAuthInfoStatus
    data object Expired : AppOAuthInfoStatus
    data class Unknown(val reason: String) : AppOAuthInfoStatus
}

internal const val COOKIE_CHECK_INTERVAL_MS = 24L * 3600L * 1000L
internal const val ACCESS_KEY_RENEW_LEAD_SEC = 7L * 24L * 3600L
private val OAUTH2_EXPIRED_CODES = setOf(-101, -104, -663, 61000, 86000)

/**
 * Builds consistent anti-risk headers (`User-Agent`, `Accept-Language`, persistent `Buvid`,
 * and activated device fingerprint `Cookie`) for Bilibili Passport OAuth2 calls.
 */
fun buildBiliAppOAuthHeaders(creds: BiliCredentials): Map<String, String> =
    buildMap {
        put("User-Agent", BILI_USER_AGENT)
        put("Accept-Language", "zh-CN,zh;q=0.9")
        val buvid = creds.buvid3.ifBlank { extractCookieValueRaw(creds.cookie, "buvid3") }
        if (buvid.isNotBlank()) put("Buvid", buvid)
        val fpCookie = creds.fingerprintCookie()
        if (fpCookie.isNotBlank()) put("Cookie", fpCookie)
    }

/**
 * Pure JVM parser for `GET https://passport.bilibili.com/x/passport-login/oauth2/info`.
 * Backfills authoritative server `expires_in` even for accounts upgraded from older builds.
 */
fun parseAppOAuthInfoResponse(
    root: JSONObject,
    nowMs: Long = System.currentTimeMillis(),
): AppOAuthInfoStatus {
    val code = root.optInt("code", -1)
    if (code in OAUTH2_EXPIRED_CODES) return AppOAuthInfoStatus.Expired
    if (code != 0) return AppOAuthInfoStatus.Unknown("oauth2_info_code_$code")
    val data = root.optJSONObject("data") ?: return AppOAuthInfoStatus.Unknown("oauth2_info_missing_data")
    val expiresInSec = data.optLong("expires_in", 0L).coerceAtLeast(0L)
    val expiresAtSec = if (expiresInSec > 0L) (nowMs / 1000L) + expiresInSec else 0L
    val refreshFlag = data.optBoolean("refresh", false)
    val nearExpiry = expiresInSec in 1L..ACCESS_KEY_RENEW_LEAD_SEC
    return AppOAuthInfoStatus.Active(
        expiresAtSec = expiresAtSec,
        needsRefresh = refreshFlag || nearExpiry,
    )
}

/**
 * Pure JVM parser for `POST https://passport.bilibili.com/api/v2/oauth2/refresh_token`.
 * Atomically extracts rotated `token_info.{access_token, refresh_token, expires_in}` AND
 * synchronized Web `cookie_info.cookies` (`SESSDATA`, `bili_jct`, `DedeUserID`).
 */
fun parseAppOAuthRefreshResponse(
    root: JSONObject,
    existing: BiliCredentials,
    nowMs: Long = System.currentTimeMillis(),
): CookieRefreshOutcome {
    val code = root.optInt("code", -1)
    if (code in OAUTH2_EXPIRED_CODES) return CookieRefreshOutcome.Expired
    if (code != 0) return CookieRefreshOutcome.Failed("oauth2_refresh_code_$code")

    val data = root.optJSONObject("data") ?: return CookieRefreshOutcome.Failed("oauth2_missing_data")
    val tokenInfo = data.optJSONObject("token_info") ?: data
    val newAccessKey = tokenInfo.optString("access_token").trim().ifBlank { existing.accessKey }
    val newRefreshToken = tokenInfo.optString("refresh_token").trim().ifBlank { existing.refreshToken }
    val expiresInSec = tokenInfo.optLong("expires_in", 0L).coerceAtLeast(0L)
    val newExpiresSec =
        if (expiresInSec > 0L) (nowMs / 1000L) + expiresInSec
        else existing.accessKeyExpiresSec

    val parsedCookies = parseTvQrCookies(data.optJSONObject("cookie_info"))
    val mergedCookie =
        if (parsedCookies.isNotBlank()) mergeCookies(existing.cookie, parsedCookies)
        else existing.cookie
    if (
        newAccessKey.isBlank() ||
            extractCookieValueRaw(mergedCookie, "SESSDATA").isBlank() ||
            extractCookieValueRaw(mergedCookie, "bili_jct").isBlank()
    ) {
        return CookieRefreshOutcome.Failed("oauth2_missing_tokens")
    }
    return CookieRefreshOutcome.Refreshed(
        existing.copy(
            cookie = mergedCookie,
            refreshToken = newRefreshToken,
            accessKey = newAccessKey,
            accessKeyExpiresSec = newExpiresSec,
            lastCookieCheckMs = nowMs,
        )
    )
}

fun isBiliAccessKeyNearExpiry(creds: BiliCredentials, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (creds.accessKey.isBlank() || creds.accessKeyExpiresSec <= 0L) return false
    return (nowMs / 1000L) >= creds.accessKeyExpiresSec - ACCESS_KEY_RENEW_LEAD_SEC
}

fun shouldCheckBiliSessionKeepAlive(creds: BiliCredentials, nowMs: Long = System.currentTimeMillis()): Boolean {
    if (!creds.isLoggedIn || creds.refreshToken.isBlank()) return false
    if (isBiliAccessKeyNearExpiry(creds, nowMs)) return true
    if (creds.lastCookieCheckMs <= 0L) return true
    return (nowMs - creds.lastCookieCheckMs) >= COOKIE_CHECK_INTERVAL_MS
}

object BiliAuth {
    private fun getRaw(targetUrl: String, headers: Map<String, String>): Pair<Int, String> {
        val b = Request.Builder().url(safe(targetUrl)).get()
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            return r.code to (r.body?.string().orEmpty())
        }
    }

    private fun postFormRaw(
        targetUrl: String,
        headers: Map<String, String>,
        form: Map<String, String>,
    ): Triple<Int, String, List<String>> {
        val body =
            form.entries.joinToString("&") { (k, v) ->
                "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
            }
        val b = Request.Builder().url(safe(targetUrl)).post(body.toRequestBody())
        headers.forEach { (k, v) -> b.header(k, v) }
        b.header("Content-Type", "application/x-www-form-urlencoded")
        b.header("Origin", BILI_ORIGIN)
        client.newCall(b.build()).execute().use { r ->
            return Triple(r.code, r.body?.string().orEmpty(), r.headers.values("Set-Cookie"))
        }
    }

    fun generateQr(): JSONObject {
        // Primary: TV / Android-HD QR login — yields BOTH App `access_key` AND full Web cookies in one scan!
        val tvResult =
            runCatching {
                val signed =
                    signBiliAppParams(
                        mapOf(
                            "local_id" to "0",
                            "platform" to "android",
                            "mobi_app" to "android_hd",
                        )
                    )
                val query =
                    signed.entries.joinToString("&") { (k, v) ->
                        "${percentEncodeRfc3986(k)}=${percentEncodeRfc3986(v)}"
                    }
                val req =
                    Request.Builder()
                        .url(safe("${BILI_TV_QR_API}auth_code?$query"))
                        .post(ByteArray(0).toRequestBody())
                        .header("User-Agent", BILI_USER_AGENT)
                        .build()
                client.newCall(req).execute().use { r ->
                    if (r.code !in 200..299) return@use null
                    val root = JSONObject(r.body?.string().orEmpty())
                    if (root.optInt("code", -1) != 0) return@use null
                    val data = root.optJSONObject("data") ?: return@use null
                    val qrUrl = data.optString("url").trim()
                    val authCode = data.optString("auth_code").trim()
                    if (qrUrl.isBlank() || authCode.isBlank()) return@use null
                    JSONObject()
                        .put("url", qrUrl)
                        .put("qrcode_key", "tv:$authCode")
                }
            }.getOrNull()
        if (tvResult != null) return tvResult

        // Fallback: legacy Web QR login
        val (_, text) = getRaw(BILI_QR_API + "generate", BILI_BROWSER_HEADERS)
        return JSONObject(text).getJSONObject("data")
    }

    fun pollQr(qrcodeKey: String): Pair<Int, SourceInstance?> {
        if (qrcodeKey.startsWith("tv:")) {
            return pollTvQr(qrcodeKey.removePrefix("tv:"))
        }
        val pollUrl = url(BILI_QR_API + "poll", "qrcode_key" to qrcodeKey)
        val req =
            Request.Builder()
                .url(safe(pollUrl))
                .apply { BILI_BROWSER_HEADERS.forEach { (k, v) -> header(k, v) } }
                .get()
                .build()
        client.newCall(req).execute().use { r ->
            val bodyJson = JSONObject(r.body?.string().orEmpty())
            val data = bodyJson.optJSONObject("data") ?: JSONObject()
            val code = data.optInt("code", -1)
            if (code != 0) return code to null

            val parsedCookies =
                Cookie.parseAll(safe(BILI_QR_API), r.headers)
                    .joinToString("; ") { "${it.name}=${it.value}" }
            val mergedCookie = mergeCookiesWithSetCookie(parsedCookies, r.headers.values("Set-Cookie"))
            val refreshToken = data.optString("refresh_token").trim()

            val (_, navText) =
                getRaw(
                    BILI_API + "web-interface/nav",
                    BILI_BROWSER_HEADERS + ("Cookie" to mergedCookie),
                )
            val nav = JSONObject(navText).getJSONObject("data")
            check(nav.optBoolean("isLogin", false)) { "QR login nav verification failed" }

            val creds =
                BiliCredentials(
                    cookie = mergedCookie,
                    refreshToken = refreshToken,
                    lastCookieCheckMs = System.currentTimeMillis(),
                )
            return 0 to
                SourceInstance(
                    kind = Kind.BILI,
                    name = "B 站 · " + nav.optString("uname").ifBlank { "用户" },
                    secret = creds.encodeSecret(),
                    accountScope = nav.optString("mid"),
                )
        }
    }

    private fun pollTvQr(authCode: String): Pair<Int, SourceInstance?> {
        val signed =
            signBiliAppParams(
                mapOf(
                    "auth_code" to authCode.trim(),
                    "local_id" to "0",
                )
            )
        val query =
            signed.entries.joinToString("&") { (k, v) ->
                "${percentEncodeRfc3986(k)}=${percentEncodeRfc3986(v)}"
            }
        val req =
            Request.Builder()
                .url(safe("${BILI_TV_QR_API}poll?$query"))
                .post(ByteArray(0).toRequestBody())
                .header("User-Agent", BILI_USER_AGENT)
                .build()
        client.newCall(req).execute().use { r ->
            val root = JSONObject(r.body?.string().orEmpty())
            val code = root.optInt("code", -1)
            // TV QR poll codes: 0=success, 86039=unscanned, 86090=scanned waiting confirm, 86038=expired
            if (code != 0) return code to null
            val data = root.optJSONObject("data") ?: return -1 to null
            val tokenInfo = data.optJSONObject("token_info")
            val accessToken =
                data.optString("access_token").trim().ifBlank {
                    tokenInfo?.optString("access_token").orEmpty().trim()
                }
            val refreshToken =
                data.optString("refresh_token").trim().ifBlank {
                    tokenInfo?.optString("refresh_token").orEmpty().trim()
                }
            val expiresInSec =
                data.optLong("expires_in", 0L).takeIf { it > 0L }
                    ?: tokenInfo?.optLong("expires_in", 0L)?.coerceAtLeast(0L)
                    ?: 0L
            val nowMs = System.currentTimeMillis()
            val mergedCookie = parseTvQrCookies(data.optJSONObject("cookie_info"))
            val fallbackMid = data.optLong("mid", 0L).takeIf { it > 0L }?.toString().orEmpty()

            val nav =
                runCatching {
                    val (_, navText) =
                        getRaw(
                            BILI_API + "web-interface/nav",
                            BILI_BROWSER_HEADERS + ("Cookie" to mergedCookie),
                        )
                    JSONObject(navText).optJSONObject("data")
                }.getOrNull()
            val uname = nav?.optString("uname").orEmpty().ifBlank { "用户" }
            val resolvedMid = nav?.optString("mid").orEmpty().ifBlank { fallbackMid }

            val creds =
                BiliCredentials(
                    cookie = mergedCookie,
                    refreshToken = refreshToken,
                    accessKey = accessToken,
                    accessKeyExpiresSec = if (expiresInSec > 0L) (nowMs / 1000L) + expiresInSec else 0L,
                    lastCookieCheckMs = nowMs,
                )
            return 0 to
                SourceInstance(
                    kind = Kind.BILI,
                    name = "B 站 · $uname",
                    secret = creds.encodeSecret(),
                    accountScope = resolvedMid,
                )
        }
    }

    /**
     * Queries `GET https://passport.bilibili.com/x/passport-login/oauth2/info` (AppSign) to check
     * authoritative `access_key` validity and server-side `expires_in` (aligning with PiliPlus / BV / bilimiao2).
     */
    fun checkAppOAuthInfo(
        creds: BiliCredentials,
        nowMs: Long = System.currentTimeMillis(),
        getFn: (String, Map<String, String>) -> Pair<Int, String> = ::getRaw,
    ): AppOAuthInfoStatus {
        if (creds.accessKey.isBlank()) return AppOAuthInfoStatus.Unknown("missing_access_key")
        val signed =
            signBiliAppParams(
                mapOf("access_key" to creds.accessKey),
                nowSec = nowMs / 1000L,
            )
        val query =
            signed.entries.joinToString("&") { (k, v) ->
                "${percentEncodeRfc3986(k)}=${percentEncodeRfc3986(v)}"
            }
        val headers = buildBiliAppOAuthHeaders(creds)
        val (httpCode, bodyText) =
            runCatching { getFn("$BILI_OAUTH2_INFO_API?$query", headers) }.getOrElse {
                return AppOAuthInfoStatus.Unknown("network_oauth2_info")
            }
        if (httpCode !in 200..299) return AppOAuthInfoStatus.Unknown("oauth2_info_http_$httpCode")
        val json =
            runCatching { JSONObject(bodyText) }.getOrNull()
                ?: return AppOAuthInfoStatus.Unknown("invalid_oauth2_info_json")
        val status = parseAppOAuthInfoResponse(json, nowMs = nowMs)
        runCatching {
            android.util.Log.i(
                "PureVideoBiliAuth",
                "oauth2/info http=$httpCode code=${json.optInt("code", -1)} status=$status",
            )
        }
        return status
    }

    /**
     * Executes App/TV OAuth2 token + cookie dual refresh via
     * `POST https://passport.bilibili.com/x/passport-login/oauth2/refresh_token` (AppSign + `Buvid`),
     * falling back once to legacy `POST /api/v2/oauth2/refresh_token` only on transport/endpoint errors
     * (never retrying an already definitively expired `refresh_token`).
     */
    fun refreshAppOAuthToken(
        creds: BiliCredentials,
        nowMs: Long = System.currentTimeMillis(),
        postFormFn: (String, Map<String, String>, Map<String, String>) -> Triple<Int, String, List<String>> = ::postFormRaw,
    ): CookieRefreshOutcome {
        if (creds.accessKey.isBlank() || creds.refreshToken.isBlank()) return CookieRefreshOutcome.Skipped
        val signed =
            signBiliAppParams(
                mapOf(
                    "access_token" to creds.accessKey,
                    "refresh_token" to creds.refreshToken,
                ),
                nowSec = nowMs / 1000L,
            )
        val headers = buildBiliAppOAuthHeaders(creds)
        val endpoints = listOf(BILI_OAUTH2_REFRESH_API, BILI_OAUTH2_REFRESH_LEGACY_API)
        var lastFailure: CookieRefreshOutcome = CookieRefreshOutcome.Failed("network_oauth2_refresh")
        for (endpoint in endpoints) {
            val response =
                try {
                    postFormFn(endpoint, headers, signed)
                } catch (_: Throwable) {
                    lastFailure = CookieRefreshOutcome.Failed("network_oauth2_refresh")
                    continue
                }
            val (httpCode, bodyText, _) = response
            if (httpCode !in 200..299) {
                lastFailure = CookieRefreshOutcome.Failed("oauth2_http_$httpCode")
                continue
            }
            val json = runCatching { JSONObject(bodyText) }.getOrNull()
            if (json == null) {
                lastFailure = CookieRefreshOutcome.Failed("invalid_oauth2_json")
                continue
            }
            val parsed = parseAppOAuthRefreshResponse(json, creds, nowMs = nowMs)
            runCatching {
                val label =
                    when (parsed) {
                        is CookieRefreshOutcome.Refreshed -> "Refreshed(expiresSec=${parsed.updatedCredentials.accessKeyExpiresSec})"
                        is CookieRefreshOutcome.Failed -> "Failed(${parsed.reason})"
                        else -> parsed.javaClass.simpleName
                    }
                android.util.Log.i(
                    "PureVideoBiliAuth",
                    "oauth2/refresh endpoint=${endpoint.substringAfter(".com")} http=$httpCode code=${json.optInt("code", -1)} outcome=$label",
                )
            }
            if (parsed is CookieRefreshOutcome.Refreshed || parsed is CookieRefreshOutcome.Expired) {
                return parsed
            }
            lastFailure = parsed
        }
        return lastFailure
    }

    /**
     * Channel-aware Bilibili session keep-alive & renewal aligned with PiliPlus / BV / bilimiao2:
     * - TV/Android-HD OAuth2 logins (`accessKey.isNotBlank()`): checks `oauth2/info` (catching
     *   near-expiry/revoked `access_key` and backfilling `accessKeyExpiresSec` for upgraded accounts)
     *   AND Web `cookie/info`; whenever either needs refresh or returns `-101`, invokes App OAuth2
     *   `x/passport-login/oauth2/refresh_token` (with `api/v2` fallback) instead of Web `cookie/refresh`.
     * - Legacy Web QR logins (`accessKey.isBlank()`): executes RSA-OAEP Web Cookie rotation
     *   (`correspond/1/<hex>` -> `cookie/refresh` -> validate Set-Cookie & persist via
     *   [onBeforeConfirmWebRefresh] -> `confirm/refresh`).
     * Never logs or exposes any cookie/token value.
     */
    fun checkAndRefreshCookie(
        creds: BiliCredentials,
        force: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        onBeforeConfirmWebRefresh: ((BiliCredentials) -> Unit)? = null,
        getFn: (String, Map<String, String>) -> Pair<Int, String> = ::getRaw,
        postFormFn: (String, Map<String, String>, Map<String, String>) -> Triple<Int, String, List<String>> = ::postFormRaw,
    ): CookieRefreshOutcome {
        if (!creds.isLoggedIn || creds.refreshToken.isBlank()) return CookieRefreshOutcome.Skipped
        val accessKeyNearExpiry = isBiliAccessKeyNearExpiry(creds, nowMs)
        if (
            !force &&
                !accessKeyNearExpiry &&
                creds.lastCookieCheckMs > 0L &&
                nowMs - creds.lastCookieCheckMs < COOKIE_CHECK_INTERVAL_MS
        ) {
            return CookieRefreshOutcome.Skipped
        }

        val isAppOAuthChannel = creds.accessKey.isNotBlank()
        val oldCsrf = extractCookieValueRaw(creds.cookie, "bili_jct")

        // TV/HD OAuth2 channel: if Web cookie/csrf is missing or cached access_key is near expiry, renew directly via OAuth2
        if (isAppOAuthChannel && (oldCsrf.isBlank() || accessKeyNearExpiry)) {
            return refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
        }
        if (oldCsrf.isBlank()) return CookieRefreshOutcome.Skipped

        // TV/HD OAuth2 channel: proactively probe `oauth2/info` so expired/near-expiry access_key
        // (including upgraded legacy accounts missing `accessKeyExpiresSec`) is caught early!
        var observedAccessKeyExpiresSec = creds.accessKeyExpiresSec
        if (isAppOAuthChannel) {
            when (val oauthStatus = checkAppOAuthInfo(creds, nowMs = nowMs, getFn = getFn)) {
                is AppOAuthInfoStatus.Expired -> {
                    return refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
                }
                is AppOAuthInfoStatus.Active -> {
                    if (oauthStatus.expiresAtSec > 0L) {
                        observedAccessKeyExpiresSec = oauthStatus.expiresAtSec
                    }
                    if (oauthStatus.needsRefresh) {
                        return refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
                    }
                }
                is AppOAuthInfoStatus.Unknown -> Unit
            }
        }

        val fullCookie = mergeCookies(creds.fingerprintCookie(), creds.cookie)
        val headers = BILI_BROWSER_HEADERS + ("Cookie" to fullCookie)

        // Step 1: Query Web cookie/info
        val infoUrl = url(BILI_PASSPORT_API + "cookie/info", "csrf" to oldCsrf)
        val (infoHttp, infoText) = runCatching { getFn(infoUrl, headers) }.getOrElse {
            return if (isAppOAuthChannel && force) {
                refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
            } else {
                CookieRefreshOutcome.Failed("network_info")
            }
        }
        if (infoHttp !in 200..299) {
            return if (isAppOAuthChannel && force) {
                refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
            } else {
                CookieRefreshOutcome.Failed("http_$infoHttp")
            }
        }
        val infoJson = runCatching { JSONObject(infoText) }.getOrNull()
            ?: return CookieRefreshOutcome.Failed("invalid_info_json")
        val infoCode = infoJson.optInt("code", -1)
        if (infoCode == -101) {
            // App/TV OAuth2 refresh_token can resurrect BOTH access_key and SESSDATA even after Web -101!
            return if (isAppOAuthChannel) {
                refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
            } else {
                CookieRefreshOutcome.Expired
            }
        }
        if (infoCode != 0) {
            return if (isAppOAuthChannel && force) {
                refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
            } else {
                CookieRefreshOutcome.Failed("info_code_$infoCode")
            }
        }

        val infoData = infoJson.optJSONObject("data") ?: JSONObject()
        val needsRefresh = infoData.optBoolean("refresh", false)
        if (!needsRefresh) {
            // On explicit forced recovery for App OAuth2 (e.g. postAppForm -101 while Web cookie still passed),
            // rotate via OAuth2 so access_key is refreshed too.
            return if (isAppOAuthChannel && force) {
                refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
            } else {
                CookieRefreshOutcome.Valid(
                    checkedAtMs = nowMs,
                    accessKeyExpiresSec = observedAccessKeyExpiresSec,
                )
            }
        }

        // TV/HD OAuth2 channel: NEVER feed App OAuth refresh_token into Web cookie/refresh!
        if (isAppOAuthChannel) {
            return refreshAppOAuthToken(creds, nowMs = nowMs, postFormFn = postFormFn)
        }

        // Legacy Web QR channel: RSA-OAEP correspond -> cookie/refresh -> persist -> confirm/refresh
        val timestamp = infoData.optLong("timestamp", nowMs)
        val correspondPath = runCatching { generateCorrespondPath(timestamp) }.getOrElse {
            return CookieRefreshOutcome.Failed("rsa_encrypt")
        }

        val correspondUrl = "https://www.bilibili.com/correspond/1/$correspondPath"
        val (corrHttp, corrHtml) = runCatching { getFn(correspondUrl, headers) }.getOrElse {
            return CookieRefreshOutcome.Failed("network_correspond")
        }
        if (corrHttp !in 200..299) return CookieRefreshOutcome.Failed("correspond_http_$corrHttp")
        val refreshCsrf = parseRefreshCsrfFromHtml(corrHtml)
        if (refreshCsrf.isBlank()) return CookieRefreshOutcome.Failed("missing_refresh_csrf")

        val (refHttp, refText, setCookies) =
            runCatching {
                postFormFn(
                    BILI_PASSPORT_API + "cookie/refresh",
                    headers,
                    mapOf(
                        "csrf" to oldCsrf,
                        "refresh_csrf" to refreshCsrf,
                        "source" to "main_web",
                        "refresh_token" to creds.refreshToken,
                    ),
                )
            }.getOrElse {
                return CookieRefreshOutcome.Failed("network_refresh")
            }
        if (refHttp !in 200..299) return CookieRefreshOutcome.Failed("refresh_http_$refHttp")
        val refJson = runCatching { JSONObject(refText) }.getOrNull()
            ?: return CookieRefreshOutcome.Failed("invalid_refresh_json")
        if (refJson.optInt("code", -1) != 0) {
            return CookieRefreshOutcome.Failed("refresh_code_${refJson.optInt("code")}")
        }
        val refData = refJson.optJSONObject("data") ?: JSONObject()
        val newRefreshToken = refData.optString("refresh_token").ifBlank { creds.refreshToken }
        val rotatedCookies = mergeCookiesWithSetCookie("", setCookies)
        if (
            extractCookieValueRaw(rotatedCookies, "SESSDATA").isBlank() ||
                extractCookieValueRaw(rotatedCookies, "bili_jct").isBlank()
        ) {
            return CookieRefreshOutcome.Failed("missing_new_cookie")
        }
        val newAccountCookie = mergeCookiesWithSetCookie(creds.cookie, setCookies)
        val newCsrf = extractCookieValueRaw(newAccountCookie, "bili_jct")

        val updated =
            creds.copy(
                cookie = newAccountCookie,
                refreshToken = newRefreshToken,
                lastCookieCheckMs = nowMs,
            )

        // Durably persist BEFORE calling confirm/refresh so revoking the old cookie can never brick the vault!
        runCatching { onBeforeConfirmWebRefresh?.invoke(updated) }

        val newHeaders =
            BILI_BROWSER_HEADERS +
                ("Cookie" to mergeCookies(creds.fingerprintCookie(), newAccountCookie))
        runCatching {
            postFormFn(
                BILI_PASSPORT_API + "confirm/refresh",
                newHeaders,
                mapOf(
                    "csrf" to newCsrf,
                    "refresh_token" to creds.refreshToken,
                ),
            )
        }

        return CookieRefreshOutcome.Refreshed(updated)
    }

    /**
     * Activates the current `buvid3` device fingerprint on Bilibili's Gaia Gateway
     * (`POST /x/internal/gaia-gateway/ExClimbWuzhi`) so sensitive Web write APIs
     * (`coin/add`, `archive/like/triple`) pass risk control instead of returning `-403`.
     */
    fun activateBuvid(cookieHeader: String): Boolean {
        if (cookieHeader.isBlank()) return false
        val pngBytes = ByteArray(44)
        SECURE_RANDOM.nextBytes(pngBytes)
        // PNG IEND chunk marker (0, 0, 0, 0, 'I', 'E', 'N', 'D')
        pngBytes[32] = 0
        pngBytes[33] = 0
        pngBytes[34] = 0
        pngBytes[35] = 0
        pngBytes[36] = 73
        pngBytes[37] = 69
        pngBytes[38] = 78
        pngBytes[39] = 68
        val b64 = Base64.getEncoder().encodeToString(pngBytes)
        val bfe9 = if (b64.length > 50) b64.substring(b64.length - 50) else b64
        val innerPayload =
            JSONObject()
                .put("3064", 1)
                .put("39c8", "333.1387.fp.risk")
                .put(
                    "3c43",
                    JSONObject()
                        .put("adca", "Linux")
                        .put("bfe9", bfe9),
                )
                .toString()
        val bodyStr = JSONObject().put("payload", innerPayload).toString()
        val req =
            Request.Builder()
                .url(safe(BILI_API + "internal/gaia-gateway/ExClimbWuzhi"))
                .post(bodyStr.toRequestBody())
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", BILI_USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Referer", BILI_HOME)
                .header("Origin", BILI_ORIGIN)
                .header("Cookie", cookieHeader)
                .build()
        return runCatching {
            client.newCall(req).execute().use { r ->
                if (r.code !in 200..299) return@use false
                val j = JSONObject(r.body?.string().orEmpty())
                j.optInt("code", -1) == 0
            }
        }.getOrDefault(false)
    }

    /**
     * Fetches official Bilibili Web risk-control `bili_ticket` via
     * `POST https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket`.
     * Returns `(ticket, expiresAtSec)` on success or `null` on failure.
     */
    fun fetchWebTicket(
        csrf: String,
        cookieHeader: String,
        nowSec: Long = System.currentTimeMillis() / 1000L,
    ): Pair<String, Long>? {
        val hexsign = computeBiliTicketHexSign(nowSec)
        val ticketUrl =
            url(
                "https://api.bilibili.com/bapis/bilibili.api.ticket.v1.Ticket/GenWebTicket",
                "key_id" to "ec02",
                "hexsign" to hexsign,
                "context[ts]" to nowSec,
                "csrf" to csrf.trim(),
            )
        val req =
            Request.Builder()
                .url(safe(ticketUrl))
                .post(ByteArray(0).toRequestBody())
                .header("User-Agent", BILI_USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Referer", BILI_HOME)
                .header("Origin", BILI_ORIGIN)
                .apply {
                    if (cookieHeader.isNotBlank()) header("Cookie", cookieHeader)
                }
                .build()
        return runCatching {
            client.newCall(req).execute().use { r ->
                if (r.code !in 200..299) return@use null
                val j = JSONObject(r.body?.string().orEmpty())
                if (j.optInt("code", -1) != 0) return@use null
                val d = j.optJSONObject("data") ?: return@use null
                val ticket = d.optString("ticket").trim()
                if (ticket.isBlank()) return@use null
                val createdAt = d.optLong("created_at", nowSec).takeIf { it > 0L } ?: nowSec
                val ttl = d.optLong("ttl", 259_200L).coerceAtLeast(3_600L)
                ticket to (createdAt + ttl)
            }
        }.getOrNull()
    }
}

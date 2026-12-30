package dev.njzy.purevideo.core.source.bili

import android.util.Log
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.source.url
import java.util.concurrent.ConcurrentHashMap
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONObject

/**
 * Self-healing HTTP & session client for Bilibili Web APIs:
 * - Browser-accurate headers (never attaches `Content-Type: application/json` to GET requests)
 * - Deduplicated Cookie assembly (`buvid3`/`buvid4`/`b_nut`/`b_lsid`/`_uuid` + account cookies)
 * - TTL + cross-midnight WBI key cache with automatic `dm_img_*` anti-bot parameters
 * - Automatic `-352` / HTTP `412` self-healing (refresh WBI + rotate fingerprint + 1 retry)
 * - Opportunistic 24h Web Cookie auto-refresh with `onCredentialsUpdated` callback
 */
class BiliClient(
    val source: SourceInstance,
    private val onCredentialsUpdated: ((String) -> Unit)? = null,
    private val wbiCache: BiliWbiKeyCache = BiliWbiKeyCache(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val sessionLock = Any()
    private val refreshLock: Any
        get() =
            if (source.id.isNotBlank()) refreshLocks.computeIfAbsent(source.id) { Any() }
            else sessionLock

    @Volatile private var credentials: BiliCredentials = BiliCredentials.decodeSecret(source.secret)
    @Volatile private var resolvedMid: String = source.accountScope.takeIf { it != "guest" }.orEmpty()
    @Volatile private var resolvedVip: Boolean = false
    @Volatile private var fingerprintReady: Boolean = false
    @Volatile private var buvidActivated: Boolean = false
    @Volatile private var lastHealAtMs: Long = 0L

    companion object {
        private val refreshLocks = ConcurrentHashMap<String, Any>()
    }

    val isLoggedIn: Boolean
        get() = credentials.isLoggedIn

    val isVip: Boolean
        get() = resolvedVip

    val mid: String
        get() {
            ensureWbiKey()
            return resolvedMid.ifBlank { source.accountScope.takeIf { it != "guest" }.orEmpty() }
        }

    val csrf: String
        get() = extractCookieValueRaw(credentials.cookie, "bili_jct")

    val accessKey: String
        get() = credentials.accessKey

    val currentBuvid3: String
        get() {
            ensureFingerprint()
            return credentials.buvid3.ifBlank { extractCookieValueRaw(credentials.cookie, "buvid3") }
        }

    fun refreshSessionNow(): CookieRefreshOutcome {
        return synchronized(refreshLock) {
            val c = credentials
            if (!c.isLoggedIn) return@synchronized CookieRefreshOutcome.Skipped
            val outcome =
                BiliAuth.checkAndRefreshCookie(
                    creds = c,
                    force = true,
                    nowMs = clockMs(),
                    onBeforeConfirmWebRefresh = { updated -> persistCredentials(updated) },
                )
            when (outcome) {
                is CookieRefreshOutcome.Refreshed -> {
                    persistCredentials(outcome.updatedCredentials)
                    wbiCache.invalidate()
                    buvidActivated = false
                }
                is CookieRefreshOutcome.Valid -> {
                    persistCredentials(
                        c.copy(
                            lastCookieCheckMs = outcome.checkedAtMs,
                            accessKeyExpiresSec =
                                outcome.accessKeyExpiresSec.takeIf { it > 0L } ?: c.accessKeyExpiresSec,
                        )
                    )
                }
                else -> Unit
            }
            outcome
        }
    }

    fun currentCookieHeader(): String {
        val c = credentials
        return mergeCookies(c.fingerprintCookie(), c.cookie)
    }

    fun buildHeaders(
        referer: String = BILI_HOME,
        includeOrigin: Boolean = false,
        origin: String = BILI_ORIGIN,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>(6)
        out.putAll(BILI_BROWSER_HEADERS)
        out["Referer"] = referer
        if (includeOrigin) out["Origin"] = origin
        val cookie = currentCookieHeader()
        if (cookie.isNotBlank()) out["Cookie"] = cookie
        return out
    }

    private fun persistCredentials(updated: BiliCredentials) {
        val prev = credentials
        credentials = updated
        if (source.isLoggedInBili && updated.encodeSecret() != prev.encodeSecret()) {
            runCatching { onCredentialsUpdated?.invoke(updated.encodeSecret()) }
        }
    }

    private fun executeGet(targetUrl: String, headers: Map<String, String>): Pair<Int, String> {
        val b = Request.Builder().url(safe(targetUrl)).get()
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r ->
            return r.code to (r.body?.string().orEmpty())
        }
    }

    private fun executePostForm(
        targetUrl: String,
        headers: Map<String, String>,
        form: Map<String, String>,
        origin: String = BILI_ORIGIN,
    ): Pair<Int, String> {
        val body =
            FormBody.Builder()
                .apply {
                    form.forEach { (k, v) -> add(k, v) }
                }
                .build()
        val b = Request.Builder().url(safe(targetUrl)).post(body)
        headers.forEach { (k, v) -> b.header(k, v) }
        b.header("Origin", origin)
        client.newCall(b.build()).execute().use { r ->
            return r.code to (r.body?.string().orEmpty())
        }
    }

    fun ensureFingerprint(forceRotate: Boolean = false) {
        if (fingerprintReady && !forceRotate && credentials.buvid3.isNotBlank() && credentials.bLsid.isNotBlank()) {
            return
        }
        synchronized(sessionLock) {
            if (fingerprintReady && !forceRotate && credentials.buvid3.isNotBlank() && credentials.bLsid.isNotBlank()) {
                return
            }
            val now = clockMs()
            var b3 = if (forceRotate) "" else credentials.buvid3
            var b4 = if (forceRotate) "" else credentials.buvid4
            if (b3.isBlank() || b4.isBlank()) {
                runCatching {
                    val (code, text) = executeGet(BILI_API + "frontend/finger/spi", BILI_BROWSER_HEADERS)
                    if (code in 200..299) {
                        val d = JSONObject(text).optJSONObject("data")
                        if (d != null) {
                            b3 = d.optString("b_3").ifBlank { b3 }
                            b4 = d.optString("b_4").ifBlank { b4 }
                        }
                    }
                }
            }
            if (b3.isBlank()) b3 = generateFallbackBuvid3()
            val bFp = if (forceRotate || credentials.buvidFp.isBlank()) generateBuvidFp(b3) else credentials.buvidFp
            val bNut = credentials.bNut.ifBlank { (now / 1000L).toString() }
            val bLsid = if (forceRotate || credentials.bLsid.isBlank()) generateBiliLsid(now) else credentials.bLsid
            val uuid = credentials.uuid.ifBlank { generateBiliUuid(now) }
            val updated =
                credentials.copy(
                    buvid3 = b3,
                    buvid4 = b4,
                    buvidFp = bFp,
                    bNut = bNut,
                    bLsid = bLsid,
                    uuid = uuid,
                )
            fingerprintReady = true
            if (forceRotate) buvidActivated = false
            persistCredentials(updated)
        }
    }

    fun ensureBuvidActivated(force: Boolean = false) {
        ensureWebTicket(force = force)
        if (buvidActivated && !force) return
        synchronized(sessionLock) {
            if (buvidActivated && !force) return
            if (BiliAuth.activateBuvid(currentCookieHeader())) {
                buvidActivated = true
            }
        }
    }

    fun ensureWebTicket(force: Boolean = false) {
        ensureFingerprint(forceRotate = false)
        val nowSec = clockMs() / 1000L
        val cur = credentials
        // Reuse valid bili_ticket if it still has > 6 hours remaining
        if (!force && cur.biliTicket.isNotBlank() && cur.biliTicketExpiresSec > nowSec + 21_600L) {
            return
        }
        synchronized(sessionLock) {
            val latest = credentials
            if (!force && latest.biliTicket.isNotBlank() && latest.biliTicketExpiresSec > nowSec + 21_600L) {
                return
            }
            val fetched = BiliAuth.fetchWebTicket(csrf = csrf, cookieHeader = currentCookieHeader(), nowSec = nowSec)
            if (fetched != null) {
                persistCredentials(
                    latest.copy(
                        biliTicket = fetched.first,
                        biliTicketExpiresSec = fetched.second,
                    )
                )
            }
        }
    }

    private fun tryAutoRefreshCookie(
        force: Boolean,
        failedSnapshot: BiliCredentials? = null,
    ): Boolean {
        val initial = credentials
        if (!initial.isLoggedIn || initial.refreshToken.isBlank()) return false
        return synchronized(refreshLock) {
            val current = credentials
            if (!current.isLoggedIn || current.refreshToken.isBlank()) return@synchronized false
            // If another thread already rotated credentials while we waited on refreshLock, reuse immediately!
            if (
                failedSnapshot != null &&
                    (current.cookie != failedSnapshot.cookie ||
                        current.accessKey != failedSnapshot.accessKey ||
                        current.refreshToken != failedSnapshot.refreshToken)
            ) {
                return@synchronized true
            }
            val now = clockMs()
            if (!force && !shouldCheckBiliSessionKeepAlive(current, now)) {
                return@synchronized false
            }
            when (
                val outcome =
                    BiliAuth.checkAndRefreshCookie(
                        creds = current,
                        force = force,
                        nowMs = now,
                        onBeforeConfirmWebRefresh = { updated -> persistCredentials(updated) },
                    )
            ) {
                is CookieRefreshOutcome.Refreshed -> {
                    persistCredentials(outcome.updatedCredentials)
                    wbiCache.invalidate()
                    buvidActivated = false
                    true
                }
                is CookieRefreshOutcome.Valid -> {
                    persistCredentials(
                        current.copy(
                            lastCookieCheckMs = outcome.checkedAtMs,
                            accessKeyExpiresSec =
                                outcome.accessKeyExpiresSec.takeIf { it > 0L } ?: current.accessKeyExpiresSec,
                        )
                    )
                    false
                }
                else -> false
            }
        }
    }

    private fun maybeOpportunisticKeepAlive() {
        val cur = credentials
        if (shouldCheckBiliSessionKeepAlive(cur, clockMs())) {
            runCatching { tryAutoRefreshCookie(force = false) }
        }
    }

    fun ensureWbiKey(): String {
        ensureFingerprint(forceRotate = false)
        return wbiCache.getOrFetch {
            maybeOpportunisticKeepAlive()
            fetchNavAndExtractWbi(allowRefreshRetry = true)
        }
    }

    private fun fetchNavAndExtractWbi(allowRefreshRetry: Boolean): String {
        val credSnapshot = credentials
        val (httpCode, bodyText) = executeGet(BILI_API + "web-interface/nav", buildHeaders(BILI_HOME))
        if (httpCode == 412) {
            throw BiliApiException(-412, "HTTP 412", translateBiliError(-412, isLoggedIn = isLoggedIn))
        }
        if (httpCode !in 200..299) {
            throw Failure("连接 B 站失败 · HTTP $httpCode")
        }
        val root = JSONObject(bodyText)
        val nav = root.optJSONObject("data") ?: JSONObject()
        val navLoggedIn = nav.optBoolean("isLogin", false)
        val navMid = nav.optString("mid")
        if (
            credentials.isLoggedIn &&
                source.accountScope.isNotBlank() &&
                source.accountScope != "guest" &&
                (!navLoggedIn || (navMid.isNotBlank() && navMid != source.accountScope))
        ) {
            if (allowRefreshRetry && tryAutoRefreshCookie(force = true, failedSnapshot = credSnapshot)) {
                return fetchNavAndExtractWbi(allowRefreshRetry = false)
            }
            throw BiliApiException(-101, "login_expired", translateBiliError(-101, isLoggedIn = true))
        }
        if (navMid.isNotBlank()) resolvedMid = navMid
        resolvedVip = nav.optInt("vipStatus", 0) == 1
        val wbiImg = nav.optJSONObject("wbi_img")
            ?: throw Failure("无法获取 B 站签名密钥")
        val imgUrl = wbiImg.optString("img_url")
        val subUrl = wbiImg.optString("sub_url")
        if (imgUrl.isBlank() || subUrl.isBlank()) {
            throw Failure("无法解析 B 站签名密钥")
        }
        return extractWbiKeyFromUrls(imgUrl, subUrl)
    }

    private fun attemptSelfHeal(): Boolean {
        val now = clockMs()
        synchronized(sessionLock) {
            if (now - lastHealAtMs < 60_000L) return false
            lastHealAtMs = now
        }
        wbiCache.invalidate()
        ensureFingerprint(forceRotate = true)
        runCatching { ensureWbiKey() }
        runCatching { Thread.sleep(400L) }
        return true
    }

    fun apiRaw(
        path: String,
        params: Map<String, Any> = emptyMap(),
        referer: String = BILI_HOME,
        base: String = BILI_API,
        useWbi: Boolean = "wbi/" in path,
        includeOrigin: Boolean = useWbi || base == BILI_PGC_API || base == BILI_LIVE_API,
        origin: String = if (base == BILI_LIVE_API) BILI_LIVE_ORIGIN else BILI_ORIGIN,
    ): JSONObject =
        apiRawInternal(
            path = path,
            params = params,
            referer = referer,
            base = base,
            useWbi = useWbi,
            includeOrigin = includeOrigin,
            origin = origin,
            allowHeal = true,
        )

    private fun apiRawInternal(
        path: String,
        params: Map<String, Any>,
        referer: String,
        base: String,
        useWbi: Boolean,
        includeOrigin: Boolean,
        origin: String,
        allowHeal: Boolean,
    ): JSONObject {
        val wbiKey =
            if (useWbi) {
                ensureWbiKey()
            } else {
                ensureFingerprint()
                maybeOpportunisticKeepAlive()
                ""
            }
        val credSnapshot = credentials
        val targetUrl =
            if (useWbi) {
                base + path + "?" + signWbi(params, wbiKey, includeDmParams = base != BILI_LIVE_API)
            } else if (params.isEmpty()) {
                base + path
            } else {
                url(base + path, *params.toList().toTypedArray())
            }
        val (httpCode, bodyText) = executeGet(targetUrl, buildHeaders(referer, includeOrigin, origin))
        if (httpCode == 412) {
            if (allowHeal && attemptSelfHeal()) {
                return apiRawInternal(path, params, referer, base, useWbi, includeOrigin, origin, allowHeal = false)
            }
            throw BiliApiException(-412, "HTTP 412", translateBiliError(-412, isLoggedIn = isLoggedIn))
        }
        if (httpCode !in 200..299) {
            throw Failure("B 站请求失败 · HTTP $httpCode")
        }
        val j = JSONObject(bodyText)
        val code = j.optInt("code", 0)
        if (code == 0) return j
        val msg = j.optString("message").ifBlank { j.optString("msg") }
        if ((code == -352 || code == -412) && allowHeal && attemptSelfHeal()) {
            return apiRawInternal(path, params, referer, base, useWbi, includeOrigin, origin, allowHeal = false)
        }
        if (code == -101 && allowHeal && tryAutoRefreshCookie(force = true, failedSnapshot = credSnapshot)) {
            return apiRawInternal(path, params, referer, base, useWbi, includeOrigin, origin, allowHeal = false)
        }
        throw BiliApiException(code, msg, translateBiliError(code, msg, isLoggedIn = isLoggedIn))
    }

    fun apiData(
        path: String,
        params: Map<String, Any> = emptyMap(),
        referer: String = BILI_HOME,
    ): JSONObject = apiRaw(path, params, referer, base = BILI_API).optJSONObject("data") ?: JSONObject()

    fun pgcRaw(
        path: String,
        params: Map<String, Any> = emptyMap(),
        referer: String = BILI_HOME,
    ): JSONObject =
        apiRaw(
            path = path,
            params = params,
            referer = referer,
            base = BILI_PGC_API,
            useWbi = false,
            includeOrigin = true,
        )

    fun liveRaw(
        path: String,
        params: Map<String, Any> = emptyMap(),
        referer: String = BILI_LIVE_HOME,
        useWbi: Boolean = false,
    ): JSONObject =
        apiRaw(
            path = path,
            params = params,
            referer = referer,
            base = BILI_LIVE_API,
            useWbi = useWbi,
            includeOrigin = true,
            origin = BILI_LIVE_ORIGIN,
        )

    fun liveData(
        path: String,
        params: Map<String, Any> = emptyMap(),
        referer: String = BILI_LIVE_HOME,
        useWbi: Boolean = false,
    ): JSONObject = liveRaw(path, params, referer, useWbi).optJSONObject("data") ?: JSONObject()

    fun postForm(
        fullUrl: String,
        form: Map<String, String>,
        referer: String = BILI_HOME,
    ): JSONObject = postFormInternal(fullUrl, form, referer, allowHeal = true)

    /**
     * Executes an AppSign-authenticated POST against `https://app.bilibili.com/<path>` using `access_key`.
     * Matches PiliPlus's App API channel for `x/v2/view/coin/add`, `x/v2/view/like`, and `x/v2/view/like/triple`.
     */
    fun postAppForm(
        path: String,
        params: Map<String, String>,
    ): JSONObject = postAppFormInternal(path, params, allowHeal = true)

    private fun postAppFormInternal(
        path: String,
        params: Map<String, String>,
        allowHeal: Boolean,
    ): JSONObject {
        maybeOpportunisticKeepAlive()
        val credSnapshot = credentials
        val ak = credSnapshot.accessKey
        if (ak.isBlank()) {
            return JSONObject().put("code", -101).put("message", "missing_access_key")
        }
        val payload = LinkedHashMap<String, String>(params.size + 4)
        payload.putAll(params)
        payload["access_key"] = ak
        val signed = signBiliAppParams(payload, nowSec = clockMs() / 1000L)
        val body =
            FormBody.Builder()
                .apply {
                    signed.forEach { (k, v) -> add(k, v) }
                }
                .build()
        val buvid = currentBuvid3
        val req =
            Request.Builder()
                .url(safe(BILI_APP_API + path.trimStart('/')))
                .post(body)
                .header("User-Agent", BILI_USER_AGENT)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .header("Referer", BILI_HOME)
                .apply {
                    if (buvid.isNotBlank()) header("Buvid", buvid)
                }
                .build()
        val (httpCode, bodyText) =
            client.newCall(req).execute().use { r ->
                r.code to (r.body?.string().orEmpty())
            }
        if (httpCode !in 200..299) {
            runCatching { Log.w("PureVideoBili", "postAppForm HTTP $httpCode path=/$path") }
            throw Failure("B 站提交失败 · HTTP $httpCode")
        }
        val json = runCatching { JSONObject(bodyText) }.getOrDefault(JSONObject())
        val code = json.optInt("code", 0)
        if (code == -101 && allowHeal && tryAutoRefreshCookie(force = true, failedSnapshot = credSnapshot)) {
            return postAppFormInternal(path, params, allowHeal = false)
        }
        if (code != 0) {
            val msg = json.optString("message").ifBlank { json.optString("msg") }
            runCatching { Log.w("PureVideoBili", "postAppForm code=$code msg=$msg path=/$path") }
        }
        return json
    }

    private fun postFormInternal(
        fullUrl: String,
        form: Map<String, String>,
        referer: String,
        allowHeal: Boolean,
    ): JSONObject {
        maybeOpportunisticKeepAlive()
        ensureBuvidActivated(force = false)
        val credSnapshot = credentials
        val effectiveOrigin = if (fullUrl.startsWith(BILI_LIVE_API)) BILI_LIVE_ORIGIN else BILI_ORIGIN
        val (httpCode, bodyText) =
            executePostForm(
                fullUrl,
                buildHeaders(referer, includeOrigin = true, origin = effectiveOrigin),
                form,
                origin = effectiveOrigin,
            )
        if (httpCode == 412 && allowHeal && attemptSelfHeal()) {
            ensureBuvidActivated(force = true)
            return postFormInternal(fullUrl, form, referer, allowHeal = false)
        }
        if (httpCode !in 200..299) {
            runCatching { Log.w("PureVideoBili", "postForm HTTP $httpCode path=${fullUrl.substringAfter(".com")}") }
            throw Failure("B 站提交失败 · HTTP $httpCode")
        }
        val json = runCatching { JSONObject(bodyText) }.getOrDefault(JSONObject())
        val code = json.optInt("code", 0)
        if (code != 0) {
            if ((code == -352 || code == -412 || code == -403) && allowHeal) {
                attemptSelfHeal()
                ensureBuvidActivated(force = true)
                return postFormInternal(fullUrl, form, referer, allowHeal = false)
            }
            if ((code == -101 || code == -111) && allowHeal && tryAutoRefreshCookie(force = true, failedSnapshot = credSnapshot)) {
                ensureBuvidActivated(force = true)
                val refreshedForm =
                    if ("csrf" in form && csrf.isNotBlank()) form + ("csrf" to csrf)
                    else form
                return postFormInternal(fullUrl, refreshedForm, referer, allowHeal = false)
            }
            val msg = json.optString("message").ifBlank { json.optString("msg") }
            runCatching { Log.w("PureVideoBili", "postForm code=$code msg=$msg path=${fullUrl.substringAfter(".com")}") }
        }
        return json
    }

    fun rawBytes(targetUrl: String, referer: String = BILI_HOME): ByteArray {
        ensureFingerprint()
        val b = Request.Builder().url(safe(targetUrl)).get()
        buildHeaders(referer).forEach { (k, v) -> b.header(k, v) }
        return client.newCall(b.build()).execute().use { r ->
            if (!r.isSuccessful) ByteArray(0) else r.body?.bytes() ?: ByteArray(0)
        }
    }

    fun invalidateSession() {
        wbiCache.invalidate()
    }
}

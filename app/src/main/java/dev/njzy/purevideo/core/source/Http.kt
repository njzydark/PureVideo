package dev.njzy.purevideo.core.source

import android.content.Context
import dev.njzy.purevideo.core.model.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.*

open class Failure(val label: String) : IOException()

const val MAX_REDIRECT_HOPS = 12

fun safe(s: String) = s.toHttpUrl().also { require(it.username.isEmpty() && it.password.isEmpty()) }

data class SanitizedMediaUrl(
    val url: HttpUrl,
    val basicAuthHeader: String? = null,
)

private object ScopedRedirectBasicAuthTag

/**
 * Parses a media playback or redirect URL, stripping any embedded `user:pass@` userinfo from the
 * URL and converting it into an `Authorization: Basic ...` header scoped strictly to that target
 * origin (never left in URLs/logs or forwarded across subsequent redirects).
 */
fun sanitizeMediaUrl(raw: String): SanitizedMediaUrl = sanitizeMediaHttpUrl(raw.toHttpUrl())

fun sanitizeMediaHttpUrl(parsed: HttpUrl): SanitizedMediaUrl {
    if (parsed.username.isEmpty() && parsed.password.isEmpty()) {
        return SanitizedMediaUrl(parsed, null)
    }
    val clean = parsed.newBuilder().username("").password("").build()
    val auth = Credentials.basic(parsed.username, parsed.password, Charsets.UTF_8)
    return SanitizedMediaUrl(clean, auth)
}

fun HttpUrl.same(b: HttpUrl) = scheme == b.scheme && host == b.host && port == b.port

@Volatile var pureVideoAppVersion: String = DEFAULT_PUREVIDEO_VERSION

val SENSITIVE_AUTH_HEADER_NAMES: List<String> =
    listOf("Cookie", "Authorization", "X-Emby-Token", "X-Emby-Authorization")

fun isSensitiveAuthHeader(name: String): Boolean =
    SENSITIVE_AUTH_HEADER_NAMES.any { it.equals(name, ignoreCase = true) }

/**
 * Minimal safe percent-encoder for malformed 302 `Location` headers containing raw spaces,
 * non-ASCII UTF-8 characters (e.g. Chinese filenames), or unescaped delimiters while preserving
 * existing `%XX` escapes and URL structural delimiters.
 */
fun encodeUnsafeRedirectLocation(raw: String): String {
    val sb = StringBuilder(raw.length + 16)
    var i = 0
    while (i < raw.length) {
        val cp = raw.codePointAt(i)
        val charCount = Character.charCount(cp)
        when {
            cp == ' '.code -> sb.append("%20")
            cp < 0x20 || cp == 0x7F -> Unit
            cp > 0x7E ||
                cp == '"'.code ||
                cp == '<'.code ||
                cp == '>'.code ||
                cp == '{'.code ||
                cp == '}'.code ||
                cp == '|'.code ||
                cp == '\\'.code ||
                cp == '^'.code ||
                cp == '`'.code -> {
                val bytes = String(Character.toChars(cp)).toByteArray(Charsets.UTF_8)
                for (b in bytes) {
                    val v = b.toInt() and 0xFF
                    sb.append('%')
                    sb.append("0123456789ABCDEF"[v ushr 4])
                    sb.append("0123456789ABCDEF"[v and 0x0F])
                }
            }
            else -> sb.append(raw[i])
        }
        i += charCount
    }
    return sb.toString()
}

fun resolveRedirectLocation(base: HttpUrl, rawLocation: String): HttpUrl? {
    val trimmed = rawLocation.trim()
    if (trimmed.isEmpty()) return null
    return base.resolve(trimmed) ?: base.resolve(encodeUnsafeRedirectLocation(trimmed))
}

fun isSafeSameHostHttpsUpgrade(from: HttpUrl, to: HttpUrl): Boolean =
    !from.isHttps && to.isHttps && from.host.equals(to.host, ignoreCase = true)

/**
 * In-memory CookieJar strictly partitioned by exact `(scheme, host, port)` origin.
 * Never persisted to disk and never forwards cookies across origins (or subdomains / protocols),
 * resolving Cloudflare / reverse-proxy 302 Set-Cookie loops safely.
 */
class OriginScopedMemoryCookieJar(
    private val maxOrigins: Int = 16,
    private val maxCookiesPerOrigin: Int = 32,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : CookieJar {
    private val lock = Any()
    private val store = LinkedHashMap<String, LinkedHashMap<String, Cookie>>()

    private fun originKey(url: HttpUrl): String =
        "${url.scheme.lowercase()}://${url.host.lowercase()}:${url.port}"

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = clockMs()
        val key = originKey(url)
        synchronized(lock) {
            val bucket = store.getOrPut(key) { LinkedHashMap() }
            for (c in cookies) {
                val cookieKey = "${c.name}\u0000${c.path}"
                if (c.expiresAt <= now) {
                    bucket.remove(cookieKey)
                } else {
                    bucket[cookieKey] = c
                }
            }
            while (bucket.size > maxCookiesPerOrigin) {
                val eldest = bucket.keys.firstOrNull() ?: break
                bucket.remove(eldest)
            }
            if (bucket.isEmpty()) {
                store.remove(key)
            } else {
                while (store.size > maxOrigins) {
                    val eldestOrigin = store.keys.firstOrNull() ?: break
                    store.remove(eldestOrigin)
                }
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = clockMs()
        val key = originKey(url)
        val reqPath = url.encodedPath
        synchronized(lock) {
            val bucket = store[key] ?: return emptyList()
            val out = ArrayList<Cookie>(bucket.size)
            val it = bucket.entries.iterator()
            while (it.hasNext()) {
                val c = it.next().value
                if (c.expiresAt <= now) {
                    it.remove()
                    continue
                }
                if (c.secure && !url.isHttps) continue
                if (pathMatches(reqPath, c.path)) {
                    out += c
                }
            }
            if (bucket.isEmpty()) store.remove(key)
            return out
        }
    }

    fun cookieHeaderFor(url: HttpUrl): String? {
        val cookies = loadForRequest(url)
        if (cookies.isEmpty()) return null
        return cookies.joinToString("; ") { "${it.name}=${it.value}" }
    }

    private fun pathMatches(requestPath: String, cookiePath: String): Boolean {
        if (requestPath == cookiePath) return true
        if (requestPath.startsWith(cookiePath)) {
            if (cookiePath.endsWith("/")) return true
            if (requestPath.length > cookiePath.length && requestPath[cookiePath.length] == '/') {
                return true
            }
        }
        return false
    }
}

internal fun createRedirectInterceptor(allowHttpsToHttpMediaDowngrade: Boolean): Interceptor =
    Interceptor { chain ->
        var request = chain.request()
        var hops = 0
        while (true) {
            val res = chain.proceed(request)
            if (!res.isRedirect) return@Interceptor res
            val statusCode = res.code
            val rawLocation = res.header("Location").orEmpty()
            res.close()
            val u = request.url
            val next =
                resolveRedirectLocation(u, rawLocation)
                    ?: throw IOException("Invalid redirect Location")
            val isDowngrade = u.isHttps && !next.isHttps
            val isReadOnlyMethod = request.method == "GET" || request.method == "HEAD"
            val hasUserInfo = next.username.isNotEmpty() || next.password.isNotEmpty()
            if (++hops > MAX_REDIRECT_HOPS) {
                throw IOException("Too many redirects ($MAX_REDIRECT_HOPS)")
            }
            if (hasUserInfo && (!allowHttpsToHttpMediaDowngrade || !isReadOnlyMethod)) {
                throw IOException("Blocked redirect with embedded credentials on ${request.method}")
            }
            if (isDowngrade && !isReadOnlyMethod) {
                throw IOException("Blocked HTTPS->HTTP redirect on non-GET")
            }
            if (isDowngrade && !allowHttpsToHttpMediaDowngrade) {
                throw IOException("Blocked HTTPS->HTTP redirect")
            }
            val sanitized =
                if (allowHttpsToHttpMediaDowngrade && hasUserInfo) sanitizeMediaHttpUrl(next)
                else SanitizedMediaUrl(next, null)
            val targetUrl = sanitized.url
            val sameOrigin = u.same(targetUrl)
            val isSafeUpgrade =
                !sameOrigin &&
                    isSafeSameHostHttpsUpgrade(u, targetUrl) &&
                    statusCode in setOf(301, 302, 307, 308)
            val b = request.newBuilder().url(targetUrl)
            if (statusCode == 303 && !isReadOnlyMethod) {
                b.method("GET", null)
                b.removeHeader("Transfer-Encoding")
                b.removeHeader("Content-Length")
                b.removeHeader("Content-Type")
            }
            if (!sameOrigin && !isSafeUpgrade) {
                if (!isReadOnlyMethod && statusCode != 303) {
                    throw IOException("Blocked cross-origin redirect on ${request.method}")
                }
                SENSITIVE_AUTH_HEADER_NAMES.forEach { b.removeHeader(it) }
                b.tag(ScopedRedirectBasicAuthTag::class.java, null)
            }
            if (sanitized.basicAuthHeader != null) {
                b.header("Authorization", sanitized.basicAuthHeader)
                b.tag(ScopedRedirectBasicAuthTag::class.java, ScopedRedirectBasicAuthTag)
            }
            request = b.build()
        }
        error("redirect")
    }

private val secureRedirectInterceptor = createRedirectInterceptor(allowHttpsToHttpMediaDowngrade = false)

private val mediaRedirectInterceptor = createRedirectInterceptor(allowHttpsToHttpMediaDowngrade = true)

private val playbackDispatcher: Dispatcher by lazy {
    Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }
}

private val playbackConnectionPool: ConnectionPool by lazy {
    ConnectionPool(16, 2, TimeUnit.MINUTES)
}

/**
 * Replaces the strict API redirect interceptor on [OkHttpClient.Builder] with the media-stream
 * redirect interceptor (permits read-only `GET`/`HEAD` HTTPS->HTTP 302 CDN hops while strictly
 * stripping all sensitive auth headers across protocol/origin changes).
 */
fun OkHttpClient.Builder.enableMediaStreamRedirects(): OkHttpClient.Builder {
    interceptors().removeAll { it === secureRedirectInterceptor || it === mediaRedirectInterceptor }
    addInterceptor(mediaRedirectInterceptor)
    return this
}

const val DEFAULT_STREAM_CONNECT_TIMEOUT_SEC = 15L
const val DEFAULT_STREAM_READ_TIMEOUT_SEC = 30L
const val AGILE_MULTI_CDN_CONNECT_TIMEOUT_SEC = 8L
const val AGILE_MULTI_CDN_READ_TIMEOUT_SEC = 15L

data class ScopedStreamTimeouts(
    val connectTimeoutSec: Long,
    val readTimeoutSec: Long,
    val agileFailover: Boolean,
)

/**
 * Pure JVM timeout policy isolating agile multi-CDN/Bilibili failover timeouts (8s connect / 10s read)
 * from Emby / Jellyfin / WebDAV single-origin streams (strictly preserved at 15s connect / 30s read).
 */
fun resolveScopedStreamTimeouts(
    source: SourceInstance?,
    hasMultiCandidates: Boolean,
    isLive: Boolean = false,
): ScopedStreamTimeouts {
    val useAgile =
        !isLive &&
            (source?.kind == Kind.BILI || hasMultiCandidates)
    return if (useAgile) {
        ScopedStreamTimeouts(
            connectTimeoutSec = AGILE_MULTI_CDN_CONNECT_TIMEOUT_SEC,
            readTimeoutSec = AGILE_MULTI_CDN_READ_TIMEOUT_SEC,
            agileFailover = true,
        )
    } else {
        ScopedStreamTimeouts(
            connectTimeoutSec = DEFAULT_STREAM_CONNECT_TIMEOUT_SEC,
            readTimeoutSec = DEFAULT_STREAM_READ_TIMEOUT_SEC,
            agileFailover = false,
        )
    }
}

/**
 * Shared OkHttpClient builder for streaming players (ExoPlayer / DetailThemeAudioPlayer) that
 * enforces cross-origin credential stripping while always preserving `User-Agent`, and injects
 * same-origin Emby/Jellyfin/WebDAV headers for requests targeting `source.root` (e.g., when a
 * primary video lives on a cross-origin CDN while external subtitles remain on the media server).
 */
fun buildScopedSourceHttpClient(
    base: OkHttpClient,
    source: SourceInstance?,
    allowedOriginUrls: List<HttpUrl>,
    hasInitialAuthHeaders: Boolean,
    appVersion: String = pureVideoAppVersion,
    connectTimeoutSec: Long? = null,
    readTimeoutSec: Long? = null,
    originCookieJar: OriginScopedMemoryCookieJar? = null,
    usePlaybackPool: Boolean = false,
): OkHttpClient {
    val rootHttp =
        source?.root?.takeIf { it.isNotBlank() }?.let { runCatching { safe(it) }.getOrNull() }
    val allAllowed =
        if (rootHttp != null && allowedOriginUrls.none { it.same(rootHttp) }) {
            allowedOriginUrls + rootHttp
        } else {
            allowedOriginUrls
        }
    return base
        .newBuilder()
        .apply {
            if (usePlaybackPool) {
                dispatcher(playbackDispatcher)
                connectionPool(playbackConnectionPool)
            }
            if (originCookieJar != null) {
                cookieJar(originCookieJar)
            }
            if (connectTimeoutSec != null && connectTimeoutSec > 0L) {
                connectTimeout(connectTimeoutSec, TimeUnit.SECONDS)
            }
            if (readTimeoutSec != null && readTimeoutSec > 0L) {
                readTimeout(readTimeoutSec, TimeUnit.SECONDS)
            }
        }
        .enableMediaStreamRedirects()
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            val allowed =
                !hasInitialAuthHeaders ||
                    allAllowed.any { req.url.same(it) || isSafeSameHostHttpsUpgrade(it, req.url) }
            val hasScopedRedirectBasicAuth =
                req.tag(ScopedRedirectBasicAuthTag::class.java) != null
            val b = req.newBuilder()
            if (!allowed) {
                SENSITIVE_AUTH_HEADER_NAMES.forEach { name ->
                    if (!(hasScopedRedirectBasicAuth && name.equals("Authorization", ignoreCase = true))) {
                        b.removeHeader(name)
                    }
                }
                // Re-apply ONLY cookies strictly belonging to this exact (scheme, host, port) origin
                // so Cloudflare / proxy 302 cookie loops resolve while initial/cross-origin cookies never leak.
                val originCookieHeader = originCookieJar?.cookieHeaderFor(req.url)
                if (!originCookieHeader.isNullOrBlank()) {
                    b.header("Cookie", originCookieHeader)
                }
            }
            if (source != null && (source.isMediaServer || source.kind == Kind.DAV)) {
                val isSameRoot =
                    rootHttp != null &&
                        (req.url.same(rootHttp) || isSafeSameHostHttpsUpgrade(rootHttp, req.url))
                val resolved = source.mediaHeaders(sameOrigin = isSameRoot, appVersion = appVersion)
                resolved["User-Agent"]?.let { ua ->
                    if (req.header("User-Agent").isNullOrBlank()) {
                        b.header("User-Agent", ua)
                    }
                }
                if (isSameRoot) {
                    resolved.forEach { (k, v) ->
                        if (isSensitiveAuthHeader(k) && req.header(k).isNullOrBlank()) {
                            b.header(k, v)
                        }
                    }
                }
            }
            chain.proceed(b.build())
        }
        .build()
}

fun buildPlaybackScopedHttpClient(
    base: OkHttpClient,
    source: SourceInstance?,
    allowedOriginUrls: List<HttpUrl>,
    hasInitialAuthHeaders: Boolean,
    hasMultiCandidates: Boolean,
    isLive: Boolean = false,
    appVersion: String = pureVideoAppVersion,
): OkHttpClient {
    val timeouts =
        resolveScopedStreamTimeouts(
            source = source,
            hasMultiCandidates = hasMultiCandidates,
            isLive = isLive,
        )
    return buildScopedSourceHttpClient(
        base = base,
        source = source,
        allowedOriginUrls = allowedOriginUrls,
        hasInitialAuthHeaders = hasInitialAuthHeaders,
        appVersion = appVersion,
        connectTimeoutSec = if (timeouts.agileFailover) timeouts.connectTimeoutSec else null,
        readTimeoutSec = if (timeouts.agileFailover) timeouts.readTimeoutSec else null,
        originCookieJar = OriginScopedMemoryCookieJar(),
        usePlaybackPool = true,
    )
}

/**
 * Dedicated media-redirect HTTP client for external subtitles (supports HTTPS Emby -> HTTP CDN 302,
 * origin-scoped cookies, and cross-origin auth stripping without competing with the main video pool).
 */
fun buildSubtitleScopedHttpClient(
    base: OkHttpClient,
    source: SourceInstance?,
    allowedOriginUrls: List<HttpUrl>,
    hasInitialAuthHeaders: Boolean,
    appVersion: String = pureVideoAppVersion,
): OkHttpClient =
    buildScopedSourceHttpClient(
        base = base,
        source = source,
        allowedOriginUrls = allowedOriginUrls,
        hasInitialAuthHeaders = hasInitialAuthHeaders,
        appVersion = appVersion,
        originCookieJar = OriginScopedMemoryCookieJar(),
        usePlaybackPool = false,
    )

val client =
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(secureRedirectInterceptor)
        .build()

@Volatile private var artHttpClient: OkHttpClient? = null

/** Dedicated high-concurrency image loader HTTP client (16 reqs/host + 96 MiB disk cache). */
fun artClient(ctx: Context): OkHttpClient {
    artHttpClient?.let { return it }
    return synchronized(client) {
        artHttpClient?.let { return@synchronized it }
        val disp =
            Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 16
            }
        val cacheDir = File(ctx.cacheDir, "pv_art_cache")
        OkHttpClient.Builder()
            .dispatcher(disp)
            .connectionPool(ConnectionPool(16, 2, TimeUnit.MINUTES))
            .cache(Cache(cacheDir, 96L * 1024 * 1024))
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(secureRedirectInterceptor)
            .build()
            .also { artHttpClient = it }
    }
}

/**
 * Unified HTTP request header resolver for all non-Bilibili HTTP sources (`EMBY`, `JELLYFIN`, `DAV`).
 * - Always emits a consistent `User-Agent` (same-origin AND cross-origin 302 CDN hops).
 * - Only emits sensitive auth headers (`X-Emby-Authorization` / `Authorization` / `X-Emby-Token`)
 *   when `sameOrigin == true`.
 * - Explicitly returns `emptyMap()` for `Kind.BILI` so Bilibili's own browser/AppSign headers remain untouched.
 */
fun SourceInstance.mediaHeaders(
    sameOrigin: Boolean,
    appVersion: String = pureVideoAppVersion,
): Map<String, String> =
    when (kind) {
        Kind.EMBY -> {
            val idInfo = resolveMediaServerIdentity(this, appVersion)
            val base = linkedMapOf("User-Agent" to idInfo.userAgent)
            if (sameOrigin) {
                val tokenPart = if (secret.isBlank()) "" else ", Token=\"$secret\""
                base["X-Emby-Authorization"] =
                    "MediaBrowser Client=\"${idInfo.clientName}\", Device=\"${idInfo.deviceName}\", DeviceId=\"$id\", Version=\"${idInfo.clientVersion}\"$tokenPart"
                if (secret.isNotBlank()) base["X-Emby-Token"] = secret
            }
            base
        }
        Kind.JELLYFIN -> {
            val idInfo = resolveMediaServerIdentity(this, appVersion)
            val base = linkedMapOf("User-Agent" to idInfo.userAgent)
            if (sameOrigin) {
                val tokenPart = if (secret.isBlank()) "" else ", Token=\"$secret\""
                base["Authorization"] =
                    "MediaBrowser Client=\"${idInfo.clientName}\", Device=\"${idInfo.deviceName}\", DeviceId=\"$id\", Version=\"${idInfo.clientVersion}\"$tokenPart"
                if (secret.isNotBlank()) base["X-Emby-Token"] = secret
            }
            base
        }
        Kind.DAV -> {
            val base = linkedMapOf("User-Agent" to defaultPureVideoUserAgent(appVersion))
            if (sameOrigin && user.isNotEmpty()) {
                base["Authorization"] = Credentials.basic(user, secret, Charsets.UTF_8)
            }
            base
        }
        else -> emptyMap()
    }

fun SourceInstance.headersForUrl(
    targetUrl: HttpUrl?,
    appVersion: String = pureVideoAppVersion,
): Map<String, String> {
    val rootHttp = root.takeIf { it.isNotBlank() }?.let { runCatching { safe(it) }.getOrNull() }
    val sameOrigin = targetUrl != null && rootHttp != null && targetUrl.same(rootHttp)
    return mediaHeaders(sameOrigin = sameOrigin, appVersion = appVersion)
}

fun SourceInstance.auth(appVersion: String = pureVideoAppVersion): Map<String, String> =
    mediaHeaders(sameOrigin = true, appVersion = appVersion)

fun request(
    url: String,
    h: Map<String, String> = emptyMap(),
    method: String = "GET",
    body: String = "",
): Response {
    val builder = Request.Builder().url(safe(url))
    h.forEach { (k, v) -> builder.header(k, v) }
    val r =
        client
            .newCall(
                builder
                    .method(
                        method,
                        if (method in listOf("GET", "HEAD")) null else body.toRequestBody(),
                    )
                    .build()
            )
            .execute()
    if (!r.isSuccessful) {
        r.close()
        throw Failure(
            when (r.code) {
                401,
                403 -> "认证失败或无访问权限"
                404 -> "资源不存在"
                412 -> "访问受限，请稍后再试"
                else -> "连接失败 · HTTP ${r.code}"
            }
        )
    }
    return r
}

fun json(url: String, h: Map<String, String>, body: JSONObject? = null) =
    request(
            url,
            if (body == null) h else h + mapOf("Content-Type" to "application/json"),
            if (body == null) "GET" else "POST",
            body?.toString().orEmpty(),
        )
        .use { JSONObject(it.body!!.string()) }

fun jsonArray(url: String, h: Map<String, String>) =
    request(url, h, "GET").use {
        val text = it.body!!.string().trim()
        if (text.startsWith("[")) JSONArray(text)
        else JSONObject(text).optJSONArray("Items") ?: JSONArray()
    }

fun JSONObject.rows(k: String) =
    optJSONArray(k)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()

fun JSONObject.child(k: String) = optJSONObject(k) ?: JSONObject()

fun url(base: String, vararg params: Pair<String, Any>) =
    safe(base)
        .newBuilder()
        .apply { params.forEach { addQueryParameter(it.first, it.second.toString()) } }
        .build()
        .toString()

package dev.njzy.purevideo.core.plugin

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.model.DEFAULT_PUREVIDEO_VERSION
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.isSensitiveAuthHeader
import dev.njzy.purevideo.core.source.pureVideoAppVersion
import dev.njzy.purevideo.core.source.same
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Runtime hardware 4K / 10-bit video decoder capability snapshot probed via Android
 * [MediaCodecList] (`isHardwareAccelerated && !isSoftwareOnly`) so JS plugins and SABR
 * auto-selection prefer hardware-accelerated decoders (e.g. Qualcomm `c2.qti.vp9.decoder`
 * on B3110) over CPU software decoders (e.g. `c2.android.av1-dav1d.decoder`).
 */
data class DeviceHardwareCodecCaps(
    val av1: Boolean = true,
    val av1TenBit: Boolean = true,
    val vp9: Boolean = true,
    val vp9TenBit: Boolean = true,
    val hevc: Boolean = true,
    val hevcTenBit: Boolean = true,
    val avc: Boolean = true,
) {
    fun isHardwareAccelerated(codecs: String, is10Bit: Boolean = false): Boolean {
        val c = codecs.lowercase()
        return when {
            c.contains("av01") -> if (is10Bit) av1TenBit else av1
            c.contains("vp9") || c.contains("vp09") -> if (is10Bit) vp9TenBit else vp9
            c.contains("hev1") || c.contains("hvc1") || c.contains("hevc") -> if (is10Bit) hevcTenBit else hevc
            c.contains("avc1") || c.contains("h264") -> avc
            else -> false
        }
    }

    fun toJsonObject(): JsonObject =
        JsonObject().apply {
            addProperty("av1", av1)
            addProperty("av1_10bit", av1TenBit)
            addProperty("vp9", vp9)
            addProperty("vp9_10bit", vp9TenBit)
            addProperty("hevc", hevc)
            addProperty("hevc_10bit", hevcTenBit)
            addProperty("avc", avc)
        }

    companion object {
        val DEFAULT_JVM = DeviceHardwareCodecCaps()

        @Volatile private var cached: DeviceHardwareCodecCaps? = null

        fun detect(): DeviceHardwareCodecCaps {
            cached?.let { return it }
            val probed =
                runCatching {
                    val infos = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                    if (infos == null || infos.isEmpty()) return@runCatching DEFAULT_JVM
                    var av1 = false
                    var av1Ten = false
                    var vp9 = false
                    var vp9Ten = false
                    var hevc = false
                    var hevcTen = false
                    var avc = false
                    for (info in infos) {
                        if (info.isEncoder) continue
                        if (!info.isHardwareAccelerated || info.isSoftwareOnly) continue
                        for (type in info.supportedTypes) {
                            val mime = type.lowercase()
                            val caps = runCatching { info.getCapabilitiesForType(type) }.getOrNull() ?: continue
                            val vCaps = caps.videoCapabilities ?: continue
                            val supports4k = runCatching { vCaps.isSizeSupported(3840, 2160) }.getOrDefault(false)
                            val supports1080 = runCatching { vCaps.isSizeSupported(1920, 1080) }.getOrDefault(false)
                            val profiles = caps.profileLevels.orEmpty().map { it.profile }.toSet()
                            when (mime) {
                                "video/av01" -> {
                                    if (supports4k) {
                                        av1 = true
                                        if (
                                            MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10 in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10 in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.AV1ProfileMain10HDR10Plus in profiles
                                        ) {
                                            av1Ten = true
                                        }
                                    }
                                }
                                "video/x-vnd.on2.vp9" -> {
                                    if (supports4k) {
                                        vp9 = true
                                        if (
                                            MediaCodecInfo.CodecProfileLevel.VP9Profile2 in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.VP9Profile2HDR10Plus in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.VP9Profile3 in profiles
                                        ) {
                                            vp9Ten = true
                                        }
                                    }
                                }
                                "video/hevc" -> {
                                    if (supports4k) {
                                        hevc = true
                                        if (
                                            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 in profiles ||
                                                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus in profiles
                                        ) {
                                            hevcTen = true
                                        }
                                    }
                                }
                                "video/avc" -> {
                                    if (supports1080) avc = true
                                }
                            }
                        }
                    }
                    val result =
                        DeviceHardwareCodecCaps(
                            av1 = av1,
                            av1TenBit = av1Ten,
                            vp9 = vp9,
                            vp9TenBit = vp9Ten,
                            hevc = hevc,
                            hevcTenBit = hevcTen,
                            avc = avc,
                        )
                    runCatching {
                        android.util.Log.i(
                            "PureVideoPlugin",
                            "Hardware 4K decoders: av1=$av1 av1_10bit=$av1Ten vp9=$vp9 vp9_10bit=$vp9Ten hevc=$hevc hevc_10bit=$hevcTen avc=$avc",
                        )
                    }
                    result
                }.getOrElse { DEFAULT_JVM }
            cached = probed
            return probed
        }
    }
}

data class PluginHttpRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
    val bodyBase64: String? = null,
    val contentType: String? = null,
    val responseType: String = "text", // text | base64
    val timeoutMs: Long = 15_000L,
    val followRedirects: Boolean = true,
)

data class PluginHttpResponse(
    val status: Int,
    val ok: Boolean,
    val finalUrl: String,
    val headers: Map<String, String>,
    val body: String = "",
    val bodyBase64: String = "",
)

interface PluginHttpTransport {
    fun execute(req: PluginHttpRequest, allowedDomains: List<String>): PluginHttpResponse
}

interface PluginStorageBackend {
    fun get(namespace: String, key: String): String?
    fun set(namespace: String, key: String, value: String)
    fun remove(namespace: String, key: String)
    fun clear(namespace: String)
    fun keys(namespace: String): List<String>
}

class InMemoryPluginStorageBackend : PluginStorageBackend {
    private val store = mutableMapOf<String, MutableMap<String, String>>()

    @Synchronized
    override fun get(namespace: String, key: String): String? = store[namespace]?.get(key)

    @Synchronized
    override fun set(namespace: String, key: String, value: String) {
        store.getOrPut(namespace) { linkedMapOf() }[key] = value
    }

    @Synchronized
    override fun remove(namespace: String, key: String) {
        store[namespace]?.remove(key)
    }

    @Synchronized
    override fun clear(namespace: String) {
        store.remove(namespace)
    }

    @Synchronized
    override fun keys(namespace: String): List<String> = store[namespace]?.keys?.toList().orEmpty()
}

data class PluginWebViewChallengeRequest(
    val url: String = "",
    val html: String = "",
    val script: String = "",
    val timeoutMs: Long = 15_000L,
    val sessionKey: String = "",
    val userAgent: String = "",
    val resetSession: Boolean = false,
)

data class PluginWebViewChallengeResult(
    val ok: Boolean,
    val value: String = "",
    val error: String = "",
)

interface PluginWebViewChallengeRunner {
    fun evalChallenge(req: PluginWebViewChallengeRequest): PluginWebViewChallengeResult
    fun destroySessionsByPrefix(prefix: String) {}
}

object NoOpWebViewChallengeRunner : PluginWebViewChallengeRunner {
    override fun evalChallenge(req: PluginWebViewChallengeRequest): PluginWebViewChallengeResult =
        PluginWebViewChallengeResult(ok = false, error = "WebView challenge runner unavailable")
}

/**
 * Production OkHttp transport enforcing per-hop `allowedDomains` checks on redirects and
 * stripping sensitive credentials on cross-origin hops.
 */
class OkHttpPluginHttpTransport(
    private val baseClient: OkHttpClient = client,
) : PluginHttpTransport {
    override fun execute(req: PluginHttpRequest, allowedDomains: List<String>): PluginHttpResponse {
        val parsed =
            req.url.toHttpUrlOrNull()
                ?: throw SecurityException("Plugin HTTP URL invalid")
        if (parsed.scheme != "https" && parsed.scheme != "http") {
            throw SecurityException("Plugin HTTP only permits http(s) URLs")
        }
        if (!isHostAllowedByPluginManifest(parsed.host, allowedDomains)) {
            throw SecurityException("Plugin domain blocked by manifest allowlist: ${parsed.host}")
        }

        val timeout = req.timeoutMs.coerceIn(1_000L, 45_000L)
        val scoped =
            baseClient
                .newBuilder()
                .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .writeTimeout(timeout, TimeUnit.MILLISECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .apply {
                    // Replace default redirect interceptor so we enforce allowedDomains per hop ourselves
                    interceptors().clear()
                }
                .build()

        val upperMethod = req.method.trim().uppercase().ifBlank { "GET" }
        val mediaType =
            (req.contentType ?: req.headers.entries.firstOrNull { it.key.equals("Content-Type", true) }?.value)
                ?.toMediaTypeOrNull()
        val initialBodyBytes: ByteArray? =
            when {
                req.bodyBase64 != null -> Base64.getDecoder().decode(req.bodyBase64)
                req.body != null -> req.body.toByteArray(Charsets.UTF_8)
                else -> null
            }
        val initialBody =
            if (upperMethod == "GET" || upperMethod == "HEAD") null
            else (initialBodyBytes ?: ByteArray(0)).toRequestBody(mediaType)

        var currentRequest =
            Request.Builder()
                .url(parsed)
                .apply {
                    req.headers.forEach { (k, v) ->
                        if (k.isNotBlank() && !k.contains('\r') && !k.contains('\n')) {
                            header(k, v.replace("\r", "").replace("\n", ""))
                        }
                    }
                }
                .method(upperMethod, initialBody)
                .build()

        var hops = 0
        while (true) {
            scoped.newCall(currentRequest).execute().use { resp ->
                if (resp.isRedirect && req.followRedirects) {
                    val location = resp.header("Location").orEmpty()
                    val nextUrl = currentRequest.url.resolve(location)
                        ?: throw IOException("Invalid redirect target")
                    if (nextUrl.scheme != "https" && nextUrl.scheme != "http") {
                        throw SecurityException("Blocked non-HTTP redirect scheme")
                    }
                    if (!isHostAllowedByPluginManifest(nextUrl.host, allowedDomains)) {
                        throw SecurityException(
                            "Plugin redirect domain blocked by manifest allowlist: ${nextUrl.host}"
                        )
                    }
                    if (++hops > 6) throw IOException("Too many redirects")
                    val nextBuilder = currentRequest.newBuilder().url(nextUrl)
                    if (!currentRequest.url.same(nextUrl)) {
                        currentRequest.headers.names().forEach { hName ->
                            if (isSensitiveAuthHeader(hName)) {
                                nextBuilder.removeHeader(hName)
                            }
                        }
                    }
                    if (resp.code == 303 || ((resp.code == 301 || resp.code == 302) && upperMethod == "POST")) {
                        nextBuilder.method("GET", null)
                    }
                    currentRequest = nextBuilder.build()
                    return@use
                }

                val responseHeaders = linkedMapOf<String, String>()
                resp.headers.names().forEach { name ->
                    responseHeaders[name.lowercase()] = resp.headers.values(name).joinToString(", ")
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                val asBase64 = req.responseType.equals("base64", ignoreCase = true)
                return PluginHttpResponse(
                    status = resp.code,
                    ok = resp.isSuccessful,
                    finalUrl = resp.request.url.toString(),
                    headers = responseHeaders,
                    body = if (asBase64) "" else bytes.toString(Charsets.UTF_8),
                    bodyBase64 = if (asBase64) Base64.getEncoder().encodeToString(bytes) else "",
                )
            }
        }
    }
}

/**
 * Sandboxed host bridge wired into every QuickJS plugin instance:
 * - Strict `allowedDomains` allowlist on HTTP and WebView calls
 * - Namespaced `pluginId:sourceId` encrypted storage isolation
 * - Redacted diagnostics (never leaks Cookie/Authorization/Token)
 * - Native crypto primitives (`sha1`, `sha256`, `hmacSha256`, `base64`, `randomBytes`)
 */
class PureVideoHostBridge(
    val manifest: PluginManifest,
    val sourceId: String,
    private val storage: PluginStorageBackend,
    private val http: PluginHttpTransport = OkHttpPluginHttpTransport(),
    private val webViewChallenge: PluginWebViewChallengeRunner = NoOpWebViewChallengeRunner,
    private val logger: (level: String, pluginId: String, message: String) -> Unit = { _, _, _ -> },
    private val hardwareCodecs: DeviceHardwareCodecCaps = DeviceHardwareCodecCaps.detect(),
) : HostBridgeCallback {
    private val gson = Gson()
    private val secureRandom = SecureRandom()
    private val storageNamespace = "${manifest.id}:$sourceId"

    override fun onHostCall(op: String, payloadJson: String): String {
        val payload =
            if (payloadJson.isBlank()) JsonObject()
            else runCatching { JsonParser.parseString(payloadJson).asJsonObject }.getOrElse { JsonObject() }
        return when (op) {
            "http.request" -> handleHttpRequest(payload)
            "storage.get" -> handleStorageGet(payload)
            "storage.set" -> handleStorageSet(payload)
            "storage.remove" -> handleStorageRemove(payload)
            "storage.clear" -> handleStorageClear()
            "storage.keys" -> handleStorageKeys()
            "crypto.sha1Hex" -> handleDigest("SHA-1", payload.optStr("data"))
            "crypto.sha256Hex" -> handleDigest("SHA-256", payload.optStr("data"))
            "crypto.hmacSha256Hex" -> handleHmacSha256(payload, asBase64 = false)
            "crypto.hmacSha256Base64" -> handleHmacSha256(payload, asBase64 = true)
            "crypto.base64Encode" -> handleBase64Encode(payload)
            "crypto.base64Decode" -> handleBase64Decode(payload)
            "crypto.randomBytesHex" -> handleRandomBytesHex(payload.optInt("length", 16))
            "webview.evalChallenge" -> handleWebViewChallenge(payload)
            "log.info", "log.warn", "log.error" -> handleLog(op.substringAfter('.'), payload.optStr("message"))
            "log.diag" -> handleDiagLog(payload)
            "runtime.info" -> handleRuntimeInfo()
            else -> throw IllegalArgumentException("Unsupported host bridge op: $op")
        }
    }

    private fun handleHttpRequest(payload: JsonObject): String {
        val url = payload.optStr("url").trim()
        val method = payload.optStr("method", "GET")
        val headersObj = payload.get("headers")?.takeIf { it.isJsonObject }?.asJsonObject
        val headers = linkedMapOf<String, String>()
        headersObj?.entrySet()?.forEach { (k, v) ->
            if (!v.isJsonNull) headers[k] = v.asString
        }
        val body =
            if (payload.has("body") && !payload.get("body").isJsonNull) payload.get("body").asString
            else null
        val bodyBase64 =
            if (payload.has("bodyBase64") && !payload.get("bodyBase64").isJsonNull) {
                payload.get("bodyBase64").asString
            } else null
        val contentType = payload.optStr("contentType").takeIf { it.isNotBlank() }
        val responseType = payload.optStr("responseType", "text")
        val timeoutMs = payload.optLong("timeoutMs", 15_000L)
        val followRedirects = payload.optBool("followRedirects", true)

        val resp =
            http.execute(
                PluginHttpRequest(
                    url = url,
                    method = method,
                    headers = headers,
                    body = body,
                    bodyBase64 = bodyBase64,
                    contentType = contentType,
                    responseType = responseType,
                    timeoutMs = timeoutMs,
                    followRedirects = followRedirects,
                ),
                manifest.allowedDomains,
            )
        return gson.toJson(resp)
    }

    private fun handleStorageGet(payload: JsonObject): String {
        val key = payload.optStr("key")
        val value = if (key.isBlank()) null else storage.get(storageNamespace, key)
        val out = JsonObject()
        if (value == null) out.add("value", com.google.gson.JsonNull.INSTANCE)
        else out.addProperty("value", value)
        return out.toString()
    }

    private fun handleStorageSet(payload: JsonObject): String {
        val key = payload.optStr("key")
        require(key.isNotBlank()) { "storage.set requires non-empty key" }
        storage.set(storageNamespace, key, payload.optStr("value"))
        return "{\"ok\":true}"
    }

    private fun handleStorageRemove(payload: JsonObject): String {
        val key = payload.optStr("key")
        if (key.isNotBlank()) storage.remove(storageNamespace, key)
        return "{\"ok\":true}"
    }

    private fun handleStorageClear(): String {
        storage.clear(storageNamespace)
        return "{\"ok\":true}"
    }

    private fun handleStorageKeys(): String {
        val arr = JsonArray()
        storage.keys(storageNamespace).forEach { arr.add(it) }
        val out = JsonObject()
        out.add("keys", arr)
        return out.toString()
    }

    private fun handleDigest(algorithm: String, data: String): String {
        val hex =
            MessageDigest.getInstance(algorithm)
                .digest(data.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        val out = JsonObject()
        out.addProperty("value", hex)
        return out.toString()
    }

    private fun handleHmacSha256(payload: JsonObject, asBase64: Boolean): String {
        val keyBytes = payload.optStr("key").toByteArray(Charsets.UTF_8)
        val dataBytes = payload.optStr("data").toByteArray(Charsets.UTF_8)
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(keyBytes, "HmacSHA256"))
        val digest = mac.doFinal(dataBytes)
        val value =
            if (asBase64) Base64.getEncoder().encodeToString(digest)
            else digest.joinToString("") { "%02x".format(it) }
        val out = JsonObject()
        out.addProperty("value", value)
        return out.toString()
    }

    private fun handleBase64Encode(payload: JsonObject): String {
        val raw = payload.optStr("data").toByteArray(Charsets.UTF_8)
        val urlSafe = payload.optBool("urlSafe", false)
        val encoded =
            if (urlSafe) Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
            else Base64.getEncoder().encodeToString(raw)
        val out = JsonObject()
        out.addProperty("value", encoded)
        return out.toString()
    }

    private fun handleBase64Decode(payload: JsonObject): String {
        val raw = payload.optStr("data").trim()
        val decoded =
            runCatching {
                if ('-' in raw || '_' in raw) Base64.getUrlDecoder().decode(raw)
                else Base64.getDecoder().decode(raw)
            }.getOrElse { ByteArray(0) }
        val out = JsonObject()
        out.addProperty("value", decoded.toString(Charsets.UTF_8))
        return out.toString()
    }

    private fun handleRandomBytesHex(length: Int): String {
        val safeLen = length.coerceIn(1, 256)
        val buf = ByteArray(safeLen)
        secureRandom.nextBytes(buf)
        val hex = buf.joinToString("") { "%02x".format(it) }
        val out = JsonObject()
        out.addProperty("value", hex)
        return out.toString()
    }

    private fun handleWebViewChallenge(payload: JsonObject): String {
        val url = payload.optStr("url").trim()
        if (url.isNotBlank()) {
            val parsed = url.toHttpUrlOrNull() ?: throw SecurityException("Invalid WebView challenge URL")
            if (parsed.scheme != "https" && parsed.scheme != "http") {
                throw SecurityException("WebView challenge only permits http(s) URLs")
            }
            if (!isHostAllowedByPluginManifest(parsed.host, manifest.allowedDomains)) {
                throw SecurityException("WebView challenge domain blocked: ${parsed.host}")
            }
        }
        val rawSessionKey = payload.optStr("sessionKey").trim()
        val scopedSessionKey =
            if (rawSessionKey.isNotEmpty()) "${manifest.id}:$sourceId:$rawSessionKey" else ""
        val res =
            webViewChallenge.evalChallenge(
                PluginWebViewChallengeRequest(
                    url = url,
                    html = payload.optStr("html"),
                    script = payload.optStr("script"),
                    timeoutMs = payload.optLong("timeoutMs", 15_000L).coerceIn(1_000L, 45_000L),
                    sessionKey = scopedSessionKey,
                    userAgent = payload.optStr("userAgent").trim(),
                    resetSession = payload.optBool("resetSession", false),
                )
            )
        return gson.toJson(res)
    }

    private fun handleLog(level: String, message: String): String {
        val safeMsg = redactSensitiveForPluginLog(message).take(1024)
        logger(level, manifest.id, safeMsg)
        return "{\"ok\":true}"
    }

    private fun handleDiagLog(payload: JsonObject): String {
        val event = payload.optStr("event").ifBlank { "plugin_event" }
        val fieldsObj = payload.get("fields")?.takeIf { it.isJsonObject }?.asJsonObject
        val fields = linkedMapOf<String, Any?>()
        fieldsObj?.entrySet()?.forEach { (k, v) ->
            if (!v.isJsonNull && v.isJsonPrimitive) {
                val p = v.asJsonPrimitive
                fields[k] =
                    when {
                        p.isBoolean -> p.asBoolean
                        p.isNumber -> p.asLong
                        else -> p.asString
                    }
            }
        }
        PlaybackDiagLog.record("plugin:${manifest.id}", event, fields)
        val summary =
            fields.entries.take(8).joinToString(" ") { (k, v) -> "$k=$v" }
        logger("info", manifest.id, redactSensitiveForPluginLog("diag[$event] $summary").take(512))
        return "{\"ok\":true}"
    }

    private fun handleRuntimeInfo(): String {
        val out = JsonObject()
        out.addProperty("apiVersion", CURRENT_PLUGIN_API_VERSION)
        out.addProperty("appVersion", pureVideoAppVersion.ifBlank { DEFAULT_PUREVIDEO_VERSION })
        out.addProperty("pluginId", manifest.id)
        out.addProperty("pluginVersion", manifest.version)
        out.addProperty("platform", "pico-android")
        out.add("hardwareCodecs", hardwareCodecs.toJsonObject())
        return out.toString()
    }
}

/**
 * Bootstrap prelude loaded into every QuickJS plugin context prior to evaluating plugin code.
 * Exposes `globalThis.purevideo` (`http`, `storage`, `crypto`, `webview`, `log`, `runtime`),
 * redacted `console`, and minimal `atob`/`btoa` helpers.
 */
internal const val PUREVIDEO_JS_PRELUDE = """
(function(global) {
  function hostCall(op, payload) {
    var raw = __pv_host_call(op, JSON.stringify(payload || {}));
    return raw ? JSON.parse(raw) : {};
  }

  var purevideo = {
    http: {
      request: function(opts) {
        return hostCall("http.request", opts || {});
      },
      get: function(url, headers) {
        return hostCall("http.request", { url: url, method: "GET", headers: headers || {} });
      },
      post: function(url, body, headers, contentType) {
        return hostCall("http.request", {
          url: url,
          method: "POST",
          body: typeof body === "string" ? body : JSON.stringify(body || {}),
          headers: headers || {},
          contentType: contentType || "application/json; charset=utf-8"
        });
      },
      postJson: function(url, obj, headers) {
        var resp = hostCall("http.request", {
          url: url,
          method: "POST",
          body: JSON.stringify(obj || {}),
          headers: headers || {},
          contentType: "application/json; charset=utf-8"
        });
        var parsed = null;
        try { parsed = resp.body ? JSON.parse(resp.body) : null; } catch (e) {}
        resp.json = parsed;
        return resp;
      }
    },
    storage: {
      get: function(key) {
        var r = hostCall("storage.get", { key: String(key) });
        return r.value === undefined ? null : r.value;
      },
      set: function(key, value) {
        hostCall("storage.set", { key: String(key), value: value == null ? "" : String(value) });
      },
      remove: function(key) {
        hostCall("storage.remove", { key: String(key) });
      },
      clear: function() {
        hostCall("storage.clear", {});
      },
      keys: function() {
        return hostCall("storage.keys", {}).keys || [];
      }
    },
    crypto: {
      sha1Hex: function(data) { return hostCall("crypto.sha1Hex", { data: String(data) }).value; },
      sha256Hex: function(data) { return hostCall("crypto.sha256Hex", { data: String(data) }).value; },
      hmacSha256Hex: function(key, data) { return hostCall("crypto.hmacSha256Hex", { key: String(key), data: String(data) }).value; },
      hmacSha256Base64: function(key, data) { return hostCall("crypto.hmacSha256Base64", { key: String(key), data: String(data) }).value; },
      base64Encode: function(data, urlSafe) { return hostCall("crypto.base64Encode", { data: String(data), urlSafe: !!urlSafe }).value; },
      base64Decode: function(data) { return hostCall("crypto.base64Decode", { data: String(data) }).value; },
      randomBytesHex: function(length) { return hostCall("crypto.randomBytesHex", { length: length || 16 }).value; }
    },
    webview: {
      evalChallenge: function(opts) {
        return hostCall("webview.evalChallenge", opts || {});
      }
    },
    log: {
      info: function(msg) { hostCall("log.info", { message: String(msg) }); },
      warn: function(msg) { hostCall("log.warn", { message: String(msg) }); },
      error: function(msg) { hostCall("log.error", { message: String(msg) }); },
      diag: function(event, fields) {
        hostCall("log.diag", { event: String(event || "event"), fields: fields || {} });
      }
    },
    runtime: {
      info: function() { return hostCall("runtime.info", {}); }
    }
  };

  global.purevideo = purevideo;
  // Spec-compliant Latin-1 binary-safe atob/btoa (preserves raw bytes 0x00..0xFF without UTF-8 mangling)
  var _b64Chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  var _b64Map = {};
  for (var _bi = 0; _bi < _b64Chars.length; _bi++) _b64Map[_b64Chars.charAt(_bi)] = _bi;
  _b64Map["-"] = 62;
  _b64Map["_"] = 63;
  if (typeof global.btoa !== "function") {
    global.btoa = function(input) {
      var str = String(input);
      var out = "";
      for (var i = 0; i < str.length; i += 3) {
        var b0 = str.charCodeAt(i) & 0xFF;
        var has1 = i + 1 < str.length;
        var has2 = i + 2 < str.length;
        var b1 = has1 ? (str.charCodeAt(i + 1) & 0xFF) : 0;
        var b2 = has2 ? (str.charCodeAt(i + 2) & 0xFF) : 0;
        var trip = (b0 << 16) | (b1 << 8) | b2;
        out += _b64Chars.charAt((trip >> 18) & 63);
        out += _b64Chars.charAt((trip >> 12) & 63);
        out += has1 ? _b64Chars.charAt((trip >> 6) & 63) : "=";
        out += has2 ? _b64Chars.charAt(trip & 63) : "=";
      }
      return out;
    };
  }
  if (typeof global.atob !== "function") {
    global.atob = function(input) {
      var s = String(input).replace(/[\s=]+/g, "");
      var out = "";
      for (var i = 0; i < s.length; i += 4) {
        var c0 = _b64Map[s.charAt(i)] || 0;
        var c1 = _b64Map[s.charAt(i + 1)] || 0;
        var has2 = i + 2 < s.length;
        var has3 = i + 3 < s.length;
        var c2 = has2 ? (_b64Map[s.charAt(i + 2)] || 0) : 0;
        var c3 = has3 ? (_b64Map[s.charAt(i + 3)] || 0) : 0;
        var trip = (c0 << 18) | (c1 << 12) | (c2 << 6) | c3;
        out += String.fromCharCode((trip >> 16) & 0xFF);
        if (has2) out += String.fromCharCode((trip >> 8) & 0xFF);
        if (has3) out += String.fromCharCode(trip & 0xFF);
      }
      return out;
    };
  }
  global.console = {
    log: function() { purevideo.log.info(Array.prototype.slice.call(arguments).join(" ")); },
    info: function() { purevideo.log.info(Array.prototype.slice.call(arguments).join(" ")); },
    warn: function() { purevideo.log.warn(Array.prototype.slice.call(arguments).join(" ")); },
    error: function() { purevideo.log.error(Array.prototype.slice.call(arguments).join(" ")); }
  };
})(globalThis);
"""

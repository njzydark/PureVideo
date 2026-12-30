package dev.njzy.purevideo.core.plugin

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Sanitized persistent ring-buffer diagnostic log (`<filesDir>/diag/playback_diag.jsonl`)
 * surviving Android's 4 MiB main logcat buffer wrap-around for post-mortem playback/auth triage.
 *
 * Strictly redacts OAuth tokens, cookies, signatures, query params, and secrets before writing.
 */
object PlaybackDiagLog {
    private const val DIR_NAME = "diag"
    private const val FILE_NAME = "playback_diag.jsonl"
    private const val MAX_LINES = 200
    private const val TRIM_TRIGGER_LINES = 240
    private const val MAX_BYTES = 128 * 1024L
    private const val MAX_VALUE_LEN = 220

    private val lock = Any()
    @Volatile private var logFile: File? = null
    @Volatile private var approxLineCount: Int = 0

    private val isoFormat =
        ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
        }

    fun init(baseDir: File) {
        synchronized(lock) {
            val diagDir = File(baseDir, DIR_NAME)
            runCatching { diagDir.mkdirs() }
            val target = File(diagDir, FILE_NAME)
            logFile = target
            approxLineCount =
                if (target.isFile) runCatching { target.readLines(Charsets.UTF_8).size }.getOrDefault(0)
                else 0
        }
    }

    /** Test-only hook to detach or reset the persistent diagnostic file. */
    internal fun resetForTest() {
        synchronized(lock) {
            logFile = null
            approxLineCount = 0
        }
    }

    fun filePath(): String = logFile?.absolutePath.orEmpty()

    fun record(
        category: String,
        event: String,
        fields: Map<String, Any?> = emptyMap(),
        nowMs: Long = System.currentTimeMillis(),
    ) {
        val target = logFile ?: return
        val entry =
            JsonObject().apply {
                addProperty("ts", isoFormat.get()?.format(Date(nowMs)) ?: nowMs.toString())
                addProperty("cat", sanitizeValue(category, 48))
                addProperty("ev", sanitizeValue(event, 64))
                fields.forEach { (rawKey, rawVal) ->
                    val k = rawKey.trim().take(40)
                    if (k.isEmpty() || rawVal == null || isSensitiveDiagKey(k)) return@forEach
                    when (rawVal) {
                        is Boolean -> addProperty(k, rawVal)
                        is Int -> addProperty(k, rawVal)
                        is Long -> addProperty(k, rawVal)
                        is Double -> if (rawVal.isFinite()) addProperty(k, rawVal)
                        is Float -> if (rawVal.isFinite()) addProperty(k, rawVal)
                        else -> {
                            val clean = sanitizeValue(rawVal.toString(), MAX_VALUE_LEN)
                            if (clean.isNotEmpty()) addProperty(k, clean)
                        }
                    }
                }
            }
        val line = entry.toString() + "\n"
        synchronized(lock) {
            runCatching {
                target.parentFile?.mkdirs()
                target.appendText(line, Charsets.UTF_8)
                approxLineCount++
                if (approxLineCount >= TRIM_TRIGGER_LINES || target.length() > MAX_BYTES) {
                    trimLocked(target)
                }
            }
        }
    }

    fun readRecent(limit: Int = 50): List<JsonObject> {
        val target = logFile ?: return emptyList()
        val safeLimit = limit.coerceIn(1, MAX_LINES)
        synchronized(lock) {
            if (!target.isFile) return emptyList()
            val lines = runCatching { target.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
            return lines.takeLast(safeLimit).mapNotNull { line ->
                runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull()
            }
        }
    }

    private fun trimLocked(target: File) {
        val lines = runCatching { target.readLines(Charsets.UTF_8) }.getOrDefault(emptyList())
        val kept = lines.takeLast(MAX_LINES)
        val tmp = File(target.parentFile, "$FILE_NAME.tmp")
        tmp.writeText(kept.joinToString("\n", postfix = if (kept.isEmpty()) "" else "\n"), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
            tmp.delete()
        }
        approxLineCount = kept.size
    }

    internal fun isSensitiveDiagKey(key: String): Boolean {
        val k = key.lowercase(Locale.US)
        return "token" in k && k != "tokenrefreshed" && k != "potokenlen" && k != "potokenrefreshed" ||
            "cookie" in k ||
            "secret" in k ||
            "password" in k ||
            "authorization" in k ||
            "sapisid" in k ||
            "apikey" in k ||
            "api_key" in k
    }

    internal fun sanitizeValue(raw: String, maxLen: Int = MAX_VALUE_LEN): String {
        if (raw.isBlank()) return ""
        var s = redactSensitiveForPluginLog(raw)
        // Strip Google OAuth access_token (`ya29.`), refresh_token (`1//`), and URL query strings
        s = s.replace(Regex("""ya29\.[A-Za-z0-9._-]+"""), "[REDACTED]")
        s = s.replace(Regex("""1//[A-Za-z0-9._-]+"""), "[REDACTED]")
        s = s.replace(Regex("""(https?://[^/\s?]+/[^\s?]*)\?[^\s"']+"""), "$1?[REDACTED]")
        s = s.replace('\n', ' ').replace('\r', ' ').trim()
        return if (s.length > maxLen) s.take(maxLen) else s
    }
}

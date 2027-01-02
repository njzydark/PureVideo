package dev.njzy.purevideo.core.scene.director

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.model.ExternalMediaIds
import dev.njzy.purevideo.core.plugin.DEFAULT_HOST_CAPABILITIES
import dev.njzy.purevideo.core.plugin.PluginCompatibilityResult
import dev.njzy.purevideo.core.plugin.computeSha256Hex
import dev.njzy.purevideo.core.plugin.resolveCurrentHostAppVersion
import dev.njzy.purevideo.core.scene.external.optStr
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.client
import java.io.File
import java.util.Locale
import okhttp3.OkHttpClient
import okhttp3.Request

private const val MAX_DIRECTOR_JSON_BYTES = 8L * 1024L * 1024L // 8 MiB ceiling for JSON scripts

/**
 * Persistence and import manager for `.pvdirector.json` dynamic movie/timeline scene director
 * tracks:
 * - Validates schema, `apiVersion`, SemVer host compatibility (`evaluatePluginCompatibility`), and
 *   stores SHA-256 provenance under `filesDir/director_scripts/<id>/`.
 * - Supports local file import, HTTP(S) URL import, listing, matching, and clean uninstall.
 */
class SceneDirectorManager(
    private val directorsRootDir: File,
    private val httpClient: OkHttpClient = client,
    private val currentAppVersion: String = resolveCurrentHostAppVersion(),
    private val hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
) {
    private val gson = Gson()

    init {
        directorsRootDir.mkdirs()
    }

    private fun directorDir(id: String): File = File(directorsRootDir, id.trim())
    private fun scriptFile(id: String): File = File(directorDir(id), "director.pvdirector.json")
    private fun metaFile(id: String): File = File(directorDir(id), "meta.json")

    fun evaluateCompatibility(spec: DirectorScriptSpec): PluginCompatibilityResult =
        evaluateDirectorCompatibility(
            spec = spec,
            currentAppVersion = currentAppVersion,
            hostCapabilities = hostCapabilities,
        )

    fun listInstalled(): List<InstalledDirectorRecord> {
        val dirs = directorsRootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        return dirs
            .mapNotNull { readInstalledRecord(it.name) }
            .sortedBy { it.spec.name.lowercase(Locale.US) }
    }

    fun getInstalled(id: String): InstalledDirectorRecord? = readInstalledRecord(id.trim())

    fun findBestMatch(externalIds: ExternalMediaIds?, title: String): MatchedDirectorScript? {
        val compatible =
            listInstalled()
                .map { it.spec }
                .filter { evaluateCompatibility(it).isCompatible }
        return matchBestDirectorScript(compatible, externalIds, title)
    }

    fun importFromUrl(url: String): InstalledDirectorRecord {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) {
            throw Failure("导演轨链接必须以 http:// 或 https:// 开头")
        }
        val req = Request.Builder().url(trimmed).header("User-Agent", "PureVideo-DirectorManager").build()
        val raw =
            try {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Failure("下载导演轨失败（HTTP ${resp.code}）")
                    val body = resp.body ?: throw Failure("下载导演轨响应为空")
                    if (body.contentLength() > MAX_DIRECTOR_JSON_BYTES) {
                        throw Failure("导演轨文件超出 8 MiB 上限")
                    }
                    val bytes = body.bytes()
                    if (bytes.size > MAX_DIRECTOR_JSON_BYTES) {
                        throw Failure("导演轨文件超出 8 MiB 上限")
                    }
                    String(bytes, Charsets.UTF_8)
                }
            } catch (f: Failure) {
                throw f
            } catch (err: Exception) {
                throw Failure("下载导演轨失败：${err.message ?: "网络异常"}")
            }
        return importFromRawJson(raw, installSource = "url", sourceUrl = trimmed)
    }

    fun importFromRawJson(
        rawJson: String,
        installSource: String = "local",
        sourceUrl: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): InstalledDirectorRecord {
        if (rawJson.isBlank()) throw Failure("导演轨内容为空")
        if (rawJson.toByteArray(Charsets.UTF_8).size > MAX_DIRECTOR_JSON_BYTES) {
            throw Failure("导演轨文件超出 8 MiB 上限")
        }
        val spec =
            runCatching { parseDirectorScriptJson(rawJson) }
                .getOrElse { err -> throw Failure("导演轨 JSON 解析失败：${err.message}") }
        val validationErr = validateDirectorScript(spec)
        if (validationErr != null) throw Failure(validationErr)
        val compat = evaluateCompatibility(spec)
        if (!compat.isCompatible) throw Failure(compat.message)

        val cleanId = spec.id.trim()
        val existing = readInstalledRecord(cleanId)
        val dir = directorDir(cleanId)
        dir.mkdirs()

        val normalizedJson = gson.toJson(spec.copy(id = cleanId))
        val sha = computeSha256Hex(normalizedJson)
        val tmpScript = File(dir, "director.pvdirector.json.tmp")
        val tmpMeta = File(dir, "meta.json.tmp")
        tmpScript.writeText(normalizedJson, Charsets.UTF_8)
        val meta =
            JsonObject().apply {
                addProperty("sha256", sha)
                addProperty("installedAtMs", existing?.installedAtMs ?: nowMs)
                addProperty("updatedAtMs", nowMs)
                addProperty("installSource", installSource)
                addProperty("sourceUrl", sourceUrl)
            }
        tmpMeta.writeText(meta.toString(), Charsets.UTF_8)
        check(tmpScript.renameTo(scriptFile(cleanId))) { "写入导演轨文件失败" }
        check(tmpMeta.renameTo(metaFile(cleanId))) { "写入导演轨元数据失败" }

        return requireNotNull(readInstalledRecord(cleanId)) { "读取已安装导演轨失败" }
    }

    fun uninstall(id: String): Boolean {
        val dir = directorDir(id)
        return if (dir.exists()) dir.deleteRecursively() else false
    }

    private fun readInstalledRecord(id: String): InstalledDirectorRecord? {
        val sf = scriptFile(id)
        if (!sf.isFile) return null
        return runCatching {
            val spec = parseDirectorScriptJson(sf.readText(Charsets.UTF_8))
            val meta =
                metaFile(id)
                    .takeIf { it.isFile }
                    ?.let { runCatching { JsonParser.parseString(it.readText(Charsets.UTF_8)).asJsonObject }.getOrNull() }
            InstalledDirectorRecord(
                spec = spec,
                filePath = sf.absolutePath,
                sha256 = meta?.optStr("sha256").orEmpty(),
                installedAtMs = meta?.get("installedAtMs")?.takeIf { !it.isJsonNull }?.asLong ?: sf.lastModified(),
                updatedAtMs = meta?.get("updatedAtMs")?.takeIf { !it.isJsonNull }?.asLong ?: sf.lastModified(),
                installSource = meta?.optStr("installSource", "local").orEmpty(),
                sourceUrl = meta?.optStr("sourceUrl").orEmpty(),
            )
        }.getOrNull()
    }

    companion object {
        @Volatile private var instance: SceneDirectorManager? = null

        fun get(ctx: Context): SceneDirectorManager {
            val appCtx = ctx.applicationContext
            return instance
                ?: synchronized(this) {
                    instance
                        ?: SceneDirectorManager(
                            directorsRootDir = File(appCtx.filesDir, "director_scripts"),
                        ).also { instance = it }
                }
        }
    }
}

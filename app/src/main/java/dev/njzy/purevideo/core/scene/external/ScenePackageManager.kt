package dev.njzy.purevideo.core.scene.external

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.plugin.DEFAULT_HOST_CAPABILITIES
import dev.njzy.purevideo.core.plugin.PluginCompatibilityResult
import dev.njzy.purevideo.core.plugin.computeSha256Hex
import dev.njzy.purevideo.core.plugin.resolveCurrentHostAppVersion
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.normalizeSceneId
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.client
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipInputStream
import okhttp3.OkHttpClient
import okhttp3.Request

private const val SCENE_PKG_TAG = "PureVideoScenePkg"
private const val SCENE_CATALOG_ASSET_DIR = "scene_catalog"

data class SceneCatalogItem(
    val assetPath: String,
    val manifest: SceneManifest,
    val zipBytes: ByteArray,
)

/** Anti-ZIP-bomb safety limits (NO 64 MiB wall for local/LAN HD scenes). */
const val SCENE_ZIP_MAX_ENTRIES = 256
const val SCENE_ZIP_MAX_UNCOMPRESSED_BYTES = 512L * 1024L * 1024L // 512 MiB anti-bomb ceiling
const val SCENE_ZIP_MAX_EXPANSION_RATIO = 100.0
const val SCENE_ZIP_RATIO_CHECK_MIN_BYTES = 4L * 1024L * 1024L
const val SCENE_REMOTE_MAX_DOWNLOAD_BYTES = 260L * 1024L * 1024L // Matches Workshop 250 MiB tier + margin

/**
 * External `.pvscene.zip` 3D theater package manager:
 * - Safely extracts ZIP archives with strict path-traversal (`../`) and ZIP-bomb guards.
 * - Validates `SceneManifest` schema, SemVer host compatibility (`evaluatePluginCompatibility`),
 *   and 90 fps `.glb` GPU budget via [GlbInspector] (triangles, VRAM, draw calls, emissive nodes).
 * - Persists SHA-256 provenance and inspection metrics in `meta.json`.
 * - Dynamically registers and unregisters [DeclarativeGlbScenePlugin] into [CinemaSceneRegistry].
 */
class ScenePackageManager(
    private val scenesRootDir: File,
    private val registry: CinemaSceneRegistry = CinemaSceneRegistry.default,
    private val httpClient: OkHttpClient = client,
    private val budgetPolicy: GlbBudgetPolicy = GlbBudgetPolicy(),
    private val currentAppVersion: String = resolveCurrentHostAppVersion(),
    private val hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
    private val catalogLoader: () -> List<SceneCatalogItem> = { emptyList() },
    private val onCacheEvict: (sceneId: String) -> Unit = { SceneModelPreloadCache.evict(it) },
) {
    private val gson = Gson()

    init {
        scenesRootDir.mkdirs()
    }

    private fun sceneDir(sceneId: String): File = File(scenesRootDir, normalizeSceneId(sceneId))
    private fun metaFile(dir: File): File = File(dir, ".pvscene_meta.json")

    fun evaluateCompatibility(manifest: SceneManifest): PluginCompatibilityResult =
        evaluateSceneCompatibility(
            manifest = manifest,
            currentAppVersion = currentAppVersion,
            hostCapabilities = hostCapabilities,
        )

    fun listInstalled(): List<InstalledSceneRecord> {
        val dirs = scenesRootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".tmp_") }.orEmpty()
        return dirs
            .mapNotNull { readInstalledRecord(it) }
            .sortedWith(compareBy<InstalledSceneRecord> { it.manifest.sortOrder }.thenBy { it.manifest.name.lowercase(Locale.US) })
    }

    fun getInstalled(sceneId: String): InstalledSceneRecord? =
        readInstalledRecord(sceneDir(sceneId))

    fun listCatalog(): List<SceneCatalogItem> =
        runCatching { catalogLoader() }.getOrDefault(emptyList())

    fun importFromCatalogItem(item: SceneCatalogItem): InstalledSceneRecord =
        importFromZipBytes(
            bytes = item.zipBytes,
            installSource = "catalog",
            sourceUrl = "asset://${item.assetPath}",
        )

    /** Registers all persisted external `.pvscene.zip` plugins into [registry] on app boot. */
    fun syncIntoRegistry(): Int {
        val installed = listInstalled()
        var registered = 0
        for (rec in installed) {
            val compat = evaluateCompatibility(rec.manifest)
            if (!compat.isCompatible) {
                Log.w(SCENE_PKG_TAG, "Skipping incompatible scene ${rec.manifest.id}: ${compat.message}")
                continue
            }
            val modelFile = File(rec.modelPath)
            if (!modelFile.isFile) {
                Log.w(SCENE_PKG_TAG, "Skipping scene ${rec.manifest.id}: missing model ${rec.modelPath}")
                continue
            }
            registry.register(
                DeclarativeGlbScenePlugin(
                    manifest = rec.manifest,
                    modelSource = GlbModelSource.DiskFile(modelFile),
                )
            )
            registered++
        }
        return registered
    }

    fun importFromUrl(url: String): InstalledSceneRecord {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) {
            throw Failure("影厅链接必须以 http:// 或 https:// 开头")
        }
        val req = Request.Builder().url(trimmed).header("User-Agent", "PureVideo-SceneManager").build()
        val bytes =
            try {
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw Failure("下载影厅包失败（HTTP ${resp.code}）")
                    val body = resp.body ?: throw Failure("下载影厅包响应为空")
                    val declared = body.contentLength()
                    if (declared > SCENE_REMOTE_MAX_DOWNLOAD_BYTES) {
                        throw Failure("远端影厅包体积超出下载上限（> 260 MiB）")
                    }
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > SCENE_REMOTE_MAX_DOWNLOAD_BYTES) {
                                throw Failure("远端影厅包体积超出下载上限（> 260 MiB）")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                    out.toByteArray()
                }
            } catch (f: Failure) {
                throw f
            } catch (err: Exception) {
                throw Failure("下载影厅包失败：${err.message ?: "网络异常"}")
            }
        return importFromZipBytes(bytes, installSource = "url", sourceUrl = trimmed)
    }

    fun importFromZipFile(
        zipFile: File,
        installSource: String = "local",
        sourceUrl: String = zipFile.name,
        nowMs: Long = System.currentTimeMillis(),
    ): InstalledSceneRecord {
        if (!zipFile.isFile) throw Failure("所选影厅包文件不存在")
        val sha = sha256File(zipFile)
        val compressedBytes = zipFile.length().coerceAtLeast(1L)
        return zipFile.inputStream().buffered().use { input ->
            importFromZipStream(
                input = input,
                compressedArchiveBytes = compressedBytes,
                packageSha256 = sha,
                installSource = installSource,
                sourceUrl = sourceUrl,
                nowMs = nowMs,
            )
        }
    }

    fun importFromZipBytes(
        bytes: ByteArray,
        installSource: String = "local",
        sourceUrl: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): InstalledSceneRecord {
        if (bytes.isEmpty()) throw Failure("影厅包内容为空")
        val sha = sha256Bytes(bytes)
        return ByteArrayInputStream(bytes).use { input ->
            importFromZipStream(
                input = input,
                compressedArchiveBytes = bytes.size.toLong().coerceAtLeast(1L),
                packageSha256 = sha,
                installSource = installSource,
                sourceUrl = sourceUrl,
                nowMs = nowMs,
            )
        }
    }

    fun importFromZipStream(
        input: InputStream,
        compressedArchiveBytes: Long,
        packageSha256: String,
        installSource: String = "local",
        sourceUrl: String = "",
        nowMs: Long = System.currentTimeMillis(),
    ): InstalledSceneRecord {
        val staging = File(scenesRootDir, ".tmp_${System.nanoTime()}")
        if (!staging.mkdirs()) throw Failure("无法创建影厅临时解压目录")
        try {
            extractZipSafely(input, staging, compressedArchiveBytes)

            val contentRoot = locatePackageRoot(staging)
            val manifestFile = File(contentRoot, "manifest.json")
            if (!manifestFile.isFile) {
                throw Failure("影厅包缺少 manifest.json")
            }
            val manifest =
                runCatching { parseSceneManifestJson(manifestFile.readText(Charsets.UTF_8)) }
                    .getOrElse { err -> throw Failure("manifest.json 格式错误：${err.message}") }

            val validationErr = validateSceneManifest(manifest, allowBuiltinId = false)
            if (validationErr != null) throw Failure(validationErr)

            val compat = evaluateCompatibility(manifest)
            if (!compat.isCompatible) throw Failure(compat.message)

            val modelFile = resolveSafeChildFile(contentRoot, manifest.model)
                ?: throw Failure("模型路径非法：${manifest.model}")
            if (!modelFile.isFile) {
                throw Failure("影厅包缺少声明的 3D 模型文件：${manifest.model}")
            }

            val requiredBindingNodes = manifest.lighting.emissiveBindings.map { it.nodeName }
            val inspection =
                if (modelFile.extension.equals("glb", ignoreCase = true)) {
                    val report =
                        GlbInspector.inspectFile(
                            file = modelFile,
                            requiredNodeNames = requiredBindingNodes,
                            policy = budgetPolicy,
                        )
                    if (!report.passed) {
                        throw Failure(report.errors.first())
                    }
                    report
                } else {
                    // .usdz basic integrity guard
                    if (modelFile.length() < 64L) {
                        throw Failure("无效的 USDZ 模型文件（体积过小）")
                    }
                    GlbInspectionReport(
                        fileSizeBytes = modelFile.length(),
                        estimatedVramBytes = modelFile.length() * 2L,
                    )
                }

            val canonicalId = normalizeSceneId(manifest.id)
            val existing = getInstalled(canonicalId)
            val targetDir = sceneDir(canonicalId)
            val normalizedManifest = manifest.copy(id = canonicalId)

            // Write normalized manifest & provenance metadata inside contentRoot before atomic swap
            File(contentRoot, "manifest.json").writeText(gson.toJson(normalizedManifest), Charsets.UTF_8)
            val relModelPath = modelFile.relativeTo(contentRoot).invariantSeparatorsPath
            val meta =
                JsonObject().apply {
                    addProperty("sceneId", canonicalId)
                    addProperty("modelRelPath", relModelPath)
                    addProperty("packageSha256", packageSha256)
                    addProperty("triangleCount", inspection.triangleCount)
                    addProperty("primitiveCount", inspection.primitiveCount)
                    addProperty("estimatedVramBytes", inspection.estimatedVramBytes)
                    add(
                        "warnings",
                        JsonArray().apply { inspection.warnings.forEach { add(it) } },
                    )
                    addProperty("installedAtMs", existing?.installedAtMs ?: nowMs)
                    addProperty("updatedAtMs", nowMs)
                    addProperty("installSource", installSource)
                    addProperty("sourceUrl", sourceUrl)
                }
            metaFile(contentRoot).writeText(meta.toString(), Charsets.UTF_8)

            // Atomic directory replacement
            val backupDir = File(scenesRootDir, ".bak_${canonicalId}_${System.nanoTime()}")
            if (targetDir.exists()) {
                if (!targetDir.renameTo(backupDir)) {
                    targetDir.deleteRecursively()
                }
            }
            val promoted =
                if (contentRoot == staging) {
                    staging.renameTo(targetDir)
                } else {
                    contentRoot.renameTo(targetDir)
                }
            if (!promoted) {
                if (backupDir.exists()) backupDir.renameTo(targetDir)
                throw Failure("安装影厅文件写入失败")
            }
            if (backupDir.exists()) backupDir.deleteRecursively()
            if (staging.exists()) staging.deleteRecursively()

            val installedRecord =
                requireNotNull(readInstalledRecord(targetDir)) { "安装后读取影厅记录失败" }
            onCacheEvict(canonicalId)
            registry.register(
                DeclarativeGlbScenePlugin(
                    manifest = installedRecord.manifest,
                    modelSource = GlbModelSource.DiskFile(File(installedRecord.modelPath)),
                )
            )
            return installedRecord
        } catch (err: Exception) {
            staging.deleteRecursively()
            throw err
        }
    }

    fun uninstall(sceneId: String): Boolean {
        val canonicalId = normalizeSceneId(sceneId)
        if (canonicalId.startsWith("builtin.")) return false
        val unregistered = registry.unregister(canonicalId)
        onCacheEvict(canonicalId)
        val dir = sceneDir(canonicalId)
        val deleted = if (dir.exists()) dir.deleteRecursively() else false
        return unregistered || deleted
    }

    private fun readInstalledRecord(dir: File): InstalledSceneRecord? {
        val mf = File(dir, "manifest.json")
        if (!mf.isFile) return null
        return runCatching {
            val manifest = parseSceneManifestJson(mf.readText(Charsets.UTF_8))
            val meta =
                metaFile(dir)
                    .takeIf { it.isFile }
                    ?.let { runCatching { JsonParser.parseString(it.readText(Charsets.UTF_8)).asJsonObject }.getOrNull() }
            val relModel = meta?.optStr("modelRelPath").orEmpty().ifBlank { manifest.model }
            val modelFile = resolveSafeChildFile(dir, relModel) ?: return null
            InstalledSceneRecord(
                manifest = manifest,
                directoryPath = dir.absolutePath,
                modelPath = modelFile.absolutePath,
                packageSha256 = meta?.optStr("packageSha256").orEmpty(),
                triangleCount = meta?.optInt("triangleCount", 0) ?: 0,
                primitiveCount = meta?.optInt("primitiveCount", 0) ?: 0,
                estimatedVramBytes = meta?.get("estimatedVramBytes")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                warnings = meta?.optStrList("warnings").orEmpty(),
                installedAtMs = meta?.get("installedAtMs")?.takeIf { !it.isJsonNull }?.asLong ?: mf.lastModified(),
                updatedAtMs = meta?.get("updatedAtMs")?.takeIf { !it.isJsonNull }?.asLong ?: mf.lastModified(),
                installSource = meta?.optStr("installSource", "local").orEmpty(),
                sourceUrl = meta?.optStr("sourceUrl").orEmpty(),
            )
        }.getOrNull()
    }

    private fun locatePackageRoot(staging: File): File {
        if (File(staging, "manifest.json").isFile) return staging
        val topChildren =
            staging.listFiles()
                ?.filter { !it.name.startsWith(".") && it.name != "__MACOSX" }
                .orEmpty()
        if (topChildren.size == 1 && topChildren[0].isDirectory && File(topChildren[0], "manifest.json").isFile) {
            return topChildren[0]
        }
        return staging
    }

    private fun extractZipSafely(
        input: InputStream,
        destDir: File,
        compressedArchiveBytes: Long,
    ) {
        val canonicalRoot = destDir.canonicalPath
        val prefix = if (canonicalRoot.endsWith(File.separator)) canonicalRoot else canonicalRoot + File.separator
        var entryCount = 0
        var totalUncompressed = 0L
        val buf = ByteArray(16 * 1024)

        ZipInputStream(input).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                entryCount++
                if (entryCount > SCENE_ZIP_MAX_ENTRIES) {
                    throw Failure("影厅压缩包内文件数量超过安全上限 ($SCENE_ZIP_MAX_ENTRIES)")
                }
                val rawName = entry.name
                if (
                    rawName.isBlank() ||
                        rawName.startsWith("/") ||
                        rawName.contains('\\') ||
                        rawName.split('/').any { it == ".." }
                ) {
                    throw Failure("检测到非法路径穿越条目，已拒绝导入：$rawName")
                }
                // Skip macOS archive junk cleanly
                if (rawName.startsWith("__MACOSX/") || rawName.endsWith("/.DS_Store") || rawName == ".DS_Store") {
                    zis.closeEntry()
                    continue
                }
                val outFile = File(destDir, rawName)
                val outCanonical = outFile.canonicalPath
                if (!outCanonical.startsWith(prefix)) {
                    throw Failure("检测到路径穿越越界条目，已拒绝导入：$rawName")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    outFile.outputStream().buffered().use { out ->
                        while (true) {
                            val n = zis.read(buf)
                            if (n <= 0) break
                            totalUncompressed += n
                            if (totalUncompressed > SCENE_ZIP_MAX_UNCOMPRESSED_BYTES) {
                                throw Failure("影厅包解压体积超过安全上限，疑似异常压缩包（ZIP 炸弹防护）")
                            }
                            if (
                                totalUncompressed >= SCENE_ZIP_RATIO_CHECK_MIN_BYTES &&
                                    compressedArchiveBytes > 0L &&
                                    totalUncompressed.toDouble() / compressedArchiveBytes.toDouble() >
                                    SCENE_ZIP_MAX_EXPANSION_RATIO
                            ) {
                                throw Failure("影厅包膨胀压缩比异常，已触发 ZIP 炸弹安全拦截")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                }
                zis.closeEntry()
            }
        }
        if (entryCount == 0) {
            throw Failure("无效的 ZIP 影厅压缩包（不包含任何文件）")
        }
    }

    private fun resolveSafeChildFile(root: File, relativePath: String): File? {
        val clean = relativePath.trim()
        if (clean.isEmpty() || clean.startsWith("/") || clean.contains('\\') || clean.split('/').any { it == ".." }) {
            return null
        }
        val candidate = File(root, clean)
        val rootCanonical = root.canonicalPath
        val prefix = if (rootCanonical.endsWith(File.separator)) rootCanonical else rootCanonical + File.separator
        if (!candidate.canonicalPath.startsWith(prefix)) return null
        return candidate
    }

    private fun sha256Bytes(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(16 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        @Volatile private var instance: ScenePackageManager? = null

        fun get(ctx: Context): ScenePackageManager {
            val appCtx = ctx.applicationContext
            return instance
                ?: synchronized(this) {
                    instance
                        ?: ScenePackageManager(
                            scenesRootDir = File(appCtx.filesDir, "scene_plugins"),
                            registry = CinemaSceneRegistry.default,
                            catalogLoader = { loadAssetCatalog(appCtx) },
                        ).also {
                            it.syncIntoRegistry()
                            instance = it
                        }
                }
        }

        private fun loadAssetCatalog(ctx: Context): List<SceneCatalogItem> {
            val names =
                runCatching { ctx.assets.list(SCENE_CATALOG_ASSET_DIR)?.toList().orEmpty() }
                    .getOrDefault(emptyList())
            val out = mutableListOf<SceneCatalogItem>()
            for (name in names.sorted()) {
                if (!name.endsWith(".pvscene.zip", ignoreCase = true) && !name.endsWith(".zip", ignoreCase = true)) {
                    continue
                }
                val path = "$SCENE_CATALOG_ASSET_DIR/$name"
                runCatching {
                    val bytes = ctx.assets.open(path).use { it.readBytes() }
                    val manifestRaw = extractManifestFromZipBytes(bytes) ?: return@runCatching
                    val manifest = parseSceneManifestJson(manifestRaw)
                    out += SceneCatalogItem(assetPath = path, manifest = manifest, zipBytes = bytes)
                }.onFailure { err ->
                    Log.w(SCENE_PKG_TAG, "Skipping invalid catalog scene $path", err)
                }
            }
            return out
        }

        private fun extractManifestFromZipBytes(bytes: ByteArray): String? {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val clean = entry.name.trimStart('/')
                    val parts = clean.split('/')
                    if (!entry.isDirectory && parts.last() == "manifest.json" && parts.size <= 2) {
                        return zis.bufferedReader(Charsets.UTF_8).readText()
                    }
                    zis.closeEntry()
                }
            }
            return null
        }
    }
}

package dev.njzy.purevideo.core.plugin

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.storage.Vault
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request

private const val PLUGIN_TAG = "PureVideoPlugin"
private const val CATALOG_ASSET_DIR = "plugin_catalog"

/**
 * PureVideo dynamic JS plugin manager (100% platform-agnostic, zero hardcoded site logic):
 * - Installs plugins from URL, local `.pvplugin.json`/`.js`, or data-driven `assets/plugin_catalog/`
 * - Enforces manifest validation, `allowedDomains` allowlist, and SHA-256 verification
 * - Supports zero-restart hot updates with QuickJS smoke verification & atomic swap
 * - Completely wipes script files, active runtimes, and Vault storage on uninstall
 */
class PluginManager(
    private val pluginsRootDir: File,
    private val storageBackend: PluginStorageBackend,
    private val onClearAllPluginStorage: (pluginId: String) -> Unit = {},
    private val httpClient: OkHttpClient = client,
    private val httpTransport: PluginHttpTransport = OkHttpPluginHttpTransport(httpClient),
    private val webViewChallengeRunner: PluginWebViewChallengeRunner = NoOpWebViewChallengeRunner,
    private val engineFactory: (HostBridgeCallback) -> JsEngine = { cb -> QuickJsEngine(cb) },
    private val catalogLoader: () -> List<PluginCatalogItem> = { emptyList() },
    private val currentAppVersion: String = resolveCurrentHostAppVersion(),
    private val hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
) {
    private val gson = Gson()
    private val activeRuntimes = ConcurrentHashMap<String, PluginRuntime>()

    init {
        pluginsRootDir.mkdirs()
    }

    private fun pluginDir(pluginId: String): File = File(pluginsRootDir, pluginId)
    private fun manifestFile(pluginId: String): File = File(pluginDir(pluginId), "manifest.json")
    private fun scriptFile(pluginId: String): File = File(pluginDir(pluginId), "script.js")
    private fun metaFile(pluginId: String): File = File(pluginDir(pluginId), "meta.json")

    fun listInstalled(): List<InstalledPluginRecord> {
        val dirs = pluginsRootDir.listFiles()?.filter { it.isDirectory }.orEmpty()
        return dirs
            .mapNotNull { dir -> readInstalledRecord(dir.name) }
            .sortedBy { it.manifest.name.lowercase() }
    }

    fun getInstalled(pluginId: String): InstalledPluginRecord? = readInstalledRecord(pluginId)

    fun listCatalog(): List<PluginCatalogItem> =
        runCatching { catalogLoader() }.getOrDefault(emptyList())

    fun evaluateCompatibility(manifest: PluginManifest): PluginCompatibilityResult =
        evaluatePluginCompatibility(
            manifest = manifest,
            currentAppVersion = currentAppVersion,
            hostCapabilities = hostCapabilities,
        )

    private fun readInstalledRecord(pluginId: String): InstalledPluginRecord? {
        val mf = manifestFile(pluginId)
        val sf = scriptFile(pluginId)
        if (!mf.isFile || !sf.isFile) return null
        return runCatching {
            val manifest = parsePluginManifestJson(mf.readText(Charsets.UTF_8))
            val meta =
                metaFile(pluginId)
                    .takeIf { it.isFile }
                    ?.let { runCatching { JsonParser.parseString(it.readText()).asJsonObject }.getOrNull() }
            InstalledPluginRecord(
                manifest = manifest,
                scriptPath = sf.absolutePath,
                installedAtMs = meta?.optLong("installedAtMs", mf.lastModified()) ?: mf.lastModified(),
                updatedAtMs = meta?.optLong("updatedAtMs", sf.lastModified()) ?: sf.lastModified(),
                installSource = meta?.optStr("installSource", "local").orEmpty(),
                sourceUrl = meta?.optStr("sourceUrl").orEmpty(),
                scriptSha256 = meta?.optStr("scriptSha256").orEmpty(),
            )
        }.getOrNull()
    }

    fun installFromBundle(
        bundle: PluginPackageBundle,
        installSource: String = "local",
        nowMs: Long = System.currentTimeMillis(),
    ): InstalledPluginRecord {
        val manifestErr = validatePluginManifest(bundle.manifest)
        if (manifestErr != null) throw Failure(manifestErr)
        val compat = evaluateCompatibility(bundle.manifest)
        if (!compat.isCompatible) throw Failure(compat.message)
        if (bundle.script.isBlank()) throw Failure("插件脚本为空")

        val actualSha = computeSha256Hex(bundle.script)
        if (bundle.manifest.sha256.isNotBlank() && !actualSha.equals(bundle.manifest.sha256.trim(), ignoreCase = true)) {
            throw Failure("插件 SHA-256 校验未通过，已拒绝安装")
        }

        // Smoke-test the JS bundle in an isolated QuickJS runtime before committing to disk
        val smokeBridge =
            PureVideoHostBridge(
                manifest = bundle.manifest,
                sourceId = "__smoke__",
                storage = InMemoryPluginStorageBackend(),
                http = httpTransport,
                webViewChallenge = NoOpWebViewChallengeRunner,
            )
        PluginRuntime(
            manifest = bundle.manifest,
            scriptCode = bundle.script,
            sourceId = "__smoke__",
            hostBridge = smokeBridge,
            engineFactory = engineFactory,
        ).use { rt ->
            // Verify tabs contract loads cleanly
            rt.getTabs()
        }

        val id = bundle.manifest.id.trim()
        val existing = readInstalledRecord(id)
        val dir = pluginDir(id)
        dir.mkdirs()

        // Atomic write via temp files
        val tmpManifest = File(dir, "manifest.json.tmp")
        val tmpScript = File(dir, "script.js.tmp")
        val tmpMeta = File(dir, "meta.json.tmp")
        val normalizedManifest = bundle.manifest.copy(id = id, sha256 = actualSha)
        tmpManifest.writeText(gson.toJson(normalizedManifest), Charsets.UTF_8)
        tmpScript.writeText(bundle.script, Charsets.UTF_8)
        val metaObj =
            com.google.gson.JsonObject().apply {
                addProperty("installedAtMs", existing?.installedAtMs ?: nowMs)
                addProperty("updatedAtMs", nowMs)
                addProperty("installSource", installSource)
                addProperty("sourceUrl", bundle.sourceUrl)
                addProperty("scriptSha256", actualSha)
            }
        tmpMeta.writeText(metaObj.toString(), Charsets.UTF_8)

        check(tmpManifest.renameTo(manifestFile(id))) { "写入插件清单失败" }
        check(tmpScript.renameTo(scriptFile(id))) { "写入插件脚本失败" }
        check(tmpMeta.renameTo(metaFile(id))) { "写入插件元数据失败" }

        // Close any active runtimes for this pluginId so the next call hot-loads the new version
        closeRuntimesForPlugin(id)

        return requireNotNull(readInstalledRecord(id)) { "安装后读取插件记录失败" }
    }

    fun installFromRawText(raw: String, sourceUrl: String = "", installSource: String = "local"): InstalledPluginRecord {
        val trimmed = raw.trim()
        val bundle =
            if (trimmed.startsWith("{")) {
                parsePluginBundleJson(trimmed, sourceUrl = sourceUrl)
            } else {
                parsePluginJsHeaderBundle(raw, sourceUrl = sourceUrl)
            }
        return installFromBundle(bundle, installSource = installSource)
    }

    fun installFromCatalogItem(item: PluginCatalogItem): InstalledPluginRecord =
        installFromBundle(
            PluginPackageBundle(manifest = item.manifest, script = item.script, sourceUrl = "catalog://${item.assetPath}"),
            installSource = "catalog",
        )

    fun installFromUrl(url: String): InstalledPluginRecord {
        val cleanUrl = url.trim()
        val parsed = runCatching { safe(cleanUrl) }.getOrNull() ?: throw Failure("插件链接格式无效")
        val text = fetchTextUrl(parsed.toString())
        val trimmed = text.trim()
        val bundle =
            if (trimmed.startsWith("{")) {
                val root = JsonParser.parseString(trimmed).asJsonObject
                if (root.has("script") && !root.get("script").isJsonNull && root.get("script").asString.isNotBlank()) {
                    parsePluginBundleJson(trimmed, sourceUrl = cleanUrl)
                } else {
                    val manifest = parsePluginManifestObject(root)
                    val manifestErr = validatePluginManifest(manifest)
                    if (manifestErr != null) throw Failure(manifestErr)
                    val compat = evaluateCompatibility(manifest)
                    if (!compat.isCompatible) throw Failure(compat.message)
                    val entryUrl =
                        parsed.resolve(manifest.entry.ifBlank { "plugin.js" })?.toString()
                            ?: throw Failure("无法解析插件入口脚本地址")
                    val script = fetchTextUrl(entryUrl)
                    PluginPackageBundle(manifest = manifest, script = script, sourceUrl = cleanUrl)
                }
            } else {
                parsePluginJsHeaderBundle(text, sourceUrl = cleanUrl)
            }
        return installFromBundle(bundle, installSource = "url")
    }

    fun checkForUpdate(pluginId: String): PluginUpdateCheckResult {
        val installed =
            readInstalledRecord(pluginId)
                ?: throw Failure("未找到已安装插件：$pluginId")
        val updateUrl =
            installed.manifest.updateUrl.ifBlank {
                installed.sourceUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
            }
        if (updateUrl.isBlank()) {
            return PluginUpdateCheckResult(
                pluginId = pluginId,
                currentVersion = installed.manifest.version,
                remoteVersion = installed.manifest.version,
                hasUpdate = false,
                message = "该插件未配置热更新地址（updateUrl）",
            )
        }
        val raw = fetchTextUrl(updateUrl)
        val root = JsonParser.parseString(raw.trim()).asJsonObject
        val manifestObj = root.get("manifest")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
        val remoteManifest = parsePluginManifestObject(manifestObj)
        if (remoteManifest.id != installed.manifest.id) {
            throw Failure("远端更新清单 ID 不匹配（${remoteManifest.id} != ${installed.manifest.id}）")
        }
        val err = validatePluginManifest(remoteManifest)
        if (err != null) throw Failure(err)
        val newer = compareSemver(remoteManifest.version, installed.manifest.version) > 0
        val compat = evaluateCompatibility(remoteManifest)
        if (newer && !compat.isCompatible) {
            return PluginUpdateCheckResult(
                pluginId = pluginId,
                currentVersion = installed.manifest.version,
                remoteVersion = remoteManifest.version,
                hasUpdate = true,
                remoteManifest = remoteManifest,
                message = "发现新版本 v${remoteManifest.version}，但${compat.message}",
                compatible = false,
                compatibility = compat,
            )
        }
        return PluginUpdateCheckResult(
            pluginId = pluginId,
            currentVersion = installed.manifest.version,
            remoteVersion = remoteManifest.version,
            hasUpdate = newer,
            remoteManifest = remoteManifest,
            message = if (newer) "发现新版本 v${remoteManifest.version}" else "已是最新版本 v${installed.manifest.version}",
            compatible = compat.isCompatible,
            compatibility = compat,
        )
    }

    fun applyHotUpdate(pluginId: String): InstalledPluginRecord {
        val installed =
            readInstalledRecord(pluginId)
                ?: throw Failure("未找到已安装插件：$pluginId")
        val updateUrl =
            installed.manifest.updateUrl.ifBlank {
                installed.sourceUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
            }
        if (updateUrl.isBlank()) throw Failure("该插件未配置热更新地址")
        val parsed = runCatching { safe(updateUrl) }.getOrNull() ?: throw Failure("热更新地址无效")
        val raw = fetchTextUrl(parsed.toString())
        val trimmed = raw.trim()
        val bundle =
            if (trimmed.startsWith("{")) {
                val root = JsonParser.parseString(trimmed).asJsonObject
                if (root.has("script") && !root.get("script").isJsonNull && root.get("script").asString.isNotBlank()) {
                    parsePluginBundleJson(trimmed, sourceUrl = updateUrl)
                } else {
                    val manifest = parsePluginManifestObject(root)
                    val manifestErr = validatePluginManifest(manifest)
                    if (manifestErr != null) throw Failure(manifestErr)
                    val compat = evaluateCompatibility(manifest)
                    if (!compat.isCompatible) throw Failure(compat.message)
                    val entryUrl =
                        parsed.resolve(manifest.entry.ifBlank { "plugin.js" })?.toString()
                            ?: throw Failure("无法解析更新脚本地址")
                    val script = fetchTextUrl(entryUrl)
                    PluginPackageBundle(manifest = manifest, script = script, sourceUrl = updateUrl)
                }
            } else {
                parsePluginJsHeaderBundle(raw, sourceUrl = updateUrl)
            }
        if (bundle.manifest.id != pluginId) {
            throw Failure("热更新包 ID 与当前插件不匹配")
        }
        val compat = evaluateCompatibility(bundle.manifest)
        if (!compat.isCompatible) {
            throw Failure(compat.message)
        }
        return installFromBundle(bundle, installSource = installed.installSource.ifBlank { "url" })
    }

    fun uninstall(pluginId: String) {
        closeRuntimesForPlugin(pluginId)
        webViewChallengeRunner.destroySessionsByPrefix("$pluginId:")
        pluginDir(pluginId).deleteRecursively()
        onClearAllPluginStorage(pluginId)
    }

    fun runtimeKey(pluginId: String, sourceId: String): String = "$pluginId:$sourceId"

    fun getOrCreateRuntime(pluginId: String, sourceId: String): PluginRuntime {
        val key = runtimeKey(pluginId, sourceId)
        activeRuntimes[key]?.let { return it }
        synchronized(this) {
            activeRuntimes[key]?.let { return it }
            val record =
                readInstalledRecord(pluginId)
                    ?: throw Failure("插件未安装或已卸载：$pluginId")
            val script = File(record.scriptPath).readText(Charsets.UTF_8)
            val bridge =
                PureVideoHostBridge(
                    manifest = record.manifest,
                    sourceId = sourceId,
                    storage = storageBackend,
                    http = httpTransport,
                    webViewChallenge = webViewChallengeRunner,
                    logger = { level, pid, msg ->
                        runCatching {
                            when (level) {
                                "error" -> Log.e(PLUGIN_TAG, "[$pid] $msg")
                                "warn" -> Log.w(PLUGIN_TAG, "[$pid] $msg")
                                else -> Log.i(PLUGIN_TAG, "[$pid] $msg")
                            }
                        }
                    },
                )
            val rt =
                PluginRuntime(
                    manifest = record.manifest,
                    scriptCode = script,
                    sourceId = sourceId,
                    hostBridge = bridge,
                    engineFactory = engineFactory,
                )
            activeRuntimes[key] = rt
            return rt
        }
    }

    fun closeRuntime(pluginId: String, sourceId: String) {
        activeRuntimes.remove(runtimeKey(pluginId, sourceId))?.let { runCatching { it.close() } }
        webViewChallengeRunner.destroySessionsByPrefix("$pluginId:$sourceId:")
    }

    fun closeRuntimesForPlugin(pluginId: String) {
        val prefix = "$pluginId:"
        activeRuntimes.keys.filter { it.startsWith(prefix) }.forEach { k ->
            activeRuntimes.remove(k)?.let { runCatching { it.close() } }
        }
        webViewChallengeRunner.destroySessionsByPrefix(prefix)
    }

    private fun fetchTextUrl(url: String): String {
        val req = Request.Builder().url(safe(url)).get().build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw Failure("拉取插件失败 · HTTP ${resp.code}")
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) throw Failure("插件内容为空")
            return body
        }
    }

    companion object {
        @Volatile private var instance: PluginManager? = null

        fun get(ctx: Context): PluginManager {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                val appCtx = ctx.applicationContext
                PlaybackDiagLog.init(appCtx.filesDir)
                val vault = Vault(appCtx)
                PluginManager(
                    pluginsRootDir = File(appCtx.filesDir, "plugins"),
                    storageBackend = vault.pluginStorageBackend(),
                    onClearAllPluginStorage = { pluginId -> vault.clearAllPluginStorage(pluginId) },
                    httpClient = client,
                    httpTransport = OkHttpPluginHttpTransport(client),
                    webViewChallengeRunner = AndroidWebViewChallengeRunner(appCtx),
                    catalogLoader = { loadCatalogFromAssets(appCtx) },
                ).also { instance = it }
            }
        }

        private fun loadCatalogFromAssets(ctx: Context): List<PluginCatalogItem> {
            val names = runCatching { ctx.assets.list(CATALOG_ASSET_DIR)?.toList().orEmpty() }.getOrDefault(emptyList())
            return names
                .filter { it.endsWith(".pvplugin.json", ignoreCase = true) }
                .mapNotNull { fileName ->
                    val assetPath = "$CATALOG_ASSET_DIR/$fileName"
                    runCatching {
                        val raw = ctx.assets.open(assetPath).bufferedReader(Charsets.UTF_8).use { it.readText() }
                        val bundle = parsePluginBundleJson(raw, sourceUrl = "catalog://$assetPath")
                        PluginCatalogItem(assetPath = assetPath, manifest = bundle.manifest, script = bundle.script)
                    }.getOrNull()
                }
                .sortedBy { it.manifest.name.lowercase() }
        }
    }
}

/**
 * PureVideo [SourceInstance] adapter backed by [PluginRuntime]:
 * Translates generic `Kind.PLUGIN` Browse / Search / Detail / Playback / Progress calls
 * without a single platform-specific branch in Kotlin core.
 */
class PluginSourceClient(
    private val source: SourceInstance,
    private val manager: PluginManager,
) {
    val pluginId: String
        get() = source.pluginId.orEmpty()

    private fun runtime(): PluginRuntime = manager.getOrCreateRuntime(pluginId, source.id)

    fun manifest(): PluginManifest? = manager.getInstalled(pluginId)?.manifest

    fun tabs(): PluginTabsResult = runtime().getTabs()

    fun authState(verify: Boolean = false): PluginAuthState = runtime().getAuthState(verify)

    fun beginAuth(method: String = ""): PluginAuthSession = runtime().beginAuth(method)

    fun pollAuth(sessionId: String): PluginAuthPollResult = runtime().pollAuth(sessionId)

    fun completeWebAuth(cookies: Map<String, String>, url: String = ""): PluginAuthState =
        runtime().completeWebAuth(cookies, url)

    fun signOut() = runtime().signOut()

    fun page(
        nodeId: String,
        detail: Entry? = null,
        filterId: String = "",
        cursor: String = "",
        refresh: Boolean = false,
        previousEntries: List<Entry> = emptyList(),
    ): Page {
        val rt = runtime()
        if (detail != null) {
            return if (detail.folder && detail.itemType == "Channel") {
                rt.getChannel(detail.id, cursor)
            } else {
                rt.getDetail(detail.id)
            }
        }
        if (nodeId.startsWith("q:")) {
            return rt.search(nodeId.removePrefix("q:"), cursor, filterId)
        }
        if (nodeId.startsWith("ch:")) {
            return rt.getChannel(nodeId.removePrefix("ch:"), cursor)
        }
        val tabsRes = rt.getTabs()
        val navNodes = tabsRes.tabs.map { NavigationNode(it.id, it.name, it.type) }
        val activeTab = tabsRes.tabs.firstOrNull { it.id == nodeId } ?: tabsRes.tabs.firstOrNull()
        val effectiveFilter =
            filterId.ifBlank {
                if (activeTab?.hasLeftRail == true) tabsRes.personalRail.firstOrNull()?.id.orEmpty()
                else ""
            }
        val seenIds = if (refresh) previousEntries.map { it.id } else emptyList()
        val fetched =
            rt.getFeed(
                tabId = nodeId,
                sectionId = effectiveFilter,
                filterId = effectiveFilter,
                cursor = cursor,
                refresh = refresh,
                seenIds = seenIds,
            )
        val railNodes =
            if (fetched.leftRailItems.isNotEmpty()) fetched.leftRailItems
            else if (activeTab?.hasLeftRail == true) {
                tabsRes.personalRail.map { NavigationNode(it.id, it.label, it.icon) }
            } else emptyList()

        return fetched.copy(
            nodes = fetched.nodes.ifEmpty { navNodes },
            leftRailItems = railNodes,
            selectedFilterId = fetched.selectedFilterId.ifBlank { effectiveFilter },
        )
    }

    fun play(
        item: Entry,
        qualityId: String = "",
        episodeQueue: List<Entry> = emptyList(),
    ): PlaybackTarget {
        val desc = runtime().resolvePlayback(item.id, qualityId)
        return buildPluginPlaybackTarget(source, item, desc, episodeQueue)
    }

    fun reportProgress(
        itemId: String,
        positionMs: Long,
        durationMs: Long,
        state: String,
        trackingToken: String = "",
    ): Boolean = runtime().reportProgress(itemId, positionMs, durationMs, state, trackingToken)

    fun refreshPoToken(itemId: String, force: Boolean = true): String =
        runtime().refreshPoToken(itemId, force)

    fun capabilities(): PluginCapabilities = manifest()?.capabilities ?: PluginCapabilities()

    fun getInteractions(itemId: String = "", channelId: String = ""): PluginInteractionState? =
        runtime().getInteractions(itemId, channelId)

    fun performAction(
        action: String,
        itemId: String = "",
        channelId: String = "",
        active: Boolean = true,
    ): PluginActionResult = runtime().performAction(action, itemId, channelId, active)

    fun getComments(
        itemId: String,
        sort: String = "",
        cursor: String = "",
    ): PluginCommentsPage = runtime().getComments(itemId, sort, cursor)

    fun getCommentReplies(
        itemId: String,
        commentId: String,
        cursor: String = "",
    ): PluginCommentsPage = runtime().getCommentReplies(itemId, commentId, cursor)

    fun pollLiveChat(
        itemId: String,
        cursor: String = "",
    ): PluginLiveChatBatch = runtime().pollLiveChat(itemId, cursor)
}

/** Converts a [PluginPlaybackDescriptor] into a PureVideo [PlaybackTarget] for Media3 playback. */
fun buildPluginPlaybackTarget(
    source: SourceInstance,
    item: Entry,
    desc: PluginPlaybackDescriptor,
    episodeQueue: List<Entry> = emptyList(),
    skipSegments: List<MediaSkipSegment> = emptyList(),
    externalIds: ExternalMediaIds? = null,
    seekPreview: SeekPreviewSpec? = null,
): PlaybackTarget {
    val videoOpts =
        desc.videoOptions.mapIndexed { idx, opt ->
            val qn = opt.itag.takeIf { it > 0 } ?: opt.height.takeIf { it > 0 } ?: (idx + 1)
            val label =
                opt.label.ifBlank {
                    buildString {
                        append(if (opt.height >= 2160) "4K · ${opt.height}p" else if (opt.height > 0) "${opt.height}p" else "自动")
                        if (opt.fps >= 48) append(" ${opt.fps}fps")
                        if (opt.hdrTag.isNotBlank()) append(" ${opt.hdrTag}")
                        else if (opt.isHdr) append(" HDR")
                        val shortCodec = shortPluginCodecLabel(opt.codecs)
                        if (shortCodec.isNotBlank()) append(" · $shortCodec")
                    }
                }
            val shortLabel =
                opt.shortLabel.ifBlank {
                    if (opt.height >= 2160) "4K" else if (opt.height > 0) "${opt.height}P" else label
                }
            BiliVideoOption(
                qn = qn,
                label = label,
                shortLabel = shortLabel,
                width = opt.width,
                height = opt.height,
                fps = if (opt.fps > 0) "${opt.fps}" else "",
                codecs = opt.codecs,
                codecLabel = shortPluginCodecLabel(opt.codecs),
                bandwidth = opt.bitrate,
                url = opt.url.ifBlank { desc.videoUrl },
                urls = opt.urls.ifEmpty { listOfNotNull(opt.url.takeIf { it.isNotBlank() }) },
            )
        }
    val audioOpts =
        desc.audioOptions.mapIndexed { idx, opt ->
            val id = opt.itag.takeIf { it > 0 } ?: (idx + 1)
            BiliAudioOption(
                id = id,
                label = opt.label.ifBlank { shortPluginCodecLabel(opt.codecs).ifBlank { "默认音轨" } },
                detail = if (opt.bitrate > 0L) "${opt.bitrate / 1000} kbps" else "",
                codecs = opt.codecs,
                bandwidth = opt.bitrate,
                url = opt.url.ifBlank { desc.audioUrl },
                urls = opt.urls.ifEmpty { listOfNotNull(opt.url.takeIf { it.isNotBlank() }) },
            )
        }
    val isDirectFallbackWithoutSelection =
        desc.selectedQualityId.isBlank() &&
            desc.transport != PluginStreamTransport.UMP_SABR &&
            desc.videoOptions.isNotEmpty()
    val selectedOpt =
        if (isDirectFallbackWithoutSelection) {
            null
        } else {
            desc.videoOptions.firstOrNull {
                desc.selectedQualityId.isNotBlank() &&
                    (it.qualityId == desc.selectedQualityId || it.itag.toString() == desc.selectedQualityId)
            } ?: desc.videoOptions.firstOrNull()
        }
    val selectedQn =
        if (isDirectFallbackWithoutSelection) {
            0
        } else {
            selectedOpt?.let { it.itag.takeIf { tag -> tag > 0 } ?: it.height }
                ?: desc.sabr?.selectedVideoItag
                ?: videoOpts.firstOrNull()?.qn
                ?: 0
        }
    val selectedAudioId =
        if (isDirectFallbackWithoutSelection) {
            0
        } else {
            desc.sabr?.selectedAudioItag
                ?: audioOpts.firstOrNull()?.id
                ?: 0
        }

    val colorHint =
        if (isDirectFallbackWithoutSelection) {
            null
        } else {
            selectedOpt?.let { opt ->
                if (opt.isHdr || opt.hdrTag.isNotBlank() || opt.colorTransfer > 0 || opt.codecs.isNotBlank()) {
                    VideoColorHint(
                        sampleMimeType = opt.mimeType,
                        codecs = opt.codecs,
                        colorSpace = opt.colorSpace,
                        colorTransfer = opt.colorTransfer,
                        colorRange = opt.colorRange,
                        hdrFormatTag = opt.hdrTag.ifBlank { if (opt.isHdr) "HDR10" else "" },
                    )
                } else null
            } ?: item.colorHint
        }

    val extSubs =
        desc.subtitles.map { sub ->
            ExternalSubtitle(
                url = sub.url,
                label = sub.label,
                language = sub.language,
                mimeType = sub.mimeType,
                isDefault = sub.isDefault,
            )
        }

    val primaryUrl =
        when (desc.transport) {
            PluginStreamTransport.UMP_SABR ->
                desc.sabr?.serverAbrStreamingUrl?.ifBlank { desc.videoUrl }.orEmpty()
            else -> desc.videoUrl.ifBlank { desc.videoUrls.firstOrNull().orEmpty() }
        }

    val primaryAudio =
        when (desc.transport) {
            PluginStreamTransport.DUAL_STREAM ->
                desc.audioUrl.ifBlank { desc.audioUrls.firstOrNull().orEmpty() }
            else -> ""
        }

    return PlaybackTarget(
        source = source,
        item = item.copy(
            duration = desc.durationMs.takeIf { it > 0L } ?: item.duration,
            colorHint = colorHint,
        ),
        url = primaryUrl,
        headers = desc.headers,
        audio = primaryAudio,
        videoOptions = videoOpts,
        audioOptions = audioOpts,
        selectedVideoQn = selectedQn,
        selectedAudioId = selectedAudioId,
        externalSubs = extSubs,
        episodeQueue = episodeQueue,
        videoUrls = desc.videoUrls,
        audioUrls = desc.audioUrls,
        chunkedRange = desc.chunkedRange || desc.transport == PluginStreamTransport.DUAL_STREAM,
        isLive = desc.isLive,
        skipSegments = skipSegments,
        externalIds = externalIds,
        seekPreview = seekPreview,
        pluginPlayback = desc,
    )
}

internal fun shortPluginCodecLabel(codecs: String): String {
    val c = codecs.lowercase()
    return when {
        c.startsWith("av01") || "av1" in c -> "AV1"
        c.startsWith("vp09") || c.startsWith("vp9") -> "VP9"
        c.startsWith("hev1") || c.startsWith("hvc1") || "hevc" in c -> "HEVC"
        c.startsWith("avc1") || "h264" in c -> "AVC"
        "opus" in c -> "Opus"
        c.startsWith("mp4a") || "aac" in c -> "AAC"
        else -> ""
    }
}

/**
 * Platform-agnostic playback progress sync throttle for `Kind.PLUGIN` sources:
 * - Minimum position: 3 seconds (`minPositionMs = 3_000L`)
 * - Periodic sync: every 4 minutes while actively playing
 * - Pause debounce: waits 10 seconds before submitting (cancelled if resumed)
 * - Seek settle: waits until playback stabilizes after seek
 * - Deduplicates identical rounded-second reports and runs asynchronously off UI thread.
 */
class PluginProgressReporter(
    private val itemId: String,
    private val durationMs: Long,
    private val trackingToken: String,
    private val scope: CoroutineScope,
    private val onSubmit: (itemId: String, positionMs: Long, durationMs: Long, state: String, trackingToken: String) -> Unit,
    private val minPositionMs: Long = 3_000L,
    private val periodicIntervalMs: Long = 240_000L,
    private val pauseDebounceMs: Long = 10_000L,
) {
    private var lastSubmittedSec: Long = -1L
    private var lastSubmittedWallMs: Long = 0L
    private var pausedSinceWallMs: Long = 0L
    private var pendingSeekSettle: Boolean = false

    fun onSeek() {
        pendingSeekSettle = true
        pausedSinceWallMs = 0L
    }

    fun tick(nowWallMs: Long, positionMs: Long, isPlaying: Boolean, isReady: Boolean) {
        if (!isReady || positionMs < minPositionMs) return
        if (isPlaying) {
            pausedSinceWallMs = 0L
            if (pendingSeekSettle) {
                pendingSeekSettle = false
                submit(nowWallMs, positionMs, "playing")
                return
            }
            if (lastSubmittedWallMs == 0L || nowWallMs - lastSubmittedWallMs >= periodicIntervalMs) {
                submit(nowWallMs, positionMs, "playing")
            }
        } else {
            if (pausedSinceWallMs == 0L) {
                pausedSinceWallMs = nowWallMs
            } else if (nowWallMs - pausedSinceWallMs >= pauseDebounceMs) {
                pausedSinceWallMs = Long.MAX_VALUE / 2
                submit(nowWallMs, positionMs, "paused")
            }
        }
    }

    fun reportTerminal(nowWallMs: Long, positionMs: Long, ended: Boolean) {
        val effectivePos = if (ended && durationMs > 0L) durationMs else positionMs
        if (effectivePos < minPositionMs) return
        submit(nowWallMs, effectivePos, if (ended) "ended" else "stopped")
    }

    private fun submit(nowWallMs: Long, positionMs: Long, state: String) {
        val sec = positionMs / 1000L
        if (sec == lastSubmittedSec && state != "ended") return
        lastSubmittedSec = sec
        lastSubmittedWallMs = nowWallMs
        scope.launch(Dispatchers.IO) {
            runCatching { onSubmit(itemId, positionMs, durationMs, state, trackingToken) }
        }
    }
}

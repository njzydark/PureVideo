package dev.njzy.purevideo.ui

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.offline.OfflineDownloadManager
import dev.njzy.purevideo.core.offline.OfflineTask
import dev.njzy.purevideo.core.plugin.*
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.SCENE_ID_PASSTHROUGH
import dev.njzy.purevideo.core.scene.director.InstalledDirectorRecord
import dev.njzy.purevideo.core.scene.director.SceneDirectorManager
import dev.njzy.purevideo.core.scene.external.InstalledSceneRecord
import dev.njzy.purevideo.core.scene.external.SceneCatalogItem
import dev.njzy.purevideo.core.scene.external.ScenePackageManager
import dev.njzy.purevideo.core.scene.normalizeSceneId
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.core.storage.Vault
import dev.njzy.purevideo.core.update.AppUpdateManager
import dev.njzy.purevideo.player.PrewarmedMvcRegistry
import dev.njzy.purevideo.player.resolveDisc
import kotlinx.coroutines.*

internal fun isPluginAuthRequiredError(message: String): Boolean {
    if (message.isBlank()) return false
    val lower = message.lowercase()
    return lower.contains("login_required") ||
        lower.contains("sign in") ||
        lower.contains("not a bot") ||
        message.contains("请登录") ||
        message.contains("扫码登录") ||
        message.contains("登录账号") ||
        message.contains("重新授权") ||
        message.contains("授权已失效") ||
        message.contains("令牌刷新失败")
}

internal fun formatPluginTaskException(e: Exception): String? {
    if (e !is QuickJsException) return null
    val raw = e.message?.trim().orEmpty()
    if (raw.isBlank()) return "插件执行失败，请稍后重试"
    val firstLine =
        raw.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("at ") }
            .orEmpty()
    val stripped =
        firstLine.removePrefix("Error:").removePrefix("TypeError:").trim()
    return redactSensitiveForPluginLog(stripped).take(160).ifBlank { "插件执行失败，请稍后重试" }
}

/** Pure JVM recent search history helpers (dedupes case-insensitively, preserves most-recent first). */
/** Pure JVM helper: guards Spatial window resize triggers against minor 1-3% aspect quantization drift. */
fun shouldUpdatePlayerVideoAspect(
    currentAspect: Float,
    nextAspect: Float,
    threshold: Float = 0.04f,
): Boolean {
    val quantNext = kotlin.math.round(nextAspect.coerceIn(0.45f, 3.2f) * 100f) / 100f
    return kotlin.math.abs(quantNext - currentAspect) >= threshold - 1e-4f
}

fun parseSearchHistoryPref(raw: String): List<String> =
    raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(10)

fun serializeSearchHistoryPref(items: List<String>): String =
    items.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(10).joinToString("\n")

fun addSearchHistoryTerm(existing: List<String>, term: String, maxItems: Int = 10): List<String> {
    val clean = term.trim()
    if (clean.isEmpty()) return existing
    return (listOf(clean) + existing.filterNot { it.equals(clean, ignoreCase = true) }).take(maxItems)
}

/**
 * Pure JVM monotonic request sequence gate for Browse frames:
 * - Every primary load / refresh / sort switch advances [primarySeq], invalidating all earlier
 *   in-flight primary loads, refreshes, and pagination (`loadMore`) responses.
 * - Prevents stale async responses from overwriting a newer refresh or sort order.
 */
class FrameRequestGate {
    private var primarySeq: Long = 0L

    val currentSeq: Long
        get() = primarySeq

    fun beginPrimaryRequest(): Long {
        primarySeq++
        return primarySeq
    }

    fun isPrimaryCurrent(seq: Long): Boolean = seq > 0L && seq == primarySeq

    fun beginLoadMore(): Long = primarySeq

    fun isLoadMoreCurrent(anchorSeq: Long): Boolean = anchorSeq == primarySeq
}

/**
 * Generates stable, position-independent slot keys for every [Entry] in a section.
 * Duplicate entries inside the same section receive an occurrence suffix (`#1`, `#2`, ...)
 * so Compose never crashes on duplicate keys and never reuses stale card state/artwork/click
 * closures after refresh or sort re-ordering.
 */
fun buildStableEntrySlotKeys(
    sectionIndex: Int,
    sectionName: String,
    entries: List<Entry>,
): List<String> {
    if (entries.isEmpty()) return emptyList()
    val seen = HashMap<String, Int>(entries.size)
    return entries.map { e ->
        val base = "$sectionIndex:$sectionName:${e.id}:${e.version}:${e.art}:${e.banner}"
        val occ = seen.getOrDefault(base, 0)
        seen[base] = occ + 1
        if (occ == 0) base else "$base#$occ"
    }
}

/** Deduplicates pagination results preserving first-seen order without temporary pair allocations. */
internal fun mergePageEntries(previous: List<Entry>, incoming: List<Entry>): List<Entry> {
    val seen = HashSet<String>(previous.size + incoming.size)
    return buildList(previous.size + incoming.size) {
        previous.filterTo(this) { seen.add(it.id) }
        incoming.filterTo(this) { seen.add(it.id) }
    }
}

/**
 * Safely merges paginated [incomingSections] onto [previousSections] across all sources
 * (Bilibili, Emby/Jellyfin, and dynamic JS plugins):
 * - Empty [incomingSections] (or all-empty entries) never wipe out existing results.
 * - Single-section feeds merge directly into the existing section.
 * - Multi-section pages (e.g., Search returning "相关频道" + "相关视频") match each section by
 *   its layout identity (`name`, `wide`, `grid`, `action`), deduplicating entries per section
 *   without ever cross-contaminating one section with another section's items.
 * - Existing sections omitted from a subsequent page remain intact in their original position.
 */
internal fun mergePaginatedSections(
    previousSections: List<Section>,
    incomingSections: List<Section>,
): List<Section> {
    if (previousSections.isEmpty()) return incomingSections
    if (incomingSections.isEmpty() || incomingSections.all { it.entries.isEmpty() }) {
        return previousSections
    }

    if (previousSections.size == 1 && incomingSections.size == 1) {
        val prev = previousSections[0]
        val inc = incomingSections[0]
        val sameLayout = prev.wide == inc.wide && prev.grid == inc.grid && prev.action == inc.action
        val compatibleName = prev.name == inc.name || prev.name.isBlank() || inc.name.isBlank()
        if (sameLayout && compatibleName) {
            val mergedEntries = mergePageEntries(prev.entries, inc.entries)
            return listOf(
                prev.copy(
                    name = prev.name.ifBlank { inc.name },
                    entries = mergedEntries,
                    total = maxOf(prev.total, inc.total, mergedEntries.size),
                )
            )
        }
    }

    data class SectionKey(
        val name: String,
        val wide: Boolean,
        val grid: Boolean,
        val action: String,
    )

    fun Section.sectionKey() = SectionKey(name = name, wide = wide, grid = grid, action = action)

    val merged = previousSections.toMutableList()
    val indexByKey = HashMap<SectionKey, Int>(previousSections.size)
    previousSections.forEachIndexed { idx, sec ->
        indexByKey.putIfAbsent(sec.sectionKey(), idx)
    }

    for (inc in incomingSections) {
        if (inc.entries.isEmpty()) continue
        val key = inc.sectionKey()
        val existingIdx = indexByKey[key]
        if (existingIdx != null) {
            val prev = merged[existingIdx]
            val mergedEntries = mergePageEntries(prev.entries, inc.entries)
            merged[existingIdx] =
                prev.copy(
                    entries = mergedEntries,
                    total = maxOf(prev.total, inc.total, mergedEntries.size),
                )
        } else {
            indexByKey[key] = merged.size
            merged.add(inc)
        }
    }
    return merged
}

/** Builds a stable row key for chunked grid rows from the row's per-entry slot keys. */
fun buildStableEntryRowKey(
    sectionIndex: Int,
    sectionName: String,
    rowSlotKeys: List<String>,
): String = "row:$sectionIndex:$sectionName:${rowSlotKeys.joinToString("|")}"

/** Pure JVM modal navigation stack transitions for deterministic unit testing. */
fun openRootModalStack(target: String): List<String> {
    val clean = target.trim()
    return if (clean.isEmpty()) emptyList() else listOf(clean)
}

/**
 * Pure JVM per-source dirty-Home tracker for Emby/Jellyfin library order & visibility edits.
 * Keeps Home refresh pending across sub-page navigation (`movies`, `detail`, etc.) and isolates
 * multiple media server sources until the user actually returns to that source's Home root.
 */
class DirtyEmbyHomeTracker {
    private val dirtySourceIds = LinkedHashSet<String>()

    fun markDirty(sourceId: String) {
        if (sourceId.isNotBlank()) dirtySourceIds.add(sourceId)
    }

    fun clear(sourceId: String) {
        dirtySourceIds.remove(sourceId)
    }

    fun isDirty(sourceId: String): Boolean = sourceId in dirtySourceIds

    fun consumeIfAtHome(
        sourceId: String,
        isMediaServer: Boolean,
        nodeId: String,
        isDetail: Boolean,
    ): Boolean {
        if (!isMediaServer || sourceId !in dirtySourceIds) return false
        if (nodeId != "home" || isDetail) return false
        dirtySourceIds.remove(sourceId)
        return true
    }
}

fun pushModalStack(current: List<String>, target: String): List<String> {
    val clean = target.trim()
    if (clean.isEmpty()) return current
    if (current.isEmpty()) return listOf(clean)
    if (current.last() == clean) return current
    return current + clean
}

fun popModalStack(current: List<String>): List<String> =
    if (current.size > 1) current.dropLast(1) else emptyList()

/**
 * Pure JVM policy deciding whether a failed page load should render cleanly inline inside the
 * page's own empty state instead of stacking a redundant blocking modal dialog over an empty screen.
 */
fun shouldUseInlineEmptyPageError(
    sourceKind: Kind,
    isDetail: Boolean,
    hasPageContent: Boolean,
): Boolean = (sourceKind == Kind.BILI || sourceKind == Kind.PLUGIN) && !isDetail && !hasPageContent

class Frame(val node: NavigationNode, val detail: Entry? = null) {
    var page by mutableStateOf(Page(emptyList()))
    var number = 1
    var cursor = ""
    var seasonId by mutableStateOf("")
    var filterId by mutableStateOf("")
    var loadingMore by mutableStateOf(false)
    var refreshing by mutableStateOf(false)
    var loadMoreError by mutableStateOf(false)
    var loadError by mutableStateOf("")
    var refreshSeq = 0
    var lastAutoLoadAtMs = 0L
    var consecutiveEmptyLoads = 0
    val requestGate = FrameRequestGate()
    var primaryJob: Job? = null
    var moreJob: Job? = null
    val scroll = LazyListState()
    val horizontal = mutableMapOf<Int, LazyListState>()
}

class Shelf(
    initialSource: SourceInstance,
    onCredentialsUpdated: ((String) -> Unit)? = null,
    initialEmbyViewsPref: EmbyLibraryDisplayPref = EmbyLibraryDisplayPref(),
    biliFactory: (() -> Bili)? = null,
    private val pluginManager: PluginManager? = null,
) {
    var source by mutableStateOf(initialSource)
    val frames =
        mutableStateListOf(
            Frame(
                NavigationNode(
                    "home",
                    when {
                        initialSource.kind == Kind.OFFLINE -> "离线缓存"
                        initialSource.caps.files -> "根目录"
                        initialSource.kind == Kind.BILI || initialSource.kind == Kind.PLUGIN -> "推荐"
                        else -> "首页"
                    },
                )
            )
        )
    var nodes by mutableStateOf(listOf<NavigationNode>())
    var rawViews by mutableStateOf(listOf<NavigationNode>())
    var embyViewsPref by mutableStateOf(initialEmbyViewsPref)
    var sort by mutableIntStateOf(0)
    val bili by lazy { biliFactory?.invoke() ?: Bili(source, onCredentialsUpdated) }
    val pluginClient by lazy { PluginSourceClient(source, requireNotNull(pluginManager)) }
}

class Library(val ctx: Context, val scope: CoroutineScope) {
    val vault = Vault(ctx)
    val offline = OfflineDownloadManager.get(ctx)
    val updateManager = AppUpdateManager.get(ctx)
    val plugins = PluginManager.get(ctx)
    val scenePackages = ScenePackageManager.get(ctx)
    val sceneDirectors = SceneDirectorManager.get(ctx)
    var installedPlugins by mutableStateOf(plugins.listInstalled())
        private set
    var catalogPlugins by mutableStateOf(plugins.listCatalog())
        private set
    var installedScenes by mutableStateOf(scenePackages.listInstalled())
        private set
    var catalogScenes by mutableStateOf(scenePackages.listCatalog())
        private set
    var installedDirectors by mutableStateOf(sceneDirectors.listInstalled())
        private set
    var sceneRegistryRevision by mutableLongStateOf(CinemaSceneRegistry.default.revision)
        private set
    var pluginManagerBanner by mutableStateOf("")
    var activePluginAuthSourceId by mutableStateOf("")

    init {
        CinemaSceneRegistry.default.addChangeListener {
            scope.launch(Dispatchers.Main) {
                sceneRegistryRevision = CinemaSceneRegistry.default.revision
            }
        }
    }
    val guest = SourceInstance(Kind.BILI, "B 站", id = "public")
    val offlineSource = SourceInstance(Kind.OFFLINE, "离线缓存", id = "offline")
    val sources =
        mutableStateListOf(guest, offlineSource).apply {
            addAll(
                vault.sources().filterNot { src ->
                    src.kind == Kind.OFFLINE ||
                        (src.kind == Kind.PLUGIN && plugins.getInstalled(src.pluginId.orEmpty()) == null)
                }
            )
        }
    private val managedSourcesById =
        java.util.concurrent.ConcurrentHashMap<String, SourceInstance>().apply {
            sources.forEach { put(it.id, it) }
        }
    private val managedBiliById = java.util.concurrent.ConcurrentHashMap<String, Bili>()

    /**
     * Returns the single managed [Bili] client bound to [source.id] with synchronous Vault
     * persistence, preventing detached `Bili(src)` instances from rotating & losing cookies.
     */
    fun biliFor(source: SourceInstance): Bili =
        managedBiliById.computeIfAbsent(source.id) {
            val current = managedSourcesById[source.id] ?: source
            Bili(current) { newSecret -> updateSourceSecret(source.id, newSecret) }
        }

    private fun createShelf(src: SourceInstance): Shelf =
        Shelf(
            initialSource = src,
            onCredentialsUpdated = { newSecret -> updateSourceSecret(src.id, newSecret) },
            initialEmbyViewsPref =
                if (src.isMediaServer) vault.readEmbyLibraryDisplayPref(src.id)
                else EmbyLibraryDisplayPref(),
            biliFactory = { biliFor(src) },
            pluginManager = plugins,
        )

    private val dirtyEmbyHomeTracker = DirtyEmbyHomeTracker()
    private var embyViewsFetchJob: Job? = null

    private val shelves = mutableMapOf<String, Shelf>()
    var shelf by mutableStateOf(createShelf(sources.find { it.id == vault.get("last") } ?: guest))
    var focusedOfflineTaskId by mutableStateOf("")
    var seasonDownloadSheetOpen by mutableStateOf(false)
    var requestNotificationPermission: (() -> Unit)? = null
    val s
        get() = shelf.source

    /** True when the active Browse source mounts a floating left spatial Augment rail. */
    val activeSourceHasLeftRail: Boolean
        get() =
            s.kind == Kind.BILI ||
                (frame.page.leftRailItems.isNotEmpty() && frame.page.profileHeader?.isLoggedIn != false)

    val frame
        get() = shelf.frames.last()

    var modalStack by mutableStateOf<List<String>>(emptyList())
        private set
    val sheet: String
        get() = modalStack.lastOrNull().orEmpty()
    val canPopModal: Boolean
        get() = modalStack.size > 1
    var settingsTab by mutableIntStateOf(0)
    var error by mutableStateOf("")
    var resize by mutableIntStateOf(0)
    var screenWidthDp by mutableIntStateOf(
        vault.get("screen").toIntOrNull()?.coerceIn(640, 2700) ?: 1600
    )
    var browseWidthDp by mutableIntStateOf(
        vault.get("browse_w").toIntOrNull()?.coerceIn(860, 2700)
            ?: vault.get("browse").toIntOrNull()?.coerceIn(860, 2700)
            ?: 1280
    )
    var browseHeightDp by mutableIntStateOf(
        vault.get("browse_h").toIntOrNull()?.coerceIn(520, 1800)
            ?: (browseWidthDp * 9 / 16).coerceIn(520, 1800)
    )
    val hasSavedBrowseSize: Boolean
        get() =
            vault.get("browse_w").toIntOrNull() != null ||
                vault.get("browse").toIntOrNull() != null
    var playerVideoAspect by mutableFloatStateOf(16f / 9f)
    var playerGlowMarginDp by mutableFloatStateOf(0f)
    var playerControlsVisible by mutableStateOf(true)
    var lastProgrammaticResizeAtMs = 0L
    var lastRequestedWindowW = 0
    var lastRequestedWindowH = 0
    var lastDriftRecoverySig = ""
    var busy by mutableStateOf(false)
    var navOverflowOpen by mutableStateOf(false)
    var activeHomeHero: Entry? = null
    var activeHomeHeroCount: Int = 0
    var stepHomeHeroCarousel: ((Int) -> Unit)? = null
    var fileViewMode by mutableStateOf(FileViewMode.fromPref(vault.get("file_view_mode")))
        private set
    var themeMusicMuted by mutableStateOf(vault.get("theme_music_muted") == "1")
        private set
    var searchHistory by mutableStateOf(parseSearchHistoryPref(vault.get("search_history")))
        private set
    var autoPauseOnDoff by mutableStateOf(vault.readGlobalCinemaPrefs()?.autoPauseOnDoff ?: true)
        private set
    var sceneDirectorEnabled by mutableStateOf(vault.readGlobalCinemaPrefs()?.sceneDirectorEnabled ?: true)
        private set
    var aiStereoFeatureEnabled by mutableStateOf(vault.readGlobalCinemaPrefs()?.aiStereoFeatureEnabled ?: false)
        private set
    var separateCinemaWindow by mutableStateOf(vault.readGlobalCinemaPrefs()?.separateCinemaWindow ?: true)
        private set
    var browseWindowPlacement by mutableStateOf(
        BrowsePlacementPreference.fromId(vault.readGlobalCinemaPrefs()?.browseWindowPlacement)
    )
        private set
    var gestureHudPosition by mutableStateOf(
        GestureHudPosition.fromPref(
            vault.readGlobalCinemaPrefs()?.gestureHudPosition
                ?: GestureHudPosition.BELOW_SCREEN.prefValue
        )
    )
        private set
    var gestureDoubleTapPlayPause by mutableStateOf(
        vault.readGlobalCinemaPrefs()?.gestureDoubleTapPlayPause ?: true
    )
        private set
    var gestureLongPressSpeed by mutableFloatStateOf(
        sanitizeGestureLongPressSpeed(
            vault.readGlobalCinemaPrefs()?.gestureLongPressSpeed ?: DEFAULT_GESTURE_LONG_PRESS_SPEED
        )
    )
        private set
    var gestureHorizontalScrub by mutableStateOf(
        vault.readGlobalCinemaPrefs()?.gestureHorizontalScrub ?: true
    )
        private set
    var gestureLongPressDelayMs by mutableIntStateOf(
        sanitizeGestureLongPressDelayMs(
            vault.readGlobalCinemaPrefs()?.gestureLongPressDelayMs
                ?: DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
        )
    )
        private set
    var gestureScrubMode by mutableStateOf(
        GestureScrubMode.fromPref(
            vault.readGlobalCinemaPrefs()?.gestureScrubMode
                ?: GestureScrubMode.ADAPTIVE.prefValue
        )
    )
        private set
    var gestureScrubSensitivity by mutableFloatStateOf(
        sanitizeGestureScrubSensitivity(
            vault.readGlobalCinemaPrefs()?.gestureScrubSensitivity
                ?: DEFAULT_GESTURE_SCRUB_SENSITIVITY
        )
    )
        private set
    var gestureDoubleTapWindow by mutableStateOf(
        GestureDoubleTapWindow.fromPref(
            vault.readGlobalCinemaPrefs()?.gestureDoubleTapWindowMs
                ?: GestureDoubleTapWindow.STANDARD.windowMs
        )
    )
        private set
    var gestureSpeedBreakoutMode by mutableStateOf(
        GestureSpeedBreakoutMode.fromPref(
            vault.readGlobalCinemaPrefs()?.gestureSpeedBreakoutMode
                ?: GestureSpeedBreakoutMode.STANDARD.prefValue
        )
    )
        private set
    var gesturePersistentPauseHud by mutableStateOf(
        vault.readGlobalCinemaPrefs()?.gesturePersistentPauseHud ?: true
    )
        private set
    /**
     * Latched per playback session so toggling `独立影院窗口` in Settings while a video is already
     * playing in `PureVideoCinema` never spawns a second concurrent inline `Cinema()` inside Browse.
     */
    var activePlaybackUsesSeparateWindow by mutableStateOf(separateCinemaWindow)
        private set

    // Spatial Cinema Sleeves Onboarding & Source Portal state (dynamically includes installed JS plugins + manager)
    val portalItems: List<SourcePortalItem>
        get() {
            val extra =
                buildList {
                    installedPlugins.forEach { rec ->
                        val m = rec.manifest
                        add(
                            SourcePortalItem(
                                id = "plugin:${m.id}",
                                kind = Kind.PLUGIN,
                                title = m.name,
                                subtitle = m.description.ifBlank { "JS 插件 · v${m.version}" },
                                accentTint = m.accentColorLong(),
                                ctaLabel = "打开来源",
                                isPlugin = true,
                                action = PortalEntryAction.PLUGIN_CUSTOM,
                                coverBadge = "JS 插件",
                                iconKey = m.icon,
                            )
                        )
                    }
                    add(
                        SourcePortalItem(
                            id = "plugin:manager",
                            kind = Kind.PLUGIN,
                            title = "JS 插件扩展",
                            subtitle = "动态安装 · 热更新片源",
                            accentTint = 0xFF38BDF8L,
                            ctaLabel = "管理插件",
                            isPlugin = true,
                            action = PortalEntryAction.OPEN_SHEET,
                            sheetName = "插件管理",
                            coverBadge = "PLUGIN",
                            iconKey = "plugin",
                        )
                    )
                }
            return buildSourcePortalItems(extra)
        }
    var onboardingPortalMode by mutableStateOf<OnboardingPortalMode?>(null)
        private set
    var portalPhase by mutableStateOf(PortalTransitionPhase.INACTIVE)
        private set
    var portalFocusedIndex by mutableIntStateOf(
        resolveDefaultPortalFocusIndex(portalItems, vault.portalLastFocusId())
    )
        private set
    private var portalTransitionJob: Job? = null

    val isPortalActive: Boolean
        get() = portalPhase != PortalTransitionPhase.INACTIVE

    val isPortalStageTransparent: Boolean
        get() = isPortalStageTransparent(portalPhase)

    init {
        CinemaWindowHub.syncBrowsePlacement(browseWindowPlacement)
        if (shouldAutoOpenOnboardingPortal(vault.sources(), vault.isOnboardingDismissed())) {
            onboardingPortalMode = OnboardingPortalMode.FIRST_LAUNCH
            portalPhase = PortalTransitionPhase.PORTAL_ACTIVE
            portalFocusedIndex = resolveDefaultPortalFocusIndex(portalItems, vault.portalLastFocusId())
        }
    }

    fun setPortalFocusIndex(index: Int) {
        val clamped = index.coerceIn(0, (portalItems.size - 1).coerceAtLeast(0))
        portalFocusedIndex = clamped
        portalItems.getOrNull(clamped)?.let { vault.setPortalLastFocusId(it.id) }
    }

    fun openAddSourcePortal() {
        if (
            portalPhase == PortalTransitionPhase.PORTAL_ACTIVE ||
                portalPhase == PortalTransitionPhase.ENTERING_FROM_LIB
        ) {
            return
        }
        cancel()
        portalTransitionJob?.cancel()
        onboardingPortalMode = OnboardingPortalMode.ADD_SOURCE
        portalFocusedIndex = resolveDefaultPortalFocusIndex(portalItems, vault.portalLastFocusId())
        portalPhase = PortalTransitionPhase.ENTERING_FROM_LIB
        portalTransitionJob =
            scope.launch {
                delay(PORTAL_LIBRARY_FADE_OUT_MS)
                portalPhase = PortalTransitionPhase.PORTAL_ACTIVE
            }
    }

    fun dismissFirstLaunchOnboarding() {
        if (
            portalPhase != PortalTransitionPhase.PORTAL_ACTIVE &&
                portalPhase != PortalTransitionPhase.ENTERING_FROM_LIB
        ) {
            return
        }
        vault.setOnboardingDismissed(true)
        PureVideoAppStore.consumeInitialLoad()
        if (s.kind != Kind.OFFLINE && frame.page.sections.isEmpty() && !busy) {
            load()
        }
        beginPortalExitToLibrary()
    }

    fun exitAddSourcePortal() {
        if (
            portalPhase != PortalTransitionPhase.PORTAL_ACTIVE &&
                portalPhase != PortalTransitionPhase.ENTERING_FROM_LIB
        ) {
            return
        }
        beginPortalExitToLibrary()
    }

    private fun beginPortalExitToLibrary() {
        if (
            portalPhase == PortalTransitionPhase.INACTIVE ||
                portalPhase == PortalTransitionPhase.EXITING_TO_LIB
        ) {
            return
        }
        portalTransitionJob?.cancel()
        portalPhase = PortalTransitionPhase.EXITING_TO_LIB
        portalTransitionJob =
            scope.launch {
                delay(PORTAL_EXIT_CONTRACT_MS)
                portalPhase = PortalTransitionPhase.INACTIVE
                onboardingPortalMode = null
            }
    }

    private fun clearPortalImmediately() {
        portalTransitionJob?.cancel()
        portalTransitionJob = null
        portalPhase = PortalTransitionPhase.INACTIVE
        onboardingPortalMode = null
    }

    /**
     * Cross-screen Bilibili interaction cache (`"$sourceId:$bvid"` -> [EntryInteractionState])
     * keeping Detail Page and Player Comment Wing 100% synchronized in both directions.
     */
    val biliInteractionCache = mutableStateMapOf<String, EntryInteractionState>()

    /**
     * Session-scoped playlist sort direction (`scopeKey -> reversed`) preserved across episode/part
     * transitions within the same Bilibili video/collection/season or Emby/Jellyfin season.
     */
    val playlistReversedByScope = mutableStateMapOf<String, Boolean>()

    fun isPlaylistReversed(scopeKey: String): Boolean {
        if (scopeKey.isBlank()) return false
        return playlistReversedByScope[scopeKey] == true
    }

    fun togglePlaylistReversed(scopeKey: String): Boolean {
        if (scopeKey.isBlank()) return false
        val next = !(playlistReversedByScope[scopeKey] == true)
        playlistReversedByScope[scopeKey] = next
        return next
    }

    fun cachedBiliInteraction(sourceId: String, bvid: String): EntryInteractionState? {
        if (sourceId.isBlank() || !bvid.startsWith("BV")) return null
        return biliInteractionCache["$sourceId:$bvid"]
    }

    fun updateCachedBiliInteraction(
        sourceId: String,
        bvid: String,
        state: EntryInteractionState,
    ) {
        if (sourceId.isBlank() || !bvid.startsWith("BV")) return
        val key = "$sourceId:$bvid"
        val prev = biliInteractionCache[key]
        biliInteractionCache[key] =
            if (prev == null) state
            else
                state.copy(
                    likeCount = if (state.likeCount > 0L) state.likeCount else prev.likeCount,
                    coinCount = if (state.coinCount > 0L) state.coinCount else prev.coinCount,
                    favCount = if (state.favCount > 0L) state.favCount else prev.favCount,
                )
    }

    fun updateAutoPauseOnDoff(enabled: Boolean) {
        if (autoPauseOnDoff == enabled) return
        autoPauseOnDoff = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(autoPauseOnDoff = enabled))
    }

    fun updateSceneDirectorEnabled(enabled: Boolean) {
        if (sceneDirectorEnabled == enabled) return
        sceneDirectorEnabled = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(sceneDirectorEnabled = enabled))
    }

    fun updateAiStereoFeatureEnabled(enabled: Boolean) {
        if (aiStereoFeatureEnabled == enabled) return
        aiStereoFeatureEnabled = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(aiStereoFeatureEnabled = enabled))
    }

    fun updateSeparateCinemaWindow(enabled: Boolean) {
        if (separateCinemaWindow == enabled) return
        separateCinemaWindow = enabled
        if (target == null) {
            activePlaybackUsesSeparateWindow = enabled
        }
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(separateCinemaWindow = enabled))
    }

    fun updateBrowseWindowPlacement(placement: BrowsePlacementPreference) {
        val normalized = BrowsePlacementPreference.fromId(placement.id)
        if (browseWindowPlacement == normalized && CinemaWindowHub.browsePlacement == normalized) return
        browseWindowPlacement = normalized
        CinemaWindowHub.syncBrowsePlacement(normalized)
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(browseWindowPlacement = normalized.id))
    }

    fun updateGestureHudPosition(position: GestureHudPosition) {
        if (gestureHudPosition == position) return
        gestureHudPosition = position
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureHudPosition = position.prefValue))
    }

    fun updateGestureDoubleTapPlayPause(enabled: Boolean) {
        if (gestureDoubleTapPlayPause == enabled) return
        gestureDoubleTapPlayPause = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureDoubleTapPlayPause = enabled))
    }

    fun updateGestureLongPressSpeed(speed: Float) {
        val normalized = sanitizeGestureLongPressSpeed(speed)
        if (kotlin.math.abs(gestureLongPressSpeed - normalized) < 0.01f) return
        gestureLongPressSpeed = normalized
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureLongPressSpeed = normalized))
    }

    fun updateGestureHorizontalScrub(enabled: Boolean) {
        if (gestureHorizontalScrub == enabled) return
        gestureHorizontalScrub = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureHorizontalScrub = enabled))
    }

    fun updateGestureLongPressDelayMs(delayMs: Int) {
        val normalized = sanitizeGestureLongPressDelayMs(delayMs)
        if (gestureLongPressDelayMs == normalized) return
        gestureLongPressDelayMs = normalized
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureLongPressDelayMs = normalized))
    }

    fun updateGestureScrubMode(mode: GestureScrubMode) {
        if (gestureScrubMode == mode) return
        gestureScrubMode = mode
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureScrubMode = mode.prefValue))
    }

    fun updateGestureScrubSensitivity(sensitivity: Float) {
        val normalized = sanitizeGestureScrubSensitivity(sensitivity)
        if (kotlin.math.abs(gestureScrubSensitivity - normalized) < 0.01f) return
        gestureScrubSensitivity = normalized
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureScrubSensitivity = normalized))
    }

    fun updateGestureDoubleTapWindow(window: GestureDoubleTapWindow) {
        if (gestureDoubleTapWindow == window) return
        gestureDoubleTapWindow = window
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureDoubleTapWindowMs = window.windowMs))
    }

    fun updateGestureSpeedBreakoutMode(mode: GestureSpeedBreakoutMode) {
        if (gestureSpeedBreakoutMode == mode) return
        gestureSpeedBreakoutMode = mode
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gestureSpeedBreakoutMode = mode.prefValue))
    }

    fun updateGesturePersistentPauseHud(enabled: Boolean) {
        if (gesturePersistentPauseHud == enabled) return
        gesturePersistentPauseHud = enabled
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(existing.copy(gesturePersistentPauseHud = enabled))
    }

    fun resetGestureFeelDefaults() {
        val hasCustom =
            hasCustomGestureFeel(
                longPressDelayMs = gestureLongPressDelayMs,
                scrubMode = gestureScrubMode,
                scrubSensitivity = gestureScrubSensitivity,
                doubleTapWindow = gestureDoubleTapWindow,
                speedBreakoutMode = gestureSpeedBreakoutMode,
                persistentPauseHud = gesturePersistentPauseHud,
            )
        if (!hasCustom) return
        gestureLongPressDelayMs = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS
        gestureScrubMode = GestureScrubMode.ADAPTIVE
        gestureScrubSensitivity = DEFAULT_GESTURE_SCRUB_SENSITIVITY
        gestureDoubleTapWindow = GestureDoubleTapWindow.STANDARD
        gestureSpeedBreakoutMode = GestureSpeedBreakoutMode.STANDARD
        gesturePersistentPauseHud = true
        val existing = vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        vault.writeGlobalCinemaPrefs(
            existing.copy(
                gestureLongPressDelayMs = DEFAULT_GESTURE_LONG_PRESS_DELAY_MS,
                gestureScrubMode = GestureScrubMode.ADAPTIVE.prefValue,
                gestureScrubSensitivity = DEFAULT_GESTURE_SCRUB_SENSITIVITY,
                gestureDoubleTapWindowMs = GestureDoubleTapWindow.STANDARD.windowMs,
                gestureSpeedBreakoutMode = GestureSpeedBreakoutMode.STANDARD.prefValue,
                gesturePersistentPauseHud = true,
            )
        )
    }

    fun selectFileViewMode(mode: FileViewMode) {
        if (fileViewMode == mode) return
        fileViewMode = mode
        vault.set("file_view_mode", mode.prefValue)
    }

    fun toggleThemeMusicMute() {
        themeMusicMuted = !themeMusicMuted
        vault.set("theme_music_muted", if (themeMusicMuted) "1" else "0")
    }

    fun recordSearchQuery(term: String) {
        val next = addSearchHistoryTerm(searchHistory, term)
        searchHistory = next
        vault.set("search_history", serializeSearchHistoryPref(next))
    }

    fun clearSearchHistory() {
        searchHistory = emptyList()
        vault.set("search_history", "")
    }

    fun setScreenWidthPreset(widthDp: Int) {
        val clamped = widthDp.coerceIn(640, 2700)
        screenWidthDp = clamped
        lastDriftRecoverySig = ""
        vault.set("screen", "$clamped")
        resize++
    }

    fun setBrowseWindowPreset(widthDp: Int) {
        val clampedW = widthDp.coerceIn(860, 2700)
        val clampedH = (clampedW * 9 / 16).coerceIn(520, 1800)
        browseWidthDp = clampedW
        browseHeightDp = clampedH
        vault.set("browse", "$clampedW")
        vault.set("browse_w", "$clampedW")
        vault.set("browse_h", "$clampedH")
        resize++
    }

    fun noteUserDraggedBrowseWindow(actualWidthDp: Int, actualHeightDp: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastProgrammaticResizeAtMs < 1500L) return
        if (kotlin.math.abs(actualWidthDp - lastRequestedWindowW) <= 20 &&
            kotlin.math.abs(actualHeightDp - lastRequestedWindowH) <= 20
        ) {
            return
        }
        val clampedW = actualWidthDp.coerceIn(860, 2700)
        val clampedH = actualHeightDp.coerceIn(520, 1800)
        if (kotlin.math.abs(clampedW - browseWidthDp) >= 20 ||
            kotlin.math.abs(clampedH - browseHeightDp) >= 20
        ) {
            browseWidthDp = clampedW
            browseHeightDp = clampedH
            vault.set("browse", "$clampedW")
            vault.set("browse_w", "$clampedW")
            vault.set("browse_h", "$clampedH")
            lastRequestedWindowW = actualWidthDp
            lastRequestedWindowH = actualHeightDp
        }
    }

    fun updateActiveVideoGeometry(aspect: Float, glowMarginDp: Float) {
        val quantAspect = kotlin.math.round(aspect.coerceIn(0.45f, 3.2f) * 100f) / 100f
        val quantGlow = ((glowMarginDp.coerceIn(0f, 120f) / 8f).toInt() * 8f)
        if (shouldUpdatePlayerVideoAspect(playerVideoAspect, quantAspect)) {
            playerVideoAspect = quantAspect
            lastDriftRecoverySig = ""
        }
        if (kotlin.math.abs(quantGlow - playerGlowMarginDp) >= 8f) {
            playerGlowMarginDp = quantGlow
            lastDriftRecoverySig = ""
        }
    }

    fun recoverDetachedPlayerWindowIfNeeded(
        actualWidthDp: Int,
        actualHeightDp: Int,
        fittedWidthDp: Float,
        fittedHeightDp: Float,
        videoAspect: Float,
    ) {
        val target =
            computeTargetPlayerWindowSize(
                preferredWidthDp = screenWidthDp,
                videoAspect = videoAspect,
                glowMarginDp = playerGlowMarginDp,
            )
        val drift =
            evaluatePlayerWindowAspectDrift(
                actualWidthDp = actualWidthDp,
                actualHeightDp = actualHeightDp,
                fittedWidthDp = fittedWidthDp,
                fittedHeightDp = fittedHeightDp,
                targetWidthDp = target.widthDp,
                targetHeightDp = target.heightDp,
                glowMarginDp = playerGlowMarginDp,
                previousRecoverySig = lastDriftRecoverySig,
            )
        if (!drift.drifted) {
            lastDriftRecoverySig = ""
            return
        }
        if (drift.shouldRecover) {
            lastDriftRecoverySig = drift.signature
            android.util.Log.i(
                "PureVideoWindow",
                "Post-resize drift recovery: actual=${actualWidthDp}x${actualHeightDp}dp " +
                    "fitted=${fittedWidthDp.toInt()}x${fittedHeightDp.toInt()}dp " +
                    "target=${target.widthDp}x${target.heightDp}dp " +
                    "(excess=${drift.excessWidthDp}x${drift.excessHeightDp}dp) -> resize++",
            )
            resize++
        }
    }

    fun noteUserDraggedWindow(
        actualWidthDp: Int,
        actualHeightDp: Int,
        fittedWidthDp: Float,
        fittedHeightDp: Float,
        videoAspect: Float,
    ) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastProgrammaticResizeAtMs < 1100L) return
        val res =
            evaluateDraggedPlayerWindow(
                actualWidthDp = actualWidthDp,
                actualHeightDp = actualHeightDp,
                fittedWidthDp = fittedWidthDp,
                fittedHeightDp = fittedHeightDp,
                videoAspect = videoAspect,
                currentPreferredWidthDp = screenWidthDp,
                glowMarginDp = playerGlowMarginDp,
            )
        if (res.preferredChanged) {
            screenWidthDp = res.newPreferredWidthDp
            lastDriftRecoverySig = ""
            vault.set("screen", "${res.newPreferredWidthDp}")
        }
        if (res.needsAspectSnap) {
            val ideal =
                computeTargetPlayerWindowSize(
                    preferredWidthDp = res.newPreferredWidthDp,
                    videoAspect = videoAspect,
                    glowMarginDp = playerGlowMarginDp,
                )
            val snapSig = "drag:${actualWidthDp}x${actualHeightDp}->${ideal.widthDp}x${ideal.heightDp}"
            if (snapSig != lastDriftRecoverySig) {
                lastDriftRecoverySig = snapSig
                android.util.Log.i(
                    "PureVideoWindow",
                    "User drag aspect snap: actual=${actualWidthDp}x${actualHeightDp}dp " +
                        "fitted=${fittedWidthDp.toInt()}x${fittedHeightDp.toInt()}dp " +
                        "ideal=${ideal.widthDp}x${ideal.heightDp}dp -> resize++",
                )
                // Snap WindowContainer snugly onto the fitted video edges so controls & PICO bottom icon never drift away
                resize++
            }
        } else {
            lastDriftRecoverySig = ""
            if (res.preferredChanged) {
                lastRequestedWindowW = actualWidthDp
                lastRequestedWindowH = actualHeightDp
            }
        }
    }
    var target by mutableStateOf<PlaybackTarget?>(null)
    var pending by mutableStateOf<PlaybackTarget?>(null)
    var start: Long? = null
    var pendingPlaySpeed: Float? = null
    private var job: Job? = null
    private val generation = Generation()
    var retry: (() -> Unit)? = null

    fun cancel() {
        val leavingViewManager = "媒体库管理" in modalStack
        val stalePrewarm = pending?.prewarmToken.orEmpty()
        job?.cancel()
        generation.next()
        shelf.frames.lastOrNull()?.let { f ->
            f.primaryJob?.cancel()
            f.primaryJob = null
            f.moreJob?.cancel()
            f.moreJob = null
            f.refreshing = false
            f.loadingMore = false
        }
        busy = false
        navOverflowOpen = false
        seasonDownloadSheetOpen = false
        error = ""
        modalStack = emptyList()
        retry = null
        pending = null
        pendingPlaySpeed = null
        if (stalePrewarm.isNotBlank()) {
            PrewarmedMvcRegistry.release(stalePrewarm)
        }
        if (leavingViewManager) {
            flushPendingEmbyHomeRefresh()
        }
    }

    fun openOfflineDownloads(taskId: String = "") {
        clearPortalImmediately()
        cancel()
        if (target != null) {
            target = null
        }
        playerControlsVisible = true
        playerVideoAspect = 16f / 9f
        playerGlowMarginDp = 0f
        lastDriftRecoverySig = ""
        focusedOfflineTaskId = taskId
        choose(offlineSource)
    }

    fun enqueueEmbyDownload(
        entry: Entry,
        seriesName: String = "",
        seasonId: String = "",
        seasonName: String = "",
    ) {
        requestNotificationPermission?.invoke()
        val res =
            offline.enqueueFromEmby(
                source = s,
                entry = entry,
                seriesName = seriesName,
                seasonId = seasonId,
                seasonName = seasonName,
            )
        if (!res.ok && res.message.isNotBlank()) {
            error = res.message
        }
    }

    fun enqueueFileDownload(entry: Entry) {
        requestNotificationPermission?.invoke()
        val res = offline.enqueueFromFileSource(s, entry)
        if (!res.ok && res.message.isNotBlank()) {
            error = res.message
        }
    }

    fun playOfflineTask(task: OfflineTask) {
        task({
            val localTarget = offline.buildOfflinePlaybackTarget(offlineSource, task)
            resolveDisc(ctx, localTarget)
        }) { resolved ->
            historyParent = null
            ready(resolved)
        }
    }

    fun modal(name: String) {
        cancel()
        modalStack = openRootModalStack(name)
    }

    fun pushModal(target: String) {
        val next = pushModalStack(modalStack, target)
        if (next == modalStack) return
        job?.cancel()
        generation.next()
        busy = false
        error = ""
        retry = null
        modalStack = next
    }

    fun popModal() {
        val leavingViewManager = sheet == "媒体库管理"
        if (!canPopModal) {
            cancel()
            return
        }
        job?.cancel()
        generation.next()
        busy = false
        error = ""
        retry = null
        modalStack = popModalStack(modalStack)
        if (leavingViewManager) {
            flushPendingEmbyHomeRefresh()
        }
    }

    fun ensureEmbyRawViewsLoaded(
        onState: (loading: Boolean, error: String) -> Unit,
    ) {
        val sh = shelf
        val src = sh.source
        if (!src.isMediaServer) {
            onState(false, "")
            return
        }
        if (sh.rawViews.isNotEmpty()) {
            onState(false, "")
            return
        }
        embyViewsFetchJob?.cancel()
        onState(true, "")
        embyViewsFetchJob =
            scope.launch {
                try {
                    val fetched = withContext(Dispatchers.IO) { Emby(src).views() }
                    if (shelf === sh) {
                        sh.rawViews = fetched
                        sh.nodes = applyEmbyViewPreferences(fetched, sh.embyViewsPref)
                        onState(false, "")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (shelf === sh) {
                        onState(false, formatTaskError(e))
                    }
                }
            }
    }

    fun updateEmbyLibraryDisplayPref(nextRaw: EmbyLibraryDisplayPref) {
        val sh = shelf
        val src = sh.source
        if (!src.isMediaServer) return
        val next = sanitizeEmbyLibraryDisplayPref(nextRaw)
        if (sh.embyViewsPref == next) return
        sh.embyViewsPref = next
        vault.writeEmbyLibraryDisplayPref(src.id, next)
        if (sh.rawViews.isNotEmpty()) {
            sh.nodes = applyEmbyViewPreferences(sh.rawViews, next)
        }
        dirtyEmbyHomeTracker.markDirty(src.id)
        // If user just hid the library they are currently viewing, pivot cleanly back to Home
        val currentId = sh.frames.lastOrNull()?.node?.id.orEmpty()
        if (currentId.isNotBlank() && currentId != "home" && currentId != "fav" && currentId in next.hiddenIds) {
            sh.frames.clear()
            sh.frames.add(Frame(NavigationNode("home", "首页")))
        }
    }

    fun flushPendingEmbyHomeRefresh() {
        val sh = shelf
        val f = sh.frames.lastOrNull() ?: return
        if (
            dirtyEmbyHomeTracker.consumeIfAtHome(
                sourceId = sh.source.id,
                isMediaServer = sh.source.isMediaServer,
                nodeId = f.node.id,
                isDetail = f.detail != null,
            )
        ) {
            if (f.page.sections.isEmpty()) load() else refresh()
        }
    }

    fun dismissOrPopModal() {
        if (canPopModal) popModal() else cancel()
    }

    private fun formatTaskError(e: Exception): String =
        (e as? Failure)?.label
            ?: formatPluginTaskException(e)
            ?: when (e) {
                is SecurityException -> "目录授权失效，请重新选择"
                is java.net.UnknownHostException -> "无法解析地址，请检查网络"
                else -> "读取失败，请检查地址、权限和网络"
            }

    fun <T> task(
        work: () -> T,
        onError: ((String) -> Boolean)? = null,
        done: (T) -> Unit,
    ) {
        job?.cancel()
        val n = generation.next()
        busy = true
        error = ""
        retry = { task(work, onError, done) }
        job =
            scope.launch {
                try {
                    val value = withContext(Dispatchers.IO) { work() }
                    if (generation.valid(n)) {
                        busy = false
                        retry = null
                        done(value)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (generation.valid(n)) {
                        busy = false
                        val message = formatTaskError(e)
                        if (onError?.invoke(message) == true) {
                            error = ""
                            retry = null
                        } else {
                            error = message
                        }
                    }
                }
            }
    }

    fun choose(source: SourceInstance) {
        cancel()
        shelves[s.id] = shelf
        shelf = shelves.getOrPut(source.id) { createShelf(source) }
        vault.set("last", s.id)
        if (source.kind != Kind.OFFLINE && frame.page.sections.isEmpty()) {
            load()
        } else {
            flushPendingEmbyHomeRefresh()
        }
    }

    /**
     * Switches Browse safely to [source] without interrupting active Cinema playback (`target`),
     * then visits [node] (e.g. opening a Bilibili UP主 space from Cinema's left wing even when
     * the independent Browse window was switched to another source).
     */
    fun visitInSource(source: SourceInstance, node: NavigationNode) {
        if (s.id != source.id) {
            val targetSource = sources.firstOrNull { it.id == source.id } ?: source
            cancel()
            shelves[s.id] = shelf
            shelf = shelves.getOrPut(targetSource.id) { createShelf(targetSource) }
            vault.set("last", s.id)
        }
        visit(node)
    }

    /**
     * Protocol-agnostic credential persistence callback (invoked by background token/cookie auto-refresh):
     * Atomically writes updated credentials back to Vault without creating duplicate sources or disrupting browse.
     */
    fun updateSourceSecret(sourceId: String, newSecret: String) {
        if (sourceId.isBlank() || newSecret.isBlank()) return
        val existing = managedSourcesById[sourceId] ?: return
        if (existing.secret == newSecret) return
        val updated =
            SourceInstance(
                kind = existing.kind,
                name = existing.name,
                root = existing.root,
                user = existing.user,
                secret = newSecret,
                accountScope = existing.accountScope,
                id = existing.id,
            )
        managedSourcesById[sourceId] = updated
        // Synchronously persist encrypted credentials to disk BEFORE caller confirms/revokes old session!
        vault.save(updated, commitSync = true)
        scope.launch(Dispatchers.Main) {
            val latest = managedSourcesById[sourceId] ?: updated
            val idx = sources.indexOfFirst { it.id == sourceId }
            if (idx >= 0 && sources[idx].secret != latest.secret) {
                sources[idx] = latest
            }
            if (shelf.source.id == sourceId && shelf.source.secret != latest.secret) {
                shelf.source = latest
            }
            shelves[sourceId]?.let { cachedShelf ->
                if (cachedShelf.source.secret != latest.secret) {
                    cachedShelf.source = latest
                }
            }
        }
    }

    fun add(source: SourceInstance) {
        vault.setOnboardingDismissed(true)
        PureVideoAppStore.consumeInitialLoad()
        val shouldExitPortal = isPortalActive
        // In-place credential refresh when re-scanning an existing logged-in account (prevents duplicate sources)
        val existingIdx =
            if (
                source.kind == Kind.BILI &&
                    source.accountScope.isNotBlank() &&
                    source.accountScope != "guest"
            ) {
                sources.indexOfFirst {
                    it.kind == Kind.BILI &&
                        it.id != guest.id &&
                        it.accountScope == source.accountScope
                }
            } else -1

        if (existingIdx >= 0) {
            val existing = sources[existingIdx]
            val updated =
                SourceInstance(
                    kind = existing.kind,
                    name = source.name.ifBlank { existing.name },
                    root = existing.root,
                    user = source.user.ifBlank { existing.user },
                    secret = source.secret,
                    accountScope = existing.accountScope,
                    id = existing.id,
                )
            vault.save(updated, commitSync = true)
            managedSourcesById[updated.id] = updated
            managedBiliById.remove(updated.id)
            sources[existingIdx] = updated
            val freshShelf = createShelf(updated)
            shelves[updated.id] = freshShelf
            cancel()
            shelf = freshShelf
            vault.set("last", updated.id)
            load()
            if (shouldExitPortal) beginPortalExitToLibrary()
            return
        }

        vault.save(source, commitSync = true)
        managedSourcesById[source.id] = source
        managedBiliById.remove(source.id)
        sources.add(source)
        choose(source)
        if (shouldExitPortal) beginPortalExitToLibrary()
    }

    /** Updates an existing source in-place while preserving its `id` (`DeviceId`) and local history. */
    fun updateSource(updated: SourceInstance) {
        val idx = sources.indexOfFirst { it.id == updated.id }
        vault.save(updated, commitSync = true)
        managedSourcesById[updated.id] = updated
        managedBiliById.remove(updated.id)
        if (idx >= 0) {
            sources[idx] = updated
        } else {
            sources.add(updated)
        }
        val freshShelf = createShelf(updated)
        shelves[updated.id] = freshShelf
        dirtyEmbyHomeTracker.clear(updated.id)
        cancel()
        shelf = freshShelf
        vault.set("last", updated.id)
        load()
    }

    fun playHistory(h: History) {
        val src = s
        if (src.caps.files) {
            val path = h.parent
            task({
                val rows =
                    when (src.kind) {
                        Kind.LOCAL -> local(ctx, src, path)
                        Kind.SMB -> smbListDir(src, path)
                        else -> dav(src, path)
                    }
                files(rows, 0).sections.first().entries.firstOrNull {
                    it.id == h.id && it.version == h.version
                } ?: throw Failure("文件已移动或版本已更换，请重新选择")
            }) {
                play(it, parent = path, preferred = h.title)
            }
        } else if (src.isMediaServer) {
            task({ Emby(src).detail(Entry(h.id, h.name)) }) { page ->
                val entries = page.sections.firstOrNull()?.entries.orEmpty()
                val found =
                    entries.find { it.id == h.id && (h.version.isBlank() || it.version == h.version) }
                        ?: entries.find { it.id == h.id }
                        ?: entries.find { h.version.isNotBlank() && it.version == h.version }
                        ?: page.hero?.takeIf {
                            it.itemType != "Series" &&
                                it.itemType != "BoxSet" &&
                                (it.version == h.version || h.version.isBlank())
                        }
                        ?: page.hero
                if (found != null) play(found.copy(name = h.name), preferred = h.title)
                else error = "版本已更换，请重新选择"
            }
        } else play(Entry(h.id, h.name, version = h.version, aid = h.aid))
    }

    fun reloadPluginLists() {
        installedPlugins = plugins.listInstalled()
        catalogPlugins = plugins.listCatalog()
        reloadSceneAndDirectorLists()
    }

    fun reloadSceneAndDirectorLists() {
        installedScenes = scenePackages.listInstalled()
        catalogScenes = scenePackages.listCatalog()
        installedDirectors = sceneDirectors.listInstalled()
        sceneRegistryRevision = CinemaSceneRegistry.default.revision
    }

    fun importSceneFromUrl(url: String): InstalledSceneRecord {
        val rec = scenePackages.importFromUrl(url)
        scope.launch(Dispatchers.Main) { reloadSceneAndDirectorLists() }
        return rec
    }

    fun importSceneFromZipBytes(bytes: ByteArray, sourceUrl: String = ""): InstalledSceneRecord {
        val rec = scenePackages.importFromZipBytes(bytes, installSource = "local", sourceUrl = sourceUrl)
        scope.launch(Dispatchers.Main) {
            reloadSceneAndDirectorLists()
            pluginManagerBanner = "已导入 3D 影厅：${rec.manifest.name} v${rec.manifest.version}（${rec.triangleCount} 面）"
        }
        return rec
    }

    fun importCatalogScene(item: SceneCatalogItem): InstalledSceneRecord {
        val rec = scenePackages.importFromCatalogItem(item)
        scope.launch(Dispatchers.Main) { reloadSceneAndDirectorLists() }
        return rec
    }

    fun uninstallScene(sceneId: String): Boolean {
        val canonical = normalizeSceneId(sceneId)
        val removed = scenePackages.uninstall(canonical)
        val existing = vault.readGlobalCinemaPrefs()
        if (existing != null && normalizeSceneId(existing.activeSceneId) == canonical) {
            vault.writeGlobalCinemaPrefs(
                existing.copy(
                    activeSceneId = SCENE_ID_PASSTHROUGH,
                    pureBlack = false,
                    envDim = 0f,
                )
            )
        }
        reloadSceneAndDirectorLists()
        return removed
    }

    fun importDirectorFromUrl(url: String): InstalledDirectorRecord {
        val rec = sceneDirectors.importFromUrl(url)
        scope.launch(Dispatchers.Main) { reloadSceneAndDirectorLists() }
        return rec
    }

    fun importDirectorFromRawJson(rawJson: String, sourceUrl: String = ""): InstalledDirectorRecord {
        val rec = sceneDirectors.importFromRawJson(rawJson, installSource = "local", sourceUrl = sourceUrl)
        scope.launch(Dispatchers.Main) {
            reloadSceneAndDirectorLists()
            pluginManagerBanner = "已导入导演轨：${rec.spec.name}（${rec.spec.cues.size} 个切厅节点）"
        }
        return rec
    }

    fun uninstallDirector(id: String): Boolean {
        val removed = sceneDirectors.uninstall(id)
        reloadSceneAndDirectorLists()
        return removed
    }

    fun openPluginSource(pluginId: String) {
        val rec = plugins.getInstalled(pluginId) ?: return
        val existing = sources.firstOrNull { it.kind == Kind.PLUGIN && it.pluginId == pluginId }
        if (existing != null) {
            vault.setOnboardingDismissed(true)
            PureVideoAppStore.consumeInitialLoad()
            val shouldExitPortal = isPortalActive
            choose(existing)
            if (shouldExitPortal) beginPortalExitToLibrary()
            return
        }
        val created =
            SourceInstance(
                kind = Kind.PLUGIN,
                name = rec.manifest.name,
                root = rec.manifest.updateUrl,
                accountScope = "guest",
                pluginId = rec.manifest.id,
            )
        add(created)
    }

    fun activatePortalPlugin(portalId: String) {
        if (portalId == "plugin:manager") {
            modal("插件管理")
            return
        }
        if (portalId.startsWith("plugin:")) {
            openPluginSource(portalId.removePrefix("plugin:"))
        }
    }

    fun openPluginAuth(source: SourceInstance) {
        if (!source.isPlugin) return
        activePluginAuthSourceId = source.id
        modal("插件登录")
    }

    fun openPluginAuthByPluginId(pluginId: String) {
        val rec = plugins.getInstalled(pluginId) ?: return
        val existing =
            sources.firstOrNull { it.kind == Kind.PLUGIN && it.pluginId == pluginId }
                ?: SourceInstance(
                    kind = Kind.PLUGIN,
                    name = rec.manifest.name,
                    root = rec.manifest.updateUrl,
                    accountScope = "guest",
                    pluginId = rec.manifest.id,
                ).also { created ->
                    vault.save(created)
                    sources.add(created)
                }
        openPluginAuth(existing)
    }

    fun onPluginAuthChanged(source: SourceInstance, state: PluginAuthState) {
        val idx = sources.indexOfFirst { it.id == source.id }
        if (idx >= 0) {
            val cur = sources[idx]
            val updated =
                SourceInstance(
                    kind = cur.kind,
                    name = cur.name,
                    root = cur.root,
                    user = if (state.isLoggedIn) state.accountName else "",
                    secret = "",
                    accountScope = if (state.isLoggedIn) state.accountId.ifBlank { "user" } else "guest",
                    id = cur.id,
                    pluginId = cur.pluginId,
                )
            vault.save(updated)
            sources[idx] = updated
            if (shelf.source.id == updated.id) {
                val fresh = createShelf(updated)
                shelves[updated.id] = fresh
                shelf = fresh
                cancel()
                load()
                if (isPortalActive) beginPortalExitToLibrary()
            } else {
                shelves.remove(updated.id)
                if (state.isLoggedIn) {
                    choose(updated)
                    if (isPortalActive) beginPortalExitToLibrary()
                }
            }
        }
    }

    private fun invalidatePluginShelves(pluginId: String) {
        sources.filter { it.kind == Kind.PLUGIN && it.pluginId == pluginId }.forEach { src ->
            shelves.remove(src.id)
        }
    }

    fun installPluginFromUrl(url: String): InstalledPluginRecord {
        val rec = plugins.installFromUrl(url)
        scope.launch(Dispatchers.Main) {
            reloadPluginLists()
            invalidatePluginShelves(rec.manifest.id)
        }
        return rec
    }

    fun installPluginFromRawText(raw: String, sourceUrl: String = ""): InstalledPluginRecord {
        val rec = plugins.installFromRawText(raw, sourceUrl = sourceUrl, installSource = "local")
        scope.launch(Dispatchers.Main) {
            reloadPluginLists()
            invalidatePluginShelves(rec.manifest.id)
            openPluginSource(rec.manifest.id)
        }
        return rec
    }

    fun installCatalogPluginAndOpen(item: PluginCatalogItem): InstalledPluginRecord {
        val rec = plugins.installFromCatalogItem(item)
        scope.launch(Dispatchers.Main) {
            reloadPluginLists()
            invalidatePluginShelves(rec.manifest.id)
            openPluginSource(rec.manifest.id)
        }
        return rec
    }

    fun applyPluginHotUpdate(pluginId: String): InstalledPluginRecord {
        val rec = plugins.applyHotUpdate(pluginId)
        scope.launch(Dispatchers.Main) {
            reloadPluginLists()
            // Reload active shelf immediately without restarting the app
            if (s.kind == Kind.PLUGIN && s.pluginId == pluginId) {
                val fresh = createShelf(s)
                shelves[s.id] = fresh
                shelf = fresh
                load()
            } else {
                sources.filter { it.kind == Kind.PLUGIN && it.pluginId == pluginId }.forEach {
                    shelves.remove(it.id)
                }
            }
        }
        return rec
    }

    fun uninstallPlugin(pluginId: String) {
        if (target?.source?.kind == Kind.PLUGIN && target?.source?.pluginId == pluginId) {
            error = "请先关闭正在播放的插件视频后再卸载"
            return
        }
        val toRemove = sources.filter { it.kind == Kind.PLUGIN && it.pluginId == pluginId }
        if (s.kind == Kind.PLUGIN && s.pluginId == pluginId) {
            choose(guest)
        }
        toRemove.forEach { old ->
            shelves.remove(old.id)
            sources.remove(old)
            vault.remove(old.id)
        }
        plugins.uninstall(pluginId)
        reloadPluginLists()
    }

    fun remove() {
        if (s.id == guest.id || s.id == offlineSource.id) return
        val old = s
        if (old.kind == Kind.PLUGIN && target?.source?.id == old.id) {
            error = "请先关闭正在播放的视频后再移除来源"
            return
        }
        choose(guest)
        shelves.remove(old.id)
        managedSourcesById.remove(old.id)
        managedBiliById.remove(old.id)
        dirtyEmbyHomeTracker.clear(old.id)
        sources.remove(old)
        vault.remove(old.id)
        if (old.kind == Kind.PLUGIN && !old.pluginId.isNullOrBlank()) {
            plugins.closeRuntime(old.pluginId, old.id)
            vault.clearPluginStorageNamespace("${old.pluginId}:${old.id}")
        }
        if (old.kind == Kind.SMB) closeAllSmbSessions()
    }

    private fun resetFrameScrollToTop(f: Frame) {
        scope.launch {
            runCatching { f.scroll.scrollToItem(0) }
            f.horizontal.values.forEach { rowState ->
                runCatching { rowState.scrollToItem(0) }
            }
        }
    }

    fun setSort(newSort: Int) {
        if (shelf.sort == newSort) return
        shelf.sort = newSort
        load(more = false, scrollToTop = true)
    }

    fun refresh() {
        val sh = shelf
        val src = sh.source
        if (src.kind == Kind.OFFLINE) return
        val f = frame
        // Preempt any stale primary load / refresh / pagination so rapid clicks never get dropped or overwritten
        job?.cancel()
        generation.next()
        busy = false
        f.primaryJob?.cancel()
        f.primaryJob = null
        f.moreJob?.cancel()
        f.moreJob = null
        f.loadingMore = false
        f.loadMoreError = false
        f.loadError = ""
        f.consecutiveEmptyLoads = 0
        f.refreshing = true
        f.refreshSeq++
        val seq = f.refreshSeq
        val reqSeq = f.requestGate.beginPrimaryRequest()
        val id = f.node.id
        val sortSnapshot = sh.sort
        val previous = f.page.sections.firstOrNull()?.entries.orEmpty()
        if (src.kind == Kind.BILI && (id == "fav" || id == "me")) {
            sh.bili.clearFavCache()
        }
        f.primaryJob =
            scope.launch {
                try {
                    val page =
                        withContext(Dispatchers.IO) {
                            when (src.kind) {
                                Kind.PLUGIN ->
                                    sh.pluginClient.page(
                                        nodeId = id,
                                        detail = f.detail,
                                        filterId = f.filterId,
                                        cursor = "",
                                        refresh = true,
                                        previousEntries = previous,
                                    )
                                Kind.BILI ->
                                    f.detail?.let { sh.bili.detail(it, f.seasonId) }
                                        ?: sh.bili.feed(
                                            id,
                                            1,
                                            previous,
                                            cursor = "",
                                            filterId = f.filterId,
                                            refreshSeq = seq,
                                        )
                                Kind.EMBY,
                                Kind.JELLYFIN ->
                                    f.detail?.let { Emby(src).detail(it, f.seasonId) }
                                        ?: Emby(src).page(id, 1, f.node.type, sortSnapshot, sh.embyViewsPref)
                                else -> {
                                    val dir = if (id == "home") src.root else id
                                    files(
                                        when (src.kind) {
                                            Kind.DAV -> dav(src, dir)
                                            Kind.SMB -> smbListDir(src, dir)
                                            else -> local(ctx, src, dir)
                                        },
                                        sortSnapshot,
                                    )
                                }
                            }
                        }
                    if (frame === f && f.requestGate.isPrimaryCurrent(reqSeq)) {
                        val incomingCount = page.sections.sumOf { it.entries.size }
                        val preserveOldOnEmptyPluginRefresh =
                            src.kind == Kind.PLUGIN &&
                                f.detail == null &&
                                previous.isNotEmpty() &&
                                incomingCount == 0
                        if (!preserveOldOnEmptyPluginRefresh) {
                            if (src.isMediaServer && id == "home" && f.detail == null) {
                                dirtyEmbyHomeTracker.clear(src.id)
                                if (page.rawViews.isNotEmpty()) {
                                    sh.rawViews = page.rawViews
                                    sh.nodes = applyEmbyViewPreferences(page.rawViews, sh.embyViewsPref)
                                } else {
                                    sh.nodes = page.nodes
                                }
                            } else if (page.nodes.isNotEmpty()) {
                                sh.nodes = page.nodes
                            }
                            f.number = 1
                            f.cursor = page.cursor
                            f.loadError = ""
                            if (page.selectedSeasonId.isNotBlank()) f.seasonId = page.selectedSeasonId
                            if (page.selectedFilterId.isNotBlank() || id.startsWith("pgc_index:")) {
                                f.filterId = page.selectedFilterId
                            }
                            f.page = page
                            resetFrameScrollToTop(f)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Keep existing items visible if pull-to-refresh encounters a transient network hiccup;
                    // if the page is currently empty, surface the error cleanly inside the empty state.
                    if (
                        frame === f &&
                            f.requestGate.isPrimaryCurrent(reqSeq) &&
                            f.page.hero == null &&
                            f.page.sections.all { it.entries.isEmpty() }
                    ) {
                        f.loadError = formatTaskError(e)
                    }
                } finally {
                    if (f.requestGate.isPrimaryCurrent(reqSeq)) {
                        f.refreshing = false
                    }
                }
            }
    }

    fun load(more: Boolean = false, scrollToTop: Boolean = false) {
        val sh = shelf
        val src = sh.source
        if (src.kind == Kind.OFFLINE) return
        val f = frame
        if (more) {
            if (f.loadingMore || f.refreshing || busy || !f.page.next) return
            val id = f.node.id
            val p = f.number + 1
            val sortSnapshot = sh.sort
            val anchorSeq = f.requestGate.beginLoadMore()
            val previousSections = f.page.sections
            val previousTotal = previousSections.sumOf { it.entries.size }
            val previous = previousSections.firstOrNull()?.entries.orEmpty()
            val allPreviousEntries =
                if (previousSections.size <= 1) previous else previousSections.flatMap { it.entries }
            f.loadingMore = true
            f.loadMoreError = false
            f.moreJob?.cancel()
            f.moreJob =
                scope.launch {
                    try {
                        // A fast response may leave the end visible without another scroll event.
                        val waitMs = f.lastAutoLoadAtMs + 450L - android.os.SystemClock.elapsedRealtime()
                        if (waitMs > 0L) delay(waitMs)
                        f.lastAutoLoadAtMs = android.os.SystemClock.elapsedRealtime()
                        val page =
                            withContext(Dispatchers.IO) {
                                val next =
                                    when (src.kind) {
                                        Kind.PLUGIN ->
                                            sh.pluginClient.page(
                                                nodeId = id,
                                                detail = f.detail,
                                                filterId = f.filterId,
                                                cursor = f.cursor,
                                                refresh = false,
                                                previousEntries = allPreviousEntries,
                                            )
                                        Kind.BILI ->
                                            sh.bili.feed(
                                                id,
                                                p,
                                                previous,
                                                cursor = f.cursor,
                                                filterId = f.filterId,
                                                refreshSeq = f.refreshSeq,
                                            )
                                        Kind.EMBY,
                                        Kind.JELLYFIN -> Emby(src).page(id, p, f.node.type, sortSnapshot)
                                        else -> f.page
                                    }
                                next.copy(
                                    sections = mergePaginatedSections(previousSections, next.sections)
                                )
                            }
                        if (frame === f && f.requestGate.isLoadMoreCurrent(anchorSeq)) {
                            f.number = p
                            f.cursor = page.cursor
                            val newTotal = page.sections.sumOf { it.entries.size }
                            if (newTotal <= previousTotal) {
                                f.consecutiveEmptyLoads++
                            } else {
                                f.consecutiveEmptyLoads = 0
                            }
                            f.page =
                                page.copy(
                                    next = page.next && f.consecutiveEmptyLoads < 2,
                                    filters = page.filters.ifEmpty { f.page.filters },
                                    selectedFilterId =
                                        page.selectedFilterId.ifBlank { f.page.selectedFilterId },
                                    profileHeader = page.profileHeader ?: f.page.profileHeader,
                                    upList = page.upList.ifEmpty { f.page.upList },
                                    liveAreas = page.liveAreas.ifEmpty { f.page.liveAreas },
                                    pgcIndexCondition = page.pgcIndexCondition ?: f.page.pgcIndexCondition,
                                    rawViews = page.rawViews.ifEmpty { f.page.rawViews },
                                    leftRailItems = page.leftRailItems.ifEmpty { f.page.leftRailItems },
                                )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (frame === f && f.requestGate.isLoadMoreCurrent(anchorSeq)) {
                            f.loadMoreError = true
                        }
                    } finally {
                        if (f.requestGate.isLoadMoreCurrent(anchorSeq)) {
                            f.loadingMore = false
                        }
                    }
                }
            return
        }
        val id = f.node.id
        val sortSnapshot = sh.sort
        val previous = f.page.sections.firstOrNull()?.entries.orEmpty()
        val prevIds = previous.map { it.id }
        f.primaryJob?.cancel()
        f.primaryJob = null
        f.refreshing = false
        f.moreJob?.cancel()
        f.moreJob = null
        f.loadingMore = false
        f.loadMoreError = false
        f.loadError = ""
        f.consecutiveEmptyLoads = 0
        val reqSeq = f.requestGate.beginPrimaryRequest()
        task(
            work = {
                when (src.kind) {
                    Kind.PLUGIN ->
                        sh.pluginClient.page(
                            nodeId = id,
                            detail = f.detail,
                            filterId = f.filterId,
                            cursor = "",
                            refresh = false,
                            previousEntries = previous,
                        )
                    Kind.BILI ->
                        f.detail?.let { sh.bili.detail(it, f.seasonId) }
                            ?: sh.bili.feed(
                                id,
                                1,
                                previous,
                                cursor = "",
                                filterId = f.filterId,
                                refreshSeq = f.refreshSeq,
                            )
                    Kind.EMBY,
                    Kind.JELLYFIN ->
                        f.detail?.let { Emby(src).detail(it, f.seasonId) }
                            ?: Emby(src).page(id, 1, f.node.type, sortSnapshot, sh.embyViewsPref)
                    else -> {
                        val dir = if (id == "home") src.root else id
                        files(
                            when (src.kind) {
                                Kind.DAV -> dav(src, dir)
                                Kind.SMB -> smbListDir(src, dir)
                                else -> local(ctx, src, dir)
                            },
                            sortSnapshot,
                        )
                    }
                }
            },
            onError = { message ->
                if (frame !== f || !f.requestGate.isPrimaryCurrent(reqSeq)) return@task true
                val hasContent =
                    f.page.hero != null || f.page.sections.any { it.entries.isNotEmpty() }
                if (shouldUseInlineEmptyPageError(src.kind, f.detail != null, hasContent)) {
                    f.loadError = message
                    true
                } else {
                    false
                }
            },
        ) { page ->
            if (frame !== f || !f.requestGate.isPrimaryCurrent(reqSeq)) return@task
            if (src.isMediaServer && id == "home" && f.detail == null) {
                dirtyEmbyHomeTracker.clear(src.id)
                if (page.rawViews.isNotEmpty()) {
                    sh.rawViews = page.rawViews
                    sh.nodes = applyEmbyViewPreferences(page.rawViews, sh.embyViewsPref)
                } else {
                    sh.nodes = page.nodes
                }
            } else if (page.nodes.isNotEmpty()) {
                sh.nodes = page.nodes
            }
            f.number = 1
            f.cursor = page.cursor
            f.loadError = ""
            if (page.selectedSeasonId.isNotBlank()) f.seasonId = page.selectedSeasonId
            if (page.selectedFilterId.isNotBlank() || id.startsWith("pgc_index:")) {
                f.filterId = page.selectedFilterId
            }
            val nextIds = page.sections.firstOrNull()?.entries.orEmpty().map { it.id }
            val resolvedPage =
                if (id == "live" && page.upList.isEmpty() && f.page.upList.isNotEmpty()) {
                    page.copy(upList = f.page.upList)
                } else {
                    page
                }
            f.page = resolvedPage
            val shouldResetScroll =
                if (id.startsWith("pgc_index:")) scrollToTop
                else scrollToTop || (prevIds.isNotEmpty() && prevIds != nextIds) || (id == "live" && resolvedPage.upList.isNotEmpty() && prevIds.isEmpty())
            if (shouldResetScroll) {
                resetFrameScrollToTop(f)
            }
        }
    }

    fun selectSeason(seasonId: String) {
        val f = frame
        if (f.seasonId == seasonId) return
        f.seasonId = seasonId
        load()
    }

    fun selectFilter(filterId: String) {
        val f = frame
        if (f.filterId == filterId || (f.filterId.isBlank() && f.page.selectedFilterId == filterId)) return
        if (s.kind == Kind.PLUGIN && f.page.leftRailItems.isNotEmpty()) {
            f.page =
                Page(
                    sections = emptyList(),
                    profileHeader = f.page.profileHeader,
                    leftRailItems = f.page.leftRailItems,
                    selectedFilterId = filterId,
                )
        }
        f.filterId = filterId
        f.cursor = ""
        f.number = 1
        val shouldScrollTop =
            if (f.node.id.startsWith("pgc_index:")) f.scroll.firstVisibleItemIndex > 1
            else true
        load(scrollToTop = shouldScrollTop)
    }

    fun visit(n: NavigationNode, entry: Entry? = null, root: Boolean = false) {
        cancel()
        if (root) shelf.frames.clear()
        shelf.frames.add(Frame(n, entry))
        load()
    }

    fun back(index: Int = shelf.frames.lastIndex - 1) {
        cancel()
        while (shelf.frames.lastIndex > index.coerceAtLeast(0)) shelf.frames.removeAt(
            shelf.frames.lastIndex
        )
        if (frame.page.sections.isEmpty()) {
            load()
        } else {
            flushPendingEmbyHomeRefresh()
        }
    }

    fun open(e: Entry, action: String) {
        when {
            e.folder -> {
                if (s.kind == Kind.PLUGIN && e.itemType == "Channel") {
                    visit(NavigationNode("ch:${e.id}", e.name, e.itemType), e)
                } else {
                    visit(NavigationNode(e.id, e.name, e.itemType))
                }
            }
            action == "play" -> {
                val isBiliHistory =
                    s.kind == Kind.BILI &&
                        (frame.node.id == "history" ||
                            (frame.node.id == "me" &&
                                (frame.filterId.isBlank() || frame.filterId.startsWith("history"))))
                val isPluginHistory =
                    s.kind == Kind.PLUGIN &&
                        (frame.filterId == "history" || frame.page.selectedFilterId == "history")
                val resumeAt =
                    if ((isBiliHistory || isPluginHistory) && e.progress > 0L) e.progress
                    else null
                play(e, at = resumeAt)
            }
            action == "version" -> {
                val curHero = frame.page.hero
                frame.page =
                    frame.page.copy(
                        hero =
                            e.copy(
                                name = curHero?.name ?: e.name,
                                logo = e.logo.ifBlank { curHero?.logo.orEmpty() },
                            )
                    )
            }
            else -> visit(NavigationNode(e.id, e.name, e.itemType), e)
        }
    }

    fun link(text: String) {
        val input = text.trim()
        task({
            share(input)
                ?: run {
                    val sanitized = sanitizeMediaUrl(input)
                    val src = SourceInstance(Kind.LINK, "临时链接", id = "temporary")
                    val linkHeaders =
                        sanitized.basicAuthHeader?.let { mapOf("Authorization" to it) }.orEmpty()
                    resolveDisc(
                        ctx,
                        PlaybackTarget(
                            src,
                            Entry(digest(sanitized.url.toString()), "临时视频"),
                            sanitized.url.toString(),
                            headers = linkHeaders,
                        ),
                    )
                }
        }) { result ->
            if (result is Entry) {
                if (s.kind != Kind.BILI) choose(guest)
                open(result, "detail")
            } else ready(result as PlaybackTarget)
        }
    }

    var historyParent: String? = null

    fun play(
        e: Entry,
        at: Long? = null,
        parent: String? = null,
        preferred: String = "",
        episodeQueue: List<Entry> = emptyList(),
        carrySpeed: Float? = null,
        sourceOverride: SourceInstance? = null,
    ) {
        if (e.itemType == "Series" || e.itemType == "BoxSet" || e.itemType == "bili_pgc_season") {
            val childEntries = frame.page.sections.firstOrNull()?.entries.orEmpty()
            val focusId = frame.page.focusEpisodeId
            val playable =
                childEntries.firstOrNull { focusId.isNotBlank() && it.id == focusId }
                    ?: childEntries.firstOrNull { it.progress > 0 }
                    ?: childEntries.firstOrNull()
            if (
                playable != null &&
                    playable.itemType != "Series" &&
                    playable.itemType != "BoxSet" &&
                    playable.itemType != "bili_pgc_season"
            ) {
                play(playable, at, parent, preferred, childEntries, carrySpeed, sourceOverride)
            } else {
                open(e, "detail")
            }
            return
        }
        val sh =
            if (sourceOverride != null && sourceOverride.id != shelf.source.id) {
                val targetSource = sources.firstOrNull { it.id == sourceOverride.id } ?: sourceOverride
                shelves.getOrPut(targetSource.id) { createShelf(targetSource) }
            } else {
                shelf
            }
        val src = sh.source
        val isActiveBrowseShelf = src.id == shelf.source.id
        // Clicking the exact video already playing in the independent Cinema window never resets
        // progress or re-resolves streams; simply collapse Browse back to pure single-screen Cinema.
        if (
            activePlaybackUsesSeparateWindow &&
                isSameEntryAsActiveTarget(
                    current = target,
                    source = src,
                    entry = e,
                    explicitStartMs = at,
                    preferredTitleId = preferred,
                )
        ) {
            CinemaWindowHub.onSameTargetSelectedInDualWindow()
            return
        }
        val prefQn = vault.get("bili_pref_qn").toIntOrNull() ?: 0
        val prefAudio = vault.get("bili_pref_audio").toIntOrNull() ?: 0
        val effectiveQueue =
            episodeQueue.ifEmpty {
                if (src.kind == Kind.PLUGIN && isActiveBrowseShelf) {
                    val secEntries = frame.page.sections.firstOrNull()?.entries.orEmpty().filter { !it.folder }
                    if (secEntries.any { it.id == e.id }) secEntries else emptyList()
                } else if (src.isMediaServer && isActiveBrowseShelf && e.itemType == "Episode") {
                    frame.page.sections.firstOrNull()?.entries.orEmpty().filter { it.itemType == "Episode" }
                } else {
                    emptyList()
                }
            }
        task({
            if (src.kind == Kind.OFFLINE) {
                val offlineTask =
                    offline.tasks.value.firstOrNull { it.taskId == e.id }
                        ?: throw Failure("离线缓存文件已不存在")
                val localTarget = offline.buildOfflinePlaybackTarget(offlineSource, offlineTask)
                resolveDisc(ctx, localTarget)
            } else {
                val completedLocal =
                    if (src.isMediaServer || src.kind == Kind.SMB || src.kind == Kind.DAV) {
                        offline.findCompletedTask(src.id, e.id, e.version)
                    } else null
                val t =
                    if (completedLocal != null) {
                        val (metaChapters, metaSkipSegments, metaExternalIds) =
                            if (src.isMediaServer) {
                                runCatching { Emby(src).fetchSkipMetadataBestEffort(e) }
                                    .getOrElse { Triple(e.chapters, emptyList(), null) }
                            } else {
                                Triple(e.chapters, emptyList(), null)
                            }
                        val enrichedEntry =
                            if (e.chapters.isEmpty() && metaChapters.isNotEmpty()) {
                                e.copy(chapters = metaChapters)
                            } else {
                                e
                            }
                        val baseTarget =
                            PlaybackTarget(
                                source = src,
                                item = enrichedEntry,
                                url = e.id,
                                episodeQueue = effectiveQueue,
                                seriesSeasons = if (src.isMediaServer && isActiveBrowseShelf) frame.page.seasons else emptyList(),
                                selectedSeasonId = if (src.isMediaServer && isActiveBrowseShelf) frame.page.selectedSeasonId else "",
                                skipSegments = metaSkipSegments,
                                externalIds = metaExternalIds,
                            )
                        offline.buildLocalOverrideTarget(baseTarget, completedLocal)
                    } else {
                        when (src.kind) {
                            Kind.PLUGIN -> sh.pluginClient.play(e, qualityId = "", episodeQueue = effectiveQueue)
                            Kind.BILI -> sh.bili.play(e, prefQn, prefAudio)
                            Kind.EMBY,
                            Kind.JELLYFIN -> Emby(src).play(e, effectiveQueue)
                            else -> PlaybackTarget(src, e, e.id, src.auth())
                        }
                    }
                resolveDisc(ctx, t)
            }
        }) { resolved ->
            historyParent = parent
            val title = resolved.titles.find { it.id == preferred }
            if (title == null) ready(resolved, at, carrySpeed = carrySpeed)
            else {
                start = at
                select(resolved, title, carrySpeed = carrySpeed)
            }
        }
    }

    private fun ready(t: PlaybackTarget, at: Long? = null, carrySpeed: Float? = null) {
        cancel()
        if (activePlaybackUsesSeparateWindow && at == null && isSamePlaybackTarget(target, t)) {
            if (t.prewarmToken.isNotBlank() && t.prewarmToken != target?.prewarmToken) {
                PrewarmedMvcRegistry.release(t.prewarmToken)
            }
            CinemaWindowHub.onSameTargetSelectedInDualWindow()
            return
        }
        val useSeparate = if (target == null) separateCinemaWindow else activePlaybackUsesSeparateWindow
        activePlaybackUsesSeparateWindow = useSeparate
        start = at
        pendingPlaySpeed = carrySpeed
        if (t.titles.size > 1) {
            pending = t
            modalStack = openRootModalStack("原盘标题")
        } else {
            // Release prewarmed 3D MVC handle immediately if the sole title is not 3D stereo
            val keepToken =
                if (t.title?.stereo == true) t.prewarmToken
                else {
                    if (t.prewarmToken.isNotBlank()) PrewarmedMvcRegistry.release(t.prewarmToken)
                    ""
                }
            // Reset player geometry before opening a new video so the previous video's aspect never triggers a stale resize
            playerVideoAspect = 16f / 9f
            playerGlowMarginDp = 0f
            playerControlsVisible = true
            lastDriftRecoverySig = ""
            val resolvedTarget =
                if (keepToken == t.prewarmToken) t
                else
                    PlaybackTarget(
                        t.source,
                        t.item,
                        t.url,
                        t.headers,
                        t.audio,
                        t.titles,
                        t.title,
                        session = t.session,
                        videoOptions = t.videoOptions,
                        audioOptions = t.audioOptions,
                        selectedVideoQn = t.selectedVideoQn,
                        selectedAudioId = t.selectedAudioId,
                        externalSubs = t.externalSubs,
                        episodeQueue = t.episodeQueue,
                        prewarmToken = "",
                        seriesSeasons = t.seriesSeasons,
                        selectedSeasonId = t.selectedSeasonId,
                        videoUrls = t.videoUrls,
                        audioUrls = t.audioUrls,
                        videoSegments = t.videoSegments,
                        chunkedRange = t.chunkedRange,
                        isPreview = t.isPreview,
                        previewNotice = t.previewNotice,
                        isLive = t.isLive,
                        liveRoomId = t.liveRoomId,
                        skipSegments = t.skipSegments,
                        externalIds = t.externalIds,
                        seekPreview = t.seekPreview,
                        pluginPlayback = t.pluginPlayback,
                    )
            target = resolvedTarget
            if (useSeparate) {
                CinemaWindowHub.onNewTargetReadyForDualWindow(resolvedTarget)
            }
        }
    }

    fun select(t: PlaybackTarget, title: Title, carrySpeed: Float? = pendingPlaySpeed) {
        // Preserve prewarmed MVC handle across title selection when launching a 3D stereo title;
        // release it immediately if the user chose a 2D title.
        val handoffToken = if (title.stereo) t.prewarmToken else ""
        if (!title.stereo && t.prewarmToken.isNotBlank()) {
            PrewarmedMvcRegistry.release(t.prewarmToken)
        }
        if (pending?.prewarmToken == t.prewarmToken) {
            pending = null
        }
        val preservedSpeed = carrySpeed
        val preservedStart = start
        cancel()
        pending = null
        start = preservedStart
        pendingPlaySpeed = preservedSpeed
        playerVideoAspect = 16f / 9f
        playerGlowMarginDp = 0f
        playerControlsVisible = true
        lastDriftRecoverySig = ""
        val selectedTarget =
            PlaybackTarget(
                t.source,
                t.item,
                t.url,
                t.headers,
                t.audio,
                t.titles,
                title,
                session = t.session,
                externalSubs = t.externalSubs,
                episodeQueue = t.episodeQueue,
                prewarmToken = handoffToken,
                seriesSeasons = t.seriesSeasons,
                selectedSeasonId = t.selectedSeasonId,
                skipSegments = t.skipSegments,
                externalIds = t.externalIds,
                seekPreview = t.seekPreview,
                pluginPlayback = t.pluginPlayback,
            )
        if (activePlaybackUsesSeparateWindow && preservedStart == null && isSamePlaybackTarget(target, selectedTarget)) {
            if (handoffToken.isNotBlank() && handoffToken != target?.prewarmToken) {
                PrewarmedMvcRegistry.release(handoffToken)
            }
            CinemaWindowHub.onSameTargetSelectedInDualWindow()
            return
        }
        val useSeparate = if (target == null) separateCinemaWindow else activePlaybackUsesSeparateWindow
        activePlaybackUsesSeparateWindow = useSeparate
        target = selectedTarget
        if (useSeparate) {
            CinemaWindowHub.onNewTargetReadyForDualWindow(selectedTarget)
        }
    }
}

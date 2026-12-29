package dev.njzy.purevideo.ui

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.container.SpaceState
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.LocalWindowContainerParamsUpdater
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import com.pico.spatial.ui.platform.containers.closeWindowContainer as closeSpatialWindowContainer
import com.pico.spatial.ui.platform.containers.minimizeWindowContainer as minimizeSpatialWindowContainer
import com.pico.spatial.ui.platform.containers.openWindowContainer as openSpatialWindowContainer
import com.pico.spatial.ui.platform.containers.restoreWindowContainer as restoreSpatialWindowContainer
import com.pico.spatial.ui.platform.resize.CaptionBarType
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.model.SourceInstance
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

const val BROWSE_WINDOW_ID = "PureVideo"
const val BROWSE_WINDOW_TAG = "primary"
const val CINEMA_WINDOW_ID = "PureVideoCinema"
const val CINEMA_WINDOW_TAG = "primary"

const val WINDOW_SCOPE_BROWSE = "browse"
const val WINDOW_SCOPE_CINEMA = "cinema"

private const val MULTI_WIN_TAG = "PureVideoMultiWin"

/** Identifies which window's keyboard shortcut bucket the current composition belongs to. */
val LocalWindowShortcutScope = staticCompositionLocalOf { WINDOW_SCOPE_BROWSE }

enum class BrowseWindowState {
    VISIBLE,
    MINIMIZED,
    CLOSED,
}

enum class CinemaWindowLifecycle {
    CLOSED,
    OPENING,
    OPEN,
}

enum class CinemaHideBrowseAction {
    NONE,
    MINIMIZE_BROWSE,
    CLOSE_BROWSE,
}

enum class CinemaShowBrowseAction {
    NONE,
    RESTORE_BROWSE,
    OPEN_BROWSE,
}

enum class BrowsePlacementPreference(
    val id: String,
    val label: String,
    val menuLabel: String = label,
) {
    RIGHT("right", "右侧", "右侧（推荐）"),
    LEFT("left", "左侧"),
    BOTTOM("bottom", "下方"),
    TOP("top", "上方"),
    NONE("none", "居中");

    companion object {
        val selectableOptions: List<BrowsePlacementPreference> =
            listOf(RIGHT, LEFT, BOTTOM, TOP)

        fun fromId(raw: String?): BrowsePlacementPreference {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return RIGHT
            return selectableOptions.firstOrNull { it.id.equals(trimmed, ignoreCase = true) }
                ?: RIGHT
        }
    }
}

data class WingClearancePlan(
    val clearLeftWing: Boolean,
    val clearRightWing: Boolean,
)

/**
 * Pure JVM policy determining which floating Cinema side wings should collapse when summoning
 * the Browse window in dual-window mode so Browse never overlaps an open wing on the same side.
 */
fun resolveBrowseSummonWingClearance(
    placement: BrowsePlacementPreference,
): WingClearancePlan =
    when (placement) {
        BrowsePlacementPreference.RIGHT -> WingClearancePlan(clearLeftWing = false, clearRightWing = true)
        BrowsePlacementPreference.LEFT -> WingClearancePlan(clearLeftWing = true, clearRightWing = false)
        BrowsePlacementPreference.BOTTOM,
        BrowsePlacementPreference.TOP,
        BrowsePlacementPreference.NONE -> WingClearancePlan(clearLeftWing = false, clearRightWing = false)
    }

enum class PlaybackSelectionAction {
    SINGLE_WINDOW_INLINE,
    RESUME_SAME_TARGET_HIDE_BROWSE,
    OPEN_OR_REUSE_CINEMA_AND_HIDE_BROWSE,
}

/**
 * Pure JVM policy for hiding the Browse window so playback opens into a pure single-screen cinema:
 * - In BOTH `SHARED_SPACE` (Passthrough) AND `FULL_SPACE` (Dimmed / Pure Black Stage active):
 *   always close Browse (`closeWindowContainer`), keeping zero extra windows or minimized zombies
 *   while 100% of library state remains hot in [PureVideoAppStore].
 *   (Minimizing Browse in `FULL_SPACE` is unsafe on PICO OS 6 because `restoreWindowContainer`
 *   throws `IllegalStateException("There is no stage open")` once Stage closes back to
 *   `SHARED_SPACE`, leaving orphaned invisible `LaunchActivity` containers in the system Dock.)
 */
fun resolveHideBrowseAction(
    @Suppress("UNUSED_PARAMETER") inFullSpace: Boolean,
    browseState: BrowseWindowState,
): CinemaHideBrowseAction {
    if (browseState != BrowseWindowState.VISIBLE) return CinemaHideBrowseAction.NONE
    return CinemaHideBrowseAction.CLOSE_BROWSE
}

enum class CinemaExitBrowseAction {
    NONE,
    RESTORE_BROWSE,
    OPEN_BROWSE_CENTERED,
    REOPEN_BROWSE_CENTERED,
}

/**
 * Pure JVM policy for bringing the Browse window back smoothly when exiting Cinema:
 * - If Browse was closed: open it centered (`Placement.none()`).
 * - If Browse was minimized (defensive fallback) or summoned off to the side of Cinema
 *   (`browseOpenedBesideCinema`) and Cinema itself initiated the exit (so Cinema is still alive
 *   during the handoff): close any stale Browse container & reopen centered so the user returns
 *   face-to-face with the media library with zero orphaned windows.
 * - If Cinema was closed externally by system `×` while Browse was minimized: reopen centered
 *   after cleaning up the minimized container (never call `restoreWindowContainer` after Stage
 *   teardown).
 */
fun resolveCinemaExitBrowseAction(
    browseState: BrowseWindowState,
    browseOpenedBesideCinema: Boolean,
    initiatedBySystemClose: Boolean,
): CinemaExitBrowseAction =
    when {
        browseState == BrowseWindowState.CLOSED -> CinemaExitBrowseAction.OPEN_BROWSE_CENTERED
        browseState == BrowseWindowState.MINIMIZED -> CinemaExitBrowseAction.REOPEN_BROWSE_CENTERED
        browseOpenedBesideCinema && !initiatedBySystemClose -> CinemaExitBrowseAction.REOPEN_BROWSE_CENTERED
        else -> CinemaExitBrowseAction.NONE
    }

/**
 * Pure JVM policy for bringing the Browse window back on demand during playback or on cinema exit:
 * - If already visible: no-op.
 * - If minimized: restore first (`restoreWindowContainer`, caller falls back to `openWindowContainer`
 *   if the runtime reports `false`).
 * - If closed: open (`openWindowContainer("PureVideo")`).
 */
fun resolveShowBrowseAction(
    browseState: BrowseWindowState,
): CinemaShowBrowseAction =
    when (browseState) {
        BrowseWindowState.VISIBLE -> CinemaShowBrowseAction.NONE
        BrowseWindowState.MINIMIZED -> CinemaShowBrowseAction.RESTORE_BROWSE
        BrowseWindowState.CLOSED -> CinemaShowBrowseAction.OPEN_BROWSE
    }

/**
 * Pure JVM check determining whether a candidate [PlaybackTarget] represents the exact video
 * already playing in the independent Cinema window (used to collapse Browse without resetting progress).
 */
fun isSamePlaybackTarget(
    current: PlaybackTarget?,
    candidate: PlaybackTarget,
): Boolean {
    if (current == null) return false
    if (current.key != candidate.key) return false
    if (current.source.id != candidate.source.id) return false
    if (current.item.id != candidate.item.id) return false
    if (current.item.version != candidate.item.version) return false
    val curTitle = current.title?.id.orEmpty()
    val candTitle = candidate.title?.id.orEmpty()
    if (curTitle != candTitle) return false
    return true
}

/**
 * Fast pre-resolution check in `Library.play()` so clicking the currently playing Entry in the
 * Browse window immediately returns focus to Cinema without firing redundant network/disc probes.
 */
fun isSameEntryAsActiveTarget(
    current: PlaybackTarget?,
    source: SourceInstance,
    entry: Entry,
    explicitStartMs: Long?,
    preferredTitleId: String,
): Boolean {
    if (current == null) return false
    if (explicitStartMs != null) return false
    if (current.source.id != source.id) return false
    if (current.item.id != entry.id) return false
    if (current.item.version != entry.version) return false
    if (preferredTitleId.isNotBlank() && current.title?.id != preferredTitleId) return false
    return true
}

const val DEFAULT_BROWSE_PLACEMENT_OFFSET_DP = 28
const val LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP = 220
const val BILI_RIGHT_BROWSE_PLACEMENT_OFFSET_DP = LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP

/**
 * Pure JVM spatial clearance policy between the Cinema window and the independent Browse window:
 * - When Browse is summoned to the RIGHT of Cinema while browsing a source with a floating left
 *   spatial `Augment` rail (`Kind.BILI` or any source/plugin declaring [hasLeftRail]), widens the
 *   offset to `220 dp` so the `168–196 dp` rail plus its `14 dp` gap never overlaps Cinema's right edge.
 * - All other sources and placements keep `28 dp`.
 */
fun resolveBrowsePlacementOffsetDp(
    placement: BrowsePlacementPreference,
    sourceKind: Kind?,
    hasLeftRail: Boolean = false,
): Int =
    if (placement == BrowsePlacementPreference.RIGHT && (sourceKind == Kind.BILI || hasLeftRail)) {
        LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP
    } else {
        DEFAULT_BROWSE_PLACEMENT_OFFSET_DP
    }

/**
 * Pure JVM guard preventing Emby/Jellyfin Detail Page `ThemeMedia` background music from playing
 * over an active Cinema session in either single-window or dual-window mode.
 */
fun shouldPlayDetailThemeAudio(
    isDetail: Boolean,
    isMediaServer: Boolean,
    themeAudioUrl: String,
    hasActiveCinemaTarget: Boolean,
    userMuted: Boolean,
): Boolean =
    isDetail &&
        isMediaServer &&
        themeAudioUrl.isNotBlank() &&
        !hasActiveCinemaTarget &&
        !userMuted

/**
 * Pure JVM state machine modeling PureVideo's multi-window Cinema + Browse lifecycle.
 * Drives unit tests for every transition: open, auto-hide, on-demand browse summon,
 * hot-swap new video, click same video, user closing Browse via `×`, user closing Cinema
 * via Exit/`Esc`/`×`, Full-Space minimize/restore, and single-window fallback.
 */
class CinemaMultiWindowStateMachine(
    separateCinemaWindow: Boolean = true,
) {
    var separateCinemaWindow: Boolean = separateCinemaWindow
    var browseState: BrowseWindowState = BrowseWindowState.VISIBLE
        private set
    var cinemaState: CinemaWindowLifecycle = CinemaWindowLifecycle.CLOSED
        private set
    var activeTargetKey: String = ""
        private set
    var pendingAutoHideBrowse: Boolean = false
        private set
    var inFullSpace: Boolean = false

    var browseOpenedBesideCinema: Boolean = false
        private set

    fun onPlaybackSelected(
        candidateKey: String,
        isSameAsCurrent: Boolean,
    ): PlaybackSelectionAction {
        if (!separateCinemaWindow) {
            activeTargetKey = candidateKey
            return PlaybackSelectionAction.SINGLE_WINDOW_INLINE
        }
        if (isSameAsCurrent && activeTargetKey.isNotEmpty() && cinemaState != CinemaWindowLifecycle.CLOSED) {
            pendingAutoHideBrowse = true
            return PlaybackSelectionAction.RESUME_SAME_TARGET_HIDE_BROWSE
        }
        activeTargetKey = candidateKey
        pendingAutoHideBrowse = true
        if (cinemaState == CinemaWindowLifecycle.CLOSED) {
            cinemaState = CinemaWindowLifecycle.OPENING
        }
        return PlaybackSelectionAction.OPEN_OR_REUSE_CINEMA_AND_HIDE_BROWSE
    }

    fun onCinemaReady(): CinemaHideBrowseAction {
        cinemaState = CinemaWindowLifecycle.OPEN
        if (!pendingAutoHideBrowse) return CinemaHideBrowseAction.NONE
        pendingAutoHideBrowse = false
        return applyHideBrowse()
    }

    fun consumePendingAutoHideBrowse(): CinemaHideBrowseAction {
        if (!pendingAutoHideBrowse) return CinemaHideBrowseAction.NONE
        pendingAutoHideBrowse = false
        return applyHideBrowse()
    }

    private fun applyHideBrowse(): CinemaHideBrowseAction {
        val action = resolveHideBrowseAction(inFullSpace = inFullSpace, browseState = browseState)
        when (action) {
            CinemaHideBrowseAction.MINIMIZE_BROWSE -> browseState = BrowseWindowState.MINIMIZED
            CinemaHideBrowseAction.CLOSE_BROWSE -> {
                browseState = BrowseWindowState.CLOSED
                browseOpenedBesideCinema = false
            }
            CinemaHideBrowseAction.NONE -> Unit
        }
        return action
    }

    fun toggleBrowseFromCinema(): Pair<CinemaShowBrowseAction, CinemaHideBrowseAction> {
        if (browseState == BrowseWindowState.VISIBLE) {
            return CinemaShowBrowseAction.NONE to applyHideBrowse()
        }
        val show = resolveShowBrowseAction(browseState)
        if (show != CinemaShowBrowseAction.NONE) {
            browseState = BrowseWindowState.VISIBLE
            browseOpenedBesideCinema = true
        }
        return show to CinemaHideBrowseAction.NONE
    }

    fun onUserClosedBrowseBySystem(): Boolean {
        browseState = BrowseWindowState.CLOSED
        browseOpenedBesideCinema = false
        // Cinema MUST keep playing completely uninterrupted when user closes Browse via system ×
        return cinemaState != CinemaWindowLifecycle.CLOSED && activeTargetKey.isNotEmpty()
    }

    fun onBrowseMounted() {
        browseState = BrowseWindowState.VISIBLE
    }

    data class CinemaClosePlan(
        val exitBrowseAction: CinemaExitBrowseAction,
        val showBrowseAction: CinemaShowBrowseAction,
        val shouldReleaseStageToSharedSpace: Boolean,
        val shouldCloseCinemaWindow: Boolean,
    )

    fun onCinemaExitRequested(initiatedBySystemClose: Boolean = false): CinemaClosePlan {
        val exitBrowse =
            resolveCinemaExitBrowseAction(
                browseState = browseState,
                browseOpenedBesideCinema = browseOpenedBesideCinema,
                initiatedBySystemClose = initiatedBySystemClose,
            )
        val showBrowse = resolveShowBrowseAction(browseState)
        if (exitBrowse != CinemaExitBrowseAction.NONE) {
            browseState = BrowseWindowState.VISIBLE
        }
        val needReleaseStage = inFullSpace
        inFullSpace = false
        activeTargetKey = ""
        pendingAutoHideBrowse = false
        browseOpenedBesideCinema = false
        cinemaState = CinemaWindowLifecycle.CLOSED
        return CinemaClosePlan(
            exitBrowseAction = exitBrowse,
            showBrowseAction = showBrowse,
            shouldReleaseStageToSharedSpace = needReleaseStage,
            shouldCloseCinemaWindow = !initiatedBySystemClose,
        )
    }
}

/**
 * Process-wide holder keeping `Library` (and its `Vault`, `Shelf`s, navigation stack, scroll state,
 * loaded pages, and Bilibili interaction cache) alive across `DefaultWindowContainer("PureVideo")`
 * close/reopen cycles in `SHARED_SPACE` with ZERO network reload.
 */
object PureVideoAppStore {
    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var libraryInstance: Library? = null
    @Volatile private var initialLoadStarted: Boolean = false

    fun getOrCreateLibrary(context: Context): Library {
        libraryInstance?.let { return it }
        return synchronized(this) {
            libraryInstance?.let { return@synchronized it }
            Library(context.applicationContext, appScope).also { libraryInstance = it }
        }
    }

    fun peekLibrary(): Library? = libraryInstance

    fun consumeInitialLoad(): Boolean =
        synchronized(this) {
            if (initialLoadStarted) {
                false
            } else {
                initialLoadStarted = true
                true
            }
        }
}

fun isPureVideoPlaybackActive(library: Library? = PureVideoAppStore.peekLibrary()): Boolean =
    library?.target != null || CinemaWindowHub.isCinemaWindowOpen

/**
 * Process-wide reactive bridge coordinating PureVideo's Browse (`PureVideo`) and independent Cinema
 * (`PureVideoCinema`, tag `"primary"`) spatial windows.
 */
object CinemaWindowHub {
    var browseWindowState by mutableStateOf(BrowseWindowState.VISIBLE)
        private set

    var cinemaWindowState by mutableStateOf(CinemaWindowLifecycle.CLOSED)
        private set

    var pendingAutoHideBrowse by mutableStateOf(false)
        private set

    var pendingOpenCinemaSeq by mutableIntStateOf(0)
        private set

    var pendingHideBrowseSeq by mutableIntStateOf(0)
        private set

    var browsePlacement by mutableStateOf(BrowsePlacementPreference.RIGHT)

    fun syncBrowsePlacement(placement: BrowsePlacementPreference) {
        val normalized = BrowsePlacementPreference.fromId(placement.id)
        if (browsePlacement != normalized) {
            browsePlacement = normalized
            Log.i(MULTI_WIN_TAG, "browsePlacement synced -> $normalized")
        }
    }

    @Volatile var preferCenteredBrowse: Boolean = false
        private set

    @Volatile var browseOpenedBesideCinema: Boolean = false
        private set

    val isBrowseVisible: Boolean
        get() = browseWindowState == BrowseWindowState.VISIBLE

    val isCinemaWindowOpen: Boolean
        get() = cinemaWindowState == CinemaWindowLifecycle.OPEN

    private val closeMutex = Mutex()
    @Volatile private var closingCinemaInProgress = false
    @Volatile private var lastCinemaOpenedAtMs = 0L
    @Volatile private var lastExplicitCloseAtMs = 0L
    @Volatile private var activeBrowseActivityToken = 0
    @Volatile private var activeBrowseActivityRef: java.lang.ref.WeakReference<android.app.Activity>? = null

    fun isCurrentlyFullSpace(context: Context): Boolean {
        val sysFull = runCatching { context.getSelfSpaceState() == SpaceState.FULL_SPACE }.getOrDefault(false)
        return sysFull ||
            CinemaEnvironmentState.activeStageKind != ActiveStageKind.NONE ||
            CinemaEnvironmentState.target.mode != CinemaEnvMode.PASSTHROUGH
    }

    fun isActiveBrowseToken(activityToken: Int): Boolean =
        activeBrowseActivityToken == 0 || activeBrowseActivityToken == activityToken

    fun onBrowseActivityCreated(activity: android.app.Activity) {
        val token = System.identityHashCode(activity)
        val previous = activeBrowseActivityRef?.get()
        if (previous != null && previous !== activity && !previous.isFinishing && !previous.isDestroyed) {
            Log.w(
                MULTI_WIN_TAG,
                "Finishing stale duplicate LaunchActivity token=${System.identityHashCode(previous)} in favor of token=$token",
            )
            runCatching { previous.finishAndRemoveTask() }
        }
        activeBrowseActivityToken = token
        activeBrowseActivityRef = java.lang.ref.WeakReference(activity)
        browseWindowState = BrowseWindowState.VISIBLE
        Log.i(MULTI_WIN_TAG, "Browse activity created token=$token -> state=$browseWindowState")
    }

    fun onBrowseActivityCreated(activityToken: Int) {
        activeBrowseActivityToken = activityToken
        browseWindowState = BrowseWindowState.VISIBLE
        Log.i(MULTI_WIN_TAG, "Browse activity created token=$activityToken -> state=$browseWindowState")
    }

    fun onBrowseWindowMounted() {
        browseWindowState = BrowseWindowState.VISIBLE
        Log.i(MULTI_WIN_TAG, "Browse window mounted -> state=$browseWindowState")
    }

    fun onBrowseActivityFinishing(activityToken: Int) {
        if (activeBrowseActivityToken != 0 && activityToken != activeBrowseActivityToken) {
            Log.i(
                MULTI_WIN_TAG,
                "Browse activity finishing ignored (stale token=$activityToken vs active=$activeBrowseActivityToken)",
            )
            return
        }
        activeBrowseActivityToken = 0
        activeBrowseActivityRef = null
        browseWindowState = BrowseWindowState.CLOSED
        browseOpenedBesideCinema = false
        Log.i(
            MULTI_WIN_TAG,
            "Browse activity finishing token=$activityToken -> state=$browseWindowState (cinema=$cinemaWindowState)",
        )
    }

    fun onNewTargetReadyForDualWindow(target: PlaybackTarget) {
        closingCinemaInProgress = false
        pendingAutoHideBrowse = true
        if (cinemaWindowState == CinemaWindowLifecycle.CLOSED) {
            cinemaWindowState = CinemaWindowLifecycle.OPENING
        }
        pendingOpenCinemaSeq++
        Log.i(
            MULTI_WIN_TAG,
            "onNewTargetReadyForDualWindow key=${target.key} name=${target.item.name} " +
                "cinemaState=$cinemaWindowState browseState=$browseWindowState seq=$pendingOpenCinemaSeq",
        )
    }

    fun onSameTargetSelectedInDualWindow() {
        if (cinemaWindowState == CinemaWindowLifecycle.CLOSED) {
            pendingOpenCinemaSeq++
        }
        pendingAutoHideBrowse = true
        pendingHideBrowseSeq++
        Log.i(
            MULTI_WIN_TAG,
            "onSameTargetSelectedInDualWindow -> refocus Cinema & hide Browse (seq=$pendingHideBrowseSeq)",
        )
    }

    fun openOrFocusCinemaWindow(
        context: Context,
        navigator: SpatialNavigator?,
        reason: String,
    ) {
        lastCinemaOpenedAtMs = SystemClock.elapsedRealtime()
        Log.i(
            MULTI_WIN_TAG,
            "openWindowContainer($CINEMA_WINDOW_ID, tag=$CINEMA_WINDOW_TAG) reason=$reason",
        )
        runCatching {
            if (navigator != null) {
                navigator.openWindowContainer(CINEMA_WINDOW_ID, CINEMA_WINDOW_TAG)
            } else {
                context.applicationContext.openSpatialWindowContainer(
                    id = CINEMA_WINDOW_ID,
                    tag = CINEMA_WINDOW_TAG,
                )
            }
        }.onFailure { err ->
            Log.w(MULTI_WIN_TAG, "openWindowContainer($CINEMA_WINDOW_ID) failed", err)
        }
    }

    fun onCinemaWindowMounted(context: Context, navigator: SpatialNavigator) {
        cinemaWindowState = CinemaWindowLifecycle.OPEN
        Log.i(
            MULTI_WIN_TAG,
            "Cinema window mounted -> pendingAutoHideBrowse=$pendingAutoHideBrowse browseState=$browseWindowState",
        )
        if (pendingAutoHideBrowse) {
            pendingAutoHideBrowse = false
            PureVideoAppStore.appScope.launch {
                // Brief settle window so Cinema frame is visible before Browse hides (zero empty-space flash).
                // If Cinema is entering FULL_SPACE (saved Dimmed / Pure Black), wait briefly for openStage
                // so Browse hides via minimizeWindowContainer cleanly inside FULL_SPACE.
                delay(120L)
                if (CinemaEnvironmentState.target.mode != CinemaEnvMode.PASSTHROUGH) {
                    var waited = 0L
                    while (
                        waited < 280L &&
                            runCatching { context.getSelfSpaceState() != SpaceState.FULL_SPACE }
                                .getOrDefault(false)
                    ) {
                        delay(40L)
                        waited += 40L
                    }
                }
                if (cinemaWindowState == CinemaWindowLifecycle.OPEN && !closingCinemaInProgress) {
                    hideBrowseWindow(context, navigator, reason = "cinema-ready-auto-hide")
                }
            }
        }
    }

    fun onHotSwapInOpenCinema(context: Context, navigator: SpatialNavigator) {
        if (!pendingAutoHideBrowse) return
        pendingAutoHideBrowse = false
        PureVideoAppStore.appScope.launch {
            delay(80L)
            if (cinemaWindowState == CinemaWindowLifecycle.OPEN && !closingCinemaInProgress) {
                hideBrowseWindow(context, navigator, reason = "hot-swap-auto-hide")
            }
        }
    }

    fun hideBrowseWindow(
        context: Context,
        navigator: SpatialNavigator? = null,
        reason: String,
    ) {
        val fullSpace = isCurrentlyFullSpace(context)
        val action = resolveHideBrowseAction(inFullSpace = fullSpace, browseState = browseWindowState)
        Log.i(
            MULTI_WIN_TAG,
            "hideBrowseWindow reason=$reason fullSpace=$fullSpace browseState=$browseWindowState -> action=$action",
        )
        when (action) {
            CinemaHideBrowseAction.NONE -> Unit
            CinemaHideBrowseAction.MINIMIZE_BROWSE -> {
                val ok =
                    runCatching {
                        if (navigator != null) {
                            navigator.minimizeWindowContainer(BROWSE_WINDOW_ID)
                        } else {
                            context.applicationContext.minimizeSpatialWindowContainer(BROWSE_WINDOW_ID)
                        }
                    }.getOrDefault(false)
                Log.i(MULTI_WIN_TAG, "minimizeWindowContainer($BROWSE_WINDOW_ID) -> $ok")
                if (ok) {
                    browseWindowState = BrowseWindowState.MINIMIZED
                } else {
                    // Fallback: if runtime rejected minimize, close cleanly so screen stays pure single-window
                    runCatching {
                        if (navigator != null) {
                            navigator.closeWindowContainer(BROWSE_WINDOW_ID)
                        } else {
                            context.applicationContext.closeSpatialWindowContainer(BROWSE_WINDOW_ID)
                        }
                    }
                    browseWindowState = BrowseWindowState.CLOSED
                    Log.i(MULTI_WIN_TAG, "minimize fallback -> closeWindowContainer($BROWSE_WINDOW_ID)")
                }
            }
            CinemaHideBrowseAction.CLOSE_BROWSE -> {
                // Close ALL Browse containers regardless of tag (covers both initial launcher tag=null
                // and reopened tag="primary") so zero hidden/duplicate PureVideo windows can accumulate.
                runCatching {
                    if (navigator != null) {
                        navigator.closeWindowContainer(BROWSE_WINDOW_ID)
                    } else {
                        context.applicationContext.closeSpatialWindowContainer(BROWSE_WINDOW_ID)
                    }
                }.onFailure { err ->
                    Log.w(MULTI_WIN_TAG, "closeWindowContainer($BROWSE_WINDOW_ID) failed", err)
                }
                browseWindowState = BrowseWindowState.CLOSED
                browseOpenedBesideCinema = false
            }
        }
    }

    fun showBrowseWindow(
        context: Context,
        navigator: SpatialNavigator? = null,
        reason: String,
        centered: Boolean = false,
    ) {
        preferCenteredBrowse = centered
        val action = resolveShowBrowseAction(browseWindowState)
        val fullSpace = isCurrentlyFullSpace(context)
        Log.i(
            MULTI_WIN_TAG,
            "showBrowseWindow reason=$reason centered=$centered fullSpace=$fullSpace browseState=$browseWindowState -> action=$action",
        )
        when (action) {
            CinemaShowBrowseAction.NONE -> Unit
            CinemaShowBrowseAction.RESTORE_BROWSE -> {
                val ok =
                    if (fullSpace) {
                        runCatching {
                            if (navigator != null) {
                                navigator.restoreWindowContainer(BROWSE_WINDOW_ID)
                            } else {
                                context.applicationContext.restoreSpatialWindowContainer(BROWSE_WINDOW_ID)
                            }
                        }.getOrDefault(false)
                    } else {
                        false
                    }
                Log.i(MULTI_WIN_TAG, "restoreWindowContainer($BROWSE_WINDOW_ID) -> $ok (fullSpace=$fullSpace)")
                if (ok) {
                    browseWindowState = BrowseWindowState.VISIBLE
                    if (!centered) browseOpenedBesideCinema = true
                } else {
                    // Close any stale minimized container BEFORE opening a replacement so zero zombies remain.
                    runCatching {
                        if (navigator != null) navigator.closeWindowContainer(BROWSE_WINDOW_ID)
                        else context.applicationContext.closeSpatialWindowContainer(BROWSE_WINDOW_ID)
                    }
                    browseWindowState = BrowseWindowState.CLOSED
                    Log.i(MULTI_WIN_TAG, "restore unavailable -> closed stale & opening($BROWSE_WINDOW_ID, tag=$BROWSE_WINDOW_TAG)")
                    openBrowseWindowDirect(context, navigator, centered = centered)
                }
            }
            CinemaShowBrowseAction.OPEN_BROWSE -> {
                openBrowseWindowDirect(context, navigator, centered = centered)
            }
        }
    }

    private fun openBrowseWindowDirect(
        context: Context,
        navigator: SpatialNavigator?,
        centered: Boolean = false,
    ) {
        preferCenteredBrowse = centered
        runCatching {
            // Always pass BROWSE_WINDOW_TAG ("primary") so PICO OS 6 operates in REUSE mode
            // and never spawns duplicate PureVideo windows on concurrent or rapid reopen calls.
            if (navigator != null) {
                navigator.openWindowContainer(BROWSE_WINDOW_ID, BROWSE_WINDOW_TAG)
            } else {
                context.applicationContext.openSpatialWindowContainer(BROWSE_WINDOW_ID, BROWSE_WINDOW_TAG)
            }
            browseWindowState = BrowseWindowState.VISIBLE
            browseOpenedBesideCinema = !centered
        }.onFailure { err ->
            Log.w(MULTI_WIN_TAG, "openWindowContainer($BROWSE_WINDOW_ID, tag=$BROWSE_WINDOW_TAG) failed", err)
        }
    }

    fun toggleBrowseWindowFromCinema(context: Context, navigator: SpatialNavigator) {
        if (browseWindowState == BrowseWindowState.VISIBLE) {
            hideBrowseWindow(context, navigator, reason = "cinema-toggle-collapse")
        } else {
            showBrowseWindow(context, navigator, reason = "cinema-toggle-expand")
        }
    }

    fun returnToCinemaFromBrowse(context: Context, navigator: SpatialNavigator) {
        val l = PureVideoAppStore.peekLibrary()
        if (l?.target == null) return
        openOrFocusCinemaWindow(context, navigator, reason = "browse-now-playing-banner")
        PureVideoAppStore.appScope.launch {
            delay(80L)
            hideBrowseWindow(context, navigator, reason = "browse-now-playing-return")
        }
    }

    /**
     * Ordered teardown for in-app Cinema close (bottom bar close, BackHandler, Esc):
     * 1. Release Pure Black / Dimmed Stage and verify `SpaceState.SHARED_SPACE` (while Cinema is still alive);
     * 2. Bring Browse back DEAD-CENTER (`Placement.none()`) — reopening centered if it was previously
     *    placed off to the right of Cinema, so the user never ends up staring at an empty wall;
     * 3. Clear `l.target = null` (saves progress & releases ExoPlayer/MVC);
     * 4. Close the `PureVideoCinema` window.
     */
    fun requestCloseCinema(
        context: Context,
        l: Library,
        navigator: SpatialNavigator?,
        reason: String,
    ) {
        if (!l.activePlaybackUsesSeparateWindow) {
            l.target = null
            return
        }
        val appCtx = context.applicationContext
        PureVideoAppStore.appScope.launch {
            closeMutex.withLock {
                if (closingCinemaInProgress) return@withLock
                closingCinemaInProgress = true
                lastExplicitCloseAtMs = SystemClock.elapsedRealtime()
                try {
                    val exitAction =
                        resolveCinemaExitBrowseAction(
                            browseState = browseWindowState,
                            browseOpenedBesideCinema = browseOpenedBesideCinema,
                            initiatedBySystemClose = false,
                        )
                    Log.i(
                        MULTI_WIN_TAG,
                        "requestCloseCinema reason=$reason browseState=$browseWindowState " +
                            "besideCinema=$browseOpenedBesideCinema -> exitBrowse=$exitAction",
                    )
                    pendingAutoHideBrowse = false
                    // Step 1: Release single Stage first and verify SpaceState.SHARED_SPACE (no redundant sweep)
                    CinemaEnvironmentState.clear()
                    CinemaEnvironmentState.publishTarget(CinemaEnvTarget.Off)
                    closeCinemaStageAndVerifySharedSpace(appCtx, navigator)

                    // Step 2: Bring Browse back dead-center BEFORE closing Cinema (app never hits 0 windows)
                    when (exitAction) {
                        CinemaExitBrowseAction.OPEN_BROWSE_CENTERED -> {
                            openBrowseWindowDirect(appCtx, navigator, centered = true)
                        }
                        CinemaExitBrowseAction.REOPEN_BROWSE_CENTERED,
                        CinemaExitBrowseAction.RESTORE_BROWSE -> {
                            val closingToken = activeBrowseActivityToken
                            runCatching {
                                if (navigator != null) navigator.closeWindowContainer(BROWSE_WINDOW_ID)
                                else appCtx.closeSpatialWindowContainer(BROWSE_WINDOW_ID)
                            }
                            browseWindowState = BrowseWindowState.CLOSED
                            browseOpenedBesideCinema = false
                            // Wait for PICO OS 6's ~320ms async close animation to finish destroying the
                            // old off-center PureVideo:primary container before reopening tag="primary",
                            // otherwise reuse-mode open would attach to the closing container!
                            if (closingToken != 0) {
                                var waited = 0L
                                while (waited < 700L && activeBrowseActivityToken == closingToken) {
                                    delay(35L)
                                    waited += 35L
                                }
                            }
                            delay(60L)
                            openBrowseWindowDirect(appCtx, navigator, centered = true)
                        }
                        CinemaExitBrowseAction.NONE -> Unit
                    }
                    // Wait until the new centered Browse LaunchActivity is actually created before
                    // closing Cinema so the app never transiently hits 0 windows.
                    var openWaited = 0L
                    while (openWaited < 500L && activeBrowseActivityToken == 0) {
                        delay(30L)
                        openWaited += 30L
                    }
                    delay(80L)

                    // Step 3: Clear target (triggers Cinema onDispose -> save progress + release player)
                    l.target = null
                    // Step 4: Close Cinema window container
                    cinemaWindowState = CinemaWindowLifecycle.CLOSED
                    runCatching {
                        if (navigator != null) {
                            navigator.closeWindowContainer(CINEMA_WINDOW_ID, CINEMA_WINDOW_TAG)
                        } else {
                            appCtx.closeSpatialWindowContainer(CINEMA_WINDOW_ID, CINEMA_WINDOW_TAG)
                        }
                    }.onFailure { err ->
                        Log.w(MULTI_WIN_TAG, "closeWindowContainer($CINEMA_WINDOW_ID) failed", err)
                    }
                    preferCenteredBrowse = false
                    browseOpenedBesideCinema = false
                    lastExplicitCloseAtMs = SystemClock.elapsedRealtime()
                    Log.i(MULTI_WIN_TAG, "requestCloseCinema complete reason=$reason")
                } finally {
                    closingCinemaInProgress = false
                }
            }
        }
    }

    /**
     * Teardown hook invoked when the user closes `CinemaWindowActivity` directly via PICO OS 6
     * system CaptionBar `×`. Runs on process-wide `appScope` with `NonCancellable` so Browse
     * restoration and Stage → `SHARED_SPACE` cleanup ALWAYS finish after Activity destruction.
     */
    fun onCinemaActivityFinishing(appContext: Context) {
        val appCtx = appContext.applicationContext
        val sinceExplicit = SystemClock.elapsedRealtime() - lastExplicitCloseAtMs
        if (closingCinemaInProgress || sinceExplicit in 0L..2_000L) {
            cinemaWindowState = CinemaWindowLifecycle.CLOSED
            Log.i(MULTI_WIN_TAG, "onCinemaActivityFinishing skipped (handled by explicit close ${sinceExplicit}ms ago)")
            return
        }
        PureVideoAppStore.appScope.launch {
            withContext(NonCancellable) {
                closeMutex.withLock {
                    if (closingCinemaInProgress || (SystemClock.elapsedRealtime() - lastExplicitCloseAtMs) in 0L..2_000L) {
                        cinemaWindowState = CinemaWindowLifecycle.CLOSED
                        return@withLock
                    }
                    closingCinemaInProgress = true
                    try {
                        Log.i(
                            MULTI_WIN_TAG,
                            "onCinemaActivityFinishing (system ×) browseState=$browseWindowState",
                        )
                        pendingAutoHideBrowse = false
                        cinemaWindowState = CinemaWindowLifecycle.CLOSED
                        PureVideoAppStore.peekLibrary()?.let { lib ->
                            if (lib.target != null) {
                                lib.target = null
                            }
                        }
                        // Step 1: Reopen Browse window centered so user smoothly returns to library
                        // (Wait for any in-flight Browse close animation if activeBrowseActivityToken is
                        // still tearing down, then open single reuse-tagged Browse window.)
                        showBrowseWindow(appCtx, navigator = null, reason = "cinema-system-close-restore", centered = true)
                        var openWaited = 0L
                        while (openWaited < 450L && activeBrowseActivityToken == 0) {
                            delay(30L)
                            openWaited += 30L
                        }
                        delay(80L)
                        // Step 2: Release single Stage & guarantee SpaceState.SHARED_SPACE
                        CinemaEnvironmentState.clear()
                        CinemaEnvironmentState.publishTarget(CinemaEnvTarget.Off)
                        closeCinemaStageAndVerifySharedSpace(appCtx, navigator = null)
                        preferCenteredBrowse = false
                        browseOpenedBesideCinema = false
                    } finally {
                        closingCinemaInProgress = false
                    }
                }
            }
        }
    }
}

/**
 * Root composable for the independent Cinema window (`WindowContainer(id = "PureVideoCinema")`).
 *
 * Architectural benefits over single-window mode:
 * - Permanently `enableMaterialBackground = false` (zero Browse<->Player material flicker).
 * - Permanently `UniformResizable` (only transiently unlocked when video aspect ratio changes).
 * - Hosts the single app-wide [CinemaEnvironmentStageController] while dual-window mode is active.
 * - Routes keyboard shortcuts into isolated [WINDOW_SCOPE_CINEMA].
 */
@Composable
fun WindowContainerScope.CinemaWindowRoot() {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val navigator = LocalSpatialNavigator.current
    val paramsUpdater = LocalWindowContainerParamsUpdater.current
    val l = remember { PureVideoAppStore.getOrCreateLibrary(ctx) }
    val t = l.target

    DisposableEffect(Unit) {
        CinemaWindowHub.onCinemaWindowMounted(ctx, navigator)
        onDispose {
            // If CinemaWindowRoot leaves composition without target cleared (e.g. abrupt destroy),
            // CinemaWindowActivity.onDestroy also runs onCinemaActivityFinishing() under mutex.
            Log.i(MULTI_WIN_TAG, "CinemaWindowRoot disposed")
        }
    }

    // Whenever a new video is hot-swapped while Cinema window is already open, collapse Browse again
    LaunchedEffect(t?.key, CinemaWindowHub.pendingAutoHideBrowse) {
        if (t != null && CinemaWindowHub.pendingAutoHideBrowse) {
            CinemaWindowHub.onHotSwapInOpenCinema(ctx, navigator)
        }
    }

    // If user clicked the exact same currently-playing video from Browse, collapse Browse smoothly
    LaunchedEffect(CinemaWindowHub.pendingHideBrowseSeq) {
        if (CinemaWindowHub.pendingHideBrowseSeq > 0 && t != null) {
            CinemaWindowHub.onHotSwapInOpenCinema(ctx, navigator)
        }
    }

    // Guarantee Cinema window never shows a frosted material background
    LaunchedEffect(Unit) {
        runCatching { paramsUpdater.toggleMaterialBackground(false) }
    }

    // Sync system CaptionBar visibility cleanly with player controls
    var lastAppliedCaptionBarType by remember { mutableStateOf<CaptionBarType?>(null) }
    LaunchedEffect(l.playerControlsVisible) {
        val targetCaptionBar =
            if (l.playerControlsVisible) CaptionBarType.Default
            else CaptionBarType.AutomaticHide
        if (lastAppliedCaptionBarType != targetCaptionBar) {
            runCatching { paramsUpdater.setCaptionBarType(targetCaptionBar) }
            lastAppliedCaptionBarType = targetCaptionBar
        }
    }

    // Aspect-aware Cinema window sizing (unlock -> resize -> converge -> re-lock UniformResizable)
    var appliedResizeLock by remember { mutableStateOf<WindowResizeLockMode?>(null) }
    var lastAppliedResize by remember { mutableIntStateOf(l.resize) }
    var hasInitializedSize by remember { mutableStateOf(false) }
    var actualWindowW by remember { mutableIntStateOf(0) }
    var actualWindowH by remember { mutableIntStateOf(0) }
    val latestActualW by rememberUpdatedState(actualWindowW)
    val latestActualH by rememberUpdatedState(actualWindowH)

    suspend fun applyCinemaResizeLock(mode: WindowResizeLockMode, reason: String) {
        if (appliedResizeLock == mode) return
        val restriction =
            if (mode == WindowResizeLockMode.UNIFORM) ContainerResizeRestriction.UniformResizable
            else ContainerResizeRestriction.NonUniformResizable
        runCatching { paramsUpdater.setResizeRestriction(restriction) }
        appliedResizeLock = mode
        Log.i(
            "PureVideoWindow",
            "CinemaWindow ResizeRestriction -> $restriction ($reason, actual=${latestActualW}x${latestActualH}dp)",
        )
    }

    LaunchedEffect(t?.key, l.resize, l.playerVideoAspect, l.playerGlowMarginDp) {
        if (t == null) return@LaunchedEffect
        val targetSize =
            computeTargetPlayerWindowSize(
                preferredWidthDp = l.screenWidthDp,
                videoAspect = l.playerVideoAspect,
                glowMarginDp = l.playerGlowMarginDp,
            )
        val forcePreset = l.resize != lastAppliedResize
        lastAppliedResize = l.resize
        if (hasInitializedSize && !forcePreset) {
            delay(55L)
        }
        hasInitializedSize = true

        val curW = latestActualW
        val curH = latestActualH
        val plan =
            resolveWindowResizePlan(
                isPlayer = true,
                shouldApply = true,
                forcePreset = forcePreset,
                returningToBrowse = false,
                actualWidthDp = curW,
                actualHeightDp = curH,
                targetWidthDp = targetSize.widthDp,
                targetHeightDp = targetSize.heightDp,
                currentLockMode = appliedResizeLock,
            )

        if (plan.shouldResize) {
            if (plan.unlockBeforeResize) {
                applyCinemaResizeLock(WindowResizeLockMode.NON_UNIFORM, "cinema-unlock-before-resize")
                if (plan.unlockSettleDelayMs > 0L) delay(plan.unlockSettleDelayMs)
            }
            val widthPx = with(density) { targetSize.widthDp.dp.roundToPx() }
            val heightPx = with(density) { targetSize.heightDp.dp.roundToPx() }
            l.lastProgrammaticResizeAtMs = SystemClock.elapsedRealtime()
            l.lastRequestedWindowW = targetSize.widthDp
            l.lastRequestedWindowH = targetSize.heightDp
            Log.i(
                "PureVideoWindow",
                "CinemaWindow Resize request: actual=${curW}x${curH}dp -> target=${targetSize.widthDp}x${targetSize.heightDp}dp " +
                    "(${widthPx}x${heightPx}px, aspect=${"%.2f".format(l.playerVideoAspect)}, force=$forcePreset)",
            )
            runCatching {
                SpatialContainerUtils.resizeCurrentWindowContainer(ctx, widthPx, heightPx)
            }
            withTimeoutOrNull(220L) {
                snapshotFlow {
                    hasWindowResizeConverged(
                        actualWindowW,
                        actualWindowH,
                        targetSize.widthDp,
                        targetSize.heightDp,
                    )
                }.first { it }
            }
            var settledW = actualWindowW
            var settledH = actualWindowH
            if (!hasWindowResizeConverged(settledW, settledH, targetSize.widthDp, targetSize.heightDp)) {
                Log.i(
                    "PureVideoWindow",
                    "CinemaWindow Resize retry: actual=${settledW}x${settledH}dp vs target=${targetSize.widthDp}x${targetSize.heightDp}dp " +
                        "(aspect=${"%.2f".format(l.playerVideoAspect)})",
                )
                l.lastProgrammaticResizeAtMs = SystemClock.elapsedRealtime()
                runCatching {
                    SpatialContainerUtils.resizeCurrentWindowContainer(ctx, widthPx, heightPx)
                }
                withTimeoutOrNull(180L) {
                    snapshotFlow {
                        hasWindowResizeConverged(
                            actualWindowW,
                            actualWindowH,
                            targetSize.widthDp,
                            targetSize.heightDp,
                        )
                    }.first { it }
                }
                settledW = actualWindowW
                settledH = actualWindowH
            }
            Log.i(
                "PureVideoWindow",
                "CinemaWindow Resize settled: actual=${settledW}x${settledH}dp vs target=${targetSize.widthDp}x${targetSize.heightDp}dp " +
                    "(aspect=${"%.2f".format(l.playerVideoAspect)}, " +
                    "converged=${hasWindowResizeConverged(settledW, settledH, targetSize.widthDp, targetSize.heightDp)})",
            )
        }
        applyCinemaResizeLock(
            plan.finalLockMode,
            if (plan.shouldResize) "cinema-post-resize" else "cinema-already-matched",
        )
    }

    // Host the single app-wide Stage controller inside the Cinema window when dual-window playback is active
    if (l.activePlaybackUsesSeparateWindow) {
        CinemaEnvironmentStageController()
    }

    CompositionLocalProvider(LocalWindowShortcutScope provides WINDOW_SCOPE_CINEMA) {
        BoxWithConstraints(
            Modifier.windowConstraints(
                    minWidth = 480.dp,
                    maxWidth = 2700.dp,
                    minHeight = 320.dp,
                    maxHeight = 1800.dp,
                )
                .fillMaxSize()
        ) {
            actualWindowW = maxWidth.value.roundToInt()
            actualWindowH = maxHeight.value.roundToInt()
            if (t != null) {
                key(t) { Cinema(l, t) }
            }
        }
    }
}

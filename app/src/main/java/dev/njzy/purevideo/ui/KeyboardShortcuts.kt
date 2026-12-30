package dev.njzy.purevideo.ui

import android.util.Log
import android.view.KeyEvent
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.NavigationNode
import dev.njzy.purevideo.core.model.PLAYBACK_SPEED_PRESETS
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.model.sanitizePlaybackSpeed
import kotlin.math.roundToInt

/**
 * Canonical Android KeyEvent keycodes mirrored as pure Kotlin compile-time constants so all
 * shortcut routing, modifier checks, repeat filtering, and IME isolation rules run cleanly
 * on pure JVM unit tests without Robolectric or android.jar stubs.
 */
object ShortcutKeyCodes {
    const val DPAD_UP = 19
    const val DPAD_DOWN = 20
    const val DPAD_LEFT = 21
    const val DPAD_RIGHT = 22
    const val DPAD_CENTER = 23
    const val F = 34
    const val K = 39
    const val M = 41
    const val N = 42
    const val P = 44
    const val R = 46
    const val SPACE = 62
    const val ENTER = 66
    const val LEFT_BRACKET = 71
    const val RIGHT_BRACKET = 72
    const val SLASH = 76
    const val MEDIA_PLAY_PAUSE = 85
    const val MEDIA_NEXT = 87
    const val MEDIA_PREVIOUS = 88
    const val MEDIA_REWIND = 89
    const val MEDIA_FAST_FORWARD = 90
    const val PAGE_UP = 92
    const val PAGE_DOWN = 93
    const val ESCAPE = 111
    const val MEDIA_PLAY = 126
    const val MEDIA_PAUSE = 127
    const val F5 = 135
    const val NUMPAD_ENTER = 160
}

/** Platform-agnostic key input snapshot for pure JVM shortcut resolution. */
data class ShortcutKeyInput(
    val keyCode: Int,
    val isActionDown: Boolean,
    val repeatCount: Int = 0,
    val shiftPressed: Boolean = false,
    val ctrlPressed: Boolean = false,
    val metaPressed: Boolean = false,
    val altPressed: Boolean = false,
) {
    val hasCommandModifier: Boolean
        get() = ctrlPressed || metaPressed

    val hasNoPrimaryModifiers: Boolean
        get() = !ctrlPressed && !metaPressed && !altPressed

    val hasNoModifiers: Boolean
        get() = !shiftPressed && !ctrlPressed && !metaPressed && !altPressed
}

fun KeyEvent.toShortcutKeyInput(): ShortcutKeyInput =
    ShortcutKeyInput(
        keyCode = keyCode,
        isActionDown = action == KeyEvent.ACTION_DOWN,
        repeatCount = repeatCount,
        shiftPressed = isShiftPressed,
        ctrlPressed = isCtrlPressed,
        metaPressed = isMetaPressed,
        altPressed = isAltPressed,
    )

// ---------------------------------------------------------------------------
// Player (Cinema) shortcuts — unified across 2D ExoPlayer and 3D MVC engines
// ---------------------------------------------------------------------------

const val PLAYER_SHORTCUT_SEEK_STEP_MS = 10_000L
const val PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS = 30_000L

sealed class PlayerShortcutAction {
    data object TogglePlayPause : PlayerShortcutAction()
    data object Play : PlayerShortcutAction()
    data object Pause : PlayerShortcutAction()
    data class SeekRelative(val deltaMs: Long) : PlayerShortcutAction()
    data class VolumeStep(val delta: Int) : PlayerShortcutAction()
    data object ToggleMute : PlayerShortcutAction()
    data class SpeedStep(val delta: Int) : PlayerShortcutAction()
    data object PreviousEpisode : PlayerShortcutAction()
    data object NextEpisode : PlayerShortcutAction()
    data object Escape : PlayerShortcutAction()
}

enum class PlayerEscapeStep {
    DISMISS_ERROR,
    CLOSE_BOTTOM_POPOVER,
    CLOSE_RIGHT_PANEL,
    CLOSE_LEFT_PANEL,
    UNLOCK_CONTROLS,
    CANCEL_RETRY_AND_EXIT,
    EXIT_PLAYER,
}

data class PlayerShortcutContext(
    val isTextInputFocused: Boolean = false,
    val hasErrorDialog: Boolean = false,
    val hasBottomPopover: Boolean = false,
    val hasRightPanel: Boolean = false,
    val hasLeftPanel: Boolean = false,
    val isLocked: Boolean = false,
    val isRetrying: Boolean = false,
)

fun resolvePlayerEscapeStep(ctx: PlayerShortcutContext): PlayerEscapeStep =
    when {
        ctx.hasErrorDialog -> PlayerEscapeStep.DISMISS_ERROR
        ctx.hasBottomPopover -> PlayerEscapeStep.CLOSE_BOTTOM_POPOVER
        ctx.hasRightPanel -> PlayerEscapeStep.CLOSE_RIGHT_PANEL
        ctx.hasLeftPanel -> PlayerEscapeStep.CLOSE_LEFT_PANEL
        ctx.isLocked -> PlayerEscapeStep.UNLOCK_CONTROLS
        ctx.isRetrying -> PlayerEscapeStep.CANCEL_RETRY_AND_EXIT
        else -> PlayerEscapeStep.EXIT_PLAYER
    }

/**
 * Pure JVM mapper for Cinema keyboard / remote shortcuts.
 * - Ignores `repeatCount > 0` for discrete toggles (`Space`, `Enter`, `M`, `P`, `N`, `[`, `]`, `Esc`).
 * - Allows continuous repeats for seek (`←`/`→`, `Rewind`/`FastForward`) and volume (`↑`/`↓`).
 * - Respects `isTextInputFocused` strictly (only `Esc` may pass when typing).
 */
fun mapPlayerShortcut(
    input: ShortcutKeyInput,
    ctx: PlayerShortcutContext = PlayerShortcutContext(),
): PlayerShortcutAction? {
    if (!input.isActionDown) return null

    if (input.keyCode == ShortcutKeyCodes.ESCAPE) {
        if (!input.hasNoPrimaryModifiers || input.repeatCount > 0) return null
        return PlayerShortcutAction.Escape
    }

    if (ctx.isTextInputFocused || ctx.hasErrorDialog) return null
    if (!input.hasNoPrimaryModifiers) return null

    return when (input.keyCode) {
        ShortcutKeyCodes.SPACE,
        ShortcutKeyCodes.ENTER,
        ShortcutKeyCodes.NUMPAD_ENTER,
        ShortcutKeyCodes.DPAD_CENTER,
        ShortcutKeyCodes.MEDIA_PLAY_PAUSE ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.TogglePlayPause

        ShortcutKeyCodes.MEDIA_PLAY ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.Play

        ShortcutKeyCodes.MEDIA_PAUSE ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.Pause

        ShortcutKeyCodes.DPAD_LEFT,
        ShortcutKeyCodes.MEDIA_REWIND ->
            PlayerShortcutAction.SeekRelative(
                if (input.shiftPressed) -PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS
                else -PLAYER_SHORTCUT_SEEK_STEP_MS
            )

        ShortcutKeyCodes.DPAD_RIGHT,
        ShortcutKeyCodes.MEDIA_FAST_FORWARD ->
            PlayerShortcutAction.SeekRelative(
                if (input.shiftPressed) PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS
                else PLAYER_SHORTCUT_SEEK_STEP_MS
            )

        ShortcutKeyCodes.DPAD_UP -> PlayerShortcutAction.VolumeStep(+1)
        ShortcutKeyCodes.DPAD_DOWN -> PlayerShortcutAction.VolumeStep(-1)

        ShortcutKeyCodes.M ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.ToggleMute

        ShortcutKeyCodes.LEFT_BRACKET ->
            if (input.shiftPressed || input.repeatCount > 0) null
            else PlayerShortcutAction.SpeedStep(-1)

        ShortcutKeyCodes.RIGHT_BRACKET ->
            if (input.shiftPressed || input.repeatCount > 0) null
            else PlayerShortcutAction.SpeedStep(+1)

        ShortcutKeyCodes.P,
        ShortcutKeyCodes.MEDIA_PREVIOUS ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.PreviousEpisode

        ShortcutKeyCodes.N,
        ShortcutKeyCodes.MEDIA_NEXT ->
            if (input.repeatCount > 0) null else PlayerShortcutAction.NextEpisode

        else -> null
    }
}

/**
 * Steps playback speed across [presets] (`[0.75, 1.0, 1.25, 1.5, 2.0]`) with clean lower/upper clamping.
 */
fun stepPlaybackSpeed(
    currentSpeed: Float,
    delta: Int,
    presets: List<Float> = PLAYBACK_SPEED_PRESETS,
): Float {
    val cur = sanitizePlaybackSpeed(currentSpeed)
    if (presets.isEmpty() || delta == 0) return cur
    val sorted = presets.sorted()
    return if (delta > 0) {
        sorted.firstOrNull { it > cur + 0.01f } ?: sorted.last()
    } else {
        sorted.lastOrNull { it < cur - 0.01f } ?: sorted.first()
    }
}

fun formatShortcutSpeedLabel(speed: Float): String {
    val s = sanitizePlaybackSpeed(speed)
    return if (kotlin.math.abs(s - 1f) < 0.01f) "1.0×"
    else if (kotlin.math.abs(s - s.roundToInt()) < 0.01f) "${s.roundToInt()}.0×"
    else "${s}×"
}

// ---------------------------------------------------------------------------
// Browse (Media Library) lightweight shortcuts — zero card layout impact
// ---------------------------------------------------------------------------

const val BROWSE_LINE_SCROLL_PX = 280f
const val BROWSE_MIN_PAGE_SCROLL_PX = 520f

private val TEXT_INPUT_SHEETS =
    setOf("搜索", "打开链接", "SMB", "Emby", "Jellyfin", "WebDAV", "扫码登录", "插件管理", "插件登录")

fun isTextInputSheet(sheet: String): Boolean = sheet in TEXT_INPUT_SHEETS

sealed class BrowseShortcutAction {
    data object ScrollUp : BrowseShortcutAction()
    data object ScrollDown : BrowseShortcutAction()
    data object PageUp : BrowseShortcutAction()
    data object PageDown : BrowseShortcutAction()
    data object SwitchLeft : BrowseShortcutAction()
    data object SwitchRight : BrowseShortcutAction()
    data object PrevNavTab : BrowseShortcutAction()
    data object NextNavTab : BrowseShortcutAction()
    data object QuickPlay : BrowseShortcutAction()
    data object OpenSearch : BrowseShortcutAction()
    data object Refresh : BrowseShortcutAction()
    data class Escape(val step: BrowseEscapeStep) : BrowseShortcutAction()
}

enum class BrowseEscapeStep {
    CLOSE_SEASON_DOWNLOAD_SHEET,
    CLOSE_NAV_OVERFLOW,
    CLOSE_DIALOG,
    NAVIGATE_BACK,
}

data class BrowseShortcutContext(
    val isTextInputFocused: Boolean = false,
    val openSheet: String = "",
    val hasErrorDialog: Boolean = false,
    val hasNavOverflowOpen: Boolean = false,
    val hasSeasonDownloadSheetOpen: Boolean = false,
    val isDetail: Boolean = false,
    val hasHero: Boolean = false,
    val heroCount: Int = 0,
    val detailHasSwitchableSeasons: Boolean = false,
    val detailHasSwitchableVersions: Boolean = false,
    val supportsSearch: Boolean = false,
    val supportsRefresh: Boolean = true,
    val navTabCount: Int = 0,
    val canNavigateBack: Boolean = false,
) {
    val hasAnyModalOpen: Boolean
        get() =
            openSheet.isNotEmpty() ||
                hasErrorDialog ||
                hasNavOverflowOpen ||
                hasSeasonDownloadSheetOpen
}

fun resolveBrowseEscapeStep(ctx: BrowseShortcutContext): BrowseEscapeStep? =
    when {
        ctx.hasSeasonDownloadSheetOpen -> BrowseEscapeStep.CLOSE_SEASON_DOWNLOAD_SHEET
        ctx.hasNavOverflowOpen -> BrowseEscapeStep.CLOSE_NAV_OVERFLOW
        ctx.openSheet.isNotEmpty() || ctx.hasErrorDialog -> BrowseEscapeStep.CLOSE_DIALOG
        ctx.isDetail || ctx.canNavigateBack -> BrowseEscapeStep.NAVIGATE_BACK
        else -> null
    }

/**
 * Pure JVM mapper for Browse / Detail / FileBrowser / Offline lightweight shortcuts.
 * Ironclad input guard: whenever a text input is focused OR any text-entry/modal sheet is open,
 * ONLY `Esc` is handled; every other key returns `null` so Android/Compose IME receives it intact.
 */
fun mapBrowseShortcut(
    input: ShortcutKeyInput,
    ctx: BrowseShortcutContext = BrowseShortcutContext(),
): BrowseShortcutAction? {
    if (!input.isActionDown) return null

    if (input.keyCode == ShortcutKeyCodes.ESCAPE) {
        if (!input.hasNoPrimaryModifiers || input.repeatCount > 0) return null
        val step = resolveBrowseEscapeStep(ctx) ?: return null
        return BrowseShortcutAction.Escape(step)
    }

    // Ironclad IME / dialog isolation: never intercept typing or shortcuts behind an open sheet
    if (ctx.isTextInputFocused || isTextInputSheet(ctx.openSheet) || ctx.hasAnyModalOpen) {
        return null
    }

    // Ctrl+K / Meta+K / Ctrl+F / Meta+F -> Open Search
    if (input.hasCommandModifier && !input.altPressed && !input.shiftPressed) {
        if (input.repeatCount > 0) return null
        return if (
            (input.keyCode == ShortcutKeyCodes.K || input.keyCode == ShortcutKeyCodes.F) &&
                ctx.supportsSearch
        ) {
            BrowseShortcutAction.OpenSearch
        } else {
            null
        }
    }

    if (!input.hasNoPrimaryModifiers) return null

    val canSwitchHorizontal =
        (!ctx.isDetail && ctx.heroCount > 1) ||
            (ctx.isDetail && (ctx.detailHasSwitchableSeasons || ctx.detailHasSwitchableVersions))

    return when (input.keyCode) {
        ShortcutKeyCodes.DPAD_UP -> BrowseShortcutAction.ScrollUp
        ShortcutKeyCodes.DPAD_DOWN -> BrowseShortcutAction.ScrollDown
        ShortcutKeyCodes.PAGE_UP -> BrowseShortcutAction.PageUp
        ShortcutKeyCodes.PAGE_DOWN -> BrowseShortcutAction.PageDown

        ShortcutKeyCodes.DPAD_LEFT ->
            if (input.repeatCount > 0 || !canSwitchHorizontal) null
            else BrowseShortcutAction.SwitchLeft

        ShortcutKeyCodes.DPAD_RIGHT ->
            if (input.repeatCount > 0 || !canSwitchHorizontal) null
            else BrowseShortcutAction.SwitchRight

        ShortcutKeyCodes.LEFT_BRACKET ->
            if (input.shiftPressed || input.repeatCount > 0 || ctx.navTabCount <= 1) null
            else BrowseShortcutAction.PrevNavTab

        ShortcutKeyCodes.RIGHT_BRACKET ->
            if (input.shiftPressed || input.repeatCount > 0 || ctx.navTabCount <= 1) null
            else BrowseShortcutAction.NextNavTab

        ShortcutKeyCodes.ENTER,
        ShortcutKeyCodes.NUMPAD_ENTER,
        ShortcutKeyCodes.SPACE ->
            if (input.repeatCount > 0 || (!ctx.isDetail && !ctx.hasHero)) null
            else BrowseShortcutAction.QuickPlay

        ShortcutKeyCodes.SLASH ->
            if (input.shiftPressed || input.repeatCount > 0 || !ctx.supportsSearch) null
            else BrowseShortcutAction.OpenSearch

        ShortcutKeyCodes.R,
        ShortcutKeyCodes.F5 ->
            if (input.repeatCount > 0 || !ctx.supportsRefresh) null
            else BrowseShortcutAction.Refresh

        else -> null
    }
}

fun computeBrowseScrollDeltaPx(action: BrowseShortcutAction, viewportHeightPx: Int): Float {
    val pagePx = (viewportHeightPx * 0.85f).coerceAtLeast(BROWSE_MIN_PAGE_SCROLL_PX)
    return when (action) {
        BrowseShortcutAction.ScrollUp -> -BROWSE_LINE_SCROLL_PX
        BrowseShortcutAction.ScrollDown -> BROWSE_LINE_SCROLL_PX
        BrowseShortcutAction.PageUp -> -pagePx
        BrowseShortcutAction.PageDown -> pagePx
        else -> 0f
    }
}

/**
 * Full ordered list of top navigation tabs for a source (including overflow libraries for `[` / `]`).
 */
fun buildAllBrowseNavTabs(
    source: SourceInstance,
    libraryNodes: List<NavigationNode>,
): List<NavigationNode> = buildList {
    if (source.kind == Kind.PLUGIN) {
        if (libraryNodes.isNotEmpty()) {
            libraryNodes.forEach { add(it) }
        } else {
            add(NavigationNode("home", "推荐"))
        }
        return@buildList
    }
    add(
        NavigationNode(
            "home",
            when {
                source.kind == Kind.OFFLINE -> "离线缓存"
                source.kind == Kind.BILI -> "推荐"
                source.caps.files -> "根目录"
                else -> "首页"
            },
        )
    )
    if (source.kind == Kind.BILI) {
        add(NavigationNode("discover", "发现"))
        add(NavigationNode("live", "直播"))
        add(NavigationNode("hot", "热门"))
        add(NavigationNode("dynamic", "动态"))
        add(NavigationNode("me", "我的"))
    }
    libraryNodes.forEach { add(it) }
    if (source.isMediaServer) {
        add(NavigationNode("fav", "收藏"))
    }
}

fun stepNavTabIndex(currentIndex: Int, delta: Int, count: Int): Int {
    if (count <= 0) return -1
    if (currentIndex !in 0 until count) return if (delta >= 0) 0 else count - 1
    val m = (currentIndex + delta) % count
    return if (m < 0) m + count else m
}

fun stepClampedIndex(currentIndex: Int, delta: Int, count: Int): Int {
    if (count <= 0) return -1
    val safeCur = if (currentIndex in 0 until count) currentIndex else 0
    return (safeCur + delta).coerceIn(0, count - 1)
}

// ---------------------------------------------------------------------------
// Repeat throttling + Lifecycle-safe active handler dispatcher / registry
// ---------------------------------------------------------------------------

/**
 * Throttles continuous key-repeat events (`repeatCount > 0`) while letting initial taps
 * (`repeatCount == 0`) fire with zero latency.
 */
class RepeatThrottleGate(private val minIntervalMs: Long) {
    private var lastAcceptedMs: Long = Long.MIN_VALUE / 4

    fun shouldAccept(repeatCount: Int, nowMs: Long): Boolean {
        if (repeatCount <= 0) {
            lastAcceptedMs = nowMs
            return true
        }
        return if (nowMs - lastAcceptedMs >= minIntervalMs) {
            lastAcceptedMs = nowMs
            true
        } else {
            false
        }
    }

    fun reset() {
        lastAcceptedMs = Long.MIN_VALUE / 4
    }
}

enum class ShortcutDispatchOutcome {
    CONSUMED,
    IGNORED_REPEAT,
    PASS_THROUGH,
}

/**
 * Pure JVM dispatcher managing per-window-scope (`windowScopeId`, e.g. `"browse"` / `"cinema"`)
 * LIFO foreground shortcut handlers, multi-field text-input focus tracking, and paired
 * ACTION_DOWN / ACTION_UP consumption so dual spatial windows NEVER steal shortcuts or IME focus
 * from each other and consumed shortcuts never double-fire into Compose clickable / BackHandler.
 */
class KeyboardShortcutDispatcher {
    private data class Registration(
        val token: Any,
        val scopeName: String,
        val handler: (ShortcutKeyInput, Boolean) -> ShortcutDispatchOutcome,
    )

    private class WindowBucket {
        val registrations = mutableListOf<Registration>()
        val focusedTextFieldTokens = mutableSetOf<Any>()
        val consumedDownKeys = mutableSetOf<Int>()
    }

    private val buckets = mutableMapOf<String, WindowBucket>()

    private fun bucket(windowScopeId: String): WindowBucket =
        buckets.getOrPut(windowScopeId) { WindowBucket() }

    val activeScopeName: String?
        get() = activeScopeName(WINDOW_SCOPE_BROWSE)

    fun activeScopeName(windowScopeId: String): String? =
        buckets[windowScopeId]?.registrations?.lastOrNull()?.scopeName

    val isTextInputFocused: Boolean
        get() = isTextInputFocused(WINDOW_SCOPE_BROWSE)

    fun isTextInputFocused(windowScopeId: String): Boolean =
        buckets[windowScopeId]?.focusedTextFieldTokens?.isNotEmpty() == true

    fun register(
        token: Any,
        scopeName: String,
        windowScopeId: String = WINDOW_SCOPE_BROWSE,
        handler: (ShortcutKeyInput, Boolean) -> ShortcutDispatchOutcome,
    ) {
        val b = bucket(windowScopeId)
        b.registrations.removeAll { it.token === token }
        b.registrations.add(Registration(token, scopeName, handler))
        b.consumedDownKeys.clear()
    }

    fun unregister(token: Any, windowScopeId: String? = null) {
        if (windowScopeId != null) {
            val b = buckets[windowScopeId] ?: return
            if (b.registrations.removeAll { it.token === token }) {
                b.consumedDownKeys.clear()
            }
            return
        }
        buckets.values.forEach { b ->
            if (b.registrations.removeAll { it.token === token }) {
                b.consumedDownKeys.clear()
            }
        }
    }

    fun setTextInputFocused(
        token: Any,
        focused: Boolean,
        windowScopeId: String = WINDOW_SCOPE_BROWSE,
    ) {
        val b = bucket(windowScopeId)
        if (focused) {
            b.focusedTextFieldTokens.add(token)
        } else {
            b.focusedTextFieldTokens.remove(token)
        }
    }

    fun clearConsumedKeys(windowScopeId: String? = null) {
        if (windowScopeId != null) {
            buckets[windowScopeId]?.consumedDownKeys?.clear()
        } else {
            buckets.values.forEach { it.consumedDownKeys.clear() }
        }
    }

    fun dispatch(
        input: ShortcutKeyInput,
        hostTextEditorFocused: Boolean = false,
        hasWindowFocus: Boolean = true,
        windowScopeId: String = WINDOW_SCOPE_BROWSE,
    ): Boolean {
        val b = buckets[windowScopeId] ?: return false
        if (!hasWindowFocus) {
            b.consumedDownKeys.clear()
            return false
        }
        if (!input.isActionDown) {
            return b.consumedDownKeys.remove(input.keyCode)
        }

        val active = b.registrations.lastOrNull() ?: return false
        val textFocused = hostTextEditorFocused || b.focusedTextFieldTokens.isNotEmpty()
        return when (active.handler(input, textFocused)) {
            ShortcutDispatchOutcome.CONSUMED -> {
                b.consumedDownKeys.add(input.keyCode)
                true
            }
            ShortcutDispatchOutcome.IGNORED_REPEAT -> {
                // Keep swallowing held-down repeats for keys whose initial DOWN we already consumed
                input.repeatCount > 0 && input.keyCode in b.consumedDownKeys
            }
            ShortcutDispatchOutcome.PASS_THROUGH -> false
        }
    }
}

/**
 * Process-wide singleton bridge connecting [dev.njzy.purevideo.platform.LaunchActivity.dispatchKeyEvent]
 * and [dev.njzy.purevideo.platform.CinemaWindowActivity.dispatchKeyEvent] to each window's isolated
 * foreground page (`Browse` under `"browse"` and `Cinema` under `"cinema"` or `"browse"` in single-window mode).
 */
object KeyboardShortcutRegistry {
    private const val TAG = "PureVideoKey"
    private val dispatcher = KeyboardShortcutDispatcher()

    val isTextInputFocused: Boolean
        get() = dispatcher.isTextInputFocused(WINDOW_SCOPE_BROWSE)

    fun isTextInputFocused(scopeId: String): Boolean = dispatcher.isTextInputFocused(scopeId)

    fun register(
        token: Any,
        scopeName: String,
        scopeId: String = WINDOW_SCOPE_BROWSE,
        handler: (ShortcutKeyInput, Boolean) -> ShortcutDispatchOutcome,
    ) {
        dispatcher.register(token, scopeName, windowScopeId = scopeId, handler = handler)
        Log.d(
            TAG,
            "Registered shortcut handler: $scopeName [window=$scopeId] (active=${dispatcher.activeScopeName(scopeId)})",
        )
    }

    fun unregister(token: Any, scopeId: String? = null) {
        dispatcher.unregister(token, windowScopeId = scopeId)
        Log.d(
            TAG,
            "Unregistered shortcut handler [window=${scopeId ?: "any"}]",
        )
    }

    fun setTextInputFocused(
        token: Any,
        focused: Boolean,
        scopeId: String = WINDOW_SCOPE_BROWSE,
    ) {
        dispatcher.setTextInputFocused(token, focused, windowScopeId = scopeId)
    }

    fun clearConsumedKeys(scopeId: String? = null) {
        dispatcher.clearConsumedKeys(windowScopeId = scopeId)
    }

    fun dispatch(
        event: KeyEvent,
        hostTextEditorFocused: Boolean = false,
        hasWindowFocus: Boolean = true,
        scopeId: String = WINDOW_SCOPE_BROWSE,
    ): Boolean {
        if (!hasWindowFocus) {
            dispatcher.clearConsumedKeys(windowScopeId = scopeId)
            return false
        }
        val action = event.action
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false
        return dispatcher.dispatch(
            input = event.toShortcutKeyInput(),
            hostTextEditorFocused = hostTextEditorFocused,
            hasWindowFocus = true,
            windowScopeId = scopeId,
        )
    }
}

private class ShortcutWindowCallbackWrapper(
    private val window: Window,
    private val delegate: Window.Callback,
    private val scopeId: String,
) : Window.Callback by delegate {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val windowFocused = runCatching { window.decorView.hasWindowFocus() }.getOrDefault(false)
        if (!windowFocused) {
            KeyboardShortcutRegistry.clearConsumedKeys(scopeId)
            return delegate.dispatchKeyEvent(event)
        }
        val focused = window.currentFocus
        val hostTextFocused = focused != null && focused.onCheckIsTextEditor()
        if (
            KeyboardShortcutRegistry.dispatch(
                event = event,
                hostTextEditorFocused = hostTextFocused,
                hasWindowFocus = true,
                scopeId = scopeId,
            )
        ) {
            return true
        }
        return delegate.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        if (!hasFocus) {
            KeyboardShortcutRegistry.clearConsumedKeys(scopeId)
        }
        delegate.onWindowFocusChanged(hasFocus)
    }
}

/**
 * Bridges key events from PICO OS 6 `Augment` / `BasicSheet` secondary dialog windows into
 * [KeyboardShortcutRegistry], strictly isolated to the owning window's [scopeId].
 */
@Composable
fun AttachKeyboardShortcutWindowBridge(scopeId: String = LocalWindowShortcutScope.current) {
    val view = LocalView.current
    DisposableEffect(view, scopeId) {
        val window = (view.parent as? DialogWindowProvider)?.window
        val originalCallback = window?.callback
        if (
            window == null ||
                originalCallback == null ||
                originalCallback is ShortcutWindowCallbackWrapper
        ) {
            return@DisposableEffect onDispose {}
        }
        val wrapped = ShortcutWindowCallbackWrapper(window, originalCallback, scopeId)
        window.callback = wrapped
        onDispose {
            if (window.callback === wrapped) {
                window.callback = originalCallback
            }
        }
    }
}

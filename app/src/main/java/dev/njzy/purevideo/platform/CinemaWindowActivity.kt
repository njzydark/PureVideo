package dev.njzy.purevideo.platform

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import com.pico.spatial.ui.platform.stub.SpatialStubActivity
import dev.njzy.purevideo.ui.CinemaWindowHub
import dev.njzy.purevideo.ui.KeyboardShortcutRegistry
import dev.njzy.purevideo.ui.WINDOW_SCOPE_CINEMA

/**
 * Dedicated spatial window host for PureVideo's independent Cinema window (`PureVideoCinema`).
 *
 * Enforces all B3110 / PICO OS 6 hardware & input guardrails:
 * 1. Explicit `COLOR_MODE_HDR` (fallback `COLOR_MODE_WIDE_COLOR_GAMUT`) so B3110 Micro-OLED
 *    HDR10/HLG/Dolby Vision never degrades to 8-bit SDR when running in a secondary window.
 * 2. Window-isolated keyboard shortcut routing (`WINDOW_SCOPE_CINEMA`) so dual windows never
 *    steal key events or IME text-focus state from the media library window.
 * 3. Deterministic teardown hook on `isFinishing` (e.g., system CaptionBar `×`) so closing the
 *    cinema window always restores/reopens the Browse window, releases the Pure Black Stage,
 *    and guarantees return to `SpaceState.SHARED_SPACE`.
 */
class CinemaWindowActivity : SpatialStubActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            window.colorMode = ActivityInfo.COLOR_MODE_HDR
        }.onFailure {
            runCatching { window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT }
        }
        Log.i("PureVideoMultiWin", "CinemaWindowActivity onCreate colorMode=${window.colorMode}")
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!hasWindowFocus()) {
            KeyboardShortcutRegistry.clearConsumedKeys(WINDOW_SCOPE_CINEMA)
            return super.dispatchKeyEvent(event)
        }
        if (
            KeyboardShortcutRegistry.dispatch(
                event = event,
                hostTextEditorFocused = isHostTextInputFocused(),
                hasWindowFocus = true,
                scopeId = WINDOW_SCOPE_CINEMA,
            )
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            KeyboardShortcutRegistry.clearConsumedKeys(WINDOW_SCOPE_CINEMA)
        }
    }

    override fun onDestroy() {
        val finishing = isFinishing
        Log.i("PureVideoMultiWin", "CinemaWindowActivity onDestroy finishing=$finishing")
        if (finishing) {
            CinemaWindowHub.onCinemaActivityFinishing(applicationContext)
        }
        super.onDestroy()
    }

    private fun isHostTextInputFocused(): Boolean {
        val focused = currentFocus ?: return false
        return focused.onCheckIsTextEditor()
    }
}

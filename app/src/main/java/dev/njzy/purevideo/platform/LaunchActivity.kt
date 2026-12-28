package dev.njzy.purevideo.platform

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.KeyEvent
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import dev.njzy.purevideo.BuildConfig
import dev.njzy.purevideo.core.offline.EXTRA_OFFLINE_TASK_ID
import dev.njzy.purevideo.core.offline.EXTRA_OPEN_OFFLINE_DOWNLOADS
import dev.njzy.purevideo.core.offline.OfflineDownloadManager
import dev.njzy.purevideo.core.offline.parseOfflineDeepLink
import dev.njzy.purevideo.core.update.AppUpdateManager
import dev.njzy.purevideo.ui.CinemaWindowHub
import dev.njzy.purevideo.ui.KeyboardShortcutRegistry
import dev.njzy.purevideo.ui.WINDOW_SCOPE_BROWSE
import dev.njzy.purevideo.ui.isPureVideoPlaybackActive

class LaunchActivity : SpatialLaunchActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CinemaWindowHub.onBrowseActivityCreated(this)
        // Enable wide color gamut + HDR window color mode on B3110 Micro-OLED (PXR-HWUI enableWideColorSpace[1])
        runCatching {
            window.colorMode = ActivityInfo.COLOR_MODE_HDR
        }.onFailure {
            runCatching { window.colorMode = ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT }
        }
        handleOfflineDeepLinkIntent(intent)
        handleDebugUpdateIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOfflineDeepLinkIntent(intent)
        handleDebugUpdateIntent(intent)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!hasWindowFocus()) {
            KeyboardShortcutRegistry.clearConsumedKeys(WINDOW_SCOPE_BROWSE)
            return super.dispatchKeyEvent(event)
        }
        if (
            KeyboardShortcutRegistry.dispatch(
                event = event,
                hostTextEditorFocused = isHostTextInputFocused(),
                hasWindowFocus = true,
                scopeId = WINDOW_SCOPE_BROWSE,
            )
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            KeyboardShortcutRegistry.clearConsumedKeys(WINDOW_SCOPE_BROWSE)
        } else if (BuildConfig.IN_APP_UPDATE_ENABLED) {
            AppUpdateManager.get(applicationContext).onWindowFocused(
                isPlayer = isPureVideoPlaybackActive(),
            )
        }
    }

    override fun onDestroy() {
        if (isFinishing) {
            CinemaWindowHub.onBrowseActivityFinishing(System.identityHashCode(this))
        }
        super.onDestroy()
    }

    private fun isHostTextInputFocused(): Boolean {
        val focused = currentFocus ?: return false
        return focused.onCheckIsTextEditor()
    }

    private fun handleOfflineDeepLinkIntent(intent: Intent?) {
        if (intent == null) return
        val deepLink =
            parseOfflineDeepLink(
                openFlag = intent.getBooleanExtra(EXTRA_OPEN_OFFLINE_DOWNLOADS, false),
                taskId = intent.getStringExtra(EXTRA_OFFLINE_TASK_ID),
            )
        if (deepLink != null) {
            OfflineDownloadManager.publishDeepLink(deepLink)
            intent.removeExtra(EXTRA_OPEN_OFFLINE_DOWNLOADS)
            intent.removeExtra(EXTRA_OFFLINE_TASK_ID)
        }
    }

    private fun handleDebugUpdateIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || !BuildConfig.IN_APP_UPDATE_ENABLED || intent == null) return
        val hasManifest = intent.hasExtra(AppUpdateManager.EXTRA_DEBUG_MANIFEST_URL)
        val hasCheck = intent.hasExtra(AppUpdateManager.EXTRA_DEBUG_CHECK_NOW)
        val hasHover = intent.hasExtra(AppUpdateManager.EXTRA_DEBUG_FORCE_HOVER)
        val hasReset = intent.hasExtra(AppUpdateManager.EXTRA_DEBUG_RESET)
        if (!hasManifest && !hasCheck && !hasHover && !hasReset) return
        AppUpdateManager.get(applicationContext).applyDebugIntentOverrides(
            manifestUrl = if (hasManifest) intent.getStringExtra(AppUpdateManager.EXTRA_DEBUG_MANIFEST_URL) else null,
            checkNow = intent.getBooleanExtra(AppUpdateManager.EXTRA_DEBUG_CHECK_NOW, false),
            forceHover = if (hasHover) intent.getBooleanExtra(AppUpdateManager.EXTRA_DEBUG_FORCE_HOVER, false) else null,
            reset = intent.getBooleanExtra(AppUpdateManager.EXTRA_DEBUG_RESET, false),
        )
        intent.removeExtra(AppUpdateManager.EXTRA_DEBUG_MANIFEST_URL)
        intent.removeExtra(AppUpdateManager.EXTRA_DEBUG_CHECK_NOW)
        intent.removeExtra(AppUpdateManager.EXTRA_DEBUG_FORCE_HOVER)
        intent.removeExtra(AppUpdateManager.EXTRA_DEBUG_RESET)
    }
}

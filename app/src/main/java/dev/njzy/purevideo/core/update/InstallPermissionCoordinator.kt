package dev.njzy.purevideo.core.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

const val INSTALL_PERMISSION_POLL_INTERVAL_MS = 800L
const val INSTALL_PERMISSION_POLL_MAX_DURATION_MS = 120_000L

enum class InstallPermissionCheckTrigger {
    WINDOW_FOCUS,
    ACTIVITY_START,
    ACTIVITY_RESUME,
    APP_OPS_CHANGED,
    POLL_TICK,
    MODAL_OPEN,
    SETTINGS_BUTTON,
}

interface InstallPermissionWatcherHandle {
    fun stop()
}

/**
 * Thread-safe, single-flight coordinator for the `NeedInstallPermission` <-> `ReadyToInstall`
 * lifecycle across PICO Space OS Multi-Resume windows:
 *
 * - Layer 1 (Focus + Resume): handles `onWindowFocused`, `onActivityStarted`, `onActivityResumed`,
 *   and pauses watchers immediately on `onActivityStopped`.
 * - Layer 2 (Real-time wait): listens to `AppOpsManager` mode changes plus a strictly bounded
 *   800 ms polling loop only while foreground and in `NeedInstallPermission`.
 * - Layer 3 (Deadlock-proof UI entry): pre-checks permission in `openInstallPermissionSettings`
 *   and syncs state on modal entry (`syncInstallPermissionState`), reusing the exact single-flight
 *   `installReadyApk` existence + SHA-256 + signing verification path for auto-resume.
 */
internal class InstallPermissionCoordinator(
    private val scope: CoroutineScope,
    private val stateFlow: MutableStateFlow<AppUpdateState>,
    private val isEligible: () -> Boolean,
    private val isPlayerActive: () -> Boolean,
    private val canRequestPackageInstalls: () -> Boolean,
    private val fileExists: (String) -> Boolean,
    private val verifyApk: (String, UpdateReleaseInfo) -> String?,
    private val onDeleteCorruptApk: (String) -> Unit,
    private val openUnknownSourcesSettings: () -> Result<Unit>,
    private val launchInstaller: (UpdateReleaseInfo, String) -> Unit,
    private val onNotice: (String) -> Unit,
    private val startAppOpsWatcher: (onChanged: () -> Unit) -> InstallPermissionWatcherHandle?,
    private val onLog: (String) -> Unit = {},
    private val pollIntervalMs: Long = INSTALL_PERMISSION_POLL_INTERVAL_MS,
    private val pollMaxDurationMs: Long = INSTALL_PERMISSION_POLL_MAX_DURATION_MS,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    private var pendingInstallAfterPermission: Boolean = false
    private var installInFlight: Boolean = false
    private var isAppForeground: Boolean = true

    private var appOpsDesired: Boolean = false
    private var appOpsEpoch: Long = 0L
    private var appOpsHandle: InstallPermissionWatcherHandle? = null

    private var pollJob: Job? = null
    private var pollEpoch: Long = 0L
    private var pollDeadlineMs: Long = 0L

    val isPendingInstallAfterPermission: Boolean
        get() = synchronized(lock) { pendingInstallAfterPermission }

    val isWatcherActive: Boolean
        get() = synchronized(lock) { appOpsDesired || pollJob?.isActive == true }

    val isAppOpsWatching: Boolean
        get() = synchronized(lock) { appOpsHandle != null }

    val isPollActive: Boolean
        get() = synchronized(lock) { pollJob?.isActive == true }

    val isInstallInFlight: Boolean
        get() = synchronized(lock) { installInFlight }

    fun enterNeedInstallPermission(release: UpdateReleaseInfo, apkFilePath: String) {
        synchronized(lock) {
            stateFlow.value = AppUpdateState.NeedInstallPermission(release, apkFilePath)
        }
        syncWatcher(resetPollBudget = true)
    }

    fun installReadyApk(isPlayer: Boolean) {
        if (!isEligible() || isPlayer) return
        val candidate =
            synchronized(lock) {
                if (installInFlight) return
                when (val s = stateFlow.value) {
                    is AppUpdateState.ReadyToInstall -> s.release to s.apkFilePath
                    is AppUpdateState.NeedInstallPermission -> s.release to s.apkFilePath
                    else -> null
                }
            } ?: return
        val (release, apkPath) = candidate

        if (!fileExists(apkPath)) {
            var transitioned = false
            synchronized(lock) {
                val cur = stateFlow.value
                if (cur is AppUpdateState.ReadyToInstall || cur is AppUpdateState.NeedInstallPermission) {
                    pendingInstallAfterPermission = false
                    stateFlow.value = AppUpdateState.Available(release, skipped = false)
                    transitioned = true
                }
            }
            syncWatcher(resetPollBudget = false)
            if (transitioned) {
                onNotice("缓存安装包已被系统清理，请重新下载")
            }
            return
        }

        if (!canRequestPackageInstalls()) {
            enterNeedInstallPermission(release, apkPath)
            return
        }

        val claimed = claimSingleFlightInstall(release, apkPath)
        if (claimed) {
            syncWatcher(resetPollBudget = false)
            runVerifyAndInstall(release, apkPath)
        }
    }

    fun openInstallPermissionSettings(isPlayer: Boolean) {
        if (!isEligible()) return
        val hasActionableState =
            synchronized(lock) {
                stateFlow.value is AppUpdateState.NeedInstallPermission ||
                    stateFlow.value is AppUpdateState.ReadyToInstall
            }
        if (!hasActionableState) return

        val hasPermission = canRequestPackageInstalls()
        if (hasPermission) {
            onLog(
                "Install permission already granted at settings button (isPlayer=$isPlayer); " +
                    "skipping system settings"
            )
            if (isPlayer) {
                synchronized(lock) {
                    pendingInstallAfterPermission = false
                    val cur = stateFlow.value
                    if (cur is AppUpdateState.NeedInstallPermission) {
                        stateFlow.value = AppUpdateState.ReadyToInstall(cur.release, cur.apkFilePath)
                    }
                }
                syncWatcher(resetPollBudget = false)
                return
            }
            synchronized(lock) {
                pendingInstallAfterPermission = false
            }
            installReadyApk(isPlayer = false)
            return
        }

        var shouldOpenSettings = false
        synchronized(lock) {
            when (val cur = stateFlow.value) {
                is AppUpdateState.NeedInstallPermission -> {
                    pendingInstallAfterPermission = true
                    shouldOpenSettings = true
                }
                is AppUpdateState.ReadyToInstall -> {
                    stateFlow.value = AppUpdateState.NeedInstallPermission(cur.release, cur.apkFilePath)
                    pendingInstallAfterPermission = true
                    shouldOpenSettings = true
                }
                else -> Unit
            }
        }
        if (!shouldOpenSettings) return

        syncWatcher(resetPollBudget = true)
        openUnknownSourcesSettings().onFailure {
            synchronized(lock) {
                pendingInstallAfterPermission = false
            }
            onNotice("无法打开系统安装授权页，可改为导出 APK 或浏览器下载")
        }
    }

    fun onWindowFocused(isPlayer: Boolean) {
        synchronized(lock) {
            isAppForeground = true
        }
        handlePermissionCheck(
            isPlayer = isPlayer,
            allowAutoInstall = true,
            trigger = InstallPermissionCheckTrigger.WINDOW_FOCUS,
            resetPollBudgetIfDenied = true,
        )
    }

    fun onActivityStarted(isPlayer: Boolean) {
        synchronized(lock) {
            isAppForeground = true
        }
        handlePermissionCheck(
            isPlayer = isPlayer,
            allowAutoInstall = true,
            trigger = InstallPermissionCheckTrigger.ACTIVITY_START,
            resetPollBudgetIfDenied = true,
        )
    }

    fun onActivityResumed(isPlayer: Boolean) {
        synchronized(lock) {
            isAppForeground = true
        }
        handlePermissionCheck(
            isPlayer = isPlayer,
            allowAutoInstall = true,
            trigger = InstallPermissionCheckTrigger.ACTIVITY_RESUME,
            resetPollBudgetIfDenied = true,
        )
    }

    fun onActivityStopped() {
        synchronized(lock) {
            isAppForeground = false
        }
        syncWatcher(resetPollBudget = false)
    }

    fun syncInstallPermissionState(isPlayer: Boolean) {
        handlePermissionCheck(
            isPlayer = isPlayer,
            allowAutoInstall = false,
            trigger = InstallPermissionCheckTrigger.MODAL_OPEN,
            resetPollBudgetIfDenied = true,
        )
    }

    fun onAppOpsChanged() {
        handlePermissionCheck(
            isPlayer = isPlayerActive(),
            allowAutoInstall = true,
            trigger = InstallPermissionCheckTrigger.APP_OPS_CHANGED,
            resetPollBudgetIfDenied = false,
        )
    }

    fun onStateChangedExternally() {
        synchronized(lock) {
            val cur = stateFlow.value
            if (cur !is AppUpdateState.NeedInstallPermission && cur !is AppUpdateState.ReadyToInstall) {
                pendingInstallAfterPermission = false
            }
        }
        syncWatcher(resetPollBudget = false)
    }

    fun reset() {
        synchronized(lock) {
            pendingInstallAfterPermission = false
        }
        syncWatcher(resetPollBudget = false)
    }

    private fun handlePermissionCheck(
        isPlayer: Boolean,
        allowAutoInstall: Boolean,
        trigger: InstallPermissionCheckTrigger,
        resetPollBudgetIfDenied: Boolean,
    ) {
        val candidatePath =
            synchronized(lock) {
                if (!isEligible()) {
                    pendingInstallAfterPermission = false
                    null
                } else {
                    when (val s = stateFlow.value) {
                        is AppUpdateState.NeedInstallPermission -> s.apkFilePath
                        is AppUpdateState.ReadyToInstall ->
                            if (pendingInstallAfterPermission && allowAutoInstall) {
                                s.apkFilePath
                            } else {
                                null
                            }
                        else -> {
                            pendingInstallAfterPermission = false
                            null
                        }
                    }
                }
            }
        if (candidatePath == null) {
            syncWatcher(resetPollBudget = false)
            return
        }

        val hasPermission = canRequestPackageInstalls()
        if (!hasPermission) {
            syncWatcher(resetPollBudget = resetPollBudgetIfDenied)
            return
        }
        val apkFilePresent = fileExists(candidatePath)

        var autoInstallTarget: Pair<UpdateReleaseInfo, String>? = null
        var missingFileNotice = false
        var syncedSilently = false

        synchronized(lock) {
            if (!isEligible()) {
                pendingInstallAfterPermission = false
                return@synchronized
            }
            val cur = stateFlow.value
            val (release, apkPath) =
                when (cur) {
                    is AppUpdateState.NeedInstallPermission -> cur.release to cur.apkFilePath
                    is AppUpdateState.ReadyToInstall ->
                        if (pendingInstallAfterPermission && allowAutoInstall) {
                            cur.release to cur.apkFilePath
                        } else {
                            return@synchronized
                        }
                    else -> {
                        pendingInstallAfterPermission = false
                        return@synchronized
                    }
                }

            val shouldAutoInstall = allowAutoInstall && pendingInstallAfterPermission && !isPlayer
            pendingInstallAfterPermission = false

            if (shouldAutoInstall) {
                if (!installInFlight) {
                    val exists = if (apkPath == candidatePath) apkFilePresent else fileExists(apkPath)
                    if (!exists) {
                        stateFlow.value = AppUpdateState.Available(release, skipped = false)
                        missingFileNotice = true
                    } else {
                        installInFlight = true
                        stateFlow.value = AppUpdateState.Verifying(release)
                        autoInstallTarget = release to apkPath
                    }
                }
            } else if (cur is AppUpdateState.NeedInstallPermission) {
                stateFlow.value = AppUpdateState.ReadyToInstall(release, apkPath)
                syncedSilently = true
            }
        }

        syncWatcher(resetPollBudget = false)

        if (missingFileNotice) {
            onNotice("缓存安装包已被系统清理，请重新下载")
        }
        if (syncedSilently) {
            onLog(
                "Install permission granted -> ReadyToInstall silently " +
                    "(trigger=$trigger, isPlayer=$isPlayer, allowAutoInstall=$allowAutoInstall)"
            )
        }
        autoInstallTarget?.let { (release, apkPath) ->
            onLog(
                "Install permission granted -> auto-verifying & installing " +
                    "(trigger=$trigger, version=${release.versionName})"
            )
            runVerifyAndInstall(release, apkPath)
        }
    }

    private fun claimSingleFlightInstall(release: UpdateReleaseInfo, apkPath: String): Boolean {
        synchronized(lock) {
            if (!isEligible() || installInFlight) return false
            val cur = stateFlow.value
            val matches =
                when (cur) {
                    is AppUpdateState.ReadyToInstall -> cur.apkFilePath == apkPath
                    is AppUpdateState.NeedInstallPermission -> cur.apkFilePath == apkPath
                    else -> false
                }
            if (!matches) return false
            pendingInstallAfterPermission = false
            installInFlight = true
            stateFlow.value = AppUpdateState.Verifying(release)
            return true
        }
    }

    private fun runVerifyAndInstall(release: UpdateReleaseInfo, apkPath: String) {
        scope.launch {
            try {
                val verifyError = verifyApk(apkPath, release)
                if (verifyError != null) {
                    onDeleteCorruptApk(apkPath)
                    synchronized(lock) {
                        installInFlight = false
                        stateFlow.value =
                            AppUpdateState.Error(
                                message = verifyError,
                                release = release,
                                canRetry = true,
                            )
                    }
                    return@launch
                }
                synchronized(lock) {
                    installInFlight = false
                    stateFlow.value = AppUpdateState.ReadyToInstall(release, apkPath)
                }
                launchInstaller(release, apkPath)
            } catch (e: CancellationException) {
                synchronized(lock) {
                    installInFlight = false
                    if (stateFlow.value is AppUpdateState.Verifying) {
                        stateFlow.value = AppUpdateState.ReadyToInstall(release, apkPath)
                    }
                }
                throw e
            } catch (t: Throwable) {
                synchronized(lock) {
                    installInFlight = false
                    stateFlow.value =
                        AppUpdateState.Error(
                            message = t.message?.takeIf { it.isNotBlank() } ?: "安装包校验失败，请重试",
                            release = release,
                            canRetry = true,
                        )
                }
            }
        }
    }

    private fun syncWatcher(resetPollBudget: Boolean) {
        var handleToStop: InstallPermissionWatcherHandle? = null
        var jobToCancel: Job? = null
        var startAppOpsEpoch = -1L
        var startPollEpoch = -1L

        synchronized(lock) {
            val shouldWatch =
                isEligible() &&
                    isAppForeground &&
                    stateFlow.value is AppUpdateState.NeedInstallPermission

            if (!shouldWatch) {
                appOpsDesired = false
                appOpsEpoch++
                handleToStop = appOpsHandle
                appOpsHandle = null
                pollEpoch++
                jobToCancel = pollJob
                pollJob = null
                pollDeadlineMs = 0L
            } else {
                if (!appOpsDesired) {
                    appOpsDesired = true
                    appOpsEpoch++
                    startAppOpsEpoch = appOpsEpoch
                }
                val now = nowMs()
                val shouldStartPoll =
                    if (resetPollBudget) {
                        pollDeadlineMs = now + pollMaxDurationMs
                        true
                    } else if (pollJob?.isActive == true) {
                        false
                    } else if (pollDeadlineMs == 0L) {
                        pollDeadlineMs = now + pollMaxDurationMs
                        true
                    } else {
                        now < pollDeadlineMs
                    }

                if (shouldStartPoll && pollMaxDurationMs > 0L && pollIntervalMs > 0L) {
                    jobToCancel = pollJob
                    pollEpoch++
                    startPollEpoch = pollEpoch
                    pollJob = null
                }
            }
        }

        runCatching { handleToStop?.stop() }
        jobToCancel?.cancel()

        if (startAppOpsEpoch >= 0L) {
            val createdHandle =
                runCatching {
                    startAppOpsWatcher {
                        onAppOpsChanged()
                    }
                }.getOrNull()
            if (createdHandle != null) {
                var discard = false
                synchronized(lock) {
                    if (appOpsDesired && appOpsEpoch == startAppOpsEpoch) {
                        appOpsHandle = createdHandle
                    } else {
                        discard = true
                    }
                }
                if (discard) {
                    runCatching { createdHandle.stop() }
                }
            }
        }

        if (startPollEpoch >= 0L) {
            val launched =
                scope.launch {
                    runPollLoop(startPollEpoch)
                }
            var cancelImmediately = false
            synchronized(lock) {
                if (
                    pollEpoch == startPollEpoch &&
                        isEligible() &&
                        isAppForeground &&
                        stateFlow.value is AppUpdateState.NeedInstallPermission
                ) {
                    pollJob = launched
                } else {
                    cancelImmediately = true
                }
            }
            if (cancelImmediately) {
                launched.cancel()
            }
        }
    }

    private suspend fun runPollLoop(myEpoch: Long) {
        while (true) {
            delay(pollIntervalMs)
            val keepPolling =
                synchronized(lock) {
                    if (
                        pollEpoch != myEpoch ||
                            !isEligible() ||
                            !isAppForeground ||
                            stateFlow.value !is AppUpdateState.NeedInstallPermission
                    ) {
                        if (pollEpoch == myEpoch) {
                            pollJob = null
                        }
                        false
                    } else if (nowMs() >= pollDeadlineMs) {
                        if (pollEpoch == myEpoch) {
                            pollJob = null
                        }
                        false
                    } else {
                        true
                    }
                }
            if (!keepPolling) {
                onLog("Install permission poll stopped (epoch=$myEpoch)")
                return
            }
            handlePermissionCheck(
                isPlayer = isPlayerActive(),
                allowAutoInstall = true,
                trigger = InstallPermissionCheckTrigger.POLL_TICK,
                resetPollBudgetIfDenied = false,
            )
        }
    }
}

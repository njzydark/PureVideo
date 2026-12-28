package dev.njzy.purevideo.core.update

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import dev.njzy.purevideo.BuildConfig
import dev.njzy.purevideo.core.model.DEFAULT_PUREVIDEO_VERSION
import dev.njzy.purevideo.core.model.defaultPureVideoUserAgent
import dev.njzy.purevideo.core.offline.EmaSpeedCalculator
import dev.njzy.purevideo.core.offline.HttpRangeAction
import dev.njzy.purevideo.core.offline.decideHttpRangeResponse
import dev.njzy.purevideo.core.source.client
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

sealed class AppUpdateState {
    data object Hidden : AppUpdateState()
    data object Idle : AppUpdateState()
    data object Checking : AppUpdateState()
    data class UpToDate(val checkedAtMs: Long, val currentVersion: String) : AppUpdateState()
    data class Available(val release: UpdateReleaseInfo, val skipped: Boolean) : AppUpdateState()
    data class Downloading(
        val release: UpdateReleaseInfo,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
    ) : AppUpdateState()
    data class Verifying(val release: UpdateReleaseInfo) : AppUpdateState()
    data class ReadyToInstall(val release: UpdateReleaseInfo, val apkFilePath: String) : AppUpdateState()
    data class NeedInstallPermission(val release: UpdateReleaseInfo, val apkFilePath: String) : AppUpdateState()
    data class Error(
        val message: String,
        val release: UpdateReleaseInfo? = null,
        val canRetry: Boolean = true,
    ) : AppUpdateState()
}

data class DebugUpdateOverride(
    val manifestUrl: String = "",
    val forceHoverTooltip: Boolean = false,
)

private const val TAG = "PureVideoUpdate"
private const val PREF_NAME = "update_state"
private const val KEY_LAST_CHECK_MS = "last_check_ms"
private const val KEY_LAST_STATUS = "last_status"
private const val KEY_ETAG = "etag"
private const val KEY_ETAG_FALLBACK = "etag_fallback"
private const val KEY_CACHED_RELEASE_JSON = "cached_release_json"
private const val KEY_SKIPPED_VERSION = "skipped_version"
private const val KEY_NOTIFIED_VERSION = "notified_version"
private const val KEY_AUTO_CHECK_ENABLED = "auto_check_enabled"
private const val KEY_SOUND_ENABLED = "sound_enabled"

class AppUpdateManager private constructor(private val appCtx: Context) {
    companion object {
        const val EXTRA_DEBUG_MANIFEST_URL = "dev.njzy.purevideo.debug.UPDATE_MANIFEST_URL"
        const val EXTRA_DEBUG_CHECK_NOW = "dev.njzy.purevideo.debug.UPDATE_CHECK_NOW"
        const val EXTRA_DEBUG_FORCE_HOVER = "dev.njzy.purevideo.debug.UPDATE_FORCE_HOVER"
        const val EXTRA_DEBUG_RESET = "dev.njzy.purevideo.debug.UPDATE_RESET"

        @Volatile private var instance: AppUpdateManager? = null

        fun get(ctx: Context): AppUpdateManager {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                AppUpdateManager(ctx.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefs by lazy { appCtx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE) }

    private val updateHttp: OkHttpClient by lazy {
        client
            .newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    private val updatesDir: File by lazy {
        File(appCtx.cacheDir, "updates").apply { if (!exists()) mkdirs() }
    }

    val currentVersionName: String =
        runCatching {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).versionName
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: DEFAULT_PUREVIDEO_VERSION

    val currentVersionCode: Long =
        runCatching {
            appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).longVersionCode
        }.getOrDefault(0L)

    private val installedCertSha256s: Set<String> by lazy {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) emptySet()
        else ApkInstaller.readInstalledSigningCertSha256s(appCtx)
    }

    @Volatile private var debugOverride = DebugUpdateOverride()
    private val _debugForceHover = MutableStateFlow(false)
    val debugForceHover: StateFlow<Boolean> = _debugForceHover.asStateFlow()

    private val _eligible = MutableStateFlow(false)
    val eligible: StateFlow<Boolean> = _eligible.asStateFlow()

    val isEligible: Boolean
        get() = BuildConfig.IN_APP_UPDATE_ENABLED && _eligible.value

    private val _state = MutableStateFlow<AppUpdateState>(AppUpdateState.Hidden)
    val state: StateFlow<AppUpdateState> = _state.asStateFlow()

    private val _notice = MutableStateFlow("")
    val notice: StateFlow<String> = _notice.asStateFlow()

    private val _skippedVersion = MutableStateFlow("")
    val skippedVersion: StateFlow<String> = _skippedVersion.asStateFlow()

    private val _notifiedVersion = MutableStateFlow("")
    val notifiedVersion: StateFlow<String> = _notifiedVersion.asStateFlow()

    private val _autoCheckEnabled = MutableStateFlow(true)
    val autoCheckEnabled: StateFlow<Boolean> = _autoCheckEnabled.asStateFlow()

    private val _soundEnabled = MutableStateFlow(true)
    val soundEnabled: StateFlow<Boolean> = _soundEnabled.asStateFlow()

    private val silentCheckScheduled = AtomicBoolean(false)
    @Volatile private var checkJob: Job? = null
    @Volatile private var downloadJob: Job? = null
    @Volatile private var activeCall: Call? = null
    @Volatile private var downloadCancelled = false
    @Volatile private var isPlayerProvider: () -> Boolean = { false }

    private val permissionCoordinator =
        InstallPermissionCoordinator(
            scope = scope,
            stateFlow = _state,
            isEligible = { isEligible },
            isPlayerActive = { isPlayerProvider() },
            canRequestPackageInstalls = { ApkInstaller.canRequestPackageInstalls(appCtx) },
            fileExists = { path -> File(path).isFile },
            verifyApk = { path, release -> verifyDownloadedApk(File(path), release) },
            onDeleteCorruptApk = { path -> runCatching { File(path).delete() } },
            openUnknownSourcesSettings = { ApkInstaller.openUnknownSourcesSettings(appCtx) },
            launchInstaller = { release, path -> launchInstallerNow(release, File(path)) },
            onNotice = { msg -> _notice.value = msg },
            startAppOpsWatcher = { onChanged ->
                ApkInstaller.startWatchingInstallPermission(appCtx, onChanged)
            },
            onLog = { msg -> Log.i(TAG, msg) },
        )

    private fun setState(next: AppUpdateState) {
        _state.value = next
        permissionCoordinator.onStateChangedExternally()
    }

    fun bindPlaybackStateProvider(provider: () -> Boolean) {
        isPlayerProvider = provider
    }

    init {
        if (BuildConfig.IN_APP_UPDATE_ENABLED) {
            recomputeEligibility()
            if (_eligible.value) {
                loadPersistedMeta()
                scope.launch { cleanupStaleUpdateFiles() }
            }
        }
    }

    private fun isDebugMockActive(): Boolean =
        BuildConfig.DEBUG && debugOverride.manifestUrl.isNotBlank()

    private fun recomputeEligibility() {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) {
            _eligible.value = false
            setState(AppUpdateState.Hidden)
            return
        }
        val decision =
            evaluateUpdateEligibility(
                buildConfigEnabled = BuildConfig.IN_APP_UPDATE_ENABLED,
                isDebuggable = BuildConfig.DEBUG,
                installedCertSha256s = installedCertSha256s,
                expectedCertSha256 = OFFICIAL_RELEASE_CERT_SHA256,
                debugMockOverride = isDebugMockActive(),
            )
        val ok = decision == UpdateChannelEligibility.ELIGIBLE
        _eligible.value = ok
        if (!ok) {
            setState(AppUpdateState.Hidden)
        } else if (_state.value is AppUpdateState.Hidden) {
            setState(AppUpdateState.Idle)
        }
    }

    private fun loadPersistedMeta() {
        _skippedVersion.value = prefs.getString(KEY_SKIPPED_VERSION, "").orEmpty()
        _notifiedVersion.value = prefs.getString(KEY_NOTIFIED_VERSION, "").orEmpty()
        _autoCheckEnabled.value = prefs.getBoolean(KEY_AUTO_CHECK_ENABLED, true)
        _soundEnabled.value = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        val cached =
            deserializeUpdateReleaseInfo(
                prefs.getString(KEY_CACHED_RELEASE_JSON, null),
                allowLoopbackHttp = isDebugMockActive(),
            )
        if (cached != null && isEligibleRelease(cached)) {
            val readyApk = resolveReadyApkIfCached(cached)
            setState(
                if (readyApk != null) AppUpdateState.ReadyToInstall(cached, readyApk.absolutePath)
                else AppUpdateState.Available(cached, skipped = cached.versionName == _skippedVersion.value)
            )
        }
    }

    /**
     * Debug-only local mock hook for PICO emulator E2E verification.
     * Completely dead-code-eliminated by R8 in Release builds (`BuildConfig.DEBUG == false`).
     */
    fun applyDebugIntentOverrides(
        manifestUrl: String?,
        checkNow: Boolean,
        forceHover: Boolean?,
        reset: Boolean,
    ) {
        if (!BuildConfig.DEBUG || !BuildConfig.IN_APP_UPDATE_ENABLED) return
        if (reset) {
            cancelDownload()
            permissionCoordinator.reset()
            prefs.edit().clear().apply()
            _skippedVersion.value = ""
            _notifiedVersion.value = ""
            _autoCheckEnabled.value = true
            _soundEnabled.value = true
            debugOverride = DebugUpdateOverride()
            _debugForceHover.value = false
            recomputeEligibility()
            Log.i(TAG, "Debug update state reset")
            return
        }
        if (manifestUrl != null) {
            debugOverride = debugOverride.copy(manifestUrl = manifestUrl.trim())
            recomputeEligibility()
            if (_eligible.value) {
                loadPersistedMeta()
            }
            Log.i(TAG, "Debug update manifest override -> ${debugOverride.manifestUrl}")
        }
        if (forceHover != null) {
            debugOverride = debugOverride.copy(forceHoverTooltip = forceHover)
            _debugForceHover.value = forceHover
            Log.i(TAG, "Debug update forceHover -> $forceHover")
        }
        if (checkNow && _eligible.value) {
            checkForUpdate(manual = true)
        }
    }

    fun clearNotice() {
        _notice.value = ""
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        if (_autoCheckEnabled.value == enabled) return
        _autoCheckEnabled.value = enabled
        prefs.edit().putBoolean(KEY_AUTO_CHECK_ENABLED, enabled).apply()
    }

    fun setSoundEnabled(enabled: Boolean) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        if (_soundEnabled.value == enabled) return
        _soundEnabled.value = enabled
        prefs.edit().putBoolean(KEY_SOUND_ENABLED, enabled).apply()
    }

    fun scheduleSilentCheckOnBrowseEntry() {
        if (!isEligible || !_autoCheckEnabled.value) return
        if (!silentCheckScheduled.compareAndSet(false, true)) return
        scope.launch {
            delay(UPDATE_SILENT_CHECK_DELAY_MS)
            if (!_autoCheckEnabled.value) return@launch
            checkForUpdate(manual = false)
        }
    }

    fun checkForUpdate(manual: Boolean) {
        if (!isEligible) return
        val cur = _state.value
        if (cur is AppUpdateState.Downloading || cur is AppUpdateState.Verifying) {
            return
        }
        val nowMs = System.currentTimeMillis()
        val lastCheckMs = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
        val lastStatus = prefs.getString(KEY_LAST_STATUS, "").orEmpty()
        val decision =
            evaluateUpdateCheckThrottle(
                manual = manual,
                nowMs = nowMs,
                lastCheckMs = lastCheckMs,
                lastStatus = lastStatus,
            )
        if (decision != CheckThrottleDecision.ALLOW) {
            Log.d(TAG, "Silent update check throttled: $decision")
            return
        }

        checkJob?.cancel()
        checkJob =
            scope.launch {
                val previous = _state.value
                if (manual) {
                    setState(AppUpdateState.Checking)
                }
                val result = fetchLatestReleaseWithFallback()
                val checkedAt = System.currentTimeMillis()
                if (result == null) {
                    prefs.edit()
                        .putLong(KEY_LAST_CHECK_MS, checkedAt)
                        .putString(KEY_LAST_STATUS, UPDATE_STATUS_ERROR)
                        .apply()
                    if (manual) {
                        val fallbackRel =
                            (previous as? AppUpdateState.Available)?.release
                                ?: (previous as? AppUpdateState.ReadyToInstall)?.release
                        setState(
                            AppUpdateState.Error(
                                message = "检查更新失败，请检查网络连接后重试",
                                release = fallbackRel,
                                canRetry = true,
                            )
                        )
                    } else if (previous is AppUpdateState.Checking) {
                        setState(AppUpdateState.Idle)
                    }
                    return@launch
                }

                prefs.edit()
                    .putLong(KEY_LAST_CHECK_MS, checkedAt)
                    .putString(KEY_LAST_STATUS, UPDATE_STATUS_OK)
                    .putString(KEY_CACHED_RELEASE_JSON, serializeUpdateReleaseInfo(result))
                    .apply()

                if (!isEligibleRelease(result)) {
                    setState(
                        if (manual) AppUpdateState.UpToDate(checkedAt, currentVersionName)
                        else AppUpdateState.Idle
                    )
                    return@launch
                }

                val readyApk = resolveReadyApkIfCached(result)
                setState(
                    if (readyApk != null) {
                        AppUpdateState.ReadyToInstall(result, readyApk.absolutePath)
                    } else {
                        AppUpdateState.Available(
                            release = result,
                            skipped = result.versionName == _skippedVersion.value,
                        )
                    }
                )
            }
    }

    private fun isEligibleRelease(release: UpdateReleaseInfo): Boolean {
        if (Build.VERSION.SDK_INT < release.minSdk) return false
        return isRemoteVersionNewer(
            currentVersionName = currentVersionName,
            currentVersionCode = currentVersionCode,
            remoteVersionName = release.versionName,
            remoteVersionCode = release.versionCode,
        )
    }

    private fun fetchLatestReleaseWithFallback(): UpdateReleaseInfo? {
        val allowLoopback = isDebugMockActive()
        val primaryUrl =
            if (allowLoopback) debugOverride.manifestUrl
            else PRIMARY_UPDATE_MANIFEST_URL

        val primary =
            fetchPrimaryManifest(primaryUrl, allowLoopback)
        if (primary != null) {
            return resolveSha256IfMissing(primary, allowLoopback)
        }
        if (allowLoopback) {
            // In explicit debug mock mode, do not hit real public GitHub API when local mock fails
            return null
        }
        val fallback = fetchGitHubFallback(FALLBACK_GITHUB_RELEASE_API_URL, allowLoopback = false)
        return fallback?.let { resolveSha256IfMissing(it, allowLoopback = false) }
    }

    private fun fetchPrimaryManifest(url: String, allowLoopback: Boolean): UpdateReleaseInfo? {
        return runCatching {
            val reqBuilder =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", defaultPureVideoUserAgent(currentVersionName))
                    .header("Accept", "application/json")
            val storedEtag = prefs.getString(KEY_ETAG, "").orEmpty()
            if (storedEtag.isNotBlank()) {
                reqBuilder.header("If-None-Match", storedEtag)
            }
            updateHttp.newCall(reqBuilder.build()).execute().use { res ->
                when (res.code) {
                    304 ->
                        deserializeUpdateReleaseInfo(
                            prefs.getString(KEY_CACHED_RELEASE_JSON, null),
                            allowLoopbackHttp = allowLoopback,
                        )
                    200 -> {
                        val body = res.body?.string().orEmpty()
                        val parsed = parsePrimaryManifestJson(body, allowLoopbackHttp = allowLoopback)
                        if (parsed != null) {
                            res.header("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                                prefs.edit().putString(KEY_ETAG, etag).apply()
                            }
                        }
                        parsed
                    }
                    else -> {
                        Log.w(TAG, "Primary manifest HTTP ${res.code} from $url")
                        null
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "Primary manifest fetch failed: ${it.message}")
        }.getOrNull()
    }

    private fun fetchGitHubFallback(url: String, allowLoopback: Boolean): UpdateReleaseInfo? {
        return runCatching {
            val reqBuilder =
                Request.Builder()
                    .url(url)
                    .header("User-Agent", defaultPureVideoUserAgent(currentVersionName))
                    .header("Accept", "application/vnd.github+json")
            val storedEtag = prefs.getString(KEY_ETAG_FALLBACK, "").orEmpty()
            if (storedEtag.isNotBlank()) {
                reqBuilder.header("If-None-Match", storedEtag)
            }
            updateHttp.newCall(reqBuilder.build()).execute().use { res ->
                when (res.code) {
                    304 ->
                        deserializeUpdateReleaseInfo(
                            prefs.getString(KEY_CACHED_RELEASE_JSON, null),
                            allowLoopbackHttp = allowLoopback,
                        )
                    200 -> {
                        val body = res.body?.string().orEmpty()
                        val parsed =
                            parseGitHubReleasesListApiJson(body, allowLoopbackHttp = allowLoopback)
                        if (parsed != null) {
                            res.header("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                                prefs.edit().putString(KEY_ETAG_FALLBACK, etag).apply()
                            }
                        }
                        parsed
                    }
                    else -> {
                        Log.w(TAG, "GitHub API fallback HTTP ${res.code}")
                        null
                    }
                }
            }
        }.onFailure {
            Log.w(TAG, "GitHub API fallback failed: ${it.message}")
        }.getOrNull()
    }

    private fun resolveSha256IfMissing(
        release: UpdateReleaseInfo,
        allowLoopback: Boolean,
    ): UpdateReleaseInfo {
        if (isValidSha256Hex(release.sha256)) return release
        if (release.sha256SumsUrl.isBlank() || !isAllowedUpdateUrl(release.sha256SumsUrl, allowLoopback)) {
            return release
        }
        val fetched =
            runCatching {
                val req =
                    Request.Builder()
                        .url(release.sha256SumsUrl)
                        .header("User-Agent", defaultPureVideoUserAgent(currentVersionName))
                        .build()
                updateHttp.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) ""
                    else parseSha256SumsText(res.body?.string().orEmpty(), release.apkName)
                }
            }.getOrDefault("")
        return if (isValidSha256Hex(fetched)) release.copy(sha256 = fetched) else release
    }

    fun skipVersion(versionName: String) {
        if (!isEligible || versionName.isBlank()) return
        prefs.edit().putString(KEY_SKIPPED_VERSION, versionName).apply()
        _skippedVersion.value = versionName
        val cur = _state.value
        if (cur is AppUpdateState.Available && cur.release.versionName == versionName) {
            _state.value = cur.copy(skipped = true)
        }
    }

    fun markDiscoveryNotified(versionName: String) {
        if (!isEligible || versionName.isBlank()) return
        if (_notifiedVersion.value == versionName) return
        prefs.edit().putString(KEY_NOTIFIED_VERSION, versionName).apply()
        _notifiedVersion.value = versionName
    }

    fun startDownload(release: UpdateReleaseInfo, isPlayerActive: () -> Boolean) {
        if (!isEligible) return
        val cur = _state.value
        if (cur is AppUpdateState.Downloading || cur is AppUpdateState.Verifying) return

        isPlayerProvider = isPlayerActive
        downloadCancelled = false
        permissionCoordinator.reset()
        downloadJob?.cancel()
        downloadJob =
            scope.launch {
                val allowLoopback = isDebugMockActive()
                val resolved = resolveSha256IfMissing(release, allowLoopback)
                if (!isValidSha256Hex(resolved.sha256)) {
                    setState(
                        AppUpdateState.Error(
                            message = "未获取到有效 SHA-256 校验码，已拒绝自动安装，可通过浏览器手动下载",
                            release = resolved,
                            canRetry = false,
                        )
                    )
                    return@launch
                }
                if (!isAllowedUpdateUrl(resolved.apkUrl, allowLoopback)) {
                    setState(
                        AppUpdateState.Error(
                            message = "更新包下载地址不受信任，已拒绝下载",
                            release = resolved,
                            canRetry = false,
                        )
                    )
                    return@launch
                }

                val availBytes =
                    runCatching {
                        if (!updatesDir.exists()) updatesDir.mkdirs()
                        StatFs(updatesDir.absolutePath).availableBytes
                    }.getOrDefault(0L)
                val spaceCheck = checkUpdateStorageSpace(resolved.apkSize, availBytes)
                if (!spaceCheck.allowed) {
                    setState(
                        AppUpdateState.Error(
                            message = spaceCheck.message,
                            release = resolved,
                            canRetry = true,
                        )
                    )
                    return@launch
                }

                val finalFile = File(updatesDir, sanitizeUpdateApkFilename(resolved.tag))
                val partFile = File(updatesDir, "${finalFile.name}.part")

                if (finalFile.isFile && finalFile.length() > 0L) {
                    setState(AppUpdateState.Verifying(resolved))
                    val preVerify = verifyDownloadedApk(finalFile, resolved)
                    if (preVerify == null) {
                        finishReadyToInstall(resolved, finalFile, isPlayerActive())
                        return@launch
                    } else {
                        runCatching { finalFile.delete() }
                    }
                }

                try {
                    downloadWithRangeResume(resolved, partFile, finalFile)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    if (downloadCancelled) {
                        setState(
                            AppUpdateState.Available(
                                release = resolved,
                                skipped = resolved.versionName == _skippedVersion.value,
                            )
                        )
                    } else {
                        Log.w(TAG, "Update download failed: ${t.message}", t)
                        setState(
                            AppUpdateState.Error(
                                message = t.message?.takeIf { it.isNotBlank() } ?: "下载中断，请重试或改用浏览器下载",
                                release = resolved,
                                canRetry = true,
                            )
                        )
                    }
                    return@launch
                }

                if (downloadCancelled) {
                    setState(
                        AppUpdateState.Available(
                            release = resolved,
                            skipped = resolved.versionName == _skippedVersion.value,
                        )
                    )
                    return@launch
                }

                setState(AppUpdateState.Verifying(resolved))
                val verifyError = verifyDownloadedApk(finalFile, resolved)
                if (verifyError != null) {
                    // Fail-Closed: delete untrusted APK & part immediately
                    runCatching { finalFile.delete() }
                    runCatching { partFile.delete() }
                    setState(
                        AppUpdateState.Error(
                            message = verifyError,
                            release = resolved,
                            canRetry = true,
                        )
                    )
                    return@launch
                }

                finishReadyToInstall(resolved, finalFile, isPlayerActive())
            }
    }

    private fun downloadWithRangeResume(
        release: UpdateReleaseInfo,
        partFile: File,
        finalFile: File,
    ) {
        if (!updatesDir.exists()) updatesDir.mkdirs()
        var existingBytes = if (partFile.isFile) partFile.length().coerceAtLeast(0L) else 0L
        if (release.apkSize > 0L && existingBytes > release.apkSize) {
            runCatching { partFile.delete() }
            existingBytes = 0L
        }

        val speedCalc = EmaSpeedCalculator()
        var attempt = 0
        while (attempt < 2) {
            attempt++
            val reqBuilder =
                Request.Builder()
                    .url(release.apkUrl)
                    .header("User-Agent", defaultPureVideoUserAgent(currentVersionName))
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val call = updateHttp.newCall(reqBuilder.build())
            activeCall = call
            var retryFromZero = false
            try {
                call.execute().use { res ->
                    val contentLength = res.body?.contentLength() ?: -1L
                    val decision =
                        decideHttpRangeResponse(
                            statusCode = res.code,
                            requestedOffset = existingBytes,
                            contentLength = contentLength,
                            contentRangeHeader = res.header("Content-Range"),
                        )
                    when (decision.action) {
                        HttpRangeAction.COMPLETE_ALREADY -> {
                            promotePartToFinal(partFile, finalFile)
                            return
                        }
                        HttpRangeAction.RESTART_FROM_ZERO -> {
                            if (res.code == 416) {
                                runCatching { partFile.delete() }
                                existingBytes = 0L
                                retryFromZero = true
                                return@use
                            }
                            existingBytes = 0L
                            val total =
                                when {
                                    decision.resolvedTotalBytes > 0L -> decision.resolvedTotalBytes
                                    release.apkSize > 0L -> release.apkSize
                                    else -> 0L
                                }
                            streamBodyToPartFile(
                                release = release,
                                body = res.body ?: throw IOException("响应体为空"),
                                partFile = partFile,
                                startOffset = 0L,
                                totalBytes = total,
                                speedCalc = speedCalc,
                            )
                            promotePartToFinal(partFile, finalFile)
                            return
                        }
                        HttpRangeAction.APPEND_PARTIAL -> {
                            val total =
                                when {
                                    decision.resolvedTotalBytes > 0L -> decision.resolvedTotalBytes
                                    release.apkSize > 0L -> release.apkSize
                                    else -> 0L
                                }
                            streamBodyToPartFile(
                                release = release,
                                body = res.body ?: throw IOException("响应体为空"),
                                partFile = partFile,
                                startOffset = existingBytes,
                                totalBytes = total,
                                speedCalc = speedCalc,
                            )
                            promotePartToFinal(partFile, finalFile)
                            return
                        }
                        HttpRangeAction.REFRESH_URL_AND_RETRY,
                        HttpRangeAction.FAIL ->
                            throw IOException(decision.message.ifBlank { "下载失败（HTTP ${res.code}）" })
                    }
                }
            } finally {
                if (activeCall === call) activeCall = null
            }
            if (retryFromZero) continue
        }
        throw IOException("下载重试次数已耗尽")
    }

    private fun streamBodyToPartFile(
        release: UpdateReleaseInfo,
        body: okhttp3.ResponseBody,
        partFile: File,
        startOffset: Long,
        totalBytes: Long,
        speedCalc: EmaSpeedCalculator,
    ) {
        val nowStart = SystemClock.elapsedRealtime()
        speedCalc.reset(nowStart)
        var written = startOffset
        var lastEmitAt = 0L
        _state.value =
            AppUpdateState.Downloading(
                release = release,
                downloadedBytes = written,
                totalBytes = totalBytes,
                speedBytesPerSec = 0L,
            )
        val buf = ByteArray(32 * 1024)
        body.byteStream().use { input ->
            RandomAccessFile(partFile, "rw").use { raf ->
                if (startOffset == 0L) {
                    raf.setLength(0L)
                }
                raf.seek(startOffset)
                while (true) {
                    if (downloadCancelled) return
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    raf.write(buf, 0, n)
                    written += n
                    val now = SystemClock.elapsedRealtime()
                    val bps = speedCalc.recordBytes(n.toLong(), now)
                    if (now - lastEmitAt >= 180L || (totalBytes > 0L && written >= totalBytes)) {
                        lastEmitAt = now
                        _state.value =
                            AppUpdateState.Downloading(
                                release = release,
                                downloadedBytes = written,
                                totalBytes = totalBytes,
                                speedBytesPerSec = bps,
                            )
                    }
                }
                raf.fd.sync()
            }
        }
    }

    private fun promotePartToFinal(partFile: File, finalFile: File) {
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            runCatching { partFile.delete() }
        }
    }

    /**
     * Dual fail-closed check:
     * 1) Exact byte size (when known) + streaming SHA-256 == release.sha256
     * 2) PackageManager archive packageName + versionCode + signing cert SHA-256
     * Returns null on PASS, or a user-facing error message on FAIL.
     */
    private fun verifyDownloadedApk(apkFile: File, release: UpdateReleaseInfo): String? {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return "安装包文件缺失或为空，已清理损坏缓存"
        }
        if (release.apkSize > 0L && apkFile.length() != release.apkSize) {
            return "安装包体积校验失败（期望 ${release.apkSize} B，实际 ${apkFile.length()} B）"
        }
        val expectedHash = normalizeSha256Hex(release.sha256)
        if (expectedHash.isEmpty()) {
            return "缺少合法 SHA-256 校验码，已拒绝安装"
        }
        val actualHash = computeFileSha256(apkFile)
        if (actualHash != expectedHash) {
            return "安装包 SHA-256 校验不匹配，文件可能已损坏，已自动删除"
        }

        val archive = ApkInstaller.readArchiveSnapshot(appCtx, apkFile)
            ?: return "无法解析安装包签名与元数据，已自动删除"

        val metaCheck =
            verifyArchiveMetadata(
                expectedPackageName = appCtx.packageName,
                currentVersionCode = currentVersionCode,
                archivePackageName = archive.packageName,
                archiveVersionCode = archive.versionCode,
                archiveCertSha256s = archive.certSha256s,
                currentCertSha256s = installedCertSha256s,
                officialCertSha256 = OFFICIAL_RELEASE_CERT_SHA256,
                allowDebugSignatureMatch = isDebugMockActive(),
            )
        return if (metaCheck.ok) null else metaCheck.reason
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(64 * 1024)
        FileInputStream(file).use { input ->
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (n > 0) md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun finishReadyToInstall(
        release: UpdateReleaseInfo,
        apkFile: File,
        isPlayer: Boolean,
    ) {
        if (isPlayer) {
            // Never interrupt active playback with a system installer dialog
            setState(AppUpdateState.ReadyToInstall(release, apkFile.absolutePath))
            return
        }
        if (!ApkInstaller.canRequestPackageInstalls(appCtx)) {
            permissionCoordinator.enterNeedInstallPermission(release, apkFile.absolutePath)
            return
        }
        setState(AppUpdateState.ReadyToInstall(release, apkFile.absolutePath))
        launchInstallerNow(release, apkFile)
    }

    fun installReadyApk(isPlayer: Boolean) {
        permissionCoordinator.installReadyApk(isPlayer = isPlayer)
    }

    fun openInstallPermissionSettings(isPlayer: Boolean = isPlayerProvider()) {
        permissionCoordinator.openInstallPermissionSettings(isPlayer = isPlayer)
    }

    fun onWindowFocused(isPlayer: Boolean = isPlayerProvider()) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        permissionCoordinator.onWindowFocused(isPlayer = isPlayer)
    }

    fun onActivityStarted(isPlayer: Boolean = isPlayerProvider()) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        permissionCoordinator.onActivityStarted(isPlayer = isPlayer)
    }

    fun onActivityResumed(isPlayer: Boolean) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        permissionCoordinator.onActivityResumed(isPlayer = isPlayer)
    }

    fun onActivityStopped() {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        permissionCoordinator.onActivityStopped()
    }

    fun syncInstallPermissionState(isPlayer: Boolean = isPlayerProvider()) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        permissionCoordinator.syncInstallPermissionState(isPlayer = isPlayer)
    }

    private fun launchInstallerNow(release: UpdateReleaseInfo, apkFile: File) {
        ApkInstaller.launchInstall(appCtx, apkFile).onFailure { err ->
            Log.w(TAG, "Failed to launch system installer: ${err.message}", err)
            setState(
                AppUpdateState.Error(
                    message = "无法拉起系统安装器（${err.message ?: "未知错误"}），可导出到下载目录后在文件管理器中安装",
                    release = release,
                    canRetry = true,
                )
            )
        }
    }

    fun cancelDownload() {
        downloadCancelled = true
        activeCall?.cancel()
        downloadJob?.cancel()
        val cur = _state.value
        if (cur is AppUpdateState.Downloading) {
            _state.value =
                AppUpdateState.Available(
                    release = cur.release,
                    skipped = cur.release.versionName == _skippedVersion.value,
                )
        }
    }

    fun exportReadyApkToDownloads() {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        val (release, path) =
            when (val s = _state.value) {
                is AppUpdateState.ReadyToInstall -> s.release to s.apkFilePath
                is AppUpdateState.NeedInstallPermission -> s.release to s.apkFilePath
                else -> return
            }
        scope.launch {
            val res = ApkInstaller.exportApkToDownloads(appCtx, File(path), release.apkName)
            _notice.value =
                res.fold(
                    onSuccess = { relPath -> "已导出至 $relPath，可在系统文件管理器点击安装" },
                    onFailure = { err -> "导出失败：${err.message ?: "请稍后重试"}" },
                )
        }
    }

    fun openReleaseInBrowser(release: UpdateReleaseInfo?) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        val url =
            release?.releaseUrl?.takeIf { it.isNotBlank() }
                ?: release?.apkUrl?.takeIf { it.isNotBlank() }
                ?: "https://github.com/njzydark/PureVideo/releases/latest"
        ApkInstaller.openUrlInBrowser(appCtx, url).onFailure {
            ApkInstaller.copyToClipboard(appCtx, "PureVideo 更新链接", url)
            _notice.value = "已复制更新链接到剪贴板，可在浏览器中粘贴打开"
        }
    }

    fun copyDownloadLink(release: UpdateReleaseInfo?) {
        if (!BuildConfig.IN_APP_UPDATE_ENABLED) return
        val url =
            release?.apkUrl?.takeIf { it.isNotBlank() }
                ?: release?.releaseUrl?.takeIf { it.isNotBlank() }
                ?: "https://github.com/njzydark/PureVideo/releases/latest"
        if (ApkInstaller.copyToClipboard(appCtx, "PureVideo 更新链接", url)) {
            _notice.value = "已复制下载链接到剪贴板"
        }
    }

    private fun resolveReadyApkIfCached(release: UpdateReleaseInfo): File? {
        val candidate = File(updatesDir, sanitizeUpdateApkFilename(release.tag))
        if (!candidate.isFile || candidate.length() <= 0L) return null
        if (release.apkSize > 0L && candidate.length() != release.apkSize) return null
        return candidate
    }

    private fun cleanupStaleUpdateFiles() {
        if (!updatesDir.isDirectory) return
        val now = System.currentTimeMillis()
        val files = updatesDir.listFiles() ?: return
        for (f in files) {
            if (!f.isFile) continue
            if (f.name.endsWith(".part", ignoreCase = true)) {
                if (now - f.lastModified() > UPDATE_ORPHAN_PART_TTL_MS) {
                    runCatching { f.delete() }
                }
            } else if (f.name.endsWith(".apk", ignoreCase = true)) {
                val snap = ApkInstaller.readArchiveSnapshot(appCtx, f)
                if (snap == null || snap.versionCode <= currentVersionCode) {
                    runCatching { f.delete() }
                }
            }
        }
    }
}

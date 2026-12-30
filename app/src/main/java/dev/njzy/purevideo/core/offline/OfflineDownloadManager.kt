package dev.njzy.purevideo.core.offline

import android.content.Context
import android.net.Uri
import android.os.StatFs
import android.os.SystemClock
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.ExternalSubtitle
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.Emby
import dev.njzy.purevideo.core.source.artClient
import dev.njzy.purevideo.core.source.auth
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.enableMediaStreamRedirects
import dev.njzy.purevideo.core.source.headersForUrl
import dev.njzy.purevideo.core.source.openSmbShare
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.source.same
import dev.njzy.purevideo.core.storage.Vault
import dev.njzy.purevideo.player.guessSubtitleMimeType
import dev.njzy.purevideo.player.inferSubtitleLanguage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

data class EnqueueResult(
    val ok: Boolean,
    val task: OfflineTask? = null,
    val message: String = "",
    val alreadyCompleted: Boolean = false,
)

/**
 * Application-scoped serial offline cache & resumable download engine:
 * - Zero extra storage permission on Android 15/16 (`getExternalFilesDir("offline")/<taskId>/`).
 * - Single-task serial worker prevents flash write amplification and guarantees deterministic I/O.
 * - HTTP Range 206/200 resume + automatic 401/403/410 direct-URL refresh (e.g. expired 302 links).
 * - Full-speed SMB chunked resume reusing encrypted `Vault` credentials.
 * - Pre-flight 2 GiB safety margin storage check via `StatFs`.
 * - Throttled (~850 ms / >= 1%) progress + EMA speed notification updates via `OfflineDownloadService`.
 */
class OfflineDownloadManager private constructor(private val appCtx: Context) {
    companion object {
        @Volatile private var instance: OfflineDownloadManager? = null

        private val _pendingDeepLink = MutableStateFlow<OfflineDeepLink?>(null)
        val pendingDeepLink: StateFlow<OfflineDeepLink?> = _pendingDeepLink.asStateFlow()

        fun publishDeepLink(link: OfflineDeepLink) {
            _pendingDeepLink.value = link
        }

        fun consumeDeepLink(): OfflineDeepLink? {
            val cur = _pendingDeepLink.value
            if (cur != null) _pendingDeepLink.value = null
            return cur
        }

        fun get(ctx: Context): OfflineDownloadManager {
            instance?.let { return it }
            return synchronized(this) {
                instance?.let { return@synchronized it }
                OfflineDownloadManager(ctx.applicationContext).also { instance = it }
            }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val wakeChannel = Channel<Unit>(Channel.CONFLATED)

    private val downloadHttp: OkHttpClient =
        client
            .newBuilder()
            .enableMediaStreamRedirects()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()

    val offlineRoot: File =
        (appCtx.getExternalFilesDir("offline") ?: File(appCtx.filesDir, "offline")).apply {
            if (!exists()) mkdirs()
        }

    private val _tasks = MutableStateFlow<List<OfflineTask>>(emptyList())
    val tasks: StateFlow<List<OfflineTask>> = _tasks.asStateFlow()

    private val _notice = MutableStateFlow("")
    val notice: StateFlow<String> = _notice.asStateFlow()

    @Volatile private var activeTaskId: String? = null
    @Volatile private var activeCall: Call? = null
    private val pausedSet = ConcurrentHashMap.newKeySet<String>()
    private val cancelledSet = ConcurrentHashMap.newKeySet<String>()

    @Volatile private var lastNotifAtMs: Long = 0L
    @Volatile private var lastNotifPercent: Int = -1
    @Volatile private var lastNotifTaskId: String = ""

    init {
        OfflineDownloadService.ensureChannels(appCtx)
        reloadFromDisk()
        startWorkerLoop()
    }

    fun clearNotice() {
        _notice.value = ""
    }

    fun taskDir(taskId: String): File = File(offlineRoot, taskId)

    fun mediaFile(task: OfflineTask): File = File(taskDir(task.taskId), task.mediaFileName)

    fun partFile(task: OfflineTask): File = File(taskDir(task.taskId), "${task.mediaFileName}.part")

    fun posterFile(task: OfflineTask): File? =
        task.posterFileName.takeIf { it.isNotBlank() }?.let { File(taskDir(task.taskId), it) }
            ?.takeIf { it.isFile && it.length() > 0L }

    fun availableStorageBytes(): Long =
        runCatching {
            if (!offlineRoot.exists()) offlineRoot.mkdirs()
            StatFs(offlineRoot.absolutePath).availableBytes
        }.getOrDefault(0L)

    fun storageSummary(): OfflineStorageSummary {
        val list = _tasks.value
        var used = 0L
        if (offlineRoot.isDirectory) {
            used = computeDirSize(offlineRoot)
        }
        return OfflineStorageSummary(
            usedBytes = used,
            availableBytes = availableStorageBytes(),
            completedCount = list.count { it.status == OfflineStatus.COMPLETED },
            activeCount = list.count { it.status == OfflineStatus.DOWNLOADING || it.status == OfflineStatus.QUEUED },
        )
    }

    private fun computeDirSize(dir: File): Long {
        var total = 0L
        val files = dir.listFiles() ?: return 0L
        for (f in files) {
            total += if (f.isDirectory) computeDirSize(f) else f.length().coerceAtLeast(0L)
        }
        return total
    }

    fun reloadFromDisk() {
        val loaded = OfflineIndexStore.loadAllTasks(offlineRoot)
        val reconciled =
            loaded.map { task ->
                val finalFile = mediaFile(task)
                val part = partFile(task)
                when {
                    task.status == OfflineStatus.COMPLETED && finalFile.isFile && finalFile.length() > 0L ->
                        task.copy(
                            downloadedBytes = finalFile.length(),
                            totalBytes = maxOf(task.totalBytes, finalFile.length()),
                            speedBytesPerSec = 0L,
                        )
                    task.status == OfflineStatus.COMPLETED -> {
                        // Missing final file after external deletion -> mark FAILED clearly
                        task.copy(
                            status = OfflineStatus.FAILED,
                            downloadedBytes = 0L,
                            speedBytesPerSec = 0L,
                            errorMessage = "本地缓存文件已不存在，请重新下载",
                        ).also { OfflineIndexStore.saveTaskIndex(taskDir(it.taskId), it) }
                    }
                    task.status == OfflineStatus.DOWNLOADING -> {
                        // App process terminated mid-download -> safely pause at exact `.part` byte length
                        val partLen = if (part.isFile) part.length() else 0L
                        task.copy(
                            status = OfflineStatus.PAUSED,
                            downloadedBytes = partLen,
                            speedBytesPerSec = 0L,
                        ).also { OfflineIndexStore.saveTaskIndex(taskDir(it.taskId), it) }
                    }
                    else -> {
                        val partLen = if (part.isFile) part.length() else task.downloadedBytes
                        task.copy(downloadedBytes = partLen, speedBytesPerSec = 0L)
                    }
                }
            }
        synchronized(stateLock) { _tasks.value = reconciled }
        if (reconciled.any { it.status == OfflineStatus.QUEUED }) {
            wakeChannel.trySend(Unit)
        }
    }

    fun findTask(sourceId: String, itemId: String, versionId: String = ""): OfflineTask? {
        val list = _tasks.value
        val exactId = offlineTaskId(sourceId, itemId, versionId)
        list.firstOrNull { it.taskId == exactId }?.let { return it }
        if (versionId.isBlank()) {
            return list.firstOrNull { it.sourceId == sourceId && it.itemId == itemId }
        }
        return list.firstOrNull {
            it.sourceId == sourceId && it.itemId == itemId && (it.versionId == versionId || it.versionId.isBlank())
        }
    }

    fun findCompletedTask(sourceId: String, itemId: String, versionId: String = ""): OfflineTask? =
        findCompletedOfflineMatch(
            tasks = _tasks.value,
            sourceId = sourceId,
            itemId = itemId,
            versionId = versionId,
            fileExists = { t ->
                val f = mediaFile(t)
                f.isFile && f.length() > 0L
            },
        )

    fun enqueueFromEmby(
        source: SourceInstance,
        entry: Entry,
        seriesName: String = "",
        seasonId: String = "",
        seasonName: String = "",
        seasonNumber: Int = 0,
        episodeNumber: Int = 0,
    ): EnqueueResult {
        val taskId = offlineTaskId(source.id, entry.id, entry.version)
        val existing = _tasks.value.firstOrNull { it.taskId == taskId }
        if (existing != null) {
            if (existing.status == OfflineStatus.COMPLETED && mediaFile(existing).isFile) {
                return EnqueueResult(true, existing, "已离线缓存", alreadyCompleted = true)
            }
            if (existing.status == OfflineStatus.DOWNLOADING || existing.status == OfflineStatus.QUEUED) {
                return EnqueueResult(true, existing, "已在下载队列中")
            }
            resume(existing.taskId)
            return EnqueueResult(true, _tasks.value.firstOrNull { it.taskId == taskId }, "已恢复下载")
        }

        val spaceCheck = checkOfflineStorageSpace(entry.size, availableStorageBytes())
        if (!spaceCheck.allowed) {
            _notice.value = spaceCheck.message
            return EnqueueResult(false, null, spaceCheck.message)
        }

        val parsedSe = parseSeasonEpisodeCode(entry.subtitle)
        val effSeasonNum = if (seasonNumber > 0) seasonNumber else parsedSe.first
        val effEpNum = if (episodeNumber > 0) episodeNumber else parsedSe.second
        val ext =
            resolveOfflineMediaExt(
                isIso = entry.iso,
                pathOrUrl = entry.versionSpec?.path.orEmpty().ifBlank { entry.name },
                container = entry.versionSpec?.container.orEmpty(),
            )
        val now = System.currentTimeMillis()
        val task =
            OfflineTask(
                taskId = taskId,
                sourceId = source.id,
                sourceKind = source.kind.name,
                sourceName = source.name,
                itemId = entry.id,
                versionId = entry.version,
                title =
                    if (entry.itemType == "Episode" && seriesName.isNotBlank() && !entry.name.startsWith(seriesName)) {
                        val code = entry.subtitle.takeIf { it.isNotBlank() }
                        if (code != null) "$seriesName · $code ${entry.name}" else "$seriesName · ${entry.name}"
                    } else {
                        entry.name
                    },
                subtitle = entry.subtitle,
                note = entry.note,
                itemType = entry.itemType,
                seriesId = entry.seriesId,
                seriesName = seriesName,
                seasonId = seasonId,
                seasonName = seasonName,
                seasonNumber = effSeasonNum,
                episodeNumber = effEpNum,
                durationMs = entry.duration,
                year = entry.year,
                rating = entry.rating,
                tags = entry.tags,
                colorHint = entry.colorHint,
                isIso = entry.iso,
                mediaExt = ext,
                mediaFileName = "media.$ext",
                remotePosterUrl = entry.art.ifBlank { entry.banner },
                status = OfflineStatus.QUEUED,
                downloadedBytes = 0L,
                totalBytes = entry.size.coerceAtLeast(0L),
                createdAtMs = now,
                updatedAtMs = now,
            )
        insertOrUpdateTask(task, persist = true)
        pausedSet.remove(taskId)
        cancelledSet.remove(taskId)
        wakeChannel.trySend(Unit)
        OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = true)
        return EnqueueResult(true, task, "已加入离线下载队列")
    }

    fun enqueueFromFileSource(source: SourceInstance, entry: Entry): EnqueueResult {
        if (entry.folder) return EnqueueResult(false, null, "暂不支持直接缓存文件夹")
        if (source.kind != Kind.SMB && source.kind != Kind.DAV) {
            return EnqueueResult(false, null, "此来源无需离线下载")
        }
        val taskId = offlineTaskId(source.id, entry.id, "")
        val existing = _tasks.value.firstOrNull { it.taskId == taskId }
        if (existing != null) {
            if (existing.status == OfflineStatus.COMPLETED && mediaFile(existing).isFile) {
                return EnqueueResult(true, existing, "已离线缓存", alreadyCompleted = true)
            }
            if (existing.status == OfflineStatus.DOWNLOADING || existing.status == OfflineStatus.QUEUED) {
                return EnqueueResult(true, existing, "已在下载队列中")
            }
            resume(existing.taskId)
            return EnqueueResult(true, _tasks.value.firstOrNull { it.taskId == taskId }, "已恢复下载")
        }

        val spaceCheck = checkOfflineStorageSpace(entry.size, availableStorageBytes())
        if (!spaceCheck.allowed) {
            _notice.value = spaceCheck.message
            return EnqueueResult(false, null, spaceCheck.message)
        }

        val ext = resolveOfflineMediaExt(isIso = entry.iso, pathOrUrl = entry.name.ifBlank { entry.id })
        val remoteSubs =
            entry.subs.map { subUrl ->
                val leaf = Uri.parse(subUrl).lastPathSegment.orEmpty().substringAfterLast('/')
                ExternalSubtitle(
                    url = subUrl,
                    label = leaf.ifBlank { "外挂字幕" },
                    language = inferSubtitleLanguage(leaf).orEmpty(),
                    mimeType = guessSubtitleMimeType(leaf, ""),
                    codec = leaf.substringAfterLast('.', "").lowercase(),
                )
            }
        val now = System.currentTimeMillis()
        val task =
            OfflineTask(
                taskId = taskId,
                sourceId = source.id,
                sourceKind = source.kind.name,
                sourceName = source.name,
                itemId = entry.id,
                versionId = "",
                title = entry.name.substringBeforeLast('.').ifBlank { entry.name },
                subtitle = source.name,
                itemType = "Movie",
                tags = if (entry.iso) listOf("BD ISO") else emptyList(),
                isIso = entry.iso,
                mediaExt = ext,
                mediaFileName = "media.$ext",
                remoteUrl = entry.id,
                remoteSubs = remoteSubs,
                status = OfflineStatus.QUEUED,
                downloadedBytes = 0L,
                totalBytes = entry.size.coerceAtLeast(0L),
                createdAtMs = now,
                updatedAtMs = now,
            )
        insertOrUpdateTask(task, persist = true)
        pausedSet.remove(taskId)
        cancelledSet.remove(taskId)
        wakeChannel.trySend(Unit)
        OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = true)
        return EnqueueResult(true, task, "已加入离线下载队列")
    }

    fun pause(taskId: String) {
        pausedSet.add(taskId)
        val existing = _tasks.value.firstOrNull { it.taskId == taskId } ?: return
        if (existing.status == OfflineStatus.COMPLETED) return
        if (activeTaskId == taskId) {
            runCatching { activeCall?.cancel() }
        }
        val updated =
            existing.copy(
                status = OfflineStatus.PAUSED,
                speedBytesPerSec = 0L,
                updatedAtMs = System.currentTimeMillis(),
            )
        insertOrUpdateTask(updated, persist = true)
        OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = false)
    }

    fun resume(taskId: String) {
        val existing = _tasks.value.firstOrNull { it.taskId == taskId } ?: return
        if (existing.status == OfflineStatus.COMPLETED) return
        val remaining = (existing.totalBytes - existing.downloadedBytes).coerceAtLeast(0L)
        val spaceCheck = checkOfflineStorageSpace(remaining, availableStorageBytes())
        if (!spaceCheck.allowed) {
            val failed =
                existing.copy(
                    status = OfflineStatus.FAILED,
                    speedBytesPerSec = 0L,
                    errorMessage = spaceCheck.message,
                    updatedAtMs = System.currentTimeMillis(),
                )
            insertOrUpdateTask(failed, persist = true)
            _notice.value = spaceCheck.message
            return
        }
        pausedSet.remove(taskId)
        cancelledSet.remove(taskId)
        val updated =
            existing.copy(
                status = OfflineStatus.QUEUED,
                errorMessage = "",
                speedBytesPerSec = 0L,
                updatedAtMs = System.currentTimeMillis(),
            )
        insertOrUpdateTask(updated, persist = true)
        wakeChannel.trySend(Unit)
        OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = true)
    }

    fun cancel(taskId: String) {
        delete(taskId)
    }

    fun delete(taskId: String) {
        cancelledSet.add(taskId)
        pausedSet.remove(taskId)
        if (activeTaskId == taskId) {
            runCatching { activeCall?.cancel() }
        }
        synchronized(stateLock) {
            _tasks.value = _tasks.value.filterNot { it.taskId == taskId }
        }
        scope.launch {
            runCatching { taskDir(taskId).deleteRecursively() }
        }
        OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = false)
    }

    fun buildOfflineEntry(task: OfflineTask): Entry {
        val posterUri = posterFile(task)?.let { Uri.fromFile(it).toString() }.orEmpty()
        return Entry(
            id = task.taskId,
            name = task.title,
            art = posterUri,
            banner = posterUri,
            note = task.note,
            version = task.versionId,
            duration = task.durationMs,
            tags = task.tags,
            iso = task.isIso,
            size = task.effectiveBytes,
            time = task.completedAtMs.takeIf { it > 0L } ?: task.createdAtMs,
            itemType = task.itemType.ifBlank { "Movie" },
            subtitle = task.subtitle,
            seriesId = task.seriesId,
            year = task.year,
            rating = task.rating,
            colorHint = task.colorHint,
        )
    }

    fun buildOfflinePlaybackTarget(offlineSource: SourceInstance, task: OfflineTask): PlaybackTarget {
        val localFile = mediaFile(task)
        val localUri = Uri.fromFile(localFile).toString()
        val localSubs = buildLocalExternalSubtitles(task)
        val mainEntry = buildOfflineEntry(task)

        val episodeQueue =
            if (task.itemType == "Episode" && task.seriesId.isNotBlank()) {
                _tasks.value
                    .filter {
                        it.status == OfflineStatus.COMPLETED &&
                            it.seriesId == task.seriesId &&
                            (task.seasonId.isBlank() || it.seasonId == task.seasonId) &&
                            mediaFile(it).isFile
                    }
                    .sortedWith(
                        compareBy<OfflineTask> { it.seasonNumber }
                            .thenBy { it.episodeNumber }
                            .thenBy { it.title.lowercase() }
                    )
                    .map { buildOfflineEntry(it) }
            } else {
                emptyList()
            }

        return PlaybackTarget(
            source = offlineSource,
            item = mainEntry,
            url = localUri,
            headers = emptyMap(),
            externalSubs = localSubs,
            episodeQueue = episodeQueue,
        )
    }

    fun buildLocalOverrideTarget(original: PlaybackTarget, completedTask: OfflineTask): PlaybackTarget {
        val localFile = mediaFile(completedTask)
        val localUri = Uri.fromFile(localFile).toString()
        val localSubs = buildLocalExternalSubtitles(completedTask)
        return PlaybackTarget(
            source = original.source,
            item =
                original.item.copy(
                    iso = original.item.iso || completedTask.isIso,
                    size = completedTask.effectiveBytes.takeIf { it > 0L } ?: original.item.size,
                    colorHint = original.item.colorHint ?: completedTask.colorHint,
                    subs = emptyList(), // Prevent online sidecar URLs from hitting network
                ),
            url = localUri,
            headers = emptyMap(),
            audio = "",
            titles = original.titles,
            title = original.title,
            externalSubs = localSubs,
            episodeQueue = original.episodeQueue,
            seriesSeasons = original.seriesSeasons,
            selectedSeasonId = original.selectedSeasonId,
            skipSegments = original.skipSegments,
            externalIds = original.externalIds,
            seekPreview = original.seekPreview,
            pluginPlayback = original.pluginPlayback,
        )
    }

    private fun buildLocalExternalSubtitles(task: OfflineTask): List<ExternalSubtitle> {
        val dir = taskDir(task.taskId)
        return task.localSubs.mapNotNull { rec ->
            val f = File(dir, rec.localRelativePath)
            if (!f.isFile || f.length() <= 0L) return@mapNotNull null
            ExternalSubtitle(
                url = Uri.fromFile(f).toString(),
                label = rec.label.ifBlank { f.name },
                language = rec.language,
                mimeType = rec.mimeType.ifBlank { guessSubtitleMimeType(f.name, rec.codec) },
                codec = rec.codec,
                isDefault = rec.isDefault,
                isForced = rec.isForced,
            )
        }
    }

    private fun insertOrUpdateTask(task: OfflineTask, persist: Boolean) {
        synchronized(stateLock) {
            val cur = _tasks.value.toMutableList()
            val idx = cur.indexOfFirst { it.taskId == task.taskId }
            if (idx >= 0) cur[idx] = task else cur.add(0, task)
            _tasks.value = cur
        }
        if (persist && !cancelledSet.contains(task.taskId)) {
            runCatching { OfflineIndexStore.saveTaskIndex(taskDir(task.taskId), task) }
        }
    }

    private fun startWorkerLoop() {
        scope.launch {
            while (true) {
                val next = pickNextQueuedTask()
                if (next == null) {
                    wakeChannel.receive()
                    continue
                }
                runSingleTask(next)
            }
        }
    }

    private fun pickNextQueuedTask(): OfflineTask? =
        synchronized(stateLock) {
            _tasks.value
                .filter { it.status == OfflineStatus.QUEUED && !pausedSet.contains(it.taskId) && !cancelledSet.contains(it.taskId) }
                .minByOrNull { it.createdAtMs }
        }

    private fun runSingleTask(initial: OfflineTask) {
        val taskId = initial.taskId
        activeTaskId = taskId
        val speedCalc = EmaSpeedCalculator()
        var current =
            initial.copy(
                status = OfflineStatus.DOWNLOADING,
                errorMessage = "",
                speedBytesPerSec = 0L,
                updatedAtMs = System.currentTimeMillis(),
            )
        insertOrUpdateTask(current, persist = true)
        dispatchProgressNotification(current, force = true)

        try {
            val dir = taskDir(taskId).apply { if (!exists()) mkdirs() }
            val source = resolveSourceForTask(current)

            // 1. Resolve fresh download URL, exact size, colorHint & external subtitles
            current = refreshTaskRemoteMetadata(current, source)
            insertOrUpdateTask(current, persist = true)

            if (isInterrupted(taskId)) {
                handleInterrupt(current)
                return
            }

            // 2. Verify 2 GiB safety margin storage gate with resolved total size
            val part = partFile(current)
            val existingPartLen = if (part.isFile) part.length() else 0L
            val remainingBytes =
                if (current.totalBytes > 0L) (current.totalBytes - existingPartLen).coerceAtLeast(0L)
                else 0L
            val spaceCheck = checkOfflineStorageSpace(remainingBytes, availableStorageBytes())
            if (!spaceCheck.allowed) {
                val failed =
                    current.copy(
                        status = OfflineStatus.FAILED,
                        downloadedBytes = existingPartLen,
                        speedBytesPerSec = 0L,
                        errorMessage = spaceCheck.message,
                        updatedAtMs = System.currentTimeMillis(),
                    )
                insertOrUpdateTask(failed, persist = true)
                _notice.value = spaceCheck.message
                OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = false)
                return
            }

            // 3. Best-effort cache poster.jpg & all external subtitles into subs/sub_<i>.<ext>
            val posterName = downloadPosterBestEffort(dir, current, source)
            val localSubs = downloadSubtitlesBestEffort(dir, current, source)
            current =
                current.copy(
                    posterFileName = posterName.ifBlank { current.posterFileName },
                    localSubs = localSubs.ifEmpty { current.localSubs },
                    updatedAtMs = System.currentTimeMillis(),
                )
            insertOrUpdateTask(current, persist = true)

            if (isInterrupted(taskId)) {
                handleInterrupt(current)
                return
            }

            // 4. Stream media to media.<ext>.part with resumable Range / SMB
            val finalSize: Long =
                if (source?.kind == Kind.SMB || current.remoteUrl.startsWith("smb://", ignoreCase = true)) {
                    val smbSrc = source ?: throw IOException("SMB 来源已移除，无法继续下载")
                    downloadSmbResumable(current, smbSrc, part, speedCalc) { dl, total, spd ->
                        current =
                            current.copy(
                                downloadedBytes = dl,
                                totalBytes = if (total > 0L) total else current.totalBytes,
                                speedBytesPerSec = spd,
                                updatedAtMs = System.currentTimeMillis(),
                            )
                        insertOrUpdateTask(current, persist = false)
                        dispatchProgressNotification(current, force = false)
                    }
                } else {
                    downloadHttpResumable(current, source, part, speedCalc) { dl, total, spd, updatedUrl ->
                        current =
                            current.copy(
                                remoteUrl = updatedUrl,
                                downloadedBytes = dl,
                                totalBytes = if (total > 0L) total else current.totalBytes,
                                speedBytesPerSec = spd,
                                updatedAtMs = System.currentTimeMillis(),
                            )
                        insertOrUpdateTask(current, persist = false)
                        dispatchProgressNotification(current, force = false)
                    }
                }

            if (isInterrupted(taskId)) {
                handleInterrupt(current)
                return
            }

            // 5. Atomic rename media.<ext>.part -> media.<ext>
            val finalFile = mediaFile(current)
            if (finalFile.exists()) finalFile.delete()
            if (!part.renameTo(finalFile)) {
                part.copyTo(finalFile, overwrite = true)
                part.delete()
            }
            val now = System.currentTimeMillis()
            val completed =
                current.copy(
                    status = OfflineStatus.COMPLETED,
                    downloadedBytes = finalFile.length().coerceAtLeast(finalSize),
                    totalBytes = maxOf(current.totalBytes, finalFile.length()),
                    speedBytesPerSec = 0L,
                    errorMessage = "",
                    updatedAtMs = now,
                    completedAtMs = now,
                )
            insertOrUpdateTask(completed, persist = true)
            OfflineDownloadService.notifyTaskCompleted(appCtx, completed)
            OfflineDownloadService.requestSync(
                appCtx,
                startForegroundIfActive = _tasks.value.any { it.status == OfflineStatus.QUEUED },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isInterrupted(taskId)) {
                handleInterrupt(current)
            } else {
                val partLen = runCatching { partFile(current).takeIf { it.isFile }?.length() ?: 0L }.getOrDefault(0L)
                val failed =
                    current.copy(
                        status = OfflineStatus.FAILED,
                        downloadedBytes = partLen,
                        speedBytesPerSec = 0L,
                        errorMessage = e.message?.takeIf { it.isNotBlank() } ?: "下载中断，请检查网络后重试",
                        updatedAtMs = System.currentTimeMillis(),
                    )
                insertOrUpdateTask(failed, persist = true)
                OfflineDownloadService.requestSync(
                    appCtx,
                    startForegroundIfActive = _tasks.value.any { it.status == OfflineStatus.QUEUED },
                )
            }
        } finally {
            activeCall = null
            if (activeTaskId == taskId) activeTaskId = null
        }
    }

    private fun isInterrupted(taskId: String): Boolean =
        pausedSet.contains(taskId) || cancelledSet.contains(taskId)

    private fun handleInterrupt(current: OfflineTask) {
        val taskId = current.taskId
        if (cancelledSet.contains(taskId)) {
            runCatching { taskDir(taskId).deleteRecursively() }
            OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = false)
            return
        }
        val partLen = runCatching { partFile(current).takeIf { it.isFile }?.length() ?: 0L }.getOrDefault(0L)
        val paused =
            current.copy(
                status = OfflineStatus.PAUSED,
                downloadedBytes = partLen,
                speedBytesPerSec = 0L,
                updatedAtMs = System.currentTimeMillis(),
            )
        insertOrUpdateTask(paused, persist = true)
        OfflineDownloadService.requestSync(
            appCtx,
            startForegroundIfActive = _tasks.value.any { it.status == OfflineStatus.QUEUED },
        )
    }

    private fun resolveSourceForTask(task: OfflineTask): SourceInstance? =
        Vault(appCtx).sources().firstOrNull { it.id == task.sourceId }

    private fun refreshTaskRemoteMetadata(task: OfflineTask, source: SourceInstance?): OfflineTask {
        if (source != null && source.isMediaServer) {
            val probeEntry =
                Entry(
                    id = task.itemId,
                    name = task.title,
                    version = task.versionId,
                    iso = task.isIso,
                    size = task.totalBytes,
                    itemType = task.itemType,
                    seriesId = task.seriesId,
                    colorHint = task.colorHint,
                )
            val resolved = Emby(source).play(probeEntry)
            val isIso = task.isIso || resolved.item.iso
            val ext =
                resolveOfflineMediaExt(
                    isIso = isIso,
                    pathOrUrl = resolved.url,
                    container = if (isIso) "iso" else task.mediaExt,
                )
            val mediaFileName = if (task.downloadedBytes > 0L) task.mediaFileName else "media.$ext"
            return task.copy(
                versionId = resolved.item.version.ifBlank { task.versionId },
                isIso = isIso,
                mediaExt = if (task.downloadedBytes > 0L) task.mediaExt else ext,
                mediaFileName = mediaFileName,
                remoteUrl = resolved.url,
                remoteSubs = resolved.externalSubs.ifEmpty { task.remoteSubs },
                totalBytes = resolved.item.size.takeIf { it > 0L } ?: task.totalBytes,
                colorHint = resolved.item.colorHint ?: task.colorHint,
                itemType = resolved.item.itemType.ifBlank { task.itemType },
                seriesId = resolved.item.seriesId.ifBlank { task.seriesId },
            )
        }
        return task
    }

    private fun downloadPosterBestEffort(dir: File, task: OfflineTask, source: SourceInstance?): String {
        val posterUrl = task.remotePosterUrl.trim()
        if (posterUrl.isEmpty()) return ""
        val out = File(dir, "poster.jpg")
        if (out.isFile && out.length() > 0L) return "poster.jpg"
        return runCatching {
            val u = safe(posterUrl)
            val reqBuilder = Request.Builder().url(u)
            if (source != null && (source.isMediaServer || source.kind == Kind.DAV)) {
                source.headersForUrl(u).forEach { (k, v) -> reqBuilder.header(k, v) }
            }
            artClient(appCtx).newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                val bytes = resp.body?.bytes() ?: return@runCatching ""
                if (bytes.isEmpty()) return@runCatching ""
                val tmp = File(dir, "poster.jpg.tmp")
                FileOutputStream(tmp).use { it.write(bytes) }
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    tmp.delete()
                }
                "poster.jpg"
            }
        }.getOrDefault("")
    }

    private fun downloadSubtitlesBestEffort(
        dir: File,
        task: OfflineTask,
        source: SourceInstance?,
    ): List<LocalSubtitleRecord> {
        if (task.remoteSubs.isEmpty()) return emptyList()
        val subsDir = File(dir, "subs").apply { if (!exists()) mkdirs() }
        val result = ArrayList<LocalSubtitleRecord>(task.remoteSubs.size)
        task.remoteSubs.forEachIndexed { idx, sub ->
            if (isInterrupted(task.taskId)) return result
            val ext = resolveOfflineSubExt(sub.url, sub.codec, sub.mimeType)
            val relPath = "subs/sub_$idx.$ext"
            val target = File(dir, relPath)
            val ok =
                if (target.isFile && target.length() > 0L) {
                    true
                } else {
                    runCatching {
                        val bytes: ByteArray =
                            if (sub.url.startsWith("smb://", ignoreCase = true) && source != null) {
                                openSmbShare(source, sub.url).use { h ->
                                    h.openReadOnlyFile().use { f ->
                                        f.inputStream.use { it.readBytes() }
                                    }
                                }
                            } else {
                                val u = safe(sub.url)
                                val rb = Request.Builder().url(u)
                                if (source != null && (source.isMediaServer || source.kind == Kind.DAV)) {
                                    source.headersForUrl(u).forEach { (k, v) -> rb.header(k, v) }
                                }
                                downloadHttp.newCall(rb.build()).execute().use { r ->
                                    if (!r.isSuccessful) ByteArray(0) else r.body?.bytes() ?: ByteArray(0)
                                }
                            }
                        if (bytes.isNotEmpty()) {
                            val tmp = File(subsDir, "sub_$idx.$ext.tmp")
                            FileOutputStream(tmp).use { it.write(bytes) }
                            if (!tmp.renameTo(target)) {
                                tmp.copyTo(target, overwrite = true)
                                tmp.delete()
                            }
                            true
                        } else {
                            false
                        }
                    }.getOrDefault(false)
                }
            if (ok) {
                result +=
                    LocalSubtitleRecord(
                        localRelativePath = relPath,
                        label = sub.label,
                        language = sub.language,
                        mimeType = sub.mimeType,
                        codec = sub.codec,
                        isDefault = sub.isDefault,
                        isForced = sub.isForced,
                    )
            }
        }
        return result
    }

    private fun downloadHttpResumable(
        task: OfflineTask,
        source: SourceInstance?,
        partFile: File,
        speedCalc: EmaSpeedCalculator,
        onProgress: (downloaded: Long, total: Long, speedBps: Long, url: String) -> Unit,
    ): Long {
        var activeUrl = task.remoteUrl
        if (activeUrl.isBlank()) throw IOException("下载地址为空")
        var refreshAttempts = 0
        var knownTotal = task.totalBytes

        while (true) {
            if (isInterrupted(task.taskId)) return if (partFile.isFile) partFile.length() else 0L
            var offset = if (partFile.isFile) partFile.length() else 0L
            val httpUrl = safe(activeUrl)
            val reqBuilder = Request.Builder().url(httpUrl)
            if (source != null && (source.isMediaServer || source.kind == Kind.DAV)) {
                source.headersForUrl(httpUrl).forEach { (k, v) -> reqBuilder.header(k, v) }
            }
            if (offset > 0L) {
                reqBuilder.header("Range", "bytes=$offset-")
            }

            val call = downloadHttp.newCall(reqBuilder.build())
            activeCall = call
            val r = call.execute()
            try {
                val decision =
                    decideHttpRangeResponse(
                        statusCode = r.code,
                        requestedOffset = offset,
                        contentLength = r.body?.contentLength() ?: -1L,
                        contentRangeHeader = r.header("Content-Range"),
                    )
                if (decision.resolvedTotalBytes > 0L) {
                    knownTotal = decision.resolvedTotalBytes
                }
                when (decision.action) {
                    HttpRangeAction.REFRESH_URL_AND_RETRY -> {
                        if (source != null && source.isMediaServer && refreshAttempts < 3) {
                            refreshAttempts++
                            val refreshed = refreshTaskRemoteMetadata(task, source)
                            activeUrl = refreshed.remoteUrl
                            if (refreshed.totalBytes > 0L) knownTotal = refreshed.totalBytes
                            continue
                        }
                        throw IOException(decision.message.ifBlank { "下载认证失败或直链过期" })
                    }
                    HttpRangeAction.COMPLETE_ALREADY -> {
                        return offset
                    }
                    HttpRangeAction.FAIL -> {
                        throw IOException(decision.message.ifBlank { "下载失败 · HTTP ${r.code}" })
                    }
                    HttpRangeAction.RESTART_FROM_ZERO -> {
                        offset = 0L
                    }
                    HttpRangeAction.APPEND_PARTIAL -> {
                        // Keep current offset
                    }
                }

                // Re-check 2 GiB safety margin if server just revealed real total size
                if (knownTotal > 0L) {
                    val rem = (knownTotal - offset).coerceAtLeast(0L)
                    val spaceCheck = checkOfflineStorageSpace(rem, availableStorageBytes())
                    if (!spaceCheck.allowed) throw IOException(spaceCheck.message)
                }

                val body = r.body ?: throw IOException("响应体为空")
                val input = body.byteStream()
                val buf = ByteArray(128 * 1024)
                speedCalc.reset(SystemClock.elapsedRealtime())
                var lastPersistMs = SystemClock.elapsedRealtime()

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (offset == 0L) {
                        raf.setLength(0L)
                    }
                    raf.seek(offset)
                    while (true) {
                        if (isInterrupted(task.taskId)) break
                        val n = input.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        offset += n
                        val nowMs = SystemClock.elapsedRealtime()
                        val spd = speedCalc.recordBytes(n.toLong(), nowMs)
                        onProgress(offset, knownTotal, spd, activeUrl)
                        if (nowMs - lastPersistMs >= 2_500L) {
                            lastPersistMs = nowMs
                            val snapshot =
                                _tasks.value.firstOrNull { it.taskId == task.taskId }
                                    ?.copy(downloadedBytes = offset, totalBytes = knownTotal, remoteUrl = activeUrl)
                            if (snapshot != null) {
                                runCatching { OfflineIndexStore.saveTaskIndex(taskDir(task.taskId), snapshot) }
                            }
                        }
                    }
                    runCatching { raf.fd.sync() }
                }
                if (isInterrupted(task.taskId)) return offset
                if (knownTotal > 0L && offset < knownTotal) {
                    if (refreshAttempts < 3) {
                        refreshAttempts++
                        continue
                    }
                    throw IOException("连接提前断开，已缓存 ${formatOfflineBytes(offset)}")
                }
                return offset
            } finally {
                r.close()
            }
        }
    }

    private fun downloadSmbResumable(
        task: OfflineTask,
        source: SourceInstance,
        partFile: File,
        speedCalc: EmaSpeedCalculator,
        onProgress: (downloaded: Long, total: Long, speedBps: Long) -> Unit,
    ): Long {
        var offset = if (partFile.isFile) partFile.length() else 0L
        openSmbShare(source, task.remoteUrl).use { handle ->
            handle.openReadOnlyFile().use { smbFile ->
                val totalSize =
                    runCatching { smbFile.fileInformation.standardInformation.endOfFile }
                        .getOrDefault(task.totalBytes)
                        .coerceAtLeast(0L)
                if (totalSize > 0L && offset > totalSize) {
                    offset = 0L
                }
                if (totalSize > 0L) {
                    val rem = (totalSize - offset).coerceAtLeast(0L)
                    val spaceCheck = checkOfflineStorageSpace(rem, availableStorageBytes())
                    if (!spaceCheck.allowed) throw IOException(spaceCheck.message)
                }

                val buf = ByteArray(512 * 1024)
                speedCalc.reset(SystemClock.elapsedRealtime())
                var lastPersistMs = SystemClock.elapsedRealtime()

                RandomAccessFile(partFile, "rw").use { raf ->
                    if (offset == 0L) raf.setLength(0L)
                    raf.seek(offset)
                    while (totalSize == 0L || offset < totalSize) {
                        if (isInterrupted(task.taskId)) break
                        val toRead =
                            if (totalSize > 0L) minOf(buf.size.toLong(), totalSize - offset).toInt()
                            else buf.size
                        val n = smbFile.read(buf, offset, 0, toRead)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        offset += n
                        val nowMs = SystemClock.elapsedRealtime()
                        val spd = speedCalc.recordBytes(n.toLong(), nowMs)
                        onProgress(offset, totalSize, spd)
                        if (nowMs - lastPersistMs >= 2_500L) {
                            lastPersistMs = nowMs
                            val snapshot =
                                _tasks.value.firstOrNull { it.taskId == task.taskId }
                                    ?.copy(downloadedBytes = offset, totalBytes = totalSize)
                            if (snapshot != null) {
                                runCatching { OfflineIndexStore.saveTaskIndex(taskDir(task.taskId), snapshot) }
                            }
                        }
                    }
                    runCatching { raf.fd.sync() }
                }
                return offset
            }
        }
    }

    private fun dispatchProgressNotification(task: OfflineTask, force: Boolean) {
        val nowMs = SystemClock.elapsedRealtime()
        val pct = computeProgressPercent(task.downloadedBytes, task.totalBytes)
        val changedTask = lastNotifTaskId != task.taskId
        if (
            changedTask ||
                shouldDispatchProgressNotification(
                    nowMs = nowMs,
                    lastSentMs = lastNotifAtMs,
                    percent = pct,
                    lastPercent = lastNotifPercent,
                    force = force,
                )
        ) {
            lastNotifAtMs = nowMs
            lastNotifPercent = pct
            lastNotifTaskId = task.taskId
            OfflineDownloadService.requestSync(appCtx, startForegroundIfActive = true)
        }
    }

    private fun parseSeasonEpisodeCode(code: String): Pair<Int, Int> {
        val m = Regex("""(?i)S(\d+)E(\d+)""").find(code)
        if (m != null) {
            return (m.groupValues[1].toIntOrNull() ?: 0) to (m.groupValues[2].toIntOrNull() ?: 0)
        }
        val ep = Regex("""(?i)E(\d+)""").find(code)
        if (ep != null) {
            return 0 to (ep.groupValues[1].toIntOrNull() ?: 0)
        }
        return 0 to 0
    }
}

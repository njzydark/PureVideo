package dev.njzy.purevideo.core.offline

import dev.njzy.purevideo.core.model.ExternalSubtitle
import dev.njzy.purevideo.core.model.VideoColorHint
import java.io.File
import java.io.FileOutputStream
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

private val SENSITIVE_OFFLINE_QUERY_PARAMS =
    setOf("api_key", "apikey", "playsessionid", "x-emby-token", "x-mediabrowser-token")

/**
 * Strips sensitive Emby / Jellyfin query parameters (`api_key`, `apikey`, `PlaySessionId`,
 * `X-Emby-Token`) and any embedded `user:pass@` userinfo before persisting remote URLs into
 * external storage (`offline/<taskId>/index.json`). Leaves clean/non-HTTP URLs untouched.
 */
fun stripSensitiveUrlQueryParams(rawUrl: String): String {
    if (rawUrl.isBlank()) return rawUrl
    if (
        !rawUrl.startsWith("http://", ignoreCase = true) &&
            !rawUrl.startsWith("https://", ignoreCase = true)
    ) {
        return rawUrl
    }
    val parsed = rawUrl.toHttpUrlOrNull() ?: return rawUrl
    val hasUserInfo = parsed.username.isNotEmpty() || parsed.password.isNotEmpty()
    val sensitiveNames =
        parsed.queryParameterNames.filter { it.lowercase() in SENSITIVE_OFFLINE_QUERY_PARAMS }
    if (!hasUserInfo && sensitiveNames.isEmpty()) return rawUrl
    val builder = parsed.newBuilder()
    if (hasUserInfo) {
        builder.username("").password("")
    }
    sensitiveNames.forEach { name -> builder.removeAllQueryParameters(name) }
    return builder.build().toString()
}

enum class OfflineStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    COMPLETED,
    FAILED;

    companion object {
        fun fromName(raw: String?): OfflineStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: PAUSED
    }
}

data class LocalSubtitleRecord(
    val localRelativePath: String,
    val label: String,
    val language: String = "",
    val mimeType: String = "",
    val codec: String = "",
    val isDefault: Boolean = false,
    val isForced: Boolean = false,
)

data class OfflineTask(
    val taskId: String,
    val sourceId: String,
    val sourceKind: String,
    val sourceName: String,
    val itemId: String,
    val versionId: String = "",
    val title: String,
    val subtitle: String = "",
    val note: String = "",
    val itemType: String = "",
    val seriesId: String = "",
    val seriesName: String = "",
    val seasonId: String = "",
    val seasonName: String = "",
    val seasonNumber: Int = 0,
    val episodeNumber: Int = 0,
    val durationMs: Long = 0L,
    val year: Int = 0,
    val rating: String = "",
    val tags: List<String> = emptyList(),
    val colorHint: VideoColorHint? = null,
    val isIso: Boolean = false,
    val mediaExt: String = "mp4",
    val mediaFileName: String = "media.mp4",
    val posterFileName: String = "",
    val remoteUrl: String = "",
    val remotePosterUrl: String = "",
    val remoteSubs: List<ExternalSubtitle> = emptyList(),
    val localSubs: List<LocalSubtitleRecord> = emptyList(),
    val status: OfflineStatus = OfflineStatus.QUEUED,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String = "",
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val completedAtMs: Long = 0L,
) {
    val isActive: Boolean
        get() = status == OfflineStatus.QUEUED || status == OfflineStatus.DOWNLOADING

    val isTerminalComplete: Boolean
        get() = status == OfflineStatus.COMPLETED

    val effectiveBytes: Long
        get() = if (totalBytes > 0L) totalBytes else downloadedBytes
}

data class OfflineStorageSummary(
    val usedBytes: Long,
    val availableBytes: Long,
    val completedCount: Int,
    val activeCount: Int,
)

/**
 * Pure JVM JSON serializer and atomic persistence helper for `offline/<taskId>/index.json`.
 * Writes to `<name>.tmp`, syncs file descriptor, and atomically replaces the target file.
 * Never stores server tokens, passwords, or auth headers on disk.
 */
object OfflineIndexStore {
    const val INDEX_FILE_NAME = "index.json"

    fun toJson(task: OfflineTask): JSONObject {
        val j = JSONObject()
        j.put("taskId", task.taskId)
        j.put("sourceId", task.sourceId)
        j.put("sourceKind", task.sourceKind)
        j.put("sourceName", task.sourceName)
        j.put("itemId", task.itemId)
        j.put("versionId", task.versionId)
        j.put("title", task.title)
        j.put("subtitle", task.subtitle)
        j.put("note", task.note)
        j.put("itemType", task.itemType)
        j.put("seriesId", task.seriesId)
        j.put("seriesName", task.seriesName)
        j.put("seasonId", task.seasonId)
        j.put("seasonName", task.seasonName)
        j.put("seasonNumber", task.seasonNumber)
        j.put("episodeNumber", task.episodeNumber)
        j.put("durationMs", task.durationMs)
        j.put("year", task.year)
        j.put("rating", task.rating)
        j.put("tags", JSONArray(task.tags))
        task.colorHint?.let { ch ->
            j.put(
                "colorHint",
                JSONObject()
                    .put("sampleMimeType", ch.sampleMimeType)
                    .put("codecs", ch.codecs)
                    .put("colorSpace", ch.colorSpace)
                    .put("colorTransfer", ch.colorTransfer)
                    .put("colorRange", ch.colorRange)
                    .put("hdrFormatTag", ch.hdrFormatTag),
            )
        }
        j.put("isIso", task.isIso)
        j.put("mediaExt", task.mediaExt)
        j.put("mediaFileName", task.mediaFileName)
        j.put("posterFileName", task.posterFileName)
        j.put("remoteUrl", stripSensitiveUrlQueryParams(task.remoteUrl))
        j.put("remotePosterUrl", stripSensitiveUrlQueryParams(task.remotePosterUrl))
        val rSubs = JSONArray()
        task.remoteSubs.forEach { s ->
            rSubs.put(
                JSONObject()
                    .put("url", stripSensitiveUrlQueryParams(s.url))
                    .put("label", s.label)
                    .put("language", s.language)
                    .put("mimeType", s.mimeType)
                    .put("codec", s.codec)
                    .put("isDefault", s.isDefault)
                    .put("isForced", s.isForced)
            )
        }
        j.put("remoteSubs", rSubs)
        val lSubs = JSONArray()
        task.localSubs.forEach { s ->
            lSubs.put(
                JSONObject()
                    .put("localRelativePath", s.localRelativePath)
                    .put("label", s.label)
                    .put("language", s.language)
                    .put("mimeType", s.mimeType)
                    .put("codec", s.codec)
                    .put("isDefault", s.isDefault)
                    .put("isForced", s.isForced)
            )
        }
        j.put("localSubs", lSubs)
        j.put("status", task.status.name)
        j.put("downloadedBytes", task.downloadedBytes)
        j.put("totalBytes", task.totalBytes)
        j.put("errorMessage", task.errorMessage)
        j.put("createdAtMs", task.createdAtMs)
        j.put("updatedAtMs", task.updatedAtMs)
        j.put("completedAtMs", task.completedAtMs)
        return j
    }

    fun fromJson(j: JSONObject): OfflineTask? {
        val taskId = j.optString("taskId").trim()
        val itemId = j.optString("itemId").trim()
        if (taskId.isEmpty() || itemId.isEmpty()) return null

        val tagsArr = j.optJSONArray("tags")
        val tags =
            if (tagsArr != null) {
                (0 until tagsArr.length()).mapNotNull { idx ->
                    tagsArr.optString(idx).takeIf { it.isNotBlank() }
                }
            } else {
                emptyList()
            }

        val chObj = j.optJSONObject("colorHint")
        val colorHint =
            if (chObj != null) {
                VideoColorHint(
                    sampleMimeType = chObj.optString("sampleMimeType"),
                    codecs = chObj.optString("codecs"),
                    colorSpace = chObj.optInt("colorSpace", -1),
                    colorTransfer = chObj.optInt("colorTransfer", -1),
                    colorRange = chObj.optInt("colorRange", -1),
                    hdrFormatTag = chObj.optString("hdrFormatTag"),
                )
            } else {
                null
            }

        val rSubsArr = j.optJSONArray("remoteSubs")
        val remoteSubs =
            if (rSubsArr != null) {
                (0 until rSubsArr.length()).mapNotNull { idx ->
                    val o = rSubsArr.optJSONObject(idx) ?: return@mapNotNull null
                    val u = o.optString("url").trim()
                    if (u.isEmpty()) return@mapNotNull null
                    ExternalSubtitle(
                        url = u,
                        label = o.optString("label"),
                        language = o.optString("language"),
                        mimeType = o.optString("mimeType"),
                        codec = o.optString("codec"),
                        isDefault = o.optBoolean("isDefault", false),
                        isForced = o.optBoolean("isForced", false),
                    )
                }
            } else {
                emptyList()
            }

        val lSubsArr = j.optJSONArray("localSubs")
        val localSubs =
            if (lSubsArr != null) {
                (0 until lSubsArr.length()).mapNotNull { idx ->
                    val o = lSubsArr.optJSONObject(idx) ?: return@mapNotNull null
                    val rel = o.optString("localRelativePath").trim()
                    if (rel.isEmpty()) return@mapNotNull null
                    LocalSubtitleRecord(
                        localRelativePath = rel,
                        label = o.optString("label"),
                        language = o.optString("language"),
                        mimeType = o.optString("mimeType"),
                        codec = o.optString("codec"),
                        isDefault = o.optBoolean("isDefault", false),
                        isForced = o.optBoolean("isForced", false),
                    )
                }
            } else {
                emptyList()
            }

        val isIso = j.optBoolean("isIso", false)
        val ext = j.optString("mediaExt").ifBlank { if (isIso) "iso" else "mp4" }
        val fileName = j.optString("mediaFileName").ifBlank { "media.$ext" }

        return OfflineTask(
            taskId = taskId,
            sourceId = j.optString("sourceId"),
            sourceKind = j.optString("sourceKind"),
            sourceName = j.optString("sourceName"),
            itemId = itemId,
            versionId = j.optString("versionId"),
            title = j.optString("title").ifBlank { itemId },
            subtitle = j.optString("subtitle"),
            note = j.optString("note"),
            itemType = j.optString("itemType"),
            seriesId = j.optString("seriesId"),
            seriesName = j.optString("seriesName"),
            seasonId = j.optString("seasonId"),
            seasonName = j.optString("seasonName"),
            seasonNumber = j.optInt("seasonNumber", 0),
            episodeNumber = j.optInt("episodeNumber", 0),
            durationMs = j.optLong("durationMs", 0L),
            year = j.optInt("year", 0),
            rating = j.optString("rating"),
            tags = tags,
            colorHint = colorHint,
            isIso = isIso,
            mediaExt = ext,
            mediaFileName = fileName,
            posterFileName = j.optString("posterFileName"),
            remoteUrl = j.optString("remoteUrl"),
            remotePosterUrl = j.optString("remotePosterUrl"),
            remoteSubs = remoteSubs,
            localSubs = localSubs,
            status = OfflineStatus.fromName(j.optString("status")),
            downloadedBytes = j.optLong("downloadedBytes", 0L).coerceAtLeast(0L),
            totalBytes = j.optLong("totalBytes", 0L).coerceAtLeast(0L),
            speedBytesPerSec = 0L,
            errorMessage = j.optString("errorMessage"),
            createdAtMs = j.optLong("createdAtMs", 0L),
            updatedAtMs = j.optLong("updatedAtMs", 0L),
            completedAtMs = j.optLong("completedAtMs", 0L),
        )
    }

    fun atomicWriteText(target: File, content: String) {
        val parent = target.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${target.name}.tmp")
        FileOutputStream(tmp).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
        }
    }

    fun saveTaskIndex(taskDir: File, task: OfflineTask) {
        if (!taskDir.exists()) taskDir.mkdirs()
        atomicWriteText(File(taskDir, INDEX_FILE_NAME), toJson(task).toString(2))
    }

    fun loadTaskIndex(taskDir: File): OfflineTask? {
        val file = File(taskDir, INDEX_FILE_NAME)
        if (!file.isFile) return null
        return runCatching { fromJson(JSONObject(file.readText(Charsets.UTF_8))) }.getOrNull()
    }

    fun loadAllTasks(offlineRoot: File): List<OfflineTask> {
        if (!offlineRoot.isDirectory) return emptyList()
        val children = offlineRoot.listFiles() ?: return emptyList()
        return children
            .filter { it.isDirectory }
            .mapNotNull { dir -> loadTaskIndex(dir) }
            .sortedByDescending { it.createdAtMs }
    }

    fun saveIndexList(indexFile: File, tasks: List<OfflineTask>) {
        val arr = JSONArray()
        tasks.forEach { arr.put(toJson(it)) }
        val root = JSONObject().put("version", 1).put("tasks", arr)
        atomicWriteText(indexFile, root.toString(2))
    }

    fun loadIndexList(indexFile: File): List<OfflineTask> {
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val root = JSONObject(indexFile.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("tasks") ?: return@runCatching emptyList()
            (0 until arr.length()).mapNotNull { i ->
                arr.optJSONObject(i)?.let { fromJson(it) }
            }
        }.getOrDefault(emptyList())
    }
}

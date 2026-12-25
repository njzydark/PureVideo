package dev.njzy.purevideo.core.update

import dev.njzy.purevideo.core.offline.StorageSpaceCheck
import dev.njzy.purevideo.core.offline.formatOfflineBytes
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

const val OFFICIAL_RELEASE_CERT_SHA256 =
    "a9e20e0cd78d2a14acfb8814b0134d95d0f4d6ae5810504da9f611dcd6e4d9a0"

const val PRIMARY_UPDATE_MANIFEST_URL = "https://njzydark.github.io/PureVideo/latest.json"
const val FALLBACK_GITHUB_RELEASE_API_URL =
    "https://api.github.com/repos/njzydark/PureVideo/releases?per_page=10"

const val UPDATE_SILENT_CHECK_DELAY_MS = 3_000L
const val UPDATE_SUCCESS_THROTTLE_MS = 24L * 60L * 60L * 1000L
const val UPDATE_FAILURE_BACKOFF_MS = 2L * 60L * 60L * 1000L
const val UPDATE_ORPHAN_PART_TTL_MS = 7L * 24L * 60L * 60L * 1000L

const val UPDATE_MIN_FREE_FLOOR_BYTES = 384L * 1024L * 1024L
const val UPDATE_EXTRA_RESERVE_BYTES = 256L * 1024L * 1024L

const val UPDATE_STATUS_OK = "ok"
const val UPDATE_STATUS_ERROR = "error"

enum class UpdateChannelEligibility {
    ELIGIBLE,
    DISABLED_AT_BUILD,
    NON_OFFICIAL_SIGNATURE,
    DEBUG_BUILD,
}

enum class CheckThrottleDecision {
    ALLOW,
    SKIP_RECENT_SUCCESS,
    SKIP_FAILURE_BACKOFF,
}

data class SemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<SemVer> {
    override fun compareTo(other: SemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"
}

data class UpdateReleaseNoteEntry(
    val versionName: String,
    val publishedAt: String = "",
    val notesMarkdown: String = "",
)

data class UpdateReleaseInfo(
    val schemaVersion: Int = 1,
    val tag: String,
    val versionName: String,
    val versionCode: Long = 0L,
    val minSdk: Int = 35,
    val publishedAt: String = "",
    val releaseUrl: String = "",
    val apkName: String,
    val apkSize: Long = 0L,
    val sha256: String = "",
    val apkUrl: String,
    val sha256SumsUrl: String = "",
    val notesMarkdown: String = "",
    val sourceLabel: String = "",
    val recentReleases: List<UpdateReleaseNoteEntry> = emptyList(),
)

sealed class MarkdownInline {
    data class Plain(val text: String) : MarkdownInline()
    data class Bold(val text: String) : MarkdownInline()
    data class Code(val text: String) : MarkdownInline()
}

sealed class MarkdownBlock {
    data class Heading(val text: String) : MarkdownBlock()
    data class Bullet(val runs: List<MarkdownInline>) : MarkdownBlock()
    data class Paragraph(val runs: List<MarkdownInline>) : MarkdownBlock()
}

data class ArchiveVerifyResult(
    val ok: Boolean,
    val reason: String = "",
)

private val STABLE_SEMVER_REGEX = Regex("""^[vV]?(\d+)\.(\d+)\.(\d+)$""")
private val INSTALLED_SEMVER_REGEX = Regex("""^[vV]?(\d+)\.(\d+)\.(\d+)(?:-[A-Za-z0-9.+-]+)?$""")
private val SHA256_HEX_REGEX = Regex("""^[0-9a-f]{64}$""")
private val SHA256SUMS_LINE_REGEX = Regex("""^\s*([0-9a-fA-F]{64})\s+\*?(.+?)\s*$""")
private val RELEASE_NOTES_MARKER_REGEX =
    Regex("""<!--\s*release-notes:start\s*-->(.*?)<!--\s*release-notes:end\s*-->""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val INSTALL_FOOTER_REGEX = Regex("""^\s*#{1,3}\s*安装方式(?:\s|$|[:：]).*$""")
private val MD_LINK_REGEX = Regex("""\[([^\]]+)]\(([^)]+)\)""")
private val INLINE_TOKEN_REGEX = Regex("""(\*\*(.+?)\*\*|`([^`]+)`)""")

/**
 * Strictly parses stable `X.Y.Z` (or `vX.Y.Z`) SemVer. Rejects prerelease suffixes like
 * `-alpha`, `-beta`, `-rc`, `-debug` so preview tags are never offered as stable updates.
 */
fun parseStableSemVer(raw: String?): SemVer? {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val m = STABLE_SEMVER_REGEX.matchEntire(clean) ?: return null
    val major = m.groupValues[1].toIntOrNull() ?: return null
    val minor = m.groupValues[2].toIntOrNull() ?: return null
    val patch = m.groupValues[3].toIntOrNull() ?: return null
    return SemVer(major, minor, patch)
}

/**
 * Parses the currently installed app versionName (tolerating `-debug` suffix in debug builds).
 */
fun parseInstalledSemVer(raw: String?): SemVer? {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return null
    val m = INSTALLED_SEMVER_REGEX.matchEntire(clean) ?: return null
    val major = m.groupValues[1].toIntOrNull() ?: return null
    val minor = m.groupValues[2].toIntOrNull() ?: return null
    val patch = m.groupValues[3].toIntOrNull() ?: return null
    return SemVer(major, minor, patch)
}

fun compareSemVer(a: String?, b: String?): Int {
    val va = parseInstalledSemVer(a) ?: return -1
    val vb = parseInstalledSemVer(b) ?: return 1
    return va.compareTo(vb)
}

fun isRemoteVersionNewer(
    currentVersionName: String,
    currentVersionCode: Long,
    remoteVersionName: String,
    remoteVersionCode: Long = 0L,
): Boolean {
    val remoteVer = parseStableSemVer(remoteVersionName) ?: return false
    val currentVer = parseInstalledSemVer(currentVersionName) ?: return false
    val cmp = remoteVer.compareTo(currentVer)
    if (cmp != 0) return cmp > 0
    return remoteVersionCode > 0L && currentVersionCode > 0L && remoteVersionCode > currentVersionCode
}

fun normalizeSha256Hex(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val withoutPrefix =
        if (trimmed.lowercase(Locale.US).startsWith("sha256:")) {
            trimmed.substring(7)
        } else {
            trimmed
        }
    val compact =
        withoutPrefix
            .replace(":", "")
            .replace(" ", "")
            .lowercase(Locale.US)
    return if (SHA256_HEX_REGEX.matches(compact)) compact else ""
}

fun isValidSha256Hex(raw: String?): Boolean = normalizeSha256Hex(raw).isNotEmpty()

/**
 * Runtime + compile-time eligibility matrix:
 * - Keyless / Vibe Lab builds (`buildConfigEnabled = false`) -> DISABLED_AT_BUILD
 * - Plain Debug builds (`isDebuggable = true`, no explicit debug mock override) -> DEBUG_BUILD
 * - Re-signed / third-party builds (signing cert != official release fingerprint) -> NON_OFFICIAL_SIGNATURE
 * - Official open-source Release build -> ELIGIBLE
 */
fun evaluateUpdateEligibility(
    buildConfigEnabled: Boolean,
    isDebuggable: Boolean,
    installedCertSha256s: Set<String>,
    expectedCertSha256: String = OFFICIAL_RELEASE_CERT_SHA256,
    debugMockOverride: Boolean = false,
): UpdateChannelEligibility {
    if (!buildConfigEnabled) return UpdateChannelEligibility.DISABLED_AT_BUILD
    if (isDebuggable) {
        return if (debugMockOverride) UpdateChannelEligibility.ELIGIBLE
        else UpdateChannelEligibility.DEBUG_BUILD
    }
    val expected = normalizeSha256Hex(expectedCertSha256)
    if (expected.isEmpty()) return UpdateChannelEligibility.NON_OFFICIAL_SIGNATURE
    val normalizedInstalled = installedCertSha256s.map(::normalizeSha256Hex).filter { it.isNotEmpty() }.toSet()
    return if (expected in normalizedInstalled) {
        UpdateChannelEligibility.ELIGIBLE
    } else {
        UpdateChannelEligibility.NON_OFFICIAL_SIGNATURE
    }
}

fun isAllowedUpdateUrl(url: String?, allowLoopbackHttp: Boolean = false): Boolean {
    val clean = url?.trim().orEmpty()
    if (clean.isEmpty()) return false
    val lower = clean.lowercase(Locale.US)
    if (lower.startsWith("https://")) return true
    if (allowLoopbackHttp) {
        return lower.startsWith("http://127.0.0.1") ||
            lower.startsWith("http://localhost") ||
            lower.startsWith("http://10.0.2.2")
    }
    return false
}

private fun parseRecentReleasesArray(array: JSONArray?): List<UpdateReleaseNoteEntry> {
    if (array == null || array.length() == 0) return emptyList()
    val seen = LinkedHashSet<String>()
    val entries = ArrayList<Pair<SemVer, UpdateReleaseNoteEntry>>()
    for (i in 0 until array.length()) {
        val obj = array.optJSONObject(i) ?: continue
        val stable = parseStableSemVer(obj.optString("versionName", "")) ?: continue
        val normVer = stable.toString()
        if (!seen.add(normVer)) continue
        entries.add(
            stable to
                UpdateReleaseNoteEntry(
                    versionName = normVer,
                    publishedAt = obj.optString("publishedAt", "").trim(),
                    notesMarkdown = extractReleaseNotesMarkdown(obj.optString("notesMarkdown", "")),
                )
        )
    }
    return entries.sortedByDescending { it.first }.take(10).map { it.second }
}

fun parsePrimaryManifestJson(
    rawJson: String,
    allowLoopbackHttp: Boolean = false,
): UpdateReleaseInfo? {
    val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    val schemaVersion = root.optInt("schemaVersion", 1)
    if (schemaVersion < 1) return null
    val tag = root.optString("tag", "").trim()
    val rawVersion = root.optString("versionName", "").trim().ifBlank { tag.removePrefix("v").removePrefix("V") }
    val stable = parseStableSemVer(rawVersion) ?: return null
    val versionName = stable.toString()
    val normalizedTag = tag.ifBlank { "v$versionName" }
    val apkUrl = root.optString("apkUrl", "").trim()
    if (!isAllowedUpdateUrl(apkUrl, allowLoopbackHttp)) return null
    val apkName = root.optString("apkName", "").trim().ifBlank { apkUrl.substringAfterLast('/') }
    if (apkName.isBlank()) return null
    val releaseUrl =
        root.optString("releaseUrl", "").trim().takeIf { isAllowedUpdateUrl(it, allowLoopbackHttp) }.orEmpty()
    val recentReleases = parseRecentReleasesArray(root.optJSONArray("recentReleases"))
    return UpdateReleaseInfo(
        schemaVersion = schemaVersion,
        tag = normalizedTag,
        versionName = versionName,
        versionCode = root.optLong("versionCode", 0L).coerceAtLeast(0L),
        minSdk = root.optInt("minSdk", 35).coerceAtLeast(1),
        publishedAt = root.optString("publishedAt", "").trim(),
        releaseUrl = releaseUrl,
        apkName = apkName,
        apkSize = root.optLong("apkSize", 0L).coerceAtLeast(0L),
        sha256 = normalizeSha256Hex(root.optString("sha256", "")),
        apkUrl = apkUrl,
        sha256SumsUrl = root.optString("sha256SumsUrl", "").trim()
            .takeIf { isAllowedUpdateUrl(it, allowLoopbackHttp) }.orEmpty(),
        notesMarkdown = extractReleaseNotesMarkdown(root.optString("notesMarkdown", "")),
        sourceLabel = "官网镜像",
        recentReleases = recentReleases,
    )
}

fun parseGitHubReleaseApiJson(
    rawJson: String,
    allowLoopbackHttp: Boolean = false,
): UpdateReleaseInfo? {
    val root = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
    return parseGitHubReleaseObject(root, allowLoopbackHttp)
}

private fun parseGitHubReleaseObject(
    root: JSONObject,
    allowLoopbackHttp: Boolean,
): UpdateReleaseInfo? {
    if (root.optBoolean("draft", false) || root.optBoolean("prerelease", false)) return null
    val tag = root.optString("tag_name", "").trim()
    val stable = parseStableSemVer(tag) ?: return null
    val versionName = stable.toString()
    val assets = root.optJSONArray("assets") ?: return null

    var chosenApk: JSONObject? = null
    var sumsUrl = ""
    for (i in 0 until assets.length()) {
        val asset = assets.optJSONObject(i) ?: continue
        val name = asset.optString("name", "").trim()
        val dlUrl = asset.optString("browser_download_url", "").trim()
        if (name.equals("SHA256SUMS.txt", ignoreCase = true) && isAllowedUpdateUrl(dlUrl, allowLoopbackHttp)) {
            sumsUrl = dlUrl
        }
        if (name.endsWith(".apk", ignoreCase = true) && isAllowedUpdateUrl(dlUrl, allowLoopbackHttp)) {
            if (chosenApk == null || name.contains("arm64-v8a", ignoreCase = true)) {
                chosenApk = asset
            }
        }
    }
    val apkObj = chosenApk ?: return null
    val apkName = apkObj.optString("name", "").trim()
    val apkUrl = apkObj.optString("browser_download_url", "").trim()
    val apkSize = apkObj.optLong("size", 0L).coerceAtLeast(0L)
    val digest = normalizeSha256Hex(apkObj.optString("digest", ""))
    val releaseUrl =
        root.optString("html_url", "").trim().takeIf { isAllowedUpdateUrl(it, allowLoopbackHttp) }.orEmpty()
    val publishedAt = root.optString("published_at", "").trim()
    val rawBody = root.optString("body", "")

    return UpdateReleaseInfo(
        schemaVersion = 1,
        tag = tag,
        versionName = versionName,
        versionCode = 0L,
        minSdk = 35,
        publishedAt = publishedAt,
        releaseUrl = releaseUrl,
        apkName = apkName,
        apkSize = apkSize,
        sha256 = digest,
        apkUrl = apkUrl,
        sha256SumsUrl = sumsUrl,
        notesMarkdown = extractReleaseNotesMarkdown(rawBody),
        sourceLabel = "GitHub Release",
    )
}

/**
 * Parses GitHub Releases list API (`releases?per_page=10`), skipping drafts & prereleases:
 * - Newest valid stable release with an APK asset becomes the target [UpdateReleaseInfo].
 * - All valid stable releases in the response populate `recentReleases` (up to 10, newest first).
 * - Also accepts a single JSONObject cleanly for backward compatibility.
 */
fun parseGitHubReleasesListApiJson(
    rawJson: String,
    allowLoopbackHttp: Boolean = false,
): UpdateReleaseInfo? {
    val trimmed = rawJson.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("{")) {
        return parseGitHubReleaseApiJson(trimmed, allowLoopbackHttp)
    }
    val arr = runCatching { JSONArray(trimmed) }.getOrNull() ?: return null
    var primaryRelease: UpdateReleaseInfo? = null
    val seen = LinkedHashSet<String>()
    val recent = ArrayList<Pair<SemVer, UpdateReleaseNoteEntry>>()

    for (i in 0 until arr.length()) {
        val obj = arr.optJSONObject(i) ?: continue
        if (obj.optBoolean("draft", false) || obj.optBoolean("prerelease", false)) continue
        val tag = obj.optString("tag_name", "").trim()
        val stable = parseStableSemVer(tag) ?: continue
        val normVer = stable.toString()
        if (primaryRelease == null) {
            val candidate = parseGitHubReleaseObject(obj, allowLoopbackHttp)
            if (candidate != null) {
                primaryRelease = candidate
            }
        }
        if (seen.add(normVer)) {
            recent.add(
                stable to
                    UpdateReleaseNoteEntry(
                        versionName = normVer,
                        publishedAt = obj.optString("published_at", "").trim(),
                        notesMarkdown = extractReleaseNotesMarkdown(obj.optString("body", "")),
                    )
            )
        }
    }
    val target = primaryRelease ?: return null
    val sortedRecent = recent.sortedByDescending { it.first }.take(10).map { it.second }
    return target.copy(recentReleases = sortedRecent)
}

/**
 * Resolves the ordered list of release note entries between `currentVersionName` (exclusive)
 * and `release.versionName` (inclusive), sorted newest-first and deduplicated by SemVer.
 * Falls back to a single entry built from `release.notesMarkdown` when `recentReleases` is empty.
 */
fun resolveCombinedReleaseNotes(
    release: UpdateReleaseInfo,
    currentVersionName: String,
): List<UpdateReleaseNoteEntry> {
    val curVer = parseInstalledSemVer(currentVersionName)
    val targetVer = parseStableSemVer(release.versionName)
    val matched = ArrayList<Pair<SemVer, UpdateReleaseNoteEntry>>()
    val seen = LinkedHashSet<String>()

    if (curVer != null && targetVer != null && release.recentReleases.isNotEmpty()) {
        for (entry in release.recentReleases) {
            val entryVer = parseStableSemVer(entry.versionName) ?: continue
            if (entryVer > curVer && entryVer <= targetVer) {
                val norm = entryVer.toString()
                if (seen.add(norm)) {
                    matched.add(entryVer to entry.copy(versionName = norm))
                }
            }
        }
    }

    if (matched.isNotEmpty()) {
        return matched.sortedByDescending { it.first }.map { it.second }
    }
    return if (release.notesMarkdown.isNotBlank()) {
        listOf(
            UpdateReleaseNoteEntry(
                versionName = release.versionName,
                publishedAt = release.publishedAt,
                notesMarkdown = release.notesMarkdown,
            )
        )
    } else {
        emptyList()
    }
}

fun parseSha256SumsText(rawText: String, targetApkName: String): String {
    val cleanTarget = targetApkName.trim()
    if (cleanTarget.isEmpty() || rawText.isBlank()) return ""
    for (line in rawText.lineSequence()) {
        val m = SHA256SUMS_LINE_REGEX.matchEntire(line) ?: continue
        val hash = m.groupValues[1].lowercase(Locale.US)
        val fileRef = m.groupValues[2].trim()
        val baseName = fileRef.substringAfterLast('/')
        if (fileRef == cleanTarget || baseName == cleanTarget) {
            return hash
        }
    }
    return ""
}

fun serializeUpdateReleaseInfo(info: UpdateReleaseInfo): String {
    val recentArr = JSONArray()
    for (entry in info.recentReleases) {
        recentArr.put(
            JSONObject()
                .put("versionName", entry.versionName)
                .put("publishedAt", entry.publishedAt)
                .put("notesMarkdown", entry.notesMarkdown)
        )
    }
    return JSONObject()
        .put("schemaVersion", info.schemaVersion)
        .put("tag", info.tag)
        .put("versionName", info.versionName)
        .put("versionCode", info.versionCode)
        .put("minSdk", info.minSdk)
        .put("publishedAt", info.publishedAt)
        .put("releaseUrl", info.releaseUrl)
        .put("apkName", info.apkName)
        .put("apkSize", info.apkSize)
        .put("sha256", info.sha256)
        .put("apkUrl", info.apkUrl)
        .put("sha256SumsUrl", info.sha256SumsUrl)
        .put("notesMarkdown", info.notesMarkdown)
        .put("sourceLabel", info.sourceLabel)
        .put("recentReleases", recentArr)
        .toString()
}

fun deserializeUpdateReleaseInfo(
    rawJson: String?,
    allowLoopbackHttp: Boolean = false,
): UpdateReleaseInfo? {
    val raw = rawJson?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val parsed = parsePrimaryManifestJson(raw, allowLoopbackHttp) ?: return null
    val root = runCatching { JSONObject(raw) }.getOrNull() ?: return parsed
    val storedSource = root.optString("sourceLabel", "").trim()
    return if (storedSource.isNotEmpty()) parsed.copy(sourceLabel = storedSource) else parsed
}

/**
 * Extracts concise user-facing release notes:
 * 1. Prefers content enclosed in `<!-- release-notes:start -->` ... `<!-- release-notes:end -->`.
 * 2. Otherwise strips leading `PureVideo \`vX.Y.Z\`...` banner line and trailing `### 安装方式` section.
 */
fun extractReleaseNotesMarkdown(rawBody: String?): String {
    val body = rawBody?.replace("\r\n", "\n")?.trim().orEmpty()
    if (body.isEmpty()) return ""
    RELEASE_NOTES_MARKER_REGEX.find(body)?.let { m ->
        val inner = m.groupValues[1].trim()
        if (inner.isNotEmpty()) return inner
    }
    val lines = body.lines().toMutableList()
    while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
    if (lines.isNotEmpty() && lines.first().trimStart().startsWith("PureVideo", ignoreCase = true)) {
        lines.removeAt(0)
    }
    val out = ArrayList<String>(lines.size)
    for (line in lines) {
        if (INSTALL_FOOTER_REGEX.matches(line)) break
        out.add(line)
    }
    return out.joinToString("\n").trim()
}

fun parseMarkdownInlineRuns(raw: String): List<MarkdownInline> {
    if (raw.isEmpty()) return emptyList()
    val cleaned = MD_LINK_REGEX.replace(raw) { it.groupValues[1] }
    val runs = ArrayList<MarkdownInline>()
    var cursor = 0
    for (m in INLINE_TOKEN_REGEX.findAll(cleaned)) {
        if (m.range.first > cursor) {
            runs.add(MarkdownInline.Plain(cleaned.substring(cursor, m.range.first)))
        }
        val boldText = m.groupValues[2]
        val codeText = m.groupValues[3]
        when {
            boldText.isNotEmpty() -> runs.add(MarkdownInline.Bold(boldText))
            codeText.isNotEmpty() -> runs.add(MarkdownInline.Code(codeText))
        }
        cursor = m.range.last + 1
    }
    if (cursor < cleaned.length) {
        runs.add(MarkdownInline.Plain(cleaned.substring(cursor)))
    }
    return runs
}

fun parseReleaseNotesBlocks(markdown: String?): List<MarkdownBlock> {
    val clean = extractReleaseNotesMarkdown(markdown)
    if (clean.isEmpty()) return emptyList()
    val blocks = ArrayList<MarkdownBlock>()
    for (rawLine in clean.lineSequence()) {
        val line = rawLine.trim()
        if (line.isEmpty() || line == "---") continue
        when {
            line.startsWith("### ") ->
                blocks.add(MarkdownBlock.Heading(line.removePrefix("### ").trim()))
            line.startsWith("## ") ->
                blocks.add(MarkdownBlock.Heading(line.removePrefix("## ").trim()))
            line.startsWith("# ") ->
                blocks.add(MarkdownBlock.Heading(line.removePrefix("# ").trim()))
            line.startsWith("- ") || line.startsWith("* ") || line.startsWith("• ") -> {
                val itemText = line.substring(2).trim()
                if (itemText.isNotEmpty()) {
                    blocks.add(MarkdownBlock.Bullet(parseMarkdownInlineRuns(itemText)))
                }
            }
            else -> blocks.add(MarkdownBlock.Paragraph(parseMarkdownInlineRuns(line)))
        }
    }
    return blocks
}

fun evaluateUpdateCheckThrottle(
    manual: Boolean,
    nowMs: Long,
    lastCheckMs: Long,
    lastStatus: String,
    successIntervalMs: Long = UPDATE_SUCCESS_THROTTLE_MS,
    failureBackoffMs: Long = UPDATE_FAILURE_BACKOFF_MS,
): CheckThrottleDecision {
    if (manual || lastCheckMs <= 0L) return CheckThrottleDecision.ALLOW
    val elapsed = (nowMs - lastCheckMs).coerceAtLeast(0L)
    return when (lastStatus) {
        UPDATE_STATUS_OK ->
            if (elapsed < successIntervalMs) CheckThrottleDecision.SKIP_RECENT_SUCCESS
            else CheckThrottleDecision.ALLOW
        UPDATE_STATUS_ERROR ->
            if (elapsed < failureBackoffMs) CheckThrottleDecision.SKIP_FAILURE_BACKOFF
            else CheckThrottleDecision.ALLOW
        else -> CheckThrottleDecision.ALLOW
    }
}

fun shouldShowUpdateOrb(
    isEligible: Boolean,
    isPlayer: Boolean,
    hasActiveDownloadOrReady: Boolean,
    availableVersion: String,
    skippedVersion: String,
): Boolean {
    if (!isEligible || isPlayer) return false
    if (hasActiveDownloadOrReady) return true
    return availableVersion.isNotBlank() && availableVersion != skippedVersion
}

fun shouldScheduleSilentUpdateCheck(
    isEligible: Boolean,
    isPlayer: Boolean,
    autoCheckEnabled: Boolean,
): Boolean = isEligible && !isPlayer && autoCheckEnabled

fun shouldPlayUpdateDiscoveryChime(
    isEligible: Boolean,
    isPlayer: Boolean,
    releaseVersion: String,
    notifiedVersion: String,
    skippedVersion: String,
    soundEnabled: Boolean = true,
): Boolean =
    isEligible &&
        !isPlayer &&
        soundEnabled &&
        releaseVersion.isNotBlank() &&
        releaseVersion != notifiedVersion &&
        releaseVersion != skippedVersion

fun computeRequiredUpdateStorageBytes(apkSize: Long): Long =
    maxOf(apkSize.coerceAtLeast(0L) * 2L + UPDATE_EXTRA_RESERVE_BYTES, UPDATE_MIN_FREE_FLOOR_BYTES)

fun checkUpdateStorageSpace(apkSize: Long, availableBytes: Long): StorageSpaceCheck {
    val safeAvail = availableBytes.coerceAtLeast(0L)
    val required = computeRequiredUpdateStorageBytes(apkSize)
    val deficit = (required - safeAvail).coerceAtLeast(0L)
    val allowed = safeAvail >= required
    val msg =
        if (allowed) ""
        else "机身剩余空间不足（可用 ${formatOfflineBytes(safeAvail)}，更新至少需要 ${formatOfflineBytes(required)}）"
    return StorageSpaceCheck(
        allowed = allowed,
        requiredBytes = required,
        availableBytes = safeAvail,
        deficitBytes = deficit,
        message = msg,
    )
}

fun formatPublishedDate(iso8601: String?): String {
    val raw = iso8601?.trim().orEmpty()
    if (raw.length >= 10 && raw[4] == '-' && raw[7] == '-') {
        return raw.substring(0, 10)
    }
    return raw
}

fun sanitizeUpdateApkFilename(tag: String): String {
    val safe = tag.trim().replace(Regex("""[^A-Za-z0-9._-]"""), "_").ifBlank { "latest" }
    return "PureVideo-$safe.apk"
}

/**
 * Fail-closed archive metadata & signature verification before launching the system installer:
 * 1. Package name must match the running app exactly.
 * 2. Archive `longVersionCode` must be strictly greater than installed `longVersionCode`.
 * 3. Archive signing certificate SHA-256 must match both the running app's certificate AND
 *    `OFFICIAL_RELEASE_CERT_SHA256` (in production builds).
 */
fun verifyArchiveMetadata(
    expectedPackageName: String,
    currentVersionCode: Long,
    archivePackageName: String?,
    archiveVersionCode: Long,
    archiveCertSha256s: Set<String>,
    currentCertSha256s: Set<String>,
    officialCertSha256: String = OFFICIAL_RELEASE_CERT_SHA256,
    allowDebugSignatureMatch: Boolean = false,
): ArchiveVerifyResult {
    if (archivePackageName.isNullOrBlank() || archivePackageName != expectedPackageName) {
        return ArchiveVerifyResult(
            ok = false,
            reason = "安装包标识符不匹配（期望 $expectedPackageName，实际 ${archivePackageName ?: "未知"}）",
        )
    }
    if (archiveVersionCode <= currentVersionCode) {
        return ArchiveVerifyResult(
            ok = false,
            reason = "安装包版本号未高于当前版本（$archiveVersionCode <= $currentVersionCode）",
        )
    }
    val normArchive = archiveCertSha256s.map(::normalizeSha256Hex).filter { it.isNotEmpty() }.toSet()
    if (normArchive.isEmpty()) {
        return ArchiveVerifyResult(ok = false, reason = "无法读取安装包签名证书")
    }
    val normCurrent = currentCertSha256s.map(::normalizeSha256Hex).filter { it.isNotEmpty() }.toSet()
    if (allowDebugSignatureMatch) {
        return if (normArchive.intersect(normCurrent).isNotEmpty()) {
            ArchiveVerifyResult(ok = true)
        } else {
            ArchiveVerifyResult(ok = false, reason = "安装包签名与当前调试包不一致")
        }
    }
    val normOfficial = normalizeSha256Hex(officialCertSha256)
    if (normOfficial.isEmpty() || normOfficial !in normArchive || normOfficial !in normCurrent) {
        return ArchiveVerifyResult(
            ok = false,
            reason = "安装包签名证书校验失败（与官方正式版证书不匹配）",
        )
    }
    return ArchiveVerifyResult(ok = true)
}

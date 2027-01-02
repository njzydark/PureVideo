package dev.njzy.purevideo.core.scene.director

import dev.njzy.purevideo.core.model.Chapter
import dev.njzy.purevideo.core.model.ExternalMediaIds
import dev.njzy.purevideo.core.scene.normalizeSceneId
import java.util.Locale
import kotlin.math.abs

const val DIRECTOR_PRELOAD_LEAD_MS = 15_000L
const val DIRECTOR_SEEK_DEBOUNCE_MS = 600L
const val DIRECTOR_SEEK_JUMP_THRESHOLD_MS = 2_500L

enum class DirectorMatchPriority(val rank: Int) {
    NONE(0),
    TITLE_PATTERN(1),
    TMDB_ID(2),
    IMDB_ID(3),
}

data class MatchedDirectorScript(
    val spec: DirectorScriptSpec,
    val priority: DirectorMatchPriority,
    val matchedBy: String,
)

/**
 * Pure JVM matcher selecting the highest-priority [DirectorScriptSpec] for a playing media item.
 * Strict matching precedence: **IMDb ID > TMDB ID > Title regex/substring pattern**.
 */
fun matchBestDirectorScript(
    scripts: List<DirectorScriptSpec>,
    externalIds: ExternalMediaIds?,
    title: String,
): MatchedDirectorScript? {
    val normImdb = normalizeImdbToken(externalIds?.imdbId)
    val normTmdb = normalizeTmdbToken(externalIds?.tmdbId)
    val cleanTitle = title.trim()

    var best: MatchedDirectorScript? = null
    for (spec in scripts) {
        val candidate = evaluateSingleScriptMatch(spec, normImdb, normTmdb, cleanTitle) ?: continue
        if (best == null || candidate.priority.rank > best.priority.rank) {
            best = candidate
        }
    }
    return best
}

private fun evaluateSingleScriptMatch(
    spec: DirectorScriptSpec,
    normImdb: String,
    normTmdb: String,
    cleanTitle: String,
): MatchedDirectorScript? {
    if (normImdb.isNotEmpty()) {
        val matched = spec.match.imdbIds.firstOrNull { normalizeImdbToken(it) == normImdb }
        if (matched != null) {
            return MatchedDirectorScript(spec, DirectorMatchPriority.IMDB_ID, "IMDb $normImdb")
        }
    }
    if (normTmdb.isNotEmpty()) {
        val matched = spec.match.tmdbIds.firstOrNull { normalizeTmdbToken(it) == normTmdb }
        if (matched != null) {
            return MatchedDirectorScript(spec, DirectorMatchPriority.TMDB_ID, "TMDB $normTmdb")
        }
    }
    if (cleanTitle.isNotEmpty()) {
        val matched = spec.match.titlePatterns.firstOrNull { pattern -> matchesPatternSafe(cleanTitle, pattern) }
        if (matched != null) {
            return MatchedDirectorScript(spec, DirectorMatchPriority.TITLE_PATTERN, "标题匹配")
        }
    }
    return null
}

internal fun normalizeImdbToken(raw: String?): String {
    val trimmed = raw?.trim()?.lowercase(Locale.US).orEmpty()
    if (trimmed.isEmpty()) return ""
    return if (trimmed.startsWith("tt")) trimmed else if (trimmed.all { it.isDigit() }) "tt$trimmed" else trimmed
}

internal fun normalizeTmdbToken(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    return trimmed.removePrefix("tmdb:").removePrefix("movie:").removePrefix("tv:").trim()
}

internal fun matchesPatternSafe(text: String, pattern: String): Boolean {
    val p = pattern.trim()
    if (p.isEmpty() || text.isEmpty()) return false
    return runCatching {
        Regex(p, RegexOption.IGNORE_CASE).containsMatchIn(text)
    }.getOrElse {
        text.contains(p, ignoreCase = true)
    }
}

/** Resolves the active chapter title at [positionMs] via binary search on chapter timestamps. */
fun resolveChapterTitleAt(chapters: List<Chapter>, positionMs: Long): String {
    if (chapters.isEmpty() || positionMs < 0L) return ""
    val sorted = chapters.sortedBy { it.at }
    var lo = 0
    var hi = sorted.size - 1
    var best = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (sorted[mid].at <= positionMs) {
            best = mid
            lo = mid + 1
        } else {
            hi = mid - 1
        }
    }
    return if (best >= 0) sorted[best].name.trim() else ""
}

data class DirectorEvaluation(
    val activeCue: DirectorCue? = null,
    val switchToCue: DirectorCue? = null,
    val preloadSceneId: String? = null,
    val missingSceneId: String? = null,
    val pendingDebounce: Boolean = false,
    val userOverrode: Boolean = false,
    val enabled: Boolean = true,
)

/**
 * Pure JVM timeline scene director engine:
 * - Binary-searches time-ordered cues (`startMs`) and supports chapter-regex cues (`chapterPattern`).
 * - Emits `T - 15s` silent background preload signals so the next `.glb` scene mounts with 0 ms hitch.
 * - Debounces scrubbing & seek jumps by `600 ms` so fast-forwarding never thrashes scene switches.
 * - Honors user sovereignty: manual scene changes yield automatic control for the current session;
 *   uninstalled scenes degrade cleanly to a single non-blocking notice while staying on current scene.
 */
class SceneDirectorEngine(
    val script: DirectorScriptSpec,
    initialEnabled: Boolean = true,
    private val preloadLeadMs: Long = DIRECTOR_PRELOAD_LEAD_MS,
    private val seekDebounceMs: Long = DIRECTOR_SEEK_DEBOUNCE_MS,
    private val seekJumpThresholdMs: Long = DIRECTOR_SEEK_JUMP_THRESHOLD_MS,
) {
    private val timedCues: List<DirectorCue> =
        script.cues
            .filter { it.chapterPattern.isBlank() }
            .sortedBy { it.startMs }

    private val chapterCues: List<DirectorCue> =
        script.cues
            .filter { it.chapterPattern.isNotBlank() }
            .sortedBy { it.startMs }

    private val allChronologicalCues: List<DirectorCue> =
        script.cues.sortedBy { it.startMs }

    var enabled: Boolean = initialEnabled
        private set

    var userOverrodeSession: Boolean = false
        private set

    var lastAppliedCueId: String? = null
        private set

    var lastAppliedSceneId: String? = null
        private set

    private var lastObservedPositionMs: Long = Long.MIN_VALUE
    private var lastScrubOrJumpAtMs: Long = Long.MIN_VALUE
    private var debouncePending: Boolean = false
    private val preloadedSceneIds = LinkedHashSet<String>()
    private val notifiedMissingSceneIds = LinkedHashSet<String>()

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (!value) {
            debouncePending = false
        }
    }

    /** Called immediately when the user manually chooses a scene; yields director control for this session. */
    fun onUserManualSceneChange() {
        userOverrodeSession = true
        debouncePending = false
    }

    /** Allows the user to explicitly hand control back to the director mid-session. */
    fun resumeAutoControl() {
        userOverrodeSession = false
        lastAppliedCueId = null
        debouncePending = false
    }

    /** Binary-searches the latest timed cue whose `startMs <= positionMs`. */
    internal fun binarySearchTimedCueIndex(positionMs: Long): Int {
        if (timedCues.isEmpty() || positionMs < 0L) return -1
        var lo = 0
        var hi = timedCues.size - 1
        var best = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (timedCues[mid].startMs <= positionMs) {
                best = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return best
    }

    /** Finds the effective cue for `(positionMs, chapterTitle)`. */
    fun resolveCueAt(positionMs: Long, chapterTitle: String = ""): DirectorCue? {
        if (positionMs < 0L) return null
        val cleanChapter = chapterTitle.trim()
        if (cleanChapter.isNotEmpty() && chapterCues.isNotEmpty()) {
            val chapterMatch =
                chapterCues.lastOrNull { cue ->
                    cue.startMs <= positionMs && matchesPatternSafe(cleanChapter, cue.chapterPattern)
                }
            if (chapterMatch != null) return chapterMatch
        }
        val idx = binarySearchTimedCueIndex(positionMs)
        return if (idx >= 0) timedCues[idx] else null
    }

    fun evaluate(
        positionMs: Long,
        chapterTitle: String = "",
        nowMs: Long,
        isScrubbing: Boolean = false,
        installedSceneIds: Set<String>,
    ): DirectorEvaluation {
        val safePos = positionMs.coerceAtLeast(0L)
        if (!enabled || userOverrodeSession) {
            lastObservedPositionMs = safePos
            return DirectorEvaluation(
                activeCue = resolveCueAt(safePos, chapterTitle),
                userOverrode = userOverrodeSession,
                enabled = enabled,
            )
        }

        // Detect scrubbing or non-contiguous seek jumps (e.g. +10s/-10s/chapter jump/timeline click)
        val jumped =
            lastObservedPositionMs != Long.MIN_VALUE &&
                abs(safePos - lastObservedPositionMs) > seekJumpThresholdMs
        lastObservedPositionMs = safePos

        if (isScrubbing) {
            lastScrubOrJumpAtMs = nowMs
            debouncePending = true
            return DirectorEvaluation(
                activeCue = resolveCueAt(safePos, chapterTitle),
                pendingDebounce = true,
                enabled = true,
            )
        }

        if (jumped) {
            lastScrubOrJumpAtMs = nowMs
            debouncePending = true
        }

        val targetCue = resolveCueAt(safePos, chapterTitle)

        // Check T - 15s silent preload for the upcoming chronological cue even while steady
        val preloadId = findUpcomingPreloadSceneId(safePos, installedSceneIds)

        if (debouncePending) {
            if (lastScrubOrJumpAtMs != Long.MIN_VALUE && nowMs - lastScrubOrJumpAtMs < seekDebounceMs) {
                return DirectorEvaluation(
                    activeCue = targetCue,
                    preloadSceneId = preloadId,
                    pendingDebounce = true,
                    enabled = true,
                )
            }
            debouncePending = false
        }

        if (targetCue == null) {
            return DirectorEvaluation(
                activeCue = null,
                preloadSceneId = preloadId,
                enabled = true,
            )
        }

        val targetSceneId = targetCue.canonicalSceneId
        if (targetCue.id == lastAppliedCueId) {
            return DirectorEvaluation(
                activeCue = targetCue,
                preloadSceneId = preloadId,
                enabled = true,
            )
        }

        val normalizedInstalled = installedSceneIds.map { normalizeSceneId(it) }.toSet()
        if (targetSceneId !in normalizedInstalled) {
            val shouldNotify = notifiedMissingSceneIds.add(targetSceneId)
            return DirectorEvaluation(
                activeCue = targetCue,
                preloadSceneId = preloadId,
                missingSceneId = if (shouldNotify) targetSceneId else null,
                enabled = true,
            )
        }

        lastAppliedCueId = targetCue.id
        lastAppliedSceneId = targetSceneId
        return DirectorEvaluation(
            activeCue = targetCue,
            switchToCue = targetCue,
            preloadSceneId = preloadId,
            enabled = true,
        )
    }

    private fun findUpcomingPreloadSceneId(positionMs: Long, installedSceneIds: Set<String>): String? {
        if (allChronologicalCues.isEmpty()) return null
        val normalizedInstalled = installedSceneIds.map { normalizeSceneId(it) }.toSet()
        // Binary search first cue strictly ahead of positionMs
        var lo = 0
        var hi = allChronologicalCues.size - 1
        var nextIdx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (allChronologicalCues[mid].startMs > positionMs) {
                nextIdx = mid
                hi = mid - 1
            } else {
                lo = mid + 1
            }
        }
        if (nextIdx < 0) return null
        val nextCue = allChronologicalCues[nextIdx]
        val deltaMs = nextCue.startMs - positionMs
        if (deltaMs !in 1L..preloadLeadMs) return null
        val nextSceneId = nextCue.canonicalSceneId
        if (nextSceneId !in normalizedInstalled) return null
        if (nextSceneId == lastAppliedSceneId) return null
        return if (preloadedSceneIds.add(nextSceneId)) nextSceneId else null
    }
}

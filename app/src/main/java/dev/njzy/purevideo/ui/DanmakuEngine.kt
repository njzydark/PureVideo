package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.foundation.layout.zOffset
import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.resolveOnScreenDanmakuZOffsetDp
import dev.njzy.purevideo.core.model.sanitizePlaybackSpeed
import dev.njzy.purevideo.core.source.Dan
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.distinctUntilChanged

const val DANMAKU_SEGMENT_DURATION_MS = 360_000L
const val DANMAKU_PREFETCH_LEAD_MS = 18_000L
const val DANMAKU_BOUNDARY_RETAIN_TAIL_MS = 10_000L

const val DEFAULT_MAX_SCROLL_DANMAKU = 52
const val DEFAULT_MAX_TOP_DANMAKU = 7
const val DEFAULT_MAX_BOTTOM_DANMAKU = 7
const val DANMAKU_SCROLL_BASE_DURATION_MS = 8_000.0
const val DANMAKU_CENTER_BASE_DURATION_MS = 4_800.0
const val DANMAKU_HARD_SNAP_DRIFT_MS = 160.0

/**
 * Pure JVM VSync phase-locked monotonic playhead clock for 90 Hz danmaku interpolation.
 * Decouples visual motion from 65 ms (`~15 Hz`) ExoPlayer polling while snapping instantaneously
 * on seek, pause, resume, playback speed changes, or large clock discontinuities.
 */
class DanmakuPlayheadClock(
    private val hardSnapThresholdMs: Double = DANMAKU_HARD_SNAP_DRIFT_MS,
) {
    private var anchorPosMs: Double = 0.0
    private var anchorMonoNs: Long = 0L
    private var playbackSpeed: Float = 1f
    private var playing: Boolean = false
    private var initialized: Boolean = false

    val isPlaying: Boolean
        get() = playing

    fun syncAnchor(
        reportedPosMs: Long,
        monoNs: Long,
        isPlaying: Boolean,
        playbackSpeed: Float = 1f,
        forceSnap: Boolean = false,
    ) {
        val safePos = reportedPosMs.coerceAtLeast(0L).toDouble()
        val safeSpeed = sanitizePlaybackSpeed(playbackSpeed)
        if (!initialized || forceSnap || !isPlaying || !this.playing || abs(safeSpeed - this.playbackSpeed) > 0.001f) {
            anchorPosMs = safePos
            anchorMonoNs = monoNs
            this.playbackSpeed = safeSpeed
            this.playing = isPlaying
            initialized = true
            return
        }
        val predicted = currentPositionMs(monoNs)
        val drift = safePos - predicted
        if (abs(drift) >= hardSnapThresholdMs) {
            anchorPosMs = safePos
            anchorMonoNs = monoNs
        } else if (abs(drift) >= 12.0) {
            // Gentle PLL correction absorbs minor decoder jitter without visible horizontal hops
            anchorPosMs = (predicted + drift * 0.25).coerceAtLeast(0.0)
            anchorMonoNs = monoNs
        }
        this.playbackSpeed = safeSpeed
        this.playing = true
    }

    fun currentPositionMs(monoNs: Long): Double {
        if (!initialized) return 0.0
        if (!playing) return anchorPosMs
        val elapsedMs = (monoNs - anchorMonoNs).coerceAtLeast(0L) / 1_000_000.0
        return (anchorPosMs + elapsedMs * playbackSpeed).coerceAtLeast(0.0)
    }

    fun reset() {
        anchorPosMs = 0.0
        anchorMonoNs = 0L
        playbackSpeed = 1f
        playing = false
        initialized = false
    }
}

/**
 * Pure JVM helper returning `(currentSegment, prefetchNextSegment?)` for 6-minute Bilibili
 * danmaku segments, triggering prefetch [prefetchLeadMs] before each boundary so comments
 * never evaporate at 06:00 / 12:00 / 18:00 transitions.
 */
fun resolveDanmakuSegmentPlan(
    positionMs: Long,
    segmentDurationMs: Long = DANMAKU_SEGMENT_DURATION_MS,
    prefetchLeadMs: Long = DANMAKU_PREFETCH_LEAD_MS,
): Pair<Long, Long?> {
    val safePos = positionMs.coerceAtLeast(0L)
    val safeSegDur = segmentDurationMs.coerceAtLeast(1_000L)
    val curSeg = (safePos / safeSegDur) + 1L
    val offsetInSeg = safePos % safeSegDur
    val nextSeg =
        if (offsetInSeg >= (safeSegDur - prefetchLeadMs.coerceAtLeast(0L)).coerceAtLeast(0L)) {
            curSeg + 1L
        } else {
            null
        }
    return curSeg to nextSeg
}

/**
 * Merges current/previous/prefetched Bilibili danmaku segments into a single deduplicated,
 * timestamp-sorted list, optionally retaining only the trailing tail (`at >= retainMinAtMs`)
 * of the outgoing segment.
 */
fun mergeDanmakuSegments(
    primary: List<Dan>,
    secondary: List<Dan>,
    retainPrimaryMinAtMs: Long = 0L,
): List<Dan> {
    if (primary.isEmpty() && secondary.isEmpty()) return emptyList()
    val merged = ArrayList<Dan>(primary.size + secondary.size)
    val seen = HashSet<String>(primary.size + secondary.size)
    fun append(list: List<Dan>, minAt: Long) {
        for (d in list) {
            if (d.at < minAt) continue
            val key = "${d.at}|${d.mode}|${d.color}|${d.text}"
            if (seen.add(key)) merged.add(d)
        }
    }
    append(primary, retainPrimaryMinAtMs)
    append(secondary, 0L)
    merged.sortBy { it.at }
    return merged
}

/**
 * O(log N) binary-search window signature for `BiliDanmakuStreamTab` so `foldDanmakuStream`
 * skips redundant regex folding whenever the visible window indices have not changed.
 */
data class DanmakuStreamWindowSignature(
    val startIdx: Int,
    val endExclusive: Int,
    val activeIdx: Int,
)

fun computeDanmakuStreamWindowSignature(
    danmaku: List<Dan>,
    currentTimeMs: Long,
    lookBehindMs: Long = 240_000L,
    lookAheadMs: Long = 500L,
    maxItems: Int = 720,
): DanmakuStreamWindowSignature {
    if (danmaku.isEmpty()) return DanmakuStreamWindowSignature(0, 0, -1)
    val cutoffHi = currentTimeMs + lookAheadMs.coerceAtLeast(0L)
    val cutoffLo = (currentTimeMs - lookBehindMs.coerceAtLeast(0L)).coerceAtLeast(0L)

    var lo = 0
    var hi = danmaku.size
    while (lo < hi) {
        val mid = (lo + hi) ushr 1
        if (danmaku[mid].at <= cutoffHi) lo = mid + 1 else hi = mid
    }
    val endExclusive = lo
    if (endExclusive == 0) {
        return DanmakuStreamWindowSignature(0, minOf(maxItems, 24, danmaku.size), -1)
    }

    var lo2 = 0
    var hi2 = endExclusive
    while (lo2 < hi2) {
        val mid = (lo2 + hi2) ushr 1
        if (danmaku[mid].at < cutoffLo) lo2 = mid + 1 else hi2 = mid
    }
    val startIdx = maxOf(lo2, endExclusive - maxItems).coerceIn(0, endExclusive)

    var alo = startIdx
    var ahi = endExclusive
    while (alo < ahi) {
        val mid = (alo + ahi) ushr 1
        if (danmaku[mid].at <= currentTimeMs) alo = mid + 1 else ahi = mid
    }
    val activeIdx = (alo - 1 - startIdx).coerceAtLeast(-1)
    return DanmakuStreamWindowSignature(startIdx, endExclusive, activeIdx)
}

enum class DanmakuTrackType {
    SCROLL,
    TOP,
    BOTTOM,
}

data class ActiveDanmakuItem(
    val key: String,
    val dan: Dan,
    val trackType: DanmakuTrackType,
    val lane: Int,
    val startMs: Long,
    val durationMs: Double,
    val fontSizePx: Float,
    val widthPx: Float,
    val topY: Float,
    val laneHeight: Float,
    val minGapPx: Float,
) {
    fun computeX(nowMs: Double, videoW: Float): Float =
        if (trackType == DanmakuTrackType.SCROLL) {
            val progress = ((nowMs - startMs) / durationMs).toFloat()
            videoW - (videoW + widthPx) * progress
        } else {
            val sidePad = videoW * 0.04f
            val maxX = (videoW - widthPx - sidePad).coerceAtLeast(0f)
            val minX = min(sidePad, maxX)
            ((videoW - widthPx) * 0.5f).coerceIn(minX, maxX)
        }

    fun isExpired(nowMs: Double): Boolean =
        nowMs > startMs + durationMs || nowMs < startMs - 100.0
}

/**
 * Pure JVM stateful danmaku scheduler:
 * - Binary-search / cursor active window (no per-frame O(N) full scan).
 * - Stateful non-colliding lane assignment using rear-end overtake math so active danmaku
 *   never jump lanes or flicker mid-flight.
 * - Hard concurrent caps (`maxScroll`, `maxTop`, `maxBottom`) to prevent frame drops during
 *   dense high-energy bursts.
 */
class DanmakuScheduler(
    val maxScrollConcurrent: Int = DEFAULT_MAX_SCROLL_DANMAKU,
    val maxTopConcurrent: Int = DEFAULT_MAX_TOP_DANMAKU,
    val maxBottomConcurrent: Int = DEFAULT_MAX_BOTTOM_DANMAKU,
    private val minGapPx: Float = 36f,
) {
    private var sortedSource: List<Dan> = emptyList()
    private var cursor: Int = 0
    private var lastStepMs: Double = Double.NaN
    private var lastLayoutSig: String = ""

    private val scrollActive = ArrayList<ActiveDanmakuItem>(maxScrollConcurrent)
    private val topActive = ArrayList<ActiveDanmakuItem>(maxTopConcurrent)
    private val bottomActive = ArrayList<ActiveDanmakuItem>(maxBottomConcurrent)
    private val activeKeys = HashSet<String>(maxScrollConcurrent + maxTopConcurrent + maxBottomConcurrent)

    val activeScrollItems: List<ActiveDanmakuItem>
        get() = scrollActive
    val activeTopItems: List<ActiveDanmakuItem>
        get() = topActive
    val activeBottomItems: List<ActiveDanmakuItem>
        get() = bottomActive

    val totalActiveCount: Int
        get() = scrollActive.size + topActive.size + bottomActive.size

    private fun danKey(d: Dan, ordinal: Int): String = "${d.at}|${d.mode}|${d.color}|${d.text}|$ordinal"

    fun setDanmakuList(items: List<Dan>, resetActive: Boolean = false) {
        var isSorted = true
        for (i in 1 until items.size) {
            if (items[i].at < items[i - 1].at) {
                isSorted = false
                break
            }
        }
        sortedSource = if (isSorted) items else items.sortedBy { it.at }
        if (resetActive || lastStepMs.isNaN()) {
            clearActive()
            lastStepMs = Double.NaN
            cursor = 0
        } else {
            // Seamless segment prefetch/merge: reposition cursor without clearing flying danmaku
            cursor = lowerBoundByAt(sortedSource, (lastStepMs - 50.0).toLong().coerceAtLeast(0L))
        }
    }

    fun clearActive() {
        scrollActive.clear()
        topActive.clear()
        bottomActive.clear()
        activeKeys.clear()
    }

    fun step(
        nowMs: Double,
        videoW: Float,
        videoH: Float,
        areaRatio: Float,
        speed: Float,
        dmScale: Float,
        measureWidthAtFontPx: (String, Float) -> Float,
        fontRefHeightPx: Float = videoH,
        alignBottomUp: Boolean = false,
        maxLanes: Int? = null,
        dmScaleCap: Float? = null,
    ) {
        val safeW = videoW.coerceAtLeast(1f)
        val safeH = videoH.coerceAtLeast(1f)
        val safeFontRefH = fontRefHeightPx.coerceAtLeast(1f)
        val safeSpeed = speed.coerceIn(0.4f, 3.0f)
        val maxScale = (dmScaleCap?.takeIf { it.isFinite() } ?: 1.6f).coerceIn(0.65f, 1.6f)
        val safeScale = dmScale.coerceIn(0.65f, maxScale)
        val clampedArea = areaRatio.coerceIn(0.2f, 1f)
        val laneCap = maxLanes?.coerceAtLeast(1)

        val layoutSig =
            "${safeW.roundToInt()}x${safeH.roundToInt()}:${safeFontRefH.roundToInt()}:${if (alignBottomUp) 1 else 0}:${laneCap ?: 0}:${(maxScale * 100).roundToInt()}:${(clampedArea * 100).roundToInt()}:${(safeScale * 100).roundToInt()}:${(safeSpeed * 100).roundToInt()}"
        val layoutChanged = lastLayoutSig.isNotEmpty() && lastLayoutSig != layoutSig
        lastLayoutSig = layoutSig

        val scrollDurationMs = DANMAKU_SCROLL_BASE_DURATION_MS / safeSpeed
        val centerDurationMs = (DANMAKU_CENTER_BASE_DURATION_MS / safeSpeed).coerceIn(2_000.0, 8_000.0)

        val jumped =
            lastStepMs.isNaN() ||
                nowMs < lastStepMs - 120.0 ||
                nowMs > lastStepMs + 2_500.0 ||
                layoutChanged
        if (jumped) {
            clearActive()
            val windowStart = (nowMs - 2_000.0).roundToLong().coerceAtLeast(0L)
            cursor = lowerBoundByAt(sortedSource, windowStart)
        } else {
            evictExpired(scrollActive, nowMs)
            evictExpired(topActive, nowMs)
            evictExpired(bottomActive, nowMs)
        }

        val laneHeight = (safeFontRefH * (36f / 720f) * safeScale).coerceIn(16f, safeH)
        val topMargin = (if (alignBottomUp) safeH * 0.03f else safeH * 0.022f).coerceAtLeast(2f)
        val bottomMargin = (if (alignBottomUp) safeH * 0.04f else safeH * 0.025f).coerceAtLeast(if (alignBottomUp) 6f else 2f)
        val maxTop = (safeH - laneHeight).coerceAtLeast(0f)
        val usableH =
            if (alignBottomUp) {
                (safeH - topMargin - bottomMargin).coerceAtLeast(laneHeight)
            } else {
                val areaBottom = (safeH * clampedArea).coerceAtMost((safeH - bottomMargin).coerceAtLeast(laneHeight))
                (areaBottom - topMargin).coerceAtLeast(laneHeight)
            }
        val rawScrollLanes = (usableH / laneHeight).toInt().coerceAtLeast(1)
        val scrollLanes = if (laneCap != null) min(rawScrollLanes, laneCap) else rawScrollLanes
        val bottomLanes =
            min(scrollLanes, ((safeH - bottomMargin - topMargin) / laneHeight).toInt().coerceAtLeast(1))
                .coerceAtLeast(1)

        var duplicateOrdinal = 0
        var prevAt = Long.MIN_VALUE
        while (cursor < sortedSource.size) {
            val d = sortedSource[cursor]
            if (d.at > nowMs) break
            if (d.at == prevAt) duplicateOrdinal++ else {
                prevAt = d.at
                duplicateOrdinal = 0
            }
            cursor++

            val trackType =
                if (alignBottomUp || laneCap == 1) {
                    // Above-screen marquee or dedicated single-row mode: route top/bottom static
                    // comments into collision-checked scroll lanes so they never overlap over text.
                    DanmakuTrackType.SCROLL
                } else {
                    when (d.mode) {
                        4 -> DanmakuTrackType.BOTTOM
                        5 -> DanmakuTrackType.TOP
                        else -> DanmakuTrackType.SCROLL
                    }
                }
            val durationMs = if (trackType == DanmakuTrackType.SCROLL) scrollDurationMs else centerDurationMs
            if (nowMs > d.at + durationMs) continue

            val key = danKey(d, duplicateOrdinal)
            if (key in activeKeys) continue

            // Enforce hard concurrent caps immediately before measuring/allocating
            when (trackType) {
                DanmakuTrackType.SCROLL -> if (scrollActive.size >= maxScrollConcurrent) continue
                DanmakuTrackType.TOP -> if (topActive.size >= maxTopConcurrent) continue
                DanmakuTrackType.BOTTOM -> if (bottomActive.size >= maxBottomConcurrent) continue
            }

            val maxFontForLane = (laneHeight * 0.86f).coerceAtLeast(11f)
            var fontPx =
                (safeFontRefH * (d.size.coerceIn(16, 32) / 720f) * safeScale)
                    .coerceIn(11f, min(72f, maxFontForLane))
            var widthPx = measureWidthAtFontPx(d.text, fontPx).coerceAtLeast(1f)
            if (trackType != DanmakuTrackType.SCROLL) {
                val maxCenterW = safeW * 0.92f
                if (widthPx > maxCenterW && widthPx > 1f) {
                    val shrink = (maxCenterW / widthPx).coerceIn(0.35f, 1f)
                    fontPx = (fontPx * shrink).coerceAtLeast(9f)
                    widthPx = min(measureWidthAtFontPx(d.text, fontPx), maxCenterW)
                }
            }

            val lane =
                when (trackType) {
                    DanmakuTrackType.SCROLL ->
                        findFreeScrollLane(
                            lanes = scrollLanes,
                            nowMs = nowMs,
                            videoW = safeW,
                            newStartMs = d.at,
                            newWidthPx = widthPx,
                            newDurationMs = durationMs,
                        )
                    DanmakuTrackType.TOP -> findFreeStaticLane(topActive, scrollLanes)
                    DanmakuTrackType.BOTTOM -> findFreeStaticLane(bottomActive, bottomLanes)
                }
            if (lane < 0) continue

            val rawTopY =
                if (laneCap == 1 && alignBottomUp) {
                    // Vertically center the dedicated single row so strokes and descenders have equal padding.
                    (safeH - laneHeight) * 0.5f
                } else if (trackType == DanmakuTrackType.BOTTOM || alignBottomUp) {
                    safeH - bottomMargin - (lane + 1) * laneHeight
                } else {
                    topMargin + lane * laneHeight
                }
            val item =
                ActiveDanmakuItem(
                    key = key,
                    dan = d,
                    trackType = trackType,
                    lane = lane,
                    startMs = d.at,
                    durationMs = durationMs,
                    fontSizePx = fontPx,
                    widthPx = widthPx,
                    topY = rawTopY.coerceIn(0f, maxTop),
                    laneHeight = laneHeight,
                    minGapPx = minGapPx,
                )
            activeKeys.add(key)
            when (trackType) {
                DanmakuTrackType.SCROLL -> scrollActive.add(item)
                DanmakuTrackType.TOP -> topActive.add(item)
                DanmakuTrackType.BOTTOM -> bottomActive.add(item)
            }
        }
        lastStepMs = nowMs
    }

    private fun evictExpired(list: ArrayList<ActiveDanmakuItem>, nowMs: Double) {
        var i = list.size - 1
        while (i >= 0) {
            val item = list[i]
            if (item.isExpired(nowMs)) {
                activeKeys.remove(item.key)
                list.removeAt(i)
            }
            i--
        }
    }

    private fun findFreeScrollLane(
        lanes: Int,
        nowMs: Double,
        videoW: Float,
        newStartMs: Long,
        newWidthPx: Float,
        newDurationMs: Double,
    ): Int {
        val vNew = (videoW + newWidthPx) / newDurationMs
        val newProgress = ((nowMs - newStartMs) / newDurationMs).toFloat()
        val newLeft = videoW - (videoW + newWidthPx) * newProgress
        val newRight = newLeft + newWidthPx
        for (lane in 0 until lanes) {
            var free = true
            for (i in 0 until scrollActive.size) {
                val prev = scrollActive[i]
                if (prev.lane != lane) continue
                val prevLeft = prev.computeX(nowMs, videoW)
                val prevRight = prevLeft + prev.widthPx
                // 1. Horizontal separation at current timestamp `nowMs` (handles both live spawns & seek bursts)
                if (prevLeft < newRight + minGapPx && newLeft < prevRight + minGapPx) {
                    free = false
                    break
                }
                // 2. Overtake check: trailing comment's leading edge must not catch leading tail before exit
                if (prevLeft <= newLeft) {
                    val prevExitMs = prev.startMs + prev.durationMs
                    val newLeftAtPrevExit = videoW - vNew * (prevExitMs - newStartMs).coerceAtLeast(0.0)
                    if (newLeftAtPrevExit < minGapPx) {
                        free = false
                        break
                    }
                } else {
                    val newExitMs = newStartMs + newDurationMs
                    val prevV = (videoW + prev.widthPx) / prev.durationMs
                    val prevLeftAtNewExit = videoW - prevV * (newExitMs - prev.startMs).coerceAtLeast(0.0)
                    if (prevLeftAtNewExit < minGapPx) {
                        free = false
                        break
                    }
                }
            }
            if (free) return lane
        }
        return -1
    }

    private fun findFreeStaticLane(active: ArrayList<ActiveDanmakuItem>, lanes: Int): Int {
        for (lane in 0 until lanes) {
            var busy = false
            for (i in 0 until active.size) {
                if (active[i].lane == lane) {
                    busy = true
                    break
                }
            }
            if (!busy) return lane
        }
        return -1
    }

    private fun lowerBoundByAt(list: List<Dan>, targetAtMs: Long): Int {
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (list[mid].at < targetAtMs) lo = mid + 1 else hi = mid
        }
        return lo
    }
}

// ---------------------------------------------------------------------------
// Offscreen Bitmap Sprite Cache (crisp stroke + fill, zero per-frame shadow blur)
// ---------------------------------------------------------------------------

private data class DanmakuSpriteKey(
    val text: String,
    val color: Int,
    val fontPxInt: Int,
    val highContrast: Boolean = false,
)

private class DanmakuSprite(
    val bitmap: Bitmap,
    val textWidthPx: Float,
    val padPx: Float,
    val baselineOffsetPx: Float,
)

private class DanmakuSpriteCache(maxEntries: Int = 96) {
    private val mediumTypeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 500, false)
    private val semiBoldTypeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, 600, false)
    private val strokePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            isSubpixelText = true
            typeface = mediumTypeface
        }
    private val fillPaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            isSubpixelText = true
            typeface = mediumTypeface
        }
    private val measurePaint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isSubpixelText = true
            typeface = mediumTypeface
        }

    private var styleDimQuant: Int = -1
    private val evictedCurrentFrame = ArrayList<Bitmap>(16)
    private val evictedPrevFrame = ArrayList<Bitmap>(16)

    private val cache =
        object : LruCache<DanmakuSpriteKey, DanmakuSprite>(maxEntries) {
            override fun entryRemoved(
                evicted: Boolean,
                key: DanmakuSpriteKey,
                oldValue: DanmakuSprite,
                newValue: DanmakuSprite?,
            ) {
                if (oldValue !== newValue) {
                    evictedCurrentFrame.add(oldValue.bitmap)
                }
            }
        }

    fun beginFrame(dmDim: Float) {
        // Safely recycle bitmaps evicted 2 frames ago after hardware display lists have finished
        if (evictedPrevFrame.isNotEmpty()) {
            for (i in 0 until evictedPrevFrame.size) {
                val bmp = evictedPrevFrame[i]
                if (!bmp.isRecycled) bmp.recycle()
            }
            evictedPrevFrame.clear()
        }
        if (evictedCurrentFrame.isNotEmpty()) {
            evictedPrevFrame.addAll(evictedCurrentFrame)
            evictedCurrentFrame.clear()
        }
        val nextDimQuant = (dmDim.coerceIn(0.1f, 1f) * 100f).roundToInt()
        if (styleDimQuant != -1 && styleDimQuant != nextDimQuant) {
            cache.evictAll()
        }
        styleDimQuant = nextDimQuant
    }

    fun measureTextWidth(text: String, fontSizePx: Float, highContrast: Boolean = false): Float {
        measurePaint.typeface = if (highContrast) semiBoldTypeface else mediumTypeface
        measurePaint.textSize = fontSizePx
        return measurePaint.measureText(text)
    }

    fun getOrRender(
        text: String,
        rgbColor: Int,
        fontSizePx: Float,
        dmDim: Float,
        highContrast: Boolean = false,
    ): DanmakuSprite {
        val fontInt = fontSizePx.roundToInt().coerceIn(9, 80)
        val key = DanmakuSpriteKey(text, rgbColor, fontInt, highContrast)
        cache.get(key)?.let { existing ->
            if (!existing.bitmap.isRecycled) return existing
            cache.remove(key)
        }

        val fontF = fontInt.toFloat()
        val strokeW =
            if (highContrast) (fontF * 0.155f).coerceIn(3.2f, 6.8f)
            else (fontF * 0.125f).coerceIn(2.6f, 5.6f)
        val shadowDy =
            if (highContrast) (fontF * 0.06f).coerceIn(1.8f, 4.0f)
            else (fontF * 0.042f).coerceIn(1.2f, 2.6f)
        val haloExtra = if (highContrast) strokeW * 0.9f else strokeW * 0.25f
        val pad = ceil(strokeW * 1.25f + haloExtra + shadowDy).toInt().coerceAtLeast(3)

        val tf = if (highContrast) semiBoldTypeface else mediumTypeface
        fillPaint.typeface = tf
        fillPaint.textSize = fontF
        strokePaint.typeface = tf
        strokePaint.textSize = fontF
        strokePaint.strokeWidth = strokeW

        val fm = fillPaint.fontMetrics
        val textW = fillPaint.measureText(text).coerceAtLeast(1f)
        val textH = (fm.descent - fm.ascent).coerceAtLeast(fontF)
        val bmpW = (ceil(textW).toInt() + pad * 2).coerceIn(4, 2048)
        val bmpH = (ceil(textH + shadowDy).toInt() + pad * 2).coerceIn(4, 256)

        val dimScale = dmDim.coerceIn(0.1f, 1f)
        val r = (((rgbColor shr 16) and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
        val g = (((rgbColor shr 8) and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
        val b = ((rgbColor and 0xFF) * dimScale).roundToInt().coerceIn(0, 255)
        fillPaint.color = android.graphics.Color.argb(255, r, g, b)

        val bmp = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bmp)
        val baseline = pad - fm.ascent
        if (highContrast) {
            // Soft outer dark halo + crisp deep stroke so pure-floating text pops cleanly on bright passthrough walls
            strokePaint.color = android.graphics.Color.argb(72, 0, 0, 0)
            strokePaint.strokeWidth = strokeW * 2.15f
            canvas.drawText(text, pad.toFloat(), baseline + shadowDy * 0.8f, strokePaint)
            strokePaint.color = android.graphics.Color.argb(156, 0, 0, 0)
            strokePaint.strokeWidth = strokeW * 1.48f
            canvas.drawText(text, pad.toFloat(), baseline + shadowDy, strokePaint)
            strokePaint.strokeWidth = strokeW
            strokePaint.color = android.graphics.Color.argb(248, 0, 0, 0)
        } else {
            // Subtle drop shadow + crisp dark outline for clean readability over bright & dark cinema frames
            strokePaint.color = android.graphics.Color.argb(104, 0, 0, 0)
            strokePaint.strokeWidth = strokeW * 1.28f
            canvas.drawText(text, pad.toFloat(), baseline + shadowDy, strokePaint)
            strokePaint.strokeWidth = strokeW
            strokePaint.color = android.graphics.Color.argb(232, 0, 0, 0)
        }
        canvas.drawText(text, pad.toFloat(), baseline, strokePaint)
        canvas.drawText(text, pad.toFloat(), baseline, fillPaint)

        return DanmakuSprite(
            bitmap = bmp,
            textWidthPx = textW,
            padPx = pad.toFloat(),
            baselineOffsetPx = baseline,
        ).also { cache.put(key, it) }
    }

    fun release() {
        cache.evictAll()
        for (i in 0 until evictedPrevFrame.size) {
            val bmp = evictedPrevFrame[i]
            if (!bmp.isRecycled) bmp.recycle()
        }
        evictedPrevFrame.clear()
        for (i in 0 until evictedCurrentFrame.size) {
            val bmp = evictedCurrentFrame[i]
            if (!bmp.isRecycled) bmp.recycle()
        }
        evictedCurrentFrame.clear()
    }
}

/**
 * Isolated 90 Hz VSync-driven Bilibili overlay danmaku renderer:
 * - Zero `Cinema()` / `Captions()` recomposition per frame (reads `frameNanos` strictly inside Draw).
 * - Monotonic phase-locked [DanmakuPlayheadClock] + stateful non-colliding [DanmakuScheduler].
 * - Pre-rasterized [DanmakuSpriteCache] bitmaps (`drawBitmap` only, zero per-frame blur/measure).
 */
@Composable
fun BiliDanmakuOverlay(
    a: Session,
    modifier: Modifier = Modifier,
    areaRatioOverride: Float? = null,
    applyInternalZOffset: Boolean = true,
    referenceVideoHeightDp: Float? = null,
    alignBottomUp: Boolean = false,
    highContrastFloating: Boolean = false,
    edgeFadeFraction: Float = 0f,
    alphaMultiplier: Float = 1f,
    maxLanes: Int? = null,
    dmScaleCap: Float? = null,
) {
    val p = a.p
    val dmMode = DanmakuDisplayMode.fromPref(p.dmMode)
    val showOverlay =
        p.dm && a.supportsSpatialDanmaku && dmMode != DanmakuDisplayMode.SIDEBAR
    if (!showOverlay) return

    val clock = remember(a) { DanmakuPlayheadClock() }
    val scheduler = remember(a) { DanmakuScheduler() }
    val spriteCache = remember(a) { DanmakuSpriteCache(maxEntries = 96) }
    val drawPaint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    var frameNanos by remember { mutableLongStateOf(SystemClock.elapsedRealtimeNanos()) }

    DisposableEffect(a) {
        onDispose {
            scheduler.clearActive()
            clock.reset()
            spriteCache.release()
        }
    }

    // Track video item identity so switching videos resets active tracks while segment merges keep them flying
    var lastVideoKey by remember(a) { mutableLongStateOf(0L) }
    LaunchedEffect(a.danmakuList, a.t.key) {
        val keyHash = a.t.key.hashCode().toLong()
        val isNewVideo = lastVideoKey != 0L && lastVideoKey != keyHash
        lastVideoKey = keyHash
        scheduler.setDanmakuList(a.danmakuList, resetActive = isNewVideo)
        frameNanos = SystemClock.elapsedRealtimeNanos()
    }

    // Sync playhead anchor via snapshotFlow so Cinema() & BiliDanmakuOverlay never recompose at 15 Hz
    LaunchedEffect(a) {
        var lastSyncedPos = -1L
        snapshotFlow {
            val activePlay = a.playing && !a.ended && !a.loading && !a.pendingSeekActive && !a.retrying && a.error.isEmpty()
            Triple(
                a.time,
                activePlay,
                dev.njzy.purevideo.core.model.resolveEffectivePlaybackSpeed(a.p.playSpeed, a.gestureTempSpeed),
            )
        }
            .distinctUntilChanged()
            .collect { (posMs, activePlay, spd) ->
                val mono = SystemClock.elapsedRealtimeNanos()
                val jumped = lastSyncedPos >= 0L && abs(posMs - lastSyncedPos) > 1_200L
                lastSyncedPos = posMs
                clock.syncAnchor(
                    reportedPosMs = posMs,
                    monoNs = mono,
                    isPlaying = activePlay,
                    playbackSpeed = spd,
                    forceSnap = jumped,
                )
                frameNanos = mono
            }
    }

    // VSync 90 Hz draw loop: runs ONLY while actively playing; idles at 0% CPU when paused
    val activePlaying = a.playing && !a.ended && !a.loading && !a.pendingSeekActive && !a.retrying && a.error.isEmpty()
    LaunchedEffect(activePlaying) {
        if (!activePlaying) {
            frameNanos = SystemClock.elapsedRealtimeNanos()
            return@LaunchedEffect
        }
        while (true) {
            withFrameNanos {
                frameNanos = SystemClock.elapsedRealtimeNanos()
            }
        }
    }

    val zDp = if (applyInternalZOffset) resolveOnScreenDanmakuZOffsetDp(p.dmDepth) else 0f
    val clampedFade = edgeFadeFraction.coerceIn(0f, 0.25f)
    val edgeFadeBrush =
        remember(clampedFade) {
            if (clampedFade > 0.005f) {
                Brush.horizontalGradient(
                    0f to Color.Transparent,
                    clampedFade to Color.Black,
                    (1f - clampedFade) to Color.Black,
                    1f to Color.Transparent,
                )
            } else {
                null
            }
        }
    Canvas(
        modifier
            .fillMaxSize()
            .clipToBounds()
            .let { m -> if (zDp > 0.01f) m.zOffset { zDp.dp.toPx() } else m }
            .let { m ->
                if (edgeFadeBrush != null) {
                    m.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                        .drawWithContent {
                            drawContent()
                            drawRect(brush = edgeFadeBrush, blendMode = BlendMode.DstIn)
                        }
                } else {
                    m
                }
            }
    ) {
        val monoNs = frameNanos
        val nowMs = clock.currentPositionMs(monoNs)
        spriteCache.beginFrame(p.dmDim)
        scheduler.step(
            nowMs = nowMs,
            videoW = size.width,
            videoH = size.height,
            areaRatio = areaRatioOverride ?: p.area,
            speed = p.speed,
            dmScale = p.dmScale,
            measureWidthAtFontPx = { txt, fontPx ->
                spriteCache.measureTextWidth(txt, fontPx, highContrast = highContrastFloating)
            },
            fontRefHeightPx = referenceVideoHeightDp?.dp?.toPx() ?: size.height,
            alignBottomUp = alignBottomUp,
            maxLanes = maxLanes,
            dmScaleCap = dmScaleCap,
        )

        drawPaint.alpha = (p.dmAlpha * alphaMultiplier.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
        val native = drawContext.canvas.nativeCanvas

        fun drawBatch(batch: List<ActiveDanmakuItem>) {
            for (i in 0 until batch.size) {
                val item = batch[i]
                val sprite =
                    spriteCache.getOrRender(
                        text = item.dan.text,
                        rgbColor = item.dan.color,
                        fontSizePx = item.fontSizePx,
                        dmDim = p.dmDim,
                        highContrast = highContrastFloating,
                    )
                val x = item.computeX(nowMs, size.width)
                val baselineY = (item.topY + item.laneHeight * 0.78f).coerceIn(item.fontSizePx, size.height)
                val drawX = (x - sprite.padPx).roundToInt().toFloat()
                val drawY = (baselineY - sprite.baselineOffsetPx).roundToInt().toFloat()
                native.drawBitmap(sprite.bitmap, drawX, drawY, drawPaint)
            }
        }

        drawBatch(scheduler.activeScrollItems)
        drawBatch(scheduler.activeTopItems)
        drawBatch(scheduler.activeBottomItems)
    }
}

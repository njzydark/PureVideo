package dev.njzy.purevideo.core.scene

import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

const val SCENE_LIGHT_DEFAULT_ZONES = 12
const val SCENE_LIGHT_EDGE_PROXIMITY_DECAY = 0.65f
const val SCENE_LIGHT_DEFAULT_SIDE_DIFFUSION = 0.06f
const val SCENE_LIGHT_LOOP_INTERVAL_MS = 16L
const val SCENE_LIGHT_TAU_BLACKOUT_MS = 28f
const val SCENE_LIGHT_TAU_BRIGHTEN_MS = 42f
const val SCENE_LIGHT_TAU_DIM_MS = 65f

/**
 * Top & bottom physical-linear edge light bands shared by built-in `builtin.grand_cinema`,
 * external `.pvscene.zip` 3D halls (`GlbStageScenePresenter`), and future spatial environments
 * (e.g. water-reflection lakes / outdoor sky domes).
 */
data class SceneEdgeLightBand(
    val ceiling: List<Rgb>,
    val floor: List<Rgb>,
) {
    val zoneCount: Int
        get() = minOf(ceiling.size, floor.size)

    companion object {
        fun uniform(
            zones: Int = SCENE_LIGHT_DEFAULT_ZONES,
            tint: Rgb,
        ): SceneEdgeLightBand {
            val count = zones.coerceAtLeast(1)
            val row = List(count) { tint }
            return SceneEdgeLightBand(row, row)
        }

        fun uniform(tint: Rgb): SceneEdgeLightBand = uniform(SCENE_LIGHT_DEFAULT_ZONES, tint)
    }
}

/**
 * Full 2D physical linear light grid decoded from `AmbientField` (`24×14`), carrying verified
 * symmetric letterbox/pillarbox active bounds (`activeTop`, `activeLeft`).
 *
 * Exposes direct `(col, row)` linear reads as well as arbitrary `1..24`-column edge/water
 * reflection strip sampling (`sampleBottomReflectionStrip`, `sampleTopReflectionStrip`) so
 * future lake/water ripple shaders and 3D halls can sample full-resolution physical reflections
 * directly from the host capability (`scene_light_field`).
 */
class LinearLightGrid2D(
    val width: Int,
    val height: Int,
    val rgb: FloatArray,
    val activeTop: Int = 0,
    val activeLeft: Int = 0,
) {
    val activeBottom: Int
        get() = (height - 1 - activeTop).coerceAtLeast(activeTop)

    val activeRightExclusive: Int
        get() = (width - activeLeft).coerceAtLeast(activeLeft + 1)

    val isValid: Boolean
        get() = width > 0 && height > 0 && rgb.size >= width * height * 3

    /** Reads physical linear RGB energy `[0, 1]` at `(col, row)` (returns black if out of range). */
    fun sampleLinear(col: Int, row: Int): Rgb {
        if (!isValid || col !in 0 until width || row !in 0 until height) return Rgb()
        val p = (row * width + col) * 3
        return Rgb(rgb[p], rgb[p + 1], rgb[p + 2])
    }

    /**
     * Samples a horizontal strip of `zones` (`1..width`) physical linear colors weighted
     * exponentially by proximity to either the bottom active screen edge (`fromBottom = true`,
     * ideal for floor bounce & lake/water reflections) or the top active edge (`fromBottom = false`,
     * ideal for ceilings & sky domes) with zero vertical crosstalk.
     */
    fun sampleEdgeStrip(
        fromBottom: Boolean,
        zones: Int = width,
        edgeDecay: Float = SCENE_LIGHT_EDGE_PROXIMITY_DECAY,
        applyBounce: Boolean = true,
    ): List<Rgb> {
        val count = zones.coerceIn(1, width.coerceAtLeast(1))
        if (!isValid) return List(count) { Rgb() }

        val top = activeTop.coerceIn(0, (height / 2 - 1).coerceAtLeast(0))
        val left = activeLeft.coerceIn(0, (width / 2 - 1).coerceAtLeast(0))
        val activeWidth = (width - 2 * left).coerceAtLeast(1)
        val rows = (height / 2 - top).coerceAtLeast(1)
        val bottomEdge = (height - 1 - top).coerceIn(0, height - 1)
        val decay = if (edgeDecay.isFinite()) edgeDecay.coerceAtLeast(0f) else SCENE_LIGHT_EDGE_PROXIMITY_DECAY
        val rowWeights = FloatArray(rows) { r -> exp(-decay * r) }

        fun boundary(i: Int): Int = left + (i * activeWidth + count / 2) / count

        val out = ArrayList<Rgb>(count)
        for (i in 0 until count) {
            val start = boundary(i).coerceIn(0, width - 1)
            val end = boundary(i + 1).coerceAtLeast(start + 1).coerceAtMost(width)
            var rSum = 0f
            var gSum = 0f
            var bSum = 0f
            var wSum = 0f
            for (r in 0 until rows) {
                val y = if (fromBottom) bottomEdge - r else top + r
                val wy = rowWeights[r]
                for (x in start until end) {
                    val p = (y * width + x) * 3
                    rSum += rgb[p] * wy
                    gSum += rgb[p + 1] * wy
                    bSum += rgb[p + 2] * wy
                    wSum += wy
                }
            }
            val linear =
                if (wSum > 0f) {
                    val inv = 1f / wSum
                    Rgb(rSum * inv, gSum * inv, bSum * inv)
                } else {
                    Rgb()
                }
            out.add(if (applyBounce) SceneLightFieldEngine.bounceLinear(linear) else linear)
        }
        return out
    }

    /** Convenience bottom-edge reflection strip (`1..24` columns) for floors and water/lake ripples. */
    fun sampleBottomReflectionStrip(
        zones: Int = width,
        edgeDecay: Float = SCENE_LIGHT_EDGE_PROXIMITY_DECAY,
        applyBounce: Boolean = true,
    ): List<Rgb> =
        sampleEdgeStrip(
            fromBottom = true,
            zones = zones,
            edgeDecay = edgeDecay,
            applyBounce = applyBounce,
        )

    /** Convenience top-edge reflection strip (`1..24` columns) for ceilings and sky domes. */
    fun sampleTopReflectionStrip(
        zones: Int = width,
        edgeDecay: Float = SCENE_LIGHT_EDGE_PROXIMITY_DECAY,
        applyBounce: Boolean = true,
    ): List<Rgb> =
        sampleEdgeStrip(
            fromBottom = false,
            zones = zones,
            edgeDecay = edgeDecay,
            applyBounce = applyBounce,
        )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LinearLightGrid2D) return false
        return width == other.width &&
            height == other.height &&
            activeTop == other.activeTop &&
            activeLeft == other.activeLeft &&
            rgb.contentEquals(other.rgb)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + activeTop
        result = 31 * result + activeLeft
        result = 31 * result + rgb.contentHashCode()
        return result
    }

    companion object {
        val Black = LinearLightGrid2D(AmbientField.GRID_W, AmbientField.GRID_H, FloatArray(AmbientField.FLOAT_COUNT))
    }
}

/**
 * PureVideo host capability (`scene_light_field`):
 * Physical sRGB -> Linear decoding, anti-corner-shift symmetric letterbox/pillarbox detection,
 * edge-proximity exponential aggregation (zero highlight discard, zero vertical crosstalk),
 * high-dynamic linear bounce tone mapping, light horizontal pre-diffusion, and side-edge bounce.
 */
object SceneLightFieldEngine {
    /** Standard IEC 61966-2-1 sRGB -> physical linear radiance decoding. */
    fun srgbChannelToLinear(c: Float): Float {
        if (!c.isFinite() || c <= 0f) return 0f
        val s = c.coerceAtMost(1f)
        return if (s <= 0.04045f) s / 12.92f else ((s + 0.055f) / 1.055f).pow(2.4f)
    }

    /**
     * High-dynamic linear-in -> linear-out cinema bounce curve:
     * - Cuts deep dark shadows (`peak <= 0.004`, ~`sRGB <= 0.05`) cleanly to exact `#000000`.
     * - Delivers full ~0.62 linear punch on pure white highlights/credits while keeping dark
     *   shadows deeply restrained (> 25× contrast ratio between sRGB 1.0 and sRGB 0.12).
     * - Preserves 76% chromatic fidelity (`0.24 neutral + 0.76 color`).
     */
    fun bounceLinear(c: Rgb): Rgb {
        val peak = maxOf(c.r, c.g, c.b)
        if (!peak.isFinite() || peak <= 0.004f) return Rgb()
        val t = ((peak - 0.004f) / 0.996f).coerceIn(0f, 1f)
        val outPeak = 0.62f * t.pow(0.78f) * (1.32f - 0.32f * t)
        val gain = outPeak / peak
        val neutral = (c.r + c.g + c.b) * (0.24f / 3f)
        return Rgb(
            (neutral + 0.76f * c.r) * gain,
            (neutral + 0.76f * c.g) * gain,
            (neutral + 0.76f * c.b) * gain,
        )
    }

    /**
     * Decodes [field] (`24×14` sRGB) into a physical [LinearLightGrid2D].
     * When [detectSymmetricBars] is true, trims ONLY genuine symmetric paired letterbox/pillarbox
     * bars (where BOTH opposing inner boundaries carry active picture), ensuring a solitary corner
     * highlight or centered credits word on a pitch-black frame is never shifted or stretched.
     */
    fun decodeLinearGrid2D(
        field: AmbientField,
        detectSymmetricBars: Boolean = true,
    ): LinearLightGrid2D {
        val src = field.rgb
        if (field === AmbientField.Black || src.size < AmbientField.FLOAT_COUNT) {
            return LinearLightGrid2D.Black
        }
        val w = AmbientField.GRID_W
        val h = AmbientField.GRID_H
        fun sampleSrgb(i: Int): Float = if (src[i].isFinite()) src[i].coerceIn(0f, 1f) else 0f

        var top = 0
        var left = 0
        if (detectSymmetricBars) {
            fun darkLine(start: Int, step: Int, length: Int): Boolean {
                for (i in 0 until length) {
                    val p = (start + i * step) * 3
                    if (maxOf(sampleSrgb(p), sampleSrgb(p + 1), sampleSrgb(p + 2)) > 0.03f) return false
                }
                return true
            }
            while (top < h / 4 && darkLine(top * w, 1, w) && darkLine((h - 1 - top) * w, 1, w)) top++
            if (top > 0 && (darkLine(top * w, 1, w) || darkLine((h - 1 - top) * w, 1, w))) top = 0
            while (left < w / 4 && darkLine(left, w, h) && darkLine(w - 1 - left, w, h)) left++
            if (left > 0 && (darkLine(left, w, h) || darkLine(w - 1 - left, w, h))) left = 0
        }

        val linear = FloatArray(AmbientField.FLOAT_COUNT) { i -> srgbChannelToLinear(sampleSrgb(i)) }
        return LinearLightGrid2D(
            width = w,
            height = h,
            rgb = linear,
            activeTop = top,
            activeLeft = left,
        )
    }

    /** Samples decoupled ceiling & floor physical edge light bands across [zones] horizontal strips. */
    fun sampleEdgeLightBand(
        field: AmbientField,
        zones: Int = SCENE_LIGHT_DEFAULT_ZONES,
        edgeDecay: Float = SCENE_LIGHT_EDGE_PROXIMITY_DECAY,
        applyBounce: Boolean = true,
    ): SceneEdgeLightBand {
        val count = zones.coerceIn(1, AmbientField.GRID_W)
        val grid = decodeLinearGrid2D(field, detectSymmetricBars = true)
        if (grid === LinearLightGrid2D.Black) {
            return SceneEdgeLightBand.uniform(count, Rgb())
        }
        return SceneEdgeLightBand(
            ceiling = grid.sampleTopReflectionStrip(zones = count, edgeDecay = edgeDecay, applyBounce = applyBounce),
            floor = grid.sampleBottomReflectionStrip(zones = count, edgeDecay = edgeDecay, applyBounce = applyBounce),
        )
    }

    /**
     * Whisper-light horizontal pre-diffusion kernel (`[sideWeight, 1 - 2*sideWeight, sideWeight]`,
     * default `[0.06, 0.88, 0.06]`): preserves razor-sharp near-screen spotlight separation while
     * softening adjacent strip transitions without smearing dark valleys.
     */
    fun diffuseZones(
        zones: List<Rgb>,
        sideWeight: Float = SCENE_LIGHT_DEFAULT_SIDE_DIFFUSION,
    ): List<Rgb> {
        if (zones.size <= 1) return zones
        val w = if (sideWeight.isFinite()) sideWeight.coerceIn(0f, 0.45f) else SCENE_LIGHT_DEFAULT_SIDE_DIFFUSION
        val c = 1f - 2f * w
        return List(zones.size) { i ->
            val left = zones[(i - 1).coerceAtLeast(0)]
            val center = zones[i]
            val right = zones[(i + 1).coerceAtMost(zones.lastIndex)]
            Rgb(
                w * left.r + c * center.r + w * right.r,
                w * left.g + c * center.g + w * right.g,
                w * left.b + c * center.b + w * right.b,
            )
        }
    }

    /** Restrained matte side-edge bounce sampled from the outermost 2 zones on either side. */
    fun sideWallBounce(light: SceneEdgeLightBand, rightSide: Boolean): Rgb {
        if (light.ceiling.isEmpty() || light.floor.isEmpty()) return Rgb()
        val count = minOf(2, light.ceiling.size, light.floor.size)
        var r = 0f
        var g = 0f
        var b = 0f
        for (k in 0 until count) {
            val idx = if (rightSide) light.ceiling.lastIndex - k else k
            val c = light.ceiling[idx]
            val f = light.floor[idx]
            r += c.r + f.r
            g += c.g + f.g
            b += c.b + f.b
        }
        val scale = 0.18f / (count * 2f)
        return Rgb(r * scale, g * scale, b * scale)
    }

    /** Broad mean bounce across all zones of a surface. */
    fun broadSurfaceBounce(zones: List<Rgb>): Rgb {
        if (zones.isEmpty()) return Rgb()
        var r = 0f
        var g = 0f
        var b = 0f
        for (c in zones) {
            r += c.r
            g += c.g
            b += c.b
        }
        val inv = 1f / zones.size
        return Rgb(r * inv, g * inv, b * inv)
    }
}

/**
 * Reusable 60 Hz zero-lag temporal light field filter (`tau = 28 ms blackout / 42 ms brighten / 65 ms dim`):
 * processes only new sampler frames, holds steady during pause, falls back to calm idle ambiance if
 * live feed stops while playing, and returns `null` when settled to avoid redundant GPU material writes.
 */
class SceneLightFieldFilter(
    private var seen: AmbientField,
    val zones: Int = SCENE_LIGHT_DEFAULT_ZONES,
    private val aiStereo: Boolean = false,
    idleTint: Rgb = DEFAULT_IDLE_TINT,
    private val blackoutTauMs: Float = SCENE_LIGHT_TAU_BLACKOUT_MS,
    private val brightenTauMs: Float = SCENE_LIGHT_TAU_BRIGHTEN_MS,
    private val dimTauMs: Float = SCENE_LIGHT_TAU_DIM_MS,
) {
    companion object {
        val DEFAULT_IDLE_TINT = Rgb(0.12f, 0.14f, 0.16f)
        val defaultIdle: SceneEdgeLightBand = SceneEdgeLightBand.uniform(SCENE_LIGHT_DEFAULT_ZONES, DEFAULT_IDLE_TINT)
    }

    val idle: SceneEdgeLightBand = SceneEdgeLightBand.uniform(zones, idleTint)
    private var target = idle
    private var current = idle
    private var lastSampleMs = 0L
    private var lastStepMs = 0L

    fun update(field: AmbientField, nowMs: Long, playing: Boolean): SceneEdgeLightBand? {
        if (field !== seen && field !== AmbientField.Black) {
            seen = field
            lastSampleMs = nowMs
            val light = SceneLightFieldEngine.sampleEdgeLightBand(field, zones = zones)
            // The AI 2D->3D processor reads GL rows bottom-first, opposite to Eyes/NativeLightSampler.
            target = if (aiStereo) SceneEdgeLightBand(light.floor, light.ceiling) else light
        } else if (playing && nowMs - lastSampleMs > 1200L && !seen.isEffectivelyBlack()) {
            target = idle
        }
        val dt = (nowMs - lastStepMs).coerceIn(1L, 100L).toFloat()
        lastStepMs = nowMs
        if (current == target) return null
        val n = current.zoneCount
        current =
            SceneEdgeLightBand(
                List(n) { step(current.ceiling[it], target.ceiling[it], dt) },
                List(n) { step(current.floor[it], target.floor[it], dt) },
            )
        return current
    }

    private fun step(from: Rgb, to: Rgb, dt: Float): Rgb {
        if (from == to) return from
        val tau =
            when {
                to.luma() == 0f -> blackoutTauMs
                to.luma() > from.luma() -> brightenTauMs
                else -> dimTauMs
            }.coerceAtLeast(1f)
        val next = from.lerpTo(to, 1f - exp(-dt / tau))
        return if (maxOf(abs(next.r - to.r), abs(next.g - to.g), abs(next.b - to.b)) < 0.0015f) to else next
    }
}

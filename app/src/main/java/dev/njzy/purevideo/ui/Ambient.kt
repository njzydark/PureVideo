package dev.njzy.purevideo.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.core.container.SpaceState
import com.pico.spatial.core.container.getSelfSpaceState
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MaterialTextureSampler
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SamplerMagFilter
import com.pico.spatial.core.ecs.resource.SamplerMinFilter
import com.pico.spatial.core.ecs.resource.SamplerWrapMode
import com.pico.spatial.core.ecs.resource.TextureCreateOption
import com.pico.spatial.core.ecs.resource.TextureEncoding
import com.pico.spatial.core.ecs.resource.TextureMipmapMode
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.platform.LocalStageUpperLimbRenderModelManager
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.SpatialNavigator
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.containers.closeStage as closeSpatialStage
import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SQUARE_CORNER_LEVEL
import dev.njzy.purevideo.core.model.resolveCinemaEnvMode
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.ResolvedCinemaSceneState
import dev.njzy.purevideo.core.scene.resolveEffectiveSceneState
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class Rgb(val r: Float = 0f, val g: Float = 0f, val b: Float = 0f) {
    fun clamped(): Rgb = Rgb(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))

    fun luma(): Float = 0.2126f * r + 0.7152f * g + 0.0722f * b

    fun lerpTo(target: Rgb, alpha: Float): Rgb {
        val t = alpha.coerceIn(0f, 1f)
        return Rgb(
            r + (target.r - r) * t,
            g + (target.g - g) * t,
            b + (target.b - b) * t,
        )
    }

    fun toArgb(alpha: Float): Int =
        AndroidColor.argb(
            (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt(),
            (r.coerceIn(0f, 1f) * 255f + 0.5f).toInt(),
            (g.coerceIn(0f, 1f) * 255f + 0.5f).toInt(),
            (b.coerceIn(0f, 1f) * 255f + 0.5f).toInt(),
        )
}

data class EdgePalette(
    val top: Rgb = Rgb(),
    val bottom: Rgb = Rgb(),
    val left: Rgb = Rgb(),
    val right: Rgb = Rgb(),
    val average: Rgb = Rgb(),
) {
    companion object {
        val Black = EdgePalette()

        fun fromFloatArray15(arr: FloatArray): EdgePalette {
            if (arr.size < 15) return Black
            return EdgePalette(
                top = Rgb(arr[0], arr[1], arr[2]).clamped(),
                bottom = Rgb(arr[3], arr[4], arr[5]).clamped(),
                left = Rgb(arr[6], arr[7], arr[8]).clamped(),
                right = Rgb(arr[9], arr[10], arr[11]).clamped(),
                average = Rgb(arr[12], arr[13], arr[14]).clamped(),
            )
        }
    }
}

/**
 * Pure Kotlin cinema color smoother & dark-scene attenuator for flicker-free ambient edge glow
 * and immersive room bounce lighting.
 */
class AmbientColorSmoother(private val tauSec: Float = 0.38f) {
    var current: EdgePalette = EdgePalette.Black
        private set

    private var initialized = false

    fun reset() {
        current = EdgePalette.Black
        initialized = false
    }

    fun step(target: EdgePalette, dtSec: Float): EdgePalette {
        val dt = dtSec.coerceIn(0.001f, 2f)
        val alpha =
            if (!initialized) {
                initialized = true
                0.55f
            } else {
                (1.0 - exp((-dt / tauSec.coerceAtLeast(0.05f)).toDouble())).toFloat().coerceIn(0.02f, 1f)
            }
        val next =
            EdgePalette(
                top = current.top.lerpTo(target.top, alpha),
                bottom = current.bottom.lerpTo(target.bottom, alpha),
                left = current.left.lerpTo(target.left, alpha),
                right = current.right.lerpTo(target.right, alpha),
                average = current.average.lerpTo(target.average, alpha),
            )
        current = next
        return next
    }
}

/**
 * Enhances an edge sample for cinema ambient aura:
 * - Dark scenes (luma < 0.045) smoothly roll off to 0 so black fades never wash out grey.
 * - Chromatic scenes receive a tasteful vibrance boost (1.32x) for Apple Vision Pro-like aura.
 */
fun enhanceAmbientGlowColor(c: Rgb): Rgb {
    val clamped = c.clamped()
    val luma = clamped.luma()
    val darkGate = ((luma - 0.02f) / 0.07f).coerceIn(0f, 1f)
    val smoothGate = darkGate * darkGate * (3f - 2f * darkGate)
    if (smoothGate <= 0.001f) return Rgb(0f, 0f, 0f)

    val satBoost = 1.32f
    val r = (luma + (clamped.r - luma) * satBoost).coerceIn(0f, 1f)
    val g = (luma + (clamped.g - luma) * satBoost).coerceIn(0f, 1f)
    val b = (luma + (clamped.b - luma) * satBoost).coerceIn(0f, 1f)
    // Gentle cinema lift for mid-tones so glow reads cleanly against passthrough
    val lift = (0.78f + 0.34f * luma) * smoothGate
    return Rgb(r * lift, g * lift, b * lift).clamped()
}

/** C2 quintic smootherstep easing for theatrical cinema house-lights fade-in / fade-out. */
fun cinemaCurtainEase(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6f - 15f) + 10f)
}

/**
 * Converts perceptual blackout progress [0..1] into linear-space dome alpha [0..1].
 * Because XR compositors blend alpha in linear light while human vision perceives sRGB (~gamma 2.2),
 * shaping `1 - (1 - e)^1.85` makes the room dim/brighten with true perceptual linearity.
 */
fun cinemaPerceptualDomeAlpha(blackness: Float): Float {
    val b = blackness.coerceIn(0f, 1f)
    return (1f - (1f - b).pow(1.85f)).coerceIn(0f, 1f)
}

/**
 * Evaluates the raw directional curtain wave progress [0..1] along the sphere polar coordinate `v`:
 * - `v = 0f`: directly in front of the viewer (behind the cinema screen, world `-Z`).
 * - `v = 0.5f`: equatorial ring (left / right / ceiling / floor, world `z = 0`).
 * - `v = 1f`: directly behind the viewer (world `+Z`).
 *
 * Uses a shifted primary C2 quintic wave (`featherWidth`, default 0.30f) blended with a subtle
 * wide optical penumbra so:
 * - At `sweepProgress = 0f`, EVERY `v in [0..1]` evaluates to exact `0f` (zero jump on start).
 * - At `sweepProgress = 1f`, EVERY `v in [0..1]` evaluates to exact `1f` (zero jump on seal).
 * - For intermediate states, darkness advances symmetrically from `-Z` (front) to `+Z` (rear)
 *   and recedes strictly in reverse from `+Z` (rear) to `-Z` (front).
 */
fun computeDirectionalCurtainWaveAtV(
    v: Float,
    sweepProgress: Float,
    featherWidth: Float = 0.30f,
): Float {
    val vc = v.coerceIn(0f, 1f)
    val p = sweepProgress.coerceIn(0f, 1f)
    if (p <= 0f) return 0f
    if (p >= 1f) return 1f
    val w1 = featherWidth.coerceIn(0.08f, 0.60f)
    val front1 = p * (1f + w1)
    val t1 = cinemaCurtainEase(((front1 - vc) / w1).coerceIn(0f, 1f))
    val w2 = max(w1 * 4.0f, 1.50f)
    val front2 = p * (1f + w2)
    val t2 = cinemaCurtainEase(((front2 - vc) / w2).coerceIn(0f, 1f))
    return (0.80f * t1 + 0.20f * t2).coerceIn(0f, 1f)
}

/**
 * Computes the perceptual linear-space alpha [baseAlpha..1f] at dome polar coordinate `v in [0..1]`
 * for PureVideo's directional spatial curtain transition:
 * - Enter Pure Black (`sweepProgress: 0 -> 1`): dark curtain sweeps smoothly from `-Z` (`v = 0`)
 *   to `+Z` (`v = 1`).
 * - Exit Pure Black (`sweepProgress: 1 -> 0`): real environment / dimmed wash re-emerges first
 *   behind the viewer (`+Z`, `v = 1`) and collapses forward to `-Z` (`v = 0`).
 * - When starting from Dimmed mode (`baseAlpha > 0`), alpha is guaranteed `>= baseAlpha` everywhere
 *   so transitioning `Dimmed <-> Pure Black` never flashes bright.
 */
fun computeDirectionalCurtainAlphaAtV(
    v: Float,
    sweepProgress: Float,
    baseAlpha: Float = 0f,
    featherWidth: Float = 0.30f,
): Float {
    val base = baseAlpha.coerceIn(0f, 1f)
    val wave = computeDirectionalCurtainWaveAtV(v, sweepProgress, featherWidth)
    val perceptualWave = cinemaPerceptualDomeAlpha(wave)
    return (base + (1f - base) * perceptualWave).coerceIn(base, 1f)
}

/**
 * Generates packed ARGB_8888 pixels for a tiny `width x height` (default `4 x 256`, 4 KB)
 * vertical directional curtain texture with subtle triangular anti-banding dither for OLED darks.
 * RGB smoothly attenuates from `baseRgba[0..2]` (ahead of the curtain) to `#000000` (behind it).
 */
fun generateDirectionalCurtainPixels(
    width: Int = 4,
    height: Int = 256,
    sweepProgress: Float,
    baseRgba: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
    featherWidth: Float = 0.30f,
    flipV: Boolean = false,
): IntArray {
    val w = width.coerceAtLeast(1)
    val h = height.coerceAtLeast(2)
    val out = IntArray(w * h)
    val baseR = baseRgba.getOrElse(0) { 0f }.coerceIn(0f, 1f)
    val baseG = baseRgba.getOrElse(1) { 0f }.coerceIn(0f, 1f)
    val baseB = baseRgba.getOrElse(2) { 0f }.coerceIn(0f, 1f)
    val baseA = baseRgba.getOrElse(3) { 0f }.coerceIn(0f, 1f)
    for (y in 0 until h) {
        val rawV = y.toFloat() / (h - 1).toFloat()
        val v = if (flipV) 1f - rawV else rawV
        val wave = computeDirectionalCurtainWaveAtV(v, sweepProgress, featherWidth)
        val alphaF = (baseA + (1f - baseA) * cinemaPerceptualDomeAlpha(wave)).coerceIn(baseA, 1f)
        val colorKeep = 1f - wave
        val rf = (baseR * colorKeep).coerceIn(0f, 1f)
        val gf = (baseG * colorKeep).coerceIn(0f, 1f)
        val bf = (baseB * colorKeep).coerceIn(0f, 1f)
        val rowOff = y * w
        for (x in 0 until w) {
            // Subtle ±0.5 LSB triangular dither across interior gradient bands (exact 0 / 255 at endpoints)
            val dither =
                if (alphaF <= 0.0005f || alphaF >= 0.9995f) 0f
                else blueNoiseTriangularDither(x, y) * 0.5f
            val ai = (alphaF * 255f + 0.5f + dither).toInt().coerceIn(0, 255)
            val ri = (rf * 255f + 0.5f).toInt().coerceIn(0, 255)
            val gi = (gf * 255f + 0.5f).toInt().coerceIn(0, 255)
            val bi = (bf * 255f + 0.5f).toInt().coerceIn(0, 255)
            out[rowOff + x] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
        }
    }
    return out
}

fun createDirectionalCurtainBitmap(
    sweepProgress: Float,
    baseRgba: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
    featherWidth: Float = 0.30f,
    flipV: Boolean = false,
): Bitmap {
    val w = 4
    val h = 256
    val pixels = generateDirectionalCurtainPixels(w, h, sweepProgress, baseRgba, featherWidth, flipV)
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

fun createSolidWhiteTextureBitmap(): Bitmap {
    val white = IntArray(4) { 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(white, 2, 2, Bitmap.Config.ARGB_8888)
}

/**
 * Pure-JVM procedural sphere geometry whose UV polar axis is constructed DIRECTLY along `-Z -> +Z`:
 * - `v = 0.0f` is the front pole `(0, 0, -radius)` directly behind the cinema screen (`-Z`).
 * - `v = 0.5f` is the vertical/horizontal equatorial circle (`z = 0`).
 * - `v = 1.0f` is the rear pole `(0, 0, +radius)` directly behind the viewer (`+Z`).
 * - Triangles are wound CCW when viewed from inside the sphere with inward-pointing normals.
 *
 * Why procedural MeshModel instead of `MeshResource.createSphere(12f)`:
 * Empirically verified on PICO OS 6.3 (`PICO_Space_Pro_63`): `MeshResource.createSphere` wraps `v`
 * around a longitude seam where `v=0` and `v=1` coincide on `+X`. Constructing an explicit `-Z -> +Z`
 * polar UV sphere guarantees 100% deterministic radial front-to-back & back-to-front curtain sweeps.
 */
data class DirectionalSphereMeshData(
    val positions: FloatArray,
    val normals: FloatArray,
    val uv0: FloatArray,
    val indices: IntArray,
)

fun buildDirectionalCurtainSphereGeometry(
    radius: Float = 12f,
    rings: Int = 48,
    segments: Int = 64,
): DirectionalSphereMeshData {
    val rCount = rings.coerceAtLeast(8)
    val sCount = segments.coerceAtLeast(12)
    val vertCount = (rCount + 1) * (sCount + 1)
    val positions = FloatArray(vertCount * 3)
    val normals = FloatArray(vertCount * 3)
    val uv0 = FloatArray(vertCount * 2)
    val indices = IntArray(rCount * sCount * 6)

    var pIdx = 0
    var uvIdx = 0
    for (r in 0..rCount) {
        val v = r.toFloat() / rCount.toFloat()
        val theta = v * Math.PI // 0 = front (-Z), pi/2 = equator (z=0), pi = rear (+Z)
        val sinT = sin(theta).toFloat()
        val cosT = cos(theta).toFloat()
        val nz = -cosT
        for (s in 0..sCount) {
            val u = s.toFloat() / sCount.toFloat()
            val phi = u * 2.0 * Math.PI
            val nx = sinT * cos(phi).toFloat()
            val ny = sinT * sin(phi).toFloat()

            positions[pIdx] = nx * radius
            positions[pIdx + 1] = ny * radius
            positions[pIdx + 2] = nz * radius

            normals[pIdx] = -nx
            normals[pIdx + 1] = -ny
            normals[pIdx + 2] = -nz
            pIdx += 3

            uv0[uvIdx] = u
            uv0[uvIdx + 1] = v
            uvIdx += 2
        }
    }

    val stride = sCount + 1
    var iIdx = 0
    for (r in 0 until rCount) {
        for (s in 0 until sCount) {
            val i00 = r * stride + s
            val i10 = (r + 1) * stride + s
            val i11 = (r + 1) * stride + s + 1
            val i01 = r * stride + s + 1
            // Inward-facing CCW winding
            indices[iIdx++] = i00
            indices[iIdx++] = i10
            indices[iIdx++] = i11
            indices[iIdx++] = i00
            indices[iIdx++] = i11
            indices[iIdx++] = i01
        }
    }

    return DirectionalSphereMeshData(
        positions = positions,
        normals = normals,
        uv0 = uv0,
        indices = indices,
    )
}

/**
 * Result of inspecting a sphere mesh's `(positions, uv0)` buffers and resolving the exact Euler
 * rotation needed so UV `v = 0` points directly forward (`-Z`), `v = 0.5` lies on the `z = 0`
 * equator, and `v = 1` points directly behind the viewer (`+Z`).
 */
data class SphereUvOrientation(
    val vertexCount: Int,
    val minV: Float,
    val maxV: Float,
    val localV0: FloatArray,
    val localV1: FloatArray,
    val pitchDeg: Float,
    val yawDeg: Float,
    val rollDeg: Float,
    val worldV0: FloatArray,
    val worldV1: FloatArray,
    val equatorMaxAbsZ: Float,
)

/**
 * Right-handed quaternion rotation matching PICO Spatial SDK `EulerAngles(pitch, yaw, roll).toQuat()`
 * (`q = qZ(roll) * qY(yaw) * qX(pitch)` in degrees).
 */
fun rotateVectorByEulerDeg(
    vec: FloatArray,
    pitchDeg: Float,
    yawDeg: Float,
    rollDeg: Float,
): FloatArray {
    val degToRad = Math.PI / 180.0
    val hp = pitchDeg * degToRad * 0.5
    val hy = yawDeg * degToRad * 0.5
    val hr = rollDeg * degToRad * 0.5

    val sp = sin(hp).toFloat()
    val cp = cos(hp).toFloat()
    val sy = sin(hy).toFloat()
    val cy = cos(hy).toFloat()
    val sr = sin(hr).toFloat()
    val cr = cos(hr).toFloat()

    // Multiply quaternions (x, y, z, w): q = qZ * qY * qX
    fun qMul(a: FloatArray, b: FloatArray): FloatArray =
        floatArrayOf(
            a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
            a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
            a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
            a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
        )

    val qX = floatArrayOf(sp, 0f, 0f, cp)
    val qY = floatArrayOf(0f, sy, 0f, cy)
    val qZ = floatArrayOf(0f, 0f, sr, cr)
    val q = qMul(qMul(qZ, qY), qX)

    val qx = q[0]
    val qy = q[1]
    val qz = q[2]
    val qw = q[3]
    val vx = vec[0]
    val vy = vec[1]
    val vz = vec[2]

    // v' = v + 2 * cross(q.xyz, cross(q.xyz, v) + qw * v)
    val tx = 2f * (qy * vz - qz * vy)
    val ty = 2f * (qz * vx - qx * vz)
    val tz = 2f * (qx * vy - qy * vx)
    return floatArrayOf(
        vx + qw * tx + (qy * tz - qz * ty),
        vy + qw * ty + (qz * tx - qx * tz),
        vz + qw * tz + (qx * ty - qy * tx),
    )
}

/**
 * Inspects a sphere mesh's raw vertex positions and UV0 coordinates to deterministically derive
 * the exact Euler rotation mapping `v = 0` -> `(0, 0, -1)` (`-Z`), `v = 0.5` -> `z = 0`, and
 * `v = 1` -> `(0, 0, +1)` (`+Z`).
 */
fun resolveDirectionalSphereOrientation(
    positions: FloatArray,
    uv0: FloatArray,
): SphereUvOrientation {
    val n = min(positions.size / 3, uv0.size / 2)
    if (n <= 0) {
        val fallbackV0 = floatArrayOf(0f, 1f, 0f)
        val fallbackV1 = floatArrayOf(0f, -1f, 0f)
        return SphereUvOrientation(
            vertexCount = 0,
            minV = 0f,
            maxV = 1f,
            localV0 = fallbackV0,
            localV1 = fallbackV1,
            pitchDeg = -90f,
            yawDeg = 0f,
            rollDeg = 0f,
            worldV0 = rotateVectorByEulerDeg(fallbackV0, -90f, 0f, 0f),
            worldV1 = rotateVectorByEulerDeg(fallbackV1, -90f, 0f, 0f),
            equatorMaxAbsZ = 0f,
        )
    }

    var minV = Float.POSITIVE_INFINITY
    var maxV = Float.NEGATIVE_INFINITY
    for (i in 0 until n) {
        val v = uv0[i * 2 + 1]
        if (v < minV) minV = v
        if (v > maxV) maxV = v
    }
    val spanV = (maxV - minV).coerceAtLeast(1e-4f)

    var v0x = 0f; var v0y = 0f; var v0z = 0f
    var v1x = 0f; var v1y = 0f; var v1z = 0f
    var corrX = 0f; var corrY = 0f; var corrZ = 0f

    for (i in 0 until n) {
        val px = positions[i * 3]
        val py = positions[i * 3 + 1]
        val pz = positions[i * 3 + 2]
        val len = sqrt(px * px + py * py + pz * pz)
        if (len < 1e-5f) continue
        val ux = px / len
        val uy = py / len
        val uz = pz / len
        val vNorm = (uv0[i * 2 + 1] - minV) / spanV
        if (vNorm <= 0.03f) {
            v0x += ux; v0y += uy; v0z += uz
        }
        if (vNorm >= 0.97f) {
            v1x += ux; v1y += uy; v1z += uz
        }
        val centered = vNorm - 0.5f
        corrX += ux * centered
        corrY += uy * centered
        corrZ += uz * centered
    }

    fun normalizeOrFallback(x: Float, y: Float, z: Float, fx: Float, fy: Float, fz: Float): FloatArray {
        val len = sqrt(x * x + y * y + z * z)
        if (len > 1e-4f) return floatArrayOf(x / len, y / len, z / len)
        val flen = sqrt(fx * fx + fy * fy + fz * fz).coerceAtLeast(1e-5f)
        return floatArrayOf(fx / flen, fy / flen, fz / flen)
    }

    val localV0 = normalizeOrFallback(v0x, v0y, v0z, -corrX, -corrY, -corrZ)
    val localV1 = normalizeOrFallback(v1x, v1y, v1z, corrX, corrY, corrZ)

    val ax = abs(localV0[0])
    val ay = abs(localV0[1])
    val az = abs(localV0[2])
    val (pitchDeg, yawDeg, rollDeg) =
        when {
            ay >= ax && ay >= az ->
                if (localV0[1] >= 0f) Triple(-90f, 0f, 0f) else Triple(90f, 0f, 0f)
            az >= ax && az >= ay ->
                if (localV0[2] >= 0f) Triple(0f, 180f, 0f) else Triple(0f, 0f, 0f)
            else ->
                if (localV0[0] >= 0f) Triple(0f, 90f, 0f) else Triple(0f, -90f, 0f)
        }

    val worldV0 = rotateVectorByEulerDeg(localV0, pitchDeg, yawDeg, rollDeg)
    val worldV1 = rotateVectorByEulerDeg(localV1, pitchDeg, yawDeg, rollDeg)

    var eqMaxAbsZ = 0f
    for (i in 0 until n) {
        val vNorm = (uv0[i * 2 + 1] - minV) / spanV
        if (abs(vNorm - 0.5f) <= 0.03f) {
            val px = positions[i * 3]
            val py = positions[i * 3 + 1]
            val pz = positions[i * 3 + 2]
            val len = sqrt(px * px + py * py + pz * pz).coerceAtLeast(1e-5f)
            val rot = rotateVectorByEulerDeg(floatArrayOf(px / len, py / len, pz / len), pitchDeg, yawDeg, rollDeg)
            val absZ = abs(rot[2])
            if (absZ > eqMaxAbsZ) eqMaxAbsZ = absZ
        }
    }

    return SphereUvOrientation(
        vertexCount = n,
        minV = minV,
        maxV = maxV,
        localV0 = localV0,
        localV1 = localV1,
        pitchDeg = pitchDeg,
        yawDeg = yawDeg,
        rollDeg = rollDeg,
        worldV0 = worldV0,
        worldV1 = worldV1,
        equatorMaxAbsZ = eqMaxAbsZ,
    )
}

/**
 * Computes natural cinematic fade/sweep duration (ms) between environment modes,
 * scaling proportionally when reversing mid-transition so interruptions never feel rushed or sluggish.
 *
 * Directional Pure Black curtain timings:
 * - Passthrough -> Pure Black: ~760 ms (from Dimmed: ~580 ms)
 * - Pure Black -> Passthrough: ~680 ms (to Dimmed: ~540 ms)
 * - Passthrough <-> Dimmed: preserves crisp 150..340 ms uniform dimming fade.
 */
fun computeCurtainTransitionDurationMs(
    fromMode: CinemaEnvMode,
    toMode: CinemaEnvMode,
    currentDim: Float,
    targetDim: Float = if (toMode == CinemaEnvMode.PURE_BLACK) 1f else 0f,
    currentSweep: Float? = null,
    targetSweep: Float? = null,
): Long {
    if (fromMode == toMode && toMode != CinemaEnvMode.DIMMED && currentSweep == null) return 0L
    val sweepMode = currentSweep != null && targetSweep != null
    val delta =
        if (sweepMode) {
            abs(targetSweep!!.coerceIn(0f, 1f) - currentSweep!!.coerceIn(0f, 1f))
        } else {
            abs(targetDim.coerceIn(0f, 1f) - currentDim.coerceIn(0f, 1f))
        }
    if (delta <= 0.001f) return 0L
    return when {
        toMode == CinemaEnvMode.PURE_BLACK -> {
            val base = if (fromMode == CinemaEnvMode.DIMMED) 580f else 760f
            val scale =
                if (sweepMode) delta.coerceIn(0.20f, 1f)
                else if (fromMode == CinemaEnvMode.DIMMED) 1f
                else delta.coerceIn(0.20f, 1f)
            (base * scale).toLong().coerceIn(160L, 780L)
        }
        fromMode == CinemaEnvMode.PURE_BLACK && toMode == CinemaEnvMode.PASSTHROUGH -> {
            (680f * delta.coerceIn(0.22f, 1f)).toLong().coerceIn(180L, 700L)
        }
        fromMode == CinemaEnvMode.PURE_BLACK && toMode == CinemaEnvMode.DIMMED -> {
            val scale = if (sweepMode) delta.coerceIn(0.22f, 1f) else 1f
            (540f * scale).toLong().coerceIn(160L, 560L)
        }
        toMode == CinemaEnvMode.PASSTHROUGH -> {
            (300f * delta.coerceIn(0.35f, 1f)).toLong().coerceIn(150L, 320L)
        }
        else -> {
            (320f * delta.coerceIn(0.35f, 1f)).toLong().coerceIn(150L, 340L)
        }
    }
}

/**
 * Computes RGBA for the 360-degree immersive dimming dome surrounding the viewer.
 * - `pureBlackBlend == 0f`: Mixed-mode translucent obsidian/ambient wash (capped at 0.92 alpha).
 * - `pureBlackBlend in (0f..1f]`: Smoothly converges RGB to true #000000 and allows alpha up to 1.0f
 *   so the theatrical curtain seamlessly bridges into/out of StageStyle.Full with zero abrupt cut.
 */
fun computeEnvironmentDomeRgba(
    avg: Rgb,
    dim: Float,
    tint: Boolean,
    pureBlackBlend: Float = 0f,
): FloatArray {
    val pb = pureBlackBlend.coerceIn(0f, 1f)
    val maxAlpha = 0.92f + (1f - 0.92f) * pb
    val alpha = dim.coerceIn(0f, maxAlpha)
    val baseR: Float
    val baseG: Float
    val baseB: Float
    if (!tint) {
        baseR = 0.010f
        baseG = 0.013f
        baseB = 0.020f
    } else {
        val glow = enhanceAmbientGlowColor(avg)
        baseR = (0.010f + glow.r * 0.20f).coerceIn(0f, 0.32f)
        baseG = (0.012f + glow.g * 0.20f).coerceIn(0f, 0.32f)
        baseB = (0.018f + glow.b * 0.22f).coerceIn(0f, 0.36f)
    }
    val colorKeep = 1f - pb
    return floatArrayOf(baseR * colorKeep, baseG * colorKeep, baseB * colorKeep, alpha)
}

/**
 * Extracts a restrained, velvety deep-cinema ambient wash color from Hero backdrop samples.
 * - Filters out dead-black shadows and blown-out white highlights.
 * - Weights chromatic mid-tones over neutral dark backgrounds so signature film mood survives.
 * - Returns null for monochrome/near-neutral imagery so PICO OS 6 smoked glass stays pure neutral.
 * - Clamps saturation [0.20, 0.56] and value [0.28, 0.44] to guarantee zero garish/neon glare.
 */
fun computeHeroAtmosphereRgb(samples: List<Rgb>): Rgb? {
    if (samples.isEmpty()) return null
    var wSum = 0f
    var rAcc = 0f
    var gAcc = 0f
    var bAcc = 0f
    for (raw in samples) {
        val c = raw.clamped()
        val maxC = max(c.r, max(c.g, c.b))
        val minC = min(c.r, min(c.g, c.b))
        if (maxC < 0.08f || minC > 0.90f) continue
        val sat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
        val luma = c.luma()
        val midTone = (1f - abs(luma - 0.42f)).coerceIn(0.15f, 1f)
        val w = (0.18f + sat.pow(1.45f) * 2.2f) * midTone
        wSum += w
        rAcc += c.r * w
        gAcc += c.g * w
        bAcc += c.b * w
    }
    if (wSum <= 1e-4f) return null
    val ar = (rAcc / wSum).coerceIn(0f, 1f)
    val ag = (gAcc / wSum).coerceIn(0f, 1f)
    val ab = (bAcc / wSum).coerceIn(0f, 1f)

    val maxC = max(ar, max(ag, ab))
    val minC = min(ar, min(ag, ab))
    val delta = maxC - minC
    val sat = if (maxC > 1e-4f) delta / maxC else 0f
    if (sat < 0.08f) return null

    var hue =
        when {
            delta <= 1e-5f -> 0f
            maxC == ar -> 60f * (((ag - ab) / delta) % 6f)
            maxC == ag -> 60f * (((ab - ar) / delta) + 2f)
            else -> 60f * (((ar - ag) / delta) + 4f)
        }
    if (hue < 0f) hue += 360f

    val targetS = (sat * 0.78f).coerceIn(0.20f, 0.56f)
    val targetV = (0.28f + maxC * 0.16f).coerceIn(0.28f, 0.44f)
    return hsvToRgbPure(hue, targetS, targetV)
}

private fun hsvToRgbPure(hueDeg: Float, sat: Float, value: Float): Rgb {
    val h = ((hueDeg % 360f) + 360f) % 360f
    val c = value * sat
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
    val m = value - c
    val (rp, gp, bp) =
        when {
            h < 60f -> Triple(c, x, 0f)
            h < 120f -> Triple(x, c, 0f)
            h < 180f -> Triple(0f, c, x)
            h < 240f -> Triple(0f, x, c)
            h < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
    return Rgb(rp + m, gp + m, bp + m).clamped()
}

/**
 * Samples a 24x14 grid across the Hero artwork's lower-mid cinema zone (y in 24%..94%, x in 8%..92%)
 * to extract an atmospheric deep tint that bridges the Hero seamlessly into rows below.
 */
fun extractHeroAtmosphereRgb(bitmap: Bitmap): Rgb? {
    if (bitmap.isRecycled || bitmap.width < 4 || bitmap.height < 4) return null
    if (bitmap.config == Bitmap.Config.HARDWARE) return null
    val w = bitmap.width
    val h = bitmap.height
    val cols = 24
    val rows = 14
    val samples = ArrayList<Rgb>(cols * rows)
    for (ry in 0 until rows) {
        val yf = 0.24f + (ry.toFloat() / (rows - 1)) * 0.70f
        val py = (yf * (h - 1)).toInt().coerceIn(0, h - 1)
        for (cx in 0 until cols) {
            val xf = 0.08f + (cx.toFloat() / (cols - 1)) * 0.84f
            val px = (xf * (w - 1)).toInt().coerceIn(0, w - 1)
            val argb = bitmap.getPixel(px, py)
            val a = (argb ushr 24) and 0xFF
            if (a < 32) continue
            val r = ((argb ushr 16) and 0xFF) / 255f
            val g = ((argb ushr 8) and 0xFF) / 255f
            val b = (argb and 0xFF) / 255f
            samples.add(Rgb(r, g, b))
        }
    }
    return computeHeroAtmosphereRgb(samples)
}

fun featherNormForLevel(level: Int): Float =
    when (level.coerceIn(0, 2)) {
        1 -> 0.058f // 轻微 — airy optical edge
        2 -> 0.135f // 柔和 — Photon / VisionOS seamless dissolution
        else -> 0f // 关闭
    }

fun cornerNormForLevel(level: Int): Float =
    when (level.coerceIn(0, SQUARE_CORNER_LEVEL)) {
        1 -> 0.028f // 紧致
        2 -> 0.068f // 大圆角
        SQUARE_CORNER_LEVEL -> 0f // 直角
        else -> 0.046f // 标准
    }

/** PureMvc.aar forces a nonzero corner radius whenever its feather pass is active. */
internal fun mvcFeatherNorm(p: Prefs): Float =
    if (p.corner == SQUARE_CORNER_LEVEL) 0f else featherNormForLevel(p.feather)

/** Keeps 3D panel mesh, zero-copy vignette, external PhotonGlow, and GLES edge feather profiles aligned. */
internal fun featheredCornerNorm(cornerNorm: Float, featherNorm: Float): Float =
    if (cornerNorm == 0f) 0f else max(cornerNorm, featherNorm * 1.15f).coerceIn(0f, 0.34f)

/**
 * High-resolution 2D spatial ambient color field (24x14 = 336 independent local color cells,
 * row-major top-to-bottom, left-to-right) sampled directly from the active cropped video frame.
 * Preserves localized lighting (e.g. lantern on upper-right, lightning on right, dark shadow on left)
 * so ambient bloom matches Photon / VisionOS optical projection instead of muddy 4-edge averaging.
 */
class AmbientField(
    val rgb: FloatArray,
    val average: Rgb,
) {
    /**
     * Lightweight O(1)/fast-scan check for all-black startup or fade-to-black frames.
     * Avoids running 24 Hz multi-pass Gaussian blur while edge264-mvc is decoding startup frames.
     */
    fun isEffectivelyBlack(threshold: Float = 0.004f): Boolean {
        if (this === Black) return true
        if (average.r > threshold || average.g > threshold || average.b > threshold) return false
        val n = min(rgb.size, FLOAT_COUNT)
        for (i in 0 until n) {
            if (rgb[i] > threshold) return false
        }
        return true
    }

    companion object {
        const val GRID_W = 24
        const val GRID_H = 14
        const val FLOAT_COUNT = GRID_W * GRID_H * 3

        val Black = AmbientField(FloatArray(FLOAT_COUNT), Rgb())

        fun fromFloatArray(src: FloatArray): AmbientField {
            if (src.size < FLOAT_COUNT) return Black
            val copy = FloatArray(FLOAT_COUNT)
            var rSum = 0f
            var gSum = 0f
            var bSum = 0f
            val cells = GRID_W * GRID_H
            for (i in 0 until cells) {
                val o = i * 3
                val r = src[o].coerceIn(0f, 1f)
                val g = src[o + 1].coerceIn(0f, 1f)
                val b = src[o + 2].coerceIn(0f, 1f)
                copy[o] = r
                copy[o + 1] = g
                copy[o + 2] = b
                rSum += r
                gSum += g
                bSum += b
            }
            return AmbientField(copy, Rgb(rSum / cells, gSum / cells, bSum / cells))
        }
    }
}

/**
 * Downsamples a bottom-up OpenGL RGBA8 readback buffer (inside the active cropped region) into a
 * top-to-bottom 24x14 [AmbientField] using chromatic/peak-energy weighted sampling so vibrant edge
 * colors (lanterns, emerald logos, sunsets, neon) radiate cleanly without getting muddied by dark
 * neighbor pixels, while genuinely black cells stay exact zero.
 */
fun extractAmbientFieldFromRgba(
    rgba: ByteArray,
    w: Int,
    h: Int,
    cropLeftFrac: Float = 0f,
    cropTopFrac: Float = 0f,
    cropRightFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
): AmbientField {
    if (w < 4 || h < 4 || rgba.size < w * h * 4) return AmbientField.Black
    val cL = cropLeftFrac.coerceIn(0f, 0.25f)
    val cR = cropRightFrac.coerceIn(0f, 0.25f)
    val cT = cropTopFrac.coerceIn(0f, 0.25f)
    val cB = cropBottomFrac.coerceIn(0f, 0.25f)

    val xStart = (w * cL).toInt().coerceIn(0, w - 2)
    val xEnd = (w - (w * cR).toInt()).coerceIn(xStart + 2, w)
    val xSpan = (xEnd - xStart).coerceAtLeast(1)
    // OpenGL glReadPixels is bottom-up (y=0 bottom, y=h-1 top)
    val yBot = (h * cB).toInt().coerceIn(0, h - 2)
    val yTop = (h - (h * cT).toInt()).coerceIn(yBot + 2, h)
    val ySpan = (yTop - yBot).coerceAtLeast(1)

    val out = FloatArray(AmbientField.FLOAT_COUNT)
    var avgR = 0f
    var avgG = 0f
    var avgB = 0f
    val gw = AmbientField.GRID_W
    val gh = AmbientField.GRID_H

    for (gy in 0 until gh) {
        // Row gy=0 maps to top of active image (near yTop-1); gy=gh-1 maps to bottom (near yBot)
        val topFrac0 = gy.toFloat() / gh
        val topFrac1 = (gy + 1).toFloat() / gh
        val glY1 = (yTop - (topFrac0 * ySpan).toInt()).coerceIn(yBot + 1, yTop)
        val glY0 = (yTop - (topFrac1 * ySpan).toInt()).coerceIn(yBot, glY1 - 1)
        for (gx in 0 until gw) {
            val glX0 = (xStart + (gx * xSpan) / gw).coerceIn(xStart, xEnd - 1)
            val glX1 = (xStart + ((gx + 1) * xSpan) / gw).coerceIn(glX0 + 1, xEnd)
            var rAcc = 0f
            var gAcc = 0f
            var bAcc = 0f
            var wSum = 0f
            var cellMaxC = 0f
            for (y in glY0 until glY1) {
                val rowOff = y * w
                for (x in glX0 until glX1) {
                    val idx = (rowOff + x) * 4
                    val pr = (rgba[idx].toInt() and 0xFF) / 255f
                    val pg = (rgba[idx + 1].toInt() and 0xFF) / 255f
                    val pb = (rgba[idx + 2].toInt() and 0xFF) / 255f
                    val maxC = max(pr, max(pg, pb))
                    if (maxC > cellMaxC) cellMaxC = maxC
                    val minC = min(pr, min(pg, pb))
                    val sat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
                    // Chromatic & luminance energy weight: preserves saturated highlights over dark gaps
                    val pw = 0.20f + 1.30f * maxC + 3.20f * sat * maxC
                    rAcc += pr * pw
                    gAcc += pg * pw
                    bAcc += pb * pw
                    wSum += pw
                }
            }
            val o = (gy * gw + gx) * 3
            if (wSum <= 1e-5f || cellMaxC < 0.03f) {
                out[o] = 0f
                out[o + 1] = 0f
                out[o + 2] = 0f
            } else {
                val inv = 1f / wSum
                val fr = (rAcc * inv).coerceIn(0f, 1f)
                val fg = (gAcc * inv).coerceIn(0f, 1f)
                val fb = (bAcc * inv).coerceIn(0f, 1f)
                out[o] = fr
                out[o + 1] = fg
                out[o + 2] = fb
                avgR += fr
                avgG += fg
                avgB += fb
            }
        }
    }
    val total = (gw * gh).toFloat()
    return AmbientField(out, Rgb(avgR / total, avgG / total, avgB / total))
}

/** Luminous jewel-tone emission sample for Photon-grade ambient edge glow (straight RGB + emission energy). */
data class PhotonGlowEmission(
    val r: Float,
    val g: Float,
    val b: Float,
    val energy: Float,
)

/**
 * Converts a raw perimeter video RGB sample into a clean, vibrant, jewel-bright optical halo emission:
 * - Pure black / near-black pixels (maxC <= 0.025) gate cleanly to 0 energy (zero grey fog).
 * - Rich mid-dark hues (e.g. emerald dragon logo, moody neon, deep ocean) are normalized upward in
 *   luminance while preserving exact hue ratios and boosted in vibrance so the outer glow reads as
 *   authentic colored light rather than muddy dark tint.
 */
fun computePhotonGlowEmission(r0: Float, g0: Float, b0: Float): PhotonGlowEmission {
    val cr = r0.coerceIn(0f, 1f)
    val cg = g0.coerceIn(0f, 1f)
    val cb = b0.coerceIn(0f, 1f)
    val maxC = max(cr, max(cg, cb))
    val minC = min(cr, min(cg, cb))
    val gateT = ((maxC - 0.025f) / 0.095f).coerceIn(0f, 1f)
    val darkGate = gateT * gateT * (3f - 2f * gateT)
    if (darkGate <= 0.001f) return PhotonGlowEmission(0f, 0f, 0f, 0f)

    val sat = if (maxC > 1e-4f) (maxC - minC) / maxC else 0f
    val targetPeak = (0.58f + 0.42f * maxC.pow(0.45f)).coerceIn(0f, 1f)
    val liftScale = targetPeak / max(maxC, 0.05f)
    val lr = (cr * liftScale).coerceIn(0f, 1f)
    val lg = (cg * liftScale).coerceIn(0f, 1f)
    val lb = (cb * liftScale).coerceIn(0f, 1f)

    val liftedLuma = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
    val satBoost = 1.38f + 0.22f * sat
    val rr = (liftedLuma + (lr - liftedLuma) * satBoost).coerceIn(0f, 1f)
    val gg = (liftedLuma + (lg - liftedLuma) * satBoost).coerceIn(0f, 1f)
    val bb = (liftedLuma + (lb - liftedLuma) * satBoost).coerceIn(0f, 1f)

    val energy = ((0.56f + 0.32f * maxC.pow(0.50f) + 0.18f * sat) * darkGate).coerceIn(0f, 1f)
    return PhotonGlowEmission(rr, gg, bb, energy)
}

/** Responsive outer glow gain mapping slider [0.05..1.0] from delicate whisper to full Photon bloom. */
fun computePhotonGlowGain(intensity: Float): Float {
    val s = intensity.coerceIn(0f, 1f)
    if (s <= 0.01f) return 0f
    return (0.14f + 0.84f * s.pow(0.86f)).coerceIn(0f, 0.96f)
}

/**
 * Evaluates the normalized outer distance [0..1+] from a rounded-rectangle cinema screen silhouette
 * in the behind-screen Photon Augment UV space:
 * - Inside the rounded video boundary: returns 0f.
 * - Outside the rounded video boundary (including the 90° geometric corners outside the rounded arc!):
 *   returns `sdf / haloNorm` so corners radiate smoothly around the curved screen instead of poking
 *   out as square 90° tabs behind the video corners.
 * - Reaches 1.0f at the outer edge of the symmetric Augment padding band on all 4 sides.
 */
fun computePhotonGlowRoundedOutDist(
    uRaw: Float,
    vRaw: Float,
    padXFrac: Float,
    padYFrac: Float,
    aspect: Float,
    cornerNorm: Float,
    featherNorm: Float = 0f,
): Float {
    val px = padXFrac.coerceIn(0.04f, 0.40f)
    val py = padYFrac.coerceIn(0.04f, 0.40f)
    val innerW = (1f - 2f * px).coerceAtLeast(0.2f)
    val innerH = (1f - 2f * py).coerceAtLeast(0.2f)
    val asp = aspect.coerceIn(0.5f, 3.5f)
    // Height-normalized halo thickness (matches horizontal halo because haloDp is identical on all 4 sides)
    val haloNormX = (px / innerW) * asp
    val haloNormY = py / innerH
    val haloNorm = min(haloNormX, haloNormY).coerceAtLeast(1e-3f)

    val halfW = 0.5f * asp
    val halfH = 0.5f
    val posX = (uRaw - 0.5f) * asp
    val posY = vRaw - 0.5f
    val effectiveCorner =
        if (featherNorm > 0.0005f) {
            featheredCornerNorm(cornerNorm, featherNorm)
        } else {
            cornerNorm.coerceIn(0f, 0.20f)
        }
    val r = effectiveCorner.coerceAtMost(min(halfW, halfH) * 0.95f)
    val qx = abs(posX) - (halfW - r)
    val qy = abs(posY) - (halfH - r)
    val outLen = kotlin.math.hypot(max(qx, 0f).toDouble(), max(qy, 0f).toDouble()).toFloat()
    val inDist = min(max(qx, qy), 0f)
    val sdf = outLen + inDist - r
    if (sdf <= 0f) return 0f
    return (sdf / haloNorm).coerceAtLeast(0f)
}

/** Per-cell exponential temporal smoother for flicker-free 24 Hz spatial ambient light projection. */
class AmbientFieldSmoother(private val tauSec: Float = 0.24f) {
    private val cur = FloatArray(AmbientField.FLOAT_COUNT)
    private var curAvg = Rgb()
    private var maxChannel = 0f
    private var initialized = false

    fun reset() {
        cur.fill(0f)
        curAvg = Rgb()
        maxChannel = 0f
        initialized = false
    }

    /** True when no luminous energy remains in the smoothed field (e.g. before first frame or after fade-out). */
    fun isSettledBlack(threshold: Float = 0.004f): Boolean = !initialized || maxChannel <= threshold

    fun step(target: AmbientField, dtSec: Float): AmbientField {
        val dt = dtSec.coerceIn(0.001f, 2f)
        val alpha =
            if (!initialized) {
                initialized = true
                0.65f
            } else {
                (1.0 - exp((-dt / tauSec.coerceAtLeast(0.05f)).toDouble())).toFloat().coerceIn(0.03f, 1f)
            }
        val src = target.rgb
        val n = AmbientField.FLOAT_COUNT
        var peak = 0f
        for (i in 0 until n) {
            val v = cur[i] + (src[i] - cur[i]) * alpha
            cur[i] = v
            if (v > peak) peak = v
        }
        maxChannel = peak
        curAvg = curAvg.lerpTo(target.average, alpha)
        return AmbientField(cur, curAvg)
    }
}

enum class GlowRenderAction {
    SKIP,
    CLEAR,
    RENDER,
}

/**
 * Pure-JVM render gate eliminating redundant 24 Hz Photon glow multi-pass Gaussian blurs:
 * 1. Startup / black-field bypass: when both raw input and temporal smoother are black, skip 100%
 *    of smoothing, blur, bitmap allocation, and Compose state writes (freeing CPU for edge264-mvc).
 * 2. Static-frame delta check: when paused or on static scenes where neither the 24x14 color field
 *    nor any optical parameter changed beyond perceptual threshold, skip duplicate blur & allocation.
 */
class PhotonGlowRenderGate(
    private val fieldDeltaThreshold: Float = 0.006f,
) {
    private val lastRgb = FloatArray(AmbientField.FLOAT_COUNT)
    private var hasRenderedBitmap = false
    private var lastIntensity = -1f
    private var lastPadX = -1f
    private var lastPadY = -1f
    private var lastAspect = -1f
    private var lastCornerNorm = -1f
    private var lastFeatherNorm = -1f

    fun shouldSkipBlackIdle(rawField: AmbientField, smoother: AmbientFieldSmoother): Boolean =
        rawField.isEffectivelyBlack() && smoother.isSettledBlack()

    fun evaluateAfterStep(
        smoothedField: AmbientField,
        intensity: Float,
        padX: Float,
        padY: Float,
        aspect: Float,
        cornerNorm: Float,
        featherNorm: Float,
    ): GlowRenderAction {
        if (intensity <= 0.01f || smoothedField.isEffectivelyBlack()) {
            return if (hasRenderedBitmap) GlowRenderAction.CLEAR else GlowRenderAction.SKIP
        }
        if (!hasRenderedBitmap) return GlowRenderAction.RENDER
        if (
            abs(intensity - lastIntensity) > 0.004f ||
                abs(padX - lastPadX) > 0.002f ||
                abs(padY - lastPadY) > 0.002f ||
                abs(aspect - lastAspect) > 0.005f ||
                abs(cornerNorm - lastCornerNorm) > 0.002f ||
                abs(featherNorm - lastFeatherNorm) > 0.002f
        ) {
            return GlowRenderAction.RENDER
        }
        val cur = smoothedField.rgb
        val n = min(cur.size, lastRgb.size)
        for (i in 0 until n) {
            if (abs(cur[i] - lastRgb[i]) > fieldDeltaThreshold) {
                return GlowRenderAction.RENDER
            }
        }
        return GlowRenderAction.SKIP
    }

    fun markRendered(
        smoothedField: AmbientField,
        intensity: Float,
        padX: Float,
        padY: Float,
        aspect: Float,
        cornerNorm: Float,
        featherNorm: Float,
    ) {
        val n = min(smoothedField.rgb.size, lastRgb.size)
        System.arraycopy(smoothedField.rgb, 0, lastRgb, 0, n)
        lastIntensity = intensity
        lastPadX = padX
        lastPadY = padY
        lastAspect = aspect
        lastCornerNorm = cornerNorm
        lastFeatherNorm = featherNorm
        hasRenderedBitmap = true
    }

    fun markCleared() {
        hasRenderedBitmap = false
        lastRgb.fill(0f)
        lastIntensity = -1f
    }
}

/**
 * Outer radial falloff envelope for [PhotonGlowBitmapRenderer] with exact coordinate equivalence
 * to legacy (`ba54b91`) across the entire visible bloom (`outDist <= 0.80f`):
 * - Evaluates the classic legacy quintic falloff at `dLegacy = outDist * PHOTON_GLOW_DEAD_AIR_SCALE`
 *   (zero at `dLegacy = 0.86f`) so physical-dp brightness matches `ba54b91` 1:1 with zero discount.
 * - Multiplies by a smooth cubic Hermite edge safety taper (`1f` for `outDist <= 0.80f`, smoothly
 *   reaching exact `0f` at `outDist >= 0.95f`) so even 100% intensity against bright passthrough
 *   white walls has zero rectangular hard border.
 */
fun computePhotonGlowOuterEnvelope(outDist: Float): Float {
    if (outDist >= 0.95f) return 0f
    val dLegacy = outDist.coerceAtLeast(0f) * PHOTON_GLOW_DEAD_AIR_SCALE
    val envT = ((0.86f - dLegacy) / 0.86f).coerceIn(0f, 1f)
    if (envT <= 0f) return 0f
    val envQuintic = envT * envT * envT * (envT * (envT * 6f - 15f) + 10f)
    val legacyEnv = envQuintic * (0.28f + 0.72f * envT)
    val edgeSafety =
        if (outDist <= 0.80f) {
            1f
        } else {
            val s = ((0.95f - outDist) / (0.95f - 0.80f)).coerceIn(0f, 1f)
            s * s * (3f - 2f * s)
        }
    return (legacyEnv * edgeSafety).coerceIn(0f, 1f)
}

/**
 * Zero-GC double-buffered CPU/Skia Photon ambient glow renderer producing 128x72 ARGB_8888 Bitmaps
 * for an unclipped behind-screen Compose Augment (offset z = -36dp).
 *
 * Why Augment + Bitmap instead of a SpatialView child Entity:
 * Empirically verified on B3110 (PICO OS 6.3.3): WindowContainer hard-clips 3D SpatialView entities
 * to its 2D window rectangle, making any glow outside the video border 100% invisible. Mounting a
 * behind-screen Augment (`enableMaterialBackground = false`) sized `(videoW + 2*halo) x (videoH + 2*halo)`
 * bypasses window clipping cleanly while keeping the video rect and all controls completely untouched.
 */
class PhotonGlowBitmapRenderer {
    val bufW = 128
    val bufH = 72
    private val count = bufW * bufH

    private val chR = FloatArray(count)
    private val chG = FloatArray(count)
    private val chB = FloatArray(count)
    private val chA = FloatArray(count)
    private val coronaR = FloatArray(count)
    private val coronaG = FloatArray(count)
    private val coronaB = FloatArray(count)
    private val coronaA = FloatArray(count)
    private val tmpR = FloatArray(count)
    private val tmpG = FloatArray(count)
    private val tmpB = FloatArray(count)
    private val tmpA = FloatArray(count)
    private val argbPixels = IntArray(count)
    private var loggedOnce = false

    private fun sampleFieldBilinear(src: FloatArray, u: Float, v: Float, out3: FloatArray) {
        val gw = AmbientField.GRID_W
        val gh = AmbientField.GRID_H
        val fx = (u.coerceIn(0f, 1f) * (gw - 1)).coerceIn(0f, (gw - 1).toFloat())
        val fy = (v.coerceIn(0f, 1f) * (gh - 1)).coerceIn(0f, (gh - 1).toFloat())
        val x0 = fx.toInt().coerceIn(0, gw - 1)
        val y0 = fy.toInt().coerceIn(0, gh - 1)
        val x1 = (x0 + 1).coerceAtMost(gw - 1)
        val y1 = (y0 + 1).coerceAtMost(gh - 1)
        val tx = fx - x0
        val ty = fy - y0
        val w00 = (1f - tx) * (1f - ty)
        val w10 = tx * (1f - ty)
        val w01 = (1f - tx) * ty
        val w11 = tx * ty
        val i00 = (y0 * gw + x0) * 3
        val i10 = (y0 * gw + x1) * 3
        val i01 = (y1 * gw + x0) * 3
        val i11 = (y1 * gw + x1) * 3
        out3[0] = src[i00] * w00 + src[i10] * w10 + src[i01] * w01 + src[i11] * w11
        out3[1] = src[i00 + 1] * w00 + src[i10 + 1] * w10 + src[i01 + 1] * w01 + src[i11 + 1] * w11
        out3[2] = src[i00 + 2] * w00 + src[i10 + 2] * w10 + src[i01 + 2] * w01 + src[i11 + 2] * w11
    }

    private fun boxBlurH(src: FloatArray, dst: FloatArray, radius: Int) {
        val w = bufW
        val h = bufH
        val inv = 1f / (radius * 2 + 1)
        for (y in 0 until h) {
            val row = y * w
            var acc = src[row] * (radius + 1)
            for (k in 1..radius) acc += src[row + k.coerceAtMost(w - 1)]
            for (x in 0 until w) {
                dst[row + x] = acc * inv
                val addIdx = (x + radius + 1).coerceAtMost(w - 1)
                val subIdx = (x - radius).coerceAtLeast(0)
                acc += src[row + addIdx] - src[row + subIdx]
            }
        }
    }

    private fun boxBlurV(src: FloatArray, dst: FloatArray, radius: Int) {
        val w = bufW
        val h = bufH
        val inv = 1f / (radius * 2 + 1)
        for (x in 0 until w) {
            var acc = src[x] * (radius + 1)
            for (k in 1..radius) acc += src[k.coerceAtMost(h - 1) * w + x]
            for (y in 0 until h) {
                dst[y * w + x] = acc * inv
                val addRow = (y + radius + 1).coerceAtMost(h - 1)
                val subRow = (y - radius).coerceAtLeast(0)
                acc += src[addRow * w + x] - src[subRow * w + x]
            }
        }
    }

    /**
     * Pure-JVM pixel renderer populating [argbPixels] (128x72 ARGB_8888) and returning a defensive
     * copy when any luminous pixel is non-zero, or `null` when fully transparent.
     */
    fun renderPixels(
        field: AmbientField,
        intensity: Float,
        padXFrac: Float,
        padYFrac: Float,
        aspect: Float = 16f / 9f,
        cornerNorm: Float = 0.046f,
        featherNorm: Float = 0f,
    ): IntArray? {
        val peak =
            renderIntoBuffer(
                field = field,
                intensity = intensity,
                padXFrac = padXFrac,
                padYFrac = padYFrac,
                aspect = aspect,
                cornerNorm = cornerNorm,
                featherNorm = featherNorm,
            )
        return if (peak < 0f) null else argbPixels.copyOf()
    }

    private fun renderIntoBuffer(
        field: AmbientField,
        intensity: Float,
        padXFrac: Float,
        padYFrac: Float,
        aspect: Float,
        cornerNorm: Float,
        featherNorm: Float,
    ): Float {
        val strength = intensity.coerceIn(0f, 1f)
        if (strength <= 0.01f) return -1f

        val px = padXFrac.coerceIn(0.04f, 0.40f)
        val py = padYFrac.coerceIn(0.04f, 0.40f)
        val innerW = (1f - 2f * px).coerceAtLeast(0.2f)
        val innerH = (1f - 2f * py).coerceAtLeast(0.2f)
        val safeAspect = aspect.coerceIn(0.5f, 3.5f)
        val sample = FloatArray(3)

        for (y in 0 until bufH) {
            val ny = (y + 0.5f) / bufH
            val vRaw = (ny - py) / innerH
            for (x in 0 until bufW) {
                val nx = (x + 0.5f) / bufW
                val uRaw = (nx - px) / innerW
                val idx = y * bufW + x
                val outDist =
                    computePhotonGlowRoundedOutDist(
                        uRaw = uRaw,
                        vRaw = vRaw,
                        padXFrac = px,
                        padYFrac = py,
                        aspect = safeAspect,
                        cornerNorm = cornerNorm,
                        featherNorm = featherNorm,
                    )
                val dLegacy = outDist * PHOTON_GLOW_DEAD_AIR_SCALE
                val seedWeight =
                    if (dLegacy <= 0f) 1f
                    else if (dLegacy >= 0.34f) 0f
                    else {
                        val t = 1f - dLegacy / 0.34f
                        t * t * (3f - 2f * t)
                    }
                val coronaWeight =
                    if (dLegacy <= 0f) 0.94f
                    else if (dLegacy >= 0.60f) 0f
                    else {
                        val tailT = ((0.60f - dLegacy) / 0.32f).coerceIn(0f, 1f)
                        val tailSmooth = tailT * tailT * (3f - 2f * tailT)
                        (exp((-3.6 * dLegacy).toDouble()).toFloat() * tailSmooth).coerceIn(0f, 1f)
                    }

                if (seedWeight <= 0.001f && coronaWeight <= 0.001f) {
                    chR[idx] = 0f; chG[idx] = 0f; chB[idx] = 0f; chA[idx] = 0f
                    coronaR[idx] = 0f; coronaG[idx] = 0f; coronaB[idx] = 0f; coronaA[idx] = 0f
                } else {
                    sampleFieldBilinear(field.rgb, uRaw.coerceIn(0f, 1f), vRaw.coerceIn(0f, 1f), sample)
                    val em = computePhotonGlowEmission(sample[0], sample[1], sample[2])
                    if (em.energy <= 0.001f) {
                        chR[idx] = 0f; chG[idx] = 0f; chB[idx] = 0f; chA[idx] = 0f
                        coronaR[idx] = 0f; coronaG[idx] = 0f; coronaB[idx] = 0f; coronaA[idx] = 0f
                    } else {
                        val aWide = (seedWeight * em.energy).coerceIn(0f, 1f)
                        chR[idx] = em.r * aWide
                        chG[idx] = em.g * aWide
                        chB[idx] = em.b * aWide
                        chA[idx] = aWide

                        val aCor = (coronaWeight * em.energy).coerceIn(0f, 1f)
                        coronaR[idx] = em.r * aCor
                        coronaG[idx] = em.g * aCor
                        coronaB[idx] = em.b * aCor
                        coronaA[idx] = aCor
                    }
                }
            }
        }

        val blurFactor = 0.36f / PHOTON_GLOW_DEAD_AIR_SCALE
        val radX = (px * bufW * blurFactor).roundToInt().coerceIn(4, 18)
        val radY = (py * bufH * blurFactor).roundToInt().coerceIn(4, 16)
        repeat(3) {
            boxBlurH(chR, tmpR, radX); boxBlurV(tmpR, chR, radY)
            boxBlurH(chG, tmpG, radX); boxBlurV(tmpG, chG, radY)
            boxBlurH(chB, tmpB, radX); boxBlurV(tmpB, chB, radY)
            boxBlurH(chA, tmpA, radX); boxBlurV(tmpA, chA, radY)
        }
        val corRadX = (radX / 3).coerceIn(2, 6)
        val corRadY = (radY / 3).coerceIn(2, 5)
        boxBlurH(coronaR, tmpR, corRadX); boxBlurV(tmpR, coronaR, corRadY)
        boxBlurH(coronaG, tmpG, corRadX); boxBlurV(tmpG, coronaG, corRadY)
        boxBlurH(coronaB, tmpB, corRadX); boxBlurV(tmpB, coronaB, corRadY)
        boxBlurH(coronaA, tmpA, corRadX); boxBlurV(tmpA, coronaA, corRadY)

        val gain = computePhotonGlowGain(strength)
        var peakOuterA = 0f
        var anyNonZero = false
        for (y in 0 until bufH) {
            val ny = (y + 0.5f) / bufH
            val vRaw = (ny - py) / innerH
            val isBorderY = y == 0 || y == bufH - 1
            for (x in 0 until bufW) {
                val idx = y * bufW + x
                if (isBorderY || x == 0 || x == bufW - 1) {
                    // Strict 1-texel transparent safety rim prevents bilinear quad-edge bleed at any aspect/preset
                    argbPixels[idx] = 0
                    continue
                }
                val nx = (x + 0.5f) / bufW
                val uRaw = (nx - px) / innerW
                val outDist =
                    computePhotonGlowRoundedOutDist(
                        uRaw = uRaw,
                        vRaw = vRaw,
                        padXFrac = px,
                        padYFrac = py,
                        aspect = safeAspect,
                        cornerNorm = cornerNorm,
                        featherNorm = featherNorm,
                    )
                val env = computePhotonGlowOuterEnvelope(outDist)
                val wA = chA[idx] * 0.78f
                val cA = coronaA[idx] * 0.66f
                val sumPremulA = wA + cA
                val mergedA = (wA + cA * (1f - wA * 0.42f)).coerceIn(0f, 1f)
                val outA = (mergedA * env * gain).coerceIn(0f, 0.94f)
                if (outA <= 0.002f || sumPremulA <= 0.001f) {
                    argbPixels[idx] = 0
                } else {
                    anyNonZero = true
                    if (outDist in 0.08f..0.48f && outA > peakOuterA) peakOuterA = outA
                    val invA = 1f / sumPremulA
                    val r = ((chR[idx] * 0.78f + coronaR[idx] * 0.66f) * invA).coerceIn(0f, 1f)
                    val g = ((chG[idx] * 0.78f + coronaG[idx] * 0.66f) * invA).coerceIn(0f, 1f)
                    val b = ((chB[idx] * 0.78f + coronaB[idx] * 0.66f) * invA).coerceIn(0f, 1f)
                    val ai = (outA * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val ri = (r * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val gi = (g * 255f + 0.5f).toInt().coerceIn(0, 255)
                    val bi = (b * 255f + 0.5f).toInt().coerceIn(0, 255)
                    argbPixels[idx] = (ai shl 24) or (ri shl 16) or (gi shl 8) or bi
                }
            }
        }
        return if (anyNonZero) peakOuterA else -1f
    }

    /** Renders a fresh 128x72 ARGB_8888 Bitmap (caller swaps reference on UI state). */
    fun renderBitmap(
        field: AmbientField,
        intensity: Float,
        padXFrac: Float,
        padYFrac: Float,
        aspect: Float = 16f / 9f,
        cornerNorm: Float = 0.046f,
        featherNorm: Float = 0f,
    ): Bitmap? {
        val peakOuterA =
            renderIntoBuffer(
                field = field,
                intensity = intensity,
                padXFrac = padXFrac,
                padYFrac = padYFrac,
                aspect = aspect,
                cornerNorm = cornerNorm,
                featherNorm = featherNorm,
            )
        if (peakOuterA < 0f) return null
        if (!loggedOnce && field.average.let { it.r + it.g + it.b } > 0.06f) {
            loggedOnce = true
            val px = padXFrac.coerceIn(0.04f, 0.40f)
            val py = padYFrac.coerceIn(0.04f, 0.40f)
            Log.i(
                "PureVideoGlow",
                "Photon Augment glow ${bufW}x${bufH} pad=(%.3f,%.3f) corner=%.3f feather=%.3f strength=%.2f peakOuterA=%.2f avg=(%.2f,%.2f,%.2f)"
                    .format(px, py, cornerNorm, featherNorm, intensity.coerceIn(0f, 1f), peakOuterA, field.average.r, field.average.g, field.average.b),
            )
        }
        return Bitmap.createBitmap(argbPixels, bufW, bufH, Bitmap.Config.ARGB_8888)
    }
}

data class CinemaEnvTarget(
    val inPlayer: Boolean = false,
    val pureBlack: Boolean = false,
    val dim: Float = 0f,
    val tint: Boolean = true,
    val hideHands: Boolean = false,
) {
    val mode: CinemaEnvMode
        get() = if (!inPlayer) CinemaEnvMode.PASSTHROUGH else resolveCinemaEnvMode(pureBlack, dim)

    companion object {
        val Off = CinemaEnvTarget()
    }
}

enum class ActiveStageKind {
    NONE,
    MIXED,
    FULL,
}

/** Formats concise diagnostic text for the Diagnostics tab reflecting active scene plugin & Stage state. */
fun formatCinemaEnvDiag(
    p: Prefs,
    activeStage: ActiveStageKind,
    resolvedScene: ResolvedCinemaSceneState? = null,
    registry: CinemaSceneRegistry = CinemaSceneRegistry.default,
): String {
    val scene = resolvedScene ?: resolveEffectiveSceneState(p, registry = registry)
    return scene.plugin.formatDiagnosticSummary(
        params = scene.params,
        stageSettled = activeStage == ActiveStageKind.FULL,
        dynamicLightFallback = scene.dynamicLightFallback,
    )
}

/** Pure-JVM helper determining whether the opaque #000000 zero-light seal should engage. */
fun shouldSealPureBlackVoidDome(
    active: Boolean,
    dim: Float,
    pureBlackBlend: Float,
    sweepProgress: Float = 1f,
): Boolean = active && dim >= 0.995f && pureBlackBlend >= 0.995f && sweepProgress >= 0.999f

/** Process-wide state bridge connecting Cinema player, HomePage stage controller, and Full-Space Stages. */
object CinemaEnvironmentState {
    var target by mutableStateOf(CinemaEnvTarget.Off)
        private set
    var active by mutableStateOf(false)
    var dim by mutableFloatStateOf(0f)
    var pureBlackBlend by mutableFloatStateOf(0f)
    var sweepProgress by mutableFloatStateOf(0f)
    var sweepBaseDim by mutableFloatStateOf(0f)
    var sweepBaseTint by mutableStateOf(false)
    var tint by mutableStateOf(true)
    var avgColor by mutableStateOf(Rgb())
    var hideHands by mutableStateOf(false)
    var activeStageKind by mutableStateOf(ActiveStageKind.NONE)
    var transitioning by mutableStateOf(false)
    var domeReadyEpoch by mutableIntStateOf(0)

    fun publishTarget(next: CinemaEnvTarget) {
        target = next
        hideHands = next.inPlayer && next.pureBlack && next.hideHands
    }

    fun updateAvgColor(avg: Rgb) {
        this.avgColor = avg
    }

    fun updateDome(
        active: Boolean,
        dim: Float,
        pureBlackBlend: Float,
        tint: Boolean,
        sweepProgress: Float = if (pureBlackBlend >= 0.995f && dim >= 0.995f) 1f else 0f,
        sweepBaseDim: Float = if (pureBlackBlend >= 0.995f) 0f else dim,
        sweepBaseTint: Boolean = tint,
    ) {
        this.active = active
        this.dim = dim.coerceIn(0f, 1f)
        this.pureBlackBlend = pureBlackBlend.coerceIn(0f, 1f)
        this.sweepProgress = sweepProgress.coerceIn(0f, 1f)
        this.sweepBaseDim = sweepBaseDim.coerceIn(0f, 0.92f)
        this.sweepBaseTint = sweepBaseTint
        this.tint = tint
    }

    fun updateDirectionalSweep(
        sweepProgress: Float,
        baseDim: Float,
        baseTint: Boolean,
    ) {
        val sp = sweepProgress.coerceIn(0f, 1f)
        val bd = baseDim.coerceIn(0f, 0.92f)
        this.active = true
        this.sweepProgress = sp
        this.sweepBaseDim = bd
        this.sweepBaseTint = baseTint
        this.dim = (bd + (1f - bd) * sp).coerceIn(0f, 1f)
        this.pureBlackBlend = sp
        this.tint = baseTint
    }

    fun clear() {
        active = false
        dim = 0f
        pureBlackBlend = 0f
        sweepProgress = 0f
        sweepBaseDim = 0f
        sweepBaseTint = false
    }
}

const val CINEMA_DIM_STAGE_ID = "CinemaDimStage"
const val DIRECTIONAL_CURTAIN_FEATHER_WIDTH = 0.30f

/**
 * Empirically verified on PICO OS 6.3 (`PICO_Space_Pro_63`): `TextureResource.create(Bitmap)`
 * maps Android top-down Bitmap rows into bottom-up OpenGL UV space (`y = 0 -> v = 1`, `y = H-1 -> v = 0`).
 * Flipping V during 4x256 curtain texture generation guarantees `v = 0` (`-Z`, behind the cinema screen)
 * darkens FIRST on enter and clears LAST on exit.
 */
const val PICO_BITMAP_TEXTURE_V_FLIPPED = true

/**
 * Single unified Cinema Environment Stage (StageStyle.Mixed) serving BOTH Dimmed mode and Pure Black
 * Void Cinema without ever swapping Stages:
 * - Inner sphere (12.0m, BlendingMode.TRANSPARENT):
 *   - Settled Dimmed / Passthrough: binds persistent 2x2 opaque white texture multiplied by live
 *     `setBaseColor(Color4)` (zero dynamic texture allocation, instant slider drag & ambient tint).
 *   - Pure Black directional sweep (`sweepProgress in 0.001f..0.999f`): polar axis aligned so
 *     `v = 0` sits directly ahead behind the screen (`-Z`) and `v = 1` sits directly behind (`+Z`),
 *     streaming a tiny 4x256 ARGB_8888 feathered curtain texture at ~60Hz with immediate old-texture
 *     `close()` and Bitmap `recycle()`.
 * - Outer seal sphere (12.2m, BlendingMode.OPAQUE, #000000): latches ON once `sweepProgress >= 0.999f`
 *   so settled Pure Black Cinema is bit-exact zero-light with zero GPU/CPU overhead while keeping
 *   a single Stage lifecycle that ALWAYS returns cleanly to `SpaceState.SHARED_SPACE`.
 */
@Composable
fun CinemaEnvironmentStage() {
    val active = CinemaEnvironmentState.active
    val dim = CinemaEnvironmentState.dim
    val pureBlackBlend = CinemaEnvironmentState.pureBlackBlend
    val sweepProgress = CinemaEnvironmentState.sweepProgress
    val sweepBaseDim = CinemaEnvironmentState.sweepBaseDim
    val sweepBaseTint = CinemaEnvironmentState.sweepBaseTint
    val tint = CinemaEnvironmentState.tint
    val avg = CinemaEnvironmentState.avgColor
    val hideHands = CinemaEnvironmentState.hideHands
    val domeReadyEpoch = CinemaEnvironmentState.domeReadyEpoch
    val upperLimbManager = LocalStageUpperLimbRenderModelManager.current

    val domeHolder = remember { arrayOfNulls<UnlitMaterial>(1) }
    val entityHolder = remember { arrayOfNulls<ModelEntity>(1) }
    val opaqueMatHolder = remember { arrayOfNulls<UnlitMaterial>(1) }
    val opaqueEntityHolder = remember { arrayOfNulls<ModelEntity>(1) }
    val whiteTexHolder = remember { arrayOfNulls<TextureResource>(1) }
    val dynamicTexHolder = remember { arrayOfNulls<TextureResource>(1) }
    val usingWhiteTexHolder = remember { booleanArrayOf(true) }
    val samplerHolder = remember { arrayOfNulls<MaterialTextureSampler>(1) }
    val texOptHolder = remember { arrayOfNulls<TextureCreateOption>(1) }

    val sealPureBlack = shouldSealPureBlackVoidDome(active, dim, pureBlackBlend, sweepProgress)
    // Expose Stage handle as soon as the Stage dome is mounted and target enters a Stage backdrop
    // (or while exiting) so the Enter Glide runs IN PARALLEL with the directional dark curtain!
    val stageHostReady =
        CinemaEnvironmentState.target.mode != CinemaEnvMode.PASSTHROUGH || CinemaSceneHost.isExiting
    val attachSceneHost =
        CinemaSceneHost.rememberStageHost(
            stageHostReady = stageHostReady,
            stageBackdropSealed = sealPureBlack,
        )
    val stageOverlay = CinemaSceneHost.stageOverlayPanel()
    AttachKeyboardShortcutWindowBridge()

    LaunchedEffect(hideHands) {
        val mode = if (hideHands) UpperLimbRenderMode.Hidden else UpperLimbRenderMode.Visible
        val res = runCatching { upperLimbManager.setUpperLimbRenderMode(mode) }.getOrNull()
        Log.i("PureVideoEnv", "CinemaEnvironmentStage setUpperLimbRenderMode($mode) -> $res")
    }

    LaunchedEffect(
        domeReadyEpoch,
        active,
        dim,
        pureBlackBlend,
        sweepProgress,
        sweepBaseDim,
        sweepBaseTint,
        tint,
        avg,
        sealPureBlack,
    ) {
        val mat = domeHolder[0] ?: return@LaunchedEffect
        val sampler = samplerHolder[0] ?: return@LaunchedEffect
        val texOpt = texOptHolder[0] ?: return@LaunchedEffect
        val isDirectionalSweeping = active && sweepProgress > 0.001f && sweepProgress < 0.999f

        if (isDirectionalSweeping) {
            runCatching {
                val baseRgba =
                    if (sweepBaseDim > 0.001f) {
                        computeEnvironmentDomeRgba(avg, sweepBaseDim, sweepBaseTint, pureBlackBlend = 0f)
                    } else {
                        floatArrayOf(0f, 0f, 0f, 0f)
                    }
                val bmp =
                    createDirectionalCurtainBitmap(
                        sweepProgress = sweepProgress,
                        baseRgba = baseRgba,
                        featherWidth = DIRECTIONAL_CURTAIN_FEATHER_WIDTH,
                        flipV = PICO_BITMAP_TEXTURE_V_FLIPPED,
                    )
                val newTex =
                    try {
                        TextureResource.create(bmp, texOpt).apply { toGlobal() }
                    } finally {
                        bmp.recycle()
                    }
                mat.setBaseColor(Color4(1f, 1f, 1f, 1f))
                mat.setBaseColorTextureParameter(MaterialTextureParameter(newTex, sampler, 0))
                val prevTex = dynamicTexHolder[0]
                dynamicTexHolder[0] = newTex
                usingWhiteTexHolder[0] = false
                if (prevTex != null && prevTex !== newTex) {
                    runCatching { prevTex.close() }
                }
            }.onFailure { err ->
                Log.w("PureVideoEnv", "Directional curtain frame upload failed at sweep=$sweepProgress", err)
            }
            opaqueEntityHolder[0]?.enabled = false
        } else {
            runCatching {
                val rgba = computeEnvironmentDomeRgba(avg, if (active) dim else 0f, tint, pureBlackBlend)
                mat.setBaseColor(Color4(rgba[0], rgba[1], rgba[2], rgba[3]))
                if (!usingWhiteTexHolder[0]) {
                    whiteTexHolder[0]?.let { wt ->
                        mat.setBaseColorTextureParameter(MaterialTextureParameter(wt, sampler, 0))
                        usingWhiteTexHolder[0] = true
                    }
                    dynamicTexHolder[0]?.let { old ->
                        dynamicTexHolder[0] = null
                        runCatching { old.close() }
                    }
                }
            }
            opaqueEntityHolder[0]?.enabled = sealPureBlack
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { entityHolder[0]?.destroy() }
            runCatching { domeHolder[0]?.close() }
            runCatching { opaqueEntityHolder[0]?.destroy() }
            runCatching { opaqueMatHolder[0]?.close() }
            runCatching { dynamicTexHolder[0]?.close() }
            runCatching { whiteTexHolder[0]?.close() }
            entityHolder[0] = null
            domeHolder[0] = null
            opaqueEntityHolder[0] = null
            opaqueMatHolder[0] = null
            dynamicTexHolder[0] = null
            whiteTexHolder[0] = null
            samplerHolder[0] = null
            texOptHolder[0] = null
        }
    }

    SpatialView(
        modifier = CinemaSceneHost.stageGestureModifier(),
        attachments = stageOverlay?.content,
        initial = { content, _ ->
            runCatching {
                val sampler =
                    MaterialTextureSampler().apply {
                        sWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                        tWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                        magFilter = SamplerMagFilter.LINEAR
                        minFilter = SamplerMinFilter.LINEAR
                    }
                val texOpt =
                    TextureCreateOption().apply {
                        textureEncoding = TextureEncoding.LINEAR
                        mipmapMode = TextureMipmapMode.NONE
                    }
                val whiteBmp = createSolidWhiteTextureBitmap()
                val whiteTex =
                    try {
                        TextureResource.create(whiteBmp, texOpt).apply { toGlobal() }
                    } finally {
                        whiteBmp.recycle()
                    }
                samplerHolder[0] = sampler
                texOptHolder[0] = texOpt
                whiteTexHolder[0] = whiteTex
                usingWhiteTexHolder[0] = true

                val rgba =
                    computeEnvironmentDomeRgba(
                        avg,
                        if (active) dim else 0f,
                        tint,
                        pureBlackBlend,
                    )
                val mat =
                    UnlitMaterial.create(BlendingMode.TRANSPARENT).apply {
                        setCullingMode(MaterialCullingMode.NONE)
                        setDepthWrite(false)
                        setBaseColor(Color4(rgba[0], rgba[1], rgba[2], rgba[3]))
                        setBaseColorTextureParameter(MaterialTextureParameter(whiteTex, sampler, 0))
                    }
                mat.toGlobal()

                val geom = buildDirectionalCurtainSphereGeometry(radius = 12f, rings = 48, segments = 64)
                val vCount = geom.positions.size / 3
                val mesh =
                    runCatching {
                        val posList =
                            ArrayList<Vector3>(vCount).apply {
                                for (i in 0 until vCount) {
                                    add(
                                        Vector3(
                                            geom.positions[i * 3],
                                            geom.positions[i * 3 + 1],
                                            geom.positions[i * 3 + 2],
                                        )
                                    )
                                }
                            }
                        val normList =
                            ArrayList<Vector3>(vCount).apply {
                                for (i in 0 until vCount) {
                                    add(
                                        Vector3(
                                            geom.normals[i * 3],
                                            geom.normals[i * 3 + 1],
                                            geom.normals[i * 3 + 2],
                                        )
                                    )
                                }
                            }
                        val uvList =
                            ArrayList<Vector2>(vCount).apply {
                                for (i in 0 until vCount) {
                                    add(Vector2(geom.uv0[i * 2], geom.uv0[i * 2 + 1]))
                                }
                            }
                        val idxList = geom.indices.toList()
                        val model =
                            MeshModel(
                                positions = posList,
                                triangleIndices = idxList,
                                normals = normList,
                                tangents = emptyList(),
                                uv0 = uvList,
                            )
                        MeshResource.createWithMeshModel(
                            model,
                            BoundingBox(Vector3(0f, 0f, 0f), Vector3(12f, 12f, 12f)),
                            "PureVideoDirectionalCurtainDome",
                        )
                    }.getOrElse { err ->
                        Log.w("PureVideoEnv", "Directional MeshModel creation failed; falling back to createSphere", err)
                        MeshResource.createSphere(12f)
                    }

                val positions = runCatching { mesh.getPositions() }.getOrNull() ?: geom.positions
                val uv0 = runCatching { mesh.getUv0() }.getOrNull() ?: geom.uv0
                val orient = resolveDirectionalSphereOrientation(positions, uv0)
                Log.i(
                    "PureVideoEnv",
                    "CinemaDimSphere UV axis: verts=${orient.vertexCount} v=[%.3f..%.3f] localV0=(%.2f,%.2f,%.2f) localV1=(%.2f,%.2f,%.2f) rot=(pitch=%.1f,yaw=%.1f,roll=%.1f) -> worldV0=(%.2f,%.2f,%.2f) worldV1=(%.2f,%.2f,%.2f) eqMaxAbsZ=%.3f"
                        .format(
                            orient.minV,
                            orient.maxV,
                            orient.localV0[0],
                            orient.localV0[1],
                            orient.localV0[2],
                            orient.localV1[0],
                            orient.localV1[1],
                            orient.localV1[2],
                            orient.pitchDeg,
                            orient.yawDeg,
                            orient.rollDeg,
                            orient.worldV0[0],
                            orient.worldV0[1],
                            orient.worldV0[2],
                            orient.worldV1[0],
                            orient.worldV1[1],
                            orient.worldV1[2],
                            orient.equatorMaxAbsZ,
                        ),
                )

                val entity = ModelEntity(mesh, mat)
                entity.components[TransformComponent::class.java]?.apply {
                    setPosition(Vector3(0f, 1.5f, 0f))
                    setEulerAngles(EulerAngles(orient.pitchDeg, orient.yawDeg, orient.rollDeg))
                }
                domeHolder[0] = mat
                entityHolder[0] = entity

                val opaqueMat =
                    UnlitMaterial.create(BlendingMode.OPAQUE).apply {
                        setCullingMode(MaterialCullingMode.FRONT)
                        setDepthWrite(false)
                        setBaseColor(Color4(0f, 0f, 0f, 1f))
                    }
                opaqueMat.toGlobal()
                val opaqueMesh = MeshResource.createSphere(12.2f)
                val opaqueEntity = ModelEntity(opaqueMesh, opaqueMat)
                opaqueEntity.components[TransformComponent::class.java]?.setPosition(Vector3(0f, 1.5f, 0f))
                opaqueEntity.enabled = sealPureBlack
                opaqueMatHolder[0] = opaqueMat
                opaqueEntityHolder[0] = opaqueEntity

                content.addEntity(opaqueEntity)
                content.addEntity(entity)
                CinemaEnvironmentState.domeReadyEpoch++
                attachSceneHost(content, entity, opaqueEntity)
            }.onFailure { err ->
                Log.w("PureVideoEnv", "CinemaEnvironmentStage initial setup failed", err)
            }
        },
        update = { _, attachments -> stageOverlay?.place(attachments) },
    )
}

/**
 * Process-wide Stage teardown helper that safely closes PureVideo's single Stage (with or without
 * a live `SpatialNavigator`) and verifies PICO Spatial Runtime actually returns to `SpaceState.SHARED_SPACE`.
 */
suspend fun closeCinemaStageAndVerifySharedSpace(
    context: Context,
    navigator: SpatialNavigator? = null,
) =
    withContext(NonCancellable) {
        val initialSpace = runCatching { context.getSelfSpaceState() }.getOrNull()
        if (
            CinemaEnvironmentState.activeStageKind == ActiveStageKind.NONE &&
                initialSpace == SpaceState.SHARED_SPACE
        ) {
            return@withContext
        }
        suspend fun invokeClose() {
            if (navigator != null) {
                runCatching { navigator.closeStage() }
            } else {
                runCatching { closeSpatialStage() }
            }
        }
        invokeClose()
        for (attempt in 0 until 8) {
            delay(40L)
            val state = runCatching { context.getSelfSpaceState() }.getOrNull()
            if (state == SpaceState.SHARED_SPACE) {
                CinemaEnvironmentState.activeStageKind = ActiveStageKind.NONE
                Log.i("PureVideoEnv", "closeAllCinemaStages verified SpaceState.SHARED_SPACE (attempt=${attempt + 1})")
                return@withContext
            }
            if (attempt == 2 || attempt == 5) {
                invokeClose()
            }
        }
        CinemaEnvironmentState.activeStageKind = ActiveStageKind.NONE
        val finalState = runCatching { context.getSelfSpaceState() }.getOrNull()
        Log.i("PureVideoEnv", "closeAllCinemaStages finished -> spaceState=$finalState")
    }

/**
 * App-scoped orchestrator mounted in CinemaWindowRoot (dual-window mode) or HomePage (single-window
 * fallback), guaranteeing a single Stage lifecycle that always returns cleanly to `SpaceState.SHARED_SPACE`.
 */
@Composable
fun CinemaEnvironmentStageController() {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val destroyScope = rememberCoroutineScope()

    suspend fun closeAllCinemaStagesAndVerifySharedSpace() =
        closeCinemaStageAndVerifySharedSpace(context, navigator)

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) {
                CinemaEnvironmentState.publishTarget(CinemaEnvTarget.Off)
                CinemaEnvironmentState.clear()
                destroyScope.launch { closeAllCinemaStagesAndVerifySharedSpace() }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    suspend fun ensureSingleCinemaStageOpen(limbMode: UpperLimbRenderMode): Boolean =
        withContext(NonCancellable) {
            if (CinemaEnvironmentState.activeStageKind != ActiveStageKind.NONE) {
                return@withContext true
            }
            val direct =
                runCatching {
                        navigator.openStage(
                            id = CINEMA_DIM_STAGE_ID,
                            style = StageStyle.Mixed,
                            upperLimbRenderMode = limbMode,
                        )
                    }
                    .getOrNull()
            if (direct is OpenStageResult.Allowed) {
                CinemaEnvironmentState.activeStageKind = ActiveStageKind.MIXED
                Log.i("PureVideoEnv", "openStage($CINEMA_DIM_STAGE_ID, Mixed, $limbMode) -> Allowed")
                return@withContext true
            }
            Log.i("PureVideoEnv", "openStage($CINEMA_DIM_STAGE_ID) direct -> $direct; cleaning stale stage and retrying")
            closeAllCinemaStagesAndVerifySharedSpace()
            val retry =
                runCatching {
                        navigator.openStage(
                            id = CINEMA_DIM_STAGE_ID,
                            style = StageStyle.Mixed,
                            upperLimbRenderMode = limbMode,
                        )
                    }
                    .getOrNull()
            val ok = retry is OpenStageResult.Allowed
            if (ok) {
                CinemaEnvironmentState.activeStageKind = ActiveStageKind.MIXED
            }
            Log.i("PureVideoEnv", "openStage($CINEMA_DIM_STAGE_ID, Mixed, $limbMode) retry -> $retry")
            ok
        }

    suspend fun waitForMixedDomeMount(prevEpoch: Int) {
        val deadline = SystemClock.uptimeMillis() + 240L
        while (CinemaEnvironmentState.domeReadyEpoch == prevEpoch && SystemClock.uptimeMillis() < deadline) {
            delay(16L)
        }
        delay(24L)
    }

    suspend fun animateCurtain(
        fromDim: Float,
        toDim: Float,
        fromBlackBlend: Float,
        toBlackBlend: Float,
        tint: Boolean,
        durationMs: Long,
        perceptualBlackFade: Boolean = false,
    ) {
        if (durationMs <= 16L) {
            CinemaEnvironmentState.updateDome(
                active = toDim > 0.001f || toBlackBlend > 0.001f,
                dim = toDim,
                pureBlackBlend = toBlackBlend,
                tint = tint,
            )
            return
        }
        val startMs = SystemClock.uptimeMillis()
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startMs
            val linear = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            val eased = cinemaCurtainEase(linear)
            val curDim =
                if (perceptualBlackFade) {
                    val linearDim = fromDim + (toDim - fromDim) * eased
                    cinemaPerceptualDomeAlpha(linearDim)
                } else {
                    fromDim + (toDim - fromDim) * eased
                }
            val curBlend = fromBlackBlend + (toBlackBlend - fromBlackBlend) * eased
            CinemaEnvironmentState.updateDome(
                active = true,
                dim = curDim,
                pureBlackBlend = curBlend,
                tint = tint,
            )
            if (linear >= 1f) break
            delay(16L)
        }
    }

    suspend fun animateDirectionalSweep(
        fromSweep: Float,
        toSweep: Float,
        fromBaseDim: Float,
        toBaseDim: Float,
        baseTint: Boolean,
        durationMs: Long,
        label: String,
    ) {
        val startSweep = fromSweep.coerceIn(0f, 1f)
        val endSweep = toSweep.coerceIn(0f, 1f)
        val startBase = fromBaseDim.coerceIn(0f, 0.92f)
        val endBase = toBaseDim.coerceIn(0f, 0.92f)
        Log.i(
            "PureVideoEnv",
            "directionalSweep start [$label] sweep=%.3f->%.3f baseDim=%.2f->%.2f tint=$baseTint dur=${durationMs}ms"
                .format(startSweep, endSweep, startBase, endBase),
        )
        if (durationMs <= 16L) {
            CinemaEnvironmentState.updateDirectionalSweep(endSweep, endBase, baseTint)
            return
        }
        val startMs = SystemClock.uptimeMillis()
        var loggedMid = false
        while (true) {
            val elapsed = SystemClock.uptimeMillis() - startMs
            val linear = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            // Blend smooth S-curve with steady momentum so sweep flows effortlessly front->back & back->front
            val eased = 0.30f * linear + 0.70f * cinemaCurtainEase(linear)
            val curSweep = (startSweep + (endSweep - startSweep) * eased).coerceIn(0f, 1f)
            val curBase = (startBase + (endBase - startBase) * eased).coerceIn(0f, 0.92f)
            CinemaEnvironmentState.updateDirectionalSweep(
                sweepProgress = curSweep,
                baseDim = curBase,
                baseTint = baseTint,
            )
            if (!loggedMid && linear >= 0.45f) {
                loggedMid = true
                Log.i(
                    "PureVideoEnv",
                    "directionalSweep mid [$label] sweep=%.3f baseDim=%.2f elapsed=${elapsed}ms"
                        .format(curSweep, curBase),
                )
            }
            if (linear >= 1f) break
            delay(16L)
        }
        Log.i(
            "PureVideoEnv",
            "directionalSweep end [$label] sweep=%.3f opaqueSeal=%s"
                .format(endSweep, endSweep >= 0.999f),
        )
    }

    val target = CinemaEnvironmentState.target
    val targetMode = target.mode

    LaunchedEffect(targetMode, target.dim, target.tint) {
        val desiredDim =
            when (targetMode) {
                CinemaEnvMode.PASSTHROUGH -> 0f
                CinemaEnvMode.DIMMED -> target.dim.coerceIn(0.02f, 0.90f)
                CinemaEnvMode.PURE_BLACK -> 1f
            }
        val currentStage = CinemaEnvironmentState.activeStageKind
        val currentMode =
            when (currentStage) {
                ActiveStageKind.FULL -> CinemaEnvMode.PURE_BLACK
                ActiveStageKind.MIXED -> CinemaEnvMode.DIMMED
                ActiveStageKind.NONE -> CinemaEnvMode.PASSTHROUGH
            }

        // Fast path: live slider drag or tint toggle while already settled in Mixed Dimmed mode
        if (
            currentStage == ActiveStageKind.MIXED &&
                targetMode == CinemaEnvMode.DIMMED &&
                !CinemaEnvironmentState.transitioning &&
                CinemaEnvironmentState.sweepProgress <= 0.001f
        ) {
            CinemaEnvironmentState.updateDome(
                active = true,
                dim = desiredDim,
                pureBlackBlend = 0f,
                tint = target.tint,
                sweepProgress = 0f,
                sweepBaseDim = desiredDim,
                sweepBaseTint = target.tint,
            )
            return@LaunchedEffect
        }

        // Already settled in target mode with nothing to transition
        if (
            (currentStage == ActiveStageKind.NONE && targetMode == CinemaEnvMode.PASSTHROUGH) ||
                (currentStage == ActiveStageKind.FULL && targetMode == CinemaEnvMode.PURE_BLACK && CinemaEnvironmentState.sweepProgress >= 0.999f)
        ) {
            CinemaEnvironmentState.transitioning = false
            return@LaunchedEffect
        }

        CinemaEnvironmentState.transitioning = true
        try {
            when (targetMode) {
                CinemaEnvMode.PURE_BLACK -> {
                    val startSweep =
                        if (currentStage != ActiveStageKind.NONE) CinemaEnvironmentState.sweepProgress else 0f
                    val startBaseDim =
                        when {
                            currentStage == ActiveStageKind.NONE -> 0f
                            startSweep > 0.001f -> CinemaEnvironmentState.sweepBaseDim
                            else -> CinemaEnvironmentState.dim.coerceIn(0f, 0.90f)
                        }
                    val effectiveFromMode =
                        if (startBaseDim > 0.01f) CinemaEnvMode.DIMMED else CinemaEnvMode.PASSTHROUGH
                    val limbMode =
                        if (CinemaEnvironmentState.hideHands) UpperLimbRenderMode.Hidden
                        else UpperLimbRenderMode.Visible
                    val opened =
                        if (currentStage == ActiveStageKind.NONE) {
                            val prevEpoch = CinemaEnvironmentState.domeReadyEpoch
                            CinemaEnvironmentState.updateDome(
                                active = true,
                                dim = 0f,
                                pureBlackBlend = 0f,
                                tint = false,
                                sweepProgress = 0f,
                                sweepBaseDim = 0f,
                                sweepBaseTint = false,
                            )
                            val ok = ensureSingleCinemaStageOpen(limbMode)
                            if (ok) waitForMixedDomeMount(prevEpoch)
                            ok
                        } else {
                            true
                        }
                    if (opened) {
                        val dur =
                            computeCurtainTransitionDurationMs(
                                fromMode = effectiveFromMode,
                                toMode = CinemaEnvMode.PURE_BLACK,
                                currentDim = startBaseDim,
                                targetDim = 1f,
                                currentSweep = startSweep,
                                targetSweep = 1f,
                            )
                        animateDirectionalSweep(
                            fromSweep = startSweep,
                            toSweep = 1f,
                            fromBaseDim = startBaseDim,
                            toBaseDim = startBaseDim,
                            baseTint = startBaseDim > 0.01f && target.tint,
                            durationMs = dur,
                            label = "${effectiveFromMode}->PURE_BLACK",
                        )
                        // Single-stage seal: outer 12.2m opaque #000000 sphere latches ON with ZERO flash!
                        CinemaEnvironmentState.updateDome(
                            active = true,
                            dim = 1f,
                            pureBlackBlend = 1f,
                            tint = false,
                            sweepProgress = 1f,
                            sweepBaseDim = 0f,
                            sweepBaseTint = false,
                        )
                        CinemaEnvironmentState.activeStageKind = ActiveStageKind.FULL
                        Log.i("PureVideoEnv", "PureBlack settled: opaqueEntity=true stageKind=FULL")
                    }
                }

                CinemaEnvMode.DIMMED -> {
                    val startSweep =
                        if (currentStage != ActiveStageKind.NONE) CinemaEnvironmentState.sweepProgress else 0f
                    val fromPureBlack = currentStage == ActiveStageKind.FULL || startSweep > 0.001f
                    val startDim = if (currentStage != ActiveStageKind.NONE) CinemaEnvironmentState.dim else 0f
                    val opened =
                        if (currentStage == ActiveStageKind.NONE) {
                            val prevEpoch = CinemaEnvironmentState.domeReadyEpoch
                            CinemaEnvironmentState.updateDome(
                                active = true,
                                dim = 0f,
                                pureBlackBlend = 0f,
                                tint = target.tint,
                                sweepProgress = 0f,
                                sweepBaseDim = 0f,
                                sweepBaseTint = target.tint,
                            )
                            val ok = ensureSingleCinemaStageOpen(UpperLimbRenderMode.Visible)
                            if (ok) waitForMixedDomeMount(prevEpoch)
                            ok
                        } else {
                            true
                        }
                    if (opened) {
                        if (fromPureBlack) {
                            val startBase =
                                if (currentStage == ActiveStageKind.FULL && startSweep >= 0.999f) desiredDim
                                else CinemaEnvironmentState.sweepBaseDim
                            CinemaEnvironmentState.activeStageKind = ActiveStageKind.MIXED
                            val dur =
                                computeCurtainTransitionDurationMs(
                                    fromMode = CinemaEnvMode.PURE_BLACK,
                                    toMode = CinemaEnvMode.DIMMED,
                                    currentDim = 1f,
                                    targetDim = desiredDim,
                                    currentSweep = startSweep,
                                    targetSweep = 0f,
                                )
                            animateDirectionalSweep(
                                fromSweep = startSweep,
                                toSweep = 0f,
                                fromBaseDim = startBase,
                                toBaseDim = desiredDim,
                                baseTint = target.tint,
                                durationMs = dur,
                                label = "PURE_BLACK->DIMMED",
                            )
                        } else {
                            val dur =
                                computeCurtainTransitionDurationMs(
                                    fromMode = currentMode,
                                    toMode = CinemaEnvMode.DIMMED,
                                    currentDim = startDim,
                                    targetDim = desiredDim,
                                )
                            animateCurtain(
                                fromDim = startDim,
                                toDim = desiredDim,
                                fromBlackBlend = 0f,
                                toBlackBlend = 0f,
                                tint = target.tint,
                                durationMs = dur,
                                perceptualBlackFade = false,
                            )
                        }
                        CinemaEnvironmentState.updateDome(
                            active = true,
                            dim = desiredDim,
                            pureBlackBlend = 0f,
                            tint = target.tint,
                            sweepProgress = 0f,
                            sweepBaseDim = desiredDim,
                            sweepBaseTint = target.tint,
                        )
                        CinemaEnvironmentState.activeStageKind = ActiveStageKind.MIXED
                    }
                }

                CinemaEnvMode.PASSTHROUGH -> {
                    val startSweep =
                        if (currentStage != ActiveStageKind.NONE) CinemaEnvironmentState.sweepProgress else 0f
                    val startDim = CinemaEnvironmentState.dim
                    val startBlend = CinemaEnvironmentState.pureBlackBlend
                    val fromPureBlack = currentStage == ActiveStageKind.FULL || startSweep > 0.001f || startBlend > 0.5f
                    if (fromPureBlack) {
                        val startBase =
                            if (currentStage == ActiveStageKind.FULL && startSweep >= 0.999f) 0f
                            else CinemaEnvironmentState.sweepBaseDim
                        CinemaEnvironmentState.activeStageKind = ActiveStageKind.MIXED
                        val dur =
                            computeCurtainTransitionDurationMs(
                                fromMode = CinemaEnvMode.PURE_BLACK,
                                toMode = CinemaEnvMode.PASSTHROUGH,
                                currentDim = startDim,
                                targetDim = 0f,
                                currentSweep = startSweep.coerceAtLeast(0.05f),
                                targetSweep = 0f,
                            )
                        animateDirectionalSweep(
                            fromSweep = startSweep,
                            toSweep = 0f,
                            fromBaseDim = startBase,
                            toBaseDim = 0f,
                            baseTint = false,
                            durationMs = dur,
                            label = "PURE_BLACK->PASSTHROUGH",
                        )
                    } else if (startDim > 0.005f) {
                        val dur =
                            computeCurtainTransitionDurationMs(
                                fromMode = currentMode,
                                toMode = CinemaEnvMode.PASSTHROUGH,
                                currentDim = startDim,
                                targetDim = 0f,
                            )
                        animateCurtain(
                            fromDim = startDim,
                            toDim = 0f,
                            fromBlackBlend = 0f,
                            toBlackBlend = 0f,
                            tint = target.tint,
                            durationMs = dur,
                            perceptualBlackFade = false,
                        )
                    }
                    CinemaSceneHost.awaitExitComplete(timeoutMs = 950L)
                    CinemaEnvironmentState.clear()
                    closeAllCinemaStagesAndVerifySharedSpace()
                }
            }
        } finally {
            CinemaEnvironmentState.transitioning = false
        }
    }
}

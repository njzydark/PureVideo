package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pure-JVM evaluation of the exact C2 quintic smootherstep + rounded-rectangle SDF edge feathering
 * alpha used by Eyes.kt GLSL shaders (returns video visibility alpha in [0, 1]: 1 = interior,
 * 0 = outer edge).
 */
fun evaluateRoundedFeatherAlpha(
    u: Float,
    v: Float,
    featherNorm: Float,
    cornerNorm: Float,
    aspect: Float,
): Float {
    if (featherNorm <= 0.0005f) return 1f
    val asp = max(aspect, 0.5f)
    val halfW = 0.5f * asp
    val halfH = 0.5f
    val posX = (u - 0.5f) * asp
    val posY = v - 0.5f
    val r = featheredCornerNorm(cornerNorm, featherNorm)
    val qx = abs(posX) - (halfW - r)
    val qy = abs(posY) - (halfH - r)
    val outLen = hypot(max(qx, 0f).toDouble(), max(qy, 0f).toDouble()).toFloat()
    val inDist = min(max(qx, qy), 0f)
    val sdf = outLen + inDist - r
    val d = (-sdf / max(featherNorm, 1e-4f)).coerceIn(0f, 1f)
    val s = d * d * d * (d * (d * 6f - 15f) + 10f)
    return s.pow(0.78f).coerceIn(0f, 1f)
}

/**
 * High-pass blue-noise-spectrum Interleaved Gradient Noise (Jimenez 2014) triangular-PDF dither
 * in [-0.5, +0.5] LSB for banding-free 8-bit dark vignette alpha transitions.
 */
fun blueNoiseTriangularDither(x: Int, y: Int): Float {
    fun ign(px: Float, py: Float): Float {
        val v = 52.9829189f * (((px * 0.06711056f + py * 0.00583715f) % 1f + 1f) % 1f)
        return ((v - floor(v.toDouble()).toFloat()) % 1f + 1f) % 1f
    }
    val n1 = ign(x.toFloat(), y.toFloat())
    val n2 = ign(y.toFloat() + 13.7f, x.toFloat() + 7.3f)
    return (n1 - n2) * 0.5f
}

/**
 * Pure-JVM generator for the Pure Black Cinema zero-copy vignette overlay ARGB_8888 pixel buffer:
 * - RGB is strictly #000000 everywhere (identical in straight & premultiplied alpha).
 * - Center interior pixels (videoAlpha >= 1) have exact alpha = 0 (100% transparent, zero HDR touch).
 * - Outer perimeter pixels (videoAlpha <= 0) have exact alpha = 255 (100% opaque #000000).
 * - Transition pixels use C2 quintic smootherstep + rounded SDF + blue-noise triangular dithering
 *   to eliminate 8-bit dark-gradient banding completely.
 */
fun generateVignetteOverlayPixels(
    width: Int,
    height: Int,
    featherNorm: Float,
    cornerNorm: Float,
    aspect: Float,
): IntArray {
    val w = width.coerceAtLeast(8)
    val h = height.coerceAtLeast(8)
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val v = (y + 0.5f) / h.toFloat()
        val row = y * w
        for (x in 0 until w) {
            val u = (x + 0.5f) / w.toFloat()
            val videoAlpha = evaluateRoundedFeatherAlpha(u, v, featherNorm, cornerNorm, aspect)
            val maskAlpha = (1f - videoAlpha).coerceIn(0f, 1f)
            val aInt =
                when {
                    maskAlpha <= 0.0005f -> 0
                    maskAlpha >= 0.9995f -> 255
                    else -> {
                        val dither = blueNoiseTriangularDither(x, y)
                        (maskAlpha * 255f + 0.5f + dither).toInt().coerceIn(0, 255)
                    }
                }
            pixels[row + x] = aInt shl 24 // RGB = 0x000000, Alpha = aInt
        }
    }
    return pixels
}

/** Creates an ARGB_8888 Bitmap carrying the dithered pure-black vignette overlay mask. */
fun createVignetteOverlayBitmap(
    featherNorm: Float,
    cornerNorm: Float,
    aspect: Float,
    width: Int = 512,
    height: Int = 288,
): Bitmap {
    val safeAspect = aspect.coerceIn(0.5f, 3.5f)
    val h = height.coerceIn(128, 512)
    val w = (h * safeAspect).toInt().coerceIn(128, 768)
    val pixels = generateVignetteOverlayPixels(w, h, featherNorm, cornerNorm, safeAspect)
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
}

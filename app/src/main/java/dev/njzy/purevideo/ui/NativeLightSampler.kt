package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import android.view.PixelCopy
import android.view.Surface
import androidx.compose.ui.unit.IntSize
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * First-class PureVideo host capability (`native_light_sampler`):
 * Reads lightweight `96×56` SDR thumbnails directly from a zero-copy MediaCodec output [Surface]
 * via `PixelCopy` so BOTH Stage-owning scenes (e.g. `builtin.grand_cinema` dynamic floor/ceiling
 * bounce) AND normal 2D passthrough outer glow (`PhotonGlow`) sample live video lighting without
 * breaking 10-bit P010 HDR passthrough or rebuilding the video Surface.
 *
 * Packed 3D SBS (`stereoLayout == 1`) and OU (`stereoLayout == 2`) read strictly one eye
 * (`48×56` or `96×28`) so left/right or top/bottom views never bleed into reflected lighting.
 */
private val nativeLightCopyExecutor = Executor { it.run() }

private suspend fun copyLightFrame(surface: Surface, bitmap: Bitmap): Int =
    suspendCancellableCoroutine { continuation ->
        val request = PixelCopy.Request.Builder.ofSurface(surface).setDestinationBitmap(bitmap).build()
        PixelCopy.request(request, nativeLightCopyExecutor) { result -> continuation.resume(result.status) }
    }

/** Converts top-down Android `ARGB_8888` pixel buffer into bottom-up OpenGL RGBA8 bytes. */
internal fun lightFrameRgba(pixels: IntArray, width: Int, height: Int, dest: ByteArray) {
    var i = 0
    for (y in height - 1 downTo 0) {
        for (x in 0 until width) {
            val argb = pixels[y * width + x]
            dest[i++] = (argb ushr 16).toByte()
            dest[i++] = (argb ushr 8).toByte()
            dest[i++] = argb.toByte()
            dest[i++] = (argb ushr 24).toByte()
        }
    }
}

/**
 * Matches `Eyes` stereo layout codes (`0 = MONO`, `1 = SBS`, `2 = OU`).
 * Reads only the left (`SBS`) or top (`OU`) view of the `96×56` thumbnail so stereo halves
 * never duplicate across ambient glow or theater bounce strips.
 */
internal fun lightSampleSize(stereoLayout: Int): IntSize =
    IntSize(
        AmbientField.GRID_W * (if (stereoLayout == 1) 2 else 4),
        AmbientField.GRID_H * (if (stereoLayout == 2) 2 else 4),
    )

internal const val NATIVE_LIGHT_DEFAULT_INTERVAL_MS = 125L
internal const val NATIVE_LIGHT_THEATER_INTERVAL_MS = 33L

/**
 * Selects single-flight `PixelCopy` cadence:
 * - Stage-owning theater with dynamic lighting: `33 ms` (~30 Hz) to track fast white credits/edges with zero lag.
 * - Passthrough window glow (`PhotonGlow`): `125 ms` (~8 Hz) for low power.
 */
internal fun resolveNativeLightSampleIntervalMs(
    sceneOwnsScreenGeometry: Boolean,
    sceneDynamicLightingActive: Boolean,
): Long =
    if (sceneOwnsScreenGeometry && sceneDynamicLightingActive) NATIVE_LIGHT_THEATER_INTERVAL_MS
    else NATIVE_LIGHT_DEFAULT_INTERVAL_MS

internal suspend fun sampleNativeLight(
    surface: Surface,
    stereoLayout: Int,
    left: Float,
    top: Float,
    right: Float,
    bottom: Float,
    sampleIntervalMs: Long = NATIVE_LIGHT_DEFAULT_INTERVAL_MS,
    publish: (AmbientField) -> Unit,
) {
    val full = lightSampleSize(0)
    val (width, height) = lightSampleSize(stereoLayout)
    val bitmap = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    val rgba = ByteArray(pixels.size * 4)
    val successDelayMs = sampleIntervalMs.coerceAtLeast(16L)
    // One PixelCopy in flight at a time. Cancellation may precede its callback, so never recycle a pending bitmap.
    var errors = 0
    while (currentCoroutineContext().isActive && surface.isValid) {
        val result =
            try {
                copyLightFrame(surface, bitmap)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: RuntimeException) {
                return
            }
        if (result == PixelCopy.SUCCESS) {
            errors = 0
            val field =
                withContext(Dispatchers.Default) {
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    lightFrameRgba(pixels, width, height, rgba)
                    extractAmbientFieldFromRgba(rgba, width, height, left, top, right, bottom)
                }
            publish(field)
        } else if (result != PixelCopy.ERROR_SOURCE_NO_DATA && ++errors >= 3) {
            return
        }
        delay(if (result == PixelCopy.SUCCESS) successDelayMs else 250L)
    }
}

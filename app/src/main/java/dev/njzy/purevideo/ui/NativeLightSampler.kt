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

// Only the light sampler sees this SDR thumbnail. MediaCodec still owns the original HDR output.
private val copyExecutor = Executor { it.run() }

private suspend fun copyLightFrame(surface: Surface, bitmap: Bitmap): Int =
    suspendCancellableCoroutine { continuation ->
        val request = PixelCopy.Request.Builder.ofSurface(surface).setDestinationBitmap(bitmap).build()
        PixelCopy.request(request, copyExecutor) { result -> continuation.resume(result.status) }
    }

// Bitmap.getPixels uses ARGB, top row first. Reuse the bottom-up sampler used by Eyes.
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

// Match Eyes' layout codes. Read only the left or top image of the packed thumbnail
// so two views never appear side by side in the reflected light.
internal fun lightSampleSize(stereoLayout: Int) = IntSize(
    AmbientField.GRID_W * (if (stereoLayout == 1) 2 else 4),
    AmbientField.GRID_H * (if (stereoLayout == 2) 2 else 4),
)

internal suspend fun sampleNativeLight(
    surface: Surface, stereoLayout: Int, left: Float, top: Float, right: Float, bottom: Float,
    publish: (AmbientField) -> Unit,
) {
    val full = lightSampleSize(0)
    val (width, height) = lightSampleSize(stereoLayout)
    val bitmap = Bitmap.createBitmap(full.width, full.height, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(width * height)
    val rgba = ByteArray(pixels.size * 4)
    // One copy in flight. Cancellation may precede its callback, so never recycle a pending bitmap.
    var errors = 0
    while (currentCoroutineContext().isActive && surface.isValid) {
        val result = try {
            copyLightFrame(surface, bitmap)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: RuntimeException) {
            return
        }
        if (result == PixelCopy.SUCCESS) {
            errors = 0
            val field = withContext(Dispatchers.Default) {
                bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                lightFrameRgba(pixels, width, height, rgba)
                extractAmbientFieldFromRgba(rgba, width, height, left, top, right, bottom)
            }
            publish(field)
        } else if (result != PixelCopy.ERROR_SOURCE_NO_DATA && ++errors >= 3) {
            return
        }
        delay(if (result == PixelCopy.SUCCESS) 125L else 250L)
    }
}

package dev.njzy.purevideo.ui

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeLightSamplerTest {
    private val width = AmbientField.GRID_W * 4
    private val height = AmbientField.GRID_H * 4

    @Test
    fun packedStereoReadsOneViewOfTheSameThumbnail() {
        assertEquals(IntSize(width, height), lightSampleSize(0))
        assertEquals(IntSize(width / 2, height), lightSampleSize(1))
        assertEquals(IntSize(width, height / 2), lightSampleSize(2))
    }

    private fun sample(pixels: IntArray, crop: Float = 0f): AmbientField {
        val bytes = ByteArray(pixels.size * 4)
        lightFrameRgba(pixels, width, height, bytes)
        return extractAmbientFieldFromRgba(bytes, width, height, crop, crop, crop, crop)
    }

    @Test
    fun bitmapTopMapsToTopRowsAndBottomMapsToBottomRows() {
        val pixels =
            IntArray(width * height) {
                if (it < width * height / 2) 0xffff0000.toInt() else 0xff0000ff.toInt()
            }
        val field = sample(pixels)
        // Top row (gy = 0) should be pure red; bottom row (gy = GRID_H - 1) should be pure blue
        assertTrue(field.rgb[0] > 0.9f && field.rgb[2] < 0.05f)
        val lastCell = (AmbientField.GRID_W * AmbientField.GRID_H - 1) * 3
        assertTrue(field.rgb[lastCell + 2] > 0.9f && field.rgb[lastCell] < 0.05f)
    }

    @Test
    fun cropExcludesBarsAndRetainsHorizontalOrder() {
        val pixels =
            IntArray(width * height) {
                val x = it % width
                val y = it / width
                when {
                    x !in width / 4 until width * 3 / 4 || y !in height / 4 until height * 3 / 4 -> -1
                    x < width / 2 -> 0xff00ff00.toInt()
                    else -> 0xff0000ff.toInt()
                }
            }
        val field = sample(pixels, 0.25f)
        assertEquals(0f, field.average.r, 0f)
        assertEquals(1f, field.rgb[1], 0.001f)
        assertEquals(1f, field.rgb.last(), 0.001f)
    }

    @Test
    fun opaqueBlackProducesNoSpill() {
        val field = sample(IntArray(width * height) { 0xff000000.toInt() })
        assertTrue(field.isEffectivelyBlack())
    }

    @Test
    fun resolveNativeLightSampleIntervalMs_boostsTo30HzOnlyForDynamicStageTheater() {
        assertEquals(
            NATIVE_LIGHT_THEATER_INTERVAL_MS,
            resolveNativeLightSampleIntervalMs(sceneOwnsScreenGeometry = true, sceneDynamicLightingActive = true),
        )
        assertEquals(33L, NATIVE_LIGHT_THEATER_INTERVAL_MS)
        assertEquals(
            NATIVE_LIGHT_DEFAULT_INTERVAL_MS,
            resolveNativeLightSampleIntervalMs(sceneOwnsScreenGeometry = false, sceneDynamicLightingActive = true),
        )
        assertEquals(
            NATIVE_LIGHT_DEFAULT_INTERVAL_MS,
            resolveNativeLightSampleIntervalMs(sceneOwnsScreenGeometry = true, sceneDynamicLightingActive = false),
        )
        assertEquals(
            NATIVE_LIGHT_DEFAULT_INTERVAL_MS,
            resolveNativeLightSampleIntervalMs(sceneOwnsScreenGeometry = false, sceneDynamicLightingActive = false),
        )
        assertEquals(125L, NATIVE_LIGHT_DEFAULT_INTERVAL_MS)
    }
}

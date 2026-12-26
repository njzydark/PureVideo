package dev.njzy.purevideo.ui

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LightingSurfaceSizeTest {
    @Test
    fun keepDefaultSurfaceUntilTheVideoExceedsFullHd() {
        assertNull(lightingSurfaceSize(0, 0))
        assertNull(lightingSurfaceSize(3840, -1))
        assertNull(lightingSurfaceSize(1280, 720))
        assertNull(lightingSurfaceSize(1920, 1080))
    }

    @Test
    fun preserveActualDimensionsIncludingScopeFilms() {
        assertEquals(IntSize(2560, 1440), lightingSurfaceSize(2560, 1440))
        assertEquals(IntSize(3840, 2160), lightingSurfaceSize(3840, 2160))
        assertEquals(IntSize(3840, 1608), lightingSurfaceSize(3840, 1608))
        assertEquals(IntSize(4096, 2160), lightingSurfaceSize(4096, 2160))
    }

    @Test
    fun boundLargeBuffersWithoutChangingAspectOrOrientation() {
        assertEquals(IntSize(3840, 2160), lightingSurfaceSize(7680, 4320))
        assertEquals(IntSize(2160, 3840), lightingSurfaceSize(4320, 7680))
        assertEquals(IntSize(4096, 2048), lightingSurfaceSize(8192, 4096))
    }
}

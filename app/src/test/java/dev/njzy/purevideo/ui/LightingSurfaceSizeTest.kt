package dev.njzy.purevideo.ui

import dev.njzy.purevideo.player.VideoSurfaceSize
import dev.njzy.purevideo.player.resolveEyesSurfaceSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LightingSurfaceSizeTest {
    @Test
    fun keepDefaultSurfaceUntilTheVideoExceedsFullHd() {
        assertNull(resolveEyesSurfaceSize(0, 0))
        assertNull(resolveEyesSurfaceSize(3840, -1))
        assertNull(resolveEyesSurfaceSize(1280, 720))
        assertNull(resolveEyesSurfaceSize(1920, 1080))
    }

    @Test
    fun preserveActualDimensionsIncludingScopeFilms() {
        assertEquals(VideoSurfaceSize(2560, 1440), resolveEyesSurfaceSize(2560, 1440))
        assertEquals(VideoSurfaceSize(3840, 2160), resolveEyesSurfaceSize(3840, 2160))
        assertEquals(VideoSurfaceSize(3840, 1608), resolveEyesSurfaceSize(3840, 1608))
        assertEquals(VideoSurfaceSize(4096, 2160), resolveEyesSurfaceSize(4096, 2160))
    }

    @Test
    fun boundLargeBuffersWithoutChangingAspectOrOrientation() {
        assertEquals(VideoSurfaceSize(3840, 2160), resolveEyesSurfaceSize(7680, 4320))
        assertEquals(VideoSurfaceSize(2160, 3840), resolveEyesSurfaceSize(4320, 7680))
        assertEquals(VideoSurfaceSize(4096, 2048), resolveEyesSurfaceSize(8192, 4096))
    }
}

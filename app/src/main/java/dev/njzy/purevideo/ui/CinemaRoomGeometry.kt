package dev.njzy.purevideo.ui

import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.resolveDanmakuTiltDeg
import dev.njzy.purevideo.core.model.resolveDanmakuZOffsetDp
import kotlin.math.atan2

// A single horizontal reference for this visit. The tracked eye height never tilts the floor.
internal data class CinemaOrigin(val x: Float = 0f, val z: Float = 0f, val yaw: Float = 0f)

internal fun cinemaOrigin(x: Float, z: Float, forwardX: Float, forwardZ: Float): CinemaOrigin? {
    if (!x.isFinite() || !z.isFinite() || !forwardX.isFinite() || !forwardZ.isFinite()) return null
    if (forwardX * forwardX + forwardZ * forwardZ < 0.01f) return null
    return CinemaOrigin(x, z, atan2(-forwardX, -forwardZ))
}

internal const val CINEMA_FRAME_WIDTH = 14f
internal const val CINEMA_FRAME_HEIGHT = CINEMA_FRAME_WIDTH / 2.39f
internal const val CINEMA_CLEARANCE = 0.6f
internal const val CINEMA_DOME_RADIUS = 20f

internal enum class CinemaSeat(val distance: Float) {
    FRONT(7f),
    MIDDLE(10f),
    BACK(13f),
}

// Keep tracked head poses untouched. Lower the entire room to raise the viewer.
internal enum class CinemaLevel(val floorY: Float) {
    FLOOR(0f),
    BALCONY(-2f),
}

internal data class CinemaRoomGeometry(
    val screenWidth: Float,
    val screenHeight: Float,
    val screenY: Float,
    val screenZ: Float,
    val floorY: Float,
    val ceilingY: Float,
    val halfRoomWidth: Float,
    val frontZ: Float,
    val backZ: Float,
)

/** Stage meters. The image fits the fixed frame, and changing seats translates the entire room. */
internal fun cinemaRoom(seat: CinemaSeat, aspect: Float, level: CinemaLevel = CinemaLevel.FLOOR): CinemaRoomGeometry {
    val ratio = if (aspect.isFinite() && aspect > 0f) aspect else 16f / 9f
    val screenZ = -seat.distance
    return CinemaRoomGeometry(
        screenWidth = minOf(CINEMA_FRAME_WIDTH, CINEMA_FRAME_HEIGHT * ratio),
        screenHeight = minOf(CINEMA_FRAME_HEIGHT, CINEMA_FRAME_WIDTH / ratio),
        screenY = CINEMA_CLEARANCE + CINEMA_FRAME_HEIGHT * 0.5f + level.floorY,
        screenZ = screenZ,
        floorY = level.floorY,
        ceilingY = CINEMA_FRAME_HEIGHT + 2f * CINEMA_CLEARANCE + level.floorY,
        halfRoomWidth = 11f,
        frontZ = screenZ - 0.1f,
        backZ = screenZ + CinemaSeat.BACK.distance + 3f,
    )
}

/** Bottom edge in the room pivot's coordinates (metres above the floor and ahead of the screen). */
internal data class CinemaDanmakuStrip(val heightDp: Float, val y: Float, val z: Float, val tiltDegrees: Float)

internal fun CinemaRoomGeometry.danmakuStrip(videoHeightDp: Float, p: Prefs): CinemaDanmakuStrip {
    val metersPerDp = screenHeight / videoHeightDp
    // Full-height films have just 60 cm above the image. Limit the number of visible
    // lanes to the available space instead of clipping text against the ceiling.
    val gap = 0.05f
    val bottom = screenY + screenHeight * 0.5f + gap
    val availableDp = (ceilingY - bottom - gap) / metersPerDp
    return CinemaDanmakuStrip(
        heightDp = minOf(computeAboveScreenDanmakuHeightDp(videoHeightDp, p.area), availableDp),
        y = bottom - floorY,
        z = 0.02f + resolveDanmakuZOffsetDp(p.dmDepth) * metersPerDp,
        tiltDegrees = resolveDanmakuTiltDeg(p.dmTilt),
    )
}

// Smooth start and stop without overshooting the selected seat.
internal fun seatProgress(elapsedMs: Long, durationMs: Long): Float {
    val t = (elapsedMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

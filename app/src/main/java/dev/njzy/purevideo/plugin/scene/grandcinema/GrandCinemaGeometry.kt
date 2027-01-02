package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.StageScreenPlacement

internal const val CINEMA_FRAME_WIDTH = 14f
internal const val CINEMA_FRAME_HEIGHT = CINEMA_FRAME_WIDTH / 2.39f
internal const val CINEMA_CLEARANCE = 0.6f
internal const val CINEMA_DOME_RADIUS = 20f
/** Minimalist architectural box half-width framing the 14 m screen with crisp perspective creases. */
internal const val CINEMA_BOX_HALF_WIDTH = 8.2f

internal enum class GrandCinemaSeat(
    val paramValue: String,
    val label: String,
    val distance: Float,
) {
    FRONT("front", "前排", 7f),
    MIDDLE("middle", "中排", 10f),
    BACK("back", "后排", 13f);

    companion object {
        fun fromParam(raw: String?): GrandCinemaSeat =
            entries.firstOrNull { it.paramValue.equals(raw?.trim(), ignoreCase = true) } ?: MIDDLE
    }
}

// Keep tracked head poses untouched. Lower the entire hall to elevate the viewer onto the balcony.
internal enum class GrandCinemaLevel(
    val paramValue: String,
    val label: String,
    val floorY: Float,
) {
    FLOOR("floor", "池座", 0f),
    BALCONY("balcony", "楼座", -2f);

    companion object {
        fun fromParam(raw: String?): GrandCinemaLevel =
            entries.firstOrNull { it.paramValue.equals(raw?.trim(), ignoreCase = true) } ?: FLOOR
    }
}

internal data class GrandCinemaRoomGeometry(
    val screenWidth: Float,
    val screenHeight: Float,
    val screenY: Float,
    val screenZ: Float,
    val floorY: Float,
    val ceilingY: Float,
    val halfRoomWidth: Float,
    val frontZ: Float,
    val backZ: Float,
    val boxHalfWidth: Float = CINEMA_BOX_HALF_WIDTH,
) {
    fun toStagePlacement(): StageScreenPlacement =
        StageScreenPlacement(
            screenWidth = screenWidth,
            screenHeight = screenHeight,
            screenY = screenY,
            screenZ = screenZ,
            floorY = floorY,
            ceilingY = ceilingY,
            domeRadius = CINEMA_DOME_RADIUS,
        )
}

/** Stage meters. The image fits the fixed 14m 2.39:1 frame, and changing seats translates the hall. */
internal fun grandCinemaRoom(
    seat: GrandCinemaSeat,
    aspect: Float,
    level: GrandCinemaLevel = GrandCinemaLevel.FLOOR,
): GrandCinemaRoomGeometry {
    val ratio = if (aspect.isFinite() && aspect > 0f) aspect else 16f / 9f
    val screenZ = -seat.distance
    return GrandCinemaRoomGeometry(
        screenWidth = minOf(CINEMA_FRAME_WIDTH, CINEMA_FRAME_HEIGHT * ratio),
        screenHeight = minOf(CINEMA_FRAME_HEIGHT, CINEMA_FRAME_WIDTH / ratio),
        screenY = CINEMA_CLEARANCE + CINEMA_FRAME_HEIGHT * 0.5f + level.floorY,
        screenZ = screenZ,
        floorY = level.floorY,
        ceilingY = CINEMA_FRAME_HEIGHT + 2f * CINEMA_CLEARANCE + level.floorY,
        halfRoomWidth = 11f,
        frontZ = screenZ - 0.1f,
        backZ = screenZ + GrandCinemaSeat.BACK.distance + 3f,
    )
}

/** Smooth C1 cubic Hermite easing for seat transitions without overshoot. */
internal fun seatProgress(elapsedMs: Long, durationMs: Long): Float {
    val t = (elapsedMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

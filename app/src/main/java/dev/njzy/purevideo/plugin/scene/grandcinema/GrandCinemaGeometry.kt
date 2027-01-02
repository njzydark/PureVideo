package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS
import dev.njzy.purevideo.core.scene.StageScreenPlacement

/**
 * Cinema hybrid large-format envelope (Apple Cinema / IMAX scale):
 * - 2.39:1 scope unfolds to `15.60 m × 6.53 m`
 * - 16:9 standard unfolds to `13.24 m × 7.45 m` (+61% area vs legacy 14 m constant-height frame)
 */
internal const val CINEMA_FRAME_WIDTH = 15.6f
internal const val CINEMA_MAX_HEIGHT = 7.45f
internal const val CINEMA_FRAME_HEIGHT = CINEMA_MAX_HEIGHT
internal const val CINEMA_TOP_CLEARANCE = 0.26f
internal const val CINEMA_BOTTOM_CLEARANCE = 0.30f
internal const val CINEMA_CLEARANCE = CINEMA_BOTTOM_CLEARANCE
internal const val CINEMA_DOME_RADIUS = 32f

internal enum class GrandCinemaSeat(
    val paramValue: String,
    val label: String,
    val distance: Float,
) {
    FRONT("front", "前", 9.5f),
    MIDDLE("middle", "中", 13.0f),
    BACK("back", "后", 17.5f);

    companion object {
        fun fromParam(raw: String?): GrandCinemaSeat =
            entries.firstOrNull { it.paramValue.equals(raw?.trim(), ignoreCase = true) } ?: MIDDLE
    }
}

// Keep tracked head poses untouched. Lower the hall so Floor centers the towering 7.45 m screen
// with a natural theater tilt (+7.3° middle / +10.0° front) while Balcony elevates the viewer to
// a level panoramic `-2.10 m` vantage (1.35 m tier separation).
internal enum class GrandCinemaLevel(
    val paramValue: String,
    val label: String,
    val floorY: Float,
) {
    FLOOR("floor", "一楼", -0.75f),
    BALCONY("balcony", "包厢", -2.10f);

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

/**
 * Stage meters. Fits the image cleanly inside the `15.6 m × 7.45 m` hybrid IMAX envelope with
 * tight architectural floor (`0.30 m`) and ceiling (`0.26 m`) shadow reveals hugging the active
 * screen height; changing seats translates the entire hall without rotating tracked head poses.
 */
internal fun grandCinemaRoom(
    seat: GrandCinemaSeat,
    aspect: Float,
    level: GrandCinemaLevel = GrandCinemaLevel.FLOOR,
    minTopClearance: Float = CINEMA_TOP_CLEARANCE,
): GrandCinemaRoomGeometry {
    val ratio = if (aspect.isFinite() && aspect > 0f) aspect else 16f / 9f
    val screenWidth = minOf(CINEMA_FRAME_WIDTH, CINEMA_MAX_HEIGHT * ratio)
    val screenHeight = minOf(CINEMA_MAX_HEIGHT, CINEMA_FRAME_WIDTH / ratio)
    val screenZ = -seat.distance
    val floorY = level.floorY
    val topClearance =
        maxOf(
            CINEMA_TOP_CLEARANCE,
            (if (minTopClearance.isFinite()) minTopClearance else CINEMA_TOP_CLEARANCE)
                .coerceAtMost(STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS),
        )
    val screenY = floorY + CINEMA_BOTTOM_CLEARANCE + screenHeight * 0.5f
    val ceilingY = floorY + CINEMA_BOTTOM_CLEARANCE + screenHeight + topClearance
    return GrandCinemaRoomGeometry(
        screenWidth = screenWidth,
        screenHeight = screenHeight,
        screenY = screenY,
        screenZ = screenZ,
        floorY = floorY,
        ceilingY = ceilingY,
        halfRoomWidth = maxOf(14.5f, screenWidth * 0.5f + 5.5f),
        frontZ = screenZ - 0.1f,
        backZ = screenZ + GrandCinemaSeat.BACK.distance + 3f,
    )
}

/** Smooth C1 cubic Hermite easing for seat transitions without overshoot. */
internal fun seatProgress(elapsedMs: Long, durationMs: Long): Float {
    val t = (elapsedMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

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
internal const val CINEMA_DOME_RADIUS = 38f

/**
 * Vision Pro / THX golden-HFOV auditorium seat rows:
 * - FRONT (`12.0 m`): 2.39:1 `66.0°` / 16:9 `57.8°` — immersive IMAX front row
 * - MIDDLE (`16.5 m`): 2.39:1 `50.6°` / 16:9 `43.7°` — THX / Vision Pro golden no-head-turn center
 * - BACK (`21.5 m`): 2.39:1 `39.9°` / 16:9 `34.2°` — effortless panoramic back row
 */
internal enum class GrandCinemaSeat(
    val paramValue: String,
    val label: String,
    val distance: Float,
) {
    FRONT("front", "前", 12.0f),
    MIDDLE("middle", "中", 16.5f),
    BACK("back", "后", 21.5f);

    companion object {
        fun fromParam(raw: String?): GrandCinemaSeat =
            entries.firstOrNull { it.paramValue.equals(raw?.trim(), ignoreCase = true) } ?: MIDDLE
    }
}

/**
 * Pure eye-height-relative auditorium tiers (`y = 0` anchored at real HMD eye height `origin.y`):
 * - FLOOR (`+0.55 m`): gentle `+1.9°` natural cinema gaze elevation at Middle regardless of aspect/posture
 * - BALCONY (`-0.55 m`): level-to-slightly-downward `-1.9°` panoramic balcony (`1.10 m` tier separation)
 */
internal enum class GrandCinemaLevel(
    val paramValue: String,
    val label: String,
    val screenCenterOffsetY: Float,
) {
    FLOOR("floor", "一楼", +0.55f),
    BALCONY("balcony", "包厢", -0.55f);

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
 * Eye-relative Stage meters (`y = 0` at real user eye height). Fits the image cleanly inside the
 * `15.6 m × 7.45 m` hybrid IMAX envelope centered at `level.screenCenterOffsetY` with tight
 * architectural floor (`0.30 m`) and ceiling (`0.26 m`) shadow reveals hugging the active screen
 * height; changing seats translates the entire hall without rotating tracked head poses.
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
    val topClearance =
        maxOf(
            CINEMA_TOP_CLEARANCE,
            (if (minTopClearance.isFinite()) minTopClearance else CINEMA_TOP_CLEARANCE)
                .coerceAtMost(STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS),
        )
    val screenY = level.screenCenterOffsetY
    val floorY = screenY - screenHeight * 0.5f - CINEMA_BOTTOM_CLEARANCE
    val ceilingY = screenY + screenHeight * 0.5f + topClearance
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

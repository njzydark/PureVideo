package dev.njzy.purevideo.core.scene

import com.pico.spatial.core.ecs.Entity
import dev.njzy.purevideo.core.model.ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.resolveCaptionZOffsetDp
import dev.njzy.purevideo.core.model.resolveDanmakuTiltDeg
import dev.njzy.purevideo.core.model.resolveDanmakuZOffsetDp
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.computeAboveScreenDanmakuHeightDp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Horizontal Stage origin locked once when entering a Stage-owning scene (re-aligned on system
 * Recenter). Eye height is intentionally excluded so floors never tilt when the viewer nods.
 */
data class StageOrigin(
    val x: Float = 0f,
    val z: Float = 0f,
    val yaw: Float = 0f,
)

fun computeStageOrigin(x: Float, z: Float, forwardX: Float, forwardZ: Float): StageOrigin? {
    if (!x.isFinite() || !z.isFinite() || !forwardX.isFinite() || !forwardZ.isFinite()) return null
    if (forwardX * forwardX + forwardZ * forwardZ < 0.01f) return null
    return StageOrigin(x, z, atan2(-forwardX, -forwardZ))
}

/**
 * Projects a world-space horizontal displacement `(dxWorld, dzWorld)` onto the Stage screen's
 * right-pointing axis `(cos(yaw), 0, -sin(yaw))` so horizontal gesture scrubbing tracks the screen
 * plane faithfully regardless of which direction the viewer was facing on entry.
 */
fun projectStagePoseHorizontalMeters(dxWorld: Float, dzWorld: Float, originYawRad: Float): Float {
    if (!dxWorld.isFinite() || !dzWorld.isFinite() || !originYawRad.isFinite()) return 0f
    return dxWorld * cos(originYawRad) - dzWorld * sin(originYawRad)
}

/**
 * Screen placement in Stage meters reported by a [StageScenePresenter] so `StageVideoBridge` and
 * `StageOverlayHost` can position the borrowed `videoEntity`, subtitles, overhead danmaku, and
 * backdrop domes without hardcoding any specific theater's dimensions.
 */
data class StageScreenPlacement(
    val screenWidth: Float,
    val screenHeight: Float,
    val screenY: Float,
    val screenZ: Float,
    val floorY: Float,
    val ceilingY: Float,
    val domeRadius: Float = 20f,
)

/**
 * Minimum +Z separation (meters) between the borrowed Stage video plane (`z = 0`, vignette at
 * `z = +0.0015 m`) and Stage `AttachmentPanel` overlays so 7–13 m distant screens never suffer
 * depth-buffer Z-fighting on PICO OS 6.
 */
const val STAGE_CAPTION_MIN_Z_CLEARANCE_METERS = 0.02f
const val STAGE_DANMAKU_CEILING_GAP_METERS = 0.05f

/**
 * Computes physical Stage +Z offset (meters) for the caption/on-screen-danmaku `AttachmentPanel`,
 * preserving `v1.0.58`'s [dev.njzy.purevideo.core.model.CAPTION_ANTI_Z_FIGHT_FLOOR_DP] floor
 * (`3 dp`) scaled to Stage screen meters AND never dropping below
 * [STAGE_CAPTION_MIN_Z_CLEARANCE_METERS] (`2 cm`).
 */
fun computeStageCaptionZOffsetMeters(
    metersPerDp: Float,
    isStereo3d: Boolean,
    userDepthDp: Float,
): Float {
    val safeMetersPerDp = if (metersPerDp.isFinite() && metersPerDp > 0f) metersPerDp else 0.0008f
    val floorDp = resolveCaptionZOffsetDp(isStereo3d = isStereo3d, userDepthDp = userDepthDp)
    val scaledMeters = floorDp * safeMetersPerDp
    return maxOf(STAGE_CAPTION_MIN_Z_CLEARANCE_METERS, scaledMeters).coerceAtMost(0.48f)
}

/** Bottom-edge placement in the Stage pivot's coordinates (meters above floor and ahead of screen). */
data class StageDanmakuStripLayout(
    val heightDp: Float,
    val y: Float,
    val z: Float,
    val tiltDegrees: Float,
)

/**
 * Computes overhead danmaku strip geometry inside a Stage-owning scene:
 * - Clamps visible lanes to available space below `placement.ceilingY` so text never clips the ceiling.
 * - Enforces both [STAGE_CAPTION_MIN_Z_CLEARANCE_METERS] and `v1.0.58`'s
 *   [ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP] before adding user `dmDepth`.
 */
fun computeStageAboveDanmakuStripLayout(
    placement: StageScreenPlacement,
    videoHeightDp: Float,
    p: Prefs,
): StageDanmakuStripLayout {
    val safeH = videoHeightDp.coerceAtLeast(1f)
    val metersPerDp = placement.screenHeight / safeH
    val gap = STAGE_DANMAKU_CEILING_GAP_METERS
    val bottom = placement.screenY + placement.screenHeight * 0.5f + gap
    val availableDp = ((placement.ceilingY - bottom - gap) / metersPerDp).coerceAtLeast(0f)
    val baseAntiZFight =
        maxOf(
            STAGE_CAPTION_MIN_Z_CLEARANCE_METERS,
            ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP * metersPerDp,
        )
    return StageDanmakuStripLayout(
        heightDp = minOf(computeAboveScreenDanmakuHeightDp(safeH, p.area), availableDp),
        y = bottom - placement.floorY,
        z = baseAntiZFight + resolveDanmakuZOffsetDp(p.dmDepth) * metersPerDp,
        tiltDegrees = resolveDanmakuTiltDeg(p.dmTilt),
    )
}

/**
 * Stage presenter SPI implemented by Stage-owning scene plugins (`builtin.grand_cinema` in M2,
 * external `.pvscene.zip` loaders in M3). `CinemaSceneHost` owns the single Mixed Stage,
 * `videoEntity`/`vignetteEntity` borrow & return, HMD origin, Recenter, captions/danmaku overlays,
 * and `v1.0.56` spatial gestures; the presenter supplies ONLY geometry, scenery, and lighting.
 */
interface StageScenePresenter {
    fun computePlacement(params: Map<String, String>, videoAspect: Float): StageScreenPlacement

    fun transitionDurationMs(from: StageScreenPlacement, to: StageScreenPlacement): Long =
        if (abs(to.screenZ - from.screenZ) > 3f) 440L else 340L

    fun transitionProgress(elapsedMs: Long, durationMs: Long): Float {
        val t = (elapsedMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Builds scenery under [sceneryParent] (off-screen child of pivot) and returns a handle that
     * releases its GPU resources AFTER the host destroys [sceneryParent].
     */
    suspend fun mountScenery(
        sceneryParent: Entity,
        placement: StageScreenPlacement,
        params: Map<String, String>,
        dynamicLighting: Boolean,
    ): AutoCloseable

    fun onScreenWidthChanged(screenWidthMeters: Float)

    suspend fun runDynamicLightingLoop(
        ambientFieldProvider: () -> AmbientField,
        isPlayingProvider: () -> Boolean,
        aiStereoActive: Boolean,
        videoSessionKey: Any,
    )

    fun closeScenery() {}
}

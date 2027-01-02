package dev.njzy.purevideo.core.scene

import com.pico.spatial.core.ecs.Entity
import dev.njzy.purevideo.core.model.ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.resolveCaptionZOffsetDp
import dev.njzy.purevideo.core.model.resolveDanmakuTiltDeg
import dev.njzy.purevideo.core.model.resolveDanmakuZOffsetDp
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.computeAboveScreenDanmakuHeightDp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Stage reference origin locked on entry and Recenter:
 * - `(x, y, z)` anchors directly at the viewer's real eye height (`y`) and horizontal center `(x, z)`
 *   so seated/standing height changes never shift vertical screen framing and the viewer sits at
 *   exact `0.00 m` center.
 * - `yaw` points horizontally along `eye -> windowCenter`, keeping the giant screen and bottom
 *   control bar strictly collinear (`0.00°`) with zero floor pitch/roll tilt.
 */
data class StageOrigin(
    val x: Float = 0f,
    val z: Float = 0f,
    val yaw: Float = 0f,
    val y: Float = 0f,
)

fun computeStageOrigin(x: Float, z: Float, forwardX: Float, forwardZ: Float): StageOrigin? {
    if (!x.isFinite() || !z.isFinite() || !forwardX.isFinite() || !forwardZ.isFinite()) return null
    if (forwardX * forwardX + forwardZ * forwardZ < 0.01f) return null
    return StageOrigin(x, z, atan2(-forwardX, -forwardZ))
}

const val DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS = 1.8f
const val MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS = 0.8f
const val MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS = 3.5f
const val MIN_EYE_TO_WINDOW_HORIZONTAL_DISTANCE_METERS = 0.35f
const val STAGE_ORIGIN_SYNC_POS_THRESHOLD_METERS = 0.03f
const val STAGE_ORIGIN_SYNC_YAW_THRESHOLD_RAD = 0.014f

/**
 * Window-aligned [StageOrigin] plus the clamped horizontal seat distance so steady-state pose sync
 * can reuse the cached viewing distance without reading HMD head micro-motion.
 */
data class WindowAlignedStageOrigin(
    val origin: StageOrigin,
    val seatDistanceMeters: Float,
)

/**
 * Computes an eye-centered, control-bar-collinear [StageOrigin] directly from the real HMD eye
 * pose `(eyeX, eyeY, eyeZ)` and the player `WindowContainer` center `(windowX, windowY, windowZ)`:
 * - Anchors `(x, y, z) = (eyeX, eyeY, eyeZ)` so the viewer ALWAYS sits at exact `0.00 m` lateral
 *   center and exact eye height regardless of couch/chair posture or window yaw skew.
 * - Aims horizontal `yaw = atan2(-fx, -fz)` strictly along `eye -> windowCenter`, guaranteeing the
 *   bottom control bar stays `0.00°` centered along the eye-to-screen sightline even if the
 *   2D window itself is yawed several degrees off-axis.
 * - Returns `null` if coordinates are non-finite or horizontal distance `< 0.35 m` (caller falls
 *   back cleanly to [computeWindowAlignedStageOriginSample]).
 */
fun computeEyeToWindowStageOriginSample(
    eyeX: Float,
    eyeY: Float,
    eyeZ: Float,
    windowX: Float,
    windowY: Float,
    windowZ: Float,
    minHorizontalDistanceMeters: Float = MIN_EYE_TO_WINDOW_HORIZONTAL_DISTANCE_METERS,
    minSeatDistanceMeters: Float = MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    maxSeatDistanceMeters: Float = MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS,
): WindowAlignedStageOrigin? {
    if (
        !eyeX.isFinite() || !eyeY.isFinite() || !eyeZ.isFinite() ||
            !windowX.isFinite() || !windowY.isFinite() || !windowZ.isFinite()
    ) {
        return null
    }
    val dx = windowX - eyeX
    val dz = windowZ - eyeZ
    val horizDist = hypot(dx, dz)
    val safeMinHoriz = minHorizontalDistanceMeters.coerceAtLeast(0.05f)
    if (!horizDist.isFinite() || horizDist < safeMinHoriz) return null

    val fx = dx / horizDist
    val fz = dz / horizDist
    val rawYaw = atan2(-fx, -fz)
    val yaw = if (rawYaw == 0f) 0f else rawYaw
    val safeMin = minSeatDistanceMeters.coerceAtLeast(0.1f)
    val safeMax = maxSeatDistanceMeters.coerceAtLeast(safeMin)
    return WindowAlignedStageOrigin(
        origin = StageOrigin(x = eyeX, z = eyeZ, yaw = yaw, y = eyeY),
        seatDistanceMeters = horizDist.coerceIn(safeMin, safeMax),
    )
}

/**
 * Computes a horizontal [StageOrigin] collinear with the player `WindowContainer`'s real pose in
 * the Stage root coordinate space:
 * - Derives horizontal forward via right-handed `up × rightHorizontal = (rz, 0, -rx)` so pitched
 *   windows (e.g. lying down at 45°+) never degenerate or skew yaw.
 * - Verifies forward direction against optional `(forwardCheckX, forwardCheckZ)` when its
 *   horizontal projection exceeds `0.05`.
 * - Projects `(window - eye)` onto the horizontal forward axis and clamps to `[0.8, 3.5] m`
 *   (defaulting to `defaultSeatDistanceMeters`, `1.8 m` when no eye position is available).
 * - Places `StageOrigin` at `(wx - seatDistance * fx, wz - seatDistance * fz, yaw)` so the giant
 *   screen, bottom control bar, resize handles, and viewer seat stay collinear with `0.0°` skew.
 */
fun computeWindowAlignedStageOriginSample(
    windowX: Float,
    windowZ: Float,
    rightX: Float,
    rightZ: Float,
    forwardCheckX: Float = 0f,
    forwardCheckZ: Float = 0f,
    eyeX: Float? = null,
    eyeZ: Float? = null,
    defaultSeatDistanceMeters: Float = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    minSeatDistanceMeters: Float = MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    maxSeatDistanceMeters: Float = MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS,
): WindowAlignedStageOrigin? {
    if (!windowX.isFinite() || !windowZ.isFinite() || !rightX.isFinite() || !rightZ.isFinite()) {
        return null
    }
    val rightLen = hypot(rightX, rightZ)
    if (!rightLen.isFinite() || rightLen < 1e-4f) return null
    val rx = rightX / rightLen
    val rz = rightZ / rightLen

    // Right-handed: up (0, 1, 0) × rightHorizontal (rx, 0, rz) = (rz, 0, -rx)
    var fx = rz
    var fz = -rx
    if (forwardCheckX.isFinite() && forwardCheckZ.isFinite()) {
        val checkLen = hypot(forwardCheckX, forwardCheckZ)
        if (checkLen > 0.05f && fx * forwardCheckX + fz * forwardCheckZ < 0f) {
            fx = -fx
            fz = -fz
        }
    }

    val rawYaw = atan2(-fx, -fz)
    val yaw = if (rawYaw == 0f) 0f else rawYaw
    val safeMin = minSeatDistanceMeters.coerceAtLeast(0.1f)
    val safeMax = maxSeatDistanceMeters.coerceAtLeast(safeMin)
    val safeDefault =
        (if (defaultSeatDistanceMeters.isFinite()) defaultSeatDistanceMeters
            else DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS)
            .coerceIn(safeMin, safeMax)
    val seatDistance =
        if (eyeX != null && eyeZ != null && eyeX.isFinite() && eyeZ.isFinite()) {
            ((windowX - eyeX) * fx + (windowZ - eyeZ) * fz).coerceIn(safeMin, safeMax)
        } else {
            safeDefault
        }
    return WindowAlignedStageOrigin(
        origin =
            StageOrigin(
                x = windowX - seatDistance * fx,
                z = windowZ - seatDistance * fz,
                yaw = yaw,
            ),
        seatDistanceMeters = seatDistance,
    )
}

fun computeWindowAlignedStageOrigin(
    windowX: Float,
    windowZ: Float,
    rightX: Float,
    rightZ: Float,
    forwardCheckX: Float = 0f,
    forwardCheckZ: Float = 0f,
    eyeX: Float? = null,
    eyeZ: Float? = null,
    defaultSeatDistanceMeters: Float = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    minSeatDistanceMeters: Float = MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    maxSeatDistanceMeters: Float = MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS,
): StageOrigin? =
    computeWindowAlignedStageOriginSample(
        windowX = windowX,
        windowZ = windowZ,
        rightX = rightX,
        rightZ = rightZ,
        forwardCheckX = forwardCheckX,
        forwardCheckZ = forwardCheckZ,
        eyeX = eyeX,
        eyeZ = eyeZ,
        defaultSeatDistanceMeters = defaultSeatDistanceMeters,
        minSeatDistanceMeters = minSeatDistanceMeters,
        maxSeatDistanceMeters = maxSeatDistanceMeters,
    )?.origin

/** Unsigned shortest angular distance in radians `[0, π]`, wrapping cleanly across `±π`. */
fun angularDiffRad(a: Float, b: Float): Float {
    if (!a.isFinite() || !b.isFinite()) return 0f
    val twoPi = 2.0 * PI
    var diff = (a.toDouble() - b.toDouble()) % twoPi
    if (diff > PI) diff -= twoPi
    if (diff < -PI) diff += twoPi
    return abs(diff).toFloat()
}

/**
 * Deadzone guard for steady-state window pose following (`> 3 cm` or `> 0.8°`) so tiny tracking
 * noise never jitters the Stage room while intentional Recenter or CaptionBar drags snap cleanly.
 */
fun shouldSyncStageOrigin(
    current: StageOrigin,
    target: StageOrigin,
    posThresholdMeters: Float = STAGE_ORIGIN_SYNC_POS_THRESHOLD_METERS,
    yawThresholdRad: Float = STAGE_ORIGIN_SYNC_YAW_THRESHOLD_RAD,
): Boolean {
    if (
        !current.x.isFinite() || !current.y.isFinite() || !current.z.isFinite() || !current.yaw.isFinite() ||
            !target.x.isFinite() || !target.y.isFinite() || !target.z.isFinite() || !target.yaw.isFinite()
    ) {
        return false
    }
    val posDelta = hypot(target.x - current.x, target.z - current.z)
    val yDelta = abs(target.y - current.y)
    val yawDelta = angularDiffRad(current.yaw, target.yaw)
    return posDelta > posThresholdMeters || yDelta > posThresholdMeters || yawDelta > yawThresholdRad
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
    val screenX: Float = 0f,
)

/**
 * Minimum +Z separation (meters) between the borrowed Stage video plane (`z = 0`, vignette at
 * `z = +0.0015 m`) and Stage `AttachmentPanel` overlays so 7–13 m distant screens never suffer
 * depth-buffer Z-fighting on PICO OS 6.
 */
const val STAGE_CAPTION_MIN_Z_CLEARANCE_METERS = 0.02f
const val STAGE_DANMAKU_CEILING_GAP_METERS = 0.05f
const val STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE = 1.25f
const val STAGE_SINGLE_ROW_DANMAKU_GAP_METERS = 0.04f
const val STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS = 0.72f

/**
 * Pure JVM height (dp) for a dedicated single-row above-screen danmaku strip in fixed-screen
 * theaters (`laneDp = safeH * (36 / 720) * clampedDmScale`, plus `12 dp` vertical breathing room
 * so CJK glyphs, descenders, and high-contrast strokes never clip).
 */
fun computeSingleRowAboveDanmakuHeightDp(videoHeightDp: Float, dmScale: Float): Float {
    val safeH = if (videoHeightDp.isFinite()) videoHeightDp.coerceAtLeast(1f) else 720f
    val safeScale =
        (if (dmScale.isFinite()) dmScale else 1f)
            .coerceIn(0.65f, STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE)
    val laneDp = safeH * (36f / 720f) * safeScale
    return laneDp + 12f
}

/**
 * Pure JVM minimum ceiling clearance (meters above the top edge of the giant screen) required to
 * comfortably host a single-row above-screen danmaku strip with `4 cm` screen & ceiling gaps,
 * hard-capped at [STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS] (`0.72 m`).
 */
fun computeStageAboveDanmakuMinTopClearanceMeters(
    screenWidth: Float,
    screenHeight: Float,
    dmScale: Float,
): Float {
    val safeW = if (screenWidth.isFinite() && screenWidth > 0.1f) screenWidth else 13.24f
    val safeH = if (screenHeight.isFinite() && screenHeight > 0.1f) screenHeight else 7.45f
    val ratio = (safeW / safeH).coerceIn(0.4f, 4f)
    val videoH = (minOf(1280f, 1280f * ratio) / ratio).coerceAtLeast(1f)
    val metersPerDp = safeH / videoH
    val rowHeightMeters = computeSingleRowAboveDanmakuHeightDp(videoH, dmScale) * metersPerDp
    return (rowHeightMeters + 2f * STAGE_SINGLE_ROW_DANMAKU_GAP_METERS)
        .coerceIn(0f, STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS)
}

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
    singleRowOnly: Boolean = false,
): StageDanmakuStripLayout {
    val safeH = videoHeightDp.coerceAtLeast(1f)
    val metersPerDp = placement.screenHeight / safeH
    val gap = if (singleRowOnly) STAGE_SINGLE_ROW_DANMAKU_GAP_METERS else STAGE_DANMAKU_CEILING_GAP_METERS
    val bottom = placement.screenY + placement.screenHeight * 0.5f + gap
    val availableDp = ((placement.ceilingY - bottom - gap) / metersPerDp).coerceAtLeast(0f)
    val desiredDp =
        if (singleRowOnly) {
            computeSingleRowAboveDanmakuHeightDp(safeH, p.dmScale)
        } else {
            computeAboveScreenDanmakuHeightDp(safeH, p.area)
        }
    val baseAntiZFight =
        maxOf(
            STAGE_CAPTION_MIN_Z_CLEARANCE_METERS,
            ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP * metersPerDp,
        )
    return StageDanmakuStripLayout(
        heightDp = minOf(desiredDp, availableDp),
        y = bottom - placement.floorY,
        z = baseAntiZFight + resolveDanmakuZOffsetDp(p.dmDepth) * metersPerDp,
        tiltDegrees = resolveDanmakuTiltDeg(p.dmTilt),
    )
}

/**
 * Translates a floor-datum placement (`y = 0` at auditorium floor) into eye-relative Stage
 * reference coordinates (`y = 0` at real HMD eye height) using [StageScenePresenter.originEyeHeightOffsetMeters].
 */
fun applyPresenterEyeHeightOffset(
    placement: StageScreenPlacement,
    originEyeHeightOffsetMeters: Float,
): StageScreenPlacement {
    if (!originEyeHeightOffsetMeters.isFinite() || abs(originEyeHeightOffsetMeters) < 1e-6f) {
        return placement
    }
    return placement.copy(
        screenY = placement.screenY + originEyeHeightOffsetMeters,
        floorY = placement.floorY + originEyeHeightOffsetMeters,
        ceilingY = placement.ceilingY + originEyeHeightOffsetMeters,
    )
}

/**
 * Stage presenter SPI implemented by Stage-owning scene plugins (`builtin.grand_cinema` in M2,
 * external `.pvscene.zip` loaders in M3). `CinemaSceneHost` owns the single Mixed Stage,
 * `videoEntity`/`vignetteEntity` borrow & return, HMD origin, Recenter, captions/danmaku overlays,
 * and `v1.0.56` spatial gestures; the presenter supplies ONLY geometry, scenery, and lighting.
 */
interface StageScenePresenter {
    /**
     * Vertical datum offset (meters) mapping this presenter's placement coordinates onto the
     * eye-anchored `StageOrigin(x, y = eye.y, z, yaw)`:
     * - External `.glb` halls authored with floor at `y = 0` inherit `-1.60f` so seated/standing
     *   eye height adapts automatically;
     * - Presenters authored directly in eye-height relative coordinates (`y = 0` at eye level,
     *   such as `builtin.grand_cinema`) override this to `0f`.
     */
    val originEyeHeightOffsetMeters: Float
        get() = -1.60f

    /**
     * When `true`, above-screen spatial danmaku (`ABOVE_SCREEN`) renders in a dedicated compact
     * single-row slot and the presenter may gently raise its ceiling clearance to accommodate it.
     */
    val prefersSingleRowAboveDanmaku: Boolean
        get() = false

    fun computePlacement(params: Map<String, String>, videoAspect: Float): StageScreenPlacement

    fun computePlacement(
        params: Map<String, String>,
        videoAspect: Float,
        aboveDanmakuDmScale: Float?,
    ): StageScreenPlacement = computePlacement(params, videoAspect)

    fun transitionDurationMs(from: StageScreenPlacement, to: StageScreenPlacement): Long =
        (resolveStageSeatTransitionDurationSec(from, to) * 1000f).toLong()

    fun transitionProgress(elapsedMs: Long, durationMs: Long): Float {
        val t = (elapsedMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Smoothly scales theater scenery illumination (`0f..1f`) during enter/exit spatial glides so
     * additive floor/ceiling bounce and 3D `.glb` lights bloom on entry and extinguish on exit
     * without rebuilding meshes or floating opaque black slabs over unsealed passthrough/dimmed domes.
     *
     * @param opaqueBackdropSealed `true` only when the pure-black Stage dome is fully sealed and not exiting.
     */
    fun setSceneryVisibilityAlpha(alpha: Float, opaqueBackdropSealed: Boolean = true) {}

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

    /**
     * Updates both logical screen width and auditorium room height (`ceilingY - floorY`), e.g.
     * during smooth critically-damped ceiling lift/lower for above-screen danmaku.
     */
    fun onRoomGeometryChanged(screenWidthMeters: Float, roomHeightMeters: Float) {
        onScreenWidthChanged(screenWidthMeters)
    }

    suspend fun runDynamicLightingLoop(
        ambientFieldProvider: () -> AmbientField,
        isPlayingProvider: () -> Boolean,
        aiStereoActive: Boolean,
        videoSessionKey: Any,
    )

    fun closeScenery() {}
}

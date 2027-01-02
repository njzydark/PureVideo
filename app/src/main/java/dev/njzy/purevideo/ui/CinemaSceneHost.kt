package dev.njzy.purevideo.ui

import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import com.pico.spatial.ui.foundation.content.AttachmentPanelBuilder
import com.pico.spatial.ui.foundation.content.SpatialViewAttachments
import com.pico.spatial.ui.foundation.gesture.SpatialPointerInfo
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialPointerEvent
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import com.pico.spatial.ui.platform.LocalSpatialContainerRecenterManager
import com.pico.spatial.ui.platform.SpatialContainerRecenterListener
import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.DanmakuDisplayMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.scene.DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS
import dev.njzy.purevideo.core.scene.ResolvedCinemaSceneState
import dev.njzy.purevideo.core.scene.STAGE_ENTER_DURATION_SEC
import dev.njzy.purevideo.core.scene.STAGE_EXIT_AWAIT_TIMEOUT_MS
import dev.njzy.purevideo.core.scene.STAGE_EXIT_DURATION_SEC
import dev.njzy.purevideo.core.scene.STAGE_SETTLE_POS_EPS_METERS
import dev.njzy.purevideo.core.scene.STAGE_SETTLE_ROT_EPS_RAD
import dev.njzy.purevideo.core.scene.STAGE_SETTLE_VEL_EPS_MPS
import dev.njzy.purevideo.core.scene.STAGE_SPRING_FIRST_FRAME_DT_SEC
import dev.njzy.purevideo.core.scene.STAGE_SPRING_MAX_DT_SEC
import dev.njzy.purevideo.core.scene.STAGE_SPRING_MAX_ELAPSED_FACTOR
import dev.njzy.purevideo.core.scene.SpringAxisState
import dev.njzy.purevideo.core.scene.StageDanmakuStripLayout
import dev.njzy.purevideo.core.scene.StageOrigin
import dev.njzy.purevideo.core.scene.StagePose
import dev.njzy.purevideo.core.scene.StageQuat
import dev.njzy.purevideo.core.scene.StageScenePresenter
import dev.njzy.purevideo.core.scene.StageScreenPlacement
import dev.njzy.purevideo.core.scene.StageTransitionCoordinator
import dev.njzy.purevideo.core.scene.StageVec3
import dev.njzy.purevideo.core.scene.applyPresenterEyeHeightOffset
import dev.njzy.purevideo.core.scene.baseToReferencePose
import dev.njzy.purevideo.core.scene.computeEnterSceneryAlpha
import dev.njzy.purevideo.core.scene.computeExitSceneryAlpha
import dev.njzy.purevideo.core.scene.computeEyeToWindowStageOriginSample
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuStripLayout
import dev.njzy.purevideo.core.scene.computeStageCaptionZOffsetMeters
import dev.njzy.purevideo.core.scene.computeStageOrigin
import dev.njzy.purevideo.core.scene.computeWindowAlignedStageOriginSample
import dev.njzy.purevideo.core.scene.external.DeclarativeGlbScenePlugin
import dev.njzy.purevideo.core.scene.external.GlbStageScenePresenter
import dev.njzy.purevideo.core.scene.isScaleAxisSettled
import dev.njzy.purevideo.core.scene.isSpringAxisSettled
import dev.njzy.purevideo.core.scene.projectStagePoseHorizontalMeters
import dev.njzy.purevideo.core.scene.resolveStageSeatTransitionDurationSec
import dev.njzy.purevideo.core.scene.sanitizeStageWindowY
import dev.njzy.purevideo.core.scene.shouldSyncStageOrigin
import dev.njzy.purevideo.core.scene.slerpStageQuat
import dev.njzy.purevideo.core.scene.stageQuatAngleRad
import dev.njzy.purevideo.core.scene.stageSmoothstep
import dev.njzy.purevideo.core.scene.stepCriticallyDampedSpring
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private const val SCENE_HOST_TAG = "PureVideoSceneHost"
private val STAGE_RECENTER_CONVERGENCE_DELAYS_MS = longArrayOf(0L, 80L, 180L, 320L, 500L, 750L)
private const val STAGE_WINDOW_SYNC_INTERVAL_MS = 120L

internal class StageHostHandle(
    val content: SpatialViewContent,
    val curtain: Entity,
    val seal: Entity,
)

internal val Entity.stageTransform: TransformComponent
    get() = checkNotNull(components[TransformComponent::class.java])

/**
 * Pure JVM predicate determining whether a requested Stage-owning scene failed to attach after
 * the Stage transition settled (e.g. denied `openStage` or failed Stage `SpatialView` init).
 */
internal fun isMissingSceneStage(
    ownsScreenGeometry: Boolean,
    target: CinemaEnvTarget,
    transitioning: Boolean,
    attached: Boolean,
): Boolean =
    ownsScreenGeometry &&
        target.mode != CinemaEnvMode.PASSTHROUGH &&
        !transitioning &&
        !attached

/**
 * Resolves active spatial danmaku overlay position for BOTH Bilibili and `Kind.PLUGIN` live chat
 * sources whenever overlay/both mode is enabled.
 */
internal fun resolveDanmakuOverlayPosition(
    supportsSpatialDanmaku: Boolean,
    p: Prefs,
): DanmakuPosition? =
    if (supportsSpatialDanmaku && p.dm && DanmakuDisplayMode.fromPref(p.dmMode) != DanmakuDisplayMode.SIDEBAR) {
        DanmakuPosition.fromPref(p.dmPosition)
    } else null

internal fun danmakuOverlayPosition(kind: Kind, p: Prefs): DanmakuPosition? =
    resolveDanmakuOverlayPosition(supportsSpatialDanmaku = kind == Kind.BILI, p = p)

/**
 * Pure JVM predicate deciding whether the 1:1 Stage `AttachmentPanel` over the giant screen must
 * be mounted. Activates whenever subtitles, on-screen danmaku, OR any screen-interior HUD overlay
 * (`DO VISION | DO ATMOS`, skip intro/outro pill, buffering capsule, seek/shortcut toast, auto-next
 * countdown) is visible so HUD overlays never drift off the giant screen in 3D Stage theaters.
 */
internal fun shouldMountStageScreenOverlayPanel(
    hasSubtitles: Boolean,
    onScreenDanmaku: Boolean,
    hasVisibleScreenHud: Boolean,
): Boolean = hasSubtitles || onScreenDanmaku || hasVisibleScreenHud

/**
 * Pure JVM pointer-stream adapter translating PICO Stage `SpatialPointerInfo` frames (or synthetic
 * test frames) into unified [ScreenGestureHandler] calls so `v1.0.56` double-tap pause, long-press
 * speed boost, and horizontal drag scrubbing work identically on Stage-borrowed cinema screens,
 * aligned to the room's entry yaw angle.
 */
internal class StagePointerGestureDriver(
    private val density: Float,
    private val originYawProvider: () -> Float,
    private val handlerProvider: () -> ScreenGestureHandler?,
    private val fallbackTapProvider: () -> Unit = {},
) {
    private var trackedPointerId: Long = Long.MIN_VALUE
    private var trackedYawRad: Float = 0f
    private val coordinateTracker = SpatialPointerCoordinateTracker()

    fun onFrame(
        pointerId: Long,
        isDown: Boolean,
        isUp: Boolean,
        pressed: Boolean,
        viewXPx: Float,
        viewYPx: Float,
        poseX: Float,
        poseY: Float,
        poseZ: Float,
        nowMs: Long,
    ): Boolean {
        val handler = handlerProvider()
        if (isDown) {
            if (trackedPointerId != Long.MIN_VALUE && trackedPointerId != pointerId) {
                return false
            }
            trackedPointerId = pointerId
            trackedYawRad = originYawProvider()
            coordinateTracker.begin(
                viewXPx = viewXPx,
                viewYPx = viewYPx,
                density = density,
                preferDevicePose = true,
                poseX = poseX,
                poseY = poseY,
                poseZ = poseZ,
            )
            handler?.onDown(pointerId, GestureInputChannel.SPATIAL_ECS, nowMs)
            return true
        }
        if (pointerId != trackedPointerId) return false
        if (isUp || !pressed) {
            trackedPointerId = Long.MIN_VALUE
            coordinateTracker.reset()
            if (handler != null) {
                handler.onUp(pointerId, nowMs)
            } else {
                fallbackTapProvider()
            }
            return true
        }
        // Compute screen-local horizontal delta accounting for Stage room yaw when 3D pose is active
        val rawDelta =
            coordinateTracker.computeDelta(
                viewXPx = viewXPx,
                viewYPx = viewYPx,
                poseX = poseX,
                poseY = poseY,
                poseZ = poseZ,
            )
        val dxDp =
            if (rawDelta.usedDevicePose && poseX.isFinite() && poseZ.isFinite()) {
                val poseDxMeters = rawDelta.dxDp / GESTURE_DEFAULT_HAND_DP_PER_METER
                val poseDzMeters = (poseZ - downPoseZ)
                projectStagePoseHorizontalMeters(poseDxMeters, poseDzMeters, trackedYawRad) *
                    GESTURE_DEFAULT_HAND_DP_PER_METER
            } else {
                rawDelta.dxDp
            }
        handler?.onMove(pointerId, nowMs, dxDp, rawDelta.upwardDp)
        return handler?.shouldConsumeMove() == true || abs(dxDp) >= 6f || abs(rawDelta.upwardDp) >= 6f
    }

    private var downPoseZ: Float = 0f

    fun onSpatialInfos(infos: List<SpatialPointerInfo>, nowMs: Long = SystemClock.elapsedRealtime()): Boolean {
        if (infos.isEmpty()) {
            cancelIfActive(nowMs)
            return false
        }
        val active =
            if (trackedPointerId != Long.MIN_VALUE) {
                infos.firstOrNull { it.pointerId.value == trackedPointerId }
            } else {
                infos.firstOrNull { it.isDownEvent() }
            }
        if (active == null) {
            if (trackedPointerId != Long.MIN_VALUE && infos.none { it.pressed }) {
                cancelIfActive(nowMs)
            }
            return false
        }
        val pose = runCatching { active.inputDevicePose.rawPosition }.getOrNull()
        val px = pose?.x ?: 0f
        val py = pose?.y ?: 0f
        val pz = pose?.z ?: 0f
        if (active.isDownEvent()) {
            downPoseZ = if (pz.isFinite()) pz else 0f
        }
        return onFrame(
            pointerId = active.pointerId.value,
            isDown = active.isDownEvent(),
            isUp = active.isUpEvent(),
            pressed = active.pressed,
            viewXPx = active.x,
            viewYPx = active.y,
            poseX = px,
            poseY = py,
            poseZ = pz,
            nowMs = nowMs,
        )
    }

    /** Test-friendly helper that also captures `downPoseZ` when `isDown == true`. */
    internal fun onRawFrame(
        pointerId: Long,
        isDown: Boolean,
        isUp: Boolean,
        pressed: Boolean,
        viewXPx: Float,
        viewYPx: Float,
        poseX: Float,
        poseY: Float,
        poseZ: Float,
        nowMs: Long,
    ): Boolean {
        if (isDown) downPoseZ = if (poseZ.isFinite()) poseZ else 0f
        return onFrame(pointerId, isDown, isUp, pressed, viewXPx, viewYPx, poseX, poseY, poseZ, nowMs)
    }

    fun cancelIfActive(nowMs: Long = SystemClock.elapsedRealtime()) {
        val pid = trackedPointerId
        if (pid != Long.MIN_VALUE) {
            trackedPointerId = Long.MIN_VALUE
            coordinateTracker.reset()
            handlerProvider()?.onCancel(pid, nowMs, showInterruptToast = false)
        }
    }
}

/**
 * Reusable Stage video & overlay bridge shared by all Stage-owning [dev.njzy.purevideo.core.scene.CinemaScenePlugin]
 * implementations (`builtin.grand_cinema` now, external `.pvscene.zip` scenes & director tracks in M3).
 *
 * Guarantees:
 * - Zero rebuild of `videoEntity` / `vignetteEntity` (4K HDR10, Dolby Vision, 3D MVC, AI 3D stay zero-copy).
 * - Single Mixed Stage reuse (`CINEMA_DIM_STAGE_ID`), restoring dome scales and borrowed entities on exit.
 * - Safe scenery hot-swap off-screen so toggling dynamic lighting never detaches the movie screen.
 */
internal class StageVideoBridge(
    val stage: StageHostHandle,
    private val window: SpatialViewContent,
    val video: Entity,
    vignette: Entity?,
    initialPresenter: StageScenePresenter,
    private val onEnterSettledChanged: () -> Unit = {},
) {
    @Volatile var presenter: StageScenePresenter = initialPresenter
        private set
    internal data class AlignmentObservation(
        val source: String,
        val origin: StageOrigin,
        val winCenterX: Float? = null,
        val winCenterY: Float? = null,
        val winCenterZ: Float? = null,
        val winYawDeg: Float? = null,
        val seatDistMeters: Float = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    )

    private val panels = listOfNotNull(video, vignette)
    private val originalParents = mutableMapOf<Entity, Entity>()
    private val domeScales = mutableMapOf<Entity, Vector3>()
    private var windowAnchor: Entity? =
        runCatching { video.getParent() }.getOrNull()?.takeIf { video in window.entities && it.valid && it.scene != null }
    private var windowVideoLocalOffset: Vector3 =
        runCatching { video.stageTransform.position }.getOrDefault(Vector3(0f, 0f, 0f))
    private var reference: Entity? = null
    private var pivot: Entity? = null
    private var mount: Entity? = null
    private var scenery: Entity? = null
    private var sceneryHandle: AutoCloseable? = null
    private var overhead: Entity? = null

    // Continuous 4D+ analytical critically damped spring state & live velocities
    private var pivotX = SpringAxisState()
    private var pivotFloorY = SpringAxisState()
    private var pivotScreenZ = SpringAxisState()
    private var mountX = SpringAxisState()
    private var mountY = SpringAxisState()
    private var mountZ = SpringAxisState()
    private var mountScale = SpringAxisState(value = 1f, velocity = 0f)
    private var curMountRot: StageQuat = StageQuat.Identity
    private var lastMeshWidth: Float = 1f
    private var logicalScreenWidth = SpringAxisState(value = 0f, velocity = 0f)
    private var logicalRoomHeight = SpringAxisState(value = 0f, velocity = 0f)
    private var lastReportedLogicalScreenWidth: Float = -1f
    private var lastReportedLogicalRoomHeight: Float = -1f
    private var sceneryVisibilityAlpha: Float = 1f
    @Volatile private var opaqueBackdropSealed: Boolean = false
    @Volatile private var sceneryReady: Boolean = false
    @Volatile private var exiting: Boolean = false
    @Volatile private var hasCompletedInitialEnter: Boolean = false

    val isInitialEnterSettled: Boolean
        get() = hasCompletedInitialEnter

    private fun updateInitialEnterSettled(settled: Boolean) {
        if (hasCompletedInitialEnter != settled) {
            hasCompletedInitialEnter = settled
            onEnterSettledChanged()
        }
    }

    private var currentDomeRadius = 38f
    private var cachedSeatDistanceMeters = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS
    private var cachedEyePos: StageVec3? = null
    private var closed = false
    var currentOrigin: StageOrigin = StageOrigin()
        private set

    private fun sampleEntityPoseInReference(entity: Entity, localOffset: Vector3, origin: StageOrigin): StagePose? {
        val base = stage.curtain.getParent() ?: return null
        val pBase = runCatching { entity.convertPositionTo(localOffset, base) }.getOrNull() ?: return null
        if (!pBase.x.isFinite() || !pBase.y.isFinite() || !pBase.z.isFinite()) return null
        val qBaseRaw = runCatching { entity.convertRotationTo(Quat(0f, 0f, 0f, 1f), base) }.getOrNull()
        val qBase =
            if (qBaseRaw != null) StageQuat(qBaseRaw.x, qBaseRaw.y, qBaseRaw.z, qBaseRaw.w).normalized()
            else StageQuat.fromYawRad(origin.yaw)
        val effectiveY = sanitizeStageWindowY(pBase.y, origin.y)
        val pose = baseToReferencePose(StageVec3(pBase.x, effectiveY, pBase.z), qBase, origin)
        if (!pose.position.isFinite() || pose.position.length() > 12f || pose.position.z > 2.0f) {
            return null
        }
        return pose
    }

    private fun fallbackWindowPoseInReference(): StagePose =
        StagePose(
            position = StageVec3(0f, 0f, -cachedSeatDistanceMeters),
            rotation = StageQuat.Identity,
        )

    private fun applyPivotTransform() {
        val root = pivot ?: return
        if (closed || !root.valid) return
        root.stageTransform.setPosition(Vector3(pivotX.value, pivotFloorY.value, pivotScreenZ.value))
    }

    private fun applyMountTransform() {
        val anchor = mount ?: return
        if (closed || !anchor.valid) return
        val safeScale = mountScale.value.coerceAtLeast(0.05f)
        val q = curMountRot.normalized()
        anchor.stageTransform
            .setPosition(Vector3(mountX.value, mountY.value, mountZ.value))
            .setQuaternion(Quat(q.x, q.y, q.z, q.w))
            .setScaleVector(Vector3(safeScale, safeScale, 1f))
    }

    /**
     * Reports ONLY the logical cinema screen width (`placement.screenWidth`) and auditorium room
     * height (`placement.ceilingY - placement.floorY`) to the presenter so enter/exit mount scaling
     * (`1.4 m <-> 13.24 m`) NEVER accordion-compresses floor/ceiling strips while above-screen
     * danmaku ceiling clearance glides smoothly via critically damped spring.
     */
    private fun reportLogicalRoomGeometry(
        screenWidthMeters: Float,
        roomHeightMeters: Float,
        force: Boolean = false,
    ) {
        if (
            closed ||
                !screenWidthMeters.isFinite() ||
                screenWidthMeters <= 0f ||
                !roomHeightMeters.isFinite() ||
                roomHeightMeters <= 0f
        ) {
            return
        }
        val widthChanged = abs(screenWidthMeters - lastReportedLogicalScreenWidth) > 0.005f
        val heightChanged = abs(roomHeightMeters - lastReportedLogicalRoomHeight) > 0.004f
        if (force || widthChanged || heightChanged) {
            lastReportedLogicalScreenWidth = screenWidthMeters
            lastReportedLogicalRoomHeight = roomHeightMeters
            presenter.onRoomGeometryChanged(screenWidthMeters, roomHeightMeters)
        }
    }

    private fun applySceneryAlpha(alpha: Float) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        sceneryVisibilityAlpha = clamped
        if (!closed) {
            presenter.setSceneryVisibilityAlpha(clamped, opaqueBackdropSealed = opaqueBackdropSealed && !exiting)
        }
    }

    fun setBackdropSealed(sealed: Boolean) {
        val effective = sealed && !exiting
        if (opaqueBackdropSealed == sealed && effective == (opaqueBackdropSealed && !exiting)) {
            if (!closed) presenter.setSceneryVisibilityAlpha(sceneryVisibilityAlpha, effective)
            return
        }
        opaqueBackdropSealed = sealed
        if (!closed) {
            presenter.setSceneryVisibilityAlpha(sceneryVisibilityAlpha, effective)
        }
    }

    private fun resolveLiveWindowAnchor(): Entity? {
        if (mount == null && video.valid && video in window.entities) {
            val parent = runCatching { video.getParent() }.getOrNull()
            if (parent != null && parent.valid && parent.scene != null) {
                windowAnchor = parent
            }
        }
        return windowAnchor?.takeIf { it.valid && it.scene != null && it !== mount }
    }

    private suspend fun sampleHmdPoseInStage(base: Entity, timeoutMs: Long): Pair<Vector3, Vector3>? {
        return try {
            val tracker = HMDTrackingProvider()
            try {
                tracker.start()
                withTimeoutOrNull(timeoutMs) {
                    val pose = tracker.dataFlow.first().hmdPose
                    val eye = base.convertPositionFrom(pose.position, null)
                    val forward =
                        base.convertRotationFrom(pose.rotation, null)
                            .rotateVector(Vector3(0f, 0f, -1f))
                    eye to forward
                }
            } finally {
                tracker.stop()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(SCENE_HOST_TAG, "HMD pose unavailable", error)
            null
        }
    }

    fun logAlignment(reason: String, obs: AlignmentObservation) {
        val winCenter =
            if (obs.winCenterX != null && obs.winCenterZ != null) {
                if (obs.winCenterY != null) {
                    String.format(Locale.US, "(%.3f,%.3f,%.3f)", obs.winCenterX, obs.winCenterY, obs.winCenterZ)
                } else {
                    String.format(Locale.US, "(%.3f,%.3f)", obs.winCenterX, obs.winCenterZ)
                }
            } else {
                "n/a"
            }
        val winYaw = obs.winYawDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "n/a"
        val originYawDeg = Math.toDegrees(obs.origin.yaw.toDouble()).toFloat()
        Log.i(
            SCENE_HOST_TAG,
            String.format(
                Locale.US,
                "align[%s] source=%s winCenter=%s winYawDeg=%s seatDist=%.2f origin=(%.3f,%.3f,%.3f,yaw=%.1fdeg)",
                reason,
                obs.source,
                winCenter,
                winYaw,
                obs.seatDistMeters,
                obs.origin.x,
                obs.origin.y,
                obs.origin.z,
                originYawDeg,
            ),
        )
    }

    /**
     * Aligns the Stage origin directly to the viewer's real HMD eye position aimed straight through
     * the player `WindowContainer` center (`eye -> windowCenter`) so the viewer ALWAYS sits at
     * exact `0.00 m` lateral center, exact eye height, and `0.00°` collinear with the bottom
     * control bar (even when the 2D window itself is yawed off-axis).
     *
     * HMD eye position is sampled ONLY when [sampleHmdSeatDistance] is true (entry & Recenter) to
     * refresh [cachedEyePos] and [cachedSeatDistanceMeters]; steady-state 120 ms window following
     * reuses [cachedEyePos] -> live `windowCenter` with zero HMD polling and zero micro-jitter.
     */
    suspend fun sampleWindowAlignedOrigin(
        sampleHmdSeatDistance: Boolean,
        reason: String = "sync",
        logOnSample: Boolean = true,
    ): AlignmentObservation? {
        if (closed) return null
        val base = stage.curtain.getParent() ?: return null
        val anchor = resolveLiveWindowAnchor() ?: return null
        val p0 = runCatching { anchor.convertPositionTo(Vector3(0f, 0f, 0f), base) }.getOrNull() ?: return null

        if (sampleHmdSeatDistance) {
            val sampledEye = sampleHmdPoseInStage(base, timeoutMs = if (reason == "entry") 150L else 100L)?.first
            if (sampledEye != null && sampledEye.x.isFinite() && sampledEye.y.isFinite() && sampledEye.z.isFinite()) {
                cachedEyePos = StageVec3(sampledEye.x, sampledEye.y, sampledEye.z)
            }
        }

        // Primary path: eye-centered, control-bar-collinear origin (0.00 m center + 0.00° bar alignment)
        val eye = cachedEyePos
        if (eye != null) {
            val eyeSample =
                computeEyeToWindowStageOriginSample(
                    eyeX = eye.x,
                    eyeY = eye.y,
                    eyeZ = eye.z,
                    windowX = p0.x,
                    windowY = p0.y,
                    windowZ = p0.z,
                )
            if (eyeSample != null) {
                if (sampleHmdSeatDistance) {
                    cachedSeatDistanceMeters = eyeSample.seatDistanceMeters
                }
                val obs =
                    AlignmentObservation(
                        source = "eye_window",
                        origin = eyeSample.origin,
                        winCenterX = p0.x,
                        winCenterY = p0.y,
                        winCenterZ = p0.z,
                        winYawDeg = Math.toDegrees(eyeSample.origin.yaw.toDouble()).toFloat(),
                        seatDistMeters = eyeSample.seatDistanceMeters,
                    )
                if (logOnSample) logAlignment(reason, obs)
                return obs
            }
        }

        // Fallback when HMD eye is unavailable or < 0.35 m from window: window-pose aligned + windowY eye height
        val rot = runCatching { anchor.convertRotationTo(Quat(0f, 0f, 0f, 1f), base) }.getOrNull()
        var rightVec = rot?.rotateVector(Vector3(1f, 0f, 0f))
        var fwdCheckVec = rot?.rotateVector(Vector3(0f, 0f, -1f))
        if (rightVec == null || !rightVec.x.isFinite() || !rightVec.z.isFinite() || hypot(rightVec.x, rightVec.z) < 1e-4f) {
            val pRight = runCatching { anchor.convertPositionTo(Vector3(1f, 0f, 0f), base) }.getOrNull()
            val pFwd = runCatching { anchor.convertPositionTo(Vector3(0f, 0f, -1f), base) }.getOrNull()
            rightVec = pRight?.let { Vector3(it.x - p0.x, it.y - p0.y, it.z - p0.z) }
            fwdCheckVec = pFwd?.let { Vector3(it.x - p0.x, it.y - p0.y, it.z - p0.z) }
        }
        val right = rightVec ?: return null

        val sample =
            computeWindowAlignedStageOriginSample(
                windowX = p0.x,
                windowZ = p0.z,
                rightX = right.x,
                rightZ = right.z,
                forwardCheckX = fwdCheckVec?.x ?: 0f,
                forwardCheckZ = fwdCheckVec?.z ?: 0f,
                eyeX = eye?.x,
                eyeZ = eye?.z,
                defaultSeatDistanceMeters = cachedSeatDistanceMeters,
            ) ?: return null
        if (sampleHmdSeatDistance) {
            cachedSeatDistanceMeters = sample.seatDistanceMeters
        }
        val fallbackOrigin = sample.origin.copy(y = if (p0.y.isFinite()) p0.y else 0f)
        val obs =
            AlignmentObservation(
                source = "window",
                origin = fallbackOrigin,
                winCenterX = p0.x,
                winCenterY = p0.y,
                winCenterZ = p0.z,
                winYawDeg = Math.toDegrees(fallbackOrigin.yaw.toDouble()).toFloat(),
                seatDistMeters = sample.seatDistanceMeters,
            )
        if (logOnSample) logAlignment(reason, obs)
        return obs
    }

    // Prefer eye-to-window alignment; fall back to HMD facing only if windowAnchor is unavailable.
    suspend fun sampleEntryOrigin(fallbackOrigin: StageOrigin? = null): StageOrigin {
        sampleWindowAlignedOrigin(sampleHmdSeatDistance = true, reason = "entry", logOnSample = true)
            ?.let { return it.origin }

        val base = stage.curtain.getParent()
        if (base != null) {
            val hmd = sampleHmdPoseInStage(base, timeoutMs = 150L)
            val hmdOrigin =
                hmd?.let { (eye, forward) ->
                    if (eye.x.isFinite() && eye.y.isFinite() && eye.z.isFinite()) {
                        cachedEyePos = StageVec3(eye.x, eye.y, eye.z)
                    }
                    computeStageOrigin(eye.x, eye.z, forward.x, forward.z)
                        ?.copy(y = if (eye.y.isFinite()) eye.y else 0f)
                }
            if (hmdOrigin != null) {
                logAlignment("entry", AlignmentObservation(source = "hmd", origin = hmdOrigin, seatDistMeters = cachedSeatDistanceMeters))
                return hmdOrigin
            }
            val center = runCatching { video.convertPositionTo(Vector3(0f, 0f, 0f), base) }.getOrNull()
            val dirOrigin =
                center?.let {
                    computeStageOrigin(0f, 0f, it.x, it.z)
                        ?.copy(y = if (it.y.isFinite()) it.y else 0f)
                }
            if (dirOrigin != null) {
                logAlignment(
                    "entry",
                    AlignmentObservation(
                        source = "fallback",
                        origin = dirOrigin,
                        winCenterX = center.x,
                        winCenterY = center.y,
                        winCenterZ = center.z,
                        seatDistMeters = cachedSeatDistanceMeters,
                    ),
                )
                return dirOrigin
            }
        }
        val resolved = fallbackOrigin ?: StageOrigin()
        logAlignment("entry", AlignmentObservation(source = "fallback", origin = resolved, seatDistMeters = cachedSeatDistanceMeters))
        return resolved
    }

    fun align(origin: StageOrigin) {
        if (closed) return
        currentOrigin = origin
        val half = origin.yaw * 0.5f
        reference?.stageTransform
            ?.setPosition(Vector3(origin.x, origin.y, origin.z))
            ?.setQuaternion(Quat(0f, sin(half), 0f, cos(half)))
        val originDist = kotlin.math.sqrt(origin.x * origin.x + origin.y * origin.y + origin.z * origin.z)
        val domeScale = (currentDomeRadius + originDist) / 12f
        for ((dome, baseScale) in domeScales) {
            if (dome.valid) {
                val safeScale = maxOf(domeScale, baseScale.x, baseScale.y, baseScale.z)
                dome.stageTransform.setScaleVector(Vector3(safeScale, safeScale, safeScale))
            }
        }
    }

    /**
     * Waits briefly (up to 10 VSync frames) if a freshly recreated `SpatialView` has not yet run
     * its post-layout `updateViewGlobalMatrix` so `windowAnchor` reports the real WindowContainer
     * world center (`y > 0.4 m` and `hypot(x, z) > 0.5 m`) instead of the uninitialized `(0, 0, -0.256)`
     * default. Returns in 0 frames when `windowAnchor` is already laid out.
     */
    suspend fun awaitWindowAnchorPoseReady(maxFrames: Int = 10) {
        val base = stage.curtain.getParent() ?: return
        repeat(maxFrames) {
            if (closed) return
            val anchor = resolveLiveWindowAnchor()
            val p = anchor?.let { runCatching { it.convertPositionTo(Vector3(0f, 0f, 0f), base) }.getOrNull() }
            if (
                p != null &&
                    p.x.isFinite() &&
                    p.y.isFinite() &&
                    p.z.isFinite() &&
                    p.y > 0.4f &&
                    hypot(p.x, p.z) > 0.5f
            ) {
                return
            }
            withFrameNanos {}
        }
    }

    fun enter(
        placement: StageScreenPlacement,
        meshWidth: Float,
        origin: StageOrigin,
        animateEnter: Boolean = true,
        initialBackdropSealed: Boolean = false,
    ) {
        check(!closed && video.valid && stage.curtain.scene != null)
        check(meshWidth.isFinite() && meshWidth > 0f)
        lastMeshWidth = meshWidth
        val targetRoomHeight = (placement.ceilingY - placement.floorY).coerceAtLeast(1f)
        logicalScreenWidth = SpringAxisState(placement.screenWidth, 0f)
        logicalRoomHeight = SpringAxisState(targetRoomHeight, 0f)
        currentDomeRadius = placement.domeRadius
        opaqueBackdropSealed = initialBackdropSealed
        sceneryReady = false
        exiting = false

        // Sample the settled WindowContainer anchor pose in aligned reference space BEFORE
        // reparenting videoEntity so Enter Glide takes off from exact eye-level (0 px jump), even
        // when videoEntity started `enabled = false` inside a freshly rebuilt SpatialView!
        windowVideoLocalOffset = runCatching { video.stageTransform.position }.getOrDefault(Vector3(0f, 0f, 0f))
        val startWindowPose =
            if (animateEnter) {
                val anchor = resolveLiveWindowAnchor() ?: runCatching { video.getParent() }.getOrNull()?.takeIf { it.valid && it.scene != null }
                anchor?.let { sampleEntityPoseInReference(it, windowVideoLocalOffset, origin) }
                    ?: sampleEntityPoseInReference(video, Vector3(0f, 0f, 0f), origin)
                    ?: fallbackWindowPoseInReference()
            } else {
                null
            }

        val frame = Entity()
        reference = frame
        stage.content.addEntity(frame)

        // Record original backdrop dome scales before align() expands them past the furthest corner.
        for (dome in listOf(stage.curtain, stage.seal)) {
            val transform = dome.stageTransform
            domeScales[dome] = transform.scaleVector
        }
        align(origin)

        val root = Entity()
        pivot = root
        check(frame.addChild(root))
        pivotX = SpringAxisState(placement.screenX, 0f)
        pivotFloorY = SpringAxisState(placement.floorY, 0f)
        pivotScreenZ = SpringAxisState(placement.screenZ, 0f)
        applyPivotTransform()

        val anchor = Entity()
        mount = anchor
        check(root.addChild(anchor))
        val targetScale = (placement.screenWidth / meshWidth).also { check(it.isFinite() && it > 0f) }
        if (animateEnter && startWindowPose != null) {
            mountX = SpringAxisState(startWindowPose.position.x - placement.screenX, 0f)
            mountY = SpringAxisState(startWindowPose.position.y - placement.floorY, 0f)
            mountZ = SpringAxisState(startWindowPose.position.z - placement.screenZ, 0f)
            mountScale = SpringAxisState(1f, 0f)
            curMountRot = startWindowPose.rotation
            updateInitialEnterSettled(false)
            applySceneryAlpha(0f)
        } else {
            mountX = SpringAxisState(0f, 0f)
            mountY = SpringAxisState(placement.screenY - placement.floorY, 0f)
            mountZ = SpringAxisState(0f, 0f)
            mountScale = SpringAxisState(targetScale, 0f)
            curMountRot = StageQuat.Identity
            updateInitialEnterSettled(true)
            applySceneryAlpha(1f)
        }
        applyMountTransform()
        reportLogicalRoomGeometry(placement.screenWidth, targetRoomHeight, force = true)

        for (panel in panels) {
            check(panel.valid && panel in window.entities)
            val parent = checkNotNull(panel.getParent())
            check(parent.valid && parent.scene != null)
            if (panel === video) windowAnchor = parent
            originalParents[panel] = parent
            panel.enabled = false
            check(panel.setParent(anchor)) { "Cannot attach video entity to Stage scene" }
        }
    }

    fun reveal() {
        if (!closed) panels.forEach { it.enabled = true }
    }

    suspend fun swapScenery(
        nextPresenter: StageScenePresenter,
        placement: StageScreenPlacement,
        params: Map<String, String>,
        dynamicLighting: Boolean,
    ) {
        if (closed) return
        if (placement.domeRadius > currentDomeRadius) {
            currentDomeRadius = placement.domeRadius
            align(currentOrigin)
        }
        val next = Entity()
        var nextHandle: AutoCloseable? = null
        try {
            next.enabled = false
            check(checkNotNull(pivot).addChild(next))
            next.stageTransform.setPosition(Vector3(-placement.screenX, -placement.floorY, -placement.screenZ))
            val mountAlpha = if (!hasCompletedInitialEnter) 0f else sceneryVisibilityAlpha
            nextPresenter.setSceneryVisibilityAlpha(
                alpha = mountAlpha,
                opaqueBackdropSealed = opaqueBackdropSealed && !exiting,
            )
            nextHandle =
                nextPresenter.mountScenery(
                    sceneryParent = next,
                    placement = placement,
                    params = params,
                    dynamicLighting = dynamicLighting,
                )
            // Always match logical target cinema width & height (NEVER transient mountScale * meshWidth!)
            val targetRoomHeight = (placement.ceilingY - placement.floorY).coerceAtLeast(1f)
            nextPresenter.onRoomGeometryChanged(placement.screenWidth, targetRoomHeight)
            nextPresenter.setSceneryVisibilityAlpha(
                alpha = mountAlpha,
                opaqueBackdropSealed = opaqueBackdropSealed && !exiting,
            )
            next.enabled = true
        } catch (error: Exception) {
            runCatching { next.destroy() }
            runCatching { nextHandle?.close() }
            throw error
        }
        val oldEntity = scenery
        val oldHandle = sceneryHandle
        val oldPresenter = presenter
        presenter = nextPresenter
        scenery = next
        sceneryHandle = nextHandle
        val targetRoomHeight = (placement.ceilingY - placement.floorY).coerceAtLeast(1f)
        lastReportedLogicalScreenWidth = placement.screenWidth
        lastReportedLogicalRoomHeight = targetRoomHeight
        sceneryReady = true
        // Destroy old ECS entities BEFORE closing their GPU meshes/materials/textures.
        runCatching { oldEntity?.destroy() }
        runCatching { oldHandle?.close() }
        if (oldPresenter !== nextPresenter) {
            runCatching { oldPresenter.closeScenery() }
        }
        // If a heavy external .glb finished loading AFTER the enter glide already landed, smoothly
        // fade its illumination in from 0 -> 1 instead of snapping bright!
        if (hasCompletedInitialEnter && !exiting && sceneryVisibilityAlpha < 0.99f && !closed) {
            val startAlpha = sceneryVisibilityAlpha
            var ramp = SpringAxisState(0f, 0f)
            var lastNanos = 0L
            var elapsed = 0f
            val fadeDur = 0.36f
            while (!closed && !exiting) {
                val nowNanos = withFrameNanos { it }
                val dt =
                    if (lastNanos == 0L) STAGE_SPRING_FIRST_FRAME_DT_SEC
                    else ((nowNanos - lastNanos) * 1e-9).toFloat().coerceIn(0f, STAGE_SPRING_MAX_DT_SEC)
                lastNanos = nowNanos
                elapsed += dt
                ramp = stepCriticallyDampedSpring(ramp, 1f, fadeDur, dt)
                val a = startAlpha + (1f - startAlpha) * stageSmoothstep(0f, 1f, ramp.value.coerceIn(0f, 1f))
                applySceneryAlpha(a)
                if (elapsed >= fadeDur * STAGE_SPRING_MAX_ELAPSED_FACTOR || a >= 0.995f) {
                    applySceneryAlpha(1f)
                    break
                }
            }
        }
    }

    /**
     * 90 Hz Choreographer VSync (`withFrameNanos`) analytical critically damped spring glide:
     * - Unified parallel Enter / mid-exit re-enter glide (`0.62 s`, ~720–780 ms settle): flies
     *   `mount` from the near window to the giant screen while holding scenery at `0f` until
     *   `sceneryReady == true` and then monotonically blooming additive light `0.0 -> 1.0`.
     * - Seat / floor / box / aspect glides (`0.82 s` near, `1.10 s` > 6.5m): preserves real-time
     *   velocities across rapid clicks with relative scale convergence and zero overshoot.
     */
    suspend fun glideTo(placement: StageScreenPlacement, meshWidth: Float) {
        if (closed) return
        exiting = false
        check(meshWidth.isFinite() && meshWidth > 0f)
        if (placement.domeRadius > currentDomeRadius) {
            currentDomeRadius = placement.domeRadius
            align(currentOrigin)
        }
        // Keep physical screen scale invariant if meshWidth changed while mid-flight
        if (abs(meshWidth - lastMeshWidth) > 1e-4f && lastMeshWidth > 0f) {
            val ratio = lastMeshWidth / meshWidth
            mountScale = SpringAxisState(mountScale.value * ratio, mountScale.velocity * ratio)
        }
        lastMeshWidth = meshWidth

        val targetScale = (placement.screenWidth / meshWidth).also { check(it.isFinite() && it > 0f) }
        val targetRoomHeight = (placement.ceilingY - placement.floorY).coerceAtLeast(1f)
        val targetMountX = 0f
        val targetMountY = placement.screenY - placement.floorY
        val targetMountZ = 0f
        val targetMountRot = StageQuat.Identity

        val isEnterGlide =
            !hasCompletedInitialEnter ||
                abs(mountX.value) > 0.02f ||
                abs(mountZ.value) > 0.02f ||
                stageQuatAngleRad(curMountRot, targetMountRot) > 0.01f ||
                sceneryVisibilityAlpha < 0.99f

        if (isEnterGlide) {
            // Keep scenery strips & ceiling height locked to target theater dimensions from Frame 0 (no accordion!)
            logicalScreenWidth = SpringAxisState(placement.screenWidth, 0f)
            logicalRoomHeight = SpringAxisState(targetRoomHeight, 0f)
            reportLogicalRoomGeometry(placement.screenWidth, targetRoomHeight)
        }

        val alreadySettled =
            !isEnterGlide &&
                isSpringAxisSettled(pivotX, placement.screenX) &&
                isSpringAxisSettled(pivotFloorY, placement.floorY) &&
                isSpringAxisSettled(pivotScreenZ, placement.screenZ) &&
                isSpringAxisSettled(mountX, targetMountX) &&
                isSpringAxisSettled(mountY, targetMountY) &&
                isSpringAxisSettled(mountZ, targetMountZ) &&
                isScaleAxisSettled(mountScale, targetScale) &&
                isSpringAxisSettled(logicalScreenWidth, placement.screenWidth) &&
                isSpringAxisSettled(logicalRoomHeight, targetRoomHeight) &&
                stageQuatAngleRad(curMountRot, targetMountRot) <= STAGE_SETTLE_ROT_EPS_RAD
        if (alreadySettled) {
            pivotX = SpringAxisState(placement.screenX, 0f)
            pivotFloorY = SpringAxisState(placement.floorY, 0f)
            pivotScreenZ = SpringAxisState(placement.screenZ, 0f)
            mountX = SpringAxisState(targetMountX, 0f)
            mountY = SpringAxisState(targetMountY, 0f)
            mountZ = SpringAxisState(targetMountZ, 0f)
            mountScale = SpringAxisState(targetScale, 0f)
            logicalScreenWidth = SpringAxisState(placement.screenWidth, 0f)
            logicalRoomHeight = SpringAxisState(targetRoomHeight, 0f)
            curMountRot = targetMountRot
            applyPivotTransform()
            applyMountTransform()
            reportLogicalRoomGeometry(placement.screenWidth, targetRoomHeight)
            if (sceneryReady) applySceneryAlpha(1f)
            return
        }

        val currentPlacement =
            placement.copy(
                screenX = pivotX.value,
                floorY = pivotFloorY.value,
                screenZ = pivotScreenZ.value,
            )
        val durationSec =
            if (isEnterGlide) STAGE_ENTER_DURATION_SEC
            else resolveStageSeatTransitionDurationSec(currentPlacement, placement)
        val kind = if (isEnterGlide) "enter" else "seat"

        val startWorldPos = StageVec3(pivotX.value + mountX.value, pivotFloorY.value + mountY.value, pivotScreenZ.value + mountZ.value)
        val targetWorldPos = StageVec3(placement.screenX, placement.screenY, placement.screenZ)
        val startScale = mountScale.value
        val rotStart = curMountRot.normalized()
        var rotProgress = SpringAxisState(0f, 0f)
        val startAlpha = if (sceneryReady) sceneryVisibilityAlpha else 0f
        var progressSpring = SpringAxisState(0f, 0f)
        var sceneryRampSpring = SpringAxisState(0f, 0f)
        var bloomAlpha = startAlpha

        val startWallMs = SystemClock.elapsedRealtime()
        Log.i(
            SCENE_HOST_TAG,
            String.format(
                Locale.US,
                "transition[%s] start from=(%.2f,%.2f,%.2f,s=%.2f,roomH=%.2f) to=(%.2f,%.2f,%.2f,s=%.2f,roomH=%.2f) dur=%dms",
                kind,
                startWorldPos.x,
                startWorldPos.y,
                startWorldPos.z,
                startScale,
                logicalRoomHeight.value,
                targetWorldPos.x,
                targetWorldPos.y,
                targetWorldPos.z,
                targetScale,
                targetRoomHeight,
                (durationSec * 1000f).toInt(),
            ),
        )

        var lastNanos = 0L
        var frames = 0
        var elapsedSec = 0f
        var interrupted = true
        val maxElapsedSec = durationSec * STAGE_SPRING_MAX_ELAPSED_FACTOR
        try {
            while (!closed) {
                val frameNanos = withFrameNanos { it }
                val dtSec =
                    if (lastNanos == 0L) {
                        STAGE_SPRING_FIRST_FRAME_DT_SEC
                    } else {
                        ((frameNanos - lastNanos) * 1e-9).toFloat().coerceIn(0f, STAGE_SPRING_MAX_DT_SEC)
                    }
                lastNanos = frameNanos
                frames++
                elapsedSec += dtSec

                pivotX = stepCriticallyDampedSpring(pivotX, placement.screenX, durationSec, dtSec)
                pivotFloorY = stepCriticallyDampedSpring(pivotFloorY, placement.floorY, durationSec, dtSec)
                pivotScreenZ = stepCriticallyDampedSpring(pivotScreenZ, placement.screenZ, durationSec, dtSec)

                mountX = stepCriticallyDampedSpring(mountX, targetMountX, durationSec, dtSec)
                mountY = stepCriticallyDampedSpring(mountY, targetMountY, durationSec, dtSec)
                mountZ = stepCriticallyDampedSpring(mountZ, targetMountZ, durationSec, dtSec)
                mountScale = stepCriticallyDampedSpring(mountScale, targetScale, durationSec, dtSec)

                rotProgress = stepCriticallyDampedSpring(rotProgress, 1f, durationSec, dtSec)
                curMountRot = slerpStageQuat(rotStart, targetMountRot, rotProgress.value.coerceIn(0f, 1f))

                if (!isEnterGlide) {
                    // Smoothly spring logical screen width & room ceiling height for in-theater aspect,
                    // hall switches, or above-screen danmaku clearance lift/lower!
                    logicalScreenWidth =
                        stepCriticallyDampedSpring(logicalScreenWidth, placement.screenWidth, durationSec, dtSec)
                    logicalRoomHeight =
                        stepCriticallyDampedSpring(logicalRoomHeight, targetRoomHeight, durationSec, dtSec)
                    reportLogicalRoomGeometry(logicalScreenWidth.value, logicalRoomHeight.value)
                } else {
                    progressSpring = stepCriticallyDampedSpring(progressSpring, 1f, durationSec, dtSec)
                    if (!sceneryReady) {
                        applySceneryAlpha(0f)
                    } else {
                        sceneryRampSpring = stepCriticallyDampedSpring(sceneryRampSpring, 1f, 0.36f, dtSec)
                        val enterCurve = computeEnterSceneryAlpha(progressSpring.value.coerceIn(0f, 1f))
                        val rampCurve = stageSmoothstep(0f, 1f, sceneryRampSpring.value.coerceIn(0f, 1f))
                        val targetAlpha = startAlpha + (1f - startAlpha) * minOf(enterCurve, rampCurve)
                        bloomAlpha = maxOf(bloomAlpha, targetAlpha).coerceIn(0f, 1f)
                        applySceneryAlpha(bloomAlpha)
                    }
                }

                applyPivotTransform()
                applyMountTransform()

                val transformSettled =
                    elapsedSec >= maxElapsedSec ||
                        (isSpringAxisSettled(pivotX, placement.screenX) &&
                            isSpringAxisSettled(pivotFloorY, placement.floorY) &&
                            isSpringAxisSettled(pivotScreenZ, placement.screenZ) &&
                            isSpringAxisSettled(mountX, targetMountX) &&
                            isSpringAxisSettled(mountY, targetMountY) &&
                            isSpringAxisSettled(mountZ, targetMountZ) &&
                            isScaleAxisSettled(mountScale, targetScale) &&
                            (isEnterGlide ||
                                (isSpringAxisSettled(logicalScreenWidth, placement.screenWidth) &&
                                    isSpringAxisSettled(logicalRoomHeight, targetRoomHeight))) &&
                            stageQuatAngleRad(curMountRot, targetMountRot) <= STAGE_SETTLE_ROT_EPS_RAD)
                if (transformSettled) {
                    pivotX = SpringAxisState(placement.screenX, 0f)
                    pivotFloorY = SpringAxisState(placement.floorY, 0f)
                    pivotScreenZ = SpringAxisState(placement.screenZ, 0f)
                    mountX = SpringAxisState(targetMountX, 0f)
                    mountY = SpringAxisState(targetMountY, 0f)
                    mountZ = SpringAxisState(targetMountZ, 0f)
                    mountScale = SpringAxisState(targetScale, 0f)
                    logicalScreenWidth = SpringAxisState(placement.screenWidth, 0f)
                    logicalRoomHeight = SpringAxisState(targetRoomHeight, 0f)
                    curMountRot = targetMountRot
                    applyPivotTransform()
                    applyMountTransform()
                    reportLogicalRoomGeometry(placement.screenWidth, targetRoomHeight)
                    updateInitialEnterSettled(true)
                    if (sceneryReady) {
                        applySceneryAlpha(1f)
                    } else {
                        applySceneryAlpha(0f)
                    }
                    interrupted = false
                    break
                }
            }
        } finally {
            val endPos = StageVec3(pivotX.value + mountX.value, pivotFloorY.value + mountY.value, pivotScreenZ.value + mountZ.value)
            Log.i(
                SCENE_HOST_TAG,
                String.format(
                    Locale.US,
                    "transition[%s] end ms=%d frames=%d pos=(%.2f,%.2f,%.2f) scale=%.2f roomH=%.2f alpha=%.2f interrupted=%s",
                    kind,
                    SystemClock.elapsedRealtime() - startWallMs,
                    frames,
                    endPos.x,
                    endPos.y,
                    endPos.z,
                    mountScale.value,
                    logicalRoomHeight.value,
                    sceneryVisibilityAlpha,
                    interrupted,
                ),
            )
        }
    }

    /**
     * Smoothly glides `mount` back to `windowAnchor`'s live pose (`0.46 s` critically damped spring,
     * settling ~520–600 ms well before the `680 ms` curtain opens and `950 ms` await timeout).
     * Immediately drops `opaqueBackdropSealed` on Frame 0 so opaque backing slabs vanish before
     * passthrough/dimmed opens while additive reflections smoothly fade `1 -> 0` at full theater width.
     */
    suspend fun glideExitToWindow(): Boolean {
        if (closed) return false
        exiting = true
        updateInitialEnterSettled(false)
        // Immediately drop opaque black backing slabs on Frame 0 while keeping additive reflections alive to fade!
        applySceneryAlpha(sceneryVisibilityAlpha)

        // Transfer any residual pivot velocity into mount velocity so exiting mid-seat-slide keeps
        // world-space screen momentum 100% continuous while pivot stays anchored steady.
        mountX = SpringAxisState(mountX.value, mountX.velocity + pivotX.velocity)
        mountY = SpringAxisState(mountY.value, mountY.velocity + pivotFloorY.velocity)
        mountZ = SpringAxisState(mountZ.value, mountZ.velocity + pivotScreenZ.velocity)
        pivotX = SpringAxisState(pivotX.value, 0f)
        pivotFloorY = SpringAxisState(pivotFloorY.value, 0f)
        pivotScreenZ = SpringAxisState(pivotScreenZ.value, 0f)

        val liveAnchor = resolveLiveWindowAnchor()
        val targetWindowPose =
            liveAnchor?.let { sampleEntityPoseInReference(it, windowVideoLocalOffset, currentOrigin) }
                ?: fallbackWindowPoseInReference()
        val targetMountX = targetWindowPose.position.x - pivotX.value
        val targetMountY = targetWindowPose.position.y - pivotFloorY.value
        val targetMountZ = targetWindowPose.position.z - pivotScreenZ.value
        val targetMountRot = targetWindowPose.rotation.normalized()
        val targetScale = 1f

        val durationSec = STAGE_EXIT_DURATION_SEC
        val startWorldPos = StageVec3(pivotX.value + mountX.value, pivotFloorY.value + mountY.value, pivotScreenZ.value + mountZ.value)
        val startScale = mountScale.value
        val rotStart = curMountRot.normalized()
        var rotProgress = SpringAxisState(0f, 0f)
        val startAlpha = sceneryVisibilityAlpha
        var fadeProgress = SpringAxisState(0f, 0f)

        val startWallMs = SystemClock.elapsedRealtime()
        Log.i(
            SCENE_HOST_TAG,
            String.format(
                Locale.US,
                "transition[exit] start from=(%.2f,%.2f,%.2f,s=%.2f) to=(%.2f,%.2f,%.2f,s=1.00) dur=%dms",
                startWorldPos.x,
                startWorldPos.y,
                startWorldPos.z,
                startScale,
                targetWindowPose.position.x,
                targetWindowPose.position.y,
                targetWindowPose.position.z,
                (durationSec * 1000f).toInt(),
            ),
        )

        var lastNanos = 0L
        var frames = 0
        var elapsedSec = 0f
        var interrupted = true
        val maxElapsedSec = durationSec * STAGE_SPRING_MAX_ELAPSED_FACTOR
        try {
            while (!closed) {
                val frameNanos = withFrameNanos { it }
                val dtSec =
                    if (lastNanos == 0L) {
                        STAGE_SPRING_FIRST_FRAME_DT_SEC
                    } else {
                        ((frameNanos - lastNanos) * 1e-9).toFloat().coerceIn(0f, STAGE_SPRING_MAX_DT_SEC)
                    }
                lastNanos = frameNanos
                frames++
                elapsedSec += dtSec

                mountX = stepCriticallyDampedSpring(mountX, targetMountX, durationSec, dtSec)
                mountY = stepCriticallyDampedSpring(mountY, targetMountY, durationSec, dtSec)
                mountZ = stepCriticallyDampedSpring(mountZ, targetMountZ, durationSec, dtSec)
                mountScale = stepCriticallyDampedSpring(mountScale, targetScale, durationSec, dtSec)
                rotProgress = stepCriticallyDampedSpring(rotProgress, 1f, durationSec, dtSec)
                curMountRot = slerpStageQuat(rotStart, targetMountRot, rotProgress.value.coerceIn(0f, 1f))

                fadeProgress = stepCriticallyDampedSpring(fadeProgress, 1f, durationSec, dtSec)
                applySceneryAlpha(startAlpha * computeExitSceneryAlpha(fadeProgress.value.coerceIn(0f, 1f)))
                applyMountTransform()

                val settled =
                    elapsedSec >= maxElapsedSec ||
                        (isSpringAxisSettled(mountX, targetMountX) &&
                            isSpringAxisSettled(mountY, targetMountY) &&
                            isSpringAxisSettled(mountZ, targetMountZ) &&
                            isScaleAxisSettled(mountScale, targetScale) &&
                            stageQuatAngleRad(curMountRot, targetMountRot) <= STAGE_SETTLE_ROT_EPS_RAD)
                if (settled) {
                    mountX = SpringAxisState(targetMountX, 0f)
                    mountY = SpringAxisState(targetMountY, 0f)
                    mountZ = SpringAxisState(targetMountZ, 0f)
                    mountScale = SpringAxisState(targetScale, 0f)
                    curMountRot = targetMountRot
                    applySceneryAlpha(0f)
                    applyMountTransform()
                    interrupted = false
                    return true
                }
            }
            return false
        } finally {
            val endPos = StageVec3(pivotX.value + mountX.value, pivotFloorY.value + mountY.value, pivotScreenZ.value + mountZ.value)
            Log.i(
                SCENE_HOST_TAG,
                String.format(
                    Locale.US,
                    "transition[exit] end ms=%d frames=%d pos=(%.2f,%.2f,%.2f) scale=%.2f alpha=%.2f interrupted=%s",
                    SystemClock.elapsedRealtime() - startWallMs,
                    frames,
                    endPos.x,
                    endPos.y,
                    endPos.z,
                    mountScale.value,
                    sceneryVisibilityAlpha,
                    interrupted,
                ),
            )
        }
    }

    fun isAttached(placement: StageScreenPlacement, meshWidth: Float): Boolean {
        val anchor = mount ?: return false
        val root = reference ?: return false
        if (
            closed ||
                anchor.scene == null ||
                anchor.scene !== stage.curtain.scene ||
                panels.any { !it.valid || it.getParent() !== anchor || it.scene !== anchor.scene }
        ) {
            return false
        }
        val expectedCenter =
            StageVec3(
                pivotX.value + mountX.value,
                pivotFloorY.value + mountY.value,
                pivotScreenZ.value + mountZ.value,
            )
        val localHalfW = meshWidth * 0.5f
        val localHalfH = meshWidth * (placement.screenHeight / placement.screenWidth) * 0.5f
        val curScale = mountScale.value.coerceAtLeast(0.05f)
        val expectedCorner =
            expectedCenter + curMountRot.normalized().rotate(StageVec3(localHalfW * curScale, localHalfH * curScale, 0f))

        val center = video.convertPositionTo(Vector3(0f, 0f, 0f), root)
        val corner = video.convertPositionTo(Vector3(localHalfW, localHalfH, 0f), root)
        val cornerErr = StageVec3(corner.x, corner.y, corner.z).distanceTo(expectedCorner)
        return abs(center.x - expectedCenter.x) < 0.08f &&
            abs(center.y - expectedCenter.y) < 0.08f &&
            abs(center.z - expectedCenter.z) < 0.08f &&
            cornerErr < 0.12f
    }

    fun placeCaptions(panel: Entity, scale: Float, zMeters: Float): Boolean {
        val anchor = checkNotNull(mount)
        if (panel.getParent() !== anchor) check(panel.setParent(anchor))
        panel.stageTransform
            .setScaleVector(Vector3(scale, scale, 1f))
            .setPosition(Vector3(0f, 0f, zMeters))
        return panel.valid && panel.getParent() === anchor && panel.scene === anchor.scene
    }

    fun placeDanmaku(panel: Entity, scale: Float, strip: StageDanmakuStripLayout): Boolean {
        val root = checkNotNull(pivot)
        if (panel.getParent() !== root) check(panel.setParent(root))
        overhead = panel
        val half = Math.toRadians(strip.tiltDegrees.toDouble()).toFloat() * 0.5f
        panel.stageTransform
            .setScaleVector(Vector3(scale, scale, 1f))
            .setPosition(Vector3(0f, strip.y, strip.z))
            .setQuaternion(Quat(sin(half), 0f, 0f, cos(half)))
        return panel.valid && panel.getParent() === root && panel.scene === root.scene
    }

    private fun restore(panel: Entity, parent: Entity, keepVisible: Boolean) {
        if (!panel.valid || panel.getParent()?.let { it !== mount && it !== parent } == true) return
        if (!keepVisible) panel.enabled = false
        val restored = runCatching { parent.valid && panel.setParent(parent) }.getOrDefault(false)
        if (restored) {
            if (keepVisible) panel.enabled = true
        } else {
            runCatching {
                window.addEntity(panel)
                if (keepVisible) panel.enabled = true
            }.onFailure { Log.w(SCENE_HOST_TAG, "Window entity restore failed", it) }
        }
    }

    fun close(keepPanelsVisible: Boolean = false) {
        if (closed) return
        closed = true
        // Never recursively destroy borrowed video/vignette entities during Stage/Screen teardown races.
        overhead?.let { panel ->
            runCatching { if (panel.valid && panel.getParent() === pivot) panel.removeFromParent() }
        }
        mount?.let { anchor ->
            for ((panel, parent) in originalParents) {
                runCatching { restore(panel, parent, keepVisible = keepPanelsVisible) }
                    .onFailure { Log.w(SCENE_HOST_TAG, "Window entity restore failed", it) }
            }
            runCatching { anchor.removeFromParent() }
            runCatching { anchor.destroy(recursively = false) }
        }
        reference?.let { root ->
            runCatching { stage.content.removeEntity(root) }
            runCatching { root.destroy() }
        }
        scenery = null
        runCatching { sceneryHandle?.close() }
        sceneryHandle = null
        runCatching { presenter.closeScenery() }
        for ((dome, scale) in domeScales) {
            runCatching { if (dome.valid) dome.stageTransform.setScaleVector(scale) }
        }
    }
}

/**
 * Unified Stage overlay panel specification mounted inside `CinemaEnvironmentStage`'s `SpatialView`.
 */
internal class StageOverlayPanel(
    val content: AttachmentPanelBuilder.() -> Unit,
    val place: (SpatialViewAttachments) -> Unit,
)

/**
 * Process-wide Stage scene host bridging PureVideo's single Mixed Stage (`CINEMA_DIM_STAGE_ID`),
 * the transparent player WindowContainer, and whichever Stage-owning [dev.njzy.purevideo.core.scene.CinemaScenePlugin]
 * is currently active (e.g. `builtin.grand_cinema` or future M3 `.pvscene.zip` plugins).
 */
internal object CinemaSceneHost {
    private data class Layout(
        val placement: StageScreenPlacement,
        val meshWidth: Float,
        val cropTop: Float,
        val cropBottom: Float,
    )

    private data class ActivePresentation(
        val sceneId: String,
        val bridge: StageVideoBridge,
        val session: Session,
        val layout: Layout,
    )

    private var stage by mutableStateOf<StageHostHandle?>(null)
    private var stageBackdropSealed by mutableStateOf(false)
    private var activePresentation by mutableStateOf<ActivePresentation?>(null)
    private var transitionStateTick by mutableIntStateOf(0)
    private var captionFallback by mutableStateOf<StageVideoBridge?>(null)
    private var danmakuFallback by mutableStateOf<StageVideoBridge?>(null)
    private val coordinator =
        StageTransitionCoordinator<Session, StageVideoBridge>(
            onStateChanged = { transitionStateTick++ },
        )
    internal var recenterSeq by mutableIntStateOf(0)
        private set

    val isExiting: Boolean
        get() {
            transitionStateTick
            return coordinator.isExiting
        }

    internal fun notifyRecenter(container: String) {
        recenterSeq += 1
        Log.i(SCENE_HOST_TAG, "onRecenter container=$container seq=$recenterSeq active=${activePresentation != null}")
    }

    fun isAwaitingStageScene(a: Session?): Boolean {
        transitionStateTick
        return a?.resolvedScene?.ownsScreenGeometry == true && stage != null
    }

    /**
     * Returns `true` whenever [a] is entering, presenting, OR smoothly gliding out of a Stage
     * theater so `Screen.kt` keeps `videoEntity` and `CinemaSceneHost.Present` alive without
     * rebuilding surfaces until the Exit Glide lands cleanly in `WindowContainer`.
     */
    fun isHoldingStage(a: Session?): Boolean {
        transitionStateTick
        return coordinator.isHoldingStage(
            session = a,
            hasStageHandle = stage != null,
            wantsStageScene = a?.resolvedScene?.ownsScreenGeometry == true,
        )
    }

    /**
     * Suspends until any active/pending Exit Glide returns `videoEntity` to `WindowContainer`
     * (returns immediately in 0 ms if no Stage theater is active).
     */
    suspend fun awaitExitComplete(timeoutMs: Long = STAGE_EXIT_AWAIT_TIMEOUT_MS): Boolean {
        val settled = coordinator.awaitExitComplete(timeoutMs)
        if (!settled) {
            Log.w(SCENE_HOST_TAG, "awaitExitComplete timed out after ${timeoutMs}ms; forcing bridge release")
            val stale = coordinator.exitingBridge ?: coordinator.activeBridge ?: coordinator.borrowing
            if (stale != null) leave(stale, keepPanelsVisible = true)
        }
        return settled
    }

    /**
     * Suppresses near-window captions whenever a Stage-owning scene is mounting, mounted, or
     * gliding back to the window, falling back automatically ONLY if Stage `AttachmentPanel` fails.
     */
    fun useWindowCaptions(a: Session): Boolean =
        !isHoldingStage(a) ||
            (captionFallback != null && activePresentation?.bridge === captionFallback)

    fun useWindowDanmaku(a: Session): Boolean =
        !isHoldingStage(a) ||
            (danmakuFallback != null && activePresentation?.bridge === danmakuFallback)

    @Composable
    fun rememberStageHost(
        stageHostReady: Boolean,
        stageBackdropSealed: Boolean = stageHostReady,
    ): (SpatialViewContent, Entity, Entity) -> Unit {
        var host by remember { mutableStateOf<StageHostHandle?>(null) }
        val ready = host
        transitionStateTick
        SideEffect {
            val effectiveSealed = ready != null && stageBackdropSealed && !coordinator.isExiting
            if (this.stageBackdropSealed != effectiveSealed) {
                this.stageBackdropSealed = effectiveSealed
            }
            activePresentation?.bridge?.setBackdropSealed(effectiveSealed)
        }
        val keepAlive =
            coordinator.shouldKeepStageHost(
                stageBackdropReady = stageHostReady,
                targetMode = CinemaEnvironmentState.target.mode,
            )
        if (ready != null && keepAlive) {
            val recenter = LocalSpatialContainerRecenterManager.current
            DisposableEffect(ready, recenter) {
                stage = ready
                val listener =
                    object : SpatialContainerRecenterListener {
                        override fun onRecenter() {
                            if (activePresentation?.bridge?.stage === ready || coordinator.borrowing?.stage === ready) {
                                notifyRecenter("stage")
                            }
                        }
                    }
                recenter.register(listener)
                onDispose {
                    recenter.unregister(listener)
                    if (stage === ready) {
                        stage = null
                        this@CinemaSceneHost.stageBackdropSealed = false
                    }
                    val live =
                        coordinator.exitingBridge?.takeIf { it.stage === ready }
                            ?: coordinator.activeBridge?.takeIf { it.stage === ready }
                            ?: coordinator.borrowing?.takeIf { it.stage === ready }
                    live?.let { leave(it) }
                }
            }
        }
        return remember { { content, curtain, seal -> host = StageHostHandle(content, curtain, seal) } }
    }

    private fun leave(bridge: StageVideoBridge, keepPanelsVisible: Boolean = false) {
        if (activePresentation?.bridge === bridge) activePresentation = null
        if (captionFallback === bridge) captionFallback = null
        if (danmakuFallback === bridge) danmakuFallback = null
        coordinator.releaseBridge(bridge)
        bridge.close(keepPanelsVisible = keepPanelsVisible)
    }

    @Composable
    fun Present(
        session: Session,
        resolvedScene: ResolvedCinemaSceneState,
        window: SpatialViewContent,
        video: Entity,
        vignette: Entity?,
        width: Float,
        height: Float,
        cropTop: Float,
        cropBottom: Float,
        aiStereo: Boolean,
    ) {
        val host = stage ?: return
        if (width <= 0f || height <= 0f) return
        val wantsStage = resolvedScene.ownsScreenGeometry
        val requestedPresenter =
            remember(resolvedScene.sceneId, resolvedScene.plugin, wantsStage) {
                if (!wantsStage) {
                    null
                } else {
                    val plugin = resolvedScene.plugin
                    if (plugin is DeclarativeGlbScenePlugin) {
                        GlbStageScenePresenter(
                            manifest = plugin.manifest,
                            modelSource = plugin.modelSource,
                            lightingOverrideProvider = { session.directorLightingOverride },
                        )
                    } else {
                        plugin.createStagePresenter()
                    }
                }
            }
        var lastPresenter by remember(host, window, video, vignette) { mutableStateOf<StageScenePresenter?>(null) }
        if (requestedPresenter != null && lastPresenter !== requestedPresenter) {
            lastPresenter = requestedPresenter
        }
        val presenter = requestedPresenter ?: lastPresenter ?: return

        val context = LocalContext.current
        var lastSceneTitle by remember(host, window, video, vignette) { mutableStateOf(resolvedScene.plugin.metadata.title) }
        if (wantsStage) lastSceneTitle = resolvedScene.plugin.metadata.title
        val sceneTitle = lastSceneTitle

        var lastDynamicLighting by remember(host, window, video, vignette) { mutableStateOf(resolvedScene.dynamicLightingActive) }
        if (wantsStage && lastDynamicLighting != resolvedScene.dynamicLightingActive) {
            lastDynamicLighting = resolvedScene.dynamicLightingActive
        }
        val dynamicLighting = if (wantsStage) resolvedScene.dynamicLightingActive else lastDynamicLighting

        // Key StageVideoBridge on (host, window, video, vignette) — NOT presenter — so switching
        // between two 3D Stage theaters (including Director cues) or gliding smoothly out to the
        // near window keeps videoEntity alive with zero black flash and zero audio interruption!
        val bridge =
            remember(host, window, video, vignette) {
                StageVideoBridge(
                    stage = host,
                    window = window,
                    video = video,
                    vignette = vignette,
                    initialPresenter = presenter,
                    onEnterSettledChanged = { transitionStateTick++ },
                )
            }
        var lastValidLayout by remember(bridge) { mutableStateOf<Layout?>(null) }
        val aboveDanmakuDmScale =
            if (resolveDanmakuOverlayPosition(session.supportsSpatialDanmaku, session.p) == DanmakuPosition.ABOVE_SCREEN) {
                session.p.dmScale
            } else {
                null
            }
        val currentLayout =
            if (wantsStage) {
                val rawPlacement = presenter.computePlacement(resolvedScene.params, width / height, aboveDanmakuDmScale)
                Layout(
                    placement = applyPresenterEyeHeightOffset(rawPlacement, presenter.originEyeHeightOffsetMeters),
                    meshWidth = width,
                    cropTop = cropTop,
                    cropBottom = cropBottom,
                ).also { lastValidLayout = it }
            } else {
                lastValidLayout ?: return
            }
        val layout by rememberUpdatedState(currentLayout)
        val latestWantsStage by rememberUpdatedState(wantsStage)
        var lastValidParams by remember(bridge) { mutableStateOf(resolvedScene.params) }
        if (wantsStage) lastValidParams = resolvedScene.params
        val latestParams by rememberUpdatedState(lastValidParams)
        var lastValidSceneId by remember(bridge) { mutableStateOf(resolvedScene.sceneId) }
        if (wantsStage) lastValidSceneId = resolvedScene.sceneId
        val latestSceneId by rememberUpdatedState(lastValidSceneId)
        val windowRecenter = LocalSpatialContainerRecenterManager.current

        DisposableEffect(bridge) { onDispose { leave(bridge) } }

        // Listen to Recenter on WindowContainer as well as Stage so either container triggering
        // Recenter drives convergence alignment to the settled WindowContainer pose.
        DisposableEffect(bridge, windowRecenter) {
            val listener =
                object : SpatialContainerRecenterListener {
                    override fun onRecenter() {
                        notifyRecenter("window")
                    }
                }
            windowRecenter.register(listener)
            onDispose { windowRecenter.unregister(listener) }
        }

        LaunchedEffect(bridge) {
            try {
                if (stage !== host || !latestWantsStage) return@LaunchedEffect
                val initial = layout
                coordinator.beginBorrow(bridge)
                bridge.awaitWindowAnchorPoseReady()
                if (stage !== host || !latestWantsStage || coordinator.borrowing !== bridge) return@LaunchedEffect
                val origin = bridge.sampleEntryOrigin(fallbackOrigin = session.stageOrigin).also { session.stageOrigin = it }
                bridge.enter(
                    placement = initial.placement,
                    meshWidth = initial.meshWidth,
                    origin = origin,
                    animateEnter = true,
                    initialBackdropSealed = stageBackdropSealed,
                )
                for (attempt in 0..6) {
                    if (coordinator.borrowing !== bridge) return@LaunchedEffect
                    if (bridge.isAttached(initial.placement, initial.meshWidth)) break
                    check(attempt < 6) { "Stage did not receive video at the requested size" }
                    delay(16L)
                }
                bridge.reveal()
                coordinator.markActive(bridge, session)
                activePresentation = ActivePresentation(latestSceneId, bridge, session, initial)
                snapshotFlow { Pair(latestWantsStage, layout) }.collectLatest { (want, next) ->
                    if (want) {
                        coordinator.cancelExit(bridge)
                        coordinator.markActive(bridge, session)
                        activePresentation = ActivePresentation(latestSceneId, bridge, session, next)
                        bridge.glideTo(next.placement, next.meshWidth)
                    } else {
                        coordinator.markExiting(bridge, session)
                        val landed = bridge.glideExitToWindow()
                        if (landed) {
                            leave(bridge, keepPanelsVisible = true)
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(SCENE_HOST_TAG, "Stage scene setup failed for $latestSceneId", error)
                leave(bridge)
                session.sceneSceneryUnavailable = true
                Toast.makeText(context, "无法打开${sceneTitle}，已恢复普通银幕", Toast.LENGTH_SHORT).show()
            }
        }

        if (activePresentation?.bridge !== bridge) return

        LaunchedEffect(bridge, stageBackdropSealed, isExiting) {
            bridge.setBackdropSealed(stageBackdropSealed && !isExiting)
        }

        // Converge StageOrigin onto the real settled WindowContainer pose across OS Recenter animation.
        val initialRecenterSeq = remember(bridge) { recenterSeq }
        LaunchedEffect(bridge, recenterSeq) {
            if (recenterSeq == initialRecenterSeq) return@LaunchedEffect
            val burstStartMs = SystemClock.elapsedRealtime()
            for (delayMs in STAGE_RECENTER_CONVERGENCE_DELAYS_MS) {
                val waitMs = delayMs - (SystemClock.elapsedRealtime() - burstStartMs)
                if (waitMs > 0L) delay(waitMs)
                if (activePresentation?.bridge !== bridge || coordinator.exitingBridge === bridge) return@LaunchedEffect
                val obs =
                    bridge.sampleWindowAlignedOrigin(
                        sampleHmdSeatDistance = true,
                        reason = "recenter@${delayMs}ms",
                        logOnSample = false,
                    )
                if (obs != null) {
                    if (
                        delayMs == 0L ||
                            delayMs == STAGE_RECENTER_CONVERGENCE_DELAYS_MS.last() ||
                            shouldSyncStageOrigin(bridge.currentOrigin, obs.origin)
                    ) {
                        bridge.logAlignment("recenter@${delayMs}ms", obs)
                    }
                    session.stageOrigin = obs.origin
                    bridge.align(obs.origin)
                }
            }
        }

        // Steady-state 120 ms window pose sync (cached seat distance ONLY, zero HMD polling)
        // so dragging CaptionBar or late OS recenter motion keeps the cinema hall 0° aligned.
        LaunchedEffect(bridge) {
            while (true) {
                delay(STAGE_WINDOW_SYNC_INTERVAL_MS)
                if (activePresentation?.bridge !== bridge) break
                if (coordinator.exitingBridge === bridge) continue
                val obs =
                    bridge.sampleWindowAlignedOrigin(
                        sampleHmdSeatDistance = false,
                        reason = "sync",
                        logOnSample = false,
                    ) ?: continue
                if (shouldSyncStageOrigin(bridge.currentOrigin, obs.origin)) {
                    bridge.logAlignment("sync", obs)
                    session.stageOrigin = obs.origin
                    bridge.align(obs.origin)
                }
            }
        }

        LaunchedEffect(bridge, presenter, dynamicLighting, session.t.session, aiStereo) {
            try {
                bridge.swapScenery(
                    nextPresenter = presenter,
                    placement = layout.placement,
                    params = latestParams,
                    dynamicLighting = dynamicLighting,
                )
                if (dynamicLighting && activePresentation?.bridge === bridge) {
                    presenter.runDynamicLightingLoop(
                        ambientFieldProvider = { session.ambientField.get() },
                        isPlayingProvider = { session.playing },
                        aiStereoActive = aiStereo,
                        videoSessionKey = session.t,
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(SCENE_HOST_TAG, "Stage scenery/lighting failed for $latestSceneId", error)
                if (dynamicLighting) {
                    session.sceneDynamicLightUnavailable = true
                    session.flashShortcutHud("已恢复静态光影")
                } else {
                    session.sceneSceneryUnavailable = true
                    Toast.makeText(context, "无法打开${sceneTitle}，已恢复普通银幕", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * Bridges Stage `videoEntity` pointer interactions directly into `v1.0.56` [ScreenGestureHandler]
     * (single-tap controls toggle, double-tap play/pause, long-press speed, horizontal drag scrub).
     */
    @Composable
    fun stageGestureModifier(): Modifier {
        transitionStateTick
        if (coordinator.isExiting) return Modifier
        val current = activePresentation ?: return Modifier
        val context = LocalContext.current
        val density = LocalDensity.current.density
        val latestSession by rememberUpdatedState(current.session)
        val driver =
            remember(current.bridge, density) {
                StagePointerGestureDriver(
                    density = density,
                    originYawProvider = { current.bridge.currentOrigin.yaw },
                    handlerProvider = { latestSession.screenGestureHandler },
                    fallbackTapProvider = { latestSession.onScreenTap() },
                )
            }
        DisposableEffect(driver) {
            onDispose { driver.cancelIfActive() }
        }
        return Modifier
            .semantics {
                contentDescription = "银幕 · 显示或隐藏控制条"
                onClick(label = "显示或隐藏控制条") {
                    latestSession.screenGestureHandler?.onAccessibilityTap()
                        ?: latestSession.onScreenTap()
                    true
                }
            }
            .pointerInput(context, current.bridge, driver) {
                detectSpatialPointerEvent(
                    context = context,
                    targetedToEntity = TargetEntity.hit(current.bridge.video),
                ) { infos ->
                    driver.onSpatialInfos(infos)
                }
            }
    }

    /**
     * Mounts anti-Z-fighting Stage subtitles, screen-interior HUD overlays (`DO VISION | DO ATMOS`,
     * skip intro/outro pill, buffering/shortcut capsules, auto-next countdown), and ceiling-bounded
     * overhead danmaku strips via `AttachmentPanelComponent` so everything tracks the giant Stage
     * screen 1:1 across all 6 seats and honors `v1.0.56` gestures and `v1.0.58` Z-fighting floors.
     */
    @Composable
    fun stageOverlayPanel(): StageOverlayPanel? {
        transitionStateTick
        val exiting = coordinator.isExiting
        val current = activePresentation ?: return null
        val (_, bridge, a, layout) = current
        val dm = resolveDanmakuOverlayPosition(a.supportsSpatialDanmaku, a.p)
        val hudState = a.screenOverlayHudState
        var hasSubtitles by remember(bridge) { mutableStateOf(false) }
        val subtitles = hasSubtitles || a.cue.isNotEmpty() || a.assActive
        if (!hasSubtitles && subtitles) SideEffect { hasSubtitles = true }
        var hasStageOverlay by remember(bridge) { mutableStateOf(false) }
        val screenOverlay =
            hasStageOverlay ||
                shouldMountStageScreenOverlayPanel(
                    hasSubtitles = subtitles,
                    onScreenDanmaku = dm == DanmakuPosition.ON_SCREEN,
                    hasVisibleScreenHud = hudState.hasAnyVisibleOverlay,
                )
        if (!hasStageOverlay && screenOverlay) SideEffect { hasStageOverlay = true }
        if (!screenOverlay && (exiting || dm == null)) return null

        val g = layout.placement
        val ratio = (g.screenWidth / g.screenHeight).coerceIn(0.4f, 4f)
        val w = minOf(1280f, 1280f * ratio).dp
        val h = w / ratio
        val density = LocalDensity.current
        val size = with(density) { IntSize(w.roundToPx(), h.roundToPx()) }
        val meters = LocalPhysicalLengthConverter.current.dpToLength(w, LengthUnit.Meters)
        val metersPerDp = (g.screenHeight / h.value.coerceAtLeast(1f)).coerceAtLeast(1e-4f)
        val isStereo3d = a.isMvc3d || a.p.mode != "2D"
        val captionZMeters =
            computeStageCaptionZOffsetMeters(
                metersPerDp = metersPerDp,
                isStereo3d = isStereo3d,
                userDepthDp = a.p.depth,
            )

        val key = remember(bridge, size, screenOverlay) { Any() }
        val singleRowAboveDanmaku = bridge.presenter.prefersSingleRowAboveDanmaku
        // Mount overhead danmaku ONLY after Enter Glide lands (and hide while exiting) so comments
        // never float prematurely in empty space before the screen arrives or while flying back!
        val showStageAboveDanmaku =
            !exiting && bridge.isInitialEnterSettled && dm == DanmakuPosition.ABOVE_SCREEN
        val strip =
            if (showStageAboveDanmaku) {
                computeStageAboveDanmakuStripLayout(
                    placement = g,
                    videoHeightDp = h.value,
                    p = a.p,
                    singleRowOnly = singleRowAboveDanmaku,
                )
            } else null
        val stripSize =
            strip?.takeIf { it.heightDp >= 12f }?.let {
                IntSize(size.width, with(density) { it.heightDp.dp.roundToPx().coerceAtLeast(1) })
            }
        val stripKey = remember(bridge, stripSize, singleRowAboveDanmaku) { Any() }

        val ctx = LocalContext.current
        val gestureHandlerState = rememberUpdatedState<ScreenGestureHandler?>(a.screenGestureHandler)
        val screenTapState = rememberUpdatedState { a.onScreenTap() }

        return StageOverlayPanel(
            content = {
                if (screenOverlay) {
                    AttachmentPanel(key, size) {
                        Box(
                            Modifier.fillMaxSize()
                                .then(
                                    if (!exiting) {
                                        Modifier.spatialScreenGestures(
                                            key1 = ctx,
                                            key2 = bridge,
                                            channel = GestureInputChannel.FALLBACK_2D,
                                            gestureHandlerState = gestureHandlerState,
                                            screenTapState = screenTapState,
                                        )
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            Captions(
                                a = a,
                                videoW = w,
                                videoH = h,
                                cropTopFrac = layout.cropTop,
                                cropBottomFrac = layout.cropBottom,
                                danmakuAlphaMultiplier = hudState.onScreenDanmakuAlphaMult,
                                inStagePanel = true,
                            )
                            ScreenInteriorHudOverlays(
                                a = a,
                                state = hudState,
                                inStagePanel = true,
                            )
                        }
                    }
                }
                if (stripSize != null) {
                    AttachmentPanel(stripKey, stripSize, AttachmentPanelComponent.Alignment.BOTTOM_CENTER) {
                        Box(Modifier.fillMaxSize().graphicsLayer { alpha = 1f }) {
                            AboveScreenDanmaku(a, h.value, singleRowOnly = singleRowAboveDanmaku)
                        }
                    }
                }
            },
            place = { attachments ->
                if (activePresentation === current && screenOverlay) {
                    val attached =
                        runCatching {
                            val panel = checkNotNull(attachments.entity(key))
                            bridge.placeCaptions(panel, layout.meshWidth / meters, captionZMeters)
                        }.getOrElse {
                            Log.w(SCENE_HOST_TAG, "Stage screen overlay AttachmentPanel failed; using window overlays", it)
                            false
                        }
                    captionFallback = if (attached) null else bridge
                }
                if (activePresentation === current && strip != null && stripSize != null) {
                    val attached =
                        runCatching {
                            val panel = checkNotNull(attachments.entity(stripKey))
                            bridge.placeDanmaku(panel, g.screenWidth / meters, strip)
                        }.getOrElse {
                            Log.w(SCENE_HOST_TAG, "Stage danmaku AttachmentPanel failed; using window danmaku", it)
                            false
                        }
                    danmakuFallback = if (attached) null else bridge
                }
            },
        )
    }
}

/**
 * Watches for a Stage-owning scene whose Stage failed to open or initialize (e.g. denied
 * `openStage` or failed Stage `SpatialView`), safely falling back to Passthrough while preserving
 * the user's saved scene preference for retry.
 */
@Composable
internal fun WatchCinemaSceneStage(a: Session) {
    fun missing() =
        isMissingSceneStage(
            ownsScreenGeometry = a.resolvedScene.ownsScreenGeometry,
            target = CinemaEnvironmentState.target,
            transitioning = CinemaEnvironmentState.transitioning,
            attached = CinemaSceneHost.isAwaitingStageScene(a),
        )
    if (!missing()) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sceneTitle = a.resolvedScene.plugin.metadata.title
    LaunchedEffect(a, lifecycle, a.resolvedScene.sceneId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            delay(1_000L) // Allow a late Stage composition after the curtain settles.
            if (missing()) {
                Log.w(SCENE_HOST_TAG, "Stage unavailable for ${a.resolvedScene.sceneId}, falling back to passthrough")
                a.stageOrigin = null
                a.sceneStageUnavailable = true
                a.flashShortcutHud("无法打开${sceneTitle}，已恢复透视")
            }
        }
    }
}

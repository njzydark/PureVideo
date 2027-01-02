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
import dev.njzy.purevideo.core.scene.StageDanmakuStripLayout
import dev.njzy.purevideo.core.scene.StageOrigin
import dev.njzy.purevideo.core.scene.StageScenePresenter
import dev.njzy.purevideo.core.scene.StageScreenPlacement
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuStripLayout
import dev.njzy.purevideo.core.scene.computeStageCaptionZOffsetMeters
import dev.njzy.purevideo.core.scene.computeStageOrigin
import dev.njzy.purevideo.core.scene.computeWindowAlignedStageOriginSample
import dev.njzy.purevideo.core.scene.external.DeclarativeGlbScenePlugin
import dev.njzy.purevideo.core.scene.external.GlbStageScenePresenter
import dev.njzy.purevideo.core.scene.projectStagePoseHorizontalMeters
import dev.njzy.purevideo.core.scene.shouldSyncStageOrigin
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
) {
    @Volatile var presenter: StageScenePresenter = initialPresenter
        private set
    internal data class AlignmentObservation(
        val source: String,
        val origin: StageOrigin,
        val winCenterX: Float? = null,
        val winCenterZ: Float? = null,
        val winYawDeg: Float? = null,
        val seatDistMeters: Float = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS,
    )

    private val panels = listOfNotNull(video, vignette)
    private val originalParents = mutableMapOf<Entity, Entity>()
    private val domeScales = mutableMapOf<Entity, Vector3>()
    private var windowAnchor: Entity? =
        runCatching { video.getParent() }.getOrNull()?.takeIf { video in window.entities && it.valid && it.scene != null }
    private var reference: Entity? = null
    private var pivot: Entity? = null
    private var mount: Entity? = null
    private var scenery: Entity? = null
    private var sceneryHandle: AutoCloseable? = null
    private var overhead: Entity? = null
    private var floorY = 0f
    private var screenZ = 0f
    private var currentDomeRadius = 20f
    private var cachedSeatDistanceMeters = DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS
    private var closed = false
    var currentOrigin: StageOrigin = StageOrigin()
        private set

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
                String.format(Locale.US, "(%.3f,%.3f)", obs.winCenterX, obs.winCenterZ)
            } else {
                "n/a"
            }
        val winYaw = obs.winYawDeg?.let { String.format(Locale.US, "%.1f", it) } ?: "n/a"
        val originYawDeg = Math.toDegrees(obs.origin.yaw.toDouble()).toFloat()
        Log.i(
            SCENE_HOST_TAG,
            String.format(
                Locale.US,
                "align[%s] source=%s winCenter=%s winYawDeg=%s seatDist=%.2f origin=(%.3f,%.3f,yaw=%.1fdeg)",
                reason,
                obs.source,
                winCenter,
                winYaw,
                obs.seatDistMeters,
                obs.origin.x,
                obs.origin.z,
                originYawDeg,
            ),
        )
    }

    /**
     * Aligns the Stage origin directly to the player `WindowContainer` root entity (`windowAnchor`)
     * so the giant cinema screen, bottom Controls `Augment`, side wings, and resize handles stay
     * collinear with `0.0°` yaw mismatch.
     *
     * HMD eye position is sampled ONLY when [sampleHmdSeatDistance] is true (entry & Recenter) to
     * refresh [cachedSeatDistanceMeters]; steady-state pose sync never reads HMD head micro-motion.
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

        val eye =
            if (sampleHmdSeatDistance) {
                sampleHmdPoseInStage(base, timeoutMs = if (reason == "entry") 150L else 100L)?.first
            } else {
                null
            }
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
        val obs =
            AlignmentObservation(
                source = "window",
                origin = sample.origin,
                winCenterX = p0.x,
                winCenterZ = p0.z,
                winYawDeg = Math.toDegrees(sample.origin.yaw.toDouble()).toFloat(),
                seatDistMeters = sample.seatDistanceMeters,
            )
        if (logOnSample) logAlignment(reason, obs)
        return obs
    }

    // Prefer aligning to WindowContainer's real pose; fall back to HMD facing only if windowAnchor is unavailable.
    suspend fun sampleEntryOrigin(fallbackOrigin: StageOrigin? = null): StageOrigin {
        sampleWindowAlignedOrigin(sampleHmdSeatDistance = true, reason = "entry", logOnSample = true)
            ?.let { return it.origin }

        val base = stage.curtain.getParent()
        if (base != null) {
            val hmd = sampleHmdPoseInStage(base, timeoutMs = 150L)
            val hmdOrigin = hmd?.let { (eye, forward) -> computeStageOrigin(eye.x, eye.z, forward.x, forward.z) }
            if (hmdOrigin != null) {
                logAlignment("entry", AlignmentObservation(source = "hmd", origin = hmdOrigin, seatDistMeters = cachedSeatDistanceMeters))
                return hmdOrigin
            }
            val center = runCatching { video.convertPositionTo(Vector3(0f, 0f, 0f), base) }.getOrNull()
            val dirOrigin = center?.let { computeStageOrigin(0f, 0f, it.x, it.z) }
            if (dirOrigin != null) {
                logAlignment(
                    "entry",
                    AlignmentObservation(
                        source = "fallback",
                        origin = dirOrigin,
                        winCenterX = center.x,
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
            ?.setPosition(Vector3(origin.x, 0f, origin.z))
            ?.setQuaternion(Quat(0f, sin(half), 0f, cos(half)))
        val domeScale = (currentDomeRadius + hypot(origin.x, origin.z)) / 12f
        for ((dome, baseScale) in domeScales) {
            if (dome.valid) {
                val safeScale = maxOf(domeScale, baseScale.x, baseScale.y, baseScale.z)
                dome.stageTransform.setScaleVector(Vector3(safeScale, safeScale, safeScale))
            }
        }
    }

    fun enter(placement: StageScreenPlacement, meshWidth: Float, origin: StageOrigin) {
        check(!closed && video.valid && stage.curtain.scene != null)
        currentDomeRadius = placement.domeRadius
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
        position(placement.floorY, placement.screenZ)

        val anchor = Entity()
        mount = anchor
        check(root.addChild(anchor))
        anchor.stageTransform.setPosition(Vector3(0f, placement.screenY - placement.floorY, 0f))
        resize(placement, meshWidth)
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
            next.stageTransform.setPosition(Vector3(0f, -placement.floorY, -placement.screenZ))
            nextHandle =
                nextPresenter.mountScenery(
                    sceneryParent = next,
                    placement = placement,
                    params = params,
                    dynamicLighting = dynamicLighting,
                )
            nextPresenter.onScreenWidthChanged(placement.screenWidth)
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
        // Destroy old ECS entities BEFORE closing their GPU meshes/materials/textures.
        runCatching { oldEntity?.destroy() }
        runCatching { oldHandle?.close() }
        if (oldPresenter !== nextPresenter) {
            runCatching { oldPresenter.closeScenery() }
        }
    }

    private fun resize(placement: StageScreenPlacement, meshWidth: Float) {
        val scale = placement.screenWidth / meshWidth
        check(!closed && scale.isFinite() && scale > 0f)
        presenter.onScreenWidthChanged(placement.screenWidth)
        checkNotNull(mount).stageTransform.setScaleVector(Vector3(scale, scale, 1f))
    }

    private fun position(y: Float, z: Float) {
        floorY = y
        screenZ = z
        checkNotNull(pivot).stageTransform.setPosition(Vector3(0f, y, z))
    }

    suspend fun moveTo(placement: StageScreenPlacement, meshWidth: Float) {
        resize(placement, meshWidth)
        val startY = floorY
        val startZ = screenZ
        if (startY == placement.floorY && startZ == placement.screenZ) return
        val fromPlacement = placement.copy(floorY = startY, screenZ = startZ)
        val duration = presenter.transitionDurationMs(fromPlacement, placement)
        val start = SystemClock.elapsedRealtime()
        while (!closed) {
            val t = presenter.transitionProgress(SystemClock.elapsedRealtime() - start, duration)
            if (t >= 1f) {
                position(placement.floorY, placement.screenZ)
                break
            }
            position(
                startY + (placement.floorY - startY) * t,
                startZ + (placement.screenZ - startZ) * t,
            )
            delay(11L)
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
        val center = video.convertPositionTo(Vector3(0f, 0f, 0f), root)
        val halfHeight = meshWidth * placement.screenHeight / placement.screenWidth * 0.5f
        val corner = video.convertPositionTo(Vector3(meshWidth * 0.5f, halfHeight, 0f), root)
        return abs(center.x) < 0.05f &&
            abs(center.y - placement.screenY) < 0.05f &&
            abs(center.z - placement.screenZ) < 0.05f &&
            abs(corner.x - placement.screenWidth * 0.5f) < 0.05f &&
            abs(corner.y - placement.screenY - placement.screenHeight * 0.5f) < 0.05f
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

    private fun restore(panel: Entity, parent: Entity) {
        if (!panel.valid || panel.getParent()?.let { it !== mount && it !== parent } == true) return
        panel.enabled = false
        val restored = runCatching { parent.valid && panel.setParent(parent) }.getOrDefault(false)
        if (!restored) {
            runCatching { window.addEntity(panel) }
                .onFailure { Log.w(SCENE_HOST_TAG, "Window entity restore failed", it) }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        // Never recursively destroy borrowed video/vignette entities during Stage/Screen teardown races.
        overhead?.let { panel ->
            runCatching { if (panel.valid && panel.getParent() === pivot) panel.removeFromParent() }
        }
        mount?.let { anchor ->
            for ((panel, parent) in originalParents) {
                runCatching { restore(panel, parent) }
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
    private var activePresentation by mutableStateOf<ActivePresentation?>(null)
    private var borrowing: StageVideoBridge? = null
    private var captionFallback by mutableStateOf<StageVideoBridge?>(null)
    private var danmakuFallback by mutableStateOf<StageVideoBridge?>(null)
    internal var recenterSeq by mutableIntStateOf(0)
        private set

    internal fun notifyRecenter(container: String) {
        recenterSeq += 1
        Log.i(SCENE_HOST_TAG, "onRecenter container=$container seq=$recenterSeq active=${activePresentation != null}")
    }

    fun isAwaitingStageScene(a: Session?): Boolean =
        a?.resolvedScene?.ownsScreenGeometry == true && stage != null

    /**
     * Suppresses near-window captions whenever a Stage-owning scene is mounting or mounted,
     * falling back automatically to the window ONLY if Stage `AttachmentPanel` attachment fails.
     */
    fun useWindowCaptions(a: Session): Boolean =
        !isAwaitingStageScene(a) ||
            (captionFallback != null && activePresentation?.bridge === captionFallback)

    fun useWindowDanmaku(a: Session): Boolean =
        !isAwaitingStageScene(a) ||
            (danmakuFallback != null && activePresentation?.bridge === danmakuFallback)

    @Composable
    fun rememberStageHost(stageBackdropReady: Boolean): (SpatialViewContent, Entity, Entity) -> Unit {
        var host by remember { mutableStateOf<StageHostHandle?>(null) }
        val ready = host
        if (ready != null && stageBackdropReady && CinemaEnvironmentState.target.mode != CinemaEnvMode.PASSTHROUGH) {
            val recenter = LocalSpatialContainerRecenterManager.current
            DisposableEffect(ready, recenter) {
                stage = ready
                val listener =
                    object : SpatialContainerRecenterListener {
                        override fun onRecenter() {
                            if (activePresentation?.bridge?.stage === ready || borrowing?.stage === ready) {
                                notifyRecenter("stage")
                            }
                        }
                    }
                recenter.register(listener)
                onDispose {
                    recenter.unregister(listener)
                    if (stage === ready) stage = null
                    borrowing?.takeIf { it.stage === ready }?.let { leave(it) }
                }
            }
        }
        return remember { { content, curtain, seal -> host = StageHostHandle(content, curtain, seal) } }
    }

    private fun leave(bridge: StageVideoBridge) {
        if (borrowing === bridge) borrowing = null
        if (activePresentation?.bridge === bridge) activePresentation = null
        if (captionFallback === bridge) captionFallback = null
        if (danmakuFallback === bridge) danmakuFallback = null
        bridge.close()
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
        if (!resolvedScene.ownsScreenGeometry || width <= 0f || height <= 0f) return
        val presenter =
            remember(resolvedScene.sceneId, resolvedScene.plugin) {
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
            } ?: return
        val context = LocalContext.current
        val sceneTitle = resolvedScene.plugin.metadata.title
        val dynamicLighting = resolvedScene.dynamicLightingActive
        // Key StageVideoBridge on (host, window, video, vignette) — NOT presenter — so switching
        // between two 3D Stage theaters (including Director cues) keeps videoEntity mounted in Stage
        // with zero black screen, zero audio interruption, and zero StageOrigin reset!
        val bridge =
            remember(host, window, video, vignette) {
                StageVideoBridge(host, window, video, vignette, presenter)
            }
        val layout by
            rememberUpdatedState(
                Layout(
                    placement = presenter.computePlacement(resolvedScene.params, width / height),
                    meshWidth = width,
                    cropTop = cropTop,
                    cropBottom = cropBottom,
                )
            )
        val latestParams by rememberUpdatedState(resolvedScene.params)
        val latestSceneId by rememberUpdatedState(resolvedScene.sceneId)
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
                if (stage !== host || !session.resolvedScene.ownsScreenGeometry) return@LaunchedEffect
                val initial = layout
                borrowing = bridge
                val origin = bridge.sampleEntryOrigin(fallbackOrigin = session.stageOrigin).also { session.stageOrigin = it }
                bridge.enter(initial.placement, initial.meshWidth, origin)
                for (attempt in 0..6) {
                    if (borrowing !== bridge) return@LaunchedEffect
                    if (bridge.isAttached(initial.placement, initial.meshWidth)) break
                    check(attempt < 6) { "Stage did not receive video at the requested size" }
                    delay(16L)
                }
                bridge.reveal()
                snapshotFlow { layout }.collectLatest { next ->
                    activePresentation = ActivePresentation(latestSceneId, bridge, session, next)
                    bridge.moveTo(next.placement, next.meshWidth)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w(SCENE_HOST_TAG, "Stage scene setup failed for ${resolvedScene.sceneId}", error)
                leave(bridge)
                session.sceneSceneryUnavailable = true
                Toast.makeText(context, "无法打开${sceneTitle}，已恢复普通银幕", Toast.LENGTH_SHORT).show()
            }
        }

        if (activePresentation?.bridge !== bridge) return

        // Converge StageOrigin onto the real settled WindowContainer pose across OS Recenter animation.
        val initialRecenterSeq = remember(bridge) { recenterSeq }
        LaunchedEffect(bridge, recenterSeq) {
            if (recenterSeq == initialRecenterSeq) return@LaunchedEffect
            val burstStartMs = SystemClock.elapsedRealtime()
            for (delayMs in STAGE_RECENTER_CONVERGENCE_DELAYS_MS) {
                val waitMs = delayMs - (SystemClock.elapsedRealtime() - burstStartMs)
                if (waitMs > 0L) delay(waitMs)
                if (activePresentation?.bridge !== bridge) return@LaunchedEffect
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
                Log.w(SCENE_HOST_TAG, "Stage scenery/lighting failed for ${resolvedScene.sceneId}", error)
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
        if (!screenOverlay && dm == null) return null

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
        val strip =
            if (dm == DanmakuPosition.ABOVE_SCREEN) {
                computeStageAboveDanmakuStripLayout(g, h.value, a.p)
            } else null
        val stripSize =
            strip?.takeIf { it.heightDp >= 12f }?.let {
                IntSize(size.width, with(density) { it.heightDp.dp.roundToPx().coerceAtLeast(1) })
            }
        val stripKey = remember(bridge, stripSize) { Any() }

        val ctx = LocalContext.current
        val gestureHandlerState = rememberUpdatedState<ScreenGestureHandler?>(a.screenGestureHandler)
        val screenTapState = rememberUpdatedState { a.onScreenTap() }

        return StageOverlayPanel(
            content = {
                if (screenOverlay) {
                    AttachmentPanel(key, size) {
                        Box(
                            Modifier.fillMaxSize()
                                .spatialScreenGestures(
                                    key1 = ctx,
                                    key2 = bridge,
                                    channel = GestureInputChannel.FALLBACK_2D,
                                    gestureHandlerState = gestureHandlerState,
                                    screenTapState = screenTapState,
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
                            AboveScreenDanmaku(a, h.value)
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

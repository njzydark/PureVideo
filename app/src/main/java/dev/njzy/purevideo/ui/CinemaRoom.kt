package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal class CinemaRoomStage(
    val content: SpatialViewContent,
    val curtain: Entity,
    val seal: Entity,
)

internal val Entity.roomTransform: TransformComponent
    get() = checkNotNull(components[TransformComponent::class.java])

/** Only the set is owned by the room. The video and its optional vignette belong to Screen. */
internal class CinemaRoom(
    val stage: CinemaRoomStage,
    private val window: SpatialViewContent,
    val video: Entity,
    vignette: Entity?,
) {
    private val panels = listOfNotNull(video, vignette)
    private val origins = mutableMapOf<Entity, Entity>()
    private var surfaces: CinemaRoomSurfaces? = null
    private var scenery: Entity? = null
    private val domeScales = mutableMapOf<Entity, Vector3>()
    private var reference: Entity? = null
    private var pivot: Entity? = null
    private var mount: Entity? = null
    private var overhead: Entity? = null
    private var floorY = 0f
    private var screenZ = 0f
    private var closed = false

    // Sample only on admission. Keeping a live camera parent would make the entire hall head-locked.
    suspend fun entryOrigin(): CinemaOrigin {
        val base = stage.curtain.getParent() ?: return CinemaOrigin()
        try {
            val tracker = HMDTrackingProvider()
            val origin = try {
                tracker.start()
                withTimeoutOrNull(150L) {
                    val pose = tracker.dataFlow.first().hmdPose
                    val eye = base.convertPositionFrom(pose.position, null)
                    val forward = base.convertRotationFrom(pose.rotation, null).rotateVector(Vector3(0f, 0f, -1f))
                    cinemaOrigin(eye.x, eye.z, forward.x, forward.z)
                }
            } finally {
                tracker.stop()
            }
            if (origin != null) return origin
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w("PureVideoRoom", "Head direction unavailable", error)
        }
        // A delayed or unavailable pose must not prevent playback.
        Log.i("PureVideoRoom", "Using window direction")
        val center = runCatching { video.convertPositionTo(Vector3(0f, 0f, 0f), base) }.getOrNull()
        return center?.let { cinemaOrigin(0f, 0f, it.x, it.z) } ?: CinemaOrigin()
    }

    fun align(origin: CinemaOrigin) {
        if (closed) return
        val half = origin.yaw * 0.5f
        reference?.roomTransform?.setPosition(Vector3(origin.x, 0f, origin.z))
            ?.setQuaternion(Quat(0f, sin(half), 0f, cos(half)))
    }

    fun enter(g: CinemaRoomGeometry, width: Float, origin: CinemaOrigin) {
        check(!closed && video.valid && stage.curtain.scene != null)
        // The film, vignette, subtitles and lit surfaces travel together under this one parent.
        val frame = Entity()
        reference = frame
        stage.content.addEntity(frame)
        align(origin)
        val root = Entity()
        pivot = root
        check(frame.addChild(root))
        position(g.floorY, g.screenZ)

        // Keep both existing black domes behind the furthest room corner, only while seated.
        for (dome in listOf(stage.curtain, stage.seal)) {
            val transform = dome.roomTransform
            domeScales[dome] = transform.scaleVector
            val scale = (CINEMA_DOME_RADIUS + hypot(origin.x, origin.z)) / 12f
            transform.setScaleVector(Vector3(scale, scale, scale))
        }

        val anchor = Entity()
        mount = anchor
        check(root.addChild(anchor))
        anchor.roomTransform.setPosition(Vector3(0f, g.screenY - g.floorY, 0f))
        resize(g, width)
        for (panel in panels) {
            check(panel.valid && panel in window.entities)
            // Keep the original SpatialView registration. A single reparent avoids a detached frame.
            val parent = checkNotNull(panel.getParent())
            check(parent.valid && parent.scene != null)
            origins[panel] = parent
            panel.enabled = false
            check(panel.setParent(anchor)) { "Cannot attach video to cinema" }
        }
    }

    fun reveal() {
        if (!closed) panels.forEach { it.enabled = true }
    }

    // Build the next set off-screen. Changing light never returns the movie to the window.
    fun setLighting(g: CinemaRoomGeometry, floor: Bitmap, ceiling: Bitmap, dynamic: Boolean) {
        if (closed) return
        val next = Entity()
        val resources = CinemaRoomSurfaces()
        try {
            next.enabled = false
            check(checkNotNull(pivot).addChild(next))
            next.roomTransform.setPosition(Vector3(0f, -g.floorY, -g.screenZ))
            resources.mount(next, g, floor, ceiling, dynamic)
            resources.matchWidth(g.screenWidth)
            if (dynamic) resources.setLight(RoomLightFilter.idle)
            next.enabled = true
        } catch (error: Exception) {
            runCatching { next.destroy() }
            resources.close()
            throw error
        }
        scenery?.destroy()
        surfaces?.close()
        scenery = next
        surfaces = resources
    }

    fun setLight(light: CinemaRoomLight) {
        if (!closed) surfaces?.setLight(light)
    }

    private fun resize(g: CinemaRoomGeometry, width: Float) {
        val scale = g.screenWidth / width
        check(!closed && scale.isFinite() && scale > 0f)
        surfaces?.matchWidth(g.screenWidth)
        checkNotNull(mount).roomTransform.setScaleVector(Vector3(scale, scale, 1f))
    }

    private fun position(y: Float, z: Float) {
        floorY = y
        screenZ = z
        checkNotNull(pivot).roomTransform.setPosition(Vector3(0f, y, z))
    }

    suspend fun moveTo(g: CinemaRoomGeometry, width: Float) {
        resize(g, width)
        val y = floorY
        val z = screenZ
        if (y == g.floorY && z == g.screenZ) return
        // The window's Compose frame clock may pause while the immersive Stage keeps
        // rendering. Only tick during travel. collectLatest retargets from the current pose.
        val duration = if (abs(g.screenZ - z) > 3f) 440L else 340L
        val start = SystemClock.elapsedRealtime()
        while (!closed) {
            val t = seatProgress(SystemClock.elapsedRealtime() - start, duration)
            if (t >= 1f) {
                position(g.floorY, g.screenZ)
                break
            }
            position(y + (g.floorY - y) * t, z + (g.screenZ - z) * t)
            delay(11L)
        }
    }

    fun isAttached(g: CinemaRoomGeometry, width: Float): Boolean {
        val anchor = mount ?: return false
        val root = reference ?: return false
        if (closed || anchor.scene == null || anchor.scene !== stage.curtain.scene ||
            panels.any { !it.valid || it.getParent() !== anchor || it.scene !== anchor.scene }) return false
        val center = video.convertPositionTo(Vector3(0f, 0f, 0f), root)
        val halfHeight = width * g.screenHeight / g.screenWidth * 0.5f
        val corner = video.convertPositionTo(Vector3(width * 0.5f, halfHeight, 0f), root)
        return abs(center.x) < 0.05f && abs(center.y - g.screenY) < 0.05f && abs(center.z - g.screenZ) < 0.05f &&
            abs(corner.x - g.screenWidth * 0.5f) < 0.05f && abs(corner.y - g.screenY - g.screenHeight * 0.5f) < 0.05f
    }

    fun placeCaptions(panel: Entity, scale: Float): Boolean {
        val anchor = checkNotNull(mount)
        if (panel.getParent() !== anchor) check(panel.setParent(anchor))
        panel.roomTransform.setScaleVector(Vector3(scale, scale, 1f)).setPosition(Vector3(0f, 0f, 0.02f))
        return panel.valid && panel.getParent() === anchor && panel.scene === anchor.scene
    }

    fun placeDanmaku(panel: Entity, scale: Float, strip: CinemaDanmakuStrip): Boolean {
        // Use the common moving parent directly. The film mount scales XY only,
        // which would distort the strip's tilt about its bottom edge.
        val root = checkNotNull(pivot)
        if (panel.getParent() !== root) check(panel.setParent(root))
        overhead = panel
        val half = Math.toRadians(strip.tiltDegrees.toDouble()).toFloat() * 0.5f
        panel.roomTransform.setScaleVector(Vector3(scale, scale, 1f))
            .setPosition(Vector3(0f, strip.y, strip.z))
            .setQuaternion(Quat(sin(half), 0f, 0f, cos(half)))
        return panel.valid && panel.getParent() === root && panel.scene === root.scene
    }

    private fun restore(panel: Entity, parent: Entity) {
        if (!panel.valid || panel.getParent()?.let { it !== mount && it !== parent } == true) return
        panel.enabled = false
        val restored = runCatching { parent.valid && panel.setParent(parent) }.getOrDefault(false)
        if (!restored) {
            // SpatialView.addEntity also repairs a registered entity whose parent has changed.
            runCatching { window.addEntity(panel) }
                .onFailure { Log.w("PureVideoRoom", "Window restore failed", it) }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        // A Stage teardown can race with Screen disposal. Never recursively destroy borrowed entities.
        overhead?.let { panel ->
            runCatching { if (panel.valid && panel.getParent() === pivot) panel.removeFromParent() }
        }
        mount?.let { anchor ->
            for ((panel, parent) in origins) {
                runCatching { restore(panel, parent) }
                    .onFailure { Log.w("PureVideoRoom", "Window restore failed", it) }
            }
            runCatching { anchor.removeFromParent() }
            runCatching { anchor.destroy(recursively = false) }
        }
        reference?.let { root ->
            runCatching { stage.content.removeEntity(root) }
            runCatching { root.destroy() }
        }
        surfaces?.close()
        for ((dome, scale) in domeScales) {
            runCatching { if (dome.valid) dome.roomTransform.setScaleVector(scale) }
        }
    }
}

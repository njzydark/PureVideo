package dev.njzy.purevideo.plugin.scene.grandcinema

import android.graphics.Bitmap
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MaterialTextureParameter
import com.pico.spatial.core.ecs.resource.MaterialTextureSampler
import com.pico.spatial.core.ecs.resource.MeshModel
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.SamplerMagFilter
import com.pico.spatial.core.ecs.resource.SamplerMinFilter
import com.pico.spatial.core.ecs.resource.SamplerWrapMode
import com.pico.spatial.core.ecs.resource.TextureCreateOption
import com.pico.spatial.core.ecs.resource.TextureEncoding
import com.pico.spatial.core.ecs.resource.TextureMipmapMode
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3
import dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS
import dev.njzy.purevideo.ui.Rgb
import kotlin.math.pow

// Restrained Apple Vision Pro auditorium-scale linear-radiance gains matching PICO Filament's
// sRGB-decoded UnlitMaterial Color4: screen always stays the brightest focal point while deep
// semi-elliptical canopy/floor bounce and whisper-dark curved charcoal side wings frame the hall.
internal const val CINEMA_FLOOR_LIGHT_GAIN = 0.66f
internal const val CINEMA_CEILING_LIGHT_GAIN = 0.60f
internal const val CINEMA_SIDE_WING_LIGHT_GAIN = 0.24f

private const val SIDE_WING_SEGMENTS = 10
private const val SIDE_WING_DEPTH_METERS = 4.6f
private const val SIDE_WING_FLARE_METERS = 2.4f

/**
 * Encodes a linear radiance value in `[0, 1]` to sRGB for PICO Spatial SDK's `UnlitMaterial.setBaseColor`,
 * which decodes `Color4` from sRGB to linear light before multiplying with `TextureEncoding.SRGB` masks.
 * Preserves exact linear additive superposition across the 12 overlapping area-light strips.
 */
internal fun linearToUnlitSrgb(linear: Float): Float {
    if (!linear.isFinite() || linear <= 0f) return 0f
    val c = linear.coerceIn(0f, 1f)
    return if (c <= 0.0031308f) {
        12.92f * c
    } else {
        (1.055f * c.pow(1f / 2.4f) - 0.055f).coerceIn(0f, 1f)
    }
}

private fun linearRgbToUnlitColor4(c: Rgb, gain: Float): Color4 =
    Color4(
        linearToUnlitSrgb(c.r * gain),
        linearToUnlitSrgb(c.g * gain),
        linearToUnlitSrgb(c.b * gain),
        1f,
    )

private val Entity.surfaceTransform: TransformComponent
    get() = checkNotNull(components[TransformComponent::class.java])

/**
 * Builds a gentle 10-segment curved vertical side-curtain wing (`y in [0, 1]` unit height so
 * `matchGeometry(screenWidth, roomHeight)` scales it cleanly floor-to-ceiling including when
 * above-screen single-row danmaku gently lifts the ceiling).
 */
private fun buildCurvedSideWingModel(rightSide: Boolean, startZ: Float): Pair<MeshModel, BoundingBox> {
    val cols = SIDE_WING_SEGMENTS + 1
    val positions = ArrayList<Vector3>(cols * 2)
    val normals = ArrayList<Vector3>(cols * 2)
    val uvs = ArrayList<Vector2>(cols * 2)
    val indices = ArrayList<Int>(SIDE_WING_SEGMENTS * 6)
    val sign = if (rightSide) 1f else -1f

    for (i in 0..SIDE_WING_SEGMENTS) {
        val t = i.toFloat() / SIDE_WING_SEGMENTS.toFloat()
        val flare = SIDE_WING_FLARE_METERS * t.pow(1.35f)
        val x = sign * flare
        val z = startZ + t * SIDE_WING_DEPTH_METERS
        // Inward tangent/normal facing toward auditorium center
        val dxDt = sign * SIDE_WING_FLARE_METERS * 1.35f * t.coerceAtLeast(1e-4f).pow(0.35f)
        val dzDt = SIDE_WING_DEPTH_METERS
        val nxRaw = if (rightSide) -dzDt else dzDt
        val nzRaw = if (rightSide) dxDt else -dxDt
        val nLen = kotlin.math.hypot(nxRaw, nzRaw).coerceAtLeast(1e-4f)
        val normal = Vector3(nxRaw / nLen, 0f, nzRaw / nLen)

        positions.add(Vector3(x, 0f, z))
        normals.add(normal)
        uvs.add(Vector2(t, 0f))

        positions.add(Vector3(x, 1f, z))
        normals.add(normal)
        uvs.add(Vector2(t, 1f))
    }

    for (i in 0 until SIDE_WING_SEGMENTS) {
        val b0 = i * 2
        val t0 = b0 + 1
        val b1 = (i + 1) * 2
        val t1 = b1 + 1
        indices.add(b0); indices.add(t0); indices.add(b1)
        indices.add(b1); indices.add(t0); indices.add(t1)
    }

    val centerX = sign * SIDE_WING_FLARE_METERS * 0.5f
    val centerZ = startZ + SIDE_WING_DEPTH_METERS * 0.5f
    val bounds =
        BoundingBox(
            Vector3(centerX, 0.5f, centerZ),
            Vector3(SIDE_WING_FLARE_METERS * 0.5f + 0.05f, 0.55f, SIDE_WING_DEPTH_METERS * 0.5f + 0.05f),
        )
    return MeshModel(
        positions = positions,
        triangleIndices = indices,
        normals = normals,
        uv0 = uvs,
    ) to bounds
}

/** Caller owns the bitmaps and destroys the parent entity tree BEFORE calling [close]. */
internal class GrandCinemaSurfaces : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    private val floorLights = ArrayList<UnlitMaterial>()
    private val ceilingLights = ArrayList<UnlitMaterial>()
    private val backingEntities = ArrayList<Entity>()
    private val lightEntities = ArrayList<Entity>()
    private var leftSideWingMat: UnlitMaterial? = null
    private var rightSideWingMat: UnlitMaterial? = null
    private var leftSideWingEntity: Entity? = null
    private var rightSideWingEntity: Entity? = null
    private var strips: Entity? = null
    private var ceilingBacking: Entity? = null
    private var ceilingStrips: Entity? = null
    private var mountedCeilingY: Float = 0f
    private var mountedFloorY: Float = 0f
    private var previousDiffused: GrandCinemaRoomLight? = null
    private var previousLeftSide: Rgb? = null
    private var previousRightSide: Rgb? = null
    private var lastRawLight: GrandCinemaRoomLight? = null
    private var visibilityAlpha: Float = 1f
    private var opaqueBackdropSealed: Boolean = true

    private fun <T : Resource> own(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    fun mount(
        parent: Entity,
        geometry: GrandCinemaRoomGeometry,
        floorBitmaps: List<Bitmap>,
        ceilingBitmaps: List<Bitmap>,
        sideWingBitmap: Bitmap,
        dynamic: Boolean,
    ) {
        val w = geometry.halfRoomWidth
        val d = (geometry.backZ - geometry.frontZ) * 0.5f
        val centerZ = geometry.frontZ + d
        val height = geometry.ceilingY - geometry.floorY

        val horizontalPositions =
            listOf(
                Vector3(-w, 0f, -d),
                Vector3(w, 0f, -d),
                Vector3(-w, 0f, d),
                Vector3(w, 0f, d),
            )
        val horizontalIndices = listOf(0, 2, 1, 1, 2, 3)
        val horizontalNormals = List(4) { Vector3(0f, 1f, 0f) }
        val planeBounds = BoundingBox(Vector3(0f, 0f, 0f), Vector3(w, 0.01f, d))

        val plane =
            own(
                MeshResource.createWithMeshModel(
                    MeshModel(
                        positions = horizontalPositions,
                        triangleIndices = horizontalIndices,
                        normals = horizontalNormals,
                        // PICO maps top bitmap row to v = 1; both surfaces face the same screen wall.
                        uv0 = listOf(Vector2(0f, 1f), Vector2(1f, 1f), Vector2(0f, 0f), Vector2(1f, 0f)),
                    ),
                    planeBounds,
                    "PureVideoGrandCinemaPlane",
                )
            )
        // Horizontally mirrored UV mesh (positive scale, identical winding/normals) lets right-half
        // strips 11..6 reuse left-half bitmaps 0..5 for bit-exact semi-elliptical canopy symmetry.
        val planeMirroredUV =
            own(
                MeshResource.createWithMeshModel(
                    MeshModel(
                        positions = horizontalPositions,
                        triangleIndices = horizontalIndices,
                        normals = horizontalNormals,
                        uv0 = listOf(Vector2(1f, 1f), Vector2(0f, 1f), Vector2(1f, 0f), Vector2(0f, 0f)),
                    ),
                    planeBounds,
                    "PureVideoGrandCinemaPlaneMirrored",
                )
            )

        fun texture(bitmap: Bitmap): MaterialTextureParameter {
            val options =
                TextureCreateOption().apply {
                    textureEncoding = TextureEncoding.SRGB
                    mipmapMode = TextureMipmapMode.GENERATE_ALL
                }
            val sampler =
                MaterialTextureSampler().apply {
                    sWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                    tWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                    magFilter = SamplerMagFilter.LINEAR
                    minFilter = SamplerMinFilter.LINEAR_MIPMAP_LINEAR
                }
            return MaterialTextureParameter(own(TextureResource.create(bitmap, options)), sampler, 0)
        }

        fun attachHorizontal(
            mesh: MeshResource,
            y: Float,
            z: Float,
            mask: MaterialTextureParameter? = null,
            strip: Int? = null,
            parentOverride: Entity? = null,
            additiveLightSurface: Boolean = strip != null,
        ): UnlitMaterial {
            val mode = if (additiveLightSurface) BlendingMode.ADD else BlendingMode.OPAQUE
            val material = own(UnlitMaterial.create(mode))
            material.setDepthTest(true)
            material.setDepthWrite(!additiveLightSurface)
            material.setCullingMode(MaterialCullingMode.NONE)
            material.setBaseColor(Color4(0f, 0f, 0f, 1f))
            if (mask != null) material.setBaseColorTextureParameter(mask)
            val child = ModelEntity(mesh, material)
            try {
                val root = parentOverride ?: if (strip == null) parent else checkNotNull(strips)
                val pitch = CINEMA_FRAME_WIDTH / ROOM_ZONES
                val x = if (strip == null) 0f else (strip + 0.5f - ROOM_ZONES * 0.5f) * pitch
                child.surfaceTransform.setPosition(Vector3(x, y, z))
                if (strip != null) {
                    child.surfaceTransform.setScaleVector(
                        Vector3(GrandCinemaLightMask.SPAN * pitch / (2f * w), 1f, 1f)
                    )
                }
                check(root.addChild(child)) { "Cannot attach cinema room surface" }
                if (!additiveLightSurface) {
                    backingEntities.add(child)
                } else if (strip == null) {
                    lightEntities.add(child)
                }
            } catch (error: Exception) {
                runCatching { child.destroy() }
                throw error
            }
            return material
        }

        fun attachSideWing(rightSide: Boolean, mask: MaterialTextureParameter): Pair<Entity, UnlitMaterial> {
            val (meshModel, bounds) = buildCurvedSideWingModel(rightSide = rightSide, startZ = geometry.screenZ - 0.04f)
            val mesh =
                own(
                    MeshResource.createWithMeshModel(
                        meshModel,
                        bounds,
                        if (rightSide) "PureVideoGrandCinemaSideWingRight" else "PureVideoGrandCinemaSideWingLeft",
                    )
                )
            val material = own(UnlitMaterial.create(BlendingMode.ADD))
            material.setDepthTest(true)
            material.setDepthWrite(false)
            material.setCullingMode(MaterialCullingMode.NONE)
            material.setBaseColor(Color4(0f, 0f, 0f, 1f))
            material.setBaseColorTextureParameter(mask)
            val child = ModelEntity(mesh, material)
            try {
                val xEdge = (geometry.screenWidth * 0.5f + 0.02f) * (if (rightSide) 1f else -1f)
                child.surfaceTransform
                    .setPosition(Vector3(xEdge, geometry.floorY, 0f))
                    .setScaleVector(Vector3(1f, height.coerceAtLeast(1f), 1f))
                check(parent.addChild(child)) { "Cannot attach cinema side wing" }
                lightEntities.add(child)
            } catch (error: Exception) {
                runCatching { child.destroy() }
                throw error
            }
            return child to material
        }

        mountedFloorY = geometry.floorY
        mountedCeilingY = geometry.ceilingY
        val ceilingGroup = Entity().also { check(parent.addChild(it)) }
        ceilingBacking = ceilingGroup

        // Pure-black opaque backing planes occlude the backdrop dome ONLY while the pure-black
        // dome is fully sealed; additive floor/ceiling/side-wing reflections dissolve cleanly to
        // 100% transparent over an opening passthrough/dimmed curtain with zero black slabs.
        attachHorizontal(plane, geometry.floorY - 0.015f, centerZ, additiveLightSurface = false)
        attachHorizontal(plane, geometry.ceilingY + 0.015f, centerZ, parentOverride = ceilingGroup, additiveLightSurface = false)

        val sideWingMask = texture(sideWingBitmap)
        val (leftWing, leftWingMat) = attachSideWing(rightSide = false, mask = sideWingMask)
        val (rightWing, rightWingMat) = attachSideWing(rightSide = true, mask = sideWingMask)
        leftSideWingEntity = leftWing
        rightSideWingEntity = rightWing
        leftSideWingMat = leftWingMat
        rightSideWingMat = rightWingMat

        if (dynamic) {
            val stripRoot = Entity().also { check(parent.addChild(it)) }
            strips = stripRoot
            lightEntities.add(stripRoot)
            val ceilStripGroup = Entity().also { check(stripRoot.addChild(it)) }
            ceilingStrips = ceilStripGroup
            val floorMasks = floorBitmaps.map(::texture)
            val ceilingMasks = ceilingBitmaps.map(::texture)
            val halfZones = ROOM_ZONES / 2
            repeat(ROOM_ZONES) { i ->
                val isRightHalf = i >= halfZones
                val pairIdx = (if (isRightHalf) ROOM_ZONES - 1 - i else i).coerceIn(0, floorMasks.lastIndex)
                val stripMesh = if (isRightHalf) planeMirroredUV else plane
                floorLights.add(attachHorizontal(stripMesh, geometry.floorY, centerZ, floorMasks[pairIdx], i))
                ceilingLights.add(
                    attachHorizontal(
                        stripMesh,
                        geometry.ceilingY,
                        centerZ,
                        ceilingMasks[pairIdx.coerceIn(0, ceilingMasks.lastIndex)],
                        i,
                        parentOverride = ceilStripGroup,
                    )
                )
            }
        } else {
            floorLights.add(
                attachHorizontal(
                    mesh = plane,
                    y = geometry.floorY,
                    z = centerZ,
                    mask = texture(floorBitmaps.first()),
                    additiveLightSurface = true,
                )
            )
            ceilingLights.add(
                attachHorizontal(
                    mesh = plane,
                    y = geometry.ceilingY,
                    z = centerZ,
                    mask = texture(ceilingBitmaps.first()),
                    parentOverride = ceilingGroup,
                    additiveLightSurface = true,
                )
            )
            setLight(GrandCinemaRoomLight.uniform(Rgb(0.135f, 0.142f, 0.154f)))
        }
        // Matte pure-black front backing wall behind the giant screen frame (tall enough for max 7.45m
        // height + max 0.72m above-screen danmaku ceiling clearance so no gap ever opens when lifted).
        val frontWallH =
            maxOf(
                height,
                CINEMA_MAX_HEIGHT +
                    CINEMA_BOTTOM_CLEARANCE +
                    maxOf(CINEMA_TOP_CLEARANCE, STAGE_SINGLE_ROW_DANMAKU_MAX_TOP_CLEARANCE_METERS) +
                    0.4f,
            )
        val frontWallW = maxOf(CINEMA_FRAME_WIDTH + 6f, geometry.halfRoomWidth * 2f)
        val fullFrontWall = own(MeshResource.createVideoPanel(frontWallW, frontWallH, 0f))
        attachHorizontal(fullFrontWall, geometry.floorY + frontWallH * 0.5f, geometry.frontZ, additiveLightSurface = false)
    }

    fun matchGeometry(width: Float, roomHeight: Float) {
        strips?.surfaceTransform?.setScaleVector(Vector3(width / CINEMA_FRAME_WIDTH, 1f, 1f))
        val targetCeilingY = mountedFloorY + roomHeight
        val deltaY = targetCeilingY - mountedCeilingY
        ceilingBacking?.surfaceTransform?.setPosition(Vector3(0f, deltaY, 0f))
        ceilingStrips?.surfaceTransform?.setPosition(Vector3(0f, deltaY, 0f))
        val safeH = roomHeight.coerceAtLeast(1f)
        val xEdge = width * 0.5f + 0.02f
        leftSideWingEntity?.surfaceTransform
            ?.setPosition(Vector3(-xEdge, mountedFloorY, 0f))
            ?.setScaleVector(Vector3(1f, safeH, 1f))
        rightSideWingEntity?.surfaceTransform
            ?.setPosition(Vector3(xEdge, mountedFloorY, 0f))
            ?.setScaleVector(Vector3(1f, safeH, 1f))
    }

    fun setVisibilityAlpha(alpha: Float, opaqueBackdropSealed: Boolean = true) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        val alphaChanged = kotlin.math.abs(clamped - visibilityAlpha) > 1e-4f
        visibilityAlpha = clamped
        this.opaqueBackdropSealed = opaqueBackdropSealed
        val showLight = clamped > 0.002f
        val showBacking = opaqueBackdropSealed && clamped >= 0.99f
        for (entity in lightEntities) {
            if (entity.valid) entity.enabled = showLight
        }
        for (entity in backingEntities) {
            if (entity.valid) entity.enabled = showBacking
        }
        if (alphaChanged) {
            lastRawLight?.let { applyLight(it, force = true) }
        }
    }

    fun setLight(light: GrandCinemaRoomLight) {
        applyLight(light, force = false)
    }

    private fun applyLight(light: GrandCinemaRoomLight, force: Boolean) {
        lastRawLight = light
        val diffused =
            GrandCinemaRoomLight(
                ceiling = diffuseHorizontalZones(light.ceiling),
                floor = diffuseHorizontalZones(light.floor),
            )
        val alpha = visibilityAlpha
        val ceilGain = CINEMA_CEILING_LIGHT_GAIN * alpha
        val floorGain = CINEMA_FLOOR_LIGHT_GAIN * alpha
        val sideGain = CINEMA_SIDE_WING_LIGHT_GAIN * alpha
        fun update(materials: List<UnlitMaterial>, next: List<Rgb>, last: List<Rgb>?, gain: Float) {
            for (i in materials.indices) {
                val c = next[i]
                if (force || c != last?.get(i)) {
                    materials[i].setBaseColor(linearRgbToUnlitColor4(c, gain))
                }
            }
        }
        update(ceilingLights, diffused.ceiling, previousDiffused?.ceiling, ceilGain)
        update(floorLights, diffused.floor, previousDiffused?.floor, floorGain)
        val leftSide = sideWallBounce(diffused, rightSide = false)
        val rightSide = sideWallBounce(diffused, rightSide = true)
        if (force || leftSide != previousLeftSide) {
            leftSideWingMat?.setBaseColor(linearRgbToUnlitColor4(leftSide, sideGain))
            previousLeftSide = leftSide
        }
        if (force || rightSide != previousRightSide) {
            rightSideWingMat?.setBaseColor(linearRgbToUnlitColor4(rightSide, sideGain))
            previousRightSide = rightSide
        }
        previousDiffused = diffused
    }

    override fun close() {
        strips = null
        ceilingBacking = null
        ceilingStrips = null
        leftSideWingMat = null
        rightSideWingMat = null
        leftSideWingEntity = null
        rightSideWingEntity = null
        previousDiffused = null
        previousLeftSide = null
        previousRightSide = null
        lastRawLight = null
        visibilityAlpha = 1f
        opaqueBackdropSealed = true
        backingEntities.clear()
        lightEntities.clear()
        floorLights.clear()
        ceilingLights.clear()
        // Release materials before their textures even on partial/failed mount.
        for (resource in resources.asReversed()) runCatching { resource.close() }
        resources.clear()
    }
}

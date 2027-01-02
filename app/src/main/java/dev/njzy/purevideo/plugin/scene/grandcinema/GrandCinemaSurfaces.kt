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
import dev.njzy.purevideo.ui.Rgb
import kotlin.math.pow

// Calibrated linear-radiance gains matching PICO Filament's sRGB-decoded UnlitMaterial Color4
// and Apple Vision Pro's native Cinema Environment exposure curve (~45-85/255 translucent bright
// pools, crisp diagonal architectural creases at ±8.2 m matte side walls, exact #000000 on black).
internal const val CINEMA_FLOOR_LIGHT_GAIN = 0.92f
internal const val CINEMA_CEILING_LIGHT_GAIN = 0.78f
internal const val CINEMA_BROAD_FLOOR_GAIN = 0.22f
internal const val CINEMA_BROAD_CEILING_GAIN = 0.20f
internal const val CINEMA_SIDE_WALL_LIGHT_GAIN = 0.09f

/**
 * Encodes a linear radiance value in `[0, 1]` to sRGB for PICO Spatial SDK's `UnlitMaterial.setBaseColor`,
 * which decodes `Color4` from sRGB to linear light before multiplying with `TextureEncoding.SRGB` masks.
 * Encoding here preserves exact linear additive superposition across the 12 localized strips, broad
 * Lambertian bounce planes, and ultra-dark matte side walls while preventing mid/low-light crush.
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

/** Caller owns the bitmaps and destroys the parent entity tree BEFORE calling [close]. */
internal class GrandCinemaSurfaces : AutoCloseable {
    private val resources = mutableListOf<Resource>()
    private val floorLights = ArrayList<UnlitMaterial>()
    private val ceilingLights = ArrayList<UnlitMaterial>()
    private var floorBroadBounce: UnlitMaterial? = null
    private var ceilingBroadBounce: UnlitMaterial? = null
    private var leftWallLight: UnlitMaterial? = null
    private var rightWallLight: UnlitMaterial? = null
    private var strips: Entity? = null
    private var previousRaw: GrandCinemaRoomLight? = null
    private var previousDiffused: GrandCinemaRoomLight? = null

    private fun <T : Resource> own(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    fun mount(
        parent: Entity,
        geometry: GrandCinemaRoomGeometry,
        floor: Bitmap,
        ceiling: Bitmap,
        sideWall: Bitmap,
        broadFloor: Bitmap? = null,
        broadCeiling: Bitmap? = null,
        dynamic: Boolean,
    ) {
        val w = geometry.boxHalfWidth
        val d = (geometry.backZ - geometry.frontZ) * 0.5f
        val centerZ = geometry.frontZ + d
        val height = geometry.ceilingY - geometry.floorY

        val horizontalModel =
            MeshModel(
                positions =
                    listOf(
                        Vector3(-w, 0f, -d),
                        Vector3(w, 0f, -d),
                        Vector3(-w, 0f, d),
                        Vector3(w, 0f, d),
                    ),
                triangleIndices = listOf(0, 2, 1, 1, 2, 3),
                normals = List(4) { Vector3(0f, 1f, 0f) },
                // PICO maps top bitmap row to v = 1; both surfaces face the same screen wall.
                uv0 = listOf(Vector2(0f, 1f), Vector2(1f, 1f), Vector2(0f, 0f), Vector2(1f, 0f)),
            )
        val planeBounds = BoundingBox(Vector3(0f, 0f, 0f), Vector3(w, 0.01f, d))
        val plane = own(MeshResource.createWithMeshModel(horizontalModel, planeBounds, "PureVideoGrandCinemaPlane"))
        val frontWall = own(MeshResource.createVideoPanel(w * 2f, height, 0f))

        // Undecorated pure matte architectural side-wall quad: u=0 at screen wall (-d), u=1 at back wall (+d).
        val halfH = height * 0.5f
        val sideWallModel =
            MeshModel(
                positions =
                    listOf(
                        Vector3(0f, -halfH, -d),
                        Vector3(0f, -halfH, d),
                        Vector3(0f, halfH, -d),
                        Vector3(0f, halfH, d),
                    ),
                triangleIndices = listOf(0, 1, 2, 2, 1, 3),
                normals = List(4) { Vector3(1f, 0f, 0f) },
                uv0 = listOf(Vector2(0f, 0f), Vector2(1f, 0f), Vector2(0f, 1f), Vector2(1f, 1f)),
            )
        val sideBounds = BoundingBox(Vector3(0f, 0f, 0f), Vector3(0.01f, halfH, d))
        val sideWallMesh = own(MeshResource.createWithMeshModel(sideWallModel, sideBounds, "PureVideoGrandCinemaSideWall"))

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
        ): UnlitMaterial {
            val mode = if (strip == null) BlendingMode.OPAQUE else BlendingMode.ADD
            val material = own(UnlitMaterial.create(mode))
            material.setDepthTest(true)
            material.setDepthWrite(strip == null)
            material.setCullingMode(MaterialCullingMode.NONE)
            material.setBaseColor(Color4(0f, 0f, 0f, 1f))
            if (mask != null) material.setBaseColorTextureParameter(mask)
            val child = ModelEntity(mesh, material)
            try {
                val root = if (strip == null) parent else checkNotNull(strips)
                val pitch = CINEMA_FRAME_WIDTH / ROOM_ZONES
                val x = if (strip == null) 0f else (strip + 0.5f - ROOM_ZONES * 0.5f) * pitch
                child.surfaceTransform.setPosition(Vector3(x, y, z))
                if (strip != null) {
                    child.surfaceTransform.setScaleVector(
                        Vector3(GrandCinemaLightMask.SPAN * pitch / (2f * w), 1f, 1f)
                    )
                }
                check(root.addChild(child)) { "Cannot attach cinema room surface" }
            } catch (error: Exception) {
                runCatching { child.destroy() }
                throw error
            }
            return material
        }

        fun attachSideWall(xPos: Float, mask: MaterialTextureParameter): UnlitMaterial {
            val material = own(UnlitMaterial.create(BlendingMode.OPAQUE))
            material.setDepthTest(true)
            material.setDepthWrite(true)
            material.setCullingMode(MaterialCullingMode.NONE)
            material.setBaseColor(Color4(0f, 0f, 0f, 1f))
            material.setBaseColorTextureParameter(mask)
            val child = ModelEntity(sideWallMesh, material)
            try {
                child.surfaceTransform.setPosition(Vector3(xPos, geometry.floorY + halfH, centerZ))
                check(parent.addChild(child)) { "Cannot attach cinema side wall" }
            } catch (error: Exception) {
                runCatching { child.destroy() }
                throw error
            }
            return material
        }

        val sideWallMask = texture(sideWall)
        if (dynamic) {
            // Opaque backing occludes the backdrop curtain; 1 broad Lambertian room-wide plane +
            // 12 narrow local strips combine cleanly without depth write for Apple Vision Pro creases.
            attachHorizontal(plane, geometry.floorY - 0.015f, centerZ)
            attachHorizontal(plane, geometry.ceilingY + 0.015f, centerZ)
            if (broadFloor != null) {
                floorBroadBounce = attachBroadBounce(parent, plane, geometry.floorY - 0.005f, centerZ, texture(broadFloor))
            }
            if (broadCeiling != null) {
                ceilingBroadBounce = attachBroadBounce(parent, plane, geometry.ceilingY + 0.005f, centerZ, texture(broadCeiling))
            }
            strips = Entity().also { check(parent.addChild(it)) }
            val floorMask = texture(floor)
            val ceilingMask = texture(ceiling)
            repeat(ROOM_ZONES) { i ->
                floorLights.add(attachHorizontal(plane, geometry.floorY, centerZ, floorMask, i))
                ceilingLights.add(attachHorizontal(plane, geometry.ceilingY, centerZ, ceilingMask, i))
            }
            leftWallLight = attachSideWall(-w, sideWallMask)
            rightWallLight = attachSideWall(w, sideWallMask)
        } else {
            floorLights.add(attachHorizontal(plane, geometry.floorY, centerZ, texture(floor)))
            ceilingLights.add(attachHorizontal(plane, geometry.ceilingY, centerZ, texture(ceiling)))
            leftWallLight = attachSideWall(-w, sideWallMask)
            rightWallLight = attachSideWall(w, sideWallMask)
            setLight(GrandCinemaRoomLight.uniform(Rgb(0.095f, 0.102f, 0.114f)))
        }
        // Matte pure-black front backing wall behind the 14m screen frame
        attachHorizontal(frontWall, geometry.floorY + halfH, geometry.frontZ)
    }

    private fun attachBroadBounce(
        parent: Entity,
        mesh: MeshResource,
        y: Float,
        z: Float,
        mask: MaterialTextureParameter,
    ): UnlitMaterial {
        val material = own(UnlitMaterial.create(BlendingMode.ADD))
        material.setDepthTest(true)
        material.setDepthWrite(false)
        material.setCullingMode(MaterialCullingMode.NONE)
        material.setBaseColor(Color4(0f, 0f, 0f, 1f))
        material.setBaseColorTextureParameter(mask)
        val child = ModelEntity(mesh, material)
        try {
            child.surfaceTransform.setPosition(Vector3(0f, y, z))
            check(parent.addChild(child)) { "Cannot attach broad bounce surface" }
        } catch (error: Exception) {
            runCatching { child.destroy() }
            throw error
        }
        return material
    }

    fun matchWidth(width: Float) {
        strips?.surfaceTransform?.setScaleVector(Vector3(width / CINEMA_FRAME_WIDTH, 1f, 1f))
    }

    fun setLight(light: GrandCinemaRoomLight) {
        val diffused =
            GrandCinemaRoomLight(
                ceiling = diffuseHorizontalZones(light.ceiling),
                floor = diffuseHorizontalZones(light.floor),
            )
        fun update(materials: List<UnlitMaterial>, next: List<Rgb>, last: List<Rgb>?, gain: Float) {
            for (i in materials.indices) {
                val c = next[i]
                if (c != last?.get(i)) {
                    materials[i].setBaseColor(linearRgbToUnlitColor4(c, gain))
                }
            }
        }
        update(ceilingLights, diffused.ceiling, previousDiffused?.ceiling, CINEMA_CEILING_LIGHT_GAIN)
        update(floorLights, diffused.floor, previousDiffused?.floor, CINEMA_FLOOR_LIGHT_GAIN)

        val broadC = broadSurfaceBounce(light.ceiling)
        val prevBroadC = previousRaw?.let { broadSurfaceBounce(it.ceiling) }
        if (broadC != prevBroadC) {
            ceilingBroadBounce?.setBaseColor(linearRgbToUnlitColor4(broadC, CINEMA_BROAD_CEILING_GAIN))
        }
        val broadF = broadSurfaceBounce(light.floor)
        val prevBroadF = previousRaw?.let { broadSurfaceBounce(it.floor) }
        if (broadF != prevBroadF) {
            floorBroadBounce?.setBaseColor(linearRgbToUnlitColor4(broadF, CINEMA_BROAD_FLOOR_GAIN))
        }

        val leftC = sideWallBounce(light, rightSide = false)
        val prevLeftC = previousRaw?.let { sideWallBounce(it, rightSide = false) }
        if (leftC != prevLeftC) {
            leftWallLight?.setBaseColor(linearRgbToUnlitColor4(leftC, CINEMA_SIDE_WALL_LIGHT_GAIN))
        }
        val rightC = sideWallBounce(light, rightSide = true)
        val prevRightC = previousRaw?.let { sideWallBounce(it, rightSide = true) }
        if (rightC != prevRightC) {
            rightWallLight?.setBaseColor(linearRgbToUnlitColor4(rightC, CINEMA_SIDE_WALL_LIGHT_GAIN))
        }
        previousRaw = light
        previousDiffused = diffused
    }

    override fun close() {
        strips = null
        previousRaw = null
        previousDiffused = null
        floorLights.clear()
        ceilingLights.clear()
        floorBroadBounce = null
        ceilingBroadBounce = null
        leftWallLight = null
        rightWallLight = null
        // Release materials before their textures even on partial/failed mount.
        for (resource in resources.asReversed()) runCatching { resource.close() }
        resources.clear()
    }
}

package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import com.pico.spatial.core.ecs.BoundingBox
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.*
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector2
import com.pico.spatial.core.math.Vector3

// 巨幕影厅地板和天花板共用此亮度倍率，静态和动态光影均生效。1.00f 为原亮度，1.25f 为 125%。
// 仅缩放反射光的 RGB，保留随画面变化的明暗和从银幕向座位方向的距离衰减。
private const val CINEMA_LIGHT_GAIN = 1.25f

/** The caller owns the bitmaps and destroys the parent tree before close(). */
internal class CinemaRoomSurfaces {
    private val resources = mutableListOf<Resource>()
    private val floorLights = ArrayList<UnlitMaterial>()
    private val ceilingLights = ArrayList<UnlitMaterial>()
    private var strips: Entity? = null
    private var previous: CinemaRoomLight? = null

    private fun <T : Resource> own(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    fun mount(parent: Entity, geometry: CinemaRoomGeometry, floor: Bitmap, ceiling: Bitmap, dynamic: Boolean) {
        val w = geometry.halfRoomWidth
        val d = (geometry.backZ - geometry.frontZ) * 0.5f
        val centerZ = geometry.frontZ + d
        val model = MeshModel(
            positions = listOf(
                Vector3(-w, 0f, -d), Vector3(w, 0f, -d),
                Vector3(-w, 0f, d), Vector3(w, 0f, d),
            ),
            triangleIndices = listOf(0, 2, 1, 1, 2, 3),
            normals = List(4) { Vector3(0f, 1f, 0f) },
            // PICO maps the top bitmap row to v=1. Both surfaces face the same screen wall.
            uv0 = listOf(Vector2(0f, 1f), Vector2(1f, 1f), Vector2(0f, 0f), Vector2(1f, 0f)),
        )
        val bounds = BoundingBox(Vector3(0f, 0f, 0f), Vector3(w, 0.01f, d))
        val plane = own(MeshResource.createWithMeshModel(model, bounds, "PureVideoRoom"))
        val height = geometry.ceilingY - geometry.floorY
        val wall = own(MeshResource.createVideoPanel(w * 2f, height, 0f))

        fun texture(bitmap: Bitmap): MaterialTextureParameter {
            val options = TextureCreateOption().apply {
                textureEncoding = TextureEncoding.SRGB
                mipmapMode = TextureMipmapMode.GENERATE_ALL
            }
            val sampler = MaterialTextureSampler().apply {
                sWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                tWrapMode = SamplerWrapMode.CLAMP_TO_EDGE
                magFilter = SamplerMagFilter.LINEAR
                minFilter = SamplerMinFilter.LINEAR_MIPMAP_LINEAR
            }
            return MaterialTextureParameter(own(TextureResource.create(bitmap, options)), sampler, 0)
        }

        fun attach(
            mesh: MeshResource, y: Float, z: Float,
            mask: MaterialTextureParameter? = null, strip: Int? = null,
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
                child.roomTransform.setPosition(Vector3(x, y, z))
                if (strip != null) {
                    child.roomTransform.setScaleVector(Vector3(CinemaLightMask.SPAN * pitch / (2f * w), 1f, 1f))
                }
                check(root.addChild(child)) { "Cannot attach cinema room surface" }
            } catch (error: Exception) {
                runCatching { child.destroy() }
                throw error
            }
            return material
        }

        if (dynamic) {
            // An opaque backing occludes the stage curtain. The lights overlap without
            // writing depth, so their contribution is independent of transparent draw order.
            attach(plane, geometry.floorY - 0.015f, centerZ)
            attach(plane, geometry.ceilingY + 0.015f, centerZ)
            strips = Entity().also { check(parent.addChild(it)) }
            val floorMask = texture(floor)
            val ceilingMask = texture(ceiling)
            repeat(ROOM_ZONES) { i ->
                floorLights.add(attach(plane, geometry.floorY, centerZ, floorMask, i))
                ceilingLights.add(attach(plane, geometry.ceilingY, centerZ, ceilingMask, i))
            }
        } else {
            floorLights.add(attach(plane, geometry.floorY, centerZ, texture(floor)))
            ceilingLights.add(attach(plane, geometry.ceilingY, centerZ, texture(ceiling)))
            setLight(CinemaRoomLight.uniform(Rgb(0.23f, 0.23f, 0.23f)))
        }
        attach(wall, geometry.floorY + height * 0.5f, geometry.frontZ)
    }

    fun matchWidth(width: Float) {
        strips?.roomTransform?.setScaleVector(Vector3(width / CINEMA_FRAME_WIDTH, 1f, 1f))
    }

    fun setLight(light: CinemaRoomLight) {
        val gain = CINEMA_LIGHT_GAIN
        fun update(materials: List<UnlitMaterial>, next: List<Rgb>, last: List<Rgb>?) {
            for (i in materials.indices) {
                val c = next[i]
                if (c != last?.get(i)) materials[i].setBaseColor(Color4(c.r * gain, c.g * gain, c.b * gain, 1f))
            }
        }
        update(ceilingLights, light.ceiling, previous?.ceiling)
        update(floorLights, light.floor, previous?.floor)
        previous = light
    }

    fun close() {
        strips = null
        previous = null
        floorLights.clear()
        ceilingLights.clear()
        // Reverse order also handles a failed mount, releasing materials before their textures.
        for (resource in resources.asReversed()) runCatching { resource.close() }
        resources.clear()
    }
}

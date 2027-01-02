package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.plugin.HOST_CAP_GLB_SCENE
import dev.njzy.purevideo.core.plugin.HOST_CAP_STAGE_SCENE
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
import dev.njzy.purevideo.core.scene.SCENE_ID_PASSTHROUGH
import dev.njzy.purevideo.core.scene.external.*
import dev.njzy.purevideo.core.scene.resolveEffectiveSceneState
import dev.njzy.purevideo.core.source.Failure
import dev.njzy.purevideo.plugin.scene.grandcinema.GrandCinemaRoomLight
import dev.njzy.purevideo.plugin.scene.grandcinema.GrandCinemaScenePlugin
import dev.njzy.purevideo.ui.Rgb
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GlbInspectorAndScenePackageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun locateSampleSceneZip(): File {
        val candidates =
            listOf(
                File("src/main/assets/scene_catalog/architectural_hall.pvscene.zip"),
                File("app/src/main/assets/scene_catalog/architectural_hall.pvscene.zip"),
            )
        return candidates.firstOrNull { it.isFile }
            ?: error("architectural_hall.pvscene.zip not found from cwd=${File(".").absolutePath}")
    }

    private fun buildMinimalGlb(
        triangleCount: Int = 2,
        nodeNames: List<String> = listOf("RoomWall", "FloorBounce"),
        embeddedImageHeader: ByteArray? = null,
        extraImageUri: String? = null,
    ): ByteArray {
        val bin = ByteArrayOutputStream()
        val bufferViews = mutableListOf<String>()
        val images = mutableListOf<String>()
        if (embeddedImageHeader != null) {
            bufferViews += """{"buffer":0,"byteOffset":0,"byteLength":${embeddedImageHeader.size}}"""
            images += """{"bufferView":0,"mimeType":"image/png"}"""
            bin.write(embeddedImageHeader)
            while (bin.size() % 4 != 0) bin.write(0)
        }
        if (extraImageUri != null) {
            images += """{"uri":"$extraImageUri"}"""
        }
        val vertexCount = triangleCount * 3
        val nodesJson =
            nodeNames.mapIndexed { idx, name ->
                if (idx == 0) """{"name":"$name","mesh":0}""" else """{"name":"$name"}"""
            }.joinToString(",")
        val json =
            """
            {
              "asset":{"version":"2.0"},
              "scenes":[{"nodes":[0]}],
              "nodes":[$nodesJson],
              "meshes":[{"name":"Main","primitives":[{"attributes":{"POSITION":0},"mode":4}]}],
              "accessors":[{"componentType":5126,"count":$vertexCount,"type":"VEC3"}],
              "buffers":[{"byteLength":${bin.size()}}],
              "bufferViews":[${bufferViews.joinToString(",")}],
              "images":[${images.joinToString(",")}]
            }
            """.trimIndent().toByteArray(Charsets.UTF_8)
        val jsonPad = (4 - (json.size % 4)) % 4
        val paddedJson = json + ByteArray(jsonPad) { ' '.code.toByte() }
        val binBytes = bin.toByteArray()
        val hasBin = binBytes.isNotEmpty()
        val totalLen = 12 + 8 + paddedJson.size + (if (hasBin) 8 + binBytes.size else 0)
        val out = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN)
        out.putInt(0x46546C67)
        out.putInt(2)
        out.putInt(totalLen)
        out.putInt(paddedJson.size)
        out.putInt(0x4E4F534A)
        out.put(paddedJson)
        if (hasBin) {
            out.putInt(binBytes.size)
            out.putInt(0x004E4942)
            out.put(binBytes)
        }
        return out.array()
    }

    private fun fakePngHeader(width: Int, height: Int): ByteArray {
        val bb = ByteBuffer.allocate(32).order(ByteOrder.BIG_ENDIAN)
        bb.put(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A))
        bb.putInt(13) // IHDR length
        bb.put("IHDR".toByteArray(Charsets.US_ASCII))
        bb.putInt(width)
        bb.putInt(height)
        return bb.array()
    }

    private fun zipEntries(entries: Map<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun sampleManifestJson(
        id: String = "community.test_hall",
        minAppVersion: String = "1.0.58",
        requiredCaps: List<String> = listOf(HOST_CAP_STAGE_SCENE, HOST_CAP_GLB_SCENE),
        bindingNode: String = "RoomWall",
    ): String =
        """
        {
          "id": "$id",
          "type": "scene",
          "name": "测试 3D 影厅",
          "subtitle": "社区示例",
          "version": "1.0.0",
          "apiVersion": 1,
          "minAppVersion": "$minAppVersion",
          "requiredHostCapabilities": [${requiredCaps.joinToString(",") { "\"$it\"" }}],
          "author": "Tester",
          "model": "theater.glb",
          "backdrop": "pure_black",
          "screen": { "width": 14.0, "aspect": 2.39, "centerY": 3.529, "frontZ": -0.1, "domeRadius": 22.0 },
          "seats": [
            { "id": "front_floor", "row": "front", "rowLabel": "前", "level": "floor", "levelLabel": "一楼", "screenZ": -7.0, "floorY": 0.0 },
            { "id": "back_balcony", "row": "back", "rowLabel": "后", "level": "balcony", "levelLabel": "包厢", "screenZ": -13.0, "floorY": -2.0 }
          ],
          "lighting": {
            "supportsDynamic": true,
            "gain": 1.0,
            "pointLights": [
              { "id": "center", "position": [0, 3.5, 2.5], "zone": "center", "intensity": 1200, "attenuationRadius": 20 }
            ],
            "emissiveBindings": [
              { "nodeName": "$bindingNode", "zone": "left", "weight": 0.2, "staticWeight": 0.08 }
            ]
          }
        }
        """.trimIndent()

    @Test
    fun bundledSampleArchitecturalHallZip_passesGlbInspectionAndImportsWithoutTouchingGrandCinema() {
        val sampleZip = locateSampleSceneZip()
        val zipBytes = sampleZip.readBytes()

        var manifestRaw: String? = null
        var glbBytes: ByteArray? = null
        ZipInputStream(zipBytes.inputStream()).use { zis ->
            while (true) {
                val e = zis.nextEntry ?: break
                when (e.name) {
                    "manifest.json" -> manifestRaw = zis.readBytes().toString(Charsets.UTF_8)
                    "theater.glb" -> glbBytes = zis.readBytes()
                }
                zis.closeEntry()
            }
        }
        val manifest = parseSceneManifestJson(requireNotNull(manifestRaw))
        val glb = requireNotNull(glbBytes)
        assertEquals("sample.architectural_hall", manifest.id)
        assertEquals(6, manifest.seats.size)
        assertTrue(manifest.lighting.pointLights.size >= 3)
        assertTrue(manifest.lighting.emissiveBindings.isNotEmpty())

        val report =
            GlbInspector.inspectBytes(
                bytes = glb,
                requiredNodeNames = manifest.lighting.emissiveBindings.map { it.nodeName },
            )
        assertTrue("Sample theater.glb must pass all GPU & binding gates: ${report.errors}", report.passed)
        assertEquals(2, report.gltfVersion)
        assertTrue("Expected <= 20,000 tris, got ${report.triangleCount}", report.triangleCount in 1000..20_000)
        assertEquals(12, report.primitiveCount)
        assertEquals(2, report.imageCount)
        assertTrue(report.estimatedVramBytes in 10_000L..(16L * 1024L * 1024L))
        assertTrue(report.missingBindingNodes.isEmpty())

        // Import into isolated registry containing builtin.grand_cinema -> grand_cinema remains untouched!
        val registry = CinemaSceneRegistry().apply { register(GrandCinemaScenePlugin()) }
        val mgr =
            ScenePackageManager(
                scenesRootDir = tmp.newFolder("scenes_sample"),
                registry = registry,
                currentAppVersion = "1.0.58",
                onCacheEvict = {},
            )
        val installed = mgr.importFromZipBytes(zipBytes, installSource = "catalog", sourceUrl = "asset://scene_catalog/architectural_hall.pvscene.zip")
        assertEquals("sample.architectural_hall", installed.manifest.id)
        assertEquals(report.triangleCount, installed.triangleCount)
        assertEquals(64, installed.packageSha256.length)
        assertTrue(registry.find(SCENE_ID_GRAND_CINEMA) is GrandCinemaScenePlugin)
        val registeredSample = registry.find("sample.architectural_hall") as? DeclarativeGlbScenePlugin
        assertNotNull(registeredSample)
        assertEquals("建筑影厅", registeredSample!!.metadata.title)
        val segmentedControls = registeredSample.metadata.controls.filterIsInstance<dev.njzy.purevideo.core.scene.SceneControlSpec.Segmented>()
        assertEquals(2, segmentedControls.size)
        assertEquals("排", segmentedControls[0].sectionHeader)
        assertEquals(listOf("前", "中", "后"), segmentedControls[0].options.map { it.label })
        assertEquals(listOf("front", "middle", "back"), segmentedControls[0].options.map { it.value })
        assertEquals("高度", segmentedControls[1].sectionHeader)
        assertEquals(listOf("一楼", "包厢"), segmentedControls[1].options.map { it.label })
        assertEquals(listOf("floor", "balcony"), segmentedControls[1].options.map { it.value })

        // Verify 6-seat placement geometry on imported sample hall
        val backBalcony =
            registeredSample.manifest.screen.computePlacement(
                registeredSample.manifest.resolveSeat(mapOf(PARAM_SCENE_ROW to "back", PARAM_SCENE_LEVEL to "balcony")),
                2.39f,
            )
        assertEquals(-13f, backBalcony.screenZ, 1e-4f)
        assertEquals(-2f, backBalcony.floorY, 1e-4f)
        assertEquals(14f, backBalcony.screenWidth, 1e-4f)
    }

    @Test
    fun glbInspector_enforcesTriangleVramMissingNodeAndUriSecurityGates() {
        // 1. Valid minimal GLB passes
        val ok = GlbInspector.inspectBytes(buildMinimalGlb(triangleCount = 500), requiredNodeNames = listOf("RoomWall"))
        assertTrue(ok.passed)
        assertEquals(500, ok.triangleCount)
        assertTrue(ok.warnings.isEmpty())

        // 2. Warning band (> 150k, <= 200k) passes with warning
        val warn = GlbInspector.inspectBytes(buildMinimalGlb(triangleCount = 160_000))
        assertTrue(warn.passed)
        assertTrue(warn.warnings.any { it.contains("160000") })

        // 3. Hard triangle ceiling (> 200k) fails
        val tooManyTris = GlbInspector.inspectBytes(buildMinimalGlb(triangleCount = 200_001))
        assertFalse(tooManyTris.passed)
        assertTrue(tooManyTris.errors.any { it.contains("三角面数") })

        // 4. Hard VRAM ceiling (> 256 MiB via huge embedded PNG dimensions) fails
        val hugePngGlb = buildMinimalGlb(triangleCount = 10, embeddedImageHeader = fakePngHeader(8192, 8192))
        val tooMuchVram = GlbInspector.inspectBytes(hugePngGlb)
        assertFalse(tooMuchVram.passed)
        assertTrue(tooMuchVram.errors.any { it.contains("显存") })

        // 5. Missing emissive binding node fails
        val missingNode =
            GlbInspector.inspectBytes(
                buildMinimalGlb(nodeNames = listOf("RoomWall")),
                requiredNodeNames = listOf("RoomWall", "NonExistentCeiling"),
            )
        assertFalse(missingNode.passed)
        assertEquals(listOf("NonExistentCeiling"), missingNode.missingBindingNodes)

        // 6. Malformed header & external URI traversal fail
        assertFalse(GlbInspector.inspectBytes("NOT_A_GLB_FILE_AT_ALL_0000".toByteArray()).passed)
        val traversalGlb = buildMinimalGlb(extraImageUri = "../../etc/passwd")
        assertFalse(GlbInspector.inspectBytes(traversalGlb).passed)
    }

    @Test
    fun scenePackageManager_blocksZipSlipZipBombVersionGateAndFallsBackOnUninstall() {
        val registry = CinemaSceneRegistry()
        val evicted = mutableListOf<String>()
        val mgr =
            ScenePackageManager(
                scenesRootDir = tmp.newFolder("scenes_security"),
                registry = registry,
                currentAppVersion = "1.0.58",
                onCacheEvict = { evicted += it },
            )
        val goodGlb = buildMinimalGlb(triangleCount = 120, nodeNames = listOf("RoomWall"))

        // 1. ZIP path traversal blocked
        val zipSlip =
            zipEntries(
                mapOf(
                    "../evil.txt" to "pwn".toByteArray(),
                    "manifest.json" to sampleManifestJson().toByteArray(),
                    "theater.glb" to goodGlb,
                )
            )
        val slipErr = assertThrows(Failure::class.java) { mgr.importFromZipBytes(zipSlip) }
        assertTrue(slipErr.label.contains("路径穿越"))

        // 2. ZIP bomb (5 MiB of zeros compressing to ~5 KiB -> > 100x expansion ratio) blocked
        val bombZip =
            zipEntries(
                mapOf(
                    "manifest.json" to sampleManifestJson().toByteArray(),
                    "theater.glb" to ByteArray(5 * 1024 * 1024),
                )
            )
        val bombErr = assertThrows(Failure::class.java) { mgr.importFromZipBytes(bombZip) }
        assertTrue("Expected ZIP bomb rejection, got: ${bombErr.label}", bombErr.label.contains("ZIP 炸弹"))

        // 3. Host SemVer compatibility gate enforced
        val futureZip =
            zipEntries(
                mapOf(
                    "manifest.json" to sampleManifestJson(minAppVersion = "2.5.0").toByteArray(),
                    "theater.glb" to goodGlb,
                )
            )
        val verErr = assertThrows(Failure::class.java) { mgr.importFromZipBytes(futureZip) }
        assertTrue(verErr.label.contains("2.5.0"))

        // 4. Missing host capability blocked
        val badCapZip =
            zipEntries(
                mapOf(
                    "manifest.json" to sampleManifestJson(requiredCaps = listOf("quantum_holodeck")).toByteArray(),
                    "theater.glb" to goodGlb,
                )
            )
        val capErr = assertThrows(Failure::class.java) { mgr.importFromZipBytes(badCapZip) }
        assertTrue(capErr.label.contains("quantum_holodeck"))

        // 5. Reserved builtin.* namespace rejected for external packages
        val builtinSpoofZip =
            zipEntries(
                mapOf(
                    "manifest.json" to sampleManifestJson(id = "builtin.grand_cinema").toByteArray(),
                    "theater.glb" to goodGlb,
                )
            )
        assertThrows(Failure::class.java) { mgr.importFromZipBytes(builtinSpoofZip) }

        // 6. Valid import succeeds, registers into CinemaSceneRegistry, and uninstall falls back to passthrough
        val validZip =
            zipEntries(
                mapOf(
                    "manifest.json" to sampleManifestJson(id = "community.test_hall").toByteArray(),
                    "theater.glb" to goodGlb,
                )
            )
        val installed = mgr.importFromZipBytes(validZip)
        assertEquals("community.test_hall", installed.manifest.id)
        assertNotNull(registry.find("community.test_hall"))
        assertEquals(1, mgr.listInstalled().size)

        val activePrefs = Prefs(activeSceneId = "community.test_hall")
        assertEquals("community.test_hall", resolveEffectiveSceneState(activePrefs, registry).sceneId)

        assertTrue(mgr.uninstall("community.test_hall"))
        assertNull(registry.find("community.test_hall"))
        assertTrue(evicted.contains("community.test_hall"))
        assertEquals(SCENE_ID_PASSTHROUGH, resolveEffectiveSceneState(activePrefs, registry).sceneId)
    }

    @Test
    fun roomLightZoneResolver_mapsLeftCenterRightTopBottomAndIndexedZonesAccurately() {
        val ceiling =
            listOf(
                Rgb(1f, 0f, 0f),
                Rgb(1f, 0f, 0f),
                Rgb(0f, 1f, 0f),
                Rgb(0f, 1f, 0f),
                Rgb(0f, 0f, 1f),
                Rgb(0f, 0f, 1f),
            )
        val floor =
            listOf(
                Rgb(0.5f, 0f, 0f),
                Rgb(0.5f, 0f, 0f),
                Rgb(0f, 0.5f, 0f),
                Rgb(0f, 0.5f, 0f),
                Rgb(0f, 0f, 0.5f),
                Rgb(0f, 0f, 0.5f),
            )
        val light = GrandCinemaRoomLight(ceiling = ceiling, floor = floor)

        val left = resolveRoomLightZoneColor(light, "left")
        assertEquals(0.75f, left.r, 1e-4f)
        assertEquals(0f, left.g, 1e-4f)

        val center = resolveRoomLightZoneColor(light, "center")
        assertEquals(0.75f, center.g, 1e-4f)

        val right = resolveRoomLightZoneColor(light, "right")
        assertEquals(0.75f, right.b, 1e-4f)

        assertEquals(Rgb(1f, 0f, 0f), resolveRoomLightZoneColor(light, "ceiling_0"))
        assertEquals(Rgb(0f, 0f, 0.5f), resolveRoomLightZoneColor(light, "floor_5"))
    }
}

package dev.njzy.purevideo.core.scene

import dev.njzy.purevideo.core.plugin.DEFAULT_HOST_CAPABILITIES
import dev.njzy.purevideo.core.plugin.HOST_CAP_SCENE_LIGHT_FIELD
import dev.njzy.purevideo.core.plugin.HOST_CAP_STAGE_SCENE
import dev.njzy.purevideo.core.plugin.PluginCompatibilityStatus
import dev.njzy.purevideo.core.plugin.formatHostCapabilityLabel
import dev.njzy.purevideo.core.scene.external.SceneManifest
import dev.njzy.purevideo.core.scene.external.evaluateSceneCompatibility
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneLightFieldTest {
    private val white = Rgb(1f, 1f, 1f)
    private val warm = Rgb(0.95f, 0.45f, 0.10f)
    private val cyan = Rgb(0.10f, 0.70f, 0.95f)

    private fun buildField(pixel: (Int, Int) -> Rgb): AmbientField {
        val rgb = FloatArray(AmbientField.FLOAT_COUNT)
        var i = 0
        for (y in 0 until AmbientField.GRID_H) {
            for (x in 0 until AmbientField.GRID_W) {
                val c = pixel(x, y)
                rgb[i++] = c.r
                rgb[i++] = c.g
                rgb[i++] = c.b
            }
        }
        return AmbientField(rgb, Rgb())
    }

    @Test
    fun decodeLinearGrid2D_decodesPhysicalLinearEnergyAndPreventsSolitaryCornerShift() {
        // 1. Solitary bottom-right white corner (00:07.5): MUST NOT trim activeLeft or activeTop
        val cornerField =
            buildField { x, y ->
                if (y == AmbientField.GRID_H - 1 && x in 21..22) white else Rgb()
            }
        val cornerGrid = SceneLightFieldEngine.decodeLinearGrid2D(cornerField)
        assertTrue(cornerGrid.isValid)
        assertEquals(AmbientField.GRID_W, cornerGrid.width)
        assertEquals(AmbientField.GRID_H, cornerGrid.height)
        assertEquals("Solitary corner must NEVER trigger left/right bar trim", 0, cornerGrid.activeLeft)
        assertEquals("Solitary corner must NEVER trigger top/bottom bar trim", 0, cornerGrid.activeTop)
        assertEquals(1f, cornerGrid.sampleLinear(21, AmbientField.GRID_H - 1).r, 1e-6f)
        assertEquals(0f, cornerGrid.sampleLinear(0, 0).r, 0f)
        assertEquals(Rgb(), cornerGrid.sampleLinear(-1, 0))
        assertEquals(Rgb(), cornerGrid.sampleLinear(99, 99))

        // 2. Genuine symmetric 2.39:1 letterbox + 4:3 pillarbox (both opposing inner edges lit) trims cleanly
        val boxedField =
            buildField { x, y ->
                if (x in 3 until AmbientField.GRID_W - 3 && y in 2 until AmbientField.GRID_H - 2) {
                    Rgb(0.5f, 0.5f, 0.5f)
                } else {
                    Rgb(0.01f, 0.01f, 0.01f)
                }
            }
        val boxedGrid = SceneLightFieldEngine.decodeLinearGrid2D(boxedField)
        assertEquals(2, boxedGrid.activeTop)
        assertEquals(3, boxedGrid.activeLeft)
        // sRGB 0.50 -> physical linear ~0.21404
        assertEquals(0.21404f, boxedGrid.sampleLinear(12, 7).r, 1e-3f)
    }

    @Test
    fun sampleBottomReflectionStrip_supportsFull24ColumnWaterReflectionsWithZeroTopCrosstalk() {
        // Simulates a lake/water reflection scene: sky top is warm orange, bottom shoreline has
        // bright cyan on cols 4..7 and pure white on cols 18..20, rest pitch black.
        val lakeField =
            buildField { x, y ->
                when {
                    y in 0..3 -> warm
                    y == AmbientField.GRID_H - 1 && x in 4..7 -> cyan
                    y == AmbientField.GRID_H - 1 && x in 18..20 -> white
                    else -> Rgb()
                }
            }
        val grid = SceneLightFieldEngine.decodeLinearGrid2D(lakeField)
        val water24 = grid.sampleBottomReflectionStrip(zones = 24)
        assertEquals(24, water24.size)

        // Columns 4..7 reflect vivid cyan into the lake water (b > g > r)
        for (col in 4..7) {
            val c = water24[col]
            assertTrue("Lake water col $col must reflect strong cyan (b=${c.b})", c.b > 0.25f)
            assertTrue("Lake water col $col must preserve cyan hue (b > r)", c.b > c.r * 3f)
        }
        // Columns 18..20 reflect crisp white highlight
        for (col in 18..20) {
            val c = water24[col]
            assertTrue("Lake water col $col must reflect bright white (${c.luma()})", c.luma() > 0.35f)
        }
        // Unlit shoreline columns (0..3, 8..17, 21..23) stay strictly dark despite bright warm sky above (0 crosstalk!)
        for (col in listOf(0, 1, 2, 3, 10, 12, 15, 22, 23)) {
            assertEquals("Lake water col $col must have zero sky crosstalk", Rgb(), water24[col])
        }

        // Raw linear (applyBounce = false) returns exact physical linear weighted radiance
        val raw24 = grid.sampleBottomReflectionStrip(zones = 24, applyBounce = false)
        assertTrue(raw24[19].r in 0.45f..0.52f) // r=0 weight / sum(exp(-0.65*r)) ~= 0.483
        assertEquals(0f, raw24[12].r, 0f)
    }

    @Test
    fun sampleEdgeLightBand_handlesTinyWhiteCornerAndDualVerticalBarsWithCrispDarkValley() {
        // 1. 00:07.5 solitary bottom-right white corner -> zero shift, zero ceiling bleed
        val corner =
            buildField { x, y ->
                if (y == AmbientField.GRID_H - 1 && x in 21..22) white else Rgb()
            }
        val cornerBand = SceneLightFieldEngine.sampleEdgeLightBand(corner, zones = 12)
        assertEquals(12, cornerBand.zoneCount)
        assertTrue(cornerBand.floor[10].luma() > 0.15f)
        assertTrue(cornerBand.floor[11].luma() > 0.15f)
        for (i in 0..6) assertEquals(Rgb(), cornerBand.floor[i])
        for (i in 0 until 12) assertEquals(Rgb(), cornerBand.ceiling[i])

        // 2. 00:12.5 dual vertical white bars (D + I) -> razor-sharp twin peaks + pitch-dark center valley
        val dualBars =
            buildField { x, _ ->
                when {
                    x in 2..5 || x in 18..21 -> white
                    x == 0 || x == AmbientField.GRID_W - 1 -> Rgb(0.04f, 0.04f, 0.04f)
                    else -> Rgb()
                }
            }
        val band = SceneLightFieldEngine.sampleEdgeLightBand(dualBars, zones = 12)
        val diffused = SceneLightFieldEngine.diffuseZones(band.floor, sideWeight = 0.06f)
        assertTrue(maxOf(diffused[1].luma(), diffused[2].luma()) > 0.50f)
        assertTrue(maxOf(diffused[9].luma(), diffused[10].luma()) > 0.50f)
        assertEquals(0f, (4..7).maxOf { diffused[it].luma() }, 1e-6f)
    }

    @Test
    fun sceneLightFieldFilter_tracks60HzBlackoutAndHighlightWithZeroSteadyStateWrites() {
        val filter = SceneLightFieldFilter(AmbientField.Black, zones = 12, aiStereo = false)
        val whiteField = buildField { _, _ -> white }
        val blackField = buildField { _, _ -> Rgb() }

        var now = 16L
        var state = filter.update(whiteField, now, playing = true)!!
        repeat(25) {
            now += 16L
            state = filter.update(whiteField, now, playing = true) ?: state
        }
        now += 16L
        assertNull("Settled filter must skip redundant GPU writes", filter.update(whiteField, now, playing = false))

        val peak = state.floor[0].luma()
        assertTrue(peak > 0.58f)
        repeat(4) {
            now += 16L
            state = filter.update(blackField, now, playing = true) ?: state
        }
        assertTrue("60 Hz filter must drop > 85% in 64 ms", state.floor[0].luma() < peak * 0.15f)
    }

    @Test
    fun hostCapabilities_advertisesSceneLightFieldForExternalAndWaterScenes() {
        assertEquals("scene_light_field", HOST_CAP_SCENE_LIGHT_FIELD)
        assertTrue(HOST_CAP_SCENE_LIGHT_FIELD in DEFAULT_HOST_CAPABILITIES)
        assertNotEquals(HOST_CAP_SCENE_LIGHT_FIELD, formatHostCapabilityLabel(HOST_CAP_SCENE_LIGHT_FIELD))

        val lakeSceneManifest =
            SceneManifest(
                id = "community.moonlit_lake",
                name = "月光湖畔",
                version = "1.0.0",
                minAppVersion = "1.0.58",
                requiredHostCapabilities = listOf(HOST_CAP_STAGE_SCENE, HOST_CAP_SCENE_LIGHT_FIELD),
            )
        val compat =
            evaluateSceneCompatibility(
                manifest = lakeSceneManifest,
                currentAppVersion = "1.0.58",
                hostCapabilities = DEFAULT_HOST_CAPABILITIES,
            )
        assertEquals(PluginCompatibilityStatus.COMPATIBLE, compat.status)
    }
}

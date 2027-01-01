package dev.njzy.purevideo

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.scene.*
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.HdrColorInfo
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.resolveToneMapPipeline
import dev.njzy.purevideo.ui.*
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class CinemaSceneSpiTest {

    private val customStagePlugin =
        object : CinemaScenePlugin {
            override val metadata: CinemaSceneMetadata =
                CinemaSceneMetadata(
                    id = "community.starfield_hall",
                    title = "星空影院",
                    subtitle = "扩展 3D 影厅",
                    icon = SceneIconKey.CUSTOM_THEATER,
                    requiresStage = true,
                    ownsScreenGeometry = true,
                    supportsDynamicLighting = true,
                    stageBackdrop = SceneStageBackdrop.PURE_BLACK_SEAL,
                    supportsNativeSurface = false,
                    sortOrder = 50,
                    defaultParams =
                        mapOf(
                            PARAM_SHOW_HANDS to "true",
                            "seat" to "mid",
                            "dynamic_light" to "true",
                            "ambient_gain" to "0.8",
                        ),
                    controls =
                        listOf(
                            SceneControlSpec.Toggle(
                                key = PARAM_SHOW_HANDS,
                                title = "显示手部",
                                defaultValue = true,
                            ),
                            SceneControlSpec.Segmented(
                                key = "seat",
                                title = "座位",
                                options =
                                    listOf(
                                        SceneControlSpec.Segmented.Option("front", "前排"),
                                        SceneControlSpec.Segmented.Option("mid", "中排"),
                                        SceneControlSpec.Segmented.Option("back", "后排"),
                                    ),
                                defaultValue = "mid",
                            ),
                            SceneControlSpec.Toggle(
                                key = "dynamic_light",
                                title = "动态光影",
                                defaultValue = true,
                                isDynamicLightControl = true,
                            ),
                            SceneControlSpec.Slider(
                                key = "ambient_gain",
                                title = "星光强度",
                                min = 0.2f,
                                max = 1.5f,
                                defaultValue = 0.8f,
                            ),
                        ),
                )

            override fun isDynamicLightingEnabled(params: Map<String, String>): Boolean =
                params.sceneBool("dynamic_light", true)

            override fun isHandsHidden(params: Map<String, String>): Boolean =
                !params.sceneBool(PARAM_SHOW_HANDS, true)

            override fun formatDiagnosticSummary(
                params: Map<String, String>,
                stageSettled: Boolean,
                dynamicLightFallback: Boolean,
            ): String {
                val hand = if (isHandsHidden(params)) "手部隐藏" else "手部显示"
                val stage = if (stageSettled) "无光幕布" else "过渡中"
                return "${metadata.title} ($stage · $hand) · 底标自动隐藏"
            }
        }

    @Test
    fun sceneIdNormalization_mapsLegacyAliasesAndPreservesExternalIds() {
        assertEquals(SCENE_ID_PASSTHROUGH, normalizeSceneId(""))
        assertEquals(SCENE_ID_PASSTHROUGH, normalizeSceneId(null))
        assertEquals(SCENE_ID_PASSTHROUGH, normalizeSceneId("passthrough"))
        assertEquals(SCENE_ID_DIMMED, normalizeSceneId("dimmed"))
        assertEquals(SCENE_ID_PURE_BLACK, normalizeSceneId("pure_black"))
        assertEquals(SCENE_ID_GRAND_CINEMA, normalizeSceneId("grand_cinema"))
        assertEquals("community.starfield_hall", normalizeSceneId("  community.starfield_hall  "))
    }

    @Test
    fun registry_supportsDynamicRegistrationNativeFallbackAndUninstalledSceneFallback() {
        val registry = CinemaSceneRegistry()
        assertEquals(
            listOf(SCENE_ID_PASSTHROUGH, SCENE_ID_DIMMED, SCENE_ID_PURE_BLACK),
            registry.all().map { it.id },
        )

        registry.register(customStagePlugin)
        assertEquals(
            listOf(SCENE_ID_PASSTHROUGH, SCENE_ID_DIMMED, SCENE_ID_PURE_BLACK, "community.starfield_hall"),
            registry.listForSurface(nativeSurface = false).map { it.id },
        )
        // Native SurfaceView excludes Stage-owning scenes that do not support native surface
        assertEquals(
            listOf(SCENE_ID_PASSTHROUGH, SCENE_ID_DIMMED, SCENE_ID_PURE_BLACK),
            registry.listForSurface(nativeSurface = true).map { it.id },
        )
        // Native surface fallback for a PURE_BLACK_SEAL theater lands cleanly on pure black
        assertEquals(
            SCENE_ID_PURE_BLACK,
            registry.resolveOrFallback("community.starfield_hall", nativeSurface = true).id,
        )

        // Uninstalling a persisted scene falls back gracefully to builtin.passthrough
        assertTrue(registry.unregister("community.starfield_hall"))
        assertFalse(registry.unregister(SCENE_ID_PASSTHROUGH))
        assertEquals(
            SCENE_ID_PASSTHROUGH,
            registry.resolveOrFallback("community.starfield_hall", nativeSurface = false).id,
        )
        assertEquals(
            SCENE_ID_PASSTHROUGH,
            registry.resolveOrFallback("community.nonexistent", nativeSurface = false).id,
        )
    }

    @Test
    fun declarativeParamsSanitization_andGenericPersistenceFallbackWorkAcrossRestarts() {
        val gson = Gson()
        val registry = CinemaSceneRegistry().apply { register(customStagePlugin) }

        // 1. Out-of-range / invalid values are sanitized via SceneControlSpec
        val sanitized =
            customStagePlugin.sanitizeParams(
                mapOf(
                    "seat" to "invalid_seat",
                    "dynamic_light" to "false",
                    "ambient_gain" to "99.0",
                    PARAM_SHOW_HANDS to "not_a_bool",
                )
            )
        assertEquals("mid", sanitized["seat"])
        assertEquals("false", sanitized["dynamic_light"])
        assertEquals("1.5", sanitized["ambient_gain"])
        assertEquals("true", sanitized[PARAM_SHOW_HANDS])

        // 2. Selecting custom scene, mutating params, round-tripping JSON, and reopening with plugin installed
        var prefs = applySceneSelectionToPrefs(Prefs(), "community.starfield_hall", registry = registry)
        prefs = updateSceneParamInPrefs(prefs, "community.starfield_hall", "seat", "back", registry = registry)
        prefs = updateSceneParamInPrefs(prefs, "community.starfield_hall", "dynamic_light", "false", registry = registry)
        assertTrue(prefs.pureBlack)
        assertEquals("community.starfield_hall", prefs.activeSceneId)

        val json = gson.toJson(extractGlobalCinemaPrefs(prefs))
        val parsed = checkNotNull(parseGlobalCinemaPrefsJson(json))
        val reopenedWithPlugin = applyGlobalCinemaPrefs(Prefs(), parsed, sceneRegistry = registry)
        assertEquals("community.starfield_hall", reopenedWithPlugin.activeSceneId)
        assertTrue(reopenedWithPlugin.pureBlack)
        val resolvedInstalled = resolveEffectiveSceneState(reopenedWithPlugin, registry = registry)
        assertEquals("community.starfield_hall", resolvedInstalled.sceneId)
        assertEquals("back", resolvedInstalled.params["seat"])
        assertFalse(resolvedInstalled.dynamicLightingActive)

        // 3. Reopening the exact same persisted JSON after uninstalling the scene plugin falls back to passthrough!
        val emptyRegistry = CinemaSceneRegistry()
        val reopenedUninstalled = applyGlobalCinemaPrefs(Prefs(), parsed, sceneRegistry = emptyRegistry)
        assertEquals(SCENE_ID_PASSTHROUGH, reopenedUninstalled.activeSceneId)
        assertFalse(reopenedUninstalled.pureBlack)
        assertEquals(0f, reopenedUninstalled.envDim, 0f)
        val resolvedMissing = resolveEffectiveSceneState(reopenedUninstalled, registry = emptyRegistry)
        assertEquals(SCENE_ID_PASSTHROUGH, resolvedMissing.sceneId)
        assertEquals(CinemaEnvMode.PASSTHROUGH, resolvedMissing.envMode)

        // 4. Legacy v1.0.58 JSON without activeSceneId/sceneParams migrates losslessly
        val legacyBlack = checkNotNull(parseGlobalCinemaPrefsJson("""{"pureBlack":true,"pureBlackHideHands":true}"""))
        assertEquals(SCENE_ID_PURE_BLACK, legacyBlack.activeSceneId)
        assertEquals("false", legacyBlack.sceneParams[SCENE_ID_PURE_BLACK]?.get(PARAM_SHOW_HANDS))

        val legacyDim = checkNotNull(parseGlobalCinemaPrefsJson("""{"pureBlack":false,"envDim":0.55,"envTint":false}"""))
        assertEquals(SCENE_ID_DIMMED, legacyDim.activeSceneId)
        assertEquals("0.55", legacyDim.sceneParams[SCENE_ID_DIMMED]?.get(PARAM_DIM_LEVEL))
        assertEquals("false", legacyDim.sceneParams[SCENE_ID_DIMMED]?.get(PARAM_DIM_TINT))

        // 5. Stage unavailable fallback exposes passthrough without destroying saved activeSceneId/sceneParams
        val stageFailed =
            resolveEffectiveSceneState(
                p = reopenedWithPlugin,
                registry = registry,
                stageUnavailable = true,
            )
        assertEquals(SCENE_ID_PASSTHROUGH, stageFailed.sceneId)
        assertTrue(stageFailed.fellBackFromUnavailable)
        val fallbackPrefs = projectSceneFallbackPrefs(reopenedWithPlugin, stageFailed)
        assertFalse(fallbackPrefs.pureBlack)
        assertEquals("community.starfield_hall", reopenedWithPlugin.activeSceneId)
        assertEquals("back", reopenedWithPlugin.sceneParams["community.starfield_hall"]?.get("seat"))
    }

    @Test
    fun stageAntiZFightingOffsets_enforcePhysicalAndDpFloorsForCaptionsAndOverheadDanmaku() {
        val placement =
            StageScreenPlacement(
                screenWidth = 14f,
                screenHeight = 14f / 2.39f,
                screenY = 0.6f + (14f / 2.39f) * 0.5f,
                screenZ = -10f,
                floorY = 0f,
                ceilingY = (14f / 2.39f) + 1.2f,
            )
        val videoHDp = 535.56f
        val metersPerDp = placement.screenHeight / videoHDp

        // 2D captions always respect both >= 2 cm Stage clearance AND >= CAPTION_ANTI_Z_FIGHT_FLOOR_DP
        val z2d = computeStageCaptionZOffsetMeters(metersPerDp, isStereo3d = false, userDepthDp = 0f)
        assertTrue(z2d >= STAGE_CAPTION_MIN_Z_CLEARANCE_METERS)
        assertTrue(z2d >= CAPTION_ANTI_Z_FIGHT_FLOOR_DP * metersPerDp - 1e-5f)

        // 3D captions honor larger user depth while clamping safely
        val z3dDeep = computeStageCaptionZOffsetMeters(metersPerDp, isStereo3d = true, userDepthDp = 24f)
        assertTrue(z3dDeep > z2d)
        assertTrue(z3dDeep <= 0.48f)

        // Overhead danmaku enforces anti-Z-fighting floor, respects user dmDepth delta, and stays below ceiling
        val baseStrip = computeStageAboveDanmakuStripLayout(placement, videoHDp, Prefs(dm = true, area = 1f))
        assertTrue(baseStrip.z >= STAGE_CAPTION_MIN_Z_CLEARANCE_METERS)
        assertTrue(baseStrip.z >= ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP * metersPerDp - 1e-5f)
        assertTrue(baseStrip.y + placement.floorY + baseStrip.heightDp * metersPerDp < placement.ceilingY)

        val deepStrip =
            computeStageAboveDanmakuStripLayout(
                placement,
                videoHDp,
                Prefs(dm = true, area = 1f, dmDepth = 16f, dmTilt = 20f),
            )
        assertEquals(16f * metersPerDp, deepStrip.z - baseStrip.z, 1e-5f)
        assertEquals(20f, deepStrip.tiltDegrees, 0f)
        assertEquals(baseStrip.y, deepStrip.y, 0f)
    }

    @Test
    fun stageGestureDriver_bridgesDoubleTapLongPressSpeedAndYawAlignedHorizontalScrub() {
        val arbiter = SpatialScreenGestureArbiter()
        val config = SpatialGestureConfig()
        val guards =
            SpatialGestureGuards(
                durationMs = 3_600_000L,
                currentPositionMs = 600_000L,
                isPlaying = true,
            )
        val emitted = mutableListOf<SpatialGestureAction>()
        val handler =
            object : ScreenGestureHandler {
                override fun onDown(pointerId: Long, channel: GestureInputChannel, nowMs: Long) {
                    emitted += arbiter.onDown(pointerId, channel, nowMs, config, guards)
                }

                override fun onMove(pointerId: Long, nowMs: Long, dxDp: Float, upwardDp: Float) {
                    emitted += arbiter.onMove(pointerId, nowMs, dxDp, upwardDp, config, guards)
                }

                override fun onUp(pointerId: Long, nowMs: Long) {
                    emitted += arbiter.onUp(pointerId, nowMs)
                }

                override fun onCancel(pointerId: Long?, nowMs: Long, showInterruptToast: Boolean) {
                    emitted += arbiter.onCancel(pointerId, nowMs, showInterruptToast)
                }

                override fun onAccessibilityTap() {}
            }

        // Test at 90° yaw (user entered facing -X, so screen right is world -Z)
        val yaw90 = (PI / 2.0).toFloat()
        assertEquals(0.25f, projectStagePoseHorizontalMeters(0f, -0.25f, yaw90), 1e-5f)
        assertEquals(0.25f, projectStagePoseHorizontalMeters(0.25f, 0f, 0f), 1e-5f)

        val driver =
            StagePointerGestureDriver(
                density = 2f,
                originYawProvider = { yaw90 },
                handlerProvider = { handler },
            )

        // 1. Double-tap toggles Play/Pause via unified v1.0.56 arbiter
        driver.onRawFrame(1L, isDown = true, isUp = false, pressed = true, 100f, 100f, 0f, 1.5f, 0f, 1000L)
        driver.onRawFrame(1L, isDown = false, isUp = true, pressed = false, 100f, 100f, 0f, 1.5f, 0f, 1050L)
        driver.onRawFrame(2L, isDown = true, isUp = false, pressed = true, 100f, 100f, 0f, 1.5f, 0f, 1120L)
        driver.onRawFrame(2L, isDown = false, isUp = true, pressed = false, 100f, 100f, 0f, 1.5f, 0f, 1160L)
        assertTrue(emitted.any { it is SpatialGestureAction.DoubleTapTogglePlayPause })

        // 2. Horizontal drag along rotated screen (+0.10m along screen-right = world -0.10m on Z) scrubs forward!
        emitted.clear()
        driver.onRawFrame(3L, isDown = true, isUp = false, pressed = true, 200f, 200f, 0f, 1.5f, 0f, 2000L)
        driver.onRawFrame(3L, isDown = false, isUp = false, pressed = true, 200f, 200f, 0f, 1.5f, -0.10f, 2060L)
        assertEquals(SpatialGesturePhase.HORIZONTAL_SCRUB, arbiter.phase)
        driver.onRawFrame(3L, isDown = false, isUp = true, pressed = false, 200f, 200f, 0f, 1.5f, -0.10f, 2120L)
        val commit = emitted.filterIsInstance<SpatialGestureAction.CommitSeek>().single()
        assertTrue("Forward scrub along yawed screen must advance position", commit.deltaMs > 0L)

        // 3. Long-press activates temporary speed and restores cleanly on UP
        emitted.clear()
        driver.onRawFrame(4L, isDown = true, isUp = false, pressed = true, 200f, 200f, 0f, 1.5f, 0f, 3000L)
        emitted += arbiter.onTick(3400L, config, guards)
        assertTrue(emitted.any { it is SpatialGestureAction.StartTempSpeed })
        driver.onRawFrame(4L, isDown = false, isUp = true, pressed = false, 200f, 200f, 0f, 1.5f, 0f, 3900L)
        assertTrue(emitted.any { it is SpatialGestureAction.StopTempSpeed })
    }

    @Test
    fun screenLightingPipeline_togglingDynamicLightOrOuterGlowNeverRebuildsPassthroughOrAutoCropSurface() {
        val hdr10 = HdrColorInfo(isHdr = true, effectiveTransfer = ShaderTransfer.PQ, effectiveBt2020 = true)
        val passthroughTm = resolveToneMapPipeline(hdr10, ColorMappingMode.PASSTHROUGH, false, false)

        // 1. 2D HDR10 passthrough: toggling outer glow uses NativeLightSampler without inserting Eyes
        val glowOff =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = false,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = false,
                sceneOwnsScreenGeometry = false,
                sceneDynamicLightingActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        val glowOn =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = false,
                sceneOwnsScreenGeometry = false,
                sceneDynamicLightingActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        assertFalse(glowOff.needsMedia3Processor)
        assertFalse(glowOn.needsMedia3Processor)
        assertFalse(glowOff.readNativeLight)
        assertTrue(glowOn.readNativeLight)

        // 2. Stage-owning theater in 3D SBS passthrough: toggling dynamic lighting keeps zero-copy & reads single-eye NativeLightSampler
        val sbsOff =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "HSBS",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        val sbsOn =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "HSBS",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = true,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        assertFalse(sbsOff.showWindowGlow)
        assertFalse(sbsOn.showWindowGlow)
        assertFalse(sbsOff.needsMedia3Processor)
        assertFalse(sbsOn.needsMedia3Processor)
        assertFalse(sbsOff.readNativeLight)
        assertTrue(sbsOn.readNativeLight)

        // 3. Stage-owning theater with 2D auto-crop active: GPU processor stays active across dynamic light toggles (0 rebuilds)
        val autoCropOff =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = false,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = true,
                needsEyesManualCrop = false,
            )
        val autoCropOn =
            resolveScreenLightingPipeline(
                isNativeSurface = false,
                isMvc3d = false,
                aiStereoActive = false,
                stereoMode = "2D",
                colorMode = ColorMappingMode.PASSTHROUGH,
                hdrColor = hdr10,
                toneMapDecision = passthroughTm,
                glowActive = false,
                envTintActive = false,
                featherActive = false,
                featherLevel = 0,
                pureBlackBackdrop = true,
                sceneOwnsScreenGeometry = true,
                sceneDynamicLightingActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = true,
                needsEyesManualCrop = false,
            )
        assertTrue(autoCropOff.needsMedia3Processor)
        assertTrue(autoCropOn.needsMedia3Processor)
        assertFalse(autoCropOff.sampleAmbient)
        assertTrue(autoCropOn.sampleAmbient)
    }
}

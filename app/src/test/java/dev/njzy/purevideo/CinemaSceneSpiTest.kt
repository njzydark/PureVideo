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
                                title = "排",
                                options =
                                    listOf(
                                        SceneControlSpec.Segmented.Option("front", "前"),
                                        SceneControlSpec.Segmented.Option("mid", "中"),
                                        SceneControlSpec.Segmented.Option("back", "后"),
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

    @Test
    fun computeWindowAlignedStageOrigin_alignsCenteredAndYawedWindowsWithZeroSkew() {
        // 1. Centered straight-ahead window at (0, -1.8), viewer eye at (0, 0)
        val centered =
            checkNotNull(
                computeWindowAlignedStageOriginSample(
                    windowX = 0f,
                    windowZ = -1.8f,
                    rightX = 1f,
                    rightZ = 0f,
                    forwardCheckX = 0f,
                    forwardCheckZ = -1f,
                    eyeX = 0f,
                    eyeZ = 0f,
                )
            )
        assertEquals(0f, centered.origin.x, 1e-4f)
        assertEquals(0f, centered.origin.z, 1e-4f)
        assertEquals(0f, centered.origin.yaw, 1e-4f)
        assertEquals(1.8f, centered.seatDistanceMeters, 1e-4f)

        // 2. Rotated windows at ±25°, ±90°, and 180° — giant screen stays strictly collinear with window normal
        for (deg in listOf(-90.0, -25.0, 25.0, 90.0, 180.0)) {
            val yaw = Math.toRadians(deg).toFloat()
            val rx = cos(yaw)
            val rz = -sin(yaw)
            val fx = -sin(yaw)
            val fz = -cos(yaw)
            val eyeX = 0.4f
            val eyeZ = -0.3f
            val dist = 2.1f
            val wx = eyeX + fx * dist
            val wz = eyeZ + fz * dist

            val sample =
                checkNotNull(
                    computeWindowAlignedStageOriginSample(
                        windowX = wx,
                        windowZ = wz,
                        rightX = rx,
                        rightZ = rz,
                        forwardCheckX = fx,
                        forwardCheckZ = fz,
                        eyeX = eyeX,
                        eyeZ = eyeZ,
                    )
                )
            assertEquals("yaw mismatch at ${deg}deg", 0f, angularDiffRad(sample.origin.yaw, yaw), 1e-4f)
            assertEquals("seatDist mismatch at ${deg}deg", dist, sample.seatDistanceMeters, 1e-4f)
            assertEquals("origin.x mismatch at ${deg}deg", eyeX, sample.origin.x, 1e-4f)
            assertEquals("origin.z mismatch at ${deg}deg", eyeZ, sample.origin.z, 1e-4f)

            // Verify a giant screen placed at local (0, 0, -10) from origin lies on the exact window normal
            val screenX = sample.origin.x + (-sin(sample.origin.yaw)) * 10f
            val screenZ = sample.origin.z + (-cos(sample.origin.yaw)) * 10f
            val lateralError = (screenX - wx) * rx + (screenZ - wz) * rz
            assertEquals("screen lateral offset must be 0 at ${deg}deg", 0f, lateralError, 1e-3f)
        }
    }

    @Test
    fun computeWindowAlignedStageOrigin_handles45DegPitchDistanceClampAndMissingHmd() {
        // 1. Lying down: window yawed +30° and pitched +45° around local X.
        // Local +X stays purely horizontal while forwardCheck horizontal magnitude shrinks by cos(45°).
        val yaw30 = Math.toRadians(30.0).toFloat()
        val pitch45 = Math.toRadians(45.0).toFloat()
        val rx = cos(yaw30)
        val rz = -sin(yaw30)
        val fxUnit = -sin(yaw30)
        val fzUnit = -cos(yaw30)
        val fxPitched = fxUnit * cos(pitch45)
        val fzPitched = fzUnit * cos(pitch45)

        val reclined =
            checkNotNull(
                computeWindowAlignedStageOrigin(
                    windowX = fxUnit * 2.0f,
                    windowZ = fzUnit * 2.0f,
                    rightX = rx,
                    rightZ = rz,
                    forwardCheckX = fxPitched,
                    forwardCheckZ = fzPitched,
                    eyeX = 0f,
                    eyeZ = 0f,
                )
            )
        assertEquals(0f, angularDiffRad(reclined.yaw, yaw30), 1e-4f)
        assertEquals(0f, reclined.x, 1e-4f)
        assertEquals(0f, reclined.z, 1e-4f)

        // 2. Seat distance clamping: too close (< 0.8 m) and too far (> 3.5 m)
        val tooClose =
            checkNotNull(
                computeWindowAlignedStageOriginSample(
                    windowX = 0f,
                    windowZ = -0.25f,
                    rightX = 1f,
                    rightZ = 0f,
                    forwardCheckX = 0f,
                    forwardCheckZ = -1f,
                    eyeX = 0f,
                    eyeZ = 0f,
                )
            )
        assertEquals(MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS, tooClose.seatDistanceMeters, 1e-4f)
        assertEquals(-0.25f + MIN_STAGE_WINDOW_SEAT_DISTANCE_METERS, tooClose.origin.z, 1e-4f)

        val tooFar =
            checkNotNull(
                computeWindowAlignedStageOriginSample(
                    windowX = 0f,
                    windowZ = -6.0f,
                    rightX = 1f,
                    rightZ = 0f,
                    forwardCheckX = 0f,
                    forwardCheckZ = -1f,
                    eyeX = 0f,
                    eyeZ = 0f,
                )
            )
        assertEquals(MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS, tooFar.seatDistanceMeters, 1e-4f)
        assertEquals(-6.0f + MAX_STAGE_WINDOW_SEAT_DISTANCE_METERS, tooFar.origin.z, 1e-4f)

        // 3. No HMD eye supplied -> falls back to default 1.8 m along window normal
        val noHmd =
            checkNotNull(
                computeWindowAlignedStageOriginSample(
                    windowX = 1.2f,
                    windowZ = -2.4f,
                    rightX = 1f,
                    rightZ = 0f,
                    forwardCheckX = 0f,
                    forwardCheckZ = -1f,
                    eyeX = null,
                    eyeZ = null,
                )
            )
        assertEquals(DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS, noHmd.seatDistanceMeters, 1e-4f)
        assertEquals(1.2f, noHmd.origin.x, 1e-4f)
        assertEquals(-2.4f + DEFAULT_STAGE_WINDOW_SEAT_DISTANCE_METERS, noHmd.origin.z, 1e-4f)

        // 4. Forward sign check protects against mirrored right vector; degenerate right returns null
        val flipped =
            checkNotNull(
                computeWindowAlignedStageOrigin(
                    windowX = 0f,
                    windowZ = -1.8f,
                    rightX = -1f,
                    rightZ = 0f,
                    forwardCheckX = 0f,
                    forwardCheckZ = -1f,
                    eyeX = 0f,
                    eyeZ = 0f,
                )
            )
        assertEquals(0f, angularDiffRad(flipped.yaw, 0f), 1e-4f)
        assertNull(computeWindowAlignedStageOrigin(0f, -1.8f, 0f, 0f))
        assertNull(computeWindowAlignedStageOrigin(Float.NaN, -1.8f, 1f, 0f))
    }

    @Test
    fun angularDiffRadAndShouldSyncStageOrigin_wrapPiBoundaryAndEnforceDeadzone() {
        val pi = PI.toFloat()
        assertEquals(0f, angularDiffRad(pi, -pi), 1e-5f)
        assertEquals(0f, angularDiffRad(-pi, pi), 1e-5f)
        assertEquals(0.08f, angularDiffRad(pi - 0.04f, -pi + 0.04f), 1e-4f)
        assertEquals(0.08f, angularDiffRad(-pi + 0.04f, pi - 0.04f), 1e-4f)
        assertEquals(pi, angularDiffRad(0f, pi), 1e-5f)

        val base = StageOrigin(x = 0.2f, z = -0.3f, yaw = pi - 0.005f)
        // Inside 3 cm & 0.014 rad (~0.8°) deadzone across the ±π wrap -> must NOT trigger sync
        assertFalse(shouldSyncStageOrigin(base, StageOrigin(x = 0.22f, z = -0.31f, yaw = -pi + 0.005f)))
        // Position exceeds 3 cm -> MUST trigger sync
        assertTrue(shouldSyncStageOrigin(base, StageOrigin(x = 0.24f, z = -0.3f, yaw = base.yaw)))
        // Yaw exceeds 0.014 rad across ±π wrap -> MUST trigger sync
        assertTrue(shouldSyncStageOrigin(base, StageOrigin(x = base.x, z = base.z, yaw = -pi + 0.02f)))
        // Eye height Y exceeds 3 cm -> MUST trigger sync; inside 3 cm -> NO sync
        assertFalse(shouldSyncStageOrigin(base.copy(y = 1.30f), base.copy(y = 1.32f)))
        assertTrue(shouldSyncStageOrigin(base.copy(y = 1.30f), base.copy(y = 1.35f)))
        // Non-finite target never triggers sync
        assertFalse(shouldSyncStageOrigin(base, StageOrigin(x = Float.NaN, z = 0f, yaw = 0f)))
        assertFalse(shouldSyncStageOrigin(base, base.copy(y = Float.NaN)))
    }

    @Test
    fun computeEyeToWindowStageOriginSample_centersEyeAtZeroAndKeepsControlBarCollinearEvenWith8DegWindowYaw() {
        // Real couch eye pose (0.35, 1.24, 0.22) looking toward a 2D window at (-0.18, 1.26, -1.52)
        // whose own local panel yaw is skewed +8° off-axis. Because eye -> windowCenter defines the
        // axis directly, the viewer sits at exact 0.00 m center and the control bar is 0.00° collinear!
        val eyeX = 0.35f
        val eyeY = 1.24f
        val eyeZ = 0.22f
        val winX = -0.18f
        val winY = 1.26f
        val winZ = -1.52f
        val sample =
            checkNotNull(
                computeEyeToWindowStageOriginSample(
                    eyeX = eyeX,
                    eyeY = eyeY,
                    eyeZ = eyeZ,
                    windowX = winX,
                    windowY = winY,
                    windowZ = winZ,
                )
            )
        // 1. Viewer eye sits at EXACT (0.00, 0.00, 0.00) in reference space (origin == eye)
        assertEquals(eyeX, sample.origin.x, 1e-6f)
        assertEquals(eyeY, sample.origin.y, 1e-6f)
        assertEquals(eyeZ, sample.origin.z, 1e-6f)

        // 2. Ray along reference -Z axis passes through windowCenter with 0.00 m lateral offset (0.00° bar skew)
        val horizDist = kotlin.math.hypot(winX - eyeX, winZ - eyeZ)
        assertEquals(horizDist, sample.seatDistanceMeters, 1e-5f)
        val rayAtWindowX = sample.origin.x - sin(sample.origin.yaw) * horizDist
        val rayAtWindowZ = sample.origin.z - cos(sample.origin.yaw) * horizDist
        assertEquals(winX, rayAtWindowX, 1e-5f)
        assertEquals(winZ, rayAtWindowZ, 1e-5f)

        // 3. Even 16.5 m giant screen stays collinear with eye -> windowCenter (zero 8°-amplified drift)
        val screenX = sample.origin.x - sin(sample.origin.yaw) * 16.5f
        val screenZ = sample.origin.z - cos(sample.origin.yaw) * 16.5f
        val cross2D = (winX - eyeX) * (screenZ - eyeZ) - (winZ - eyeZ) * (screenX - eyeX)
        assertEquals("eye, windowCenter, and 16.5 m screen must be strictly collinear", 0f, cross2D, 1e-4f)

        // 4. Too-close horizontal distance (< 0.35 m) or non-finite inputs cleanly return null for fallback
        assertNull(computeEyeToWindowStageOriginSample(0f, 1.5f, 0f, 0.1f, 1.5f, -0.2f))
        assertNull(computeEyeToWindowStageOriginSample(Float.NaN, 1.5f, 0f, 0f, 1.5f, -1.8f))

        // 5. Presenter eye-height offset shifts floor-datum GLB placement (-1.60 m) while keeping GrandCinema (0 m) unchanged
        val glbPlacement =
            StageScreenPlacement(
                screenWidth = 14f,
                screenHeight = 5.86f,
                screenY = 3.53f,
                screenZ = -10f,
                floorY = 0f,
                ceilingY = 7.06f,
            )
        val shifted = applyPresenterEyeHeightOffset(glbPlacement, -1.60f)
        assertEquals(1.93f, shifted.screenY, 1e-5f)
        assertEquals(-1.60f, shifted.floorY, 1e-5f)
        assertEquals(5.46f, shifted.ceilingY, 1e-5f)
        assertEquals(glbPlacement, applyPresenterEyeHeightOffset(glbPlacement, 0f))
    }
}

package dev.njzy.purevideo.plugin.scene.grandcinema

import android.os.SystemClock
import com.pico.spatial.core.ecs.Entity
import dev.njzy.purevideo.core.scene.CinemaSceneMetadata
import dev.njzy.purevideo.core.scene.CinemaScenePlugin
import dev.njzy.purevideo.core.scene.PARAM_SHOW_HANDS
import dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
import dev.njzy.purevideo.core.scene.SCENE_LIGHT_LOOP_INTERVAL_MS
import dev.njzy.purevideo.core.scene.SceneControlPlacement
import dev.njzy.purevideo.core.scene.SceneControlSpec
import dev.njzy.purevideo.core.scene.SceneIconKey
import dev.njzy.purevideo.core.scene.SceneStageBackdrop
import dev.njzy.purevideo.core.scene.StageScenePresenter
import dev.njzy.purevideo.core.scene.StageScreenPlacement
import dev.njzy.purevideo.core.scene.computeStageAboveDanmakuMinTopClearanceMeters
import dev.njzy.purevideo.core.scene.sceneBool
import dev.njzy.purevideo.ui.AmbientField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

const val PARAM_GRAND_CINEMA_ROW = "row"
const val PARAM_GRAND_CINEMA_LEVEL = "level"
const val PARAM_GRAND_CINEMA_DYNAMIC_LIGHT = "dynamic_light"

/**
 * Built-in Grand Cinema (`builtin.grand_cinema`) implemented purely as a [CinemaScenePlugin] SPI
 * module (originally contributed by @pku-hjw in PR #6), completely decoupled from `Cinema.kt`,
 * `Controls.kt`, `Ambient.kt`, and `Screen.kt`.
 */
class GrandCinemaScenePlugin : CinemaScenePlugin {
    override val metadata: CinemaSceneMetadata =
        CinemaSceneMetadata(
            id = SCENE_ID_GRAND_CINEMA,
            title = "巨幕影厅",
            subtitle = "固定银幕",
            icon = SceneIconKey.GRAND_CINEMA,
            requiresStage = true,
            ownsScreenGeometry = true,
            supportsDynamicLighting = true,
            prefersSingleRowAboveDanmaku = true,
            stageBackdrop = SceneStageBackdrop.PURE_BLACK_SEAL,
            supportsNativeSurface = false,
            sortOrder = 30,
            defaultParams =
                mapOf(
                    PARAM_SHOW_HANDS to "true",
                    PARAM_GRAND_CINEMA_ROW to GrandCinemaSeat.MIDDLE.paramValue,
                    PARAM_GRAND_CINEMA_LEVEL to GrandCinemaLevel.FLOOR.paramValue,
                    PARAM_GRAND_CINEMA_DYNAMIC_LIGHT to "true",
                ),
            controls =
                listOf(
                    SceneControlSpec.Toggle(
                        key = PARAM_SHOW_HANDS,
                        title = "显示手部",
                        subtitleOn = "在影厅中保留真实手部与手柄",
                        subtitleOff = "已隐藏真实手部，纯粹观影零干扰",
                        defaultValue = true,
                        placement = SceneControlPlacement.BOTH,
                    ),
                    SceneControlSpec.Segmented(
                        key = PARAM_GRAND_CINEMA_ROW,
                        title = "排",
                        sectionHeader = "排",
                        options =
                            GrandCinemaSeat.entries.map {
                                SceneControlSpec.Segmented.Option(it.paramValue, it.label)
                            },
                        defaultValue = GrandCinemaSeat.MIDDLE.paramValue,
                        placement = SceneControlPlacement.BOTH,
                    ),
                    SceneControlSpec.Segmented(
                        key = PARAM_GRAND_CINEMA_LEVEL,
                        title = "高度",
                        sectionHeader = "高度",
                        options =
                            GrandCinemaLevel.entries.map {
                                SceneControlSpec.Segmented.Option(it.paramValue, it.label)
                            },
                        defaultValue = GrandCinemaLevel.FLOOR.paramValue,
                        placement = SceneControlPlacement.BOTH,
                    ),
                    SceneControlSpec.Toggle(
                        key = PARAM_GRAND_CINEMA_DYNAMIC_LIGHT,
                        title = "动态光影",
                        subtitleOn = "地板与天花板随画面明暗和颜色变化",
                        subtitleOff = "使用静态影厅光影",
                        defaultValue = true,
                        isDynamicLightControl = true,
                        placement = SceneControlPlacement.BOTH,
                    ),
                ),
        )

    override fun isDynamicLightingEnabled(params: Map<String, String>): Boolean =
        params.sceneBool(PARAM_GRAND_CINEMA_DYNAMIC_LIGHT, default = true)

    override fun isHandsHidden(params: Map<String, String>): Boolean =
        !params.sceneBool(PARAM_SHOW_HANDS, default = true)

    override fun formatDiagnosticSummary(
        params: Map<String, String>,
        stageSettled: Boolean,
        dynamicLightFallback: Boolean,
    ): String {
        val handLabel = if (isHandsHidden(params)) "手部隐藏" else "手部显示"
        val stageTag = if (stageSettled) "无光幕布" else "过渡中"
        return "${metadata.title} ($stageTag · $handLabel) · 底标自动隐藏"
    }

    override fun createStagePresenter(): StageScenePresenter = GrandCinemaStagePresenter()
}

internal class GrandCinemaStagePresenter : StageScenePresenter {
    override val originEyeHeightOffsetMeters: Float = 0f
    override val prefersSingleRowAboveDanmaku: Boolean = true

    @Volatile private var activeSurfaces: GrandCinemaSurfaces? = null
    @Volatile private var visibilityAlpha: Float = 1f
    @Volatile private var opaqueBackdropSealed: Boolean = true
    private var lastGeometry: GrandCinemaRoomGeometry =
        grandCinemaRoom(GrandCinemaSeat.MIDDLE, 16f / 9f, GrandCinemaLevel.FLOOR)

    override fun computePlacement(params: Map<String, String>, videoAspect: Float): StageScreenPlacement =
        computePlacement(params, videoAspect, aboveDanmakuDmScale = null)

    override fun computePlacement(
        params: Map<String, String>,
        videoAspect: Float,
        aboveDanmakuDmScale: Float?,
    ): StageScreenPlacement {
        val seat = GrandCinemaSeat.fromParam(params[PARAM_GRAND_CINEMA_ROW])
        val level = GrandCinemaLevel.fromParam(params[PARAM_GRAND_CINEMA_LEVEL])
        val base = grandCinemaRoom(seat, videoAspect, level)
        val geometry =
            if (aboveDanmakuDmScale != null) {
                val minTop =
                    computeStageAboveDanmakuMinTopClearanceMeters(
                        screenWidth = base.screenWidth,
                        screenHeight = base.screenHeight,
                        dmScale = aboveDanmakuDmScale,
                    )
                grandCinemaRoom(seat, videoAspect, level, minTopClearance = minTop)
            } else {
                base
            }
        lastGeometry = geometry
        return geometry.toStagePlacement()
    }

    override fun transitionProgress(elapsedMs: Long, durationMs: Long): Float =
        seatProgress(elapsedMs, durationMs)

    override suspend fun mountScenery(
        sceneryParent: Entity,
        placement: StageScreenPlacement,
        params: Map<String, String>,
        dynamicLighting: Boolean,
    ): AutoCloseable {
        val seat = GrandCinemaSeat.fromParam(params[PARAM_GRAND_CINEMA_ROW])
        val level = GrandCinemaLevel.fromParam(params[PARAM_GRAND_CINEMA_LEVEL])
        val aspect = if (placement.screenHeight > 0f) placement.screenWidth / placement.screenHeight else 16f / 9f
        val requestedTopClearance =
            (placement.ceilingY - placement.screenY - placement.screenHeight * 0.5f)
                .takeIf { it.isFinite() && it > CINEMA_TOP_CLEARANCE }
                ?: CINEMA_TOP_CLEARANCE
        val geometry = grandCinemaRoom(seat, aspect, level, minTopClearance = requestedTopClearance)
        lastGeometry = geometry

        val (floorBitmaps, ceilingBitmaps, sideWingBitmap) =
            withContext(Dispatchers.Default) {
                val floors =
                    if (dynamicLighting) GrandCinemaTextures.dynamicStrips(ceiling = false)
                    else listOf(GrandCinemaTextures.surface(ceiling = false, dynamic = false, geometry = geometry))
                val ceilings =
                    if (dynamicLighting) GrandCinemaTextures.dynamicStrips(ceiling = true)
                    else listOf(GrandCinemaTextures.surface(ceiling = true, dynamic = false, geometry = geometry))
                Triple(floors, ceilings, GrandCinemaTextures.sideWingMask())
            }
        val surfaces = GrandCinemaSurfaces()
        try {
            surfaces.mount(
                parent = sceneryParent,
                geometry = geometry,
                floorBitmaps = floorBitmaps,
                ceilingBitmaps = ceilingBitmaps,
                sideWingBitmap = sideWingBitmap,
                dynamic = dynamicLighting,
            )
            surfaces.matchGeometry(geometry.screenWidth, geometry.ceilingY - geometry.floorY)
            if (dynamicLighting) {
                surfaces.setLight(GrandCinemaLightFilter.idle)
            }
            surfaces.setVisibilityAlpha(visibilityAlpha, opaqueBackdropSealed)
        } catch (error: Exception) {
            surfaces.close()
            throw error
        } finally {
            floorBitmaps.forEach { it.recycle() }
            ceilingBitmaps.forEach { it.recycle() }
            sideWingBitmap.recycle()
        }
        activeSurfaces = surfaces
        return AutoCloseable {
            if (activeSurfaces === surfaces) activeSurfaces = null
            surfaces.close()
        }
    }

    override fun onScreenWidthChanged(screenWidthMeters: Float) {
        activeSurfaces?.matchGeometry(screenWidthMeters, lastGeometry.ceilingY - lastGeometry.floorY)
    }

    override fun onRoomGeometryChanged(screenWidthMeters: Float, roomHeightMeters: Float) {
        activeSurfaces?.matchGeometry(screenWidthMeters, roomHeightMeters)
    }

    override fun setSceneryVisibilityAlpha(alpha: Float, opaqueBackdropSealed: Boolean) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        visibilityAlpha = clamped
        this.opaqueBackdropSealed = opaqueBackdropSealed
        activeSurfaces?.setVisibilityAlpha(clamped, opaqueBackdropSealed)
    }

    override suspend fun runDynamicLightingLoop(
        ambientFieldProvider: () -> AmbientField,
        isPlayingProvider: () -> Boolean,
        aiStereoActive: Boolean,
        videoSessionKey: Any,
    ) {
        val filter = GrandCinemaLightFilter(ambientFieldProvider(), aiStereoActive)
        activeSurfaces?.setLight(GrandCinemaLightFilter.idle)
        while (currentCoroutineContext().isActive) {
            val next =
                filter.update(
                    field = ambientFieldProvider(),
                    nowMs = SystemClock.elapsedRealtime(),
                    playing = isPlayingProvider(),
                )
            if (next != null) {
                activeSurfaces?.setLight(next)
            }
            delay(SCENE_LIGHT_LOOP_INTERVAL_MS)
        }
    }

    override fun closeScenery() {
        activeSurfaces = null
    }
}

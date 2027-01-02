package dev.njzy.purevideo.core.scene.external

import dev.njzy.purevideo.core.scene.CinemaSceneMetadata
import dev.njzy.purevideo.core.scene.CinemaScenePlugin
import dev.njzy.purevideo.core.scene.PARAM_SHOW_HANDS
import dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
import dev.njzy.purevideo.core.scene.SceneControlPlacement
import dev.njzy.purevideo.core.scene.SceneControlSpec
import dev.njzy.purevideo.core.scene.SceneIconKey
import dev.njzy.purevideo.core.scene.SceneStageBackdrop
import dev.njzy.purevideo.core.scene.StageScenePresenter
import dev.njzy.purevideo.core.scene.normalizeSceneId
import dev.njzy.purevideo.core.scene.sceneBool

/**
 * Declarative 3D `.glb`/`.usdz` [CinemaScenePlugin] backed by [SceneManifest] + [GlbStageScenePresenter].
 * Used identically by external `.pvscene.zip` community halls AND PureVideo's upgraded built-in
 * `builtin.grand_cinema` 3D architectural theater.
 */
open class DeclarativeGlbScenePlugin(
    val manifest: SceneManifest,
    val modelSource: GlbModelSource,
    private val fallbackPresenterFactory: (() -> StageScenePresenter)? = null,
    private val lightingOverrideProvider: () -> SceneLightingRuntimeOverride? = { null },
) : CinemaScenePlugin {

    override val metadata: CinemaSceneMetadata = buildMetadata(manifest)

    override fun isDynamicLightingEnabled(params: Map<String, String>): Boolean =
        manifest.lighting.supportsDynamic && params.sceneBool(PARAM_SCENE_DYNAMIC_LIGHT, default = true)

    override fun isHandsHidden(params: Map<String, String>): Boolean =
        manifest.resolveStageBackdrop() == SceneStageBackdrop.PURE_BLACK_SEAL &&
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

    override fun createStagePresenter(): StageScenePresenter =
        GlbStageScenePresenter(
            manifest = manifest,
            modelSource = modelSource,
            fallbackPresenterFactory = fallbackPresenterFactory,
            lightingOverrideProvider = lightingOverrideProvider,
        )

    companion object {
        fun buildMetadata(manifest: SceneManifest): CinemaSceneMetadata {
            val canonicalId = normalizeSceneId(manifest.id)
            val backdrop = manifest.resolveStageBackdrop()
            val controls = ArrayList<SceneControlSpec>()
            val defaults = LinkedHashMap<String, String>()

            if (backdrop == SceneStageBackdrop.PURE_BLACK_SEAL) {
                defaults[PARAM_SHOW_HANDS] = "true"
                controls +=
                    SceneControlSpec.Toggle(
                        key = PARAM_SHOW_HANDS,
                        title = "显示手部",
                        subtitleOn = "在影厅中保留真实手部与手柄",
                        subtitleOff = "已隐藏真实手部，纯粹观影零干扰",
                        defaultValue = true,
                        placement = SceneControlPlacement.BOTH,
                    )
            }

            val distinctRows =
                manifest.seats
                    .distinctBy { it.row.lowercase() }
                    .map { SceneControlSpec.Segmented.Option(it.row, it.rowLabel.ifBlank { it.row }) }
            val distinctLevels =
                manifest.seats
                    .distinctBy { it.level.lowercase() }
                    .map { SceneControlSpec.Segmented.Option(it.level, it.levelLabel.ifBlank { it.level }) }

            if (distinctRows.size > 1) {
                val defaultRow =
                    manifest.defaultRow.takeIf { r -> distinctRows.any { it.value.equals(r, ignoreCase = true) } }
                        ?: distinctRows.first().value
                defaults[PARAM_SCENE_ROW] = defaultRow
                controls +=
                    SceneControlSpec.Segmented(
                        key = PARAM_SCENE_ROW,
                        title = "排位",
                        sectionHeader = "座位",
                        options = distinctRows,
                        defaultValue = defaultRow,
                        placement = SceneControlPlacement.BOTH,
                    )
            }
            if (distinctLevels.size > 1) {
                val defaultLevel =
                    manifest.defaultLevel.takeIf { l -> distinctLevels.any { it.value.equals(l, ignoreCase = true) } }
                        ?: distinctLevels.first().value
                defaults[PARAM_SCENE_LEVEL] = defaultLevel
                controls +=
                    SceneControlSpec.Segmented(
                        key = PARAM_SCENE_LEVEL,
                        title = "高度",
                        sectionHeader = "高度",
                        options = distinctLevels,
                        defaultValue = defaultLevel,
                        placement = SceneControlPlacement.BOTH,
                    )
            }

            if (manifest.lighting.supportsDynamic) {
                defaults[PARAM_SCENE_DYNAMIC_LIGHT] = "true"
                controls +=
                    SceneControlSpec.Toggle(
                        key = PARAM_SCENE_DYNAMIC_LIGHT,
                        title = "动态光影",
                        subtitleOn = "侧墙格栅、吊顶与阶梯地台随画面明暗和色彩反光",
                        subtitleOff = "使用静态影厅建筑光影",
                        defaultValue = true,
                        isDynamicLightControl = true,
                        placement = SceneControlPlacement.BOTH,
                    )
            }

            return CinemaSceneMetadata(
                id = canonicalId,
                title = manifest.name.ifBlank { canonicalId },
                subtitle = manifest.subtitle.ifBlank { "3D 影厅" },
                icon =
                    if (canonicalId == SCENE_ID_GRAND_CINEMA) SceneIconKey.GRAND_CINEMA
                    else SceneIconKey.CUSTOM_THEATER,
                requiresStage = true,
                ownsScreenGeometry = true,
                supportsDynamicLighting = manifest.lighting.supportsDynamic,
                stageBackdrop = backdrop,
                supportsNativeSurface = false,
                sortOrder = manifest.sortOrder,
                defaultParams = defaults,
                controls = controls,
            )
        }
    }
}

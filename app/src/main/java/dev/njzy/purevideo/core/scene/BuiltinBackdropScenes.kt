package dev.njzy.purevideo.core.scene

import kotlin.math.roundToInt

const val PARAM_DIM_LEVEL = "dim"
const val PARAM_DIM_TINT = "tint"
const val PARAM_SHOW_HANDS = "show_hands"

object PassthroughScenePlugin : CinemaScenePlugin {
    override val metadata: CinemaSceneMetadata =
        CinemaSceneMetadata(
            id = SCENE_ID_PASSTHROUGH,
            title = "透视",
            subtitle = "真实空间",
            icon = SceneIconKey.PASSTHROUGH,
            requiresStage = false,
            ownsScreenGeometry = false,
            supportsDynamicLighting = false,
            stageBackdrop = SceneStageBackdrop.NONE,
            supportsNativeSurface = true,
            sortOrder = 0,
            defaultParams = emptyMap(),
            controls =
                listOf(
                    SceneControlSpec.Notice(
                        key = "passthrough_notice",
                        text = "共享空间透视 · 播放时窗口底标 3 秒自动隐藏",
                        placement = SceneControlPlacement.DRAWER_ONLY,
                    )
                ),
        )

    override fun formatDiagnosticSummary(
        params: Map<String, String>,
        stageSettled: Boolean,
        dynamicLightFallback: Boolean,
    ): String = "透视 (共享空间) · 底标自动隐藏"
}

object DimmedScenePlugin : CinemaScenePlugin {
    override val metadata: CinemaSceneMetadata =
        CinemaSceneMetadata(
            id = SCENE_ID_DIMMED,
            title = "柔暗",
            subtitle = "沉浸压暗",
            icon = SceneIconKey.DIMMED,
            requiresStage = true,
            ownsScreenGeometry = false,
            supportsDynamicLighting = false,
            stageBackdrop = SceneStageBackdrop.DIMMED_WASH,
            supportsNativeSurface = true,
            sortOrder = 10,
            defaultParams = mapOf(PARAM_DIM_LEVEL to "0.60", PARAM_DIM_TINT to "true"),
            controls =
                listOf(
                    SceneControlSpec.Slider(
                        key = PARAM_DIM_LEVEL,
                        title = "柔暗压暗强度",
                        compactLabel = "压暗",
                        min = 0.05f,
                        max = 0.90f,
                        defaultValue = 0.60f,
                        formatPercent = true,
                        placement = SceneControlPlacement.BOTH,
                    ),
                    SceneControlSpec.Toggle(
                        key = PARAM_DIM_TINT,
                        title = "环境光随画面染色",
                        subtitleOn = "周围暗场随当前色调缓慢呼吸",
                        subtitleOff = "周围暗场保持中性深空灰",
                        defaultValue = true,
                        placement = SceneControlPlacement.DRAWER_ONLY,
                    ),
                ),
        )

    override fun resolveDimLevel(params: Map<String, String>): Float =
        params.sceneFloat(PARAM_DIM_LEVEL, default = 0.60f, min = 0.05f, max = 0.90f)

    override fun resolveEnvTint(params: Map<String, String>): Boolean =
        params.sceneBool(PARAM_DIM_TINT, default = true)

    override fun formatDiagnosticSummary(
        params: Map<String, String>,
        stageSettled: Boolean,
        dynamicLightFallback: Boolean,
    ): String {
        val pct = (resolveDimLevel(params).coerceIn(0f, 0.90f) * 100f).roundToInt()
        return "柔暗压暗 $pct% (Mixed) · 底标自动隐藏"
    }
}

object PureBlackScenePlugin : CinemaScenePlugin {
    override val metadata: CinemaSceneMetadata =
        CinemaSceneMetadata(
            id = SCENE_ID_PURE_BLACK,
            title = "纯黑影院",
            subtitle = "无光虚空",
            icon = SceneIconKey.PURE_BLACK,
            requiresStage = true,
            ownsScreenGeometry = false,
            supportsDynamicLighting = false,
            stageBackdrop = SceneStageBackdrop.PURE_BLACK_SEAL,
            supportsNativeSurface = true,
            sortOrder = 20,
            defaultParams = mapOf(PARAM_SHOW_HANDS to "true"),
            controls =
                listOf(
                    SceneControlSpec.Toggle(
                        key = PARAM_SHOW_HANDS,
                        title = "显示手部",
                        subtitleOn = "在纯黑空间中保留真实手部与手柄",
                        subtitleOff = "已隐藏真实手部，全黑纯粹观影零干扰",
                        defaultValue = true,
                        placement = SceneControlPlacement.BOTH,
                    ),
                ),
        )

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
}

package dev.njzy.purevideo.core.scene

import dev.njzy.purevideo.core.model.CinemaEnvMode
import java.util.Locale

const val SCENE_ID_PASSTHROUGH = "builtin.passthrough"
const val SCENE_ID_DIMMED = "builtin.dimmed"
const val SCENE_ID_PURE_BLACK = "builtin.pure_black"
const val SCENE_ID_GRAND_CINEMA = "builtin.grand_cinema"

/**
 * Maps legacy short IDs (`passthrough`, `dimmed`, `pure_black`, `grand_cinema`, or blank)
 * onto canonical namespaced scene IDs while preserving external plugin IDs verbatim
 * (e.g. `community.starfield` for M3 `.pvscene.zip` packages).
 */
fun normalizeSceneId(raw: String?): String {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return SCENE_ID_PASSTHROUGH
    return when (clean.lowercase(Locale.US)) {
        "passthrough", SCENE_ID_PASSTHROUGH -> SCENE_ID_PASSTHROUGH
        "dimmed", SCENE_ID_DIMMED -> SCENE_ID_DIMMED
        "pure_black", SCENE_ID_PURE_BLACK -> SCENE_ID_PURE_BLACK
        "grand_cinema", SCENE_ID_GRAND_CINEMA -> SCENE_ID_GRAND_CINEMA
        else -> clean
    }
}

enum class SceneIconKey {
    PASSTHROUGH,
    DIMMED,
    PURE_BLACK,
    GRAND_CINEMA,
    CUSTOM_THEATER,
}

/**
 * Backdrop behavior driven on PureVideo's single Mixed Stage (`CINEMA_DIM_STAGE_ID`).
 * External `.pvscene.zip` halls in M3 reuse `PURE_BLACK_SEAL` (or `DIMMED_WASH`) without
 * ever opening a second Stage.
 */
enum class SceneStageBackdrop {
    NONE,
    DIMMED_WASH,
    PURE_BLACK_SEAL;

    fun toCinemaEnvMode(): CinemaEnvMode =
        when (this) {
            NONE -> CinemaEnvMode.PASSTHROUGH
            DIMMED_WASH -> CinemaEnvMode.DIMMED
            PURE_BLACK_SEAL -> CinemaEnvMode.PURE_BLACK
        }
}

enum class SceneControlPlacement {
    BOTH,
    POPOVER_ONLY,
    DRAWER_ONLY,
}

/**
 * Declarative UI specification exposed by each [CinemaScenePlugin].
 * `Controls.kt` renders every scene's parameters generically from these specs with zero
 * scene-specific business branches.
 */
sealed class SceneControlSpec {
    abstract val key: String
    abstract val title: String
    abstract val placement: SceneControlPlacement

    data class Segmented(
        override val key: String,
        override val title: String,
        val options: List<Option>,
        val defaultValue: String,
        val sectionHeader: String = "",
        override val placement: SceneControlPlacement = SceneControlPlacement.BOTH,
    ) : SceneControlSpec() {
        data class Option(
            val value: String,
            val label: String,
        )
    }

    data class Toggle(
        override val key: String,
        override val title: String,
        val subtitleOn: String = "",
        val subtitleOff: String = "",
        val defaultValue: Boolean = false,
        val isDynamicLightControl: Boolean = false,
        override val placement: SceneControlPlacement = SceneControlPlacement.BOTH,
    ) : SceneControlSpec()

    data class Slider(
        override val key: String,
        override val title: String,
        val compactLabel: String = title,
        val min: Float,
        val max: Float,
        val defaultValue: Float,
        val formatPercent: Boolean = true,
        override val placement: SceneControlPlacement = SceneControlPlacement.BOTH,
    ) : SceneControlSpec()

    data class Notice(
        override val key: String,
        override val title: String = "",
        val text: String,
        override val placement: SceneControlPlacement = SceneControlPlacement.DRAWER_ONLY,
    ) : SceneControlSpec()
}

data class CinemaSceneMetadata(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: SceneIconKey = SceneIconKey.CUSTOM_THEATER,
    val requiresStage: Boolean = false,
    val ownsScreenGeometry: Boolean = false,
    val supportsDynamicLighting: Boolean = false,
    val prefersSingleRowAboveDanmaku: Boolean = false,
    val stageBackdrop: SceneStageBackdrop = SceneStageBackdrop.NONE,
    val supportsNativeSurface: Boolean = !ownsScreenGeometry,
    val sortOrder: Int = 100,
    val defaultParams: Map<String, String> = emptyMap(),
    val controls: List<SceneControlSpec> = emptyList(),
)

/**
 * Sanitizes a plugin's persisted key-value parameters against its declarative [SceneControlSpec]
 * definitions while preserving unknown future keys safely.
 */
fun sanitizeSceneParamsBySpecs(
    defaults: Map<String, String>,
    controls: List<SceneControlSpec>,
    raw: Map<String, String>,
): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    defaults.forEach { (k, v) -> if (k.isNotBlank()) out[k] = v }
    val specsByKey = controls.associateBy { it.key }
    raw.forEach { (rawKey, rawVal) ->
        val k = rawKey.trim()
        if (k.isEmpty()) return@forEach
        if (k !in specsByKey) {
            out[k] = rawVal.trim()
        }
    }
    controls.forEach { spec ->
        val rawVal = raw[spec.key]?.trim()
        when (spec) {
            is SceneControlSpec.Segmented -> {
                val allowed = spec.options.map { it.value }.toSet()
                out[spec.key] =
                    if (rawVal != null && rawVal in allowed) rawVal
                    else spec.defaultValue
            }
            is SceneControlSpec.Toggle -> {
                val parsed =
                    when (rawVal?.lowercase(Locale.US)) {
                        "true", "1", "yes", "on" -> true
                        "false", "0", "no", "off" -> false
                        else -> spec.defaultValue
                    }
                out[spec.key] = parsed.toString()
            }
            is SceneControlSpec.Slider -> {
                val parsed = rawVal?.toFloatOrNull()?.takeIf { it.isFinite() } ?: spec.defaultValue
                val clamped = parsed.coerceIn(spec.min, spec.max)
                out[spec.key] = String.format(Locale.US, "%.4f", clamped).trimEnd('0').trimEnd('.')
            }
            is SceneControlSpec.Notice -> Unit
        }
    }
    return out
}

fun Map<String, String>.sceneBool(key: String, default: Boolean): Boolean =
    when (this[key]?.trim()?.lowercase(Locale.US)) {
        "true", "1", "yes", "on" -> true
        "false", "0", "no", "off" -> false
        else -> default
    }

fun Map<String, String>.sceneFloat(key: String, default: Float, min: Float, max: Float): Float {
    val parsed = this[key]?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: default
    return parsed.coerceIn(min, max)
}

/**
 * Unified Cinema Scene SPI implemented by built-in scenes (`builtin.passthrough`,
 * `builtin.dimmed`, `builtin.pure_black`, `builtin.grand_cinema`) and future M3 external
 * `.pvscene.zip` / `.pvdirector.json` theater packages.
 */
interface CinemaScenePlugin {
    val id: String
        get() = metadata.id

    val metadata: CinemaSceneMetadata

    fun sanitizeParams(raw: Map<String, String>): Map<String, String> =
        sanitizeSceneParamsBySpecs(metadata.defaultParams, metadata.controls, raw)

    fun isDynamicLightingEnabled(params: Map<String, String>): Boolean = false

    fun isHandsHidden(params: Map<String, String>): Boolean = false

    fun resolveDimLevel(params: Map<String, String>): Float = 0f

    fun resolveEnvTint(params: Map<String, String>): Boolean = false

    fun formatDiagnosticSummary(
        params: Map<String, String>,
        stageSettled: Boolean,
        dynamicLightFallback: Boolean = false,
    ): String

    /** Returns a Stage presenter when [CinemaSceneMetadata.ownsScreenGeometry] is `true`. */
    fun createStagePresenter(): StageScenePresenter? = null
}

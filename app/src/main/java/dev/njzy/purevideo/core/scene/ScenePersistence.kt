package dev.njzy.purevideo.core.scene

import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.resolveCinemaEnvMode
import java.util.Locale

/**
 * Pure snapshot of the currently effective spatial cinema scene resolved through
 * [CinemaSceneRegistry], separating persisted user preference (`Prefs.activeSceneId` /
 * `Prefs.sceneParams`) from session-local fallbacks (Stage unavailable / scenery failure /
 * dynamic lighting failure).
 */
data class ResolvedCinemaSceneState(
    val requestedSceneId: String,
    val plugin: CinemaScenePlugin,
    val params: Map<String, String>,
    val fellBackFromUnavailable: Boolean = false,
    val dynamicLightFallback: Boolean = false,
) {
    val sceneId: String
        get() = plugin.id

    val envMode: CinemaEnvMode
        get() = plugin.metadata.stageBackdrop.toCinemaEnvMode()

    val requiresStage: Boolean
        get() = plugin.metadata.requiresStage

    val ownsScreenGeometry: Boolean
        get() = plugin.metadata.ownsScreenGeometry

    val dynamicLightingActive: Boolean
        get() =
            plugin.metadata.supportsDynamicLighting &&
                !dynamicLightFallback &&
                plugin.isDynamicLightingEnabled(params)

    val pureBlackBackdrop: Boolean
        get() = plugin.metadata.stageBackdrop == SceneStageBackdrop.PURE_BLACK_SEAL

    val dimLevel: Float
        get() = if (plugin.metadata.stageBackdrop == SceneStageBackdrop.DIMMED_WASH) plugin.resolveDimLevel(params) else 0f

    val envTint: Boolean
        get() = if (plugin.metadata.stageBackdrop == SceneStageBackdrop.DIMMED_WASH) plugin.resolveEnvTint(params) else false

    val hideHands: Boolean
        get() = pureBlackBackdrop && plugin.isHandsHidden(params)
}

/**
 * Resolves the requested canonical scene ID from [Prefs]:
 * - Uses `p.activeSceneId` when present (normalized for legacy aliases).
 * - Falls back to legacy `pureBlack` / `envDim` fields when `activeSceneId` is blank
 *   (e.g. unit tests constructing `Prefs(pureBlack = true)` directly).
 */
fun resolveRequestedSceneId(p: Prefs): String {
    if (p.activeSceneId.isNotBlank()) return normalizeSceneId(p.activeSceneId)
    return when (resolveCinemaEnvMode(p.pureBlack, p.envDim)) {
        CinemaEnvMode.PURE_BLACK -> SCENE_ID_PURE_BLACK
        CinemaEnvMode.DIMMED -> SCENE_ID_DIMMED
        CinemaEnvMode.PASSTHROUGH -> SCENE_ID_PASSTHROUGH
    }
}

/**
 * Deep-sanitizes a persisted `sceneParams` map defensively (tolerates `null` maps/values from Gson
 * deserializing malformed or legacy JSON).
 */
fun sanitizeRawSceneParamsMap(raw: Map<String, Map<String, String>>?): Map<String, Map<String, String>> {
    val rawEntries: Map<*, *> = raw ?: return emptyMap()
    if (rawEntries.isEmpty()) return emptyMap()
    val out = LinkedHashMap<String, Map<String, String>>()
    for ((rawSceneKey, rawInner) in rawEntries) {
        val sceneKey = (rawSceneKey as? String)?.trim().orEmpty()
        val innerEntries = rawInner as? Map<*, *> ?: continue
        if (sceneKey.isEmpty()) continue
        val canonical = normalizeSceneId(sceneKey)
        val innerOut = LinkedHashMap<String, String>()
        for ((k, v) in innerEntries) {
            val cleanK = (k as? String)?.trim().orEmpty()
            val cleanV = (v as? String)?.trim() ?: continue
            if (cleanK.isNotEmpty()) innerOut[cleanK] = cleanV
        }
        if (innerOut.isNotEmpty()) {
            out[canonical] = innerOut
        }
    }
    return out
}

/**
 * Resolves the effective scene plugin and sanitized parameters for [p] without mutating [p],
 * applying session-local Stage/scenery/lighting fallbacks cleanly.
 */
fun resolveEffectiveSceneState(
    p: Prefs,
    registry: CinemaSceneRegistry = CinemaSceneRegistry.default,
    stageUnavailable: Boolean = false,
    sceneryUnavailable: Boolean = false,
    dynamicLightUnavailable: Boolean = false,
): ResolvedCinemaSceneState {
    val requestedId = resolveRequestedSceneId(p)
    val basePlugin = registry.resolveOrFallback(requestedId, nativeSurface = p.native)
    var fellBack = basePlugin.id != requestedId
    val effectivePlugin =
        when {
            stageUnavailable && basePlugin.metadata.requiresStage && basePlugin.metadata.ownsScreenGeometry -> {
                fellBack = true
                registry.find(SCENE_ID_PASSTHROUGH) ?: PassthroughScenePlugin
            }
            sceneryUnavailable && basePlugin.metadata.ownsScreenGeometry -> {
                fellBack = true
                if (basePlugin.metadata.stageBackdrop == SceneStageBackdrop.PURE_BLACK_SEAL) {
                    registry.find(SCENE_ID_PURE_BLACK) ?: PureBlackScenePlugin
                } else {
                    registry.find(SCENE_ID_PASSTHROUGH) ?: PassthroughScenePlugin
                }
            }
            else -> basePlugin
        }

    val savedForScene = sanitizeRawSceneParamsMap(p.sceneParams)[effectivePlugin.id].orEmpty()
    val mergedRaw = LinkedHashMap<String, String>(savedForScene)
    // Seamless interop when legacy Prefs fields were populated without explicit sceneParams entries
    if (effectivePlugin.metadata.stageBackdrop == SceneStageBackdrop.DIMMED_WASH) {
        if (PARAM_DIM_LEVEL !in mergedRaw && p.envDim > 0.01f) {
            mergedRaw[PARAM_DIM_LEVEL] = String.format(Locale.US, "%.4f", p.envDim.coerceIn(0.05f, 0.90f))
        }
        if (PARAM_DIM_TINT !in mergedRaw) {
            mergedRaw[PARAM_DIM_TINT] = p.envTint.toString()
        }
    } else if (effectivePlugin.metadata.stageBackdrop == SceneStageBackdrop.PURE_BLACK_SEAL) {
        if (PARAM_SHOW_HANDS !in mergedRaw) {
            mergedRaw[PARAM_SHOW_HANDS] = (!p.pureBlackHideHands).toString()
        }
    }

    val sanitizedParams = effectivePlugin.sanitizeParams(mergedRaw)
    return ResolvedCinemaSceneState(
        requestedSceneId = requestedId,
        plugin = effectivePlugin,
        params = sanitizedParams,
        fellBackFromUnavailable = fellBack,
        dynamicLightFallback = dynamicLightUnavailable,
    )
}

/**
 * Returns a copy of [Prefs] reflecting a user's explicit scene selection while preserving saved
 * parameters for all previously configured scenes (so leaving and returning restores seat/dim/light).
 */
fun applySceneSelectionToPrefs(
    p: Prefs,
    sceneId: String,
    registry: CinemaSceneRegistry = CinemaSceneRegistry.default,
    rememberedDim: Float = 0.60f,
): Prefs {
    val plugin = registry.resolveOrFallback(sceneId, nativeSurface = p.native)
    val allParams = LinkedHashMap(sanitizeRawSceneParamsMap(p.sceneParams))
    val currentForScene = LinkedHashMap(allParams[plugin.id].orEmpty())
    if (plugin.metadata.stageBackdrop == SceneStageBackdrop.DIMMED_WASH && PARAM_DIM_LEVEL !in currentForScene) {
        val seedDim = if (p.envDim > 0.05f) p.envDim else rememberedDim
        currentForScene[PARAM_DIM_LEVEL] = String.format(Locale.US, "%.4f", seedDim.coerceIn(0.05f, 0.90f))
        if (PARAM_DIM_TINT !in currentForScene) currentForScene[PARAM_DIM_TINT] = p.envTint.toString()
    }
    if (plugin.metadata.stageBackdrop == SceneStageBackdrop.PURE_BLACK_SEAL && PARAM_SHOW_HANDS !in currentForScene) {
        currentForScene[PARAM_SHOW_HANDS] = (!p.pureBlackHideHands).toString()
    }
    val sanitized = plugin.sanitizeParams(currentForScene)
    if (sanitized.isNotEmpty()) {
        allParams[plugin.id] = sanitized
    }
    return syncLegacySceneFieldsOnPrefs(
        p.copy(activeSceneId = plugin.id, sceneParams = allParams),
        plugin = plugin,
        params = sanitized,
    )
}

/**
 * Updates a single declarative parameter [key] -> [value] for [sceneId] and keeps legacy mirror
 * fields (`pureBlack`, `envDim`, `envTint`, `pureBlackHideHands`) synchronized.
 */
fun updateSceneParamInPrefs(
    p: Prefs,
    sceneId: String,
    key: String,
    value: String,
    registry: CinemaSceneRegistry = CinemaSceneRegistry.default,
): Prefs {
    val plugin = registry.resolveOrFallback(sceneId, nativeSurface = p.native)
    val allParams = LinkedHashMap(sanitizeRawSceneParamsMap(p.sceneParams))
    val nextRaw = LinkedHashMap(allParams[plugin.id].orEmpty())
    nextRaw[key] = value
    val sanitized = plugin.sanitizeParams(nextRaw)
    allParams[plugin.id] = sanitized
    val updated = p.copy(activeSceneId = plugin.id, sceneParams = allParams)
    return syncLegacySceneFieldsOnPrefs(updated, plugin = plugin, params = sanitized)
}

private fun syncLegacySceneFieldsOnPrefs(
    p: Prefs,
    plugin: CinemaScenePlugin,
    params: Map<String, String>,
): Prefs =
    when (plugin.metadata.stageBackdrop) {
        SceneStageBackdrop.NONE ->
            p.copy(pureBlack = false, envDim = 0f)
        SceneStageBackdrop.DIMMED_WASH ->
            p.copy(
                pureBlack = false,
                envDim = plugin.resolveDimLevel(params),
                envTint = plugin.resolveEnvTint(params),
            )
        SceneStageBackdrop.PURE_BLACK_SEAL ->
            p.copy(
                pureBlack = true,
                pureBlackHideHands = plugin.isHandsHidden(params),
            )
    }

/**
 * Projects [ResolvedCinemaSceneState] into an effective [Prefs] view used by rendering & controls
 * when a temporary Stage fallback occurs, WITHOUT mutating the user's saved [Prefs].
 */
fun projectSceneFallbackPrefs(p: Prefs, resolved: ResolvedCinemaSceneState): Prefs =
    if (!resolved.fellBackFromUnavailable) p
    else syncLegacySceneFieldsOnPrefs(p.copy(activeSceneId = resolved.sceneId), resolved.plugin, resolved.params)

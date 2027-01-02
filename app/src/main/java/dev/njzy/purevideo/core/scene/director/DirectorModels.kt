package dev.njzy.purevideo.core.scene.director

import com.google.gson.JsonParser
import dev.njzy.purevideo.core.plugin.DEFAULT_HOST_CAPABILITIES
import dev.njzy.purevideo.core.plugin.PluginCompatibilityResult
import dev.njzy.purevideo.core.plugin.PluginManifest
import dev.njzy.purevideo.core.plugin.evaluatePluginCompatibility
import dev.njzy.purevideo.core.plugin.parseStrictSemver
import dev.njzy.purevideo.core.plugin.resolveCurrentHostAppVersion
import dev.njzy.purevideo.core.scene.external.PARAM_SCENE_DYNAMIC_LIGHT
import dev.njzy.purevideo.core.scene.external.PARAM_SCENE_SEAT
import dev.njzy.purevideo.core.scene.external.optArr
import dev.njzy.purevideo.core.scene.external.optBool
import dev.njzy.purevideo.core.scene.external.optFloat
import dev.njzy.purevideo.core.scene.external.optInt
import dev.njzy.purevideo.core.scene.external.optObj
import dev.njzy.purevideo.core.scene.external.optStr
import dev.njzy.purevideo.core.scene.external.optStrList
import dev.njzy.purevideo.core.scene.normalizeSceneId

const val CURRENT_DIRECTOR_API_VERSION = 1
private val DIRECTOR_ID_PATTERN = Regex("""^[a-z0-9][a-z0-9._-]{1,63}$""")

data class DirectorMatchRule(
    val tmdbIds: List<String> = emptyList(),
    val imdbIds: List<String> = emptyList(),
    val titlePatterns: List<String> = emptyList(),
) {
    val isEmpty: Boolean
        get() = tmdbIds.isEmpty() && imdbIds.isEmpty() && titlePatterns.isEmpty()
}

data class DirectorTransitionSpec(
    val kind: String = "curtain_sweep",
    val durationMs: Long = 600L,
)

data class DirectorLightingOverride(
    val dynamic: Boolean? = null,
    val gain: Float? = null,
    val tintHex: String = "",
)

data class DirectorCue(
    val id: String = "",
    val startMs: Long = 0L,
    val chapterPattern: String = "",
    val sceneId: String = "",
    val seatId: String = "",
    val seatParams: Map<String, String> = emptyMap(),
    val transition: DirectorTransitionSpec = DirectorTransitionSpec(),
    val lighting: DirectorLightingOverride? = null,
) {
    val canonicalSceneId: String
        get() = normalizeSceneId(sceneId)

    fun effectiveSceneParams(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        if (seatId.isNotBlank()) out[PARAM_SCENE_SEAT] = seatId.trim()
        seatParams.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) out[k.trim()] = v.trim()
        }
        lighting?.dynamic?.let { dyn -> out[PARAM_SCENE_DYNAMIC_LIGHT] = dyn.toString() }
        return out
    }
}

data class DirectorScriptSpec(
    val id: String = "",
    val type: String = "director",
    val name: String = "",
    val description: String = "",
    val version: String = "1.0.0",
    val apiVersion: Int = CURRENT_DIRECTOR_API_VERSION,
    val minAppVersion: String = "",
    val maxAppVersion: String = "",
    val requiredHostCapabilities: List<String> = emptyList(),
    val author: String = "",
    val match: DirectorMatchRule = DirectorMatchRule(),
    val requiresScenes: List<String> = emptyList(),
    val cues: List<DirectorCue> = emptyList(),
) {
    fun toCompatibilityManifest(): PluginManifest =
        PluginManifest(
            id = id,
            name = name,
            version = version,
            apiVersion = apiVersion,
            description = description,
            author = author,
            minAppVersion = minAppVersion,
            maxAppVersion = maxAppVersion,
            requiredHostCapabilities = requiredHostCapabilities,
        )
}

data class InstalledDirectorRecord(
    val spec: DirectorScriptSpec,
    val filePath: String,
    val sha256: String = "",
    val installedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val installSource: String = "local",
    val sourceUrl: String = "",
)

fun evaluateDirectorCompatibility(
    spec: DirectorScriptSpec,
    currentAppVersion: String = resolveCurrentHostAppVersion(),
    hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
): PluginCompatibilityResult =
    evaluatePluginCompatibility(
        manifest = spec.toCompatibilityManifest(),
        currentAppVersion = currentAppVersion,
        hostCapabilities = hostCapabilities,
    )

fun validateDirectorScript(spec: DirectorScriptSpec): String? {
    val cleanId = spec.id.trim()
    if (cleanId.isEmpty() || !DIRECTOR_ID_PATTERN.matches(cleanId)) {
        return "导演轨 id 无效（仅支持小写字母、数字及 ._ -，长度 2–64）"
    }
    if (!spec.type.equals("director", ignoreCase = true)) {
        return "导演轨清单 type 必须为 \"director\"（当前为 \"${spec.type}\"）"
    }
    if (spec.name.isBlank()) return "导演轨缺少名称 (name)"
    if (parseStrictSemver(spec.version) == null) {
        return "导演轨版本号无效：${spec.version}"
    }
    if (spec.apiVersion != CURRENT_DIRECTOR_API_VERSION) {
        return "不支持的导演轨协议版本 apiVersion=${spec.apiVersion}（当前仅支持 v$CURRENT_DIRECTOR_API_VERSION）"
    }
    if (spec.match.isEmpty) {
        return "导演轨至少需配置一条影片匹配规则（imdbIds / tmdbIds / titlePatterns）"
    }
    if (spec.cues.isEmpty()) {
        return "导演轨至少需包含 1 条切厅节点 (cues)"
    }
    val badCue =
        spec.cues.firstOrNull { cue ->
            cue.sceneId.isBlank() || cue.startMs < 0L
        }
    if (badCue != null) {
        return "导演轨节点配置无效：${badCue.id.ifBlank { "(未命名 cue)" }}"
    }
    return null
}

fun parseDirectorScriptJson(raw: String): DirectorScriptSpec {
    val root = JsonParser.parseString(raw).asJsonObject
    val matchObj = root.optObj("match")
    val match =
        DirectorMatchRule(
            tmdbIds = matchObj?.optStrList("tmdbIds").orEmpty(),
            imdbIds = matchObj?.optStrList("imdbIds").orEmpty(),
            titlePatterns = matchObj?.optStrList("titlePatterns").orEmpty(),
        )
    val cues =
        root.optArr("cues").mapIndexedNotNull { idx, elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapIndexedNotNull null
            val seatParams = LinkedHashMap<String, String>()
            obj.optObj("seatParams")?.entrySet()?.forEach { (k, v) ->
                if (v != null && !v.isJsonNull) {
                    runCatching { v.asString.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
                        seatParams[k.trim()] = it
                    }
                }
            }
            val transObj = obj.optObj("transition")
            val transition =
                DirectorTransitionSpec(
                    kind = transObj?.optStr("kind").orEmpty().ifBlank { "curtain_sweep" },
                    durationMs =
                        transObj?.get("durationMs")?.takeIf { !it.isJsonNull }?.let {
                            runCatching { it.asLong }.getOrNull()
                        }?.coerceIn(0L, 3_000L) ?: 600L,
                )
            val lightObj = obj.optObj("lighting")
            val lighting =
                if (lightObj != null) {
                    val dyn =
                        if (lightObj.has("dynamic") && !lightObj.get("dynamic").isJsonNull)
                            lightObj.optBool("dynamic", true)
                        else null
                    val gain =
                        if (lightObj.has("gain") && !lightObj.get("gain").isJsonNull)
                            lightObj.optFloat("gain", 1f).coerceIn(0.1f, 4f)
                        else null
                    DirectorLightingOverride(
                        dynamic = dyn,
                        gain = gain,
                        tintHex = lightObj.optStr("tintHex"),
                    )
                } else null
            val startMs =
                obj.get("startMs")?.takeIf { !it.isJsonNull }?.let {
                    runCatching { it.asLong }.getOrNull()
                } ?: 0L
            DirectorCue(
                id = obj.optStr("id").ifBlank { "cue_$idx" },
                startMs = startMs,
                chapterPattern = obj.optStr("chapterPattern"),
                sceneId = obj.optStr("sceneId"),
                seatId = obj.optStr("seatId"),
                seatParams = seatParams,
                transition = transition,
                lighting = lighting,
            )
        }

    return DirectorScriptSpec(
        id = root.optStr("id"),
        type = root.optStr("type").ifBlank { "director" },
        name = root.optStr("name"),
        description = root.optStr("description"),
        version = root.optStr("version").ifBlank { "1.0.0" },
        apiVersion = root.optInt("apiVersion", CURRENT_DIRECTOR_API_VERSION),
        minAppVersion = root.optStr("minAppVersion"),
        maxAppVersion = root.optStr("maxAppVersion"),
        requiredHostCapabilities = root.optStrList("requiredHostCapabilities"),
        author = root.optStr("author"),
        match = match,
        requiresScenes = root.optStrList("requiresScenes").map { normalizeSceneId(it) },
        cues = cues,
    )
}

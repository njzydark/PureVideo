package dev.njzy.purevideo.core.scene.external

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import dev.njzy.purevideo.core.plugin.DEFAULT_HOST_CAPABILITIES
import dev.njzy.purevideo.core.plugin.PluginCompatibilityResult
import dev.njzy.purevideo.core.plugin.PluginManifest
import dev.njzy.purevideo.core.plugin.evaluatePluginCompatibility
import dev.njzy.purevideo.core.plugin.parseStrictSemver
import dev.njzy.purevideo.core.plugin.resolveCurrentHostAppVersion
import dev.njzy.purevideo.core.scene.SCENE_ID_DIMMED
import dev.njzy.purevideo.core.scene.SCENE_ID_PASSTHROUGH
import dev.njzy.purevideo.core.scene.SCENE_ID_PURE_BLACK
import dev.njzy.purevideo.core.scene.SceneStageBackdrop
import dev.njzy.purevideo.core.scene.StageScreenPlacement
import dev.njzy.purevideo.core.scene.normalizeSceneId
import dev.njzy.purevideo.ui.Rgb
import java.io.File
import java.util.Locale

const val CURRENT_SCENE_API_VERSION = 1
const val PARAM_SCENE_ROW = "row"
const val PARAM_SCENE_LEVEL = "level"
const val PARAM_SCENE_SEAT = "seat"
const val PARAM_SCENE_DYNAMIC_LIGHT = "dynamic_light"

private val SCENE_ID_PATTERN = Regex("""^[a-z0-9][a-z0-9._-]{1,63}$""")
private val RESERVED_BACKDROP_SCENE_IDS =
    setOf(SCENE_ID_PASSTHROUGH, SCENE_ID_DIMMED, SCENE_ID_PURE_BLACK)

sealed class GlbModelSource {
    abstract val cacheKey: String
    abstract val extension: String

    data class Asset(val assetPath: String) : GlbModelSource() {
        val cleanPath: String
            get() = assetPath.removePrefix("asset://").removePrefix("/")

        val assetUri: String
            get() = "asset://$cleanPath"

        override val cacheKey: String
            get() = assetUri

        override val extension: String
            get() = cleanPath.substringAfterLast('.', "").lowercase(Locale.US)
    }

    data class DiskFile(val file: File) : GlbModelSource() {
        override val cacheKey: String
            get() = "file://${file.absolutePath}@${file.lastModified()}:${file.length()}"

        override val extension: String
            get() = file.extension.lowercase(Locale.US)
    }
}

data class SceneScreenSpec(
    val width: Float = 14f,
    val aspect: Float = 2.39f,
    val centerY: Float = 3.5288703f,
    val frontZ: Float = -0.1f,
    val domeRadius: Float = 20f,
    val clearance: Float = 0.6f,
    val ceilingY: Float = 7.0577407f,
) {
    val frameHeight: Float
        get() = if (aspect.isFinite() && aspect > 0.1f) width / aspect else width / (16f / 9f)

    fun computePlacement(seat: SceneSeatSpec, videoAspect: Float): StageScreenPlacement {
        val safeAspect = if (videoAspect.isFinite() && videoAspect > 0.1f) videoAspect else 16f / 9f
        val maxW = width.coerceAtLeast(1f)
        val maxH = frameHeight.coerceAtLeast(0.5f)
        val fittedW = minOf(maxW, maxH * safeAspect)
        val fittedH = minOf(maxH, maxW / safeAspect)
        val baseCeiling =
            if (ceilingY.isFinite() && ceilingY > centerY + maxH * 0.5f) ceilingY
            else centerY + maxH * 0.5f + clearance.coerceAtLeast(0.2f)
        return StageScreenPlacement(
            screenWidth = fittedW,
            screenHeight = fittedH,
            screenY = centerY + seat.floorY,
            screenZ = seat.screenZ,
            floorY = seat.floorY,
            ceilingY = baseCeiling + seat.floorY,
            domeRadius = domeRadius.coerceAtLeast(12f),
            screenX = seat.screenX,
        )
    }
}

data class SceneSeatSpec(
    val id: String = "middle_floor",
    val row: String = "middle",
    val rowLabel: String = "中",
    val level: String = "floor",
    val levelLabel: String = "一楼",
    val screenZ: Float = -10f,
    val floorY: Float = 0f,
    val screenX: Float = 0f,
)

data class ScenePointLightSpec(
    val id: String = "",
    val position: List<Float> = listOf(0f, 3.5f, 1.5f),
    val zone: String = "center",
    val intensity: Float = 180f,
    val staticIntensity: Float = 65f,
    val attenuationRadius: Float = 20f,
    val tintHex: String = "#FFFFFF",
    val staticTintHex: String = "#C8D6EA",
) {
    val x: Float get() = position.getOrElse(0) { 0f }.takeIf { it.isFinite() } ?: 0f
    val y: Float get() = position.getOrElse(1) { 3.5f }.takeIf { it.isFinite() } ?: 3.5f
    val z: Float get() = position.getOrElse(2) { 1.5f }.takeIf { it.isFinite() } ?: 1.5f
}

data class SceneEmissiveBindingSpec(
    val nodeName: String = "",
    val zone: String = "center",
    val weight: Float = 0.16f,
    val staticWeight: Float = 0.08f,
    val tintHex: String = "#FFFFFF",
    val staticTintHex: String = "#BACAE0",
    val materialSlot: Int = -1,
    val staticOnly: Boolean = false,
)

data class SceneLightingSpec(
    val supportsDynamic: Boolean = true,
    val gain: Float = 1.0f,
    val environmentIblScale: Float = 0.04f,
    val staticTintHex: String = "#BACAE0",
    val pointLights: List<ScenePointLightSpec> = emptyList(),
    val emissiveBindings: List<SceneEmissiveBindingSpec> = emptyList(),
)

data class SceneManifest(
    val id: String = "",
    val type: String = "scene",
    val name: String = "",
    val subtitle: String = "3D 影厅",
    val version: String = "1.0.0",
    val apiVersion: Int = CURRENT_SCENE_API_VERSION,
    val minAppVersion: String = "",
    val maxAppVersion: String = "",
    val requiredHostCapabilities: List<String> = emptyList(),
    val author: String = "",
    val model: String = "",
    val backdrop: String = "pure_black",
    val screen: SceneScreenSpec = SceneScreenSpec(),
    val seats: List<SceneSeatSpec> = emptyList(),
    val lighting: SceneLightingSpec = SceneLightingSpec(),
    val defaultRow: String = "",
    val defaultLevel: String = "",
    val sortOrder: Int = 100,
) {
    fun resolveStageBackdrop(): SceneStageBackdrop =
        when (backdrop.trim().lowercase(Locale.US)) {
            "none", "passthrough" -> SceneStageBackdrop.NONE
            "dimmed", "dimmed_wash" -> SceneStageBackdrop.DIMMED_WASH
            else -> SceneStageBackdrop.PURE_BLACK_SEAL
        }

    fun resolveSeat(params: Map<String, String>): SceneSeatSpec {
        if (seats.isEmpty()) return SceneSeatSpec()
        val explicitSeatId = params[PARAM_SCENE_SEAT]?.trim().orEmpty()
        if (explicitSeatId.isNotEmpty()) {
            seats.firstOrNull { it.id.equals(explicitSeatId, ignoreCase = true) }?.let { return it }
        }
        val wantedRow = params[PARAM_SCENE_ROW]?.trim().orEmpty().ifBlank { defaultRow }
        val wantedLevel = params[PARAM_SCENE_LEVEL]?.trim().orEmpty().ifBlank { defaultLevel }
        if (wantedRow.isNotEmpty() && wantedLevel.isNotEmpty()) {
            seats.firstOrNull {
                it.row.equals(wantedRow, ignoreCase = true) && it.level.equals(wantedLevel, ignoreCase = true)
            }?.let { return it }
        }
        if (wantedRow.isNotEmpty()) {
            seats.firstOrNull { it.row.equals(wantedRow, ignoreCase = true) }?.let { return it }
        }
        if (wantedLevel.isNotEmpty()) {
            seats.firstOrNull { it.level.equals(wantedLevel, ignoreCase = true) }?.let { return it }
        }
        return seats.first()
    }

    fun toCompatibilityManifest(): PluginManifest =
        PluginManifest(
            id = id,
            name = name,
            version = version,
            apiVersion = apiVersion,
            author = author,
            minAppVersion = minAppVersion,
            maxAppVersion = maxAppVersion,
            requiredHostCapabilities = requiredHostCapabilities,
        )
}

data class InstalledSceneRecord(
    val manifest: SceneManifest,
    val directoryPath: String,
    val modelPath: String,
    val packageSha256: String = "",
    val triangleCount: Int = 0,
    val primitiveCount: Int = 0,
    val estimatedVramBytes: Long = 0L,
    val warnings: List<String> = emptyList(),
    val installedAtMs: Long = 0L,
    val updatedAtMs: Long = 0L,
    val installSource: String = "local",
    val sourceUrl: String = "",
)

fun evaluateSceneCompatibility(
    manifest: SceneManifest,
    currentAppVersion: String = resolveCurrentHostAppVersion(),
    hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
): PluginCompatibilityResult =
    evaluatePluginCompatibility(
        manifest = manifest.toCompatibilityManifest(),
        currentAppVersion = currentAppVersion,
        hostCapabilities = hostCapabilities,
    )

fun parseHexRgb(hex: String?, fallback: Rgb = Rgb(1f, 1f, 1f)): Rgb {
    val clean = hex?.trim()?.removePrefix("#").orEmpty()
    val rgbHex =
        when (clean.length) {
            6 -> clean
            8 -> clean.substring(2) // AARRGGBB -> RRGGBB
            else -> return fallback
        }
    val value = rgbHex.toIntOrNull(16) ?: return fallback
    return Rgb(
        r = ((value ushr 16) and 0xFF) / 255f,
        g = ((value ushr 8) and 0xFF) / 255f,
        b = (value and 0xFF) / 255f,
    )
}

fun validateSceneManifest(
    manifest: SceneManifest,
    allowBuiltinId: Boolean = false,
): String? {
    val cleanId = normalizeSceneId(manifest.id)
    if (cleanId.isEmpty() || !SCENE_ID_PATTERN.matches(cleanId)) {
        return "影厅清单 id 无效（仅支持小写字母、数字及 ._ -，长度 2–64）"
    }
    if (cleanId in RESERVED_BACKDROP_SCENE_IDS) {
        return "影厅 id 不得覆盖系统保留基础场景：$cleanId"
    }
    if (!allowBuiltinId && cleanId.startsWith("builtin.")) {
        return "外部影厅包 id 不得使用 builtin. 保留命名空间：$cleanId"
    }
    if (!manifest.type.equals("scene", ignoreCase = true)) {
        return "影厅清单 type 必须为 \"scene\"（当前为 \"${manifest.type}\"）"
    }
    if (manifest.name.isBlank()) return "影厅清单缺少名称 (name)"
    if (parseStrictSemver(manifest.version) == null) {
        return "影厅清单版本号无效：${manifest.version}"
    }
    if (manifest.apiVersion != CURRENT_SCENE_API_VERSION) {
        return "不支持的影厅协议版本 apiVersion=${manifest.apiVersion}（当前仅支持 v$CURRENT_SCENE_API_VERSION）"
    }
    val modelRel = manifest.model.trim()
    if (modelRel.isEmpty()) return "影厅清单缺少 3D 模型路径 (model)"
    if (modelRel.startsWith("/") || modelRel.contains("..") || modelRel.contains('\\')) {
        return "影厅模型路径包含非法路径穿越字符：$modelRel"
    }
    val ext = modelRel.substringAfterLast('.', "").lowercase(Locale.US)
    if (ext !in setOf("glb", "usdz")) {
        return "影厅模型仅支持 .glb 或 .usdz 格式（当前为 .$ext）"
    }
    if (!manifest.screen.width.isFinite() || manifest.screen.width !in 2f..40f) {
        return "影厅银幕宽度 screen.width 超出安全范围 (2–40 m)"
    }
    if (!manifest.screen.aspect.isFinite() || manifest.screen.aspect !in 0.5f..4.0f) {
        return "影厅银幕宽高比 screen.aspect 超出安全范围 (0.5–4.0)"
    }
    if (manifest.seats.isEmpty()) {
        return "影厅清单至少需要声明 1 个座位 (seats)"
    }
    val badSeat =
        manifest.seats.firstOrNull { seat ->
            seat.id.isBlank() ||
                !seat.screenZ.isFinite() ||
                seat.screenZ >= -1.0f ||
                seat.screenZ < -45f ||
                !seat.floorY.isFinite() ||
                seat.floorY !in -15f..15f ||
                !seat.screenX.isFinite() ||
                seat.screenX !in -25f..25f
        }
    if (badSeat != null) {
        return "影厅座位配置无效：${badSeat.id.ifBlank { "(未命名)" }}"
    }
    if (manifest.lighting.pointLights.size > 12) {
        return "影厅点光源数量超过上限 (最多 12 个以保证 90 fps)"
    }
    return null
}

fun parseSceneManifestJson(raw: String): SceneManifest {
    val root = JsonParser.parseString(raw).asJsonObject
    val screenObj = root.optObj("screen")
    val screenWidth = screenObj?.optFloat("width", 14f) ?: 14f
    val screenAspect = screenObj?.optFloat("aspect", 2.39f) ?: 2.39f
    val clearance = screenObj?.optFloat("clearance", 0.6f) ?: 0.6f
    val frameH = if (screenAspect > 0.1f) screenWidth / screenAspect else screenWidth / (16f / 9f)
    val defaultCenterY = clearance + frameH * 0.5f
    val defaultCeilingY = frameH + 2f * clearance
    val screen =
        SceneScreenSpec(
            width = screenWidth,
            aspect = screenAspect,
            centerY = screenObj?.optFloat("centerY", defaultCenterY) ?: defaultCenterY,
            frontZ = screenObj?.optFloat("frontZ", -0.1f) ?: -0.1f,
            domeRadius = screenObj?.optFloat("domeRadius", 20f) ?: 20f,
            clearance = clearance,
            ceilingY = screenObj?.optFloat("ceilingY", defaultCeilingY) ?: defaultCeilingY,
        )

    val seats =
        root.optArr("seats").mapIndexedNotNull { idx, elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapIndexedNotNull null
            val row = obj.optStr("row").ifBlank { "seat_$idx" }
            val level = obj.optStr("level").ifBlank { "floor" }
            SceneSeatSpec(
                id = obj.optStr("id").ifBlank { "${row}_$level" },
                row = row,
                rowLabel =
                    obj.optStr("rowLabel").ifBlank {
                        when (row.lowercase(Locale.US)) {
                            "front" -> "前"
                            "middle" -> "中"
                            "back" -> "后"
                            else -> row
                        }
                    },
                level = level,
                levelLabel = obj.optStr("levelLabel").ifBlank { if (level == "balcony") "包厢" else "一楼" },
                screenZ = obj.optFloat("screenZ", -10f),
                floorY = obj.optFloat("floorY", 0f),
                screenX = obj.optFloat("screenX", 0f),
            )
        }

    val lightObj = root.optObj("lighting")
    val pointLights =
        lightObj?.optArr("pointLights").orEmpty().mapIndexedNotNull { idx, elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapIndexedNotNull null
            val posArr =
                obj.optArr("position").mapNotNull { p ->
                    runCatching { p.asFloat }.getOrNull()?.takeIf { it.isFinite() }
                }
            ScenePointLightSpec(
                id = obj.optStr("id").ifBlank { "light_$idx" },
                position = if (posArr.size >= 3) posArr.take(3) else listOf(0f, defaultCenterY, 1.5f),
                zone = obj.optStr("zone").ifBlank { "center" },
                intensity = obj.optFloat("intensity", 180f).coerceIn(0f, 50_000f),
                staticIntensity = obj.optFloat("staticIntensity", 65f).coerceIn(0f, 50_000f),
                attenuationRadius = obj.optFloat("attenuationRadius", 20f).coerceIn(0.5f, 80f),
                tintHex = obj.optStr("tintHex").ifBlank { "#FFFFFF" },
                staticTintHex = obj.optStr("staticTintHex").ifBlank { "#C8D6EA" },
            )
        }
    val emissiveBindings =
        lightObj?.optArr("emissiveBindings").orEmpty().mapNotNull { elem ->
            val obj = elem.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
            val nodeName = obj.optStr("nodeName")
            if (nodeName.isBlank()) return@mapNotNull null
            SceneEmissiveBindingSpec(
                nodeName = nodeName,
                zone = obj.optStr("zone").ifBlank { "center" },
                weight = obj.optFloat("weight", 0.16f).coerceIn(0f, 4f),
                staticWeight = obj.optFloat("staticWeight", 0.08f).coerceIn(0f, 4f),
                tintHex = obj.optStr("tintHex").ifBlank { "#FFFFFF" },
                staticTintHex = obj.optStr("staticTintHex").ifBlank { "#BACAE0" },
                materialSlot = obj.optInt("materialSlot", -1),
                staticOnly = obj.optBool("staticOnly", false),
            )
        }
    val lighting =
        SceneLightingSpec(
            supportsDynamic = lightObj?.optBool("supportsDynamic", true) ?: true,
            gain = (lightObj?.optFloat("gain", 1.0f) ?: 1.0f).coerceIn(0.1f, 4.0f),
            environmentIblScale = (lightObj?.optFloat("environmentIblScale", 0.04f) ?: 0.04f).coerceIn(0f, 1f),
            staticTintHex = lightObj?.optStr("staticTintHex")?.ifBlank { "#BACAE0" } ?: "#BACAE0",
            pointLights = pointLights,
            emissiveBindings = emissiveBindings,
        )

    return SceneManifest(
        id = root.optStr("id"),
        type = root.optStr("type").ifBlank { "scene" },
        name = root.optStr("name"),
        subtitle = root.optStr("subtitle").ifBlank { "3D 影厅" },
        version = root.optStr("version").ifBlank { "1.0.0" },
        apiVersion = root.optInt("apiVersion", CURRENT_SCENE_API_VERSION),
        minAppVersion = root.optStr("minAppVersion"),
        maxAppVersion = root.optStr("maxAppVersion"),
        requiredHostCapabilities = root.optStrList("requiredHostCapabilities"),
        author = root.optStr("author"),
        model = root.optStr("model"),
        backdrop = root.optStr("backdrop").ifBlank { "pure_black" },
        screen = screen,
        seats = seats,
        lighting = lighting,
        defaultRow = root.optStr("defaultRow").ifBlank { seats.firstOrNull()?.row.orEmpty() },
        defaultLevel = root.optStr("defaultLevel").ifBlank { seats.firstOrNull()?.level.orEmpty() },
        sortOrder = root.optInt("sortOrder", 100),
    )
}

internal fun JsonObject.optStr(key: String, default: String = ""): String {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asString.trim() }.getOrDefault(default)
}

internal fun JsonObject.optInt(key: String, default: Int = 0): Int {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asInt }.getOrDefault(default)
}

internal fun JsonObject.optFloat(key: String, default: Float = 0f): Float {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asFloat }.getOrDefault(default).takeIf { it.isFinite() } ?: default
}

internal fun JsonObject.optBool(key: String, default: Boolean = false): Boolean {
    val el = get(key) ?: return default
    if (el.isJsonNull) return default
    return runCatching { el.asBoolean }.getOrDefault(default)
}

internal fun JsonObject.optObj(key: String): JsonObject? =
    get(key)?.takeIf { it.isJsonObject }?.asJsonObject

internal fun JsonObject.optArr(key: String): List<JsonElement> =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.toList().orEmpty()

internal fun JsonObject.optStrList(key: String): List<String> =
    optArr(key).mapNotNull { el ->
        if (el.isJsonPrimitive) runCatching { el.asString.trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        else null
    }

package dev.njzy.purevideo.core.plugin

import dev.njzy.purevideo.BuildConfig
import java.util.Locale

const val HOST_CAP_QUICKJS = "quickjs"
const val HOST_CAP_SABR = "sabr"
const val HOST_CAP_STAGE_SCENE = "stage_scene"
const val HOST_CAP_NATIVE_LIGHT_SAMPLER = "native_light_sampler"
const val HOST_CAP_SCENE_LIGHT_FIELD = "scene_light_field"
const val HOST_CAP_DUAL_WINGS = "dual_wings"
const val HOST_CAP_SPATIAL_GESTURES = "spatial_gestures"
const val HOST_CAP_GLB_SCENE = "glb_scene"
const val HOST_CAP_SCENE_DIRECTOR = "scene_director"

/** Canonical set of host capabilities advertised by this PureVideo runtime build. */
val DEFAULT_HOST_CAPABILITIES: Set<String> =
    setOf(
        HOST_CAP_QUICKJS,
        HOST_CAP_SABR,
        HOST_CAP_STAGE_SCENE,
        HOST_CAP_NATIVE_LIGHT_SAMPLER,
        HOST_CAP_SCENE_LIGHT_FIELD,
        HOST_CAP_DUAL_WINGS,
        HOST_CAP_SPATIAL_GESTURES,
        HOST_CAP_GLB_SCENE,
        HOST_CAP_SCENE_DIRECTOR,
    )

/**
 * Normalizes PureVideo's `BuildConfig.VERSION_NAME` for plugin host-version comparison.
 * Strips PureVideo build-variant suffixes (`-debug`, `-preview`) so local debug and PR preview
 * builds of `1.0.58` satisfy `minAppVersion = "1.0.58"`, while preserving explicit SemVer
 * pre-release identifiers (e.g. `-alpha.1`, `-beta.2`, `-rc.1`).
 */
fun resolveCurrentHostAppVersion(raw: String = BuildConfig.VERSION_NAME): String {
    val trimmed = raw.trim().substringBefore('+')
    return when {
        trimmed.endsWith("-debug", ignoreCase = true) -> trimmed.dropLast("-debug".length)
        trimmed.endsWith("-preview", ignoreCase = true) -> trimmed.dropLast("-preview".length)
        else -> trimmed
    }
}

fun formatHostCapabilityLabel(capability: String): String =
    when (capability.trim().lowercase(Locale.US)) {
        HOST_CAP_QUICKJS -> "QuickJS 沙箱 ($HOST_CAP_QUICKJS)"
        HOST_CAP_SABR -> "SABR 流式传输 ($HOST_CAP_SABR)"
        HOST_CAP_STAGE_SCENE -> "空间影厅 Stage ($HOST_CAP_STAGE_SCENE)"
        HOST_CAP_NATIVE_LIGHT_SAMPLER -> "原生画面取色 ($HOST_CAP_NATIVE_LIGHT_SAMPLER)"
        HOST_CAP_SCENE_LIGHT_FIELD -> "物理线性光场 ($HOST_CAP_SCENE_LIGHT_FIELD)"
        HOST_CAP_DUAL_WINGS -> "空间双翼 ($HOST_CAP_DUAL_WINGS)"
        HOST_CAP_SPATIAL_GESTURES -> "银幕快捷手势 ($HOST_CAP_SPATIAL_GESTURES)"
        HOST_CAP_GLB_SCENE -> "3D GLB 影厅引擎 ($HOST_CAP_GLB_SCENE)"
        HOST_CAP_SCENE_DIRECTOR -> "影片导演轨 ($HOST_CAP_SCENE_DIRECTOR)"
        else -> capability.trim()
    }

/**
 * Strict SemVer 2.0.0 representation tolerating:
 * - Optional leading `v` / `V`
 * - Two-segment versions (`1.2` -> `1.2.0`) as well as standard `major.minor.patch`
 * - Optional dot-separated pre-release identifiers (`-alpha.1`, `-beta.10`, `-rc.2`)
 * - Optional ignored build metadata (`+20260102`)
 */
data class ParsedSemver(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preRelease: List<String> = emptyList(),
) : Comparable<ParsedSemver> {
    val normalizedCore: String
        get() = "$major.$minor.$patch"

    val normalizedString: String
        get() =
            if (preRelease.isEmpty()) normalizedCore
            else "$normalizedCore-${preRelease.joinToString(".")}"

    override fun compareTo(other: ParsedSemver): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preRelease.isEmpty() && other.preRelease.isEmpty()) return 0
        if (preRelease.isEmpty()) return 1 // Release > pre-release
        if (other.preRelease.isEmpty()) return -1

        val n = maxOf(preRelease.size, other.preRelease.size)
        for (i in 0 until n) {
            val a = preRelease.getOrNull(i) ?: return -1
            val b = other.preRelease.getOrNull(i) ?: return 1
            if (a == b) continue
            val aNum = a.toLongOrNull()
            val bNum = b.toLongOrNull()
            val cmp =
                when {
                    aNum != null && bNum != null -> aNum.compareTo(bNum)
                    aNum != null -> -1 // Numeric identifiers always have lower precedence than non-numeric
                    bNum != null -> 1
                    else -> a.compareTo(b)
                }
            if (cmp != 0) return cmp
        }
        return 0
    }
}

private val SEMVER_REGEX =
    Regex("""^[vV]?(\d+)\.(\d+)(?:\.(\d+))?(?:-([0-9A-Za-z.-]+))?(?:\+[0-9A-Za-z.-]+)?$""")
private val PRE_RELEASE_TOKEN_REGEX = Regex("""^[0-9A-Za-z-]+$""")

/** Parses [raw] strictly into [ParsedSemver], returning `null` if malformed. */
fun parseStrictSemver(raw: String): ParsedSemver? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
    val major = match.groupValues[1].toIntOrNull() ?: return null
    val minor = match.groupValues[2].toIntOrNull() ?: return null
    val patchStr = match.groupValues[3]
    val patch = if (patchStr.isEmpty()) 0 else patchStr.toIntOrNull() ?: return null
    val preRaw = match.groupValues[4]
    val preTokens =
        if (preRaw.isEmpty()) {
            emptyList()
        } else {
            val parts = preRaw.split('.')
            if (parts.any { it.isEmpty() || !PRE_RELEASE_TOKEN_REGEX.matches(it) }) return null
            parts
        }
    return ParsedSemver(major = major, minor = minor, patch = patch, preRelease = preTokens)
}

/**
 * Compares two SemVer strings (`>0` if `a > b`, `0` if equal, `<0` if `a < b`).
 * Uses strict SemVer 2.0.0 parsing when both inputs parse cleanly, and safely falls back to
 * numeric segment comparison for legacy non-standard strings.
 */
fun compareStrictSemver(a: String, b: String): Int {
    val pa = parseStrictSemver(a)
    val pb = parseStrictSemver(b)
    if (pa != null && pb != null) return pa.compareTo(pb)
    val fa = a.trim().removePrefix("v").removePrefix("V").substringBefore('+').substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val fb = b.trim().removePrefix("v").removePrefix("V").substringBefore('+').substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val n = maxOf(fa.size, fb.size)
    for (i in 0 until n) {
        val va = fa.getOrElse(i) { 0 }
        val vb = fb.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
    }
    return 0
}

enum class PluginCompatibilityStatus {
    COMPATIBLE,
    APP_VERSION_TOO_OLD,
    APP_VERSION_TOO_NEW,
    MISSING_CAPABILITIES,
    INVALID_CONSTRAINT,
}

data class PluginCompatibilityResult(
    val status: PluginCompatibilityStatus,
    val currentAppVersion: String,
    val requiredMinAppVersion: String = "",
    val requiredMaxAppVersion: String = "",
    val missingCapabilities: List<String> = emptyList(),
    val message: String = "",
) {
    val isCompatible: Boolean
        get() = status == PluginCompatibilityStatus.COMPATIBLE
}

/**
 * Pure compatibility evaluator gating plugin installation, catalog import, local import, and
 * hot updates against PureVideo's host version (`minAppVersion` / `maxAppVersion`) and host
 * capabilities (`requiredHostCapabilities`).
 */
fun evaluatePluginCompatibility(
    manifest: PluginManifest,
    currentAppVersion: String = resolveCurrentHostAppVersion(),
    hostCapabilities: Set<String> = DEFAULT_HOST_CAPABILITIES,
): PluginCompatibilityResult {
    val parsedCurrent =
        parseStrictSemver(currentAppVersion)
            ?: return PluginCompatibilityResult(
                status = PluginCompatibilityStatus.INVALID_CONSTRAINT,
                currentAppVersion = currentAppVersion,
                message = "宿主应用版本号格式异常：$currentAppVersion",
            )
    val minRaw = manifest.minAppVersion.trim()
    val maxRaw = manifest.maxAppVersion.trim()

    val parsedMin =
        if (minRaw.isNotEmpty()) {
            parseStrictSemver(minRaw)
                ?: return PluginCompatibilityResult(
                    status = PluginCompatibilityStatus.INVALID_CONSTRAINT,
                    currentAppVersion = parsedCurrent.normalizedString,
                    requiredMinAppVersion = minRaw,
                    message = "插件声明的最低版本要求格式无效：$minRaw",
                )
        } else null

    val parsedMax =
        if (maxRaw.isNotEmpty()) {
            parseStrictSemver(maxRaw)
                ?: return PluginCompatibilityResult(
                    status = PluginCompatibilityStatus.INVALID_CONSTRAINT,
                    currentAppVersion = parsedCurrent.normalizedString,
                    requiredMaxAppVersion = maxRaw,
                    message = "插件声明的最高版本要求格式无效：$maxRaw",
                )
        } else null

    if (parsedMin != null && parsedMax != null && parsedMin > parsedMax) {
        return PluginCompatibilityResult(
            status = PluginCompatibilityStatus.INVALID_CONSTRAINT,
            currentAppVersion = parsedCurrent.normalizedString,
            requiredMinAppVersion = parsedMin.normalizedString,
            requiredMaxAppVersion = parsedMax.normalizedString,
            message = "插件版本范围配置矛盾（minAppVersion v${parsedMin.normalizedString} > maxAppVersion v${parsedMax.normalizedString}）",
        )
    }

    if (parsedMin != null && parsedCurrent < parsedMin) {
        return PluginCompatibilityResult(
            status = PluginCompatibilityStatus.APP_VERSION_TOO_OLD,
            currentAppVersion = parsedCurrent.normalizedString,
            requiredMinAppVersion = parsedMin.normalizedString,
            requiredMaxAppVersion = parsedMax?.normalizedString.orEmpty(),
            message = "需要 PureVideo v${parsedMin.normalizedString} 及以上版本，请先更新应用",
        )
    }

    if (parsedMax != null && parsedCurrent > parsedMax) {
        return PluginCompatibilityResult(
            status = PluginCompatibilityStatus.APP_VERSION_TOO_NEW,
            currentAppVersion = parsedCurrent.normalizedString,
            requiredMinAppVersion = parsedMin?.normalizedString.orEmpty(),
            requiredMaxAppVersion = parsedMax.normalizedString,
            message = "该插件仅兼容 PureVideo v${parsedMax.normalizedString} 及以下版本（当前为 v${parsedCurrent.normalizedString}），请等待插件更新",
        )
    }

    val normalizedHostCaps = hostCapabilities.map { it.trim().lowercase(Locale.US) }.toSet()
    val missing =
        manifest.requiredHostCapabilities
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }
            .filter { it.lowercase(Locale.US) !in normalizedHostCaps }
    if (missing.isNotEmpty()) {
        val labels = missing.joinToString("、") { formatHostCapabilityLabel(it) }
        return PluginCompatibilityResult(
            status = PluginCompatibilityStatus.MISSING_CAPABILITIES,
            currentAppVersion = parsedCurrent.normalizedString,
            requiredMinAppVersion = parsedMin?.normalizedString.orEmpty(),
            requiredMaxAppVersion = parsedMax?.normalizedString.orEmpty(),
            missingCapabilities = missing,
            message = "当前应用缺少插件所需宿主能力：$labels，请先更新应用",
        )
    }

    return PluginCompatibilityResult(
        status = PluginCompatibilityStatus.COMPATIBLE,
        currentAppVersion = parsedCurrent.normalizedString,
        requiredMinAppVersion = parsedMin?.normalizedString.orEmpty(),
        requiredMaxAppVersion = parsedMax?.normalizedString.orEmpty(),
        message = "兼容当前版本",
    )
}

package dev.njzy.purevideo.core.scene.external

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

private const val GLB_MAGIC = 0x46546C67 // "glTF" little-endian
private const val GLB_VERSION_2 = 2
private const val GLB_HEADER_BYTES = 12
private const val GLB_CHUNK_HEADER_BYTES = 8
private const val GLB_CHUNK_JSON = 0x4E4F534A // "JSON"
private const val GLB_CHUNK_BIN = 0x004E4942 // "BIN\0"

const val GLB_DEFAULT_MAX_TRIANGLES = 200_000
const val GLB_DEFAULT_WARN_TRIANGLES = 150_000
const val GLB_DEFAULT_MAX_VRAM_BYTES = 256L * 1024L * 1024L
const val GLB_DEFAULT_WARN_VRAM_BYTES = 160L * 1024L * 1024L
const val GLB_DEFAULT_MAX_PRIMITIVES = 512
const val GLB_DEFAULT_WARN_PRIMITIVES = 200

data class GlbBudgetPolicy(
    val maxTriangles: Int = GLB_DEFAULT_MAX_TRIANGLES,
    val warnTriangles: Int = GLB_DEFAULT_WARN_TRIANGLES,
    val maxVramBytes: Long = GLB_DEFAULT_MAX_VRAM_BYTES,
    val warnVramBytes: Long = GLB_DEFAULT_WARN_VRAM_BYTES,
    val maxPrimitives: Int = GLB_DEFAULT_MAX_PRIMITIVES,
    val warnPrimitives: Int = GLB_DEFAULT_WARN_PRIMITIVES,
)

data class GlbInspectionReport(
    val fileSizeBytes: Long = 0L,
    val gltfVersion: Int = 0,
    val triangleCount: Int = 0,
    val uniqueMeshTriangles: Int = 0,
    val primitiveCount: Int = 0,
    val meshCount: Int = 0,
    val materialCount: Int = 0,
    val textureCount: Int = 0,
    val imageCount: Int = 0,
    val estimatedVramBytes: Long = 0L,
    val nodeNames: Set<String> = emptySet(),
    val missingBindingNodes: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val errors: List<String> = emptyList(),
) {
    val passed: Boolean
        get() = errors.isEmpty()

    fun formatVramSummary(): String {
        val mib = estimatedVramBytes / (1024.0 * 1024.0)
        return if (mib >= 1.0) String.format(Locale.US, "%.1f MiB", mib)
        else String.format(Locale.US, "%.0f KiB", estimatedVramBytes / 1024.0)
    }
}

/**
 * Pure-Kotlin zero-dependency glTF 2.0 binary (`.glb`) static analyzer & 90 fps GPU budget gate:
 * - Validates binary header (`glTF` magic, v2, declared length) & JSON/BIN chunks safely.
 * - Computes exact rendered triangle count (accounting for mesh reuse across nodes & primitive modes)
 *   and draw-call primitive count.
 * - Estimates decoded GPU VRAM across embedded PNG/JPEG/WebP/KTX2 textures (with mipmap pyramid
 *   factor) plus vertex/index BIN buffers.
 * - Extracts all scene node names and verifies every manifest `emissiveBindings[].nodeName` exists.
 */
object GlbInspector {
    fun inspectFile(
        file: File,
        requiredNodeNames: Collection<String> = emptyList(),
        policy: GlbBudgetPolicy = GlbBudgetPolicy(),
    ): GlbInspectionReport {
        if (!file.isFile) {
            return GlbInspectionReport(errors = listOf("模型文件不存在：${file.name}"))
        }
        val bytes = runCatching { file.readBytes() }.getOrElse { err ->
            return GlbInspectionReport(errors = listOf("读取 .glb 文件失败：${err.message}"))
        }
        return inspectBytes(bytes, requiredNodeNames = requiredNodeNames, policy = policy, baseDir = file.parentFile)
    }

    fun inspectBytes(
        bytes: ByteArray,
        requiredNodeNames: Collection<String> = emptyList(),
        policy: GlbBudgetPolicy = GlbBudgetPolicy(),
        baseDir: File? = null,
    ): GlbInspectionReport {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (bytes.size < GLB_HEADER_BYTES + GLB_CHUNK_HEADER_BYTES) {
            return GlbInspectionReport(
                fileSizeBytes = bytes.size.toLong(),
                errors = listOf("无效的 GLB 文件：文件头长度不足 (${bytes.size} bytes)"),
            )
        }
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val magic = bb.getInt(0)
        val version = bb.getInt(4)
        val declaredLength = bb.getInt(8).toLong() and 0xFFFFFFFFL

        if (magic != GLB_MAGIC) {
            return GlbInspectionReport(
                fileSizeBytes = bytes.size.toLong(),
                errors = listOf("无效的 GLB 文件魔数（预期 glTF 0x46546C67）"),
            )
        }
        if (version != GLB_VERSION_2) {
            return GlbInspectionReport(
                fileSizeBytes = bytes.size.toLong(),
                gltfVersion = version,
                errors = listOf("不支持的 glTF 二进制版本：$version（仅支持 glTF 2.0）"),
            )
        }
        if (declaredLength < GLB_HEADER_BYTES || declaredLength > bytes.size.toLong()) {
            return GlbInspectionReport(
                fileSizeBytes = bytes.size.toLong(),
                gltfVersion = version,
                errors = listOf("GLB 文件被截断：头部声明 $declaredLength 字节，实际仅 ${bytes.size} 字节"),
            )
        }

        // Walk chunks
        var offset = GLB_HEADER_BYTES
        var jsonBytes: ByteArray? = null
        var binOffset = -1
        var binLength = 0
        while (offset + GLB_CHUNK_HEADER_BYTES <= declaredLength.toInt()) {
            val chunkLen = bb.getInt(offset)
            val chunkType = bb.getInt(offset + 4)
            val dataStart = offset + GLB_CHUNK_HEADER_BYTES
            if (chunkLen < 0 || dataStart.toLong() + chunkLen.toLong() > declaredLength) {
                return GlbInspectionReport(
                    fileSizeBytes = bytes.size.toLong(),
                    gltfVersion = version,
                    errors = listOf("GLB chunk 长度越界（offset=$offset, len=$chunkLen）"),
                )
            }
            when (chunkType) {
                GLB_CHUNK_JSON -> {
                    if (jsonBytes == null) {
                        jsonBytes = bytes.copyOfRange(dataStart, dataStart + chunkLen)
                    }
                }
                GLB_CHUNK_BIN -> {
                    if (binOffset < 0) {
                        binOffset = dataStart
                        binLength = chunkLen
                    }
                }
            }
            offset = dataStart + chunkLen
        }

        if (jsonBytes == null) {
            return GlbInspectionReport(
                fileSizeBytes = bytes.size.toLong(),
                gltfVersion = version,
                errors = listOf("GLB 缺少必填的 JSON chunk"),
            )
        }

        val jsonRoot =
            runCatching {
                JsonParser.parseString(String(jsonBytes, Charsets.UTF_8).trimEnd('\u0000', ' ')).asJsonObject
            }.getOrElse { err ->
                return GlbInspectionReport(
                    fileSizeBytes = bytes.size.toLong(),
                    gltfVersion = version,
                    errors = listOf("GLB JSON chunk 解析失败：${err.message}"),
                )
            }

        val accessors = jsonRoot.getAsJsonArray("accessors") ?: JsonArray()
        val meshes = jsonRoot.getAsJsonArray("meshes") ?: JsonArray()
        val nodes = jsonRoot.getAsJsonArray("nodes") ?: JsonArray()
        val materials = jsonRoot.getAsJsonArray("materials") ?: JsonArray()
        val textures = jsonRoot.getAsJsonArray("textures") ?: JsonArray()
        val images = jsonRoot.getAsJsonArray("images") ?: JsonArray()
        val bufferViews = jsonRoot.getAsJsonArray("bufferViews") ?: JsonArray()
        val buffers = jsonRoot.getAsJsonArray("buffers") ?: JsonArray()

        // Security check: reject external URI traversal / remote URLs inside glTF buffers/images
        for (arr in listOf(buffers, images)) {
            for (el in arr) {
                val uri = el.takeIf { it.isJsonObject }?.asJsonObject?.optStr("uri").orEmpty()
                if (uri.isNotEmpty() && !uri.startsWith("data:", ignoreCase = true)) {
                    if (uri.contains("..") || uri.startsWith("/") || uri.contains("://") || uri.contains('\\')) {
                        errors += "GLB 包含非法外部资源路径：$uri"
                    }
                }
            }
        }

        // Compute per-mesh triangle and primitive stats
        val meshTriangles = IntArray(meshes.size())
        val meshPrimitives = IntArray(meshes.size())
        var uniqueMeshTrianglesLong = 0L
        for (mIdx in 0 until meshes.size()) {
            val meshObj = meshes[mIdx]?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val prims = meshObj.getAsJsonArray("primitives") ?: continue
            var mTris = 0L
            for (pEl in prims) {
                val prim = pEl.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                meshPrimitives[mIdx]++
                val mode = prim.optInt("mode", 4) // 4 = TRIANGLES
                val count =
                    if (prim.has("indices") && !prim.get("indices").isJsonNull) {
                        accessorCount(accessors, prim.optInt("indices", -1))
                    } else {
                        val attrs = prim.optObj("attributes")
                        val posAccessor = attrs?.optInt("POSITION", -1) ?: -1
                        accessorCount(accessors, posAccessor)
                    }
                val tris =
                    when (mode) {
                        4 -> count / 3L // TRIANGLES
                        5, 6 -> max(0L, count - 2L) // TRIANGLE_STRIP / TRIANGLE_FAN
                        else -> 0L
                    }
                mTris += tris
            }
            meshTriangles[mIdx] = mTris.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            uniqueMeshTrianglesLong += mTris
        }

        // Walk nodes to collect node names & instantiated triangle/primitive counts
        val nodeNames = LinkedHashSet<String>()
        var instantiatedTriangles = 0L
        var instantiatedPrimitives = 0L
        var anyNodeReferencesMesh = false
        for (nIdx in 0 until nodes.size()) {
            val nodeObj = nodes[nIdx]?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val name = nodeObj.optStr("name")
            if (name.isNotEmpty()) nodeNames += name
            if (nodeObj.has("mesh") && !nodeObj.get("mesh").isJsonNull) {
                val meshIdx = nodeObj.optInt("mesh", -1)
                if (meshIdx in meshTriangles.indices) {
                    anyNodeReferencesMesh = true
                    instantiatedTriangles += meshTriangles[meshIdx]
                    instantiatedPrimitives += meshPrimitives[meshIdx]
                }
            }
        }
        val totalTrianglesLong = if (anyNodeReferencesMesh) instantiatedTriangles else uniqueMeshTrianglesLong
        val totalPrimitivesLong =
            if (anyNodeReferencesMesh) instantiatedPrimitives
            else meshPrimitives.sumOf { it.toLong() }

        // Estimate GPU VRAM: decoded textures (with mipmap pyramid ~1.333x) + vertex/index buffer bytes
        var textureVramBytes = 0L
        for (iIdx in 0 until images.size()) {
            val imgObj = images[iIdx]?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val imgData = extractImageSlice(imgObj, bufferViews, bytes, binOffset, binLength, baseDir)
            textureVramBytes += estimateImageVramBytes(imgData, imgObj.optStr("mimeType"))
        }
        val geometryBufferVram = binLength.toLong().coerceAtLeast(0L)
        val estimatedVramBytes = textureVramBytes + geometryBufferVram

        val triCount = totalTrianglesLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val uniqueTris = uniqueMeshTrianglesLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        val primCount = totalPrimitivesLong.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

        // Enforce 90 fps GPU budgets
        if (triCount > policy.maxTriangles) {
            errors += "模型总三角面数 ($triCount) 超过 90 fps 安全上限 (${policy.maxTriangles})"
        } else if (triCount > policy.warnTriangles) {
            warnings += "模型总三角面数较高 ($triCount > ${policy.warnTriangles})，复杂场景可能影响帧率"
        }

        if (estimatedVramBytes > policy.maxVramBytes) {
            val actualMib = estimatedVramBytes / (1024.0 * 1024.0)
            val limitMib = policy.maxVramBytes / (1024.0 * 1024.0)
            errors += String.format(Locale.US, "模型估算显存占用 (%.1f MiB) 超过上限 (%.0f MiB)", actualMib, limitMib)
        } else if (estimatedVramBytes > policy.warnVramBytes) {
            val actualMib = estimatedVramBytes / (1024.0 * 1024.0)
            warnings += String.format(Locale.US, "模型估算显存占用偏高 (%.1f MiB)，建议使用 KTX2/ASTC 纹理", actualMib)
        }

        if (primCount > policy.maxPrimitives) {
            errors += "模型 Draw Call / Primitive 数 ($primCount) 超过上限 (${policy.maxPrimitives})"
        } else if (primCount > policy.warnPrimitives) {
            warnings += "模型 Draw Call 偏多 ($primCount > ${policy.warnPrimitives})，建议合并静态材质网格"
        }

        // Verify declared emissive binding node names exist in .glb
        val missingNodes =
            requiredNodeNames
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .filter { it !in nodeNames }
        if (missingNodes.isNotEmpty()) {
            errors += "清单 emissiveBindings 引用了 .glb 中不存在的节点：${missingNodes.joinToString(", ")}"
        }

        return GlbInspectionReport(
            fileSizeBytes = bytes.size.toLong(),
            gltfVersion = version,
            triangleCount = triCount,
            uniqueMeshTriangles = uniqueTris,
            primitiveCount = primCount,
            meshCount = meshes.size(),
            materialCount = materials.size(),
            textureCount = textures.size(),
            imageCount = images.size(),
            estimatedVramBytes = estimatedVramBytes,
            nodeNames = nodeNames,
            missingBindingNodes = missingNodes,
            warnings = warnings,
            errors = errors,
        )
    }

    private fun accessorCount(accessors: JsonArray, index: Int): Long {
        if (index !in 0 until accessors.size()) return 0L
        val obj = accessors[index]?.takeIf { it.isJsonObject }?.asJsonObject ?: return 0L
        return obj.optInt("count", 0).coerceAtLeast(0).toLong()
    }

    private fun extractImageSlice(
        imgObj: JsonObject,
        bufferViews: JsonArray,
        glbBytes: ByteArray,
        binOffset: Int,
        binLength: Int,
        baseDir: File?,
    ): ByteArray? {
        if (imgObj.has("bufferView") && !imgObj.get("bufferView").isJsonNull && binOffset >= 0) {
            val bvIdx = imgObj.optInt("bufferView", -1)
            if (bvIdx in 0 until bufferViews.size()) {
                val bv = bufferViews[bvIdx]?.takeIf { it.isJsonObject }?.asJsonObject ?: return null
                val byteOffset = bv.optInt("byteOffset", 0).coerceAtLeast(0)
                val byteLength = bv.optInt("byteLength", 0).coerceAtLeast(0)
                if (byteOffset.toLong() + byteLength.toLong() <= binLength.toLong()) {
                    val start = binOffset + byteOffset
                    return glbBytes.copyOfRange(start, start + byteLength)
                }
            }
        }
        val uri = imgObj.optStr("uri")
        if (uri.startsWith("data:", ignoreCase = true)) {
            val comma = uri.indexOf(',')
            if (comma > 0 && uri.substring(0, comma).contains(";base64", ignoreCase = true)) {
                return runCatching { Base64.getDecoder().decode(uri.substring(comma + 1)) }.getOrNull()
            }
        } else if (uri.isNotEmpty() && baseDir != null && !uri.contains("..") && !uri.startsWith("/") && !uri.contains("://")) {
            val f = File(baseDir, uri)
            if (f.isFile) return runCatching { f.readBytes() }.getOrNull()
        }
        return null
    }

    internal fun estimateImageVramBytes(data: ByteArray?, mimeType: String = ""): Long {
        if (data == null || data.isEmpty()) return 0L
        // 1. PNG signature: 89 50 4E 47 0D 0A 1A 0A, IHDR width/height at offsets 16..23 (big-endian)
        if (
            data.size >= 24 &&
                (data[0].toInt() and 0xFF) == 0x89 &&
                data[1] == 'P'.code.toByte() &&
                data[2] == 'N'.code.toByte() &&
                data[3] == 'G'.code.toByte()
        ) {
            val w = readBigEndianInt(data, 16)
            val h = readBigEndianInt(data, 20)
            if (w in 1..16384 && h in 1..16384) {
                return (w.toLong() * h.toLong() * 4.0 * 1.3333).roundToLong()
            }
        }
        // 2. KTX2 signature: AB 4B 54 58 20 32 30 BB 0D 0A 1A 0A, pixelWidth@20, pixelHeight@24 (LE)
        if (
            data.size >= 28 &&
                (data[0].toInt() and 0xFF) == 0xAB &&
                data[1] == 'K'.code.toByte() &&
                data[2] == 'T'.code.toByte() &&
                data[3] == 'X'.code.toByte()
        ) {
            val w = readLittleEndianInt(data, 20)
            val h = readLittleEndianInt(data, 24).coerceAtLeast(1)
            if (w in 1..16384 && h in 1..16384) {
                // Hardware-compressed ASTC/ETC2/BC7 averages ~1 byte/pixel + mipmaps
                return (w.toLong() * h.toLong() * 1.0 * 1.3333).roundToLong()
            }
        }
        // 3. JPEG signature: FF D8
        if (data.size >= 16 && (data[0].toInt() and 0xFF) == 0xFF && (data[1].toInt() and 0xFF) == 0xD8) {
            val dims = parseJpegDimensions(data)
            if (dims != null) {
                return (dims.first.toLong() * dims.second.toLong() * 4.0 * 1.3333).roundToLong()
            }
        }
        // 4. WebP RIFF....WEBP
        if (
            data.size >= 30 &&
                data[0] == 'R'.code.toByte() &&
                data[1] == 'I'.code.toByte() &&
                data[2] == 'F'.code.toByte() &&
                data[3] == 'F'.code.toByte() &&
                data[8] == 'W'.code.toByte() &&
                data[9] == 'E'.code.toByte() &&
                data[10] == 'B'.code.toByte() &&
                data[11] == 'P'.code.toByte()
        ) {
            val dims = parseWebpDimensions(data)
            if (dims != null) {
                return (dims.first.toLong() * dims.second.toLong() * 4.0 * 1.3333).roundToLong()
            }
        }
        // Conservative fallback for unknown format
        val factor = if (mimeType.contains("ktx", ignoreCase = true)) 1.5 else 4.0
        return (data.size * factor).roundToLong()
    }

    private fun parseJpegDimensions(data: ByteArray): Pair<Int, Int>? {
        var i = 2
        while (i + 9 < data.size) {
            if ((data[i].toInt() and 0xFF) != 0xFF) {
                i++
                continue
            }
            while (i < data.size && (data[i].toInt() and 0xFF) == 0xFF) i++
            if (i >= data.size) break
            val marker = data[i++].toInt() and 0xFF
            if (marker == 0xD9 || marker == 0xDA) break
            if (i + 2 > data.size) break
            val segLen = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            if (segLen < 2 || i + segLen > data.size) break
            val isSof =
                marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
            if (isSof && segLen >= 7) {
                val h = ((data[i + 3].toInt() and 0xFF) shl 8) or (data[i + 4].toInt() and 0xFF)
                val w = ((data[i + 5].toInt() and 0xFF) shl 8) or (data[i + 6].toInt() and 0xFF)
                if (w in 1..16384 && h in 1..16384) return w to h
            }
            i += segLen
        }
        return null
    }

    private fun parseWebpDimensions(data: ByteArray): Pair<Int, Int>? {
        if (data.size < 30) return null
        val chunk = String(data, 12, 4, Charsets.US_ASCII)
        return when (chunk) {
            "VP8X" -> {
                val w = 1 + ((data[24].toInt() and 0xFF) or ((data[25].toInt() and 0xFF) shl 8) or ((data[26].toInt() and 0xFF) shl 16))
                val h = 1 + ((data[27].toInt() and 0xFF) or ((data[28].toInt() and 0xFF) shl 8) or ((data[29].toInt() and 0xFF) shl 16))
                if (w in 1..16384 && h in 1..16384) w to h else null
            }
            "VP8 " -> {
                if (data.size >= 30) {
                    val w = ((data[26].toInt() and 0xFF) or ((data[27].toInt() and 0xFF) shl 8)) and 0x3FFF
                    val h = ((data[28].toInt() and 0xFF) or ((data[29].toInt() and 0xFF) shl 8)) and 0x3FFF
                    if (w in 1..16384 && h in 1..16384) w to h else null
                } else null
            }
            "VP8L" -> {
                if (data.size >= 25) {
                    val bits = readLittleEndianInt(data, 21)
                    val w = (bits and 0x3FFF) + 1
                    val h = ((bits ushr 14) and 0x3FFF) + 1
                    if (w in 1..16384 && h in 1..16384) w to h else null
                } else null
            }
            else -> null
        }
    }

    private fun readBigEndianInt(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 24) or
            ((data[offset + 1].toInt() and 0xFF) shl 16) or
            ((data[offset + 2].toInt() and 0xFF) shl 8) or
            (data[offset + 3].toInt() and 0xFF)

    private fun readLittleEndianInt(data: ByteArray, offset: Int): Int =
        (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
}

package dev.njzy.purevideo.player

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import dev.njzy.purevideo.core.model.VideoColorHint

/** User-selectable HDR / Dolby Vision color tone-mapping mode. */
enum class ColorMappingMode(val prefValue: Int, val label: String) {
    AUTO(0, "硬件映射"),
    FILMIC(1, "BT.2390"),
    PASSTHROUGH(2, "原生直通");

    companion object {
        fun fromPref(value: Int): ColorMappingMode =
            entries.firstOrNull { it.prefValue == value } ?: PASSTHROUGH
    }
}

/**
 * Whether MediaCodec should be configured with Android API 31+ hardware SDR tone-mapping
 * (`KEY_COLOR_TRANSFER_REQUEST = COLOR_TRANSFER_SDR_VIDEO`).
 *
 * - AUTO: Enabled so Qualcomm XR2+ Gen 2 (B3110) decodes Dolby Vision (P5 IPTPQc2 & P8.1 RPU),
 *   HDR Vivid (CUVA), HDR10+, HDR10, and HLG with native hardware dynamic tone-mapping.
 *   If a codec/emulator ignores the request, our calibrated GPU BT.2390 shader seamlessly takes over.
 * - FILMIC: Disabled for non-DV streams so the user can directly select our GPU BT.2390 shader.
 * - PASSTHROUGH: Disabled for untouched native HDR output.
 */
fun shouldRequestCodecSdrToneMap(
    mode: ColorMappingMode,
    isNativeSurface: Boolean,
    isMvc3d: Boolean,
): Boolean = mode == ColorMappingMode.AUTO && !isNativeSurface && !isMvc3d

/**
 * Whether `ScreenRenderers.getMediaFormat` should request Android API 31+ hardware SDR
 * tone-mapping (`KEY_COLOR_TRANSFER_REQUEST = COLOR_TRANSFER_SDR_VIDEO`) for a given video format.
 *
 * - In `PASSTHROUGH` mode (`isPassthroughMode == true`), ALWAYS returns `false` so Dolby Vision
 *   Profile 5 / Profile 8.1 / HDR10 / HLG streams are never silently forced down to BT.709 SDR.
 * - In non-passthrough modes (`AUTO` / `FILMIC`), honors `requestCodecSdrToneMap` for HDR/DV
 *   inputs and retains hardware SDR decoding fallback for non-backward-compatible DV Profile 5.
 */
fun shouldRequestCodecSdrForVideoFormat(
    requestCodecSdrToneMap: Boolean,
    isPassthroughMode: Boolean,
    isInputHdrOrDv: Boolean,
    inputHintIsHdr: Boolean,
    isDv: Boolean,
    isDvProfile5: Boolean,
): Boolean {
    if (isPassthroughMode) return false
    return (requestCodecSdrToneMap && (isInputHdrOrDv || inputHintIsHdr)) ||
        (isDv && requestCodecSdrToneMap) ||
        isDvProfile5
}

/** Transfer function identifier passed to the Eyes.kt GLSL tone-mapping shader. */
object ShaderTransfer {
    const val SDR = 0
    const val PQ = 1
    const val HLG = 2
    /**
     * Shadow-anchored cinema exposure calibration for Qualcomm c2.qti.* hardware HDR->SDR output.
     * Empirical B3110 measurement shows Qualcomm's COLOR_TRANSFER_SDR_VIDEO LUT compresses 203-nit
     * diffuse white down to RGB(165,165,165) (38% linear) and 120-nit skin to half sRGB brightness;
     * this MaxRGB soft-shoulder curve restores natural cinema brightness while keeping blacks & hues intact.
     */
    const val HW_SDR_LIFT = 3
    /**
     * Dolby Vision DM v4.0 BT.2020 Power-2.16 -> BT.709 sRGB gamut conversion for 8-bit ambient
     * glow / black-bar scan FBOs and non-scRGB fallback surfaces.
     */
    const val DV_BT2020_SDR = 4
}

/**
 * Whether a Dolby Vision stream hardware-decoded to SDR (e.g. B3110 `c2.dolby.decoder.hevc` DM v4.0)
 * should negotiate an `RGBA16F` surface when entering `Eyes.kt` for spatial effects, avoiding
 * 10->8 bit quantization loss.
 */
fun shouldUseDolbyVisionFp16(hdrInfo: HdrColorInfo): Boolean =
    hdrInfo.isDolbyVision && hdrInfo.codecToneMappedToSdr

/**
 * Whether Dolby Vision hardware DM v4.0 output (`c2.dolby.decoder.hevc`) is emitting wide-gamut
 * BT.2020 Power-2.16 pixels (`decodedOutputBt2020 == true`, as on B3110 in PASSTHROUGH / FILMIC
 * modes per `/vendor/etc/dolby_vision.cfg`: `TPrimaries = BT.2020`, `TEOTF = POWER`, `Tgamma = 2.16`,
 * `Tmax = 156`).
 *
 * When true, `Eyes.kt` negotiates `RGBA16F + EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT (0x3350)` and
 * converts BT.2020 Power-2.16 -> extended linear scRGB so wide-gamut colors match zero-copy P010
 * instead of collapsing to desaturated grey on an `EGL_NONE` (sRGB/BT.709) surface.
 */
fun shouldUseDolbyVisionScrgbLinear(hdrInfo: HdrColorInfo): Boolean =
    shouldUseDolbyVisionFp16(hdrInfo) && hdrInfo.decodedOutputBt2020

/** Pixel buffer size for an Eyes.kt `SurfaceRenderTexture`. */
data class VideoSurfaceSize(
    val width: Int,
    val height: Int,
)

/**
 * Resolves the explicit `SurfaceRenderTexture(width, height, 3)` allocation size for `Eyes.kt`
 * when GPU spatial effects (ambient glow, edge feathering, auto-crop) or GPU tone-mapping are
 * active.
 *
 * PICO Spatial SDK `6.3.4`'s no-arg `SurfaceRenderTexture()` hardcodes a `1920×1080` buffer,
 * which silently downscales 4K playback to 1080p whenever `Eyes.kt` is inserted.
 *
 * - For `<= 1920×1080` (landscape or portrait) or invalid dimensions (`< 16`), returns `null` so
 *   callers continue using default `SurfaceRenderTexture()` with zero extra overhead.
 * - Above 1080p, preserves the original aspect ratio and caps at `4096` (long side) × `2160`
 *   (short side) so 4K (`3840×2160`, `4096×2160`, `3840×1600`, portrait `2160×3840`) keeps native
 *   clarity while 8K is proportionally capped to avoid oversized FP16 FBO allocations.
 * - Both dimensions are aligned to even numbers and coerced to at least `16`.
 */
fun resolveEyesSurfaceSize(videoW: Int, videoH: Int): VideoSurfaceSize? {
    if (videoW < 16 || videoH < 16) return null
    val longSide = maxOf(videoW, videoH)
    val shortSide = minOf(videoW, videoH)
    if (longSide <= 1920 && shortSide <= 1080) return null
    val scale = maxOf(1f, longSide / 4096f, shortSide / 2160f)
    val width = (kotlin.math.round(videoW / scale).toInt() and 1.inv()).coerceAtLeast(16)
    val height = (kotlin.math.round(videoH / scale).toInt() and 1.inv()).coerceAtLeast(16)
    return VideoSurfaceSize(width = width, height = height)
}

/** Pure-JVM pixel rectangle matching Android `android.graphics.Rect(left, top, right, bottom)`. */
data class VideoPixelRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

/**
 * Computes the pixel crop rectangle for `VideoComponent.trimMarginRect(Rect)` on 2D MONO video,
 * returning null when no crop is active (caller passes `Rect(0, 0, 0, 0)` to clear) or when video
 * dimensions are unknown / 3D packed stereo (which requires per-eye UV crop in Eyes.kt).
 */
fun computeVideoTrimMarginRect(
    videoW: Int,
    videoH: Int,
    cropLeftFrac: Float,
    cropTopFrac: Float,
    cropRightFrac: Float,
    cropBottomFrac: Float,
    stereoMode: String = "2D",
): VideoPixelRect? {
    if (stereoMode != "2D" || videoW < 32 || videoH < 32) return null
    val cL = cropLeftFrac.coerceIn(0f, 0.25f)
    val cT = cropTopFrac.coerceIn(0f, 0.25f)
    val cR = cropRightFrac.coerceIn(0f, 0.25f)
    val cB = cropBottomFrac.coerceIn(0f, 0.25f)
    if (cL <= 0.002f && cT <= 0.002f && cR <= 0.002f && cB <= 0.002f) return null
    val left = kotlin.math.round(videoW * cL).toInt().coerceIn(0, videoW / 3)
    val top = kotlin.math.round(videoH * cT).toInt().coerceIn(0, videoH / 3)
    val right = (videoW - kotlin.math.round(videoW * cR).toInt()).coerceIn(left + 16, videoW)
    val bottom = (videoH - kotlin.math.round(videoH * cB).toInt()).coerceIn(top + 16, videoH)
    if (left == 0 && top == 0 && right == videoW && bottom == videoH) return null
    return VideoPixelRect(left = left, top = top, right = right, bottom = bottom)
}

/**
 * Whether Pure Black Cinema can keep the main video 100% zero-copy `P010` (`BlendingMode.OPAQUE`)
 * and achieve lossless edge feathering via a lightweight front `#000000` dithered vignette overlay.
 *
 * Active when: Pure Black Cinema + HDR Passthrough + feathering enabled + no other GPU-dependent
 * effect (no ambient glow, no 3D eye-swap, no auto-crop scan, and no Eyes-dependent manual crop).
 */
fun shouldUsePureBlackZeroCopyVignette(
    pureBlack: Boolean,
    mode: ColorMappingMode,
    hdrInfo: HdrColorInfo,
    featherLevel: Int,
    isMvc3d: Boolean,
    isNativeSurface: Boolean,
    glowActive: Boolean,
    needsEyesSwap: Boolean,
    wants2dAutoCropScan: Boolean,
    needsEyesManualCrop: Boolean = false,
): Boolean =
    pureBlack &&
        mode == ColorMappingMode.PASSTHROUGH &&
        hdrInfo.isHdr &&
        featherLevel > 0 &&
        !isMvc3d &&
        !isNativeSurface &&
        !glowActive &&
        !needsEyesSwap &&
        !wants2dAutoCropScan &&
        !needsEyesManualCrop

/**
 * Whether Screen.kt bypasses Eyes.kt completely so MediaCodec writes untouched 10-bit P010 +
 * HAL_DATASPACE_BT2020_PQ / HLG / Dolby Vision buffers directly into PICO's SurfaceRenderTexture.
 *
 * When NO GPU spatial effect requiring Eyes.kt is active (`hasActiveSpatialEffects == false`),
 * HDR passthrough always stays 100% zero-copy for lowest power and zero quality loss.
 */
fun shouldBypassEyesForHdrPassthrough(
    mode: ColorMappingMode,
    hdrInfo: HdrColorInfo,
    isMvc3d: Boolean,
    isNativeSurface: Boolean,
    needsEyesSwap: Boolean,
    hasActiveSpatialEffects: Boolean = false,
): Boolean =
    mode == ColorMappingMode.PASSTHROUGH &&
        hdrInfo.isHdr &&
        !isMvc3d &&
        !isNativeSurface &&
        !needsEyesSwap &&
        !hasActiveSpatialEffects

/** Cinema-grade dynamic range badge category for bottom bar & detail metadata. */
enum class HdrBadgeKind(val label: String) {
    NONE(""),
    DOLBY_VISION("Vision"),
    HDR_VIVID("HDR Vivid"),
    HDR10_PLUS("HDR10+"),
    HDR10("HDR10"),
    HLG("HLG"),
}

/** Parsed real-time video dynamic range and colorimetry metadata from Media3 Format. */
data class HdrColorInfo(
    val sampleMimeType: String = "",
    val codecs: String = "",
    val colorSpace: Int = Format.NO_VALUE,
    val colorTransfer: Int = Format.NO_VALUE,
    val colorRange: Int = Format.NO_VALUE,
    val dvProfile: Int? = null,
    val dvLevel: Int? = null,
    val isDolbyVision: Boolean = false,
    val effectiveTransfer: Int = ShaderTransfer.SDR,
    val effectiveBt2020: Boolean = false,
    val isFullRange: Boolean = false,
    val isHdr: Boolean = false,
    val codecToneMappedToSdr: Boolean = false,
    val decodedOutputBt2020: Boolean = false,
    val hdrBadgeKind: HdrBadgeKind = HdrBadgeKind.NONE,
    val displayLabel: String = "未确认",
) {
    val shortBadge: String?
        get() =
            when (hdrBadgeKind) {
                HdrBadgeKind.DOLBY_VISION -> if (dvProfile != null) "DV P$dvProfile" else "DV"
                HdrBadgeKind.HDR_VIVID -> "HDR Vivid"
                HdrBadgeKind.HDR10_PLUS -> "HDR10+"
                HdrBadgeKind.HDR10 -> "HDR10"
                HdrBadgeKind.HLG -> "HLG"
                HdrBadgeKind.NONE -> null
            }

    companion object {
        val Unknown = HdrColorInfo()
    }
}

private val DV_CODEC_REGEX =
    Regex("""(?i)\b(?:dvhe|dvh1|dvav|dva1|dav1)\.(\d{2})(?:\.(\d{2}))?""")

/**
 * Analyzes Media3 Format video metadata into a truthful, human-readable HdrColorInfo.
 *
 * Handles real-world MKV Dolby Vision Profile 8.1 (`video/dolby-vision`, `dvhe.08.*`) streams
 * where the Matroska container omits explicit Colour elements and carries PQ/BT.2020 inside
 * the HEVC VUI / DOVI configuration record.
 */
fun analyzeVideoColor(
    sampleMimeType: String?,
    codecs: String?,
    colorSpace: Int,
    colorTransfer: Int,
    colorRange: Int,
    hdrFormatTag: String = "",
): HdrColorInfo {
    val mime = sampleMimeType.orEmpty().trim()
    val codecStr = codecs.orEmpty().trim()
    val formatTag = hdrFormatTag.trim()

    val dvMatch = DV_CODEC_REGEX.find(codecStr)
    val dvProfile = dvMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
    val dvLevel = dvMatch?.groupValues?.getOrNull(2)?.toIntOrNull()
    val isDolbyVision =
        mime.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) ||
            dvMatch != null ||
            formatTag.equals("DV", ignoreCase = true) ||
            formatTag.equals("Dolby Vision", ignoreCase = true)

    val effectiveTransfer =
        when (colorTransfer) {
            C.COLOR_TRANSFER_ST2084 -> ShaderTransfer.PQ
            C.COLOR_TRANSFER_HLG -> ShaderTransfer.HLG
            C.COLOR_TRANSFER_SDR ->
                // Some DV P8.1 MKV demuxers leave SDR/unset unless DOVI record is consulted
                if (isDolbyVision && dvProfile != 4) ShaderTransfer.PQ else ShaderTransfer.SDR
            else -> if (isDolbyVision) ShaderTransfer.PQ else ShaderTransfer.SDR
        }

    val effectiveBt2020 =
        when (colorSpace) {
            C.COLOR_SPACE_BT2020 -> true
            C.COLOR_SPACE_BT709,
            C.COLOR_SPACE_BT601 -> false
            else -> effectiveTransfer != ShaderTransfer.SDR || isDolbyVision
        }

    val isFullRange = colorRange == C.COLOR_RANGE_FULL
    val isHdr = isDolbyVision || effectiveTransfer != ShaderTransfer.SDR

    val badgeKind =
        when {
            isDolbyVision -> HdrBadgeKind.DOLBY_VISION
            isHdr && (formatTag.equals("HDR Vivid", ignoreCase = true) || formatTag.equals("HDRVivid", ignoreCase = true)) ->
                HdrBadgeKind.HDR_VIVID
            isHdr && (formatTag.equals("HDR10+", ignoreCase = true) || formatTag.equals("HDR10Plus", ignoreCase = true)) ->
                HdrBadgeKind.HDR10_PLUS
            effectiveTransfer == ShaderTransfer.HLG -> HdrBadgeKind.HLG
            effectiveTransfer == ShaderTransfer.PQ -> HdrBadgeKind.HDR10
            else -> HdrBadgeKind.NONE
        }

    val gamutLabel =
        when {
            effectiveBt2020 -> "BT.2020"
            colorSpace == C.COLOR_SPACE_BT601 -> "BT.601"
            else -> "BT.709"
        }

    val transferLabel =
        when (effectiveTransfer) {
            ShaderTransfer.PQ -> "PQ"
            ShaderTransfer.HLG -> "HLG"
            else -> ""
        }

    val displayLabel =
        when {
            mime.isBlank() && codecStr.isBlank() && colorTransfer == Format.NO_VALUE -> "未确认"
            badgeKind == HdrBadgeKind.DOLBY_VISION -> {
                val pTag = if (dvProfile != null) "杜比视界 P$dvProfile" else "杜比视界"
                if (transferLabel.isNotEmpty()) "$pTag · $gamutLabel $transferLabel"
                else "$pTag · $gamutLabel"
            }
            badgeKind == HdrBadgeKind.HDR_VIVID -> "HDR Vivid · $gamutLabel $transferLabel".trim()
            badgeKind == HdrBadgeKind.HDR10_PLUS -> "HDR10+ · $gamutLabel $transferLabel".trim()
            effectiveTransfer == ShaderTransfer.PQ -> "HDR10 · $gamutLabel PQ"
            effectiveTransfer == ShaderTransfer.HLG -> "HLG · $gamutLabel"
            else -> "SDR · $gamutLabel"
        }

    return HdrColorInfo(
        sampleMimeType = mime,
        codecs = codecStr,
        colorSpace = colorSpace,
        colorTransfer = colorTransfer,
        colorRange = colorRange,
        dvProfile = dvProfile,
        dvLevel = dvLevel,
        isDolbyVision = isDolbyVision,
        effectiveTransfer = effectiveTransfer,
        effectiveBt2020 = effectiveBt2020,
        isFullRange = isFullRange,
        isHdr = isHdr,
        hdrBadgeKind = badgeKind,
        displayLabel = displayLabel,
    )
}

/**
 * Merges container Format metadata, decoded MediaCodec SPS VUI colorimetry (from
 * `MediaCodecVideoRenderer.onOutputFormatChanged`), and optional source-level metadata hints
 * (e.g. Emby ffprobe MediaStreams) into a unified HdrColorInfo.
 *
 * Ensures HDR10 / HLG / Dolby Vision streams whose Matroska container omits EBML Colour elements
 * are reliably identified on Frame 0 (via hint) and universally across Emby/WebDAV/Local/Bili
 * (via decoded SPS VUI).
 */
fun mergeHdrColorInfo(
    sampleMimeType: String?,
    codecs: String?,
    formatColorSpace: Int,
    formatColorTransfer: Int,
    formatColorRange: Int,
    decodedColorSpace: Int = Format.NO_VALUE,
    decodedColorTransfer: Int = Format.NO_VALUE,
    decodedColorRange: Int = Format.NO_VALUE,
    hint: VideoColorHint? = null,
    codecToneMappedToSdr: Boolean = false,
): HdrColorInfo {
    val isHintDv =
        hint != null &&
            (hint.sampleMimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) ||
                DV_CODEC_REGEX.containsMatchIn(hint.codecs))
    val resolvedMime =
        when {
            sampleMimeType.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) ->
                sampleMimeType.orEmpty()
            isHintDv -> hint!!.sampleMimeType
            !sampleMimeType.isNullOrBlank() -> sampleMimeType
            else -> hint?.sampleMimeType.orEmpty()
        }
    val resolvedCodecs =
        when {
            !codecs.isNullOrBlank() && DV_CODEC_REGEX.containsMatchIn(codecs) -> codecs
            isHintDv && hint!!.codecs.isNotBlank() -> hint.codecs
            !codecs.isNullOrBlank() -> codecs
            else -> hint?.codecs.orEmpty()
        }

    fun isHdrTransfer(t: Int): Boolean =
        t == C.COLOR_TRANSFER_ST2084 || t == C.COLOR_TRANSFER_HLG

    val hintTransfer = hint?.colorTransfer ?: Format.NO_VALUE
    val resolvedTransfer =
        when {
            isHdrTransfer(decodedColorTransfer) -> decodedColorTransfer
            isHdrTransfer(formatColorTransfer) -> formatColorTransfer
            isHdrTransfer(hintTransfer) -> hintTransfer
            decodedColorTransfer != Format.NO_VALUE -> decodedColorTransfer
            formatColorTransfer != Format.NO_VALUE -> formatColorTransfer
            hintTransfer != Format.NO_VALUE -> hintTransfer
            else -> Format.NO_VALUE
        }

    val hintSpace = hint?.colorSpace ?: Format.NO_VALUE
    val resolvedSpace =
        when {
            decodedColorSpace == C.COLOR_SPACE_BT2020 -> C.COLOR_SPACE_BT2020
            formatColorSpace == C.COLOR_SPACE_BT2020 -> C.COLOR_SPACE_BT2020
            hintSpace == C.COLOR_SPACE_BT2020 && isHdrTransfer(resolvedTransfer) ->
                C.COLOR_SPACE_BT2020
            decodedColorSpace != Format.NO_VALUE -> decodedColorSpace
            formatColorSpace != Format.NO_VALUE -> formatColorSpace
            hintSpace != Format.NO_VALUE -> hintSpace
            else -> Format.NO_VALUE
        }

    val hintRange = hint?.colorRange ?: Format.NO_VALUE
    val resolvedRange =
        when {
            decodedColorRange != Format.NO_VALUE -> decodedColorRange
            formatColorRange != Format.NO_VALUE -> formatColorRange
            hintRange != Format.NO_VALUE -> hintRange
            else -> Format.NO_VALUE
        }

    val base =
        analyzeVideoColor(
            sampleMimeType = resolvedMime,
            codecs = resolvedCodecs,
            colorSpace = resolvedSpace,
            colorTransfer = resolvedTransfer,
            colorRange = resolvedRange,
            hdrFormatTag = hint?.hdrFormatTag.orEmpty(),
        )
    // If MediaCodec already tone-mapped HDR/DV to SDR in hardware, record both that truth AND
    // whether MediaCodec's actual decoded output color space is BT.2020 (e.g. B3110 DV DM v4.0 in
    // PASSTHROUGH/FILMIC) vs BT.709 (AUTO), so Eyes.kt applies exact BT.2020->scRGB conversion!
    val effectiveCodecSdr =
        base.isHdr && (codecToneMappedToSdr || decodedColorTransfer == C.COLOR_TRANSFER_SDR)
    val effectiveDecodedBt2020 = decodedColorSpace == C.COLOR_SPACE_BT2020
    return if (effectiveCodecSdr || effectiveDecodedBt2020) {
        base.copy(
            codecToneMappedToSdr = effectiveCodecSdr,
            decodedOutputBt2020 = effectiveDecodedBt2020,
        )
    } else {
        base
    }
}

/** Concrete GPU color-mapping decision consumed by Screen.kt, Eyes.kt, and Diagnostics UI. */
data class ToneMapDecision(
    val useGpuToneMap: Boolean,
    val shaderTransfer: Int,
    val shaderBt2020: Boolean,
    val shaderFullRange: Boolean,
    val needsEyesForColor: Boolean,
    val pipelineLabel: String,
)

/**
 * Resolves the active color-mapping pipeline.
 *
 * Empirical verification on PICO Spatial OS VideoComponent confirms that unmapped ST.2084 PQ
 * frames render washed-out grey on SDR spatial surfaces both directly and through Eyes.kt.
 * Therefore:
 * - AUTO routes HDR10 / DV P8 / HLG through Eyes.kt GPU Filmic Tone-Mapping (and leaves SDR untouched).
 * - FILMIC forces GPU Filmic Tone-Mapping for HDR or untagged streams (without corrupting explicit SDR).
 * - PASSTHROUGH bypasses GPU tone-mapping completely so native HDR passthrough can be experienced on B3110.
 */
fun resolveToneMapPipeline(
    hdrInfo: HdrColorInfo,
    mode: ColorMappingMode,
    isNativeSurface: Boolean,
    isMvc3d: Boolean,
): ToneMapDecision {
    if (isMvc3d) {
        return ToneMapDecision(
            useGpuToneMap = false,
            shaderTransfer = ShaderTransfer.SDR,
            shaderBt2020 = false,
            shaderFullRange = false,
            needsEyesForColor = false,
            pipelineLabel = "SDR · 3D MVC 直出",
        )
    }
    if (isNativeSurface) {
        return ToneMapDecision(
            useGpuToneMap = false,
            shaderTransfer = ShaderTransfer.SDR,
            shaderBt2020 = false,
            shaderFullRange = false,
            needsEyesForColor = false,
            pipelineLabel = if (hdrInfo.isHdr) "原生 HDR 直通 (SurfaceView)" else "原生直出 (SurfaceView)",
        )
    }
    return when (mode) {
        ColorMappingMode.PASSTHROUGH ->
            ToneMapDecision(
                useGpuToneMap = false,
                shaderTransfer = ShaderTransfer.SDR,
                shaderBt2020 = false,
                shaderFullRange = false,
                needsEyesForColor = false,
                pipelineLabel = if (hdrInfo.isHdr) "原生 10-bit HDR 直通" else "SDR 直通",
            )
        ColorMappingMode.AUTO ->
            when {
                hdrInfo.isHdr && hdrInfo.codecToneMappedToSdr && hdrInfo.isDolbyVision ->
                    ToneMapDecision(
                        useGpuToneMap = false,
                        shaderTransfer = ShaderTransfer.SDR,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = false,
                        pipelineLabel = "杜比视界硬件映射 (DM v4.0)",
                    )
                hdrInfo.isHdr && hdrInfo.codecToneMappedToSdr ->
                    ToneMapDecision(
                        useGpuToneMap = true,
                        shaderTransfer = ShaderTransfer.HW_SDR_LIFT,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = true,
                        pipelineLabel = "高通硬件映射 + 影院亮度校准",
                    )
                hdrInfo.isHdr ->
                    ToneMapDecision(
                        useGpuToneMap = true,
                        shaderTransfer = hdrInfo.effectiveTransfer,
                        shaderBt2020 = hdrInfo.effectiveBt2020,
                        shaderFullRange = hdrInfo.isFullRange,
                        needsEyesForColor = true,
                        pipelineLabel = "BT.2390 着色器 (硬件回落)",
                    )
                else ->
                    ToneMapDecision(
                        useGpuToneMap = false,
                        shaderTransfer = ShaderTransfer.SDR,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = false,
                        pipelineLabel = "SDR 直通",
                    )
            }
        ColorMappingMode.FILMIC ->
            when {
                hdrInfo.isHdr && hdrInfo.codecToneMappedToSdr && hdrInfo.isDolbyVision ->
                    ToneMapDecision(
                        useGpuToneMap = false,
                        shaderTransfer = ShaderTransfer.SDR,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = false,
                        pipelineLabel = "杜比视界硬件映射 (DM v4.0)",
                    )
                hdrInfo.isHdr && hdrInfo.codecToneMappedToSdr ->
                    ToneMapDecision(
                        useGpuToneMap = true,
                        shaderTransfer = ShaderTransfer.HW_SDR_LIFT,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = true,
                        pipelineLabel = "高通硬件映射 + 影院亮度校准",
                    )
                hdrInfo.isHdr ->
                    ToneMapDecision(
                        useGpuToneMap = true,
                        shaderTransfer = hdrInfo.effectiveTransfer,
                        shaderBt2020 = hdrInfo.effectiveBt2020,
                        shaderFullRange = hdrInfo.isFullRange,
                        needsEyesForColor = true,
                        pipelineLabel = "BT.2390 着色器映射",
                    )
                hdrInfo.colorTransfer == Format.NO_VALUE && hdrInfo.sampleMimeType.isNotEmpty() ->
                    ToneMapDecision(
                        useGpuToneMap = true,
                        shaderTransfer = ShaderTransfer.PQ,
                        shaderBt2020 = true,
                        shaderFullRange = hdrInfo.isFullRange,
                        needsEyesForColor = true,
                        pipelineLabel = "BT.2390 着色器 (强制 PQ)",
                    )
                else ->
                    ToneMapDecision(
                        useGpuToneMap = false,
                        shaderTransfer = ShaderTransfer.SDR,
                        shaderBt2020 = false,
                        shaderFullRange = false,
                        needsEyesForColor = false,
                        pipelineLabel = "SDR · 无需映射",
                    )
            }
    }
}

/** Pure-JVM descriptor of a MediaCodec candidate for Dolby Vision Profile 8 ordering & unit testing. */
data class DecoderCandidate(
    val name: String,
    val mimeType: String,
    val hardwareAccelerated: Boolean,
    val softwareOnly: Boolean,
    val supportsMain10: Boolean = true,
)

/**
 * Orders Dolby Vision Profile 8 decoder candidates:
 * 1. Hardware native `video/dolby-vision` decoders (e.g. Snapdragon XR2+ Gen 2 on B3110)
 * 2. Other native `video/dolby-vision` decoders
 * 3. Hardware 10-bit `video/hevc` decoders (seamless HDR10 base-layer fallback)
 * 4. Remaining hardware `video/hevc` decoders
 * 5. Software 10-bit / general `video/hevc` decoders (guaranteed never black-screen)
 * Deduplicates by decoder name while preserving priority order.
 */
fun orderDolbyVisionDecoders(
    dvDecoders: List<DecoderCandidate>,
    hevcDecoders: List<DecoderCandidate>,
): List<DecoderCandidate> {
    val ordered = mutableListOf<DecoderCandidate>()
    val seen = HashSet<String>()
    fun addAll(items: List<DecoderCandidate>) {
        for (c in items) {
            if (seen.add(c.name)) ordered.add(c)
        }
    }
    addAll(dvDecoders.filter { it.hardwareAccelerated && !it.softwareOnly })
    addAll(dvDecoders.filter { !(it.hardwareAccelerated && !it.softwareOnly) })
    addAll(hevcDecoders.filter { it.hardwareAccelerated && !it.softwareOnly && it.supportsMain10 })
    addAll(hevcDecoders.filter { it.hardwareAccelerated && !it.softwareOnly && !it.supportsMain10 })
    addAll(hevcDecoders.filter { !(it.hardwareAccelerated && !it.softwareOnly) && it.supportsMain10 })
    addAll(hevcDecoders.filter { !(it.hardwareAccelerated && !it.softwareOnly) && !it.supportsMain10 })
    return ordered
}

/** Spatial audio tier used by ScreenRenderers.java & MvcPipeline.kt for 2.0 / 5.1 / 7.1 spatialization. */
enum class SpatialAudioTier {
    OBJECT,
    AMBIENT,
    CHANNEL,
    PLAIN_PCM,
}

data class AudioSpatialPlan(
    val channels: Int,
    val channelLayoutTag: String,
    val preferredTiers: List<SpatialAudioTier>,
) {
    fun describeTier(
        tier: SpatialAudioTier,
        fellBack: Boolean,
        spatializerActive: Boolean = tier == SpatialAudioTier.OBJECT || tier == SpatialAudioTier.AMBIENT,
    ): String {
        val base =
            when (tier) {
                SpatialAudioTier.OBJECT ->
                    if (spatializerActive) "跟随银幕 (OBJECT · $channelLayoutTag · 已激活)"
                    else "跟随银幕 (OBJECT · $channelLayoutTag)"
                SpatialAudioTier.AMBIENT ->
                    if (spatializerActive) "环绕声场 (AMBIENT · $channelLayoutTag · 已激活)"
                    else "环绕声场 (AMBIENT · $channelLayoutTag)"
                SpatialAudioTier.CHANNEL -> "声道直出 (CHANNEL · $channelLayoutTag)"
                SpatialAudioTier.PLAIN_PCM -> "标准输出 (PCM · $channelLayoutTag)"
            }
        return if (fellBack) "$base · 安全回退" else base
    }
}

fun channelLayoutLabel(channels: Int): String =
    when (channels) {
        1 -> "1.0"
        2 -> "2.0"
        6 -> "5.1"
        8 -> "7.1"
        else -> if (channels > 0) "${channels}ch" else "未知"
    }

/**
 * Plans the ordered spatial audio attempt chain for a given PCM channel count and user preference.
 *
 * PICO Spatial SDK 6.3 SpatialAudioMode semantics:
 * - OBJECT: Full 3D positional audio + distance attenuation + head-tracked HRTF anchored to screen Entity.
 * - AMBIENT: Head-tracked HRTF surround soundfield (cinema default for 2.0 stereo & 5.1/7.1 tracks;
 *   rich, stable loudness without OBJECT distance/angle drop-off, matching PICO OS 6 system cinema).
 * - CHANNEL: No spatial processing applied (flat speakers, used only when spatial audio is disabled or as fallback).
 *
 * Preferences (preserving backwards compatibility with saved pref 2 == 关闭):
 * - 0 ("自动"): AMBIENT -> OBJECT -> CHANNEL -> PLAIN_PCM (consistent cinema surround across 2.0/5.1/7.1).
 * - 1 ("跟随银幕"): OBJECT -> AMBIENT -> CHANNEL -> PLAIN_PCM.
 * - 3 ("环绕声场"): AMBIENT -> OBJECT -> CHANNEL -> PLAIN_PCM.
 * - 2 ("关闭"): CHANNEL -> PLAIN_PCM.
 */
fun planSpatialAudio(
    channelCount: Int,
    hasScreenEntity: Boolean,
    userSpatialPref: Int,
): AudioSpatialPlan {
    val layout = channelLayoutLabel(channelCount)
    val tiers =
        when {
            userSpatialPref == 2 ->
                listOf(SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM)
            userSpatialPref == 1 ->
                listOf(
                    SpatialAudioTier.OBJECT,
                    SpatialAudioTier.AMBIENT,
                    SpatialAudioTier.CHANNEL,
                    SpatialAudioTier.PLAIN_PCM,
                )
            else ->
                // Default AUTO (0) and explicit AMBIENT (3) both prefer AMBIENT cinema surround
                // so 2.0 stereo and 5.1/7.1 tracks stay full and never fluctuate in loudness.
                listOf(
                    SpatialAudioTier.AMBIENT,
                    SpatialAudioTier.OBJECT,
                    SpatialAudioTier.CHANNEL,
                    SpatialAudioTier.PLAIN_PCM,
                )
        }
    return AudioSpatialPlan(channels = channelCount, channelLayoutTag = layout, preferredTiers = tiers)
}

/**
 * Resolves the canonical video dimensions for UI badges and diagnostic source info.
 *
 * Always prioritizes the container/track source resolution (`sourceW × sourceH`) over the
 * hardware decoder output resolution (`decodedW × decodedH`), because hardware decoders such as
 * B3110's `c2.dolby.decoder.hevc` may output downscaled frames (e.g. `2560×1440` for a `3840×2160`
 * 4K Dolby Vision source). Falls back to `decodedW × decodedH` only when container dimensions are
 * unavailable (`<= 0`).
 */
fun resolveCanonicalVideoDimensions(
    sourceW: Int,
    sourceH: Int,
    decodedW: Int,
    decodedH: Int,
): Pair<Int, Int> =
    when {
        sourceW > 0 && sourceH > 0 -> sourceW to sourceH
        decodedW > 0 && decodedH > 0 -> decodedW to decodedH
        else -> 0 to 0
    }

/**
 * Formats a cinema-standard resolution micro-badge (`8K`, `4K`, `2K`, `1080P`, `720P`, `${h}P`)
 * compatible with both 16:9 and cropped widescreen 2.39:1 / 2.40:1 cinema encodings
 * (e.g. `3840×1600` -> `4K`, `2560×1440` -> `2K`, `1920×800` / `1888×800` -> `1080P`,
 * `1280×536` -> `720P`).
 */
fun formatVideoResolutionBadge(width: Int, height: Int): String? {
    if (width <= 0 && height <= 0) return null
    return when {
        width >= 7600 || height >= 4300 -> "8K"
        width >= 3400 || height >= 2000 -> "4K"
        width >= 2400 || height >= 1350 -> "2K"
        width >= 1800 || height >= 1000 -> "1080P"
        width >= 1200 || height >= 680 -> "720P"
        height > 0 -> "${height}P"
        else -> null
    }
}

/**
 * Formats the diagnostic "片源信息" summary using the single canonical resolution source of truth.
 *
 * When a hardware decoder outputs dimensions significantly different from the canonical source
 * resolution (beyond minor macroblock alignment padding, and not a 90°/270° rotated swap), appends
 * `（解码输出 W×H）` so the bottom resolution badge and right diagnostics stay 100% aligned on the
 * real source specification while transparently exposing decoder scaling.
 */
fun formatVideoSourceInfo(
    sourceW: Int,
    sourceH: Int,
    decodedW: Int,
    decodedH: Int,
    colorLabel: String,
): String {
    val (canonW, canonH) = resolveCanonicalVideoDimensions(sourceW, sourceH, decodedW, decodedH)
    val cleanColor = colorLabel.trim()
    if (canonW <= 0 || canonH <= 0) {
        return cleanColor.ifEmpty { "未确认" }
    }
    val hasDecoded = decodedW > 0 && decodedH > 0
    val isMinorPadding =
        kotlin.math.abs(decodedW - canonW) <= 16 && kotlin.math.abs(decodedH - canonH) <= 16
    val isRotatedSame =
        kotlin.math.abs(decodedW - canonH) <= 16 && kotlin.math.abs(decodedH - canonW) <= 16
    val dimText =
        if (hasDecoded && !isMinorPadding && !isRotatedSame) {
            "$canonW × $canonH（解码输出 ${decodedW}×${decodedH}）"
        } else {
            "$canonW × $canonH"
        }
    return if (cleanColor.isEmpty() || cleanColor == "未确认") {
        dimText
    } else if (dimText.endsWith('）')) {
        "$dimText· $cleanColor"
    } else {
        "$dimText · $cleanColor"
    }
}

/**
 * Pure-JVM single-source-of-truth tracker for canonical source resolution and decoder output size.
 *
 * Keeps bottom control bar badges and right-hand diagnostics strictly synchronized across normal
 * playback, hardware decoder downscaling (e.g. 4K DV -> 2560×1440), 3D MVC, Bilibili quality
 * switches, and episode switches / player rebuilds with zero stale residue.
 */
class VideoResolutionTracker(
    initialSourceW: Int = 0,
    initialSourceH: Int = 0,
) {
    var sourceW: Int = if (initialSourceW > 0 && initialSourceH > 0) initialSourceW else 0
        private set
    var sourceH: Int = if (initialSourceW > 0 && initialSourceH > 0) initialSourceH else 0
        private set
    var decodedW: Int = 0
        private set
    var decodedH: Int = 0
        private set

    fun reset(seedSourceW: Int = 0, seedSourceH: Int = 0) {
        if (seedSourceW > 0 && seedSourceH > 0) {
            sourceW = seedSourceW
            sourceH = seedSourceH
        } else {
            sourceW = 0
            sourceH = 0
        }
        decodedW = 0
        decodedH = 0
    }

    fun updateSourceDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            sourceW = width
            sourceH = height
        }
    }

    fun updateDecodedDimensions(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            decodedW = width
            decodedH = height
        }
    }

    fun canonicalDimensions(): Pair<Int, Int> =
        resolveCanonicalVideoDimensions(sourceW, sourceH, decodedW, decodedH)

    fun resolutionBadge(biliShortLabel: String? = null): String? {
        val bili = biliShortLabel?.trim().orEmpty()
        if (bili.isNotEmpty()) return bili
        val (canonW, canonH) = canonicalDimensions()
        return formatVideoResolutionBadge(canonW, canonH)
    }

    fun sourceInfo(colorLabel: String): String =
        formatVideoSourceInfo(sourceW, sourceH, decodedW, decodedH, colorLabel)
}

/**
 * Classifies an Android MediaCodec decoder name into hardware ("硬解") vs software ("软解")
 * as a pure-JVM fallback when [android.media.MediaCodecList] metadata isn't available.
 */
fun classifyMediaCodecAccelerator(decoderName: String): String {
    val lower = decoderName.trim().lowercase()
    if (lower.isEmpty() || lower == "未确认") return ""
    return when {
        lower.startsWith("c2.android.") ||
            lower.startsWith("omx.google.") ||
            "dav1d" in lower ||
            "libgav1" in lower ||
            "ffmpeg" in lower ||
            ".sw." in lower ||
            lower.endsWith(".sw") -> "软解"
        lower.startsWith("c2.qti.") ||
            lower.startsWith("c2.dolby.") ||
            lower.startsWith("omx.qcom.") ||
            lower.startsWith("c2.mtk.") ||
            lower.startsWith("c2.exynos.") ||
            lower.startsWith("c2.nvidia.") -> "硬解"
        else -> ""
    }
}

/** Formats the right-wing diagnostic video decoder row (e.g. `c2.qti.vp9.decoder · 硬解`). */
fun formatVideoDecoderDiagnostic(
    decoderName: String,
    isHardwareAccelerated: Boolean? = null,
): String {
    val clean = decoderName.trim()
    if (clean.isEmpty() || clean == "未确认") return "未确认"
    val tag =
        when (isHardwareAccelerated) {
            true -> "硬解"
            false -> "软解"
            null -> classifyMediaCodecAccelerator(clean)
        }
    return if (tag.isNotEmpty() && tag !in clean) "$clean · $tag" else clean
}

/** Formats the right-wing diagnostic video format row (`codecs / itag / declared fps`). */
fun formatVideoFormatDiagnostic(
    codecs: String?,
    mimeType: String?,
    itag: Int = 0,
    fps: Float = 0f,
): String {
    val codecPart =
        codecs?.trim()?.takeIf { it.isNotEmpty() }
            ?: mimeType?.trim()?.substringAfter('/')?.uppercase()?.takeIf { it.isNotEmpty() }
            ?: ""
    val itagPart = if (itag > 0) "itag $itag" else ""
    val fpsPart =
        when {
            !fps.isFinite() || fps <= 0f -> "帧率未知"
            kotlin.math.abs(fps - kotlin.math.round(fps)) < 0.05f -> "${kotlin.math.round(fps).toInt()} fps"
            else -> "%.2f fps".format(java.util.Locale.US, fps)
        }
    val parts = listOf(codecPart, itagPart, fpsPart).filter { it.isNotEmpty() }
    return if (parts.isEmpty() || (parts.size == 1 && parts[0] == "帧率未知")) "未确认"
    else parts.joinToString(" · ")
}

/** Formats a single bitrate value (`>= 1 Mbps` as `20.4 Mbps`, otherwise `128 kbps`). */
fun formatBitrateBps(bps: Long): String =
    when {
        bps >= 1_000_000L -> "%.1f Mbps".format(java.util.Locale.US, bps / 1_000_000.0)
        bps >= 1_000L -> "${bps / 1_000L} kbps"
        else -> ""
    }

/** Formats the right-wing diagnostic bitrate row (`20.4 Mbps · 音频 128 kbps`, `20.4 Mbps`, or `未确认`). */
fun formatVideoBitrateDiagnostic(
    videoBitrateBps: Long,
    audioBitrateBps: Long = 0L,
): String {
    val v = formatBitrateBps(videoBitrateBps)
    val a = formatBitrateBps(audioBitrateBps)
    return when {
        v.isNotEmpty() && a.isNotEmpty() -> "$v · 音频 $a"
        v.isNotEmpty() -> v
        a.isNotEmpty() -> "音频 $a"
        else -> "未确认"
    }
}

/** Formats the right-wing diagnostic render pipeline label clearly distinguishing direct Surface vs Eyes GPU. */
fun formatRenderPipelineDiagnostic(
    isNativeSurface: Boolean,
    stereoModeLabel: String,
    eyesSurfaceFormatLabel: String?,
    pureBlackZeroCopyFeather: Boolean,
): String {
    if (isNativeSurface) return "直通 SurfaceView · $stereoModeLabel"
    return if (eyesSurfaceFormatLabel != null) {
        "Eyes GPU · $stereoModeLabel · $eyesSurfaceFormatLabel"
    } else if (pureBlackZeroCopyFeather) {
        "直通 Surface · $stereoModeLabel · 零拷贝 P010（纯黑无损羽化）"
    } else {
        "直通 Surface · $stereoModeLabel · 零拷贝 P010"
    }
}

package dev.njzy.purevideo.player

import android.graphics.SurfaceTexture
import android.opengl.EGL14.*
import android.opengl.EGLExt
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES20.*
import android.os.*
import android.util.Log
import android.view.Surface
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.EdgePalette
import dev.njzy.purevideo.ui.Rgb
import dev.njzy.purevideo.ui.extractAmbientFieldFromRgba
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/** Negotiated EGL window surface pixel format & HDR transfer mode for Eyes.kt. */
enum class EyesSurfaceFormat(val label: String) {
    SDR_RGBA8("RGBA8 SDR"),
    HDR_RGBA16F("RGBA16F 线性 HDR"),
    DV_RGBA16F("RGBA16F 杜比视界保真"),
    HDR_RGB10A2("RGB10_A2 HDR"),
}

/**
 * Shared GLSL ES 2.0 real-time ITU-R BT.2390-10 HDR10 / HDR Vivid / Dolby Vision P8.1 / HLG -> BT.709 sRGB
 * hue-preserving cinema tone-mapping block.
 *
 * Calibrated against real mobile OLED reference renders (八仙！ HDR Vivid & 梦响年代 HDR10):
 * - Uses clean BT.2020 -> BT.709 matrix clamping (no luma-lift blue bleed into pure reds or greens).
 * - Uses MaxRGB ITU-R BT.2390 Hermite EETF in perceptual PQ domain (1000 nits -> 203 nits reference white)
 *   so saturated gold, red, and emerald hues preserve exact R:G:B ratios without bleaching highlights to cream.
 * Applied identically to BOTH the primary cinema screen shader and the ambient edge sampler.
 */
private val GLSL_TONE_MAP_FUNCTIONS =
    """
    vec3 pqToLinearNits(vec3 pq) {
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        vec3 clamped = clamp(pq, 0.0, 1.0);
        vec3 p = pow(max(clamped, vec3(1e-7)), vec3(1.0 / m2));
        vec3 num = max(p - vec3(c1), vec3(0.0));
        vec3 den = max(vec3(c2) - c3 * p, vec3(1e-6));
        vec3 ratio = num / den;
        vec3 nits = pow(max(ratio, vec3(1e-7)), vec3(1.0 / m1)) * 10000.0;
        return nits * step(vec3(1e-6), num);
    }

    float nitsToPqScalar(float nits) {
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        float y = clamp(nits * 0.0001, 0.0, 1.0);
        float ym = pow(max(y, 1e-7), m1);
        return pow(max((c1 + c2 * ym) / (1.0 + c3 * ym), 1e-7), m2);
    }

    float pqToNitsScalar(float pq) {
        const float m1 = 0.1593017578125;
        const float m2 = 78.84375;
        const float c1 = 0.8359375;
        const float c2 = 18.8515625;
        const float c3 = 18.6875;
        float p = pow(max(clamp(pq, 0.0, 1.0), 1e-7), 1.0 / m2);
        float num = max(p - c1, 0.0);
        float den = max(c2 - c3 * p, 1e-6);
        return (num > 1e-6) ? (pow(max(num / den, 1e-7), 1.0 / m1) * 10000.0) : 0.0;
    }

    float bt2390EetfScalar(float ePq, float srcPeakNits, float dstPeakNits) {
        float eMax = max(nitsToPqScalar(srcPeakNits), 1e-4);
        float maxLum = clamp(nitsToPqScalar(dstPeakNits) / eMax, 0.05, 1.0);
        float e1 = clamp(ePq / eMax, 0.0, 1.0);
        float ks = 1.5 * maxLum - 0.5;
        float e2 = e1;
        if (e1 > ks) {
            float t = clamp((e1 - ks) / max(1.0 - ks, 1e-5), 0.0, 1.0);
            float t2 = t * t;
            float t3 = t2 * t;
            e2 = (2.0 * t3 - 3.0 * t2 + 1.0) * ks
               + (t3 - 2.0 * t2 + t) * (1.0 - ks)
               + (-2.0 * t3 + 3.0 * t2) * maxLum;
        }
        return e2 * eMax;
    }

    vec3 hlgToLinearNits(vec3 e) {
        const float a = 0.17883277;
        const float b = 0.28466892;
        const float c = 0.55991073;
        vec3 clamped = clamp(e, 0.0, 1.0);
        vec3 lo = (clamped * clamped) / 3.0;
        vec3 hi = (exp((clamped - vec3(c)) / a) + vec3(b)) / 12.0;
        vec3 scene = mix(lo, hi, step(vec3(0.5), clamped));
        float ys = max(dot(scene, vec3(0.2627, 0.6780, 0.0593)), 1e-6);
        return scene * pow(ys, 0.2) * 1000.0;
    }

    vec3 bt2020ToBt709Clean(vec3 c) {
        vec3 r709 = vec3(
            dot(c, vec3( 1.6604910, -0.5876411, -0.0728499)),
            dot(c, vec3(-0.1245505,  1.1328999, -0.0083494)),
            dot(c, vec3(-0.0181508, -0.1005789,  1.1187297))
        );
        // Clean non-negative gamut clamp prevents NaN in pow() and avoids dumping blue into pure reds
        return max(r709, vec3(0.0));
    }

    vec3 srgbToLinear(vec3 c) {
        vec3 clamped = clamp(c, 0.0, 1.0);
        vec3 lo = clamped / 12.92;
        vec3 hi = pow(max((clamped + vec3(0.055)) / 1.055, vec3(1e-7)), vec3(2.4));
        return mix(lo, hi, step(vec3(0.04045), clamped));
    }

    vec3 linearToSrgb(vec3 c) {
        vec3 clamped = clamp(c, 0.0, 1.0);
        vec3 lo = clamped * 12.92;
        vec3 hi = 1.055 * pow(max(clamped, vec3(1e-7)), vec3(1.0 / 2.4)) - vec3(0.055);
        return mix(lo, hi, step(vec3(0.0031308), clamped));
    }

    vec3 applyHwSdrExposureCalibration(vec3 sdrRgb) {
        // Calibrates Qualcomm XR2+ Gen 2 hardware SDR LUT (where 203-nit white lands at ~165/255)
        // using a shadow-anchored hue-preserving MaxRGB soft-shoulder curve: keeps OLED #000000
        // black tight while restoring natural cinema midtones & white with zero highlight clipping.
        vec3 lin = srgbToLinear(sdrRgb);
        float mx = max(max(lin.r, lin.g), lin.b);
        if (mx <= 1e-6) {
            return vec3(0.0);
        }
        float toe = clamp(mx / 0.04, 0.0, 1.0);
        float toeSmooth = toe * toe * (3.0 - 2.0 * toe);
        float k = 1.45 + 1.85 * toeSmooth;
        float lifted = clamp((1.0 - exp(-k * mx)) / (1.0 - exp(-3.30)), 0.0, 1.0);
        return linearToSrgb(clamp(lin * (lifted / mx), 0.0, 1.0));
    }

    vec3 applyToneMap(vec3 rawRgb, int transferMode, int isBt2020) {
        if (transferMode == 0) {
            return rawRgb;
        }
        if (transferMode == 3) {
            return applyHwSdrExposureCalibration(rawRgb);
        }
        if (transferMode == 4) {
            // Dolby Vision DM v4.0 BT.2020 Power-2.16 -> BT.709 sRGB (ambient FBO & non-scRGB fallback)
            vec3 lin2020 = pow(max(clamp(rawRgb, 0.0, 1.0), vec3(0.0)), vec3(2.16));
            return linearToSrgb(bt2020ToBt709Clean(lin2020));
        }
        vec3 nits;
        if (transferMode == 1) {
            // ST.2084 PQ with balanced cinema exposure lift (1.50x) -> BT.2390 MaxRGB (1000 -> 203 nits)
            nits = pqToLinearNits(rawRgb) * 1.50;
        } else {
            // HLG (1000 nit reference display)
            nits = hlgToLinearNits(rawRgb);
        }
        if (isBt2020 != 0) {
            nits = bt2020ToBt709Clean(nits);
        }
        float maxNits = max(max(nits.r, nits.g), nits.b);
        if (maxNits <= 1e-6) {
            return vec3(0.0);
        }
        const float srcPeakNits = 1000.0;
        const float dstPeakNits = 203.0;
        float mappedPq = bt2390EetfScalar(nitsToPqScalar(maxNits), srcPeakNits, dstPeakNits);
        float mappedNits = pqToNitsScalar(mappedPq);
        // Uniform MaxRGB scale preserves exact R:G:B chromaticity so gold, red & green never bleach or hue-shift
        vec3 lin = clamp(nits * ((mappedNits / maxNits) / dstPeakNits), 0.0, 1.0);
        return linearToSrgb(lin);
    }
    """.trimIndent()

/**
 * Lightweight GPU video effect, HDR10/DV P8.1 filmic tone-mapping & edge-color sampling processor
 * inserted between ExoPlayer and PICO VideoComponent when active effects OR GPU HDR tone-mapping
 * are enabled.
 *
 * When all effects are off AND tone-mapping is bypassed (SDR or HDR Passthrough), Screen.kt
 * bypasses this processor completely for untouched direct output.
 */
class Eyes(
    val output: Surface,
    val stereoLayout: Int, // 0 = MONO, 1 = SBS, 2 = OU
    val swapEyes: Boolean,
    val w: Int,
    val h: Int,
    initialFeather: Float = 0f,
    initialCorner: Float = 0.046f,
    initialSampleAmbient: Boolean = false,
    initialToneMapTransfer: Int = ShaderTransfer.SDR,
    initialToneMapBt2020: Boolean = false,
    initialCropLeft: Float = 0f,
    initialCropTop: Float = 0f,
    initialCropRight: Float = 0f,
    initialCropBottom: Float = 0f,
    initialAutoCrop: Boolean = false,
    initialRawAspect: Float = if (h > 0) w.toFloat() / h else 16f / 9f,
    val hdrPassthroughTransfer: Int = ShaderTransfer.SDR,
    initialHdrPassthroughBt2020: Boolean = true,
    val useDolbyVisionFp16: Boolean = false,
    val useDolbyVisionBt2020Scrgb: Boolean = false,
    val preferRgb10A2Only: Boolean = false,
    val onSurfaceFormatResolved: ((EyesSurfaceFormat) -> Unit)? = null,
    val onAmbientPalette: ((EdgePalette) -> Unit)? = null,
    val onAmbientField: ((AmbientField) -> Unit)? = null,
    val onDetectedBars: ((Float, Float, Float, Float) -> Unit)? = null,
    val ready: (Surface?) -> Unit,
) {
    private val thread = HandlerThread("VideoEffectsGL").apply { start() }
    private val handler = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var input: Surface? = null
    private var texture: SurfaceTexture? = null
    private var display = EGL_NO_DISPLAY
    private var context = EGL_NO_CONTEXT
    private var surface = EGL_NO_SURFACE
    @Volatile private var closed = false
    @Volatile private var featherNorm = initialFeather
    @Volatile private var cornerNorm = initialCorner
    @Volatile private var sampleAmbient = initialSampleAmbient
    @Volatile private var videoAspect = if (h > 0) w.toFloat() / h else 16f / 9f
    @Volatile private var rawVideoAspect =
        initialRawAspect.takeIf { it.isFinite() && it > 0.2f }
            ?: if (h > 0) w.toFloat() / h else 16f / 9f
    @Volatile private var toneMapTransfer = initialToneMapTransfer
    @Volatile private var toneMapBt2020 = initialToneMapBt2020
    @Volatile private var hdrPassthroughBt2020 = initialHdrPassthroughBt2020
    @Volatile private var cropLeftNorm = initialCropLeft.coerceIn(0f, 0.25f)
    @Volatile private var cropTopNorm = initialCropTop.coerceIn(0f, 0.25f)
    @Volatile private var cropRightNorm = initialCropRight.coerceIn(0f, 0.25f)
    @Volatile private var cropBottomNorm = initialCropBottom.coerceIn(0f, 0.25f)
    @Volatile private var autoCropScan = initialAutoCrop
    @Volatile private var hasFrame = false

    private var frameCounter = 0
    private var lastAmbientSampleAtMs = 0L
    private var lastCropSampleAtMs = 0L
    private val barStabilizer =
        BlackBarStabilizer(
            initialActive =
                DetectedBlackBars(
                    left = cropLeftNorm,
                    top = cropTopNorm,
                    right = cropRightNorm,
                    bottom = cropBottomNorm,
                ).let { bars ->
                    if (bars.hasCrop) snapDetectedBlackBars(bars, rawVideoAspect)
                    else DetectedBlackBars.None
                }
        )
    private var redrawAction: (() -> Unit)? = null

    init {
        handler.post {
            runCatching { initGL() }.onFailure { main.post { if (!closed) ready(null) } }
        }
    }

    fun updateEffects(
        feather: Float,
        corner: Float,
        sampleAmbientColor: Boolean,
        aspect: Float,
        transfer: Int = toneMapTransfer,
        bt2020: Boolean = toneMapBt2020,
        cropLeft: Float = cropLeftNorm,
        cropTop: Float = cropTopNorm,
        cropRight: Float = cropRightNorm,
        cropBottom: Float = cropBottomNorm,
        autoCrop: Boolean = autoCropScan,
        rawAspect: Float = rawVideoAspect,
        passthroughBt2020: Boolean = hdrPassthroughBt2020,
    ) {
        val cLeft = cropLeft.coerceIn(0f, 0.25f)
        val cTop = cropTop.coerceIn(0f, 0.25f)
        val cRight = cropRight.coerceIn(0f, 0.25f)
        val cBot = cropBottom.coerceIn(0f, 0.25f)
        val wasAutoCrop = autoCropScan
        val colorChanged =
            transfer != toneMapTransfer ||
                bt2020 != toneMapBt2020 ||
                passthroughBt2020 != hdrPassthroughBt2020
        val visualChanged =
            feather != featherNorm ||
                corner != cornerNorm ||
                (sampleAmbientColor && !sampleAmbient) ||
                kotlin.math.abs(cLeft - cropLeftNorm) > 1e-4f ||
                kotlin.math.abs(cTop - cropTopNorm) > 1e-4f ||
                kotlin.math.abs(cRight - cropRightNorm) > 1e-4f ||
                kotlin.math.abs(cBot - cropBottomNorm) > 1e-4f
        featherNorm = feather
        cornerNorm = corner
        sampleAmbient = sampleAmbientColor
        if (aspect > 0.2f) videoAspect = aspect
        if (rawAspect.isFinite() && rawAspect > 0.2f) rawVideoAspect = rawAspect
        toneMapTransfer = transfer
        toneMapBt2020 = bt2020
        hdrPassthroughBt2020 = passthroughBt2020
        cropLeftNorm = cLeft
        cropTopNorm = cTop
        cropRightNorm = cRight
        cropBottomNorm = cBot
        autoCropScan = autoCrop
        if (wasAutoCrop && !autoCrop && !closed) {
            handler.post {
                if (!closed) {
                    barStabilizer.reset()
                    lastCropSampleAtMs = 0L
                }
            }
        }
        if ((colorChanged || visualChanged) && hasFrame && !closed) {
            handler.post {
                if (!closed && hasFrame) {
                    runCatching { redrawAction?.invoke() }
                }
            }
        }
    }

    private fun shader(kind: Int, src: String) =
        glCreateShader(kind).also {
            glShaderSource(it, src)
            glCompileShader(it)
            val result = IntArray(1)
            glGetShaderiv(it, GL_COMPILE_STATUS, result, 0)
            check(result[0] == 1) { glGetShaderInfoLog(it) }
        }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        val prog = glCreateProgram()
        val vs = shader(GL_VERTEX_SHADER, vsSrc)
        val fs = shader(GL_FRAGMENT_SHADER, fsSrc)
        glAttachShader(prog, vs)
        glAttachShader(prog, fs)
        glLinkProgram(prog)
        glDeleteShader(vs)
        glDeleteShader(fs)
        val status = IntArray(1)
        glGetProgramiv(prog, GL_LINK_STATUS, status, 0)
        check(status[0] == 1) { glGetProgramInfoLog(prog) }
        return prog
    }

    private fun initGL() {
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(eglInitialize(display, null, 0, null, 0))
        val eglExts = eglQueryString(display, EGL_EXTENSIONS).orEmpty()
        val wantHdrSurface =
            hdrPassthroughTransfer == ShaderTransfer.PQ ||
                hdrPassthroughTransfer == ShaderTransfer.HLG
        val eglOpenglEs3Bit = 0x0040 // EGL_OPENGL_ES3_BIT_KHR
        val eglColorComponentTypeExt = 0x3339 // EGL_COLOR_COMPONENT_TYPE_EXT
        val eglColorComponentTypeFloatExt = 0x333B // EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT
        val eglColorSpaceAttr = 0x309D // EGL_GL_COLORSPACE_KHR
        val eglScrgbLinear = 0x3350 // EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT
        val hasFloatExt = eglExts.contains("EGL_EXT_pixel_format_float")
        val hasScrgbLinearExt = eglExts.contains("EGL_EXT_gl_colorspace_scrgb_linear")
        val eglPqOrHlgVal =
            when {
                hdrPassthroughTransfer == ShaderTransfer.PQ &&
                    eglExts.contains("EGL_EXT_gl_colorspace_bt2020_pq") -> 0x3340
                hdrPassthroughTransfer == ShaderTransfer.HLG &&
                    eglExts.contains("EGL_EXT_gl_colorspace_bt2020_hlg") -> 0x3540
                else -> 0
            }

        fun readCfgAttrib(cfg: android.opengl.EGLConfig, attr: Int): Int {
            val v = IntArray(1)
            return if (eglGetConfigAttrib(display, cfg, attr, v, 0)) v[0] else -1
        }

        fun tryNegotiate(
            configAttrs: IntArray,
            glesVersion: Int,
            colorSpaceVal: Int,
            validateConfig: (android.opengl.EGLConfig) -> Boolean,
        ): Triple<android.opengl.EGLConfig, android.opengl.EGLContext, android.opengl.EGLSurface>? {
            val cfgs = arrayOfNulls<android.opengl.EGLConfig>(16)
            val num = IntArray(1)
            if (!eglChooseConfig(display, configAttrs, 0, cfgs, 0, cfgs.size, num, 0) || num[0] <= 0) {
                return null
            }
            for (i in 0 until num[0]) {
                val cfg = cfgs[i] ?: continue
                if (!validateConfig(cfg)) continue
                val ctx =
                    eglCreateContext(
                        display,
                        cfg,
                        EGL_NO_CONTEXT,
                        intArrayOf(EGL_CONTEXT_CLIENT_VERSION, glesVersion, EGL_NONE),
                        0,
                    )
                if (ctx == EGL_NO_CONTEXT) continue
                val surfAttrs =
                    if (colorSpaceVal != 0) intArrayOf(eglColorSpaceAttr, colorSpaceVal, EGL_NONE)
                    else intArrayOf(EGL_NONE)
                val surf = eglCreateWindowSurface(display, cfg, output, surfAttrs, 0)
                if (surf != EGL_NO_SURFACE) {
                    return Triple(cfg, ctx, surf)
                }
                Log.w(
                    "PureVideoColor",
                    "eglCreateWindowSurface failed err=0x%x cfgId=%d cs=0x%x gles=%d"
                        .format(
                            eglGetError(),
                            readCfgAttrib(cfg, EGL_CONFIG_ID),
                            colorSpaceVal,
                            glesVersion,
                        ),
                )
                eglDestroyContext(display, ctx)
            }
            return null
        }

        val rgba16fAttrs =
            intArrayOf(
                EGL_RENDERABLE_TYPE,
                eglOpenglEs3Bit,
                EGL_SURFACE_TYPE,
                EGL_WINDOW_BIT,
                eglColorComponentTypeExt,
                eglColorComponentTypeFloatExt,
                EGL_RED_SIZE,
                16,
                EGL_GREEN_SIZE,
                16,
                EGL_BLUE_SIZE,
                16,
                EGL_ALPHA_SIZE,
                16,
                EGL_NONE,
            )
        val validateRgba16f: (android.opengl.EGLConfig) -> Boolean = { cfg ->
            readCfgAttrib(cfg, EGL_RED_SIZE) == 16 &&
                readCfgAttrib(cfg, EGL_ALPHA_SIZE) == 16 &&
                readCfgAttrib(cfg, eglColorComponentTypeExt) == eglColorComponentTypeFloatExt
        }

        var chosenCfg: android.opengl.EGLConfig? = null
        var useGles3 = false
        var resolvedFormat = EyesSurfaceFormat.SDR_RGBA8
        var activeEglColorSpace = 0
        var useScrgbLinear = false

        // 1a. Primary HDR spatial-effects pipeline: RGBA16F + SCRGB_LINEAR (0x3350)
        // Empirically verified on B3110 (Adreno 840) to beat BT2020_LINEAR (0x333F) across both
        // dark shadows (p0=0.0) and wide-gamut highlights.
        if (wantHdrSurface && hasScrgbLinearExt && hasFloatExt && !preferRgb10A2Only) {
            val negotiated = tryNegotiate(rgba16fAttrs, 3, eglScrgbLinear, validateRgba16f)
            if (negotiated != null) {
                chosenCfg = negotiated.first
                context = negotiated.second
                surface = negotiated.third
                useGles3 = true
                activeEglColorSpace = eglScrgbLinear
                useScrgbLinear = true
                resolvedFormat = EyesSurfaceFormat.HDR_RGBA16F
            }
        }

        // 1b. Dolby Vision (codecToneMappedToSdr) high-precision RGBA16F:
        // - When DM v4.0 outputs BT.2020 Power-2.16 (`useDolbyVisionBt2020Scrgb == true`, B3110
        //   PASSTHROUGH/FILMIC per dolby_vision.cfg), negotiate RGBA16F + SCRGB_LINEAR (0x3350) so
        //   BT.2020 wide gamut is preserved 1:1 with zero-copy P010 instead of collapsing into sRGB grey.
        // - When DM v4.0 outputs BT.709 SDR (`useDolbyVisionBt2020Scrgb == false`, AUTO mode cs=1),
        //   negotiate RGBA16F + EGL_NONE (0x0) for 1:1 sRGB passthrough.
        if (chosenCfg == null && !wantHdrSurface && useDolbyVisionFp16 && hasFloatExt) {
            val wantDvScrgb = useDolbyVisionBt2020Scrgb && hasScrgbLinearExt
            val negotiatedScrgb =
                if (wantDvScrgb) tryNegotiate(rgba16fAttrs, 3, eglScrgbLinear, validateRgba16f)
                else null
            val negotiated = negotiatedScrgb ?: tryNegotiate(rgba16fAttrs, 3, 0, validateRgba16f)
            if (negotiated != null) {
                chosenCfg = negotiated.first
                context = negotiated.second
                surface = negotiated.third
                useGles3 = true
                activeEglColorSpace = if (negotiatedScrgb != null) eglScrgbLinear else 0
                useScrgbLinear = negotiatedScrgb != null
                resolvedFormat = EyesSurfaceFormat.DV_RGBA16F
            }
        }

        // 2. Fallback HDR pipeline: RGB10_A2 (10-bit RGB + 2-bit Alpha, opaque only) + BT.2020 PQ/HLG
        if (chosenCfg == null && wantHdrSurface && eglPqOrHlgVal != 0) {
            val negotiated =
                tryNegotiate(
                    configAttrs =
                        intArrayOf(
                            EGL_RENDERABLE_TYPE,
                            eglOpenglEs3Bit,
                            EGL_SURFACE_TYPE,
                            EGL_WINDOW_BIT,
                            EGL_RED_SIZE,
                            10,
                            EGL_GREEN_SIZE,
                            10,
                            EGL_BLUE_SIZE,
                            10,
                            EGL_ALPHA_SIZE,
                            2,
                            EGL_DEPTH_SIZE,
                            0,
                            EGL_STENCIL_SIZE,
                            0,
                            EGL_NONE,
                        ),
                    glesVersion = 3,
                    colorSpaceVal = eglPqOrHlgVal,
                ) { cfg ->
                    readCfgAttrib(cfg, EGL_RED_SIZE) == 10 &&
                        readCfgAttrib(cfg, EGL_BLUE_SIZE) == 10
                }
                    ?: tryNegotiate(
                        configAttrs =
                            intArrayOf(
                                EGL_RENDERABLE_TYPE,
                                EGL_OPENGL_ES2_BIT,
                                EGL_SURFACE_TYPE,
                                EGL_WINDOW_BIT,
                                EGL_RED_SIZE,
                                10,
                                EGL_GREEN_SIZE,
                                10,
                                EGL_BLUE_SIZE,
                                10,
                                EGL_ALPHA_SIZE,
                                2,
                                EGL_NONE,
                            ),
                        glesVersion = 2,
                        colorSpaceVal = eglPqOrHlgVal,
                    ) { cfg ->
                        readCfgAttrib(cfg, EGL_RED_SIZE) == 10
                    }
            if (negotiated != null) {
                chosenCfg = negotiated.first
                context = negotiated.second
                surface = negotiated.third
                val ctxVer = IntArray(1)
                eglQueryContext(display, context, EGL_CONTEXT_CLIENT_VERSION, ctxVer, 0)
                useGles3 = ctxVer[0] >= 3
                activeEglColorSpace = eglPqOrHlgVal
                resolvedFormat = EyesSurfaceFormat.HDR_RGB10A2
            }
        }

        // 3. Standard SDR RGBA8 pipeline
        if (chosenCfg == null) {
            val negotiated =
                tryNegotiate(
                    configAttrs =
                        intArrayOf(
                            EGL_RENDERABLE_TYPE,
                            EGL_OPENGL_ES2_BIT,
                            EGL_SURFACE_TYPE,
                            EGL_WINDOW_BIT,
                            EGL_RED_SIZE,
                            8,
                            EGL_GREEN_SIZE,
                            8,
                            EGL_BLUE_SIZE,
                            8,
                            EGL_ALPHA_SIZE,
                            8,
                            EGL_NONE,
                        ),
                    glesVersion = 2,
                    colorSpaceVal = 0,
                ) { true }
            check(negotiated != null) { "Failed to negotiate EGL RGBA8 config" }
            chosenCfg = negotiated.first
            context = negotiated.second
            surface = negotiated.third
            useGles3 = false
            resolvedFormat = EyesSurfaceFormat.SDR_RGBA8
        }

        check(eglMakeCurrent(display, surface, surface, context))

        val glExts = glGetString(GL_EXTENSIONS).orEmpty()
        val useEssl3External = useGles3 && glExts.contains("GL_OES_EGL_image_external_essl3")
        Log.i(
            "PureVideoColor",
            String.format(
                "Eyes GL ready format=%s gles=%d essl3Ext=%s hdrTransfer=%d cs=0x%x rgba=(%d,%d,%d,%d) compType=0x%x visual=0x%x glVer=%s renderer=%s",
                resolvedFormat,
                if (useGles3) 3 else 2,
                useEssl3External,
                hdrPassthroughTransfer,
                activeEglColorSpace,
                readCfgAttrib(chosenCfg, EGL_RED_SIZE),
                readCfgAttrib(chosenCfg, EGL_GREEN_SIZE),
                readCfgAttrib(chosenCfg, EGL_BLUE_SIZE),
                readCfgAttrib(chosenCfg, EGL_ALPHA_SIZE),
                readCfgAttrib(chosenCfg, eglColorComponentTypeExt),
                readCfgAttrib(chosenCfg, EGL_NATIVE_VISUAL_ID),
                glGetString(GL_VERSION).orEmpty(),
                glGetString(GL_RENDERER).orEmpty(),
            ),
        )
        main.post { if (!closed) onSurfaceFormatResolved?.invoke(resolvedFormat) }

        val vsSrc =
            if (useEssl3External) {
                "#version 300 es\nin vec2 p;\nout vec2 uv;\nvoid main(){ uv=(p+1.0)*0.5; gl_Position=vec4(p,0.0,1.0); }"
            } else {
                "attribute vec2 p; varying vec2 uv; void main(){ uv=(p+1.0)*0.5; gl_Position=vec4(p,0.0,1.0); }"
            }

        val fsHeader =
            if (useEssl3External) {
                """#version 300 es
                #extension GL_OES_EGL_image_external_essl3 : require
                precision highp float;
                in vec2 uv;
                out vec4 fragColor;"""
            } else {
                """#extension GL_OES_EGL_image_external : require
                precision highp float;
                varying vec2 uv;"""
            }
        val sampleTexCall = if (useEssl3External) "texture(video, texUv)" else "texture2D(video, texUv)"
        val outColorAssign = if (useEssl3External) "fragColor" else "gl_FragColor"

        val mainFs =
            """$fsHeader
            uniform samplerExternalOES video;
            uniform mat4 matrix;
            uniform int uStereoLayout;
            uniform int uSwapEyes;
            uniform float uFeather;
            uniform float uCorner;
            uniform float uAspect;
            uniform int uTransfer;
            uniform int uBt2020;
            uniform int uHdrLinearMode;
            uniform float uCropLeft;
            uniform float uCropTop;
            uniform float uCropRight;
            uniform float uCropBottom;
            $GLSL_TONE_MAP_FUNCTIONS
            vec3 bt2020ToExtendedSrgbLinear(vec3 c) {
                return vec3(
                    dot(c, vec3( 1.6604910, -0.5876411, -0.0728499)),
                    dot(c, vec3(-0.1245505,  1.1328999, -0.0083494)),
                    dot(c, vec3(-0.0181508, -0.1005789,  1.1187297))
                );
            }
            void main() {
                vec2 sampleUv = uv;
                if (uCropLeft > 0.0005 || uCropRight > 0.0005) {
                    if (uStereoLayout == 1) {
                        float halfX = fract(sampleUv.x * 2.0);
                        float croppedHalf = mix(uCropLeft, 1.0 - uCropRight, halfX);
                        sampleUv.x = (sampleUv.x < 0.5) ? (croppedHalf * 0.5) : (0.5 + croppedHalf * 0.5);
                    } else {
                        sampleUv.x = mix(uCropLeft, 1.0 - uCropRight, sampleUv.x);
                    }
                }
                if (uCropTop > 0.0005 || uCropBottom > 0.0005) {
                    if (uStereoLayout == 2) {
                        float halfY = fract(sampleUv.y * 2.0);
                        float croppedHalf = mix(uCropBottom, 1.0 - uCropTop, halfY);
                        sampleUv.y = (sampleUv.y < 0.5) ? (croppedHalf * 0.5) : (0.5 + croppedHalf * 0.5);
                    } else {
                        // In GL UV space (0 = bottom, 1 = top), trim cropBottom at y=0 and cropTop at y=1
                        sampleUv.y = mix(uCropBottom, 1.0 - uCropTop, sampleUv.y);
                    }
                }
                if (uSwapEyes != 0) {
                    if (uStereoLayout == 1) sampleUv = fract(sampleUv + vec2(0.5, 0.0));
                    else if (uStereoLayout == 2) sampleUv = fract(sampleUv + vec2(0.0, 0.5));
                }
                vec2 texUv = (matrix * vec4(sampleUv, 0.0, 1.0)).xy;
                vec3 sampled = $sampleTexCall.rgb;
                vec3 rgb;
                if (uHdrLinearMode == 1 || uHdrLinearMode == 2) {
                    // Exact IEEE-754 fp32 ST.2084 PQ / HLG EOTF -> extended linear scRGB (RGBA16F).
                    // Calibrated to B3110's 156-nit reference white:
                    // - 0..62.5 nits (all shadows & cinema midtones): 1:1 exact linear PQ EOTF (p0=0.0 pure OLED black).
                    // - 62.5..1000+ nits: MaxRGB ITU-R BT.2390-10 Hermite soft-knee roll-off into 1.0 so bright HDR
                    //   highlights never hard-clip while preserving exact chromaticity & wide-gamut primaries.
                    vec3 nits = (uHdrLinearMode == 1) ? pqToLinearNits(sampled) : hlgToLinearNits(sampled);
                    float maxNits = max(max(nits.r, nits.g), nits.b);
                    if (maxNits > 1e-6) {
                        const float srcPeakNits = 1000.0;
                        const float dstPeakNits = 156.0;
                        float mappedPq = bt2390EetfScalar(nitsToPqScalar(maxNits), srcPeakNits, dstPeakNits);
                        float mappedNits = pqToNitsScalar(mappedPq);
                        vec3 scaledNits = nits * (mappedNits / maxNits);
                        vec3 linearNorm = scaledNits / dstPeakNits;
                        rgb = (uBt2020 != 0) ? bt2020ToExtendedSrgbLinear(linearNorm) : linearNorm;
                    } else {
                        rgb = vec3(0.0);
                    }
                } else if (uHdrLinearMode == 3) {
                    // Dolby Vision DM v4.0 BT.2020 Power-2.16 (Tmax=156 nits) -> extended linear scRGB (RGBA16F).
                    // Preserves 100% of BT.2020/P3 wide gamut in signed fp16 with 1:1 display white & p0=0.0 black.
                    vec3 lin2020 = pow(max(clamp(sampled, 0.0, 1.0), vec3(0.0)), vec3(2.16));
                    rgb = bt2020ToExtendedSrgbLinear(lin2020);
                } else {
                    rgb = applyToneMap(sampled, uTransfer, uBt2020);
                }
                float alpha = 1.0;
                if (uFeather > 0.0005) {
                    vec2 eyeUv = uv;
                    if (uStereoLayout == 1) {
                        eyeUv.x = fract(uv.x * 2.0);
                    } else if (uStereoLayout == 2) {
                        eyeUv.y = fract(uv.y * 2.0);
                    }
                    float asp = max(uAspect, 0.5);
                    vec2 halfSize = vec2(0.5 * asp, 0.5);
                    vec2 pos = (eyeUv - vec2(0.5)) * vec2(asp, 1.0);
                    // Harmonize corner radius with feather depth so corners dissolve organically into space
                    float r = uCorner == 0.0 ? 0.0 : clamp(max(uCorner, uFeather * 1.15), 0.0, 0.34);
                    vec2 q = abs(pos) - (halfSize - vec2(r));
                    float sdf = length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
                    // C2 quintic smootherstep + perceptual gamma: wide, airy Gaussian-like falloff, zero inner ledge
                    float d = clamp(-sdf / max(uFeather, 1e-4), 0.0, 1.0);
                    float s = d * d * d * (d * (d * 6.0 - 15.0) + 10.0);
                    alpha = pow(s, 0.78);
                }
                $outColorAssign = vec4(rgb, alpha);
            }
            """.trimIndent()

        val sampleFs =
            """$fsHeader
            uniform samplerExternalOES video;
            uniform mat4 matrix;
            uniform int uStereoLayout;
            uniform int uTransfer;
            uniform int uBt2020;
            $GLSL_TONE_MAP_FUNCTIONS
            void main() {
                vec2 srcUv = uv;
                if (uStereoLayout == 1) srcUv.x = uv.x * 0.5;
                else if (uStereoLayout == 2) srcUv.y = uv.y * 0.5;
                vec2 texUv = (matrix * vec4(srcUv, 0.0, 1.0)).xy;
                vec3 rgb = applyToneMap($sampleTexCall.rgb, uTransfer, uBt2020);
                $outColorAssign = vec4(rgb, 1.0);
            }
            """.trimIndent()

        val program = linkProgram(vsSrc, mainFs)
        val sampleProgram = linkProgram(vsSrc, sampleFs)

        val texIds = IntArray(1)
        glGenTextures(1, texIds, 0)
        val extTex = texIds[0]
        glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
        glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)

        // High-precision 36x144 offscreen FBO (20.25 KiB, <0.25ms GPU) for 0.69%/row 4-sided black-bar scan & 24x14 ambient field
        val sampleW = 36
        val sampleH = 144
        val fboTexIds = IntArray(1)
        val fboIds = IntArray(1)
        glGenTextures(1, fboTexIds, 0)
        glBindTexture(GL_TEXTURE_2D, fboTexIds[0])
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, sampleW, sampleH, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        glGenFramebuffers(1, fboIds, 0)
        glBindFramebuffer(GL_FRAMEBUFFER, fboIds[0])
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, fboTexIds[0], 0)
        glBindFramebuffer(GL_FRAMEBUFFER, 0)

        val readBuf = ByteBuffer.allocateDirect(sampleW * sampleH * 4).order(ByteOrder.nativeOrder())
        val readBytes = ByteArray(sampleW * sampleH * 4)

        val locP = glGetAttribLocation(program, "p")
        val locMatrix = glGetUniformLocation(program, "matrix")
        val locStereo = glGetUniformLocation(program, "uStereoLayout")
        val locSwap = glGetUniformLocation(program, "uSwapEyes")
        val locFeather = glGetUniformLocation(program, "uFeather")
        val locCorner = glGetUniformLocation(program, "uCorner")
        val locAspect = glGetUniformLocation(program, "uAspect")
        val locTransfer = glGetUniformLocation(program, "uTransfer")
        val locBt2020 = glGetUniformLocation(program, "uBt2020")
        val locHdrLinearMode = glGetUniformLocation(program, "uHdrLinearMode")
        val locCropLeft = glGetUniformLocation(program, "uCropLeft")
        val locCropTop = glGetUniformLocation(program, "uCropTop")
        val locCropRight = glGetUniformLocation(program, "uCropRight")
        val locCropBottom = glGetUniformLocation(program, "uCropBottom")

        val locSampleP = glGetAttribLocation(sampleProgram, "p")
        val locSampleMatrix = glGetUniformLocation(sampleProgram, "matrix")
        val locSampleStereo = glGetUniformLocation(sampleProgram, "uStereoLayout")
        val locSampleTransfer = glGetUniformLocation(sampleProgram, "uTransfer")
        val locSampleBt2020 = glGetUniformLocation(sampleProgram, "uBt2020")

        val vertices =
            ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                rewind()
            }
        val matrix = FloatArray(16)
        val surfDims = IntArray(2)

        val st = SurfaceTexture(extTex)
        texture = st
        st.setDefaultBufferSize(w.coerceAtLeast(16), h.coerceAtLeast(16))

        var loggedSurfaceDims = false

        fun renderCurrent(forceSample: Boolean, timestampNs: Long) {
            eglQuerySurface(display, surface, EGL_WIDTH, surfDims, 0)
            eglQuerySurface(display, surface, EGL_HEIGHT, surfDims, 1)
            val outW = max(1, surfDims[0])
            val outH = max(1, surfDims[1])
            if (!loggedSurfaceDims) {
                loggedSurfaceDims = true
                Log.i(
                    "PureVideoColor",
                    "Eyes first frame out=${outW}x${outH} video=${w}x${h} format=$resolvedFormat " +
                        "activeTransfer=$toneMapTransfer hdrPass=$hdrPassthroughTransfer " +
                        "linearScRgb=$useScrgbLinear dvFp16=$useDolbyVisionFp16 " +
                        "dvBt2020Scrgb=$useDolbyVisionBt2020Scrgb feather=$featherNorm",
                )
            }
            val activeTransfer = toneMapTransfer
            val activeBt2020 = if (toneMapBt2020) 1 else 0
            val hdrLinearMode =
                when {
                    resolvedFormat == EyesSurfaceFormat.HDR_RGBA16F &&
                        useScrgbLinear &&
                        activeTransfer == ShaderTransfer.SDR -> hdrPassthroughTransfer
                    resolvedFormat == EyesSurfaceFormat.DV_RGBA16F &&
                        useScrgbLinear &&
                        useDolbyVisionBt2020Scrgb &&
                        activeTransfer == ShaderTransfer.SDR -> 3
                    else -> 0
                }
            val effectiveMainTransfer =
                if (
                    hdrLinearMode == 0 &&
                        activeTransfer == ShaderTransfer.SDR &&
                        useDolbyVisionBt2020Scrgb
                ) {
                    ShaderTransfer.DV_BT2020_SDR
                } else {
                    activeTransfer
                }
            val effectiveMainBt2020 =
                if (resolveHdrLinearPrimaryBt2020(hdrLinearMode, hdrPassthroughBt2020, toneMapBt2020)) 1
                else 0
            // 2-bit alpha in RGB10_A2 cannot produce smooth edge feathering; clamp to opaque
            val effectiveFeather =
                if (resolvedFormat == EyesSurfaceFormat.HDR_RGB10A2) 0f else featherNorm

            // 1. Render full video frame with optional HDR filmic tone-mapping, stereo swap & SDF edge feathering
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
            glViewport(0, 0, outW, outH)
            glDisable(GL_BLEND)
            glClearColor(0f, 0f, 0f, 0f)
            glClear(GL_COLOR_BUFFER_BIT)
            glUseProgram(program)
            glActiveTexture(GL_TEXTURE0)
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
            glUniformMatrix4fv(locMatrix, 1, false, matrix, 0)
            glUniform1i(locStereo, stereoLayout)
            glUniform1i(locSwap, if (swapEyes) 1 else 0)
            glUniform1f(locFeather, effectiveFeather)
            glUniform1f(locCorner, cornerNorm)
            glUniform1f(locAspect, videoAspect)
            glUniform1i(locTransfer, effectiveMainTransfer)
            glUniform1i(locBt2020, effectiveMainBt2020)
            glUniform1i(locHdrLinearMode, hdrLinearMode)
            glUniform1f(locCropLeft, cropLeftNorm)
            glUniform1f(locCropTop, cropTopNorm)
            glUniform1f(locCropRight, cropRightNorm)
            glUniform1f(locCropBottom, cropBottomNorm)
            glEnableVertexAttribArray(locP)
            glVertexAttribPointer(locP, 2, GL_FLOAT, false, 0, vertices)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            if (timestampNs > 0L) {
                EGLExt.eglPresentationTimeANDROID(display, surface, timestampNs)
            }
            eglSwapBuffers(display, surface)

            // 2. Sample 36x144 tone-mapped FBO (<0.25ms) for 24x14 spatial ambient field & 4-sided black-bar scan.
            // Ambient runs on a monotonic ~30 Hz (>=32ms) clock (frame-locked 24 Hz on 24fps film, ~30 Hz on 30/60fps).
            // Auto-crop runs on a monotonic ~5.5 Hz (>=180ms) clock regardless of video FPS (24/30/60fps).
            val curFrame = frameCounter++
            val nowMs = SystemClock.elapsedRealtime()
            val wantAmbient = sampleAmbient && (onAmbientField != null || onAmbientPalette != null)
            val wantCropScan = autoCropScan && onDetectedBars != null
            val doAmbientSample =
                wantAmbient &&
                    (forceSample || curFrame == 0 || lastAmbientSampleAtMs == 0L || (nowMs - lastAmbientSampleAtMs) >= 32L)
            val doCropScan =
                wantCropScan &&
                    (lastCropSampleAtMs == 0L || (nowMs - lastCropSampleAtMs) >= 180L)
            if (doAmbientSample || doCropScan) {
                val sampleTransfer =
                    when {
                        activeTransfer != ShaderTransfer.SDR -> activeTransfer
                        hdrPassthroughTransfer != ShaderTransfer.SDR -> hdrPassthroughTransfer
                        useDolbyVisionBt2020Scrgb -> ShaderTransfer.DV_BT2020_SDR
                        else -> ShaderTransfer.SDR
                    }
                val sampleBt2020 =
                    when {
                        activeTransfer != ShaderTransfer.SDR -> activeBt2020
                        hdrPassthroughTransfer != ShaderTransfer.SDR -> if (hdrPassthroughBt2020) 1 else 0
                        useDolbyVisionBt2020Scrgb -> 1
                        else -> 0
                    }
                glBindFramebuffer(GL_FRAMEBUFFER, fboIds[0])
                glViewport(0, 0, sampleW, sampleH)
                glUseProgram(sampleProgram)
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
                glUniformMatrix4fv(locSampleMatrix, 1, false, matrix, 0)
                glUniform1i(locSampleStereo, stereoLayout)
                glUniform1i(locSampleTransfer, sampleTransfer)
                glUniform1i(locSampleBt2020, sampleBt2020)
                glEnableVertexAttribArray(locSampleP)
                glVertexAttribPointer(locSampleP, 2, GL_FLOAT, false, 0, vertices)
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
                readBuf.rewind()
                glReadPixels(0, 0, sampleW, sampleH, GL_RGBA, GL_UNSIGNED_BYTE, readBuf)
                glBindFramebuffer(GL_FRAMEBUFFER, 0)
                readBuf.rewind()
                readBuf.get(readBytes)

                if (doCropScan) {
                    lastCropSampleAtMs = nowMs
                    val rawBars = detectFrameBlackBarsFromRgba(readBytes, sampleW, sampleH)
                    val measured = rawBars?.let { snapDetectedBlackBars(it, rawVideoAspect) }
                    val updated = barStabilizer.step(measured, nowMs)
                    if (updated != null) {
                        main.post {
                            if (!closed) onDetectedBars.invoke(updated.left, updated.top, updated.right, updated.bottom)
                        }
                    }
                }
                if (doAmbientSample) {
                    lastAmbientSampleAtMs = nowMs
                    if (onAmbientField != null) {
                        val field =
                            extractAmbientFieldFromRgba(
                                readBytes,
                                sampleW,
                                sampleH,
                                cropLeftNorm,
                                cropTopNorm,
                                cropRightNorm,
                                cropBottomNorm,
                            )
                        onAmbientField.invoke(field)
                    }
                    if (onAmbientPalette != null) {
                        val pal =
                            extractEdgePaletteFromRgba(
                                readBytes,
                                sampleW,
                                sampleH,
                                cropTopNorm,
                                cropBottomNorm,
                            )
                        onAmbientPalette.invoke(pal)
                    }
                }
            }
        }

        redrawAction = { renderCurrent(forceSample = true, timestampNs = 0L) }

        st.setOnFrameAvailableListener(
            {
                if (!closed)
                    runCatching {
                        st.updateTexImage()
                        st.getTransformMatrix(matrix)
                        hasFrame = true
                        renderCurrent(forceSample = false, timestampNs = st.timestamp)
                    }
            },
            handler,
        )
        input = Surface(st)
        main.post { if (!closed) ready(input) }
    }

    fun close() {
        closed = true
        redrawAction = null
        handler.post {
            runCatching { input?.release() }
            runCatching { texture?.release() }
            if (display != EGL_NO_DISPLAY) {
                runCatching {
                    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
                }
                if (surface != EGL_NO_SURFACE) runCatching { eglDestroySurface(display, surface) }
                if (context != EGL_NO_CONTEXT) runCatching { eglDestroyContext(display, context) }
                runCatching { eglTerminate(display) }
            }
            surface = EGL_NO_SURFACE
            context = EGL_NO_CONTEXT
            display = EGL_NO_DISPLAY
            thread.quitSafely()
        }
    }
}

/**
 * Resolves whether the main shader's BT.2020 -> extended sRGB linear primary matrix should run.
 * - `hdrLinearMode == 1 || 2` (RGBA16F PQ/HLG): obeys `hdrPassthroughBt2020` (`hdrColor.effectiveBt2020`)
 *   so rare BT.709-primary PQ/HLG streams pass through directly without erroneous BT.2020 matrix inflation.
 * - `hdrLinearMode == 3` (Dolby Vision DM v4.0 BT.2020 Power-2.16): always BT.2020.
 * - `hdrLinearMode == 0` (SDR / GPU tone-map): obeys `toneMapBt2020`.
 */
fun resolveHdrLinearPrimaryBt2020(
    hdrLinearMode: Int,
    hdrPassthroughBt2020: Boolean,
    toneMapBt2020: Boolean,
): Boolean =
    when (hdrLinearMode) {
        1, 2 -> hdrPassthroughBt2020
        3 -> true
        else -> toneMapBt2020
    }

/** Pure JVM reference mirror of `Eyes` RGBA16F scRGB linear primary conversion (BT.2020 vs BT.709 fallback). */
fun mapHdrLinearScRgbPrimaries(linearNorm: FloatArray, isBt2020: Boolean): FloatArray {
    require(linearNorm.size >= 3)
    if (!isBt2020) return floatArrayOf(linearNorm[0], linearNorm[1], linearNorm[2])
    val r = linearNorm[0]
    val g = linearNorm[1]
    val b = linearNorm[2]
    return floatArrayOf(
        1.6604910f * r - 0.5876411f * g - 0.0728499f * b,
        -0.1245505f * r + 1.1328999f * g - 0.0083494f * b,
        -0.0181508f * r - 0.1005789f * g + 1.1187297f * b,
    )
}

data class DetectedBlackBars(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val hasCrop: Boolean
        get() = left > 0.005f || top > 0.005f || right > 0.005f || bottom > 0.005f

    fun maxDelta(other: DetectedBlackBars): Float =
        maxOf(
            kotlin.math.abs(left - other.left),
            kotlin.math.abs(top - other.top),
            kotlin.math.abs(right - other.right),
            kotlin.math.abs(bottom - other.bottom),
        )

    companion object {
        val None = DetectedBlackBars(0f, 0f, 0f, 0f)
    }
}

/**
 * Snaps detected symmetric letterbox / pillarbox bars onto stable canonical cinema aspect tiers
 * so 1-2% quantization drift across bright/dark cuts collapses onto one rock-steady lock:
 * - Vertical letterbox on 16:9: 2.00:1 (~5.6%), 2.20:1 (~9.6%), 2.39:1/2.40:1 (~12.8%), 2.76:1 (~17.8%)
 * - Horizontal pillarbox on 16:9: 3:2 (~7.8%), 4:3 (~12.5%), 1:1 (~21.9%)
 */
fun snapDetectedBlackBars(
    raw: DetectedBlackBars,
    rawAspect: Float = 16f / 9f,
): DetectedBlackBars {
    if (!raw.hasCrop) return DetectedBlackBars.None
    val baseAspect = if (rawAspect.isFinite() && rawAspect > 0.4f) rawAspect else 16f / 9f

    fun quantize1Pct(v: Float, maxVal: Float): Float =
        (kotlin.math.round(v.coerceIn(0f, maxVal) * 100f) / 100f).coerceIn(0f, maxVal)

    // Symmetric vertical letterbox
    if (raw.top > 0.005f && raw.bottom > 0.005f && kotlin.math.abs(raw.top - raw.bottom) <= 0.025f) {
        val avgV = ((raw.top + raw.bottom) * 0.5f).coerceIn(0f, 0.22f)
        val targets =
            arrayOf(
                2.00f to 0.014f,
                2.20f to 0.015f,
                2.39f to 0.018f,
                2.76f to 0.018f,
            )
        var bestFrac = -1f
        var bestErr = Float.MAX_VALUE
        for ((targetAspect, tol) in targets) {
            if (targetAspect <= baseAspect + 0.08f) continue
            val ideal = ((1f - baseAspect / targetAspect) * 0.5f).coerceIn(0f, 0.22f)
            val err = kotlin.math.abs(avgV - ideal)
            if (err <= tol && err < bestErr) {
                bestErr = err
                bestFrac = ideal
            }
        }
        val snappedV = if (bestFrac > 0f) bestFrac else quantize1Pct(avgV, 0.22f)
        return DetectedBlackBars(0f, snappedV, 0f, snappedV)
    }

    // Symmetric horizontal pillarbox
    if (raw.left > 0.005f && raw.right > 0.005f && kotlin.math.abs(raw.left - raw.right) <= 0.025f) {
        val avgH = ((raw.left + raw.right) * 0.5f).coerceIn(0f, 0.24f)
        val targets =
            arrayOf(
                1.50f to 0.015f,
                4f / 3f to 0.018f,
                1.00f to 0.018f,
            )
        var bestFrac = -1f
        var bestErr = Float.MAX_VALUE
        for ((targetAspect, tol) in targets) {
            if (targetAspect >= baseAspect - 0.08f) continue
            val ideal = ((1f - targetAspect / baseAspect) * 0.5f).coerceIn(0f, 0.24f)
            val err = kotlin.math.abs(avgH - ideal)
            if (err <= tol && err < bestErr) {
                bestErr = err
                bestFrac = ideal
            }
        }
        val snappedH = if (bestFrac > 0f) bestFrac else quantize1Pct(avgH, 0.24f)
        return DetectedBlackBars(snappedH, 0f, snappedH, 0f)
    }

    return DetectedBlackBars(
        left = quantize1Pct(raw.left, 0.24f),
        top = quantize1Pct(raw.top, 0.22f),
        right = quantize1Pct(raw.right, 0.24f),
        bottom = quantize1Pct(raw.bottom, 0.22f),
    )
}

/**
 * Monotonic time-based, cooldown-protected hysteresis state machine for auto-crop black-bar locking:
 * - Supports [initialActive] inheritance so rebuilding `Eyes` (e.g. toggling feather/glow) never snaps back to 16:9.
 * - Ignores `null` (dark fades, opening credits, asymmetric night sky/floor) without ever breaking the active lock,
 *   and resets any in-progress shrink candidate so brief flashes never chain across dark cuts into a false unlock.
 * - First lock requires continuous consistent confirmation for [initialConfirmMs] (default 2.2s) and [minInitialSamples].
 * - Once locked at a real cinema bar depth (>= 7%), FORBIDS deepening on dark scenes so 2.39:1 never creeps to 18%.
 * - Unlocking/shrinking (true full-frame IMAX scenes) requires continuous dual-side lit full-frame confirmation
 *   for [shrinkConfirmMs] (default 3.5s) and [minShrinkSamples].
 * - Enforces a mandatory [cooldownMs] (default 10.0s) after every committed crop transition to eliminate ping-pong flicker.
 */
class BlackBarStabilizer(
    initialActive: DetectedBlackBars = DetectedBlackBars.None,
    private val initialConfirmMs: Long = 2_200L,
    private val expandConfirmMs: Long = 4_500L,
    private val shrinkConfirmMs: Long = 3_500L,
    private val cooldownMs: Long = 10_000L,
    private val minInitialSamples: Int = 6,
    private val minExpandSamples: Int = 12,
    private val minShrinkSamples: Int = 10,
    private val maxSampleGapMs: Long = 1_500L,
) {
    var active: DetectedBlackBars = if (initialActive.hasCrop) initialActive else DetectedBlackBars.None
        private set
    private var candidate: DetectedBlackBars? = null
    private var candidateStartMs: Long = Long.MIN_VALUE
    private var lastCandidateSampleMs: Long = Long.MIN_VALUE
    private var candidateSamples: Int = 0
    private var lastChangeAtMs: Long = Long.MIN_VALUE

    fun reset(newActive: DetectedBlackBars = DetectedBlackBars.None) {
        active = if (newActive.hasCrop) newActive else DetectedBlackBars.None
        clearCandidate()
        lastChangeAtMs = Long.MIN_VALUE
    }

    private fun clearCandidate() {
        candidate = null
        candidateStartMs = Long.MIN_VALUE
        lastCandidateSampleMs = Long.MIN_VALUE
        candidateSamples = 0
    }

    fun step(measured: DetectedBlackBars?, nowMs: Long): DetectedBlackBars? {
        // Dark fade / opening credits / asymmetric dark edge: keep active lock rock-steady and drop pending candidate
        if (measured == null) {
            clearCandidate()
            return null
        }

        // Guard against clock regressions
        if (lastChangeAtMs != Long.MIN_VALUE && nowMs < lastChangeAtMs) {
            clearCandidate()
            return null
        }

        // Enforce mandatory cooldown between any two committed crop transitions
        if (lastChangeAtMs != Long.MIN_VALUE && (nowMs - lastChangeAtMs) < cooldownMs) {
            clearCandidate()
            return null
        }

        val delta = measured.maxDelta(active)
        val activeDepth = maxOf(active.top, active.bottom, active.left, active.right)
        val measuredDepth = maxOf(measured.top, measured.bottom, measured.left, measured.right)
        val shrinking =
            active.hasCrop &&
                ((active.top > 0.005f && measured.top < active.top - 0.03f) ||
                    (active.left > 0.005f && measured.left < active.left - 0.03f))
        val deepening =
            active.hasCrop &&
                ((measured.top > active.top + 0.03f) || (measured.left > active.left + 0.03f))

        // Anti-deepening rule: once locked onto a real cinema bar (>= 7%, e.g. 2.20:1, 2.39:1, 4:3),
        // dark scenes must NEVER deepen the crop further. Only very shallow initial locks (< 7%)
        // may step deeper on a large (>= 5%), conservative (<= 18%), 4.5s sustained shift.
        if (deepening) {
            if (activeDepth >= 0.07f || delta < 0.05f || measuredDepth > 0.18f) {
                clearCandidate()
                return null
            }
        }

        // Generous hysteresis deadband: minor fluctuations never accumulate toward a transition
        val deadband = if (!active.hasCrop) 0.04f else 0.04f
        if (delta < deadband) {
            clearCandidate()
            return null
        }

        val curCand = candidate
        val gapOk =
            lastCandidateSampleMs != Long.MIN_VALUE &&
                nowMs >= lastCandidateSampleMs &&
                (nowMs - lastCandidateSampleMs) <= maxSampleGapMs
        if (curCand != null && gapOk && measured.maxDelta(curCand) <= 0.02f) {
            candidateSamples++
            lastCandidateSampleMs = nowMs
            val w = 0.25f
            candidate =
                DetectedBlackBars(
                    left = curCand.left + (measured.left - curCand.left) * w,
                    top = curCand.top + (measured.top - curCand.top) * w,
                    right = curCand.right + (measured.right - curCand.right) * w,
                    bottom = curCand.bottom + (measured.bottom - curCand.bottom) * w,
                )
        } else {
            candidate = measured
            candidateStartMs = nowMs
            lastCandidateSampleMs = nowMs
            candidateSamples = 1
        }

        val requiredMs: Long
        val requiredSamples: Int
        when {
            shrinking -> {
                requiredMs = shrinkConfirmMs
                requiredSamples = minShrinkSamples
            }
            !active.hasCrop -> {
                requiredMs = initialConfirmMs
                requiredSamples = minInitialSamples
            }
            else -> {
                requiredMs = expandConfirmMs
                requiredSamples = minExpandSamples
            }
        }

        val elapsedMs = if (candidateStartMs != Long.MIN_VALUE) nowMs - candidateStartMs else 0L
        if (elapsedMs >= requiredMs && candidateSamples >= requiredSamples) {
            val committed =
                candidate?.let {
                    if (it.top < 0.03f && it.left < 0.03f) DetectedBlackBars.None else it
                } ?: DetectedBlackBars.None
            active = committed
            lastChangeAtMs = nowMs
            clearCandidate()
            return active
        }
        return null
    }
}

/**
 * Universal 4-sided symmetric black-bar detector on a bottom-up RGBA8 FBO frame:
 * - Rejects dark fades, night-sky transitions, and black-background white credits/titles (returns null).
 * - Tolerates ~7% per-row/column outlier pixels (film grain, compression noise, single spark) with threshold <= 18.
 * - Tolerates centered embedded subtitles inside bottom/top black bars by checking left/right bar flanks
 *   together with sharp lit flank transitions immediately inside the active picture boundary.
 * - Only returns [DetectedBlackBars.None] (full-frame 16:9) when BOTH top and bottom border bands contain
 *   broad, genuine lit picture content — single-side subtitles or flares can never trick it into unlocking.
 */
fun detectFrameBlackBarsFromRgba(rgba: ByteArray, w: Int, h: Int): DetectedBlackBars? {
    if (w < 12 || h < 24 || rgba.size < w * h * 4) return null
    val cx0 = (w * 22) / 100
    val cx1 = ((w * 78) / 100).coerceAtLeast(cx0 + 1)
    val cy0 = (h * 24) / 100
    val cy1 = ((h * 76) / 100).coerceAtLeast(cy0 + 1)

    // 1. Reject dark fades, night-sky transitions, and black-background white credits/titles
    var maxCenter = 0
    var brightCount = 0
    var lumSum = 0L
    var totalCenter = 0
    for (y in cy0 until cy1) {
        val row = y * w
        for (x in cx0 until cx1) {
            val idx = (row + x) * 4
            val lum =
                maxOf(
                    rgba[idx].toInt() and 0xFF,
                    rgba[idx + 1].toInt() and 0xFF,
                    rgba[idx + 2].toInt() and 0xFF,
                )
            if (lum > maxCenter) maxCenter = lum
            if (lum >= 34) brightCount++
            lumSum += lum
            totalCenter++
        }
    }
    if (totalCenter <= 0) return null
    val avgCenterLum = lumSum.toFloat() / totalCenter.toFloat()
    val brightRatio = brightCount.toFloat() / totalCenter.toFloat()
    if (maxCenter < 52 || brightRatio < 0.22f || avgCenterLum < 22f) return null

    // 2. Scan symmetric top/bottom letterbox bars with noise & centered-subtitle tolerance
    val blackThresh = 18
    val hx0 = (w * 12) / 100
    val hx1 = ((w * 88) / 100).coerceAtLeast(hx0 + 1)
    val hSpan = (hx1 - hx0).coerceAtLeast(1)
    val maxRowOutliers = ((hSpan * 7 + 50) / 100).coerceIn(1, 3)

    val flx0 = (w * 8) / 100
    val flx1 = ((w * 26) / 100).coerceAtLeast(flx0 + 2)
    val frx0 = (w * 74) / 100
    val frx1 = ((w * 92) / 100).coerceAtLeast(frx0 + 2)

    fun pixelLum(x: Int, y: Int): Int {
        val idx = (y * w + x) * 4
        return maxOf(
            rgba[idx].toInt() and 0xFF,
            rgba[idx + 1].toInt() and 0xFF,
            rgba[idx + 2].toInt() and 0xFF,
        )
    }

    fun isBlackRow(y: Int): Boolean {
        var outliers = 0
        for (x in hx0 until hx1) {
            if (pixelLum(x, y) > blackThresh) {
                outliers++
                if (outliers > maxRowOutliers) return false
            }
        }
        return true
    }

    // Both left & right outer flanks are pure black (tolerating centered hardsubs in black bar)
    fun isFlanksBlackRow(y: Int): Boolean {
        var outliers = 0
        for (x in flx0 until flx1) {
            if (pixelLum(x, y) > blackThresh) {
                outliers++
                if (outliers > 1) return false
            }
        }
        for (x in frx0 until frx1) {
            if (pixelLum(x, y) > blackThresh) {
                outliers++
                if (outliers > 1) return false
            }
        }
        return true
    }

    fun hasLitHorizontalEdge(yStart: Int, yStep: Int): Boolean {
        var lit = 0
        var checked = 0
        for (k in 0..2) {
            val y = (yStart + k * yStep).coerceIn(0, h - 1)
            for (x in hx0 until hx1) {
                if (pixelLum(x, y) >= 26) lit++
                checked++
            }
        }
        return checked > 0 && (lit.toFloat() / checked.toFloat()) >= 0.28f
    }

    fun hasLitFlanksEdge(yStart: Int, yStep: Int): Boolean {
        var lit = 0
        var checked = 0
        for (k in 0..2) {
            val y = (yStart + k * yStep).coerceIn(0, h - 1)
            for (x in flx0 until flx1) {
                if (pixelLum(x, y) >= 26) lit++
                checked++
            }
            for (x in frx0 until frx1) {
                if (pixelLum(x, y) >= 26) lit++
                checked++
            }
        }
        return checked > 0 && (lit.toFloat() / checked.toFloat()) >= 0.28f
    }

    fun hasLitHorizontalBand(yFrom: Int, yToExclusive: Int): Boolean {
        var lit = 0
        var checked = 0
        val y0 = yFrom.coerceIn(0, h - 1)
        val y1 = yToExclusive.coerceIn(y0 + 1, h)
        for (y in y0 until y1) {
            for (x in hx0 until hx1) {
                if (pixelLum(x, y) >= 26) lit++
                checked++
            }
        }
        return checked > 0 && (lit.toFloat() / checked.toFloat()) >= 0.22f
    }

    val maxScanY = (h * 24) / 100
    var botStrict = 0
    while (botStrict < maxScanY && isBlackRow(botStrict)) botStrict++
    var topStrict = 0
    while (topStrict < maxScanY && isBlackRow(h - 1 - topStrict)) topStrict++
    var botFlanks = 0
    while (botFlanks < maxScanY && isFlanksBlackRow(botFlanks)) botFlanks++
    var topFlanks = 0
    while (topFlanks < maxScanY && isFlanksBlackRow(h - 1 - topFlanks)) topFlanks++

    val minRows = (h * 5 / 100).coerceAtLeast(3)
    val symTolY = (h * 3 / 100).coerceAtLeast(3)
    val vertFrac: Float
    if (topStrict >= minRows && botStrict >= minRows && kotlin.math.abs(topStrict - botStrict) <= symTolY) {
        // Strict symmetric letterbox bars: require lit picture boundaries immediately inside BOTH edges
        val botLit = hasLitHorizontalEdge(botStrict, 1)
        val topLit = hasLitHorizontalEdge(h - 1 - topStrict, -1)
        if (!botLit || !topLit) return null
        vertFrac = (minOf(topStrict, botStrict).toFloat() / h.toFloat()).coerceIn(0f, 0.22f)
    } else if (topStrict >= minRows && botFlanks >= minRows && kotlin.math.abs(topStrict - botFlanks) <= symTolY) {
        // Symmetric letterbox with centered embedded subtitle inside the bottom black bar
        val topLit = hasLitHorizontalEdge(h - 1 - topStrict, -1)
        val botLit = hasLitHorizontalEdge(botFlanks, 1) && hasLitFlanksEdge(botFlanks, 1)
        if (!topLit || !botLit) return null
        vertFrac = (minOf(topStrict, botFlanks).toFloat() / h.toFloat()).coerceIn(0f, 0.22f)
    } else if (botStrict >= minRows && topFlanks >= minRows && kotlin.math.abs(botStrict - topFlanks) <= symTolY) {
        // Symmetric letterbox with centered subtitle/overlay inside the top black bar
        val botLit = hasLitHorizontalEdge(botStrict, 1)
        val topLit = hasLitHorizontalEdge(h - 1 - topFlanks, -1) && hasLitFlanksEdge(h - 1 - topFlanks, -1)
        if (!botLit || !topLit) return null
        vertFrac = (minOf(botStrict, topFlanks).toFloat() / h.toFloat()).coerceIn(0f, 0.22f)
    } else if (topStrict >= minRows || botStrict >= minRows) {
        // Asymmetric dark top or dark bottom (e.g. night sky, dark floor, or heavy single-side subtitle): hold lock
        return null
    } else {
        // Candidate full-frame 16:9 / IMAX: require BOTH top AND bottom bands to hold real lit picture content
        if (!hasLitHorizontalBand(0, minRows) || !hasLitHorizontalBand(h - minRows, h)) {
            return null
        }
        vertFrac = 0f
    }

    // 3. Scan symmetric left/right pillarbox bars (only if not already letterboxed, to avoid windowbox false positives)
    var horizFrac = 0f
    if (vertFrac <= 0.005f) {
        val vy0 = (h * 15) / 100
        val vy1 = ((h * 85) / 100).coerceAtLeast(vy0 + 1)
        val vSpan = (vy1 - vy0).coerceAtLeast(1)
        val maxColOutliers = ((vSpan * 7 + 50) / 100).coerceIn(1, 8)
        fun isBlackCol(x: Int): Boolean {
            var outliers = 0
            for (y in vy0 until vy1) {
                if (pixelLum(x, y) > blackThresh) {
                    outliers++
                    if (outliers > maxColOutliers) return false
                }
            }
            return true
        }
        fun hasLitVerticalEdge(xStart: Int, xStep: Int): Boolean {
            var lit = 0
            var checked = 0
            for (k in 0..1) {
                val x = (xStart + k * xStep).coerceIn(0, w - 1)
                for (y in vy0 until vy1) {
                    if (pixelLum(x, y) >= 26) lit++
                    checked++
                }
            }
            return checked > 0 && (lit.toFloat() / checked.toFloat()) >= 0.28f
        }
        val maxScanX = (w * 26) / 100
        var leftCols = 0
        while (leftCols < maxScanX && isBlackCol(leftCols)) leftCols++
        var rightCols = 0
        while (rightCols < maxScanX && isBlackCol(w - 1 - rightCols)) rightCols++
        val minCols = (w * 7 / 100).coerceAtLeast(2)
        val symTolX = (w * 5 / 100).coerceAtLeast(2)
        if (leftCols >= minCols && rightCols >= minCols && kotlin.math.abs(leftCols - rightCols) <= symTolX) {
            val leftLit = hasLitVerticalEdge(leftCols, 1)
            val rightLit = hasLitVerticalEdge(w - 1 - rightCols, -1)
            if (!leftLit || !rightLit) return null
            horizFrac = (minOf(leftCols, rightCols).toFloat() / w.toFloat()).coerceIn(0f, 0.24f)
        } else if (leftCols >= minCols || rightCols >= minCols) {
            return null
        }
    }

    return DetectedBlackBars(left = horizFrac, top = vertFrac, right = horizFrac, bottom = vertFrac)
}

/** Extracts top/bottom/left/right/average edge colors from a tiny RGBA8 frame (OpenGL bottom-up row order). */
fun extractEdgePaletteFromRgba(
    rgba: ByteArray,
    w: Int,
    h: Int,
    cropTopFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
): EdgePalette {
    if (w < 4 || h < 4 || rgba.size < w * h * 4) return EdgePalette.Black

    fun avgRect(x0: Int, x1: Int, y0: Int, y1: Int): Rgb {
        var r = 0f
        var g = 0f
        var b = 0f
        var n = 0
        val cy0 = y0.coerceIn(0, h - 1)
        val cy1 = y1.coerceIn(cy0 + 1, h)
        for (y in cy0 until cy1) {
            for (x in x0 until x1) {
                val idx = (y * w + x) * 4
                r += (rgba[idx].toInt() and 0xFF) / 255f
                g += (rgba[idx + 1].toInt() and 0xFF) / 255f
                b += (rgba[idx + 2].toInt() and 0xFF) / 255f
                n++
            }
        }
        return if (n > 0) Rgb(r / n, g / n, b / n) else Rgb()
    }

    // OpenGL glReadPixels has y=0 at bottom, y=h-1 at top; restrict sampling inside active cropped band
    val botY = (h * cropBottomFrac.coerceIn(0f, 0.25f)).toInt()
    val topY = (h - (h * cropTopFrac.coerceIn(0f, 0.25f)).toInt()).coerceAtLeast(botY + 4)
    val band = ((topY - botY) / 6).coerceAtLeast(2)
    val bottom = avgRect(2, w - 2, botY, (botY + band).coerceAtMost(topY))
    val top = avgRect(2, w - 2, (topY - band).coerceAtLeast(botY), topY)
    val left = avgRect(0, 2, (botY + band).coerceAtMost(topY - 1), (topY - band).coerceAtLeast(botY + 1))
    val right = avgRect(w - 2, w, (botY + band).coerceAtMost(topY - 1), (topY - band).coerceAtLeast(botY + 1))
    val avg =
        Rgb(
            (top.r + bottom.r + left.r + right.r) * 0.25f,
            (top.g + bottom.g + left.g + right.g) * 0.25f,
            (top.b + bottom.b + left.b + right.b) * 0.25f,
        )
    return EdgePalette(top, bottom, left, right, avg)
}

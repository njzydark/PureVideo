package dev.njzy.purevideo.player.stereo

import android.content.Context
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGL14.EGL_ALPHA_SIZE
import android.opengl.EGL14.EGL_BLUE_SIZE
import android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION
import android.opengl.EGL14.EGL_DEFAULT_DISPLAY
import android.opengl.EGL14.EGL_EXTENSIONS
import android.opengl.EGL14.EGL_GREEN_SIZE
import android.opengl.EGL14.EGL_HEIGHT
import android.opengl.EGL14.EGL_NONE
import android.opengl.EGL14.EGL_NO_CONTEXT
import android.opengl.EGL14.EGL_NO_DISPLAY
import android.opengl.EGL14.EGL_NO_SURFACE
import android.opengl.EGL14.EGL_RED_SIZE
import android.opengl.EGL14.EGL_RENDERABLE_TYPE
import android.opengl.EGL14.EGL_SURFACE_TYPE
import android.opengl.EGL14.EGL_WIDTH
import android.opengl.EGL14.EGL_WINDOW_BIT
import android.opengl.EGL14.eglChooseConfig
import android.opengl.EGL14.eglCreateContext
import android.opengl.EGL14.eglCreateWindowSurface
import android.opengl.EGL14.eglDestroyContext
import android.opengl.EGL14.eglDestroySurface
import android.opengl.EGL14.eglGetConfigAttrib
import android.opengl.EGL14.eglGetDisplay
import android.opengl.EGL14.eglInitialize
import android.opengl.EGL14.eglMakeCurrent
import android.opengl.EGL14.eglQueryString
import android.opengl.EGL14.eglQuerySurface
import android.opengl.EGL14.eglSwapBuffers
import android.opengl.EGL14.eglTerminate
import android.opengl.EGLConfig
import android.opengl.EGLExt
import android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES
import android.opengl.GLES30.GL_BLEND
import android.opengl.GLES30.GL_CLAMP_TO_EDGE
import android.opengl.GLES30.GL_COLOR_ATTACHMENT0
import android.opengl.GLES30.GL_COLOR_BUFFER_BIT
import android.opengl.GLES30.GL_COMPILE_STATUS
import android.opengl.GLES30.GL_DEPTH_TEST
import android.opengl.GLES30.GL_FLOAT
import android.opengl.GLES30.GL_FRAGMENT_SHADER
import android.opengl.GLES30.GL_FRAMEBUFFER
import android.opengl.GLES30.GL_LINEAR
import android.opengl.GLES30.GL_LINK_STATUS
import android.opengl.GLES30.GL_RGBA
import android.opengl.GLES30.GL_RGBA8
import android.opengl.GLES30.GL_TEXTURE0
import android.opengl.GLES30.GL_TEXTURE_2D
import android.opengl.GLES30.GL_TEXTURE_MAG_FILTER
import android.opengl.GLES30.GL_TEXTURE_MIN_FILTER
import android.opengl.GLES30.GL_TEXTURE_WRAP_S
import android.opengl.GLES30.GL_TEXTURE_WRAP_T
import android.opengl.GLES30.GL_TRIANGLE_STRIP
import android.opengl.GLES30.GL_UNSIGNED_BYTE
import android.opengl.GLES30.GL_VERTEX_SHADER
import android.opengl.GLES30.glActiveTexture
import android.opengl.GLES30.glAttachShader
import android.opengl.GLES30.glBindFramebuffer
import android.opengl.GLES30.glBindTexture
import android.opengl.GLES30.glClear
import android.opengl.GLES30.glClearColor
import android.opengl.GLES30.glCompileShader
import android.opengl.GLES30.glCreateProgram
import android.opengl.GLES30.glCreateShader
import android.opengl.GLES30.glDeleteShader
import android.opengl.GLES30.glDisable
import android.opengl.GLES30.glDrawArrays
import android.opengl.GLES30.glEnableVertexAttribArray
import android.opengl.GLES30.glFramebufferTexture2D
import android.opengl.GLES30.glGenFramebuffers
import android.opengl.GLES30.glGenTextures
import android.opengl.GLES30.glGetAttribLocation
import android.opengl.GLES30.glGetProgramInfoLog
import android.opengl.GLES30.glGetProgramiv
import android.opengl.GLES30.glGetShaderInfoLog
import android.opengl.GLES30.glGetShaderiv
import android.opengl.GLES30.glGetUniformLocation
import android.opengl.GLES30.glLinkProgram
import android.opengl.GLES30.glReadPixels
import android.opengl.GLES30.glShaderSource
import android.opengl.GLES30.glTexImage2D
import android.opengl.GLES30.glTexParameteri
import android.opengl.GLES30.glUniform1f
import android.opengl.GLES30.glUniform1i
import android.opengl.GLES30.glUniform4f
import android.opengl.GLES30.glUniformMatrix4fv
import android.opengl.GLES30.glUseProgram
import android.opengl.GLES30.glVertexAttribPointer
import android.opengl.GLES30.glViewport
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.EdgePalette
import dev.njzy.purevideo.ui.Rgb
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import org.json.JSONObject

/**
 * PureVideo real-time 2D-to-3D processor backed by B3110's native Mono2Stereo pipeline.
 *
 * Data path:
 * ExoPlayer -> ImageReader(PRIVATE/HardwareBuffer) -> libmono2stereo_jni
 *   -> SurfaceTexture (native DIRECT_3D SBS) -> GLES3 HDR/feather/ambient post-process
 *   -> PICO SurfaceRenderTexture (SIDE_BY_SIDE).
 *
 * The native model handles depth and stereo synthesis. PureVideo keeps its HDR10 / HLG / Dolby
 * Vision color pipeline, feathered rounded edges and PhotonGlow ambient extraction on the GPU.
 */
class AiStereoProcessor(
    context: Context,
    private val output: Surface,
    videoW: Int,
    videoH: Int,
    initialAspect: Float = if (videoH > 0) videoW.toFloat() / videoH else 16f / 9f,
    initialStrength: Float = 0.50f,
    initialFeather: Float = 0f,
    initialCorner: Float = 0.046f,
    initialSampleAmbient: Boolean = false,
    initialToneMapTransfer: Int = ShaderTransfer.SDR,
    initialToneMapBt2020: Boolean = false,
    private val hdrPassthroughTransfer: Int = ShaderTransfer.SDR,
    initialHdrPassthroughBt2020: Boolean = true,
    private val useDolbyVisionBt2020Scrgb: Boolean = false,
    initialCropLeft: Float = 0f,
    initialCropTop: Float = 0f,
    initialCropRight: Float = 0f,
    initialCropBottom: Float = 0f,
    initialVideoFps: Float = 0f,
    private val onStats: ((AiStereoLiveStats) -> Unit)? = null,
    private val onAmbientPalette: ((EdgePalette) -> Unit)? = null,
    private val onAmbientField: ((AmbientField) -> Unit)? = null,
    private val onEglFormatResolved: ((String) -> Unit)? = null,
    private val onInitFailure: ((String) -> Unit)? = null,
    private val ready: (Surface?) -> Unit,
) : AutoCloseable {

    private val appContext = context.applicationContext
    private val decodePlan = resolveMono2StereoDecodePlan(videoW, videoH, initialVideoFps)
    private val decW = decodePlan?.inputWidth ?: 1
    private val decH = decodePlan?.inputHeight ?: 1
    private val sbsW = decodePlan?.outputWidth ?: 2
    private val sbsH = decodePlan?.outputHeight ?: 1
    private val expectsTenBitInput =
        initialToneMapTransfer == ShaderTransfer.PQ ||
            initialToneMapTransfer == ShaderTransfer.HLG ||
            hdrPassthroughTransfer == ShaderTransfer.PQ ||
            hdrPassthroughTransfer == ShaderTransfer.HLG ||
            useDolbyVisionBt2020Scrgb
    private val expectsHdrMetadata =
        expectsTenBitInput || initialToneMapTransfer != ShaderTransfer.SDR

    private val mainHandler = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private var glThread: HandlerThread? = null
    private var glHandler: Handler? = null
    private var readerThread: HandlerThread? = null
    private var readerHandler: Handler? = null
    @Volatile private var imageReader: ImageReader? = null
    @Volatile private var inputSurface: Surface? = null
    @Volatile private var sbsSurface: Surface? = null
    private var sbsTexture: SurfaceTexture? = null
    private var sessionAttached = false

    private var display = EGL_NO_DISPLAY
    private var eglContext = EGL_NO_CONTEXT
    private var windowSurface = EGL_NO_SURFACE
    private var redrawAction: (() -> Unit)? = null

    @Volatile private var strengthPref = initialStrength.coerceIn(0.10f, 1.0f)
    @Volatile private var featherNorm = initialFeather.coerceAtLeast(0f)
    @Volatile private var cornerNorm = initialCorner.coerceAtLeast(0f)
    @Volatile private var sampleAmbient = initialSampleAmbient
    @Volatile private var videoAspect =
        initialAspect.takeIf { it.isFinite() && it > 0.2f }
            ?: if (videoH > 0) videoW.toFloat() / videoH else 16f / 9f
    @Volatile private var toneMapTransfer = initialToneMapTransfer
    @Volatile private var toneMapBt2020 = initialToneMapBt2020
    @Volatile private var hdrPassthroughBt2020 = initialHdrPassthroughBt2020
    @Volatile private var cropLeftNorm = initialCropLeft.coerceIn(0f, 0.25f)
    @Volatile private var cropTopNorm = initialCropTop.coerceIn(0f, 0.25f)
    @Volatile private var cropRightNorm = initialCropRight.coerceIn(0f, 0.25f)
    @Volatile private var cropBottomNorm = initialCropBottom.coerceIn(0f, 0.25f)
    @Volatile private var sourceVideoFps =
        initialVideoFps.takeIf { it.isFinite() && it in 1f..120f } ?: 0f
    @Volatile private var detectedVideoFps = 0f
    @Volatile private var pendingSeek = false
    @Volatile private var hasFrame = false

    private val frameRateDetector = Mono2StereoFrameRateDetector()
    private val lastSubmittedIndex = AtomicInteger(0)
    @Volatile private var seekMinIndex = 0
    private val pendingFrames = ConcurrentHashMap<Int, PendingFrame>()
    private val statsLock = Any()
    private val lastStatsRef = AtomicReference<AiStereoLiveStats?>(null)
    private var statsWindowStartNs = 0L
    private var statsWindowFrames = 0
    private var smoothedLatencyMs = 0f
    private var liveFps = 0f
    private var lastStatsPostNs = 0L
    private var lastError: String? = null
    private var lastErrorCode = 0
    private var lastErrorLogMs = 0L

    @Volatile private var hdrMetaCopied = false
    private var hdrCopyAttempts = 0
    @Volatile private var cachedStaticHdr: JSONObject? = null

    private val imageTransformMethod: Method? by lazy {
        runCatching {
            Image::class.java.getDeclaredMethod("getTransform").apply { isAccessible = true }
        }.getOrNull()
    }

    private data class PendingFrame(
        val image: Image,
        val submittedAtNs: Long,
    )

    private val session =
        object : NativeMono2StereoSession {
            override val context: Context = appContext

            override fun onNativeProcessed(frameIdx: Int) {
                handleNativeProcessed(frameIdx)
            }
        }

    init {
        val plan = decodePlan
        if (plan == null) {
            Log.e(TAG, "Unsupported Mono2Stereo source size=${videoW}x${videoH} fps=$initialVideoFps")
            closed.set(true)
            failInit("当前视频分辨率不支持实时 2D 转 3D", ignoreClosed = true)
        } else {
            Log.i(
                TAG,
                "Native Mono2Stereo init source=${videoW}x${videoH} decode=${plan.inputWidth}x${plan.inputHeight} " +
                    "sbs=${plan.outputWidth}x${plan.outputHeight} fps=$initialVideoFps",
            )
            val gl = HandlerThread("PureVideoMono2StereoGL").apply { start() }
            glThread = gl
            val handler = Handler(gl.looper)
            glHandler = handler
            handler.post { initAndRunGl() }
        }
    }

    fun updateConfig(
        strength: Float,
        feather: Float,
        corner: Float,
        sampleAmbientColor: Boolean,
        aspect: Float,
        transfer: Int,
        bt2020: Boolean,
        cropLeft: Float,
        cropTop: Float,
        cropRight: Float,
        cropBottom: Float,
        videoFps: Float = sourceVideoFps,
    ) {
        val newStrength = strength.coerceIn(0.10f, 1.0f)
        val newFeather = feather.coerceAtLeast(0f)
        val newCorner = corner.coerceAtLeast(0f)
        val newCropLeft = cropLeft.coerceIn(0f, 0.25f)
        val newCropTop = cropTop.coerceIn(0f, 0.25f)
        val newCropRight = cropRight.coerceIn(0f, 0.25f)
        val newCropBottom = cropBottom.coerceIn(0f, 0.25f)
        val visualChanged =
            kotlin.math.abs(newFeather - featherNorm) > 1e-5f ||
                kotlin.math.abs(newCorner - cornerNorm) > 1e-5f ||
                sampleAmbient != sampleAmbientColor ||
                toneMapTransfer != transfer ||
                toneMapBt2020 != bt2020 ||
                (aspect.isFinite() && aspect > 0.2f && kotlin.math.abs(aspect - videoAspect) > 1e-5f) ||
                kotlin.math.abs(newCropLeft - cropLeftNorm) > 1e-5f ||
                kotlin.math.abs(newCropTop - cropTopNorm) > 1e-5f ||
                kotlin.math.abs(newCropRight - cropRightNorm) > 1e-5f ||
                kotlin.math.abs(newCropBottom - cropBottomNorm) > 1e-5f

        strengthPref = newStrength
        featherNorm = newFeather
        cornerNorm = newCorner
        sampleAmbient = sampleAmbientColor
        if (aspect.isFinite() && aspect > 0.2f) videoAspect = aspect
        toneMapTransfer = transfer
        toneMapBt2020 = bt2020
        cropLeftNorm = newCropLeft
        cropTopNorm = newCropTop
        cropRightNorm = newCropRight
        cropBottomNorm = newCropBottom
        val newFps = if (videoFps.isFinite() && videoFps in 0f..120f) videoFps else 0f
        if (kotlin.math.abs(newFps - sourceVideoFps) > 0.05f) {
            sourceVideoFps = newFps
            if (newFps <= 0f) {
                detectedVideoFps = 0f
                frameRateDetector.reset()
            }
        }
        if (visualChanged && !closed.get() && hasFrame) {
            glHandler?.post {
                if (!closed.get()) redrawAction?.invoke()
            }
        }
    }

    fun invalidateDepth() {
        if (closed.get()) return
        pendingSeek = true
        seekMinIndex = max(lastSubmittedIndex.get() - 2, 0)
        NativeMono2StereoRuntime.resetQueue()
        val cleared = drainPendingImages()
        Log.i(TAG, "Invalidate seek: minIdx=$seekMinIndex clearedPending=$cleared")
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        redrawAction = null
        // Stop accepting new frames first; keep ImageReader open until native unregisterSession()
        // drains its internal C++ queue so HardwareBuffers are never invalidated in-flight.
        imageReader?.let { reader ->
            runCatching { reader.setOnImageAvailableListener(null, null) }
        }

        val gHandler = glHandler
        if (gHandler != null) {
            gHandler.post { cleanupOnGlThread() }
        } else {
            if (sessionAttached) {
                sessionAttached = false
                NativeMono2StereoRuntime.unregisterSession(session)
            }
            closeInputPipeline()
        }
    }

    private fun closeInputPipeline() {
        val rHandler = readerHandler
        val rThread = readerThread
        val closeReader = {
            drainPendingImages()
            val reader = imageReader
            imageReader = null
            runCatching { reader?.close() }
            val input = inputSurface
            inputSurface = null
            runCatching { input?.release() }
            rThread?.quitSafely()
            Unit
        }
        if (rHandler != null && rThread?.isAlive == true) {
            rHandler.post(closeReader)
        } else {
            closeReader()
        }
    }

    private fun cleanupOnGlThread() {
        runCatching { sbsTexture?.setOnFrameAvailableListener(null) }
        if (sessionAttached) {
            sessionAttached = false
            NativeMono2StereoRuntime.unregisterSession(session)
        }
        closeInputPipeline()
        runCatching { sbsSurface?.release() }
        runCatching { sbsTexture?.release() }
        sbsSurface = null
        sbsTexture = null
        if (display != EGL_NO_DISPLAY) {
            runCatching { eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT) }
            if (windowSurface != EGL_NO_SURFACE) {
                runCatching { eglDestroySurface(display, windowSurface) }
            }
            if (eglContext != EGL_NO_CONTEXT) {
                runCatching { eglDestroyContext(display, eglContext) }
            }
            runCatching { eglTerminate(display) }
        }
        display = EGL_NO_DISPLAY
        eglContext = EGL_NO_CONTEXT
        windowSurface = EGL_NO_SURFACE
        glThread?.quitSafely()
    }

    private fun drainPendingImages(): Int {
        var count = 0
        for (key in pendingFrames.keys.toList()) {
            val frame = pendingFrames.remove(key) ?: continue
            runCatching { frame.image.close() }
            count++
        }
        return count
    }

    private fun negotiateEgl(dpy: android.opengl.EGLDisplay): Boolean {
        val eglExts = eglQueryString(dpy, EGL_EXTENSIONS).orEmpty()
        val hasFloatExt = eglExts.contains("EGL_EXT_pixel_format_float")
        val hasScrgbExt = eglExts.contains("EGL_EXT_gl_colorspace_scrgb_linear")
        val eglColorComponentTypeExt = 0x3339
        val eglColorComponentTypeFloatExt = 0x333B
        val eglGlColorSpaceKhr = 0x309D
        val eglScrgbLinear = 0x3350
        val eglNativeVisualId = 0x302E

        fun cfgAttr(cfg: EGLConfig, attr: Int): Int {
            val v = IntArray(1)
            return if (eglGetConfigAttrib(dpy, cfg, attr, v, 0)) v[0] else 0
        }

        fun logCfg(label: String, cfg: EGLConfig, colorSpace: Int) {
            Log.i(
                TAG,
                "Mono2Stereo EGL config $label rgba=" +
                    "${cfgAttr(cfg, EGL_RED_SIZE)}/${cfgAttr(cfg, EGL_GREEN_SIZE)}/" +
                    "${cfgAttr(cfg, EGL_BLUE_SIZE)}/${cfgAttr(cfg, EGL_ALPHA_SIZE)} " +
                    "compType=0x${Integer.toHexString(cfgAttr(cfg, eglColorComponentTypeExt))} " +
                    "visual=0x${Integer.toHexString(cfgAttr(cfg, eglNativeVisualId))} " +
                    "colorspace=0x${Integer.toHexString(colorSpace)}",
            )
        }

        var negotiatedCfg: EGLConfig? = null
        var negotiatedColorSpace = 0

        fun tryNegotiate(attrs: IntArray, colorSpaceVal: Int, validate: (EGLConfig) -> Boolean): Boolean {
            val cfgs = arrayOfNulls<EGLConfig>(16)
            val num = IntArray(1)
            if (!eglChooseConfig(dpy, attrs, 0, cfgs, 0, cfgs.size, num, 0) || num[0] <= 0) return false
            for (i in 0 until num[0]) {
                val cfg = cfgs[i] ?: continue
                if (!validate(cfg)) continue
                val ctx =
                    eglCreateContext(
                        dpy,
                        cfg,
                        EGL_NO_CONTEXT,
                        intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE),
                        0,
                    )
                if (ctx == EGL_NO_CONTEXT) continue
                val winAttrs =
                    if (colorSpaceVal != 0) intArrayOf(eglGlColorSpaceKhr, colorSpaceVal, EGL_NONE)
                    else intArrayOf(EGL_NONE)
                val win = eglCreateWindowSurface(dpy, cfg, output, winAttrs, 0)
                if (win == EGL_NO_SURFACE) {
                    eglDestroyContext(dpy, ctx)
                    continue
                }
                eglContext = ctx
                windowSurface = win
                negotiatedCfg = cfg
                negotiatedColorSpace = colorSpaceVal
                return true
            }
            return false
        }

        val wantHdrScrgb =
            (hdrPassthroughTransfer != ShaderTransfer.SDR || useDolbyVisionBt2020Scrgb) &&
                hasFloatExt &&
                hasScrgbExt

        if (wantHdrScrgb) {
            val fp16Attrs =
                intArrayOf(
                    EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                    EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                    EGL_RED_SIZE, 16,
                    EGL_GREEN_SIZE, 16,
                    EGL_BLUE_SIZE, 16,
                    EGL_ALPHA_SIZE, 16,
                    eglColorComponentTypeExt, eglColorComponentTypeFloatExt,
                    EGL_NONE,
                )
            val ok =
                tryNegotiate(fp16Attrs, eglScrgbLinear) { cfg ->
                    cfgAttr(cfg, EGL_RED_SIZE) == 16 &&
                        cfgAttr(cfg, eglColorComponentTypeExt) == eglColorComponentTypeFloatExt
                }
            if (ok) {
                negotiatedCfg?.let { cfg -> logCfg("RGBA16F scRGB", cfg, negotiatedColorSpace) }
                Log.i(
                    TAG,
                    "Mono2Stereo EGL ready: RGBA16F scRGB hdrPass=$hdrPassthroughTransfer dvScrgb=$useDolbyVisionBt2020Scrgb",
                )
                onEglFormatResolved?.invoke(
                    if (useDolbyVisionBt2020Scrgb) "DV_RGBA16F_SC_RGB" else "RGBA16F_SC_RGB"
                )
                return true
            }
            Log.w(TAG, "RGBA16F scRGB EGL config unavailable; falling back to SDR surface")
        }

        val sdrAttrs =
            intArrayOf(
                EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
                EGL_RED_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_BLUE_SIZE, 8,
                EGL_ALPHA_SIZE, 8,
                EGL_NONE,
            )
        check(tryNegotiate(sdrAttrs, 0) { true }) {
            "Failed to negotiate ES3 EGLConfig"
        }
        negotiatedCfg?.let { cfg -> logCfg("RGBA8 SDR", cfg, negotiatedColorSpace) }
        Log.i(TAG, "Mono2Stereo EGL ready: RGBA8 SDR")
        onEglFormatResolved?.invoke("RGBA8_SDR")
        return false
    }

    private fun initAndRunGl() {
        if (closed.get()) return
        try {
            val dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY)
            check(dpy != EGL_NO_DISPLAY && eglInitialize(dpy, IntArray(1), 0, IntArray(1), 0)) {
                "eglInitialize failed"
            }
            display = dpy
            val useScrgbHdr = negotiateEgl(dpy)
            check(eglMakeCurrent(dpy, windowSurface, windowSurface, eglContext)) { "eglMakeCurrent failed" }

            val postProgram = linkProgram(QUAD_VERTEX_SHADER, POSTPROCESS_FRAGMENT_SHADER)
            val ambientProgram = linkProgram(QUAD_VERTEX_SHADER, AMBIENT_FRAGMENT_SHADER)

            val quadBuf =
                ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                    put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
                    rewind()
                }

            val texIds = IntArray(1)
            glGenTextures(1, texIds, 0)
            val extTex = texIds[0]
            glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)

            val ambientW = AmbientField.GRID_W
            val ambientH = AmbientField.GRID_H
            val ambientTexIds = IntArray(1)
            val ambientFboIds = IntArray(1)
            glGenTextures(1, ambientTexIds, 0)
            glBindTexture(GL_TEXTURE_2D, ambientTexIds[0])
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE)
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, ambientW, ambientH, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glGenFramebuffers(1, ambientFboIds, 0)
            glBindFramebuffer(GL_FRAMEBUFFER, ambientFboIds[0])
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, ambientTexIds[0], 0)
            glBindFramebuffer(GL_FRAMEBUFFER, 0)

            val ambientBuf = ByteBuffer.allocateDirect(ambientW * ambientH * 4).order(ByteOrder.nativeOrder())
            val ambientBytes = ByteArray(ambientW * ambientH * 4)

            val locPostVideo = glGetUniformLocation(postProgram, "uVideo")
            val locPostMatrix = glGetUniformLocation(postProgram, "uMatrix")
            val locPostFeather = glGetUniformLocation(postProgram, "uFeather")
            val locPostCorner = glGetUniformLocation(postProgram, "uCorner")
            val locPostAspect = glGetUniformLocation(postProgram, "uAspect")
            val locPostTransfer = glGetUniformLocation(postProgram, "uTransfer")
            val locPostBt2020 = glGetUniformLocation(postProgram, "uBt2020")
            val locPostHdrLinear = glGetUniformLocation(postProgram, "uHdrLinearMode")
            val locPostCrop = glGetUniformLocation(postProgram, "uCrop")
            val locPostPos = glGetAttribLocation(postProgram, "aPos")

            val locAmbVideo = glGetUniformLocation(ambientProgram, "uVideo")
            val locAmbMatrix = glGetUniformLocation(ambientProgram, "uMatrix")
            val locAmbTransfer = glGetUniformLocation(ambientProgram, "uTransfer")
            val locAmbBt2020 = glGetUniformLocation(ambientProgram, "uBt2020")
            val locAmbCrop = glGetUniformLocation(ambientProgram, "uCrop")
            val locAmbPos = glGetAttribLocation(ambientProgram, "aPos")

            val st = SurfaceTexture(extTex)
            sbsTexture = st
            st.setDefaultBufferSize(sbsW.coerceAtLeast(2), sbsH.coerceAtLeast(1))
            applySurfaceTextureBufferFormat(
                st,
                if (expectsTenBitInput) PixelFormat.RGBA_1010102 else PixelFormat.RGBA_8888,
            )
            val nativeOutSurface = Surface(st)
            sbsSurface = nativeOutSurface

            val setupRc = NativeMono2StereoRuntime.registerSession(session, nativeOutSurface, sbsW, sbsH)
            if (setupRc != 0) {
                Log.e(TAG, "Native setupSurface failed rc=$setupRc")
                sbsSurface = null
                sbsTexture = null
                runCatching { nativeOutSurface.release() }
                runCatching { st.release() }
                failInit(describeNativeInitFailure(setupRc))
                return
            }
            sessionAttached = true

            val rt = HandlerThread("PureVideoMono2StereoInput").apply { start() }
            readerThread = rt
            val rh = Handler(rt.looper)
            readerHandler = rh
            val reader = ImageReader.newInstance(decW, decH, PIXEL_FORMAT_PRIVATE, 8, 256L)
            imageReader = reader
            inputSurface = reader.surface
            reader.setOnImageAvailableListener({ r -> onImageAvailable(r) }, rh)

            val stMatrix = FloatArray(16)
            val surfDims = IntArray(2)
            var loggedFirstFrame = false
            var lastAmbientMs = 0L
            var lastDiagLogMs = 0L
            var emaGlMs = 1.0f

            fun drawQuad(locPos: Int) {
                glEnableVertexAttribArray(locPos)
                glVertexAttribPointer(locPos, 2, GL_FLOAT, false, 0, quadBuf)
                glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
            }

            fun renderCurrent(forceAmbient: Boolean, timestampNs: Long) {
                if (closed.get() || display == EGL_NO_DISPLAY) return
                val renderStartNs = SystemClock.elapsedRealtimeNanos()
                eglQuerySurface(display, windowSurface, EGL_WIDTH, surfDims, 0)
                eglQuerySurface(display, windowSurface, EGL_HEIGHT, surfDims, 1)
                val outW = max(2, surfDims[0])
                val outH = max(2, surfDims[1])

                val hdrLinearMode =
                    if (useScrgbHdr) {
                        when {
                            hdrPassthroughTransfer == ShaderTransfer.PQ -> 1
                            hdrPassthroughTransfer == ShaderTransfer.HLG -> 2
                            useDolbyVisionBt2020Scrgb -> 3
                            else -> 0
                        }
                    } else {
                        0
                    }
                val displayTransfer =
                    if (!useScrgbHdr && useDolbyVisionBt2020Scrgb) SHADER_TRANSFER_DV_SDR else toneMapTransfer
                val displayBt2020 =
                    when (hdrLinearMode) {
                        1, 2 -> hdrPassthroughBt2020
                        3 -> true
                        else -> toneMapBt2020
                    }

                glBindFramebuffer(GL_FRAMEBUFFER, 0)
                glViewport(0, 0, outW, outH)
                glDisable(GL_BLEND)
                glDisable(GL_DEPTH_TEST)
                glClearColor(0f, 0f, 0f, 0f)
                glClear(GL_COLOR_BUFFER_BIT)
                glUseProgram(postProgram)
                glActiveTexture(GL_TEXTURE0)
                glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
                glUniform1i(locPostVideo, 0)
                glUniformMatrix4fv(locPostMatrix, 1, false, stMatrix, 0)
                glUniform1f(locPostFeather, featherNorm)
                glUniform1f(locPostCorner, cornerNorm)
                glUniform1f(locPostAspect, videoAspect)
                glUniform1i(locPostTransfer, displayTransfer)
                glUniform1i(locPostBt2020, if (displayBt2020) 1 else 0)
                glUniform1i(locPostHdrLinear, hdrLinearMode)
                glUniform4f(locPostCrop, cropLeftNorm, cropTopNorm, cropRightNorm, cropBottomNorm)
                drawQuad(locPostPos)

                if (timestampNs > 0L) {
                    EGLExt.eglPresentationTimeANDROID(display, windowSurface, timestampNs)
                }
                eglSwapBuffers(display, windowSurface)

                val nowMs = SystemClock.elapsedRealtime()
                if (sampleAmbient && (forceAmbient || lastAmbientMs == 0L || nowMs - lastAmbientMs >= 65L)) {
                    lastAmbientMs = nowMs
                    val ambientTransfer =
                        when (hdrLinearMode) {
                            1 -> ShaderTransfer.PQ
                            2 -> ShaderTransfer.HLG
                            3 -> SHADER_TRANSFER_DV_SDR
                            else -> displayTransfer
                        }
                    val ambientBt2020 =
                        when (hdrLinearMode) {
                            1, 2 -> hdrPassthroughBt2020
                            3 -> true
                            else -> displayBt2020
                        }
                    glBindFramebuffer(GL_FRAMEBUFFER, ambientFboIds[0])
                    glViewport(0, 0, ambientW, ambientH)
                    glUseProgram(ambientProgram)
                    glActiveTexture(GL_TEXTURE0)
                    glBindTexture(GL_TEXTURE_EXTERNAL_OES, extTex)
                    glUniform1i(locAmbVideo, 0)
                    glUniformMatrix4fv(locAmbMatrix, 1, false, stMatrix, 0)
                    glUniform1i(locAmbTransfer, ambientTransfer)
                    glUniform1i(locAmbBt2020, if (ambientBt2020) 1 else 0)
                    glUniform4f(locAmbCrop, cropLeftNorm, cropTopNorm, cropRightNorm, cropBottomNorm)
                    drawQuad(locAmbPos)
                    ambientBuf.rewind()
                    glReadPixels(0, 0, ambientW, ambientH, GL_RGBA, GL_UNSIGNED_BYTE, ambientBuf)
                    glBindFramebuffer(GL_FRAMEBUFFER, 0)
                    ambientBuf.rewind()
                    ambientBuf.get(ambientBytes)
                    emitAmbientFromRgbaBytes(ambientBytes, ambientW, ambientH)
                }

                val glMs = (SystemClock.elapsedRealtimeNanos() - renderStartNs) / 1e6f
                emaGlMs = emaGlMs * 0.85f + glMs * 0.15f
                if (nowMs - lastDiagLogMs >= 3000L) {
                    lastDiagLogMs = nowMs
                    val s = lastStatsRef.get()
                    Log.i(
                        TAG,
                        "Mono2Stereo frame out=${outW}x${outH} sbs=${sbsW}x${sbsH} gl=${"%.1f".format(emaGlMs)}ms " +
                            "nativeFps=${"%.1f".format(s?.depthFps ?: 0f)} nativeMs=${"%.1f".format(s?.avgInferMs ?: 0f)} " +
                            "hdrMode=$hdrLinearMode transfer=$displayTransfer bt2020=$displayBt2020 feather=$featherNorm",
                    )
                }
            }

            st.setOnFrameAvailableListener(
                { tex ->
                    if (closed.get() || display == EGL_NO_DISPLAY) return@setOnFrameAvailableListener
                    runCatching {
                        tex.updateTexImage()
                        tex.getTransformMatrix(stMatrix)
                        val ds = runCatching { tex.dataSpace }.getOrDefault(0)
                        if (!loggedFirstFrame) {
                            loggedFirstFrame = true
                            val dsTransfer = runCatching { DataSpace.getTransfer(ds) }.getOrDefault(0)
                            val dsStandard = runCatching { DataSpace.getStandard(ds) }.getOrDefault(0)
                            Log.i(
                                TAG,
                                "Mono2Stereo first SBS frame dataSpace=0x${Integer.toHexString(ds)} " +
                                    "transfer=0x${Integer.toHexString(dsTransfer)} standard=0x${Integer.toHexString(dsStandard)} " +
                                    "scRGB=$useScrgbHdr hdrPass=$hdrPassthroughTransfer toneMap=$toneMapTransfer dv=$useDolbyVisionBt2020Scrgb",
                            )
                        }
                        hasFrame = true
                        renderCurrent(forceAmbient = false, timestampNs = tex.timestamp)
                    }.onFailure { err ->
                        Log.w(TAG, "Mono2Stereo GL frame render failed: ${err.message}")
                    }
                },
                glHandler,
            )

            redrawAction = {
                if (!closed.get() && display != EGL_NO_DISPLAY) {
                    renderCurrent(forceAmbient = true, timestampNs = 0L)
                }
            }

            postStats(force = true)
            mainHandler.post {
                if (!closed.get()) {
                    ready(reader.surface)
                }
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Mono2Stereo GL init failed", t)
            if (sessionAttached) {
                sessionAttached = false
                NativeMono2StereoRuntime.unregisterSession(session)
            }
            failInit("2D 转 3D 渲染初始化失败")
        }
    }

    private fun describeNativeInitFailure(code: Int): String =
        when (code) {
            -1001 -> "未找到可用的系统 Mono2Stereo 模型"
            -1002 -> "系统 2D 转 3D 原生库初始化失败"
            -1003 -> "系统 2D 转 3D 输出画布初始化失败"
            else -> "系统 2D 转 3D 管线启动失败（$code）"
        }

    private fun failInit(reason: String, ignoreClosed: Boolean = false) {
        synchronized(statsLock) { lastError = reason }
        Log.e(TAG, "Mono2Stereo init failed: $reason")
        mainHandler.post {
            if (!ignoreClosed && closed.get()) return@post
            onInitFailure?.invoke(reason)
            ready(null)
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        if (closed.get()) return
        val image =
            try {
                reader.acquireLatestImage()
            } catch (t: Throwable) {
                Log.w(TAG, "acquireLatestImage failed: ${t.message}")
                null
            } ?: return
        var keepImage = false
        var submittedFrameIdx = -1
        try {
            if (closed.get()) return
            val hardwareBuffer = runCatching { image.hardwareBuffer }.getOrNull()
            if (hardwareBuffer == null || hardwareBuffer.isClosed) {
                Log.w(TAG, "Input Image has no valid HardwareBuffer")
                return
            }
            val timestampNs = runCatching { image.timestamp }.getOrDefault(0L)
            val cropRect = runCatching { image.cropRect }.getOrNull()
            val imageDataSpace = runCatching { image.dataSpace }.getOrDefault(0)
            val transform =
                imageTransformMethod?.let { m ->
                    runCatching { (m.invoke(image) as? Int) }.getOrNull()
                }

            val surface = inputSurface
            if (expectsHdrMetadata && surface != null) syncHdrSurfaceMetadata(surface)

            val (metadataFps, fpsSource) = resolveFrameRateMetadata(timestampNs)
            val algorithmFps = resolveMono2StereoAlgorithmFrameRate(metadataFps ?: 30f, fpsSource)
            val transferHint =
                if (hdrPassthroughTransfer != ShaderTransfer.SDR) hdrPassthroughTransfer else toneMapTransfer
            val bt2020Hint =
                if (hdrPassthroughTransfer != ShaderTransfer.SDR) hdrPassthroughBt2020 else toneMapBt2020
            val metadataJson =
                buildMono2StereoMetadataJson(
                    timestampNs = timestampNs,
                    cropRect = cropRect,
                    dataSpace = imageDataSpace,
                    transform = transform,
                    sourceFps = metadataFps,
                    sourceFpsSource = fpsSource,
                    inputTransferHint = transferHint,
                    inputBt2020Hint = bt2020Hint,
                    staticHdrMetadata = cachedStaticHdr,
                )

            val frameIdx = NativeMono2StereoRuntime.nextFrameIndex()
            val seek = if (pendingSeek) {
                pendingSeek = false
                1
            } else {
                0
            }
            val minIdx = if (seek == 1) seekMinIndex else 0
            val pending = PendingFrame(image = image, submittedAtNs = SystemClock.elapsedRealtimeNanos())
            pendingFrames[frameIdx] = pending
            submittedFrameIdx = frameIdx
            keepImage = true
            val rc =
                NativeMono2StereoRuntime.submit(
                    session = session,
                    frameIdx = frameIdx,
                    width = runCatching { image.width }.getOrDefault(decW),
                    height = runCatching { image.height }.getOrDefault(decH),
                    stereoMode = resolveNativeStereoMode(strengthPref),
                    seek = seek,
                    minFrameIdx = minIdx,
                    algorithmFrameRate = algorithmFps,
                    inputBuffer = hardwareBuffer,
                    metadataJson = metadataJson,
                )
            if (rc < 0) {
                // Only close here if we still own the entry (avoid double-close if callback already removed it)
                if (pendingFrames.remove(frameIdx) != null) {
                    keepImage = false
                }
                recordNativeError(rc)
            } else {
                lastSubmittedIndex.set(frameIdx)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Mono2Stereo input frame failed: ${t.message}")
            if (keepImage && submittedFrameIdx >= 0 && pendingFrames.remove(submittedFrameIdx) != null) {
                keepImage = false
            }
        } finally {
            if (!keepImage) runCatching { image.close() }
        }
    }

    private fun resolveFrameRateMetadata(timestampNs: Long): Pair<Float?, Mono2StereoFrameRateSource> {
        val configured = sourceVideoFps
        if (configured.isFinite() && configured > 0f) {
            return configured to Mono2StereoFrameRateSource.DECODER_TRACK
        }
        val detected = detectedVideoFps.takeIf { it > 0f } ?: frameRateDetector.addTimestamp(timestampNs)
        if (detected != null && detected > 0f) {
            detectedVideoFps = detected
            return detected to Mono2StereoFrameRateSource.TIMESTAMP_STATISTICS
        }
        return null to Mono2StereoFrameRateSource.UNKNOWN
    }

    private fun syncHdrSurfaceMetadata(source: Surface) {
        if (!hdrMetaCopied && hdrCopyAttempts < 90) {
            hdrCopyAttempts++
            if (SpaceSurfaceHdrMetadataReader.copyHdrMetaToSurface(source, output)) {
                hdrMetaCopied = true
                Log.i(TAG, "Copied SpaceSurface HDR metadata to final output")
            }
        }
        if (cachedStaticHdr == null) {
            cachedStaticHdr = SpaceSurfaceHdrMetadataReader.read(source)
            if (cachedStaticHdr != null) {
                Log.i(TAG, "Read static HDR metadata: $cachedStaticHdr")
            }
        }
    }

    private fun applySurfaceTextureBufferFormat(st: SurfaceTexture, format: Int) {
        runCatching {
            val method =
                SurfaceTexture::class.java.getDeclaredMethod(
                    "setDefaultBufferFormat",
                    Int::class.javaPrimitiveType,
                )
            method.isAccessible = true
            method.invoke(st, format)
        }.onFailure { err ->
            Log.w(TAG, "SurfaceTexture.setDefaultBufferFormat($format) unavailable: ${err.message}")
        }
    }

    private fun handleNativeProcessed(frameIdx: Int) {
        val pending = pendingFrames.remove(frameIdx) ?: return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val latencyMs = ((nowNs - pending.submittedAtNs) / 1e6f).coerceAtLeast(0f)
        runCatching { pending.image.close() }
        var shouldPost = false
        var clearedError = false
        synchronized(statsLock) {
            if (lastError != null) {
                lastError = null
                lastErrorCode = 0
                clearedError = true
            }
            smoothedLatencyMs =
                if (smoothedLatencyMs <= 0f) latencyMs else smoothedLatencyMs * 0.85f + latencyMs * 0.15f
            if (statsWindowStartNs == 0L) statsWindowStartNs = nowNs
            statsWindowFrames++
            val elapsedNs = nowNs - statsWindowStartNs
            if (elapsedNs >= 100_000_000L) {
                liveFps = statsWindowFrames * 1_000_000_000f / elapsedNs
            }
            if (elapsedNs >= 500_000_000L) {
                statsWindowStartNs = nowNs
                statsWindowFrames = 0
            }
            shouldPost = clearedError || (nowNs - lastStatsPostNs >= 250_000_000L)
        }
        if (shouldPost) postStats(force = clearedError)
    }

    private fun recordNativeError(code: Int) {
        val nowMs = SystemClock.elapsedRealtime()
        val label =
            when (code) {
                -2 -> "帧率过高，系统已丢帧"
                -3 -> "输入分辨率过高"
                -4 -> "2K 输入帧率过高"
                -5 -> "4K 输入帧率过高"
                else -> "原生管线提交失败（$code）"
            }
        if (code != lastErrorCode || nowMs - lastErrorLogMs >= 2000L) {
            lastErrorCode = code
            lastErrorLogMs = nowMs
            Log.e(TAG, "Mono2Stereo submit error code=$code: $label")
        }
        synchronized(statsLock) {
            lastError = label
        }
        postStats(force = true)
    }

    private fun postStats(force: Boolean) {
        if (closed.get()) return
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val stats =
            synchronized(statsLock) {
                if (!force && lastStatsRef.get() != null && nowNs - lastStatsPostNs < 250_000_000L) {
                    return
                }
                lastStatsPostNs = nowNs
                AiStereoLiveStats(
                    backendLabel = "Mono2Stereo 原生",
                    activeWidth = decW,
                    activeHeight = decH,
                    avgInferMs = smoothedLatencyMs,
                    depthFps = liveFps,
                    error = lastError,
                )
            }
        lastStatsRef.set(stats)
        mainHandler.post {
            if (!closed.get()) onStats?.invoke(stats)
        }
    }

    private fun emitAmbientFromRgbaBytes(rgba: ByteArray, w: Int, h: Int) {
        val cols = AmbientField.GRID_W
        val rows = AmbientField.GRID_H
        val rgbFlat = FloatArray(AmbientField.FLOAT_COUNT)
        var sumR = 0f
        var sumG = 0f
        var sumB = 0f
        val inv255 = 1f / 255f
        for (ry in 0 until rows) {
            val py = ((ry + 0.5f) / rows * h).toInt().coerceIn(0, h - 1)
            for (cx in 0 until cols) {
                val px = ((cx + 0.5f) / cols * w).toInt().coerceIn(0, w - 1)
                val off = (py * w + px) * 4
                val r = (rgba[off].toInt() and 0xFF) * inv255
                val g = (rgba[off + 1].toInt() and 0xFF) * inv255
                val b = (rgba[off + 2].toInt() and 0xFF) * inv255
                val dst = (ry * cols + cx) * 3
                rgbFlat[dst] = r
                rgbFlat[dst + 1] = g
                rgbFlat[dst + 2] = b
                sumR += r
                sumG += g
                sumB += b
            }
        }
        fun cellAt(row: Int, col: Int): Rgb {
            val idx = (row * cols + col) * 3
            return Rgb(rgbFlat[idx], rgbFlat[idx + 1], rgbFlat[idx + 2])
        }
        val n = (rows * cols).toFloat()
        val avg = Rgb(sumR / n, sumG / n, sumB / n)
        onAmbientPalette?.invoke(
            EdgePalette(
                top = cellAt(0, cols / 2),
                bottom = cellAt(rows - 1, cols / 2),
                left = cellAt(rows / 2, 0),
                right = cellAt(rows / 2, cols - 1),
                average = avg,
            ),
        )
        onAmbientField?.invoke(AmbientField(rgb = rgbFlat, average = avg))
    }

    private fun linkProgram(vsSrc: String, fsSrc: String): Int {
        fun compile(type: Int, src: String): Int {
            val s = glCreateShader(type)
            glShaderSource(s, src)
            glCompileShader(s)
            val ok = IntArray(1)
            glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader compile failed: ${glGetShaderInfoLog(s)}" }
            return s
        }
        val vs = compile(GL_VERTEX_SHADER, vsSrc)
        val fs = compile(GL_FRAGMENT_SHADER, fsSrc)
        val prog = glCreateProgram()
        glAttachShader(prog, vs)
        glAttachShader(prog, fs)
        glLinkProgram(prog)
        glDeleteShader(vs)
        glDeleteShader(fs)
        val ok = IntArray(1)
        glGetProgramiv(prog, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "Program link failed: ${glGetProgramInfoLog(prog)}" }
        return prog
    }

    companion object {
        private const val TAG = "PureVideoMono2Stereo"
        private const val SHADER_TRANSFER_DV_SDR = 4
        private const val PIXEL_FORMAT_PRIVATE = 34

        internal fun resolveNativeStereoMode(strength: Float): Float =
            when {
                strength < 0.36f -> 1f
                strength < 0.72f -> 2f
                else -> 3f
            }

        private const val QUAD_VERTEX_SHADER = """#version 300 es
            in vec2 aPos;
            out vec2 vUv;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vUv = aPos * 0.5 + 0.5;
            }
        """

        private const val GLSL_COLOR_MATH = """
            const float PQ_M1 = 0.1593017578125;
            const float PQ_M2 = 78.84375;
            const float PQ_C1 = 0.8359375;
            const float PQ_C2 = 18.8515625;
            const float PQ_C3 = 18.6875;

            vec3 pqToLinearNits(vec3 c) {
                vec3 v = clamp(c, 0.0, 1.0);
                vec3 p = pow(v, vec3(1.0 / PQ_M2));
                vec3 num = max(p - vec3(PQ_C1), vec3(0.0));
                vec3 den = max(vec3(PQ_C2) - PQ_C3 * p, vec3(1e-6));
                return pow(num / den, vec3(1.0 / PQ_M1)) * 10000.0;
            }
            float nitsToPqScalar(float nits) {
                float y = pow(clamp(nits / 10000.0, 0.0, 1.0), PQ_M1);
                return pow((PQ_C1 + PQ_C2 * y) / (1.0 + PQ_C3 * y), PQ_M2);
            }
            float pqToNitsScalar(float pq) {
                float p = pow(clamp(pq, 0.0, 1.0), 1.0 / PQ_M2);
                float num = max(p - PQ_C1, 0.0);
                float den = max(PQ_C2 - PQ_C3 * p, 1e-6);
                return pow(num / den, 1.0 / PQ_M1) * 10000.0;
            }
            float bt2390EetfScalar(float e, float srcPeak, float dstPeak) {
                float maxLum = nitsToPqScalar(srcPeak);
                float maxTarget = nitsToPqScalar(dstPeak) / max(maxLum, 1e-5);
                float e1 = clamp(e / max(maxLum, 1e-5), 0.0, 1.0);
                float ks = 1.5 * maxTarget - 0.5;
                if (e1 < ks) return e1 * maxLum;
                float t = clamp((e1 - ks) / max(1.0 - ks, 1e-5), 0.0, 1.0);
                float t2 = t * t;
                float t3 = t2 * t;
                float p = (2.0 * t3 - 3.0 * t2 + 1.0) * ks + (t3 - 2.0 * t2 + t) * (1.0 - ks) + (-2.0 * t3 + 3.0 * t2) * maxTarget;
                return p * maxLum;
            }
            vec3 hlgToLinearNits(vec3 c) {
                vec3 v = clamp(c, 0.0, 1.0);
                vec3 scene = mix(v * v / 3.0, (exp((v - 0.55991073) / 0.17883277) + 0.28466892) / 12.0, step(vec3(0.5), v));
                return 1000.0 * scene * pow(max(dot(scene, vec3(0.2627, 0.6780, 0.0593)), 1e-5), 0.2);
            }
            vec3 bt2020ToExtendedSrgbLinear(vec3 c) {
                return vec3(
                    dot(c, vec3( 1.6604910, -0.5876411, -0.0728499)),
                    dot(c, vec3(-0.1245505,  1.1328999, -0.0083494)),
                    dot(c, vec3(-0.0181508, -0.1005789,  1.1187297))
                );
            }
            vec3 linearToSrgb(vec3 lin) {
                vec3 c = clamp(lin, 0.0, 1.0);
                return mix(12.92 * c, 1.055 * pow(c, vec3(1.0 / 2.4)) - 0.055, step(vec3(0.0031308), c));
            }
            vec3 dvToDisplaySdr(vec3 rawRgb) {
                vec3 lin2020 = pow(max(clamp(rawRgb, 0.0, 1.0), vec3(0.0)), vec3(2.16));
                return linearToSrgb(max(bt2020ToExtendedSrgbLinear(lin2020), vec3(0.0)));
            }
            vec3 toDisplaySdr(vec3 rawRgb, int transfer, int bt2020) {
                if (transfer == 0) return rawRgb;
                if (transfer == 4) return dvToDisplaySdr(rawRgb);
                vec3 nits = (transfer == 1) ? pqToLinearNits(rawRgb) * 1.45 : hlgToLinearNits(rawRgb);
                if (bt2020 != 0) nits = max(bt2020ToExtendedSrgbLinear(nits), vec3(0.0));
                float maxNits = max(max(nits.r, nits.g), nits.b);
                if (maxNits <= 1e-6) return vec3(0.0);
                float mapped = pqToNitsScalar(bt2390EetfScalar(nitsToPqScalar(maxNits), 1000.0, 203.0));
                return linearToSrgb(nits * ((mapped / maxNits) / 203.0));
            }
        """

        private const val POSTPROCESS_FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES uVideo;
            uniform mat4 uMatrix;
            uniform float uFeather;
            uniform float uCorner;
            uniform float uAspect;
            uniform int uTransfer;
            uniform int uBt2020;
            uniform int uHdrLinearMode;
            uniform vec4 uCrop;
            in vec2 vUv;
            out vec4 fragColor;
            $GLSL_COLOR_MATH

            vec3 sampleSbsColor(vec2 outUv) {
                float eyeU = fract(outUv.x * 2.0);
                float eyeBase = step(0.5, outUv.x) * 0.5;
                float croppedEyeU = mix(uCrop.x, 1.0 - uCrop.z, eyeU);
                vec2 sbsUv = vec2(eyeBase + croppedEyeU * 0.5, mix(uCrop.w, 1.0 - uCrop.y, outUv.y));
                vec2 texUv = (uMatrix * vec4(sbsUv, 0.0, 1.0)).xy;
                vec3 sampled = texture(uVideo, texUv).rgb;
                if (uHdrLinearMode == 1 || uHdrLinearMode == 2) {
                    vec3 nits = (uHdrLinearMode == 1) ? pqToLinearNits(sampled) : hlgToLinearNits(sampled);
                    float maxNits = max(max(nits.r, nits.g), nits.b);
                    if (maxNits <= 1e-6) return vec3(0.0);
                    float mapped = pqToNitsScalar(bt2390EetfScalar(nitsToPqScalar(maxNits), 1000.0, 156.0));
                    vec3 lin = (nits * (mapped / maxNits)) / 156.0;
                    return (uBt2020 != 0) ? bt2020ToExtendedSrgbLinear(lin) : lin;
                } else if (uHdrLinearMode == 3) {
                    vec3 lin2020 = pow(max(clamp(sampled, 0.0, 1.0), vec3(0.0)), vec3(2.16));
                    return bt2020ToExtendedSrgbLinear(lin2020);
                }
                return toDisplaySdr(sampled, uTransfer, uBt2020);
            }

            float roundedBoxSdf(vec2 p, vec2 halfSize, float r) {
                vec2 q = abs(p) - halfSize + vec2(r);
                return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
            }

            void main() {
                // Preserve extended BT.2020 scRGB linear primaries (negative & >1.0) in HDR mode;
                // only clamp [0, 1] for SDR RGBA8 output.
                vec3 rawRgb = sampleSbsColor(vUv);
                vec3 rgb = (uHdrLinearMode != 0) ? rawRgb : clamp(rawRgb, 0.0, 1.0);
                float alpha = 1.0;
                if (uFeather > 0.0005) {
                    vec2 eyeUv = vec2(fract(vUv.x * 2.0), vUv.y);
                    float asp = max(uAspect, 0.5);
                    vec2 halfSize = vec2(0.5 * asp, 0.5);
                    vec2 pos = (eyeUv - vec2(0.5)) * vec2(asp, 1.0);
                    float r = uCorner == 0.0 ? 0.0 : clamp(max(uCorner, uFeather * 1.15), 0.0, 0.34);
                    float sdf = roundedBoxSdf(pos, halfSize, r);
                    float d = clamp(-sdf / max(uFeather, 1e-4), 0.0, 1.0);
                    float s = d * d * d * (d * (d * 6.0 - 15.0) + 10.0);
                    alpha = pow(s, 0.78);
                }
                // Premultiplied alpha matches Eyes.kt & PICO VideoMaterial(TRANSPARENT) compositing
                fragColor = vec4(rgb * alpha, alpha);
            }
        """

        private const val AMBIENT_FRAGMENT_SHADER = """#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform samplerExternalOES uVideo;
            uniform mat4 uMatrix;
            uniform int uTransfer;
            uniform int uBt2020;
            uniform vec4 uCrop;
            in vec2 vUv;
            out vec4 fragColor;
            $GLSL_COLOR_MATH

            void main() {
                float eyeU = mix(uCrop.x, 1.0 - uCrop.z, vUv.x);
                float eyeV = mix(uCrop.w, 1.0 - uCrop.y, vUv.y);
                vec2 texUv = (uMatrix * vec4(eyeU * 0.5, eyeV, 0.0, 1.0)).xy;
                vec3 rgb = toDisplaySdr(texture(uVideo, texUv).rgb, uTransfer, uBt2020);
                fragColor = vec4(clamp(rgb, 0.0, 1.0), 1.0);
            }
        """
    }
}

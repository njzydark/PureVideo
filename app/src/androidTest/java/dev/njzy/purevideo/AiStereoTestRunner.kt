package dev.njzy.purevideo

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGL14.EGL_ALPHA_SIZE
import android.opengl.EGL14.EGL_BLUE_SIZE
import android.opengl.EGL14.EGL_CONTEXT_CLIENT_VERSION
import android.opengl.EGL14.EGL_DEFAULT_DISPLAY
import android.opengl.EGL14.EGL_GREEN_SIZE
import android.opengl.EGL14.EGL_HEIGHT
import android.opengl.EGL14.EGL_NO_CONTEXT
import android.opengl.EGL14.EGL_NO_DISPLAY
import android.opengl.EGL14.EGL_NO_SURFACE
import android.opengl.EGL14.EGL_NONE
import android.opengl.EGL14.EGL_PBUFFER_BIT
import android.opengl.EGL14.EGL_RED_SIZE
import android.opengl.EGL14.EGL_RENDERABLE_TYPE
import android.opengl.EGL14.EGL_SURFACE_TYPE
import android.opengl.EGL14.EGL_WIDTH
import android.opengl.EGL14.eglChooseConfig
import android.opengl.EGL14.eglCreateContext
import android.opengl.EGL14.eglCreatePbufferSurface
import android.opengl.EGL14.eglDestroyContext
import android.opengl.EGL14.eglDestroySurface
import android.opengl.EGL14.eglGetDisplay
import android.opengl.EGL14.eglInitialize
import android.opengl.EGL14.eglMakeCurrent
import android.opengl.EGL14.eglTerminate
import android.opengl.EGLExt
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLES30.GL_BLEND
import android.opengl.GLES30.GL_COLOR_ATTACHMENT0
import android.opengl.GLES30.GL_COMPILE_STATUS
import android.opengl.GLES30.GL_DEPTH_TEST
import android.opengl.GLES30.GL_FLOAT
import android.opengl.GLES30.GL_FRAGMENT_SHADER
import android.opengl.GLES30.GL_FRAMEBUFFER
import android.opengl.GLES30.GL_FRAMEBUFFER_COMPLETE
import android.opengl.GLES30.GL_HALF_FLOAT
import android.opengl.GLES30.GL_LINEAR
import android.opengl.GLES30.GL_LINK_STATUS
import android.opengl.GLES30.GL_RGBA
import android.opengl.GLES30.GL_RGBA16F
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
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.text.TextRenderer
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.Emby
import dev.njzy.purevideo.core.source.auth
import dev.njzy.purevideo.core.source.json
import dev.njzy.purevideo.core.storage.Vault
import dev.njzy.purevideo.player.HdrColorInfo
import dev.njzy.purevideo.player.ScreenRenderers
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.media
import dev.njzy.purevideo.player.mergeHdrColorInfo
import dev.njzy.purevideo.player.shouldUseDolbyVisionScrgbLinear
import dev.njzy.purevideo.player.stereo.AiStereoLiveStats
import dev.njzy.purevideo.player.stereo.AiStereoProcessor
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.EdgePalette
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import org.json.JSONObject

private fun resolveDeviceTestVideo(ctx: Context): File {
    val externalDir = ctx.getExternalFilesDir(null)
    val candidates =
        buildList {
            if (externalDir != null) add(File(externalDir, "test_promo.mp4"))
            add(File("/sdcard/Download/test_promo.mp4"))
            add(File("/storage/emulated/0/Download/test_promo.mp4"))
        }
    return candidates.firstOrNull { it.isFile }
        ?: error(
            "Missing test video. Push test_promo.mp4 to /sdcard/Download/ or pass -e video <path>.",
        )
}

private data class DeviceVideoInfo(
    val width: Int,
    val height: Int,
    val fps: Float,
)

private fun readDeviceVideoInfo(file: File): DeviceVideoInfo {
    val mmr = MediaMetadataRetriever()
    return try {
        mmr.setDataSource(file.absolutePath)
        val width = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            ?: error("Missing video width metadata")
        val height = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            ?: error("Missing video height metadata")
        val rotation = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val fps = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: 30f
        if (rotation == 90 || rotation == 270) {
            DeviceVideoInfo(height, width, fps)
        } else {
            DeviceVideoInfo(width, height, fps)
        }
    } finally {
        runCatching { mmr.release() }
    }
}

private fun expectedDecodeSize(info: DeviceVideoInfo): Pair<Int, Int> {
    val w = info.width.coerceAtLeast(1)
    val h = info.height.coerceAtLeast(1)
    val shortSide = min(w, h)
    if (info.fps > 30f && shortSide > 1440) {
        val scale = 1440f / shortSide.toFloat()
        return max(1, (w * scale).roundToInt()) to max(1, (h * scale).roundToInt())
    }
    return w to h
}

private data class SbsFrameMetrics(
    val meanLuma: Double,
    val meanLrDiff: Double,
    val bestShift: Int,
    val zeroShiftMad: Double,
    val bestShiftMad: Double,
)

private fun analyzeSbsFrame(bmp: Bitmap): SbsFrameMetrics {
    val w = bmp.width
    val h = bmp.height
    val eyeW = w / 2
    val pixels = IntArray(w * h)
    bmp.getPixels(pixels, 0, w, 0, 0, w, h)
    var lumaSum = 0.0
    var lrDiffSum = 0.0
    var samples = 0
    for (y in 40 until h - 40 step 4) {
        val row = y * w
        for (x in 40 until eyeW - 40 step 4) {
            val cL = pixels[row + x]
            val cR = pixels[row + eyeW + x]
            val rL = (cL shr 16) and 0xFF
            val gL = (cL shr 8) and 0xFF
            val bL = cL and 0xFF
            val rR = (cR shr 16) and 0xFF
            val gR = (cR shr 8) and 0xFF
            val bR = cR and 0xFF
            lumaSum += (rL + gL + bL) / 3.0
            lrDiffSum += (abs(rL - rR) + abs(gL - gR) + abs(bL - bR)) / 3.0
            samples++
        }
    }
    val meanLuma = lumaSum / samples.coerceAtLeast(1)
    val meanLrDiff = lrDiffSum / samples.coerceAtLeast(1)

    fun madAtShift(shift: Int): Double {
        var sum = 0.0
        var count = 0
        for (y in 48 until h - 48 step 8) {
            val row = y * w
            for (x in 80 until eyeW - 80 step 6) {
                val cL = pixels[row + x]
                val cR = pixels[row + eyeW + x + shift]
                sum += abs(((cL shr 16) and 0xFF) - ((cR shr 16) and 0xFF))
                sum += abs(((cL shr 8) and 0xFF) - ((cR shr 8) and 0xFF))
                sum += abs((cL and 0xFF) - (cR and 0xFF))
                count += 3
            }
        }
        return sum / count.coerceAtLeast(1)
    }

    val zeroMad = madAtShift(0)
    var bestShift = 0
    var bestMad = zeroMad
    for (shift in -20..20) {
        if (shift == 0) continue
        val mad = madAtShift(shift)
        if (mad < bestMad) {
            bestMad = mad
            bestShift = shift
        }
    }
    return SbsFrameMetrics(meanLuma, meanLrDiff, bestShift, zeroMad, bestMad)
}

private data class CapturedFrame(
    val bitmap: Bitmap,
    val meta: String,
    val linearMean: Float?,
    val linearMax: Float?,
)

private fun halfToFloat(value: Int): Float {
    val sign = (value and 0x8000) shl 16
    val exp = value and 0x7C00
    val mant = value and 0x03FF
    return when {
        exp == 0 ->
            if (mant == 0) {
                Float.fromBits(sign)
            } else {
                val v = 2.0.pow(-14.0) * (mant / 1024.0)
                if (sign != 0) -v.toFloat() else v.toFloat()
            }
        exp == 0x7C00 -> Float.fromBits(sign or 0x7F800000 or (mant shl 13))
        else -> Float.fromBits(sign or ((exp + 0x1C000) shl 13) or (mant shl 13))
    }
}

private fun linearToSrgbByte(value: Float): Int {
    val lin = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
    val srgb =
        if (lin <= 0.0031308f) {
            12.92f * lin
        } else {
            1.055f * lin.pow(1f / 2.4f) - 0.055f
        }
    return (srgb.coerceIn(0f, 1f) * 255f).roundToInt()
}

private class TestOutputCapture(
    private val width: Int,
    private val height: Int,
    private val hdrLinear: Boolean,
    private val shouldCapture: (Int) -> Boolean,
    private val onFrameTick: (Int) -> Unit,
    private val onFrame: (Int, CapturedFrame) -> Unit,
    private val onError: (Throwable) -> Unit,
) : AutoCloseable {
    private val ready = CountDownLatch(1)
    private val initError = AtomicReference<Throwable?>(null)
    private val closed = AtomicBoolean(false)
    private val frameIndex = AtomicInteger(0)
    private val thread = HandlerThread("AiStereoTestCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val quadBuffer =
        ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
            put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f))
            rewind()
        }
    private val texMatrix = FloatArray(16)

    private var eglDisplay = EGL_NO_DISPLAY
    private var eglContext = EGL_NO_CONTEXT
    private var eglSurface = EGL_NO_SURFACE
    private var surfaceTexture: SurfaceTexture? = null
    private var outputSurface: Surface? = null
    private var extTex = 0
    private var fboTex = 0
    private var fbo = 0
    private var program = 0
    private var locPos = -1
    private var locMatrix = -1
    private var locTex = -1

    val surface: Surface
        get() = checkNotNull(outputSurface) { "Capture surface not initialized" }

    init {
        handler.post {
            try {
                initGl()
            } catch (t: Throwable) {
                initError.set(t)
            } finally {
                ready.countDown()
            }
        }
        if (!ready.await(10, TimeUnit.SECONDS)) {
            close()
            error("Capture surface init timed out")
        }
        initError.get()?.let { err ->
            close()
            throw IllegalStateException("Capture surface init failed: ${err.message}", err)
        }
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val ok = IntArray(1)
        GLES30.glGetShaderiv(shader, GL_COMPILE_STATUS, ok, 0)
        if (ok[0] == 0) {
            val log = GLES30.glGetShaderInfoLog(shader)
            GLES30.glDeleteShader(shader)
            error("Capture shader compile failed: $log")
        }
        return shader
    }

    private fun initGl() {
        val dpy = eglGetDisplay(EGL_DEFAULT_DISPLAY)
        check(dpy != EGL_NO_DISPLAY && eglInitialize(dpy, IntArray(1), 0, IntArray(1), 0)) {
            "Capture eglInitialize failed"
        }
        eglDisplay = dpy
        val cfg = arrayOfNulls<android.opengl.EGLConfig>(1)
        val num = IntArray(1)
        val attrs =
            intArrayOf(
                EGL_RENDERABLE_TYPE,
                EGLExt.EGL_OPENGL_ES3_BIT_KHR,
                EGL_SURFACE_TYPE,
                EGL_PBUFFER_BIT,
                EGL_RED_SIZE,
                8,
                EGL_GREEN_SIZE,
                8,
                EGL_BLUE_SIZE,
                8,
                EGL_ALPHA_SIZE,
                8,
                EGL_NONE,
            )
        check(eglChooseConfig(dpy, attrs, 0, cfg, 0, 1, num, 0) && num[0] > 0) {
            "Capture eglChooseConfig failed"
        }
        val ctx =
            eglCreateContext(
                dpy,
                cfg[0],
                EGL_NO_CONTEXT,
                intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE),
                0,
            )
        check(ctx != EGL_NO_CONTEXT) { "Capture eglCreateContext failed" }
        eglContext = ctx
        val pb =
            eglCreatePbufferSurface(
                dpy,
                cfg[0],
                intArrayOf(EGL_WIDTH, 8, EGL_HEIGHT, 8, EGL_NONE),
                0,
            )
        check(pb != EGL_NO_SURFACE) { "Capture eglCreatePbufferSurface failed" }
        eglSurface = pb
        check(eglMakeCurrent(dpy, pb, pb, ctx)) { "Capture eglMakeCurrent failed" }

        val vs =
            compileShader(
                GL_VERTEX_SHADER,
                """
                #version 300 es
                in vec2 aPos;
                out vec2 vUv;
                uniform mat4 uMatrix;
                void main() {
                    gl_Position = vec4(aPos, 0.0, 1.0);
                    vec2 uv = aPos * 0.5 + 0.5;
                    vUv = (uMatrix * vec4(uv, 0.0, 1.0)).xy;
                }
                """.trimIndent(),
            )
        val fs =
            compileShader(
                GL_FRAGMENT_SHADER,
                """
                #version 300 es
                #extension GL_OES_EGL_image_external_essl3 : require
                precision highp float;
                uniform samplerExternalOES uTex;
                in vec2 vUv;
                out vec4 fragColor;
                void main() {
                    fragColor = texture(uTex, vUv);
                }
                """.trimIndent(),
            )
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val linkOk = IntArray(1)
        GLES30.glGetProgramiv(p, GL_LINK_STATUS, linkOk, 0)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        check(linkOk[0] != 0) { "Capture program link failed: ${GLES30.glGetProgramInfoLog(p)}" }
        program = p
        locPos = GLES30.glGetAttribLocation(p, "aPos")
        locMatrix = GLES30.glGetUniformLocation(p, "uMatrix")
        locTex = GLES30.glGetUniformLocation(p, "uTex")

        val ids = IntArray(1)
        GLES30.glGenTextures(1, ids, 0)
        extTex = ids[0]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, extTex)
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GL_TEXTURE_MIN_FILTER,
            GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GL_TEXTURE_MAG_FILTER,
            GL_LINEAR,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GL_TEXTURE_WRAP_S,
            GLES30.GL_CLAMP_TO_EDGE,
        )
        GLES30.glTexParameteri(
            GLES11Ext.GL_TEXTURE_EXTERNAL_OES,
            GL_TEXTURE_WRAP_T,
            GLES30.GL_CLAMP_TO_EDGE,
        )

        GLES30.glGenTextures(1, ids, 0)
        fboTex = ids[0]
        GLES30.glBindTexture(GL_TEXTURE_2D, fboTex)
        GLES30.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR)
        GLES30.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
        GLES30.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GL_TEXTURE_2D,
            0,
            if (hdrLinear) GL_RGBA16F else GL_RGBA8,
            width,
            height,
            0,
            GL_RGBA,
            if (hdrLinear) GL_HALF_FLOAT else GL_UNSIGNED_BYTE,
            null,
        )
        val fboIds = IntArray(1)
        GLES30.glGenFramebuffers(1, fboIds, 0)
        fbo = fboIds[0]
        GLES30.glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        GLES30.glFramebufferTexture2D(
            GL_FRAMEBUFFER,
            GL_COLOR_ATTACHMENT0,
            GL_TEXTURE_2D,
            fboTex,
            0,
        )
        val status = GLES30.glCheckFramebufferStatus(GL_FRAMEBUFFER)
        check(status == GL_FRAMEBUFFER_COMPLETE) {
            "Capture FBO incomplete: 0x${Integer.toHexString(status)}"
        }
        GLES30.glBindFramebuffer(GL_FRAMEBUFFER, 0)
        GLES30.glDisable(GL_BLEND)
        GLES30.glDisable(GL_DEPTH_TEST)

        val st = SurfaceTexture(extTex)
        surfaceTexture = st
        st.setDefaultBufferSize(width, height)
        outputSurface = Surface(st)
        st.setOnFrameAvailableListener({ onFrameAvailable() }, handler)
    }

    private fun onFrameAvailable() {
        if (closed.get()) return
        val st = surfaceTexture ?: return
        val n = frameIndex.incrementAndGet()
        try {
            st.updateTexImage()
            val dataSpace = runCatching { st.dataSpace }.getOrDefault(0)
            onFrameTick(n)
            if (!shouldCapture(n)) return
            st.getTransformMatrix(texMatrix)
            captureCurrentFrame(n, dataSpace)
        } catch (t: Throwable) {
            Log.e(
                "AiStereoDeviceTest",
                "CAPTURE_FRAME_FAILED frame=$n err=${t.javaClass.simpleName}: ${t.message}",
            )
            onError(t)
        }
    }

    private fun captureCurrentFrame(n: Int, dataSpace: Int) {
        GLES30.glBindFramebuffer(GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, extTex)
        GLES30.glUniform1i(locTex, 0)
        GLES30.glUniformMatrix4fv(locMatrix, 1, false, texMatrix, 0)
        GLES30.glEnableVertexAttribArray(locPos)
        GLES30.glVertexAttribPointer(locPos, 2, GL_FLOAT, false, 0, quadBuffer)
        GLES30.glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
        GLES30.glFinish()

        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val rowPixels = IntArray(width)
        val meta =
            "surfaceTexture dataSpace=0x${Integer.toHexString(dataSpace)} " +
                "readback=${if (hdrLinear) "RGBA16F/GL_HALF_FLOAT" else "RGBA8"}"
        if (hdrLinear) {
            val buf =
                ByteBuffer.allocateDirect(width * height * 8)
                    .order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, width, height, GL_RGBA, GL_HALF_FLOAT, buf)
            val glErr = GLES30.glGetError()
            check(glErr == GLES30.GL_NO_ERROR) {
                "Capture RGBA16F glReadPixels failed: 0x${Integer.toHexString(glErr)}"
            }
            buf.rewind()
            var sum = 0.0
            var maxValue = 0f
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val off = (y * width + x) * 8
                    val r = halfToFloat(buf.getShort(off).toInt() and 0xFFFF)
                    val g = halfToFloat(buf.getShort(off + 2).toInt() and 0xFFFF)
                    val b = halfToFloat(buf.getShort(off + 4).toInt() and 0xFFFF)
                    val a = halfToFloat(buf.getShort(off + 6).toInt() and 0xFFFF)
                    sum += r.coerceIn(0f, 1f) + g.coerceIn(0f, 1f) + b.coerceIn(0f, 1f)
                    maxValue = maxOf(maxValue, r, g, b)
                    val alpha = if (a.isFinite()) a.coerceIn(0f, 1f) else 1f
                    rowPixels[x] =
                        ((alpha * 255f).roundToInt().coerceIn(0, 255) shl 24) or
                            (linearToSrgbByte(r) shl 16) or
                            (linearToSrgbByte(g) shl 8) or
                            linearToSrgbByte(b)
                }
                bmp.setPixels(rowPixels, 0, width, 0, height - 1 - y, width, 1)
            }
            onFrame(
                n,
                CapturedFrame(
                    bitmap = bmp,
                    meta = meta,
                    linearMean = (sum / (width.toDouble() * height.toDouble() * 3.0)).toFloat(),
                    linearMax = maxValue,
                ),
            )
        } else {
            val buf =
                ByteBuffer.allocateDirect(width * height * 4)
                    .order(ByteOrder.nativeOrder())
            GLES30.glReadPixels(0, 0, width, height, GL_RGBA, GL_UNSIGNED_BYTE, buf)
            val glErr = GLES30.glGetError()
            check(glErr == GLES30.GL_NO_ERROR) {
                "Capture RGBA8 glReadPixels failed: 0x${Integer.toHexString(glErr)}"
            }
            buf.rewind()
            for (y in 0 until height) {
                for (x in 0 until width) {
                    val off = (y * width + x) * 4
                    val red = buf.get(off).toInt() and 0xFF
                    val grn = buf.get(off + 1).toInt() and 0xFF
                    val blu = buf.get(off + 2).toInt() and 0xFF
                    val alp = buf.get(off + 3).toInt() and 0xFF
                    rowPixels[x] = (alp shl 24) or (red shl 16) or (grn shl 8) or blu
                }
                bmp.setPixels(rowPixels, 0, width, 0, height - 1 - y, width, 1)
            }
            onFrame(n, CapturedFrame(bitmap = bmp, meta = meta, linearMean = null, linearMax = null))
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        val done = CountDownLatch(1)
        handler.post {
            runCatching { surfaceTexture?.setOnFrameAvailableListener(null) }
            runCatching { outputSurface?.release() }
            runCatching { surfaceTexture?.release() }
            outputSurface = null
            surfaceTexture = null
            runCatching {
                if (eglDisplay != EGL_NO_DISPLAY) {
                    eglMakeCurrent(eglDisplay, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
                    if (fbo != 0) {
                        GLES30.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
                        fbo = 0
                    }
                    if (fboTex != 0) {
                        GLES30.glDeleteTextures(1, intArrayOf(fboTex), 0)
                        fboTex = 0
                    }
                    if (extTex != 0) {
                        GLES30.glDeleteTextures(1, intArrayOf(extTex), 0)
                        extTex = 0
                    }
                    if (program != 0) {
                        GLES30.glDeleteProgram(program)
                        program = 0
                    }
                    if (eglSurface != EGL_NO_SURFACE) {
                        eglDestroySurface(eglDisplay, eglSurface)
                        eglSurface = EGL_NO_SURFACE
                    }
                    if (eglContext != EGL_NO_CONTEXT) {
                        eglDestroyContext(eglDisplay, eglContext)
                        eglContext = EGL_NO_CONTEXT
                    }
                    eglTerminate(eglDisplay)
                    eglDisplay = EGL_NO_DISPLAY
                }
            }
            done.countDown()
        }
        done.await(2, TimeUnit.SECONDS)
        runCatching { thread.quitSafely() }
    }
}

private fun selectEmbyCandidate(
    emby: Emby,
    entries: List<Entry>,
    episodeIndex: Int,
    log: (String) -> Unit,
): Entry? {
    fun dump(label: String, list: List<Entry>) {
        list.take(16).forEach { e ->
            log(
                "EMBY_CANDIDATE $label name=${e.name} type=${e.itemType.ifBlank { "?" }} " +
                    "progress=${e.progress} tags=${e.tags.joinToString(",")}",
            )
        }
    }

    val playableTypes = setOf("Movie", "Episode")
    val direct = entries.filter {
        it.itemType.isBlank() || it.itemType in playableTypes
    }
    val episodes = direct.filter { it.itemType == "Episode" }
    if (episodes.isNotEmpty()) {
        dump("episode", episodes)
        val chosen = episodes.filter { it.progress > 0 }.ifEmpty { episodes }
        return chosen.getOrNull(episodeIndex.coerceAtLeast(0)) ?: chosen.first()
    }

    val movies = direct.filter { it.itemType == "Movie" || it.itemType.isBlank() }
    if (movies.isNotEmpty()) {
        val sorted =
            movies.sortedWith(
                compareByDescending<Entry> {
                    it.colorHint?.hdrFormatTag?.isNotBlank() == true ||
                        it.tags.any { tag -> tag.contains("HDR", true) || tag == "DV" }
                }
                    .thenByDescending { it.tags.any { tag -> tag == "4K" } }
                    .thenByDescending { it.size }
            )
        dump("movie", sorted)
        return sorted.getOrNull(episodeIndex.coerceAtLeast(0)) ?: sorted.first()
    }

    val series = entries.firstOrNull { it.itemType == "Series" }
    if (series != null) {
        val detail = emby.detail(series)
        val eps =
            detail.sections.firstOrNull { it.action == "play" }?.entries
                ?: detail.sections.flatMap { it.entries }
        if (eps.isNotEmpty()) {
            dump("series_episode", eps)
            val chosen = eps.filter { it.progress > 0 }.ifEmpty { eps }
            return chosen.getOrNull(episodeIndex.coerceAtLeast(0)) ?: chosen.first()
        }
    }
    return entries.firstOrNull()
}

private fun resolveEmbyPlayback(
    ctx: Context,
    query: String,
    sourceFilter: String,
    episodeIndex: Int,
    log: (String) -> Unit,
): PlaybackTarget {
    val sources =
        Vault(ctx).sources()
            .filter { it.kind == Kind.EMBY && it.secret.isNotBlank() }
            .sortedBy { if (sourceFilter.isNotBlank() && it.id == sourceFilter) 0 else 1 }
    check(sources.isNotEmpty()) { "No logged-in Emby source found in release app data" }
    var lastError: Throwable? = null
    for (source in sources) {
        try {
            val emby = Emby(source)
            val page = emby.page("q:$query", 1)
            val entries =
                (page.sections.flatMap { it.entries } + listOfNotNull(page.hero))
                    .distinctBy { it.id }
            log(
                "EMBY_SEARCH_OK matches=${entries.size} " +
                    "types=${entries.groupingBy { it.itemType.ifBlank { "?" } }.eachCount()}",
            )
            if (entries.isEmpty()) continue
            val chosen = selectEmbyCandidate(emby, entries, episodeIndex, log) ?: continue
            log(
                "EMBY_ITEM_OK name=${chosen.name} type=${chosen.itemType.ifBlank { "?" }} " +
                    "year=${chosen.year} tags=${chosen.tags.joinToString(",")}",
            )
            return emby.play(chosen)
        } catch (t: Throwable) {
            lastError = t
            log("EMBY_QUERY_FAILED err=${t.javaClass.simpleName}: ${t.message}")
        }
    }
    throw IllegalStateException("No playable Emby match for '$query'", lastError)
}

private fun queryEmbyVideoInfo(
    source: SourceInstance,
    itemId: String,
    preferredVersion: String,
): DeviceVideoInfo? {
    val item = json("${source.root}/Users/${source.accountScope}/Items/$itemId", source.auth())
    val sources = item.optJSONArray("MediaSources")
    var chosen: JSONObject? = null
    if (sources != null) {
        for (i in 0 until sources.length()) {
            val candidate = sources.optJSONObject(i) ?: continue
            if (preferredVersion.isNotBlank() && candidate.optString("Id") == preferredVersion) {
                chosen = candidate
                break
            }
            if (chosen == null) chosen = candidate
        }
    }
    fun videoStream(obj: JSONObject?): JSONObject? {
        val streams = obj?.optJSONArray("MediaStreams") ?: return null
        for (i in 0 until streams.length()) {
            val stream = streams.optJSONObject(i) ?: continue
            if (stream.optString("Type").equals("Video", true)) return stream
        }
        return null
    }
    val stream = videoStream(chosen) ?: videoStream(item) ?: return null
    val width =
        stream.optInt("Width", 0).takeIf { it > 0 }
            ?: item.optInt("Width", 0)
    val height =
        stream.optInt("Height", 0).takeIf { it > 0 }
            ?: item.optInt("Height", 0)
    val fps =
        stream.optDouble("FrameRate", 0.0).toFloat().takeIf { it.isFinite() && it > 0f }
            ?: stream.optDouble("AverageFrameRate", 0.0).toFloat().takeIf { it.isFinite() && it > 0f }
            ?: 30f
    if (width <= 0 || height <= 0) return null
    return DeviceVideoInfo(width, height, fps)
}

private fun videoFormatFromTracks(tracks: Tracks): Format? {
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_VIDEO) continue
        for (i in 0 until group.length) {
            val fmt = group.getTrackFormat(i)
            if (fmt.width > 0 && fmt.height > 0) return fmt
        }
    }
    return null
}

fun runAiStereoDeviceTest(inst: Instrumentation, launchArgs: Bundle? = null) {
    val out = Bundle()
    val ctx = inst.targetContext
    val sb = StringBuilder()
    fun log(msg: String) {
        Log.i("AiStereoDeviceTest", msg)
        sb.append(msg).append('\n')
    }
    fun arg(name: String): String? =
        launchArgs?.getString(name)?.takeIf { it.isNotBlank() }
    fun describeError(err: Throwable): String {
        fun sanitize(text: String): String =
            text.replace(Regex("""https?://\S+"""), "<url>")
                .replace(
                    Regex("""(?i)(token|api_key|apikey|authorization|x-emby-token)([=: ]+)[^ ,;"\]]+"""),
                    "$1$2<redacted>",
                )
        val chain = buildList {
            var cur: Throwable? = err
            val seen = mutableSetOf<Throwable>()
            while (cur != null && seen.add(cur) && size < 6) {
                add("${cur.javaClass.name}: ${sanitize(cur.message.orEmpty())}")
                cur = cur.cause
            }
        }
        val frames =
            err.stackTrace
                .take(10)
                .joinToString(" <- ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
        return chain.joinToString(" | cause=") + " | frames=$frames"
    }

    var capture: TestOutputCapture? = null
    var proc: AiStereoProcessor? = null
    var player: ExoPlayer? = null
    var renderers: ScreenRenderers? = null
    val mainHandler = Handler(Looper.getMainLooper())
    try {
        val query = arg("query")
        val sourceFilter = arg("source").orEmpty()
        val episodeIndex = arg("episode")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val startMs = arg("startMs")?.toLongOrNull() ?: if (query != null) 5_000L else 0L
        val seekMs = arg("seekMs")?.toLongOrNull() ?: if (query != null) 7_000L else 3_000L
        val hdrOverride = arg("hdr")?.lowercase()
        if (arg("resetModelCache") == "true") {
            val cache = File(ctx.filesDir, "mono2stereo")
            val removed = cache.deleteRecursively()
            val sidecar = File(ctx.filesDir, "mono2stereo.source")
            val sidecarRemoved = sidecar.delete()
            log("MODEL_CACHE_RESET removed=$removed sidecarRemoved=$sidecarRemoved")
        }

        var localFile: File? = null
        var target: PlaybackTarget? = null
        var sourceInfo: DeviceVideoInfo? = null
        if (query != null) {
            target = resolveEmbyPlayback(ctx, query, sourceFilter, episodeIndex, ::log)
            val t = target
            sourceInfo =
                runCatching { queryEmbyVideoInfo(t.source, t.item.id, t.item.version) }
                    .getOrNull()
            val metaText =
                sourceInfo?.let { "${it.width}x${it.height}@${"%.3f".format(it.fps)}" }
                    ?: "unknown"
            log(
                "EMBY_TARGET_OK name=${t.item.name} type=${t.item.itemType.ifBlank { "?" }} " +
                    "hint=${t.item.colorHint?.hdrFormatTag.orEmpty()} " +
                    "hintTransfer=${t.item.colorHint?.colorTransfer ?: Format.NO_VALUE} " +
                    "hintSpace=${t.item.colorHint?.colorSpace ?: Format.NO_VALUE} " +
                    "streamMeta=$metaText",
            )
        } else {
            localFile = resolveDeviceTestVideo(ctx)
            val localInfo = readDeviceVideoInfo(localFile)
            sourceInfo = localInfo
            log(
                "VIDEO_OK file=${localFile.name} source=${localInfo.width}x${localInfo.height} " +
                    "fps=${"%.3f".format(localInfo.fps)}",
            )
        }

        val formatRef = AtomicReference<Format?>(null)
        val playerErrorRef = AtomicReference<String?>(null)
        val formatLatch = CountDownLatch(1)
        val exoRef = AtomicReference<ExoPlayer?>(null)
        val prepared = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val baseRenderers = ScreenRenderers(ctx, null)
                renderers = baseRenderers
                val renderersFactory =
                    RenderersFactory { handler, video, audio, text, meta ->
                        baseRenderers
                            .createRenderers(handler, video, audio, text, meta)
                            .map { renderer ->
                                if (renderer is TextRenderer) {
                                    renderer.experimentalSetLegacyDecodingEnabled(true)
                                }
                                renderer
                            }
                            .toTypedArray()
                    }
                val exo = ExoPlayer.Builder(ctx, renderersFactory).build()
                exo.addListener(
                    object : Player.Listener {
                        override fun onTracksChanged(tracks: Tracks) {
                            val fmt = videoFormatFromTracks(tracks)
                            if (fmt != null && formatRef.compareAndSet(null, fmt)) {
                                formatLatch.countDown()
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            val detail = describeError(error)
                            Log.e("AiStereoDeviceTest", "PLAYER_ERROR $detail")
                            playerErrorRef.set(detail)
                            formatLatch.countDown()
                            prepared.countDown()
                        }
                    }
                )
                exo.repeatMode = Player.REPEAT_MODE_ALL
                exo.volume = 0f
                val local = localFile
                if (local != null) {
                    exo.setMediaItem(MediaItem.fromUri(Uri.fromFile(local)))
                } else {
                    exo.setMediaSource(media(ctx, checkNotNull(target)))
                }
                exoRef.set(exo)
                player = exo
                exo.prepare()
                if (startMs > 0L) exo.seekTo(startMs)
            }.onFailure { err ->
                val detail = describeError(err)
                Log.e("AiStereoDeviceTest", "PLAYER_PREPARE_ERROR $detail")
                playerErrorRef.set(detail)
                formatLatch.countDown()
                prepared.countDown()
            }
            prepared.countDown()
        }
        check(prepared.await(10, TimeUnit.SECONDS)) { "ExoPlayer creation timed out" }
        check(formatLatch.await(20, TimeUnit.SECONDS)) {
            "Timed out waiting for video tracks; error=${playerErrorRef.get()}"
        }
        playerErrorRef.get()?.let { error -> error("ExoPlayer failed before playback: $error") }
        val format = formatRef.get()
        check(format != null || sourceInfo != null) { "Missing video format metadata" }

        val hint = target?.item?.colorHint
        var hdrColor =
            if (format != null) {
                mergeHdrColorInfo(
                    sampleMimeType = format.sampleMimeType,
                    codecs = format.codecs,
                    formatColorSpace = format.colorInfo?.colorSpace ?: Format.NO_VALUE,
                    formatColorTransfer = format.colorInfo?.colorTransfer ?: Format.NO_VALUE,
                    formatColorRange = format.colorInfo?.colorRange ?: Format.NO_VALUE,
                    hint = hint,
                )
            } else {
                mergeHdrColorInfo(
                    sampleMimeType = hint?.sampleMimeType,
                    codecs = hint?.codecs,
                    formatColorSpace = Format.NO_VALUE,
                    formatColorTransfer = Format.NO_VALUE,
                    formatColorRange = Format.NO_VALUE,
                    hint = hint,
                )
            }
        hdrColor =
            when (hdrOverride) {
                "pq" ->
                    hdrColor.copy(
                        effectiveTransfer = ShaderTransfer.PQ,
                        effectiveBt2020 = true,
                        isHdr = true,
                    )
                "hlg" ->
                    hdrColor.copy(
                        effectiveTransfer = ShaderTransfer.HLG,
                        effectiveBt2020 = true,
                        isHdr = true,
                    )
                "sdr" ->
                    hdrColor.copy(
                        effectiveTransfer = ShaderTransfer.SDR,
                        effectiveBt2020 = false,
                        isHdr = false,
                    )
                else -> hdrColor
            }

        val videoW =
            format?.width?.takeIf { it > 0 }
                ?: sourceInfo?.width
                ?: error("Missing video width")
        val videoH =
            format?.height?.takeIf { it > 0 }
                ?: sourceInfo?.height
                ?: error("Missing video height")
        val fps =
            format?.frameRate?.takeIf { it.isFinite() && it > 0f }
                ?: sourceInfo?.fps
                ?: 30f
        val info = DeviceVideoInfo(videoW, videoH, fps)
        val (decW, decH) = expectedDecodeSize(info)
        val sbsW = decW * 2
        val sbsH = decH
        log(
            "FORMAT_OK source=${videoW}x${videoH} fps=${"%.3f".format(fps)} decode=${decW}x${decH} sbs=${sbsW}x${sbsH} " +
                "mime=${format?.sampleMimeType.orEmpty()} codecs=${format?.codecs.orEmpty()} " +
                    "fmtTransfer=${format?.colorInfo?.colorTransfer ?: Format.NO_VALUE} " +
                    "fmtSpace=${format?.colorInfo?.colorSpace ?: Format.NO_VALUE}",
        )
        log(
            "HDR_INFO label=${hdrColor.displayLabel} isHdr=${hdrColor.isHdr} " +
                "transfer=${hdrColor.effectiveTransfer} bt2020=${hdrColor.effectiveBt2020} " +
                "codecToneMappedToSdr=${hdrColor.codecToneMappedToSdr}",
        )
        check(sbsW <= 8192 && sbsH <= 4096) { "Unsupported SBS test surface ${sbsW}x${sbsH}" }

        val aiToneTransfer =
            if (hdrColor.isHdr && !hdrColor.codecToneMappedToSdr) hdrColor.effectiveTransfer
            else ShaderTransfer.SDR
        val aiToneBt2020 =
            hdrColor.isHdr && !hdrColor.codecToneMappedToSdr && hdrColor.effectiveBt2020
        val hdrPassthroughTransfer =
            if (hdrColor.isHdr && !hdrColor.codecToneMappedToSdr) hdrColor.effectiveTransfer
            else ShaderTransfer.SDR
        val hdrPassthroughBt2020 =
            hdrPassthroughTransfer != ShaderTransfer.SDR && hdrColor.effectiveBt2020
        val expectHdrOutput = hdrPassthroughTransfer != ShaderTransfer.SDR

        val captureW = if (query != null) 3840 else sbsW
        val captureH = if (query != null) 1080 else sbsH
        val extDir = checkNotNull(ctx.getExternalFilesDir(null)) { "Missing external files dir" }

        val frameCount = AtomicInteger(0)
        val capturedFrame = AtomicReference<CapturedFrame?>(null)
        val seekCapturedFrame = AtomicReference<CapturedFrame?>(null)
        val captureErrorRef = AtomicReference<Throwable?>(null)
        val captureLatch = CountDownLatch(1)
        val seekCaptureLatch = CountDownLatch(1)
        val requestSeekCapture = AtomicInteger(0)
        val lastStats = AtomicReference<AiStereoLiveStats?>(null)
        val ambientPaletteCount = AtomicInteger(0)
        val ambientFieldCount = AtomicInteger(0)
        val lastPalette = AtomicReference<EdgePalette?>(null)
        val lastField = AtomicReference<AmbientField?>(null)
        val readyLatch = CountDownLatch(1)
        val inputSurfRef = AtomicReference<Surface?>(null)
        val eglFormatRef = AtomicReference<String?>(null)
        val initErrorRef = AtomicReference<String?>(null)
        val captureLock = Any()

        val outputCapture =
            TestOutputCapture(
                width = captureW,
                height = captureH,
                hdrLinear = expectHdrOutput,
                shouldCapture = { n ->
                    synchronized(captureLock) {
                        (n >= 45 && capturedFrame.get() == null) ||
                            (requestSeekCapture.get() > 0 &&
                                seekCapturedFrame.get() == null &&
                                n >= requestSeekCapture.get())
                    }
                },
                onFrameTick = { n -> frameCount.set(n) },
                onFrame = { n, frame ->
                    synchronized(captureLock) {
                        if (n >= 45 && capturedFrame.get() == null) {
                            capturedFrame.set(frame)
                            captureLatch.countDown()
                        } else if (
                            requestSeekCapture.get() > 0 &&
                                seekCapturedFrame.get() == null &&
                                n >= requestSeekCapture.get()
                        ) {
                            seekCapturedFrame.set(frame)
                            seekCaptureLatch.countDown()
                        }
                    }
                },
                onError = { err ->
                    captureErrorRef.set(err)
                    captureLatch.countDown()
                    seekCaptureLatch.countDown()
                },
            )
        capture = outputCapture
        log(
            "CAPTURE_SURFACE_OK size=${captureW}x${captureH} " +
                "hdrLinear=$expectHdrOutput",
        )

        val processor =
            AiStereoProcessor(
                context = ctx,
                output = outputCapture.surface,
                videoW = videoW,
                videoH = videoH,
                initialAspect = videoW.toFloat() / videoH.toFloat(),
                initialStrength = 0.50f,
                initialFeather = 0.10f,
                initialCorner = 0.046f,
                initialSampleAmbient = true,
                initialToneMapTransfer = aiToneTransfer,
                initialToneMapBt2020 = aiToneBt2020,
                hdrPassthroughTransfer = hdrPassthroughTransfer,
                initialHdrPassthroughBt2020 = hdrPassthroughBt2020,
                useDolbyVisionBt2020Scrgb = shouldUseDolbyVisionScrgbLinear(hdrColor),
                initialVideoFps = fps,
                onStats = { st -> lastStats.set(st) },
                onAmbientPalette = {
                    ambientPaletteCount.incrementAndGet()
                    lastPalette.set(it)
                },
                onAmbientField = {
                    ambientFieldCount.incrementAndGet()
                    lastField.set(it)
                },
                onEglFormatResolved = { eglFormatRef.set(it) },
                onInitFailure = { initErrorRef.set(it) },
            ) { surf ->
                inputSurfRef.set(surf)
                readyLatch.countDown()
            }
        proc = processor
        check(readyLatch.await(20, TimeUnit.SECONDS)) { "AiStereoProcessor init timed out" }
        val inputSurf = checkNotNull(inputSurfRef.get()) {
            "AiStereoProcessor failed to initialize native Mono2Stereo pipeline: " +
                (initErrorRef.get() ?: "unknown error")
        }
        val eglFormat = eglFormatRef.get()
        log("NATIVE_PROCESSOR_OK inputSurface ready eglFormat=$eglFormat")
        if (expectHdrOutput) {
            check(eglFormat?.contains("RGBA16F") == true) {
                "Expected RGBA16F scRGB EGL output for HDR, got $eglFormat"
            }
        } else {
            check(eglFormat?.contains("RGBA8") == true) {
                "Expected RGBA8 SDR EGL output, got $eglFormat"
            }
        }

        val playbackPosted = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                val exo = checkNotNull(exoRef.get())
                exo.setVideoSurface(inputSurf)
                exo.playWhenReady = true
            }.onFailure { err ->
                val detail = describeError(err)
                Log.e("AiStereoDeviceTest", "PLAYBACK_START_ERROR $detail")
                playerErrorRef.set(detail)
                formatLatch.countDown()
            }
            playbackPosted.countDown()
        }
        check(playbackPosted.await(5, TimeUnit.SECONDS))

        check(captureLatch.await(25, TimeUnit.SECONDS)) {
            "No SBS output captured (frames=${frameCount.get()}, stats=${lastStats.get()}, " +
                "playerError=${playerErrorRef.get()}, captureError=${captureErrorRef.get()})"
        }
        captureErrorRef.get()?.let { error("SBS capture failed: ${it.message}") }
        Thread.sleep(1500)
        val framesBeforeSeek = frameCount.get()
        val live = checkNotNull(lastStats.get()) { "No Mono2Stereo live stats received" }
        log(
            "LIVE_STATS backend=${live.backendLabel} active=${live.activeWidth}x${live.activeHeight} " +
                "latencyMs=${"%.2f".format(live.avgInferMs)} fps=${"%.1f".format(live.depthFps)} " +
                "error=${live.error} outputFrames=$framesBeforeSeek ambientPalette=${ambientPaletteCount.get()} " +
                "ambientField=${ambientFieldCount.get()}",
        )
        check(live.backendLabel.contains("Mono2Stereo")) { "Unexpected backend label: ${live.backendLabel}" }
        check(live.activeWidth == decW && live.activeHeight == decH) {
            "Decode plan mismatch: got ${live.activeWidth}x${live.activeHeight}, expected ${decW}x${decH}"
        }
        check(live.depthFps in 1f..65f) { "Unexpected live Mono2Stereo fps: ${live.depthFps}" }
        check(live.avgInferMs in 0.1f..200f) { "Unexpected live Mono2Stereo latency: ${live.avgInferMs}" }
        check(live.error == null) { "Native Mono2Stereo reported error: ${live.error}" }
        check(framesBeforeSeek >= 45) { "Too few rendered SBS frames: $framesBeforeSeek" }
        check(ambientPaletteCount.get() > 0 && ambientFieldCount.get() > 0) {
            "Ambient PhotonGlow extraction produced no updates"
        }
        lastPalette.get()?.let { pal ->
            val avg = pal.average.clamped()
            log(
                "AMBIENT_OK avgRgb=%.1f/%.1f/%.1f luma=%.1f top=%.1f/%.1f/%.1f".format(
                    avg.r * 255f,
                    avg.g * 255f,
                    avg.b * 255f,
                    avg.luma() * 255f,
                    pal.top.r * 255f,
                    pal.top.g * 255f,
                    pal.top.b * 255f,
                ),
            )
        }

        val seekFrameTarget = frameCount.get() + 20
        requestSeekCapture.set(seekFrameTarget)
        val seekPosted = CountDownLatch(1)
        mainHandler.post {
            runCatching { exoRef.get()?.seekTo(seekMs) }
            seekPosted.countDown()
        }
        check(seekPosted.await(3, TimeUnit.SECONDS))
        check(seekCaptureLatch.await(10, TimeUnit.SECONDS)) {
            "No SBS frame captured after seek (frames=${frameCount.get()}, stats=${lastStats.get()}, " +
                "captureError=${captureErrorRef.get()})"
        }
        captureErrorRef.get()?.let { error("SBS capture after seek failed: ${it.message}") }
        Thread.sleep(700)
        val framesAfterSeek = frameCount.get()
        val afterSeekStats = checkNotNull(lastStats.get())
        log(
            "SEEK_OK framesBefore=$framesBeforeSeek framesAfter=$framesAfterSeek " +
                "seekMs=$seekMs fps=${"%.1f".format(afterSeekStats.depthFps)} error=${afterSeekStats.error}",
        )
        check(framesAfterSeek >= seekFrameTarget + 3) {
            "Mono2Stereo output stalled after seek: $framesAfterSeek < $seekFrameTarget"
        }
        check(afterSeekStats.error == null) { "Native error after seek: ${afterSeekStats.error}" }
        lastPalette.get()?.let { pal ->
            val avg = pal.average.clamped()
            log(
                "AMBIENT_AFTER_SEEK_OK avgRgb=%.1f/%.1f/%.1f luma=%.1f".format(
                    avg.r * 255f,
                    avg.g * 255f,
                    avg.b * 255f,
                    avg.luma() * 255f,
                ),
            )
            check(avg.luma() > 0.02f) { "Ambient palette looks black after seek" }
        }

        val beforeModeChange = frameCount.get()
        processor.updateConfig(
            strength = 0.90f,
            feather = 0.10f,
            corner = 0.046f,
            sampleAmbientColor = true,
            aspect = videoW.toFloat() / videoH.toFloat(),
            transfer = aiToneTransfer,
            bt2020 = aiToneBt2020,
            cropLeft = 0f,
            cropTop = 0f,
            cropRight = 0f,
            cropBottom = 0f,
            videoFps = fps,
        )
        Thread.sleep(800)
        val afterModeChange = frameCount.get()
        log("MODE_UPDATE_OK frames=$beforeModeChange->$afterModeChange")
        check(afterModeChange > beforeModeChange + 3) { "No output frames after strength update" }

        val stopLatch = CountDownLatch(1)
        mainHandler.post {
            runCatching {
                exoRef.get()?.setVideoSurface(null)
                exoRef.get()?.release()
            }
            stopLatch.countDown()
        }
        stopLatch.await(5, TimeUnit.SECONDS)
        player = null
        exoRef.set(null)
        runCatching { renderers?.close() }
        renderers = null
        processor.close()
        proc = null
        Thread.sleep(700)
        capture?.close()
        capture = null

        val prefix = if (query != null) "ai_stereo_baxian" else "ai_stereo_native"
        val captured = checkNotNull(capturedFrame.get()) { "No SBS frame captured" }
        val bmp = captured.bitmap
        val metrics = analyzeSbsFrame(bmp)
        val pngFile = File(extDir, "${prefix}_sbs_sample.png")
        FileOutputStream(pngFile).use { bmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
        log(
            "SBS_FRAME_OK meanLuma=${"%.1f".format(metrics.meanLuma)} " +
                "meanLrDiff=${"%.2f".format(metrics.meanLrDiff)} bestShift=${metrics.bestShift} " +
                "zeroMad=${"%.2f".format(metrics.zeroShiftMad)} bestMad=${"%.2f".format(metrics.bestShiftMad)} " +
                "capture=${captured.meta} " +
                (captured.linearMean?.let { " linearMean=${"%.4f".format(it)} linearMax=${"%.4f".format(captured.linearMax ?: 0f)}" }
                    ?: "") +
                " saved=${pngFile.name}",
        )
        check(metrics.meanLuma > 10.0) {
            "Captured SBS frame looks black (meanLuma=${metrics.meanLuma})"
        }
        check(metrics.meanLrDiff > 1.0) {
            "Left/right eyes are effectively identical; no stereo disparity (diff=${metrics.meanLrDiff})"
        }
        captured.linearMean?.let { mean ->
            check(mean > 0.01f) { "Captured HDR linear output looks black (mean=$mean)" }
        }

        val afterCaptured = seekCapturedFrame.get()
        if (afterCaptured != null) {
            val afterBmp = afterCaptured.bitmap
            val afterMetrics = analyzeSbsFrame(afterBmp)
            val afterPng = File(extDir, "${prefix}_sbs_after_seek.png")
            FileOutputStream(afterPng).use { afterBmp.compress(Bitmap.CompressFormat.PNG, 95, it) }
            log(
                "SBS_AFTER_SEEK_OK meanLuma=${"%.1f".format(afterMetrics.meanLuma)} " +
                    "meanLrDiff=${"%.2f".format(afterMetrics.meanLrDiff)} " +
                    "capture=${afterCaptured.meta}" +
                    (afterCaptured.linearMean?.let {
                        " linearMean=${"%.4f".format(it)} linearMax=${"%.4f".format(afterCaptured.linearMax ?: 0f)}"
                    } ?: "") +
                    " saved=${afterPng.name}",
            )
            check(afterMetrics.meanLuma > 10.0) {
                "SBS frame after seek looks black (meanLuma=${afterMetrics.meanLuma})"
            }
            check(afterMetrics.meanLrDiff > 1.0) {
                "SBS frame after seek lost stereo disparity (diff=${afterMetrics.meanLrDiff})"
            }
            afterCaptured.linearMean?.let { mean ->
                check(mean > 0.01f) { "HDR linear output after seek looks black (mean=$mean)" }
            }
            afterBmp.recycle()
        }
        bmp.recycle()

        out.putString("report", sb.toString())
        inst.finish(Activity.RESULT_OK, out)
    } catch (t: Throwable) {
        Log.e("AiStereoDeviceTest", "FAILED", t)
        runCatching {
            mainHandler.post {
                runCatching { player?.setVideoSurface(null) }
                runCatching { player?.release() }
                runCatching { renderers?.close() }
            }
        }
        runCatching { proc?.close() }
        runCatching { capture?.close() }
        out.putString("error", "${t.javaClass.simpleName}: ${t.message}\n$sb")
        inst.finish(Activity.RESULT_CANCELED, out)
    }
}

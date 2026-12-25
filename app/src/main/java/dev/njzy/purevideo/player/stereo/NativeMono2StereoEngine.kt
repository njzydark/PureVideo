package dev.njzy.purevideo.player.stereo

import android.content.Context
import android.graphics.Rect
import android.hardware.DataSpace
import android.hardware.HardwareBuffer
import android.os.SystemClock
import android.util.Log
import android.view.Surface
import com.ss.android.spatial.videoplayer.mono2stereo.Mono2StereoJNI
import dev.njzy.purevideo.player.ShaderTransfer
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import org.json.JSONObject

private const val TAG = "PureVideoMono2Stereo"
private const val DATASPACE_TRANSFER_MASK = 0x07c00000
private const val SYSTEM_PLAYER_PACKAGE = "com.picoxr.videoplayer"
private const val SYSTEM_PLAYER_FALLBACK_APK = "/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk"
private const val MODEL_DIR_NAME = "mono2stereo"

data class AiStereoLiveStats(
    val backendLabel: String = "待启动",
    val activeWidth: Int = 0,
    val activeHeight: Int = 0,
    val avgInferMs: Float = 0f,
    val depthFps: Float = 0f,
    val error: String? = null,
)

internal data class Mono2StereoDecodePlan(
    val inputWidth: Int,
    val inputHeight: Int,
    val outputWidth: Int,
    val outputHeight: Int,
)

internal enum class Mono2StereoFrameRateSource {
    DECODER_TRACK,
    TIMESTAMP_STATISTICS,
    UNKNOWN,
}

/**
 * Mirrors the system player's decode-size policy:
 * - reject sources with any side > 4096 or >= 16,777,216 pixels
 * - scale high-frame-rate (>30 fps) sources whose short side exceeds 1440 px down to short side 1440
 */
internal fun resolveMono2StereoDecodePlan(sourceW: Int, sourceH: Int, fps: Float): Mono2StereoDecodePlan? {
    val w = sourceW.coerceAtLeast(1)
    val h = sourceH.coerceAtLeast(1)
    if (w > 4096 || h > 4096 || w.toLong() * h.toLong() >= 16_777_216L) return null
    var decW = w
    var decH = h
    val shortSide = min(w, h)
    if (fps.isFinite() && fps > 30f && shortSide > 1440) {
        val scale = 1440f / shortSide.toFloat()
        decW = max(1, (w * scale).roundToInt())
        decH = max(1, (h * scale).roundToInt())
    }
    return Mono2StereoDecodePlan(
        inputWidth = decW,
        inputHeight = decH,
        outputWidth = decW * 2,
        outputHeight = decH,
    )
}

/**
 * Mirrors VideoImageProduce.resolveAlgorithmFrameRate():
 * - DECODER_TRACK => positive fps (UNKNOWN/default <= 0 => 30), capped at 60
 * - TIMESTAMP_STATISTICS => negative fps (invalid => -30), capped at -60
 * - UNKNOWN => -30
 */
internal fun resolveMono2StereoAlgorithmFrameRate(fps: Float, source: Mono2StereoFrameRateSource): Float {
    val validFps = if (fps.isFinite() && fps > 0f) fps else 30f
    return when (source) {
        Mono2StereoFrameRateSource.UNKNOWN -> -30f
        Mono2StereoFrameRateSource.DECODER_TRACK -> min(validFps, 60f)
        Mono2StereoFrameRateSource.TIMESTAMP_STATISTICS ->
            if (fps.isFinite() && fps > 0f) -min(fps, 60f) else -30f
    }
}

/**
 * 1-second / >=10-frame timestamp statistics detector, ported from the system player.
 */
internal class Mono2StereoFrameRateDetector {
    private var completed = false
    private var startNs = 0L
    private var frameCount = 0
    var detectedFps: Float? = null
        private set

    fun addTimestamp(timestampNs: Long): Float? {
        if (completed || timestampNs <= 0L) return detectedFps
        if (startNs <= 0L) {
            startNs = timestampNs
            frameCount = 1
            return null
        }
        val elapsed = timestampNs - startNs
        if (elapsed < 0L) {
            reset()
            startNs = timestampNs
            frameCount = 1
            return null
        }
        val previousCount = frameCount
        frameCount++
        if (elapsed < 1_000_000_000L) return null
        if (frameCount < 10 || previousCount <= 0) {
            reset()
            return null
        }
        val raw = previousCount * 1_000_000_000f / elapsed.toFloat()
        if (!raw.isFinite() || raw < 1f || raw > 120f) {
            reset()
            return null
        }
        completed = true
        val aligned = alignToStandardFps(raw)
        detectedFps = aligned
        return aligned
    }

    fun reset() {
        completed = false
        startNs = 0L
        frameCount = 0
        detectedFps = null
    }

    companion object {
        internal fun alignToStandardFps(fps: Float): Float =
            when {
                abs(fps - 23.976f) < 0.5f -> 23.976f
                abs(fps - 24.0f) < 0.5f -> 24.0f
                abs(fps - 25.0f) < 0.5f -> 25.0f
                abs(fps - 29.97f) < 0.5f -> 29.97f
                abs(fps - 30.0f) < 0.8f -> 30.0f
                abs(fps - 50.0f) < 1.0f -> 50.0f
                abs(fps - 59.94f) < 1.0f -> 59.94f
                abs(fps - 60.0f) < 1.5f -> 60.0f
                abs(fps - 90.0f) < 2.0f -> 90.0f
                abs(fps - 120.0f) < 2.0f -> 120.0f
                else -> fps
            }
    }
}

internal fun resolveMono2StereoDataSpace(dataSpace: Int, inputTransferHint: Int, inputBt2020Hint: Boolean): Int {
    if (dataSpace != 0) return dataSpace
    val transfer =
        when (inputTransferHint) {
            ShaderTransfer.PQ -> DataSpace.TRANSFER_ST2084
            ShaderTransfer.HLG -> DataSpace.TRANSFER_HLG
            else -> return 0
        }
    val standard = if (inputBt2020Hint) DataSpace.STANDARD_BT2020 else DataSpace.STANDARD_BT709
    return standard or transfer or DataSpace.RANGE_FULL
}

internal fun buildMono2StereoMetadataJson(
    timestampNs: Long,
    cropRect: Rect?,
    dataSpace: Int,
    transform: Int?,
    sourceFps: Float?,
    sourceFpsSource: Mono2StereoFrameRateSource,
    inputTransferHint: Int,
    inputBt2020Hint: Boolean,
    staticHdrMetadata: JSONObject?,
): String {
    val root = JSONObject()
    root.put("display_timestamp", timestampNs)
    if (sourceFps != null && sourceFps > 0f) {
        root.put("source_frame_rate", sourceFps.toDouble())
        root.put("source_frame_rate_source", sourceFpsSource.name)
    }
    if (transform != null) root.put("transform", transform)
    if (cropRect != null) {
        root.put(
            "crop_rect",
            JSONObject()
                .put("left", cropRect.left)
                .put("top", cropRect.top)
                .put("right", cropRect.right)
                .put("bottom", cropRect.bottom),
        )
    }
    val ds = resolveMono2StereoDataSpace(dataSpace, inputTransferHint, inputBt2020Hint)
    if (ds != 0) {
        root.put("data_space", ds)
        val transfer = ds and DATASPACE_TRANSFER_MASK
        val hdrType =
            when (transfer) {
                DataSpace.TRANSFER_ST2084 -> "HDR10"
                DataSpace.TRANSFER_HLG -> "HLG"
                else -> "SDR"
            }
        val hdr = JSONObject().put("type", hdrType)
        if (hdrType == "HDR10" && staticHdrMetadata != null) {
            hdr.put("static_metadata", staticHdrMetadata)
        }
        root.put("hdr", hdr)
    }
    return root.toString()
}

/**
 * Best-effort reflection bridge to PICO's hidden `android.view.SpaceSurface` HDR metadata helpers.
 * If unavailable (e.g. user build restriction), native still receives `data_space` and HDR type and
 * applies its own EGL colorspace; static metadata is simply omitted.
 */
internal object SpaceSurfaceHdrMetadataReader {
    private val getterFailed = AtomicBoolean(false)
    private val setterFailed = AtomicBoolean(false)
    private val spaceSurfaceClass: Class<*>? by lazy { runCatching { Class.forName("android.view.SpaceSurface") }.getOrNull() }
    private val getHdrMetadataMethod by lazy {
        runCatching {
            spaceSurfaceClass?.findMethod("getHdrMetadata", Surface::class.java)
        }.getOrNull()
    }
    private val setSmpte2086Method by lazy {
        runCatching { spaceSurfaceClass?.findSetter("setSmpte2086Metadata") }.getOrNull()
    }
    private val setCta8613Method by lazy {
        runCatching { spaceSurfaceClass?.findSetter("setCta8613Metadata") }.getOrNull()
    }
    private val setHdr10PlusMethod by lazy {
        runCatching { spaceSurfaceClass?.findSetter("setHdr10PlusMetadata") }.getOrNull()
    }

    fun read(surface: Surface?): JSONObject? {
        if (surface == null || getterFailed.get()) return null
        val method = getHdrMetadataMethod ?: return null
        return runCatching {
            val hdr = method.invoke(null, surface) ?: return null
            val smpte = field(hdr, "smpte2086")
            val cta = field(hdr, "cta8613")
            if (smpte == null && cta == null) return null
            val out = JSONObject()
            if (smpte != null) {
                out.put(
                    "display_primaries",
                    JSONObject()
                        .put("r", xy(smpte, "primaryRedX", "primaryRedY"))
                        .put("g", xy(smpte, "primaryGreenX", "primaryGreenY"))
                        .put("b", xy(smpte, "primaryBlueX", "primaryBlueY")),
                )
                out.put("white_point", xy(smpte, "whitePointX", "whitePointY"))
                out.put("max_luminance", floatField(smpte, "maxLuminance").toDouble())
                out.put("min_luminance", floatField(smpte, "minLuminance").toDouble())
            }
            if (cta != null) {
                out.put("max_content_light_level", floatField(cta, "maxContentLightLevel").toDouble())
                out.put("max_frame_average_light_level", floatField(cta, "maxFrameAverageLightLevel").toDouble())
            }
            out.takeIf { it.length() > 0 }
        }.getOrElse { err ->
            getterFailed.set(true)
            Log.w(TAG, "SpaceSurface HDR metadata reflection unavailable: ${err.message}")
            null
        }
    }

    /**
     * Mirrors SurfaceHdrMetadataReader.copyHDRMetaToSurface on PICO OS so static HDR10+ / SMPTE2086 /
     * CTA861.3 metadata follows the frame from the decoder input Surface to the final display Surface.
     */
    fun copyHdrMetaToSurface(source: Surface?, output: Surface?): Boolean {
        if (source == null || output == null) return false
        if (getterFailed.get() || setterFailed.get()) return true
        val getter = getHdrMetadataMethod ?: return true
        val smpteSetter = setSmpte2086Method ?: return false
        val ctaSetter = setCta8613Method ?: return false
        val hdr10PlusSetter = setHdr10PlusMethod ?: return false
        return runCatching {
            val hdr = getter.invoke(null, source) ?: return false
            smpteSetter.invoke(null, output, field(hdr, "smpte2086"))
            ctaSetter.invoke(null, output, field(hdr, "cta8613"))
            hdr10PlusSetter.invoke(null, output, field(hdr, "hdr10Plus"))
            true
        }.getOrElse { err ->
            setterFailed.set(true)
            Log.w(TAG, "SpaceSurface HDR metadata copy unavailable: ${err.message}")
            true
        }
    }

    private fun field(obj: Any, name: String): Any? {
        var cls: Class<*>? = obj.javaClass
        while (cls != null && cls != Any::class.java) {
            val declared = runCatching { cls!!.getDeclaredField(name) }.getOrNull()
            if (declared != null) {
                return runCatching {
                    declared.isAccessible = true
                    declared.get(obj)
                }.getOrNull()
            }
            cls = cls.superclass
        }
        return runCatching {
            obj.javaClass.getMethod("get${name.replaceFirstChar { it.uppercase() }}").invoke(obj)
        }.getOrNull()
    }

    private fun floatField(obj: Any, name: String): Float = (field(obj, name) as? Number)?.toFloat() ?: 0f

    private fun xy(obj: Any, x: String, y: String): JSONObject =
        JSONObject().put("x", floatField(obj, x).toDouble()).put("y", floatField(obj, y).toDouble())

    private fun Class<*>.findMethod(name: String, vararg parameterTypes: Class<*>): java.lang.reflect.Method {
        var cls: Class<*>? = this
        while (cls != null) {
            val method = runCatching { cls!!.getDeclaredMethod(name, *parameterTypes) }.getOrNull()
            if (method != null) {
                method.isAccessible = true
                return method
            }
            cls = cls.superclass
        }
        return getMethod(name, *parameterTypes).also { it.isAccessible = true }
    }

    private fun Class<*>.findSetter(name: String): java.lang.reflect.Method {
        var cls: Class<*>? = this
        while (cls != null) {
            val method =
                cls!!.declaredMethods.firstOrNull {
                    it.name == name && it.parameterTypes.size == 2 && it.parameterTypes[0] == Surface::class.java
                }
            if (method != null) {
                method.isAccessible = true
                return method
            }
            cls = cls.superclass
        }
        error("Missing SpaceSurface setter $name")
    }
}

internal interface NativeMono2StereoSession {
    val context: Context

    fun onNativeProcessed(frameIdx: Int)
}

/**
 * Process-wide owner of the Mono2Stereo native algorithm and output surface.
 *
 * The system player keeps a single process-wide native pipeline (model + QNN HTP context) and
 * swaps only the attached output surface/decoder session. Keeping the native pipeline warm across
 * 3D on/off toggles avoids multi-second re-initialization on every switch.
 */
internal object NativeMono2StereoRuntime {
    private const val RESULT_NOT_ACTIVE = -99
    private val lock = Any()
    private val jni by lazy { Mono2StereoJNI() }
    private val nextFrameIdx = AtomicInteger(1)
    private var initialized = false
    @Volatile private var activeSession: NativeMono2StereoSession? = null

    fun nextFrameIndex(): Int = nextFrameIdx.getAndIncrement()

    fun ensureInitialized(context: Context): Int =
        synchronized(lock) {
            ensureInitializedLocked(context.applicationContext)
        }

    private fun ensureInitializedLocked(appContext: Context): Int {
        if (initialized) return 0
        val baseDir =
            try {
                prepareModel(appContext)
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to prepare Mono2Stereo model: ${t.message}")
                return -1001
            }
        val configPath = File(baseDir, "mono2stereo_sv_module.cpt").absolutePath
        val t0 = SystemClock.elapsedRealtime()
        val rc =
            try {
                jni.tryStartMono2StereoPipeline(configPath, baseDir.absolutePath, baseDir.absolutePath)
            } catch (t: Throwable) {
                Log.e(TAG, "tryStartMono2StereoPipeline threw", t)
                -1002
            }
        val elapsed = SystemClock.elapsedRealtime() - t0
        Log.i(TAG, "tryStartMono2StereoPipeline rc=$rc elapsedMs=$elapsed")
        if (rc == 0) {
            initialized = true
            runCatching {
                jni.setProcessCallback(
                    object : Mono2StereoJNI.ProcessCallback {
                        override fun onProcessResult(frameIdx: Int, resultData: ByteArray) {
                            activeSession?.onNativeProcessed(frameIdx)
                        }
                    },
                )
            }.onFailure { Log.w(TAG, "setProcessCallback failed", it) }
            runCatching {
                jni.procMono2StereoTracker(
                    object : Mono2StereoJNI.TrackerCallback {
                        override fun onTrackerEvent(eventName: String, eventData: String) {
                            Log.d(TAG, "tracker event=$eventName data=$eventData")
                        }
                    },
                )
            }.onFailure { Log.w(TAG, "procMono2StereoTracker failed", it) }
            runCatching { jni.setStringOption("feathering", "0") }
                .onFailure { Log.w(TAG, "setStringOption(feathering) failed", it) }
        }
        return rc
    }

    fun registerSession(
        session: NativeMono2StereoSession,
        sbsSurface: Surface,
        sbsWidth: Int,
        sbsHeight: Int,
    ): Int {
        synchronized(lock) {
            val initRc = ensureInitializedLocked(session.context.applicationContext)
            if (initRc != 0) return initRc
            activeSession = session
            val setupRc =
                runCatching { jni.setupSurface(sbsSurface, sbsWidth, sbsHeight) }
                    .getOrElse { err ->
                        Log.e(TAG, "setupSurface threw", err)
                        -1003
                    }
            Log.i(
                TAG,
                "setupSurface rc=$setupRc size=${sbsWidth}x${sbsHeight} surfaceValid=${sbsSurface.isValid}",
            )
            if (setupRc != 0) activeSession = null
            return setupRc
        }
    }

    fun unregisterSession(session: NativeMono2StereoSession) {
        synchronized(lock) {
            if (activeSession !== session) return
            activeSession = null
            runCatching { jni.threadSafeResetQueue(-1) }
            runCatching { jni.setupSurface(null, 0, 0) }
        }
    }

    fun resetQueue() {
        runCatching { jni.threadSafeResetQueue(-1) }
    }

    fun submit(
        session: NativeMono2StereoSession,
        frameIdx: Int,
        width: Int,
        height: Int,
        stereoMode: Float,
        seek: Int,
        minFrameIdx: Int,
        algorithmFrameRate: Float,
        inputBuffer: HardwareBuffer,
        metadataJson: String,
    ): Int {
        if (activeSession !== session) return RESULT_NOT_ACTIVE
        return runCatching {
            jni.procMono2StereoPipeline(
                frameIdx = frameIdx,
                imgData = ByteArray(0),
                width = width,
                height = height,
                mode = stereoMode,
                seek = seek,
                min_idx = minFrameIdx,
                frame_rate = algorithmFrameRate,
                javaHardwareBuffer = inputBuffer,
                javaHardwareBufferOut = null,
                frameMetadataJson = metadataJson,
            )
        }.getOrElse { err ->
            Log.e(TAG, "procMono2StereoPipeline threw", err)
            -1003
        }
    }

    fun setStringOption(key: String, value: String): Int =
        runCatching { jni.setStringOption(key, value) }.getOrDefault(-1)

    private fun prepareModel(context: Context): File {
        val target = File(context.filesDir, MODEL_DIR_NAME)
        val apks = resolveSystemPlayerApks(context)
        if (apks.isNotEmpty()) {
            val startMs = SystemClock.elapsedRealtime()
            for (apk in apks) {
                if (Mono2StereoModelStore.prepareFromApk(apk, target)) {
                    val version = Mono2StereoModelStore.readDirVersion(target) ?: "unknown"
                    Log.i(
                        TAG,
                        "Mono2Stereo model ready source=system_player version=$version " +
                            "elapsedMs=${SystemClock.elapsedRealtime() - startMs}",
                    )
                    return target
                }
            }
            if (Mono2StereoModelStore.isModelDirUsable(target)) {
                val version = Mono2StereoModelStore.readDirVersion(target) ?: "unknown"
                Log.w(
                    TAG,
                    "System player model extraction failed; trying cached Mono2Stereo model version=$version",
                )
                return target
            }
            Log.w(TAG, "No usable Mono2Stereo model found in system player APKs")
        } else {
            Log.w(TAG, "System player APK unavailable for Mono2Stereo model extraction")
        }
        if (Mono2StereoModelStore.isModelDirUsable(target)) {
            val version = Mono2StereoModelStore.readDirVersion(target) ?: "unknown"
            Log.w(TAG, "Using cached Mono2Stereo model without source APK version=$version")
            return target
        }
        throw IllegalStateException("Mono2Stereo model unavailable")
    }

    private fun resolveSystemPlayerApks(context: Context): List<File> {
        val paths = LinkedHashSet<String>()
        runCatching {
            val info = context.packageManager.getApplicationInfo(SYSTEM_PLAYER_PACKAGE, 0)
            info.sourceDir?.takeIf { it.isNotBlank() }?.let(paths::add)
            info.splitSourceDirs?.forEach { path ->
                if (path.isNotBlank()) paths.add(path)
            }
        }.onFailure { err ->
            Log.w(TAG, "System player package query unavailable (${err.javaClass.simpleName})")
        }
        val fallback = File(SYSTEM_PLAYER_FALLBACK_APK)
        if (fallback.isFile) paths.add(fallback.absolutePath)
        return paths.map(::File).filter { it.isFile }
    }
}

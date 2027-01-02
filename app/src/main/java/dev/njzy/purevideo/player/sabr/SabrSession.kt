package dev.njzy.purevideo.player.sabr

import android.util.Log
import dev.njzy.purevideo.core.plugin.DeviceHardwareCodecCaps
import dev.njzy.purevideo.core.plugin.PluginFormatSpec
import dev.njzy.purevideo.core.plugin.PluginSabrSpec
import dev.njzy.purevideo.core.source.client
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

data class SabrSegment(
    val formatId: SabrFormatId,
    val isInit: Boolean,
    val segmentNumber: Int,
    val startMs: Long,
    val durationMs: Long,
    val timeRange: SabrTimeRange?,
    val data: ByteArray,
    val chunks: List<ByteArray> = if (data.isEmpty()) emptyList() else listOf(data),
    val totalBytes: Int = data.size,
)

/**
 * Strictly O(N) slab-based byte accumulator using fixed 64 KiB chunks.
 * Eliminates `ByteArrayOutputStream` doubling reallocations (e.g. 64 KiB -> 32 MiB = ~80 MiB
 * garbage per 16.5 MiB 4K segment) and avoids Android ART Large Object Space GC pauses.
 */
internal class ChunkedSegmentBuffer(
    private val slabSize: Int = 65_536,
) {
    private val slabs = ArrayList<ByteArray>(16)
    private var currentSlab: ByteArray? = null
    private var currentPos: Int = 0
    var totalBytes: Int = 0
        private set

    fun write(src: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        var srcPos = offset
        var remaining = length
        while (remaining > 0) {
            var slab = currentSlab
            if (slab == null || currentPos >= slab.size) {
                slab = ByteArray(slabSize)
                slabs.add(slab)
                currentSlab = slab
                currentPos = 0
            }
            val take = minOf(remaining, slab.size - currentPos)
            System.arraycopy(src, srcPos, slab, currentPos, take)
            srcPos += take
            currentPos += take
            remaining -= take
            totalBytes += take
        }
    }

    /** Returns finished slabs with the trailing slab trimmed to exact length (zero intermediate copies). */
    fun toTrimmedChunks(): List<ByteArray> {
        if (totalBytes == 0 || slabs.isEmpty()) return emptyList()
        val lastIdx = slabs.size - 1
        val last = slabs[lastIdx]
        if (currentPos < last.size) {
            slabs[lastIdx] = last.copyOf(currentPos)
        }
        return slabs
    }

    /** Materializes contiguous bytes only when needed (e.g. tiny init segments or non-streaming callers). */
    fun toContiguousByteArray(): ByteArray {
        if (totalBytes == 0) return ByteArray(0)
        if (slabs.size == 1 && currentPos == slabs[0].size) return slabs[0]
        val out = ByteArray(totalBytes)
        var dst = 0
        for (i in slabs.indices) {
            val slab = slabs[i]
            val len = if (i == slabs.lastIndex) currentPos else slab.size
            System.arraycopy(slab, 0, out, dst, len)
            dst += len
        }
        return out
    }
}

/**
 * Optional zero-copy streaming sink allowing [SabrMediaSource] to pipe incoming UMP `MEDIA`
 * bytes straight into Media3 extractors as 8 KiB pooled chunks without accumulating a full
 * 16+ MB 4K segment in RAM first.
 */
interface SabrStreamingSink {
    /**
     * Invoked when `MEDIA_HEADER` arrives for a non-init, non-duplicate segment.
     * Return `true` to receive incremental [onSegmentChunk] / [onSegmentComplete] / [onSegmentAborted]
     * callbacks instead of buffering the entire segment inside [SabrSession].
     */
    fun onSegmentStart(
        formatId: SabrFormatId,
        segmentNumber: Int,
        startMs: Long,
        durationMs: Long,
        cachedInitSegment: ByteArray?,
    ): Boolean

    fun onSegmentChunk(formatId: SabrFormatId, data: ByteArray, offset: Int, length: Int)

    fun onSegmentComplete(formatId: SabrFormatId, segmentNumber: Int)

    fun onSegmentAborted(formatId: SabrFormatId, cachedInitSegment: ByteArray?)
}

data class SabrBatchResult(
    val segments: List<SabrSegment>,
    val deliveredSegmentCount: Int = segments.size,
    val redirected: Boolean = false,
    val reloadRequested: Boolean = false,
    val contextUpdated: Boolean = false,
    val poTokenRefreshed: Boolean = false,
    val streamProtectionStatus: Int = 0,
    val streamProtectionFatal: Boolean = false,
    val sabrError: SabrError? = null,
    val serverSeekMs: Long? = null,
    val backoffMs: Long = 0L,
    val reachedEndOfStream: Boolean = false,
)

interface SabrHttpClient {
    fun postAbr(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
        onStream: (InputStream) -> Unit,
    )

    fun cancelActive() {}
}

class SabrHttpException(
    val statusCode: Int,
    message: String = "SABR HTTP $statusCode",
) : IOException(message)

class OkHttpSabrHttpClient(
    baseClient: OkHttpClient = client,
) : SabrHttpClient {
    private val http: OkHttpClient =
        baseClient
            .newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

    @Volatile private var activeCall: Call? = null

    override fun postAbr(
        url: String,
        body: ByteArray,
        headers: Map<String, String>,
        onStream: (InputStream) -> Unit,
    ) {
        val req =
            Request.Builder()
                .url(url)
                .apply {
                    headers.forEach { (k, v) -> header(k, v) }
                    header("Content-Type", "application/x-protobuf")
                    header("Accept", "application/vnd.yt-ump")
                    header("Accept-Encoding", "identity")
                }
                .post(body.toRequestBody("application/x-protobuf".toMediaType()))
                .build()
        val call = http.newCall(req)
        activeCall = call
        try {
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw SabrHttpException(resp.code)
                }
                val stream = resp.body?.byteStream() ?: throw IOException("Empty SABR response body")
                onStream(stream)
            }
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    override fun cancelActive() {
        runCatching { activeCall?.cancel() }
    }
}

data class SelectedSabrTrackPair(
    val video: PluginFormatSpec?,
    val audio: PluginFormatSpec?,
)

/**
 * Returns `true` only for standard audio formats supported by both Android Media3's
 * [FragmentedMp4Extractor] / [MatroskaExtractor] and YouTube SABR's standard audio capability
 * advertisement (AAC `mp4a`, WebM `opus`, Dolby `ec-3`/`ac-3`).
 *
 * Strictly excludes YouTube's IAMF / Eclipsa Audio immersive multi-stream Opus (`itag 773`,
 * `codecs="iamf..."`, or experimental `opus` inside `audio/mp4`): without IAMF capability
 * negotiation YouTube's SABR server rejects `itag 773` with `SABR error 3: sabr.no_audio_selected`
 * and Media3's MP4 extractor cannot decode IAMF.
 */
fun isSabrPlayableAudioFormat(fmt: PluginFormatSpec): Boolean {
    if (fmt.itag <= 0) return false
    if (fmt.itag == 773) return false
    val c = fmt.codecs.lowercase()
    val m = fmt.mimeType.lowercase()
    if ("iamf" in c || "iamf" in m) return false
    if (c.contains("mp4a.40.42")) return false // xHE-AAC / USAC not universally supported
    if (m.contains("mp4")) {
        return c.contains("mp4a") || c.contains("ec-3") || c.contains("ac-3")
    }
    if (m.contains("webm")) {
        return c.contains("opus")
    }
    return false
}

/**
 * Picks the best compatible playable SABR audio track for a given video format, preferring the
 * same container when available (`webm` -> WebM Opus 251, `mp4` -> MP4 AAC 140/258) and safely
 * falling back to any playable audio track (e.g. MP4 video + WebM Opus) while excluding IAMF/773.
 */
fun pickBestSabrAudioForVideo(
    audioFormats: List<PluginFormatSpec>,
    video: PluginFormatSpec?,
    excludeAudioItags: Set<Int> = emptySet(),
): PluginFormatSpec? {
    val candidates =
        audioFormats.filter { isSabrPlayableAudioFormat(it) && it.itag !in excludeAudioItags }
    if (candidates.isEmpty()) return null
    val wantWebm = video?.mimeType?.contains("webm", ignoreCase = true) == true
    val sameContainer =
        candidates.filter { it.mimeType.contains("webm", ignoreCase = true) == wantWebm }
    val pool = if (sameContainer.isNotEmpty()) sameContainer else candidates
    return pool.maxByOrNull { fmt ->
        val c = fmt.codecs.lowercase()
        val codecScore =
            when {
                c.contains("mp4a.40.2") || fmt.itag == 140 -> 45_000L // rock-solid stereo AAC-LC
                c.contains("mp4a") -> 42_000L
                c.contains("opus") -> 40_000L
                c.contains("ec-3") -> 35_000L
                c.contains("ac-3") -> 32_000L
                else -> 20_000L
            }
        codecScore + (fmt.bitrate / 100L)
    }
}

/**
 * Selects optimal video + audio formats for SABR playback up to 4K HDR10/HLG across
 * AV1 (`av01`), VP9 (`vp9`/`vp09`), H.264/AVC (`avc1`) + AAC (`mp4a`) / Opus (`opus`),
 * preferring hardware-accelerated decoders on the active device when auto-selecting and
 * rejecting unsupported IAMF / `itag 773` audio tracks.
 */
fun selectSabrTrackPair(
    videoFormats: List<PluginFormatSpec>,
    audioFormats: List<PluginFormatSpec>,
    preferredVideoItag: Int = 0,
    preferredAudioItag: Int = 0,
    hardwareCodecs: DeviceHardwareCodecCaps = DeviceHardwareCodecCaps.detect(),
): SelectedSabrTrackPair {
    val supportedVideo =
        videoFormats.filter { fmt ->
            val c = fmt.codecs.lowercase()
            val m = fmt.mimeType.lowercase()
            fmt.itag > 0 &&
                (m.contains("mp4") || m.contains("webm")) &&
                (c.contains("av01") || c.contains("vp9") || c.contains("vp09") || c.contains("avc1") || c.contains("hev1") || c.contains("hvc1"))
        }
    val chosenVideo =
        supportedVideo.firstOrNull { preferredVideoItag > 0 && it.itag == preferredVideoItag }
            ?: supportedVideo.maxByOrNull { fmt ->
                val heightScore = fmt.height.coerceAtMost(4320).toLong() * 100_000L
                val isHdr = fmt.isHdr || fmt.hdrTag.isNotBlank()
                val hdrScore = if (isHdr) 50_000L else 0L
                val hwAccelerated = hardwareCodecs.isHardwareAccelerated(fmt.codecs, is10Bit = isHdr)
                val hwScore = if (hwAccelerated) 40_000L else 0L
                val codecScore =
                    when {
                        fmt.codecs.contains("av01", ignoreCase = true) -> 30_000L
                        fmt.codecs.contains("vp9", ignoreCase = true) || fmt.codecs.contains("vp09", ignoreCase = true) -> 25_000L
                        fmt.codecs.contains("avc1", ignoreCase = true) -> 20_000L
                        else -> 10_000L
                    }
                val containerScore = if (fmt.mimeType.contains("mp4", ignoreCase = true)) 2_000L else 1_000L
                val fpsScore = fmt.fps.coerceAtMost(120).toLong() * 100L
                heightScore + hdrScore + hwScore + codecScore + containerScore + fpsScore + (fmt.bitrate / 10_000L)
            }

    val supportedAudio = audioFormats.filter { isSabrPlayableAudioFormat(it) }
    val chosenAudio =
        supportedAudio.firstOrNull { preferredAudioItag > 0 && it.itag == preferredAudioItag }
            ?: pickBestSabrAudioForVideo(supportedAudio, chosenVideo)

    return SelectedSabrTrackPair(video = chosenVideo, audio = chosenAudio)
}

data class SabrFallbackPlan(
    val updatedDescriptor: dev.njzy.purevideo.core.plugin.PluginPlaybackDescriptor,
    val triedAudioItag: Int? = null,
    val triedVideoItag: Int? = null,
    val usedDirectFallback: Boolean = false,
    val toastMessage: String,
    val newWidth: Int = 0,
    val newHeight: Int = 0,
)

const val MAX_SABR_AUDIO_FALLBACKS = 2
const val MAX_SABR_VIDEO_FALLBACKS = 2

enum class SabrFailureKind {
    AUDIO_TRACK,
    VIDEO_FORMAT,
    SESSION_OR_TRANSPORT,
}

/**
 * Classifies a SABR playback failure so format-level recovery never blindly loops through 20+
 * resolutions on HTTP 403/400/429, stream-protection rejections, network timeouts, or session
 * errors (which previously caused 21-24 rapid ExoPlayer rebuilds and amplified YouTube rate limits).
 */
fun classifySabrFallbackFailure(
    errorMessage: String,
    isAudioError: Boolean,
): SabrFailureKind {
    val msgLower = errorMessage.lowercase()
    val isNoAudioError =
        isAudioError ||
            "no_audio_selected" in msgLower ||
            "audio_selected" in msgLower ||
            ("audio" in msgLower && "sabr error" in msgLower)
    if (isNoAudioError) return SabrFailureKind.AUDIO_TRACK

    val isHttpOrProtectionOrNetwork =
        "stream protection rejected" in msgLower ||
            "status=3" in msgLower ||
            "sabr http " in msgLower ||
            "empty sabr response" in msgLower ||
            "unknownhost" in msgLower ||
            "sockettimeout" in msgLower ||
            "connectexception" in msgLower ||
            "sslhandshake" in msgLower ||
            "failed to connect" in msgLower ||
            "connection reset" in msgLower ||
            "network is unreachable" in msgLower ||
            "error_code_io_network" in msgLower ||
            "error_code_io_bad_http_status" in msgLower ||
            "login_required" in msgLower ||
            "sign in" in msgLower
    if (isHttpOrProtectionOrNetwork) return SabrFailureKind.SESSION_OR_TRANSPORT

    val isNonTrackSabrError =
        "sabr error" in msgLower &&
            "video" !in msgLower &&
            "format" !in msgLower &&
            "codec" !in msgLower &&
            "selected" !in msgLower
    if (isNonTrackSabrError) return SabrFailureKind.SESSION_OR_TRANSPORT

    return SabrFailureKind.VIDEO_FORMAT
}

private fun sabrCodecFamilyKey(codecs: String): String {
    val c = codecs.lowercase()
    return when {
        "av01" in c || "av1" in c -> "av1"
        "vp09" in c || "vp9" in c -> "vp9"
        "hev1" in c || "hvc1" in c || "hevc" in c -> "hevc"
        "avc1" in c || "h264" in c -> "avc"
        else -> c.substringBefore('.')
    }
}

/**
 * Bounded, error-classified automatic recovery when a `UMP_SABR` playback attempt fails:
 * 1. **Session / HTTP / protection / network errors** (`SABR HTTP 4xx/5xx`, `status=3`, timeouts,
 *    non-track `SABR error`): **ZERO** format/itag traversal — skips straight to last-resort direct
 *    fallback (if present) or fails cleanly.
 * 2. **Audio-only SABR error** (e.g. `sabr.no_audio_selected` or audio decode error): keeps the
 *    exact same 4K/HDR video track and swaps ONLY to the next untried playable audio track
 *    (capped at [MAX_SABR_AUDIO_FALLBACKS]).
 * 3. **Video / codec / extractor error**: switches to the next untried video format, preferring a
 *    different codec family first (e.g. `AV1 -> VP9 -> AVC`, capped at [MAX_SABR_VIDEO_FALLBACKS]),
 *    updating `selectedQualityId` and pairing a compatible playable audio track.
 * 4. **Direct progressive fallback (last resort ONLY)**: clears `selectedQualityId` so the Quality
 *    panel never falsely claims 4K HDR while playing fallback SDR.
 */
fun selectNextPluginSabrFallback(
    currentDesc: dev.njzy.purevideo.core.plugin.PluginPlaybackDescriptor,
    errorMessage: String,
    isAudioError: Boolean,
    triedVideoItags: Set<Int>,
    triedAudioItags: Set<Int>,
    alreadyTriedDirectFallback: Boolean,
): SabrFallbackPlan? {
    val sabr = currentDesc.sabr ?: return null
    val failureKind = classifySabrFallbackFailure(errorMessage, isAudioError)
    val curVideoItag = sabr.selectedVideoItag
    val curAudioItag = sabr.selectedAudioItag
    val curVideoSpec = sabr.videoFormats.firstOrNull { it.itag == curVideoItag }

    if (failureKind != SabrFailureKind.SESSION_OR_TRANSPORT) {
        // Tier 1: Audio-only switch — preserve exact 4K/HDR video track!
        if (failureKind == SabrFailureKind.AUDIO_TRACK && curVideoItag > 0 && triedAudioItags.size < MAX_SABR_AUDIO_FALLBACKS) {
            val nextExcludeAudio = triedAudioItags + curAudioItag
            val altAudio = pickBestSabrAudioForVideo(sabr.audioFormats, curVideoSpec, nextExcludeAudio)
            if (altAudio != null && altAudio.itag != curAudioItag) {
                val updated =
                    currentDesc.copy(
                        sabr = sabr.copy(selectedAudioItag = altAudio.itag),
                    )
                val codecTag =
                    when {
                        altAudio.codecs.contains("mp4a", ignoreCase = true) -> "AAC"
                        altAudio.codecs.contains("opus", ignoreCase = true) -> "Opus"
                        else -> "备用音轨"
                    }
                return SabrFallbackPlan(
                    updatedDescriptor = updated,
                    triedAudioItag = curAudioItag,
                    toastMessage = "音轨兼容切换 · $codecTag",
                    newWidth = curVideoSpec?.width ?: 0,
                    newHeight = curVideoSpec?.height ?: 0,
                )
            }
        }

        // Tier 2: Bounded video codec/format fallback (prefer untried codec families first: AV1 -> VP9 -> AVC, max 2 swaps)
        if (triedVideoItags.size < MAX_SABR_VIDEO_FALLBACKS) {
            val nextExcludeVideo = triedVideoItags + curVideoItag
            val triedCodecFamilies =
                sabr.videoFormats
                    .filter { it.itag in nextExcludeVideo }
                    .mapNotNull { sabrCodecFamilyKey(it.codecs).takeIf { k -> k.isNotEmpty() } }
                    .toSet()
            val untriedVideos = sabr.videoFormats.filter { fmt -> fmt.itag > 0 && fmt.itag !in nextExcludeVideo }
            val nextVideo =
                untriedVideos.firstOrNull { fmt ->
                    val fam = sabrCodecFamilyKey(fmt.codecs)
                    fam.isNotEmpty() && fam !in triedCodecFamilies
                } ?: untriedVideos.firstOrNull()
            if (nextVideo != null) {
                val pairedAudio =
                    pickBestSabrAudioForVideo(
                        sabr.audioFormats,
                        nextVideo,
                        excludeAudioItags =
                            if (failureKind == SabrFailureKind.AUDIO_TRACK) triedAudioItags + curAudioItag
                            else triedAudioItags,
                    ) ?: pickBestSabrAudioForVideo(sabr.audioFormats, nextVideo)
                if (pairedAudio != null) {
                    val updated =
                        currentDesc.copy(
                            selectedQualityId = nextVideo.qualityId.ifBlank { nextVideo.itag.toString() },
                            sabr =
                                sabr.copy(
                                    selectedVideoItag = nextVideo.itag,
                                    selectedAudioItag = pairedAudio.itag,
                                ),
                        )
                    val lbl = nextVideo.label.ifBlank { "${nextVideo.height}p" }
                    return SabrFallbackPlan(
                        updatedDescriptor = updated,
                        triedVideoItag = curVideoItag,
                        triedAudioItag = if (failureKind == SabrFailureKind.AUDIO_TRACK) curAudioItag else null,
                        toastMessage = "画质兼容切换 · $lbl",
                        newWidth = nextVideo.width,
                        newHeight = nextVideo.height,
                    )
                }
            }
        }
    }

    // Tier 3 (Last resort): Direct fallback URL (e.g. 360p muxed) — clear selectedQualityId so
    // the Quality panel and HDR colorHint never falsely claim 4K HDR10 while playing fallback SDR.
    if (!alreadyTriedDirectFallback && currentDesc.fallbackVideoUrl.isNotBlank()) {
        val fallbackTransport =
            if (currentDesc.fallbackAudioUrl.isNotBlank())
                dev.njzy.purevideo.core.plugin.PluginStreamTransport.DUAL_STREAM
            else dev.njzy.purevideo.core.plugin.PluginStreamTransport.PROGRESSIVE
        val fallbackDesc =
            currentDesc.copy(
                transport = fallbackTransport,
                videoUrl = currentDesc.fallbackVideoUrl,
                audioUrl = currentDesc.fallbackAudioUrl,
                videoUrls = listOf(currentDesc.fallbackVideoUrl),
                audioUrls = listOfNotNull(currentDesc.fallbackAudioUrl.takeIf { it.isNotBlank() }),
                selectedQualityId = "",
            )
        return SabrFallbackPlan(
            updatedDescriptor = fallbackDesc,
            usedDirectFallback = true,
            toastMessage = "SABR 回退兼容直链播放中…",
        )
    }

    return null
}

/**
 * Pure-Kotlin stateful SABR session driver handling:
 * - `VideoPlaybackAbrRequest` construction (buffered ranges, init format requests, selected formats)
 * - UMP response demultiplexing (`MediaHeader` + `Media` + `MediaEnd`)
 * - `SabrRedirect`, `NextRequestPolicy` cookie & backoff, `SabrContextUpdate` / `SendingPolicy`,
 *   `FormatInitializationMetadata` duration/end-segment tracking, `SabrSeek`, and `ReloadPlaybackContext`
 * - Accurate time-based seeking (`seekTo(positionMs)`).
 */
class SabrSession(
    initialSpec: PluginSabrSpec,
    private val headers: Map<String, String> = emptyMap(),
    private val httpClient: SabrHttpClient = OkHttpSabrHttpClient(),
    private val onBytesTransferred: ((Int) -> Unit)? = null,
    private val onReloadRequested: ((reloadToken: String) -> PluginSabrSpec?)? = null,
    private val onRefreshPoToken: ((forceRefresh: Boolean) -> String?)? = null,
) {
    val selectedPair: SelectedSabrTrackPair =
        selectSabrTrackPair(
            videoFormats = initialSpec.videoFormats,
            audioFormats = initialSpec.audioFormats,
            preferredVideoItag = initialSpec.selectedVideoItag,
            preferredAudioItag = initialSpec.selectedAudioItag,
        )

    val videoFormat: PluginFormatSpec? = selectedPair.video
    val audioFormat: PluginFormatSpec? = selectedPair.audio
    val videoFormatId: SabrFormatId? = videoFormat?.toSabrFormatId()
    val audioFormatId: SabrFormatId? = audioFormat?.toSabrFormatId()

    private val mediaCapabilities: SabrMediaCapabilities? =
        buildSabrMediaCapabilities(
            videoWidth = videoFormat?.width ?: 0,
            videoHeight = videoFormat?.height ?: 0,
            videoFps = videoFormat?.fps ?: 0,
            videoBitrate = videoFormat?.bitrate ?: 0L,
            videoCodecs = videoFormat?.codecs.orEmpty(),
            videoIsHdr = videoFormat?.isHdr == true,
            audioBitrate = audioFormat?.bitrate ?: 0L,
            audioCodecs = audioFormat?.codecs.orEmpty(),
        )

    private var streamingUrl: String = initialSpec.serverAbrStreamingUrl
    private var ustreamerConfigBytes: ByteArray? = decodeBase64Flexible(initialSpec.videoPlaybackUstreamerConfig)
    private var poTokenBytes: ByteArray? = decodeBase64Flexible(initialSpec.poToken)
    private val clientInfo =
        SabrClientInfo(
            hl = initialSpec.clientInfo.hl,
            deviceMake = initialSpec.clientInfo.deviceMake,
            deviceModel = initialSpec.clientInfo.deviceModel,
            clientName = initialSpec.clientInfo.clientName,
            clientVersion = initialSpec.clientInfo.clientVersion,
            osName = initialSpec.clientInfo.osName,
            osVersion = initialSpec.clientInfo.osVersion,
        )
    private val isLive: Boolean = initialSpec.isLive

    @Volatile var durationMs: Long = initialSpec.durationMs
        private set

    private var playbackCookie: ByteArray? = null
    private var requestNumber: Int = 0
    private var playerTimeMs: Long = 0L
    private var estimatedBandwidthBytesPerSec: Long = 6_000_000L
    private val sessionStartMs: Long = System.currentTimeMillis()
    private var lastSeekWallTimeMs: Long = sessionStartMs
    private val seekGeneration = AtomicLong(0L)
    private var poTokenRefreshAttempts: Int = 0
    private var httpReloadAttempts: Int = 0

    private val sabrContexts = linkedMapOf<Int, SabrContextUpdate>()
    private val activeContextTypes = linkedSetOf<Int>()

    private class TrackBufferTracker(var formatId: SabrFormatId) {
        var initMetadataReceived: Boolean = false
        var initReceived: Boolean = false
        var cachedInitSegment: ByteArray? = null
        var startSegmentIndex: Int = 0
        var endSegmentIndex: Int = 0
        var highestDeliveredSegmentIndex: Int = 0
        var bufferedStartMs: Long = 0L
        var bufferedDurationMs: Long = 0L
        var lastKnownSegDurationMs: Long = 5_000L
        var endSegmentNum: Long = -1L
        @Volatile var endOfTrack: Boolean = false

        fun resetForSeek() {
            startSegmentIndex = 0
            endSegmentIndex = 0
            highestDeliveredSegmentIndex = 0
            bufferedStartMs = 0L
            bufferedDurationMs = 0L
            endOfTrack = false
        }

        fun isDuplicateMediaSegment(segmentNumber: Int): Boolean =
            segmentNumber > 0 && segmentNumber <= highestDeliveredSegmentIndex

        /**
         * Records a completed segment and returns `false` if this media segment is a duplicate
         * already delivered after the last seek (preventing duplicate PTS stutter in SampleQueue).
         */
        fun recordMediaSegment(seg: SabrSegment): Boolean {
            if (seg.isInit) {
                initReceived = true
                cachedInitSegment = seg.data
                return true
            }
            if (isDuplicateMediaSegment(seg.segmentNumber)) {
                return false
            }
            if (seg.segmentNumber > highestDeliveredSegmentIndex) {
                highestDeliveredSegmentIndex = seg.segmentNumber
            }
            val effectiveDur =
                when {
                    seg.durationMs > 0L -> {
                        lastKnownSegDurationMs = seg.durationMs
                        seg.durationMs
                    }
                    else -> lastKnownSegDurationMs
                }
            if (endSegmentIndex == 0 || seg.segmentNumber < startSegmentIndex) {
                startSegmentIndex = seg.segmentNumber
                endSegmentIndex = seg.segmentNumber
                bufferedStartMs = seg.startMs
                bufferedDurationMs = effectiveDur
            } else {
                if (seg.segmentNumber > endSegmentIndex) {
                    endSegmentIndex = seg.segmentNumber
                }
                val segEnd = seg.startMs + effectiveDur
                val newDur =
                    if (seg.startMs > 0L && segEnd > bufferedStartMs) {
                        (segEnd - bufferedStartMs).coerceAtLeast(bufferedDurationMs)
                    } else {
                        bufferedDurationMs + effectiveDur
                    }
                bufferedDurationMs = newDur
            }
            if (endSegmentNum > 0L && seg.segmentNumber >= endSegmentNum) {
                endOfTrack = true
            }
            return true
        }

        fun toBufferedRange(): SabrBufferedRange? {
            if (endSegmentIndex <= 0) return null
            return SabrBufferedRange(
                formatId = formatId,
                startTimeMs = bufferedStartMs,
                durationMs = bufferedDurationMs.coerceAtLeast(1L),
                startSegmentIndex = startSegmentIndex,
                endSegmentIndex = endSegmentIndex,
                timeRange =
                    SabrTimeRange(
                        startTicks = bufferedStartMs,
                        durationTicks = bufferedDurationMs.coerceAtLeast(1L),
                        timescale = 1000,
                    ),
            )
        }
    }

    private val trackTrackers = linkedMapOf<String, TrackBufferTracker>().apply {
        videoFormatId?.let { put(it.key(), TrackBufferTracker(it)) }
        audioFormatId?.let { put(it.key(), TrackBufferTracker(it)) }
    }
    // Cached direct references for the ExoPlayer:Playback `getBufferedPositionUs()` hot path
    // (~100 Hz) so `isTrackEnded()` avoids per-call `SabrFormatId.key()` StringBuilder + HashMap
    // allocations (verified via B3110 `STALL_STACK` profiling).
    private val videoTracker: TrackBufferTracker? = videoFormatId?.let { trackTrackers[it.key()] }
    private val audioTracker: TrackBufferTracker? = audioFormatId?.let { trackTrackers[it.key()] }

    fun cachedInitSegment(isVideo: Boolean): ByteArray? =
        if (isVideo) videoTracker?.cachedInitSegment else audioTracker?.cachedInitSegment

    /** Zero-allocation fast-path check called on `ExoPlayer:Playback` via `getBufferedPositionUs()`. */
    fun isTrackEnded(formatId: SabrFormatId): Boolean {
        val vt = videoTracker
        if (vt != null && vt.formatId.itag == formatId.itag) return vt.endOfTrack
        val at = audioTracker
        if (at != null && at.formatId.itag == formatId.itag) return at.endOfTrack
        return findTracker(formatId)?.endOfTrack == true
    }

    @Synchronized
    fun seekTo(positionMs: Long) {
        seekGeneration.incrementAndGet()
        httpClient.cancelActive()
        playerTimeMs = positionMs.coerceAtLeast(0L)
        lastSeekWallTimeMs = System.currentTimeMillis()
        trackTrackers.values.forEach { it.resetForSeek() }
    }

    fun cancelActive() {
        httpClient.cancelActive()
    }

    @Synchronized
    fun buildNextAbrRequestBytes(): ByteArray {
        // Per YouTube SABR protocol (VideoPlaybackAbrRequest field 2 `initialization_format_ids`),
        // this lists formats for which the client has ALREADY received FORMAT_INITIALIZATION_METADATA
        // (empty on Request 0, populated on Request 1+ for both VOD and Live once initialized).
        val initIds =
            trackTrackers.values.filter { it.initMetadataReceived }.map { it.formatId }
        val buffered = trackTrackers.values.mapNotNull { it.toBufferedRange() }

        val enabledBitfield =
            when {
                videoFormatId != null && audioFormatId != null -> SabrEnabledTracks.AUDIO_AND_VIDEO
                audioFormatId != null -> SabrEnabledTracks.AUDIO_ONLY
                else -> SabrEnabledTracks.VIDEO_ONLY
            }

        val sentContexts = ArrayList<SabrContextEntry>()
        val unsentContexts = ArrayList<Int>()
        sabrContexts.forEach { (type, update) ->
            if (type in activeContextTypes) {
                sentContexts.add(SabrContextEntry(type, update.value))
            } else {
                unsentContexts.add(type)
            }
        }

        val now = System.currentTimeMillis()
        val elapsedMs = (now - sessionStartMs).coerceAtLeast(0L)
        val sinceSeekMs = (now - lastSeekWallTimeMs).coerceAtLeast(0L)
        val abrState =
            SabrClientAbrState(
                stickyResolution = (videoFormat?.height ?: 2160).coerceAtLeast(360),
                clientViewportIsFlexible = false,
                bandwidthEstimateBytesPerSec = estimatedBandwidthBytesPerSec,
                playerTimeMs = playerTimeMs,
                timeSinceLastSeekMs = sinceSeekMs,
                visibility = 2,
                elapsedWallTimeMs = elapsedMs,
                mediaCapabilities = mediaCapabilities,
                timeSinceLastActionMs = sinceSeekMs,
                enabledTrackTypesBitfield = enabledBitfield,
                drcEnabled = false,
                supportsChangeType = false,
                audioTrackId = audioFormat?.audioTrackId.orEmpty(),
            )
        val req =
            VideoPlaybackAbrRequest(
                clientAbrState = abrState,
                initializationFormatIds = initIds,
                bufferedRanges = buffered,
                videoPlaybackUstreamerConfig = ustreamerConfigBytes,
                selectedAudioFormatIds = listOfNotNull(audioFormatId),
                selectedVideoFormatIds = listOfNotNull(videoFormatId),
                streamerContext =
                    SabrStreamerContext(
                        clientInfo = clientInfo,
                        poToken = poTokenBytes,
                        playbackCookie = playbackCookie,
                        sabrContexts = sentContexts,
                        unsentSabrContexts = unsentContexts,
                    ),
            )
        return req.encode()
    }

    fun fetchNextBatch(
        streamingSink: SabrStreamingSink? = null,
        onSegmentReady: ((SabrSegment) -> Unit)? = null,
    ): SabrBatchResult {
        var handshakeHops = 0
        while (true) {
            val res =
                try {
                    executeSingleAbrPost(streamingSink, onSegmentReady)
                } catch (e: SabrHttpException) {
                    val canReload =
                        (e.statusCode == 403 || e.statusCode == 410) &&
                            onReloadRequested != null &&
                            httpReloadAttempts < 1
                    dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                        category = "sabr",
                        event = "sabr_http_error",
                        fields =
                            mapOf(
                                "http" to e.statusCode,
                                "rn" to requestNumber,
                                "vItag" to (videoFormat?.itag ?: 0),
                                "aItag" to (audioFormat?.itag ?: 0),
                                "willReload" to canReload,
                            ),
                    )
                    if (canReload) {
                        httpReloadAttempts++
                        val refreshed =
                            runCatching { onReloadRequested?.invoke("http_${e.statusCode}") }.getOrNull()
                        val reloaded = refreshed != null && refreshed.serverAbrStreamingUrl.isNotBlank()
                        dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                            category = "sabr",
                            event = "sabr_http_reload",
                            fields = mapOf("http" to e.statusCode, "ok" to reloaded),
                        )
                        if (reloaded) {
                            synchronized(this) {
                                streamingUrl = refreshed!!.serverAbrStreamingUrl
                                ustreamerConfigBytes =
                                    decodeBase64Flexible(refreshed.videoPlaybackUstreamerConfig)
                                if (refreshed.poToken.isNotBlank()) {
                                    poTokenBytes = decodeBase64Flexible(refreshed.poToken)
                                }
                                playbackCookie = null
                                sabrContexts.clear()
                                activeContextTypes.clear()
                            }
                            continue
                        }
                    }
                    throw e
                }
            if (res.sabrError != null) {
                dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                    category = "sabr",
                    event = "sabr_error",
                    fields =
                        mapOf(
                            "code" to res.sabrError.code,
                            "type" to res.sabrError.type,
                            "vItag" to (videoFormat?.itag ?: 0),
                            "aItag" to (audioFormat?.itag ?: 0),
                        ),
                )
                return res
            }
            if (res.streamProtectionFatal) {
                dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                    category = "sabr",
                    event = "sabr_protection_fatal",
                    fields =
                        mapOf(
                            "sps" to res.streamProtectionStatus,
                            "potRefreshAttempts" to poTokenRefreshAttempts,
                            "vItag" to (videoFormat?.itag ?: 0),
                            "aItag" to (audioFormat?.itag ?: 0),
                        ),
                )
                return res
            }
            if (res.reachedEndOfStream) {
                return res
            }
            val shouldContinueHandshake =
                res.deliveredSegmentCount == 0 &&
                    (res.redirected || res.reloadRequested || res.contextUpdated || res.poTokenRefreshed || res.serverSeekMs != null || res.backoffMs > 0L)
            if (shouldContinueHandshake && handshakeHops < 5) {
                handshakeHops++
                if (res.backoffMs > 0L) {
                    runCatching { Thread.sleep(res.backoffMs.coerceAtMost(1_500L)) }
                }
                continue
            }
            return res
        }
    }

    private fun executeSingleAbrPost(
        streamingSink: SabrStreamingSink? = null,
        onSegmentReady: ((SabrSegment) -> Unit)? = null,
    ): SabrBatchResult {
        val startGen = seekGeneration.get()
        val rn = synchronized(this) { requestNumber++ }
        val reqBody = buildNextAbrRequestBytes()
        val targetUrl = appendRequestNumber(streamingUrl, rn)
        val reqPlayerTimeMs = synchronized(this) { playerTimeMs }
        val postStartNs = System.nanoTime()

        val completedSegments = ArrayList<SabrSegment>()
        val inFlightHeaders = HashMap<Int, SabrMediaHeader>()
        val inFlightBuffers = HashMap<Int, ChunkedSegmentBuffer>()
        val streamingHeaders = HashMap<Int, SabrMediaHeader>()
        val streamingBytes = HashMap<Int, Int>()
        val ignoredHeaders = HashSet<Int>()

        var deliveredCount = 0
        var redirected = false
        var reloadRequested = false
        var contextUpdated = false
        var poTokenRefreshed = false
        var protectionStatus = 0
        var protectionMaxRetries = 6
        var protectionFatal = false
        var sabrError: SabrError? = null
        var serverSeekMs: Long? = null
        var backoffMs = 0L
        var endOfTrackSeen = false
        var mediaHeadersCount = 0
        var totalMediaBytes = 0L
        var totalDrainMs = 0L
        val seenPartSummary = ArrayList<String>(16)

        val parser =
            UmpParser(
                onPart = { part ->
                    if (seekGeneration.get() != startGen) return@UmpParser
                    if (seenPartSummary.size < 16 && part.type != UmpPartId.MEDIA) {
                        seenPartSummary.add("${part.type}:${part.data.size}")
                    }
                    when (part.type) {
                        UmpPartId.MEDIA_HEADER -> {
                            val mh = SabrMediaHeader.decode(part.data)
                            mediaHeadersCount++
                            val fid = mh.resolvedFormatId()
                            if (!mh.isInitializationSegment && streamingSink != null) {
                                val (isDup, cachedInit) =
                                    synchronized(this) {
                                        val tr = findTracker(fid)
                                        (tr?.isDuplicateMediaSegment(mh.segmentNum) == true) to tr?.cachedInitSegment
                                    }
                                if (isDup) {
                                    ignoredHeaders.add(mh.headerId)
                                } else if (
                                    streamingSink.onSegmentStart(
                                        formatId = fid,
                                        segmentNumber = mh.segmentNum,
                                        startMs = mh.resolvedStartMs(),
                                        durationMs = mh.resolvedDurationMs(),
                                        cachedInitSegment = cachedInit,
                                    )
                                ) {
                                    streamingHeaders[mh.headerId] = mh
                                    streamingBytes[mh.headerId] = 0
                                } else {
                                    inFlightHeaders[mh.headerId] = mh
                                    inFlightBuffers[mh.headerId] = ChunkedSegmentBuffer(65_536)
                                }
                            } else {
                                inFlightHeaders[mh.headerId] = mh
                                val slab = if (mh.isInitializationSegment) 8_192 else 65_536
                                inFlightBuffers[mh.headerId] = ChunkedSegmentBuffer(slab)
                            }
                        }
                        UmpPartId.MEDIA -> {
                            // Fallback path if onMediaChunk is not active
                            if (part.data.size <= 1) return@UmpParser
                            val headerId = part.data[0].toInt() and 0xFF
                            if (headerId in ignoredHeaders) return@UmpParser
                            val payloadLen = part.data.size - 1
                            val smh = streamingHeaders[headerId]
                            if (smh != null && streamingSink != null) {
                                streamingSink.onSegmentChunk(smh.resolvedFormatId(), part.data, 1, payloadLen)
                                streamingBytes[headerId] = (streamingBytes[headerId] ?: 0) + payloadLen
                                totalMediaBytes += payloadLen
                                return@UmpParser
                            }
                            val buf = inFlightBuffers[headerId]
                            if (buf != null) {
                                buf.write(part.data, 1, payloadLen)
                                totalMediaBytes += payloadLen
                            }
                        }
                        UmpPartId.MEDIA_END -> {
                            // Per YouTube UMP/SABR spec, MEDIA_END carries a 1-byte uint8 headerId.
                            if (part.data.isEmpty()) return@UmpParser
                            val headerId = part.data[0].toInt() and 0xFF
                            if (ignoredHeaders.remove(headerId)) return@UmpParser
                            val smh = streamingHeaders.remove(headerId)
                            if (smh != null && streamingSink != null) {
                                val bytes = streamingBytes.remove(headerId) ?: 0
                                val fid = smh.resolvedFormatId()
                                val seg =
                                    SabrSegment(
                                        formatId = fid,
                                        isInit = false,
                                        segmentNumber = smh.segmentNum,
                                        startMs = smh.resolvedStartMs(),
                                        durationMs = smh.resolvedDurationMs(),
                                        timeRange = smh.timeRange,
                                        data = ByteArray(0),
                                        chunks = emptyList(),
                                        totalBytes = bytes,
                                    )
                                val accepted =
                                    synchronized(this) {
                                        if (seekGeneration.get() == startGen) {
                                            findTracker(fid)?.recordMediaSegment(seg) ?: true
                                        } else {
                                            false
                                        }
                                    }
                                if (accepted) {
                                    deliveredCount++
                                    val drainStartNs = System.nanoTime()
                                    streamingSink.onSegmentComplete(fid, smh.segmentNum)
                                    totalDrainMs += (System.nanoTime() - drainStartNs) / 1_000_000L
                                    onSegmentReady?.invoke(seg)
                                }
                                return@UmpParser
                            }
                            val mh = inFlightHeaders.remove(headerId)
                            val buf = inFlightBuffers.remove(headerId)
                            if (mh != null && buf != null) {
                                val needsContiguous = mh.isInitializationSegment || onSegmentReady == null
                                val contiguous = if (needsContiguous) buf.toContiguousByteArray() else ByteArray(0)
                                val chunks = if (needsContiguous) {
                                    if (contiguous.isEmpty()) emptyList() else listOf(contiguous)
                                } else {
                                    buf.toTrimmedChunks()
                                }
                                val seg =
                                    SabrSegment(
                                        formatId = mh.resolvedFormatId(),
                                        isInit = mh.isInitializationSegment,
                                        segmentNumber = mh.segmentNum,
                                        startMs = mh.resolvedStartMs(),
                                        durationMs = mh.resolvedDurationMs(),
                                        timeRange = mh.timeRange,
                                        data = contiguous,
                                        chunks = chunks,
                                        totalBytes = buf.totalBytes,
                                    )
                                val accepted =
                                    synchronized(this) {
                                        if (seekGeneration.get() == startGen) {
                                            findTracker(seg.formatId)?.recordMediaSegment(seg) ?: true
                                        } else {
                                            false
                                        }
                                    }
                                if (accepted) {
                                    deliveredCount++
                                    if (onSegmentReady != null) {
                                        onSegmentReady(seg)
                                    } else {
                                        completedSegments.add(seg)
                                    }
                                }
                            }
                        }
                    UmpPartId.FORMAT_INITIALIZATION_METADATA -> {
                        val meta = SabrFormatInitMetadata.decode(part.data)
                        val dur = meta.resolvedDurationMs()
                        if (!isLive && dur > 0L && (durationMs <= 0L || dur > durationMs)) {
                            durationMs = dur
                        }
                        meta.formatId?.let { fid ->
                            synchronized(this) {
                                findTracker(fid)?.let { tracker ->
                                    if (fid.itag == tracker.formatId.itag &&
                                        (fid.lastModified != 0L || fid.xtags.isNotEmpty())
                                    ) {
                                        tracker.formatId = fid
                                    }
                                    tracker.initMetadataReceived = true
                                    if (!isLive && meta.endSegmentNum > 0L) {
                                        tracker.endSegmentNum = meta.endSegmentNum
                                    }
                                }
                            }
                        }
                    }
                    UmpPartId.NEXT_REQUEST_POLICY -> {
                        val policy = SabrNextRequestPolicy.decode(part.data)
                        if (policy.playbackCookie != null && policy.playbackCookie.isNotEmpty()) {
                            synchronized(this) { playbackCookie = policy.playbackCookie }
                        }
                        if (policy.backoffTimeMs > 0) {
                            backoffMs = policy.backoffTimeMs.toLong()
                        }
                    }
                    UmpPartId.SABR_REDIRECT -> {
                        val redir = SabrRedirect.decode(part.data)
                        if (redir.url.isNotBlank()) {
                            synchronized(this) { streamingUrl = redir.url }
                            redirected = true
                        }
                    }
                    UmpPartId.SABR_ERROR -> {
                        sabrError = SabrError.decode(part.data)
                    }
                    UmpPartId.SABR_SEEK -> {
                        val sk = SabrSeek.decode(part.data)
                        val ms = sk.seekTimeMs()
                        serverSeekMs = ms
                        synchronized(this) {
                            if (seekGeneration.get() == startGen) {
                                playerTimeMs = ms
                            }
                        }
                    }
                    UmpPartId.SABR_CONTEXT_UPDATE -> {
                        val upd = SabrContextUpdate.decode(part.data)
                        if (upd.type != 0 && upd.value.isNotEmpty()) {
                            synchronized(this) {
                                val keepExisting = upd.writePolicy == 2 && sabrContexts.containsKey(upd.type)
                                if (!keepExisting) {
                                    sabrContexts[upd.type] = upd
                                }
                                if (upd.sendByDefault) {
                                    activeContextTypes.add(upd.type)
                                }
                            }
                            contextUpdated = true
                        }
                    }
                    UmpPartId.SABR_CONTEXT_SENDING_POLICY -> {
                        val pol = SabrContextSendingPolicy.decode(part.data)
                        synchronized(this) {
                            pol.startPolicy.forEach { activeContextTypes.add(it) }
                            pol.stopPolicy.forEach { activeContextTypes.remove(it) }
                            pol.discardPolicy.forEach {
                                activeContextTypes.remove(it)
                                sabrContexts.remove(it)
                            }
                        }
                        if (pol.startPolicy.isNotEmpty() || pol.discardPolicy.isNotEmpty()) {
                            contextUpdated = true
                        }
                    }
                    UmpPartId.STREAM_PROTECTION_STATUS -> {
                        val sps = SabrStreamProtectionStatus.decode(part.data)
                        protectionStatus = sps.status
                        if (sps.maxRetries > 0) {
                            protectionMaxRetries = sps.maxRetries.coerceIn(3, 8)
                        }
                    }
                    UmpPartId.RELOAD_PLAYER_RESPONSE -> {
                        val reload = SabrReloadPlaybackContext.decode(part.data)
                        reloadRequested = true
                        val refreshed = onReloadRequested?.invoke(reload.token)
                        if (refreshed != null && refreshed.serverAbrStreamingUrl.isNotBlank()) {
                            synchronized(this) {
                                streamingUrl = refreshed.serverAbrStreamingUrl
                                ustreamerConfigBytes = decodeBase64Flexible(refreshed.videoPlaybackUstreamerConfig)
                                if (refreshed.poToken.isNotBlank()) {
                                    poTokenBytes = decodeBase64Flexible(refreshed.poToken)
                                }
                                sabrContexts.clear()
                                activeContextTypes.clear()
                            }
                        }
                    }
                    UmpPartId.END_OF_TRACK -> {
                        endOfTrackSeen = true
                    }
                }
            },
                onMediaChunk = { headerId, data, offset, length ->
                    if (seekGeneration.get() != startGen || length <= 0) return@UmpParser
                    if (headerId in ignoredHeaders) return@UmpParser
                    val smh = streamingHeaders[headerId]
                    if (smh != null && streamingSink != null) {
                        streamingSink.onSegmentChunk(smh.resolvedFormatId(), data, offset, length)
                        streamingBytes[headerId] = (streamingBytes[headerId] ?: 0) + length
                        totalMediaBytes += length
                        return@UmpParser
                    }
                    val buf = inFlightBuffers[headerId]
                    if (buf != null) {
                        buf.write(data, offset, length)
                        totalMediaBytes += length
                    }
                },
            )

        var postError: Throwable? = null
        try {
            httpClient.postAbr(targetUrl, reqBody, headers) { input ->
                parser.feedStream(input, onBytesRead = onBytesTransferred)
            }
        } catch (t: Throwable) {
            postError = t
        }
        if (streamingHeaders.isNotEmpty() && streamingSink != null && seekGeneration.get() == startGen) {
            val aborted = streamingHeaders.values.toList()
            streamingHeaders.clear()
            streamingBytes.clear()
            aborted.forEach { smh ->
                val fid = smh.resolvedFormatId()
                val cachedInit = synchronized(this) { findTracker(fid)?.cachedInitSegment }
                runCatching { streamingSink.onSegmentAborted(fid, cachedInit) }
            }
        }
        if (postError != null) throw postError

        val elapsedMs = ((System.nanoTime() - postStartNs) / 1_000_000L).coerceAtLeast(1L)
        if (totalMediaBytes >= 32_768L) {
            val instantBps = ((totalMediaBytes * 1000L) / elapsedMs).coerceIn(1_000_000L, 25_000_000L)
            synchronized(this) {
                estimatedBandwidthBytesPerSec =
                    ((estimatedBandwidthBytesPerSec * 65L + instantBps * 35L) / 100L)
                        .coerceIn(1_000_000L, 25_000_000L)
            }
        }

        // If stream protection requested pending attestation (2) with 0 segments or rejected (3), refresh PoToken
        val needTokenRefresh =
            (protectionStatus == 3) ||
                (protectionStatus == 2 && (deliveredCount == 0 || poTokenRefreshAttempts == 0))
        if (needTokenRefresh) {
            val canRetry = onRefreshPoToken != null && poTokenRefreshAttempts < protectionMaxRetries
            if (canRetry) {
                poTokenRefreshAttempts++
                val refreshed = runCatching { onRefreshPoToken?.invoke(protectionStatus == 3) }.getOrNull()
                val decoded = decodeBase64Flexible(refreshed)
                if (decoded != null && decoded.isNotEmpty()) {
                    synchronized(this) { poTokenBytes = decoded }
                    poTokenRefreshed = true
                } else if (protectionStatus == 3) {
                    protectionFatal = true
                }
            } else if (protectionStatus == 3) {
                protectionFatal = true
            }
        } else if (protectionStatus == 1 && deliveredCount > 0) {
            poTokenRefreshAttempts = 0
        }

        // Safe diagnostic telemetry (never prints tokens, cookies, or URLs)
        runCatching {
            val mbps = (totalMediaBytes * 8.0 / (elapsedMs / 1000.0)) / 1_000_000.0
            Log.i(
                "PureVideoSabr",
                "rn=$rn http=200 segs=$deliveredCount headers=$mediaHeadersCount " +
                    "mediaBytes=$totalMediaBytes ms=$elapsedMs drainMs=$totalDrainMs mbps=${"%.1f".format(mbps)} " +
                    "sps=$protectionStatus redir=$redirected " +
                    "ctxUpd=$contextUpdated potRefresh=$poTokenRefreshed " +
                    "seekMs=$reqPlayerTimeMs potBytes=${poTokenBytes?.size ?: 0} " +
                    "vItag=${videoFormat?.itag ?: 0} aItag=${audioFormat?.itag ?: 0} " +
                    "parts=${seenPartSummary.joinToString(",")}",
            )
        }

        // Advance client playerTimeMs to the lowest buffered frontier across active tracks
        val allTracksEnded =
            synchronized(this) {
                if (seekGeneration.get() == startGen && serverSeekMs == null) {
                    val frontiers =
                        trackTrackers.values
                            .filter { !it.endOfTrack && it.bufferedDurationMs > 0L }
                            .map { it.bufferedStartMs + it.bufferedDurationMs }
                    if (frontiers.isNotEmpty()) {
                        val minFrontier = frontiers.min()
                        if (minFrontier > playerTimeMs) {
                            playerTimeMs = minFrontier
                        }
                    }
                }
                endOfTrackSeen ||
                    (trackTrackers.isNotEmpty() && trackTrackers.values.all { it.endOfTrack })
            }

        return SabrBatchResult(
            segments = completedSegments,
            deliveredSegmentCount = deliveredCount,
            redirected = redirected,
            reloadRequested = reloadRequested,
            contextUpdated = contextUpdated,
            poTokenRefreshed = poTokenRefreshed,
            streamProtectionStatus = protectionStatus,
            streamProtectionFatal = protectionFatal,
            sabrError = sabrError,
            serverSeekMs = serverSeekMs,
            backoffMs = backoffMs,
            reachedEndOfStream = allTracksEnded,
        )
    }

    private fun findTracker(fid: SabrFormatId): TrackBufferTracker? =
        trackTrackers[fid.key()]
            ?: trackTrackers.values.firstOrNull { it.formatId.itag == fid.itag }

    private fun appendRequestNumber(baseUrl: String, rn: Int): String {
        val parsed = baseUrl.toHttpUrlOrNull()
        return if (parsed != null) {
            parsed.newBuilder().setQueryParameter("rn", rn.toString()).build().toString()
        } else {
            val sep = if ('?' in baseUrl) '&' else '?'
            "$baseUrl${sep}rn=$rn"
        }
    }
}

private fun PluginFormatSpec.toSabrFormatId(): SabrFormatId =
    SabrFormatId(itag = itag, lastModified = lastModified, xtags = xtags)

internal fun decodeBase64Flexible(raw: String?): ByteArray? {
    val clean = raw?.trim().orEmpty()
    if (clean.isEmpty()) return null
    return runCatching {
        if ('-' in clean || '_' in clean) Base64.getUrlDecoder().decode(clean)
        else Base64.getDecoder().decode(clean)
    }.getOrNull()
}

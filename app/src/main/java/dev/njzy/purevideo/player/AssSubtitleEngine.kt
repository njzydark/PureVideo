package dev.njzy.purevideo.player

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.source.buildSubtitleScopedHttpClient
import dev.njzy.purevideo.core.source.client
import dev.njzy.purevideo.core.source.headersForUrl
import dev.njzy.purevideo.core.source.safe
import dev.njzy.purevideo.core.source.same
import dev.njzy.purevideo.core.source.sanitizeMediaUrl
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import okhttp3.Request

internal object AssNativeBridge {
    private val loaded = AtomicBoolean(false)
    @Volatile private var available: Boolean? = null

    fun isAvailable(): Boolean {
        available?.let { return it }
        val ok =
            if (loaded.compareAndSet(false, true)) {
                runCatching {
                    System.loadLibrary("pureass")
                    true
                }.getOrDefault(false)
            } else {
                available == true
            }
        available = ok
        return ok
    }

    @JvmStatic external fun nativeCreate(width: Int, height: Int): Long

    @JvmStatic external fun nativeSetFrameSize(handle: Long, width: Int, height: Int)

    @JvmStatic external fun nativeAddFont(handle: Long, name: String, data: ByteArray)

    @JvmStatic external fun nativeSetTrackHeader(handle: Long, header: ByteArray): Boolean

    @JvmStatic external fun nativeFeedChunk(handle: Long, data: ByteArray, startMs: Long, durationMs: Long)

    @JvmStatic external fun nativeLoadFullScript(handle: Long, script: ByteArray): Boolean

    @JvmStatic external fun nativeRenderFrame(handle: Long, timeMs: Long, bitmap: Bitmap, forceRedraw: Boolean): Int

    @JvmStatic external fun nativeDestroy(handle: Long)
}

/**
 * Canonical parsed representation of a Media3 Matroska `SSA_PREFIX` dialogue line prior to
 * assigning a monotonically increasing `ReadOrder`, preserving any original MKV `ReadOrder`
 * alongside the `Layer,Style,...` body for exact cross-seek deduplication.
 */
data class CanonicalMkvAssEvent(
    val durationMs: Long,
    val originalReadOrder: Int?,
    val canonicalBody: String,
)

/**
 * Pure parser helper converting a Media3 Matroska `SSA_PREFIX` dialogue line
 * (`Dialogue: H:MM:SS.cc,H:MM:SS.cc,Layer,Style,...` or `Dialogue: 0:00:00.00,0:00:03.50,Style,...`)
 * into the `(durationMs, libassChunkBytes)` pair expected by `ass_process_chunk`.
 */
data class ParsedMkvAssEvent(
    val durationMs: Long,
    val chunkBytes: ByteArray,
)

object AssDialogueConverter {
    private val TIMECODE_REGEX = Regex("""(\d+):(\d{2}):(\d{2})[.:](\d{2,3})""")

    fun parseTimecodeMs(text: String): Long? {
        val m = TIMECODE_REGEX.matchEntire(text.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: return null
        val min = m.groupValues[2].toLongOrNull() ?: return null
        val sec = m.groupValues[3].toLongOrNull() ?: return null
        val fracRaw = m.groupValues[4]
        val fracMs =
            if (fracRaw.length == 2) (fracRaw.toLongOrNull() ?: 0L) * 10L
            else fracRaw.take(3).toLongOrNull() ?: 0L
        return ((h * 3600L + min * 60L + sec) * 1000L) + fracMs
    }

    /**
     * Parses Media3 MatroskaExtractor's synthetic `Dialogue: start,end,rest...` buffer into a
     * canonical `(durationMs, originalReadOrder, canonicalBody)` tuple where `canonicalBody`
     * always begins with `Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text`.
     */
    fun parseMedia3MkvDialogue(raw: ByteArray): CanonicalMkvAssEvent? {
        val line = String(raw, Charsets.UTF_8).trimEnd('\r', '\n', '\u0000')
        if (!line.startsWith("Dialogue:", ignoreCase = true)) return null
        val body = line.substringAfter(':').trimStart()
        // Format: Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text  (or Layer,Start,End,...)
        val firstComma = body.indexOf(',')
        if (firstComma < 0) return null
        val secondComma = body.indexOf(',', firstComma + 1)
        if (secondComma < 0) return null

        val p0 = body.substring(0, firstComma).trim()
        val p1 = body.substring(firstComma + 1, secondComma).trim()
        val t0 = parseTimecodeMs(p0)
        val t1 = parseTimecodeMs(p1)

        val durationMs: Long
        val restAfterTimes: String
        val layer: String
        if (t0 != null && t1 != null) {
            // Media3 MatroskaExtractor prefixes `Dialogue: 0:00:00.00,0:00:04.20,` onto the raw MKV
            // S_TEXT/ASS block (`ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text`),
            // OR (in synthetic/SSA-format blocks) onto `Style,Name,MarginL,MarginR,MarginV,Effect,Text`.
            durationMs = (t1 - t0).coerceAtLeast(100L)
            layer = "0"
            restAfterTimes = body.substring(secondComma + 1)
        } else {
            // Full SSA Dialogue: Layer,Start,End,Style,...
            val thirdComma = body.indexOf(',', secondComma + 1)
            if (thirdComma < 0) return null
            val p2 = body.substring(secondComma + 1, thirdComma).trim()
            val s0 = parseTimecodeMs(p1) ?: return null
            val s1 = parseTimecodeMs(p2) ?: return null
            durationMs = (s1 - s0).coerceAtLeast(100L)
            layer = p0.ifBlank { "0" }
            restAfterTimes = body.substring(thirdComma + 1)
        }
        val fields = restAfterTimes.split(',', limit = 10)
        val rawReadOrder = fields.getOrNull(0)?.trim().orEmpty()
        val rawLayer = fields.getOrNull(1)?.trim().orEmpty()
        val alreadyHasReadOrderAndLayer =
            fields.size >= 9 &&
                rawReadOrder.isNotEmpty() &&
                rawReadOrder.all { it.isDigit() } &&
                rawLayer.toIntOrNull() != null
        return if (alreadyHasReadOrderAndLayer) {
            CanonicalMkvAssEvent(
                durationMs = durationMs,
                originalReadOrder = rawReadOrder.toIntOrNull(),
                canonicalBody = restAfterTimes.substringAfter(','),
            )
        } else {
            CanonicalMkvAssEvent(
                durationMs = durationMs,
                originalReadOrder = null,
                canonicalBody = "$layer,$restAfterTimes",
            )
        }
    }

    /**
     * Converts Media3 MatroskaExtractor's synthetic `Dialogue: start,end,rest...` buffer into
     * Matroska ASS chunk format (`ReadOrder,Layer,Style,Name,MarginL,MarginR,MarginV,Effect,Text`)
     * required by `ass_process_chunk`.
     */
    fun convertMedia3MkvDialogue(raw: ByteArray, readOrder: Int): ParsedMkvAssEvent? {
        val parsed = parseMedia3MkvDialogue(raw) ?: return null
        return ParsedMkvAssEvent(
            durationMs = parsed.durationMs,
            chunkBytes = "$readOrder,${parsed.canonicalBody}".toByteArray(Charsets.UTF_8),
        )
    }
}

/**
 * Thread-safe store capturing embedded MKV ASS/SSA headers & live dialogue events + embedded fonts
 * and driving a single native `libass` renderer instance for the currently selected ASS track.
 */
class AssSubtitleSession(
    initialWidth: Int = 1920,
    initialHeight: Int = 1080,
) : AutoCloseable {
    private data class ChunkDedupKey(
        val startMs: Long,
        val durationMs: Long,
        val originalReadOrder: Int?,
        val canonicalBody: String,
    )

    private data class ChunkEntry(
        val startMs: Long,
        val durationMs: Long,
        val data: ByteArray,
    )

    private data class EmbeddedTrackState(
        val key: String,
        val header: ByteArray,
        val chunks: MutableList<ChunkEntry> = ArrayList(),
        val dedupKeys: HashSet<ChunkDedupKey> = HashSet(),
        var readOrderSeq: Int = 0,
    )

    private val lock = Any()
    private val embeddedTracks = ConcurrentHashMap<String, EmbeddedTrackState>()
    private val externalScripts = ConcurrentHashMap<String, ByteArray>()
    private val pendingFonts = ArrayList<EmbeddedFontAsset>()
    @Volatile var onEmbeddedTrackRegistered: (() -> Unit)? = null
    private var handle: Long = 0L
    private var activeSourceKey: String? = null
    private var activeEmbeddedKey: String? = null
    private var activeIsExternal: Boolean = false
    private var bitmap: Bitmap? = null
    private var frameW = initialWidth.coerceIn(320, 2560)
    private var frameH = initialHeight.coerceIn(180, 1440)
    private var needsForceRedraw = true
    private var closed = false

    val isNativeReady: Boolean
        get() = AssNativeBridge.isAvailable()

    fun registerEmbeddedTrack(formatId: String?, initializationData: List<ByteArray>) {
        if (initializationData.isEmpty()) return
        // Media3 MatroskaExtractor puts `[formatLine, codecPrivate]` into initializationData[0..1]
        val headerBytes =
            if (initializationData.size >= 2 && initializationData[1].isNotEmpty()) {
                initializationData[1]
            } else {
                initializationData[0]
            }
        if (headerBytes.isEmpty()) return
        val key = formatId?.takeIf { it.isNotBlank() } ?: "ass_0"
        synchronized(lock) {
            if (closed) return
            val existing = embeddedTracks[key]
            if (existing == null || !existing.header.contentEquals(headerBytes)) {
                embeddedTracks[key] = EmbeddedTrackState(key, headerBytes.copyOf())
                if (activeEmbeddedKey == key && !activeIsExternal && handle != 0L) {
                    AssNativeBridge.nativeSetTrackHeader(handle, headerBytes)
                    needsForceRedraw = true
                }
            }
        }
        onEmbeddedTrackRegistered?.invoke()
    }

    fun onEmbeddedSample(formatId: String?, timeUs: Long, rawSample: ByteArray) {
        if (rawSample.isEmpty()) return
        val key = formatId?.takeIf { it.isNotBlank() } ?: "ass_0"
        val startMs = (timeUs / 1000L).coerceAtLeast(0L)
        synchronized(lock) {
            if (closed) return
            val state = embeddedTracks[key] ?: return
            val parsed = AssDialogueConverter.parseMedia3MkvDialogue(rawSample) ?: return
            // Exact structural deduplication across seeks BEFORE assigning a synthetic ReadOrder
            val dedupKey =
                ChunkDedupKey(
                    startMs = startMs,
                    durationMs = parsed.durationMs,
                    originalReadOrder = parsed.originalReadOrder,
                    canonicalBody = parsed.canonicalBody,
                )
            if (!state.dedupKeys.add(dedupKey)) return
            val assignedReadOrder = ++state.readOrderSeq
            val chunkBytes = "$assignedReadOrder,${parsed.canonicalBody}".toByteArray(Charsets.UTF_8)
            state.chunks.add(ChunkEntry(startMs, parsed.durationMs, chunkBytes))
            if (activeEmbeddedKey == key && !activeIsExternal && handle != 0L) {
                AssNativeBridge.nativeFeedChunk(handle, chunkBytes, startMs, parsed.durationMs)
                needsForceRedraw = true
            }
        }
    }

    internal fun embeddedChunkStringsForTest(formatId: String? = null): List<String> =
        synchronized(lock) {
            val key = formatId?.takeIf { it.isNotBlank() } ?: "ass_0"
            val state = embeddedTracks[key] ?: return emptyList()
            state.chunks.map { String(it.data, Charsets.UTF_8) }
        }

    fun registerExternalScript(key: String, utf8ScriptBytes: ByteArray) {
        if (utf8ScriptBytes.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            externalScripts[key] = utf8ScriptBytes.copyOf()
            if (activeSourceKey == key && activeIsExternal && handle != 0L) {
                AssNativeBridge.nativeLoadFullScript(handle, utf8ScriptBytes)
                needsForceRedraw = true
            }
        }
    }

    fun addEmbeddedFonts(fonts: List<EmbeddedFontAsset>) {
        if (fonts.isEmpty()) return
        synchronized(lock) {
            if (closed) return
            for (f in fonts) {
                if (pendingFonts.any { it.fileName.equals(f.fileName, ignoreCase = true) }) continue
                pendingFonts.add(f)
                if (handle != 0L) {
                    AssNativeBridge.nativeAddFont(handle, f.fileName, f.data)
                    needsForceRedraw = true
                }
            }
        }
    }

    private fun resolveEmbeddedStateLocked(trackKey: String): EmbeddedTrackState? =
        embeddedTracks[trackKey]
            ?: embeddedTracks.entries.firstOrNull { (k, _) ->
                trackKey.endsWith(":$k") || k.endsWith(":$trackKey")
            }?.value
            ?: embeddedTracks.values.singleOrNull()

    fun hasTrackData(trackKey: String, external: Boolean): Boolean =
        if (external) externalScripts.containsKey(trackKey)
        else synchronized(lock) { resolveEmbeddedStateLocked(trackKey) != null }

    fun activateTrack(trackKey: String?, external: Boolean) {
        synchronized(lock) {
            if (closed) return
            if (trackKey == null) {
                activeSourceKey = null
                activeEmbeddedKey = null
                activeIsExternal = false
                needsForceRedraw = true
                return
            }
            if (activeSourceKey == trackKey && activeIsExternal == external && handle != 0L) {
                if (external || activeEmbeddedKey != null) return
            }
            activeSourceKey = trackKey
            activeEmbeddedKey = null
            activeIsExternal = external
            if (!AssNativeBridge.isAvailable()) return
            ensureHandleLocked()
            if (handle == 0L) return
            if (external) {
                externalScripts[trackKey]?.let { script ->
                    AssNativeBridge.nativeLoadFullScript(handle, script)
                    needsForceRedraw = true
                }
            } else {
                resolveEmbeddedStateLocked(trackKey)?.let { st ->
                    activeEmbeddedKey = st.key
                    if (AssNativeBridge.nativeSetTrackHeader(handle, st.header)) {
                        for (c in st.chunks) {
                            AssNativeBridge.nativeFeedChunk(handle, c.data, c.startMs, c.durationMs)
                        }
                        needsForceRedraw = true
                    }
                }
            }
        }
    }

    fun updateFrameSize(width: Int, height: Int) {
        val targetW = width.coerceIn(640, 1920)
        val targetH = height.coerceIn(360, 1080)
        synchronized(lock) {
            if (closed || (targetW == frameW && targetH == frameH)) return
            frameW = targetW
            frameH = targetH
            bitmap = null
            if (handle != 0L) {
                AssNativeBridge.nativeSetFrameSize(handle, frameW, frameH)
                needsForceRedraw = true
            }
        }
    }

    /**
     * Renders current active ASS frame at `timeMs`. Returns:
     * - `Pair(true, bmp)` when a new frame or cleared frame (`bmp == null`) should replace UI state;
     * - `Pair(false, null)` when unchanged since last call.
     */
    fun renderAt(timeMs: Long): Pair<Boolean, Bitmap?> {
        synchronized(lock) {
            if (closed || activeSourceKey == null || !AssNativeBridge.isAvailable()) {
                return false to null
            }
            if (handle == 0L) {
                activateTrack(activeSourceKey, activeIsExternal)
                if (handle == 0L) return false to null
            }
            val bmp =
                bitmap?.takeIf { !it.isRecycled && it.width == frameW && it.height == frameH }
                    ?: Bitmap.createBitmap(frameW, frameH, Bitmap.Config.ARGB_8888).also {
                        bitmap = it
                        needsForceRedraw = true
                    }
            val status = AssNativeBridge.nativeRenderFrame(handle, timeMs.coerceAtLeast(0L), bmp, needsForceRedraw)
            needsForceRedraw = false
            return when (status) {
                0 -> false to null
                1 -> true to bmp.copy(Bitmap.Config.ARGB_8888, false)
                2 -> true to null
                else -> false to null
            }
        }
    }

    private fun ensureHandleLocked() {
        if (handle != 0L) return
        handle = AssNativeBridge.nativeCreate(frameW, frameH)
        if (handle != 0L) {
            for (f in pendingFonts) {
                AssNativeBridge.nativeAddFont(handle, f.fileName, f.data)
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            if (handle != 0L) {
                AssNativeBridge.nativeDestroy(handle)
                handle = 0L
            }
            bitmap?.recycle()
            bitmap = null
            embeddedTracks.clear()
            externalScripts.clear()
            pendingFonts.clear()
        }
    }
}

/**
 * Clean-room ExtractorsFactory wrapper that taps Matroska `S_TEXT/ASS` & `S_TEXT/SSA` headers and
 * raw dialogue blocks (along with exact `sampleMetadata` timestamps) into `AssSubtitleSession`
 * without altering Media3's own playback or fallback text decoding.
 */
class AssCapturingExtractorsFactory(
    private val delegate: ExtractorsFactory,
    private val session: AssSubtitleSession,
) : ExtractorsFactory {
    override fun createExtractors(): Array<Extractor> =
        delegate.createExtractors().map { AssCapturingExtractor(it, session) }.toTypedArray()

    override fun createExtractors(
        uri: android.net.Uri,
        responseHeaders: MutableMap<String, MutableList<String>>,
    ): Array<Extractor> =
        delegate.createExtractors(uri, responseHeaders)
            .map { AssCapturingExtractor(it, session) }
            .toTypedArray()
}

private class AssCapturingExtractor(
    private val inner: Extractor,
    private val session: AssSubtitleSession,
) : Extractor {
    @Volatile private var capturingOutput: AssCapturingExtractorOutput? = null

    override fun sniff(input: ExtractorInput): Boolean = inner.sniff(input)

    override fun init(output: ExtractorOutput) {
        val wrapped = AssCapturingExtractorOutput(output, session)
        capturingOutput = wrapped
        inner.init(wrapped)
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
        inner.read(input, seekPosition)

    override fun seek(position: Long, timeUs: Long) {
        capturingOutput?.resetSampleBuffers()
        try {
            inner.seek(position, timeUs)
        } finally {
            capturingOutput?.resetSampleBuffers()
        }
    }

    override fun release() {
        capturingOutput?.resetSampleBuffers()
        capturingOutput = null
        inner.release()
    }
}

private class AssCapturingExtractorOutput(
    private val inner: ExtractorOutput,
    private val session: AssSubtitleSession,
) : ExtractorOutput {
    private val trackOutputs = CopyOnWriteArrayList<AssCapturingTrackOutput>()

    override fun track(id: Int, type: Int): TrackOutput {
        val base = inner.track(id, type)
        return if (type == C.TRACK_TYPE_TEXT) {
            AssCapturingTrackOutput(base, session).also { trackOutputs.add(it) }
        } else {
            base
        }
    }

    fun resetSampleBuffers() {
        for (track in trackOutputs) {
            track.resetSampleBuffer()
        }
    }

    override fun endTracks() = inner.endTracks()

    override fun seekMap(seekMap: SeekMap) = inner.seekMap(seekMap)
}

private class AssCapturingTrackOutput(
    private val inner: TrackOutput,
    private val session: AssSubtitleSession,
) : TrackOutput {
    private var isAssTrack = false
    private var formatId: String? = null
    private val bufLock = Any()
    private val sampleBuf = ByteArrayOutputStream(1024)

    fun resetSampleBuffer() {
        synchronized(bufLock) {
            sampleBuf.reset()
        }
    }

    override fun format(format: Format) {
        inner.format(format)
        isAssTrack = MimeTypes.TEXT_SSA.equals(format.sampleMimeType, ignoreCase = true)
        formatId = format.id
        if (isAssTrack && format.initializationData.isNotEmpty()) {
            session.registerEmbeddedTrack(format.id, format.initializationData)
        }
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int {
        if (!isAssTrack) {
            return inner.sampleData(input, length, allowEndOfInput, sampleDataPart)
        }
        val tmp = ByteArray(length)
        val n = input.read(tmp, 0, length)
        if (n > 0) {
            synchronized(bufLock) {
                if (sampleBuf.size() + n <= 256 * 1024) sampleBuf.write(tmp, 0, n)
            }
            inner.sampleData(ParsableByteArray(tmp, n), n, sampleDataPart)
        }
        return n
    }

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        if (isAssTrack && length > 0) {
            val pos = data.position
            synchronized(bufLock) {
                if (sampleBuf.size() + length <= 256 * 1024) {
                    sampleBuf.write(data.data, pos, length)
                }
            }
        }
        inner.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        val bytes: ByteArray? =
            if (isAssTrack) {
                synchronized(bufLock) {
                    if (sampleBuf.size() > 0) {
                        sampleBuf.toByteArray().also { sampleBuf.reset() }
                    } else {
                        sampleBuf.reset()
                        null
                    }
                }
            } else {
                null
            }
        if (bytes != null) {
            session.onEmbeddedSample(formatId, timeUs, bytes)
        }
        inner.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}

/**
 * Resolves the currently selected ASS/SSA text track from Media3 `Tracks`.
 * Returns `Pair(key, isExternal)` where `isExternal == true` carries the subtitle URI directly.
 * Handles Media3's optional numeric track-id prefix (e.g. `1:ext:http://...`) and falls back to
 * matching `target.externalSubs` / sidecar `.ass`/`.ssa` labels cleanly.
 */
fun findSelectedAssTrack(groups: Tracks, target: PlaybackTarget? = null): Pair<String, Boolean>? {
    for (g in groups.groups) {
        if (g.type != C.TRACK_TYPE_TEXT || !g.isSelected) continue
        for (idx in 0 until g.length) {
            if (!g.isTrackSelected(idx)) continue
            val fmt = g.getTrackFormat(idx)
            val isSsa =
                MimeTypes.TEXT_SSA.equals(fmt.sampleMimeType, ignoreCase = true) ||
                    MimeTypes.TEXT_SSA.equals(fmt.codecs, ignoreCase = true)
            if (!isSsa) continue
            val id = fmt.id.orEmpty()
            val extIdx = id.indexOf("ext:")
            if (extIdx >= 0) {
                val url = id.substring(extIdx + 4)
                if (url.isNotBlank()) return url to true
            }
            if (target != null && fmt.initializationData.isEmpty()) {
                val label = fmt.label.orEmpty()
                val matchedExt =
                    target.externalSubs.firstOrNull { ext ->
                        (ext.mimeType == MimeTypes.TEXT_SSA || ext.codec in setOf("ass", "ssa")) &&
                            (label.isNotBlank() && ext.label == label)
                    } ?: target.externalSubs.singleOrNull { ext ->
                        ext.mimeType == MimeTypes.TEXT_SSA || ext.codec in setOf("ass", "ssa")
                    }
                if (matchedExt != null) return matchedExt.url to true
                val sidecarAss =
                    target.item.subs.firstOrNull { u ->
                        val leaf = Uri.parse(u).lastPathSegment.orEmpty().substringAfterLast('/')
                        (leaf.endsWith(".ass", true) || leaf.endsWith(".ssa", true)) &&
                            (label.isBlank() || leaf == label)
                    }
                if (sidecarAss != null) return sidecarAss to true
            }
            return (id.ifBlank { "ass_0" }) to false
        }
    }
    return null
}

/**
 * Bounded short-TTL in-memory cache for fetched UTF-8 external subtitles so Media3's
 * [SubtitleTranscodingDataSource] and [fetchExternalSubtitleUtf8] (for native libass) share the
 * initial HTTP fetch and never download the same `.ass`/`.ssa` file twice.
 */
object ExternalSubtitleFetchCache {
    private const val MAX_ENTRIES = 8
    private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024
    private const val TTL_MS = 60_000L

    private data class Entry(val bytes: ByteArray, val savedAtMs: Long)

    private val lock = Any()
    private val cache =
        object : LinkedHashMap<String, Entry>(MAX_ENTRIES + 1, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>): Boolean =
                size > MAX_ENTRIES
        }

    private fun key(sourceId: String, subUrl: String): String = "$sourceId|$subUrl"

    fun get(sourceId: String, subUrl: String, nowMs: Long = System.nanoTime() / 1_000_000L): ByteArray? {
        if (subUrl.isBlank()) return null
        val k = key(sourceId, subUrl)
        synchronized(lock) {
            val e = cache[k] ?: return null
            if (nowMs - e.savedAtMs > TTL_MS) {
                cache.remove(k)
                return null
            }
            return e.bytes.copyOf()
        }
    }

    fun put(
        sourceId: String,
        subUrl: String,
        utf8Bytes: ByteArray,
        nowMs: Long = System.nanoTime() / 1_000_000L,
    ) {
        if (subUrl.isBlank() || utf8Bytes.isEmpty() || utf8Bytes.size > MAX_ENTRY_BYTES) return
        val k = key(sourceId, subUrl)
        synchronized(lock) {
            cache[k] = Entry(utf8Bytes.copyOf(), nowMs)
        }
    }

    fun clear() {
        synchronized(lock) { cache.clear() }
    }
}

/**
 * Pure JVM HTTP(S) external subtitle fetcher using the media-stream redirect client (supports
 * HTTPS Emby -> HTTP CDN 302, up to 12 hops, embedded `user:pass@`, origin-scoped cookies, and
 * strict cross-origin credential stripping) with first-fetch reuse via [ExternalSubtitleFetchCache].
 */
fun fetchExternalSubtitleHttpUtf8(
    target: PlaybackTarget,
    subUrl: String,
    useCache: Boolean = true,
): ByteArray {
    if (useCache) {
        ExternalSubtitleFetchCache.get(target.source.id, subUrl)?.let { return it }
    }
    val sanitized = sanitizeMediaUrl(subUrl)
    val subHttp = sanitized.url
    val targetHttp = runCatching { sanitizeMediaUrl(target.url).url }.getOrNull()
    val rootHttp = runCatching { safe(target.source.root) }.getOrNull()
    val reqHeaders = LinkedHashMap<String, String>()
    if (target.source.isMediaServer || target.source.kind == dev.njzy.purevideo.core.model.Kind.DAV) {
        reqHeaders.putAll(target.source.headersForUrl(subHttp))
    } else {
        val sameOrigin =
            (targetHttp != null && subHttp.same(targetHttp)) ||
                (rootHttp != null && subHttp.same(rootHttp))
        if (sameOrigin) {
            reqHeaders.putAll(target.headers)
        }
    }
    if (!sanitized.basicAuthHeader.isNullOrBlank()) {
        reqHeaders["Authorization"] = sanitized.basicAuthHeader
    }
    val allowedOrigins =
        listOfNotNull(
            subHttp.takeIf { rootHttp == null || it.same(rootHttp) || sanitized.basicAuthHeader != null },
            rootHttp,
        )
    val subClient =
        buildSubtitleScopedHttpClient(
            base = client,
            source = target.source,
            allowedOriginUrls = allowedOrigins,
            hasInitialAuthHeaders = reqHeaders.isNotEmpty(),
        )
    val reqBuilder = Request.Builder().url(subHttp)
    reqHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
    val raw =
        subClient.newCall(reqBuilder.build()).execute().use { r ->
            if (!r.isSuccessful) ByteArray(0) else r.body?.bytes() ?: ByteArray(0)
        }
    val utf8 = SubtitleCharset.transcodeToUtf8(raw)
    if (useCache && utf8.isNotEmpty()) {
        ExternalSubtitleFetchCache.put(target.source.id, subUrl, utf8)
    }
    return utf8
}

/**
 * Fetches an external `.ass`/`.ssa` subtitle from Emby/Jellyfin/WebDAV/SMB/SAF and transcodes
 * legacy encodings (GBK/Big5/UTF-16/Shift_JIS) cleanly into UTF-8 for native libass rendering.
 */
fun fetchExternalSubtitleUtf8(ctx: Context, target: PlaybackTarget, subUrl: String): ByteArray {
    ExternalSubtitleFetchCache.get(target.source.id, subUrl)?.let { return it }
    if (
        subUrl.startsWith("http://", ignoreCase = true) ||
            subUrl.startsWith("https://", ignoreCase = true)
    ) {
        return fetchExternalSubtitleHttpUtf8(target, subUrl, useCache = true)
    }
    val raw: ByteArray =
        when {
            subUrl.startsWith("smb:", ignoreCase = true) -> {
                val ds = SmbDataSource(target.source)
                SubtitleCharset.readAllBounded(ds, DataSpec(Uri.parse(subUrl)))
            }
            subUrl.startsWith("content:", ignoreCase = true) -> {
                ctx.contentResolver.openInputStream(Uri.parse(subUrl))?.use { it.readBytes() }
                    ?: ByteArray(0)
            }
            subUrl.startsWith("file:", ignoreCase = true) -> {
                val p = Uri.parse(subUrl).path
                if (!p.isNullOrBlank()) runCatching { java.io.File(p).readBytes() }.getOrDefault(ByteArray(0))
                else ByteArray(0)
            }
            subUrl.startsWith("/") -> {
                runCatching { java.io.File(subUrl).readBytes() }.getOrDefault(ByteArray(0))
            }
            else -> ByteArray(0)
        }
    val utf8 = SubtitleCharset.transcodeToUtf8(raw)
    if (utf8.isNotEmpty()) {
        ExternalSubtitleFetchCache.put(target.source.id, subUrl, utf8)
    }
    return utf8
}

/**
 * Sanitizes an ASS track key before logging to Logcat so external subtitle URLs carrying
 * `?api_key=...`, tokens, or embedded `user:pass@` userinfo are NEVER logged in plaintext.
 */
fun sanitizeSubtitleTrackKeyForLog(trackKey: String): String {
    val trimmed = trackKey.trim()
    if (trimmed.isEmpty()) return ""
    if (
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    ) {
        val noQuery = trimmed.substringBefore('?').substringBefore('#')
        val schemeEnd = noQuery.indexOf("://")
        if (schemeEnd > 0) {
            val scheme = noQuery.substring(0, schemeEnd + 3)
            val rest = noQuery.substring(schemeEnd + 3)
            val slashIdx = rest.indexOf('/')
            val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
            val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""
            val cleanAuthority = authority.substringAfterLast('@')
            return "$scheme$cleanAuthority$path"
        }
        return noQuery
    }
    return trimmed.substringBefore('?').substringBefore('#')
}

/**
 * Extracts embedded `.ttf`/`.otf`/`.ttc` fonts from a Matroska stream using PureVideo's unified
 * 64-bit random-access block source (works identically across Emby, Jellyfin, SMB, WebDAV, and SAF).
 * Always passes `disablePrefetch = true` to avoid 12 MiB background read-ahead storms on remote streams.
 */
fun loadMkvFontsForTarget(
    ctx: Context,
    target: PlaybackTarget,
    disablePrefetch: Boolean = true,
): List<EmbeddedFontAsset> {
    if (target.source.kind == dev.njzy.purevideo.core.model.Kind.BILI) return emptyList()
    if (target.url.substringBefore('?').endsWith(".m3u8", ignoreCase = true)) {
        return emptyList()
    }
    return openMvcBlockSource(ctx, target, disablePrefetch = disablePrefetch).use { src ->
        MkvFontScanner.extractFonts(src.size()) { off, buf, len -> src.readAt(off, buf, len) }
    }
}


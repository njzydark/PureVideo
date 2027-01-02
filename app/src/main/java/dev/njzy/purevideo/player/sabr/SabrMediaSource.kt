package dev.njzy.purevideo.player.sabr

import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleQueue
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import dev.njzy.purevideo.core.plugin.PluginFormatSpec
import dev.njzy.purevideo.core.plugin.PluginSabrSpec
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Native Jetpack Media3 `1.6.1` [BaseMediaSource] driving YouTube UMP/SABR streaming in pure Kotlin:
 * - Zero ExoPlayer 2, zero `protoc`, zero SmartTube dependencies
 * - Reuses Media3's native [FragmentedMp4Extractor] & [MatroskaExtractor] + [SampleQueue]
 * - Supports AV1, VP9, H.264/AVC (including 4K HDR10/HLG) + AAC & Opus
 * - Accurate time-based seeking (`seekToUs`), SABR redirect/cookie/context updates, and bandwidth telemetry
 */
class SabrMediaSource(
    private val mediaItem: MediaItem,
    private val sabrSpec: PluginSabrSpec,
    private val headers: Map<String, String> = emptyMap(),
    private val httpClient: SabrHttpClient = OkHttpSabrHttpClient(),
    private val onReloadRequested: ((reloadToken: String) -> PluginSabrSpec?)? = null,
    private val onRefreshPoToken: ((forceRefresh: Boolean) -> String?)? = null,
) : BaseMediaSource() {
    private var transferListener: TransferListener? = null
    @Volatile private var hasPublishedTimeline: Boolean = false
    @Volatile private var lastPublishedDurationUs: Long = Long.MIN_VALUE

    override fun getMediaItem(): MediaItem = mediaItem

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        transferListener = mediaTransferListener
        publishTimeline(sabrSpec.durationMs)
    }

    override fun maybeThrowSourceInfoRefreshError() {}

    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod =
        SabrMediaPeriod(
            sabrSpec = sabrSpec,
            headers = headers,
            allocator = allocator,
            httpClient = httpClient,
            transferListener = transferListener,
            onDurationKnown = { durationMs -> publishTimeline(durationMs) },
            onReloadRequested = onReloadRequested,
            onRefreshPoToken = onRefreshPoToken,
        )

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        (mediaPeriod as? SabrMediaPeriod)?.release()
    }

    override fun releaseSourceInternal() {
        transferListener = null
        hasPublishedTimeline = false
        lastPublishedDurationUs = Long.MIN_VALUE
    }

    private fun publishTimeline(durationMs: Long) {
        val durationUs = if (!sabrSpec.isLive && durationMs > 0L) durationMs * 1000L else C.TIME_UNSET
        if (!shouldPublishSabrTimeline(hasPublishedTimeline, lastPublishedDurationUs, durationUs)) {
            return
        }
        hasPublishedTimeline = true
        lastPublishedDurationUs = durationUs
        val timeline =
            SinglePeriodTimeline(
                durationUs,
                /* isSeekable = */ !sabrSpec.isLive && durationUs != C.TIME_UNSET,
                /* isDynamic = */ sabrSpec.isLive,
                /* useLiveConfiguration = */ sabrSpec.isLive,
                /* manifest = */ null,
                mediaItem,
            )
        refreshSourceInfo(timeline)
    }
}

internal fun shouldPublishSabrTimeline(
    hasPublished: Boolean,
    lastDurationUs: Long,
    newDurationUs: Long,
): Boolean = !hasPublished || newDurationUs != lastDurationUs

/**
 * Pure gate for `SabrMediaPeriod.triggerFetchBatch`:
 * Per Media3 `SequenceableLoader.continueLoading()` contract, NEVER return `true` when an async
 * fetch is already in flight (`loadingFlag == true`), or `MergingMediaPeriod`'s
 * `CompositeSequenceableLoader` (`do { ... } while (madeProgressThisIteration)`) will busy-spin
 * `ExoPlayer:Playback` at 100% CPU for the entire HTTP RTT (200-486 ms).
 * Only `seekToUs()` sets `queuePendingIfBusy = true` so a cancelled old fetch chains into the seek.
 */
internal fun tryAcquireSabrFetchSlot(
    released: Boolean,
    loadingFinished: Boolean,
    loadingFlag: AtomicBoolean,
    pendingReloadFlag: AtomicBoolean,
    queuePendingIfBusy: Boolean,
): Boolean {
    if (released || loadingFinished) return false
    if (!loadingFlag.compareAndSet(false, true)) {
        if (queuePendingIfBusy) {
            pendingReloadFlag.set(true)
        }
        return false
    }
    pendingReloadFlag.set(false)
    return true
}

/**
 * Reusable pool of 8 KiB byte slabs (strictly below Android ART's 12 KiB Large Object Space
 * threshold) shared across a track's lifetime so streaming 16+ MB 4K segments generates near-zero
 * heap churn and zero LOS GC spikes.
 */
internal class ByteSlabPool(
    val slabSize: Int = 8_192,
    maxSlabs: Int = 96,
) {
    private val pool = ArrayBlockingQueue<ByteArray>(maxSlabs)

    fun acquire(): ByteArray = pool.poll() ?: ByteArray(slabSize)

    fun release(buf: ByteArray) {
        if (buf.size == slabSize) {
            pool.offer(buf)
        }
    }
}

/**
 * Bounded, pooled, deadlock-free streaming [DataReader] piping incremental network chunks from
 * `PureVideo-SABR-Loader` directly into a background Media3 extractor thread (~512 KiB max
 * in-flight instead of buffering entire 16.5 MB 4K segments in memory).
 */
internal class StreamingChunkPipe(
    private val pool: ByteSlabPool,
    capacity: Int = 64,
) : DataReader {
    private class ChunkItem(val buf: ByteArray, val len: Int)
    private class DrainBarrier(val latch: CountDownLatch)
    private object EndSentinel

    private val queue = ArrayBlockingQueue<Any>(capacity)
    @Volatile private var aborted = false
    private var current: ChunkItem? = null
    private var currentOffset: Int = 0

    fun write(src: ByteArray, offset: Int, length: Int): Boolean {
        if (length <= 0) return !aborted
        var pos = offset
        var rem = length
        while (rem > 0 && !aborted) {
            val slab = pool.acquire()
            val take = minOf(rem, slab.size)
            System.arraycopy(src, pos, slab, 0, take)
            val item = ChunkItem(slab, take)
            var offered = false
            while (!aborted) {
                if (queue.offer(item, 50L, TimeUnit.MILLISECONDS)) {
                    offered = true
                    break
                }
            }
            if (!offered) {
                pool.release(slab)
                return false
            }
            pos += take
            rem -= take
        }
        return !aborted
    }

    /**
     * Pushes a barrier after the final byte of a segment and waits until the extractor consumes
     * all preceding bytes and reaches the next element boundary (committing all samples).
     */
    fun drain(timeoutMs: Long = 3_000L): Boolean {
        if (aborted) return false
        val barrier = DrainBarrier(CountDownLatch(1))
        var offered = false
        while (!aborted) {
            if (queue.offer(barrier, 50L, TimeUnit.MILLISECONDS)) {
                offered = true
                break
            }
        }
        if (!offered || aborted) {
            barrier.latch.countDown()
            return false
        }
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (!aborted) {
            val remMs = ((deadlineNs - System.nanoTime()) / 1_000_000L).coerceIn(1L, 100L)
            if (barrier.latch.await(remMs, TimeUnit.MILLISECONDS)) return true
            if (System.nanoTime() >= deadlineNs) return false
        }
        return false
    }

    fun finishEof() {
        var attempts = 0
        while (!aborted && attempts++ < 40) {
            if (queue.offer(EndSentinel, 50L, TimeUnit.MILLISECONDS)) return
        }
        queue.offer(EndSentinel)
    }

    fun abort() {
        aborted = true
        val drained = ArrayList<Any>(64)
        queue.drainTo(drained)
        for (item in drained) {
            when (item) {
                is ChunkItem -> pool.release(item.buf)
                is DrainBarrier -> item.latch.countDown()
            }
        }
        queue.offer(EndSentinel)
    }

    fun recycleRemainder() {
        current?.let { pool.release(it.buf) }
        current = null
        currentOffset = 0
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        while (true) {
            val cur = current
            if (cur != null) {
                val avail = cur.len - currentOffset
                val take = minOf(length, avail)
                System.arraycopy(cur.buf, currentOffset, buffer, offset, take)
                currentOffset += take
                if (currentOffset >= cur.len) {
                    pool.release(cur.buf)
                    current = null
                    currentOffset = 0
                }
                return take
            }
            if (aborted) return C.RESULT_END_OF_INPUT
            val next =
                try {
                    queue.take()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return C.RESULT_END_OF_INPUT
                }
            when (next) {
                is ChunkItem -> {
                    current = next
                    currentOffset = 0
                }
                is DrainBarrier -> {
                    next.latch.countDown()
                }
                EndSentinel -> {
                    return C.RESULT_END_OF_INPUT
                }
            }
        }
    }
}

/**
 * Backfills container-omitted metadata (`frameRate`, dimensions, `codecs`, `averageBitrate`) from
 * YouTube's `PluginFormatSpec` into the [Format] emitted by [FragmentedMp4Extractor] /
 * [MatroskaExtractor].
 *
 * Without an explicit `frameRate` (both extractors commonly emit `Format.NO_VALUE = -1f`), Media3's
 * `VideoFrameReleaseHelper` cannot declare the stream's cadence (30/60 fps) to Android's
 * `Surface.setFrameRate()` on PICO Space Pro's 90 Hz display and codec diagnostics report `fps=0`.
 */
internal fun enrichSabrExtractedFormat(
    extracted: Format,
    spec: PluginFormatSpec,
    isVideo: Boolean,
): Format {
    val missingFps =
        isVideo &&
            (!extracted.frameRate.isFinite() || extracted.frameRate <= 0f) &&
            spec.fps > 0
    val missingWidth = isVideo && extracted.width <= 0 && spec.width > 0
    val missingHeight = isVideo && extracted.height <= 0 && spec.height > 0
    val missingCodecs = extracted.codecs.isNullOrBlank() && spec.codecs.isNotBlank()
    val missingBitrate = extracted.averageBitrate == Format.NO_VALUE && spec.bitrate > 0L
    if (!missingFps && !missingWidth && !missingHeight && !missingCodecs && !missingBitrate) {
        return extracted
    }
    return extracted.buildUpon().apply {
        if (missingFps) setFrameRate(spec.fps.toFloat())
        if (missingWidth) setWidth(spec.width)
        if (missingHeight) setHeight(spec.height)
        if (missingCodecs) setCodecs(spec.codecs)
        if (missingBitrate) setAverageBitrate(spec.bitrate.toInt())
    }.build()
}

private class SabrEnrichingTrackOutput(
    private val delegate: TrackOutput,
    private val spec: PluginFormatSpec,
    private val isVideo: Boolean,
) : TrackOutput {
    override fun format(format: Format) {
        delegate.format(enrichSabrExtractedFormat(format, spec, isVideo))
    }

    override fun sampleData(
        input: DataReader,
        length: Int,
        allowEndOfInput: Boolean,
        sampleDataPart: Int,
    ): Int = delegate.sampleData(input, length, allowEndOfInput, sampleDataPart)

    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
        delegate.sampleData(data, length, sampleDataPart)
    }

    override fun sampleMetadata(
        timeUs: Long,
        flags: Int,
        size: Int,
        offset: Int,
        cryptoData: TrackOutput.CryptoData?,
    ) {
        delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
    }
}

private class SabrTrackPipeline(
    val formatSpec: PluginFormatSpec,
    val formatId: SabrFormatId,
    val sampleQueue: SampleQueue,
    private val isVideo: Boolean,
) {
    private val isWebm = formatSpec.mimeType.contains("webm", ignoreCase = true)
    private val pool = ByteSlabPool(slabSize = 8_192, maxSlabs = if (isVideo) 96 else 32)
    private val lifecycleLock = Any()
    private val extractorExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                r.run()
            }, if (isVideo) "PureVideo-SABR-ExtV" else "PureVideo-SABR-ExtA").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }

    @Volatile private var activePipe: StreamingChunkPipe? = null
    @Volatile private var extractorDoneLatch: CountDownLatch? = null
    @Volatile private var released: Boolean = false
    @Volatile private var initFed: Boolean = false
    @Volatile private var extractorError: IOException? = null

    // Per-segment streaming state (accessed strictly by PureVideo-SABR-Loader sequentially)
    private var segmentStartWriteIndex: Int = 0
    private var webmHeaderInspecting: Boolean = false
    private val webmProbeBuf = ByteArrayOutputStream(256)

    private fun createExtractor(): Extractor {
        val ext: Extractor =
            if (isWebm) {
                MatroskaExtractor(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
            } else {
                FragmentedMp4Extractor(FragmentedMp4Extractor.FLAG_WORKAROUND_IGNORE_EDIT_LISTS)
            }
        val trackOutput: TrackOutput = SabrEnrichingTrackOutput(sampleQueue, formatSpec, isVideo)
        ext.init(
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = trackOutput
                override fun endTracks() {}
                override fun seekMap(seekMap: SeekMap) {}
            }
        )
        return ext
    }

    private fun ensureExtractorRunningLocked(): StreamingChunkPipe? {
        if (released) return null
        activePipe?.let { return it }
        val pipe = StreamingChunkPipe(pool, capacity = if (isVideo) 64 else 32)
        val doneLatch = CountDownLatch(1)
        val ext = createExtractor()
        activePipe = pipe
        extractorDoneLatch = doneLatch
        extractorExecutor.execute {
            val input = DefaultExtractorInput(pipe, 0L, C.LENGTH_UNSET.toLong())
            val positionHolder = PositionHolder()
            try {
                while (!released) {
                    val res =
                        try {
                            ext.read(input, positionHolder)
                        } catch (_: java.io.EOFException) {
                            Extractor.RESULT_END_OF_INPUT
                        }
                    if (res == Extractor.RESULT_END_OF_INPUT || res == Extractor.RESULT_SEEK) break
                }
            } catch (e: Throwable) {
                if (!released) {
                    extractorError = (e as? IOException) ?: IOException(e.message ?: "SABR extract error", e)
                }
            } finally {
                pipe.abort()
                pipe.recycleRemainder()
                runCatching { ext.release() }
                doneLatch.countDown()
            }
        }
        return pipe
    }

    private fun stopExtractorLocked() {
        val oldPipe = activePipe
        val oldLatch = extractorDoneLatch
        activePipe = null
        extractorDoneLatch = null
        oldPipe?.abort()
        oldLatch?.let { runCatching { it.await(2_000L, TimeUnit.MILLISECONDS) } }
    }

    fun feedInitSegment(bytes: ByteArray) {
        if (bytes.isEmpty() || released) return
        val pipe =
            synchronized(lifecycleLock) {
                if (released || initFed) return
                initFed = true
                ensureExtractorRunningLocked()
            } ?: return
        pipe.write(bytes, 0, bytes.size)
    }

    fun beginStreamingSegment(cachedInitSegment: ByteArray?) {
        if (released) return
        var initToWrite: ByteArray? = null
        val pipe =
            synchronized(lifecycleLock) {
                if (released) return
                val p = ensureExtractorRunningLocked() ?: return
                if (!initFed && cachedInitSegment != null && cachedInitSegment.isNotEmpty()) {
                    initFed = true
                    initToWrite = cachedInitSegment
                }
                p
            }
        initToWrite?.let { pipe.write(it, 0, it.size) }
        segmentStartWriteIndex = sampleQueue.writeIndex
        webmProbeBuf.reset()
        webmHeaderInspecting = isWebm
    }

    fun writeStreamingChunk(data: ByteArray, offset: Int, length: Int) {
        if (released || length <= 0) return
        val pipe = activePipe ?: return
        if (!webmHeaderInspecting) {
            pipe.write(data, offset, length)
            return
        }
        // Inspect only the leading header (<= 8 KiB) of WebM segments to strip repeated live
        // EBML/Segment headers while leaving standard VOD Clusters zero-copy pass-through.
        val take = minOf(length, (8_192 - webmProbeBuf.size()).coerceAtLeast(0))
        if (take > 0) {
            webmProbeBuf.write(data, offset, take)
        }
        val probe = webmProbeBuf.toByteArray()
        if (probe.size < 4) return
        val remainingOffset = offset + take
        val remainingLen = length - take
        if (!startsWithWebmSegmentOrEbml(probe)) {
            webmHeaderInspecting = false
            webmProbeBuf.reset()
            pipe.write(probe, 0, probe.size)
            if (remainingLen > 0) pipe.write(data, remainingOffset, remainingLen)
        } else if (!initFed) {
            initFed = true
            webmHeaderInspecting = false
            webmProbeBuf.reset()
            pipe.write(probe, 0, probe.size)
            if (remainingLen > 0) pipe.write(data, remainingOffset, remainingLen)
        } else {
            val clusterPos = findWebmClusterOffset(probe)
            if (clusterPos > 0) {
                webmHeaderInspecting = false
                webmProbeBuf.reset()
                pipe.write(probe, clusterPos, probe.size - clusterPos)
                if (remainingLen > 0) pipe.write(data, remainingOffset, remainingLen)
            } else if (probe.size >= 8_192) {
                webmHeaderInspecting = false
                webmProbeBuf.reset()
                pipe.write(probe, 0, probe.size)
                if (remainingLen > 0) pipe.write(data, remainingOffset, remainingLen)
            }
        }
    }

    fun completeStreamingSegment() {
        if (released) return
        val pipe = activePipe ?: return
        if (webmHeaderInspecting && webmProbeBuf.size() > 0) {
            val probe = webmProbeBuf.toByteArray()
            webmHeaderInspecting = false
            webmProbeBuf.reset()
            pipe.write(probe, 0, probe.size)
        } else {
            webmHeaderInspecting = false
            webmProbeBuf.reset()
        }
        pipe.drain(timeoutMs = 3_000L)
    }

    fun abortStreamingSegment(cachedInitSegment: ByteArray?) {
        if (released) return
        webmHeaderInspecting = false
        webmProbeBuf.reset()
        // Abort pipe outside lifecycleLock first to unblock any active write/drain/read immediately.
        activePipe?.abort()
        var initToWrite: ByteArray? = null
        val newPipe =
            synchronized(lifecycleLock) {
                if (released) return
                stopExtractorLocked()
                val safeDiscardIdx = maxOf(segmentStartWriteIndex, sampleQueue.readIndex)
                if (safeDiscardIdx < sampleQueue.writeIndex) {
                    runCatching { sampleQueue.discardUpstreamSamples(safeDiscardIdx) }
                }
                initFed = false
                extractorError = null
                val p = ensureExtractorRunningLocked()
                if (cachedInitSegment != null && cachedInitSegment.isNotEmpty()) {
                    initFed = true
                    initToWrite = cachedInitSegment
                }
                p
            }
        initToWrite?.let { newPipe?.write(it, 0, it.size) }
    }

    fun resetForSeek(cachedInitSegment: ByteArray?) {
        if (released) return
        // Abort outside lifecycleLock so PureVideo-SABR-Loader unblocks immediately (zero deadlock).
        activePipe?.abort()
        var initToWrite: ByteArray? = null
        val newPipe =
            synchronized(lifecycleLock) {
                if (released) return
                stopExtractorLocked()
                sampleQueue.reset(false)
                // Do NOT call sampleQueue.setStartTimeUs(startTimeUs): YouTube SABR seeks land on
                // the preceding sync keyframe (e.g. 118.4s when seeking to 120.0s). Letting ExoPlayer
                // decode from that keyframe ensures immediate frame output without dropping the IDR.
                initFed = false
                extractorError = null
                val p = ensureExtractorRunningLocked()
                if (cachedInitSegment != null && cachedInitSegment.isNotEmpty()) {
                    initFed = true
                    initToWrite = cachedInitSegment
                }
                p
            }
        initToWrite?.let { newPipe?.write(it, 0, it.size) }
    }

    fun finishEndOfStream() {
        activePipe?.finishEof()
    }

    fun maybeThrowExtractorError() {
        extractorError?.let { throw it }
    }

    fun release() {
        released = true
        activePipe?.abort()
        synchronized(lifecycleLock) {
            stopExtractorLocked()
            extractorExecutor.shutdownNow()
            sampleQueue.release()
        }
    }
}

private class SabrMediaPeriod(
    sabrSpec: PluginSabrSpec,
    headers: Map<String, String>,
    allocator: Allocator,
    httpClient: SabrHttpClient,
    private val transferListener: TransferListener?,
    private val onDurationKnown: (Long) -> Unit,
    onReloadRequested: ((reloadToken: String) -> PluginSabrSpec?)?,
    onRefreshPoToken: ((forceRefresh: Boolean) -> String?)?,
) : MediaPeriod {
    private val playbackLooper: Looper = Looper.myLooper() ?: Looper.getMainLooper()
    private val playbackHandler = Handler(playbackLooper)
    private val loaderExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread({
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                r.run()
            }, "PureVideo-SABR-Loader").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY + 1
            }
        }

    private val dummySpec = DataSpec(android.net.Uri.parse(sabrSpec.serverAbrStreamingUrl.ifBlank { "https://sabr.local/" }))

    private val session =
        SabrSession(
            initialSpec = sabrSpec,
            headers = headers,
            httpClient = httpClient,
            onBytesTransferred = { bytes ->
                transferListener?.onBytesTransferred(
                    /* source = */ object : androidx.media3.datasource.DataSource {
                        override fun addTransferListener(tl: TransferListener) {}
                        override fun open(dataSpec: DataSpec): Long = C.LENGTH_UNSET.toLong()
                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = C.RESULT_END_OF_INPUT
                        override fun getUri(): android.net.Uri = dummySpec.uri
                        override fun close() {}
                    },
                    dummySpec,
                    true,
                    bytes,
                )
            },
            onReloadRequested = onReloadRequested,
            onRefreshPoToken = onRefreshPoToken,
        )

    private val pipelines: List<SabrTrackPipeline> =
        buildList {
            val vFmt = session.videoFormat
            val vId = session.videoFormatId
            if (vFmt != null && vId != null) {
                add(SabrTrackPipeline(vFmt, vId, SampleQueue.createWithoutDrm(allocator), isVideo = true))
            }
            val aFmt = session.audioFormat
            val aId = session.audioFormatId
            if (aFmt != null && aId != null) {
                add(SabrTrackPipeline(aFmt, aId, SampleQueue.createWithoutDrm(allocator), isVideo = false))
            }
        }

    private var callback: MediaPeriod.Callback? = null
    private var trackGroups: TrackGroupArray = TrackGroupArray.EMPTY
    private var prepared = false
    private val released = AtomicBoolean(false)
    private val loading = AtomicBoolean(false)
    private val pendingReload = AtomicBoolean(false)
    private val loadGeneration = AtomicLong(0L)
    @Volatile private var loadingFinished = false
    @Volatile private var fatalError: IOException? = null
    @Volatile private var lastReadPositionUs: Long = 0L
    @Volatile private var lastReadSampleUs: Long = 0L
    private val isLiveStream: Boolean = sabrSpec.isLive
    private val deferredWakeupPosted = AtomicBoolean(false)
    private val deferredWakeupRunnable = Runnable {
        deferredWakeupPosted.set(false)
        if (!released.get() && !loadingFinished && fatalError == null) {
            callback?.onContinueLoadingRequested(this@SabrMediaPeriod)
        }
    }

    private fun scheduleDeferredContinueLoading(delayMs: Long) {
        if (released.get() || loadingFinished || fatalError != null) return
        if (deferredWakeupPosted.compareAndSet(false, true)) {
            playbackHandler.postDelayed(deferredWakeupRunnable, delayMs.coerceIn(250L, 3_000L))
        }
    }

    private fun cancelDeferredContinueLoading() {
        if (deferredWakeupPosted.getAndSet(false)) {
            playbackHandler.removeCallbacks(deferredWakeupRunnable)
        }
    }

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        this.callback = callback
        lastReadPositionUs = positionUs.coerceAtLeast(0L)
        if (pipelines.isEmpty()) {
            fatalError = IOException("No supported SABR video/audio formats found")
            return
        }
        if (positionUs > 0L) {
            session.seekTo(positionUs / 1000L)
        }
        triggerFetchBatch(isInitialPrepare = true)
    }

    override fun maybeThrowPrepareError() {
        fatalError?.let { throw it }
    }

    override fun getTrackGroups(): TrackGroupArray = trackGroups

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long {
        lastReadPositionUs = positionUs.coerceAtLeast(0L)
        for (i in selections.indices) {
            if (streams[i] != null && (selections[i] == null || !mayRetainStreamFlags[i])) {
                streams[i] = null
            }
            val sel = selections[i]
            if (streams[i] == null && sel != null) {
                val trackIdx = trackGroups.indexOf(sel.trackGroup)
                if (trackIdx in pipelines.indices) {
                    streams[i] = SabrSampleStreamImpl(trackIdx)
                    streamResetFlags[i] = true
                }
            }
        }
        return positionUs
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        lastReadPositionUs = positionUs
        pipelines.forEach { p -> p.sampleQueue.discardTo(positionUs, toKeyframe, false) }
    }

    override fun readDiscontinuity(): Long = C.TIME_UNSET

    override fun seekToUs(positionUs: Long): Long {
        val clamped = positionUs.coerceAtLeast(0L)
        lastReadPositionUs = clamped
        lastReadSampleUs = clamped
        cancelDeferredContinueLoading()
        val allInBuffer = pipelines.isNotEmpty() && pipelines.all { it.sampleQueue.seekTo(clamped, false) }
        if (allInBuffer) {
            return clamped
        }
        loadGeneration.incrementAndGet()
        loadingFinished = false
        fatalError = null
        session.seekTo(clamped / 1000L)
        pipelines.forEach { p ->
            val isVideo = p.formatId == session.videoFormatId
            p.resetForSeek(session.cachedInitSegment(isVideo))
        }
        // Seek is the ONLY path that passes `queuePendingIfBusy = true`: if an earlier HTTP POST
        // is still unwinding after `session.seekTo()` cancelled it, queue one follow-up fetch so
        // the seek target is still retrieved immediately once `loading` flips back to `false`.
        triggerFetchBatch(isInitialPrepare = false, queuePendingIfBusy = true)
        return clamped
    }

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long = positionUs

    override fun getBufferedPositionUs(): Long {
        if (loadingFinished) return C.TIME_END_OF_SOURCE
        if (pipelines.isEmpty()) return 0L
        var minBuffered = Long.MAX_VALUE
        for (p in pipelines) {
            if (session.isTrackEnded(p.formatId)) continue
            val largest = p.sampleQueue.largestQueuedTimestampUs
            if (largest == Long.MIN_VALUE) return lastReadPositionUs
            if (largest < minBuffered) minBuffered = largest
        }
        return if (minBuffered == Long.MAX_VALUE) C.TIME_END_OF_SOURCE else minBuffered
    }

    override fun getNextLoadPositionUs(): Long = getBufferedPositionUs()

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean {
        if (released.get() || loadingFinished || fatalError != null) return false
        lastReadPositionUs = loadingInfo.playbackPositionUs.coerceAtLeast(0L)
        // Let ExoPlayer's DefaultLoadControl (CinemaBufferPolicy: 25s..50s & adaptive targetBufferBytes)
        // control VOD readahead directly — refusing early at 25s caused ExoPlayerImplInternal to stop
        // polling until buffer hit 0s (periodic rebuffering). Only cap live-edge streams here and
        // always schedule a bounded wakeup so playback never starves.
        if (isLiveStream && prepared) {
            val bufferedUs = getBufferedPositionUs()
            val refPosUs = maxOf(lastReadPositionUs, lastReadSampleUs)
            val aheadUs = if (bufferedUs == C.TIME_END_OF_SOURCE) Long.MAX_VALUE else (bufferedUs - refPosUs)
            if (aheadUs >= 20_000_000L) {
                scheduleDeferredContinueLoading(1_500L)
                return false
            }
        } else if (!isLiveStream && prepared && deferredWakeupPosted.get()) {
            val bufferedUs = getBufferedPositionUs()
            val refPosUs = maxOf(lastReadPositionUs, lastReadSampleUs)
            val aheadUs = if (bufferedUs == C.TIME_END_OF_SOURCE) Long.MAX_VALUE else (bufferedUs - refPosUs)
            if (aheadUs >= 15_000_000L) {
                return false
            }
        }
        cancelDeferredContinueLoading()
        // CRITICAL: MUST pass `queuePendingIfBusy = false` and return `false` when a fetch is
        // already in flight. When external WebVTT subtitles are merged via `MergingMediaSource`,
        // `CompositeSequenceableLoader.continueLoading()` loops `do { ... } while (madeProgress)`;
        // returning `true` while `loading == true` busy-spins `ExoPlayer:Playback` at 100% CPU for
        // the entire HTTP RTT (200-486 ms on B3110), starving `AudioTrack` and dropping frames.
        return triggerFetchBatch(isInitialPrepare = !prepared, queuePendingIfBusy = false)
    }

    override fun isLoading(): Boolean = loading.get()

    override fun reevaluateBuffer(positionUs: Long) {
        lastReadPositionUs = positionUs.coerceAtLeast(0L)
    }

    private fun triggerFetchBatch(
        isInitialPrepare: Boolean,
        queuePendingIfBusy: Boolean = false,
    ): Boolean {
        if (
            !tryAcquireSabrFetchSlot(
                released = released.get(),
                loadingFinished = loadingFinished,
                loadingFlag = loading,
                pendingReloadFlag = pendingReload,
                queuePendingIfBusy = queuePendingIfBusy,
            )
        ) {
            return false
        }
        val gen = loadGeneration.get()
        loaderExecutor.execute {
            try {
                var attempts = 0
                var readyForPrepare = prepared

                fun maybePublishPrepared(forceFallback: Boolean) {
                    if (readyForPrepare || released.get() || gen != loadGeneration.get()) return
                    val allHaveFormats = pipelines.all { it.sampleQueue.upstreamFormat != null }
                    val allHaveSamples = pipelines.all { it.sampleQueue.largestQueuedTimestampUs != Long.MIN_VALUE }
                    if ((allHaveFormats && allHaveSamples) || (forceFallback && (allHaveFormats || loadingFinished))) {
                        readyForPrepare = true
                        val groups =
                            pipelines.mapNotNull { p ->
                                val fmt = p.sampleQueue.upstreamFormat ?: buildFallbackFormat(p.formatSpec)
                                TrackGroup(fmt)
                            }
                        if (groups.isEmpty()) {
                            throw IOException("SABR failed to initialize tracks")
                        }
                        playbackHandler.post {
                            if (!released.get() && !prepared) {
                                trackGroups = TrackGroupArray(*groups.toTypedArray())
                                prepared = true
                                callback?.onPrepared(this@SabrMediaPeriod)
                            }
                        }
                    }
                }

                fun findPipeline(fid: SabrFormatId): SabrTrackPipeline? =
                    pipelines.firstOrNull { it.formatId == fid }
                        ?: pipelines.firstOrNull { it.formatId.itag == fid.itag }

                val streamingSink =
                    object : SabrStreamingSink {
                        override fun onSegmentStart(
                            formatId: SabrFormatId,
                            segmentNumber: Int,
                            startMs: Long,
                            durationMs: Long,
                            cachedInitSegment: ByteArray?,
                        ): Boolean {
                            if (released.get() || gen != loadGeneration.get()) return true
                            findPipeline(formatId)?.beginStreamingSegment(cachedInitSegment)
                            return true
                        }

                        override fun onSegmentChunk(
                            formatId: SabrFormatId,
                            data: ByteArray,
                            offset: Int,
                            length: Int,
                        ) {
                            if (released.get() || gen != loadGeneration.get()) return
                            findPipeline(formatId)?.writeStreamingChunk(data, offset, length)
                        }

                        override fun onSegmentComplete(formatId: SabrFormatId, segmentNumber: Int) {
                            if (released.get() || gen != loadGeneration.get()) return
                            findPipeline(formatId)?.completeStreamingSegment()
                        }

                        override fun onSegmentAborted(formatId: SabrFormatId, cachedInitSegment: ByteArray?) {
                            if (released.get() || gen != loadGeneration.get()) return
                            findPipeline(formatId)?.abortStreamingSegment(cachedInitSegment)
                        }
                    }

                while (!released.get() && gen == loadGeneration.get() && !loadingFinished) {
                    val batch =
                        session.fetchNextBatch(
                            onSegmentReady = { seg ->
                                if (released.get() || gen != loadGeneration.get()) return@fetchNextBatch
                                if (seg.isInit) {
                                    findPipeline(seg.formatId)?.feedInitSegment(seg.data)
                                } else {
                                    // Stream-prepare immediately once first video+audio media segments arrive
                                    // instead of blocking for the remaining 20+ MB of the HTTP POST.
                                    maybePublishPrepared(forceFallback = false)
                                }
                            },
                            streamingSink = streamingSink,
                        )
                    if (released.get() || gen != loadGeneration.get()) break

                    if (batch.sabrError != null) {
                        throw IOException("SABR error ${batch.sabrError.code}: ${batch.sabrError.type}")
                    }
                    if (batch.streamProtectionFatal) {
                        throw IOException("SABR stream protection rejected request (status=3)")
                    }

                    if (batch.reachedEndOfStream) {
                        loadingFinished = true
                        pipelines.forEach { it.finishEndOfStream() }
                    }

                    if (!isLiveStream && session.durationMs > 0L) {
                        val dur = session.durationMs
                        playbackHandler.post { if (!released.get()) onDurationKnown(dur) }
                    }

                    if (!readyForPrepare) {
                        if (loadingFinished || ++attempts >= 5) {
                            maybePublishPrepared(forceFallback = true)
                            if (!readyForPrepare) {
                                val groups = pipelines.map { p -> TrackGroup(p.sampleQueue.upstreamFormat ?: buildFallbackFormat(p.formatSpec)) }
                                if (groups.isEmpty()) throw IOException("SABR failed to initialize tracks")
                                readyForPrepare = true
                                playbackHandler.post {
                                    if (!released.get() && !prepared) {
                                        trackGroups = TrackGroupArray(*groups.toTypedArray())
                                        prepared = true
                                        callback?.onPrepared(this@SabrMediaPeriod)
                                    }
                                }
                            }
                            break
                        }
                    } else {
                        if (batch.deliveredSegmentCount == 0 && batch.backoffMs > 0L && !loadingFinished) {
                            scheduleDeferredContinueLoading(batch.backoffMs.coerceAtMost(2_000L))
                        } else if (!isLiveStream && !loadingFinished && batch.deliveredSegmentCount > 0) {
                            // Once >15s is already buffered ahead, gently pace consecutive 16+ MB 4K
                            // bursts so background parsing never crowds opening-second playback/GC.
                            val bufAheadUs = getBufferedPositionUs().let { b ->
                                if (b == C.TIME_END_OF_SOURCE) Long.MAX_VALUE
                                else b - maxOf(lastReadPositionUs, lastReadSampleUs)
                            }
                            if (bufAheadUs in 15_000_000L..48_000_000L) {
                                scheduleDeferredContinueLoading(200L)
                            }
                        }
                        break
                    }

                    if (batch.backoffMs > 0L) {
                        Thread.sleep(batch.backoffMs.coerceAtMost(2_000L))
                    }
                }
            } catch (e: Throwable) {
                if (!released.get() && gen == loadGeneration.get()) {
                    fatalError = (e as? IOException) ?: IOException(e.message ?: "SABR load error", e)
                }
            } finally {
                loading.set(false)
                if (!released.get()) {
                    if (pendingReload.getAndSet(false) && !loadingFinished && fatalError == null) {
                        triggerFetchBatch(isInitialPrepare = !prepared)
                    } else if (!deferredWakeupPosted.get()) {
                        playbackHandler.post {
                            if (!released.get()) {
                                callback?.onContinueLoadingRequested(this@SabrMediaPeriod)
                            }
                        }
                    }
                }
            }
        }
        return true
    }

    private fun buildFallbackFormat(spec: PluginFormatSpec): Format =
        Format.Builder()
            .setId(spec.itag.toString())
            .setSampleMimeType(spec.mimeType.substringBefore(';').ifBlank { null })
            .setCodecs(spec.codecs.ifBlank { null })
            .setWidth(if (spec.width > 0) spec.width else Format.NO_VALUE)
            .setHeight(if (spec.height > 0) spec.height else Format.NO_VALUE)
            .setFrameRate(if (spec.fps > 0) spec.fps.toFloat() else Format.NO_VALUE.toFloat())
            .setAverageBitrate(if (spec.bitrate > 0L) spec.bitrate.toInt() else Format.NO_VALUE)
            .build()

    fun release() {
        if (!released.compareAndSet(false, true)) return
        cancelDeferredContinueLoading()
        loadGeneration.incrementAndGet()
        session.cancelActive()
        loaderExecutor.shutdownNow()
        pipelines.forEach { it.release() }
    }

    private inner class SabrSampleStreamImpl(private val trackIndex: Int) : SampleStream {
        override fun isReady(): Boolean = pipelines[trackIndex].sampleQueue.isReady(loadingFinished)

        override fun maybeThrowError() {
            fatalError?.let { throw it }
            pipelines[trackIndex].maybeThrowExtractorError()
            pipelines[trackIndex].sampleQueue.maybeThrowError()
        }

        override fun readData(
            formatHolder: FormatHolder,
            buffer: DecoderInputBuffer,
            readFlags: Int,
        ): Int {
            val res = pipelines[trackIndex].sampleQueue.read(formatHolder, buffer, readFlags, loadingFinished)
            if (res == C.RESULT_BUFFER_READ && !buffer.isEndOfStream && buffer.timeUs >= 0L) {
                if (buffer.timeUs > lastReadSampleUs) {
                    lastReadSampleUs = buffer.timeUs
                }
            }
            return res
        }

        override fun skipData(positionUs: Long): Int {
            val q = pipelines[trackIndex].sampleQueue
            val skipCount = q.getSkipCount(positionUs, loadingFinished)
            q.skip(skipCount)
            return skipCount
        }
    }
}

internal fun startsWithWebmSegmentOrEbml(bytes: ByteArray): Boolean {
    if (bytes.size < 4) return false
    val isEbml =
        bytes[0] == 0x1A.toByte() &&
            bytes[1] == 0x45.toByte() &&
            bytes[2] == 0xDF.toByte() &&
            bytes[3] == 0xA3.toByte()
    val isSegment =
        bytes[0] == 0x18.toByte() &&
            bytes[1] == 0x53.toByte() &&
            bytes[2] == 0x80.toByte() &&
            bytes[3] == 0x67.toByte()
    return isEbml || isSegment
}

internal fun findWebmClusterOffset(bytes: ByteArray): Int {
    if (bytes.size < 8 || !startsWithWebmSegmentOrEbml(bytes)) return -1
    val limit = minOf(bytes.size - 4, 8_192)
    for (i in 4..limit) {
        if (bytes[i] == 0x1F.toByte() &&
            bytes[i + 1] == 0x43.toByte() &&
            bytes[i + 2] == 0xB6.toByte() &&
            bytes[i + 3] == 0x75.toByte()
        ) {
            return i
        }
    }
    return -1
}

/**
 * YouTube Live WebM SABR chunks frequently begin with a repeated EBML (`1A 45 DF A3`) +
 * Segment (`18 53 80 67`) + Tracks header ahead of each `Cluster` (`1F 43 B6 75`).
 * Stripping repeated headers down to the `Cluster` prevents Media3 `MatroskaExtractor`
 * from failing with `ParserException: Multiple Segment elements not supported`.
 */
internal fun stripWebmLiveChunkToCluster(bytes: ByteArray): ByteArray {
    val idx = findWebmClusterOffset(bytes)
    return if (idx > 0) bytes.copyOfRange(idx, bytes.size) else bytes
}

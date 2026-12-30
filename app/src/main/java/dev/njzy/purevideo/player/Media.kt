package dev.njzy.purevideo.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.*
import androidx.media3.common.util.*
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.*
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.*
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.*
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.ts.*
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.plugin.PluginManager
import dev.njzy.purevideo.core.plugin.PluginSourceClient
import dev.njzy.purevideo.core.plugin.PluginStreamTransport
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.player.sabr.OkHttpSabrHttpClient
import dev.njzy.purevideo.player.sabr.SabrMediaSource
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Request

class SpeedTransferListener(private val meter: TransferSpeedMeter) : TransferListener {
    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}

    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}

    override fun onBytesTransferred(
        source: DataSource,
        dataSpec: DataSpec,
        isNetwork: Boolean,
        bytesTransferred: Int,
    ) {
        if (isNetwork && bytesTransferred > 0) {
            meter.onBytes(bytesTransferred)
        }
    }

    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
}

/**
 * Refreshes a PlaybackTarget when auto-retrying after mid-stream failure or expired 302/signed link:
 * - Emby: re-fetches fresh play URL & PlaySessionId via Emby(source).play(item), preserving selected ISO title
 * - Bilibili: re-fetches fresh signed DASH/MP4 stream URL via Bili.play(item)
 * - WebDAV / direct HTTP(S) / local: creates a fresh PlaybackTarget session so AuthReader/OkHttp reconnect cleanly
 */
fun refreshPlaybackTarget(
    current: PlaybackTarget,
    embyFetcher: (SourceInstance, Entry) -> PlaybackTarget = { src, item -> Emby(src).play(item) },
    biliFetcher: (SourceInstance, Entry) -> PlaybackTarget = { src, item ->
        Bili(src).play(item, current.selectedVideoQn, current.selectedAudioId)
    },
    pluginFetcher: ((SourceInstance, Entry, String) -> PlaybackTarget)? = null,
): PlaybackTarget =
    when (current.source.kind) {
        Kind.EMBY,
        Kind.JELLYFIN -> {
            val fresh = embyFetcher(current.source, current.item)
            PlaybackTarget(
                source = fresh.source,
                item = fresh.item.copy(iso = fresh.item.iso || current.item.iso),
                url = fresh.url,
                headers = fresh.headers,
                audio = fresh.audio,
                titles = current.titles,
                title = current.title,
                session = fresh.session,
                externalSubs = fresh.externalSubs,
                episodeQueue = current.episodeQueue.ifEmpty { fresh.episodeQueue },
                seriesSeasons = current.seriesSeasons.ifEmpty { fresh.seriesSeasons },
                selectedSeasonId = current.selectedSeasonId.ifBlank { fresh.selectedSeasonId },
                skipSegments = fresh.skipSegments.ifEmpty { current.skipSegments },
                externalIds = fresh.externalIds ?: current.externalIds,
                seekPreview = fresh.seekPreview ?: current.seekPreview,
            )
        }
        Kind.BILI -> biliFetcher(current.source, current.item)
        Kind.PLUGIN -> {
            val qid = current.pluginPlayback?.selectedQualityId
                ?: current.selectedVideoQn.takeIf { it > 0 }?.toString().orEmpty()
            pluginFetcher?.invoke(current.source, current.item, qid) ?: current
        }
        else ->
            PlaybackTarget(
                source = current.source,
                item = current.item,
                url = current.url,
                headers = current.headers,
                audio = current.audio,
                titles = current.titles,
                title = current.title,
                session = current.session,
                videoOptions = current.videoOptions,
                audioOptions = current.audioOptions,
                selectedVideoQn = current.selectedVideoQn,
                selectedAudioId = current.selectedAudioId,
                externalSubs = current.externalSubs,
                episodeQueue = current.episodeQueue,
                seriesSeasons = current.seriesSeasons,
                selectedSeasonId = current.selectedSeasonId,
                videoUrls = current.videoUrls,
                audioUrls = current.audioUrls,
                videoSegments = current.videoSegments,
                chunkedRange = current.chunkedRange,
                isPreview = current.isPreview,
                previewNotice = current.previewNotice,
                isLive = current.isLive,
                liveRoomId = current.liveRoomId,
                skipSegments = current.skipSegments,
                externalIds = current.externalIds,
                seekPreview = current.seekPreview,
                pluginPlayback = current.pluginPlayback,
            )
    }

private class GraphicReader(val language: String?) : ElementaryStreamReader {
    lateinit var output: TrackOutput
    private val data = ByteArrayOutputStream()
    private var pts = 0L

    override fun createTracks(out: ExtractorOutput, ids: TsPayloadReader.TrackIdGenerator) {
        ids.generateNewId()
        output = out.track(ids.trackId, C.TRACK_TYPE_TEXT)
        output.format(
            Format.Builder()
                .setId(ids.formatId)
                .setLanguage(language)
                .setSampleMimeType(MimeTypes.APPLICATION_PGS)
                .build()
        )
    }

    override fun seek() {
        data.reset()
    }

    override fun packetStarted(time: Long, flags: Int) {
        if (data.size() == 0) pts = time
    }

    override fun consume(b: ParsableByteArray) {
        val count = b.bytesLeft()
        if (data.size() + count > 8 * 1024 * 1024) data.reset()
        data.write(b.data, b.position, count)
        b.skipBytes(count)
    }

    override fun packetFinished(last: Boolean) {
        val a = data.toByteArray()
        var i = 0
        while (i + 3 <= a.size) {
            val kind = a[i].toInt() and 255
            i += 3 + ((a[i + 1].toInt() and 255) * 256 + (a[i + 2].toInt() and 255))
            if (kind == 128 && i <= a.size) {
                output.sampleData(ParsableByteArray(a), i)
                output.sampleMetadata(pts, C.BUFFER_FLAG_KEY_FRAME, i, 0, null)
                data.reset()
                data.write(a, i, a.size - i)
                break
            }
        }
    }
}

private class BluRayReaders : TsPayloadReader.Factory {
    val base =
        DefaultTsPayloadReaderFactory(
            DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
        )

    override fun createInitialPayloadReaders() = base.createInitialPayloadReaders()

    override fun createPayloadReader(type: Int, info: TsPayloadReader.EsInfo): TsPayloadReader? =
        when (type) {
            0x90 -> PesReader(GraphicReader(info.language))
            0x85,
            0x86 -> base.createPayloadReader(TsExtractor.TS_STREAM_TYPE_DTS_HD, info)
            0x83 -> PesReader(TrueHd(info.language))
            0x84 -> PesReader(Ac3Reader(info.language.orEmpty()))
            else -> base.createPayloadReader(type, info)
        }
}

data class SubtitleHttpClientConfig(
    val allowedOriginUrls: List<HttpUrl>,
    val headers: Map<String, String>,
)

/**
 * Pure JVM subtitle HTTP client config isolating Emby / Jellyfin / WebDAV external subtitle
 * credentials from the primary video stream's `effectiveHeaders` (so a cross-origin CDN's
 * `Authorization`/`Cookie`/`RequiredHttpHeaders` never leak into Emby subtitle requests or
 * cause Emby 401), while keeping Bilibili `Referer`/`Origin`/`User-Agent` headers untouched.
 */
fun resolveSubtitleClientConfig(
    source: SourceInstance,
    effectiveHeaders: Map<String, String>,
    parsedAllowedUrls: List<HttpUrl>,
    appVersion: String = pureVideoAppVersion,
): SubtitleHttpClientConfig {
    if (source.isMediaServer || source.kind == Kind.DAV) {
        val rootHttp =
            source.root.takeIf { it.isNotBlank() }?.let { runCatching { safe(it) }.getOrNull() }
        return SubtitleHttpClientConfig(
            allowedOriginUrls = listOfNotNull(rootHttp),
            headers = source.headersForUrl(rootHttp, appVersion = appVersion),
        )
    }
    return SubtitleHttpClientConfig(
        allowedOriginUrls = parsedAllowedUrls,
        headers = effectiveHeaders,
    )
}

/**
 * Pure JVM retry-delay resolver for streams wrapped by [ResilientChunkedStreamEngine]:
 * Since the engine already exhausts all candidate CDN mirrors internally before throwing,
 * outer Media3 retries are capped to [maxOuterRetries] fast retry ([retryDelayMs]) for transient
 * IO errors and 0 retries (`C.TIME_UNSET`) for HTTP 403/404/410/416 (expired signed URLs) so
 * Cinema can refresh `playurl` immediately instead of hanging 4x through dead mirrors.
 */
fun resolveResilientStreamRetryDelayMs(
    exception: Throwable,
    errorCount: Int,
    maxOuterRetries: Int = 1,
    retryDelayMs: Long = 500L,
): Long {
    if (errorCount > maxOuterRetries) return C.TIME_UNSET
    var cur: Throwable? = exception
    repeat(6) {
        when (val err = cur ?: return@repeat) {
            is HttpDataSource.InvalidResponseCodeException -> {
                if (err.responseCode in setOf(403, 404, 410, 416)) return C.TIME_UNSET
            }
            is ChunkHttpStatusException -> {
                if (err.responseCode in setOf(403, 404, 410, 416)) return C.TIME_UNSET
            }
            is ParserException -> return C.TIME_UNSET
        }
        cur = cur?.cause
    }
    return retryDelayMs
}

class ResilientStreamLoadErrorPolicy(
    private val maxOuterRetries: Int = 1,
    private val retryDelayMs: Long = 500L,
) : DefaultLoadErrorHandlingPolicy(maxOuterRetries) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        resolveResilientStreamRetryDelayMs(
            exception = loadErrorInfo.exception,
            errorCount = loadErrorInfo.errorCount,
            maxOuterRetries = maxOuterRetries,
            retryDelayMs = retryDelayMs,
        )

    override fun getMinimumLoadableRetryCount(dataType: Int): Int = maxOuterRetries
}

fun media(
    ctx: Context,
    t: PlaybackTarget,
    transferListener: TransferListener? = null,
    onDiscOpened: ((Disc?) -> Unit)? = null,
    assSession: AssSubtitleSession? = null,
    cdnHostHealth: CdnHostHealthRegistry? = null,
): MediaSource {
    if (t.title != null) {
        val extractors = ExtractorsFactory {
            arrayOf(
                TsExtractor(
                    TsExtractor.MODE_SINGLE_PMT,
                    0,
                    DefaultSubtitleParserFactory(),
                    TimestampAdjuster(0),
                    BluRayReaders(),
                    1128000,
                )
            )
        }
        return ProgressiveMediaSource.Factory(
                DataSource.Factory { DiscStream(ctx, t, onDiscOpened) },
                extractors,
            )
            .createMediaSource(MediaItem.fromUri("disc:///title.ts"))
    }
    val isLocalFile =
        t.url.startsWith("file:", ignoreCase = true) ||
            t.url.startsWith("/") ||
            t.url.startsWith("content:", ignoreCase = true)
    val sourceRootHttp =
        t.source.root.takeIf { it.isNotBlank() }?.let { runCatching { safe(it) }.getOrNull() }
    val primaryHttp = runCatching { safe(t.url) }.getOrNull()
    val allTargetUrls =
        buildList {
            if (t.url.isNotBlank()) add(t.url)
            if (t.audio.isNotBlank()) add(t.audio)
            addAll(t.videoUrls)
            addAll(t.audioUrls)
            t.videoSegments.forEach { addAll(it) }
            t.externalSubs.forEach { ext ->
                val parsed = runCatching { safe(ext.url) }.getOrNull()
                val sameOrigin =
                    parsed != null &&
                        ((sourceRootHttp != null && parsed.same(sourceRootHttp)) ||
                            (primaryHttp != null && parsed.same(primaryHttp)))
                if (sameOrigin) add(ext.url)
            }
        }
    val parsedAllowedUrls =
        allTargetUrls.mapNotNull { u -> runCatching { safe(u) }.getOrNull() }
    val effectiveHeaders =
        when {
            isLocalFile -> emptyMap()
            t.source.isMediaServer || t.source.kind == Kind.DAV -> {
                val base =
                    t.source.headersForUrl(primaryHttp)
                base + t.headers
            }
            else -> t.headers
        }
    val hasMultiCandidates =
        t.videoUrls.size > 1 ||
            t.audioUrls.size > 1 ||
            t.videoSegments.any { it.size > 1 }
    val scoped =
        if (isLocalFile) {
            client
        } else {
            buildPlaybackScopedHttpClient(
                base = client,
                source = t.source,
                allowedOriginUrls = parsedAllowedUrls,
                hasInitialAuthHeaders = effectiveHeaders.isNotEmpty(),
                hasMultiCandidates = hasMultiCandidates,
                isLive = t.isLive,
            )
        }
    val http =
        OkHttpDataSource.Factory(scoped)
            .setDefaultRequestProperties(effectiveHeaders)
            .apply { if (transferListener != null) setTransferListener(transferListener) }

    // Pure-Kotlin Jetpack Media3 UMP/SABR transport for plugin sources returning UMP_SABR
    val pluginPlayback = t.pluginPlayback
    if (
        pluginPlayback != null &&
            pluginPlayback.transport == PluginStreamTransport.UMP_SABR &&
            pluginPlayback.sabr != null &&
            pluginPlayback.sabr.serverAbrStreamingUrl.isNotBlank() &&
            !isLocalFile
    ) {
        val sabrSource: MediaSource =
            SabrMediaSource(
                mediaItem = MediaItem.fromUri(pluginPlayback.sabr.serverAbrStreamingUrl),
                sabrSpec = pluginPlayback.sabr,
                headers = effectiveHeaders,
                httpClient = OkHttpSabrHttpClient(scoped),
                onReloadRequested = { _ ->
                    runCatching {
                        if (t.source.isPlugin) {
                            val mgr = PluginManager.get(ctx)
                            val qid = pluginPlayback.selectedQualityId
                            PluginSourceClient(t.source, mgr).play(t.item, qid).pluginPlayback?.sabr
                        } else null
                    }.getOrNull()
                },
                onRefreshPoToken = { force ->
                    runCatching {
                        if (t.source.isPlugin) {
                            PluginSourceClient(t.source, PluginManager.get(ctx)).refreshPoToken(t.item.id, force)
                        } else null
                    }.getOrNull()
                },
            )
        if (t.externalSubs.isEmpty()) {
            return sabrSource
        }
        val subDs =
            DataSource.Factory {
                val subUpstream = http.createDataSource()
                SubtitleTranscodingDataSource(upstream = subUpstream, subtitleUpstream = subUpstream)
            }
        val subFactory = SingleSampleMediaSource.Factory(subDs)
        val subSources =
            t.externalSubs.map { ext ->
                val mime = ext.mimeType.ifBlank { guessSubtitleMimeType(ext.url, ext.codec) }
                val cfg =
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(ext.url))
                        .setId("ext:${ext.url}")
                        .setLabel(ext.label)
                        .setLanguage(ext.language.ifBlank { null })
                        .setMimeType(mime)
                        .setSelectionFlags(
                            (if (ext.isDefault) C.SELECTION_FLAG_DEFAULT else 0) or
                                (if (ext.isForced) C.SELECTION_FLAG_FORCED else 0)
                        )
                        .build()
                subFactory.createMediaSource(cfg, C.TIME_UNSET)
            }
        return MergingMediaSource(false, false, *(listOf(sabrSource) + subSources).toTypedArray())
    }

    // Live or plugin HLS stream path (e.g. Bilibili Live or Plugin HLS): uses HlsMediaSource directly
    // with full Referer / Origin / UA / Cookie headers and zero Range chunk wrapping.
    if ((t.isLive || pluginPlayback?.transport == PluginStreamTransport.HLS) && !isLocalFile) {
        val cleanPath = t.url.substringBefore('?').lowercase()
        return if (".m3u8" in cleanPath || ".flv" !in cleanPath) {
            HlsMediaSource.Factory(http)
                .setAllowChunklessPreparation(true)
                .createMediaSource(MediaItem.fromUri(t.url))
        } else {
            val baseExt = DefaultExtractorsFactory().experimentalSetTextTrackTranscodingEnabled(false)
            DefaultMediaSourceFactory(http, baseExt)
                .experimentalParseSubtitlesDuringExtraction(false)
                .createMediaSource(MediaItem.fromUri(t.url))
        }
    }

    // Protocol-agnostic per-track candidate routing so video, audio, and multi-segment tracks
    // maintain isolated backup_url failover queues, adaptive chunk/prefetch policies, and node health.
    val useResilientChunked =
        !isLocalFile &&
            !t.isLive &&
            t.source.kind != Kind.SMB &&
            (t.chunkedRange ||
                t.videoUrls.size > 1 ||
                t.audioUrls.size > 1 ||
                t.videoSegments.size > 1 ||
                t.source.kind == Kind.BILI)
    val videoBitrateBps =
        t.activeVideoOption?.bandwidth?.takeIf { it > 0L }
            ?: t.item.versionSpec?.bitrateBps?.takeIf { it > 0L }
            ?: 0L
    val audioBitrateBps = t.activeAudioOption?.bandwidth?.takeIf { it > 0L } ?: 0L
    val boundedChunkVideo = if (t.chunkedRange) 4L * 1024L * 1024L else C.LENGTH_UNSET.toLong()
    val boundedChunkAudio = if (t.chunkedRange) 1L * 1024L * 1024L else C.LENGTH_UNSET.toLong()
    val videoPolicy =
        resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = videoBitrateBps)
            .copy(chunkSizeBytes = boundedChunkVideo)
    val audioPolicy =
        resolveChunkStreamTrackPolicy(isAudioTrack = true, targetBitrateBps = audioBitrateBps)
            .copy(chunkSizeBytes = boundedChunkAudio)
    val trackStates: Map<String, ChunkTrackState> =
        if (useResilientChunked) {
            buildMap {
                if (t.url.isNotBlank()) {
                    val vUrls = t.videoUrls.ifEmpty { listOf(t.url) }
                    put(
                        t.url,
                        ChunkTrackState(
                            urls = vUrls,
                            policy = videoPolicy,
                            healthTracker = ChunkNodeHealthTracker(vUrls.size.coerceAtLeast(1), vUrls, cdnHostHealth),
                        ),
                    )
                }
                if (t.audio.isNotBlank()) {
                    val aUrls = t.audioUrls.ifEmpty { listOf(t.audio) }
                    put(
                        t.audio,
                        ChunkTrackState(
                            urls = aUrls,
                            policy = audioPolicy,
                            healthTracker = ChunkNodeHealthTracker(aUrls.size.coerceAtLeast(1), aUrls, cdnHostHealth),
                        ),
                    )
                }
                t.videoSegments.forEach { segUrls ->
                    val primary = segUrls.firstOrNull().orEmpty()
                    if (primary.isNotBlank()) {
                        put(
                            primary,
                            ChunkTrackState(
                                urls = segUrls,
                                policy = videoPolicy,
                                healthTracker = ChunkNodeHealthTracker(segUrls.size.coerceAtLeast(1), segUrls, cdnHostHealth),
                            ),
                        )
                    }
                }
            }
        } else emptyMap()

    val rawFactory: DataSource.Factory =
        when {
            isLocalFile -> DefaultDataSource.Factory(ctx, http)
            useResilientChunked ->
                DataSource.Factory {
                    val callFactory = CancellableCallFactory(scoped)
                    val upstreamDs =
                        OkHttpDataSource.Factory(callFactory)
                            .setDefaultRequestProperties(effectiveHeaders)
                            .apply { if (transferListener != null) setTransferListener(transferListener) }
                            .createDataSource()
                    ResilientChunkedDataSource(
                        upstream = upstreamDs,
                        trackStateResolver = { uri ->
                            val key = uri.toString()
                            trackStates[key]
                                ?: ChunkTrackState(
                                    urls = listOf(key),
                                    policy = videoPolicy,
                                )
                        },
                        upstreamAbort = { callFactory.cancelActive() },
                    )
                }
            t.source.kind == Kind.SMB ->
                DataSource.Factory {
                    SmbDataSource(t.source).apply {
                        if (transferListener != null) addTransferListener(transferListener)
                    }
                }
            else -> DefaultDataSource.Factory(ctx, http)
        }
    val subtitleClientCfg =
        resolveSubtitleClientConfig(
            source = t.source,
            effectiveHeaders = effectiveHeaders,
            parsedAllowedUrls = parsedAllowedUrls,
        )
    val subtitleScoped =
        if (isLocalFile) {
            client
        } else {
            buildSubtitleScopedHttpClient(
                base = client,
                source = t.source,
                allowedOriginUrls = subtitleClientCfg.allowedOriginUrls,
                hasInitialAuthHeaders = subtitleClientCfg.headers.isNotEmpty(),
            )
        }
    val subtitleHttp =
        OkHttpDataSource.Factory(subtitleScoped)
            .setDefaultRequestProperties(subtitleClientCfg.headers)
    val subRawFactory: DataSource.Factory =
        when {
            t.source.kind == Kind.SMB -> DataSource.Factory { SmbDataSource(t.source) }
            else -> DefaultDataSource.Factory(ctx, subtitleHttp)
        }
    val mainMediaUris =
        buildSet {
            if (t.url.isNotBlank()) add(t.url)
            if (t.audio.isNotBlank()) add(t.audio)
            addAll(t.videoUrls)
            addAll(t.audioUrls)
            t.videoSegments.forEach { addAll(it) }
        }
    val textSubtitleUris =
        buildSet {
            t.externalSubs.forEach { ext ->
                if (SubtitleCharset.isTextSubtitleUrl(ext.url, ext.mimeType, ext.codec)) {
                    add(ext.url)
                }
            }
            if (t.source.caps.files) {
                t.item.subs.forEach { u ->
                    if (SubtitleCharset.isTextSubtitleUrl(u)) {
                        add(u)
                    }
                }
            }
            removeAll(mainMediaUris)
        }
    val binarySubtitleUris =
        buildSet {
            t.externalSubs.forEach { ext ->
                if (SubtitleCharset.isBinarySubtitleUrl(ext.url, ext.mimeType, ext.codec)) {
                    add(ext.url)
                }
            }
            if (t.source.caps.files) {
                t.item.subs.forEach { u ->
                    if (SubtitleCharset.isBinarySubtitleUrl(u)) {
                        add(u)
                    }
                }
            }
            removeAll(mainMediaUris)
        }
    val sourceIdForSubCache = t.source.id
    val ds =
        DataSource.Factory {
            val mainDs = rawFactory.createDataSource()
            val subDs = subRawFactory.createDataSource()
            val routingMainDs =
                if (binarySubtitleUris.isEmpty()) {
                    mainDs
                } else {
                    object : DataSource {
                        private var active: DataSource = mainDs

                        override fun addTransferListener(transferListener: TransferListener) {
                            mainDs.addTransferListener(transferListener)
                            subDs.addTransferListener(transferListener)
                        }

                        override fun open(dataSpec: DataSpec): Long {
                            active = if (dataSpec.uri.toString() in binarySubtitleUris) subDs else mainDs
                            return active.open(dataSpec)
                        }

                        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                            active.read(buffer, offset, length)

                        override fun getUri(): Uri? = active.uri

                        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders

                        override fun close() {
                            active.close()
                        }
                    }
                }
            SubtitleTranscodingDataSource(
                upstream = routingMainDs,
                subtitleUpstream = subDs,
                textSubtitleUris = textSubtitleUris,
                excludedMediaUris = mainMediaUris,
                cachedSubtitleLookup = { uri ->
                    ExternalSubtitleFetchCache.get(sourceIdForSubCache, uri)
                },
                onTextSubtitleLoaded = { uri, utf8 ->
                    ExternalSubtitleFetchCache.put(sourceIdForSubCache, uri, utf8)
                    val lower = uri.substringBefore('?').lowercase()
                    if (lower.endsWith(".ass") || lower.endsWith(".ssa")) {
                        assSession?.registerExternalScript(uri, utf8)
                    }
                },
            )
        }
    val builder = MediaItem.Builder().setUri(t.url)

    val subtitleConfigs = buildList {
        // 1. Server-advertised external subtitles (Emby / Jellyfin)
        t.externalSubs.forEach { ext ->
            val mime =
                ext.mimeType.ifBlank { guessSubtitleMimeType(ext.url, ext.codec) }
            add(
                MediaItem.SubtitleConfiguration.Builder(Uri.parse(ext.url))
                    .setId("ext:${ext.url}")
                    .setLabel(ext.label)
                    .setLanguage(ext.language.ifBlank { null })
                    .setMimeType(mime)
                    .setSelectionFlags(
                        (if (ext.isDefault) C.SELECTION_FLAG_DEFAULT else 0) or
                            (if (ext.isForced) C.SELECTION_FLAG_FORCED else 0)
                    )
                    .build()
            )
        }
        // 2. Sidecar files alongside WebDAV / SAF local / SMB videos (.srt/.vtt/.ass/.ssa)
        if (t.source.caps.files && t.item.subs.isNotEmpty()) {
            val primaryIdx = selectPrimarySidecarIndex(t.item.subs)
            t.item.subs.forEachIndexed { idx, u ->
                val name = Uri.parse(u).lastPathSegment.orEmpty().substringAfterLast('/')
                val lower = name.lowercase()
                val flags =
                    (if (idx == primaryIdx) C.SELECTION_FLAG_DEFAULT else 0) or
                        (if (".forced." in lower || "_forced." in lower) C.SELECTION_FLAG_FORCED else 0)
                add(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(u))
                        .setId("ext:$u")
                        .setLabel(name.ifBlank { "外挂字幕" })
                        .setLanguage(inferSubtitleLanguage(name))
                        .setMimeType(guessSubtitleMimeType(name, ""))
                        .setSelectionFlags(flags)
                        .build()
                )
            }
        }
    }
    if (subtitleConfigs.isNotEmpty()) {
        builder.setSubtitleConfigurations(subtitleConfigs)
    }

    val baseExtractors: ExtractorsFactory =
        DefaultExtractorsFactory().experimentalSetTextTrackTranscodingEnabled(false)
    val extractorsFactory: ExtractorsFactory =
        if (assSession != null) AssCapturingExtractorsFactory(baseExtractors, assSession)
        else baseExtractors
    val factory =
        DefaultMediaSourceFactory(ds, extractorsFactory)
            .experimentalParseSubtitlesDuringExtraction(false)
            .apply {
                if (useResilientChunked) {
                    setLoadErrorHandlingPolicy(ResilientStreamLoadErrorPolicy())
                }
            }
    val main: MediaSource =
        if (t.videoSegments.size > 1) {
            val concatBuilder = ConcatenatingMediaSource2.Builder()
            t.videoSegments.forEach { segUrls ->
                val segUri = segUrls.firstOrNull().orEmpty()
                if (segUri.isNotBlank()) {
                    concatBuilder.add(
                        factory.createMediaSource(MediaItem.fromUri(segUri)),
                        60_000L,
                    )
                }
            }
            concatBuilder.build()
        } else {
            factory.createMediaSource(builder.build())
        }
    return if (t.audio.isBlank()) main
    else MergingMediaSource(true, true, main, factory.createMediaSource(MediaItem.fromUri(t.audio)))
}

fun guessSubtitleMimeType(pathOrUrl: String, codecHint: String = ""): String {
    val clean = pathOrUrl.substringBefore('?').lowercase()
    val codec = codecHint.trim().lowercase()
    return when {
        clean.endsWith(".ass") || clean.endsWith(".ssa") || codec in setOf("ass", "ssa") ->
            MimeTypes.TEXT_SSA
        clean.endsWith(".vtt") || codec in setOf("vtt", "webvtt") -> MimeTypes.TEXT_VTT
        clean.endsWith(".ttml") || clean.endsWith(".dfxp") || codec in setOf("ttml", "dfxp") ->
            MimeTypes.APPLICATION_TTML
        clean.endsWith(".sup") || codec in setOf("hdmv_pgs_subtitle", "pgssub", "pgs", "sup") ->
            MimeTypes.APPLICATION_PGS
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

fun inferSubtitleLanguage(fileName: String): String? {
    val lower = fileName.substringBeforeLast('.').lowercase()
    val tokens = lower.split('.', '_', '-', ' ', '[', ']', '(', ')').filter { it.isNotEmpty() }
    return when {
        tokens.any { it in setOf("zh", "zho", "chi", "chs", "cht", "sc", "tc", "cn", "zh-cn", "zh-tw", "zh-hans", "zh-hant") } ||
            listOf("简", "繁", "中", "双语").any { it in fileName } -> "zh"
        tokens.any { it in setOf("en", "eng", "english") } -> "en"
        tokens.any { it in setOf("ja", "jp", "jpn", "japanese") } -> "ja"
        tokens.any { it in setOf("ko", "kr", "kor", "korean") } -> "ko"
        else -> null
    }
}

/**
 * Picks the best sidecar subtitle to mark `SELECTION_FLAG_DEFAULT` for SMB / WebDAV / SAF playback:
 * prioritizes `.default.`, then Chinese `.ass/.ssa`, then any `.ass/.ssa`, then Chinese `.srt/.vtt`,
 * falling back to index 0 so sidecar files next to videos activate automatically on Frame 0.
 */
fun selectPrimarySidecarIndex(subUrls: List<String>): Int {
    if (subUrls.isEmpty()) return -1
    var bestIdx = 0
    var bestScore = Int.MIN_VALUE
    subUrls.forEachIndexed { idx, raw ->
        val decoded =
            runCatching { java.net.URLDecoder.decode(raw.substringBefore('?'), "UTF-8") }
                .getOrDefault(raw)
        val leaf = decoded.substringAfterLast('/')
        val lower = leaf.lowercase()
        var score = 0
        if (".default." in lower || "_default." in lower) score += 100
        if (lower.endsWith(".ass") || lower.endsWith(".ssa")) score += 30
        if (inferSubtitleLanguage(leaf) == "zh") score += 20
        if (".forced." in lower || "_forced." in lower) score -= 10
        if (score > bestScore) {
            bestScore = score
            bestIdx = idx
        }
    }
    return bestIdx
}

private class CancellableCallFactory(
    private val delegate: Call.Factory,
) : Call.Factory {
    @Volatile private var activeCall: Call? = null

    override fun newCall(request: Request): Call {
        val call = delegate.newCall(request)
        activeCall = call
        return call
    }

    fun cancelActive() {
        runCatching { activeCall?.cancel() }
    }
}

/**
 * Protocol-agnostic Media3 DataSource supporting continuous multi-CDN hot failover, HTTP 200
 * total-size fallback, immediate seek/close call cancellation, and slow-node circuit breaking.
 */
class ResilientChunkedDataSource(
    private val upstream: HttpDataSource,
    private val candidateResolver: (Uri) -> Pair<List<String>, AtomicInteger> = { uri ->
        listOf(uri.toString()) to AtomicInteger(0)
    },
    private val chunkSizeBytes: Long = C.LENGTH_UNSET.toLong(),
    private val trackStateResolver: ((Uri) -> ChunkTrackState)? = null,
    private val upstreamAbort: (() -> Unit)? = null,
) : DataSource {
    private var baseSpec: DataSpec? = null
    private var currentUri: Uri? = null
    private var engine: ResilientChunkedStreamEngine? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        close()
        baseSpec = dataSpec
        currentUri = dataSpec.uri
        val state =
            trackStateResolver?.invoke(dataSpec.uri)
                ?: candidateResolver(dataSpec.uri).let { (candidates, activeIdxHolder) ->
                    ChunkTrackState(
                        urls = candidates,
                        activeIndexHolder = activeIdxHolder,
                        policy =
                            resolveChunkStreamTrackPolicy(
                                isAudioTrack = false,
                                targetBitrateBps = 0L,
                            ).copy(chunkSizeBytes = chunkSizeBytes),
                    )
                }

        val adapter =
            object : ChunkStreamUpstream {
                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    val spec = baseSpec ?: dataSpec
                    val chunkSpec =
                        spec.buildUpon()
                            .setUri(Uri.parse(url))
                            .setPosition(position)
                            .setLength(length)
                            .build()
                    val resolved = upstream.open(chunkSpec)
                    return ChunkOpenResult(resolved, upstream.responseHeaders)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    upstream.read(buffer, offset, length)

                override fun close() {
                    upstream.close()
                }

                override fun abort() {
                    upstreamAbort?.invoke()
                }
            }

        val eng =
            ResilientChunkedStreamEngine(
                upstream = adapter,
                candidateUrls = state.urls,
                chunkSizeBytes = state.policy.chunkSizeBytes,
                activeIndexHolder = state.activeIndexHolder,
                trackPolicy = state.policy,
                nodeHealthTracker = state.healthTracker,
            )
        engine = eng
        return eng.open(dataSpec.uri.toString(), dataSpec.position, dataSpec.length)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        engine?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? =
        engine?.currentActiveUrl?.takeIf { it.isNotBlank() }?.let { Uri.parse(it) }
            ?: upstream.uri
            ?: currentUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        engine?.responseHeaders ?: upstream.responseHeaders

    override fun close() {
        engine?.close()
        engine = null
        baseSpec = null
        currentUri = null
    }
}

typealias BiliChunkedDataSource = ResilientChunkedDataSource

class Track(val group: Tracks.Group, val idx: Int) {
    val format = group.getTrackFormat(idx)
    val label =
        listOfNotNull(
                format.label,
                format.language,
                format.sampleMimeType?.substringAfter('/'),
                if (format.channelCount > 0) "${format.channelCount} ch" else null,
            )
            .joinToString(" · ")
    val id = "${format.id}:$idx:$label"

    fun choose(exo: ExoPlayer) {
        exo.trackSelectionParameters =
            exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(group.type, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, idx))
                .build()
    }
}

fun tracks(current: Tracks) =
    current.groups
        .filter { it.type == C.TRACK_TYPE_AUDIO || it.type == C.TRACK_TYPE_TEXT }
        .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { Track(g, it) } }

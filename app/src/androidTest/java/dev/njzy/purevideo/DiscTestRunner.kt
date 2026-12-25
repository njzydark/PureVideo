package dev.njzy.purevideo

import android.app.*
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.os.*
import android.view.Surface
import androidx.media3.common.*
import androidx.media3.datasource.DataSpec
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.decoder.ffmpeg.FfmpegPcmBridge
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import dev.njzy.puremvc.MvcDiscEngine
import dev.njzy.puremvc.MvcStepResult
import dev.njzy.puremvc.MvcStreamLayout
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.player.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.abs

class DiscTestRunner : Instrumentation() {
    private var launchArgs: Bundle? = null

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        launchArgs = arguments
        start()
    }

    private fun startRangeServer(data: ByteArray, reqCount: AtomicInteger? = null): ServerSocket {
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { sock ->
                    reqCount?.incrementAndGet()
                    val reader = sock.getInputStream().bufferedReader()
                    var first = 0
                    var last = data.size - 1
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Range:", true)) {
                            first = line.substringAfter('=').substringBefore('-').trim().toInt()
                            val endStr = line.substringAfter('-').trim()
                            if (endStr.isNotEmpty()) last = minOf(last, endStr.toInt())
                        }
                    }
                    val len = (last - first + 1).coerceAtLeast(0)
                    val head =
                        "HTTP/1.1 206 Partial Content\r\nConnection: close\r\nContent-Type: application/octet-stream\r\nContent-Length: $len\r\nContent-Range: bytes $first-$last/${data.size}\r\n\r\n"
                    sock.getOutputStream().apply {
                        write(head.toByteArray())
                        if (len > 0) write(data, first, len)
                        flush()
                    }
                }
            }
        }
        return server
    }

    private data class SbsMetrics(
        val width: Int,
        val height: Int,
        val leftHash: Long,
        val rightHash: Long,
        val lrMad: Double,
    )

    private fun analyzeSbsImage(reader: ImageReader): SbsMetrics {
        val img = checkNotNull(reader.acquireLatestImage()) { "No GPU SBS image rendered" }
        try {
            val w = img.width
            val h = img.height
            val halfW = w / 2
            val plane = img.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride

            var hL = -3750763034362895579L // FNV-1a 64 offset basis
            var hR = -3750763034362895579L
            var madSum = 0L
            var count = 0L

            for (y in 0 until h step 2) {
                val rowOff = y * rowStride
                for (x in 0 until halfW step 2) {
                    val offL = rowOff + x * pixelStride
                    val offR = rowOff + (x + halfW) * pixelStride
                    val rL = buf.get(offL).toInt() and 0xFF
                    val gL = buf.get(offL + 1).toInt() and 0xFF
                    val bL = buf.get(offL + 2).toInt() and 0xFF
                    val rR = buf.get(offR).toInt() and 0xFF
                    val gR = buf.get(offR + 1).toInt() and 0xFF
                    val bR = buf.get(offR + 2).toInt() and 0xFF

                    hL = (hL xor rL.toLong()) * 1099511628211L
                    hL = (hL xor gL.toLong()) * 1099511628211L
                    hL = (hL xor bL.toLong()) * 1099511628211L

                    hR = (hR xor rR.toLong()) * 1099511628211L
                    hR = (hR xor gR.toLong()) * 1099511628211L
                    hR = (hR xor bR.toLong()) * 1099511628211L

                    madSum += abs(rL - rR) + abs(gL - gR) + abs(bL - bR)
                    count += 3
                }
            }
            return SbsMetrics(w, h, hL, hR, madSum.toDouble() / count.coerceAtLeast(1L))
        } finally {
            img.close()
        }
    }

    override fun onStart() {
        if (launchArgs?.getString("mode") == "ai_stereo") {
            runAiStereoDeviceTest(this, launchArgs)
            return
        }
        val result = Bundle()
        var status = Activity.RESULT_CANCELED
        var stage = "read fixture"
        var server2d: ServerSocket? = null
        var server3d: ServerSocket? = null
        try {
            val iso2d = context.assets.open("disc.iso").use { it.readBytes() }
            server2d = startRangeServer(iso2d)

            stage = "libraries"
            check(FfmpegLibrary.isAvailable())
            val mvcApi = MvcDiscEngine.nativeDecoderApiVersion()
            check(mvcApi >= 0x20000)
            result.putString("mvcDecoderApi", "0x%x".format(mvcApi))

            for ((file, mime, ch) in
                listOf(
                    Triple("core.dts", MimeTypes.AUDIO_DTS, 6),
                    Triple("ma.dts", MimeTypes.AUDIO_DTS_HD, 8),
                    Triple("truehd.thd", MimeTypes.AUDIO_TRUEHD, 6),
                    Triple("eac3", MimeTypes.AUDIO_E_AC3, 6),
                )) {
                stage = file
                result.putString(
                    file,
                    androidx.media3.decoder.ffmpeg.PcmCheck.check(context, file, mime, ch),
                )
            }

            stage = "2D ISO scan"
            val link2d = "http://127.0.0.1:${server2d.localPort}/media"
            val t2d =
                resolveDisc(
                    targetContext,
                    PlaybackTarget(SourceInstance(Kind.LINK, "test"), Entry("id", "test"), link2d),
                )
            check(t2d.title?.id == "00002" && t2d.titles.size == 2 && t2d.title?.chapters?.size == 2)

            stage = "2D TS bytes"
            val ds = DiscStream(targetContext, t2d)
            val buf = ByteArray(188 * 200)
            fun readTs(offset: Long) {
                ds.open(DataSpec.Builder().setUri("disc:///title.ts").setPosition(offset).build())
                try {
                    val n = ds.read(buf, 0, buf.size)
                    check(n == buf.size)
                    check((0 until n step 188).all { buf[it] == 0x47.toByte() })
                } finally {
                    ds.close()
                }
            }
            readTs(0)
            val expected = buf.copyOfRange(188 * 101, 188 * 200)
            readTs(188 * 101L)
            check(expected.contentEquals(buf.copyOfRange(0, expected.size)))

            stage = "2D ExoPlayer"
            val done = CountDownLatch(1)
            val worker = Handler(Looper.getMainLooper())
            worker.post {
                val surfaceTexture = SurfaceTexture(false)
                val surface = Surface(surfaceTexture)
                val r = ScreenRenderers(targetContext, null)
                val exo = ExoPlayer.Builder(targetContext, r).build()
                fun complete() {
                    exo.release()
                    r.close()
                    surface.release()
                    surfaceTexture.release()
                    done.countDown()
                }
                exo.addAnalyticsListener(
                    object : AnalyticsListener {
                        override fun onAudioDecoderInitialized(
                            eventTime: AnalyticsListener.EventTime,
                            decoderName: String,
                            initializedTimestampMs: Long,
                            initializationDurationMs: Long,
                        ) {
                            result.putString("audio", decoderName)
                        }
                    }
                )
                exo.addListener(
                    object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            result.putString("rendered", "yes")
                            if (result.getString("sought") == null) {
                                result.putString("sought", "chapter 2")
                                worker.post { exo.seekTo(t2d.title!!.chapters[1].at) }
                            } else {
                                result.putString("afterSeek", "yes")
                                worker.postDelayed({ complete() }, 400)
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            result.putString(
                                "error",
                                error.errorCodeName + " " + error.cause?.javaClass?.simpleName,
                            )
                            worker.post { complete() }
                        }
                    }
                )
                exo.setVideoSurface(surface)
                exo.setMediaSource(media(targetContext, t2d))
                exo.prepare()
                exo.play()
            }
            check(done.await(18, TimeUnit.SECONDS))
            check(
                result.getString("afterSeek") == "yes" &&
                    result.getString("rendered") == "yes" &&
                    result.getString("audio")?.contains("ffmpeg", true) == true
            )

            // ---- PureVideo v1.0.0 End-to-End 3D Blu-ray MVC SSIF ISO via HTTP Range ----
            stage = "3D MVC ISO HTTP Range"
            val iso3d = context.assets.open("test_3d_ssif.iso").use { it.readBytes() }
            val mvcHttpReqs = AtomicInteger(0)
            server3d = startRangeServer(iso3d, mvcHttpReqs)
            val link3d = "http://127.0.0.1:${server3d.localPort}/test_3d_ssif.iso"
            val target3d =
                resolveDisc(
                    targetContext,
                    PlaybackTarget(
                        SourceInstance(Kind.LINK, "mvc-test"),
                        Entry("mvc3d", "Test 3D SSIF"),
                        link3d,
                    ),
                )
            val main3d = checkNotNull(target3d.title) { "No 3D title resolved" }
            check(main3d.stereo && main3d.ssif && main3d.mvcLayout == "SSIF") {
                "Expected 3D SSIF title, got stereo=${main3d.stereo} layout=${main3d.mvcLayout}"
            }
            check(main3d.chapters.size >= 2 && main3d.audioTracks.isNotEmpty() && main3d.pgsTracks.isNotEmpty())
            result.putString(
                "mvc3dResolved",
                "id=${main3d.id} layout=${main3d.mvcLayout} ch=${main3d.chapters.size} audio=${main3d.audioTracks.size} pgs=${main3d.pgsTracks.size}",
            )

            stage = "3D MVC GPU SBS + Audio + PGS + Seek + EyeSwap"
            val imgReader = ImageReader.newInstance(1280, 480, PixelFormat.RGBA_8888, 3)
            var pcmBytes = 0L
            var pcmChannels = 0
            var pcmRate = 0
            var pgsCueSets = 0
            var pgsBitmaps = 0
            val pgsPipeline =
                MvcPgsPipeline { cues ->
                    pgsCueSets++
                    if (cues.any { it.bitmap != null }) pgsBitmaps++
                }
            try {
                val src = openMvcBlockSource(targetContext, target3d)
                MvcDiscEngine(src, decoderThreads = 4).use { eng ->
                    eng.open()
                    eng.selectTitle(main3d.index)
                    check(eng.setSurface(imgReader.surface))
                    eng.setSwapEyes(false)

                    // Decode frame 0 with normal eye order
                    check(eng.stepFrame(syncToClock = false) == MvcStepResult.RENDERED)
                    val normalMetrics = analyzeSbsImage(imgReader)
                    check(normalMetrics.width == 1280 && normalMetrics.height == 480)
                    check(normalMetrics.leftHash != normalMetrics.rightHash)
                    check(normalMetrics.lrMad > 10.0)

                    // Seek back to 0 and render frame 0 with user eye swap enabled -> bit-exact L/R swap
                    check(eng.seekToMs(0L))
                    eng.setSwapEyes(true)
                    check(eng.stepFrame(syncToClock = false) == MvcStepResult.RENDERED)
                    val swappedMetrics = analyzeSbsImage(imgReader)
                    check(
                        swappedMetrics.leftHash == normalMetrics.rightHash &&
                            swappedMetrics.rightHash == normalMetrics.leftHash
                    ) {
                        "Eye swap mismatch: normal=(${normalMetrics.leftHash},${normalMetrics.rightHash}) swapped=(${swappedMetrics.leftHash},${swappedMetrics.rightHash})"
                    }

                    // Restore normal eyes, seek to chapter 1 (1500ms), decode remaining frames + audio + PGS + clock sync
                    eng.setSwapEyes(false)
                    check(eng.seekToChapter(1))
                    val ac3Mime =
                        checkNotNull(
                            FfmpegPcmBridge.mimeForBluRayCodingType(main3d.audioTracks.first().codingType)
                        )
                    FfmpegPcmBridge(ac3Mime, 6, 48000).use { pcmBridge ->
                        var ch1Frames = 0
                        var firstCh1Pts = -1L
                        while (ch1Frames < 36) {
                            val r = eng.stepFrame(syncToClock = false)
                            if (r == MvcStepResult.END_OF_STREAM) break
                            check(r == MvcStepResult.RENDERED) { "Unexpected step result $r" }
                            imgReader.acquireLatestImage()?.close()
                            ch1Frames++
                            val st = eng.stats()
                            if (firstCh1Pts < 0L) firstCh1Pts = st.currentPtsMs
                            // Inject real audio clock progression from decoded PCM
                            while (true) {
                                val ap = eng.pollAudioPacket() ?: break
                                pcmBridge.decode(ap.payload, 0, ap.payload.size, ap.ptsUs) {
                                    _, len, ptsUs, sr, ch ->
                                    pcmBytes += len
                                    pcmRate = sr
                                    pcmChannels = ch
                                    eng.setAudioClockUs(ptsUs)
                                }
                            }
                            while (true) {
                                val pp = eng.pollPgsPacket() ?: break
                                pgsPipeline.pushPacket(pp)
                            }
                            pgsPipeline.publishAt(st.currentPtsMs * 1000L + 50_000L)
                        }
                        val finalStats = eng.stats()
                        check(ch1Frames >= 30) { "Too few frames after chapter seek: $ch1Frames" }
                        check(firstCh1Pts in 1400L..1700L) { "Chapter 1 PTS off: $firstCh1Pts" }
                        check(finalStats.layout == MvcStreamLayout.SSIF_INTERLEAVED)
                        check(finalStats.missingDependentFrames == 0L && finalStats.pocMismatchCount == 0L)
                        check(finalStats.lastFrameWasTrueStereo)
                        check(pcmBytes > 0L && pcmChannels == 6 && pcmRate == 48000) {
                            "Audio decode failed: bytes=$pcmBytes ch=$pcmChannels sr=$pcmRate"
                        }
                        check(finalStats.pgsPacketsExtracted > 0L && pgsBitmaps > 0) {
                            "PGS decode failed: pkts=${finalStats.pgsPacketsExtracted} bitmaps=$pgsBitmaps"
                        }
                        result.putString(
                            "mvc3dGpu",
                            "sbs=${normalMetrics.width}x${normalMetrics.height} mad=%.2f swap=BIT_EXACT ch1Frames=$ch1Frames pts0=${firstCh1Pts}ms rendered=${finalStats.renderedPairs} missingDep=${finalStats.missingDependentFrames} pocErr=${finalStats.pocMismatchCount} avgDec=%.2fms avgGpu=%.2fms httpReqs=${mvcHttpReqs.get()}"
                                .format(
                                    normalMetrics.lrMad,
                                    finalStats.avgDecodePairMs,
                                    finalStats.avgRenderMs,
                                ),
                        )
                        result.putString(
                            "mvc3dAudioPgs",
                            "pcm=${pcmChannels}ch/${pcmRate}Hz/${pcmBytes}B pgsPkts=${finalStats.pgsPacketsExtracted} pgsBitmaps=$pgsBitmaps",
                        )
                    }
                    eng.setSurface(null)
                }
            } finally {
                imgReader.close()
            }

            status = Activity.RESULT_OK
            result.putString("tests", "PASS")
        } catch (e: Throwable) {
            result.putString(
                "tests",
                "FAIL " +
                    stage +
                    " " +
                    e.javaClass.simpleName +
                    ": " +
                    (e.message?.take(120).orEmpty()) +
                    " @" +
                    e.stackTrace.firstOrNull()?.lineNumber,
            )
        } finally {
            runCatching { server2d?.close() }
            runCatching { server3d?.close() }
            finish(status, result)
        }
    }
}

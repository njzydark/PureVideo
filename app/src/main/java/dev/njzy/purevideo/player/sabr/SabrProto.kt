package dev.njzy.purevideo.player.sabr

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Minimal, zero-dependency Protobuf wire writer/reader and exact SABR message codecs
 * aligned with YouTube's UMP/SABR wire schema (no `protoc`, no ExoPlayer 2, pure Kotlin).
 */
internal class ProtoWriter {
    private val out = ByteArrayOutputStream(256)

    fun toByteArray(): ByteArray = out.toByteArray()

    fun writeVarint(value: Long) {
        var v = value
        while (true) {
            if ((v and 0x7FL.inv()) == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v.toInt() and 0x7F) or 0x80))
            v = v ushr 7
        }
    }

    fun writeTag(fieldNumber: Int, wireType: Int) {
        writeVarint(((fieldNumber shl 3) or wireType).toLong())
    }

    fun writeInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, 0)
        writeVarint(value.toLong())
    }

    fun writeUInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, 0)
        writeVarint(value.toLong() and 0xFFFFFFFFL)
    }

    fun writeSInt32(fieldNumber: Int, value: Int) {
        writeTag(fieldNumber, 0)
        val zigzag = ((value shl 1) xor (value shr 31)).toLong() and 0xFFFFFFFFL
        writeVarint(zigzag)
    }

    fun writeInt64(fieldNumber: Int, value: Long) {
        writeTag(fieldNumber, 0)
        writeVarint(value)
    }

    fun writeUInt64(fieldNumber: Int, value: Long) {
        writeTag(fieldNumber, 0)
        writeVarint(value)
    }

    fun writeBool(fieldNumber: Int, value: Boolean) {
        writeTag(fieldNumber, 0)
        out.write(if (value) 1 else 0)
    }

    fun writeFloat(fieldNumber: Int, value: Float) {
        writeTag(fieldNumber, 5)
        val bits = java.lang.Float.floatToRawIntBits(value)
        out.write(bits and 0xFF)
        out.write((bits ushr 8) and 0xFF)
        out.write((bits ushr 16) and 0xFF)
        out.write((bits ushr 24) and 0xFF)
    }

    fun writeBytes(fieldNumber: Int, bytes: ByteArray) {
        writeTag(fieldNumber, 2)
        writeVarint(bytes.size.toLong())
        out.write(bytes)
    }

    fun writeString(fieldNumber: Int, value: String) {
        writeBytes(fieldNumber, value.toByteArray(Charsets.UTF_8))
    }

    inline fun writeMessage(fieldNumber: Int, block: ProtoWriter.() -> Unit) {
        val nested = ProtoWriter()
        nested.block()
        writeBytes(fieldNumber, nested.toByteArray())
    }
}

internal class ProtoReader(
    private val data: ByteArray,
    private var pos: Int = 0,
    private val end: Int = data.size,
) {
    fun hasMore(): Boolean = pos < end

    fun readTag(): Long {
        if (!hasMore()) return 0L
        return readVarint()
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (pos < end && shift < 64) {
            val b = data[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result
            shift += 7
        }
        return result
    }

    fun readInt32(): Int = readVarint().toInt()

    fun readSInt32(): Int {
        val n = readVarint().toInt()
        return (n ushr 1) xor -(n and 1)
    }

    fun readInt64(): Long = readVarint()

    fun readBool(): Boolean = readVarint() != 0L

    fun readFixed32(): Int {
        if (pos + 4 > end) {
            pos = end
            return 0
        }
        val v = ByteBuffer.wrap(data, pos, 4).order(ByteOrder.LITTLE_ENDIAN).int
        pos += 4
        return v
    }

    fun readFloat(): Float = java.lang.Float.intBitsToFloat(readFixed32())

    fun readFixed64(): Long {
        if (pos + 8 > end) {
            pos = end
            return 0L
        }
        val v = ByteBuffer.wrap(data, pos, 8).order(ByteOrder.LITTLE_ENDIAN).long
        pos += 8
        return v
    }

    fun readBytes(): ByteArray {
        val len = readVarint().toInt().coerceAtLeast(0)
        val clamped = minOf(len, end - pos)
        val slice = data.copyOfRange(pos, pos + clamped)
        pos += clamped
        return slice
    }

    fun readString(): String = readBytes().toString(Charsets.UTF_8)

    fun readPackedInt32s(): List<Int> {
        val bytes = readBytes()
        val sub = ProtoReader(bytes)
        val out = ArrayList<Int>()
        while (sub.hasMore()) {
            out.add(sub.readInt32())
        }
        return out
    }

    fun skipField(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> pos = minOf(end, pos + 8)
            2 -> {
                val len = readVarint().toInt().coerceAtLeast(0)
                pos = minOf(end, pos + len)
            }
            5 -> pos = minOf(end, pos + 4)
            else -> pos = end
        }
    }
}

data class SabrFormatId(
    val itag: Int = 0,
    val lastModified: Long = 0L,
    val xtags: String = "",
) {
    fun key(): String = "$itag:$lastModified:$xtags"

    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (itag != 0) writeInt32(1, itag)
            if (lastModified != 0L) writeUInt64(2, lastModified)
            if (xtags.isNotEmpty()) writeString(3, xtags)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrFormatId {
            val r = ProtoReader(bytes)
            var itag = 0
            var lmt = 0L
            var xtags = ""
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> itag = r.readInt32()
                    2 -> lmt = r.readInt64()
                    3 -> xtags = r.readString()
                    else -> r.skipField(wire)
                }
            }
            return SabrFormatId(itag, lmt, xtags)
        }
    }
}

data class SabrTimeRange(
    val startTicks: Long = 0L,
    val durationTicks: Long = 0L,
    val timescale: Int = 1000,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeInt64(1, startTicks)
            writeInt64(2, durationTicks)
            if (timescale > 0) writeInt32(3, timescale)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrTimeRange {
            val r = ProtoReader(bytes)
            var startTicks = 0L
            var durationTicks = 0L
            var timescale = 1000
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> startTicks = r.readInt64()
                    2 -> durationTicks = r.readInt64()
                    3 -> timescale = r.readInt32()
                    else -> r.skipField(wire)
                }
            }
            return SabrTimeRange(startTicks, durationTicks, timescale)
        }
    }
}

data class SabrBufferedRange(
    val formatId: SabrFormatId,
    val startTimeMs: Long,
    val durationMs: Long,
    val startSegmentIndex: Int,
    val endSegmentIndex: Int,
    val timeRange: SabrTimeRange? = null,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeBytes(1, formatId.encode())
            writeInt64(2, startTimeMs)
            writeInt64(3, durationMs)
            writeInt32(4, startSegmentIndex)
            writeInt32(5, endSegmentIndex)
            if (timeRange != null) writeBytes(6, timeRange.encode())
        }.toByteArray()
}

data class SabrClientInfo(
    val hl: String = "zh-CN",
    val deviceMake: String = "",
    val deviceModel: String = "",
    val clientName: Int = 1,
    val clientVersion: String = "2.20250401.01.00",
    val osName: String = "Android",
    val osVersion: String = "15",
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (hl.isNotEmpty()) writeString(1, hl)
            if (deviceMake.isNotEmpty()) writeString(12, deviceMake)
            if (deviceModel.isNotEmpty()) writeString(13, deviceModel)
            if (clientName != 0) writeInt32(16, clientName)
            if (clientVersion.isNotEmpty()) writeString(17, clientVersion)
            if (osName.isNotEmpty()) writeString(18, osName)
            if (osVersion.isNotEmpty()) writeString(19, osVersion)
        }.toByteArray()
}

data class SabrContextEntry(
    val type: Int,
    val value: ByteArray,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeInt32(1, type)
            writeBytes(2, value)
        }.toByteArray()
}

data class SabrStreamerContext(
    val clientInfo: SabrClientInfo = SabrClientInfo(),
    val poToken: ByteArray? = null,
    val playbackCookie: ByteArray? = null,
    val sabrContexts: List<SabrContextEntry> = emptyList(),
    val unsentSabrContexts: List<Int> = emptyList(),
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeBytes(1, clientInfo.encode())
            if (poToken != null && poToken.isNotEmpty()) writeBytes(2, poToken)
            if (playbackCookie != null && playbackCookie.isNotEmpty()) writeBytes(3, playbackCookie)
            sabrContexts.forEach { ctx -> writeBytes(5, ctx.encode()) }
            unsentSabrContexts.forEach { id -> writeInt32(6, id) }
        }.toByteArray()
}

object SabrEnabledTracks {
    const val AUDIO_AND_VIDEO = 0
    const val AUDIO_ONLY = 1
    const val VIDEO_ONLY = 2
}

data class SabrVideoFormatCapability(
    val videoCodec: Int,
    val efficient: Boolean = true,
    val maxHeight: Int = 2160,
    val maxWidth: Int = 3840,
    val maxFramerate: Int = 60,
    val maxBitrateBps: Int = 0,
    val is10BitSupported: Boolean = true,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (videoCodec > 0) writeInt32(1, videoCodec)
            writeBool(2, efficient)
            if (maxHeight > 0) writeInt32(3, maxHeight)
            if (maxWidth > 0) writeInt32(4, maxWidth)
            if (maxFramerate > 0) writeInt32(11, maxFramerate)
            if (maxBitrateBps > 0) writeInt32(12, maxBitrateBps)
            writeBool(15, is10BitSupported)
        }.toByteArray()
}

data class SabrAudioFormatCapability(
    val audioCodec: Int,
    val numChannels: Int = 2,
    val maxBitrateBps: Int = 0,
    val spatialCapabilityBitmask: Int = 0,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (audioCodec > 0) writeInt32(1, audioCodec)
            if (numChannels > 0) writeInt32(2, numChannels)
            if (maxBitrateBps > 0) writeInt32(3, maxBitrateBps)
            if (spatialCapabilityBitmask > 0) writeInt32(6, spatialCapabilityBitmask)
        }.toByteArray()
}

data class SabrMediaCapabilities(
    val videoFormatCapabilities: List<SabrVideoFormatCapability> = emptyList(),
    val audioFormatCapabilities: List<SabrAudioFormatCapability> = emptyList(),
    val hdrModeBitmask: Int = 3,
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            videoFormatCapabilities.forEach { writeBytes(1, it.encode()) }
            audioFormatCapabilities.forEach { writeBytes(2, it.encode()) }
            if (hdrModeBitmask > 0) writeInt32(5, hdrModeBitmask)
        }.toByteArray()
}

fun resolveSabrVideoCodecId(codecs: String): Int {
    val c = codecs.lowercase()
    return when {
        c.contains("av01") -> 8
        c.contains("vp9") || c.contains("vp09") -> 4
        c.contains("avc1") || c.contains("h264") -> 2
        else -> 0
    }
}

fun resolveSabrAudioCodecId(codecs: String): Int {
    val c = codecs.lowercase()
    return when {
        c.contains("opus") -> 3
        c.contains("ec-3") -> 5
        c.contains("ac-3") -> 7
        c.contains("mp4a") -> 1
        else -> 0
    }
}

fun buildSabrMediaCapabilities(
    videoWidth: Int,
    videoHeight: Int,
    videoFps: Int,
    videoBitrate: Long,
    videoCodecs: String,
    videoIsHdr: Boolean,
    audioBitrate: Long,
    audioCodecs: String,
): SabrMediaCapabilities? {
    val vCodec = resolveSabrVideoCodecId(videoCodecs)
    val aCodec = resolveSabrAudioCodecId(audioCodecs)
    val vCaps =
        if (vCodec > 0) {
            listOf(
                SabrVideoFormatCapability(
                    videoCodec = vCodec,
                    efficient = true,
                    maxHeight = videoHeight.coerceAtLeast(0),
                    maxWidth = videoWidth.coerceAtLeast(0),
                    maxFramerate = videoFps.coerceAtLeast(0),
                    maxBitrateBps = 0,
                    is10BitSupported = videoIsHdr,
                )
            )
        } else emptyList()
    val aCaps =
        if (aCodec > 0) {
            listOf(
                SabrAudioFormatCapability(
                    audioCodec = aCodec,
                    numChannels = if (aCodec == 5 || aCodec == 7) 6 else 2,
                    maxBitrateBps = 0,
                    spatialCapabilityBitmask = if (aCodec == 5 || aCodec == 7) 1 else 0,
                )
            )
        } else emptyList()
    if (vCaps.isEmpty() && aCaps.isEmpty()) return null
    return SabrMediaCapabilities(
        videoFormatCapabilities = vCaps,
        audioFormatCapabilities = aCaps,
        hdrModeBitmask = if (videoIsHdr) 3 else 0,
    )
}

data class SabrClientAbrState(
    val lastManualSelectedResolution: Int = 0,
    val clientViewportWidth: Int = 0,
    val clientViewportHeight: Int = 0,
    val stickyResolution: Int = 2160,
    val clientViewportIsFlexible: Boolean = false,
    val bandwidthEstimateBytesPerSec: Long = 20_000_000L,
    val playerTimeMs: Long = 0L,
    val timeSinceLastSeekMs: Long = 0L,
    val visibility: Int = 2,
    val playbackRate: Float = 1.0f,
    val elapsedWallTimeMs: Long = 0L,
    val mediaCapabilities: SabrMediaCapabilities? = null,
    val timeSinceLastActionMs: Long = 0L,
    val enabledTrackTypesBitfield: Int = SabrEnabledTracks.AUDIO_AND_VIDEO,
    val drcEnabled: Boolean = false,
    val preferVp9: Boolean = false,
    val av1QualityThreshold: Int = 0,
    val sabrSupportQualityConstraints: Boolean = false,
    val enableSabrHostFallback: Boolean = true,
    val supportsChangeType: Boolean = false,
    val audioTrackId: String = "",
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (lastManualSelectedResolution > 0) writeInt32(16, lastManualSelectedResolution)
            if (clientViewportWidth > 0) writeInt32(18, clientViewportWidth)
            if (clientViewportHeight > 0) writeInt32(19, clientViewportHeight)
            if (stickyResolution > 0) writeInt32(21, stickyResolution)
            writeBool(22, clientViewportIsFlexible)
            if (bandwidthEstimateBytesPerSec > 0L) writeInt64(23, bandwidthEstimateBytesPerSec)
            writeInt64(28, playerTimeMs.coerceAtLeast(0L))
            writeInt64(29, timeSinceLastSeekMs.coerceAtLeast(0L))
            writeInt32(34, visibility) // 2 = fullscreen visible
            writeFloat(35, playbackRate)
            writeInt64(36, elapsedWallTimeMs.coerceAtLeast(0L))
            if (mediaCapabilities != null) writeBytes(38, mediaCapabilities.encode())
            writeInt64(39, timeSinceLastActionMs.coerceAtLeast(0L))
            writeInt32(40, enabledTrackTypesBitfield)
            writeBool(46, drcEnabled)
            if (preferVp9) writeBool(58, true)
            if (av1QualityThreshold > 0) writeInt32(59, av1QualityThreshold)
            if (sabrSupportQualityConstraints) writeBool(62, true)
            if (audioTrackId.isNotEmpty()) writeString(69, audioTrackId)
            if (enableSabrHostFallback) writeBool(71, true)
            writeBool(85, supportsChangeType)
        }.toByteArray()
}

data class VideoPlaybackAbrRequest(
    val clientAbrState: SabrClientAbrState,
    val initializationFormatIds: List<SabrFormatId> = emptyList(),
    val bufferedRanges: List<SabrBufferedRange> = emptyList(),
    val videoPlaybackUstreamerConfig: ByteArray? = null,
    val selectedAudioFormatIds: List<SabrFormatId> = emptyList(),
    val selectedVideoFormatIds: List<SabrFormatId> = emptyList(),
    val streamerContext: SabrStreamerContext = SabrStreamerContext(),
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeBytes(1, clientAbrState.encode())
            initializationFormatIds.forEach { fmt -> writeBytes(2, fmt.encode()) }
            bufferedRanges.forEach { br -> writeBytes(3, br.encode()) }
            if (videoPlaybackUstreamerConfig != null && videoPlaybackUstreamerConfig.isNotEmpty()) {
                writeBytes(5, videoPlaybackUstreamerConfig)
            }
            selectedAudioFormatIds.forEach { fmt -> writeBytes(16, fmt.encode()) }
            selectedVideoFormatIds.forEach { fmt -> writeBytes(17, fmt.encode()) }
            writeBytes(19, streamerContext.encode())
        }.toByteArray()
}

data class SabrMediaHeader(
    val headerId: Int = 0,
    val videoId: String = "",
    val itag: Int = 0,
    val lmt: Long = 0L,
    val xtags: String = "",
    val startByteOffset: Long = 0L,
    val compressionType: Int = 0,
    val isInitializationSegment: Boolean = false,
    val segmentNum: Int = 0,
    val bitrateBps: Long = 0L,
    val startMs: Long = 0L,
    val durationMs: Long = 0L,
    val formatId: SabrFormatId? = null,
    val segmentLengthBytes: Long = 0L,
    val timeRange: SabrTimeRange? = null,
) {
    fun resolvedFormatId(): SabrFormatId =
        formatId ?: SabrFormatId(itag = itag, lastModified = lmt, xtags = xtags)

    fun resolvedStartMs(): Long =
        if (startMs > 0L) startMs
        else timeRange?.takeIf { it.timescale > 0 }?.let { (it.startTicks * 1000L) / it.timescale } ?: 0L

    fun resolvedDurationMs(): Long =
        if (durationMs > 0L) durationMs
        else timeRange?.takeIf { it.timescale > 0 }?.let { (it.durationTicks * 1000L) / it.timescale } ?: 0L

    fun encode(): ByteArray =
        ProtoWriter().apply {
            writeUInt32(1, headerId)
            if (videoId.isNotEmpty()) writeString(2, videoId)
            if (itag != 0) writeInt32(3, itag)
            if (lmt != 0L) writeUInt64(4, lmt)
            if (xtags.isNotEmpty()) writeString(5, xtags)
            if (startByteOffset != 0L) writeInt64(6, startByteOffset)
            if (compressionType != 0) writeInt32(7, compressionType)
            if (isInitializationSegment) writeBool(8, true)
            if (segmentNum != 0) writeInt32(9, segmentNum)
            if (bitrateBps != 0L) writeInt64(10, bitrateBps)
            if (startMs != 0L) writeInt64(11, startMs)
            if (durationMs != 0L) writeInt64(12, durationMs)
            if (formatId != null) writeBytes(13, formatId.encode())
            if (segmentLengthBytes != 0L) writeInt64(14, segmentLengthBytes)
            if (timeRange != null) writeBytes(15, timeRange.encode())
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrMediaHeader {
            val r = ProtoReader(bytes)
            var headerId = 0
            var videoId = ""
            var itag = 0
            var lmt = 0L
            var xtags = ""
            var startByte = 0L
            var comp = 0
            var isInit = false
            var segNum = 0
            var bitrate = 0L
            var startMs = 0L
            var durMs = 0L
            var fmt: SabrFormatId? = null
            var segLen = 0L
            var tr: SabrTimeRange? = null
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> headerId = r.readInt32()
                    2 -> videoId = r.readString()
                    3 -> itag = r.readInt32()
                    4 -> lmt = r.readInt64()
                    5 -> xtags = r.readString()
                    6 -> startByte = r.readInt64()
                    7 -> comp = r.readInt32()
                    8 -> isInit = r.readBool()
                    9 -> segNum = r.readInt32()
                    10 -> bitrate = r.readInt64()
                    11 -> startMs = r.readInt64()
                    12 -> durMs = r.readInt64()
                    13 -> fmt = SabrFormatId.decode(r.readBytes())
                    14 -> segLen = r.readInt64()
                    15 -> tr = SabrTimeRange.decode(r.readBytes())
                    else -> r.skipField(wire)
                }
            }
            return SabrMediaHeader(
                headerId = headerId,
                videoId = videoId,
                itag = itag,
                lmt = lmt,
                xtags = xtags,
                startByteOffset = startByte,
                compressionType = comp,
                isInitializationSegment = isInit,
                segmentNum = segNum,
                bitrateBps = bitrate,
                startMs = startMs,
                durationMs = durMs,
                formatId = fmt,
                segmentLengthBytes = segLen,
                timeRange = tr,
            )
        }
    }
}

data class SabrFormatInitMetadata(
    val videoId: String = "",
    val formatId: SabrFormatId? = null,
    val endTimeMs: Long = 0L,
    val endSegmentNum: Long = 0L,
    val mimeType: String = "",
    val endTimeTicks: Long = 0L,
    val endTimeTimescale: Long = 0L,
) {
    fun resolvedDurationMs(): Long =
        when {
            endTimeMs > 0L -> endTimeMs
            endTimeTicks > 0L && endTimeTimescale > 0L -> (endTimeTicks * 1000L) / endTimeTimescale
            else -> 0L
        }

    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (videoId.isNotEmpty()) writeString(1, videoId)
            if (formatId != null) writeBytes(2, formatId.encode())
            if (endTimeMs > 0L) writeInt64(3, endTimeMs)
            if (endSegmentNum > 0L) writeInt64(4, endSegmentNum)
            if (mimeType.isNotEmpty()) writeString(5, mimeType)
            if (endTimeTicks > 0L) writeInt64(9, endTimeTicks)
            if (endTimeTimescale > 0L) writeInt64(10, endTimeTimescale)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrFormatInitMetadata {
            val r = ProtoReader(bytes)
            var videoId = ""
            var fmt: SabrFormatId? = null
            var endTimeMs = 0L
            var endSeg = 0L
            var mime = ""
            var endTicks = 0L
            var endScale = 0L
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> videoId = r.readString()
                    2 -> fmt = SabrFormatId.decode(r.readBytes())
                    3 -> endTimeMs = r.readInt64()
                    4 -> endSeg = r.readInt64()
                    5 -> mime = r.readString()
                    9 -> endTicks = r.readInt64()
                    10 -> endScale = r.readInt64()
                    else -> r.skipField(wire)
                }
            }
            return SabrFormatInitMetadata(videoId, fmt, endTimeMs, endSeg, mime, endTicks, endScale)
        }
    }
}

data class SabrNextRequestPolicy(
    val targetAudioReadaheadMs: Int = 0,
    val targetVideoReadaheadMs: Int = 0,
    val maxTimeSinceLastRequestMs: Int = 0,
    val backoffTimeMs: Int = 0,
    val minAudioReadaheadMs: Int = 0,
    val minVideoReadaheadMs: Int = 0,
    val playbackCookie: ByteArray? = null,
    val videoId: String = "",
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (targetAudioReadaheadMs > 0) writeInt32(1, targetAudioReadaheadMs)
            if (targetVideoReadaheadMs > 0) writeInt32(2, targetVideoReadaheadMs)
            if (maxTimeSinceLastRequestMs > 0) writeInt32(3, maxTimeSinceLastRequestMs)
            if (backoffTimeMs > 0) writeInt32(4, backoffTimeMs)
            if (minAudioReadaheadMs > 0) writeInt32(5, minAudioReadaheadMs)
            if (minVideoReadaheadMs > 0) writeInt32(6, minVideoReadaheadMs)
            if (playbackCookie != null && playbackCookie.isNotEmpty()) writeBytes(7, playbackCookie)
            if (videoId.isNotEmpty()) writeString(8, videoId)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrNextRequestPolicy {
            val r = ProtoReader(bytes)
            var ta = 0
            var tv = 0
            var maxT = 0
            var backoff = 0
            var minA = 0
            var minV = 0
            var cookie: ByteArray? = null
            var vid = ""
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> ta = r.readInt32()
                    2 -> tv = r.readInt32()
                    3 -> maxT = r.readInt32()
                    4 -> backoff = r.readInt32()
                    5 -> minA = r.readInt32()
                    6 -> minV = r.readInt32()
                    7 -> cookie = r.readBytes()
                    8 -> vid = r.readString()
                    else -> r.skipField(wire)
                }
            }
            return SabrNextRequestPolicy(ta, tv, maxT, backoff, minA, minV, cookie, vid)
        }
    }
}

data class SabrRedirect(val url: String = "") {
    fun encode(): ByteArray = ProtoWriter().apply { if (url.isNotEmpty()) writeString(1, url) }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrRedirect {
            val r = ProtoReader(bytes)
            var url = ""
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> url = r.readString()
                    else -> r.skipField(wire)
                }
            }
            return SabrRedirect(url)
        }
    }
}

data class SabrError(val type: String = "", val code: Int = 0) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (type.isNotEmpty()) writeString(1, type)
            if (code != 0) writeInt32(2, code)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrError {
            val r = ProtoReader(bytes)
            var type = ""
            var code = 0
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> type = r.readString()
                    2 -> code = r.readInt32()
                    else -> r.skipField(wire)
                }
            }
            return SabrError(type, code)
        }
    }
}

data class SabrSeek(
    val seekMediaTime: Long = 0L,
    val seekMediaTimescale: Int = 1000,
    val seekSource: Int = 0,
) {
    fun seekTimeMs(): Long =
        if (seekMediaTimescale > 0) (seekMediaTime * 1000L) / seekMediaTimescale else seekMediaTime

    companion object {
        fun decode(bytes: ByteArray): SabrSeek {
            val r = ProtoReader(bytes)
            var t = 0L
            var scale = 1000
            var src = 0
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> t = r.readInt64()
                    2 -> scale = r.readInt32()
                    3 -> src = r.readInt32()
                    else -> r.skipField(wire)
                }
            }
            return SabrSeek(t, scale, src)
        }
    }
}

data class SabrContextUpdate(
    val type: Int = 0,
    val scope: Int = 0,
    val value: ByteArray = ByteArray(0),
    val sendByDefault: Boolean = false,
    val writePolicy: Int = 0, // 1 = OVERWRITE, 2 = KEEP_EXISTING
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            if (type != 0) writeInt32(1, type)
            if (scope != 0) writeInt32(2, scope)
            if (value.isNotEmpty()) writeBytes(3, value)
            if (sendByDefault) writeBool(4, true)
            if (writePolicy != 0) writeInt32(5, writePolicy)
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrContextUpdate {
            val r = ProtoReader(bytes)
            var type = 0
            var scope = 0
            var value = ByteArray(0)
            var sendByDefault = false
            var writePolicy = 0
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> type = r.readInt32()
                    2 -> scope = r.readInt32()
                    3 -> value = r.readBytes()
                    4 -> sendByDefault = r.readBool()
                    5 -> writePolicy = r.readInt32()
                    else -> r.skipField(wire)
                }
            }
            return SabrContextUpdate(type, scope, value, sendByDefault, writePolicy)
        }
    }
}

data class SabrContextSendingPolicy(
    val startPolicy: List<Int> = emptyList(),
    val stopPolicy: List<Int> = emptyList(),
    val discardPolicy: List<Int> = emptyList(),
) {
    fun encode(): ByteArray =
        ProtoWriter().apply {
            startPolicy.forEach { writeInt32(1, it) }
            stopPolicy.forEach { writeInt32(2, it) }
            discardPolicy.forEach { writeInt32(3, it) }
        }.toByteArray()

    companion object {
        fun decode(bytes: ByteArray): SabrContextSendingPolicy {
            val r = ProtoReader(bytes)
            val start = ArrayList<Int>()
            val stop = ArrayList<Int>()
            val discard = ArrayList<Int>()
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> if (wire == 2) start.addAll(r.readPackedInt32s()) else start.add(r.readInt32())
                    2 -> if (wire == 2) stop.addAll(r.readPackedInt32s()) else stop.add(r.readInt32())
                    3 -> if (wire == 2) discard.addAll(r.readPackedInt32s()) else discard.add(r.readInt32())
                    else -> r.skipField(wire)
                }
            }
            return SabrContextSendingPolicy(start, stop, discard)
        }
    }
}

data class SabrStreamProtectionStatus(
    val status: Int = 0,
    val maxRetries: Int = 0,
) {
    companion object {
        fun decode(bytes: ByteArray): SabrStreamProtectionStatus {
            val r = ProtoReader(bytes)
            var status = 0
            var retries = 0
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                when (field) {
                    1 -> status = r.readInt32()
                    2 -> retries = r.readInt32()
                    else -> r.skipField(wire)
                }
            }
            return SabrStreamProtectionStatus(status, retries)
        }
    }
}

data class SabrReloadPlaybackContext(val token: String = "") {
    companion object {
        fun decode(bytes: ByteArray): SabrReloadPlaybackContext {
            val r = ProtoReader(bytes)
            var token = ""
            while (r.hasMore()) {
                val tag = r.readTag()
                val field = (tag ushr 3).toInt()
                val wire = (tag and 7L).toInt()
                if (field == 1 && wire == 2) {
                    val inner = ProtoReader(r.readBytes())
                    while (inner.hasMore()) {
                        val itag = inner.readTag()
                        val ifield = (itag ushr 3).toInt()
                        val iwire = (itag and 7L).toInt()
                        if (ifield == 1 && iwire == 2) token = inner.readString()
                        else inner.skipField(iwire)
                    }
                } else {
                    r.skipField(wire)
                }
            }
            return SabrReloadPlaybackContext(token)
        }
    }
}

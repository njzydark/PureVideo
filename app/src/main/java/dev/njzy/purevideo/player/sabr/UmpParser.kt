package dev.njzy.purevideo.player.sabr

import java.io.ByteArrayOutputStream
import java.io.InputStream

/** UMP (Universal Media Protocol) part type IDs matching `ump_part_id.proto`. */
object UmpPartId {
    const val ONESIE_HEADER = 10
    const val ONESIE_DATA = 11
    const val MEDIA_HEADER = 20
    const val MEDIA = 21
    const val MEDIA_END = 22
    const val LIVE_METADATA = 31
    const val NEXT_REQUEST_POLICY = 35
    const val FORMAT_INITIALIZATION_METADATA = 42
    const val SABR_REDIRECT = 43
    const val SABR_ERROR = 44
    const val SABR_SEEK = 45
    const val RELOAD_PLAYER_RESPONSE = 46
    const val SABR_CONTEXT_UPDATE = 57
    const val STREAM_PROTECTION_STATUS = 58
    const val SABR_CONTEXT_SENDING_POLICY = 59
    const val END_OF_TRACK = 62
}

data class UmpPart(
    val type: Int,
    val data: ByteArray,
)

/**
 * Exact 1..5-byte UMP varint codec (distinct from Protobuf LEB128!).
 * Prefix bits in byte 0 determine total length:
 * - `< 128`: 1 byte (`b0`)
 * - `< 192`: 2 bytes (`(b0 & 0x3F) | (b1 << 6)`)
 * - `< 224`: 3 bytes (`(b0 & 0x1F) | (b1 << 5) | (b2 << 13)`)
 * - `< 240`: 4 bytes (`(b0 & 0x0F) | (b1 << 4) | (b2 << 12) | (b3 << 20)`)
 * - `>= 240`: 5 bytes (`0xF0` prefix + 4-byte little-endian uint32)
 */
object UmpVarInt {
    fun encodedLength(firstByteUnsigned: Int): Int =
        when {
            firstByteUnsigned < 128 -> 1
            firstByteUnsigned < 192 -> 2
            firstByteUnsigned < 224 -> 3
            firstByteUnsigned < 240 -> 4
            else -> 5
        }

    fun read(buf: ByteArray, offset: Int, limit: Int): Pair<Int, Int>? {
        if (offset >= limit) return null
        val b0 = buf[offset].toInt() and 0xFF
        val len = encodedLength(b0)
        if (offset + len > limit) return null
        val value =
            when (len) {
                1 -> b0
                2 -> {
                    val b1 = buf[offset + 1].toInt() and 0xFF
                    (b0 and 0x3F) or (b1 shl 6)
                }
                3 -> {
                    val b1 = buf[offset + 1].toInt() and 0xFF
                    val b2 = buf[offset + 2].toInt() and 0xFF
                    (b0 and 0x1F) or (b1 shl 5) or (b2 shl 13)
                }
                4 -> {
                    val b1 = buf[offset + 1].toInt() and 0xFF
                    val b2 = buf[offset + 2].toInt() and 0xFF
                    val b3 = buf[offset + 3].toInt() and 0xFF
                    (b0 and 0x0F) or (b1 shl 4) or (b2 shl 12) or (b3 shl 20)
                }
                else -> {
                    val b1 = buf[offset + 1].toInt() and 0xFF
                    val b2 = buf[offset + 2].toInt() and 0xFF
                    val b3 = buf[offset + 3].toInt() and 0xFF
                    val b4 = buf[offset + 4].toInt() and 0xFF
                    b1 or (b2 shl 8) or (b3 shl 16) or (b4 shl 24)
                }
            }
        return value to (offset + len)
    }

    fun write(out: ByteArrayOutputStream, value: Int) {
        val v = value.toLong() and 0xFFFFFFFFL
        when {
            v < 128L -> out.write(v.toInt())
            v < 16_384L -> {
                out.write(((v.toInt() and 0x3F) or 0x80))
                out.write((v ushr 6).toInt() and 0xFF)
            }
            v < 2_097_152L -> {
                out.write(((v.toInt() and 0x1F) or 0xC0))
                out.write((v ushr 5).toInt() and 0xFF)
                out.write((v ushr 13).toInt() and 0xFF)
            }
            v < 268_435_456L -> {
                out.write(((v.toInt() and 0x0F) or 0xE0))
                out.write((v ushr 4).toInt() and 0xFF)
                out.write((v ushr 12).toInt() and 0xFF)
                out.write((v ushr 20).toInt() and 0xFF)
            }
            else -> {
                out.write(0xF0)
                out.write(v.toInt() and 0xFF)
                out.write((v ushr 8).toInt() and 0xFF)
                out.write((v ushr 16).toInt() and 0xFF)
                out.write((v ushr 24).toInt() and 0xFF)
            }
        }
    }
}

/** Encodes UMP parts into a contiguous binary stream (used by tests & diagnostics). */
class UmpWriter {
    private val out = ByteArrayOutputStream()

    fun writePart(type: Int, payload: ByteArray): UmpWriter {
        UmpVarInt.write(out, type)
        UmpVarInt.write(out, payload.size)
        out.write(payload)
        return this
    }

    fun toByteArray(): ByteArray = out.toByteArray()
}

/**
 * Strictly O(N) streaming UMP binary chunk parser resilient to arbitrary 1-byte..64 KiB socket
 * boundaries with zero quadratic buffer reallocation:
 * - Metadata parts allocate a single exact `ByteArray(partSize)` and emit via [onPart].
 * - Large [UmpPartId.MEDIA] parts optionally stream payload slices directly from the caller's
 *   socket buffer into [onMediaChunk] (headerId, data, offset, length) with zero intermediate copy.
 */
class UmpParser(
    private val onMediaChunk: ((headerId: Int, data: ByteArray, offset: Int, length: Int) -> Unit)? = null,
    private val onPart: (UmpPart) -> Unit,
) {
    private companion object {
        const val STATE_TYPE = 0
        const val STATE_SIZE = 1
        const val STATE_PAYLOAD_BUFFER = 2
        const val STATE_MEDIA_HEADER_ID = 3
        const val STATE_MEDIA_STREAM = 4
    }

    private var state = STATE_TYPE
    private val varintBuf = ByteArray(5)
    private var varintLen = 0
    private var varintExpected = 0

    private var currentType = 0
    private var currentRemaining = 0
    private var payloadBuf: ByteArray? = null
    private var payloadPos = 0
    private var currentMediaHeaderId = 0

    fun feed(chunk: ByteArray, offset: Int = 0, length: Int = chunk.size) {
        if (length <= 0) return
        var cursor = offset
        val limit = offset + length
        while (cursor < limit) {
            when (state) {
                STATE_TYPE -> {
                    val value = readVarintStreaming(chunk, cursor, limit)
                    cursor = lastVarintCursor
                    if (value == null) return
                    currentType = value
                    state = STATE_SIZE
                }
                STATE_SIZE -> {
                    val value = readVarintStreaming(chunk, cursor, limit)
                    cursor = lastVarintCursor
                    if (value == null) return
                    if (value < 0) {
                        reset()
                        return
                    }
                    if (value == 0) {
                        if (currentType != UmpPartId.MEDIA || onMediaChunk == null) {
                            onPart(UmpPart(currentType, ByteArray(0)))
                        }
                        state = STATE_TYPE
                    } else if (currentType == UmpPartId.MEDIA && onMediaChunk != null) {
                        currentRemaining = value
                        state = STATE_MEDIA_HEADER_ID
                    } else {
                        payloadBuf = ByteArray(value)
                        payloadPos = 0
                        currentRemaining = value
                        state = STATE_PAYLOAD_BUFFER
                    }
                }
                STATE_PAYLOAD_BUFFER -> {
                    val dest = payloadBuf!!
                    val take = minOf(currentRemaining, limit - cursor)
                    System.arraycopy(chunk, cursor, dest, payloadPos, take)
                    cursor += take
                    payloadPos += take
                    currentRemaining -= take
                    if (currentRemaining == 0) {
                        val completed = dest
                        payloadBuf = null
                        payloadPos = 0
                        state = STATE_TYPE
                        onPart(UmpPart(currentType, completed))
                    }
                }
                STATE_MEDIA_HEADER_ID -> {
                    currentMediaHeaderId = chunk[cursor++].toInt() and 0xFF
                    currentRemaining--
                    state = if (currentRemaining == 0) STATE_TYPE else STATE_MEDIA_STREAM
                }
                STATE_MEDIA_STREAM -> {
                    val take = minOf(currentRemaining, limit - cursor)
                    onMediaChunk?.invoke(currentMediaHeaderId, chunk, cursor, take)
                    cursor += take
                    currentRemaining -= take
                    if (currentRemaining == 0) {
                        state = STATE_TYPE
                    }
                }
            }
        }
    }

    private var lastVarintCursor = 0

    private fun readVarintStreaming(chunk: ByteArray, start: Int, limit: Int): Int? {
        var c = start
        if (varintLen == 0) {
            val b0 = chunk[c].toInt() and 0xFF
            val needed = UmpVarInt.encodedLength(b0)
            if (c + needed <= limit) {
                val res = UmpVarInt.read(chunk, c, limit)!!
                lastVarintCursor = res.second
                return res.first
            }
            varintExpected = needed
        }
        val toCopy = minOf(varintExpected - varintLen, limit - c)
        System.arraycopy(chunk, c, varintBuf, varintLen, toCopy)
        c += toCopy
        varintLen += toCopy
        lastVarintCursor = c
        if (varintLen < varintExpected) {
            return null
        }
        val res = UmpVarInt.read(varintBuf, 0, varintLen)!!
        varintLen = 0
        varintExpected = 0
        return res.first
    }

    fun feedStream(input: InputStream, bufferSize: Int = 65_536, onBytesRead: ((Int) -> Unit)? = null) {
        val buf = ByteArray(bufferSize)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            onBytesRead?.invoke(n)
            feed(buf, 0, n)
        }
    }

    fun reset() {
        state = STATE_TYPE
        varintLen = 0
        varintExpected = 0
        currentType = 0
        currentRemaining = 0
        payloadBuf = null
        payloadPos = 0
        currentMediaHeaderId = 0
    }
}

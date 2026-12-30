package dev.njzy.purevideo.player

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import dev.njzy.purevideo.core.source.bili.convertBiliBccJsonToWebVtt
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Pure clean-room subtitle encoding detector & UTF-8 transcoder.
 * Handles UTF-8 (with/without BOM), UTF-16 LE/BE, GB18030/GBK, Big5, Shift_JIS, EUC-KR,
 * and Windows-1252 so external Chinese/Japanese/Korean subtitles never render as mojibake.
 */
object SubtitleCharset {
    private const val MAX_SUBTITLE_BYTES = 16 * 1024 * 1024

    private val TEXT_SUBTITLE_EXTENSIONS = listOf(".srt", ".vtt", ".ass", ".ssa", ".ttml", ".dfxp")
    private val TEXT_SUBTITLE_MIMES =
        setOf(
            MimeTypes.APPLICATION_SUBRIP,
            MimeTypes.TEXT_VTT,
            MimeTypes.TEXT_SSA,
            MimeTypes.APPLICATION_TTML,
        )
    private val BINARY_SUBTITLE_EXTENSIONS = listOf(".sup", ".idx", ".vob")
    private val BINARY_SUBTITLE_CODECS =
        setOf("hdmv_pgs_subtitle", "pgssub", "pgs", "sup", "dvdsub", "vobsub")

    fun isBiliSubtitleUrl(rawUrl: String): Boolean {
        val clean = rawUrl.substringBefore('?').lowercase()
        val host = clean.substringAfter("://", "").substringBefore('/').substringBefore(':')
        return ("hdslb.com" in host || "bilibili.com" in host) &&
            ("/bfs/subtitle/" in clean || "/bfs/ai_subtitle/" in clean || clean.endsWith(".json"))
    }

    fun isBiliSubtitleUri(uri: Uri?): Boolean {
        val host = uri?.host.orEmpty().lowercase()
        val full = uri?.toString().orEmpty().substringBefore('?').lowercase()
        return ("hdslb.com" in host || "bilibili.com" in host) &&
            ("/bfs/subtitle/" in full || "/bfs/ai_subtitle/" in full || full.endsWith(".json"))
    }

    fun isBinarySubtitleUrl(rawUrl: String, mimeType: String = "", codec: String = ""): Boolean {
        val clean = rawUrl.substringBefore('?').lowercase()
        val normMime = mimeType.trim().lowercase()
        val normCodec = codec.trim().lowercase()
        return BINARY_SUBTITLE_EXTENSIONS.any { clean.endsWith(it) } ||
            normMime == MimeTypes.APPLICATION_PGS ||
            normMime == MimeTypes.APPLICATION_VOBSUB ||
            normCodec in BINARY_SUBTITLE_CODECS
    }

    fun isTextSubtitleUrl(rawUrl: String, mimeType: String = "", codec: String = ""): Boolean {
        if (rawUrl.isBlank()) return false
        if (isBinarySubtitleUrl(rawUrl, mimeType, codec)) return false
        if (isBiliSubtitleUrl(rawUrl)) return true
        val normMime = mimeType.trim().lowercase()
        if (normMime in TEXT_SUBTITLE_MIMES) return true
        val clean = rawUrl.substringBefore('?').lowercase()
        return TEXT_SUBTITLE_EXTENSIONS.any { clean.endsWith(it) }
    }

    fun shouldTranscodeSubtitleUrl(
        rawUrl: String,
        textSubtitleUris: Set<String>? = null,
        excludedMediaUris: Set<String> = emptySet(),
    ): Boolean {
        if (rawUrl.isBlank()) return false
        if (rawUrl in excludedMediaUris) return false
        if (isBinarySubtitleUrl(rawUrl)) return false
        if (textSubtitleUris != null) {
            return rawUrl in textSubtitleUris || isBiliSubtitleUrl(rawUrl)
        }
        return isTextSubtitleUrl(rawUrl)
    }

    fun isSubtitleUri(uri: Uri?): Boolean {
        if (uri == null) return false
        if (isBiliSubtitleUri(uri)) return true
        val full = uri.toString()
        if (isBinarySubtitleUrl(full)) return false
        val path = uri.lastPathSegment.orEmpty().lowercase()
        val clean = full.substringBefore('?').lowercase()
        return TEXT_SUBTITLE_EXTENSIONS.any { ext ->
            path.endsWith(ext) || clean.endsWith(ext)
        }
    }

    fun detectCharsetName(raw: ByteArray): String {
        if (raw.isEmpty()) return "UTF-8"
        // 1. Explicit BOM checks
        if (raw.size >= 3 && raw[0] == 0xEF.toByte() && raw[1] == 0xBB.toByte() && raw[2] == 0xBF.toByte()) {
            return "UTF-8"
        }
        if (raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte()) {
            return "UTF-16LE"
        }
        if (raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte()) {
            return "UTF-16BE"
        }
        // Heuristic UTF-16 without BOM (lots of alternating NUL bytes in ASCII ranges)
        val probeLen = minOf(raw.size, 4096)
        if (probeLen >= 16) {
            var evenNulls = 0
            var oddNulls = 0
            for (i in 0 until probeLen) {
                if (raw[i] == 0.toByte()) {
                    if ((i and 1) == 0) evenNulls++ else oddNulls++
                }
            }
            if (oddNulls > probeLen / 6 && evenNulls < probeLen / 20) return "UTF-16LE"
            if (evenNulls > probeLen / 6 && oddNulls < probeLen / 20) return "UTF-16BE"
        }

        // 2. Strict UTF-8 validation (zero malformed sequences)
        if (isValidStrictUtf8(raw)) return "UTF-8"

        // 3. Score candidate legacy CJK / Western encodings on non-ASCII bytes
        val candidates = listOf("GB18030", "Big5", "Shift_JIS", "EUC-KR", "windows-1252")
        var bestName = "GB18030"
        var bestScore = Int.MIN_VALUE
        val sample = if (raw.size > 32768) raw.copyOf(32768) else raw
        for (name in candidates) {
            val cs = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            val score = scoreLegacyDecode(sample, cs, name)
            if (score > bestScore) {
                bestScore = score
                bestName = name
            }
        }
        return bestName
    }

    fun transcodeToUtf8(raw: ByteArray): ByteArray {
        if (raw.isEmpty()) return raw
        val name = detectCharsetName(raw)
        if (name == "UTF-8") {
            return if (
                raw.size >= 3 &&
                    raw[0] == 0xEF.toByte() &&
                    raw[1] == 0xBB.toByte() &&
                    raw[2] == 0xBF.toByte()
            ) {
                raw.copyOfRange(3, raw.size)
            } else {
                raw
            }
        }
        val cs = runCatching { Charset.forName(name) }.getOrNull() ?: Charsets.UTF_8
        val offset =
            when {
                name == "UTF-16LE" && raw.size >= 2 && raw[0] == 0xFF.toByte() && raw[1] == 0xFE.toByte() -> 2
                name == "UTF-16BE" && raw.size >= 2 && raw[0] == 0xFE.toByte() && raw[1] == 0xFF.toByte() -> 2
                else -> 0
            }
        val decoded = String(raw, offset, raw.size - offset, cs)
        return decoded.removePrefix("\uFEFF").toByteArray(Charsets.UTF_8)
    }

    fun isValidStrictUtf8(data: ByteArray): Boolean {
        var i = 0
        val n = data.size
        while (i < n) {
            val b0 = data[i].toInt() and 0xFF
            when {
                b0 <= 0x7F -> i++
                b0 in 0xC2..0xDF -> {
                    if (i + 1 >= n) return false
                    val b1 = data[i + 1].toInt() and 0xFF
                    if ((b1 and 0xC0) != 0x80) return false
                    i += 2
                }
                b0 in 0xE0..0xEF -> {
                    if (i + 2 >= n) return false
                    val b1 = data[i + 1].toInt() and 0xFF
                    val b2 = data[i + 2].toInt() and 0xFF
                    if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80) return false
                    if (b0 == 0xE0 && b1 < 0xA0) return false // overlong
                    if (b0 == 0xED && b1 >= 0xA0) return false // UTF-16 surrogate
                    i += 3
                }
                b0 in 0xF0..0xF4 -> {
                    if (i + 3 >= n) return false
                    val b1 = data[i + 1].toInt() and 0xFF
                    val b2 = data[i + 2].toInt() and 0xFF
                    val b3 = data[i + 3].toInt() and 0xFF
                    if ((b1 and 0xC0) != 0x80 || (b2 and 0xC0) != 0x80 || (b3 and 0xC0) != 0x80) {
                        return false
                    }
                    if (b0 == 0xF0 && b1 < 0x90) return false // overlong
                    if (b0 == 0xF4 && b1 > 0x8F) return false // > U+10FFFF
                    i += 4
                }
                else -> return false
            }
        }
        return true
    }

    private fun scoreLegacyDecode(sample: ByteArray, cs: Charset, name: String): Int {
        val decoder =
            cs.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
        val text =
            try {
                decoder.decode(ByteBuffer.wrap(sample)).toString()
            } catch (_: CharacterCodingException) {
                // Allow a few bad trailing bytes at sample boundary before penalizing heavily
                val loose =
                    cs.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPLACE)
                        .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        .decode(ByteBuffer.wrap(sample))
                        .toString()
                val replacements = loose.count { it == '\uFFFD' }
                if (replacements > 4) return -1_000_000 - replacements * 100
                return scoreDecodedText(loose, name) - replacements * 400
            }
        return scoreDecodedText(text, name)
    }

    private fun scoreDecodedText(text: String, name: String): Int {
        var score = 0
        var cjkCount = 0
        var commonZhCount = 0
        var kanaCount = 0
        var hangulCount = 0
        var commonKoCount = 0
        var weirdCount = 0
        for (ch in text) {
            val code = ch.code
            when {
                code in 0x3040..0x30FF -> {
                    kanaCount++
                    score += if (name == "Shift_JIS") 24 else 4
                }
                code in 0xAC00..0xD7AF -> {
                    hangulCount++
                    if (ch in COMMON_KO_HANGUL) {
                        commonKoCount++
                        score += if (name == "EUC-KR") 22 else 4
                    } else {
                        score += if (name == "EUC-KR") 2 else -2
                    }
                }
                code in 0x4E00..0x9FFF -> {
                    cjkCount++
                    if (ch in COMMON_ZH_CHARS) {
                        commonZhCount++
                        score += 20
                    } else {
                        score += 6
                    }
                }
                code in 0x3400..0x4DBF || code in 0xF900..0xFAFF -> {
                    weirdCount++
                    score -= 10
                }
                code in 0x3000..0x303F || code in 0xFF01..0xFF5E -> score += 8 // CJK punctuation
                code in 0x20..0x7E || ch == '\n' || ch == '\r' || ch == '\t' -> Unit
                code in 0x00A0..0x00FF -> score += if (name == "windows-1252") 3 else -4
                code in 0xE000..0xF8FF || code < 0x20 -> {
                    weirdCount++
                    score -= 30
                }
                else -> {
                    weirdCount++
                    score -= 8
                }
            }
        }
        if (name == "GB18030" && commonZhCount > 0 && kanaCount == 0) score += 16
        if (name == "Big5" && cjkCount > 0 && commonZhCount > 0 && kanaCount == 0) score += 8
        if (name == "EUC-KR" && hangulCount > 0 && commonKoCount * 3 < hangulCount) score -= 60
        if (name == "Shift_JIS" && kanaCount == 0 && cjkCount > 0) score -= 40
        if (name == "EUC-KR" && hangulCount == 0 && cjkCount > 0) score -= 40
        if (name == "windows-1252" && cjkCount == 0 && kanaCount == 0 && hangulCount == 0 && weirdCount == 0) score += 20
        return score
    }

    private const val COMMON_ZH_CHARS =
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从欢迎来测试字幕空间影院繁體歡測試電影畫質這們為國時說會對經無還進發"

    private const val COMMON_KO_HANGUL =
        "이가은는을를에의도만서로고다요하한할해합습니입어아여것수있없안못그저나너우우리들때보말생각알모르좋싫사남여집시일년월화목금토자막영극장환영테스입니"

    fun readAllBounded(ds: DataSource, spec: DataSpec): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        ds.open(spec)
        try {
            while (true) {
                val n = ds.read(buf, 0, buf.size)
                if (n <= 0) break
                total += n
                if (total > MAX_SUBTITLE_BYTES) break
                out.write(buf, 0, n)
            }
        } finally {
            runCatching { ds.close() }
        }
        return out.toByteArray()
    }
}

/**
 * Transparent Media3 DataSource decorator: passes video/audio and binary PGS (`.sup`) streams
 * straight through with zero overhead, while auto-transcoding ONLY explicit text subtitle URIs
 * (`.srt`/`.vtt`/`.ass`/`.ssa`/`.ttml` and Bilibili BCC JSON) into clean UTF-8 on open.
 */
class SubtitleTranscodingDataSource(
    private val upstream: DataSource,
    private val subtitleUpstream: DataSource = upstream,
    private val textSubtitleUris: Set<String>? = null,
    private val excludedMediaUris: Set<String> = emptySet(),
    private val cachedSubtitleLookup: ((uri: String) -> ByteArray?)? = null,
    private val onTextSubtitleLoaded: ((uri: String, utf8Bytes: ByteArray) -> Unit)? = null,
) : BaseDataSource(true) {
    private var transcoded: ByteArray? = null
    private var pos = 0
    private var remaining = 0
    private var activeUri: Uri? = null
    private var passThrough = false
    private var opened = false

    private fun shouldTranscode(uri: Uri?): Boolean {
        if (uri == null) return false
        return SubtitleCharset.shouldTranscodeSubtitleUrl(
            rawUrl = uri.toString(),
            textSubtitleUris = textSubtitleUris,
            excludedMediaUris = excludedMediaUris,
        )
    }

    override fun open(dataSpec: DataSpec): Long {
        activeUri = dataSpec.uri
        if (!shouldTranscode(dataSpec.uri)) {
            passThrough = true
            opened = true
            return upstream.open(dataSpec)
        }
        passThrough = false
        transferInitializing(dataSpec)
        val uriStr = dataSpec.uri.toString()
        val cached = cachedSubtitleLookup?.invoke(uriStr)
        val utf8 =
            if (cached != null && cached.isNotEmpty()) {
                cached
            } else {
                val fullSpec =
                    dataSpec.buildUpon().setPosition(0L).setLength(C.LENGTH_UNSET.toLong()).build()
                val raw = SubtitleCharset.readAllBounded(subtitleUpstream, fullSpec)
                val utf8Raw = SubtitleCharset.transcodeToUtf8(raw)
                val converted =
                    if (SubtitleCharset.isBiliSubtitleUri(dataSpec.uri)) {
                        val vtt = convertBiliBccJsonToWebVtt(String(utf8Raw, Charsets.UTF_8))
                        vtt?.toByteArray(Charsets.UTF_8) ?: utf8Raw
                    } else {
                        utf8Raw
                    }
                if (converted.isNotEmpty()) {
                    onTextSubtitleLoaded?.invoke(uriStr, converted)
                }
                converted
            }
        val start = dataSpec.position.coerceIn(0L, utf8.size.toLong()).toInt()
        val avail = utf8.size - start
        val len =
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
                minOf(avail.toLong(), dataSpec.length).coerceAtLeast(0L).toInt()
            } else {
                avail
            }
        transcoded = utf8
        pos = start
        remaining = len
        opened = true
        transferStarted(dataSpec)
        return len.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passThrough) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (remaining <= 0) return C.RESULT_END_OF_INPUT
        val data = transcoded ?: return C.RESULT_END_OF_INPUT
        val n = minOf(length, remaining)
        System.arraycopy(data, pos, buffer, offset, n)
        pos += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = if (passThrough) upstream.uri else activeUri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (passThrough) upstream.responseHeaders else emptyMap()

    override fun close() {
        if (passThrough) {
            upstream.close()
        } else {
            transcoded = null
            pos = 0
            remaining = 0
            if (opened) transferEnded()
        }
        passThrough = false
        opened = false
        activeUri = null
    }
}

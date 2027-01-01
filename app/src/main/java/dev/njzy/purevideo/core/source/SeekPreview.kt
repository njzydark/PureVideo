package dev.njzy.purevideo.core.source

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import dev.njzy.purevideo.core.model.SeekPreviewSpec
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.bili.BILI_HOME
import dev.njzy.purevideo.core.source.bili.BILI_USER_AGENT
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

const val SEEK_PREVIEW_CONNECT_TIMEOUT_MS = 2_500L
const val SEEK_PREVIEW_READ_TIMEOUT_MS = 3_000L
const val SEEK_PREVIEW_CALL_TIMEOUT_MS = 4_000L

const val SEEK_PREVIEW_SPRITE_CACHE_MAX = 4
const val SEEK_PREVIEW_FRAME_CACHE_MAX = 24
private const val SEEK_PREVIEW_NEGATIVE_CACHE_MAX = 256
private const val SEEK_PREVIEW_NETWORK_DEBOUNCE_MS = 45L
private const val SEEK_PREVIEW_BACKGROUND_PREPARE_DELAY_MS = 350L

const val BILI_VIDEOSHOT_API_URL = "https://api.bilibili.com/x/player/videoshot"

const val BIF_HEADER_SIZE = 64
const val MAX_BIF_IMAGE_COUNT = 50_000
const val MAX_BIF_FULL_FILE_BYTES = 12 * 1024 * 1024 // 12 MiB hard OOM guard
const val MAX_BIF_SINGLE_FRAME_BYTES = 2 * 1024 * 1024 // 2 MiB per JPEG frame guard
const val MAX_SPRITE_SHEET_BYTES = 8 * 1024 * 1024 // 8 MiB per sprite sheet guard
private const val BIF_SENTINEL_TIMESTAMP = 0xFFFFFFFFL

val BIF_MAGIC: ByteArray =
    byteArrayOf(
        0x89.toByte(),
        0x42,
        0x49,
        0x46,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""", RegexOption.IGNORE_CASE)

/**
 * Dedicated short-timeout HTTP client for seekbar thumbnail metadata, sprite sheets, and BIF Range
 * requests:
 * - Strict `connect=2.5s / read=3s / call=4s` so scrubbing never stalls or queues behind playback.
 * - Zero shared CookieJar.
 * - Uses PureVideo's redirect interceptor that strips all sensitive auth headers across origins.
 */
internal val seekPreviewHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(SEEK_PREVIEW_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(SEEK_PREVIEW_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .callTimeout(SEEK_PREVIEW_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .cookieJar(CookieJar.NO_COOKIES)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(createRedirectInterceptor(allowHttpsToHttpMediaDowngrade = true))
        .build()
}

private val seekPreviewNegativeCache: MutableMap<String, Boolean> =
    Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>(64, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Boolean>?,
            ): Boolean = size > SEEK_PREVIEW_NEGATIVE_CACHE_MAX
        }
    )

fun isSeekPreviewUnavailable(trackKey: String): Boolean =
    trackKey.isNotBlank() && seekPreviewNegativeCache[trackKey] == true

fun markSeekPreviewUnavailable(trackKey: String) {
    if (trackKey.isNotBlank()) {
        seekPreviewNegativeCache[trackKey] = true
    }
}

internal fun clearSeekPreviewNegativeCache() {
    seekPreviewNegativeCache.clear()
}

private fun encodeUrlComponent(raw: String): String =
    URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

private fun optCaseInsensitiveKey(obj: JSONObject, vararg candidates: String): String? {
    val keys = obj.keys().asSequence().toList()
    for (wanted in candidates) {
        val hit = keys.firstOrNull { it.equals(wanted, ignoreCase = true) }
        if (hit != null && !obj.isNull(hit)) return hit
    }
    return null
}

private fun optPositiveInt(obj: JSONObject, vararg keys: String): Int {
    val key = optCaseInsensitiveKey(obj, *keys) ?: return 0
    return when (val v = obj.opt(key)) {
        is Number -> v.toInt().takeIf { it > 0 } ?: 0
        is String -> v.trim().toIntOrNull()?.takeIf { it > 0 } ?: 0
        else -> 0
    }
}

private fun optPositiveLong(obj: JSONObject, vararg keys: String): Long {
    val key = optCaseInsensitiveKey(obj, *keys) ?: return 0L
    return when (val v = obj.opt(key)) {
        is Number -> v.toLong().takeIf { it > 0L } ?: 0L
        is String -> v.trim().toLongOrNull()?.takeIf { it > 0L } ?: 0L
        else -> 0L
    }
}

// ---------------------------------------------------------------------------
// 1. Jellyfin 10.9+ Trickplay Parser & Sprite Coordinate Mapper
// ---------------------------------------------------------------------------

private data class JellyfinTrickplayEntry(
    val width: Int,
    val height: Int,
    val tileWidth: Int,
    val tileHeight: Int,
    val thumbnailCount: Int,
    val intervalMs: Long,
)

/**
 * Selects the optimal Jellyfin Trickplay width entry:
 * 1. Exact `320` px width if available.
 * 2. Closest width to `320` within `[240, 480]` (tie-break: smaller width).
 * 3. Smallest available valid width otherwise.
 */
fun selectPreferredTrickplayWidth(widths: Collection<Int>): Int? {
    val valid = widths.filter { it > 0 }.distinct()
    if (valid.isEmpty()) return null
    if (320 in valid) return 320
    val inBand = valid.filter { it in 240..480 }
    if (inBand.isNotEmpty()) {
        return inBand.minWith(compareBy<Int> { abs(it - 320) }.thenBy { it })
    }
    return valid.minOrNull()
}

/**
 * Pure JVM parser for Jellyfin 10.9+ `Item.Trickplay` dictionary:
 * `Trickplay[mediaSourceId][widthStr] -> { Width, Height, TileWidth, TileHeight, ThumbnailCount, Interval }`.
 * Falls back to the first mediaSourceId key with valid entries when [mediaSourceId] is absent.
 */
fun parseJellyfinTrickplaySpec(
    baseUrl: String,
    itemId: String,
    mediaSourceId: String,
    itemObj: JSONObject,
    headers: Map<String, String> = emptyMap(),
): SeekPreviewSpec.SpriteGrid? {
    val cleanBase = baseUrl.trim().trimEnd('/')
    val cleanItemId = itemId.trim()
    if (cleanBase.isEmpty() || cleanItemId.isEmpty()) return null

    val trickplayKey = optCaseInsensitiveKey(itemObj, "Trickplay") ?: return null
    val trickplayObj = itemObj.optJSONObject(trickplayKey) ?: return null
    val allMsKeys = trickplayObj.keys().asSequence().toList()
    if (allMsKeys.isEmpty()) return null

    val cleanMsId = mediaSourceId.trim()
    val candidateMsKeys =
        buildList {
            if (cleanMsId.isNotEmpty()) {
                val exact = allMsKeys.firstOrNull { it == cleanMsId }
                val ci = exact ?: allMsKeys.firstOrNull { it.equals(cleanMsId, ignoreCase = true) }
                if (ci != null) add(ci)
            }
            allMsKeys.forEach { k -> if (k !in this) add(k) }
        }

    for (msKey in candidateMsKeys) {
        val widthsObj = trickplayObj.optJSONObject(msKey) ?: continue
        val entriesByWidth = LinkedHashMap<Int, JellyfinTrickplayEntry>()
        val widthKeys = widthsObj.keys()
        while (widthKeys.hasNext()) {
            val wKey = widthKeys.next()
            val entryObj = widthsObj.optJSONObject(wKey) ?: continue
            val width = optPositiveInt(entryObj, "Width").takeIf { it > 0 } ?: wKey.trim().toIntOrNull() ?: 0
            val height = optPositiveInt(entryObj, "Height")
            val tileWidth = optPositiveInt(entryObj, "TileWidth")
            val tileHeight = optPositiveInt(entryObj, "TileHeight")
            val thumbnailCount = optPositiveInt(entryObj, "ThumbnailCount")
            val intervalMs = optPositiveLong(entryObj, "Interval")
            if (
                width !in 16..2048 ||
                    height !in 16..2048 ||
                    tileWidth !in 1..100 ||
                    tileHeight !in 1..100 ||
                    thumbnailCount <= 0 ||
                    intervalMs <= 0L
            ) {
                continue
            }
            entriesByWidth.putIfAbsent(
                width,
                JellyfinTrickplayEntry(
                    width = width,
                    height = height,
                    tileWidth = tileWidth,
                    tileHeight = tileHeight,
                    thumbnailCount = thumbnailCount,
                    intervalMs = intervalMs,
                ),
            )
        }
        val chosenWidth = selectPreferredTrickplayWidth(entriesByWidth.keys) ?: continue
        val chosen = entriesByWidth[chosenWidth] ?: continue
        val encItemId = encodeUrlComponent(cleanItemId)
        val effectiveMsId = msKey.trim().ifBlank { cleanMsId }
        val template =
            if (effectiveMsId.isNotBlank()) {
                "$cleanBase/Videos/$encItemId/Trickplay/${chosen.width}/{index}.jpg?mediaSourceId=${encodeUrlComponent(effectiveMsId)}"
            } else {
                "$cleanBase/Videos/$encItemId/Trickplay/${chosen.width}/{index}.jpg"
            }
        return SeekPreviewSpec.SpriteGrid(
            tileWidth = chosen.tileWidth,
            tileHeight = chosen.tileHeight,
            cellWidth = chosen.width,
            cellHeight = chosen.height,
            intervalMs = chosen.intervalMs,
            thumbnailCount = chosen.thumbnailCount,
            sheetUrlTemplate = template,
            headers = headers,
        )
    }
    return null
}

/**
 * Source-aware wrapper for Jellyfin Trickplay that enforces same-origin auth header scoping via
 * [SourceInstance.headersForUrl] so credentials never leak to non-source hosts.
 */
fun buildJellyfinTrickplaySpec(
    source: SourceInstance,
    itemId: String,
    mediaSourceId: String,
    itemObj: JSONObject,
    appVersion: String = pureVideoAppVersion,
): SeekPreviewSpec.SpriteGrid? {
    val prelim =
        parseJellyfinTrickplaySpec(
            baseUrl = source.root,
            itemId = itemId,
            mediaSourceId = mediaSourceId,
            itemObj = itemObj,
            headers = emptyMap(),
        ) ?: return null
    val sampleUrl = prelim.sheetUrlTemplate.replace("{index}", "0")
    val scopedHeaders =
        source.headersForUrl(
            targetUrl = runCatching { safe(sampleUrl) }.getOrNull(),
            appVersion = appVersion,
        )
    return prelim.copy(headers = scopedHeaders)
}

/** Resolved sprite sheet URL + pixel crop rectangle for a target playback timestamp. */
data class SpriteFrameLocation(
    val frameIndex: Int,
    val sheetIndex: Int,
    val sheetUrl: String,
    val localIndex: Int,
    val col: Int,
    val row: Int,
    val cropLeftPx: Int,
    val cropTopPx: Int,
    val cropWidthPx: Int,
    val cropHeightPx: Int,
)

/**
 * Pure JVM coordinate lookup supporting:
 * 1. Variable-interval timestamps (`frameTimestampsMs`, e.g. Bilibili `videoshot.index[]`) via binary search.
 * 2. Fixed-interval mode (`intervalMs > 0` & `thumbnailCount > 0`, e.g. Jellyfin Trickplay).
 * 3. Uniform fallback across `durationMs` when `sheetUrls` exist without explicit timestamps/interval.
 */
fun locateSpriteFrame(
    spec: SeekPreviewSpec.SpriteGrid,
    positionMs: Long,
    durationMs: Long = 0L,
): SpriteFrameLocation? {
    if (spec.tileWidth <= 0 || spec.tileHeight <= 0 || spec.cellWidth <= 0 || spec.cellHeight <= 0) {
        return null
    }
    val perSheet = spec.tileWidth.toLong() * spec.tileHeight.toLong()
    if (perSheet <= 0L || perSheet > Int.MAX_VALUE) return null
    val perSheetInt = perSheet.toInt()
    val safePos = positionMs.coerceAtLeast(0L)

    val maxSheetCapacity =
        if (spec.sheetUrls.isNotEmpty()) {
            (spec.sheetUrls.size.toLong() * perSheet).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            Int.MAX_VALUE
        }

    val rawFrameIndex: Int =
        when {
            spec.frameTimestampsMs.isNotEmpty() -> {
                val ts = spec.frameTimestampsMs
                val count = ts.size.coerceAtMost(maxSheetCapacity)
                if (count <= 0) return null
                if (safePos <= ts[0]) {
                    0
                } else {
                    var lo = 0
                    var hi = count - 1
                    while (lo < hi) {
                        val mid = (lo + hi + 1) ushr 1
                        if (ts[mid] <= safePos) lo = mid else hi = mid - 1
                    }
                    lo
                }
            }
            spec.intervalMs > 0L && spec.thumbnailCount > 0 -> {
                val total = spec.thumbnailCount.coerceAtMost(maxSheetCapacity)
                if (total <= 0) return null
                (safePos / spec.intervalMs).coerceIn(0L, (total - 1).toLong()).toInt()
            }
            durationMs > 0L && (spec.thumbnailCount > 0 || spec.sheetUrls.isNotEmpty()) -> {
                val total =
                    (if (spec.thumbnailCount > 0) spec.thumbnailCount else maxSheetCapacity)
                        .coerceAtMost(maxSheetCapacity)
                if (total <= 0) return null
                val frac = (safePos.toDouble() / durationMs.toDouble()).coerceIn(0.0, 1.0)
                (frac * total).toInt().coerceIn(0, total - 1)
            }
            else -> return null
        }

    val sheetIndex = rawFrameIndex / perSheetInt
    val localIndex = rawFrameIndex % perSheetInt
    val col = localIndex % spec.tileWidth
    val row = localIndex / spec.tileWidth

    val sheetUrl =
        when {
            spec.sheetUrls.isNotEmpty() -> spec.sheetUrls.getOrNull(sheetIndex) ?: return null
            spec.sheetUrlTemplate.isNotBlank() ->
                spec.sheetUrlTemplate.replace("{index}", sheetIndex.toString())
            else -> return null
        }
    if (sheetUrl.isBlank()) return null

    return SpriteFrameLocation(
        frameIndex = rawFrameIndex,
        sheetIndex = sheetIndex,
        sheetUrl = sheetUrl,
        localIndex = localIndex,
        col = col,
        row = row,
        cropLeftPx = col * spec.cellWidth,
        cropTopPx = row * spec.cellHeight,
        cropWidthPx = spec.cellWidth,
        cropHeightPx = spec.cellHeight,
    )
}

// ---------------------------------------------------------------------------
// 2. Emby Roku BIF (64-byte Header + Index Binary Search + HTTP Range Loader)
// ---------------------------------------------------------------------------

/** Builds a source-scoped [SeekPreviewSpec.EmbyBif] descriptor for non-live Emby items. */
fun buildEmbyBifSpec(
    source: SourceInstance,
    itemId: String,
    mediaSourceId: String,
    aspectRatio: Float? = null,
    appVersion: String = pureVideoAppVersion,
): SeekPreviewSpec.EmbyBif? {
    val cleanBase = source.root.trim().trimEnd('/')
    val cleanId = itemId.trim()
    if (cleanBase.isEmpty() || cleanId.isEmpty()) return null
    val encId = encodeUrlComponent(cleanId)
    val cleanMsId = mediaSourceId.trim()
    val bifUrl =
        if (cleanMsId.isNotEmpty()) {
            "$cleanBase/Videos/$encId/index.bif?MediaSourceId=${encodeUrlComponent(cleanMsId)}&Width=320"
        } else {
            "$cleanBase/Videos/$encId/index.bif?Width=320"
        }
    val headers =
        source.headersForUrl(
            targetUrl = runCatching { safe(bifUrl) }.getOrNull(),
            appVersion = appVersion,
        )
    return SeekPreviewSpec.EmbyBif(
        bifUrl = bifUrl,
        headers = headers,
        aspectRatio = aspectRatio?.takeIf { it.isFinite() && it > 0.1f },
    )
}

data class BifHeader(
    val version: Long,
    val imageCount: Int,
    val timestampMultiplierMs: Long,
) {
    val indexTableByteSize: Int
        get() = (imageCount + 1) * 8

    val dataStartOffset: Long
        get() = BIF_HEADER_SIZE.toLong() + indexTableByteSize.toLong()
}

data class BifFrameEntry(
    val index: Int,
    val timestampMs: Long,
    val offset: Long,
    val length: Int,
)

class BifDocument(
    val header: BifHeader,
    val entries: List<BifFrameEntry>,
    @Volatile var fullBytes: ByteArray? = null,
) {
    val frameCount: Int
        get() = entries.size

    fun findFrameIndex(positionMs: Long): Int {
        if (entries.isEmpty()) return -1
        val safePos = positionMs.coerceAtLeast(0L)
        if (safePos <= entries[0].timestampMs) return 0
        var lo = 0
        var hi = entries.lastIndex
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (entries[mid].timestampMs <= safePos) lo = mid else hi = mid - 1
        }
        return lo
    }

    fun entryForPosition(positionMs: Long): BifFrameEntry? {
        val idx = findFrameIndex(positionMs)
        return if (idx in entries.indices) entries[idx] else null
    }

    fun sliceFrameBytes(frameIndex: Int): ByteArray? {
        val buf = fullBytes ?: return null
        val entry = entries.getOrNull(frameIndex) ?: return null
        if (entry.length <= 0) return null
        val start = entry.offset
        val end = start + entry.length.toLong()
        if (start < 0L || end > buf.size.toLong()) return null
        return buf.copyOfRange(start.toInt(), end.toInt())
    }
}

internal fun hasBifMagic(bytes: ByteArray, offset: Int = 0): Boolean {
    if (offset < 0 || bytes.size - offset < BIF_MAGIC.size) return false
    for (i in BIF_MAGIC.indices) {
        if (bytes[offset + i] != BIF_MAGIC[i]) return false
    }
    return true
}

internal fun readUInt32LE(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xFFL) or
        ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

/**
 * Parses the official Roku BIF 64-byte (`0x40`) little-endian header:
 * - `0x00..0x07`: Magic `89 42 49 46 0D 0A 1A 0A`
 * - `0x08..0x0B`: Version (`uint32 LE`)
 * - `0x0C..0x0F`: Image Count `N` (`uint32 LE`, guarded to `1..50_000`)
 * - `0x10..0x13`: Timestamp Multiplier ms (`uint32 LE`, defaults to `1000` when `0`)
 * - `0x14..0x3F`: 44 reserved bytes
 */
fun parseBifHeader(headerBytes: ByteArray): BifHeader? {
    if (headerBytes.size < BIF_HEADER_SIZE) return null
    if (!hasBifMagic(headerBytes, 0)) return null
    val version = readUInt32LE(headerBytes, 8)
    val countRaw = readUInt32LE(headerBytes, 12)
    if (countRaw <= 0L || countRaw > MAX_BIF_IMAGE_COUNT.toLong()) return null
    val rawMul = readUInt32LE(headerBytes, 16)
    val multiplierMs = if (rawMul == 0L) 1000L else rawMul
    return BifHeader(
        version = version,
        imageCount = countRaw.toInt(),
        timestampMultiplierMs = multiplierMs,
    )
}

/**
 * Parses the `(N + 1) * 8` byte index table starting at `0x40` and validates every frame offset
 * against [BifHeader.dataStartOffset], [knownFileSize], and [MAX_BIF_SINGLE_FRAME_BYTES].
 */
fun parseBifIndex(
    header: BifHeader,
    indexBytes: ByteArray,
    knownFileSize: Long = -1L,
): BifDocument? {
    val needed = header.indexTableByteSize
    if (indexBytes.size < needed) return null

    val sentinelPos = header.imageCount * 8
    val sentinelTs = readUInt32LE(indexBytes, sentinelPos)
    val sentinelOff = readUInt32LE(indexBytes, sentinelPos + 4)
    if (sentinelTs != BIF_SENTINEL_TIMESTAMP) return null
    val dataStart = header.dataStartOffset
    if (sentinelOff < dataStart) return null
    if (knownFileSize > 0L && sentinelOff > knownFileSize) return null

    val entries = ArrayList<BifFrameEntry>(header.imageCount)
    var prevTs = -1L
    for (i in 0 until header.imageCount) {
        val pos = i * 8
        val rawTs = readUInt32LE(indexBytes, pos)
        if (rawTs == BIF_SENTINEL_TIMESTAMP) return null
        if (prevTs >= 0L && rawTs < prevTs) return null
        prevTs = rawTs

        val startOff = readUInt32LE(indexBytes, pos + 4)
        val endOff = readUInt32LE(indexBytes, pos + 12)
        if (startOff < dataStart || endOff <= startOff) return null
        val len = endOff - startOff
        if (len > MAX_BIF_SINGLE_FRAME_BYTES.toLong()) return null
        if (knownFileSize > 0L && endOff > knownFileSize) return null

        val tsMs =
            if (rawTs > Long.MAX_VALUE / header.timestampMultiplierMs) Long.MAX_VALUE
            else rawTs * header.timestampMultiplierMs
        entries +=
            BifFrameEntry(
                index = i,
                timestampMs = tsMs,
                offset = startOff,
                length = len.toInt(),
            )
    }
    return BifDocument(header = header, entries = entries, fullBytes = null)
}

/** Parses a complete in-memory BIF file (`<= 12 MiB`) and retains the byte array for zero-HTTP slicing. */
fun parseFullBif(bytes: ByteArray): BifDocument? {
    if (bytes.size < BIF_HEADER_SIZE || bytes.size > MAX_BIF_FULL_FILE_BYTES) return null
    val header = parseBifHeader(bytes) ?: return null
    val idxEnd = BIF_HEADER_SIZE + header.indexTableByteSize
    if (idxEnd > bytes.size) return null
    val indexSlice = bytes.copyOfRange(BIF_HEADER_SIZE, idxEnd)
    val doc = parseBifIndex(header, indexSlice, knownFileSize = bytes.size.toLong()) ?: return null
    doc.fullBytes = bytes
    return doc
}

internal fun parseContentRangeTotalLength(contentRange: String?): Long {
    if (contentRange.isNullOrBlank()) return -1L
    val m = CONTENT_RANGE_TOTAL_REGEX.find(contentRange) ?: return -1L
    return m.groupValues[1].toLongOrNull() ?: -1L
}

internal fun readBoundedBytes(
    input: InputStream,
    maxBytes: Int,
    requireBifMagic: Boolean = false,
): ByteArray? {
    val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
    val buf = ByteArray(16 * 1024)
    var total = 0
    var magicChecked = !requireBifMagic
    while (true) {
        val n = input.read(buf)
        if (n <= 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
        if (!magicChecked && out.size() >= BIF_MAGIC.size) {
            if (!hasBifMagic(out.toByteArray(), 0)) return null
            magicChecked = true
        }
    }
    val result = out.toByteArray()
    if (!magicChecked && !hasBifMagic(result, 0)) return null
    return result
}

private fun buildScopedPreviewRequest(
    targetUrl: String,
    headers: Map<String, String>,
    allowedOrigin: HttpUrl?,
    rangeHeader: String? = null,
): Request? {
    val parsed = runCatching { safe(targetUrl) }.getOrNull() ?: return null
    val allowSensitive = allowedOrigin == null || parsed.same(allowedOrigin)
    val b = Request.Builder().url(parsed).get()
    headers.forEach { (k, v) ->
        if (k.isBlank() || v.isBlank()) return@forEach
        if (!allowSensitive && isSensitiveAuthHeader(k)) return@forEach
        b.header(k, v)
    }
    if (!rangeHeader.isNullOrBlank()) {
        b.header("Range", rangeHeader)
    }
    return b.build()
}

/**
 * Pure JVM low-bandwidth HTTP loader for Emby `.bif` archives:
 * 1. Probes bytes `0-63` via HTTP `Range` to parse the 64-byte header, then fetches `64..` index table.
 * 2. If server replies `200 OK` (Range ignored), reads up to `12 MiB` with early magic check and
 *    caches `fullBytes` in memory (rejects `> 12 MiB` safely to prevent OOM).
 * 3. Fetches individual JPEG frames via `Range` (or slices from `fullBytes` when in 200-fallback mode).
 * 4. Marks `trackKey` unavailable on 404 / non-BIF / corrupt / oversized responses so no further
 *    requests are sent for that track.
 */
class BifRemoteLoader(
    private val httpClient: OkHttpClient = seekPreviewHttpClient,
) {
    fun loadDocument(
        spec: SeekPreviewSpec.EmbyBif,
        trackKey: String,
    ): BifDocument? {
        if (isSeekPreviewUnavailable(trackKey)) return null
        val origin = spec.bifUrl.toHttpUrlOrNull() ?: return null

        // Step 1: Probe 64-byte header via Range
        val headerReq =
            buildScopedPreviewRequest(
                targetUrl = spec.bifUrl,
                headers = spec.headers,
                allowedOrigin = origin,
                rangeHeader = "bytes=0-${BIF_HEADER_SIZE - 1}",
            ) ?: return null

        val headerOutcome: Pair<BifHeader?, BifDocument?> =
            try {
                httpClient.newCall(headerReq).execute().use { res ->
                    when (res.code) {
                        404,
                        403,
                        410,
                        416 -> {
                            markSeekPreviewUnavailable(trackKey)
                            return null
                        }
                        206 -> {
                            val totalLen = parseContentRangeTotalLength(res.header("Content-Range"))
                            val bodyStream = res.body?.byteStream() ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            val headerBytes =
                                readBoundedBytes(bodyStream, BIF_HEADER_SIZE * 2, requireBifMagic = true)
                                    ?: run {
                                        markSeekPreviewUnavailable(trackKey)
                                        return null
                                    }
                            val hdr = parseBifHeader(headerBytes) ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            if (totalLen > 0L && totalLen < hdr.dataStartOffset) {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            hdr to null
                        }
                        200 -> {
                            val cl = res.body?.contentLength() ?: -1L
                            if (cl > MAX_BIF_FULL_FILE_BYTES.toLong()) {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            val bodyStream = res.body?.byteStream() ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            val allBytes =
                                readBoundedBytes(
                                    bodyStream,
                                    MAX_BIF_FULL_FILE_BYTES,
                                    requireBifMagic = true,
                                ) ?: run {
                                    markSeekPreviewUnavailable(trackKey)
                                    return null
                                }
                            val doc = parseFullBif(allBytes) ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                            null to doc
                        }
                        else -> return null
                    }
                }
            } catch (_: Exception) {
                return null
            }

        headerOutcome.second?.let { return it }
        val header = headerOutcome.first ?: return null

        // Step 2: Fetch index table bytes `64 .. 64 + (N+1)*8 - 1`
        val indexStart = BIF_HEADER_SIZE.toLong()
        val indexEnd = indexStart + header.indexTableByteSize.toLong() - 1L
        val indexReq =
            buildScopedPreviewRequest(
                targetUrl = spec.bifUrl,
                headers = spec.headers,
                allowedOrigin = origin,
                rangeHeader = "bytes=$indexStart-$indexEnd",
            ) ?: return null

        return try {
            httpClient.newCall(indexReq).execute().use { res ->
                when (res.code) {
                    404,
                    403,
                    410,
                    416 -> {
                        markSeekPreviewUnavailable(trackKey)
                        null
                    }
                    206 -> {
                        val totalLen = parseContentRangeTotalLength(res.header("Content-Range"))
                        val bodyStream = res.body?.byteStream() ?: run {
                            markSeekPreviewUnavailable(trackKey)
                            return null
                        }
                        val idxBytes =
                            readBoundedBytes(bodyStream, header.indexTableByteSize + 64) ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                        parseBifIndex(header, idxBytes, knownFileSize = totalLen).also { parsed ->
                            if (parsed == null) markSeekPreviewUnavailable(trackKey)
                        }
                    }
                    200 -> {
                        val cl = res.body?.contentLength() ?: -1L
                        if (cl > MAX_BIF_FULL_FILE_BYTES.toLong()) {
                            markSeekPreviewUnavailable(trackKey)
                            return null
                        }
                        val bodyStream = res.body?.byteStream() ?: run {
                            markSeekPreviewUnavailable(trackKey)
                            return null
                        }
                        val allBytes =
                            readBoundedBytes(
                                bodyStream,
                                MAX_BIF_FULL_FILE_BYTES,
                                requireBifMagic = true,
                            ) ?: run {
                                markSeekPreviewUnavailable(trackKey)
                                return null
                            }
                        parseFullBif(allBytes).also { parsed ->
                            if (parsed == null) markSeekPreviewUnavailable(trackKey)
                        }
                    }
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun loadFrameJpeg(
        spec: SeekPreviewSpec.EmbyBif,
        doc: BifDocument,
        frameIndex: Int,
        trackKey: String,
    ): ByteArray? {
        val entry = doc.entries.getOrNull(frameIndex) ?: return null
        if (entry.length <= 0 || entry.length > MAX_BIF_SINGLE_FRAME_BYTES) return null

        // Fast path: full BIF already cached from a 200 OK server fallback
        doc.sliceFrameBytes(frameIndex)?.let { return it }

        val origin = spec.bifUrl.toHttpUrlOrNull() ?: return null
        val endInclusive = entry.offset + entry.length.toLong() - 1L
        val req =
            buildScopedPreviewRequest(
                targetUrl = spec.bifUrl,
                headers = spec.headers,
                allowedOrigin = origin,
                rangeHeader = "bytes=${entry.offset}-$endInclusive",
            ) ?: return null

        return try {
            httpClient.newCall(req).execute().use { res ->
                when (res.code) {
                    206 -> {
                        val stream = res.body?.byteStream() ?: return null
                        val bytes = readBoundedBytes(stream, MAX_BIF_SINGLE_FRAME_BYTES) ?: return null
                        bytes.takeIf { it.isNotEmpty() }
                    }
                    200 -> {
                        val cl = res.body?.contentLength() ?: -1L
                        if (cl > MAX_BIF_FULL_FILE_BYTES.toLong()) return null
                        val stream = res.body?.byteStream() ?: return null
                        val allBytes =
                            readBoundedBytes(stream, MAX_BIF_FULL_FILE_BYTES, requireBifMagic = true)
                                ?: return null
                        doc.fullBytes = allBytes
                        doc.sliceFrameBytes(frameIndex)
                    }
                    404,
                    410 -> {
                        markSeekPreviewUnavailable(trackKey)
                        null
                    }
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}

// ---------------------------------------------------------------------------
// 3. Bilibili `videoshot` Metadata Builder, Parser & Async Fetcher
// ---------------------------------------------------------------------------

/** Builds a lightweight Bilibili videoshot handle (zero network call during stream resolution). */
fun buildBiliVideoshotSpec(
    bvid: String = "",
    aid: Long = 0L,
    cid: Long = 0L,
): SeekPreviewSpec.BiliVideoshot? {
    val cleanBvid = bvid.trim().takeIf { it.startsWith("BV", ignoreCase = true) }.orEmpty()
    val safeAid = aid.coerceAtLeast(0L)
    val safeCid = cid.coerceAtLeast(0L)
    if (safeCid <= 0L || (cleanBvid.isEmpty() && safeAid <= 0L)) return null
    return SeekPreviewSpec.BiliVideoshot(
        bvid = cleanBvid,
        aid = safeAid,
        cid = safeCid,
    )
}

fun buildBiliVideoshotRequestUrl(
    spec: SeekPreviewSpec.BiliVideoshot,
    apiBaseUrl: String = BILI_VIDEOSHOT_API_URL,
): String? {
    val cleanBase = apiBaseUrl.trim().trimEnd('?')
    if (cleanBase.isEmpty() || spec.cid <= 0L) return null
    val idParam =
        when {
            spec.bvid.isNotBlank() -> "bvid=${encodeUrlComponent(spec.bvid.trim())}"
            spec.aid > 0L -> "aid=${spec.aid}"
            else -> return null
        }
    return "$cleanBase?$idParam&cid=${spec.cid}&index=1"
}

fun normalizeVideoshotImageUrl(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return when {
        trimmed.startsWith("//") -> "https:$trimmed"
        trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) -> trimmed
        else -> ""
    }
}

/**
 * Pure JVM parser for Bilibili `GET /x/player/videoshot?bvid=...&cid=...&index=1`.
 * - Normalizes protocol-relative `//...` sprite URLs to `https://...`.
 * - Fixes Bilibili's empirical leading double-zero sentinel `[0, 0, 5, 11, ...]` by dropping the
 *   leading sentinel when `index.size >= 2 && index[0] == 0 && index[1] == 0`.
 * - Supports empty `index[]` fallback mapped uniformly across `durationMs`.
 * - Attaches `Referer: https://www.bilibili.com/` and desktop `User-Agent` to prevent CDN 403.
 */
fun parseBiliVideoshotResponse(
    rawJson: String,
    durationMs: Long = 0L,
): SeekPreviewSpec.SpriteGrid? {
    val trimmed = rawJson.trim()
    if (!trimmed.startsWith("{")) return null
    val root = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
    if (root.optInt("code", -1) != 0) return null
    val data = root.optJSONObject("data") ?: return null

    val tileWidth = data.optInt("img_x_len", 0)
    val tileHeight = data.optInt("img_y_len", 0)
    val cellWidth = data.optInt("img_x_size", 0)
    val cellHeight = data.optInt("img_y_size", 0)
    if (
        tileWidth !in 1..100 ||
            tileHeight !in 1..100 ||
            cellWidth !in 16..2048 ||
            cellHeight !in 16..2048
    ) {
        return null
    }

    val imagesArr = data.optJSONArray("image") ?: return null
    val sheetUrls = ArrayList<String>(imagesArr.length())
    for (i in 0 until imagesArr.length()) {
        val rawUrl = imagesArr.optString(i, "")
        val normalized = normalizeVideoshotImageUrl(rawUrl)
        if (normalized.isNotEmpty()) sheetUrls += normalized
    }
    if (sheetUrls.isEmpty()) return null

    val maxCapacity =
        (sheetUrls.size.toLong() * tileWidth.toLong() * tileHeight.toLong())
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

    val rawIndexSec = ArrayList<Long>()
    val indexArr = data.optJSONArray("index")
    if (indexArr != null) {
        for (i in 0 until indexArr.length()) {
            val sec = indexArr.optLong(i, -1L)
            if (sec >= 0L) rawIndexSec += sec
        }
    }

    val cleanedIndexSec =
        if (rawIndexSec.size >= 2 && rawIndexSec[0] == 0L && rawIndexSec[1] == 0L) {
            rawIndexSec.drop(1)
        } else {
            rawIndexSec
        }

    val timestampsMs =
        if (cleanedIndexSec.isNotEmpty()) {
            cleanedIndexSec.take(maxCapacity).map { sec -> sec * 1000L }
        } else {
            emptyList()
        }

    val thumbnailCount =
        if (timestampsMs.isNotEmpty()) timestampsMs.size else maxCapacity
    val fallbackIntervalMs =
        if (timestampsMs.isEmpty() && durationMs > 0L && thumbnailCount > 0) {
            (durationMs / thumbnailCount.toLong()).coerceAtLeast(1L)
        } else {
            0L
        }

    return SeekPreviewSpec.SpriteGrid(
        tileWidth = tileWidth,
        tileHeight = tileHeight,
        cellWidth = cellWidth,
        cellHeight = cellHeight,
        intervalMs = fallbackIntervalMs,
        thumbnailCount = thumbnailCount,
        frameTimestampsMs = timestampsMs,
        sheetUrls = sheetUrls,
        headers =
            mapOf(
                "Referer" to BILI_HOME,
                "User-Agent" to BILI_USER_AGENT,
            ),
    )
}

/**
 * Pure JVM HTTP fetcher resolving [SeekPreviewSpec.BiliVideoshot] into [SeekPreviewSpec.SpriteGrid]
 * using the isolated short-timeout client with zero sensitive credentials.
 */
fun fetchBiliVideoshotGrid(
    spec: SeekPreviewSpec.BiliVideoshot,
    trackKey: String,
    durationMs: Long = 0L,
    apiBaseUrl: String = BILI_VIDEOSHOT_API_URL,
    httpClient: OkHttpClient = seekPreviewHttpClient,
): SeekPreviewSpec.SpriteGrid? {
    if (isSeekPreviewUnavailable(trackKey)) return null
    val requestUrl = buildBiliVideoshotRequestUrl(spec, apiBaseUrl) ?: return null
    val req =
        Request.Builder()
            .url(safe(requestUrl))
            .get()
            .header("Referer", BILI_HOME)
            .header("User-Agent", BILI_USER_AGENT)
            .build()
    return try {
        httpClient.newCall(req).execute().use { res ->
            if (res.code == 404 || res.code == 403 || res.code == 412) {
                markSeekPreviewUnavailable(trackKey)
                return null
            }
            if (!res.isSuccessful) return null
            val body = res.body?.string().orEmpty()
            val parsed = parseBiliVideoshotResponse(body, durationMs = durationMs)
            if (parsed == null) {
                markSeekPreviewUnavailable(trackKey)
            }
            parsed
        }
    } catch (_: Exception) {
        null
    }
}

// ---------------------------------------------------------------------------
// 4. Bounded LRU Async Frame Session (`SeekPreviewSession`)
// ---------------------------------------------------------------------------

data class SeekPreviewFrame(
    val image: ImageBitmap,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val timestampMs: Long,
) {
    val aspectRatio: Float
        get() =
            if (pixelWidth > 0 && pixelHeight > 0) pixelWidth.toFloat() / pixelHeight.toFloat()
            else 16f / 9f
}

private fun decodeRgb565Bitmap(bytes: ByteArray): Bitmap? {
    if (bytes.isEmpty()) return null
    return runCatching {
        val opts =
            BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.RGB_565
            }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()
}

private fun cropSheetToFrame(sheet: Bitmap, loc: SpriteFrameLocation): SeekPreviewFrame? {
    if (sheet.isRecycled || sheet.width <= 0 || sheet.height <= 0) return null
    val left = loc.cropLeftPx.coerceIn(0, sheet.width - 1)
    val top = loc.cropTopPx.coerceIn(0, sheet.height - 1)
    val w = loc.cropWidthPx.coerceAtMost(sheet.width - left)
    val h = loc.cropHeightPx.coerceAtMost(sheet.height - top)
    if (w <= 0 || h <= 0) return null
    return runCatching {
        val cropped = Bitmap.createBitmap(sheet, left, top, w, h)
        SeekPreviewFrame(
            image = cropped.asImageBitmap(),
            pixelWidth = cropped.width,
            pixelHeight = cropped.height,
            timestampMs = 0L,
        )
    }.getOrNull()
}

/**
 * Quantizes continuous 60–90Hz scrub timestamps into a discrete preview cell key so smooth drags
 * only trigger work when crossing into a new thumbnail cell (or coarse 1-second bucket before
 * async metadata finishes loading), eliminating `collectLatest` debounce starvation.
 */
internal fun resolveSeekPreviewRequestKey(
    posMs: Long,
    spriteGrid: SeekPreviewSpec.SpriteGrid?,
    bifDoc: BifDocument?,
    durationMs: Long,
): String {
    val safePos = posMs.coerceAtLeast(0L)
    if (spriteGrid != null) {
        val loc = locateSpriteFrame(spriteGrid, safePos, durationMs.coerceAtLeast(0L))
        if (loc != null) return "sp:${loc.sheetIndex}:${loc.col}:${loc.row}"
    }
    if (bifDoc != null) {
        val idx = bifDoc.findFrameIndex(safePos)
        if (idx >= 0) return "bif:$idx"
    }
    return "ms:${safePos / 1_000L}"
}

private data class PendingSeekPreviewRequest(
    val key: String,
    val posMs: Long,
)

/**
 * Playback-scoped asynchronous seekbar preview controller bound to a single `trackKey`:
 * - Zero startup blocking: Bilibili `videoshot` metadata and Emby `.bif` headers/index load
 *   asynchronously in the background (with single-flight deduplication if user scrubs early).
 * - Bounded memory: at most [SEEK_PREVIEW_SPRITE_CACHE_MAX] (`4`) `RGB_565` sprite sheets and
 *   [SEEK_PREVIEW_FRAME_CACHE_MAX] (`24`) cropped `ImageBitmap` frames.
 * - Starvation-free continuous-drag scrubbing: quantizes 60–90Hz updates by discrete preview cell
 *   and launches shared sprite-sheet fetches detached on `scope` (never cancelled mid-drag), while
 *   retaining the previous frame until the newest frame decodes (zero flicker, zero main-thread
 *   decoding), and cancels immediately on [close].
 */
class SeekPreviewSession(
    private val trackKey: String,
    private val initialSpec: SeekPreviewSpec,
    private val durationMsProvider: () -> Long,
    private val httpClient: OkHttpClient = seekPreviewHttpClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val bifLoader = BifRemoteLoader(httpClient)
    private val requestedTargetFlow = MutableStateFlow<PendingSeekPreviewRequest?>(null)
    private val _currentFrame = MutableStateFlow<SeekPreviewFrame?>(null)
    val currentFrame: StateFlow<SeekPreviewFrame?> = _currentFrame.asStateFlow()

    @Volatile private var closed = false
    @Volatile private var resolvedSpriteGrid: SeekPreviewSpec.SpriteGrid? =
        initialSpec as? SeekPreviewSpec.SpriteGrid
    @Volatile private var resolvedBifDoc: BifDocument? = null

    private val prepLock = Any()
    private var biliResolveDeferred: Deferred<SeekPreviewSpec.SpriteGrid?>? = null
    private var bifDocDeferred: Deferred<BifDocument?>? = null

    private val inFlightSheets = ConcurrentHashMap<String, Deferred<Bitmap?>>()

    private val spriteCacheLock = Any()
    private val spriteSheetCache =
        object : LinkedHashMap<String, Bitmap>(SEEK_PREVIEW_SPRITE_CACHE_MAX + 2, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
                size > SEEK_PREVIEW_SPRITE_CACHE_MAX
        }

    private val frameCacheLock = Any()
    private val frameCache =
        object : LinkedHashMap<String, SeekPreviewFrame>(SEEK_PREVIEW_FRAME_CACHE_MAX + 4, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, SeekPreviewFrame>?,
            ): Boolean = size > SEEK_PREVIEW_FRAME_CACHE_MAX
        }

    init {
        scope.launch {
            requestedTargetFlow
                .distinctUntilChanged { a, b -> a?.key == b?.key }
                .collectLatest { req ->
                    if (closed || req == null || req.posMs < 0L) {
                        _currentFrame.value = null
                        return@collectLatest
                    }
                    if (isSeekPreviewUnavailable(trackKey)) {
                        _currentFrame.value = null
                        return@collectLatest
                    }
                    val posMs = req.posMs

                    // 1. Instant 0ms check if frame is already in the 24-frame LRU cache
                    val fastCached = lookupCachedFrame(posMs)
                    if (fastCached != null) {
                        _currentFrame.value = fastCached.copy(timestampMs = posMs)
                        return@collectLatest
                    }

                    // 2. If sprite sheet is already cached, crop immediately (0ms debounce) on Default
                    val instantCrop = tryCropFromCachedSheet(posMs)
                    if (instantCrop != null) {
                        _currentFrame.value = instantCrop.copy(timestampMs = posMs)
                        return@collectLatest
                    }

                    // 3. Only apply light debounce to per-frame Emby BIF HTTP Range fetches.
                    // Shared sprite sheets (Jellyfin Trickplay / Bilibili videoshot) deduplicate
                    // via detached `inFlightSheets` on `scope`, so starting immediately prevents
                    // continuous 60-90Hz drag starvation.
                    val needsPerFrameDebounce =
                        initialSpec is SeekPreviewSpec.EmbyBif && resolvedBifDoc?.fullBytes == null
                    if (needsPerFrameDebounce) {
                        delay(SEEK_PREVIEW_NETWORK_DEBOUNCE_MS)
                        ensureActive()
                    }
                    val loaded = loadFrameAt(posMs)
                    ensureActive()
                    if (loaded != null && !closed && requestedTargetFlow.value != null) {
                        _currentFrame.value = loaded.copy(timestampMs = posMs)
                    }
                }
        }
    }

    /**
     * Kicks off lightweight background metadata preparation (Bilibili `videoshot` JSON or Emby
     * `.bif` 64-byte header + index table) after a short delay so initial playback startup has
     * zero network contention.
     */
    fun startBackgroundPrepare() {
        if (closed || isSeekPreviewUnavailable(trackKey)) return
        when (initialSpec) {
            is SeekPreviewSpec.BiliVideoshot -> {
                scope.launch {
                    delay(SEEK_PREVIEW_BACKGROUND_PREPARE_DELAY_MS)
                    if (!closed && !isSeekPreviewUnavailable(trackKey)) {
                        ensureBiliSpriteGrid()
                    }
                }
            }
            is SeekPreviewSpec.EmbyBif -> {
                scope.launch {
                    delay(SEEK_PREVIEW_BACKGROUND_PREPARE_DELAY_MS)
                    if (!closed && !isSeekPreviewUnavailable(trackKey)) {
                        ensureBifDocument(initialSpec)
                    }
                }
            }
            is SeekPreviewSpec.SpriteGrid -> Unit
        }
    }

    fun requestPosition(positionMs: Long?) {
        if (closed) return
        if (positionMs == null) {
            requestedTargetFlow.value = null
            _currentFrame.value = null
            return
        }
        val clamped = positionMs.coerceAtLeast(0L)
        val dur = durationMsProvider().coerceAtLeast(0L)

        // Proactively start metadata/sheet fetch detached from `collectLatest` so rapid continuous
        // drags across multiple cells never starve the first metadata or sprite-sheet download.
        if (!isSeekPreviewUnavailable(trackKey)) {
            when (val spec = initialSpec) {
                is SeekPreviewSpec.BiliVideoshot -> {
                    if (resolvedSpriteGrid == null) getOrStartBiliResolveDeferred()
                }
                is SeekPreviewSpec.EmbyBif -> {
                    if (resolvedBifDoc == null) getOrStartBifDocDeferred(spec)
                }
                is SeekPreviewSpec.SpriteGrid -> Unit
            }
            resolvedSpriteGrid?.let { grid ->
                locateSpriteFrame(grid, clamped, dur)?.let { loc ->
                    if (synchronized(spriteCacheLock) { spriteSheetCache[loc.sheetUrl] } == null) {
                        getOrStartSheetFetchDeferred(loc.sheetUrl, grid.headers)
                    }
                }
            }
        }

        // Synchronous hot-hit update so cached frames track drags at 90Hz with zero coroutine hop
        lookupCachedFrame(clamped)?.let { hit ->
            _currentFrame.value = hit.copy(timestampMs = clamped)
        }
        val key = resolveSeekPreviewRequestKey(clamped, resolvedSpriteGrid, resolvedBifDoc, dur)
        requestedTargetFlow.value = PendingSeekPreviewRequest(key = key, posMs = clamped)
    }

    private fun lookupCachedFrame(posMs: Long): SeekPreviewFrame? {
        val dur = durationMsProvider().coerceAtLeast(0L)
        val sprite = resolvedSpriteGrid
        if (sprite != null) {
            val loc = locateSpriteFrame(sprite, posMs, dur) ?: return null
            val key = "sp:${loc.sheetIndex}:${loc.col}:${loc.row}"
            return synchronized(frameCacheLock) { frameCache[key] }
        }
        val bif = resolvedBifDoc
        if (bif != null) {
            val idx = bif.findFrameIndex(posMs)
            if (idx < 0) return null
            val key = "bif:$idx"
            return synchronized(frameCacheLock) { frameCache[key] }
        }
        return null
    }

    private suspend fun tryCropFromCachedSheet(posMs: Long): SeekPreviewFrame? {
        val sprite = resolvedSpriteGrid ?: return null
        val loc = locateSpriteFrame(sprite, posMs, durationMsProvider().coerceAtLeast(0L)) ?: return null
        val sheet = synchronized(spriteCacheLock) { spriteSheetCache[loc.sheetUrl] } ?: return null
        val frame = withContext(Dispatchers.Default) { cropSheetToFrame(sheet, loc) } ?: return null
        val key = "sp:${loc.sheetIndex}:${loc.col}:${loc.row}"
        synchronized(frameCacheLock) { frameCache[key] = frame }
        return frame
    }

    private suspend fun loadFrameAt(posMs: Long): SeekPreviewFrame? {
        val dur = durationMsProvider().coerceAtLeast(0L)
        return when (initialSpec) {
            is SeekPreviewSpec.SpriteGrid -> loadSpriteFrame(initialSpec, posMs, dur)
            is SeekPreviewSpec.BiliVideoshot -> {
                val grid = ensureBiliSpriteGrid() ?: return null
                loadSpriteFrame(grid, posMs, dur)
            }
            is SeekPreviewSpec.EmbyBif -> loadBifFrame(initialSpec, posMs)
        }
    }

    private fun getOrStartBiliResolveDeferred(): Deferred<SeekPreviewSpec.SpriteGrid?>? {
        val spec = initialSpec as? SeekPreviewSpec.BiliVideoshot ?: return null
        if (closed || isSeekPreviewUnavailable(trackKey)) return null
        return synchronized(prepLock) {
            biliResolveDeferred ?: scope.async(Dispatchers.IO) {
                fetchBiliVideoshotGrid(
                    spec = spec,
                    trackKey = trackKey,
                    durationMs = durationMsProvider().coerceAtLeast(0L),
                    httpClient = httpClient,
                ).also { grid ->
                    if (grid != null) resolvedSpriteGrid = grid
                }
            }.also { biliResolveDeferred = it }
        }
    }

    private suspend fun ensureBiliSpriteGrid(): SeekPreviewSpec.SpriteGrid? {
        resolvedSpriteGrid?.let { return it }
        val deferred = getOrStartBiliResolveDeferred() ?: return null
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun getOrStartBifDocDeferred(spec: SeekPreviewSpec.EmbyBif): Deferred<BifDocument?>? {
        if (closed || isSeekPreviewUnavailable(trackKey)) return null
        return synchronized(prepLock) {
            bifDocDeferred ?: scope.async(Dispatchers.IO) {
                bifLoader.loadDocument(spec, trackKey).also { doc ->
                    if (doc != null) resolvedBifDoc = doc
                }
            }.also { bifDocDeferred = it }
        }
    }

    private suspend fun ensureBifDocument(spec: SeekPreviewSpec.EmbyBif): BifDocument? {
        resolvedBifDoc?.let { return it }
        val deferred = getOrStartBifDocDeferred(spec) ?: return null
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun loadSpriteFrame(
        grid: SeekPreviewSpec.SpriteGrid,
        posMs: Long,
        durationMs: Long,
    ): SeekPreviewFrame? {
        val loc = locateSpriteFrame(grid, posMs, durationMs) ?: return null
        val frameKey = "sp:${loc.sheetIndex}:${loc.col}:${loc.row}"
        synchronized(frameCacheLock) { frameCache[frameKey] }?.let { return it }

        val sheet = fetchSpriteSheet(loc.sheetUrl, grid.headers) ?: return null
        val frame = withContext(Dispatchers.Default) { cropSheetToFrame(sheet, loc) } ?: return null
        synchronized(frameCacheLock) { frameCache[frameKey] = frame }
        return frame
    }

    private fun getOrStartSheetFetchDeferred(
        sheetUrl: String,
        headers: Map<String, String>,
    ): Deferred<Bitmap?>? {
        if (closed) return null
        val origin = sheetUrl.toHttpUrlOrNull() ?: return null
        return inFlightSheets.computeIfAbsent(sheetUrl) {
            scope.async(Dispatchers.IO) {
                try {
                    val req =
                        buildScopedPreviewRequest(
                            targetUrl = sheetUrl,
                            headers = headers,
                            allowedOrigin = origin,
                        ) ?: return@async null
                    val bytes =
                        httpClient.newCall(req).execute().use { res ->
                            if (!res.isSuccessful) return@use null
                            val cl = res.body?.contentLength() ?: -1L
                            if (cl > MAX_SPRITE_SHEET_BYTES.toLong()) return@use null
                            val stream = res.body?.byteStream() ?: return@use null
                            readBoundedBytes(stream, MAX_SPRITE_SHEET_BYTES)
                        } ?: return@async null
                    val bmp = decodeRgb565Bitmap(bytes) ?: return@async null
                    if (!closed) {
                        synchronized(spriteCacheLock) { spriteSheetCache[sheetUrl] = bmp }
                    }
                    bmp
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                } finally {
                    inFlightSheets.remove(sheetUrl)
                }
            }
        }
    }

    private suspend fun fetchSpriteSheet(
        sheetUrl: String,
        headers: Map<String, String>,
    ): Bitmap? {
        synchronized(spriteCacheLock) { spriteSheetCache[sheetUrl] }?.let { return it }
        val deferred = getOrStartSheetFetchDeferred(sheetUrl, headers) ?: return null
        return try {
            deferred.await()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun loadBifFrame(
        spec: SeekPreviewSpec.EmbyBif,
        posMs: Long,
    ): SeekPreviewFrame? {
        val doc = ensureBifDocument(spec) ?: return null
        val frameIndex = doc.findFrameIndex(posMs)
        if (frameIndex < 0) return null
        val frameKey = "bif:$frameIndex"
        synchronized(frameCacheLock) { frameCache[frameKey] }?.let { return it }

        val jpegBytes =
            withContext(Dispatchers.IO) {
                bifLoader.loadFrameJpeg(spec, doc, frameIndex, trackKey)
            } ?: return null
        val frame =
            withContext(Dispatchers.Default) {
                val bmp = decodeRgb565Bitmap(jpegBytes) ?: return@withContext null
                SeekPreviewFrame(
                    image = bmp.asImageBitmap(),
                    pixelWidth = bmp.width,
                    pixelHeight = bmp.height,
                    timestampMs = posMs,
                )
            } ?: return null
        synchronized(frameCacheLock) { frameCache[frameKey] = frame }
        return frame
    }

    fun close() {
        closed = true
        requestedTargetFlow.value = null
        _currentFrame.value = null
        scope.cancel()
        inFlightSheets.clear()
        synchronized(spriteCacheLock) { spriteSheetCache.clear() }
        synchronized(frameCacheLock) { frameCache.clear() }
        resolvedBifDoc?.fullBytes = null
        resolvedBifDoc = null
    }
}

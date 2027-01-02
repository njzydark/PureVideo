package dev.njzy.purevideo.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.media3.datasource.*
import dev.njzy.puremvc.MvcBlockSource
import dev.njzy.puremvc.MvcDiscEngine
import dev.njzy.puremvc.MvcStreamLayout
import dev.njzy.puremvc.MvcTitleInfo
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.Failure
import java.io.*
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import probe.AuthReader

fun mapMvcTitles(raw: List<MvcTitleInfo>): List<Title> =
    raw.map { t ->
            val layoutLabel =
                when (t.layout) {
                    MvcStreamLayout.SSIF_INTERLEAVED -> "SSIF"
                    MvcStreamLayout.DUAL_M2TS -> "Dual-M2TS"
                    MvcStreamLayout.BASE_ONLY_2D -> "2D"
                    else -> ""
                }
            val audioList =
                t.audioTracks.map { DiscTrack(it.pid, it.codingType, it.language, it.codecLabel) }
            val pgsList =
                t.pgsTracks.map { DiscTrack(it.pid, it.codingType, it.language, it.codecLabel) }
            val trackSummary =
                (audioList.map { "${it.codecLabel} ${it.language}" } +
                        pgsList.map { "PGS ${it.language}" })
                    .joinToString(" ")
            Title(
                index = t.titleIndex,
                id = "%05d".format(t.playlistId),
                duration = t.durationMs,
                main = t.isMainTitle,
                stereo =
                    t.is3d &&
                        (t.layout == MvcStreamLayout.SSIF_INTERLEAVED ||
                            t.layout == MvcStreamLayout.DUAL_M2TS),
                chapters = t.chapters.mapIndexed { i, c -> Chapter("第 ${i + 1} 章", c.startMs) },
                tracks = trackSummary,
                ssif = t.layout == MvcStreamLayout.SSIF_INTERLEAVED,
                mvcLayout = layoutLabel,
                baseRight = t.baseViewIsRightEye,
                audioTracks = audioList,
                pgsTracks = pgsList,
            )
        }
        .sortedWith(
            compareByDescending<Title> { it.main }
                .thenByDescending { it.stereo }
                .thenByDescending { it.duration }
        )

fun parseTitles(raw: String) =
    raw.lineSequence()
        .filter { it.isNotBlank() }
        .map { line ->
            val a = line.split('|')
            Title(
                a[0].toInt(),
                a[1],
                a[2].toLong(),
                a[3] == "1",
                a[4] != "0",
                a[5]
                    .split(',')
                    .mapNotNull { it.toLongOrNull() }
                    .mapIndexed { i, t -> Chapter("第 ${i+1} 章", t) },
                a[6]
                    .replace("86/", "DTS-HD MA ")
                    .replace("83/", "TrueHD ")
                    .replace("90/", "PGS ")
                    .replace("81/", "AC-3 ")
                    .replace("84/", "E-AC-3 "),
                a[4] == "2",
            )
        }
        .sortedWith(compareByDescending<Title> { it.main }.thenByDescending { it.duration })
        .toList()

class Disc(ctx: Context, val target: PlaybackTarget) : Closeable {
    companion object {
        init {
            System.loadLibrary("discprobe")
            System.loadLibrary("pure")
        }
    }

    private val file =
        when {
            target.url.startsWith("content:", ignoreCase = true) ->
                ctx.contentResolver.openFileDescriptor(Uri.parse(target.url), "r")
            target.url.startsWith("file:", ignoreCase = true) ->
                Uri.parse(target.url).path?.let { p ->
                    android.os.ParcelFileDescriptor.open(File(p), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                }
            target.url.startsWith("/") ->
                android.os.ParcelFileDescriptor.open(File(target.url), android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            else -> null
        }
    private val input = file?.let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it) }
    private val smb =
        if (input == null && target.url.startsWith("smb:", ignoreCase = true))
            SmbMvcBlockSource(target.source, target.url)
        else null
    private val remote =
        if (input == null && smb == null) AuthReader(target.url, target.headers) else null

    private external fun open(): Long

    private external fun scan(ptr: Long): String

    external fun select(ptr: Long, index: Int, offset: Long): Long

    external fun pull(ptr: Long, data: ByteArray, offset: Int, size: Int): Int

    private external fun drop(ptr: Long)

    external fun mvcVersion(): Int

    var ptr = 0L

    val isRemote: Boolean
        get() = remote != null || smb != null

    fun bytesPerSec(): Long = remote?.bytesPerSec() ?: smb?.bytesPerSec() ?: 0L

    fun totalBytesRead(): Long =
        resolveDiscTotalBytesRead(remote?.totalBytesRead(), smb?.totalBytesRead())

    fun clearRedirectCache() {
        remote?.clearRedirectCache()
    }

    fun readAt(pos: Long, data: ByteArray): Int {
        remote?.let {
            return it.readAt(pos, data)
        }
        smb?.let {
            return it.readAt(pos, data, data.size)
        }
        val b = ByteBuffer.wrap(data)
        while (b.hasRemaining() && input!!.channel.read(b, pos + b.position()) > 0) Unit
        return b.position()
    }

    fun start() {
        ptr = open()
        if (ptr == 0L) throw Failure("无法读取原盘，请检查随机读取权限及蓝光结构")
    }

    fun inspect(): List<Title> {
        start()
        mvcVersion()
        return parseTitles(scan(ptr)).ifEmpty { throw Failure("没有可用的原盘标题") }
    }

    override fun close() {
        if (ptr != 0L) drop(ptr)
        ptr = 0
        remote?.cancelPending()
        smb?.close()
        input?.close()
    }
}

/**
 * Thread-safe, one-shot handoff registry for prewarmed Closeable resources (specifically
 * already-opened `MvcDiscEngine` + warm-cached `MvcBlockSource` from `resolveDisc`).
 *
 * Guarantees zero resource leaks via:
 * - Atomic one-shot `take(token)` handoff (subsequent calls return null)
 * - Explicit `release(token)` (e.g. when dismissing the title picker or selecting a 2D title)
 * - Bounded capacity eviction (evicts and closes oldest unclaimed entries)
 * - Automatic TTL expiration (default 60s) via a lightweight daemon timer
 */
class PrewarmedSlotRegistry<T : Closeable>(
    private val ttlMs: Long = 60_000L,
    private val maxEntries: Int = 2,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    scheduleCleanup: Boolean = true,
) {
    private data class Slot<T : Closeable>(
        val handle: T,
        val key: String,
        val expiresAtMs: Long,
        var expiryTask: ScheduledFuture<*>? = null,
    )

    private val lock = Any()
    private val slots = LinkedHashMap<String, Slot<T>>()
    private val scheduler =
        if (scheduleCleanup) {
            Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "PrewarmedMvcExpiry").apply { isDaemon = true }
            }
        } else {
            null
        }

    fun register(handle: T, key: String = ""): String {
        val token = UUID.randomUUID().toString()
        val now = clockMs()
        val toClose = ArrayList<T>()
        synchronized(lock) {
            evictExpiredLocked(now, toClose)
            while (slots.size >= maxEntries.coerceAtLeast(1)) {
                val oldestKey = slots.keys.firstOrNull() ?: break
                val evicted = slots.remove(oldestKey)
                if (evicted != null) {
                    evicted.expiryTask?.cancel(false)
                    toClose.add(evicted.handle)
                }
            }
            val slot = Slot(handle = handle, key = key, expiresAtMs = now + ttlMs.coerceAtLeast(1L))
            val exec = scheduler
            if (exec != null) {
                slot.expiryTask =
                    runCatching {
                        exec.schedule({ expireToken(token) }, ttlMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
                    }.getOrNull()
            }
            slots[token] = slot
        }
        toClose.forEach { closeQuietly(it) }
        return token
    }

    fun take(token: String, expectedKey: String? = null): T? {
        if (token.isBlank()) return null
        val now = clockMs()
        val toClose = ArrayList<T>()
        var taken: T? = null
        synchronized(lock) {
            evictExpiredLocked(now, toClose)
            val slot = slots.remove(token)
            if (slot != null) {
                slot.expiryTask?.cancel(false)
                if (slot.expiresAtMs <= now || (expectedKey != null && slot.key != expectedKey)) {
                    toClose.add(slot.handle)
                } else {
                    taken = slot.handle
                }
            }
        }
        toClose.forEach { closeQuietly(it) }
        return taken
    }

    fun release(token: String) {
        if (token.isBlank()) return
        val removed =
            synchronized(lock) {
                slots.remove(token)?.also { it.expiryTask?.cancel(false) }
            }
        removed?.let { closeQuietly(it.handle) }
    }

    fun purgeExpired(): Int {
        val now = clockMs()
        val toClose = ArrayList<T>()
        synchronized(lock) { evictExpiredLocked(now, toClose) }
        toClose.forEach { closeQuietly(it) }
        return toClose.size
    }

    fun releaseAll() {
        val all = ArrayList<T>()
        synchronized(lock) {
            slots.values.forEach {
                it.expiryTask?.cancel(false)
                all.add(it.handle)
            }
            slots.clear()
        }
        all.forEach { closeQuietly(it) }
    }

    fun activeCount(): Int = synchronized(lock) { slots.size }

    private fun expireToken(token: String) {
        val expired =
            synchronized(lock) {
                val slot = slots[token] ?: return
                if (clockMs() >= slot.expiresAtMs) {
                    slots.remove(token)
                } else {
                    null
                }
            }
        if (expired != null) {
            closeQuietly(expired.handle)
        }
    }

    private fun evictExpiredLocked(now: Long, out: MutableList<T>) {
        val it = slots.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.value.expiresAtMs <= now) {
                e.value.expiryTask?.cancel(false)
                out.add(e.value.handle)
                it.remove()
            }
        }
    }

    private fun closeQuietly(handle: T) {
        runCatching { handle.close() }
    }
}

class PrewarmedMvcHandle(
    val engine: MvcDiscEngine,
    val source: MvcBlockSource,
    val sourceUrl: String,
    val resolveDiscMs: Long,
) : Closeable {
    override fun close() {
        // MvcDiscEngine.close() also closes its underlying MvcBlockSource
        runCatching { engine.close() }
    }
}

object PrewarmedMvcRegistry {
    private val delegate = PrewarmedSlotRegistry<PrewarmedMvcHandle>(ttlMs = 60_000L, maxEntries = 2)

    fun register(handle: PrewarmedMvcHandle): String = delegate.register(handle, key = handle.sourceUrl)

    fun take(token: String, expectedUrl: String? = null): PrewarmedMvcHandle? =
        delegate.take(token, expectedKey = expectedUrl)

    fun release(token: String) = delegate.release(token)

    fun releaseAll() = delegate.releaseAll()

    fun activeCount(): Int = delegate.activeCount()
}

private val KNOWN_NON_DISC_CONTAINERS =
    setOf(
        "mkv", "matroska", "mp4", "m4v", "mov", "ts", "mpegts", "m2ts", "mts",
        "webm", "avi", "flv", "wmv", "asf", "mpg", "mpeg", "3gp", "ogv", "ogg",
        "m3u8", "hls", "mpd", "dash", "rmvb", "rm",
    )

private val EXPLICIT_DISC_CONTAINERS = setOf("iso", "bluray", "bdmv", "dvd", "udf")

internal fun resolveDiscTotalBytesRead(remoteBytes: Long?, smbBytes: Long?): Long =
    remoteBytes ?: smbBytes ?: 0L

/**
 * Pure JVM decision gate for UDF Blu-ray disc probing:
 * For Emby / Jellyfin (`isMediaServer`), probes ONLY when `item.iso == true`, URL path ends with
 * `.iso`, or container metadata explicitly identifies disc / unknown disc media (`iso`/`bluray`/
 * `bdmv`, non-HLS). Known streaming containers (`mkv`/`mp4`/`mov`/`ts`/`m2ts`/`webm`/`avi`/`flv`/
 * `m3u8`, etc.) skip UDF probing with strictly 0 HTTP requests.
 */
fun shouldProbeDiscUdf(t: PlaybackTarget): Boolean {
    if (t.source.kind == Kind.BILI || t.isLive) return false
    val cleanPath = t.url.substringBefore('?').lowercase()
    if (cleanPath.endsWith(".m3u8")) return false
    if (t.item.iso || cleanPath.endsWith(".iso")) return true

    if (t.source.isMediaServer) {
        val rawContainer = t.item.versionSpec?.container?.trim()?.lowercase().orEmpty()
        val containerTokens =
            rawContainer.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        val urlExt = cleanPath.substringAfterLast('/', "").substringAfterLast('.', "")
        val pathExt =
            t.item.versionSpec?.path?.substringBefore('?')?.substringAfterLast('/', "")
                ?.substringAfterLast('.', "")?.trim()?.lowercase().orEmpty()
        val nameExt =
            t.item.name.substringAfterLast('/', "").substringAfterLast('.', "").trim().lowercase()

        if (
            containerTokens.any { it in KNOWN_NON_DISC_CONTAINERS } ||
                urlExt in KNOWN_NON_DISC_CONTAINERS ||
                pathExt in KNOWN_NON_DISC_CONTAINERS ||
                nameExt in KNOWN_NON_DISC_CONTAINERS
        ) {
            return false
        }
        return containerTokens.any { it in EXPLICIT_DISC_CONTAINERS } ||
            pathExt in EXPLICIT_DISC_CONTAINERS ||
            rawContainer == "unknown" ||
            t.item.tags.any { it.equals("BD ISO", ignoreCase = true) }
    }

    return t.source.kind == Kind.LINK
}

fun resolveDisc(ctx: Context, t: PlaybackTarget): PlaybackTarget =
    resolveDiscInternal(
        t = t,
        blockSourceOpener = { target -> openMvcBlockSource(ctx, target) },
        legacyInspector = { target -> Disc(ctx, target).use { d -> d.inspect() } },
    )

internal fun resolveDiscInternal(
    t: PlaybackTarget,
    blockSourceOpener: (PlaybackTarget) -> MvcBlockSource,
    legacyInspector: (PlaybackTarget) -> List<Title> = { emptyList() },
): PlaybackTarget {
    if (!shouldProbeDiscUdf(t)) return t
    val known = t.item.iso || t.url.substringBefore('?').endsWith(".iso", true)

    val startNs = System.nanoTime()
    // Probe UDF signature on extensionless URLs using the same 64-bit block source
    val src = blockSourceOpener(t)
    val isUdf =
        if (known) true
        else {
            val sig = ByteArray(32768)
            val got = runCatching { src.readAt(32768L, sig, sig.size) }.getOrDefault(0)
            got > 0 &&
                String(sig, 0, got, Charsets.ISO_8859_1).let {
                    "NSR02" in it || "NSR03" in it || "BEA01" in it
                }
        }
    if (!isUdf) {
        src.close()
        return t
    }

    // Open with decoderThreads = 0 (adaptive full-core NEON, matching playback) and keep the
    // warm MvcDiscEngine + 32 MiB LRU / 302-cached MvcBlockSource alive for zero-copy handoff.
    var openedEngine: MvcDiscEngine? = null
    val mvcTitles =
        runCatching {
                val eng = MvcDiscEngine(src, decoderThreads = 0)
                openedEngine = eng
                mapMvcTitles(eng.open())
            }
            .getOrElse {
                val eng = openedEngine
                openedEngine = null
                if (eng != null) runCatching { eng.close() } else runCatching { src.close() }
                emptyList()
            }

    val resolveMs = (System.nanoTime() - startNs) / 1_000_000L
    var prewarmToken = ""
    val eng = openedEngine
    if (eng != null) {
        if (mvcTitles.any { it.stereo }) {
            // Cancel any lingering background metadata prefetch without clearing the warm 32 MiB LRU or 302 cache
            (src as? AuthReaderMvcBlockSource)?.cancelPending()
            (src as? SmbMvcBlockSource)?.cancelPending()
            prewarmToken =
                PrewarmedMvcRegistry.register(
                    PrewarmedMvcHandle(
                        engine = eng,
                        source = src,
                        sourceUrl = t.url,
                        resolveDiscMs = resolveMs,
                    )
                )
        } else {
            runCatching { eng.close() }
        }
    }

    val netDiag =
        when (src) {
            is AuthReaderMvcBlockSource -> src.networkDiag()
            is SmbMvcBlockSource -> src.networkDiag()
            else -> null
        }
    Log.i(
        "PureMvcPerf",
        "resolveDisc_ms=$resolveMs titles=${mvcTitles.size} stereo=${mvcTitles.count { it.stereo }} " +
            "prewarmed=${prewarmToken.isNotEmpty()} httpReqs=${netDiag?.httpRequests ?: 0} " +
            "cachedKiB=${(netDiag?.cachedBytes ?: 0L) / 1024L} redirectCached=${netDiag?.redirectCached ?: false}",
    )

    val titles =
        mvcTitles.ifEmpty {
            legacyInspector(t)
        }
    return PlaybackTarget(
        t.source,
        t.item.copy(iso = true),
        t.url,
        t.headers,
        titles = titles,
        title = titles.first(),
        session = t.session,
        externalSubs = t.externalSubs,
        episodeQueue = t.episodeQueue,
        prewarmToken = prewarmToken,
        skipSegments = t.skipSegments,
        externalIds = t.externalIds,
        seekPreview = t.seekPreview,
        pluginPlayback = t.pluginPlayback,
    )
}

// Present a seekable 188-byte MPEG TS address space over Blu-ray's 192-byte packets.
class DiscStream(
    val ctx: Context,
    val target: PlaybackTarget,
    private val onOpenedDisc: ((Disc?) -> Unit)? = null,
) : BaseDataSource(false) {
    private var disc: Disc? = null
    private val block = ByteArray(61440)
    private var pos = 0
    private var limit = 0
    private var remaining = 0L
    private var opened = false

    override fun getUri() = Uri.parse("disc:///title.ts")

    override fun open(spec: DataSpec): Long {
        transferInitializing(spec)
        val d = Disc(ctx, target)
        disc = d
        onOpenedDisc?.invoke(d)
        d.start()
        val length = d.select(d.ptr, target.title!!.index, spec.position / 188 * 192)
        if (length <= 0) throw IOException("title unavailable")
        remaining = length / 192 * 188 - spec.position
        if (spec.length >= 0) remaining = minOf(spec.length, remaining)
        pos = (spec.position % 188).toInt() + 4
        limit = 0
        transferStarted(spec)
        opened = true
        return remaining
    }

    override fun read(data: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return -1
        val d = disc!!
        var n = 0
        while (n < length && remaining > 0) {
            if (pos >= limit) {
                if (n > 0) break
                if (limit != 0) pos = 4
                limit = d.pull(d.ptr, block, 0, block.size)
                if (limit < 0 || limit % 192 != 0) throw IOException("disc packet")
                if (limit == 0) return -1
            }
            if (pos % 192 == 0) pos += 4
            val count = minOf(length - n, 192 - pos % 192, remaining.coerceAtMost(188).toInt())
            block.copyInto(data, offset + n, pos, pos + count)
            n += count
            pos += count
            remaining -= count
        }
        bytesTransferred(n)
        return n
    }

    override fun close() {
        onOpenedDisc?.invoke(null)
        disc?.close()
        disc = null
        if (opened) transferEnded()
        opened = false
    }
}

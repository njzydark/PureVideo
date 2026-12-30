package dev.njzy.purevideo.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import dev.njzy.puremvc.FileMvcBlockSource
import dev.njzy.puremvc.MvcBlockSource
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.source.headersForUrl
import dev.njzy.purevideo.core.source.safe
import java.io.File
import java.io.IOException
import probe.AuthReader

data class MvcNetworkDiag(
    val cachedBytes: Long,
    val capacityBytes: Long,
    val hitRate: Float,
    val httpRequests: Long,
    val redirectCached: Boolean,
    val bytesPerSec: Long = 0L,
    val totalBytesRead: Long = 0L,
)

/**
 * 64-bit random-access MvcBlockSource backed by PureVideo's hardened AuthReader
 * (supports HTTP/HTTPS direct links, 302 direct-URL caching with cross-origin credential stripping,
 * 2 MiB windowed 32 MiB LRU cache, and 12 MiB background async read-ahead).
 */
class AuthReaderMvcBlockSource(
    private val reader: AuthReader,
    private val knownSize: Long = -1L,
) : MvcBlockSource {
    @Volatile private var closed = false
    @Volatile private var cachedSize = knownSize
    @Volatile var lastIoError: String? = null
        private set

    constructor(
        url: String,
        headers: Map<String, String>,
        knownSize: Long = -1L,
        disablePrefetch: Boolean = false,
    ) : this(
        AuthReader(url, headers, disablePrefetch),
        knownSize,
    )

    override fun size(): Long {
        if (closed) return -1L
        val cur = cachedSize
        if (cur >= 0L) return cur
        val readerSize = reader.size()
        if (readerSize >= 0L) {
            cachedSize = readerSize
            return readerSize
        }
        return try {
            val probe = ByteArray(1)
            reader.readAt(0L, probe, 1)
            val discovered = reader.size()
            if (discovered >= 0L) cachedSize = discovered
            discovered
        } catch (_: Throwable) {
            -1L
        }
    }

    override fun readAt(offset: Long, buffer: ByteArray, length: Int): Int {
        if (closed || offset < 0L || length < 0) return -1
        if (length == 0) return 0
        return try {
            val clamped = minOf(length, buffer.size)
            val n = reader.readAt(offset, buffer, clamped)
            if (cachedSize < 0L) {
                val discovered = reader.size()
                if (discovered >= 0L) cachedSize = discovered
            }
            n
        } catch (t: Throwable) {
            lastIoError = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName
            -1
        }
    }

    fun bytesPerSec(): Long = reader.bytesPerSec()

    fun totalBytesRead(): Long = reader.totalBytesRead()

    fun clearRedirectCache() {
        reader.clearRedirectCache()
    }

    fun networkDiag(): MvcNetworkDiag =
        MvcNetworkDiag(
            cachedBytes = reader.cachedBytes(),
            capacityBytes = reader.cacheCapacityBytes(),
            hitRate = reader.cacheHitRate(),
            httpRequests = reader.httpRequestCount(),
            redirectCached = reader.isRedirectCached(),
            bytesPerSec = reader.bytesPerSec(),
            totalBytesRead = reader.totalBytesRead(),
        )

    fun cancelPending() {
        reader.cancelPending()
    }

    override fun close() {
        closed = true
        runCatching { reader.cancelPending() }
    }
}

/**
 * 64-bit random-access MvcBlockSource backed by Android SAF ParcelFileDescriptor + POSIX Os.pread().
 * Safe for >4 GiB ISOs and immune to shared file-offset mutation across reads.
 */
class SafMvcBlockSource(private val pfd: ParcelFileDescriptor) : MvcBlockSource {
    private val fd = pfd.fileDescriptor
    private val totalSize: Long =
        runCatching { Os.fstat(fd).st_size }
            .getOrElse { pfd.statSize }
            .takeIf { it >= 0L } ?: -1L
    @Volatile private var closed = false

    override fun size(): Long = totalSize

    override fun readAt(offset: Long, buffer: ByteArray, length: Int): Int {
        if (closed || offset < 0L || length < 0) return -1
        if (length == 0) return 0
        val maxLen =
            if (totalSize >= 0L) {
                if (offset >= totalSize) return 0
                minOf(length.toLong(), totalSize - offset).toInt()
            } else {
                length
            }
        var done = 0
        while (done < maxLen) {
            if (closed) return -1
            val r =
                try {
                    Os.pread(fd, buffer, done, maxLen - done, offset + done)
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue
                    return -1
                } catch (_: Throwable) {
                    return -1
                }
            if (r <= 0) break
            done += r
        }
        return done
    }

    override fun close() {
        closed = true
        runCatching { pfd.close() }
    }
}

fun openMvcBlockSource(
    ctx: Context,
    target: PlaybackTarget,
    disablePrefetch: Boolean = false,
): MvcBlockSource {
    val u = target.url
    return when {
        u.startsWith("content:", ignoreCase = true) -> {
            val pfd =
                ctx.contentResolver.openFileDescriptor(Uri.parse(u), "r")
                    ?: throw IOException("无法打开本机 ISO 文件描述符")
            SafMvcBlockSource(pfd)
        }
        u.startsWith("smb:", ignoreCase = true) -> SmbMvcBlockSource(target.source, u)
        u.startsWith("file:", ignoreCase = true) -> {
            val path = Uri.parse(u).path ?: throw IOException("无效的本地文件路径")
            FileMvcBlockSource(File(path))
        }
        u.startsWith("/") -> FileMvcBlockSource(File(u))
        else -> {
            val effectiveHeaders =
                if (target.source.isMediaServer || target.source.kind == Kind.DAV) {
                    target.source.headersForUrl(runCatching { safe(u) }.getOrNull()) + target.headers
                } else {
                    target.headers
                }
            AuthReaderMvcBlockSource(
                url = u,
                headers = effectiveHeaders,
                knownSize = target.item.size.takeIf { it > 0L } ?: -1L,
                disablePrefetch = disablePrefetch,
            )
        }
    }
}

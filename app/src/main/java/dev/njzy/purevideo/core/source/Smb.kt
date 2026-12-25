package dev.njzy.purevideo.core.source

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.rapid7.client.dcerpc.mssrvs.ServerService
import com.rapid7.client.dcerpc.mssrvs.dto.NetShareInfo1
import com.rapid7.client.dcerpc.transport.SMBTransportFactories
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.model.digest
import java.io.Closeable
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.EnumSet
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class SmbLocation(
    val host: String,
    val port: Int,
    val share: String,
    val path: String, // relative path inside share using '/' without leading slash
) {
    val isServerRoot: Boolean
        get() = share.isEmpty()

    val smbPath: String
        get() = path.trim('/').replace('/', '\\')

    fun toUrl(isDirectory: Boolean = false): String {
        val portPart = if (port != 445) ":$port" else ""
        val hostPart = if (':' in host) "[$host]" else host
        val serverUrl = "smb://$hostPart$portPart/"
        if (isServerRoot) return serverUrl
        val encShare = encodeSegment(share)
        val segments =
            path.trim('/').split('/').filter { it.isNotEmpty() }.joinToString("/") { encodeSegment(it) }
        val base =
            if (segments.isEmpty()) "$serverUrl$encShare"
            else "$serverUrl$encShare/$segments"
        return if (isDirectory && !base.endsWith('/')) "$base/" else base
    }

    private fun encodeSegment(seg: String): String =
        URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
}

data class SmbCredentials(
    val username: String,
    val domain: String,
    val password: String,
) {
    fun toAuthContext(): AuthenticationContext =
        if (username.isBlank()) AuthenticationContext.guest()
        else AuthenticationContext(username, password.toCharArray(), domain)
}

fun parseSmbCredentials(rawUser: String, password: String): SmbCredentials {
    val trimmed = rawUser.trim()
    if (trimmed.isEmpty()) return SmbCredentials("", "", "")
    val slashIdx = trimmed.indexOf('\\')
    if (slashIdx > 0 && slashIdx < trimmed.lastIndex) {
        return SmbCredentials(
            username = trimmed.substring(slashIdx + 1),
            domain = trimmed.substring(0, slashIdx),
            password = password,
        )
    }
    return SmbCredentials(username = trimmed, domain = "", password = password)
}

fun parseSmbUrl(rawUrl: String): SmbLocation {
    val trimmed = rawUrl.trim()
    require(trimmed.startsWith("smb://", ignoreCase = true)) { "无效 SMB 地址" }
    val body = trimmed.substring(6)
    val hostPort = body.substringBefore('/')
    val rest = body.substringAfter('/', "").trimStart('/')
    val host: String
    val port: Int
    if (hostPort.startsWith('[')) {
        val close = hostPort.indexOf(']')
        require(close > 1) { "无效 IPv6 地址" }
        host = hostPort.substring(1, close)
        port = hostPort.substring(close + 1).removePrefix(":").toIntOrNull() ?: 445
    } else {
        val colon = hostPort.lastIndexOf(':')
        if (colon > 0) {
            host = hostPort.substring(0, colon)
            port = hostPort.substring(colon + 1).toIntOrNull() ?: 445
        } else {
            host = hostPort
            port = 445
        }
    }
    require(host.isNotBlank()) { "SMB 主机地址不能为空" }
    val parts = rest.split('/').filter { it.isNotEmpty() }.map { decodeSegment(it) }
    val share = parts.firstOrNull().orEmpty()
    require(parts.isEmpty() || isSmbShareName(share)) { "无效 SMB 共享名称" }
    val relPath = parts.drop(1).joinToString("/")
    return SmbLocation(host = host, port = port, share = share, path = relPath)
}

fun buildSmbRootUrl(rawHost: String, shareName: String, subPath: String = ""): String {
    val cleanedHost =
        rawHost.trim()
            .removePrefix("smb://")
            .removePrefix("SMB://")
            .removePrefix("//")
            .trimEnd('/')
    val partsFromHost = cleanedHost.split('/').filter { it.isNotEmpty() }
    val hostPort = partsFromHost.firstOrNull().orEmpty()
    require(hostPort.isNotBlank()) { "请输入 SMB 服务器 IP 或主机名" }
    val server = parseSmbUrl("smb://$hostPort/")
    val inferredShare = shareName.trim().trim('/', '\\').ifBlank { partsFromHost.getOrNull(1).orEmpty() }
    val inferredSub =
        listOf(partsFromHost.drop(2).joinToString("/"), subPath.trim().replace('\\', '/').trim('/'))
            .filter { it.isNotEmpty() }
            .joinToString("/")
    require(inferredShare.isEmpty() || isSmbShareName(inferredShare)) { "无效 SMB 共享名称" }
    require(inferredShare.isNotEmpty() || inferredSub.isEmpty()) { "填写子目录前请先指定 SMB 共享名称" }
    return server.copy(share = inferredShare, path = inferredSub).toUrl(isDirectory = true)
}

private fun isSmbShareName(name: String): Boolean =
    name.isNotBlank() && name != "." && name != ".." && name.none { it == '/' || it == '\\' || it == '\u0000' }

private fun decodeSegment(seg: String): String =
    runCatching { URLDecoder.decode(seg.replace("+", "%2B"), "UTF-8") }.getOrDefault(seg)

private fun createSmbClient(): SMBClient {
    val cfg =
        SmbConfig.builder()
            .withTimeout(20, TimeUnit.SECONDS)
            .withSoTimeout(35, TimeUnit.SECONDS)
            .withMultiProtocolNegotiate(true)
            .withDfsEnabled(false)
            .withBufferSize(1024 * 1024)
            .withReadBufferSize(1024 * 1024)
            .build()
    return SMBClient(cfg)
}

internal data class SmbPoolKey(
    val host: String,
    val port: Int,
    val domain: String,
    val username: String,
    val secretHash: String,
    val share: String,
)

internal class PooledSmbShare(
    val key: SmbPoolKey,
    val client: SMBClient,
    val connection: Connection,
    val session: Session,
    val share: DiskShare,
    var refCount: Int = 1,
    var lastReleasedAtMs: Long = 0L,
    var broken: Boolean = false,
) {
    fun isHealthy(): Boolean =
        !broken &&
            runCatching { connection.isConnected && share.isConnected }.getOrDefault(false)

    fun destroyQuietly() {
        broken = true
        runCatching { share.close() }
        runCatching { session.close() }
        runCatching { connection.close() }
        runCatching { client.close() }
    }
}

/**
 * Ref-counted SMB v2/v3 session pool:
 * - Prevents concurrent streams (e.g., MKV video + sidecar ASS + MKV font scanner) from closing
 *   each other's underlying SMB TCP connection.
 * - Keeps idle authenticated shares warm for 20s so Media3 header/Cues seeks and directory taps
 *   reuse the live SMB2/3 session with zero extra TCP/NTLM/TreeConnect round-trips.
 */
private object SmbSessionPool {
    private const val IDLE_TTL_MS = 20_000L
    private val lock = Any()
    private val pool = LinkedHashMap<SmbPoolKey, PooledSmbShare>()
    private val reaper =
        Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "PureVideo-SmbReaper").apply { isDaemon = true }
        }
    private var scheduledSweep: ScheduledFuture<*>? = null

    fun acquire(loc: SmbLocation, creds: SmbCredentials): PooledSmbShare {
        val key =
            SmbPoolKey(
                host = loc.host.lowercase(),
                port = loc.port,
                domain = creds.domain.lowercase(),
                username = creds.username,
                secretHash = digest(creds.password),
                share = loc.share.lowercase(),
            )
        var evicted: List<PooledSmbShare> = emptyList()
        synchronized(lock) {
            evicted = collectExpiredLocked(System.currentTimeMillis())
            val existing = pool[key]
            if (existing != null) {
                if (existing.isHealthy()) {
                    existing.refCount++
                    existing.lastReleasedAtMs = 0L
                    evicted.forEach { it.destroyQuietly() }
                    return existing
                } else {
                    pool.remove(key)
                    if (existing.refCount <= 0) evicted = evicted + existing
                }
            }
        }
        evicted.forEach { it.destroyQuietly() }

        val cli = createSmbClient()
        val conn =
            try {
                cli.connect(loc.host, loc.port)
            } catch (_: Exception) {
                runCatching { cli.close() }
                throw Failure("无法连接 SMB 服务器 ${loc.host}:${loc.port}")
            }
        val sess =
            try {
                conn.authenticate(creds.toAuthContext())
            } catch (_: Exception) {
                runCatching { conn.close() }
                runCatching { cli.close() }
                throw Failure("SMB 认证失败，请检查用户名与密码")
            }
        val share =
            try {
                sess.connectShare(loc.share) as? DiskShare
                    ?: throw Failure("共享 ${loc.share} 不是磁盘目录")
            } catch (e: Failure) {
                runCatching { sess.close() }
                runCatching { conn.close() }
                runCatching { cli.close() }
                throw e
            } catch (_: Exception) {
                runCatching { sess.close() }
                runCatching { conn.close() }
                runCatching { cli.close() }
                throw Failure("无法访问 SMB 共享「${loc.share}」，请检查共享名与权限")
            }

        val created = PooledSmbShare(key, cli, conn, sess, share, refCount = 1)
        var duplicateToClose: PooledSmbShare? = null
        val winner: PooledSmbShare
        synchronized(lock) {
            val raced = pool[key]
            if (raced != null && raced.isHealthy()) {
                raced.refCount++
                raced.lastReleasedAtMs = 0L
                winner = raced
                duplicateToClose = created
            } else {
                pool[key] = created
                winner = created
            }
        }
        duplicateToClose?.destroyQuietly()
        return winner
    }

    fun invalidate(entry: PooledSmbShare) {
        synchronized(lock) {
            entry.broken = true
            if (pool[entry.key] === entry) {
                pool.remove(entry.key)
            }
        }
    }

    fun release(entry: PooledSmbShare) {
        var destroyNow = false
        synchronized(lock) {
            entry.refCount = (entry.refCount - 1).coerceAtLeast(0)
            if (entry.refCount == 0) {
                val stillPooled = pool[entry.key] === entry
                if (!stillPooled || !entry.isHealthy()) {
                    if (stillPooled) pool.remove(entry.key)
                    destroyNow = true
                } else {
                    entry.lastReleasedAtMs = System.currentTimeMillis()
                    scheduleSweepLocked()
                }
            }
        }
        if (destroyNow) entry.destroyQuietly()
    }

    fun closeAllIdle() {
        val toDestroy =
            synchronized(lock) {
                val list = ArrayList<PooledSmbShare>()
                val it = pool.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next().value
                    e.broken = true
                    it.remove()
                    if (e.refCount <= 0) list.add(e)
                }
                list
            }
        toDestroy.forEach { it.destroyQuietly() }
    }

    private fun collectExpiredLocked(nowMs: Long): List<PooledSmbShare> {
        val expired = ArrayList<PooledSmbShare>()
        val it = pool.entries.iterator()
        while (it.hasNext()) {
            val e = it.next().value
            if (e.refCount <= 0 && (e.broken || !e.isHealthy() || (e.lastReleasedAtMs > 0L && nowMs - e.lastReleasedAtMs >= IDLE_TTL_MS))) {
                it.remove()
                expired.add(e)
            }
        }
        return expired
    }

    private fun scheduleSweepLocked() {
        if (scheduledSweep?.isDone == false) return
        scheduledSweep =
            reaper.schedule(
                {
                    val toClose =
                        synchronized(lock) {
                            val now = System.currentTimeMillis()
                            val dead = collectExpiredLocked(now)
                            if (pool.values.any { it.refCount <= 0 }) {
                                scheduledSweep = null
                                scheduleSweepLocked()
                            }
                            dead
                        }
                    toClose.forEach { it.destroyQuietly() }
                },
                IDLE_TTL_MS + 1_000L,
                TimeUnit.MILLISECONDS,
            )
    }
}

fun closeAllSmbSessions() {
    SmbSessionPool.closeAllIdle()
}

class SmbShareHandle internal constructor(
    private val entry: PooledSmbShare,
    val location: SmbLocation,
) : Closeable {
    private val closed = AtomicBoolean(false)

    val share: DiskShare
        get() = entry.share

    fun openReadOnlyFile(): com.hierynomus.smbj.share.File =
        entry.share.openFile(
            location.smbPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE),
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )

    fun invalidate() {
        SmbSessionPool.invalidate(entry)
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            SmbSessionPool.release(entry)
        }
    }
}

internal fun requireSmbTarget(root: SmbLocation, target: SmbLocation) {
    require(
        target.host.equals(root.host, ignoreCase = true) && target.port == root.port &&
            (root.isServerRoot || target.share.equals(root.share, ignoreCase = true))
    ) { "SMB 目标路径越界" }
}

fun openSmbShare(source: SourceInstance, targetUrl: String): SmbShareHandle {
    val loc = parseSmbUrl(targetUrl)
    requireSmbTarget(parseSmbUrl(source.root), loc)
    require(!loc.isServerRoot) { "SMB 服务器根目录不能直接读取文件" }
    val creds = parseSmbCredentials(source.user, source.secret)
    val pooled = SmbSessionPool.acquire(loc, creds)
    return SmbShareHandle(pooled, loc)
}

// MS-SRVS: ignore STYPE_CLUSTER_{FS,SOFS,DFS} when interpreting shi1_type.
private const val SMB_CLUSTER_FLAGS = 0x02000000 or 0x04000000 or 0x08000000

internal fun smbShareEntries(server: SmbLocation, shares: List<NetShareInfo1>): List<Entry> =
    shares.mapNotNull { info ->
        val name = info.netName.orEmpty()
        // STYPE_DISKTREE is zero. Skip special/hidden shares and non-disk types (e.g. IPC and printers).
        if ((info.type and SMB_CLUSTER_FLAGS.inv()) != 0 || name.endsWith('$') || !isSmbShareName(name)) return@mapNotNull null
        Entry(id = server.copy(share = name).toUrl(isDirectory = true), name = name, folder = true)
    }.distinctBy { it.id }

private fun smbListShares(server: SmbLocation, creds: SmbCredentials): List<Entry> =
    try {
        createSmbClient().use { client ->
            client.connect(server.host, server.port).use { connection ->
                connection.authenticate(creds.toAuthContext()).use { session ->
                    val transport = SMBTransportFactories.SRVSVC.getTransport(session)
                    smbShareEntries(server, ServerService(transport).shares1)
                }
            }
        }
    } catch (_: Exception) {
        throw Failure("无法列出 SMB 共享，请检查地址、账号与权限，或填写已知的共享名称")
    }

fun smbListDir(source: SourceInstance, dirUrl: String): List<Entry> {
    val loc = parseSmbUrl(dirUrl)
    if (loc.isServerRoot) {
        requireSmbTarget(parseSmbUrl(source.root), loc)
        return smbListShares(loc, parseSmbCredentials(source.user, source.secret))
    }
    var lastErr: Exception? = null
    for (attempt in 0..1) {
        val handle = openSmbShare(source, dirUrl)
        try {
            val loc = handle.location
            val items = handle.share.list(loc.smbPath)
            return items.mapNotNull { info ->
                val name = info.fileName.orEmpty()
                if (name.isEmpty() || name == "." || name == "..") return@mapNotNull null
                val isDir =
                    (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
                val childRel = if (loc.path.isEmpty()) name else "${loc.path}/$name"
                val childUrl =
                    loc.copy(path = childRel).toUrl(isDirectory = isDir)
                val size = if (isDir) 0L else info.endOfFile.coerceAtLeast(0L)
                val mtime = runCatching { info.lastWriteTime.toEpochMillis() }.getOrDefault(0L)
                Entry(
                    id = childUrl,
                    name = name,
                    folder = isDir,
                    size = size,
                    time = mtime,
                    version = "$mtime/$size",
                )
            }
        } catch (e: Failure) {
            handle.invalidate()
            throw e
        } catch (e: Exception) {
            handle.invalidate()
            lastErr = e
            if (attempt == 1) break
        } finally {
            handle.close()
        }
    }
    throw Failure("无法列出 SMB 目录，请检查路径与读取权限")
}

fun connectSmb(
    name: String,
    host: String,
    share: String,
    subPath: String,
    user: String,
    password: String,
): SourceInstance {
    val rootUrl =
        try {
            buildSmbRootUrl(host, share, subPath)
        } catch (e: IllegalArgumentException) {
            throw Failure(e.message ?: "SMB 配置无效")
        }
    val loc = parseSmbUrl(rootUrl)
    val title = name.trim().ifBlank { if (loc.isServerRoot) loc.host else "${loc.host}/${loc.share}" }
    val src =
        SourceInstance(
            kind = Kind.SMB,
            name = title,
            root = rootUrl,
            user = user.trim(),
            secret = password,
            accountScope = digest("${user.trim()}@$rootUrl"),
        )
    smbListDir(src, src.root)
    return src
}

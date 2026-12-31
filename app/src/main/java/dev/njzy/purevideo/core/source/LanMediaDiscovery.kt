package dev.njzy.purevideo.core.source

import dev.njzy.purevideo.core.model.Kind
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject

data class LanMediaServer(val kind: Kind, val serverId: String, val name: String, val url: String) {
    val urlKey get() = url.trimEnd('/').lowercase()
    val identity get() = kind to serverId.ifBlank { urlKey }
}

private fun ipv4(host: String): List<Int>? {
    val parts = host.split('.')
    if (parts.size != 4) return null
    return parts.map { part ->
        if (part.length !in 1..3 || !part.all { it in '0'..'9' }) return null
        part.toInt().takeIf { it <= 255 } ?: return null
    }
}

// Parse literals without DNS. A reverse proxy's hostname and path belong to the server.
internal fun normalizeLanAddress(address: String, sender: String? = null): String? {
    val raw = address.trim()
    val uri = try {
        URI(if ("://" in raw) raw else "http://$raw")
    } catch (_: URISyntaxException) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host ?: return null
    if (scheme !in listOf("http", "https") || uri.rawUserInfo != null ||
        uri.rawQuery != null || uri.rawFragment != null || uri.rawAuthority.endsWith(':') ||
        (uri.port != -1 && uri.port !in 1..65535)
    ) return null

    val ip = ipv4(host)
    if (ip == null && host.all { it.isDigit() || it == '.' }) return null
    val local = host.trimEnd('.').equals("localhost", ignoreCase = true) ||
        ip?.first() == 127 || host in listOf("0.0.0.0", "[::]", "[::1]")
    val container = ip != null &&
        ((ip[0] == 172 && ip[1] in 17..31) || (ip[0] == 10 && ip[1] == 42))
    // Discovery carries no subnet mask. Keep same-/24 LAN endpoints even in bridge ranges.
    val replace = local || (container && ip?.take(3) != sender?.let(::ipv4)?.take(3))
    val authority = if (sender != null && replace) sender else host
    val port = when {
        uri.port != -1 -> ":${uri.port}"
        scheme == "http" && ipv4(authority) != null -> ":8096"
        else -> ""
    }
    return "$scheme://$authority$port${uri.rawPath.trimEnd('/')}"
}

internal fun parseLanReply(kind: Kind, body: String, sender: String): LanMediaServer? {
    val json = try {
        JSONObject(body)
    } catch (_: JSONException) {
        return null
    }
    fun field(key: String) = (json.opt(key) as? String)?.trim().orEmpty()
    val url = normalizeLanAddress(field("Address"), sender)
        ?: if (kind == Kind.JELLYFIN) normalizeLanAddress(field("EndpointAddress"), sender) else null
    if (url == null) return null
    val name = field("Name").filterNot { it.isISOControl() || it in '\u202a'..'\u202e' }
        .take(100).trim().ifBlank { URI(url).host }
    return LanMediaServer(kind, field("Id"), name, url)
}

private fun broadcastTargets(): Set<InetAddress> = buildSet {
    add(InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)))
    val interfaces = try {
        NetworkInterface.getNetworkInterfaces() ?: return@buildSet
    } catch (_: IOException) {
        return@buildSet
    }
    for (network in interfaces) {
        try {
            if (!network.isUp || network.isLoopback) continue
            for (binding in network.interfaceAddresses) {
                if (binding.address is Inet4Address) binding.broadcast?.let(::add)
            }
        } catch (_: IOException) {
            // A VPN or Wi-Fi interface can disappear during enumeration.
        }
    }
}

fun discoverLanMedia(
    port: Int = 7359,
    targets: Collection<InetAddress>? = null,
    timeoutMs: Int = 1800,
): Flow<LanMediaServer> = channelFlow {
    require(port in 1..65535 && timeoutMs > 0)
    val destinations = try {
        targets ?: broadcastTargets()
    } catch (_: SecurityException) {
        return@channelFlow
    }
    // Replies have no reliable product field. Each protocol needs its own ephemeral port.
    val probes = mapOf(Kind.EMBY to "who is EmbyServer?", Kind.JELLYFIN to "who is JellyfinServer?")
    for ((kind, probe) in probes) launch {
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                val request = probe.toByteArray()
                for (target in destinations) {
                    try {
                        socket.send(DatagramPacket(request, request.size, target, port))
                    } catch (_: IOException) {
                        // A blocked broadcast route must not disable the other interfaces.
                    }
                }
                // join() is cancellable. Leaving use closes the socket and unblocks receive()
                // immediately, including when the portal disappears before the first reply.
                launch {
                    val packet = DatagramPacket(ByteArray(8192), 8192)
                    val deadline = System.nanoTime() + timeoutMs * 1_000_000L
                    val seen = mutableSetOf<Pair<Kind, String>>()
                    while (isActive) {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) break
                        try {
                            socket.soTimeout = (remaining / 1_000_000L).coerceAtLeast(1).toInt()
                            packet.length = packet.data.size
                            socket.receive(packet)
                        } catch (_: SecurityException) {
                            break
                        } catch (_: IOException) {
                            break
                        }
                        val sender = (packet.address as? Inet4Address)?.hostAddress ?: continue
                        val body = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val server = parseLanReply(kind, body, sender) ?: continue
                        if (seen.add(server.identity)) send(server)
                    }
                }.join()
            }
        } catch (_: IOException) {
            // Discovery is optional. Manual connection remains available offline.
        } catch (_: SecurityException) {
            // Local network access may be restricted by the OS.
        }
    }
}.flowOn(Dispatchers.IO)

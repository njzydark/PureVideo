package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.source.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import org.junit.Assert.*
import org.junit.Test

class LanMediaDiscoveryTest {
    private val sender = "192.0.2.8"
    private val emby = LanMediaServer(Kind.EMBY, "one", "Living room", "https://media.example.org")
    private val jelly = LanMediaServer(Kind.JELLYFIN, "one", "Library", "https://jelly.example.org")

    @Test fun parsesBothServerFormatsWithoutOverwritingHostnames() {
        assertEquals(emby, parseLanReply(Kind.EMBY,
            """{"Address":"${emby.url}","Id":"one","Name":"Living room"}""", sender))
        assertEquals(jelly, parseLanReply(Kind.JELLYFIN,
            """{"Address":"${jelly.url}","Id":"one","Name":"Library","EndpointAddress":null}""", sender))
    }

    @Test fun endpointIsOnlyAJellyfinFallback() {
        val body = """{"Address":null,"EndpointAddress":"media.example.org:8990","Id":42,"Name":{}}"""
        assertNull(parseLanReply(Kind.EMBY, body, sender))
        assertEquals(jelly.copy(serverId = "", name = "media.example.org", url = "http://media.example.org:8990"),
            parseLanReply(Kind.JELLYFIN, body, sender))
        assertEquals(jelly.url, parseLanReply(Kind.JELLYFIN,
            """{"Address":"${jelly.url}","EndpointAddress":"backup"}""", sender)?.url)
    }

    @Test fun ignoresDamagedOrMissingReplies() {
        for (body in listOf("?", "null", "[]", "{}", """{"Address":false}""",
            """{"Address":""}""", """{"Name":"server","Address":[],"EndpointAddress":null}""")) {
            assertNull(parseLanReply(Kind.JELLYFIN, body, sender))
        }
    }

    @Test fun rejectsUnsafeOrInvalidAddresses() {
        for (url in listOf("file:///etc", "ftp://server", "http://", "http://user:pw@server",
            "media.invalid:0", "media.invalid:65536", "bad host", "http://media.invalid?secret",
            "media.invalid#token", "999.12.0.1", "http://server:", "http://server\\@fake")) {
            assertNull(url, normalizeLanAddress(url, sender))
        }
    }

    @Test fun keepsProxyPathCaseAndExplicitPorts() {
        for (url in listOf("https://Media.Example.org", "https://jelly.example.org:443/Film%20Club",
            "http://192.168.1.50:8096", "https://192.168.1.50:8920/emby", "https://192.168.1.50",
            "http://nas.local", "http://10.43.0.1:80", "https://172.16.1.1:443")) {
            assertEquals(url, normalizeLanAddress(url, sender))
        }
    }

    @Test fun suppliesOnlyMissingDefaults() {
        assertEquals("http://192.168.1.50:8096", normalizeLanAddress(" 192.168.1.50/ ", sender))
        assertEquals("http://192.168.1.50:8000/base", normalizeLanAddress("192.168.1.50:8000/base/", sender))
        assertEquals("http://media.local", normalizeLanAddress("media.local/", sender))
        assertEquals("http://nas:9000", normalizeLanAddress("nas:9000", sender))
    }

    @Test fun redirectsOnlyUnusableOrOffSubnetBridgeHosts() {
        for (host in listOf("LOCALHOST", "0.0.0.0", "127.0.0.1", "127.0.2.3", "[::1]", "[::]",
            "172.17.0.3", "172.31.255.100", "10.42.1.8")) {
            assertEquals("https://$sender:8920/base", normalizeLanAddress("https://$host:8920/base", sender))
        }
        for (host in listOf("10.42.1.6", "172.19.2.6")) {
            assertEquals("http://$host:8096", normalizeLanAddress(host, host.dropLast(1) + "4"))
        }
    }

    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private fun DatagramSocket.probe(): DatagramPacket {
        soTimeout = 2500
        return DatagramPacket(ByteArray(128), 128).also(::receive)
    }
    private fun DatagramSocket.reply(probe: DatagramPacket, body: String) {
        val bytes = body.toByteArray()
        send(DatagramPacket(bytes, bytes.size, probe.socketAddress))
    }

    @Test fun udpClassifiesReorderedRepliesSkipsNoiseAndDeduplicates() = runBlocking {
        DatagramSocket(0, loopback).use { responder ->
            val result = async(Dispatchers.IO) {
                discoverLanMedia(responder.localPort, listOf(loopback), 650).toList()
            }
            val requests = List(2) { responder.probe() }.associateBy { String(it.data, 0, it.length) }
            assertEquals(setOf("who is EmbyServer?", "who is JellyfinServer?"), requests.keys)
            for ((key, brand) in listOf("Jellyfin" to jelly, "Emby" to emby)) {
                val request = requests.getValue("who is ${key}Server?")
                responder.reply(request, "?")
                repeat(2) {
                    responder.reply(request, """{"Address":"${brand.url}","Id":"one","Name":"${brand.name}"}""")
                }
            }
            assertEquals(listOf(emby, jelly), result.await().sortedBy { it.kind })
        }
    }

    @Test fun firstReplyDoesNotWaitForTimeoutAndCancellationReleasesBothPorts() = runBlocking {
        DatagramSocket(0, loopback).use { responder ->
            val first = async(Dispatchers.IO) {
                discoverLanMedia(responder.localPort, listOf(loopback), 15_000).first()
            }
            val requests = List(2) { responder.probe() }
            responder.reply(requests.first(), """{"Address":"${emby.url}"}""")
            assertEquals(emby.url, withTimeout(2500) { first.await() }.url)
            for (request in requests) {
                DatagramSocket(null).use { it.bind(InetSocketAddress(loopback, request.port)) }
            }
        }
    }
}

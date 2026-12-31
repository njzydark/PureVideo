package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.LanMediaServer
import dev.njzy.purevideo.ui.LanDiscoverySession
import dev.njzy.purevideo.ui.lanDiscoveryLabel
import org.junit.Assert.*
import org.junit.Test

class LanDiscoverySessionTest {
    private val emby = LanMediaServer(Kind.EMBY, "one", "Living room", "https://media.example.org")
    private val jelly = LanMediaServer(Kind.JELLYFIN, "one", "Library", "https://jelly.example.org")

    @Test fun sameIdAcrossBrandsAndEmptyIdFallbackAreStable() {
        val other = emby.copy(serverId = "", name = "A", url = "https://a.example.org")
        val session = LanDiscoverySession(emptyList())
        listOf(jelly, emby, other, other.copy(url = "HTTPS://A.EXAMPLE.ORG/"),
            emby.copy(url = "http://duplicate")).forEach(session::receive)
        assertEquals(listOf(other, emby, jelly), session.servers)
    }

    @Test fun headerCountsOnlyUnsavedServersAndKeepsSuggestions() {
        val session = LanDiscoverySession(listOf(SourceInstance(Kind.EMBY, "Saved", "HTTPS://MEDIA.EXAMPLE.ORG///")))
        assertNull(lanDiscoveryLabel(session.available))
        session.receive(emby)
        assertTrue(session.isSaved(emby))
        assertNull(lanDiscoveryLabel(session.available))
        session.receive(jelly)
        assertEquals("发现局域网 Jellyfin · Library", lanDiscoveryLabel(session.available))
        session.receive(emby.copy(serverId = "two", url = "https://another.example.org"))
        assertEquals("发现 2 台局域网影音服务", lanDiscoveryLabel(session.available))
        assertEquals(3, session.servers.size)
    }

    @Test fun unrelatedSourcesDoNotHideLanServers() {
        val session = LanDiscoverySession(listOf(SourceInstance(Kind.DAV, "Files", emby.url)))
        session.receive(emby)
        assertEquals("发现局域网 Emby · Living room", lanDiscoveryLabel(session.available))
    }

    @Test fun reverseArrivalOrderProducesTheSamePicker() {
        val servers = listOf(jelly, emby, emby.copy(name = "Second", serverId = "two", url = "https://b.example.org"))
        val forward = LanDiscoverySession(emptyList())
        val reverse = LanDiscoverySession(emptyList())
        servers.forEach(forward::receive)
        servers.reversed().forEach(reverse::receive)
        assertEquals(forward.servers, reverse.servers)
    }
}

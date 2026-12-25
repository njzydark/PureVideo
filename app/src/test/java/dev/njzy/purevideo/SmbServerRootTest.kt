package dev.njzy.purevideo

import com.rapid7.client.dcerpc.mssrvs.dto.NetShareInfo1
import dev.njzy.purevideo.core.source.buildSmbRootUrl
import dev.njzy.purevideo.core.source.parseSmbUrl
import dev.njzy.purevideo.core.source.requireSmbTarget
import dev.njzy.purevideo.core.source.smbShareEntries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbServerRootTest {
    @Test
    fun blankShareOpensServerRoot() {
        val url = buildSmbRootUrl("smb://nas:1445/", "  ")
        assertEquals("smb://nas:1445/", url)
        val server = parseSmbUrl(url)
        assertTrue(server.isServerRoot)
        assertEquals(1445, server.port)
        assertEquals("", server.path)
        assertEquals(server, parseSmbUrl("smb://nas:1445"))
        assertEquals("smb://[fd00::1]:1445/", buildSmbRootUrl("[fd00::1]:1445", ""))
    }

    @Test
    fun explicitShareKeepsExistingDirectoryBehavior() {
        val root = parseSmbUrl(buildSmbRootUrl("smb://nas/Media/", "", "4K Movies"))
        assertFalse(root.isServerRoot)
        assertEquals("Media", root.share)
        assertEquals("4K Movies", root.path)
        requireSmbTarget(root, parseSmbUrl("smb://NAS/media/4K%20Movies/film.mkv"))
        assertThrows(IllegalArgumentException::class.java) {
            requireSmbTarget(root, parseSmbUrl("smb://nas/Series/"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            requireSmbTarget(root, parseSmbUrl("smb://nas/"))
        }
    }

    @Test
    fun onlyVisibleDiskSharesBecomeFolders() {
        val root = parseSmbUrl("smb://nas:1445/")
        val entries = smbShareEntries(root, listOf(
            NetShareInfo1("影视 + 4K", 0, ""),
            NetShareInfo1("影视 + 4K", 0, "duplicate"),
            NetShareInfo1("IPC$", 0x80000003.toInt(), ""),
            NetShareInfo1("private$", 0, ""),
            NetShareInfo1("Printer", 1, ""),
            NetShareInfo1("..", 0, ""),
            NetShareInfo1("Invalid/Share", 0, ""),
        ))
        val entry = entries.single()
        assertTrue(entry.folder)
        assertEquals("影视 + 4K", entry.name)
        val target = parseSmbUrl(entry.id)
        assertEquals(entry.name, target.share)
        assertEquals("", target.path)
        assertEquals(1445, target.port)
        requireSmbTarget(root, target)
    }

    @Test
    fun clusterFlagsDoNotHideDiskSharesOrExposeSpecialShares() {
        val shares = listOf(
            NetShareInfo1("Files", 0x02000000, ""),
            NetShareInfo1("ScaleOut", 0x04000000, ""),
            NetShareInfo1("Dfs", 0x08000000, ""),
            NetShareInfo1("Printer", 0x02000001, ""),
            NetShareInfo1("Special", 0x82000000.toInt(), ""),
            NetShareInfo1("hidden$", 0x02000000, ""),
        )
        assertEquals(listOf("Files", "ScaleOut", "Dfs"),
            smbShareEntries(parseSmbUrl("smb://nas/"), shares).map { it.name })
    }

    @Test
    fun serverRootDoesNotAllowAnotherServerOrPort() {
        val root = parseSmbUrl("smb://nas/")
        for (target in listOf("smb://other/Media/", "smb://nas:1445/Media/")) {
            assertThrows(IllegalArgumentException::class.java) {
                requireSmbTarget(root, parseSmbUrl(target))
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            buildSmbRootUrl("nas", "", "Movies")
        }
    }
}

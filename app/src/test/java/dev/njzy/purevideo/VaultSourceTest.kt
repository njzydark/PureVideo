package dev.njzy.purevideo

import com.google.gson.Gson
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.storage.readSupportedSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VaultSourceTest {
    @Test fun unknownAndMissingKindsAreSkippedWithoutHidingKnownSources() {
        val gson = Gson()
        assertNull(gson.readSupportedSource("""{"kind":"FUTURE_UNSUPPORTED","name":"Unsupported"}"""))
        assertNull(gson.readSupportedSource("""{"name":"Missing"}"""))
        assertNull(gson.readSupportedSource("""{"kind":null}"""))
        val plugin = gson.readSupportedSource("""{"kind":"PLUGIN","name":"YouTube","pluginId":"youtube"}""")
        assertEquals(Kind.PLUGIN, plugin?.kind)
        assertEquals("youtube", plugin?.pluginId)
        assertEquals(true, plugin?.isPlugin)
        for (kind in Kind.entries) {
            assertEquals(kind, gson.readSupportedSource("""{"kind":"$kind","name":"Known"}""")?.kind)
        }
    }
}

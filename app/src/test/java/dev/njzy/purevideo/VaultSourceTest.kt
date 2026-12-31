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
        assertNull(gson.readSupportedSource("""{"kind":"PLUGIN","name":"Unsupported"}"""))
        assertNull(gson.readSupportedSource("""{"name":"Missing"}"""))
        assertNull(gson.readSupportedSource("""{"kind":null}"""))
        for (kind in Kind.entries) {
            assertEquals(kind, gson.readSupportedSource("""{"kind":"$kind","name":"Known"}""")?.kind)
        }
    }
}

package dev.njzy.purevideo

import dev.njzy.purevideo.core.plugin.*
import dev.njzy.purevideo.core.source.Failure
import java.io.File
import java.nio.file.Files
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class PluginCompatibilityTest {

    private val minimalScriptV1 =
        """
        globalThis.PureVideoPlugin = {
          getTabs() { return { tabs: [{ id: "home", name: "推荐" }] }; },
          getFeed() { return { sections: [{ name: "v1", entries: [] }], next: false }; }
        };
        """.trimIndent()

    private val minimalScriptV2 =
        """
        globalThis.PureVideoPlugin = {
          getTabs() { return { tabs: [{ id: "home", name: "推荐" }] }; },
          getFeed() { return { sections: [{ name: "v2", entries: [] }], next: false }; }
        };
        """.trimIndent()

    private fun baseManifest(
        id: String = "compat.demo",
        version: String = "1.0.0",
        minAppVersion: String = "",
        maxAppVersion: String = "",
        requiredHostCapabilities: List<String> = emptyList(),
        updateUrl: String = "",
        sha256: String = "",
    ) =
        PluginManifest(
            id = id,
            name = "Compat Demo",
            version = version,
            apiVersion = CURRENT_PLUGIN_API_VERSION,
            allowedDomains = listOf("api.example.com"),
            updateUrl = updateUrl,
            sha256 = sha256,
            minAppVersion = minAppVersion,
            maxAppVersion = maxAppVersion,
            requiredHostCapabilities = requiredHostCapabilities,
        )

    @Test
    fun strictSemver_handlesPrefixesTwoSegmentsPreReleaseAndBuildMetadata() {
        assertEquals(ParsedSemver(1, 2, 0), parseStrictSemver("v1.2"))
        assertEquals(ParsedSemver(1, 2, 0), parseStrictSemver("V1.2.0+build.42"))
        assertEquals(ParsedSemver(2, 0, 0, listOf("beta", "1")), parseStrictSemver("v2.0.0-beta.1"))
        assertNull(parseStrictSemver(""))
        assertNull(parseStrictSemver("1"))
        assertNull(parseStrictSemver("1.2.x"))
        assertNull(parseStrictSemver("1.2.3-"))
        assertNull(parseStrictSemver("1.2.3-beta..1"))

        // Core numeric ordering
        assertTrue(compareStrictSemver("1.2.10", "1.2.3") > 0)
        assertTrue(compareStrictSemver("v1.2", "1.2.0") == 0)
        assertTrue(compareStrictSemver("1.0.58+abc", "1.0.58+xyz") == 0)

        // SemVer 2.0.0 pre-release precedence
        assertTrue(compareStrictSemver("1.0.58", "1.0.58-beta.1") > 0)
        assertTrue(compareStrictSemver("1.0.58-alpha.1", "1.0.58-beta.1") < 0)
        assertTrue(compareStrictSemver("1.0.58-beta.2", "1.0.58-beta.10") < 0)
        assertTrue(compareStrictSemver("1.0.58-1", "1.0.58-beta") < 0)
        assertTrue(compareStrictSemver("1.0.58-rc.1", "1.0.58-rc.1.1") < 0)

        // Build variant suffix normalization
        assertEquals("1.0.58", resolveCurrentHostAppVersion("1.0.58-debug"))
        assertEquals("1.0.58", resolveCurrentHostAppVersion("1.0.58-preview"))
        assertEquals("1.0.58-beta.1", resolveCurrentHostAppVersion("1.0.58-beta.1"))
    }

    @Test
    fun evaluateCompatibility_enforcesMinMaxVersionAndCapabilitiesWithChineseMessages() {
        // 1. Legacy manifest with no new fields is 100% compatible
        val legacyOk = evaluatePluginCompatibility(baseManifest(), currentAppVersion = "1.0.58")
        assertTrue(legacyOk.isCompatible)
        assertEquals(PluginCompatibilityStatus.COMPATIBLE, legacyOk.status)

        // 2. minAppVersion boundary: exact match passes, lower fails, pre-release fails against stable min
        val exactMin = evaluatePluginCompatibility(baseManifest(minAppVersion = "v1.0.58"), currentAppVersion = "1.0.58")
        assertTrue(exactMin.isCompatible)

        val tooOld = evaluatePluginCompatibility(baseManifest(minAppVersion = "1.1.0"), currentAppVersion = "1.0.58")
        assertFalse(tooOld.isCompatible)
        assertEquals(PluginCompatibilityStatus.APP_VERSION_TOO_OLD, tooOld.status)
        assertEquals("需要 PureVideo v1.1.0 及以上版本，请先更新应用", tooOld.message)

        val preReleaseTooOld =
            evaluatePluginCompatibility(baseManifest(minAppVersion = "1.0.58"), currentAppVersion = "1.0.58-beta.1")
        assertFalse(preReleaseTooOld.isCompatible)
        assertEquals(PluginCompatibilityStatus.APP_VERSION_TOO_OLD, preReleaseTooOld.status)

        // 3. maxAppVersion gate
        val tooNew = evaluatePluginCompatibility(baseManifest(maxAppVersion = "1.0.50"), currentAppVersion = "1.0.58")
        assertFalse(tooNew.isCompatible)
        assertEquals(PluginCompatibilityStatus.APP_VERSION_TOO_NEW, tooNew.status)
        assertTrue(tooNew.message.contains("v1.0.50"))
        assertTrue(tooNew.message.contains("v1.0.58"))

        // 4. Contradictory range
        val invalidRange =
            evaluatePluginCompatibility(
                baseManifest(minAppVersion = "2.0.0", maxAppVersion = "1.5.0"),
                currentAppVersion = "1.8.0",
            )
        assertFalse(invalidRange.isCompatible)
        assertEquals(PluginCompatibilityStatus.INVALID_CONSTRAINT, invalidRange.status)

        // 5. Required host capabilities (case-insensitive match + missing list)
        val capsOk =
            evaluatePluginCompatibility(
                baseManifest(
                    requiredHostCapabilities =
                        listOf("QuickJS", "sabr", "stage_scene", "native_light_sampler", "dual_wings", "spatial_gestures"),
                ),
                currentAppVersion = "1.0.58",
                hostCapabilities = DEFAULT_HOST_CAPABILITIES,
            )
        assertTrue(capsOk.isCompatible)

        val missingCaps =
            evaluatePluginCompatibility(
                baseManifest(requiredHostCapabilities = listOf("quickjs", "hand_tracking", "director_track")),
                currentAppVersion = "1.0.58",
                hostCapabilities = DEFAULT_HOST_CAPABILITIES,
            )
        assertFalse(missingCaps.isCompatible)
        assertEquals(PluginCompatibilityStatus.MISSING_CAPABILITIES, missingCaps.status)
        assertEquals(listOf("hand_tracking", "director_track"), missingCaps.missingCapabilities)
        assertTrue(missingCaps.message.contains("hand_tracking"))
        assertTrue(missingCaps.message.contains("director_track"))
    }

    @Test
    fun legacyManifestParsing_keepsYouTubeV134AndMinimalV1Manifests100PercentCompatible() {
        val minimalJson =
            """{"id":"legacy.src","name":"Legacy","version":"1.3.4","apiVersion":1,"allowedDomains":["example.com"]}"""
        val parsed = parsePluginManifestJson(minimalJson)
        assertEquals("", parsed.minAppVersion)
        assertEquals("", parsed.maxAppVersion)
        assertTrue(parsed.requiredHostCapabilities.isEmpty())
        assertNull(validatePluginManifest(parsed))
        assertTrue(evaluatePluginCompatibility(parsed, currentAppVersion = "1.0.58").isCompatible)

        // Also validate the real bundled YouTube catalog asset remains 100% parseable & compatible
        val ytAsset = File("src/main/assets/plugin_catalog/youtube.pvplugin.json")
        if (ytAsset.isFile) {
            val bundle = parsePluginBundleJson(ytAsset.readText(Charsets.UTF_8))
            assertTrue(evaluatePluginCompatibility(bundle.manifest, currentAppVersion = "1.0.58").isCompatible)
        }
    }

    @Test
    fun pluginManager_gatesCatalogUrlLocalInstallAndProtectsInstalledVersionDuringHotUpdate() {
        val tmpDir = Files.createTempDirectory("pv_compat_mgr_test").toFile()
        try {
            val remotePayloads = mutableMapOf<String, String>()
            val mockClient =
                OkHttpClient.Builder()
                    .addInterceptor(
                        Interceptor { chain ->
                            val url = chain.request().url.toString()
                            val body = remotePayloads[url]
                            if (body != null) {
                                Response.Builder()
                                    .request(chain.request())
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(200)
                                    .message("OK")
                                    .body(body.toResponseBody("application/json".toMediaType()))
                                    .build()
                            } else {
                                Response.Builder()
                                    .request(chain.request())
                                    .protocol(Protocol.HTTP_1_1)
                                    .code(404)
                                    .message("Not Found")
                                    .body("".toResponseBody("text/plain".toMediaType()))
                                    .build()
                            }
                        }
                    )
                    .build()

            val updateUrl = "https://api.example.com/plugin-update.pvplugin.json"
            val manager =
                PluginManager(
                    pluginsRootDir = tmpDir,
                    storageBackend = InMemoryPluginStorageBackend(),
                    httpClient = mockClient,
                    currentAppVersion = "1.0.58",
                    hostCapabilities = DEFAULT_HOST_CAPABILITIES,
                )

            // 1. Install working v1.0.0
            val m1 =
                baseManifest(
                    id = "demo.gated",
                    version = "1.0.0",
                    minAppVersion = "1.0.50",
                    requiredHostCapabilities = listOf(HOST_CAP_QUICKJS, HOST_CAP_STAGE_SCENE),
                    updateUrl = updateUrl,
                    sha256 = computeSha256Hex(minimalScriptV1),
                )
            val rec1 = manager.installFromBundle(PluginPackageBundle(m1, minimalScriptV1))
            assertEquals("1.0.0", rec1.manifest.version)

            // 2. Remote v2.0.0 requires PureVideo v2.0.0 -> checkForUpdate reports incompatible, applyHotUpdate refuses & keeps v1.0.0 intact!
            val m2TooNewApp =
                baseManifest(
                    id = "demo.gated",
                    version = "2.0.0",
                    minAppVersion = "2.0.0",
                    updateUrl = updateUrl,
                    sha256 = computeSha256Hex(minimalScriptV2),
                )
            remotePayloads[updateUrl] = encodePluginBundleJson(m2TooNewApp, minimalScriptV2)

            val checkRes = manager.checkForUpdate("demo.gated")
            assertTrue(checkRes.hasUpdate)
            assertFalse(checkRes.compatible)
            assertFalse(checkRes.canApplyUpdate)
            assertTrue(checkRes.message.contains("需要 PureVideo v2.0.0 及以上版本，请先更新应用"))

            try {
                manager.applyHotUpdate("demo.gated")
                fail("Expected incompatible hot update to be rejected")
            } catch (e: Failure) {
                assertEquals("需要 PureVideo v2.0.0 及以上版本，请先更新应用", e.label)
            }
            // Existing working v1.0.0 MUST remain intact on disk and executable!
            val stillV1 = manager.getInstalled("demo.gated")
            assertNotNull(stillV1)
            assertEquals("1.0.0", stillV1!!.manifest.version)
            assertEquals("v1", manager.getOrCreateRuntime("demo.gated", "s1").getFeed("home").sections.first().name)

            // 3. Remote v2.0.1 requires missing host capability -> also rejected without touching v1.0.0
            val m2MissingCap =
                baseManifest(
                    id = "demo.gated",
                    version = "2.0.1",
                    minAppVersion = "1.0.58",
                    requiredHostCapabilities = listOf("hand_tracking"),
                    updateUrl = updateUrl,
                    sha256 = computeSha256Hex(minimalScriptV2),
                )
            remotePayloads[updateUrl] = encodePluginBundleJson(m2MissingCap, minimalScriptV2)
            val checkCap = manager.checkForUpdate("demo.gated")
            assertFalse(checkCap.compatible)
            assertFalse(checkCap.canApplyUpdate)
            assertTrue(checkCap.message.contains("hand_tracking"))
            try {
                manager.applyHotUpdate("demo.gated")
                fail("Expected missing capability hot update to be rejected")
            } catch (e: Failure) {
                assertTrue(e.label.contains("hand_tracking"))
            }
            assertEquals("1.0.0", manager.getInstalled("demo.gated")!!.manifest.version)

            // 4. Compatible remote v1.1.0 succeeds cleanly
            val m11 =
                baseManifest(
                    id = "demo.gated",
                    version = "1.1.0",
                    minAppVersion = "1.0.58",
                    requiredHostCapabilities = listOf(HOST_CAP_QUICKJS, HOST_CAP_NATIVE_LIGHT_SAMPLER),
                    updateUrl = updateUrl,
                    sha256 = computeSha256Hex(minimalScriptV2),
                )
            remotePayloads[updateUrl] = encodePluginBundleJson(m11, minimalScriptV2)
            val checkOk = manager.checkForUpdate("demo.gated")
            assertTrue(checkOk.hasUpdate)
            assertTrue(checkOk.compatible)
            assertTrue(checkOk.canApplyUpdate)
            val updated = manager.applyHotUpdate("demo.gated")
            assertEquals("1.1.0", updated.manifest.version)
            assertEquals("v2", manager.getOrCreateRuntime("demo.gated", "s1").getFeed("home").sections.first().name)

            // 5. Catalog, URL, and raw local import all enforce the same gate
            val badManifest =
                baseManifest(
                    id = "demo.future",
                    version = "1.0.0",
                    minAppVersion = "9.9.0",
                    sha256 = computeSha256Hex(minimalScriptV1),
                )
            val badBundleJson = encodePluginBundleJson(badManifest, minimalScriptV1)
            remotePayloads["https://api.example.com/future.pvplugin.json"] = badBundleJson

            try {
                manager.installFromCatalogItem(PluginCatalogItem("future.pvplugin.json", badManifest, minimalScriptV1))
                fail("Catalog install must reject incompatible plugin")
            } catch (e: Failure) {
                assertEquals("需要 PureVideo v9.9.0 及以上版本，请先更新应用", e.label)
            }
            try {
                manager.installFromUrl("https://api.example.com/future.pvplugin.json")
                fail("URL install must reject incompatible plugin")
            } catch (e: Failure) {
                assertEquals("需要 PureVideo v9.9.0 及以上版本，请先更新应用", e.label)
            }
            try {
                manager.installFromRawText(badBundleJson)
                fail("Local raw install must reject incompatible plugin")
            } catch (e: Failure) {
                assertEquals("需要 PureVideo v9.9.0 及以上版本，请先更新应用", e.label)
            }
            assertNull(manager.getInstalled("demo.future"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}

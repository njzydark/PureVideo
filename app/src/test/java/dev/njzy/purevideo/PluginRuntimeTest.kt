package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.plugin.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PluginRuntimeTest {

    private fun testManifest(
        id: String = "demo.plugin",
        version: String = "1.0.0",
        domains: List<String> = listOf("api.example.com", "cdn.example.com"),
        updateUrl: String = "",
        sha256: String = "",
    ) =
        PluginManifest(
            id = id,
            name = "Demo Plugin",
            version = version,
            apiVersion = CURRENT_PLUGIN_API_VERSION,
            description = "Test JS plugin",
            author = "PureVideo Tests",
            accentColor = "#4C9AFF",
            allowedDomains = domains,
            capabilities =
                PluginCapabilities(
                    tabs = true,
                    search = true,
                    detail = true,
                    channel = true,
                    auth = true,
                    guestBrowse = true,
                    progressSync = true,
                    qualitySwitch = true,
                    leftRail = true,
                ),
            updateUrl = updateUrl,
            sha256 = sha256,
        )

    @Test
    fun quickJsEngine_evaluatesEs2023AsyncPromiseAndEmojiUtf8() {
        val storage = InMemoryPluginStorageBackend()
        val bridge = PureVideoHostBridge(testManifest(), "src1", storage)
        QuickJsEngine(bridge).use { engine ->
            engine.eval(PUREVIDEO_JS_PRELUDE, "<prelude>")
            val out =
                engine.eval(
                    """
                    (async () => {
                      const sha1 = purevideo.crypto.sha1Hex("hello");
                      const sha256 = purevideo.crypto.sha256Hex("hello");
                      const title = "🎬 4K 影院 · PureVideo 🚀";
                      const enc = purevideo.crypto.base64Encode(title);
                      const dec = purevideo.crypto.base64Decode(enc);
                      return { sha1, sha256, dec };
                    })()
                    """.trimIndent(),
                    "<test-async>",
                )
            assertTrue("Expected SHA-1 hex in $out", out.contains("aaf4c61ddcc5e8a2dabede0f3b482cd9aea9434d"))
            assertTrue("Expected SHA-256 hex in $out", out.contains("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"))
            assertTrue("Expected lossless emoji UTF-8 in $out", out.contains("🎬 4K 影院 · PureVideo 🚀"))
        }
    }

    @Test
    fun quickJsEngine_interruptsInfiniteLoopWithinTimeout() {
        val bridge = PureVideoHostBridge(testManifest(), "src1", InMemoryPluginStorageBackend())
        QuickJsEngine(bridge).use { engine ->
            val started = System.nanoTime()
            try {
                engine.eval("while (true) {}", "<loop>", timeoutMs = 150L)
                fail("Expected timeout exception")
            } catch (e: QuickJsException) {
                val elapsedMs = (System.nanoTime() - started) / 1_000_000L
                assertTrue("Interrupt should abort promptly, elapsed=${elapsedMs}ms", elapsedMs < 3_000L)
            }
        }
    }

    @Test
    fun domainAllowlist_blocksSpoofingIpAndLocalhostAndEnforcesInSandbox() {
        val domains = listOf("youtube.com", "*.googleapis.com")
        assertTrue(isHostAllowedByPluginManifest("youtube.com", domains))
        assertTrue(isHostAllowedByPluginManifest("www.youtube.com", domains))
        assertTrue(isHostAllowedByPluginManifest("youtubei.googleapis.com", domains))
        assertFalse(isHostAllowedByPluginManifest("evil-youtube.com", domains))
        assertFalse(isHostAllowedByPluginManifest("youtube.com.evil.org", domains))
        assertFalse(isHostAllowedByPluginManifest("localhost", domains))
        assertFalse(isHostAllowedByPluginManifest("127.0.0.1", domains))
        assertFalse(isHostAllowedByPluginManifest("192.168.1.10", domains))
        assertFalse(isHostAllowedByPluginManifest("[::1]", domains))

        val transport =
            object : PluginHttpTransport {
                override fun execute(req: PluginHttpRequest, allowedDomains: List<String>): PluginHttpResponse {
                    val host = java.net.URI(req.url).host.orEmpty()
                    if (!isHostAllowedByPluginManifest(host, allowedDomains)) {
                        throw SecurityException("Blocked domain: $host")
                    }
                    return PluginHttpResponse(200, true, req.url, emptyMap(), """{"ok":true}""")
                }
            }
        val bridge = PureVideoHostBridge(testManifest(domains = listOf("api.example.com")), "s1", InMemoryPluginStorageBackend(), http = transport)
        QuickJsEngine(bridge).use { engine ->
            engine.eval(PUREVIDEO_JS_PRELUDE, "<prelude>")
            val allowedResp = engine.eval("""purevideo.http.get("https://api.example.com/v1").status""")
            assertEquals("200", allowedResp)

            val blockedMsg =
                engine.eval(
                    """
                    (function() {
                      try {
                        purevideo.http.get("https://evil.example.org/steal");
                        return "UNEXPECTED_ALLOW";
                      } catch (e) {
                        return String(e);
                      }
                    })()
                    """.trimIndent(),
                )
            assertTrue("Expected domain block error, got: $blockedMsg", blockedMsg.contains("Blocked domain"))
        }
    }

    @Test
    fun storageNamespaces_areStrictlyIsolatedAcrossPluginsAndSources() {
        val backend = InMemoryPluginStorageBackend()
        val bridgeA1 = PureVideoHostBridge(testManifest(id = "plugin.a"), "src1", backend)
        val bridgeA2 = PureVideoHostBridge(testManifest(id = "plugin.a"), "src2", backend)
        val bridgeB1 = PureVideoHostBridge(testManifest(id = "plugin.b"), "src1", backend)

        QuickJsEngine(bridgeA1).use { e ->
            e.eval(PUREVIDEO_JS_PRELUDE)
            e.eval("""purevideo.storage.set("token", "secret-a1")""")
            assertEquals("secret-a1", e.eval("""purevideo.storage.get("token")"""))
        }
        QuickJsEngine(bridgeA2).use { e ->
            e.eval(PUREVIDEO_JS_PRELUDE)
            assertEquals("", e.eval("""purevideo.storage.get("token")"""))
            e.eval("""purevideo.storage.set("token", "secret-a2")""")
        }
        QuickJsEngine(bridgeB1).use { e ->
            e.eval(PUREVIDEO_JS_PRELUDE)
            assertEquals("", e.eval("""purevideo.storage.get("token")"""))
        }
        assertEquals("secret-a1", backend.get("plugin.a:src1", "token"))
        assertEquals("secret-a2", backend.get("plugin.a:src2", "token"))
    }

    @Test
    fun logRedaction_stripsCookiesAuthAndTokens() {
        val raw = "Cookie: SAPISID=abc123; Authorization: SAPISIDHASH 1700_deadbeef; access_token=ya29.secret; po_token=xyz999"
        val clean = redactSensitiveForPluginLog(raw)
        assertFalse(clean.contains("abc123"))
        assertFalse(clean.contains("ya29.secret"))
        assertFalse(clean.contains("xyz999"))
        assertTrue(clean.contains("<redacted>"))
    }

    @Test
    fun pluginManager_installsHotUpdatesAndUninstallsWithStorageWipe() {
        val tmpDir = Files.createTempDirectory("pv_plugin_test").toFile()
        try {
            val storage = InMemoryPluginStorageBackend()
            val clearedPlugins = mutableListOf<String>()
            val manager =
                PluginManager(
                    pluginsRootDir = tmpDir,
                    storageBackend = storage,
                    onClearAllPluginStorage = { pid ->
                        clearedPlugins += pid
                        storage.clear("$pid:src1")
                    },
                )

            val scriptV1 =
                """
                globalThis.PureVideoPlugin = {
                  getTabs() {
                    return {
                      tabs: [
                        { id: "home", name: "推荐", refreshLabel: "换一换" },
                        { id: "me", name: "我的", hasLeftRail: true }
                      ],
                      personalRail: [{ id: "history", label: "历史记录" }]
                    };
                  },
                  getFeed(args) {
                    purevideo.storage.set("lastTab", args.tabId);
                    return {
                      sections: [{ name: "推荐", entries: [{ id: "v1", name: "Video v1", duration: 60000 }], wide: true, grid: true, action: "detail" }],
                      next: false
                    };
                  },
                  getDetail(args) {
                    return { hero: { id: args.itemId, name: "Detail " + args.itemId, note: "v1 desc" }, sections: [] };
                  },
                  resolvePlayback(args) {
                    return {
                      transport: "PROGRESSIVE",
                      videoUrl: "https://cdn.example.com/v1.mp4",
                      durationMs: 60000,
                      videoOptions: [{ itag: 137, height: 1080, codecs: "avc1.640028", url: "https://cdn.example.com/v1.mp4" }]
                    };
                  }
                };
                """.trimIndent()

            val m1 = testManifest(id = "sample.video", version = "1.0.0", sha256 = computeSha256Hex(scriptV1))
            // Bad SHA-256 must be rejected
            try {
                manager.installFromBundle(PluginPackageBundle(m1.copy(sha256 = "0".repeat(64)), scriptV1))
                fail("Expected SHA-256 verification failure")
            } catch (_: Exception) {
            }

            // Valid install
            val rec1 = manager.installFromBundle(PluginPackageBundle(m1, scriptV1))
            assertEquals("1.0.0", rec1.manifest.version)
            val src = SourceInstance(Kind.PLUGIN, "Sample", id = "src1", pluginId = "sample.video")
            val adapter = PluginSourceClient(src, manager)

            val feed1 = adapter.page("home")
            assertEquals("Video v1", feed1.sections.first().entries.first().name)
            assertEquals("home", storage.get("sample.video:src1", "lastTab"))

            val target1 = adapter.play(Entry("v1", "Video v1"))
            assertEquals("https://cdn.example.com/v1.mp4", target1.url)
            assertEquals(1, target1.videoOptions.size)

            // Hot update to v1.1.0 without restarting app
            val scriptV2 = scriptV1.replace("Video v1", "Video v2-hot")
            val m2 = testManifest(id = "sample.video", version = "1.1.0", sha256 = computeSha256Hex(scriptV2))
            val rec2 = manager.installFromBundle(PluginPackageBundle(m2, scriptV2))
            assertEquals("1.1.0", rec2.manifest.version)
            val feed2 = adapter.page("home")
            assertEquals("Video v2-hot", feed2.sections.first().entries.first().name)

            // Uninstall wipes script dir and Vault storage
            manager.uninstall("sample.video")
            assertNull(manager.getInstalled("sample.video"))
            assertEquals(listOf("sample.video"), clearedPlugins)
            assertNull(storage.get("sample.video:src1", "lastTab"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun progressReporter_enforcesMinPositionPeriodicPauseDebounceAndDedup() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val events = CopyOnWriteArrayList<Triple<Long, String, String>>()
            val reporter =
                PluginProgressReporter(
                    itemId = "vid123",
                    durationMs = 600_000L,
                    trackingToken = "tok1",
                    scope = scope,
                    onSubmit = { _, pos, _, state, tok -> events.add(Triple(pos, state, tok)) },
                    minPositionMs = 3_000L,
                    periodicIntervalMs = 240_000L,
                    pauseDebounceMs = 10_000L,
                )
            // Under 3s ignored
            reporter.tick(1_000L, 2_000L, isPlaying = true, isReady = true)
            assertEquals(0, events.size)
            // First valid playback report at 5s
            reporter.tick(5_000L, 5_000L, isPlaying = true, isReady = true)
            delay(20)
            assertEquals(1, events.size)
            assertEquals(5_000L, events[0].first)
            // Within 4 min interval: no duplicate periodic report
            reporter.tick(120_000L, 120_000L, isPlaying = true, isReady = true)
            assertEquals(1, events.size)
            // Pause for 5s then resume: cancels pause report
            reporter.tick(130_000L, 130_000L, isPlaying = false, isReady = true)
            reporter.tick(135_000L, 130_000L, isPlaying = false, isReady = true)
            reporter.tick(136_000L, 131_000L, isPlaying = true, isReady = true)
            assertEquals(1, events.size)
            // Pause for >= 10s: emits paused report once
            reporter.tick(140_000L, 135_000L, isPlaying = false, isReady = true)
            reporter.tick(151_000L, 135_000L, isPlaying = false, isReady = true)
            delay(20)
            assertEquals(2, events.size)
            assertEquals("paused", events[1].second)
            // Terminal ended report forces full duration
            reporter.reportTerminal(160_000L, 595_000L, ended = true)
            delay(20)
            assertEquals(3, events.size)
            assertEquals(600_000L, events[2].first)
            assertEquals("ended", events[2].second)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun webViewChallenge_scopesSessionKeyForwardsOptionsAndCleansUpOnUninstall() {
        val capturedReqs = mutableListOf<PluginWebViewChallengeRequest>()
        val destroyedPrefixes = mutableListOf<String>()
        val mockRunner =
            object : PluginWebViewChallengeRunner {
                override fun evalChallenge(req: PluginWebViewChallengeRequest): PluginWebViewChallengeResult {
                    capturedReqs.add(req)
                    return PluginWebViewChallengeResult(ok = true, value = "challenge-ok")
                }

                override fun destroySessionsByPrefix(prefix: String) {
                    destroyedPrefixes.add(prefix)
                }
            }

        val tmpDir = Files.createTempDirectory("pv_wv_test").toFile()
        try {
            val mgr =
                PluginManager(
                    pluginsRootDir = tmpDir,
                    storageBackend = InMemoryPluginStorageBackend(),
                    webViewChallengeRunner = mockRunner,
                )
            val script =
                """
                globalThis.PureVideoPlugin = {
                  getTabs() { return { tabs: [{ id: "home", name: "推荐" }] }; },
                  getFeed() {
                    var ok = purevideo.webview.evalChallenge({
                      url: "https://api.example.com/",
                      sessionKey: "bg_minter",
                      userAgent: "CustomUA/1.0",
                      resetSession: true,
                      script: "window.__pvResolve('ok');"
                    });
                    return { sections: [{ name: ok.value, entries: [] }] };
                  }
                };
                """.trimIndent()
            val manifest = testManifest(id = "wv.plugin", sha256 = computeSha256Hex(script))
            mgr.installFromBundle(PluginPackageBundle(manifest, script))

            val rt = mgr.getOrCreateRuntime("wv.plugin", "src42")
            val page = rt.getFeed("home")
            assertEquals("challenge-ok", page.sections.first().name)
            assertEquals(1, capturedReqs.size)
            assertEquals("wv.plugin:src42:bg_minter", capturedReqs[0].sessionKey)
            assertEquals("CustomUA/1.0", capturedReqs[0].userAgent)
            assertTrue(capturedReqs[0].resetSession)

            // Disallowed challenge domain must be blocked
            val bridge = PureVideoHostBridge(manifest, "src42", InMemoryPluginStorageBackend(), webViewChallenge = mockRunner)
            QuickJsEngine(bridge).use { eng ->
                eng.eval(PUREVIDEO_JS_PRELUDE)
                val blocked =
                    eng.eval(
                        """
                        (function() {
                          try {
                            purevideo.webview.evalChallenge({ url: "https://evil.org/", script: "1" });
                            return "UNEXPECTED";
                          } catch (e) { return String(e); }
                        })()
                        """.trimIndent(),
                    )
                assertTrue("Expected domain block, got: $blocked", blocked.contains("blocked"))
            }

            // Uninstall must destroy persistent WebView sessions for the plugin
            mgr.uninstall("wv.plugin")
            assertTrue(destroyedPrefixes.contains("wv.plugin:"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun preludeAtobBtoa_preservesArbitraryRawBytesLosslessly() {
        val bridge = PureVideoHostBridge(testManifest(), "src1", InMemoryPluginStorageBackend())
        QuickJsEngine(bridge).use { engine ->
            engine.eval(PUREVIDEO_JS_PRELUDE, "<prelude>")
            val ok =
                engine.eval(
                    """
                    (function() {
                      var raw = "";
                      for (var i = 0; i < 256; i++) raw += String.fromCharCode(i);
                      var roundTrip = atob(btoa(raw));
                      if (roundTrip.length !== 256) return "LEN_MISMATCH:" + roundTrip.length;
                      for (var j = 0; j < 256; j++) {
                        if (roundTrip.charCodeAt(j) !== j) return "BYTE_MISMATCH:" + j;
                      }
                      return "OK";
                    })()
                    """.trimIndent(),
                )
            assertEquals("OK", ok)
        }
    }

    @Test
    fun redactSensitiveForPluginLog_masksOAuthDeviceAndSecretFields() {
        val raw = "POST token client_secret=SecVal123 device_code=DevCode999 user_code=ABCD-EFGH access_token=ya29.abc refresh_token=1//xyz"
        val masked = redactSensitiveForPluginLog(raw)
        assertFalse(masked.contains("SecVal123"))
        assertFalse(masked.contains("DevCode999"))
        assertFalse(masked.contains("ABCD-EFGH"))
        assertFalse(masked.contains("ya29.abc"))
        assertFalse(masked.contains("1//xyz"))
        assertTrue(masked.contains("client_secret=<redacted>"))
        assertTrue(masked.contains("device_code=<redacted>"))
        assertTrue(masked.contains("user_code=<redacted>"))
    }

    @Test
    fun liveControlMetaAndPluginAuthErrorHelpersFormatCleanly() {
        // Bilibili live appends 人看过
        assertEquals(
            "主播A  ·  游戏  ·  1.2万人看过",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                dev.njzy.purevideo.core.model.Kind.BILI,
                authorName = "主播A",
                areaName = "游戏",
                subtitle = "1.2万",
            ),
        )
        // YouTube / Plugin live must NOT duplicate authorName or append 人看过
        assertEquals(
            "Marvel Entertainment · 632人正在观看 · 直播中",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                dev.njzy.purevideo.core.model.Kind.PLUGIN,
                authorName = "Marvel Entertainment",
                areaName = "",
                subtitle = "Marvel Entertainment · 632人正在观看 · 直播中",
            ),
        )
        assertEquals(
            "BBC News  ·  2850人正在观看 · 直播中",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                dev.njzy.purevideo.core.model.Kind.PLUGIN,
                authorName = "BBC News",
                areaName = "",
                subtitle = "2850人正在观看 · 直播中",
            ),
        )

        // QuickJsException LOGIN_REQUIRED surfaces redacted plugin message (without raw JS stack frames) and triggers auth CTA
        val formatted =
            dev.njzy.purevideo.ui.formatPluginTaskException(
                QuickJsException(
                    "Error: YouTube 触发游客反爬验证（LOGIN_REQUIRED），请扫码登录账号后继续播放 token=abc123\n" +
                        "    at resolvePlayback (youtube/plugin.js:3232:19)\n" +
                        "    at call (native)"
                )
            )
        assertNotNull(formatted)
        assertTrue(formatted!!.contains("LOGIN_REQUIRED"))
        assertFalse(formatted.contains("abc123"))
        assertFalse(formatted.contains("at resolvePlayback"))
        assertFalse(formatted.contains("plugin.js"))
        assertTrue(dev.njzy.purevideo.ui.isPluginAuthRequiredError(formatted))
        assertFalse(dev.njzy.purevideo.ui.isPluginAuthRequiredError("网络连接超时"))
    }

    @Test
    fun hdArtworkMaxDimAndPluginLiveChatDanmakuMappingAndCapabilitiesWork() {
        // 1. HD cover decode budget: hq720 / maxresdefault / sddefault get 1280px instead of 720px blur
        assertEquals(1280, dev.njzy.purevideo.ui.resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/hq720.jpg"))
        assertEquals(1280, dev.njzy.purevideo.ui.resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/maxresdefault.jpg"))
        assertEquals(1280, dev.njzy.purevideo.ui.resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/hq720_live.jpg?sqp=1"))
        assertEquals(2048, dev.njzy.purevideo.ui.resolveArtDecodeMaxDim("https://emby.local/Items/1/Images/Backdrop/0"))
        assertEquals(960, dev.njzy.purevideo.ui.resolveArtDecodeMaxDim("https://example.com/poster.jpg"))

        // 2. Live chat batch maps cleanly to staggered DanmakuEngine items with SuperChat elevation
        val msgs =
            listOf(
                PluginLiveChatMessage(id = "1", authorName = "Alice", text = "Hello!", color = 0xFFFFFF, mode = 1),
                PluginLiveChatMessage(id = "2", authorName = "Bob", text = "Amazing 4K!", color = 0xFFD54F, highlightLabel = "$5.00", mode = 1),
            )
        val dans = dev.njzy.purevideo.ui.mapPluginLiveChatToDanmaku(msgs, baseClockMs = 10_000L, pollIntervalMs = 3_000L)
        assertEquals(2, dans.size)
        assertEquals("Hello!", dans[0].text)
        assertEquals(1, dans[0].mode)
        assertTrue("Expected staggered timestamps", dans[1].at > dans[0].at)
        assertEquals("[$5.00] Bob: Amazing 4K!", dans[1].text)
        assertEquals(5, dans[1].mode)

        // 3. Manifest capability parsing defaults new v1.3 fields to false for backward compatibility
        val minimalManifest =
            parsePluginManifestJson(
                """{"id":"legacy.v1","name":"Legacy","version":"1.0.0","apiVersion":1,"allowedDomains":["example.com"],"capabilities":{"tabs":true}}"""
            )
        assertFalse(minimalManifest.capabilities.interactions)
        assertFalse(minimalManifest.capabilities.comments)
        assertFalse(minimalManifest.capabilities.liveChat)
    }

    @Test
    fun pluginDualWingsPersistenceDecoupledBottomBarAutoNextAndCommentLikeWork() {
        // 1. Tier 3 GlobalCinemaPrefs pluginDualWings persistence & legacy JSON backward compatibility
        val legacy = dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson("""{"biliDualWings":true}""")!!
        assertFalse(legacy.pluginDualWings)
        assertTrue(legacy.biliDualWings)

        val savedFromPlugin =
            dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs(
                p = dev.njzy.purevideo.core.model.Prefs(pluginDualWings = true),
                isPlugin = true,
                previousBiliDualWings = true,
            )
        assertTrue(savedFromPlugin.pluginDualWings)
        assertTrue("Editing in plugin must preserve Bilibili dual-wings pref", savedFromPlugin.biliDualWings)

        val savedFromEmby =
            dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs(
                p = dev.njzy.purevideo.core.model.Prefs(pluginDualWings = false),
                isPlugin = false,
                previousPluginDualWings = true,
            )
        assertTrue("Editing in Emby must preserve prior pluginDualWings flag", savedFromEmby.pluginDualWings)

        val appliedPlugin =
            dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs(
                base = dev.njzy.purevideo.core.model.Prefs(),
                global = savedFromPlugin,
                isBili = false,
                isPlugin = true,
            )
        assertTrue(appliedPlugin.pluginDualWings)
        assertFalse(appliedPlugin.biliDualWings)

        // 2. Auto-open, toggle & persistent decoupling from bottom control bar (100% Bilibili parity)
        assertTrue(dev.njzy.purevideo.core.model.shouldAutoOpenPluginDualWings(true, false, true, true))
        assertFalse(dev.njzy.purevideo.core.model.shouldAutoOpenPluginDualWings(true, true, true, true))
        assertFalse(dev.njzy.purevideo.core.model.shouldAutoOpenPluginDualWings(true, false, true, false))

        assertEquals(
            Triple("详情", "评论", true),
            dev.njzy.purevideo.core.model.resolvePluginDualWingsToggle("", "", hasComments = true, hasQuality = true),
        )
        assertEquals(
            Triple("", "", false),
            dev.njzy.purevideo.core.model.resolvePluginDualWingsToggle("详情", "评论", hasComments = true, hasQuality = true),
        )

        val persistent =
            dev.njzy.purevideo.ui.isPersistentPluginDualWingsActive(
                isPlugin = true,
                isLive = false,
                pluginDualWingsPref = true,
                panel = "评论",
                leftPanel = "详情",
            )
        assertTrue(persistent)
        assertFalse(dev.njzy.purevideo.ui.hasBlockingPlayerDrawer("评论", "详情", persistent))
        // Tapping video screen with persistent plugin Dual Wings hides/shows ONLY the bottom bar!
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.HIDE_CONTROLS,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = persistent,
                locked = false,
                visible = true,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.SHOW_CONTROLS,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = persistent,
                locked = false,
                visible = false,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        assertFalse(
            dev.njzy.purevideo.ui.resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = false,
                locked = false,
                panel = "评论",
                leftPanel = "详情",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
                persistentBiliDualWings = persistent,
            )
        )
        // Persistent plugin Dual Wings also stay non-blocking for v1.0.56 deterministic auto-hide
        // and persistent pause HUD pill once the bottom control bar is hidden.
        val blockingWithPluginWings = dev.njzy.purevideo.ui.hasBlockingPlayerDrawer("评论", "详情", persistent)
        assertFalse(blockingWithPluginWings)
        assertEquals(
            dev.njzy.purevideo.ui.PlayerControlsAutoHideDecision.AUTO_HIDE,
            dev.njzy.purevideo.ui.resolvePlayerControlsAutoHide(
                visible = true,
                locked = false,
                activePlaying = true,
                elapsedSinceLastTouchMs = dev.njzy.purevideo.ui.PLAYER_CONTROLS_AUTO_HIDE_MS,
                hasBlockingDrawer = blockingWithPluginWings,
                hasBottomPopoverOpen = false,
                isTimelineScrubbing = false,
                autoNextCountdownSec = 0,
                hasError = false,
            ),
        )
        assertEquals(
            dev.njzy.purevideo.ui.SpatialGestureHudState.PlayPauseToggle(playing = false, seq = 0),
            dev.njzy.purevideo.ui.resolveEffectiveGestureHudState(
                rawHudState = dev.njzy.purevideo.ui.SpatialGestureHudState.Hidden,
                persistentPauseHudEnabled = true,
                isPlaying = false,
                bottomBarVisuallyOpen = blockingWithPluginWings,
                hasBlockingOverlay = blockingWithPluginWings,
                hasError = false,
                isBuffering = false,
                isLocked = false,
            ),
        )

        // 3. Plugin VOD 5-second auto-next candidate resolution (live disabled, skips self & live items)
        val pluginSrc = dev.njzy.purevideo.core.model.SourceInstance(dev.njzy.purevideo.core.model.Kind.PLUGIN, "YouTube", id = "src_yt", pluginId = "com.purevideo.youtube")
        val cur = dev.njzy.purevideo.core.model.Entry(id = "vid1", name = "Current")
        val liveRel = dev.njzy.purevideo.core.model.Entry(id = "live1", name = "Live Stream", itemType = "Live")
        val vodRel = dev.njzy.purevideo.core.model.Entry(id = "vid2", name = "Next Related")
        val vodTarget = dev.njzy.purevideo.core.model.PlaybackTarget(source = pluginSrc, item = cur, url = "https://example.com/1")
        val autoNext = dev.njzy.purevideo.core.model.resolveAutoNextCandidate(vodTarget, pluginRelated = listOf(cur, liveRel, vodRel))
        assertNotNull(autoNext)
        assertEquals("vid2", autoNext!!.entry.id)
        assertEquals(dev.njzy.purevideo.core.model.AutoNextKind.PLUGIN_RELATED, autoNext.kind)
        assertEquals("即将播放相关推荐", autoNext.countdownTitlePrefix)

        val liveTarget = dev.njzy.purevideo.core.model.PlaybackTarget(source = pluginSrc, item = cur, url = "https://example.com/1", isLive = true)
        assertNull(dev.njzy.purevideo.core.model.resolveAutoNextCandidate(liveTarget, pluginRelated = listOf(vodRel)))

        // 4. Optimistic comment like count adjustment preserves compact strings & updates integers
        assertEquals("1", dev.njzy.purevideo.ui.adjustPluginCommentLikeCount("", false, true))
        assertEquals("843", dev.njzy.purevideo.ui.adjustPluginCommentLikeCount("842", false, true))
        assertEquals("841", dev.njzy.purevideo.ui.adjustPluginCommentLikeCount("842", true, false))
        assertEquals("", dev.njzy.purevideo.ui.adjustPluginCommentLikeCount("1", true, false))
        assertEquals("1.2万", dev.njzy.purevideo.ui.adjustPluginCommentLikeCount("1.2万", false, true))
    }
}

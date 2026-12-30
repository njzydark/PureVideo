package dev.njzy.purevideo

import dev.njzy.purevideo.core.plugin.*
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end contract tests executing the REAL packaged YouTube JS plugin
 * (`plugins/youtube/dist/youtube.pvplugin.json`) inside REAL QuickJS-ng (`QuickJsEngine`),
 * using a deterministic mocked InnerTube HTTP transport.
 */
class YouTubePluginContractTest {
    private fun locateRepoRoot(): File {
        var cur = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(cur, "plugins/youtube/dist/youtube.pvplugin.json").isFile) return cur
            cur = cur.parentFile ?: return@repeat
        }
        return File(System.getProperty("user.dir") ?: ".").absoluteFile
    }

    private fun loadPackagedYouTubeBundle(): PluginPackageBundle {
        val root = locateRepoRoot()
        val distFile = File(root, "plugins/youtube/dist/youtube.pvplugin.json")
        assertTrue("dist bundle should exist at ${distFile.absolutePath}", distFile.isFile)
        return parsePluginBundleJson(distFile.readText(Charsets.UTF_8))
    }

    private class MockInnertubeTransport(
        private val handler: (PluginHttpRequest) -> PluginHttpResponse,
    ) : PluginHttpTransport {
        val requests = mutableListOf<PluginHttpRequest>()

        override fun execute(req: PluginHttpRequest, allowedDomains: List<String>): PluginHttpResponse {
            val host = java.net.URI(req.url).host.orEmpty()
            if (!isHostAllowedByPluginManifest(host, allowedDomains)) {
                throw SecurityException("Blocked domain: $host")
            }
            requests += req
            return handler(req)
        }
    }

    private fun createYouTubeRuntime(
        transport: PluginHttpTransport,
        storage: InMemoryPluginStorageBackend = InMemoryPluginStorageBackend(),
        webViewChallenge: PluginWebViewChallengeRunner = NoOpWebViewChallengeRunner,
        hardwareCodecs: DeviceHardwareCodecCaps = DeviceHardwareCodecCaps.DEFAULT_JVM,
    ): PluginRuntime {
        val bundle = loadPackagedYouTubeBundle()
        val bridge =
            PureVideoHostBridge(
                manifest = bundle.manifest,
                sourceId = "yt-test-src",
                storage = storage,
                http = transport,
                webViewChallenge = webViewChallenge,
                hardwareCodecs = hardwareCodecs,
            )
        return PluginRuntime(bundle.manifest, bundle.script, "yt-test-src", bridge)
    }

    @Test
    fun packagedBundleMatchesCatalogAssetAndValidatesSha256() {
        val root = locateRepoRoot()
        val distFile = File(root, "plugins/youtube/dist/youtube.pvplugin.json")
        val catalogFile = File(root, "app/src/main/assets/plugin_catalog/youtube.pvplugin.json")
        assertTrue(distFile.isFile)
        assertTrue(catalogFile.isFile)
        assertEquals(distFile.readText(Charsets.UTF_8), catalogFile.readText(Charsets.UTF_8))

        val bundle = loadPackagedYouTubeBundle()
        assertEquals("youtube", bundle.manifest.id)
        assertEquals("YouTube", bundle.manifest.name)
        assertEquals("1.3.4", bundle.manifest.version)
        assertEquals(CURRENT_PLUGIN_API_VERSION, bundle.manifest.apiVersion)
        assertEquals(computeSha256Hex(bundle.script), bundle.manifest.sha256)
        assertTrue(bundle.manifest.capabilities.guestBrowse)
        assertTrue(bundle.manifest.capabilities.auth)
        assertEquals(listOf("device_code", "webview"), bundle.manifest.capabilities.authMethods)
        assertTrue(bundle.manifest.capabilities.leftRail)
        assertTrue(bundle.manifest.capabilities.qualitySwitch)
        assertTrue(bundle.manifest.capabilities.progressSync)
        assertTrue(bundle.manifest.capabilities.interactions)
        assertTrue(bundle.manifest.capabilities.comments)
        assertTrue(bundle.manifest.capabilities.liveChat)
        assertTrue(isHostAllowedByPluginManifest("www.youtube.com", bundle.manifest.allowedDomains))
        assertTrue(isHostAllowedByPluginManifest("oauth2.googleapis.com", bundle.manifest.allowedDomains))
        assertTrue(isHostAllowedByPluginManifest("rr3---sn-test.googlevideo.com", bundle.manifest.allowedDomains))
        assertFalse(isHostAllowedByPluginManifest("evil-youtube.com", bundle.manifest.allowedDomains))
        // Zero hardcoded Google OAuth client_id, client_secret, or Google API keys (AIza...) in packaged JS
        assertFalse(bundle.script.contains("AIza"))
        assertFalse(
            "Plugin script must never hardcode Google OAuth client_id",
            Regex("""[0-9]{8,}-[a-zA-Z0-9_]+\.apps\.googleusercontent\.com""").containsMatchIn(bundle.script),
        )
        assertFalse(
            "Plugin script must never hardcode Google OAuth client_secret",
            bundle.script.contains("GOCSPX-"),
        )
    }

    @Test
    fun tabsHomeFeedSwapRefreshSearchChannelAndDetailWorkEndToEnd() {
        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                val json =
                    when {
                        req.url.contains("/youtubei/v1/browse") && body.contains("FEwhat_to_watch") ->
                            """
                            {
                              "responseContext": { "visitorData": "Cgt2aXNpdG9yMTIzNDU2" },
                              "contents": {
                                "twoColumnBrowseResultsRenderer": {
                                  "tabs": [{
                                    "tabRenderer": {
                                      "content": {
                                        "richGridRenderer": {
                                          "contents": [
                                            {
                                              "richItemRenderer": {
                                                "content": {
                                                  "videoRenderer": {
                                                    "videoId": "vidA0000001",
                                                    "title": { "runs": [{ "text": "Iceland 4K HDR 60fps" }] },
                                                    "ownerText": { "runs": [{ "text": "Cinema 4K", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCcinema4k" } } }] },
                                                    "shortViewCountText": { "simpleText": "120万次观看" },
                                                    "publishedTimeText": { "simpleText": "2天前" },
                                                    "lengthText": { "simpleText": "12:34" },
                                                    "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/vidA0000001/hqdefault.jpg", "width": 480 }] }
                                                  }
                                                }
                                              }
                                            },
                                            {
                                              "continuationItemRenderer": {
                                                "continuationEndpoint": { "continuationCommand": { "token": "CONT_HOME_2" } }
                                              }
                                            }
                                          ]
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                            """.trimIndent()
                        req.url.contains("/youtubei/v1/browse") && body.contains("CONT_HOME_2") ->
                            """
                            {
                              "onResponseReceivedActions": [{
                                "appendContinuationItemsAction": {
                                  "continuationItems": [{
                                    "richItemRenderer": {
                                      "content": {
                                        "videoRenderer": {
                                          "videoId": "vidB0000002",
                                          "title": { "simpleText": "Tokyo Night Walk 4K" },
                                          "ownerText": { "runs": [{ "text": "Night Walker" }] },
                                          "lengthText": { "simpleText": "1:05:10" }
                                        }
                                      }
                                    }
                                  }]
                                }
                              }]
                            }
                            """.trimIndent()
                        req.url.contains("/youtubei/v1/search") ->
                            """
                            {
                              "contents": {
                                "twoColumnSearchResultsRenderer": {
                                  "primaryContents": {
                                    "sectionListRenderer": {
                                      "contents": [{
                                        "itemSectionRenderer": {
                                          "contents": [
                                            {
                                              "videoRenderer": {
                                                "videoId": "srch0000001",
                                                "title": { "runs": [{ "text": "Dolby Vision Demo" }] },
                                                "ownerText": { "runs": [{ "text": "HDR Lab" }] },
                                                "lengthText": { "simpleText": "4:20" }
                                              }
                                            },
                                            {
                                              "channelRenderer": {
                                                "channelId": "UChdrlab001",
                                                "title": { "simpleText": "HDR Lab Official" },
                                                "subscriberCountText": { "simpleText": "50万位订阅者" },
                                                "thumbnail": { "thumbnails": [{ "url": "//yt3.ggpht.com/avatar.jpg", "width": 176 }] }
                                              }
                                            }
                                          ]
                                        }
                                      }]
                                    }
                                  }
                                }
                              }
                            }
                            """.trimIndent()
                        req.url.contains("/youtubei/v1/browse") && body.contains("UChdrlab001") ->
                            """
                            {
                              "contents": {
                                "gridVideoRenderer": {
                                  "videoId": "chanVid0001",
                                  "title": { "simpleText": "Channel Upload 1" },
                                  "lengthText": { "simpleText": "8:00" }
                                }
                              }
                            }
                            """.trimIndent()
                        req.url.contains("/youtubei/v1/next") ->
                            """
                            {
                              "contents": {
                                "twoColumnWatchNextResults": {
                                  "results": {
                                    "results": {
                                      "contents": [
                                        {
                                          "videoPrimaryInfoRenderer": {
                                            "title": { "runs": [{ "text": "Iceland 4K HDR 60fps" }] },
                                            "viewCount": { "videoViewCountRenderer": { "viewCount": { "simpleText": "1,234,567 次观看" } } },
                                            "dateText": { "simpleText": "2026年3月1日" }
                                          }
                                        },
                                        {
                                          "videoSecondaryInfoRenderer": {
                                            "owner": {
                                              "videoOwnerRenderer": {
                                                "title": { "runs": [{ "text": "Cinema 4K" }] },
                                                "thumbnail": { "thumbnails": [{ "url": "https://yt3.ggpht.com/c4k.jpg", "width": 176 }] },
                                                "navigationEndpoint": { "browseEndpoint": { "browseId": "UCcinema4k" } }
                                              }
                                            },
                                            "attributedDescription": { "content": "Shot in Iceland at 4K 60fps HDR10." }
                                          }
                                        }
                                      ]
                                    }
                                  },
                                  "secondaryResults": {
                                    "secondaryResults": {
                                      "results": [
                                        {
                                          "compactVideoRenderer": {
                                            "videoId": "vidA0000001",
                                            "title": { "simpleText": "Self duplicate should be filtered" },
                                            "lengthText": { "simpleText": "12:34" }
                                          }
                                        },
                                        {
                                          "compactVideoRenderer": {
                                            "videoId": "rel00000009",
                                            "title": { "simpleText": "Norway 4K HDR" },
                                            "shortBylineText": { "runs": [{ "text": "Nordic" }] },
                                            "lengthText": { "simpleText": "9:15" }
                                          }
                                        }
                                      ]
                                    }
                                  }
                                }
                              }
                            }
                            """.trimIndent()
                        else -> "{}"
                    }
                PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = json)
            }

        createYouTubeRuntime(transport).use { rt ->
            val tabs = rt.getTabs()
            assertEquals(listOf("home", "live", "me"), tabs.tabs.map { it.id })
            assertTrue(tabs.tabs[2].hasLeftRail)
            assertEquals(listOf("history", "subscriptions", "watchLater"), tabs.personalRail.map { it.id })

            val home = rt.getFeed("home")
            assertEquals(1, home.sections.size)
            assertEquals(1, home.sections[0].entries.size)
            assertEquals("vidA0000001", home.sections[0].entries[0].id)
            assertEquals(754_000L, home.sections[0].entries[0].duration)
            assertEquals("CONT_HOME_2", home.cursor)
            assertTrue(home.next)

            // Refresh with seenIds=[vidA0000001] transparently fetches continuation to swap batch!
            val swapped = rt.getFeed("home", refresh = true, seenIds = listOf("vidA0000001"))
            assertEquals(listOf("vidB0000002"), swapped.sections[0].entries.map { it.id })
            assertEquals(3_910_000L, swapped.sections[0].entries[0].duration)

            // Guest personal feed cleanly returns profileHeader.isLoggedIn = false with NO redundant left rail
            val guestMe = rt.getFeed("me", sectionId = "history")
            assertEquals(false, guestMe.profileHeader?.isLoggedIn)
            assertTrue(guestMe.leftRailItems.isEmpty())
            assertTrue(guestMe.sections.isEmpty())

            // Search returns Bilibili-aligned layout: channels horizontal shelf on top, videos grid below, plus 4 category filters
            val search = rt.search("HDR")
            assertEquals(listOf("all", "video", "channel", "live"), search.filters.map { it.id })
            assertEquals("all", search.selectedFilterId)
            assertEquals(2, search.sections.size)
            assertEquals("相关频道", search.sections[0].name)
            assertTrue(search.sections[0].wide)
            assertFalse(search.sections[0].grid)
            assertEquals("UChdrlab001", search.sections[0].entries[0].id)
            assertTrue(search.sections[0].entries[0].folder)
            assertEquals("Channel", search.sections[0].entries[0].itemType)
            assertEquals("https://yt3.ggpht.com/avatar.jpg", search.sections[0].entries[0].art)
            assertEquals("相关视频", search.sections[1].name)
            assertTrue(search.sections[1].wide)
            assertTrue(search.sections[1].grid)
            assertEquals("srch0000001", search.sections[1].entries[0].id)

            // Channel videos
            val chan = rt.getChannel("UChdrlab001")
            assertEquals(listOf("chanVid0001"), chan.sections[0].entries.map { it.id })

            // Detail extracts hero + full description + creator chip + deduplicated related videos
            val detail = rt.getDetail("vidA0000001")
            val hero = detail.hero
            assertNotNull(hero)
            assertEquals("Iceland 4K HDR 60fps", hero!!.name)
            assertEquals("Cinema 4K", hero.authorName)
            assertEquals("UCcinema4k", hero.authorMid)
            assertEquals("Shot in Iceland at 4K 60fps HDR10.", hero.note)
            assertEquals("https://i.ytimg.com/vi/vidA0000001/maxresdefault.jpg", hero.banner)
            assertEquals(listOf("rel00000009"), detail.sections[0].entries.map { it.id })
        }
    }

    @Test
    fun webAuthGeneratesSapisidHashUnlocksPersonalRailAndSyncsProgress() {
        val storage = InMemoryPluginStorageBackend()
        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                when {
                    req.url.contains("account/account_menu") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "actions": [{
                                    "openPopupAction": {
                                      "popup": {
                                        "multiPageMenuRenderer": {
                                          "header": {
                                            "activeAccountHeaderRenderer": {
                                              "accountName": { "simpleText": "Pure Tester" },
                                              "channelHandle": { "simpleText": "@puretester" },
                                              "accountPhoto": { "thumbnails": [{ "url": "https://yt3.ggpht.com/me.jpg", "width": 88 }] }
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }]
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEhistory") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "videoRenderer": {
                                      "videoId": "hist0000001",
                                      "title": { "simpleText": "Watched Halfway" },
                                      "lengthText": { "simpleText": "10:00" },
                                      "thumbnailOverlays": [{
                                        "thumbnailOverlayResumePlaybackRenderer": { "percentDurationWatched": 50 }
                                      }]
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEchannels") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "channelRenderer": {
                                      "channelId": "UCsub000001",
                                      "title": { "simpleText": "Subscribed Channel" }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/api/stats/playback") || req.url.contains("/api/stats/watchtime") ->
                        PluginHttpResponse(status = 204, ok = true, finalUrl = req.url, headers = emptyMap(), body = "")
                    else -> PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = "{}")
                }
            }

        createYouTubeRuntime(transport, storage).use { rt ->
            assertFalse(rt.getAuthState().isLoggedIn)
            val sess = rt.beginAuth("webview")
            assertEquals("webview", sess.method)
            assertEquals("device_code", sess.alternateMethod)
            assertTrue(sess.loginUrl.startsWith("https://accounts.google.com/"))
            assertTrue("SAPISID" in sess.successCookieNames)

            val signedIn =
                rt.completeWebAuth(
                    cookies = mapOf("SAPISID" to "secret_sapisid_value", "SID" to "sid_val"),
                    url = "https://www.youtube.com/",
                )
            assertTrue(signedIn.isLoggedIn)
            assertEquals("Pure Tester", signedIn.accountName)
            assertEquals("@puretester", signedIn.accountId)

            val accountReq = transport.requests.first { it.url.contains("account/account_menu") }
            val authHeader = accountReq.headers["Authorization"].orEmpty()
            assertTrue("Expected SAPISIDHASH auth header, got: $authHeader", authHeader.startsWith("SAPISIDHASH "))
            assertEquals("https://www.youtube.com", accountReq.headers["X-Origin"])

            // History includes cloud resume progress (50% of 10:00 = 300_000 ms) AND unlocks the 3-item left rail
            val history = rt.getFeed("me", sectionId = "history")
            assertEquals(true, history.profileHeader?.isLoggedIn)
            assertEquals(3, history.leftRailItems.size)
            assertEquals("hist0000001", history.sections[0].entries[0].id)
            assertEquals(300_000L, history.sections[0].entries[0].progress)

            // Subscribed channels tab returns folder=true Channel cards + dual filter strip
            val channels = rt.getFeed("me", sectionId = "channels")
            assertEquals(listOf("subscriptions", "channels"), channels.filters.map { it.id })
            assertEquals("UCsub000001", channels.sections[0].entries[0].id)
            assertTrue(channels.sections[0].entries[0].folder)

            // Watch progress sync reports playback + watchtime with SAPISIDHASH
            val token =
                """{"videoId":"hist0000001","cpn":"AbCdEfGhIjKlMnOp","playUrl":"https://s.youtube.com/api/stats/playback?docid=hist0000001","watchUrl":"https://s.youtube.com/api/stats/watchtime?docid=hist0000001"}"""
            assertTrue(rt.reportProgress("hist0000001", 125_000L, 600_000L, "playing", token))
            assertTrue(transport.requests.any { it.url.contains("/api/stats/playback") && it.url.contains("cpn=AbCdEfGhIjKlMnOp") })
            assertTrue(transport.requests.any { it.url.contains("/api/stats/watchtime") && it.url.contains("cmt=125.000") })

            // Sign-out clears cookies & skips progress sync cleanly
            rt.signOut()
            assertFalse(rt.getAuthState().isLoggedIn)
            assertFalse(rt.reportProgress("hist0000001", 200_000L, 600_000L, "paused", token))
        }
    }

    @Test
    fun resolvePlaybackSupports4KHdrMultiCodecDualStreamSabrAndLiveHls() {
        // Case 1: 4K HDR10 AV1 + VP9 + H.264 + Opus + AAC Dual-Stream + Quality Selection + Captions
        val dualTransport =
            MockInnertubeTransport { req ->
                PluginHttpResponse(
                    status = 200,
                    ok = true,
                    finalUrl = req.url,
                    headers = emptyMap(),
                    body =
                        """
                        {
                          "playabilityStatus": { "status": "OK" },
                          "videoDetails": { "videoId": "hdr4k000001", "lengthSeconds": "300", "isLive": false },
                          "streamingData": {
                            "adaptiveFormats": [
                              {
                                "itag": 137,
                                "url": "https://rr1---sn-a.googlevideo.com/videoplayback?itag=137",
                                "mimeType": "video/mp4; codecs=\"avc1.640028\"",
                                "width": 1920, "height": 1080, "fps": 30, "bitrate": 4000000
                              },
                              {
                                "itag": 337,
                                "url": "https://rr1---sn-a.googlevideo.com/videoplayback?itag=337",
                                "mimeType": "video/webm; codecs=\"vp9.2\"",
                                "width": 3840, "height": 2160, "fps": 60, "bitrate": 22000000,
                                "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084" }
                              },
                              {
                                "itag": 701,
                                "url": "https://rr1---sn-a.googlevideo.com/videoplayback?itag=701",
                                "mimeType": "video/mp4; codecs=\"av01.0.13M.10.0.110.09.16.09.0\"",
                                "width": 3840, "height": 2160, "fps": 60, "bitrate": 19000000,
                                "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084" }
                              },
                              {
                                "itag": 140,
                                "url": "https://rr1---sn-a.googlevideo.com/videoplayback?itag=140",
                                "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                "bitrate": 128000
                              },
                              {
                                "itag": 251,
                                "url": "https://rr1---sn-a.googlevideo.com/videoplayback?itag=251",
                                "mimeType": "audio/webm; codecs=\"opus\"",
                                "bitrate": 160000
                              }
                            ]
                          },
                          "captions": {
                            "playerCaptionsTracklistRenderer": {
                              "captionTracks": [{
                                "baseUrl": "https://www.youtube.com/api/timedtext?v=hdr4k000001&lang=zh-Hans",
                                "name": { "simpleText": "中文（简体）" },
                                "languageCode": "zh-Hans"
                              }]
                            }
                          },
                          "playbackTracking": {
                            "videostatsPlaybackUrl": { "baseUrl": "https://s.youtube.com/api/stats/playback?docid=hdr4k000001" },
                            "videostatsWatchtimeUrl": { "baseUrl": "https://s.youtube.com/api/stats/watchtime?docid=hdr4k000001" }
                          }
                        }
                        """.trimIndent(),
                )
            }

        createYouTubeRuntime(dualTransport).use { rt ->
            val best = rt.resolvePlayback("hdr4k000001")
            assertEquals(PluginStreamTransport.DUAL_STREAM, best.transport)
            assertEquals("701", best.selectedQualityId) // 4K 60fps HDR10 AV1 ranks #1!
            assertTrue(best.videoUrl.contains("itag=701"))
            assertTrue(best.audioUrl.contains("itag=140")) // IOS prefers AAC-LC (HTTP 206) with Opus backup
            assertTrue(best.audioUrls.any { it.contains("itag=251") })
            assertTrue(best.chunkedRange)
            assertEquals("4K", best.videoOptions[0].shortLabel)
            assertEquals(3, best.videoOptions.size)
            assertTrue(best.videoOptions[0].isHdr)
            assertEquals("HDR10", best.videoOptions[0].hdrTag)
            assertEquals(6, best.videoOptions[0].colorSpace) // BT.2020
            assertEquals(6, best.videoOptions[0].colorTransfer) // PQ ST2084
            assertEquals(1, best.subtitles.size)
            assertTrue(best.subtitles[0].url.contains("fmt=vtt"))
            assertTrue(best.trackingToken.contains("hdr4k000001"))

            // Explicit quality switch selects H.264 1080p (itag 137)
            val switched = rt.resolvePlayback("hdr4k000001", qualityId = "137")
            assertEquals("137", switched.selectedQualityId)
            assertTrue(switched.videoUrl.contains("itag=137"))
        }

        // Case 2: UMP/SABR-only adaptive formats (no direct URLs)
        val sabrTransport =
            MockInnertubeTransport { req ->
                PluginHttpResponse(
                    status = 200,
                    ok = true,
                    finalUrl = req.url,
                    headers = emptyMap(),
                    body =
                        """
                        {
                          "playabilityStatus": { "status": "OK" },
                          "videoDetails": { "videoId": "sabr0000001", "lengthSeconds": "180" },
                          "playerConfig": {
                            "mediaCommonConfig": {
                              "mediaUstreamerRequestConfig": {
                                "videoPlaybackUstreamerConfig": "CgRVU1RS"
                              }
                            }
                          },
                          "streamingData": {
                            "serverAbrStreamingUrl": "https://rr2---sn-b.googlevideo.com/videoplayback?sabr=1",
                            "adaptiveFormats": [
                              { "itag": 313, "mimeType": "video/webm; codecs=\"vp9\"", "width": 3840, "height": 2160, "fps": 30, "bitrate": 16000000, "lastModified": "1710000000000000" },
                              { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "lastModified": "1710000000000000" }
                            ],
                            "formats": [
                              { "itag": 18, "url": "https://rr2---sn-b.googlevideo.com/videoplayback?itag=18", "mimeType": "video/mp4; codecs=\"avc1.42001E, mp4a.40.2\"" }
                            ]
                          }
                        }
                        """.trimIndent(),
                )
            }

        createYouTubeRuntime(sabrTransport).use { rt ->
            val sabrDesc = rt.resolvePlayback("sabr0000001")
            assertEquals(PluginStreamTransport.UMP_SABR, sabrDesc.transport)
            assertNotNull(sabrDesc.sabr)
            assertEquals("https://rr2---sn-b.googlevideo.com/videoplayback?sabr=1", sabrDesc.sabr!!.serverAbrStreamingUrl)
            assertEquals("CgRVU1RS", sabrDesc.sabr!!.videoPlaybackUstreamerConfig)
            assertEquals(313, sabrDesc.sabr!!.selectedVideoItag)
            assertEquals(251, sabrDesc.sabr!!.selectedAudioItag)
            assertTrue(sabrDesc.fallbackVideoUrl.contains("itag=18"))
        }

        // Case 3: Live HLS stream
        val liveTransport =
            MockInnertubeTransport { req ->
                PluginHttpResponse(
                    status = 200,
                    ok = true,
                    finalUrl = req.url,
                    headers = emptyMap(),
                    body =
                        """
                        {
                          "playabilityStatus": { "status": "OK" },
                          "videoDetails": { "videoId": "live0000001", "isLive": true, "isLiveContent": true },
                          "streamingData": {
                            "hlsManifestUrl": "https://manifest.googlevideo.com/api/manifest/hls_variant/live.m3u8"
                          }
                        }
                        """.trimIndent(),
                )
            }

        createYouTubeRuntime(liveTransport).use { rt ->
            val liveDesc = rt.resolvePlayback("live0000001")
            assertEquals(PluginStreamTransport.HLS, liveDesc.transport)
            assertTrue(liveDesc.isLive)
            assertTrue(liveDesc.videoUrl.endsWith("live.m3u8"))
        }
    }

    @Test
    fun botGuardPoTokenAndBaseJsXorSolverDriveWebSabrPlaybackAndLoggedInSapisidHash() {
        // Scramble a valid BotGuard Waa/Create JSON payload with (-97) so plugin's (+97) restores it!
        val plainChallengeJson =
            """["msg1",[null,"window.bgVm={a:function(){}}"],null,"hash1","BG_PROG_123","bgVm",null,"exp1"]"""
        val scrambledBytes = plainChallengeJson.toByteArray(Charsets.UTF_8).map { ((it.toInt() - 97) and 0xFF).toByte() }.toByteArray()
        val scrambledB64 = java.util.Base64.getEncoder().encodeToString(scrambledBytes)

        // Synthetic base.js mirroring 2026 player_ias_tcl XOR string-pool + new g.vd(c,!0) + sig helper
        // Pool indices: 0="x", 1="set", 2="y", 3="alr", 4="z", 5="yes", 6="pad_0123456789_padding"
        // With xorKey = 100 (0b1100100): 100^1=101 ("set"), 100^3=103 ("alr"), 100^5=97 ("yes")
        val syntheticBaseJs =
            """
            (function(g){
              g.d='x{set{y{alr{z{yes{pad_0123456789_padding'.split("{");
              g.E=[];
              g.vd=function(rawUrl, decN){
                this.params={};
                var q=rawUrl.indexOf("?")>=0?rawUrl.slice(rawUrl.indexOf("?")+1):"";
                q.split("&").forEach(function(p){
                  var i=p.indexOf("=");
                  if(i>0) this.params[p.slice(0,i)]=decodeURIComponent(p.slice(i+1));
                }.bind(this));
                if(decN && this.params.n) this.params.n="SOLVED_"+this.params.n.split("").reverse().join("");
              };
              g.vd.prototype.set=function(k,v){ this.params[k]=v; };
              g.vd.prototype.get=function(k){ return this.params[k]||""; };
              function rb(a,b,e,f,m){ m.set(e, "DECIPHERED_" + f); }
              var _waaCfg=function(){var c={["X-Goog-Api-Key"]:"SYNTH_WAA_KEY_0123456789ABCDEFGH"};return c;};
              var _wrap=function(a,b,c,e,f){
                var l=b^a;
                g.E[l^10]=l^99;var m=new g.vd(c,!0);m[g.d[l^101]](g.d[l^103],g.d[l^97]);if(f)var p=rb(2,l^77,e,f,m);
              };
            })(_yt_player);
            """.trimIndent()

        val fakeContentPot1 = "MnQ_fake_botguard_content_potoken_video1_1234567890"
        val fakeContentPot2 = "MnQ_fake_botguard_content_potoken_video2_0987654321"
        val fakeSessionPot = "MnQ_fake_botguard_session_potoken_abcdefg1234567890"
        val wvRequests = mutableListOf<PluginWebViewChallengeRequest>()
        var wvCallIdx = 0

        val mockWebView =
            object : PluginWebViewChallengeRunner {
                override fun evalChallenge(req: PluginWebViewChallengeRequest): PluginWebViewChallengeResult {
                    wvRequests.add(req)
                    return when {
                        req.script.contains("BG_PROG_123") ->
                            PluginWebViewChallengeResult(ok = true, value = "BG_SNAPSHOT_RESPONSE_TOKEN")
                        req.script.contains("INTEGRITY_TOKEN_XYZ") ->
                            PluginWebViewChallengeResult(
                                ok = true,
                                value = """{"vidSabr1":"$fakeContentPot1","Cgt2aXNpdG9yOTk5":"$fakeSessionPot","ds_user_42":"$fakeSessionPot"}""",
                            )
                        req.script.contains("vidSabr2") ->
                            PluginWebViewChallengeResult(ok = true, value = """{"vidSabr2":"$fakeContentPot2"}""")
                        req.script.contains("__pvMintOne") ->
                            PluginWebViewChallengeResult(ok = true, value = """{"vidSabr1":"${fakeContentPot1}_refreshed_${++wvCallIdx}"}""")
                        else -> PluginWebViewChallengeResult(ok = false, error = "Unexpected script")
                    }
                }
            }

        val storage = InMemoryPluginStorageBackend()
        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                when {
                    req.url.contains("/watch?v=") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"2.20260417.01.00","STS":20560,"VISITOR_DATA":"Cgt2aXNpdG9yOTk5","DATASYNC_ID":"ds_user_42||","jsUrl":"/s/player/test123/base.js"});</script></html>""",
                        )
                    req.url.contains("/s/player/test123/base.js") ->
                        PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = syntheticBaseJs)
                    req.url.contains("/api/jnn/v1/Create") ->
                        PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = """[null,"$scrambledB64"]""")
                    req.url.contains("/api/jnn/v1/GenerateIT") ->
                        PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = """["INTEGRITY_TOKEN_XYZ",10800,1800]""")
                    req.url.contains("/youtubei/v1/player") -> {
                        val vid = if (body.contains("vidSabr2")) "vidSabr2" else "vidSabr1"
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "playabilityStatus": { "status": "OK" },
                                  "videoDetails": { "videoId": "$vid", "lengthSeconds": "314", "isLive": false },
                                  "playerConfig": {
                                    "mediaCommonConfig": {
                                      "mediaUstreamerRequestConfig": {
                                        "videoPlaybackUstreamerConfig": "CgRVU1RS"
                                      }
                                    }
                                  },
                                  "streamingData": {
                                    "serverAbrStreamingUrl": "https://rr3---sn-test.googlevideo.com/videoplayback?sabr=1&n=RAW123",
                                    "adaptiveFormats": [
                                      { "itag": 701, "mimeType": "video/mp4; codecs=\"av01.0.13M.10\"", "width": 3840, "height": 2160, "fps": 60, "bitrate": 19000000, "lastModified": "1001" },
                                      { "itag": 315, "mimeType": "video/webm; codecs=\"vp9\"", "width": 3840, "height": 2160, "fps": 60, "bitrate": 18000000, "lastModified": "1002" },
                                      { "itag": 299, "mimeType": "video/mp4; codecs=\"avc1.64002a\"", "width": 1920, "height": 1080, "fps": 60, "bitrate": 6000000, "lastModified": "1003" },
                                      { "itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "lastModified": "2001" },
                                      { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 160000, "lastModified": "2002" }
                                    ]
                                  }
                                }
                                """.trimIndent(),
                        )
                    }
                    else -> PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = "{}")
                }
            }

        createYouTubeRuntime(transport, storage, mockWebView).use { rt ->
            // 1. Guest playback uses WEB + BotGuard PoToken + QuickJS-deciphered `n` -> UMP_SABR
            val desc1 = rt.resolvePlayback("vidSabr1")
            assertEquals(PluginStreamTransport.UMP_SABR, desc1.transport)
            assertNotNull(desc1.sabr)
            assertEquals(fakeContentPot1, desc1.sabr!!.poToken)
            assertTrue(
                "Expected QuickJS base.js XOR solver to decipher n=RAW123 -> n=SOLVED_321WAR, got: ${desc1.sabr!!.serverAbrStreamingUrl}",
                desc1.sabr!!.serverAbrStreamingUrl.contains("n=SOLVED_321WAR"),
            )
            // MP4 AV1 (itag 701) pairs with MP4 AAC (itag 140)
            assertEquals(701, desc1.sabr!!.selectedVideoItag)
            assertEquals(140, desc1.sabr!!.selectedAudioItag)

            val waaCreateReq = transport.requests.first { it.url.contains("/api/jnn/v1/Create") }
            assertEquals("SYNTH_WAA_KEY_0123456789ABCDEFGH", waaCreateReq.headers["X-Goog-Api-Key"])
            val waaGenItReq = transport.requests.first { it.url.contains("/api/jnn/v1/GenerateIT") }
            assertEquals("SYNTH_WAA_KEY_0123456789ABCDEFGH", waaGenItReq.headers["X-Goog-Api-Key"])

            val playerReq1 = transport.requests.first { it.url.contains("/youtubei/v1/player") }
            assertTrue("Expected WEB client on PoToken SABR playback", playerReq1.body.orEmpty().contains("\"clientName\":\"WEB\""))
            assertTrue("Expected STS forwarded to player", playerReq1.body.orEmpty().contains("\"signatureTimestamp\":20560"))
            assertTrue("Expected session PoToken in serviceIntegrityDimensions", playerReq1.body.orEmpty().contains(fakeSessionPot))

            // 2. Switching to WebM VP9 (itag 315) automatically pairs with WebM Opus (itag 251)
            val descVp9 = rt.resolvePlayback("vidSabr1", qualityId = "315")
            assertEquals(315, descVp9.sabr!!.selectedVideoItag)
            assertEquals(251, descVp9.sabr!!.selectedAudioItag)

            // 3. Second video reuses warm WebView minter session (NO second Waa/Create!)
            val createCountBefore = transport.requests.count { it.url.contains("/api/jnn/v1/Create") }
            val desc2 = rt.resolvePlayback("vidSabr2")
            assertEquals(fakeContentPot2, desc2.sabr!!.poToken)
            assertEquals(createCountBefore, transport.requests.count { it.url.contains("/api/jnn/v1/Create") })

            // 4. Logged-in playback uses WEB + SAPISIDHASH + Cookie (never ANDROID_VR first!)
            rt.completeWebAuth(mapOf("SAPISID" to "logged_in_sapisid"), "https://www.youtube.com/")
            val beforeLoggedReq = transport.requests.size
            val descLogged = rt.resolvePlayback("vidSabr1", qualityId = "299")
            assertEquals(PluginStreamTransport.UMP_SABR, descLogged.transport)
            assertEquals(299, descLogged.sabr!!.selectedVideoItag)
            val loggedPlayerReq = transport.requests.drop(beforeLoggedReq).first { it.url.contains("/youtubei/v1/player") }
            assertTrue(loggedPlayerReq.body.orEmpty().contains("\"clientName\":\"WEB\""))
            assertTrue(loggedPlayerReq.headers["Authorization"].orEmpty().startsWith("SAPISIDHASH "))
            assertTrue(loggedPlayerReq.headers["Cookie"].orEmpty().contains("SAPISID=logged_in_sapisid"))

            // 5. Force refreshPoToken reboots BotGuard WebView with resetSession = true
            val refreshed = rt.refreshPoToken("vidSabr1", force = true)
            assertEquals(fakeContentPot1, refreshed)
            assertTrue("Expected resetSession=true on forced refreshPoToken", wvRequests.any { it.resetSession })
        }
    }

    @Test
    fun tvDeviceCodeOAuthDynamicExtractionPollRefreshBearerFlowsAndSignOut() {
        val storage = InMemoryPluginStorageBackend()
        val mockClientId = "123456789012-mocktvclient001.apps.googleusercontent.com"
        val mockClientSecret = "MockTvSecret_AbCdEf987654"
        val mockScope = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"

        var pollAttempt = 0
        var refreshMode = "ok" // "ok" | "invalid_grant"
        var webHistoryShould401 = true // prove WEB Bearer -> TVHTML5 Bearer fallback + tileRenderer/lockupViewModel parsing!

        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                when {
                    req.url == "https://www.youtube.com/tv" ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """<html><script>ytcfg.set({"INNERTUBE_CLIENT_VERSION":"7.20261220.19.00","jsUrl":"/s/player/tv42/tv-player-ias.js"});var b="/s/_/kabuki/_/js/k=kabuki.base_cr.en_US.mock/m=base";</script></html>""",
                        )
                    req.url.contains("/s/_/kabuki/_/js/") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """var Us;_.c5a={clientId:"$mockClientId",Oi:"$mockClientSecret"};var w={scopes:"$mockScope"};""",
                        )
                    req.url == "https://oauth2.googleapis.com/device/code" -> {
                        assertTrue("device/code must send dynamically extracted client_id", body.contains(mockClientId))
                        assertTrue("device/code must send TV scope", body.contains("gdata.youtube.com"))
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "device_code": "mock_dev_code_xyz",
                                  "user_code": "ABCD-EFGH-IJKL",
                                  "verification_url": "https://www.google.com/device",
                                  "interval": 5,
                                  "expires_in": 1800
                                }
                                """.trimIndent(),
                        )
                    }
                    req.url == "https://oauth2.googleapis.com/token" && body.contains("grant-type:device_code") -> {
                        assertTrue(body.contains(mockClientId))
                        assertTrue(body.contains(mockClientSecret))
                        pollAttempt++
                        when (pollAttempt) {
                            1 ->
                                PluginHttpResponse(
                                    status = 428,
                                    ok = false,
                                    finalUrl = req.url,
                                    headers = emptyMap(),
                                    body = """{"error":"authorization_pending","error_description":"Precondition Required"}""",
                                )
                            2 ->
                                PluginHttpResponse(
                                    status = 428,
                                    ok = false,
                                    finalUrl = req.url,
                                    headers = emptyMap(),
                                    body = """{"error":"slow_down"}""",
                                )
                            3 ->
                                // Return expires_in = 60 (< 120s proactive refresh window!) to exercise auto-refresh immediately
                                PluginHttpResponse(
                                    status = 200,
                                    ok = true,
                                    finalUrl = req.url,
                                    headers = emptyMap(),
                                    body =
                                        """
                                        {
                                          "access_token": "ya29.initial_short_lived_token",
                                          "refresh_token": "1//mock_refresh_token_001",
                                          "expires_in": 60,
                                          "token_type": "Bearer"
                                        }
                                        """.trimIndent(),
                                )
                            4 ->
                                PluginHttpResponse(
                                    status = 400,
                                    ok = false,
                                    finalUrl = req.url,
                                    headers = emptyMap(),
                                    body = """{"error":"expired_token"}""",
                                )
                            else ->
                                PluginHttpResponse(
                                    status = 400,
                                    ok = false,
                                    finalUrl = req.url,
                                    headers = emptyMap(),
                                    body = """{"error":"access_denied"}""",
                                )
                        }
                    }
                    req.url == "https://oauth2.googleapis.com/token" && body.contains("\"grant_type\":\"refresh_token\"") -> {
                        assertTrue(body.contains("1//mock_refresh_token_001"))
                        if (refreshMode == "ok") {
                            PluginHttpResponse(
                                status = 200,
                                ok = true,
                                finalUrl = req.url,
                                headers = emptyMap(),
                                body =
                                    """
                                    {
                                      "access_token": "ya29.refreshed_access_token_v2",
                                      "expires_in": 3600,
                                      "token_type": "Bearer"
                                    }
                                    """.trimIndent(),
                            )
                        } else {
                            PluginHttpResponse(
                                status = 400,
                                ok = false,
                                finalUrl = req.url,
                                headers = emptyMap(),
                                body = """{"error":"invalid_grant"}""",
                            )
                        }
                    }
                    req.url.contains("account/accounts_list") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "actions": [{
                                    "getMultiPageMenuAction": {
                                      "menu": {
                                        "multiPageMenuRenderer": {
                                          "sections": [{
                                            "accountSectionListRenderer": {
                                              "contents": [{
                                                "accountItemSectionRenderer": {
                                                  "contents": [{
                                                    "accountItemRenderer": {
                                                      "isSelected": true,
                                                      "accountName": { "simpleText": "TV OAuth User" },
                                                      "accountByline": { "simpleText": "@tvoauth" },
                                                      "accountPhoto": { "thumbnails": [{ "url": "https://yt3.ggpht.com/tv_user.jpg", "width": 88 }] }
                                                    }
                                                  }]
                                                }
                                              }]
                                            }
                                          }]
                                        }
                                      }
                                    }
                                  }]
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && (body.contains("\"browseId\":\"default\"") || body.contains("FEwhat_to_watch")) ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "videoRenderer": {
                                      "videoId": "oauthHome01",
                                      "title": { "simpleText": "Personalized 4K HDR Feed" },
                                      "lengthText": { "simpleText": "15:00" }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEtopics_live") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "tileRenderer": {
                                      "contentId": "liveTv00001",
                                      "contentType": "TILE_CONTENT_TYPE_VIDEO",
                                      "header": {
                                        "tileHeaderRenderer": {
                                          "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/liveTv00001/hqdefault.jpg", "width": 480 }] },
                                          "thumbnailOverlays": [{ "thumbnailOverlayTimeStatusRenderer": { "style": "LIVE", "text": { "simpleText": "直播" } } }]
                                        }
                                      },
                                      "metadata": {
                                        "tileMetadataRenderer": {
                                          "title": { "simpleText": "24/7 Live News Stream" }
                                        }
                                      }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEhistory") -> {
                        // TVHTML5 response using tileRenderer with resume progress
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "tileRenderer": {
                                      "onSelectCommand": { "watchEndpoint": { "videoId": "tvHist00001", "startTimeSeconds": 180 } },
                                      "header": {
                                        "tileHeaderRenderer": {
                                          "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/tvHist00001/hqdefault.jpg", "width": 480 }] },
                                          "thumbnailOverlays": [{ "thumbnailOverlayTimeStatusRenderer": { "text": { "simpleText": "10:00" } } }]
                                        }
                                      },
                                      "metadata": {
                                        "tileMetadataRenderer": {
                                          "title": { "simpleText": "TV OAuth History Item" }
                                        }
                                      }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    }
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEsubscriptions") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "videoRenderer": {
                                      "videoId": "oauthSub001",
                                      "title": { "simpleText": "Subscribed Creator Video" },
                                      "lengthText": { "simpleText": "8:30" }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("VLWL") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "playlistVideoRenderer": {
                                      "videoId": "oauthWl0001",
                                      "title": { "simpleText": "Watch Later 4K Film" },
                                      "lengthText": { "simpleText": "42:00" }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/player") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "playabilityStatus": { "status": "OK" },
                                  "videoDetails": { "videoId": "tvPlay00001", "lengthSeconds": "600" },
                                  "playerConfig": {
                                    "mediaCommonConfig": {
                                      "mediaUstreamerRequestConfig": {
                                        "videoPlaybackUstreamerConfig": "CgRVU1RS"
                                      }
                                    }
                                  },
                                  "streamingData": {
                                    "serverAbrStreamingUrl": "https://rr1---sn-tv.googlevideo.com/videoplayback?sabr=1",
                                    "adaptiveFormats": [
                                      { "itag": 701, "mimeType": "video/mp4; codecs=\"av01.0.13M.10\"", "width": 3840, "height": 2160, "fps": 60, "bitrate": 19000000, "lastModified": "1001" },
                                      { "itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 128000, "lastModified": "2001" }
                                    ]
                                  },
                                  "playbackTracking": {
                                    "videostatsPlaybackUrl": { "baseUrl": "https://www.youtube.com/api/stats/playback?docid=tvPlay00001" },
                                    "videostatsWatchtimeUrl": { "baseUrl": "https://www.youtube.com/api/stats/watchtime?docid=tvPlay00001" }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/api/stats/playback") || req.url.contains("/api/stats/watchtime") ->
                        PluginHttpResponse(status = 204, ok = true, finalUrl = req.url, headers = emptyMap(), body = "")
                    else -> PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = "{}")
                }
            }

        createYouTubeRuntime(transport, storage).use { rt ->
            // 1. Default beginAuth() starts TV Device Code OAuth (alternateMethod = "webview")
            val devSess = rt.beginAuth()
            assertEquals("device_code", devSess.method)
            assertEquals("webview", devSess.alternateMethod)
            assertEquals("https://www.google.com/device", devSess.verificationUrl)
            assertEquals("ABCD-EFGH-IJKL", devSess.userCode)
            assertEquals(5_000L, devSess.pollIntervalMs)
            assertEquals(1800, devSess.expiresInSec)
            assertTrue(devSess.sessionId.isNotBlank())

            // 2. Poll lifecycle: authorization_pending -> slow_down (+5s interval) -> authorized!
            val p1 = rt.pollAuth(devSess.sessionId)
            assertEquals("pending", p1.status)
            val p2 = rt.pollAuth(devSess.sessionId)
            assertEquals("pending", p2.status)
            assertEquals(10_000L, p2.pollIntervalMs)
            val p3 = rt.pollAuth(devSess.sessionId)
            assertEquals("authorized", p3.status)
            assertEquals(true, p3.authState?.isLoggedIn)
            assertEquals("TV OAuth User", p3.authState?.accountName)
            assertEquals("device_code", p3.authState?.authMethod)

            // 3. Proactive silent refresh triggered because initial expires_in (60s) < 120s buffer!
            val home = rt.getFeed("home")
            assertEquals(listOf("oauthHome01"), home.sections[0].entries.map { it.id })
            val homeReq = transport.requests.last { it.url.contains("/youtubei/v1/browse") }
            assertEquals("Bearer ya29.refreshed_access_token_v2", homeReq.headers["Authorization"])
            assertFalse("OAuth Bearer must never mix Cookie headers", homeReq.headers.containsKey("Cookie"))

            // 4. Personal tabs (History w/ WEB->TVHTML5 fallback + tileRenderer resume, Subscriptions, Watch Later)
            val hist = rt.getFeed("me", sectionId = "history")
            assertEquals(true, hist.profileHeader?.isLoggedIn)
            assertEquals(3, hist.leftRailItems.size)
            assertEquals("tvHist00001", hist.sections[0].entries[0].id)
            assertEquals(180_000L, hist.sections[0].entries[0].progress)

            val subs = rt.getFeed("me", sectionId = "subscriptions")
            assertEquals(listOf("oauthSub001"), subs.sections[0].entries.map { it.id })
            val wl = rt.getFeed("me", sectionId = "watchLater")
            assertEquals(listOf("oauthWl0001"), wl.sections[0].entries.map { it.id })

            val liveTab = rt.getFeed("live")
            assertEquals(listOf("liveTv00001"), liveTab.sections[0].entries.map { it.id })
            assertEquals("Live", liveTab.sections[0].entries[0].itemType)
            assertEquals("LIVE", liveTab.sections[0].entries[0].badge)

            // 5. Playback under OAuth uses native TVHTML5 + Bearer (never mixes Cookie), keeps CDN playHeaders credential-free
            val beforePlay = transport.requests.size
            val playDesc = rt.resolvePlayback("tvPlay00001")
            assertEquals(PluginStreamTransport.UMP_SABR, playDesc.transport)
            assertEquals(701, playDesc.sabr!!.selectedVideoItag)
            assertEquals(7, playDesc.sabr!!.clientInfo.clientName) // TVHTML5
            assertFalse("CDN headers must never leak OAuth Bearer", playDesc.headers.containsKey("Authorization"))
            val tvPlayerReq = transport.requests.drop(beforePlay).first { it.url.contains("/youtubei/v1/player") }
            assertTrue(tvPlayerReq.body.orEmpty().contains("\"clientName\":\"TVHTML5\""))
            assertEquals("Bearer ya29.refreshed_access_token_v2", tvPlayerReq.headers["Authorization"])
            assertFalse(tvPlayerReq.headers.containsKey("Cookie"))

            // 6. Progress sync sends Bearer OAuth with TVHTML5 el=leanback
            assertTrue(rt.reportProgress("tvPlay00001", 210_000L, 600_000L, "playing", playDesc.trackingToken))
            val watchStatsReq = transport.requests.last { it.url.contains("/api/stats/watchtime") }
            assertEquals("Bearer ya29.refreshed_access_token_v2", watchStatsReq.headers["Authorization"])
            assertTrue(watchStatsReq.url.contains("el=leanback"))
            assertTrue(watchStatsReq.url.contains("cmt=210.000"))

            // 7. Expired & access_denied poll handling + WebView alternate method
            val devSess2 = rt.beginAuth("device_code")
            assertEquals("expired", rt.pollAuth(devSess2.sessionId).status)
            val devSess3 = rt.beginAuth("device_code")
            assertEquals("error", rt.pollAuth(devSess3.sessionId).status)
            val webAlt = rt.beginAuth("webview")
            assertEquals("webview", webAlt.method)
            assertEquals("device_code", webAlt.alternateMethod)

            // 8. Sign-out wipes OAuth tokens & skips progress sync
            rt.signOut()
            assertFalse(rt.getAuthState().isLoggedIn)
            assertFalse(rt.reportProgress("tvPlay00001", 250_000L, 600_000L, "paused", playDesc.trackingToken))

            // 8b. Verify guest LOGIN_REQUIRED surfaces actionable Chinese auth error
            val blockedTransport =
                MockInnertubeTransport { req ->
                    PluginHttpResponse(
                        status = 200,
                        ok = true,
                        finalUrl = req.url,
                        headers = emptyMap(),
                        body = """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"请登录，以便我们确认你不是聊天机器人"}}""",
                    )
                }
            createYouTubeRuntime(blockedTransport).use { guestRt ->
                var caught = ""
                try {
                    guestRt.resolvePlayback("blocked0001")
                } catch (e: Exception) {
                    caught = e.message.orEmpty()
                }
                assertTrue("Expected friendly LOGIN_REQUIRED error, got: $caught", caught.contains("LOGIN_REQUIRED") && caught.contains("扫码登录"))
            }

            // 9. invalid_grant on refresh safely resets to expired guest state
            storage.set(
                "youtube:yt-test-src",
                "yt_oauth_json",
                """{"accessToken":"ya29.stale","refreshToken":"1//mock_refresh_token_001","expiresAtMs":1000,"clientId":"$mockClientId","clientSecret":"$mockClientSecret"}""",
            )
            refreshMode = "invalid_grant"
            val expiredState = rt.getAuthState()
            assertFalse(expiredState.isLoggedIn)
            assertTrue(expiredState.loginExpired)
            assertEquals(null, storage.get("youtube:yt-test-src", "yt_oauth_json"))
        }
    }

    @Test
    fun resolvePlayback_prefersHardwareVp9HdrOverSoftwareAv1OnDevicesWithoutHwAv1() {
        val transport =
            MockInnertubeTransport { req ->
                when {
                    req.url.contains("/youtubei/v1/player") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "playabilityStatus": { "status": "OK" },
                                  "videoDetails": { "videoId": "mt8UkFYfSBk", "lengthSeconds": "1521" },
                                  "playerConfig": {
                                    "mediaCommonConfig": {
                                      "mediaUstreamerRequestConfig": { "videoPlaybackUstreamerConfig": "CgIIAQ==" }
                                    }
                                  },
                                  "streamingData": {
                                    "serverAbrStreamingUrl": "https://rr3---sn-test.googlevideo.com/videoplayback?id=svalbard",
                                    "adaptiveFormats": [
                                      {
                                        "itag": 701,
                                        "mimeType": "video/mp4; codecs=\"av01.0.12M.10.0.110.09.18.09.0\"",
                                        "width": 3840, "height": 2160, "fps": 30, "bitrate": 28702196,
                                        "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_ARIB_STD_B67" }
                                      },
                                      {
                                        "itag": 337,
                                        "mimeType": "video/webm; codecs=\"vp9.2\"",
                                        "width": 3840, "height": 2160, "fps": 30, "bitrate": 24461269,
                                        "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_ARIB_STD_B67" }
                                      },
                                      {
                                        "itag": 251,
                                        "mimeType": "audio/webm; codecs=\"opus\"",
                                        "bitrate": 160000
                                      },
                                      {
                                        "itag": 140,
                                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                        "bitrate": 128000
                                      }
                                    ]
                                  }
                                }
                                """.trimIndent(),
                        )
                    else -> PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = "{}")
                }
            }
        val b3110NoHwAv1 =
            DeviceHardwareCodecCaps(
                av1 = false,
                av1TenBit = false,
                vp9 = true,
                vp9TenBit = true,
                hevc = true,
                hevcTenBit = true,
                avc = true,
            )
        createYouTubeRuntime(transport, hardwareCodecs = b3110NoHwAv1).use { rt ->
            val play = rt.resolvePlayback("mt8UkFYfSBk")
            assertEquals(PluginStreamTransport.UMP_SABR, play.transport)
            assertEquals(337, play.sabr!!.selectedVideoItag)
            assertEquals(251, play.sabr!!.selectedAudioItag)
            assertEquals(listOf(337, 701), play.videoOptions.map { it.itag })
        }
    }

    @Test
    fun v130_hdCoversTopSubscriptionsTabInteractionsCommentsRepliesAndLiveChat() {
        val storage = InMemoryPluginStorageBackend()
        val mutatedEndpoints = mutableListOf<String>()
        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                when {
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEwhat_to_watch") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "videoRenderer": {
                                      "videoId": "hdCov000001",
                                      "title": { "simpleText": "4K Arctic Vlog" },
                                      "thumbnail": { "thumbnails": [{ "url": "https://i.ytimg.com/vi/hdCov000001/hqdefault.jpg?sqp=low", "width": 336 }] },
                                      "channelThumbnail": { "thumbnails": [{ "url": "https://yt3.ggpht.com/abc=s48-c-k-c0x00ffffff-no-rj", "width": 48 }] },
                                      "ownerText": { "runs": [{ "text": "Links", "navigationEndpoint": { "browseEndpoint": { "browseId": "UCz0ONCn6eRcDJGsUzupc3TA" } } }] }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("FEsubscriptions") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "videoRenderer": {
                                      "videoId": "subVid00001",
                                      "title": { "simpleText": "Subscribed Creator Video" }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/browse") && body.contains("UCz0ONCn6eRcDJGsUzupc3TA") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "metadata": {
                                    "channelMetadataRenderer": {
                                      "title": "Linksphotograph",
                                      "description": "Photography & Travel",
                                      "avatar": { "thumbnails": [{ "url": "https://yt3.ggpht.com/ch=s88-c-k-c0x00ffffff-no-rj", "width": 88 }] }
                                    }
                                  },
                                  "header": {
                                    "c4TabbedHeaderRenderer": {
                                      "title": "Linksphotograph",
                                      "subscriberCountText": { "simpleText": "88.1万位订阅者" },
                                      "subscribeButton": { "subscribeButtonRenderer": { "subscribed": true, "channelId": "UCz0ONCn6eRcDJGsUzupc3TA" } }
                                    }
                                  },
                                  "contents": {
                                    "videoRenderer": { "videoId": "chVid000001", "title": { "simpleText": "Channel Video 1" } }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/next") && body.contains("\"videoId\":\"mt8UkFYfSBk\"") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "twoColumnWatchNextResults": {
                                      "results": {
                                        "results": {
                                          "contents": [
                                            {
                                              "videoPrimaryInfoRenderer": {
                                                "title": { "simpleText": "北极斯瓦尔巴群岛 4K" },
                                                "viewCount": { "videoViewCountRenderer": { "viewCount": { "simpleText": "224万次观看" } } },
                                                "videoActions": {
                                                  "menuRenderer": {
                                                    "topLevelButtons": [{
                                                      "segmentedLikeDislikeButtonViewModel": {
                                                        "likeButtonViewModel": {
                                                          "likeButtonViewModel": {
                                                            "toggleButtonViewModel": {
                                                              "toggleButtonViewModel": {
                                                                "isToggled": false,
                                                                "defaultButtonViewModel": { "buttonViewModel": { "title": "3.6万" } }
                                                              }
                                                            }
                                                          }
                                                        }
                                                      }
                                                    }]
                                                  }
                                                }
                                              }
                                            },
                                            {
                                              "videoSecondaryInfoRenderer": {
                                                "owner": {
                                                  "videoOwnerRenderer": {
                                                    "title": { "simpleText": "Linksphotograph" },
                                                    "subscriberCountText": { "simpleText": "88.1万位订阅者" },
                                                    "thumbnail": { "thumbnails": [{ "url": "https://yt3.ggpht.com/own=s68-c-k-c0x00ffffff-no-rj", "width": 68 }] },
                                                    "navigationEndpoint": { "browseEndpoint": { "browseId": "UCz0ONCn6eRcDJGsUzupc3TA" } }
                                                  }
                                                },
                                                "subscribeButton": {
                                                  "subscribeButtonRenderer": { "subscribed": false, "channelId": "UCz0ONCn6eRcDJGsUzupc3TA" }
                                                }
                                              }
                                            }
                                          ]
                                        }
                                      }
                                    }
                                  },
                                  "engagementPanels": [{
                                    "engagementPanelSectionListRenderer": {
                                      "panelIdentifier": "engagement-panel-comments-section",
                                      "header": {
                                        "engagementPanelTitleHeaderRenderer": {
                                          "contextualInfo": { "runs": [{ "text": "1,420" }] },
                                          "menu": {
                                            "sortFilterSubMenuRenderer": {
                                              "subMenuItems": [
                                                { "title": "热门", "serviceEndpoint": { "continuationCommand": { "token": "TOK_COMMENTS_TOP_123456789012345678901234567890" } } },
                                                { "title": "最新", "serviceEndpoint": { "continuationCommand": { "token": "TOK_COMMENTS_NEW_123456789012345678901234567890" } } }
                                              ]
                                            }
                                          }
                                        }
                                      }
                                    }
                                  }]
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/next") && body.contains("TOK_COMMENTS_TOP") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "onResponseReceivedEndpoints": [{
                                    "reloadContinuationItemsCommand": {
                                      "continuationItems": [
                                        {
                                          "commentThreadRenderer": {
                                            "commentViewModel": { "commentViewModel": { "commentKey": "ck_1", "commentId": "Ugz001", "pinnedText": "由作者置顶" } },
                                            "replies": {
                                              "commentRepliesRenderer": {
                                                "contents": [{
                                                  "continuationItemRenderer": {
                                                    "continuationEndpoint": { "continuationCommand": { "token": "TOK_REPLIES_1" } }
                                                  }
                                                }]
                                              }
                                            }
                                          }
                                        },
                                        {
                                          "continuationItemRenderer": {
                                            "continuationEndpoint": { "continuationCommand": { "token": "TOK_COMMENTS_PAGE2" } }
                                          }
                                        }
                                      ]
                                    }
                                  }],
                                  "frameworkUpdates": {
                                    "entityBatchUpdate": {
                                      "mutations": [{
                                        "entityKey": "ck_1",
                                        "payload": {
                                          "commentEntityPayload": {
                                            "key": "ck_1",
                                            "properties": { "commentId": "Ugz001", "content": { "content": "太震撼了！4K HDR 画质绝佳" }, "publishedTime": "2年前" },
                                            "author": { "channelId": "UCz0ONCn6eRcDJGsUzupc3TA", "displayName": "@linksphotograph", "avatarThumbnailUrl": "https://yt3.ggpht.com/av=s48", "isCreator": true },
                                            "toolbar": { "likeCountNotliked": "324", "replyCount": "40" }
                                          }
                                        }
                                      }]
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/next") && body.contains("TOK_REPLIES_1") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "onResponseReceivedEndpoints": [{
                                    "appendContinuationItemsAction": {
                                      "continuationItems": [
                                        { "commentViewModel": { "commentViewModel": { "commentKey": "rk_1", "commentId": "Ugz001.rep1" } } }
                                      ]
                                    }
                                  }],
                                  "frameworkUpdates": {
                                    "entityBatchUpdate": {
                                      "mutations": [{
                                        "entityKey": "rk_1",
                                        "payload": {
                                          "commentEntityPayload": {
                                            "key": "rk_1",
                                            "properties": { "commentId": "Ugz001.rep1", "content": { "content": "冰岛和法罗群岛也很推荐！" }, "publishedTime": "1年前" },
                                            "author": { "channelId": "UCviewer1", "displayName": "@viewer1", "avatarThumbnailUrl": "https://yt3.ggpht.com/v=s48", "isCreator": false },
                                            "toolbar": { "likeCountNotliked": "18" }
                                          }
                                        }
                                      }]
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/next") && body.contains("\"videoId\":\"liveChatVid1\"") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "contents": {
                                    "twoColumnWatchNextResults": {
                                      "conversationBar": {
                                        "liveChatRenderer": {
                                          "continuations": [{ "reloadContinuationData": { "continuation": "LC_INIT_CONT" } }]
                                        }
                                      }
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/live_chat/get_live_chat") ->
                        PluginHttpResponse(
                            status = 200,
                            ok = true,
                            finalUrl = req.url,
                            headers = emptyMap(),
                            body =
                                """
                                {
                                  "continuationContents": {
                                    "liveChatContinuation": {
                                      "continuations": [{ "invalidationContinuationData": { "continuation": "LC_NEXT_CONT", "timeoutMs": 4500 } }],
                                      "actions": [
                                        {
                                          "addChatItemAction": {
                                            "item": {
                                              "liveChatTextMessageRenderer": {
                                                "id": "m_1",
                                                "authorName": { "simpleText": "Lofi Girl" },
                                                "authorPhoto": { "thumbnails": [{ "url": "https://yt4.ggpht.com/lofi=s32", "width": 32 }] },
                                                "authorBadges": [{ "liveChatAuthorBadgeRenderer": { "icon": { "iconType": "OWNER" }, "tooltip": "所有者" } }],
                                                "message": { "runs": [{ "emoji": { "emojiId": "🎧" } }, { "emoji": { "isCustomEmoji": true, "shortcuts": [":face-fuchsia-wide-eyes:"] } }, { "text": " Hello spatial cinema!" }] },
                                                "timestampUsec": "1792428702130000"
                                              }
                                            }
                                          }
                                        },
                                        {
                                          "addChatItemAction": {
                                            "item": {
                                              "liveChatPaidMessageRenderer": {
                                                "id": "sc_1",
                                                "authorName": { "simpleText": "Supporter" },
                                                "purchaseAmountText": { "simpleText": "${'$'}10.00" },
                                                "bodyBackgroundColor": 4294945280,
                                                "message": { "runs": [{ "text": "Great 4K live!" }] },
                                                "timestampUsec": "1792428703130000"
                                              }
                                            }
                                          }
                                        }
                                      ]
                                    }
                                  }
                                }
                                """.trimIndent(),
                        )
                    req.url.contains("/youtubei/v1/like/") ||
                        req.url.contains("/youtubei/v1/subscription/") ||
                        req.url.contains("/youtubei/v1/browse/edit_playlist") -> {
                        mutatedEndpoints.add(req.url.substringAfter("/youtubei/v1/").substringBefore("?"))
                        PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = """{"status":"STATUS_SUCCEEDED"}""")
                    }
                    else -> PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = "{}")
                }
            }

        createYouTubeRuntime(transport, storage).use { rt ->
            // 1. Manifest capabilities declare v1.3.0 interactions, comments, liveChat
            assertTrue(rt.manifest.capabilities.interactions)
            assertTrue(rt.manifest.capabilities.comments)
            assertTrue(rt.manifest.capabilities.liveChat)

            // 2. Guest tabs omit Subscriptions; HD covers upgrade card art to hq720.jpg with original artFallback & avatar =s240
            assertEquals(listOf("home", "live", "me"), rt.getTabs().tabs.map { it.id })
            val feed = rt.getFeed("home")
            val entry = feed.sections.first().entries.first()
            assertEquals("https://i.ytimg.com/vi/hdCov000001/hq720.jpg", entry.art)
            assertEquals("https://i.ytimg.com/vi/hdCov000001/hqdefault.jpg?sqp=low", entry.artFallback)
            assertEquals("https://i.ytimg.com/vi/hdCov000001/maxresdefault.jpg", entry.banner)
            assertTrue("Expected upgraded =s240 avatar, got ${entry.authorAvatar}", entry.authorAvatar.contains("=s240"))

            // 3. Guest performAction cleanly signals requiresAuth = true without mutating
            val guestLike = rt.performAction("like", itemId = "mt8UkFYfSBk", active = true)
            assertFalse(guestLike.ok)
            assertTrue(guestLike.requiresAuth)
            assertTrue(mutatedEndpoints.isEmpty())

            // 4. Detail parses HD banner/art, embedded interactions, comments + sub-replies
            val detail = rt.getDetail("mt8UkFYfSBk")
            assertEquals("https://i.ytimg.com/vi/mt8UkFYfSBk/hq720.jpg", detail.hero!!.art)
            assertEquals("https://i.ytimg.com/vi/mt8UkFYfSBk/maxresdefault.jpg", detail.hero!!.banner)
            assertNotNull(detail.pluginInteractions)
            assertEquals("3.6万", detail.pluginInteractions!!.likeCountText)
            assertEquals("88.1万位订阅者", detail.pluginInteractions!!.subscriberCountText)

            val commentsPage = rt.getComments("mt8UkFYfSBk", sort = "top")
            assertEquals("1,420", commentsPage.totalText)
            assertEquals(1, commentsPage.items.size)
            assertTrue(commentsPage.hasMore)
            assertEquals("TOK_COMMENTS_PAGE2", commentsPage.cursor)
            val c0 = commentsPage.items[0]
            assertEquals("@linksphotograph", c0.authorName)
            assertTrue(c0.isCreator)
            assertTrue(c0.isPinned)
            assertEquals("324", c0.likeCountText)
            assertEquals(40, c0.replyCount)
            assertEquals("TOK_REPLIES_1", c0.replyCursor)

            val repliesPage = rt.getCommentReplies("mt8UkFYfSBk", c0.id, c0.replyCursor)
            assertEquals(1, repliesPage.items.size)
            assertTrue(repliesPage.items[0].content.contains("冰岛"))

            // 5. Live chat polls real messages (emoji + owner badge + SuperChat highlight)
            val chat = rt.pollLiveChat("liveChatVid1")
            assertFalse(chat.ended)
            assertEquals("LC_NEXT_CONT", chat.nextCursor)
            assertEquals(4500L, chat.pollIntervalMs)
            assertEquals(2, chat.messages.size)
            assertEquals("主播", chat.messages[0].authorBadge)
            assertTrue(chat.messages[0].text.contains("🎧"))
            assertFalse("Raw custom sticker slug must be stripped", chat.messages[0].text.contains(":face-"))
            assertEquals("${'$'}10.00", chat.messages[1].highlightLabel)
            assertEquals(5, chat.messages[1].mode)

            // 6. Authenticated state unlocks top-bar Subscriptions tab, Channel profileHeader, and Like/Subscribe/WatchLater mutations
            rt.completeWebAuth(mapOf("SAPISID" to "test_sapisid_v130"), "https://www.youtube.com/")
            assertEquals(listOf("home", "subscriptions", "live", "me"), rt.getTabs().tabs.map { it.id })
            val subFeed = rt.getFeed("subscriptions")
            assertEquals(listOf("subscriptions", "channels"), subFeed.filters.map { it.id })
            assertEquals("subVid00001", subFeed.sections.first().entries.first().id)

            val chPage = rt.getChannel("UCz0ONCn6eRcDJGsUzupc3TA")
            assertEquals("Linksphotograph", chPage.profileHeader?.name)
            assertTrue(chPage.pluginInteractions?.subscribed == true)

            val liked = rt.performAction("like", itemId = "mt8UkFYfSBk", active = true)
            assertTrue(liked.ok)
            assertTrue(liked.state?.liked == true)
            val subbed = rt.performAction("subscribe", channelId = "UCz0ONCn6eRcDJGsUzupc3TA", active = true)
            assertTrue(subbed.ok)
            assertTrue(subbed.state?.subscribed == true)
            val saved = rt.performAction("save", itemId = "mt8UkFYfSBk", active = true)
            assertTrue(saved.ok)
            assertTrue(saved.state?.saved == true)
            val likedComment = rt.performAction("like_comment", itemId = "mt8UkFYfSBk", channelId = c0.id, active = true)
            assertTrue(likedComment.ok)
            val commentsAfterLike = rt.getComments("mt8UkFYfSBk", sort = "top")
            assertTrue(commentsAfterLike.items.first().liked)
            assertEquals(listOf("like/like", "subscription/subscribe", "browse/edit_playlist"), mutatedEndpoints)
        }
    }

    @Test
    fun youtubePlugin_filtersIamfItag773AndSupportsLiveCategoriesWithRefreshRotation() {
        val liveSearchQueries = mutableListOf<String>()
        val transport =
            object : PluginHttpTransport {
                override fun execute(req: PluginHttpRequest, allowedDomains: List<String>): PluginHttpResponse {
                    val body = req.body.orEmpty()
                    fun okJson(json: String) =
                        PluginHttpResponse(status = 200, ok = true, finalUrl = req.url, headers = emptyMap(), body = json)
                    return when {
                        req.url.contains("/youtubei/v1/browse") && body.contains("FEtopics_live") ->
                            okJson(
                                """
                                {
                                  "contents": {
                                    "twoColumnBrowseResultsRenderer": {
                                      "tabs": [{
                                        "tabRenderer": {
                                          "content": {
                                            "richGridRenderer": {
                                              "contents": [
                                                { "videoRenderer": { "videoId": "hubLive0001", "title": { "runs": [{"text": "Hub Live 1"}] }, "badges": [{"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_LIVE_NOW", "label": "直播"}}] } }
                                              ]
                                            }
                                          }
                                        }
                                      }]
                                    }
                                  }
                                }
                                """.trimIndent()
                            )
                        req.url.contains("/youtubei/v1/search") -> {
                            val q = Regex("\"query\"\\s*:\\s*\"([^\"]+)\"").find(body)?.groupValues?.get(1).orEmpty()
                            liveSearchQueries += q
                            val idx = liveSearchQueries.size
                            okJson(
                                """
                                {
                                  "contents": {
                                    "twoColumnSearchResultsRenderer": {
                                      "primaryContents": {
                                        "sectionListRenderer": {
                                          "contents": [{
                                            "itemSectionRenderer": {
                                              "contents": [
                                                { "videoRenderer": { "videoId": "liveCat_${idx}_A", "title": { "runs": [{"text": "Live $q #$idx"}] }, "badges": [{"metadataBadgeRenderer": {"style": "BADGE_STYLE_TYPE_LIVE_NOW", "label": "直播"}}] } }
                                              ]
                                            }
                                          }]
                                        }
                                      }
                                    }
                                  }
                                }
                                """.trimIndent()
                            )
                        }
                        req.url.contains("/youtubei/v1/player") ->
                            okJson(
                                """
                                {
                                  "playabilityStatus": { "status": "OK" },
                                  "videoDetails": { "videoId": "9bw5-HNF5qI", "lengthSeconds": "260", "isLive": false },
                                  "playerConfig": {
                                    "mediaCommonConfig": {
                                      "mediaUstreamerRequestConfig": {
                                        "videoPlaybackUstreamerConfig": "AQIDBA=="
                                      }
                                    }
                                  },
                                  "streamingData": {
                                    "serverAbrStreamingUrl": "https://rr5.googlevideo.com/videoplayback?expire=9999999999",
                                    "adaptiveFormats": [
                                      {
                                        "itag": 701,
                                        "mimeType": "video/mp4; codecs=\"av01.0.12M.10.0.110.09.16.09.0\"",
                                        "width": 3840, "height": 2160, "fps": 30, "bitrate": 35913806, "averageBitrate": 20435242,
                                        "lastModified": "1767778354421233",
                                        "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084" }
                                      },
                                      {
                                        "itag": 337,
                                        "mimeType": "video/webm; codecs=\"vp9.2\"",
                                        "width": 3840, "height": 2160, "fps": 30, "bitrate": 24095359,
                                        "lastModified": "1767778865259001",
                                        "colorInfo": { "primaries": "COLOR_PRIMARIES_BT2020", "transferCharacteristics": "COLOR_TRANSFER_CHARACTERISTICS_SMPTEST2084" }
                                      },
                                      {
                                        "itag": 773,
                                        "mimeType": "audio/mp4; codecs=\"opus\"",
                                        "bitrate": 512000,
                                        "lastModified": "1767769711190381"
                                      },
                                      {
                                        "itag": 140,
                                        "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"",
                                        "bitrate": 138150,
                                        "lastModified": "1767769711190381"
                                      },
                                      {
                                        "itag": 251,
                                        "mimeType": "audio/webm; codecs=\"opus\"",
                                        "bitrate": 132729,
                                        "lastModified": "1767769715520515"
                                      }
                                    ]
                                  }
                                }
                                """.trimIndent()
                            )
                        req.url.contains("/watch") ->
                            PluginHttpResponse(200, true, req.url, emptyMap(), "<html>\"INNERTUBE_CLIENT_VERSION\":\"2.20260417.01.00\",\"STS\":20802001</html>")
                        else -> okJson("{}")
                    }
                }
            }

        val storage = InMemoryPluginStorageBackend()
        createYouTubeRuntime(transport, storage).use { rt ->
            // 1. Live tab exposes 8 category filters and rotates fresh streams on refresh=true
            val initialLive = rt.getFeed("live")
            assertEquals(
                listOf("all", "chinese", "gaming", "news", "music", "tech", "scenery", "sports"),
                initialLive.filters.map { it.id },
            )
            assertEquals("all", initialLive.selectedFilterId)
            assertEquals("hubLive0001", initialLive.sections.first().entries.first().id)

            val refreshedLive1 =
                rt.getFeed("live", filterId = "all", refresh = true, seenIds = listOf("hubLive0001"))
            val refreshedLive2 =
                rt.getFeed("live", filterId = "all", refresh = true, seenIds = listOf("hubLive0001", "liveCat_1_A"))
            assertTrue(
                "Refresh on live tab must return new items instead of repeating FEtopics_live",
                initialLive.sections.first().entries.first().id != refreshedLive1.sections.first().entries.first().id,
            )
            assertTrue(
                "Consecutive refreshes must rotate live queries",
                refreshedLive1.sections.first().entries.first().id != refreshedLive2.sections.first().entries.first().id,
            )

            val gamingLive = rt.getFeed("live", filterId = "gaming")
            assertEquals("gaming", gamingLive.selectedFilterId)
            assertTrue(liveSearchQueries.last().contains("gaming"))

            // 2. 9bw5-HNF5qI playback strictly filters out IAMF itag 773 and pairs 4K HDR10 AV1 (701) with AAC (140)
            val play = rt.resolvePlayback("9bw5-HNF5qI")
            assertEquals(PluginStreamTransport.UMP_SABR, play.transport)
            assertEquals(701, play.sabr?.selectedVideoItag)
            assertEquals("4K HDR10 AV1 (701) must pair AAC 140, NEVER IAMF 773", 140, play.sabr?.selectedAudioItag)
            assertTrue("itag 773 must be excluded from audioOptions", play.audioOptions.none { it.itag == 773 })
        }
    }

    @Test
    fun searchSupportsCategoryFiltersTvHtml5MusicAndChannelLockupsAndTransparentEmptyContinuationSkip() {
        val searchPayloads = mutableListOf<String>()
        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                if (req.url.contains("/youtubei/v1/search")) {
                    searchPayloads += body
                }
                val json =
                    when {
                        // Page 1 (TVHTML5-style lockups including MUSIC video + CHANNEL + SHORT)
                        req.url.contains("/youtubei/v1/search") &&
                            body.contains("\"query\":\"影视飓风\"") &&
                            !body.contains("\"params\"") ->
                            """
                            {
                              "contents": {
                                "sectionListRenderer": {
                                  "contents": [{
                                    "shelfRenderer": {
                                      "content": {
                                        "horizontalListRenderer": {
                                          "items": [
                                            {
                                              "lockupViewModel": {
                                                "contentId": "UC2cRwTuSWxxEtrRnT4lrlQA",
                                                "contentType": "LOCKUP_CONTENT_TYPE_CHANNEL",
                                                "contentImage": {
                                                  "thumbnailViewModel": {
                                                    "image": { "sources": [{ "url": "//yt3.ggpht.com/ms=s88-c-k-c0x00ffffff-no-rj", "width": 88 }] }
                                                  }
                                                },
                                                "metadata": {
                                                  "lockupMetadataViewModel": {
                                                    "title": { "content": "Mediastorm影视飓风" },
                                                    "metadata": {
                                                      "contentMetadataViewModel": {
                                                        "metadataRows": [{ "metadataParts": [{ "text": { "content": "102万位订阅者" } }] }]
                                                      }
                                                    }
                                                  }
                                                }
                                              }
                                            },
                                            {
                                              "lockupViewModel": {
                                                "contentId": "9bw5-HNF5qI",
                                                "contentType": "LOCKUP_CONTENT_TYPE_MUSIC",
                                                "metadata": {
                                                  "lockupMetadataViewModel": {
                                                    "title": { "content": "【HDR10】影视飓风年度样片" }
                                                  }
                                                }
                                              }
                                            },
                                            {
                                              "lockupViewModel": {
                                                "contentId": "shortOnly01",
                                                "contentType": "LOCKUP_CONTENT_TYPE_SHORT",
                                                "metadata": {
                                                  "lockupMetadataViewModel": {
                                                    "title": { "content": "Skipped Short" }
                                                  }
                                                }
                                              }
                                            }
                                          ],
                                          "continuations": [{ "nextContinuationData": { "continuation": "SRCH_CONT_SHORTS_ONLY" } }]
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                            """.trimIndent()
                        // Page 2 contains ONLY Shorts + continuation -> plugin must transparently hop to Page 3
                        req.url.contains("/youtubei/v1/search") && body.contains("SRCH_CONT_SHORTS_ONLY") ->
                            """
                            {
                              "continuationContents": {
                                "sectionListContinuation": {
                                  "contents": [{
                                    "shelfRenderer": {
                                      "content": {
                                        "horizontalListRenderer": {
                                          "items": [{
                                            "lockupViewModel": {
                                              "contentId": "shortOnly02",
                                              "contentType": "LOCKUP_CONTENT_TYPE_SHORT",
                                              "metadata": { "lockupMetadataViewModel": { "title": { "content": "Short 2" } } }
                                            }
                                          }],
                                          "continuations": [{ "nextContinuationData": { "continuation": "SRCH_CONT_REAL_PAGE3" } }]
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                            """.trimIndent()
                        // Page 3 has real video + no further continuation
                        req.url.contains("/youtubei/v1/search") && body.contains("SRCH_CONT_REAL_PAGE3") ->
                            """
                            {
                              "continuationContents": {
                                "sectionListContinuation": {
                                  "contents": [{
                                    "shelfRenderer": {
                                      "content": {
                                        "horizontalListRenderer": {
                                          "items": [{
                                            "lockupViewModel": {
                                              "contentId": "realVidPage3",
                                              "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                              "metadata": { "lockupMetadataViewModel": { "title": { "content": "Page 3 Real 4K Video" } } }
                                            }
                                          }]
                                        }
                                      }
                                    }
                                  }]
                                }
                              }
                            }
                            """.trimIndent()
                        // Filtered search: channel (`EgIQAg%3D%3D`)
                        req.url.contains("/youtubei/v1/search") && body.contains("EgIQAg%3D%3D") ->
                            """
                            {
                              "contents": {
                                "channelRenderer": {
                                  "channelId": "UCchanOnly01",
                                  "title": { "simpleText": "Channel Filter Result" }
                                }
                              }
                            }
                            """.trimIndent()
                        // Filtered search: live (`EgJAAQ%3D%3D`)
                        req.url.contains("/youtubei/v1/search") && body.contains("EgJAAQ%3D%3D") ->
                            """
                            {
                              "contents": {
                                "lockupViewModel": {
                                  "contentId": "liveSrch001",
                                  "contentType": "LOCKUP_CONTENT_TYPE_VIDEO",
                                  "metadata": { "lockupMetadataViewModel": { "title": { "content": "Live 4K Stream" } } }
                                }
                              }
                            }
                            """.trimIndent()
                        else -> "{}"
                    }
                PluginHttpResponse(200, true, req.url, emptyMap(), json)
            }

        createYouTubeRuntime(transport).use { rt ->
            // 1. Page 1 parses both LOCKUP_CONTENT_TYPE_CHANNEL (top shelf) and LOCKUP_CONTENT_TYPE_MUSIC (bottom grid), skipping Shorts
            val p1 = rt.search("影视飓风")
            assertEquals(listOf("all", "video", "channel", "live"), p1.filters.map { it.id })
            assertEquals("all", p1.selectedFilterId)
            assertEquals(listOf("相关频道", "相关视频"), p1.sections.map { it.name })
            assertEquals(listOf("UC2cRwTuSWxxEtrRnT4lrlQA"), p1.sections[0].entries.map { it.id })
            assertEquals(listOf("9bw5-HNF5qI"), p1.sections[1].entries.map { it.id })
            assertEquals("SRCH_CONT_SHORTS_ONLY", p1.cursor)
            assertTrue(p1.next)

            // 2. Loading Page 2 transparently skips the Shorts-only batch and returns Page 3's video
            val p2 = rt.search("影视飓风", cursor = p1.cursor, filterId = "all")
            assertEquals(1, p2.sections.size)
            assertEquals("相关视频", p2.sections[0].name)
            assertEquals(listOf("realVidPage3"), p2.sections[0].entries.map { it.id })
            assertFalse(p2.next)

            // 3. Merging Page 1 + Page 2 preserves top "相关频道" and appends video cleanly with zero cross-contamination
            val merged = dev.njzy.purevideo.ui.mergePaginatedSections(p1.sections, p2.sections)
            assertEquals(listOf("相关频道", "相关视频"), merged.map { it.name })
            assertEquals(listOf("UC2cRwTuSWxxEtrRnT4lrlQA"), merged[0].entries.map { it.id })
            assertEquals(listOf("9bw5-HNF5qI", "realVidPage3"), merged[1].entries.map { it.id })

            // 4. Category filters forward params cleanly
            val chOnly = rt.search("影视飓风", filterId = "channel")
            assertEquals("channel", chOnly.selectedFilterId)
            assertEquals(1, chOnly.sections.size)
            assertEquals("", chOnly.sections[0].name)
            assertEquals(listOf("UCchanOnly01"), chOnly.sections[0].entries.map { it.id })

            val liveOnly = rt.search("影视飓风", filterId = "live")
            assertEquals("live", liveOnly.selectedFilterId)
            assertEquals("Live", liveOnly.sections[0].entries[0].itemType)
            assertEquals("LIVE", liveOnly.sections[0].entries[0].badge)
        }
    }

    @Test
    fun oauthHardening_http200LoginRequiredRefreshesTokenPreservesAuthErrorAndIsolatesVisitorData() {
        val storage = InMemoryPluginStorageBackend()
        storage.set(
            "youtube:yt-test-src",
            "yt_oauth_json",
            """
            {
              "accessToken": "ya29.stale_token_v1",
              "refreshToken": "1//valid_refresh_tok",
              "expiresAtMs": ${System.currentTimeMillis() + 3_600_000L},
              "tokenType": "Bearer",
              "clientId": "123456789-mock.apps.googleusercontent.com",
              "clientSecret": "mock_secret_1234567890"
            }
            """.trimIndent(),
        )
        storage.set(
            "youtube:yt-test-src",
            "yt_account_json",
            """{"isLoggedIn":true,"accountName":"Cached TV User","authMethod":"device_code"}""",
        )

        var scenario = "http200_login_required_heal" // -> "preserve_unplayable" -> "verify_expired"
        var refreshCalls = 0
        var tvPlayerCalls = 0
        var androidVrSawAuth = false
        var tvPlayerSawVisitorHeader = false
        var tvPlayerSawVisitorContext = false

        val transport =
            MockInnertubeTransport { req ->
                val body = req.body.orEmpty()
                when {
                    req.url == "https://oauth2.googleapis.com/token" && body.contains("refresh_token") -> {
                        refreshCalls++
                        PluginHttpResponse(
                            200,
                            true,
                            req.url,
                            emptyMap(),
                            """{"access_token":"ya29.fresh_token_v2","expires_in":3600,"token_type":"Bearer"}""",
                        )
                    }
                    req.url.contains("/watch") ->
                        PluginHttpResponse(
                            200,
                            true,
                            req.url,
                            emptyMap(),
                            """<html>"INNERTUBE_CLIENT_VERSION":"2.20260417.01.00","STS":20802,"VISITOR_DATA":"CgtBTk9OX1dBVENIX1ZE"</html>""",
                        )
                    req.url.contains("/youtubei/v1/next") ->
                        PluginHttpResponse(
                            200,
                            true,
                            req.url,
                            emptyMap(),
                            """{"responseContext":{"visitorData":"CgtBTk9OX0RFVEFJT"}, "contents":{}}""",
                        )
                    req.url.contains("/youtubei/v1/player") -> {
                        val isTv = body.contains("\"clientName\":\"TVHTML5\"")
                        val isAndroidVr = body.contains("\"clientName\":\"ANDROID_VR\"")
                        val authHeader = req.headers["Authorization"].orEmpty()
                        if (isAndroidVr && authHeader.isNotBlank()) androidVrSawAuth = true
                        if (isTv) {
                            tvPlayerCalls++
                            if (req.headers.containsKey("X-Goog-Visitor-Id")) tvPlayerSawVisitorHeader = true
                            if (body.contains("\"visitorData\"")) tvPlayerSawVisitorContext = true
                        }
                        when (scenario) {
                            "http200_login_required_heal" ->
                                if (isTv && authHeader == "Bearer ya29.stale_token_v1") {
                                    PluginHttpResponse(
                                        200,
                                        true,
                                        req.url,
                                        emptyMap(),
                                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""",
                                    )
                                } else if (isTv && authHeader == "Bearer ya29.fresh_token_v2") {
                                    PluginHttpResponse(
                                        200,
                                        true,
                                        req.url,
                                        emptyMap(),
                                        """
                                        {
                                          "playabilityStatus": { "status": "OK" },
                                          "videoDetails": { "videoId": "healVid0001", "lengthSeconds": "120" },
                                          "playerConfig": { "mediaCommonConfig": { "mediaUstreamerRequestConfig": { "videoPlaybackUstreamerConfig": "AQ==" } } },
                                          "streamingData": {
                                            "serverAbrStreamingUrl": "https://rr1.googlevideo.com/videoplayback?expire=9999999999",
                                            "adaptiveFormats": [
                                              { "itag": 337, "mimeType": "video/webm; codecs=\"vp9.2\"", "width": 3840, "height": 2160, "fps": 30, "bitrate": 20000000 },
                                              { "itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 130000 }
                                            ]
                                          }
                                        }
                                        """.trimIndent(),
                                    )
                                } else {
                                    PluginHttpResponse(200, true, req.url, emptyMap(), """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"guest blocked"}}""")
                                }
                            "preserve_unplayable" ->
                                if (isTv) {
                                    PluginHttpResponse(
                                        200,
                                        true,
                                        req.url,
                                        emptyMap(),
                                        """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"上传者未在您所在的国家/地区提供此视频"}}""",
                                    )
                                } else {
                                    // Trailing anonymous WEB/MWEB/ANDROID_VR/IOS return LOGIN_REQUIRED
                                    PluginHttpResponse(
                                        200,
                                        true,
                                        req.url,
                                        emptyMap(),
                                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot"}}""",
                                    )
                                }
                            else -> PluginHttpResponse(200, true, req.url, emptyMap(), "{}")
                        }
                    }
                    req.url.contains("account/accounts_list") ->
                        // Unauthenticated 200 with no active account header -> strict verify must report expired!
                        PluginHttpResponse(200, true, req.url, emptyMap(), """{"actions":[]}""")
                    else -> PluginHttpResponse(200, true, req.url, emptyMap(), "{}")
                }
            }

        createYouTubeRuntime(transport, storage).use { rt ->
            // 1. Anonymous WEB detail fetch must NOT pollute STORAGE_VISITOR under OAuth
            rt.getDetail("healVid0001")
            assertTrue(
                "Anonymous WEB getDetail must not overwrite STORAGE_VISITOR while OAuth is active",
                storage.get("youtube:yt-test-src", "yt_visitor_data").isNullOrBlank(),
            )

            // 2. HTTP 200 LOGIN_REQUIRED on TVHTML5 triggers forced OAuth refresh & succeeds on retry;
            //    TVHTML5 OAuth requests never send anonymous visitorData
            val healed = rt.resolvePlayback("healVid0001")
            assertEquals(PluginStreamTransport.UMP_SABR, healed.transport)
            assertEquals("Expected 1 forced refresh on HTTP 200 LOGIN_REQUIRED", 1, refreshCalls)
            assertEquals("Expected initial TVHTML5 call + 1 post-refresh retry", 2, tvPlayerCalls)
            assertFalse("TVHTML5 OAuth must omit X-Goog-Visitor-Id", tvPlayerSawVisitorHeader)
            assertFalse("TVHTML5 OAuth must omit context.client.visitorData", tvPlayerSawVisitorContext)

            // 3. When authenticated TVHTML5 returns UNPLAYABLE and anonymous fallbacks return LOGIN_REQUIRED,
            //    resolvePlayback MUST preserve TVHTML5's real error and NEVER leak TV Bearer to ANDROID_VR!
            scenario = "preserve_unplayable"
            var preservedErr = ""
            try {
                rt.resolvePlayback("geoBlocked1")
            } catch (e: Exception) {
                preservedErr = e.message.orEmpty()
            }
            assertFalse("ANDROID_VR fallback must never receive TVHTML5 OAuth Bearer", androidVrSawAuth)
            assertTrue("Expected real UNPLAYABLE error, got: $preservedErr", preservedErr.contains("国家/地区"))
            assertFalse("Trailing anonymous IOS LOGIN_REQUIRED must NOT mask real error: $preservedErr", preservedErr.contains("LOGIN_REQUIRED"))

            // 4. getAuthState(verify = true) catches dead sessions instead of blindly returning cached yt_account_json
            assertTrue("Default cached getAuthState stays fast", rt.getAuthState(verify = false).isLoggedIn)
            val verified = rt.getAuthState(verify = true)
            assertFalse("Strict verify must surface dead session instead of stale cache", verified.isLoggedIn)
            assertTrue("Strict verify must mark loginExpired=true", verified.loginExpired)
        }
    }
}

package dev.njzy.purevideo

import androidx.media3.common.C
import dev.njzy.purevideo.core.source.bili.AppOAuthInfoStatus
import dev.njzy.purevideo.core.source.bili.BILI_OAUTH2_INFO_API
import dev.njzy.purevideo.core.source.bili.BILI_OAUTH2_REFRESH_API
import dev.njzy.purevideo.core.source.bili.BILI_OAUTH2_REFRESH_LEGACY_API
import dev.njzy.purevideo.core.source.bili.BiliAuth
import dev.njzy.purevideo.core.source.bili.BiliCredentials
import dev.njzy.purevideo.core.source.bili.CookieRefreshOutcome
import dev.njzy.purevideo.core.source.bili.buildBiliAppOAuthHeaders
import dev.njzy.purevideo.core.source.bili.extractCookieValueRaw
import dev.njzy.purevideo.core.source.bili.isBiliAccessKeyNearExpiry
import dev.njzy.purevideo.core.source.bili.parseAppOAuthInfoResponse
import dev.njzy.purevideo.core.source.bili.parseAppOAuthRefreshResponse
import dev.njzy.purevideo.core.source.bili.parseBiliLivePlayInfo
import dev.njzy.purevideo.core.source.bili.shouldCheckBiliSessionKeepAlive
import dev.njzy.purevideo.player.BehindLiveWindowRecoveryTracker
import dev.njzy.purevideo.player.CdnHostHealthRegistry
import dev.njzy.purevideo.player.ChunkHttpStatusException
import dev.njzy.purevideo.player.ChunkNodeHealthTracker
import dev.njzy.purevideo.player.ChunkOpenResult
import dev.njzy.purevideo.player.ChunkStreamUpstream
import dev.njzy.purevideo.player.ResilientChunkedStreamEngine
import dev.njzy.purevideo.player.ResilientStreamLoadErrorPolicy
import dev.njzy.purevideo.player.SLOW_REPROBE_INTERVAL_MS
import dev.njzy.purevideo.player.resolveChunkStreamTrackPolicy
import dev.njzy.purevideo.player.resolveResilientStreamRetryDelayMs
import java.io.ByteArrayOutputStream
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BiliKeepAliveAndPlaybackStabilityTest {

    // ==================== 1. Bilibili Dual-Channel Keep-Alive & OAuth2 Refresh ====================

    @Test
    fun `tv oauth2 login routes refresh through api v2 oauth2 refresh_token instead of web cookie refresh`() {
        val nowMs = 1_770_000_000_000L
        val creds =
            BiliCredentials(
                cookie = "SESSDATA=old_sess; bili_jct=old_jct; DedeUserID=10086",
                refreshToken = "app_refresh_token_1",
                accessKey = "app_access_key_1",
                accessKeyExpiresSec = (nowMs / 1000L) + 30L * 24L * 3600L,
                lastCookieCheckMs = nowMs - 25L * 3600L * 1000L,
            )
        val postUrls = mutableListOf<String>()
        val postHeaders = mutableListOf<Map<String, String>>()
        val postForms = mutableListOf<Map<String, String>>()
        val credsWithFp = creds.copy(buvid3 = "BUVID3-TEST-INFOC", bLsid = "AABBCCDD_19400000000")

        val outcome =
            BiliAuth.checkAndRefreshCookie(
                creds = credsWithFp,
                force = false,
                nowMs = nowMs,
                getFn = { targetUrl, _ ->
                    when {
                        targetUrl.startsWith(BILI_OAUTH2_INFO_API) ->
                            200 to """{"code":0,"data":{"mid":10086,"expires_in":2592000}}"""
                        else ->
                            200 to """{"code":0,"data":{"refresh":true,"timestamp":$nowMs}}"""
                    }
                },
                postFormFn = { targetUrl, headers, form ->
                    postUrls += targetUrl
                    postHeaders += headers
                    postForms += form
                    Triple(
                        200,
                        """{
                            "code": 0,
                            "data": {
                                "token_info": {
                                    "access_token": "app_access_key_2",
                                    "refresh_token": "app_refresh_token_2",
                                    "expires_in": 15552000
                                },
                                "cookie_info": {
                                    "cookies": [
                                        {"name": "SESSDATA", "value": "new_sess_2"},
                                        {"name": "bili_jct", "value": "new_jct_2"},
                                        {"name": "DedeUserID", "value": "10086"}
                                    ]
                                }
                            }
                        }""",
                        emptyList(),
                    )
                },
            )

        assertTrue("Expected Refreshed, got $outcome", outcome is CookieRefreshOutcome.Refreshed)
        val updated = (outcome as CookieRefreshOutcome.Refreshed).updatedCredentials
        assertEquals(listOf(BILI_OAUTH2_REFRESH_API), postUrls)
        assertEquals("BUVID3-TEST-INFOC", postHeaders.first()["Buvid"])
        assertTrue(postHeaders.first()["Cookie"].orEmpty().contains("buvid3=BUVID3-TEST-INFOC"))
        assertEquals("app_access_key_1", postForms.first()["access_token"])
        assertEquals("app_refresh_token_1", postForms.first()["refresh_token"])
        assertFalse(postForms.first()["sign"].isNullOrBlank())
        assertEquals("app_access_key_2", updated.accessKey)
        assertEquals("app_refresh_token_2", updated.refreshToken)
        assertEquals("new_sess_2", extractCookieValueRaw(updated.cookie, "SESSDATA"))
        assertEquals("new_jct_2", extractCookieValueRaw(updated.cookie, "bili_jct"))
        assertEquals((nowMs / 1000L) + 15_552_000L, updated.accessKeyExpiresSec)

        // Verify accessKeyExpiresSec round-trips cleanly through Vault secret JSON
        val roundTripped = BiliCredentials.decodeSecret(updated.encodeSecret())
        assertEquals(updated, roundTripped)
    }

    @Test
    fun `tv oauth2 login resurrects session via oauth2 refresh_token even when web cookie info returns -101`() {
        val nowMs = 1_770_000_000_000L
        val creds =
            BiliCredentials(
                cookie = "SESSDATA=expired_sess; bili_jct=expired_jct; DedeUserID=42",
                refreshToken = "app_rt_alive",
                accessKey = "app_ak_old",
                lastCookieCheckMs = nowMs - 1000L,
            )
        val calledPostUrls = mutableListOf<String>()

        val outcome =
            BiliAuth.checkAndRefreshCookie(
                creds = creds,
                force = true,
                nowMs = nowMs,
                getFn = { targetUrl, _ ->
                    if (targetUrl.startsWith(BILI_OAUTH2_INFO_API)) {
                        200 to """{"code":0,"data":{"mid":42,"expires_in":2592000}}"""
                    } else {
                        200 to """{"code":-101,"message":"账号未登录"}"""
                    }
                },
                postFormFn = { targetUrl, _, _ ->
                    calledPostUrls += targetUrl
                    Triple(
                        200,
                        """{
                            "code": 0,
                            "data": {
                                "token_info": {
                                    "access_token": "app_ak_resurrected",
                                    "refresh_token": "app_rt_next",
                                    "expires_in": 2592000
                                },
                                "cookie_info": {
                                    "cookies": [
                                        {"name": "SESSDATA", "value": "sess_resurrected"},
                                        {"name": "bili_jct", "value": "jct_resurrected"}
                                    ]
                                }
                            }
                        }""",
                        emptyList(),
                    )
                },
            )

        assertTrue(outcome is CookieRefreshOutcome.Refreshed)
        val updated = (outcome as CookieRefreshOutcome.Refreshed).updatedCredentials
        assertEquals(listOf(BILI_OAUTH2_REFRESH_API), calledPostUrls)
        assertEquals("app_ak_resurrected", updated.accessKey)
        assertEquals("sess_resurrected", extractCookieValueRaw(updated.cookie, "SESSDATA"))
        assertEquals("jct_resurrected", extractCookieValueRaw(updated.cookie, "bili_jct"))
    }

    @Test
    fun `tv oauth2 near-expiry access_key triggers proactive renewal even inside 24h check window`() {
        val nowMs = 1_770_000_000_000L
        val creds =
            BiliCredentials(
                cookie = "SESSDATA=s1; bili_jct=j1",
                refreshToken = "rt1",
                accessKey = "ak1",
                accessKeyExpiresSec = (nowMs / 1000L) + 2L * 24L * 3600L, // 2 days left (< 7 day lead)
                lastCookieCheckMs = nowMs - 60_000L, // checked 1 min ago
            )
        assertTrue(isBiliAccessKeyNearExpiry(creds, nowMs))
        assertTrue(shouldCheckBiliSessionKeepAlive(creds, nowMs))

        var oauthRefreshCalled = false
        val outcome =
            BiliAuth.checkAndRefreshCookie(
                creds = creds,
                force = false,
                nowMs = nowMs,
                getFn = { _, _ -> error("Should not wait on web cookie/info when accessKey is near expiry") },
                postFormFn = { targetUrl, _, _ ->
                    oauthRefreshCalled = targetUrl == BILI_OAUTH2_REFRESH_API
                    Triple(
                        200,
                        """{"code":0,"data":{"token_info":{"access_token":"ak2","refresh_token":"rt2","expires_in":15552000},"cookie_info":{"cookies":[{"name":"SESSDATA","value":"s2"},{"name":"bili_jct","value":"j2"}]}}}""",
                        emptyList(),
                    )
                },
            )
        assertTrue(oauthRefreshCalled)
        assertTrue(outcome is CookieRefreshOutcome.Refreshed)
    }

    @Test
    fun `oauth2 info backfills upgraded account expiry, renews near-expiry access_key, and refresh falls back to legacy v2`() {
        val nowMs = 1_770_000_000_000L
        val upgradedCreds =
            BiliCredentials(
                cookie = "SESSDATA=s1; bili_jct=j1",
                refreshToken = "rt1",
                accessKey = "ak1",
                accessKeyExpiresSec = 0L, // Upgraded from older build without expiry
                buvid3 = "BUVID3-UPG",
                lastCookieCheckMs = nowMs - 25L * 3600L * 1000L,
            )

        // 1. Healthy oauth2/info backfills server expires_in onto CookieRefreshOutcome.Valid
        val validOutcome =
            BiliAuth.checkAndRefreshCookie(
                creds = upgradedCreds,
                force = false,
                nowMs = nowMs,
                getFn = { targetUrl, headers ->
                    when {
                        targetUrl.startsWith(BILI_OAUTH2_INFO_API) -> {
                            assertEquals("BUVID3-UPG", headers["Buvid"])
                            assertTrue(targetUrl.contains("access_key=ak1"))
                            assertTrue(targetUrl.contains("sign="))
                            200 to """{"code":0,"data":{"mid":100,"expires_in":15552000}}"""
                        }
                        else -> 200 to """{"code":0,"data":{"refresh":false}}"""
                    }
                },
            )
        assertTrue(validOutcome is CookieRefreshOutcome.Valid)
        assertEquals((nowMs / 1000L) + 15_552_000L, (validOutcome as CookieRefreshOutcome.Valid).accessKeyExpiresSec)

        // 2. oauth2/info reports only 2 days remaining -> triggers refresh immediately (and falls back from x/passport-login to api/v2 on 404)
        val attemptedEndpoints = mutableListOf<String>()
        val fallbackOutcome =
            BiliAuth.checkAndRefreshCookie(
                creds = upgradedCreds,
                force = false,
                nowMs = nowMs,
                getFn = { targetUrl, _ ->
                    assertTrue(targetUrl.startsWith(BILI_OAUTH2_INFO_API))
                    200 to """{"code":0,"data":{"mid":100,"expires_in":172800}}"""
                },
                postFormFn = { targetUrl, headers, _ ->
                    attemptedEndpoints += targetUrl
                    assertEquals("BUVID3-UPG", headers["Buvid"])
                    if (targetUrl == BILI_OAUTH2_REFRESH_API) {
                        Triple(404, "", emptyList())
                    } else {
                        Triple(
                            200,
                            """{"code":0,"data":{"token_info":{"access_token":"ak_v2","refresh_token":"rt_v2","expires_in":15552000},"cookie_info":{"cookies":[{"name":"SESSDATA","value":"s_v2"},{"name":"bili_jct","value":"j_v2"}]}}}""",
                            emptyList(),
                        )
                    }
                },
            )
        assertTrue(fallbackOutcome is CookieRefreshOutcome.Refreshed)
        assertEquals(listOf(BILI_OAUTH2_REFRESH_API, BILI_OAUTH2_REFRESH_LEGACY_API), attemptedEndpoints)
        assertEquals("ak_v2", (fallbackOutcome as CookieRefreshOutcome.Refreshed).updatedCredentials.accessKey)

        // 3. Pure parser & header helper direct checks
        val expiredInfo = parseAppOAuthInfoResponse(JSONObject("""{"code":-101}"""), nowMs)
        assertEquals(AppOAuthInfoStatus.Expired, expiredInfo)
        val abnormalInfo = parseAppOAuthInfoResponse(JSONObject("""{"code":61000,"message":"登录状态异常"}"""), nowMs)
        assertEquals(AppOAuthInfoStatus.Expired, abnormalInfo)
        val headers = buildBiliAppOAuthHeaders(upgradedCreds)
        assertEquals("BUVID3-UPG", headers["Buvid"])
        assertTrue(headers["Cookie"].orEmpty().contains("buvid3=BUVID3-UPG"))
    }

    @Test
    fun `parseAppOAuthRefreshResponse classifies expired codes and refuses blank cookies`() {
        val base = BiliCredentials(cookie = "SESSDATA=s; bili_jct=j", refreshToken = "rt", accessKey = "ak")
        assertEquals(
            CookieRefreshOutcome.Expired,
            parseAppOAuthRefreshResponse(JSONObject("""{"code":-101}"""), base, 1_000L),
        )
        assertEquals(
            CookieRefreshOutcome.Expired,
            parseAppOAuthRefreshResponse(JSONObject("""{"code":-663}"""), base, 1_000L),
        )
        val blankExisting = BiliCredentials(cookie = "", refreshToken = "rt", accessKey = "ak")
        val missingTokens =
            parseAppOAuthRefreshResponse(
                JSONObject("""{"code":0,"data":{"token_info":{"access_token":"ak2","refresh_token":"rt2"}}}"""),
                blankExisting,
                1_000L,
            )
        assertTrue(missingTokens is CookieRefreshOutcome.Failed)
    }

    @Test
    fun `legacy web qr refresh persists rotated credentials BEFORE calling confirm refresh and aborts on blank cookie`() {
        val nowMs = 1_770_000_000_000L
        val legacyCreds =
            BiliCredentials(
                cookie = "SESSDATA=old_s; bili_jct=old_j; DedeUserID=99",
                refreshToken = "web_ac_time_1",
                accessKey = "",
                lastCookieCheckMs = nowMs - 48L * 3600L * 1000L,
            )
        val events = mutableListOf<String>()

        val outcome =
            BiliAuth.checkAndRefreshCookie(
                creds = legacyCreds,
                force = false,
                nowMs = nowMs,
                onBeforeConfirmWebRefresh = { updated ->
                    events += "persist:${extractCookieValueRaw(updated.cookie, "SESSDATA")}"
                },
                getFn = { targetUrl, _ ->
                    when {
                        "cookie/info" in targetUrl -> 200 to """{"code":0,"data":{"refresh":true,"timestamp":$nowMs}}"""
                        "/correspond/1/" in targetUrl -> 200 to """<html><div id="1-name">a1b2c3d4e5f61234567890abcdef1234</div></html>"""
                        else -> error("Unexpected GET $targetUrl")
                    }
                },
                postFormFn = { targetUrl, _, _ ->
                    when {
                        "cookie/refresh" in targetUrl -> {
                            events += "cookie_refresh"
                            Triple(
                                200,
                                """{"code":0,"data":{"refresh_token":"web_ac_time_2"}}""",
                                listOf("SESSDATA=new_s; Path=/", "bili_jct=new_j; Path=/"),
                            )
                        }
                        "confirm/refresh" in targetUrl -> {
                            events += "confirm_refresh"
                            Triple(200, """{"code":0}""", emptyList())
                        }
                        else -> error("Unexpected POST $targetUrl")
                    }
                },
            )

        assertTrue("Expected Refreshed, got $outcome", outcome is CookieRefreshOutcome.Refreshed)
        assertEquals(listOf("cookie_refresh", "persist:new_s", "confirm_refresh"), events)

        // Verify blank Set-Cookie aborts WITHOUT revoking old session via confirm/refresh
        val abortEvents = mutableListOf<String>()
        val aborted =
            BiliAuth.checkAndRefreshCookie(
                creds = legacyCreds,
                force = false,
                nowMs = nowMs,
                onBeforeConfirmWebRefresh = { abortEvents += "persist" },
                getFn = { targetUrl, _ ->
                    when {
                        "cookie/info" in targetUrl -> 200 to """{"code":0,"data":{"refresh":true,"timestamp":$nowMs}}"""
                        "/correspond/1/" in targetUrl -> 200 to """<html><div id="1-name">a1b2c3d4e5f61234567890abcdef1234</div></html>"""
                        else -> error("Unexpected GET $targetUrl")
                    }
                },
                postFormFn = { targetUrl, _, _ ->
                    when {
                        "cookie/refresh" in targetUrl -> {
                            abortEvents += "cookie_refresh"
                            Triple(200, """{"code":0,"data":{"refresh_token":"web_ac_time_2"}}""", emptyList())
                        }
                        "confirm/refresh" in targetUrl -> {
                            abortEvents += "confirm_refresh"
                            Triple(200, """{"code":0}""", emptyList())
                        }
                        else -> error("Unexpected POST $targetUrl")
                    }
                },
            )
        assertTrue(aborted is CookieRefreshOutcome.Failed)
        assertEquals(listOf("cookie_refresh"), abortEvents)
    }

    // ==================== 2. VOD Playback Stability: Kernel Idle Drain, Tail Fallback, N-Node Lock, Host Memory ====================

    @Test
    fun `deferred idle fin or rst after draining kernel tcp receive buffer still reconnects in-place without banning primary`() {
        val totalSize = 4 * 1024 * 1024
        val payload = ByteArray(totalSize) { ((it * 53 + 7) and 0xFF).toByte() }
        val primary = "https://upos-sz-mirrorcos.bilivideo.com/upgcxcode/1/2/v.m4s"
        val backup = "https://upos-sz-mirrorali.bilivideo.com/upgcxcode/1/2/v.m4s"
        val fakeNowNs = AtomicLong(10_000_000_000L)
        val activeIdx = AtomicInteger(0)
        val health = ChunkNodeHealthTracker(2, listOf(primary, backup))
        val opens = mutableListOf<Pair<String, Long>>()

        var droppedAfterDrain = false
        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url to position
                    pos = position.toInt()
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    // After 25s idle gap at 1 MiB, simulate 512 KiB drained from Android kernel SO_RCVBUF
                    // in tiny 64 KiB bursts (updating lastReadCompletedNs!), followed by CDN FIN/RST at 1.5 MiB!
                    if (!droppedAfterDrain && pos == 1_536 * 1024) {
                        droppedAfterDrain = true
                        throw SocketException("Connection reset by peer")
                    }
                    val n = minOf(length, totalSize - pos, 64 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    fakeNowNs.addAndGet(2_000_000L) // 2ms read from kernel buffer
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(primary, backup),
                activeIndexHolder = activeIdx,
                nodeHealthTracker = health,
                clockNs = { fakeNowNs.get() },
            )
        engine.open(primary, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var readBytes = 0
        while (true) {
            if (readBytes == 1024 * 1024) {
                // Full-buffer ExoPlayer pause for 25 seconds
                fakeNowNs.addAndGet(25_000_000_000L)
            }
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
            readBytes += n
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(0, activeIdx.get())
        assertFalse("Primary host must NOT be blacklisted on post-idle kernel-drain RST", health.isInCooldown(0, fakeNowNs.get() / 1_000_000L))
        assertEquals(listOf(primary to 0L, primary to 1_536L * 1024L), opens)
    }

    @Test
    fun `excludeFirstIdx remains tail fallback when all alternate mirrors return 403 and mid-stream slow switch aborts call`() {
        val totalSize = 512 * 1024
        val payload = ByteArray(totalSize) { ((it * 17 + 3) and 0xFF).toByte() }
        val primary = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"
        val badSynth1 = "https://upos-sz-mirrorali.bilivideo.com/v.m4s"
        val badSynth2 = "https://upos-sz-mirrorhwb.bilivideo.com/v.m4s"
        val abortCount = AtomicInteger(0)
        var primaryDroppedOnce = false
        val opens = mutableListOf<String>()

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += url
                    if (url != primary) throw ChunkHttpStatusException(403, "Forbidden")
                    pos = position.toInt()
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    if (!primaryDroppedOnce && pos == 128 * 1024) {
                        primaryDroppedOnce = true
                        throw SocketException("Broken pipe")
                    }
                    val n = minOf(length, totalSize - pos, 64 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun abort() {
                    abortCount.incrementAndGet()
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(primary, badSynth1, badSynth2),
            )
        engine.open(primary, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(listOf(primary, badSynth1, badSynth2, primary), opens)
        assertTrue("Mid-stream failure must abort upstream call before close", abortCount.get() >= 1)
    }

    @Test
    fun `seven equally throttled mirrors never enter an infinite 15s slow-switch storm after 50s cooldown expires`() {
        val tracker = ChunkNodeHealthTracker(7)
        var cur = 0
        var nowMs = 10_000L
        val switches = mutableListOf<Pair<Int, Int>>()

        // Simulate 160 seconds of playback (well past 50s slowNodeCooldownMs!) where all 7 mirrors
        // deliver the exact same 1.2 MB/s (below a 2.0 MB/s threshold).
        repeat(10) {
            tracker.markSlowCooldown(cur, nowMs = nowMs, cooldownMs = 50_000L, measuredBps = 1_200_000L)
            val next = tracker.selectBestSlowSwitchTarget(currentIdx = cur, nowMs = nowMs, measuredCurrentBps = 1_200_000L)
            if (next != null) {
                tracker.recordSlowSwitch(cur, nowMs)
                switches += cur to next
                cur = next
            }
            nowMs += 16_000L
        }

        // At most 6 initial exploratory probes (visiting #1..#6 once each), then ZERO ping-pong for 3 full minutes!
        assertEquals(6, switches.size)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), switches.map { it.second })

        // Even at t + 160s (< 180s reprobe interval), still no pointless switch across equal-speed mirrors
        assertNull(tracker.selectBestSlowSwitchTarget(currentIdx = cur, nowMs = 10_000L + 160_000L, measuredCurrentBps = 1_200_000L))
        // After SLOW_REPROBE_INTERVAL_MS (180s), stale mirror #0 becomes eligible for reprobe again
        assertEquals(0, tracker.selectBestSlowSwitchTarget(currentIdx = cur, nowMs = 10_000L + SLOW_REPROBE_INTERVAL_MS + 1_000L, measuredCurrentBps = 1_200_000L))
    }

    @Test
    fun `cdn host health registry preserves bad host memory across player rebuilds with refreshed query tokens`() {
        val nowMs = AtomicLong(100_000L)
        val registry = CdnHostHealthRegistry(clockMs = { nowMs.get() })
        val v1Urls =
            listOf(
                "https://upos-sz-bad.bilivideo.com/upgcxcode/v.m4s?deadline=1000&upsig=aaa",
                "https://upos-sz-good.bilivideo.com/upgcxcode/v.m4s?deadline=1000&upsig=aaa",
            )
        val tracker1 = ChunkNodeHealthTracker(v1Urls.size, v1Urls, registry)
        tracker1.markHardFailure(0, nowMs = nowMs.get(), cooldownMs = 50_000L)

        // Simulate retry++ rebuilding ExoPlayer with fresh query tokens on the exact same CDN hosts
        val v2Urls =
            listOf(
                "https://upos-sz-bad.bilivideo.com/upgcxcode/v.m4s?deadline=2000&upsig=bbb",
                "https://upos-sz-good.bilivideo.com/upgcxcode/v.m4s?deadline=2000&upsig=bbb",
            )
        val tracker2 = ChunkNodeHealthTracker(v2Urls.size, v2Urls, registry)
        val order = tracker2.buildAttemptOrder(preferredIdx = 0, excludeFirstIdx = -1, nowMs = nowMs.get() + 2_000L)
        assertEquals("Rebuilt player must start on healthy host #1 instead of re-hitting bad host #0", listOf(1, 0), order)
    }

    @Test
    fun `resilient stream load error policy fails fast on 403 and caps transient outer retries to one`() {
        val policy = ResilientStreamLoadErrorPolicy(maxOuterRetries = 1, retryDelayMs = 500L)
        assertEquals(
            C.TIME_UNSET,
            resolveResilientStreamRetryDelayMs(ChunkHttpStatusException(403, "Forbidden"), errorCount = 1),
        )
        assertEquals(
            C.TIME_UNSET,
            resolveResilientStreamRetryDelayMs(ChunkHttpStatusException(410, "Gone"), errorCount = 1),
        )
        assertEquals(
            500L,
            resolveResilientStreamRetryDelayMs(SocketTimeoutException("read timeout"), errorCount = 1),
        )
        assertEquals(
            C.TIME_UNSET,
            resolveResilientStreamRetryDelayMs(SocketTimeoutException("read timeout"), errorCount = 2),
        )
        assertEquals(1, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))
    }

    // ==================== 3. Live Playback Stability: Format Fallback & Behind-Live-Window ====================

    @Test
    fun `parseBiliLivePlayInfo preserves primary fmp4 urls while exposing ts and flv fallbacks`() {
        val data =
            JSONObject(
                """{
                    "room_id": 777,
                    "live_status": 1,
                    "playurl_info": {
                        "playurl": {
                            "stream": [
                                {
                                    "protocol_name": "http_stream",
                                    "format": [{
                                        "format_name": "flv",
                                        "codec": [{
                                            "codec_name": "avc",
                                            "current_qn": 10000,
                                            "accept_qn": [10000],
                                            "base_url": "/live-bvc/room777.flv",
                                            "url_info": [{"host": "https://d1--cn-gotcha04.bilivideo.com", "extra": "?k=flv"}]
                                        }]
                                    }]
                                },
                                {
                                    "protocol_name": "http_hls",
                                    "format": [
                                        {
                                            "format_name": "ts",
                                            "codec": [{
                                                "codec_name": "avc",
                                                "current_qn": 10000,
                                                "accept_qn": [10000],
                                                "base_url": "/live-bvc/ts/index.m3u8",
                                                "url_info": [{"host": "https://d1--cn-gotcha04.bilivideo.com", "extra": "?k=ts"}]
                                            }]
                                        },
                                        {
                                            "format_name": "fmp4",
                                            "codec": [{
                                                "codec_name": "avc",
                                                "current_qn": 10000,
                                                "accept_qn": [10000],
                                                "base_url": "/live-bvc/fmp4/index.m3u8",
                                                "url_info": [{"host": "https://upos-sz-mirrorcos.bilivideo.com", "extra": "?k=fmp4"}]
                                            }]
                                        }
                                    ]
                                }
                            ]
                        }
                    }
                }"""
            )
        val sel = parseBiliLivePlayInfo(data, preferredQn = 10000)
        assertEquals(1, sel.urls.size)
        assertTrue(sel.urls[0].contains("/fmp4/index.m3u8"))
        assertEquals(2, sel.fallbackUrls.size)
        assertTrue(sel.fallbackUrls[0].contains("/ts/index.m3u8"))
        assertTrue(sel.fallbackUrls[1].contains(".flv"))
    }

    @Test
    fun `behind live window recovery tracker allows up to three in-place snaps per 30s then escalates`() {
        val tracker = BehindLiveWindowRecoveryTracker(maxRecoveriesInWindow = 3, windowMs = 30_000L)
        assertTrue(tracker.allowInPlaceRecovery(10_000L))
        assertTrue(tracker.allowInPlaceRecovery(15_000L))
        assertTrue(tracker.allowInPlaceRecovery(20_000L))
        assertFalse("4th drift inside 30s must escalate to line/format failover", tracker.allowInPlaceRecovery(25_000L))
        // After the 10_000L timestamp slides past 30s window, recovery opens again
        assertTrue(tracker.allowInPlaceRecovery(41_000L))
        tracker.reset()
        assertTrue(tracker.allowInPlaceRecovery(42_000L))
    }

    @Test
    fun `single-url non-idle truncated eof reconnects once in-place without premature end`() {
        val totalSize = 256 * 1024
        val payload = ByteArray(totalSize) { ((it * 31 + 5) and 0xFF).toByte() }
        val singleUrl = "https://upos-sz-mirrorcos.bilivideo.com/single.m4s"
        val opens = mutableListOf<Long>()
        var truncatedOnce = false

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    opens += position
                    pos = position.toInt()
                    return ChunkOpenResult(
                        bytesReturned = (totalSize - pos).toLong(),
                        responseHeaders = mapOf("Content-Range" to listOf("bytes $pos-${totalSize - 1}/$totalSize")),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= totalSize) return C.RESULT_END_OF_INPUT
                    if (!truncatedOnce && pos == 128 * 1024) {
                        truncatedOnce = true
                        return C.RESULT_END_OF_INPUT
                    }
                    val n = minOf(length, totalSize - pos, 64 * 1024)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(singleUrl),
                trackPolicy = resolveChunkStreamTrackPolicy(isAudioTrack = false, targetBitrateBps = 8_000_000L),
            )
        engine.open(singleUrl, 0L, C.LENGTH_UNSET.toLong())
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertEquals(listOf(0L, 128L * 1024L), opens)
    }
}

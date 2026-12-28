package dev.njzy.purevideo

import dev.njzy.purevideo.core.update.*
import dev.njzy.purevideo.ui.SpatialSoundKind
import dev.njzy.purevideo.ui.generateSpatialSoundPcm
import dev.njzy.purevideo.ui.isUpdateStateOrbVisible
import dev.njzy.purevideo.ui.openRootModalStack
import dev.njzy.purevideo.ui.popModalStack
import dev.njzy.purevideo.ui.pushModalStack
import dev.njzy.purevideo.ui.resolveTopNavOffsetX
import dev.njzy.purevideo.ui.resolveUpdateOrbTooltipText
import dev.njzy.purevideo.ui.resolveUpdateSettingsSubtitle
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test

class UpdatePolicyTest {
    private val sampleSha =
        "57a7f0a82257ed11fbb62a9cff22b8727471cf8c010ae26ae33d565a360b262f"
    private val otherCertSha =
        "1111111111111111111111111111111111111111111111111111111111111111"

    @Test
    fun semVerParsingRejectsPrereleaseAndMalformed() {
        assertEquals(SemVer(1, 0, 47), parseStableSemVer("v1.0.47"))
        assertEquals(SemVer(1, 2, 0), parseStableSemVer("1.2.0"))
        assertEquals(SemVer(2, 10, 3), parseStableSemVer(" V2.10.3 "))
        assertNull(parseStableSemVer("v1.0.47-alpha.1"))
        assertNull(parseStableSemVer("v1.0.47-beta"))
        assertNull(parseStableSemVer("1.0.47-rc1"))
        assertNull(parseStableSemVer("1.0.47-debug"))
        assertNull(parseStableSemVer("1.0"))
        assertNull(parseStableSemVer(""))
        assertEquals(SemVer(1, 0, 46), parseInstalledSemVer("1.0.46-debug"))
    }

    @Test
    fun remoteVersionComparisonAcrossSemVerAndVersionCode() {
        assertTrue(isRemoteVersionNewer("1.0.46", 146, "1.0.47", 147))
        assertTrue(isRemoteVersionNewer("1.0.46-debug", 146, "1.0.47", 147))
        assertTrue(isRemoteVersionNewer("1.0.46", 146, "1.1.0", 0))
        assertTrue(isRemoteVersionNewer("1.0.46", 146, "2.0.0", 0))
        assertFalse(isRemoteVersionNewer("1.0.46", 146, "1.0.46", 146))
        assertFalse(isRemoteVersionNewer("1.0.46", 146, "1.0.45", 145))
        assertFalse(isRemoteVersionNewer("1.0.46", 146, "1.0.47-rc1", 147))
        assertTrue(isRemoteVersionNewer("1.0.46", 146, "1.0.46", 147))
    }

    @Test
    fun channelEligibilityMatrixCoversOfficialVibeLabDebugAndThirdParty() {
        // 1. Official open-source Release build
        assertEquals(
            UpdateChannelEligibility.ELIGIBLE,
            evaluateUpdateEligibility(
                buildConfigEnabled = true,
                isDebuggable = false,
                installedCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ),
        )
        // 2. Keyless Vibe Lab build (IN_APP_UPDATE_ENABLED == false)
        assertEquals(
            UpdateChannelEligibility.DISABLED_AT_BUILD,
            evaluateUpdateEligibility(
                buildConfigEnabled = false,
                isDebuggable = false,
                installedCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ),
        )
        // 3. Vibe Lab re-signed or 3rd-party self-compiled build
        assertEquals(
            UpdateChannelEligibility.NON_OFFICIAL_SIGNATURE,
            evaluateUpdateEligibility(
                buildConfigEnabled = true,
                isDebuggable = false,
                installedCertSha256s = setOf(otherCertSha),
            ),
        )
        // 4. Plain Debug build (muted by default)
        assertEquals(
            UpdateChannelEligibility.DEBUG_BUILD,
            evaluateUpdateEligibility(
                buildConfigEnabled = true,
                isDebuggable = true,
                installedCertSha256s = setOf(otherCertSha),
                debugMockOverride = false,
            ),
        )
        // 5. Debug build with explicit local mock override (emulator E2E)
        assertEquals(
            UpdateChannelEligibility.ELIGIBLE,
            evaluateUpdateEligibility(
                buildConfigEnabled = true,
                isDebuggable = true,
                installedCertSha256s = setOf(otherCertSha),
                debugMockOverride = true,
            ),
        )
    }

    @Test
    fun sha256NormalizationAndValidation() {
        assertEquals(sampleSha, normalizeSha256Hex("sha256:$sampleSha"))
        assertEquals(sampleSha, normalizeSha256Hex("SHA256:${sampleSha.uppercase()}"))
        val colonForm = sampleSha.chunked(2).joinToString(":").uppercase()
        assertEquals(sampleSha, normalizeSha256Hex(colonForm))
        assertTrue(isValidSha256Hex(sampleSha))
        assertFalse(isValidSha256Hex("not-a-sha"))
        assertFalse(isValidSha256Hex(sampleSha.dropLast(1)))
        assertEquals("", normalizeSha256Hex("zzzz" + sampleSha.drop(4)))
    }

    @Test
    fun allowedUpdateUrlEnforcesHttpsOutsideLoopbackMode() {
        assertTrue(isAllowedUpdateUrl("https://njzydark.github.io/PureVideo/latest.json"))
        assertFalse(isAllowedUpdateUrl("http://njzydark.github.io/PureVideo/latest.json"))
        assertFalse(isAllowedUpdateUrl("http://127.0.0.1:18099/latest.json", allowLoopbackHttp = false))
        assertTrue(isAllowedUpdateUrl("http://127.0.0.1:18099/latest.json", allowLoopbackHttp = true))
        assertTrue(isAllowedUpdateUrl("http://localhost:18099/app.apk", allowLoopbackHttp = true))
        assertFalse(isAllowedUpdateUrl("http://192.168.1.2/app.apk", allowLoopbackHttp = true))
    }

    @Test
    fun parsePrimaryLatestJsonValidAndInvalidCases() {
        val raw =
            """
            {
              "schemaVersion": 1,
              "tag": "v1.0.47",
              "versionName": "1.0.47",
              "versionCode": 147,
              "minSdk": 35,
              "publishedAt": "2026-12-25T10:00:00Z",
              "releaseUrl": "https://github.com/njzydark/PureVideo/releases/tag/v1.0.47",
              "apkName": "PureVideo-v1.0.47-arm64-v8a.apk",
              "apkSize": 55123456,
              "sha256": "$sampleSha",
              "apkUrl": "https://github.com/njzydark/PureVideo/releases/download/v1.0.47/PureVideo-v1.0.47-arm64-v8a.apk",
              "notesMarkdown": "### 更新亮点\n- 新增 **应用内检查更新**"
            }
            """.trimIndent()
        val parsed = parsePrimaryManifestJson(raw)
        assertNotNull(parsed)
        assertEquals("v1.0.47", parsed!!.tag)
        assertEquals("1.0.47", parsed.versionName)
        assertEquals(147L, parsed.versionCode)
        assertEquals(35, parsed.minSdk)
        assertEquals(55123456L, parsed.apkSize)
        assertEquals(sampleSha, parsed.sha256)
        assertEquals("官网镜像", parsed.sourceLabel)
        assertEquals("2026-12-25", formatPublishedDate(parsed.publishedAt))

        // Reject prerelease tag in primary manifest
        val preJson = raw.replace("1.0.47", "1.0.47-beta.1")
        assertNull(parsePrimaryManifestJson(preJson))

        // Reject non-HTTPS apkUrl in production mode
        val httpJson = raw.replace("https://github.com", "http://github.com")
        assertNull(parsePrimaryManifestJson(httpJson, allowLoopbackHttp = false))
    }

    @Test
    fun parseGitHubReleaseApiSkipsDraftPrereleaseAndSelectsArm64Apk() {
        val apiJson =
            """
            {
              "tag_name": "v1.0.47",
              "draft": false,
              "prerelease": false,
              "published_at": "2026-12-25T12:30:00Z",
              "html_url": "https://github.com/njzydark/PureVideo/releases/tag/v1.0.47",
              "body": "PureVideo `v1.0.47`（适用于 PICO Space Pro）\n\n### 更新亮点\n- 支持 **安全更新**\n\n### 安装方式\n下载 APK 安装",
              "assets": [
                {
                  "name": "SHA256SUMS.txt",
                  "size": 100,
                  "browser_download_url": "https://github.com/njzydark/PureVideo/releases/download/v1.0.47/SHA256SUMS.txt"
                },
                {
                  "name": "PureVideo-v1.0.47-arm64-v8a.apk",
                  "size": 54936827,
                  "digest": "sha256:$sampleSha",
                  "browser_download_url": "https://github.com/njzydark/PureVideo/releases/download/v1.0.47/PureVideo-v1.0.47-arm64-v8a.apk"
                }
              ]
            }
            """.trimIndent()
        val parsed = parseGitHubReleaseApiJson(apiJson)
        assertNotNull(parsed)
        assertEquals("1.0.47", parsed!!.versionName)
        assertEquals(sampleSha, parsed.sha256)
        assertEquals("PureVideo-v1.0.47-arm64-v8a.apk", parsed.apkName)
        assertTrue(parsed.sha256SumsUrl.endsWith("SHA256SUMS.txt"))
        assertEquals("GitHub Release", parsed.sourceLabel)
        assertFalse(parsed.notesMarkdown.contains("安装方式"))
        assertFalse(parsed.notesMarkdown.contains("适用于 PICO"))

        assertNull(parseGitHubReleaseApiJson(apiJson.replace("\"draft\": false", "\"draft\": true")))
        assertNull(parseGitHubReleaseApiJson(apiJson.replace("\"prerelease\": false", "\"prerelease\": true")))
    }

    @Test
    fun parseSha256SumsTextMatchesExactAndBasenameEntries() {
        val text =
            """
            # comment line
            $sampleSha  PureVideo-v1.0.47-arm64-v8a.apk
            $otherCertSha *dist-release/other.apk
            """.trimIndent()
        assertEquals(sampleSha, parseSha256SumsText(text, "PureVideo-v1.0.47-arm64-v8a.apk"))
        assertEquals(otherCertSha, parseSha256SumsText(text, "other.apk"))
        assertEquals("", parseSha256SumsText(text, "missing.apk"))
    }

    @Test
    fun releaseInfoJsonRoundTripUsesOrgJsonWithoutGson() {
        val original =
            UpdateReleaseInfo(
                schemaVersion = 1,
                tag = "v1.0.47",
                versionName = "1.0.47",
                versionCode = 147L,
                minSdk = 35,
                publishedAt = "2026-12-25T10:00:00Z",
                releaseUrl = "https://github.com/njzydark/PureVideo/releases/tag/v1.0.47",
                apkName = "PureVideo-v1.0.47-arm64-v8a.apk",
                apkSize = 55_000_000L,
                sha256 = sampleSha,
                apkUrl = "https://github.com/njzydark/PureVideo/releases/download/v1.0.47/PureVideo-v1.0.47-arm64-v8a.apk",
                sha256SumsUrl = "https://github.com/njzydark/PureVideo/releases/download/v1.0.47/SHA256SUMS.txt",
                notesMarkdown = "### 更新亮点\n- 支持 `SHA-256` 校验",
                sourceLabel = "官网镜像",
            )
        val encoded = serializeUpdateReleaseInfo(original)
        val decoded = deserializeUpdateReleaseInfo(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun extractReleaseNotesPrefersHtmlMarkers() {
        val body =
            """
            PureVideo `v1.0.47`（适用于 PICO Space Pro）

            <!-- release-notes:start -->
            ### 更新亮点
            - **应用内更新**：一键安全下载安装
            <!-- release-notes:end -->

            ### 安装方式
            adb install -r PureVideo-v1.0.47-arm64-v8a.apk
            """.trimIndent()
        val extracted = extractReleaseNotesMarkdown(body)
        assertEquals("### 更新亮点\n- **应用内更新**：一键安全下载安装", extracted)
    }

    @Test
    fun extractReleaseNotesStripsBannerAndInstallFooterWhenMarkersAbsent() {
        val body =
            """
            PureVideo `v1.0.47`（适用于 PICO Space Pro · PICO OS 6.3+）

            ### 更新亮点
            - 优化 4K 杜比视界渲染
            - 修复外挂字幕加载

            ### 安装方式
            下载 APK 传至头显安装
            """.trimIndent()
        val extracted = extractReleaseNotesMarkdown(body)
        assertEquals("### 更新亮点\n- 优化 4K 杜比视界渲染\n- 修复外挂字幕加载", extracted)
    }

    @Test
    fun markdownParserHandlesHeadingsBulletsBoldCodeAndLinks() {
        val md =
            """
            ### 更新亮点
            - **安全校验**：通过 `SHA-256` 与 [官方文档](https://example.com) 验证
            普通说明段落
            """.trimIndent()
        val blocks = parseReleaseNotesBlocks(md)
        assertEquals(3, blocks.size)
        assertEquals(MarkdownBlock.Heading("更新亮点"), blocks[0])
        val bullet = blocks[1] as MarkdownBlock.Bullet
        assertEquals(
            listOf(
                MarkdownInline.Bold("安全校验"),
                MarkdownInline.Plain("：通过 "),
                MarkdownInline.Code("SHA-256"),
                MarkdownInline.Plain(" 与 官方文档 验证"),
            ),
            bullet.runs,
        )
        val para = blocks[2] as MarkdownBlock.Paragraph
        assertEquals(listOf(MarkdownInline.Plain("普通说明段落")), para.runs)
    }

    @Test
    fun updateCheckThrottleEnforces24hSuccessAnd2hFailureBackoffWhileManualBypasses() {
        val t0 = 1_700_000_000_000L
        // First check always allowed
        assertEquals(
            CheckThrottleDecision.ALLOW,
            evaluateUpdateCheckThrottle(manual = false, nowMs = t0, lastCheckMs = 0L, lastStatus = ""),
        )
        // Within 24h after OK -> skipped
        assertEquals(
            CheckThrottleDecision.SKIP_RECENT_SUCCESS,
            evaluateUpdateCheckThrottle(
                manual = false,
                nowMs = t0 + UPDATE_SUCCESS_THROTTLE_MS - 1_000L,
                lastCheckMs = t0,
                lastStatus = UPDATE_STATUS_OK,
            ),
        )
        // Past 24h after OK -> allowed
        assertEquals(
            CheckThrottleDecision.ALLOW,
            evaluateUpdateCheckThrottle(
                manual = false,
                nowMs = t0 + UPDATE_SUCCESS_THROTTLE_MS,
                lastCheckMs = t0,
                lastStatus = UPDATE_STATUS_OK,
            ),
        )
        // Within 2h after ERROR -> backoff
        assertEquals(
            CheckThrottleDecision.SKIP_FAILURE_BACKOFF,
            evaluateUpdateCheckThrottle(
                manual = false,
                nowMs = t0 + UPDATE_FAILURE_BACKOFF_MS - 1_000L,
                lastCheckMs = t0,
                lastStatus = UPDATE_STATUS_ERROR,
            ),
        )
        // Past 2h after ERROR -> allowed
        assertEquals(
            CheckThrottleDecision.ALLOW,
            evaluateUpdateCheckThrottle(
                manual = false,
                nowMs = t0 + UPDATE_FAILURE_BACKOFF_MS,
                lastCheckMs = t0,
                lastStatus = UPDATE_STATUS_ERROR,
            ),
        )
        // Manual check always bypasses 24h throttle & 2h backoff
        assertEquals(
            CheckThrottleDecision.ALLOW,
            evaluateUpdateCheckThrottle(
                manual = true,
                nowMs = t0 + 5_000L,
                lastCheckMs = t0,
                lastStatus = UPDATE_STATUS_OK,
            ),
        )
    }

    @Test
    fun updateOrbVisibilityConvergesForSkippedVersionPlayerModeAndActiveDownload() {
        val rel =
            UpdateReleaseInfo(
                tag = "v1.0.47",
                versionName = "1.0.47",
                apkName = "PureVideo-v1.0.47-arm64-v8a.apk",
                apkUrl = "https://example.com/app.apk",
            )
        // Normal available update in Browse -> visible
        assertTrue(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Available(rel, skipped = false),
                isEligible = true,
                isPlayer = false,
                skippedVersion = "",
            )
        )
        // Skipped version -> hidden on TopNavBar
        assertFalse(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Available(rel, skipped = true),
                isEligible = true,
                isPlayer = false,
                skippedVersion = "1.0.47",
            )
        )
        // Newer version supersedes old skipped version -> visible again
        assertTrue(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Available(rel.copy(versionName = "1.0.48"), skipped = false),
                isEligible = true,
                isPlayer = false,
                skippedVersion = "1.0.47",
            )
        )
        // Player mode -> always hidden
        assertFalse(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Downloading(rel, 100, 200, 50),
                isEligible = true,
                isPlayer = true,
                skippedVersion = "",
            )
        )
        // Downloading in Browse even if previously skipped -> visible with progress ring
        assertTrue(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Downloading(rel, 100, 200, 50),
                isEligible = true,
                isPlayer = false,
                skippedVersion = "1.0.47",
            )
        )
        // Ineligible channel -> always hidden
        assertFalse(
            isUpdateStateOrbVisible(
                state = AppUpdateState.Available(rel, skipped = false),
                isEligible = false,
                isPlayer = false,
                skippedVersion = "",
            )
        )
    }

    @Test
    fun discoveryChimeFiresOncePerVersionAndNeverInPlayerOrSkippedOrMutedState() {
        assertTrue(
            shouldPlayUpdateDiscoveryChime(
                isEligible = true,
                isPlayer = false,
                releaseVersion = "1.0.47",
                notifiedVersion = "",
                skippedVersion = "",
                soundEnabled = true,
            )
        )
        // Sound switch disabled -> strictly silent
        assertFalse(
            shouldPlayUpdateDiscoveryChime(
                isEligible = true,
                isPlayer = false,
                releaseVersion = "1.0.47",
                notifiedVersion = "",
                skippedVersion = "",
                soundEnabled = false,
            )
        )
        // Same version already notified -> silent
        assertFalse(
            shouldPlayUpdateDiscoveryChime(
                isEligible = true,
                isPlayer = false,
                releaseVersion = "1.0.47",
                notifiedVersion = "1.0.47",
                skippedVersion = "",
                soundEnabled = true,
            )
        )
        // Player active -> strictly silent
        assertFalse(
            shouldPlayUpdateDiscoveryChime(
                isEligible = true,
                isPlayer = true,
                releaseVersion = "1.0.47",
                notifiedVersion = "",
                skippedVersion = "",
                soundEnabled = true,
            )
        )
        // Skipped version -> strictly silent
        assertFalse(
            shouldPlayUpdateDiscoveryChime(
                isEligible = true,
                isPlayer = false,
                releaseVersion = "1.0.47",
                notifiedVersion = "",
                skippedVersion = "1.0.47",
                soundEnabled = true,
            )
        )
    }

    @Test
    fun autoCheckSwitchGatesSilentBrowseCheckWithoutBlockingManualCheck() {
        assertTrue(
            shouldScheduleSilentUpdateCheck(
                isEligible = true,
                isPlayer = false,
                autoCheckEnabled = true,
            )
        )
        assertFalse(
            shouldScheduleSilentUpdateCheck(
                isEligible = true,
                isPlayer = false,
                autoCheckEnabled = false,
            )
        )
        assertFalse(
            shouldScheduleSilentUpdateCheck(
                isEligible = true,
                isPlayer = true,
                autoCheckEnabled = true,
            )
        )
        assertFalse(
            shouldScheduleSilentUpdateCheck(
                isEligible = false,
                isPlayer = false,
                autoCheckEnabled = true,
            )
        )
        // Manual check still bypasses throttle regardless of silent auto-check preference
        assertEquals(
            CheckThrottleDecision.ALLOW,
            evaluateUpdateCheckThrottle(
                manual = true,
                nowMs = 1_700_000_005_000L,
                lastCheckMs = 1_700_000_000_000L,
                lastStatus = UPDATE_STATUS_OK,
            ),
        )
    }

    @Test
    fun updateStorageSpaceGateEnforces2xPlus256MiBAnd384MiBFloor() {
        // Small 50 MiB APK -> 50*2 + 256 = 356 MiB < 384 MiB floor -> requires 384 MiB
        val smallApk = 50L * 1024L * 1024L
        assertEquals(UPDATE_MIN_FREE_FLOOR_BYTES, computeRequiredUpdateStorageBytes(smallApk))
        assertFalse(checkUpdateStorageSpace(smallApk, 300L * 1024L * 1024L).allowed)
        assertTrue(checkUpdateStorageSpace(smallApk, UPDATE_MIN_FREE_FLOOR_BYTES).allowed)

        // Large 200 MiB APK -> 200*2 + 256 = 656 MiB > 384 MiB floor -> requires 656 MiB
        val largeApk = 200L * 1024L * 1024L
        val expected = 656L * 1024L * 1024L
        assertEquals(expected, computeRequiredUpdateStorageBytes(largeApk))
        assertFalse(checkUpdateStorageSpace(largeApk, 600L * 1024L * 1024L).allowed)
        assertTrue(checkUpdateStorageSpace(largeApk, expected).allowed)
    }

    @Test
    fun archiveMetadataVerificationFailClosedChecksPackageVersionAndDualCertMatch() {
        // Valid official upgrade
        assertTrue(
            verifyArchiveMetadata(
                expectedPackageName = "dev.njzy.purevideo",
                currentVersionCode = 146L,
                archivePackageName = "dev.njzy.purevideo",
                archiveVersionCode = 147L,
                archiveCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
                currentCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ).ok
        )
        // Wrong packageName -> fail
        assertFalse(
            verifyArchiveMetadata(
                expectedPackageName = "dev.njzy.purevideo",
                currentVersionCode = 146L,
                archivePackageName = "com.evil.clone",
                archiveVersionCode = 147L,
                archiveCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
                currentCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ).ok
        )
        // Downgrade / same versionCode -> fail
        assertFalse(
            verifyArchiveMetadata(
                expectedPackageName = "dev.njzy.purevideo",
                currentVersionCode = 146L,
                archivePackageName = "dev.njzy.purevideo",
                archiveVersionCode = 146L,
                archiveCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
                currentCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ).ok
        )
        // Tampered archive cert -> fail
        assertFalse(
            verifyArchiveMetadata(
                expectedPackageName = "dev.njzy.purevideo",
                currentVersionCode = 146L,
                archivePackageName = "dev.njzy.purevideo",
                archiveVersionCode = 147L,
                archiveCertSha256s = setOf(otherCertSha),
                currentCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
            ).ok
        )
        // Non-official installed app trying to install -> fail
        assertFalse(
            verifyArchiveMetadata(
                expectedPackageName = "dev.njzy.purevideo",
                currentVersionCode = 146L,
                archivePackageName = "dev.njzy.purevideo",
                archiveVersionCode = 147L,
                archiveCertSha256s = setOf(OFFICIAL_RELEASE_CERT_SHA256),
                currentCertSha256s = setOf(otherCertSha),
            ).ok
        )
    }

    @Test
    fun topNavOffsetCompensationTooltipAndDiscoveryChimePcm() {
        assertEquals(0f, resolveTopNavOffsetX(false).value, 0.001f)
        assertEquals(62f, resolveTopNavOffsetX(true).value, 0.001f)

        val rel =
            UpdateReleaseInfo(
                tag = "v1.0.47",
                versionName = "1.0.47",
                apkName = "PureVideo-v1.0.47-arm64-v8a.apk",
                apkUrl = "https://example.com/app.apk",
            )
        assertEquals("发现新版本 v1.0.47", resolveUpdateOrbTooltipText(AppUpdateState.Available(rel, false)))
        assertEquals("正在下载 64%", resolveUpdateOrbTooltipText(AppUpdateState.Downloading(rel, 64, 100, 1024)))
        assertEquals("更新已就绪，点击安装", resolveUpdateOrbTooltipText(AppUpdateState.ReadyToInstall(rel, "/tmp/a.apk")))
        assertEquals("发现新版本 v1.0.47（已跳过）", resolveUpdateSettingsSubtitle(AppUpdateState.Available(rel, true), "1.0.46"))

        val pcm = generateSpatialSoundPcm(SpatialSoundKind.UPDATE_DISCOVERY)
        // 48 kHz * 0.18s = 8640 samples, non-silent and restrained peak
        assertEquals(8640, pcm.size)
        val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("Expected audible chime peak > 500, got $peak", peak > 500)
        assertTrue("Expected restrained chime peak < 18000, got $peak", peak < 18000)
    }

    @Test
    fun combinedReleaseNotesMergesMultipleMissedVersionsNewestFirstAndFiltersBounds() {
        val rel =
            UpdateReleaseInfo(
                tag = "v1.0.49",
                versionName = "1.0.49",
                publishedAt = "2026-12-25T10:00:00Z",
                apkName = "PureVideo-v1.0.49-arm64-v8a.apk",
                apkUrl = "https://example.com/v1.0.49.apk",
                notesMarkdown = "### 更新亮点\n- v1.0.49 亮点",
                recentReleases =
                    listOf(
                        // Intentionally unsorted + duplicate + out-of-range (> target, == current, < current)
                        UpdateReleaseNoteEntry("1.0.50", "2026-12-28T00:00:00Z", "- 未来版本不应入选"),
                        UpdateReleaseNoteEntry("1.0.47", "2026-12-18T00:00:00Z", "- v1.0.47 亮点"),
                        UpdateReleaseNoteEntry("1.0.49", "2026-12-25T10:00:00Z", "- v1.0.49 亮点"),
                        UpdateReleaseNoteEntry("1.0.48", "2026-12-22T00:00:00Z", "- v1.0.48 亮点"),
                        UpdateReleaseNoteEntry("1.0.48", "2026-12-22T00:00:00Z", "- 重复项去重"),
                        UpdateReleaseNoteEntry("1.0.46", "2026-12-15T00:00:00Z", "- 当前版本不应入选"),
                        UpdateReleaseNoteEntry("1.0.45", "2026-12-10T00:00:00Z", "- 更老版本不应入选"),
                    ),
            )

        // Catch-up from 1.0.46-debug -> 1.0.49: should include [1.0.49, 1.0.48, 1.0.47] newest-first
        val multi = resolveCombinedReleaseNotes(rel, "1.0.46-debug")
        assertEquals(listOf("1.0.49", "1.0.48", "1.0.47"), multi.map { it.versionName })

        // Single-step upgrade 1.0.48 -> 1.0.49: should only include [1.0.49]
        val single = resolveCombinedReleaseNotes(rel, "1.0.48")
        assertEquals(listOf("1.0.49"), single.map { it.versionName })

        // Fallback when recentReleases is empty -> uses top-level notesMarkdown
        val fallback = resolveCombinedReleaseNotes(rel.copy(recentReleases = emptyList()), "1.0.46")
        assertEquals(1, fallback.size)
        assertEquals("1.0.49", fallback[0].versionName)
        assertTrue(fallback[0].notesMarkdown.contains("v1.0.49 亮点"))
    }

    @Test
    fun recentReleasesRoundTripAndGitHubReleasesListApiParsing() {
        val original =
            UpdateReleaseInfo(
                schemaVersion = 1,
                tag = "v1.0.49",
                versionName = "1.0.49",
                versionCode = 149L,
                minSdk = 35,
                publishedAt = "2026-12-25T10:00:00Z",
                releaseUrl = "https://github.com/njzydark/PureVideo/releases/tag/v1.0.49",
                apkName = "PureVideo-v1.0.49-arm64-v8a.apk",
                apkSize = 55_000_000L,
                sha256 = sampleSha,
                apkUrl = "https://github.com/njzydark/PureVideo/releases/download/v1.0.49/PureVideo-v1.0.49-arm64-v8a.apk",
                notesMarkdown = "### 更新亮点\n- 主版本说明",
                sourceLabel = "官网镜像",
                recentReleases =
                    listOf(
                        UpdateReleaseNoteEntry("1.0.49", "2026-12-25T10:00:00Z", "- 最新特性"),
                        UpdateReleaseNoteEntry("1.0.48", "2026-12-22T10:00:00Z", "- 中间修复"),
                    ),
            )
        val roundTripped = deserializeUpdateReleaseInfo(serializeUpdateReleaseInfo(original))
        assertEquals(original, roundTripped)

        // GitHub releases?per_page=10 list API skips draft & prerelease, picks newest stable APK, fills recentReleases
        val listJson =
            """
            [
              {
                "tag_name": "v1.0.50-rc1",
                "draft": false,
                "prerelease": true,
                "published_at": "2026-12-26T00:00:00Z",
                "body": "- preview",
                "assets": []
              },
              {
                "tag_name": "v1.0.49",
                "draft": true,
                "prerelease": false,
                "published_at": "2026-12-25T12:00:00Z",
                "body": "- draft",
                "assets": []
              },
              {
                "tag_name": "v1.0.48",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-25T10:00:00Z",
                "html_url": "https://github.com/njzydark/PureVideo/releases/tag/v1.0.48",
                "body": "PureVideo `v1.0.48`（适用 PICO）\n\n### 更新亮点\n- **48 亮点**\n\n### 安装方式\nadb install",
                "assets": [
                  {
                    "name": "PureVideo-v1.0.48-arm64-v8a.apk",
                    "size": 55000000,
                    "digest": "sha256:$sampleSha",
                    "browser_download_url": "https://github.com/njzydark/PureVideo/releases/download/v1.0.48/PureVideo-v1.0.48-arm64-v8a.apk"
                  }
                ]
              },
              {
                "tag_name": "v1.0.47",
                "draft": false,
                "prerelease": false,
                "published_at": "2026-12-20T10:00:00Z",
                "html_url": "https://github.com/njzydark/PureVideo/releases/tag/v1.0.47",
                "body": "### 更新亮点\n- **47 亮点**",
                "assets": []
              }
            ]
            """.trimIndent()
        val parsed = parseGitHubReleasesListApiJson(listJson)
        assertNotNull(parsed)
        assertEquals("1.0.48", parsed!!.versionName)
        assertEquals(sampleSha, parsed.sha256)
        assertEquals("GitHub Release", parsed.sourceLabel)
        assertEquals(listOf("1.0.48", "1.0.47"), parsed.recentReleases.map { it.versionName })
        assertFalse(parsed.recentReleases[0].notesMarkdown.contains("安装方式"))
        assertTrue(parsed.recentReleases[1].notesMarkdown.contains("47 亮点"))
    }

    @Test
    fun modalNavigationStackHandlesRootPushDedupeMultiLevelPopAndReset() {
        // Root modal opens at depth 1 (no back button)
        val root = openRootModalStack("设置")
        assertEquals(listOf("设置"), root)
        assertFalse(root.size > 1)

        // Blank root clears stack
        assertEquals(emptyList<String>(), openRootModalStack("  "))

        // Pushing from empty stack behaves like root open
        assertEquals(listOf("检查更新"), pushModalStack(emptyList(), "检查更新"))

        // Multi-level push: 设置 -> 添加来源 -> SMB
        val lvl2 = pushModalStack(root, "添加来源")
        assertEquals(listOf("设置", "添加来源"), lvl2)
        assertTrue(lvl2.size > 1)

        val lvl3 = pushModalStack(lvl2, "SMB")
        assertEquals(listOf("设置", "添加来源", "SMB"), lvl3)

        // Duplicate top push is ignored (idempotent)
        assertEquals(lvl3, pushModalStack(lvl3, "SMB"))
        assertEquals(lvl3, pushModalStack(lvl3, " "))

        // Step-by-step pop (Esc / Back button): SMB -> 添加来源 -> 设置 -> closed
        val backToAdd = popModalStack(lvl3)
        assertEquals(listOf("设置", "添加来源"), backToAdd)
        val backToRoot = popModalStack(backToAdd)
        assertEquals(listOf("设置"), backToRoot)
        assertFalse(backToRoot.size > 1)
        val closed = popModalStack(backToRoot)
        assertEquals(emptyList<String>(), closed)

        // Opening a new root modal resets any previous deep stack
        val freshRoot = openRootModalStack("检查更新")
        assertEquals(listOf("检查更新"), freshRoot)
        assertFalse(freshRoot.size > 1)
    }

    private fun sampleUpdateRelease(): UpdateReleaseInfo =
        UpdateReleaseInfo(
            schemaVersion = 1,
            tag = "v1.0.50",
            versionName = "1.0.50",
            versionCode = 150L,
            minSdk = 35,
            publishedAt = "2026-12-28T10:00:00Z",
            apkName = "PureVideo-v1.0.50-arm64-v8a.apk",
            apkSize = 55_000_000L,
            sha256 = sampleSha,
            apkUrl = "https://example.com/PureVideo-v1.0.50-arm64-v8a.apk",
        )

    private fun awaitCondition(timeoutMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(10L)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", condition())
    }

    @Test
    fun installPermissionFocusResumeAndAppOpsAutoInstallExactlyOnceUnderConcurrency() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
        val granted = AtomicBoolean(false)
        val settingsOpens = AtomicInteger(0)
        val verifyCalls = AtomicInteger(0)
        val installCalls = AtomicInteger(0)
        val appOpsStarts = AtomicInteger(0)
        val appOpsStops = AtomicInteger(0)
        val appOpsCallback = AtomicReference<(() -> Unit)?>(null)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { false },
                canRequestPackageInstalls = { granted.get() },
                fileExists = { true },
                verifyApk = { _, _ ->
                    verifyCalls.incrementAndGet()
                    Thread.sleep(35L)
                    null
                },
                onDeleteCorruptApk = {},
                openUnknownSourcesSettings = {
                    settingsOpens.incrementAndGet()
                    Result.success(Unit)
                },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = {},
                startAppOpsWatcher = { onChanged ->
                    appOpsStarts.incrementAndGet()
                    appOpsCallback.set(onChanged)
                    object : InstallPermissionWatcherHandle {
                        override fun stop() {
                            appOpsStops.incrementAndGet()
                        }
                    }
                },
                pollIntervalMs = 5_000L,
                pollMaxDurationMs = 60_000L,
            )

        try {
            coordinator.enterNeedInstallPermission(rel, apkPath)
            assertTrue(state.value is AppUpdateState.NeedInstallPermission)
            assertTrue(coordinator.isWatcherActive)
            assertEquals(1, appOpsStarts.get())

            // User taps "前往授权" -> opens settings & arms pendingInstallAfterPermission
            coordinator.openInstallPermissionSettings(isPlayer = false)
            assertEquals(1, settingsOpens.get())
            assertTrue(coordinator.isPendingInstallAfterPermission)

            // User enables permission in PICO side-by-side settings window;
            // simulate simultaneous burst from AppOps + WindowFocus + ActivityResume + sheet focus
            granted.set(true)
            val pool = Executors.newFixedThreadPool(4)
            val startGate = CountDownLatch(1)
            val doneGate = CountDownLatch(4)
            try {
                pool.execute {
                    startGate.await()
                    appOpsCallback.get()?.invoke()
                    doneGate.countDown()
                }
                pool.execute {
                    startGate.await()
                    coordinator.onWindowFocused(isPlayer = false)
                    doneGate.countDown()
                }
                pool.execute {
                    startGate.await()
                    coordinator.onActivityResumed(isPlayer = false)
                    doneGate.countDown()
                }
                pool.execute {
                    startGate.await()
                    coordinator.onWindowFocused(isPlayer = false)
                    doneGate.countDown()
                }
                startGate.countDown()
                assertTrue(doneGate.await(3, TimeUnit.SECONDS))
            } finally {
                pool.shutdownNow()
            }

            awaitCondition { installCalls.get() == 1 && !coordinator.isInstallInFlight }
            assertEquals(1, verifyCalls.get())
            assertEquals(1, installCalls.get())
            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
            assertFalse(coordinator.isPendingInstallAfterPermission)
            assertFalse(coordinator.isWatcherActive)
            assertEquals(1, appOpsStops.get())

            // Subsequent focus / resume after returning from PackageInstaller must NOT re-launch
            coordinator.onWindowFocused(isPlayer = false)
            coordinator.onActivityResumed(isPlayer = false)
            Thread.sleep(60L)
            assertEquals(1, verifyCalls.get())
            assertEquals(1, installCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPermissionManualGrantWithoutPendingOnlyTransitionsSilentlyToReady() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
        val granted = AtomicBoolean(false)
        val verifyCalls = AtomicInteger(0)
        val installCalls = AtomicInteger(0)
        val appOpsStops = AtomicInteger(0)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { false },
                canRequestPackageInstalls = { granted.get() },
                fileExists = { true },
                verifyApk = { _, _ ->
                    verifyCalls.incrementAndGet()
                    null
                },
                onDeleteCorruptApk = {},
                openUnknownSourcesSettings = { Result.success(Unit) },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = {},
                startAppOpsWatcher = {
                    object : InstallPermissionWatcherHandle {
                        override fun stop() {
                            appOpsStops.incrementAndGet()
                        }
                    }
                },
                pollIntervalMs = 5_000L,
                pollMaxDurationMs = 60_000L,
            )

        try {
            // Download completed into NeedInstallPermission; user has NOT tapped "前往授权"
            coordinator.enterNeedInstallPermission(rel, apkPath)
            assertFalse(coordinator.isPendingInstallAfterPermission)

            // User manually enables permission in system settings and focuses PureVideo
            granted.set(true)
            coordinator.onWindowFocused(isPlayer = false)

            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
            assertEquals(0, verifyCalls.get())
            assertEquals(0, installCalls.get())
            assertFalse(coordinator.isWatcherActive)
            assertEquals(1, appOpsStops.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPermissionSettingsButtonPreCheckInstallsDirectlyWhenAlreadyGranted() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.NeedInstallPermission(rel, apkPath))
        val settingsOpens = AtomicInteger(0)
        val verifyCalls = AtomicInteger(0)
        val installCalls = AtomicInteger(0)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { false },
                canRequestPackageInstalls = { true },
                fileExists = { true },
                verifyApk = { _, _ ->
                    verifyCalls.incrementAndGet()
                    null
                },
                onDeleteCorruptApk = {},
                openUnknownSourcesSettings = {
                    settingsOpens.incrementAndGet()
                    Result.success(Unit)
                },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = {},
                startAppOpsWatcher = { null },
                pollIntervalMs = 5_000L,
                pollMaxDurationMs = 60_000L,
            )

        try {
            // Already granted -> tapping "前往授权" must bypass system settings & install directly
            coordinator.openInstallPermissionSettings(isPlayer = false)
            awaitCondition { installCalls.get() == 1 && !coordinator.isInstallInFlight }

            assertEquals(0, settingsOpens.get())
            assertEquals(1, verifyCalls.get())
            assertEquals(1, installCalls.get())
            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)

            // When isPlayer == true and already granted -> silently move to ReadyToInstall without settings or installer
            state.value = AppUpdateState.NeedInstallPermission(rel, apkPath)
            coordinator.openInstallPermissionSettings(isPlayer = true)
            assertEquals(0, settingsOpens.get())
            assertEquals(1, installCalls.get())
            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPermissionGrantedDuringPlaybackOnlySyncsReadyWithoutInterruptingPlayer() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
        val granted = AtomicBoolean(false)
        val playing = AtomicBoolean(false)
        val installCalls = AtomicInteger(0)
        val appOpsCallback = AtomicReference<(() -> Unit)?>(null)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { playing.get() },
                canRequestPackageInstalls = { granted.get() },
                fileExists = { true },
                verifyApk = { _, _ -> null },
                onDeleteCorruptApk = {},
                openUnknownSourcesSettings = { Result.success(Unit) },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = {},
                startAppOpsWatcher = { onChanged ->
                    appOpsCallback.set(onChanged)
                    object : InstallPermissionWatcherHandle {
                        override fun stop() {}
                    }
                },
                pollIntervalMs = 5_000L,
                pollMaxDurationMs = 60_000L,
            )

        try {
            coordinator.enterNeedInstallPermission(rel, apkPath)
            coordinator.openInstallPermissionSettings(isPlayer = false)
            assertTrue(coordinator.isPendingInstallAfterPermission)

            // User starts playing a movie before permission flips to true
            playing.set(true)
            granted.set(true)
            appOpsCallback.get()?.invoke()

            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
            assertEquals(0, installCalls.get())
            assertFalse(coordinator.isPendingInstallAfterPermission)
            assertFalse(coordinator.isWatcherActive)

            // Exiting playback later must NOT ambush the user with an automatic installer dialog
            playing.set(false)
            coordinator.onWindowFocused(isPlayer = false)
            coordinator.onActivityResumed(isPlayer = false)
            assertEquals(0, installCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPermissionPollingFallbackDetectsGrantAndStopsOnBackgroundOrTimeout() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.Idle)
        val granted = AtomicBoolean(false)
        val installCalls = AtomicInteger(0)
        val fakeNow = AtomicLong(1_000L)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { false },
                canRequestPackageInstalls = { granted.get() },
                fileExists = { true },
                verifyApk = { _, _ -> null },
                onDeleteCorruptApk = {},
                openUnknownSourcesSettings = { Result.success(Unit) },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = {},
                startAppOpsWatcher = { null }, // Simulate ROM where AppOps watch is unavailable
                pollIntervalMs = 25L,
                pollMaxDurationMs = 150L,
                nowMs = { fakeNow.get() },
            )

        try {
            coordinator.enterNeedInstallPermission(rel, apkPath)
            assertTrue(coordinator.isPollActive)

            // 1. Backgrounding immediately stops polling
            coordinator.onActivityStopped()
            assertFalse(coordinator.isWatcherActive)
            assertFalse(coordinator.isPollActive)

            // 2. Returning to foreground while still denied re-arms polling
            coordinator.onActivityStarted(isPlayer = false)
            assertTrue(coordinator.isPollActive)

            // 3. Exceeding max duration automatically terminates polling (zero permanent drain)
            fakeNow.addAndGet(200L)
            awaitCondition { !coordinator.isPollActive }
            assertFalse(coordinator.isPollActive)

            // 4. Tapping "前往授权" resets poll budget and auto-installs once permission becomes true
            coordinator.openInstallPermissionSettings(isPlayer = false)
            assertTrue(coordinator.isPollActive)
            granted.set(true)

            awaitCondition { installCalls.get() == 1 && !coordinator.isInstallInFlight }
            assertEquals(1, installCalls.get())
            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
            assertFalse(coordinator.isPollActive)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun installPermissionModalSyncAndAutoResumeFailClosedVerification() {
        val rel = sampleUpdateRelease()
        val apkPath = "/tmp/PureVideo-v1.0.50.apk"
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val state = MutableStateFlow<AppUpdateState>(AppUpdateState.NeedInstallPermission(rel, apkPath))
        val granted = AtomicBoolean(true)
        val filePresent = AtomicBoolean(true)
        val verifyErr = AtomicReference<String?>(null)
        val deletedPath = AtomicReference<String?>(null)
        val notices = mutableListOf<String>()
        val installCalls = AtomicInteger(0)

        val coordinator =
            InstallPermissionCoordinator(
                scope = scope,
                stateFlow = state,
                isEligible = { true },
                isPlayerActive = { false },
                canRequestPackageInstalls = { granted.get() },
                fileExists = { filePresent.get() },
                verifyApk = { _, _ -> verifyErr.get() },
                onDeleteCorruptApk = { deletedPath.set(it) },
                openUnknownSourcesSettings = { Result.success(Unit) },
                launchInstaller = { _, _ -> installCalls.incrementAndGet() },
                onNotice = { notices.add(it) },
                startAppOpsWatcher = { null },
                pollIntervalMs = 5_000L,
                pollMaxDurationMs = 60_000L,
            )

        try {
            // 1. Opening modal while NeedInstallPermission with permission already granted syncs to ReadyToInstall
            coordinator.syncInstallPermissionState(isPlayer = false)
            assertEquals(AppUpdateState.ReadyToInstall(rel, apkPath), state.value)
            assertEquals(0, installCalls.get())

            // 2. Auto-resume fails closed when cached APK was evicted
            granted.set(false)
            coordinator.enterNeedInstallPermission(rel, apkPath)
            coordinator.openInstallPermissionSettings(isPlayer = false)
            filePresent.set(false)
            granted.set(true)
            coordinator.onWindowFocused(isPlayer = false)
            assertEquals(AppUpdateState.Available(rel, skipped = false), state.value)
            assertEquals(0, installCalls.get())
            assertTrue(notices.any { it.contains("重新下载") })

            // 3. Auto-resume fails closed & deletes corrupt APK when SHA-256 / cert verification fails
            filePresent.set(true)
            granted.set(false)
            verifyErr.set("安装包 SHA-256 校验不匹配")
            coordinator.enterNeedInstallPermission(rel, apkPath)
            coordinator.openInstallPermissionSettings(isPlayer = false)
            granted.set(true)
            coordinator.onWindowFocused(isPlayer = false)

            awaitCondition { state.value is AppUpdateState.Error }
            assertEquals(apkPath, deletedPath.get())
            assertEquals(0, installCalls.get())
        } finally {
            scope.cancel()
        }
    }
}

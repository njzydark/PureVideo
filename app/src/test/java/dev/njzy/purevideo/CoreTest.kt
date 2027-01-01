package dev.njzy.purevideo

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import dev.njzy.puremvc.MvcChapterInfo
import dev.njzy.puremvc.MvcStreamLayout
import dev.njzy.puremvc.MvcTitleInfo
import dev.njzy.puremvc.MvcTrackInfo
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.offline.*
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.core.source.bili.BILI_DISCOVER_COMMON_ITEMS
import dev.njzy.purevideo.core.source.bili.BILI_DISCOVER_INDEX_ITEMS
import dev.njzy.purevideo.core.source.bili.BILI_DISCOVER_ZONE_ITEMS
import dev.njzy.purevideo.core.source.bili.BILI_HOME
import dev.njzy.purevideo.core.source.bili.BILI_LIVE_HOME
import dev.njzy.purevideo.core.source.bili.BILI_LIVE_ORIGIN
import dev.njzy.purevideo.core.source.bili.BILI_POPULAR_NAV_ITEMS
import dev.njzy.purevideo.core.source.bili.BILI_SEARCH_FILTERS
import dev.njzy.purevideo.core.source.bili.BiliActionResult
import dev.njzy.purevideo.core.source.bili.BiliClient
import dev.njzy.purevideo.core.source.bili.BiliCredentials
import dev.njzy.purevideo.core.source.bili.mergePgcUserStatus
import dev.njzy.purevideo.core.source.bili.BiliWbiKeyCache
import dev.njzy.purevideo.core.source.bili.applyOptimisticInteraction
import dev.njzy.purevideo.core.source.bili.applyOptimisticReplyLike
import dev.njzy.purevideo.core.source.bili.buildBiliCoinForm
import dev.njzy.purevideo.core.source.bili.buildBiliFavoriteDealForm
import dev.njzy.purevideo.core.source.bili.buildBiliLikeForm
import dev.njzy.purevideo.core.source.bili.buildBiliPgcFollowForm
import dev.njzy.purevideo.core.source.bili.buildBiliRelationForm
import dev.njzy.purevideo.core.source.bili.buildBiliReplyLikeForm
import dev.njzy.purevideo.core.source.bili.buildBiliTripleForm
import dev.njzy.purevideo.core.source.bili.computeFavoriteFolderDiff
import dev.njzy.purevideo.core.source.bili.parseBiliArchiveRelation
import dev.njzy.purevideo.core.source.bili.parseBiliFavFoldersForEntry
import dev.njzy.purevideo.core.source.bili.resolveInteractionOutcome
import dev.njzy.purevideo.core.source.bili.translateBiliActionError
import dev.njzy.purevideo.core.source.bili.validateBiliActionCsrf
import dev.njzy.purevideo.core.source.bili.LIVE_OP_AUTH
import dev.njzy.purevideo.core.source.bili.LIVE_OP_HEARTBEAT
import dev.njzy.purevideo.core.source.bili.LIVE_OP_MESSAGE
import dev.njzy.purevideo.core.source.bili.LIVE_PROTO_INT
import dev.njzy.purevideo.core.source.bili.LIVE_PROTO_JSON
import dev.njzy.purevideo.core.source.bili.LIVE_PROTO_ZLIB
import dev.njzy.purevideo.core.source.bili.LIVE_WS_HEADER_LEN
import dev.njzy.purevideo.core.source.bili.buildPgcDetailPage
import dev.njzy.purevideo.core.source.bili.decodeLiveWsPackets
import dev.njzy.purevideo.core.source.bili.encodeLiveAuthPacket
import dev.njzy.purevideo.core.source.bili.encodeLiveHeartbeatPacket
import dev.njzy.purevideo.core.source.bili.encodeLiveWsPacket
import dev.njzy.purevideo.core.source.bili.extractCookieValueRaw
import dev.njzy.purevideo.core.source.bili.extractLiveDanmakuFromFrame
import dev.njzy.purevideo.core.source.bili.extractRedirectEpId
import dev.njzy.purevideo.core.source.bili.generateBiliLsid
import dev.njzy.purevideo.core.source.bili.generateBiliUuid
import dev.njzy.purevideo.core.source.bili.generateCorrespondPath
import dev.njzy.purevideo.core.source.bili.generateFallbackBuvid3
import dev.njzy.purevideo.core.source.bili.mergeCookies
import dev.njzy.purevideo.core.source.bili.mergeCookiesWithSetCookie
import dev.njzy.purevideo.core.source.bili.parseBiliArchiveTags
import dev.njzy.purevideo.core.source.bili.parseBiliBangumiFollowList
import dev.njzy.purevideo.core.source.bili.parseBiliCollectedFolders
import dev.njzy.purevideo.core.source.bili.parseBiliDirectRef
import dev.njzy.purevideo.core.source.bili.parseBiliDynamicPortal
import dev.njzy.purevideo.core.source.bili.parseBiliFeedCard
import dev.njzy.purevideo.core.source.bili.parseBiliFollowedLiveList
import dev.njzy.purevideo.core.source.bili.parseBiliFollowings
import dev.njzy.purevideo.core.source.bili.parseBiliLiveAreaList
import dev.njzy.purevideo.core.source.bili.parseBiliLiveDanmuInfo
import dev.njzy.purevideo.core.source.bili.parseBiliLivePlayInfo
import dev.njzy.purevideo.core.source.bili.parseBiliLiveRoomList
import dev.njzy.purevideo.core.source.bili.buildBiliPgcIndexResultParams
import dev.njzy.purevideo.core.source.bili.countActivePgcIndexFilters
import dev.njzy.purevideo.core.source.bili.decodePgcIndexFilterId
import dev.njzy.purevideo.core.source.bili.encodePgcIndexFilterId
import dev.njzy.purevideo.core.source.bili.formatPgcIndexOptionLabel
import dev.njzy.purevideo.core.source.bili.parseBiliPgcIndexCondition
import dev.njzy.purevideo.core.source.bili.parseBiliPgcIndexResult
import dev.njzy.purevideo.core.source.bili.partitionPgcIndexFilterGroups
import dev.njzy.purevideo.core.source.bili.resolveDefaultPgcIndexOrder
import dev.njzy.purevideo.core.source.bili.parseBiliPopularList
import dev.njzy.purevideo.core.source.bili.parseBiliProfileHeader
import dev.njzy.purevideo.core.source.bili.parseBiliSearchAllV2
import dev.njzy.purevideo.core.source.bili.parseBiliSearchMediaResults
import dev.njzy.purevideo.core.source.bili.parseBiliSearchUserResults
import dev.njzy.purevideo.core.source.bili.parseBiliSubSeasonResources
import dev.njzy.purevideo.core.source.bili.parseBiliUpSpaceHeader
import dev.njzy.purevideo.core.source.bili.parseBiliUpSpaceVideos
import dev.njzy.purevideo.core.source.bili.parseBiliWeeklyLatestNumber
import dev.njzy.purevideo.core.source.bili.parseCookieMap
import dev.njzy.purevideo.core.source.bili.parseLiveDanmuMessage
import dev.njzy.purevideo.core.source.bili.parsePgcSeasonDetail
import dev.njzy.purevideo.core.source.bili.parseRefreshCsrfFromHtml
import dev.njzy.purevideo.core.source.bili.rankCdnUrls
import dev.njzy.purevideo.core.source.bili.scoreCdnUrl
import dev.njzy.purevideo.core.source.bili.selectNextDecodeFallback
import dev.njzy.purevideo.core.source.bili.signWbi
import dev.njzy.purevideo.core.source.bili.translateBiliError
import dev.njzy.purevideo.player.ChunkHttpStatusException
import dev.njzy.purevideo.player.ChunkOpenResult
import dev.njzy.purevideo.player.ChunkStreamUpstream
import dev.njzy.purevideo.player.ResilientChunkedStreamEngine
import dev.njzy.purevideo.player.isChunkFailoverEligible
import dev.njzy.purevideo.player.AssCapturingExtractorsFactory
import dev.njzy.purevideo.player.AssDialogueConverter
import dev.njzy.purevideo.player.AssSubtitleSession
import dev.njzy.purevideo.player.AudioSyncAction
import dev.njzy.purevideo.player.AuthReaderMvcBlockSource
import dev.njzy.purevideo.player.BlackBarStabilizer
import dev.njzy.purevideo.player.mapHdrLinearScRgbPrimaries
import dev.njzy.purevideo.player.resolveHdrLinearPrimaryBt2020
import dev.njzy.purevideo.player.snapDetectedBlackBars
import dev.njzy.purevideo.player.ColorMappingMode
import dev.njzy.purevideo.player.DecoderCandidate
import dev.njzy.purevideo.player.DetectedBlackBars
import dev.njzy.purevideo.player.DEFAULT_HEADSET_DOFF_DEBOUNCE_MS
import dev.njzy.purevideo.player.DtsHdFramer
import dev.njzy.purevideo.player.HdrBadgeKind
import dev.njzy.purevideo.player.HeadsetDoffReason
import dev.njzy.purevideo.player.HeadsetPresenceStateMachine
import dev.njzy.purevideo.player.isProximitySensorNear
import dev.njzy.purevideo.player.MkvFontScanner
import dev.njzy.purevideo.player.MvcSurfaceSwapController
import dev.njzy.purevideo.player.PgsCueCache
import dev.njzy.purevideo.player.PrewarmedSlotRegistry
import dev.njzy.purevideo.player.PgsDisplaySetAssembler
import dev.njzy.purevideo.player.PlaybackRetryController
import dev.njzy.purevideo.player.PendingSeekTracker
import dev.njzy.purevideo.player.BandwidthMeterSampler
import dev.njzy.purevideo.player.BufferingHudDebounceTracker
import dev.njzy.purevideo.player.BufferingHudKind
import dev.njzy.purevideo.player.formatBandwidthSpeedCompact
import dev.njzy.purevideo.player.formatBufferingHudLabel
import dev.njzy.purevideo.player.RetryDecision
import dev.njzy.purevideo.player.RetryPhase
import dev.njzy.purevideo.ui.BiliSpatialIcons
import dev.njzy.purevideo.ui.FrameRequestGate
import dev.njzy.purevideo.ui.SliderDragArbiter
import dev.njzy.purevideo.ui.SliderDragDecision
import dev.njzy.purevideo.ui.biliPartScrollIndex
import dev.njzy.purevideo.ui.buildStableEntryRowKey
import dev.njzy.purevideo.ui.buildStableEntrySlotKeys
import dev.njzy.purevideo.ui.shouldUseInlineEmptyPageError
import dev.njzy.purevideo.ui.sourcePillTitle
import dev.njzy.purevideo.player.SeiStereoParser
import dev.njzy.purevideo.player.ShaderTransfer
import dev.njzy.purevideo.player.SmbBlockCache
import dev.njzy.purevideo.player.SpatialAudioTier
import dev.njzy.purevideo.player.SubtitleCharset
import dev.njzy.purevideo.player.TransferSpeedMeter
import dev.njzy.purevideo.player.VideoResolutionTracker
import dev.njzy.purevideo.player.VideoSurfaceSize
import dev.njzy.purevideo.player.analyzeVideoColor
import dev.njzy.purevideo.player.classifyAudioSyncAction
import dev.njzy.purevideo.player.formatVideoResolutionBadge
import dev.njzy.purevideo.player.formatVideoSourceInfo
import dev.njzy.purevideo.player.inferSubtitleLanguage
import dev.njzy.purevideo.player.resolveCanonicalVideoDimensions
import dev.njzy.purevideo.player.selectPrimarySidecarIndex
import dev.njzy.purevideo.player.decodeBlurayLpcm
import dev.njzy.purevideo.player.detectFrameBlackBarsFromRgba
import dev.njzy.purevideo.player.extractEdgePaletteFromRgba
import dev.njzy.purevideo.player.formatSpeed
import dev.njzy.purevideo.player.guessSubtitleMimeType
import dev.njzy.purevideo.player.mapMvcTitles
import dev.njzy.purevideo.player.mergeHdrColorInfo
import dev.njzy.purevideo.player.orderDolbyVisionDecoders
import dev.njzy.purevideo.player.parseTitles
import dev.njzy.purevideo.player.planSpatialAudio
import dev.njzy.purevideo.player.refreshPlaybackTarget
import dev.njzy.purevideo.ui.ActiveStageKind
import dev.njzy.purevideo.ui.GlowRenderAction
import dev.njzy.purevideo.ui.PhotonGlowBitmapRenderer
import dev.njzy.purevideo.ui.PhotonGlowRenderGate
import dev.njzy.purevideo.ui.resolvePlayerKeepAliveKey
import dev.njzy.purevideo.ui.shouldUpdatePlayerVideoAspect
import dev.njzy.purevideo.ui.shouldUseTransparentVideoMaterial
import dev.njzy.purevideo.ui.ScrubInteraction
import dev.njzy.purevideo.ui.PICO_BITMAP_TEXTURE_V_FLIPPED
import dev.njzy.purevideo.ui.buildDirectionalCurtainSphereGeometry
import dev.njzy.purevideo.ui.cinemaCurtainEase
import dev.njzy.purevideo.ui.cinemaPerceptualDomeAlpha
import dev.njzy.purevideo.ui.computeCurtainTransitionDurationMs
import dev.njzy.purevideo.ui.computeDirectionalCurtainAlphaAtV
import dev.njzy.purevideo.ui.computeDirectionalCurtainWaveAtV
import dev.njzy.purevideo.ui.generateDirectionalCurtainPixels
import dev.njzy.purevideo.ui.resolveDirectionalSphereOrientation
import dev.njzy.purevideo.ui.rotateVectorByEulerDeg
import dev.njzy.purevideo.ui.formatCinemaEnvDiag
import dev.njzy.purevideo.ui.formatRemainingWatchTime
import dev.njzy.purevideo.ui.partitionNavLibraryNodes
import dev.njzy.purevideo.ui.shouldAutoAdvanceHeroCarousel
import dev.njzy.purevideo.ui.stepHeroCarouselIndex
import dev.njzy.purevideo.ui.SpatialScrubGeometry
import dev.njzy.purevideo.ui.resolveControlBarFadeSpec
import dev.njzy.purevideo.player.computeVideoTrimMarginRect
import dev.njzy.purevideo.player.resolveEyesSurfaceSize
import dev.njzy.purevideo.player.resolveToneMapPipeline
import dev.njzy.purevideo.player.shouldBypassEyesForHdrPassthrough
import dev.njzy.purevideo.player.shouldRequestCodecSdrForVideoFormat
import dev.njzy.purevideo.player.shouldRequestCodecSdrToneMap
import dev.njzy.purevideo.player.shouldUseDolbyVisionFp16
import dev.njzy.purevideo.player.shouldUseDolbyVisionScrgbLinear
import dev.njzy.purevideo.player.shouldUsePureBlackZeroCopyVignette
import dev.njzy.purevideo.ui.blueNoiseTriangularDither
import dev.njzy.purevideo.ui.evaluateRoundedFeatherAlpha
import dev.njzy.purevideo.ui.generateVignetteOverlayPixels
import dev.njzy.purevideo.ui.shouldSealPureBlackVoidDome
import dev.njzy.purevideo.ui.AmbientColorSmoother
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.AmbientFieldSmoother
import dev.njzy.purevideo.ui.EdgePalette
import dev.njzy.purevideo.ui.Rgb
import dev.njzy.purevideo.ui.TargetWindowSize
import dev.njzy.purevideo.ui.extractAmbientFieldFromRgba
import dev.njzy.purevideo.ui.computeDanmakuPlacement
import dev.njzy.purevideo.ui.computeEnvironmentDomeRgba
import dev.njzy.purevideo.ui.computeFittedVideoRect
import dev.njzy.purevideo.ui.computeGlowHaloDp
import dev.njzy.purevideo.ui.computeGlowHaloMeters
import dev.njzy.purevideo.ui.computeGlowMarginDp
import dev.njzy.purevideo.ui.computeHeroAtmosphereRgb
import dev.njzy.purevideo.ui.computeManualVerticalCrop
import dev.njzy.purevideo.ui.computePgsCueRect
import dev.njzy.purevideo.ui.computePhotonGlowEmission
import dev.njzy.purevideo.ui.computePhotonGlowGain
import dev.njzy.purevideo.ui.computePhotonGlowOuterEnvelope
import dev.njzy.purevideo.ui.computePhotonGlowRoundedOutDist
import dev.njzy.purevideo.ui.computeVideoPanelCornerRadiusMeter
import dev.njzy.purevideo.ui.cornerNormForLevel
import dev.njzy.purevideo.ui.featherNormForLevel
import dev.njzy.purevideo.ui.PHOTON_GLOW_DEAD_AIR_SCALE
import dev.njzy.purevideo.ui.PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS
import dev.njzy.purevideo.ui.WINDOW_RESIZE_UNLOCK_SETTLE_MS
import dev.njzy.purevideo.ui.WindowResizeLockMode
import dev.njzy.purevideo.ui.computePlayerAugmentOffsets
import dev.njzy.purevideo.ui.computeScrubPreviewLeftX
import dev.njzy.purevideo.ui.computeTargetPlayerWindowSize
import dev.njzy.purevideo.ui.computeTextSubtitleLayout
import dev.njzy.purevideo.ui.evaluateDraggedPlayerWindow
import dev.njzy.purevideo.ui.evaluatePlayerWindowAspectDrift
import dev.njzy.purevideo.ui.hasWindowResizeConverged
import dev.njzy.purevideo.ui.resolvePlayerCaptionBarTransitionDelayMs
import dev.njzy.purevideo.ui.resolvePlayerCaptionBarVisible
import dev.njzy.purevideo.ui.resolveWindowResizePlan
import dev.njzy.purevideo.ui.effectiveVideoAspect
import dev.njzy.purevideo.ui.enhanceAmbientGlowColor
import dev.njzy.purevideo.ui.foldDanmakuStream
import dev.njzy.purevideo.ui.addSearchHistoryTerm
import dev.njzy.purevideo.ui.computeEffectiveVolumeStep
import dev.njzy.purevideo.ui.computeFileGridColumns
import dev.njzy.purevideo.ui.computePullContentRetreatScale
import dev.njzy.purevideo.ui.computePullIndicatorProgress
import dev.njzy.purevideo.ui.computePullOrbIconRotationDeg
import dev.njzy.purevideo.ui.computePullOrbZOffsetDp
import dev.njzy.purevideo.ui.computePullRubberBandOffsetDp
import dev.njzy.purevideo.ui.normalizeVideoDescription
import dev.njzy.purevideo.ui.detectActiveSkipSegment
import dev.njzy.purevideo.ui.detectFileBadges
import dev.njzy.purevideo.ui.formatDisplayFileName
import dev.njzy.purevideo.ui.formatFileDate
import dev.njzy.purevideo.ui.fractionToSystemVolumeStep
import dev.njzy.purevideo.ui.mapRailXToRangeValue
import dev.njzy.purevideo.ui.normalizeDanmakuText
import dev.njzy.purevideo.ui.parseSearchHistoryPref
import dev.njzy.purevideo.ui.resolveCardCoverOverlays
import dev.njzy.purevideo.ui.resolvePlaybackActivationToast
import dev.njzy.purevideo.ui.resolveScreenSettingsVisibility
import dev.njzy.purevideo.ui.resolveUnmuteVolumeStep
import dev.njzy.purevideo.ui.serializeSearchHistoryPref
import dev.njzy.purevideo.ui.shouldAcceptScreenTap
import dev.njzy.purevideo.ui.shouldTriggerAutoLoadMore
import dev.njzy.purevideo.ui.BrowseEscapeStep
import dev.njzy.purevideo.ui.BrowseShortcutAction
import dev.njzy.purevideo.ui.BrowseShortcutContext
import dev.njzy.purevideo.ui.BROWSE_LINE_SCROLL_PX
import dev.njzy.purevideo.ui.DANMAKU_SEGMENT_DURATION_MS
import dev.njzy.purevideo.ui.DanmakuPlayheadClock
import dev.njzy.purevideo.ui.DanmakuScheduler
import dev.njzy.purevideo.ui.DanmakuStreamWindowSignature
import dev.njzy.purevideo.ui.KeyboardShortcutDispatcher
import dev.njzy.purevideo.ui.PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS
import dev.njzy.purevideo.ui.PLAYER_SHORTCUT_SEEK_STEP_MS
import dev.njzy.purevideo.ui.PlayerEscapeStep
import dev.njzy.purevideo.ui.PlayerShortcutAction
import dev.njzy.purevideo.ui.PlayerShortcutContext
import dev.njzy.purevideo.ui.RepeatThrottleGate
import dev.njzy.purevideo.ui.ShortcutDispatchOutcome
import dev.njzy.purevideo.ui.ShortcutKeyCodes
import dev.njzy.purevideo.ui.ShortcutKeyInput
import dev.njzy.purevideo.ui.buildAllBrowseNavTabs
import dev.njzy.purevideo.ui.computeBrowseScrollDeltaPx
import dev.njzy.purevideo.ui.computeDanmakuStreamWindowSignature
import dev.njzy.purevideo.ui.formatShortcutSpeedLabel
import dev.njzy.purevideo.ui.isTextInputSheet
import dev.njzy.purevideo.ui.mapBrowseShortcut
import dev.njzy.purevideo.ui.mapPlayerShortcut
import dev.njzy.purevideo.ui.mergeDanmakuSegments
import dev.njzy.purevideo.ui.resolveBrowseEscapeStep
import dev.njzy.purevideo.ui.resolveDanmakuSegmentPlan
import dev.njzy.purevideo.ui.resolvePlayerEscapeStep
import dev.njzy.purevideo.ui.stepClampedIndex
import dev.njzy.purevideo.ui.stepNavTabIndex
import dev.njzy.purevideo.ui.stepPlaybackSpeed
import dev.njzy.purevideo.ui.systemVolumeStepToFraction
import java.net.ServerSocket
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import probe.AuthReader

class CoreTest {
    @Test
    fun isolation() {
        val a = listOf("A", "B", "C", "D", "E")
        val key = historyKey(*a.toTypedArray())
        for (i in a.indices) assertNotEquals(
            key,
            historyKey(*a.toMutableList().apply { set(i, "x") }.toTypedArray()),
        )
        val g = Generation()
        val old = g.next()
        val new = g.next()
        assertFalse(g.valid(old))
        assertTrue(g.valid(new))
    }

    @Test
    fun signature() {
        val q = signed(mapOf("a" to "空 !'()*"), "sample", 1)
        assertEquals("a=%E7%A9%BA%20&wts=1", q.substringBefore("&w_rid"))
        assertEquals(32, mix("0123456789".repeat(7)).length)
        assertEquals(
            "8f6f2b5b3d485fe1886cec6a0be8c5d4",
            signed(
                    mapOf("foo" to 114, "bar" to 514, "zab" to 1919810),
                    "ea1db124af3c7062474693fa704f4ff8",
                    1702204169,
                )
                .substringAfter("w_rid="),
        )
    }

    @Test
    fun tracks() {
        val d =
            JSONObject(
                """{"quality":127,"dash":{"video":[{"id":32,"baseUrl":"v"}],"audio":[{"bandwidth":12,"base_url":"a"}]}}"""
            )
        val m = JSONObject("""{"quality":64,"durl":[{"url":"m"}]}""")
        assertEquals(Triple("m", "", 64), selectTracks(d, m))
        assertEquals(Triple("v", "a", 32), selectTracks(d, JSONObject()))
    }

    @Test
    fun comments() {
        val a = danmaku(byteArrayOf(10, 9, 16, 123, 24, 1, 32, 25, 58, 1, 65)).single()
        assertEquals(123L, a.at)
        assertEquals("A", a.text)
    }

    @Test
    fun directory() {
        val data =
            """<d:multistatus xmlns:d="DAV:"><d:response><d:href>/dir/</d:href></d:response><d:response><d:href>/dir/%E7%94%B5%E5%BD%B1%20A.iso</d:href><d:getcontentlength>5000000001</d:getcontentlength></d:response><d:response><d:href>https://other.invalid/item</d:href></d:response></d:multistatus>"""
        val e = parseDav("https://host.invalid/dir/", data.toByteArray()).single()
        assertEquals("电影 A.iso", e.name)
        assertEquals(5000000001L, e.size)
        val f =
            files(listOf(e, Entry("sub", "电影 A.zh.srt"), Entry("dir", "Z", folder = true)), 0)
                .sections
                .single()
                .entries
        assertTrue(f.first().folder)
        assertEquals(listOf("sub"), f.last().subs)
    }

    @Test
    fun title() {
        val a = parseTitles("0|00001|60000|0|0|0,|\n1|00002|7200000|1|1|0,3600000,|86/eng 90/zho")
        assertEquals("00002", a.first().id)
        assertEquals(3600000, a.first().chapters.last().at)
        assertTrue(a.first().stereo)
    }

    @Test
    fun seek() {
        val v = Timeline()
        repeat(3) { v.tap(-10000, 100L * it) }
        assertNull(v.tick(549))
        assertEquals(-30000L, v.tick(550))
        assertNull(v.tick(551))
        v.hold(33)
        v.hold(55)
        assertEquals(55L, v.release())
        assertNull(v.release())
        v.hold(22)
        assertNull(v.release(true))
    }

    @Test
    fun range() {
        val server = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val offset = 1L shl 32
        val count = java.util.concurrent.atomic.AtomicInteger()
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { x ->
                    count.incrementAndGet()
                    val reader = x.getInputStream().bufferedReader()
                    val bad = "bad" in reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) Unit
                    val code = if (bad) "200 OK" else "206 Partial Content"
                    val head =
                        "HTTP/1.1 $code\r\nConnection: close\r\nContent-Length: 512\r\nContent-Range: bytes $offset-${offset+511}/${offset+512}\r\n\r\n"
                    x.getOutputStream().write(head.toByteArray() + ByteArray(512) { it.toByte() })
                }
            }
        }
        try {
            val url = "http://127.0.0.1:${server.localPort}/"
            val reader = AuthReader(url, emptyMap())
            val b = ByteArray(12)
            assertEquals(12, reader.readAt(offset + 11, b))
            assertEquals(11, b[0].toInt())
            reader.readAt(offset + 30, b)
            assertEquals(1, count.get())
            assertTrue(
                runCatching { AuthReader(url + "bad", emptyMap()).readAt(offset, b) }.isFailure
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun redirectStripsAuth() {
        val server = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val dest = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        fun reply(socket: ServerSocket, status: String) =
            java.util.concurrent.CompletableFuture.supplyAsync {
                socket.accept().use { x ->
                    val input = x.getInputStream().bufferedReader()
                    val headers =
                        generateSequence { input.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                    x.getOutputStream()
                        .write(
                            "HTTP/1.1 $status\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                .toByteArray()
                        )
                    headers.count {
                        it.substringBefore(':').lowercase() in
                            listOf("authorization", "cookie", "x-emby-token")
                    }
                }
            }
        try {
            val first = reply(server, "302 Found\r\nLocation: http://127.0.0.1:${dest.localPort}/")
            val second = reply(dest, "200 OK")
            val values =
                listOf("Authorization", "Cookie", "X-Emby-Token").associateWith {
                    java.util.UUID.randomUUID().toString()
                }
            request("http://127.0.0.1:${server.localPort}/", values).close()
            assertEquals(3, first.get())
            assertEquals(0, second.get())
        } finally {
            server.close()
            dest.close()
        }
    }

    @Test
    fun shares() {
        assertEquals("2", share("https://www.bilibili.com/video/BV1YmUKzLEyc/?p=2")?.version)
        assertNull(share("https://www.bilibili.com.invalid/video/BV1YmUKzLEyc"))
    }

    @Test
    fun blurayLpcmDecode() {
        // 16-bit stereo 48kHz: hdr[2]=(3<<4)|1=0x31, hdr[3]=(1<<6)=0x40; 1 frame = 2ch * 2B = 4B
        val stereo16 = byteArrayOf(0x00, 0x04, 0x31, 0x40, 0x12, 0x34, 0x56, 0x78)
        val outStereo = decodeBlurayLpcm(stereo16)!!
        assertEquals(48000, outStereo.sampleRate)
        assertEquals(2, outStereo.channels)
        assertArrayEquals(byteArrayOf(0x34, 0x12, 0x78, 0x56), outStereo.pcm16)

        // 24-bit mono 96kHz (padded to 2 coded channels): hdr[2]=(1<<4)|4=0x14, hdr[3]=(3<<6)=0xC0
        val mono24 = byteArrayOf(0x00, 0x06, 0x14, 0xC0.toByte(), 0x7F, 0x01, 0xAA.toByte(), 0x00, 0x00, 0x00)
        val outMono = decodeBlurayLpcm(mono24)!!
        assertEquals(96000, outMono.sampleRate)
        assertEquals(1, outMono.channels)
        assertArrayEquals(byteArrayOf(0x01, 0x7F), outMono.pcm16)
    }

    @Test
    fun pgsDisplaySetAssembly() {
        val asm = PgsDisplaySetAssembler()
        val emitted = mutableListOf<Pair<Int, Long>>()
        // Segment 1: PCS (0x16), len=2, payload [1,2]
        asm.push(byteArrayOf(0x16, 0x00, 0x02, 0x01, 0x02), 1_500_000L) { b, pts ->
            emitted += b.size to pts
        }
        assertTrue(emitted.isEmpty())
        // Segment 2: END (0x80), len=0
        asm.push(byteArrayOf(0x80.toByte(), 0x00, 0x00), 1_500_000L) { b, pts ->
            emitted += b.size to pts
        }
        assertEquals(listOf(8 to 1_500_000L), emitted)
    }

    @Test
    fun mvcTitleMappingAndBlockSource() {
        val mapped =
            mapMvcTitles(
                listOf(
                    MvcTitleInfo(
                        titleIndex = 0,
                        playlistId = 1,
                        durationMs = 3000L,
                        isMainTitle = true,
                        is3d = true,
                        layout = MvcStreamLayout.SSIF_INTERLEAVED,
                        baseViewIsRightEye = false,
                        chapters = listOf(MvcChapterInfo(0, 0L), MvcChapterInfo(1, 1500L)),
                        audioTracks = listOf(MvcTrackInfo(0x1100, 0x81, "eng")),
                        pgsTracks = listOf(MvcTrackInfo(0x1200, 0x90, "eng")),
                    )
                )
            )
        val t = mapped.single()
        assertTrue(t.stereo && t.ssif)
        assertEquals("SSIF", t.mvcLayout)
        assertEquals("00001", t.id)
        assertEquals(1, t.audioTracks.size)
        assertEquals(1, t.pgsTracks.size)

        // Verify AuthReaderMvcBlockSource 64-bit readAt + size() + close()
        val server = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val payload = ByteArray(1024) { (it and 0xFF).toByte() }
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val r = s.getInputStream().bufferedReader()
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val head =
                        "HTTP/1.1 206 Partial Content\r\nConnection: close\r\nContent-Length: 1024\r\nContent-Range: bytes 0-1023/1024\r\n\r\n"
                    s.getOutputStream().write(head.toByteArray() + payload)
                }
            }
        }
        try {
            AuthReaderMvcBlockSource("http://127.0.0.1:${server.localPort}/movie.iso", emptyMap()).use { src ->
                assertEquals(1024L, src.size())
                val out = ByteArray(16)
                assertEquals(16, src.readAt(100L, out, 16))
                assertEquals(100.toByte(), out[0])
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun authReaderRedirectCachingAndFallback() {
        val origin = ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val cdn = ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val totalBytes = 20 * 1024 * 1024 // 20 MiB (spans > 12 MiB read-ahead so 18 MiB is uncached)
        val originHits = java.util.concurrent.atomic.AtomicInteger(0)
        val cdnHits = java.util.concurrent.atomic.AtomicInteger(0)
        val cdnAuthLeaks = java.util.concurrent.atomic.AtomicInteger(0)
        val expireCdnOnce = java.util.concurrent.atomic.AtomicBoolean(false)

        kotlin.concurrent.thread(isDaemon = true) {
            while (!origin.isClosed) runCatching {
                origin.accept().use { s ->
                    originHits.incrementAndGet()
                    val r = s.getInputStream().bufferedReader()
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val head =
                        "HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:${cdn.localPort}/direct/movie.iso\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().write(head.toByteArray())
                }
            }
        }

        kotlin.concurrent.thread(isDaemon = true) {
            while (!cdn.isClosed) runCatching {
                cdn.accept().use { s ->
                    val hit = cdnHits.incrementAndGet()
                    val r = s.getInputStream().bufferedReader()
                    var first = 0
                    var last = totalBytes - 1
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Authorization:", true)) cdnAuthLeaks.incrementAndGet()
                        if (line.startsWith("Range:", true)) {
                            val spec = line.substringAfter('=').trim()
                            first = spec.substringBefore('-').toInt()
                            val endStr = spec.substringAfter('-')
                            if (endStr.isNotEmpty()) last = minOf(last, endStr.toInt())
                        }
                    }
                    if (expireCdnOnce.compareAndSet(true, false)) {
                        s.getOutputStream()
                            .write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        return@use
                    }
                    val len = last - first + 1
                    val body = ByteArray(len) { idx -> (((first + idx) / 1024) and 0xFF).toByte() }
                    val head =
                        "HTTP/1.1 206 Partial Content\r\nContent-Type: application/octet-stream\r\nETag: \"v1\"\r\nContent-Range: bytes $first-$last/$totalBytes\r\nContent-Length: $len\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().apply {
                        write(head.toByteArray())
                        write(body)
                        flush()
                    }
                }
            }
        }

        try {
            val reader =
                AuthReader(
                    "http://127.0.0.1:${origin.localPort}/redirect/movie.iso",
                    mapOf("Authorization" to "Bearer secret-token"),
                )
            val buf = ByteArray(64 * 1024)
            // First read traverses 302 once and caches direct URL + triggers async read-ahead
            assertEquals(buf.size, reader.readAt(0L, buf, buf.size))
            assertEquals(0.toByte(), buf[0])
            assertTrue("Expected 302 final URL to be cached", reader.isRedirectCached())
            assertEquals("Origin 302 should be hit only once initially", 1, originHits.get())
            assertEquals("Cross-origin auth header MUST be stripped", 0, cdnAuthLeaks.get())

            // Read 2nd window (at 2 MiB): must NOT hit origin 302 again!
            assertEquals(buf.size, reader.readAt(2L * 1024 * 1024, buf, buf.size))
            assertEquals(((2048) and 0xFF).toByte(), buf[0])
            assertEquals("Direct URL cache must bypass origin 302", 1, originHits.get())

            // Wait briefly for read-ahead to populate LRU cache and verify telemetry
            Thread.sleep(150)
            assertTrue("Expected >= 2 MiB cached in 32 MiB LRU", reader.cachedBytes() >= 2L * 1024 * 1024)
            assertEquals(32L * 1024 * 1024, reader.cacheCapacityBytes())

            // Simulate signed direct URL expiration (403) on uncached offset (18 MiB) -> must invalidate & re-resolve via origin!
            reader.cancelPending()
            expireCdnOnce.set(true)
            assertEquals(buf.size, reader.readAt(18L * 1024 * 1024, buf, buf.size))
            assertEquals(((18 * 1024) and 0xFF).toByte(), buf[0])
            assertEquals("Expired direct URL must fall back to origin once", 2, originHits.get())
            assertEquals("Fallback redirect must still strip cross-origin auth", 0, cdnAuthLeaks.get())
            reader.cancelPending()
        } finally {
            origin.close()
            cdn.close()
        }
    }

    @Test
    fun embyViewsQueriesTagsAndIsoDownload() {
        val viewsJson =
            JSONObject(
                """{"Items":[
                    {"Id":"9","Name":"电视","CollectionType":"tvshows"},
                    {"Id":"23437","Name":"合集","CollectionType":"boxsets"},
                    {"Id":"8","Name":"电影","CollectionType":"movies"},
                    {"Id":"25221","Name":"动画","CollectionType":"tvshows"}
                ]}"""
            )
        val views = parseEmbyViews(viewsJson)
        assertEquals(4, views.size)
        assertEquals("8", views[0].id)
        assertEquals("movies", views[0].type)
        assertEquals("boxsets", views.last().type)

        val movieQ = embyItemsQuery("8", "movies", sort = 0, startIndex = 0, limit = 60)
        assertTrue(movieQ.contains("ParentId=8"))
        assertTrue(movieQ.contains("Recursive=true"))
        assertTrue(movieQ.contains("IncludeItemTypes=Movie"))
        assertTrue(movieQ.contains("SortBy=DateCreated,SortName"))

        val tvNameQ = embyItemsQuery("9", "tvshows", sort = 1, startIndex = 60, limit = 60)
        assertTrue(tvNameQ.contains("IncludeItemTypes=Series"))
        assertTrue(tvNameQ.contains("SortBy=SortName&SortOrder=Ascending"))
        assertTrue(tvNameQ.contains("StartIndex=60"))

        val boxQ = embyItemsQuery("23437", "boxsets", sort = 2)
        assertTrue(boxQ.contains("IncludeItemTypes=BoxSet"))

        val aqJson =
            JSONObject(
                """{
                    "Id":"71887",
                    "Name":"海王",
                    "Type":"Movie",
                    "ProductionYear":2018,
                    "CommunityRating":7.6,
                    "ImageTags":{"Primary":"pTag123"},
                    "BackdropImageTags":["bTag456"],
                    "MediaSources":[{
                        "Id":"mediasource_71887",
                        "Name":"Aquaman.2018.1080p.3D.Blu-ray.AVC.TrueHD.7.1.Atmos-Huan@HDSky/ISO",
                        "Container":"iso",
                        "Path":"/media/movies/Aquaman.2018.1080p.3D.Blu-ray.AVC.TrueHD.7.1.Atmos.iso"
                    }]
                }"""
            )
        val aq = parseEmbyEntry("http://emby.local:8096", aqJson)
        assertTrue(aq.iso)
        assertTrue("BD ISO" in aq.tags)
        assertTrue("3D" in aq.tags)
        assertTrue("TrueHD 7.1" in aq.tags)
        assertTrue("Atmos" in aq.tags)
        assertTrue(aq.art.contains("tag=pTag123"))
        assertTrue(aq.banner.contains("/Backdrop/0") && aq.banner.contains("tag=bTag456"))
        assertEquals("71887", embyIsoDownloadId("71887", "mediasource_71887"))

        // Episode with missing own Thumb/Backdrop falls back cleanly to ParentThumbItemId & formats Series · S01E05 Name
        val epJson =
            JSONObject(
                """{
                    "Id":"71838",
                    "Name":"夏州往事",
                    "Type":"Episode",
                    "SeriesName":"梦响年代",
                    "SeriesId":"71831",
                    "ParentIndexNumber":1,
                    "IndexNumber":5,
                    "ImageTags":{},
                    "ParentThumbItemId":"71831",
                    "ParentThumbImageTag":"ptag99"
                }"""
            )
        val epResume = parseEmbyEntry("http://emby.local:8096", epJson, forEpisodeList = false)
        assertEquals("梦响年代 · S01E05 夏州往事", epResume.name)
        assertTrue(epResume.banner.contains("/Items/71831/Images/Thumb") && epResume.banner.contains("tag=ptag99"))
        val epList = parseEmbyEntry("http://emby.local:8096", epJson, forEpisodeList = true)
        assertEquals("夏州往事", epList.name)
        assertEquals("S01E05", epList.subtitle)

        // Series and BoxSet drill into rich detail pages (folder = false)
        val seriesJson =
            JSONObject(
                """{"Id":"44852","Name":"【我推的孩子】","Type":"Series","IsFolder":true,"ChildCount":3,"ProductionYear":2023,"ImageTags":{"Primary":"s1"}}"""
            )
        val seriesEntry = parseEmbyEntry("http://emby.local:8096", seriesJson)
        assertFalse(seriesEntry.folder)
        assertEquals("Series", seriesEntry.itemType)
        assertTrue(seriesEntry.subtitle.contains("3 季"))
    }

    @Test
    fun embyHomeLatestSeriesAndBoxSetMockServer() {
        val server = ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val routes =
            mapOf(
                "/Users/u1/Views" to
                    """{"Items":[{"Id":"8","Name":"电影","CollectionType":"movies"},{"Id":"9","Name":"电视","CollectionType":"tvshows"},{"Id":"23","Name":"合集","CollectionType":"boxsets"}]}""",
                "/Users/u1/Items/Resume" to
                    """{"Items":[{"Id":"m1","Name":"头号玩家","Type":"Movie","ImageTags":{"Primary":"p1"},"BackdropImageTags":["b1"],"UserData":{"PlaybackPositionTicks":600000000},"RunTimeTicks":84000000000}]}""",
                "/Users/u1/Items/Latest?ParentId=8" to
                    """[{"Id":"71887","Name":"海王","Type":"Movie","ImageTags":{"Primary":"paq"},"BackdropImageTags":["baq"],"MediaSources":[{"Id":"mediasource_71887","Container":"iso","Name":"Aquaman.3D/ISO"}]}]""",
                "/Users/u1/Items/Latest?ParentId=9" to
                    """[{"Id":"s1","Name":"信号","Type":"Series","IsFolder":true,"ImageTags":{"Primary":"ps1"},"BackdropImageTags":["bs1"]}]""",
                "/Users/u1/Items/s1" to
                    """{"Id":"s1","Name":"信号","Type":"Series","IsFolder":true,"Overview":"悬疑剧","ImageTags":{"Primary":"ps1"},"BackdropImageTags":["bs1"]}""",
                "/Shows/s1/Seasons" to
                    """{"Items":[{"Id":"sea1","Name":"第 1 季","IndexNumber":1},{"Id":"sea2","Name":"第 2 季","IndexNumber":2}]}""",
                "/Shows/s1/Episodes" to
                    """{"Items":[{"Id":"ep1","Name":"无线电","Type":"Episode","ParentIndexNumber":1,"IndexNumber":1,"ImageTags":{"Primary":"pep1"}}]}""",
                "/Users/u1/Items/box1" to
                    """{"Id":"box1","Name":"蝙蝠侠系列","Type":"BoxSet","IsFolder":true,"ImageTags":{"Primary":"pbox"}}""",
                "/Users/u1/Items?ParentId=box1" to
                    """{"Items":[{"Id":"bm1","Name":"黑暗骑士","Type":"Movie","ImageTags":{"Primary":"pbm1"}}]}""",
                "/Users/u1/Items/71887" to
                    """{"Id":"71887","Name":"海王","Type":"Movie","MediaSources":[{"Id":"mediasource_71887","Container":"iso","Path":"/nas/Aquaman.iso","Size":50603491328}]}""",
            )
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { sock ->
                    val r = sock.getInputStream().bufferedReader()
                    val reqLine = r.readLine() ?: return@use
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val path = reqLine.split(' ').getOrNull(1).orEmpty()
                    val body =
                        routes.entries.firstOrNull { path.startsWith(it.key) }?.value
                            ?: """{"Items":[],"TotalRecordCount":0}"""
                    val bytes = body.toByteArray()
                    val resp =
                        "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    sock.getOutputStream().apply {
                        write(resp.toByteArray())
                        write(bytes)
                        flush()
                    }
                }
            }
        }
        try {
            val src =
                SourceInstance(
                    Kind.EMBY,
                    "TestEmby",
                    "http://127.0.0.1:${server.localPort}",
                    "u",
                    "tok",
                    "u1",
                )
            val emby = Emby(src)
            val home = emby.page("home", 1)
            assertEquals(3, home.nodes.size)
            assertEquals("头号玩家", home.hero?.name)
            assertEquals(listOf("继续观看", "最近添加 · 电影", "最近添加 · 电视"), home.sections.map { it.name })
            assertTrue(home.sections[0].wide)
            assertFalse(home.sections[1].wide)

            val seriesPage = emby.detail(Entry("s1", "信号", itemType = "Series"))
            assertEquals(2, seriesPage.seasons.size)
            assertEquals("sea1", seriesPage.selectedSeasonId)
            assertEquals("无线电", seriesPage.sections.single().entries.single().name)
            assertEquals("S01E01", seriesPage.sections.single().entries.single().subtitle)

            val boxPage = emby.detail(Entry("box1", "蝙蝠侠系列", itemType = "BoxSet"))
            assertEquals("黑暗骑士", boxPage.sections.single().entries.single().name)

            val playTarget = emby.play(Entry("71887", "海王", version = "mediasource_71887", iso = true))
            assertTrue(playTarget.url.contains("/Items/71887/Download"))
            assertTrue(playTarget.item.iso)
            assertEquals(50603491328L, playTarget.item.size)
        } finally {
            server.close()
        }
    }

    @Test
    fun ambientColorSmootherAndEdgeExtraction() {
        // Dark scenes must roll off to zero (no grey wash)
        val darkGlow = enhanceAmbientGlowColor(Rgb(0.015f, 0.015f, 0.015f))
        assertEquals(0f, darkGlow.r, 0.001f)
        assertEquals(0f, darkGlow.g, 0.001f)
        assertEquals(0f, darkGlow.b, 0.001f)

        // Chromatic warm scene produces strong warm glow
        val warmGlow = enhanceAmbientGlowColor(Rgb(0.85f, 0.45f, 0.12f))
        assertTrue(warmGlow.r > warmGlow.g && warmGlow.g > warmGlow.b && warmGlow.r > 0.6f)

        // Temporal smoother converges smoothly without overshoot
        val smoother = AmbientColorSmoother(tauSec = 0.40f)
        val target = EdgePalette(top = Rgb(0f, 0.6f, 0.9f), average = Rgb(0f, 0.6f, 0.9f))
        val p1 = smoother.step(target, 0.05f)
        val p2 = smoother.step(target, 0.05f)
        assertTrue(p1.top.b > 0f && p1.top.b < target.top.b)
        assertTrue(p2.top.b > p1.top.b && p2.top.b <= target.top.b)

        // Environment dome tinting vs neutral dark obsidian
        val neutral = computeEnvironmentDomeRgba(Rgb(0f, 0.5f, 1f), dim = 0.7f, tint = false)
        val tinted = computeEnvironmentDomeRgba(Rgb(0f, 0.5f, 1f), dim = 0.7f, tint = true)
        assertEquals(0.7f, neutral[3], 0.001f)
        assertTrue(tinted[2] > neutral[2] + 0.08f)

        // 16x9 RGBA8 edge palette extraction (OpenGL bottom-up order: y=0 bottom red, y=8 top blue)
        val w = 16
        val h = 9
        val rgba = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val i = (y * w + x) * 4
                when {
                    y >= h - 2 -> { rgba[i] = 0; rgba[i + 1] = 0; rgba[i + 2] = 255.toByte() } // Top = Blue
                    y < 2 -> { rgba[i] = 255.toByte(); rgba[i + 1] = 0; rgba[i + 2] = 0 } // Bottom = Red
                    x < 2 -> { rgba[i] = 0; rgba[i + 1] = 255.toByte(); rgba[i + 2] = 0 } // Left = Green
                    x >= w - 2 -> { rgba[i] = 255.toByte(); rgba[i + 1] = 255.toByte(); rgba[i + 2] = 0 } // Right = Yellow
                }
                rgba[i + 3] = 255.toByte()
            }
        }
        val extracted = extractEdgePaletteFromRgba(rgba, w, h)
        assertTrue(extracted.top.b > 0.9f && extracted.top.r < 0.1f)
        assertTrue(extracted.bottom.r > 0.9f && extracted.bottom.b < 0.1f)
        assertTrue(extracted.left.g > 0.9f && extracted.left.r < 0.1f)
        assertTrue(extracted.right.r > 0.9f && extracted.right.g > 0.9f && extracted.right.b < 0.1f)
    }

    @Test
    fun playbackAutoRetryAndEmbyLinkRefresh() {
        val ctrl = PlaybackRetryController()
        // 3 consecutive failures follow exact 800 / 1600 / 3000 ms exponential backoff & preserve max resume pos
        val d1 = ctrl.onFailure("HTTP 403", 125_000L) as RetryDecision.Retry
        assertEquals(1, d1.attempt)
        assertEquals(3, d1.maxAttempts)
        assertEquals(800L, d1.delayMs)
        assertEquals(125_000L, d1.resumePosMs)
        assertEquals(RetryPhase.WAITING_BACKOFF, ctrl.phase)

        ctrl.markRefreshingLink()
        assertEquals(RetryPhase.REFRESHING_LINK, ctrl.phase)
        ctrl.markReconnecting()
        assertEquals(RetryPhase.RECONNECTING, ctrl.phase)

        val d2 = ctrl.onFailure("SocketTimeoutException", 0L) as RetryDecision.Retry
        assertEquals(2, d2.attempt)
        assertEquals(1600L, d2.delayMs)
        // Must retain prior 125_000L breakpoint even if failed player reported 0
        assertEquals(125_000L, d2.resumePosMs)

        // Recover with first frame + >5s stable playback -> retry counter resets to 0
        ctrl.onFirstFrame(10_000L)
        assertEquals(RetryPhase.IDLE, ctrl.phase)
        assertFalse(ctrl.onPlaybackTick(14_900L, true))
        assertEquals(2, ctrl.attempts)
        assertTrue(ctrl.onPlaybackTick(15_100L, true))
        assertEquals(0, ctrl.attempts)
        assertEquals(RetryPhase.IDLE, ctrl.phase)

        // Subsequent mid-stream outage enjoys a fresh full 3 retries before Exhausted
        val r1 = ctrl.onFailure("link expired 1", 240_000L) as RetryDecision.Retry
        val r2 = ctrl.onFailure("link expired 2", 240_000L) as RetryDecision.Retry
        val r3 = ctrl.onFailure("link expired 3", 240_000L) as RetryDecision.Retry
        assertEquals(listOf(800L, 1600L, 3000L), listOf(r1.delayMs, r2.delayMs, r3.delayMs))
        val exhausted = ctrl.onFailure("link expired 4", 240_000L) as RetryDecision.Exhausted
        assertEquals(RetryPhase.EXHAUSTED, ctrl.phase)
        assertEquals(240_000L, exhausted.resumePosMs)
        assertEquals("link expired 4", exhausted.errorMessage)

        // Verify Emby link refresh updates signed URL & session while preserving selected Blu-ray ISO title
        val embySrc = SourceInstance(Kind.EMBY, "MyEmby", "http://emby.local:8096", "u", "tok", "u1")
        val title = Title(0, "00801", 8_600_000L, main = true, stereo = true, chapters = emptyList(), tracks = "DTS-HD")
        val oldEmbyTarget =
            PlaybackTarget(
                source = embySrc,
                item = Entry("71887", "海王", version = "mediasource_71887", iso = true),
                url = "https://cdn.example.invalid/old-expired-115-sign",
                titles = listOf(title),
                title = title,
            )
        var embyCalls = 0
        val newEmbyTarget =
            refreshPlaybackTarget(
                current = oldEmbyTarget,
                embyFetcher = { src, item ->
                    embyCalls++
                    PlaybackTarget(src, item, "https://cdn.example.invalid/fresh-signed-url-2")
                },
            )
        assertEquals(1, embyCalls)
        assertEquals("https://cdn.example.invalid/fresh-signed-url-2", newEmbyTarget.url)
        assertEquals(title, newEmbyTarget.title)
        assertEquals(1, newEmbyTarget.titles.size)
        assertTrue(newEmbyTarget.item.iso)

        // Verify Bili link refresh re-fetches fresh DASH video+audio URLs
        val biliSrc = SourceInstance(Kind.BILI, "B 站", id = "public")
        val oldBiliTarget = PlaybackTarget(biliSrc, Entry("BV1xx411c7mD", "测试", version = "123"), "https://old-v", audio = "https://old-a")
        var biliCalls = 0
        val newBiliTarget =
            refreshPlaybackTarget(
                current = oldBiliTarget,
                biliFetcher = { src, item ->
                    biliCalls++
                    PlaybackTarget(src, item, "https://fresh-v", audio = "https://fresh-a")
                },
            )
        assertEquals(1, biliCalls)
        assertEquals("https://fresh-v", newBiliTarget.url)
        assertEquals("https://fresh-a", newBiliTarget.audio)
    }

    @Test
    fun transferSpeedFormattingAndSlidingWindow() {
        assertEquals("0 KB/s", formatSpeed(0L))
        assertEquals("连接中…", formatSpeed(0L, showConnectingWhenZero = true))
        assertEquals("0 KB/s", formatSpeed(1023L))
        assertEquals("1 KB/s", formatSpeed(1024L))
        assertEquals("512 KB/s", formatSpeed(512L * 1024L))
        assertEquals("1023 KB/s", formatSpeed(1024L * 1024L - 1L))
        assertEquals("1.0 MB/s", formatSpeed(1024L * 1024L))
        assertEquals("18.4 MB/s", formatSpeed((18.4 * 1024.0 * 1024.0).toLong()))

        var now = 10_000L
        val meter = TransferSpeedMeter(windowMs = 1000L, bucketMs = 50L, clockMs = { now })
        // Transfer 256 KiB at t=10000 and 768 KiB at t=10400 -> 1.0 MiB/s inside window
        meter.onBytes(256 * 1024, now)
        now = 10_400L
        meter.onBytes(768 * 1024, now)
        assertEquals(1024L * 1024L, meter.bytesPerSec(now))
        assertEquals(1024L * 1024L, meter.totalBytes())
        assertEquals("1.0 MB/s", formatSpeed(meter.bytesPerSec(now)))

        // Advance to t=11100: first 256 KiB bucket (10000) expired, 768 KiB remains
        now = 11_100L
        assertEquals(768L * 1024L, meter.bytesPerSec(now))
        assertEquals("768 KB/s", formatSpeed(meter.bytesPerSec(now)))

        // Advance past window -> 0 B/s
        now = 12_500L
        assertEquals(0L, meter.bytesPerSec(now))

        // Real AuthReader HTTP download byte counting & live speed meter
        val server = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        val chunk = ByteArray(128 * 1024) { (it and 0x7F).toByte() }
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val r = s.getInputStream().bufferedReader()
                    while (!r.readLine().isNullOrEmpty()) Unit
                    val head =
                        "HTTP/1.1 206 Partial Content\r\nContent-Type: application/octet-stream\r\nContent-Range: bytes 0-${chunk.size - 1}/${chunk.size}\r\nContent-Length: ${chunk.size}\r\nConnection: close\r\n\r\n"
                    s.getOutputStream().apply {
                        write(head.toByteArray())
                        write(chunk)
                        flush()
                    }
                }
            }
        }
        try {
            val reader = AuthReader("http://127.0.0.1:${server.localPort}/speed.bin", emptyMap())
            val out = ByteArray(64 * 1024)
            assertEquals(out.size, reader.readAt(0L, out, out.size))
            assertTrue("Expected AuthReader totalBytesRead >= 128 KiB", reader.totalBytesRead() >= chunk.size)
            assertTrue("Expected AuthReader live bytesPerSec >= 128 KiB/s", reader.bytesPerSec() >= chunk.size)
            reader.cancelPending()
        } finally {
            server.close()
        }
    }

    @Test
    fun fittedVideoRectSubtitlePgsAndDanmakuBounds() {
        // 1. Fitted video rect across 16:9, 2.39:1, 4:3, and FSBS across multiple window sizes & glow margins
        val scopeWide = computeFittedVideoRect(1600f, 900f, 2.39f)
        assertEquals(1600f, scopeWide.width, 0.5f)
        assertEquals(1600f / 2.39f, scopeWide.height, 0.5f)
        assertTrue(scopeWide.top > 100f && scopeWide.bottom < 800f)

        val pillar43 = computeFittedVideoRect(1600f, 900f, 4f / 3f)
        assertEquals(900f, pillar43.height, 0.5f)
        assertEquals(1200f, pillar43.width, 0.5f)
        assertEquals(200f, pillar43.left, 0.5f)

        // FSBS 3840x1080 restores to 16:9
        val fsbs = computeFittedVideoRect(1280f, 720f, 3840f / 1080f, stereoMode = "FSBS")
        assertEquals(16f / 9f, fsbs.aspect, 0.01f)
        assertEquals(1280f, fsbs.width, 0.5f)
        assertEquals(720f, fsbs.height, 0.5f)

        // With ambient glow margin, fitted rect stays strictly centered inside margin
        val withGlow = computeFittedVideoRect(1280f, 720f, 16f / 9f, glowMargin = 60f)
        assertTrue(withGlow.left >= 59.5f && withGlow.top >= 59.5f)
        assertTrue(withGlow.right <= 1220.5f && withGlow.bottom <= 660.5f)

        // 2. Text subtitle layout scales smoothly on resized window & enforces <= 88% width + safe bottom clamp
        val largeSub = computeTextSubtitleLayout(1600f, 900f, userFontSp = 28f, userHeightFrac = 0.10f)
        val smallSub = computeTextSubtitleLayout(640f, 268f, userFontSp = 28f, userHeightFrac = 0.70f)
        assertTrue(largeSub.maxWidth <= 1600f * 0.88f + 0.01f)
        assertTrue(smallSub.maxWidth <= 640f * 0.88f + 0.01f)
        assertTrue("Shrunk window must scale down subtitle font", smallSub.fontSizeSp < largeSub.fontSizeSp)
        assertTrue("Bottom margin must never push subtitle out of top edge", smallSub.bottomMargin <= 268f - smallSub.fontSizeSp * 2f)

        // 3. PGS bitmap cue rect strictly clamped inside [0, videoW] x [0, videoH] even for out-of-range cues
        val pgs =
            computePgsCueRect(
                videoW = 800f,
                videoH = 335f,
                bitmapW = 1920,
                bitmapH = 400,
                cueSize = 0.95f,
                cueBitmapHeight = 0.25f,
                cuePosition = 0.45f,
                cueLine = 0.95f,
                userHeightFrac = 0.0f,
            )
        assertTrue(pgs.x >= 0f && pgs.y >= 0f)
        assertTrue(pgs.x + pgs.width <= 800.01f)
        assertTrue(pgs.y + pgs.height <= 335.01f)

        // 4. Bili danmaku (scrolling + ultra-long top/bottom centered) strictly bounded on shrunk window
        val charWidthRatio = 1.0f // ~1em per CJK char
        val longCenterTop =
            computeDanmakuPlacement(
                videoW = 640f,
                videoH = 360f,
                mode = 5,
                danSize = 32,
                index = 0,
                progress = 0.5f,
                areaRatio = 0.5f,
                measureWidthAtFontPx = { fontPx -> fontPx * 45f * charWidthRatio },
            )
        assertTrue("Long centered danmaku must stay <= 92% videoW", longCenterTop.measuredWidthPx <= 640f * 0.92f + 0.5f)
        assertTrue("Centered danmaku must not overflow left", longCenterTop.x >= 0f)
        assertTrue("Centered danmaku must not overflow right", longCenterTop.x + longCenterTop.measuredWidthPx <= 640.5f)
        assertTrue("Top danmaku must stay inside vertical bounds", longCenterTop.topY >= 0f && longCenterTop.topY + longCenterTop.laneHeight <= 360.5f)

        val bottomCenter =
            computeDanmakuPlacement(
                videoW = 640f,
                videoH = 360f,
                mode = 4,
                danSize = 25,
                index = 3,
                progress = 0.5f,
                areaRatio = 0.5f,
                measureWidthAtFontPx = { fontPx -> fontPx * 12f },
            )
        assertTrue(bottomCenter.topY >= 0f && bottomCenter.topY + bottomCenter.laneHeight <= 360.5f)
        assertTrue(bottomCenter.baselineY <= 360.5f)

        val scrollSmall =
            computeDanmakuPlacement(
                videoW = 640f,
                videoH = 360f,
                mode = 1,
                danSize = 25,
                index = 17,
                progress = 0.3f,
                areaRatio = 0.5f,
                measureWidthAtFontPx = { fontPx -> fontPx * 10f },
            )
        val scrollLarge =
            computeDanmakuPlacement(
                videoW = 1600f,
                videoH = 900f,
                mode = 1,
                danSize = 25,
                index = 17,
                progress = 0.3f,
                areaRatio = 0.5f,
                measureWidthAtFontPx = { fontPx -> fontPx * 10f },
            )
        assertTrue("Scrolling danmaku font scales dynamically with videoH", scrollSmall.fontSizePx < scrollLarge.fontSizePx)
        assertTrue("Scrolling danmaku Y stays inside area & videoH", scrollSmall.topY >= 0f && scrollSmall.topY + scrollSmall.laneHeight <= 360.5f)
    }

    @Test
    fun dolbyVisionProfile8DecoderSelectionAndHevcFallback() {
        val hwDv = DecoderCandidate("c2.qti.dv.decoder", MimeTypes.VIDEO_DOLBY_VISION, hardwareAccelerated = true, softwareOnly = false)
        val swDv = DecoderCandidate("c2.sw.dv.decoder", MimeTypes.VIDEO_DOLBY_VISION, hardwareAccelerated = false, softwareOnly = true)
        val hwHevc10 = DecoderCandidate("c2.qti.hevc.decoder", MimeTypes.VIDEO_H265, hardwareAccelerated = true, softwareOnly = false, supportsMain10 = true)
        val hwHevc8 = DecoderCandidate("c2.vendor.hevc8.decoder", MimeTypes.VIDEO_H265, hardwareAccelerated = true, softwareOnly = false, supportsMain10 = false)
        val swHevc10 = DecoderCandidate("c2.android.hevc.decoder", MimeTypes.VIDEO_H265, hardwareAccelerated = false, softwareOnly = true, supportsMain10 = true)

        // 1. Device with native HW DV + HW/SW HEVC (e.g. B3110 Snapdragon XR2+ Gen 2):
        //    HW DV comes first, followed by SW DV, HW 10-bit HEVC, HW 8-bit HEVC, SW HEVC (deduplicated).
        val orderedFull =
            orderDolbyVisionDecoders(
                dvDecoders = listOf(swDv, hwDv),
                hevcDecoders = listOf(swHevc10, hwHevc8, hwHevc10, hwDv),
            )
        assertEquals(
            listOf("c2.qti.dv.decoder", "c2.sw.dv.decoder", "c2.qti.hevc.decoder", "c2.vendor.hevc8.decoder", "c2.android.hevc.decoder"),
            orderedFull.map { it.name },
        )

        // 2. Device without any DV decoder (e.g. PICO_Space_Pro_63 emulator):
        //    Seamlessly falls back to HW 10-bit HEVC, then SW HEVC.
        val goldfishHevc = DecoderCandidate("c2.goldfish.hevc.decoder", MimeTypes.VIDEO_H265, hardwareAccelerated = true, softwareOnly = false, supportsMain10 = true)
        val orderedFallback =
            orderDolbyVisionDecoders(
                dvDecoders = emptyList(),
                hevcDecoders = listOf(swHevc10, goldfishHevc),
            )
        assertEquals(
            listOf("c2.goldfish.hevc.decoder", "c2.android.hevc.decoder"),
            orderedFallback.map { it.name },
        )
    }

    @Test
    fun hdrColorInfoAndColorMappingModePolicy() {
        // 1. Real F1 MKV DV Profile 8.1 stream where Matroska omits Colour element (colorTransfer == NO_VALUE)
        val f1DvP8 =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.08.06",
                colorSpace = Format.NO_VALUE,
                colorTransfer = Format.NO_VALUE,
                colorRange = C.COLOR_RANGE_LIMITED,
            )
        assertTrue(f1DvP8.isDolbyVision)
        assertTrue(f1DvP8.isHdr)
        assertEquals(8, f1DvP8.dvProfile)
        assertEquals(6, f1DvP8.dvLevel)
        assertEquals(ShaderTransfer.PQ, f1DvP8.effectiveTransfer)
        assertTrue(f1DvP8.effectiveBt2020)
        assertEquals("杜比视界 P8 · BT.2020 PQ", f1DvP8.displayLabel)
        assertEquals("DV P8", f1DvP8.shortBadge)

        // AUTO -> hardware SDR requested; when codec doesn't tone-map, BT.2390 fallback runs
        assertEquals(listOf("硬件映射", "BT.2390", "原生直通"), ColorMappingMode.entries.map { it.label })
        val autoDv = resolveToneMapPipeline(f1DvP8, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertTrue(autoDv.useGpuToneMap)
        assertTrue(autoDv.needsEyesForColor)
        assertEquals(ShaderTransfer.PQ, autoDv.shaderTransfer)
        assertTrue(autoDv.shaderBt2020)
        assertEquals("BT.2390 着色器 (硬件回落)", autoDv.pipelineLabel)

        // FILMIC -> explicit BT.2390 GPU tone mapping
        val filmicDv = resolveToneMapPipeline(f1DvP8, ColorMappingMode.FILMIC, isNativeSurface = false, isMvc3d = false)
        assertTrue(filmicDv.useGpuToneMap)
        assertEquals("BT.2390 着色器映射", filmicDv.pipelineLabel)

        // When hardware MediaCodec (e.g. Qualcomm XR2+ Gen 2) already tone-mapped DV/HDR to SDR,
        // GPU shader MUST be bypassed to prevent double tone-mapping!
        val hwMappedDv =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.08.06",
                formatColorSpace = C.COLOR_SPACE_BT2020,
                formatColorTransfer = C.COLOR_TRANSFER_ST2084,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                decodedColorSpace = C.COLOR_SPACE_BT709,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                decodedColorRange = C.COLOR_RANGE_LIMITED,
                codecToneMappedToSdr = true,
            )
        assertTrue(hwMappedDv.isHdr && hwMappedDv.isDolbyVision && hwMappedDv.codecToneMappedToSdr)
        assertEquals("DV P8", hwMappedDv.shortBadge)
        val autoHwDv = resolveToneMapPipeline(hwMappedDv, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertFalse("HW tone-mapped Dolby Vision must NEVER run GPU PQ shader again", autoHwDv.useGpuToneMap)
        assertFalse(autoHwDv.needsEyesForColor)
        assertEquals("杜比视界硬件映射 (DM v4.0)", autoHwDv.pipelineLabel)

        // When Qualcomm c2.qti.* hardware maps non-DV HDR10/HLG to dim SDR (203-nit white -> 165/255),
        // AUTO applies ShaderTransfer.HW_SDR_LIFT exposure calibration (NEVER double-PQ!)
        val hwMappedHdr10 =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hev1.2.4.L150.B0",
                formatColorSpace = C.COLOR_SPACE_BT2020,
                formatColorTransfer = C.COLOR_TRANSFER_ST2084,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                decodedColorSpace = C.COLOR_SPACE_BT709,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                decodedColorRange = C.COLOR_RANGE_LIMITED,
                codecToneMappedToSdr = true,
            )
        val autoHwHdr10 = resolveToneMapPipeline(hwMappedHdr10, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertTrue("QTI hardware-mapped HDR10 must engage shadow-anchored exposure lift", autoHwHdr10.useGpuToneMap)
        assertEquals(ShaderTransfer.HW_SDR_LIFT, autoHwHdr10.shaderTransfer)
        assertFalse("QTI already converted BT.2020->BT.709, so shaderBt2020 must stay false", autoHwHdr10.shaderBt2020)
        assertEquals("高通硬件映射 + 影院亮度校准", autoHwHdr10.pipelineLabel)

        assertTrue(shouldRequestCodecSdrToneMap(ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false))
        assertFalse(shouldRequestCodecSdrToneMap(ColorMappingMode.FILMIC, isNativeSurface = false, isMvc3d = false))
        assertFalse(shouldRequestCodecSdrToneMap(ColorMappingMode.PASSTHROUGH, isNativeSurface = false, isMvc3d = false))
        assertFalse(shouldRequestCodecSdrToneMap(ColorMappingMode.AUTO, isNativeSurface = true, isMvc3d = false))

        // PASSTHROUGH -> zero-copy P010 bypass when no spatial effects are active; routes to RGBA16F linear HDR Eyes when effects/swap are active
        assertEquals(ColorMappingMode.PASSTHROUGH, ColorMappingMode.fromPref(-1))
        assertEquals(ColorMappingMode.PASSTHROUGH, ColorMappingMode.fromPref(99))
        assertEquals(ColorMappingMode.PASSTHROUGH.prefValue, Prefs().colorMap)
        val passDv = resolveToneMapPipeline(f1DvP8, ColorMappingMode.PASSTHROUGH, isNativeSurface = false, isMvc3d = false)
        assertFalse(passDv.useGpuToneMap)
        assertFalse(passDv.needsEyesForColor)
        assertEquals("原生 10-bit HDR 直通", passDv.pipelineLabel)
        assertTrue(
            shouldBypassEyesForHdrPassthrough(
                ColorMappingMode.PASSTHROUGH,
                f1DvP8,
                isMvc3d = false,
                isNativeSurface = false,
                needsEyesSwap = false,
                hasActiveSpatialEffects = false,
            )
        )
        assertFalse(
            shouldBypassEyesForHdrPassthrough(
                ColorMappingMode.PASSTHROUGH,
                f1DvP8,
                isMvc3d = false,
                isNativeSurface = false,
                needsEyesSwap = false,
                hasActiveSpatialEffects = true,
            )
        )
        assertFalse(
            shouldBypassEyesForHdrPassthrough(
                ColorMappingMode.PASSTHROUGH,
                f1DvP8,
                isMvc3d = false,
                isNativeSurface = false,
                needsEyesSwap = true,
                hasActiveSpatialEffects = false,
            )
        )
        assertFalse(
            shouldBypassEyesForHdrPassthrough(
                ColorMappingMode.AUTO,
                f1DvP8,
                isMvc3d = false,
                isNativeSurface = false,
                needsEyesSwap = false,
                hasActiveSpatialEffects = false,
            )
        )

        // 2. HDR10 & HLG & SDR detection
        val hdr10 = analyzeVideoColor(MimeTypes.VIDEO_H265, "hev1.2.4.L150.B0", C.COLOR_SPACE_BT2020, C.COLOR_TRANSFER_ST2084, C.COLOR_RANGE_LIMITED)
        assertTrue(hdr10.isHdr && !hdr10.isDolbyVision)
        assertEquals("HDR10 · BT.2020 PQ", hdr10.displayLabel)

        val hlg = analyzeVideoColor(MimeTypes.VIDEO_H265, "hvc1.2.4.L150.B0", C.COLOR_SPACE_BT2020, C.COLOR_TRANSFER_HLG, C.COLOR_RANGE_LIMITED)
        assertTrue(hlg.isHdr)
        assertEquals(ShaderTransfer.HLG, hlg.effectiveTransfer)
        assertEquals("HLG · BT.2020", hlg.displayLabel)
        val autoHlg = resolveToneMapPipeline(hlg, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertTrue(autoHlg.useGpuToneMap && autoHlg.shaderTransfer == ShaderTransfer.HLG)

        val sdr = analyzeVideoColor(MimeTypes.VIDEO_H264, "avc1.640028", C.COLOR_SPACE_BT709, C.COLOR_TRANSFER_SDR, C.COLOR_RANGE_LIMITED)
        assertFalse(sdr.isHdr)
        assertEquals("SDR · BT.709", sdr.displayLabel)
        val autoSdr = resolveToneMapPipeline(sdr, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertFalse(autoSdr.useGpuToneMap)
        assertFalse(autoSdr.needsEyesForColor)
    }

    @Test
    fun multichannelSpatialAudioPlanAndFallback() {
        // 2.0 stereo + AUTO -> AMBIENT cinema surround (matching PICO OS 6 system cinema without OBJECT distance swings)
        val stereoAuto = planSpatialAudio(channelCount = 2, hasScreenEntity = true, userSpatialPref = 0)
        assertEquals("2.0", stereoAuto.channelLayoutTag)
        assertEquals(
            listOf(SpatialAudioTier.AMBIENT, SpatialAudioTier.OBJECT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            stereoAuto.preferredTiers,
        )
        assertEquals(
            "环绕声场 (AMBIENT · 2.0 · 已激活)",
            stereoAuto.describeTier(SpatialAudioTier.AMBIENT, fellBack = false, spatializerActive = true),
        )
        // Explicit OBJECT ("跟随银幕", pref == 1) still routes OBJECT first when screen entity exists
        val stereoObject = planSpatialAudio(channelCount = 2, hasScreenEntity = true, userSpatialPref = 1)
        assertEquals(
            listOf(SpatialAudioTier.OBJECT, SpatialAudioTier.AMBIENT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            stereoObject.preferredTiers,
        )
        assertEquals(
            "跟随银幕 (OBJECT · 2.0 · 已激活)",
            stereoObject.describeTier(SpatialAudioTier.OBJECT, fellBack = false, spatializerActive = true),
        )

        // 5.1 DTS-HD MA / E-AC-3 JOC + AUTO -> AMBIENT (head-tracked HRTF surround!) -> OBJECT -> CHANNEL -> PLAIN_PCM
        val ch51Auto = planSpatialAudio(channelCount = 6, hasScreenEntity = true, userSpatialPref = 0)
        assertEquals("5.1", ch51Auto.channelLayoutTag)
        assertEquals(
            listOf(SpatialAudioTier.AMBIENT, SpatialAudioTier.OBJECT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            ch51Auto.preferredTiers,
        )
        assertEquals(
            "环绕声场 (AMBIENT · 5.1 · 已激活)",
            ch51Auto.describeTier(SpatialAudioTier.AMBIENT, fellBack = false, spatializerActive = true),
        )
        assertEquals("声道直出 (CHANNEL · 5.1) · 安全回退", ch51Auto.describeTier(SpatialAudioTier.CHANNEL, fellBack = true))

        // 5.1 + explicit OBJECT ("跟随银幕") -> tries OBJECT first, then AMBIENT, CHANNEL, PLAIN_PCM
        val ch51Forced = planSpatialAudio(channelCount = 6, hasScreenEntity = true, userSpatialPref = 1)
        assertEquals(
            listOf(SpatialAudioTier.OBJECT, SpatialAudioTier.AMBIENT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            ch51Forced.preferredTiers,
        )

        // 7.1 (8ch TrueHD / DTS-HD MA) + AUTO -> AMBIENT head-tracked HRTF surround
        val ch71Auto = planSpatialAudio(channelCount = 8, hasScreenEntity = true, userSpatialPref = 0)
        assertEquals("7.1", ch71Auto.channelLayoutTag)
        assertEquals(
            listOf(SpatialAudioTier.AMBIENT, SpatialAudioTier.OBJECT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            ch71Auto.preferredTiers,
        )

        // 2.0 + explicit AMBIENT ("环绕声场", pref == 3) -> AMBIENT first
        val stereoAmbient = planSpatialAudio(channelCount = 2, hasScreenEntity = true, userSpatialPref = 3)
        assertEquals(
            listOf(SpatialAudioTier.AMBIENT, SpatialAudioTier.OBJECT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            stereoAmbient.preferredTiers,
        )

        // User spatial audio OFF ("关闭", pref == 2) -> CHANNEL -> PLAIN_PCM
        val ch51Off = planSpatialAudio(channelCount = 6, hasScreenEntity = true, userSpatialPref = 2)
        assertEquals(listOf(SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM), ch51Off.preferredTiers)

        // SurfaceView (no entity) + AUTO -> AMBIENT (via container binding) -> OBJECT -> CHANNEL -> PLAIN_PCM
        val ch51NoEntity = planSpatialAudio(channelCount = 6, hasScreenEntity = false, userSpatialPref = 0)
        assertEquals(
            listOf(SpatialAudioTier.AMBIENT, SpatialAudioTier.OBJECT, SpatialAudioTier.CHANNEL, SpatialAudioTier.PLAIN_PCM),
            ch51NoEntity.preferredTiers,
        )
    }

    @Test
    fun biliVipDashMultiQualityAudioAndManualOverride() {
        val playJson =
            JSONObject(
                """{
                    "quality": 126,
                    "dash": {
                        "video": [
                            {"id": 126, "width": 3840, "height": 2160, "codecs": "hvc1.2.4.H150.90", "codecid": 12, "frameRate": "29.970", "bandwidth": 14672604, "baseUrl": "https://cdn.example/dv.m4s"},
                            {"id": 120, "width": 3840, "height": 2160, "codecs": "avc1.640033", "codecid": 7, "frameRate": "29.965", "bandwidth": 12598290, "baseUrl": "https://cdn.example/4k_avc.m4s"},
                            {"id": 120, "width": 3840, "height": 2160, "codecs": "hev1.1.6.L153.90", "codecid": 12, "frameRate": "29.963", "bandwidth": 7031493, "baseUrl": "https://cdn.example/4k_hevc.m4s"},
                            {"id": 120, "width": 3840, "height": 2160, "codecs": "av01.0.00M.10", "codecid": 13, "frameRate": "29.963", "bandwidth": 5567674, "baseUrl": "https://cdn.example/4k_av1.m4s"},
                            {"id": 116, "width": 1920, "height": 1080, "codecs": "hev1.1.6.L150.90", "codecid": 12, "frameRate": "59.992", "bandwidth": 2633203, "baseUrl": "https://cdn.example/1080p60_hevc.m4s"},
                            {"id": 80, "width": 1920, "height": 1080, "codecs": "avc1.640032", "codecid": 7, "frameRate": "29.966", "bandwidth": 1800000, "baseUrl": "https://cdn.example/1080p_avc.m4s"}
                        ],
                        "audio": [
                            {"id": 30280, "codecs": "mp4a.40.2", "bandwidth": 197074, "baseUrl": "https://cdn.example/aac192.m4s"},
                            {"id": 30216, "codecs": "mp4a.40.2", "bandwidth": 65697, "baseUrl": "https://cdn.example/aac64.m4s"}
                        ],
                        "dolby": {
                            "type": 2,
                            "audio": [
                                {"id": 30250, "codecs": "ec-3", "bandwidth": 769173, "baseUrl": "https://cdn.example/dolby.m4s"}
                            ]
                        },
                        "flac": {
                            "display": true,
                            "audio": {"id": 30251, "codecs": "fLaC", "bandwidth": 2675949, "baseUrl": "https://cdn.example/hires.m4s"}
                        }
                    }
                }"""
            )

        // Default auto picks highest VIP tier (126 Dolby Vision) + Hi-Res FLAC (30251), deduplicating qn options & preferring AVC for SDR 4K
        val autoSel = selectBiliStreams(playJson, JSONObject())
        assertEquals(126, autoSel.selectedQn)
        assertEquals("https://cdn.example/dv.m4s", autoSel.videoUrl)
        assertEquals(30251, autoSel.selectedAudioId)
        assertEquals("https://cdn.example/hires.m4s", autoSel.audioUrl)
        assertEquals(listOf(126, 120, 116, 80), autoSel.videoOptions.map { it.qn })
        assertEquals("https://cdn.example/4k_avc.m4s", autoSel.videoOptions.first { it.qn == 120 }.url)
        assertEquals("AVC", autoSel.videoOptions.first { it.qn == 120 }.codecLabel)
        assertEquals(listOf(30251, 30250, 30280, 30216), autoSel.audioOptions.map { it.id })
        assertEquals("Hi-Res 无损", autoSel.audioOptions[0].label)
        assertEquals("杜比全景声", autoSel.audioOptions[1].label)

        // Manual override to 4K (120) + Dolby Atmos (30250)
        val manualSel = selectBiliStreams(playJson, JSONObject(), preferredQn = 120, preferredAudioId = 30250)
        assertEquals(120, manualSel.selectedQn)
        assertEquals("https://cdn.example/4k_avc.m4s", manualSel.videoUrl)
        assertEquals(30250, manualSel.selectedAudioId)
        assertEquals("https://cdn.example/dolby.m4s", manualSel.audioUrl)

        // Manual preference for 125 (HDR, not present in this video) gracefully steps down to next highest <= 125 (120 4K)
        val stepDown = selectBiliStreams(playJson, JSONObject(), preferredQn = 125, preferredAudioId = 30280)
        assertEquals(120, stepDown.selectedQn)
        assertEquals(30280, stepDown.selectedAudioId)

        // PCDN mcdn baseUrl automatically upgrades to stable UPOS backupUrl when available
        val pcdnObj =
            JSONObject(
                """{"baseUrl":"https://xy1x.mcdn.bilivideo.cn:4483/v.m4s","backupUrl":["https://upos-sz-mirrorcos.bilivideo.com/v.m4s"]}"""
            )
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/v.m4s", pcdnObj.stream())
    }

    @Test
    fun biliCommentsParsingAndTimestampExtraction() {
        val pageJson =
            JSONObject(
                """{
                    "cursor": {
                        "all_count": 6453,
                        "is_end": false,
                        "pagination_reply": {"next_offset": "cursor_page_2"}
                    },
                    "top": {
                        "upper": {
                            "rpid": 10001,
                            "like": 999,
                            "rcount": 12,
                            "ctime": 1760000000,
                            "member": {"uname": "影视飓风", "avatar": "http://i0.hdslb.com/up.jpg"},
                            "content": {"message": "高能片段空降 03:42 和 1:02:15"},
                            "reply_control": {"time_desc": "3天前发布", "location": "IP属地：浙江"},
                            "up_action": {"like": true}
                        }
                    },
                    "replies": [
                        {
                            "rpid": 20002,
                            "like": 420,
                            "rcount": 5,
                            "ctime": 1760001000,
                            "member": {"uname": "空间影院玩家", "avatar": "//i0.hdslb.com/u2.jpg"},
                            "content": {"message": "全角冒号测试 01：30 画面太震撼了"},
                            "reply_control": {"time_desc": "2小时前发布", "location": "IP属地：上海"},
                            "replies": [
                                {
                                    "rpid": 20003,
                                    "like": 11,
                                    "rcount": 0,
                                    "member": {"uname": "路人甲", "avatar": ""},
                                    "content": {"message": "同意！"}
                                }
                            ]
                        }
                    ]
                }"""
            )

        val parsed = parseBiliReplyPage(pageJson)
        assertEquals(6453, parsed.totalCount)
        assertFalse(parsed.isEnd)
        assertEquals("cursor_page_2", parsed.nextOffset)
        assertEquals(2, parsed.replies.size)
        assertTrue(parsed.replies[0].pinned)
        assertTrue(parsed.replies[0].upLiked)
        assertEquals("https://i0.hdslb.com/up.jpg", parsed.replies[0].avatar)
        assertEquals("浙江", parsed.replies[0].location)
        assertEquals("3天前", parsed.replies[0].timeDesc)
        assertEquals(1, parsed.replies[1].previewReplies.size)
        assertEquals("https://i0.hdslb.com/u2.jpg", parsed.replies[1].avatar)

        // Latest-sort mode (mode=2) skips pinned top replies so row #1 is genuinely the newest reply
        val parsedLatest = parseBiliReplyPage(pageJson, includePinned = false)
        assertEquals(1, parsedLatest.replies.size)
        assertFalse(parsedLatest.replies[0].pinned)
        assertEquals("https://i0.hdslb.com/u2.jpg", parsedLatest.replies[0].avatar)

        // Sub-replies pagination
        val subJson =
            JSONObject(
                """{
                    "page": {"num": 1, "size": 10, "count": 19},
                    "replies": [
                        {"rpid": 30001, "like": 3, "member": {"uname": "子评论A"}, "content": {"message": "空降 00:45"}}
                    ]
                }"""
            )
        val (subs, hasMore) = parseBiliSubReplies(subJson)
        assertEquals(1, subs.size)
        assertTrue(hasMore)

        // Timestamp parser: MM:SS, HH:MM:SS, fullwidth colon, invalid seconds, and duration clamping
        val segs1 = parseCommentTimestamps("高能片段空降 03:42 和 1:02:15 以及全角 01：30！")
        val tsList = segs1.mapNotNull { it.timestampMs }
        assertEquals(listOf(222_000L, 3_735_000L, 90_000L), tsList)

        val clamped = parseCommentTimestamps("空降 01:30 超过时长 25:00 无效 01:99", maxDurationMs = 300_000L)
        assertEquals(listOf(90_000L), clamped.mapNotNull { it.timestampMs })
    }

    @Test
    fun sidebarDanmakuWindowAndDisplayModes() {
        val list =
            (0 until 300).map { i ->
                Dan(at = i * 1000L, mode = 1, size = 25, color = 0xFFFFFF, text = "dm-$i")
            }
        // At t = 250_000ms with maxItems=50, window ends around 252s and activeIndex points to 250s
        val win = computeDanmakuStreamWindow(list, currentTimeMs = 250_000L, lookBehindMs = 180_000L, lookAheadMs = 2_000L, maxItems = 50)
        assertEquals(50, win.items.size)
        assertTrue(win.activeIndex in win.items.indices)
        assertEquals(250_000L, win.items[win.activeIndex].at)
        assertEquals("dm-250", win.items[win.activeIndex].text)

        // Before first danmaku shows upcoming preview without active highlight
        val early = computeDanmakuStreamWindow(listOf(Dan(50_000L, 1, 25, 0xFFFFFF, "later")), currentTimeMs = 5_000L)
        assertEquals(1, early.items.size)
        assertEquals(-1, early.activeIndex)

        // DanmakuDisplayMode pref round-trip
        assertEquals(DanmakuDisplayMode.OVERLAY, DanmakuDisplayMode.fromPref(0))
        assertEquals(DanmakuDisplayMode.SIDEBAR, DanmakuDisplayMode.fromPref(1))
        assertEquals(DanmakuDisplayMode.BOTH, DanmakuDisplayMode.fromPref(2))
        assertEquals(DanmakuDisplayMode.OVERLAY, DanmakuDisplayMode.fromPref(99))
    }

    @Test
    fun biliLoggedInFeedsAndCookieCsrfParsing() {
        // 1. Dynamic video feed
        val dynJson =
            JSONObject(
                """{
                    "has_more": true,
                    "offset": "dyn_off_2",
                    "items": [{
                        "modules": {
                            "module_author": {"name": "科技美学", "pub_time": "10分钟前"},
                            "module_dynamic": {
                                "major": {
                                    "archive": {
                                        "bvid": "BV1xx411c7mD",
                                        "aid": "12345",
                                        "title": "4K 实测",
                                        "cover": "http://i0.hdslb.com/c.jpg",
                                        "duration_text": "12:34",
                                        "stat": {"play": "2.4万"}
                                    }
                                }
                            }
                        }
                    }]
                }"""
            )
        val (dynItems, dynOff) = parseBiliDynamicFeed(dynJson)
        assertEquals("dyn_off_2", dynOff)
        assertEquals(1, dynItems.size)
        assertEquals("BV1xx411c7mD", dynItems[0].id)
        assertEquals(754_000L, dynItems[0].duration)
        assertTrue(dynItems[0].art.startsWith("https://"))

        // 2. Cloud history feed with resume progress & finished flag
        val histJson =
            JSONObject(
                """{
                    "cursor": {"max": 98765, "view_at": 1790000000, "business": "archive"},
                    "list": [
                        {
                            "title": "续播视频",
                            "cover": "https://i0.hdslb.com/h1.jpg",
                            "author_name": "UP1",
                            "progress": 102,
                            "duration": 262,
                            "history": {"bvid": "BV1GjPCzKE1c", "oid": 111, "cid": 222}
                        },
                        {
                            "title": "已看完视频",
                            "cover": "https://i0.hdslb.com/h2.jpg",
                            "author_name": "UP2",
                            "progress": -1,
                            "duration": 180,
                            "history": {"bvid": "BV1NGZtBwELa", "oid": 333, "cid": 444}
                        }
                    ]
                }"""
            )
        val (histItems, histCur) = parseBiliHistoryFeed(histJson)
        assertEquals("98765|1790000000|archive", histCur)
        assertEquals(2, histItems.size)
        assertEquals(102_000L, histItems[0].progress)
        assertEquals("222", histItems[0].version)
        assertEquals("续播 01:42", histItems[0].subtitle)
        assertEquals(0L, histItems[1].progress)
        assertEquals("已看完", histItems[1].subtitle)

        // 3. Favorites folders + resources + toview
        val folders =
            parseBiliFavFolders(
                JSONObject("""{"list":[{"id":64201296,"title":"默认收藏夹","media_count":15}]}""")
            )
        assertEquals(listOf("toview", "fav:64201296"), folders.map { it.id })
        val (favRes, favMore) =
            parseBiliFavResources(
                JSONObject(
                    """{
                        "has_more": true,
                        "medias": [
                            {"bvid": "BV1ArCLzkE8z", "id": 999, "attr": 0, "title": "好片", "cover": "http://i0.hdslb.com/f.jpg", "duration": 703, "upper": {"name": "作者"}, "cnt_info": {"play": 15644}},
                            {"bvid": "BV1dead00000", "id": 1000, "attr": 9, "title": "已失效视频", "cover": "", "duration": 0}
                        ]
                    }"""
                )
            )
        assertTrue(favMore)
        assertEquals(1, favRes.size)
        assertEquals("BV1ArCLzkE8z", favRes[0].id)

        val toView =
            parseBiliToView(
                JSONObject(
                    """{"list":[{"bvid":"BV1U5U7ziEGn","aid":555,"cid":666,"title":"稍后再看样片","pic":"http://i0.hdslb.com/tv.jpg","duration":240,"progress":35,"owner":{"name":"音乐UP"},"stat":{"view":12000}}]}"""
                )
            )
        assertEquals(1, toView.size)
        assertEquals(35_000L, toView[0].progress)

        // 4. Safe cookie CSRF extraction
        assertEquals("tok_abc123", extractCookieValue("SESSDATA=xxx; bili_jct=tok_abc123; DedeUserID=99", "bili_jct"))
        assertEquals("", extractCookieValue("SESSDATA=xxx", "bili_jct"))
    }

    @Test
    fun photonDanmakuStreamFoldingAndActiveIndex() {
        // 1. Normalization trims edges, collapses inner spaces, folds fullwidth punctuation,
        //    converts high-frequency Traditional Chinese to Simplified, strips edge brackets/punctuation, and ignores ASCII case
        assertEquals("gg wp", normalizeDanmakuText("  GG   Wp  "))
        assertEquals("无限进步", normalizeDanmakuText("  无限进步！ "))
        assertEquals("无限进步", normalizeDanmakuText("  无限进步 "))
        assertEquals("无限进步", normalizeDanmakuText("無限進步"))
        assertEquals("无限进步", normalizeDanmakuText("《无限进步》"))
        assertEquals("无限进步", normalizeDanmakuText("【無限進步】！！！"))
        assertEquals("画质太顶了", normalizeDanmakuText("「畫質太頂了」~"))

        // 2. Traditional/Simplified + brackets/punctuation burst folds into single bubble (count = 4)
        val tradPunctBurst =
            listOf(
                Dan(at = 10_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
                Dan(at = 11_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "無限進步"),
                Dan(at = 12_500L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步!"),
                Dan(at = 14_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "《无限进步》"),
            )
        val tradFolded = foldDanmakuStream(tradPunctBurst, currentTimeMs = 14_500L, windowMs = 12_000L)
        assertEquals(1, tradFolded.items.size)
        assertEquals(4, tradFolded.items[0].count)
        assertEquals("无限进步", tradFolded.items[0].normalizedText)
        assertEquals(10_000L, tradFolded.items[0].firstAt)
        assertEquals(14_000L, tradFolded.items[0].lastAt)
        assertEquals(0, tradFolded.activeIndex)

        // 3. Spam burst within 12s window folds into single bubble with count & preserves firstAt/lastAt
        val raw =
            listOf(
                Dan(at = 27_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
                Dan(at = 27_300L, mode = 1, size = 25, color = 0xFF66CC, text = "画质太顶了"),
                Dan(at = 27_600L, mode = 1, size = 25, color = 0xFFFFFF, text = "  无限进步  "),
                Dan(at = 28_100L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
                Dan(at = 29_500L, mode = 1, size = 25, color = 0xFFFFFF, text = "GG   wp"),
                Dan(at = 30_200L, mode = 1, size = 25, color = 0xFFFFFF, text = "gg wp"),
                Dan(at = 31_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
                // Outside 12s window from 27_000L -> starts a fresh separate bubble
                Dan(at = 42_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
                Dan(at = 43_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "无限进步"),
            )

        // At t = 31_200L: first "无限进步" burst (27s..31s, count=4) is the most recently active bubble
        val foldedAt31 = foldDanmakuStream(raw, currentTimeMs = 31_200L, windowMs = 12_000L)
        assertEquals(4, foldedAt31.items.size)

        val firstBurst = foldedAt31.items[0]
        assertEquals("无限进步", firstBurst.text)
        assertEquals(4, firstBurst.count)
        assertEquals(27_000L, firstBurst.firstAt)
        assertEquals(31_000L, firstBurst.lastAt)

        val uniqueMsg = foldedAt31.items[1]
        assertEquals("画质太顶了", uniqueMsg.text)
        assertEquals(1, uniqueMsg.count)
        assertEquals(0xFF66CC, uniqueMsg.color)

        val caseFolded = foldedAt31.items[2]
        assertEquals(2, caseFolded.count)
        assertEquals(29_500L, caseFolded.firstAt)
        assertEquals(30_200L, caseFolded.lastAt)

        val secondBurst = foldedAt31.items[3]
        assertEquals("无限进步", secondBurst.text)
        assertEquals(2, secondBurst.count)
        assertEquals(42_000L, secondBurst.firstAt)
        assertEquals(43_000L, secondBurst.lastAt)

        // Active index tracks latest timestamp (31_000L in index 0 > 30_200L in index 2)
        assertEquals(0, foldedAt31.activeIndex)

        // At t = 42_500L: second burst is active
        val foldedAt42 = foldDanmakuStream(raw, currentTimeMs = 42_500L, windowMs = 12_000L)
        assertEquals(3, foldedAt42.activeIndex)

        // Before first danmaku -> activeIndex is -1
        val foldedEarly = foldDanmakuStream(raw, currentTimeMs = 10_000L, windowMs = 12_000L)
        assertEquals(-1, foldedEarly.activeIndex)

        // Empty list returns empty stream
        val empty = foldDanmakuStream(emptyList(), currentTimeMs = 5_000L)
        assertTrue(empty.items.isEmpty())
        assertEquals(-1, empty.activeIndex)
    }

    @Test
    fun scrubPreviewHorizontalBoundaryClamp() {
        val barW = 640f
        val trackStart = 89f
        val trackW = 458f
        val bubbleW = 74f
        val edgePad = 16f

        // Midpoint centers cleanly over drag anchor (89 + 229 - 37 = 281)
        val mid = computeScrubPreviewLeftX(0.5f, trackStart, trackW, bubbleW, barW, edgePad)
        assertEquals(281f, mid, 0.01f)

        // Left extreme (0f) clamps safely inside left edge even when track starts near 0
        val leftClamp = computeScrubPreviewLeftX(0f, 10f, 500f, bubbleW, barW, edgePad)
        assertEquals(edgePad, leftClamp, 0.01f)

        // Right extreme (1f) clamps safely inside right edge even when track ends near containerWidth
        val rightClamp = computeScrubPreviewLeftX(1f, 10f, 620f, bubbleW, barW, edgePad)
        assertEquals(barW - bubbleW - edgePad, rightClamp, 0.01f)

        // Out-of-range fractions (<0 or >1) clamp safely without NaN or overflow
        val under = computeScrubPreviewLeftX(-0.5f, 0f, 640f, bubbleW, barW, edgePad)
        val over = computeScrubPreviewLeftX(1.5f, 0f, 640f, bubbleW, barW, edgePad)
        assertEquals(edgePad, under, 0.01f)
        assertEquals(barW - bubbleW - edgePad, over, 0.01f)
    }

    @Test
    fun globalCinemaPrefsMergePreservesPerVideoState() {
        val embyVideoA =
            Prefs(
                pos = 123_456L,
                mode = "3D MVC",
                swap = true,
                aspect = 2,
                audio = "pid:4355",
                text = "pid:4608",
                delay = 0.5f,
                feather = 2,
                glow = 0.78f,
                glowEnabled = true,
                envDim = 0.45f,
                envTint = false,
                corner = 2,
                colorMap = 1,
                spatial = 2,
                size = 34f,
                dm = false,
                area = 0.5f,
            )
        val extracted =
            extractGlobalCinemaPrefs(
                embyVideoA,
                isBili = false,
                previousBiliArea = 0.40f,
                previousBiliDm = true,
            )
        assertTrue(extracted.glowEnabled)
        assertEquals(0.78f, extracted.glow, 0.001f)
        assertEquals(2, extracted.feather)
        assertEquals(0.45f, extracted.envDim, 0.001f)
        assertFalse(extracted.envTint)
        assertEquals(2, extracted.corner)
        assertEquals(0.40f, extracted.biliArea!!, 0.001f)
        assertEquals(true, extracted.biliDm)

        // Applying onto Video B (previously watched Emby episode) inherits Tier 3 look & atmosphere,
        // preserves Tier 2 (pos/audio/text), and resets ALL Tier 1 session fields (colorMap/delay/aspect/mode/swap/etc.).
        val videoB =
            Prefs(
                pos = 999_000L,
                mode = "HSBS",
                swap = true,
                aspect = 2,
                audio = "track-2",
                text = "sub-1",
                delay = -0.2f,
                colorMap = 0,
                autoCrop = 0,
                playSpeed = 1.5f,
            )
        val mergedB = applyGlobalCinemaPrefs(videoB, extracted, isBili = false)
        assertEquals(999_000L, mergedB.pos)
        assertEquals("track-2", mergedB.audio)
        assertEquals("sub-1", mergedB.text)
        assertEquals("2D", mergedB.mode)
        assertFalse(mergedB.swap)
        assertEquals(0, mergedB.aspect)
        assertEquals(0f, mergedB.delay, 0.001f)
        assertEquals(DEFAULT_COLOR_MAP_PREF, mergedB.colorMap)
        assertEquals(DEFAULT_AUTO_CROP_PREF, mergedB.autoCrop)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, mergedB.mvcAutoCrop)
        assertEquals(1.0f, mergedB.playSpeed, 0.001f)
        assertFalse("Emby must never inherit Bili dm=true", mergedB.dm)
        assertTrue(mergedB.glowEnabled)
        assertEquals(0.78f, mergedB.glow, 0.001f)
        assertEquals(2, mergedB.feather)
        assertEquals(0.45f, mergedB.envDim, 0.001f)
        assertFalse(mergedB.envTint)
        assertEquals(2, mergedB.corner)
        assertEquals(34f, mergedB.size, 0.001f)

        // Applying onto a Bili video preserves Bili's saved dm/area and inherits Tier 3 glow
        val biliDefault = Prefs(pos = 0L, dm = true, area = 0.35f)
        val mergedBili = applyGlobalCinemaPrefs(biliDefault, extracted, isBili = true)
        assertTrue(mergedBili.dm)
        assertEquals(0.40f, mergedBili.area, 0.001f)
        assertTrue(mergedBili.glowEnabled)
    }

    @Test
    fun aspectAwareTargetPlayerWindowSize() {
        // Standard 16:9 presets
        assertEquals(TargetWindowSize(1280, 720), computeTargetPlayerWindowSize(1280, 16f / 9f))
        assertEquals(TargetWindowSize(1600, 900), computeTargetPlayerWindowSize(1600, 16f / 9f))
        assertEquals(TargetWindowSize(2048, 1152), computeTargetPlayerWindowSize(2048, 16f / 9f))

        // 2.39:1 Cinemascope adapts height tightly to avoid tall dead letterbox bars
        val scope = computeTargetPlayerWindowSize(1600, 2.39f)
        assertEquals(1600, scope.widthDp)
        assertTrue("2.39:1 height should be ~669dp, was ${scope.heightDp}", scope.heightDp in 665..675)

        // 4:3 classic aspect ratio caps height near comfortable 16:9 theater height (~972dp) so bottom bar & icon stay in view
        val classic = computeTargetPlayerWindowSize(1600, 4f / 3f)
        assertEquals(1296, classic.widthDp)
        assertEquals(972, classic.heightDp)

        // 9:16 portrait video stays tightly fitted horizontally (506x900) with zero forced empty side bars!
        val portrait = computeTargetPlayerWindowSize(1600, 9f / 16f)
        assertEquals(506, portrait.widthDp)
        assertEquals(900, portrait.heightDp)

        // Dragged window with mismatched aspect triggers clean aspect snap so PICO bottom icon & controls hug video
        val drifted =
            evaluateDraggedPlayerWindow(
                actualWidthDp = 1800,
                actualHeightDp = 1100,
                fittedWidthDp = 1800f,
                fittedHeightDp = 753f,
                videoAspect = 2.39f,
                currentPreferredWidthDp = 1600,
            )
        assertTrue(drifted.preferredChanged)
        assertEquals(1800, drifted.newPreferredWidthDp)
        assertTrue(drifted.needsAspectSnap)

        val snug =
            evaluateDraggedPlayerWindow(
                actualWidthDp = 1800,
                actualHeightDp = 753,
                fittedWidthDp = 1800f,
                fittedHeightDp = 753f,
                videoAspect = 2.39f,
                currentPreferredWidthDp = 1800,
            )
        assertFalse(snug.preferredChanged)
        assertFalse(snug.needsAspectSnap)

        // Ambient glow halo expands height cleanly while staying inside [640..2700] x [360..1800]
        val glowed = computeTargetPlayerWindowSize(1600, 16f / 9f, glowMarginDp = 68f)
        assertEquals(1600, glowed.widthDp)
        assertTrue(glowed.heightDp in 950..970)
    }

    @Test
    fun embyVideoColorHintAndDecodedVuiHdrMerge() {
        // Real Emby《梦响年代》S01E01 MediaSource payload (HEVC Main10 HDR10, MKV omits EBML Colour element)
        val dreamSource =
            JSONObject(
                """{
                    "Id": "mediasource_71838",
                    "Container": "mkv",
                    "MediaStreams": [
                        {
                            "Type": "Video",
                            "Codec": "hevc",
                            "Profile": "Main 10",
                            "Width": 3840,
                            "Height": 2160,
                            "VideoRange": "HDR",
                            "VideoRangeType": "HDR10",
                            "ColorTransfer": "smpte2084",
                            "ColorSpace": "bt2020nc",
                            "ColorPrimaries": "bt2020",
                            "ColorRange": "tv"
                        }
                    ]
                }"""
            )
        val hint = parseEmbyVideoColorHint(dreamSource)
        assertNotNull(hint)
        assertEquals(MimeTypes.VIDEO_H265, hint!!.sampleMimeType)
        assertEquals(C.COLOR_TRANSFER_ST2084, hint.colorTransfer)
        assertEquals(C.COLOR_SPACE_BT2020, hint.colorSpace)
        assertEquals(C.COLOR_RANGE_LIMITED, hint.colorRange)

        // Frame 0 (before Media3 Format or MediaCodec VUI) already activates HDR10 + GPU Filmic Tone-Map
        val frame0 =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hvc1.2.4.L150.B0",
                formatColorSpace = Format.NO_VALUE,
                formatColorTransfer = Format.NO_VALUE,
                formatColorRange = Format.NO_VALUE,
                hint = hint,
            )
        assertTrue(frame0.isHdr)
        assertEquals(ShaderTransfer.PQ, frame0.effectiveTransfer)
        assertTrue(frame0.effectiveBt2020)
        assertEquals("HDR10 · BT.2020 PQ", frame0.displayLabel)
        val decision = resolveToneMapPipeline(frame0, ColorMappingMode.AUTO, isNativeSurface = false, isMvc3d = false)
        assertTrue(decision.useGpuToneMap)
        assertEquals("BT.2390 着色器 (硬件回落)", decision.pipelineLabel)

        // Local / WebDAV MKV with NO Emby hint and NO EBML Colour, discovered purely via MediaCodec SPS VUI
        val localHdr =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hev1.2.4.L150.B0",
                formatColorSpace = Format.NO_VALUE,
                formatColorTransfer = Format.NO_VALUE,
                formatColorRange = Format.NO_VALUE,
                decodedColorSpace = C.COLOR_SPACE_BT2020,
                decodedColorTransfer = C.COLOR_TRANSFER_ST2084,
                decodedColorRange = C.COLOR_RANGE_LIMITED,
                hint = null,
            )
        assertTrue(localHdr.isHdr)
        assertEquals("HDR10 · BT.2020 PQ", localHdr.displayLabel)

        // Standard SDR remains untouched (no GPU tone-map overhead)
        val sdr =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_H264,
                codecs = "avc1.640028",
                formatColorSpace = C.COLOR_SPACE_BT709,
                formatColorTransfer = C.COLOR_TRANSFER_SDR,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                decodedColorSpace = C.COLOR_SPACE_BT709,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                decodedColorRange = C.COLOR_RANGE_LIMITED,
                hint = null,
            )
        assertFalse(sdr.isHdr)
        assertFalse(resolveToneMapPipeline(sdr, ColorMappingMode.AUTO, false, false).useGpuToneMap)
    }

    @Test
    fun mvcAudioSyncActionClassifier() {
        // Post-track-switch audio packet +2.25s ahead of rendered video -> WAIT_FOR_VIDEO (no frame drops!)
        assertEquals(
            AudioSyncAction.WAIT_FOR_VIDEO,
            classifyAudioSyncAction(audioPtsUs = 12_250_000L, videoPtsUs = 10_000_000L),
        )
        // Stale packet >200ms behind video -> DROP_STALE
        assertEquals(
            AudioSyncAction.DROP_STALE,
            classifyAudioSyncAction(audioPtsUs = 9_500_000L, videoPtsUs = 10_000_000L),
        )
        // In-window audio packet -> PLAY immediately
        assertEquals(
            AudioSyncAction.PLAY,
            classifyAudioSyncAction(audioPtsUs = 10_050_000L, videoPtsUs = 10_000_000L),
        )
        // Uninitialized video PTS (-1) -> PLAY immediately on startup
        assertEquals(
            AudioSyncAction.PLAY,
            classifyAudioSyncAction(audioPtsUs = 1_000_000L, videoPtsUs = -1L),
        )
    }

    @Test
    fun dtsHdFramerMergesCoreAndXllAndDropsOrphanExtension() {
        val framer = DtsHdFramer()
        val emitted = mutableListOf<Pair<ByteArray, Long>>()

        val core1 = byteArrayOf(0x7F, 0xFE.toByte(), 0x80.toByte(), 0x01, 0x11, 0x22)
        val xll1 = byteArrayOf(0x64, 0x58, 0x20, 0x25, 0x33, 0x44, 0x55)
        val core2 = byteArrayOf(0x7F, 0xFE.toByte(), 0x80.toByte(), 0x01, 0x66, 0x77)
        val core3 = byteArrayOf(0x7F, 0xFE.toByte(), 0x80.toByte(), 0x01, 0x88.toByte(), 0x99.toByte())
        val xll3 = byteArrayOf(0x64, 0x58, 0x20, 0x25, 0xAA.toByte())

        // 1. Orphan leading XLL extension (e.g. immediately after seek/track switch) MUST be discarded
        framer.push(xll1, 1000L) { b, pts -> emitted.add(b to pts) }
        assertTrue("Orphan leading XLL must not be emitted", emitted.isEmpty())

        // 2. Core + XLL pair (Aquaman PID 0x1100 Blu-ray layout) merges into ONE access unit with zero latency
        framer.push(core1, 10_000L) { b, pts -> emitted.add(b to pts) }
        assertEquals(0, emitted.size)
        framer.push(xll1, 10_000L) { b, pts -> emitted.add(b to pts) }
        assertEquals(1, emitted.size)
        assertEquals(10_000L, emitted[0].second)
        assertEquals(core1.size + xll1.size, emitted[0].first.size)
        assertTrue(DtsHdFramer.isDtsCoreSync(emitted[0].first))
        assertEquals(0x64.toByte(), emitted[0].first[core1.size])

        // 3. Core-only frame followed by next Core flushes the previous Core cleanly
        framer.push(core2, 20_667L) { b, pts -> emitted.add(b to pts) }
        framer.push(core3, 31_333L) { b, pts -> emitted.add(b to pts) }
        assertEquals(2, emitted.size)
        assertEquals(20_667L, emitted[1].second)
        assertEquals(core2.size, emitted[1].first.size)

        // 4. Subsequent XLL closes frame 3 immediately
        framer.push(xll3, 31_333L) { b, pts -> emitted.add(b to pts) }
        assertEquals(3, emitted.size)
        assertEquals(31_333L, emitted[2].second)
        assertEquals(core3.size + xll3.size, emitted[2].first.size)
    }

    @Test
    fun playerAugmentOffsetsHugFittedVideoAndCropBlackBars() {
        // 1. Aquaman 1920x1080 Blu-ray with 140px top/bottom black bars -> 2.40:1 active aspect
        val cropFrac = 140f / 1080f
        val croppedAspect = effectiveVideoAspect(16f / 9f, aspectPreset = 0, stereoMode = "2D", cropTopFrac = cropFrac, cropBottomFrac = cropFrac)
        assertEquals(2.40f, croppedAspect, 0.01f)

        // Manual 2.39:1 preset on 16:9 computes ~12.8% vertical crop instead of vertical squish
        val manualCrop = computeManualVerticalCrop(16f / 9f, aspectPreset = 2)
        assertTrue("Expected ~0.128 crop, got $manualCrop", manualCrop in 0.124f..0.132f)
        // Already 2.39:1 source needs 0 extra crop
        assertEquals(0f, computeManualVerticalCrop(2.39f, aspectPreset = 2), 0.001f)

        // 2. Spatial Ambient Edge Glow extends freely in 3D space (computeGlowMarginDp == 0f so video
        // never shrinks), while computeGlowHaloMeters gives a lush ~43% outer aura; Augment offsets
        // still pull bottom bar & side wings inward tightly to fittedRect on letterboxed/custom windows!
        assertEquals(0f, computeGlowMarginDp(glowActive = true, glow = 0.72f), 0.001f)
        val haloM = computeGlowHaloMeters(widthMeter = 1.0f, heightMeter = 0.42f, glowActive = true, glow = 0.72f)
        assertTrue("3D optical halo should be ~0.18m per side, got $haloM", haloM in 0.16f..0.21f)
        val fitted = computeFittedVideoRect(windowW = 1280f, windowH = 720f, rawRatio = 2.39f, glowMargin = 0f)
        val offsets = computePlayerAugmentOffsets(windowW = 1280f, windowH = 720f, fittedRect = fitted)
        val expectedVertInset = (720f - fitted.height) * 0.5f
        val expectedHorizInset = (1280f - fitted.width) * 0.5f
        assertEquals(-expectedVertInset + 14f, offsets.bottomBarOffsetY, 0.01f)
        assertEquals(-expectedHorizInset + 12f, offsets.rightDrawerOffsetX, 0.01f)
        assertEquals(expectedHorizInset - 10f, offsets.leftWingOffsetX, 0.01f)
        assertEquals(
            "Compact 2.39:1 widescreen side wing holds 680dp reading floor",
            680f,
            offsets.sidePanelHeight,
            0.1f,
        )

        // 3. PGS bitmap cue remapping inside cropped 2.40:1 frame stays inside active bounds
        val pgs = computePgsCueRect(
            videoW = 1600f,
            videoH = 667f,
            bitmapW = 900,
            bitmapH = 120,
            cueSize = 900f / 1920f,
            cueBitmapHeight = 120f / 1080f,
            cuePosition = 510f / 1920f,
            cueLine = 820f / 1080f,
            userHeightFrac = 0.1f,
            cropTopFrac = cropFrac,
            cropBottomFrac = cropFrac,
        )
        assertTrue(pgs.y >= 0f && pgs.y + pgs.height <= 667f)
        assertTrue("Remapped PGS height preserves original physical height", pgs.height in 95f..105f)
    }

    @Test
    fun spatialAmbientFieldAndFourSidedBlackBarDetection() {
        // 1. 2D Spatial Ambient Field preserves distinct local colors (red left, cyan right, never muddy average!)
        val w = 32
        val h = 90
        val rgba = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                val isBar = y < 12 || y >= h - 12 // ~13.3% symmetric top/bottom black bars (2.40:1)
                if (isBar) {
                    rgba[idx] = 0; rgba[idx + 1] = 0; rgba[idx + 2] = 0; rgba[idx + 3] = 255.toByte()
                } else if (x < w / 2) {
                    // Bright crimson left half
                    rgba[idx] = 240.toByte(); rgba[idx + 1] = 20; rgba[idx + 2] = 30; rgba[idx + 3] = 255.toByte()
                } else {
                    // Vivid cyan right half
                    rgba[idx] = 20; rgba[idx + 1] = 220.toByte(); rgba[idx + 2] = 245.toByte(); rgba[idx + 3] = 255.toByte()
                }
            }
        }
        val bars = detectFrameBlackBarsFromRgba(rgba, w, h)
        assertNotNull(bars)
        assertEquals(0f, bars!!.left, 0.001f)
        assertTrue("Expected ~0.133 letterbox crop, got ${bars.top}", bars.top in 0.12f..0.15f)
        assertEquals(bars.top, bars.bottom, 0.001f)

        val field = extractAmbientFieldFromRgba(rgba, w, h, 0f, bars.top, 0f, bars.bottom)
        val leftCell = (7 * AmbientField.GRID_W + 1) * 3
        val rightCell = (7 * AmbientField.GRID_W + (AmbientField.GRID_W - 2)) * 3
        assertTrue("Left edge cell must preserve crimson red", field.rgb[leftCell] > 0.85f && field.rgb[leftCell + 2] < 0.2f)
        assertTrue("Right edge cell must preserve vivid cyan", field.rgb[rightCell + 2] > 0.85f && field.rgb[rightCell] < 0.2f)

        // Temporal smoother glides cleanly toward target without overshoot
        val smoother = AmbientFieldSmoother(tauSec = 0.24f)
        val step1 = smoother.step(field, 0.042f)
        assertTrue(step1.rgb[leftCell] in 0.50f..0.75f)
        val step2 = smoother.step(field, 1.0f)
        assertTrue(step2.rgb[leftCell] > 0.85f)

        // 2. Pillarbox (4:3 inside 16:9) detection + effectiveVideoAspect horizontal crop
        val pillar = ByteArray(w * h * 4)
        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                val isSideBar = x < 4 || x >= w - 4 // 12.5% left & right -> 4:3 active
                val v = if (isSideBar) 0 else 180
                pillar[idx] = v.toByte(); pillar[idx + 1] = v.toByte(); pillar[idx + 2] = v.toByte(); pillar[idx + 3] = 255.toByte()
            }
        }
        val pBars = detectFrameBlackBarsFromRgba(pillar, w, h)
        assertNotNull(pBars)
        assertEquals(0f, pBars!!.top, 0.001f)
        assertEquals(0.125f, pBars.left, 0.005f)
        val pAspect = effectiveVideoAspect(16f / 9f, 0, "2D", 0f, 0f, pBars.left, pBars.right)
        assertEquals(4f / 3f, pAspect, 0.02f)

        // 3. Dark fade frame returns null (preserves existing crop without flicker)
        val dark = ByteArray(w * h * 4) { 8 }
        assertNull(detectFrameBlackBarsFromRgba(dark, w, h))
    }

    @Test
    fun screenTapDedupeAndStereoDisparitySessionReset() {
        assertTrue(shouldAcceptScreenTap(nowMs = 1000L, lastAcceptedMs = 0L))
        assertFalse(shouldAcceptScreenTap(nowMs = 1050L, lastAcceptedMs = 1000L))
        assertFalse(shouldAcceptScreenTap(nowMs = 1239L, lastAcceptedMs = 1000L))
        assertTrue(shouldAcceptScreenTap(nowMs = 1240L, lastAcceptedMs = 1000L))
        assertTrue(shouldAcceptScreenTap(nowMs = 500L, lastAcceptedMs = 1000L))

        // Tier 1: stereoDisparity is session-only and ALWAYS resets to 0f on reopen (never persisted)
        val custom = Prefs(stereoDisparity = -0.10f, swap = true)
        val global = extractGlobalCinemaPrefs(custom)
        val applied = applyGlobalCinemaPrefs(Prefs(stereoDisparity = 0.12f), global)
        assertEquals(0f, applied.stereoDisparity, 0.0001f)
        assertFalse("Global prefs must not copy per-video eye swap", applied.swap)
        assertEquals(0f, sanitizePrefsForPersistence(custom).stereoDisparity, 0.0001f)

        // In-session clamping: unsafe large disparity values auto-reset to 0
        assertEquals(0f, sanitizeStereoDisparity(20f), 0.0001f)
        assertEquals(0f, sanitizeStereoDisparity(-5f), 0.0001f)
        assertEquals(0f, sanitizeStereoDisparity(Float.NaN), 0.0001f)
        assertEquals(0f, sanitizeStereoDisparity(0.004f), 0.0001f)
        assertEquals(MAX_SAFE_STEREO_DISPARITY, sanitizeStereoDisparity(0.30f), 0.0001f)
        assertEquals(-0.08f, sanitizeStereoDisparity(-0.08f), 0.0001f)
    }

    @Test
    fun embyEpisodeDetailResolvesParentSeriesWithSeasonAndFocusEpisode() {
        val srv = ServerSocket(0)
        val port = srv.localPort
        val worker =
            Thread {
                while (!srv.isClosed) runCatching {
                    val sock = srv.accept()
                    sock.use { s ->
                        val req = s.getInputStream().bufferedReader().readLine().orEmpty()
                        val path = req.split(" ").getOrNull(1).orEmpty()
                        val body =
                            when {
                                path.startsWith("/Users/u1/Items/ep11") ->
                                    """{"Id":"ep11","Name":"急转直下","Type":"Episode","SeriesId":"ser1","SeriesName":"我独自升级","SeasonId":"sea2","ParentIndexNumber":2,"IndexNumber":11}"""
                                path.startsWith("/Users/u1/Items/ser1") ->
                                    """{"Id":"ser1","Name":"我独自升级","Type":"Series","Overview":"暗影君王崛起","ProductionYear":2024,"ChildCount":2,"BackdropImageTags":["bd1"]}"""
                                path.startsWith("/Shows/ser1/Seasons") ->
                                    """{"Items":[{"Id":"sea1","Name":"第 1 季","IndexNumber":1},{"Id":"sea2","Name":"第 2 季","IndexNumber":2}]}"""
                                path.startsWith("/Shows/ser1/Episodes") ->
                                    """{"Items":[{"Id":"ep10","Name":"第十集","Type":"Episode","ParentIndexNumber":2,"IndexNumber":10,"UserData":{"PlaybackPositionTicks":0}},{"Id":"ep11","Name":"急转直下","Type":"Episode","ParentIndexNumber":2,"IndexNumber":11,"UserData":{"PlaybackPositionTicks":6000000000}}]}"""
                                else -> "{}"
                            }
                        val bytes = body.toByteArray()
                        val resp =
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(resp.toByteArray())
                        s.getOutputStream().write(bytes)
                        s.getOutputStream().flush()
                    }
                }
            }
        worker.isDaemon = true
        worker.start()
        try {
            val src = SourceInstance(Kind.EMBY, "Mock", "http://127.0.0.1:$port", "u", "tok", "u1", "emby-test")
            val page = Emby(src).detail(Entry(id = "ep11", name = "我独自升级 · S02E11 急转直下", itemType = "Episode", seriesId = "ser1"))
            assertEquals("ser1", page.hero?.id)
            assertEquals("Series", page.hero?.itemType)
            assertEquals("我独自升级", page.hero?.name)
            assertTrue("Series detail must carry full 1600px Series Backdrop", page.hero?.banner?.contains("/Items/ser1/Images/Backdrop/0") == true)
            assertEquals(2, page.seasons.size)
            assertEquals("sea2", page.selectedSeasonId)
            assertEquals("ep11", page.focusEpisodeId)
            assertEquals(2, page.sections.first().entries.size)
            assertEquals("ep11", page.sections.first().entries[1].id)
            assertEquals(600_000L, page.sections.first().entries[1].progress)
        } finally {
            runCatching { srv.close() }
        }
    }

    @Test
    fun stereoAutoDetectionAndNoSwapPersistence() {
        // 1. Persisted Prefs MUST strip ALL Tier 1 session overrides (mode, swap, stereoDisparity, etc.)
        //    and keep ONLY Tier 2 per-video state (pos, audio, text)
        val dirty =
            Prefs(
                pos = 123_000L,
                audio = "pid:4355",
                text = "pid:4608",
                mode = "3D MVC",
                swap = true,
                stereoDisparity = 12f,
            )
        val saved = sanitizePrefsForPersistence(dirty)
        assertFalse("Eye-swap must never be persisted", saved.swap)
        assertEquals("Manual 3D mode must never be persisted", "2D", saved.mode)
        assertEquals(0f, saved.stereoDisparity, 0.0001f)
        assertEquals(123_000L, saved.pos)
        assertEquals("pid:4355", saved.audio)
        assertEquals("pid:4608", saved.text)

        // 2. 3D Blu-ray MVC always trusts MPLS mvc_base_view_r_flag (swapEyes = false even if name mentions RL)
        val mvc = detectStereoOnOpen(isMvc3d = true, name = "Aquaman.3D.RL.iso")
        assertEquals("3D MVC", mvc.mode)
        assertFalse(mvc.swapEyes)
        assertFalse(mvc.autoRightFirst)

        // 3. Non-MVC 3D filename & container metadata detection (LR & RL)
        val hsbsLr = detectStereoOnOpen(isMvc3d = false, name = "Avatar.2009.1080p.Half-SBS.mkv")
        assertEquals("HSBS", hsbsLr.mode)
        assertFalse(hsbsLr.swapEyes)

        val fsbsRl = detectStereoOnOpen(isMvc3d = false, name = "Gravity.3D.Full-SBS.RL.mkv")
        assertEquals("FSBS", fsbsRl.mode)
        assertTrue(fsbsRl.swapEyes)
        assertTrue(fsbsRl.autoRightFirst)

        val houRl = detectStereoOnOpen(isMvc3d = false, name = "Demo.HTAB.Right-Left.mp4")
        assertEquals("HOU", houRl.mode)
        assertTrue(houRl.swapEyes)

        val containerFsbs =
            detectStereoOnOpen(
                isMvc3d = false,
                name = "SpatialSample.mkv",
                containerStereoMode = 2, // C.STEREO_MODE_LEFT_RIGHT
                videoWidth = 3840,
                videoHeight = 1080,
            )
        assertEquals("FSBS", containerFsbs.mode)
        assertFalse(containerFsbs.swapEyes)

        // 4. Normal 2D titles with 'rl' substrings ('World', 'Girl', 'URL') MUST NOT false-trigger 3D or swap
        val normal2d = detectStereoOnOpen(isMvc3d = false, name = "Jurassic World - Girl URL 4K HDR")
        assertEquals("2D", normal2d.mode)
        assertFalse(normal2d.swapEyes)
        assertFalse(normal2d.detectedFromMetadata)
    }

    @Test
    fun jellyfinAuthViewsLoginAndPlaybackRouting() {
        val srv = ServerSocket(0)
        val port = srv.localPort
        var sawMediaBrowserAuth = false
        val worker =
            Thread {
                repeat(2) {
                    val sock = srv.accept()
                    sock.use { s ->
                        val r = s.getInputStream().bufferedReader()
                        val reqLine = r.readLine().orEmpty()
                        val path = reqLine.split(" ").getOrNull(1).orEmpty()
                        var contentLen = 0
                        while (true) {
                            val line = r.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Authorization:", true) && line.contains("MediaBrowser")) {
                                sawMediaBrowserAuth = true
                            }
                            if (line.startsWith("Content-Length:", true)) {
                                contentLen = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val chars = CharArray(contentLen)
                            r.read(chars)
                        }
                        val body =
                            when {
                                path.startsWith("/Users/AuthenticateByName") ->
                                    """{"AccessToken":"jf-tok-123","User":{"Id":"jf-uid-99"}}"""
                                path.startsWith("/Users/jf-uid-99/Items/mv1") ->
                                    """{"Id":"mv1","Name":"海王","Type":"Movie","MediaSources":[{"Id":"mv1","Container":"ts","VideoType":"Iso","Path":"/media/Aquaman.3D.iso","Size":50603491328}]}"""
                                else -> "{}"
                            }
                        val bytes = body.toByteArray()
                        val resp =
                            "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().write(resp.toByteArray())
                        s.getOutputStream().write(bytes)
                        s.getOutputStream().flush()
                    }
                }
            }
        worker.isDaemon = true
        worker.start()
        try {
            val jf = connectJellyfin("My Jellyfin", "http://127.0.0.1:$port", "demo", "pw", "")
            assertEquals(Kind.JELLYFIN, jf.kind)
            assertTrue(jf.isMediaServer)
            assertTrue(jf.caps.search)
            assertTrue(jf.caps.serverProgress)
            assertEquals("jf-uid-99", jf.accountScope)
            assertTrue("Jellyfin login must send MediaBrowser Authorization header", sawMediaBrowserAuth)
            val headers = jf.auth()
            assertTrue(headers["Authorization"]?.contains("Token=\"jf-tok-123\"") == true)
            assertEquals("jf-tok-123", headers["X-Emby-Token"])

            // Views parser must drop non-video Jellyfin libraries (music, playlists) while keeping movies/tvshows
            val views =
                parseEmbyViews(
                    JSONObject(
                        """{"Items":[
                            {"Id":"v1","Name":"电视","CollectionType":"tvshows"},
                            {"Id":"v2","Name":"电影","CollectionType":"movies"},
                            {"Id":"v3","Name":"Playlists","CollectionType":"playlists"},
                            {"Id":"v4","Name":"音乐","CollectionType":"music"}
                        ]}"""
                    )
                )
            assertEquals(listOf("电影", "电视"), views.map { it.name })

            // ISO playback routes to /Items/{id}/Download and refreshPlaybackTarget supports Kind.JELLYFIN
            val target = Emby(jf).play(Entry("mv1", "海王", iso = true))
            assertTrue(target.url.contains("/Items/mv1/Download"))
            assertTrue(target.item.iso)
            var refreshedCalled = false
            refreshPlaybackTarget(
                current = target,
                embyFetcher = { src, item ->
                    refreshedCalled = (src.kind == Kind.JELLYFIN)
                    target
                },
            )
            assertTrue("refreshPlaybackTarget must refresh Jellyfin links", refreshedCalled)
        } finally {
            runCatching { srv.close() }
        }
    }

    @Test
    fun heroAtmosphereColorExtractionClampsToCinemaGamut() {
        // 1. Warm crimson artwork mixed with dark charcoal shadows retains rich warm crimson mood
        val warmSamples =
            List(12) { Rgb(0.14f, 0.14f, 0.15f) } +
                List(10) { Rgb(0.72f, 0.17f, 0.14f) } +
                List(4) { Rgb(0.02f, 0.02f, 0.02f) } // dead black ignored
        val warm = computeHeroAtmosphereRgb(warmSamples)
        assertNotNull("Warm crimson hero should yield a cinema wash color", warm)
        assertTrue("Warm tint must keep red dominant: $warm", warm!!.r > warm.g * 1.4f && warm.r > warm.b * 1.4f)
        assertTrue("Warm tint value must stay within velvety cinema ceiling", maxOf(warm.r, warm.g, warm.b) in 0.27f..0.45f)

        // 2. Cool ocean-teal artwork retains cool teal/blue-green hue
        val coolSamples = List(16) { Rgb(0.10f, 0.44f, 0.56f) } + List(6) { Rgb(0.18f, 0.24f, 0.28f) }
        val cool = computeHeroAtmosphereRgb(coolSamples)
        assertNotNull("Cool teal hero should yield a cinema wash color", cool)
        assertTrue("Cool tint must keep blue/green ahead of red: $cool", cool!!.b > cool.r && cool.g > cool.r)
        assertTrue("Cool tint value must stay restrained", maxOf(cool.r, cool.g, cool.b) in 0.27f..0.45f)

        // 3. Hyper-saturated neon magenta is clamped down to tasteful deep plum (zero garish glare)
        val neon = computeHeroAtmosphereRgb(List(20) { Rgb(1.0f, 0.0f, 1.0f) })
        assertNotNull(neon)
        val neonMax = maxOf(neon!!.r, neon.g, neon.b)
        val neonMin = minOf(neon.r, neon.g, neon.b)
        val neonSat = (neonMax - neonMin) / neonMax
        assertTrue("Neon value must be clamped <= 0.44f, got $neonMax", neonMax <= 0.445f)
        assertTrue("Neon saturation must be clamped <= 0.56f, got $neonSat", neonSat <= 0.565f)

        // 4. Monochrome grey, pure black, blown-out white, or empty -> null (pure neutral smoked glass)
        assertNull(computeHeroAtmosphereRgb(emptyList()))
        assertNull(computeHeroAtmosphereRgb(List(20) { Rgb(0.03f, 0.03f, 0.03f) }))
        assertNull(computeHeroAtmosphereRgb(List(20) { Rgb(0.95f, 0.96f, 0.95f) }))
        assertNull(computeHeroAtmosphereRgb(List(20) { Rgb(0.42f, 0.43f, 0.42f) }))
    }

    @Test
    fun cardCoverOverlaysKeepPostersAndContinueWatchingClean() {
        // 1. Movie / Series vertical poster wall -> 100% pure artwork (no format tags, no duration, no scrim)
        val moviePoster =
            resolveCardCoverOverlays(
                kind = Kind.JELLYFIN,
                isEmbyEpisodeCard = false,
                isBiliHistoryCard = false,
                hasSubtitle = true,
                durationMs = 8_596_000L,
                progressMs = 0L,
            )
        assertFalse(moviePoster.showFormatTags)
        assertFalse(moviePoster.showEpisodeBadge)
        assertFalse(moviePoster.showDurationBadge)
        assertFalse(moviePoster.showProgressBar)
        assertFalse(moviePoster.needsBottomScrim)

        // 2. Continue Watching card -> ONLY progress bar (+ scrim), zero format tags & zero duration box
        val continueWatching =
            resolveCardCoverOverlays(
                kind = Kind.EMBY,
                isEmbyEpisodeCard = false,
                isBiliHistoryCard = false,
                hasSubtitle = true,
                durationMs = 8_596_000L,
                progressMs = 2_400_000L,
            )
        assertFalse(continueWatching.showFormatTags)
        assertFalse(continueWatching.showDurationBadge)
        assertTrue(continueWatching.showProgressBar)
        assertTrue(continueWatching.needsBottomScrim)

        // 3. Series detail episode card -> keeps S01E01 badge + single-episode duration (+ optional progress)
        val seriesEpisode =
            resolveCardCoverOverlays(
                kind = Kind.EMBY,
                isEmbyEpisodeCard = true,
                isBiliHistoryCard = false,
                hasSubtitle = true,
                durationMs = 3_060_000L,
                progressMs = 0L,
            )
        assertFalse(seriesEpisode.showFormatTags)
        assertTrue(seriesEpisode.showEpisodeBadge)
        assertTrue(seriesEpisode.showDurationBadge)
        assertTrue(seriesEpisode.needsBottomScrim)

        // 4. Bilibili horizontal video card -> keeps duration badge (and history badge when applicable)
        val biliCard =
            resolveCardCoverOverlays(
                kind = Kind.BILI,
                isEmbyEpisodeCard = false,
                isBiliHistoryCard = false,
                hasSubtitle = true,
                durationMs = 764_000L,
                progressMs = 0L,
            )
        assertFalse(biliCard.showFormatTags)
        assertTrue(biliCard.showDurationBadge)
        assertTrue(biliCard.needsBottomScrim)
    }

    @Test
    fun spatialTimelineGeometryAndPinchReleaseJitterImmunity() {
        val geom =
            SpatialScrubGeometry(
                widthPx = 600,
                padPx = 24f,
                grabRadiusPx = 56f,
                cellStepPx = 20f,
            )
        assertTrue(geom.cellCount in 20..40)
        // Every cell center must resolve right back to its exact index (1:1 gaze hover <-> pinch target)
        for (i in 0..geom.cellCount) {
            val cx = geom.cellCenterX(i)
            assertEquals("Cell center mismatch at $i", i, geom.cellIndexAtX(cx))
            assertTrue(geom.cellLeftPx(i) <= geom.cellRightPx(i))
        }
        // Edge padding respected cleanly
        assertEquals(0f, geom.xToFraction(geom.padPx), 0.0001f)
        assertEquals(1f, geom.xToFraction(geom.padPx + geom.spanPx), 0.0001f)

        // 1. Thumb grab relative drag ignores jittery release coordinates
        val thumbStartX = geom.fractionToX(0.30f)
        val drag =
            ScrubInteraction(
                geometry = geom,
                downX = thumbStartX + 10f,
                downY = 44f,
                anchorFraction = 0.30f,
                touchSlopPx = 16f,
            )
        assertTrue("Down within grab radius must start thumb drag", drag.isThumbDrag)
        val moved = drag.onPointerMove(thumbStartX + 10f + geom.spanPx * 0.25f, 44f)
        assertNotNull(moved)
        assertEquals(0.55f, moved!!, 0.01f)
        // NaN move ignored
        assertNull(drag.onPointerMove(Float.NaN, 44f))
        // Release commits last held valid fraction (0.55f) without touching release-frame coords
        assertEquals(0.55f, drag.onPointerRelease()!!, 0.01f)

        // 2. Direct cell tap commits exact gazed cell, and cancels if finger drifts past touchSlop
        val tapX = geom.cellCenterX(geom.cellCount - 3)
        val goodTap = ScrubInteraction(geom, tapX, 40f, anchorFraction = 0.10f, touchSlopPx = 16f)
        assertFalse(goodTap.isThumbDrag)
        goodTap.onPointerMove(tapX + 6f, 44f) // within touchSlop
        assertTrue(goodTap.tapStillValid)
        assertEquals(geom.cellFraction(geom.cellCount - 3), goodTap.onPointerRelease()!!, 0.0001f)

        val cancelledTap = ScrubInteraction(geom, tapX, 40f, anchorFraction = 0.10f, touchSlopPx = 16f)
        cancelledTap.onPointerMove(tapX + 40f, 40f) // drifted past touchSlop
        assertFalse(cancelledTap.tapStillValid)
        assertNull(cancelledTap.onPointerRelease())

        // 3. Gaze-hold control bar auto-fade spec
        val activeSpec = resolveControlBarFadeSpec(idle = false, gazeActive = false)
        assertEquals(1f, activeSpec.alpha, 0.001f)
        assertFalse(activeSpec.collapseBounds)

        val heldByGaze = resolveControlBarFadeSpec(idle = true, gazeActive = true)
        assertEquals(1f, heldByGaze.alpha, 0.001f)
        assertEquals(0, heldByGaze.delayMillis)
        assertFalse(heldByGaze.collapseBounds)

        val fadedOut = resolveControlBarFadeSpec(idle = true, gazeActive = false)
        assertEquals(0f, fadedOut.alpha, 0.001f)
        assertTrue(fadedOut.delayMillis >= 1500)
        assertTrue(fadedOut.collapseBounds)
    }

    @Test
    fun playbackSpeedAndEpisodeQueueAndGlobalCinemaPrefs() {
        assertEquals(1.0f, sanitizePlaybackSpeed(Float.NaN), 0.001f)
        assertEquals(1.0f, sanitizePlaybackSpeed(0f), 0.001f)
        assertEquals(0.5f, sanitizePlaybackSpeed(0.2f), 0.001f)
        assertEquals(1.5f, sanitizePlaybackSpeed(1.5f), 0.001f)
        assertEquals(2.5f, sanitizePlaybackSpeed(4.0f), 0.001f)

        val src = SourceInstance(Kind.EMBY, "Home", "http://127.0.0.1:8096")
        val ep1 = Entry("ep1", "第 1 集", itemType = "Episode")
        val ep2 = Entry("ep2", "第 2 集", itemType = "Episode")
        val ep3 = Entry("ep3", "第 3 集", itemType = "Episode")
        val t1 = PlaybackTarget(src, ep1, "http://127.0.0.1:8096/v1", episodeQueue = listOf(ep1, ep2, ep3))
        assertEquals("ep2", t1.nextEpisode?.id)
        val t3 = PlaybackTarget(src, ep3, "http://127.0.0.1:8096/v3", episodeQueue = listOf(ep1, ep2, ep3))
        assertNull(t3.nextEpisode)

        val extracted = extractGlobalCinemaPrefs(Prefs(autoPlayNext = false, assRichRender = false))
        assertFalse(extracted.autoPlayNext)
        assertFalse(extracted.assRichRender)
        val applied = applyGlobalCinemaPrefs(Prefs(), extracted)
        assertFalse(applied.autoPlayNext)
        assertFalse(applied.assRichRender)
    }

    @Test
    fun embyExternalSubtitlesAndSidecarAssMatching() {
        val ms =
            JSONObject(
                """{
                    "Id": "ms_99",
                    "MediaStreams": [
                        {"Type": "Video", "Index": 0, "Codec": "hevc"},
                        {"Type": "Subtitle", "Index": 2, "Codec": "subrip", "IsExternal": false, "DisplayTitle": "内嵌中文"},
                        {"Type": "Subtitle", "Index": 3, "Codec": "ass", "IsExternal": true, "Language": "chi", "DisplayTitle": "简日双语特效 (ASS)", "IsDefault": true, "DeliveryUrl": "/Videos/item1/ms_99/Subtitles/3/0/Stream.ass"},
                        {"Type": "Subtitle", "Index": 4, "Codec": "subrip", "IsExternal": true, "Language": "eng", "Title": "English SRT", "IsForced": true}
                    ]
                }"""
            )
        val extSubs = parseEmbyExternalSubtitles("http://192.168.1.5:8096", "item1", ms)
        assertEquals(2, extSubs.size)
        assertEquals("http://192.168.1.5:8096/Videos/item1/ms_99/Subtitles/3/0/Stream.ass", extSubs[0].url)
        assertEquals("text/x-ssa", extSubs[0].mimeType)
        assertTrue(extSubs[0].isDefault)
        assertEquals("简日双语特效 (ASS)", extSubs[0].label)

        assertEquals("http://192.168.1.5:8096/Videos/item1/ms_99/Subtitles/4/Stream.srt", extSubs[1].url)
        assertEquals("application/x-subrip", extSubs[1].mimeType)
        assertTrue(extSubs[1].isForced)

        // File browser sidecar pairing must include .ass & .ssa alongside .srt & .vtt
        val page =
            files(
                listOf(
                    Entry("smb://nas/share/Anime.01.mkv", "Anime.01.mkv", size = 1000L),
                    Entry("smb://nas/share/Anime.01.chs.ass", "Anime.01.chs.ass", size = 50L),
                    Entry("smb://nas/share/Anime.01.srt", "Anime.01.srt", size = 20L),
                    Entry("smb://nas/share/Other.ass", "Other.ass", size = 20L),
                ),
                order = 0,
            )
        val entry = page.sections.first().entries.single()
        assertEquals(2, entry.subs.size)
        assertTrue(entry.subs.any { it.endsWith(".ass") })
        assertTrue(entry.subs.any { it.endsWith(".srt") })
        assertEquals("text/x-ssa", guessSubtitleMimeType("Anime.01.chs.ass"))
    }

    @Test
    fun subtitleCharsetDetectsAndTranscodesCjkLegacyEncodings() {
        val sampleZh = "1\n00:00:01,000 --> 00:00:04,000\n欢迎来到空间影院，杜比视界测试字幕！\n"
        // UTF-8 with BOM -> strips BOM cleanly
        val utf8Bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + sampleZh.toByteArray(Charsets.UTF_8)
        assertEquals(sampleZh, String(SubtitleCharset.transcodeToUtf8(utf8Bom), Charsets.UTF_8))

        // UTF-16LE with BOM
        val utf16Le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + sampleZh.toByteArray(Charsets.UTF_16LE)
        assertEquals("UTF-16LE", SubtitleCharset.detectCharsetName(utf16Le))
        assertEquals(sampleZh, String(SubtitleCharset.transcodeToUtf8(utf16Le), Charsets.UTF_8))

        // GB18030 / GBK Chinese subtitle
        val gbkBytes = sampleZh.toByteArray(java.nio.charset.Charset.forName("GB18030"))
        assertFalse(SubtitleCharset.isValidStrictUtf8(gbkBytes))
        assertEquals("GB18030", SubtitleCharset.detectCharsetName(gbkBytes))
        assertEquals(sampleZh, String(SubtitleCharset.transcodeToUtf8(gbkBytes), Charsets.UTF_8))

        // Shift_JIS Japanese anime subtitle
        val sampleJa = "1\n00:00:01,000 --> 00:00:04,000\nこんにちは、これはテスト字幕です！\n"
        val sjisBytes = sampleJa.toByteArray(java.nio.charset.Charset.forName("Shift_JIS"))
        assertEquals("Shift_JIS", SubtitleCharset.detectCharsetName(sjisBytes))
        assertEquals(sampleJa, String(SubtitleCharset.transcodeToUtf8(sjisBytes), Charsets.UTF_8))

        // EUC-KR Korean subtitle
        val sampleKo = "1\n00:00:01,000 --> 00:00:04,000\n안녕하세요 이것은 테스트 자막입니다\n"
        val euckrBytes = sampleKo.toByteArray(java.nio.charset.Charset.forName("EUC-KR"))
        assertEquals("EUC-KR", SubtitleCharset.detectCharsetName(euckrBytes))
        assertEquals(sampleKo, String(SubtitleCharset.transcodeToUtf8(euckrBytes), Charsets.UTF_8))
    }

    @Test
    fun pgsCueCacheRestoresActiveGraphicsSubtitleAfterSeek() {
        val cache = PgsCueCache(maxEntries = 4, defaultSpanMs = 6_000L)
        // Cue without bitmap doesn't pollute cache, verify lookup empty initially
        assertNull(cache.lookup(5_000L))
        // Simulate plain text pass-through
        val textCue = androidx.media3.common.text.Cue.Builder().setText("Hello").build()
        assertEquals(1, cache.onCues(listOf(textCue), 2_000L, 100L).size)
        cache.onSeekStarted(2_500L, 200L)
        assertTrue(cache.onCues(emptyList(), 2_500L, 250L).isEmpty())
    }

    @Test
    fun assDialogueConverterAndMkvEmbeddedFontScanner() {
        val rawLine = "Dialogue: 0:00:00.00,0:00:04.25,Default,,0,0,0,,{\\pos(960,120)}你好世界".toByteArray(Charsets.UTF_8)
        val parsed = AssDialogueConverter.convertMedia3MkvDialogue(rawLine, readOrder = 7)
        assertNotNull(parsed)
        assertEquals(4_250L, parsed!!.durationMs)
        assertEquals("7,0,Default,,0,0,0,,{\\pos(960,120)}你好世界", String(parsed.chunkBytes, Charsets.UTF_8))

        // Real MatroskaExtractor block where raw MKV payload already begins with ReadOrder,Layer,Style,...
        val rawMkvBlock = "Dialogue: 0:00:00.00,0:00:14.00,0,0,TopBanner,,0,0,0,,{\\an8}顶部横幅".toByteArray(Charsets.UTF_8)
        val parsedMkv = AssDialogueConverter.convertMedia3MkvDialogue(rawMkvBlock, readOrder = 3)
        assertNotNull(parsedMkv)
        assertEquals(14_000L, parsedMkv!!.durationMs)
        assertEquals("3,0,TopBanner,,0,0,0,,{\\an8}顶部横幅", String(parsedMkv.chunkBytes, Charsets.UTF_8))

        // Canonical parser extracts originalReadOrder & canonicalBody (including negative Layer)
        val canonicalMkv = AssDialogueConverter.parseMedia3MkvDialogue(rawMkvBlock)
        assertNotNull(canonicalMkv)
        assertEquals(14_000L, canonicalMkv!!.durationMs)
        assertEquals(0, canonicalMkv.originalReadOrder)
        assertEquals("0,TopBanner,,0,0,0,,{\\an8}顶部横幅", canonicalMkv.canonicalBody)

        val negativeLayerBlock = "Dialogue: 0:00:00.00,0:00:05.00,15,-1,Sign,,0,0,0,,背景标牌".toByteArray(Charsets.UTF_8)
        val canonicalNegLayer = AssDialogueConverter.parseMedia3MkvDialogue(negativeLayerBlock)
        assertNotNull(canonicalNegLayer)
        assertEquals(15, canonicalNegLayer!!.originalReadOrder)
        assertEquals("-1,Sign,,0,0,0,,背景标牌", canonicalNegLayer.canonicalBody)

        val canonicalSsa = AssDialogueConverter.parseMedia3MkvDialogue(rawLine)
        assertNotNull(canonicalSsa)
        assertNull(canonicalSsa!!.originalReadOrder)
        assertEquals("0,Default,,0,0,0,,{\\pos(960,120)}你好世界", canonicalSsa.canonicalBody)

        // Build a valid minimal Matroska binary: EBML header + Segment + Inline Attachments -> AttachedFile (TTF)
        fun ebmlSize(n: Int): ByteArray =
            if (n < 127) byteArrayOf((0x80 or n).toByte())
            else byteArrayOf((0x40 or (n ushr 8)).toByte(), (n and 0xFF).toByte())

        val fakeFont = ByteArray(256) { i -> (i and 0xFF).toByte() }
        val fileNameBytes = "FancyAnime.ttf".toByteArray(Charsets.UTF_8)
        val fileMimeBytes = "application/x-truetype-font".toByteArray(Charsets.UTF_8)
        val fnElem = byteArrayOf(0x46, 0x6E) + ebmlSize(fileNameBytes.size) + fileNameBytes
        val fmElem = byteArrayOf(0x46, 0x60) + ebmlSize(fileMimeBytes.size) + fileMimeBytes
        val fdElem = byteArrayOf(0x46, 0x5C) + ebmlSize(fakeFont.size) + fakeFont
        val attachedBody = fnElem + fmElem + fdElem
        val attachedElem = byteArrayOf(0x61, 0xA7.toByte()) + ebmlSize(attachedBody.size) + attachedBody
        val attachmentsElem =
            byteArrayOf(0x19, 0x41, 0xA4.toByte(), 0x69) + ebmlSize(attachedElem.size) + attachedElem
        val ebmlHeader = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x80.toByte())
        val segmentElem =
            byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67) + ebmlSize(attachmentsElem.size) + attachmentsElem
        val mkv = ebmlHeader + segmentElem

        val fonts =
            MkvFontScanner.extractFonts(mkv.size.toLong()) { off, buf, len ->
                val o = off.toInt()
                if (o >= mkv.size) 0
                else {
                    val take = minOf(len, mkv.size - o)
                    System.arraycopy(mkv, o, buf, 0, take)
                    take
                }
            }
        assertEquals(1, fonts.size)
        assertEquals("FancyAnime.ttf", fonts[0].fileName)
        assertEquals(256, fonts[0].data.size)
    }

    @Test
    fun seiFramePackingParserDetectsAvcAndHevc3dStereoAndEyeOrder() {
        // Construct H.264 Annex-B SEI (nalType=6), payloadType=45 (frame_packing_arrangement):
        // Bits: ue(0)='1', cancel_flag=0, arrType=3 (0000011 -> SBS), quincunx=0, content_interp=2 (000010 -> R-first)
        // Bitstream: 1 0 0000011 0 000010 00 = 10000001 (0x81), 10000010 (0x82), 00000000 (0x00)
        val avcSei =
            byteArrayOf(
                0x00, 0x00, 0x00, 0x01, // Annex-B start code
                0x06, // H.264 SEI NAL
                45, // payloadType = frame_packing_arrangement
                3, // payloadSize = 3 bytes
                0x81.toByte(), 0x82.toByte(), 0x00,
                0x80.toByte(), // RBSP trailing bits
            )
        val avcDetected =
            SeiStereoParser.detectFromAccessUnit(
                bytes = avcSei,
                offset = 0,
                length = avcSei.size,
                mimeType = "video/avc",
                videoWidth = 1920,
                videoHeight = 1080,
            )
        assertNotNull(avcDetected)
        assertEquals("HSBS", avcDetected!!.layout)
        assertTrue("content_interpretation_type=2 must flag rightFirst", avcDetected.rightFirst)

        // Construct HEVC 4-byte length-prefixed prefix SEI (nalType=39 -> header byte0 = 39<<1 = 0x4E, byte1 = 0x01)
        // Bits: ue(0)='1', cancel=0, arrType=4 (0000100 -> Top-Bottom), quincunx=0, content_interp=1 (000001 -> L-first)
        // Bitstream: 10000010 (0x82), 00000001 (0x01)
        val hevcPayload =
            byteArrayOf(
                0x4E, 0x01, // HEVC prefix SEI header
                45, // payloadType
                2, // payloadSize
                0x82.toByte(), 0x01,
                0x80.toByte(),
            )
        val hevcAu =
            byteArrayOf(0, 0, 0, hevcPayload.size.toByte()) + hevcPayload
        val hevcDetected =
            SeiStereoParser.detectFromAccessUnit(
                bytes = hevcAu,
                offset = 0,
                length = hevcAu.size,
                mimeType = "video/hevc",
                videoWidth = 1920,
                videoHeight = 2160,
            )
        assertNotNull(hevcDetected)
        assertEquals("FOU", hevcDetected!!.layout)
        assertFalse(hevcDetected.rightFirst)

        // Feed into detectStereoOnOpen and verify SEI overrides ambiguous filename without persisting swap
        val opened =
            detectStereoOnOpen(
                isMvc3d = false,
                name = "Untitled_Camera_Clip.mp4",
                seiLayout = avcDetected.layout,
                seiRightFirst = avcDetected.rightFirst,
            )
        assertEquals("HSBS", opened.mode)
        assertTrue(opened.swapEyes)
        assertTrue(opened.autoRightFirst)
    }

    @Test
    fun smbUrlBuildingParsingAndCredentials() {
        val rootUrl = buildSmbRootUrl("192.168.1.20:445", "Media", "4K Movies/蓝光原盘")
        assertTrue(rootUrl.startsWith("smb://192.168.1.20/Media/"))
        assertTrue(rootUrl.endsWith("/"))
        val parsed = parseSmbUrl(rootUrl)
        assertEquals("192.168.1.20", parsed.host)
        assertEquals(445, parsed.port)
        assertEquals("Media", parsed.share)
        assertEquals("4K Movies/蓝光原盘", parsed.path)
        assertEquals("4K Movies\\蓝光原盘", parsed.smbPath)

        val domainCred = parseSmbCredentials("WORKGROUP\\alice", "s3cr3t")
        assertEquals("WORKGROUP", domainCred.domain)
        assertEquals("alice", domainCred.username)
        assertEquals("s3cr3t", domainCred.password)

        val guestCred = parseSmbCredentials("", "")
        assertEquals("", guestCred.username)

        val smbSrc = SourceInstance(Kind.SMB, "NAS", rootUrl, "alice", "pw")
        assertTrue(smbSrc.caps.files)
        assertFalse(smbSrc.isMediaServer)
    }

    @Test
    fun nasSystemFileFilteringInFilesListing() {
        val raw =
            listOf(
                Entry("1", "#recycle", folder = true),
                Entry("2", "@eaDir", folder = true),
                Entry("3", "\$RECYCLE.BIN", folder = true),
                Entry("4", "System Volume Information", folder = true),
                Entry("5", ".DS_Store", folder = false),
                Entry("6", "._Vinland.mkv", folder = false),
                Entry("7", "Thumbs.db", folder = false),
                Entry("8", "Anime", folder = true),
                Entry("9", "Vinland Saga S01E01.mkv", folder = false, size = 1_800_000_000L),
                Entry("10", "Vinland Saga S01E01.default.ass", folder = false, size = 40_000L),
            )
        val entries = files(raw, order = 0).sections.first().entries
        assertEquals(listOf("Anime", "Vinland Saga S01E01.mkv"), entries.map { it.name })
        assertEquals(listOf("10"), entries[1].subs)
        assertTrue(isHiddenSystemEntry("@eaDir"))
        assertTrue(isHiddenSystemEntry("#recycle"))
        assertFalse(isHiddenSystemEntry("八仙！ (2026)"))
    }

    @Test
    fun sidecarSubtitleAutoSelectionAndLanguageInference() {
        assertEquals("zh", inferSubtitleLanguage("Movie.chs.ass"))
        assertEquals("zh", inferSubtitleLanguage("剧集.简体中文字幕.srt"))
        assertEquals("en", inferSubtitleLanguage("Movie.eng.srt"))
        assertEquals("ja", inferSubtitleLanguage("Anime.jpn.ass"))
        assertNull(inferSubtitleLanguage("Vinland Saga S01E01.default.ass"))

        val subs =
            listOf(
                "http://127.0.0.1:15244/dav/Movie.eng.srt",
                "http://127.0.0.1:15244/dav/Movie.chs.ass",
                "http://127.0.0.1:15244/dav/Movie.forced.srt",
            )
        assertEquals(1, selectPrimarySidecarIndex(subs))

        val defaultWins =
            listOf(
                "smb://127.0.0.1/media/Ep01.chs.srt",
                "smb://127.0.0.1/media/Ep01.default.ass",
            )
        assertEquals(1, selectPrimarySidecarIndex(defaultWins))
    }

    @Test
    fun smbBlockCacheLruSpanningAndSequentialPrefetch() {
        val totalSize = 64 * 1024L // 16 blocks of 4 KiB
        val backing = ByteArray(totalSize.toInt()) { (it * 31 + 7).toByte() }
        val cache = SmbBlockCache(blockSize = 4096, maxSlots = 4, prefetchBlocks = 2)
        var fetchCalls = 0
        val prefetched = ArrayList<Long>()

        val fetch: (Long, Long, Int) -> ByteArray = { _, start, len ->
            fetchCalls++
            backing.copyOfRange(start.toInt(), (start + len).toInt())
        }

        // 1. Spanning read across block 0 and block 1
        val out = ByteArray(5000)
        val n1 = cache.readRange(1000L, totalSize, out, out.size, fetch)
        assertEquals(5000, n1)
        assertArrayEquals(backing.copyOfRange(1000, 6000), out)
        assertEquals(2, fetchCalls)

        // 2. Random jump to block 10 and back to block 0 -> block 0 stays hot in 4-slot LRU!
        val jump = ByteArray(256)
        assertEquals(256, cache.readRange(10L * 4096L, totalSize, jump, 256, fetch))
        assertEquals(3, fetchCalls)
        val again = ByteArray(512)
        assertEquals(512, cache.readRange(1024L, totalSize, again, 512, fetch))
        assertEquals(3, fetchCalls) // 0 extra fetches on hot block 0!
        assertArrayEquals(backing.copyOfRange(1024, 1536), again)

        // 3. Sequential reads (block 1 -> block 2) trigger prefetch of blocks 3 & 4
        val seq = ByteArray(4096)
        cache.readRange(1L * 4096L, totalSize, seq, 4096, fetch) { idx, start, len, fut ->
            prefetched.add(idx)
            cache.completeInFlight(idx, fut, fetch(idx, start, len))
        }
        cache.readRange(2L * 4096L, totalSize, seq, 4096, fetch) { idx, start, len, fut ->
            prefetched.add(idx)
            cache.completeInFlight(idx, fut, fetch(idx, start, len))
        }
        assertTrue("Sequential read must prefetch look-ahead blocks 3 & 4", 3L in prefetched && 4L in prefetched)
        assertTrue("Hit rate must be positive after hot reads", cache.hitRate() > 0f)

        // 4. Eviction respects maxSlots=4
        for (b in 6L..12L) {
            cache.readRange(b * 4096L, totalSize, jump, 16, fetch)
        }
        assertTrue("Cache must stay bounded by maxSlots=4", cache.cachedBlockCount() <= 4)
    }

    @Test
    fun pureBlackCinemaTransitionEasingDomeRgbaAndGlobalPrefsCompat() {
        // 1. Environment mode resolution
        assertEquals(CinemaEnvMode.PASSTHROUGH, resolveCinemaEnvMode(pureBlack = false, envDim = 0f))
        assertEquals(CinemaEnvMode.DIMMED, resolveCinemaEnvMode(pureBlack = false, envDim = 0.55f))
        assertEquals(CinemaEnvMode.PURE_BLACK, resolveCinemaEnvMode(pureBlack = true, envDim = 0f))
        assertEquals(CinemaEnvMode.PURE_BLACK, resolveCinemaEnvMode(pureBlack = true, envDim = 0.70f))

        // 2. C2 quintic curtain easing endpoints, monotonicity, and midpoint symmetry
        assertEquals(0f, cinemaCurtainEase(-0.2f), 1e-6f)
        assertEquals(0f, cinemaCurtainEase(0f), 1e-6f)
        assertEquals(0.5f, cinemaCurtainEase(0.5f), 1e-6f)
        assertEquals(1f, cinemaCurtainEase(1f), 1e-6f)
        assertEquals(1f, cinemaCurtainEase(1.4f), 1e-6f)
        var prev = -1f
        for (i in 0..20) {
            val t = i / 20f
            val e = cinemaCurtainEase(t)
            assertTrue("Curtain ease must be monotonically non-decreasing at t=$t", e >= prev)
            assertEquals("Curtain ease must be odd-symmetric around 0.5", 1f, e + cinemaCurtainEase(1f - t), 1e-5f)
            prev = e
        }
        assertEquals(0f, cinemaPerceptualDomeAlpha(0f), 1e-6f)
        assertEquals(1f, cinemaPerceptualDomeAlpha(1f), 1e-6f)
        assertTrue("Perceptual mid-alpha must compensate linear blending (>0.65 at 0.5)", cinemaPerceptualDomeAlpha(0.5f) > 0.65f)

        // 3. Smooth duration scaling for full & interrupted directional transitions
        val enterFullMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PASSTHROUGH, CinemaEnvMode.PURE_BLACK, 0f, 1f)
        val enterFromDimMs = computeCurtainTransitionDurationMs(CinemaEnvMode.DIMMED, CinemaEnvMode.PURE_BLACK, 0.6f, 1f)
        val exitFullMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PURE_BLACK, CinemaEnvMode.PASSTHROUGH, 1f, 0f)
        val exitToDimMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PURE_BLACK, CinemaEnvMode.DIMMED, 1f, 0.6f)
        assertTrue("Entering pure black from passthrough should feel cinematic (~760ms), got $enterFullMs", enterFullMs in 700L..780L)
        assertTrue("Entering pure black from dimmed should be shorter (~580ms), got $enterFromDimMs", enterFromDimMs in 540L..620L && enterFromDimMs < enterFullMs)
        assertTrue("Exiting pure black to passthrough should sweep smoothly (~680ms), got $exitFullMs", exitFullMs in 640L..700L)
        assertTrue("Exiting pure black to dimmed should sweep smoothly (~540ms), got $exitToDimMs", exitToDimMs in 500L..560L)

        // 4. Dome RGBA converges smoothly to exact #000000 alpha=1.0 at pureBlackBlend=1.0, while keeping Mixed <= 0.92
        val mixedRgba = computeEnvironmentDomeRgba(Rgb(0.8f, 0.4f, 0.2f), dim = 0.95f, tint = true, pureBlackBlend = 0f)
        assertEquals(0.92f, mixedRgba[3], 1e-5f)
        assertTrue("Mixed tint should retain warm red bias", mixedRgba[0] > 0.05f)

        val midRgba = computeEnvironmentDomeRgba(Rgb(0.8f, 0.4f, 0.2f), dim = 0.96f, tint = true, pureBlackBlend = 0.5f)
        assertEquals(0.96f, midRgba[3], 1e-5f)
        assertTrue("Mid pureBlackBlend should attenuate tint halfway toward black", midRgba[0] < mixedRgba[0])

        val pureBlackRgba = computeEnvironmentDomeRgba(Rgb(0.8f, 0.4f, 0.2f), dim = 1.0f, tint = true, pureBlackBlend = 1.0f)
        assertEquals(0f, pureBlackRgba[0], 1e-6f)
        assertEquals(0f, pureBlackRgba[1], 1e-6f)
        assertEquals(0f, pureBlackRgba[2], 1e-6f)
        assertEquals(1f, pureBlackRgba[3], 1e-6f)

        // 5. GlobalCinemaPrefs round-trip & backward-compatible Gson deserialization from v1.0.19 JSON
        val pref = Prefs(pureBlack = true, pureBlackHideHands = true, envDim = 0.65f, envTint = false)
        val extracted = extractGlobalCinemaPrefs(pref)
        assertTrue(extracted.pureBlack)
        assertTrue(extracted.pureBlackHideHands)
        val applied = applyGlobalCinemaPrefs(Prefs(), extracted)
        assertTrue(applied.pureBlack)
        assertTrue(applied.pureBlackHideHands)
        assertEquals(0.65f, applied.envDim, 1e-5f)

        val legacyJson = """{"envDim":0.45,"envTint":true,"corner":1}"""
        val legacy = com.google.gson.Gson().fromJson(legacyJson, GlobalCinemaPrefs::class.java)
        assertFalse("Legacy prefs must default pureBlack to false", legacy.pureBlack)
        assertFalse("Legacy prefs must default pureBlackHideHands to false (hands visible)", legacy.pureBlackHideHands)

        // 6. Diagnostic string & single-stage opaque pure-black seal predicate
        assertTrue(formatCinemaEnvDiag(Prefs(pureBlack = true, pureBlackHideHands = false), ActiveStageKind.FULL).contains("手部显示"))
        assertTrue(formatCinemaEnvDiag(Prefs(pureBlack = true, pureBlackHideHands = true), ActiveStageKind.FULL).contains("手部隐藏"))
        assertTrue(formatCinemaEnvDiag(Prefs(pureBlack = false, envDim = 0.6f), ActiveStageKind.MIXED).contains("60%"))
        assertTrue(formatCinemaEnvDiag(Prefs(pureBlack = false, envDim = 0f), ActiveStageKind.NONE).contains("透视"))
        assertFalse(shouldSealPureBlackVoidDome(active = true, dim = 0.90f, pureBlackBlend = 0f))
        assertFalse(shouldSealPureBlackVoidDome(active = true, dim = 0.98f, pureBlackBlend = 0.98f))
        assertTrue(shouldSealPureBlackVoidDome(active = true, dim = 1.0f, pureBlackBlend = 1.0f))
        assertFalse(shouldSealPureBlackVoidDome(active = false, dim = 1.0f, pureBlackBlend = 1.0f))
    }

    @Test
    fun playbackTargetPrevAndNextEpisodeSymmetricNavigation() {
        val src = SourceInstance(Kind.EMBY, "Emby", "http://127.0.0.1:8096", "u", "t")
        val ep1 = Entry("ep1", "第 1 集")
        val ep2 = Entry("ep2", "第 2 集")
        val ep3 = Entry("ep3", "第 3 集")
        val queue = listOf(ep1, ep2, ep3)

        val t1 = PlaybackTarget(src, ep1, "http://127.0.0.1/1", episodeQueue = queue)
        assertNull(t1.prevEpisode)
        assertEquals("ep2", t1.nextEpisode?.id)

        val t2 = PlaybackTarget(src, ep2, "http://127.0.0.1/2", episodeQueue = queue)
        assertEquals("ep1", t2.prevEpisode?.id)
        assertEquals("ep3", t2.nextEpisode?.id)

        val t3 = PlaybackTarget(src, ep3, "http://127.0.0.1/3", episodeQueue = queue)
        assertEquals("ep2", t3.prevEpisode?.id)
        assertNull(t3.nextEpisode)

        val movie = PlaybackTarget(src, ep1, "http://127.0.0.1/m", episodeQueue = listOf(ep1))
        assertNull(movie.prevEpisode)
        assertNull(movie.nextEpisode)
    }

    @Test
    fun threeTierPersistenceMatrixDirtyLegacyJsonAndCarrySpeed() {
        val gson = com.google.gson.Gson()

        // 1. Fresh defaults satisfy Tier 1 defaults
        val fresh = Prefs()
        assertEquals(DEFAULT_COLOR_MAP_PREF, fresh.colorMap)
        assertEquals(ColorMappingMode.PASSTHROUGH.prefValue, fresh.colorMap)
        assertEquals(DEFAULT_AUTO_CROP_PREF, fresh.autoCrop)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, fresh.mvcAutoCrop)
        assertEquals(0, fresh.aspect)
        assertEquals("2D", fresh.mode)
        assertFalse(fresh.swap)
        assertEquals(0f, fresh.stereoDisparity, 1e-6f)
        assertEquals(0f, fresh.delay, 1e-6f)
        assertEquals(1.0f, fresh.playSpeed, 1e-6f)
        assertFalse(fresh.native)

        // 2. Simulate dirty v1.0.26 persisted JSON for BOTH global.cinema.prefs AND per-video t.key
        //    containing non-default values for EVERY Tier 1 field alongside real Tier 2 & Tier 3 data.
        val dirtyV1026GlobalJson =
            """{
                "colorMap": 0,
                "colorMapDefaultVersion": 2,
                "autoCrop": 0,
                "autoCropDefaultVersion": 2,
                "mvcAutoCrop": 1,
                "aspect": 2,
                "mode": "HSBS",
                "swap": true,
                "stereoDisparity": 0.12,
                "delay": 1.5,
                "playSpeed": 1.5,
                "native": true,
                "pureBlack": true,
                "pureBlackHideHands": true,
                "envDim": 0.55,
                "envTint": false,
                "feather": 2,
                "glowEnabled": true,
                "glow": 0.78,
                "corner": 2,
                "spatial": 3,
                "autoPlayNext": false,
                "size": 36.0,
                "color": 1,
                "outline": false,
                "bg": true,
                "height": 0.25,
                "dim": 0.85,
                "depth": 18.0,
                "opacity": 0.8,
                "assRichRender": false,
                "dmMode": 2,
                "dmScale": 1.25,
                "dmAlpha": 0.5,
                "speed": 1.5,
                "dmDim": 0.6,
                "biliArea": 0.45,
                "biliDm": false
            }"""

        val dirtyV1026PerVideoAJson =
            """{
                "pos": 543210,
                "audio": "track-jpn",
                "text": "sub-chs",
                "colorMap": 1,
                "colorMapDefaultVersion": 2,
                "autoCrop": 0,
                "autoCropDefaultVersion": 2,
                "mvcAutoCrop": 1,
                "aspect": 2,
                "mode": "HSBS",
                "swap": true,
                "stereoDisparity": 0.12,
                "delay": 1.5,
                "playSpeed": 1.75,
                "native": true,
                "pureBlack": false,
                "feather": 0,
                "dm": true,
                "area": 0.9
            }"""

        val parsedGlobal = sanitizeGlobalCinemaPrefs(gson.fromJson(dirtyV1026GlobalJson, GlobalCinemaPrefs::class.java))
        val serializedGlobalJson = gson.toJson(parsedGlobal)
        // Re-serialized global.cinema.prefs MUST NOT contain ANY Tier 1 keys (zero residue!)
        for (forbiddenKey in listOf(
            "\"colorMap\"",
            "\"autoCrop\"",
            "\"mvcAutoCrop\"",
            "\"aspect\"",
            "\"mode\"",
            "\"swap\"",
            "\"stereoDisparity\"",
            "\"delay\"",
            "\"playSpeed\"",
            "\"native\"",
        )) {
            assertFalse(
                "GlobalCinemaPrefs JSON must never serialize Tier 1 key $forbiddenKey: $serializedGlobalJson",
                serializedGlobalJson.contains(forbiddenKey),
            )
        }

        // Vault.read() equivalent (`resolveOpenedVideoPrefs`) on 2D Emby video A with dirty legacy JSON:
        val savedVideoA = gson.fromJson(dirtyV1026PerVideoAJson, PersistedVideoPrefs::class.java)
        val detected2d = detectStereoOnOpen(isMvc3d = false, name = "Dune.Part.Two.4K.HDR10.mkv")
        val openedA =
            resolveOpenedVideoPrefs(
                savedVideo = savedVideoA,
                global = parsedGlobal,
                isBili = false,
                defaultPos = 0L,
                detectedStereo = detected2d,
            )

        // Verify ALL 9 Tier 1 items are 100% reset / auto-detected
        assertEquals(DEFAULT_COLOR_MAP_PREF, openedA.colorMap)
        assertEquals(DEFAULT_AUTO_CROP_PREF, openedA.autoCrop)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, openedA.mvcAutoCrop)
        assertEquals(0, openedA.aspect)
        assertEquals("2D", openedA.mode)
        assertFalse(openedA.swap)
        assertEquals(0f, openedA.stereoDisparity, 1e-6f)
        assertEquals(0f, openedA.delay, 1e-6f)
        assertEquals(1.0f, openedA.playSpeed, 1e-6f)
        assertFalse(openedA.native)

        // Verify Tier 2 per-video state (pos/audio/text) preserved cleanly for Video A
        assertEquals(543_210L, openedA.pos)
        assertEquals("track-jpn", openedA.audio)
        assertEquals("sub-chs", openedA.text)

        // Verify ALL Tier 3 global preferences preserved across dirty legacy JSON
        assertTrue(openedA.pureBlack)
        assertTrue(openedA.pureBlackHideHands)
        assertEquals(0.55f, openedA.envDim, 1e-5f)
        assertFalse(openedA.envTint)
        assertEquals(2, openedA.feather)
        assertTrue(openedA.glowEnabled)
        assertEquals(0.78f, openedA.glow, 1e-5f)
        assertEquals(2, openedA.corner)
        assertEquals(3, openedA.spatial)
        assertFalse(openedA.autoPlayNext)
        assertEquals(36f, openedA.size, 1e-5f)
        assertEquals(1, openedA.color)
        assertFalse(openedA.outline)
        assertTrue(openedA.bg)
        assertEquals(0.25f, openedA.height, 1e-5f)
        assertEquals(0.85f, openedA.dim, 1e-5f)
        assertEquals(18f, openedA.depth, 1e-5f)
        assertEquals(0.80f, openedA.opacity, 1e-5f)
        assertFalse(openedA.assRichRender)
        assertEquals(2, openedA.dmMode)
        assertEquals(1.25f, openedA.dmScale, 1e-5f)
        assertEquals(0.50f, openedA.dmAlpha, 1e-5f)
        assertEquals(1.50f, openedA.speed, 1e-5f)
        assertEquals(0.60f, openedA.dmDim, 1e-5f)
        assertFalse("Non-Bili source MUST keep dm=false regardless of dirty legacy JSON", openedA.dm)

        // 3. Direct call to applyGlobalCinemaPrefs with dirty base ALSO 100% resets all Tier 1 fields
        val dirtyBase =
            Prefs(
                pos = 77_000L,
                audio = "eng",
                text = "off",
                colorMap = 0,
                autoCrop = 0,
                mvcAutoCrop = 1,
                aspect = 2,
                mode = "FOU",
                swap = true,
                stereoDisparity = 0.14f,
                delay = -2.2f,
                playSpeed = 2.0f,
                native = true,
            )
        val appliedDirect = applyGlobalCinemaPrefs(dirtyBase, parsedGlobal, isBili = false)
        assertEquals(77_000L, appliedDirect.pos)
        assertEquals("eng", appliedDirect.audio)
        assertEquals("off", appliedDirect.text)
        assertEquals(DEFAULT_COLOR_MAP_PREF, appliedDirect.colorMap)
        assertEquals(DEFAULT_AUTO_CROP_PREF, appliedDirect.autoCrop)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, appliedDirect.mvcAutoCrop)
        assertEquals(0, appliedDirect.aspect)
        assertEquals("2D", appliedDirect.mode)
        assertFalse(appliedDirect.swap)
        assertEquals(0f, appliedDirect.stereoDisparity, 1e-6f)
        assertEquals(0f, appliedDirect.delay, 1e-6f)
        assertEquals(1.0f, appliedDirect.playSpeed, 1e-6f)
        assertFalse(appliedDirect.native)

        // 4. sanitizePrefsForPersistence & extractPersistedVideoPrefs strip ALL Tier 1 fields (and emit minimal Tier 2 JSON)
        val sanitized = sanitizePrefsForPersistence(dirtyBase)
        assertEquals(77_000L, sanitized.pos)
        assertEquals("eng", sanitized.audio)
        assertEquals("off", sanitized.text)
        assertEquals(DEFAULT_COLOR_MAP_PREF, sanitized.colorMap)
        assertEquals(DEFAULT_AUTO_CROP_PREF, sanitized.autoCrop)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, sanitized.mvcAutoCrop)
        assertEquals(0, sanitized.aspect)
        assertEquals("2D", sanitized.mode)
        assertFalse(sanitized.swap)
        assertEquals(0f, sanitized.stereoDisparity, 1e-6f)
        assertEquals(0f, sanitized.delay, 1e-6f)
        assertEquals(1.0f, sanitized.playSpeed, 1e-6f)
        assertFalse(sanitized.native)

        val videoDiskJson = gson.toJson(extractPersistedVideoPrefs(sanitized))
        val diskObj = JSONObject(videoDiskJson)
        assertEquals(setOf("pos", "audio", "text"), diskObj.keys().asSequence().toSet())
        assertEquals(77_000L, diskObj.getLong("pos"))
        assertEquals("eng", diskObj.getString("audio"))
        assertEquals("off", diskObj.getString("text"))

        // 5. Tier 2 isolation: Video B has its own pos/audio/text and unseen Video C uses defaultPos without contamination from A
        val savedVideoB = PersistedVideoPrefs(pos = 910_000L, audio = "pid:4352", text = "pid:4609")
        val detectedMvc = detectStereoOnOpen(isMvc3d = true, name = "Aquaman.3D.iso")
        val openedB =
            resolveOpenedVideoPrefs(
                savedVideo = savedVideoB,
                global = parsedGlobal,
                isBili = false,
                defaultPos = 0L,
                detectedStereo = detectedMvc,
            )
        assertEquals(910_000L, openedB.pos)
        assertEquals("pid:4352", openedB.audio)
        assertEquals("pid:4609", openedB.text)
        assertEquals("3D MVC", openedB.mode)
        assertFalse(openedB.swap)
        assertEquals(DEFAULT_MVC_AUTO_CROP_PREF, openedB.mvcAutoCrop)
        assertTrue(openedB.pureBlack)

        val detectedRl = detectStereoOnOpen(isMvc3d = false, name = "Avatar.3D.Full-SBS.RL.mkv")
        val openedC =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = parsedGlobal,
                isBili = false,
                defaultPos = 35_000L,
                detectedStereo = detectedRl,
            )
        assertEquals(35_000L, openedC.pos)
        assertEquals("", openedC.audio)
        assertEquals("", openedC.text)
        assertEquals("FSBS", openedC.mode)
        assertTrue("Auto-detected RL swap must apply on open even though manual swap is never persisted", openedC.swap)

        // 6. Tier 3 Bilibili danmaku toggle (`biliDm`) & area (`biliArea`) scoping:
        //    - Legacy/global biliDm=false applies on Bili, while toggling biliDm=true persists across Bili videos
        //    - Non-Bili (Emby/Local) ALWAYS stays dm=false and editing Emby Tier 3 prefs NEVER clobbers biliDm/biliArea
        val openedBiliOff =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = parsedGlobal, // has biliDm=false, biliArea=0.45f
                isBili = true,
                defaultPos = 0L,
                detectedStereo = detected2d,
            )
        assertFalse("Persisted biliDm=false must disable danmaku on Bili", openedBiliOff.dm)
        assertEquals(0.45f, openedBiliOff.area, 1e-5f)
        assertEquals(2, openedBiliOff.dmMode)
        assertEquals(1.25f, openedBiliOff.dmScale, 1e-5f)

        val biliTurnedOn = openedBiliOff.copy(dm = true, area = 0.60f)
        val globalAfterBiliOn =
            extractGlobalCinemaPrefs(
                p = biliTurnedOn,
                isBili = true,
                previousBiliArea = parsedGlobal.biliArea,
                previousBiliDm = parsedGlobal.biliDm,
            )
        assertEquals(true, globalAfterBiliOn.biliDm)
        assertEquals(0.60f, globalAfterBiliOn.biliArea!!, 1e-5f)

        // Opening Emby with globalAfterBiliOn (biliDm=true) MUST stay dm=false!
        val embyAfterBiliOn =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = globalAfterBiliOn,
                isBili = false,
                defaultPos = 0L,
                detectedStereo = detected2d,
            )
        assertFalse("Emby/Local must ALWAYS stay dm=false even when biliDm=true", embyAfterBiliOn.dm)
        // Editing pureBlack on Emby must preserve biliDm=true and biliArea=0.60f
        val globalAfterEmbyEdit =
            extractGlobalCinemaPrefs(
                p = embyAfterBiliOn.copy(pureBlack = false),
                isBili = false,
                previousBiliArea = globalAfterBiliOn.biliArea,
                previousBiliDm = globalAfterBiliOn.biliDm,
            )
        assertFalse(globalAfterEmbyEdit.pureBlack)
        assertEquals(true, globalAfterEmbyEdit.biliDm)
        assertEquals(0.60f, globalAfterEmbyEdit.biliArea!!, 1e-5f)

        // Fresh install (global == null or biliDm == null): Bili defaults dm=true & area=0.35f; Emby defaults dm=false
        val freshBili = resolveOpenedVideoPrefs(null, null, isBili = true, defaultPos = 0L, detectedStereo = detected2d)
        assertTrue(freshBili.dm)
        assertEquals(0.35f, freshBili.area, 1e-5f)
        val legacyNoBiliDmGlobal = gson.fromJson("""{"feather":1}""", GlobalCinemaPrefs::class.java)
        assertNull(legacyNoBiliDmGlobal.biliDm)
        val biliFromLegacyNoDm = resolveOpenedVideoPrefs(null, legacyNoBiliDmGlobal, isBili = true, defaultPos = 0L, detectedStereo = detected2d)
        assertTrue(biliFromLegacyNoDm.dm)
        assertEquals(0.35f, biliFromLegacyNoDm.area, 1e-5f)
        assertEquals(1, biliFromLegacyNoDm.feather)

        // 7. Series carrySpeed exception vs normal reopen reset to 1.0x:
        val carriedNextEp = resolveSessionInitialPrefs(loaded = openedA, carriedPlaySpeed = 1.5f)
        assertEquals(1.5f, carriedNextEp.playSpeed, 1e-5f)
        val reopenedFromLibrary = resolveSessionInitialPrefs(loaded = openedA.copy(playSpeed = 1.5f), carriedPlaySpeed = null)
        assertEquals(1.0f, reopenedFromLibrary.playSpeed, 1e-5f)
    }

    @Test
    fun blackBarStabilizerRejectsCreditsDarkSkyAndLocksWithHysteresis() {
        val w = 32
        val h = 90

        // 1. Black-background white-text opening credits (tiny bright ratio ~6%) must return null
        val credits = ByteArray(w * h * 4) { idx -> if (idx % 4 == 3) 255.toByte() else 0 }
        for (y in 42..47) {
            for (x in 11..20) {
                val idx = (y * w + x) * 4
                credits[idx] = 240.toByte(); credits[idx + 1] = 240.toByte(); credits[idx + 2] = 240.toByte()
            }
        }
        assertNull("Opening white credits on black screen must return null", detectFrameBlackBarsFromRgba(credits, w, h))

        // 2. Dark night sky touching top edge (asymmetric black top, bright bottom) must return null
        val nightSky = ByteArray(w * h * 4) { idx -> if (idx % 4 == 3) 255.toByte() else 0 }
        for (y in 0 until 62) {
            for (x in 0 until w) {
                val idx = (y * w + x) * 4
                nightSky[idx] = 160.toByte(); nightSky[idx + 1] = 140.toByte(); nightSky[idx + 2] = 120.toByte()
            }
        }
        assertNull("Asymmetric dark top sky must return null", detectFrameBlackBarsFromRgba(nightSky, w, h))

        // 3. Time-based stabilizer requires 2.2s continuous confirmation before first crop, locks with anti-deepening & 10s cooldown
        val stab = BlackBarStabilizer()
        val scope = snapDetectedBlackBars(DetectedBlackBars(0f, 0.132f, 0f, 0.132f), 16f / 9f)
        var tMs = 1_000L
        var locked: DetectedBlackBars? = null
        // Feed 11 samples over 2.0s (200ms stride -> elapsed 2000ms < 2200ms) -> must NOT lock yet
        repeat(11) {
            assertNull("Must not trigger before 2.2s continuous confirmation", stab.step(scope, tMs))
            tMs += 200L
        }
        // 12th sample at elapsed=2200ms locks cleanly onto canonical 2.39:1 (~12.81%)
        locked = stab.step(scope, tMs)
        assertNotNull("Must lock once >= 2.2s continuous confirmation is reached", locked)
        assertEquals(0.1281f, locked!!.top, 0.002f)

        // Interleaved dark/credit frames (null), minor fluctuations, and dark-scene deepening NEVER break lock
        repeat(20) {
            tMs += 200L
            assertNull(stab.step(null, tMs))
        }
        repeat(40) {
            tMs += 200L
            assertNull(stab.step(DetectedBlackBars(0f, 0.115f, 0f, 0.115f), tMs))
            tMs += 200L
            assertNull(stab.step(DetectedBlackBars(0f, 0.180f, 0f, 0.180f), tMs))
        }
        assertEquals(0.1281f, stab.active.top, 0.002f)

        // Full-frame IMAX bright breakout (past 10s cooldown) requires >= 3.5s continuous full-frame confirmation
        var released: DetectedBlackBars? = null
        repeat(17) {
            tMs += 200L
            assertNull("Must not unlock before 3.5s continuous full-frame IMAX", stab.step(DetectedBlackBars.None, tMs))
        }
        tMs += 200L
        tMs += 200L
        released = stab.step(DetectedBlackBars.None, tMs)
        assertNotNull("Confirmed >= 3.5s IMAX breakout must release crop", released)
        assertEquals(0f, released!!.top, 0.001f)
    }

    @Test
    fun autoCropSixtySecondMovieStabilityCanonicalSnapCooldownInheritanceAndHdrPrimaryFallback() {
        val w = 36
        val h = 144

        fun makeFrame(
            botBarRows: Int,
            topBarRows: Int,
            luma: Int = 155,
            bottomSubtitle: Boolean = false,
            noiseSparksInBars: Boolean = false,
        ): ByteArray {
            val buf = ByteArray(w * h * 4)
            for (y in 0 until h) {
                val inBotBar = y < botBarRows
                val inTopBar = y >= h - topBarRows
                val v = if (inBotBar || inTopBar) 8 else luma
                for (x in 0 until w) {
                    val idx = (y * w + x) * 4
                    buf[idx] = v.toByte()
                    buf[idx + 1] = v.toByte()
                    buf[idx + 2] = v.toByte()
                    buf[idx + 3] = 255.toByte()
                }
            }
            if (bottomSubtitle && botBarRows >= 8) {
                // Bright centered embedded subtitle inside bottom black bar (x in 30%..70%, y in 2..botBarRows-3)
                for (y in 2 until (botBarRows - 2)) {
                    for (x in (w * 30 / 100) until (w * 70 / 100)) {
                        val idx = (y * w + x) * 4
                        buf[idx] = 240.toByte()
                        buf[idx + 1] = 240.toByte()
                        buf[idx + 2] = 240.toByte()
                    }
                }
            }
            if (noiseSparksInBars) {
                // Film-grain / compression noise outlier pixels inside top & bottom bars
                for (y in 0 until botBarRows) {
                    val idx = (y * w + (w * 20 / 100)) * 4
                    buf[idx] = 64.toByte(); buf[idx + 1] = 64.toByte(); buf[idx + 2] = 64.toByte()
                }
                for (y in (h - topBarRows) until h) {
                    val idx = (y * w + (w * 80 / 100)) * 4
                    buf[idx] = 58.toByte(); buf[idx + 1] = 58.toByte(); buf[idx + 2] = 58.toByte()
                }
            }
            return buf
        }

        // 1. Canonical aspect snapping collapses 11.1%..14.4% drift cleanly into exact 2.39:1 (0.1281f)
        val rawAspect = 16f / 9f
        val snapLow = snapDetectedBlackBars(DetectedBlackBars(0f, 0.112f, 0f, 0.112f), rawAspect)
        val snapHigh = snapDetectedBlackBars(DetectedBlackBars(0f, 0.144f, 0f, 0.144f), rawAspect)
        assertEquals(snapLow.top, snapHigh.top, 1e-5f)
        assertEquals((1f - rawAspect / 2.39f) * 0.5f, snapLow.top, 0.001f)
        assertEquals((1f - rawAspect / 2.20f) * 0.5f, snapDetectedBlackBars(DetectedBlackBars(0f, 0.098f, 0f, 0.098f), rawAspect).top, 0.001f)
        assertEquals((1f - rawAspect / 2.00f) * 0.5f, snapDetectedBlackBars(DetectedBlackBars(0f, 0.055f, 0f, 0.055f), rawAspect).top, 0.001f)
        assertEquals(0.125f, snapDetectedBlackBars(DetectedBlackBars(0.122f, 0f, 0.122f, 0f), rawAspect).left, 0.001f)

        // 2. Realistic 60-second movie timeline (sampled every 200ms = 5Hz, 300 ticks)
        val stab = BlackBarStabilizer()
        val openingCredits = ByteArray(w * h * 4) { idx -> if (idx % 4 == 3) 255.toByte() else 0 }
        for (y in 66..76) {
            for (x in 12..24) {
                val idx = (y * w + x) * 4
                openingCredits[idx] = 235.toByte(); openingCredits[idx + 1] = 235.toByte(); openingCredits[idx + 2] = 235.toByte()
            }
        }
        val scopeClean = makeFrame(botBarRows = 18, topBarRows = 18) // 12.5%
        val scopeDrifted = makeFrame(botBarRows = 20, topBarRows = 17, noiseSparksInBars = true) // 11.8%-13.9% + noise
        val scopeSubtitled = makeFrame(botBarRows = 18, topBarRows = 18, bottomSubtitle = true, noiseSparksInBars = true)
        val darkSkyAsym = makeFrame(botBarRows = 0, topBarRows = 30) // Asymmetric night sky
        val darkFloorAsym = makeFrame(botBarRows = 30, topBarRows = 0) // Asymmetric dark ground
        val darkDeepened = makeFrame(botBarRows = 26, topBarRows = 26, luma = 120) // 18% deep shadow bar
        val brightExplosion = makeFrame(botBarRows = 0, topBarRows = 0, luma = 230) // Full-frame 16:9 flash

        var tMs = 0L
        var initialLockCount = 0
        var postLockTransitions = 0
        var isLocked = false

        fun stepScene(frame: ByteArray, durationMs: Long) {
            val ticks = (durationMs / 200L).toInt()
            repeat(ticks) {
                tMs += 200L
                val raw = detectFrameBlackBarsFromRgba(frame, w, h)
                val snapped = raw?.let { snapDetectedBlackBars(it, rawAspect) }
                val changed = stab.step(snapped, tMs)
                if (changed != null) {
                    if (!isLocked) {
                        initialLockCount++
                        isLocked = true
                    } else {
                        postLockTransitions++
                    }
                }
            }
        }

        // 0s..4s: Opening black-background credits -> must NEVER lock
        stepScene(openingCredits, 4_000L)
        assertEquals(0, initialLockCount)
        assertFalse(stab.active.hasCrop)

        // 4s..8s: Clean 2.39:1 establishing shot -> locks ONCE cleanly onto canonical 2.39:1
        stepScene(scopeClean, 4_000L)
        assertEquals(1, initialLockCount)
        assertEquals(0, postLockTransitions)
        assertEquals(snapLow.top, stab.active.top, 0.002f)

        // 8s..64s (56 seconds of chaotic real cinema):
        // - Drifted edges + film grain noise
        // - Asymmetric dark sky & dark floor shots
        // - Embedded bright white subtitles in bottom black bar + sparks
        // - Deep dark shadows (18% bars) trying to deepen crop
        // - 1.5s bright explosion / camera flash across full frame
        stepScene(scopeDrifted, 12_000L)
        stepScene(darkSkyAsym, 6_000L)
        stepScene(darkFloorAsym, 6_000L)
        stepScene(scopeSubtitled, 12_000L)
        stepScene(darkDeepened, 8_000L)
        stepScene(brightExplosion, 1_400L) // < 3.5s -> MUST NOT unlock!
        stepScene(scopeSubtitled, 6_000L)
        stepScene(brightExplosion, 1_600L) // Another short flash -> MUST NOT unlock!
        stepScene(scopeClean, 4_000L)

        assertEquals("Must have ZERO false unlocks, deepenings, or jumps over 60s movie", 0, postLockTransitions)
        assertEquals(snapLow.top, stab.active.top, 0.002f)

        // 3. Sustained 4.0s true IMAX 16:9 full-frame scene (top AND bottom lit) -> cleanly unlocks to 16:9
        var unlocked: DetectedBlackBars? = null
        repeat(20) {
            tMs += 200L
            val raw = detectFrameBlackBarsFromRgba(brightExplosion, w, h)
            val snapped = raw?.let { snapDetectedBlackBars(it, rawAspect) }
            val res = stab.step(snapped, tMs)
            if (res != null) unlocked = res
        }
        assertNotNull("4.0s sustained IMAX full-frame must unlock back to 16:9", unlocked)
        assertFalse(unlocked!!.hasCrop)
        assertFalse(stab.active.hasCrop)

        // 4. Cooldown guard (10.0s): feeding 2.39:1 bars for 8.0s immediately after unlock is blocked
        repeat(40) {
            tMs += 200L
            val raw = detectFrameBlackBarsFromRgba(scopeClean, w, h)
            val snapped = raw?.let { snapDetectedBlackBars(it, rawAspect) }
            assertNull("Transitions inside 10s cooldown must be blocked", stab.step(snapped, tMs))
        }
        assertFalse("Active crop must stay 16:9 throughout cooldown", stab.active.hasCrop)

        // 5. Eyes rebuild inheritance: passing initialActive preserves 2.39:1 lock seamlessly without resetting to 16:9
        val rebuilt = BlackBarStabilizer(initialActive = snapLow)
        assertTrue(rebuilt.active.hasCrop)
        assertEquals(snapLow.top, rebuilt.active.top, 1e-5f)
        assertNull(rebuilt.step(snapHigh, 500L))
        assertEquals(snapLow.top, rebuilt.active.top, 1e-5f)

        // 6. Window geometry aspect deadband (0.04f): ignores 1-3% drift, allows all real cinema aspect switches
        assertFalse(shouldUpdatePlayerVideoAspect(2.39f, 2.36f))
        assertFalse(shouldUpdatePlayerVideoAspect(2.39f, 2.42f))
        assertTrue(shouldUpdatePlayerVideoAspect(1.78f, 2.00f))
        assertTrue(shouldUpdatePlayerVideoAspect(2.00f, 2.20f))
        assertTrue(shouldUpdatePlayerVideoAspect(2.20f, 2.39f))

        // 7. Non-BT.2020 HDR primaries fallback in Eyes RGBA16F scRGB mode
        assertTrue(resolveHdrLinearPrimaryBt2020(hdrLinearMode = 1, hdrPassthroughBt2020 = true, toneMapBt2020 = false))
        assertFalse(resolveHdrLinearPrimaryBt2020(hdrLinearMode = 1, hdrPassthroughBt2020 = false, toneMapBt2020 = true))
        assertFalse(resolveHdrLinearPrimaryBt2020(hdrLinearMode = 2, hdrPassthroughBt2020 = false, toneMapBt2020 = true))
        assertTrue(resolveHdrLinearPrimaryBt2020(hdrLinearMode = 3, hdrPassthroughBt2020 = false, toneMapBt2020 = false))
        assertFalse(resolveHdrLinearPrimaryBt2020(hdrLinearMode = 0, hdrPassthroughBt2020 = true, toneMapBt2020 = false))

        val linSample = floatArrayOf(0.8f, 0.2f, 0.1f)
        val outBt709 = mapHdrLinearScRgbPrimaries(linSample, isBt2020 = false)
        assertEquals(0.8f, outBt709[0], 1e-6f)
        assertEquals(0.2f, outBt709[1], 1e-6f)
        assertEquals(0.1f, outBt709[2], 1e-6f)

        val outBt2020 = mapHdrLinearScRgbPrimaries(linSample, isBt2020 = true)
        assertTrue("BT.2020 pure red expands beyond sRGB linear (r > 1.1)", outBt2020[0] > 1.15f)
    }

    @Test
    fun systemVolumeMappingAndEyeSliderRailMapping() {
        // System STREAM_MUSIC step <-> fraction round-trip
        assertEquals(0f, systemVolumeStepToFraction(0, 15), 1e-5f)
        assertEquals(1f, systemVolumeStepToFraction(15, 15), 1e-5f)
        assertEquals(0.5f, systemVolumeStepToFraction(10, 20), 1e-5f)
        assertEquals(0, fractionToSystemVolumeStep(0f, 15))
        assertEquals(8, fractionToSystemVolumeStep(0.52f, 15))
        assertEquals(15, fractionToSystemVolumeStep(1f, 15))
        assertEquals(0, fractionToSystemVolumeStep(Float.NaN, 15))
        assertEquals(7, resolveUnmuteVolumeStep(0, 15))
        assertEquals(11, resolveUnmuteVolumeStep(11, 15))

        // Eye-tracking spatial slider rail coordinate mapping
        assertEquals(0.05f, mapRailXToRangeValue(10f, 300, 10f, 0.05f, 1.0f), 1e-4f)
        assertEquals(1.0f, mapRailXToRangeValue(290f, 300, 10f, 0.05f, 1.0f), 1e-4f)
        assertEquals(0.525f, mapRailXToRangeValue(150f, 300, 10f, 0.05f, 1.0f), 1e-3f)
        assertEquals(-0.15f, mapRailXToRangeValue(-20f, 300, 10f, -0.15f, 0.15f), 1e-4f)
        assertEquals(0.0f, mapRailXToRangeValue(Float.NaN, 300, 10f, 0f, 1f), 1e-4f)
    }

    @Test
    fun hdrVividHdr10PlusDolbyBadgesStereoChineseLabelsAndScenes() {
        // Emby HDR Vivid detection (e.g. 《八仙！》)
        val baxianSource =
            JSONObject(
                """{
                    "Name": "BaXian.2026.2160p.HDR.Vivid.HEVC.mkv",
                    "Path": "/media/BaXian.2026.2160p.HDR.Vivid.mkv",
                    "MediaStreams": [
                        {"Type": "Video", "Codec": "hevc", "Width": 3840, "Height": 2160, "VideoRange": "HDR", "VideoRangeType": "HDRVivid", "ColorTransfer": "smpte2084", "ColorPrimaries": "bt2020"}
                    ]
                }"""
            )
        val vividHint = parseEmbyVideoColorHint(baxianSource)
        assertNotNull(vividHint)
        assertEquals("HDR Vivid", vividHint!!.hdrFormatTag)
        val vividInfo =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hvc1.2.4.L150.B0",
                formatColorSpace = C.COLOR_SPACE_BT2020,
                formatColorTransfer = C.COLOR_TRANSFER_ST2084,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                hint = vividHint,
            )
        assertEquals(HdrBadgeKind.HDR_VIVID, vividInfo.hdrBadgeKind)
        assertEquals("HDR Vivid", vividInfo.shortBadge)
        assertTrue(vividInfo.displayLabel.contains("HDR Vivid"))
        val vividTags = parseEmbyTags(JSONObject(), baxianSource)
        assertTrue("HDR Vivid" in vividTags)

        // HDR10+ detection
        val hdr10PlusInfo =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hvc1.2.4.L150.B0",
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                colorRange = C.COLOR_RANGE_LIMITED,
                hdrFormatTag = "HDR10+",
            )
        assertEquals(HdrBadgeKind.HDR10_PLUS, hdr10PlusInfo.hdrBadgeKind)
        assertEquals("HDR10+", hdr10PlusInfo.shortBadge)

        // Human-friendly Chinese 3D labels (no opaque HSBS/FSBS/HOU/FOU in UI labels)
        assertEquals("2D", stereoModeDisplayLabel("2D"))
        assertEquals("左右半宽", stereoModeDisplayLabel("HSBS"))
        assertEquals("左右全宽", stereoModeDisplayLabel("FSBS"))
        assertEquals("上下半高", stereoModeDisplayLabel("HOU"))
        assertEquals("上下全高", stereoModeDisplayLabel("FOU"))
        assertEquals("3D MVC", stereoModeDisplayLabel("3D MVC"))
        assertEquals(5, NON_MVC_STEREO_LAYOUT_OPTIONS.size)

        // Extensible spatial scene catalog
        assertEquals(
            listOf(CinemaEnvMode.PASSTHROUGH, CinemaEnvMode.DIMMED, CinemaEnvMode.PURE_BLACK),
            CINEMA_SCENE_CATALOG.map { it.mode },
        )
    }

    @Test
    fun photonAmbientGlowEmissionVibrancyAndResponsiveIntensityCurve() {
        // 1. Pure black stays exact zero (zero grey fog)
        val dark = computePhotonGlowEmission(0.015f, 0.015f, 0.015f)
        assertEquals(0f, dark.energy, 1e-5f)

        // 2. Real B3110 dragon-logo emerald green (18.6, 85.6, 32.1)/255 lifts into bright luminous emerald
        val emerald = computePhotonGlowEmission(18.6f / 255f, 85.6f / 255f, 32.1f / 255f)
        assertTrue("Emerald glow must emit strong energy (>0.75), got ${emerald.energy}", emerald.energy > 0.75f)
        assertTrue("Emerald glow must be luminous bright green (>0.75), got g=${emerald.g}", emerald.g > 0.75f)
        assertTrue("Emerald hue must remain distinctly green", emerald.g > emerald.r * 2.5f && emerald.g > emerald.b * 2.0f)

        // 3. Responsive intensity curve spans delicate 5% -> lush 72% -> full 100% bloom
        val gLow = computePhotonGlowGain(0.05f)
        val gMid = computePhotonGlowGain(0.72f)
        val gMax = computePhotonGlowGain(1.00f)
        assertTrue("5% gain should be subtle (<0.25), got $gLow", gLow in 0.14f..0.25f)
        assertTrue("72% default gain should be lush (>0.70), got $gMid", gMid > 0.70f)
        assertTrue("100% gain should be vibrant (>0.92), got $gMax", gMax > 0.92f)
        assertTrue(gMax > gMid && gMid > gLow)

        // 4. Halo radius grows noticeably with intensity
        val rLow = computeGlowHaloMeters(1.6f, 0.9f, true, 0.10f)
        val rHigh = computeGlowHaloMeters(1.6f, 0.9f, true, 1.00f)
        assertTrue("100% halo radius must clearly exceed 10% halo radius", rHigh > rLow * 1.6f)

        // 5. Chromatic-weighted cell extraction keeps a vivid lantern bright instead of diluting to grey
        val w = 32
        val h = 90
        val mixed = ByteArray(w * h * 4) { idx -> if (idx % 4 == 3) 255.toByte() else 12 }
        // Paint a vibrant orange lantern across ~25% of top-left cell area
        for (y in h - 6 until h) {
            for (x in 0 until 4) {
                val idx = (y * w + x) * 4
                mixed[idx] = 250.toByte(); mixed[idx + 1] = 130.toByte(); mixed[idx + 2] = 15
            }
        }
        val field = extractAmbientFieldFromRgba(mixed, w, h)
        // Top-left cell (gy=0, gx=0) must retain vivid warm orange (>0.70 red)
        assertTrue("Chromatic weighting must preserve vibrant orange cell, got r=${field.rgb[0]}", field.rgb[0] > 0.70f)
    }

    @Test
    fun pureBlackZeroCopyVignettePolicyMatrix() {
        val hdr10 =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hvc1.2.4.L150",
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                colorRange = C.COLOR_RANGE_LIMITED,
            )
        val sdr =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_H264,
                codecs = "avc1.640028",
                colorSpace = C.COLOR_SPACE_BT709,
                colorTransfer = C.COLOR_TRANSFER_SDR,
                colorRange = C.COLOR_RANGE_LIMITED,
            )

        // 1. Pure Black + HDR Passthrough + feather > 0 + no Eyes-only effects => zero-copy vignette ON, Eyes bypassed
        val useVignette =
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = false,
            )
        assertTrue(useVignette)
        assertTrue(
            shouldBypassEyesForHdrPassthrough(
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                isMvc3d = false,
                isNativeSurface = false,
                needsEyesSwap = false,
                hasActiveSpatialEffects = false,
            )
        )

        // 2. VST Passthrough (pureBlack == false) + feather > 0 => vignette OFF (requires Eyes RGBA16F)
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = false,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
            )
        )

        // 3. Glow active OR 3D swap OR auto-crop scan OR Eyes-only crop => vignette OFF (uses Eyes)
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = true,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
            )
        )
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = true,
                wants2dAutoCropScan = false,
            )
        )
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = true,
            )
        )
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
                needsEyesManualCrop = true,
            )
        )

        // 4. Feather off or non-HDR or non-passthrough => vignette OFF
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = hdr10,
                featherLevel = 0,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
            )
        )
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.PASSTHROUGH,
                hdrInfo = sdr,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
            )
        )
        assertFalse(
            shouldUsePureBlackZeroCopyVignette(
                pureBlack = true,
                mode = ColorMappingMode.FILMIC,
                hdrInfo = hdr10,
                featherLevel = 2,
                isMvc3d = false,
                isNativeSurface = false,
                glowActive = false,
                needsEyesSwap = false,
                wants2dAutoCropScan = false,
            )
        )
    }

    @Test
    fun blueNoiseDitheredVignetteOverlayGeneration() {
        val w = 160
        val h = 90
        val feather = 0.135f
        val corner = 0.046f
        val aspect = 16f / 9f
        val pixels = generateVignetteOverlayPixels(w, h, feather, corner, aspect)
        assertEquals(w * h, pixels.size)

        // 1. Every pixel must have pure #000000 RGB (zero color tint, premul == straight)
        for (px in pixels) {
            assertEquals("RGB must be pure black #000000", 0, px and 0x00FFFFFF)
        }

        // 2. Center interior must be 100% transparent (alpha == 0, zero HDR attenuation)
        val centerA = (pixels[(h / 2) * w + (w / 2)] ushr 24) and 0xFF
        assertEquals(0, centerA)

        // 3. Outer corners must be 100% opaque #000000 (alpha == 255)
        val tlA = (pixels[0] ushr 24) and 0xFF
        val brA = (pixels[pixels.size - 1] ushr 24) and 0xFF
        assertEquals(255, tlA)
        assertEquals(255, brA)

        // 4. Feather profile decreases smoothly from center to edge, and dithering stays in [-0.5, +0.5]
        val midEdgeA = (pixels[4 * w + (w / 2)] ushr 24) and 0xFF
        assertTrue("Transition band must have intermediate alpha, got $midEdgeA", midEdgeA in 20..240)
        assertEquals(1f, evaluateRoundedFeatherAlpha(0.5f, 0.5f, feather, corner, aspect), 1e-5f)
        assertEquals(0f, evaluateRoundedFeatherAlpha(0f, 0f, feather, corner, aspect), 1e-5f)

        var minD = Float.POSITIVE_INFINITY
        var maxD = Float.NEGATIVE_INFINITY
        val ditherSamples = HashSet<Int>()
        for (y in 0 until 32) {
            for (x in 0 until 32) {
                val d = blueNoiseTriangularDither(x, y)
                assertTrue("Dither out of [-0.5, 0.5]: $d", d in -0.5001f..0.5001f)
                if (d < minD) minD = d
                if (d > maxD) maxD = d
                ditherSamples.add((d * 100f).toInt())
            }
        }
        assertTrue("Blue-noise dither must span both negative and positive lobes", minD < -0.25f && maxD > 0.25f)
        assertTrue("Blue-noise dither must vary spatially to break banding", ditherSamples.size > 20)
    }

    @Test
    fun videoTrimMarginRectZeroCopyComputation() {
        // 1. 4K 16:9 -> 2.39:1 manual vertical crop matches exact B3110 verified pixel rect
        val cropFrac = computeManualVerticalCrop(16f / 9f, aspectPreset = 2, stereoMode = "2D")
        val rect =
            computeVideoTrimMarginRect(
                videoW = 3840,
                videoH = 2160,
                cropLeftFrac = 0f,
                cropTopFrac = cropFrac,
                cropRightFrac = 0f,
                cropBottomFrac = cropFrac,
                stereoMode = "2D",
            )
        assertNotNull(rect)
        assertEquals(0, rect!!.left)
        assertEquals(3840, rect.right)
        assertTrue("Top trim should be ~277px, got ${rect.top}", rect.top in 270..285)
        assertEquals(2160 - rect.top, rect.bottom)

        // 2. Zero crop returns null (caller clears with Rect(0,0,0,0))
        assertNull(computeVideoTrimMarginRect(3840, 2160, 0f, 0f, 0f, 0f, "2D"))

        // 3. Packed 3D stereo modes return null so per-eye UV crop runs in Eyes.kt
        assertNull(computeVideoTrimMarginRect(3840, 2160, 0f, cropFrac, 0f, cropFrac, "HSBS"))
        assertNull(computeVideoTrimMarginRect(3840, 2160, 0f, cropFrac, 0f, cropFrac, "HOU"))

        // 4. Unknown/tiny video dimensions return null safely
        assertNull(computeVideoTrimMarginRect(0, 0, 0f, cropFrac, 0f, cropFrac, "2D"))
    }

    @Test
    fun dolbyVisionFp16PrecisionPolicy() {
        // B3110 PASSTHROUGH / FILMIC: c2.dolby.decoder.hevc DM v4.0 outputs BT.2020 + Power 2.16 (cs=6, ct=3)
        // Must negotiate RGBA16F + SCRGB_LINEAR (0x3350) with BT.2020->scRGB conversion
        val dvDmBt2020 =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.08.06",
                formatColorSpace = C.COLOR_SPACE_BT2020,
                formatColorTransfer = C.COLOR_TRANSFER_ST2084,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                decodedColorSpace = C.COLOR_SPACE_BT2020,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                codecToneMappedToSdr = true,
            )
        assertTrue(dvDmBt2020.decodedOutputBt2020)
        assertTrue(shouldUseDolbyVisionFp16(dvDmBt2020))
        assertTrue(shouldUseDolbyVisionScrgbLinear(dvDmBt2020))

        // DV Profile 5 (IPTPQc2) with DM v4.0 BT.2020 output also uses SCRGB_LINEAR wide gamut
        val dvP5Bt2020 =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.05.06",
                formatColorSpace = Format.NO_VALUE,
                formatColorTransfer = Format.NO_VALUE,
                formatColorRange = C.COLOR_RANGE_FULL,
                decodedColorSpace = C.COLOR_SPACE_BT2020,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                codecToneMappedToSdr = true,
            )
        assertTrue(dvP5Bt2020.decodedOutputBt2020)
        assertTrue(shouldUseDolbyVisionScrgbLinear(dvP5Bt2020))

        // B3110 AUTO (reqSdr=true): c2.dolby.decoder.hevc DM v4.0 outputs BT.709 sRGB (cs=1, ct=3)
        // Keeps RGBA16F + EGL_NONE 1:1 sRGB passthrough (must NOT double-apply BT.2020 matrix)
        val dvDmBt709 =
            mergeHdrColorInfo(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.08.06",
                formatColorSpace = C.COLOR_SPACE_BT2020,
                formatColorTransfer = C.COLOR_TRANSFER_ST2084,
                formatColorRange = C.COLOR_RANGE_LIMITED,
                decodedColorSpace = C.COLOR_SPACE_BT709,
                decodedColorTransfer = C.COLOR_TRANSFER_SDR,
                codecToneMappedToSdr = true,
            )
        assertFalse(dvDmBt709.decodedOutputBt2020)
        assertTrue(shouldUseDolbyVisionFp16(dvDmBt709))
        assertFalse(shouldUseDolbyVisionScrgbLinear(dvDmBt709))

        // Standard HDR10 (not DV) uses linear HDR RGBA16F path, not DV FP16
        val hdr10 =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_H265,
                codecs = "hvc1.2.4.L150",
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                colorRange = C.COLOR_RANGE_LIMITED,
            )
        assertFalse(shouldUseDolbyVisionFp16(hdr10))
        assertFalse(shouldUseDolbyVisionScrgbLinear(hdr10))

        // Unmapped DV (not codecToneMappedToSdr) uses PQ HDR path
        val dvRawPq =
            analyzeVideoColor(
                sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                codecs = "dvhe.08.06",
                colorSpace = C.COLOR_SPACE_BT2020,
                colorTransfer = C.COLOR_TRANSFER_ST2084,
                colorRange = C.COLOR_RANGE_LIMITED,
            )
        assertFalse(shouldUseDolbyVisionFp16(dvRawPq))
        assertFalse(shouldUseDolbyVisionScrgbLinear(dvRawPq))
    }

    @Test
    fun videoPanelCornerRadiusRetainsRoundingWithoutClippingFeather() {
        val wM = 1.6f
        val hM = 0.9f
        val rawCornerM = 0.022f

        // 1. Feather OFF: keeps physical rounded corner (clamped to 12% of min dim)
        val rOff =
            computeVideoPanelCornerRadiusMeter(
                widthMeter = wM,
                heightMeter = hM,
                rawCornerMeter = rawCornerM,
                featherNorm = 0f,
                cornerNorm = cornerNormForLevel(0),
            )
        assertEquals(rawCornerM, rOff, 1e-5f)

        // 2. Feather ON (both mild and soft, all corner presets): NEVER drops to 0f (no 90° sharp corner!)
        for (featherLevel in listOf(1, 2)) {
            val fNorm = featherNormForLevel(featherLevel)
            for (cornerLevel in listOf(0, 1, 2)) {
                val cNorm = cornerNormForLevel(cornerLevel)
                val r =
                    computeVideoPanelCornerRadiusMeter(
                        widthMeter = wM,
                        heightMeter = hM,
                        rawCornerMeter = rawCornerM,
                        featherNorm = fNorm,
                        cornerNorm = cNorm,
                    )
                assertTrue("Corner radius must remain > 0f when feather=$featherLevel corner=$cornerLevel, got $r", r > 0.01f)
                val sdfRadiusM = maxOf(cNorm, fNorm * 1.15f).coerceIn(0f, 0.34f) * hM
                assertTrue("Mesh corner radius ($r) must stay strictly inside SDF zero-alpha contour ($sdfRadiusM)", r <= sdfRadiusM * 0.9201f)

                // Verify mathematically that EVERY pixel clipped by mesh corner radius r has exact alpha == 0f
                val cornerArcNorm = r / hM
                val asp = wM / hM
                // Point right on the 90° corner outside the rounded mesh arc (u=0, v=0) and near the chord
                assertEquals(0f, evaluateRoundedFeatherAlpha(0f, 0f, fNorm, cNorm, asp), 1e-5f)
                // Point just outside the mesh rounded arc along the 45° diagonal from the corner
                val diagOutside = cornerArcNorm * (1f - 0.7071f) * 0.5f
                val uDiag = (diagOutside / asp).coerceIn(0f, 0.5f)
                val vDiag = diagOutside.coerceIn(0f, 0.5f)
                assertEquals(
                    "Feathered alpha must be 0f outside the physical mesh rounded arc",
                    0f,
                    evaluateRoundedFeatherAlpha(uDiag, vDiag, fNorm, cNorm, asp),
                    1e-5f,
                )
            }
        }

        // 3. Large raw corner on small screen with mild feather clamps safely to SDF limit without zeroing
        val rTight =
            computeVideoPanelCornerRadiusMeter(
                widthMeter = 0.8f,
                heightMeter = 0.45f,
                rawCornerMeter = 0.10f,
                featherNorm = featherNormForLevel(1),
                cornerNorm = cornerNormForLevel(1),
            )
        val expectedCap = maxOf(cornerNormForLevel(1), featherNormForLevel(1) * 1.15f) * 0.45f * 0.92f
        assertEquals(expectedCap, rTight, 1e-4f)
    }

    @Test
    fun photonGlowRoundedSdfEliminatesSquareCornersAndMatchesFeather() {
        val asp = 16f / 9f
        val padY = 0.22f
        // Keep physical halo equal on X and Y: padX / (1 - 2*padX) * asp == padY / (1 - 2*padY)
        val haloNorm = padY / (1f - 2f * padY)
        val padX = (haloNorm / asp) / (1f + 2f * (haloNorm / asp))

        // 1. Center & straight mid-edges lie at outDist == 0f
        assertEquals(0f, computePhotonGlowRoundedOutDist(0.5f, 0.5f, padX, padY, asp, 0.046f, 0f), 1e-5f)
        assertEquals(0f, computePhotonGlowRoundedOutDist(0.5f, 0.0f, padX, padY, asp, 0.046f, 0f), 1e-4f)
        assertEquals(0f, computePhotonGlowRoundedOutDist(0.0f, 0.5f, padX, padY, asp, 0.046f, 0f), 1e-4f)

        // 2. 90° geometric corner (u=0, v=0) is STRICTLY OUTSIDE the rounded SDF (outDist > 0),
        //    preventing square bright glow corners from poking out behind rounded video corners!
        val cornerDistNoFeather = computePhotonGlowRoundedOutDist(0f, 0f, padX, padY, asp, 0.046f, 0f)
        assertTrue("90° corner must have positive rounded SDF outDist, got $cornerDistNoFeather", cornerDistNoFeather > 0.04f)

        // 3. Soft feathering expands the rounded SDF corner radius so glow corners curve even more organically
        val cornerDistSoftFeather =
            computePhotonGlowRoundedOutDist(0f, 0f, padX, padY, asp, 0.046f, featherNormForLevel(2))
        assertTrue(
            "Feathered glow corner outDist ($cornerDistSoftFeather) must exceed unfeathered ($cornerDistNoFeather)",
            cornerDistSoftFeather > cornerDistNoFeather * 2.5f,
        )

        // 4. All 4 outer Augment borders reach outDist >= 1.0f (guaranteed past the 0.86 zero-alpha envelope)
        val innerW = 1f - 2f * padX
        val innerH = 1f - 2f * padY
        val uLeftEdge = (0f - padX) / innerW
        val uRightEdge = (1f - padX) / innerW
        val vTopEdge = (0f - padY) / innerH
        val vBotEdge = (1f - padY) / innerH
        assertTrue(computePhotonGlowRoundedOutDist(uLeftEdge, 0.5f, padX, padY, asp, 0.046f, 0f) >= 0.99f)
        assertTrue(computePhotonGlowRoundedOutDist(uRightEdge, 0.5f, padX, padY, asp, 0.046f, 0f) >= 0.99f)
        assertTrue(computePhotonGlowRoundedOutDist(0.5f, vTopEdge, padX, padY, asp, 0.046f, 0f) >= 0.99f)
        assertTrue(computePhotonGlowRoundedOutDist(0.5f, vBotEdge, padX, padY, asp, 0.046f, 0f) >= 0.99f)
    }

    @Test
    fun prewarmedSlotRegistryHandoffExpiryEvictionAndRelease() {
        class FakeHandle(val id: String) : java.io.Closeable {
            var closeCount = 0
            override fun close() {
                closeCount++
            }
        }

        var nowMs = 10_000L
        val reg =
            PrewarmedSlotRegistry<FakeHandle>(
                ttlMs = 60_000L,
                maxEntries = 2,
                clockMs = { nowMs },
                scheduleCleanup = false,
            )

        // 1. One-shot atomic take succeeds once and does not close the handed-off handle
        val h1 = FakeHandle("disc1")
        val t1 = reg.register(h1, key = "http://emby/aquaman.iso")
        assertEquals(1, reg.activeCount())
        val taken1 = reg.take(t1, expectedKey = "http://emby/aquaman.iso")
        assertSame(h1, taken1)
        assertEquals(0, h1.closeCount)
        assertEquals(0, reg.activeCount())
        assertNull("Second take of same token must return null", reg.take(t1, expectedKey = "http://emby/aquaman.iso"))

        // 2. Explicit release closes unclaimed handle immediately (e.g. dismissing title picker)
        val h2 = FakeHandle("disc2")
        val t2 = reg.register(h2, key = "http://emby/avatar.iso")
        reg.release(t2)
        assertEquals(1, h2.closeCount)
        assertEquals(0, reg.activeCount())
        reg.release(t2) // idempotent
        assertEquals(1, h2.closeCount)

        // 3. Key mismatch rejects handoff and closes stale handle cleanly
        val h3 = FakeHandle("disc3")
        val t3 = reg.register(h3, key = "http://emby/a.iso")
        assertNull(reg.take(t3, expectedKey = "http://emby/b.iso"))
        assertEquals(1, h3.closeCount)

        // 4. Capacity eviction closes oldest unclaimed entry when maxEntries exceeded
        val hA = FakeHandle("A")
        val hB = FakeHandle("B")
        val hC = FakeHandle("C")
        val tA = reg.register(hA, key = "kA")
        val tB = reg.register(hB, key = "kB")
        val tC = reg.register(hC, key = "kC")
        assertEquals(1, hA.closeCount)
        assertEquals(0, hB.closeCount)
        assertEquals(0, hC.closeCount)
        assertEquals(2, reg.activeCount())
        assertNull(reg.take(tA))

        // 5. TTL expiration closes expired entries cleanly
        nowMs += 60_001L
        assertNull("Expired token must not be handed off", reg.take(tB, expectedKey = "kB"))
        assertEquals(1, hB.closeCount)
        assertEquals("Remaining expired entry evicted during take", 1, hC.closeCount)
        assertEquals(0, reg.activeCount())
        assertNull(reg.take(tC))

        // 6. Real background timer auto-expiry closes unclaimed handle automatically
        val liveReg = PrewarmedSlotRegistry<FakeHandle>(ttlMs = 60L, maxEntries = 2, scheduleCleanup = true)
        val hAuto = FakeHandle("auto")
        liveReg.register(hAuto, key = "kAuto")
        Thread.sleep(180L)
        assertEquals(1, hAuto.closeCount)
        assertEquals(0, liveReg.activeCount())
    }

    @Test
    fun mvcSurfaceHotSwapControllerAndKeepAliveAndUnifiedMaterial() {
        val s1 = Any()
        val s2 = Any()
        val s3 = Any()
        val ctrl = MvcSurfaceSwapController<Any>(s1)

        // Initial surface is pending once
        assertTrue(ctrl.hasPending())
        val (initDirty, initSurf) = ctrl.consumePending()
        assertTrue(initDirty)
        assertSame(s1, initSurf)
        assertFalse(ctrl.hasPending())

        // Identical surface request is deduplicated (zero redundant EGL detach/reattach)
        assertFalse(ctrl.requestSwap(s1))
        assertEquals(0L, ctrl.swapCount())

        // Detach (null) then attach new surface s2
        assertTrue(ctrl.requestSwap(null))
        val (d1, surf1) = ctrl.consumePending()
        assertTrue(d1)
        assertNull(surf1)
        assertTrue(ctrl.requestSwap(s2))
        val (d2, surf2) = ctrl.consumePending()
        assertTrue(d2)
        assertSame(s2, surf2)
        assertEquals(2L, ctrl.swapCount())

        // Rapid swaps (null -> s3 before renderThread consumes) coalesce cleanly to s3
        assertTrue(ctrl.requestSwap(null))
        assertTrue(ctrl.requestSwap(s3))
        val (d3, surf3) = ctrl.consumePending()
        assertTrue(d3)
        assertSame(s3, surf3)
        assertFalse(ctrl.hasPending())

        // Keep-alive key stays constant across Surface swaps for BOTH Media3 and 3D MVC
        assertFalse(resolvePlayerKeepAliveKey(useMvc = true, hasInitialOutput = false))
        assertTrue(resolvePlayerKeepAliveKey(useMvc = true, hasInitialOutput = true))
        assertTrue(resolvePlayerKeepAliveKey(useMvc = false, hasInitialOutput = true))

        // 3D MVC keeps transparent VideoMaterial invariant whether feather is OFF or ON (0 ms toggle!)
        assertTrue(shouldUseTransparentVideoMaterial(isMvc3d = true, featherActive = false, usePureBlackZeroCopyVignette = false))
        assertTrue(shouldUseTransparentVideoMaterial(isMvc3d = true, featherActive = true, usePureBlackZeroCopyVignette = false))
        // Non-MVC keeps opaque when feather OFF or pure-black zero-copy vignette ON
        assertFalse(shouldUseTransparentVideoMaterial(isMvc3d = false, featherActive = false, usePureBlackZeroCopyVignette = false))
        assertTrue(shouldUseTransparentVideoMaterial(isMvc3d = false, featherActive = true, usePureBlackZeroCopyVignette = false))
        assertFalse(shouldUseTransparentVideoMaterial(isMvc3d = false, featherActive = true, usePureBlackZeroCopyVignette = true))
    }

    @Test
    fun photonGlowRenderGateSkipsBlackStartupAndStaticFrames() {
        val smoother = AmbientFieldSmoother(tauSec = 0.22f)
        val gate = PhotonGlowRenderGate()

        // 1. Startup loading phase: rawAmbientFieldRef is AmbientField.Black -> 100% skipped (0 blur CPU!)
        assertTrue(AmbientField.Black.isEffectivelyBlack())
        assertTrue(smoother.isSettledBlack())
        assertTrue(gate.shouldSkipBlackIdle(AmbientField.Black, smoother))
        assertEquals(
            GlowRenderAction.SKIP,
            gate.evaluateAfterStep(AmbientField.Black, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )

        // 2. First lit video frame arrives -> triggers RENDER
        val litRgb = FloatArray(AmbientField.FLOAT_COUNT) { 0.35f }
        val litField = AmbientField(litRgb, Rgb(0.35f, 0.35f, 0.35f))
        assertFalse(litField.isEffectivelyBlack())
        assertFalse(gate.shouldSkipBlackIdle(litField, smoother))
        val smoothed1 = smoother.step(litField, 0.042f)
        assertFalse(smoother.isSettledBlack())
        assertEquals(
            GlowRenderAction.RENDER,
            gate.evaluateAfterStep(smoothed1, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )
        gate.markRendered(smoothed1, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f)

        // 3. Static / unchanged smoothed field + unchanged params -> SKIP (0 duplicate blur!)
        assertEquals(
            GlowRenderAction.SKIP,
            gate.evaluateAfterStep(smoothed1, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )

        // 4. Toggling featherNorm (0.135 -> 0.0) or dragging intensity immediately triggers RENDER
        assertEquals(
            GlowRenderAction.RENDER,
            gate.evaluateAfterStep(smoothed1, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0f),
        )
        assertEquals(
            GlowRenderAction.RENDER,
            gate.evaluateAfterStep(smoothed1, 0.85f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )

        // 5. Even a single bright spot changing > threshold triggers RENDER
        val tweakedRgb = smoothed1.rgb.copyOf()
        tweakedRgb[42] += 0.02f
        val tweaked = AmbientField(tweakedRgb, smoothed1.average)
        assertEquals(
            GlowRenderAction.RENDER,
            gate.evaluateAfterStep(tweaked, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )

        // 6. Returning to black emits CLEAR once, then SKIP (zero blur work)
        assertEquals(
            GlowRenderAction.CLEAR,
            gate.evaluateAfterStep(AmbientField.Black, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )
        gate.markCleared()
        assertEquals(
            GlowRenderAction.SKIP,
            gate.evaluateAfterStep(AmbientField.Black, 0.72f, 0.16f, 0.22f, 16f / 9f, 0.046f, 0.135f),
        )
    }

    @Test
    fun photonGlowDeadAirTrimPreservesLegacyEquivalenceAndZeroBorder() {
        // 1. Disabled / zero-intensity returns exact 0 dp
        assertEquals(0f, computeGlowHaloDp(1600f, 900f, glowActive = false, glow = 0.72f), 1e-4f)
        assertEquals(0f, computeGlowHaloDp(1600f, 900f, glowActive = true, glow = 0.0f), 1e-4f)
        assertEquals(0.56f, PHOTON_GLOW_DEAD_AIR_SCALE, 1e-6f)

        // 2. Across all 4 aspect ratios & intensities (5% / 72% / 100%), halo equals exact legacy * 0.56f
        val aspectCases =
            listOf(
                1600f to 900f,  // 16:9 standard cinema
                1600f to 670f,  // 2.39:1 Cinemascope (3840x1608)
                1000f to 562f,  // compact 16:9
                506f to 900f,   // 9:16 portrait
            )
        val intensities = listOf(0.05f, 0.72f, 1.0f)
        for ((vw, vh) in aspectCases) {
            var prevHalo = 0f
            for (s in intensities) {
                val expectedLegacy = (minOf(vw, vh).coerceAtLeast(120f) * (0.28f + 0.30f * s)).coerceIn(64f, 400f)
                val expectedTrimmed = expectedLegacy * PHOTON_GLOW_DEAD_AIR_SCALE
                val halo = computeGlowHaloDp(vw, vh, glowActive = true, glow = s)
                assertEquals("Halo for ${vw}x${vh} @ $s must equal legacy * 0.56f", expectedTrimmed, halo, 1e-4f)
                assertTrue("Halo must stay in [35.84, 224.0] dp, got $halo", halo in 35.84f..224.0f)
                assertTrue("Halo must be monotonic with intensity ($halo >= $prevHalo)", halo >= prevHalo - 1e-4f)
                prevHalo = halo
            }
        }
        // Spot-check key physical dimensions & clamps (dead air cut by 44% on all 4 sides)
        assertEquals(224.0f, computeGlowHaloDp(1600f, 900f, glowActive = true, glow = 0.72f), 0.01f)
        assertEquals(224.0f, computeGlowHaloDp(1600f, 900f, glowActive = true, glow = 1.0f), 0.01f)
        assertEquals(186.10f, computeGlowHaloDp(1600f, 670f, glowActive = true, glow = 0.72f), 0.05f)
        assertEquals(156.10f, computeGlowHaloDp(1000f, 562f, glowActive = true, glow = 0.72f), 0.05f)
        assertEquals(140.55f, computeGlowHaloDp(506f, 900f, glowActive = true, glow = 0.72f), 0.05f)
        assertEquals(35.84f, computeGlowHaloDp(320f, 180f, glowActive = true, glow = 0.05f), 0.01f)

        // 3. Outer envelope matches legacy quintic 1:1 for outDist <= 0.80 and hits exact 0.0f at outDist >= 0.95
        for (d in listOf(0.0f, 0.20f, 0.40f, 0.60f, 0.80f)) {
            val dLegacy = d * PHOTON_GLOW_DEAD_AIR_SCALE
            val envT = ((0.86f - dLegacy) / 0.86f).coerceIn(0f, 1f)
            val legacyEnv = envT * envT * envT * (envT * (envT * 6f - 15f) + 10f) * (0.28f + 0.72f * envT)
            assertEquals("Envelope at outDist=$d must match legacy at dLegacy=$dLegacy 1:1", legacyEnv, computePhotonGlowOuterEnvelope(d), 1e-5f)
        }
        assertTrue("Smooth safety taper at outDist=0.875 must stay strictly between 0 and outDist=0.80", computePhotonGlowOuterEnvelope(0.875f) in 0.05f..computePhotonGlowOuterEnvelope(0.80f))
        assertEquals(0f, computePhotonGlowOuterEnvelope(0.95f), 1e-6f)
        assertEquals(0f, computePhotonGlowOuterEnvelope(0.98f), 1e-6f)
        assertEquals(0f, computePhotonGlowOuterEnvelope(1.00f), 1e-6f)

        // 4. Full 128x72 pixel verification at BOTH 72% (default) and 100% intensity across all 4 aspect ratios
        val vividField =
            AmbientField(
                FloatArray(AmbientField.FLOAT_COUNT) { idx ->
                    when (idx % 3) {
                        0 -> 0.95f
                        1 -> 0.55f
                        else -> 0.15f
                    }
                },
                Rgb(0.95f, 0.55f, 0.15f),
            )
        val renderer = PhotonGlowBitmapRenderer()
        for (intensity in listOf(0.72f, 1.0f)) {
            for ((vw, vh) in aspectCases) {
                val halo = computeGlowHaloDp(vw, vh, glowActive = true, glow = intensity)
                val padX = (halo / (vw + halo * 2f)).coerceIn(0.04f, 0.40f)
                val padY = (halo / (vh + halo * 2f)).coerceIn(0.04f, 0.40f)
                val asp = vw / vh
                val pixels =
                    renderer.renderPixels(
                        field = vividField,
                        intensity = intensity,
                        padXFrac = padX,
                        padYFrac = padY,
                        aspect = asp,
                        cornerNorm = cornerNormForLevel(0),
                        featherNorm = featherNormForLevel(2),
                    )
                assertNotNull("Rendered glow pixels must be non-null for ${vw}x${vh} @ $intensity", pixels)
                val pxArr = pixels!!
                val w = renderer.bufW
                val h = renderer.bufH

                // (a) Every pixel on all 4 outermost edges MUST have EXACT alpha == 0 (zero hard border!)
                for (x in 0 until w) {
                    assertEquals("Top border x=$x must be transparent (${vw}x${vh}@$intensity)", 0, pxArr[x] ushr 24)
                    assertEquals("Bottom border x=$x must be transparent (${vw}x${vh}@$intensity)", 0, pxArr[(h - 1) * w + x] ushr 24)
                }
                for (y in 0 until h) {
                    assertEquals("Left border y=$y must be transparent (${vw}x${vh}@$intensity)", 0, pxArr[y * w] ushr 24)
                    assertEquals("Right border y=$y must be transparent (${vw}x${vh}@$intensity)", 0, pxArr[y * w + (w - 1)] ushr 24)
                }

                // (b) Every pixel with outDist >= 0.95 MUST also have EXACT alpha == 0, while mid-outer ring
                //     (outDist in 0.40..0.60, mapping to legacy 0.22..0.34) preserves rich legacy bloom energy
                val innerW = 1f - 2f * padX
                val innerH = 1f - 2f * padY
                var midOuterSum = 0f
                var midOuterCount = 0
                var midOuterPeak = 0f
                for (y in 0 until h) {
                    val vRaw = ((y + 0.5f) / h - padY) / innerH
                    for (x in 0 until w) {
                        val uRaw = ((x + 0.5f) / w - padX) / innerW
                        val d =
                            computePhotonGlowRoundedOutDist(
                                uRaw = uRaw,
                                vRaw = vRaw,
                                padXFrac = padX,
                                padYFrac = padY,
                                aspect = asp,
                                cornerNorm = cornerNormForLevel(0),
                                featherNorm = featherNormForLevel(2),
                            )
                        val alphaF = (pxArr[y * w + x] ushr 24) / 255f
                        if (d >= 0.95f) {
                            assertEquals("outDist=$d >= 0.95 at ($x,$y) must have alpha == 0", 0, pxArr[y * w + x] ushr 24)
                        } else if (d in 0.40f..0.60f) {
                            midOuterSum += alphaF
                            midOuterCount++
                            if (alphaF > midOuterPeak) midOuterPeak = alphaF
                        }
                    }
                }
                assertTrue("Expected mid-outer samples for ${vw}x${vh} @ $intensity", midOuterCount > 0)
                val midOuterMean = midOuterSum / midOuterCount
                val minMean = if (intensity >= 0.99f) 0.14f else 0.10f
                val minPeak = if (intensity >= 0.99f) 0.22f else 0.16f
                assertTrue(
                    "Mid-outer ring (outDist 0.40..0.60) mean alpha must stay rich (>=$minMean) for ${vw}x${vh} @ $intensity, got $midOuterMean",
                    midOuterMean >= minMean,
                )
                assertTrue(
                    "Mid-outer ring (outDist 0.40..0.60) peak alpha must stay rich (>=$minPeak) for ${vw}x${vh} @ $intensity, got $midOuterPeak",
                    midOuterPeak >= minPeak,
                )

                // (c) Symmetric 4-edge bloom check at mid-outer band (outDist ~ 0.45, i.e., 55% inward from outer edge)
                val midX = w / 2
                val midY = h / 2
                val yAboveVideo = ((padY * 0.55f) * h).toInt().coerceIn(1, h - 2)
                val yBelowVideo = ((1f - padY * 0.55f) * h).toInt().coerceIn(1, h - 2)
                val xLeftVideo = ((padX * 0.55f) * w).toInt().coerceIn(1, w - 2)
                val xRightVideo = ((1f - padX * 0.55f) * w).toInt().coerceIn(1, w - 2)
                val topAlpha = (pxArr[yAboveVideo * w + midX] ushr 24) / 255f
                val botAlpha = (pxArr[yBelowVideo * w + midX] ushr 24) / 255f
                val leftAlpha = (pxArr[midY * w + xLeftVideo] ushr 24) / 255f
                val rightAlpha = (pxArr[midY * w + xRightVideo] ushr 24) / 255f
                assertTrue("Top mid-outer ring must stay luminous (>0.12) for ${vw}x${vh}@$intensity, got $topAlpha", topAlpha > 0.12f)
                assertTrue("Bottom mid-outer ring must stay luminous (>0.12) for ${vw}x${vh}@$intensity, got $botAlpha", botAlpha > 0.12f)
                assertTrue("Left mid-outer ring must stay luminous (>0.12) for ${vw}x${vh}@$intensity, got $leftAlpha", leftAlpha > 0.12f)
                assertTrue("Right mid-outer ring must stay luminous (>0.12) for ${vw}x${vh}@$intensity, got $rightAlpha", rightAlpha > 0.12f)
                assertEquals("Top & bottom halos must be symmetric", topAlpha, botAlpha, 0.08f)
                assertEquals("Left & right halos must be symmetric", leftAlpha, rightAlpha, 0.08f)
            }
        }
    }

    @Test
    fun authReaderRandomSeekProbesAvoidPrefetchStorm() {
        val totalSize = 16L * 1024L * 1024L // 16 MiB virtual ISO
        val requestRanges = java.util.Collections.synchronizedList(mutableListOf<Long>())
        val server = java.net.ServerSocket(0)
        val worker =
            Thread {
                while (!server.isClosed) {
                    val sock = runCatching { server.accept() }.getOrNull() ?: break
                    Thread {
                        sock.use { s ->
                            val reader = java.io.BufferedReader(java.io.InputStreamReader(s.getInputStream()))
                            var line = reader.readLine() ?: return@use
                            var rangeHdr = ""
                            while (line.isNotEmpty()) {
                                if (line.startsWith("Range:", ignoreCase = true)) {
                                    rangeHdr = line.substringAfter(':').trim()
                                }
                                line = reader.readLine() ?: break
                            }
                            val m = Regex("bytes=(\\d+)-(\\d+)").find(rangeHdr) ?: return@use
                            val a = m.groupValues[1].toLong()
                            val z = minOf(m.groupValues[2].toLong(), totalSize - 1L)
                            val len = (z - a + 1L).toInt()
                            requestRanges.add(len.toLong())
                            val resp =
                                "HTTP/1.1 206 Partial Content\r\n" +
                                    "Content-Type: application/octet-stream\r\n" +
                                    "Content-Range: bytes $a-$z/$totalSize\r\n" +
                                    "Content-Length: $len\r\n" +
                                    "Connection: close\r\n\r\n"
                            val out = s.getOutputStream()
                            out.write(resp.toByteArray())
                            out.write(ByteArray(len) { 0x47 })
                            out.flush()
                        }
                    }.start()
                }
            }.apply {
                isDaemon = true
                start()
            }
        try {
            val ar = AuthReader("http://127.0.0.1:${server.localPort}/aquaman.iso", emptyMap())
            val probe = ByteArray(48 * 1024)
            // Simulate 3 distant random binary-search probes (0 -> 8 MiB -> 4 MiB)
            assertEquals(probe.size, ar.readAt(0L, probe, probe.size))
            assertEquals(probe.size, ar.readAt(8L * 1024 * 1024, probe, probe.size))
            assertEquals(probe.size, ar.readAt(4L * 1024 * 1024, probe, probe.size))
            Thread.sleep(120L)
            assertEquals("Random 48 KiB probes must not spawn background prefetch storms", 3L, ar.httpRequestCount())
            assertTrue(
                "Each random probe must use bounded 256 KiB window, got $requestRanges",
                requestRanges.all { it <= 256L * 1024L },
            )
            ar.cancelPending()
        } finally {
            runCatching { server.close() }
        }
    }

    @Test
    fun mvcAutoCropDefaultsOnWhile2dHdrAutoCropStaysOffAndResetsOnReopen() {
        val fresh = Prefs()
        // 3D MVC defaults ON (0) so baked-in 2.39:1 Blu-ray letterbox bars never swallow rounded feathering
        assertTrue(isAutoCropEnabledForMode(fresh, isMvc3d = true))
        // 2D / Media3 HDR stays OFF (1) by default to preserve 100% zero-copy P010 passthrough
        assertFalse(isAutoCropEnabledForMode(fresh, isMvc3d = false))

        // In-session toggling works independently for 3D MVC and 2D
        val mvcOff = fresh.copy(mvcAutoCrop = 1, autoCrop = 0)
        assertFalse(isAutoCropEnabledForMode(mvcOff, isMvc3d = true))
        assertTrue(isAutoCropEnabledForMode(mvcOff, isMvc3d = false))

        // Tier 1: autoCrop & mvcAutoCrop NEVER persist across opens — always reset to default!
        val global = extractGlobalCinemaPrefs(mvcOff)
        val reopened = applyGlobalCinemaPrefs(mvcOff, global)
        assertTrue(isAutoCropEnabledForMode(reopened, isMvc3d = true))
        assertFalse(isAutoCropEnabledForMode(reopened, isMvc3d = false))

        // Legacy v1.0.26 JSON with mvcAutoCrop=1 & autoCrop=0 also resets cleanly on open
        val legacyGlobal =
            com.google.gson.Gson()
                .fromJson("""{"autoCrop":0,"mvcAutoCrop":1,"autoCropDefaultVersion":2}""", GlobalCinemaPrefs::class.java)
        val appliedLegacy = applyGlobalCinemaPrefs(Prefs(), legacyGlobal)
        assertTrue(isAutoCropEnabledForMode(appliedLegacy, isMvc3d = true))
        assertFalse(isAutoCropEnabledForMode(appliedLegacy, isMvc3d = false))
    }

    @Test
    fun distinctVersionLabelsDifferentiates4kDvVs3dIsoSame4kEditionsAndLongPrefixes() {
        // 1. Real-world Emby multi-version JSON: 4K Dolby Vision MKV vs 1080P 3D MVC ISO
        val itemJson =
            JSONObject(
                """
                {
                  "Id": "aq1",
                  "Name": "海王",
                  "Type": "Movie",
                  "MediaSources": [
                    {
                      "Id": "ms_4k_dv",
                      "Name": "Aquaman.2018.2160p.UHD.BluRay.REMUX.HEVC.DV.TrueHD.7.1.Atmos",
                      "Container": "mkv",
                      "Path": "/movies/Aquaman/Aquaman.2018.2160p.DV.mkv",
                      "Size": 69800000000,
                      "Bitrate": 68000000,
                      "MediaStreams": [
                        {"Type":"Video","Codec":"hevc","Width":3840,"Height":2160,"VideoRangeType":"DOVI"},
                        {"Type":"Audio","Codec":"truehd","Channels":8,"DisplayTitle":"English TrueHD 7.1 Atmos"}
                      ]
                    },
                    {
                      "Id": "ms_3d_iso",
                      "Name": "Aquaman.2018.1080p.3D.BluRay.MVC.DTS-HD.MA.5.1",
                      "Container": "iso",
                      "VideoType": "Iso",
                      "Path": "/movies/Aquaman/Aquaman.2018.3D.iso",
                      "Size": 49500000000,
                      "Bitrate": 42000000,
                      "MediaStreams": [
                        {"Type":"Video","Codec":"h264","Width":1920,"Height":1080},
                        {"Type":"Audio","Codec":"dts","Channels":6,"DisplayTitle":"English DTS-HD MA 5.1"}
                      ]
                    }
                  ]
                }
                """.trimIndent()
            )
        val sources = itemJson.getJSONArray("MediaSources")
        val parsedVersions =
            (0 until sources.length()).map { idx ->
                val v = sources.getJSONObject(idx)
                parseEmbyEntry(
                    "http://emby.local",
                    JSONObject(itemJson.toString()).put("MediaSources", org.json.JSONArray().put(v)),
                ).copy(name = v.optString("Name"))
            }
        val labelsA = buildDistinctVersionLabels(parsedVersions)
        assertEquals(2, labelsA.size)
        assertEquals("4K 杜比视界", labelsA[0].primary)
        assertTrue(labelsA[0].secondary.contains("HEVC") && labelsA[0].secondary.contains("Atmos"))
        assertEquals("3D MVC 原盘", labelsA[1].primary)
        assertTrue(labelsA[1].secondary.contains("1080P"))

        // 2. Same 4K HDR10 differing by Remux / size / bitrate
        val same4k =
            listOf(
                Entry(
                    id = "m1",
                    name = "Dune.2021.2160p.HDR10.REMUX.HEVC.mkv",
                    version = "v1",
                    size = 66_000_000_000L,
                    versionSpec =
                        VersionSpec(
                            rawName = "Dune.2021.2160p.HDR10.REMUX.HEVC",
                            resolution = "4K",
                            hdrLabel = "HDR10",
                            videoCodec = "HEVC",
                            audioLabel = "TrueHD 7.1",
                            sizeBytes = 66_000_000_000L,
                            bitrateBps = 62_000_000L,
                        ),
                ),
                Entry(
                    id = "m1",
                    name = "Dune.2021.2160p.HDR10.WEB-DL.HEVC.mkv",
                    version = "v2",
                    size = 19_500_000_000L,
                    versionSpec =
                        VersionSpec(
                            rawName = "Dune.2021.2160p.HDR10.WEB-DL.HEVC",
                            resolution = "4K",
                            hdrLabel = "HDR10",
                            videoCodec = "HEVC",
                            audioLabel = "EAC3 5.1",
                            sizeBytes = 19_500_000_000L,
                            bitrateBps = 18_000_000L,
                        ),
                ),
            )
        val labelsB = buildDistinctVersionLabels(same4k)
        assertEquals("4K HDR10", labelsB[0].primary)
        assertEquals("4K HDR10", labelsB[1].primary)
        assertNotEquals(
            "Same-resolution/HDR versions must surface distinct diffBadge",
            labelsB[0].diffBadge,
            labelsB[1].diffBadge,
        )
        assertEquals("Remux", labelsB[0].diffBadge)

        // 3. Director's Cut vs Theatrical Cut
        val cuts =
            listOf(
                Entry(
                    id = "c1",
                    name = "Kingdom.of.Heaven.2005.2160p.DV.Directors.Cut.HEVC.mkv",
                    version = "dc",
                    size = 54_000_000_000L,
                ),
                Entry(
                    id = "c1",
                    name = "Kingdom.of.Heaven.2005.2160p.DV.Theatrical.Cut.HEVC.mkv",
                    version = "tc",
                    size = 41_000_000_000L,
                ),
            )
        val labelsC = buildDistinctVersionLabels(cuts)
        assertEquals("导演剪辑版", labelsC[0].diffBadge)
        assertEquals("剧场版", labelsC[1].diffBadge)

        // 4. Ultra-long identical prefix filenames differing only at tail
        val longPrefix =
            "The.Lord.of.the.Rings.The.Fellowship.of.the.Ring.2001.2160p.UHD.BluRay.x265.10bit.HDR10.TrueHD.7.1.Atmos-SWTYBLZ"
        val longVersions =
            listOf(
                Entry(id = "l1", name = "$longPrefix.国语配音.mkv", version = "cn", size = 40_000_000_000L),
                Entry(id = "l1", name = "$longPrefix.原声版.mkv", version = "orig", size = 40_000_000_000L),
            )
        val labelsD = buildDistinctVersionLabels(longVersions)
        assertEquals("国语配音", labelsD[0].diffBadge)
        assertEquals("原声版", labelsD[1].diffBadge)
        assertNotEquals(labelsD[0], labelsD[1])
    }

    @Test
    fun systemVolumeBidirectionalStepMappingWithMinStepAndMute() {
        // Exact integer round-trip across [0..15]
        for (step in 0..15) {
            val frac = systemVolumeStepToFraction(step, maxStep = 15, minStep = 0)
            assertEquals(step, fractionToSystemVolumeStep(frac, maxStep = 15, minStep = 0))
        }
        // Non-zero minStep support [1..15]
        assertEquals(0f, systemVolumeStepToFraction(1, maxStep = 15, minStep = 1), 1e-5f)
        assertEquals(1f, systemVolumeStepToFraction(15, maxStep = 15, minStep = 1), 1e-5f)
        assertEquals(1, fractionToSystemVolumeStep(0f, maxStep = 15, minStep = 1))
        assertEquals(8, fractionToSystemVolumeStep(0.5f, maxStep = 15, minStep = 1))
        assertEquals(15, fractionToSystemVolumeStep(1f, maxStep = 15, minStep = 1))
        assertEquals(1, fractionToSystemVolumeStep(Float.NaN, maxStep = 15, minStep = 1))

        // Mute state overrides raw step to minStep
        assertEquals(0, computeEffectiveVolumeStep(rawStep = 7, isMuted = true, minStep = 0, maxStep = 15))
        assertEquals(7, computeEffectiveVolumeStep(rawStep = 7, isMuted = false, minStep = 0, maxStep = 15))
        assertEquals(1, computeEffectiveVolumeStep(rawStep = 9, isMuted = true, minStep = 1, maxStep = 15))

        // Unmute fallback resolves safely above minStep
        assertEquals(8, resolveUnmuteVolumeStep(savedStep = 0, maxStep = 15, minStep = 1))
        assertEquals(11, resolveUnmuteVolumeStep(savedStep = 11, maxStep = 15, minStep = 1))
    }

    @Test
    fun screenSettingsVisibilityStrictlyIsolates2dAnd3d() {
        // 1. Pure 2D video: ZERO 3D options in Screen tab
        val vis2d =
            resolveScreenSettingsVisibility(
                isMvcDisc = false,
                isMvc3d = false,
                stereoMode = "2D",
                detected3dFromMetadata = false,
                isHdr = true,
            )
        assertFalse(vis2d.is3dContext)
        assertFalse(vis2d.show3dSectionInScreenTab)
        assertTrue(vis2d.showHdrToneMapInScreenTab)
        assertTrue(vis2d.showPlaybackSpeedControl)
        assertTrue(vis2d.showAssRichRenderToggle)

        // 2. 3D MVC Blu-ray: focused 3D controls, ZERO 2D-only HDR/speed/ASS clutter
        val visMvc =
            resolveScreenSettingsVisibility(
                isMvcDisc = true,
                isMvc3d = true,
                stereoMode = "3D MVC",
                detected3dFromMetadata = true,
                isHdr = false,
            )
        assertTrue(visMvc.is3dContext)
        assertTrue(visMvc.show3dSectionInScreenTab)
        assertFalse(visMvc.showHdrToneMapInScreenTab)
        assertFalse(visMvc.showPlaybackSpeedControl)
        assertFalse(visMvc.showAssRichRenderToggle)

        // 3. Auto-detected SDR 3D HSBS: shows 3D controls, hides irrelevant 2D HDR tone-map
        val visSdr3d =
            resolveScreenSettingsVisibility(
                isMvcDisc = false,
                isMvc3d = false,
                stereoMode = "HSBS",
                detected3dFromMetadata = true,
                isHdr = false,
            )
        assertTrue(visSdr3d.show3dSectionInScreenTab)
        assertFalse(visSdr3d.showHdrToneMapInScreenTab)

        // 4. Auto-detected HDR 3D FSBS: keeps both 3D controls and HDR tone-map
        val visHdr3d =
            resolveScreenSettingsVisibility(
                isMvcDisc = false,
                isMvc3d = false,
                stereoMode = "FSBS",
                detected3dFromMetadata = true,
                isHdr = true,
            )
        assertTrue(visHdr3d.show3dSectionInScreenTab)
        assertTrue(visHdr3d.showHdrToneMapInScreenTab)
    }

    @Test
    fun biliAutoPaginationPullRefreshAndFileBrowserViews() {
        // Auto-pagination triggers 2 rows ahead of bottom and guards against reentrancy/errors
        assertTrue(
            shouldTriggerAutoLoadMore(
                lastVisibleRowIndex = 5,
                totalRowCount = 8,
                hasMore = true,
                loadingMore = false,
                refreshing = false,
                busy = false,
                loadMoreError = false,
            )
        )
        assertFalse(
            shouldTriggerAutoLoadMore(
                lastVisibleRowIndex = 4,
                totalRowCount = 8,
                hasMore = true,
                loadingMore = false,
                refreshing = false,
                busy = false,
                loadMoreError = false,
            )
        )
        assertFalse(
            shouldTriggerAutoLoadMore(
                lastVisibleRowIndex = 7,
                totalRowCount = 8,
                hasMore = true,
                loadingMore = true,
                refreshing = false,
                busy = false,
                loadMoreError = false,
            )
        )
        assertFalse(
            shouldTriggerAutoLoadMore(
                lastVisibleRowIndex = 7,
                totalRowCount = 8,
                hasMore = true,
                loadingMore = false,
                refreshing = true,
                busy = false,
                loadMoreError = false,
            )
        )
        assertFalse(
            shouldTriggerAutoLoadMore(
                lastVisibleRowIndex = 7,
                totalRowCount = 8,
                hasMore = true,
                loadingMore = false,
                refreshing = false,
                busy = false,
                loadMoreError = true,
            )
        )

        // Pull-to-refresh progress clamping
        assertEquals(0f, computePullIndicatorProgress(-10f, 82f), 1e-5f)
        assertEquals(0.5f, computePullIndicatorProgress(41f, 82f), 1e-5f)
        assertEquals(1f, computePullIndicatorProgress(140f, 82f), 1e-5f)
        assertEquals(0f, computePullIndicatorProgress(Float.NaN, 82f), 1e-5f)

        // File browser List / Grid preference, adaptive columns, badges, and dates
        assertEquals(FileViewMode.LIST, FileViewMode.fromPref(null))
        assertEquals(FileViewMode.LIST, FileViewMode.fromPref("list"))
        assertEquals(FileViewMode.GRID, FileViewMode.fromPref("grid"))
        assertEquals(FileViewMode.GRID, FileViewMode.fromPref("GRID"))
        assertTrue(computeFileGridColumns(1280f) in 4..5)
        assertTrue(computeFileGridColumns(700f) >= 2)
        assertEquals(
            listOf("3D", "ISO"),
            detectFileBadges(Entry("1", "Aquaman.2018.3D.MVC.iso", iso = true)),
        )
        assertEquals(
            listOf("MKV"),
            detectFileBadges(Entry("2", "Blade.Runner.2049.2160p.mkv")),
        )
        assertTrue(detectFileBadges(Entry("3", "Movies", folder = true)).isEmpty())
        assertEquals("", formatFileDate(0L))
        assertTrue(formatFileDate(1_700_000_000_000L).startsWith("2023-11-"))
    }

    @Test
    fun embyLogoAndThemeAudioParsing() {
        val ownLogoItem =
            JSONObject(
                """
                {
                  "Id": "25228",
                  "Name": "进击的巨人",
                  "Type": "Series",
                  "ImageTags": { "Primary": "p1", "Logo": "logoTag123" }
                }
                """.trimIndent()
            )
        val parsedOwn = parseEmbyEntry("http://emby.local", ownLogoItem)
        assertTrue(parsedOwn.logo.contains("/Items/25228/Images/Logo"))
        assertTrue(parsedOwn.logo.contains("tag=logoTag123"))

        val parentLogoItem =
            JSONObject(
                """
                {
                  "Id": "ep99",
                  "Name": "第一话",
                  "Type": "Episode",
                  "ParentLogoItemId": "25228",
                  "ParentLogoImageTag": "parentLogoTag"
                }
                """.trimIndent()
            )
        val parsedParent = parseEmbyEntry("http://emby.local", parentLogoItem)
        assertTrue(parsedParent.logo.contains("/Items/25228/Images/Logo"))
        assertTrue(parsedParent.logo.contains("tag=parentLogoTag"))

        val themeJson =
            JSONObject(
                """
                {
                  "ThemeSongsResult": { "Items": [{ "Id": "song777", "Name": "theme.mp3" }] },
                  "SoundtrackSongsResult": { "Items": [] }
                }
                """.trimIndent()
            )
        assertEquals(
            "http://emby.local/Audio/song777/stream?static=true",
            parseEmbyThemeAudioUrl("http://emby.local/", themeJson),
        )
        assertEquals("", parseEmbyThemeAudioUrl("http://emby.local", JSONObject()))

        // ThemeSongsResult with MediaSources (MediaSourceId + safe audio container extension)
        val themeWithSource =
            JSONObject(
                """
                {
                  "ThemeSongsResult": {
                    "Items": [{
                      "Id": "song888",
                      "Container": "mp3",
                      "MediaSources": [{ "Id": "ms_888", "Container": "mp3" }]
                    }]
                  }
                }
                """.trimIndent()
            )
        assertEquals(
            "http://emby.local/Audio/song888/stream.mp3?static=true&MediaSourceId=ms_888",
            parseEmbyThemeAudioUrl("http://emby.local/", themeWithSource),
        )

        // ThemeVideosResult fallback when ThemeSongsResult is empty
        val themeVideoOnly =
            JSONObject(
                """
                {
                  "ThemeSongsResult": { "Items": [] },
                  "ThemeVideosResult": {
                    "Items": [{
                      "Id": "vid999",
                      "MediaSources": [{ "Id": "ms_999", "Container": "mp4" }]
                    }]
                  }
                }
                """.trimIndent()
            )
        assertEquals(
            "http://emby.local/Videos/vid999/stream.mp4?static=true&MediaSourceId=ms_999",
            parseEmbyThemeAudioUrl("http://emby.local/", themeVideoOnly),
        )

        // Emby 4.10 .strm theme sidecar mis-indexed as unnumbered Episode ("theme" / theme.strm)
        val rawEps =
            listOf(
                JSONObject(
                    """
                    {
                      "Id": "71615",
                      "Name": "theme",
                      "Type": "Episode",
                      "Path": "/data/Strm/Cloud/Anime/蓝眼武士/theme.strm",
                      "MediaSources": [{ "Id": "mediasource_71615", "Container": "strm" }]
                    }
                    """.trimIndent()
                ),
                JSONObject(
                    """
                    {
                      "Id": "71617",
                      "Name": "第一集",
                      "Type": "Episode",
                      "IndexNumber": 1,
                      "Path": "/data/Strm/Cloud/Anime/蓝眼武士/S01E01.strm"
                    }
                    """.trimIndent()
                ),
            )
        val (strmThemeUrl, cleanEps) = extractEmbyThemeFromRawEpisodes("http://emby.local/", rawEps)
        assertEquals(
            "http://emby.local/Audio/71615/stream?Static=true&MediaSourceId=mediasource_71615",
            strmThemeUrl,
        )
        assertEquals(1, cleanEps.size)
        assertEquals("71617", cleanEps[0].getString("Id"))

        // Multi-folder merged Series with empty top-level ImageTags recovers twin Series & Season artwork
        val bareSeries =
            parseEmbyEntry(
                "http://emby.local",
                JSONObject("""{"Id":"64186","Name":"赛博朋克：边缘行者","Type":"Series","ImageTags":{}}"""),
            )
        assertEquals("", bareSeries.art)
        val mergedSeasons =
            listOf(
                JSONObject(
                    """
                    {
                      "Id": "54705",
                      "Name": "第 1 季",
                      "IndexNumber": 1,
                      "SeriesId": "54621",
                      "SeriesPrimaryImageTag": "twinSeriesPosterTag",
                      "ImageTags": { "Primary": "season1PosterTag" },
                      "ParentBackdropItemId": "54621",
                      "ParentBackdropImageTags": ["twinBackdropTag"],
                      "ParentLogoItemId": "54621",
                      "ParentLogoImageTag": "twinLogoTag"
                    }
                    """.trimIndent()
                )
            )
        val recoveredSeries = resolveEmbySeriesFallbackArtwork("http://emby.local", bareSeries, mergedSeasons)
        assertTrue(recoveredSeries.art.contains("/Items/54621/Images/Primary"))
        assertTrue(recoveredSeries.art.contains("tag=twinSeriesPosterTag"))
        assertTrue(recoveredSeries.banner.contains("/Items/54621/Images/Backdrop/0"))
        assertTrue(recoveredSeries.logo.contains("/Items/54621/Images/Logo"))

        // Series without twin SeriesPrimaryImageTag falls back to Season 1 Primary poster
        val seasonOnlyFallback =
            resolveEmbySeriesFallbackArtwork(
                "http://emby.local",
                bareSeries,
                listOf(
                    JSONObject(
                        """{"Id":"54705","Name":"第 1 季","IndexNumber":1,"ImageTags":{"Primary":"s1OnlyTag"}}"""
                    )
                ),
            )
        assertTrue(seasonOnlyFallback.art.contains("/Items/54705/Images/Primary"))
        assertTrue(seasonOnlyFallback.art.contains("tag=s1OnlyTag"))
    }

    @Test
    fun v1029DisplayNamesSearchHistoryCastSkipIntroAndActivationToast() {
        // 1. Smart display file name formatting preserves decimals & H.264/H.265
        assertEquals(
            "Blade Runner 2049 2160p HDR10 TrueHD 7.1",
            formatDisplayFileName("Blade.Runner.2049.2160p.HDR10.TrueHD.7.1.mkv", isFolder = false),
        )
        assertEquals(
            "Dune Part Two 2024 H.265 Atmos 5.1",
            formatDisplayFileName("Dune_Part_Two.2024.H.265.Atmos.5.1.mp4", isFolder = false),
        )
        assertEquals(
            "4K Dolby Vision Movies",
            formatDisplayFileName("4K_Dolby.Vision.Movies", isFolder = true),
        )

        // 2. Recent search history deduplication, MRU ordering, and serialization round-trip
        val h1 = addSearchHistoryTerm(emptyList(), "进击的巨人")
        val h2 = addSearchHistoryTerm(h1, "头号玩家")
        val h3 = addSearchHistoryTerm(h2, "进击的巨人")
        assertEquals(listOf("进击的巨人", "头号玩家"), h3)
        assertEquals(h3, parseSearchHistoryPref(serializeSearchHistoryPref(h3)))

        // 3. Emby cast parsing orders Director first, followed by actors with portrait URLs
        val castItem =
            JSONObject(
                """
                {
                  "Id": "m1",
                  "People": [
                    {"Id":"p2","Name":"Tye Sheridan","Role":"Wade Watts","Type":"Actor","PrimaryImageTag":"img2"},
                    {"Id":"p1","Name":"Steven Spielberg","Type":"Director","PrimaryImageTag":"img1"}
                  ]
                }
                """.trimIndent()
            )
        val cast = parseEmbyCast("http://emby.local", castItem)
        assertEquals(2, cast.size)
        assertEquals("Steven Spielberg", cast[0].name)
        assertEquals("导演", cast[0].role)
        assertTrue(cast[0].art.contains("/Items/p1/Images/Primary"))
        assertEquals("Wade Watts", cast[1].role)

        // 4. Intro / Credits skip detection (both Emby MarkerType and named chapters)
        val markerChapters =
            listOf(
                Chapter("Intro", 10_000L, markerType = "IntroStart"),
                Chapter("Main", 100_000L, markerType = "IntroEnd"),
                Chapter("Credits", 1_300_000L, markerType = "CreditsStart"),
            )
        val introSeg = detectActiveSkipSegment(positionMs = 25_000L, durationMs = 1_440_000L, chapters = markerChapters)
        assertNotNull(introSeg)
        assertEquals("跳过片头", introSeg!!.label)
        assertEquals(100_000L, introSeg.targetMs)
        assertNull(detectActiveSkipSegment(positionMs = 120_000L, durationMs = 1_440_000L, chapters = markerChapters))
        val creditsSeg = detectActiveSkipSegment(positionMs = 1_320_000L, durationMs = 1_440_000L, chapters = markerChapters)
        assertNotNull(creditsSeg)
        assertEquals("跳过片尾", creditsSeg!!.label)

        // 5. Top-right Dolby Vision / Atmos / HDR / 3D MVC activation toast resolver
        val dvAtmos = resolvePlaybackActivationToast(HdrBadgeKind.DOLBY_VISION, hasAtmos = true, isMvc3d = false)
        assertNotNull(dvAtmos)
        assertEquals(HdrBadgeKind.DOLBY_VISION, dvAtmos!!.hdrKind)
        assertTrue(dvAtmos.hasAtmos)
        assertNull(resolvePlaybackActivationToast(HdrBadgeKind.NONE, hasAtmos = false, isMvc3d = false))
        val mvcToast = resolvePlaybackActivationToast(HdrBadgeKind.HDR10, hasAtmos = true, isMvc3d = true)
        assertNotNull(mvcToast)
        assertEquals(HdrBadgeKind.NONE, mvcToast!!.hdrKind)
        assertTrue(mvcToast.isMvc3d && mvcToast.hasAtmos)
    }

    @Test
    fun v1030HeroCarouselSelectionDedupAndPortraitFallback() {
        fun movie(id: String, name: String, hasBackdrop: Boolean, hasLogo: Boolean = false): Entry {
            val primary = "http://emby.local/Items/$id/Images/Primary?maxWidth=520&tag=p$id"
            val backdrop = "http://emby.local/Items/$id/Images/Backdrop/0?maxWidth=1600&tag=b$id"
            return Entry(
                id = id,
                name = name,
                art = primary,
                banner = if (hasBackdrop) backdrop else primary,
                itemType = "Movie",
                logo = if (hasLogo) "http://emby.local/Items/$id/Images/Logo?maxWidth=720&tag=l$id" else "",
            )
        }

        fun series(id: String, name: String, hasBackdrop: Boolean, hasLogo: Boolean = false): Entry {
            val primary = "http://emby.local/Items/$id/Images/Primary?maxWidth=520&tag=p$id"
            val backdrop = "http://emby.local/Items/$id/Images/Backdrop/0?maxWidth=1600&tag=b$id"
            return Entry(
                id = id,
                name = name,
                art = primary,
                banner = if (hasBackdrop) backdrop else primary,
                itemType = "Series",
                logo = if (hasLogo) "http://emby.local/Items/$id/Images/Logo?maxWidth=720&tag=l$id" else "",
            )
        }

        fun episode(id: String, seriesId: String, name: String, banner: String): Entry =
            Entry(
                id = id,
                name = name,
                art = banner,
                banner = banner,
                itemType = "Episode",
                seriesId = seriesId,
            )

        // 1. Curates up to 5 deduplicated Hero items prioritizing Resume + Backdrop + ClearLogo,
        //    merging Episode with its parent Series and never duplicating the same movie.
        val m1 = movie("m1", "水行侠", hasBackdrop = true, hasLogo = true)
        val m2 = movie("m2", "头号玩家", hasBackdrop = true, hasLogo = true)
        val m3 = movie("m3", "沙丘 2", hasBackdrop = true, hasLogo = false)
        val m4 = movie("m4", "盗梦空间", hasBackdrop = true, hasLogo = false)
        val s1 = series("ser1", "进击的巨人", hasBackdrop = true, hasLogo = true)
        val s2 = series("ser2", "三体", hasBackdrop = true, hasLogo = false)
        val epOfS1 =
            episode(
                id = "ep11",
                seriesId = "ser1",
                name = "进击的巨人 · S03E01",
                banner = "http://emby.local/Items/ser1/Images/Backdrop/0?maxWidth=1280&tag=bser1",
            )

        val curated =
            selectHomeHeroEntries(
                resume = listOf(m1, epOfS1),
                latestMovies = listOf(m1, m3, m2, m4),
                allLatest = listOf(m1, m3, m2, m4, s1, s2),
                maxCount = 5,
            )
        assertEquals(5, curated.size)
        assertEquals("m1", curated[0].id)
        // Episode ep11 and Series ser1 share dedup key "series:ser1" -> only 1 entry for ser1
        assertEquals(
            1,
            curated.count { heroDedupKey(it) == "series:ser1" },
        )
        assertEquals(5, curated.map { heroDedupKey(it) }.toSet().size)
        // Movie with ClearLogo (m2) outranks movie without ClearLogo (m3)
        assertTrue(curated.indexOfFirst { it.id == "m2" } < curated.indexOfFirst { it.id == "m3" })

        // 2. Empty Resume still reliably curates 3-5 featured movies & series
        val noResume =
            selectHomeHeroEntries(
                resume = emptyList(),
                latestMovies = listOf(m3, m2, m4),
                allLatest = listOf(m3, m2, m4, s1, s2),
                maxCount = 5,
            )
        assertEquals(5, noResume.size)
        assertEquals("m2", noResume[0].id)
        assertEquals("ser1", noResume[1].id)

        // 3. Single-item library returns size 1 (indicator hidden when <= 1)
        val single =
            selectHomeHeroEntries(
                resume = emptyList(),
                latestMovies = listOf(m1),
                allLatest = listOf(m1),
                maxCount = 5,
            )
        assertEquals(1, single.size)
        assertFalse(
            shouldAutoAdvanceHeroCarousel(
                heroCount = single.size,
                isDetail = false,
                isPlayerActive = false,
                hasOverlay = false,
                isHeroHovered = false,
                scrollFrac = 0f,
            )
        )

        // 4. Portrait-only fallback library (no Backdrop at all) still returns entries & triggers portrait layout
        val portraitMovie = movie("p1", "独立短片", hasBackdrop = false)
        val portraitOnly =
            selectHomeHeroEntries(
                resume = emptyList(),
                latestMovies = listOf(portraitMovie),
                allLatest = listOf(portraitMovie),
                maxCount = 5,
            )
        assertEquals(1, portraitOnly.size)
        assertFalse(hasWideBackdropArt(portraitMovie))
        assertTrue(shouldUsePortraitHeroLayout(portraitMovie))

        // True widescreen Backdrop -> normal full-bleed Hero
        assertTrue(hasWideBackdropArt(m1))
        assertFalse(shouldUsePortraitHeroLayout(m1))
        // Runtime bitmap dimensions override: portrait bitmap (1000x1500) forces portrait fallback even on custom URL
        assertTrue(shouldUsePortraitHeroLayout(m1, bannerWidth = 1000, bannerHeight = 1500))
        assertFalse(shouldUsePortraitHeroLayout(portraitMovie, bannerWidth = 1920, bannerHeight = 1080))
        // Episode primary still (16:9) vs fallback to Series Primary portrait poster
        val epStill =
            episode("ep2", "ser2", "第 2 集", "http://emby.local/Items/ep2/Images/Primary?maxWidth=720&tag=t2")
        val epSeriesPosterFallback =
            episode("ep3", "ser2", "第 3 集", "http://emby.local/Items/ser2/Images/Primary?maxWidth=520&tag=sp2")
        assertTrue(hasWideBackdropArt(epStill))
        assertFalse(shouldUsePortraitHeroLayout(epStill))
        assertFalse(hasWideBackdropArt(epSeriesPosterFallback))
        assertTrue(shouldUsePortraitHeroLayout(epSeriesPosterFallback))

        // 5. Carousel auto-advance pause guards & wrap-around index stepping
        assertTrue(
            shouldAutoAdvanceHeroCarousel(
                heroCount = 4,
                isDetail = false,
                isPlayerActive = false,
                hasOverlay = false,
                isHeroHovered = false,
                scrollFrac = 0.1f,
            )
        )
        assertFalse(
            shouldAutoAdvanceHeroCarousel(
                heroCount = 4,
                isDetail = false,
                isPlayerActive = false,
                hasOverlay = false,
                isHeroHovered = true,
                scrollFrac = 0f,
            )
        )
        assertFalse(
            shouldAutoAdvanceHeroCarousel(
                heroCount = 4,
                isDetail = false,
                isPlayerActive = false,
                hasOverlay = false,
                isHeroHovered = false,
                scrollFrac = 0.5f,
            )
        )
        assertFalse(
            shouldAutoAdvanceHeroCarousel(
                heroCount = 4,
                isDetail = false,
                isPlayerActive = true,
                hasOverlay = false,
                isHeroHovered = false,
                scrollFrac = 0f,
            )
        )
        assertEquals(0, stepHeroCarouselIndex(4, +1, 5))
        assertEquals(4, stepHeroCarouselIndex(0, -1, 5))
        assertEquals(2, stepHeroCarouselIndex(1, +1, 5))
    }

    @Test
    fun v1030TopNavLibraryOverflowAndRemainingWatchTime() {
        val libs5 =
            listOf(
                NavigationNode("l1", "电影", "movies"),
                NavigationNode("l2", "电视", "tvshows"),
                NavigationNode("l3", "动画", "tvshows"),
                NavigationNode("l4", "纪录片", "movies"),
                NavigationNode("l5", "合集", "boxsets"),
            )
        // <= 5 libraries: zero visual change, no overflow button
        val p5 = partitionNavLibraryNodes(libs5, activeNodeId = "l5")
        assertFalse(p5.hasOverflow)
        assertEquals(5, p5.visibleNodes.size)
        assertTrue(p5.overflowNodes.isEmpty())
        assertNull(p5.activeOverflowNode)

        val p3 = partitionNavLibraryNodes(libs5.take(3), activeNodeId = "l1")
        assertFalse(p3.hasOverflow)
        assertEquals(3, p3.visibleNodes.size)

        // > 5 libraries: keeps first 4 inline + remaining in overflow popover
        val libs7 =
            libs5 +
                listOf(
                    NavigationNode("l6", "4K 蓝光原盘", "movies"),
                    NavigationNode("l7", "演唱会", "movies"),
                )
        val p7InlineSelected = partitionNavLibraryNodes(libs7, activeNodeId = "l2")
        assertTrue(p7InlineSelected.hasOverflow)
        assertEquals(listOf("l1", "l2", "l3", "l4"), p7InlineSelected.visibleNodes.map { it.id })
        assertEquals(listOf("l5", "l6", "l7"), p7InlineSelected.overflowNodes.map { it.id })
        assertNull(p7InlineSelected.activeOverflowNode)

        // Selecting a hidden library surfaces its name as active overflow state
        val p7OverflowSelected = partitionNavLibraryNodes(libs7, activeNodeId = "l6")
        assertTrue(p7OverflowSelected.hasOverflow)
        assertEquals("4K 蓝光原盘", p7OverflowSelected.activeOverflowNode?.name)

        // Remaining watch time formatting for Continue Watching cards
        assertEquals("", formatRemainingWatchTime(progressMs = 0L, durationMs = 7_200_000L))
        assertEquals("", formatRemainingWatchTime(progressMs = 1_200_000L, durationMs = 0L))
        assertEquals("剩余 42 分钟", formatRemainingWatchTime(progressMs = 1_080_000L, durationMs = 3_600_000L))
        assertEquals("剩余 1 小时 15 分", formatRemainingWatchTime(progressMs = 900_000L, durationMs = 5_400_000L))
        assertEquals("剩余 2 小时", formatRemainingWatchTime(progressMs = 600_000L, durationMs = 7_800_000L))
        assertEquals("即将播完", formatRemainingWatchTime(progressMs = 3_560_000L, durationMs = 3_600_000L))
        assertEquals("即将播完", formatRemainingWatchTime(progressMs = 3_700_000L, durationMs = 3_600_000L))
    }

    @Test
    fun v1031EmbyStrmPlaybackInfoAndStreamPath() {
        val base = "https://emby.example.com/"

        // 1. Safe whitelisted single video containers append .{ext}
        assertEquals(
            "https://emby.example.com/Videos/101/stream.mkv",
            buildEmbyStreamPath(base, "101", "ms_101", isIso = false, container = "mkv"),
        )
        assertEquals(
            "https://emby.example.com/Videos/101/stream.mp4",
            buildEmbyStreamPath(base, "101", "ms_101", isIso = false, container = "  MP4 "),
        )
        assertEquals(
            "https://emby.example.com/Videos/101/stream.m2ts",
            buildEmbyStreamPath(base, "101", "ms_101", isIso = false, container = "m2ts"),
        )

        // 2. strm, iso, blank, composite comma-separated, and invalid containers MUST NOT append suffix
        for (unsafe in listOf(null, "", "   ", "strm", "STRM", "iso", "ISO", "mov,mp4,m4a,3gp", "mp4/evil", "../mkv", "flac")) {
            assertNull("Expected unsafe container '$unsafe' to be rejected", normalizeEmbyStreamContainer(unsafe))
            assertEquals(
                "https://emby.example.com/Videos/101/stream",
                buildEmbyStreamPath(base, "101", "ms_101", isIso = false, container = unsafe),
            )
        }

        // 3. ISO path stays 100% untouched regardless of container value
        assertEquals(
            "https://emby.example.com/Items/71887/Download",
            buildEmbyStreamPath(base, "71887", "mediasource_71887", isIso = true, container = "iso"),
        )
        assertEquals(
            "https://emby.example.com/Items/71887/Download",
            buildEmbyStreamPath(base, "71887", "mediasource_71887", isIso = true, container = "mkv"),
        )

        // 4. PlaybackInfo MediaSources take priority when matching preferredVersionId
        val itemV1 = JSONObject().put("Id", "ms_v1").put("Container", "strm").put("Path", "/media/movie.strm")
        val itemV2 = JSONObject().put("Id", "ms_v2").put("Container", "mkv").put("Path", "/media/movie_4k.mkv")
        val pbV1 =
            JSONObject()
                .put("Id", "ms_v1")
                .put("Container", "mkv")
                .put("DirectStreamUrl", "/Videos/101/stream.mkv?Static=true&MediaSourceId=ms_v1")
        val pbV2 =
            JSONObject()
                .put("Id", "ms_v2")
                .put("Container", "mp4")
                .put("DirectStreamUrl", "https://cdn.example.com/302-signed/v2.mp4")

        val matchedFromPb =
            selectPreferredEmbyMediaSource(
                itemSources = listOf(itemV1, itemV2),
                playbackInfoSources = listOf(pbV1, pbV2),
                preferredVersionId = "ms_v1",
            )
        assertEquals("mkv", matchedFromPb?.optString("Container"))
        assertEquals(
            "/Videos/101/stream.mkv?Static=true&MediaSourceId=ms_v1",
            matchedFromPb?.optString("DirectStreamUrl"),
        )

        // When preferred version is missing from PlaybackInfo, fall back to /Items/{id} matching version
        val fallbackItemMatch =
            selectPreferredEmbyMediaSource(
                itemSources = listOf(itemV1, itemV2),
                playbackInfoSources = listOf(pbV1),
                preferredVersionId = "ms_v2",
            )
        assertEquals("ms_v2", fallbackItemMatch?.optString("Id"))
        assertEquals("/media/movie_4k.mkv", fallbackItemMatch?.optString("Path"))

        // When PlaybackInfo failed/empty, cleanly fall back to /Items/{id}
        val fallbackOnError =
            selectPreferredEmbyMediaSource(
                itemSources = listOf(itemV1, itemV2),
                playbackInfoSources = emptyList(),
                preferredVersionId = "ms_v2",
            )
        assertEquals("ms_v2", fallbackOnError?.optString("Id"))

        // When preferredVersionId is blank, prefer first PlaybackInfo source over item source
        val blankPreferred =
            selectPreferredEmbyMediaSource(
                itemSources = listOf(itemV1),
                playbackInfoSources = listOf(pbV1),
                preferredVersionId = "",
            )
        assertEquals("mkv", blankPreferred?.optString("Container"))
    }

    @Test
    fun offlineIndexAtomicPersistenceRoundTripsAllMetadata() {
        val root = java.nio.file.Files.createTempDirectory("pv_offline_test").toFile()
        try {
            val taskId = offlineTaskId("src_emby", "item_42", "ms_dv")
            val task =
                OfflineTask(
                    taskId = taskId,
                    sourceId = "src_emby",
                    sourceKind = Kind.EMBY.name,
                    sourceName = "家庭 Emby",
                    itemId = "item_42",
                    versionId = "ms_dv",
                    title = "阿凡达 · 3D 原盘",
                    subtitle = "S01E02",
                    note = "离线测试元数据",
                    itemType = "Episode",
                    seriesId = "series_9",
                    seriesName = "测试剧集",
                    seasonId = "season_1",
                    seasonName = "第 1 季",
                    seasonNumber = 1,
                    episodeNumber = 2,
                    durationMs = 5_400_000L,
                    year = 2025,
                    rating = "8.7",
                    tags = listOf("4K", "DV", "BD ISO", "3D"),
                    colorHint =
                        VideoColorHint(
                            sampleMimeType = MimeTypes.VIDEO_DOLBY_VISION,
                            codecs = "dvhe.08.06",
                            colorSpace = C.COLOR_SPACE_BT2020,
                            colorTransfer = C.COLOR_TRANSFER_ST2084,
                            colorRange = C.COLOR_RANGE_LIMITED,
                            hdrFormatTag = "DV",
                        ),
                    isIso = true,
                    mediaExt = "iso",
                    mediaFileName = "media.iso",
                    posterFileName = "poster.jpg",
                    remoteUrl = "http://127.0.0.1:8096/Items/item_42/Download",
                    localSubs =
                        listOf(
                            LocalSubtitleRecord(
                                localRelativePath = "subs/sub_0.ass",
                                label = "简中特效 (ASS)",
                                language = "chi",
                                mimeType = MimeTypes.TEXT_SSA,
                                codec = "ass",
                                isDefault = true,
                            ),
                            LocalSubtitleRecord(
                                localRelativePath = "subs/sub_1.sup",
                                label = "原盘图形 (PGS)",
                                language = "chi",
                                mimeType = MimeTypes.APPLICATION_PGS,
                                codec = "pgssub",
                            ),
                        ),
                    status = OfflineStatus.COMPLETED,
                    downloadedBytes = 4_294_967_296L,
                    totalBytes = 4_294_967_296L,
                    createdAtMs = 1_700_000_000_000L,
                    updatedAtMs = 1_700_000_120_000L,
                    completedAtMs = 1_700_000_120_000L,
                )

            val taskDir = java.io.File(root, taskId)
            OfflineIndexStore.saveTaskIndex(taskDir, task)
            assertTrue("Atomic index.json must exist", java.io.File(taskDir, "index.json").isFile)
            assertFalse("Temp file must be cleaned up after atomic rename", java.io.File(taskDir, "index.json.tmp").exists())

            val loaded = OfflineIndexStore.loadAllTasks(root)
            assertEquals(1, loaded.size)
            val rt = loaded.single()
            assertEquals(taskId, rt.taskId)
            assertEquals(OfflineStatus.COMPLETED, rt.status)
            assertTrue(rt.isIso)
            assertEquals("media.iso", rt.mediaFileName)
            assertEquals(1, rt.seasonNumber)
            assertEquals(2, rt.episodeNumber)
            assertEquals("DV", rt.colorHint?.hdrFormatTag)
            assertEquals(C.COLOR_TRANSFER_ST2084, rt.colorHint?.colorTransfer)
            assertEquals(2, rt.localSubs.size)
            assertEquals("subs/sub_0.ass", rt.localSubs[0].localRelativePath)
            assertEquals("subs/sub_1.sup", rt.localSubs[1].localRelativePath)
            assertEquals(4_294_967_296L, rt.downloadedBytes)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun offlineStorageSpaceGateEnforcesTwoGiBSafetyMargin() {
        val gib = 1024L * 1024L * 1024L
        // Exact boundary: 3 GiB movie + 2 GiB safety = 5 GiB required -> 5 GiB available passes
        val exactOk = checkOfflineStorageSpace(remainingDownloadBytes = 3L * gib, availableBytes = 5L * gib)
        assertTrue(exactOk.allowed)
        assertEquals(5L * gib, exactOk.requiredBytes)
        assertEquals(0L, exactOk.deficitBytes)

        // 1 byte below 5 GiB -> rejected with clear Chinese message
        val shortByOne = checkOfflineStorageSpace(remainingDownloadBytes = 3L * gib, availableBytes = 5L * gib - 1L)
        assertFalse(shortByOne.allowed)
        assertEquals(1L, shortByOne.deficitBytes)
        assertTrue("Message must explain insufficient space", shortByOne.message.contains("剩余空间不足"))

        // Unknown total size (0 remaining) still requires 2 GiB safety headroom
        val unknownTight = checkOfflineStorageSpace(remainingDownloadBytes = 0L, availableBytes = gib)
        assertFalse(unknownTight.allowed)
        assertEquals(gib, unknownTight.deficitBytes)
    }

    @Test
    fun offlineHttpRange206And200AndExpiredLinkDecisions() {
        // 1. Valid 206 Partial Content matching requested offset -> APPEND_PARTIAL
        val d206 =
            decideHttpRangeResponse(
                statusCode = 206,
                requestedOffset = 1_048_576L,
                contentLength = 2_097_152L,
                contentRangeHeader = "bytes 1048576-3145727/3145728",
            )
        assertEquals(HttpRangeAction.APPEND_PARTIAL, d206.action)
        assertEquals(3_145_728L, d206.resolvedTotalBytes)

        // 2. Server ignored Range and returned 200 OK -> RESTART_FROM_ZERO
        val d200 =
            decideHttpRangeResponse(
                statusCode = 200,
                requestedOffset = 1_048_576L,
                contentLength = 3_145_728L,
                contentRangeHeader = null,
            )
        assertEquals(HttpRangeAction.RESTART_FROM_ZERO, d200.action)
        assertEquals(3_145_728L, d200.resolvedTotalBytes)

        // 3. Expired 115/Emby 302 link (401/403/410) -> REFRESH_URL_AND_RETRY without restarting from 0
        for (code in listOf(401, 403, 410)) {
            val expired = decideHttpRangeResponse(code, requestedOffset = 5_000_000L, contentLength = -1L)
            assertEquals("HTTP $code must trigger URL refresh", HttpRangeAction.REFRESH_URL_AND_RETRY, expired.action)
        }

        // 4. HTTP 416 when offset == total -> COMPLETE_ALREADY; when offset > total -> RESTART_FROM_ZERO
        val d416Done = decideHttpRangeResponse(416, requestedOffset = 10_000L, contentLength = -1L, contentRangeHeader = "bytes */10000")
        assertEquals(HttpRangeAction.COMPLETE_ALREADY, d416Done.action)
        assertEquals(10_000L, d416Done.resolvedTotalBytes)

        val d416Over = decideHttpRangeResponse(416, requestedOffset = 12_000L, contentLength = -1L, contentRangeHeader = "bytes */10000")
        assertEquals(HttpRangeAction.RESTART_FROM_ZERO, d416Over.action)
    }

    @Test
    fun offlineSpeedProgressNotificationFormattingAndThrottle() {
        val calc = EmaSpeedCalculator(alpha = 0.5)
        calc.reset(nowMs = 0L)
        val first = calc.recordBytes(10L * 1024L * 1024L, nowMs = 1_000L) // 10 MB/s
        assertEquals(10L * 1024L * 1024L, first)
        val second = calc.recordBytes(20L * 1024L * 1024L, nowMs = 2_000L) // EMA(10, 20) = 15 MB/s
        assertEquals(15L * 1024L * 1024L, second)

        assertEquals("28.4 MB/s", formatOfflineSpeed((28.4 * 1024 * 1024).toLong()))
        assertEquals("840 KB/s", formatOfflineSpeed(840L * 1024L))
        assertEquals("", formatOfflineSpeed(0L))

        assertEquals("正在下载 · 日落", formatNotificationTitle("日落", queuedCount = 0))
        assertEquals("正在下载 · 日落 (+2 项排队)", formatNotificationTitle("日落", queuedCount = 2))
        assertEquals("已暂停 · 日落", formatNotificationTitle("日落", queuedCount = 0, paused = true))

        val body =
            formatNotificationBody(
                downloadedBytes = (1.42 * 1024 * 1024 * 1024).toLong(),
                totalBytes = (3.38 * 1024 * 1024 * 1024).toLong(),
                speedBps = (28.4 * 1024 * 1024).toLong(),
                paused = false,
            )
        assertEquals("42% · 28.4 MB/s · 1.42 GB / 3.38 GB", body)

        val pausedBody =
            formatNotificationBody(
                downloadedBytes = (1.42 * 1024 * 1024 * 1024).toLong(),
                totalBytes = (3.38 * 1024 * 1024 * 1024).toLong(),
                speedBps = (28.4 * 1024 * 1024).toLong(),
                paused = true,
            )
        assertEquals("已暂停 · 42% · 1.42 GB / 3.38 GB", pausedBody)

        // Throttle check: blocks rapid duplicate updates within < 850ms at same %, allows on >= 850ms or >= 1% delta
        assertTrue(shouldDispatchProgressNotification(nowMs = 1_000L, lastSentMs = 0L, percent = 1, lastPercent = -1))
        assertFalse(shouldDispatchProgressNotification(nowMs = 1_200L, lastSentMs = 1_000L, percent = 1, lastPercent = 1))
        assertTrue(shouldDispatchProgressNotification(nowMs = 1_900L, lastSentMs = 1_000L, percent = 1, lastPercent = 1))
        assertTrue(shouldDispatchProgressNotification(nowMs = 1_400L, lastSentMs = 1_000L, percent = 2, lastPercent = 1))
    }

    @Test
    fun offlineLocalCachePriorityMatchAndNotificationDeepLink() {
        val tCompletedV1 =
            OfflineTask(
                taskId = "t1",
                sourceId = "emby1",
                sourceKind = "EMBY",
                sourceName = "Emby",
                itemId = "m100",
                versionId = "v1",
                title = "Movie 4K",
                status = OfflineStatus.COMPLETED,
                completedAtMs = 1000L,
            )
        val tDownloadingV2 =
            tCompletedV1.copy(taskId = "t2", versionId = "v2", status = OfflineStatus.DOWNLOADING)

        val tasks = listOf(tCompletedV1, tDownloadingV2)
        // Exact completed version hits local cache
        assertEquals("t1", findCompletedOfflineMatch(tasks, "emby1", "m100", "v1")?.taskId)
        // Still-downloading version does NOT hit local cache
        assertNull(findCompletedOfflineMatch(tasks, "emby1", "m100", "v2"))
        // Missing file on disk does NOT hit local cache
        assertNull(findCompletedOfflineMatch(tasks, "emby1", "m100", "v1", fileExists = { false }))
        // Different source does NOT cross-hit
        assertNull(findCompletedOfflineMatch(tasks, "emby2", "m100", "v1"))
        // Blank versionId matches most recent completed version
        assertEquals("t1", findCompletedOfflineMatch(tasks, "emby1", "m100", "")?.taskId)

        // Notification deep-link routing decision
        assertNull(parseOfflineDeepLink(openFlag = false, taskId = "t1"))
        val deep = parseOfflineDeepLink(openFlag = true, taskId = "  t1  ")
        assertNotNull(deep)
        assertTrue(deep!!.openOfflineDownloads)
        assertEquals("t1", deep.taskId)

        // Media & subtitle extension preservation (3D BD ISO always stays .iso)
        assertEquals("iso", resolveOfflineMediaExt(isIso = true, pathOrUrl = "http://x/Items/1/Download", container = "mkv"))
        assertEquals("mkv", resolveOfflineMediaExt(isIso = false, pathOrUrl = "http://x/Videos/1/stream.mkv?Static=true"))
        assertEquals("ass", resolveOfflineSubExt("http://x/Subtitles/3/Stream.ass", codec = "ass"))
        assertEquals("sup", resolveOfflineSubExt("http://x/Subtitles/4/Stream.sup", codec = "hdmv_pgs_subtitle"))
    }

    @Test
    fun autoPauseOnDoffDefaultsAndLegacyGsonBackwardCompatibility() {
        val gson = com.google.gson.Gson()

        // 1. Fresh defaults must be true
        assertTrue(Prefs().autoPauseOnDoff)
        assertTrue(GlobalCinemaPrefs().autoPauseOnDoff)

        // 2. Round-trip persistence through extractGlobalCinemaPrefs / applyGlobalCinemaPrefs / resolveOpenedVideoPrefs
        val disabledGlobal = extractGlobalCinemaPrefs(Prefs(autoPauseOnDoff = false))
        assertFalse(disabledGlobal.autoPauseOnDoff)
        val appliedDisabled = applyGlobalCinemaPrefs(Prefs(), disabledGlobal)
        assertFalse(appliedDisabled.autoPauseOnDoff)
        val reopenedDisabled =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = disabledGlobal,
                isBili = false,
                defaultPos = 0L,
                detectedStereo = detectStereoOnOpen(isMvc3d = false, name = "Demo.mkv"),
            )
        assertFalse(reopenedDisabled.autoPauseOnDoff)

        val enabledGlobal = extractGlobalCinemaPrefs(Prefs(autoPauseOnDoff = true))
        assertTrue(enabledGlobal.autoPauseOnDoff)
        assertTrue(applyGlobalCinemaPrefs(Prefs(autoPauseOnDoff = false), enabledGlobal).autoPauseOnDoff)

        // 3. Legacy v1.0.32 JSON without `autoPauseOnDoff` MUST deserialize as true (never zero-initialized to false!)
        val legacyV1032Json = """{"size":30.0,"envDim":0.45,"envTint":true,"pureBlack":false,"autoPlayNext":true}"""
        val directGson = gson.fromJson(legacyV1032Json, GlobalCinemaPrefs::class.java)
        assertTrue(
            "Direct Gson deserialization of legacy JSON without autoPauseOnDoff must default to true",
            directGson.autoPauseOnDoff,
        )
        val parsedLegacy = parseGlobalCinemaPrefsJson(legacyV1032Json, gson)
        assertNotNull(parsedLegacy)
        assertTrue(
            "Vault legacy JSON parser must default missing autoPauseOnDoff to true",
            parsedLegacy!!.autoPauseOnDoff,
        )

        // 4. Explicit null in JSON must also safely default to true, while explicit false/true are respected
        val nullFieldJson = """{"envDim":0.2,"autoPauseOnDoff":null}"""
        assertTrue(parseGlobalCinemaPrefsJson(nullFieldJson, gson)!!.autoPauseOnDoff)

        val explicitFalseJson = """{"envDim":0.2,"autoPauseOnDoff":false}"""
        assertFalse(parseGlobalCinemaPrefsJson(explicitFalseJson, gson)!!.autoPauseOnDoff)

        val explicitTrueJson = """{"envDim":0.2,"autoPauseOnDoff":true}"""
        assertTrue(parseGlobalCinemaPrefsJson(explicitTrueJson, gson)!!.autoPauseOnDoff)
    }

    @Test
    fun headsetPresenceDebounceAndMultiSignalStateMachine() {
        // 1. Proximity classification helper
        assertTrue(isProximitySensorNear(distanceCm = 0f, maxRangeCm = 5f))
        assertTrue(isProximitySensorNear(distanceCm = 2.5f, maxRangeCm = 5f))
        assertFalse(isProximitySensorNear(distanceCm = 5f, maxRangeCm = 5f))
        assertTrue(isProximitySensorNear(distanceCm = 0f, maxRangeCm = 1f))
        assertFalse(isProximitySensorNear(distanceCm = 1f, maxRangeCm = 1f))
        assertTrue(isProximitySensorNear(distanceCm = 4.9f, maxRangeCm = 10f))
        assertFalse(isProximitySensorNear(distanceCm = 5.0f, maxRangeCm = 10f))
        assertTrue(isProximitySensorNear(distanceCm = Float.NaN, maxRangeCm = 5f))

        // 2. Emulator / uncalibrated sensor safety: initial FAR without prior NEAR never false-triggers
        val sm = HeadsetPresenceStateMachine(debounceMs = DEFAULT_HEADSET_DOFF_DEBOUNCE_MS)
        assertFalse(sm.onProximityChanged(isNear = false, nowMs = 100L, enabled = true, isPlaying = true).shouldPause)
        assertFalse(sm.evaluatePending(nowMs = 2_000L, enabled = true, isPlaying = true).shouldPause)

        // 3. Brief headset adjustment (< 450 ms) MUST NOT trigger pause
        assertFalse(sm.onProximityChanged(isNear = true, nowMs = 3_000L, enabled = true, isPlaying = true).shouldPause)
        val jitterStart = sm.onProximityChanged(isNear = false, nowMs = 4_000L, enabled = true, isPlaying = true)
        assertFalse(jitterStart.shouldPause)
        assertEquals(450L, jitterStart.scheduleCheckInMs)
        assertFalse(sm.evaluatePending(nowMs = 4_300L, enabled = true, isPlaying = true).shouldPause)
        // Put headset back in place after 380 ms -> cancels debounce
        assertFalse(sm.onProximityChanged(isNear = true, nowMs = 4_380L, enabled = true, isPlaying = true).shouldPause)
        assertFalse(sm.evaluatePending(nowMs = 5_000L, enabled = true, isPlaying = true).shouldPause)

        // 4. Sustained headset doff (>= 450 ms) while playing triggers STRICTLY ONCE
        val doffStart = sm.onProximityChanged(isNear = false, nowMs = 10_000L, enabled = true, isPlaying = true)
        assertFalse(doffStart.shouldPause)
        assertEquals(450L, doffStart.scheduleCheckInMs)
        val beforeThreshold = sm.evaluatePending(nowMs = 10_449L, enabled = true, isPlaying = true)
        assertFalse(beforeThreshold.shouldPause)
        assertEquals(1L, beforeThreshold.scheduleCheckInMs)

        val atThreshold = sm.evaluatePending(nowMs = 10_450L, enabled = true, isPlaying = true)
        assertTrue(atThreshold.shouldPause)
        assertEquals(HeadsetDoffReason.PROXIMITY_FAR, atThreshold.reason)

        // Subsequent evaluations or secondary SCREEN_OFF during the same doff MUST NOT re-trigger
        assertFalse(sm.evaluatePending(nowMs = 11_000L, enabled = true, isPlaying = true).shouldPause)
        assertFalse(sm.onScreenOff(nowMs = 11_200L, enabled = true, isPlaying = true).shouldPause)

        // 5. Re-donning headset re-arms without auto-resuming; next doff works cleanly
        sm.onScreenOn()
        assertFalse(sm.onProximityChanged(isNear = true, nowMs = 20_000L, enabled = true, isPlaying = false).shouldPause)
        sm.onUserPlaybackStateChanged(isPlaying = true)

        // 6. Already paused (isPlaying == false): NEVER triggers on any signal
        assertFalse(sm.onScreenOff(nowMs = 21_000L, enabled = true, isPlaying = false).shouldPause)
        sm.onScreenOn()
        assertFalse(sm.onProximityChanged(isNear = false, nowMs = 22_000L, enabled = true, isPlaying = false).shouldPause)
        assertFalse(sm.evaluatePending(nowMs = 23_000L, enabled = true, isPlaying = false).shouldPause)
        sm.onProximityChanged(isNear = true, nowMs = 23_500L, enabled = true, isPlaying = false)

        // 7. Toggle disabled (enabled == false): NEVER triggers on any signal even while playing
        assertFalse(sm.onScreenOff(nowMs = 25_000L, enabled = false, isPlaying = true).shouldPause)
        sm.onScreenOn()
        assertFalse(sm.onProximityChanged(isNear = false, nowMs = 26_000L, enabled = false, isPlaying = true).shouldPause)
        assertFalse(sm.evaluatePending(nowMs = 27_000L, enabled = false, isPlaying = true).shouldPause)
        sm.onProximityChanged(isNear = true, nowMs = 27_500L, enabled = false, isPlaying = true)

        // 8. Immediate hard signal (SCREEN_OFF) when enabled && playing
        val screenOff = sm.onScreenOff(nowMs = 30_000L, enabled = true, isPlaying = true)
        assertTrue(screenOff.shouldPause)
        assertEquals(HeadsetDoffReason.SCREEN_OFF, screenOff.reason)
        sm.onScreenOn()

        // 9. Only genuine hardware doff / sleep reasons exist (never ON_STOP / ON_UNSTAGED in passthrough multi-window)
        assertEquals(
            setOf(HeadsetDoffReason.SCREEN_OFF, HeadsetDoffReason.PROXIMITY_FAR),
            HeadsetDoffReason.entries.toSet(),
        )
    }

    @Test
    fun playerCaptionBarVisibilityAndTransitionDelaySync() {
        // 1. Normal playback: visible & active -> CaptionBar shown; idle or manually hidden -> hidden
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = false,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = false,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )

        // 2. Right drawer, left 选集 wing, bottom popover (volume/speed/scene), error, countdown, scrubbing ALWAYS keep CaptionBar visible
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = true,
                locked = false,
                panel = "银幕",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "选集",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        // Bili passive danmaku stream wing does NOT force CaptionBar open when controls auto-fade
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "弹幕流",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = true,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = true,
                autoNextCountdownSec = 0,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 5,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = false,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
                isScrubbing = true,
            )
        )

        // 3. Locked state follows unlock capsule visibility directly (ignores barIdle)
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = true,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = false,
                locked = true,
                panel = "",
                leftPanel = "",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
            )
        )

        // 4. Transition delay: both explicit hide and idle fade return 0ms so AutomaticHide (~3s) runs in parallel
        assertEquals(0L, PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS)
        assertEquals(
            0L,
            resolvePlayerCaptionBarTransitionDelayMs(
                targetVisible = false,
                controlsVisible = false,
                barIdle = false,
                locked = false,
            ),
        )
        assertEquals(
            0L,
            resolvePlayerCaptionBarTransitionDelayMs(
                targetVisible = false,
                controlsVisible = true,
                barIdle = true,
                locked = false,
            ),
        )
        assertEquals(
            0L,
            resolvePlayerCaptionBarTransitionDelayMs(
                targetVisible = true,
                controlsVisible = true,
                barIdle = false,
                locked = false,
            ),
        )
        assertEquals(
            0L,
            resolvePlayerCaptionBarTransitionDelayMs(
                targetVisible = false,
                controlsVisible = false,
                barIdle = true,
                locked = true,
            ),
        )
    }

    @Test
    fun windowResizeUnlockRelockPlanAndDriftRecoveryGuard() {
        // 1. Entering player from Browse (already NonUniformResizable): resizes immediately without redundant unlock delay, then locks UniformResizable
        val enterPlayer =
            resolveWindowResizePlan(
                isPlayer = true,
                shouldApply = true,
                forcePreset = false,
                returningToBrowse = false,
                actualWidthDp = 1280,
                actualHeightDp = 760,
                targetWidthDp = 1600,
                targetHeightDp = 900,
                currentLockMode = WindowResizeLockMode.NON_UNIFORM,
            )
        assertTrue(enterPlayer.shouldResize)
        assertFalse(enterPlayer.unlockBeforeResize)
        assertEquals(0L, enterPlayer.unlockSettleDelayMs)
        assertEquals(WindowResizeLockMode.UNIFORM, enterPlayer.finalLockMode)

        // 2. Switching 16:9 -> 2.39:1 while locked UniformResizable MUST unlock NonUniformResizable first + 35ms settle, then re-lock UniformResizable
        val scopeShrink =
            resolveWindowResizePlan(
                isPlayer = true,
                shouldApply = true,
                forcePreset = false,
                returningToBrowse = false,
                actualWidthDp = 1600,
                actualHeightDp = 900,
                targetWidthDp = 1600,
                targetHeightDp = 669,
                currentLockMode = WindowResizeLockMode.UNIFORM,
            )
        assertTrue(scopeShrink.shouldResize)
        assertTrue(scopeShrink.unlockBeforeResize)
        assertEquals(WINDOW_RESIZE_UNLOCK_SETTLE_MS, scopeShrink.unlockSettleDelayMs)
        assertEquals(WindowResizeLockMode.UNIFORM, scopeShrink.finalLockMode)

        // 3. Entering player when window ALREADY matches target size: skips resize, STILL converges to UniformResizable
        val alreadyMatched =
            resolveWindowResizePlan(
                isPlayer = true,
                shouldApply = true,
                forcePreset = false,
                returningToBrowse = false,
                actualWidthDp = 1600,
                actualHeightDp = 900,
                targetWidthDp = 1600,
                targetHeightDp = 900,
                currentLockMode = WindowResizeLockMode.NON_UNIFORM,
            )
        assertFalse(alreadyMatched.shouldResize)
        assertFalse(alreadyMatched.unlockBeforeResize)
        assertEquals(WindowResizeLockMode.UNIFORM, alreadyMatched.finalLockMode)

        // 4. Returning from Player (UniformResizable) to Browse (1280x760): unlocks first + 35ms settle, stays NonUniformResizable
        val backToBrowse =
            resolveWindowResizePlan(
                isPlayer = false,
                shouldApply = true,
                forcePreset = false,
                returningToBrowse = true,
                actualWidthDp = 1600,
                actualHeightDp = 669,
                targetWidthDp = 1280,
                targetHeightDp = 760,
                currentLockMode = WindowResizeLockMode.UNIFORM,
            )
        assertTrue(backToBrowse.shouldResize)
        assertTrue(backToBrowse.unlockBeforeResize)
        assertEquals(WINDOW_RESIZE_UNLOCK_SETTLE_MS, backToBrowse.unlockSettleDelayMs)
        assertEquals(WindowResizeLockMode.NON_UNIFORM, backToBrowse.finalLockMode)

        // 5. Convergence & one-shot post-resize drift recovery (never infinite-loops!)
        assertTrue(hasWindowResizeConverged(1600, 675, 1600, 669))
        assertFalse(hasWindowResizeConverged(1600, 900, 1600, 669))

        val detached =
            evaluatePlayerWindowAspectDrift(
                actualWidthDp = 1600,
                actualHeightDp = 900,
                fittedWidthDp = 1600f,
                fittedHeightDp = 669f,
                targetWidthDp = 1600,
                targetHeightDp = 669,
                glowMarginDp = 0f,
                previousRecoverySig = "",
            )
        assertTrue(detached.drifted)
        assertTrue(detached.shouldRecover)
        assertEquals(231, detached.excessHeightDp)

        // Same stalled bounds on second pass MUST suppress recovery so no infinite loop can occur
        val repeated =
            evaluatePlayerWindowAspectDrift(
                actualWidthDp = 1600,
                actualHeightDp = 900,
                fittedWidthDp = 1600f,
                fittedHeightDp = 669f,
                targetWidthDp = 1600,
                targetHeightDp = 669,
                glowMarginDp = 0f,
                previousRecoverySig = detached.signature,
            )
        assertTrue(repeated.drifted)
        assertFalse(repeated.shouldRecover)

        // Snug converged 2.39:1 window has zero drift
        val snug =
            evaluatePlayerWindowAspectDrift(
                actualWidthDp = 1600,
                actualHeightDp = 669,
                fittedWidthDp = 1600f,
                fittedHeightDp = 669f,
                targetWidthDp = 1600,
                targetHeightDp = 669,
                glowMarginDp = 0f,
                previousRecoverySig = "",
            )
        assertFalse(snug.drifted)
        assertFalse(snug.shouldRecover)

        // Clamped ultra-wide video at minWidth/minHeight floor (640x320 with 200dp tall fitted rect) MUST NOT loop
        val clampedFloor =
            evaluatePlayerWindowAspectDrift(
                actualWidthDp = 640,
                actualHeightDp = 320,
                fittedWidthDp = 640f,
                fittedHeightDp = 200f,
                targetWidthDp = 640,
                targetHeightDp = 320,
                glowMarginDp = 0f,
                previousRecoverySig = "",
            )
        assertFalse(clampedFloor.drifted)
        assertFalse(clampedFloor.shouldRecover)

        // 6. Preserve mandatory invariants: bottomBarOffsetY == -vertInset + 14f & 2D HDR autoCrop default OFF
        val fitted = computeFittedVideoRect(1600f, 669f, rawRatio = 2.39f)
        val offsets = computePlayerAugmentOffsets(1600f, 669f, fitted)
        val vertInset = (669f - fitted.height) * 0.5f
        assertEquals(-vertInset + 14f, offsets.bottomBarOffsetY, 0.01f)
        assertFalse(isAutoCropEnabledForMode(Prefs(), isMvc3d = false))
    }

    @Test
    fun directionalSpatialCurtainWaveAxisOrientationAndMidFlightReversal() {
        // 1. Endpoint boundary guarantees: sweep=0 -> exact baseAlpha everywhere, sweep=1 -> exact 1.0 everywhere
        for (base in listOf(0f, 0.45f, 0.60f, 0.85f)) {
            for (i in 0..20) {
                val v = i / 20f
                assertEquals(
                    "sweep=0 at v=$v base=$base must equal exact baseAlpha",
                    base,
                    computeDirectionalCurtainAlphaAtV(v, sweepProgress = 0f, baseAlpha = base),
                    1e-6f,
                )
                assertEquals(
                    "sweep=1 at v=$v base=$base must equal exact 1.0f",
                    1f,
                    computeDirectionalCurtainAlphaAtV(v, sweepProgress = 1f, baseAlpha = base),
                    1e-6f,
                )
            }
        }

        // 2. Intermediate sweep states: strictly front (v=0, -Z) > equator (v=0.5, z=0) > rear (v=1, +Z)
        for (p in listOf(0.35f, 0.50f, 0.70f)) {
            val aFront = computeDirectionalCurtainAlphaAtV(0f, p, baseAlpha = 0f)
            val aSide = computeDirectionalCurtainAlphaAtV(0.5f, p, baseAlpha = 0f)
            val aRear = computeDirectionalCurtainAlphaAtV(1f, p, baseAlpha = 0f)
            assertTrue(
                "At sweep=$p expected strict front > side > rear, got front=$aFront side=$aSide rear=$aRear",
                aFront > aSide && aSide > aRear,
            )
            // Monotonically non-increasing across the full meridian v in [0..1]
            var prevAlpha = 2f
            for (i in 0..50) {
                val v = i / 50f
                val a = computeDirectionalCurtainAlphaAtV(v, p, baseAlpha = 0f)
                assertTrue("Curtain alpha must never increase from front to rear at p=$p v=$v", a <= prevAlpha + 1e-6f)
                prevAlpha = a
            }
        }

        // 3. Reverse sweep (closing Pure Black: sweep 1 -> 0): rear (+Z) brightens first, front (-Z) last
        val aRearEarlyExit = computeDirectionalCurtainAlphaAtV(1f, sweepProgress = 0.70f, baseAlpha = 0f)
        val aFrontEarlyExit = computeDirectionalCurtainAlphaAtV(0f, sweepProgress = 0.70f, baseAlpha = 0f)
        assertTrue("On exit at sweep=0.70, rear must already reveal environment (<0.3), got $aRearEarlyExit", aRearEarlyExit < 0.30f)
        assertTrue("On exit at sweep=0.70, front must still stay dark (>0.99), got $aFrontEarlyExit", aFrontEarlyExit > 0.99f)

        val aFrontLateExit = computeDirectionalCurtainAlphaAtV(0f, sweepProgress = 0.15f, baseAlpha = 0f)
        val aRearLateExit = computeDirectionalCurtainAlphaAtV(1f, sweepProgress = 0.15f, baseAlpha = 0f)
        assertTrue("Late exit at sweep=0.15 still has soft dark residue in front (>0.5), got $aFrontLateExit", aFrontLateExit > 0.50f)
        assertEquals("Late exit at sweep=0.15 has fully clear rear", 0f, aRearLateExit, 1e-5f)

        // 4. Dimmed (baseAlpha=0.60) -> Pure Black NEVER flashes brighter than 0.60 at any v or sweep
        for (pi in 0..20) {
            val p = pi / 20f
            for (vi in 0..20) {
                val v = vi / 20f
                val a = computeDirectionalCurtainAlphaAtV(v, p, baseAlpha = 0.60f)
                assertTrue("Dimmed->PureBlack must never dip below 0.60 (p=$p v=$v got $a)", a >= 0.60f - 1e-6f)
                assertTrue("Alpha must not exceed 1.0 (p=$p v=$v got $a)", a <= 1.0f + 1e-6f)
            }
        }
        val dimFront = computeDirectionalCurtainAlphaAtV(0f, 0.50f, baseAlpha = 0.60f)
        val dimSide = computeDirectionalCurtainAlphaAtV(0.5f, 0.50f, baseAlpha = 0.60f)
        val dimRear = computeDirectionalCurtainAlphaAtV(1f, 0.50f, baseAlpha = 0.60f)
        assertTrue("Dimmed sweep=0.50 strict front > side > rear", dimFront > dimSide && dimSide > dimRear)

        // 5. Pixel texture ramp verification (4x256 ARGB_8888): row 0 (v=0) darker than row 128 (v=0.5) darker than row 255 (v=1)
        val pixels = generateDirectionalCurtainPixels(4, 256, sweepProgress = 0.50f, baseRgba = floatArrayOf(0.10f, 0.06f, 0.02f, 0.40f))
        assertEquals(4 * 256, pixels.size)
        val topAlpha = (pixels[0] ushr 24) and 0xFF
        val midAlpha = (pixels[128 * 4] ushr 24) and 0xFF
        val botAlpha = (pixels[255 * 4] ushr 24) and 0xFF
        val topRed = (pixels[0] ushr 16) and 0xFF
        val botRed = (pixels[255 * 4] ushr 16) and 0xFF
        assertTrue("Top (front -Z) must be ~opaque black (alpha=$topAlpha, r=$topRed)", topAlpha >= 253 && topRed <= 1)
        assertTrue("Mid (equator) alpha must sit between top and bottom ($topAlpha > $midAlpha > $botAlpha)", topAlpha > midAlpha && midAlpha > botAlpha)
        assertTrue("Bottom (rear +Z) must preserve dimmed tint & base alpha (alpha=$botAlpha, r=$botRed)", botAlpha in 100..115 && botRed >= 20)

        // OpenGL bottom-up texture flip (`flipV = PICO_BITMAP_TEXTURE_V_FLIPPED = true`): bottom row (y=255 -> GPU v=0 front -Z) is opaque black, top row (y=0 -> GPU v=1 rear +Z) is dimmed base
        assertTrue(PICO_BITMAP_TEXTURE_V_FLIPPED)
        val flippedPixels =
            generateDirectionalCurtainPixels(
                4,
                256,
                sweepProgress = 0.50f,
                baseRgba = floatArrayOf(0.10f, 0.06f, 0.02f, 0.40f),
                flipV = PICO_BITMAP_TEXTURE_V_FLIPPED,
            )
        val flippedTopAlpha = (flippedPixels[0] ushr 24) and 0xFF
        val flippedBotAlpha = (flippedPixels[255 * 4] ushr 24) and 0xFF
        assertTrue("With flipV=true, bottom row (GPU v=0 front -Z) must be ~opaque black ($flippedBotAlpha)", flippedBotAlpha >= 253)
        assertTrue("With flipV=true, top row (GPU v=1 rear +Z) must be baseAlpha ($flippedTopAlpha)", flippedTopAlpha in 100..115)

        // 6. Sphere UV axis orientation verification: BOTH standard Y-pole conventions (+Y=v0/-Y=v1 AND -Y=v0/+Y=v1)
        // Build synthetic lat-lon sphere vertices with +Y at v=0, equator at v=0.5, -Y at v=1
        fun buildLatLonSphere(northIsV0: Boolean): Pair<FloatArray, FloatArray> {
            val rings = 16
            val segs = 16
            val pos = ArrayList<Float>()
            val uv = ArrayList<Float>()
            for (r in 0..rings) {
                val frac = r.toFloat() / rings
                val theta = frac * Math.PI // 0 = +Y north pole, pi = -Y south pole
                val y = kotlin.math.cos(theta).toFloat() * 12f
                val ringR = kotlin.math.sin(theta).toFloat() * 12f
                val v = if (northIsV0) frac else (1f - frac)
                for (s in 0..segs) {
                    val phi = (s.toFloat() / segs) * 2.0 * Math.PI
                    pos.add((kotlin.math.cos(phi) * ringR).toFloat())
                    pos.add(y)
                    pos.add((kotlin.math.sin(phi) * ringR).toFloat())
                    uv.add(s.toFloat() / segs)
                    uv.add(v)
                }
            }
            return pos.toFloatArray() to uv.toFloatArray()
        }

        val (posA, uvA) = buildLatLonSphere(northIsV0 = true)
        val orientA = resolveDirectionalSphereOrientation(posA, uvA)
        assertEquals(-90f, orientA.pitchDeg, 1e-4f)
        assertEquals(0f, orientA.yawDeg, 1e-4f)
        assertEquals(-1f, orientA.worldV0[2], 1e-3f) // v=0 -> -Z (front)
        assertEquals(1f, orientA.worldV1[2], 1e-3f) // v=1 -> +Z (rear)
        assertTrue("Equator vertices must sit on z=0 plane, got ${orientA.equatorMaxAbsZ}", orientA.equatorMaxAbsZ < 0.05f)

        val (posB, uvB) = buildLatLonSphere(northIsV0 = false)
        val orientB = resolveDirectionalSphereOrientation(posB, uvB)
        assertEquals(90f, orientB.pitchDeg, 1e-4f)
        assertEquals(-1f, orientB.worldV0[2], 1e-3f) // v=0 -> -Z (front)
        assertEquals(1f, orientB.worldV1[2], 1e-3f) // v=1 -> +Z (rear)
        assertTrue("Equator vertices must sit on z=0 plane, got ${orientB.equatorMaxAbsZ}", orientB.equatorMaxAbsZ < 0.05f)

        // Direct procedural -Z -> +Z directional sphere geometry verification
        val procSphere = buildDirectionalCurtainSphereGeometry(radius = 12f, rings = 48, segments = 64)
        val procOrient = resolveDirectionalSphereOrientation(procSphere.positions, procSphere.uv0)
        assertEquals(49 * 65, procOrient.vertexCount)
        assertEquals(0f, procOrient.pitchDeg, 1e-4f)
        assertEquals(0f, procOrient.yawDeg, 1e-4f)
        assertEquals(0f, procOrient.rollDeg, 1e-4f)
        assertEquals(-1f, procOrient.worldV0[2], 1e-3f) // v=0 -> exact -Z (front)
        assertEquals(1f, procOrient.worldV1[2], 1e-3f) // v=1 -> exact +Z (rear)
        assertTrue("Procedural dome equator must lie on z=0 plane, got ${procOrient.equatorMaxAbsZ}", procOrient.equatorMaxAbsZ < 0.08f)

        // Direct quaternion check: EulerAngles(-90, 0, 0) maps +Y -> -Z and -Y -> +Z
        val rotNorth = rotateVectorByEulerDeg(floatArrayOf(0f, 1f, 0f), -90f, 0f, 0f)
        assertEquals(0f, rotNorth[0], 1e-5f)
        assertEquals(0f, rotNorth[1], 1e-5f)
        assertEquals(-1f, rotNorth[2], 1e-5f)

        // 7. Mid-flight reversal duration proportional scaling & opaque seal guard
        val fullEnterMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PASSTHROUGH, CinemaEnvMode.PURE_BLACK, 0f, 1f, currentSweep = 0f, targetSweep = 1f)
        val halfExitMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PURE_BLACK, CinemaEnvMode.PASSTHROUGH, 0.55f, 0f, currentSweep = 0.55f, targetSweep = 0f)
        val fullExitMs = computeCurtainTransitionDurationMs(CinemaEnvMode.PURE_BLACK, CinemaEnvMode.PASSTHROUGH, 1f, 0f, currentSweep = 1f, targetSweep = 0f)
        assertEquals(760L, fullEnterMs)
        assertEquals(680L, fullExitMs)
        assertEquals((680f * 0.55f).toLong(), halfExitMs)
        assertTrue("Mid-flight reversal duration must scale proportionally ($halfExitMs < $fullExitMs)", halfExitMs in 300L until fullExitMs)

        // Opaque seal MUST NOT latch while sweepProgress < 0.999f, and MUST latch at 1.0f
        assertFalse(shouldSealPureBlackVoidDome(active = true, dim = 1f, pureBlackBlend = 1f, sweepProgress = 0.95f))
        assertTrue(shouldSealPureBlackVoidDome(active = true, dim = 1f, pureBlackBlend = 1f, sweepProgress = 1f))
        assertEquals(0f, computeDirectionalCurtainWaveAtV(0.5f, 0f), 1e-6f)
        assertEquals(1f, computeDirectionalCurtainWaveAtV(0.5f, 1f), 1e-6f)
    }

    @Test
    fun canonicalVideoResolutionBadgeAndDiagnosticsConsistency() {
        // 1. Canonical dimensions prioritize container/track source over decoder output
        assertEquals(3840 to 2160, resolveCanonicalVideoDimensions(3840, 2160, 2560, 1440))
        assertEquals(3840 to 2160, resolveCanonicalVideoDimensions(3840, 2160, 0, 0))
        assertEquals(1920 to 800, resolveCanonicalVideoDimensions(0, 0, 1920, 800))
        assertEquals(0 to 0, resolveCanonicalVideoDimensions(0, 0, 0, 0))
        assertEquals(0 to 0, resolveCanonicalVideoDimensions(-1, -1, 0, 0))

        // 2. Cinema-standard resolution badge tiers (both 16:9 and cropped 2.39:1 / 2.40:1 widescreen)
        assertEquals("8K", formatVideoResolutionBadge(7680, 4320))
        assertEquals("8K", formatVideoResolutionBadge(7680, 3200))
        assertEquals("4K", formatVideoResolutionBadge(3840, 2160))
        assertEquals("4K", formatVideoResolutionBadge(3840, 1600))
        assertEquals("4K", formatVideoResolutionBadge(3840, 1608))
        assertEquals("4K", formatVideoResolutionBadge(4096, 1716))
        assertEquals("2K", formatVideoResolutionBadge(2560, 1440))
        assertEquals("2K", formatVideoResolutionBadge(2560, 1080))
        assertEquals("1080P", formatVideoResolutionBadge(1920, 1080))
        assertEquals("1080P", formatVideoResolutionBadge(1920, 800))
        assertEquals("1080P", formatVideoResolutionBadge(1888, 800))
        assertEquals("1080P", formatVideoResolutionBadge(1440, 1080))
        assertEquals("720P", formatVideoResolutionBadge(1280, 720))
        assertEquals("720P", formatVideoResolutionBadge(1280, 536))
        assertEquals("720P", formatVideoResolutionBadge(960, 720))
        assertEquals("480P", formatVideoResolutionBadge(854, 480))
        assertEquals("480P", formatVideoResolutionBadge(720, 480))
        assertEquals("360P", formatVideoResolutionBadge(640, 360))
        assertNull(formatVideoResolutionBadge(0, 0))

        // 3. Diagnostic source info keeps canonical source resolution & transparently annotates decoder scaling
        assertEquals(
            "3840 × 2160（解码输出 2560×1440）· 杜比视界 P8 · BT.2020 PQ",
            formatVideoSourceInfo(3840, 2160, 2560, 1440, "杜比视界 P8 · BT.2020 PQ"),
        )
        assertEquals(
            "3840 × 2160 · HDR10 · BT.2020 PQ",
            formatVideoSourceInfo(3840, 2160, 3840, 2160, "HDR10 · BT.2020 PQ"),
        )
        assertEquals(
            "3840 × 1600 · HDR10 · BT.2020 PQ",
            formatVideoSourceInfo(3840, 1600, 0, 0, "HDR10 · BT.2020 PQ"),
        )
        // Minor macroblock padding (<= 16px) and 90-degree rotated swaps must NOT add noisy decoder note
        assertEquals(
            "1920 × 1080 · SDR · BT.709",
            formatVideoSourceInfo(1920, 1080, 1920, 1088, "SDR · BT.709"),
        )
        assertEquals(
            "1920 × 1080 · SDR · BT.709",
            formatVideoSourceInfo(1920, 1080, 1080, 1920, "SDR · BT.709"),
        )
        // Container missing dims falls back cleanly to decoded dims without redundant note
        assertEquals(
            "1280 × 536 · SDR · BT.709",
            formatVideoSourceInfo(0, 0, 1280, 536, "SDR · BT.709"),
        )
        assertEquals("未确认", formatVideoSourceInfo(0, 0, 0, 0, "未确认"))

        // 4. VideoResolutionTracker end-to-end lifecycle: 4K DV downscale -> episode switch reset (no residue)
        val tracker = VideoResolutionTracker()
        assertNull(tracker.resolutionBadge())
        assertEquals("未确认", tracker.sourceInfo("未确认"))

        // Track format arrives BEFORE onVideoSizeChanged -> immediate 4K badge & source info
        tracker.updateSourceDimensions(3840, 2160)
        assertEquals("4K", tracker.resolutionBadge())
        assertEquals(
            "3840 × 2160 · 杜比视界 P8 · BT.2020 PQ",
            tracker.sourceInfo("杜比视界 P8 · BT.2020 PQ"),
        )

        // B3110 c2.dolby.decoder.hevc emits 2560x1440 -> badge MUST stay 4K (never regress to 1080P/2K)
        tracker.updateDecodedDimensions(2560, 1440)
        assertEquals(3840 to 2160, tracker.canonicalDimensions())
        assertEquals("4K", tracker.resolutionBadge())
        assertEquals(
            "3840 × 2160（解码输出 2560×1440）· 杜比视界 P8 · BT.2020 PQ",
            tracker.sourceInfo("杜比视界 P8 · BT.2020 PQ"),
        )

        // Episode switch / player rebuild clears previous 4K DV dims completely (zero stale residue)
        tracker.reset()
        assertEquals(0 to 0, tracker.canonicalDimensions())
        assertNull(tracker.resolutionBadge())
        assertEquals("未确认", tracker.sourceInfo("未确认"))

        // Next episode is 720P 2.39:1 scope (1280x536)
        tracker.updateSourceDimensions(1280, 536)
        tracker.updateDecodedDimensions(1280, 536)
        assertEquals("720P", tracker.resolutionBadge())
        assertEquals("1280 × 536 · SDR · BT.709", tracker.sourceInfo("SDR · BT.709"))

        // 3D MVC Blu-ray (1920x1080 single-eye) -> bottom badge 1080P & matching right diagnostics
        tracker.reset()
        tracker.updateSourceDimensions(1920, 1080)
        tracker.updateDecodedDimensions(1920, 1080)
        assertEquals("1080P", tracker.resolutionBadge())
        assertEquals(
            "1920 × 1080 · BD 3D MVC (SSIF) · FSBS 3840×1080",
            tracker.sourceInfo("BD 3D MVC (SSIF) · FSBS 3840×1080"),
        )

        // Bilibili quality switch: seeded 4K -> switch to 720P clears old 4K & stays self-consistent
        tracker.reset(seedSourceW = 3840, seedSourceH = 2160)
        assertEquals("4K", tracker.resolutionBadge(biliShortLabel = "4K"))
        assertEquals("3840 × 2160 · SDR · BT.709", tracker.sourceInfo("SDR · BT.709"))
        tracker.reset(seedSourceW = 1280, seedSourceH = 720)
        assertEquals("720P", tracker.resolutionBadge(biliShortLabel = "720P"))
        assertEquals("1280 × 720 · SDR · BT.709", tracker.sourceInfo("SDR · BT.709"))
    }

    @Test
    fun playerKeyboardShortcutsFullMatrixAndEscapeLayering() {
        fun down(
            code: Int,
            repeat: Int = 0,
            shift: Boolean = false,
            ctrl: Boolean = false,
            meta: Boolean = false,
            alt: Boolean = false,
        ) =
            ShortcutKeyInput(
                keyCode = code,
                isActionDown = true,
                repeatCount = repeat,
                shiftPressed = shift,
                ctrlPressed = ctrl,
                metaPressed = meta,
                altPressed = alt,
            )

        // 1. Play / Pause variants (ignore repeatCount > 0 and ignore ACTION_UP)
        for (code in listOf(
            ShortcutKeyCodes.SPACE,
            ShortcutKeyCodes.ENTER,
            ShortcutKeyCodes.NUMPAD_ENTER,
            ShortcutKeyCodes.DPAD_CENTER,
            ShortcutKeyCodes.MEDIA_PLAY_PAUSE,
        )) {
            assertEquals(PlayerShortcutAction.TogglePlayPause, mapPlayerShortcut(down(code)))
            assertNull(mapPlayerShortcut(down(code, repeat = 1)))
            assertNull(mapPlayerShortcut(ShortcutKeyInput(code, isActionDown = false)))
        }
        assertEquals(PlayerShortcutAction.Play, mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_PLAY)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_PLAY, repeat = 1)))
        assertEquals(PlayerShortcutAction.Pause, mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_PAUSE)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_PAUSE, repeat = 2)))

        // 2. Seek ±10s default, ±30s with Shift, continuous repeats permitted
        assertEquals(
            PlayerShortcutAction.SeekRelative(-PLAYER_SHORTCUT_SEEK_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_LEFT)),
        )
        assertEquals(
            PlayerShortcutAction.SeekRelative(PLAYER_SHORTCUT_SEEK_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_RIGHT)),
        )
        assertEquals(
            PlayerShortcutAction.SeekRelative(-PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_LEFT, shift = true)),
        )
        assertEquals(
            PlayerShortcutAction.SeekRelative(PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_RIGHT, shift = true)),
        )
        assertEquals(
            PlayerShortcutAction.SeekRelative(-PLAYER_SHORTCUT_SEEK_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_REWIND, repeat = 3)),
        )
        assertEquals(
            PlayerShortcutAction.SeekRelative(PLAYER_SHORTCUT_SEEK_SHIFT_STEP_MS),
            mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_FAST_FORWARD, repeat = 2, shift = true)),
        )

        // 3. System volume step + Mute toggle (with unmute step memory)
        assertEquals(
            PlayerShortcutAction.VolumeStep(+1),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_UP, repeat = 2)),
        )
        assertEquals(
            PlayerShortcutAction.VolumeStep(-1),
            mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_DOWN, repeat = 1)),
        )
        assertEquals(PlayerShortcutAction.ToggleMute, mapPlayerShortcut(down(ShortcutKeyCodes.M)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.M, repeat = 1)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.M, ctrl = true)))
        // Verify unmute memory helper restores prior non-zero volume step cleanly
        val savedStepBeforeMute = 11
        assertEquals(0, computeEffectiveVolumeStep(savedStepBeforeMute, isMuted = true, minStep = 0, maxStep = 15))
        assertEquals(11, resolveUnmuteVolumeStep(savedStepBeforeMute, maxStep = 15, minStep = 0))

        // 4. Playback speed presets stepping & lower/upper bounds ([ / ])
        assertEquals(PlayerShortcutAction.SpeedStep(-1), mapPlayerShortcut(down(ShortcutKeyCodes.LEFT_BRACKET)))
        assertEquals(PlayerShortcutAction.SpeedStep(+1), mapPlayerShortcut(down(ShortcutKeyCodes.RIGHT_BRACKET)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.LEFT_BRACKET, repeat = 1)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.RIGHT_BRACKET, shift = true)))
        assertEquals(0.75f, stepPlaybackSpeed(1.0f, -1), 1e-4f)
        assertEquals(0.75f, stepPlaybackSpeed(0.75f, -1), 1e-4f)
        assertEquals(1.25f, stepPlaybackSpeed(1.0f, +1), 1e-4f)
        assertEquals(1.5f, stepPlaybackSpeed(1.25f, +1), 1e-4f)
        assertEquals(2.0f, stepPlaybackSpeed(1.5f, +1), 1e-4f)
        assertEquals(2.0f, stepPlaybackSpeed(2.0f, +1), 1e-4f)
        assertEquals("1.0×", formatShortcutSpeedLabel(1.0f))
        assertEquals("1.25×", formatShortcutSpeedLabel(1.25f))
        assertEquals("2.0×", formatShortcutSpeedLabel(2.0f))

        // 5. Previous / Next episode (P / N / media prev/next)
        assertEquals(PlayerShortcutAction.PreviousEpisode, mapPlayerShortcut(down(ShortcutKeyCodes.P)))
        assertEquals(PlayerShortcutAction.PreviousEpisode, mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_PREVIOUS)))
        assertEquals(PlayerShortcutAction.NextEpisode, mapPlayerShortcut(down(ShortcutKeyCodes.N)))
        assertEquals(PlayerShortcutAction.NextEpisode, mapPlayerShortcut(down(ShortcutKeyCodes.MEDIA_NEXT)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.N, repeat = 1)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.P, meta = true)))

        // 6. Layered Escape resolution: Error -> BottomPopover -> RightPanel -> LeftPanel -> Lock -> Retry -> Exit
        assertEquals(PlayerShortcutAction.Escape, mapPlayerShortcut(down(ShortcutKeyCodes.ESCAPE)))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.ESCAPE, repeat = 1)))
        assertEquals(
            PlayerEscapeStep.DISMISS_ERROR,
            resolvePlayerEscapeStep(
                PlayerShortcutContext(
                    hasErrorDialog = true,
                    hasBottomPopover = true,
                    hasRightPanel = true,
                    hasLeftPanel = true,
                    isLocked = true,
                )
            ),
        )
        assertEquals(
            PlayerEscapeStep.CLOSE_BOTTOM_POPOVER,
            resolvePlayerEscapeStep(
                PlayerShortcutContext(
                    hasBottomPopover = true,
                    hasRightPanel = true,
                    hasLeftPanel = true,
                )
            ),
        )
        assertEquals(
            PlayerEscapeStep.CLOSE_RIGHT_PANEL,
            resolvePlayerEscapeStep(PlayerShortcutContext(hasRightPanel = true, hasLeftPanel = true)),
        )
        assertEquals(
            PlayerEscapeStep.CLOSE_LEFT_PANEL,
            resolvePlayerEscapeStep(PlayerShortcutContext(hasLeftPanel = true, isLocked = true)),
        )
        assertEquals(
            PlayerEscapeStep.UNLOCK_CONTROLS,
            resolvePlayerEscapeStep(PlayerShortcutContext(isLocked = true)),
        )
        assertEquals(
            PlayerEscapeStep.CANCEL_RETRY_AND_EXIT,
            resolvePlayerEscapeStep(PlayerShortcutContext(isRetrying = true)),
        )
        assertEquals(
            PlayerEscapeStep.EXIT_PLAYER,
            resolvePlayerEscapeStep(PlayerShortcutContext()),
        )

        // 7. Text input focus guard in player: blocks every key except Escape
        val typingCtx = PlayerShortcutContext(isTextInputFocused = true)
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.SPACE), typingCtx))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.DPAD_LEFT), typingCtx))
        assertNull(mapPlayerShortcut(down(ShortcutKeyCodes.M), typingCtx))
        assertEquals(PlayerShortcutAction.Escape, mapPlayerShortcut(down(ShortcutKeyCodes.ESCAPE), typingCtx))
    }

    @Test
    fun browseKeyboardShortcutsAndInputFocusIsolation() {
        fun down(
            code: Int,
            repeat: Int = 0,
            shift: Boolean = false,
            ctrl: Boolean = false,
            meta: Boolean = false,
            alt: Boolean = false,
        ) =
            ShortcutKeyInput(
                keyCode = code,
                isActionDown = true,
                repeatCount = repeat,
                shiftPressed = shift,
                ctrlPressed = ctrl,
                metaPressed = meta,
                altPressed = alt,
            )

        val homeCtx =
            BrowseShortcutContext(
                isDetail = false,
                hasHero = true,
                heroCount = 5,
                supportsSearch = true,
                supportsRefresh = true,
                navTabCount = 6,
                canNavigateBack = false,
            )

        // 1. Smooth scrolling (↑/↓ & PageUp/PageDown) with continuous repeats allowed
        assertEquals(BrowseShortcutAction.ScrollUp, mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_UP), homeCtx))
        assertEquals(
            BrowseShortcutAction.ScrollDown,
            mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_DOWN, repeat = 2), homeCtx),
        )
        assertEquals(BrowseShortcutAction.PageUp, mapBrowseShortcut(down(ShortcutKeyCodes.PAGE_UP), homeCtx))
        assertEquals(
            BrowseShortcutAction.PageDown,
            mapBrowseShortcut(down(ShortcutKeyCodes.PAGE_DOWN, repeat = 1), homeCtx),
        )
        assertEquals(-BROWSE_LINE_SCROLL_PX, computeBrowseScrollDeltaPx(BrowseShortcutAction.ScrollUp, 900), 1e-3f)
        assertEquals(BROWSE_LINE_SCROLL_PX, computeBrowseScrollDeltaPx(BrowseShortcutAction.ScrollDown, 900), 1e-3f)
        assertEquals(-765f, computeBrowseScrollDeltaPx(BrowseShortcutAction.PageUp, 900), 1e-3f)
        assertEquals(765f, computeBrowseScrollDeltaPx(BrowseShortcutAction.PageDown, 900), 1e-3f)
        assertEquals(520f, computeBrowseScrollDeltaPx(BrowseShortcutAction.PageDown, 400), 1e-3f)

        // 2. Hero carousel ←/→ on Home, season/version ←/→ on Detail, safe no-op otherwise
        assertEquals(BrowseShortcutAction.SwitchLeft, mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_LEFT), homeCtx))
        assertEquals(BrowseShortcutAction.SwitchRight, mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_RIGHT), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_RIGHT, repeat = 1), homeCtx))
        val gridCtx = homeCtx.copy(hasHero = false, heroCount = 0)
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_LEFT), gridCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_RIGHT), gridCtx))
        val detailSeasonCtx =
            BrowseShortcutContext(
                isDetail = true,
                hasHero = true,
                detailHasSwitchableSeasons = true,
                supportsSearch = true,
                navTabCount = 5,
                canNavigateBack = true,
            )
        assertEquals(BrowseShortcutAction.SwitchRight, mapBrowseShortcut(down(ShortcutKeyCodes.DPAD_RIGHT), detailSeasonCtx))
        assertEquals(1, stepClampedIndex(0, +1, 3))
        assertEquals(0, stepClampedIndex(0, -1, 3))
        assertEquals(2, stepClampedIndex(2, +1, 3))

        // 3. Top nav tabs [ / ] (including >5 overflow libraries)
        assertEquals(BrowseShortcutAction.PrevNavTab, mapBrowseShortcut(down(ShortcutKeyCodes.LEFT_BRACKET), homeCtx))
        assertEquals(BrowseShortcutAction.NextNavTab, mapBrowseShortcut(down(ShortcutKeyCodes.RIGHT_BRACKET), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.LEFT_BRACKET, repeat = 1), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.RIGHT_BRACKET, shift = true), homeCtx))
        val embySrc = SourceInstance(Kind.EMBY, "Emby", id = "e1")
        val navNodes =
            listOf(
                NavigationNode("m", "电影"),
                NavigationNode("t", "电视"),
                NavigationNode("a", "动画"),
                NavigationNode("c", "合集"),
                NavigationNode("d", "纪录片"),
                NavigationNode("k", "4K"),
            )
        val allTabs = buildAllBrowseNavTabs(embySrc, navNodes)
        assertEquals(8, allTabs.size) // 首页 + 6 libraries + 收藏
        assertEquals("home", allTabs.first().id)
        assertEquals("fav", allTabs.last().id)
        assertEquals(1, stepNavTabIndex(0, +1, allTabs.size))
        assertEquals(7, stepNavTabIndex(0, -1, allTabs.size))
        assertEquals(0, stepNavTabIndex(-1, +1, allTabs.size))

        // 4. Quick play Enter / Space on Home Hero and Detail, safe no-op on Hero-less grid
        assertEquals(BrowseShortcutAction.QuickPlay, mapBrowseShortcut(down(ShortcutKeyCodes.ENTER), homeCtx))
        assertEquals(BrowseShortcutAction.QuickPlay, mapBrowseShortcut(down(ShortcutKeyCodes.NUMPAD_ENTER), detailSeasonCtx))
        assertEquals(BrowseShortcutAction.QuickPlay, mapBrowseShortcut(down(ShortcutKeyCodes.SPACE), detailSeasonCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.SPACE, repeat = 1), detailSeasonCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.ENTER), gridCtx))

        // 5. Search shortcuts: / , Ctrl+K, Meta+K, Ctrl+F, Meta+F (gated by supportsSearch)
        assertEquals(BrowseShortcutAction.OpenSearch, mapBrowseShortcut(down(ShortcutKeyCodes.SLASH), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.SLASH, shift = true), homeCtx))
        assertEquals(BrowseShortcutAction.OpenSearch, mapBrowseShortcut(down(ShortcutKeyCodes.K, ctrl = true), homeCtx))
        assertEquals(BrowseShortcutAction.OpenSearch, mapBrowseShortcut(down(ShortcutKeyCodes.K, meta = true), homeCtx))
        assertEquals(BrowseShortcutAction.OpenSearch, mapBrowseShortcut(down(ShortcutKeyCodes.F, ctrl = true), homeCtx))
        assertEquals(BrowseShortcutAction.OpenSearch, mapBrowseShortcut(down(ShortcutKeyCodes.F, meta = true), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.K), homeCtx))
        val offlineCtx = homeCtx.copy(supportsSearch = false, supportsRefresh = false, navTabCount = 1)
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.SLASH), offlineCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.K, ctrl = true), offlineCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.R), offlineCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.LEFT_BRACKET), offlineCtx))

        // 6. Refresh R / F5
        assertEquals(BrowseShortcutAction.Refresh, mapBrowseShortcut(down(ShortcutKeyCodes.R), homeCtx))
        assertEquals(BrowseShortcutAction.Refresh, mapBrowseShortcut(down(ShortcutKeyCodes.F5), homeCtx))
        assertNull(mapBrowseShortcut(down(ShortcutKeyCodes.R, repeat = 1), homeCtx))

        // 7. Layered Escape priority: SeasonSheet -> NavOverflow -> Dialog -> Detail/Back -> Root no-op
        assertEquals(
            BrowseEscapeStep.CLOSE_SEASON_DOWNLOAD_SHEET,
            resolveBrowseEscapeStep(
                detailSeasonCtx.copy(
                    hasSeasonDownloadSheetOpen = true,
                    hasNavOverflowOpen = true,
                    openSheet = "搜索",
                )
            ),
        )
        assertEquals(
            BrowseEscapeStep.CLOSE_NAV_OVERFLOW,
            resolveBrowseEscapeStep(detailSeasonCtx.copy(hasNavOverflowOpen = true, openSheet = "设置")),
        )
        assertEquals(
            BrowseEscapeStep.CLOSE_DIALOG,
            resolveBrowseEscapeStep(detailSeasonCtx.copy(openSheet = "搜索")),
        )
        assertEquals(
            BrowseEscapeStep.NAVIGATE_BACK,
            resolveBrowseEscapeStep(detailSeasonCtx),
        )
        assertNull(resolveBrowseEscapeStep(homeCtx))

        // 8. IRONCLAD Input Focus & Modal Sheet Isolation: typing/space/arrows/slash/R NEVER intercepted!
        assertTrue(isTextInputSheet("搜索"))
        assertTrue(isTextInputSheet("Emby"))
        assertTrue(isTextInputSheet("SMB"))
        assertFalse(isTextInputSheet("设置"))
        val typingContexts =
            listOf(
                homeCtx.copy(isTextInputFocused = true),
                homeCtx.copy(openSheet = "搜索", isTextInputFocused = true),
                homeCtx.copy(openSheet = "搜索", isTextInputFocused = false),
                homeCtx.copy(openSheet = "Emby"),
                homeCtx.copy(openSheet = "SMB"),
                homeCtx.copy(openSheet = "设置"),
            )
        for (blockedCtx in typingContexts) {
            for (input in listOf(
                down(ShortcutKeyCodes.SPACE),
                down(ShortcutKeyCodes.ENTER),
                down(ShortcutKeyCodes.DPAD_UP),
                down(ShortcutKeyCodes.DPAD_DOWN),
                down(ShortcutKeyCodes.DPAD_LEFT),
                down(ShortcutKeyCodes.DPAD_RIGHT),
                down(ShortcutKeyCodes.SLASH),
                down(ShortcutKeyCodes.R),
                down(ShortcutKeyCodes.LEFT_BRACKET),
                down(ShortcutKeyCodes.RIGHT_BRACKET),
                down(ShortcutKeyCodes.K, ctrl = true),
            )) {
                assertNull("Expected key ${input.keyCode} NOT intercepted when ctx=$blockedCtx", mapBrowseShortcut(input, blockedCtx))
            }
        }
        // Escape STILL works to close open Search / Settings / Form dialogs even while typing
        assertEquals(
            BrowseShortcutAction.Escape(BrowseEscapeStep.CLOSE_DIALOG),
            mapBrowseShortcut(down(ShortcutKeyCodes.ESCAPE), homeCtx.copy(openSheet = "搜索", isTextInputFocused = true)),
        )
    }

    @Test
    fun keyboardShortcutDispatcherLifoScopeAndThrottleGate() {
        val dispatcher = KeyboardShortcutDispatcher()
        val browseToken = Any()
        val cinemaToken = Any()
        val fired = mutableListOf<String>()

        dispatcher.register(browseToken, "Browse") { input, textFocused ->
            if (textFocused && input.keyCode != ShortcutKeyCodes.ESCAPE) {
                ShortcutDispatchOutcome.PASS_THROUGH
            } else if (input.keyCode == ShortcutKeyCodes.SPACE) {
                if (input.repeatCount > 0) ShortcutDispatchOutcome.IGNORED_REPEAT
                else {
                    fired.add("browse:space")
                    ShortcutDispatchOutcome.CONSUMED
                }
            } else {
                ShortcutDispatchOutcome.PASS_THROUGH
            }
        }
        assertEquals("Browse", dispatcher.activeScopeName)

        // Initial Space DOWN fires once, held repeat is swallowed without re-firing, matching UP is swallowed
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true, repeatCount = 0)))
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true, repeatCount = 1)))
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = false)))
        assertFalse(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = false)))
        assertEquals(listOf("browse:space"), fired)

        // Mounting Cinema takes foreground precedence; returning to Browse restores Browse cleanly
        dispatcher.register(cinemaToken, "Cinema") { input, _ ->
            if (input.keyCode == ShortcutKeyCodes.SPACE && input.repeatCount == 0) {
                fired.add("cinema:space")
                ShortcutDispatchOutcome.CONSUMED
            } else {
                ShortcutDispatchOutcome.PASS_THROUGH
            }
        }
        assertEquals("Cinema", dispatcher.activeScopeName)
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true)))
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = false)))
        assertEquals(listOf("browse:space", "cinema:space"), fired)

        dispatcher.unregister(cinemaToken)
        assertEquals("Browse", dispatcher.activeScopeName)

        // Multi-field focus token safety: switching focus Field A -> Field B keeps focus true regardless of order
        val fieldA = Any()
        val fieldB = Any()
        dispatcher.setTextInputFocused(fieldA, true)
        dispatcher.setTextInputFocused(fieldB, true)
        dispatcher.setTextInputFocused(fieldA, false)
        assertTrue(dispatcher.isTextInputFocused)
        assertFalse(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true)))
        dispatcher.setTextInputFocused(fieldB, false)
        assertFalse(dispatcher.isTextInputFocused)
        assertTrue(dispatcher.dispatch(ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true)))

        // Multi-window focus guard: when PureVideo window loses OS window focus (hasWindowFocus = false),
        // NEVER intercept any key (Space, Enter, arrows, Esc, etc.) so adjacent spatial apps stay isolated.
        val countBeforeUnfocused = fired.size
        for (code in listOf(
            ShortcutKeyCodes.SPACE,
            ShortcutKeyCodes.ENTER,
            ShortcutKeyCodes.DPAD_LEFT,
            ShortcutKeyCodes.DPAD_UP,
            ShortcutKeyCodes.ESCAPE,
            ShortcutKeyCodes.SLASH,
        )) {
            assertFalse(
                dispatcher.dispatch(
                    input = ShortcutKeyInput(code, isActionDown = true),
                    hostTextEditorFocused = false,
                    hasWindowFocus = false,
                )
            )
        }
        assertEquals(countBeforeUnfocused, fired.size)

        // RepeatThrottleGate: immediate initial tap, throttled repeats
        val gate = RepeatThrottleGate(120L)
        assertTrue(gate.shouldAccept(repeatCount = 0, nowMs = 1000L))
        assertFalse(gate.shouldAccept(repeatCount = 1, nowMs = 1050L))
        assertTrue(gate.shouldAccept(repeatCount = 2, nowMs = 1120L))
        assertFalse(gate.shouldAccept(repeatCount = 3, nowMs = 1200L))
        assertTrue(gate.shouldAccept(repeatCount = 0, nowMs = 1210L)) // fresh tap always accepted immediately
    }

    @Test
    fun danmakuPlayheadClockVsyncInterpolationAndLocking() {
        val clock = DanmakuPlayheadClock(hardSnapThresholdMs = 160.0)
        val nsPerMs = 1_000_000L

        // 1. Playing at 1.0x smoothly interpolates across 90 Hz (~11.11ms) frames without stepping
        clock.syncAnchor(reportedPosMs = 10_000L, monoNs = 1_000L * nsPerMs, isPlaying = true, playbackSpeed = 1.0f)
        assertEquals(10_000.0, clock.currentPositionMs(1_000L * nsPerMs), 0.01)
        assertEquals(10_011.11, clock.currentPositionMs(1_000L * nsPerMs + 11_110_000L), 0.05)
        assertEquals(10_050.0, clock.currentPositionMs(1_050L * nsPerMs), 0.01)

        // 2. Playback speed 1.5x multiplies elapsed monotonic time accurately
        clock.syncAnchor(reportedPosMs = 10_050L, monoNs = 1_050L * nsPerMs, isPlaying = true, playbackSpeed = 1.5f)
        assertEquals(10_200.0, clock.currentPositionMs(1_150L * nsPerMs), 0.05)

        // 3. Pause freezes playhead strictly at anchor position
        clock.syncAnchor(reportedPosMs = 10_200L, monoNs = 1_150L * nsPerMs, isPlaying = false, playbackSpeed = 1.5f)
        assertFalse(clock.isPlaying)
        assertEquals(10_200.0, clock.currentPositionMs(5_000L * nsPerMs), 0.01)

        // 4. Resume + minor drift (40ms) gently PLL-nudges instead of hard-jumping; large seek (>160ms) snaps immediately
        clock.syncAnchor(reportedPosMs = 10_200L, monoNs = 5_000L * nsPerMs, isPlaying = true, playbackSpeed = 1.0f)
        assertEquals(10_300.0, clock.currentPositionMs(5_100L * nsPerMs), 0.01)
        // Minor drift +40ms -> nudged by 25% (+10ms) to 10_310ms
        clock.syncAnchor(reportedPosMs = 10_340L, monoNs = 5_100L * nsPerMs, isPlaying = true, playbackSpeed = 1.0f)
        assertEquals(10_310.0, clock.currentPositionMs(5_100L * nsPerMs), 0.5)
        // Seek forward to 45_000ms -> immediate hard snap
        clock.syncAnchor(reportedPosMs = 45_000L, monoNs = 5_200L * nsPerMs, isPlaying = true, playbackSpeed = 1.0f)
        assertEquals(45_000.0, clock.currentPositionMs(5_200L * nsPerMs), 0.01)
        // Seek backward to 2_000ms -> immediate hard snap
        clock.syncAnchor(reportedPosMs = 2_000L, monoNs = 5_300L * nsPerMs, isPlaying = true, playbackSpeed = 1.0f)
        assertEquals(2_000.0, clock.currentPositionMs(5_300L * nsPerMs), 0.01)
    }

    @Test
    fun danmakuSchedulerStatefulLanesCapsAndBoundaryPrefetch() {
        val measure: (String, Float) -> Float = { text, fontPx -> text.length * fontPx * 0.6f }

        // 1. Stateful non-colliding lanes: items keep their assigned lane across frames (zero mid-flight jumps)
        val scheduler = DanmakuScheduler(maxScrollConcurrent = 48, maxTopConcurrent = 6, maxBottomConcurrent = 6)
        val comments =
            listOf(
                Dan(at = 1_000L, text = "第一条弹幕", color = 0xFFFFFF, mode = 1, size = 25),
                Dan(at = 1_100L, text = "这是一条非常非常长的高速弹幕测试防追尾", color = 0xFFFFFF, mode = 1, size = 25),
                Dan(at = 1_200L, text = "顶部居中弹幕A", color = 0xFF0000, mode = 5, size = 25),
                Dan(at = 1_300L, text = "顶部居中弹幕B", color = 0x00FF00, mode = 5, size = 25),
                Dan(at = 1_400L, text = "底部居中弹幕", color = 0x00FFFF, mode = 4, size = 25),
            )
        scheduler.setDanmakuList(comments, resetActive = true)
        scheduler.step(
            nowMs = 1_500.0,
            videoW = 1920f,
            videoH = 1080f,
            areaRatio = 0.6f,
            speed = 1.0f,
            dmScale = 1.0f,
            measureWidthAtFontPx = measure,
        )
        assertEquals(2, scheduler.activeScrollItems.size)
        // Long fast second comment entered 100ms after first -> must take a DIFFERENT lane (zero rear-end collision)
        assertNotEquals(scheduler.activeScrollItems[0].lane, scheduler.activeScrollItems[1].lane)
        val initialLanes = scheduler.activeScrollItems.associate { it.dan.text to it.lane }
        assertEquals(2, scheduler.activeTopItems.size)
        assertNotEquals(scheduler.activeTopItems[0].lane, scheduler.activeTopItems[1].lane)
        assertEquals(1, scheduler.activeBottomItems.size)

        // Advance smoothly by 500ms -> exact same lanes preserved, X moved smoothly leftward
        val xBefore = scheduler.activeScrollItems[0].computeX(1_500.0, 1920f)
        scheduler.step(
            nowMs = 2_000.0,
            videoW = 1920f,
            videoH = 1080f,
            areaRatio = 0.6f,
            speed = 1.0f,
            dmScale = 1.0f,
            measureWidthAtFontPx = measure,
        )
        assertEquals(initialLanes, scheduler.activeScrollItems.associate { it.dan.text to it.lane })
        val xAfter = scheduler.activeScrollItems[0].computeX(2_000.0, 1920f)
        assertTrue("Expected scroll danmaku to move leftward smoothly", xAfter < xBefore)

        // 2. High-energy burst concurrent hard caps: 200 simultaneous comments must be strictly capped
        val burstScheduler = DanmakuScheduler(maxScrollConcurrent = 10, maxTopConcurrent = 4, maxBottomConcurrent = 3)
        val burst = buildList {
            for (i in 0 until 200) {
                add(Dan(at = 5_000L + (i % 5) * 10L, text = "高能刷屏$i", color = 0xFFFFFF, mode = 1, size = 25))
            }
            for (i in 0 until 20) {
                add(Dan(at = 5_000L + i * 5L, text = "顶$i", color = 0xFFFFFF, mode = 5, size = 25))
                add(Dan(at = 5_000L + i * 5L, text = "底$i", color = 0xFFFFFF, mode = 4, size = 25))
            }
        }
        burstScheduler.setDanmakuList(burst, resetActive = true)
        burstScheduler.step(
            nowMs = 5_200.0,
            videoW = 1920f,
            videoH = 1080f,
            areaRatio = 1.0f,
            speed = 1.0f,
            dmScale = 0.8f,
            measureWidthAtFontPx = measure,
        )
        assertTrue(burstScheduler.activeScrollItems.size <= 10)
        assertTrue(burstScheduler.activeTopItems.size <= 4)
        assertTrue(burstScheduler.activeBottomItems.size <= 3)

        // 3. 6-minute segment prefetch plan & seamless boundary merge (retains trailing 10s without disappearing)
        assertEquals(1L to null, resolveDanmakuSegmentPlan(120_000L))
        assertEquals(1L to 2L, resolveDanmakuSegmentPlan(DANMAKU_SEGMENT_DURATION_MS - 15_000L))
        assertEquals(2L to null, resolveDanmakuSegmentPlan(DANMAKU_SEGMENT_DURATION_MS + 1_000L))
        val seg1 =
            listOf(
                Dan(at = 100_000L, text = "old", color = 0xFFFFFF, mode = 1, size = 25),
                Dan(at = 355_000L, text = "tail", color = 0xFFFFFF, mode = 1, size = 25),
            )
        val seg2 =
            listOf(
                Dan(at = 355_000L, text = "tail", color = 0xFFFFFF, mode = 1, size = 25),
                Dan(at = 361_000L, text = "next", color = 0xFFFFFF, mode = 1, size = 25),
            )
        val merged = mergeDanmakuSegments(seg1, seg2, retainPrimaryMinAtMs = 350_000L)
        assertEquals(listOf("tail", "next"), merged.map { it.text })

        // 4. O(log N) left-wing window signature stability (avoids redundant foldDanmakuStream runs)
        val sig1 = computeDanmakuStreamWindowSignature(comments, currentTimeMs = 1_500L)
        val sig2 = computeDanmakuStreamWindowSignature(comments, currentTimeMs = 1_750L)
        assertEquals(DanmakuStreamWindowSignature(0, 5, 4), sig1)
        assertEquals(sig1, sig2)
    }

    @Test
    fun pendingSeekTrackerPreventsSnapbackAndUnlocksReliably() {
        val tracker = PendingSeekTracker()

        // 1. Far seek on slow ISO (02:00 -> 45:00): stale origin reports and 0ms resets MUST stay pinned to target
        val seq1 = tracker.beginSeek(targetMs = 2_700_000L, originMs = 120_000L, nowMs = 1_000L, mvcRenderedPairs = 50L)
        assertEquals(1L, seq1)
        assertTrue(tracker.isPending)
        assertEquals(2_700_000L, tracker.resolveReportedPosition(120_000L, nowMs = 1_065L, isPlayerReady = true, mvcRenderedPairs = 50L))
        assertEquals(2_700_000L, tracker.resolveReportedPosition(0L, nowMs = 1_130L, isPlayerReady = false, mvcRenderedPairs = 50L))
        assertTrue(tracker.isPending)

        // Arrival within 2.5s tolerance while READY unlocks immediately
        assertEquals(2_698_800L, tracker.resolveReportedPosition(2_698_800L, nowMs = 1_800L, isPlayerReady = true, mvcRenderedPairs = 51L))
        assertFalse(tracker.isPending)

        // 2. Distant Blu-ray GOP keyframe landing (target 45:00, keyframe at 44:53 = 7s offset):
        // holds target while buffering, unlocks cleanly once forward progress advances steadily near target
        tracker.beginSeek(targetMs = 2_700_000L, originMs = 120_000L, nowMs = 5_000L, mvcRenderedPairs = 100L)
        assertEquals(2_700_000L, tracker.resolveReportedPosition(2_693_000L, nowMs = 5_400L, isPlayerReady = true, mvcRenderedPairs = 100L))
        assertTrue(tracker.isPending)
        assertEquals(2_700_000L, tracker.resolveReportedPosition(2_693_120L, nowMs = 5_520L, isPlayerReady = true, mvcRenderedPairs = 101L))
        assertTrue(tracker.isPending)
        assertEquals(2_693_240L, tracker.resolveReportedPosition(2_693_240L, nowMs = 5_640L, isPlayerReady = true, mvcRenderedPairs = 102L))
        assertFalse(tracker.isPending)

        // 3. ExoPlayer DISCONTINUITY_REASON_SEEK + READY unlocks even on wide GOP offset
        tracker.beginSeek(targetMs = 1_800_000L, originMs = 60_000L, nowMs = 10_000L)
        tracker.onSeekDiscontinuity()
        // Still buffering -> stay locked
        assertEquals(1_800_000L, tracker.resolveReportedPosition(1_792_000L, nowMs = 10_200L, isPlayerReady = false))
        assertTrue(tracker.isPending)
        // READY away from stale origin -> unlock
        assertEquals(1_792_000L, tracker.resolveReportedPosition(1_792_000L, nowMs = 10_400L, isPlayerReady = true))
        assertFalse(tracker.isPending)

        // 4. Rapid consecutive drag override: old target landing must NOT unlock newer target
        val sA = tracker.beginSeek(targetMs = 600_000L, originMs = 10_000L, nowMs = 20_000L)
        val sB = tracker.beginSeek(targetMs = 3_600_000L, originMs = 600_000L, nowMs = 20_300L)
        assertTrue(sB > sA)
        assertEquals(3_600_000L, tracker.resolveReportedPosition(600_000L, nowMs = 20_500L, isPlayerReady = true))
        assertTrue(tracker.isPending)
        assertEquals(3_599_500L, tracker.resolveReportedPosition(3_599_500L, nowMs = 21_200L, isPlayerReady = true))
        assertFalse(tracker.isPending)

        // 5. Safety timeout fallback (15s) prevents permanent lock on broken streams
        tracker.beginSeek(targetMs = 2_000_000L, originMs = 50_000L, nowMs = 30_000L)
        assertEquals(2_000_000L, tracker.resolveReportedPosition(50_000L, nowMs = 44_999L, isPlayerReady = false))
        assertTrue(tracker.isPending)
        assertEquals(50_000L, tracker.resolveReportedPosition(50_000L, nowMs = 45_000L, isPlayerReady = false))
        assertFalse(tracker.isPending)
    }

    @Test
    fun bandwidthMeterSamplerAndBufferingHudFormatting() {
        val sampler = BandwidthMeterSampler(windowMs = 1_200L, staleTimeoutMs = 2_000L)

        // Unsupported TrafficStats (-1) returns 0 cleanly
        assertEquals(0L, sampler.recordSample(-1L, 1_000L))

        // Baseline sample establishes anchor -> 0 B/s
        assertEquals(0L, sampler.recordSample(10_000_000L, 1_000L))

        // +9.2 MiB over 500 ms -> ~18.4 MiB/s
        val ninePointTwoMib = (9.2 * 1024.0 * 1024.0).toLong()
        val bps1 = sampler.recordSample(10_000_000L + ninePointTwoMib, 1_500L)
        assertTrue("Expected ~18.4 MiB/s, got $bps1", bps1 in 19_000_000L..19_600_000L)
        assertEquals("18.4 MB/s", formatBandwidthSpeedCompact(bps1))

        // Counter wrap/reset gracefully resets without negative spikes
        assertEquals(0L, sampler.recordSample(500L, 2_000L))
        // +320 KiB over 500 ms -> 640 KiB/s
        val bps2 = sampler.recordSample(500L + 320L * 1024L, 2_500L)
        assertEquals("640 KB/s", formatBandwidthSpeedCompact(bps2))

        // Zero / sub-1KiB/s omits speed text instead of awkward "0 KB/s"
        assertEquals("", formatBandwidthSpeedCompact(0L))
        assertEquals("", formatBandwidthSpeedCompact(512L))

        // Stalled traffic decays to 0 after staleTimeoutMs
        sampler.recordSample(500L + 320L * 1024L, 3_800L)
        assertEquals(0L, sampler.recordSample(500L + 320L * 1024L, 4_600L))

        // Buffering HUD label formatting: network vs local vs retry
        assertEquals(
            "正在定位 · 18.4 MB/s",
            formatBufferingHudLabel(BufferingHudKind.SEEKING, bps1, isLocalPlayback = false),
        )
        assertEquals(
            "正在缓冲 · 640 KB/s",
            formatBufferingHudLabel(BufferingHudKind.BUFFERING, bps2, isLocalPlayback = false),
        )
        assertEquals(
            "正在定位",
            formatBufferingHudLabel(BufferingHudKind.SEEKING, bps1, isLocalPlayback = true),
        )
        assertEquals(
            "正在缓冲",
            formatBufferingHudLabel(BufferingHudKind.BUFFERING, 0L, isLocalPlayback = false),
        )
        assertEquals(
            "重连 2/3",
            formatBufferingHudLabel(BufferingHudKind.RETRYING, 0L, isLocalPlayback = false, retryStatus = "重连 2/3"),
        )

        // 350 ms anti-flicker debounce tracker
        val debounce = BufferingHudDebounceTracker(delayMs = 350L)
        assertFalse(debounce.update(isWaiting = true, nowMs = 1_000L))
        assertFalse(debounce.update(isWaiting = true, nowMs = 1_349L))
        assertTrue(debounce.update(isWaiting = true, nowMs = 1_350L))
        // Ends immediately upon completion
        assertFalse(debounce.update(isWaiting = false, nowMs = 1_400L))
        // Sub-350ms local seek never flashes
        assertFalse(debounce.update(isWaiting = true, nowMs = 2_000L))
        assertFalse(debounce.update(isWaiting = true, nowMs = 2_250L))
        assertFalse(debounce.update(isWaiting = false, nowMs = 2_260L))
        // Immediate mode (retrying) shows right away
        assertTrue(debounce.update(isWaiting = true, nowMs = 3_000L, immediate = true))
    }

    @Test
    fun biliPlaylistOpensAtPlayingCidInDisplayOrder() {
        val parts = (1..50).map { Entry("BV1test", "P$it", version = (5_000_000_000L + it).toString()) }
        val reversed = parts.asReversed()
        assertEquals(25, biliPartScrollIndex(parts, "5000000025"))
        assertEquals(26, biliPartScrollIndex(reversed, "5000000025"))
        assertEquals(50, biliPartScrollIndex(parts, "5000000050"))
        assertEquals(0, biliPartScrollIndex(reversed, "5000000050"))
        assertEquals(0, biliPartScrollIndex(parts, "5000000001"))
    }

    @Test
    fun biliPlaylistOpensAtStartWithoutAMatchingPart() {
        val parts = listOf(Entry("BV1test", "P1", version = "123"), Entry("BV1test", "P2"))
        assertEquals(0, biliPartScrollIndex(parts, ""))
        assertEquals(0, biliPartScrollIndex(parts, "999"))
        assertEquals(0, biliPartScrollIndex(parts.take(1), "123"))
        assertEquals(0, biliPartScrollIndex(emptyList(), "123"))
    }

    @Test
    fun frameRequestGateAndStableSlotKeysPreventStaleOverwriteAndReuse() {
        val gate = FrameRequestGate()
        val req1 = gate.beginPrimaryRequest()
        assertTrue(gate.isPrimaryCurrent(req1))

        val moreAnchor1 = gate.beginLoadMore()
        assertTrue(gate.isLoadMoreCurrent(moreAnchor1))

        // User switches sort or hits refresh before req1 / moreAnchor1 returns
        val req2 = gate.beginPrimaryRequest()
        assertFalse(gate.isPrimaryCurrent(req1))
        assertFalse(gate.isLoadMoreCurrent(moreAnchor1))
        assertTrue(gate.isPrimaryCurrent(req2))

        val e1 = Entry(id = "BV1aaa", name = "A", art = "https://img/a.jpg")
        val e2 = Entry(id = "BV1bbb", name = "B", art = "https://img/b.jpg")
        val e1Dup = Entry(id = "BV1aaa", name = "A dup", art = "https://img/a.jpg")

        val keysOriginal = buildStableEntrySlotKeys(0, "", listOf(e1, e2, e1Dup))
        val keysSorted = buildStableEntrySlotKeys(0, "", listOf(e2, e1))

        // Duplicate entries receive unique keys so Compose never crashes
        assertEquals(3, keysOriginal.distinct().size)
        // Re-ordered entries keep identity-based keys instead of positional indices
        assertEquals(keysOriginal[1], keysSorted[0])
        assertEquals(keysOriginal[0], keysSorted[1])
        assertNotEquals(
            buildStableEntryRowKey(0, "", keysOriginal.take(2)),
            buildStableEntryRowKey(0, "", keysSorted),
        )
    }

    @Test
    fun sliderDragArbiterSeparatesHorizontalDragVerticalScrollAndTap() {
        // 1. Vertical scroll gesture immediately yields to parent scroll container
        val vArbiter = SliderDragArbiter(downX = 100f, downY = 200f, touchSlopPx = 12f)
        assertEquals(SliderDragDecision.UNDECIDED, vArbiter.onMove(104f, 206f))
        assertEquals(SliderDragDecision.VERTICAL_SCROLL, vArbiter.onMove(105f, 222f))
        assertFalse(vArbiter.shouldCommitTapOnRelease(wasConsumed = false))
        // Decision stays locked even if finger subsequently drifts horizontally
        assertEquals(SliderDragDecision.VERTICAL_SCROLL, vArbiter.onMove(180f, 224f))

        // 2. Explicit horizontal drag captures slider
        val hArbiter = SliderDragArbiter(downX = 100f, downY = 200f, touchSlopPx = 12f)
        assertEquals(SliderDragDecision.UNDECIDED, hArbiter.onMove(108f, 202f))
        assertEquals(SliderDragDecision.HORIZONTAL_SLIDER, hArbiter.onMove(120f, 204f))
        assertFalse(hArbiter.shouldCommitTapOnRelease(wasConsumed = false))

        // 3. Clean tap within touchSlop commits on release unless already consumed
        val tapArbiter = SliderDragArbiter(downX = 100f, downY = 200f, touchSlopPx = 12f)
        assertEquals(SliderDragDecision.UNDECIDED, tapArbiter.onMove(104f, 203f))
        assertTrue(tapArbiter.shouldCommitTapOnRelease(wasConsumed = false))
        assertFalse(tapArbiter.shouldCommitTapOnRelease(wasConsumed = true))
    }

    // ==================== Bilibili Phase 1 Upgrade Tests ====================

    @Test
    fun biliCdnSelectorRanksDomesticUposAboveOverseasAndDemotesAllPcdnIncludingLiteralIps() {
        val ipv4Pcdn = "https://114.80.12.34:4483/upgcxcode/video.m4s"
        val ipv6Pcdn = "https://[240e:3b1:1234::1]:4483/upgcxcode/video.m4s"
        val mcdn = "https://xy123x.mcdn.bilivideo.cn:4483/v.m4s"
        val szbdyd = "https://node.szbdyd.com/v.m4s"
        val bcache = "https://pcdn-bcache.example.com/v.m4s"
        val akamai = "https://upos-hz-mirrorakam.akamaized.net/v.m4s"
        val aliOv = "https://upos-sz-mirroraliov.bilivideo.com/v.m4s"
        val bilivideo = "https://cn-sh-ct-01-01.bilivideo.com/v.m4s"
        val otherUpos = "https://upos-sz-mirrorbd.bilivideo.com/v.m4s"
        val tier1Cos = "https://upos-sz-mirrorcos.bilivideo.com/v.m4s"

        assertEquals(100, scoreCdnUrl(tier1Cos))
        assertEquals(70, scoreCdnUrl(otherUpos))
        assertEquals(40, scoreCdnUrl(bilivideo))
        assertEquals(10, scoreCdnUrl(akamai))
        assertEquals(10, scoreCdnUrl(aliOv))
        assertEquals(-100, scoreCdnUrl(mcdn))
        assertEquals(-100, scoreCdnUrl(szbdyd))
        assertEquals(-100, scoreCdnUrl(bcache))
        assertEquals(-100, scoreCdnUrl(ipv4Pcdn))
        assertEquals(-100, scoreCdnUrl(ipv6Pcdn))

        val ranked =
            rankCdnUrls(
                baseUrl = ipv4Pcdn,
                backupUrls =
                    listOf(akamai, mcdn, bilivideo, tier1Cos, otherUpos, ipv6Pcdn, tier1Cos),
            )
        // Deduplicated and ordered strictly from Tier 1 -> Tier 2 -> Tier 3 -> Tier 4 -> Tier 5 (never dropped!)
        assertEquals(7, ranked.size)
        assertEquals(tier1Cos, ranked[0])
        assertEquals(otherUpos, ranked[1])
        assertEquals(bilivideo, ranked[2])
        assertEquals(akamai, ranked[3])
        assertTrue(ranked.takeLast(3).containsAll(listOf(ipv4Pcdn, mcdn, ipv6Pcdn)))
    }

    @Test
    fun resilientChunkedEngineHandlesHttp200ContentLengthWithoutPremature2MiBEof() {
        val totalSize = 5_000
        val payload = ByteArray(totalSize) { (it * 31 and 0xFF).toByte() }
        val chunkSize = 1_500L
        var openCalls = 0

        val upstream =
            object : ChunkStreamUpstream {
                private var pos = 0
                private var end = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openCalls++
                    pos = position.toInt()
                    val avail = (totalSize - pos).coerceAtLeast(0)
                    val chunkLen = minOf(length.toInt(), avail)
                    end = pos + chunkLen
                    // Simulate HTTP 200: ONLY Content-Length (remaining bytes), NO Content-Range header!
                    return ChunkOpenResult(
                        bytesReturned = chunkLen.toLong(),
                        responseHeaders = mapOf("Content-Length" to listOf(avail.toString())),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, end - pos)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf("https://cdn-http200.example/v.mp4"),
                chunkSizeBytes = chunkSize,
            )
        val reportedLen = engine.open("https://cdn-http200.example/v.mp4", 0L, C.LENGTH_UNSET.toLong())
        assertEquals(totalSize.toLong(), reportedLen)

        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(512)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        assertArrayEquals(payload, out.toByteArray())
        assertTrue("Expected multi-chunk reads without premature EOF", openCalls >= 4)
    }

    @Test
    fun resilientChunkedEngineHotFailsOverOn403And503AndMidStreamIoAtExactOffset() {
        val totalSize = 4_096
        val payload = ByteArray(totalSize) { ((it xor 0x5A) and 0xFF).toByte() }
        val chunkSize = 1_024L
        val node0 = "https://bad-403.example/v.m4s"
        val node1 = "https://flaky-mid.example/v.m4s"
        val node2 = "https://healthy-upos.example/v.m4s"
        val activeHolder = java.util.concurrent.atomic.AtomicInteger(0)
        val openedUrls = mutableListOf<Pair<String, Long>>()

        val upstream =
            object : ChunkStreamUpstream {
                private var activeNode = ""
                private var pos = 0
                private var end = 0
                private var bytesReadThisChunk = 0

                override fun open(url: String, position: Long, length: Long): ChunkOpenResult {
                    openedUrls += url to position
                    if (url == node0) throw ChunkHttpStatusException(403, "Forbidden")
                    if (url == node1 && position >= 2_048L) {
                        throw ChunkHttpStatusException(503, "Service Unavailable")
                    }
                    activeNode = url
                    pos = position.toInt()
                    val chunkLen = minOf(length.toInt(), (totalSize - pos).coerceAtLeast(0))
                    end = pos + chunkLen
                    bytesReadThisChunk = 0
                    val rangeEnd = (end - 1).coerceAtLeast(pos)
                    return ChunkOpenResult(
                        bytesReturned = chunkLen.toLong(),
                        responseHeaders =
                            mapOf(
                                "Content-Range" to listOf("bytes $pos-$rangeEnd/$totalSize"),
                                "Content-Length" to listOf(chunkLen.toString()),
                            ),
                    )
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (pos >= end) return C.RESULT_END_OF_INPUT
                    // Simulate mid-chunk socket timeout on node1 halfway through chunk 1 (position 1024..2047)
                    if (activeNode == node1 && pos >= 1_536 && bytesReadThisChunk > 0) {
                        throw java.net.SocketTimeoutException("Read timed out")
                    }
                    val n = minOf(length, end - pos, 256)
                    System.arraycopy(payload, pos, buffer, offset, n)
                    pos += n
                    bytesReadThisChunk += n
                    return n
                }

                override fun close() {}
            }

        val engine =
            ResilientChunkedStreamEngine(
                upstream = upstream,
                candidateUrls = listOf(node0, node1, node2),
                chunkSizeBytes = chunkSize,
                activeIndexHolder = activeHolder,
            )
        assertEquals(totalSize.toLong(), engine.open(node0, 0L, C.LENGTH_UNSET.toLong()))

        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(256)
        while (true) {
            val n = engine.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        engine.close()

        // Byte-exact continuous payload across 403 -> node1 -> mid-chunk timeout -> node2
        assertArrayEquals(payload, out.toByteArray())
        // Active holder remembered healthy node2 (index 2)
        assertEquals(2, activeHolder.get())
        assertEquals(node2, engine.currentActiveUrl)
        // Verify node2 resumed right at exact offset 1536 where node1 timed out
        assertTrue(openedUrls.any { it.first == node2 && it.second == 1_536L })

        // Subsequent open (seek) starts directly on sticky healthy node2 without hitting bad node0!
        openedUrls.clear()
        engine.open(node0, 2_048L, 512L)
        assertEquals(node2, openedUrls.first().first)
        assertEquals(2_048L, openedUrls.first().second)
        engine.close()
    }

    @Test
    fun biliPgcRedirectUrlExtractionAndDirectRefParsing() {
        assertEquals(
            "789012",
            extractRedirectEpId("https://www.bilibili.com/bangumi/play/ep789012?from_spmid=123"),
        )
        assertNull(extractRedirectEpId("https://www.bilibili.com/video/BV1xx411c7mD"))
        assertNull(extractRedirectEpId(""))

        // Direct IDs & canonical URLs
        assertEquals("BV1YmUKzLEyc", parseBiliDirectRef("BV1YmUKzLEyc")?.id)
        val av = parseBiliDirectRef("av170001")
        assertEquals("av170001", av?.id)
        assertEquals("170001", av?.aid)

        val ep = parseBiliDirectRef("https://www.bilibili.com/bangumi/play/ep812345?theme=movie")
        assertEquals("ep:812345", ep?.id)
        assertEquals("bili_pgc_ep", ep?.itemType)

        val ss = parseBiliDirectRef("https://m.bilibili.com/bangumi/play/ss45678")
        assertEquals("ss:45678", ss?.id)
        assertEquals("45678", ss?.seriesId)
        assertEquals("bili_pgc_season", ss?.itemType)

        val avUrl = parseBiliDirectRef("分享给你 https://www.bilibili.com/video/av12345/?p=3")
        assertEquals("av12345", avUrl?.id)
        assertEquals("3", avUrl?.version)

        assertNull(parseBiliDirectRef("https://evil.bilibili.com.invalid/bangumi/play/ep123"))
    }

    @Test
    fun biliPgcSeasonDetailParsingMultiSeasonEpisodesBonusAndResumeProgress() {
        val resultJson =
            JSONObject(
                """{
                    "season_id": 42001,
                    "type": 1,
                    "title": "凡人修仙传",
                    "cover": "http://i0.hdslb.com/pgc.jpg",
                    "evaluate": "少年韩立修仙之路",
                    "new_ep": {"desc": "更新至第102话"},
                    "rating": {"score": 9.7},
                    "areas": [{"name": "中国大陆"}],
                    "styles": ["奇幻", "武侠"],
                    "seasons": [
                        {"season_id": 42001, "season_title": "第一季"},
                        {"season_id": 42002, "season_title": "第二季"}
                    ],
                    "episodes": [
                        {"id": 9001, "aid": 1001, "cid": 2001, "title": "1", "long_title": "初入江湖", "cover": "//i0.hdslb.com/ep1.jpg", "duration": 1440000, "badge": ""},
                        {"id": 9002, "aid": 1002, "cid": 2002, "title": "2", "long_title": "七玄门试炼", "cover": "http://i0.hdslb.com/ep2.jpg", "duration": 1500000, "badge": "会员"}
                    ],
                    "section": [
                        {
                            "title": "预告花絮",
                            "episodes": [
                                {"id": 9901, "aid": 1901, "cid": 2901, "title": "PV1", "long_title": "先导预告", "cover": "http://i0.hdslb.com/pv.jpg", "duration": 90000}
                            ]
                        }
                    ],
                    "user_status": {
                        "follow": 1,
                        "progress": {"last_ep_id": 9002, "last_time": 345}
                    }
                }"""
            )

        val detail = parsePgcSeasonDetail(resultJson)
        assertEquals("42001", detail.seasonId)
        assertEquals("9.7", detail.rating)
        assertTrue(detail.followed)
        assertEquals("ep:9002", detail.focusEpisodeId)
        assertEquals(2, detail.seasons.size)
        assertEquals(listOf("ss:42001", "ss:42002"), detail.seasons.map { it.id })
        assertEquals(2, detail.episodes.size)
        assertEquals("第1话 · 初入江湖", detail.episodes[0].name)
        assertEquals(1_440_000L, detail.episodes[0].duration)
        assertEquals(1_500_000L, detail.episodes[1].duration)
        assertEquals(345_000L, detail.episodes[1].progress)
        assertEquals("bili_pgc_ep", detail.episodes[1].itemType)
        assertEquals(1, detail.bonusSections.size)
        assertEquals("预告花絮", detail.bonusSections[0].name)

        val page = buildPgcDetailPage(detail)
        assertEquals("bili_pgc_season", page.hero?.itemType)
        assertEquals("ss:42001", page.selectedSeasonId)
        assertEquals("ep:9002", page.focusEpisodeId)
        assertEquals(2, page.sections.size)
    }

    @Test
    fun biliPgcSeasonKeepsShortPreviewDurationInMilliseconds() {
        // 间谍过家家 includes next-episode previews in the main list.
        val result =
            JSONObject(
                """{
                    "season_id": 41410,
                    "episodes": [
                        {"id": 508404, "title": "1", "duration": 1451000},
                        {"id": 511074, "title": "3", "badge": "预告", "duration": 11000}
                    ]
                }"""
            )

        assertEquals(listOf(1_451_000L, 11_000L), parsePgcSeasonDetail(result).episodes.map { it.duration })
    }

    @Test
    fun biliPgcSeasonKeepsShortBonusPvDurationsInMilliseconds() {
        // Short PVs from 兽电战队强龙者 (ss46698) and 假面骑士圣刃 (ss47985).
        val result =
            JSONObject(
                """{
                    "section": [{
                        "title": "PV",
                        "episodes": [
                            {"id": 790038, "title": "5s PV", "duration": 7000},
                            {"id": 790036, "title": "15s PV", "duration": 19000},
                            {"id": 826376, "title": "15s PV", "duration": 16000}
                        ]
                    }]
                }"""
            )

        val previews = parsePgcSeasonDetail(result).bonusSections.single().entries
        assertEquals(listOf(7_000L, 19_000L, 16_000L), previews.map { it.duration })
    }

    @Test
    fun biliPgcV2PlayUrlParsingAndOpEdClipChaptersIntegration() {
        val v2Response =
            JSONObject(
                """{
                    "code": 0,
                    "result": {
                        "video_info": {
                            "quality": 120,
                            "is_preview": 1,
                            "clip_info_list": [
                                {"clipType": "CLIP_TYPE_OP", "start": 10, "end": 100},
                                {"clipType": "CLIP_TYPE_ED", "start": 1260, "end": 1350}
                            ],
                            "dash": {
                                "video": [
                                    {"id": 120, "codecid": 12, "codecs": "hev1.1.6.L150", "width": 3840, "height": 2160, "bandwidth": 8000000, "baseUrl": "https://xy1.mcdn.bilivideo.cn/4k.m4s", "backupUrl": ["https://upos-sz-mirrorcos.bilivideo.com/4k.m4s"]}
                                ],
                                "audio": [
                                    {"id": 30280, "codecs": "mp4a.40.2", "bandwidth": 192000, "baseUrl": "https://upos-sz-mirrorhw.bilivideo.com/a.m4s"}
                                ]
                            }
                        }
                    }
                }"""
            )

        val sel = selectBiliStreams(v2Response)
        assertEquals(120, sel.selectedQn)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/4k.m4s", sel.videoUrl)
        assertEquals(2, sel.videoUrls.size)
        assertTrue(sel.isPreview)
        assertTrue(sel.previewNotice.isNotBlank())
        assertEquals(3, sel.chapters.size)
        assertEquals("IntroStart", sel.chapters[0].markerType)
        assertEquals(10_000L, sel.chapters[0].at)
        assertEquals("IntroEnd", sel.chapters[1].markerType)
        assertEquals(100_000L, sel.chapters[1].at)
        assertEquals("CreditsStart", sel.chapters[2].markerType)
        assertEquals(1_260_000L, sel.chapters[2].at)

        // End-to-end verification with PureVideo's generic skip-intro/skip-credits detector
        val opSkip = detectActiveSkipSegment(positionMs = 25_000L, durationMs = 1_400_000L, chapters = sel.chapters)
        assertNotNull(opSkip)
        assertEquals("跳过片头", opSkip?.label)
        assertEquals(100_000L, opSkip?.targetMs)

        val edSkip = detectActiveSkipSegment(positionMs = 1_280_000L, durationMs = 1_400_000L, chapters = sel.chapters)
        assertNotNull(edSkip)
        assertEquals("跳过片尾", edSkip?.label)
    }

    @Test
    fun biliSilentVideoWithoutAudioTracksSucceedsAndMultiSegmentDurlPreserved() {
        // 1. Silent video: dash.audio is empty array -> MUST succeed without throwing!
        val silentJson =
            JSONObject(
                """{
                    "quality": 80,
                    "dash": {
                        "video": [
                            {"id": 80, "codecid": 12, "codecs": "hev1", "width": 1920, "height": 1080, "bandwidth": 3000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/silent.m4s"}
                        ],
                        "audio": []
                    }
                }"""
            )
        val silentSel = selectBiliStreams(silentJson, JSONObject())
        assertEquals(80, silentSel.selectedQn)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/silent.m4s", silentSel.videoUrl)
        assertEquals("", silentSel.audioUrl)
        assertTrue(silentSel.audioUrls.isEmpty())
        assertEquals(0, silentSel.selectedAudioId)

        // 2. Multi-segment durl (size = 3) -> MUST preserve all 3 segments instead of singleOrNull() dropping them
        val multiDurl =
            JSONObject(
                """{
                    "quality": 64,
                    "durl": [
                        {"url": "https://114.80.1.2/seg1.flv", "backup_url": ["https://upos-sz-mirrorcos.bilivideo.com/seg1.flv"]},
                        {"url": "https://upos-sz-mirrorhw.bilivideo.com/seg2.flv"},
                        {"url": "https://upos-sz-mirrorali.bilivideo.com/seg3.flv"}
                    ]
                }"""
            )
        val multiSel = selectBiliStreams(JSONObject(), multiDurl)
        assertEquals(64, multiSel.selectedQn)
        assertEquals(3, multiSel.videoSegments.size)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/seg1.flv", multiSel.videoSegments[0].first())
        assertEquals("https://upos-sz-mirrorhw.bilivideo.com/seg2.flv", multiSel.videoSegments[1].first())
        assertEquals("https://upos-sz-mirrorali.bilivideo.com/seg3.flv", multiSel.videoSegments[2].first())
    }

    @Test
    fun biliColorHintInjectedForHdr10AndDolbyVisionStreams() {
        val dvJson =
            JSONObject(
                """{
                    "dash": {
                        "video": [
                            {"id": 126, "codecid": 12, "codecs": "dvh1.05.06", "width": 3840, "height": 2160, "bandwidth": 12000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/dv.m4s"},
                            {"id": 125, "codecid": 12, "codecs": "hev1.2.4.L153", "width": 3840, "height": 2160, "bandwidth": 10000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/hdr.m4s"},
                            {"id": 120, "codecid": 12, "codecs": "hev1.1.6.L150", "width": 3840, "height": 2160, "bandwidth": 8000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/4k.m4s"}
                        ],
                        "audio": [{"id": 30280, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/a.m4s"}]
                    }
                }"""
            )
        val dvSel = selectBiliStreams(dvJson, preferredQn = 126)
        assertEquals("Dolby Vision", dvSel.colorHint?.hdrFormatTag)
        assertEquals(C.COLOR_SPACE_BT2020, dvSel.colorHint?.colorSpace)
        assertEquals(C.COLOR_TRANSFER_ST2084, dvSel.colorHint?.colorTransfer)

        val hdrSel = selectBiliStreams(dvJson, preferredQn = 125)
        assertEquals("HDR10", hdrSel.colorHint?.hdrFormatTag)
        assertEquals(C.COLOR_SPACE_BT2020, hdrSel.colorHint?.colorSpace)
        assertEquals(C.COLOR_TRANSFER_ST2084, hdrSel.colorHint?.colorTransfer)

        val sdrSel = selectBiliStreams(dvJson, preferredQn = 120)
        assertNull(sdrSel.colorHint)
    }

    @Test
    fun biliWbiSigningWithDmAntiBotParamsAndTtlCrossMidnightCache() {
        val signedWithDm =
            signWbi(
                params = mapOf("bvid" to "BV1xx411c7mD", "cid" to 12345),
                key = "ea1db124af3c7062474693fa704f4ff8",
                timeSec = 1702204169L,
                includeDmParams = true,
            )
        assertTrue("dm_img_list=" in signedWithDm)
        assertTrue("dm_img_str=" in signedWithDm)
        assertTrue("dm_cover_img_str=" in signedWithDm)
        assertTrue("dm_img_inter=" in signedWithDm)
        assertTrue("wts=1702204169" in signedWithDm)
        assertEquals(32, signedWithDm.substringAfter("w_rid=").length)

        // Cache TTL (6h) + Asia/Shanghai midnight rotation + explicit invalidate()
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        // 2026-12-23 23:30:00 +08:00
        var nowMs =
            java.time.ZonedDateTime.of(2026, 12, 23, 23, 30, 0, 0, zone).toInstant().toEpochMilli()
        var fetchCount = 0
        val cache = BiliWbiKeyCache(ttlMs = 6L * 3600L * 1000L, zoneId = zone, clockMs = { nowMs })

        assertEquals("key-1", cache.getOrFetch { fetchCount++; "key-$fetchCount" })
        // 15 minutes later (23:45 same day): still valid
        nowMs += 15L * 60L * 1000L
        assertEquals("key-1", cache.getOrFetch { fetchCount++; "key-$fetchCount" })
        assertEquals(1, fetchCount)

        // 20 minutes later (00:05 next calendar day in Asia/Shanghai): MUST invalidate even though < 6h!
        nowMs += 20L * 60L * 1000L
        assertFalse(cache.isValid(nowMs))
        assertEquals("key-2", cache.getOrFetch { fetchCount++; "key-$fetchCount" })
        assertEquals(2, fetchCount)

        // 6 hours + 1 ms later on same day: MUST invalidate via TTL
        nowMs += 6L * 3600L * 1000L + 1L
        assertFalse(cache.isValid(nowMs))
        assertEquals("key-3", cache.getOrFetch { fetchCount++; "key-$fetchCount" })
        assertEquals(3, fetchCount)

        // Explicit invalidate (e.g. -352 self-heal)
        cache.invalidate()
        assertEquals("key-4", cache.getOrFetch { fetchCount++; "key-$fetchCount" })
        assertEquals(4, fetchCount)
    }

    @Test
    fun biliAuthRsaOaepCorrespondPathAndRefreshCsrfHtmlExtraction() {
        val ts = 1735000000123L
        val path1 = generateCorrespondPath(ts)
        val path2 = generateCorrespondPath(ts)
        // Bilibili's RSA-1024 public key emits 128-byte ciphertext = 256 lowercase hex chars
        assertEquals(256, path1.length)
        assertTrue(path1.matches(Regex("^[0-9a-f]{256}$")))
        // OAEP uses random salt per call so ciphertexts differ for same plaintext
        assertNotEquals(path1, path2)

        val html = """<html><body><div id="1-name">a1b2c3d4e5f60718293a4b5c</div></body></html>"""
        assertEquals("a1b2c3d4e5f60718293a4b5c", parseRefreshCsrfFromHtml(html))
        assertEquals("", parseRefreshCsrfFromHtml("<html><body>no token</body></html>"))
    }

    @Test
    fun biliAuthCookieDeduplicationSetCookieMergeAndCredentialsRoundTrip() {
        // Deduplicate keys, later value wins
        val merged =
            mergeCookies(
                "buvid3=old_b3; SESSDATA=old_sess; b_nut=100",
                "buvid3=new_b3; bili_jct=csrf_123; buvid4=b4_val",
            )
        val map = parseCookieMap(merged)
        assertEquals("new_b3", map["buvid3"])
        assertEquals("old_sess", map["SESSDATA"])
        assertEquals("csrf_123", map["bili_jct"])
        assertEquals("b4_val", map["buvid4"])
        assertEquals(1, merged.split(';').count { it.trim().startsWith("buvid3=") })

        // Set-Cookie merge ignores Path/HttpOnly/Expires attributes
        val afterSetCookie =
            mergeCookiesWithSetCookie(
                existing = "SESSDATA=old; bili_jct=old_jct; DedeUserID=42",
                setCookieHeaders =
                    listOf(
                        "SESSDATA=fresh_sess; Domain=.bilibili.com; Path=/; HttpOnly",
                        "bili_jct=fresh_jct; Path=/; Max-Age=15552000",
                    ),
            )
        assertEquals("fresh_sess", extractCookieValueRaw(afterSetCookie, "SESSDATA"))
        assertEquals("fresh_jct", extractCookieValueRaw(afterSetCookie, "bili_jct"))
        assertEquals("42", extractCookieValueRaw(afterSetCookie, "DedeUserID"))

        // Structured BiliCredentials encode/decode + backward compat with legacy plain cookie string
        val creds =
            BiliCredentials(
                cookie = afterSetCookie,
                refreshToken = "ac_time_999",
                buvid3 = "B3-XYZ",
                buvid4 = "B4-ABC",
                bNut = "1735000000",
                bLsid = "AABBCCDD_19400000000",
                lastCookieCheckMs = 1735000000000L,
            )
        val encoded = creds.encodeSecret()
        assertTrue(encoded.startsWith("{"))
        val decoded = BiliCredentials.decodeSecret(encoded)
        assertEquals(creds, decoded)
        assertEquals("fresh_jct", extractCookieValue(encoded, "bili_jct"))

        val legacyDecoded = BiliCredentials.decodeSecret("SESSDATA=leg; bili_jct=leg_jct")
        assertEquals("SESSDATA=leg; bili_jct=leg_jct", legacyDecoded.cookie)
        assertEquals("", legacyDecoded.refreshToken)
        assertEquals("leg_jct", extractCookieValue("SESSDATA=leg; bili_jct=leg_jct", "bili_jct"))
    }

    @Test
    fun biliAuthFingerprintGeneratorsFormatValidLsidUuidAndBuvid() {
        val lsid = generateBiliLsid(nowMs = 0x19400001234L, randomHex8 = "deadbeef")
        assertEquals("DEADBEEF_19400001234", lsid)

        val randomLsid = generateBiliLsid()
        assertTrue(randomLsid.matches(Regex("^[0-9A-F]{8}_[0-9A-F]+$")))

        val uuid = generateBiliUuid(nowMs = 12345L)
        assertTrue(uuid.endsWith("12345infoc"))
        assertTrue(generateFallbackBuvid3().endsWith("infoc"))
    }

    @Test
    fun biliErrorTranslatorMapsAllCriticalBusinessErrorCodes() {
        assertTrue("大会员" in translateBiliError(-10403, "大会员专享", isLoggedIn = true))
        assertTrue("地区" in translateBiliError(-10403, "非常抱歉，根据版权方要求您所在的地区无法观看"))
        assertTrue("付费" in translateBiliError(-10403, "付费影片需购买单片"))
        assertTrue("失效" in translateBiliError(-404, "啥都木有"))
        assertTrue("失效" in translateBiliError(62002, "稿件不可见"))
        assertTrue("失效" in translateBiliError(62004, "稿件审核中"))
        assertTrue("充电" in translateBiliError(-403, "", isUpowerExclusive = true))
        assertTrue("登录已失效" in translateBiliError(-101, "账号未登录"))
        assertTrue("频率校验" in translateBiliError(-352, "风控校验失败"))
        assertTrue("频率校验" in translateBiliError(-412, "请求被拦截"))
        assertTrue("播放模式" in translateBiliError(87007, "unsupported"))
    }

    @Test
    fun biliVideoOptionPreservesSameQnFallbackVariantsAndDecodeFallbackStateMachine() {
        val dashJson =
            JSONObject(
                """{
                    "dash": {
                        "video": [
                            {"id": 120, "codecid": 13, "codecs": "av01.0.12M.10", "width": 3840, "height": 2160, "bandwidth": 9000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/4k_av1.m4s"},
                            {"id": 120, "codecid": 12, "codecs": "hev1.1.6.L150", "width": 3840, "height": 2160, "bandwidth": 8500000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/4k_hevc.m4s"},
                            {"id": 120, "codecid": 7,  "codecs": "avc1.640033",   "width": 3840, "height": 2160, "bandwidth": 8000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/4k_avc.m4s"},
                            {"id": 80,  "codecid": 7,  "codecs": "avc1.640028",   "width": 1920, "height": 1080, "bandwidth": 3000000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/1080_avc.m4s"}
                        ],
                        "audio": [
                            {"id": 30280, "codecs": "mp4a.40.2", "bandwidth": 192000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/aac.m4s"}
                        ],
                        "flac": {
                            "audio": {"id": 30251, "codecs": "fLaC", "bandwidth": 2500000, "baseUrl": "https://upos-sz-mirrorcos.bilivideo.com/flac.m4s"}
                        }
                    }
                }"""
            )

        val sel = selectBiliStreams(dashJson)
        val opt4k = sel.videoOptions.first { it.qn == 120 }
        // SDR tiers prioritize AVC > AV1 > HEVC to avoid Media3 HevcConfig.parseImpl:162 crash on Bilibili hev1
        assertEquals("AVC", opt4k.codecLabel)
        assertEquals(listOf("AV1", "HEVC"), opt4k.fallbackVariants.map { it.codecLabel })
        assertTrue(
            dev.njzy.purevideo.core.source.bili.isContainerOrDecodeFallbackError(
                2000,
                RuntimeException(IndexOutOfBoundsException("index (0) must be less than size (0)")),
            )
        )
        assertTrue(
            dev.njzy.purevideo.core.source.bili.biliCodecPriority("hev1.2.4.L153", 12, qn = 125) >
                dev.njzy.purevideo.core.source.bili.biliCodecPriority("avc1.640033", 7, qn = 125)
        )

        val src = SourceInstance(Kind.BILI, "B 站", id = "public")
        var target =
            PlaybackTarget(
                source = src,
                item = Entry("BV1test12345", "Test"),
                url = sel.videoUrl,
                audio = sel.audioUrl,
                videoOptions = sel.videoOptions,
                audioOptions = sel.audioOptions,
                selectedVideoQn = sel.selectedQn,
                selectedAudioId = sel.selectedAudioId,
                videoUrls = sel.videoUrls,
                audioUrls = sel.audioUrls,
                chunkedRange = true,
            )
        val triedVideos = mutableSetOf<String>()
        val triedAudios = mutableSetOf<Int>()

        // 1. Audio track init error on FLAC -> immediately downgrades audio to AAC 30280 without dropping 4K video
        val stepAudio = selectNextDecodeFallback(target, triedVideos, triedAudios, isAudioError = true)
        assertNotNull(stepAudio)
        assertEquals(30280, stepAudio!!.target.selectedAudioId)
        assertEquals(120, stepAudio.target.selectedVideoQn)
        stepAudio.triedAudioId?.let { triedAudios += it }
        target = stepAudio.target

        // 2. Video decode error on 4K AVC -> switches to same-qn 4K AV1
        val stepAv1 = selectNextDecodeFallback(target, triedVideos, triedAudios, isAudioError = false)
        assertNotNull(stepAv1)
        assertEquals(120, stepAv1!!.target.selectedVideoQn)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/4k_av1.m4s", stepAv1.target.url)
        stepAv1.triedVideoUrl?.let { triedVideos += it }
        target = stepAv1.target

        // 3. Video decode error on 4K AV1 -> tries same-qn 4K HEVC
        val stepHevc = selectNextDecodeFallback(target, triedVideos, triedAudios, isAudioError = false)
        assertNotNull(stepHevc)
        assertEquals(120, stepHevc!!.target.selectedVideoQn)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/4k_hevc.m4s", stepHevc.target.url)
        stepHevc.triedVideoUrl?.let { triedVideos += it }
        target = stepHevc.target

        // 4. All 4K variants exhausted -> steps down quality to 1080P (80)
        val step1080 = selectNextDecodeFallback(target, triedVideos, triedAudios, isAudioError = false)
        assertNotNull(step1080)
        assertEquals(80, step1080!!.target.selectedVideoQn)
        assertEquals("https://upos-sz-mirrorcos.bilivideo.com/1080_avc.m4s", step1080.target.url)
        step1080.triedVideoUrl?.let { triedVideos += it }
        target = step1080.target

        // 5. All options exhausted -> returns null
        assertNull(selectNextDecodeFallback(target, triedVideos, triedAudios, isAudioError = false))
    }

    @Test
    fun biliDanmakuProtobufParserToleratesEmptyJsonHtmlAndCorruptPayloads() {
        assertTrue(danmaku(ByteArray(0)).isEmpty())
        assertTrue(danmaku("""{"code":-352,"message":"风控"}""".toByteArray()).isEmpty())
        assertTrue(danmaku("<html><body>412 Precondition Failed</body></html>".toByteArray()).isEmpty())
        // Invalid protobuf wire type 7 & truncated length-delimited field
        assertTrue(danmaku(byteArrayOf(0x0F, 0x01, 0x02)).isEmpty())
        assertTrue(danmaku(byteArrayOf(0x0A, 0x7F, 0x01)).isEmpty())
        // Valid protobuf still parses cleanly
        val valid = danmaku(byteArrayOf(10, 9, 16, 123, 24, 1, 32, 25, 58, 1, 65))
        assertEquals(1, valid.size)
        assertEquals("A", valid[0].text)
    }

    @Test
    fun biliFeedsAdmitPgcEntriesAcrossRecommendDynamicHistoryAndFavorites() {
        // 1. Recommend card with goto="ogv"
        val recPgc =
            parseBiliFeedCard(
                JSONObject(
                    """{
                        "goto": "ogv",
                        "title": "葬送的芙莉莲",
                        "pic": "http://i0.hdslb.com/frieren.jpg",
                        "uri": "https://www.bilibili.com/bangumi/play/ep777888",
                        "ogv_info": {"season_id": 45678},
                        "rcmd_reason": {"content": "热播番剧"}
                    }"""
                )
            )
        assertNotNull(recPgc)
        assertEquals("ep:777888", recPgc?.id)
        assertEquals("45678", recPgc?.seriesId)
        assertEquals("bili_pgc_ep", recPgc?.itemType)

        // 2. Dynamic feed with major.pgc
        val (dynItems, _) =
            parseBiliDynamicFeed(
                JSONObject(
                    """{
                        "has_more": false,
                        "items": [{
                            "modules": {
                                "module_author": {"name": "哔哩哔哩番剧", "pub_time": "1小时前"},
                                "module_dynamic": {
                                    "major": {
                                        "pgc": {
                                            "epid": 555666,
                                            "season_id": 44455,
                                            "title": "第12话 最终章",
                                            "cover": "http://i0.hdslb.com/d_pgc.jpg",
                                            "badge": {"text": "番剧"},
                                            "stat": {"play": "120万"}
                                        }
                                    }
                                }
                            }
                        }]
                    }"""
                )
            )
        assertEquals(1, dynItems.size)
        assertEquals("ep:555666", dynItems[0].id)
        assertEquals("bili_pgc_ep", dynItems[0].itemType)

        // 3. History feed with business="pgc"
        val (histItems, _) =
            parseBiliHistoryFeed(
                JSONObject(
                    """{
                        "cursor": {"max": 100, "view_at": 1790000000, "business": "pgc"},
                        "list": [{
                            "title": "沙丘2",
                            "show_title": "正片",
                            "cover": "http://i0.hdslb.com/dune.jpg",
                            "badge": "电影",
                            "progress": 612,
                            "duration": 9960,
                            "history": {"business": "pgc", "oid": 88899, "epid": 999111, "cid": 777666}
                        }]
                    }"""
                )
            )
        assertEquals(1, histItems.size)
        assertEquals("ep:999111", histItems[0].id)
        assertEquals("88899", histItems[0].seriesId)
        assertEquals("777666", histItems[0].version)
        assertEquals(612_000L, histItems[0].progress)
        assertEquals("bili_pgc_ep", histItems[0].itemType)

        // 4. Favorites with OGV entry (type=24)
        val (favItems, _) =
            parseBiliFavResources(
                JSONObject(
                    """{
                        "has_more": false,
                        "medias": [{
                            "id": 123456,
                            "type": 24,
                            "attr": 0,
                            "bvid": "",
                            "title": "流浪地球2",
                            "cover": "http://i0.hdslb.com/wandering.jpg",
                            "duration": 10380,
                            "link": "https://www.bilibili.com/bangumi/play/ss44123",
                            "ogv": {"season_id": 44123, "type_name": "电影"}
                        }]
                    }"""
                )
            )
        assertEquals(1, favItems.size)
        assertEquals("ss:44123", favItems[0].id)
        assertEquals("bili_pgc_season", favItems[0].itemType)
    }

    @Test
    fun httpGetJsonDoesNotAttachContentTypeApplicationJsonHeader() {
        val capturedHeaders = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()
        val server = ServerSocket(0, 4, java.net.InetAddress.getByName("127.0.0.1"))
        kotlin.concurrent.thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { sock ->
                    val reader = sock.getInputStream().bufferedReader()
                    reader.readLine() // request line
                    val hdrs = mutableMapOf<String, String>()
                    var contentLen = 0
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val k = line.substring(0, colon).trim().lowercase()
                            val v = line.substring(colon + 1).trim()
                            hdrs[k] = v
                            if (k == "content-length") contentLen = v.toIntOrNull() ?: 0
                        }
                    }
                    if (contentLen > 0) {
                        val bodyBuf = CharArray(contentLen)
                        reader.read(bodyBuf, 0, contentLen)
                    }
                    capturedHeaders += hdrs
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 10\r\nConnection: close\r\n\r\n{\"ok\":123}"
                    sock.getOutputStream().write(resp.toByteArray())
                }
            }
        }
        try {
            val baseUrl = "http://127.0.0.1:${server.localPort}/test"
            val getRes = json(baseUrl, mapOf("User-Agent" to "PureVideoTest"))
            assertEquals(123, getRes.getInt("ok"))
            val postRes = json(baseUrl, mapOf("User-Agent" to "PureVideoTest"), JSONObject().put("a", 1))
            assertEquals(123, postRes.getInt("ok"))

            assertEquals(2, capturedHeaders.size)
            assertFalse(
                "GET request MUST NOT carry Content-Type: application/json",
                capturedHeaders[0].containsKey("content-type"),
            )
            assertTrue(
                "POST JSON request MUST carry Content-Type: application/json",
                capturedHeaders[1]["content-type"].orEmpty().startsWith("application/json"),
            )
        } finally {
            server.close()
        }
    }

    @Test
    fun chunkFailoverEligibilityClassifiesTransientCdnErrorsVsNonRetriable() {
        assertTrue(isChunkFailoverEligible(ChunkHttpStatusException(403)))
        assertTrue(isChunkFailoverEligible(ChunkHttpStatusException(410)))
        assertTrue(isChunkFailoverEligible(ChunkHttpStatusException(503)))
        assertTrue(isChunkFailoverEligible(ChunkHttpStatusException(567)))
        assertTrue(isChunkFailoverEligible(java.net.SocketTimeoutException("timeout")))
        assertTrue(isChunkFailoverEligible(java.io.EOFException("early eof")))
        assertTrue(isChunkFailoverEligible(java.io.IOException("wrapped", java.net.ConnectException("refused"))))
        assertFalse(isChunkFailoverEligible(ChunkHttpStatusException(400)))
        assertFalse(isChunkFailoverEligible(IllegalArgumentException("bad arg")))
    }

    // -----------------------------------------------------------------------
    // Bilibili Phase 2 Unit Tests (Live HLS, Live WS Danmaku, Personal, Feed, Search, Detail)
    // -----------------------------------------------------------------------

    @Test
    fun biliLivePlayInfoSelectsHlsFmp4MultiNodeAndExposesQualityOptions() {
        val data =
            JSONObject(
                """{
                    "room_id": 22637261,
                    "live_status": 1,
                    "playurl_info": {
                        "playurl": {
                            "g_qn_desc": [
                                {"qn": 10000, "desc": "原画"},
                                {"qn": 400, "desc": "蓝光"},
                                {"qn": 250, "desc": "超清"},
                                {"qn": 150, "desc": "高清"}
                            ],
                            "stream": [
                                {
                                    "protocol_name": "http_stream",
                                    "format": [{
                                        "format_name": "flv",
                                        "codec": [{
                                            "codec_name": "avc",
                                            "current_qn": 10000,
                                            "accept_qn": [10000, 400],
                                            "base_url": "/live-bvc/flv/live_1.flv",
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
                                                "accept_qn": [10000, 400],
                                                "base_url": "/live-bvc/ts/index.m3u8",
                                                "url_info": [{"host": "https://d1--cn-gotcha04.bilivideo.com", "extra": "?k=ts"}]
                                            }]
                                        },
                                        {
                                            "format_name": "fmp4",
                                            "codec": [{
                                                "codec_name": "avc",
                                                "current_qn": 10000,
                                                "accept_qn": [10000, 400, 250, 150],
                                                "base_url": "/live-bvc/fmp4/index.m3u8",
                                                "url_info": [
                                                    {"host": "https://114.114.114.114:443", "extra": "?k=pcdn"},
                                                    {"host": "https://upos-sz-mirrorcos.bilivideo.com", "extra": "?k=upos"},
                                                    {"host": "https://d1--cn-gotcha04.bilivideo.com", "extra": "?k=gotcha"}
                                                ]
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
        assertEquals(22637261L, sel.roomId)
        assertEquals("http_hls", sel.protocolName)
        assertEquals("fmp4", sel.formatName)
        assertEquals(10000, sel.currentQn)
        assertEquals(3, sel.urls.size)
        assertTrue(sel.urls[0].startsWith("https://upos-sz-mirrorcos.bilivideo.com/live-bvc/fmp4/index.m3u8?k=upos"))
        assertTrue(sel.urls[1].startsWith("https://d1--cn-gotcha04.bilivideo.com"))
        assertTrue(sel.urls[2].startsWith("https://114.114.114.114"))
        assertEquals(listOf(10000, 400, 250, 150), sel.qualityOptions.map { it.qn })
        assertEquals("原画", sel.qualityOptions[0].label)
        assertEquals("蓝光", sel.qualityOptions[1].label)
    }

    @Test
    fun biliLivePlayInfoFallsBackToTsAndRejectsOfflineRoom() {
        val tsData =
            JSONObject(
                """{
                    "room_id": 6,
                    "live_status": 1,
                    "playurl_info": {
                        "playurl": {
                            "stream": [{
                                "protocol_name": "http_hls",
                                "format": [{
                                    "format_name": "ts",
                                    "codec": [{
                                        "codec_name": "hevc",
                                        "current_qn": 400,
                                        "accept_qn": [400, 250],
                                        "base_url": "/live/room6.m3u8",
                                        "url_info": [{"host": "https://d1--cn-gotcha01.bilivideo.com", "extra": "?e=1"}]
                                    }]
                                }]
                            }]
                        }
                    }
                }"""
            )
        val tsSel = parseBiliLivePlayInfo(tsData, preferredQn = 400)
        assertEquals("http_hls", tsSel.protocolName)
        assertEquals("ts", tsSel.formatName)
        assertEquals(1, tsSel.urls.size)

        val offlineData = JSONObject("""{"room_id": 6, "live_status": 0}""")
        val ex = runCatching { parseBiliLivePlayInfo(offlineData) }.exceptionOrNull()
        assertTrue(ex is Failure)
        assertTrue((ex as Failure).label.contains("暂未开播"))
    }

    @Test
    fun biliLiveFollowedAndAreaAndRoomParsersWork() {
        val followed =
            parseBiliFollowedLiveList(
                JSONObject(
                    """{
                        "list": [
                            {"roomid": 1001, "uid": 5001, "uname": "测试主播A", "face": "http://i0.hdslb.com/a.jpg", "title": "4K 空间测试", "area_name_v2": "单机游戏", "online": 32500, "live_status": 1},
                            {"roomid": 1002, "uid": 5002, "uname": "离线主播B", "face": "", "title": "关播了", "live_status": 0}
                        ]
                    }"""
                )
            )
        assertEquals(1, followed.size)
        assertEquals(1001L, followed[0].liveRoomId)
        assertEquals("测试主播A", followed[0].name)
        assertTrue(followed[0].avatar.startsWith("https://"))

        val areas =
            parseBiliLiveAreaList(
                JSONObject(
                    """{
                        "data": [
                            {"id": 2, "name": "网游", "list": [{"id": "86", "name": "英雄联盟"}, {"id": "89", "name": "DOTA2"}]},
                            {"id": 9, "name": "虚拟主播", "list": [{"id": "371", "name": "虚拟日常"}]}
                        ]
                    }"""
                )
            )
        assertEquals(3, areas.size)
        assertEquals(0, areas[0].id)
        assertEquals("推荐", areas[0].name)
        assertEquals("网游", areas[1].name)
        assertEquals(2, areas[1].subAreas.size)

        val (rooms, hasMore) =
            parseBiliLiveRoomList(
                JSONObject(
                    """{
                        "has_more": 1,
                        "list": [{
                            "roomid": 778899,
                            "uid": 9900,
                            "title": "晚间电台",
                            "uname": "夜听",
                            "cover": "http://i0.hdslb.com/live.jpg",
                            "face": "http://i0.hdslb.com/face.jpg",
                            "area_name": "电台",
                            "online": 15200,
                            "watched_show": {"num": 15200, "text_small": "1.5万"}
                        }]
                    }"""
                )
            )
        assertTrue(hasMore)
        assertEquals(1, rooms.size)
        assertEquals("live:778899", rooms[0].id)
        assertEquals(778899L, rooms[0].liveRoomId)
        assertEquals("LIVE", rooms[0].badge)
        assertEquals("1.5万", rooms[0].subtitle)
        assertEquals("bili_live", rooms[0].itemType)
    }

    @Test
    fun biliLiveDanmakuAuthAndHeartbeatPacketEncoding() {
        val authBytes = encodeLiveAuthPacket(roomId = 22637261L, uid = 123456L, token = "tok_abc", buvid = "BUV123")
        val decodedAuth = decodeLiveWsPackets(authBytes)
        assertEquals(1, decodedAuth.size)
        assertEquals(LIVE_PROTO_INT, decodedAuth[0].protoVer)
        assertEquals(LIVE_OP_AUTH, decodedAuth[0].operation)
        val authJson = JSONObject(String(decodedAuth[0].body, Charsets.UTF_8))
        assertEquals(22637261L, authJson.getLong("roomid"))
        assertEquals(123456L, authJson.getLong("uid"))
        assertEquals(LIVE_PROTO_ZLIB, authJson.getInt("protover"))
        assertEquals("tok_abc", authJson.getString("key"))
        assertEquals("BUV123", authJson.getString("buvid"))

        val hbBytes = encodeLiveHeartbeatPacket()
        val decodedHb = decodeLiveWsPackets(hbBytes)
        assertEquals(1, decodedHb.size)
        assertEquals(LIVE_OP_HEARTBEAT, decodedHb[0].operation)
        assertTrue(hbBytes.size > LIVE_WS_HEADER_LEN)
    }

    @Test
    fun biliLiveDanmakuZlibVer2DecompressionAndDanmuMsgExtraction() {
        val dm1Json = """{"cmd":"DANMU_MSG","info":[[0,1,25,16777215,1700000000],"前方高能！！"]}"""
        val dm2Json = """{"cmd":"DANMU_MSG:4:0:2:2:2:0","info":[[0,5,28,16711680,1700000001],"主播666"]}"""
        val interactJson = """{"cmd":"INTERACT_WORD","data":{"uname":"路人"}}"""

        val pkt1 = encodeLiveWsPacket(LIVE_PROTO_JSON, LIVE_OP_MESSAGE, dm1Json.toByteArray(Charsets.UTF_8))
        val pkt2 = encodeLiveWsPacket(LIVE_PROTO_JSON, LIVE_OP_MESSAGE, interactJson.toByteArray(Charsets.UTF_8))
        val pkt3 = encodeLiveWsPacket(LIVE_PROTO_JSON, LIVE_OP_MESSAGE, dm2Json.toByteArray(Charsets.UTF_8))
        val concatenated = pkt1 + pkt2 + pkt3

        // Compress with zlib to construct a real Bilibili protoVer=2 frame
        val deflater = java.util.zip.Deflater()
        deflater.setInput(concatenated)
        deflater.finish()
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            if (n > 0) out.write(buf, 0, n)
        }
        deflater.end()
        val zlibFrame = encodeLiveWsPacket(LIVE_PROTO_ZLIB, LIVE_OP_MESSAGE, out.toByteArray())

        val extracted = extractLiveDanmakuFromFrame(zlibFrame, timestampMs = 42_000L)
        assertEquals(2, extracted.size)
        assertEquals("前方高能！！", extracted[0].text)
        assertEquals(1, extracted[0].mode)
        assertEquals(0xFFFFFF, extracted[0].color)
        assertEquals(42_000L, extracted[0].at)
        assertEquals("主播666", extracted[1].text)
        assertEquals(5, extracted[1].mode)
        assertEquals(28, extracted[1].size)
        assertEquals(0xFF0000, extracted[1].color)

        // Malformed / truncated bytes never throw
        assertTrue(extractLiveDanmakuFromFrame(byteArrayOf(0, 1, 2), 0L).isEmpty())
        assertNull(parseLiveDanmuMessage("not-json", 0L))
    }

    @Test
    fun biliLiveDanmuInfoParserHandlesHostsAndFallback() {
        val info =
            parseBiliLiveDanmuInfo(
                JSONObject(
                    """{
                        "token": "live_tok_999",
                        "host_list": [
                            {"host": "tx-gz-live-comet-01.chat.bilibili.com", "wss_port": 2245},
                            {"host": "broadcastlv.chat.bilibili.com", "wss_port": 443}
                        ]
                    }"""
                )
            )
        assertEquals("live_tok_999", info.token)
        assertEquals(2, info.hosts.size)
        assertEquals("tx-gz-live-comet-01.chat.bilibili.com", info.hosts[0].host)
        assertEquals(2245, info.hosts[0].wssPort)

        val fallback = parseBiliLiveDanmuInfo(JSONObject())
        assertEquals(1, fallback.hosts.size)
        assertEquals("broadcastlv.chat.bilibili.com", fallback.hosts[0].host)
    }

    @Test
    fun biliPersonalProfileHeaderParsesNavAndStat() {
        val nav =
            JSONObject(
                """{
                    "isLogin": true,
                    "mid": 88881234,
                    "uname": "空间影迷",
                    "face": "http://i0.hdslb.com/avatar.jpg",
                    "money": 256.5,
                    "vipStatus": 1,
                    "vipType": 2,
                    "vip_label": {"text": "年度大会员"},
                    "level_info": {"current_level": 6}
                }"""
            )
        val stat = JSONObject("""{"following": 128, "follower": 4500}""")
        val header = parseBiliProfileHeader(nav, stat)
        assertTrue(header.isLoggedIn)
        assertEquals("88881234", header.mid)
        assertEquals("空间影迷", header.name)
        assertEquals(6, header.level)
        assertEquals("年度大会员", header.vipLabel)
        assertEquals("256.5", header.coins)
        assertEquals(128L, header.followingCount)
        assertEquals(4500L, header.followerCount)
        assertTrue(header.avatar.startsWith("https://"))

        val guest = parseBiliProfileHeader(JSONObject("""{"isLogin": false}"""))
        assertFalse(guest.isLoggedIn)
        assertFalse(guest.loginExpired)
    }

    @Test
    fun biliPersonalBangumiAndCinemaFollowListParser() {
        val (items, hasMore) =
            parseBiliBangumiFollowList(
                JSONObject(
                    """{
                        "pn": 1,
                        "ps": 18,
                        "total": 25,
                        "list": [{
                            "season_id": 45678,
                            "title": "葬送的芙莉莲",
                            "cover": "http://i0.hdslb.com/frieren.jpg",
                            "progress": "看到第14话 08:20",
                            "badge": "会员专享",
                            "new_ep": {"index_show": "全28话"}
                        }]
                    }"""
                )
            )
        assertTrue(hasMore)
        assertEquals(1, items.size)
        assertEquals("ss:45678", items[0].id)
        assertEquals("bili_pgc_season", items[0].itemType)
        assertEquals("看到第14话 08:20", items[0].subtitle)
        assertEquals("会员专享", items[0].badge)
    }

    @Test
    fun biliPersonalCollectedFoldersAndSubSeasonParser() {
        val folders =
            parseBiliCollectedFolders(
                JSONObject(
                    """{
                        "list": [
                            {"id": 3001, "title": "4K 演示合集", "media_count": 12, "type": 21},
                            {"id": 4002, "title": "订阅收藏夹", "media_count": 30, "type": 11}
                        ]
                    }"""
                )
            )
        assertEquals(2, folders.size)
        assertEquals("sub_season:3001", folders[0].id)
        assertEquals("sub_season", folders[0].type)
        assertEquals("sub_fav:4002", folders[1].id)
        assertEquals("sub_fav", folders[1].type)

        val (seasonItems, hasMore) =
            parseBiliSubSeasonResources(
                JSONObject(
                    """{
                        "has_more": true,
                        "medias": [{
                            "id": 9988,
                            "bvid": "BV1xx411c7mD",
                            "title": "杜比视界测试片",
                            "cover": "http://i0.hdslb.com/dv.jpg",
                            "duration": 254,
                            "upper": {"mid": 77, "name": "影视飓风", "face": "http://i0.hdslb.com/up.jpg"},
                            "cnt_info": {"play": 125000, "danmaku": 3200}
                        }]
                    }"""
                )
            )
        assertTrue(hasMore)
        assertEquals(1, seasonItems.size)
        assertEquals("BV1xx411c7mD", seasonItems[0].id)
        assertEquals("影视飓风", seasonItems[0].authorName)
        assertTrue(seasonItems[0].authorAvatar.startsWith("https://"))
        assertEquals("12.5万观看", seasonItems[0].viewText)
        assertEquals("3200弹幕", seasonItems[0].danmakuText)
    }

    @Test
    fun biliPersonalFollowingsAndUpSpaceHeaderParser() {
        val (followings, _) =
            parseBiliFollowings(
                JSONObject(
                    """{
                        "total": 2,
                        "list": [{
                            "mid": 946974,
                            "uname": "影视飓风",
                            "face": "http://i0.hdslb.com/storm.jpg",
                            "sign": "无限进步",
                            "official_verify": {"desc": "知名科技UP主"}
                        }]
                    }"""
                )
            )
        assertEquals(1, followings.size)
        assertEquals("up:946974", followings[0].id)
        assertTrue(followings[0].folder)
        assertEquals("bili_up", followings[0].itemType)

        val upHeader =
            parseBiliUpSpaceHeader(
                JSONObject("""{"mid": 946974, "name": "影视飓风", "face": "http://i0.hdslb.com/storm.jpg", "sign": "无限进步", "level": 6}"""),
                JSONObject("""{"following": 20, "follower": 9800000}"""),
            )
        assertTrue(upHeader.isUpSpace)
        assertEquals("946974", upHeader.mid)
        assertEquals(9800000L, upHeader.followerCount)

        val (videos, hasMore) =
            parseBiliUpSpaceVideos(
                JSONObject(
                    """{
                        "list": {"vlist": [{"bvid": "BV1aa411c7mD", "title": "8K 航拍", "pic": "http://i0.hdslb.com/v.jpg", "author": "影视飓风", "play": 50000, "video_review": 800, "length": "10:00", "duration": "10:00"}]},
                        "page": {"pn": 1, "ps": 18, "count": 40}
                    }"""
                )
            )
        assertTrue(hasMore)
        assertEquals(1, videos.size)
        assertEquals("BV1aa411c7mD", videos[0].id)
    }

    @Test
    fun biliFeedDiscoverIndexPopularWeeklyAndRankingParsers() {
        assertEquals(4, BILI_DISCOVER_COMMON_ITEMS.size)
        assertEquals(5, BILI_DISCOVER_INDEX_ITEMS.size)
        assertEquals(20, BILI_DISCOVER_ZONE_ITEMS.size)
        assertTrue(BILI_POPULAR_NAV_ITEMS.size >= 13)
        assertEquals(listOf("all", "video", "media_bangumi", "media_ft", "bili_user"), BILI_SEARCH_FILTERS.map { it.id })

        val (indexItems, hasNext) =
            parseBiliPgcIndexResult(
                JSONObject(
                    """{
                        "has_next": 1,
                        "list": [{
                            "season_id": 28615,
                            "title": "星际穿越",
                            "cover": "http://i0.hdslb.com/interstellar.jpg",
                            "index_show": "全1集",
                            "score": "9.9",
                            "badge": "会员"
                        }]
                    }"""
                )
            )
        assertTrue(hasNext)
        assertEquals(1, indexItems.size)
        assertEquals("ss:28615", indexItems[0].id)
        assertEquals("bili_pgc_season", indexItems[0].itemType)
        assertTrue(indexItems[0].subtitle.contains("9.9分"))

        val latestWeek =
            parseBiliWeeklyLatestNumber(
                JSONObject("""{"list": [{"number": 280}, {"number": 282}, {"number": 281}]}""")
            )
        assertEquals(282, latestWeek)

        val (popList, popMore) =
            parseBiliPopularList(
                JSONObject(
                    """{
                        "no_more": false,
                        "list": [{"bvid": "BV1pp411c7mD", "title": "热门榜首", "pic": "http://i0.hdslb.com/p.jpg", "duration": 180, "owner": {"mid": 1, "name": "UP1", "face": "http://i0.hdslb.com/f1.jpg"}, "stat": {"view": 2291, "danmaku": 2}}]
                    }"""
                )
            )
        assertTrue(popMore)
        assertEquals(1, popList.size)
        assertEquals("2291观看", popList[0].viewText)
        assertEquals("2弹幕", popList[0].danmakuText)
        assertTrue(popList[0].authorAvatar.startsWith("https://"))
    }

    @Test
    fun biliDynamicPortalAndFeedCardAvatarMetadataParser() {
        val ups =
            parseBiliDynamicPortal(
                JSONObject(
                    """{
                        "up_list": [
                            {"mid": 1001, "uname": "何同学", "face": "http://i0.hdslb.com/he.jpg", "has_update": true},
                            {"mid": 1002, "uname": "极客湾", "face": "http://i0.hdslb.com/gw.jpg", "has_update": false}
                        ]
                    }"""
                )
            )
        assertEquals(2, ups.size)
        assertEquals("1001", ups[0].mid)
        assertTrue(ups[0].hasUpdate)
        assertFalse(ups[1].hasUpdate)
        assertTrue(ups[0].avatar.startsWith("https://"))

        val card =
            parseBiliFeedCard(
                JSONObject(
                    """{
                        "bvid": "BV1ab411c7mD",
                        "title": "评测视频",
                        "pic": "http://i0.hdslb.com/c.jpg",
                        "duration": 254,
                        "owner": {"mid": 2001, "name": "科技美学", "face": "http://i0.hdslb.com/u.jpg"},
                        "stat": {"view": 45600, "danmaku": 312}
                    }"""
                )
            )!!
        assertEquals("科技美学", card.authorName)
        assertEquals("2001", card.authorMid)
        assertEquals("https://i0.hdslb.com/u.jpg", card.authorAvatar)
        assertEquals("4.6万观看", card.viewText)
        assertEquals("312弹幕", card.danmakuText)
    }

    @Test
    fun biliSearchMultiTabAllV2BangumiFtAndUserParsers() {
        val allSections =
            parseBiliSearchAllV2(
                JSONObject(
                    """{
                        "result": [
                            {
                                "result_type": "media_bangumi",
                                "data": [{"season_id": 1111, "title": "<em>进击</em>的巨人", "cover": "http://i0.hdslb.com/aot.jpg", "media_score": {"score": 9.8}, "season_type_name": "番剧"}]
                            },
                            {
                                "result_type": "bili_user",
                                "data": [{"mid": 2222, "uname": "测试UP", "upic": "//i0.hdslb.com/u2.jpg", "fans": 56000, "videos": 88, "usign": "简介"}]
                            },
                            {
                                "result_type": "video",
                                "data": [{"bvid": "BV1vv411c7mD", "title": "<em>进击</em>解说", "pic": "//i0.hdslb.com/v2.jpg", "author": "解说君", "play": 9900, "video_review": 45, "duration": "08:15"}]
                            }
                        ]
                    }"""
                )
            )
        assertEquals(3, allSections.size)
        assertEquals("番剧与影视", allSections[0].name)
        assertFalse(allSections[0].wide)
        assertEquals("ss:1111", allSections[0].entries[0].id)
        assertEquals("进击的巨人", allSections[0].entries[0].name)

        assertEquals("相关 UP 主", allSections[1].name)
        assertEquals("up:2222", allSections[1].entries[0].id)
        assertEquals("bili_up", allSections[1].entries[0].itemType)
        assertTrue(allSections[1].entries[0].subtitle.contains("5.6万粉丝"))

        assertEquals("相关视频", allSections[2].name)
        assertEquals("BV1vv411c7mD", allSections[2].entries[0].id)
        assertEquals("进击解说", allSections[2].entries[0].name)

        val (ftList, ftMore) =
            parseBiliSearchMediaResults(
                JSONObject(
                    """{
                        "page": 1, "numPages": 3,
                        "result": [{"season_id": 3333, "title": "流浪地球", "cover": "http://i0.hdslb.com/earth.jpg", "areas": "中国大陆", "season_type_name": "电影"}]
                    }"""
                )
            )
        assertTrue(ftMore)
        assertEquals("ss:3333", ftList[0].id)

        val (users, userMore) =
            parseBiliSearchUserResults(
                JSONObject(
                    """{
                        "page": 1, "numPages": 2,
                        "result": [{"mid": 4444, "uname": "剪辑师", "upic": "http://i0.hdslb.com/u4.jpg", "fans": 12000, "videos": 15, "usign": "剪辑"}]
                    }"""
                )
            )
        assertTrue(userMore)
        assertEquals("up:4444", users[0].id)
    }

    @Test
    fun biliDetailArchiveTagsAndRelatedEnrichedMetadataParser() {
        val tags =
            parseBiliArchiveTags(
                JSONArray(
                    """[
                        {"tag_id": 101, "tag_name": "4K"},
                        {"tag_id": 102, "tag_name": "空间视频"},
                        {"tag_id": 103, "tag_name": ""}
                    ]"""
                )
            )
        assertEquals(2, tags.size)
        assertEquals("4K", tags[0].name)
        assertEquals("空间视频", tags[1].name)

        val related =
            parseBiliRelated(
                JSONArray(
                    """[{
                        "bvid": "BV1rr411c7mD",
                        "title": "相关推荐片",
                        "pic": "http://i0.hdslb.com/r.jpg",
                        "cid": 5566,
                        "aid": 7788,
                        "duration": 310,
                        "owner": {"mid": 900, "name": "相关UP", "face": "http://i0.hdslb.com/rf.jpg"},
                        "stat": {"view": 8800, "danmaku": 64}
                    }]"""
                )
            )
        assertEquals(1, related.size)
        assertEquals("相关UP", related[0].authorName)
        assertEquals("https://i0.hdslb.com/rf.jpg", related[0].authorAvatar)
        assertEquals("8800观看", related[0].viewText)
        assertEquals("64弹幕", related[0].danmakuText)
    }

    @Test
    fun playbackTargetWithBiliStreamsPreservesLiveFlags() {
        val src = SourceInstance(Kind.BILI, "B 站", id = "public")
        val target =
            PlaybackTarget(
                source = src,
                item = Entry("live:12345", "测试直播间", liveRoomId = 12345L, itemType = "bili_live"),
                url = "https://upos-sz-mirrorcos.bilivideo.com/live/12345.m3u8",
                isLive = true,
                liveRoomId = 12345L,
            )
        val swapped = target.withBiliStreams(video = null, audioOpt = null)
        assertTrue(swapped.isLive)
        assertEquals(12345L, swapped.liveRoomId)
    }

    // =========================================================================
    // Phase 3: Bilibili Interactions (BiliActions) Unit Tests
    // =========================================================================

    @Test
    fun biliArchiveRelationParserHandlesIntAndBooleanPayloads() {
        val full =
            parseBiliArchiveRelation(
                JSONObject(
                    """{"attention": true, "favorite": true, "like": true, "coin": 2}"""
                )
            )
        assertTrue(full.liked)
        assertEquals(2, full.coins)
        assertTrue(full.coined)
        assertTrue(full.favorited)
        assertTrue(full.following)

        val numeric =
            parseBiliArchiveRelation(
                JSONObject(
                    """{"attention": 1, "favorite": 0, "like": 1, "coin": 1}"""
                )
            )
        assertTrue(numeric.liked)
        assertEquals(1, numeric.coins)
        assertFalse(numeric.favorited)
        assertTrue(numeric.following)

        val clamped =
            parseBiliArchiveRelation(
                JSONObject("""{"like": false, "coin": 9, "favorite": false, "attention": false}""")
            )
        assertEquals(2, clamped.coins)
        assertEquals(EntryInteractionState(), parseBiliArchiveRelation(null))
    }

    @Test
    fun biliActionCsrfGuardBlocksGuestAndMissingBiliJct() {
        val guestBlocked = validateBiliActionCsrf(isLoggedIn = false, csrf = "")
        assertNotNull(guestBlocked)
        assertFalse(guestBlocked!!.ok)
        assertTrue(guestBlocked.requiresLogin)
        assertEquals(-101, guestBlocked.code)

        val missingCsrf = validateBiliActionCsrf(isLoggedIn = true, csrf = "   ")
        assertNotNull(missingCsrf)
        assertFalse(missingCsrf!!.ok)
        assertTrue(missingCsrf.requiresLogin)
        assertEquals(-111, missingCsrf.code)

        val ok = validateBiliActionCsrf(isLoggedIn = true, csrf = "deadbeef123456")
        assertNull(ok)
    }

    @Test
    fun biliLikeAndCoinFormBuildersEncodeExpectedParameters() {
        val likeForm = buildBiliLikeForm("BV1xx411c7mD", like = true, csrf = "jct_tok")
        assertEquals("BV1xx411c7mD", likeForm["bvid"])
        assertEquals("1", likeForm["like"])
        assertEquals("jct_tok", likeForm["csrf"])

        val unlikeForm = buildBiliLikeForm("BV1xx411c7mD", like = false, csrf = "jct_tok")
        assertEquals("2", unlikeForm["like"])

        val coinForm = buildBiliCoinForm("BV1xx411c7mD", multiply = 5, selectLike = true, csrf = "jct_tok")
        assertEquals("BV1xx411c7mD", coinForm["bvid"])
        assertEquals("2", coinForm["multiply"])
        assertEquals("1", coinForm["select_like"])
        assertEquals("jct_tok", coinForm["csrf"])

        val coinNoLike = buildBiliCoinForm("BV1xx411c7mD", multiply = 0, selectLike = false, csrf = "jct_tok")
        assertEquals("1", coinNoLike["multiply"])
        assertEquals("0", coinNoLike["select_like"])
    }

    @Test
    fun biliFavoriteFolderParserAndDiffComputationBuildExactDealForm() {
        val folders =
            parseBiliFavFoldersForEntry(
                JSONObject(
                    """{
                        "list": [
                            {"id": 1001, "title": "默认收藏夹", "media_count": 42, "fav_state": 1},
                            {"id": 1002, "title": "4K 演示片", "media_count": 8, "fav_state": 0},
                            {"id": 1003, "title": "稍后精看", "media_count": 5, "fav_state": 1},
                            {"id": 0, "title": "无效", "media_count": 0, "fav_state": 0}
                        ]
                    }"""
                )
            )
        assertEquals(3, folders.size)
        assertTrue(folders[0].selected)
        assertFalse(folders[1].selected)
        assertTrue(folders[2].selected)

        // Keep 1001, add 1002, remove 1003
        val (addIds, delIds) = computeFavoriteFolderDiff(folders, setOf("1001", "1002"))
        assertEquals(listOf("1002"), addIds)
        assertEquals(listOf("1003"), delIds)

        val form = buildBiliFavoriteDealForm("987654", addIds, delIds, "jct_fav")
        assertEquals("987654", form["rid"])
        assertEquals("2", form["type"])
        assertEquals("1002", form["add_media_ids"])
        assertEquals("1003", form["del_media_ids"])
        assertEquals("jct_fav", form["csrf"])
    }

    @Test
    fun biliTripleRelationPgcAndReplyLikeFormBuilders() {
        val tripleForm = buildBiliTripleForm("BV1ab411c7mD", "jct1", aid = "998877")
        assertEquals("BV1ab411c7mD", tripleForm["bvid"])
        assertEquals("998877", tripleForm["aid"])
        assertEquals("jct1", tripleForm["csrf"])
        assertEquals("web_normal", tripleForm["source"])
        assertEquals("333.788.0.0", tripleForm["spmid"])

        val followForm = buildBiliRelationForm("up:23333", follow = true, csrf = "jct2")
        assertEquals("23333", followForm["fid"])
        assertEquals("1", followForm["act"])
        assertEquals("11", followForm["re_src"])
        assertEquals("jct2", followForm["csrf"])

        val unfollowForm = buildBiliRelationForm("23333", follow = false, csrf = "jct2")
        assertEquals("2", unfollowForm["act"])

        val pgcForm = buildBiliPgcFollowForm("ss:48001", "jct3")
        assertEquals("48001", pgcForm["season_id"])
        assertEquals("jct3", pgcForm["csrf"])

        val replyLike = buildBiliReplyLikeForm("778899", 11223344L, like = true, csrf = "jct4")
        assertEquals("1", replyLike["type"])
        assertEquals("778899", replyLike["oid"])
        assertEquals("11223344", replyLike["rpid"])
        assertEquals("1", replyLike["action"])
        assertEquals("jct4", replyLike["csrf"])

        val replyUnlike = buildBiliReplyLikeForm("778899", 11223344L, like = false, csrf = "jct4")
        assertEquals("0", replyUnlike["action"])
    }

    @Test
    fun biliOptimisticInteractionUpdatesAndRollsBackOnFailure() {
        val base =
            EntryInteractionState(
                liked = false,
                coins = 0,
                favorited = false,
                following = false,
                likeCount = 100L,
                coinCount = 20L,
                favCount = 50L,
            )

        // Like optimistic + commit
        val likedOpt = applyOptimisticInteraction(base, InteractionAction.LIKE)
        assertTrue(likedOpt.liked)
        assertEquals(101L, likedOpt.likeCount)
        assertEquals(
            likedOpt,
            resolveInteractionOutcome(base, likedOpt, BiliActionResult(ok = true), InteractionAction.LIKE),
        )

        // Like failure rollback restores exact previous snapshot
        assertEquals(
            base,
            resolveInteractionOutcome(base, likedOpt, BiliActionResult(ok = false, code = -101), InteractionAction.LIKE),
        )

        // Coin 2 with selectLike = true lights up both coins and like
        val coinOpt =
            applyOptimisticInteraction(
                current = base,
                action = InteractionAction.COIN,
                coinMultiply = 2,
                coinSelectLike = true,
            )
        assertEquals(2, coinOpt.coins)
        assertEquals(22L, coinOpt.coinCount)
        assertTrue(coinOpt.liked)
        assertEquals(101L, coinOpt.likeCount)

        // Favorite toggle off never drops below 0
        val emptyFav = EntryInteractionState(favorited = true, favCount = 0L)
        val unfavOpt = applyOptimisticInteraction(emptyFav, InteractionAction.FAVORITE, favoriteTarget = false)
        assertFalse(unfavOpt.favorited)
        assertEquals(0L, unfavOpt.favCount)
    }

    @Test
    fun biliTripleInteractionReconcilesPartialServerResultAndRollback() {
        val base =
            EntryInteractionState(
                liked = false,
                coins = 0,
                favorited = false,
                likeCount = 10L,
                coinCount = 5L,
                favCount = 8L,
            )
        val opt = applyOptimisticInteraction(base, InteractionAction.TRIPLE)
        assertTrue(opt.liked && opt.coined && opt.favorited)
        assertEquals(2, opt.coins)
        assertEquals(11L, opt.likeCount)
        assertEquals(7L, opt.coinCount)
        assertEquals(9L, opt.favCount)

        // Server succeeded for like + fav, but coin = false (e.g. insufficient balance)
        val partialRes =
            BiliActionResult(
                ok = true,
                tripleLike = true,
                tripleCoin = false,
                tripleFav = true,
                tripleMultiply = 0,
            )
        val reconciled = resolveInteractionOutcome(base, opt, partialRes, InteractionAction.TRIPLE)
        assertTrue(reconciled.liked)
        assertFalse(reconciled.coined)
        assertEquals(0, reconciled.coins)
        assertTrue(reconciled.favorited)
        assertEquals(11L, reconciled.likeCount)
        assertEquals(5L, reconciled.coinCount)
        assertEquals(9L, reconciled.favCount)

        // Full failure rolls back cleanly
        val rolledBack = resolveInteractionOutcome(base, opt, BiliActionResult(ok = false), InteractionAction.TRIPLE)
        assertEquals(base, rolledBack)
    }

    @Test
    fun biliReplyLikeOptimisticToggleAndParserActionState() {
        val parsedLiked =
            parseBiliReply(
                JSONObject(
                    """{
                        "rpid": 556677,
                        "like": 42,
                        "action": 1,
                        "member": {"uname": "测试评论者", "avatar": "http://i0.hdslb.com/a.jpg"},
                        "content": {"message": "空间巨幕效果很棒"}
                    }"""
                )
            )
        assertNotNull(parsedLiked)
        assertTrue(parsedLiked!!.liked)
        assertEquals(42, parsedLiked.likes)

        val unliked = applyOptimisticReplyLike(parsedLiked, targetLiked = false)
        assertFalse(unliked.liked)
        assertEquals(41, unliked.likes)

        val reLiked = applyOptimisticReplyLike(unliked, targetLiked = true)
        assertTrue(reLiked.liked)
        assertEquals(42, reLiked.likes)

        // Floor at 0 when unliking a 0-like reply
        val zeroReply = parsedLiked.copy(likes = 0, liked = true)
        assertEquals(0, applyOptimisticReplyLike(zeroReply, targetLiked = false).likes)
    }

    @Test
    fun biliUpSpaceHeaderParsesFollowingAndDetailMetaMapsInteractionState() {
        val upHeader =
            parseBiliUpSpaceHeader(
                JSONObject(
                    """{"mid": 888, "name": "科技UP", "face": "http://i0.hdslb.com/u.jpg", "sign": "hi", "level": 6, "is_followed": true}"""
                ),
                JSONObject("""{"follower": 120000, "following": 50}"""),
            )
        assertTrue(upHeader.isFollowing)
        assertEquals("888", upHeader.mid)

        val meta =
            BiliVideoDetailMeta(
                bvid = "BV1zz411c7mD",
                likeCount = 500L,
                coinCount = 120L,
                favCount = 300L,
                liked = true,
                coined = true,
                coins = 2,
                favorited = true,
                following = true,
            )
        val state = meta.toInteractionState()
        assertTrue(state.liked && state.coined && state.favorited && state.following)
        assertEquals(2, state.coins)
        assertEquals(500L, state.likeCount)
    }

    @Test
    fun biliActionErrorTranslatorProducesFriendlyMessages() {
        assertTrue(translateBiliActionError(-101, "", InteractionAction.LIKE).contains("重新扫码"))
        assertTrue(translateBiliActionError(-111, "", InteractionAction.COIN).contains("安全校验"))
        assertTrue(translateBiliActionError(-104, "", InteractionAction.COIN).contains("硬币余额不足"))
        assertTrue(translateBiliActionError(34005, "", InteractionAction.COIN).contains("投币上限"))
        assertTrue(translateBiliActionError(65006, "", InteractionAction.LIKE).contains("点过赞"))
        assertTrue(translateBiliActionError(12002, "", InteractionAction.LIKE_COMMENT).contains("不支持点赞"))
    }

    @Test
    fun biliLiveHeadersUseLiveOriginAndAreaRoomListParsesShowCover() {
        val client = BiliClient(SourceInstance(Kind.BILI, "B 站", id = "public"))
        val liveHeaders =
            client.buildHeaders(
                referer = BILI_LIVE_HOME,
                includeOrigin = true,
                origin = BILI_LIVE_ORIGIN,
            )
        assertEquals("https://live.bilibili.com/", liveHeaders["Referer"])
        assertEquals("https://live.bilibili.com", liveHeaders["Origin"])

        val mainHeaders = client.buildHeaders(referer = BILI_HOME, includeOrigin = true)
        assertEquals("https://www.bilibili.com", mainHeaders["Origin"])

        val areaPayload =
            JSONObject(
                """{
                    "count": 1727,
                    "list": [
                        {
                            "roomid": 545068,
                            "uid": 8739477,
                            "title": "英雄联盟训练赛",
                            "uname": "测试主播",
                            "online": 576357,
                            "show_cover": "//i0.hdslb.com/bfs/live/show.jpg",
                            "face": "//i0.hdslb.com/bfs/face/u.jpg",
                            "area_name": "英雄联盟"
                        }
                    ]
                }"""
            )
        val (rooms, _) = parseBiliLiveRoomList(areaPayload)
        assertEquals(1, rooms.size)
        assertEquals("live:545068", rooms.first().id)
        assertEquals("https://i0.hdslb.com/bfs/live/show.jpg", rooms.first().art)
        assertEquals("LIVE", rooms.first().badge)
        assertEquals("英雄联盟", rooms.first().areaName)
    }

    @Test
    fun sourcePillTitleHidesBiliUsernameAndKeepsOtherSourcesIntact() {
        val loggedInBili = SourceInstance(Kind.BILI, "B 站 · njzydark", secret = "SESSDATA=abc", accountScope = "123")
        val guestBili = SourceInstance(Kind.BILI, "B 站", id = "public")
        val emby = SourceInstance(Kind.EMBY, "Emby 影库", root = "http://192.168.1.2:8096")
        val jellyfin = SourceInstance(Kind.JELLYFIN, "Jellyfin", root = "http://192.168.1.3:8096")

        assertEquals("B 站", sourcePillTitle(loggedInBili))
        assertEquals("B 站", sourcePillTitle(guestBili))
        assertEquals("Emby 影库", sourcePillTitle(emby))
        assertEquals("Jellyfin", sourcePillTitle(jellyfin))

        val biliTabs = buildAllBrowseNavTabs(loggedInBili, emptyList())
        assertEquals(listOf("home", "discover", "live", "hot", "dynamic", "me"), biliTabs.map { it.id })
    }

    @Test
    fun discoverZonesFormZeroOrphan5x4GridWith20DistinctIcons() {
        assertEquals(20, BILI_DISCOVER_ZONE_ITEMS.size)
        assertEquals(0, BILI_DISCOVER_ZONE_ITEMS.size % 5)
        val keys = BILI_DISCOVER_ZONE_ITEMS.map { it.iconKey }
        assertEquals(20, keys.distinct().size)
        val icons = keys.map { BiliSpatialIcons.iconForZone(it) }
        assertEquals(20, icons.map { it.name }.distinct().size)
        val colorIcons = keys.map { dev.njzy.purevideo.ui.BiliDiscoverColorIcons.iconForZone(it) }
        assertEquals(20, colorIcons.map { it.name }.distinct().size)
    }

    @Test
    fun pgcUserStatusMergesFollowStateAndResumeProgressIntoDetailPage() {
        val baseSeason =
            parsePgcSeasonDetail(
                JSONObject(
                    """{
                        "season_id": 28747,
                        "type": 4,
                        "title": "凡人修仙传",
                        "cover": "//i0.hdslb.com/bfs/bangumi/cover.jpg",
                        "evaluate": "修仙之旅",
                        "user_status": {"follow": 0, "login": 0},
                        "episodes": [
                            {"id": 1001, "cid": 2001, "title": "1", "long_title": "七玄门", "duration": 1200000},
                            {"id": 1002, "cid": 2002, "title": "2", "long_title": "墨大夫", "duration": 1200000}
                        ]
                    }"""
                )
            )
        assertFalse(baseSeason.followed)

        val merged =
            mergePgcUserStatus(
                baseSeason,
                JSONObject(
                    """{
                        "follow": 1,
                        "follow_status": 2,
                        "login": 1,
                        "progress": {"last_ep_id": 1002, "last_time": 420}
                    }"""
                ),
            )
        assertTrue(merged.followed)
        assertEquals("ep:1002", merged.focusEpisodeId)
        assertEquals(420_000L, merged.lastProgressMs)
        assertEquals(420_000L, merged.episodes.first { it.id == "ep:1002" }.progress)

        val page = buildPgcDetailPage(merged)
        assertTrue(page.hero?.fav == true)
        assertEquals("ep:1002", page.focusEpisodeId)

        val followEntries =
            parseBiliBangumiFollowList(
                JSONObject(
                    """{
                        "pn": 1, "ps": 18, "total": 1,
                        "list": [{"season_id": 28747, "title": "凡人修仙传", "cover": "//i0.hdslb.com/c.jpg"}]
                    }"""
                )
            ).first
        assertEquals(1, followEntries.size)
        assertTrue(followEntries.first().fav)
    }

    @Test
    fun inlineEmptyPageErrorPolicySuppressesModalOnlyOnEmptyBiliFeeds() {
        assertTrue(shouldUseInlineEmptyPageError(Kind.BILI, isDetail = false, hasPageContent = false))
        assertFalse(shouldUseInlineEmptyPageError(Kind.BILI, isDetail = true, hasPageContent = false))
        assertFalse(shouldUseInlineEmptyPageError(Kind.BILI, isDetail = false, hasPageContent = true))
        assertFalse(shouldUseInlineEmptyPageError(Kind.EMBY, isDetail = false, hasPageContent = false))
    }

    @Test
    fun smbBlockCacheResetPrefetchStreakKeepsWarmLru() {
        val cache = dev.njzy.purevideo.player.SmbBlockCache(blockSize = 1024, maxSlots = 8, prefetchBlocks = 2)
        val out = ByteArray(1024)
        var prefetched = 0
        val fetch: (Long, Long, Int) -> ByteArray = { idx, _, len -> ByteArray(len) { idx.toByte() } }
        cache.readRange(0L, 8192L, out, 1024, fetch) { idx, _, _, fut ->
            prefetched++
            cache.completeInFlight(idx, fut, ByteArray(1024))
        }
        cache.readRange(1024L, 8192L, out, 1024, fetch) { idx, _, _, fut ->
            prefetched++
            cache.completeInFlight(idx, fut, ByteArray(1024))
        }
        assertTrue("Sequential read should trigger prefetch", prefetched > 0)
        assertTrue("Warm LRU must contain cached blocks", cache.cachedBlockCount() >= 2)

        // Resetting prefetch streak on Seek must NOT wipe warm UDF/MPLS metadata blocks in LRU
        val beforeCount = cache.cachedBlockCount()
        cache.resetPrefetchStreak()
        assertEquals(beforeCount, cache.cachedBlockCount())

        // First probe at a new random seek offset should NOT immediately fire sequential prefetch
        prefetched = 0
        cache.readRange(6144L, 8192L, out, 1024, fetch) { idx, _, _, fut ->
            prefetched++
            cache.completeInFlight(idx, fut, ByteArray(1024))
        }
        assertEquals(0, prefetched)
    }

    @Test
    fun spatialFeedbackKinematicsCurvesAndBounds() {
        assertEquals(0f, dev.njzy.purevideo.ui.computeSpatialZPopDp(0f, 30f), 0.001f)
        assertEquals(0f, dev.njzy.purevideo.ui.computeSpatialZPopDp(1f, 30f), 0.001f)
        assertTrue(dev.njzy.purevideo.ui.computeSpatialZPopDp(0.34f, 30f) > 29.5f)
        assertTrue(dev.njzy.purevideo.ui.computeSpatialIconScale(0.30f, 1.32f) >= 1.30f)
        assertEquals(1f, dev.njzy.purevideo.ui.computeSpatialIconScale(1f, 1.32f), 0.001f)

        val midCoin = dev.njzy.purevideo.ui.computeSpatialCoinArc(0.5f, peakYDp = 76f, peakZDp = 62f)
        assertTrue(midCoin.offsetYDp < -70f)
        assertTrue(midCoin.zDp > 60f)
        assertTrue(midCoin.rotationYDeg in 500f..580f)
        assertEquals(1f, midCoin.alpha, 0.01f)
        assertEquals(0f, dev.njzy.purevideo.ui.computeSpatialCoinArc(1f).alpha, 0.001f)

        val p0 = dev.njzy.purevideo.ui.computeSpatialParticlePose(0.5f, 0, 14, 100f)
        val p7 = dev.njzy.purevideo.ui.computeSpatialParticlePose(0.5f, 7, 14, 100f)
        assertTrue(p0.alpha > 0.8f && p7.alpha > 0.8f)
        assertTrue(kotlin.math.abs(p0.offsetYPx - p7.offsetYPx) > 80f)

        for (sfx in dev.njzy.purevideo.ui.SpatialSoundKind.entries) {
            val pcm = dev.njzy.purevideo.ui.generateSpatialSoundPcm(sfx)
            assertTrue("$sfx PCM must be non-empty", pcm.size >= 4000)
            val peak = pcm.maxOf { kotlin.math.abs(it.toInt()) }
            assertTrue("$sfx peak must be audible ($peak)", peak > 2500)
            assertTrue("$sfx peak must avoid digital clipping ($peak)", peak <= 31000)
        }

        // Full-canvas zOffset headroom check: rising coins & hero icons must never clip top edge
        val fullCoinClearance =
            dev.njzy.purevideo.ui.computeSpatialBurstTopClearanceDp(
                canvasHeightDp = 340f,
                peakLiftYDp = 78f,
                elementBaseSizeDp = 38f,
                maxScale = 1.20f,
            )
        assertTrue("Full coin top clearance must exceed 50dp ($fullCoinClearance)", fullCoinClearance > 50f)
        val fullHeroClearance =
            dev.njzy.purevideo.ui.computeSpatialBurstTopClearanceDp(
                canvasHeightDp = 340f,
                peakLiftYDp = 54f,
                elementBaseSizeDp = 38f,
                maxScale = 1.60f,
            )
        assertTrue("Full hero top clearance must exceed 60dp ($fullHeroClearance)", fullHeroClearance > 60f)
        val compactCoinClearance =
            dev.njzy.purevideo.ui.computeSpatialBurstTopClearanceDp(
                canvasHeightDp = 190f,
                peakLiftYDp = 44f,
                elementBaseSizeDp = 28f,
                maxScale = 1.20f,
            )
        assertTrue("Compact coin top clearance must exceed 30dp ($compactCoinClearance)", compactCoinClearance > 30f)
    }

    @Test
    fun biliCoinAidFormAndIdempotentServerStateReconciliation() {
        val formWithAid =
            buildBiliCoinForm(
                bvid = "BV1xx411c7mD",
                multiply = 2,
                selectLike = true,
                csrf = "jct_tok",
                aid = "170001",
            )
        assertEquals("170001", formWithAid["aid"])
        assertEquals("true", formWithAid["cross_domain"])
        assertEquals("web_normal", formWithAid["source"])
        assertEquals("2", formWithAid["multiply"])
        assertEquals("1", formWithAid["select_like"])

        // 34005 (already coined max) reconciles coins=2 instead of resetting to 0
        val empty = EntryInteractionState(liked = false, coins = 0, favorited = false)
        val optCoin = applyOptimisticInteraction(empty, InteractionAction.COIN, coinMultiply = 2, coinSelectLike = true)
        val capSynced =
            resolveInteractionOutcome(
                previous = empty,
                optimistic = optCoin,
                result = BiliActionResult(ok = false, code = 34005, message = "已达到本视频投币上限"),
                action = InteractionAction.COIN,
            )
        assertEquals(2, capSynced.coins)
        assertTrue(capSynced.coined)

        // 65006 (already liked) reconciles liked=true; 65004 (not liked) reconciles liked=false
        val optLike = applyOptimisticInteraction(empty, InteractionAction.LIKE)
        val alreadyLiked =
            resolveInteractionOutcome(
                previous = empty,
                optimistic = optLike,
                result = BiliActionResult(ok = false, code = 65006),
                action = InteractionAction.LIKE,
            )
        assertTrue(alreadyLiked.liked)

        val likedState = EntryInteractionState(liked = true)
        val optUnlike = applyOptimisticInteraction(likedState, InteractionAction.UNLIKE)
        val alreadyUnliked =
            resolveInteractionOutcome(
                previous = likedState,
                optimistic = optUnlike,
                result = BiliActionResult(ok = false, code = 65004),
                action = InteractionAction.UNLIKE,
            )
        assertFalse(alreadyUnliked.liked)

        // GenWebTicket HMAC-SHA256 hexsign & BiliCredentials bili_ticket round-trip
        val hexSign = dev.njzy.purevideo.core.source.bili.computeBiliTicketHexSign(1700000000L)
        assertEquals(64, hexSign.length)
        assertTrue(hexSign.all { it in '0'..'9' || it in 'a'..'f' })
        val fp = dev.njzy.purevideo.core.source.bili.generateBuvidFp("TEST-BUVID3")
        assertEquals(32, fp.length)
        val creds =
            dev.njzy.purevideo.core.source.bili.BiliCredentials(
                cookie = "SESSDATA=s; bili_jct=j",
                buvid3 = "TEST-BUVID3",
                buvidFp = fp,
                biliTicket = "eyJhbGciOiJIUzI1NiJ9.test",
                biliTicketExpiresSec = 1799999999L,
            )
        val decoded = dev.njzy.purevideo.core.source.bili.BiliCredentials.decodeSecret(creds.encodeSecret())
        assertEquals(creds.biliTicket, decoded.biliTicket)
        assertEquals(creds.biliTicketExpiresSec, decoded.biliTicketExpiresSec)
        assertEquals(creds.buvidFp, decoded.buvidFp)
        assertTrue(decoded.fingerprintCookie().contains("bili_ticket=${creds.biliTicket}"))
        assertTrue(decoded.fingerprintCookie().contains("buvid_fp=$fp"))

        // TV/HD QR AppSign deterministic signing, cookie_info parser & access_key round-trip
        val signed1 =
            dev.njzy.purevideo.core.source.bili.signBiliAppParams(
                mapOf("local_id" to "0", "mobi_app" to "android_hd", "platform" to "android", "sign" to "stale"),
                nowSec = 1700000000L,
            )
        val signed2 =
            dev.njzy.purevideo.core.source.bili.signBiliAppParams(
                mapOf("platform" to "android", "local_id" to "0", "mobi_app" to "android_hd"),
                nowSec = 1700000000L,
            )
        assertEquals(signed1["sign"], signed2["sign"])
        assertEquals(32, signed1["sign"]?.length)
        assertEquals("1700000000", signed1["ts"])
        assertEquals(listOf("appkey", "local_id", "mobi_app", "platform", "ts", "sign"), signed1.keys.toList())

        val tvCookies =
            dev.njzy.purevideo.core.source.bili.parseTvQrCookies(
                JSONObject(
                    """{"cookies":[
                        {"name":"SESSDATA","value":"sess_tv"},
                        {"name":"bili_jct","value":"jct_tv"},
                        {"name":"DedeUserID","value":"12345"}
                    ]}"""
                )
            )
        assertEquals("sess_tv", extractCookieValue(tvCookies, "SESSDATA"))
        assertEquals("jct_tv", extractCookieValue(tvCookies, "bili_jct"))

        val appCreds = creds.copy(accessKey = "ak_demo_token")
        val appDecoded = dev.njzy.purevideo.core.source.bili.BiliCredentials.decodeSecret(appCreds.encodeSecret())
        assertEquals("ak_demo_token", appDecoded.accessKey)
        assertTrue(appDecoded.isLoggedIn)
    }

    @Test
    fun mediaServerIdentityResolutionAndSanitization() {
        // 1. Default mode strips -debug suffix & reports honest PureVideo UA
        val def =
            resolveMediaServerIdentity(
                identityMode = null,
                appVersion = "1.0.41-debug",
            )
        assertEquals(ClientIdentityMode.DEFAULT, def.mode)
        assertEquals("PureVideo", def.clientName)
        assertEquals("PICO Space Pro", def.deviceName)
        assertEquals("1.0.41", def.clientVersion)
        assertEquals("PureVideo/1.0.41 (Android; PICO Space Pro)", def.userAgent)

        // 2. All 5 compat presets resolve consistently (never Infuse-Download)
        assertEquals(5, MEDIA_SERVER_COMPAT_PRESETS.size)
        for (preset in MEDIA_SERVER_COMPAT_PRESETS) {
            val resolved =
                resolveMediaServerIdentity(
                    identityMode = ClientIdentityMode.COMPAT.id,
                    compatPresetId = preset.id,
                    appVersion = "1.0.41",
                )
            assertEquals(ClientIdentityMode.COMPAT, resolved.mode)
            assertEquals(preset.clientName, resolved.clientName)
            assertEquals(preset.deviceName, resolved.deviceName)
            assertEquals(preset.clientVersion, resolved.clientVersion)
            assertEquals(preset.userAgent, resolved.userAgent)
            assertFalse(resolved.userAgent.contains("Download", ignoreCase = true))
        }
        // Unknown compat preset falls back cleanly to default
        val unknownCompat =
            resolveMediaServerIdentity(
                identityMode = ClientIdentityMode.COMPAT.id,
                compatPresetId = "nonexistent",
                appVersion = "1.0.41",
            )
        assertEquals(ClientIdentityMode.DEFAULT, unknownCompat.mode)
        assertEquals("PureVideo", unknownCompat.clientName)

        // 3. Custom mode: UA-only auto-derives Client & Version
        val uaOnly =
            resolveMediaServerIdentity(
                identityMode = ClientIdentityMode.CUSTOM.id,
                customUserAgent = "CustomCinema/3.2 (Linux; XR)",
                appVersion = "1.0.41",
            )
        assertEquals(ClientIdentityMode.CUSTOM, uaOnly.mode)
        assertEquals("CustomCinema", uaOnly.clientName)
        assertEquals("3.2", uaOnly.clientVersion)
        assertEquals("CustomCinema/3.2 (Linux; XR)", uaOnly.userAgent)

        // 4. Custom mode: Client-only auto-synthesizes consistent UA
        val clientOnly =
            resolveMediaServerIdentity(
                identityMode = ClientIdentityMode.CUSTOM.id,
                customClientName = "MyPlayer",
                appVersion = "1.0.41",
            )
        assertEquals("MyPlayer", clientOnly.clientName)
        assertEquals("1.0.41", clientOnly.clientVersion)
        assertEquals("MyPlayer/1.0.41", clientOnly.userAgent)

        // 5. Sanitization strips CR/LF, quotes, backslashes & non-ASCII
        val dirty =
            resolveMediaServerIdentity(
                identityMode = ClientIdentityMode.CUSTOM.id,
                customClientName = "Bad\"Name\\\r\nInject",
                customDeviceName = "Dev\"One\nX",
                customClientVersion = "2.0\"beta",
                customUserAgent = "BadAgent/2.0\r\nX-Evil: 1",
                appVersion = "1.0.41",
            )
        assertEquals("BadNameInject", dirty.clientName)
        assertEquals("DevOneX", dirty.deviceName)
        assertEquals("2.0beta", dirty.clientVersion)
        assertEquals("BadAgent/2.0X-Evil: 1", dirty.userAgent)
        assertFalse(dirty.userAgent.contains('\r') || dirty.userAgent.contains('\n'))

        // 6. Blank custom fields fall back cleanly to default
        val emptyCustom =
            resolveMediaServerIdentity(
                identityMode = ClientIdentityMode.CUSTOM.id,
                appVersion = "1.0.41",
            )
        assertEquals(ClientIdentityMode.DEFAULT, emptyCustom.mode)
    }

    @Test
    fun unifiedMediaHeadersRespectOriginAndIsolateBilibili() {
        val embyCompat =
            SourceInstance(
                kind = Kind.EMBY,
                name = "Emby",
                root = "https://emby.example.com:8920",
                user = "alice",
                secret = "secret_emby_tok",
                accountScope = "uid1",
                id = "dev-uuid-1",
                identityMode = ClientIdentityMode.COMPAT.id,
                compatPresetId = "infuse",
            )
        val sameOriginEmby = embyCompat.headersForUrl(safe("https://emby.example.com:8920/emby/Videos/1/stream"), "1.0.41")
        assertEquals("Infuse-Direct/8.1", sameOriginEmby["User-Agent"])
        assertEquals("secret_emby_tok", sameOriginEmby["X-Emby-Token"])
        assertEquals(
            "MediaBrowser Client=\"Infuse-Direct\", Device=\"Apple TV\", DeviceId=\"dev-uuid-1\", Version=\"8.1\", Token=\"secret_emby_tok\"",
            sameOriginEmby["X-Emby-Authorization"],
        )
        // Cross-origin CDN URL keeps User-Agent, strips ALL auth credentials
        val crossOriginEmby = embyCompat.headersForUrl(safe("https://cdn.example.net/video.mkv"), "1.0.41")
        assertEquals(mapOf("User-Agent" to "Infuse-Direct/8.1"), crossOriginEmby)

        // Jellyfin same-origin & cross-origin
        val jfDefault =
            SourceInstance(
                kind = Kind.JELLYFIN,
                name = "JF",
                root = "https://jf.example.com",
                user = "bob",
                secret = "jf_tok",
                accountScope = "uid2",
                id = "dev-uuid-2",
            )
        val sameJf = jfDefault.headersForUrl(safe("https://jf.example.com/Items"), "1.0.41")
        assertEquals("PureVideo/1.0.41 (Android; PICO Space Pro)", sameJf["User-Agent"])
        assertTrue(sameJf["Authorization"]!!.contains("Client=\"PureVideo\""))
        assertTrue(sameJf["Authorization"]!!.contains("Version=\"1.0.41\""))
        assertTrue(sameJf["Authorization"]!!.contains("Token=\"jf_tok\""))
        val crossJf = jfDefault.headersForUrl(safe("https://other.cdn.example/a.mkv"), "1.0.41")
        assertEquals(mapOf("User-Agent" to "PureVideo/1.0.41 (Android; PICO Space Pro)"), crossJf)

        // WebDAV: same-origin carries UA + Basic Auth; cross-origin carries UA only
        val dav =
            SourceInstance(
                kind = Kind.DAV,
                name = "OpenList",
                root = "https://dav.example.com/dav/",
                user = "u",
                secret = "p",
            )
        val sameDav = dav.headersForUrl(safe("https://dav.example.com/dav/movie.mkv"), "1.0.41")
        assertEquals("PureVideo/1.0.41 (Android; PICO Space Pro)", sameDav["User-Agent"])
        assertTrue(sameDav["Authorization"]!!.startsWith("Basic "))
        val crossDav = dav.headersForUrl(safe("https://alist-cdn.example.net/movie.mkv"), "1.0.41")
        assertEquals(mapOf("User-Agent" to "PureVideo/1.0.41 (Android; PICO Space Pro)"), crossDav)

        // Bilibili: strictly isolated (emptyMap so BiliClient's own Chrome UA / Referer / Cookie remain untouched)
        val bili = SourceInstance(Kind.BILI, "B 站", secret = "SESSDATA=x")
        assertEquals(emptyMap<String, String>(), bili.mediaHeaders(true, "1.0.41"))
        assertEquals(emptyMap<String, String>(), bili.mediaHeaders(false, "1.0.41"))

        // Legacy v1.0.40 Gson JSON without identity fields deserializes cleanly as DEFAULT
        val legacyJson =
            """{"kind":"EMBY","name":"OldEmby","root":"https://old.example.com","user":"u","secret":"tok","accountScope":"acc","id":"legacy-id"}"""
        val legacy = com.google.gson.Gson().fromJson(legacyJson, SourceInstance::class.java)
        assertEquals(ClientIdentityMode.DEFAULT, legacy.resolvedIdentityMode)
        assertEquals("默认", legacy.identitySummaryLabel())
        assertEquals("PureVideo/1.0.41 (Android; PICO Space Pro)", legacy.auth("1.0.41")["User-Agent"])
    }

    @Test
    fun authReaderPreservesUserAgentAndStripsCredentialsAcross302() {
        val payload = ByteArray(128 * 1024) { (it % 251).toByte() }
        val originHeaders = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()
        val cdnHeaders = java.util.concurrent.CopyOnWriteArrayList<Map<String, String>>()

        fun readHttpHeaders(input: java.io.InputStream): Map<String, String> {
            val reader = java.io.BufferedReader(java.io.InputStreamReader(input, Charsets.ISO_8859_1))
            val reqLine = reader.readLine() ?: return emptyMap()
            if (reqLine.isBlank()) return emptyMap()
            val map = linkedMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    map[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            return map
        }

        val cdnServer = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val originServer = java.net.ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))
        val cdnPort = cdnServer.localPort
        val originPort = originServer.localPort

        val cdnThread =
            Thread {
                while (!cdnServer.isClosed) {
                    val sock = runCatching { cdnServer.accept() }.getOrNull() ?: break
                    try {
                        val hdrs = readHttpHeaders(sock.getInputStream())
                        if (hdrs.isEmpty()) continue
                        cdnHeaders.add(hdrs)
                        val range = hdrs["range"] ?: "bytes=0-1023"
                        val parts = range.removePrefix("bytes=").split("-")
                        val start = parts[0].toInt()
                        val end = minOf(parts[1].toInt(), payload.size - 1)
                        val len = end - start + 1
                        val respHead =
                            "HTTP/1.1 206 Partial Content\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Content-Range: bytes $start-$end/${payload.size}\r\n" +
                                "Content-Length: $len\r\n" +
                                "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(respHead.toByteArray(Charsets.ISO_8859_1))
                        sock.getOutputStream().write(payload, start, len)
                        sock.getOutputStream().flush()
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            }.apply { isDaemon = true; start() }

        val originThread =
            Thread {
                while (!originServer.isClosed) {
                    val sock = runCatching { originServer.accept() }.getOrNull() ?: break
                    try {
                        val hdrs = readHttpHeaders(sock.getInputStream())
                        if (hdrs.isEmpty()) continue
                        originHeaders.add(hdrs)
                        val respHead =
                            "HTTP/1.1 302 Found\r\n" +
                                "Location: http://127.0.0.1:$cdnPort/direct.mkv\r\n" +
                                "Content-Length: 0\r\n" +
                                "Connection: close\r\n\r\n"
                        sock.getOutputStream().write(respHead.toByteArray(Charsets.ISO_8859_1))
                        sock.getOutputStream().flush()
                    } finally {
                        runCatching { sock.close() }
                    }
                }
            }.apply { isDaemon = true; start() }

        try {
            val emby =
                SourceInstance(
                    kind = Kind.EMBY,
                    name = "TestEmby",
                    root = "http://127.0.0.1:$originPort",
                    user = "u",
                    secret = "top_secret_tok",
                    id = "dev-302",
                    identityMode = ClientIdentityMode.COMPAT.id,
                    compatPresetId = "senplayer",
                )
            val reader =
                probe.AuthReader(
                    "http://127.0.0.1:$originPort/emby/Videos/1/stream",
                    emby.auth("1.0.41"),
                )
            val buf1 = ByteArray(1024)
            val n1 = reader.readAt(0L, buf1, buf1.size)
            assertEquals(1024, n1)
            // Force a second non-cached-block read that hits the cached cross-origin redirect URL directly
            val buf2 = ByteArray(1024)
            val n2 = reader.readAt(64L * 1024L, buf2, buf2.size)
            assertEquals(1024, n2)
            reader.cancelPending()

            assertTrue("origin should receive initial request", originHeaders.isNotEmpty())
            assertEquals("SenPlayer/5.5", originHeaders[0]["user-agent"])
            assertEquals("top_secret_tok", originHeaders[0]["x-emby-token"])
            assertTrue(originHeaders[0]["x-emby-authorization"]!!.contains("Client=\"SenPlayer\""))

            assertTrue("cdn should receive redirected request(s)", cdnHeaders.isNotEmpty())
            cdnHeaders.forEach { hdrs ->
                assertEquals("SenPlayer/5.5", hdrs["user-agent"])
                assertNull(hdrs["x-emby-token"])
                assertNull(hdrs["x-emby-authorization"])
                assertNull(hdrs["authorization"])
                assertNull(hdrs["cookie"])
            }
        } finally {
            runCatching { originServer.close() }
            runCatching { cdnServer.close() }
            originThread.join(1000)
            cdnThread.join(1000)
        }
    }

    @Test
    fun biliSubtitlesParsingAndBccToWebVttConversion() {
        val playerV2 =
            JSONObject(
                """{
                    "subtitle": {
                        "subtitles": [
                            {"lan":"ai-zh","lan_doc":"中文（自动生成）","type":1,"subtitle_url":"//aisubtitle.hdslb.com/bfs/ai_subtitle/prod/111.json?auth_key=abc"},
                            {"lan":"en-US","lan_doc":"英语","type":0,"subtitle_url":"http://i0.hdslb.com/bfs/subtitle/en.json"},
                            {"lan":"zh-CN","lan_doc":"中文（中国）","type":0,"subtitle_url":"//i0.hdslb.com/bfs/subtitle/zh.json"},
                            {"lan":"ja","lan_doc":"日语","type":0,"subtitle_url":""}
                        ]
                    }
                }"""
            )
        val subs = dev.njzy.purevideo.core.source.bili.parseBiliSubtitles(playerV2)
        assertEquals(3, subs.size)
        // Ordered: manual zh -> manual en -> AI zh
        assertEquals("中文（中国）", subs[0].label)
        assertEquals("https://i0.hdslb.com/bfs/subtitle/zh.json", subs[0].url)
        assertEquals("zh", subs[0].language)
        assertEquals(androidx.media3.common.MimeTypes.TEXT_VTT, subs[0].mimeType)
        assertTrue("manual zh CC should default on", subs[0].isDefault)

        assertEquals("英语", subs[1].label)
        assertEquals("https://i0.hdslb.com/bfs/subtitle/en.json", subs[1].url)
        assertEquals("en", subs[1].language)
        assertFalse(subs[1].isDefault)

        assertEquals("中文（自动生成）", subs[2].label)
        assertEquals("https://aisubtitle.hdslb.com/bfs/ai_subtitle/prod/111.json?auth_key=abc", subs[2].url)
        assertEquals("zh", subs[2].language)
        assertFalse("AI subtitle should stay opt-in", subs[2].isDefault)

        // AI-only video: exposes track without forcing isDefault = true
        val aiOnly =
            dev.njzy.purevideo.core.source.bili.parseBiliSubtitles(
                JSONObject(
                    """{"subtitle":{"subtitles":[{"lan":"ai-zh","lan_doc":"中文（自动生成）","type":1,"subtitle_url":"//aisubtitle.hdslb.com/bfs/ai_subtitle/prod/222.json"}]}}"""
                )
            )
        assertEquals(1, aiOnly.size)
        assertFalse(aiOnly[0].isDefault)

        // BCC JSON -> WebVTT conversion
        val bccJson =
            """{
                "font_size": 0.4,
                "body": [
                    {"from": 0.52, "to": 3.185, "content": "你好，空间影院！"},
                    {"from": 5.0, "to": 5.0, "content": "invalid zero duration"},
                    {"from": 3661.004, "to": 3665.9, "content": "Line1\r\nLine2 --> arrow"}
                ]
            }"""
        val vtt = dev.njzy.purevideo.core.source.bili.convertBiliBccJsonToWebVtt(bccJson)
        assertNotNull(vtt)
        assertTrue(vtt!!.startsWith("WEBVTT\n\n"))
        assertTrue(vtt.contains("00:00:00.520 --> 00:00:03.185\n你好，空间影院！"))
        assertFalse(vtt.contains("invalid zero duration"))
        assertTrue(vtt.contains("01:01:01.004 --> 01:01:05.900\nLine1\nLine2 -> arrow"))
        assertNull(dev.njzy.purevideo.core.source.bili.convertBiliBccJsonToWebVtt("WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nHi"))
    }

    @Test
    fun captionAndDanmakuSpatialDepthAndAboveScreenLayout() {
        // 2D captions always sit at the anti-Z-fighting floor (3 dp), ignoring any 3D depth slider value
        assertEquals(
            CAPTION_ANTI_Z_FIGHT_FLOOR_DP,
            resolveCaptionZOffsetDp(isStereo3d = false, userDepthDp = 0f),
            0.001f,
        )
        assertEquals(
            CAPTION_ANTI_Z_FIGHT_FLOOR_DP,
            resolveCaptionZOffsetDp(isStereo3d = false, userDepthDp = 28f),
            0.001f,
        )
        assertEquals(
            CAPTION_ANTI_Z_FIGHT_FLOOR_DP,
            resolveCaptionZOffsetDp(isStereo3d = false, userDepthDp = Float.NaN),
            0.001f,
        )
        // 3D captions respect explicit depth clamped to [CAPTION_ANTI_Z_FIGHT_FLOOR_DP, 48 dp]
        assertEquals(
            CAPTION_ANTI_Z_FIGHT_FLOOR_DP,
            resolveCaptionZOffsetDp(isStereo3d = true, userDepthDp = 0f),
            0.001f,
        )
        assertEquals(18f, resolveCaptionZOffsetDp(isStereo3d = true, userDepthDp = 18f), 0.001f)
        assertEquals(48f, resolveCaptionZOffsetDp(isStereo3d = true, userDepthDp = 99f), 0.001f)
        assertEquals(
            CAPTION_ANTI_Z_FIGHT_FLOOR_DP,
            resolveCaptionZOffsetDp(isStereo3d = true, userDepthDp = Float.NaN),
            0.001f,
        )

        // Independent danmaku depth (0..24 dp for ABOVE_SCREEN / slider / GestureHud avoidance) & overhead tilt
        assertEquals(0f, resolveDanmakuZOffsetDp(0f), 0.001f)
        assertEquals(12f, resolveDanmakuZOffsetDp(12f), 0.001f)
        assertEquals(24f, resolveDanmakuZOffsetDp(60f), 0.001f)
        assertEquals(0f, resolveDanmakuZOffsetDp(Float.NaN), 0.001f)

        // On-screen danmaku enforces its 2.5 dp anti-Z-fighting floor strictly below captions (3 dp)
        assertTrue(ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP < CAPTION_ANTI_Z_FIGHT_FLOOR_DP)
        assertEquals(
            ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP,
            resolveOnScreenDanmakuZOffsetDp(0f),
            0.001f,
        )
        assertEquals(12f, resolveOnScreenDanmakuZOffsetDp(12f), 0.001f)
        assertEquals(24f, resolveOnScreenDanmakuZOffsetDp(60f), 0.001f)
        assertEquals(
            ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP,
            resolveOnScreenDanmakuZOffsetDp(Float.NaN),
            0.001f,
        )

        assertEquals(0f, resolveDanmakuTiltDeg(0f), 0.001f)
        assertEquals(0f, resolveDanmakuTiltDeg(Float.NaN), 0.001f)
        assertEquals(35f, resolveDanmakuTiltDeg(90f), 0.001f)

        // Legacy GlobalCinemaPrefs JSON without dmPosition / dmDepth / dmTilt / dmAlpha / dmDim deserializes cleanly with crisp defaults
        val legacy = parseGlobalCinemaPrefsJson("""{"size":30,"depth":20}""")!!
        assertEquals(30f, legacy.size, 0.001f) // custom size preserved!
        assertEquals(DEFAULT_SUBTITLE_DIM, legacy.dim, 0.001f) // missing dim upgraded to 0.96!
        assertEquals(20f, legacy.depth, 0.001f)
        assertEquals(0f, legacy.dmDepth, 0.001f)
        assertEquals(0f, legacy.dmTilt, 0.001f)
        assertEquals(0.85f, legacy.dmAlpha, 0.001f)
        assertEquals(1.0f, legacy.dmDim, 0.001f)
        assertEquals(DanmakuPosition.ON_SCREEN, DanmakuPosition.fromPref(legacy.dmPosition))

        // Untouched legacy v1.0.42 defaults (size=28, dim=0.7) seamlessly upgrade to crisp cinema defaults (34sp, 0.96)
        val untouchedLegacy = parseGlobalCinemaPrefsJson("""{"size":28.0,"dim":0.7,"spatial":0}""")!!
        assertEquals(DEFAULT_SUBTITLE_SIZE_SP, untouchedLegacy.size, 0.001f)
        assertEquals(DEFAULT_SUBTITLE_DIM, untouchedLegacy.dim, 0.001f)
        assertEquals(CURRENT_SUBTITLE_STYLE_VERSION, untouchedLegacy.subtitleStyleVersion)
        // Explicit custom dim=0.7 saved AFTER migration (subtitleStyleVersion=1) is respected verbatim
        val postMigrationCustom = parseGlobalCinemaPrefsJson("""{"size":28.0,"dim":0.7,"subtitleStyleVersion":1}""")!!
        assertEquals(28f, postMigrationCustom.size, 0.001f)
        assertEquals(0.7f, postMigrationCustom.dim, 0.001f)

        // Full Tier-3 round-trip persistence for all danmaku settings (position, depth, tilt, alpha, brightness, scale, speed, area, mode, toggle)
        val customDm =
            Prefs(
                dm = true,
                dmMode = DanmakuDisplayMode.BOTH.prefValue,
                dmPosition = DanmakuPosition.ABOVE_SCREEN.prefValue,
                dmDepth = 10f,
                dmTilt = 18f,
                area = 0.65f,
                dmAlpha = 0.92f,
                dmScale = 1.15f,
                speed = 1.25f,
                dmDim = 0.88f,
            )
        val extractedDm = extractGlobalCinemaPrefs(customDm, isBili = true)
        val restoredDm = applyGlobalCinemaPrefs(Prefs(), extractedDm, isBili = true)
        assertEquals(true, restoredDm.dm)
        assertEquals(DanmakuDisplayMode.BOTH.prefValue, restoredDm.dmMode)
        assertEquals(DanmakuPosition.ABOVE_SCREEN.prefValue, restoredDm.dmPosition)
        assertEquals(10f, restoredDm.dmDepth, 0.001f)
        assertEquals(18f, restoredDm.dmTilt, 0.001f)
        assertEquals(0.65f, restoredDm.area, 0.001f)
        assertEquals(0.92f, restoredDm.dmAlpha, 0.001f)
        assertEquals(1.15f, restoredDm.dmScale, 0.001f)
        assertEquals(1.25f, restoredDm.speed, 0.001f)
        assertEquals(0.88f, restoredDm.dmDim, 0.001f)

        // Above-screen Augment geometry hugs top video edge cleanly with bounded 2..5 rows
        val fitted = dev.njzy.purevideo.ui.FittedVideoRect(left = 0f, top = 40f, width = 1600f, height = 820f, aspect = 1600f / 820f)
        val offsets = dev.njzy.purevideo.ui.computePlayerAugmentOffsets(windowW = 1600f, windowH = 900f, fittedRect = fitted)
        assertEquals(30f, offsets.topDanmakuOffsetY, 0.01f)
        assertEquals(2, dev.njzy.purevideo.ui.computeAboveScreenDanmakuRowCount(0.2f))
        assertEquals(3, dev.njzy.purevideo.ui.computeAboveScreenDanmakuRowCount(0.35f))
        assertEquals(5, dev.njzy.purevideo.ui.computeAboveScreenDanmakuRowCount(1.0f))
        val stripLow = dev.njzy.purevideo.ui.computeAboveScreenDanmakuHeightDp(videoHeightDp = 900f, areaRatio = 0.2f)
        val stripHigh = dev.njzy.purevideo.ui.computeAboveScreenDanmakuHeightDp(videoHeightDp = 900f, areaRatio = 1.0f)
        assertTrue(stripLow in 104f..256f)
        assertTrue(stripHigh in 104f..256f)
        assertTrue(stripHigh > stripLow)

        // Above-screen scheduler keeps full video-scaled font size, stacks lanes bottom-up, and routes static comments into collision-free scroll lanes
        val sampleDans =
            listOf(
                Dan(at = 1_000L, mode = 1, size = 25, color = 0xFFFFFF, text = "银幕上方弹幕测试"),
                Dan(at = 1_050L, mode = 5, size = 25, color = 0xFFFFFF, text = "顶部固定转防碰撞滚动"),
            )
        val onScreenSched = dev.njzy.purevideo.ui.DanmakuScheduler()
        onScreenSched.setDanmakuList(sampleDans, resetActive = true)
        onScreenSched.step(
            nowMs = 1_200.0,
            videoW = 3200f,
            videoH = 1800f,
            areaRatio = 0.35f,
            speed = 1f,
            dmScale = 1f,
            measureWidthAtFontPx = { txt, px -> txt.length * px },
        )
        val aboveSched = dev.njzy.purevideo.ui.DanmakuScheduler()
        aboveSched.setDanmakuList(sampleDans, resetActive = true)
        aboveSched.step(
            nowMs = 1_200.0,
            videoW = 3200f,
            videoH = 440f,
            areaRatio = 1f,
            speed = 1f,
            dmScale = 1f,
            measureWidthAtFontPx = { txt, px -> txt.length * px },
            fontRefHeightPx = 1800f,
            alignBottomUp = true,
        )
        assertEquals(1, onScreenSched.activeScrollItems.size)
        assertEquals(1, onScreenSched.activeTopItems.size)
        assertEquals(2, aboveSched.activeScrollItems.size)
        assertEquals(0, aboveSched.activeTopItems.size)
        // Font size matches full-screen scale (not shrunk by 440/1800!)
        assertEquals(onScreenSched.activeScrollItems[0].fontSizePx, aboveSched.activeScrollItems[0].fontSizePx, 0.01f)
        assertTrue("above-screen font should stay full-size (>50px)", aboveSched.activeScrollItems[0].fontSizePx > 50f)
        // Lane 0 hugs bottom of strip (right above video top bezel), lane 1 stacks above lane 0
        val lane0 = aboveSched.activeScrollItems.first { it.lane == 0 }
        val lane1 = aboveSched.activeScrollItems.first { it.lane == 1 }
        assertTrue("lane 0 should sit in the lower half of the strip (${lane0.topY})", lane0.topY > 280f)
        assertTrue("lane 1 should stack above lane 0 (${lane1.topY} < ${lane0.topY})", lane1.topY < lane0.topY)
    }

    @Test
    fun mono2StereoPlanFrameRateMetadataAndPrefsContracts() {
        // 1. Decode plan mirrors the B3110 system player's size policy.
        val hd = dev.njzy.purevideo.player.stereo.resolveMono2StereoDecodePlan(1920, 1080, 60f)!!
        assertEquals(1920, hd.inputWidth)
        assertEquals(1080, hd.inputHeight)
        assertEquals(3840, hd.outputWidth)
        assertEquals(1080, hd.outputHeight)

        val highFps4k = dev.njzy.purevideo.player.stereo.resolveMono2StereoDecodePlan(3840, 2160, 60f)!!
        assertEquals(2560, highFps4k.inputWidth)
        assertEquals(1440, highFps4k.inputHeight)
        assertEquals(5120, highFps4k.outputWidth)
        assertEquals(1440, highFps4k.outputHeight)

        val cinema4k = dev.njzy.purevideo.player.stereo.resolveMono2StereoDecodePlan(3840, 2160, 24f)!!
        assertEquals(3840, cinema4k.inputWidth)
        assertEquals(2160, cinema4k.inputHeight)
        assertEquals(7680, cinema4k.outputWidth)
        assertNull(dev.njzy.purevideo.player.stereo.resolveMono2StereoDecodePlan(4097, 1080, 30f))
        assertNull(dev.njzy.purevideo.player.stereo.resolveMono2StereoDecodePlan(4096, 4096, 24f))

        // 2. DECODER_TRACK is positive; TIMESTAMP_STATISTICS is negative; both cap at 60.
        val fpsSource = dev.njzy.purevideo.player.stereo.Mono2StereoFrameRateSource::class
        val decoder = dev.njzy.purevideo.player.stereo.Mono2StereoFrameRateSource.DECODER_TRACK
        val timestamps = dev.njzy.purevideo.player.stereo.Mono2StereoFrameRateSource.TIMESTAMP_STATISTICS
        val unknown = dev.njzy.purevideo.player.stereo.Mono2StereoFrameRateSource.UNKNOWN
        assertEquals(30f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(30f, decoder), 0.001f)
        assertEquals(60f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(120f, decoder), 0.001f)
        assertEquals(30f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(Float.NaN, decoder), 0.001f)
        assertEquals(-30f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(30f, timestamps), 0.001f)
        assertEquals(-60f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(120f, timestamps), 0.001f)
        assertEquals(-30f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(Float.NaN, timestamps), 0.001f)
        assertEquals(-30f, dev.njzy.purevideo.player.stereo.resolveMono2StereoAlgorithmFrameRate(60f, unknown), 0.001f)
        assertTrue(!fpsSource.simpleName.isNullOrBlank())

        // 3. Timestamp detector completes after >=1 second / >=10 frames and aligns standard rates.
        val detector = dev.njzy.purevideo.player.stereo.Mono2StereoFrameRateDetector()
        var detected: Float? = null
        var ts = 1_000_000_000L
        repeat(40) {
            detected = detector.addTimestamp(ts)
            ts += 33_333_333L
        }
        assertEquals(30f, detected ?: 0f, 0.05f)
        detector.reset()
        detector.addTimestamp(1_000_000_000L)
        detector.addTimestamp(900_000_000L)
        assertNull(detector.detectedFps)
        assertNull(detector.addTimestamp(0L))

        // 4. Metadata JSON carries data space / HDR type / static metadata / decoder fps.
        val staticHdr = org.json.JSONObject().put("max_luminance", 1000).put("min_luminance", 0.005)
        val metadata =
            dev.njzy.purevideo.player.stereo.buildMono2StereoMetadataJson(
                timestampNs = 123_456_789L,
                cropRect = null,
                dataSpace = 0,
                transform = 0,
                sourceFps = 30f,
                sourceFpsSource = decoder,
                inputTransferHint = ShaderTransfer.PQ,
                inputBt2020Hint = true,
                staticHdrMetadata = staticHdr,
            )
        val obj = org.json.JSONObject(metadata)
        assertEquals(123_456_789L, obj.getLong("display_timestamp"))
        assertEquals(30.0, obj.getDouble("source_frame_rate"), 0.001)
        assertEquals("DECODER_TRACK", obj.getString("source_frame_rate_source"))
        val expectedDs =
            android.hardware.DataSpace.STANDARD_BT2020 or
                android.hardware.DataSpace.TRANSFER_ST2084 or
                android.hardware.DataSpace.RANGE_FULL
        assertEquals(expectedDs, obj.getInt("data_space"))
        assertEquals("HDR10", obj.getJSONObject("hdr").getString("type"))
        assertEquals(1000, obj.getJSONObject("hdr").getJSONObject("static_metadata").getInt("max_luminance"))

        // 5. Three native stereo strengths map to system mode values 1 / 2 / 3.
        assertEquals(1f, dev.njzy.purevideo.player.stereo.AiStereoProcessor.resolveNativeStereoMode(0.20f))
        assertEquals(2f, dev.njzy.purevideo.player.stereo.AiStereoProcessor.resolveNativeStereoMode(0.50f))
        assertEquals(3f, dev.njzy.purevideo.player.stereo.AiStereoProcessor.resolveNativeStereoMode(0.90f))

        // 6. Tier 1 vs Tier 3 Prefs contract (aiStereoEnabled resets OFF; settings persist & clamp)
        val legacy =
            parseGlobalCinemaPrefsJson(
                """{"size":30.0,"pureBlack":true,"aiStereoPopOut":0.25,"aiStereoQuality":1}""",
            )!!
        assertFalse(legacy.aiStereoFeatureEnabled)
        assertEquals(0.50f, legacy.aiStereoStrength, 0.001f)

        val edited = Prefs(aiStereoFeatureEnabled = true, aiStereoEnabled = true, aiStereoStrength = 0.72f)
        val extracted = extractGlobalCinemaPrefs(edited)
        val reopened =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = extracted,
                isBili = false,
                defaultPos = 0L,
                detectedStereo = StereoAutoDetect("2D", swapEyes = false, autoRightFirst = false, detectedFromMetadata = false),
            )
        assertTrue("aiStereoFeatureEnabled is Tier 3 and persists globally", reopened.aiStereoFeatureEnabled)
        assertFalse("aiStereoEnabled is Tier 1 and must reset OFF on open", reopened.aiStereoEnabled)
        assertEquals(0.72f, reopened.aiStereoStrength, 0.001f)
    }

    @Test
    fun mono2StereoModelStoreExtractsAnyVersionAndRefreshesCache() {
        val root = java.nio.file.Files.createTempDirectory("pv_model_store_test").toFile()
        try {
            fun writeApk(
                file: java.io.File,
                version: String?,
                modelBytes: ByteArray,
                includeExtra: Boolean = false,
            ) {
                java.util.zip.ZipOutputStream(file.outputStream().buffered()).use { zip ->
                    fun putEntry(name: String, bytes: ByteArray) {
                        zip.putNextEntry(java.util.zip.ZipEntry(name))
                        zip.write(bytes)
                        zip.closeEntry()
                    }
                    if (version != null) {
                        putEntry("assets/mono2stereo/version.txt", "$version\n".toByteArray())
                    }
                    putEntry("assets/mono2stereo/mono2stereo_sv_module.cpt", modelBytes)
                    putEntry(
                        "assets/mono2stereo/encoder/custom.bin",
                        "nested-${modelBytes.size}".toByteArray(),
                    )
                    if (includeExtra) {
                        putEntry("assets/mono2stereo/extra/new.cpt2", "extra".toByteArray())
                    }
                    putEntry("assets/unrelated.txt", "ignore".toByteArray())
                }
            }

            val store = dev.njzy.purevideo.player.stereo.Mono2StereoModelStore
            val apk = java.io.File(root, "player.apk")
            writeApk(apk, "99.1.0", "model-v1".toByteArray())
            val target = java.io.File(root, "cache/mono2stereo")
            assertFalse(store.isModelDirUsable(target))
            assertEquals("99.1.0", store.readApkVersion(apk))
            assertTrue(store.prepareFromApk(apk, target))
            assertTrue(store.isModelDirUsable(target))
            assertEquals("99.1.0", store.readDirVersion(target))
            assertEquals("model-v1", java.io.File(target, "mono2stereo_sv_module.cpt").readText())
            assertEquals(
                "nested-8",
                java.io.File(target, "encoder/custom.bin").readText(),
            )
            assertFalse(java.io.File(target, "assets/unrelated.txt").exists())

            apk.delete()
            assertTrue("cached model remains usable without source APK", store.isModelDirUsable(target))
            assertFalse("missing APK cannot confirm a source snapshot", store.prepareFromApk(apk, target))
            assertTrue(store.isModelDirUsable(target))

            writeApk(apk, "100.0.0", "model-v2-long".toByteArray(), includeExtra = true)
            assertTrue(store.prepareFromApk(apk, target))
            assertEquals("100.0.0", store.readDirVersion(target))
            assertEquals("model-v2-long", java.io.File(target, "mono2stereo_sv_module.cpt").readText())
            assertEquals("extra", java.io.File(target, "extra/new.cpt2").readText())

            val noVersionApk = java.io.File(root, "no-version.apk")
            writeApk(noVersionApk, null, "model-v3".toByteArray())
            assertTrue(store.prepareFromApk(noVersionApk, target))
            assertNull(store.readDirVersion(target))
            assertEquals("model-v3", java.io.File(target, "mono2stereo_sv_module.cpt").readText())
            assertFalse(java.io.File(target, "extra/new.cpt2").exists())

            val emptyApk = java.io.File(root, "empty.apk")
            java.util.zip.ZipOutputStream(emptyApk.outputStream().buffered()).use { zip ->
                zip.putNextEntry(java.util.zip.ZipEntry("assets/mono2stereo/version.txt"))
                zip.write("1.0.0".toByteArray())
                zip.closeEntry()
            }
            assertFalse(store.prepareFromApk(emptyApk, target))
            assertEquals("model-v3", java.io.File(target, "mono2stereo_sv_module.cpt").readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun mono2StereoModelStoreRejectsUnsafeArchiveEntries() {
        val root = java.nio.file.Files.createTempDirectory("pv_model_store_safe_test").toFile()
        try {
            val apk = java.io.File(root, "unsafe.apk")
            java.util.zip.ZipOutputStream(apk.outputStream().buffered()).use { zip ->
                fun putEntry(name: String, bytes: ByteArray) {
                    zip.putNextEntry(java.util.zip.ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                putEntry("assets/mono2stereo/mono2stereo_sv_module.cpt", "config".toByteArray())
                putEntry("assets/mono2stereo/../escape.txt", "escape".toByteArray())
            }
            val store = dev.njzy.purevideo.player.stereo.Mono2StereoModelStore
            val target = java.io.File(root, "cache/mono2stereo")
            assertFalse(store.prepareFromApk(apk, target))
            assertFalse(store.isModelDirUsable(target))
            assertFalse(java.io.File(root, "cache/escape.txt").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun eyesSurfaceSizeScalesAbove1080pUpTo4kAndCaps8k() {
        // Invalid dimensions -> null (default SurfaceRenderTexture)
        assertNull(resolveEyesSurfaceSize(0, 0))
        assertNull(resolveEyesSurfaceSize(-3840, 2160))
        assertNull(resolveEyesSurfaceSize(15, 2160))
        assertNull(resolveEyesSurfaceSize(3840, 15))

        // 1080p and below (landscape & portrait) -> null (zero extra allocation)
        assertNull(resolveEyesSurfaceSize(1280, 720))
        assertNull(resolveEyesSurfaceSize(1920, 1080))
        assertNull(resolveEyesSurfaceSize(1080, 1920))
        assertNull(resolveEyesSurfaceSize(1920, 800))

        // 1440p -> native size
        assertEquals(VideoSurfaceSize(2560, 1440), resolveEyesSurfaceSize(2560, 1440))

        // 4K 16:9, 4K DCI, 4K 2.39:1 widescreen, portrait 4K -> native size
        assertEquals(VideoSurfaceSize(3840, 2160), resolveEyesSurfaceSize(3840, 2160))
        assertEquals(VideoSurfaceSize(4096, 2160), resolveEyesSurfaceSize(4096, 2160))
        assertEquals(VideoSurfaceSize(3840, 1600), resolveEyesSurfaceSize(3840, 1600))
        assertEquals(VideoSurfaceSize(2160, 3840), resolveEyesSurfaceSize(2160, 3840))

        // 8K (16:9, DCI, 2.40:1, portrait) -> proportionally capped to 4K bounds & even-aligned
        assertEquals(VideoSurfaceSize(3840, 2160), resolveEyesSurfaceSize(7680, 4320))
        assertEquals(VideoSurfaceSize(4096, 2160), resolveEyesSurfaceSize(8192, 4320))
        val scope8k = resolveEyesSurfaceSize(7680, 3200)!!
        assertEquals(4096, scope8k.width)
        assertEquals(1706, scope8k.height)
        assertEquals(0, scope8k.width % 2)
        assertEquals(0, scope8k.height % 2)
        assertEquals(VideoSurfaceSize(2160, 3840), resolveEyesSurfaceSize(4320, 7680))

        // Odd >1080p dimensions -> even-aligned and >= 16
        val odd4k = resolveEyesSurfaceSize(3841, 1601)!!
        assertEquals(VideoSurfaceSize(3840, 1600), odd4k)
        val extremeThin = resolveEyesSurfaceSize(10000, 16)!!
        assertEquals(4096, extremeThin.width)
        assertEquals(16, extremeThin.height)
    }

    @Test
    fun codecSdrVideoFormatPolicyRespectsPassthroughForDvProfile5() {
        fun eval(
            mode: ColorMappingMode,
            isInputHdrOrDv: Boolean,
            inputHintIsHdr: Boolean,
            isDv: Boolean,
            isDvProfile5: Boolean,
        ): Boolean =
            shouldRequestCodecSdrForVideoFormat(
                requestCodecSdrToneMap =
                    shouldRequestCodecSdrToneMap(
                        mode = mode,
                        isNativeSurface = false,
                        isMvc3d = false,
                    ),
                isPassthroughMode = mode == ColorMappingMode.PASSTHROUGH,
                isInputHdrOrDv = isInputHdrOrDv,
                inputHintIsHdr = inputHintIsHdr,
                isDv = isDv,
                isDvProfile5 = isDvProfile5,
            )

        // PASSTHROUGH: NEVER force COLOR_TRANSFER_SDR_VIDEO for DV P5, DV P8.1, HDR10, or SDR
        assertFalse(
            "DV P5 in PASSTHROUGH must not request codec SDR tone-map",
            eval(ColorMappingMode.PASSTHROUGH, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = true, isDvProfile5 = true),
        )
        assertFalse(
            "DV P5 in PASSTHROUGH without hint must not request codec SDR tone-map",
            eval(ColorMappingMode.PASSTHROUGH, isInputHdrOrDv = true, inputHintIsHdr = false, isDv = true, isDvProfile5 = true),
        )
        assertFalse(
            "DV P8.1 in PASSTHROUGH must not request codec SDR tone-map",
            eval(ColorMappingMode.PASSTHROUGH, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = true, isDvProfile5 = false),
        )
        assertFalse(
            "HDR10 in PASSTHROUGH must not request codec SDR tone-map",
            eval(ColorMappingMode.PASSTHROUGH, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = false, isDvProfile5 = false),
        )
        assertFalse(
            "SDR in PASSTHROUGH must not request codec SDR tone-map",
            eval(ColorMappingMode.PASSTHROUGH, isInputHdrOrDv = false, inputHintIsHdr = false, isDv = false, isDvProfile5 = false),
        )
        assertFalse(
            "isPassthroughMode=true overrides even requestCodecSdrToneMap=true",
            shouldRequestCodecSdrForVideoFormat(
                requestCodecSdrToneMap = true,
                isPassthroughMode = true,
                isInputHdrOrDv = true,
                inputHintIsHdr = true,
                isDv = true,
                isDvProfile5 = true,
            ),
        )

        // AUTO: request hardware SDR tone-map for DV P5, DV P8.1, HDR10 (and hint-only HDR), never SDR
        assertTrue(
            eval(ColorMappingMode.AUTO, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = true, isDvProfile5 = true),
        )
        assertTrue(
            eval(ColorMappingMode.AUTO, isInputHdrOrDv = true, inputHintIsHdr = false, isDv = true, isDvProfile5 = false),
        )
        assertTrue(
            eval(ColorMappingMode.AUTO, isInputHdrOrDv = true, inputHintIsHdr = false, isDv = false, isDvProfile5 = false),
        )
        assertTrue(
            eval(ColorMappingMode.AUTO, isInputHdrOrDv = false, inputHintIsHdr = true, isDv = false, isDvProfile5 = false),
        )
        assertFalse(
            eval(ColorMappingMode.AUTO, isInputHdrOrDv = false, inputHintIsHdr = false, isDv = false, isDvProfile5 = false),
        )

        // FILMIC (BT.2390): keep DV P5 non-passthrough SDR fallback, leave DV P8.1 / HDR10 / SDR unmapped by codec
        assertTrue(
            "DV P5 in FILMIC keeps hardware SDR compatibility fallback",
            eval(ColorMappingMode.FILMIC, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = true, isDvProfile5 = true),
        )
        assertFalse(
            eval(ColorMappingMode.FILMIC, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = true, isDvProfile5 = false),
        )
        assertFalse(
            eval(ColorMappingMode.FILMIC, isInputHdrOrDv = true, inputHintIsHdr = true, isDv = false, isDvProfile5 = false),
        )
        assertFalse(
            eval(ColorMappingMode.FILMIC, isInputHdrOrDv = false, inputHintIsHdr = false, isDv = false, isDvProfile5 = false),
        )
    }

    @Test
    fun mediaRedirectAllowsHttpsToHttpReadOnlyAndStripsCredentialsWhileApiStaysStrict() {
        fun executeChain(
            allowDowngrade: Boolean,
            initialMethod: String,
            location: String,
        ): okhttp3.Request {
            val seen = mutableListOf<okhttp3.Request>()
            val interceptor = dev.njzy.purevideo.core.source.createRedirectInterceptor(allowDowngrade)
            val initialReq =
                okhttp3.Request.Builder()
                    .url("https://emby.example.com:8920/emby/Videos/1/stream")
                    .method(
                        initialMethod,
                        if (initialMethod == "POST") okhttp3.RequestBody.create(null, ByteArray(0)) else null,
                    )
                    .header("User-Agent", "Infuse-Direct/8.1")
                    .header("Cookie", "sid=secret")
                    .header("Authorization", "Bearer tok")
                    .header("X-Emby-Token", "emby_tok")
                    .header("X-Emby-Authorization", "MediaBrowser Token=\"emby_tok\"")
                    .build()
            val chain =
                object : okhttp3.Interceptor.Chain {
                    private var hop = 0
                    override fun request(): okhttp3.Request = initialReq
                    override fun proceed(request: okhttp3.Request): okhttp3.Response {
                        seen += request
                        val code = if (hop++ == 0) 302 else 200
                        val b =
                            okhttp3.Response.Builder()
                                .request(request)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(code)
                                .message(if (code == 302) "Found" else "OK")
                                .body(okhttp3.ResponseBody.create(null, ByteArray(0)))
                        if (code == 302) b.header("Location", location)
                        return b.build()
                    }
                    override fun connection(): okhttp3.Connection? = null
                    override fun call(): okhttp3.Call = error("unused")
                    override fun connectTimeoutMillis(): Int = 1000
                    override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun readTimeoutMillis(): Int = 1000
                    override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                    override fun writeTimeoutMillis(): Int = 1000
                    override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                }
            interceptor.intercept(chain).close()
            return seen.last()
        }

        // 1. Strict API redirect interceptor STILL rejects HTTPS -> HTTP downgrade
        try {
            executeChain(false, "GET", "http://cdn.example.net:8080/movie.mkv")
            fail("Strict API redirect interceptor must reject HTTPS->HTTP downgrade")
        } catch (_: java.io.IOException) {
            // expected
        }

        // 2. Media redirect interceptor permits GET & HEAD HTTPS -> HTTP, preserves query tokens, and strips ALL auth headers
        val signedHttpUrl = "http://cdn.example.net:8080/movie.mkv?token=cdn_sig&sign=abc123"
        for (method in listOf("GET", "HEAD")) {
            val hopped = executeChain(true, method, signedHttpUrl)
            assertEquals(signedHttpUrl, hopped.url.toString())
            assertEquals("Infuse-Direct/8.1", hopped.header("User-Agent"))
            assertNull(hopped.header("Cookie"))
            assertNull(hopped.header("Authorization"))
            assertNull(hopped.header("X-Emby-Token"))
            assertNull(hopped.header("X-Emby-Authorization"))
        }

        // 3. Same-host HTTPS -> HTTP downgrade STILL strips ALL auth headers (protocol differs)
        val sameHostDowngrade = executeChain(true, "GET", "http://emby.example.com:8920/stream.mkv")
        assertEquals("http://emby.example.com:8920/stream.mkv", sameHostDowngrade.url.toString())
        assertEquals("Infuse-Direct/8.1", sameHostDowngrade.header("User-Agent"))
        assertNull(sameHostDowngrade.header("X-Emby-Token"))
        assertNull(sameHostDowngrade.header("X-Emby-Authorization"))

        // 4. Non-read-only POST downgrade remains strictly blocked; media GET with user:pass@ strips userinfo into hop-scoped Basic Auth (and clears on next hop)
        try {
            executeChain(true, "POST", "http://cdn.example.net:8080/movie.mkv")
            fail("POST HTTPS->HTTP downgrade must be rejected")
        } catch (_: java.io.IOException) {
            // expected
        }
        try {
            executeChain(false, "GET", "https://user:pass@cdn.example.net:8080/movie.mkv")
            fail("Strict API redirect interceptor must still reject embedded user:pass@")
        } catch (_: java.io.IOException) {
            // expected
        }
        val userInfoHop =
            executeChain(true, "GET", "http://alice:p%40ss@alist.example.net:5244/d/movie.mkv?sign=xyz")
        assertEquals("http://alist.example.net:5244/d/movie.mkv?sign=xyz", userInfoHop.url.toString())
        assertEquals("Infuse-Direct/8.1", userInfoHop.header("User-Agent"))
        assertEquals(
            okhttp3.Credentials.basic("alice", "p@ss", Charsets.UTF_8),
            userInfoHop.header("Authorization"),
        )
        assertNull(userInfoHop.header("Cookie"))
        assertNull(userInfoHop.header("X-Emby-Token"))
        assertNull(userInfoHop.header("X-Emby-Authorization"))

        // Multi-hop: Emby -> user:pass@alist -> final CDN must strip alist Basic Auth on hop 2
        val multiSeen = mutableListOf<okhttp3.Request>()
        val multiInterceptor = dev.njzy.purevideo.core.source.createRedirectInterceptor(true)
        val multiInit =
            okhttp3.Request.Builder()
                .url("https://emby.example.com:8920/emby/Videos/1/stream")
                .header("User-Agent", "Infuse-Direct/8.1")
                .header("X-Emby-Token", "emby_tok")
                .build()
        val multiChain =
            object : okhttp3.Interceptor.Chain {
                private var hop = 0
                override fun request(): okhttp3.Request = multiInit
                override fun proceed(request: okhttp3.Request): okhttp3.Response {
                    multiSeen += request
                    val h = hop++
                    val code = if (h < 2) 302 else 200
                    val b =
                        okhttp3.Response.Builder()
                            .request(request)
                            .protocol(okhttp3.Protocol.HTTP_1_1)
                            .code(code)
                            .message(if (code == 302) "Found" else "OK")
                            .body(okhttp3.ResponseBody.create(null, ByteArray(0)))
                    if (h == 0) b.header("Location", "http://alice:secret@alist.example.net:5244/d/m.mkv")
                    if (h == 1) b.header("Location", "http://cdn2.example.net/blob.mkv?token=t1")
                    return b.build()
                }
                override fun connection(): okhttp3.Connection? = null
                override fun call(): okhttp3.Call = error("unused")
                override fun connectTimeoutMillis(): Int = 1000
                override fun withConnectTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                override fun readTimeoutMillis(): Int = 1000
                override fun withReadTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
                override fun writeTimeoutMillis(): Int = 1000
                override fun withWriteTimeout(timeout: Int, unit: java.util.concurrent.TimeUnit) = this
            }
        multiInterceptor.intercept(multiChain).close()
        assertEquals(3, multiSeen.size)
        assertEquals(
            okhttp3.Credentials.basic("alice", "secret", Charsets.UTF_8),
            multiSeen[1].header("Authorization"),
        )
        assertNull(multiSeen[1].header("X-Emby-Token"))
        assertEquals("http://cdn2.example.net/blob.mkv?token=t1", multiSeen[2].url.toString())
        assertNull(multiSeen[2].header("Authorization"))
        assertNull(multiSeen[2].header("X-Emby-Token"))

        // Direct sanitizeMediaUrl helper strips userinfo and preserves query tokens
        val sanitized =
            dev.njzy.purevideo.core.source.sanitizeMediaUrl("http://u1:pw%231@192.168.1.9:5244/d/a.mkv?sign=ok")
        assertEquals("http://192.168.1.9:5244/d/a.mkv?sign=ok", sanitized.url.toString())
        assertEquals(okhttp3.Credentials.basic("u1", "pw#1", Charsets.UTF_8), sanitized.basicAuthHeader)

        // 5. HTTPS Emby -> HTTP STRM direct URL strips auth headers via SourceInstance.headersForUrl
        val httpsEmby =
            SourceInstance(
                kind = Kind.EMBY,
                name = "PublicEmby",
                root = "https://emby.example.com:8920",
                user = "alice",
                secret = "secret_tok",
                accountScope = "uid1",
                id = "dev-1",
                identityMode = ClientIdentityMode.COMPAT.id,
                compatPresetId = "infuse",
            )
        val httpDirectHeaders = httpsEmby.headersForUrl(safe("http://115cdn.example.net:8080/video.mkv"), "1.0.48")
        assertEquals(mapOf("User-Agent" to "Infuse-Direct/8.1"), httpDirectHeaders)
        val sameHostHttpHeaders = httpsEmby.headersForUrl(safe("http://emby.example.com:8920/video.mkv"), "1.0.48")
        assertEquals(mapOf("User-Agent" to "Infuse-Direct/8.1"), sameHostHttpHeaders)
    }

    @Test
    fun `bili detail comments sheet sizing adapts cleanly to window bounds`() {
        // Default 1280x720 browse window floats comfortably inside viewport bounds
        assertEquals(640f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetWidthDp(1280f), 0.01f)
        assertEquals(518.4f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetContentHeightDp(720f), 0.01f)
        // Larger window clamps width & content height so spatial sheet never sprawls
        assertEquals(640f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetWidthDp(1600f), 0.01f)
        assertEquals(520f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetContentHeightDp(900f), 0.01f)
        // Compact/narrow window respects comfortable minimum floor without overflow
        assertEquals(512f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetWidthDp(600f), 0.01f)
        assertEquals(460f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetWidthDp(480f), 0.01f)
        assertEquals(360f, dev.njzy.purevideo.ui.resolveBiliCommentsSheetContentHeightDp(480f), 0.01f)
    }

    @Test
    fun spatialPullToRefreshOrbPhysicsRubberBandScaleAndZDepth() {
        // Rubber-band content wall displacement: monotonic, capped at 34dp, safe on invalid inputs
        assertEquals(0f, computePullRubberBandOffsetDp(0f, 128f), 1e-5f)
        assertEquals(0f, computePullRubberBandOffsetDp(-20f, 128f), 1e-5f)
        assertEquals(0f, computePullRubberBandOffsetDp(Float.NaN, 128f), 1e-5f)
        val midOffset = computePullRubberBandOffsetDp(64f, 128f, maxOffsetDp = 34f)
        val maxOffset = computePullRubberBandOffsetDp(128f, 128f, maxOffsetDp = 34f)
        val overOffset = computePullRubberBandOffsetDp(300f, 128f, maxOffsetDp = 34f)
        assertTrue("Mid rubber-band offset should yield faster than linear half ($midOffset)", midOffset > 17f && midOffset < 26f)
        assertEquals(34f, maxOffset, 0.01f)
        assertEquals(34f, overOffset, 0.01f)

        // Subtle content depth-retreat scale: 1.000 -> 0.990
        assertEquals(1f, computePullContentRetreatScale(0f), 1e-5f)
        assertEquals(1f, computePullContentRetreatScale(Float.NaN), 1e-5f)
        assertEquals(0.990f, computePullContentRetreatScale(1f), 1e-5f)
        val midScale = computePullContentRetreatScale(0.5f)
        assertTrue("Mid retreat scale should stay in (0.990, 1.000), got $midScale", midScale in 0.990f..0.999f)

        // Stereoscopic +Z orb emergence: 0 -> +28dp pulling, steady +24dp while refreshing
        assertEquals(0f, computePullOrbZOffsetDp(0f, isRefreshing = false), 1e-5f)
        assertEquals(0f, computePullOrbZOffsetDp(Float.NaN, isRefreshing = false), 1e-5f)
        assertEquals(28f, computePullOrbZOffsetDp(1f, isRefreshing = false), 1e-4f)
        assertEquals(24f, computePullOrbZOffsetDp(0f, isRefreshing = true), 1e-4f)
        assertEquals(24f, computePullOrbZOffsetDp(0.5f, isRefreshing = true), 1e-4f)

        // Continuous physical icon rotation
        assertEquals(0f, computePullOrbIconRotationDeg(0f, 82f), 1e-5f)
        assertEquals(0f, computePullOrbIconRotationDeg(Float.NaN, 82f), 1e-5f)
        assertEquals(210f, computePullOrbIconRotationDeg(82f, 82f), 0.01f)
        assertTrue(computePullOrbIconRotationDeg(123f, 82f) > 210f)
    }

    @Test
    fun biliPgcIndexConditionParsingParamBuildingAndMultiFilterCodec() {
        val movieCondJson =
            JSONObject(
                """{
                    "order": [
                        {"field": "2", "name": "播放数量", "sort": "0,1"},
                        {"field": "0", "name": "更新时间", "sort": "0,1"},
                        {"field": "4", "name": "最高评分", "sort": "0"}
                    ],
                    "filter": [
                        {"field": "area", "name": "地区", "values": [{"keyword": "-1", "name": "全部"}, {"keyword": "1", "name": "中国大陆"}, {"keyword": "3", "name": "美国"}]},
                        {"field": "style_id", "name": "风格", "values": [{"keyword": "-1", "name": "全部"}, {"keyword": "10050", "name": "剧情"}]},
                        {"field": "release_date", "name": "年份", "values": [{"keyword": "-1", "name": "全部"}, {"keyword": "[2025-01-01 00:00:00,2026-01-01 00:00:00)", "name": "2025"}]},
                        {"field": "season_status", "name": "付费", "values": [{"keyword": "-1", "name": "全部"}, {"keyword": "1", "name": "免费"}, {"keyword": "4,6", "name": "大会员"}]}
                    ]
                }"""
            )
        val movieCond = parseBiliPgcIndexCondition(movieCondJson, seasonType = 2)
        assertEquals(3, movieCond.orders.size)
        assertEquals(4, movieCond.filters.size)
        assertEquals("2", resolveDefaultPgcIndexOrder(2, movieCond))
        assertEquals("3", resolveDefaultPgcIndexOrder(1, null))
        assertEquals("3", resolveDefaultPgcIndexOrder(4, null))
        assertEquals("2", resolveDefaultPgcIndexOrder(2, null))
        assertEquals("2", resolveDefaultPgcIndexOrder(3, null))
        assertEquals("2", resolveDefaultPgcIndexOrder(5, null))

        // Option labels turn "-1"/"全部" into dimension-qualified titles ("全部地区", "全部年份", etc.)
        assertEquals("全部地区", formatPgcIndexOptionLabel("地区", BiliPgcIndexFilterValue("-1", "全部")))
        assertEquals("中国大陆", formatPgcIndexOptionLabel("地区", BiliPgcIndexFilterValue("1", "中国大陆")))

        // <=5 dimensions keep all rows primary with zero overflow
        val (moviePrimary, movieExtra) = partitionPgcIndexFilterGroups(movieCond.filters)
        assertEquals(4, moviePrimary.size)
        assertTrue(movieExtra.isEmpty())

        // >5 dimensions (e.g. Bangumi 9 dims) prioritize 4 core dimensions & fold the rest into extra
        val bangumiGroups =
            listOf(
                BiliPgcIndexFilterGroup("season_version", "类型", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("spoken_language_type", "配音", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("area", "地区", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("is_finish", "状态", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("copyright", "版权", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("season_status", "付费", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("season_month", "季度", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("year", "年份", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
                BiliPgcIndexFilterGroup("style_id", "风格", listOf(BiliPgcIndexFilterValue("-1", "全部"))),
            )
        val (bgmPrimary, bgmExtra) = partitionPgcIndexFilterGroups(bangumiGroups)
        assertEquals(listOf("area", "style_id", "year", "season_status"), bgmPrimary.map { it.field })
        assertEquals(5, bgmExtra.size)

        // Multi-condition encode / decode round-trip including bracket/space release_date & reset
        val sel =
            BiliPgcIndexSelection(
                order = "4",
                filters =
                    mapOf(
                        "area" to "1",
                        "release_date" to "[2025-01-01 00:00:00,2026-01-01 00:00:00)",
                        "style_id" to "-1",
                    ),
            )
        assertEquals(3, countActivePgcIndexFilters(sel, 2, movieCond))
        val encoded = encodePgcIndexFilterId(sel, 2, movieCond)
        assertTrue(encoded.isNotBlank())
        val decoded = decodePgcIndexFilterId(encoded, 2, movieCond)
        assertEquals("4", decoded.order)
        assertEquals("1", decoded.filters["area"])
        assertEquals("[2025-01-01 00:00:00,2026-01-01 00:00:00)", decoded.filters["release_date"])
        assertNull(decoded.filters["style_id"])

        // Default selection encodes to empty string (clean reset state)
        val defaultSel = decodePgcIndexFilterId("", 2, movieCond)
        assertEquals("2", defaultSel.order)
        assertTrue(defaultSel.filters.isEmpty())
        assertEquals(0, countActivePgcIndexFilters(defaultSel, 2, movieCond))
        assertEquals("", encodePgcIndexFilterId(defaultSel, 2, movieCond))

        // Query param map + OkHttp url() percent-encoding for release_date range
        val params = buildBiliPgcIndexResultParams(2, page = 2, selection = decoded, condition = movieCond, pageSize = 20)
        assertEquals(2, params["st"])
        assertEquals(2, params["season_type"])
        assertEquals("4", params["order"])
        assertEquals("1", params["area"])
        assertEquals("-1", params["style_id"])
        assertEquals("[2025-01-01 00:00:00,2026-01-01 00:00:00)", params["release_date"])
        assertEquals("-1", params["season_status"])
        assertEquals(2, params["page"])
        val fullUrl = url("https://api.bilibili.com/pgc/season/index/result", *params.toList().toTypedArray())
        assertTrue("Encoded URL must safely encode release_date brackets/spaces: $fullUrl", "%5B2025-01-01" in fullUrl)
        assertTrue("Encoded URL must carry order=4: $fullUrl", "order=4" in fullUrl)
    }

    @Test
    fun biliStarIconsAndDetailDescriptionNormalization() {
        // Task 5: Star & Coin outline/filled icons exist distinctly and zone mappings route fav/bookmark to StarOutline
        assertTrue(BiliSpatialIcons.StarOutline !== BiliSpatialIcons.StarFilled)
        assertTrue(BiliSpatialIcons.Coin !== BiliSpatialIcons.CoinFilled)
        assertEquals(BiliSpatialIcons.StarOutline, BiliSpatialIcons.iconForZone("fav"))
        assertEquals(BiliSpatialIcons.StarOutline, BiliSpatialIcons.iconForZone("bookmark"))

        // Task 6: Empty, whitespace, and Bilibili "-" placeholder collapse cleanly to ""
        assertEquals("", normalizeVideoDescription(null))
        assertEquals("", normalizeVideoDescription(""))
        assertEquals("", normalizeVideoDescription("   \n\t  "))
        assertEquals("", normalizeVideoDescription("-"))
        assertEquals("", normalizeVideoDescription("  - \r\n "))
        assertEquals("第一行\n第二行", normalizeVideoDescription("  第一行\r\n第二行  "))
        assertEquals("- 开头说明", normalizeVideoDescription(" - 开头说明 "))
    }

    @Test
    fun embyLibraryDisplayPrefCodecOrderingHidingNewViewsAndReset() {
        val rawViews =
            listOf(
                NavigationNode("v_mov", "电影", "movies"),
                NavigationNode("v_tv", "剧集", "tvshows"),
                NavigationNode("v_anime", "动漫", "tvshows"),
                NavigationNode("v_doc", "纪录片", "movies"),
                NavigationNode("v_box", "合集", "boxsets"),
            )

        // Default & malformed JSON tolerance
        assertEquals(EmbyLibraryDisplayPref(), parseEmbyLibraryDisplayPref(""))
        assertEquals(EmbyLibraryDisplayPref(), parseEmbyLibraryDisplayPref("not-json"))
        assertEquals(EmbyLibraryDisplayPref(), parseEmbyLibraryDisplayPref("[]"))
        assertEquals("", encodeEmbyLibraryDisplayPref(EmbyLibraryDisplayPref()))

        // Custom order + hidden libraries + round-trip JSON codec
        val customPref =
            EmbyLibraryDisplayPref(
                order = listOf("v_anime", "v_mov", "v_tv", "v_doc", "v_box", "v_anime", "  "),
                hiddenIds = setOf("v_box", "v_doc", " "),
            )
        val encoded = encodeEmbyLibraryDisplayPref(customPref)
        assertTrue(encoded.isNotBlank())
        val decoded = parseEmbyLibraryDisplayPref(encoded)
        assertEquals(listOf("v_anime", "v_mov", "v_tv", "v_doc", "v_box"), decoded.order)
        assertEquals(setOf("v_box", "v_doc"), decoded.hiddenIds)

        // Management list keeps ALL libraries in custom order; server-added new library auto-appends at tail
        val rawWithNewServerView = rawViews + NavigationNode("v_4k", "4K 精选", "movies")
        val managed = orderEmbyViewsForManagement(rawWithNewServerView, decoded)
        assertEquals(
            listOf("v_anime", "v_mov", "v_tv", "v_doc", "v_box", "v_4k"),
            managed.map { it.id },
        )

        // Visible list applies custom order, filters hidden IDs, and keeps new server views visible at tail
        val visible = applyEmbyViewPreferences(rawWithNewServerView, decoded)
        assertEquals(listOf("v_anime", "v_mov", "v_tv", "v_4k"), visible.map { it.id })

        // Hiding every library leaves TopNavBar safely retaining 首页 & 收藏
        val hideAllPref = EmbyLibraryDisplayPref(hiddenIds = rawViews.map { it.id }.toSet())
        val visibleWhenAllHidden = applyEmbyViewPreferences(rawViews, hideAllPref)
        assertTrue(visibleWhenAllHidden.isEmpty())
        val embySrc = SourceInstance(Kind.EMBY, "HomeEmby", "http://emby.local:8096", id = "e1")
        val navTabsWhenAllHidden = dev.njzy.purevideo.ui.buildAllBrowseNavTabs(embySrc, visibleWhenAllHidden)
        assertEquals(listOf("home", "fav"), navTabsWhenAllHidden.map { it.id })

        // Resetting to default restores exact server view order and shows every view
        val resetPref = EmbyLibraryDisplayPref()
        assertTrue(resetPref.isDefault)
        assertEquals(rawViews, applyEmbyViewPreferences(rawViews, resetPref))
    }

    @Test
    fun biliDualWingsPersistenceAndLiveCompatibilityWorkCleanly() {
        // Legacy JSON without biliDualWings defaults safely to false
        val legacy = parseGlobalCinemaPrefsJson("""{"size":34,"biliDm":true}""")!!
        assertFalse(legacy.biliDualWings)
        val nullField = parseGlobalCinemaPrefsJson("""{"biliDualWings":null}""")!!
        assertFalse(nullField.biliDualWings)

        // Round-trip persistence when enabled on Bilibili, isolated from non-Bilibili sources
        val savedFromBili = extractGlobalCinemaPrefs(Prefs(biliDualWings = true), isBili = true)
        assertTrue(savedFromBili.biliDualWings)
        val gson = com.google.gson.Gson()
        val parsed = parseGlobalCinemaPrefsJson(gson.toJson(savedFromBili), gson)!!
        assertTrue(parsed.biliDualWings)

        // Applying onto Bilibili restores true; applying onto Emby/Local keeps false
        val biliApplied = applyGlobalCinemaPrefs(Prefs(), parsed, isBili = true)
        assertTrue(biliApplied.biliDualWings)
        val embyApplied = applyGlobalCinemaPrefs(Prefs(), parsed, isBili = false)
        assertFalse(embyApplied.biliDualWings)

        // Editing prefs inside Emby preserves prior Bilibili biliDualWings flag
        val savedFromEmby =
            extractGlobalCinemaPrefs(
                p = embyApplied.copy(envDim = 0.5f),
                isBili = false,
                previousBiliDualWings = parsed.biliDualWings,
            )
        assertTrue(savedFromEmby.biliDualWings)

        // Auto-open applies strictly to Bilibili VOD (never Bilibili Live, never Emby)
        assertTrue(shouldAutoOpenBiliDualWings(isBili = true, isLive = false, biliDualWingsPref = true))
        assertFalse(shouldAutoOpenBiliDualWings(isBili = true, isLive = true, biliDualWingsPref = true))
        assertFalse(shouldAutoOpenBiliDualWings(isBili = false, isLive = false, biliDualWingsPref = true))
        assertFalse(shouldAutoOpenBiliDualWings(isBili = true, isLive = false, biliDualWingsPref = false))

        // Single bottom-left toggle opens Left=详情 + Right=评论 & persists true; toggling again closes both & persists false
        assertEquals(Triple("详情", "评论", true), resolveBiliDualWingsToggle("", ""))
        assertEquals(Triple("详情", "评论", true), resolveBiliDualWingsToggle("", "银幕"))
        assertEquals(Triple("详情", "评论", true), resolveBiliDualWingsToggle("弹幕流", ""))
        assertEquals(Triple("", "", false), resolveBiliDualWingsToggle("详情", "评论"))
        assertEquals(Triple("", "", false), resolveBiliDualWingsToggle("弹幕流", "银幕"))

        // Manual wing close clears persistence only once both wings are dismissed
        assertFalse(shouldClearBiliDualWingsOnWingClose("详情", ""))
        assertFalse(shouldClearBiliDualWingsOnWingClose("", "评论"))
        assertTrue(shouldClearBiliDualWingsOnWingClose("", ""))
    }

    @Test
    fun persistentBiliDualWingsAllowsBottomBarAutoFadeAndScreenTapControlsToggle() {
        // 1. Persistent Bilibili VOD Dual Wings (Left detail/danmaku + Right comments + pref ON)
        assertTrue(
            dev.njzy.purevideo.ui.isPersistentBiliDualWingsActive(
                isBili = true,
                isLive = false,
                biliDualWingsPref = true,
                panel = "评论",
                leftPanel = "详情",
            )
        )
        assertTrue(
            dev.njzy.purevideo.ui.isPersistentBiliDualWingsActive(
                isBili = true,
                isLive = false,
                biliDualWingsPref = true,
                panel = "评论",
                leftPanel = "弹幕流",
            )
        )
        // Technical right settings drawer or Live or non-Bili is NOT passive persistent dual wings
        assertFalse(
            dev.njzy.purevideo.ui.isPersistentBiliDualWingsActive(
                isBili = true,
                isLive = false,
                biliDualWingsPref = true,
                panel = "银幕",
                leftPanel = "详情",
            )
        )
        assertFalse(
            dev.njzy.purevideo.ui.isPersistentBiliDualWingsActive(
                isBili = true,
                isLive = true,
                biliDualWingsPref = true,
                panel = "评论",
                leftPanel = "弹幕流",
            )
        )
        assertFalse(
            dev.njzy.purevideo.ui.isPersistentBiliDualWingsActive(
                isBili = false,
                isLive = false,
                biliDualWingsPref = true,
                panel = "评论",
                leftPanel = "详情",
            )
        )

        // 2. Blocking drawer resolver: persistent dual wings do NOT block auto-fade or CaptionBar hide
        assertFalse(
            dev.njzy.purevideo.ui.hasBlockingPlayerDrawer(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = true,
            )
        )
        assertFalse(
            resolvePlayerCaptionBarVisible(
                visible = true,
                barIdle = true,
                locked = false,
                panel = "评论",
                leftPanel = "详情",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
                persistentBiliDualWings = true,
            )
        )
        // Technical settings drawer blocks auto-fade and keeps CaptionBar pinned
        assertTrue(
            dev.njzy.purevideo.ui.hasBlockingPlayerDrawer(
                panel = "银幕",
                leftPanel = "详情",
                persistentBiliDualWings = false,
            )
        )
        assertTrue(
            resolvePlayerCaptionBarVisible(
                visible = false,
                barIdle = true,
                locked = false,
                panel = "银幕",
                leftPanel = "详情",
                hasBottomPopoverOpen = false,
                hasError = false,
                autoNextCountdownSec = 0,
                persistentBiliDualWings = false,
            )
        )
        // Non-persistent single left 详情 or 选集 wing blocks auto-fade until dismissed
        assertTrue(
            dev.njzy.purevideo.ui.hasBlockingPlayerDrawer(
                panel = "",
                leftPanel = "详情",
                persistentBiliDualWings = false,
            )
        )
        assertTrue(
            dev.njzy.purevideo.ui.hasBlockingPlayerDrawer(
                panel = "",
                leftPanel = "选集",
                persistentBiliDualWings = false,
            )
        )
        // Passive 弹幕流 alone never blocks auto-fade
        assertFalse(
            dev.njzy.purevideo.ui.hasBlockingPlayerDrawer(
                panel = "",
                leftPanel = "弹幕流",
                persistentBiliDualWings = false,
            )
        )

        // 3. Screen tap resolution:
        // Persistent dual wings -> toggle controls visibility while leaving BOTH wings open
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.HIDE_CONTROLS,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = true,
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
                persistentBiliDualWings = true,
                locked = false,
                visible = false,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.WAKE_IDLE_CONTROLS,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "评论",
                leftPanel = "详情",
                persistentBiliDualWings = true,
                locked = false,
                visible = true,
                barIdle = true,
                elapsedSinceLastTouchMs = 6_000L,
            ),
        )
        // Technical settings drawer -> tap closes right drawer first
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.CLOSE_RIGHT_PANEL,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "银幕",
                leftPanel = "详情",
                persistentBiliDualWings = false,
                locked = false,
                visible = true,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        // Non-persistent single left 详情 or 选集 -> tap closes left wing cleanly (never gets stuck)
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.CLOSE_LEFT_WING,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "",
                leftPanel = "详情",
                persistentBiliDualWings = false,
                locked = false,
                visible = true,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.CLOSE_LEFT_WING,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "",
                leftPanel = "选集",
                persistentBiliDualWings = false,
                locked = false,
                visible = true,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )
        // Locked controls -> tap wakes unlock capsule only
        assertEquals(
            dev.njzy.purevideo.ui.PlayerScreenTapAction.TOUCH_LOCKED,
            dev.njzy.purevideo.ui.resolvePlayerScreenTapAction(
                panel = "",
                leftPanel = "",
                persistentBiliDualWings = false,
                locked = true,
                visible = false,
                barIdle = false,
                elapsedSinceLastTouchMs = 1_000L,
            ),
        )

        // 4. Locking controls clears BOTH side wings temporarily without losing persisted biliDualWings
        val lockWithDualWings = dev.njzy.purevideo.ui.resolvePlayerLockTransition(biliDualWingsPref = true)
        assertTrue(lockWithDualWings.locked)
        assertEquals("", lockWithDualWings.nextPanel)
        assertEquals("", lockWithDualWings.nextLeftPanel)
        assertTrue(lockWithDualWings.preservedBiliDualWingsPref)

        val lockWithoutDualWings = dev.njzy.purevideo.ui.resolvePlayerLockTransition(biliDualWingsPref = false)
        assertTrue(lockWithoutDualWings.locked)
        assertEquals("", lockWithoutDualWings.nextPanel)
        assertEquals("", lockWithoutDualWings.nextLeftPanel)
        assertFalse(lockWithoutDualWings.preservedBiliDualWingsPref)
    }

    @Test
    fun dirtyEmbyHomeTrackerIsolatesSourcesAndRetainsDirtyFlagAcrossSubPages() {
        val tracker = dev.njzy.purevideo.ui.DirtyEmbyHomeTracker()
        tracker.markDirty("emby-a")
        tracker.markDirty("emby-b")
        assertTrue(tracker.isDirty("emby-a"))
        assertTrue(tracker.isDirty("emby-b"))

        // Closing Library Manager while inside a sub-page ("v_movies") or Detail view MUST NOT consume dirty flag
        assertFalse(tracker.consumeIfAtHome("emby-a", isMediaServer = true, nodeId = "v_movies", isDetail = false))
        assertFalse(tracker.consumeIfAtHome("emby-a", isMediaServer = true, nodeId = "home", isDetail = true))
        assertTrue("emby-a must stay dirty until returning to Home root", tracker.isDirty("emby-a"))

        // Non-media-server source never consumes or clears media server dirty flags
        assertFalse(tracker.consumeIfAtHome("public", isMediaServer = false, nodeId = "home", isDetail = false))
        assertTrue(tracker.isDirty("emby-a"))
        assertTrue(tracker.isDirty("emby-b"))

        // Returning to emby-a Home root consumes ONLY emby-a (emby-b remains isolated & dirty)
        assertTrue(tracker.consumeIfAtHome("emby-a", isMediaServer = true, nodeId = "home", isDetail = false))
        assertFalse(tracker.isDirty("emby-a"))
        assertFalse(tracker.consumeIfAtHome("emby-a", isMediaServer = true, nodeId = "home", isDetail = false))
        assertTrue("emby-b must remain dirty independently", tracker.isDirty("emby-b"))

        // Switching to emby-b Home consumes emby-b cleanly
        assertTrue(tracker.consumeIfAtHome("emby-b", isMediaServer = true, nodeId = "home", isDetail = false))
        assertFalse(tracker.isDirty("emby-b"))

        // Clearing on remove/update works
        tracker.markDirty("emby-c")
        tracker.clear("emby-c")
        assertFalse(tracker.isDirty("emby-c"))
    }

    @Test
    fun browseLeftRailAugmentHeightAndDualWindowRightOffsetAdaptCleanly() {
        // Invalid / non-positive heights fall back safely to 580dp
        assertEquals(580f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(Float.NaN), 0.001f)
        assertEquals(580f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(580f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(0f), 0.001f)
        assertEquals(580f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(-200f), 0.001f)

        // Tracks 80% of Browse window height clamped into [440, 700] dp
        assertEquals(440f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(500f), 0.001f)
        assertEquals(480f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(600f), 0.001f)
        assertEquals(576f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(720f), 0.001f)
        assertEquals(700f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(900f), 0.001f)
        assertEquals(700f, dev.njzy.purevideo.ui.computeBrowseLeftRailHeightDp(1200f), 0.001f)

        // Dual-window right placement widens offset to 220dp ONLY for Bilibili (zero overlap with 196dp left rail)
        assertEquals(
            220,
            dev.njzy.purevideo.ui.resolveBrowsePlacementOffsetDp(
                dev.njzy.purevideo.ui.BrowsePlacementPreference.RIGHT,
                Kind.BILI,
            ),
        )
        // Non-Bilibili sources on RIGHT stay at 28dp
        for (kind in listOf(Kind.EMBY, Kind.JELLYFIN, Kind.SMB, Kind.DAV, Kind.LOCAL, Kind.OFFLINE, null)) {
            assertEquals(
                28,
                dev.njzy.purevideo.ui.resolveBrowsePlacementOffsetDp(
                    dev.njzy.purevideo.ui.BrowsePlacementPreference.RIGHT,
                    kind,
                ),
            )
        }
        // Bilibili on non-RIGHT placements (LEFT/TOP/BOTTOM/NONE) stays at 28dp
        for (pref in listOf(
            dev.njzy.purevideo.ui.BrowsePlacementPreference.LEFT,
            dev.njzy.purevideo.ui.BrowsePlacementPreference.TOP,
            dev.njzy.purevideo.ui.BrowsePlacementPreference.BOTTOM,
            dev.njzy.purevideo.ui.BrowsePlacementPreference.NONE,
        )) {
            assertEquals(
                28,
                dev.njzy.purevideo.ui.resolveBrowsePlacementOffsetDp(pref, Kind.BILI),
            )
        }
    }

    @Test
    fun spatialPullToRefreshReboundAndReleaseStateMachine() {
        // Release outcome thresholds & guards
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.NONE,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = true, isRefreshing = false, pullPx = 0f, triggerPx = 82f),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.NONE,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = true, isRefreshing = false, pullPx = Float.NaN, triggerPx = 82f),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.REBOUND_ONLY,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = true, isRefreshing = false, pullPx = 50f, triggerPx = 82f),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.TRIGGER_AND_REBOUND,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = true, isRefreshing = false, pullPx = 82f, triggerPx = 82f),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.REBOUND_ONLY,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = true, isRefreshing = true, pullPx = 110f, triggerPx = 82f),
        )
        assertEquals(
            dev.njzy.purevideo.ui.PullReleaseOutcome.REBOUND_ONLY,
            dev.njzy.purevideo.ui.resolvePullReleaseOutcome(enabled = false, isRefreshing = false, pullPx = 110f, triggerPx = 82f),
        )

        // State-change forced rebound: fast <500ms refresh completion (isRefreshing true->false)
        // when pointer is no longer dragging MUST rebound residual pull back to 0f.
        assertTrue(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = true,
                isRefreshing = false,
                isPointerDragging = false,
                pullPx = 42f,
            )
        )
        // Slow pull without fling: pointer released -> isPointerDragging=false -> forces rebound
        assertTrue(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = true,
                isRefreshing = false,
                isPointerDragging = false,
                pullPx = 90f,
            )
        )
        // Active drag must NOT be interrupted while enabled & not refreshing
        assertFalse(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = true,
                isRefreshing = false,
                isPointerDragging = true,
                pullPx = 64f,
            )
        )
        // Disabling pull or starting external refresh forces rebound even if pointer is still down
        assertTrue(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = false,
                isRefreshing = false,
                isPointerDragging = true,
                pullPx = 40f,
            )
        )
        assertTrue(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = true,
                isRefreshing = true,
                isPointerDragging = true,
                pullPx = 40f,
            )
        )
        // Settled pull (<= 0.5f) needs no forced rebound
        assertFalse(
            dev.njzy.purevideo.ui.shouldForcePullReboundOnStateChange(
                enabled = true,
                isRefreshing = false,
                isPointerDragging = false,
                pullPx = 0.2f,
            )
        )

        // Stale drag snap generation rejection prevents late async snapTo from overwriting rebound
        assertTrue(dev.njzy.purevideo.ui.shouldAcceptPullDragSnap(3, 3, enabled = true, isRefreshing = false))
        assertFalse(dev.njzy.purevideo.ui.shouldAcceptPullDragSnap(2, 3, enabled = true, isRefreshing = false))
        assertFalse(dev.njzy.purevideo.ui.shouldAcceptPullDragSnap(3, 3, enabled = false, isRefreshing = false))
        assertFalse(dev.njzy.purevideo.ui.shouldAcceptPullDragSnap(3, 3, enabled = true, isRefreshing = true))

        // Orb unmounts cleanly once both pull displacement and refreshing presence settle
        assertFalse(dev.njzy.purevideo.ui.shouldRenderPullOrb(enabled = true, pullPx = 0.4f, refreshingPresence = 0.005f))
        assertFalse(dev.njzy.purevideo.ui.shouldRenderPullOrb(enabled = false, pullPx = 80f, refreshingPresence = 1f))
        assertTrue(dev.njzy.purevideo.ui.shouldRenderPullOrb(enabled = true, pullPx = 0f, refreshingPresence = 0.5f))
        assertTrue(dev.njzy.purevideo.ui.shouldRenderPullOrb(enabled = true, pullPx = 10f, refreshingPresence = 0f))
    }

    @Test
    fun activationToastStateMachineSurvivesBufferingFlicker() {
        val dvSpec = resolvePlaybackActivationToast(HdrBadgeKind.DOLBY_VISION, hasAtmos = false, isMvc3d = false)!!
        val dvAtmosSpec = resolvePlaybackActivationToast(HdrBadgeKind.DOLBY_VISION, hasAtmos = true, isMvc3d = false)!!

        // 1. Not ready yet -> stays hidden
        var st = dev.njzy.purevideo.ui.ActivationToastState()
        st = dev.njzy.purevideo.ui.reduceActivationToastTrigger(st, toastReady = false, toastSpec = dvSpec)
        assertFalse(st.visible)
        assertEquals(0, st.showSeq)

        // 2. First playback ready -> shows DV badge with showSeq=1
        st = dev.njzy.purevideo.ui.reduceActivationToastTrigger(st, toastReady = true, toastSpec = dvSpec)
        assertTrue(st.visible)
        assertEquals(1, st.showSeq)
        assertEquals(dvSpec, st.activeSpec)

        // 3. Transient buffering flicker during the 4.2s window: toastReady drops false then returns true.
        // State stays visible with the SAME showSeq=1 so the independent 4.2s timeout coroutine is never cancelled.
        val duringBuffering = dev.njzy.purevideo.ui.reduceActivationToastTrigger(st, toastReady = false, toastSpec = dvSpec)
        assertEquals(st, duringBuffering)
        val afterRecover = dev.njzy.purevideo.ui.reduceActivationToastTrigger(duringBuffering, toastReady = true, toastSpec = dvSpec)
        assertEquals(st, afterRecover)

        // 4. Independent 4.2s timer fires for showSeq=1 -> cleanly dismisses toast (no permanent pin!)
        val afterTimeout = dev.njzy.purevideo.ui.reduceActivationToastTimeout(afterRecover, expectedShowSeq = 1)
        assertFalse(afterTimeout.visible)
        assertEquals("DOLBY_VISION:false:false", afterTimeout.lastShownSig)

        // 5. Same signature after dismissal does NOT spam-retrigger
        val repeatTrigger = dev.njzy.purevideo.ui.reduceActivationToastTrigger(afterTimeout, toastReady = true, toastSpec = dvSpec)
        assertFalse(repeatTrigger.visible)
        assertEquals(1, repeatTrigger.showSeq)

        // 6. Upgraded capability (e.g. Atmos track detected) triggers fresh showSeq=2; stale seq=1 timeout ignored
        val upgraded = dev.njzy.purevideo.ui.reduceActivationToastTrigger(repeatTrigger, toastReady = true, toastSpec = dvAtmosSpec)
        assertTrue(upgraded.visible)
        assertEquals(2, upgraded.showSeq)
        assertEquals(dvAtmosSpec, upgraded.activeSpec)
        assertTrue(dev.njzy.purevideo.ui.reduceActivationToastTimeout(upgraded, expectedShowSeq = 1).visible)
        assertFalse(dev.njzy.purevideo.ui.reduceActivationToastTimeout(upgraded, expectedShowSeq = 2).visible)
    }

    @Test
    fun resolveAutoNextCandidateCoversAllFourPrioritiesAndEdgeCases() {
        val biliSource = SourceInstance(Kind.BILI, "哔哩哔哩", "", "", "", id = "bili-1")
        val embySource = SourceInstance(Kind.EMBY, "Emby", "http://emby.local", "u", "t", id = "emby-1")

        val p1 = Entry(id = "BV1partTest01", name = "P1 开篇", version = "1001")
        val p2 = Entry(id = "BV1partTest01", name = "P2 进阶", version = "1002")
        val p3 = Entry(id = "BV1partTest01", name = "P3 尾声", version = "1003")

        val s1 = Entry(id = "BV1partTest01", name = "合集第1集", version = "1001")
        val s2 = Entry(id = "BV1seasonEp02", name = "合集第2集", version = "2002")

        val rSelf = Entry(id = "BV1partTest01", name = "自己（应跳过）", version = "1001")
        val rBlank = Entry(id = "", name = "空ID（应跳过）")
        val r1 = Entry(id = "BV1related001", name = "相关推荐视频A")
        val r2 = Entry(id = "BV1related002", name = "相关推荐视频B")

        // 1. Live stream NEVER auto-nexts even if lists are populated
        val liveTarget =
            PlaybackTarget(
                source = biliSource,
                item = Entry(id = "live:123", name = "直播间"),
                url = "https://live.example/1.m3u8",
                episodeQueue = listOf(Entry(id = "live:123", name = "直播间"), r1),
                isLive = true,
                liveRoomId = 123L,
            )
        assertNull(resolveAutoNextCandidate(liveTarget, listOf(p1, p2), listOf(s1, s2), listOf(r1)))

        // 2. Priority 1: Explicit episodeQueue (Emby series & Bilibili PGC bangumi)
        val ep1 = Entry(id = "ep:1", name = "第1话", subtitle = "S01E01")
        val ep2 = Entry(id = "ep:2", name = "第2话", subtitle = "S01E02")
        val embyTarget =
            PlaybackTarget(
                source = embySource,
                item = ep1,
                url = "http://emby.local/ep1.mkv",
                episodeQueue = listOf(ep1, ep2),
            )
        val embyNext = resolveAutoNextCandidate(embyTarget)
        assertNotNull(embyNext)
        assertEquals(AutoNextKind.EPISODE_QUEUE, embyNext!!.kind)
        assertEquals("ep:2", embyNext.entry.id)
        assertEquals("即将播放下一集", embyNext.countdownTitlePrefix)
        assertTrue(embyNext.preserveEpisodeQueue)

        // Emby last episode (no nextEpisode) returns null (never reads Bili lists)
        val embyLast =
            PlaybackTarget(
                source = embySource,
                item = ep2,
                url = "http://emby.local/ep2.mkv",
                episodeQueue = listOf(ep1, ep2),
            )
        assertNull(resolveAutoNextCandidate(embyLast, listOf(p1, p2), listOf(s1, s2), listOf(r1)))

        // Bilibili PGC episodeQueue takes precedence over parts/season/related
        val pgcTarget =
            PlaybackTarget(
                source = biliSource,
                item = ep1,
                url = "https://bili.example/ep1.m4s",
                episodeQueue = listOf(ep1, ep2),
            )
        val pgcNext = resolveAutoNextCandidate(pgcTarget, listOf(p1, p2), listOf(s1, s2), listOf(r1))
        assertEquals(AutoNextKind.EPISODE_QUEUE, pgcNext?.kind)
        assertEquals("ep:2", pgcNext?.entry?.id)
        assertTrue(pgcNext?.preserveEpisodeQueue == true)

        // 3. Priority 2: Bilibili multi-P next part matched by cid (version)
        val biliPartTarget =
            PlaybackTarget(
                source = biliSource,
                item = p1,
                url = "https://bili.example/p1.m4s",
            )
        val partNext =
            resolveAutoNextCandidate(
                target = biliPartTarget,
                biliParts = listOf(p1, p2, p3),
                biliSeasonEpisodes = listOf(s1, s2),
                biliRelated = listOf(rSelf, rBlank, r1, r2),
            )
        assertNotNull(partNext)
        assertEquals(AutoNextKind.BILI_PART, partNext!!.kind)
        assertEquals("1002", partNext.entry.version)
        assertEquals("即将播放下一 P", partNext.countdownTitlePrefix)
        assertFalse(partNext.preserveEpisodeQueue)

        // 4. Last multi-P falls back to Priority 3: Bilibili season (合集) next episode
        val biliLastPartTarget =
            PlaybackTarget(
                source = biliSource,
                item = p3,
                url = "https://bili.example/p3.m4s",
            )
        val seasonNext =
            resolveAutoNextCandidate(
                target = biliLastPartTarget,
                biliParts = listOf(p1, p2, p3),
                biliSeasonEpisodes = listOf(s1, s2),
                biliRelated = listOf(rSelf, rBlank, r1, r2),
            )
        assertNotNull(seasonNext)
        assertEquals(AutoNextKind.BILI_SEASON_EPISODE, seasonNext!!.kind)
        assertEquals("BV1seasonEp02", seasonNext.entry.id)
        assertEquals("即将播放合集下一集", seasonNext.countdownTitlePrefix)
        assertFalse(seasonNext.preserveEpisodeQueue)

        // 5. Last season episode falls back to Priority 4: First non-self, non-blank Bilibili related video
        val biliLastSeasonTarget =
            PlaybackTarget(
                source = biliSource,
                item = s2,
                url = "https://bili.example/s2.m4s",
            )
        val relatedNext =
            resolveAutoNextCandidate(
                target = biliLastSeasonTarget,
                biliParts = emptyList(),
                biliSeasonEpisodes = listOf(s1, s2),
                biliRelated = listOf(s2, rBlank, r1, r2),
            )
        assertNotNull(relatedNext)
        assertEquals(AutoNextKind.BILI_RELATED, relatedNext!!.kind)
        assertEquals("BV1related001", relatedNext.entry.id)
        assertEquals("即将播放相关推荐", relatedNext.countdownTitlePrefix)
        assertFalse(relatedNext.preserveEpisodeQueue)

        // 6. All candidates exhausted or only self/blank -> returns null
        assertNull(
            resolveAutoNextCandidate(
                target = biliLastSeasonTarget,
                biliParts = emptyList(),
                biliSeasonEpisodes = listOf(s1, s2),
                biliRelated = listOf(s2, rBlank),
            )
        )
    }

    @Test
    fun preEndAutoNextCountdownRespectsSpeedShortVideosDismissalAndSkipExclusivity() {
        // 1.0x speed on 120s video
        assertEquals(
            0,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 114_999L,
                durationMs = 120_000L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            5,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 115_000L,
                durationMs = 120_000L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            4,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 116_000L,
                durationMs = 120_000L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            1,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 119_500L,
                durationMs = 120_000L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            0,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 120_000L,
                durationMs = 120_000L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )

        // 2.0x speed: 10s of content remaining == 5s real time -> starts countdown at 5
        assertEquals(
            0,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 109_000L,
                durationMs = 120_000L,
                playSpeed = 2.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            5,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 110_000L,
                durationMs = 120_000L,
                playSpeed = 2.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            1,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 118_000L,
                durationMs = 120_000L,
                playSpeed = 2.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )

        // 0.5x speed: 2.5s of content remaining == 5s real time -> 5; 3s content == 6s real -> 0
        assertEquals(
            0,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 117_000L,
                durationMs = 120_000L,
                playSpeed = 0.5f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )
        assertEquals(
            5,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 117_500L,
                durationMs = 120_000L,
                playSpeed = 0.5f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )

        // Short videos (< 8s) do NOT trigger pre-end countdown (use brief post-end fallback instead)
        assertEquals(
            0,
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = 5_000L,
                durationMs = 7_999L,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            ),
        )

        // Guard flags suppress countdown cleanly
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, false, true, false, false, false, false))
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, true, false, false, false, false, false))
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, true, true, true, false, false, false))
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, true, true, false, true, false, false))
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, true, true, false, false, true, false))
        assertEquals(0, dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(117_000L, 120_000L, 1f, true, true, false, false, false, true))

        // Seek dismissal reset policy
        assertTrue(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 0L, durationMs = 120_000L, playSpeed = 1.0f))
        assertTrue(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 90_000L, durationMs = 120_000L, playSpeed = 1.0f))
        assertFalse(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 117_000L, durationMs = 120_000L, playSpeed = 1.0f))
        assertFalse(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 112_000L, durationMs = 120_000L, playSpeed = 2.0f))
        assertTrue(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 108_000L, durationMs = 120_000L, playSpeed = 2.0f))
        assertTrue(dev.njzy.purevideo.ui.shouldResetAutoNextDismissalOnSeek(targetMs = 3_000L, durationMs = 6_000L, playSpeed = 1.0f))

        // Mutual exclusivity with credits skip pill:
        // At -12s: skip-credits pill is active while pre-end countdown is 0.
        // At -4s: pre-end countdown becomes 4 (> 0), suppressing the skip-credits pill cleanly.
        val chapters = listOf(Chapter("片头", 0L), Chapter("正片", 90_000L), Chapter("片尾", 1_100_000L))
        val dur = 1_200_000L
        val preWindowCountdown =
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = dur - 12_000L,
                durationMs = dur,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            )
        assertEquals(0, preWindowCountdown)
        val creditsSkip = dev.njzy.purevideo.ui.detectActiveSkipSegment(dur - 12_000L, dur, chapters)
        assertEquals("跳过片尾", creditsSkip?.label)

        val insideWindowCountdown =
            dev.njzy.purevideo.ui.resolvePreEndAutoNextCountdownSec(
                positionMs = dur - 4_000L,
                durationMs = dur,
                playSpeed = 1.0f,
                enabled = true,
                hasCandidate = true,
                dismissed = false,
                isLive = false,
                hasError = false,
                isLoading = false,
            )
        assertEquals(4, insideWindowCountdown)
        // Cinema.kt gates skipSeg on `a.autoNextCountdownSec <= 0`, ensuring zero overlap during final 5s
        assertFalse(insideWindowCountdown <= 0)
    }

    @Test
    fun browseWindowSpatialSoundsGenerateCleanNonClippingPcm() {
        val openPcm = dev.njzy.purevideo.ui.generateSpatialSoundPcm(dev.njzy.purevideo.ui.SpatialSoundKind.BROWSE_WINDOW_OPEN)
        val closePcm = dev.njzy.purevideo.ui.generateSpatialSoundPcm(dev.njzy.purevideo.ui.SpatialSoundKind.BROWSE_WINDOW_CLOSE)
        val triplePcm = dev.njzy.purevideo.ui.generateSpatialSoundPcm(dev.njzy.purevideo.ui.SpatialSoundKind.TRIPLE_COMBO)

        // Expected durations (~175 ms open, ~115 ms close at 48 kHz)
        assertTrue("Open sound should be ~175ms, got ${openPcm.size}", openPcm.size in 7_600..9_000)
        assertTrue("Close sound should be ~115ms, got ${closePcm.size}", closePcm.size in 4_800..6_200)

        val openPeak = openPcm.maxOf { kotlin.math.abs(it.toInt()) }
        val closePeak = closePcm.maxOf { kotlin.math.abs(it.toInt()) }
        val triplePeak = triplePcm.maxOf { kotlin.math.abs(it.toInt()) }

        assertTrue("Open sound must be audible non-silent PCM, peak=$openPeak", openPeak in 2_000..20_000)
        assertTrue("Close sound must be audible non-silent PCM, peak=$closePeak", closePeak in 1_500..18_000)
        assertTrue("Window chimes must stay gentler than celebratory triple combo", openPeak < triplePeak && closePeak < triplePeak)
    }

    @Test
    fun playlistReverseScopeKeysPersistAcrossPartsSeasonsAndSeries() {
        // Bilibili multi-part scope key shares across P1/P2/P3 of same BV, isolates other BVs/sources
        val pk1 = dev.njzy.purevideo.ui.biliPartsOrderScopeKey("bili-1", "BV1abc123456")
        val pk2 = dev.njzy.purevideo.ui.biliPartsOrderScopeKey("bili-1", "BV1abc123456")
        val pkOtherBv = dev.njzy.purevideo.ui.biliPartsOrderScopeKey("bili-1", "BV1zzz999999")
        val pkOtherSrc = dev.njzy.purevideo.ui.biliPartsOrderScopeKey("bili-2", "BV1abc123456")
        assertTrue(pk1.isNotBlank())
        assertEquals(pk1, pk2)
        assertNotEquals(pk1, pkOtherBv)
        assertNotEquals(pk1, pkOtherSrc)
        assertEquals("", dev.njzy.purevideo.ui.biliPartsOrderScopeKey("", "BV1abc123456"))

        // Bilibili PGC season scope key prioritizes seriesId across episodes
        val pgcEps = listOf(Entry("ep:101", "第1话"), Entry("ep:102", "第2话"))
        val pgcKey1 = dev.njzy.purevideo.ui.biliSeasonOrderScopeKey("bili-1", "ss:42", "正片选集", pgcEps)
        val pgcKey2 = dev.njzy.purevideo.ui.biliSeasonOrderScopeKey("bili-1", "ss:42", "正片选集", pgcEps)
        assertEquals(pgcKey1, pgcKey2)

        // Bilibili UGC collection (blank seriesId) stays 100% invariant across episodes and list reversal
        val ugcEps = listOf(Entry("BV1ep0000001", "合集1"), Entry("BV1ep0000002", "合集2"), Entry("BV1ep0000003", "合集3"))
        val ugcKeyEp1 = dev.njzy.purevideo.ui.biliSeasonOrderScopeKey("bili-1", "", "空间计算合集", ugcEps)
        val ugcKeyEp2 = dev.njzy.purevideo.ui.biliSeasonOrderScopeKey("bili-1", "", "空间计算合集", ugcEps.asReversed())
        val ugcKeyOther = dev.njzy.purevideo.ui.biliSeasonOrderScopeKey("bili-1", "", "另一个合集", listOf(Entry("BV1other0001", "A")))
        assertEquals(ugcKeyEp1, ugcKeyEp2)
        assertNotEquals(ugcKeyEp1, ugcKeyOther)

        // Emby / Jellyfin series scope key shares across episodes in the same season
        val embyS1 = dev.njzy.purevideo.ui.seriesOrderScopeKey("emby-1", "season-1", "show-9")
        val embyS2 = dev.njzy.purevideo.ui.seriesOrderScopeKey("emby-1", "season-2", "show-9")
        val embyFallback = dev.njzy.purevideo.ui.seriesOrderScopeKey("emby-1", "", "show-9")
        assertEquals(embyS1, dev.njzy.purevideo.ui.seriesOrderScopeKey("emby-1", "season-1", "show-9"))
        assertNotEquals(embyS1, embyS2)
        assertTrue(embyFallback.contains("show-9"))
    }

    @Test
    fun wingActiveListIndexAndSmartViewportAutoScrollAvoidJoltingVisibleItems() {
        val parts = (1..5).map { i -> Entry(id = "BV1multiPart", name = "P$i", version = "cid$i") }
        val seasonEps = (1..10).map { i -> Entry(id = "BV1seasonE$i", name = "第${i}集", version = "scid$i") }

        // Parts-only: header at 0, P1 at 1, P4 at 4
        assertEquals(1, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(parts, "cid1", emptyList(), "BV1multiPart"))
        assertEquals(4, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(parts, "cid4", emptyList(), "BV1multiPart"))
        // Reversed parts: P4 is now index 1 in displayParts -> LazyColumn index 2
        assertEquals(2, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(parts.asReversed(), "cid4", emptyList(), "BV1multiPart"))

        // Season-only: header at 0, Ep1 at 1, Ep8 at 8
        assertEquals(8, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(emptyList(), "", seasonEps, "BV1seasonE8"))

        // Both parts block (1 hdr + 5 items + 1 sep = 7) and season block (hdr at 7, Ep1 at 8, Ep3 at 10)
        assertEquals(10, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(parts, "nonMatchingCid", seasonEps, "BV1seasonE3"))
        // No match -> -1
        assertEquals(-1, dev.njzy.purevideo.ui.resolveBiliWingActiveListIndex(parts, "missing", seasonEps, "missing"))

        // Viewport visibility check: items 0..5 laid out in viewport [0, 600]
        val visible =
            listOf(
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 0, offset = 0, size = 40),
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 1, offset = 48, size = 100),
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 2, offset = 156, size = 100),
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 3, offset = 264, size = 100),
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 4, offset = 372, size = 100),
                dev.njzy.purevideo.ui.ListItemVisibleBound(index = 5, offset = 480, size = 140), // bottom=620 > 600 (clipped!)
            )
        // Fully visible items (0..4) MUST NOT trigger auto-scroll!
        for (idx in 0..4) {
            assertFalse(
                "Item $idx is completely visible and must NOT auto-scroll",
                dev.njzy.purevideo.ui.shouldAutoScrollToListItem(idx, visible, viewportStartOffset = 0, viewportEndOffset = 600),
            )
        }
        // Partially clipped bottom item (index 5: 480+140=620 > 600) MUST trigger auto-scroll
        assertTrue(dev.njzy.purevideo.ui.shouldAutoScrollToListItem(5, visible, viewportStartOffset = 0, viewportEndOffset = 600))
        // Partially clipped top item (offset < viewportStartOffset) MUST trigger auto-scroll
        val topClipped = listOf(dev.njzy.purevideo.ui.ListItemVisibleBound(index = 2, offset = -20, size = 100))
        assertTrue(dev.njzy.purevideo.ui.shouldAutoScrollToListItem(2, topClipped, viewportStartOffset = 0, viewportEndOffset = 600))
        // Off-screen item (index 12 not in visible list) MUST trigger auto-scroll
        assertTrue(dev.njzy.purevideo.ui.shouldAutoScrollToListItem(12, visible, viewportStartOffset = 0, viewportEndOffset = 600))
        // Invalid target or unlaid-out list returns false safely
        assertFalse(dev.njzy.purevideo.ui.shouldAutoScrollToListItem(-1, visible, 0, 600))
        assertFalse(dev.njzy.purevideo.ui.shouldAutoScrollToListItem(2, emptyList(), 0, 600))
    }

    @Test
    fun videoDiagnosticsFormatDecoderFormatBitrateAndPipelineCleanly() {
        assertEquals("硬解", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("c2.qti.vp9.decoder"))
        assertEquals("硬解", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("c2.dolby.decoder.hevc"))
        assertEquals("软解", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("c2.android.av1-dav1d.decoder"))
        assertEquals("", dev.njzy.purevideo.player.classifyMediaCodecAccelerator("未确认"))

        assertEquals(
            "c2.qti.vp9.decoder · 硬解",
            dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("c2.qti.vp9.decoder", true),
        )
        assertEquals(
            "c2.android.av1-dav1d.decoder · 软解",
            dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("c2.android.av1-dav1d.decoder", false),
        )
        assertEquals(
            "c2.qti.hevc.decoder · 硬解",
            dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("c2.qti.hevc.decoder", null),
        )
        assertEquals("未确认", dev.njzy.purevideo.player.formatVideoDecoderDiagnostic("未确认", null))

        assertEquals(
            "vp09.02.51.10 · itag 337 · 60 fps",
            dev.njzy.purevideo.player.formatVideoFormatDiagnostic("vp09.02.51.10", "video/x-vnd.on2.vp9", 337, 60f),
        )
        assertEquals(
            "hev1.2.4.L153.B0 · 24 fps",
            dev.njzy.purevideo.player.formatVideoFormatDiagnostic("hev1.2.4.L153.B0", "video/hevc", 0, 23.976f),
        )
        assertEquals(
            "hev1.2.4.L153.B0 · 59.94 fps",
            dev.njzy.purevideo.player.formatVideoFormatDiagnostic("hev1.2.4.L153.B0", "video/hevc", 0, 59.94f),
        )
        assertEquals(
            "HEVC · 帧率未知",
            dev.njzy.purevideo.player.formatVideoFormatDiagnostic(null, "video/hevc", 0, 0f),
        )
        assertEquals("未确认", dev.njzy.purevideo.player.formatVideoFormatDiagnostic(null, null, 0, 0f))

        assertEquals(
            "20.4 Mbps · 音频 138 kbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(20_435_242L, 138_150L),
        )
        assertEquals(
            "4.5 Mbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(4_543_000L, 0L),
        )
        assertEquals(
            "850 kbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(850_000L, 0L),
        )
        assertEquals(
            "音频 192 kbps",
            dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(0L, 192_000L),
        )
        assertEquals("未确认", dev.njzy.purevideo.player.formatVideoBitrateDiagnostic(0L, 0L))

        assertEquals(
            "直通 Surface · 2D · 零拷贝 P010",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(false, "2D", null, false),
        )
        assertEquals(
            "直通 Surface · 2D · 零拷贝 P010（纯黑无损羽化）",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(false, "2D", null, true),
        )
        assertEquals(
            "Eyes GPU · 2D · RGBA16F",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(false, "2D", "RGBA16F", false),
        )
        assertEquals(
            "直通 SurfaceView · 2D",
            dev.njzy.purevideo.player.formatRenderPipelineDiagnostic(true, "2D", null, false),
        )
    }

    @Test
    fun formatLiveControlMeta_preservesBiliStyleAndAvoidsMalformedSuffixOnOtherLiveSources() {
        // Bilibili live retains original author · area · N人看过 formatting
        assertEquals(
            "主播A  ·  影音馆  ·  1.2万人看过",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                sourceKind = Kind.BILI,
                authorName = "主播A",
                areaName = "影音馆",
                subtitle = "1.2万",
            ),
        )
        // Non-Bilibili live sources must NOT append "人看过" or duplicate authorName already in subtitle
        assertEquals(
            "NASA Live · 632人正在观看 · 直播中",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                sourceKind = Kind.EMBY,
                authorName = "NASA Live",
                areaName = "Live",
                subtitle = "NASA Live · 632人正在观看 · 直播中",
            ),
        )
        assertEquals(
            "News Channel  ·  直播中",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                sourceKind = Kind.JELLYFIN,
                authorName = "News Channel",
                areaName = "新闻",
                subtitle = "直播中",
            ),
        )
        assertEquals(
            "News Channel  ·  新闻",
            dev.njzy.purevideo.ui.formatLiveControlMeta(
                sourceKind = Kind.DAV,
                authorName = "News Channel",
                areaName = "新闻",
                subtitle = "",
            ),
        )
    }

    @Test
    fun skipSegmentsMergePostCreditsCommunityFallbackAndColdOpen() {
        val dur = 2_743_000L
        val mediaSegs =
            listOf(
                MediaSkipSegment(SkipSegmentKind.INTRO, 20_000L, 110_000L, "跳过片头", "jellyfin_media_segments"),
                MediaSkipSegment(SkipSegmentKind.OUTRO, 2_312_000L, 2_650_000L, "跳过片尾", "jellyfin_media_segments"),
            )
        val chapters =
            listOf(
                Chapter("OP", 10_000L, markerType = "IntroStart"),
                Chapter("Main", 100_000L, markerType = "IntroEnd"),
            )
        val intro = detectActiveSkipSegment(25_000L, dur, chapters, mediaSegs)
        assertNotNull(intro)
        assertEquals(SkipSegmentKind.INTRO, intro!!.kind)
        assertEquals(110_000L, intro.targetMs)

        val outro = detectActiveSkipSegment(2_320_000L, dur, chapters, mediaSegs)
        assertNotNull(outro)
        assertEquals(SkipSegmentKind.OUTRO, outro!!.kind)
        assertTrue(outro.hasPostCredits)
        assertEquals(2_650_000L, outro.targetMs)

        // Corrupted MKV chapters fall back cleanly to community DB (IntroDB / TheIntroDB v2)
        val corrupted = listOf(Chapter("Recap", 0L), Chapter("Credits", 2_600L))
        val community =
            parseTheIntroDbV2Segments(
                """{"intro":[{"start_ms":null,"end_ms":30600}],"credits":[{"start_ms":2312000,"end_ms":null}]}""",
                durationMs = 0L,
            )
        val fallbackIntro = detectActiveSkipSegment(5_000L, dur, corrupted, communitySegments = community)
        assertEquals(30_600L, fallbackIntro?.targetMs)
        val fallbackOutro = detectActiveSkipSegment(2_330_000L, dur, corrupted, communitySegments = community)
        assertEquals(2_742_000L, fallbackOutro?.targetMs)
        assertFalse(fallbackOutro!!.hasPostCredits)
    }

    @Test
    fun assSubtitleSessionDeduplicatesSeekReplaysWithoutAdvancingReadOrder() {
        AssSubtitleSession().use { session ->
            val header = "[Script Info]\nScriptType: v4.00+\n".toByteArray(Charsets.UTF_8)
            session.registerEmbeddedTrack("3", listOf(byteArrayOf(), header))

            val line1 =
                "Dialogue: 0:00:00.00,0:00:04.20,42,0,Default,,0,0,0,,第一行台词"
                    .toByteArray(Charsets.UTF_8)
            // Feed the same MKV block 3 times (simulating forward/backward seeks re-emitting it)
            session.onEmbeddedSample("3", 12_500_000L, line1)
            session.onEmbeddedSample("3", 12_500_000L, line1)
            session.onEmbeddedSample("3", 12_500_000L, line1)

            assertEquals(
                listOf("1,0,Default,,0,0,0,,第一行台词"),
                session.embeddedChunkStringsForTest("3"),
            )

            // Next distinct event must get readOrderSeq = 2 (proving duplicates did not waste sequence numbers)
            val line2 =
                "Dialogue: 0:00:00.00,0:00:03.00,43,0,Default,,0,0,0,,第二行台词"
                    .toByteArray(Charsets.UTF_8)
            session.onEmbeddedSample("3", 17_000_000L, line2)
            assertEquals(
                listOf(
                    "1,0,Default,,0,0,0,,第一行台词",
                    "2,0,Default,,0,0,0,,第二行台词",
                ),
                session.embeddedChunkStringsForTest("3"),
            )
        }
    }

    @Test
    fun assSubtitleSessionRetainsDistinctConcurrentEventsByReadOrderLayerOrStyle() {
        AssSubtitleSession().use { session ->
            val header = "[Script Info]\nScriptType: v4.00+\n".toByteArray(Charsets.UTF_8)
            session.registerEmbeddedTrack("4", listOf(byteArrayOf(), header))

            // Same timestamp & identical text, different original ReadOrder (11 vs 12)
            val fxA =
                "Dialogue: 0:00:00.00,0:00:05.00,11,0,Default,,0,0,0,,{\\an8}特效双行"
                    .toByteArray(Charsets.UTF_8)
            val fxB =
                "Dialogue: 0:00:00.00,0:00:05.00,12,0,Default,,0,0,0,,{\\an8}特效双行"
                    .toByteArray(Charsets.UTF_8)
            // Same timestamp & ReadOrder, different Layer (1 vs 0) and different Style (Top vs Default)
            val fxLayer =
                "Dialogue: 0:00:00.00,0:00:05.00,11,1,Default,,0,0,0,,{\\an8}特效双行"
                    .toByteArray(Charsets.UTF_8)
            val fxStyle =
                "Dialogue: 0:00:00.00,0:00:05.00,11,0,Top,,0,0,0,,{\\an8}特效双行"
                    .toByteArray(Charsets.UTF_8)

            session.onEmbeddedSample("4", 20_000_000L, fxA)
            session.onEmbeddedSample("4", 20_000_000L, fxB)
            session.onEmbeddedSample("4", 20_000_000L, fxLayer)
            session.onEmbeddedSample("4", 20_000_000L, fxStyle)
            // Seek replays of all 4 must be ignored cleanly
            session.onEmbeddedSample("4", 20_000_000L, fxA)
            session.onEmbeddedSample("4", 20_000_000L, fxB)
            session.onEmbeddedSample("4", 20_000_000L, fxLayer)
            session.onEmbeddedSample("4", 20_000_000L, fxStyle)

            assertEquals(
                listOf(
                    "1,0,Default,,0,0,0,,{\\an8}特效双行",
                    "2,0,Default,,0,0,0,,{\\an8}特效双行",
                    "3,1,Default,,0,0,0,,{\\an8}特效双行",
                    "4,0,Top,,0,0,0,,{\\an8}特效双行",
                ),
                session.embeddedChunkStringsForTest("4"),
            )
        }
    }

    @Test
    fun assSubtitleSessionHandlesZeroReadOrderPoorlyMuxedMkvAndDeduplicatesOnSeek() {
        AssSubtitleSession().use { session ->
            val header = "[Script Info]\nScriptType: v4.00+\n".toByteArray(Charsets.UTF_8)
            session.registerEmbeddedTrack("5", listOf(byteArrayOf(), header))

            val ev1 =
                "Dialogue: 0:00:00.00,0:00:03.00,0,0,Default,,0,0,0,,第一句"
                    .toByteArray(Charsets.UTF_8)
            val ev2 =
                "Dialogue: 0:00:00.00,0:00:03.00,0,0,Default,,0,0,0,,第二句"
                    .toByteArray(Charsets.UTF_8)
            val ev3 =
                "Dialogue: 0:00:00.00,0:00:03.00,0,0,Default,,0,0,0,,第三句"
                    .toByteArray(Charsets.UTF_8)

            // Every line has ReadOrder=0; ev1 and ev2 differ in text at same time, ev3 differs in timestamp
            session.onEmbeddedSample("5", 5_000_000L, ev1)
            session.onEmbeddedSample("5", 5_000_000L, ev2)
            session.onEmbeddedSample("5", 9_000_000L, ev3)
            // Seek back and re-emit ev1 -> must deduplicate accurately
            session.onEmbeddedSample("5", 5_000_000L, ev1)

            assertEquals(
                listOf(
                    "1,0,Default,,0,0,0,,第一句",
                    "2,0,Default,,0,0,0,,第二句",
                    "3,0,Default,,0,0,0,,第三句",
                ),
                session.embeddedChunkStringsForTest("5"),
            )
        }
    }

    @Test
    fun assSubtitleSessionDeduplicatesSyntheticSsaWithoutReadOrderOnSeek() {
        AssSubtitleSession().use { session ->
            val header = "[Script Info]\nScriptType: v4.00\n".toByteArray(Charsets.UTF_8)
            session.registerEmbeddedTrack("6", listOf(byteArrayOf(), header))

            val ssaLine =
                "Dialogue: 0:00:00.00,0:00:04.50,Default,,0,0,0,,合成SSA台词"
                    .toByteArray(Charsets.UTF_8)
            session.onEmbeddedSample("6", 30_000_000L, ssaLine)
            session.onEmbeddedSample("6", 30_000_000L, ssaLine)

            val ssaNext =
                "Dialogue: 0:00:00.00,0:00:02.00,Default,,0,0,0,,下一句SSA"
                    .toByteArray(Charsets.UTF_8)
            session.onEmbeddedSample("6", 35_000_000L, ssaNext)

            assertEquals(
                listOf(
                    "1,0,Default,,0,0,0,,合成SSA台词",
                    "2,0,Default,,0,0,0,,下一句SSA",
                ),
                session.embeddedChunkStringsForTest("6"),
            )
        }
    }

    @Test
    fun assCapturingExtractorSeekClearsResidualPartialSampleBuffer() {
        AssSubtitleSession().use { session ->
            val header = "[Script Info]\nScriptType: v4.00+\n".toByteArray(Charsets.UTF_8)
            lateinit var capturedTrack: TrackOutput

            val fakeInnerExtractor =
                object : Extractor {
                    override fun sniff(input: ExtractorInput): Boolean = true

                    override fun init(output: ExtractorOutput) {
                        capturedTrack = output.track(1, C.TRACK_TYPE_TEXT)
                        capturedTrack.format(
                            Format.Builder()
                                .setId("ass_seek_test")
                                .setSampleMimeType(MimeTypes.TEXT_SSA)
                                .setInitializationData(listOf(byteArrayOf(), header))
                                .build()
                        )
                        output.endTracks()
                    }

                    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int =
                        Extractor.RESULT_END_OF_INPUT

                    override fun seek(position: Long, timeUs: Long) = Unit

                    override fun release() = Unit
                }

            val noopTrackOutput =
                object : TrackOutput {
                    override fun format(format: Format) = Unit

                    override fun sampleData(
                        input: DataReader,
                        length: Int,
                        allowEndOfInput: Boolean,
                        sampleDataPart: Int,
                    ): Int = C.RESULT_END_OF_INPUT

                    override fun sampleData(
                        data: ParsableByteArray,
                        length: Int,
                        sampleDataPart: Int,
                    ) {
                        data.skipBytes(length)
                    }

                    override fun sampleMetadata(
                        timeUs: Long,
                        flags: Int,
                        size: Int,
                        offset: Int,
                        cryptoData: TrackOutput.CryptoData?,
                    ) = Unit
                }

            val noopExtractorOutput =
                object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = noopTrackOutput

                    override fun endTracks() = Unit

                    override fun seekMap(seekMap: SeekMap) = Unit
                }

            val factory =
                AssCapturingExtractorsFactory(
                    delegate = ExtractorsFactory { arrayOf(fakeInnerExtractor) },
                    session = session,
                )
            val extractor = factory.createExtractors().single()
            extractor.init(noopExtractorOutput)

            // 1. Write a truncated half-packet via ParsableByteArray without sampleMetadata, then seek
            val truncated1 =
                "Dialogue: 0:00:00.00,0:00:02.00,7,0,Default,,0,0,0,,HALF_1"
                    .toByteArray(Charsets.UTF_8)
            capturedTrack.sampleData(
                ParsableByteArray(truncated1),
                truncated1.size,
                TrackOutput.SAMPLE_DATA_PART_MAIN,
            )
            extractor.seek(0L, 10_000_000L)

            // 2. Post-seek full packet must be parsed cleanly with zero prefix contamination
            val clean1 =
                "Dialogue: 0:00:00.00,0:00:03.00,8,0,Default,,0,0,0,,Seek后完整字幕A"
                    .toByteArray(Charsets.UTF_8)
            capturedTrack.sampleData(
                ParsableByteArray(clean1),
                clean1.size,
                TrackOutput.SAMPLE_DATA_PART_MAIN,
            )
            capturedTrack.sampleMetadata(
                10_000_000L,
                C.BUFFER_FLAG_KEY_FRAME,
                clean1.size,
                0,
                null,
            )

            // 3. Also verify half-packet written via DataReader is cleared by seek()
            val truncated2 = "GARBAGE_HALF_PACKET".toByteArray(Charsets.UTF_8)
            var readerOffset = 0
            val reader =
                DataReader { buffer, offset, length ->
                    val rem = truncated2.size - readerOffset
                    if (rem <= 0) {
                        C.RESULT_END_OF_INPUT
                    } else {
                        val n = minOf(length, rem)
                        System.arraycopy(truncated2, readerOffset, buffer, offset, n)
                        readerOffset += n
                        n
                    }
                }
            capturedTrack.sampleData(reader, truncated2.size, true, TrackOutput.SAMPLE_DATA_PART_MAIN)
            extractor.seek(0L, 20_000_000L)

            val clean2 =
                "Dialogue: 0:00:00.00,0:00:02.50,9,0,Default,,0,0,0,,Seek后完整字幕B"
                    .toByteArray(Charsets.UTF_8)
            capturedTrack.sampleData(
                ParsableByteArray(clean2),
                clean2.size,
                TrackOutput.SAMPLE_DATA_PART_MAIN,
            )
            capturedTrack.sampleMetadata(
                20_000_000L,
                C.BUFFER_FLAG_KEY_FRAME,
                clean2.size,
                0,
                null,
            )

            assertEquals(
                listOf(
                    "1,0,Default,,0,0,0,,Seek后完整字幕A",
                    "2,0,Default,,0,0,0,,Seek后完整字幕B",
                ),
                session.embeddedChunkStringsForTest("ass_seek_test"),
            )
            extractor.release()
        }
    }
}

package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.DEFAULT_BROWSE_WINDOW_PLACEMENT
import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.GlobalCinemaPrefs
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.PlaybackTarget
import dev.njzy.purevideo.core.model.Prefs
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.model.StereoAutoDetect
import dev.njzy.purevideo.core.model.Title
import dev.njzy.purevideo.core.model.applyGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.extractGlobalCinemaPrefs
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import dev.njzy.purevideo.core.model.resolveOpenedVideoPrefs
import dev.njzy.purevideo.core.model.sanitizeBrowseWindowPlacement
import dev.njzy.purevideo.core.model.sanitizeGlobalCinemaPrefs
import dev.njzy.purevideo.ui.BrowsePlacementPreference
import dev.njzy.purevideo.ui.BrowseWindowState
import dev.njzy.purevideo.ui.CinemaExitBrowseAction
import dev.njzy.purevideo.ui.CinemaHideBrowseAction
import dev.njzy.purevideo.ui.CinemaMultiWindowStateMachine
import dev.njzy.purevideo.ui.CinemaShowBrowseAction
import dev.njzy.purevideo.ui.CinemaWindowLifecycle
import dev.njzy.purevideo.ui.KeyboardShortcutDispatcher
import dev.njzy.purevideo.ui.PlaybackSelectionAction
import dev.njzy.purevideo.ui.ShortcutDispatchOutcome
import dev.njzy.purevideo.ui.ShortcutKeyCodes
import dev.njzy.purevideo.ui.ShortcutKeyInput
import dev.njzy.purevideo.ui.WINDOW_SCOPE_BROWSE
import dev.njzy.purevideo.ui.WINDOW_SCOPE_CINEMA
import dev.njzy.purevideo.ui.WingClearancePlan
import dev.njzy.purevideo.ui.TargetWindowSize
import dev.njzy.purevideo.ui.WindowResizeLockMode
import dev.njzy.purevideo.ui.computeBottomControlBarWidthDp
import dev.njzy.purevideo.ui.computeFittedVideoRect
import dev.njzy.purevideo.ui.computePlayerAugmentOffsets
import dev.njzy.purevideo.ui.computeSideWingHeightDp
import dev.njzy.purevideo.ui.computeSideWingYawDegrees
import dev.njzy.purevideo.ui.computeTargetPlayerWindowSize
import dev.njzy.purevideo.ui.hasWindowResizeConverged
import dev.njzy.purevideo.ui.resolveWindowResizePlan
import dev.njzy.purevideo.ui.isSameEntryAsActiveTarget
import dev.njzy.purevideo.ui.isSamePlaybackTarget
import dev.njzy.purevideo.ui.resolveBrowseSummonWingClearance
import dev.njzy.purevideo.ui.resolveCinemaExitBrowseAction
import dev.njzy.purevideo.ui.resolveHideBrowseAction
import dev.njzy.purevideo.ui.resolveShowBrowseAction
import dev.njzy.purevideo.ui.shouldPlayDetailThemeAudio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMultiWindowTest {
    @Test
    fun hideAndShowBrowsePoliciesAlwaysCloseBrowseToPreventFullSpaceZombies() {
        assertEquals(
            CinemaHideBrowseAction.CLOSE_BROWSE,
            resolveHideBrowseAction(inFullSpace = false, browseState = BrowseWindowState.VISIBLE),
        )
        assertEquals(
            CinemaHideBrowseAction.CLOSE_BROWSE,
            resolveHideBrowseAction(inFullSpace = true, browseState = BrowseWindowState.VISIBLE),
        )
        assertEquals(
            CinemaHideBrowseAction.NONE,
            resolveHideBrowseAction(inFullSpace = false, browseState = BrowseWindowState.CLOSED),
        )
        assertEquals(
            CinemaHideBrowseAction.NONE,
            resolveHideBrowseAction(inFullSpace = true, browseState = BrowseWindowState.MINIMIZED),
        )

        assertEquals(CinemaShowBrowseAction.NONE, resolveShowBrowseAction(BrowseWindowState.VISIBLE))
        assertEquals(CinemaShowBrowseAction.RESTORE_BROWSE, resolveShowBrowseAction(BrowseWindowState.MINIMIZED))
        assertEquals(CinemaShowBrowseAction.OPEN_BROWSE, resolveShowBrowseAction(BrowseWindowState.CLOSED))
    }

    @Test
    fun dualWindowPassthroughFlowSupportsSummonHotSwapSameVideoAndCenteredExit() {
        val sm = CinemaMultiWindowStateMachine(separateCinemaWindow = true)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
        assertEquals(CinemaWindowLifecycle.CLOSED, sm.cinemaState)

        // 1. Open video A in passthrough -> Cinema opens & auto-closes Browse for pure single-screen playback
        assertEquals(
            PlaybackSelectionAction.OPEN_OR_REUSE_CINEMA_AND_HIDE_BROWSE,
            sm.onPlaybackSelected(candidateKey = "video-A", isSameAsCurrent = false),
        )
        assertEquals(CinemaWindowLifecycle.OPENING, sm.cinemaState)
        assertEquals(CinemaHideBrowseAction.CLOSE_BROWSE, sm.onCinemaReady())
        assertEquals(CinemaWindowLifecycle.OPEN, sm.cinemaState)
        assertEquals(BrowseWindowState.CLOSED, sm.browseState)

        // 2. Summon Browse on demand during playback (non-interrupting)
        val (show1, hide1) = sm.toggleBrowseFromCinema()
        assertEquals(CinemaShowBrowseAction.OPEN_BROWSE, show1)
        assertEquals(CinemaHideBrowseAction.NONE, hide1)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
        assertTrue(sm.browseOpenedBesideCinema)

        // 3. Clicking the SAME playing video does not reset playback; collapses Browse back to pure single-screen
        assertEquals(
            PlaybackSelectionAction.RESUME_SAME_TARGET_HIDE_BROWSE,
            sm.onPlaybackSelected(candidateKey = "video-A", isSameAsCurrent = true),
        )
        assertEquals(CinemaHideBrowseAction.CLOSE_BROWSE, sm.consumePendingAutoHideBrowse())
        assertEquals(BrowseWindowState.CLOSED, sm.browseState)
        assertEquals("video-A", sm.activeTargetKey)

        // 4. Re-summon Browse and hot-swap to video B -> reuses open Cinema & auto-collapses Browse
        val (show2, _) = sm.toggleBrowseFromCinema()
        assertEquals(CinemaShowBrowseAction.OPEN_BROWSE, show2)
        assertEquals(
            PlaybackSelectionAction.OPEN_OR_REUSE_CINEMA_AND_HIDE_BROWSE,
            sm.onPlaybackSelected(candidateKey = "video-B", isSameAsCurrent = false),
        )
        assertEquals(CinemaWindowLifecycle.OPEN, sm.cinemaState)
        assertEquals(CinemaHideBrowseAction.CLOSE_BROWSE, sm.consumePendingAutoHideBrowse())
        assertEquals("video-B", sm.activeTargetKey)
        assertEquals(BrowseWindowState.CLOSED, sm.browseState)

        // 5. Exit Cinema -> reopens Browse dead-center cleanly
        val exitPlan = sm.onCinemaExitRequested(initiatedBySystemClose = false)
        assertEquals(CinemaExitBrowseAction.OPEN_BROWSE_CENTERED, exitPlan.exitBrowseAction)
        assertFalse(exitPlan.shouldReleaseStageToSharedSpace)
        assertTrue(exitPlan.shouldCloseCinemaWindow)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
        assertEquals(CinemaWindowLifecycle.CLOSED, sm.cinemaState)
    }

    @Test
    fun fullSpaceFlowClosesBrowseCleanlyAndNeverLeavesMinimizedZombiesAcrossCycles() {
        val sm = CinemaMultiWindowStateMachine(separateCinemaWindow = true)

        for (cycle in 1..6) {
            sm.inFullSpace = true
            sm.onPlaybackSelected(candidateKey = "movie-4k-dv-$cycle", isSameAsCurrent = false)
            assertEquals(CinemaHideBrowseAction.CLOSE_BROWSE, sm.onCinemaReady())
            assertEquals(BrowseWindowState.CLOSED, sm.browseState)

            // Summon Browse on demand inside Pure Black FULL_SPACE -> opens cleanly beside Cinema
            val (showInFull, _) = sm.toggleBrowseFromCinema()
            assertEquals(CinemaShowBrowseAction.OPEN_BROWSE, showInFull)
            assertEquals(BrowseWindowState.VISIBLE, sm.browseState)

            // Collapse Browse inside Pure Black FULL_SPACE -> closes cleanly (never minimized!)
            val (_, hideInFull) = sm.toggleBrowseFromCinema()
            assertEquals(CinemaHideBrowseAction.CLOSE_BROWSE, hideInFull)
            assertEquals(BrowseWindowState.CLOSED, sm.browseState)

            // Exit Cinema from FULL_SPACE -> releases Stage to SHARED_SPACE & opens single centered Browse
            val closePlan = sm.onCinemaExitRequested(initiatedBySystemClose = false)
            assertTrue(closePlan.shouldReleaseStageToSharedSpace)
            assertEquals(CinemaExitBrowseAction.OPEN_BROWSE_CENTERED, closePlan.exitBrowseAction)
            assertTrue(closePlan.shouldCloseCinemaWindow)
            assertFalse(sm.inFullSpace)
            assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
            assertEquals(CinemaWindowLifecycle.CLOSED, sm.cinemaState)
        }
    }

    @Test
    fun systemClosingBrowseLeavesCinemaUninterruptedAndResummonable() {
        val sm = CinemaMultiWindowStateMachine(separateCinemaWindow = true)
        sm.onPlaybackSelected(candidateKey = "ep-1", isSameAsCurrent = false)
        sm.onCinemaReady()

        // Summon Browse, then user closes Browse via system CaptionBar ×
        sm.toggleBrowseFromCinema()
        assertTrue(sm.onUserClosedBrowseBySystem())
        assertEquals(BrowseWindowState.CLOSED, sm.browseState)
        assertEquals(CinemaWindowLifecycle.OPEN, sm.cinemaState)
        assertEquals("ep-1", sm.activeTargetKey)

        // Clicking Library button in Cinema still re-opens Browse cleanly
        val (showAgain, _) = sm.toggleBrowseFromCinema()
        assertEquals(CinemaShowBrowseAction.OPEN_BROWSE, showAgain)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)

        // External system close (×) on Cinema window while Browse closed opens Browse centered cleanly
        sm.inFullSpace = true
        sm.toggleBrowseFromCinema()
        assertEquals(BrowseWindowState.CLOSED, sm.browseState)
        val sysClose = sm.onCinemaExitRequested(initiatedBySystemClose = true)
        assertEquals(CinemaExitBrowseAction.OPEN_BROWSE_CENTERED, sysClose.exitBrowseAction)
        assertTrue(sysClose.shouldReleaseStageToSharedSpace)
        assertFalse(sysClose.shouldCloseCinemaWindow)

        // Defensive check: if Browse were ever externally minimized, exit ALWAYS reopens centered instead of restoring
        assertEquals(
            CinemaExitBrowseAction.REOPEN_BROWSE_CENTERED,
            resolveCinemaExitBrowseAction(
                browseState = BrowseWindowState.MINIMIZED,
                browseOpenedBesideCinema = false,
                initiatedBySystemClose = true,
            ),
        )
    }

    @Test
    fun singleWindowFallbackDisablesDualWindowTransitions() {
        val sm = CinemaMultiWindowStateMachine(separateCinemaWindow = false)
        assertEquals(
            PlaybackSelectionAction.SINGLE_WINDOW_INLINE,
            sm.onPlaybackSelected(candidateKey = "movie-1", isSameAsCurrent = false),
        )
        assertEquals(CinemaWindowLifecycle.CLOSED, sm.cinemaState)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
        assertEquals(
            CinemaExitBrowseAction.NONE,
            resolveCinemaExitBrowseAction(
                browseState = BrowseWindowState.VISIBLE,
                browseOpenedBesideCinema = false,
                initiatedBySystemClose = false,
            ),
        )
    }

    @Test
    fun sameTargetAndSameEntryDetectionGuardsAgainstFalseProgressReset() {
        val emby = SourceInstance(Kind.EMBY, "Home", "http://example", id = "src-1")
        val ep1 = Entry(id = "item-1", name = "Episode 1", version = "ver-a")
        val ep1AltVer = Entry(id = "item-1", name = "Episode 1", version = "ver-b")
        val ep2 = Entry(id = "item-2", name = "Episode 2", version = "ver-a")
        val t1 = PlaybackTarget(emby, ep1, "http://example/1.mkv", title = Title(0, "00801", 7200_000L, true, true, emptyList(), ""))
        val t1Same = PlaybackTarget(emby, ep1, "http://example/1.mkv", title = Title(0, "00801", 7200_000L, true, true, emptyList(), ""))
        val t1DiffTitle = PlaybackTarget(emby, ep1, "http://example/1.mkv", title = Title(1, "00802", 600_000L, false, false, emptyList(), ""))
        val t2 = PlaybackTarget(emby, ep2, "http://example/2.mkv")

        assertTrue(isSamePlaybackTarget(t1, t1Same))
        assertFalse(isSamePlaybackTarget(t1, t1DiffTitle))
        assertFalse(isSamePlaybackTarget(t1, t2))
        assertFalse(isSamePlaybackTarget(null, t1))

        assertTrue(isSameEntryAsActiveTarget(t1, emby, ep1, explicitStartMs = null, preferredTitleId = ""))
        assertTrue(isSameEntryAsActiveTarget(t1, emby, ep1, explicitStartMs = null, preferredTitleId = "00801"))
        assertFalse(isSameEntryAsActiveTarget(t1, emby, ep1, explicitStartMs = 30_000L, preferredTitleId = ""))
        assertFalse(isSameEntryAsActiveTarget(t1, emby, ep1AltVer, explicitStartMs = null, preferredTitleId = ""))
        assertFalse(isSameEntryAsActiveTarget(t1, emby, ep2, explicitStartMs = null, preferredTitleId = ""))
        assertFalse(isSameEntryAsActiveTarget(t1, emby, ep1, explicitStartMs = null, preferredTitleId = "00802"))
    }

    @Test
    fun detailThemeAudioIsSilencedWheneverCinemaIsActive() {
        assertTrue(
            shouldPlayDetailThemeAudio(
                isDetail = true,
                isMediaServer = true,
                themeAudioUrl = "http://emby/Audio/theme.mp3",
                hasActiveCinemaTarget = false,
                userMuted = false,
            )
        )
        assertFalse(
            shouldPlayDetailThemeAudio(
                isDetail = true,
                isMediaServer = true,
                themeAudioUrl = "http://emby/Audio/theme.mp3",
                hasActiveCinemaTarget = true,
                userMuted = false,
            )
        )
        assertFalse(
            shouldPlayDetailThemeAudio(
                isDetail = true,
                isMediaServer = true,
                themeAudioUrl = "http://emby/Audio/theme.mp3",
                hasActiveCinemaTarget = false,
                userMuted = true,
            )
        )
        assertFalse(
            shouldPlayDetailThemeAudio(
                isDetail = true,
                isMediaServer = false,
                themeAudioUrl = "http://emby/Audio/theme.mp3",
                hasActiveCinemaTarget = false,
                userMuted = false,
            )
        )
    }

    @Test
    fun keyboardShortcutDispatcherIsolatesBrowseAndCinemaScopes() {
        val dispatcher = KeyboardShortcutDispatcher()
        val browseToken = Any()
        val cinemaToken = Any()
        val browseTextToken = Any()

        var browseHits = 0
        var cinemaHits = 0
        var cinemaSawTextFocus = false
        var browseSawTextFocus = false

        dispatcher.register(browseToken, "Browse", windowScopeId = WINDOW_SCOPE_BROWSE) { input, textFocused ->
            browseSawTextFocus = textFocused
            if (textFocused) ShortcutDispatchOutcome.PASS_THROUGH
            else if (input.keyCode == ShortcutKeyCodes.SPACE) {
                browseHits++
                ShortcutDispatchOutcome.CONSUMED
            } else ShortcutDispatchOutcome.PASS_THROUGH
        }
        dispatcher.register(cinemaToken, "Cinema", windowScopeId = WINDOW_SCOPE_CINEMA) { input, textFocused ->
            cinemaSawTextFocus = textFocused
            if (textFocused) ShortcutDispatchOutcome.PASS_THROUGH
            else if (input.keyCode == ShortcutKeyCodes.SPACE) {
                cinemaHits++
                ShortcutDispatchOutcome.CONSUMED
            } else ShortcutDispatchOutcome.PASS_THROUGH
        }

        assertEquals("Browse", dispatcher.activeScopeName(WINDOW_SCOPE_BROWSE))
        assertEquals("Cinema", dispatcher.activeScopeName(WINDOW_SCOPE_CINEMA))

        // Focus a search TextField in Browse -> blocks Browse SPACE, MUST NOT block Cinema SPACE
        dispatcher.setTextInputFocused(browseTextToken, true, windowScopeId = WINDOW_SCOPE_BROWSE)
        assertTrue(dispatcher.isTextInputFocused(WINDOW_SCOPE_BROWSE))
        assertFalse(dispatcher.isTextInputFocused(WINDOW_SCOPE_CINEMA))

        val spaceDown = ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = true)
        val spaceUp = ShortcutKeyInput(ShortcutKeyCodes.SPACE, isActionDown = false)

        assertFalse(dispatcher.dispatch(spaceDown, windowScopeId = WINDOW_SCOPE_BROWSE))
        assertTrue(browseSawTextFocus)
        assertEquals(0, browseHits)

        assertTrue(dispatcher.dispatch(spaceDown, windowScopeId = WINDOW_SCOPE_CINEMA))
        assertFalse(cinemaSawTextFocus)
        assertEquals(1, cinemaHits)

        // Clearing consumed keys in Browse must not clear Cinema's paired key-up tracking
        dispatcher.clearConsumedKeys(WINDOW_SCOPE_BROWSE)
        assertTrue(dispatcher.dispatch(spaceUp, windowScopeId = WINDOW_SCOPE_CINEMA))
        assertFalse(dispatcher.dispatch(spaceUp, windowScopeId = WINDOW_SCOPE_BROWSE))

        // Unregistering Cinema leaves Browse intact
        dispatcher.unregister(cinemaToken, windowScopeId = WINDOW_SCOPE_CINEMA)
        assertNull(dispatcher.activeScopeName(WINDOW_SCOPE_CINEMA))
        assertEquals("Browse", dispatcher.activeScopeName(WINDOW_SCOPE_BROWSE))

        dispatcher.setTextInputFocused(browseTextToken, false, windowScopeId = WINDOW_SCOPE_BROWSE)
        assertTrue(dispatcher.dispatch(spaceDown, windowScopeId = WINDOW_SCOPE_BROWSE))
        assertEquals(1, browseHits)
    }

    @Test
    fun globalCinemaPrefsLegacyJsonDefaultsSeparateCinemaWindowToTrue() {
        val legacyJson = """{"size":34.0,"pureBlack":false,"autoPauseOnDoff":true}"""
        val parsed = parseGlobalCinemaPrefsJson(legacyJson)
        assertNotNull(parsed)
        assertTrue(parsed!!.separateCinemaWindow)

        val nullFieldJson = """{"size":34.0,"separateCinemaWindow":null}"""
        val parsedNull = parseGlobalCinemaPrefsJson(nullFieldJson)
        assertNotNull(parsedNull)
        assertTrue(parsedNull!!.separateCinemaWindow)

        val explicitFalseJson = """{"size":34.0,"separateCinemaWindow":false}"""
        val parsedFalse = parseGlobalCinemaPrefsJson(explicitFalseJson)
        assertNotNull(parsedFalse)
        assertFalse(parsedFalse!!.separateCinemaWindow)

        // Round-trip through extract / apply / resolveOpenedVideoPrefs preserves explicit false
        val applied =
            applyGlobalCinemaPrefs(
                base = Prefs(),
                global = parsedFalse,
                isBili = false,
            )
        assertFalse(applied.separateCinemaWindow)
        assertFalse(extractGlobalCinemaPrefs(applied).separateCinemaWindow)

        val opened =
            resolveOpenedVideoPrefs(
                savedVideo = null,
                global = GlobalCinemaPrefs(separateCinemaWindow = false),
                isBili = false,
                defaultPos = 0L,
                detectedStereo = StereoAutoDetect("2D", swapEyes = false, autoRightFirst = false, detectedFromMetadata = false),
            )
        assertFalse(opened.separateCinemaWindow)
    }

    @Test
    fun browsePlacementPreferenceFromIdCoversAllFourDirectionsAndFallsBackToRight() {
        assertEquals(
            listOf(
                BrowsePlacementPreference.RIGHT,
                BrowsePlacementPreference.LEFT,
                BrowsePlacementPreference.BOTTOM,
                BrowsePlacementPreference.TOP,
            ),
            BrowsePlacementPreference.selectableOptions,
        )
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId("right"))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId(" RIGHT "))
        assertEquals(BrowsePlacementPreference.LEFT, BrowsePlacementPreference.fromId("left"))
        assertEquals(BrowsePlacementPreference.LEFT, BrowsePlacementPreference.fromId("Left"))
        assertEquals(BrowsePlacementPreference.BOTTOM, BrowsePlacementPreference.fromId("bottom"))
        assertEquals(BrowsePlacementPreference.TOP, BrowsePlacementPreference.fromId("top"))
        assertEquals(BrowsePlacementPreference.TOP, BrowsePlacementPreference.fromId(" TOP "))

        // Internal-only NONE, null, blank, and unknown values safely fall back to RIGHT
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId("none"))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId("front"))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId("invalid"))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId(""))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId("   "))
        assertEquals(BrowsePlacementPreference.RIGHT, BrowsePlacementPreference.fromId(null))

        assertEquals("右侧", BrowsePlacementPreference.RIGHT.label)
        assertEquals("右侧（推荐）", BrowsePlacementPreference.RIGHT.menuLabel)
        assertEquals("左侧", BrowsePlacementPreference.LEFT.label)
        assertEquals("下方", BrowsePlacementPreference.BOTTOM.label)
        assertEquals("上方", BrowsePlacementPreference.TOP.label)
    }

    @Test
    fun globalCinemaPrefsNormalizesLegacyAndInvalidBrowsePlacementAndRoundTripsAllDirections() {
        // Legacy JSON missing browseWindowPlacement -> defaults to "right"
        val legacyParsed = parseGlobalCinemaPrefsJson("""{"size":34.0,"separateCinemaWindow":true}""")
        assertNotNull(legacyParsed)
        assertEquals(DEFAULT_BROWSE_WINDOW_PLACEMENT, legacyParsed!!.browseWindowPlacement)

        // Explicit null or invalid value -> normalized to "right"
        val nullParsed = parseGlobalCinemaPrefsJson("""{"browseWindowPlacement":null}""")
        assertNotNull(nullParsed)
        assertEquals("right", nullParsed!!.browseWindowPlacement)

        val invalidParsed = parseGlobalCinemaPrefsJson("""{"browseWindowPlacement":"center"}""")
        assertNotNull(invalidParsed)
        assertEquals("right", invalidParsed!!.browseWindowPlacement)

        val noneParsed = parseGlobalCinemaPrefsJson("""{"browseWindowPlacement":"none"}""")
        assertNotNull(noneParsed)
        assertEquals("right", noneParsed!!.browseWindowPlacement)

        assertEquals("right", sanitizeBrowseWindowPlacement("front"))
        assertEquals("top", sanitizeBrowseWindowPlacement(" TOP "))
        assertEquals("right", sanitizeGlobalCinemaPrefs(GlobalCinemaPrefs(browseWindowPlacement = "unknown")).browseWindowPlacement)

        // Full round-trip for all 4 valid directions through JSON -> Prefs -> extract -> apply -> resolveOpenedVideoPrefs
        val gson = com.google.gson.Gson()
        val stereo2d = StereoAutoDetect("2D", swapEyes = false, autoRightFirst = false, detectedFromMetadata = false)
        for (pref in BrowsePlacementPreference.selectableOptions) {
            val savedJson = gson.toJson(GlobalCinemaPrefs(browseWindowPlacement = pref.id))
            val restored = parseGlobalCinemaPrefsJson(savedJson, gson)
            assertNotNull(restored)
            assertEquals(pref.id, restored!!.browseWindowPlacement)

            val applied = applyGlobalCinemaPrefs(base = Prefs(), global = restored, isBili = false)
            assertEquals(pref.id, applied.browseWindowPlacement)

            val reExtracted = extractGlobalCinemaPrefs(applied)
            assertEquals(pref.id, reExtracted.browseWindowPlacement)

            val opened =
                resolveOpenedVideoPrefs(
                    savedVideo = null,
                    global = restored,
                    isBili = false,
                    defaultPos = 0L,
                    detectedStereo = stereo2d,
                )
            assertEquals(pref.id, opened.browseWindowPlacement)
        }
    }

    @Test
    fun browseSummonWingClearanceAvoidsOverlapOnMatchingSideOnly() {
        assertEquals(
            WingClearancePlan(clearLeftWing = false, clearRightWing = true),
            resolveBrowseSummonWingClearance(BrowsePlacementPreference.RIGHT),
        )
        assertEquals(
            WingClearancePlan(clearLeftWing = true, clearRightWing = false),
            resolveBrowseSummonWingClearance(BrowsePlacementPreference.LEFT),
        )
        assertEquals(
            WingClearancePlan(clearLeftWing = false, clearRightWing = false),
            resolveBrowseSummonWingClearance(BrowsePlacementPreference.BOTTOM),
        )
        assertEquals(
            WingClearancePlan(clearLeftWing = false, clearRightWing = false),
            resolveBrowseSummonWingClearance(BrowsePlacementPreference.TOP),
        )
        assertEquals(
            WingClearancePlan(clearLeftWing = false, clearRightWing = false),
            resolveBrowseSummonWingClearance(BrowsePlacementPreference.NONE),
        )
    }

    @Test
    fun sideWingYawAdaptsSmoothlyAcrossPortraitSquareAndWidescreenAndGuardsInvalidInputs() {
        // Invalid / extreme inputs always produce finite non-negative yaw in [0, 28]
        assertEquals(0f, computeSideWingYawDegrees(Float.NaN), 0.0001f)
        assertEquals(0f, computeSideWingYawDegrees(Float.NEGATIVE_INFINITY), 0.0001f)
        assertEquals(0f, computeSideWingYawDegrees(-250f), 0.0001f)
        assertEquals(0f, computeSideWingYawDegrees(0f), 0.0001f)
        assertEquals(28f, computeSideWingYawDegrees(Float.POSITIVE_INFINITY), 0.0001f)

        // Narrow portrait widths (500..650dp) maintain mild concave wrap in [12, 14.5] (never flat)
        val w500 = computeSideWingYawDegrees(500f)
        val w506 = computeSideWingYawDegrees(506f) // default 9:16 portrait at 1600x900 baseline
        val w650 = computeSideWingYawDegrees(650f)
        assertTrue("500dp portrait yaw should stay in 12..14.5, got $w500", w500 in 12f..14.5f)
        assertTrue("506dp portrait yaw should stay in 12..14.5, got $w506", w506 in 12f..14.5f)
        assertTrue("650dp portrait yaw should stay in 12..14.5, got $w650", w650 in 12f..14.5f)

        // 4:3 / squarish (~960dp) transitions smoothly through 19..20.5 degrees
        val w960 = computeSideWingYawDegrees(960f)
        assertTrue("960dp 4:3 yaw should be in 19..20.5, got $w960", w960 in 19f..20.5f)

        // Standard 16:9 (1280dp) wraps cleanly in 22.5..23.5 degrees
        val w1280 = computeSideWingYawDegrees(1280f)
        assertTrue("1280dp 16:9 yaw should be in 22.5..23.5, got $w1280", w1280 in 22.5f..23.5f)

        // Default cinema 16:9 (1600dp) wraps cleanly in 25.5..26 degrees
        val w1600 = computeSideWingYawDegrees(1600f)
        assertTrue("1600dp cinema yaw should be in 25.5..26.0, got $w1600", w1600 in 25.5f..26.0f)

        // Ultrawide (>= 1900dp) softly approaches and caps at 28 degrees
        val w1900 = computeSideWingYawDegrees(1900f)
        val w2400 = computeSideWingYawDegrees(2400f)
        assertTrue("1900dp ultrawide yaw should be in 26.5..28.0, got $w1900", w1900 in 26.5f..28.0f)
        assertTrue("2400dp ultrawide yaw should be in 27.0..28.0, got $w2400", w2400 in 27.0f..28.0f)

        // Strictly monotonic non-decreasing across all widths
        val samples = listOf(0f, 300f, 400f, 420f, 500f, 506f, 540f, 650f, 800f, 960f, 1100f, 1280f, 1450f, 1600f, 1900f, 2400f)
        val yaws = samples.map { computeSideWingYawDegrees(it) }
        for (i in 1 until yaws.size) {
            assertTrue(
                "Yaw must be monotonically non-decreasing: w=${samples[i - 1]} (${yaws[i - 1]}) -> w=${samples[i]} (${yaws[i]})",
                yaws[i] >= yaws[i - 1],
            )
            assertTrue("Yaw must remain finite and within [0, 28]", yaws[i].isFinite() && yaws[i] in 0f..28f)
        }
        assertTrue(
            "Optical ramp should strictly increase from 500dp through 2400dp",
            w500 < w650 && w650 < w960 && w960 < w1280 && w1280 < w1600 && w1600 < w1900 && w1900 < w2400,
        )
    }

    @Test
    fun sideWingHeightClampsSafelyForPortraitWhilePreservingWidescreenAndIntegratingWithOffsets() {
        // Invalid height inputs fall back safely to the 680dp widescreen reading floor
        assertEquals(680f, computeSideWingHeightDp(Float.NaN, 1600f), 0.001f)
        assertEquals(680f, computeSideWingHeightDp(-100f, 506f), 0.001f)
        assertEquals(680f, computeSideWingHeightDp(0f, 506f), 0.001f)

        // Widescreen (videoWidthDp >= 760dp): freely exceeds compact / 2.39:1 screen height up to
        // the 680dp floor, matches 100% screen height through 900dp, and caps gracefully at 920dp.
        val h535 = computeSideWingHeightDp(videoHeightDp = 535f, videoWidthDp = 1280f) // 2.39:1
        val h540 = computeSideWingHeightDp(videoHeightDp = 540f, videoWidthDp = 960f)  // compact 16:9
        val h619 = computeSideWingHeightDp(videoHeightDp = 619f, videoWidthDp = 1100f) // compact 16:9
        val h670 = computeSideWingHeightDp(videoHeightDp = 670f, videoWidthDp = 1600f) // 2.39:1 @ 1600dp
        val h720 = computeSideWingHeightDp(videoHeightDp = 720f, videoWidthDp = 1280f)
        val h900 = computeSideWingHeightDp(videoHeightDp = 900f, videoWidthDp = 1600f)
        val h1080 = computeSideWingHeightDp(videoHeightDp = 1080f, videoWidthDp = 1920f)
        assertEquals(680f, h535, 0.1f)
        assertEquals(680f, h540, 0.1f)
        assertEquals(680f, h619, 0.1f)
        assertEquals(680f, h670, 0.1f)
        assertEquals(720f, h720, 0.1f)
        assertEquals(900f, h900, 0.1f)
        assertEquals(920f, h1080, 0.1f)
        assertTrue("2.39:1 & compact 16:9 wings cleanly exceed screen height to 680dp", h535 > 535f && h540 > 540f && h670 > 670f)
        assertTrue("Wings scale monotonically from floor to ceiling", h670 < h720 && h720 < h900 && h900 < h1080)

        // Tall portrait videos scale cleanly (~80%) and cap comfortably at 740dp ceiling
        assertEquals(720f, computeSideWingHeightDp(videoHeightDp = 900f, videoWidthDp = 506f), 0.1f)
        assertEquals(740f, computeSideWingHeightDp(videoHeightDp = 1125f, videoWidthDp = 633f), 0.1f)
        assertEquals(740f, computeSideWingHeightDp(videoHeightDp = 1400f, videoWidthDp = 650f), 0.1f)

        // Compact / small portrait windows still reserve >=24dp vertical clearance inside video bottom edge
        // so wings never collide with the wider 600..640dp bottom control capsule
        val smallPortraitH = computeSideWingHeightDp(videoHeightDp = 540f, videoWidthDp = 304f)
        assertEquals(432f, smallPortraitH, 0.1f)
        assertTrue("Small portrait wing must leave >=24dp inset below", (540f - smallPortraitH) * 0.5f >= 24f - 0.01f)

        val tightPortraitH = computeSideWingHeightDp(videoHeightDp = 420f, videoWidthDp = 236f)
        assertEquals(336f, tightPortraitH, 0.1f)
        assertTrue("Tight portrait wing must leave >=24dp inset below", (420f - tightPortraitH) * 0.5f >= 24f - 0.01f)

        val minPortraitH = computeSideWingHeightDp(videoHeightDp = 360f, videoWidthDp = 202f)
        assertEquals(320f, minPortraitH, 0.01f)
        assertTrue("Min portrait wing stays strictly above +14dp bottom bar", minPortraitH * 0.5f < 360f * 0.5f + 14f)

        // End-to-end integration via computePlayerAugmentOffsets
        val portraitFitted = computeFittedVideoRect(windowW = 506f, windowH = 900f, rawRatio = 9f / 16f)
        val portraitOffsets = computePlayerAugmentOffsets(windowW = 506f, windowH = 900f, fittedRect = portraitFitted)
        assertTrue("9:16 portrait yaw should maintain gentle 12..14.5deg concave wrap, got ${portraitOffsets.sideWingYawDegrees}", portraitOffsets.sideWingYawDegrees in 12f..14.5f)
        assertEquals(portraitFitted.height * 0.80f, portraitOffsets.sidePanelHeight, 0.1f)

        val landscapeFitted = computeFittedVideoRect(windowW = 1600f, windowH = 900f, rawRatio = 16f / 9f)
        val landscapeOffsets = computePlayerAugmentOffsets(windowW = 1600f, windowH = 900f, fittedRect = landscapeFitted)
        assertTrue("1600dp landscape yaw should wrap in 25.5..26.0deg, got ${landscapeOffsets.sideWingYawDegrees}", landscapeOffsets.sideWingYawDegrees in 25.5f..26.0f)
        assertEquals(900f, landscapeOffsets.sidePanelHeight, 0.1f)
    }

    @Test
    fun bottomControlBarWidthGuaranteesSqueezeFreeFloorForSeriesAndClampsWidescreen() {
        // Single movie / live: clamps (windowWidthDp - 80) into [600, 704]
        assertEquals(600f, computeBottomControlBarWidthDp(506f, hasEpisodeSeries = false), 0.001f)
        assertEquals(600f, computeBottomControlBarWidthDp(680f, hasEpisodeSeries = false), 0.001f)
        assertEquals(620f, computeBottomControlBarWidthDp(700f, hasEpisodeSeries = false), 0.001f)
        assertEquals(680f, computeBottomControlBarWidthDp(760f, hasEpisodeSeries = false), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(784f, hasEpisodeSeries = false), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(1600f, hasEpisodeSeries = false), 0.001f)

        // Multi-episode / multi-part series (5 center buttons): enforces 640dp floor so each
        // side zone receives >= (640 - 44 - 250) / 2 = 173dp (>= 170dp for 4x38dp + 3x6dp icons)
        assertEquals(640f, computeBottomControlBarWidthDp(506f, hasEpisodeSeries = true), 0.001f)
        assertEquals(640f, computeBottomControlBarWidthDp(680f, hasEpisodeSeries = true), 0.001f)
        assertEquals(640f, computeBottomControlBarWidthDp(720f, hasEpisodeSeries = true), 0.001f)
        assertEquals(680f, computeBottomControlBarWidthDp(760f, hasEpisodeSeries = true), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(784f, hasEpisodeSeries = true), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(1600f, hasEpisodeSeries = true), 0.001f)

        val minSeriesBar = computeBottomControlBarWidthDp(506f, hasEpisodeSeries = true)
        val sideZoneDp = (minSeriesBar - 44f - 250f) * 0.5f
        assertTrue("5-button series side zone must be >= 173dp (got $sideZoneDp)", sideZoneDp >= 173f)
        assertTrue("4x38dp + 3x6dp = 170dp right cluster must fit without squeeze", sideZoneDp >= 170f)

        // Invalid / extreme inputs stay safely bounded
        assertEquals(600f, computeBottomControlBarWidthDp(Float.NaN, hasEpisodeSeries = false), 0.001f)
        assertEquals(640f, computeBottomControlBarWidthDp(Float.NaN, hasEpisodeSeries = true), 0.001f)
        assertEquals(600f, computeBottomControlBarWidthDp(-100f, hasEpisodeSeries = false), 0.001f)
        assertEquals(640f, computeBottomControlBarWidthDp(0f, hasEpisodeSeries = true), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(Float.POSITIVE_INFINITY, hasEpisodeSeries = false), 0.001f)
        assertEquals(704f, computeBottomControlBarWidthDp(Float.POSITIVE_INFINITY, hasEpisodeSeries = true), 0.001f)
    }

    @Test
    fun cinemaWindowConvergesTightlyFor3840x1608WidescreenWithZeroVerticalGap() {
        val aspect239 = 3840f / 1608f // 2.3880597 (~2.39:1 Cinemascope)
        val target = computeTargetPlayerWindowSize(preferredWidthDp = 1600, videoAspect = aspect239)
        assertEquals(TargetWindowSize(1600, 670), target)

        // Transitioning an already-open 1600x900 UniformResizable CinemaWindow to 3840x1608
        // MUST unlock NonUniformResizable first, resize to 1600x670, then re-lock UniformResizable.
        val plan =
            resolveWindowResizePlan(
                isPlayer = true,
                shouldApply = true,
                forcePreset = false,
                returningToBrowse = false,
                actualWidthDp = 1600,
                actualHeightDp = 900,
                targetWidthDp = target.widthDp,
                targetHeightDp = target.heightDp,
                currentLockMode = WindowResizeLockMode.UNIFORM,
            )
        assertTrue(plan.shouldResize)
        assertTrue(plan.unlockBeforeResize)
        assertEquals(WindowResizeLockMode.UNIFORM, plan.finalLockMode)

        // Once WorldSpace settles at 1600x670, convergence succeeds with zero vertical letterbox gap
        assertTrue(hasWindowResizeConverged(1600, 670, target.widthDp, target.heightDp))
        val fitted = computeFittedVideoRect(1600f, 670f, rawRatio = aspect239)
        assertEquals(1600f, fitted.width, 0.5f)
        assertEquals(670f, fitted.height, 0.5f)
        assertEquals(0f, fitted.top, 0.5f)
        val offsets = computePlayerAugmentOffsets(1600f, 670f, fitted)
        assertEquals(14f, offsets.bottomBarOffsetY, 0.5f)
    }
}

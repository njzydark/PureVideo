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
    fun hideAndShowBrowsePoliciesDifferentiateSharedSpaceAndFullSpace() {
        assertEquals(
            CinemaHideBrowseAction.CLOSE_BROWSE,
            resolveHideBrowseAction(inFullSpace = false, browseState = BrowseWindowState.VISIBLE),
        )
        assertEquals(
            CinemaHideBrowseAction.MINIMIZE_BROWSE,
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
    fun fullSpaceFlowUsesMinimizeRestoreAndReopensBrowseCenteredOnCinemaExit() {
        val sm = CinemaMultiWindowStateMachine(separateCinemaWindow = true)
        sm.inFullSpace = true

        sm.onPlaybackSelected(candidateKey = "movie-4k-dv", isSameAsCurrent = false)
        assertEquals(CinemaHideBrowseAction.MINIMIZE_BROWSE, sm.onCinemaReady())
        assertEquals(BrowseWindowState.MINIMIZED, sm.browseState)

        // Restore Browse inside Pure Black FULL_SPACE
        val (showInFull, _) = sm.toggleBrowseFromCinema()
        assertEquals(CinemaShowBrowseAction.RESTORE_BROWSE, showInFull)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)

        // Collapse Browse back to minimized inside Pure Black FULL_SPACE
        val (_, hideInFull) = sm.toggleBrowseFromCinema()
        assertEquals(CinemaHideBrowseAction.MINIMIZE_BROWSE, hideInFull)
        assertEquals(BrowseWindowState.MINIMIZED, sm.browseState)

        // Exit Cinema from FULL_SPACE -> releases Stage to SHARED_SPACE & reopens Browse centered
        val closePlan = sm.onCinemaExitRequested(initiatedBySystemClose = false)
        assertTrue(closePlan.shouldReleaseStageToSharedSpace)
        assertEquals(CinemaExitBrowseAction.REOPEN_BROWSE_CENTERED, closePlan.exitBrowseAction)
        assertTrue(closePlan.shouldCloseCinemaWindow)
        assertFalse(sm.inFullSpace)
        assertEquals(BrowseWindowState.VISIBLE, sm.browseState)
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

        // External system close (×) on Cinema window while Browse minimized restores directly
        sm.inFullSpace = true
        sm.toggleBrowseFromCinema()
        assertEquals(BrowseWindowState.MINIMIZED, sm.browseState)
        val sysClose = sm.onCinemaExitRequested(initiatedBySystemClose = true)
        assertEquals(CinemaExitBrowseAction.RESTORE_BROWSE, sysClose.exitBrowseAction)
        assertTrue(sysClose.shouldReleaseStageToSharedSpace)
        assertFalse(sysClose.shouldCloseCinemaWindow)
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
}

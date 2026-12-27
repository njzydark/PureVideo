package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.ui.BUILT_IN_SOURCE_PORTAL_ITEMS
import dev.njzy.purevideo.ui.DEFAULT_PORTAL_CENTER_INDEX
import dev.njzy.purevideo.ui.OnboardingPortalMode
import dev.njzy.purevideo.ui.PortalDismissOutcome
import dev.njzy.purevideo.ui.PortalEntryAction
import dev.njzy.purevideo.ui.PortalRouteOutcome
import dev.njzy.purevideo.ui.PortalShortcutAction
import dev.njzy.purevideo.ui.PortalTransitionPhase
import dev.njzy.purevideo.ui.ShortcutKeyCodes
import dev.njzy.purevideo.ui.ShortcutKeyInput
import dev.njzy.purevideo.ui.SourcePortalItem
import dev.njzy.purevideo.ui.SpatialSoundKind
import dev.njzy.purevideo.ui.buildSourcePortalItems
import dev.njzy.purevideo.ui.computePortalCardEnterDelayMs
import dev.njzy.purevideo.ui.computePortalEdgeFadeStops
import dev.njzy.purevideo.ui.computePortalScaleFactor
import dev.njzy.purevideo.ui.computePortalSleevePose
import dev.njzy.purevideo.ui.generateSpatialSoundPcm
import dev.njzy.purevideo.ui.isPortalStageTransparent
import dev.njzy.purevideo.ui.isPortalVisibleInTree
import dev.njzy.purevideo.ui.mapPortalShortcut
import dev.njzy.purevideo.ui.resolveDefaultPortalFocusIndex
import dev.njzy.purevideo.ui.resolvePortalBackOrEscOutcome
import dev.njzy.purevideo.ui.resolvePortalCardTapAction
import dev.njzy.purevideo.ui.resolvePortalCtaAction
import dev.njzy.purevideo.ui.resolvePortalFooterLabel
import dev.njzy.purevideo.ui.resolvePortalHeaderSubtitle
import dev.njzy.purevideo.ui.resolvePortalSnapIndex
import dev.njzy.purevideo.ui.shouldAutoOpenOnboardingPortal
import dev.njzy.purevideo.ui.shouldDeferInitialLibraryLoad
import dev.njzy.purevideo.ui.stepPortalFocusIndex
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialOnboardingTest {

    @Test
    fun builtInRegistryOrderAndPluginExtensibility() {
        val items = buildSourcePortalItems()
        assertEquals(6, items.size)
        assertEquals(
            listOf("本机目录", "SMB 共享", "哔哩哔哩", "Emby", "Jellyfin", "WebDAV"),
            items.map { it.title },
        )
        assertEquals(
            listOf(
                "头显本地影片与 ISO",
                "NAS · 3D 蓝光原盘",
                "4K 番剧 · 空间弹幕",
                "海报墙 · 多版本 · 4K HDR",
                "开源直连 · 原画播放",
                "网盘挂载 · 远程影音",
            ),
            items.map { it.subtitle },
        )
        assertEquals(
            listOf("选择目录", "连接片库", "扫码登录", "连接片库", "连接片库", "连接片库"),
            items.map { it.ctaLabel },
        )
        assertEquals(DEFAULT_PORTAL_CENTER_INDEX, resolveDefaultPortalFocusIndex(items))
        assertEquals(Kind.EMBY, items[DEFAULT_PORTAL_CENTER_INDEX].kind)
        assertTrue(items.none { it.isPlugin })

        // Future JS plugin extension appends cleanly, deduplicates IDs, and keeps Emby centered
        val plugin =
            SourcePortalItem(
                id = "plugin:plex",
                kind = Kind.LINK,
                title = "Plex",
                subtitle = "JS 插件源 · 远程媒体库",
                accentTint = 0xFF282012L,
                ctaLabel = "连接插件",
                isPlugin = true,
                action = PortalEntryAction.PLUGIN_CUSTOM,
            )
        val extended = buildSourcePortalItems(listOf(plugin, plugin))
        assertEquals(7, extended.size)
        assertTrue(extended.last().isPlugin)
        assertEquals(PortalRouteOutcome.PluginAction("plugin:plex"), resolvePortalCtaAction(extended.last()))
        assertEquals(3, resolveDefaultPortalFocusIndex(extended))
        assertEquals(2, resolveDefaultPortalFocusIndex(extended, lastFocusedId = "builtin:bili"))
        assertEquals(4, resolveDefaultPortalFocusIndex(extended, lastFocusedId = "builtin:jellyfin"))
        assertEquals(6, resolveDefaultPortalFocusIndex(extended, lastFocusedId = "plugin:plex"))
        assertEquals(3, resolveDefaultPortalFocusIndex(extended, lastFocusedId = "plugin:removed"))
    }

    @Test
    fun onboardingGatingProtectsExistingUsersAndFreshInstalls() {
        // Fresh install: no saved sources, not dismissed -> auto-open FIRST_LAUNCH portal
        assertTrue(shouldAutoOpenOnboardingPortal(emptyList(), onboardingDismissed = false))

        // Offline-only entry still counts as fresh install if not dismissed
        val offlineOnly = listOf(SourceInstance(Kind.OFFLINE, "离线缓存", id = "offline"))
        assertTrue(shouldAutoOpenOnboardingPortal(offlineOnly, onboardingDismissed = false))

        // Dismissed fresh user -> never force onboarding again
        assertFalse(shouldAutoOpenOnboardingPortal(emptyList(), onboardingDismissed = true))

        // Existing user with ANY persisted non-OFFLINE source -> zero disruption even if flag is false
        val existingKinds = listOf(Kind.EMBY, Kind.JELLYFIN, Kind.SMB, Kind.DAV, Kind.LOCAL, Kind.BILI)
        for (kind in existingKinds) {
            val saved = listOf(SourceInstance(kind, "My $kind", root = "http://example", id = "id-$kind"))
            assertFalse(
                "Existing user with $kind must never be forced into onboarding",
                shouldAutoOpenOnboardingPortal(saved, onboardingDismissed = false),
            )
        }
    }

    @Test
    fun transitionPhasesAndDeferredGuestLoadSemantics() {
        assertFalse(isPortalStageTransparent(PortalTransitionPhase.INACTIVE))
        assertFalse(isPortalStageTransparent(PortalTransitionPhase.ENTERING_FROM_LIB))
        assertTrue(isPortalStageTransparent(PortalTransitionPhase.PORTAL_ACTIVE))
        assertTrue(isPortalStageTransparent(PortalTransitionPhase.EXITING_TO_LIB))

        assertFalse(isPortalVisibleInTree(PortalTransitionPhase.INACTIVE))
        assertFalse(isPortalVisibleInTree(PortalTransitionPhase.ENTERING_FROM_LIB))
        assertTrue(isPortalVisibleInTree(PortalTransitionPhase.PORTAL_ACTIVE))
        assertTrue(isPortalVisibleInTree(PortalTransitionPhase.EXITING_TO_LIB))

        // First launch defers guest Bilibili fetch while portal is active; ADD_SOURCE does not
        assertTrue(shouldDeferInitialLibraryLoad(OnboardingPortalMode.FIRST_LAUNCH, PortalTransitionPhase.PORTAL_ACTIVE))
        assertTrue(shouldDeferInitialLibraryLoad(OnboardingPortalMode.FIRST_LAUNCH, PortalTransitionPhase.EXITING_TO_LIB))
        assertFalse(shouldDeferInitialLibraryLoad(OnboardingPortalMode.FIRST_LAUNCH, PortalTransitionPhase.INACTIVE))
        assertFalse(shouldDeferInitialLibraryLoad(OnboardingPortalMode.ADD_SOURCE, PortalTransitionPhase.PORTAL_ACTIVE))
        assertFalse(shouldDeferInitialLibraryLoad(null, PortalTransitionPhase.INACTIVE))

        assertEquals("选择片库", resolvePortalHeaderSubtitle(OnboardingPortalMode.FIRST_LAUNCH))
        assertEquals("添加来源", resolvePortalHeaderSubtitle(OnboardingPortalMode.ADD_SOURCE))
        assertEquals("先随便看看 ›", resolvePortalFooterLabel(OnboardingPortalMode.FIRST_LAUNCH))
        assertEquals("返回片库", resolvePortalFooterLabel(OnboardingPortalMode.ADD_SOURCE))
    }

    @Test
    fun uprightSpatialShelfGeometrySymmetryDepthAndChoreography() {
        val center = computePortalSleevePose(0f)
        assertEquals(0f, center.translationXDp, 1e-3f)
        assertEquals(46f, center.zOffsetDp, 1e-3f)
        assertEquals(0f, center.rotationYDeg, 1e-3f)
        assertEquals(1.0f, center.scale, 1e-3f)
        assertEquals(1.0f, center.alpha, 1e-3f)
        assertEquals(1.0f, center.contentLuminance, 1e-3f)
        assertEquals(1.0f, center.ctaVisibility, 1e-3f)
        assertTrue(center.visible)

        val left1 = computePortalSleevePose(-1f)
        val right1 = computePortalSleevePose(+1f)
        assertEquals(-right1.translationXDp, left1.translationXDp, 1e-3f)
        assertEquals(0f, left1.rotationYDeg, 1e-3f)
        assertEquals(0f, right1.rotationYDeg, 1e-3f)
        assertEquals(0.86f, left1.scale, 1e-3f)
        assertEquals(0.95f, left1.alpha, 1e-3f)
        assertEquals(0.76f, left1.contentLuminance, 1e-3f)
        assertEquals(22f, left1.zOffsetDp, 1e-3f)
        assertEquals(0f, left1.ctaVisibility, 1e-3f)
        assertTrue(center.zIndex > left1.zIndex)

        val right2 = computePortalSleevePose(+2f)
        assertEquals(0f, right2.rotationYDeg, 1e-3f)
        assertEquals(0.74f, right2.scale, 1e-3f)
        assertEquals(0.86f, right2.alpha, 1e-3f)
        assertEquals(0.58f, right2.contentLuminance, 1e-3f)
        assertEquals(8f, right2.zOffsetDp, 1e-3f)
        assertTrue(left1.zIndex > right2.zIndex)

        val right3 = computePortalSleevePose(+3f)
        assertEquals(0f, right3.rotationYDeg, 1e-3f)
        assertEquals(0.64f, right3.scale, 1e-3f)
        assertEquals(0f, right3.alpha, 1e-3f)
        assertEquals(0f, right3.zOffsetDp, 1e-3f)
        assertFalse("Resting ±3 card must be dissolved (no detached ghost sliver)", right3.visible)

        // Strictly positive, smoothly tapering perspective gaps between ALL consecutive sleeves
        val cardW = 236f
        val gap01 = (right1.translationXDp - cardW * right1.scale * 0.5f) - (center.translationXDp + cardW * center.scale * 0.5f)
        val gap12 = (right2.translationXDp - cardW * right2.scale * 0.5f) - (right1.translationXDp + cardW * right1.scale * 0.5f)
        val gap23 = (right3.translationXDp - cardW * right3.scale * 0.5f) - (right2.translationXDp + cardW * right2.scale * 0.5f)
        assertTrue("0<->1 gap must be clean ($gap01 dp)", gap01 >= 14f)
        assertTrue("1<->2 gap must match perspective rhythm, never squashed ($gap12 dp)", gap12 >= 12f && gap12 < gap01)
        assertTrue("2<->3 gap must stay cleanly separated ($gap23 dp)", gap23 >= 10f && gap23 < gap12)

        // Smooth horizontal edge feathering: ALL 5 resting sleeves (center, ±1, AND ±2!) stay 100%
        // unfeathered (null) so ±2 cards never look half-blurry; sleeves sliding past ±2 feather cleanly to 0!
        assertNull(computePortalEdgeFadeStops(center.translationXDp, 236f * center.scale, 640f))
        assertNull(computePortalEdgeFadeStops(right1.translationXDp, 236f * right1.scale, 640f))
        assertNull(computePortalEdgeFadeStops(right2.translationXDp, 236f * right2.scale, 640f))
        assertNull(computePortalEdgeFadeStops(-right2.translationXDp, 236f * right2.scale, 640f))
        val slidingOut = computePortalSleevePose(+2.5f)
        assertTrue("Mid-slide +2.5 card stays visible while dissolving", slidingOut.visible)
        val right3Stops = computePortalEdgeFadeStops(right3.translationXDp, 236f * right3.scale, 640f)
        assertTrue("Outer +3 card applies horizontal edge feathering when approaching window boundary", right3Stops != null && right3Stops.size == 9)
        assertTrue("Right +3 card fades from higher inner alpha to 0 at outer edge", right3Stops!!.first().second > 0.75f)
        assertEquals(0f, right3Stops.last().second, 1e-3f)
        val left3Stops = computePortalEdgeFadeStops(-right3.translationXDp, 236f * right3.scale, 640f)
        assertTrue("Left -3 card applies mirrored horizontal edge feathering", left3Stops != null && left3Stops.size == 9)
        assertEquals(0f, left3Stops!!.first().second, 1e-3f)
        assertTrue(left3Stops.last().second > 0.75f)

        // Continuous interpolation at mid-step 0.5f
        val mid = computePortalSleevePose(0.5f)
        assertTrue(mid.scale in 0.90f..0.98f)
        assertTrue(mid.zOffsetDp in 30f..40f)
        assertTrue(mid.ctaVisibility in 0.01f..0.2f)

        // All sleeves stay upright (0 deg) and zOffsetDp >= 0dp across the full range
        for (step in -40..40) {
            val pose = computePortalSleevePose(step / 10f)
            assertEquals("Sleeves must stay strictly upright without Y-skew", 0f, pose.rotationYDeg, 1e-3f)
            assertTrue("zOffsetDp must never be negative (${pose.zOffsetDp})", pose.zOffsetDp >= 0f)
        }

        // Recede over ObsidianSheet: scale 0.93, alpha 0.15, Z stepped back
        val receded = computePortalSleevePose(0f, recedeProgress = 1f)
        assertEquals(0.93f, receded.scale, 1e-3f)
        assertEquals(0.15f, receded.alpha, 1e-3f)
        assertTrue(receded.zOffsetDp < 10f)

        // Exit contraction: alpha -> 0, scale -> 0.92
        val exiting = computePortalSleevePose(0f, exitProgress = 1f)
        assertEquals(0.92f, exiting.scale, 1e-3f)
        assertEquals(0f, exiting.alpha, 1e-3f)
        assertEquals(0f, exiting.zOffsetDp, 1e-3f)

        // Enter cascade delays: center 0ms, ±1 55ms, ±2+ 110ms
        assertEquals(0L, computePortalCardEnterDelayMs(2, 2))
        assertEquals(55L, computePortalCardEnterDelayMs(1, 2))
        assertEquals(55L, computePortalCardEnterDelayMs(3, 2))
        assertEquals(110L, computePortalCardEnterDelayMs(0, 2))
        assertEquals(110L, computePortalCardEnterDelayMs(5, 2))

        // Responsive window scale factor across 1120x630, 1280x720, 1600x900
        assertEquals(1.0f, computePortalScaleFactor(1280f, 720f), 1e-3f)
        assertEquals(0.875f, computePortalScaleFactor(1120f, 630f), 1e-3f)
        assertEquals(1.24f, computePortalScaleFactor(1600f, 900f), 1e-3f)
    }

    @Test
    fun carouselNavigationSnapAndFormExitRouting() {
        val items = BUILT_IN_SOURCE_PORTAL_ITEMS

        // Step clamping
        assertEquals(0, stepPortalFocusIndex(0, -1, items.size))
        assertEquals(1, stepPortalFocusIndex(2, -1, items.size))
        assertEquals(3, stepPortalFocusIndex(2, +1, items.size))
        assertEquals(5, stepPortalFocusIndex(5, +1, items.size))

        // Drag & fling snap physics
        assertEquals(3, resolvePortalSnapIndex(2.6f, +0.6f, 0f, items.size))
        assertEquals(2, resolvePortalSnapIndex(2.2f, +0.2f, 0f, items.size))
        assertEquals(3, resolvePortalSnapIndex(2.15f, +0.15f, -750f, items.size))
        assertEquals(1, resolvePortalSnapIndex(1.85f, -0.15f, +750f, items.size))
        assertEquals(0, resolvePortalSnapIndex(-0.3f, -0.3f, +900f, items.size))
        assertEquals(5, resolvePortalSnapIndex(5.3f, +0.3f, -900f, items.size))

        // Card tap routing: flanking centers, centered activates reused ObsidianSheet / SAF picker
        assertEquals(PortalRouteOutcome.FocusIndex(4), resolvePortalCardTapAction(4, 3, items))
        assertEquals(PortalRouteOutcome.PickLocalDir, resolvePortalCardTapAction(0, 0, items))
        assertEquals(PortalRouteOutcome.OpenSheet("SMB"), resolvePortalCardTapAction(1, 1, items))
        assertEquals(PortalRouteOutcome.OpenSheet("扫码登录"), resolvePortalCardTapAction(2, 2, items))
        assertEquals(PortalRouteOutcome.OpenSheet("Emby"), resolvePortalCardTapAction(3, 3, items))
        assertEquals(PortalRouteOutcome.OpenSheet("Jellyfin"), resolvePortalCardTapAction(4, 4, items))
        assertEquals(PortalRouteOutcome.OpenSheet("WebDAV"), resolvePortalCardTapAction(5, 5, items))
        assertEquals(PortalRouteOutcome.None, resolvePortalCardTapAction(99, 3, items))

        // Back / Esc routing: sheet open always dismisses modal first, preserving Portal!
        assertEquals(
            PortalDismissOutcome.CLOSE_MODAL,
            resolvePortalBackOrEscOutcome(OnboardingPortalMode.FIRST_LAUNCH, hasOpenModalOrError = true),
        )
        assertEquals(
            PortalDismissOutcome.CLOSE_MODAL,
            resolvePortalBackOrEscOutcome(OnboardingPortalMode.ADD_SOURCE, hasOpenModalOrError = true),
        )
        assertEquals(
            PortalDismissOutcome.DISMISS_FIRST_LAUNCH_TO_GUEST,
            resolvePortalBackOrEscOutcome(OnboardingPortalMode.FIRST_LAUNCH, hasOpenModalOrError = false),
        )
        assertEquals(
            PortalDismissOutcome.EXIT_ADD_SOURCE_TO_LIBRARY,
            resolvePortalBackOrEscOutcome(OnboardingPortalMode.ADD_SOURCE, hasOpenModalOrError = false),
        )

        // Keyboard shortcuts in Portal
        assertEquals(
            PortalShortcutAction.FocusPrev,
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.DPAD_LEFT, isActionDown = true), false, false),
        )
        assertEquals(
            PortalShortcutAction.FocusNext,
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.DPAD_RIGHT, isActionDown = true), false, false),
        )
        assertEquals(
            PortalShortcutAction.ActivateFocused,
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.ENTER, isActionDown = true), false, false),
        )
        assertNull(
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.ENTER, isActionDown = true, repeatCount = 1), false, false),
        )
        assertEquals(
            PortalShortcutAction.Escape,
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.ESCAPE, isActionDown = true), false, false),
        )
        // When a form sheet is open or IME focused, arrow/Enter must pass through to sheet; Esc still closes
        assertNull(
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.DPAD_LEFT, isActionDown = true), false, true),
        )
        assertNull(
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.ENTER, isActionDown = true), true, false),
        )
        assertEquals(
            PortalShortcutAction.Escape,
            mapPortalShortcut(ShortcutKeyInput(ShortcutKeyCodes.ESCAPE, isActionDown = true), true, true),
        )
    }

    @Test
    fun portalSpatialAudioWaveformsAreCleanAndBounded() {
        for (kind in listOf(SpatialSoundKind.PORTAL_ENTER, SpatialSoundKind.PORTAL_FOCUS_TICK)) {
            val pcm = generateSpatialSoundPcm(kind)
            assertTrue("$kind must have >= 4000 samples", pcm.size >= 4000)
            val peak = pcm.maxOf { abs(it.toInt()) }
            assertTrue("$kind peak must be audible ($peak)", peak > 2500)
            assertTrue("$kind peak must not clip ($peak)", peak <= 31000)
        }
    }
}

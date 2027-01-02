package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Chapter
import dev.njzy.purevideo.core.model.ExternalMediaIds
import dev.njzy.purevideo.core.model.parseGlobalCinemaPrefsJson
import dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
import dev.njzy.purevideo.core.scene.SCENE_ID_PURE_BLACK
import dev.njzy.purevideo.core.scene.director.*
import dev.njzy.purevideo.core.source.Failure
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SceneDirectorEngineTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun interstellarScript(
        id: String = "community.interstellar_director",
        minAppVersion: String = "1.0.58",
    ): DirectorScriptSpec =
        DirectorScriptSpec(
            id = id,
            name = "星际穿越 · 空间场景同步轨",
            version = "1.0.0",
            apiVersion = 1,
            minAppVersion = minAppVersion,
            match =
                DirectorMatchRule(
                    tmdbIds = listOf("157336"),
                    imdbIds = listOf("tt0816692"),
                    titlePatterns = listOf("Interstellar", "星际穿越"),
                ),
            requiresScenes = listOf(SCENE_ID_GRAND_CINEMA, "sample.architectural_hall", "community.gargantua"),
            cues =
                listOf(
                    // Intentionally out of chronological order to test sorting + binary search
                    DirectorCue(
                        id = "act3_gargantua",
                        startMs = 300_000L,
                        sceneId = "community.gargantua",
                        seatId = "middle_floor",
                    ),
                    DirectorCue(
                        id = "act1_earth",
                        startMs = 0L,
                        sceneId = SCENE_ID_GRAND_CINEMA,
                        seatParams = mapOf("row" to "middle", "level" to "floor"),
                    ),
                    DirectorCue(
                        id = "act2_endurance",
                        startMs = 120_000L,
                        sceneId = "sample.architectural_hall",
                        seatParams = mapOf("row" to "front", "level" to "balcony"),
                        lighting = DirectorLightingOverride(dynamic = true, gain = 1.2f, tintHex = "#A0C8FF"),
                    ),
                ),
        )

    @Test
    fun movieMatcher_enforcesImdbOverTmdbOverTitlePriorityAndHandlesBadRegexSafely() {
        val titleOnly =
            DirectorScriptSpec(
                id = "d.title",
                name = "Title Match",
                match = DirectorMatchRule(titlePatterns = listOf("Interstellar", "[invalid-regex")),
                cues = listOf(DirectorCue(id = "c1", startMs = 0L, sceneId = SCENE_ID_PURE_BLACK)),
            )
        val tmdbMatch =
            DirectorScriptSpec(
                id = "d.tmdb",
                name = "TMDB Match",
                match = DirectorMatchRule(tmdbIds = listOf("157336")),
                cues = listOf(DirectorCue(id = "c1", startMs = 0L, sceneId = SCENE_ID_GRAND_CINEMA)),
            )
        val imdbMatch =
            DirectorScriptSpec(
                id = "d.imdb",
                name = "IMDb Match",
                match = DirectorMatchRule(imdbIds = listOf("TT0816692")),
                cues = listOf(DirectorCue(id = "c1", startMs = 0L, sceneId = "sample.architectural_hall")),
            )

        // All three match -> IMDb wins
        val resAll =
            checkNotNull(
                matchBestDirectorScript(
                    listOf(titleOnly, tmdbMatch, imdbMatch),
                    ExternalMediaIds(imdbId = "tt0816692", tmdbId = "157336"),
                    "Interstellar (2014) 4K HDR",
                )
            )
        assertEquals("d.imdb", resAll.spec.id)
        assertEquals(DirectorMatchPriority.IMDB_ID, resAll.priority)

        // Only TMDB + Title -> TMDB wins
        val resTmdb =
            checkNotNull(
                matchBestDirectorScript(
                    listOf(titleOnly, tmdbMatch),
                    ExternalMediaIds(imdbId = "", tmdbId = "movie:157336"),
                    "Interstellar (2014)",
                )
            )
        assertEquals("d.tmdb", resTmdb.spec.id)
        assertEquals(DirectorMatchPriority.TMDB_ID, resTmdb.priority)

        // Only Title (including safe literal fallback for invalid regex) -> Title matches
        val resTitle =
            checkNotNull(
                matchBestDirectorScript(
                    listOf(titleOnly),
                    null,
                    "Special [invalid-regex Cut",
                )
            )
        assertEquals("d.title", resTitle.spec.id)
        assertEquals(DirectorMatchPriority.TITLE_PATTERN, resTitle.priority)
    }

    @Test
    fun timelineBinarySearch_chapterCuesAndPreloadAtTMinus15SecondsWorkDeterministically() {
        val script =
            interstellarScript().let { base ->
                base.copy(
                    cues =
                        base.cues +
                            DirectorCue(
                                id = "chapter_docking",
                                startMs = 150_000L,
                                chapterPattern = "Docking|对接",
                                sceneId = SCENE_ID_PURE_BLACK,
                            )
                )
            }
        val engine = SceneDirectorEngine(script)
        val installed = setOf(SCENE_ID_GRAND_CINEMA, "sample.architectural_hall", SCENE_ID_PURE_BLACK)

        // Initial cue at t = 0 switches immediately
        val e0 = engine.evaluate(positionMs = 0L, nowMs = 1_000L, installedSceneIds = installed)
        assertEquals("act1_earth", e0.switchToCue?.id)
        assertNull(e0.preloadSceneId)

        // At t = 104_000 ms (16s before act2 @ 120_000 ms): not yet within T-15s window
        val e16 = engine.evaluate(positionMs = 104_000L, nowMs = 2_000L, installedSceneIds = installed)
        assertNull(e16.preloadSceneId)
        assertNull(e16.switchToCue)

        // Note: jump from 0 -> 104_000 triggered 600ms debounce; advance steady playback past 600ms
        // At t = 105_000 ms (exactly T - 15s before act2 @ 120_000 ms): triggers silent preload ONCE!
        val e15 = engine.evaluate(positionMs = 105_000L, nowMs = 2_700L, installedSceneIds = installed)
        assertEquals("sample.architectural_hall", e15.preloadSceneId)
        assertNull(e15.switchToCue)

        // Subsequent tick at t = 106_000 ms does NOT re-trigger preload
        val e14 = engine.evaluate(positionMs = 106_000L, nowMs = 3_700L, installedSceneIds = installed)
        assertNull(e14.preloadSceneId)

        // Smooth contiguous playback crosses 120_000 ms -> switches cleanly to act2_endurance
        val e119 = engine.evaluate(positionMs = 119_000L, nowMs = 4_700L, installedSceneIds = installed)
        assertNull(e119.switchToCue)
        // Advance past jump debounce from 106k -> 119k (13s jump)
        val e120 = engine.evaluate(positionMs = 120_500L, nowMs = 5_400L, installedSceneIds = installed)
        assertEquals("act2_endurance", e120.switchToCue?.id)

        // Chapter cue matches when chapter title contains "Docking" at >= 150_000 ms
        val chapters = listOf(Chapter("Intro", 0L), Chapter("No Time for Caution - Docking", 150_000L))
        assertEquals("No Time for Caution - Docking", resolveChapterTitleAt(chapters, 160_000L))
        val eChap =
            engine.evaluate(
                positionMs = 152_000L,
                chapterTitle = resolveChapterTitleAt(chapters, 152_000L),
                nowMs = 6_200L,
                installedSceneIds = installed,
            )
        // Jump from 120.5s -> 152s triggers 600ms debounce, settle at +600ms:
        assertTrue(eChap.pendingDebounce)
        assertNull(eChap.switchToCue)
        val eChapSettled =
            engine.evaluate(
                positionMs = 152_600L,
                chapterTitle = resolveChapterTitleAt(chapters, 152_600L),
                nowMs = 6_850L,
                installedSceneIds = installed,
            )
        assertEquals("chapter_docking", eChapSettled.switchToCue?.id)
    }

    @Test
    fun seekScrubDebounce_holdsSwitchesFor600msAndCommitsSingleFinalCue() {
        val engine = SceneDirectorEngine(interstellarScript())
        val installed = setOf(SCENE_ID_GRAND_CINEMA, "sample.architectural_hall", "community.gargantua")

        assertEquals("act1_earth", engine.evaluate(0L, nowMs = 100L, installedSceneIds = installed).switchToCue?.id)

        // User drags seekbar across act2 and act3 -> zero switches emitted while scrubbing
        val s1 = engine.evaluate(130_000L, nowMs = 200L, isScrubbing = true, installedSceneIds = installed)
        val s2 = engine.evaluate(310_000L, nowMs = 350L, isScrubbing = true, installedSceneIds = installed)
        assertNull(s1.switchToCue)
        assertTrue(s1.pendingDebounce)
        assertNull(s2.switchToCue)
        assertTrue(s2.pendingDebounce)

        // Release scrub at t=310_000ms (nowMs=400ms): still debounced at 350+599 = 949ms
        val wait1 = engine.evaluate(310_000L, nowMs = 700L, isScrubbing = false, installedSceneIds = installed)
        val wait2 = engine.evaluate(310_200L, nowMs = 949L, isScrubbing = false, installedSceneIds = installed)
        assertNull(wait1.switchToCue)
        assertNull(wait2.switchToCue)
        assertTrue(wait2.pendingDebounce)

        // Once 600ms elapsed since last scrub/jump (350 + 600 = 950ms), emits ONE switch straight to act3!
        val settled = engine.evaluate(310_300L, nowMs = 950L, isScrubbing = false, installedSceneIds = installed)
        assertFalse(settled.pendingDebounce)
        assertEquals("act3_gargantua", settled.switchToCue?.id)
    }

    @Test
    fun userSovereigntyAndMissingSceneDegradation_protectViewerControlAndNeverError() {
        val engine = SceneDirectorEngine(interstellarScript())
        // community.gargantua is NOT installed!
        val installed = setOf(SCENE_ID_GRAND_CINEMA, "sample.architectural_hall")

        assertEquals("act1_earth", engine.evaluate(0L, nowMs = 1_000L, installedSceneIds = installed).switchToCue?.id)

        // Jump to act3 (missing scene) & settle debounce -> emits missingSceneId ONCE, stays on current scene
        engine.evaluate(305_000L, nowMs = 2_000L, installedSceneIds = installed)
        val miss1 = engine.evaluate(305_600L, nowMs = 2_700L, installedSceneIds = installed)
        assertNull(miss1.switchToCue)
        assertEquals("community.gargantua", miss1.missingSceneId)
        // Deduplicated on next tick
        val miss2 = engine.evaluate(306_000L, nowMs = 3_100L, installedSceneIds = installed)
        assertNull(miss2.missingSceneId)

        // User manually selects a scene -> director immediately yields control for this session
        engine.onUserManualSceneChange()
        assertTrue(engine.userOverrodeSession)
        val afterManual = engine.evaluate(125_000L, nowMs = 5_000L, installedSceneIds = installed)
        assertNull(afterManual.switchToCue)
        assertTrue(afterManual.userOverrode)

        // Explicit resume hands control back and re-syncs current cue cleanly
        engine.resumeAutoControl()
        val resumed = engine.evaluate(125_500L, nowMs = 6_000L, installedSceneIds = installed)
        assertEquals("act2_endurance", resumed.switchToCue?.id)

        // Master toggle OFF suppresses all automatic switches
        engine.setEnabled(false)
        val disabled = engine.evaluate(0L, nowMs = 8_000L, installedSceneIds = installed)
        assertNull(disabled.switchToCue)
        assertFalse(disabled.enabled)
    }

    @Test
    fun directorManager_validatesPersistsMatchesAndRespectsLegacyPrefsDefault() {
        val mgr =
            SceneDirectorManager(
                directorsRootDir = tmp.newFolder("directors"),
                currentAppVersion = "1.0.58",
            )
        val json =
            """
            {
              "id": "community.interstellar_director",
              "type": "director",
              "name": "星际穿越 · 导演轨",
              "version": "1.0.0",
              "apiVersion": 1,
              "minAppVersion": "1.0.58",
              "requiredHostCapabilities": ["stage_scene", "scene_director"],
              "match": {
                "tmdbIds": ["157336"],
                "imdbIds": ["tt0816692"],
                "titlePatterns": ["Interstellar"]
              },
              "cues": [
                { "id": "c1", "startMs": 0, "sceneId": "builtin.grand_cinema", "seatId": "middle_floor" },
                { "id": "c2", "startMs": 60000, "sceneId": "sample.architectural_hall", "seatParams": { "row": "back", "level": "balcony" } }
              ]
            }
            """.trimIndent()
        val rec = mgr.importFromRawJson(json)
        assertEquals("community.interstellar_director", rec.spec.id)
        assertEquals(2, rec.spec.cues.size)
        assertEquals(64, rec.sha256.length)

        val matched = mgr.findBestMatch(ExternalMediaIds(imdbId = "tt0816692"), "Unknown Title")
        assertNotNull(matched)
        assertEquals(DirectorMatchPriority.IMDB_ID, matched!!.priority)

        // Incompatible future version rejected cleanly
        val futureJson = json.replace("\"1.0.58\"", "\"3.0.0\"")
        assertThrows(Failure::class.java) { mgr.importFromRawJson(futureJson) }

        assertTrue(mgr.uninstall("community.interstellar_director"))
        assertTrue(mgr.listInstalled().isEmpty())

        // Legacy GlobalCinemaPrefs JSON without sceneDirectorEnabled defaults to true
        val legacyPrefs = checkNotNull(parseGlobalCinemaPrefsJson("""{"pureBlack":false}"""))
        assertTrue(legacyPrefs.sceneDirectorEnabled)
    }
}

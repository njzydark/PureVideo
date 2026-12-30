package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.Section
import dev.njzy.purevideo.ui.BrowsePlacementPreference
import dev.njzy.purevideo.ui.DEFAULT_BROWSE_PLACEMENT_OFFSET_DP
import dev.njzy.purevideo.ui.LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP
import dev.njzy.purevideo.ui.PullReleaseOutcome
import dev.njzy.purevideo.ui.SharedArtLoads
import dev.njzy.purevideo.ui.mergePageEntries
import dev.njzy.purevideo.ui.mergePaginatedSections
import dev.njzy.purevideo.ui.resolveArtCandidateUrls
import dev.njzy.purevideo.ui.resolveArtDecodeMaxDim
import dev.njzy.purevideo.ui.resolveBrowsePlacementOffsetDp
import dev.njzy.purevideo.ui.resolvePullReleaseOutcome
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MainlineFixesTest {

    @Test
    fun pullToRefresh_deduplicatesPointerUpAndPreFlingInSameGesture() {
        val first =
            resolvePullReleaseOutcome(
                enabled = true,
                isRefreshing = false,
                pullPx = 110f,
                triggerPx = 82f,
                justReleasedPull = false,
            )
        assertEquals(PullReleaseOutcome.TRIGGER_AND_REBOUND, first)

        val duplicatePreFling =
            resolvePullReleaseOutcome(
                enabled = true,
                isRefreshing = false,
                pullPx = 110f,
                triggerPx = 82f,
                justReleasedPull = true,
            )
        assertEquals(PullReleaseOutcome.NONE, duplicatePreFling)
    }

    @Test
    fun sharedArtLoads_deduplicatesConcurrentReadersAndCancelsWhenAllLeave() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val loads = SharedArtLoads<String>(scope)
            val invocations = AtomicInteger(0)
            val gate = CompletableDeferred<Unit>()
            val a = async {
                loads.await("k1") {
                    invocations.incrementAndGet()
                    gate.await()
                    "bmp-1"
                }
            }
            val b = async {
                loads.await("k1") {
                    invocations.incrementAndGet()
                    gate.await()
                    "bmp-1"
                }
            }
            delay(30)
            gate.complete(Unit)
            assertEquals("bmp-1", a.await())
            assertEquals("bmp-1", b.await())
            assertEquals(1, invocations.get())

            // When all readers cancel while in-flight, the shared decode job must also cancel.
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Boolean>()
            val job = launch {
                loads.await("k2") {
                    started.complete(Unit)
                    try {
                        delay(5_000)
                        "never"
                    } catch (e: CancellationException) {
                        cancelled.complete(true)
                        throw e
                    }
                }
            }
            started.await()
            job.cancel()
            job.join()
            assertTrue(cancelled.await())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun mergePageEntries_preservesOrderAndDeduplicatesIds() {
        val prev = listOf(Entry("a", "A"), Entry("b", "B"))
        val next = listOf(Entry("b", "B-dup"), Entry("c", "C"), Entry("a", "A-dup"), Entry("d", "D"))
        val merged = mergePageEntries(prev, next)
        assertEquals(listOf("a", "b", "c", "d"), merged.map { it.id })
        assertEquals("B", merged[1].name)
    }

    @Test
    fun mergePaginatedSections_isolatesMultiSectionAndNeverWipesOnEmptyNextPage() {
        val ch1 = Entry("UC001", "Channel 1", folder = true, itemType = "Channel")
        val ch2 = Entry("UC002", "Channel 2", folder = true, itemType = "Channel")
        val v1 = Entry("vid1", "Video 1")
        val v2 = Entry("vid2", "Video 2")
        val v3 = Entry("vid3", "Video 3")

        val page1 =
            listOf(
                Section("相关频道", listOf(ch1), wide = true, action = "detail", grid = false),
                Section("相关视频", listOf(v1, v2), wide = true, action = "detail", grid = true),
            )

        // 1. Page 2 returns both sections: channels merge into channels, videos merge into videos (zero cross-contamination)
        val page2Both =
            listOf(
                Section("相关频道", listOf(ch1, ch2), wide = true, action = "detail", grid = false),
                Section("相关视频", listOf(v2, v3), wide = true, action = "detail", grid = true),
            )
        val mergedBoth = mergePaginatedSections(page1, page2Both)
        assertEquals(listOf("相关频道", "相关视频"), mergedBoth.map { it.name })
        assertEquals(listOf("UC001", "UC002"), mergedBoth[0].entries.map { it.id })
        assertEquals(listOf("vid1", "vid2", "vid3"), mergedBoth[1].entries.map { it.id })

        // 2. Page 2 returns only videos (WEB search common case): existing top "相关频道" stays intact
        val page2VideosOnly =
            listOf(Section("相关视频", listOf(v3), wide = true, action = "detail", grid = true))
        val mergedVideosOnly = mergePaginatedSections(page1, page2VideosOnly)
        assertEquals(listOf("相关频道", "相关视频"), mergedVideosOnly.map { it.name })
        assertEquals(listOf("UC001"), mergedVideosOnly[0].entries.map { it.id })
        assertEquals(listOf("vid1", "vid2", "vid3"), mergedVideosOnly[1].entries.map { it.id })

        // 3. Empty next page (end of results / all filtered out): NEVER wipes previous sections!
        assertEquals(mergedBoth, mergePaginatedSections(mergedBoth, emptyList()))
        assertEquals(
            mergedBoth,
            mergePaginatedSections(mergedBoth, listOf(Section("相关视频", emptyList()))),
        )

        // 4. Classic single-section unnamed feed merges cleanly in place
        val single1 = listOf(Section("", listOf(v1), wide = true, action = "detail", grid = true))
        val single2 = listOf(Section("", listOf(v1, v2), wide = true, action = "detail", grid = true))
        val mergedSingle = mergePaginatedSections(single1, single2)
        assertEquals(1, mergedSingle.size)
        assertEquals(listOf("vid1", "vid2"), mergedSingle[0].entries.map { it.id })
    }

    @Test
    fun browsePlacementOffset_expandsRightClearanceForAnySourceWithLeftRail() {
        assertEquals(
            LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP,
            resolveBrowsePlacementOffsetDp(BrowsePlacementPreference.RIGHT, Kind.BILI, hasLeftRail = false),
        )
        assertEquals(
            LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP,
            resolveBrowsePlacementOffsetDp(BrowsePlacementPreference.RIGHT, Kind.EMBY, hasLeftRail = true),
        )
        assertEquals(
            DEFAULT_BROWSE_PLACEMENT_OFFSET_DP,
            resolveBrowsePlacementOffsetDp(BrowsePlacementPreference.RIGHT, Kind.EMBY, hasLeftRail = false),
        )
        assertEquals(
            DEFAULT_BROWSE_PLACEMENT_OFFSET_DP,
            resolveBrowsePlacementOffsetDp(BrowsePlacementPreference.LEFT, Kind.EMBY, hasLeftRail = true),
        )
    }

    @Test
    fun artDecodeMaxDim_upgradesGeneralWideAndBackdropCovers() {
        assertEquals(2048, resolveArtDecodeMaxDim("https://emby.local/Items/1/Images/Backdrop/0"))
        assertEquals(2048, resolveArtDecodeMaxDim("https://cdn.example/banner_1600w.jpg"))
        assertEquals(1280, resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/hq720.jpg"))
        assertEquals(1280, resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/maxresdefault.jpg"))
        assertEquals(1280, resolveArtDecodeMaxDim("https://i.ytimg.com/vi/abc/hq720_live.jpg?sqp=1"))
        assertEquals(1280, resolveArtDecodeMaxDim("https://cdn.example/sddefault.jpg"))
        assertEquals(960, resolveArtDecodeMaxDim("https://example.com/poster.jpg"))
        assertEquals(960, resolveArtDecodeMaxDim("https://i0.hdslb.com/bfs/archive/cover.jpg"))
    }

    @Test
    fun artFallbackCandidates_deduplicateAndFallbackCleanlyWithSharedArtLoads() = runBlocking {
        val defaultEntry = Entry(id = "e1", name = "Default")
        assertEquals("", defaultEntry.artFallback)

        val fallbackEntry =
            Entry(
                id = "e2",
                name = "HD Cover",
                art = "https://cdn.example/cover_hd.jpg",
                artFallback = "https://cdn.example/cover_sd.jpg",
            )
        assertEquals(
            "https://cdn.example/cover_hd.jpg" to "https://cdn.example/cover_sd.jpg",
            resolveArtCandidateUrls(fallbackEntry.art, fallbackEntry.artFallback),
        )
        assertEquals(
            "https://cdn.example/cover_sd.jpg" to "",
            resolveArtCandidateUrls("", fallbackEntry.artFallback),
        )
        assertEquals(
            "https://cdn.example/same.jpg" to "",
            resolveArtCandidateUrls("https://cdn.example/same.jpg", "https://cdn.example/same.jpg"),
        )
        assertEquals("" to "", resolveArtCandidateUrls("", ""))

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val loads = SharedArtLoads<String?>(scope)
            val (primary, secondary) = resolveArtCandidateUrls(fallbackEntry.art, fallbackEntry.artFallback)
            val resolved =
                loads.await(primary) { null }
                    ?: secondary.takeIf { it.isNotBlank() }?.let { fb -> loads.await(fb) { "fallback-bitmap" } }
            assertEquals("fallback-bitmap", resolved)
        } finally {
            scope.cancel()
        }
    }
}

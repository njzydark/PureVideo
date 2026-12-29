package dev.njzy.purevideo

import dev.njzy.purevideo.core.model.Entry
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.ui.BrowsePlacementPreference
import dev.njzy.purevideo.ui.DEFAULT_BROWSE_PLACEMENT_OFFSET_DP
import dev.njzy.purevideo.ui.LEFT_RAIL_RIGHT_BROWSE_PLACEMENT_OFFSET_DP
import dev.njzy.purevideo.ui.PullReleaseOutcome
import dev.njzy.purevideo.ui.SharedArtLoads
import dev.njzy.purevideo.ui.mergePageEntries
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
}

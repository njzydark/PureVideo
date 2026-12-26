package dev.njzy.purevideo.ui

import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.ui.foundation.content.AttachmentPanelBuilder
import com.pico.spatial.ui.foundation.content.SpatialViewAttachments
import com.pico.spatial.ui.foundation.gesture.TargetEntity
import com.pico.spatial.ui.foundation.gesture.detectSpatialTapGesture
import com.pico.spatial.ui.platform.LocalSpatialContainerRecenterManager
import com.pico.spatial.ui.platform.SpatialContainerRecenterListener
import com.pico.spatial.ui.platform.LengthUnit
import com.pico.spatial.ui.platform.LocalPhysicalLengthConverter
import dev.njzy.purevideo.core.model.CinemaEnvMode
import dev.njzy.purevideo.core.model.DanmakuPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Bridge between the single Mixed Stage and the player's transparent window. */
internal object GrandCinema {
    private data class Layout(
        val geometry: CinemaRoomGeometry,
        val meshWidth: Float,
        val cropTop: Float,
        val cropBottom: Float,
    )
    private data class Presentation(val room: CinemaRoom, val session: Session, val layout: Layout)

    private var stage by mutableStateOf<CinemaRoomStage?>(null)
    private var showing by mutableStateOf<Presentation?>(null)
    private var borrowing: CinemaRoom? = null
    private var captionFallback by mutableStateOf<CinemaRoom?>(null)
    private var danmakuFallback by mutableStateOf<CinemaRoom?>(null)

    fun awaitingRoom(a: Session?): Boolean = a?.cinemaSeat != null && stage != null

    // Never project a cue into the near window while swapping output. Only fall back
    // to the window if the stage could not attach its caption panel.
    fun useWindowCaptions(a: Session): Boolean =
        !awaitingRoom(a) || (captionFallback != null && showing?.room === captionFallback)

    fun useWindowDanmaku(a: Session): Boolean =
        !awaitingRoom(a) || (danmakuFallback != null && showing?.room === danmakuFallback)

    @Composable
    fun SeatPicker(a: Session) {
        val seat = a.cinemaSeat ?: return
        ObsidianSegmentedControl(
            options = listOf("前排", "中排", "后排"),
            selectedIndex = seat.ordinal,
            onSelect = {
                a.cinemaSeat = CinemaSeat.entries[it]
                a.touch()
            },
        )
        ObsidianSectionHeader("高度")
        ObsidianSegmentedControl(
            options = listOf("池座", "楼座"),
            selectedIndex = a.cinemaLevel.ordinal,
            onSelect = {
                a.cinemaLevel = CinemaLevel.entries[it]
                a.touch()
            },
        )
        SettingToggleRow(
            title = "动态光影",
            checked = a.dynamicCinemaLight,
            subtitle = "地板与天花板随画面明暗和颜色变化",
        ) { enabled ->
            a.dynamicCinemaLight = enabled
            a.touch()
        }
    }

    @Composable
    fun rememberStage(blackReady: Boolean): (SpatialViewContent, Entity, Entity) -> Unit {
        var host by remember { mutableStateOf<CinemaRoomStage?>(null) }
        val ready = host
        if (ready != null && blackReady && CinemaEnvironmentState.target.mode == CinemaEnvMode.PURE_BLACK) {
            val recenter = LocalSpatialContainerRecenterManager.current
            DisposableEffect(ready, recenter) {
                stage = ready
                // The system just reset the Stage origin. Discard the old correction too.
                val listener = object : SpatialContainerRecenterListener {
                    override fun onRecenter() {
                        val active = showing?.takeIf { it.room.stage === ready } ?: return
                        val reset = CinemaOrigin()
                        active.session.cinemaOrigin = reset
                        active.room.align(reset)
                    }
                }
                recenter.register(listener)
                onDispose {
                    recenter.unregister(listener)
                    if (stage === ready) stage = null
                    borrowing?.takeIf { it.stage === ready }?.let { leave(it) }
                }
            }
        }
        return remember { { content, curtain, seal -> host = CinemaRoomStage(content, curtain, seal) } }
    }

    private fun leave(room: CinemaRoom) {
        if (borrowing === room) borrowing = null
        if (showing?.room === room) showing = null
        if (captionFallback === room) captionFallback = null
        if (danmakuFallback === room) danmakuFallback = null
        room.close()
    }

    @Composable
    fun Present(
        a: Session, window: SpatialViewContent, video: Entity, vignette: Entity?,
        width: Float, height: Float, cropTop: Float, cropBottom: Float, aiStereo: Boolean,
    ) {
        val host = stage ?: return
        val seat = a.cinemaSeat ?: return
        if (width <= 0f || height <= 0f) return
        val context = LocalContext.current
        val dynamic = a.dynamicCinemaLight
        val room = remember(host, window, video, vignette) { CinemaRoom(host, window, video, vignette) }
        val layout by rememberUpdatedState(Layout(cinemaRoom(seat, width / height, a.cinemaLevel), width, cropTop, cropBottom))
        DisposableEffect(room) { onDispose { leave(room) } }
        LaunchedEffect(room) {
            try {
                if (stage !== host || a.cinemaSeat == null) return@LaunchedEffect
                val initial = layout
                borrowing = room
                val origin = a.cinemaOrigin ?: room.entryOrigin().also { a.cinemaOrigin = it }
                room.enter(initial.geometry, initial.meshWidth, origin)
                // Most swaps are synchronous. Don't wait on a possibly paused window frame
                // clock to reveal a panel that already has the correct Stage coordinates.
                for (attempt in 0..6) {
                    if (borrowing !== room) return@LaunchedEffect
                    if (room.isAttached(initial.geometry, initial.meshWidth)) break
                    check(attempt < 6) { "Stage did not receive video at the requested size" }
                    delay(16L)
                }
                room.reveal()
                snapshotFlow { layout }.collectLatest { next ->
                    showing = Presentation(room, a, next)
                    room.moveTo(next.geometry, next.meshWidth)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w("PureVideoRoom", "Room setup failed", error)
                leave(room)
                a.cinemaRoomUnavailable = true
                Toast.makeText(context, "无法打开巨幕影厅，已恢复普通银幕", Toast.LENGTH_SHORT).show()
            }
        }
        if (showing?.room !== room) return
        val filter = remember(room, dynamic, a.t, aiStereo) {
            if (dynamic) RoomLightFilter(a.ambientField.get(), aiStereo) else null
        }
        val currentFilter by rememberUpdatedState(filter)
        LaunchedEffect(room, dynamic) {
            try {
                val (floor, ceiling) = withContext(Dispatchers.Default) {
                    CinemaRoomTextures.surface(false, dynamic) to CinemaRoomTextures.surface(true, dynamic)
                }
                try {
                    if (showing?.room !== room) return@LaunchedEffect
                    room.setLighting(layout.geometry, floor, ceiling, dynamic)
                } finally {
                    floor.recycle()
                    ceiling.recycle()
                }
                if (dynamic) {
                    var active = filter
                    while (showing?.room === room) {
                        if (active !== currentFilter) {
                            active = currentFilter
                            room.setLight(RoomLightFilter.idle)
                        }
                        val next = active?.update(a.ambientField.get(), SystemClock.elapsedRealtime(), a.playing)
                        if (next != null) room.setLight(next)
                        delay(40L)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                Log.w("PureVideoRoom", "Room light unavailable", error)
                if (dynamic) {
                    a.cinemaLightUnavailable = true
                    a.flashShortcutHud("已恢复静态光影")
                } else {
                    a.cinemaRoomUnavailable = true
                    Toast.makeText(context, "无法打开巨幕影厅，已恢复普通银幕", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    @Composable
    fun tapTarget(): Modifier {
        val current = showing ?: return Modifier
        val context = LocalContext.current
        return Modifier.pointerInput(context, current.room) {
            detectSpatialTapGesture(context, TargetEntity.hit(current.room.video)) {
                current.session.onScreenTap()
            }
        }
    }

    class SubtitlePanel(
        val content: AttachmentPanelBuilder.() -> Unit,
        val place: (SpatialViewAttachments) -> Unit,
    )

    /** The overhead strip travels with the film, but never has to redraw a full-screen caption panel. */
    @Composable
    fun subtitlePanel(): SubtitlePanel? {
        val current = showing ?: return null
        val (room, a, layout) = current
        val dm = danmakuOverlayPosition(a.t.source.kind, a.p)
        var hasSubtitles by remember(room) { mutableStateOf(false) }
        // Once subtitles start, keep the panel between cues so each line does not recreate a surface.
        val subtitles = hasSubtitles || a.cue.isNotEmpty() || a.assActive
        if (!hasSubtitles && subtitles) SideEffect { hasSubtitles = true }
        val captions = subtitles || dm == DanmakuPosition.ON_SCREEN
        if (!captions && dm == null) return null
        val g = layout.geometry
        val ratio = g.screenWidth / g.screenHeight
        val w = minOf(1280f, 1280f * ratio).dp
        val h = w / ratio
        val size = with(LocalDensity.current) { IntSize(w.roundToPx(), h.roundToPx()) }
        val meters = LocalPhysicalLengthConverter.current.dpToLength(w, LengthUnit.Meters)
        // A removed SDK attachment loses its Entity even if the next panel is the same size.
        val key = remember(room, size, captions) { Any() }
        val strip = if (dm == DanmakuPosition.ABOVE_SCREEN) g.danmakuStrip(h.value, a.p) else null
        val stripSize = strip?.let { IntSize(size.width, with(LocalDensity.current) { it.heightDp.dp.roundToPx() }) }
        val stripKey = remember(room, stripSize) { Any() }
        return SubtitlePanel(
            content = {
                if (captions) AttachmentPanel(key, size) {
                    Box(Modifier.fillMaxSize().pointerInput(a) {
                        detectTapGestures(onTap = { a.onScreenTap() })
                    }) {
                        Captions(a, w, h, layout.cropTop, layout.cropBottom)
                    }
                }
                if (stripSize != null) AttachmentPanel(stripKey, stripSize, AttachmentPanelComponent.Alignment.BOTTOM_CENTER) {
                    AboveScreenDanmaku(a, h.value)
                }
            },
            place = { attachments ->
                if (showing === current && captions) {
                    val attached = runCatching {
                        val panel = checkNotNull(attachments.entity(key))
                        room.placeCaptions(panel, layout.meshWidth / meters)
                    }.getOrElse {
                        Log.w("PureVideoRoom", "Using window captions", it)
                        false
                    }
                    captionFallback = if (attached) null else room
                }
                if (showing === current && strip != null) {
                    val attached = runCatching {
                        val panel = checkNotNull(attachments.entity(stripKey))
                        room.placeDanmaku(panel, g.screenWidth / meters, strip)
                    }.getOrElse {
                        Log.w("PureVideoRoom", "Using window danmaku", it)
                        false
                    }
                    danmakuFallback = if (attached) null else room
                }
            },
        )
    }
}

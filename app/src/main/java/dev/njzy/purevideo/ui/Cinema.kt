package dev.njzy.purevideo.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioManager
import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock.elapsedRealtime
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.Cue
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.common.text.CueGroup
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.text.TextRenderer
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.layout.zOffset
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.pico.spatial.ui.platform.LocalSpatialContainerStateOwner
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import dev.njzy.puremvc.MvcEngineStats
import dev.njzy.puremvc.MvcStreamLayout
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.plugin.PluginProgressReporter
import dev.njzy.purevideo.core.plugin.PluginSourceClient
import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.ResolvedCinemaSceneState
import dev.njzy.purevideo.core.scene.StageOrigin
import dev.njzy.purevideo.core.scene.applySceneSelectionToPrefs
import dev.njzy.purevideo.core.scene.director.DirectorCue
import dev.njzy.purevideo.core.scene.director.MatchedDirectorScript
import dev.njzy.purevideo.core.scene.director.SceneDirectorEngine
import dev.njzy.purevideo.core.scene.director.resolveChapterTitleAt
import dev.njzy.purevideo.core.scene.external.DeclarativeGlbScenePlugin
import dev.njzy.purevideo.core.scene.external.SceneLightingRuntimeOverride
import dev.njzy.purevideo.core.scene.external.SceneModelPreloadCache
import dev.njzy.purevideo.core.scene.projectSceneFallbackPrefs
import dev.njzy.purevideo.core.scene.resolveEffectiveSceneState
import dev.njzy.purevideo.core.scene.updateSceneParamInPrefs
import dev.njzy.purevideo.core.plugin.PluginStreamTransport
import dev.njzy.purevideo.core.plugin.buildPluginPlaybackTarget
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.core.source.bili.applyOptimisticInteraction
import dev.njzy.purevideo.core.source.bili.applyOptimisticReplyLike
import dev.njzy.purevideo.core.source.bili.biliColorHintForOption
import dev.njzy.purevideo.core.source.bili.isAudioDecodePlaybackError
import dev.njzy.purevideo.core.source.bili.isDecoderOrFormatPlaybackError
import dev.njzy.purevideo.core.source.bili.resolveInteractionOutcome
import dev.njzy.purevideo.core.source.bili.selectNextDecodeFallback
import dev.njzy.purevideo.player.*
import dev.njzy.purevideo.player.stereo.AiStereoLiveStats
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import kotlinx.coroutines.*

private val reports = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

/**
 * Computes the DisposableEffect key that keeps BOTH ExoPlayer and MvcPlaybackSession alive across
 * transient Surface swaps (`non-null -> null -> non-null` during Screen recomposition), preventing
 * catastrophic 3D MVC engine teardown and 47 GiB ISO cold rescans when toggling optical effects.
 */
fun resolvePlayerKeepAliveKey(useMvc: Boolean, hasInitialOutput: Boolean): Boolean =
    hasInitialOutput

const val SYSTEM_VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"

/** Converts Android AudioManager STREAM_MUSIC step [minStep..maxStep] to normalized [0f..1f]. */
fun systemVolumeStepToFraction(step: Int, maxStep: Int, minStep: Int = 0): Float {
    val safeMin = minStep.coerceAtLeast(0)
    val safeMax = maxStep.coerceAtLeast(safeMin + 1)
    val span = (safeMax - safeMin).toFloat()
    return ((step.coerceIn(safeMin, safeMax) - safeMin).toFloat() / span).coerceIn(0f, 1f)
}

/** Converts normalized [0f..1f] UI slider fraction to nearest Android STREAM_MUSIC step [minStep..maxStep]. */
fun fractionToSystemVolumeStep(fraction: Float, maxStep: Int, minStep: Int = 0): Int {
    val safeMin = minStep.coerceAtLeast(0)
    val safeMax = maxStep.coerceAtLeast(safeMin + 1)
    if (!fraction.isFinite()) return safeMin
    val span = safeMax - safeMin
    return (safeMin + (fraction.coerceIn(0f, 1f) * span).roundToInt()).coerceIn(safeMin, safeMax)
}

/** Resolves a safe non-zero step when unmuting from minStep (falls back to 50% if no prior step saved). */
fun resolveUnmuteVolumeStep(savedStep: Int, maxStep: Int, minStep: Int = 0): Int {
    val safeMin = minStep.coerceAtLeast(0)
    val safeMax = maxStep.coerceAtLeast(safeMin + 1)
    val minActive = (safeMin + 1).coerceAtMost(safeMax)
    return if (savedStep in minActive..safeMax) savedStep
    else (safeMin + (safeMax - safeMin) / 2).coerceAtLeast(minActive)
}

/** Computes effective displayed volume step factoring in AudioManager's stream mute state. */
fun computeEffectiveVolumeStep(
    rawStep: Int,
    isMuted: Boolean,
    minStep: Int = 0,
    maxStep: Int = 15,
): Int {
    val safeMin = minStep.coerceAtLeast(0)
    val safeMax = maxStep.coerceAtLeast(safeMin + 1)
    return if (isMuted) safeMin else rawStep.coerceIn(safeMin, safeMax)
}

class Session(val l: Library, initialTarget: PlaybackTarget) {
    val pluginProgressReporter: PluginProgressReporter? =
        if (initialTarget.source.isPlugin && !initialTarget.isLive) {
            PluginProgressReporter(
                itemId = initialTarget.item.id,
                durationMs = initialTarget.item.duration,
                trackingToken = initialTarget.pluginPlayback?.trackingToken.orEmpty(),
                scope = l.scope,
                onSubmit = { itemId, posMs, durMs, state, tok ->
                    runCatching {
                        PluginSourceClient(initialTarget.source, l.plugins).reportProgress(
                            itemId = itemId,
                            positionMs = posMs,
                            durationMs = durMs,
                            state = state,
                            trackingToken = tok,
                        )
                    }
                },
            )
        } else null
    private var pluginQualityJob: Job? = null
    private var triedSabrFallback = false
    private val triedSabrVideoItags = mutableSetOf<Int>()
    private val triedSabrAudioItags = mutableSetOf<Int>()
    var t by mutableStateOf(initialTarget)
    var p by mutableStateOf(
        resolveSessionInitialPrefs(
            loaded = l.vault.read(initialTarget),
            carriedPlaySpeed = l.pendingPlaySpeed.also { l.pendingPlaySpeed = null },
        ).let { base ->
            val pluginLiveChatDefault =
                initialTarget.source.kind == Kind.PLUGIN &&
                    initialTarget.isLive &&
                    l.plugins.getInstalled(initialTarget.source.pluginId.orEmpty())
                        ?.manifest
                        ?.capabilities
                        ?.liveChat == true
            if (pluginLiveChatDefault) base.copy(dm = true) else base
        }
    )
    // Session-local Stage scene fallback & movie-director override state (never clobbers Vault user defaults)
    internal var sceneStageUnavailable by mutableStateOf(false)
    internal var sceneSceneryUnavailable by mutableStateOf(false)
    internal var sceneDynamicLightUnavailable by mutableStateOf(false)
    internal var stageOrigin: StageOrigin? = null
    internal var directorOverrideSceneId by mutableStateOf<String?>(null)
    internal var directorOverrideSceneParams by mutableStateOf<Map<String, String>>(emptyMap())
    internal var directorLightingOverride by mutableStateOf<SceneLightingRuntimeOverride?>(null)
    internal var activeDirectorMatch by mutableStateOf<MatchedDirectorScript?>(null)
    internal var directorUserOverrode by mutableStateOf(false)
    internal var directorEngine: SceneDirectorEngine? = null
    internal val resolvedScene: ResolvedCinemaSceneState by derivedStateOf {
        // Touch registry revision so hot install/uninstall of `.pvscene.zip` recomposes immediately.
        l.sceneRegistryRevision
        val overrideId = directorOverrideSceneId
        val inputPrefs =
            if (!overrideId.isNullOrBlank()) {
                var merged = applySceneSelectionToPrefs(p, overrideId, registry = CinemaSceneRegistry.default)
                directorOverrideSceneParams.forEach { (k, v) ->
                    merged = updateSceneParamInPrefs(merged, overrideId, k, v, registry = CinemaSceneRegistry.default)
                }
                merged
            } else {
                p
            }
        resolveEffectiveSceneState(
            p = inputPrefs,
            registry = CinemaSceneRegistry.default,
            stageUnavailable = sceneStageUnavailable,
            sceneryUnavailable = sceneSceneryUnavailable,
            dynamicLightUnavailable = sceneDynamicLightUnavailable,
        )
    }
    internal val scenePrefs: Prefs by derivedStateOf {
        projectSceneFallbackPrefs(p, resolvedScene)
    }

    internal fun selectScene(sceneId: String, rememberedDim: Float = 0.60f) {
        // User manual selection immediately takes sovereignty over automatic director switches for this session.
        if (directorEngine != null) {
            directorEngine?.onUserManualSceneChange()
            directorUserOverrode = true
        }
        directorOverrideSceneId = null
        directorOverrideSceneParams = emptyMap()
        directorLightingOverride = null
        val nextPlugin = CinemaSceneRegistry.default.resolveOrFallback(sceneId, nativeSurface = p.native)
        if (!nextPlugin.metadata.ownsScreenGeometry) {
            stageOrigin = null
        }
        sceneStageUnavailable = false
        sceneSceneryUnavailable = false
        sceneDynamicLightUnavailable = false
        p =
            applySceneSelectionToPrefs(
                p = p,
                sceneId = nextPlugin.id,
                registry = CinemaSceneRegistry.default,
                rememberedDim = rememberedDim,
            )
        touch()
    }

    internal fun updateSceneParam(sceneId: String, key: String, value: String) {
        sceneDynamicLightUnavailable = false
        if (directorOverrideSceneId == sceneId) {
            val next = LinkedHashMap(directorOverrideSceneParams)
            next[key] = value
            directorOverrideSceneParams = next
        } else {
            p =
                updateSceneParamInPrefs(
                    p = p,
                    sceneId = sceneId,
                    key = key,
                    value = value,
                    registry = CinemaSceneRegistry.default,
                )
        }
        touch()
    }

    internal fun applyDirectorCue(cue: DirectorCue) {
        val nextPlugin = CinemaSceneRegistry.default.find(cue.canonicalSceneId) ?: return
        if (p.native && !nextPlugin.metadata.supportsNativeSurface) return
        if (!nextPlugin.metadata.ownsScreenGeometry) {
            stageOrigin = null
        }
        sceneStageUnavailable = false
        sceneSceneryUnavailable = false
        sceneDynamicLightUnavailable = false
        directorOverrideSceneId = nextPlugin.id
        directorOverrideSceneParams = cue.effectiveSceneParams()
        directorLightingOverride =
            cue.lighting?.let {
                SceneLightingRuntimeOverride(
                    gainMultiplier = it.gain ?: 1f,
                    tintHex = it.tintHex,
                )
            }
        flashShortcutHud("导演轨 · ${nextPlugin.metadata.title}")
    }

    internal fun setSceneDirectorEnabled(enabled: Boolean) {
        p = p.copy(sceneDirectorEnabled = enabled)
        l.updateSceneDirectorEnabled(enabled)
        directorEngine?.setEnabled(enabled)
        if (!enabled) {
            directorOverrideSceneId = null
            directorOverrideSceneParams = emptyMap()
            directorLightingOverride = null
        }
    }

    internal fun resumeSceneDirectorAuto() {
        directorUserOverrode = false
        directorEngine?.resumeAutoControl()
        flashShortcutHud("已恢复导演轨自动切厅")
    }
    var autoStereo by mutableStateOf(
        detectStereoOnOpen(
            isMvc3d = initialTarget.title?.stereo == true,
            name = initialTarget.item.name,
            url = initialTarget.url,
            tags = initialTarget.item.tags,
        )
    )
    var userSelectedStereoMode = false
    var output by mutableStateOf<Output?>(null)
    var exo by mutableStateOf<ExoPlayer?>(null)
    var activeRenderers: ScreenRenderers? = null
    var mvc by mutableStateOf<MvcPlaybackSession?>(null)
    var mvcStats by mutableStateOf<MvcEngineStats?>(null)
    var mvcNetworkDiag by mutableStateOf<MvcNetworkDiag?>(null)
    var mvcAudioPid by mutableIntStateOf(
        p.audio.removePrefix("pid:").toIntOrNull()
            ?: initialTarget.title?.audioTracks?.firstOrNull()?.pid
            ?: 0
    )
    var mvcPgsPid by mutableIntStateOf(
        p.text.removePrefix("pid:").toIntOrNull()
            ?: initialTarget.title?.pgsTracks?.firstOrNull()?.pid
            ?: 0
    )
    var mvcSpatialDiag by mutableStateOf("未确认")
    var activeSeasonId by mutableStateOf(initialTarget.selectedSeasonId)
    var seasonEpisodes by mutableStateOf(initialTarget.episodeQueue)
    var seasonEpisodesLoading by mutableStateOf(false)
    private var seasonFetchJob: Job? = null
    var time by mutableLongStateOf(if (initialTarget.isLive) 0L else (l.start ?: p.pos).coerceAtLeast(0L))
    var duration by mutableLongStateOf(if (initialTarget.isLive) 0L else (initialTarget.title?.duration ?: initialTarget.item.duration))
    var bufferedMs by mutableLongStateOf(0L)
    var seekPreviewFrame by mutableStateOf<SeekPreviewFrame?>(null)
    val liveSessionStartMonoMs: Long = elapsedRealtime()
    private var liveQualityJob: Job? = null

    fun currentLiveClockMs(): Long = (elapsedRealtime() - liveSessionStartMonoMs).coerceAtLeast(0L)
    var playing by mutableStateOf(true)
    var visible by mutableStateOf(true)
    var barIdle by mutableStateOf(false)
    var autoNextCountdownSec by mutableIntStateOf(0)
    var autoNextDismissedForKey by mutableStateOf("")
    var autoNextTriggeredForKey by mutableStateOf("")
    var locked by mutableStateOf(false)
    private val initialBiliDualWings =
        shouldAutoOpenBiliDualWings(
            isBili = initialTarget.source.kind == Kind.BILI,
            isLive = initialTarget.isLive,
            biliDualWingsPref = p.biliDualWings,
        )
    private val initialPluginCaps =
        if (initialTarget.source.kind == Kind.PLUGIN) {
            l.plugins.getInstalled(initialTarget.source.pluginId.orEmpty())?.manifest?.capabilities
                ?: dev.njzy.purevideo.core.plugin.PluginCapabilities()
        } else {
            dev.njzy.purevideo.core.plugin.PluginCapabilities()
        }
    private val initialPluginDualWings =
        shouldAutoOpenPluginDualWings(
            isPlugin = initialTarget.source.kind == Kind.PLUGIN,
            isLive = initialTarget.isLive,
            supportsDualWings =
                initialPluginCaps.comments || initialPluginCaps.detail || initialPluginCaps.interactions,
            pluginDualWingsPref = p.pluginDualWings,
        )
    var panel by mutableStateOf(
        when {
            initialBiliDualWings -> "评论"
            initialPluginDualWings ->
                when {
                    initialPluginCaps.comments -> "评论"
                    initialTarget.videoOptions.isNotEmpty() -> "画质"
                    else -> "银幕"
                }
            else -> ""
        }
    )
    var leftPanel by mutableStateOf(if (initialBiliDualWings || initialPluginDualWings) "详情" else "")
    var error by mutableStateOf("")
    var loading by mutableStateOf(true)
    var retrying by mutableStateOf(false)
    var retryStatus by mutableStateOf("")
    var speedBps by mutableLongStateOf(0L)
    val pendingSeek = PendingSeekTracker()
    var pendingSeekActive by mutableStateOf(false)
    val uidBandwidthSampler = BandwidthMeterSampler()
    private var lastUidBandwidthSampleAtMs = 0L
    private var cachedUidSpeedBps = 0L
    val bufferingHudTracker = BufferingHudDebounceTracker()
    var bufferingHudVisible by mutableStateOf(false)
    var bufferingHudKind by mutableStateOf(BufferingHudKind.NONE)
    var danmakuList by mutableStateOf(listOf<Dan>())
    var danmakuLoading by mutableStateOf(false)
    val pluginCapabilities: dev.njzy.purevideo.core.plugin.PluginCapabilities
        get() =
            if (t.source.kind == Kind.PLUGIN) {
                l.plugins.getInstalled(t.source.pluginId.orEmpty())?.manifest?.capabilities
                    ?: dev.njzy.purevideo.core.plugin.PluginCapabilities()
            } else {
                dev.njzy.purevideo.core.plugin.PluginCapabilities()
            }
    val supportsSpatialDanmaku: Boolean
        get() =
            t.source.kind == Kind.BILI ||
                (t.source.kind == Kind.PLUGIN && t.isLive && pluginCapabilities.liveChat)
    val supportsPluginDualWings: Boolean
        get() =
            t.source.kind == Kind.PLUGIN &&
                (
                    (t.isLive && pluginCapabilities.liveChat) ||
                        (!t.isLive && (pluginCapabilities.comments || pluginCapabilities.detail || pluginCapabilities.interactions))
                )
    var pluginDetailHero by mutableStateOf<Entry?>(null)
    var pluginRelated by mutableStateOf(listOf<Entry>())
    var pluginMetaLoading by mutableStateOf(false)
    private var pluginDetailLoadedForId = ""
    private var pluginDetailJob: Job? = null
    var pluginInteraction by mutableStateOf<dev.njzy.purevideo.core.plugin.PluginInteractionState?>(null)
    var pluginInteractionBusy by mutableStateOf("")
    var pluginInteractionFeedback by mutableStateOf("")
    var pluginInteractionActionSeq by mutableIntStateOf(0)
    private var pluginInteractionLoadedForId = ""
    private val pluginCommentLikeInFlight = mutableSetOf<String>()
    var pluginComments by mutableStateOf(listOf<dev.njzy.purevideo.core.plugin.PluginComment>())
    var pluginCommentsTotal by mutableStateOf("")
    var pluginCommentsCursor by mutableStateOf("")
    var pluginCommentsHasMore by mutableStateOf(false)
    var pluginCommentsSort by mutableStateOf("top")
    var pluginCommentsSortOptions by mutableStateOf(listOf<dev.njzy.purevideo.core.plugin.PluginSortOption>())
    var pluginCommentsDisabled by mutableStateOf(false)
    var pluginCommentsLoading by mutableStateOf(false)
    var pluginCommentsError by mutableStateOf("")
    val pluginExpandedReplies = mutableStateMapOf<String, List<dev.njzy.purevideo.core.plugin.PluginComment>>()
    val pluginReplyCursors = mutableStateMapOf<String, String>()
    val pluginReplyLoading = mutableStateMapOf<String, Boolean>()
    private var pluginCommentsLoadedForId = ""
    private var pluginCommentsJob: Job? = null
    var pluginLiveChatMessages by mutableStateOf(listOf<dev.njzy.purevideo.core.plugin.PluginLiveChatMessage>())
    var pluginLiveChatEnded by mutableStateOf(false)
    var pluginLiveChatError by mutableStateOf("")
    private val seenPluginLiveChatIds = LinkedHashSet<String>()

    fun ensurePluginDetailLoaded() {
        if (t.source.kind != Kind.PLUGIN || t.isLive) return
        val id = t.item.id
        if (id.isBlank() || pluginDetailLoadedForId == id) return
        pluginDetailLoadedForId = id
        pluginDetailJob?.cancel()
        pluginMetaLoading = true
        pluginDetailJob =
            l.scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                                .page(nodeId = "", detail = t.item)
                        }
                    }
                if (t.item.id != id) return@launch
                pluginMetaLoading = false
                res.onSuccess { page ->
                    if (page.hero != null) pluginDetailHero = page.hero
                    val rel = page.sections.flatMap { it.entries }.filter { it.id != id }
                    if (rel.isNotEmpty()) pluginRelated = rel
                    if (page.pluginInteractions != null && pluginInteraction == null) {
                        pluginInteraction = page.pluginInteractions
                    }
                }
            }
    }

    fun playPluginRelated(item: Entry) {
        if (t.source.kind != Kind.PLUGIN) return
        save()
        if (started) {
            pluginProgressReporter?.reportTerminal(elapsedRealtime(), time, ended = false)
        }
        l.play(
            e = item,
            at = item.progress.takeIf { it > 0L },
            carrySpeed = sanitizePlaybackSpeed(p.playSpeed),
            sourceOverride = t.source,
        )
    }

    fun persistPluginDualWings(enabled: Boolean) {
        if (t.source.kind != Kind.PLUGIN || t.isLive) return
        if (p.pluginDualWings != enabled) {
            p = p.copy(pluginDualWings = enabled)
        }
        val existing = l.vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        if (existing.pluginDualWings != enabled) {
            l.vault.writeGlobalCinemaPrefs(existing.copy(pluginDualWings = enabled))
        }
    }

    fun togglePluginDualWings() {
        if (!supportsPluginDualWings) return
        activePopover = BottomPopover.NONE
        if (t.isLive) {
            leftWing(if (leftPanel.isEmpty()) "弹幕流" else "")
            return
        }
        val (nextLeft, nextRight, nextPersist) =
            resolvePluginDualWingsToggle(
                currentLeftPanel = leftPanel,
                currentRightPanel = panel,
                hasComments = pluginCapabilities.comments,
                hasQuality = t.videoOptions.isNotEmpty(),
            )
        leftPanel = nextLeft
        panel = nextRight
        persistPluginDualWings(nextPersist)
        if (nextLeft == "详情") {
            ensurePluginDetailLoaded()
            ensurePluginInteractionLoaded()
        }
        if (nextRight == "评论") {
            ensurePluginCommentsLoaded()
            ensurePluginInteractionLoaded()
        }
        touch()
    }

    fun ensurePluginInteractionLoaded() {
        if (t.source.kind != Kind.PLUGIN || !pluginCapabilities.interactions) return
        val id = t.item.id
        if (id.isBlank() || pluginInteractionLoadedForId == id) return
        pluginInteractionLoadedForId = id
        l.scope.launch {
            val loaded =
                withContext(Dispatchers.IO) {
                    runCatching {
                        dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                            .getInteractions(itemId = id, channelId = t.item.authorMid)
                    }.getOrNull()
                }
            if (loaded != null && t.item.id == id) {
                pluginInteraction = loaded
            }
        }
    }

    fun performPluginInteraction(action: String, nextActive: Boolean) {
        if (t.source.kind != Kind.PLUGIN || !pluginCapabilities.interactions) return
        if (pluginInteractionBusy.isNotEmpty()) return
        val prev = pluginInteraction
        val id = t.item.id
        val chId = prev?.channelId?.ifBlank { t.item.authorMid } ?: t.item.authorMid
        // Optimistic update so Bilibili-parity spatial burst triggers immediately on tap when signed in
        val optimistic =
            if (prev != null && !prev.requiresAuth) {
                when (action) {
                    "like" -> prev.copy(liked = nextActive)
                    "subscribe" -> prev.copy(subscribed = nextActive)
                    "save" -> prev.copy(saved = nextActive)
                    else -> prev
                }
            } else null
        if (optimistic != null) {
            pluginInteraction = optimistic
            pluginInteractionActionSeq++
        }
        pluginInteractionBusy = action
        pluginInteractionFeedback = ""
        l.scope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching {
                        dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                            .performAction(action = action, itemId = id, channelId = chId, active = nextActive)
                    }
                }
            pluginInteractionBusy = ""
            res.onSuccess { act ->
                if (t.item.id == id) {
                    if (act.state != null) {
                        pluginInteraction = act.state
                        if (optimistic == null && act.ok) pluginInteractionActionSeq++
                    } else if (!act.ok && prev != null) {
                        pluginInteraction = prev
                    }
                }
                val feedbackMsg =
                    resolvePluginActionFeedbackMessage(
                        action = action,
                        ok = act.ok,
                        requiresAuth = act.requiresAuth,
                        rawMessage = act.message,
                    )
                if (feedbackMsg.isNotBlank()) {
                    flashShortcutHud(feedbackMsg)
                }
            }.onFailure { err ->
                if (t.item.id == id && prev != null) pluginInteraction = prev
                val msg = (err as? Failure)?.label ?: err.message.orEmpty()
                if (msg.isNotBlank()) flashShortcutHud(msg)
            }
            touch()
        }
    }

    fun togglePluginCommentLike(
        comment: dev.njzy.purevideo.core.plugin.PluginComment,
        parentCommentId: String? = null,
    ) {
        if (t.source.kind != Kind.PLUGIN) return
        if (!pluginCommentLikeInFlight.add(comment.id)) return
        val nextLiked = !comment.liked
        val updated =
            comment.copy(
                liked = nextLiked,
                likeCountText = adjustPluginCommentLikeCount(comment.likeCountText, comment.liked, nextLiked),
            )
        fun replace(item: dev.njzy.purevideo.core.plugin.PluginComment) {
            if (parentCommentId == null) {
                pluginComments = pluginComments.map { if (it.id == item.id) item else it }
            } else {
                val cur = pluginExpandedReplies[parentCommentId] ?: return
                pluginExpandedReplies[parentCommentId] = cur.map { if (it.id == item.id) item else it }
            }
        }
        replace(updated)
        touch()
        val videoId = t.item.id
        l.scope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching {
                        dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                            .performAction(
                                action = "like_comment",
                                itemId = videoId,
                                channelId = comment.id,
                                active = nextLiked,
                            )
                    }
                }
            res.onSuccess { act ->
                if (act.requiresAuth) {
                    replace(comment)
                    flashShortcutHud(act.message.ifBlank { "请先登录账号后再点赞评论" })
                } else if (!act.ok && act.message.isNotBlank() && !act.message.contains("不支持")) {
                    replace(comment)
                    flashShortcutHud(act.message)
                }
            }.onFailure {
                // Keep optimistic toggle only if plugin lacks remote comment-like endpoint; otherwise rollback
            }
            pluginCommentLikeInFlight.remove(comment.id)
        }
    }

    fun ensurePluginCommentsLoaded() {
        if (t.source.kind != Kind.PLUGIN || t.isLive || !pluginCapabilities.comments) return
        val id = t.item.id
        if (id.isBlank() || pluginCommentsLoadedForId == id) return
        pluginCommentsLoadedForId = id
        pluginComments = emptyList()
        pluginCommentsTotal = ""
        pluginCommentsCursor = ""
        pluginCommentsHasMore = false
        pluginCommentsDisabled = false
        pluginCommentsError = ""
        pluginExpandedReplies.clear()
        pluginReplyCursors.clear()
        loadPluginComments(sort = pluginCommentsSort, cursor = "", append = false)
    }

    fun switchPluginCommentsSort(sortId: String) {
        if (pluginCommentsSort == sortId && pluginComments.isNotEmpty()) return
        pluginCommentsSort = sortId
        pluginExpandedReplies.clear()
        pluginReplyCursors.clear()
        loadPluginComments(sort = sortId, cursor = "", append = false)
        touch()
    }

    fun loadPluginComments(sort: String, cursor: String, append: Boolean) {
        if (t.source.kind != Kind.PLUGIN || !pluginCapabilities.comments) return
        val id = t.item.id
        if (id.isBlank()) return
        if (!append) pluginCommentsJob?.cancel()
        pluginCommentsLoading = true
        pluginCommentsError = ""
        pluginCommentsJob =
            l.scope.launch {
                val res =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                                .getComments(itemId = id, sort = sort, cursor = cursor)
                        }
                    }
                if (t.item.id != id) return@launch
                pluginCommentsLoading = false
                res.onSuccess { page ->
                    if (page.sortOptions.isNotEmpty()) pluginCommentsSortOptions = page.sortOptions
                    if (page.totalText.isNotBlank()) pluginCommentsTotal = page.totalText
                    pluginCommentsDisabled = page.commentsDisabled
                    pluginCommentsCursor = page.cursor
                    pluginCommentsHasMore = page.hasMore && page.cursor.isNotBlank()
                    if (append) {
                        val seen = pluginComments.mapTo(HashSet()) { it.id }
                        pluginComments = pluginComments + page.items.filter { seen.add(it.id) }
                    } else {
                        pluginComments = page.items
                    }
                }.onFailure { err ->
                    pluginCommentsError = (err as? Failure)?.label ?: err.message.orEmpty().ifBlank { "评论加载失败" }
                }
            }
    }

    fun loadPluginSubReplies(
        comment: dev.njzy.purevideo.core.plugin.PluginComment,
        append: Boolean,
    ) {
        if (t.source.kind != Kind.PLUGIN || pluginReplyLoading[comment.id] == true) return
        val cur = if (append) pluginReplyCursors[comment.id].orEmpty() else comment.replyCursor
        if (cur.isBlank()) return
        val id = t.item.id
        pluginReplyLoading[comment.id] = true
        l.scope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching {
                        dev.njzy.purevideo.core.plugin.PluginSourceClient(t.source, l.plugins)
                            .getCommentReplies(itemId = id, commentId = comment.id, cursor = cur)
                    }
                }
            pluginReplyLoading[comment.id] = false
            res.onSuccess { page ->
                if (t.item.id != id) return@onSuccess
                val existing = if (append) pluginExpandedReplies[comment.id].orEmpty() else emptyList()
                val seen = existing.mapTo(HashSet()) { it.id }
                pluginExpandedReplies[comment.id] = existing + page.items.filter { seen.add(it.id) }
                pluginReplyCursors[comment.id] = if (page.hasMore) page.cursor else ""
            }
        }
    }

    fun appendPluginLiveChatBatch(batch: dev.njzy.purevideo.core.plugin.PluginLiveChatBatch) {
        val fresh =
            batch.messages.filter { msg ->
                if (seenPluginLiveChatIds.contains(msg.id)) false
                else {
                    seenPluginLiveChatIds.add(msg.id)
                    if (seenPluginLiveChatIds.size > 600) {
                        val iter = seenPluginLiveChatIds.iterator()
                        if (iter.hasNext()) {
                            iter.next()
                            iter.remove()
                        }
                    }
                    true
                }
            }
        if (fresh.isNotEmpty()) {
            pluginLiveChatMessages = (pluginLiveChatMessages + fresh).takeLast(300)
            val newDans =
                mapPluginLiveChatToDanmaku(
                    messages = fresh,
                    baseClockMs = currentLiveClockMs(),
                    pollIntervalMs = batch.pollIntervalMs,
                )
            if (newDans.isNotEmpty()) {
                danmakuList = (danmakuList + newDans).takeLast(360)
            }
        }
        if (batch.ended) {
            pluginLiveChatEnded = true
            if (batch.message.isNotBlank()) pluginLiveChatError = batch.message
        }
    }

    fun resetPluginLiveChat() {
        seenPluginLiveChatIds.clear()
        pluginLiveChatMessages = emptyList()
        pluginLiveChatEnded = false
        pluginLiveChatError = ""
    }
    var replyMode by mutableIntStateOf(3)
    var replies by mutableStateOf(listOf<BiliReply>())
    var replyTotal by mutableIntStateOf(0)
    var replyNextOffset by mutableStateOf("")
    var replyIsEnd by mutableStateOf(false)
    var replyLoading by mutableStateOf(false)
    var replyError by mutableStateOf("")
    val expandedSubReplies = mutableStateMapOf<Long, List<BiliReply>>()
    val subReplyHasMore = mutableStateMapOf<Long, Boolean>()
    val subReplyPage = mutableStateMapOf<Long, Int>()
    val subReplyLoading = mutableStateMapOf<Long, Boolean>()
    var biliDetailHero by mutableStateOf<Entry?>(null)
    var biliDetailMeta by mutableStateOf<BiliVideoDetailMeta?>(null)
    var biliParts by mutableStateOf(listOf<Entry>())
    var biliSeasonTitle by mutableStateOf("")
    var biliSeasonEpisodes by mutableStateOf(listOf<Entry>())
    var biliRelated by mutableStateOf(listOf<Entry>())
    var biliMetaLoading by mutableStateOf(false)
    var biliMetaLoaded by mutableStateOf(false)
    var biliInteraction by
        mutableStateOf(
            l.cachedBiliInteraction(initialTarget.source.id, initialTarget.item.id)
                ?: EntryInteractionState()
        )
    var biliInteractionBusy by mutableStateOf(false)
    var biliCoinPickerOpen by mutableStateOf(false)
    var biliFavSheetOpen by mutableStateOf(false)
    var biliInteractionActionSeq by mutableIntStateOf(0)
    var biliInteractionFeedback by mutableStateOf("")
    var biliInteractionFeedbackSeq by mutableIntStateOf(0)
    private var biliInteractionLoadedBvid = ""
    private var biliInteractionGen = 0
    private val replyLikeInFlight = mutableSetOf<Long>()
    private var repliesLoadedForKey = ""
    private var lastBiliReportMs = 0L
    private var replyJob: Job? = null
    private var metaJob: Job? = null
    private val triedFallbackVideoUrls = mutableSetOf<String>()
    private val triedFallbackAudioIds = mutableSetOf<Int>()
    private val cdnHostHealth = CdnHostHealthRegistry()
    private val behindLiveWindowTracker = BehindLiveWindowRecoveryTracker()
    var info by mutableStateOf("未确认")
    private val resolutionTracker =
        VideoResolutionTracker(
            initialSourceW =
                if (initialTarget.source.kind == Kind.BILI)
                    initialTarget.activeVideoOption?.width ?: 0
                else 0,
            initialSourceH =
                if (initialTarget.source.kind == Kind.BILI)
                    initialTarget.activeVideoOption?.height ?: 0
                else 0,
        )
    var srcW by mutableIntStateOf(resolutionTracker.sourceW)
    var srcH by mutableIntStateOf(resolutionTracker.sourceH)
    var decodedW by mutableIntStateOf(0)
    var decodedH by mutableIntStateOf(0)
    var hdrColor by mutableStateOf(
        initialTarget.item.colorHint?.let { hint ->
            mergeHdrColorInfo(
                sampleMimeType = null,
                codecs = null,
                formatColorSpace = Format.NO_VALUE,
                formatColorTransfer = Format.NO_VALUE,
                formatColorRange = Format.NO_VALUE,
                hint = hint,
            )
        } ?: HdrColorInfo.Unknown
    )
    var observedDvProfile5 by mutableStateOf(hdrColor.isDolbyVision && hdrColor.dvProfile == 5)
    private var lastVideoFormat: Format? = null
    private var decodedColorSpace = Format.NO_VALUE
    private var decodedColorTransfer = Format.NO_VALUE
    private var decodedColorRange = Format.NO_VALUE
    private var codecToneMappedToSdr = false
    var vd by mutableStateOf("未确认")
    var vdHardwareAccelerated by mutableStateOf<Boolean?>(null)
    var droppedVideoFrames by mutableLongStateOf(0L)
    var activeVideoCodecs by mutableStateOf("")
    var activeVideoMime by mutableStateOf("")
    var activeVideoBitrateBps by mutableLongStateOf(0L)
    var activeAudioBitrateBps by mutableLongStateOf(0L)
    var ad by mutableStateOf("未确认")
    var pcm by mutableStateOf("未确认")
    var spatialDiag by mutableStateOf("未确认")
    var eyesSurfaceFormat by mutableStateOf<EyesSurfaceFormat?>(null)
    var aiStereoStats by mutableStateOf<AiStereoLiveStats?>(null)
    var aiStereoSeekEpoch by mutableIntStateOf(0)
    var cue by mutableStateOf(listOf<Cue>())
    var assBitmap by mutableStateOf<Bitmap?>(null)
    var assActive by mutableStateOf(false)
    var assEngineDiag by mutableStateOf("未启用")
    var assTrackRevision by mutableIntStateOf(0)
    val pgsCache = PgsCueCache()
    val assSession =
        AssSubtitleSession().apply {
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            onEmbeddedTrackRegistered = { mainHandler.post { assTrackRevision++ } }
        }
    var mkvFontsScanned = false
    var needMkvFontScan by mutableStateOf(false)
    var groups by mutableStateOf(Tracks.EMPTY)
    private val audioManager: AudioManager? =
        runCatching { l.ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
    var systemMinVolumeStep by mutableIntStateOf(
        (runCatching { audioManager?.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 0)
            .coerceAtLeast(0)
    )
    var systemMaxVolumeStep by mutableIntStateOf(
        (runCatching { audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull() ?: 15)
            .coerceAtLeast(systemMinVolumeStep + 1)
    )
    var systemMuted by mutableStateOf(
        runCatching { audioManager?.isStreamMute(AudioManager.STREAM_MUSIC) }.getOrNull() ?: false
    )
    var systemVolumeStep by mutableIntStateOf(
        computeEffectiveVolumeStep(
            rawStep =
                runCatching { audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
                    ?: systemMaxVolumeStep,
            isMuted = systemMuted,
            minStep = systemMinVolumeStep,
            maxStep = systemMaxVolumeStep,
        )
    )
    var lastNonZeroVolumeStep by mutableIntStateOf(
        if (systemVolumeStep > systemMinVolumeStep) systemVolumeStep
        else resolveUnmuteVolumeStep(0, systemMaxVolumeStep, systemMinVolumeStep)
    )
    var volume by mutableFloatStateOf(
        systemVolumeStepToFraction(systemVolumeStep, systemMaxVolumeStep, systemMinVolumeStep)
    )
    var volumePopoverOpen by mutableStateOf(false)
    var hasBottomPopoverOpen by mutableStateOf(false)
    var timelineTapPreviewActive by mutableStateOf(false)
    var timelineTapPreviewMs by mutableStateOf<Long?>(null)
    internal var activePopover by mutableStateOf(BottomPopover.NONE)
    var shortcutHudText by mutableStateOf("")
    var shortcutHudSeq by mutableIntStateOf(0)
    private var lastLocalVolumeWriteAtMs = 0L
    var last = elapsedRealtime()
    var w by mutableIntStateOf(1920)
    var h by mutableIntStateOf(1080)
    var ratio by mutableFloatStateOf(16 / 9f)
    var sourceFps by mutableFloatStateOf(0f)
    var detectedCropLeft by mutableFloatStateOf(0f)
    var detectedCropTop by mutableFloatStateOf(0f)
    var detectedCropRight by mutableFloatStateOf(0f)
    var detectedCropBottom by mutableFloatStateOf(0f)
    var candidate by mutableStateOf<Long?>(null)
    var skip by mutableLongStateOf(0)
    var retry by mutableIntStateOf(0)
    var started by mutableStateOf(false)
    var ended by mutableStateOf(false)
    val timeline = dev.njzy.purevideo.core.model.Timeline()
    val ambientPalette = AtomicReference(EdgePalette.Black)
    val ambientField = AtomicReference(AmbientField.Black)
    val speedMeter = TransferSpeedMeter()
    private val speedListener = SpeedTransferListener(speedMeter)
    val activeDiscRef = AtomicReference<Disc?>(null)
    val retryController = PlaybackRetryController().apply { setSeekPosition(time) }
    private var retryJob: Job? = null
    @Volatile var shiftUs = 0L

    val isMvc3d: Boolean
        get() = t.title?.stereo == true && !p.native && p.mode == "3D MVC"

    val hasActiveAtmos: Boolean
        get() =
            (t.source.kind == Kind.BILI && t.activeAudioOption?.id == 30250) ||
                t.item.name.contains("杜比全景声") ||
                t.item.tags.any { it.contains("Atmos", ignoreCase = true) } ||
                tracks(groups).any { tr ->
                    tr.group.type == C.TRACK_TYPE_AUDIO &&
                        tr.group.isTrackSelected(tr.idx) &&
                        (tr.label.contains("Atmos", ignoreCase = true) ||
                            tr.group.getTrackFormat(tr.idx).codecs?.contains("ec+3", ignoreCase = true) == true)
                }

    val wantCodecSdrToneMap: Boolean
        get() =
            shouldRequestCodecSdrToneMap(
                mode = ColorMappingMode.fromPref(p.colorMap),
                isNativeSurface = p.native,
                isMvc3d = isMvc3d,
            )

    val codecSdrRebuildKey: Boolean
        get() =
            wantCodecSdrToneMap ||
                (ColorMappingMode.fromPref(p.colorMap) != ColorMappingMode.PASSTHROUGH &&
                    !p.native &&
                    !isMvc3d &&
                    observedDvProfile5)

    val toneMapDecision: ToneMapDecision
        get() =
            resolveToneMapPipeline(
                hdrInfo = hdrColor,
                mode = ColorMappingMode.fromPref(p.colorMap),
                isNativeSurface = p.native,
                isMvc3d = isMvc3d,
            )

    private fun syncResolutionStateFromTracker() {
        srcW = resolutionTracker.sourceW
        srcH = resolutionTracker.sourceH
        decodedW = resolutionTracker.decodedW
        decodedH = resolutionTracker.decodedH
    }

    private fun seededVideoBitrateBps(): Long {
        val sabrItag = t.pluginPlayback?.sabr?.selectedVideoItag ?: 0
        val sabrBr =
            if (sabrItag > 0) {
                t.pluginPlayback?.sabr?.videoFormats?.firstOrNull { it.itag == sabrItag }?.bitrate ?: 0L
            } else 0L
        return t.activeVideoOption?.bandwidth?.takeIf { it > 0L }
            ?: sabrBr.takeIf { it > 0L }
            ?: t.item.versionSpec?.bitrateBps?.takeIf { it > 0L }
            ?: 0L
    }

    private fun seededAudioBitrateBps(): Long {
        val sabrAudioItag = t.pluginPlayback?.sabr?.selectedAudioItag ?: 0
        val sabrBr =
            if (sabrAudioItag > 0) {
                t.pluginPlayback?.sabr?.audioFormats?.firstOrNull { it.itag == sabrAudioItag }?.bitrate ?: 0L
            } else 0L
        return t.activeAudioOption?.bandwidth?.takeIf { it > 0L }
            ?: sabrBr.takeIf { it > 0L }
            ?: 0L
    }

    fun resetVideoStreamMetrics(seedSourceW: Int = 0, seedSourceH: Int = 0) {
        lastVideoFormat = null
        decodedColorSpace = Format.NO_VALUE
        decodedColorTransfer = Format.NO_VALUE
        decodedColorRange = Format.NO_VALUE
        codecToneMappedToSdr = false
        sourceFps = 0f
        vdHardwareAccelerated = null
        droppedVideoFrames = 0L
        activeVideoCodecs = ""
        activeVideoMime = ""
        activeVideoBitrateBps = seededVideoBitrateBps()
        activeAudioBitrateBps = seededAudioBitrateBps()
        resolutionTracker.reset(seedSourceW, seedSourceH)
        syncResolutionStateFromTracker()
        info = resolutionTracker.sourceInfo("未确认")
    }

    val canonicalVideoDimensions: Pair<Int, Int>
        get() = resolveCanonicalVideoDimensions(srcW, srcH, decodedW, decodedH)

    fun refreshVideoColorFromFormat(fmt: Format?, decW: Int = decodedW, decH: Int = decodedH) {
        if (fmt != null) {
            lastVideoFormat = fmt
            if (fmt.width > 0 && fmt.height > 0) {
                resolutionTracker.updateSourceDimensions(fmt.width, fmt.height)
            }
        }
        if (decW > 0 && decH > 0) {
            resolutionTracker.updateDecodedDimensions(decW, decH)
        }
        syncResolutionStateFromTracker()
        val f = fmt ?: lastVideoFormat
        if (f != null) {
            if (!f.codecs.isNullOrBlank()) activeVideoCodecs = f.codecs.orEmpty()
            if (!f.sampleMimeType.isNullOrBlank()) activeVideoMime = f.sampleMimeType.orEmpty()
            val fmtBr =
                f.averageBitrate.takeIf { it > 0 }?.toLong()
                    ?: f.peakBitrate.takeIf { it > 0 }?.toLong()
                    ?: 0L
            if (fmtBr > 0L) activeVideoBitrateBps = fmtBr
        }
        if (activeVideoBitrateBps <= 0L) {
            activeVideoBitrateBps = seededVideoBitrateBps()
        }
        if (activeAudioBitrateBps <= 0L) {
            activeAudioBitrateBps = seededAudioBitrateBps()
        }
        val fps =
            when {
                f != null && f.frameRate.isFinite() && f.frameRate > 0f -> f.frameRate
                else -> 0f
            }
        sourceFps = if (fps in 1f..120f) fps else 0f
        val analyzed =
            mergeHdrColorInfo(
                sampleMimeType = f?.sampleMimeType,
                codecs = f?.codecs,
                formatColorSpace = f?.colorInfo?.colorSpace ?: Format.NO_VALUE,
                formatColorTransfer = f?.colorInfo?.colorTransfer ?: Format.NO_VALUE,
                formatColorRange = f?.colorInfo?.colorRange ?: Format.NO_VALUE,
                decodedColorSpace = decodedColorSpace,
                decodedColorTransfer = decodedColorTransfer,
                decodedColorRange = decodedColorRange,
                hint = t.item.colorHint,
                codecToneMappedToSdr = codecToneMappedToSdr,
            )
        hdrColor = analyzed
        if (analyzed.isDolbyVision && analyzed.dvProfile == 5) {
            observedDvProfile5 = true
        }
        val (canonW, canonH) = canonicalVideoDimensions
        // Auto-detect container-declared SBS/OU stereo metadata (e.g. MKV StereoMode) for non-MVC 3D videos
        val fmtStereo = f?.stereoMode ?: Format.NO_VALUE
        if (
            t.title?.stereo != true &&
                !p.native &&
                !userSelectedStereoMode &&
                p.mode == "2D" &&
                (fmtStereo == C.STEREO_MODE_LEFT_RIGHT || fmtStereo == C.STEREO_MODE_TOP_BOTTOM)
        ) {
            val updated =
                detectStereoOnOpen(
                    isMvc3d = false,
                    name = t.item.name,
                    url = t.url,
                    tags = t.item.tags,
                    containerStereoMode = fmtStereo,
                    videoWidth = canonW,
                    videoHeight = canonH,
                )
            if (updated.mode != "2D") {
                autoStereo = updated
                p = p.copy(mode = updated.mode, swap = updated.swapEyes)
            }
        }
        info = resolutionTracker.sourceInfo(analyzed.displayLabel)
    }

    fun updateDecodedColor(
        colorSpace: Int,
        colorTransfer: Int,
        colorRange: Int,
        codecSdrMapped: Boolean,
    ) {
        if (colorSpace != Format.NO_VALUE) decodedColorSpace = colorSpace
        if (colorTransfer != Format.NO_VALUE) decodedColorTransfer = colorTransfer
        if (colorRange != Format.NO_VALUE) decodedColorRange = colorRange
        if (codecSdrMapped) codecToneMappedToSdr = true
        refreshVideoColorFromFormat(lastVideoFormat)
    }

    val isLocalPlayback: Boolean
        get() = isLocalOrOfflinePlaybackUrl(t.source.kind, t.url)

    fun sampleCurrentSpeedBps(nowMs: Long = elapsedRealtime()): Long {
        if (isLocalPlayback) return 0L
        if (lastUidBandwidthSampleAtMs == 0L || nowMs - lastUidBandwidthSampleAtMs >= 450L) {
            lastUidBandwidthSampleAtMs = nowMs
            val rxBytes = runCatching { TrafficStats.getUidRxBytes(Process.myUid()) }.getOrDefault(-1L)
            cachedUidSpeedBps = uidBandwidthSampler.recordSample(rxBytes, nowMs)
        }
        val transportBps =
            when {
                mvc != null -> mvc?.currentBytesPerSec() ?: 0L
                t.title != null -> activeDiscRef.get()?.bytesPerSec() ?: 0L
                else -> speedMeter.bytesPerSec()
            }
        return maxOf(cachedUidSpeedBps, transportBps)
    }

    fun resetNetworkAndSeekState() {
        pendingSeek.cancel()
        pendingSeekActive = false
        bufferedMs = 0L
        speedMeter.reset()
        uidBandwidthSampler.reset()
        lastUidBandwidthSampleAtMs = 0L
        cachedUidSpeedBps = 0L
        speedBps = 0L
        bufferingHudTracker.reset()
        bufferingHudVisible = false
        bufferingHudKind = BufferingHudKind.NONE
    }

    fun cancelRetry() {
        retryJob?.cancel()
        retryJob = null
        retrying = false
        retryStatus = ""
    }

    fun handleRecoverableError(msg: String) {
        if (retrying) return
        val curPos =
            maxOf(
                time,
                exo?.currentPosition?.takeIf { it > 0L } ?: 0L,
                mvc?.currentPositionMs() ?: 0L,
            )
        when (val decision = retryController.onFailure(msg, curPos)) {
            is RetryDecision.Retry -> {
                time = decision.resumePosMs
                error = ""
                retrying = true
                loading = true
                retryStatus = "重连 ${decision.attempt}/${decision.maxAttempts}"
                retryJob?.cancel()
                retryJob =
                    l.scope.launch {
                        try {
                            delay(decision.delayMs)
                            val isLocalOffline =
                                t.url.startsWith("file:", ignoreCase = true) || t.url.startsWith("/")
                            val needsRefresh =
                                !isLocalOffline &&
                                    (t.source.isMediaServer || t.source.kind == Kind.BILI || t.source.kind == Kind.PLUGIN)
                            if (needsRefresh) {
                                retryController.markRefreshingLink()
                                retryStatus = "刷新地址…"
                            }
                            mvc?.clearRedirectCache()
                            activeDiscRef.get()?.clearRedirectCache()
                            val refreshed =
                                withContext(Dispatchers.IO) {
                                    runCatching {
                                        refreshPlaybackTarget(
                                            current = t,
                                            biliFetcher = { src, item ->
                                                l.biliFor(src).play(
                                                    item,
                                                    t.selectedVideoQn,
                                                    t.selectedAudioId,
                                                )
                                            },
                                            pluginFetcher = { src, item, qid ->
                                                PluginSourceClient(src, l.plugins).play(
                                                    item = item,
                                                    qualityId = qid,
                                                    episodeQueue = t.episodeQueue,
                                                )
                                            },
                                        )
                                    }
                                }
                            val nextTarget = refreshed.getOrNull()
                            if (nextTarget != null) {
                                if (nextTarget.isLive) {
                                    triedFallbackVideoUrls.clear()
                                    behindLiveWindowTracker.reset()
                                }
                                t = nextTarget
                                retryController.markReconnecting()
                                retryStatus = "重连 ${decision.attempt}/${decision.maxAttempts}"
                                speedMeter.reset()
                                retrying = false
                                retry++
                            } else {
                                val cause = refreshed.exceptionOrNull()
                                val errMsg =
                                    (cause as? Failure)?.label
                                        ?: cause?.javaClass?.simpleName?.let { "地址刷新失败 · $it" }
                                        ?: msg
                                retrying = false
                                handleRecoverableError(errMsg)
                            }
                        } catch (e: CancellationException) {
                            retrying = false
                            throw e
                        }
                    }
            }
            is RetryDecision.Exhausted -> {
                retrying = false
                retryStatus = ""
                loading = false
                time = decision.resumePosMs
                error = decision.errorMessage
                touch()
            }
        }
    }

    fun manualRefreshAndRetry() {
        cancelRetry()
        val resumeAt =
            maxOf(
                time,
                retryController.resumePosMs,
                exo?.currentPosition?.takeIf { it > 0L } ?: 0L,
                mvc?.currentPositionMs() ?: 0L,
            )
        time = resumeAt
        error = ""
        retryController.resetForManualRetry(resumeAt)
        retrying = true
        loading = true
        retryStatus =
            if (t.source.isMediaServer || t.source.kind == Kind.BILI || t.source.kind == Kind.PLUGIN) "刷新地址…"
            else "重连中…"
        retryJob =
            l.scope.launch {
                try {
                    mvc?.clearRedirectCache()
                    activeDiscRef.get()?.clearRedirectCache()
                    val refreshed =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                refreshPlaybackTarget(
                                    current = t,
                                    biliFetcher = { src, item ->
                                        l.biliFor(src).play(
                                            item,
                                            t.selectedVideoQn,
                                            t.selectedAudioId,
                                        )
                                    },
                                    pluginFetcher = { src, item, qid ->
                                        PluginSourceClient(src, l.plugins).play(
                                            item = item,
                                            qualityId = qid,
                                            episodeQueue = t.episodeQueue,
                                        )
                                    },
                                )
                            }
                        }
                    val nextTarget = refreshed.getOrNull()
                    if (nextTarget != null) {
                        if (nextTarget.isLive) {
                            triedFallbackVideoUrls.clear()
                            behindLiveWindowTracker.reset()
                        }
                        t = nextTarget
                        speedMeter.reset()
                        retrying = false
                        retryStatus = ""
                        retry++
                    } else {
                        val cause = refreshed.exceptionOrNull()
                        val errMsg =
                            (cause as? Failure)?.label
                                ?: cause?.javaClass?.simpleName?.let { "地址刷新失败 · $it" }
                                ?: "刷新播放地址失败"
                        retrying = false
                        handleRecoverableError(errMsg)
                    }
                } catch (e: CancellationException) {
                    retrying = false
                    throw e
                }
            }
    }

    var lastScreenTapAtMs = 0L
    val gestureArbiter = SpatialScreenGestureArbiter()
    var gesturePhase by mutableStateOf(SpatialGesturePhase.IDLE)
    var gestureHudState by mutableStateOf<SpatialGestureHudState>(SpatialGestureHudState.Hidden)
    var gestureTempSpeed by mutableStateOf<Float?>(null)
    var gestureTickSignal by mutableIntStateOf(0)
    var dismissedSkipIds by mutableStateOf<Set<String>>(emptySet())
    internal var screenOverlayHudState by mutableStateOf(ScreenOverlayHudState())

    fun triggerSkipSegment(segment: SkipSegment) {
        dismissedSkipIds = dismissedSkipIds + segment.id
        val skipAutoNext = autoNextCandidate
        if (
            shouldSkipOutroAdvanceToNextEpisode(
                segment = segment,
                hasAutoNextCandidate = skipAutoNext != null,
            ) && skipAutoNext != null
        ) {
            playAutoNext(skipAutoNext)
        } else {
            seek(segment.targetMs, summonControls = false)
        }
    }
    private var lastGestureDxDp = 0f
    private var lastGestureUpwardDp = 0f

    val isPersistentDualWings: Boolean
        get() =
            isPersistentBiliDualWingsActive(
                isBili = t.source.kind == Kind.BILI,
                isLive = t.isLive,
                biliDualWingsPref = p.biliDualWings,
                panel = panel,
                leftPanel = leftPanel,
            ) ||
                isPersistentPluginDualWingsActive(
                    isPlugin = t.source.kind == Kind.PLUGIN,
                    isLive = t.isLive,
                    pluginDualWingsPref = p.pluginDualWings,
                    panel = panel,
                    leftPanel = leftPanel,
                )

    fun currentGestureConfig(): SpatialGestureConfig =
        SpatialGestureConfig(
            doubleTapEnabled = p.gestureDoubleTapPlayPause,
            longPressSpeed = p.gestureLongPressSpeed,
            horizontalScrubEnabled = p.gestureHorizontalScrub,
            longPressDelayMs = p.gestureLongPressDelayMs.toLong(),
            scrubMode = GestureScrubMode.fromPref(p.gestureScrubMode),
            scrubSensitivity = p.gestureScrubSensitivity,
            doubleTapWindowMs = p.gestureDoubleTapWindowMs.toLong(),
            speedBreakoutMode = GestureSpeedBreakoutMode.fromPref(p.gestureSpeedBreakoutMode),
        )

    fun currentGestureGuards(): SpatialGestureGuards {
        val hasBlockingOverlay =
            hasBlockingPlayerDrawer(panel, leftPanel, isPersistentDualWings) ||
                hasBottomPopoverOpen ||
                activePopover != BottomPopover.NONE ||
                error.isNotEmpty() ||
                biliCoinPickerOpen ||
                biliFavSheetOpen
        return SpatialGestureGuards(
            locked = locked,
            hasBlockingOverlay = hasBlockingOverlay,
            isLive = t.isLive,
            isMvc3d = isMvc3d,
            durationMs = duration,
            currentPositionMs = time,
            isPlaying = playing,
        )
    }

    private fun logGestureLifecycle(
        event: String,
        elapsedMs: Long,
        dxDp: Float,
        upwardDp: Float,
        guards: SpatialGestureGuards,
        caps: SpatialGestureCapabilities,
        extra: String = "",
    ) {
        val capsStr =
            "dt=${caps.canDoubleTap},lp=${if (caps.canLongPressSpeed) formatGestureSpeedLabel(caps.longPressTargetSpeed) else "off"},scrub=${caps.canHorizontalScrub}"
        val suffix = if (extra.isNotEmpty()) " $extra" else ""
        android.util.Log.i(
            "PureVideoGesture",
            "$event phase=${gestureArbiter.phase} elapsedMs=$elapsedMs " +
                "dxDp=${"%.1f".format(dxDp)} upwardDp=${"%.1f".format(upwardDp)} " +
                "playing=${guards.isPlaying} durationMs=${guards.durationMs} caps=($capsStr)$suffix",
        )
    }

    private fun logGesturePhaseTransition(
        prevPhase: SpatialGesturePhase,
        nextPhase: SpatialGesturePhase,
        nowMs: Long,
        dxDp: Float,
        upwardDp: Float,
        guards: SpatialGestureGuards,
        caps: SpatialGestureCapabilities,
    ) {
        if (prevPhase == nextPhase) return
        val event =
            when {
                prevPhase == SpatialGesturePhase.LONG_PRESS_SPEED &&
                    nextPhase == SpatialGesturePhase.HORIZONTAL_SCRUB -> "BREAKOUT_SPEED_TO_SCRUB"
                nextPhase == SpatialGesturePhase.ARMING -> "ENTER_ARMING"
                nextPhase == SpatialGesturePhase.LONG_PRESS_SPEED -> "LOCK_SPEED"
                nextPhase == SpatialGesturePhase.HORIZONTAL_SCRUB -> "ENTER_SCRUB"
                nextPhase == SpatialGesturePhase.SUPPRESSED_VERTICAL -> "SUPPRESSED_VERTICAL"
                else -> return
            }
        logGestureLifecycle(
            event = event,
            elapsedMs = gestureArbiter.elapsedSinceDownMs(nowMs),
            dxDp = dxDp,
            upwardDp = upwardDp,
            guards = guards,
            caps = caps,
        )
    }

    private fun syncGestureStateFromArbiter(
        nowMs: Long,
        allowTimerWake: Boolean = true,
    ) {
        val prevPhase = gesturePhase
        val prevHud = gestureHudState
        val nextPhase = gestureArbiter.phase
        val nextHud = gestureArbiter.hudState
        gesturePhase = nextPhase
        gestureHudState = nextHud
        if (allowTimerWake) {
            val nextDelay = gestureArbiter.nextScheduledTickDelayMs(nowMs)
            if (shouldWakeGestureTimer(prevPhase, nextPhase, prevHud, nextHud, nextDelay)) {
                gestureTickSignal++
            }
        }
    }

    private fun applyEffectivePlaybackSpeedNow() {
        if (!isMvc3d) {
            val eff = resolveEffectivePlaybackSpeed(p.playSpeed, gestureTempSpeed)
            exo?.setPlaybackParameters(PlaybackParameters(eff))
        }
    }

    private fun applyGestureActions(actions: List<SpatialGestureAction>, nowMs: Long) {
        if (actions.isEmpty()) return
        for (action in actions) {
            when (action) {
                SpatialGestureAction.SingleTap -> executeScreenTapAction(nowMs)
                SpatialGestureAction.DoubleTapTogglePlayPause -> togglePlayPauseFromGesture(nowMs)
                is SpatialGestureAction.StartTempSpeed -> {
                    gestureTempSpeed = action.speed
                    applyEffectivePlaybackSpeedNow()
                }
                SpatialGestureAction.StopTempSpeed -> {
                    gestureTempSpeed = null
                    applyEffectivePlaybackSpeedNow()
                }
                is SpatialGestureAction.CommitSeek -> {
                    seek(action.targetMs, summonControls = false)
                }
                is SpatialGestureAction.PlayMicroSound -> {
                    SpatialSoundEngine.playGestureMicroSound(l.ctx, action.sound)
                }
                SpatialGestureAction.ShowInterrupted -> Unit
            }
        }
    }

    fun handleScreenGestureDown(
        pointerId: Long,
        channel: GestureInputChannel,
        nowMs: Long = elapsedRealtime(),
    ) {
        val config = currentGestureConfig()
        val guards = currentGestureGuards()
        val caps = resolveSpatialGestureCapabilities(config, guards)
        lastGestureDxDp = 0f
        lastGestureUpwardDp = 0f
        val actions =
            gestureArbiter.onDown(
                pointerId = pointerId,
                channel = channel,
                nowMs = nowMs,
                config = config,
                guards = guards,
            )
        logGestureLifecycle(
            event = "DOWN",
            elapsedMs = 0L,
            dxDp = 0f,
            upwardDp = 0f,
            guards = guards,
            caps = caps,
            extra = "ch=$channel pid=$pointerId",
        )
        applyGestureActions(actions, nowMs)
        if (gestureTempSpeed != null && !gestureArbiter.isTempSpeedActive) {
            gestureTempSpeed = null
            applyEffectivePlaybackSpeedNow()
        }
        syncGestureStateFromArbiter(nowMs, allowTimerWake = true)
    }

    fun handleScreenGestureMove(
        pointerId: Long,
        dxDp: Float,
        upwardDp: Float,
        nowMs: Long = elapsedRealtime(),
    ) {
        val prevPhase = gestureArbiter.phase
        val config = currentGestureConfig()
        val guards = currentGestureGuards()
        lastGestureDxDp = dxDp
        lastGestureUpwardDp = upwardDp
        val actions =
            gestureArbiter.onMove(
                pointerId = pointerId,
                nowMs = nowMs,
                dxDp = dxDp,
                upwardDp = upwardDp,
                config = config,
                guards = guards,
            )
        val nextPhase = gestureArbiter.phase
        if (nextPhase != prevPhase) {
            logGesturePhaseTransition(
                prevPhase = prevPhase,
                nextPhase = nextPhase,
                nowMs = nowMs,
                dxDp = dxDp,
                upwardDp = upwardDp,
                guards = guards,
                caps = resolveSpatialGestureCapabilities(config, guards),
            )
        }
        applyGestureActions(actions, nowMs)
        if (gestureTempSpeed != null && !gestureArbiter.isTempSpeedActive) {
            gestureTempSpeed = null
            applyEffectivePlaybackSpeedNow()
        }
        syncGestureStateFromArbiter(nowMs, allowTimerWake = true)
    }

    fun handleScreenGestureUp(
        pointerId: Long,
        nowMs: Long = elapsedRealtime(),
    ) {
        val prevPhase = gestureArbiter.phase
        val elapsedMs = gestureArbiter.elapsedSinceDownMs(nowMs)
        val config = currentGestureConfig()
        val guards = currentGestureGuards()
        val caps = resolveSpatialGestureCapabilities(config, guards)
        val actions = gestureArbiter.onUp(pointerId = pointerId, nowMs = nowMs)
        applyGestureActions(actions, nowMs)
        logGestureLifecycle(
            event = "UP",
            elapsedMs = elapsedMs,
            dxDp = lastGestureDxDp,
            upwardDp = lastGestureUpwardDp,
            guards = guards,
            caps = caps,
            extra = "from=$prevPhase",
        )
        syncGestureStateFromArbiter(nowMs, allowTimerWake = true)
    }

    fun handleScreenGestureCancel(
        pointerId: Long? = null,
        showInterruptToast: Boolean = true,
        nowMs: Long = elapsedRealtime(),
    ) {
        val prevPhase = gestureArbiter.phase
        val elapsedMs = gestureArbiter.elapsedSinceDownMs(nowMs)
        val config = currentGestureConfig()
        val guards = currentGestureGuards()
        val caps = resolveSpatialGestureCapabilities(config, guards)
        val actions =
            gestureArbiter.onCancel(
                pointerId = pointerId,
                nowMs = nowMs,
                showInterruptToast = showInterruptToast,
            )
        applyGestureActions(actions, nowMs)
        if (gestureTempSpeed != null && !gestureArbiter.isTempSpeedActive) {
            gestureTempSpeed = null
            applyEffectivePlaybackSpeedNow()
        }
        if (prevPhase != SpatialGesturePhase.IDLE) {
            logGestureLifecycle(
                event = "CANCEL",
                elapsedMs = elapsedMs,
                dxDp = lastGestureDxDp,
                upwardDp = lastGestureUpwardDp,
                guards = guards,
                caps = caps,
                extra = "from=$prevPhase toast=$showInterruptToast",
            )
        }
        syncGestureStateFromArbiter(nowMs, allowTimerWake = true)
    }

    fun tickScreenGesture(nowMs: Long = elapsedRealtime()) {
        val prevPhase = gestureArbiter.phase
        val config = currentGestureConfig()
        val guards = currentGestureGuards()
        val actions =
            gestureArbiter.onTick(
                nowMs = nowMs,
                config = config,
                guards = guards,
            )
        val nextPhase = gestureArbiter.phase
        if (nextPhase != prevPhase) {
            logGesturePhaseTransition(
                prevPhase = prevPhase,
                nextPhase = nextPhase,
                nowMs = nowMs,
                dxDp = lastGestureDxDp,
                upwardDp = lastGestureUpwardDp,
                guards = guards,
                caps = resolveSpatialGestureCapabilities(config, guards),
            )
        }
        applyGestureActions(actions, nowMs)
        if (gestureTempSpeed != null && !gestureArbiter.isTempSpeedActive) {
            gestureTempSpeed = null
            applyEffectivePlaybackSpeedNow()
        }
        // Called from inside the active LaunchedEffect timer loop; never self-cancel the loop.
        if (gesturePhase != gestureArbiter.phase || gestureHudState != gestureArbiter.hudState) {
            syncGestureStateFromArbiter(nowMs, allowTimerWake = false)
        }
    }

    fun togglePlayPauseFromGesture(nowMs: Long = elapsedRealtime()) {
        val nextPlay = !playing
        if (nextPlay && ended) {
            seek(0L, summonControls = false)
        }
        playing = nextPlay
        exo?.playWhenReady = nextPlay
        mvc?.setPlaying(nextPlay)
        // Double-tap Play/Pause MUST NOT summon the bottom bar or system CaptionBar
        gestureArbiter.notifyPlayPauseToggled(nowPlaying = nextPlay, nowMs = nowMs)
        SpatialSoundEngine.playGestureMicroSound(
            l.ctx,
            if (nextPlay) GestureMicroSound.PLAY else GestureMicroSound.PAUSE,
        )
        send("/Progress")
        if (!nextPlay) reportBiliHistory(force = true)
    }

    val screenGestureHandler: ScreenGestureHandler =
        object : ScreenGestureHandler {
            override fun onDown(pointerId: Long, channel: GestureInputChannel, nowMs: Long) {
                handleScreenGestureDown(pointerId, channel, nowMs)
            }

            override fun onMove(pointerId: Long, nowMs: Long, dxDp: Float, upwardDp: Float) {
                handleScreenGestureMove(pointerId, dxDp, upwardDp, nowMs)
            }

            override fun onUp(pointerId: Long, nowMs: Long) {
                handleScreenGestureUp(pointerId, nowMs)
            }

            override fun onCancel(pointerId: Long?, nowMs: Long, showInterruptToast: Boolean) {
                handleScreenGestureCancel(pointerId, showInterruptToast, nowMs)
            }

            override fun onAccessibilityTap() {
                handleScreenGestureCancel(pointerId = null, showInterruptToast = false)
                onScreenTap()
            }

            override fun shouldConsumeMove(): Boolean =
                gestureArbiter.phase == SpatialGesturePhase.ARMING ||
                    gestureArbiter.phase == SpatialGesturePhase.LONG_PRESS_SPEED ||
                    gestureArbiter.phase == SpatialGesturePhase.HORIZONTAL_SCRUB
        }

    fun lockControls() {
        val transition = resolvePlayerLockTransition(p.biliDualWings)
        activePopover = BottomPopover.NONE
        locked = transition.locked
        // Temporary screen-clear during lock without altering persisted `biliDualWings` / `pluginDualWings` preference
        panel = transition.nextPanel
        leftPanel = transition.nextLeftPanel
        touch()
    }

    fun onScreenTap(nowMs: Long = elapsedRealtime()) {
        if (!shouldAcceptScreenTap(nowMs, lastScreenTapAtMs)) return
        executeScreenTapAction(nowMs)
    }

    private fun executeScreenTapAction(nowMs: Long = elapsedRealtime()) {
        lastScreenTapAtMs = nowMs
        when (
            resolvePlayerScreenTapAction(
                panel = panel,
                leftPanel = leftPanel,
                persistentBiliDualWings = isPersistentDualWings,
                locked = locked,
                visible = visible,
                barIdle = barIdle,
                elapsedSinceLastTouchMs = nowMs - last,
            )
        ) {
            PlayerScreenTapAction.CLOSE_RIGHT_PANEL -> closeRightPanel()
            PlayerScreenTapAction.CLOSE_LEFT_WING -> closeLeftWing()
            PlayerScreenTapAction.TOUCH_LOCKED,
            PlayerScreenTapAction.WAKE_IDLE_CONTROLS,
            PlayerScreenTapAction.SHOW_CONTROLS -> touch()
            PlayerScreenTapAction.HIDE_CONTROLS -> {
                visible = false
                barIdle = false
            }
        }
    }

    fun touch() {
        last = elapsedRealtime()
        visible = true
        barIdle = false
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = sanitizePlaybackSpeed(speed)
        p = p.copy(playSpeed = clamped)
        applyEffectivePlaybackSpeedNow()
        touch()
    }

    fun onSeiStereoDetected(layout: String, rightFirst: Boolean) {
        if (isMvc3d || p.native || userSelectedStereoMode || p.mode != "2D") return
        val (canonW, canonH) = canonicalVideoDimensions
        val updated =
            detectStereoOnOpen(
                isMvc3d = false,
                name = t.item.name,
                url = t.url,
                tags = t.item.tags,
                videoWidth = if (canonW > 0) canonW else w,
                videoHeight = if (canonH > 0) canonH else h,
                seiLayout = layout,
                seiRightFirst = rightFirst,
            )
        if (updated.mode != "2D") {
            autoStereo = updated
            p = p.copy(mode = updated.mode, swap = updated.swapEyes)
        }
    }

    fun selectPlayerSeason(seasonId: String) {
        if (seasonId.isBlank() || seasonId == activeSeasonId) return
        val seriesId = t.item.seriesId
        val canSwitchEmby = t.source.isMediaServer && seriesId.isNotBlank()
        val canSwitchBiliPgc = t.source.kind == Kind.BILI && seasonId.startsWith("ss:")
        if (!canSwitchEmby && !canSwitchBiliPgc) return
        activeSeasonId = seasonId
        seasonEpisodesLoading = true
        seasonFetchJob?.cancel()
        seasonFetchJob =
            l.scope.launch {
                val eps =
                    withContext(Dispatchers.IO) {
                        if (canSwitchEmby) Emby(t.source).episodesForSeason(seriesId, seasonId)
                        else activeBili().fetchPgcSeasonEpisodes(seasonId)
                    }
                if (activeSeasonId == seasonId) {
                    if (eps.isNotEmpty()) {
                        seasonEpisodes = eps
                        if (canSwitchBiliPgc) {
                            biliSeasonEpisodes = eps
                        }
                    }
                    seasonEpisodesLoading = false
                }
            }
        touch()
    }

    val autoNextCandidate: AutoNextCandidate?
        get() =
            resolveAutoNextCandidate(
                target = t,
                biliParts = biliParts,
                biliSeasonEpisodes = biliSeasonEpisodes,
                biliRelated = biliRelated,
                pluginRelated = pluginRelated,
            )

    val autoNextSessionKey: String
        get() = "${t.session}:${t.key}"

    fun dismissAutoNext() {
        autoNextCountdownSec = 0
        autoNextDismissedForKey = autoNextSessionKey
    }

    fun playAutoNext(candidate: AutoNextCandidate) {
        autoNextCountdownSec = 0
        autoNextDismissedForKey = ""
        autoNextTriggeredForKey = autoNextSessionKey
        bufferedMs = 0L
        seekPreviewFrame = null
        if (candidate.preserveEpisodeQueue) {
            switchEpisode(candidate.entry, queue = t.episodeQueue)
        } else {
            cancelRetry()
            save()
            if (started) {
                send("/Stopped")
                reportBiliHistory(force = true)
                pluginProgressReporter?.reportTerminal(elapsedRealtime(), time, ended = ended)
            }
            l.play(
                e = candidate.entry,
                at = 0L,
                episodeQueue = emptyList(),
                carrySpeed = sanitizePlaybackSpeed(p.playSpeed),
                sourceOverride = t.source,
            )
        }
    }

    fun playPrevEpisode() {
        val prev = t.prevEpisode ?: return
        switchEpisode(prev)
    }

    fun playNextEpisode() {
        val next = t.nextEpisode ?: return
        switchEpisode(next)
    }

    fun switchEpisode(ep: Entry, queue: List<Entry> = t.episodeQueue) {
        autoNextCountdownSec = 0
        autoNextDismissedForKey = ""
        autoNextTriggeredForKey = autoNextSessionKey
        bufferedMs = 0L
        seekPreviewFrame = null
        cancelRetry()
        save()
        if (started) {
            send("/Stopped")
            reportBiliHistory(force = true)
        }
        l.play(
            e = ep,
            at = 0L,
            episodeQueue = queue,
            carrySpeed = sanitizePlaybackSpeed(p.playSpeed),
            sourceOverride = t.source,
        )
    }

    fun persistBiliDualWings(enabled: Boolean) {
        if (t.source.kind != Kind.BILI || t.isLive) return
        if (p.biliDualWings != enabled) {
            p = p.copy(biliDualWings = enabled)
        }
        val existing = l.vault.readGlobalCinemaPrefs() ?: GlobalCinemaPrefs()
        if (existing.biliDualWings != enabled) {
            l.vault.writeGlobalCinemaPrefs(existing.copy(biliDualWings = enabled))
        }
    }

    fun toggleBiliDualWings() {
        if (t.source.kind != Kind.BILI) return
        activePopover = BottomPopover.NONE
        if (t.isLive) {
            leftWing(if (leftPanel.isEmpty()) "弹幕流" else "")
            return
        }
        val (nextLeft, nextRight, nextPersist) = resolveBiliDualWingsToggle(leftPanel, panel)
        leftPanel = nextLeft
        panel = nextRight
        persistBiliDualWings(nextPersist)
        if (nextLeft == "详情") {
            ensureBiliMetaLoaded()
            ensureBiliInteractionLoaded()
        }
        if (nextRight == "评论") {
            ensureRepliesLoaded()
            ensureBiliInteractionLoaded()
        }
        touch()
    }

    fun closeLeftWing() {
        leftPanel = ""
        if (
            t.source.kind == Kind.BILI &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistBiliDualWings(false)
        } else if (
            t.source.kind == Kind.PLUGIN &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistPluginDualWings(false)
        }
        touch()
    }

    fun closeRightPanel() {
        panel = ""
        if (
            t.source.kind == Kind.BILI &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistBiliDualWings(false)
        } else if (
            t.source.kind == Kind.PLUGIN &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistPluginDualWings(false)
        }
        touch()
    }

    fun panel(name: String) {
        panel = if (panel == name && name.isNotEmpty()) "" else name
        if (panel == "评论" && t.source.kind == Kind.BILI) {
            ensureRepliesLoaded()
            ensureBiliInteractionLoaded()
        } else if (panel == "评论" && t.source.kind == Kind.PLUGIN) {
            ensurePluginCommentsLoaded()
            ensurePluginInteractionLoaded()
        }
        if (
            panel.isEmpty() &&
                t.source.kind == Kind.BILI &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistBiliDualWings(false)
        } else if (
            panel.isEmpty() &&
                t.source.kind == Kind.PLUGIN &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistPluginDualWings(false)
        }
        touch()
    }

    fun leftWing(tab: String) {
        leftPanel = if (leftPanel == tab && tab.isNotEmpty()) "" else tab
        if ((leftPanel == "详情" || leftPanel == "选集") && t.source.kind == Kind.BILI) {
            ensureBiliMetaLoaded()
            ensureBiliInteractionLoaded()
        } else if (leftPanel == "详情" && t.source.kind == Kind.PLUGIN) {
            ensurePluginDetailLoaded()
            ensurePluginInteractionLoaded()
        }
        if (
            leftPanel.isEmpty() &&
                t.source.kind == Kind.BILI &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistBiliDualWings(false)
        } else if (
            leftPanel.isEmpty() &&
                t.source.kind == Kind.PLUGIN &&
                !t.isLive &&
                shouldClearBiliDualWingsOnWingClose(leftPanel, panel)
        ) {
            persistPluginDualWings(false)
        }
        touch()
    }

    fun setDanmakuMode(mode: DanmakuDisplayMode) {
        p = p.copy(dm = true, dmMode = mode.prefValue)
        if (mode != DanmakuDisplayMode.OVERLAY) {
            if (t.source.kind == Kind.BILI || (t.source.kind == Kind.PLUGIN && t.isLive && pluginCapabilities.liveChat)) {
                leftPanel = "弹幕流"
            }
        }
        touch()
    }

    private fun activeBili(): Bili = l.biliFor(t.source)

    /**
     * Switches video quality inside an active `Kind.PLUGIN` playback session while strictly
     * preserving current playback position, pause state, and episode queue (session-only).
     */
    fun switchPluginQuality(option: BiliVideoOption) {
        if (t.source.kind != Kind.PLUGIN) return
        if (option.qn == t.selectedVideoQn) return
        val curDesc = t.pluginPlayback ?: return
        val resumeAt =
            if (!pendingSeekActive) maxOf(time, exo?.currentPosition?.takeIf { it >= 0L } ?: 0L)
            else time
        cancelRetry()
        pluginQualityJob?.cancel()
        time = resumeAt
        bufferedMs = 0L
        retryController.setSeekPosition(resumeAt)
        error = ""
        loading = true

        // Fast-path: update already-resolved SABR or direct descriptor in-memory without redundant RPC
        val matchingSpec =
            curDesc.videoOptions.firstOrNull {
                it.itag == option.qn || it.height == option.qn || it.qualityId == option.qn.toString()
            }
        if (matchingSpec != null && curDesc.transport == PluginStreamTransport.UMP_SABR && curDesc.sabr != null) {
            triedSabrFallback = false
            triedSabrVideoItags.clear()
            triedSabrAudioItags.clear()
            val pairedAudio =
                dev.njzy.purevideo.player.sabr.pickBestSabrAudioForVideo(
                    curDesc.sabr.audioFormats,
                    matchingSpec,
                ) ?: curDesc.sabr.audioFormats.firstOrNull()
            pluginQualityJob =
                l.scope.launch {
                    val freshPoToken =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                PluginSourceClient(t.source, l.plugins).refreshPoToken(t.item.id, force = false)
                            }.getOrNull().orEmpty()
                        }.ifBlank { curDesc.sabr.poToken }
                    val updatedDesc =
                        curDesc.copy(
                            selectedQualityId = matchingSpec.qualityId.ifBlank { matchingSpec.itag.toString() },
                            sabr =
                                curDesc.sabr.copy(
                                    poToken = freshPoToken,
                                    selectedVideoItag = matchingSpec.itag,
                                    selectedAudioItag = pairedAudio?.itag ?: curDesc.sabr.selectedAudioItag,
                                ),
                        )
                    t =
                        buildPluginPlaybackTarget(
                            source = t.source,
                            item = t.item,
                            desc = updatedDesc,
                            episodeQueue = t.episodeQueue,
                            skipSegments = t.skipSegments,
                            externalIds = t.externalIds,
                            seekPreview = t.seekPreview,
                        )
                    resetVideoStreamMetrics(option.width, option.height)
                    speedMeter.reset()
                    flashShortcutHud("已切换画质 · ${option.label}")
                    retry++
                    touch()
                }
            return
        }
        if (matchingSpec != null && matchingSpec.url.isNotBlank()) {
            val updatedDesc =
                curDesc.copy(
                    videoUrl = matchingSpec.url,
                    videoUrls = matchingSpec.urls.ifEmpty { listOf(matchingSpec.url) },
                    selectedQualityId = matchingSpec.qualityId.ifBlank { matchingSpec.itag.toString() },
                )
            t =
                buildPluginPlaybackTarget(
                    source = t.source,
                    item = t.item,
                    desc = updatedDesc,
                    episodeQueue = t.episodeQueue,
                    skipSegments = t.skipSegments,
                    externalIds = t.externalIds,
                    seekPreview = t.seekPreview,
                )
            resetVideoStreamMetrics(option.width, option.height)
            speedMeter.reset()
            flashShortcutHud("已切换画质 · ${option.label}")
            retry++
            touch()
            return
        }

        val curSource = t.source
        val curItem = t.item
        val curQueue = t.episodeQueue
        val qid = matchingSpec?.qualityId?.ifBlank { option.qn.toString() } ?: option.qn.toString()
        pluginQualityJob =
            l.scope.launch {
                val fresh =
                    withContext(Dispatchers.IO) {
                        runCatching { PluginSourceClient(curSource, l.plugins).play(curItem, qid, curQueue) }
                    }
                val nextTarget = fresh.getOrNull()
                if (nextTarget != null) {
                    t = nextTarget
                    resetVideoStreamMetrics(option.width, option.height)
                    speedMeter.reset()
                    flashShortcutHud("已切换画质 · ${option.label}")
                    retry++
                } else {
                    loading = false
                    flashShortcutHud("画质切换失败，已保持当前清晰度")
                }
            }
        touch()
    }

    fun switchBiliQuality(option: BiliVideoOption) {
        if (t.source.kind != Kind.BILI) return
        if (t.isLive) {
            if (option.qn == t.selectedVideoQn) return
            cancelRetry()
            triedFallbackVideoUrls.clear()
            error = ""
            loading = true
            liveQualityJob?.cancel()
            val curItem = t.item
            liveQualityJob =
                l.scope.launch {
                    val fresh =
                        withContext(Dispatchers.IO) {
                            runCatching { activeBili().play(curItem, preferredQn = option.qn) }
                        }
                    val nextTarget = fresh.getOrNull()
                    if (nextTarget != null) {
                        t = nextTarget
                        speedMeter.reset()
                        flashShortcutHud("已切换画质 · ${option.label}")
                        retry++
                    } else {
                        loading = false
                        flashShortcutHud("画质切换失败，已保持当前线路")
                    }
                }
            touch()
            return
        }
        if (option.qn == t.selectedVideoQn && option.url == t.url) return
        val resumeAt =
            maxOf(
                time,
                exo?.currentPosition?.takeIf { it > 0L } ?: 0L,
            )
        cancelRetry()
        triedFallbackVideoUrls.clear()
        l.vault.set("bili_pref_qn", "${option.qn}")
        time = resumeAt
        bufferedMs = 0L
        retryController.setSeekPosition(resumeAt)
        error = ""
        loading = true
        val updatedItem = t.item.copy(colorHint = biliColorHintForOption(option))
        t = t.withBiliStreams(option, t.activeAudioOption, itemOverride = updatedItem)
        observedDvProfile5 = false
        resetVideoStreamMetrics(option.width, option.height)
        speedMeter.reset()
        retry++
        touch()
    }

    fun switchBiliAudio(option: BiliAudioOption) {
        if (t.source.kind != Kind.BILI) return
        if (option.id == t.selectedAudioId && option.url == t.audio) return
        val resumeAt =
            maxOf(
                time,
                exo?.currentPosition?.takeIf { it > 0L } ?: 0L,
            )
        cancelRetry()
        triedFallbackAudioIds.clear()
        l.vault.set("bili_pref_audio", "${option.id}")
        time = resumeAt
        bufferedMs = 0L
        retryController.setSeekPosition(resumeAt)
        error = ""
        loading = true
        t = t.withBiliStreams(t.activeVideoOption, option)
        speedMeter.reset()
        retry++
        touch()
    }

    fun ensureRepliesLoaded() {
        val key = "${t.item.aid}:$replyMode"
        if (repliesLoadedForKey == key && (replies.isNotEmpty() || replyIsEnd)) return
        loadReplies(reset = true)
    }

    fun switchReplyMode(mode: Int) {
        if (replyMode == mode) return
        replyMode = mode
        loadReplies(reset = true)
    }

    fun loadReplies(reset: Boolean) {
        if (t.source.kind != Kind.BILI) return
        if (!reset && (replyLoading || replyIsEnd)) return
        val offset = if (reset) "" else replyNextOffset
        val curMode = replyMode
        val aid = t.item.aid
        val bvid = t.item.id
        if (reset) {
            replyJob?.cancel()
            replies = emptyList()
            replyNextOffset = ""
            replyIsEnd = false
            replyError = ""
            expandedSubReplies.clear()
            subReplyHasMore.clear()
            subReplyPage.clear()
            subReplyLoading.clear()
        }
        replyLoading = true
        replyJob =
            l.scope.launch {
                try {
                    val page =
                        withContext(Dispatchers.IO) {
                            activeBili().replies(aid, bvid, curMode, offset)
                        }
                    if (replyMode == curMode && t.item.aid == aid) {
                        repliesLoadedForKey = "$aid:$curMode"
                        replyTotal = page.totalCount.coerceAtLeast(replyTotal)
                        replies =
                            if (reset) page.replies
                            else (replies + page.replies).distinctBy { it.rpid }
                        replyNextOffset = page.nextOffset
                        replyIsEnd = page.isEnd
                        replyError = ""
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    replyError = (e as? Failure)?.label ?: "评论加载失败"
                } finally {
                    replyLoading = false
                }
            }
    }

    fun loadSubReplies(rootRpid: Long, more: Boolean = false) {
        if (t.source.kind != Kind.BILI) return
        if (subReplyLoading[rootRpid] == true) return
        val nextPage = if (more) (subReplyPage[rootRpid] ?: 1) + 1 else 1
        val aid = t.item.aid
        val bvid = t.item.id
        subReplyLoading[rootRpid] = true
        l.scope.launch {
            try {
                val (items, hasMore) =
                    withContext(Dispatchers.IO) {
                        activeBili().subReplies(aid, bvid, rootRpid, nextPage)
                    }
                val existing = if (more) expandedSubReplies[rootRpid].orEmpty() else emptyList()
                expandedSubReplies[rootRpid] = (existing + items).distinctBy { it.rpid }
                subReplyHasMore[rootRpid] = hasMore
                subReplyPage[rootRpid] = nextPage
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep quiet on sub-reply transient errors
            } finally {
                subReplyLoading[rootRpid] = false
            }
        }
    }

    fun collapseSubReplies(rootRpid: Long) {
        expandedSubReplies.remove(rootRpid)
        subReplyHasMore.remove(rootRpid)
        subReplyPage.remove(rootRpid)
    }

    private fun emitBiliInteractionFeedback(msg: String) {
        if (msg.isBlank()) return
        biliInteractionFeedback = msg
        biliInteractionFeedbackSeq++
        flashShortcutHud(msg)
    }

    fun ensureBiliInteractionLoaded() {
        val bvid = t.item.id
        val aid = t.item.aid
        if (t.source.kind != Kind.BILI || t.isLive || !bvid.startsWith("BV")) return
        if (!t.source.isLoggedInBili) return
        if (biliInteractionLoadedBvid == bvid) return
        val startGen = biliInteractionGen
        l.scope.launch {
            val state =
                withContext(Dispatchers.IO) {
                    runCatching { activeBili().fetchArchiveRelationOrNull(bvid, aid) }.getOrNull()
                }
            if (state != null && t.item.id == bvid && biliInteractionGen == startGen) {
                biliInteractionLoadedBvid = bvid
                val merged =
                    biliInteraction.copy(
                        liked = state.liked,
                        coins = state.coins,
                        favorited = state.favorited,
                        following = state.following,
                    )
                biliInteraction = merged
                l.updateCachedBiliInteraction(t.source.id, bvid, merged)
            }
        }
    }

    private fun requireBiliLoggedInForInteraction(): Boolean {
        if (!t.source.isLoggedInBili) {
            emitBiliInteractionFeedback("请先扫码登录哔哩哔哩账号")
            return false
        }
        return true
    }

    fun performBiliLike() {
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        val bvid = t.item.id
        val aid = t.item.aid
        if (!bvid.startsWith("BV")) return
        val prev = biliInteraction
        val nextLike = !prev.liked
        val action = if (nextLike) InteractionAction.LIKE else InteractionAction.UNLIKE
        val optimistic = applyOptimisticInteraction(prev, action)
        biliInteractionGen++
        biliInteractionActionSeq++
        biliInteraction = optimistic
        biliInteractionBusy = true
        touch()
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().likeArchive(bvid, nextLike, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, action)
            biliInteraction = resolved
            if (res.ok || res.code == 65006 || res.code == 65004) {
                biliInteractionLoadedBvid = bvid
                l.updateCachedBiliInteraction(t.source.id, bvid, resolved)
            }
            emitBiliInteractionFeedback(
                res.message.ifBlank { if (res.ok) (if (nextLike) "已点赞" else "已取消点赞") else "点赞失败" }
            )
            biliInteractionBusy = false
        }
    }

    fun openBiliCoinPicker() {
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        if (biliInteraction.coins >= 2) {
            emitBiliInteractionFeedback("已达到本视频投币上限（最多 2 枚）")
            return
        }
        biliCoinPickerOpen = true
        touch()
    }

    fun performBiliCoin(multiply: Int, selectLike: Boolean) {
        biliCoinPickerOpen = false
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        val bvid = t.item.id
        val aid = t.item.aid
        if (!bvid.startsWith("BV")) return
        val prev = biliInteraction
        val optimistic =
            applyOptimisticInteraction(
                current = prev,
                action = InteractionAction.COIN,
                coinMultiply = multiply,
                coinSelectLike = selectLike,
            )
        biliInteractionGen++
        biliInteractionActionSeq++
        biliInteraction = optimistic
        biliInteractionBusy = true
        touch()
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().coinArchive(bvid, multiply, selectLike, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.COIN)
            biliInteraction = resolved
            if (res.ok || res.code == 34005) {
                biliInteractionLoadedBvid = bvid
                l.updateCachedBiliInteraction(t.source.id, bvid, resolved)
            }
            emitBiliInteractionFeedback(res.message.ifBlank { if (res.ok) "投币成功" else "投币失败" })
            biliInteractionBusy = false
        }
    }

    fun openBiliFavoriteSheet() {
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        if (t.item.aid.isBlank()) {
            emitBiliInteractionFeedback("缺少视频编号，暂无法收藏")
            return
        }
        biliFavSheetOpen = true
        touch()
    }

    fun fetchBiliFavoriteFolders(): List<FavoriteFolderOption> =
        activeBili().fetchFavoriteFolders(t.item.aid)

    fun performBiliFavoriteDeal(addIds: List<String>, delIds: List<String>, nowFavorited: Boolean) {
        biliFavSheetOpen = false
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        val aid = t.item.aid
        val bvid = t.item.id
        val prev = biliInteraction
        val optimistic =
            applyOptimisticInteraction(
                current = prev,
                action = InteractionAction.FAVORITE,
                favoriteTarget = nowFavorited,
            )
        biliInteractionGen++
        biliInteractionActionSeq++
        biliInteraction = optimistic
        biliInteractionBusy = true
        touch()
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().dealFavorite(aid, bvid, addIds, delIds) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.FAVORITE)
            biliInteraction = resolved
            if (res.ok) {
                biliInteractionLoadedBvid = bvid
                l.updateCachedBiliInteraction(t.source.id, bvid, resolved)
            }
            emitBiliInteractionFeedback(res.message.ifBlank { if (res.ok) "收藏夹已更新" else "收藏更新失败" })
            biliInteractionBusy = false
        }
    }

    fun performBiliTriple() {
        if (!requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        val bvid = t.item.id
        val aid = t.item.aid
        if (!bvid.startsWith("BV")) return
        val prev = biliInteraction
        val optimistic = applyOptimisticInteraction(prev, InteractionAction.TRIPLE)
        biliInteractionGen++
        biliInteractionActionSeq++
        biliInteraction = optimistic
        biliInteractionBusy = true
        touch()
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().tripleArchive(bvid, aid) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, InteractionAction.TRIPLE)
            biliInteraction = resolved
            if (res.ok) {
                biliInteractionLoadedBvid = bvid
                l.updateCachedBiliInteraction(t.source.id, bvid, resolved)
            }
            emitBiliInteractionFeedback(res.message.ifBlank { if (res.ok) "一键三连成功" else "一键三连失败" })
            biliInteractionBusy = false
        }
    }

    fun performBiliFollowCreator(mid: String) {
        if (mid.isBlank() || !requireBiliLoggedInForInteraction() || biliInteractionBusy) return
        val nextFollow = !biliInteraction.following
        val action =
            if (nextFollow) InteractionAction.FOLLOW_CREATOR
            else InteractionAction.UNFOLLOW_CREATOR
        val prev = biliInteraction
        val optimistic = applyOptimisticInteraction(prev, action)
        biliInteractionGen++
        biliInteractionActionSeq++
        biliInteraction = optimistic
        biliInteractionBusy = true
        touch()
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().modifyRelation(mid, nextFollow) }
            val resolved = resolveInteractionOutcome(prev, optimistic, res, action)
            biliInteraction = resolved
            if (res.ok) {
                l.updateCachedBiliInteraction(t.source.id, t.item.id, resolved)
            }
            emitBiliInteractionFeedback(
                res.message.ifBlank {
                    if (res.ok) (if (nextFollow) "已关注 UP 主" else "已取消关注") else "关注操作失败"
                }
            )
            biliInteractionBusy = false
        }
    }

    fun toggleReplyLike(target: BiliReply, rootRpidForSub: Long? = null) {
        if (!requireBiliLoggedInForInteraction()) return
        if (!replyLikeInFlight.add(target.rpid)) return
        val nextLiked = !target.liked
        val updated = applyOptimisticReplyLike(target, nextLiked)
        fun replaceInState(item: BiliReply) {
            if (rootRpidForSub == null) {
                replies = replies.map { if (it.rpid == item.rpid) item else it }
            } else {
                val cur = expandedSubReplies[rootRpidForSub] ?: return
                expandedSubReplies[rootRpidForSub] = cur.map { if (it.rpid == item.rpid) item else it }
            }
        }
        replaceInState(updated)
        touch()
        val aid = t.item.aid
        val bvid = t.item.id
        l.scope.launch {
            val res = withContext(Dispatchers.IO) { activeBili().likeReply(aid, bvid, target.rpid, nextLiked) }
            if (!res.ok) {
                replaceInState(target)
                flashShortcutHud(res.message.ifBlank { "评论点赞失败" })
            }
            replyLikeInFlight.remove(target.rpid)
        }
    }

    fun ensureBiliMetaLoaded() {
        if (t.source.kind != Kind.BILI || biliMetaLoaded || biliMetaLoading) return
        val isPgcEp =
            (t.item.itemType == "bili_pgc_ep" || t.item.id.startsWith("ep:")) &&
                t.episodeQueue.isNotEmpty()
        if (isPgcEp && biliSeasonEpisodes.isEmpty()) {
            biliSeasonTitle = "正片选集"
            biliSeasonEpisodes = t.episodeQueue
        }
        biliMetaLoading = true
        val item = t.item
        metaJob?.cancel()
        metaJob =
            l.scope.launch {
                try {
                    val (detailPage, relList) =
                        withContext(Dispatchers.IO) {
                            val b = activeBili()
                            val d = runCatching { b.detail(item) }.getOrNull()
                            val embeddedRelated = d?.biliDetailMeta?.related.orEmpty()
                            val rel =
                                when {
                                    embeddedRelated.isNotEmpty() -> embeddedRelated
                                    isPgcEp -> emptyList()
                                    else -> runCatching { b.related(item.id) }.getOrDefault(emptyList())
                                }
                            d to rel
                        }
                    if (t.item.id == item.id) {
                        biliDetailHero = detailPage?.hero
                        biliDetailMeta = detailPage?.biliDetailMeta
                        detailPage?.biliDetailMeta?.let { dm ->
                            val cached = l.cachedBiliInteraction(t.source.id, item.id)
                            biliInteraction =
                                biliInteraction.copy(
                                    likeCount = dm.likeCount.takeIf { it > 0L } ?: biliInteraction.likeCount,
                                    coinCount = dm.coinCount.takeIf { it > 0L } ?: biliInteraction.coinCount,
                                    favCount = dm.favCount.takeIf { it > 0L } ?: biliInteraction.favCount,
                                    liked = cached?.liked ?: if (biliInteractionLoadedBvid == item.id) biliInteraction.liked else dm.liked,
                                    coins = cached?.coins ?: if (biliInteractionLoadedBvid == item.id) biliInteraction.coins else dm.coins.coerceIn(0, 2),
                                    favorited = cached?.favorited ?: if (biliInteractionLoadedBvid == item.id) biliInteraction.favorited else dm.favorited,
                                    following = cached?.following ?: if (biliInteractionLoadedBvid == item.id) biliInteraction.following else dm.following,
                                )
                        }
                        if (isPgcEp) {
                            biliParts = emptyList()
                            if (biliSeasonEpisodes.isEmpty()) {
                                biliSeasonTitle = "正片选集"
                                biliSeasonEpisodes = t.episodeQueue
                            }
                            biliRelated = emptyList()
                        } else {
                            biliParts =
                                detailPage?.sections?.firstOrNull { it.name == "分 P" }?.entries.orEmpty()
                            val seasonSec =
                                detailPage?.sections?.firstOrNull {
                                    it.name != "分 P" && it.name != "UP 主" && it.entries.isNotEmpty()
                                }
                            biliSeasonTitle = seasonSec?.name.orEmpty()
                            biliSeasonEpisodes = seasonSec?.entries.orEmpty()
                            biliRelated = relList.filter { it.id != item.id }
                        }
                        biliMetaLoaded = true
                    }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    biliMetaLoading = false
                }
            }
    }

    fun switchToBiliEntry(entry: Entry) {
        if (t.source.kind != Kind.BILI) return
        autoNextCountdownSec = 0
        autoNextDismissedForKey = ""
        autoNextTriggeredForKey = autoNextSessionKey
        bufferedMs = 0L
        seekPreviewFrame = null
        reportBiliHistory(force = true)
        save()
        l.play(
            entry,
            at = 0L,
            episodeQueue = t.episodeQueue,
            carrySpeed = sanitizePlaybackSpeed(p.playSpeed),
            sourceOverride = t.source,
        )
    }

    fun reportBiliHistory(force: Boolean = false) {
        if (!t.source.isLoggedInBili || !started || t.isLive) return
        val now = elapsedRealtime()
        if (!force && now - lastBiliReportMs < 30_000L) return
        lastBiliReportMs = now
        val biliInstance = activeBili()
        val item = t.item
        val isEnded = ended
        val posSec = (if (isEnded) duration else time).coerceAtLeast(0L) / 1000L
        reports.launch { runCatching { biliInstance.reportProgress(item, posSec, finished = isEnded) } }
    }

    fun setPlayingState(play: Boolean) {
        if (play && ended) seek(0)
        playing = play
        exo?.playWhenReady = play
        mvc?.setPlaying(play)
        touch()
        send("/Progress")
        if (!play) reportBiliHistory(force = true)
    }

    /** True only when user is actively in playback state (not manually paused, not ended, no fatal error). */
    fun isActivelyPlayingForAutoPause(): Boolean = playing && !ended && error.isEmpty()

    /**
     * Graceful headset-off auto-pause for both Media3 (2D/3D) and 3D MVC Blu-ray (`MvcPlaybackSession`):
     * pauses playback cleanly, persists local progress, reports Emby/Jellyfin/Bilibili progress,
     * and summons the bottom control bar so resuming after donning the headset takes one pinch.
     */
    fun pauseForHeadsetDoff(reason: HeadsetDoffReason) {
        if (!isActivelyPlayingForAutoPause()) return
        autoNextCountdownSec = 0
        playing = false
        exo?.playWhenReady = false
        exo?.pause()
        mvc?.setPlaying(false)
        save()
        if (started) {
            send("/Progress")
            reportBiliHistory(force = true)
        }
        touch()
    }

    fun seek(ms: Long, summonControls: Boolean = true) {
        autoNextCountdownSec = 0
        autoNextTriggeredForKey = ""
        val now = elapsedRealtime()
        val target = ms.coerceIn(0, duration.coerceAtLeast(0))
        if (shouldResetAutoNextDismissalOnSeek(target, duration, p.playSpeed)) {
            autoNextDismissedForKey = ""
        }
        val origin =
            when {
                exo != null -> exo?.currentPosition?.takeIf { it >= 0L } ?: time
                mvc != null -> mvc?.currentPositionMs()?.takeIf { it >= 0L } ?: time
                else -> time
            }
        pendingSeek.beginSeek(
            targetMs = target,
            originMs = origin,
            nowMs = now,
            mvcRenderedPairs = mvcStats?.renderedPairs ?: -1L,
        )
        pendingSeekActive = pendingSeek.isPending
        time = target
        retryController.setSeekPosition(target)
        ended = false
        pgsCache.onSeekStarted(target, now)
        aiStereoSeekEpoch++
        pluginProgressReporter?.onSeek()
        exo?.seekTo(target)
        mvc?.seekToMs(target)
        if (summonControls) touch()
    }

    fun seekChapter(chapterIndex: Int, atMs: Long) {
        autoNextCountdownSec = 0
        autoNextTriggeredForKey = ""
        val now = elapsedRealtime()
        val target = atMs.coerceIn(0, duration.coerceAtLeast(0))
        if (shouldResetAutoNextDismissalOnSeek(target, duration, p.playSpeed)) {
            autoNextDismissedForKey = ""
        }
        val origin =
            when {
                exo != null -> exo?.currentPosition?.takeIf { it >= 0L } ?: time
                mvc != null -> mvc?.currentPositionMs()?.takeIf { it >= 0L } ?: time
                else -> time
            }
        pendingSeek.beginSeek(
            targetMs = target,
            originMs = origin,
            nowMs = now,
            mvcRenderedPairs = mvcStats?.renderedPairs ?: -1L,
        )
        pendingSeekActive = pendingSeek.isPending
        time = target
        retryController.setSeekPosition(target)
        ended = false
        pgsCache.onSeekStarted(target, now)
        aiStereoSeekEpoch++
        val m = mvc
        if (m != null) m.seekToChapter(chapterIndex) else exo?.seekTo(target)
        touch()
    }

    fun syncVolumeFromSystem(force: Boolean = false) {
        val am = audioManager ?: return
        if (!force && elapsedRealtime() - lastLocalVolumeWriteAtMs < 180L) return
        runCatching {
            val minStep = am.getStreamMinVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(0)
            val maxStep = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(minStep + 1)
            val muted = am.isStreamMute(AudioManager.STREAM_MUSIC)
            val rawStep = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val effStep = computeEffectiveVolumeStep(rawStep, muted, minStep, maxStep)
            val frac = systemVolumeStepToFraction(effStep, maxStep, minStep)
            if (systemMinVolumeStep != minStep) systemMinVolumeStep = minStep
            if (systemMaxVolumeStep != maxStep) systemMaxVolumeStep = maxStep
            if (systemMuted != (muted || effStep <= minStep)) systemMuted = (muted || effStep <= minStep)
            if (systemVolumeStep != effStep) systemVolumeStep = effStep
            if (effStep > minStep) lastNonZeroVolumeStep = effStep
            if (kotlin.math.abs(volume - frac) > 1e-4f) volume = frac
        }
    }

    fun applySystemVolumeStep(step: Int) {
        val am = audioManager
        val minStep =
            (runCatching { am?.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
                ?: systemMinVolumeStep)
                .coerceAtLeast(0)
        val maxStep =
            (runCatching { am?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrNull()
                ?: systemMaxVolumeStep)
                .coerceAtLeast(minStep + 1)
        val targetStep = step.coerceIn(minStep, maxStep)
        lastLocalVolumeWriteAtMs = elapsedRealtime()
        if (am != null) {
            runCatching {
                if (targetStep > minStep && am.isStreamMute(AudioManager.STREAM_MUSIC)) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0)
                }
                am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
                var verified = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(minStep, maxStep)
                // OEM fallback: if setStreamVolume was clamped or ignored, step safely via adjustStreamVolume
                if (verified != targetStep) {
                    val dir =
                        if (verified < targetStep) AudioManager.ADJUST_RAISE
                        else AudioManager.ADJUST_LOWER
                    var guard = 0
                    while (verified != targetStep && guard < (maxStep - minStep + 1)) {
                        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0)
                        val nextRead =
                            am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(minStep, maxStep)
                        if (nextRead == verified) break
                        verified = nextRead
                        guard++
                    }
                }
                val finalMuted = am.isStreamMute(AudioManager.STREAM_MUSIC) || verified <= minStep
                val finalEff = computeEffectiveVolumeStep(verified, finalMuted, minStep, maxStep)
                systemMinVolumeStep = minStep
                systemMaxVolumeStep = maxStep
                systemMuted = finalMuted
                systemVolumeStep = finalEff
                if (finalEff > minStep) lastNonZeroVolumeStep = finalEff
                volume = systemVolumeStepToFraction(finalEff, maxStep, minStep)
            }.onFailure {
                systemMinVolumeStep = minStep
                systemMaxVolumeStep = maxStep
                systemMuted = targetStep <= minStep
                systemVolumeStep = targetStep
                if (targetStep > minStep) lastNonZeroVolumeStep = targetStep
                volume = systemVolumeStepToFraction(targetStep, maxStep, minStep)
            }
        } else {
            systemMinVolumeStep = minStep
            systemMaxVolumeStep = maxStep
            systemMuted = targetStep <= minStep
            systemVolumeStep = targetStep
            if (targetStep > minStep) lastNonZeroVolumeStep = targetStep
            volume = systemVolumeStepToFraction(targetStep, maxStep, minStep)
        }
        // Keep internal player gain at 1.0f so hardware volume keys & UI stay 100% aligned
        exo?.volume = 1f
        mvc?.setVolume(1f)
        touch()
    }

    fun setVolumeLevel(v: Float) {
        val minStep = systemMinVolumeStep.coerceAtLeast(0)
        val maxStep = systemMaxVolumeStep.coerceAtLeast(minStep + 1)
        val targetStep = fractionToSystemVolumeStep(v, maxStep, minStep)
        if (targetStep != systemVolumeStep || (systemMuted && targetStep > minStep)) {
            applySystemVolumeStep(targetStep)
        } else {
            volume = systemVolumeStepToFraction(targetStep, maxStep, minStep)
            touch()
        }
    }

    fun stepSystemVolume(delta: Int) {
        applySystemVolumeStep(systemVolumeStep + delta)
    }

    fun toggleSystemMute() {
        val minStep = systemMinVolumeStep.coerceAtLeast(0)
        if (systemVolumeStep > minStep && !systemMuted) {
            lastNonZeroVolumeStep = systemVolumeStep
            applySystemVolumeStep(minStep)
        } else {
            applySystemVolumeStep(
                resolveUnmuteVolumeStep(lastNonZeroVolumeStep, systemMaxVolumeStep, minStep)
            )
        }
    }

    fun selectMvcAudio(track: DiscTrack) {
        mvcAudioPid = track.pid
        p = p.copy(audio = "pid:${track.pid}")
        mvc?.setAudioTrackPid(track.pid)
        touch()
    }

    fun selectMvcPgs(track: DiscTrack?) {
        if (track == null) {
            p = p.copy(text = "off")
            mvc?.setPgsTrack(0, false)
            cue = emptyList()
        } else {
            mvcPgsPid = track.pid
            p = p.copy(text = "pid:${track.pid}")
            mvc?.setPgsTrack(track.pid, true)
        }
        touch()
    }

    fun tap(delta: Long) {
        timeline.tap(delta, elapsedRealtime())
        skip = timeline.delta
        touch()
    }

    fun flashShortcutHud(text: String) {
        shortcutHudText = text
        shortcutHudSeq++
    }

    fun handleKeyboardShortcut(
        input: ShortcutKeyInput,
        textInputFocused: Boolean,
        seekGate: RepeatThrottleGate,
        volumeGate: RepeatThrottleGate,
    ): ShortcutDispatchOutcome {
        val ctx =
            PlayerShortcutContext(
                isTextInputFocused = textInputFocused,
                hasErrorDialog = error.isNotEmpty(),
                hasBottomPopover = activePopover != BottomPopover.NONE,
                hasRightPanel = panel.isNotEmpty(),
                hasLeftPanel = leftPanel.isNotEmpty(),
                isLocked = locked,
                isRetrying = retrying,
            )
        val action = mapPlayerShortcut(input, ctx)
        if (action == null) {
            return if (input.repeatCount > 0) ShortcutDispatchOutcome.IGNORED_REPEAT
            else ShortcutDispatchOutcome.PASS_THROUGH
        }
        val nowMs = elapsedRealtime()
        when (action) {
            PlayerShortcutAction.TogglePlayPause -> {
                val nextPlay = !playing
                setPlayingState(nextPlay)
                flashShortcutHud(if (nextPlay) "继续播放" else "已暂停")
                android.util.Log.i("PureVideoKey", "Player shortcut: TogglePlayPause -> playing=$nextPlay")
            }
            PlayerShortcutAction.Play -> {
                setPlayingState(true)
                flashShortcutHud("继续播放")
                android.util.Log.i("PureVideoKey", "Player shortcut: Play")
            }
            PlayerShortcutAction.Pause -> {
                setPlayingState(false)
                flashShortcutHud("已暂停")
                android.util.Log.i("PureVideoKey", "Player shortcut: Pause")
            }
            is PlayerShortcutAction.SeekRelative -> {
                if (!seekGate.shouldAccept(input.repeatCount, nowMs)) {
                    return ShortcutDispatchOutcome.CONSUMED
                }
                shortcutHudText = ""
                tap(action.deltaMs)
                android.util.Log.i(
                    "PureVideoKey",
                    "Player shortcut: SeekRelative deltaMs=${action.deltaMs} pendingSkip=$skip",
                )
            }
            is PlayerShortcutAction.VolumeStep -> {
                if (!volumeGate.shouldAccept(input.repeatCount, nowMs)) {
                    return ShortcutDispatchOutcome.CONSUMED
                }
                stepSystemVolume(action.delta)
                val pct = (volume * 100f + 0.5f).toInt().coerceIn(0, 100)
                flashShortcutHud(if (systemMuted || pct == 0) "已静音" else "音量 $pct%")
                android.util.Log.i(
                    "PureVideoKey",
                    "Player shortcut: VolumeStep delta=${action.delta} step=$systemVolumeStep/$systemMaxVolumeStep ($pct%)",
                )
            }
            PlayerShortcutAction.ToggleMute -> {
                toggleSystemMute()
                val pct = (volume * 100f + 0.5f).toInt().coerceIn(0, 100)
                flashShortcutHud(if (systemMuted || pct == 0) "已静音" else "音量 $pct%")
                android.util.Log.i(
                    "PureVideoKey",
                    "Player shortcut: ToggleMute muted=$systemMuted step=$systemVolumeStep ($pct%)",
                )
            }
            is PlayerShortcutAction.SpeedStep -> {
                if (isMvc3d) {
                    touch()
                    flashShortcutHud("3D 原盘固定 1.0×")
                    android.util.Log.i("PureVideoKey", "Player shortcut: SpeedStep ignored in 3D MVC")
                } else {
                    val nextSpeed = stepPlaybackSpeed(p.playSpeed, action.delta)
                    setPlaybackSpeed(nextSpeed)
                    flashShortcutHud("倍速 ${formatShortcutSpeedLabel(nextSpeed)}")
                    android.util.Log.i(
                        "PureVideoKey",
                        "Player shortcut: SpeedStep delta=${action.delta} speed=$nextSpeed",
                    )
                }
            }
            PlayerShortcutAction.PreviousEpisode -> {
                val prev = t.prevEpisode
                if (prev != null) {
                    android.util.Log.i("PureVideoKey", "Player shortcut: PreviousEpisode -> ${prev.name}")
                    playPrevEpisode()
                } else {
                    android.util.Log.i("PureVideoKey", "Player shortcut: PreviousEpisode no-op")
                }
            }
            PlayerShortcutAction.NextEpisode -> {
                val next = t.nextEpisode
                if (next != null) {
                    android.util.Log.i("PureVideoKey", "Player shortcut: NextEpisode -> ${next.name}")
                    playNextEpisode()
                } else {
                    android.util.Log.i("PureVideoKey", "Player shortcut: NextEpisode no-op")
                }
            }
            PlayerShortcutAction.Escape -> {
                val step = resolvePlayerEscapeStep(ctx)
                android.util.Log.i("PureVideoKey", "Player shortcut: Escape -> $step")
                when (step) {
                    PlayerEscapeStep.DISMISS_ERROR -> error = ""
                    PlayerEscapeStep.CLOSE_BOTTOM_POPOVER -> {
                        activePopover = BottomPopover.NONE
                        touch()
                    }
                    PlayerEscapeStep.CLOSE_RIGHT_PANEL -> {
                        panel = ""
                        touch()
                    }
                    PlayerEscapeStep.CLOSE_LEFT_PANEL -> {
                        leftPanel = ""
                        touch()
                    }
                    PlayerEscapeStep.UNLOCK_CONTROLS -> {
                        locked = false
                        touch()
                    }
                    PlayerEscapeStep.CANCEL_RETRY_AND_EXIT -> {
                        cancelRetry()
                        exitCinema()
                    }
                    PlayerEscapeStep.EXIT_PLAYER -> exitCinema()
                }
            }
        }
        return ShortcutDispatchOutcome.CONSUMED
    }

    var onExitCinema: (() -> Unit)? = null

    fun exitCinema() {
        onExitCinema?.invoke() ?: run { l.target = null }
    }

    val parent =
        if (t.source.caps.files)
            l.historyParent ?: l.frame.node.id.takeUnless { it == "home" } ?: t.source.root
        else ""

    fun save() {
        if (started && !t.isLive) runCatching { l.vault.write(t, p.copy(pos = if (ended) 0 else time), parent) }
    }

    fun send(event: String) {
        if (!t.source.isMediaServer) return
        val pos = time
        val paused = !playing
        reports.launch { runCatching { Emby(t.source).report(t, event, pos, paused) } }
    }

    fun create(out: Output): () -> Unit {
        val biliSeed = if (t.source.kind == Kind.BILI) t.activeVideoOption else null
        resetVideoStreamMetrics(biliSeed?.width ?: 0, biliSeed?.height ?: 0)
        hdrColor =
            t.item.colorHint?.let { hint ->
                mergeHdrColorInfo(
                    sampleMimeType = null,
                    codecs = null,
                    formatColorSpace = Format.NO_VALUE,
                    formatColorTransfer = Format.NO_VALUE,
                    formatColorRange = Format.NO_VALUE,
                    hint = hint,
                )
            } ?: HdrColorInfo.Unknown
        if (srcW > 0 && srcH > 0) {
            info = resolutionTracker.sourceInfo(hdrColor.displayLabel)
        }
        val hintIsHdr = hdrColor.isHdr
        val reqCodecSdr = wantCodecSdrToneMap
        val isPassthroughMode = ColorMappingMode.fromPref(p.colorMap) == ColorMappingMode.PASSTHROUGH
        spatialDiag =
            if (p.spatial == 2) "声道直出 (CHANNEL)" else "初始化中…"
        val factory =
            ScreenRenderers(
                l.ctx,
                if (p.spatial == 2) null else out.entity,
                p.spatial,
                reqCodecSdr,
                hintIsHdr,
                { diag -> spatialDiag = diag },
                { cs, ct, cr, sdrMapped -> updateDecodedColor(cs, ct, cr, sdrMapped) },
                { layout, rightFirst -> onSeiStereoDetected(layout, rightFirst) },
                isPassthroughMode,
            )
        activeRenderers = factory
        val renderer = RenderersFactory { handler, video, audio, text, meta ->
            factory
                .createRenderers(handler, video, audio, text, meta)
                .map { r ->
                    if (r is TextRenderer) {
                        r.experimentalSetLegacyDecodingEnabled(true)
                        object : ForwardingRenderer(r) {
                            override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
                                super.render(positionUs - shiftUs, elapsedRealtimeUs)
                        }
                    } else r
                }
                .toTypedArray()
        }
        val cinemaAudioAttrs =
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .build()
        val targetBitrateBps =
            t.activeVideoOption?.bandwidth?.takeIf { it > 0L }
                ?: t.item.versionSpec?.bitrateBps?.takeIf { it > 0L }
                ?: 0L
        val player =
            ExoPlayer.Builder(l.ctx, renderer)
                .setLoadControl(
                    buildCinemaLoadControl(
                        isLive = t.isLive,
                        targetBitrateBps = targetBitrateBps,
                    )
                )
                .apply {
                    if (t.isLive) {
                        setLivePlaybackSpeedControl(
                            DefaultLivePlaybackSpeedControl.Builder()
                                .setFallbackMinPlaybackSpeed(0.97f)
                                .setFallbackMaxPlaybackSpeed(1.05f)
                                .setTargetLiveOffsetIncrementOnRebufferMs(500L)
                                .build()
                        )
                    }
                }
                .setAudioAttributes(cinemaAudioAttrs, true)
                .build()
        exo = player
        player.addAnalyticsListener(
            object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    ad = decoderName
                }

                override fun onVideoDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    vd = decoderName
                    val isHw =
                        runCatching {
                            android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                                .codecInfos
                                ?.firstOrNull { !it.isEncoder && it.name.equals(decoderName, ignoreCase = true) }
                                ?.let { it.isHardwareAccelerated && !it.isSoftwareOnly }
                        }.getOrNull()
                    vdHardwareAccelerated = isHw
                    runCatching {
                        val vf = player.videoFormat
                        val itag = t.pluginPlayback?.sabr?.selectedVideoItag?.takeIf { it > 0 } ?: t.selectedVideoQn
                        val renderPath = eyesSurfaceFormat?.label?.let { "Eyes($it)" } ?: "DirectSurface"
                        android.util.Log.i(
                            "PureVideoPerf",
                            "videoDecoder=${formatVideoDecoderDiagnostic(decoderName, isHw)} mime=${vf?.sampleMimeType.orEmpty()} " +
                                "codecs=${vf?.codecs.orEmpty()} itag=$itag size=${vf?.width ?: 0}x${vf?.height ?: 0} " +
                                "fps=${vf?.frameRate ?: 0f} renderPath=$renderPath initMs=$initializationDurationMs",
                        )
                    }
                }

                override fun onDroppedVideoFrames(
                    eventTime: AnalyticsListener.EventTime,
                    droppedFrames: Int,
                    elapsedMs: Long,
                ) {
                    if (droppedFrames > 0) {
                        droppedVideoFrames += droppedFrames.toLong()
                    }
                    runCatching {
                        val bufMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
                        val renderPath = eyesSurfaceFormat?.label?.let { "Eyes($it)" } ?: "DirectSurface"
                        android.util.Log.w(
                            "PureVideoPerf",
                            "droppedFrames=$droppedFrames totalDropped=$droppedVideoFrames elapsedMs=$elapsedMs " +
                                "decoder=${formatVideoDecoderDiagnostic(vd, vdHardwareAccelerated)} " +
                                "fps=$sourceFps renderPath=$renderPath posMs=${player.currentPosition} bufAheadMs=$bufMs",
                        )
                    }
                }

                override fun onVideoInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    refreshVideoColorFromFormat(format)
                }

                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    val abr =
                        format.averageBitrate.takeIf { it > 0 }?.toLong()
                            ?: format.peakBitrate.takeIf { it > 0 }?.toLong()
                            ?: 0L
                    if (abr > 0L) activeAudioBitrateBps = abr
                }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    pcm =
                        with(audioTrackConfig) {
                            "$sampleRate Hz · ${Integer.bitCount(channelConfig)} ch · " +
                                if (encoding == C.ENCODING_PCM_16BIT) "PCM 16" else "编码 $encoding"
                        }
                }
            }
        )
        player.addListener(
            object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    val wasUnstarted = !started
                    loading = false
                    retryStatus = ""
                    pendingSeek.onFirstFrameRendered()
                    val now = elapsedRealtime()
                    if (wasUnstarted && visible && !barIdle) {
                        last = now
                    }
                    retryController.onFirstFrame(now)
                    if (pendingSeek.isPending) {
                        val pos =
                            pendingSeek.resolveReportedPosition(
                                reportedMs = player.currentPosition,
                                nowMs = now,
                                isPlayerReady = player.playbackState == Player.STATE_READY,
                            )
                        pendingSeekActive = pendingSeek.isPending
                        if (candidate == null) time = pos
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (
                        reason == Player.DISCONTINUITY_REASON_SEEK ||
                            reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                    ) {
                        pendingSeek.onSeekDiscontinuity()
                    }
                }

                override fun onCues(cues: CueGroup) {
                    val curMs = player.currentPosition.takeIf { it >= 0L } ?: time
                    cue = pgsCache.onCues(cues.cues.toList(), curMs, elapsedRealtime())
                }

                override fun onVideoSizeChanged(size: VideoSize) {
                    if (size.height > 0 && size.width > 0) {
                        w = size.width
                        h = size.height
                        ratio = w.toFloat() / h * size.pixelWidthHeightRatio
                        refreshVideoColorFromFormat(
                            lastVideoFormat ?: player.videoFormat,
                            size.width,
                            size.height,
                        )
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    groups = tracks
                    val selectedVideoFmt =
                        tracks.groups
                            .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
                            ?.let { g ->
                                (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let {
                                    g.getTrackFormat(it)
                                }
                            }
                            ?: player.videoFormat
                    if (selectedVideoFmt != null) {
                        refreshVideoColorFromFormat(selectedVideoFmt)
                    }
                    val selectedAudioFmt =
                        tracks.groups
                            .firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.isSelected }
                            ?.let { g ->
                                (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let {
                                    g.getTrackFormat(it)
                                }
                            }
                            ?: player.audioFormat
                    val selectedAudioBr =
                        selectedAudioFmt?.averageBitrate?.takeIf { it > 0 }?.toLong()
                            ?: selectedAudioFmt?.peakBitrate?.takeIf { it > 0 }?.toLong()
                            ?: 0L
                    if (selectedAudioBr > 0L) {
                        activeAudioBitrateBps = selectedAudioBr
                    }
                    if (
                        p.text == "off" &&
                            !player.trackSelectionParameters.disabledTrackTypes.contains(
                                C.TRACK_TYPE_TEXT
                            )
                    )
                        player.trackSelectionParameters =
                            player.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                .build()
                    tracks(tracks)
                        .filter {
                            (it.id == p.audio || it.id == p.text) &&
                                !it.group.isTrackSelected(it.idx)
                        }
                        .forEach { it.choose(player) }
                }

                override fun onPlaybackStateChanged(state: Int) {
                    runCatching {
                        if (state == Player.STATE_BUFFERING || state == Player.STATE_READY) {
                            val bufMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
                            android.util.Log.i(
                                "PureVideoPerf",
                                "state=${if (state == Player.STATE_BUFFERING) "BUFFERING" else "READY"} " +
                                    "posMs=${player.currentPosition} bufAheadMs=$bufMs decoder=$vd",
                            )
                        }
                    }
                    if (!retrying) {
                        loading = state == Player.STATE_BUFFERING
                    }
                    if (state == Player.STATE_READY && pendingSeek.isPending) {
                        val pos =
                            pendingSeek.resolveReportedPosition(
                                reportedMs = player.currentPosition,
                                nowMs = elapsedRealtime(),
                                isPlayerReady = true,
                            )
                        pendingSeekActive = pendingSeek.isPending
                        if (candidate == null) time = pos
                    }
                    ended = state == Player.STATE_ENDED
                    if (ended) {
                        if (started) {
                            pluginProgressReporter?.reportTerminal(elapsedRealtime(), time, ended = true)
                        }
                        pendingSeek.cancel()
                        pendingSeekActive = false
                        playing = false
                        touch()
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && !started) {
                        started = true
                        send("")
                    }
                }

                override fun onPlayerError(e: PlaybackException) {
                    runCatching {
                        android.util.Log.e(
                            "PureVideoPlay",
                            "onPlayerError code=${e.errorCode} (${e.errorCodeName}) " +
                                "cause=${e.cause?.javaClass?.simpleName} " +
                                "msg=${e.cause?.message?.take(160).orEmpty()} " +
                                "host=${dev.njzy.purevideo.core.source.bili.extractUrlHost(t.url)} " +
                                "audioHost=${dev.njzy.purevideo.core.source.bili.extractUrlHost(t.audio)} " +
                                "qn=${t.selectedVideoQn} audioId=${t.selectedAudioId} live=${t.isLive}",
                            e,
                        )
                    }
                    // Tiered UMP/SABR recovery:
                    // 1) Audio-only SABR error (e.g. sabr.no_audio_selected on IAMF itag 773) -> swap audio only, keep 4K video!
                    // 2) Video/codec SABR error -> step to next highest SABR track (e.g. 4K AV1 -> 4K VP9) & sync Quality panel!
                    // 3) Last resort ONLY -> direct fallback URL with cleared selectedQualityId & SDR colorHint!
                    val curPluginDesc = t.pluginPlayback
                    if (
                        !t.isLive &&
                            curPluginDesc != null &&
                            curPluginDesc.transport == PluginStreamTransport.UMP_SABR &&
                            curPluginDesc.sabr != null
                    ) {
                        val errMsg =
                            listOfNotNull(e.message, e.cause?.message).joinToString(" | ")
                        val isAudioErr = isAudioDecodePlaybackError(e.errorCode)
                        val failureKind =
                            dev.njzy.purevideo.player.sabr.classifySabrFallbackFailure(errMsg, isAudioErr)
                        val plan =
                            dev.njzy.purevideo.player.sabr.selectNextPluginSabrFallback(
                                currentDesc = curPluginDesc,
                                errorMessage = errMsg,
                                isAudioError = isAudioErr,
                                triedVideoItags = triedSabrVideoItags,
                                triedAudioItags = triedSabrAudioItags,
                                alreadyTriedDirectFallback = triedSabrFallback,
                            )
                        dev.njzy.purevideo.core.plugin.PlaybackDiagLog.record(
                            category = "cinema",
                            event = if (plan != null) "sabr_fallback" else "sabr_fallback_stopped",
                            fields =
                                mapOf(
                                    "itemId" to t.item.id,
                                    "errorCode" to e.errorCodeName,
                                    "failureKind" to failureKind.name,
                                    "err" to errMsg,
                                    "curV" to (curPluginDesc.sabr?.selectedVideoItag ?: 0),
                                    "curA" to (curPluginDesc.sabr?.selectedAudioItag ?: 0),
                                    "nextV" to (plan?.updatedDescriptor?.sabr?.selectedVideoItag ?: 0),
                                    "nextA" to (plan?.updatedDescriptor?.sabr?.selectedAudioItag ?: 0),
                                    "direct" to (plan?.usedDirectFallback == true),
                                    "triedVCount" to triedSabrVideoItags.size,
                                    "triedACount" to triedSabrAudioItags.size,
                                ),
                        )
                        if (plan != null) {
                            plan.triedAudioItag?.let { triedSabrAudioItags += it }
                            plan.triedVideoItag?.let { triedSabrVideoItags += it }
                            if (plan.usedDirectFallback) triedSabrFallback = true
                            val resumeAt =
                                maxOf(
                                    time,
                                    player.currentPosition.takeIf { it > 0L } ?: 0L,
                                )
                            cancelRetry()
                            time = resumeAt
                            retryController.setSeekPosition(resumeAt)
                            error = ""
                            loading = true
                            t =
                                buildPluginPlaybackTarget(
                                    source = t.source,
                                    item = t.item,
                                    desc = plan.updatedDescriptor,
                                    episodeQueue = t.episodeQueue,
                                    skipSegments = t.skipSegments,
                                    externalIds = t.externalIds,
                                    seekPreview = t.seekPreview,
                                )
                            resetVideoStreamMetrics(plan.newWidth, plan.newHeight)
                            speedMeter.reset()
                            flashShortcutHud(plan.toastMessage)
                            retry++
                            return
                        }
                    }
                    // Lightweight in-place recovery when live HLS falls behind Bilibili's short sliding window
                    if (
                        t.isLive &&
                            e.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                            behindLiveWindowTracker.allowInPlaceRecovery(elapsedRealtime())
                    ) {
                        error = ""
                        loading = true
                        player.seekToDefaultPosition()
                        player.prepare()
                        player.playWhenReady = playing
                        return
                    }
                    // Multi-node HLS/FLV failover for live rooms: immediately rotate to the next unused node/format URL
                    if (t.isLive && t.videoUrls.size > 1) {
                        triedFallbackVideoUrls += t.url
                        val nextLiveUrl = t.videoUrls.firstOrNull { it.isNotBlank() && it !in triedFallbackVideoUrls }
                        if (nextLiveUrl != null) {
                            cancelRetry()
                            behindLiveWindowTracker.reset()
                            error = ""
                            loading = true
                            t =
                                PlaybackTarget(
                                    source = t.source,
                                    item = t.item,
                                    url = nextLiveUrl,
                                    headers = t.headers,
                                    videoOptions = t.videoOptions,
                                    selectedVideoQn = t.selectedVideoQn,
                                    videoUrls = t.videoUrls,
                                    chunkedRange = false,
                                    isLive = true,
                                    liveRoomId = t.liveRoomId,
                                    pluginPlayback = t.pluginPlayback,
                                )
                            speedMeter.reset()
                            flashShortcutHud("正在切换备用直播线路…")
                            retry++
                            return
                        }
                    }
                    // Automatic codec / audio / quality degradation on decoder/format or HevcConfig container parse failure
                    if (
                        !t.isLive &&
                            dev.njzy.purevideo.core.source.bili.isContainerOrDecodeFallbackError(e.errorCode, e.cause) &&
                            (t.source.kind == Kind.BILI || t.videoOptions.isNotEmpty())
                    ) {
                        val isAudioErr = isAudioDecodePlaybackError(e.errorCode)
                        val fallback =
                            selectNextDecodeFallback(
                                current = t,
                                triedVideoUrls = triedFallbackVideoUrls,
                                triedAudioIds = triedFallbackAudioIds,
                                isAudioError = isAudioErr,
                            )
                        if (fallback != null) {
                            fallback.triedVideoUrl?.let { triedFallbackVideoUrls += it }
                            fallback.triedAudioId?.let { triedFallbackAudioIds += it }
                            val resumeAt =
                                maxOf(
                                    time,
                                    player.currentPosition.takeIf { it > 0L } ?: 0L,
                                )
                            cancelRetry()
                            time = resumeAt
                            retryController.setSeekPosition(resumeAt)
                            error = ""
                            loading = true
                            t = fallback.target
                            fallback.target.activeVideoOption?.let { opt ->
                                resetVideoStreamMetrics(opt.width, opt.height)
                            }
                            speedMeter.reset()
                            flashShortcutHud(fallback.toastMessage)
                            retry++
                            return
                        }
                    }
                    val causeTag = e.cause?.javaClass?.simpleName?.takeIf { it.isNotBlank() }
                    val msg =
                        if (causeTag != null) "播放中断 · ${e.errorCodeName} · $causeTag"
                        else "播放中断 · ${e.errorCodeName}"
                    handleRecoverableError(msg)
                }
            }
        )
        resetNetworkAndSeekState()
        activeDiscRef.set(null)
        loading = true
        pgsCache.reset()
        player.volume = 1f
        player.setPlaybackParameters(
            PlaybackParameters(resolveEffectivePlaybackSpeed(p.playSpeed, gestureTempSpeed))
        )
        player.setVideoSurface(out.surface)
        val mediaSource =
            media(
                ctx = l.ctx,
                t = t,
                transferListener = speedListener,
                onDiscOpened = { d -> activeDiscRef.set(d) },
                assSession = assSession,
                cdnHostHealth = cdnHostHealth,
            )
        if (t.isLive) {
            player.setMediaSource(mediaSource)
        } else {
            player.setMediaSource(mediaSource, time)
        }
        player.playWhenReady = playing
        player.prepare()
        return {
            if (player.playbackState == Player.STATE_READY && player.currentPosition > 0L) {
                time = player.currentPosition
                retryController.notePosition(time)
            }
            player.release()
            factory.close()
            if (activeRenderers === factory) activeRenderers = null
            activeDiscRef.set(null)
            exo = null
            bufferedMs = 0L
            pgsCache.reset()
            cue = emptyList()
            assBitmap = null
            assActive = false
        }
    }

    fun createMvc(out: Output): () -> Unit {
        val title = checkNotNull(t.title) { "缺少 3D 原盘标题" }
        resetVideoStreamMetrics()
        resetNetworkAndSeekState()
        loading = true
        vd = "edge264-mvc (多核 NEON · 三缓冲)"
        ad = "准备音频管线…"
        pcm = "未确认"
        mvcNetworkDiag = null
        mvcSpatialDiag = if (p.spatial == 2 || out.entity == null) "声道直出 (CHANNEL)" else "跟随银幕 (OBJECT)"
        val layoutInit = title.mvcLayout.ifBlank { if (title.ssif) "SSIF" else "Dual-M2TS" }
        info = "BD 3D MVC ($layoutInit) · 初始化中"
        val session =
            MvcPlaybackSession(
                ctx = l.ctx,
                target = t,
                title = title,
                surface = out.surface,
                screenEntity = if (p.spatial == 2) null else out.entity,
                spatialMode = p.spatial,
                initialPositionMs = time,
                initialPlaying = playing,
                initialSwapEyes = p.swap,
                initialAudioPid = mvcAudioPid,
                initialPgsPid = mvcPgsPid,
                initialPgsEnabled = p.text != "off",
                initialVolume = 1f,
                shiftUsProvider = { shiftUs },
                onSnapshot = { snap ->
                    mvcStats = snap.stats
                    mvcNetworkDiag = snap.networkDiag
                    val s = snap.stats
                    if (s.decoderThreads > 0) {
                        vd = "edge264-mvc (${s.decoderThreads} 线程 NEON · 三缓冲)"
                    }
                    if (s.width > 0 && s.height > 0) {
                        w = s.width
                        h = s.height
                        resolutionTracker.updateSourceDimensions(s.width, s.height)
                        resolutionTracker.updateDecodedDimensions(s.width, s.height)
                        syncResolutionStateFromTracker()
                        ratio = s.width.toFloat() / s.height
                    }
                    if (p.aspect == 0 && isAutoCropEnabledForMode(p, isMvc3d = true)) {
                        if (kotlin.math.abs(s.cropTopFrac - detectedCropTop) > 0.01f ||
                            kotlin.math.abs(s.cropBottomFrac - detectedCropBottom) > 0.01f
                        ) {
                            detectedCropTop = s.cropTopFrac
                            detectedCropBottom = s.cropBottomFrac
                        }
                    }
                    val layoutTag =
                        when (s.layout) {
                            MvcStreamLayout.SSIF_INTERLEAVED -> "SSIF"
                            MvcStreamLayout.DUAL_M2TS -> "Dual-M2TS"
                            MvcStreamLayout.BASE_ONLY_2D -> "2D 基础视图"
                            else -> layoutInit
                        }
                    val mvcColorTag =
                        if (s.lastFrameWasTrueStereo && s.missingDependentFrames == 0L)
                            "BD 3D MVC ($layoutTag) · FSBS ${s.sbsWidth}×${s.sbsHeight}"
                        else if (s.renderedPairs > 0L)
                            "依赖视图缺失 (降级单眼)"
                        else "BD 3D MVC ($layoutTag)"
                    info = resolutionTracker.sourceInfo(mvcColorTag)
                    ad = snap.audioDiag.decoderName
                    pcm = snap.audioDiag.pcmSummary
                    mvcSpatialDiag = snap.audioDiag.spatialSummary
                    mvcAudioPid = snap.selectedAudioPid
                    mvcPgsPid = snap.selectedPgsPid
                    if (snap.durationMs > 0L) duration = snap.durationMs
                    val effectivePos =
                        pendingSeek.resolveReportedPosition(
                            reportedMs = snap.positionMs,
                            nowMs = elapsedRealtime(),
                            isPlayerReady = !loading,
                            mvcRenderedPairs = s.renderedPairs,
                        )
                    pendingSeekActive = pendingSeek.isPending
                    if (candidate == null) time = effectivePos
                    ended = snap.ended
                    if (snap.ended && playing) {
                        pendingSeek.cancel()
                        pendingSeekActive = false
                        playing = false
                        touch()
                    }
                },
                onCues = { cues -> cue = cues },
                onFirstFrame = {
                    loading = false
                    retryStatus = ""
                    pendingSeek.onFirstFrameRendered()
                    val now = elapsedRealtime()
                    if (!started && visible && !barIdle) {
                        last = now
                    }
                    retryController.onFirstFrame(now)
                    if (!started) {
                        started = true
                        send("")
                    }
                },
                onError = { msg ->
                    handleRecoverableError(msg)
                },
                initialFeatherNorm = resolveEffectiveScreenFrameStyle(p, resolvedScene.ownsScreenGeometry).mvcFeatherNorm,
                initialCornerNorm = resolveEffectiveScreenFrameStyle(p, resolvedScene.ownsScreenGeometry).cornerNorm,
                initialAutoCrop = isAutoCropEnabledForMode(p, isMvc3d = true) && p.aspect == 0,
                initialManualCropTop = computeManualVerticalCrop(ratio, p.aspect, p.mode),
                initialManualCropBottom = computeManualVerticalCrop(ratio, p.aspect, p.mode),
                onAmbientPalette = { pal -> ambientPalette.set(pal) },
                onAmbientField = { field -> ambientField.set(field) },
            )
        mvc = session
        return {
            session.close()
            mvc = null
            mvcStats = null
            mvcNetworkDiag = null
            cue = emptyList()
            loading = false
        }
    }
}

@Composable
fun Cinema(l: Library, t: PlaybackTarget) {
    val a = remember { Session(l, t) }
    val p = a.p
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = androidx.compose.ui.platform.LocalView.current
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val shortcutScopeId = LocalWindowShortcutScope.current
    val spatialStateOwner = LocalSpatialContainerStateOwner.current
    var activePresenceMonitor by remember { mutableStateOf<HeadsetPresenceMonitor?>(null) }

    SideEffect {
        a.onExitCinema = {
            if (l.activePlaybackUsesSeparateWindow) {
                CinemaWindowHub.requestCloseCinema(ctx, l, navigator, reason = "cinema-exit")
            } else {
                l.target = null
            }
        }
    }

    // Keep Session's Tier 3 global toggle mirrors aligned with Library's live settings
    LaunchedEffect(
        l.autoPauseOnDoff,
        l.separateCinemaWindow,
        l.browseWindowPlacement,
        l.gestureHudPosition,
        l.gestureDoubleTapPlayPause,
        l.gestureLongPressSpeed,
        l.gestureHorizontalScrub,
        l.gestureLongPressDelayMs,
        l.gestureScrubMode,
        l.gestureScrubSensitivity,
        l.gestureDoubleTapWindow,
        l.gestureSpeedBreakoutMode,
        l.gesturePersistentPauseHud,
    ) {
        val placementId = l.browseWindowPlacement.id
        val hudPosPref = l.gestureHudPosition.prefValue
        val longPressSpd = sanitizeGestureLongPressSpeed(l.gestureLongPressSpeed)
        val longPressDelay = sanitizeGestureLongPressDelayMs(l.gestureLongPressDelayMs)
        val scrubModePref = l.gestureScrubMode.prefValue
        val scrubSens = sanitizeGestureScrubSensitivity(l.gestureScrubSensitivity)
        val doubleTapWinMs = l.gestureDoubleTapWindow.windowMs
        val breakoutPref = l.gestureSpeedBreakoutMode.prefValue
        if (
            a.p.autoPauseOnDoff != l.autoPauseOnDoff ||
                a.p.separateCinemaWindow != l.separateCinemaWindow ||
                a.p.browseWindowPlacement != placementId ||
                a.p.gestureHudPosition != hudPosPref ||
                a.p.gestureDoubleTapPlayPause != l.gestureDoubleTapPlayPause ||
                kotlin.math.abs(a.p.gestureLongPressSpeed - longPressSpd) > 0.01f ||
                a.p.gestureHorizontalScrub != l.gestureHorizontalScrub ||
                a.p.gestureLongPressDelayMs != longPressDelay ||
                a.p.gestureScrubMode != scrubModePref ||
                kotlin.math.abs(a.p.gestureScrubSensitivity - scrubSens) > 0.01f ||
                a.p.gestureDoubleTapWindowMs != doubleTapWinMs ||
                a.p.gestureSpeedBreakoutMode != breakoutPref ||
                a.p.gesturePersistentPauseHud != l.gesturePersistentPauseHud
        ) {
            a.p =
                a.p.copy(
                    autoPauseOnDoff = l.autoPauseOnDoff,
                    separateCinemaWindow = l.separateCinemaWindow,
                    browseWindowPlacement = placementId,
                    gestureHudPosition = hudPosPref,
                    gestureDoubleTapPlayPause = l.gestureDoubleTapPlayPause,
                    gestureLongPressSpeed = longPressSpd,
                    gestureHorizontalScrub = l.gestureHorizontalScrub,
                    gestureLongPressDelayMs = longPressDelay,
                    gestureScrubMode = scrubModePref,
                    gestureScrubSensitivity = scrubSens,
                    gestureDoubleTapWindowMs = doubleTapWinMs,
                    gestureSpeedBreakoutMode = breakoutPref,
                    gesturePersistentPauseHud = l.gesturePersistentPauseHud,
                )
        }
    }
    LaunchedEffect(a.playing, activePresenceMonitor) {
        activePresenceMonitor?.onUserPlaybackStateChanged(a.playing)
    }

    // Event-driven gesture state-machine timer (sleeps at 0% CPU when IDLE & Hidden)
    LaunchedEffect(a, a.gestureTickSignal) {
        while (true) {
            val nowMs = elapsedRealtime()
            val delayMs = a.gestureArbiter.nextScheduledTickDelayMs(nowMs) ?: break
            delay(delayMs)
            a.tickScreenGesture(elapsedRealtime())
        }
    }

    // Unconditional gesture safety abort on sustained window focus loss (debounced so transient
    // intra-activity Augment/decor focus flickers never kill an active scrub/hold), Activity pause/stop,
    // lock, or modal overlays.
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    LaunchedEffect(windowInfo.isWindowFocused) {
        if (!windowInfo.isWindowFocused) {
            delay(GESTURE_WINDOW_FOCUS_LOSS_DEBOUNCE_MS)
            if (!windowInfo.isWindowFocused) {
                a.handleScreenGestureCancel(
                    pointerId = null,
                    showInterruptToast = a.gestureArbiter.isScrubbing,
                )
            }
        }
    }
    DisposableEffect(lifecycle, a) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                    a.handleScreenGestureCancel(pointerId = null, showInterruptToast = false)
                }
            }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            a.handleScreenGestureCancel(pointerId = null, showInterruptToast = false)
        }
    }
    LaunchedEffect(
        a.locked,
        a.error,
        a.t.session,
        a.hasBottomPopoverOpen,
        a.panel,
        a.leftPanel,
        a.biliCoinPickerOpen,
        a.biliFavSheetOpen,
    ) {
        val guards = a.currentGestureGuards()
        if (guards.locked || guards.hasBlockingOverlay) {
            a.handleScreenGestureCancel(pointerId = null, showInterruptToast = false)
        }
    }
    LaunchedEffect(a.playing) {
        if (
            !a.playing &&
                (a.gestureArbiter.phase == SpatialGesturePhase.ARMING ||
                    a.gestureArbiter.phase == SpatialGesturePhase.LONG_PRESS_SPEED)
        ) {
            a.handleScreenGestureCancel(pointerId = null, showInterruptToast = false)
        }
    }

    // Persist Tier 3 global cinema preferences (atmosphere, screen look, spatial audio, auto-play next,
    // subtitle appearance, and Bilibili danmaku preferences) immediately whenever modified by the user.
    val isBiliSource = a.t.source.kind == Kind.BILI
    val isPluginSource = a.t.source.kind == Kind.PLUGIN
    val globalProjection =
        remember(p, isBiliSource, isPluginSource) {
            val existingGlobal = l.vault.readGlobalCinemaPrefs()
            extractGlobalCinemaPrefs(
                p = p,
                isBili = isBiliSource,
                previousBiliArea = existingGlobal?.biliArea,
                previousBiliDm = existingGlobal?.biliDm,
                previousBiliDualWings = existingGlobal?.biliDualWings ?: false,
                isPlugin = isPluginSource,
                previousPluginDualWings = existingGlobal?.pluginDualWings ?: false,
            )
        }
    LaunchedEffect(a.t.session) {
        if (a.t.source.kind == Kind.BILI && !a.t.isLive) {
            if (a.leftPanel == "详情" || a.leftPanel == "选集") {
                a.ensureBiliMetaLoaded()
                a.ensureBiliInteractionLoaded()
            }
            if (a.panel == "评论") {
                a.ensureRepliesLoaded()
                a.ensureBiliInteractionLoaded()
            }
        } else if (a.t.source.kind == Kind.PLUGIN && !a.t.isLive) {
            if (a.leftPanel == "详情") {
                a.ensurePluginDetailLoaded()
                a.ensurePluginInteractionLoaded()
            }
            if (a.panel == "评论") {
                a.ensurePluginCommentsLoaded()
                a.ensurePluginInteractionLoaded()
            }
        }
    }
    // Silently preload Bilibili or Plugin related metadata whenever auto-play next is enabled
    // so playback completion can smoothly count down even if the user never opened the left wing.
    LaunchedEffect(a.t.session, a.t.key, p.autoPlayNext, a.ended) {
        if (!a.t.isLive && p.autoPlayNext && a.t.nextEpisode == null) {
            if (a.t.source.kind == Kind.BILI && !a.biliMetaLoaded && !a.biliMetaLoading) {
                a.ensureBiliMetaLoaded()
            } else if (a.t.source.kind == Kind.PLUGIN && a.pluginRelated.isEmpty() && !a.pluginMetaLoading) {
                a.ensurePluginDetailLoaded()
            }
        }
    }
    var hasSyncedInitialGlobalPrefs by remember { mutableStateOf(false) }
    LaunchedEffect(globalProjection) {
        if (!hasSyncedInitialGlobalPrefs) {
            hasSyncedInitialGlobalPrefs = true
        } else {
            l.vault.writeGlobalCinemaPrefs(globalProjection)
        }
    }

    // Publish desired cinema environment target to app-level CinemaEnvironmentStageController
    // (driven purely by resolved CinemaScenePlugin SPI metadata — zero scene-specific branches)
    WatchCinemaSceneStage(a)
    val activeScene = a.resolvedScene
    val sceneP = a.scenePrefs
    LaunchedEffect(
        activeScene.pureBlackBackdrop,
        activeScene.dimLevel,
        activeScene.envTint,
        activeScene.hideHands,
    ) {
        CinemaEnvironmentState.publishTarget(
            CinemaEnvTarget(
                inPlayer = true,
                pureBlack = activeScene.pureBlackBackdrop,
                dim = activeScene.dimLevel,
                tint = activeScene.envTint,
                hideHands = activeScene.hideHands,
            )
        )
    }

    DisposableEffect(Unit) {
        view.keepScreenOn = true
        a.syncVolumeFromSystem()
        val volumeReceiver =
            object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent?.action == SYSTEM_VOLUME_CHANGED_ACTION) {
                        a.syncVolumeFromSystem()
                    }
                }
            }
        runCatching {
            l.ctx.registerReceiver(
                volumeReceiver,
                IntentFilter(SYSTEM_VOLUME_CHANGED_ACTION),
                Context.RECEIVER_EXPORTED,
            )
        }
        val presenceMonitor =
            HeadsetPresenceMonitor(
                ctx = l.ctx,
                lifecycle = lifecycle,
                spatialContainerStateOwner = spatialStateOwner,
                isEnabled = { l.autoPauseOnDoff },
                isPlaying = { a.isActivelyPlayingForAutoPause() },
                onAutoPause = { reason -> a.pauseForHeadsetDoff(reason) },
                onLifecycleStopAlwaysSave = { a.save() },
                onLifecycleResume = { a.syncVolumeFromSystem(force = true) },
            )
        activePresenceMonitor = presenceMonitor
        onDispose {
            if (activePresenceMonitor === presenceMonitor) activePresenceMonitor = null
            presenceMonitor.close()
            runCatching { l.ctx.unregisterReceiver(volumeReceiver) }
            PrewarmedMvcRegistry.release(a.t.prewarmToken)
            a.cancelRetry()
            a.assSession.close()
            a.pgsCache.reset()
            view.keepScreenOn = false
            a.save()
            if (a.started) {
                a.send("/Stopped")
                a.reportBiliHistory(force = true)
                a.pluginProgressReporter?.reportTerminal(elapsedRealtime(), a.time, ended = a.ended)
            }
        }
    }
    SideEffect { a.shiftUs = (p.delay * 1000000).toLong() }
    LaunchedEffect(a.t.key) {
        if (a.t.isPreview && a.t.previewNotice.isNotBlank()) {
            a.flashShortcutHud(a.t.previewNotice)
        }
    }
    LaunchedEffect(a.exo, p.playSpeed, a.gestureTempSpeed, a.isMvc3d) {
        if (!a.isMvc3d) {
            a.exo?.setPlaybackParameters(
                PlaybackParameters(resolveEffectivePlaybackSpeed(p.playSpeed, a.gestureTempSpeed))
            )
        }
    }
    LaunchedEffect(a.mvc, p.swap) { a.mvc?.setSwapEyes(p.swap) }
    LaunchedEffect(a.mvc, p.feather, p.corner, activeScene.ownsScreenGeometry) {
        val mvcFrameStyle = resolveEffectiveScreenFrameStyle(p, activeScene.ownsScreenGeometry)
        a.mvc?.setEdgeFeather(mvcFrameStyle.mvcFeatherNorm, mvcFrameStyle.cornerNorm)
    }
    val manualCropFrac = computeManualVerticalCrop(a.ratio, p.aspect, p.mode)
    val autoCropActive = isAutoCropEnabledForMode(p, a.isMvc3d)
    val effectiveCropLeft =
        if (!p.native && manualCropFrac <= 0.005f && autoCropActive && p.aspect == 0) a.detectedCropLeft
        else 0f
    val effectiveCropRight =
        if (!p.native && manualCropFrac <= 0.005f && autoCropActive && p.aspect == 0) a.detectedCropRight
        else 0f
    val effectiveCropTop =
        when {
            p.native -> 0f
            manualCropFrac > 0.005f -> manualCropFrac
            autoCropActive && p.aspect == 0 -> a.detectedCropTop
            else -> 0f
        }
    val effectiveCropBottom =
        when {
            p.native -> 0f
            manualCropFrac > 0.005f -> manualCropFrac
            autoCropActive && p.aspect == 0 -> a.detectedCropBottom
            else -> 0f
        }
    LaunchedEffect(a.mvc, autoCropActive, p.aspect, manualCropFrac) {
        a.mvc?.setVerticalCrop(
            autoCrop = (autoCropActive && p.aspect == 0),
            manualTopFrac = manualCropFrac,
            manualBottomFrac = manualCropFrac,
        )
        if (!autoCropActive || p.aspect != 0) {
            a.detectedCropLeft = 0f
            a.detectedCropTop = 0f
            a.detectedCropRight = 0f
            a.detectedCropBottom = 0f
        }
    }
    val out = a.output
    val useMvc = a.isMvc3d
    val reqCodecSdrKey = a.codecSdrRebuildKey
    // Keep BOTH ExoPlayer and MvcPlaybackSession alive across Surface swaps (e.g. HDR tone-map switch,
    // edge feathering, ambient glow) even when out briefly transitions non-null -> null -> non-null!
    var hasInitialOutput by remember(useMvc, p.spatial, reqCodecSdrKey, a.retry) { mutableStateOf(false) }
    if (out != null) hasInitialOutput = true
    val playerKey: Any = resolvePlayerKeepAliveKey(useMvc = useMvc, hasInitialOutput = hasInitialOutput)
    DisposableEffect(playerKey, p.spatial, reqCodecSdrKey, useMvc, a.retry) {
        val curOut = a.output
        val stop =
            if (curOut == null || !hasInitialOutput) null
            else
                runCatching { if (useMvc) a.createMvc(curOut) else a.create(curOut) }
                    .onFailure { a.error = "播放器初始化失败" }
                    .getOrNull()
        onDispose { stop?.invoke() }
    }
    LaunchedEffect(a.exo, a.mvc, out, useMvc, p.spatial) {
        if (!useMvc) {
            a.exo?.setVideoSurface(out?.surface)
            a.activeRenderers?.updateScreenEntity(if (p.spatial == 2) null else out?.entity)
        } else {
            a.mvc?.updateSurface(out?.surface)
        }
    }
    // Live bidirectional system volume polling (Android 14-16 frequently suppresses hidden
    // VOLUME_CHANGED_ACTION broadcasts for non-system apps; poll 250ms while popover open, 800ms idle)
    LaunchedEffect(a) {
        while (true) {
            delay(if (a.volumePopoverOpen) 250L else 800L)
            a.syncVolumeFromSystem()
        }
    }
    LaunchedEffect(a) {
        var saved = elapsedRealtime()
        while (true) {
            delay(65)
            val now = elapsedRealtime()
            val exoPlayer = a.exo
            val mvcPlayer = a.mvc
            a.speedBps = a.sampleCurrentSpeedBps(now)
            if (exoPlayer != null) {
                if (a.t.isLive) {
                    a.duration = 0L
                    if (a.bufferedMs != 0L) a.bufferedMs = 0L
                    if (a.playing && !a.loading) {
                        a.time = a.currentLiveClockMs()
                    }
                } else {
                    if (exoPlayer.duration > 0) a.duration = exoPlayer.duration
                    val nextBuffered =
                        resolveBufferedPositionMs(
                            rawBufferedMs = exoPlayer.bufferedPosition,
                            durationMs = a.duration,
                            isLive = false,
                            isLocalPlayback = a.isLocalPlayback,
                            isMvc = mvcPlayer != null || a.isMvc3d,
                        )
                    if (a.bufferedMs != nextBuffered) {
                        a.bufferedMs = nextBuffered
                    }
                    val isReady = exoPlayer.playbackState == Player.STATE_READY
                    if (isReady || a.pendingSeek.isPending) {
                        val pos =
                            a.pendingSeek.resolveReportedPosition(
                                reportedMs = exoPlayer.currentPosition,
                                nowMs = now,
                                isPlayerReady = isReady,
                            )
                        a.pendingSeekActive = a.pendingSeek.isPending
                        if (a.candidate == null) {
                            a.time = pos
                        }
                        if (isReady && !a.pendingSeek.isPending) {
                            a.retryController.notePosition(pos)
                        }
                    }
                }
            } else if (mvcPlayer != null) {
                if (a.bufferedMs != 0L) a.bufferedMs = 0L
                if (a.pendingSeek.isPending) {
                    val pos =
                        a.pendingSeek.resolveReportedPosition(
                            reportedMs = mvcPlayer.currentPositionMs(),
                            nowMs = now,
                            isPlayerReady = !a.loading,
                            mvcRenderedPairs = a.mvcStats?.renderedPairs ?: -1L,
                        )
                    a.pendingSeekActive = a.pendingSeek.isPending
                    if (a.candidate == null) {
                        a.time = pos
                    }
                } else if (a.time > 0L) {
                    a.retryController.notePosition(a.time)
                }
            } else {
                if (a.bufferedMs != 0L) a.bufferedMs = 0L
            }
            val mvcQueueStarved =
                mvcPlayer != null &&
                    !a.loading &&
                    a.started &&
                    a.playing &&
                    !a.ended &&
                    (a.mvcStats?.let { it.auQueueDepth == 0 && it.readyFrameQueueDepth == 0 } == true)
            val hudKind =
                when {
                    a.error.isNotEmpty() -> BufferingHudKind.NONE
                    a.retrying -> BufferingHudKind.RETRYING
                    a.pendingSeekActive -> BufferingHudKind.SEEKING
                    a.loading || mvcQueueStarved -> BufferingHudKind.BUFFERING
                    else -> BufferingHudKind.NONE
                }
            val hudVisibleNow =
                a.bufferingHudTracker.update(
                    isWaiting = hudKind != BufferingHudKind.NONE,
                    nowMs = now,
                    immediate = hudKind == BufferingHudKind.RETRYING,
                )
            a.bufferingHudKind = hudKind
            a.bufferingHudVisible = hudVisibleNow
            val activePlaying =
                when {
                    mvcPlayer != null ->
                        a.playing && !a.ended && !a.loading && !a.pendingSeekActive && !a.retrying && a.error.isEmpty()
                    exoPlayer != null ->
                        exoPlayer.isPlaying && !a.loading && !a.pendingSeekActive && !a.retrying && a.error.isEmpty()
                    else -> false
                }
            if (exoPlayer != null || mvcPlayer != null) {
                a.timeline.tick(now)?.let {
                    a.seek(a.time + it)
                    a.skip = 0
                }
                if (now - saved > 10000 && a.started) {
                    saved = now
                    a.save()
                    a.send("/Progress")
                    a.reportBiliHistory(force = false)
                }
                if (a.started && !a.ended) {
                    val readyForSync =
                        activePlaying ||
                            (!a.playing && !a.pendingSeekActive && exoPlayer?.playbackState == Player.STATE_READY)
                    a.pluginProgressReporter?.tick(
                        nowWallMs = now,
                        positionMs = a.time,
                        isPlaying = a.playing,
                        isReady = readyForSync,
                    )
                }
                a.retryController.onPlaybackTick(now, activePlaying)
                if (!a.ended) {
                    val sessionKey = a.autoNextSessionKey
                    val preEndSec =
                        resolvePreEndAutoNextCountdownSec(
                            positionMs = a.time,
                            durationMs = a.duration,
                            playSpeed = a.p.playSpeed,
                            enabled = a.p.autoPlayNext,
                            hasCandidate = a.autoNextCandidate != null,
                            dismissed = a.autoNextDismissedForKey == sessionKey,
                            isLive = a.t.isLive,
                            hasError = a.error.isNotEmpty(),
                            isLoading = a.loading || a.pendingSeekActive || a.candidate != null,
                        )
                    if (a.autoNextCountdownSec != preEndSec) {
                        a.autoNextCountdownSec = preEndSec
                    }
                }
            }
            val autoHideDecision =
                resolvePlayerControlsAutoHide(
                    visible = a.visible,
                    locked = a.locked,
                    activePlaying = activePlaying,
                    elapsedSinceLastTouchMs = now - a.last,
                    hasBlockingDrawer =
                        hasBlockingPlayerDrawer(a.panel, a.leftPanel, a.isPersistentDualWings),
                    hasBottomPopoverOpen = a.hasBottomPopoverOpen,
                    isTimelineScrubbing = a.candidate != null || a.timelineTapPreviewActive,
                    autoNextCountdownSec = a.autoNextCountdownSec,
                    hasError = a.error.isNotEmpty(),
                )
            if (autoHideDecision == PlayerControlsAutoHideDecision.AUTO_HIDE) {
                if (!a.barIdle) a.barIdle = true
            } else if (a.barIdle) {
                a.barIdle = false
            }
        }
    }
    // Deterministic smooth fade-out (~220ms) followed by real `a.visible = false` Augment unmount
    LaunchedEffect(a.visible, a.barIdle) {
        if (a.visible && a.barIdle) {
            delay(PLAYER_CONTROLS_FADE_OUT_MS)
            if (a.visible && a.barIdle) {
                a.visible = false
                a.barIdle = false
            }
        }
    }
    // Seamless auto-next completion handler:
    // - Normal videos (>= 8s): pre-end 5s countdown already ran during the final 5s, so switch
    //   immediately with zero pause upon playback completion.
    // - Ultra-short (< 8s) videos: run a brief 3s post-end countdown before switching.
    val autoNext = a.autoNextCandidate
    val autoNextKey = a.autoNextSessionKey
    val autoNextDismissed = a.autoNextDismissedForKey == autoNextKey
    val autoNextTriggered = a.autoNextTriggeredForKey == autoNextKey
    LaunchedEffect(
        a.ended,
        p.autoPlayNext,
        autoNext?.entry?.id,
        autoNext?.entry?.version,
        autoNext?.kind,
        autoNextDismissed,
        autoNextTriggered,
        a.error,
    ) {
        val candidate = autoNext
        if (
            a.ended &&
                p.autoPlayNext &&
                candidate != null &&
                !autoNextDismissed &&
                !autoNextTriggered &&
                a.error.isEmpty() &&
                !a.t.isLive
        ) {
            if (a.duration >= PRE_END_AUTO_NEXT_MIN_DURATION_MS) {
                a.autoNextCountdownSec = 0
                a.autoNextTriggeredForKey = autoNextKey
                a.playAutoNext(candidate)
            } else {
                for (sec in SHORT_VIDEO_POST_END_COUNTDOWN_SEC downTo 1) {
                    a.autoNextCountdownSec = sec
                    delay(1000L)
                    if (
                        !a.ended ||
                            !a.p.autoPlayNext ||
                            a.autoNextDismissedForKey == autoNextKey ||
                            a.autoNextTriggeredForKey == autoNextKey ||
                            a.error.isNotEmpty()
                    ) {
                        a.autoNextCountdownSec = 0
                        return@LaunchedEffect
                    }
                }
                a.autoNextCountdownSec = 0
                if (
                    a.ended &&
                        a.p.autoPlayNext &&
                        a.autoNextDismissedForKey != autoNextKey &&
                        a.autoNextTriggeredForKey != autoNextKey &&
                        a.error.isEmpty()
                ) {
                    a.autoNextTriggeredForKey = autoNextKey
                    a.playAutoNext(candidate)
                }
            }
        } else if (a.ended) {
            a.autoNextCountdownSec = 0
        }
    }
    // Activate native libass rendering whenever an embedded or external ASS/SSA subtitle track is selected
    LaunchedEffect(a.groups, a.assTrackRevision, p.text, p.assRichRender, a.isMvc3d, a.t.url) {
        val selectedAss =
            if (!p.assRichRender || a.isMvc3d || p.text == "off" || !a.assSession.isNativeReady) {
                null
            } else {
                findSelectedAssTrack(a.groups, a.t)
            }
        if (selectedAss == null) {
            a.assSession.activateTrack(null, false)
            a.assActive = false
            a.assBitmap = null
            a.assEngineDiag = if (!p.assRichRender) "已关闭 (纯文本模式)" else "待命"
            return@LaunchedEffect
        }
        val (trackKey, isExternal) = selectedAss
        if (isExternal && !a.assSession.hasTrackData(trackKey, true)) {
            val utf8 =
                withContext(Dispatchers.IO) {
                    runCatching { fetchExternalSubtitleUtf8(l.ctx, a.t, trackKey) }.getOrNull()
                }
            if (utf8 != null && utf8.isNotEmpty()) {
                a.assSession.registerExternalScript(trackKey, utf8)
            }
        } else if (!isExternal && !a.mkvFontsScanned) {
            a.needMkvFontScan = true
        }
        a.assSession.activateTrack(trackKey, isExternal)
        a.assActive = a.assSession.hasTrackData(trackKey, isExternal)
        android.util.Log.i(
            "PureAssJni",
            "ASS track key=${sanitizeSubtitleTrackKeyForLog(trackKey)} ext=$isExternal active=${a.assActive} native=${a.assSession.isNativeReady}",
        )
        a.assEngineDiag =
            if (a.assActive) {
                if (isExternal) "libass 原生排版 (外挂 ASS)" else "libass 原生排版 (MKV 内嵌)"
            } else {
                "纯文本回退"
            }
    }
    // Delay MKV embedded font scanning on remote HTTP streams until stable post-first-frame
    // playback (`started && !loading` continuously for 2.5s), always with `disablePrefetch = true`.
    LaunchedEffect(a.needMkvFontScan, a.started, a.loading, a.t.url, a.error) {
        if (!a.needMkvFontScan || a.mkvFontsScanned || a.error.isNotEmpty()) return@LaunchedEffect
        val isRemoteHttp =
            !a.isLocalPlayback &&
                a.t.source.kind != Kind.SMB &&
                (a.t.url.startsWith("http://", ignoreCase = true) ||
                    a.t.url.startsWith("https://", ignoreCase = true))
        if (isRemoteHttp) {
            if (!a.started || a.loading) return@LaunchedEffect
            delay(2_500L)
            if (!a.started || a.loading || a.error.isNotEmpty()) return@LaunchedEffect
        }
        a.mkvFontsScanned = true
        a.needMkvFontScan = false
        val fonts =
            withContext(Dispatchers.IO) {
                runCatching { loadMkvFontsForTarget(l.ctx, a.t, disablePrefetch = true) }
                    .getOrDefault(emptyList())
            }
        if (fonts.isNotEmpty()) {
            a.assSession.addEmbeddedFonts(fonts)
        }
    }
    // Render active libass subtitle frames at ~30 fps with zero-copy unchanged-frame skip
    LaunchedEffect(a.assActive, a.w, a.h) {
        if (!a.assActive) {
            a.assBitmap = null
            return@LaunchedEffect
        }
        a.assSession.updateFrameSize(a.w, a.h)
        while (a.assActive) {
            val renderMs = (a.time - (a.p.delay * 1000f).toLong()).coerceAtLeast(0L)
            val (changed, bmp) =
                withContext(Dispatchers.Default) { a.assSession.renderAt(renderMs) }
            if (changed) {
                a.assBitmap = bmp
            }
            delay(33L)
        }
    }
    // Shared Bilibili danmaku loader:
    // - Live rooms (`a.t.isLive`): real-time WebSocket danmaku (`BiliLiveDanmakuClient`), cleanly closed on exit!
    // - VOD (`!a.t.isLive`): 6-minute protobuf segments with 18s ahead prefetch & 10s boundary tail retention.
    val needBiliDanmaku =
        a.t.source.kind == Kind.BILI && (a.p.dm || a.leftPanel == "弹幕流")

    DisposableEffect(a.t.isLive, a.t.liveRoomId, needBiliDanmaku) {
        if (!a.t.isLive || a.t.liveRoomId <= 0L || !needBiliDanmaku) {
            return@DisposableEffect onDispose {}
        }
        val b = l.biliFor(a.t.source)
        val liveClient =
            b.createLiveDanmakuClient(
                roomId = a.t.liveRoomId,
                timestampProvider = { a.currentLiveClockMs() + 50L },
                onDanmaku = { incoming ->
                    l.scope.launch(Dispatchers.Main) {
                        val merged = (a.danmakuList + incoming).takeLast(360)
                        a.danmakuList = merged
                    }
                },
            )
        liveClient.start()
        onDispose {
            liveClient.close()
        }
    }

    // Platform-agnostic live chat / real-time danmaku poller for `Kind.PLUGIN` live streams
    // declaring `capabilities.liveChat = true`. Feeds both the live chat sidebar AND DanmakuEngine.
    val needPluginLiveChat =
        a.t.source.kind == Kind.PLUGIN &&
            a.t.isLive &&
            a.pluginCapabilities.liveChat &&
            (a.p.dm || a.leftPanel == "弹幕流" || a.panel == "弹幕")

    LaunchedEffect(a.t.source.id, a.t.item.id, a.t.isLive, needPluginLiveChat) {
        if (!needPluginLiveChat) return@LaunchedEffect
        val itemId = a.t.item.id
        if (itemId.isBlank()) return@LaunchedEffect
        val pluginClient = dev.njzy.purevideo.core.plugin.PluginSourceClient(a.t.source, l.plugins)
        var cursor = ""
        var consecutiveErrors = 0
        while (true) {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching { pluginClient.pollLiveChat(itemId = itemId, cursor = cursor) }
                }
            var waitMs = 3_000L
            res.onSuccess { batch ->
                consecutiveErrors = 0
                if (batch.nextCursor.isNotBlank()) cursor = batch.nextCursor
                a.appendPluginLiveChatBatch(batch)
                if (batch.ended) return@LaunchedEffect
                waitMs = batch.pollIntervalMs.coerceIn(1_500L, 12_000L)
            }.onFailure { err ->
                if (err is CancellationException) throw err
                consecutiveErrors++
                if (consecutiveErrors >= 3 && a.pluginLiveChatMessages.isEmpty()) {
                    a.pluginLiveChatError = "实时聊天暂时不可用，重试中…"
                }
                waitMs = (3_000L * consecutiveErrors.coerceAtMost(4))
            }
            delay(waitMs)
        }
    }

    val biliDanmakuPlan by
        remember(a, a.t.source.kind, a.t.isLive) {
            derivedStateOf {
                if (a.t.source.kind == Kind.BILI && !a.t.isLive) resolveDanmakuSegmentPlan(a.time)
                else (0L to null)
            }
        }
    val biliDanmakuSeg = biliDanmakuPlan.first
    val biliDanmakuPrefetchSeg = biliDanmakuPlan.second
    val danmakuSegCache = remember(a.t.item.id, a.t.item.version) { mutableMapOf<Long, List<Dan>>() }
    LaunchedEffect(needBiliDanmaku, a.t.isLive, a.t.item.id, a.t.item.version, biliDanmakuSeg, biliDanmakuPrefetchSeg) {
        if (!needBiliDanmaku || a.t.isLive || biliDanmakuSeg <= 0L) return@LaunchedEffect
        suspend fun fetchSegment(seg: Long): List<Dan> {
            danmakuSegCache[seg]?.let { return it }
            val loaded =
                withContext(Dispatchers.IO) {
                    runCatching {
                            val b = l.biliFor(a.t.source)
                            b.comments(a.t.item, seg)
                        }
                        .getOrDefault(emptyList())
                }
            danmakuSegCache[seg] = loaded
            return loaded
        }
        val needInitialFetch = !danmakuSegCache.containsKey(biliDanmakuSeg)
        if (needInitialFetch && a.danmakuList.isEmpty()) a.danmakuLoading = true
        val curList = fetchSegment(biliDanmakuSeg)
        val prevTailList =
            if (biliDanmakuSeg > 1L) danmakuSegCache[biliDanmakuSeg - 1L].orEmpty()
            else emptyList()
        val prevTailMinAt =
            ((biliDanmakuSeg - 1L) * DANMAKU_SEGMENT_DURATION_MS - DANMAKU_BOUNDARY_RETAIN_TAIL_MS)
                .coerceAtLeast(0L)
        var merged =
            if (prevTailList.isNotEmpty()) {
                mergeDanmakuSegments(prevTailList, curList, retainPrimaryMinAtMs = prevTailMinAt)
            } else {
                curList
            }
        a.danmakuList = merged
        a.danmakuLoading = false

        // Prefetch seg + 1 ~18s before the 6-minute boundary and merge smoothly
        if (biliDanmakuPrefetchSeg != null && biliDanmakuPrefetchSeg > biliDanmakuSeg) {
            val nextList = fetchSegment(biliDanmakuPrefetchSeg)
            if (nextList.isNotEmpty()) {
                merged = mergeDanmakuSegments(merged, nextList)
                a.danmakuList = merged
            }
        }
    }
    // Sync PICO OS 6 bottom CaptionBar / App Icon visibility cleanly with player controls & overlays
    val captionBarTargetVisible =
        resolvePlayerCaptionBarVisible(
            visible = a.visible,
            barIdle = a.barIdle,
            locked = a.locked,
            panel = a.panel,
            leftPanel = a.leftPanel,
            hasBottomPopoverOpen = a.hasBottomPopoverOpen,
            hasError = a.error.isNotEmpty(),
            autoNextCountdownSec = a.autoNextCountdownSec,
            isScrubbing = a.candidate != null,
            persistentBiliDualWings = a.isPersistentDualWings,
        )
    val captionBarDelayMs =
        resolvePlayerCaptionBarTransitionDelayMs(
            targetVisible = captionBarTargetVisible,
            controlsVisible = a.visible,
            barIdle = a.barIdle,
            locked = a.locked,
        )
    LaunchedEffect(captionBarTargetVisible, captionBarDelayMs) {
        if (captionBarDelayMs > 0L) {
            delay(captionBarDelayMs)
        }
        l.playerControlsVisible = captionBarTargetVisible
    }
    DisposableEffect(a, shortcutScopeId) {
        val shortcutToken = Any()
        val seekGate = RepeatThrottleGate(120L)
        val volumeGate = RepeatThrottleGate(90L)
        KeyboardShortcutRegistry.register(
            shortcutToken,
            "Cinema",
            scopeId = shortcutScopeId,
        ) { input, textFocused ->
            a.handleKeyboardShortcut(input, textFocused, seekGate, volumeGate)
        }
        onDispose {
            KeyboardShortcutRegistry.unregister(shortcutToken, scopeId = shortcutScopeId)
            l.playerControlsVisible = true
        }
    }
    LaunchedEffect(a.shortcutHudSeq) {
        if (a.shortcutHudText.isNotEmpty()) {
            delay(1_200L)
            a.shortcutHudText = ""
        }
    }
    LaunchedEffect(a.biliInteractionFeedbackSeq) {
        if (a.biliInteractionFeedback.isNotEmpty()) {
            delay(2_600L)
            a.biliInteractionFeedback = ""
        }
    }

    BackHandler {
        when {
            a.biliCoinPickerOpen -> a.biliCoinPickerOpen = false
            a.biliFavSheetOpen -> a.biliFavSheetOpen = false
            a.retrying -> {
                a.cancelRetry()
                a.exitCinema()
            }
            a.error != "" -> a.error = ""
            a.activePopover != BottomPopover.NONE -> a.activePopover = BottomPopover.NONE
            a.panel != "" -> a.panel = ""
            a.leftPanel != "" -> a.leftPanel = ""
            a.locked -> a.locked = false
            else -> a.exitCinema()
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize()
            .let { if (p.native) it.background(PVColors.playerBackdrop) else it }
    ) {
        val windowW = maxWidth
        val windowH = maxHeight
        val glowActive = !p.native && p.glowEnabled && p.glow > 0.01f
        val glowMarginDp = computeGlowMarginDp(glowActive, p.glow).dp
        val fittedRect =
            computeFittedVideoRect(
                windowW = windowW.value,
                windowH = windowH.value,
                rawRatio = a.ratio,
                aspectPreset = p.aspect,
                stereoMode = p.mode,
                glowMargin = glowMarginDp.value,
                cropTopFrac = effectiveCropTop,
                cropBottomFrac = effectiveCropBottom,
                cropLeftFrac = effectiveCropLeft,
                cropRightFrac = effectiveCropRight,
            )
        val augmentOffsets =
            computePlayerAugmentOffsets(
                windowW = windowW.value,
                windowH = windowH.value,
                fittedRect = fittedRect,
            )

        // Sync active video aspect ratio & glow margin into HomePage's aspect-aware window sizing
        LaunchedEffect(fittedRect.aspect, glowMarginDp) {
            l.updateActiveVideoGeometry(fittedRect.aspect, glowMarginDp.value)
        }
        // Persist manual corner-drag window resize & recover any post-resize aspect drift (>16dp)
        LaunchedEffect(windowW, windowH, fittedRect.width, fittedRect.height, fittedRect.aspect, l.resize) {
            delay(380L)
            val actualW = windowW.value.roundToInt()
            val actualH = windowH.value.roundToInt()
            android.util.Log.i(
                "PureVideoWindow",
                "Cinema geometry: window=${actualW}x${actualH}dp fitted=${fittedRect.width.roundToInt()}x${fittedRect.height.roundToInt()}dp " +
                    "(aspect=${"%.2f".format(fittedRect.aspect)}, bottomBarOffsetY=${"%.1f".format(augmentOffsets.bottomBarOffsetY)}, " +
                    "wingYaw=${"%.1f".format(augmentOffsets.sideWingYawDegrees)}deg, wingH=${augmentOffsets.sidePanelHeight.roundToInt()}dp)",
            )
            val elapsedSinceProg = elapsedRealtime() - l.lastProgrammaticResizeAtMs
            if (elapsedSinceProg < 1100L) {
                delay((1150L - elapsedSinceProg).coerceAtLeast(100L))
                l.recoverDetachedPlayerWindowIfNeeded(
                    actualWidthDp = actualW,
                    actualHeightDp = actualH,
                    fittedWidthDp = fittedRect.width,
                    fittedHeightDp = fittedRect.height,
                    videoAspect = fittedRect.aspect,
                )
            } else {
                l.noteUserDraggedWindow(
                    actualWidthDp = actualW,
                    actualHeightDp = actualH,
                    fittedWidthDp = fittedRect.width,
                    fittedHeightDp = fittedRect.height,
                    videoAspect = fittedRect.aspect,
                )
            }
        }

        Screen(
            p = sceneP,
            ratio = a.ratio,
            videoW = a.w,
            videoH = a.h,
            lightingSurfaceW =
                if (a.decodedW > 0 && a.decodedH > 0) a.decodedW
                else if (a.srcW > 0 && a.srcH > 0) a.srcW
                else a.w,
            lightingSurfaceH =
                if (a.decodedW > 0 && a.decodedH > 0) a.decodedH
                else if (a.srcW > 0 && a.srcH > 0) a.srcH
                else a.h,
            videoFps = a.sourceFps,
            isMvc3d = useMvc,
            hdrColor = a.hdrColor,
            toneMapDecision = a.toneMapDecision,
            rawAmbientRef = a.ambientPalette,
            rawAmbientFieldRef = a.ambientField,
            cropLeftFrac = effectiveCropLeft,
            cropTopFrac = effectiveCropTop,
            cropRightFrac = effectiveCropRight,
            cropBottomFrac = effectiveCropBottom,
            allow2dAutoCrop = true,
            aiStereoSeekEpoch = a.aiStereoSeekEpoch,
            resolvedScene = activeScene,
            stageSceneSession = a.takeIf { activeScene.ownsScreenGeometry || CinemaSceneHost.isHoldingStage(a) },
            onDetectedBars = { leftF, topF, rightF, botF ->
                if (isAutoCropEnabledForMode(a.p, a.isMvc3d) && a.p.aspect == 0) {
                    if (
                        kotlin.math.abs(leftF - a.detectedCropLeft) > 0.005f ||
                            kotlin.math.abs(topF - a.detectedCropTop) > 0.005f ||
                            kotlin.math.abs(rightF - a.detectedCropRight) > 0.005f ||
                            kotlin.math.abs(botF - a.detectedCropBottom) > 0.005f
                    ) {
                        a.detectedCropLeft = leftF
                        a.detectedCropTop = topF
                        a.detectedCropRight = rightF
                        a.detectedCropBottom = botF
                    }
                }
            },
            onEyesSurfaceFormat = { fmt -> a.eyesSurfaceFormat = fmt },
            onAiStereoStats = { st -> a.aiStereoStats = st },
            onAiStereoFailure = { reason ->
                android.util.Log.w(
                    "PureVideoMono2Stereo",
                    "AI 2D→3D init failed, fallback to 2D: $reason",
                )
                if (a.p.aiStereoEnabled) {
                    a.p = a.p.copy(aiStereoEnabled = false)
                }
                a.aiStereoStats = null
                a.flashShortcutHud("2D 转 3D 开启失败，已恢复 2D 播放")
            },
            onDynamicLightUnavailable = { msg ->
                a.sceneDynamicLightUnavailable = true
                a.flashShortcutHud(msg)
            },
            onScreenTap = { a.onScreenTap() },
            gestureHandler = a.screenGestureHandler,
            ready = { newOut ->
                if (!a.isMvc3d) {
                    // Synchronously detach/attach ExoPlayer BEFORE Screen onDispose releases the old Surface,
                    // preventing MediaCodec.configure() from ever seeing a released Surface during HDR/effect swaps.
                    runCatching { a.exo?.setVideoSurface(newOut?.surface) }
                    a.activeRenderers?.updateScreenEntity(
                        if (a.p.spatial == 2) null else newOut?.entity
                    )
                } else {
                    // Hot-swap 3D MVC Surface on renderThread without tearing down MvcDiscEngine
                    a.mvc?.updateSurface(newOut?.surface)
                }
                a.output = newOut
            },
            failed = { a.error = "空间银幕初始化失败" },
        )
        // Top-right cinema activation toast (Dolby Vision / Atmos / HDR / 3D MVC) shown once for ~4s
        val activeHdrBadgeKind =
            if (!a.isMvc3d && a.t.activeVideoOption?.qn !in listOf(125, 126)) a.hdrColor.hdrBadgeKind
            else HdrBadgeKind.NONE
        val toastSpec =
            resolvePlaybackActivationToast(
                hdrKind = activeHdrBadgeKind,
                hasAtmos = a.hasActiveAtmos,
                isMvc3d = a.isMvc3d,
            )
        val toastReady by
            remember(a) {
                derivedStateOf { !a.loading && (a.started || a.w > 0 || a.time > 0L) }
            }
        var toastState by remember(a.t.key) { mutableStateOf(ActivationToastState()) }
        // Decoupled trigger effect: transient buffering (`toastReady` flicker) never cancels dismissal.
        LaunchedEffect(a.t.key, toastReady, toastSpec) {
            toastState = reduceActivationToastTrigger(toastState, toastReady, toastSpec)
        }
        // Independent auto-hide timer keyed strictly on visibility & sequence number.
        LaunchedEffect(a.t.key, toastState.visible, toastState.showSeq) {
            if (toastState.visible) {
                val seq = toastState.showSeq
                delay(ACTIVATION_TOAST_DURATION_MS)
                toastState = reduceActivationToastTimeout(toastState, seq)
            }
        }
        val showActivationToast = toastState.visible
        val activeToastSpec = toastState.activeSpec
        val toastAlpha by
            animateFloatAsState(
                targetValue = if (showActivationToast) 1f else 0f,
                animationSpec =
                    composeTween(
                        durationMillis = if (showActivationToast) 320 else 520,
                        easing = FastOutSlowInEasing,
                    ),
                label = "cinemaActivationToastAlpha",
            )

        // Intro / Recap / Credits skip micro-capsule:
        // Priority: Jellyfin MediaSegments > Emby/Bili MarkerType > valid MKV chapters > async Community DB (IntroDB > TheIntroDB v2)
        // (derivedStateOf isolates a.time & a.duration ticks so Cinema() only recomposes when visibleSkipSeg changes)
        val activeChapters = a.t.title?.chapters ?: a.t.item.chapters
        val activeMediaSegments = a.t.skipSegments
        val activeExternalIds = a.t.externalIds
        var communitySkipSegments by
            remember(a.t.key, a.t.session) { mutableStateOf<List<MediaSkipSegment>>(emptyList()) }
        LaunchedEffect(a.t.key, a.t.session, activeExternalIds, a.t.isLive) {
            communitySkipSegments = emptyList()
            if (!a.t.isLive && activeExternalIds != null) {
                val effectScope = this
                suspend fun runCommunityFetch(): CommunitySkipFetchResult {
                    var settled = false
                    var latestAppliedSeq = 0L
                    val progressSeq = java.util.concurrent.atomic.AtomicLong(0L)
                    val res =
                        fetchCommunitySkipSegmentsDetailed(
                            externalIds = activeExternalIds,
                            onProgress = { partial ->
                                val seq = progressSeq.incrementAndGet()
                                effectScope.launch(Dispatchers.Main) {
                                    if (!settled && seq > latestAppliedSeq) {
                                        latestAppliedSeq = seq
                                        communitySkipSegments = partial
                                    }
                                }
                            },
                        )
                    settled = true
                    communitySkipSegments = res.segments
                    return res
                }

                val first = runCommunityFetch()
                val missingIntroOrOutro =
                    first.segments.none { it.kind == SkipSegmentKind.INTRO } ||
                        first.segments.none { it.kind == SkipSegmentKind.OUTRO }
                if (!first.allSourcesCompleted && missingIntroOrOutro) {
                    delay(12_000L)
                    runCommunityFetch()
                }
            }
        }
        LaunchedEffect(a.t.key, a.t.session) {
            a.dismissedSkipIds = emptySet()
        }
        val visibleSkipSeg by
            remember(a, a.t.key, a.t.session, activeChapters, activeMediaSegments) {
                derivedStateOf {
                    if (
                        a.error.isEmpty() &&
                            !a.loading &&
                            !a.t.isLive &&
                            a.autoNextCountdownSec <= 0
                    ) {
                        detectActiveSkipSegment(
                            positionMs = a.time,
                            durationMs = a.duration,
                            chapters = activeChapters,
                            mediaSegments = activeMediaSegments,
                            communitySegments = communitySkipSegments,
                        )?.takeIf { it.id !in a.dismissedSkipIds }
                    } else null
                }
            }
        val nextEpisodeExternalIds =
            deriveNextEpisodeExternalIds(
                currentIds = activeExternalIds,
                currentEntry = a.t.item,
                nextEntry = a.autoNextCandidate?.entry,
            )
        val shouldPrefetchNextSkip by
            remember(a, a.t.key, a.t.session, activeChapters, activeMediaSegments, nextEpisodeExternalIds) {
                derivedStateOf {
                    !a.t.isLive &&
                        nextEpisodeExternalIds != null &&
                        (a.autoNextCountdownSec > 0 ||
                            visibleSkipSeg?.kind == SkipSegmentKind.OUTRO ||
                            (a.duration > 30_000L && a.time >= a.duration - 30_000L))
                }
            }
        LaunchedEffect(a.t.key, a.t.session, nextEpisodeExternalIds, shouldPrefetchNextSkip) {
            if (shouldPrefetchNextSkip && nextEpisodeExternalIds != null) {
                fetchCommunitySkipSegments(nextEpisodeExternalIds)
            }
        }

        // Movie & timeline dynamic scene director (`.pvdirector.json`):
        // Matches IMDb > TMDB > Title, preloads next `.glb` at T-15s, debounces scrubbing by 600ms,
        // honors user manual scene override, and degrades gracefully if a referenced scene is missing.
        LaunchedEffect(a.t.key, a.t.session, activeExternalIds, a.t.isLive, a.l.installedDirectors) {
            if (a.t.isLive) {
                a.activeDirectorMatch = null
                a.directorEngine = null
                a.directorOverrideSceneId = null
                a.directorOverrideSceneParams = emptyMap()
                a.directorLightingOverride = null
                return@LaunchedEffect
            }
            val matched = a.l.sceneDirectors.findBestMatch(activeExternalIds, a.t.item.name)
            a.activeDirectorMatch = matched
            a.directorUserOverrode = false
            a.directorEngine =
                matched?.let {
                    SceneDirectorEngine(
                        script = it.spec,
                        initialEnabled = a.p.sceneDirectorEnabled,
                    )
                }
            if (matched == null) {
                a.directorOverrideSceneId = null
                a.directorOverrideSceneParams = emptyMap()
                a.directorLightingOverride = null
            }
        }

        LaunchedEffect(
            a.t.key,
            a.t.session,
            a.activeDirectorMatch,
            a.p.sceneDirectorEnabled,
            a.directorUserOverrode,
            a.l.sceneRegistryRevision,
            a.p.native,
        ) {
            val engine = a.directorEngine ?: return@LaunchedEffect
            engine.setEnabled(a.p.sceneDirectorEnabled)
            if (!a.p.sceneDirectorEnabled || a.directorUserOverrode || a.t.isLive) return@LaunchedEffect
            while (true) {
                if (a.error.isEmpty() && !a.loading) {
                    val isScrubbing =
                        a.timeline.candidate != null ||
                            a.gesturePhase == SpatialGesturePhase.HORIZONTAL_SCRUB
                    val chapterTitle = resolveChapterTitleAt(activeChapters, a.time)
                    val installedSceneIds =
                        CinemaSceneRegistry.default
                            .listForSurface(a.p.native)
                            .map { it.id }
                            .toSet()
                    val eval =
                        engine.evaluate(
                            positionMs = a.time,
                            chapterTitle = chapterTitle,
                            nowMs = elapsedRealtime(),
                            isScrubbing = isScrubbing,
                            installedSceneIds = installedSceneIds,
                        )
                    eval.preloadSceneId?.let { nextId ->
                        val plugin = CinemaSceneRegistry.default.find(nextId) as? DeclarativeGlbScenePlugin
                        if (plugin != null) {
                            launch(Dispatchers.IO) {
                                SceneModelPreloadCache.preload(plugin.id, plugin.modelSource)
                            }
                        }
                    }
                    eval.missingSceneId?.let { missingId ->
                        a.flashShortcutHud("导演轨所需影厅 ($missingId) 未安装，已保持当前影厅")
                    }
                    eval.switchToCue?.let { cue ->
                        a.applyDirectorCue(cue)
                    }
                }
                delay(200L)
            }
        }

        val showAboveScreenDanmaku =
            a.supportsSpatialDanmaku &&
                a.p.dm &&
                DanmakuDisplayMode.fromPref(a.p.dmMode) != DanmakuDisplayMode.SIDEBAR &&
                DanmakuPosition.fromPref(a.p.dmPosition) == DanmakuPosition.ABOVE_SCREEN
        val showOnScreenDanmaku =
            a.supportsSpatialDanmaku &&
                a.p.dm &&
                DanmakuDisplayMode.fromPref(a.p.dmMode) != DanmakuDisplayMode.SIDEBAR &&
                DanmakuPosition.fromPref(a.p.dmPosition) == DanmakuPosition.ON_SCREEN
        val preferredGestureHudPos = GestureHudPosition.fromPref(a.p.gestureHudPosition)
        val onScreenDanmakuDimTarget =
            resolveOnScreenDanmakuAlphaMultiplier(
                preferredPosition = preferredGestureHudPos,
                activePhase = a.gesturePhase,
                onScreenDanmakuActive = showOnScreenDanmaku,
            )
        val onScreenDanmakuAlphaMult by
            animateFloatAsState(
                targetValue = onScreenDanmakuDimTarget,
                animationSpec =
                    composeTween(
                        durationMillis = 150,
                        easing = FastOutSlowInEasing,
                    ),
                label = "onScreenDanmakuGestureDim",
            )

        val liveHudLabel =
            formatBufferingHudLabel(
                kind = a.bufferingHudKind,
                bytesPerSec = a.speedBps,
                isLocalPlayback = a.isLocalPlayback,
                retryStatus = a.retryStatus,
            )
        var lastVisibleHudLabel by remember(a.t.key) { mutableStateOf("") }
        if (a.bufferingHudVisible && liveHudLabel.isNotBlank()) {
            lastVisibleHudLabel = liveHudLabel
        }
        val showBufferingHud = a.bufferingHudVisible && a.error.isEmpty() && a.skip == 0L
        val bufferingHudAlpha by
            animateFloatAsState(
                targetValue = if (showBufferingHud) 1f else 0f,
                animationSpec =
                    composeTween(
                        durationMillis = if (showBufferingHud) 200 else 160,
                        easing = FastOutSlowInEasing,
                    ),
                label = "bufferingHudAlpha",
            )
        val bottomBarVisuallyOpen =
            (a.visible && !a.barIdle) ||
                hasBlockingPlayerDrawer(a.panel, a.leftPanel, a.isPersistentDualWings) ||
                a.hasBottomPopoverOpen
        val hasBlockingGestureOverlay =
            hasBlockingPlayerDrawer(a.panel, a.leftPanel, a.isPersistentDualWings) ||
                a.hasBottomPopoverOpen ||
                a.activePopover != BottomPopover.NONE ||
                a.autoNextCountdownSec > 0 ||
                a.biliCoinPickerOpen ||
                a.biliFavSheetOpen
        val effectiveGestureHudState =
            resolveEffectiveGestureHudState(
                rawHudState = a.gestureHudState,
                persistentPauseHudEnabled = a.p.gesturePersistentPauseHud,
                isPlaying = a.playing,
                bottomBarVisuallyOpen = bottomBarVisuallyOpen,
                hasBlockingOverlay = hasBlockingGestureOverlay,
                hasError = a.error.isNotEmpty(),
                isBuffering = a.loading || a.bufferingHudVisible,
                isLocked = a.locked,
            )
        val suppressCenterShortcutHud =
            effectiveGestureHudState !is SpatialGestureHudState.Hidden &&
                preferredGestureHudPos == GestureHudPosition.CENTER_SCREEN
        val nextScreenOverlayHudState =
            ScreenOverlayHudState(
                toastSpec = activeToastSpec,
                toastAlpha = toastAlpha,
                skipSegment = visibleSkipSeg,
                bufferingAlpha = bufferingHudAlpha,
                bufferingLabel = liveHudLabel.ifBlank { lastVisibleHudLabel },
                skipDeltaMs = a.skip,
                shortcutHudText = a.shortcutHudText,
                suppressCenterShortcutHud = suppressCenterShortcutHud,
                autoNextCountdownSec = if (a.error.isEmpty()) a.autoNextCountdownSec else 0,
                autoNextCandidate = if (a.error.isEmpty()) a.autoNextCandidate else null,
                onScreenDanmakuAlphaMult = onScreenDanmakuAlphaMult,
            )
        SideEffect {
            if (a.screenOverlayHudState != nextScreenOverlayHudState) {
                a.screenOverlayHudState = nextScreenOverlayHudState
            }
        }

        Box(
            Modifier.align(Alignment.Center)
                .size(fittedRect.width.dp, fittedRect.height.dp)
                .clipToBounds()
        ) {
            if (CinemaSceneHost.useWindowCaptions(a)) {
                Captions(
                    a = a,
                    videoW = fittedRect.width.dp,
                    videoH = fittedRect.height.dp,
                    cropTopFrac = effectiveCropTop,
                    cropBottomFrac = effectiveCropBottom,
                    danmakuAlphaMultiplier = onScreenDanmakuAlphaMult,
                )
                ScreenInteriorHudOverlays(
                    a = a,
                    state = nextScreenOverlayHudState,
                    inStagePanel = false,
                )
            }
        }
        if (a.visible || hasBlockingPlayerDrawer(a.panel, a.leftPanel, a.isPersistentDualWings)) {
            Controls(a, windowW, augmentOffsets)
        }
        val aboveDanmakuStripH =
            if (showAboveScreenDanmaku) computeAboveScreenDanmakuHeightDp(fittedRect.height, a.p.area)
            else 0f
        val dmDepthDp = resolveDanmakuZOffsetDp(a.p.dmDepth)
        val dmTiltDeg = resolveDanmakuTiltDeg(a.p.dmTilt)
        val gestureHudPlacement =
            resolveGestureHudPlacement(
                preferredPosition = preferredGestureHudPos,
                augmentOffsets = augmentOffsets,
                bottomBarVisible = bottomBarVisuallyOpen,
                hasBottomPopoverOpen = a.hasBottomPopoverOpen,
                showAboveScreenDanmaku = showAboveScreenDanmaku,
                aboveDanmakuStripHeightDp = aboveDanmakuStripH,
                onScreenDanmakuActive = showOnScreenDanmaku,
                dmDepthDp = dmDepthDp,
                dmTiltDeg = dmTiltDeg,
            )
        val seekPreviewSession =
            remember(a.t.key, a.t.seekPreview) {
                a.t.seekPreview?.takeIf { !a.t.isLive }?.let { spec ->
                    SeekPreviewSession(
                        trackKey = a.t.key,
                        initialSpec = spec,
                        durationMsProvider = { a.duration },
                    )
                }
            }
        DisposableEffect(seekPreviewSession) {
            a.seekPreviewFrame = null
            seekPreviewSession?.startBackgroundPrepare()
            onDispose {
                seekPreviewSession?.close()
                a.seekPreviewFrame = null
            }
        }
        LaunchedEffect(seekPreviewSession) {
            if (seekPreviewSession == null) {
                a.seekPreviewFrame = null
            } else {
                launch {
                    snapshotFlow {
                        when {
                            a.t.isLive || a.duration <= 0L -> null
                            a.candidate != null -> a.candidate
                            a.timelineTapPreviewMs != null -> a.timelineTapPreviewMs
                            else -> (a.gestureHudState as? SpatialGestureHudState.HorizontalScrub)?.targetMs
                        }
                    }.collect { posMs ->
                        seekPreviewSession.requestPosition(posMs)
                    }
                }
                seekPreviewSession.currentFrame.collect { frame ->
                    a.seekPreviewFrame = frame
                }
            }
        }
        val aboveScreenDanmakuAlphaMult by
            animateFloatAsState(
                targetValue =
                    resolveAboveScreenDanmakuAlphaMultiplier(
                        preferredPosition = preferredGestureHudPos,
                        hudVisible = effectiveGestureHudState !is SpatialGestureHudState.Hidden,
                        aboveScreenDanmakuActive = showAboveScreenDanmaku,
                    ),
                animationSpec =
                    composeTween(
                        durationMillis = 150,
                        easing = FastOutSlowInEasing,
                    ),
                label = "aboveScreenDanmakuGestureDim",
            )
        SpatialGestureHudOverlay(
            hudState = effectiveGestureHudState,
            placement = gestureHudPlacement,
            bufferedMsProvider = { a.bufferedMs },
            previewFrameProvider = { a.seekPreviewFrame },
        )
        if (showAboveScreenDanmaku && CinemaSceneHost.useWindowDanmaku(a)) {
            val stripH = aboveDanmakuStripH
            Augment(
                anchor = NormalizedPoint3D(0.5f, 0f, 0f),
                alignment = AugmentContentAlignment.BottomCenter,
                offset = DpOffset3D(0.dp, augmentOffsets.topDanmakuOffsetY.dp, dmDepthDp.dp),
                rotation3D =
                    if (dmTiltDeg > 0.1f) {
                        // Negative X rotation around bottom edge brings the top edge forward (+Z),
                        // gently tilting the overhead danmaku strip downward toward the viewer's gaze.
                        Rotation3D(
                            degree = -dmTiltDeg,
                            axis = RotationAxis3D.X,
                            pivot = NormalizedPoint3D(0.5f, 1f, 0f),
                        )
                    } else null,
                cornerRadius = 0.dp,
                enableMaterialBackground = false,
            ) {
                MakeAugmentNonTouchable()
                Box(
                    Modifier.size(fittedRect.width.dp, stripH.dp)
                        .graphicsLayer { alpha = aboveScreenDanmakuAlphaMult }
                        .clipToBounds()
                ) {
                    AboveScreenDanmaku(a, fittedRect.height)
                }
            }
        }
        if (a.leftPanel.isNotEmpty() && a.t.source.kind == Kind.BILI) {
            BiliLeftWing(a, augmentOffsets)
        } else if (a.leftPanel.isNotEmpty() && a.t.source.kind == Kind.PLUGIN) {
            PluginLeftWing(a, augmentOffsets)
        } else if (
            a.leftPanel == "选集" &&
                (a.t.source.isMediaServer || a.t.source.kind == Kind.OFFLINE) &&
                (a.t.episodeQueue.size > 1 || a.t.seriesSeasons.size > 1)
        ) {
            SeriesEpisodeLeftWing(a, augmentOffsets)
        }
        if (a.panel != "") Adjust(a, augmentOffsets)
        if (a.biliCoinPickerOpen) {
            BiliCoinPickerDialog(
                alreadyCoins = a.biliInteraction.coins,
                onDismiss = { a.biliCoinPickerOpen = false },
                onConfirm = { mul, like -> a.performBiliCoin(mul, like) },
            )
        }
        if (a.biliFavSheetOpen) {
            BiliFavoriteFoldersSheet(
                loadFolders = { a.fetchBiliFavoriteFolders() },
                onDismiss = { a.biliFavSheetOpen = false },
                onConfirm = { addIds, delIds, nowFav -> a.performBiliFavoriteDeal(addIds, delIds, nowFav) },
            )
        }
        if (a.error != "") {
            ObsidianSheet(
                title = "播放异常",
                onDismissRequest = { a.error = "" },
                width = 456.dp,
            ) {
                PVText(
                    a.error,
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 14.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 4,
                )
                if (a.time > 0L) {
                    PVText(
                        "已保留断点 ${clock(a.time)}（已自动重试 3 次）",
                        style =
                            PicoTheme.typography.labelMedium.copy(
                                fontSize = 12.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Pill("刷新链接并重试", icons.Refresh, white = true, compact = true) {
                        a.manualRefreshAndRetry()
                    }
                    Pill("切换渲染输出", icons.Settings, compact = true) {
                        a.error = ""
                        a.retryController.resetForManualRetry(a.time)
                        a.stageOrigin = null
                        a.p = p.copy(native = !p.native, mode = "2D")
                        a.retry++
                    }
                }
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Pill("返回", icons.ArrowBack, compact = true) {
                        a.cancelRetry()
                        a.exitCinema()
                    }
                }
            }
        }
    }
}

@Composable
internal fun AboveScreenDanmaku(
    a: Session,
    videoHeightDp: Float,
    singleRowOnly: Boolean = false,
) {
    BiliDanmakuOverlay(
        a = a,
        areaRatioOverride = 1f,
        applyInternalZOffset = false,
        referenceVideoHeightDp = videoHeightDp,
        alignBottomUp = true,
        highContrastFloating = true,
        edgeFadeFraction = 0.09f,
        maxLanes = if (singleRowOnly) 1 else null,
        dmScaleCap =
            if (singleRowOnly) dev.njzy.purevideo.core.scene.STAGE_SINGLE_ROW_DANMAKU_MAX_DM_SCALE
            else null,
    )
}

@Composable
fun Captions(
    a: Session,
    videoW: Dp,
    videoH: Dp,
    cropTopFrac: Float = 0f,
    cropBottomFrac: Float = 0f,
    danmakuAlphaMultiplier: Float = 1f,
    inStagePanel: Boolean = false,
) {
    val p = a.p
    val subLayout =
        computeTextSubtitleLayout(
            videoW = videoW.value,
            videoH = videoH.value,
            userFontSp = p.size,
            userHeightFrac = p.height,
        )
    val isStereo3d = a.isMvc3d || p.mode != "2D"
    // In Stage AttachmentPanels, the panel itself is physically offset ahead of the screen by
    // computeStageCaptionZOffsetMeters(>= 2 cm & >= CAPTION_ANTI_Z_FIGHT_FLOOR_DP); keep a crisp
    // relative +0.5 dp lead over on-screen danmaku inside the panel without double-applying 3D depth.
    val captionZDp =
        if (inStagePanel) (CAPTION_ANTI_Z_FIGHT_FLOOR_DP - ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP).coerceAtLeast(0.5f)
        else resolveCaptionZOffsetDp(isStereo3d = isStereo3d, userDepthDp = p.depth)
    Box(
        Modifier.fillMaxSize()
            .clipToBounds()
            .let { m -> if (captionZDp > 0.01f) m.zOffset { captionZDp.dp.toPx() } else m }
    ) {
        a.cue.forEach { c ->
            val bmp = c.bitmap
            if (bmp != null) {
                Canvas(Modifier.fillMaxSize()) {
                    val rect =
                        computePgsCueRect(
                            videoW = size.width,
                            videoH = size.height,
                            bitmapW = bmp.width,
                            bitmapH = bmp.height,
                            cueSize = c.size,
                            cueBitmapHeight = c.bitmapHeight,
                            cuePosition = c.position,
                            cueLine = c.line,
                            userHeightFrac = p.height,
                            cropTopFrac = cropTopFrac,
                            cropBottomFrac = cropBottomFrac,
                        )
                    drawImage(
                        bmp.asImageBitmap(),
                        dstOffset = IntOffset(rect.x.roundToInt(), rect.y.roundToInt()),
                        dstSize =
                            IntSize(
                                rect.width.roundToInt().coerceAtLeast(1),
                                rect.height.roundToInt().coerceAtLeast(1),
                            ),
                        alpha = p.opacity,
                        colorFilter =
                            ColorFilter.tint(
                                Color(p.dim, p.dim, p.dim),
                                BlendMode.Modulate,
                            ),
                    )
                }
            }
        }
        val assBmp = if (a.assActive) a.assBitmap else null
        if (assBmp != null && !assBmp.isRecycled) {
            Image(
                bitmap = assBmp.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds,
                alpha = p.opacity,
                colorFilter =
                    ColorFilter.tint(
                        Color(p.dim, p.dim, p.dim),
                        BlendMode.Modulate,
                    ),
            )
        }
        val words = if (a.assActive) "" else a.cue.mapNotNull { it.text }.joinToString("\n")
        if (words.isNotBlank()) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .padding(
                        start = subLayout.horizontalPadding.dp,
                        end = subLayout.horizontalPadding.dp,
                        bottom = subLayout.bottomMargin.dp,
                    )
                    .widthIn(max = subLayout.maxWidth.dp)
                    .round(12)
                    .background(if (p.bg) Color.Black.copy(.68f) else Color.Transparent)
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            ) {
                val color = listOf(Color.White, Color(0xffffda77), Color(0xffabeaff))[p.color.coerceIn(0, 2)]
                val textColor = Color(color.red * p.dim, color.green * p.dim, color.blue * p.dim)
                val baseStyle =
                    TextStyle(
                        color = textColor,
                        fontSize = subLayout.fontSizeSp.sp,
                        lineHeight = (subLayout.fontSizeSp * 1.34f).sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.25.sp,
                        textAlign = TextAlign.Center,
                    )
                val opticalShadow =
                    Shadow(
                        color = Color.Black.copy(alpha = 0.88f),
                        offset = Offset(0f, 2.5f),
                        blurRadius = 9f,
                    )
                if (p.outline) {
                    val strokePx = (subLayout.fontSizeSp * 0.105f).coerceIn(2.0f, 3.6f)
                    BasicText(
                        words,
                        style =
                            baseStyle.copy(
                                color = Color.Black.copy(alpha = 0.74f),
                                drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round),
                                shadow = opticalShadow,
                            ),
                    )
                }
                BasicText(
                    words,
                    style = baseStyle.copy(shadow = if (p.outline) null else opticalShadow),
                )
            }
        }
    }
    if (DanmakuPosition.fromPref(p.dmPosition) == DanmakuPosition.ON_SCREEN) {
        BiliDanmakuOverlay(
            a = a,
            applyInternalZOffset = !inStagePanel,
            alphaMultiplier = danmakuAlphaMultiplier,
        )
    }
}

/**
 * Immutable snapshot of all screen-interior HUD overlays (activation badges, skip-intro/outro pill,
 * buffering capsule, seek/shortcut toast, auto-next countdown card) shared cleanly between
 * near-window `Box(fittedRect)` in Passthrough/Dimmed/Pure Black and the 1:1 Stage `AttachmentPanel`
 * in 3D Stage theaters so overlays stay locked to the actual movie screen across all 6 seats.
 */
internal data class ScreenOverlayHudState(
    val toastSpec: PlaybackActivationToast? = null,
    val toastAlpha: Float = 0f,
    val skipSegment: SkipSegment? = null,
    val bufferingAlpha: Float = 0f,
    val bufferingLabel: String = "",
    val skipDeltaMs: Long = 0L,
    val shortcutHudText: String = "",
    val suppressCenterShortcutHud: Boolean = false,
    val autoNextCountdownSec: Int = 0,
    val autoNextCandidate: AutoNextCandidate? = null,
    val onScreenDanmakuAlphaMult: Float = 1f,
) {
    val hasAnyVisibleOverlay: Boolean
        get() =
            (toastSpec != null && toastAlpha > 0.01f) ||
                skipSegment != null ||
                bufferingAlpha > 0.01f ||
                skipDeltaMs != 0L ||
                (shortcutHudText.isNotEmpty() && !suppressCenterShortcutHud) ||
                (autoNextCountdownSec > 0 && autoNextCandidate != null)
}

@Composable
internal fun ScreenInteriorHudOverlays(
    a: Session,
    state: ScreenOverlayHudState,
    inStagePanel: Boolean,
) {
    val toastZDp = if (inStagePanel) 1.5f else 14f
    val bufferingZDp = if (inStagePanel) 1.5f else 16f
    val skipCapsuleZDp = if (inStagePanel) 1.5f else 14f
    val skipPillZDp = if (inStagePanel) 1.5f else 16f
    val autoNextZDp = if (inStagePanel) 1.5f else 18f

    Box(Modifier.fillMaxSize()) {
        val renderToast = state.toastSpec
        if (renderToast != null && state.toastAlpha > 0.01f) {
            CinemaActivationToast(
                hdrKind = renderToast.hdrKind,
                hasAtmos = renderToast.hasAtmos,
                isMvc3d = renderToast.isMvc3d,
                modifier =
                    Modifier.align(Alignment.TopEnd)
                        .padding(top = 22.dp, end = 26.dp)
                        .zOffset { toastZDp.dp.toPx() }
                        .graphicsLayer { alpha = state.toastAlpha },
            )
        }
        val activeSkipSeg = state.skipSegment
        if (activeSkipSeg != null) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 16.dp)
                    .zOffset { skipPillZDp.dp.toPx() }
                    .padding(10.dp)
            ) {
                Pill(
                    name = activeSkipSeg.label,
                    icon = PVIcons.SkipNext,
                    compact = true,
                ) {
                    a.triggerSkipSegment(activeSkipSeg)
                }
            }
        }
        if (state.bufferingAlpha > 0.01f) {
            ObsidianBufferingCapsule(
                label = state.bufferingLabel,
                frosted = true,
                modifier =
                    Modifier.align(Alignment.Center)
                        .zOffset { bufferingZDp.dp.toPx() }
                        .graphicsLayer { alpha = state.bufferingAlpha },
            )
        }
        if (state.skipDeltaMs != 0L) {
            ObsidianSkipCapsule(
                text = (if (state.skipDeltaMs > 0) "+" else "") + "${state.skipDeltaMs / 1000}s",
                frosted = true,
                modifier = Modifier.align(Alignment.Center).zOffset { skipCapsuleZDp.dp.toPx() },
            )
        } else if (state.shortcutHudText.isNotEmpty() && !state.suppressCenterShortcutHud) {
            ObsidianSkipCapsule(
                text = state.shortcutHudText,
                frosted = true,
                modifier = Modifier.align(Alignment.Center).zOffset { skipCapsuleZDp.dp.toPx() },
            )
        }
        val autoNextCard = state.autoNextCandidate
        if (state.autoNextCountdownSec > 0 && autoNextCard != null) {
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(end = 28.dp, bottom = 28.dp)
                    .zOffset { autoNextZDp.dp.toPx() }
                    .frostedGlassIsland(RoundedCornerShape(20.dp), PVColors.navIslandGradient)
                    .padding(horizontal = 18.dp, vertical = 14.dp)
            ) {
                Column(
                    modifier = Modifier.widthIn(min = 240.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PVText(
                        "${autoNextCard.countdownTitlePrefix} · ${state.autoNextCountdownSec}s",
                        style = PicoTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                        color = PVColors.accent,
                    )
                    PVText(
                        listOf(autoNextCard.entry.subtitle, autoNextCard.entry.name)
                            .filter { it.isNotBlank() }
                            .joinToString(" · "),
                        style = PicoTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        color = Color.White,
                        maxLines = 1,
                        modifier = Modifier.widthIn(max = 360.dp),
                    )
                    Row(
                        modifier = Modifier.align(Alignment.End),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill("取消", compact = true) {
                            a.dismissAutoNext()
                        }
                        Pill("立即播放", icons.PlayArrow, white = true, compact = true) {
                            a.playAutoNext(autoNextCard)
                        }
                    }
                }
            }
        }
    }
}

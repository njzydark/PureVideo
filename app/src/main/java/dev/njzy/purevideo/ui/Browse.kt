package dev.njzy.purevideo.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.LocalWindowContainerParamsUpdater
import com.pico.spatial.ui.platform.containers.WindowContainerScope
import com.pico.spatial.ui.platform.resize.CaptionBarType
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import com.pico.spatial.ui.platform.resize.SpatialContainerUtils
import dev.njzy.purevideo.BuildConfig
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.offline.OfflineDownloadManager
import dev.njzy.purevideo.core.offline.OfflineStatus
import dev.njzy.purevideo.core.source.*
import dev.njzy.purevideo.core.source.bili.*
import dev.njzy.purevideo.core.update.AppUpdateState
import dev.njzy.purevideo.core.update.shouldPlayUpdateDiscoveryChime
import dev.njzy.purevideo.core.update.shouldScheduleSilentUpdateCheck
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

private val artMemCache =
    object : android.util.LruCache<String, ImageBitmap>(72 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) =
            (value.width * value.height / 256).coerceAtLeast(1)
    }

private val artScope =
    CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(12))

private val artInFlight = SharedArtLoads<ImageBitmap?>(artScope)

private val heroTintCache = ConcurrentHashMap<String, Color>()

private val heroBlurCache =
    object : android.util.LruCache<String, ImageBitmap>(12) {}

internal data class NavLibraryPartition(
    val visibleNodes: List<NavigationNode>,
    val overflowNodes: List<NavigationNode>,
    val activeOverflowNode: NavigationNode?,
) {
    val hasOverflow: Boolean
        get() = overflowNodes.isNotEmpty()
}

/**
 * Partitions TopNavBar media libraries:
 * - <= 5 libraries: all shown inline with zero visual change.
 * - > 5 libraries: first 4 shown inline, remaining placed into the trailing "更多 ⌄" smoked-glass popover.
 */
internal fun partitionNavLibraryNodes(
    nodes: List<NavigationNode>,
    activeNodeId: String,
    maxInlineWithoutOverflow: Int = 5,
): NavLibraryPartition {
    val safeMax = maxInlineWithoutOverflow.coerceAtLeast(2)
    if (nodes.size <= safeMax) {
        return NavLibraryPartition(
            visibleNodes = nodes,
            overflowNodes = emptyList(),
            activeOverflowNode = null,
        )
    }
    val visible = nodes.take(safeMax - 1)
    val overflow = nodes.drop(safeMax - 1)
    val activeOverflow = overflow.firstOrNull { it.id == activeNodeId }
    return NavLibraryPartition(
        visibleNodes = visible,
        overflowNodes = overflow,
        activeOverflowNode = activeOverflow,
    )
}

/**
 * Formats remaining playback duration for Continue Watching cards below cover art:
 * - `剩余 42 分钟`, `剩余 1 小时 15 分`, `剩余 2 小时`, `即将播完`
 * - Returns empty string when duration/progress is missing so subtitle omits cleanly.
 */
internal fun formatRemainingWatchTime(progressMs: Long, durationMs: Long): String {
    if (progressMs <= 0L || durationMs <= 0L) return ""
    val remainingMs = durationMs - progressMs
    if (remainingMs < 60_000L) return "即将播完"
    val totalMinutes = ((remainingMs + 30_000L) / 60_000L).coerceAtLeast(1L)
    val hours = totalMinutes / 60L
    val mins = totalMinutes % 60L
    return when {
        hours <= 0L -> "剩余 ${totalMinutes} 分钟"
        mins == 0L -> "剩余 ${hours} 小时"
        else -> "剩余 ${hours} 小时 ${mins} 分"
    }
}

/** Guards automatic Home Hero carousel rotation (pauses on hover, scroll away, detail/player, or open overlays). */
internal fun shouldAutoAdvanceHeroCarousel(
    heroCount: Int,
    isDetail: Boolean,
    isPlayerActive: Boolean,
    hasOverlay: Boolean,
    isHeroHovered: Boolean,
    scrollFrac: Float,
): Boolean =
    heroCount > 1 &&
        !isDetail &&
        !isPlayerActive &&
        !hasOverlay &&
        !isHeroHovered &&
        scrollFrac < 0.35f

internal fun stepHeroCarouselIndex(currentIndex: Int, delta: Int, count: Int): Int {
    if (count <= 0) return 0
    val m = (currentIndex + delta) % count
    return if (m < 0) m + count else m
}

/**
 * Builds a deterministic, ultra-soft blurred widescreen atmospheric bitmap off the main thread
 * for portrait-only Hero fallback cards (zero RenderEffect / DstIn compositing artifacts).
 */
private fun createBlurredHeroBackdrop(src: Bitmap): ImageBitmap {
    val w = 96
    val h = 54
    val scaled = Bitmap.createScaledBitmap(src, w, h, true)
    val argb = IntArray(w * h)
    scaled.getPixels(argb, 0, w, 0, 0, w, h)
    if (scaled !== src) scaled.recycle()

    val r = FloatArray(w * h)
    val g = FloatArray(w * h)
    val b = FloatArray(w * h)
    for (i in argb.indices) {
        val c = argb[i]
        r[i] = ((c ushr 16) and 0xFF).toFloat()
        g[i] = ((c ushr 8) and 0xFF).toFloat()
        b[i] = (c and 0xFF).toFloat()
    }
    val tr = FloatArray(w * h)
    val tg = FloatArray(w * h)
    val tb = FloatArray(w * h)
    val radX = 7
    val radY = 5

    repeat(3) {
        // Horizontal pass
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                var sr = 0f
                var sg = 0f
                var sb = 0f
                var cnt = 0
                val x0 = (x - radX).coerceAtLeast(0)
                val x1 = (x + radX).coerceAtMost(w - 1)
                for (kx in x0..x1) {
                    val idx = row + kx
                    sr += r[idx]
                    sg += g[idx]
                    sb += b[idx]
                    cnt++
                }
                val inv = 1f / cnt
                tr[row + x] = sr * inv
                tg[row + x] = sg * inv
                tb[row + x] = sb * inv
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            for (y in 0 until h) {
                var sr = 0f
                var sg = 0f
                var sb = 0f
                var cnt = 0
                val y0 = (y - radY).coerceAtLeast(0)
                val y1 = (y + radY).coerceAtMost(h - 1)
                for (ky in y0..y1) {
                    val idx = ky * w + x
                    sr += tr[idx]
                    sg += tg[idx]
                    sb += tb[idx]
                    cnt++
                }
                val inv = 1f / cnt
                val outIdx = y * w + x
                r[outIdx] = sr * inv
                g[outIdx] = sg * inv
                b[outIdx] = sb * inv
            }
        }
    }

    for (i in argb.indices) {
        val ri = r[i].roundToInt().coerceIn(0, 255)
        val gi = g[i].roundToInt().coerceIn(0, 255)
        val bi = b[i].roundToInt().coerceIn(0, 255)
        argb[i] = (0xFF shl 24) or (ri shl 16) or (gi shl 8) or bi
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(argb, 0, w, 0, 0, w, h)
    return out.asImageBitmap()
}

@Composable
internal fun BlurredHeroArt(
    s: SourceInstance,
    url: String,
    m: Modifier,
) {
    val ctx = LocalContext.current
    val key = remember(s.id, url) { historyKey(s.id, url) }
    val blurred by
        produceState<ImageBitmap?>(if (url.isNotBlank()) heroBlurCache.get(key) else null, key, url) {
            if (url.isBlank()) {
                value = null
                return@produceState
            }
            val cached = heroBlurCache.get(key)
            value = cached
            if (cached == null) {
                val bmp = loadArtBitmap(ctx, s, url, key)
                if (bmp != null) {
                    val processed =
                        withContext(Dispatchers.Default) {
                            runCatching { createBlurredHeroBackdrop(bmp.asAndroidBitmap()) }.getOrNull()
                        }
                    if (processed != null) {
                        heroBlurCache.put(key, processed)
                        value = processed
                    }
                }
            }
        }
    Box(m.background(PVColors.artPlaceholder)) {
        val bmp = blurred
        if (bmp != null) {
            Image(
                bmp,
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        }
    }
}

@Composable
internal fun rememberHeroAtmosphereColor(s: SourceInstance, url: String): Color {
    val ctx = LocalContext.current
    val key = remember(s.id, url) { historyKey(s.id, url) }
    val target by
        produceState(
            initialValue = if (url.isBlank()) Color.Transparent else (heroTintCache[key] ?: Color.Transparent),
            key,
            url,
        ) {
            if (url.isBlank()) {
                value = Color.Transparent
                return@produceState
            }
            val cached = heroTintCache[key]
            if (cached != null) {
                value = cached
                return@produceState
            }
            value = Color.Transparent
            val bmp = loadArtBitmap(ctx, s, url, key)
            if (bmp != null) {
                val extracted =
                    withContext(Dispatchers.Default) {
                        runCatching { extractHeroAtmosphereRgb(bmp.asAndroidBitmap()) }
                            .getOrNull()
                            ?.let { Color(it.r, it.g, it.b, 1f) } ?: Color.Transparent
                    }
                heroTintCache[key] = extracted
                value = extracted
            }
        }
    return animateColorAsState(
            targetValue = target,
            animationSpec = composeTween(durationMillis = 520, easing = FastOutSlowInEasing),
            label = "heroAtmosphereTint",
        )
        .value
}

private fun decodeArtBitmapWithFallback(
    source: ImageDecoder.Source,
    maxDim: Int,
    bitmapFactoryFallback: (BitmapFactory.Options) -> Bitmap?,
): Bitmap? {
    val decoded =
        runCatching {
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val sw = info.size.width
                val sh = info.size.height
                if (sw > maxDim || sh > maxDim) {
                    val scale = maxDim.toFloat() / maxOf(sw, sh).toFloat()
                    decoder.setTargetSize(
                        (sw * scale).roundToInt().coerceAtLeast(1),
                        (sh * scale).roundToInt().coerceAtLeast(1),
                    )
                }
            }
        }.getOrNull()
    return decoded ?: runCatching {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        bitmapFactoryFallback(options)
        options.inJustDecodeBounds = false
        var sample = 1
        while (options.outWidth / sample > maxDim || options.outHeight / sample > maxDim) {
            sample *= 2
        }
        options.inSampleSize = sample
        bitmapFactoryFallback(options)
    }.getOrNull()
}

private suspend fun loadArtBitmap(
    ctx: Context,
    s: SourceInstance,
    url: String,
    key: String,
): ImageBitmap? {
    artMemCache.get(key)?.let { return it }
    if (url.isBlank()) return null
    return try {
        artInFlight.await(key) {
            artMemCache.get(key)
                ?: decodeArt(ctx, s, url)?.let { bitmap ->
                    bitmap.prepareToDraw()
                    bitmap.asImageBitmap().also { artMemCache.put(key, it) }
                }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

internal fun resolveArtDecodeMaxDim(url: String): Int =
    when {
        "1600" in url || "/Backdrop/" in url -> 2048
        "/maxresdefault" in url ||
            "/hq720" in url ||
            "/sddefault" in url ||
            "i.ytimg.com/vi" in url -> 1280
        else -> 960
    }

internal fun resolveArtCandidateUrls(url: String, fallbackUrl: String = ""): Pair<String, String> {
    val primary = url.ifBlank { fallbackUrl }
    val secondary = fallbackUrl.takeIf { it.isNotBlank() && it != primary }.orEmpty()
    return primary to secondary
}

private suspend fun decodeArt(ctx: Context, s: SourceInstance, url: String): Bitmap? {
    if (url.startsWith("file:", ignoreCase = true) || url.startsWith("/")) {
        val localPath =
            if (url.startsWith("/")) url else Uri.parse(url).path.orEmpty()
        val localFile = File(localPath)
        if (!localFile.isFile || localFile.length() <= 0L) return null
        return decodeArtBitmapWithFallback(ImageDecoder.createSource(localFile), 960) { options ->
            BitmapFactory.decodeFile(localFile.absolutePath, options)
        }
    }
    val u = safe(url)
    val headers = if (s.isMediaServer) s.headersForUrl(u) else browser
    val http = artClient(ctx)
    val maxDim = resolveArtDecodeMaxDim(url)
    val req =
        Request.Builder()
            .url(u)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
    for (attempt in 1..3) {
        try {
            val bytes = http.newCall(req).readArtwork() ?: return null
            if (bytes.isNotEmpty()) {
                decodeArtBitmapWithFallback(
                    source = ImageDecoder.createSource(ByteBuffer.wrap(bytes)),
                    maxDim = maxDim,
                ) { options ->
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                }?.let { return it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Retry transient network or decode failures
        }
        if (attempt < 3) delay(attempt * 260L)
    }
    return null
}

/** Keeps synchronous OkHttp reads on the bounded artwork dispatcher while cancelling abandoned calls. */
private suspend fun okhttp3.Call.readArtwork(): ByteArray? =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        continuation.resumeWith(
            runCatching {
                execute().use { r ->
                    when (r.code) {
                        401, 403, 404 -> null
                        in 200..299 -> r.body?.bytes() ?: byteArrayOf()
                        else -> throw java.io.IOException("HTTP ${r.code}")
                    }
                }
            }
        )
    }

@Composable
internal fun rememberArt(s: SourceInstance, url: String, fallbackUrl: String = ""): ImageBitmap? {
    val (primary, secondary) = resolveArtCandidateUrls(url, fallbackUrl)
    if (primary.isBlank()) return null
    val ctx = LocalContext.current
    val primaryKey = remember(s.id, primary) { historyKey(s.id, primary) }
    val secondaryKey = remember(s.id, secondary) { if (secondary.isNotBlank()) historyKey(s.id, secondary) else "" }
    var image by remember(primaryKey, secondaryKey) {
        mutableStateOf(
            artMemCache.get(primaryKey)
                ?: secondaryKey.takeIf { it.isNotBlank() }?.let { artMemCache.get(it) }
        )
    }
    if (image == null) {
        LaunchedEffect(primaryKey, secondaryKey) {
            image =
                loadArtBitmap(ctx, s, primary, primaryKey)
                    ?: secondary.takeIf { it.isNotBlank() }?.let { fb ->
                        loadArtBitmap(ctx, s, fb, secondaryKey)
                    }
        }
    }
    return image
}

@Composable
fun Art(
    s: SourceInstance,
    url: String,
    m: Modifier,
    alignment: Alignment = Alignment.Center,
    wideCard: Boolean = false,
    fallbackUrl: String = "",
) {
    val image = rememberArt(s, url, fallbackUrl = fallbackUrl)
    Box(m.background(PVColors.artPlaceholder), contentAlignment = Alignment.Center) {
        val bmp = image
        if (bmp != null) {
            // Prevent vertical portrait fallbacks from chopping off heads inside 16:9 wide cards
            val effectiveAlignment =
                if (wideCard && bmp.height > bmp.width) BiasAlignment(0f, -0.65f)
                else alignment
            Image(
                bmp,
                null,
                Modifier.fillMaxSize(),
                alignment = effectiveAlignment,
                contentScale = ContentScale.Crop,
            )
        } else if (url.isBlank() && fallbackUrl.isBlank()) {
            Glyph(icons.Movie, color = Color.White.copy(alpha = 0.16f), size = 28.dp)
        }
    }
}

/**
 * Clean source title shown inside the top-left frosted-glass switcher capsule.
 * Keeps Bilibili consistent with Emby/Jellyfin (`B 站`) without leaking account nicknames in the top bar;
 * multi-account differentiation stays inside the "切换来源" sheet subtitle.
 */
fun sourcePillTitle(source: SourceInstance): String =
    if (source.kind == Kind.BILI) "B 站" else source.name

private fun sourceIcon(kind: Kind, pluginIcon: String = ""): ImageVector =
    when (kind) {
        Kind.BILI -> PVIcons.BrandBilibili
        Kind.OFFLINE -> PVIcons.BrandOffline
        Kind.EMBY -> PVIcons.BrandEmby
        Kind.JELLYFIN -> PVIcons.BrandJellyfin
        Kind.DAV -> PVIcons.BrandWebDav
        Kind.SMB -> PVIcons.SmbServer
        Kind.LOCAL -> icons.Folder
        Kind.PLUGIN -> PVIcons.resolvePluginIcon(pluginIcon)
        Kind.LINK -> icons.Link
    }

/**
 * Symmetric three-island true frosted-glass spatial navigation ornament:
 * - Outer Augment keeps `enableMaterialBackground = false` so 12.dp air gaps remain 100% clear.
 * - Each floating island (Left Source pill, Center Pure Tabs pill, Right 48.dp circular orbs)
 *   independently enables hardware `Modifier.backgroundMaterial(Material.Regular)` + light
 *   neutral smoked tint + 0.75.dp top-lit optical specular rim.
 * - Strictly equal 48.dp height across all three segments, zero capsule-in-capsule nesting.
 */
@Composable
fun TopNavBar(
    l: Library,
    local: () -> Unit,
    revealProgress: Float = 1f,
) {
    val s = l.s
    val activeId = l.frame.node.id
    val libraryPartition =
        remember(l.shelf.nodes, activeId) {
            partitionNavLibraryNodes(l.shelf.nodes, activeId, maxInlineWithoutOverflow = 5)
        }
    val pluginIconKey =
        if (s.kind == Kind.PLUGIN) l.plugins.getInstalled(s.pluginId.orEmpty())?.manifest?.icon.orEmpty()
        else ""
    val navTabs =
        remember(s.id, s.kind, s.secret, libraryPartition.visibleNodes) {
            buildList {
                if (s.kind == Kind.PLUGIN) {
                    if (libraryPartition.visibleNodes.isNotEmpty()) {
                        libraryPartition.visibleNodes.forEach { add(it) }
                    } else {
                        add(NavigationNode("home", "推荐"))
                    }
                    return@buildList
                }
                add(
                    NavigationNode(
                        "home",
                        when {
                            s.kind == Kind.OFFLINE -> "离线缓存"
                            s.kind == Kind.BILI -> "推荐"
                            s.caps.files -> "根目录"
                            else -> "首页"
                        },
                    )
                )
                if (s.kind == Kind.BILI) {
                    add(NavigationNode("discover", "发现"))
                    add(NavigationNode("live", "直播"))
                    add(NavigationNode("hot", "热门"))
                    add(NavigationNode("dynamic", "动态"))
                    add(NavigationNode("me", "我的"))
                }
                libraryPartition.visibleNodes.forEach { add(it) }
                if (s.isMediaServer) {
                    add(NavigationNode("fav", "收藏"))
                }
            }
        }

    val showUpdateOrb: Boolean
    val updateState: AppUpdateState
    val debugForceHover: Boolean
    if (BuildConfig.IN_APP_UPDATE_ENABLED) {
        val st by l.updateManager.state.collectAsState()
        val eligible by l.updateManager.eligible.collectAsState()
        val skipped by l.updateManager.skippedVersion.collectAsState()
        val forceHover by l.updateManager.debugForceHover.collectAsState()
        updateState = st
        debugForceHover = forceHover
        showUpdateOrb =
            isUpdateStateOrbVisible(
                state = st,
                isEligible = eligible,
                isPlayer = false,
                skippedVersion = skipped,
            )
    } else {
        updateState = AppUpdateState.Hidden
        debugForceHover = false
        showUpdateOrb = false
    }
    val updateHoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    var updateOrbPointerHovered by remember { mutableStateOf(false) }
    val updateTooltipText = if (BuildConfig.IN_APP_UPDATE_ENABLED) resolveUpdateOrbTooltipText(updateState) else ""

    Augment(
        anchor = NormalizedPoint3D(0.5f, 0f, 0f),
        alignment = AugmentContentAlignment.BottomCenter,
        offset = DpOffset3D(if (BuildConfig.IN_APP_UPDATE_ENABLED) resolveTopNavOffsetX(showUpdateOrb) else 0.dp, (-12).dp, 18.dp),
        cornerRadius = 0.dp,
        enableMaterialBackground = false,
    ) {
        AttachKeyboardShortcutWindowBridge()
        Column(
            Modifier.padding(start = 8.dp, end = 8.dp, bottom = 6.dp)
                .graphicsLayer {
                    val p = revealProgress.coerceIn(0f, 1f)
                    alpha = p
                    translationY = (1f - p) * (-12.dp.toPx())
                },
            horizontalAlignment = Alignment.End,
        ) {
            if (BuildConfig.IN_APP_UPDATE_ENABLED && showUpdateOrb && updateTooltipText.isNotBlank()) {
                Box(
                    Modifier.width(UPDATE_TOOLTIP_SLOT_WIDTH_DP.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    UpdateTopBarTooltip(
                        text = updateTooltipText,
                        hoverGroup = updateHoverGroup,
                        forceVisible = updateOrbPointerHovered || debugForceHover,
                    )
                }
                Spacer(Modifier.height(8.dp))
            }
            Row(
                Modifier.padding(
                    end =
                        if (BuildConfig.IN_APP_UPDATE_ENABLED && showUpdateOrb) {
                            UPDATE_TOOLTIP_RIGHT_OVERHANG_DP.dp
                        } else {
                            0.dp
                        }
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
            // 1. Left Island: Independent 48.dp Circular Frosted Glass Source Switcher Orb
            // NOTE: frostedGlassIsland MUST be on the container wrapping content (not a sibling Box)
            // so PICO OS 6 hardware backgroundMaterial renders behind its child icon.
            val switcherGroup = remember { SpatialHoverEffectGroup.obtain() }
            Box(
                Modifier.size(48.dp)
                    .spatialHoverEffectGroup(switcherGroup)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            scale(if (it.isActive) 1.045f else 1f)
                        }
                    }
                    .frostedGlassIsland(CircleShape, PVColors.obsidianOrbGradient)
                    .silentClick("切换来源 · ${sourcePillTitle(s)}") { l.modal("切换来源") },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.12f))
                )
                Glyph(
                    sourceIcon(s.kind, pluginIconKey),
                    label = "切换来源 · ${sourcePillTitle(s)}",
                    color = Color.White.copy(alpha = 0.94f),
                    size = 20.dp,
                )
            }

            // 2. Center Island: Pure Category Tabs Pill (48.dp) with true frosted glass
            Row(
                Modifier.height(48.dp)
                    .widthIn(max = 760.dp)
                    .frostedGlassIsland(CircleShape, PVColors.navIslandGradient)
                    .padding(horizontal = 5.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (s.kind == Kind.BILI) 2.dp else 3.dp),
                ) {
                    navTabs.forEach { tab ->
                        val selected = activeId == tab.id && l.frame.detail == null
                        ObsidianNavTab(
                            label = tab.name,
                            selected = selected,
                            fontSizeSp = 14f,
                            horizontalPad = if (s.kind == Kind.BILI) 14.dp else 17.dp,
                            height = 38.dp,
                        ) {
                            l.navOverflowOpen = false
                            l.visit(tab, root = true)
                        }
                    }
                    if (libraryPartition.hasOverflow) {
                        val activeOverflow =
                            if (l.frame.detail == null) libraryPartition.activeOverflowNode else null
                        val overflowSelected = activeOverflow != null || l.navOverflowOpen
                        val overflowLabel = activeOverflow?.name ?: "更多"
                        val overflowGroup = remember { SpatialHoverEffectGroup.obtain() }
                        Box(
                            Modifier.height(38.dp)
                                .spatialHoverEffectGroup(overflowGroup)
                                .silentClick(
                                    if (activeOverflow != null) "${activeOverflow.name} · 更多媒体库"
                                    else "更多"
                                ) {
                                    l.navOverflowOpen = !l.navOverflowOpen
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(CircleShape)
                                    .let {
                                        if (overflowSelected)
                                            it.background(PVColors.navTabActiveBg)
                                                .border(
                                                    BorderStroke(0.75.dp, PVColors.navTabActiveRim),
                                                    CircleShape,
                                                )
                                        else it.background(Color.Transparent)
                                    }
                            )
                            if (!overflowSelected) {
                                Box(
                                    Modifier.matchParentSize()
                                        .spatialHoverEffect {
                                            animation(
                                                tween(durationMillis = 140, easing = FastOutSlowInEasing)
                                            ) {
                                                alpha(if (it.isActive) 1f else 0f)
                                            }
                                        }
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.11f))
                                )
                            }
                            Row(
                                Modifier.padding(start = 15.dp, end = 11.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                PVText(
                                    overflowLabel,
                                    modifier =
                                        Modifier.widthIn(max = 104.dp)
                                            .spatialHoverEffect {
                                                animation(
                                                    tween(
                                                        durationMillis = 140,
                                                        easing = FastOutSlowInEasing,
                                                    )
                                                ) {
                                                    alpha(if (overflowSelected || it.isActive) 0.98f else 0.74f)
                                                }
                                            },
                                    style =
                                        PicoTheme.typography.titleSmall.copy(
                                            fontSize = 14.sp,
                                            fontWeight =
                                                if (overflowSelected) FontWeight.SemiBold
                                                else FontWeight.Medium,
                                        ),
                                    color = Color.White,
                                )
                                Glyph(
                                    if (l.navOverflowOpen) PVIcons.ChevronUp else PVIcons.ChevronDown,
                                    color = Color.White.copy(alpha = if (overflowSelected) 0.90f else 0.68f),
                                    size = 15.dp,
                                )
                            }
                        }
                    }
                }
            }

            // 3. Right Island: Independent 48.dp Circular Frosted Glass Function Orbs
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (s.caps.search) {
                    val searchGroup = remember { SpatialHoverEffectGroup.obtain() }
                    Box(
                        Modifier.size(48.dp)
                            .spatialHoverEffectGroup(searchGroup)
                            .silentClick("搜索") { l.modal("搜索") }
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                    scale(if (it.isActive) 1.045f else 1f)
                                }
                            }
                            .frostedGlassIsland(CircleShape, PVColors.obsidianOrbGradient),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                        alpha(if (it.isActive) 1f else 0f)
                                    }
                                }
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.12f))
                        )
                        Glyph(icons.Search, label = "搜索", color = Color.White.copy(alpha = 0.94f), size = 19.dp)
                    }
                }
                val toolsGroup = remember { SpatialHoverEffectGroup.obtain() }
                Box(
                    Modifier.size(48.dp)
                        .spatialHoverEffectGroup(toolsGroup)
                        .silentClick("设置与工具") {
                            l.settingsTab = 0
                            l.modal("设置")
                        }
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                scale(if (it.isActive) 1.045f else 1f)
                            }
                        }
                        .frostedGlassIsland(CircleShape, PVColors.obsidianOrbGradient),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    alpha(if (it.isActive) 1f else 0f)
                                }
                            }
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                    )
                    Glyph(
                        PVIcons.MoreHoriz,
                        label = "设置与工具",
                        color = Color.White.copy(alpha = 0.94f),
                        size = 20.dp,
                    )
                }
                if (BuildConfig.IN_APP_UPDATE_ENABLED && showUpdateOrb) {
                    UpdateTopBarOrb(
                        state = updateState,
                        hoverGroup = updateHoverGroup,
                        onPointerHoverChanged = { hovered -> updateOrbPointerHovered = hovered },
                    ) {
                        l.navOverflowOpen = false
                        l.updateManager.clearNotice()
                        l.updateManager.syncInstallPermissionState(isPlayer = isPureVideoPlaybackActive(l))
                        l.modal("检查更新")
                    }
                }
            }
        }
        }
    }

    // Dedicated neutral smoked-glass popover for >5 overflow media libraries (zero TopNavBar shift)
    if (l.navOverflowOpen && libraryPartition.hasOverflow) {
        Augment(
            anchor = NormalizedPoint3D(0.5f, 0f, 0f),
            alignment = AugmentContentAlignment.TopCenter,
            offset = DpOffset3D(0.dp, (-8).dp, 28.dp),
            cornerRadius = 20.dp,
            enableMaterialBackground = false,
        ) {
            AttachKeyboardShortcutWindowBridge()
            Column(
                Modifier.widthIn(min = 228.dp, max = 304.dp)
                    .heightIn(max = 336.dp)
                    .frostedGlassIsland(RoundedCornerShape(20.dp), PVColors.obsidianSheetGradient)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ObsidianSectionHeader("更多媒体库")
                    PVText(
                        "${libraryPartition.overflowNodes.size} 个",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textMuted,
                    )
                }
                HairlineHorizontalDivider(Modifier.padding(vertical = 2.dp))
                libraryPartition.overflowNodes.forEachIndexed { idx, node ->
                    if (idx > 0) {
                        HairlineHorizontalDivider(Modifier.padding(horizontal = 8.dp))
                    }
                    ObsidianOptionRow(
                        title = node.name,
                        selected = activeId == node.id && l.frame.detail == null,
                    ) {
                        l.navOverflowOpen = false
                        l.visit(node, root = true)
                    }
                }
            }
        }

    }
}

@Composable
private fun ExtendedHomeHeroBackdrop(
    l: Library,
    e: Entry,
    tintColor: Color,
    height: Dp,
    scrollOffsetPx: State<Float>,
    scrollFrac: State<Float>,
) {
    val lowerTone =
        if (tintColor.alpha > 0.01f) lerp(Color(0xFF08090B), tintColor, 0.54f)
        else Color(0xFF08090B)
    Box(
        Modifier.fillMaxWidth()
            .height(height)
            .graphicsLayer {
                translationY = -scrollOffsetPx.value * 0.36f
                alpha = (1f - scrollFrac.value * 0.96f).coerceIn(0f, 1f)
                compositingStrategy = CompositingStrategy.Offscreen
            }
            .drawWithContent {
                drawContent()
                drawRect(
                    Brush.verticalGradient(
                        0.00f to Color.Black,
                        0.42f to Color.Black,
                        0.58f to Color.Black.copy(alpha = 0.74f),
                        0.74f to Color.Black.copy(alpha = 0.34f),
                        0.88f to Color.Black.copy(alpha = 0.09f),
                        1.00f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            }
    ) {
        Crossfade(
            targetState = e,
            animationSpec = composeTween(durationMillis = 680, easing = FastOutSlowInEasing),
            label = "homeHeroBackdropCrossfade",
        ) { cur ->
            val bannerUrl = cur.banner.ifBlank { cur.art }
            val loadedBmp = rememberArt(l.s, bannerUrl)
            val portraitFallback =
                shouldUsePortraitHeroLayout(
                    entry = cur,
                    bannerWidth = loadedBmp?.width ?: 0,
                    bannerHeight = loadedBmp?.height ?: 0,
                )
            Box(Modifier.fillMaxSize()) {
                if (portraitFallback) {
                    BlurredHeroArt(
                        s = l.s,
                        url = cur.art.ifBlank { cur.banner },
                        m = Modifier.fillMaxSize(),
                    )
                    // Deepened smoked atmospheric veil so the crisp right-hand portrait poster stands out
                    Box(Modifier.fillMaxSize().background(Color(0x8A07080B)))
                } else {
                    Art(
                        l.s,
                        cur.banner,
                        Modifier.fillMaxSize(),
                        alignment = Alignment.TopCenter,
                    )
                }

                // Left editorial gradient scrim for sharp typography contrast
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color(0xD608090B),
                                0.35f to Color(0x9408090B),
                                0.66f to Color(0x2208090B),
                                1f to Color.Transparent,
                            )
                        )
                )
            }
        }

        // Top subtle vignette + lower cinema color-harmonized scrim so Continue Watching floats cleanly
        Box(
            Modifier.fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.00f to Color(0x3C08090B),
                        0.22f to Color.Transparent,
                        0.42f to Color.Transparent,
                        0.64f to lowerTone.copy(alpha = 0.62f),
                        0.84f to lowerTone.copy(alpha = 0.84f),
                        1.00f to lowerTone.copy(alpha = 0.94f),
                    )
                )
        )
    }
}

@Composable
private fun HeroArtTitle(
    s: SourceInstance,
    title: String,
    logoUrl: String,
    detail: Boolean,
    modifier: Modifier = Modifier,
) {
    val bmp = rememberArt(s, logoUrl)
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = title,
            modifier =
                modifier
                    .heightIn(min = 48.dp, max = if (detail) 96.dp else 78.dp)
                    .widthIn(max = if (detail) 420.dp else 360.dp),
            alignment = Alignment.BottomStart,
            contentScale = ContentScale.Fit,
        )
    } else {
        HeroTitleText(title, modifier = modifier, maxLines = 2)
    }
}

/**
 * Plays optional Emby / Jellyfin Detail Theme Music softly in the background with smooth fade-in
 * and immediate resource release when leaving Detail, muting, or entering Cinema playback.
 *
 * Uses `OkHttpDataSource` with cross-host auth header stripping so 302 reverse proxies (such as
 * `emby-mediarelay` -> 115/Aliyun CDN) stream cleanly without leaking `X-Emby-Token` to CDNs.
 */
@Composable
private fun DetailThemeAudioPlayer(
    source: SourceInstance,
    themeAudioUrl: String,
    muted: Boolean,
) {
    val ctx = LocalContext.current
    val active = themeAudioUrl.isNotBlank() && !muted
    var playerRef by remember { mutableStateOf<ExoPlayer?>(null) }

    DisposableEffect(source.id, themeAudioUrl, active) {
        if (!active) {
            playerRef = null
            return@DisposableEffect onDispose {}
        }
        val player =
            runCatching {
                val attrs =
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                        .build()
                val sanitizedTheme = runCatching { sanitizeMediaUrl(themeAudioUrl) }.getOrNull()
                val originUrl = sanitizedTheme?.url
                val playThemeUrl = sanitizedTheme?.url?.toString() ?: themeAudioUrl
                val baseReqHeaders =
                    if (source.isMediaServer || source.kind == Kind.DAV) {
                        source.headersForUrl(originUrl)
                    } else {
                        emptyMap()
                    }
                val reqHeaders =
                    if (sanitizedTheme?.basicAuthHeader != null) {
                        baseReqHeaders + ("Authorization" to sanitizedTheme.basicAuthHeader)
                    } else {
                        baseReqHeaders
                    }
                val scopedClient =
                    buildScopedSourceHttpClient(
                        base = client,
                        source = source,
                        allowedOriginUrls = listOfNotNull(originUrl),
                        hasInitialAuthHeaders = reqHeaders.isNotEmpty(),
                    )
                val httpFactory =
                    OkHttpDataSource.Factory(scopedClient)
                        .setDefaultRequestProperties(reqHeaders)
                val mediaSource =
                    ProgressiveMediaSource.Factory(httpFactory, DefaultExtractorsFactory())
                        .createMediaSource(MediaItem.fromUri(playThemeUrl))
                val renderers =
                    DefaultRenderersFactory(ctx)
                        .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
                ExoPlayer.Builder(ctx, renderers)
                    .setAudioAttributes(attrs, false)
                    .build()
                    .apply {
                        addListener(
                            object : Player.Listener {
                                override fun onPlaybackStateChanged(playbackState: Int) {
                                    if (playbackState == Player.STATE_READY) {
                                        Log.i("PureVideoTheme", "Theme audio ready")
                                    }
                                }

                                override fun onPlayerError(error: PlaybackException) {
                                    Log.w(
                                        "PureVideoTheme",
                                        "Theme audio failed code=${error.errorCodeName} cause=${error.cause?.javaClass?.simpleName}",
                                    )
                                }
                            }
                        )
                        repeatMode = Player.REPEAT_MODE_ONE
                        volume = 0f
                        setMediaSource(mediaSource)
                        playWhenReady = true
                        prepare()
                    }
            }.onFailure { err ->
                Log.w("PureVideoTheme", "Theme audio init failed: ${err.javaClass.simpleName}")
            }.getOrNull()
        playerRef = player
        onDispose {
            playerRef = null
            runCatching { player?.release() }
        }
    }

    LaunchedEffect(playerRef) {
        val p = playerRef ?: return@LaunchedEffect
        val targetVol = 0.42f
        val steps = 14
        for (i in 1..steps) {
            delay(65L)
            if (playerRef !== p) return@LaunchedEffect
            runCatching { p.volume = targetVol * (i.toFloat() / steps) }
        }
    }
}

@Composable
private fun HeroCarouselControls(
    count: Int,
    activeIndex: Int,
    onStep: (Int) -> Unit,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (count <= 1) return
    Row(
        modifier
            .clip(CircleShape)
            .background(Color(0x8808090C))
            .border(0.65.dp, Color.White.copy(alpha = 0.16f), CircleShape)
            .padding(horizontal = 5.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        HeroCarouselArrowButton(
            icon = icons.KeyboardArrowLeft,
            label = "上一部精选",
            onClick = { onStep(-1) },
        )
        Row(
            Modifier.padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            for (idx in 0 until count) {
                val selected = idx == activeIndex
                val dotW by
                    animateDpAsState(
                        targetValue = if (selected) 18.dp else 5.dp,
                        animationSpec = composeTween(durationMillis = 240, easing = FastOutSlowInEasing),
                        label = "heroDotWidth",
                    )
                Box(
                    Modifier.height(18.dp)
                        .silentClick("精选 ${idx + 1}/$count") { onSelect(idx) }
                        .padding(horizontal = 1.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.width(dotW)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(
                                Color.White.copy(alpha = if (selected) 0.94f else 0.32f)
                            )
                    )
                }
            }
        }
        HeroCarouselArrowButton(
            icon = icons.KeyboardArrowRight,
            label = "下一部精选",
            onClick = { onStep(1) },
        )
    }
}

@Composable
private fun HeroCarouselArrowButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.size(26.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(label, onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.08f else 1f)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 130, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f))
        )
        Glyph(icon, label = label, color = Color.White.copy(alpha = 0.84f), size = 16.dp)
    }
}

@Composable
fun Hero(
    l: Library,
    e: Entry,
    detail: Boolean,
    windowHeight: Dp,
    fillWindow: Boolean = false,
    versions: List<Entry> = emptyList(),
    renderBackdrop: Boolean = true,
    tintColor: Color = Color.Transparent,
    hasThemeAudio: Boolean = false,
    dissolveBottom: Boolean = !fillWindow,
    carouselCount: Int = 1,
    carouselIndex: Int = 0,
    onCarouselStep: ((Int) -> Unit)? = null,
    onCarouselSelect: ((Int) -> Unit)? = null,
    onHeroHoverChanged: ((Boolean) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val heroHeight =
        when {
            fillWindow -> windowHeight
            detail -> (windowHeight * 0.54f).coerceIn(360.dp, 510.dp)
            else -> (windowHeight * 0.46f).coerceIn(320.dp, 420.dp)
        }
    val detailLowerTone =
        if (!fillWindow && tintColor.alpha > 0.01f) lerp(Color(0xFF08090B), tintColor, 0.46f)
        else Color(0xFF08090B)
    val liveOnHover by rememberUpdatedState(onHeroHoverChanged)

    val bannerUrl = e.banner.ifBlank { e.art }
    val bannerBmp = rememberArt(l.s, bannerUrl)
    val portraitFallback =
        shouldUsePortraitHeroLayout(
            entry = e,
            bannerWidth = bannerBmp?.width ?: 0,
            bannerHeight = bannerBmp?.height ?: 0,
        )

    Box(
        Modifier.fillMaxWidth()
            .height(heroHeight)
            .let { base ->
                if (onHeroHoverChanged == null) base
                else
                    base.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val ev = awaitPointerEvent(PointerEventPass.Initial)
                                when (ev.type) {
                                    PointerEventType.Enter -> liveOnHover?.invoke(true)
                                    PointerEventType.Exit -> liveOnHover?.invoke(false)
                                }
                            }
                        }
                    }
            }
    ) {
        if (renderBackdrop) {
            // Full-bleed atmospheric backdrop: dissolves smoothly into the spatial glass window when sections
            // follow below, or fills the full cinema detail card edge-to-edge on standalone Movie detail pages.
            Box(
                Modifier.matchParentSize().let { m ->
                    if (!dissolveBottom) m
                    else
                        m.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                            .drawWithContent {
                                drawContent()
                                drawRect(
                                    Brush.verticalGradient(
                                        0f to Color.Black,
                                        (if (fillWindow) 0.78f else 0.58f) to Color.Black,
                                        (if (fillWindow) 0.90f else 0.76f) to Color.Black.copy(alpha = 0.58f),
                                        (if (fillWindow) 0.96f else 0.90f) to Color.Black.copy(alpha = 0.16f),
                                        1f to Color.Transparent,
                                    ),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                }
            ) {
                if (portraitFallback) {
                    BlurredHeroArt(
                        s = l.s,
                        url = e.art.ifBlank { e.banner },
                        m = Modifier.fillMaxSize(),
                    )
                    Box(Modifier.fillMaxSize().background(Color(0x8A07080B)))
                } else {
                    Art(
                        l.s,
                        e.banner,
                        Modifier.fillMaxSize(),
                        alignment = Alignment.TopCenter,
                    )
                }

                // Left editorial gradient scrim for sharp typography contrast (pure neutral charcoal)
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0f to Color(0xD808090B),
                                0.36f to Color(0x9C08090B),
                                0.68f to Color(0x2A08090B),
                                1f to Color.Transparent,
                            )
                        )
                )

                // Subtle top & bottom cinema vignette for Back button & Hero copy legibility
                Box(
                    Modifier.fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color(0x4408090B),
                                0.26f to Color.Transparent,
                                (if (fillWindow) 0.50f else 0.64f) to Color.Transparent,
                                1f to detailLowerTone.copy(alpha = if (fillWindow) 0.83f else 0.58f),
                            )
                        )
                )
            }
        }

        if (detail) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 22.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val backGroup = remember { SpatialHoverEffectGroup.obtain() }
                Box(
                    Modifier.height(38.dp)
                        .spatialHoverEffectGroup(backGroup)
                        .silentClick("返回") { l.back() },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(Modifier.matchParentSize().obsidianGlass(CircleShape))
                    Box(
                        Modifier.matchParentSize()
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                    alpha(if (it.isActive) 1f else 0f)
                                }
                            }
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.11f))
                    )
                    Row(
                        Modifier.padding(start = 12.dp, end = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Glyph(icons.ArrowBack, color = Color.White.copy(alpha = 0.92f), size = 17.dp)
                        PVText(
                            "返回",
                            style =
                                PicoTheme.typography.labelLarge.copy(
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                        )
                    }
                }
                if (l.s.isMediaServer) {
                    val src = l.s
                    val offlineTasks by l.offline.tasks.collectAsState()
                    val canDownloadSingle = e.itemType != "Series" && e.itemType != "BoxSet"
                    val movieOfflineTask =
                        remember(offlineTasks, src.id, e.id, e.version, canDownloadSingle) {
                            if (canDownloadSingle) l.offline.findTask(src.id, e.id, e.version)
                            else null
                        }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (hasThemeAudio) {
                            val themeGroup = remember { SpatialHoverEffectGroup.obtain() }
                            val themeLabel = if (l.themeMusicMuted) "开启主题音乐" else "静音主题音乐"
                            Box(
                                Modifier.size(38.dp)
                                    .spatialHoverEffectGroup(themeGroup)
                                    .silentClick(themeLabel) { l.toggleThemeMusicMute() },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(Modifier.matchParentSize().obsidianGlass(CircleShape))
                                Box(
                                    Modifier.matchParentSize()
                                        .spatialHoverEffect {
                                            animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                                alpha(if (it.isActive) 1f else 0f)
                                            }
                                        }
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.12f))
                                )
                                Glyph(
                                    if (l.themeMusicMuted) PVIcons.VolumeMuted else icons.VolumeUp,
                                    label = themeLabel,
                                    color = Color.White.copy(alpha = if (l.themeMusicMuted) 0.58f else 0.92f),
                                    size = 17.dp,
                                )
                            }
                        }
                        if (canDownloadSingle) {
                            OfflineDownloadStatusOrb(
                                task = movieOfflineTask,
                                size = 38.dp,
                                iconSize = 17.dp,
                                idleLabel = "离线缓存 ${e.name}",
                                onClick = {
                                    when (movieOfflineTask?.status) {
                                        null -> l.enqueueEmbyDownload(e)
                                        OfflineStatus.PAUSED,
                                        OfflineStatus.FAILED -> l.offline.resume(movieOfflineTask.taskId)
                                        else -> l.openOfflineDownloads(movieOfflineTask.taskId)
                                    }
                                },
                            )
                        }
                        val favGroup = remember { SpatialHoverEffectGroup.obtain() }
                        var localFav by remember(e.id, e.fav) { mutableStateOf(e.fav) }
                        var favBurstSeq by remember(e.id) { mutableIntStateOf(0) }
                        var favCenterInWindow by remember(e.id) { mutableStateOf<Offset?>(null) }
                        val favCtx = LocalContext.current
                        val favLabel = if (localFav) "已收藏" else "收藏"
                        Box(
                            Modifier.height(38.dp)
                                .onGloballyPositioned { coords ->
                                    val pos = coords.positionInWindow()
                                    favCenterInWindow =
                                        Offset(
                                            pos.x + coords.size.width * 0.5f,
                                            pos.y + coords.size.height * 0.5f,
                                        )
                                }
                                .spatialHoverEffectGroup(favGroup)
                                .silentClick(favLabel) {
                                    val nextFav = !localFav
                                    localFav = nextFav
                                    if (nextFav) {
                                        favBurstSeq++
                                    } else {
                                        SpatialSoundEngine.play(favCtx, SpatialSoundKind.UNDO_SOFT)
                                    }
                                    l.task({ Emby(src).favorite(e) }) { l.load() }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .obsidianGlass(CircleShape)
                                    .let {
                                        if (localFav) it.background(Color.White.copy(alpha = 0.14f), CircleShape)
                                        else it
                                    }
                            )
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.12f))
                            )
                            Row(
                                Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                SpatialActionIcon(
                                    icon = if (localFav) icons.Favorite else icons.FavoriteBorder,
                                    color = if (localFav) Color(0xFFFF4D6D) else Color.White.copy(alpha = 0.92f),
                                    size = 16.dp,
                                    kind = SpatialActionKind.FAVORITE_HEART,
                                    triggerSeq = favBurstSeq,
                                )
                                PVText(
                                    favLabel,
                                    style =
                                        PicoTheme.typography.labelLarge.copy(
                                            fontSize = 13.5.sp,
                                            fontWeight = if (localFav) FontWeight.SemiBold else FontWeight.Medium,
                                        ),
                                )
                            }
                            SpatialActionBurstLayer(
                                kind = SpatialActionKind.FAVORITE_HEART,
                                triggerSeq = favBurstSeq,
                                heroIcon = icons.Favorite,
                                anchorWindowCenterPx = favCenterInWindow,
                            )
                        }
                    }
                }
            }
        }

        @Composable
        fun HeroForeground(cur: Entry, usePortraitCard: Boolean) {
            Box(Modifier.fillMaxSize()) {
                if (usePortraitCard) {
                    val posterUrl = cur.art.ifBlank { cur.banner }
                    if (posterUrl.isNotBlank()) {
                        val posterH = (heroHeight * 0.72f).coerceIn(196.dp, 286.dp)
                        val posterShape = RoundedCornerShape(16.dp)
                        val posterHover = remember { SpatialHoverEffectGroup.obtain() }
                        Box(
                            Modifier.align(Alignment.CenterEnd)
                                .padding(
                                    end = 48.dp,
                                    top = if (detail) 62.dp else 14.dp,
                                    bottom = if (!detail && carouselCount > 1) 54.dp else 18.dp,
                                )
                                .height(posterH)
                                .aspectRatio(2f / 3f)
                                .let { m ->
                                    if (detail) m
                                    else
                                        m.spatialHoverEffectGroup(posterHover)
                                            .silentClick("${cur.name} 海报") { l.open(cur, "detail") }
                                            .spatialHoverEffect {
                                                animation(
                                                    tween(
                                                        durationMillis = 160,
                                                        easing = FastOutSlowInEasing,
                                                    )
                                                ) {
                                                    scale(if (it.isActive) 1.035f else 1f)
                                                }
                                            }
                                }
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(posterShape)
                                    .border(0.75.dp, PVColors.cardRim, posterShape)
                            ) {
                                Art(l.s, posterUrl, Modifier.fillMaxSize(), alignment = Alignment.Center)
                            }
                            if (!detail) {
                                Box(
                                    Modifier.matchParentSize()
                                        .spatialHoverEffect {
                                            animation(
                                                tween(
                                                    durationMillis = 150,
                                                    easing = FastOutSlowInEasing,
                                                )
                                            ) {
                                                alpha(if (it.isActive) 1f else 0f)
                                            }
                                        }
                                        .clip(posterShape)
                                        .border(BorderStroke(1.5.dp, cardHoverRimBrush), posterShape)
                                )
                            }
                        }
                    }
                }

                Column(
                    Modifier.align(Alignment.BottomStart)
                        .padding(
                            start = 42.dp,
                            end = if (usePortraitCard) 260.dp else 42.dp,
                            bottom =
                                when {
                                    fillWindow -> 38.dp
                                    detail -> 24.dp
                                    else -> 16.dp
                                },
                        )
                        .widthIn(
                            max =
                                when {
                                    usePortraitCard -> 580.dp
                                    fillWindow -> 780.dp
                                    else -> 720.dp
                                }
                        ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    HeroArtTitle(
                        s = l.s,
                        title = cur.name,
                        logoUrl = cur.logo,
                        detail = detail,
                    )

                    val metaLine =
                        listOfNotNull(
                                cur.subtitle.takeIf { it.isNotBlank() },
                                if (cur.duration > 0) clock(cur.duration) else null,
                            )
                            .joinToString("  ·  ")
                    val techBadges = cur.tags.take(5)
                    if (techBadges.isNotEmpty() || metaLine.isNotBlank()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (metaLine.isNotBlank()) {
                                PVText(
                                    metaLine,
                                    style =
                                        PicoTheme.typography.labelLarge.copy(
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = Color.White.copy(alpha = 0.80f),
                                )
                            }
                            if (metaLine.isNotBlank() && techBadges.isNotEmpty()) {
                                Box(
                                    Modifier.size(3.dp)
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.34f))
                                )
                            }
                            techBadges.forEach { FormatBadge(it) }
                        }
                    }

                    val normalizedNote = remember(cur.note) { normalizeVideoDescription(cur.note) }
                    if ((detail || usePortraitCard) && normalizedNote.isNotEmpty()) {
                        val noteStyle =
                            PicoTheme.typography.bodyLargeMultiline.copy(
                                fontSize = 14.5.sp,
                                lineHeight = 22.5.sp,
                            )
                        if (detail) {
                            var synopsisSheetOpen by remember(cur.id) { mutableStateOf(false) }
                            ExpandableDetailDescription(
                                text = normalizedNote,
                                maxLines = if (fillWindow) 4 else 3,
                                style = noteStyle,
                                color = Color.White.copy(alpha = 0.78f),
                                expandAccessibilityLabel = "查看完整剧情简介",
                            ) {
                                synopsisSheetOpen = true
                            }
                            if (synopsisSheetOpen) {
                                DetailDescriptionSheet(
                                    sheetTitle = "剧情简介",
                                    itemTitle = cur.name,
                                    subtitle = metaLine,
                                    description = normalizedNote,
                                    onDismiss = { synopsisSheetOpen = false },
                                )
                            }
                        } else {
                            PVText(
                                normalizedNote,
                                style = noteStyle,
                                color = Color.White.copy(alpha = 0.78f),
                                maxLines = 2,
                            )
                        }
                    }

                    Spacer(Modifier.height(2.dp))

                    val isSeriesLike =
                        cur.itemType == "Series" || cur.itemType == "bili_pgc_season"
                    val seriesTargetEp =
                        if (isSeriesLike) {
                            val eps = l.frame.page.sections.firstOrNull()?.entries.orEmpty()
                            val focusId = l.frame.page.focusEpisodeId
                            eps.firstOrNull { focusId.isNotBlank() && it.id == focusId }
                                ?: eps.firstOrNull { it.progress > 0 }
                                ?: eps.firstOrNull()
                        } else null
                    val primaryPlayLabel =
                        when {
                            isSeriesLike -> {
                                when {
                                    seriesTargetEp != null && seriesTargetEp.progress > 0 ->
                                        "继续观看 · ${seriesTargetEp.subtitle.ifBlank { seriesTargetEp.name }}  ${clock(seriesTargetEp.progress)}"
                                    seriesTargetEp != null ->
                                        "播放 ${seriesTargetEp.subtitle.ifBlank { "第 1 集" }}"
                                    else -> "查看剧集"
                                }
                            }
                            cur.itemType == "BoxSet" -> "播放合集首部"
                            cur.progress > 0 -> "继续观看  " + clock(cur.progress)
                            cur.iso -> "读取原盘"
                            else -> "立即播放"
                        }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Pill(
                            primaryPlayLabel,
                            icons.PlayArrow,
                            white = true,
                        ) {
                            l.play(cur)
                        }
                        if (!detail) {
                            Pill("查看详情", icons.Info) { l.open(cur, "detail") }
                        } else if (seriesTargetEp != null && seriesTargetEp.progress > 0) {
                            Pill("从头播放", icons.Refresh) { l.play(seriesTargetEp, 0) }
                        } else if (cur.progress > 0 && !isSeriesLike && cur.itemType != "BoxSet") {
                            Pill("从头播放", icons.Refresh) { l.play(cur, 0) }
                        }
                        if (detail && l.s.kind == Kind.BILI && cur.itemType == "bili_pgc_season") {
                            BiliPgcFollowButton(
                                l = l,
                                seasonId = cur.seriesId.ifBlank { cur.id },
                                initialFollowed = cur.fav,
                            )
                        }
                    }

                    if (fillWindow && versions.size > 1) {
                        VersionSelectorStrip(
                            versions = versions,
                            selectedVersionId = cur.version,
                            onSelect = { v -> l.open(v, "version") },
                        )
                    }

                    if (detail && l.s.isMediaServer && cur.subs.isNotEmpty()) {
                        PVText(
                            cur.subs.take(5).joinToString("  ·  "),
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                            color = PVColors.textSecondary,
                        )
                    }
                }
            }
        }

        if (!detail && carouselCount > 1) {
            Crossfade(
                targetState = e,
                animationSpec = composeTween(durationMillis = 420, easing = FastOutSlowInEasing),
                label = "heroForegroundCrossfade",
            ) { cur ->
                val curBannerUrl = cur.banner.ifBlank { cur.art }
                val curBmp = rememberArt(l.s, curBannerUrl)
                HeroForeground(
                    cur = cur,
                    usePortraitCard =
                        shouldUsePortraitHeroLayout(
                            entry = cur,
                            bannerWidth = curBmp?.width ?: 0,
                            bannerHeight = curBmp?.height ?: 0,
                        ),
                )
            }
            HeroCarouselControls(
                count = carouselCount,
                activeIndex = carouselIndex,
                onStep = { delta -> onCarouselStep?.invoke(delta) },
                onSelect = { idx -> onCarouselSelect?.invoke(idx) },
                modifier =
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = 42.dp, bottom = 18.dp),
            )
        } else {
            HeroForeground(cur = e, usePortraitCard = portraitFallback)
        }
    }
}

/**
 * Refined two-line smoked-glass multi-version selector strip for Movie Detail pages:
 * Automatically computes distinct primary & secondary specs via [buildDistinctVersionLabels]
 * so 4K Dolby Vision, 3D MVC ISO, Director's Cut vs Theatrical, and different bitrates/sizes
 * are immediately distinguishable at a glance with zero truncated filenames.
 */
@Composable
private fun VersionSelectorStrip(
    versions: List<Entry>,
    selectedVersionId: String,
    onSelect: (Entry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val labels = remember(versions) { buildDistinctVersionLabels(versions) }
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        PVText(
            "选择版本 · 共 ${versions.size} 个片源",
            style =
                PicoTheme.typography.labelMedium.copy(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.35.sp,
                ),
            color = Color.White.copy(alpha = 0.58f),
        )
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            versions.forEachIndexed { idx, v ->
                val lbl = labels.getOrElse(idx) { DistinctVersionLabel(v.name, "") }
                VersionSelectorCard(
                    label = lbl,
                    selected = v.version == selectedVersionId,
                    onClick = { onSelect(v) },
                )
            }
        }

    }
}

@Composable
private fun VersionSelectorCard(
    label: DistinctVersionLabel,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(14.dp)
    val accessibilityLabel =
        listOf(label.primary, label.diffBadge, label.secondary)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    Box(
        modifier
            .widthIn(min = 176.dp, max = 304.dp)
            .heightIn(min = 58.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(accessibilityLabel, onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.025f else 1f)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(
                    if (selected) Color.White.copy(alpha = 0.18f)
                    else Color(0x8A08090C)
                )
                .border(
                    if (selected) 1.dp else 0.75.dp,
                    if (selected) Color.White.copy(alpha = 0.56f)
                    else Color.White.copy(alpha = 0.16f),
                    shape,
                )
        )
        if (!selected) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.10f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.34f), shape)
            )
        }
        Column(
            Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                PVText(
                    label.primary,
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.1).sp,
                        ),
                    color = if (selected) Color.White else Color.White.copy(alpha = 0.90f),
                    maxLines = 1,
                )
                if (label.diffBadge.isNotBlank()) {
                    Box(
                        Modifier.clip(RoundedCornerShape(4.5.dp))
                            .background(
                                if (selected) Color.White.copy(alpha = 0.18f)
                                else Color.White.copy(alpha = 0.10f)
                            )
                            .border(
                                0.5.dp,
                                Color.White.copy(alpha = if (selected) 0.36f else 0.22f),
                                RoundedCornerShape(4.5.dp),
                            )
                            .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
                    ) {
                        PVText(
                            label.diffBadge,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.92f),
                            maxLines = 1,
                        )
                    }
                }
                if (selected) {
                    Glyph(icons.Check, color = Color.White, size = 15.dp)
                }
            }
            if (label.secondary.isNotBlank()) {
                PVText(
                    label.secondary,
                    style =
                        PicoTheme.typography.bodySmall.copy(
                            fontSize = 11.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    color = Color.White.copy(alpha = if (selected) 0.78f else 0.62f),
                    maxLines = 1,
                )
            }
        }

    }
}

private fun cleanEpisodeTitle(raw: String, index: Int): Pair<String, String> {
    val match = Regex("^P(\\d+)\\s+(.*)$").find(raw.trim())
    return if (match != null) {
        val num = match.groupValues[1].toIntOrNull() ?: (index + 1)
        val title = match.groupValues[2].trim().ifBlank { "第 $num 集" }
        "%02d".format(num) to title
    } else {
        "%02d".format(index + 1) to raw
    }
}

internal data class CardCoverOverlays(
    val showEpisodeBadge: Boolean,
    val showFormatTags: Boolean,
    val showBiliHistoryBadge: Boolean,
    val showDurationBadge: Boolean,
    val showProgressBar: Boolean,
) {
    val needsBottomScrim: Boolean
        get() = showBiliHistoryBadge || showDurationBadge || showProgressBar
}

internal fun resolveCardCoverOverlays(
    kind: Kind,
    isEmbyEpisodeCard: Boolean,
    isBiliHistoryCard: Boolean,
    hasSubtitle: Boolean,
    durationMs: Long,
    progressMs: Long,
): CardCoverOverlays {
    val showEpisodeBadge = isEmbyEpisodeCard && hasSubtitle
    val showBiliHistoryBadge = isBiliHistoryCard && hasSubtitle
    val showDurationBadge = durationMs > 0 && (kind == Kind.BILI || kind == Kind.PLUGIN || isEmbyEpisodeCard)
    val showProgressBar = progressMs > 0 && durationMs > 0
    return CardCoverOverlays(
        showEpisodeBadge = showEpisodeBadge,
        showFormatTags = false, // Resolution / HDR / audio specs belong on Hero & Detail, never cluttering cover art
        showBiliHistoryBadge = showBiliHistoryBadge,
        showDurationBadge = showDurationBadge,
        showProgressBar = showProgressBar,
    )
}

internal val cardHoverRimBrush =
    Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = 0.80f),
            Color.White.copy(alpha = 0.34f),
        )
    )

@Composable
private fun EpisodeCard(l: Library, e: Entry, index: Int, action: String) {
    val (epNum, epTitle) = cleanEpisodeTitle(e.name, index)
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val thumbShape = RoundedCornerShape(11.dp)
    val rowShape = RoundedCornerShape(14.dp)
    Box(
        Modifier.width(340.dp)
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name) { l.open(e, action) }
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(rowShape)
                .background(Color.White.copy(alpha = 0.08f))
        )
        Row(
            Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Box(
                Modifier.width(136.dp)
                    .aspectRatio(16f / 9f)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 160, easing = FastOutSlowInEasing)) {
                            scale(if (it.isActive) 1.045f else 1f)
                        }
                    }
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(thumbShape)
                        .border(0.5.dp, PVColors.cardRim, thumbShape)
                ) {
                    Art(l.s, e.art, Modifier.fillMaxSize(), wideCard = true)
                    Box(
                        Modifier.fillMaxWidth()
                            .height(34.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.60f)))
                            )
                    )
                    if (e.duration > 0) {
                        Box(
                            Modifier.align(Alignment.BottomEnd)
                                .padding(6.dp)
                                .clip(RoundedCornerShape(5.dp))
                                .background(Color(0xB808090B))
                                .padding(horizontal = 5.dp, vertical = 1.5.dp)
                        ) {
                            PVText(
                                clock(e.duration),
                                style =
                                    PicoTheme.typography.labelMedium.copy(
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                            )
                        }
                    }
                }
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(thumbShape)
                        .border(BorderStroke(1.5.dp, cardHoverRimBrush), thumbShape)
                )
            }
            Column(
                Modifier.weight(1f)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0.88f)
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                PVText(
                    "EP $epNum",
                    style =
                        PicoTheme.typography.labelMedium.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.6.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    color = PVColors.accent,
                )
                Text(
                    text = epTitle,
                    color = Color.White,
                    style =
                        PicoTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

    }
}

@Composable
private fun CreatorChip(l: Library, e: Entry) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.spatialHoverEffectGroup(group)
            .silentClick(e.name) { l.open(e, "detail") }
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.5.dp, Color.White.copy(alpha = 0.10f), CircleShape)
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.10f))
        )
        Row(
            Modifier.padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(34.dp)
                    .clip(CircleShape)
                    .border(0.5.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            ) {
                Art(l.s, e.art, Modifier.fillMaxSize())
            }
            Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                PVText(
                    e.name,
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                )
                PVText(
                    "创作者主页",
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = PVColors.textTertiary,
                )
            }
            Glyph(icons.KeyboardArrowRight, color = PVColors.textTertiary, size = 16.dp)
        }
    }
}

@Composable
fun MediaCard(l: Library, e: Entry, sec: Section, m: Modifier) {
    if (sec.action == "version") {
        val labels = remember(sec.entries) { buildDistinctVersionLabels(sec.entries) }
        val idx = sec.entries.indexOfFirst { it.version == e.version && it.id == e.id }.coerceAtLeast(0)
        val lbl = labels.getOrElse(idx) { DistinctVersionLabel(e.name, "") }
        val selected = l.frame.page.hero?.version == e.version
        VersionSelectorCard(
            label = lbl,
            selected = selected,
            onClick = { l.open(e, sec.action) },
            modifier = m,
        )
        return
    }

    if (l.s.kind == Kind.BILI && e.itemType == "bili_up") {
        CreatorCard(l, e, m)
        return
    }
    if (l.s.kind == Kind.PLUGIN && e.folder && e.itemType == "Channel") {
        CreatorCard(l, e, m, label = "频道")
        return
    }
    if (l.s.kind == Kind.BILI && sec.wide && !(l.frame.detail != null && sec.action == "play")) {
        BiliVideoCard(
            l = l,
            e = e,
            action = sec.action,
            modifier = m,
            showHistoryBadge =
                l.frame.node.id == "history" ||
                    l.frame.node.id == "me:toview" ||
                    (l.frame.node.id == "me" && l.frame.filterId.startsWith("history")),
        )
        return
    }

    val isBiliCard = l.s.kind == Kind.BILI && !(l.frame.detail != null && sec.action == "play")
    val isBiliHistoryCard = l.s.kind == Kind.BILI && l.frame.node.id == "history" && sec.action == "play"
    val isEmbyEpisodeCard = l.s.isMediaServer && e.itemType == "Episode" && sec.action == "play"
    val overlays =
        resolveCardCoverOverlays(
            kind = l.s.kind,
            isEmbyEpisodeCard = isEmbyEpisodeCard,
            isBiliHistoryCard = isBiliHistoryCard,
            hasSubtitle = e.subtitle.isNotBlank(),
            durationMs = e.duration,
            progressMs = e.progress,
        )
    val aspect = if (sec.wide) 16f / 9f else 2f / 3f
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val coverShape = RoundedCornerShape(15.dp)

    // Apple visionOS / Infuse-grade card hover:
    // Outer container NEVER uses default .spatialHoverEffect() — zero white box wrapping artwork + text!
    // Cover subtly lifts (scale 1.025 with 12.dp clearance) with a luminous 1.5.dp glass rim; text gently brightens.
    Column(
        m.spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name) { l.open(e, sec.action) }
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(aspect)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 160, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.025f else 1f)
                    }
                }
        ) {
            Box(
                Modifier.matchParentSize()
                    .clip(coverShape)
                    .border(BorderStroke(0.5.dp, PVColors.cardRim), coverShape)
            ) {
                Art(
                    l.s,
                    if (l.s.isMediaServer && sec.wide) e.banner.ifBlank { e.art }
                    else e.art.ifBlank { e.banner },
                    Modifier.fillMaxSize(),
                    wideCard = sec.wide,
                    fallbackUrl = e.artFallback,
                )
                // Bottom gradient scrim only when bottom overlay (progress / duration) is actually drawn
                if (overlays.needsBottomScrim) {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(44.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color.Transparent, Color.Black.copy(alpha = 0.56f))
                                )
                            )
                    )
                }
                if (overlays.showEpisodeBadge) {
                    Box(
                        Modifier.align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB808090B))
                            .border(0.5.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 7.dp, vertical = 2.5.dp)
                    ) {
                        PVText(
                            e.subtitle,
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = 0.25.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }
                if (overlays.showBiliHistoryBadge) {
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .padding(start = 8.dp, bottom = if (overlays.showProgressBar) 14.dp else 8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xC208090B))
                            .border(
                                0.5.dp,
                                (if (e.progress > 0) PVColors.accent else Color.White).copy(alpha = 0.24f),
                                RoundedCornerShape(6.dp),
                            )
                            .padding(horizontal = 6.5.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            e.subtitle,
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = if (e.progress > 0) PVColors.accent else Color.White.copy(alpha = 0.78f),
                        )
                    }
                }
                if (overlays.showDurationBadge) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(
                                end = 8.dp,
                                bottom = if (overlays.showProgressBar) 14.dp else 8.dp,
                            )
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xB808090B))
                            .border(0.5.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.5.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            clock(e.duration),
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                        )
                    }
                }
                if (overlays.showProgressBar) {
                    val ratio = (e.progress.toFloat() / e.duration).coerceIn(0f, 1f)
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 6.dp)
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.24f))
                    ) {
                        Box(
                            Modifier.fillMaxHeight()
                                .fillMaxWidth(ratio)
                                .clip(CircleShape)
                                .background(Color.White)
                        )
                    }
                }
            }
            // Refined 1.5.dp glass highlight border matching cover corner radius (fades in 150ms)
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(coverShape)
                    .border(BorderStroke(1.5.dp, cardHoverRimBrush), coverShape)
            )
        }

        Column(
            Modifier.fillMaxWidth()
                .let { base -> if (isBiliCard) base.heightIn(min = 58.dp) else base }
                .padding(horizontal = 3.dp)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0.86f)
                    }
                },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = e.name,
                color = Color.White,
                style =
                    PicoTheme.typography.bodyLarge.copy(
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = (-0.1).sp,
                    ),
                maxLines = if (isEmbyEpisodeCard) 1 else 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (isEmbyEpisodeCard && e.note.isNotBlank()) {
                Text(
                    text = e.note,
                    color = Color.White.copy(alpha = 0.64f),
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (l.s.isMediaServer && !sec.wide && e.subtitle.isNotBlank()) {
                PVText(
                    e.subtitle,
                    style =
                        PicoTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    color = Color.White.copy(alpha = 0.64f),
                )
            } else if (l.s.isMediaServer && sec.wide) {
                val remainingText = formatRemainingWatchTime(e.progress, e.duration)
                if (remainingText.isNotBlank()) {
                    PVText(
                        remainingText,
                        style =
                            PicoTheme.typography.bodySmall.copy(
                                fontSize = 12.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = Color.White.copy(alpha = 0.64f),
                    )
                }
            } else if (l.s.kind == Kind.PLUGIN && e.subtitle.isNotBlank()) {
                PVText(
                    e.subtitle,
                    style =
                        PicoTheme.typography.bodySmall.copy(
                            fontSize = 12.sp,
                            fontFeatureSettings = "tnum",
                        ),
                    color = Color.White.copy(alpha = 0.66f),
                )
            } else if (isBiliCard && e.note.isNotBlank()) {
                val parts = e.note.split(" · ", limit = 2)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Glyph(
                            icons.Person,
                            color = Color.White.copy(alpha = 0.62f),
                            size = 13.dp,
                        )
                        PVText(
                            parts[0],
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = Color.White.copy(alpha = 0.78f),
                        )
                    }
                    if (parts.size > 1) {
                        PVText(
                            parts[1],
                            style =
                                PicoTheme.typography.bodySmall.copy(
                                    fontSize = 11.5.sp,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.64f),
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                }
            }
        }

    }
}

@Composable
private fun CastSectionRow(s: SourceInstance, cast: List<CastMember>) {
    if (cast.isEmpty()) return
    Column(
        Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 42.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PVText(
                "演职员",
                style =
                    PicoTheme.typography.headlineMedium.copy(
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = (-0.2).sp,
                    ),
            )
            PVText(
                "${cast.size}",
                style =
                    PicoTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum",
                    ),
                color = PVColors.textTertiary,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 42.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            items(cast, key = { it.id }) { person ->
                val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
                Column(
                    Modifier.width(92.dp).spatialHoverEffectGroup(hoverGroup),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        Modifier.size(76.dp)
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                    scale(if (it.isActive) 1.06f else 1f)
                                }
                            }
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.18f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (person.art.isNotBlank()) {
                            Art(
                                s = s,
                                url = person.art,
                                m = Modifier.fillMaxSize(),
                                alignment = BiasAlignment(0f, -0.35f),
                            )
                        } else {
                            Glyph(icons.Person, color = Color.White.copy(alpha = 0.42f), size = 30.dp)
                        }
                    }
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        PVText(
                            person.name,
                            style =
                                PicoTheme.typography.labelLarge.copy(
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = PVColors.textPrimary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                        if (person.role.isNotBlank()) {
                            PVText(
                                person.role,
                                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                color = PVColors.textTertiary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }

    }
}

/**
 * Ultra-restrained Neutral Smoked Glass skeleton loading state for library/category switching:
 * Uses a gentle slow breathing alpha pulse (0.055f..0.095f over 1600ms, zero bright white flash)
 * matching the exact geometry of the destination layout to eliminate blank-to-pop layout jumps.
 */
@Composable
private fun BrowseSkeletonContent(l: Library, winW: Dp, winH: Dp) {
    val f = l.frame
    val detail = f.detail != null
    val files = l.s.caps.files
    val isMediaHome = l.s.isMediaServer && !detail && f.node.id == "home"
    val transition = rememberInfiniteTransition(label = "smokedSkeletonBreath")
    val pulseAlpha by
        transition.animateFloat(
            initialValue = 0.055f,
            targetValue = 0.095f,
            animationSpec =
                infiniteRepeatable(
                    animation = composeTween(durationMillis = 1600, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "smokedSkeletonAlpha",
        )
    val fillColor = Color.White.copy(alpha = pulseAlpha)
    val strokeColor = Color.White.copy(alpha = pulseAlpha * 1.15f)

    @Composable
    fun SmokedBlock(modifier: Modifier, shape: Shape = RoundedCornerShape(12.dp)) {
        Box(
            modifier
                .clip(shape)
                .background(fillColor)
                .border(0.5.dp, strokeColor, shape)
        )
    }

    Column(
        Modifier.fillMaxSize()
            .clipToBounds()
            .verticalScroll(rememberScrollState(), enabled = false)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        when {
            isMediaHome -> {
                val heroH = (winH * 0.40f).coerceIn(220.dp, 330.dp)
                val wideCols = if (winW >= 1100.dp) 4 else 3
                val posterCols = if (winW >= 1100.dp) 6 else 5
                Box(Modifier.fillMaxWidth().height(heroH)) {
                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .padding(start = 42.dp, end = 42.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        SmokedBlock(Modifier.width(260.dp).height(32.dp), RoundedCornerShape(10.dp))
                        SmokedBlock(Modifier.width(190.dp).height(14.dp), CircleShape)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmokedBlock(Modifier.width(124.dp).height(42.dp), CircleShape)
                            SmokedBlock(Modifier.width(112.dp).height(42.dp), CircleShape)
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 42.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SmokedBlock(Modifier.width(96.dp).height(18.dp), CircleShape)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        repeat(wideCols) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SmokedBlock(
                                    Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                                    RoundedCornerShape(15.dp),
                                )
                                SmokedBlock(Modifier.fillMaxWidth(0.72f).height(14.dp), CircleShape)
                                SmokedBlock(Modifier.fillMaxWidth(0.38f).height(11.dp), CircleShape)
                            }
                        }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 42.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SmokedBlock(Modifier.width(136.dp).height(18.dp), CircleShape)
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        repeat(posterCols) {
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                SmokedBlock(
                                    Modifier.fillMaxWidth().aspectRatio(2f / 3f),
                                    RoundedCornerShape(15.dp),
                                )
                                SmokedBlock(Modifier.fillMaxWidth(0.76f).height(13.dp), CircleShape)
                            }
                        }
                    }
                }
            }

            detail -> {
                val heroH = (winH * 0.54f).coerceIn(360.dp, 510.dp)
                Box(Modifier.fillMaxWidth().height(heroH)) {
                    Column(
                        Modifier.align(Alignment.BottomStart)
                            .padding(start = 42.dp, end = 42.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        SmokedBlock(Modifier.width(280.dp).height(36.dp), RoundedCornerShape(10.dp))
                        SmokedBlock(Modifier.width(210.dp).height(14.dp), CircleShape)
                        SmokedBlock(Modifier.width(440.dp).height(14.dp), CircleShape)
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            SmokedBlock(Modifier.width(132.dp).height(42.dp), CircleShape)
                            SmokedBlock(Modifier.width(114.dp).height(42.dp), CircleShape)
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 42.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    repeat(4) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            SmokedBlock(
                                Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                                RoundedCornerShape(15.dp),
                            )
                            SmokedBlock(Modifier.fillMaxWidth(0.70f).height(13.dp), CircleShape)
                        }
                    }
                }
            }

            files -> {
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 34.dp, end = 34.dp, top = 24.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmokedBlock(Modifier.width(148.dp).height(26.dp), CircleShape)
                    SmokedBlock(Modifier.width(240.dp).height(34.dp), RoundedCornerShape(10.dp))
                }
                if (l.fileViewMode == FileViewMode.GRID) {
                    val cols = computeFileGridColumns(winW.value)
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        repeat(3) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                repeat(cols) {
                                    SmokedBlock(
                                        Modifier.weight(1f).height(186.dp),
                                        RoundedCornerShape(16.dp),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 34.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        repeat(7) {
                            Row(
                                Modifier.fillMaxWidth().height(54.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                SmokedBlock(Modifier.size(40.dp), RoundedCornerShape(11.dp))
                                SmokedBlock(Modifier.weight(1f).height(15.dp), CircleShape)
                                SmokedBlock(Modifier.width(68.dp).height(13.dp), CircleShape)
                            }
                        }
                    }
                }
            }

            else -> {
                val wide = l.s.kind == Kind.BILI || l.s.kind == Kind.PLUGIN
                val cols =
                    if (wide) {
                        when {
                            winW >= 1650.dp -> 5
                            winW >= 1120.dp -> 4
                            winW >= 780.dp -> 3
                            else -> 2
                        }
                    } else {
                        when {
                            winW >= 1650.dp -> 7
                            winW >= 1200.dp -> 6
                            winW >= 880.dp -> 5
                            else -> 4
                        }
                    }
                Row(
                    Modifier.fillMaxWidth()
                        .padding(start = 34.dp, end = 34.dp, top = 22.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SmokedBlock(Modifier.width(124.dp).height(24.dp), CircleShape)
                    SmokedBlock(Modifier.width(190.dp).height(34.dp), RoundedCornerShape(10.dp))
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    repeat(if (wide) 3 else 2) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            repeat(cols) {
                                Column(
                                    Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(9.dp),
                                ) {
                                    SmokedBlock(
                                        Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9f else 2f / 3f),
                                        RoundedCornerShape(15.dp),
                                    )
                                    SmokedBlock(Modifier.fillMaxWidth(0.80f).height(13.dp), CircleShape)
                                    SmokedBlock(Modifier.fillMaxWidth(0.48f).height(11.dp), CircleShape)
                                }
                            }
                        }
                    }
                }
            }
        }

    }
}

@Composable
fun Browse(l: Library) {
    val f = l.frame
    val p = f.page
    val detail = f.detail != null
    val files = l.s.caps.files
    val isBiliFeed = l.s.kind == Kind.BILI && !detail && p.hero == null
    val isPluginFeed = l.s.kind == Kind.PLUGIN && !detail && p.hero == null
    val isPluginPersonal =
        isPluginFeed &&
            p.leftRailItems.isNotEmpty() &&
            (p.profileHeader == null || p.profileHeader.isLoggedIn)
    val isPluginGuestLocked =
        isPluginFeed &&
            p.profileHeader?.isLoggedIn == false &&
            p.sections.all { it.entries.isEmpty() } &&
            !l.busy
    val isBiliPgcIndex = isBiliFeed && f.node.id.startsWith("pgc_index:")
    val pgcIndexSeasonType =
        if (isBiliPgcIndex) f.node.id.removePrefix("pgc_index:").toIntOrNull() ?: 1 else 0
    val pgcCondition = if (isBiliPgcIndex) p.pgcIndexCondition else null
    val pgcSelection =
        remember(isBiliPgcIndex, f.filterId, pgcIndexSeasonType, pgcCondition) {
            if (isBiliPgcIndex) {
                decodePgcIndexFilterId(
                    filterId = f.filterId,
                    seasonType = pgcIndexSeasonType,
                    condition = pgcCondition,
                )
            } else {
                BiliPgcIndexSelection()
            }
        }
    val pgcActiveFilterCount =
        remember(isBiliPgcIndex, pgcSelection, pgcIndexSeasonType, pgcCondition) {
            if (isBiliPgcIndex) {
                countActivePgcIndexFilters(
                    selection = pgcSelection,
                    seasonType = pgcIndexSeasonType,
                    condition = pgcCondition,
                )
            } else 0
        }
    var pgcFilterExpanded by remember(f) { mutableStateOf(true) }
    var pgcMoreFiltersExpanded by remember(f) { mutableStateOf(false) }
    val isEmbyCategory = l.s.isMediaServer && p.hero == null && !detail
    val showUtilityHeader =
        p.hero == null &&
            (files || isEmbyCategory || l.shelf.frames.size > 1 || f.node.id.startsWith("q:"))
    val hasFilterStrip =
        !detail &&
            p.hero == null &&
            p.filters.isNotEmpty() &&
            !(l.s.kind == Kind.BILI && f.node.id.startsWith("up:") && p.profileHeader != null)
    val showBiliQuickBar =
        (isBiliFeed || isPluginFeed) &&
            !hasFilterStrip &&
            !showUtilityHeader &&
            !isPluginGuestLocked &&
            !(f.node.id == "dynamic" && (p.upList.isNotEmpty() || p.profileHeader?.isLoggedIn == false))

    // Seamless infinite pagination for BOTH Bilibili feeds and Media Server poster walls:
    // triggers 2 grid rows (6-8 cards) ahead of the bottom with distinctUntilChanged + anti-reentrancy.
    LaunchedEffect(f, p.next, p.sections, f.loadingMore, f.refreshing, l.busy, f.loadMoreError) {
        snapshotFlow {
                val info = f.scroll.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                val totalItems = info.totalItemsCount
                shouldTriggerAutoLoadMore(
                    lastVisibleRowIndex = lastVisible,
                    totalRowCount = totalItems,
                    hasMore = p.next,
                    loadingMore = f.loadingMore,
                    refreshing = f.refreshing,
                    busy = l.busy,
                    loadMoreError = f.loadMoreError,
                    prefetchAheadRows = 2,
                )
            }
            .distinctUntilChanged()
            .collect { shouldLoad ->
                if (shouldLoad) {
                    l.load(true)
                }
            }
    }

    // Optional background theme music on Emby/Jellyfin Detail pages (auto-releases on leave or playback)
    if (
        shouldPlayDetailThemeAudio(
            isDetail = detail,
            isMediaServer = l.s.isMediaServer,
            themeAudioUrl = p.themeAudioUrl,
            hasActiveCinemaTarget = l.target != null,
            userMuted = l.themeMusicMuted,
        )
    ) {
        DetailThemeAudioPlayer(
            source = l.s,
            themeAudioUrl = p.themeAudioUrl,
            muted = l.themeMusicMuted,
        )
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val winW = maxWidth
        val winH = maxHeight

        if (l.s.kind == Kind.OFFLINE) {
            OfflineBrowseView(l = l, winW = winW)
            return@BoxWithConstraints
        }

        // Thin spatial UI routing for Bilibili Phase 2 dedicated screens (zero impact on Emby/Jellyfin/SMB/WebDAV)
        if (l.s.kind == Kind.BILI) {
            if (!detail && f.node.id == "discover") {
                BiliDiscoverView(l = l, winW = winW)
                return@BoxWithConstraints
            }
            if (!detail && f.node.id == "me") {
                BiliPersonalView(l = l, winW = winW, winH = winH)
                return@BoxWithConstraints
            }
            if (!detail && f.node.id == "hot") {
                BiliPopularView(l = l, winW = winW, winH = winH)
                return@BoxWithConstraints
            }
            if (!detail && f.node.id == "live") {
                BiliLiveView(l = l, winW = winW)
                return@BoxWithConstraints
            }
            if (detail && p.hero != null && p.biliDetailMeta != null) {
                BiliUgcDetailView(l = l, page = p, winW = winW, winH = winH)
                return@BoxWithConstraints
            }
        }

        if (l.s.kind == Kind.PLUGIN && detail && p.hero != null) {
            PluginVideoDetailView(
                l = l,
                hero = p.hero,
                sections = p.sections,
                winW = winW,
                winH = winH,
                initialInteractions = p.pluginInteractions,
            )
            return@BoxWithConstraints
        }

        if (isPluginPersonal) {
            PluginPersonalRail(l = l, winH = winH)
        }

        val offlineTasks by l.offline.tasks.collectAsState()
        var detailEpisodesReversed by remember(p.hero?.id, p.selectedSeasonId) { mutableStateOf(false) }
        val isEmptyLoading =
            l.busy &&
                p.hero == null &&
                p.pgcIndexCondition == null &&
                p.sections.all { it.entries.isEmpty() }
        if (isEmptyLoading) {
            BrowseSkeletonContent(l = l, winW = winW, winH = winH)
            return@BoxWithConstraints
        }

        val isMovieDetailWithExtras =
            detail &&
                p.hero != null &&
                p.seasons.isEmpty() &&
                (p.cast.isNotEmpty() || p.sections.any { it.entries.isNotEmpty() && it.action != "version" })
        val standaloneHeroDetail =
            detail &&
                p.hero != null &&
                p.seasons.isEmpty() &&
                !isMovieDetailWithExtras &&
                p.sections.all { it.entries.isEmpty() || it.action == "version" }
        val inlineHeroVersions =
            if (standaloneHeroDetail || isMovieDetailWithExtras) {
                p.sections.filter { it.action == "version" }.flatMap { it.entries }
            } else emptyList()

        if (standaloneHeroDetail) {
            DisposableEffect(f) {
                l.activeHomeHero = null
                l.activeHomeHeroCount = 0
                l.stepHomeHeroCarousel = null
                onDispose {}
            }
            Hero(
                l = l,
                e = p.hero,
                detail = true,
                windowHeight = winH,
                fillWindow = true,
                versions = inlineHeroVersions,
                hasThemeAudio = p.themeAudioUrl.isNotBlank(),
            )
            return@BoxWithConstraints
        }

        val ctx = LocalContext.current
        val homeHeroes =
            remember(detail, p.heroes, p.hero) {
                if (!detail) {
                    if (p.heroes.isNotEmpty()) p.heroes else listOfNotNull(p.hero)
                } else {
                    listOfNotNull(p.hero)
                }
            }
        var heroCarouselIndex by remember(f, homeHeroes) { mutableIntStateOf(0) }
        var manualSwitchSeq by remember(f) { mutableIntStateOf(0) }
        var justManuallySwitched by remember(f) { mutableStateOf(false) }
        var isHeroHovered by remember(f) { mutableStateOf(false) }
        val safeHeroIdx =
            if (homeHeroes.isEmpty()) 0 else heroCarouselIndex.coerceIn(0, homeHeroes.lastIndex)
        val activeHero = if (detail) p.hero else homeHeroes.getOrNull(safeHeroIdx) ?: p.hero

        SideEffect {
            l.activeHomeHero = if (!detail) activeHero else null
            l.activeHomeHeroCount = if (!detail) homeHeroes.size else 0
            l.stepHomeHeroCarousel =
                if (!detail && homeHeroes.size > 1) {
                    { delta ->
                        justManuallySwitched = true
                        manualSwitchSeq++
                        heroCarouselIndex = stepHeroCarouselIndex(safeHeroIdx, delta, homeHeroes.size)
                    }
                } else {
                    null
                }
        }
        DisposableEffect(f) {
            onDispose {
                l.activeHomeHero = null
                l.activeHomeHeroCount = 0
                l.stepHomeHeroCarousel = null
            }
        }

        val heroTint =
            if (activeHero != null) {
                rememberHeroAtmosphereColor(l.s, activeHero.banner.ifBlank { activeHero.art })
            } else {
                Color.Transparent
            }
        val extendedHomeHero = !detail && activeHero != null
        val density = LocalDensity.current
        val heroSlotHeightDp =
            if (detail) (winH * 0.54f).coerceIn(360.dp, 510.dp)
            else (winH * 0.46f).coerceIn(320.dp, 420.dp)
        val heroSlotHeightPx = with(density) { heroSlotHeightDp.toPx() }.coerceAtLeast(1f)
        val scrollOffsetPx =
            remember(f.scroll, heroSlotHeightPx) {
                derivedStateOf {
                    when (f.scroll.firstVisibleItemIndex) {
                        0 -> f.scroll.firstVisibleItemScrollOffset.toFloat()
                        1 -> heroSlotHeightPx + f.scroll.firstVisibleItemScrollOffset.toFloat()
                        else -> heroSlotHeightPx * 2f
                    }
                }
            }
        val scrollFrac =
            remember(scrollOffsetPx, heroSlotHeightPx) {
                derivedStateOf { (scrollOffsetPx.value / (heroSlotHeightPx * 1.15f)).coerceIn(0f, 1f) }
            }

        // Preload next hero backdrop & ClearLogo so carousel crossfades stay 100% instant
        LaunchedEffect(homeHeroes, safeHeroIdx, detail) {
            if (!detail && homeHeroes.size > 1) {
                val nextHero = homeHeroes[stepHeroCarouselIndex(safeHeroIdx, +1, homeHeroes.size)]
                val nextBanner = nextHero.banner.ifBlank { nextHero.art }
                if (nextBanner.isNotBlank()) {
                    loadArtBitmap(ctx, l.s, nextBanner, historyKey(l.s.id, nextBanner))
                }
                if (nextHero.logo.isNotBlank()) {
                    loadArtBitmap(ctx, l.s, nextHero.logo, historyKey(l.s.id, nextHero.logo))
                }
            }
        }

        // Smooth 8.5s auto-rotation with automatic pause on hover, scroll away, manual switch, or overlay
        val canAutoAdvance by
            remember(homeHeroes.size, detail, l, scrollFrac) {
                derivedStateOf {
                    shouldAutoAdvanceHeroCarousel(
                        heroCount = homeHeroes.size,
                        isDetail = detail,
                        isPlayerActive = l.target != null,
                        hasOverlay = l.sheet.isNotEmpty() || l.error.isNotEmpty() || l.navOverflowOpen,
                        isHeroHovered = isHeroHovered,
                        scrollFrac = scrollFrac.value,
                    )
                }
            }
        LaunchedEffect(homeHeroes, safeHeroIdx, canAutoAdvance, manualSwitchSeq) {
            if (!canAutoAdvance) return@LaunchedEffect
            delay(if (justManuallySwitched) 12_500L else 8_500L)
            justManuallySwitched = false
            heroCarouselIndex = stepHeroCarouselIndex(safeHeroIdx, +1, homeHeroes.size)
        }

        // Layer 1: Adaptive restrained cinema atmosphere wash over PICO OS 6 translucent smoked glass
        if (heroTint.alpha > 0.004f) {
            Box(
                Modifier.fillMaxSize().drawBehind {
                    val washGain = (1f - 0.56f * scrollFrac.value).coerceIn(0.30f, 1f)
                    drawRect(
                        Brush.verticalGradient(
                            0.00f to Color.Transparent,
                            0.36f to heroTint.copy(alpha = 0.16f * washGain),
                            0.56f to heroTint.copy(alpha = 0.36f * washGain),
                            0.78f to heroTint.copy(alpha = 0.24f * washGain),
                            1.00f to heroTint.copy(alpha = 0.12f * washGain),
                        )
                    )
                }
            )
        }

        // Layer 2: Extended parallax Home Hero backdrop dissolving smoothly behind Continue Watching
        if (extendedHomeHero) {
            val extendedBackdropH = (winH * 0.78f).coerceIn(500.dp, 760.dp)
            ExtendedHomeHeroBackdrop(
                l = l,
                e = activeHero,
                tintColor = heroTint,
                height = extendedBackdropH,
                scrollOffsetPx = scrollOffsetPx,
                scrollFrac = scrollFrac,
            )
        }

        val biliRefreshLabel =
            when {
                isBiliFeed && f.node.id == "home" && (f.filterId.isBlank() || f.filterId == "home") -> "换一换"
                isPluginFeed && f.node.id == "home" -> "换一换"
                else -> "刷新"
            }

        SpatialPullToRefreshBox(
            enabled = isBiliFeed || isPluginFeed,
            isRefreshing = f.refreshing,
            refreshLabel = biliRefreshLabel,
            onRefresh = { l.refresh() },
            modifier = Modifier.fillMaxSize(),
        ) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = f.scroll,
            contentPadding =
                PaddingValues(
                    top =
                        when {
                            activeHero != null || showUtilityHeader -> 0.dp
                            hasFilterStrip || showBiliQuickBar -> 14.dp
                            else -> 24.dp
                        },
                    bottom = 40.dp,
                ),
        ) {
            if (activeHero != null) {
                item {
                    Hero(
                        l = l,
                        e = activeHero,
                        detail = detail,
                        windowHeight = winH,
                        fillWindow = isMovieDetailWithExtras,
                        versions = inlineHeroVersions,
                        renderBackdrop = detail,
                        tintColor = heroTint,
                        hasThemeAudio = detail && p.themeAudioUrl.isNotBlank(),
                        dissolveBottom = true,
                        carouselCount = if (detail) 1 else homeHeroes.size,
                        carouselIndex = safeHeroIdx,
                        onCarouselStep =
                            if (!detail && homeHeroes.size > 1) { delta ->
                                justManuallySwitched = true
                                manualSwitchSeq++
                                heroCarouselIndex =
                                    stepHeroCarouselIndex(safeHeroIdx, delta, homeHeroes.size)
                            } else null,
                        onCarouselSelect =
                            if (!detail && homeHeroes.size > 1) { idx ->
                                justManuallySwitched = true
                                manualSwitchSeq++
                                heroCarouselIndex = idx.coerceIn(0, homeHeroes.lastIndex)
                            } else null,
                        onHeroHoverChanged =
                            if (!detail && homeHeroes.size > 1) { hovered ->
                                isHeroHovered = hovered
                            } else null,
                    )
                }
                if (isMovieDetailWithExtras && p.cast.isNotEmpty()) {
                    item { CastSectionRow(l.s, p.cast) }
                }
            } else if (showUtilityHeader) {
                item {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 34.dp, end = 34.dp, top = 22.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (l.shelf.frames.size > 1) {
                            GlassIconButton(
                                icon = icons.ArrowBack,
                                label = "返回上一页",
                                size = 36.dp,
                                iconSize = 18.dp,
                            ) {
                                l.back()
                            }
                        }
                        if (files) {
                            Row(
                                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                l.shelf.frames.forEachIndexed { i, x ->
                                    val isCurrent = x == f
                                    ObsidianNavTab(
                                        label = x.node.name,
                                        selected = isCurrent,
                                        fontSizeSp = 15.5f,
                                        horizontalPad = 13.dp,
                                        height = 36.dp,
                                    ) {
                                        l.back(i)
                                    }
                                    if (!isCurrent) {
                                        Glyph(
                                            icons.KeyboardArrowRight,
                                            color = PVColors.textTertiary,
                                            size = 16.dp,
                                        )
                                    }
                                }
                            }
                            ObsidianSegmentedControl(
                                options = listOf("名称", "时间", "大小"),
                                selectedIndex = l.shelf.sort,
                                onSelect = { i -> l.setSort(i) },
                                modifier = Modifier.width(190.dp),
                            )
                            FileViewModeToggle(
                                mode = l.fileViewMode,
                                onSelect = { l.selectFileViewMode(it) },
                            )
                        } else {
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                PVText(
                                    if (f.node.id.startsWith("q:")) "搜索 · ${f.node.name}"
                                    else f.node.name,
                                    style =
                                        PicoTheme.typography.headlineMedium.copy(
                                            fontSize = 21.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = (-0.3).sp,
                                        ),
                                )
                                if (p.total > 0) {
                                    val unit = if (f.node.type == "boxsets") "组" else "部"
                                    PVText(
                                        "共 ${p.total} $unit",
                                        style =
                                            PicoTheme.typography.labelLarge.copy(
                                                fontSize = 13.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = PVColors.textTertiary,
                                    )
                                }
                            }
                            if (p.sortable) {
                                ObsidianSegmentedControl(
                                    options = listOf("最近添加", "按名称", "评分"),
                                    selectedIndex = l.shelf.sort.coerceIn(0, 2),
                                    onSelect = { i -> l.setSort(i) },
                                    modifier = Modifier.width(236.dp),
                                )
                            }
                            if (isBiliPgcIndex && pgcCondition != null) {
                                if (pgcActiveFilterCount > 0) {
                                    BiliPgcIndexHeaderPill(
                                        label = "重置",
                                        highlighted = false,
                                        onClick = {
                                            pgcMoreFiltersExpanded = false
                                            l.selectFilter("")
                                        },
                                    )
                                }
                                BiliPgcIndexHeaderPill(
                                    label =
                                        if (pgcActiveFilterCount > 0) "筛选 · $pgcActiveFilterCount"
                                        else "筛选",
                                    leadingIcon = PVIcons.Sliders,
                                    trailingIcon =
                                        if (pgcFilterExpanded) PVIcons.ChevronUp
                                        else PVIcons.ChevronDown,
                                    highlighted = pgcActiveFilterCount > 0,
                                    onClick = { pgcFilterExpanded = !pgcFilterExpanded },
                                )
                            }
                        }
                        GlassIconButton(
                            icon = icons.Refresh,
                            label = "刷新",
                            size = 36.dp,
                            iconSize = 17.dp,
                            subtle = true,
                        ) {
                            l.refresh()
                        }
                    }
                }
            }

            if (isBiliPgcIndex && pgcCondition != null && pgcFilterExpanded) {
                item(key = "bili_pgc_index_filter_panel") {
                    BiliPgcIndexFilterPanel(
                        condition = pgcCondition,
                        selection = pgcSelection,
                        moreExpanded = pgcMoreFiltersExpanded,
                        onToggleMore = { pgcMoreFiltersExpanded = !pgcMoreFiltersExpanded },
                        onSelectOrder = { orderField ->
                            val next = pgcSelection.copy(order = orderField)
                            l.selectFilter(
                                encodePgcIndexFilterId(
                                    selection = next,
                                    seasonType = pgcIndexSeasonType,
                                    condition = pgcCondition,
                                )
                            )
                        },
                        onSelectFilter = { field, keyword ->
                            val nextMap = LinkedHashMap(pgcSelection.filters)
                            if (keyword == "-1") nextMap.remove(field) else nextMap[field] = keyword
                            val next = pgcSelection.copy(filters = nextMap)
                            l.selectFilter(
                                encodePgcIndexFilterId(
                                    selection = next,
                                    seasonType = pgcIndexSeasonType,
                                    condition = pgcCondition,
                                )
                            )
                        },
                    )
                }
            }

            if (isBiliPgcIndex && pgcCondition != null && l.busy) {
                item(key = "bili_pgc_index_filtering_bar") {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(horizontal = 36.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CometSpinner(size = 15.dp, strokeWidth = 1.9.dp)
                        PVText(
                            "正在更新筛选结果…",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                            color = PVColors.textSecondary,
                        )
                    }
                }
            }

            if (isPluginGuestLocked) {
                item(key = "plugin_guest_prompt") {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 88.dp, horizontal = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Glyph(icons.Person, color = PVColors.textTertiary, size = 44.dp)
                        PVText(
                            "登录 ${l.s.name} 账号以同步历史记录、订阅与稍后再看",
                            style = PicoTheme.typography.titleMedium,
                            color = PVColors.textSecondary,
                            textAlign = TextAlign.Center,
                        )
                        Pill("登录账号", icons.Person, white = true) { l.openPluginAuth(l.s) }
                    }
                }
            }

            if (l.s.kind == Kind.BILI && !detail && f.node.id == "dynamic") {
                if (p.profileHeader?.isLoggedIn == false) {
                    item(key = "bili_dynamic_guest_prompt") {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 88.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Glyph(icons.QrCode, color = PVColors.textTertiary, size = 44.dp)
                            PVText(
                                "登录后查看关注 UP 主的最新动态",
                                style = PicoTheme.typography.titleMedium,
                                color = PVColors.textSecondary,
                            )
                            Pill("扫码登录", icons.QrCode, white = true) { l.modal("扫码登录") }
                        }
                    }
                } else if (p.upList.isNotEmpty()) {
                    item(key = "bili_dynamic_up_bar") {
                        BiliDynamicUpBar(l = l, upList = p.upList, selectedFilterId = p.selectedFilterId)
                    }
                }
            }

            if (l.s.kind == Kind.BILI && !detail && f.node.id.startsWith("up:") && p.profileHeader != null) {
                item(key = "bili_up_space_header") {
                    BiliUpSpaceHeader(
                        l = l,
                        header = p.profileHeader,
                        activeSortId = p.selectedFilterId.ifBlank { "pubdate" },
                        onSelectSort = { l.selectFilter(it) },
                    )
                }
            }

            if (l.s.kind == Kind.PLUGIN && !detail && f.node.id.startsWith("ch:") && p.profileHeader != null) {
                item(key = "plugin_channel_header_${f.node.id}") {
                    PluginChannelHeader(
                        l = l,
                        channelId = f.node.id.removePrefix("ch:"),
                        header = p.profileHeader,
                        initialInteractions = p.pluginInteractions,
                    )
                }
            }

            if (hasFilterStrip) {
                item {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 34.dp, end = 34.dp, top = 4.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        LazyRow(
                            Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(p.filters, key = { it.id }) { filter ->
                                val selected = filter.id == p.selectedFilterId
                                ObsidianNavTab(
                                    label = filter.name,
                                    selected = selected,
                                    fontSizeSp = 13f,
                                    horizontalPad = 14.dp,
                                    height = 34.dp,
                                ) {
                                    l.selectFilter(filter.id)
                                }
                            }
                        }
                        if (!showUtilityHeader) {
                            Pill(
                                name = biliRefreshLabel,
                                icon = icons.Refresh,
                                compact = true,
                            ) {
                                l.refresh()
                            }
                        }
                    }
                }
            } else if (showBiliQuickBar) {
                item {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 36.dp, end = 36.dp, top = 2.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PVText(
                            f.node.name,
                            style =
                                PicoTheme.typography.titleMedium.copy(
                                    fontSize = 15.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = PVColors.textSecondary,
                        )
                        if (!showUtilityHeader) {
                            Pill(
                                name = biliRefreshLabel,
                                icon = icons.Refresh,
                                compact = true,
                            ) {
                                l.refresh()
                            }
                        }
                    }
                }
            }

            if (detail && p.seasons.isNotEmpty()) {
                val epCount = p.sections.firstOrNull { it.name == "剧集" }?.entries?.size ?: 0
                item {
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(start = 42.dp, end = 42.dp, top = 6.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        if (p.seasons.size == 1) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                PVText(
                                    p.seasons.first().name,
                                    style =
                                        PicoTheme.typography.headlineMedium.copy(
                                            fontSize = 18.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            letterSpacing = (-0.2).sp,
                                        ),
                                )
                                if (epCount > 0) {
                                    PVText(
                                        "共 $epCount 集",
                                        style =
                                            PicoTheme.typography.labelMedium.copy(
                                                fontSize = 12.5.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = PVColors.textTertiary,
                                    )
                                }
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (epCount > 1) {
                                    Pill(
                                        name = if (detailEpisodesReversed) "倒序" else "正序",
                                        icon = icons.SwapVert,
                                        compact = true,
                                    ) {
                                        detailEpisodesReversed = !detailEpisodesReversed
                                    }
                                }
                                if (epCount > 0 && l.s.isMediaServer) {
                                    OfflineDownloadStatusOrb(
                                        task = null,
                                        size = 34.dp,
                                        iconSize = 16.dp,
                                        subtle = true,
                                        idleLabel = "离线缓存本季剧集",
                                        onClick = { l.seasonDownloadSheetOpen = true },
                                    )
                                }
                            }
                        } else {
                            Row(
                                Modifier.weight(1f, fill = false)
                                    .clip(CircleShape)
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(0.65.dp, Color.White.copy(alpha = 0.12f), CircleShape)
                                    .padding(horizontal = 4.dp, vertical = 4.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                p.seasons.forEach { season ->
                                    val selected = season.id == p.selectedSeasonId
                                    ObsidianNavTab(
                                        label = season.name,
                                        selected = selected,
                                        fontSizeSp = 13.5f,
                                        horizontalPad = 15.dp,
                                        height = 32.dp,
                                    ) {
                                        l.selectSeason(season.id)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.padding(start = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (epCount > 0) {
                                    PVText(
                                        "共 $epCount 集",
                                        style =
                                            PicoTheme.typography.labelMedium.copy(
                                                fontSize = 12.5.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                        color = PVColors.textTertiary,
                                    )
                                }
                                if (epCount > 1) {
                                    Pill(
                                        name = if (detailEpisodesReversed) "倒序" else "正序",
                                        icon = icons.SwapVert,
                                        compact = true,
                                    ) {
                                        detailEpisodesReversed = !detailEpisodesReversed
                                    }
                                }
                                if (epCount > 0 && l.s.isMediaServer) {
                                    OfflineDownloadStatusOrb(
                                        task = null,
                                        size = 34.dp,
                                        iconSize = 16.dp,
                                        subtle = true,
                                        idleLabel = "离线缓存本季剧集",
                                        onClick = { l.seasonDownloadSheetOpen = true },
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val detailCreators =
                if (detail) p.sections.firstOrNull { it.name == "UP 主" }?.entries.orEmpty()
                else emptyList()
            val hasDetailParts = detail && p.sections.any { it.name == "分 P" && it.entries.isNotEmpty() }

            p.sections.forEachIndexed { idx, sec ->
                if (sec.entries.isNotEmpty() && !(isMovieDetailWithExtras && sec.action == "version")) {
                    val isDetailParts = detail && sec.name == "分 P"
                    val isDetailCreator = detail && sec.name == "UP 主"
                    val hideRedundantSeriesEpisodesHeader =
                        detail && p.seasons.isNotEmpty() && sec.name == "剧集"
                    val hideRedundantPluginFeedHeader =
                        isPluginFeed &&
                            p.sections.size == 1 &&
                            (sec.name == f.node.name || sec.name == "推荐" || sec.name.isBlank())
                    val displaySectionName =
                        when {
                            hideRedundantSeriesEpisodesHeader || hideRedundantPluginFeedHeader -> ""
                            isDetailParts -> "选集"
                            else -> sec.name
                        }

                    val isReversibleEpisodeSection =
                        detail &&
                            sec.entries.size > 1 &&
                            (sec.action == "play" || isDetailParts || sec.name == "正片" || sec.name == "剧集")
                    val showSectionReverseToggle =
                        isReversibleEpisodeSection && !hideRedundantSeriesEpisodesHeader && sec.name != "剧集"

                    if (isDetailCreator && hasDetailParts) {
                        // Already elegantly placed right-aligned on the 选集 header row
                    } else if (isDetailCreator) {
                        item {
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(start = 42.dp, end = 42.dp, top = 16.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                sec.entries.forEach { creator -> CreatorChip(l, creator) }
                            }
                        }
                    } else {
                        if (displaySectionName.isNotEmpty()) {
                            item {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .padding(
                                            start = 42.dp,
                                            end = 42.dp,
                                            top = if ((detail || p.hero != null) && idx == 0) 8.dp else 20.dp,
                                            bottom = 12.dp,
                                        ),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        PVText(
                                            displaySectionName,
                                            style =
                                                PicoTheme.typography.headlineMedium.copy(
                                                    fontSize = 17.5.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                    letterSpacing = (-0.2).sp,
                                                ),
                                        )
                                        if (sec.entries.size > 1) {
                                            PVText(
                                                if (isDetailParts || sec.name == "正片") "共 ${sec.entries.size} 集"
                                                else "${sec.entries.size}",
                                                style =
                                                    PicoTheme.typography.labelMedium.copy(
                                                        fontSize = 12.sp,
                                                        fontFeatureSettings = "tnum",
                                                    ),
                                                color = PVColors.textTertiary,
                                            )
                                        }
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (showSectionReverseToggle) {
                                            Pill(
                                                name = if (detailEpisodesReversed) "倒序" else "正序",
                                                icon = icons.SwapVert,
                                                compact = true,
                                            ) {
                                                detailEpisodesReversed = !detailEpisodesReversed
                                            }
                                        }
                                        if (isDetailParts && detailCreators.isNotEmpty()) {
                                            detailCreators.forEach { creator -> CreatorChip(l, creator) }
                                        }
                                    }
                                }
                            }
                        }

                        val displayEntries =
                            if (isReversibleEpisodeSection && detailEpisodesReversed) sec.entries.asReversed()
                            else sec.entries

                        when {
                            files && l.fileViewMode == FileViewMode.GRID -> {
                                val fileCols = computeFileGridColumns(winW.value)
                                val canOfflineFile = l.s.kind == Kind.SMB || l.s.kind == Kind.DAV
                                entryGrid(
                                    sectionIndex = idx,
                                    sectionName = sec.name,
                                    entries = displayEntries,
                                    columns = fileCols,
                                    spacing = 14.dp,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 32.dp, vertical = 7.dp),
                                ) { entry ->
                                    val fileTask =
                                        if (canOfflineFile && !entry.folder) {
                                            offlineTasks.firstOrNull {
                                                it.sourceId == l.s.id && it.itemId == entry.id
                                            }
                                        } else null
                                    FileGridCard(
                                        e = entry,
                                        modifier = Modifier.weight(1f),
                                        offlineTask = fileTask,
                                        onDownload =
                                            if (canOfflineFile && !entry.folder) {
                                                {
                                                    when (fileTask?.status) {
                                                        null -> l.enqueueFileDownload(entry)
                                                        OfflineStatus.PAUSED,
                                                        OfflineStatus.FAILED -> l.offline.resume(fileTask.taskId)
                                                        else -> l.openOfflineDownloads(fileTask.taskId)
                                                    }
                                                }
                                            } else null,
                                        onClick = { l.open(entry, "play") },
                                    )
                                }
                            }

                            files -> {
                                val slotKeys = buildStableEntrySlotKeys(idx, sec.name, displayEntries)
                                val canOfflineFile = l.s.kind == Kind.SMB || l.s.kind == Kind.DAV
                                itemsIndexed(
                                    items = displayEntries,
                                    key = { index, _ -> slotKeys[index] },
                                ) { fileIdx, e ->
                                    val fileTask =
                                        if (canOfflineFile && !e.folder) {
                                            offlineTasks.firstOrNull {
                                                it.sourceId == l.s.id && it.itemId == e.id
                                            }
                                        } else null
                                    FileListRow(
                                        e = e,
                                        showTopDivider = fileIdx > 0,
                                        offlineTask = fileTask,
                                        onDownload =
                                            if (canOfflineFile && !e.folder) {
                                                {
                                                    when (fileTask?.status) {
                                                        null -> l.enqueueFileDownload(e)
                                                        OfflineStatus.PAUSED,
                                                        OfflineStatus.FAILED -> l.offline.resume(fileTask.taskId)
                                                        else -> l.openOfflineDownloads(fileTask.taskId)
                                                    }
                                                }
                                            } else null,
                                        onClick = { l.open(e, "play") },
                                    )
                                }
                            }

                            isDetailParts -> {
                                val slotKeys = buildStableEntrySlotKeys(idx, sec.name, displayEntries)
                                item(key = "parts_row:$idx:${sec.name}") {
                                    val rowState = f.horizontal.getOrPut(idx) { LazyListState() }
                                    LaunchedEffect(detailEpisodesReversed) {
                                        if (isReversibleEpisodeSection) rowState.scrollToItem(0)
                                    }
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = PaddingValues(horizontal = 42.dp),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                    ) {
                                        itemsIndexed(
                                            items = displayEntries,
                                            key = { index, _ -> slotKeys[index] },
                                        ) { epIdx, entry ->
                                            EpisodeCard(l, entry, epIdx, sec.action)
                                        }
                                    }
                                }
                            }

                            sec.name.isNotEmpty() && !sec.grid -> {
                                val slotKeys = buildStableEntrySlotKeys(idx, sec.name, displayEntries)
                                item(key = "shelf_row:$idx:${sec.name}") {
                                    val rowState = f.horizontal.getOrPut(idx) { LazyListState() }
                                    LaunchedEffect(detailEpisodesReversed) {
                                        if (isReversibleEpisodeSection) rowState.scrollToItem(0)
                                    }
                                    LazyRow(
                                        state = rowState,
                                        contentPadding = PaddingValues(horizontal = 38.dp),
                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    ) {
                                        itemsIndexed(
                                            items = displayEntries,
                                            key = { index, _ -> slotKeys[index] },
                                        ) { _, entry ->
                                            MediaCard(
                                                l,
                                                entry,
                                                sec,
                                                if (sec.action == "version") Modifier
                                                else Modifier.width(if (sec.wide) 292.dp else 184.dp),
                                            )
                                        }
                                    }
                                }
                            }

                            else -> {
                                val isEmbyEpGrid = sec.wide && sec.grid && l.s.isMediaServer
                                val cols =
                                    when {
                                        isEmbyEpGrid ->
                                            when {
                                                winW >= 1650.dp -> 4
                                                winW >= 1080.dp -> 3
                                                winW >= 740.dp -> 2
                                                else -> 1
                                            }
                                        sec.wide ->
                                            when {
                                                winW >= 1650.dp -> 5
                                                winW >= 1120.dp -> 4
                                                winW >= 780.dp -> 3
                                                else -> 2
                                            }
                                        else ->
                                            when {
                                                winW >= 1650.dp -> 7
                                                winW >= 1200.dp -> 6
                                                winW >= 880.dp -> 5
                                                else -> 4
                                            }
                                    }
                                entryGrid(
                                    sectionIndex = idx,
                                    sectionName = sec.name,
                                    entries = displayEntries,
                                    columns = cols,
                                    spacing = 16.dp,
                                    modifier =
                                        Modifier.fillMaxWidth()
                                            .padding(horizontal = 32.dp, vertical = 9.dp)
                                            .let { m -> if (isBiliPgcIndex && l.busy) m.alpha(0.45f) else m },
                                ) { entry ->
                                    MediaCard(l, entry, sec, Modifier.weight(1f))
                                }
                            }
                        }
                    }
                }
            }

            if (detail && !isMovieDetailWithExtras && p.cast.isNotEmpty()) {
                item { CastSectionRow(l.s, p.cast) }
            }

            if (p.next && !l.busy) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 20.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (f.loadingMore) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                CometSpinner(size = 15.dp, strokeWidth = 1.9.dp)
                                PVText(
                                    "正在加载更多…",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                    color = PVColors.textTertiary,
                                )
                            }
                        } else if (f.loadMoreError) {
                            Pill("加载失败 · 轻触重试", icons.Refresh, compact = true) {
                                f.loadMoreError = false
                                l.load(true)
                            }
                        } else {
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            } else if (!p.next && !l.busy && f.number > 1 && p.sections.any { it.entries.isNotEmpty() }) {
                item {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        PVText(
                            "— 已加载全部内容 —",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = PVColors.textMuted,
                        )
                    }
                }
            }

            if (p.hero == null && p.sections.all { it.entries.isEmpty() } && !l.busy && !isPluginGuestLocked && !(l.s.kind == Kind.BILI && f.node.id == "dynamic" && p.profileHeader?.isLoggedIn == false)) {
                item {
                    val hasInlineErr = f.loadError.isNotBlank()
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 84.dp, horizontal = 36.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Glyph(
                            if (hasInlineErr) icons.Info else icons.Movie,
                            color = PVColors.textTertiary,
                            size = 40.dp,
                        )
                        PVText(
                            if (hasInlineErr) f.loadError else "暂无可浏览内容",
                            style = PicoTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                            color = PVColors.textSecondary,
                            maxLines = 3,
                            textAlign = TextAlign.Center,
                        )
                        Pill(
                            name = if (hasInlineErr) "重试" else "重新加载",
                            icon = icons.Refresh,
                            white = hasInlineErr,
                            compact = !hasInlineErr,
                        ) {
                            l.load()
                        }
                    }
                }
            }
        }
        }

        if (l.seasonDownloadSheetOpen && detail && p.seasons.isNotEmpty() && l.s.isMediaServer) {
            val activeSeasonName =
                p.seasons.firstOrNull { it.id == p.selectedSeasonId }?.name
                    ?: p.seasons.first().name
            val seasonEpisodes = p.sections.firstOrNull { it.name == "剧集" }?.entries.orEmpty()
            SeasonOfflineSheet(
                l = l,
                seriesTitle = p.hero?.name.orEmpty(),
                seasonId = p.selectedSeasonId,
                seasonName = activeSeasonName,
                episodes = seasonEpisodes,
                onDismiss = { l.seasonDownloadSheetOpen = false },
            )
        }
    }
}

@Composable
private fun BiliPgcIndexHeaderPill(
    label: String,
    leadingIcon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    highlighted: Boolean = false,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(36.dp)
            .spatialHoverEffectGroup(group)
            .spatialHoverEffect {
                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.03f else 1f)
                }
            }
            .clip(CircleShape)
            .silentClick(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(
                    if (highlighted) PVColors.pillPrimaryBg
                    else Color.White.copy(alpha = 0.09f)
                )
                .border(
                    0.65.dp,
                    if (highlighted) Color.White
                    else Color.White.copy(alpha = 0.16f),
                    CircleShape,
                )
        )
        if (!highlighted) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.13f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
            )
        }
        Row(
            Modifier.padding(horizontal = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            val fg = if (highlighted) PVColors.pillPrimaryFg else PVColors.textPrimary
            leadingIcon?.let { Glyph(it, color = fg, size = 15.dp) }
            PVText(
                label,
                style =
                    PicoTheme.typography.labelLarge.copy(
                        fontSize = 13.sp,
                        fontWeight = if (highlighted) FontWeight.SemiBold else FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                color = fg,
            )
            trailingIcon?.let { Glyph(it, color = fg.copy(alpha = 0.78f), size = 14.dp) }
        }
    }
}

@Composable
private fun BiliPgcIndexFilterPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(34.dp)
            .spatialHoverEffectGroup(group)
            .spatialHoverEffect {
                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.035f else 1f)
                }
            }
            .clip(CircleShape)
            .silentClick(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(
                    if (selected) PVColors.pillPrimaryBg
                    else Color.White.copy(alpha = 0.068f)
                )
                .border(
                    if (selected) 0.dp else 0.55.dp,
                    if (selected) Color.Transparent else Color.White.copy(alpha = 0.11f),
                    CircleShape,
                )
        )
        if (!selected) {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), CircleShape)
            )
        }
        PVText(
            label,
            modifier = Modifier.padding(horizontal = 14.dp),
            style =
                PicoTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = if (selected) PVColors.pillPrimaryFg else Color.White.copy(alpha = 0.84f),
        )
    }
}

@Composable
private fun BiliPgcIndexFilterPanel(
    condition: BiliPgcIndexCondition,
    selection: BiliPgcIndexSelection,
    moreExpanded: Boolean,
    onToggleMore: () -> Unit,
    onSelectOrder: (String) -> Unit,
    onSelectFilter: (field: String, keyword: String) -> Unit,
) {
    val (primaryGroups, extraGroups) =
        remember(condition.filters) { partitionPgcIndexFilterGroups(condition.filters) }
    val activeExtraCount =
        remember(extraGroups, selection.filters) {
            extraGroups.count { g ->
                val v = selection.filters[g.field]
                !v.isNullOrBlank() && v != "-1"
            }
        }
    val visibleGroups =
        if (moreExpanded && extraGroups.isNotEmpty()) primaryGroups + extraGroups
        else primaryGroups

    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (condition.orders.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 34.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(condition.orders, key = { "pgc_order_${it.field}" }) { opt ->
                    BiliPgcIndexFilterPill(
                        label = opt.name,
                        selected = selection.order == opt.field,
                    ) {
                        if (selection.order != opt.field) onSelectOrder(opt.field)
                    }
                }
            }
        }

        visibleGroups.forEach { group ->
            val currentKeyword = selection.filters[group.field]?.takeIf { it.isNotBlank() } ?: "-1"
            LazyRow(
                Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 34.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                items(group.values, key = { "pgc_${group.field}_${it.keyword}" }) { option ->
                    val label = formatPgcIndexOptionLabel(group.name, option)
                    val isSelected = currentKeyword == option.keyword
                    BiliPgcIndexFilterPill(
                        label = label,
                        selected = isSelected,
                    ) {
                        if (!isSelected) onSelectFilter(group.field, option.keyword)
                    }
                }
            }
        }

        if (extraGroups.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 34.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val moreLabel =
                    when {
                        moreExpanded -> "收起更多筛选"
                        activeExtraCount > 0 -> "更多筛选 · 已选 $activeExtraCount"
                        else -> "更多筛选 (${extraGroups.size})"
                    }
                BiliPgcIndexHeaderPill(
                    label = moreLabel,
                    trailingIcon = if (moreExpanded) PVIcons.ChevronUp else PVIcons.ChevronDown,
                    highlighted = !moreExpanded && activeExtraCount > 0,
                    onClick = onToggleMore,
                )
            }
        }

        HairlineHorizontalDivider(Modifier.padding(horizontal = 34.dp, vertical = 2.dp))
    }
}

fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s < 3600) "%02d:%02d".format(s / 60, s % 60)
    else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

@Composable
fun WindowContainerScope.HomePage() {
    val ctx = LocalContext.current
    val density = LocalDensity.current
    val hostView = LocalView.current
    val navigator = LocalSpatialNavigator.current
    val paramsUpdater = LocalWindowContainerParamsUpdater.current
    val l = remember { PureVideoAppStore.getOrCreateLibrary(ctx) }

    DisposableEffect(Unit) {
        CinemaWindowHub.onBrowseWindowMounted()
        onDispose {}
    }

    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u ->
            if (u != null)
                runCatching {
                        ctx.contentResolver.takePersistableUriPermission(
                            u,
                            android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                        )
                        l.add(
                            SourceInstance(
                                Kind.LOCAL,
                                "本地 · " + u.lastPathSegment.orEmpty().substringAfterLast(':'),
                                u.toString(),
                            )
                        )
                    }
                    .onFailure { l.error = "目录授权失败，请重新选择" }
        }
    val local: () -> Unit = {
        l.cancel()
        picker.launch(null)
    }

    val pluginFilePicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                l.scope.launch {
                    val res =
                        withContext(Dispatchers.IO) {
                            runCatching {
                                val bytes =
                                    ctx.contentResolver
                                        .openInputStream(uri)
                                        ?.use { it.readBytes() }
                                        ?: throw Failure("无法读取所选扩展文件")
                                val uriStr = uri.toString()
                                val isZip =
                                    (bytes.size >= 4 &&
                                        bytes[0] == 0x50.toByte() &&
                                        bytes[1] == 0x4B.toByte() &&
                                        bytes[2] == 0x03.toByte() &&
                                        bytes[3] == 0x04.toByte()) ||
                                        uriStr.endsWith(".zip", ignoreCase = true)
                                if (isZip) {
                                    l.importSceneFromZipBytes(bytes, sourceUrl = uriStr)
                                } else {
                                    val raw = String(bytes, Charsets.UTF_8)
                                    val parsedType =
                                        runCatching {
                                            com.google.gson.JsonParser.parseString(raw)
                                                .takeIf { it.isJsonObject }
                                                ?.asJsonObject
                                                ?.get("type")
                                                ?.takeIf { !it.isJsonNull }
                                                ?.asString
                                                ?.trim()
                                                ?.lowercase()
                                        }.getOrNull()
                                    if (parsedType == "director") {
                                        l.importDirectorFromRawJson(raw, sourceUrl = uriStr)
                                    } else {
                                        l.installPluginFromRawText(raw, sourceUrl = uriStr)
                                    }
                                }
                            }
                        }
                    res.onFailure { err ->
                        l.error = (err as? Failure)?.label ?: "导入扩展包失败：${err.message}"
                    }
                }
            }
        }
    val pickPluginFile: () -> Unit = {
        pluginFilePicker.launch(
            arrayOf(
                "application/zip",
                "application/octet-stream",
                "application/json",
                "text/javascript",
                "application/javascript",
                "text/plain",
                "*/*",
            )
        )
    }

    val notifPermLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Graceful handling: never crash when POST_NOTIFICATIONS is denied; foreground service still downloads
        }
    var requestedNotifPerm by remember { mutableStateOf(false) }
    SideEffect {
        l.requestNotificationPermission = {
            if (!requestedNotifPerm) {
                requestedNotifPerm = true
                val granted =
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) ==
                        PackageManager.PERMISSION_GRANTED
                if (!granted) {
                    runCatching { notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        OfflineDownloadManager.pendingDeepLink.collect { link ->
            if (link != null && link.openOfflineDownloads) {
                OfflineDownloadManager.consumeDeepLink()
                l.openOfflineDownloads(link.taskId)
            }
        }
    }

    // Load only once per process so reopening Browse after closing in SHARED_SPACE preserves 100% state with zero network reload.
    // Skip redundant guest Bilibili fetch while First-Launch Spatial Onboarding Portal is active.
    LaunchedEffect(Unit) {
        if (
            !shouldDeferInitialLibraryLoad(l.onboardingPortalMode, l.portalPhase) &&
                PureVideoAppStore.consumeInitialLoad()
        ) {
            l.load()
        }
    }

    val t = l.target
    val isCinemaActive = t != null
    val dualWindowSession = l.activePlaybackUsesSeparateWindow
    val isPlayer = isCinemaActive && !dualWindowSession

    // Dual-window mode: open/reuse independent Cinema window whenever a new target becomes ready
    val browseActivityToken = remember(ctx) { System.identityHashCode(ctx) }
    val openCinemaSeq = CinemaWindowHub.pendingOpenCinemaSeq
    var lastHandledOpenCinemaSeq by remember { mutableIntStateOf(openCinemaSeq) }
    LaunchedEffect(openCinemaSeq, dualWindowSession, t?.key) {
        if (openCinemaSeq != lastHandledOpenCinemaSeq) {
            lastHandledOpenCinemaSeq = openCinemaSeq
            if (dualWindowSession && t != null && CinemaWindowHub.isActiveBrowseToken(browseActivityToken)) {
                CinemaWindowHub.openOrFocusCinemaWindow(ctx, navigator, reason = "browse-target-ready")
            }
        }
    }

    // Dual-window mode: clicking the already-playing video in Browse returns directly to Cinema without resetting progress
    val hideBrowseSeq = CinemaWindowHub.pendingHideBrowseSeq
    var lastHandledHideBrowseSeq by remember { mutableIntStateOf(hideBrowseSeq) }
    LaunchedEffect(hideBrowseSeq, dualWindowSession, t?.key) {
        if (hideBrowseSeq != lastHandledHideBrowseSeq) {
            lastHandledHideBrowseSeq = hideBrowseSeq
            if (dualWindowSession && t != null && CinemaWindowHub.isActiveBrowseToken(browseActivityToken)) {
                CinemaWindowHub.returnToCinemaFromBrowse(ctx, navigator)
            }
        }
    }

    if (BuildConfig.IN_APP_UPDATE_ENABLED) {
        val lifecycleOwner = LocalLifecycleOwner.current
        val updateEligible by l.updateManager.eligible.collectAsState()
        val updateState by l.updateManager.state.collectAsState()
        val updateSkippedVersion by l.updateManager.skippedVersion.collectAsState()
        val updateNotifiedVersion by l.updateManager.notifiedVersion.collectAsState()
        val updateAutoCheckEnabled by l.updateManager.autoCheckEnabled.collectAsState()
        val updateSoundEnabled by l.updateManager.soundEnabled.collectAsState()

        // Schedule silent update check 3s after first entering Browse (only when official open-source release is eligible & enabled)
        LaunchedEffect(isCinemaActive, l.isPortalActive, updateEligible, updateAutoCheckEnabled) {
            if (shouldScheduleSilentUpdateCheck(updateEligible, isCinemaActive || l.isPortalActive, updateAutoCheckEnabled)) {
                l.updateManager.scheduleSilentCheckOnBrowseEntry()
            }
        }

        // Play a single restrained crystalline chime at most once per discovered version (never during playback or when muted)
        LaunchedEffect(
            updateState,
            isCinemaActive,
            l.isPortalActive,
            updateEligible,
            updateSkippedVersion,
            updateNotifiedVersion,
            updateSoundEnabled,
        ) {
            val avail = updateState as? AppUpdateState.Available ?: return@LaunchedEffect
            val ver = avail.release.versionName
            if (
                shouldPlayUpdateDiscoveryChime(
                    isEligible = updateEligible,
                    isPlayer = isCinemaActive || l.isPortalActive,
                    releaseVersion = ver,
                    notifiedVersion = updateNotifiedVersion,
                    skippedVersion = updateSkippedVersion,
                    soundEnabled = updateSoundEnabled,
                )
            ) {
                l.updateManager.markDiscoveryNotified(ver)
                SpatialSoundEngine.play(ctx, SpatialSoundKind.UPDATE_DISCOVERY)
            }
        }

        // Keep live playback guard bound so AppOpsManager / polling watchers never interrupt video playback
        DisposableEffect(l) {
            l.updateManager.bindPlaybackStateProvider { isPureVideoPlaybackActive(l) }
            onDispose {}
        }

        // Auto-resume APK install on focus return (PICO Space OS Multi-Resume side-by-side settings window)
        // and lifecycle transitions (ON_START/ON_RESUME recheck; ON_STOP pauses wait-period watchers).
        val latestIsPlaybackActive by rememberUpdatedState(isPureVideoPlaybackActive(l))
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                l.updateManager.onWindowFocused(isPlayer = latestIsPlaybackActive)
            }
        }
        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        l.updateManager.onActivityStarted(isPlayer = latestIsPlaybackActive)
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        l.updateManager.onActivityResumed(isPlayer = latestIsPlaybackActive)
                    }
                    Lifecycle.Event.ON_STOP -> {
                        l.updateManager.onActivityStopped()
                    }
                    else -> Unit
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
                l.updateManager.onActivityStopped()
            }
        }
    }
    var hasInitializedWindow by remember { mutableStateOf(false) }
    var lastAppliedResize by remember { mutableIntStateOf(0) }
    var wasPlayer by remember { mutableStateOf(false) }
    var appliedResizeLock by remember { mutableStateOf<WindowResizeLockMode?>(null) }
    var lastAppliedCaptionBarType by remember { mutableStateOf<CaptionBarType?>(null) }
    var waitingBrowseWindowSettle by remember { mutableStateOf(false) }
    var actualWindowW by remember { mutableIntStateOf(0) }
    var actualWindowH by remember { mutableIntStateOf(0) }
    val latestActualW by rememberUpdatedState(actualWindowW)
    val latestActualH by rememberUpdatedState(actualWindowH)

    // Synchronously hold Browse content mount for ~35-55ms when exiting Player into a differently sized
    // Browse window so Browse & TopNavBar mount ONCE at their exact native dimensions with zero resize jank.
    val enteringBrowseNeedsResize =
        !isPlayer &&
            wasPlayer &&
            !hasWindowResizeConverged(
                actualWindowW,
                actualWindowH,
                l.browseWidthDp,
                l.browseHeightDp,
            )
    if (enteringBrowseNeedsResize && !waitingBrowseWindowSettle) {
        waitingBrowseWindowSettle = true
    } else if (isPlayer && waitingBrowseWindowSettle) {
        waitingBrowseWindowSettle = false
    }

    suspend fun applyResizeLock(mode: WindowResizeLockMode, reason: String) {
        if (appliedResizeLock == mode) return
        val restriction =
            if (mode == WindowResizeLockMode.UNIFORM) ContainerResizeRestriction.UniformResizable
            else ContainerResizeRestriction.NonUniformResizable
        val res =
            try {
                paramsUpdater.setResizeRestriction(restriction)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (err: Throwable) {
                err
            }
        appliedResizeLock = mode
        android.util.Log.i(
            "PureVideoWindow",
            "ResizeRestriction -> $restriction ($reason, res=$res, isPlayer=$isPlayer, actual=${latestActualW}x${latestActualH}dp)",
        )
    }

    // Resize window smoothly when switching between browse & player, changing video aspect/glow,
    // or picking a size preset — strictly sequencing NonUniformResizable -> resize -> reactive
    // convergence -> UniformResizable so PICO OS 6 transitions cleanly without double-layout stutter!
    LaunchedEffect(isPlayer, l.resize, l.playerVideoAspect, l.playerGlowMarginDp) {
        try {
            val targetSize =
                if (isPlayer) {
                    computeTargetPlayerWindowSize(
                        preferredWidthDp = l.screenWidthDp,
                        videoAspect = l.playerVideoAspect,
                        glowMarginDp = l.playerGlowMarginDp,
                    )
                } else {
                    TargetWindowSize(l.browseWidthDp, l.browseHeightDp)
                }
            val modeSwitched = hasInitializedWindow && (isPlayer != wasPlayer)
            val forcePreset = l.resize != lastAppliedResize
            val shouldApply =
                hasInitializedWindow ||
                    isPlayer ||
                    l.hasSavedBrowseSize ||
                    forcePreset
            hasInitializedWindow = true
            lastAppliedResize = l.resize
            val returningToBrowse = modeSwitched && !isPlayer
            wasPlayer = isPlayer

            // Coalesce rapid initial aspect-ratio transitions in Player so WorldSpace never drops back-to-back RPCs
            if (shouldApply && isPlayer && !modeSwitched && !forcePreset) {
                delay(55L)
            }

            val curW = latestActualW
            val curH = latestActualH
            val plan =
                resolveWindowResizePlan(
                    isPlayer = isPlayer,
                    shouldApply = shouldApply,
                    forcePreset = forcePreset,
                    returningToBrowse = returningToBrowse,
                    actualWidthDp = curW,
                    actualHeightDp = curH,
                    targetWidthDp = targetSize.widthDp,
                    targetHeightDp = targetSize.heightDp,
                    currentLockMode = appliedResizeLock,
                )

            if (plan.shouldResize) {
                if (plan.unlockBeforeResize) {
                    applyResizeLock(WindowResizeLockMode.NON_UNIFORM, "unlock-before-resize")
                    val settleMs =
                        if (returningToBrowse) minOf(plan.unlockSettleDelayMs, 32L)
                        else plan.unlockSettleDelayMs
                    if (settleMs > 0L) {
                        delay(settleMs)
                    }
                }
                val widthPx = with(density) { targetSize.widthDp.dp.roundToPx() }
                val heightPx = with(density) { targetSize.heightDp.dp.roundToPx() }
                l.lastProgrammaticResizeAtMs = android.os.SystemClock.elapsedRealtime()
                l.lastRequestedWindowW = targetSize.widthDp
                l.lastRequestedWindowH = targetSize.heightDp
                android.util.Log.i(
                    "PureVideoWindow",
                    "Resize request: actual=${curW}x${curH}dp -> target=${targetSize.widthDp}x${targetSize.heightDp}dp " +
                        "(${widthPx}x${heightPx}px, isPlayer=$isPlayer, aspect=${"%.2f".format(l.playerVideoAspect)}, " +
                        "force=$forcePreset, modeSwitched=$modeSwitched)",
                )
                runCatching {
                    SpatialContainerUtils.resizeCurrentWindowContainer(ctx, widthPx, heightPx)
                }
                // Wait reactively for PICO OS 6 to deliver the resized bounds (~15-30ms typical)
                // instead of burning a blind 220ms sleep; retry once if WorldSpace dropped/clamped.
                withTimeoutOrNull(220L) {
                    snapshotFlow {
                        hasWindowResizeConverged(
                            actualWindowW,
                            actualWindowH,
                            targetSize.widthDp,
                            targetSize.heightDp,
                        )
                    }.first { it }
                }
                var settledW = actualWindowW
                var settledH = actualWindowH
                if (!hasWindowResizeConverged(settledW, settledH, targetSize.widthDp, targetSize.heightDp)) {
                    android.util.Log.i(
                        "PureVideoWindow",
                        "Resize retry: actual=${settledW}x${settledH}dp vs target=${targetSize.widthDp}x${targetSize.heightDp}dp",
                    )
                    l.lastProgrammaticResizeAtMs = android.os.SystemClock.elapsedRealtime()
                    runCatching {
                        SpatialContainerUtils.resizeCurrentWindowContainer(ctx, widthPx, heightPx)
                    }
                    withTimeoutOrNull(180L) {
                        snapshotFlow {
                            hasWindowResizeConverged(
                                actualWindowW,
                                actualWindowH,
                                targetSize.widthDp,
                                targetSize.heightDp,
                            )
                        }.first { it }
                    }
                    settledW = actualWindowW
                    settledH = actualWindowH
                }
                android.util.Log.i(
                    "PureVideoWindow",
                    "Resize settled: actual=${settledW}x${settledH}dp vs target=${targetSize.widthDp}x${targetSize.heightDp}dp " +
                        "(converged=${hasWindowResizeConverged(settledW, settledH, targetSize.widthDp, targetSize.heightDp)})",
                )
            }

            if (!isPlayer) {
                waitingBrowseWindowSettle = false
            }

            // Always converge to final ResizeRestriction (UniformResizable in Player, NonUniformResizable in Browse)
            applyResizeLock(
                plan.finalLockMode,
                if (plan.shouldResize) "post-resize-settled" else "already-matched",
            )
        } finally {
            if (!isPlayer) {
                waitingBrowseWindowSettle = false
            }
        }
    }

    if (!dualWindowSession) {
        CinemaEnvironmentStageController()
    }

    val portalTransparent = !isPlayer && l.isPortalStageTransparent

    LaunchedEffect(isPlayer, dualWindowSession, portalTransparent) {
        if (!isPlayer) {
            if (!dualWindowSession) {
                l.playerControlsVisible = true
                l.lastDriftRecoverySig = ""
                CinemaEnvironmentState.publishTarget(CinemaEnvTarget.Off)
            }
        }
        runCatching { paramsUpdater.toggleMaterialBackground(!isPlayer && !portalTransparent) }
    }

    LaunchedEffect(isPlayer, l.playerControlsVisible) {
        val targetCaptionBar =
            if (!isPlayer || l.playerControlsVisible) CaptionBarType.Default
            else CaptionBarType.AutomaticHide
        if (lastAppliedCaptionBarType != targetCaptionBar) {
            val res =
                try {
                    paramsUpdater.setCaptionBarType(targetCaptionBar)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (err: Throwable) {
                    err
                }
            lastAppliedCaptionBarType = targetCaptionBar
            android.util.Log.i(
                "PureVideoWindow",
                "CaptionBarType -> $targetCaptionBar (res=$res, isPlayer=$isPlayer, controlsVisible=${l.playerControlsVisible})",
            )
        }
    }

    BackHandler(enabled = !isPlayer) {
        if (l.isPortalActive) {
            val mode = l.onboardingPortalMode ?: OnboardingPortalMode.ADD_SOURCE
            when (resolvePortalBackOrEscOutcome(mode, l.sheet.isNotEmpty() || l.error.isNotEmpty())) {
                PortalDismissOutcome.CLOSE_MODAL -> l.dismissOrPopModal()
                PortalDismissOutcome.DISMISS_FIRST_LAUNCH_TO_GUEST -> l.dismissFirstLaunchOnboarding()
                PortalDismissOutcome.EXIT_ADD_SOURCE_TO_LIBRARY -> l.exitAddSourcePortal()
            }
        } else if (l.seasonDownloadSheetOpen) l.seasonDownloadSheetOpen = false
        else if (l.navOverflowOpen) l.navOverflowOpen = false
        else if (l.sheet != "" || l.error != "") l.dismissOrPopModal()
        else if (l.shelf.frames.size > 1) l.back() else l.modal("切换来源")
    }

    DisposableEffect(isPlayer) {
        if (isPlayer) {
            return@DisposableEffect onDispose {}
        }
        val shortcutToken = Any()
        val scrollGate = RepeatThrottleGate(80L)
        var browseScrollJob: Job? = null
        KeyboardShortcutRegistry.register(
            shortcutToken,
            "Browse",
            scopeId = WINDOW_SCOPE_BROWSE,
        ) { input, textFocused ->
            if (l.isPortalActive) {
                val portalAction =
                    mapPortalShortcut(
                        input = input,
                        isTextInputFocused = textFocused,
                        hasOpenSheetOrError = l.sheet.isNotEmpty() || l.error.isNotEmpty(),
                    )
                if (portalAction == null) {
                    return@register if (input.repeatCount > 0) ShortcutDispatchOutcome.IGNORED_REPEAT
                    else ShortcutDispatchOutcome.PASS_THROUGH
                }
                when (portalAction) {
                    PortalShortcutAction.FocusPrev -> {
                        val next = stepPortalFocusIndex(l.portalFocusedIndex, -1, l.portalItems.size)
                        if (next != l.portalFocusedIndex) {
                            l.setPortalFocusIndex(next)
                            SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                        }
                    }
                    PortalShortcutAction.FocusNext -> {
                        val next = stepPortalFocusIndex(l.portalFocusedIndex, +1, l.portalItems.size)
                        if (next != l.portalFocusedIndex) {
                            l.setPortalFocusIndex(next)
                            SpatialSoundEngine.play(ctx, SpatialSoundKind.PORTAL_FOCUS_TICK)
                        }
                    }
                    PortalShortcutAction.ActivateFocused -> {
                        val item = l.portalItems.getOrNull(l.portalFocusedIndex)
                        if (item != null) {
                            when (val route = resolvePortalCtaAction(item)) {
                                is PortalRouteOutcome.OpenSheet -> l.modal(route.sheetName)
                                PortalRouteOutcome.PickLocalDir -> local()
                                is PortalRouteOutcome.PluginAction -> l.activatePortalPlugin(route.pluginId)
                                else -> Unit
                            }
                        }
                    }
                    PortalShortcutAction.Escape -> {
                        val mode = l.onboardingPortalMode ?: OnboardingPortalMode.ADD_SOURCE
                        when (resolvePortalBackOrEscOutcome(mode, l.sheet.isNotEmpty() || l.error.isNotEmpty())) {
                            PortalDismissOutcome.CLOSE_MODAL -> l.dismissOrPopModal()
                            PortalDismissOutcome.DISMISS_FIRST_LAUNCH_TO_GUEST -> l.dismissFirstLaunchOnboarding()
                            PortalDismissOutcome.EXIT_ADD_SOURCE_TO_LIBRARY -> l.exitAddSourcePortal()
                        }
                    }
                }
                return@register ShortcutDispatchOutcome.CONSUMED
            }
            val f = l.frame
            val p = f.page
            val detail = f.detail != null
            val versions =
                if (detail) p.sections.filter { it.action == "version" }.flatMap { it.entries }
                else emptyList()
            val allNavTabs = buildAllBrowseNavTabs(l.s, l.shelf.nodes)
            val effectiveHero = if (detail) p.hero else (l.activeHomeHero ?: p.hero)
            val effectiveHeroCount =
                if (detail) 0
                else maxOf(l.activeHomeHeroCount, p.heroes.size, if (p.hero != null) 1 else 0)
            val ctx =
                BrowseShortcutContext(
                    isTextInputFocused = textFocused,
                    openSheet = l.sheet,
                    hasErrorDialog = l.error.isNotEmpty(),
                    hasNavOverflowOpen = l.navOverflowOpen,
                    hasSeasonDownloadSheetOpen = l.seasonDownloadSheetOpen,
                    isDetail = detail,
                    hasHero = effectiveHero != null,
                    heroCount = effectiveHeroCount,
                    detailHasSwitchableSeasons = detail && p.seasons.size > 1,
                    detailHasSwitchableVersions = detail && p.seasons.isEmpty() && versions.size > 1,
                    supportsSearch = l.s.caps.search,
                    supportsRefresh = l.s.kind != Kind.OFFLINE,
                    navTabCount = allNavTabs.size,
                    canNavigateBack = l.shelf.frames.size > 1,
                )
            val action = mapBrowseShortcut(input, ctx)
            if (action == null) {
                return@register if (input.repeatCount > 0) ShortcutDispatchOutcome.IGNORED_REPEAT
                else ShortcutDispatchOutcome.PASS_THROUGH
            }
            val nowMs = android.os.SystemClock.elapsedRealtime()
            when (action) {
                BrowseShortcutAction.ScrollUp,
                BrowseShortcutAction.ScrollDown,
                BrowseShortcutAction.PageUp,
                BrowseShortcutAction.PageDown -> {
                    if (!scrollGate.shouldAccept(input.repeatCount, nowMs)) {
                        return@register ShortcutDispatchOutcome.CONSUMED
                    }
                    val viewportH = f.scroll.layoutInfo.viewportSize.height
                    val deltaPx = computeBrowseScrollDeltaPx(action, viewportH)
                    browseScrollJob?.cancel()
                    browseScrollJob =
                        l.scope.launch {
                            runCatching {
                                f.scroll.animateScrollBy(
                                    value = deltaPx,
                                    animationSpec =
                                        composeTween(
                                            durationMillis = if (input.repeatCount > 0) 80 else 180,
                                            easing = FastOutSlowInEasing,
                                        ),
                                )
                            }
                        }
                    Log.i("PureVideoKey", "Browse shortcut: $action deltaPx=${deltaPx.roundToInt()}")
                }
                BrowseShortcutAction.SwitchLeft,
                BrowseShortcutAction.SwitchRight -> {
                    val delta = if (action == BrowseShortcutAction.SwitchRight) +1 else -1
                    if (!detail) {
                        l.stepHomeHeroCarousel?.invoke(delta)
                        Log.i("PureVideoKey", "Browse shortcut: $action heroCarousel delta=$delta")
                    } else if (p.seasons.size > 1) {
                        val curIdx = p.seasons.indexOfFirst { it.id == p.selectedSeasonId }.coerceAtLeast(0)
                        val nextIdx = stepClampedIndex(curIdx, delta, p.seasons.size)
                        if (nextIdx in p.seasons.indices && nextIdx != curIdx) {
                            l.selectSeason(p.seasons[nextIdx].id)
                            Log.i("PureVideoKey", "Browse shortcut: $action season=${p.seasons[nextIdx].name}")
                        }
                    } else if (versions.size > 1) {
                        val curVer = p.hero?.version.orEmpty()
                        val curIdx = versions.indexOfFirst { it.version == curVer }.coerceAtLeast(0)
                        val nextIdx = stepNavTabIndex(curIdx, delta, versions.size)
                        if (nextIdx in versions.indices && nextIdx != curIdx) {
                            l.open(versions[nextIdx], "version")
                            Log.i("PureVideoKey", "Browse shortcut: $action version=${versions[nextIdx].name}")
                        }
                    }
                }
                BrowseShortcutAction.PrevNavTab,
                BrowseShortcutAction.NextNavTab -> {
                    val delta = if (action == BrowseShortcutAction.NextNavTab) +1 else -1
                    val curIdx = if (detail) -1 else allNavTabs.indexOfFirst { it.id == f.node.id }
                    val nextIdx = stepNavTabIndex(curIdx, delta, allNavTabs.size)
                    if (nextIdx in allNavTabs.indices) {
                        l.navOverflowOpen = false
                        val tab = allNavTabs[nextIdx]
                        l.visit(tab, root = true)
                        Log.i("PureVideoKey", "Browse shortcut: $action -> tab=${tab.name} (${tab.id})")
                    }
                }
                BrowseShortcutAction.QuickPlay -> {
                    val targetEntry = if (detail) (p.hero ?: f.detail) else effectiveHero
                    if (targetEntry != null) {
                        Log.i("PureVideoKey", "Browse shortcut: QuickPlay -> ${targetEntry.name}")
                        l.play(targetEntry)
                    }
                }
                BrowseShortcutAction.OpenSearch -> {
                    Log.i("PureVideoKey", "Browse shortcut: OpenSearch")
                    l.modal("搜索")
                }
                BrowseShortcutAction.Refresh -> {
                    Log.i("PureVideoKey", "Browse shortcut: Refresh")
                    l.refresh()
                }
                is BrowseShortcutAction.Escape -> {
                    Log.i("PureVideoKey", "Browse shortcut: Escape -> ${action.step}")
                    when (action.step) {
                        BrowseEscapeStep.CLOSE_SEASON_DOWNLOAD_SHEET -> l.seasonDownloadSheetOpen = false
                        BrowseEscapeStep.CLOSE_NAV_OVERFLOW -> l.navOverflowOpen = false
                        BrowseEscapeStep.CLOSE_DIALOG -> l.dismissOrPopModal()
                        BrowseEscapeStep.NAVIGATE_BACK -> l.back()
                    }
                }
            }
            ShortcutDispatchOutcome.CONSUMED
        }
        onDispose {
            browseScrollJob?.cancel()
            KeyboardShortcutRegistry.unregister(shortcutToken, scopeId = WINDOW_SCOPE_BROWSE)
        }
    }

    // Keep windowConstraints 100% static across Browse <-> Player so PICO OS 6 never fires
    // an asynchronous BOUNDARY_CHANGED that overwrites programmatic resizes!
    CompositionLocalProvider(LocalWindowShortcutScope provides WINDOW_SCOPE_BROWSE) {
    BoxWithConstraints(
        Modifier.windowConstraints(
                minWidth = 480.dp,
                maxWidth = 2700.dp,
                minHeight = 320.dp,
                maxHeight = 1800.dp,
            )
            .fillMaxSize()
            .let { if (!isPlayer && !portalTransparent) it.obsidianWindow(32.dp) else it }
    ) {
        actualWindowW = maxWidth.value.roundToInt()
        actualWindowH = maxHeight.value.roundToInt()
        // Persist free corner-drag resizing of the main Browse window across app restarts & player round-trips
        if (!isPlayer) {
            val bw = maxWidth
            val bh = maxHeight
            LaunchedEffect(bw, bh) {
                delay(380L)
                l.noteUserDraggedBrowseWindow(bw.value.roundToInt(), bh.value.roundToInt())
            }
        }
        val discovery = if (!isPlayer && isPortalVisibleInTree(l.portalPhase)) {
            // l.sources mirrors the Vault and includes changes made since startup.
            remember(l, l.onboardingPortalMode) { LanDiscoverySession(l.sources.toList()) }
        } else null
        val libraryFadingOutToPortal = l.portalPhase == PortalTransitionPhase.ENTERING_FROM_LIB
        val showLibraryContent = !isPlayer && !waitingBrowseWindowSettle && !portalTransparent
        val browseRevealAlpha by
            androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (showLibraryContent && !libraryFadingOutToPortal) 1f else 0f,
                animationSpec =
                    composeTween(
                        durationMillis =
                            if (libraryFadingOutToPortal) PORTAL_LIBRARY_FADE_OUT_MS.toInt()
                            else PORTAL_LIBRARY_REVEAL_MS.toInt(),
                        easing = FastOutSlowInEasing,
                    ),
                label = "browseRevealAlpha",
            )
        if (!isPlayer) {
            if (showLibraryContent) {
                TopNavBar(l, local, revealProgress = browseRevealAlpha)
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = browseRevealAlpha }) {
                    key(l.frame) { Browse(l) }
                }
                if (l.navOverflowOpen) {
                    Box(
                        Modifier.fillMaxSize()
                            .silentClick("关闭更多媒体库") { l.navOverflowOpen = false }
                    )
                }
            }
            val portalMode = l.onboardingPortalMode
            if (discovery != null && portalMode != null) {
                val portalScope = rememberCoroutineScope()
                LaunchedEffect(l.sheet) {
                    if (l.sheet.isEmpty()) discovery.prefill = null
                }
                SpatialOnboardingPortal(
                    discovery = discovery,
                    onDiscover = { server ->
                        if (server == null) l.modal(LAN_PICKER)
                        else portalScope.launch { discovery.connect(l, server) }
                    },
                    mode = portalMode,
                    items = l.portalItems,
                    focusedIndex = l.portalFocusedIndex,
                    receded = l.sheet.isNotEmpty() || l.error.isNotEmpty(),
                    exiting = l.portalPhase == PortalTransitionPhase.EXITING_TO_LIB,
                    onFocusIndexChange = { idx -> l.setPortalFocusIndex(idx) },
                    onActivateItem = { item ->
                        if (l.portalPhase != PortalTransitionPhase.PORTAL_ACTIVE) return@SpatialOnboardingPortal
                        when (val route = resolvePortalCtaAction(item)) {
                            is PortalRouteOutcome.OpenSheet -> l.modal(route.sheetName)
                            PortalRouteOutcome.PickLocalDir -> local()
                            is PortalRouteOutcome.PluginAction -> l.activatePortalPlugin(route.pluginId)
                            else -> Unit
                        }
                    },
                    onFooterAction = {
                        if (l.portalPhase != PortalTransitionPhase.PORTAL_ACTIVE) return@SpatialOnboardingPortal
                        when (portalMode) {
                            OnboardingPortalMode.FIRST_LAUNCH -> l.dismissFirstLaunchOnboarding()
                            OnboardingPortalMode.ADD_SOURCE -> l.exitAddSourcePortal()
                        }
                    },
                )
            }
        } else {
            key(t) { Cinema(l, t) }
        }

        val showingBrowseSkeleton =
            !isPlayer &&
                !portalTransparent &&
                l.sheet.isEmpty() &&
                l.frame.page.hero == null &&
                l.frame.page.sections.all { it.entries.isEmpty() }
        if (l.busy && !showingBrowseSkeleton && !portalTransparent) {
            ObsidianBufferingCapsule(
                frosted = false,
                modifier = Modifier.align(Alignment.Center),
            )
        }

        if (l.sheet != "" || l.error != "") Dialogs(l, local, discovery, pickPluginFile)
    }
    }
}

internal fun LazyListScope.entryGrid(
    sectionIndex: Int,
    sectionName: String,
    entries: List<Entry>,
    columns: Int,
    spacing: Dp,
    modifier: Modifier = Modifier.fillMaxWidth(),
    card: @Composable RowScope.(Entry) -> Unit,
) {
    val safeCols = columns.coerceAtLeast(1)
    val keys = buildStableEntrySlotKeys(sectionIndex, sectionName, entries)
    items(
        count = (entries.size + safeCols - 1) / safeCols,
        key = { row ->
            val start = row * safeCols
            buildStableEntryRowKey(
                sectionIndex,
                sectionName,
                keys.subList(start, minOf(start + safeCols, keys.size)),
            )
        },
    ) { row ->
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(spacing)) {
            val start = row * safeCols
            repeat(safeCols) { column ->
                val index = start + column
                if (index < entries.size) {
                    key(keys[index]) { card(entries[index]) }
                } else {
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

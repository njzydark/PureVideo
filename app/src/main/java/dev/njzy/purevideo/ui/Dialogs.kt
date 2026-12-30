package dev.njzy.purevideo.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Switch
import com.pico.spatial.ui.design.SwitchDefaults
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.BuildConfig
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.offline.OfflineStatus
import dev.njzy.purevideo.core.source.*
import kotlinx.coroutines.*

@Composable
fun Field(
    label: String,
    value: String,
    secret: Boolean = false,
    imeAction: ImeAction = ImeAction.Default,
    onImeAction: (() -> Unit)? = null,
    autoFocus: Boolean = false,
    change: (String) -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val focusToken = remember { Any() }
    val shortcutScopeId = LocalWindowShortcutScope.current
    val focusRequester = remember { FocusRequester() }
    DisposableEffect(focusToken, shortcutScopeId) {
        onDispose { KeyboardShortcutRegistry.setTextInputFocused(focusToken, false, scopeId = shortcutScopeId) }
    }
    LaunchedEffect(autoFocus) {
        if (autoFocus) {
            delay(60L)
            runCatching { focusRequester.requestFocus() }
        }
    }
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .spatialHoverEffectGroup(group),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.75.dp, Color.White.copy(alpha = 0.12f), shape)
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.28f), shape)
        )
        BasicTextField(
            value = value,
            onValueChange = change,
            modifier =
                Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .focusRequester(focusRequester)
                    .onFocusChanged { focusState ->
                        KeyboardShortcutRegistry.setTextInputFocused(
                            focusToken,
                            focusState.isFocused,
                            scopeId = shortcutScopeId,
                        )
                    },
            singleLine = true,
            textStyle = TextStyle(color = PVColors.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium),
            cursorBrush = SolidColor(PVColors.accent),
            keyboardOptions = KeyboardOptions(imeAction = imeAction),
            keyboardActions =
                KeyboardActions(
                    onSearch = { onImeAction?.invoke() },
                    onGo = { onImeAction?.invoke() },
                    onDone = { onImeAction?.invoke() },
                ),
            visualTransformation =
                if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            decorationBox = { inner ->
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 15.dp, vertical = 13.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (value.isEmpty()) {
                        PVText(
                            label,
                            style = PicoTheme.typography.bodyLarge.copy(fontSize = 14.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                    inner()
                }
            },
        )
    }
}

/**
 * Single-layer neutral smoked-glass quick action tile for the 2×2 Settings → Tools grid.
 * Strictly places `.spatialHoverEffect` before `.clip`/`.background`/`.border`, maintains
 * >= 58 dp height for comfortable eye-gaze targeting, and uses zero nested `backgroundMaterial`.
 */
@Composable
private fun SettingsQuickActionTile(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val cardShape = RoundedCornerShape(16.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        modifier
            .heightIn(min = 58.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(title, onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.025f else 1f)
                }
            }
            .clip(cardShape)
            .background(Color.White.copy(alpha = 0.065f))
            .border(BorderStroke(0.75.dp, PVColors.borderHairline), cardShape),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(cardShape)
                .background(Color.White.copy(alpha = 0.11f))
                .border(BorderStroke(0.75.dp, Color.White.copy(alpha = 0.28f)), cardShape)
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Box(
                Modifier.size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(icon, color = PVColors.textPrimary.copy(alpha = 0.90f), size = 18.dp)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                PVText(
                    title,
                    style =
                        PicoTheme.typography.titleSmall.copy(
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    color = PVColors.textPrimary,
                    maxLines = 1,
                )
                PVText(
                    subtitle,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textTertiary,
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * Unified Dark Obsidian Sheet Row:
 * Zero nested grey boxes — frameless clean rows separated by 0.5dp hairlines,
 * restrained Color.White.copy(0.12f) selected tint, and hover-only soft highlight.
 */
@Composable
private fun SheetRowItem(
    title: String,
    subtitle: String? = null,
    icon: ImageVector? = null,
    selected: Boolean = false,
    showTopDivider: Boolean = false,
    onClick: () -> Unit,
) {
    val rowShape = RoundedCornerShape(12.dp)
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Column(Modifier.fillMaxWidth()) {
        if (showTopDivider) {
            HairlineHorizontalDivider(Modifier.padding(horizontal = 10.dp, vertical = 2.dp))
        }
        Box(
            Modifier.fillMaxWidth()
                .spatialHoverEffectGroup(group)
                .clip(rowShape)
                .silentClick(title, onClick)
        ) {
            if (selected) {
                Box(
                    Modifier.matchParentSize()
                        .clip(rowShape)
                        .background(Color.White.copy(alpha = 0.12f))
                )
            } else {
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(rowShape)
                        .background(Color.White.copy(alpha = 0.09f))
                )
            }
            Row(
                Modifier.fillMaxWidth()
                    .padding(
                        horizontal = if (icon != null) 12.dp else 8.dp,
                        vertical = if (icon != null) 11.dp else 9.dp,
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(13.dp),
            ) {
                if (icon != null) {
                    Box(
                        Modifier.size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(
                            icon,
                            color = if (selected) Color.White else PVColors.textSecondary,
                            size = 18.dp,
                        )
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    PVText(
                        title,
                        style =
                            PicoTheme.typography.titleSmall.copy(
                                fontSize = if (icon != null) 15.sp else 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color = if (selected) Color.White else PVColors.textPrimary.copy(alpha = 0.94f),
                        maxLines = 2,
                    )
                    if (!subtitle.isNullOrBlank()) {
                        PVText(
                            subtitle,
                            style = PicoTheme.typography.bodySmall.copy(fontSize = if (icon != null) 12.5.sp else 12.sp),
                            color = if (icon != null) Color.White.copy(alpha = 0.62f) else PVColors.textTertiary,
                            maxLines = 2,
                        )
                    }
                }
                if (selected) {
                    Glyph(icons.Check, color = Color.White, size = 18.dp)
                } else {
                    Glyph(icons.KeyboardArrowRight, color = PVColors.textMuted, size = 18.dp)
                }
            }
        }
    }
}

internal fun loginQrImage(url: String): ImageBitmap {
    val bits = MultiFormatWriter().encode(url, BarcodeFormat.QR_CODE, 320, 320)
    return Bitmap.createBitmap(
            IntArray(320 * 320) {
                if (bits[it % 320, it / 320]) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            },
            320,
            320,
            Bitmap.Config.ARGB_8888,
        )
        .asImageBitmap()
}

@Composable
fun Qr(l: Library) {
    var image by remember { mutableStateOf<ImageBitmap?>(null) }
    var status by remember { mutableStateOf("正在申请二维码…") }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        try {
            val j = withContext(Dispatchers.IO) { qr() }
            image = loginQrImage(j.getString("url"))
            status = "请使用哔哩哔哩 App 扫码登录"
            repeat(70) {
                delay(2500)
                val (code, source) = withContext(Dispatchers.IO) { poll(j.getString("qrcode_key")) }
                if (source != null) {
                    l.add(source)
                    return@LaunchedEffect
                }
                if (code == 86090) status = "已扫描，请在手机上确认登录"
                if (code == 86038) {
                    status = "二维码已失效，请刷新"
                    image = null
                    return@LaunchedEffect
                }
            }
            status = "二维码已过期"
            image = null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "登录申请失败，请重试"
            image = null
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        image?.let {
            Box(
                Modifier.clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFFF6F7FA))
                    .padding(12.dp)
            ) {
                Image(it, "登录二维码", Modifier.size(236.dp))
            }
        }
        PVText(
            status,
            style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.Medium),
            color = PVColors.textSecondary,
        )
        Pill("刷新二维码", icons.Refresh, compact = true) {
            image = null
            attempt++
        }
    }
}

@Composable
internal fun Dialogs(
    l: Library,
    local: () -> Unit,
    discovery: LanDiscoverySession? = null,
    pickPluginFile: () -> Unit = {},
) {
    val what = l.sheet
    val clip = LocalClipboardManager.current
    val offlineTasks by l.offline.tasks.collectAsState()
    val completedOfflineCount =
        remember(offlineTasks) { offlineTasks.count { it.status == OfflineStatus.COMPLETED } }
    val activeOfflineCount =
        remember(offlineTasks) {
            offlineTasks.count {
                it.status == OfflineStatus.DOWNLOADING || it.status == OfflineStatus.QUEUED
            }
        }
    ObsidianSheet(
        title = what.ifBlank { "无法加载" },
        onDismissRequest = { l.cancel() },
        width =
            when (what) {
                "检查更新" -> 512.dp
                "媒体库管理" -> 520.dp
                "银幕快捷手势" -> 488.dp
                else -> 468.dp
            },
        onBack = if (l.canPopModal) ({ l.popModal() }) else null,
        headerContent =
            if (what == "设置") {
                {
                    ObsidianSegmentedControl(
                        options = listOf("常用", "设置"),
                        selectedIndex = l.settingsTab.coerceIn(0, 1),
                        onSelect = { idx -> l.settingsTab = idx },
                        modifier = Modifier.width(216.dp).align(Alignment.Center),
                    )
                }
            } else {
                null
            },
    ) {
        val sheetScrollState = rememberScrollState()
        LaunchedEffect(what) { sheetScrollState.scrollTo(0) }
        if (what == "银幕快捷手势") {
            SpatialScreenGesturesSettingsContent(l)
        } else {
        Column(
            Modifier.fillMaxWidth()
                .heightIn(max = 620.dp)
                .verticalScroll(sheetScrollState),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (l.error != "") {
                if (what.isBlank()) {
                    // Single-layer clean spatial error card — zero nested inner grey box
                    Column(
                        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                    ) {
                        PVText(
                            l.error,
                            style =
                                PicoTheme.typography.bodyLarge.copy(
                                    fontSize = 15.sp,
                                    lineHeight = 22.sp,
                                    fontWeight = FontWeight.Normal,
                                ),
                            color = PVColors.textSecondary,
                            maxLines = 4,
                        )
                        if (l.s.kind != Kind.OFFLINE && completedOfflineCount > 0) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Pill(
                                    "前往离线缓存（已缓存 $completedOfflineCount 部）",
                                    PVIcons.BrandOffline,
                                    white = true,
                                    compact = true,
                                ) {
                                    l.openOfflineDownloads()
                                }
                            }
                        }
                        val showPluginAuthCta =
                            l.s.isPlugin && isPluginAuthRequiredError(l.error)
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Pill("切换来源", icons.List) { l.modal("切换来源") }
                            if (showPluginAuthCta) {
                                val reloginLabel = if (l.s.user.isNotBlank()) "重新授权" else "扫码登录"
                                val reloginIcon = if (l.s.user.isNotBlank()) icons.Refresh else icons.QrCode
                                Pill(reloginLabel, reloginIcon, white = true) {
                                    l.error = ""
                                    l.retry = null
                                    l.openPluginAuth(l.s)
                                }
                            }
                            l.retry?.let {
                                Pill(
                                    "重试",
                                    icons.Refresh,
                                    white = !showPluginAuthCta && !(l.s.kind != Kind.OFFLINE && completedOfflineCount > 0),
                                    go = it,
                                )
                            }
                        }
                    }
                } else {
                    // Inline form error banner — clean frameless row without double-bordered inner box
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Glyph(icons.Info, color = PVColors.gold, size = 18.dp)
                        PVText(
                            l.error,
                            style =
                                PicoTheme.typography.bodyMediumMultiline.copy(
                                    fontSize = 13.5.sp,
                                    lineHeight = 19.sp,
                                ),
                            color = PVColors.gold.copy(alpha = 0.94f),
                            maxLines = 3,
                        )
                    }
                }
            }

            key(what) {
                var name by remember { mutableStateOf("") }
                var input by remember { mutableStateOf("") }
                var user by remember { mutableStateOf("") }
                var pw by remember { mutableStateOf("") }
                var token by remember { mutableStateOf("") }
                var root by remember { mutableStateOf("") }

                when (what) {
                    LAN_PICKER -> if (discovery != null) {
                        val scope = rememberCoroutineScope()
                        DiscoveryPicker(discovery) { server ->
                            scope.launch { discovery.connect(l, server) }
                        }
                    }
                    "切换来源" -> {
                        Column(Modifier.fillMaxWidth()) {
                            l.sources.forEachIndexed { idx, s ->
                                val pluginManifest =
                                    if (s.isPlugin) l.plugins.getInstalled(s.pluginId.orEmpty())?.manifest
                                    else null
                                val icon =
                                    when (s.kind) {
                                        Kind.BILI -> PVIcons.BrandBilibili
                                        Kind.OFFLINE -> PVIcons.BrandOffline
                                        Kind.EMBY -> PVIcons.BrandEmby
                                        Kind.JELLYFIN -> PVIcons.BrandJellyfin
                                        Kind.DAV -> PVIcons.BrandWebDav
                                        Kind.SMB -> PVIcons.SmbServer
                                        Kind.PLUGIN -> PVIcons.resolvePluginIcon(pluginManifest?.icon)
                                        else -> icons.Folder
                                    }
                                val rowTitle =
                                    if (s.kind == Kind.BILI) "B 站" else s.name
                                val sub =
                                    when (s.kind) {
                                        Kind.BILI ->
                                            if (s.id == "public") "游客推荐"
                                            else {
                                                val uname = s.name.removePrefix("B 站 · ").trim()
                                                if (uname.isNotBlank() && uname != "B 站") "已登录 · $uname"
                                                else "已登录账号"
                                            }
                                        Kind.OFFLINE ->
                                            when {
                                                activeOfflineCount > 0 && completedOfflineCount > 0 ->
                                                    "已缓存 $completedOfflineCount 部 · $activeOfflineCount 项下载中"
                                                activeOfflineCount > 0 -> "$activeOfflineCount 项下载任务进行中"
                                                completedOfflineCount > 0 -> "已缓存 $completedOfflineCount 部 · 无网即播"
                                                else -> "无网零流量观看本机已缓存影片"
                                            }
                                        Kind.EMBY ->
                                            if (s.resolvedIdentityMode != ClientIdentityMode.DEFAULT) {
                                                "Emby · ${s.root} · ${s.identitySummaryLabel()}"
                                            } else {
                                                "Emby · ${s.root}"
                                            }
                                        Kind.JELLYFIN ->
                                            if (s.resolvedIdentityMode != ClientIdentityMode.DEFAULT) {
                                                "Jellyfin · ${s.root} · ${s.identitySummaryLabel()}"
                                            } else {
                                                "Jellyfin · ${s.root}"
                                            }
                                        Kind.DAV -> s.root
                                        Kind.SMB -> "SMB · ${s.root}"
                                        Kind.PLUGIN ->
                                            buildString {
                                                append("JS 插件")
                                                pluginManifest?.version?.takeIf { it.isNotBlank() }?.let { append(" · v$it") }
                                                if (s.user.isNotBlank()) append(" · ${s.user}")
                                                else if (s.accountScope == "guest") append(" · 游客")
                                            }
                                        else -> "本机授权目录"
                                    }
                                SheetRowItem(
                                    title = rowTitle,
                                    subtitle = sub,
                                    icon = icon,
                                    selected = s == l.s,
                                    showTopDivider = idx > 0,
                                ) {
                                    l.choose(s)
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        HairlineHorizontalDivider()
                        Spacer(Modifier.height(2.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        ) {
                            Pill("插件管理", PVIcons.BrandPlugin, compact = true) {
                                l.pushModal("插件管理")
                            }
                            Pill("添加新来源", icons.Add, compact = true) {
                                l.openAddSourcePortal()
                            }
                        }
                    }

                    "扫码登录" -> Qr(l)

                    "插件管理" -> PluginManagerSheetContent(l = l, onPickLocalFile = pickPluginFile)

                    "插件登录" -> PluginAuthSheetContent(l = l)

                    "检查更新" -> if (BuildConfig.IN_APP_UPDATE_ENABLED) UpdateDetailsSheetContent(l)

                    "设置" -> {
                        val ctx = LocalContext.current
                        val versionName =
                            remember(ctx) {
                                runCatching {
                                        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
                                    }
                                    .getOrNull()
                                    ?.takeIf { it.isNotBlank() }
                                    ?: DEFAULT_PUREVIDEO_VERSION
                            }
                        val activeTab = l.settingsTab.coerceIn(0, 1)

                        if (activeTab == 0) {
                            // Tab 0: 常用（高频操作，2×2 快捷操作卡 + 媒体来源）
                            ObsidianSectionHeader("快捷操作")
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SettingsQuickActionTile(
                                        title = "刷新页面",
                                        subtitle = "刷新当前内容",
                                        icon = icons.Refresh,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        l.cancel()
                                        l.refresh()
                                    }
                                    SettingsQuickActionTile(
                                        title = "本机目录",
                                        subtitle = "选择并打开文件夹",
                                        icon = icons.Folder,
                                        modifier = Modifier.weight(1f),
                                        onClick = local,
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    SettingsQuickActionTile(
                                        title = "网络链接",
                                        subtitle = "网址或 B 站 BV 号",
                                        icon = icons.Link,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        l.pushModal("打开链接")
                                    }
                                    SettingsQuickActionTile(
                                        title = "观看历史",
                                        subtitle = "查看播放记录",
                                        icon = icons.PlayCircle,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        l.pushModal("观看历史")
                                    }
                                }
                            }
                            if (l.s.kind == Kind.BILI && l.s.id == "public") {
                                SheetRowItem(
                                    "哔哩哔哩扫码登录",
                                    "同步账号画质权限与弹幕体验",
                                    icons.QrCode,
                                    showTopDivider = true,
                                ) {
                                    l.pushModal("扫码登录")
                                }
                            }

                            Spacer(Modifier.height(2.dp))
                            HairlineHorizontalDivider()
                            ObsidianSectionHeader("媒体来源")
                            Column(Modifier.fillMaxWidth()) {
                                SheetRowItem(
                                    "添加来源",
                                    "连接在线插件、Emby、Jellyfin、SMB、WebDAV 或本机目录",
                                    icons.Add,
                                ) {
                                    l.openAddSourcePortal()
                                }
                                SheetRowItem(
                                    "插件管理",
                                    if (l.installedPlugins.isEmpty()) "动态安装与热更新 JS 片源插件"
                                    else "已安装 ${l.installedPlugins.size} 个插件 · 权限与热更新管理",
                                    PVIcons.BrandPlugin,
                                    showTopDivider = true,
                                ) {
                                    l.pushModal("插件管理")
                                }
                                if (l.s.isPlugin) {
                                    val pm = l.plugins.getInstalled(l.s.pluginId.orEmpty())?.manifest
                                    if (pm?.capabilities?.auth == true) {
                                        SheetRowItem(
                                            "账号登录与同步",
                                            if (l.s.user.isNotBlank()) "已登录 · ${l.s.user}（管理或退出）"
                                            else "登录 ${l.s.name} 解锁历史、订阅与跨设备进度同步",
                                            icons.Person,
                                            showTopDivider = true,
                                        ) {
                                            l.openPluginAuth(l.s)
                                        }
                                    }
                                }
                                if (l.s.isMediaServer) {
                                    val viewPref = l.shelf.embyViewsPref
                                    val hiddenCount = viewPref.hiddenIds.size
                                    val viewSubtitle =
                                        when {
                                            hiddenCount > 0 ->
                                                "自定义 ${l.s.name} 顶栏与首页菜单 · 已隐藏 $hiddenCount 个"
                                            !viewPref.isDefault ->
                                                "自定义 ${l.s.name} 顶栏与首页菜单 · 已自定义顺序"
                                            else ->
                                                "自定义 ${l.s.name} 顶栏与首页菜单顺序、显示或隐藏"
                                        }
                                    SheetRowItem(
                                        "媒体库顺序与显示",
                                        viewSubtitle,
                                        PVIcons.Sliders,
                                        showTopDivider = true,
                                    ) {
                                        l.pushModal("媒体库管理")
                                    }
                                    SheetRowItem(
                                        "编辑当前来源",
                                        "修改 ${l.s.name} 地址、凭据或客户端标识（${l.s.identitySummaryLabel()}）",
                                        icons.Edit,
                                        showTopDivider = true,
                                    ) {
                                        l.pushModal("编辑来源")
                                    }
                                }
                                if (l.s != l.guest && l.s != l.offlineSource) {
                                    SheetRowItem(
                                        "移除当前来源",
                                        "移除 ${l.s.name} 及其加密凭据",
                                        icons.Delete,
                                        showTopDivider = true,
                                    ) {
                                        l.pushModal("移除来源")
                                    }
                                }
                            }
                        } else {
                            // Tab 1: 设置（低频系统配置，层次清晰）
                            ObsidianSectionHeader("播放体验")
                            Column(
                                Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                SettingToggleRow(
                                    title = "独立影院窗口",
                                    subtitle = "开播进入独立影院窗，播放中可随时唤出片库切流不中断",
                                    checked = l.separateCinemaWindow,
                                ) { enabled ->
                                    l.updateSeparateCinemaWindow(enabled)
                                }
                                AnimatedVisibility(
                                    visible = l.separateCinemaWindow,
                                    enter =
                                        expandVertically(
                                            animationSpec =
                                                composeTween(
                                                    durationMillis = 200,
                                                    easing = FastOutSlowInEasing,
                                                )
                                        ) + fadeIn(composeTween(durationMillis = 180)),
                                    exit =
                                        shrinkVertically(
                                            animationSpec =
                                                composeTween(
                                                    durationMillis = 180,
                                                    easing = FastOutSlowInEasing,
                                                )
                                        ) + fadeOut(composeTween(durationMillis = 140)),
                                ) {
                                    val placementOptions =
                                        remember {
                                            BrowsePlacementPreference.selectableOptions.map { pref ->
                                                ObsidianDropdownOption(
                                                    value = pref,
                                                    triggerLabel = pref.label,
                                                    menuLabel = pref.menuLabel,
                                                )
                                            }
                                        }
                                    ObsidianDropdownRow(
                                        title = "片库唤出位置",
                                        subtitle = "播放中展开片库时的默认出现方位",
                                        options = placementOptions,
                                        selectedValue = l.browseWindowPlacement,
                                        onSelect = { l.updateBrowseWindowPlacement(it) },
                                        menuWidth = 184.dp,
                                    )
                                }
                                SettingToggleRow(
                                    title = "摘下头显自动暂停",
                                    subtitle = "仅在取下头显或息屏时自动暂停，透视打开其他应用不中断",
                                    checked = l.autoPauseOnDoff,
                                ) { enabled ->
                                    l.updateAutoPauseOnDoff(enabled)
                                }
                                SettingToggleRow(
                                    title = "实时 2D 转 3D（实验）",
                                    subtitle = "调用系统原生能力 · 开启后在播放页「银幕」面板切换与调节",
                                    checked = l.aiStereoFeatureEnabled,
                                ) { enabled ->
                                    l.updateAiStereoFeatureEnabled(enabled)
                                }
                                SheetRowItem(
                                    title = "银幕快捷手势",
                                    subtitle =
                                        formatGestureSettingsSummary(
                                            hudPosition = l.gestureHudPosition,
                                            doubleTapPlayPause = l.gestureDoubleTapPlayPause,
                                            longPressSpeed = l.gestureLongPressSpeed,
                                            horizontalScrub = l.gestureHorizontalScrub,
                                        ),
                                    showTopDivider = true,
                                ) {
                                    l.pushModal("银幕快捷手势")
                                }
                            }

                            HairlineHorizontalDivider()
                            ObsidianSectionHeader("主窗口尺寸预设")
                            val presets = listOf(1120, 1280, 1536)
                            val savedW = l.browseWidthDp
                            val savedH = l.browseHeightDp
                            val matchedBrowseIdx =
                                presets.indexOfFirst { kotlin.math.abs(it - savedW) <= 16 }
                            ObsidianSegmentedControl(
                                options = listOf("紧凑 1120", "标准 1280", "宽幅 1536"),
                                selectedIndex = matchedBrowseIdx,
                                onSelect = { idx ->
                                    l.setBrowseWindowPreset(presets[idx])
                                    l.cancel()
                                },
                            )
                            PVText(
                                if (matchedBrowseIdx >= 0) "当前 ${savedW}×${savedH} dp · 自由拖拽自动记忆，重启自动恢复"
                                else "已记忆自定义主窗口 ${savedW}×${savedH} dp · 重启自动恢复",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                                color = PVColors.textTertiary,
                                maxLines = 1,
                            )

                            if (BuildConfig.IN_APP_UPDATE_ENABLED) {
                                val updateEligible by l.updateManager.eligible.collectAsState()
                                val updateState by l.updateManager.state.collectAsState()
                                val autoCheckEnabled by l.updateManager.autoCheckEnabled.collectAsState()
                                val soundEnabled by l.updateManager.soundEnabled.collectAsState()
                                if (updateEligible) {
                                    LaunchedEffect(updateState) {
                                        if (updateState is dev.njzy.purevideo.core.update.AppUpdateState.NeedInstallPermission) {
                                            l.updateManager.syncInstallPermissionState(
                                                isPlayer = isPureVideoPlaybackActive(l),
                                            )
                                        }
                                    }
                                    HairlineHorizontalDivider()
                                    ObsidianSectionHeader("软件更新")
                                    Column(
                                        Modifier.fillMaxWidth(),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        SheetRowItem(
                                            title = "检查更新",
                                            subtitle = resolveUpdateSettingsSubtitle(updateState, versionName),
                                            onClick = {
                                                l.updateManager.clearNotice()
                                                l.updateManager.syncInstallPermissionState(
                                                    isPlayer = isPureVideoPlaybackActive(l),
                                                )
                                                l.pushModal("检查更新")
                                                if (
                                                    updateState is dev.njzy.purevideo.core.update.AppUpdateState.Idle ||
                                                        updateState is dev.njzy.purevideo.core.update.AppUpdateState.UpToDate ||
                                                        updateState is dev.njzy.purevideo.core.update.AppUpdateState.Error
                                                ) {
                                                    l.updateManager.checkForUpdate(manual = true)
                                                }
                                            },
                                        )
                                        SettingToggleRow(
                                            title = "自动检查更新",
                                            subtitle = "进入片库后静默检测新版本",
                                            checked = autoCheckEnabled,
                                            onCheckedChange = { l.updateManager.setAutoCheckEnabled(it) },
                                        )
                                        SettingToggleRow(
                                            title = "新版本提示音",
                                            subtitle = "首次发现新版本时轻响提示",
                                            checked = soundEnabled,
                                            onCheckedChange = { l.updateManager.setSoundEnabled(it) },
                                        )
                                    }
                                }
                            }

                            HairlineHorizontalDivider()
                            Row(
                                Modifier.fillMaxWidth().padding(top = 2.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PVText(
                                    "PureVideo · PICO OS 6 空间影院",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = PVColors.textTertiary,
                                )
                                PVText(
                                    "v$versionName",
                                    style =
                                        PicoTheme.typography.labelMedium.copy(
                                            fontSize = 12.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    color = PVColors.textMuted,
                                )
                            }
                        }
                    }

                    "观看历史" -> {
                        val rows = remember(l.s) { l.vault.history(l.s) }
                        if (rows.isEmpty()) {
                            PVText(
                                "此来源暂无观看历史",
                                style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = PVColors.textSecondary,
                                modifier = Modifier.padding(vertical = 18.dp),
                            )
                        } else {
                            Column(Modifier.fillMaxWidth()) {
                                rows.forEachIndexed { idx, h ->
                                    SheetRowItem(
                                        title = h.name,
                                        subtitle =
                                            (if (h.title.isBlank()) "" else "标题 ${h.title} · ") +
                                                "上次看到 " + clock(h.pos),
                                        icon = icons.PlayCircle,
                                        showTopDivider = idx > 0,
                                    ) {
                                        l.cancel()
                                        l.playHistory(h)
                                    }
                                }
                            }
                        }
                    }

                    "媒体库管理" -> {
                        EmbyLibraryManagerSheetContent(l)
                    }

                    "移除来源" -> {
                        PVText(
                            "移除后将清除 ${l.s.name} 的连接配置与本地播放历史索引。",
                            style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 14.sp),
                            color = PVColors.textSecondary,
                            maxLines = 3,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        ) {
                            Pill("取消", compact = true) { l.popModal() }
                            Pill("确认移除", icons.Delete, white = true, compact = true) { l.remove() }
                        }
                    }

                    "原盘标题" ->
                        l.pending?.let { t ->
                            Column(Modifier.fillMaxWidth()) {
                                t.titles.forEachIndexed { idx, title ->
                                    SheetRowItem(
                                        title =
                                            (if (title.main) "正片 " else "标题 ") +
                                                title.id +
                                                "  ·  " +
                                                clock(title.duration) +
                                                "  ·  ${title.chapters.size} 章",
                                        subtitle =
                                            buildString {
                                                append(title.tracks)
                                                if (title.stereo) {
                                                    if (isNotEmpty()) append(" · ")
                                                    val layoutTag =
                                                        title.mvcLayout.ifBlank {
                                                            if (title.ssif) "SSIF" else "Dual-M2TS"
                                                        }
                                                    append("BD 3D MVC ($layoutTag) · 真双眼全宽 SBS")
                                                }
                                            },
                                        icon = icons.Movie,
                                        selected = title.main,
                                        showTopDivider = idx > 0,
                                    ) {
                                        l.select(t, title)
                                    }
                                }
                            }
                        }

                    "SMB" -> {
                        Field("显示名称（可选）", name) { name = it }
                        Field("服务器地址（IP 或主机名，如 192.168.1.10）", input) { input = it }
                        Field("共享名称（留空则列出共享）", token) { token = it }
                        Field("子目录路径（可选）", root) { root = it }
                        Field("用户名（留空访客，支持 域\\用户）", user) { user = it }
                        Field("密码", pw, true) { pw = it }
                        if (!l.busy) {
                            Spacer(Modifier.height(2.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Pill("测试并保存", icons.Check, white = true) {
                                    l.task({
                                        connectSmb(name, input, token, root, user, pw)
                                    }) {
                                        l.add(it)
                                    }
                                }
                            }
                        }
                    }

                    "Emby",
                    "Jellyfin",
                    "编辑来源" -> {
                        val editing = if (what == "编辑来源" && l.s.isMediaServer) l.s else null
                        val serverKind =
                            when {
                                editing != null -> editing.kind
                                what == "Jellyfin" -> Kind.JELLYFIN
                                else -> Kind.EMBY
                            }
                        val defaultTitle = if (serverKind == Kind.JELLYFIN) "Jellyfin" else "Emby"
                        MediaServerConnectionForm(
                            kind = serverKind,
                            defaultTitle = defaultTitle,
                            discovery = discovery.takeIf { editing == null },
                            editing = editing,
                            busy = l.busy,
                            onSubmit = { connectBlock ->
                                l.task({
                                    connectBlock().also { Emby(it).page("home", 1) }
                                }) { verified ->
                                    if (editing != null) l.updateSource(verified) else l.add(verified)
                                }
                            },
                        )
                    }

                    "WebDAV" -> {
                        Field("显示名称", name) { name = it }
                        Field("服务器地址（含 http:// 或 https://）", input) { input = it }
                        Field("根目录路径（可选）", root) { root = it }
                        Field("用户名", user) { user = it }
                        Field("密码", pw, true) { pw = it }
                        if (input.startsWith("http:")) {
                            PVText(
                                "提示：HTTP 会明文传输，请仅在可信局域网使用",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                                color = PVColors.gold,
                            )
                        }
                        if (!l.busy) {
                            Spacer(Modifier.height(2.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                Pill("测试并保存", icons.Check, white = true) {
                                    l.task({
                                        val title = name.ifBlank { what }
                                        val u =
                                            safe(input.trim().trimEnd('/') + "/" + root.trim('/'))
                                                .newBuilder()
                                                .apply { if (root.isNotBlank()) addPathSegment("") }
                                                .build()
                                        require(u.query == null)
                                        SourceInstance(
                                                Kind.DAV,
                                                title,
                                                u.toString(),
                                                user,
                                                pw,
                                                digest(user),
                                            )
                                            .also { dav(it, it.root) }
                                    }) {
                                        l.add(it)
                                    }
                                }
                            }
                        }
                    }

                    "搜索",
                    "打开链接" -> {
                        val isSearch = what == "搜索"
                        fun submitNow(raw: String) {
                            val trimmed = raw.trim()
                            if (trimmed.isBlank() || l.busy) return
                            if (isSearch) {
                                l.recordSearchQuery(trimmed)
                                l.visit(NavigationNode("q:$trimmed", trimmed))
                            } else {
                                l.link(trimmed)
                            }
                        }
                        Field(
                            label = if (isSearch) "输入片名、关键词…" else "输入 HTTP(S) 直链或 B 站 BV 号",
                            value = input,
                            secret = false,
                            imeAction = if (isSearch) ImeAction.Search else ImeAction.Go,
                            onImeAction = { submitNow(input) },
                            autoFocus = true,
                        ) {
                            input = it
                        }
                        if (isSearch && l.searchHistory.isNotEmpty()) {
                            Column(
                                Modifier.fillMaxWidth().padding(top = 2.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    ObsidianSectionHeader("最近搜索")
                                    PVText(
                                        "清空",
                                        modifier =
                                            Modifier.clip(CircleShape)
                                                .silentClick("清空最近搜索") { l.clearSearchHistory() }
                                                .padding(horizontal = 8.dp, vertical = 2.dp),
                                        style = PicoTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                                        color = PVColors.textTertiary,
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    l.searchHistory.forEach { term ->
                                        val chipGroup = remember { SpatialHoverEffectGroup.obtain() }
                                        Box(
                                            Modifier.height(32.dp)
                                                .spatialHoverEffectGroup(chipGroup)
                                                .silentClick("搜索 $term") {
                                                    input = term
                                                    submitNow(term)
                                                },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Box(
                                                Modifier.matchParentSize()
                                                    .clip(CircleShape)
                                                    .background(Color.White.copy(alpha = 0.08f))
                                                    .border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                                            )
                                            Box(
                                                Modifier.matchParentSize()
                                                    .spatialHoverEffect {
                                                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                                            alpha(if (it.isActive) 1f else 0f)
                                                        }
                                                    }
                                                    .clip(CircleShape)
                                                    .background(Color.White.copy(alpha = 0.14f))
                                            )
                                            PVText(
                                                term,
                                                modifier = Modifier.padding(horizontal = 12.dp),
                                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                                                color = PVColors.textPrimary.copy(alpha = 0.90f),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        ) {
                            Pill("粘贴剪贴板", icons.Edit, compact = true) {
                                input = clip.getText()?.text.orEmpty()
                            }
                            if (input.isNotBlank() && !l.busy) {
                                Pill(
                                    what,
                                    if (isSearch) icons.Search else icons.PlayArrow,
                                    white = true,
                                    compact = true,
                                ) {
                                    submitNow(input)
                                }
                            }
                        }
                    }
                }
            }

            if (l.busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CometSpinner(size = 16.dp)
                    PVText(
                        "正在连接…",
                        style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                        color = PVColors.textSecondary,
                    )
                }
            }
        }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaServerConnectionForm(
    discovery: LanDiscoverySession?,
    kind: Kind,
    defaultTitle: String,
    editing: SourceInstance?,
    busy: Boolean,
    onSubmit: (connectBlock: () -> SourceInstance) -> Unit,
) {
    val formKey = editing?.id ?: "new-${kind.name}"
    val prefill = discovery?.prefill?.takeIf { it.kind == kind }
    var name by remember(formKey) { mutableStateOf(editing?.name ?: prefill?.name.orEmpty()) }
    var input by remember(formKey) { mutableStateOf(editing?.root ?: prefill?.url.orEmpty()) }
    var user by remember(formKey) { mutableStateOf(editing?.user.orEmpty()) }
    var pw by remember(formKey) { mutableStateOf("") }
    var token by remember(formKey) { mutableStateOf("") }

    val initialMode = editing?.resolvedIdentityMode ?: ClientIdentityMode.DEFAULT
    var identityMode by remember(formKey) { mutableStateOf(initialMode) }
    var compatPresetId by remember(formKey) {
        mutableStateOf(
            findClientCompatPreset(editing?.compatPresetId)?.id
                ?: MEDIA_SERVER_COMPAT_PRESETS.first().id
        )
    }
    var customClientName by remember(formKey) { mutableStateOf(editing?.customClientName.orEmpty()) }
    var customUserAgent by remember(formKey) { mutableStateOf(editing?.customUserAgent.orEmpty()) }
    var customDeviceName by remember(formKey) { mutableStateOf(editing?.customDeviceName.orEmpty()) }
    var customClientVersion by remember(formKey) {
        mutableStateOf(editing?.customClientVersion.orEmpty())
    }
    var advancedExpanded by remember(formKey) {
        mutableStateOf(initialMode != ClientIdentityMode.DEFAULT)
    }

    val resolvedPreview =
        remember(
            identityMode,
            compatPresetId,
            customClientName,
            customDeviceName,
            customClientVersion,
            customUserAgent,
        ) {
            resolveMediaServerIdentity(
                identityMode = identityMode.id,
                compatPresetId = if (identityMode == ClientIdentityMode.COMPAT) compatPresetId else null,
                customClientName = customClientName,
                customDeviceName = customDeviceName,
                customClientVersion = customClientVersion,
                customUserAgent = customUserAgent,
                appVersion = pureVideoAppVersion,
            )
        }
    val summaryBadge =
        when (identityMode) {
            ClientIdentityMode.DEFAULT -> "默认"
            ClientIdentityMode.COMPAT -> {
                val p = findClientCompatPreset(compatPresetId)
                if (p != null) "兼容 · ${p.label}" else "兼容"
            }
            ClientIdentityMode.CUSTOM ->
                if (resolvedPreview.mode == ClientIdentityMode.DEFAULT) "自定义"
                else "自定义 · ${resolvedPreview.clientName}"
        }

    Field("显示名称", name) { name = it }
    Field("服务器地址（含 http:// 或 https://）", input) { input = it }
    if (discovery != null && prefill == null) {
        DiscoverySuggestions(discovery, kind) { server ->
            name = server.name
            input = server.url
        }
    }
    Field("用户名", user) { user = it }
    Field(
        if (editing != null) "密码（留空保持原凭据不变）" else "密码",
        pw,
        secret = true,
    ) {
        pw = it
    }
    Field(
        if (editing != null) "或直接填写 API Key（留空保持原凭据）" else "或直接填写 API Key",
        token,
        secret = true,
    ) {
        token = it
    }
    if (input.trim().startsWith("http:")) {
        PVText(
            "提示：HTTP 会明文传输，请仅在可信局域网使用",
            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
            color = PVColors.gold,
        )
    }

    Spacer(Modifier.height(2.dp))
    HairlineHorizontalDivider()

    // Collapsible Advanced Client Identity Section
    val toggleGroup = remember { SpatialHoverEffectGroup.obtain() }
    val toggleShape = RoundedCornerShape(12.dp)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = 44.dp)
            .spatialHoverEffectGroup(toggleGroup)
            .silentClick(label = "高级连接选项（客户端标识）") {
                advancedExpanded = !advancedExpanded
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(toggleShape)
                .background(Color.White.copy(alpha = 0.08f))
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Glyph(icons.Settings, color = PVColors.textSecondary, size = 16.dp)
                PVText(
                    "客户端标识",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                    color = PVColors.textPrimary.copy(alpha = 0.90f),
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PVText(
                    summaryBadge,
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = PVColors.textTertiary,
                )
                Glyph(
                    if (advancedExpanded) icons.KeyboardArrowDown else icons.KeyboardArrowRight,
                    color = PVColors.textTertiary,
                    size = 18.dp,
                )
            }
        }
    }

    if (advancedExpanded) {
        Column(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val modeList = ClientIdentityMode.entries
            ObsidianSegmentedControl(
                options = modeList.map { it.label },
                selectedIndex = modeList.indexOf(identityMode).coerceAtLeast(0),
                onSelect = { idx ->
                    val nextMode = modeList[idx]
                    // Switching from COMPAT -> CUSTOM pre-fills the selected preset for quick tweaking
                    if (
                        identityMode == ClientIdentityMode.COMPAT &&
                            nextMode == ClientIdentityMode.CUSTOM &&
                            customClientName.isBlank() &&
                            customUserAgent.isBlank() &&
                            customDeviceName.isBlank() &&
                            customClientVersion.isBlank()
                    ) {
                        findClientCompatPreset(compatPresetId)?.let { p ->
                            customClientName = p.clientName
                            customUserAgent = p.userAgent
                            customDeviceName = p.deviceName
                            customClientVersion = p.clientVersion
                        }
                    }
                    identityMode = nextMode
                },
            )

            when (identityMode) {
                ClientIdentityMode.DEFAULT -> {
                    PVText(
                        "当前标识：${resolvedPreview.clientName}/${resolvedPreview.clientVersion} · ${resolvedPreview.deviceName}",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                        color = PVColors.textSecondary,
                        maxLines = 2,
                    )
                    PVText(
                        "同步作用于此来源的接口、封面、字幕、播放流与离线下载。",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }

                ClientIdentityMode.COMPAT -> {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MEDIA_SERVER_COMPAT_PRESETS.forEach { preset ->
                            val selected = preset.id == compatPresetId
                            IdentityPresetChip(
                                label = preset.label,
                                selected = selected,
                                onClick = { compatPresetId = preset.id },
                            )
                        }
                    }
                    PVText(
                        "Client: ${resolvedPreview.clientName} · UA: ${resolvedPreview.userAgent}",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textSecondary,
                        maxLines = 2,
                    )
                    PVText(
                        "将同步应用于接口、封面、字幕、播放直链与 302 跳转，保持标识一致。",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = PVColors.textTertiary,
                        maxLines = 2,
                    )
                }

                ClientIdentityMode.CUSTOM -> {
                    Field("Client 名称（留空可由 UA 自动推导）", customClientName) {
                        customClientName = it
                    }
                    Field("User-Agent（留空将根据 Client 自动生成）", customUserAgent) {
                        customUserAgent = it
                    }
                    Field("设备名称（可选，默认 $DEFAULT_PUREVIDEO_DEVICE）", customDeviceName) {
                        customDeviceName = it
                    }
                    Field("客户端版本（可选，默认 $pureVideoAppVersion）", customClientVersion) {
                        customClientVersion = it
                    }
                    PVText(
                        "生效预览：Client=${resolvedPreview.clientName} · UA=${resolvedPreview.userAgent}",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textSecondary,
                        maxLines = 2,
                    )
                }
            }
        }
    }

    if (!busy) {
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Pill(if (editing != null) "保存并测试" else "测试并保存", icons.Check, white = true) {
                val title = name.ifBlank { defaultTitle }
                val trimmedBase = input.trim()
                val curMode = identityMode.id
                val curPreset = if (identityMode == ClientIdentityMode.COMPAT) compatPresetId else null
                val curClient = customClientName
                val curDevice = customDeviceName
                val curVer = customClientVersion
                val curUa = customUserAgent
                onSubmit {
                    connectMediaServer(
                        kind = kind,
                        name = title,
                        base = trimmedBase,
                        user = user,
                        pw = pw,
                        key = token,
                        existingId = editing?.id,
                        existingSecret = editing?.secret.orEmpty(),
                        existingAccountScope = editing?.accountScope.orEmpty(),
                        identityMode = curMode,
                        compatPresetId = curPreset,
                        customClientName = curClient,
                        customDeviceName = curDevice,
                        customClientVersion = curVer,
                        customUserAgent = curUa,
                    )
                }
            }
        }
    }
}

@Composable
private fun IdentityPresetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(38.dp)
            .spatialHoverEffectGroup(group)
            .silentClick(label = label, on = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(
                    if (selected) Color.White else Color.White.copy(alpha = 0.08f)
                )
                .border(
                    0.6.dp,
                    if (selected) Color.White else Color.White.copy(alpha = 0.16f),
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
            )
        }
        PVText(
            label,
            modifier = Modifier.padding(horizontal = 14.dp),
            style = PicoTheme.typography.labelMedium.copy(
                fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) PVColors.pillPrimaryFg else PVColors.textPrimary.copy(alpha = 0.90f),
        )
    }
}

internal fun embyCollectionTypeLabel(collectionType: String): String =
    when (collectionType.trim().lowercase()) {
        "movies" -> "电影"
        "tvshows" -> "剧集"
        "boxsets" -> "合集"
        "homevideos" -> "家庭视频"
        "musicvideos" -> "音乐视频"
        else -> "混合"
    }

@Composable
private fun SpatialScreenGesturesSettingsContent(l: Library) {
    var demoMode by remember { mutableStateOf(GestureDemoMode.DOUBLE_TAP) }
    val feelScrollState = rememberScrollState()
    val hasCustomFeel =
        hasCustomGestureFeel(
            longPressDelayMs = l.gestureLongPressDelayMs,
            scrubMode = l.gestureScrubMode,
            scrubSensitivity = l.gestureScrubSensitivity,
            doubleTapWindow = l.gestureDoubleTapWindow,
            speedBreakoutMode = l.gestureSpeedBreakoutMode,
            persistentPauseHud = l.gesturePersistentPauseHud,
        )

    Column(
        Modifier.fillMaxWidth().heightIn(max = 620.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // 0. 顶部固定纯矢量实时「迷你影院手势演示窗」——滚动调节「手感微调」时实时联动可见
        SpatialGestureSettingsDemo(
            mode = demoMode,
            onSelectMode = { demoMode = it },
            hudPosition = l.gestureHudPosition,
            doubleTapEnabled = l.gestureDoubleTapPlayPause,
            longPressSpeed = l.gestureLongPressSpeed,
            horizontalScrubEnabled = l.gestureHorizontalScrub,
            longPressDelayMs = l.gestureLongPressDelayMs,
            scrubMode = l.gestureScrubMode,
            scrubSensitivity = l.gestureScrubSensitivity,
            persistentPauseHud = l.gesturePersistentPauseHud,
        )

        HairlineHorizontalDivider()

        Column(
            Modifier.fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(feelScrollState)
                .padding(bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            // 1. 反馈胶囊位置 & 暂停常驻提示
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ObsidianSectionHeader("反馈胶囊位置")
                val posOptions = GestureHudPosition.entries
                ObsidianSegmentedControl(
                    options = posOptions.map { it.label },
                    selectedIndex = posOptions.indexOf(l.gestureHudPosition).coerceAtLeast(0),
                    onSelect = { idx -> l.updateGestureHudPosition(posOptions[idx]) },
                )
                SettingToggleRow(
                    title = "暂停常驻提示",
                    subtitle = "控制栏隐藏且暂停时常驻显示「已暂停」，控制栏出现自动消失",
                    checked = l.gesturePersistentPauseHud,
                ) { enabled ->
                    demoMode = GestureDemoMode.DOUBLE_TAP
                    l.updateGesturePersistentPauseHud(enabled)
                }
            }

            HairlineHorizontalDivider()

            // 2. 双击银幕
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ObsidianSectionHeader("双击银幕")
                ObsidianSegmentedControl(
                    options = listOf("暂停 / 播放", "关闭"),
                    selectedIndex = if (l.gestureDoubleTapPlayPause) 0 else 1,
                    onSelect = { idx ->
                        demoMode = GestureDemoMode.DOUBLE_TAP
                        l.updateGestureDoubleTapPlayPause(idx == 0)
                    },
                )
                PVText(
                    "关闭后单击底栏零延迟弹出",
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textTertiary,
                    maxLines = 2,
                )
            }

            HairlineHorizontalDivider()

            // 3. 长按临时倍速（5 档：关闭 / 1.5× / 2.0× / 2.5× / 3.0×）
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ObsidianSectionHeader("长按临时倍速")
                val speedOptions = GESTURE_LONG_PRESS_SPEED_OPTIONS
                val curSpeed = sanitizeGestureLongPressSpeed(l.gestureLongPressSpeed)
                val selectedSpeedIdx =
                    speedOptions.indexOfFirst { kotlin.math.abs(it - curSpeed) < 0.05f }
                        .coerceAtLeast(0)
                ObsidianSegmentedControl(
                    options = speedOptions.map { formatGestureSpeedLabel(it) },
                    selectedIndex = selectedSpeedIdx,
                    onSelect = { idx ->
                        demoMode = GestureDemoMode.LONG_PRESS
                        l.updateGestureLongPressSpeed(speedOptions[idx])
                    },
                )
                PVText(
                    "注视银幕捏住不动 ${formatGestureDelaySeconds(l.gestureLongPressDelayMs)} 秒加速，松手恢复",
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textTertiary,
                    maxLines = 2,
                )
            }

            HairlineHorizontalDivider()

            // 4. 水平滑动调进度
            SettingToggleRow(
                title = "水平滑动调进度",
                subtitle = "捏住左右滑预览，支持拖至片头片尾，松手跳转、上抬取消",
                checked = l.gestureHorizontalScrub,
            ) { enabled ->
                demoMode = GestureDemoMode.HORIZONTAL_SCRUB
                l.updateGestureHorizontalScrub(enabled)
            }

            HairlineHorizontalDivider()

            // 5. 手感微调分区
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ObsidianSectionHeader("手感微调")

                // 5.1 长按触发时间（0.20s ~ 0.70s，步进 0.05s）
                SettingSliderRow(
                    label = "长按触发时间",
                    valueText = formatGestureLongPressDelayLabel(l.gestureLongPressDelayMs),
                    value = l.gestureLongPressDelayMs / 1000f,
                    range =
                        (MIN_GESTURE_LONG_PRESS_DELAY_MS / 1000f)..(MAX_GESTURE_LONG_PRESS_DELAY_MS / 1000f),
                ) { rawSec ->
                    demoMode = GestureDemoMode.LONG_PRESS
                    l.updateGestureLongPressDelayMs(kotlin.math.round(rawSec * 1000f).toInt())
                }

                // 5.2 滑动映射方式（自适应变速 / 全片比例）
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PVText(
                        "滑动映射方式",
                        style =
                            PicoTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.88f),
                    )
                    val scrubModes = GestureScrubMode.entries
                    ObsidianSegmentedControl(
                        options = scrubModes.map { it.label },
                        selectedIndex = scrubModes.indexOf(l.gestureScrubMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            demoMode = GestureDemoMode.HORIZONTAL_SCRUB
                            l.updateGestureScrubMode(scrubModes[idx])
                        },
                    )
                    PVText(
                        formatGestureScrubModeDescription(l.gestureScrubMode),
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = PVColors.textTertiary,
                        maxLines = 1,
                    )
                }

                // 5.3 滑动灵敏度（0.5× ~ 3.0×，步进 0.1×）
                SettingSliderRow(
                    label = "滑动灵敏度",
                    valueText = formatGestureSensitivityLabel(l.gestureScrubSensitivity),
                    value = l.gestureScrubSensitivity,
                    range = MIN_GESTURE_SCRUB_SENSITIVITY..MAX_GESTURE_SCRUB_SENSITIVITY,
                ) { rawSens ->
                    demoMode = GestureDemoMode.HORIZONTAL_SCRUB
                    l.updateGestureScrubSensitivity(rawSens)
                }

                // 5.4 双击判定窗口（敏捷 0.18s / 标准 0.23s / 宽松 0.32s）
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PVText(
                        "双击判定窗口",
                        style =
                            PicoTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.88f),
                    )
                    val dtWindows = GestureDoubleTapWindow.entries
                    ObsidianSegmentedControl(
                        options = dtWindows.map { it.label },
                        selectedIndex = dtWindows.indexOf(l.gestureDoubleTapWindow).coerceAtLeast(0),
                        onSelect = { idx ->
                            demoMode = GestureDemoMode.DOUBLE_TAP
                            l.updateGestureDoubleTapWindow(dtWindows[idx])
                        },
                    )
                }

                // 5.5 倍速中横滑切进度（关闭 / 标准 / 防误触）
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    PVText(
                        "倍速中横滑切进度",
                        style =
                            PicoTheme.typography.bodyMedium.copy(
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        color = PVColors.textPrimary.copy(alpha = 0.88f),
                    )
                    val breakoutModes = GestureSpeedBreakoutMode.entries
                    ObsidianSegmentedControl(
                        options = breakoutModes.map { it.label },
                        selectedIndex =
                            breakoutModes.indexOf(l.gestureSpeedBreakoutMode).coerceAtLeast(0),
                        onSelect = { idx ->
                            l.updateGestureSpeedBreakoutMode(breakoutModes[idx])
                        },
                    )
                }

                // 5.6 底部紧凑行：恢复默认手感轻量按钮（仅在偏离默认时高亮可点）
                Row(
                    Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PVText(
                        if (hasCustomFeel) "已自定义手感参数，实时生效" else "当前使用默认推荐手感",
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                        color = PVColors.textTertiary,
                        maxLines = 1,
                    )
                    val resetShape = CircleShape
                    val resetHoverGroup = remember { SpatialHoverEffectGroup.obtain() }
                    Box(
                        modifier =
                            if (hasCustomFeel) {
                                Modifier.spatialHoverEffectGroup(resetHoverGroup)
                                    .clip(resetShape)
                                    .silentClick("恢复默认手感") { l.resetGestureFeelDefaults() }
                            } else {
                                Modifier.clip(resetShape)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(resetShape)
                                .background(
                                    if (hasCustomFeel) PVColors.accent.copy(alpha = 0.16f)
                                    else Color.White.copy(alpha = 0.04f)
                                )
                                .border(
                                    0.75.dp,
                                    if (hasCustomFeel) PVColors.accent.copy(alpha = 0.42f)
                                    else Color.White.copy(alpha = 0.08f),
                                    resetShape,
                                )
                        )
                        if (hasCustomFeel) {
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(resetShape)
                                    .background(PVColors.accent.copy(alpha = 0.18f))
                                    .border(0.75.dp, PVColors.accent.copy(alpha = 0.65f), resetShape)
                            )
                        }
                        PVText(
                            "恢复默认手感",
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            style =
                                PicoTheme.typography.labelMedium.copy(
                                    fontSize = 12.sp,
                                    fontWeight = if (hasCustomFeel) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                            color =
                                if (hasCustomFeel) PVColors.accent
                                else Color.White.copy(alpha = 0.34f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmbyLibraryManagerSheetContent(l: Library) {
    var loading by remember(l.s.id) { mutableStateOf(l.shelf.rawViews.isEmpty()) }
    var loadError by remember(l.s.id) { mutableStateOf("") }
    var retrySeq by remember(l.s.id) { mutableIntStateOf(0) }

    LaunchedEffect(l.s.id, retrySeq) {
        l.ensureEmbyRawViewsLoaded { isLoading, err ->
            loading = isLoading
            loadError = err
        }
    }

    val rawViews = l.shelf.rawViews
    val pref = l.shelf.embyViewsPref
    val orderedViews = remember(rawViews, pref) { orderEmbyViewsForManagement(rawViews, pref) }

    PVText(
        "首页与收藏始终保留，调整即时生效并同步至顶栏与首页",
        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp, lineHeight = 18.sp),
        color = PVColors.textSecondary,
        maxLines = 2,
    )

    when {
        loading && orderedViews.isEmpty() -> {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 32.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            ) {
                CometSpinner(size = 18.dp, strokeWidth = 2.dp)
                PVText(
                    "正在读取媒体库列表…",
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                )
            }
        }
        loadError.isNotBlank() && orderedViews.isEmpty() -> {
            Column(
                Modifier.fillMaxWidth().padding(vertical = 22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PVText(
                    loadError,
                    style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                    color = PVColors.gold,
                    maxLines = 2,
                )
                Pill("重试", icons.Refresh, compact = true) {
                    retrySeq++
                }
            }
        }
        orderedViews.isEmpty() -> {
            PVText(
                "当前媒体服务器未返回可配置的视频媒体库",
                style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                color = PVColors.textSecondary,
                modifier = Modifier.padding(vertical = 22.dp),
            )
        }
        else -> {
            Column(Modifier.fillMaxWidth()) {
                orderedViews.forEachIndexed { idx, view ->
                    val isVisible = view.id !in pref.hiddenIds
                    if (idx > 0) {
                        HairlineHorizontalDivider(Modifier.padding(horizontal = 4.dp))
                    }
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PVText(
                                    view.name.ifBlank { view.id },
                                    modifier = Modifier.weight(1f, fill = false),
                                    style =
                                        PicoTheme.typography.titleSmall.copy(
                                            fontSize = 14.5.sp,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    color =
                                        if (isVisible) PVColors.textPrimary
                                        else Color.White.copy(alpha = 0.42f),
                                )
                                Box(
                                    Modifier.clip(RoundedCornerShape(5.dp))
                                        .background(
                                            Color.White.copy(alpha = if (isVisible) 0.08f else 0.04f)
                                        )
                                        .border(
                                            0.5.dp,
                                            Color.White.copy(alpha = if (isVisible) 0.16f else 0.08f),
                                            RoundedCornerShape(5.dp),
                                        )
                                        .padding(horizontal = 6.dp, vertical = 1.5.dp)
                                ) {
                                    PVText(
                                        embyCollectionTypeLabel(view.type),
                                        style =
                                            PicoTheme.typography.labelSmall.copy(
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                        color =
                                            if (isVisible) PVColors.textSecondary
                                            else Color.White.copy(alpha = 0.34f),
                                    )
                                }
                            }
                            if (!isVisible) {
                                PVText(
                                    "已隐藏 · 顶栏与首页不显示",
                                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                    color = Color.White.copy(alpha = 0.36f),
                                )
                            }
                        }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            GlassIconButton(
                                icon = icons.KeyboardArrowUp,
                                label = "上移 ${view.name}",
                                size = 34.dp,
                                iconSize = 18.dp,
                                subtle = true,
                                enabled = idx > 0,
                            ) {
                                val ids = orderedViews.map { it.id }.toMutableList()
                                if (idx > 0) {
                                    val tmp = ids[idx - 1]
                                    ids[idx - 1] = ids[idx]
                                    ids[idx] = tmp
                                    l.updateEmbyLibraryDisplayPref(pref.copy(order = ids))
                                }
                            }
                            GlassIconButton(
                                icon = icons.KeyboardArrowDown,
                                label = "下移 ${view.name}",
                                size = 34.dp,
                                iconSize = 18.dp,
                                subtle = true,
                                enabled = idx < orderedViews.lastIndex,
                            ) {
                                val ids = orderedViews.map { it.id }.toMutableList()
                                if (idx < ids.lastIndex) {
                                    val tmp = ids[idx + 1]
                                    ids[idx + 1] = ids[idx]
                                    ids[idx] = tmp
                                    l.updateEmbyLibraryDisplayPref(pref.copy(order = ids))
                                }
                            }
                            Spacer(Modifier.width(4.dp))
                            Switch(
                                checked = isVisible,
                                onCheckedChange = { checked ->
                                    val nextHidden = LinkedHashSet(pref.hiddenIds)
                                    if (checked) nextHidden.remove(view.id) else nextHidden.add(view.id)
                                    l.updateEmbyLibraryDisplayPref(pref.copy(hiddenIds = nextHidden))
                                },
                                modifier = Modifier.semantics { contentDescription = "显示 ${view.name}" },
                                colors =
                                    SwitchDefaults.switchColors(
                                        checkedThumbColor = Color.White,
                                        checkedTrackColor = Color(0xFF3E9EE8),
                                        uncheckedThumbColor = Color.White.copy(alpha = 0.88f),
                                        uncheckedTrackColor = Color.White.copy(alpha = 0.16f),
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }

    if (!pref.isDefault) {
        Spacer(Modifier.height(4.dp))
        HairlineHorizontalDivider()
        Row(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.Start,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Pill("恢复默认", icons.Refresh, compact = true) {
                l.updateEmbyLibraryDisplayPref(EmbyLibraryDisplayPref())
            }
        }
    }
}

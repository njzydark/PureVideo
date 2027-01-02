package dev.njzy.purevideo.ui

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.plugin.*
import dev.njzy.purevideo.core.scene.director.*
import dev.njzy.purevideo.core.scene.external.*
import dev.njzy.purevideo.core.source.Failure
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Spatial Plugin Manager sheet (`ObsidianSheet("插件管理")`):
 * - Lists installed JS plugins with declared `allowedDomains` inspection, 1-tap hot-update, open, auth & full uninstall
 * - Discovers built-in catalog bundles dynamically from `assets/plugin_catalog/` (zero hardcoded plugin IDs)
 * - Supports installing plugins from HTTP(S) URL or local `.pvplugin.json` / `.js` files
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginManagerSheetContent(
    l: Library,
    onPickLocalFile: () -> Unit,
) {
    val installed = l.installedPlugins
    val catalog = l.catalogPlugins
    val installedScenes = l.installedScenes
    val catalogScenes = l.catalogScenes
    val installedDirectors = l.installedDirectors
    var activeTab by remember { mutableIntStateOf(0) }
    var urlInput by remember { mutableStateOf("") }
    var sceneUrlInput by remember { mutableStateOf("") }
    var directorUrlInput by remember { mutableStateOf("") }
    var statusBanner by remember { mutableStateOf("") }
    var busyAction by remember { mutableStateOf(false) }
    var expandedDomainsId by remember { mutableStateOf("") }
    var confirmUninstallId by remember { mutableStateOf("") }
    var confirmUninstallSceneId by remember { mutableStateOf("") }
    var confirmUninstallDirectorId by remember { mutableStateOf("") }
    val updateResults = remember { mutableStateMapOf<String, PluginUpdateCheckResult>() }

    LaunchedEffect(l.pluginManagerBanner) {
        if (l.pluginManagerBanner.isNotBlank()) {
            statusBanner = l.pluginManagerBanner
            l.pluginManagerBanner = ""
        }
    }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ObsidianSegmentedControl(
            options =
                listOf(
                    "片源插件 (${installed.size})",
                    "3D 影厅 (${installedScenes.size})",
                    "导演轨 (${installedDirectors.size})",
                ),
            selectedIndex = activeTab,
            onSelect = { idx ->
                activeTab = idx
                confirmUninstallId = ""
                confirmUninstallSceneId = ""
                confirmUninstallDirectorId = ""
            },
        )

        if (statusBanner.isNotBlank()) {
            Box(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 10.dp)
            ) {
                PVText(
                    statusBanner,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = Color.White.copy(alpha = 0.90f),
                    maxLines = 3,
                )
            }
        }

        if (activeTab == 1) {
            // ── Tab 1: External `.pvscene.zip` 3D Cinema Halls ──
            ObsidianSectionHeader("已安装外部 3D 影厅 (${installedScenes.size})")
            PVText(
                "内置「巨幕影厅」保留极简暗黑无墙原生观感；外部 .pvscene.zip 影厅在导入时自动执行 90 fps 面数/显存与防 ZIP 炸弹体检。",
                style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = PVColors.textTertiary,
                maxLines = 3,
            )
            if (installedScenes.isEmpty()) {
                PVText(
                    "尚未安装外部 3D 影厅。可从下方示例目录一键体验，或导入本地/URL .pvscene.zip 影厅包。",
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 3,
                )
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    installedScenes.forEachIndexed { idx, rec ->
                        if (idx > 0) HairlineHorizontalDivider()
                        val m = rec.manifest
                        val confirming = confirmUninstallSceneId == m.id
                        val vramText =
                            if (rec.estimatedVramBytes >= 1024L * 1024L) {
                                String.format(Locale.US, "%.1f MiB", rec.estimatedVramBytes / (1024.0 * 1024.0))
                            } else {
                                String.format(Locale.US, "%.0f KiB", rec.estimatedVramBytes / 1024.0)
                            }
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(
                                    Modifier.size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(PVColors.accent.copy(alpha = 0.16f))
                                        .border(0.75.dp, PVColors.accent.copy(alpha = 0.36f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Glyph(icons.Tv, color = Color.White, size = 20.dp)
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        PVText(
                                            m.name,
                                            style = PicoTheme.typography.titleMedium.copy(
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        )
                                        PVText(
                                            "v${m.version}",
                                            style = PicoTheme.typography.labelSmall.copy(
                                                fontSize = 11.sp,
                                                fontFeatureSettings = "tnum",
                                            ),
                                            color = PVColors.textTertiary,
                                        )
                                    }
                                    PVText(
                                        "${m.subtitle} · ${rec.triangleCount} 面 · 估算显存 $vramText · ${m.seats.size} 档座位",
                                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = PVColors.textSecondary,
                                        maxLines = 2,
                                    )
                                }
                                if (confirming) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Pill("确认卸载", icons.Delete, white = true, compact = true) {
                                            confirmUninstallSceneId = ""
                                            l.uninstallScene(m.id)
                                            statusBanner = "已卸载 3D 影厅「${m.name}」（若正在使用已自动回退透视）"
                                        }
                                        Pill("取消", compact = true) { confirmUninstallSceneId = "" }
                                    }
                                } else {
                                    Pill("卸载", icons.Delete, compact = true) {
                                        confirmUninstallSceneId = m.id
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val unaddedScenes =
                catalogScenes.filter { item ->
                    val cur = installedScenes.firstOrNull { it.manifest.id == item.manifest.id }
                    cur == null || compareSemver(item.manifest.version, cur.manifest.version) > 0
                }
            if (unaddedScenes.isNotEmpty()) {
                HairlineHorizontalDivider()
                ObsidianSectionHeader("示例 3D 影厅目录（一键导入）")
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    unaddedScenes.forEach { item ->
                        val m = item.manifest
                        val compat = remember(m) { l.scenePackages.evaluateCompatibility(m) }
                        Row(
                            Modifier.fillMaxWidth()
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.055f))
                                .border(0.65.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier.size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(PVColors.accent.copy(alpha = 0.18f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Glyph(icons.Tv, color = Color.White, size = 20.dp)
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                PVText(
                                    "${m.name}  v${m.version}",
                                    style = PicoTheme.typography.titleSmall.copy(
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                                PVText(
                                    if (!compat.isCompatible) compat.message
                                    else "${m.subtitle} · 独立 .pvscene.zip 3D GLB 建筑影厅（不影响内置巨幕影厅）",
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = if (!compat.isCompatible) Color(0xFFFFB74D) else PVColors.textSecondary,
                                    maxLines = 2,
                                )
                            }
                            Pill(
                                if (!compat.isCompatible) "需更新应用" else "导入影厅",
                                if (compat.isCompatible) icons.Add else icons.Info,
                                white = compat.isCompatible,
                                compact = true,
                            ) {
                                if (!compat.isCompatible) {
                                    statusBanner = compat.message
                                } else if (!busyAction) {
                                    busyAction = true
                                    statusBanner = "正在体检并导入 ${m.name}…"
                                    l.scope.launch {
                                        val res =
                                            withContext(Dispatchers.IO) {
                                                runCatching { l.importCatalogScene(item) }
                                            }
                                        busyAction = false
                                        res.onSuccess { rec ->
                                            statusBanner =
                                                "已导入 ${rec.manifest.name} v${rec.manifest.version}（${rec.triangleCount} 面 · 可在播放器场景中切换）"
                                        }.onFailure { err ->
                                            statusBanner = (err as? Failure)?.label ?: "导入影厅失败：${err.message}"
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HairlineHorizontalDivider()
            ObsidianSectionHeader("从链接或本地导入 .pvscene.zip")
            Field(
                value = sceneUrlInput,
                label = "影厅包 URL（.pvscene.zip）",
                change = { sceneUrlInput = it },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("从 URL 导入", icons.Link, white = true, compact = true) {
                    val u = sceneUrlInput.trim()
                    if (u.isBlank()) {
                        statusBanner = "请输入有效的 .pvscene.zip 链接"
                    } else if (!busyAction) {
                        busyAction = true
                        statusBanner = "正在下载并执行 GLB GPU 体检…"
                        l.scope.launch {
                            val res =
                                withContext(Dispatchers.IO) {
                                    runCatching { l.importSceneFromUrl(u) }
                                }
                            busyAction = false
                            res.onSuccess { rec ->
                                sceneUrlInput = ""
                                statusBanner = "已导入影厅 ${rec.manifest.name} v${rec.manifest.version}（${rec.triangleCount} 面）"
                            }.onFailure { err ->
                                statusBanner = (err as? Failure)?.label ?: "导入影厅失败：${err.message}"
                            }
                        }
                    }
                }
                Pill("导入本地 .pvscene.zip", icons.Folder, compact = true) {
                    onPickLocalFile()
                }
            }
            return@Column
        }

        if (activeTab == 2) {
            // ── Tab 2: Movie & Timeline Scene Director Tracks (`.pvdirector.json`) ──
            SettingToggleRow(
                title = "随片动态切换影厅",
                subtitle = "按影片 IMDb / TMDB / 标题与时间轴自动平滑切厅（手选影厅立即让权）",
                checked = l.sceneDirectorEnabled,
            ) { enabled ->
                l.updateSceneDirectorEnabled(enabled)
            }
            HairlineHorizontalDivider()
            ObsidianSectionHeader("已安装导演轨 (${installedDirectors.size})")
            if (installedDirectors.isEmpty()) {
                PVText(
                    "尚未安装影片导演轨。导入 .pvdirector.json 后，播放匹配影片时将在 T-15s 静默预载并在剧情节点平滑切厅。",
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 3,
                )
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    installedDirectors.forEachIndexed { idx, rec ->
                        if (idx > 0) HairlineHorizontalDivider()
                        val sp = rec.spec
                        val confirming = confirmUninstallDirectorId == sp.id
                        val matchSummary =
                            buildList {
                                if (sp.match.imdbIds.isNotEmpty()) add("IMDb ${sp.match.imdbIds.joinToString("/")}")
                                if (sp.match.tmdbIds.isNotEmpty()) add("TMDB ${sp.match.tmdbIds.joinToString("/")}")
                                if (sp.match.titlePatterns.isNotEmpty()) add("标题 ${sp.match.titlePatterns.take(2).joinToString("/")}")
                            }.joinToString(" · ")
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PVText(
                                        sp.name,
                                        style = PicoTheme.typography.titleMedium.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    )
                                    PVText(
                                        "v${sp.version} · ${sp.cues.size} 节点",
                                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                        color = PVColors.textTertiary,
                                    )
                                }
                                PVText(
                                    matchSummary.ifBlank { sp.description.ifBlank { sp.id } },
                                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                    color = PVColors.textSecondary,
                                    maxLines = 2,
                                )
                            }
                            if (confirming) {
                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Pill("确认卸载", icons.Delete, white = true, compact = true) {
                                        confirmUninstallDirectorId = ""
                                        l.uninstallDirector(sp.id)
                                        statusBanner = "已卸载导演轨「${sp.name}」"
                                    }
                                    Pill("取消", compact = true) { confirmUninstallDirectorId = "" }
                                }
                            } else {
                                Pill("卸载", icons.Delete, compact = true) {
                                    confirmUninstallDirectorId = sp.id
                                }
                            }
                        }
                    }
                }
            }

            HairlineHorizontalDivider()
            ObsidianSectionHeader("从链接或本地导入 .pvdirector.json")
            Field(
                value = directorUrlInput,
                label = "导演轨 URL（.pvdirector.json）",
                change = { directorUrlInput = it },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("从 URL 导入", icons.Link, white = true, compact = true) {
                    val u = directorUrlInput.trim()
                    if (u.isBlank()) {
                        statusBanner = "请输入有效的 .pvdirector.json 链接"
                    } else if (!busyAction) {
                        busyAction = true
                        statusBanner = "正在拉取并校验导演轨…"
                        l.scope.launch {
                            val res =
                                withContext(Dispatchers.IO) {
                                    runCatching { l.importDirectorFromUrl(u) }
                                }
                            busyAction = false
                            res.onSuccess { rec ->
                                directorUrlInput = ""
                                statusBanner = "已导入导演轨 ${rec.spec.name}（${rec.spec.cues.size} 个切厅节点）"
                            }.onFailure { err ->
                                statusBanner = (err as? Failure)?.label ?: "导入导演轨失败：${err.message}"
                            }
                        }
                    }
                }
                Pill("导入本地 .pvdirector.json", icons.Folder, compact = true) {
                    onPickLocalFile()
                }
            }
            return@Column
        }

        // 1. Installed JS Plugins
        ObsidianSectionHeader("已安装插件 (${installed.size})")
        if (installed.isEmpty()) {
            PVText(
                "尚未安装任何 JS 插件。可从下方内置扩展目录一键导入，或通过 URL / 本地文件安装。",
                style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                color = PVColors.textSecondary,
                maxLines = 3,
            )
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                installed.forEachIndexed { idx, rec ->
                    if (idx > 0) HairlineHorizontalDivider()
                    val m = rec.manifest
                    val domainsOpen = expandedDomainsId == m.id
                    val upd = updateResults[m.id]
                    val confirmingUninstall = confirmUninstallId == m.id
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                Modifier.size(38.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color(m.accentColorLong()).copy(alpha = 0.22f))
                                    .border(
                                        0.75.dp,
                                        Color(m.accentColorLong()).copy(alpha = 0.45f),
                                        RoundedCornerShape(10.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Glyph(
                                    PVIcons.resolvePluginIcon(m.icon),
                                    color = Color.White.copy(alpha = 0.95f),
                                    size = 20.dp,
                                )
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    PVText(
                                        m.name,
                                        style = PicoTheme.typography.titleMedium.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                    )
                                    PVText(
                                        "v${m.version}",
                                        style = PicoTheme.typography.labelSmall.copy(
                                            fontSize = 11.sp,
                                            fontFeatureSettings = "tnum",
                                        ),
                                        color = PVColors.textTertiary,
                                    )
                                }
                                if (m.description.isNotBlank()) {
                                    PVText(
                                        m.description,
                                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                        color = PVColors.textSecondary,
                                        maxLines = 2,
                                    )
                                }
                            }
                        }

                        if (upd != null) {
                            PVText(
                                upd.message,
                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.sp),
                                color =
                                    when {
                                        upd.canApplyUpdate -> PVColors.accent
                                        upd.hasUpdate && !upd.compatible -> Color(0xFFFFB74D)
                                        else -> PVColors.textTertiary
                                    },
                                maxLines = 3,
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Pill("打开", icons.PlayArrow, white = true, compact = true) {
                                l.openPluginSource(m.id)
                            }
                            if (m.capabilities.auth) {
                                Pill("账号登录", icons.Person, compact = true) {
                                    l.openPluginAuthByPluginId(m.id)
                                }
                            }
                            Pill(
                                if (domainsOpen) "收起权限 (${m.allowedDomains.size})" else "权限域名 (${m.allowedDomains.size})",
                                icons.Info,
                                compact = true,
                            ) {
                                expandedDomainsId = if (domainsOpen) "" else m.id
                            }
                            if (upd?.canApplyUpdate == true) {
                                Pill("应用热更新 v${upd.remoteVersion}", icons.Refresh, white = true, compact = true) {
                                    if (!busyAction) {
                                        busyAction = true
                                        statusBanner = "正在热更新 ${m.name}…"
                                        l.scope.launch {
                                            val res =
                                                withContext(Dispatchers.IO) {
                                                    runCatching { l.applyPluginHotUpdate(m.id) }
                                                }
                                            busyAction = false
                                            res.onSuccess { updated ->
                                                updateResults.remove(m.id)
                                                statusBanner = "已热更新 ${updated.manifest.name} 至 v${updated.manifest.version}"
                                            }.onFailure { err ->
                                                statusBanner = (err as? Failure)?.label ?: "热更新失败：${err.message}"
                                            }
                                        }
                                    }
                                }
                            } else {
                                Pill("检查更新", icons.Refresh, compact = true) {
                                    if (!busyAction) {
                                        busyAction = true
                                        statusBanner = "正在检查 ${m.name} 更新…"
                                        l.scope.launch {
                                            val res =
                                                withContext(Dispatchers.IO) {
                                                    runCatching { l.plugins.checkForUpdate(m.id) }
                                                }
                                            busyAction = false
                                            res.onSuccess { check ->
                                                updateResults[m.id] = check
                                                statusBanner = check.message
                                            }.onFailure { err ->
                                                statusBanner = (err as? Failure)?.label ?: "检查更新失败：${err.message}"
                                            }
                                        }
                                    }
                                }
                            }
                            if (confirmingUninstall) {
                                Pill("确认卸载", icons.Delete, white = true, compact = true) {
                                    confirmUninstallId = ""
                                    l.uninstallPlugin(m.id)
                                    statusBanner = "已彻底卸载 ${m.name} 并清空凭据与缓存"
                                }
                                Pill("取消", compact = true) { confirmUninstallId = "" }
                            } else {
                                Pill("卸载", icons.Delete, compact = true) {
                                    confirmUninstallId = m.id
                                }
                            }
                        }

                        if (domainsOpen) {
                            FlowRow(
                                Modifier.fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White.copy(alpha = 0.045f))
                                    .border(0.5.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                                    .padding(10.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                m.allowedDomains.forEach { domain ->
                                    Box(
                                        Modifier.clip(RoundedCornerShape(6.dp))
                                            .background(Color.White.copy(alpha = 0.08f))
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        PVText(
                                            domain,
                                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = Color.White.copy(alpha = 0.84f),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. Data-driven local catalog (auto-discovered from assets/plugin_catalog/*.pvplugin.json)
        val unaddedCatalog =
            catalog.filter { item ->
                val cur = installed.firstOrNull { it.manifest.id == item.manifest.id }
                cur == null || compareSemver(item.manifest.version, cur.manifest.version) > 0
            }
        if (unaddedCatalog.isNotEmpty()) {
            HairlineHorizontalDivider()
            ObsidianSectionHeader("扩展目录（一键导入）")
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                unaddedCatalog.forEach { item ->
                    val m = item.manifest
                    val already = installed.firstOrNull { it.manifest.id == m.id }
                    val compat = remember(m) { l.plugins.evaluateCompatibility(m) }
                    Row(
                        Modifier.fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.055f))
                            .border(0.65.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            Modifier.size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(m.accentColorLong()).copy(alpha = 0.22f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph(PVIcons.resolvePluginIcon(m.icon), color = Color.White, size = 20.dp)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            PVText(
                                "${m.name}  v${m.version}",
                                style = PicoTheme.typography.titleSmall.copy(
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                            PVText(
                                if (!compat.isCompatible) compat.message
                                else m.description.ifBlank { "动态 JS 插件 · ${m.allowedDomains.size} 个声明域名" },
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                                color = if (!compat.isCompatible) Color(0xFFFFB74D) else PVColors.textSecondary,
                                maxLines = 2,
                            )
                        }
                        Pill(
                            if (!compat.isCompatible) "需更新应用"
                            else if (already != null) "更新并打开"
                            else "安装并启用",
                            if (compat.isCompatible) icons.Add else icons.Info,
                            white = compat.isCompatible,
                            compact = true,
                        ) {
                            if (!compat.isCompatible) {
                                statusBanner = compat.message
                            } else if (!busyAction) {
                                busyAction = true
                                statusBanner = "正在安装 ${m.name}…"
                                l.scope.launch {
                                    val res =
                                        withContext(Dispatchers.IO) {
                                            runCatching { l.installCatalogPluginAndOpen(item) }
                                        }
                                    busyAction = false
                                    res.onFailure { err ->
                                        statusBanner = (err as? Failure)?.label ?: "安装失败：${err.message}"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Install from URL or Local File
        HairlineHorizontalDivider()
        ObsidianSectionHeader("从链接或本地文件安装")
        Field(
            value = urlInput,
            label = "插件 URL（.pvplugin.json / manifest.json / .js）",
            change = { urlInput = it },
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Pill("从 URL 安装", icons.Link, white = true, compact = true) {
                val u = urlInput.trim()
                if (u.isBlank()) {
                    statusBanner = "请输入有效的插件链接"
                } else if (!busyAction) {
                    busyAction = true
                    statusBanner = "正在拉取并校验插件…"
                    l.scope.launch {
                        val res =
                            withContext(Dispatchers.IO) {
                                runCatching { l.installPluginFromUrl(u) }
                            }
                        busyAction = false
                        res.onSuccess { rec ->
                            urlInput = ""
                            statusBanner = "已安装 ${rec.manifest.name} v${rec.manifest.version}"
                        }.onFailure { err ->
                            statusBanner = (err as? Failure)?.label ?: "安装失败：${err.message}"
                        }
                    }
                }
            }
            Pill("导入本地文件", icons.Folder, compact = true) {
                onPickLocalFile()
            }
        }
    }
}

/**
 * Generic `FLAG_SECURE`-protected plugin authentication dialog supporting:
 * - Isolated WebView Login (`method == "webview"`) with allowlist-scoped cookie extraction
 * - Device Code + QR Modal Login (`method == "device_code"`) with polling
 * - Current account summary & sign-out
 */
@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginAuthSheetContent(l: Library) {
    val src =
        l.sources.firstOrNull { it.id == l.activePluginAuthSourceId }
            ?: l.s.takeIf { it.isPlugin }
    if (src == null || !src.isPlugin) {
        PVText("未选择插件来源", style = PicoTheme.typography.bodyMedium, color = PVColors.textSecondary)
        return
    }
    val manifest = remember(src.pluginId, l.installedPlugins) { l.plugins.getInstalled(src.pluginId.orEmpty())?.manifest }
    val client = remember(src.id, l.installedPlugins) { PluginSourceClient(src, l.plugins) }

    val view = LocalView.current
    DisposableEffect(view) {
        val window =
            (view.parent as? androidx.compose.ui.window.DialogWindowProvider)?.window
                ?: (view.context as? android.app.Activity)?.window
        val secure = android.view.WindowManager.LayoutParams.FLAG_SECURE
        val added = window != null && (window.attributes.flags and secure) == 0
        if (added) window?.addFlags(secure)
        onDispose { if (added) window?.clearFlags(secure) }
    }

    var authState by remember(src.id) { mutableStateOf<PluginAuthState?>(null) }
    var session by remember(src.id) { mutableStateOf<PluginAuthSession?>(null) }
    var selectedMethod by remember(src.id) { mutableStateOf("") }
    var status by remember(src.id) { mutableStateOf("正在读取账号状态…") }
    var pollFinished by remember(src.id) { mutableStateOf(false) }
    var attempt by remember(src.id) { mutableIntStateOf(0) }
    var completing by remember(src.id) { mutableStateOf(false) }
    var webViewRef by remember(src.id) { mutableStateOf<WebView?>(null) }

    val availableMethods = remember(manifest) { manifest?.capabilities?.authMethods.orEmpty() }

    LaunchedEffect(src.id, selectedMethod, attempt) {
        pollFinished = false
        session = null
        status = if (selectedMethod == "webview") "正在初始化安全网页登录…" else "正在获取登录信息…"
        try {
            val state = withContext(Dispatchers.IO) { client.authState(verify = true) }
            authState = state
            if (!state.isLoggedIn) {
                if (state.loginExpired) {
                    l.onPluginAuthChanged(src, state)
                }
                status =
                    if (selectedMethod == "webview") "正在加载安全登录页…"
                    else "正在申请设备码与二维码…"
                val sess = withContext(Dispatchers.IO) { client.beginAuth(selectedMethod) }
                session = sess
                status =
                    sess.instructions.ifBlank {
                        if (sess.method == "device_code") "手机扫码后输入设备码确认，完成后自动登录"
                        else "请在下方安全登录窗完成登录，登录成功后将自动同步"
                    }
                if (sess.method == "device_code" && sess.sessionId.isNotBlank()) {
                    var currentIntervalMs = sess.pollIntervalMs.coerceIn(2_000L, 30_000L)
                    val deadlineMs =
                        System.currentTimeMillis() + sess.expiresInSec.coerceIn(60, 3_600) * 1_000L
                    while (System.currentTimeMillis() < deadlineMs) {
                        delay(currentIntervalMs)
                        val poll = withContext(Dispatchers.IO) { client.pollAuth(sess.sessionId) }
                        if (poll.pollIntervalMs >= 2_000L) {
                            currentIntervalMs = poll.pollIntervalMs.coerceIn(2_000L, 60_000L)
                        }
                        when (poll.status.lowercase()) {
                            "authorized", "ok", "success" -> {
                                val nextState =
                                    poll.authState ?: withContext(Dispatchers.IO) { client.authState() }
                                authState = nextState
                                status = ""
                                l.onPluginAuthChanged(src, nextState)
                                return@LaunchedEffect
                            }
                            "expired", "error", "denied" -> {
                                pollFinished = true
                                status = poll.message.ifBlank { "设备码已过期或被取消，请重新获取" }
                                return@LaunchedEffect
                            }
                            else -> {
                                if (poll.message.isNotBlank()) status = poll.message
                            }
                        }
                    }
                    pollFinished = true
                    status = "设备码已超时，请重新获取"
                }
            } else {
                status = ""
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pollFinished = true
            status = (e as? Failure)?.label ?: "登录初始化失败：${e.message.orEmpty()}"
        }
    }

    fun extractScopedCookies(targetUrl: String, sess: PluginAuthSession): Map<String, String> {
        val cm = CookieManager.getInstance()
        val domains =
            (sess.targetCookieDomains + listOfNotNull(runCatching { java.net.URI(targetUrl).host }.getOrNull()))
                .filter { it.isNotBlank() }
                .distinct()
        val allowed = manifest?.allowedDomains.orEmpty()
        val out = linkedMapOf<String, String>()
        domains.forEach { d ->
            val host = d.removePrefix("https://").removePrefix("http://").substringBefore('/')
            if (allowed.isEmpty() || isHostAllowedByPluginManifest(host, allowed)) {
                val rawCookie = cm.getCookie("https://$host/").orEmpty()
                rawCookie.split(';').forEach { pair ->
                    val idx = pair.indexOf('=')
                    if (idx > 0) {
                        val k = pair.substring(0, idx).trim()
                        val v = pair.substring(idx + 1).trim()
                        if (k.isNotEmpty() && v.isNotEmpty()) out[k] = v
                    }
                }
            }
        }
        return out
    }

    fun finalizeWebAuth(url: String, sess: PluginAuthSession) {
        if (completing) return
        val cookies = extractScopedCookies(url, sess)
        if (cookies.isEmpty()) {
            status = "尚未检测到登录凭据，请先完成页面登录"
            return
        }
        completing = true
        status = "正在验证并加密保存登录态…"
        l.scope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching { client.completeWebAuth(cookies, url) }
                }
            completing = false
            res.onSuccess { st ->
                authState = st
                if (st.isLoggedIn) {
                    runCatching {
                        webViewRef?.stopLoading()
                        webViewRef?.loadUrl("about:blank")
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().flush()
                    }
                    l.onPluginAuthChanged(src, st)
                } else {
                    status = "未能确认登录状态，请完成登录后点击「完成同步」"
                }
            }.onFailure { err ->
                status = (err as? Failure)?.label ?: "同步登录态失败：${err.message.orEmpty()}"
            }
        }
    }

    val curState = authState
    if (curState?.isLoggedIn == true) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (curState.avatar.isNotBlank()) {
                    Art(src, curState.avatar, Modifier.size(46.dp).clip(CircleShape))
                } else {
                    Box(
                        Modifier.size(46.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.10f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(PVIcons.resolvePluginIcon(manifest?.icon), color = Color.White, size = 22.dp)
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    PVText(
                        curState.accountName.ifBlank { src.name },
                        style = PicoTheme.typography.titleMedium.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                    )
                    PVText(
                        curState.subtitle.ifBlank { "已登录 · 凭据已加密保存在本机" },
                        style = PicoTheme.typography.bodySmall,
                        color = PVColors.textSecondary,
                    )
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("返回浏览", icons.PlayArrow, white = true, compact = true) {
                    l.cancel()
                    l.choose(src)
                }
                Pill("重新授权", icons.Refresh, compact = true) {
                    l.scope.launch {
                        withContext(Dispatchers.IO) { runCatching { client.signOut() } }
                        val signedOut = PluginAuthState(isLoggedIn = false)
                        authState = signedOut
                        session = null
                        selectedMethod = ""
                        l.onPluginAuthChanged(src, signedOut)
                        attempt++
                    }
                }
                Pill("退出登录", icons.Delete, compact = true) {
                    l.scope.launch {
                        withContext(Dispatchers.IO) { runCatching { client.signOut() } }
                        val signedOut = PluginAuthState(isLoggedIn = false)
                        authState = signedOut
                        session = null
                        selectedMethod = ""
                        l.onPluginAuthChanged(src, signedOut)
                        l.cancel()
                    }
                }
            }
        }
        return
    }

    val sess = session
    val altMethod =
        sess?.alternateMethod?.takeIf { it.isNotBlank() }
            ?: availableMethods.firstOrNull { method ->
                val active = sess?.method ?: selectedMethod.ifBlank { availableMethods.firstOrNull().orEmpty() }
                method != active
            }.orEmpty()

    Column(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (sess != null && sess.method == "device_code" && sess.userCode.isNotBlank()) {
            val qrUrl = sess.verificationUrl.ifBlank { "https://www.google.com/device" }
            val qr = remember(qrUrl) { loginQrImage(qrUrl) }
            Box(
                Modifier.clip(RoundedCornerShape(20.dp))
                    .background(Color(0xFFF6F7FA))
                    .padding(12.dp),
            ) {
                Image(qr, "扫描二维码授权", Modifier.size(196.dp))
            }
            PVText(
                qrUrl.removePrefix("https://").removePrefix("http://"),
                style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                color = Color.White.copy(alpha = 0.82f),
            )
            Box(
                Modifier.clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                PVText(
                    sess.userCode,
                    style = PicoTheme.typography.bodyLarge.copy(
                        fontSize = 28.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 2.5.sp,
                    ),
                    color = Color.White,
                )
            }
            if (status.isNotBlank()) {
                PVText(
                    status,
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 4,
                )
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Pill("重新获取设备码", icons.Refresh, white = pollFinished, compact = true) {
                    attempt++
                }
                if (altMethod == "webview") {
                    Pill("改用网页登录", icons.Link, compact = true) {
                        session = null
                        selectedMethod = "webview"
                        attempt++
                    }
                }
                if (manifest?.capabilities?.guestBrowse == true) {
                    Pill("游客浏览", compact = true) {
                        l.cancel()
                        l.choose(src)
                    }
                }
            }
        } else if (sess != null && sess.loginUrl.isNotBlank()) {
            if (status.isNotBlank()) {
                PVText(
                    status,
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 4,
                )
            }
            LaunchedEffect(sess.loginUrl) {
                while (true) {
                    delay(1_500L)
                    if (completing || authState?.isLoggedIn == true) continue
                    val required = sess.successCookieNames
                    if (required.isNotEmpty()) {
                        val currentUrl = webViewRef?.url ?: sess.loginUrl
                        val found = extractScopedCookies(currentUrl, sess)
                        if (required.any { it in found }) {
                            finalizeWebAuth(currentUrl, sess)
                        }
                    }
                }
            }
            DisposableEffect(sess.loginUrl) {
                onDispose {
                    runCatching {
                        webViewRef?.stopLoading()
                        webViewRef?.loadUrl("about:blank")
                        CookieManager.getInstance().removeAllCookies(null)
                        CookieManager.getInstance().flush()
                        webViewRef?.destroy()
                        webViewRef = null
                    }
                }
            }
            Box(
                Modifier.fillMaxWidth()
                    .height(460.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .border(0.75.dp, Color.White.copy(alpha = 0.16f), RoundedCornerShape(14.dp))
            ) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        CookieManager.getInstance().apply {
                            setAcceptCookie(true)
                            removeAllCookies(null)
                            flush()
                        }
                        WebView(ctx).apply {
                            webViewRef = this
                            isFocusable = true
                            isFocusableInTouchMode = true
                            requestFocus()
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                allowFileAccess = false
                                allowContentAccess = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                userAgentString =
                                    "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
                            }
                            webViewClient =
                                object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                    ): Boolean = false

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        val u = url.orEmpty()
                                        if (u.isBlank() || completing) return
                                        val required = sess.successCookieNames
                                        if (required.isNotEmpty()) {
                                            val found = extractScopedCookies(u, sess)
                                            if (required.any { it in found }) {
                                                finalizeWebAuth(u, sess)
                                            }
                                        }
                                    }
                                }
                            loadUrl(sess.loginUrl)
                        }
                    },
                )
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (altMethod == "device_code") {
                    Pill("改用手机扫码", icons.QrCode, compact = true) {
                        session = null
                        selectedMethod = "device_code"
                        attempt++
                    }
                }
                if (manifest?.capabilities?.guestBrowse == true) {
                    Pill("游客浏览", compact = true) {
                        l.cancel()
                        l.choose(src)
                    }
                }
                Pill("完成同步", icons.Check, white = true, compact = true) {
                    finalizeWebAuth(webViewRef?.url ?: sess.loginUrl, sess)
                }
            }
        } else {
            if (status.isNotBlank()) {
                PVText(
                    status,
                    style = PicoTheme.typography.bodyMediumMultiline.copy(fontSize = 13.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 4,
                )
            }
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (pollFinished) {
                    Pill("重新获取设备码", icons.Refresh, white = true, compact = true) { attempt++ }
                } else {
                    Pill("重试", icons.Refresh, white = true, compact = true) { attempt++ }
                }
                if (altMethod == "webview") {
                    Pill("改用网页登录", icons.Link, compact = true) {
                        session = null
                        selectedMethod = "webview"
                        attempt++
                    }
                } else if (altMethod == "device_code") {
                    Pill("改用手机扫码", icons.QrCode, compact = true) {
                        session = null
                        selectedMethod = "device_code"
                        attempt++
                    }
                }
                if (manifest?.capabilities?.guestBrowse == true) {
                    Pill("游客浏览", compact = true) {
                        l.cancel()
                        l.choose(src)
                    }
                }
            }
        }
    }
}

private fun resolveRailItemIcon(iconKey: String): ImageVector =
    when (iconKey.trim().lowercase()) {
        "history" -> BiliSpatialIcons.History
        "subscriptions", "channels", "person" -> icons.Person
        "watch_later", "clock" -> BiliSpatialIcons.Clock
        "star", "fav", "favorite" -> BiliSpatialIcons.StarFilled
        else -> icons.PlayCircle
    }

/**
 * Generic floating Left Spatial Augment Rail for any `Kind.PLUGIN` tab returning `leftRailItems`.
 * Shares `BrowseLeftRailAugment` & `PersonalRailItem` (strict B3110 OS 6.4 `.clip` order) and
 * pairs with `CinemaMultiWindow.resolveBrowsePlacementOffsetDp(..., hasLeftRail = true)` (`220 dp`).
 */
@Composable
internal fun PluginPersonalRail(l: Library, winH: Dp) {
    val page = l.frame.page
    val railItems = page.leftRailItems
    if (railItems.isEmpty()) return
    val profile = page.profileHeader
    val activeFilter = l.frame.filterId.ifBlank { page.selectedFilterId }.ifBlank { railItems.first().id }
    val manifest = remember(l.s.pluginId, l.installedPlugins) { l.plugins.getInstalled(l.s.pluginId.orEmpty())?.manifest }

    BrowseLeftRailAugment(
        width = 196.dp,
        height = computeBrowseLeftRailHeightDp(winH.value).dp,
        horizontalPad = 12.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 6.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (profile != null && profile.avatar.isNotBlank()) {
                Art(l.s, profile.avatar, Modifier.size(40.dp).clip(CircleShape))
            } else {
                Box(
                    Modifier.size(40.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(PVIcons.resolvePluginIcon(manifest?.icon), color = PVColors.textPrimary, size = 22.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                PVText(
                    profile?.name?.takeIf { it.isNotBlank() } ?: l.s.name,
                    style = PicoTheme.typography.titleSmall.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = PVColors.textPrimary,
                    maxLines = 1,
                )
                PVText(
                    when {
                        profile?.isLoggedIn == true -> profile.sign.ifBlank { "已登录" }
                        manifest?.capabilities?.auth == true -> "游客模式"
                        else -> manifest?.name.orEmpty()
                    },
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                    color = PVColors.textSecondary,
                    maxLines = 1,
                )
            }
        }
        HairlineHorizontalDivider(Modifier.padding(horizontal = 4.dp, vertical = 6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            railItems.forEach { item ->
                val isSelected =
                    activeFilter == item.id ||
                        (item.id == "subscriptions" && activeFilter == "channels")
                PersonalRailItem(
                    label = item.name,
                    selected = isSelected,
                    height = 44.dp,
                    icon = resolveRailItemIcon(item.type.ifBlank { item.id }),
                ) {
                    l.selectFilter(item.id)
                }
            }
        }
        if (manifest?.capabilities?.auth == true) {
            Spacer(Modifier.height(8.dp))
            HairlineHorizontalDivider(Modifier.padding(horizontal = 4.dp))
            Spacer(Modifier.height(8.dp))
            val authBtnGroup = remember { SpatialHoverEffectGroup.obtain() }
            val authBtnShape = RoundedCornerShape(10.dp)
            val authLabel = if (profile?.isLoggedIn == true) "账号管理" else "登录账号"
            Box(
                Modifier.fillMaxWidth()
                    .height(38.dp)
                    .spatialHoverEffectGroup(authBtnGroup)
                    .clip(authBtnShape)
                    .silentClick(authLabel) { l.openPluginAuth(l.s) },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier.matchParentSize()
                        .clip(authBtnShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.16f), authBtnShape)
                )
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .clip(authBtnShape)
                        .background(Color.White.copy(alpha = 0.14f))
                )
                PVText(
                    authLabel,
                    style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                    color = Color.White.copy(alpha = 0.92f),
                )
            }
        }
    }
}

/**
 * Platform-agnostic creator / channel banner for `Kind.PLUGIN` channel pages (`ch:<channelId>`).
 * Displays HD avatar, subscriber/description metadata, and a live Subscribe/Subscribed toggle
 * when the plugin declares `capabilities.interactions = true`.
 */
@Composable
internal fun PluginChannelHeader(
    l: Library,
    channelId: String,
    header: AccountProfileHeader,
    initialInteractions: PluginInteractionState? = null,
) {
    val client = remember(l.s.id, l.installedPlugins) { PluginSourceClient(l.s, l.plugins) }
    val caps = remember(l.s.id, l.installedPlugins) { client.capabilities() }
    var interaction by remember(l.s.id, channelId, initialInteractions) { mutableStateOf(initialInteractions) }
    var actionBusy by remember(l.s.id, channelId) { mutableStateOf(false) }
    var feedback by remember(l.s.id, channelId) { mutableStateOf("") }

    LaunchedEffect(l.s.id, channelId, caps.interactions) {
        if (caps.interactions && interaction == null) {
            val loaded = withContext(Dispatchers.IO) { runCatching { client.getInteractions(channelId = channelId) }.getOrNull() }
            if (loaded != null) interaction = loaded
        }
    }

    Row(
        Modifier.fillMaxWidth()
            .padding(horizontal = 36.dp, vertical = 10.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.055f))
            .border(0.65.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(18.dp))
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (header.avatar.isNotBlank()) {
            Art(l.s, header.avatar, Modifier.size(56.dp).clip(CircleShape))
        } else {
            Box(
                Modifier.size(56.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.09f)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(icons.Person, color = PVColors.textPrimary, size = 28.dp)
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            PVText(
                header.name.ifBlank { "创作者频道" },
                style = PicoTheme.typography.titleLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold),
                color = PVColors.textPrimary,
                maxLines = 1,
            )
            val subText =
                listOfNotNull(
                    interaction?.subscriberCountText?.takeIf { it.isNotBlank() },
                    header.sign.takeIf { it.isNotBlank() && it != interaction?.subscriberCountText },
                ).joinToString("  ·  ")
            if (subText.isNotBlank()) {
                PVText(
                    subText,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 12.5.sp),
                    color = PVColors.textSecondary,
                    maxLines = 2,
                )
            }
            if (feedback.isNotBlank()) {
                PVText(
                    feedback,
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                    color = PVColors.accent,
                    maxLines = 1,
                )
            }
        }
        if (caps.interactions && (interaction?.canSubscribe != false)) {
            val subscribed = interaction?.subscribed == true
            Pill(
                name = if (actionBusy) "处理中…" else if (subscribed) "已订阅" else "订阅",
                icon = if (subscribed) icons.Check else icons.Add,
                white = !subscribed,
                compact = true,
            ) {
                if (!actionBusy) {
                    actionBusy = true
                    feedback = ""
                    l.scope.launch {
                        val res =
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    client.performAction(
                                        action = "subscribe",
                                        channelId = interaction?.channelId?.ifBlank { channelId } ?: channelId,
                                        active = !subscribed,
                                    )
                                }
                            }
                        actionBusy = false
                        res.onSuccess { act ->
                            if (act.state != null) interaction = act.state
                            if (act.requiresAuth) {
                                feedback = act.message.ifBlank { "请先登录账号以订阅频道" }
                                l.openPluginAuth(l.s)
                            } else if (act.message.isNotBlank()) {
                                feedback = act.message
                            }
                        }.onFailure { err ->
                            feedback = (err as? Failure)?.label ?: err.message.orEmpty()
                        }
                    }
                }
            }
        }
    }
}

/**
 * Resolves whether a plugin social action (`like` / `unlike` / `save` / `subscribe`) should display
 * a transient feedback toast:
 * - Ordinary successful actions (`ok && !requiresAuth`) return `""` because the active button state
 *   + 3D spatial burst animation already provides immediate tactile feedback (matching Bilibili,
 *   avoiding awkward small text lines underneath action pills).
 * - Only auth-required prompts or real errors emit a concise user-facing message.
 */
internal fun resolvePluginActionFeedbackMessage(
    action: String,
    ok: Boolean,
    requiresAuth: Boolean,
    rawMessage: String,
): String {
    if (requiresAuth) {
        return rawMessage.trim().ifBlank { "请先登录账号后再执行此操作" }
    }
    if (!ok) {
        return rawMessage.trim().ifBlank { "操作失败，请稍后重试" }
    }
    return ""
}

/**
 * Adjusts an optional comment like-count label optimistically when toggling like state:
 * - Pure integer strings (`""`, `"0"`, `"842"`) increment/decrement by 1 cleanly.
 * - Compact suffixed strings (`"1.2万"`, `"3.6K"`) stay intact to avoid misleading rounding.
 */
internal fun adjustPluginCommentLikeCount(
    baseText: String,
    wasLiked: Boolean,
    nextLiked: Boolean,
): String {
    if (wasLiked == nextLiked) return baseText
    val clean = baseText.trim()
    val delta = if (nextLiked) 1 else -1
    if (clean.isEmpty()) return if (nextLiked) "1" else ""
    val normalizedDigits = clean.replace(",", "")
    val parsed = normalizedDigits.toLongOrNull() ?: return clean
    val nextVal = (parsed + delta).coerceAtLeast(0L)
    return if (nextVal <= 0L) "" else nextVal.toString()
}

/**
 * Tactile single-tap comment like pill for `Kind.PLUGIN` matching `BiliReplyLikeButton` 1:1:
 * - Reuses `LocalReplyLikeBurstHost` (`ReplyLikeBurstHostBox`) + `SpatialActionIcon` + `SpatialActionBurstLayer`
 * - Zero layout inflation, zero clipping, and strict B3110 OS 6.4 `.spatialHoverEffectGroup -> .clip -> .silentClick`
 */
@Composable
internal fun PluginCommentLikeButton(
    likeCountText: String,
    liked: Boolean,
    compact: Boolean = false,
    onClick: () -> Unit,
) {
    val ctx = LocalContext.current
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = CircleShape
    val burstHost = LocalReplyLikeBurstHost.current
    var buttonCenterInRoot by remember { mutableStateOf<Offset?>(null) }
    var prevLiked by remember { mutableStateOf(liked) }
    var burstSeq by remember { mutableIntStateOf(0) }
    LaunchedEffect(liked) {
        if (!prevLiked && liked) {
            burstSeq++
            val center = buttonCenterInRoot
            if (burstHost != null && center != null) {
                burstHost(center)
            }
        } else if (prevLiked && !liked) {
            SpatialSoundEngine.play(ctx, SpatialSoundKind.UNDO_SOFT)
        }
        prevLiked = liked
    }
    val likeTint = Color(0xFFFF5C8A)
    Box(
        Modifier.heightIn(min = if (compact) 28.dp else 32.dp)
            .onGloballyPositioned { coords ->
                buttonCenterInRoot = coords.boundsInRoot().center
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = if (compact) 28.dp else 32.dp)
                .spatialHoverEffectGroup(group)
                .clip(shape)
                .silentClick(if (liked) "取消点赞评论" else "点赞评论", onClick),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.matchParentSize()
                    .background(
                        if (liked) Color.White.copy(alpha = 0.13f)
                        else Color.White.copy(alpha = 0.04f),
                        shape,
                    )
                    .border(
                        if (liked) 0.75.dp else 0.5.dp,
                        if (liked) Color.White.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.10f),
                        shape,
                    )
            )
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .background(Color.White.copy(alpha = 0.11f), shape)
                    .border(0.75.dp, Color.White.copy(alpha = 0.28f), shape)
            )
            Row(
                Modifier.padding(horizontal = if (compact) 7.dp else 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SpatialActionIcon(
                    icon = PVIcons.ThumbUpSmall,
                    color = if (liked) likeTint else PVColors.textTertiary,
                    size = if (compact) 12.dp else 13.dp,
                    kind = SpatialActionKind.LIKE_THUMB,
                    triggerSeq = burstSeq,
                )
                if (likeCountText.isNotBlank() || liked) {
                    PVText(
                        likeCountText.ifBlank { "1" },
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = if (compact) 10.5.sp else 11.5.sp,
                                fontWeight = if (liked) FontWeight.SemiBold else FontWeight.Normal,
                                fontFeatureSettings = "tnum",
                            ),
                        color = if (liked) Color.White else PVColors.textTertiary,
                    )
                }
            }
        }
        if (burstHost == null) {
            SpatialActionBurstLayer(
                kind = SpatialActionKind.LIKE_THUMB,
                triggerSeq = burstSeq,
                heroIcon = PVIcons.ThumbUpSmall,
                compact = true,
                micro = true,
                anchorWindowCenterPx = null,
            )
        }
    }
}

/**
 * PureVideo v1.0.52-aligned spatial video detail view for `Kind.PLUGIN` items (100% parity with
 * `BiliUgcDetailView`):
 * - Reuses `VideoDetailBackButton`, `VideoDetailTitle`, `VideoDetailCover`, `VideoDetailSectionHeader`,
 *   `ExpandableDetailDescription` & `DetailDescriptionSheet`
 * - Top-aligned split row, clickable creator chip, resume/restart pills, Bilibili-parity spatial
 *   like burst pill (`BiliInteractionPill`), horizontal related recommendations, horizontal 4-card
 *   hot comments preview row (`评论 · 查看全部 >`), and `ObsidianSheet` spatial comments modal
 *   with sort toggle, comment like burst, and expandable `楼中楼` sub-replies
 * - Strict B3110 OS 6.4 hover `.clip` ordering across every interactive control
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginVideoDetailView(
    l: Library,
    hero: Entry,
    sections: List<Section>,
    winW: Dp,
    winH: Dp = 900.dp,
    initialInteractions: PluginInteractionState? = null,
) {
    val frame = l.frame
    val client = remember(l.s.id, l.installedPlugins) { PluginSourceClient(l.s, l.plugins) }
    val caps = remember(l.s.id, l.installedPlugins) { client.capabilities() }
    val showComments = caps.comments && hero.itemType != "Live"

    var previewComments by remember(l.s.id, hero.id) { mutableStateOf(listOf<PluginComment>()) }
    var commentsTotal by remember(l.s.id, hero.id) { mutableStateOf("") }
    var commentsSortOptions by remember(l.s.id, hero.id) { mutableStateOf(listOf<PluginSortOption>()) }
    var commentsDisabled by remember(l.s.id, hero.id) { mutableStateOf(false) }
    var commentsPreviewLoading by remember(l.s.id, hero.id) { mutableStateOf(false) }
    var commentsSheetOpen by remember(l.s.id, hero.id) { mutableStateOf(false) }
    var detailToast by remember(l.s.id, hero.id) { mutableStateOf("") }

    LaunchedEffect(detailToast) {
        if (detailToast.isNotBlank()) {
            delay(2_200L)
            detailToast = ""
        }
    }

    LaunchedEffect(l.s.id, hero.id, showComments) {
        if (!showComments) return@LaunchedEffect
        commentsPreviewLoading = true
        val res =
            withContext(Dispatchers.IO) {
                runCatching { client.getComments(itemId = hero.id, sort = "top", cursor = "") }
            }
        commentsPreviewLoading = false
        res.onSuccess { page ->
            if (page.sortOptions.isNotEmpty()) commentsSortOptions = page.sortOptions
            if (page.totalText.isNotBlank()) commentsTotal = page.totalText
            commentsDisabled = page.commentsDisabled
            previewComments = page.items
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize(),
            state = frame.scroll,
            contentPadding = PaddingValues(top = 20.dp, bottom = 46.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            item(key = "plugin_detail_back") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    VideoDetailBackButton { l.back() }
                    if (detailToast.isNotBlank()) {
                        Box(
                            Modifier.clip(CircleShape)
                                .background(Color(0xCC0D0F14))
                                .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                                .padding(horizontal = 16.dp, vertical = 7.dp)
                        ) {
                            PVText(
                                detailToast,
                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                color = Color.White.copy(alpha = 0.94f),
                            )
                        }
                    }
                }
            }
            item(key = "plugin_detail_header_${hero.id}") {
                PluginVideoDetailHeader(
                    l = l,
                    hero = hero,
                    winW = winW,
                    client = client,
                    caps = caps,
                    initialInteractions = initialInteractions,
                    onFeedbackToast = { msg -> detailToast = msg },
                )
            }
            itemsIndexed(sections) { index, section ->
                if (section.entries.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        VideoDetailSectionHeader(section.name.ifBlank { "推荐" })
                        LazyRow(
                            state = frame.horizontal.getOrPut(index) { LazyListState() },
                            contentPadding = PaddingValues(horizontal = 42.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            items(section.entries, key = { "${index}:${it.id}" }) { video ->
                                MediaCard(l, video, section, Modifier.width(276.dp))
                            }
                        }
                    }
                }
            }
            // Hot Comments Preview Row (`评论 · 查看全部 >` + up to 4 horizontal frosted-glass cards,
            // tapping opens Bilibili-parity `ObsidianSheet` spatial comments modal!)
            if (showComments) {
                item(key = "plugin_detail_comments_preview_${hero.id}") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val headerHover = remember { SpatialHoverEffectGroup.obtain() }
                        val headerShape = CircleShape
                        Box(
                            Modifier.padding(horizontal = 42.dp)
                                .heightIn(min = 42.dp)
                                .spatialHoverEffectGroup(headerHover)
                                .clip(headerShape)
                                .silentClick("查看全部评论") { commentsSheetOpen = true }
                                .spatialHoverEffect {
                                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                        scale(if (it.isActive) 1.035f else 1f)
                                    }
                                },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Box(
                                Modifier.matchParentSize()
                                    .clip(headerShape)
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .border(0.65.dp, Color.White.copy(alpha = 0.12f), headerShape)
                            )
                            Box(
                                Modifier.matchParentSize()
                                    .spatialHoverEffect {
                                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                            alpha(if (it.isActive) 1f else 0f)
                                        }
                                    }
                                    .clip(headerShape)
                                    .background(Color.White.copy(alpha = 0.16f))
                                    .border(0.95.dp, Color.White.copy(alpha = 0.36f), headerShape)
                            )
                            Row(
                                Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                PVText(
                                    "评论",
                                    style = PicoTheme.typography.headlineMedium.copy(fontSize = 17.5.sp, fontWeight = FontWeight.SemiBold),
                                )
                                if (commentsTotal.isNotBlank()) {
                                    PVText(
                                        commentsTotal,
                                        style = PicoTheme.typography.labelLarge.copy(fontSize = 13.sp, fontFeatureSettings = "tnum"),
                                        color = PVColors.textSecondary,
                                    )
                                }
                                if (!commentsDisabled) {
                                    PVText(
                                        "查看全部",
                                        style = PicoTheme.typography.labelMedium.copy(fontSize = 12.5.sp, fontWeight = FontWeight.Medium),
                                        color = Color.White.copy(alpha = 0.68f),
                                    )
                                    Glyph(icons.KeyboardArrowRight, color = Color.White.copy(alpha = 0.85f), size = 18.dp)
                                }
                            }
                        }

                        when {
                            commentsDisabled -> {
                                PVText(
                                    "该视频已关闭评论",
                                    modifier = Modifier.padding(horizontal = 42.dp),
                                    style = PicoTheme.typography.bodyMedium,
                                    color = PVColors.textTertiary,
                                )
                            }
                            previewComments.isNotEmpty() -> {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 42.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    items(previewComments.take(4), key = { "hot_pc_${it.id}" }) { c ->
                                        PluginCommentPreviewCard(l.s, c) {
                                            commentsSheetOpen = true
                                        }
                                    }
                                }
                            }
                            commentsPreviewLoading -> {
                                Row(
                                    Modifier.padding(horizontal = 42.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    CometSpinner(size = 15.dp, strokeWidth = 1.9.dp)
                                    PVText("正在加载热门评论…", style = PicoTheme.typography.bodySmall, color = PVColors.textSecondary)
                                }
                            }
                            else -> {
                                val emptyHover = remember { SpatialHoverEffectGroup.obtain() }
                                val emptyShape = RoundedCornerShape(14.dp)
                                Box(
                                    Modifier.padding(horizontal = 42.dp)
                                        .spatialHoverEffectGroup(emptyHover)
                                        .clip(emptyShape)
                                        .silentClick("查看全部评论") { commentsSheetOpen = true }
                                        .spatialHoverEffect {
                                            animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                                scale(if (it.isActive) 1.025f else 1f)
                                            }
                                        }
                                ) {
                                    Box(
                                        Modifier.matchParentSize()
                                            .clip(emptyShape)
                                            .background(Color.White.copy(alpha = 0.06f))
                                            .border(0.65.dp, Color.White.copy(alpha = 0.13f), emptyShape)
                                    )
                                    Box(
                                        Modifier.matchParentSize()
                                            .spatialHoverEffect {
                                                animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                                                    alpha(if (it.isActive) 1f else 0f)
                                                }
                                            }
                                            .clip(emptyShape)
                                            .background(Color.White.copy(alpha = 0.15f))
                                            .border(0.95.dp, Color.White.copy(alpha = 0.34f), emptyShape)
                                    )
                                    Row(
                                        Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        PVText(
                                            "轻触查看全部评论",
                                            style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp),
                                            color = Color.White.copy(alpha = 0.86f),
                                        )
                                        Glyph(icons.KeyboardArrowRight, color = PVColors.textSecondary, size = 18.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (commentsSheetOpen && showComments) {
            PluginDetailCommentsSheet(
                l = l,
                client = client,
                itemId = hero.id,
                winW = winW,
                winH = winH,
                initialTotal = commentsTotal,
                initialComments = previewComments,
                initialSortOptions = commentsSortOptions,
                onDismiss = { commentsSheetOpen = false },
            )
        }
    }
}

@Composable
private fun PluginCommentPreviewCard(
    s: SourceInstance,
    comment: PluginComment,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(16.dp)
    Box(
        Modifier.width(292.dp)
            .height(132.dp)
            .spatialHoverEffectGroup(group)
            .clip(shape)
            .silentClick("${comment.authorName} 的评论", onClick)
            .spatialHoverEffect {
                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.025f else 1f)
                }
            }
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.06f))
                .border(0.7.dp, Color.White.copy(alpha = 0.13f), shape)
        )
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.11f))
                .border(1.dp, Color.White.copy(alpha = 0.30f), shape)
        )
        Column(
            Modifier.fillMaxSize().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    Modifier.size(26.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.5.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                ) {
                    if (comment.authorAvatar.isNotBlank()) {
                        Art(s, comment.authorAvatar, Modifier.fillMaxSize())
                    } else {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Glyph(icons.Person, color = PVColors.textSecondary, size = 14.dp)
                        }
                    }
                }
                PVText(
                    comment.authorName.ifBlank { "用户" },
                    modifier = Modifier.weight(1f),
                    style = PicoTheme.typography.labelLarge.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                    color = PVColors.textPrimary,
                )
                if (comment.likeCountText.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Glyph(PVIcons.ThumbUpSmall, color = PVColors.textTertiary, size = 12.dp)
                        PVText(
                            comment.likeCountText,
                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp, fontFeatureSettings = "tnum"),
                            color = PVColors.textTertiary,
                        )
                    }
                }
            }
            Text(
                text = comment.content,
                color = Color.White.copy(alpha = 0.84f),
                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.5.sp),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * Spatial Comments Modal Sheet (`ObsidianSheet`) for `Kind.PLUGIN` detail pages, 100% aligned with
 * `BiliDetailCommentsSheet` (`BiliDetail.kt`):
 * - Shared width/height sizing (`resolveBiliCommentsSheetWidthDp` / `resolveBiliCommentsSheetContentHeightDp`)
 * - Header segmented sort toggle (`热门` / `最新`), `ReplyLikeBurstHostBox` unclipped comment like bursts,
 *   indented `楼中楼` sub-replies, and smooth auto-pagination
 */
@Composable
private fun PluginDetailCommentsSheet(
    l: Library,
    client: PluginSourceClient,
    itemId: String,
    winW: Dp,
    winH: Dp,
    initialTotal: String,
    initialComments: List<PluginComment>,
    initialSortOptions: List<PluginSortOption>,
    onDismiss: () -> Unit,
) {
    val sortOptions =
        remember(initialSortOptions) {
            initialSortOptions.ifEmpty {
                listOf(PluginSortOption("top", "最热"), PluginSortOption("newest", "最新"))
            }
        }
    var activeSort by remember { mutableStateOf(sortOptions.first().id) }
    var comments by remember { mutableStateOf(initialComments) }
    var totalText by remember { mutableStateOf(initialTotal) }
    var cursor by remember { mutableStateOf("") }
    var hasMore by remember { mutableStateOf(false) }
    var disabled by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    val expandedSubs = remember { mutableStateMapOf<String, List<PluginComment>>() }
    val subCursors = remember { mutableStateMapOf<String, String>() }
    val subLoading = remember { mutableStateMapOf<String, Boolean>() }
    val likingIds = remember { mutableStateMapOf<String, Boolean>() }
    var overlayToast by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val sheetScope = rememberCoroutineScope()
    var fetchJob by remember { mutableStateOf<Job?>(null) }
    var fetchGen by remember { mutableIntStateOf(0) }
    var hasLoadedOnce by remember { mutableStateOf(false) }

    LaunchedEffect(overlayToast) {
        if (overlayToast.isNotBlank()) {
            delay(2_000L)
            overlayToast = ""
        }
    }

    fun toggleSheetCommentLike(target: PluginComment, parentId: String? = null) {
        if (likingIds[target.id] == true) return
        val nextLiked = !target.liked
        val updated =
            target.copy(
                liked = nextLiked,
                likeCountText = adjustPluginCommentLikeCount(target.likeCountText, target.liked, nextLiked),
            )
        fun replace(item: PluginComment) {
            if (parentId == null) {
                comments = comments.map { if (it.id == item.id) item else it }
            } else {
                val cur = expandedSubs[parentId] ?: return
                expandedSubs[parentId] = cur.map { if (it.id == item.id) item else it }
            }
        }
        replace(updated)
        likingIds[target.id] = true
        sheetScope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching {
                        client.performAction(
                            action = "like_comment",
                            itemId = itemId,
                            channelId = target.id,
                            active = nextLiked,
                        )
                    }
                }
            res.onSuccess { act ->
                if (act.requiresAuth) {
                    replace(target)
                    overlayToast = act.message.ifBlank { "请先登录账号后再点赞评论" }
                } else if (!act.ok && act.message.isNotBlank() && !act.message.contains("不支持")) {
                    replace(target)
                    overlayToast = act.message
                }
            }
            likingIds.remove(target.id)
        }
    }

    fun fetchPage(reset: Boolean, clearExisting: Boolean = false) {
        if (!reset && (loading || !hasMore || cursor.isBlank())) return
        val targetSort = activeSort
        val reqCursor = if (reset) "" else cursor
        val gen = if (reset) ++fetchGen else fetchGen
        if (reset) {
            fetchJob?.cancel()
            if (clearExisting) {
                comments = emptyList()
            }
            expandedSubs.clear()
            subCursors.clear()
            subLoading.clear()
            errorMsg = ""
            hasMore = false
            cursor = ""
            if (clearExisting) {
                sheetScope.launch { listState.scrollToItem(0) }
            }
        }
        loading = true
        fetchJob =
            sheetScope.launch {
                try {
                    val page =
                        withContext(Dispatchers.IO) {
                            client.getComments(itemId = itemId, sort = targetSort, cursor = reqCursor)
                        }
                    if (fetchGen == gen && activeSort == targetSort) {
                        if (page.totalText.isNotBlank()) totalText = page.totalText
                        disabled = page.commentsDisabled
                        comments =
                            if (reset) page.items
                            else {
                                val seen = comments.mapTo(HashSet()) { it.id }
                                comments + page.items.filter { seen.add(it.id) }
                            }
                        cursor = page.cursor
                        hasMore = page.hasMore && page.cursor.isNotBlank()
                        errorMsg = ""
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (fetchGen == gen && activeSort == targetSort) {
                        errorMsg = (e as? Failure)?.label ?: "评论加载失败"
                    }
                } finally {
                    if (fetchGen == gen) {
                        loading = false
                    }
                }
            }
    }

    fun fetchSubReplies(comment: PluginComment, more: Boolean) {
        if (subLoading[comment.id] == true) return
        val reqCur = if (more) subCursors[comment.id].orEmpty() else comment.replyCursor
        if (reqCur.isBlank()) return
        subLoading[comment.id] = true
        sheetScope.launch {
            try {
                val page =
                    withContext(Dispatchers.IO) {
                        client.getCommentReplies(itemId = itemId, commentId = comment.id, cursor = reqCur)
                    }
                val prev = if (more) expandedSubs[comment.id].orEmpty() else emptyList()
                val seen = prev.mapTo(HashSet()) { it.id }
                expandedSubs[comment.id] = prev + page.items.filter { seen.add(it.id) }
                subCursors[comment.id] = if (page.hasMore) page.cursor else ""
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore transient sub-reply errors
            } finally {
                subLoading[comment.id] = false
            }
        }
    }

    LaunchedEffect(itemId, activeSort) {
        val clearNow = hasLoadedOnce || activeSort != sortOptions.first().id
        hasLoadedOnce = true
        fetchPage(reset = true, clearExisting = clearNow)
    }

    LaunchedEffect(listState, hasMore, loading, comments.size) {
        snapshotFlow {
                val info = listState.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: 0
                val count = info.totalItemsCount
                count > 0 && lastVis >= count - 3
            }
            .collect { nearEnd ->
                if (nearEnd && hasMore && !loading) {
                    fetchPage(reset = false)
                }
            }
    }

    val sheetWidth = resolveBiliCommentsSheetWidthDp(winW.value).dp
    val contentHeight = resolveBiliCommentsSheetContentHeightDp(winH.value).dp
    val selectedSortIdx = sortOptions.indexOfFirst { it.id == activeSort }.coerceAtLeast(0)

    ObsidianSheet(
        title = "评论",
        onDismissRequest = onDismiss,
        width = sheetWidth,
        headerContent = {
            Row(
                Modifier.align(Alignment.CenterStart).padding(end = 200.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PVText(
                    "评论",
                    style =
                        PicoTheme.typography.headlineMedium.copy(
                            fontSize = 19.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.2).sp,
                        ),
                )
                if (totalText.isNotBlank()) {
                    PVText(
                        totalText,
                        style =
                            PicoTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        color = PVColors.textTertiary,
                    )
                }
                if (overlayToast.isNotBlank()) {
                    PVText(
                        overlayToast,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                        color = PVColors.accent,
                        maxLines = 1,
                    )
                }
            }
            if (sortOptions.size > 1 && !disabled) {
                ObsidianSegmentedControl(
                    options = sortOptions.map { it.label },
                    selectedIndex = selectedSortIdx,
                    onSelect = { idx ->
                        val nextId = sortOptions.getOrNull(idx)?.id ?: return@ObsidianSegmentedControl
                        if (activeSort != nextId) {
                            activeSort = nextId
                        }
                    },
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 46.dp).width(142.dp),
                )
            }
        },
    ) {
        ReplyLikeBurstHostBox(Modifier.fillMaxWidth().height(contentHeight)) {
            when {
                disabled -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PVText(
                            "该视频已关闭评论",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
                loading && comments.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CometSpinner(size = 18.dp)
                            PVText(
                                if (activeSort == "newest") "正在加载最新评论…" else "正在加载热门评论…",
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                                color = PVColors.textSecondary,
                            )
                        }
                    }
                }
                errorMsg.isNotBlank() && comments.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            PVText(errorMsg, color = PVColors.textSecondary)
                            Pill("重试", icons.Refresh, compact = true) { fetchPage(reset = true, clearExisting = true) }
                        }
                    }
                }
                comments.isEmpty() -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        PVText(
                            "暂无评论",
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 13.5.sp),
                            color = PVColors.textTertiary,
                        )
                    }
                }
                else -> {
                    LazyColumn(
                        Modifier.fillMaxSize(),
                        state = listState,
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        itemsIndexed(comments, key = { _, it -> "full_pc_${it.id}" }) { idx, comment ->
                            if (idx > 0) {
                                HairlineHorizontalDivider(Modifier.padding(vertical = 14.dp))
                            }
                            PluginDetailCommentRow(
                                s = l.s,
                                comment = comment,
                                expandedSubs = expandedSubs[comment.id],
                                subLoading = subLoading[comment.id] == true,
                                subHasMore = !subCursors[comment.id].isNullOrBlank(),
                                onLikeComment = { toggleSheetCommentLike(comment) },
                                onLikeSubReply = { sub -> toggleSheetCommentLike(sub, parentId = comment.id) },
                                onExpandSubs = { fetchSubReplies(comment, more = false) },
                                onLoadMoreSubs = { fetchSubReplies(comment, more = true) },
                                onCollapseSubs = {
                                    expandedSubs.remove(comment.id)
                                    subCursors.remove(comment.id)
                                },
                            )
                        }

                        if (hasMore) {
                            item(key = "full_pc_more") {
                                Box(
                                    Modifier.fillMaxWidth().padding(vertical = 14.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (loading) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            CometSpinner(size = 16.dp)
                                            PVText(
                                                "正在加载更多评论…",
                                                style = PicoTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                                color = PVColors.textTertiary,
                                            )
                                        }
                                    } else {
                                        Pill("加载更多评论", icons.Refresh, compact = true) {
                                            fetchPage(reset = false)
                                        }
                                    }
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
private fun PluginDetailCommentRow(
    s: SourceInstance,
    comment: PluginComment,
    expandedSubs: List<PluginComment>?,
    subLoading: Boolean,
    subHasMore: Boolean,
    onLikeComment: () -> Unit,
    onLikeSubReply: (PluginComment) -> Unit,
    onExpandSubs: () -> Unit,
    onLoadMoreSubs: () -> Unit,
    onCollapseSubs: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                Modifier.size(32.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.18f), CircleShape)
            ) {
                if (comment.authorAvatar.isNotBlank()) {
                    Art(s, comment.authorAvatar, Modifier.fillMaxSize())
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Glyph(icons.Person, color = PVColors.textSecondary, size = 16.dp)
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PVText(
                        comment.authorName.ifBlank { "用户" },
                        style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.isPinned) {
                        CommentMicroTag("置顶", PVColors.accent)
                    }
                    if (comment.isCreator) {
                        CommentMicroTag("作者", Color(0xFF7BB7FF))
                    } else if (comment.authorBadge.isNotBlank()) {
                        CommentMicroTag(comment.authorBadge, Color.White.copy(alpha = 0.72f))
                    }
                }
                if (comment.publishedText.isNotBlank()) {
                    PVText(
                        comment.publishedText,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                        color = PVColors.textMuted,
                    )
                }
            }
            PluginCommentLikeButton(
                likeCountText = comment.likeCountText,
                liked = comment.liked,
                onClick = onLikeComment,
            )
        }

        Text(
            text = comment.content,
            modifier = Modifier.padding(start = 42.dp),
            color = Color.White.copy(alpha = 0.90f),
            style = PicoTheme.typography.bodyMedium.copy(fontSize = 14.sp, lineHeight = 20.5.sp),
        )

        if (expandedSubs != null) {
            Row(
                Modifier.padding(start = 42.dp, top = 4.dp).fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    Modifier.width(1.5.dp)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.18f))
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    expandedSubs.forEach { sub ->
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    PVText(
                                        sub.authorName.ifBlank { "用户" },
                                        style = PicoTheme.typography.labelLarge.copy(fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold),
                                        color = if (sub.isCreator) Color(0xFF9AC7FF) else PVColors.textSecondary,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (sub.isCreator) {
                                        CommentMicroTag("作者", Color(0xFF7BB7FF))
                                    }
                                }
                                PluginCommentLikeButton(
                                    likeCountText = sub.likeCountText,
                                    liked = sub.liked,
                                    compact = true,
                                    onClick = { onLikeSubReply(sub) },
                                )
                            }
                            Text(
                                text = sub.content,
                                color = Color.White.copy(alpha = 0.84f),
                                style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.5.sp),
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        if (subHasMore) {
                            CommentLinkButton(
                                label = if (subLoading) "加载中…" else "加载更多回复",
                                onClick = onLoadMoreSubs,
                            )
                        }
                        CommentLinkButton(
                            label = "收起回复",
                            color = PVColors.textTertiary,
                            onClick = onCollapseSubs,
                        )
                    }
                }
            }
        } else if (comment.replyCount > 0 && comment.replyCursor.isNotBlank()) {
            Box(Modifier.padding(start = 42.dp, top = 2.dp)) {
                CommentLinkButton(
                    label = if (subLoading) "正在展开回复…" else "查看全部 ${comment.replyCount} 条回复 ›",
                    onClick = onExpandSubs,
                )
            }
        }
    }
}

@Composable
internal fun PluginCommentCard(
    source: SourceInstance,
    comment: PluginComment,
    subReplies: List<PluginComment>,
    hasMoreSubReplies: Boolean,
    subLoading: Boolean,
    onExpandReplies: () -> Unit,
    onLoadMoreReplies: () -> Unit,
    onCollapseReplies: () -> Unit,
    onLikeComment: (() -> Unit)? = null,
    onLikeSubReply: ((PluginComment) -> Unit)? = null,
    compact: Boolean = false,
) {
    Column(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 12.dp else 14.dp))
            .background(Color.White.copy(alpha = 0.045f))
            .border(0.5.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(if (compact) 12.dp else 14.dp))
            .padding(horizontal = if (compact) 12.dp else 14.dp, vertical = if (compact) 10.dp else 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (comment.authorAvatar.isNotBlank()) {
                Art(source, comment.authorAvatar, Modifier.size(if (compact) 24.dp else 28.dp).clip(CircleShape))
            } else {
                Box(
                    Modifier.size(if (compact) 24.dp else 28.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.09f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(icons.Person, color = PVColors.textSecondary, size = 14.dp)
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PVText(
                        comment.authorName.ifBlank { "用户" },
                        style = PicoTheme.typography.labelLarge.copy(
                            fontSize = if (compact) 12.5.sp else 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = if (comment.isCreator) Color.White else PVColors.textPrimary,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (comment.isPinned) {
                        CommentMicroTag("置顶", Color(0xFFFFD54F))
                    }
                    if (comment.isCreator) {
                        CommentMicroTag("作者", Color(0xFF7BB7FF))
                    } else if (comment.authorBadge.isNotBlank()) {
                        CommentMicroTag(comment.authorBadge, Color.White.copy(alpha = 0.72f))
                    }
                }
                if (comment.publishedText.isNotBlank()) {
                    PVText(
                        comment.publishedText,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                        color = PVColors.textMuted,
                        maxLines = 1,
                    )
                }
            }
            if (onLikeComment != null) {
                PluginCommentLikeButton(
                    likeCountText = comment.likeCountText,
                    liked = comment.liked,
                    compact = compact,
                    onClick = onLikeComment,
                )
            }
        }
        PVText(
            comment.content,
            style = PicoTheme.typography.bodyMediumMultiline.copy(
                fontSize = if (compact) 12.5.sp else 13.5.sp,
                lineHeight = if (compact) 18.5.sp else 20.sp,
            ),
            color = Color.White.copy(alpha = 0.90f),
            maxLines = if (compact) 6 else 10,
        )
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (onLikeComment != null && comment.publishedText.isNotBlank()) {
                PVText(
                    comment.publishedText,
                    style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                    color = PVColors.textMuted,
                    maxLines = 1,
                )
            } else if (onLikeComment == null && comment.likeCountText.isNotBlank()) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Glyph(PVIcons.ThumbUpSmall, color = PVColors.textTertiary, size = 13.dp)
                    PVText(
                        comment.likeCountText,
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp, fontFeatureSettings = "tnum"),
                        color = PVColors.textTertiary,
                    )
                }
            }
            if (comment.replyCount > 0 && comment.replyCursor.isNotBlank()) {
                if (subReplies.isEmpty()) {
                    CommentLinkButton(
                        label = if (subLoading) "加载回复中…" else "查看 ${comment.replyCount} 条回复",
                        onClick = onExpandReplies,
                    )
                } else {
                    CommentLinkButton(label = "收起回复", onClick = onCollapseReplies)
                }
            }
        }
        if (subReplies.isNotEmpty()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(start = 12.dp, top = 2.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.White.copy(alpha = 0.035f))
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                subReplies.forEach { reply ->
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                PVText(
                                    reply.authorName.ifBlank { "用户" },
                                    style = PicoTheme.typography.labelMedium.copy(fontSize = 12.sp, fontWeight = FontWeight.SemiBold),
                                    color = if (reply.isCreator) Color(0xFF9AC7FF) else PVColors.textPrimary,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (reply.publishedText.isNotBlank()) {
                                    PVText(
                                        reply.publishedText,
                                        style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                        color = PVColors.textTertiary,
                                    )
                                }
                            }
                            if (onLikeSubReply != null) {
                                PluginCommentLikeButton(
                                    likeCountText = reply.likeCountText,
                                    liked = reply.liked,
                                    compact = true,
                                    onClick = { onLikeSubReply(reply) },
                                )
                            }
                        }
                        PVText(
                            reply.content,
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.5.sp),
                            color = Color.White.copy(alpha = 0.84f),
                            maxLines = 6,
                        )
                    }
                }
                if (hasMoreSubReplies) {
                    CommentLinkButton(
                        label = if (subLoading) "加载中…" else "更多回复",
                        onClick = onLoadMoreReplies,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PluginVideoDetailHeader(
    l: Library,
    hero: Entry,
    winW: Dp,
    client: PluginSourceClient,
    caps: PluginCapabilities,
    initialInteractions: PluginInteractionState? = null,
    onFeedbackToast: (String) -> Unit = {},
) {
    val ctx = LocalContext.current
    var descSheetOpen by remember(hero.id) { mutableStateOf(false) }
    var interaction by remember(l.s.id, hero.id, initialInteractions) { mutableStateOf(initialInteractions) }
    var busyAction by remember(l.s.id, hero.id) { mutableStateOf("") }
    var likeBurstSeq by remember(l.s.id, hero.id) { mutableIntStateOf(0) }

    LaunchedEffect(l.s.id, hero.id, caps.interactions) {
        if (caps.interactions && interaction == null) {
            val loaded =
                withContext(Dispatchers.IO) {
                    runCatching { client.getInteractions(itemId = hero.id, channelId = hero.authorMid) }.getOrNull()
                }
            if (loaded != null) interaction = loaded
        }
    }

    fun triggerAction(action: String, nextActive: Boolean) {
        if (busyAction.isNotEmpty()) return
        val prev = interaction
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
            interaction = optimistic
            if (action == "like") {
                if (nextActive) likeBurstSeq++
                else SpatialSoundEngine.play(ctx, SpatialSoundKind.UNDO_SOFT)
            }
        }
        busyAction = action
        l.scope.launch {
            val res =
                withContext(Dispatchers.IO) {
                    runCatching {
                        client.performAction(
                            action = action,
                            itemId = hero.id,
                            channelId = prev?.channelId?.ifBlank { hero.authorMid } ?: hero.authorMid,
                            active = nextActive,
                        )
                    }
                }
            busyAction = ""
            res.onSuccess { act ->
                if (act.state != null) {
                    interaction = act.state
                    if (optimistic == null && action == "like" && act.ok && act.state.liked) {
                        likeBurstSeq++
                    }
                } else if (!act.ok && prev != null) {
                    interaction = prev
                }
                if (act.requiresAuth) {
                    if (prev != null) interaction = prev
                    l.openPluginAuth(l.s)
                }
                val msg =
                    resolvePluginActionFeedbackMessage(
                        action = action,
                        ok = act.ok,
                        requiresAuth = act.requiresAuth,
                        rawMessage = act.message,
                    )
                if (msg.isNotBlank()) onFeedbackToast(msg)
            }.onFailure { err ->
                if (prev != null) interaction = prev
                val msg = (err as? Failure)?.label ?: err.message.orEmpty()
                if (msg.isNotBlank()) onFeedbackToast(msg)
            }
        }
    }

    val normalizedDesc = remember(hero.note) { normalizeVideoDescription(hero.note) }
    val play = { l.play(hero, at = hero.progress.takeIf { it > 0L }) }
    val coverFallback = hero.art.ifBlank { hero.artFallback }
    val cover: @Composable () -> Unit = {
        VideoDetailCover(hero = hero, winW = winW, onPlay = play) {
            val hd = rememberArt(l.s, hero.banner.ifBlank { coverFallback }, fallbackUrl = coverFallback)
            if (hd != null && hd.width >= 320) {
                Image(hd, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            } else {
                Art(l.s, coverFallback, Modifier.fillMaxSize(), wideCard = true, fallbackUrl = hero.artFallback)
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 42.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        VideoDetailTitle(hero.name)
        val narrow = winW < 640.dp
        if (narrow) Box(Modifier.align(Alignment.CenterHorizontally)) { cover() }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(
                Modifier.weight(1f).padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (hero.authorName.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val canOpenChannel = hero.authorMid.isNotBlank()
                        val chipGroup = remember { SpatialHoverEffectGroup.obtain() }
                        Box(
                            Modifier.height(44.dp)
                                .let { base ->
                                    if (canOpenChannel) {
                                        base.spatialHoverEffectGroup(chipGroup)
                                            .clip(CircleShape)
                                            .silentClick("频道 ${hero.authorName}") {
                                                l.visit(
                                                    NavigationNode(
                                                        "ch:${hero.authorMid}",
                                                        hero.authorName,
                                                        "Channel",
                                                    )
                                                )
                                            }
                                    } else base
                                },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (canOpenChannel) {
                                Box(
                                    Modifier.matchParentSize()
                                        .clip(CircleShape)
                                        .background(Color.White.copy(alpha = 0.065f))
                                        .border(0.65.dp, Color.White.copy(alpha = 0.14f), CircleShape)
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
                                        .border(0.85.dp, Color.White.copy(alpha = 0.30f), CircleShape)
                                )
                            }
                            Row(
                                Modifier.padding(
                                    start = if (canOpenChannel) 6.dp else 0.dp,
                                    end = if (canOpenChannel) 14.dp else 0.dp,
                                ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (hero.authorAvatar.isNotBlank()) {
                                    Art(l.s, hero.authorAvatar, Modifier.size(32.dp).clip(CircleShape))
                                }
                                Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                    PVText(
                                        hero.authorName,
                                        style = PicoTheme.typography.bodyLarge.copy(
                                            fontSize = 15.sp,
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        maxLines = 1,
                                    )
                                    val subCount = interaction?.subscriberCountText.orEmpty()
                                    if (subCount.isNotBlank()) {
                                        PVText(
                                            subCount,
                                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = PVColors.textTertiary,
                                            maxLines = 1,
                                        )
                                    } else if (canOpenChannel) {
                                        PVText(
                                            "查看作者频道",
                                            style = PicoTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = PVColors.textTertiary,
                                            maxLines = 1,
                                        )
                                    }
                                }
                                if (canOpenChannel) {
                                    Glyph(icons.KeyboardArrowRight, color = PVColors.textTertiary, size = 16.dp)
                                }
                            }
                        }
                        if (caps.interactions && (interaction?.canSubscribe != false) && hero.authorMid.isNotBlank()) {
                            val subscribed = interaction?.subscribed == true
                            Pill(
                                name = if (busyAction == "subscribe") "处理中…" else if (subscribed) "已订阅" else "订阅",
                                icon = if (subscribed) icons.Check else icons.Add,
                                white = !subscribed,
                                compact = true,
                            ) {
                                triggerAction("subscribe", !subscribed)
                            }
                        }
                    }
                }

                val stats =
                    hero.tags.filter { it.isNotBlank() }.joinToString("  ·  ")
                        .ifBlank { hero.viewText }
                        .ifBlank { hero.subtitle }
                if (stats.isNotBlank() && stats != hero.authorName) {
                    PVText(
                        stats,
                        style = PicoTheme.typography.labelLarge.copy(
                            fontSize = 13.5.sp,
                            fontFeatureSettings = "tnum",
                        ),
                        color = Color.White.copy(alpha = 0.76f),
                    )
                }

                if (normalizedDesc.isNotEmpty()) {
                    ExpandableDetailDescription(
                        text = normalizedDesc,
                        maxLines = 3,
                        style = PicoTheme.typography.bodyMedium.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 20.5.sp,
                        ),
                        color = Color.White.copy(alpha = 0.78f),
                        expandAccessibilityLabel = "查看完整视频简介",
                    ) {
                        descSheetOpen = true
                    }
                }
            }
            if (!narrow) cover()
        }

        FlowRow(
            Modifier.fillMaxWidth().padding(top = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val playLabel =
                if (hero.progress > 0L) "从 ${clock(hero.progress)} 继续观看"
                else "播放"
            Pill(playLabel, icons.PlayArrow, white = true, go = play)
            if (hero.progress > 0L) {
                Pill("从头播放", icons.Refresh) { l.play(hero, at = 0L) }
            }
            if (caps.interactions) {
                val st = interaction
                if (st?.canLike != false) {
                    val liked = st?.liked == true
                    val likeLabel =
                        if (!st?.likeCountText.isNullOrBlank()) st!!.likeCountText
                        else if (liked) "已点赞" else "点赞"
                    BiliInteractionPill(
                        icon = PVIcons.ThumbUpSmall,
                        label = likeLabel,
                        active = liked,
                        enabled = busyAction.isEmpty(),
                        spatialKind = SpatialActionKind.LIKE_THUMB,
                        spatialTriggerSeq = likeBurstSeq,
                        useUnclippedAugment = true,
                    ) {
                        triggerAction("like", !liked)
                    }
                }
                if (st?.canSave != false && hero.itemType != "Live") {
                    val saved = st?.saved == true
                    val saveBase = st?.saveLabel?.ifBlank { "稍后再看" } ?: "稍后再看"
                    BiliInteractionPill(
                        icon = if (saved) icons.Check else BiliSpatialIcons.Clock,
                        label = if (saved) "已加$saveBase" else saveBase,
                        active = saved,
                        enabled = busyAction.isEmpty(),
                    ) {
                        triggerAction("save", !saved)
                    }
                }
            }
        }
    }

    if (descSheetOpen && normalizedDesc.isNotEmpty()) {
        DetailDescriptionSheet(
            sheetTitle = "视频简介",
            itemTitle = hero.name,
            subtitle = hero.authorName,
            description = normalizedDesc,
            onDismiss = { descSheetOpen = false },
        )
    }
}

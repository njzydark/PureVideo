package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.Kind
import dev.njzy.purevideo.core.model.SourceInstance
import dev.njzy.purevideo.core.source.LanMediaServer
import dev.njzy.purevideo.core.source.discoverLanMedia
import dev.njzy.purevideo.core.source.normalizeLanAddress
import kotlinx.coroutines.delay

internal const val LAN_PICKER = "局域网影音服务"

internal class LanDiscoverySession(saved: List<SourceInstance>) {
    private val savedUrls = saved.filter { it.isMediaServer }
        .mapNotNull { normalizeLanAddress(it.root)?.lowercase() }.toSet()
    var servers by mutableStateOf(emptyList<LanMediaServer>())
        private set
    val available get() = servers.filterNot(::isSaved)
    var scan by mutableIntStateOf(0)
    var scanning by mutableStateOf(false)
    var prefill by mutableStateOf<LanMediaServer?>(null)

    fun isSaved(server: LanMediaServer) = server.urlKey in savedUrls

    fun receive(server: LanMediaServer) {
        if (servers.none { it.identity == server.identity }) {
            servers = (servers + server).sortedWith(
                compareBy({ it.kind }, { it.name.lowercase() }, { it.urlKey }, { it.serverId })
            )
        }
    }

    suspend fun refresh() {
        scanning = true
        servers = emptyList()
        try {
            discoverLanMedia().collect(::receive)
        } finally {
            scanning = false
        }
    }

    suspend fun connect(l: Library, server: LanMediaServer) {
        val index = l.portalItems.indexOfFirst { it.kind == server.kind }
        if (index < 0) return
        val previous = l.sheet
        if (index != l.portalFocusedIndex) {
            l.setPortalFocusIndex(index)
            if (previous.isEmpty()) delay(200)
        }
        if (l.portalPhase != PortalTransitionPhase.PORTAL_ACTIVE || l.portalFocusedIndex != index ||
            l.sheet != previous || l.error.isNotEmpty()
        ) return
        prefill = server
        l.modal(l.portalItems[index].sheetName)
    }
}

private val LanMediaServer.brand get() = if (kind == Kind.EMBY) "Emby" else "Jellyfin"
private val LanMediaServer.tint get() = if (kind == Kind.EMBY) Color(0xFF96E58A) else Color(0xFFBBAAFF)

internal fun lanDiscoveryLabel(available: List<LanMediaServer>): String? = when (available.size) {
    0 -> null
    1 -> available.first().run { "发现局域网 $brand · $name" }
    else -> "发现 ${available.size} 台局域网影音服务"
}

@Composable
private fun DiscoveryRow(
    label: String,
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    enabled: Boolean = true,
    floating: Boolean = false,
    onClick: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Row(
        modifier
            .let { base ->
                if (!enabled) base else base.spatialHoverEffectGroup(group)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 140, easing = FastOutSlowInEasing)) {
                            scale(if (it.isActive) 1.025f else 1f)
                        }
                    }
            }
            .let { if (floating) it.obsidianGlass(shape) else it.clip(shape)
                .background(PVColors.pillDefault).border(0.75.dp, PVColors.specularRim, shape) }
            .let { if (enabled) it.silentClick(label, onClick) else it }
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
internal fun DiscoveryHint(
    available: List<LanMediaServer>,
    enabled: Boolean,
    onClick: (LanMediaServer?) -> Unit,
) {
    val label = lanDiscoveryLabel(available)
    val reveal = animateFloatAsState(if (label == null) 0f else 1f, label = "discoveryReveal")
    if (label == null) return
    val single = available.singleOrNull()
    val action = if (single == null) "查看" else "连接"
    DiscoveryRow(
        "$label $action",
        Modifier.height(38.dp).widthIn(max = 430.dp).graphicsLayer { alpha = reveal.value },
        enabled = enabled,
        floating = true,
        onClick = { onClick(single) },
    ) {
        Glyph(single?.let { portalBrandIcon(it.kind) } ?: PVIcons.LocalNetwork,
            color = single?.tint ?: PVColors.accent, size = 18.dp)
        PVText(label, Modifier.weight(1f, fill = false), PicoTheme.typography.labelLarge.copy(fontSize = 14.sp))
        PVText(action, style = PicoTheme.typography.labelLarge.copy(fontSize = 14.sp), color = PVColors.accent)
        Glyph(Icons.AutoMirrored.Rounded.KeyboardArrowRight, color = PVColors.accent, size = 16.dp)
    }
}

@Composable
internal fun DiscoveryPicker(session: LanDiscoverySession, onSelect: (LanMediaServer) -> Unit) {
    if (session.servers.isEmpty() && !session.scanning) {
        PVText("暂未发现局域网影音服务", color = PVColors.textSecondary)
    }
    session.servers.forEach { server ->
        key(server.identity) {
            DiscoveryRow(
                "${server.brand} · ${server.name}",
                Modifier.fillMaxWidth().height(72.dp),
                shape = RoundedCornerShape(18.dp),
                onClick = { onSelect(server) },
            ) {
                Glyph(portalBrandIcon(server.kind), color = server.tint, size = 28.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PVText(server.brand, style = PicoTheme.typography.labelLarge, color = server.tint)
                        PVText(server.name, style = PicoTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    }
                    PVText(server.url, style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = PVColors.textSecondary)
                }
                if (session.isSaved(server)) SavedLabel()
                Glyph(Icons.AutoMirrored.Rounded.KeyboardArrowRight, color = PVColors.textSecondary)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        DiscoveryRow("重新扫描", Modifier.height(36.dp), onClick = { session.scan++ }) {
            Glyph(icons.Refresh, size = 16.dp)
            PVText("重新扫描", style = PicoTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SavedLabel() {
    PVText("已添加", style = PicoTheme.typography.bodySmall, color = PVColors.textSecondary)
}

@Composable
internal fun DiscoverySuggestions(session: LanDiscoverySession, kind: Kind, onSelect: (LanMediaServer) -> Unit) {
    val matches = session.servers.filter { it.kind == kind }
    if (matches.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (server in matches) {
            key(server.identity) {
                DiscoveryRow(server.name, Modifier.height(34.dp).widthIn(max = 320.dp), onClick = { onSelect(server) }) {
                    Glyph(portalBrandIcon(kind), color = server.tint, size = 16.dp)
                    PVText(server.name, Modifier.weight(1f, fill = false), PicoTheme.typography.labelLarge)
                    if (session.isSaved(server)) SavedLabel()
                }
            }
        }
    }
}

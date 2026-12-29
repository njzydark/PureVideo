package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import dev.njzy.purevideo.core.model.Entry

/**
 * Shared spatial video detail building blocks reused across Bilibili and Plugin detail views.
 * Strictly honors B3110 OS 6.4 hover clip ordering:
 * `.spatialHoverEffectGroup(...) -> .clip(shape) -> .silentClick(...)`.
 */
@Composable
internal fun VideoDetailBackButton(onClick: () -> Unit) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(40.dp)
            .spatialHoverEffectGroup(group)
            .clip(CircleShape)
            .silentClick("返回", onClick),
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
        Row(
            Modifier.padding(start = 13.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Glyph(
                Icons.AutoMirrored.Rounded.ArrowBack,
                color = Color.White.copy(alpha = 0.92f),
                size = 17.dp,
            )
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
}

@Composable
internal fun VideoDetailTitle(title: String) {
    Text(
        text = title,
        color = Color.White,
        style =
            PicoTheme.typography.displaySmall.copy(
                fontSize = 26.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = (-0.4).sp,
            ),
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun VideoDetailCover(
    hero: Entry,
    winW: Dp,
    onPlay: () -> Unit,
    artwork: @Composable () -> Unit,
) {
    val coverHover = remember { SpatialHoverEffectGroup.obtain() }
    val coverShape = RoundedCornerShape(16.dp)
    val coverWidth = (winW * 0.29f).coerceIn(248.dp, 320.dp)
    Box(
        Modifier.width(coverWidth)
            .aspectRatio(16f / 9f)
            .spatialHoverEffectGroup(coverHover)
            .spatialHoverEffect {
                animation(tween(durationMillis = 170, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.03f else 1f)
                }
            }
            .clip(coverShape)
            .silentClick("播放 ${hero.name}", onPlay)
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(coverShape)
                .border(0.85.dp, PVColors.specularRim, coverShape)
        ) {
            artwork()
            Box(
                Modifier.fillMaxWidth()
                    .height(50.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color(0xBB060709)))
                    )
            )
            if (hero.duration > 0L) {
                Box(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(10.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(Color(0xC808090C))
                        .border(0.6.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(7.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    PVText(
                        clock(hero.duration),
                        style =
                            PicoTheme.typography.labelMedium.copy(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                fontFeatureSettings = "tnum",
                            ),
                    )
                }
            }
            Box(
                Modifier.align(Alignment.Center)
                    .size(54.dp)
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0.72f)
                        }
                    }
                    .clip(CircleShape)
                    .background(Color(0x9E08090C))
                    .border(0.85.dp, Color.White.copy(alpha = 0.34f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(icons.PlayArrow, color = Color.White, size = 28.dp)
            }
        }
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
}

@Composable
internal fun VideoDetailSectionHeader(title: String, countLabel: String = "") {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 42.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PVText(
            title,
            style =
                PicoTheme.typography.headlineMedium.copy(
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = (-0.2).sp,
                ),
        )
        if (countLabel.isNotBlank()) {
            PVText(
                countLabel,
                style =
                    PicoTheme.typography.labelMedium.copy(
                        fontSize = 12.sp,
                        fontFeatureSettings = "tnum",
                    ),
                color = PVColors.textTertiary,
            )
        }
    }
}

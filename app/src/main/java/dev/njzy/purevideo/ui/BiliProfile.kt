package dev.njzy.purevideo.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween as composeTween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.geometry.DpOffset3D
import com.pico.spatial.ui.foundation.geometry.NormalizedPoint3D
import com.pico.spatial.ui.foundation.geometry.Rotation3D
import com.pico.spatial.ui.foundation.geometry.RotationAxis3D
import com.pico.spatial.ui.foundation.hover.SpatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.spatialHoverEffect
import com.pico.spatial.ui.foundation.hover.spatialHoverEffectGroup
import com.pico.spatial.ui.foundation.hover.tween
import com.pico.spatial.ui.foundation.window.Augment
import com.pico.spatial.ui.foundation.window.AugmentContentAlignment
import dev.njzy.purevideo.core.model.*
import dev.njzy.purevideo.core.source.bili.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Restrained SF-Symbols-inspired monochrome linear icons for Bilibili Discover, Live & Personal UI.
 */
internal object BiliSpatialIcons {
    private fun strokeIcon(name: String, draw: ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply(draw).build()

    val Sparkle: ImageVector by lazy {
        strokeIcon("BiliSparkle") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f); lineTo(14.1f, 9.9f); lineTo(20.5f, 12f); lineTo(14.1f, 14.1f)
                lineTo(12f, 20.5f); lineTo(9.9f, 14.1f); lineTo(3.5f, 12f); lineTo(9.9f, 9.9f); close()
            }
        }
    }

    val Clock: ImageVector by lazy {
        strokeIcon("BiliClock") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(20.5f, 12f)
                arcTo(8.5f, 8.5f, 0f, true, true, 3.5f, 12f)
                arcTo(8.5f, 8.5f, 0f, true, true, 20.5f, 12f)
                close()
                moveTo(12f, 7.5f); lineTo(12f, 12f); lineTo(15.5f, 14f)
            }
        }
    }

    val Music: ImageVector by lazy {
        strokeIcon("BiliMusic") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 17.5f); lineTo(9.5f, 6.5f); lineTo(19f, 4.8f); lineTo(19f, 15.5f)
                moveTo(9.5f, 17.5f); arcTo(2.3f, 2.3f, 0f, true, true, 5f, 17.5f); arcTo(2.3f, 2.3f, 0f, true, true, 9.5f, 17.5f)
                moveTo(19f, 15.5f); arcTo(2.3f, 2.3f, 0f, true, true, 14.5f, 15.5f); arcTo(2.3f, 2.3f, 0f, true, true, 19f, 15.5f)
            }
        }
    }

    val Gamepad: ImageVector by lazy {
        strokeIcon("BiliGamepad") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.5f, 8f); lineTo(17.5f, 8f); quadTo(21f, 8f, 21f, 12f); lineTo(20.2f, 16.5f)
                quadTo(19.8f, 18.5f, 17.8f, 18.5f); lineTo(15.6f, 16f); lineTo(8.4f, 16f)
                lineTo(6.2f, 18.5f); quadTo(4.2f, 18.5f, 3.8f, 16.5f); lineTo(3f, 12f); quadTo(3f, 8f, 6.5f, 8f); close()
                moveTo(8f, 10.5f); lineTo(8f, 13.5f); moveTo(6.5f, 12f); lineTo(9.5f, 12f)
                moveTo(15.5f, 11.2f); lineTo(15.6f, 11.2f); moveTo(17.5f, 12.8f); lineTo(17.6f, 12.8f)
            }
        }
    }

    val Book: ImageVector by lazy {
        strokeIcon("BiliBook") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 6.5f); quadTo(8f, 5f, 12f, 7f); quadTo(16f, 5f, 20f, 6.5f)
                lineTo(20f, 18.2f); quadTo(16f, 16.8f, 12f, 18.6f); quadTo(8f, 16.8f, 4f, 18.2f); close()
                moveTo(12f, 7f); lineTo(12f, 18.6f)
            }
        }
    }

    val Cpu: ImageVector by lazy {
        strokeIcon("BiliCpu") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.5f, 7.5f); lineTo(16.5f, 7.5f); lineTo(16.5f, 16.5f); lineTo(7.5f, 16.5f); close()
                moveTo(10f, 4f); lineTo(10f, 7.5f); moveTo(14f, 4f); lineTo(14f, 7.5f)
                moveTo(10f, 16.5f); lineTo(10f, 20f); moveTo(14f, 16.5f); lineTo(14f, 20f)
                moveTo(4f, 10f); lineTo(7.5f, 10f); moveTo(4f, 14f); lineTo(7.5f, 14f)
                moveTo(16.5f, 10f); lineTo(20f, 10f); moveTo(16.5f, 14f); lineTo(20f, 14f)
            }
        }
    }

    val Compass: ImageVector by lazy {
        strokeIcon("BiliCompass") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 3.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 20.5f, 12f); close()
                moveTo(15.2f, 8.8f); lineTo(13.3f, 13.3f); lineTo(8.8f, 15.2f); lineTo(10.7f, 10.7f); close()
            }
        }
    }

    val LiveBroadcast: ImageVector by lazy {
        strokeIcon("BiliLive") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 12f); arcTo(1.8f, 1.8f, 0f, true, true, 12f, 12.01f)
                moveTo(8.2f, 8.5f); quadTo(6f, 12f, 8.2f, 15.5f)
                moveTo(15.8f, 8.5f); quadTo(18f, 12f, 15.8f, 15.5f)
                moveTo(5.3f, 6f); quadTo(2.4f, 12f, 5.3f, 18f)
                moveTo(18.7f, 6f); quadTo(21.6f, 12f, 18.7f, 18f)
            }
        }
    }

    val Coin: ImageVector by lazy {
        strokeIcon("BiliCoin") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(20.9f, 12f)
                arcTo(8.9f, 8.9f, 0f, true, true, 3.1f, 12f)
                arcTo(8.9f, 8.9f, 0f, true, true, 20.9f, 12f)
                close()
            }
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.55f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                // Iconic Bilibili "币" glyph: crisp top bar + rounded 冂 arch + vertical stem
                moveTo(8.3f, 8.1f)
                lineTo(15.7f, 8.1f)
                moveTo(8.5f, 15.3f)
                lineTo(8.5f, 11.4f)
                quadTo(8.5f, 10.7f, 9.2f, 10.7f)
                lineTo(14.8f, 10.7f)
                quadTo(15.5f, 10.7f, 15.5f, 11.4f)
                lineTo(15.5f, 15.3f)
                moveTo(12.0f, 8.1f)
                lineTo(12.0f, 16.5f)
            }
        }
    }

    val CoinFilled: ImageVector by lazy {
        strokeIcon("BiliCoinFilled") {
            path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
                // Solid coin disc
                moveTo(21.2f, 12f)
                arcTo(9.2f, 9.2f, 0f, true, true, 2.8f, 12f)
                arcTo(9.2f, 9.2f, 0f, true, true, 21.2f, 12f)
                close()
                // Single non-self-intersecting transparent "币" cutout
                moveTo(8.2f, 7.4f)
                lineTo(15.8f, 7.4f)
                lineTo(15.8f, 8.8f)
                lineTo(12.7f, 8.8f)
                lineTo(12.7f, 10.2f)
                lineTo(14.7f, 10.2f)
                quadTo(15.6f, 10.2f, 15.6f, 11.1f)
                lineTo(15.6f, 15.4f)
                lineTo(14.2f, 15.4f)
                lineTo(14.2f, 11.6f)
                lineTo(12.7f, 11.6f)
                lineTo(12.7f, 16.6f)
                lineTo(11.3f, 16.6f)
                lineTo(11.3f, 11.6f)
                lineTo(9.8f, 11.6f)
                lineTo(9.8f, 15.4f)
                lineTo(8.4f, 15.4f)
                lineTo(8.4f, 11.1f)
                quadTo(8.4f, 10.2f, 9.3f, 10.2f)
                lineTo(11.3f, 10.2f)
                lineTo(11.3f, 8.8f)
                lineTo(8.2f, 8.8f)
                close()
            }
        }
    }

    val StarOutline: ImageVector by lazy {
        strokeIcon("BiliStarOutline") {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 3.2f)
                lineTo(14.47f, 8.80f)
                lineTo(20.56f, 9.42f)
                lineTo(15.99f, 13.50f)
                lineTo(17.29f, 19.48f)
                lineTo(12.0f, 16.40f)
                lineTo(6.71f, 19.48f)
                lineTo(8.01f, 13.50f)
                lineTo(3.44f, 9.42f)
                lineTo(9.53f, 8.80f)
                close()
            }
        }
    }

    val StarFilled: ImageVector by lazy {
        strokeIcon("BiliStarFilled") {
            path(
                fill = SolidColor(Color.White),
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.25f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                moveTo(12.0f, 3.4f)
                lineTo(14.42f, 8.86f)
                lineTo(20.38f, 9.47f)
                lineTo(15.91f, 13.47f)
                lineTo(17.18f, 19.34f)
                lineTo(12.0f, 16.32f)
                lineTo(6.82f, 19.34f)
                lineTo(8.09f, 13.47f)
                lineTo(3.62f, 9.47f)
                lineTo(9.58f, 8.86f)
                close()
            }
        }
    }

    val History: ImageVector by lazy {
        strokeIcon("BiliHistory") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 12f); arcTo(7.8f, 7.8f, 0f, true, true, 6.8f, 17.5f)
                moveTo(4.5f, 7.5f); lineTo(4.5f, 12f); lineTo(8.8f, 12f)
                moveTo(12f, 8f); lineTo(12f, 12.2f); lineTo(15f, 14f)
            }
        }
    }

    val AnimeTv: ImageVector by lazy {
        strokeIcon("BiliAnimeTv") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(8.2f, 4.2f); lineTo(10.8f, 7.2f)
                moveTo(15.8f, 4.2f); lineTo(13.2f, 7.2f)
                moveTo(5.5f, 7.2f); lineTo(18.5f, 7.2f); quadTo(20.5f, 7.2f, 20.5f, 9.2f)
                lineTo(20.5f, 17.5f); quadTo(20.5f, 19.5f, 18.5f, 19.5f)
                lineTo(5.5f, 19.5f); quadTo(3.5f, 19.5f, 3.5f, 17.5f)
                lineTo(3.5f, 9.2f); quadTo(3.5f, 7.2f, 5.5f, 7.2f); close()
                moveTo(9f, 12.6f); lineTo(9f, 14.4f)
                moveTo(15f, 12.6f); lineTo(15f, 14.4f)
            }
        }
    }

    val MonitorPlay: ImageVector by lazy {
        strokeIcon("BiliMonitorPlay") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5f, 5.5f); lineTo(19f, 5.5f); quadTo(20.8f, 5.5f, 20.8f, 7.3f)
                lineTo(20.8f, 15.2f); quadTo(20.8f, 17f, 19f, 17f)
                lineTo(5f, 17f); quadTo(3.2f, 17f, 3.2f, 15.2f)
                lineTo(3.2f, 7.3f); quadTo(3.2f, 5.5f, 5f, 5.5f); close()
                moveTo(8.5f, 20f); lineTo(15.5f, 20f)
                moveTo(10.4f, 9.3f); lineTo(14.8f, 11.3f); lineTo(10.4f, 13.3f); close()
            }
        }
    }

    val FilmFrame: ImageVector by lazy {
        strokeIcon("BiliFilmFrame") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 5.5f); lineTo(19.5f, 5.5f); quadTo(20.8f, 5.5f, 20.8f, 6.8f)
                lineTo(20.8f, 17.2f); quadTo(20.8f, 18.5f, 19.5f, 18.5f)
                lineTo(4.5f, 18.5f); quadTo(3.2f, 18.5f, 3.2f, 17.2f)
                lineTo(3.2f, 6.8f); quadTo(3.2f, 5.5f, 4.5f, 5.5f); close()
                moveTo(7.2f, 5.5f); lineTo(7.2f, 18.5f)
                moveTo(16.8f, 5.5f); lineTo(16.8f, 18.5f)
                moveTo(3.2f, 9.8f); lineTo(7.2f, 9.8f)
                moveTo(3.2f, 14.2f); lineTo(7.2f, 14.2f)
                moveTo(16.8f, 9.8f); lineTo(20.8f, 9.8f)
                moveTo(16.8f, 14.2f); lineTo(20.8f, 14.2f)
            }
        }
    }

    val PenNib: ImageVector by lazy {
        strokeIcon("BiliPenNib") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(12f, 3.5f); lineTo(18.2f, 13.2f); lineTo(15.2f, 19.5f); lineTo(8.8f, 19.5f); lineTo(5.8f, 13.2f); close()
                moveTo(12f, 3.5f); lineTo(12f, 11.4f)
                moveTo(13.4f, 12.8f); arcTo(1.4f, 1.4f, 0f, true, true, 10.6f, 12.8f)
                arcTo(1.4f, 1.4f, 0f, true, true, 13.4f, 12.8f)
            }
        }
    }

    val Lantern: ImageVector by lazy {
        strokeIcon("BiliLantern") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.5f, 4f); lineTo(14.5f, 4f)
                moveTo(9.5f, 18.5f); lineTo(14.5f, 18.5f)
                moveTo(12f, 18.5f); lineTo(12f, 21f)
                moveTo(9.5f, 6.2f); lineTo(14.5f, 6.2f)
                quadTo(19f, 8.2f, 19f, 12.3f); quadTo(19f, 16.4f, 14.5f, 18.5f)
                lineTo(9.5f, 18.5f); quadTo(5f, 16.4f, 5f, 12.3f); quadTo(5f, 8.2f, 9.5f, 6.2f); close()
                moveTo(12f, 6.2f); lineTo(12f, 18.5f)
            }
        }
    }

    val Trophy: ImageVector by lazy {
        strokeIcon("BiliTrophy") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.5f, 4.8f); lineTo(16.5f, 4.8f); lineTo(16.5f, 10.5f)
                quadTo(16.5f, 15f, 12f, 15f); quadTo(7.5f, 15f, 7.5f, 10.5f); close()
                moveTo(7.5f, 6.8f); lineTo(4.5f, 6.8f); quadTo(4.5f, 11.2f, 7.5f, 11.5f)
                moveTo(16.5f, 6.8f); lineTo(19.5f, 6.8f); quadTo(19.5f, 11.2f, 16.5f, 11.5f)
                moveTo(12f, 15f); lineTo(12f, 19.2f)
                moveTo(8.2f, 19.2f); lineTo(15.8f, 19.2f)
            }
        }
    }

    val CarFront: ImageVector by lazy {
        strokeIcon("BiliCarFront") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5.8f, 11.2f); lineTo(7.5f, 6.8f); quadTo(8.1f, 5.5f, 9.5f, 5.5f)
                lineTo(14.5f, 5.5f); quadTo(15.9f, 5.5f, 16.5f, 6.8f); lineTo(18.2f, 11.2f)
                moveTo(4.2f, 11.2f); lineTo(19.8f, 11.2f); quadTo(20.6f, 11.2f, 20.6f, 12.2f)
                lineTo(20.6f, 16.5f); quadTo(20.6f, 17.5f, 19.6f, 17.5f)
                lineTo(4.4f, 17.5f); quadTo(3.4f, 17.5f, 3.4f, 16.5f)
                lineTo(3.4f, 12.2f); quadTo(3.4f, 11.2f, 4.2f, 11.2f); close()
                moveTo(6.2f, 17.5f); lineTo(6.2f, 19.6f)
                moveTo(17.8f, 17.5f); lineTo(17.8f, 19.6f)
                moveTo(7.2f, 14.3f); lineTo(8.6f, 14.3f)
                moveTo(15.4f, 14.3f); lineTo(16.8f, 14.3f)
            }
        }
    }

    val CoffeeCup: ImageVector by lazy {
        strokeIcon("BiliCoffeeCup") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4.5f, 9.2f); lineTo(16.5f, 9.2f); lineTo(16.5f, 15.2f)
                quadTo(16.5f, 19f, 12.5f, 19f); lineTo(8.5f, 19f)
                quadTo(4.5f, 19f, 4.5f, 15.2f); close()
                moveTo(16.5f, 10.6f); lineTo(18.4f, 10.6f); quadTo(20.5f, 10.6f, 20.5f, 12.8f)
                quadTo(20.5f, 15f, 18.4f, 15f); lineTo(16.5f, 15f)
                moveTo(8.2f, 4.8f); quadTo(9.2f, 6f, 8.2f, 7f)
                moveTo(12.2f, 4.8f); quadTo(13.2f, 6f, 12.2f, 7f)
            }
        }
    }

    val Utensils: ImageVector by lazy {
        strokeIcon("BiliUtensils") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(6.5f, 4.5f); lineTo(6.5f, 10f); quadTo(6.5f, 11.8f, 8.5f, 11.8f)
                quadTo(10.5f, 11.8f, 10.5f, 10f); lineTo(10.5f, 4.5f)
                moveTo(8.5f, 4.5f); lineTo(8.5f, 19.5f)
                moveTo(16.2f, 19.5f); lineTo(16.2f, 4.5f)
                quadTo(19f, 6.2f, 19f, 10.5f); lineTo(19f, 13.5f); lineTo(16.2f, 13.5f)
            }
        }
    }

    val Lightning: ImageVector by lazy {
        strokeIcon("BiliLightning") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(13.5f, 3.5f); lineTo(5.8f, 13.2f); lineTo(11.6f, 13.2f)
                lineTo(10.5f, 20.5f); lineTo(18.2f, 10.8f); lineTo(12.4f, 10.8f); close()
            }
        }
    }

    val Diamond: ImageVector by lazy {
        strokeIcon("BiliDiamond") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.2f, 5.2f); lineTo(16.8f, 5.2f); lineTo(20.5f, 10f)
                lineTo(12f, 19.5f); lineTo(3.5f, 10f); close()
                moveTo(3.5f, 10f); lineTo(20.5f, 10f)
                moveTo(9.2f, 5.2f); lineTo(12f, 19.5f); lineTo(14.8f, 5.2f)
            }
        }
    }

    val Microphone: ImageVector by lazy {
        strokeIcon("BiliMicrophone") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(9.2f, 6.8f); quadTo(9.2f, 4f, 12f, 4f); quadTo(14.8f, 4f, 14.8f, 6.8f)
                lineTo(14.8f, 11.4f); quadTo(14.8f, 14.2f, 12f, 14.2f); quadTo(9.2f, 14.2f, 9.2f, 11.4f); close()
                moveTo(6.2f, 11.4f); quadTo(6.2f, 17f, 12f, 17f); quadTo(17.8f, 17f, 17.8f, 11.4f)
                moveTo(12f, 17f); lineTo(12f, 20.2f)
                moveTo(8.8f, 20.2f); lineTo(15.2f, 20.2f)
            }
        }
    }

    val Globe: ImageVector by lazy {
        strokeIcon("BiliGlobe") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(20.5f, 12f); arcTo(8.5f, 8.5f, 0f, true, true, 3.5f, 12f)
                arcTo(8.5f, 8.5f, 0f, true, true, 20.5f, 12f); close()
                moveTo(3.8f, 12f); lineTo(20.2f, 12f)
                moveTo(12f, 3.5f); quadTo(16.2f, 7.6f, 16.2f, 12f); quadTo(16.2f, 16.4f, 12f, 20.5f)
                moveTo(12f, 3.5f); quadTo(7.8f, 7.6f, 7.8f, 12f); quadTo(7.8f, 16.4f, 12f, 20.5f)
            }
        }
    }

    val Fan: ImageVector by lazy {
        strokeIcon("BiliFan") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 15.8f); quadTo(12f, 4.5f, 20f, 15.8f); lineTo(12f, 18.6f); close()
                moveTo(12f, 18.6f); lineTo(12f, 8.2f)
                moveTo(12f, 18.6f); lineTo(8f, 11.4f)
                moveTo(12f, 18.6f); lineTo(16f, 11.4f)
            }
        }
    }

    val Newspaper: ImageVector by lazy {
        strokeIcon("BiliNewspaper") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(5.5f, 4.5f); lineTo(16.8f, 4.5f); quadTo(18.2f, 4.5f, 18.2f, 6f)
                lineTo(18.2f, 19.5f); lineTo(6.2f, 19.5f); quadTo(4.2f, 19.5f, 4.2f, 17.5f)
                lineTo(4.2f, 6f); quadTo(4.2f, 4.5f, 5.5f, 4.5f); close()
                moveTo(18.2f, 8.2f); lineTo(20f, 8.2f); lineTo(20f, 17.5f); quadTo(20f, 19.5f, 18.2f, 19.5f)
                moveTo(7.5f, 8.5f); lineTo(14.8f, 8.5f)
                moveTo(7.5f, 12f); lineTo(14.8f, 12f)
                moveTo(7.5f, 15.5f); lineTo(12f, 15.5f)
            }
        }
    }

    val Paw: ImageVector by lazy {
        strokeIcon("BiliPaw") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.5f, 14.8f); quadTo(12f, 10.6f, 16.5f, 14.8f)
                quadTo(18.4f, 16.6f, 17.2f, 18.6f); quadTo(15.6f, 20.2f, 12f, 19.2f)
                quadTo(8.4f, 20.2f, 6.8f, 18.6f); quadTo(5.6f, 16.6f, 7.5f, 14.8f); close()
                moveTo(6.5f, 10.2f); arcTo(1.5f, 1.8f, 0f, true, true, 6.5f, 10.19f)
                moveTo(10.2f, 7.5f); arcTo(1.5f, 1.8f, 0f, true, true, 10.2f, 7.49f)
                moveTo(14.8f, 7.5f); arcTo(1.5f, 1.8f, 0f, true, true, 14.8f, 7.49f)
                moveTo(18.5f, 10.2f); arcTo(1.5f, 1.8f, 0f, true, true, 18.5f, 10.19f)
            }
        }
    }

    val Clapperboard: ImageVector by lazy {
        strokeIcon("BiliClapperboard") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(4f, 9.5f); lineTo(20f, 9.5f); lineTo(20f, 18.2f)
                quadTo(20f, 19.5f, 18.6f, 19.5f); lineTo(5.4f, 19.5f)
                quadTo(4f, 19.5f, 4f, 18.2f); close()
                moveTo(4f, 9.5f); lineTo(4f, 6.2f); quadTo(4f, 5f, 5.2f, 5f)
                lineTo(18.8f, 5f); quadTo(20f, 5f, 20f, 6.2f); lineTo(20f, 9.5f)
                moveTo(8.2f, 5f); lineTo(10.5f, 9.5f)
                moveTo(13.5f, 5f); lineTo(15.8f, 9.5f)
            }
        }
    }

    val PlayTriangle: ImageVector by lazy {
        strokeIcon("BiliPlayTriangle") {
            path(stroke = SolidColor(Color.White), strokeLineWidth = 1.9f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                moveTo(7.5f, 5.2f); lineTo(18.5f, 12f); lineTo(7.5f, 18.8f); close()
            }
        }
    }

    fun iconForZone(key: String): ImageVector =
        when (key) {
            "featured" -> PlayTriangle
            "bangumi" -> Sparkle
            "fav",
            "bookmark" -> StarOutline
            "anime" -> AnimeTv
            "cinema" -> MonitorPlay
            "movie" -> FilmFrame
            "toview" -> Clock
            "tv" -> MonitorPlay
            "doc" -> Globe
            "animation" -> PenNib
            "guochuang" -> Lantern
            "music" -> Music
            "dance" -> Fan
            "game" -> Gamepad
            "knowledge" -> Book
            "tech" -> Cpu
            "info" -> Newspaper
            "sports" -> Trophy
            "car" -> CarFront
            "life" -> CoffeeCup
            "food" -> Utensils
            "animal" -> Paw
            "kichiku" -> Lightning
            "fashion" -> Diamond
            "ent" -> Microphone
            "film" -> Clapperboard
            else -> Compass
        }

    data class ZonePalette(
        val topLeft: Color,
        val bottomRight: Color,
        val badgeTint: Color,
    )

    /** Luminous satin pastel-aurora palettes calibrated for PICO Space Pro spatial glass (inspired by Apple TV / visionOS category tiles). */
    fun paletteForZone(key: String): ZonePalette =
        when (key) {
            "anime" -> ZonePalette(Color(0xFFDDC3A5), Color(0xFFB8926E), Color(0xFFE7A95A))
            "movie" -> ZonePalette(Color(0xFFAEA6E3), Color(0xFF7D74BD), Color(0xFF7F72E6))
            "animation" -> ZonePalette(Color(0xFF9CB6E2), Color(0xFF6B8BC4), Color(0xFF5D89E5))
            "guochuang" -> ZonePalette(Color(0xFFE59FB4), Color(0xFFC26E8B), Color(0xFFE35C85))
            "music" -> ZonePalette(Color(0xFF8ECBCE), Color(0xFF59A2A8), Color(0xFF42B8C4))
            "dance" -> ZonePalette(Color(0xFFE1A5BD), Color(0xFFBA7392), Color(0xFFD96494))
            "game" -> ZonePalette(Color(0xFF86CAAE), Color(0xFF539F80), Color(0xFF43BA84))
            "knowledge" -> ZonePalette(Color(0xFFDCC694), Color(0xFFB59862), Color(0xFFE0A93E))
            "tech" -> ZonePalette(Color(0xFF8BC0E4), Color(0xFF5791BF), Color(0xFF459AE0))
            "info" -> ZonePalette(Color(0xFF88CAC2), Color(0xFF559F97), Color(0xFF3FB4A8))
            "car" -> ZonePalette(Color(0xFF98B0CC), Color(0xFF6882A4), Color(0xFF638EC4))
            "sports" -> ZonePalette(Color(0xFFE2AE90), Color(0xFFBC7F5E), Color(0xFFE2854B))
            "life" -> ZonePalette(Color(0xFFA2C9A2), Color(0xFF6E9D70), Color(0xFF60B268))
            "food" -> ZonePalette(Color(0xFFE5B48C), Color(0xFFC08659), Color(0xFFE59045))
            "animal" -> ZonePalette(Color(0xFFCDC48E), Color(0xFFA49860), Color(0xFFC9B444))
            "kichiku" -> ZonePalette(Color(0xFFC59CDE), Color(0xFF9668B8), Color(0xFFA864DC))
            "fashion" -> ZonePalette(Color(0xFFDA9EC5), Color(0xFFB06D9B), Color(0xFFD86BB2))
            "ent" -> ZonePalette(Color(0xFFAAA0E2), Color(0xFF7B6EC2), Color(0xFF8A74E6))
            "doc" -> ZonePalette(Color(0xFF80BDC9), Color(0xFF4F8E9D), Color(0xFF3D9FB4))
            "film" -> ZonePalette(Color(0xFFD9969E), Color(0xFFAE6772), Color(0xFFD65E6E))
            else -> ZonePalette(Color(0xFFA4B0C4), Color(0xFF74829A), Color(0xFF7B8CA6))
        }

    fun accentForZone(key: String): Color = paletteForZone(key).badgeTint
}

// ---------------------------------------------------------------------------
// 1. Upgraded Bilibili Spatial Video Card (16:9 cover + views/dm/duration + UP avatar)
// ---------------------------------------------------------------------------

@Composable
fun BiliVideoCard(
    l: Library,
    e: Entry,
    action: String = "detail",
    modifier: Modifier = Modifier,
    showHistoryBadge: Boolean = false,
) {
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val coverShape = RoundedCornerShape(14.dp)
    val showProgressBar = e.progress > 0L && e.duration > 0L
    val statsText =
        listOf(e.viewText, e.danmakuText)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
    val hasBottomLeft = (showHistoryBadge && e.subtitle.isNotBlank()) || statsText.isNotBlank()
    val hasDuration = e.duration > 0L
    val needsScrim = hasBottomLeft || hasDuration || showProgressBar

    Column(
        modifier
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name) { l.open(e, action) }
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(16f / 9f)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 160, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.025f else 1f)
                    }
                }
        ) {
            Box(
                Modifier.matchParentSize()
                    .clip(coverShape)
                    .border(BorderStroke(0.6.dp, PVColors.cardRim), coverShape)
            ) {
                Art(l.s, e.art.ifBlank { e.banner }, Modifier.fillMaxSize(), wideCard = true)

                if (needsScrim) {
                    Box(
                        Modifier.fillMaxWidth()
                            .height(54.dp)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    listOf(
                                        Color.Transparent,
                                        Color(0x55060709),
                                        Color(0xCC060709),
                                    )
                                )
                            )
                    )
                }

                // Restrained PGC / recommendation badge at top-left
                if (e.badge.isNotBlank() && e.badge != "LIVE") {
                    Box(
                        Modifier.align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xBA08090C))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.5.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            e.badge,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            color = Color.White.copy(alpha = 0.92f),
                        )
                    }
                }

                // Bottom-left: views · danmaku (or history resume status)
                if (hasBottomLeft) {
                    val leftLabel =
                        if (showHistoryBadge && e.subtitle.isNotBlank()) e.subtitle
                        else statsText
                    PVText(
                        leftLabel,
                        modifier =
                            Modifier.align(Alignment.BottomStart)
                                .padding(
                                    start = 9.dp,
                                    end = if (hasDuration) 64.dp else 9.dp,
                                    bottom = if (showProgressBar) 13.dp else 7.dp,
                                ),
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                fontFeatureSettings = "tnum",
                            ),
                        color =
                            if (showHistoryBadge && e.progress > 0L) PVColors.accent
                            else Color.White.copy(alpha = 0.88f),
                    )
                }

                // Bottom-right: crisp duration pill
                if (hasDuration) {
                    Box(
                        Modifier.align(Alignment.BottomEnd)
                            .padding(
                                end = 8.dp,
                                bottom = if (showProgressBar) 12.dp else 7.dp,
                            )
                            .clip(RoundedCornerShape(5.5.dp))
                            .background(Color(0xB808090B))
                            .border(0.5.dp, Color.White.copy(alpha = 0.14f), RoundedCornerShape(5.5.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            clock(e.duration),
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.94f),
                        )
                    }
                }

                if (showProgressBar) {
                    val ratio = (e.progress.toFloat() / e.duration).coerceIn(0f, 1f)
                    Box(
                        Modifier.align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 5.dp)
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

        // Below cover: 24dp UP circular avatar + natural 1~2-line title + UP name right underneath.
        // Reserve row alignment height on the whole metadata block (below UP name), never between title & author.
        val authorLabel =
            e.authorName.ifBlank { e.note.substringBefore(" · ").trim() }
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 58.dp)
                .padding(horizontal = 2.dp)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0.88f)
                    }
                },
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (e.authorAvatar.isNotBlank()) {
                Box(
                    Modifier.padding(top = 2.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.08f))
                        .border(0.6.dp, Color.White.copy(alpha = 0.20f), CircleShape)
                ) {
                    Art(l.s, e.authorAvatar, Modifier.fillMaxSize())
                }
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = e.name,
                    color = Color.White,
                    style =
                        PicoTheme.typography.bodyLarge.copy(
                            fontSize = 14.sp,
                            lineHeight = 19.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.1).sp,
                        ),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (authorLabel.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (e.authorAvatar.isBlank()) {
                            Glyph(icons.Person, color = PVColors.textTertiary, size = 12.dp)
                        }
                        PVText(
                            authorLabel,
                            style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                            color = PVColors.textSecondary,
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 2. Bilibili Live Room Card & Creator Card
// ---------------------------------------------------------------------------

@Composable
fun BiliLiveRoomCard(
    l: Library,
    e: Entry,
    modifier: Modifier = Modifier,
) {
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val coverShape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name) { l.play(e) }
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(16f / 9f)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 160, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.025f else 1f)
                    }
                }
        ) {
            Box(
                Modifier.matchParentSize()
                    .clip(coverShape)
                    .border(BorderStroke(0.6.dp, PVColors.cardRim), coverShape)
            ) {
                Art(l.s, e.art, Modifier.fillMaxSize(), wideCard = true)

                Box(
                    Modifier.fillMaxWidth()
                        .height(52.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(
                                listOf(Color.Transparent, Color(0x55060709), Color(0xCC060709))
                            )
                        )
                )

                // Top-right subtle LIVE micro-badge
                Row(
                    Modifier.align(Alignment.TopEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xC80A0B0E))
                        .border(0.6.dp, Color(0x88FF4D6D), CircleShape)
                        .padding(horizontal = 7.dp, vertical = 2.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(Modifier.size(5.5.dp).clip(CircleShape).background(Color(0xFFFF4D6D)))
                    PVText(
                        "LIVE",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 9.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.6.sp,
                            ),
                        color = Color.White,
                    )
                }

                // Bottom-left anchor name + bottom-right online count
                Row(
                    Modifier.align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 9.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    PVText(
                        e.authorName,
                        modifier = Modifier.weight(1f),
                        style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                        color = Color.White.copy(alpha = 0.92f),
                    )
                    if (e.subtitle.isNotBlank()) {
                        PVText(
                            e.subtitle,
                            style =
                                PicoTheme.typography.labelSmall.copy(
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    fontFeatureSettings = "tnum",
                                ),
                            color = Color.White.copy(alpha = 0.80f),
                            modifier = Modifier.padding(start = 8.dp),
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
                    .clip(coverShape)
                    .border(BorderStroke(1.5.dp, cardHoverRimBrush), coverShape)
            )
        }

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = e.name,
                color = Color.White,
                style =
                    PicoTheme.typography.bodyLarge.copy(
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (e.areaName.isNotBlank()) {
                PVText(
                    e.areaName,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textTertiary,
                )
            }
        }
    }
}

@Composable
fun BiliCreatorCard(
    l: Library,
    e: Entry,
    modifier: Modifier = Modifier,
) {
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .height(78.dp)
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick("UP 主 ${e.name}") { l.open(e, "detail") }
            .spatialHoverEffect {
                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                    scale(if (it.isActive) 1.02f else 1f)
                }
            }
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(shape)
                .background(Color.White.copy(alpha = 0.055f))
                .border(0.65.dp, Color.White.copy(alpha = 0.12f), shape)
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
        Row(
            Modifier.fillMaxSize().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(48.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            ) {
                Art(l.s, e.art, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                PVText(
                    e.name,
                    style = PicoTheme.typography.titleSmall.copy(fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                    color = Color.White,
                )
                val sub =
                    listOf(e.subtitle, e.note)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                if (sub.isNotBlank()) {
                    PVText(
                        sub,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 12.sp),
                        color = PVColors.textSecondary,
                    )
                }
            }
            Glyph(icons.KeyboardArrowRight, color = PVColors.textTertiary, size = 18.dp)
        }
    }
}

@Composable
private fun BiliPosterCard(
    l: Library,
    e: Entry,
    modifier: Modifier = Modifier,
) {
    val hoverGroup = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .spatialHoverEffectGroup(hoverGroup)
            .silentClick(e.name) { l.open(e, "detail") }
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(2f / 3f)
                .spatialHoverEffect {
                    animation(tween(durationMillis = 160, easing = FastOutSlowInEasing)) {
                        scale(if (it.isActive) 1.025f else 1f)
                    }
                }
        ) {
            Box(
                Modifier.matchParentSize()
                    .clip(shape)
                    .border(BorderStroke(0.6.dp, PVColors.cardRim), shape)
            ) {
                Art(l.s, e.art, Modifier.fillMaxSize())
                if (e.badge.isNotBlank()) {
                    Box(
                        Modifier.align(Alignment.TopEnd)
                            .padding(8.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color(0xC208090C))
                            .border(0.6.dp, Color.White.copy(alpha = 0.22f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        PVText(
                            e.badge,
                            style = PicoTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
                            color = Color.White.copy(alpha = 0.94f),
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
                    .clip(shape)
                    .border(BorderStroke(1.5.dp, cardHoverRimBrush), shape)
            )
        }
        Column(Modifier.padding(horizontal = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            PVText(
                e.name,
                style = PicoTheme.typography.bodyMedium.copy(fontSize = 13.5.sp, fontWeight = FontWeight.Medium),
                color = Color.White,
            )
            if (e.subtitle.isNotBlank()) {
                PVText(
                    e.subtitle,
                    style = PicoTheme.typography.bodySmall.copy(fontSize = 11.5.sp),
                    color = PVColors.textSecondary,
                )
            }
        }
    }
}

// Discover View (`发现`) now lives in dedicated `BiliDiscover.kt` (multi-color illustrated icons + 1:1 macaron tiles).

// ---------------------------------------------------------------------------
// 4. Live Channel View (`直播`: 关注开播头像行 + 大区/子区胶囊 + 4 列直播间网格)
// ---------------------------------------------------------------------------

@Composable
fun BiliLiveView(l: Library, winW: Dp) {
    val f = l.frame
    val p = f.page
    val areas = p.liveAreas.ifEmpty { BILI_DEFAULT_LIVE_PARENT_AREAS }
    val selectedParentId = p.selectedLiveParentAreaId
    val selectedSubId = p.selectedLiveSubAreaId
    val activeParent = areas.firstOrNull { it.id == selectedParentId } ?: areas.first()
    val subAreas = activeParent.subAreas
    val rooms = p.sections.firstOrNull()?.entries.orEmpty()
    val cols =
        when {
            winW >= 1650.dp -> 5
            winW >= 1080.dp -> 4
            winW >= 760.dp -> 3
            else -> 2
        }

    val pulseTransition = rememberInfiniteTransition(label = "liveRingPulse")
    val ringAlpha by
        pulseTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.92f,
            animationSpec =
                infiniteRepeatable(
                    animation = composeTween(durationMillis = 1500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse,
                ),
            label = "liveRingAlpha",
        )

    // Guarantee index 0 (`live_followed_anchor`) stays pinned at top when followed live streamers finish loading
    LaunchedEffect(p.upList.isNotEmpty()) {
        if (p.upList.isNotEmpty() && f.scroll.firstVisibleItemIndex <= 1 && f.scroll.firstVisibleItemScrollOffset == 0) {
            runCatching { f.scroll.scrollToItem(0) }
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = f.scroll,
        contentPadding = PaddingValues(top = 14.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // 1. Unified top header item (`live_header`) keeps index 0 anchored at top even when `upList` arrives async
        item(key = "live_header") {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (p.upList.isNotEmpty()) {
                    Column(
                        Modifier.fillMaxWidth().padding(bottom = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 36.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PVText(
                                "正在直播的关注",
                                style = PicoTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                                color = PVColors.textSecondary,
                            )
                            PVText(
                                "${p.upList.size}",
                                style = PicoTheme.typography.labelMedium.copy(fontSize = 12.sp, fontFeatureSettings = "tnum"),
                                color = PVColors.textTertiary,
                            )
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 36.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            items(p.upList, key = { "live_up_${it.liveRoomId}" }) { up ->
                                val grp = remember { SpatialHoverEffectGroup.obtain() }
                                Column(
                                    Modifier.width(78.dp)
                                        .spatialHoverEffectGroup(grp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .silentClick("${up.name} 直播中") {
                                            l.play(
                                                Entry(
                                                    id = "live:${up.liveRoomId}",
                                                    name = up.liveTitle.ifBlank { "${up.name}的直播间" },
                                                    art = up.avatar,
                                                    authorName = up.name,
                                                    authorAvatar = up.avatar,
                                                    authorMid = up.mid,
                                                    areaName = up.areaName,
                                                    liveRoomId = up.liveRoomId,
                                                    onlineCount = up.onlineCount,
                                                    badge = "LIVE",
                                                    itemType = "bili_live",
                                                )
                                            )
                                        },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Box(
                                        Modifier.size(64.dp)
                                            .spatialHoverEffect {
                                                animation(tween(durationMillis = 150, easing = FastOutSlowInEasing)) {
                                                    scale(if (it.isActive) 1.07f else 1f)
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Box(
                                            Modifier.size(62.dp)
                                                .clip(CircleShape)
                                                .border(
                                                    1.75.dp,
                                                    Color(0xFFFF5C8A).copy(alpha = ringAlpha),
                                                    CircleShape,
                                                )
                                                .padding(3.dp)
                                                .clip(CircleShape)
                                                .background(Color.White.copy(alpha = 0.08f))
                                        ) {
                                            Art(l.s, up.avatar, Modifier.fillMaxSize())
                                        }
                                        Box(
                                            Modifier.align(Alignment.BottomCenter)
                                                .clip(CircleShape)
                                                .background(Color(0xE8D63A66))
                                                .border(0.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                                                .padding(horizontal = 6.dp, vertical = 1.dp)
                                        ) {
                                            PVText(
                                                "直播中",
                                                style = PicoTheme.typography.labelSmall.copy(fontSize = 8.5.sp, fontWeight = FontWeight.Bold),
                                                color = Color.White,
                                            )
                                        }
                                    }
                                    PVText(
                                        up.name,
                                        style = PicoTheme.typography.labelMedium.copy(fontSize = 11.5.sp),
                                        color = PVColors.textPrimary.copy(alpha = 0.90f),
                                        textAlign = TextAlign.Center,
                                    )
                                }
                            }
                        }
                    }
                }

                // Parent Area Capsule Row + Refresh orb
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LazyRow(
                        Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        items(areas, key = { "parent_${it.id}" }) { area ->
                            BiliWhiteActivePill(
                                label = area.name,
                                selected = area.id == selectedParentId,
                                height = 38.dp,
                            ) {
                                l.selectFilter("${area.id}:0")
                            }
                        }
                    }
                    GlassIconButton(
                        icon = icons.Refresh,
                        label = "刷新直播",
                        size = 38.dp,
                        iconSize = 17.dp,
                        subtle = true,
                    ) {
                        l.refresh()
                    }
                }
            }
        }

        // 3. Sub-Area lightweight row (when parent area has sub-areas)
        if (subAreas.isNotEmpty()) {
            item(key = "live_sub_areas_${activeParent.id}") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    item(key = "sub_all") {
                        ObsidianNavTab(
                            label = "全部",
                            selected = selectedSubId == 0,
                            fontSizeSp = 12.5f,
                            horizontalPad = 13.dp,
                            height = 32.dp,
                        ) {
                            l.selectFilter("${activeParent.id}:0")
                        }
                    }
                    items(subAreas.take(24), key = { "sub_${it.id}" }) { sub ->
                        ObsidianNavTab(
                            label = sub.name,
                            selected = selectedSubId == sub.id,
                            fontSizeSp = 12.5f,
                            horizontalPad = 13.dp,
                            height = 32.dp,
                        ) {
                            l.selectFilter("${activeParent.id}:${sub.id}")
                        }
                    }
                }
            }
        }

        // 4. 4-Column 16:9 Live Room Grid
        val slotKeys = buildStableEntrySlotKeys(0, "live", rooms)
        val keyed = rooms.zip(slotKeys)
        items(
            items = keyed.chunked(cols),
            key = { row -> buildStableEntryRowKey(0, "live", row.map { it.second }) },
        ) { row ->
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                row.forEach { (room, slotKey) ->
                    key(slotKey) {
                        BiliLiveRoomCard(l, room, Modifier.weight(1f))
                    }
                }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        if (rooms.isEmpty() && l.busy) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 84.dp), contentAlignment = Alignment.Center) {
                    ObsidianBufferingCapsule()
                }
            }
        } else if (rooms.isEmpty() && !l.busy) {
            item {
                val hasInlineErr = f.loadError.isNotBlank()
                Box(Modifier.fillMaxWidth().padding(vertical = 72.dp, horizontal = 36.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Glyph(
                            if (hasInlineErr) icons.Info else BiliSpatialIcons.LiveBroadcast,
                            color = PVColors.textTertiary,
                            size = 38.dp,
                        )
                        PVText(
                            if (hasInlineErr) f.loadError else "当前分区暂无开播房间",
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
        } else if (p.next && f.loadingMore) {
            item {
                Box(Modifier.fillMaxWidth().padding(vertical = 18.dp), contentAlignment = Alignment.Center) {
                    CometSpinner(size = 18.dp)
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 5. Left Floating Spatial Augment Rail + Popular View (`热门`: 左外挂 168dp + 主窗全宽 4 列)
// ---------------------------------------------------------------------------

/**
 * Computes the height (dp) of the left-floating spatial `Augment` navigation rail for Bilibili
 * `热门` & `我的`: tracks ~80% of the Browse window height clamped into `[440, 700] dp` (invalid or
 * non-positive inputs safely fall back to `580f`), leaving ~100 dp breathing room top & bottom on
 * the default `900 dp` Browse window so it never crowds `TopNavBar` or the bottom CaptionBar.
 */
fun computeBrowseLeftRailHeightDp(windowHeightDp: Float): Float {
    if (!windowHeightDp.isFinite() || windowHeightDp <= 0f) return 580f
    return (windowHeightDp * 0.80f).coerceIn(440f, 700f)
}

@Composable
private fun BiliBrowseLeftRailAugment(
    width: Dp,
    height: Dp,
    horizontalPad: Dp,
    verticalPad: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Augment(
        anchor = NormalizedPoint3D(0f, 0.5f, 0f),
        alignment = AugmentContentAlignment.CenterRight,
        offset = DpOffset3D((-14).dp, 0.dp, 18.dp),
        rotation3D =
            Rotation3D(
                degree = 10f,
                axis = RotationAxis3D.Y,
                pivot = NormalizedPoint3D(1f, 0.5f, 0f),
            ),
        cornerRadius = 26.dp,
        enableMaterialBackground = true,
    ) {
        AttachKeyboardShortcutWindowBridge()
        Column(
            Modifier.width(width)
                .height(height)
                .obsidianAugment(26.dp)
                .padding(horizontal = horizontalPad, vertical = verticalPad),
            content = content,
        )
    }
}

private fun popularPrimaryIcon(id: String): ImageVector =
    when (id) {
        "weekly" -> BiliSpatialIcons.Sparkle
        "precious" -> BiliSpatialIcons.Trophy
        else -> icons.Whatshot
    }

@Composable
fun BiliPopularView(l: Library, winW: Dp, winH: Dp = 900.dp) {
    val f = l.frame
    val p = f.page
    val activeId = p.selectedFilterId.ifBlank { "popular" }
    val activeBoardTitle =
        remember(activeId) {
            val primary = BILI_POPULAR_PRIMARY_NAV.firstOrNull { it.id == activeId }
            if (primary != null) primary.name
            else {
                val rank = BILI_POPULAR_RANK_NAV.firstOrNull { it.id == activeId }
                if (rank != null) "${rank.name}排行榜" else "综合热门"
            }
        }
    val entries = p.sections.firstOrNull()?.entries.orEmpty()
    val cols = if (winW < 1080.dp) 3 else 4
    val railHeight = computeBrowseLeftRailHeightDp(winH.value).dp

    // Floating Left Spatial Augment Rail (168dp wide, +10deg subtle inward wrap, z = 18dp)
    BiliBrowseLeftRailAugment(
        width = 168.dp,
        height = railHeight,
        horizontalPad = 11.dp,
        verticalPad = 14.dp,
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BILI_POPULAR_PRIMARY_NAV.forEach { item ->
                BiliSideRailItem(
                    label = item.name,
                    selected = activeId == item.id,
                    height = 42.dp,
                    icon = popularPrimaryIcon(item.id),
                ) {
                    l.selectFilter(item.id)
                }
            }
            Spacer(Modifier.height(8.dp))
            HairlineHorizontalDivider(Modifier.padding(horizontal = 6.dp))
            PVText(
                "排行榜",
                modifier = Modifier.padding(start = 12.dp, top = 10.dp, bottom = 4.dp),
                style =
                    PicoTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 1.sp,
                    ),
                color = Color.White.copy(alpha = 0.38f),
            )
            BILI_POPULAR_RANK_NAV.forEach { item ->
                BiliSideRailItem(
                    label = item.name,
                    selected = activeId == item.id,
                    height = 38.dp,
                ) {
                    l.selectFilter(item.id)
                }
            }
        }
    }

    // 100% Full-Width Video Wall (flush horizontal alignment with 推荐 / 发现 / 直播)
    Box(Modifier.fillMaxSize().padding(start = 34.dp, end = 34.dp, top = 16.dp)) {
        if (l.busy && entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ObsidianBufferingCapsule()
            }
        } else if (entries.isEmpty()) {
            val hasInlineErr = f.loadError.isNotBlank()
            Box(Modifier.fillMaxSize().padding(horizontal = 36.dp), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Glyph(
                        if (hasInlineErr) icons.Info else icons.Whatshot,
                        color = PVColors.textTertiary,
                        size = 38.dp,
                    )
                    PVText(
                        if (hasInlineErr) f.loadError else "暂无热门内容",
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
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = f.scroll,
                contentPadding = PaddingValues(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "hot_board_header_$activeId") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PVText(
                            activeBoardTitle,
                            style =
                                PicoTheme.typography.headlineMedium.copy(
                                    fontSize = 19.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                        )
                        GlassIconButton(
                            icon = icons.Refresh,
                            label = "刷新 $activeBoardTitle",
                            size = 34.dp,
                            iconSize = 16.dp,
                            subtle = true,
                        ) {
                            l.refresh()
                        }
                    }
                }
                val slotKeys = buildStableEntrySlotKeys(0, activeId, entries)
                val keyed = entries.zip(slotKeys)
                items(
                    items = keyed.chunked(cols),
                    key = { row -> buildStableEntryRowKey(0, activeId, row.map { it.second }) },
                ) { row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(15.dp),
                    ) {
                        row.forEach { (entry, slotKey) ->
                            key(slotKey) {
                                BiliVideoCard(l, entry, "detail", Modifier.weight(1f))
                            }
                        }
                        repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
                    }
                }

                if (p.next && f.loadingMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                            CometSpinner(size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BiliSideRailItem(
    label: String,
    selected: Boolean,
    height: Dp = 42.dp,
    icon: ImageVector? = null,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(11.dp)
    Box(
        Modifier.fillMaxWidth()
            .height(height)
            .spatialHoverEffectGroup(group)
            .clip(shape)
            .silentClick(label, onClick),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (selected) {
            Box(
                Modifier.matchParentSize()
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.115f))
                    .border(0.6.dp, Color.White.copy(alpha = 0.18f), shape)
            )
            // Subtle optical left indicator pill (visionOS / spatial split-view language)
            Box(
                Modifier.align(Alignment.CenterStart)
                    .padding(start = 5.dp)
                    .width(2.5.dp)
                    .height(16.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.90f))
            )
        } else {
            Box(
                Modifier.matchParentSize()
                    .spatialHoverEffect {
                        animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                            alpha(if (it.isActive) 1f else 0f)
                        }
                    }
                    .clip(shape)
                    .background(Color.White.copy(alpha = 0.075f))
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (icon != null) {
                Glyph(
                    icon,
                    color = if (selected) Color.White else Color.White.copy(alpha = 0.56f),
                    size = 16.5.dp,
                )
            }
            PVText(
                label,
                modifier = Modifier.weight(1f),
                style =
                    PicoTheme.typography.titleSmall.copy(
                        fontSize = 13.5.sp,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                color = if (selected) Color.White else Color.White.copy(alpha = 0.64f),
            )
        }
    }
}

@Composable
private fun BiliWhiteActivePill(
    label: String,
    selected: Boolean,
    height: Dp = 36.dp,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    Box(
        Modifier.height(height)
            .spatialHoverEffectGroup(group)
            .clip(CircleShape)
            .silentClick(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .clip(CircleShape)
                .background(if (selected) PVColors.pillPrimaryBg else Color.White.copy(alpha = 0.07f))
                .let {
                    if (!selected) it.border(0.6.dp, Color.White.copy(alpha = 0.14f), CircleShape)
                    else it
                }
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
                    .background(Color.White.copy(alpha = 0.13f))
            )
        }
        PVText(
            label,
            modifier = Modifier.padding(horizontal = 16.dp),
            style =
                PicoTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = if (selected) PVColors.pillPrimaryFg else Color.White.copy(alpha = 0.88f),
        )
    }
}

// ---------------------------------------------------------------------------
// 6. Dynamic Top Followed UP Avatar Bar (`动态` 顶部关注 UP 主圆形头像栏)
// ---------------------------------------------------------------------------

@Composable
fun BiliDynamicUpBar(
    l: Library,
    upList: List<BiliUpBrief>,
    selectedFilterId: String,
) {
    if (upList.isEmpty()) return
    val selectedUp =
        if (selectedFilterId.startsWith("up:")) {
            val mid = selectedFilterId.removePrefix("up:")
            upList.firstOrNull { it.mid == mid }
        } else null

    Column(
        Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            PVText(
                if (selectedUp != null) "${selectedUp.name} 的动态" else "关注的 UP 主",
                style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                color = PVColors.textSecondary,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (selectedUp != null) {
                    Pill("进入 UP 空间", icons.Person, compact = true) {
                        l.visit(NavigationNode("up:${selectedUp.mid}", selectedUp.name, "bili_up"))
                    }
                }
                GlassIconButton(
                    icon = icons.Refresh,
                    label = "刷新动态",
                    size = 34.dp,
                    iconSize = 16.dp,
                    subtle = true,
                ) {
                    l.refresh()
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 36.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.Top,
        ) {
            item(key = "dyn_all") {
                val allSelected = selectedFilterId.isBlank()
                val grp = remember { SpatialHoverEffectGroup.obtain() }
                Column(
                    Modifier.width(64.dp)
                        .spatialHoverEffectGroup(grp)
                        .silentClick("全部动态") { l.selectFilter("") },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier.size(52.dp)
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                                    scale(if (it.isActive) 1.07f else 1f)
                                }
                            }
                            .clip(CircleShape)
                            .background(if (allSelected) PVColors.pillPrimaryBg else Color.White.copy(alpha = 0.08f))
                            .border(
                                if (allSelected) 1.5.dp else 0.75.dp,
                                if (allSelected) Color.White else Color.White.copy(alpha = 0.18f),
                                CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(
                            icons.List,
                            color = if (allSelected) PVColors.pillPrimaryFg else Color.White,
                            size = 20.dp,
                        )
                    }
                    PVText(
                        "全部",
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                fontWeight = if (allSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        color = if (allSelected) Color.White else PVColors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }

            items(upList, key = { "dyn_up_${it.mid}" }) { up ->
                val isSelected = selectedFilterId == "up:${up.mid}"
                val grp = remember { SpatialHoverEffectGroup.obtain() }
                Column(
                    Modifier.width(68.dp)
                        .spatialHoverEffectGroup(grp)
                        .silentClick("筛选 ${up.name} 动态") {
                            l.selectFilter(if (isSelected) "" else "up:${up.mid}")
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        Modifier.size(52.dp)
                            .spatialHoverEffect {
                                animation(tween(durationMillis = 145, easing = FastOutSlowInEasing)) {
                                    scale(if (it.isActive) 1.07f else 1f)
                                }
                            },
                    ) {
                        Box(
                            Modifier.matchParentSize()
                                .clip(CircleShape)
                                .border(
                                    if (isSelected) 2.dp else 0.75.dp,
                                    if (isSelected) Color.White else Color.White.copy(alpha = 0.22f),
                                    CircleShape,
                                )
                                .padding(if (isSelected) 2.dp else 0.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.08f))
                        ) {
                            Art(l.s, up.avatar, Modifier.fillMaxSize())
                        }
                        if (up.hasUpdate) {
                            Box(
                                Modifier.align(Alignment.TopEnd)
                                    .padding(2.dp)
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xFFFF4D6D))
                                    .border(1.2.dp, Color(0xFF0A0B0E), CircleShape)
                            )
                        }
                    }
                    PVText(
                        up.name,
                        style =
                            PicoTheme.typography.labelSmall.copy(
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        color = if (isSelected) Color.White else PVColors.textSecondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// 7. Personal Center (`我的`: 左窄 264dp + 右宽 1f 零跳页两栏空间布局)
// ---------------------------------------------------------------------------

private data class PersonalMenuItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
)

private val PERSONAL_MENU_ITEMS =
    listOf(
        PersonalMenuItem("history", "历史记录", BiliSpatialIcons.History),
        PersonalMenuItem("fav", "收藏与订阅", BiliSpatialIcons.StarOutline),
        PersonalMenuItem("toview", "稍后再看", BiliSpatialIcons.Clock),
        PersonalMenuItem("bangumi", "我的追番", icons.Tv),
        PersonalMenuItem("cinema", "我的追剧", icons.Movie),
    )

@Composable
fun BiliPersonalView(l: Library, winW: Dp, winH: Dp = 900.dp) {
    val f = l.frame
    val p = f.page
    val profile = p.profileHeader ?: AccountProfileHeader(isLoggedIn = l.s.isLoggedInBili)
    val rawFilter = p.selectedFilterId.ifBlank { "history" }
    val activeSection = rawFilter.substringBefore('|')
    val activeSubFolder = rawFilter.substringAfter('|', "")
    val entries = p.sections.firstOrNull()?.entries.orEmpty()
    val rightScroll = rememberLazyListState()
    var sessionStatusHint by remember { mutableStateOf("") }
    var refreshingSession by remember { mutableStateOf(false) }
    val railHeight = computeBrowseLeftRailHeightDp(winH.value).dp

    // Scroll right content back to top whenever menu or sub-folder changes
    LaunchedEffect(rawFilter) {
        runCatching { rightScroll.scrollToItem(0) }
    }

    // Infinite scroll inside Personal Center full-width content pane
    LaunchedEffect(f, p.next, p.sections, f.loadingMore, f.refreshing, l.busy, f.loadMoreError) {
        snapshotFlow {
                val info = rightScroll.layoutInfo
                val lastVis = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                shouldTriggerAutoLoadMore(
                    lastVisibleRowIndex = lastVis,
                    totalRowCount = info.totalItemsCount,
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
                if (shouldLoad) l.load(true)
            }
    }

    // Floating Left Spatial Augment Rail (196dp sleek rail, +10deg inward concave wrap, z = 18dp)
    BiliBrowseLeftRailAugment(
        width = 196.dp,
        height = railHeight,
        horizontalPad = 12.dp,
        verticalPad = 14.dp,
    ) {
        Column(
            Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (profile.isLoggedIn) {
                // Compact single-row identity header (stats live cleanly in right header strip)
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier.size(40.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .border(0.8.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                    ) {
                        Art(l.s, profile.avatar, Modifier.fillMaxSize())
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        PVText(
                            profile.name.ifBlank { l.s.name.removePrefix("B 站 · ") },
                            style = PicoTheme.typography.titleSmall.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
                        )
                        val tierMeta =
                            listOfNotNull(
                                profile.level.takeIf { it > 0 }?.let { "LV.$it" },
                                profile.vipLabel.takeIf { it.isNotBlank() },
                            ).joinToString(" · ")
                        if (tierMeta.isNotBlank()) {
                            PVText(
                                tierMeta,
                                style =
                                    PicoTheme.typography.labelSmall.copy(
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Medium,
                                        fontFeatureSettings = "tnum",
                                    ),
                                color = if (profile.vipLabel.isNotBlank()) PVColors.gold.copy(alpha = 0.90f) else PVColors.textTertiary,
                            )
                        }
                    }
                }
            } else {
                // Compact guest identity + crisp white QR sign-in pill
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        Box(
                            Modifier.size(34.dp)
                                .clip(CircleShape)
                                .background(Color.White.copy(alpha = 0.09f))
                                .border(0.6.dp, Color.White.copy(alpha = 0.16f), CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph(PVIcons.BrandBilibili, color = Color.White, size = 18.dp)
                        }
                        PVText(
                            if (profile.loginExpired) "登录已过期" else "未登录账号",
                            style = PicoTheme.typography.titleSmall.copy(fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold),
                        )
                    }
                    Pill("扫码登录", icons.QrCode, white = true, compact = true) {
                        l.modal("扫码登录")
                    }
                }
            }

            HairlineHorizontalDivider(Modifier.padding(horizontal = 4.dp))

            // Middle scrollable 6-item spatial menu
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                PERSONAL_MENU_ITEMS.forEach { item ->
                    val isSelected = activeSection == item.id
                    val resolvedIcon =
                        if (item.id == "fav" && isSelected) BiliSpatialIcons.StarFilled else item.icon
                    BiliSideRailItem(
                        label = item.label,
                        selected = isSelected,
                        height = 42.dp,
                        icon = resolvedIcon,
                    ) {
                        l.selectFilter(item.id)
                    }
                }
                BiliSideRailItem(
                    label = "我的关注",
                    selected = activeSection == "following",
                    height = 42.dp,
                    icon = icons.Person,
                ) {
                    l.selectFilter("following")
                }
            }

            // Minimal bottom session action pair when logged in
            if (profile.isLoggedIn) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (sessionStatusHint.isNotBlank()) {
                        PVText(
                            sessionStatusHint,
                            style = PicoTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = PVColors.accent,
                            modifier = Modifier.padding(horizontal = 4.dp),
                        )
                    }
                    HairlineHorizontalDivider(Modifier.padding(horizontal = 4.dp))
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BiliRailFooterAction(
                            label = if (refreshingSession) "刷新中" else "刷新",
                            icon = icons.Refresh,
                            modifier = Modifier.weight(1f),
                        ) {
                            if (!refreshingSession) {
                                refreshingSession = true
                                sessionStatusHint = ""
                                l.scope.launch {
                                    val (outcome, _) =
                                        withContext(Dispatchers.IO) { l.shelf.bili.refreshLoginStatus() }
                                    refreshingSession = false
                                    sessionStatusHint =
                                        when (outcome) {
                                            is CookieRefreshOutcome.Refreshed -> "登录态已续期"
                                            is CookieRefreshOutcome.Valid -> "登录态正常"
                                            is CookieRefreshOutcome.Expired -> "登录已过期"
                                            else -> "已刷新账号"
                                        }
                                    l.refresh()
                                }
                            }
                        }
                        BiliRailFooterAction(
                            label = "换号",
                            icon = icons.QrCode,
                            modifier = Modifier.weight(1f),
                        ) {
                            l.modal("扫码登录")
                        }
                    }
                }
            }
        }
    }

    // 100% Full-Width Personal Content Wall (flush alignment with 推荐 / 发现 / 直播)
    Box(Modifier.fillMaxSize().padding(start = 34.dp, end = 34.dp, top = 16.dp)) {
        if (!profile.isLoggedIn) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Glyph(icons.QrCode, color = PVColors.textTertiary, size = 44.dp)
                    PVText(
                        "扫码登录后即可浏览个人内容",
                        style = PicoTheme.typography.titleMedium,
                        color = PVColors.textSecondary,
                    )
                    Pill("立即扫码登录", icons.QrCode, white = true) { l.modal("扫码登录") }
                }
            }
        } else if (l.busy && entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                ObsidianBufferingCapsule()
            }
        } else {
            val sectionTitle =
                when (activeSection) {
                    "fav" -> "收藏与订阅"
                    "toview" -> "稍后再看"
                    "bangumi" -> "我的追番"
                    "cinema" -> "我的追剧"
                    "following" -> "我的关注"
                    else -> "历史记录"
                }
            val isPosterWall = activeSection == "bangumi" || activeSection == "cinema"
            val isFollowingList = activeSection == "following"
            val gridCols =
                when {
                    isPosterWall -> if (winW < 1100.dp) 4 else 5
                    isFollowingList -> if (winW < 1080.dp) 2 else 3
                    else -> if (winW < 1080.dp) 3 else 4
                }

            LazyColumn(
                Modifier.fillMaxSize(),
                state = rightScroll,
                contentPadding = PaddingValues(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // Header row: Section title (left) + clean inline 3-metric micro-strip & Refresh (right)
                item(key = "me_header_$activeSection") {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        PVText(
                            sectionTitle,
                            style = PicoTheme.typography.headlineMedium.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            BiliHeaderMetricStrip(
                                coins = profile.coins.ifBlank { "0" },
                                followingCount = profile.followingCount,
                                followerCount = profile.followerCount,
                                followingSelected = activeSection == "following",
                                onClickFollowing = { l.selectFilter("following") },
                            )
                            GlassIconButton(
                                icon = icons.Refresh,
                                label = "刷新 $sectionTitle",
                                size = 34.dp,
                                iconSize = 16.dp,
                                subtle = true,
                            ) {
                                l.refresh()
                            }
                        }
                    }
                }

                // Sub-folder capsules when inside `收藏与订阅`
                if (activeSection == "fav" && p.filters.isNotEmpty()) {
                    item(key = "me_fav_folders") {
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            items(p.filters, key = { it.id }) { folder ->
                                BiliWhiteActivePill(
                                    label = folder.name,
                                    selected = folder.id == activeSubFolder,
                                    height = 36.dp,
                                ) {
                                    l.selectFilter("fav|${folder.id}")
                                }
                            }
                        }
                    }
                }

                if (entries.isEmpty()) {
                    item {
                        val hasInlineErr = f.loadError.isNotBlank()
                        Box(
                            Modifier.fillMaxWidth().padding(vertical = 80.dp, horizontal = 24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                PVText(
                                    if (hasInlineErr) f.loadError else "这里暂时还是空的",
                                    style = PicoTheme.typography.titleMedium.copy(fontSize = 15.5.sp),
                                    color = if (hasInlineErr) PVColors.textSecondary else PVColors.textTertiary,
                                    maxLines = 3,
                                    textAlign = TextAlign.Center,
                                )
                                if (hasInlineErr) {
                                    Pill("重试", icons.Refresh, white = true) { l.load() }
                                }
                            }
                        }
                    }
                } else {
                    val slotKeys = buildStableEntrySlotKeys(0, rawFilter, entries)
                    val keyed = entries.zip(slotKeys)
                    items(
                        items = keyed.chunked(gridCols),
                        key = { row -> buildStableEntryRowKey(0, rawFilter, row.map { it.second }) },
                    ) { row ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                        ) {
                            row.forEach { (entry, slotKey) ->
                                key(slotKey) {
                                    when {
                                        isPosterWall -> BiliPosterCard(l, entry, Modifier.weight(1f))
                                        isFollowingList -> BiliCreatorCard(l, entry, Modifier.weight(1f))
                                        else ->
                                            BiliVideoCard(
                                                l = l,
                                                e = entry,
                                                action = if (activeSection == "history") "play" else "detail",
                                                modifier = Modifier.weight(1f),
                                                showHistoryBadge = activeSection == "history" || activeSection == "toview",
                                            )
                                    }
                                }
                            }
                            repeat(gridCols - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }

                if (p.next && f.loadingMore) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
                            CometSpinner(size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileMicroBadge(label: String, color: Color) {
    Box(
        Modifier.clip(RoundedCornerShape(5.dp))
            .background(color.copy(alpha = 0.14f))
            .border(0.6.dp, color.copy(alpha = 0.34f), RoundedCornerShape(5.dp))
            .padding(horizontal = 6.dp, vertical = 1.5.dp)
    ) {
        PVText(
            label,
            style = PicoTheme.typography.labelSmall.copy(fontSize = 10.sp, fontWeight = FontWeight.SemiBold),
            color = color,
        )
    }
}

/**
 * Restrained inline typographic 3-metric strip rendered in the `我的` main content header
 * (zero card-in-card box soup; clickable `关注` strictly obeys B3110 OS 6.4 `.clip` before `.silentClick`).
 */
@Composable
private fun BiliHeaderMetricStrip(
    coins: String,
    followingCount: Long,
    followerCount: Long,
    followingSelected: Boolean,
    onClickFollowing: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BiliHeaderMetricChip(label = "硬币", value = coins)
        Box(Modifier.width(0.5.dp).height(13.dp).background(Color.White.copy(alpha = 0.14f)))
        BiliHeaderMetricChip(
            label = "关注",
            value = formatBiliCompactCount(followingCount),
            selected = followingSelected,
            onClick = onClickFollowing,
        )
        Box(Modifier.width(0.5.dp).height(13.dp).background(Color.White.copy(alpha = 0.14f)))
        BiliHeaderMetricChip(label = "粉丝", value = formatBiliCompactCount(followerCount))
    }
}

@Composable
private fun BiliHeaderMetricChip(
    label: String,
    value: String,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = CircleShape
    Box(
        Modifier.height(30.dp)
            .let { base ->
                if (onClick != null)
                    base.spatialHoverEffectGroup(group).clip(shape).silentClick("我的$label", onClick)
                else base
            },
        contentAlignment = Alignment.Center,
    ) {
        if (onClick != null) {
            if (selected) {
                Box(
                    Modifier.matchParentSize()
                        .background(Color.White.copy(alpha = 0.13f), shape)
                        .border(0.6.dp, Color.White.copy(alpha = 0.24f), shape)
                )
            } else {
                Box(
                    Modifier.matchParentSize()
                        .spatialHoverEffect {
                            animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                                alpha(if (it.isActive) 1f else 0f)
                            }
                        }
                        .background(Color.White.copy(alpha = 0.09f), shape)
                )
            }
        }
        Row(
            Modifier.padding(horizontal = if (onClick != null) 10.dp else 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            PVText(
                label,
                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                color = if (selected) Color.White else PVColors.textTertiary,
            )
            PVText(
                value,
                style =
                    PicoTheme.typography.labelMedium.copy(
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                    ),
                color = if (selected) Color.White else Color.White.copy(alpha = 0.88f),
            )
        }
    }
}

@Composable
private fun BiliRailFooterAction(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val group = remember { SpatialHoverEffectGroup.obtain() }
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier
            .height(36.dp)
            .spatialHoverEffectGroup(group)
            .clip(shape)
            .silentClick(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .spatialHoverEffect {
                    animation(tween(durationMillis = 135, easing = FastOutSlowInEasing)) {
                        alpha(if (it.isActive) 1f else 0f)
                    }
                }
                .clip(shape)
                .background(Color.White.copy(alpha = 0.085f))
        )
        Row(
            Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Glyph(icon, color = Color.White.copy(alpha = 0.62f), size = 14.dp)
            PVText(
                label,
                style = PicoTheme.typography.labelSmall.copy(fontSize = 11.5.sp, fontWeight = FontWeight.Medium),
                color = Color.White.copy(alpha = 0.68f),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 8. UP Space Header Card (`up:<mid>` 顶部 UP 主信息 + 排序切换)
// ---------------------------------------------------------------------------

@Composable
fun BiliUpSpaceHeader(
    l: Library,
    header: AccountProfileHeader,
    activeSortId: String,
    onSelectSort: (String) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().padding(start = 36.dp, end = 36.dp, top = 8.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(20.dp))
                .background(Color.White.copy(alpha = 0.055f))
                .border(0.75.dp, Color.White.copy(alpha = 0.13f), RoundedCornerShape(20.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Box(
                Modifier.size(64.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.08f))
                    .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
            ) {
                Art(l.s, header.avatar, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PVText(
                        header.name,
                        style = PicoTheme.typography.headlineSmall.copy(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
                    )
                    if (header.level > 0) {
                        ProfileMicroBadge("LV.${header.level}", Color.White.copy(alpha = 0.86f))
                    }
                    if (header.vipLabel.isNotBlank()) {
                        ProfileMicroBadge(header.vipLabel, PVColors.gold)
                    }
                }
                if (header.sign.isNotBlank()) {
                    PVText(
                        header.sign,
                        style = PicoTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = PVColors.textSecondary,
                        maxLines = 2,
                    )
                }
                val statText =
                    listOfNotNull(
                        if (header.followerCount > 0L) "粉丝 ${formatBiliCompactCount(header.followerCount)}" else null,
                        if (header.followingCount > 0L) "关注 ${formatBiliCompactCount(header.followingCount)}" else null,
                    ).joinToString("  ·  ")
                if (statText.isNotBlank()) {
                    PVText(
                        statText,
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
                if (header.mid.isNotBlank() && header.mid != l.s.accountScope) {
                    BiliFollowCreatorButton(
                        l = l,
                        mid = header.mid,
                        initialFollowing = header.isFollowing,
                        height = 44.dp,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    BILI_UP_SPACE_SORTS.forEach { sort ->
                        BiliWhiteActivePill(
                            label = sort.name,
                            selected = activeSortId == sort.id,
                            height = 36.dp,
                        ) {
                            onSelectSort(sort.id)
                        }
                    }
                }
            }
        }
    }
}

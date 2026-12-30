package dev.njzy.purevideo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Precision SF-Symbols-inspired custom spatial iconography supplementing local rounded icons. */
object PVIcons {
    val LocalNetwork: ImageVector by lazy {
        ImageVector.Builder("LocalNetwork", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(stroke = SolidColor(Color.White), strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
                    moveTo(12f, 8f)
                    verticalLineTo(12f)
                    moveTo(5f, 16f)
                    verticalLineTo(12f)
                    horizontalLineTo(19f)
                    verticalLineTo(16f)
                    for ((x, y) in listOf(12f to 5f, 5f to 19f, 19f to 19f)) {
                        moveTo(x - 3f, y)
                        arcTo(3f, 3f, 0f, true, true, x + 3f, y)
                        arcTo(3f, 3f, 0f, true, true, x - 3f, y)
                        close()
                    }
                }
            }
            .build()
    }

    /** Generic dynamic JS plugin / modular extension icon (rounded square with interlocking prism). */
    val BrandPlugin: ImageVector by lazy {
        ImageVector.Builder("BrandPlugin", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    // Rounded modular block with plug notch
                    moveTo(9.5f, 4.5f)
                    arcTo(2.1f, 2.1f, 0f, true, true, 13.7f, 4.5f)
                    lineTo(17.5f, 4.5f)
                    arcTo(2f, 2f, 0f, false, true, 19.5f, 6.5f)
                    lineTo(19.5f, 10.3f)
                    arcTo(2.1f, 2.1f, 0f, true, true, 19.5f, 14.5f)
                    lineTo(19.5f, 17.5f)
                    arcTo(2f, 2f, 0f, false, true, 17.5f, 19.5f)
                    lineTo(6.5f, 19.5f)
                    arcTo(2f, 2f, 0f, false, true, 4.5f, 17.5f)
                    lineTo(4.5f, 6.5f)
                    arcTo(2f, 2f, 0f, false, true, 6.5f, 4.5f)
                    close()
                }
            }
            .build()
    }

    /** Generic wide-screen play badge icon usable by video-platform plugins declaring `icon: "play_screen"`. */
    val BrandPlayScreen: ImageVector by lazy {
        ImageVector.Builder("BrandPlayScreen", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
                    moveTo(12f, 4.2f)
                    curveTo(2.1f, 4.2f, 1f, 4.5f, 1f, 12f)
                    curveTo(1f, 19.5f, 2.1f, 19.8f, 12f, 19.8f)
                    curveTo(21.9f, 19.8f, 23f, 19.5f, 23f, 12f)
                    curveTo(23f, 4.5f, 21.9f, 4.2f, 12f, 4.2f)
                    close()
                    moveTo(9.8f, 8.5f)
                    lineTo(16f, 12f)
                    lineTo(9.8f, 15.5f)
                    close()
                }
            }
            .build()
    }

    fun resolvePluginIcon(iconKey: String?): ImageVector =
        when (iconKey?.trim()?.lowercase()) {
            "play_screen", "video_platform", "youtube", "play" -> BrandPlayScreen
            else -> BrandPlugin
        }

    val MoreHoriz: ImageVector by lazy {
        ImageVector.Builder("MoreHoriz", 24.dp, 24.dp, 24f, 24f)
            .apply {
                listOf(6f, 12f, 18f).forEach { cx ->
                    path(fill = SolidColor(Color.White)) {
                        moveTo(cx + 1.75f, 12f)
                        arcTo(1.75f, 1.75f, 0f, true, true, cx - 1.75f, 12f)
                        arcTo(1.75f, 1.75f, 0f, true, true, cx + 1.75f, 12f)
                        close()
                    }
                }
            }
            .build()
    }

    val AudioWave: ImageVector by lazy {
        ImageVector.Builder("AudioWave", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // 4 balanced rounded waveform bars: unmistakable audio-track glyph distinct from volume speaker
                val bars = listOf(5.5f to 7f, 9.8f to 14f, 14.2f to 10f, 18.5f to 6f)
                bars.forEach { (x, h) ->
                    val top = 12f - h / 2f
                    val bot = 12f + h / 2f
                    path(
                        stroke = SolidColor(Color.White),
                        strokeLineWidth = 2.1f,
                        strokeLineCap = StrokeCap.Round,
                    ) {
                        moveTo(x, top)
                        lineTo(x, bot)
                    }
                }
            }
            .build()
    }

    val Danmaku: ImageVector by lazy {
        ImageVector.Builder("Danmaku", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Clean rounded cinema frame with two floating bullet-comment streaks
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(5.2f, 5.5f)
                    lineTo(18.8f, 5.5f)
                    quadTo(21f, 5.5f, 21f, 7.7f)
                    lineTo(21f, 16.3f)
                    quadTo(21f, 18.5f, 18.8f, 18.5f)
                    lineTo(5.2f, 18.5f)
                    quadTo(3f, 18.5f, 3f, 16.3f)
                    lineTo(3f, 7.7f)
                    quadTo(3f, 5.5f, 5.2f, 5.5f)
                    close()
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(6.8f, 10f)
                    lineTo(14.5f, 10f)
                    moveTo(10.2f, 14f)
                    lineTo(17.2f, 14f)
                }
            }
            .build()
    }

    val VolumeMuted: ImageVector by lazy {
        ImageVector.Builder("VolumeMuted", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White)) {
                    moveTo(4.5f, 9.5f)
                    lineTo(8.5f, 9.5f)
                    lineTo(13.2f, 5.4f)
                    quadTo(14f, 4.7f, 14f, 5.7f)
                    lineTo(14f, 18.3f)
                    quadTo(14f, 19.3f, 13.2f, 18.6f)
                    lineTo(8.5f, 14.5f)
                    lineTo(4.5f, 14.5f)
                    quadTo(3.5f, 14.5f, 3.5f, 13.5f)
                    lineTo(3.5f, 10.5f)
                    quadTo(3.5f, 9.5f, 4.5f, 9.5f)
                    close()
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(16.8f, 9.5f)
                    lineTo(20.8f, 14.5f)
                    moveTo(20.8f, 9.5f)
                    lineTo(16.8f, 14.5f)
                }
            }
            .build()
    }

    val Sliders: ImageVector by lazy {
        ImageVector.Builder("Sliders", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(4f, 7.5f)
                    lineTo(20f, 7.5f)
                    moveTo(4f, 12f)
                    lineTo(20f, 12f)
                    moveTo(4f, 16.5f)
                    lineTo(20f, 16.5f)
                }
                listOf(15.5f to 7.5f, 8.5f to 12f, 14f to 16.5f).forEach { (cx, cy) ->
                    path(fill = SolidColor(Color.White)) {
                        moveTo(cx + 2.1f, cy)
                        arcTo(2.1f, 2.1f, 0f, true, true, cx - 2.1f, cy)
                        arcTo(2.1f, 2.1f, 0f, true, true, cx + 2.1f, cy)
                        close()
                    }
                }
            }
            .build()
    }

    val SidePanel: ImageVector by lazy {
        ImageVector.Builder("SidePanel", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Rounded spatial window frame with left wing sidebar split
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(5.2f, 5f)
                    lineTo(18.8f, 5f)
                    quadTo(21f, 5f, 21f, 7.2f)
                    lineTo(21f, 16.8f)
                    quadTo(21f, 19f, 18.8f, 19f)
                    lineTo(5.2f, 19f)
                    quadTo(3f, 19f, 3f, 16.8f)
                    lineTo(3f, 7.2f)
                    quadTo(3f, 5f, 5.2f, 5f)
                    close()
                    moveTo(9.5f, 5.5f)
                    lineTo(9.5f, 18.5f)
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.6f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(5.5f, 9.5f)
                    lineTo(7.2f, 9.5f)
                    moveTo(5.5f, 12.5f)
                    lineTo(7.2f, 12.5f)
                    moveTo(5.5f, 15.5f)
                    lineTo(7.2f, 15.5f)
                }
            }
            .build()
    }

    /** Crisp 3-panel spatial cinema dual-wing glyph (left detail wing | main screen | right comments wing). */
    val DualWings: ImageVector by lazy {
        ImageVector.Builder("DualWings", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Center cinema frame
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(8.5f, 6.2f)
                    lineTo(15.5f, 6.2f)
                    quadTo(17.1f, 6.2f, 17.1f, 7.8f)
                    lineTo(17.1f, 16.2f)
                    quadTo(17.1f, 17.8f, 15.5f, 17.8f)
                    lineTo(8.5f, 17.8f)
                    quadTo(6.9f, 17.8f, 6.9f, 16.2f)
                    lineTo(6.9f, 7.8f)
                    quadTo(6.9f, 6.2f, 8.5f, 6.2f)
                    close()
                }
                // Left & right angled spatial wings flanking the cinema screen
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(4.6f, 6.2f)
                    lineTo(3.2f, 7.4f)
                    lineTo(3.2f, 16.6f)
                    lineTo(4.6f, 17.8f)
                    moveTo(19.4f, 6.2f)
                    lineTo(20.8f, 7.4f)
                    lineTo(20.8f, 16.6f)
                    lineTo(19.4f, 17.8f)
                }
            }
            .build()
    }

    val Comments: ImageVector by lazy {
        ImageVector.Builder("Comments", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(5.5f, 5.5f)
                    lineTo(18.5f, 5.5f)
                    quadTo(20.5f, 5.5f, 20.5f, 7.5f)
                    lineTo(20.5f, 14.5f)
                    quadTo(20.5f, 16.5f, 18.5f, 16.5f)
                    lineTo(10.2f, 16.5f)
                    lineTo(6.2f, 19.6f)
                    lineTo(6.2f, 16.5f)
                    lineTo(5.5f, 16.5f)
                    quadTo(3.5f, 16.5f, 3.5f, 14.5f)
                    lineTo(3.5f, 7.5f)
                    quadTo(3.5f, 5.5f, 5.5f, 5.5f)
                    close()
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.7f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(7.5f, 10f)
                    lineTo(16.5f, 10f)
                    moveTo(7.5f, 13.2f)
                    lineTo(13.2f, 13.2f)
                }
            }
            .build()
    }

    val QualitySpark: ImageVector by lazy {
        ImageVector.Builder("QualitySpark", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Crisp cinema resolution frame with inner diamond glint
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(5.2f, 5.5f)
                    lineTo(18.8f, 5.5f)
                    quadTo(21f, 5.5f, 21f, 7.7f)
                    lineTo(21f, 16.3f)
                    quadTo(21f, 18.5f, 18.8f, 18.5f)
                    lineTo(5.2f, 18.5f)
                    quadTo(3f, 18.5f, 3f, 16.3f)
                    lineTo(3f, 7.7f)
                    quadTo(3f, 5.5f, 5.2f, 5.5f)
                    close()
                }
                path(fill = SolidColor(Color.White)) {
                    moveTo(12f, 8.2f)
                    lineTo(13.1f, 10.9f)
                    lineTo(15.8f, 12f)
                    lineTo(13.1f, 13.1f)
                    lineTo(12f, 15.8f)
                    lineTo(10.9f, 13.1f)
                    lineTo(8.2f, 12f)
                    lineTo(10.9f, 10.9f)
                    close()
                }
            }
            .build()
    }

    val ThumbUpSmall: ImageVector by lazy {
        ImageVector.Builder("ThumbUpSmall", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(7.5f, 11f)
                    lineTo(11f, 4.5f)
                    quadTo(12.2f, 4.5f, 12.6f, 5.8f)
                    lineTo(12f, 9.5f)
                    lineTo(17.8f, 9.5f)
                    quadTo(19.6f, 9.5f, 19.2f, 11.4f)
                    lineTo(18.1f, 17.5f)
                    quadTo(17.8f, 19f, 16.2f, 19f)
                    lineTo(7.5f, 19f)
                    close()
                    moveTo(4.2f, 11f)
                    lineTo(4.2f, 19f)
                }
            }
            .build()
    }

    /** Official-proportion Emby geometric diamond play mark (razor-sharp at 16-20dp). */
    val BrandEmby: ImageVector by lazy {
        ImageVector.Builder("BrandEmby", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
                    // Soft-cornered outer diamond
                    moveTo(12f, 2.8f)
                    quadTo(12.9f, 2.8f, 13.5f, 3.4f)
                    lineTo(20.6f, 10.5f)
                    quadTo(21.2f, 11.1f, 21.2f, 12f)
                    quadTo(21.2f, 12.9f, 20.6f, 13.5f)
                    lineTo(13.5f, 20.6f)
                    quadTo(12.9f, 21.2f, 12f, 21.2f)
                    quadTo(11.1f, 21.2f, 10.5f, 20.6f)
                    lineTo(3.4f, 13.5f)
                    quadTo(2.8f, 12.9f, 2.8f, 12f)
                    quadTo(2.8f, 11.1f, 3.4f, 10.5f)
                    lineTo(10.5f, 3.4f)
                    quadTo(11.1f, 2.8f, 12f, 2.8f)
                    close()
                    // Crisp inner right-pointing play triangle cutout
                    moveTo(9.7f, 8.2f)
                    lineTo(16.4f, 12f)
                    lineTo(9.7f, 15.8f)
                    close()
                }
            }
            .build()
    }

    /** Official-proportion Jellyfin nested jellyfish rounded-triangle mark. */
    val BrandJellyfin: ImageVector by lazy {
        ImageVector.Builder("BrandJellyfin", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White), pathFillType = PathFillType.EvenOdd) {
                    // Outer organic rounded triangle
                    moveTo(12f, 3.0f)
                    curveTo(14.0f, 3.0f, 20.6f, 15.2f, 20.4f, 18.0f)
                    curveTo(20.2f, 20.2f, 16.4f, 20.6f, 12f, 20.6f)
                    curveTo(7.6f, 20.6f, 3.8f, 20.2f, 3.6f, 18.0f)
                    curveTo(3.4f, 15.2f, 10.0f, 3.0f, 12f, 3.0f)
                    close()
                    // Inner hollow ring cutout
                    moveTo(12f, 7.6f)
                    curveTo(10.8f, 7.6f, 7.1f, 14.6f, 7.2f, 16.3f)
                    curveTo(7.3f, 17.6f, 9.5f, 17.8f, 12f, 17.8f)
                    curveTo(14.5f, 17.8f, 16.7f, 17.6f, 16.8f, 16.3f)
                    curveTo(16.9f, 14.6f, 13.2f, 7.6f, 12f, 7.6f)
                    close()
                }
                // Iconic inner solid droplet core
                path(fill = SolidColor(Color.White)) {
                    moveTo(12f, 11.2f)
                    curveTo(12.8f, 11.2f, 14.4f, 14.5f, 14.3f, 15.4f)
                    curveTo(14.2f, 16.1f, 13.2f, 16.2f, 12f, 16.2f)
                    curveTo(10.8f, 16.2f, 9.8f, 16.1f, 9.7f, 15.4f)
                    curveTo(9.6f, 14.5f, 11.2f, 11.2f, 12f, 11.2f)
                    close()
                }
            }
            .build()
    }

    /** Iconic Bilibili little TV brand mark (dual antennas + rounded screen + expressive eyes). */
    val BrandBilibili: ImageVector by lazy {
        ImageVector.Builder("BrandBilibili", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Dual antennas
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(7.8f, 3.8f)
                    lineTo(10.3f, 6.8f)
                    moveTo(16.2f, 3.8f)
                    lineTo(13.7f, 6.8f)
                }
                // Rounded TV frame
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(6.0f, 6.8f)
                    lineTo(18.0f, 6.8f)
                    quadTo(20.6f, 6.8f, 20.6f, 9.4f)
                    lineTo(20.6f, 16.6f)
                    quadTo(20.6f, 19.2f, 18.0f, 19.2f)
                    lineTo(6.0f, 19.2f)
                    quadTo(3.4f, 19.2f, 3.4f, 16.6f)
                    lineTo(3.4f, 9.4f)
                    quadTo(3.4f, 6.8f, 6.0f, 6.8f)
                    close()
                }
                // Iconic twin eyes
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(8.7f, 11.6f)
                    lineTo(8.7f, 14.4f)
                    moveTo(15.3f, 11.6f)
                    lineTo(15.3f, 14.4f)
                }
            }
            .build()
    }

    /** Crisp WebDAV cloud-drive icon (cloud silhouette + mounted drive base bar). */
    val BrandWebDav: ImageVector by lazy {
        ImageVector.Builder("BrandWebDav", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(7.2f, 15.8f)
                    lineTo(17.2f, 15.8f)
                    curveTo(19.4f, 15.8f, 20.8f, 14.3f, 20.8f, 12.3f)
                    curveTo(20.8f, 10.4f, 19.4f, 9.0f, 17.5f, 8.9f)
                    curveTo(16.9f, 6.4f, 14.7f, 4.8f, 12.0f, 4.8f)
                    curveTo(9.1f, 4.8f, 6.8f, 6.9f, 6.4f, 9.6f)
                    curveTo(4.6f, 9.9f, 3.2f, 11.3f, 3.2f, 13.0f)
                    curveTo(3.2f, 14.6f, 4.7f, 15.8f, 7.2f, 15.8f)
                    close()
                }
                // Mounted network drive link line + center node
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.8f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(6.2f, 19.2f)
                    lineTo(17.8f, 19.2f)
                    moveTo(12.0f, 15.8f)
                    lineTo(12.0f, 19.2f)
                }
            }
            .build()
    }

    val SmbServer: ImageVector by lazy {
        ImageVector.Builder("SmbServer", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Clean two-bay NAS chassis icon for SMB shares
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(5.2f, 5f)
                    lineTo(18.8f, 5f)
                    quadTo(20.5f, 5f, 20.5f, 6.7f)
                    lineTo(20.5f, 9.8f)
                    quadTo(20.5f, 11.5f, 18.8f, 11.5f)
                    lineTo(5.2f, 11.5f)
                    quadTo(3.5f, 11.5f, 3.5f, 9.8f)
                    lineTo(3.5f, 6.7f)
                    quadTo(3.5f, 5f, 5.2f, 5f)
                    close()
                    moveTo(5.2f, 12.5f)
                    lineTo(18.8f, 12.5f)
                    quadTo(20.5f, 12.5f, 20.5f, 14.2f)
                    lineTo(20.5f, 17.3f)
                    quadTo(20.5f, 19f, 18.8f, 19f)
                    lineTo(5.2f, 19f)
                    quadTo(3.5f, 19f, 3.5f, 17.3f)
                    lineTo(3.5f, 14.2f)
                    quadTo(3.5f, 12.5f, 5.2f, 12.5f)
                    close()
                }
                listOf(8.25f, 15.75f).forEach { cy ->
                    path(fill = SolidColor(Color.White)) {
                        moveTo(8.1f, cy)
                        arcTo(1.1f, 1.1f, 0f, true, true, 5.9f, cy)
                        arcTo(1.1f, 1.1f, 0f, true, true, 8.1f, cy)
                        close()
                    }
                }
            }
            .build()
    }

    val SkipPrevious: ImageVector by lazy {
        ImageVector.Builder("SkipPrevious", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.2f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(6.5f, 6.8f)
                    lineTo(6.5f, 17.2f)
                }
                path(fill = SolidColor(Color.White)) {
                    moveTo(17.8f, 6.8f)
                    lineTo(9.2f, 12f)
                    lineTo(17.8f, 17.2f)
                    close()
                }
            }
            .build()
    }

    val SkipNext: ImageVector by lazy {
        ImageVector.Builder("SkipNext", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White)) {
                    moveTo(6.2f, 6.8f)
                    lineTo(14.8f, 12f)
                    lineTo(6.2f, 17.2f)
                    close()
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.2f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(17.5f, 6.8f)
                    lineTo(17.5f, 17.2f)
                }
            }
            .build()
    }

    /** VisionOS / PICO OS 6 minimal Passthrough real-world viewfinder (4 soft corners + crisp dot). */
    val ScenePassthrough: ImageVector by lazy {
        ImageVector.Builder("ScenePassthrough", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    // Top-left corner
                    moveTo(4.2f, 8.6f)
                    lineTo(4.2f, 6.4f)
                    quadTo(4.2f, 4.4f, 6.2f, 4.4f)
                    lineTo(8.6f, 4.4f)
                    // Top-right corner
                    moveTo(15.4f, 4.4f)
                    lineTo(17.8f, 4.4f)
                    quadTo(19.8f, 4.4f, 19.8f, 6.4f)
                    lineTo(19.8f, 8.6f)
                    // Bottom-right corner
                    moveTo(19.8f, 15.4f)
                    lineTo(19.8f, 17.6f)
                    quadTo(19.8f, 19.6f, 17.8f, 19.6f)
                    lineTo(15.4f, 19.6f)
                    // Bottom-left corner
                    moveTo(8.6f, 19.6f)
                    lineTo(6.2f, 19.6f)
                    quadTo(4.2f, 19.6f, 4.2f, 17.6f)
                    lineTo(4.2f, 15.4f)
                }
                // Crisp centered spatial focal dot
                path(fill = SolidColor(Color.White)) {
                    moveTo(14.5f, 12f)
                    arcTo(2.5f, 2.5f, 0f, true, true, 9.5f, 12f)
                    arcTo(2.5f, 2.5f, 0f, true, true, 14.5f, 12f)
                    close()
                }
            }
            .build()
    }

    /** Minimal contrast half-lit / half-dimmed circle icon for Soft Dimmed ambiance. */
    val SceneDimmed: ImageVector by lazy {
        ImageVector.Builder("SceneDimmed", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                ) {
                    moveTo(19.4f, 12f)
                    arcTo(7.4f, 7.4f, 0f, true, true, 4.6f, 12f)
                    arcTo(7.4f, 7.4f, 0f, true, true, 19.4f, 12f)
                    close()
                }
                path(fill = SolidColor(Color.White)) {
                    moveTo(12f, 4.6f)
                    arcTo(7.4f, 7.4f, 0f, false, true, 12f, 19.4f)
                    close()
                }
            }
            .build()
    }

    /** Minimal crescent moon + single crisp star icon for Pure Black Void cinema. */
    val ScenePureBlack: ImageVector by lazy {
        ImageVector.Builder("ScenePureBlack", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(fill = SolidColor(Color.White)) {
                    moveTo(14.6f, 4.8f)
                    arcTo(7.5f, 7.5f, 0f, true, false, 19.3f, 16.5f)
                    arcTo(6.0f, 6.0f, 0f, true, true, 14.6f, 4.8f)
                    close()
                }
                path(fill = SolidColor(Color.White)) {
                    moveTo(18.2f, 5.8f)
                    lineTo(18.8f, 7.3f)
                    lineTo(20.3f, 7.9f)
                    lineTo(18.8f, 8.5f)
                    lineTo(18.2f, 10.0f)
                    lineTo(17.6f, 8.5f)
                    lineTo(16.1f, 7.9f)
                    lineTo(17.6f, 7.3f)
                    close()
                }
            }
            .build()
    }

    /**
     * High-precision official-proportion solid Dolby Double-D mark:
     * Two plump symmetric solid D shapes facing inward with a crisp negative-space center gap,
     * staying razor-sharp at 12-14dp without thin-stroke anti-aliasing blur.
     */
    val DolbyDoubleD: ImageVector by lazy {
        ImageVector.Builder("DolbyDoubleD", 22.dp, 14.dp, 22f, 14f)
            .apply {
                // Left solid D (straight vertical outer edge on left, true semicircle bulge toward center)
                path(fill = SolidColor(Color.White)) {
                    moveTo(1.0f, 1.2f)
                    lineTo(4.2f, 1.2f)
                    arcTo(5.8f, 5.8f, 0f, false, true, 4.2f, 12.8f)
                    lineTo(1.0f, 12.8f)
                    close()
                }
                // Right mirrored solid D (true semicircle bulge facing left, straight outer edge on right)
                path(fill = SolidColor(Color.White)) {
                    moveTo(21.0f, 1.2f)
                    lineTo(17.8f, 1.2f)
                    arcTo(5.8f, 5.8f, 0f, false, false, 17.8f, 12.8f)
                    lineTo(21.0f, 12.8f)
                    close()
                }
            }
            .build()
    }

    /** Clean file-browser List view icon. */
    val ViewList: ImageVector by lazy {
        ImageVector.Builder("ViewList", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(8.5f, 7.2f)
                    lineTo(19.5f, 7.2f)
                    moveTo(8.5f, 12.0f)
                    lineTo(19.5f, 12.0f)
                    moveTo(8.5f, 16.8f)
                    lineTo(19.5f, 16.8f)
                }
                listOf(7.2f, 12.0f, 16.8f).forEach { cy ->
                    path(fill = SolidColor(Color.White)) {
                        moveTo(5.7f, cy)
                        arcTo(1.15f, 1.15f, 0f, true, true, 3.4f, cy)
                        arcTo(1.15f, 1.15f, 0f, true, true, 5.7f, cy)
                        close()
                    }
                }
            }
            .build()
    }

    /** Clean file-browser Grid view icon. */
    val ViewGrid: ImageVector by lazy {
        ImageVector.Builder("ViewGrid", 24.dp, 24.dp, 24f, 24f)
            .apply {
                fun roundedSquare(x: Float, y: Float, s: Float, r: Float) {
                    path(
                        stroke = SolidColor(Color.White),
                        strokeLineWidth = 1.8f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    ) {
                        moveTo(x + r, y)
                        lineTo(x + s - r, y)
                        quadTo(x + s, y, x + s, y + r)
                        lineTo(x + s, y + s - r)
                        quadTo(x + s, y + s, x + s - r, y + s)
                        lineTo(x + r, y + s)
                        quadTo(x, y + s, x, y + s - r)
                        lineTo(x, y + r)
                        quadTo(x, y, x + r, y)
                        close()
                    }
                }
                roundedSquare(4.2f, 4.2f, 6.4f, 1.6f)
                roundedSquare(13.4f, 4.2f, 6.4f, 1.6f)
                roundedSquare(4.2f, 13.4f, 6.4f, 1.6f)
                roundedSquare(13.4f, 13.4f, 6.4f, 1.6f)
            }
            .build()
    }

    /** Minimal Blu-ray / ISO optical disc icon for file browser list & grid views. */
    val DiscIso: ImageVector by lazy {
        ImageVector.Builder("DiscIso", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.8f,
                ) {
                    moveTo(20.2f, 12f)
                    arcTo(8.2f, 8.2f, 0f, true, true, 3.8f, 12f)
                    arcTo(8.2f, 8.2f, 0f, true, true, 20.2f, 12f)
                    close()
                }
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.7f,
                ) {
                    moveTo(14.4f, 12f)
                    arcTo(2.4f, 2.4f, 0f, true, true, 9.6f, 12f)
                    arcTo(2.4f, 2.4f, 0f, true, true, 14.4f, 12f)
                    close()
                }
            }
            .build()
    }

    val Minus: ImageVector by lazy {
        ImageVector.Builder("Minus", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.2f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(6.5f, 12f)
                    lineTo(17.5f, 12f)
                }
            }
            .build()
    }

    val Plus: ImageVector by lazy {
        ImageVector.Builder("Plus", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.2f,
                    strokeLineCap = StrokeCap.Round,
                ) {
                    moveTo(6.5f, 12f)
                    lineTo(17.5f, 12f)
                    moveTo(12f, 6.5f)
                    lineTo(12f, 17.5f)
                }
            }
            .build()
    }

    val ChevronDown: ImageVector by lazy {
        ImageVector.Builder("ChevronDown", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(7.5f, 9.5f)
                    lineTo(12f, 14.2f)
                    lineTo(16.5f, 9.5f)
                }
            }
            .build()
    }

    val ChevronUp: ImageVector by lazy {
        ImageVector.Builder("ChevronUp", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 2.0f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(7.5f, 14.5f)
                    lineTo(12f, 9.8f)
                    lineTo(16.5f, 14.5f)
                }
            }
            .build()
    }

    /** Minimalist monochrome downward arrow icon for restrained download triggers. */
    val Download: ImageVector by lazy {
        ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.95f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(12f, 4.2f)
                    lineTo(12f, 15.2f)
                    moveTo(7.8f, 11.2f)
                    lineTo(12f, 15.4f)
                    lineTo(16.2f, 11.2f)
                    moveTo(5.6f, 19.0f)
                    lineTo(18.4f, 19.0f)
                }
            }
            .build()
    }

    /** Minimalist monochrome brand icon for the built-in zero-network Offline Cache source. */
    val BrandOffline: ImageVector by lazy {
        ImageVector.Builder("BrandOffline", 24.dp, 24.dp, 24f, 24f)
            .apply {
                // Crisp outer rounded tray/device dock
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.85f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(4.2f, 14.2f)
                    lineTo(4.2f, 17.2f)
                    quadTo(4.2f, 19.5f, 6.5f, 19.5f)
                    lineTo(17.5f, 19.5f)
                    quadTo(19.8f, 19.5f, 19.8f, 17.2f)
                    lineTo(19.8f, 14.2f)
                }
                // Centered downward cache arrow
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.95f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(12f, 4.2f)
                    lineTo(12f, 14.6f)
                    moveTo(8.1f, 10.8f)
                    lineTo(12f, 14.7f)
                    lineTo(15.9f, 10.8f)
                }
            }
            .build()
    }

    /** Restrained upward update arrow with subtle open base line for the 48dp spatial update orb. */
    val UpdateArrow: ImageVector by lazy {
        ImageVector.Builder("UpdateArrow", 24.dp, 24.dp, 24f, 24f)
            .apply {
                path(
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.9f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                ) {
                    moveTo(12f, 16.0f)
                    lineTo(12f, 5.8f)
                    moveTo(7.9f, 9.8f)
                    lineTo(12f, 5.7f)
                    lineTo(16.1f, 9.8f)
                    moveTo(6.2f, 19.0f)
                    lineTo(17.8f, 19.0f)
                }
            }
            .build()
    }

    /** Spatial 2×2 rounded media library grid glyph for summoning/collapsing Browse during playback. */
    val MediaLibrary: ImageVector by lazy {
        ImageVector.Builder("MediaLibrary", 24.dp, 24.dp, 24f, 24f)
            .apply {
                fun addRoundedTile(x: Float, y: Float, s: Float, r: Float) {
                    path(
                        stroke = SolidColor(Color.White),
                        strokeLineWidth = 1.8f,
                        strokeLineCap = StrokeCap.Round,
                        strokeLineJoin = StrokeJoin.Round,
                    ) {
                        moveTo(x + r, y)
                        lineTo(x + s - r, y)
                        quadTo(x + s, y, x + s, y + r)
                        lineTo(x + s, y + s - r)
                        quadTo(x + s, y + s, x + s - r, y + s)
                        lineTo(x + r, y + s)
                        quadTo(x, y + s, x, y + s - r)
                        lineTo(x, y + r)
                        quadTo(x, y, x + r, y)
                        close()
                    }
                }
                addRoundedTile(4.0f, 4.0f, 6.6f, 1.7f)
                addRoundedTile(13.4f, 4.0f, 6.6f, 1.7f)
                addRoundedTile(4.0f, 13.4f, 6.6f, 1.7f)
                addRoundedTile(13.4f, 13.4f, 6.6f, 1.7f)
            }
            .build()
    }
}

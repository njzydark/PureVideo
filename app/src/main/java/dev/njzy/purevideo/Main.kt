package dev.njzy.purevideo

import android.util.Log
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.defaultColorScheme
import com.pico.spatial.ui.foundation.dsl.DefaultWindowContainer
import com.pico.spatial.ui.foundation.dsl.Form
import com.pico.spatial.ui.foundation.dsl.Placement
import com.pico.spatial.ui.foundation.dsl.SpatialAppScope
import com.pico.spatial.ui.foundation.dsl.Stage
import com.pico.spatial.ui.foundation.dsl.WindowContainer
import com.pico.spatial.ui.foundation.dsl.WindowContainerSize
import com.pico.spatial.ui.foundation.dsl.WorldScale
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.resize.CaptionBarType
import com.pico.spatial.ui.platform.resize.ContainerResizeRestriction
import com.pico.spatial.ui.platform.resize.ContainerResizeType
import dev.njzy.purevideo.platform.CinemaWindowActivity
import dev.njzy.purevideo.plugin.scene.ensureBuiltinCinemaScenesRegistered
import dev.njzy.purevideo.ui.BROWSE_WINDOW_ID
import dev.njzy.purevideo.ui.BrowsePlacementPreference
import dev.njzy.purevideo.ui.CINEMA_DIM_STAGE_ID
import dev.njzy.purevideo.ui.CINEMA_WINDOW_ID
import dev.njzy.purevideo.ui.CinemaEnvironmentStage
import dev.njzy.purevideo.ui.CinemaWindowHub
import dev.njzy.purevideo.ui.CinemaWindowRoot
import dev.njzy.purevideo.ui.HomePage
import dev.njzy.purevideo.ui.PureVideoAppStore
import dev.njzy.purevideo.ui.computeTargetPlayerWindowSize
import dev.njzy.purevideo.ui.resolveBrowsePlacementOffsetDp

private val PureVideoObsidianScheme =
    defaultColorScheme(
        fillPrimary = Color(0xFF0E0F12),
        fillSecondary = Color(0xCC16171B),
        fillTertiary = Color(0x991E2025),
        fillLight = Color(0x1FFFFFFF),
        labelPrimaryLight = Color(0xF5FFFFFF),
        labelPrimary = Color(0xF5FFFFFF),
        labelSecondary = Color(0xA6FFFFFF),
        labelTertiary = Color(0x73FFFFFF),
        labelQuaternary = Color(0x4DFFFFFF),
        lightenHover = Color(0x1AFFFFFF),
        lightenPressed = Color(0x28FFFFFF),
        interaction = Color(0xFF72CEFF),
        dividerLine = Color(0x17FFFFFF),
    )

fun mainApp(scope: SpatialAppScope) =
    with(scope) {
        ensureBuiltinCinemaScenesRegistered()
        DefaultWindowContainer {
            PicoTheme(colorScheme = PureVideoObsidianScheme) { HomePage() }
        }
        // Merge dynamic size & cinema-relative placement onto the default Browse window ("PureVideo")
        WindowContainer(
            id = BROWSE_WINDOW_ID,
            form = Form.Planar,
            properties = {
                val lib = PureVideoAppStore.peekLibrary()
                if (lib != null) {
                    defaultSize = WindowContainerSize(lib.browseWidthDp.dp, lib.browseHeightDp.dp, 0.dp)
                }
                resizeType = ContainerResizeType.ContentSize
                defaultResizeRestriction = ContainerResizeRestriction.NonUniformResizable
                enableMaterialBackground = !(lib?.isPortalStageTransparent ?: false)
                defaultCaptionBarType = CaptionBarType.Default
                worldScale = WorldScale.Dynamic
                placement = {
                    val cinemaProxy = containers.firstOrNull { it.id == CINEMA_WINDOW_ID }
                    val forceCentered = CinemaWindowHub.preferCenteredBrowse
                    val pref = CinemaWindowHub.browsePlacement
                    val sourceKind = lib?.s?.kind
                    val hasLeftRail = lib?.activeSourceHasLeftRail == true
                    val offsetDp = resolveBrowsePlacementOffsetDp(pref, sourceKind, hasLeftRail)
                    val chosen =
                        if (forceCentered || cinemaProxy == null) {
                            Placement.none()
                        } else {
                            when (pref) {
                                BrowsePlacementPreference.RIGHT -> Placement.right(cinemaProxy, offset = offsetDp.dp)
                                BrowsePlacementPreference.LEFT -> Placement.left(cinemaProxy, offset = offsetDp.dp)
                                BrowsePlacementPreference.BOTTOM -> Placement.bottom(cinemaProxy, offset = offsetDp.dp)
                                BrowsePlacementPreference.TOP -> Placement.top(cinemaProxy, offset = offsetDp.dp)
                                BrowsePlacementPreference.NONE -> Placement.none()
                            }
                        }
                    Log.i(
                        "PureVideoMultiWin",
                        "Browse placement evaluated: forceCentered=$forceCentered pref=$pref sourceKind=$sourceKind offsetDp=$offsetDp cinemaProxy=${cinemaProxy?.id}:${cinemaProxy?.tag} containers=${containers.map { "${it.id}:${it.tag}" }}",
                    )
                    chosen
                }
            },
        ) {
            PicoTheme(colorScheme = PureVideoObsidianScheme) { HomePage() }
        }
        WindowContainer(
            id = CINEMA_WINDOW_ID,
            form = Form.Planar,
            properties = {
                val lib = PureVideoAppStore.peekLibrary()
                val targetSize =
                    computeTargetPlayerWindowSize(
                        preferredWidthDp = lib?.screenWidthDp ?: 1600,
                        videoAspect = lib?.playerVideoAspect ?: (16f / 9f),
                        glowMarginDp = lib?.playerGlowMarginDp ?: 0f,
                    )
                defaultSize = WindowContainerSize(targetSize.widthDp.dp, targetSize.heightDp.dp, 0.dp)
                resizeType = ContainerResizeType.ContentSize
                defaultResizeRestriction = ContainerResizeRestriction.UniformResizable
                enableMaterialBackground = false
                defaultCaptionBarType = CaptionBarType.Default
                worldScale = WorldScale.Dynamic
                targetActivity = CinemaWindowActivity::class.java
                placement = { Placement.none() }
            },
        ) {
            PicoTheme(colorScheme = PureVideoObsidianScheme) { CinemaWindowRoot() }
        }
        Stage(
            id = CINEMA_DIM_STAGE_ID,
            upperLimbRenderMode = UpperLimbRenderMode.Visible,
        ) {
            PicoTheme(colorScheme = PureVideoObsidianScheme) { CinemaEnvironmentStage() }
        }
    }

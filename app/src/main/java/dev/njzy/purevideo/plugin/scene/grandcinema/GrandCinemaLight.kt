package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.SCENE_LIGHT_DEFAULT_ZONES
import dev.njzy.purevideo.core.scene.SceneEdgeLightBand
import dev.njzy.purevideo.core.scene.SceneLightFieldEngine
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb

/**
 * Thin facade over the PureVideo host `scene_light_field` capability ([SceneLightFieldEngine]):
 * preserves 100% source compatibility for `builtin.grand_cinema` and its unit tests with zero
 * duplicated optical math.
 */
internal const val ROOM_ZONES = SCENE_LIGHT_DEFAULT_ZONES

internal typealias GrandCinemaRoomLight = SceneEdgeLightBand

internal fun srgbChannelToLinear(c: Float): Float = SceneLightFieldEngine.srgbChannelToLinear(c)

internal fun sideWallBounce(light: GrandCinemaRoomLight, rightSide: Boolean): Rgb =
    SceneLightFieldEngine.sideWallBounce(light, rightSide)

internal fun diffuseHorizontalZones(zones: List<Rgb>): List<Rgb> =
    SceneLightFieldEngine.diffuseZones(zones)

internal fun broadSurfaceBounce(zones: List<Rgb>): Rgb =
    SceneLightFieldEngine.broadSurfaceBounce(zones)

internal fun roomLight(field: AmbientField): GrandCinemaRoomLight =
    SceneLightFieldEngine.sampleEdgeLightBand(field, zones = ROOM_ZONES)

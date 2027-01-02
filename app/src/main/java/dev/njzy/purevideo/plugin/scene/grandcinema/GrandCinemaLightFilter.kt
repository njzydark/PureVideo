package dev.njzy.purevideo.plugin.scene.grandcinema

import dev.njzy.purevideo.core.scene.SceneLightFieldFilter
import dev.njzy.purevideo.ui.AmbientField

/**
 * Thin facade delegating 100% to the PureVideo host `scene_light_field` temporal filter
 * ([SceneLightFieldFilter]), ensuring zero duplicated logic between `builtin.grand_cinema`
 * and external `.pvscene.zip` / future environmental scenes.
 */
internal class GrandCinemaLightFilter(
    seen: AmbientField,
    aiStereo: Boolean,
) {
    companion object {
        val idle: GrandCinemaRoomLight = SceneLightFieldFilter.defaultIdle
    }

    private val delegate =
        SceneLightFieldFilter(
            seen = seen,
            zones = ROOM_ZONES,
            aiStereo = aiStereo,
        )

    fun update(field: AmbientField, nowMs: Long, playing: Boolean): GrandCinemaRoomLight? =
        delegate.update(field, nowMs, playing)
}

package dev.njzy.purevideo.plugin.scene

import dev.njzy.purevideo.core.scene.CinemaSceneRegistry
import dev.njzy.purevideo.core.scene.SCENE_ID_GRAND_CINEMA
import dev.njzy.purevideo.plugin.scene.grandcinema.GrandCinemaScenePlugin

/**
 * Explicit bootstrap guaranteeing all built-in scene plugins are registered into
 * [CinemaSceneRegistry.default] even under aggressive R8 shrinking, alongside standard
 * `META-INF/services` SPI discovery.
 */
fun ensureBuiltinCinemaScenesRegistered(registry: CinemaSceneRegistry = CinemaSceneRegistry.default) {
    if (registry.find(SCENE_ID_GRAND_CINEMA) == null) {
        registry.register(GrandCinemaScenePlugin())
    }
}

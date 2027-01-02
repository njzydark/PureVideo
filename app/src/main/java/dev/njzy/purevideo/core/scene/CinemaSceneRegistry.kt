package dev.njzy.purevideo.core.scene

import java.util.ServiceLoader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe registry for all spatial cinema scenes (built-in plugins + M3 `.pvscene.zip`
 * external theaters). Resolves legacy aliases and falls back gracefully when a persisted scene ID
 * has been uninstalled or is incompatible with the active surface mode.
 */
class CinemaSceneRegistry(
    initialPlugins: List<CinemaScenePlugin> = coreBackdropPlugins(),
) {
    private val plugins = ConcurrentHashMap<String, CinemaScenePlugin>()
    private val revisionCounter = AtomicLong(0L)
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    val revision: Long
        get() = revisionCounter.get()

    init {
        initialPlugins.forEach { register(it) }
    }

    fun addChangeListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    private fun notifyChanged() {
        revisionCounter.incrementAndGet()
        listeners.forEach { runCatching { it() } }
    }

    fun register(plugin: CinemaScenePlugin) {
        val canonicalId = normalizeSceneId(plugin.id)
        plugins[canonicalId] = plugin
        notifyChanged()
    }

    fun unregister(sceneId: String): Boolean {
        val canonicalId = normalizeSceneId(sceneId)
        if (canonicalId == SCENE_ID_PASSTHROUGH) return false
        val removed = plugins.remove(canonicalId) != null
        if (removed) notifyChanged()
        return removed
    }

    fun find(sceneId: String?): CinemaScenePlugin? {
        if (sceneId.isNullOrBlank()) return null
        return plugins[normalizeSceneId(sceneId)]
    }

    fun all(): List<CinemaScenePlugin> =
        plugins.values.sortedWith(compareBy<CinemaScenePlugin> { it.metadata.sortOrder }.thenBy { it.id })

    fun listForSurface(nativeSurface: Boolean): List<CinemaScenePlugin> =
        all().filter { !nativeSurface || it.metadata.supportsNativeSurface }

    /**
     * Resolves [sceneId] against registered plugins:
     * - Unknown / uninstalled ID -> gracefully falls back to `builtin.passthrough`.
     * - Known scene that cannot run on `nativeSurface = true` (e.g. Stage-owning theater on
     *   2D `SurfaceView` fallback) -> falls back to `builtin.pure_black` when its backdrop is
     *   `PURE_BLACK_SEAL`, otherwise `builtin.passthrough`.
     */
    fun resolveOrFallback(
        sceneId: String?,
        nativeSurface: Boolean = false,
    ): CinemaScenePlugin {
        val passthrough = plugins[SCENE_ID_PASSTHROUGH] ?: PassthroughScenePlugin
        val normalized = normalizeSceneId(sceneId)
        val found = plugins[normalized] ?: return passthrough
        if (nativeSurface && !found.metadata.supportsNativeSurface) {
            return if (found.metadata.stageBackdrop == SceneStageBackdrop.PURE_BLACK_SEAL) {
                plugins[SCENE_ID_PURE_BLACK] ?: PureBlackScenePlugin
            } else {
                passthrough
            }
        }
        return found
    }

    companion object {
        fun coreBackdropPlugins(): List<CinemaScenePlugin> =
            listOf(
                PassthroughScenePlugin,
                DimmedScenePlugin,
                PureBlackScenePlugin,
            )

        /**
         * Process-wide default registry populated by core backdrops and SPI-discovered built-in
         * scene plugins (`META-INF/services/dev.njzy.purevideo.core.scene.CinemaScenePlugin`),
         * keeping `core/scene` completely decoupled from any specific theater plugin.
         */
        val default: CinemaSceneRegistry =
            CinemaSceneRegistry(coreBackdropPlugins()).apply {
                runCatching {
                    val cl = CinemaScenePlugin::class.java.classLoader
                    ServiceLoader.load(CinemaScenePlugin::class.java, cl).forEach { plugin ->
                        register(plugin)
                    }
                }
            }
    }
}

package dev.njzy.purevideo.core.scene.external

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import java.util.LinkedHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PRELOAD_TAG = "PureVideoScenePreload"
private const val MAX_PRELOADED_SCENES = 2

/**
 * Bounded background `.glb` / `.usdz` preloader supporting `SceneDirectorEngine`'s `T - 15s`
 * silent preload trigger:
 * - Loads models asynchronously via PICO Spatial SDK `Entity.loadSuspend(...)` without blocking
 *   playback or the Main Thread.
 * - Keeps preloaded root entities disabled (`enabled = false`) off-scene until consumed by
 *   [GlbStageScenePresenter.mountScenery], yielding 0 ms cutovers when a director cue fires.
 * - Strictly destroys evicted or stale entities on `Dispatchers.Main` so GPU buffers never leak.
 */
object SceneModelPreloadCache {
    private data class CachedEntry(
        val sceneId: String,
        val cacheKey: String,
        val entity: Entity,
    )

    private val lock = Any()
    private val cache = LinkedHashMap<String, CachedEntry>(4, 0.75f, true)
    private val inFlight = LinkedHashMap<String, CompletableDeferred<Entity?>>()

    suspend fun preload(sceneId: String, source: GlbModelSource): Boolean {
        val key = source.cacheKey
        val existing =
            synchronized(lock) {
                val cached = cache[sceneId]
                if (cached != null && cached.cacheKey == key && runCatching { cached.entity.valid }.getOrDefault(false)) {
                    return true
                }
                inFlight[key]
            }
        if (existing != null) {
            return existing.await() != null
        }

        val deferred = CompletableDeferred<Entity?>()
        val shouldLoad =
            synchronized(lock) {
                val raced = inFlight[key]
                if (raced != null) {
                    false
                } else {
                    inFlight[key] = deferred
                    true
                }
            }
        if (!shouldLoad) {
            return synchronized(lock) { inFlight[key] }?.await() != null
        }

        var loaded: Entity? = null
        try {
            loaded = loadEntityFromSource(source)
            withContext(Dispatchers.Main) {
                loaded.enabled = false
            }
            var evicted: CachedEntry? = null
            var replaced: CachedEntry? = null
            synchronized(lock) {
                replaced = cache.put(sceneId, CachedEntry(sceneId, key, loaded))
                if (cache.size > MAX_PRELOADED_SCENES) {
                    val oldestKey = cache.entries.firstOrNull { it.key != sceneId }?.key
                    if (oldestKey != null) {
                        evicted = cache.remove(oldestKey)
                    }
                }
                inFlight.remove(key)
            }
            destroyOffScene(replaced?.entity)
            destroyOffScene(evicted?.entity)
            deferred.complete(loaded)
            Log.i(PRELOAD_TAG, "Preloaded scene=$sceneId source=$key")
            return true
        } catch (cancel: CancellationException) {
            synchronized(lock) { inFlight.remove(key) }
            deferred.cancel(cancel)
            destroyOffScene(loaded)
            throw cancel
        } catch (err: Exception) {
            synchronized(lock) { inFlight.remove(key) }
            Log.w(PRELOAD_TAG, "Preload failed for scene=$sceneId source=$key", err)
            deferred.complete(null)
            destroyOffScene(loaded)
            return false
        }
    }

    suspend fun takeOrLoad(sceneId: String, source: GlbModelSource): Entity {
        val key = source.cacheKey
        val cached =
            synchronized(lock) {
                val entry = cache.remove(sceneId)
                if (entry != null && entry.cacheKey == key) entry.entity else {
                    if (entry != null) {
                        // Destroy stale cached entity asynchronously below
                        entry.entity to true
                    } else null
                }
            }
        if (cached is Entity) {
            val stillValid =
                withContext(Dispatchers.Main) {
                    runCatching { cached.valid && cached.getParent() == null }.getOrDefault(false)
                }
            if (stillValid) {
                Log.i(PRELOAD_TAG, "Preload HIT for scene=$sceneId")
                return cached
            }
            destroyOffScene(cached)
        } else if (cached is Pair<*, *>) {
            destroyOffScene(cached.first as? Entity)
        }

        val pending = synchronized(lock) { inFlight[key] }
        if (pending != null) {
            pending.await()
            val afterWait =
                synchronized(lock) {
                    val entry = cache.remove(sceneId)
                    if (entry != null && entry.cacheKey == key) entry.entity else null
                }
            if (afterWait != null) {
                val stillValid =
                    withContext(Dispatchers.Main) {
                        runCatching { afterWait.valid && afterWait.getParent() == null }.getOrDefault(false)
                    }
                if (stillValid) {
                    Log.i(PRELOAD_TAG, "Preload in-flight HIT for scene=$sceneId")
                    return afterWait
                }
                destroyOffScene(afterWait)
            }
        }
        return loadEntityFromSource(source)
    }

    fun hasPreloaded(sceneId: String): Boolean = synchronized(lock) { cache.containsKey(sceneId) }

    fun evict(sceneId: String) {
        val removed = synchronized(lock) { cache.remove(sceneId) } ?: return
        runCatching {
            if (removed.entity.valid && removed.entity.getParent() == null) {
                removed.entity.destroy()
            }
        }
    }

    suspend fun clearAll() {
        val all =
            synchronized(lock) {
                val list = cache.values.map { it.entity }
                cache.clear()
                list
            }
        if (all.isEmpty()) return
        withContext(Dispatchers.Main) {
            all.forEach { entity ->
                runCatching { if (entity.valid && entity.getParent() == null) entity.destroy() }
            }
        }
    }

    private suspend fun loadEntityFromSource(source: GlbModelSource): Entity =
        when (source) {
            is GlbModelSource.Asset -> Entity.loadSuspend(source.assetUri)
            is GlbModelSource.DiskFile -> Entity.loadSuspend(source.file)
        }

    private suspend fun destroyOffScene(entity: Entity?) {
        if (entity == null) return
        runCatching {
            withContext(Dispatchers.Main) {
                if (entity.valid && entity.getParent() == null) {
                    entity.destroy()
                }
            }
        }
    }
}

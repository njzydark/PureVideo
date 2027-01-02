package dev.njzy.purevideo.core.scene.external

import android.os.SystemClock
import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EnvironmentLightingSettingsComponent
import com.pico.spatial.core.ecs.ModelComponent
import com.pico.spatial.core.ecs.PointLightComponent
import com.pico.spatial.core.ecs.TransformComponent
import com.pico.spatial.core.ecs.resource.Material
import com.pico.spatial.core.ecs.resource.PhysicallyBasedMaterial
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import dev.njzy.purevideo.core.scene.SCENE_LIGHT_LOOP_INTERVAL_MS
import dev.njzy.purevideo.core.scene.SceneEdgeLightBand
import dev.njzy.purevideo.core.scene.SceneLightFieldFilter
import dev.njzy.purevideo.core.scene.SceneStageBackdrop
import dev.njzy.purevideo.core.scene.StageScenePresenter
import dev.njzy.purevideo.core.scene.StageScreenPlacement
import dev.njzy.purevideo.ui.AmbientField
import dev.njzy.purevideo.ui.Rgb
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

private const val GLB_PRESENTER_TAG = "PureVideoGlbScene"

/**
 * Runtime lighting override injected by `SceneDirectorEngine` when a cue modifies lighting gain
 * or color tint without changing the underlying 3D hall.
 */
data class SceneLightingRuntimeOverride(
    val gainMultiplier: Float = 1f,
    val tintHex: String = "",
)

/**
 * Pure JVM zone color resolver mapping multi-zone top/bottom [SceneEdgeLightBand] onto semantic
 * architectural light zones (`left`, `center`, `right`, `top`, `bottom`, `all`, `floor_0..N`,
 * `ceiling_0..N`, `left_top`, `right_top`, `left_bottom`, `right_bottom`).
 */
internal fun resolveRoomLightZoneColor(light: SceneEdgeLightBand, zone: String): Rgb {
    fun avg(list: List<Rgb>): Rgb {
        if (list.isEmpty()) return Rgb()
        var r = 0f
        var g = 0f
        var b = 0f
        for (c in list) {
            r += c.r
            g += c.g
            b += c.b
        }
        val inv = 1f / list.size
        return Rgb(r * inv, g * inv, b * inv)
    }
    val top = light.ceiling
    val bot = light.floor
    if (top.isEmpty() || bot.isEmpty()) return Rgb()
    val norm = zone.trim().lowercase(Locale.US)
    if (norm.startsWith("floor_")) {
        val idx = norm.removePrefix("floor_").toIntOrNull()
        if (idx != null && idx in bot.indices) return bot[idx]
    }
    if (norm.startsWith("ceiling_")) {
        val idx = norm.removePrefix("ceiling_").toIntOrNull()
        if (idx != null && idx in top.indices) return top[idx]
    }
    val n = minOf(top.size, bot.size)
    val third = (n / 3).coerceAtLeast(1)
    return when (norm) {
        "left" -> avg(top.take(third) + bot.take(third))
        "right" -> avg(top.takeLast(third) + bot.takeLast(third))
        "center", "mid", "middle" -> avg(top.subList(third, (n - third).coerceAtLeast(third)) + bot.subList(third, (n - third).coerceAtLeast(third)))
        "top", "ceiling" -> avg(top)
        "bottom", "floor" -> avg(bot)
        "left_top" -> avg(top.take(third))
        "right_top" -> avg(top.takeLast(third))
        "left_bottom" -> avg(bot.take(third))
        "right_bottom" -> avg(bot.takeLast(third))
        else -> avg(top + bot)
    }
}

private fun Rgb.multiply(other: Rgb): Rgb = Rgb(r * other.r, g * other.g, b * other.b)

private fun Rgb.scale(s: Float): Rgb = Rgb((r * s).coerceAtLeast(0f), (g * s).coerceAtLeast(0f), (b * s).coerceAtLeast(0f))

/**
 * Generic 3D `.glb` / `.usdz` [StageScenePresenter] powering BOTH external `.pvscene.zip` halls
 * and PureVideo's built-in architectural Grand Cinema (`builtin.grand_cinema`).
 *
 * - Asynchronously loads `.glb` via [SceneModelPreloadCache] (`Entity.loadSuspend`) off the UI path.
 * - Mounts real 3D [PointLightComponent] emitters at manifest coordinates and binds named glTF
 *   nodes' [PhysicallyBasedMaterial.setEmissiveColor] / [UnlitMaterial.setBaseColor].
 * - Drives zero-lag 60 Hz dynamic reflections from `AmbientField` + `SceneLightFieldFilter`
 *   (`scene_light_field` host capability), with graceful static architectural lighting and optional
 *   fallback presenter on extreme failure.
 */
class GlbStageScenePresenter(
    private val manifest: SceneManifest,
    private val modelSource: GlbModelSource,
    private val fallbackPresenterFactory: (() -> StageScenePresenter)? = null,
    private val lightingOverrideProvider: () -> SceneLightingRuntimeOverride? = { null },
) : StageScenePresenter {
    private data class BoundPointLight(
        val spec: ScenePointLightSpec,
        val entity: Entity,
        val component: PointLightComponent,
        val dynamicTint: Rgb,
        val staticTint: Rgb,
    )

    private data class BoundEmissive(
        val spec: SceneEmissiveBindingSpec,
        val materials: List<Material>,
        val dynamicTint: Rgb,
        val staticTint: Rgb,
    )

    private class MountedRig(
        val modelRoot: Entity,
        val pointLights: List<BoundPointLight>,
        val emissives: List<BoundEmissive>,
    )

    @Volatile private var activeRig: MountedRig? = null
    @Volatile private var activeFallback: StageScenePresenter? = null
    @Volatile private var visibilityAlpha: Float = 1f
    @Volatile private var opaqueBackdropSealed: Boolean = true
    @Volatile private var mountedDynamicMode: Boolean = false
    @Volatile private var lastDynamicLight: SceneEdgeLightBand = SceneLightFieldFilter.defaultIdle

    private fun isOpaqueShellVisible(alpha: Float = visibilityAlpha, sealed: Boolean = opaqueBackdropSealed): Boolean {
        val requiresSeal = manifest.resolveStageBackdrop() == SceneStageBackdrop.PURE_BLACK_SEAL
        return alpha > 0.005f && (!requiresSeal || sealed)
    }

    override fun computePlacement(params: Map<String, String>, videoAspect: Float): StageScreenPlacement {
        val seat = manifest.resolveSeat(params)
        return manifest.screen.computePlacement(seat, videoAspect)
    }

    override suspend fun mountScenery(
        sceneryParent: Entity,
        placement: StageScreenPlacement,
        params: Map<String, String>,
        dynamicLighting: Boolean,
    ): AutoCloseable {
        return try {
            mountGlbRig(sceneryParent, placement, dynamicLighting)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (err: Exception) {
            val fallbackFactory = fallbackPresenterFactory
            if (fallbackFactory == null) throw err
            Log.w(GLB_PRESENTER_TAG, "GLB mount failed for ${manifest.id}; engaging procedural fallback", err)
            val fallback = fallbackFactory()
            fallback.setSceneryVisibilityAlpha(visibilityAlpha, opaqueBackdropSealed)
            activeFallback = fallback
            val fbHandle = fallback.mountScenery(sceneryParent, placement, params, dynamicLighting)
            AutoCloseable {
                if (activeFallback === fallback) activeFallback = null
                runCatching { fbHandle.close() }
                runCatching { fallback.closeScenery() }
            }
        }
    }

    private suspend fun mountGlbRig(
        sceneryParent: Entity,
        placement: StageScreenPlacement,
        dynamicLighting: Boolean,
    ): AutoCloseable {
        val loadedRoot = SceneModelPreloadCache.takeOrLoad(manifest.id, modelSource)
        val rig =
            withContext(Dispatchers.Main) {
                try {
                    // StageVideoBridge places sceneryParent at (0, -floorY, -screenZ) for legacy
                    // GrandCinemaSurfaces compatibility; canceling that offset puts hallRoot at
                    // canonical (0, 0, 0) in pivot space (screen center-bottom floor datum, z = 0).
                    val hallRoot = Entity()
                    hallRoot.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(placement.screenX, placement.floorY, placement.screenZ))
                    check(sceneryParent.addChild(hallRoot)) { "Cannot attach GLB hallRoot to sceneryParent" }

                    loadedRoot.enabled = isOpaqueShellVisible()
                    loadedRoot.components[TransformComponent::class.java]
                        ?.setPosition(Vector3(0f, 0f, 0f))
                    // Suppress external passthrough room IBL (e.g. sunlit living room in StageStyle.Mixed)
                    // so PBR theater architecture is lit authentically by cinema PointLights & emissive bounce.
                    val iblScale = manifest.lighting.environmentIblScale.coerceIn(0f, 1f)
                    runCatching {
                        hallRoot.components.set(
                            EnvironmentLightingSettingsComponent::class.java,
                            EnvironmentLightingSettingsComponent(iblScale),
                        )
                        applyEnvironmentIblScaleToSubtree(loadedRoot, iblScale)
                    }
                    check(hallRoot.addChild(loadedRoot)) { "Cannot attach GLB root to hallRoot" }

                    val pointLights = ArrayList<BoundPointLight>(manifest.lighting.pointLights.size)
                    for (plSpec in manifest.lighting.pointLights) {
                        val lightEntity = Entity()
                        val staticTint = parseHexRgb(plSpec.staticTintHex, parseHexRgb(manifest.lighting.staticTintHex))
                        val dynamicTint = parseHexRgb(plSpec.tintHex, Rgb(1f, 1f, 1f))
                        val lightComp =
                            PointLightComponent(
                                Color4(staticTint.r, staticTint.g, staticTint.b, 1f),
                                plSpec.staticIntensity * manifest.lighting.gain,
                                plSpec.attenuationRadius,
                            )
                        lightEntity.components[TransformComponent::class.java]
                            ?.setPosition(Vector3(plSpec.x, plSpec.y, plSpec.z))
                        lightEntity.components.set(PointLightComponent::class.java, lightComp)
                        check(hallRoot.addChild(lightEntity)) { "Cannot attach PointLight ${plSpec.id}" }
                        pointLights +=
                            BoundPointLight(
                                spec = plSpec,
                                entity = lightEntity,
                                component = lightComp,
                                dynamicTint = dynamicTint,
                                staticTint = staticTint,
                            )
                    }

                    val nodesByName = collectEntitiesByName(loadedRoot)
                    val emissives = ArrayList<BoundEmissive>(manifest.lighting.emissiveBindings.size)
                    for (bind in manifest.lighting.emissiveBindings) {
                        val targetEntity =
                            runCatching { loadedRoot.findEntity(bind.nodeName) }.getOrNull()
                                ?: nodesByName[bind.nodeName]
                        if (targetEntity == null) {
                            Log.w(GLB_PRESENTER_TAG, "Binding node '${bind.nodeName}' not found in ${manifest.id}")
                            continue
                        }
                        val mats = collectMaterialsFromSubtree(targetEntity, bind.materialSlot)
                        if (mats.isEmpty()) {
                            Log.w(GLB_PRESENTER_TAG, "Binding node '${bind.nodeName}' has no materials in ${manifest.id}")
                            continue
                        }
                        emissives +=
                            BoundEmissive(
                                spec = bind,
                                materials = mats,
                                dynamicTint = parseHexRgb(bind.tintHex, Rgb(1f, 1f, 1f)),
                                staticTint = parseHexRgb(bind.staticTintHex, parseHexRgb(manifest.lighting.staticTintHex)),
                            )
                    }

                    val built = MountedRig(loadedRoot, pointLights, emissives)
                    mountedDynamicMode = dynamicLighting && manifest.lighting.supportsDynamic
                    lastDynamicLight = SceneLightFieldFilter.defaultIdle
                    if (mountedDynamicMode) {
                        applyDynamicLightOnMain(built, lastDynamicLight)
                    } else {
                        applyStaticLightOnMain(built)
                    }
                    Log.i(
                        GLB_PRESENTER_TAG,
                        "Mounted GLB hall=${manifest.id} pointLights=${pointLights.size} emissiveBindings=${emissives.size}/${manifest.lighting.emissiveBindings.size} dynamic=$dynamicLighting",
                    )
                    built
                } catch (err: Exception) {
                    runCatching { if (loadedRoot.valid) loadedRoot.destroy() }
                    throw err
                }
            }

        activeRig = rig
        activeFallback = null
        return AutoCloseable {
            if (activeRig === rig) activeRig = null
            // Note: StageVideoBridge destroys sceneryParent BEFORE invoking close(), so entities are
            // already torn down cleanly; defensively destroy if still detached/valid.
            runCatching {
                rig.pointLights.forEach { if (it.entity.valid && it.entity.getParent() == null) it.entity.destroy() }
                if (rig.modelRoot.valid && rig.modelRoot.getParent() == null) rig.modelRoot.destroy()
            }
        }
    }

    override fun onScreenWidthChanged(screenWidthMeters: Float) {
        activeFallback?.onScreenWidthChanged(screenWidthMeters)
    }

    override fun setSceneryVisibilityAlpha(alpha: Float, opaqueBackdropSealed: Boolean) {
        val clamped = if (alpha.isFinite()) alpha.coerceIn(0f, 1f) else 1f
        val changed =
            kotlin.math.abs(clamped - visibilityAlpha) > 1e-4f ||
                opaqueBackdropSealed != this.opaqueBackdropSealed
        visibilityAlpha = clamped
        this.opaqueBackdropSealed = opaqueBackdropSealed
        activeFallback?.setSceneryVisibilityAlpha(clamped, opaqueBackdropSealed)
        val rig = activeRig
        if (rig != null && changed) {
            runCatching {
                if (rig.modelRoot.valid) {
                    rig.modelRoot.enabled = isOpaqueShellVisible(clamped, opaqueBackdropSealed)
                }
                if (mountedDynamicMode) {
                    applyDynamicLightOnMain(rig, lastDynamicLight)
                } else {
                    applyStaticLightOnMain(rig)
                }
            }
        }
    }

    override suspend fun runDynamicLightingLoop(
        ambientFieldProvider: () -> AmbientField,
        isPlayingProvider: () -> Boolean,
        aiStereoActive: Boolean,
        videoSessionKey: Any,
    ) {
        val fb = activeFallback
        if (fb != null) {
            fb.runDynamicLightingLoop(ambientFieldProvider, isPlayingProvider, aiStereoActive, videoSessionKey)
            return
        }
        if (!manifest.lighting.supportsDynamic) return
        val filter = SceneLightFieldFilter(ambientFieldProvider(), aiStereo = aiStereoActive)
        var lastOverride: SceneLightingRuntimeOverride? = lightingOverrideProvider()
        var lastLight = filter.idle
        lastDynamicLight = lastLight
        activeRig?.let { rig ->
            withContext(Dispatchers.Main) { applyDynamicLightOnMain(rig, lastLight) }
        }
        while (currentCoroutineContext().isActive) {
            val next =
                filter.update(
                    field = ambientFieldProvider(),
                    nowMs = SystemClock.elapsedRealtime(),
                    playing = isPlayingProvider(),
                )
            val overrideNow = lightingOverrideProvider()
            val overrideChanged = overrideNow != lastOverride
            if (next != null || overrideChanged) {
                if (next != null) {
                    lastLight = next
                    lastDynamicLight = next
                }
                lastOverride = overrideNow
                val rig = activeRig
                if (rig != null) {
                    withContext(Dispatchers.Main) {
                        if (activeRig === rig) {
                            applyDynamicLightOnMain(rig, lastLight)
                        }
                    }
                }
            }
            delay(SCENE_LIGHT_LOOP_INTERVAL_MS)
        }
    }

    override fun closeScenery() {
        activeRig = null
        activeFallback?.closeScenery()
        activeFallback = null
    }

    private fun effectiveLightingScaleAndTint(): Pair<Float, Rgb> {
        val override = lightingOverrideProvider()
        val gain = (manifest.lighting.gain * (override?.gainMultiplier ?: 1f)).coerceIn(0.1f, 5f)
        val tint =
            if (!override?.tintHex.isNullOrBlank()) parseHexRgb(override?.tintHex, Rgb(1f, 1f, 1f))
            else Rgb(1f, 1f, 1f)
        return gain to tint
    }

    private fun applyStaticLightOnMain(rig: MountedRig) {
        val visible = isOpaqueShellVisible()
        val alpha = if (visible) visibilityAlpha else 0f
        val (rawGain, overrideTint) = effectiveLightingScaleAndTint()
        val gain = rawGain * alpha
        if (rig.modelRoot.valid) {
            rig.modelRoot.enabled = visible
        }
        for (pl in rig.pointLights) {
            if (!pl.entity.valid) continue
            val c = pl.staticTint.multiply(overrideTint)
            runCatching {
                pl.component.color = Color4(c.r.coerceIn(0f, 1f), c.g.coerceIn(0f, 1f), c.b.coerceIn(0f, 1f), 1f)
                pl.component.intensity = (pl.spec.staticIntensity * gain).coerceAtLeast(0f)
            }
        }
        for (em in rig.emissives) {
            val c = em.staticTint.multiply(overrideTint).scale(em.spec.staticWeight * gain)
            applyColorToMaterials(em.materials, c)
        }
    }

    private fun applyDynamicLightOnMain(rig: MountedRig, roomLight: SceneEdgeLightBand) {
        val visible = isOpaqueShellVisible()
        val alpha = if (visible) visibilityAlpha else 0f
        val (rawGain, overrideTint) = effectiveLightingScaleAndTint()
        val gain = rawGain * alpha
        if (rig.modelRoot.valid) {
            rig.modelRoot.enabled = visible
        }
        for (pl in rig.pointLights) {
            if (!pl.entity.valid) continue
            if (pl.spec.zone.equals("accent", ignoreCase = true)) {
                val c = pl.staticTint.multiply(overrideTint)
                runCatching {
                    pl.component.color = Color4(c.r.coerceIn(0f, 1f), c.g.coerceIn(0f, 1f), c.b.coerceIn(0f, 1f), 1f)
                    pl.component.intensity = (pl.spec.staticIntensity * gain).coerceAtLeast(0f)
                }
                continue
            }
            val sampled = resolveRoomLightZoneColor(roomLight, pl.spec.zone)
            val tinted = sampled.multiply(pl.dynamicTint).multiply(overrideTint)
            // Keep a gentle architectural ambient floor (14% of static) so walls never vanish into flat black
            val floorRgb = pl.staticTint.multiply(overrideTint).scale(0.14f)
            val combined = Rgb(tinted.r + floorRgb.r, tinted.g + floorRgb.g, tinted.b + floorRgb.b)
            val peak = maxOf(combined.r, combined.g, combined.b)
            val (normColor, intensity) =
                if (peak > 1e-4f) {
                    val norm = Color4(
                        (combined.r / peak).coerceIn(0f, 1f),
                        (combined.g / peak).coerceIn(0f, 1f),
                        (combined.b / peak).coerceIn(0f, 1f),
                        1f,
                    )
                    // SceneLightFieldEngine.bounceLinear() peaks around ~0.62; normalize so bright highlights drive full spec intensity
                    val energy = (maxOf(tinted.r, tinted.g, tinted.b) / 0.60f).coerceIn(0f, 1.45f)
                    val outIntensity = (pl.spec.intensity * energy + pl.spec.staticIntensity * 0.14f) * gain
                    norm to outIntensity
                } else {
                    Color4(pl.staticTint.r, pl.staticTint.g, pl.staticTint.b, 1f) to
                        (pl.spec.staticIntensity * 0.14f * gain)
                }
            runCatching {
                pl.component.color = normColor
                pl.component.intensity = intensity.coerceAtLeast(0f)
            }
        }

        for (em in rig.emissives) {
            val outRgb =
                if (em.spec.staticOnly || em.spec.zone.equals("accent", ignoreCase = true)) {
                    em.staticTint.multiply(overrideTint).scale(em.spec.staticWeight * gain)
                } else {
                    val sampled = resolveRoomLightZoneColor(roomLight, em.spec.zone)
                    val dyn = sampled.multiply(em.dynamicTint).multiply(overrideTint).scale(em.spec.weight * gain)
                    val floor = em.staticTint.multiply(overrideTint).scale(em.spec.staticWeight * 0.22f * gain)
                    Rgb(dyn.r + floor.r, dyn.g + floor.g, dyn.b + floor.b)
                }
            applyColorToMaterials(em.materials, outRgb)
        }
    }

    private fun applyColorToMaterials(materials: List<Material>, rgb: Rgb) {
        val c4 =
            Color4(
                rgb.r.coerceIn(0f, 2.5f),
                rgb.g.coerceIn(0f, 2.5f),
                rgb.b.coerceIn(0f, 2.5f),
                1f,
            )
        for (mat in materials) {
            runCatching {
                when (mat) {
                    is PhysicallyBasedMaterial -> mat.setEmissiveColor(c4)
                    is UnlitMaterial -> mat.setBaseColor(c4)
                }
            }
        }
    }

    private fun applyEnvironmentIblScaleToSubtree(root: Entity, scale: Float) {
        fun walk(e: Entity) {
            runCatching {
                e.components.set(
                    EnvironmentLightingSettingsComponent::class.java,
                    EnvironmentLightingSettingsComponent(scale),
                )
            }
            val children = runCatching { e.getChildren() }.getOrNull() ?: return
            for (c in children) walk(c)
        }
        walk(root)
    }

    private fun collectEntitiesByName(root: Entity): Map<String, Entity> {
        val out = LinkedHashMap<String, Entity>()
        fun walk(e: Entity) {
            val n = runCatching { e.getName() }.getOrNull().orEmpty()
            if (n.isNotEmpty() && n !in out) out[n] = e
            val children = runCatching { e.getChildren() }.getOrNull() ?: return
            for (c in children) walk(c)
        }
        walk(root)
        return out
    }

    private fun collectMaterialsFromSubtree(root: Entity, slot: Int): List<Material> {
        val out = ArrayList<Material>()
        fun walk(e: Entity) {
            val mc = runCatching { e.components[ModelComponent::class.java] }.getOrNull()
            if (mc != null) {
                val mats = mc.materials
                if (slot >= 0) {
                    if (slot < mats.size) {
                        runCatching { mats[slot] }.getOrNull()?.let { out += it }
                    }
                } else {
                    for (i in 0 until mats.size) {
                        runCatching { mats[i] }.getOrNull()?.let { out += it }
                    }
                }
            }
            val children = runCatching { e.getChildren() }.getOrNull() ?: return
            for (c in children) walk(c)
        }
        walk(root)
        return out
    }
}

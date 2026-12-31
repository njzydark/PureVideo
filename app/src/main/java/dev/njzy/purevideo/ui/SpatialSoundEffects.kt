package dev.njzy.purevideo.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

enum class SpatialSoundKind {
    FAVORITE_HEART,
    LIKE_THUMB,
    COIN_SINGLE,
    COIN_DOUBLE,
    STAR_COLLECT,
    TRIPLE_COMBO,
    UNDO_SOFT,
    UPDATE_DISCOVERY,
    PORTAL_ENTER,
    PORTAL_FOCUS_TICK,
    BROWSE_WINDOW_OPEN,
    BROWSE_WINDOW_CLOSE,
    GESTURE_PAUSE,
    GESTURE_PLAY,
    GESTURE_SPEED_START,
    GESTURE_SPEED_END,
    GESTURE_SCRUB_ENTER,
    GESTURE_SCRUB_TICK,
    GESTURE_CANCEL,
}

private const val SPATIAL_SFX_SAMPLE_RATE = 48_000

/**
 * Pure JVM procedural glass/chime PCM synthesizer (48 kHz mono 16-bit signed PCM).
 * Produces crisp, Apple/VisionOS-inspired harmonic UI acoustics with zero binary asset bloat.
 */
fun generateSpatialSoundPcm(kind: SpatialSoundKind): ShortArray {
    val durationSec =
        when (kind) {
            SpatialSoundKind.UNDO_SOFT -> 0.13f
            SpatialSoundKind.UPDATE_DISCOVERY -> 0.18f
            SpatialSoundKind.PORTAL_ENTER -> 0.24f
            SpatialSoundKind.PORTAL_FOCUS_TICK -> 0.095f
            SpatialSoundKind.BROWSE_WINDOW_OPEN -> 0.175f
            SpatialSoundKind.BROWSE_WINDOW_CLOSE -> 0.115f
            SpatialSoundKind.GESTURE_PAUSE -> 0.090f
            SpatialSoundKind.GESTURE_PLAY -> 0.095f
            SpatialSoundKind.GESTURE_SPEED_START -> 0.105f
            SpatialSoundKind.GESTURE_SPEED_END -> 0.090f
            SpatialSoundKind.GESTURE_SCRUB_ENTER -> 0.085f
            SpatialSoundKind.GESTURE_SCRUB_TICK -> 0.085f
            SpatialSoundKind.GESTURE_CANCEL -> 0.110f
            SpatialSoundKind.LIKE_THUMB -> 0.24f
            SpatialSoundKind.FAVORITE_HEART -> 0.36f
            SpatialSoundKind.COIN_SINGLE -> 0.34f
            SpatialSoundKind.COIN_DOUBLE -> 0.46f
            SpatialSoundKind.STAR_COLLECT -> 0.40f
            SpatialSoundKind.TRIPLE_COMBO -> 0.62f
        }
    val totalSamples = (SPATIAL_SFX_SAMPLE_RATE * durationSec).roundToInt().coerceAtLeast(1)
    val mix = FloatArray(totalSamples)

    fun addTone(
        startSec: Float,
        durSec: Float,
        freqHz: Float,
        amp: Float,
        decayRate: Float,
        attackSec: Float = 0.004f,
        overtoneRatio: Float = 2f,
        overtoneAmp: Float = 0.24f,
        pitchSlideEndRatio: Float = 1f,
    ) {
        val startIdx = (startSec * SPATIAL_SFX_SAMPLE_RATE).roundToInt().coerceAtLeast(0)
        val count = (durSec * SPATIAL_SFX_SAMPLE_RATE).roundToInt().coerceAtLeast(1)
        val endIdx = (startIdx + count).coerceAtMost(totalSamples)
        var phase = 0.0
        var phase2 = 0.0
        val invSr = 1.0 / SPATIAL_SFX_SAMPLE_RATE
        for (i in startIdx until endIdx) {
            val t = (i - startIdx).toFloat() / SPATIAL_SFX_SAMPLE_RATE
            val u = (t / durSec).coerceIn(0f, 1f)
            val instFreq = freqHz * (1f + (pitchSlideEndRatio - 1f) * u)
            phase += 2.0 * PI * instFreq * invSr
            phase2 += 2.0 * PI * (instFreq * overtoneRatio) * invSr
            val envAttack = if (attackSec > 0f && t < attackSec) (t / attackSec) else 1f
            val envDecay = exp((-decayRate * t).toDouble()).toFloat()
            val tailFade = if (u > 0.85f) ((1f - u) / 0.15f).coerceIn(0f, 1f) else 1f
            val env = envAttack * envDecay * tailFade
            val s = (sin(phase) + overtoneAmp * sin(phase2)).toFloat() * amp * env
            mix[i] += s
        }
    }

    when (kind) {
        SpatialSoundKind.FAVORITE_HEART -> {
            // Warm crystalline marimba ascending fifth (C6 -> G6) + airy glass sparkle
            addTone(0.000f, 0.22f, 1046.5f, 0.28f, 12.5f, overtoneRatio = 2.0f, overtoneAmp = 0.22f)
            addTone(0.068f, 0.28f, 1567.98f, 0.34f, 10.0f, overtoneRatio = 2.0f, overtoneAmp = 0.26f)
            addTone(0.072f, 0.24f, 3135.96f, 0.11f, 16.0f, overtoneRatio = 1.5f, overtoneAmp = 0.15f)
        }
        SpatialSoundKind.LIKE_THUMB -> {
            // Snappy tactile pop + bright ascending glass ping
            addTone(0.000f, 0.055f, 420f, 0.24f, 36.0f, attackSec = 0.002f, overtoneAmp = 0.10f, pitchSlideEndRatio = 1.85f)
            addTone(0.025f, 0.21f, 1318.5f, 0.32f, 13.5f, overtoneRatio = 2.0f, overtoneAmp = 0.25f)
            addTone(0.032f, 0.18f, 2637.0f, 0.12f, 18.0f, overtoneRatio = 1.5f, overtoneAmp = 0.12f)
        }
        SpatialSoundKind.COIN_SINGLE -> {
            // Metallic golden coin clink (high inharmonic bell partials + shimmer)
            addTone(0.000f, 0.32f, 1975.5f, 0.26f, 11.0f, attackSec = 0.0015f, overtoneRatio = 2.756f, overtoneAmp = 0.32f)
            addTone(0.002f, 0.28f, 2637.0f, 0.24f, 13.5f, attackSec = 0.0015f, overtoneRatio = 1.50f, overtoneAmp = 0.28f)
            addTone(0.038f, 0.28f, 3951.1f, 0.18f, 14.5f, attackSec = 0.002f, overtoneRatio = 1.33f, overtoneAmp = 0.18f)
        }
        SpatialSoundKind.COIN_DOUBLE -> {
            // Crisp dual metallic coin clinks (0 ms + 115 ms, second coin slightly higher)
            addTone(0.000f, 0.26f, 1975.5f, 0.24f, 13.0f, attackSec = 0.0015f, overtoneRatio = 2.756f, overtoneAmp = 0.30f)
            addTone(0.002f, 0.22f, 2637.0f, 0.20f, 15.0f, attackSec = 0.0015f, overtoneRatio = 1.50f, overtoneAmp = 0.24f)
            addTone(0.115f, 0.33f, 2349.3f, 0.27f, 10.5f, attackSec = 0.0015f, overtoneRatio = 2.756f, overtoneAmp = 0.34f)
            addTone(0.118f, 0.30f, 3135.96f, 0.24f, 12.0f, attackSec = 0.0015f, overtoneRatio = 1.50f, overtoneAmp = 0.26f)
            addTone(0.155f, 0.28f, 4698.6f, 0.14f, 15.0f, attackSec = 0.002f, overtoneRatio = 1.25f, overtoneAmp = 0.12f)
        }
        SpatialSoundKind.STAR_COLLECT -> {
            // Sparkling 4-note celestial glass arpeggio (G5 -> B5 -> D6 -> G6)
            addTone(0.000f, 0.22f, 783.99f, 0.20f, 14.0f, overtoneRatio = 2.0f, overtoneAmp = 0.22f)
            addTone(0.052f, 0.24f, 987.77f, 0.22f, 13.0f, overtoneRatio = 2.0f, overtoneAmp = 0.24f)
            addTone(0.104f, 0.26f, 1174.66f, 0.24f, 11.5f, overtoneRatio = 2.0f, overtoneAmp = 0.26f)
            addTone(0.156f, 0.24f, 1567.98f, 0.28f, 10.0f, overtoneRatio = 2.0f, overtoneAmp = 0.28f)
        }
        SpatialSoundKind.TRIPLE_COMBO -> {
            // Grand spatial flourish: ascending triad + dual metallic coin ring + luminous major-9th bell
            addTone(0.000f, 0.26f, 880.00f, 0.22f, 13.0f, overtoneRatio = 2.0f, overtoneAmp = 0.22f)
            addTone(0.068f, 0.28f, 1108.73f, 0.24f, 12.0f, overtoneRatio = 2.0f, overtoneAmp = 0.25f)
            addTone(0.136f, 0.34f, 1318.51f, 0.26f, 10.5f, overtoneRatio = 2.0f, overtoneAmp = 0.28f)
            addTone(0.150f, 0.36f, 1975.53f, 0.20f, 11.0f, attackSec = 0.0015f, overtoneRatio = 2.756f, overtoneAmp = 0.28f)
            addTone(0.215f, 0.40f, 1760.00f, 0.30f, 8.5f, overtoneRatio = 2.0f, overtoneAmp = 0.30f)
            addTone(0.220f, 0.38f, 2637.02f, 0.22f, 10.0f, overtoneRatio = 1.5f, overtoneAmp = 0.22f)
            addTone(0.230f, 0.35f, 3520.00f, 0.14f, 12.0f, overtoneRatio = 1.25f, overtoneAmp = 0.16f)
        }
        SpatialSoundKind.UNDO_SOFT -> {
            // Gentle muted descending drop
            addTone(0.000f, 0.12f, 520f, 0.18f, 24.0f, attackSec = 0.003f, overtoneAmp = 0.08f, pitchSlideEndRatio = 0.68f)
        }
        SpatialSoundKind.UPDATE_DISCOVERY -> {
            // Restrained, ultra-light single crystalline harmonic ping (~180 ms, low loudness)
            addTone(0.000f, 0.175f, 1318.51f, 0.14f, 16.5f, attackSec = 0.005f, overtoneRatio = 2.0f, overtoneAmp = 0.18f)
            addTone(0.006f, 0.150f, 2637.02f, 0.055f, 22.0f, attackSec = 0.004f, overtoneRatio = 1.5f, overtoneAmp = 0.08f)
        }
        SpatialSoundKind.PORTAL_ENTER -> {
            // Airy architectural obsidian-glass arrival harmonic (G5 -> D6, soft & unhurried)
            addTone(0.000f, 0.19f, 783.99f, 0.16f, 13.5f, attackSec = 0.008f, overtoneRatio = 2.0f, overtoneAmp = 0.16f)
            addTone(0.042f, 0.195f, 1174.66f, 0.18f, 12.0f, attackSec = 0.007f, overtoneRatio = 2.0f, overtoneAmp = 0.18f)
        }
        SpatialSoundKind.PORTAL_FOCUS_TICK -> {
            // Crisp restrained spatial detent tick when stepping between sleeves
            addTone(0.000f, 0.09f, 932.33f, 0.18f, 28.0f, attackSec = 0.002f, overtoneRatio = 2.0f, overtoneAmp = 0.14f)
        }
        SpatialSoundKind.BROWSE_WINDOW_OPEN -> {
            // Light, warm ascending dual-tone glass refraction (~175 ms, refined low loudness)
            addTone(0.000f, 0.125f, 880.00f, 0.15f, 16.5f, attackSec = 0.006f, overtoneRatio = 2.0f, overtoneAmp = 0.16f)
            addTone(0.044f, 0.130f, 1318.51f, 0.17f, 14.5f, attackSec = 0.006f, overtoneRatio = 2.0f, overtoneAmp = 0.18f)
            addTone(0.048f, 0.115f, 2637.02f, 0.05f, 22.0f, attackSec = 0.004f, overtoneRatio = 1.5f, overtoneAmp = 0.08f)
        }
        SpatialSoundKind.BROWSE_WINDOW_CLOSE -> {
            // Soft, understated descending fold-away harmonic (~115 ms, never overpowers cinema audio)
            addTone(0.000f, 0.085f, 1174.66f, 0.13f, 22.0f, attackSec = 0.004f, overtoneRatio = 2.0f, overtoneAmp = 0.12f, pitchSlideEndRatio = 0.88f)
            addTone(0.028f, 0.085f, 783.99f, 0.12f, 24.0f, attackSec = 0.004f, overtoneRatio = 2.0f, overtoneAmp = 0.10f)
        }
        SpatialSoundKind.GESTURE_PAUSE -> {
            // Light muted settling single tone (subtle tactile drop, ~80 ms)
            addTone(0.000f, 0.075f, 540f, 0.16f, 34.0f, attackSec = 0.003f, overtoneRatio = 2.0f, overtoneAmp = 0.10f, pitchSlideEndRatio = 0.78f)
        }
        SpatialSoundKind.GESTURE_PLAY -> {
            // Light crisp ascending single tone (~85 ms)
            addTone(0.000f, 0.080f, 660f, 0.16f, 30.0f, attackSec = 0.003f, overtoneRatio = 2.0f, overtoneAmp = 0.14f, pitchSlideEndRatio = 1.24f)
        }
        SpatialSoundKind.GESTURE_SPEED_START -> {
            // Airy lifted dual-harmonic shimmer signaling temp speed lock (~100 ms)
            addTone(0.000f, 0.068f, 784f, 0.14f, 32.0f, attackSec = 0.003f, overtoneRatio = 2.0f, overtoneAmp = 0.14f)
            addTone(0.024f, 0.074f, 1174.66f, 0.15f, 28.0f, attackSec = 0.003f, overtoneRatio = 2.0f, overtoneAmp = 0.14f)
        }
        SpatialSoundKind.GESTURE_SPEED_END -> {
            // Soft settling downward note signaling speed restored (~85 ms)
            addTone(0.000f, 0.078f, 880f, 0.13f, 34.0f, attackSec = 0.003f, overtoneRatio = 2.0f, overtoneAmp = 0.10f, pitchSlideEndRatio = 0.72f)
        }
        SpatialSoundKind.GESTURE_SCRUB_ENTER -> {
            // Crisp tactile micro-detent entering spatial scrub rail (fast 42 ms impulse + silent tail)
            addTone(0.000f, 0.042f, 1080f, 0.18f, 68.0f, attackSec = 0.0015f, overtoneRatio = 2.0f, overtoneAmp = 0.12f)
        }
        SpatialSoundKind.GESTURE_SCRUB_TICK -> {
            // Ultra-delicate watch-crown ratchet micro-click (fast 26 ms impulse + silent tail)
            addTone(0.000f, 0.026f, 1520f, 0.17f, 115.0f, attackSec = 0.001f, overtoneRatio = 1.5f, overtoneAmp = 0.10f)
        }
        SpatialSoundKind.GESTURE_CANCEL -> {
            // Soft damped low thud/drop for cancel zone or tracking interrupt (~105 ms)
            addTone(0.000f, 0.098f, 440f, 0.15f, 28.0f, attackSec = 0.003f, overtoneRatio = 1.5f, overtoneAmp = 0.08f, pitchSlideEndRatio = 0.68f)
        }
    }

    val out = ShortArray(totalSamples)
    for (i in 0 until totalSamples) {
        val clamped = mix[i].coerceIn(-0.92f, 0.92f)
        out[i] = (clamped * 32767f).roundToInt().toShort()
    }
    return out
}

/**
 * Ultra-low-latency fire-and-forget spatial UI sound player.
 * Pre-caches generated PCM buffers in memory and plays on a dedicated background audio thread
 * using `USAGE_ASSISTANCE_SONIFICATION` so it respects system volume and never blocks Compose UI.
 */
object SpatialSoundEngine {
    private val cache = java.util.concurrent.ConcurrentHashMap<SpatialSoundKind, ShortArray>()
    private val lastPlayedAtMs = java.util.concurrent.ConcurrentHashMap<SpatialSoundKind, AtomicLong>()
    private val scrubTickBusy = AtomicBoolean(false)
    private val executor =
        Executors.newFixedThreadPool(2) { r ->
            Thread(r, "PureVideo-SpatialSfx").apply { isDaemon = true }
        }

    fun playThrottled(ctx: Context, kind: SpatialSoundKind, minIntervalMs: Long = GESTURE_SCRUB_TICK_MIN_INTERVAL_MS) {
        val now = SystemClock.elapsedRealtime()
        val tracker = lastPlayedAtMs.computeIfAbsent(kind) { AtomicLong(Long.MIN_VALUE) }
        val prev = tracker.get()
        if (prev != Long.MIN_VALUE && now >= prev && (now - prev) < minIntervalMs) return
        if (!tracker.compareAndSet(prev, now)) return
        if (kind == SpatialSoundKind.GESTURE_SCRUB_TICK && !scrubTickBusy.compareAndSet(false, true)) {
            return
        }
        play(ctx, kind)
    }

    fun playGestureMicroSound(ctx: Context, sound: GestureMicroSound) {
        when (sound) {
            GestureMicroSound.PAUSE -> play(ctx, SpatialSoundKind.GESTURE_PAUSE)
            GestureMicroSound.PLAY -> play(ctx, SpatialSoundKind.GESTURE_PLAY)
            GestureMicroSound.SPEED_START -> play(ctx, SpatialSoundKind.GESTURE_SPEED_START)
            GestureMicroSound.SPEED_END -> play(ctx, SpatialSoundKind.GESTURE_SPEED_END)
            GestureMicroSound.SCRUB_ENTER -> play(ctx, SpatialSoundKind.GESTURE_SCRUB_ENTER)
            GestureMicroSound.SCRUB_TICK ->
                playThrottled(ctx, SpatialSoundKind.GESTURE_SCRUB_TICK, GESTURE_SCRUB_TICK_MIN_INTERVAL_MS)
            GestureMicroSound.CANCEL -> play(ctx, SpatialSoundKind.GESTURE_CANCEL)
        }
    }

    fun play(ctx: Context, kind: SpatialSoundKind) {
        val appCtx = ctx.applicationContext
        runCatching {
            executor.execute {
                try {
                    runCatching {
                        val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                        if (am != null) {
                            val musicVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                            if (musicVol <= 0 || am.isStreamMute(AudioManager.STREAM_MUSIC)) return@runCatching
                        }
                        val pcm = cache.getOrPut(kind) { generateSpatialSoundPcm(kind) }
                        val byteLen = pcm.size * 2
                        val track =
                            AudioTrack.Builder()
                                .setAudioAttributes(
                                    AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                        .build()
                                )
                                .setAudioFormat(
                                    AudioFormat.Builder()
                                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                        .setSampleRate(SPATIAL_SFX_SAMPLE_RATE)
                                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                                        .build()
                                )
                                .setBufferSizeInBytes(byteLen.coerceAtLeast(4096))
                                .setTransferMode(AudioTrack.MODE_STATIC)
                                .build()
                        try {
                            track.setVolume(
                                when (kind) {
                                    SpatialSoundKind.UPDATE_DISCOVERY -> 0.42f
                                    SpatialSoundKind.PORTAL_ENTER -> 0.36f
                                    SpatialSoundKind.PORTAL_FOCUS_TICK -> 0.26f
                                    SpatialSoundKind.BROWSE_WINDOW_OPEN -> 0.38f
                                    SpatialSoundKind.BROWSE_WINDOW_CLOSE -> 0.34f
                                    SpatialSoundKind.GESTURE_PAUSE -> 0.26f
                                    SpatialSoundKind.GESTURE_PLAY -> 0.26f
                                    SpatialSoundKind.GESTURE_SPEED_START -> 0.28f
                                    SpatialSoundKind.GESTURE_SPEED_END -> 0.24f
                                    SpatialSoundKind.GESTURE_SCRUB_ENTER -> 0.24f
                                    SpatialSoundKind.GESTURE_SCRUB_TICK -> 0.20f
                                    SpatialSoundKind.GESTURE_CANCEL -> 0.25f
                                    else -> 0.72f
                                }
                            )
                            track.write(pcm, 0, pcm.size)
                            track.play()
                            val sleepMs =
                                if (kind == SpatialSoundKind.GESTURE_SCRUB_TICK) 45L
                                else (pcm.size * 1000L / SPATIAL_SFX_SAMPLE_RATE) + 24L
                            Thread.sleep(sleepMs)
                        } finally {
                            runCatching { track.stop() }
                            runCatching { track.release() }
                        }
                    }
                } finally {
                    if (kind == SpatialSoundKind.GESTURE_SCRUB_TICK) {
                        scrubTickBusy.set(false)
                    }
                }
            }
        }.onFailure {
            if (kind == SpatialSoundKind.GESTURE_SCRUB_TICK) {
                scrubTickBusy.set(false)
            }
        }
    }

    fun playForAction(ctx: Context, kind: SpatialActionKind, coinCount: Int = 1) {
        val sfx =
            when (kind) {
                SpatialActionKind.FAVORITE_HEART -> SpatialSoundKind.FAVORITE_HEART
                SpatialActionKind.LIKE_THUMB -> SpatialSoundKind.LIKE_THUMB
                SpatialActionKind.COIN_GOLD ->
                    if (coinCount >= 2) SpatialSoundKind.COIN_DOUBLE else SpatialSoundKind.COIN_SINGLE
                SpatialActionKind.STAR_COLLECT -> SpatialSoundKind.STAR_COLLECT
                SpatialActionKind.TRIPLE_COMBO -> SpatialSoundKind.TRIPLE_COMBO
            }
        play(ctx, sfx)
    }
}

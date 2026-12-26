package dev.njzy.purevideo.player;

import android.content.Context;
import android.media.AudioTrack;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import androidx.annotation.Nullable;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.decoder.DecoderInputBuffer;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.Renderer;
import androidx.media3.exoplayer.audio.AudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioSink;
import androidx.media3.exoplayer.audio.DefaultAudioTrackProvider;
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo;
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector;
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil;
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer;
import androidx.media3.exoplayer.video.VideoRendererEventListener;
import com.pico.spatial.audio.SpatialAudioTrackExtension;
import com.pico.spatial.audio.SpatialAudioTrackExtension.SpatialAudioMode;
import com.pico.spatial.core.ecs.Entity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Custom Media3 RenderersFactory for PureVideo spatial cinema:
 * - Enables decoder fallback + explicit Dolby Vision Profile 8 -> 10-bit HEVC fallback selector
 *   (prefers native hardware DV on B3110 XR2+ Gen 2, seamlessly falls back to Main10 HEVC).
 * - Requests Android API 31+ hardware SDR tone-mapping (`KEY_COLOR_TRANSFER_REQUEST = SDR_VIDEO`)
 *   in AUTO mode so Qualcomm XR2+ Gen 2 dynamically tone-maps Dolby Vision (P5/P8.1), HDR Vivid,
 *   HDR10+, HDR10, and HLG natively, and reports decoded output colorimetry to prevent double mapping.
 * - Preferentially loads bundled FFmpeg audio renderer (TrueHD / E-AC-3 JOC / AC-3 / DTS-HD).
 * - Properly configures PICO SpatialAudioTrackExtension BEFORE AudioTrack.build() (synchronous
 *   Main-Thread `attachToEntityWithBuilder` / `attachToContainerWithBuilder`) AND explicitly calls
 *   `enableSpatialAudio(true, track)` for OBJECT (1.0/2.0) and AMBIENT (5.1/7.1 surround) modes.
 */
public final class ScreenRenderers extends DefaultRenderersFactory implements AutoCloseable {
    private static final String TAG = "PureVideoRenderers";
    private static final String COLOR_TAG = "PureVideoColor";
    private static final String AUDIO_TAG = "PureVideoSpatialAudio";

    public interface DecodedColorListener {
        void onDecodedColor(
                int colorSpace, int colorTransfer, int colorRange, boolean codecToneMappedToSdr);
    }

    public interface SeiStereoListener {
        void onSeiStereo(String layout, boolean rightFirst);
    }

    private final Context hostContext;
    private final SpatialAudioTrackExtension extension = new SpatialAudioTrackExtension();
    @Nullable private volatile Entity screen;
    private final int userSpatialPref;
    private final boolean requestCodecSdrToneMap;
    private final boolean isPassthroughMode;
    private final boolean inputHintIsHdr;
    @Nullable private final Consumer<String> onSpatialAudioState;
    @Nullable private final DecodedColorListener onDecodedColor;
    @Nullable private final SeiStereoListener onSeiStereo;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean closed;
    @Nullable private volatile AudioTrack activeSpatialTrack;
    private volatile SpatialAudioTier activeSpatialTier = SpatialAudioTier.PLAIN_PCM;
    private volatile int activeChannels;

    public ScreenRenderers(Context context, @Nullable Entity screen) {
        this(context, screen, screen == null ? 2 : 0, false, false, null, null, null);
    }

    public ScreenRenderers(
            Context context,
            @Nullable Entity screen,
            int userSpatialPref,
            @Nullable Consumer<String> onSpatialAudioState) {
        this(context, screen, userSpatialPref, false, false, onSpatialAudioState, null, null);
    }

    public ScreenRenderers(
            Context context,
            @Nullable Entity screen,
            int userSpatialPref,
            boolean requestCodecSdrToneMap,
            boolean inputHintIsHdr,
            @Nullable Consumer<String> onSpatialAudioState,
            @Nullable DecodedColorListener onDecodedColor) {
        this(
                context,
                screen,
                userSpatialPref,
                requestCodecSdrToneMap,
                inputHintIsHdr,
                onSpatialAudioState,
                onDecodedColor,
                null);
    }

    public ScreenRenderers(
            Context context,
            @Nullable Entity screen,
            int userSpatialPref,
            boolean requestCodecSdrToneMap,
            boolean inputHintIsHdr,
            @Nullable Consumer<String> onSpatialAudioState,
            @Nullable DecodedColorListener onDecodedColor,
            @Nullable SeiStereoListener onSeiStereo) {
        this(
                context,
                screen,
                userSpatialPref,
                requestCodecSdrToneMap,
                inputHintIsHdr,
                onSpatialAudioState,
                onDecodedColor,
                onSeiStereo,
                false);
    }

    public ScreenRenderers(
            Context context,
            @Nullable Entity screen,
            int userSpatialPref,
            boolean requestCodecSdrToneMap,
            boolean inputHintIsHdr,
            @Nullable Consumer<String> onSpatialAudioState,
            @Nullable DecodedColorListener onDecodedColor,
            @Nullable SeiStereoListener onSeiStereo,
            boolean isPassthroughMode) {
        super(context);
        this.hostContext = context;
        this.screen = screen;
        this.userSpatialPref = userSpatialPref;
        this.requestCodecSdrToneMap = requestCodecSdrToneMap;
        this.isPassthroughMode = isPassthroughMode;
        this.inputHintIsHdr = inputHintIsHdr;
        this.onSpatialAudioState = onSpatialAudioState;
        this.onDecodedColor = onDecodedColor;
        this.onSeiStereo = onSeiStereo;
        setExtensionRendererMode(EXTENSION_RENDERER_MODE_PREFER);
        setEnableDecoderFallback(true);
        setMediaCodecSelector(new DolbyVisionCodecSelector(MediaCodecSelector.DEFAULT));
    }

    private static boolean isInputHdrOrDv(@Nullable Format format) {
        if (format == null) {
            return false;
        }
        String mime = format.sampleMimeType != null ? format.sampleMimeType : "";
        String codecs = format.codecs != null ? format.codecs : "";
        if (MimeTypes.VIDEO_DOLBY_VISION.equalsIgnoreCase(mime)) {
            return true;
        }
        String lowerCodecs = codecs.toLowerCase();
        if (lowerCodecs.contains("dvhe.")
                || lowerCodecs.contains("dvh1.")
                || lowerCodecs.contains("dvav.")
                || lowerCodecs.contains("dva1.")
                || lowerCodecs.contains("dav1.")) {
            return true;
        }
        if (format.colorInfo != null) {
            int tr = format.colorInfo.colorTransfer;
            if (tr == C.COLOR_TRANSFER_ST2084 || tr == C.COLOR_TRANSFER_HLG) {
                return true;
            }
            if (format.colorInfo.colorSpace == C.COLOR_SPACE_BT2020) {
                return true;
            }
        }
        // Main10 HEVC streams without container EBML Colour (e.g. MKV HDR Vivid / HDR10)
        return MimeTypes.VIDEO_H265.equalsIgnoreCase(mime)
                && (lowerCodecs.startsWith("hev1.2") || lowerCodecs.startsWith("hvc1.2"));
    }

    private static int mapMediaFormatColorSpace(@Nullable MediaFormat mf) {
        if (mf == null || !mf.containsKey(MediaFormat.KEY_COLOR_STANDARD)) {
            return Format.NO_VALUE;
        }
        int std = mf.getInteger(MediaFormat.KEY_COLOR_STANDARD, Format.NO_VALUE);
        switch (std) {
            case MediaFormat.COLOR_STANDARD_BT2020:
                return C.COLOR_SPACE_BT2020;
            case MediaFormat.COLOR_STANDARD_BT709:
                return C.COLOR_SPACE_BT709;
            case MediaFormat.COLOR_STANDARD_BT601_PAL:
            case MediaFormat.COLOR_STANDARD_BT601_NTSC:
                return C.COLOR_SPACE_BT601;
            default:
                return Format.NO_VALUE;
        }
    }

    private static int mapMediaFormatColorTransfer(@Nullable MediaFormat mf) {
        if (mf == null || !mf.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) {
            return Format.NO_VALUE;
        }
        int tr = mf.getInteger(MediaFormat.KEY_COLOR_TRANSFER, Format.NO_VALUE);
        switch (tr) {
            case MediaFormat.COLOR_TRANSFER_ST2084:
                return C.COLOR_TRANSFER_ST2084;
            case MediaFormat.COLOR_TRANSFER_HLG:
                return C.COLOR_TRANSFER_HLG;
            case MediaFormat.COLOR_TRANSFER_SDR_VIDEO:
                return C.COLOR_TRANSFER_SDR;
            default:
                return Format.NO_VALUE;
        }
    }

    private static int mapMediaFormatColorRange(@Nullable MediaFormat mf) {
        if (mf == null || !mf.containsKey(MediaFormat.KEY_COLOR_RANGE)) {
            return Format.NO_VALUE;
        }
        int range = mf.getInteger(MediaFormat.KEY_COLOR_RANGE, Format.NO_VALUE);
        switch (range) {
            case MediaFormat.COLOR_RANGE_FULL:
                return C.COLOR_RANGE_FULL;
            case MediaFormat.COLOR_RANGE_LIMITED:
                return C.COLOR_RANGE_LIMITED;
            default:
                return Format.NO_VALUE;
        }
    }

    private void dispatchDecodedColor(
            @Nullable Format format, @Nullable MediaFormat outputMediaFormat, boolean requestedSdr) {
        DecodedColorListener listener = onDecodedColor;
        if (listener == null || closed || outputMediaFormat == null) {
            return;
        }
        int cs = mapMediaFormatColorSpace(outputMediaFormat);
        int ct = mapMediaFormatColorTransfer(outputMediaFormat);
        int cr = mapMediaFormatColorRange(outputMediaFormat);
        boolean codecToneMapped =
                (requestedSdr || isInputHdrOrDv(format) || inputHintIsHdr)
                        && ct == C.COLOR_TRANSFER_SDR;
        Log.i(
                COLOR_TAG,
                "onOutputFormatChanged mime="
                        + (format != null ? format.sampleMimeType : "null")
                        + " codecs="
                        + (format != null ? format.codecs : "null")
                        + " reqSdr="
                        + requestedSdr
                        + " cs="
                        + cs
                        + " ct="
                        + ct
                        + " cr="
                        + cr
                        + " codecToneMappedToSdr="
                        + codecToneMapped
                        + " rawOut="
                        + outputMediaFormat);
        if (cs == Format.NO_VALUE
                && ct == Format.NO_VALUE
                && cr == Format.NO_VALUE
                && !codecToneMapped) {
            return;
        }
        main.post(
                () -> {
                    if (!closed) {
                        listener.onDecodedColor(cs, ct, cr, codecToneMapped);
                    }
                });
    }

    @Override
    protected void buildVideoRenderers(
            Context context,
            int extensionRendererMode,
            MediaCodecSelector mediaCodecSelector,
            boolean enableDecoderFallback,
            Handler eventHandler,
            VideoRendererEventListener eventListener,
            long allowedVideoJoiningTimeMs,
            ArrayList<Renderer> out) {
        MediaCodecVideoRenderer videoRenderer =
                new MediaCodecVideoRenderer(
                        context,
                        getCodecAdapterFactory(),
                        mediaCodecSelector,
                        allowedVideoJoiningTimeMs,
                        enableDecoderFallback,
                        eventHandler,
                        eventListener,
                        MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY) {
                    private volatile boolean requestedSdrTransfer;
                    private int seiProbeFrames;
                    private boolean seiResolved;
                    @Nullable private String activeVideoMime;
                    private int activeVideoW;
                    private int activeVideoH;

                    @Override
                    protected MediaFormat getMediaFormat(
                            Format format,
                            String codecMimeType,
                            CodecMaxValues codecMaxValues,
                            float codecOperatingRate,
                            boolean deviceNeedsNoPostProcessWorkaround,
                            int tunnelingAudioSessionId) {
                        activeVideoMime = format.sampleMimeType;
                        activeVideoW = format.width;
                        activeVideoH = format.height;
                        seiProbeFrames = 0;
                        seiResolved = false;
                        MediaFormat mf =
                                super.getMediaFormat(
                                        format,
                                        codecMimeType,
                                        codecMaxValues,
                                        codecOperatingRate,
                                        deviceNeedsNoPostProcessWorkaround,
                                        tunnelingAudioSessionId);
                        boolean isDv =
                                MimeTypes.VIDEO_DOLBY_VISION.equalsIgnoreCase(format.sampleMimeType)
                                        || MimeTypes.VIDEO_DOLBY_VISION.equalsIgnoreCase(
                                                codecMimeType);
                        String lowerCodecs =
                                format.codecs != null ? format.codecs.toLowerCase() : "";
                        boolean isDvProfile5 =
                                isDv
                                        && (lowerCodecs.contains("dvhe.05")
                                                || lowerCodecs.contains("dvh1.05"));
                        // Request Qualcomm hardware SDR tone-map in AUTO mode; allow hardware
                        // DV Profile 5 (IPTPQc2 non-backward-compatible) SDR fallback only in
                        // non-passthrough modes so PASSTHROUGH stays untouched.
                        boolean wantSdr =
                                VideoColorPolicyKt.shouldRequestCodecSdrForVideoFormat(
                                        requestCodecSdrToneMap,
                                        isPassthroughMode,
                                        isInputHdrOrDv(format),
                                        inputHintIsHdr,
                                        isDv,
                                        isDvProfile5);
                        requestedSdrTransfer = false;
                        if (wantSdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            mf.setInteger(
                                    MediaFormat.KEY_COLOR_TRANSFER_REQUEST,
                                    MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
                            requestedSdrTransfer = true;
                            Log.i(
                                    COLOR_TAG,
                                    "Requesting MediaCodec SDR tone-map for mime="
                                            + format.sampleMimeType
                                            + " codecMime="
                                            + codecMimeType
                                            + " codecs="
                                            + format.codecs
                                            + " dvP5="
                                            + isDvProfile5);
                        }
                        return mf;
                    }

                    @Override
                    protected void onQueueInputBuffer(DecoderInputBuffer buffer)
                            throws androidx.media3.exoplayer.ExoPlaybackException {
                        super.onQueueInputBuffer(buffer);
                        SeiStereoListener listener = onSeiStereo;
                        if (listener != null
                                && !closed
                                && !seiResolved
                                && seiProbeFrames < 12
                                && buffer.data != null
                                && activeVideoMime != null) {
                            seiProbeFrames++;
                            java.nio.ByteBuffer bb = buffer.data;
                            int rem = bb.remaining();
                            if (rem >= 8) {
                                int scanLen = Math.min(rem, 4096);
                                byte[] tmp = new byte[scanLen];
                                int savedPos = bb.position();
                                bb.get(tmp, 0, scanLen);
                                bb.position(savedPos);
                                SeiStereoArrangement arr =
                                        SeiStereoParser.INSTANCE.detectFromAccessUnit(
                                                tmp,
                                                0,
                                                scanLen,
                                                activeVideoMime,
                                                activeVideoW,
                                                activeVideoH);
                                if (arr != null) {
                                    seiResolved = true;
                                    main.post(
                                            () -> {
                                                if (!closed) {
                                                    listener.onSeiStereo(
                                                            arr.getLayout(), arr.getRightFirst());
                                                }
                                            });
                                }
                            }
                        }
                    }

                    @Override
                    protected void onOutputFormatChanged(
                            Format format, @Nullable MediaFormat outputMediaFormat) {
                        super.onOutputFormatChanged(format, outputMediaFormat);
                        dispatchDecodedColor(format, outputMediaFormat, requestedSdrTransfer);
                    }
                };
        out.add(videoRenderer);
    }

    private static boolean supportsHevcMain10(MediaCodecInfo info) {
        CodecProfileLevel[] levels = info.getProfileLevels();
        if (levels == null || levels.length == 0) {
            return true;
        }
        for (CodecProfileLevel pl : levels) {
            if (pl.profile == CodecProfileLevel.HEVCProfileMain10
                    || pl.profile == CodecProfileLevel.HEVCProfileMain10HDR10
                    || pl.profile == CodecProfileLevel.HEVCProfileMain10HDR10Plus) {
                return true;
            }
        }
        return false;
    }

    private static final class DolbyVisionCodecSelector implements MediaCodecSelector {
        private final MediaCodecSelector delegate;

        DolbyVisionCodecSelector(MediaCodecSelector delegate) {
            this.delegate = delegate;
        }

        @Override
        public List<MediaCodecInfo> getDecoderInfos(
                String mimeType, boolean requiresSecureDecoder, boolean requiresTunnelingDecoder)
                throws MediaCodecUtil.DecoderQueryException {
            if (!MimeTypes.VIDEO_DOLBY_VISION.equalsIgnoreCase(mimeType)) {
                return delegate.getDecoderInfos(
                        mimeType, requiresSecureDecoder, requiresTunnelingDecoder);
            }
            List<MediaCodecInfo> dvInfos =
                    delegate.getDecoderInfos(
                            MimeTypes.VIDEO_DOLBY_VISION,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder);
            List<MediaCodecInfo> hevcInfos =
                    delegate.getDecoderInfos(
                            MimeTypes.VIDEO_H265,
                            requiresSecureDecoder,
                            requiresTunnelingDecoder);

            Map<String, MediaCodecInfo> byName = new HashMap<>();
            List<DecoderCandidate> dvCandidates = new ArrayList<>(dvInfos.size());
            for (MediaCodecInfo info : dvInfos) {
                byName.put(info.name, info);
                dvCandidates.add(
                        new DecoderCandidate(
                                info.name,
                                info.mimeType,
                                info.hardwareAccelerated,
                                info.softwareOnly,
                                true));
            }
            List<DecoderCandidate> hevcCandidates = new ArrayList<>(hevcInfos.size());
            for (MediaCodecInfo info : hevcInfos) {
                byName.putIfAbsent(info.name, info);
                hevcCandidates.add(
                        new DecoderCandidate(
                                info.name,
                                info.mimeType,
                                info.hardwareAccelerated,
                                info.softwareOnly,
                                supportsHevcMain10(info)));
            }

            List<DecoderCandidate> ordered =
                    VideoColorPolicyKt.orderDolbyVisionDecoders(dvCandidates, hevcCandidates);
            List<MediaCodecInfo> result = new ArrayList<>(ordered.size());
            for (DecoderCandidate candidate : ordered) {
                MediaCodecInfo info = byName.get(candidate.getName());
                if (info != null) {
                    result.add(info);
                }
            }
            return result;
        }
    }

    /** Executes an ECS SpatialAudioTrackExtension call synchronously on MainThread without deadlocking. */
    private boolean runOnMainSync(Runnable task, long timeoutMs) {
        if (closed) {
            return false;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                task.run();
                return true;
            } catch (Throwable err) {
                Log.w(AUDIO_TAG, "Main-thread spatial audio op failed: " + err.getMessage());
                return false;
            }
        }
        CountDownLatch latch = new CountDownLatch(1);
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        main.post(
                () -> {
                    try {
                        if (!closed) {
                            task.run();
                        }
                    } catch (Throwable err) {
                        errorRef.set(err);
                    } finally {
                        latch.countDown();
                    }
                });
        try {
            if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Log.w(AUDIO_TAG, "Timed out waiting for MainThread spatial audio bind");
                return false;
            }
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            return false;
        }
        if (errorRef.get() != null) {
            Log.w(AUDIO_TAG, "Spatial audio bind threw: " + errorRef.get().getMessage());
            return false;
        }
        return true;
    }

    public void updateScreenEntity(@Nullable Entity newScreen) {
        this.screen = newScreen;
        AudioTrack track = this.activeSpatialTrack;
        SpatialAudioTier tier = this.activeSpatialTier;
        if (newScreen != null
                && track != null
                && (tier == SpatialAudioTier.OBJECT || tier == SpatialAudioTier.AMBIENT)
                && !closed) {
            main.post(
                    () -> {
                        if (!closed && track.getState() == AudioTrack.STATE_INITIALIZED) {
                            try {
                                extension.attachToEntityWithAudioTrack(newScreen, track);
                                boolean enabled = extension.enableSpatialAudio(true, track);
                                Log.i(
                                        AUDIO_TAG,
                                        "Re-attached "
                                                + tier
                                                + " AudioTrack to updated screen entity, enabled="
                                                + enabled);
                            } catch (Throwable attachErr) {
                                Log.w(
                                        AUDIO_TAG,
                                        "Re-attach spatial "
                                                + tier
                                                + " failed: "
                                                + attachErr.getMessage());
                            }
                        }
                    });
        }
    }

    private void reportSpatialState(String summary) {
        Consumer<String> cb = onSpatialAudioState;
        if (cb != null && !closed) {
            main.post(
                    () -> {
                        if (!closed) {
                            cb.accept(summary);
                        }
                    });
        }
    }

    private static final class BuiltTrackResult {
        final AudioTrack track;
        final boolean spatialEnabled;
        final String boundTarget;

        BuiltTrackResult(AudioTrack track, boolean spatialEnabled, String boundTarget) {
            this.track = track;
            this.spatialEnabled = spatialEnabled;
            this.boundTarget = boundTarget;
        }
    }

    private BuiltTrackResult buildTrackForTier(
            SpatialAudioTier tier,
            AudioSink.AudioTrackConfig config,
            AudioAttributes attributes,
            int sessionId) {
        final AtomicReference<String> boundRef = new AtomicReference<>("none");
        final Entity targetEntity = this.screen;
        DefaultAudioTrackProvider provider =
                new DefaultAudioTrackProvider() {
                    @Override
                    protected AudioTrack.Builder customizeAudioTrackBuilder(AudioTrack.Builder b) {
                        if (tier == SpatialAudioTier.OBJECT || tier == SpatialAudioTier.AMBIENT) {
                            SpatialAudioMode sdkMode =
                                    (tier == SpatialAudioTier.OBJECT)
                                            ? SpatialAudioMode.OBJECT
                                            : SpatialAudioMode.AMBIENT;
                            extension.spatialAudioTrackExtensionConfig(sdkMode, false, b);
                            boolean boundEntity = false;
                            if (targetEntity != null) {
                                boundEntity =
                                        runOnMainSync(
                                                () -> {
                                                    if (!targetEntity.isValid()) {
                                                        throw new IllegalStateException(
                                                                "Screen entity not valid");
                                                    }
                                                    extension.attachToEntityWithBuilder(
                                                            targetEntity, b);
                                                },
                                                500L);
                                if (boundEntity) {
                                    boundRef.set("entity");
                                }
                            }
                            if (!boundEntity) {
                                extension.attachToContainerWithBuilder(hostContext, b);
                                boundRef.set("container");
                            }
                        } else if (tier == SpatialAudioTier.CHANNEL) {
                            extension.spatialAudioTrackExtensionConfig(
                                    SpatialAudioMode.CHANNEL, false, b);
                            boundRef.set("channel");
                        }
                        return b;
                    }
                };
        AudioTrack track = provider.getAudioTrack(config, attributes, sessionId);
        if (track.getState() != AudioTrack.STATE_INITIALIZED) {
            try {
                track.release();
            } catch (Throwable ignored) {
            }
            throw new IllegalStateException("AudioTrack uninitialized for tier " + tier);
        }
        boolean spatialEnabled = false;
        if (tier == SpatialAudioTier.OBJECT || tier == SpatialAudioTier.AMBIENT) {
            try {
                spatialEnabled = extension.enableSpatialAudio(true, track);
            } catch (Throwable err) {
                Log.w(AUDIO_TAG, "enableSpatialAudio(true) threw: " + err.getMessage());
            }
        } else if (tier == SpatialAudioTier.CHANNEL) {
            try {
                extension.enableSpatialAudio(false, track);
            } catch (Throwable ignored) {
            }
        }
        return new BuiltTrackResult(track, spatialEnabled, boundRef.get());
    }

    @Override
    protected AudioSink buildAudioSink(
            Context context, boolean enableFloat, boolean playbackParams) {
        return new DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setAudioTrackProvider(
                        (config, attributes, sessionId) -> {
                            int channels = Integer.bitCount(config.channelConfig);
                            AudioSpatialPlan plan =
                                    VideoColorPolicyKt.planSpatialAudio(
                                            channels, screen != null, userSpatialPref);
                            List<SpatialAudioTier> tiers = plan.getPreferredTiers();
                            RuntimeException lastError = null;

                            for (int i = 0; i < tiers.size(); i++) {
                                SpatialAudioTier tier = tiers.get(i);
                                boolean fellBack = i > 0;
                                try {
                                    BuiltTrackResult res =
                                            buildTrackForTier(tier, config, attributes, sessionId);
                                    AudioTrack track = res.track;
                                    this.activeSpatialTrack =
                                            (tier == SpatialAudioTier.OBJECT
                                                            || tier == SpatialAudioTier.AMBIENT)
                                                    ? track
                                                    : null;
                                    this.activeSpatialTier = tier;
                                    this.activeChannels = channels;
                                    Log.i(
                                            AUDIO_TAG,
                                            "AudioTrack ready tier="
                                                    + tier
                                                    + " ch="
                                                    + channels
                                                    + " sr="
                                                    + config.sampleRate
                                                    + " bound="
                                                    + res.boundTarget
                                                    + " spatialEnabled="
                                                    + res.spatialEnabled
                                                    + " pref="
                                                    + userSpatialPref);
                                    reportSpatialState(
                                            plan.describeTier(tier, fellBack, res.spatialEnabled));
                                    return track;
                                } catch (RuntimeException err) {
                                    lastError = err;
                                    Log.w(
                                            AUDIO_TAG,
                                            "AudioTrack tier "
                                                    + tier
                                                    + " failed for "
                                                    + channels
                                                    + "ch @ "
                                                    + config.sampleRate
                                                    + "Hz: "
                                                    + err.getMessage());
                                }
                            }
                            if (lastError != null) {
                                throw lastError;
                            }
                            throw new IllegalStateException("No viable AudioTrack tier");
                        })
                .build();
    }

    @Override
    public void close() {
        closed = true;
        activeSpatialTrack = null;
        main.removeCallbacksAndMessages(null);
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                extension.release();
            } catch (Throwable ignored) {
            }
        } else {
            main.post(
                    () -> {
                        try {
                            extension.release();
                        } catch (Throwable ignored) {
                        }
                    });
        }
    }
}

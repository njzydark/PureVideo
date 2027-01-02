# PureVideo v1.0.0 Production R8 / ProGuard Rules

# Keep JNI & native entry points across PureMvc, PureVideo, Media3 FFmpeg, and probe
-keep class dev.njzy.puremvc.** { *; }
-keep interface dev.njzy.puremvc.MvcBlockSource { *; }
-keep class * implements dev.njzy.puremvc.MvcBlockSource {
    public int readAt(long, byte[], int);
    public long size();
}
-keep class dev.njzy.purevideo.player.Disc {
    public int readAt(long, byte[]);
    native <methods>;
}
-keep class dev.njzy.purevideo.player.ScreenRenderers { *; }
-keep class dev.njzy.purevideo.player.AssNativeBridge { *; }
-keep class probe.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }

# Keep SMBJ & targeted BouncyCastle JCA providers used by SMB v2/v3 auth, signing, and encryption
-keep class com.hierynomus.** { *; }
-keep class net.engio.mbassy.** { *; }
-keep class org.bouncycastle.jce.provider.BouncyCastleProvider { *; }
-keep class org.bouncycastle.jcajce.provider.symmetric.AES** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA256** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.SHA512** { *; }
-keep class org.bouncycastle.jcajce.provider.digest.MD4** { *; }
-dontwarn com.hierynomus.**
-dontwarn net.engio.mbassy.**
-dontwarn org.slf4j.**
-dontwarn javax.security.**
-dontwarn java.lang.management.**

# Keep Gson-serialized models & Kotlin data classes used in Vault persistence
-keep class dev.njzy.purevideo.core.model.** { *; }
-keep class dev.njzy.purevideo.core.offline.** { *; }
-keep class dev.njzy.purevideo.core.plugin.** { *; }
-keep class dev.njzy.purevideo.core.scene.** { *; }
-keep class * implements dev.njzy.purevideo.core.scene.CinemaScenePlugin { *; }
-keep class dev.njzy.purevideo.player.sabr.** { *; }
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,*Annotation*

# Keep PICO Spatial SDK (ECS, VideoComponent, SpatialAudioTrackExtension, Compose spatial runtime & JNI)
-keep class com.pico.spatial.** { *; }
-keep class com.pvr.** { *; }
-keep class com.bytedance.** { *; }
-dontwarn com.pico.spatial.**
-dontwarn com.pvr.**
-dontwarn com.bytedance.**

# Keep Media3 reflection targets (renderers, extractors, PGS parser, OkHttp DataSource)
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Keep OkHttp / Okio / Gson / ZXing reflection & platform probes
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class com.google.gson.** { *; }
-keep class com.google.zxing.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
-dontwarn org.bouncycastle.**

# Keep Application, Activities, and top-level spatial entry point
-keep class dev.njzy.purevideo.MainKt { *; }
-keep class dev.njzy.purevideo.platform.** { *; }

# Keep B3110 native Mono2Stereo JNI entry points and callback interfaces
-keep class com.ss.android.spatial.videoplayer.mono2stereo.** { *; }
-keep class dev.njzy.purevideo.player.stereo.AiStereoProcessor { *; }
-keep class dev.njzy.purevideo.player.stereo.AiStereoLiveStats { *; }

# Keep release-app entry points used by androidTest instrumentation
-keep class dev.njzy.purevideo.core.storage.Vault { *; }
-keep class dev.njzy.purevideo.core.source.Emby { *; }
-keep class dev.njzy.purevideo.core.source.HttpKt { *; }
-keep class dev.njzy.purevideo.player.MediaKt { *; }
-keep class dev.njzy.purevideo.player.VideoColorPolicyKt { *; }
-keep class dev.njzy.purevideo.player.HdrColorInfo { *; }
-keep class dev.njzy.purevideo.player.ShaderTransfer { *; }
-keep class dev.njzy.purevideo.ui.Rgb { *; }
-keep class dev.njzy.purevideo.ui.EdgePalette { *; }
-keep class dev.njzy.purevideo.ui.AmbientField { *; }

# Keep all native methods across all classes
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

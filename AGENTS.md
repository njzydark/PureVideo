# PureVideo — AI Engineering Handbook (`AGENTS.md`)

> Single source of truth for AI coding agents working in `PureVideo` (**`v1.0.58` / `versionCode = 158`**).
> Keep this handbook high-signal and scannable; load deep specs from `docs/` on demand.

---

## 1. Project Identity & Runtime Constraints

- **App**: `PureVideo` (`dev.njzy.purevideo`) — native spatial cinema player for **PICO Space Pro (B3110)**.
- **Platform**: Android API 35 (`minSdk = 35`, `targetSdk = 35`, `compileSdk = 35`), `arm64-v8a` only, **16 KiB ZIP & ELF `PT_LOAD` (`0x4000`) alignment mandatory** across all **16** `.so` libraries.
- **Stack**: Kotlin `2.1.20` · AGP `8.13.2` · Jetpack Compose Spatial + PICO Spatial SDK BOM `6.3.4` · Media3 `1.6.1` (`app/libs/`) · `smbj 0.14.0` · FFmpeg JNI (`SpaceIsoProbe.aar`) · `libpure.so` (`libbluray` + `libudfread`) · `libpureass.so` (static `libass 0.17.3 + harfbuzz + fribidi + freetype`) · `libpurejs.so` (QuickJS-ng v0.19.0 MIT sandboxed JS plugin engine, fetched via Gradle `:app:prepareQuickJsSource` with SHA-256 cache, zero vendored C source) · `PureMvc.aar` (sibling `SpaceMvcEngine`) · B3110 native Mono2Stereo runtime (`libmono2stereo_jni.so` / `libmono2stereo_module.so` + QNN HTP V81 runtime; model subtree auto-extracted from the current B3110 system player APK without version/hash compatibility gates; native init failure falls back to 2D playback).
- **Entry Point**: `dev.njzy.purevideo.platform.LaunchActivity` → `dev.njzy.purevideo.Main.kt` (there is **no** `.MainActivity`).
- **Signing**: Local RSA-2048 keystore via `PUREVIDEO_SIGNING_PROPS`, `local.properties` (`signing.properties=...`), or `~/.pico-signing/signing.properties` (APK Signature Scheme v3; **never** commit or print secrets).

---

## 2. Task Routing Map (`v1.0.58`)

| Task domain | Load doc first | Primary source files |
| --- | --- | --- |
| Architecture, 3-tier persistence, offline cache & notification service, in-app update compliance & modal nav stack, window sizing, sources | [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) | `Main.kt`, `platform/LaunchActivity.kt`, `core/model/Models.kt`, `core/storage/Vault.kt`, `core/offline/*`, `core/update/*`, `core/source/*`, `core/source/bili/*`, `ui/Library.kt`, `ui/UpdateUi.kt` |
| Spatial glass UI, Onboarding & Source Portal, Hero carousel, Bili 6-channel/Discover/Detail/Interactions, offline cache UI, icons/badges, glow/feather, directional pure black curtain, CaptionBar & window convergence, eye-gaze controls, keyboard shortcuts | [docs/SPATIAL_UI_AND_OPTICS.md](docs/SPATIAL_UI_AND_OPTICS.md) | `ui/Design.kt`, `ui/OnboardingPortal.kt`, `ui/Icons.kt`, `ui/CinemaBadges.kt`, `ui/Browse.kt`, `ui/BiliProfile.kt`, `ui/BiliDiscover.kt`, `ui/BiliDetail.kt`, `ui/BiliInteractions.kt`, `ui/FileBrowser.kt`, `ui/OfflineScreen.kt`, `ui/Dialogs.kt`, `ui/Cinema.kt`, `ui/Controls.kt`, `ui/SeriesWing.kt`, `ui/BiliWings.kt`, `ui/DanmakuEngine.kt`, `ui/KeyboardShortcuts.kt`, `ui/SpatialTimeline.kt`, `ui/OverlayLayout.kt`, `ui/Screen.kt`, `ui/Ambient.kt`, `ui/VignetteOverlay.kt` |
| HDR zero-copy / `RGBA16F`, B3110 DV DM v4.0 `BT.2020 + gamma 2.16`, 2D/3D MVC auto-crop lock, canonical resolution tracker, 3D MVC fast-open & hot-swap, SMB/WebDAV/Emby/Bili, `libpureass.so`, audio, headset-off auto-pause | [docs/PLAYBACK_AND_MEDIA.md](docs/PLAYBACK_AND_MEDIA.md) | `player/Media.kt`, `player/ScreenRenderers.java`, `player/VideoColorPolicy.kt`, `player/Eyes.kt`, `player/MvcPipeline.kt`, `player/MvcSource.kt`, `player/SmbDataSource.kt`, `player/Disc.kt`, `player/TrueHd.kt`, `player/AssSubtitleEngine.kt`, `player/MkvFontScanner.kt`, `player/SubtitleCharset.kt`, `player/PgsCueCache.kt`, `player/SeiStereoParser.kt`, `player/PlaybackResilience.kt`, `player/HeadsetPresenceMonitor.kt`, `probe/AuthReader.java` |
| Real-time 2D-to-3D (B3110 native Mono2Stereo), system-player model extraction, package-size and feature-off impact, HDR/feather/PhotonGlow integration, native 16 KiB relayout & release instrumentation | [docs/NATIVE_2D_TO_3D.md](docs/NATIVE_2D_TO_3D.md) | `player/stereo/AiStereoProcessor.kt`, `player/stereo/NativeMono2StereoEngine.kt`, `player/stereo/Mono2StereoModelStore.kt`, `com/ss/android/spatial/videoplayer/mono2stereo/Mono2StereoJNI.kt`, `ui/Screen.kt`, `ui/Controls.kt`, `ui/Dialogs.kt`, `AndroidManifest.xml`, `scripts/align_elf_16k.py` |
| 3D MVC native C++ demuxer / `edge264-mvc` / GLES3 renderer / MVC black-bar stabilizer | `../SpaceMvcEngine/AGENTS.md` | `SpaceMvcEngine/native/src/*` → rebuild `PureMvc.aar` → `app/libs/PureMvc.aar` |
| Dynamic JS Plugin Runtime (`libpurejs.so` QuickJS-ng MIT), PureVideo Plugin API v1 (`interactions`/`comments`/`liveChat`), Pure-Kotlin Streaming Media3 UMP/SABR transport, Dual-Wing spatial UI, standalone YouTube JS plugin (`v1.3.4`) | [docs/JS_PLUGIN_RUNTIME.md](docs/JS_PLUGIN_RUNTIME.md) | `app/src/main/cpp/pure_js_jni.c`, `core/plugin/*`, `player/sabr/*`, `ui/PluginUi.kt`, `ui/PluginCinemaWings.kt`, `plugins/youtube/*` |
| Unit tests, R8 Release build, 16 KiB/v3 gate, GitHub Actions CI/Release/Pages, `pico-cli` visual QA, cleanup | [docs/VERIFICATION_AND_RELEASE.md](docs/VERIFICATION_AND_RELEASE.md) | `scripts/verify_release.sh`, `scripts/cleanup_emulator.sh`, `.github/workflows/*`, `app/src/test/java/dev/njzy/purevideo/CoreTest.kt` |

**Project-local skills**:
- `.agents/skills/purevideo-spatial-verify/SKILL.md` — live emulator install, `pico-cli` interaction, `--spatial --size 1920x1080` visual audit, cleanup.
- `.agents/skills/purevideo-release-ship/SKILL.md` — version bump, `PureMvc.aar` sync, R8 Release verification, release upload & SHA-256 parity.
- `.agents/skills/purevideo-native-monostereo-extract/SKILL.md` — read-only B3110 system-player Mono2Stereo model/native-library extraction, 16 KiB runtime overlay, complete resource archive, and archive verification.

---

## 3. Canonical Offline Commands

```bash
# 1. JVM unit tests (428 tests across 19 suites including CoreTest / SpatialScreenGesturesTest / UpdatePolicyTest / SabrTransportTest / MediaSkipSegmentsTest / BiliHighBitrateStreamingTest / CinemaMultiWindowTest / SeekPreviewTest / BiliKeepAliveAndPlaybackStabilityTest / PluginRuntimeTest / EmbyJellyfinCompatTest / YouTubePluginContractTest / LanMediaDiscoveryTest / MainlineFixesTest / SpatialOnboardingTest / SmbServerRootTest / LanDiscoverySessionTest / PlayerControlsAutoHideTest / VaultSourceTest) + signed R8 Release APK (first run without --offline or with -Ppurevideo.quickjsArchive=... populates ~/.gradle/caches/purevideo-native/)
./gradlew :app:testReleaseUnitTest :app:assembleRelease --offline

# 1b. Keyless Release-grade PR preview APK (R8 + non-debuggable, coexisting dev.njzy.purevideo.preview)
./gradlew :app:assemblePreview --offline

# 2. Deterministic Release gate (CoreTest + aapt2 + apksigner v3 + zipalign 16 KiB + 16x .so ELF 0x4000)
bash scripts/verify_release.sh

# 3. Install & launch on local PICO emulator (PICO_Space_Pro_63 / emulator-5554)
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-release.apk
adb -s emulator-5554 shell monkey -p dev.njzy.purevideo -c android.intent.category.LAUNCHER 1

# 4. Spatial visual verification screenshot (mandatory for UI/optical/rendering edits)
pico-cli capture screenshot --spatial --size 1920x1080 --replace --out evidence/preview.png

# 5. Mandatory post-test credential & tunnel cleanup
bash scripts/cleanup_emulator.sh
```

---

## 4. Hard Invariants & B3110 Empirical Pitfalls (Do Not Violate)

### A. Spatial Graphics, Optics & Pure Black Stage
1. **`createVideoPanel` only (never `createPlane`)**: Vertical spatial video/vignette quads MUST use `MeshResource.createVideoPanel(w, h, r)`.
2. **Behind-Screen `Augment` Glow + Rounded SDF + Depth-Safe Transparent Video**:
   - B3110 proved `WindowContainer` hard-clips `SpatialView` child entities outside 2D window bounds. Mount ambient glow ONLY in the behind-screen `Augment` (`anchor = (0.5, 0.5, 0)`, `z = -36dp`, `enableMaterialBackground = false`, `computeGlowMarginDp == 0f`) driven by `PhotonGlowBitmapRenderer` using rounded-rectangle SDF (`computePhotonGlowRoundedOutDist()`, 14% outer transparent margin) and gated by `PhotonGlowRenderGate` (skip black/static frames).
   - **CRITICAL Non-Touchable Decorative `Augment` Rule (`v1.0.40`)**: Behind-screen `PhotonGlow` `Augment` extends `~230–400 dp` past every edge of the video. Without `WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`, PICO OS 6 `InputDispatcher` / `WorldSpace` routes eye-gaze rays over the inner edges of both side wings (left wing `×` & sort toggle; right wing leftmost 4 tabs) into the invisible glow window! Always mount `MakeAugmentNonTouchable()` (`Design.kt`) inside purely visual `Augment`s (`PhotonGlow`, `TimelinePreview`) so `touchableRegion = <empty>`.
   - **CRITICAL**: PICO SDK `6.3.4` `VideoMaterial(BlendingMode.TRANSPARENT)` defaults to `depthWrite = true`! Always call `material.setDepthTest(true); material.setDepthWrite(false)` on transparent video, and keep strict draw order: **behind-screen glow `Augment` (`-36dp`) → `videoEntity` (`SortAsUIElementComponent(distanceBias = -0.008f)`) → `vignetteEntity` (`z = +0.0015m, bias = -0.004f`, NO `CollisionComponent`) → subtitles/HUD (`0`)**.
   - **Never zero 3D panel corner rounding on feathering**: `computeVideoPanelCornerRadiusMeter()` clamps genuine rounded geometry to `<= 0.92 * max(cornerNorm, featherNorm * 1.15) * heightMeter` (shared by `vignetteEntity`).
3. **Single-Stage Pure Black Cinema, Directional Curtain & PICO Sphere/Texture Pitfalls (`v1.0.35`)**:
   - Host `CinemaEnvironmentStageController` in `HomePage()` (NEVER inside disposable `Cinema()`).
   - **NEVER** open a second `Stage` while one is alive (`SpatialContainerManager.findAliveStage()` leaks dual stages and locks PICO's immersion slider in `FULL_SPACE`). Use ONE `CINEMA_DIM_STAGE_ID` (`StageStyle.Mixed`) with inner 12.0m directional curtain sphere + outer 12.2m `BlendingMode.OPAQUE` `#000000` seal enabled at `shouldSealPureBlackVoidDome()` (`dim >= 0.995 && pureBlackBlend >= 0.995 && sweepProgress >= 0.999`).
   - **Empirical SDK Sphere/Texture Pitfalls**: `MeshResource.createSphere` wraps UV `v` along longitude (not latitude), and `TextureResource.create(Bitmap)` vertically flips `V` in OpenGL (`y = 0 -> v = 1`). MUST use the procedural `-Z → +Z` polar UV sphere (`buildDirectionalCurtainSphereGeometry()` + `MeshResource.createWithMeshModel`) AND `PICO_BITMAP_TEXTURE_V_FLIPPED = true` for the `4×256` triangular-dithered curtain sweep (enter front→back `760 ms`, exit back→front `680 ms`; Dimmed↔Pure Black `580 / 540 ms`).
   - Toggle hands live via `LocalStageUpperLimbRenderModelManager.setUpperLimbRenderMode(...)` (`pureBlackHideHands = false` default). On exit to Passthrough/Browse, verify `getSelfSpaceState() == SpaceState.SHARED_SPACE`.
4. **Single-Layer Neutral Smoked Glass, Multi-Density Icons & B3110 OS 6.4 Hover Clip Ordering (`v1.0.52`)**:
   - `Modifier.backgroundMaterial` wraps content once (never sibling overlay, never double-stacked, neutral charcoal `#030305`/`#020204`).
   - `.spatialHoverEffect { ... }` MUST precede `.clip`/`.background`/`.border`. Never use default white-fog `.spatialHoverEffect()` on poster cards or deprecated `Modifier.touch()`.
   - **CRITICAL B3110 OS 6.4 Eye-Gaze Hover Clipping Rule (`NodeCoordinator.invalidateLayerInteractable`)**: For any rounded/pill interactive control, ALWAYS order **`.spatialHoverEffectGroup(...)` → `.clip(shape)` → `.silentClick` / clickable** (keeping zero-size `SpatialActionBurstLayer` unclipped outside `.clip`) so PICO OS 6.4 eye-gaze highlight strictly clips to the rounded silhouette and never leaks rectangular white corners. Both `horizontalScroll(...)` and `zOffset { ... }` clip scaled children (`1.045f`) to tight layout bounds — ALWAYS add `6–10 dp` inner padding *inside* `horizontalScroll`/`zOffset` (or use non-clipping `FlowRow`).
   - Keep all **5** launcher mipmap densities (`mdpi` / `hdpi` / `xhdpi` / `xxhdpi` / `xxxhdpi` in `app/src/main/res/mipmap-*`) so B3110 native `320 dpi` (`xhdpi`) and Dock scaling never fall back to blurry/stale icons.
5. **3D Gaze Tap, Window Aspect Convergence, Zero-Jank Exit, CaptionBar Sync & Static Constraints (`v1.0.34` / `v1.0.40`)**:
   - `videoEntity` owns `CollisionComponent` (updated on resize/crop) + `InteractableComponent`, deduplicated via `shouldAcceptScreenTap()` (`240 ms`).
   - **NEVER** mutate `Modifier.windowConstraints` min/max when toggling `isPlayer` (`BOUNDARY_CHANGED` overwrites `resizeCurrentWindowContainer` ~140 ms later). Keep full `android:configChanges` on `LaunchActivity`.
   - **Window Aspect Convergence Order & Zero-Jank Player → Browse Exit**: ALWAYS execute `NonUniformResizable → resizeCurrentWindowContainer → reactive snapshotFlow convergence check (<= 16 dp, 1 retry) → UniformResizable` (`resolveWindowResizePlan` / `hasWindowResizeConverged` / `evaluatePlayerWindowAspectDrift`). **NEVER** resize window aspect while locked in `UniformResizable`, and on Player → Browse exit synchronously hold Browse mount (`waitingBrowseWindowSettle`) until `snapshotFlow` confirms native Browse bounds (~40 ms), mounting `Browse(l)` ONCE with a 150 ms reveal fade (NEVER double-mount with a post-delay `browseLayoutEpoch++` teardown).
   - **System CaptionBar Sync**: `CaptionBarType` only offers `Default` and `AutomaticHide`. Keep it synchronized with player controls (`resolvePlayerCaptionBarVisible` / `resolvePlayerCaptionBarTransitionDelayMs` `2,200 ms` idle buffer in `OverlayLayout.kt` / `Cinema.kt` / `Browse.kt`) and restore `Default` in Browse.
   - Anchor all subtitles, PGS, danmaku, bottom bar (`bottomBarOffsetY = -vertInset + 14f`), and wings to shared `computeFittedVideoRect()`.
6. **Bottom Bar Orientation, Popover Clearance & Volume Sync**:
   - Bottom `Augment` tilts **`+7°`** around `RotationAxis3D.X` (pivot `(0.5, 0, 0)`). Mount `SpatialTimelinePreviewLane` conditionally only during scrub/tap (zero permanent overhang).
   - Declare mutually exclusive popovers (`VOLUME`/`SPEED`/`SCENE`) **after** bottom bar at `z = 44dp` with `12dp` clear vertical gap. `SpatialEyeSliderRail` carries independent `±24dp` thumb hover scale.
   - Sync `AudioManager.STREAM_MUSIC` (`250ms` popover open / `800ms` idle + broadcast, player gain fixed `1.0f`). Keep series playback strictly symmetric 5-button `[SkipPrevious | Replay10 | Play/Pause | Forward10 | SkipNext]` and isolate 2D/3D screen settings via `resolveScreenSettingsVisibility()`.
7. **Top Nav, Hero Carousel & Pure Poster Wall**:
   - `48 dp` 3-island TopNavBar stays visible on Browse & Detail, hidden only in Cinema. `partitionNavLibraryNodes()` moves `> 5` libraries into `更多 ⌄` smoked-glass popover.
   - Home Hero rotates up to 5 deduplicated entries (`selectHomeHeroEntries()` + synchronized atmosphere tint + portrait blur fallback); Continue Watching shows `formatRemainingWatchTime()` below titles; posters keep zero overlay badges (`resolveCardCoverOverlays()`).

### B. HDR, Dolby Vision, 3D MVC, Audio & Persistence
8. **3-Tier Settings Persistence (`Models.kt` / `Vault.kt`)**:
   - **Tier 1 (Session-only, NEVER persisted)**: `colorMap` (`PASSTHROUGH = 2`), `autoCrop` (2D `OFF = 1`), `mvcAutoCrop` (3D `ON = 0`), `aspect` (`0`), `mode`/`swap` (re-detected via `detectStereoOnOpen`), `stereoDisparity` (`0f`, clamped `±0.15f`), `delay` (`0f`), `playSpeed` (`1.0f`, in-memory `carrySpeed` only across series episodes), `native` (`false`).
   - **Tier 2 (Per-video `PersistedVideoPrefs`)**: strictly `pos`, `audio`, `text`.
   - **Tier 3 (`GlobalCinemaPrefs` + window sizes)**: `browse_w`/`browse_h`/`screen`, `pureBlack`/`pureBlackHideHands`/`envDim`/`envTint`/`feather`/`glowEnabled`/`glow`/`corner`, `spatial`/`autoPlayNext`/`autoPauseOnDoff` (default `true`, legacy-JSON safe via `parseGlobalCinemaPrefsJson`), subtitle style, Bilibili danmaku prefs (`biliDm` scoped strictly to Bilibili), `fileViewMode`.
9. **B3110 HDR Scheme A & Dolby Vision DM v4.0 Empirical Redlines (`v1.0.36` / `v1.0.37`)**:
   - `LaunchActivity` sets `COLOR_MODE_HDR`. Default `PASSTHROUGH` bypasses `Eyes.kt` **100% zero-copy (`P010 + BT2020_PQ/HLG`)** — NEVER regress this path.
   - Pure black HDR feathering uses `VignetteOverlay.kt` front `#000000` blue-noise SDF overlay (keeps `videoEntity` zero-copy `P010`); 2D manual crop uses `VideoComponent.trimMarginRect(Rect)` zero-copy.
   - When `Eyes.kt` is active for HDR10/HLG: negotiates GLES 3.0 **`RGBA16F + SCRGB_LINEAR (0x3350)`** (`156 nit` calibrated fp32 EOTF + `62.5–1000+ nit` BT.2390 MaxRGB roll-off + `36×144` sRGB sampling FBO), preserving `uBt2020 == 0` (`resolveHdrLinearPrimaryBt2020`) non-BT.2020 PQ/HLG primary passthrough fallback so BT.709-primary PQ/HLG is never over-saturated.
   - **CRITICAL B3110 Dolby Vision Anti-Grey Redline**: Per B3110 `/vendor/etc/dolby_vision.cfg`, `c2.dolby.decoder.hevc` (DM v4.0) in `PASSTHROUGH`/`FILMIC` directly outputs **`BT.2020 + POWER gamma 2.16`** (`Tmax = 156`, 4K DV decoded at `2560×1440`, `cs = 6 (BT.2020)`), whereas `AUTO` outputs `3840×2160`, `cs = 1 (BT.709)`. When DV has spatial effects active AND `decodedOutputBt2020 == true` (`shouldUseDolbyVisionScrgbLinear`), `Eyes.kt` **MUST** negotiate **`DV_RGBA16F + SCRGB_LINEAR (0x3350)`** and run `pow(sampled, 2.16) → bt2020ToExtendedSrgbLinear()` (`uHdrLinearMode == 3`, `ShaderTransfer.DV_BT2020_SDR` for 8-bit sampling FBO / non-scRGB fallback); **NEVER** route BT.2020 DV output onto `EGL_NONE` sRGB or mis-apply PQ EOTF! Only `AUTO` (`decodedOutputBt2020 == false`) uses `DV_RGBA16F + EGL_NONE` 1:1 passthrough.
   - **B3110 Do-Nots**: Do NOT use `BT2020_PQ_EXT (0x3340)` on RGB `SurfaceRenderTexture` (raises black floor `p0: 0→3.4`); do NOT use `BT2020_LINEAR (0x333F)` over `SCRGB_LINEAR` (worse wide-gamut MAE); do NOT rely on `MeshModel.colors` vertex alpha (ignored by `VideoMaterial`); do NOT replace `PhotonGlowBitmapRenderer` with `RAW_AND_BLURRED` `Blurred`.
   - Qualcomm `c2.qti.*` hardware SDR mode (`AUTO`) applies `ShaderTransfer.HW_SDR_LIFT`; native DV DM v4.0 skips `HW_SDR_LIFT`; DV P8.1 falls back to HEVC Main10 HDR10 where DV decoder is unavailable.
10. **2D & 3D MVC Auto-Crop Anti-Flicker Lock & Canonical Resolution (`v1.0.37` / `v1.0.38`)**:
    - **2D `Eyes.kt` Auto-Crop**: `36×144` sampling FBO on monotonic `~5.5 Hz (>= 180 ms)` clock, outlier (~7%) & centered-subtitle flank sampling, canonical aspect snapping (`2.00/2.20/2.39/2.76` & `3:2/4:3/1:1`), `BlackBarStabilizer` (`initialConfirmMs = 2.2s`, anti-deepening once locked `>= 7%`, dual-side lit IMAX unlock `shrinkConfirmMs = 3.5s`, mandatory `10s` cooldown), and `initialActive` inheritance across `Eyes` rebuilds.
    - **3D MVC `SpaceMvcEngine` (`PureMvc.aar`) Auto-Crop**: `detectLetterboxYuv420()` MUST return **`false`** on asymmetric/dark/ambiguous frames to hold the previous crop — **NEVER return `0.0f`** (which caused instant full-screen flicker). Applies outlier + subtitle-flank tolerance, `2.40:1 (0.128f)`/`2.20:1`/`2.00:1` snapping, anti-deepening, 18-sample (`~3.0s`) IMAX unlock, and `~9s` (`220 frames` & `9000 ms`) cooldown.
    - **Resolution Single Source of Truth (`VideoColorPolicy.kt` / `Cinema.kt` / `Controls.kt`)**: Use `VideoResolutionTracker`, `resolveCanonicalVideoDimensions()`, `formatVideoResolutionBadge()`, and `formatVideoSourceInfo()` to separate source resolution from decoder output resolution across `8K/4K/2K/1080P/720P` (including cropped 2.39:1 widescreen). Example: 4K DV decoded at `2560×1440` displays `4K` on bottom bar and `3840 × 2160（解码输出 2560×1440）` in right diagnostics.
11. **3D MVC Fast-Open, 0ms Hot-Swap & Native Alignment**:
    - `resolveDisc()` prewarms `MvcDiscEngine(src, decoderThreads = 0)` once into `PrewarmedMvcRegistry` (60s TTL, explicit release on cancel/2D/dispose) so `MvcPlaybackSession` starts with `open_ms = 0`.
    - `shouldUseTransparentVideoMaterial()` stays `true` for `isMvc3d == true`, and `Cinema.kt` keeps `MvcPlaybackSession` alive across Surface swaps via `updateSurface()` → 0 ms feather/glow toggle.
    - `AuthReader` uses bounded `256 KiB` random-probe window (no 12 MiB read-ahead on random small seeks `<= 256 KiB`).
    - **3D Blu-ray SSIF & Open-GOP Seek Redlines (`v1.0.40`, `SpaceMvcEngine/bdav_demuxer.cpp` + `SmbDataSource.kt`)**:
      - `probeFirstPtsAtOffset()` MUST match **BOTH `baseVideoPid_ (0x1011)` AND `depVideoPid_ (0x1012)`** (never `basePid` alone, or binary search hits 1.5–4 MiB DEP-only extents and discards the right half of the disc); back up `4.5 MiB` (`768` aligned units on real discs) so the preceding DEP extent is included on Frame 1.
      - Commercial 3D Blu-ray discs use **Open-GOP Random Access Points** (`SPS (7)` + `recovery_point SEI (6)` + non-IDR `I-slice (1)`), NOT `IDR (5)`! `splitAnnexBToAu()` MUST recognize `nalType == 5 || nalType == 7 || hasRecoveryPointSei()`, with a `3 s / 300 AU` anti-hang guard in `waitingForIdr_`.
      - On SMB Seek, call `SmbMvcBlockSource.cancelPrefetchOnSeek()` to drop stale sequential prefetches without wiping the warm 32 MiB LRU cache.
    - All 16 `arm64-v8a` `.so` files MUST keep `PT_LOAD 0x4000` (`PureMvc.aar` first + `pickFirsts` for `libedge264mvc.so`, `-Wl,-z,max-page-size=16384` in CMake including `libpurejs.so`, `scripts/align_elf_16k.py` for `libmono2stereo_{jni,module}.so`). Native 3D MVC edits belong in `../SpaceMvcEngine`.
12. **PICO Spatial Audio Main-Thread Rule, Headset-Off Auto-Pause & Emby Media Hygiene (`v1.0.36`)**:
    - **Spatial Audio**: NEVER call `Entity.isValid()`, `attachToEntityWithBuilder()`, `attachToEntityWithAudioTrack()`, or `release()` off Android Main Thread. Attach synchronously on Main Thread before `AudioTrack.Builder.build()`, call `enableSpatialAudio(true, track)` right after `build()`, and wait for `entityInScene == true`. Default `AUTO (0)` and explicit `AMBIENT (3)` both prefer `AMBIENT` cinema surround (`AMBIENT → OBJECT → CHANNEL → PLAIN_PCM`) so 2.0 stereo and 5.1/7.1 tracks stay consistent without loudness swings. BDAV `0x85` DTS-HD MA goes through `DtsHdFramer`.
    - **Headset-Off Auto-Pause (`HeadsetPresenceMonitor.kt`)**: **FORBID** auto-pausing on `Lifecycle.Event.ON_STOP` or `SpatialContainerStateEvent.ON_UNSTAGED` (opening another app in passthrough `SHARED_SPACE` would falsely pause; `ON_STOP` only saves progress). Trigger auto-pause ONLY on `Sensor.TYPE_PROXIMITY` (`450 ms` debounce after observing `NEAR`) and `Intent.ACTION_SCREEN_OFF`.
    - **Emby Theme Music & Merged Anime Covers (`Emby.kt` / `Http.kt` / `Browse.kt`)**: Query `ThemeMedia` with `EnableThemeSongs=true&EnableThemeVideos=true`, support `ThemeVideosResult`, extract & hide faux `theme.strm`/`theme.mp3` episodes (`isEmbyFauxThemeEpisode` / `extractEmbyThemeFromRawEpisodes`), strip auth headers on cross-origin 302 redirects (`secureRedirectInterceptor`); fallback missing merged-library Series `ImageTags` to Season/Series artwork (`resolveEmbySeriesFallbackArtwork` + `fillMissingSeriesArtwork`) and decode covers via Android 16 `ImageDecoder.decodeBitmap` (`ALLOCATOR_SOFTWARE`) with `BitmapFactory` fallback.
13. **Bilibili Modular Core & B3110 Playback Failure Redlines (`v1.0.40`, `core/source/bili/*` / `ui/Cinema.kt`)**:
    - **CRITICAL Media3 `HevcConfig.parseImpl:162` Crash on Bilibili SDR `hev1`**: Media3's `HevcConfig.parseImpl` throws `IndexOutOfBoundsException: index (0) must be less than size (0)` when `vpsData.layerInfos` is empty on Bilibili SDR `hev1` DASH streams, causing infinite reconnect loops if misclassified as network failure. `BiliCdnSelector.kt` & `BiliPlayUrl.kt` **MUST** prioritize **`AVC (7) > AV1 (13) > HEVC (12)`** on SDR tiers (`HDR10/DV` tiers still prioritize 10-bit `HEVC/DV`), and `Cinema.kt`'s `isContainerOrDecodeFallbackError()` **MUST** catch `UnexpectedLoaderException(IndexOutOfBoundsException / ParserException)` to fall back immediately to another codec/stream instead of retrying the same broken stream.
    - **Bilibili API Hygiene**: **NEVER** send `drm_tech_type=2` on `pgc/player/web/v2/playurl` (triggers DRM-gated failures) or `gaia_source=view-card` on `wbi/playurl`; for Discover zones (`BiliFeed.kt`), **NEVER** call deprecated `x/web-interface/dynamic/region` (returns `-404` on all 20 zones) — use `x/web-interface/ranking/v2` + `x/web-interface/newlist` dual resolver; for Live (`BiliLive.kt`), keep WBI signing + `-352` self-heal; keep `ResilientChunkedDataSource` multi-CDN failover (`isChunkFailoverEligible`).
    - **90 Hz VSync Danmaku & Multi-Window Keyboard Bridge (`v1.0.39`)**: Never read `a.time` directly in `Cinema()` composition (use `derivedStateOf` + `DanmakuPlayheadClock` in `BiliDanmakuOverlay` draw phase); attach `AttachKeyboardShortcutWindowBridge()` to all interactive `Augment`/`ObsidianSheet` windows with strict `hasWindowFocus()` & 3-layer IME isolation.
14. **Native Mono2Stereo 2D-to-3D Pipeline (`v1.0.43`)**:
    - **Single process-wide native runtime**: `NativeMono2StereoRuntime` initializes the QNN/Mono2Stereo pipeline once. On B3110 it resolves `com.picoxr.videoplayer` via PackageManager (fallback `/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk`), copies the current `assets/mono2stereo/` subtree verbatim into `filesDir/mono2stereo/` (source snapshot in `mono2stereo.source` refreshes the cache after system updates; no fixed model version, file list, or SHA-256 gate), and swaps only the attached SBS output surface/session across 2D→3D toggles. No model assets are bundled in the APK. A native init failure reports to `Cinema.kt`, disables `aiStereoEnabled`, restores normal 2D rendering, and shows `2D 转 3D 开启失败，已恢复 2D 播放`. Data path: Media3/MediaCodec → `ImageReader(PIXEL_FORMAT_PRIVATE, HardwareBuffer)` → `Mono2StereoJNI` → `SurfaceTexture` (full-width DIRECT_3D SBS) → `AiStereoProcessor` GLES3 post-process → PICO `SurfaceRenderTexture`.
    - **No ZipDepth/ONNX/old pack**: `ZipDepthEngine`, `DepthStabilizer`, `AiStereoPackManager` and ONNX Runtime are gone. Never reintroduce them or external model downloads. Bundled `.so` files live in `app/src/main/jniLibs/arm64-v8a/`.
    - **Tier & visibility contract**: `aiStereoEnabled` is Tier 1 (always resets OFF on every video open); `aiStereoFeatureEnabled` and `aiStereoStrength` are Tier 3. Right-drawer strengths `柔和 / 标准 / 强烈` map to native stereo mode `1 / 2 / 3` (`resolveNativeStereoMode`). Only non-MVC 2D Media3 playback is eligible (`!isMvc3d && !p.native && p.mode == "2D"`).
    - **Decode & frame-rate policy**: `resolveMono2StereoDecodePlan` rejects any side `> 4096` or `>= 16,777,216` pixels, scales `> 30 fps` sources with short side `> 1440` down to short side `1440`, and doubles width for SBS. Keep `resolveMono2StereoAlgorithmFrameRate` sign semantics (`DECODER_TRACK` positive, `TIMESTAMP_STATISTICS` negative, unknown `-30`, capped at `60`) and the metadata JSON fields (`display_timestamp`, `source_frame_rate`, `crop_rect`, `data_space`, `hdr`, static metadata).
    - **HDR + PureVideo optics redline**: Preserve `RGBA16F + SCRGB_LINEAR (0x3350)` for HDR10/HLG, Dolby Vision DM v4.0 `BT.2020 Power-2.16 → extended linear scRGB`, and `RGBA8` for SDR; run per-eye crop, BT.2390/tone mapping, feathering, rounded-corner SDF, `24×14` ambient field and PhotonGlow on the final SBS frame. Never bypass or regress HDR to make 2D-to-3D pass.
    - **16 KiB relayout & release testing**: `scripts/align_elf_16k.py` only handles three-`PT_LOAD` `libmono2stereo_{jni,module}.so`, patches ADRP/dynamic/symbol/relocation addresses by whole 4 KiB pages, and **must remain idempotent** (already-aligned files skipped byte-for-byte). `testBuildType = "release"` + `testProguardFiles` keep release instrumentation on the signed R8 app; verify on B3110 with `adb install -r` (formal `dev.njzy.purevideo`, never uninstall or clear app data, never use a debug build for user-state testing).
15. **Media3 `SabrMediaPeriod` `CompositeSequenceableLoader` Anti-Busy-Spin & Frame-Rate Redlines (`player/sabr/*`)**:
    - **CRITICAL `continueLoading()` In-Flight Contract (`SabrMediaSource.kt` → `tryAcquireSabrFetchSlot`)**: Whenever external WebVTT subtitles are merged with `SabrMediaSource`, Media3 `MergingMediaPeriod` wraps loaders in `CompositeSequenceableLoader`, whose `do { ... } while (madeProgressThisIteration)` loop immediately re-invokes `continueLoading()` whenever it returns `true`. `SabrMediaPeriod.continueLoading()` **MUST** pass `queuePendingIfBusy = false` and **MUST return `false` when `loading == true`** (ONLY `seekToUs()` sets `queuePendingIfBusy = true` while still returning `false`). Returning `true` while an HTTP fetch is in flight traps `ExoPlayer:Playback` in a 100%-CPU busy-spin for the entire HTTP RTT (`200–486 ms`), causing `AudioTrack` underruns and dropped frames on every SABR refill.
    - **Zero-Allocation Hot Path & `Format.frameRate` Enrichment**: Keep `SabrSession.isTrackEnded()` on its cached `videoTracker`/`audioTracker` integer-`itag` fast path (no `SabrFormatId.key()` `StringBuilder`/`HashMap` allocations on `getBufferedPositionUs()`), and keep `SabrEnrichingTrackOutput` / `enrichSabrExtractedFormat()` injecting `PluginFormatSpec.fps` so `MediaCodecVideoRenderer` reports accurate frame rates to `Surface.setFrameRate()`.

### C. Verification, Tooling & Security
16. **Visual Gate & `pico-cli` Quirks**: Visually inspect `1920×1080 --spatial` screenshots for every affected UI/optical/rendering change. Re-run `pico-cli interact query` before every `set_text` (`action-id 2097152`); toggles report `role == "开关"`, click is `16`, scroll is `4096`.
17. **Zero Secret Leakage**: Never log, print, screenshot, or commit IPs, device serials, server credentials, tokens, cookies, local user paths, or signing secrets. Always run `bash scripts/cleanup_emulator.sh` after any live emulator session; on B3110 real hardware only restore temporary test settings (stayon/deviceidle/netpolicy) and never `pm clear`.

---

## 5. Definition of Done

- [ ] Changes cleanly scoped; `./gradlew :app:testReleaseUnitTest :app:assembleRelease --offline` 100% PASS (**428 tests**).
- [ ] `bash scripts/verify_release.sh` PASS (release `CoreTest`, v3 signature, 16 KiB ZIP, all 16 `.so` `PT_LOAD 0x4000`, 5 launcher mipmap densities intact).
- [ ] Real spatial screenshots (`--spatial --size 1920x1080`) inspected when UI/optics/rendering changed; `bash scripts/cleanup_emulator.sh` executed after emulator runs.
- [ ] On version release: bump `versionCode`/`versionName` (`app/build.gradle.kts`, `Dialogs.kt`, `Http.kt`), verify APK byte-size + SHA-256 parity (or tag `vX.Y.Z` for `.github/workflows/release.yml`), and update `REPORT.md` + `docs/CHANGELOG.md`.

---

<!-- pico-cli:plugin-context:pico-spatial-agentic-tools:start -->
## Plugin Context

### Spatial Accessibility Runtime Fast Path

For gameplay or a business goal, load the `spatial-accessibility` Skill directly.
Reject requests requiring real-time reactions before code, device queries or dispatch.
Unknown scenes fail closed. A supplied source-proven static initial state uses one goal
call without an extra setup query; cosmetic NPC movement alone does not reject the task.

For a clear single action, when project instructions already declare the CLI entry, device,
package, target and action arguments, use this fast path:
- execute exactly one declared `interact act` command, one `interact route` command for a
  Contract-declared cross-surface target, or one `interact batch` command for multiple
  ordered actions;
- do not read additional plugin context, invoke a Skill, inspect source, query first, call
  `--help`, or repeat a performed mutation;
- use `--action <string-key>` and `--arguments '<json-object>'`; never use `--args`,
  `--key`, or put JSON after `--action`;
- append `--refresh never --compact --format json` for local transform actions;
- return dispatch results separately from application goal completion; `performed` is not
  completion evidence.

Exact single-action shape:

```bash
pico-cli interact act --device <serial> --package <package> \
  --semantic-id <semantic-id> --action <string-key> \
  --arguments '<json-object>' --refresh never --compact --format json
```

Exact cross-surface shape:

```bash
pico-cli interact route --device <serial> --project <app-project> \
  --component <contract-id> --action <string-key> \
  --arguments '<json-object>' --compact --format json
```

For development, authoring, audit, unknown targets or arguments, ambiguity, or runtime failure, read `./PICO-SPATIAL-AGENTIC-TOOLS.AGENTS.md` for the full PICO Spatial plugin guidance.
<!-- pico-cli:plugin-context:pico-spatial-agentic-tools:end -->

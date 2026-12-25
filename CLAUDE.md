# CLAUDE.md

This repository uses **[AGENTS.md](./AGENTS.md)** as its single source of truth for AI agent instructions, task routing, canonical offline build/test/release commands, and PICO Space Pro (`B3110`) hard invariants (**`v1.0.42` / `versionCode = 142`**; `feat/realtime-2d-to-3d-native` contains the unreleased native Mono2Stereo 2D-to-3D integration).

Read [AGENTS.md](./AGENTS.md) first, then load only the topic doc you need under [`docs/`](./docs/):
- [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) — module boundaries, 15 native `.so` libs, 3-tier persistence, offline cache, dual window sizing & convergence, native Mono2Stereo pipeline
- [docs/SPATIAL_UI_AND_OPTICS.md](./docs/SPATIAL_UI_AND_OPTICS.md) — smoked glass, Hero carousel, Bili Discover/Detail/Interactions, brand/cinema badges, 5-density icons, directional pure black curtain, CaptionBar sync, behind-screen non-touchable glow, zero-jank window transition, eye-gaze controls & keyboard shortcuts
- [docs/PLAYBACK_AND_MEDIA.md](./docs/PLAYBACK_AND_MEDIA.md) — HDR zero-copy / `RGBA16F`, B3110 DV DM v4.0 (`BT.2020 + gamma 2.16`), native Mono2Stereo 2D-to-3D with HDR/feather/PhotonGlow post-processing, 2D/3D MVC auto-crop lock, canonical resolution tracker, headset-off auto-pause, Emby theme/covers, `libpureass.so`, 90 Hz danmaku, Bilibili modular core & Media3 `HevcConfig` crash redline, optimistic seek & buffering speed HUD
- [docs/NATIVE_2D_TO_3D.md](./docs/NATIVE_2D_TO_3D.md) — native Mono2Stereo 2D-to-3D implementation plan, package-size impact, when-off lifecycle, HDR/feather/PhotonGlow integration and verification boundaries
- [docs/VERIFICATION_AND_RELEASE.md](./docs/VERIFICATION_AND_RELEASE.md) — 159 release JVM unit tests, release instrumentation (`testBuildType = "release"`), 16 KiB + v3 gate, GitHub Actions CI/Release/Pages, `pico-cli` spatial verification, cleanup rules
- [docs/CHANGELOG.md](./docs/CHANGELOG.md) · [REPORT.md](./REPORT.md) — full version archive and current release report

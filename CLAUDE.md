# CLAUDE.md

This repository uses **[AGENTS.md](./AGENTS.md)** as its single source of truth for AI agent instructions, task routing, canonical offline build/test/release commands, and PICO Space Pro (`B3110`) hard invariants (**`v1.0.58` / `versionCode = 158`**).

Read [AGENTS.md](./AGENTS.md) first, then load only the topic doc you need under [`docs/`](./docs/):
- [docs/ARCHITECTURE.md](./docs/ARCHITECTURE.md) — module boundaries, 16 native `.so` libs, 3-tier persistence, offline cache, dual window sizing & convergence, native Mono2Stereo pipeline
- [docs/JS_PLUGIN_RUNTIME.md](./docs/JS_PLUGIN_RUNTIME.md) — dynamic JS plugin runtime (`libpurejs.so` QuickJS-ng MIT), sandbox host bridge, PureVideo Plugin API v1, pure-Kotlin Media3 UMP/SABR transport & standalone YouTube JS plugin (`v1.3.4`)
- [docs/SPATIAL_UI_AND_OPTICS.md](./docs/SPATIAL_UI_AND_OPTICS.md) — smoked glass, Hero carousel, Bili Discover/Detail/Interactions, brand/cinema badges, 5-density icons, directional pure black curtain, CaptionBar sync, behind-screen non-touchable glow, zero-jank window transition, eye-gaze controls & keyboard shortcuts
- [docs/PLAYBACK_AND_MEDIA.md](./docs/PLAYBACK_AND_MEDIA.md) — HDR zero-copy / `RGBA16F`, B3110 DV DM v4.0 (`BT.2020 + gamma 2.16`), native Mono2Stereo 2D-to-3D with HDR/feather/PhotonGlow post-processing, 2D/3D MVC auto-crop lock, canonical resolution tracker, headset-off auto-pause, Emby theme/covers, `libpureass.so`, 90 Hz danmaku, Bilibili modular core & Media3 `HevcConfig` crash redline, optimistic seek & buffering speed HUD
- [docs/NATIVE_2D_TO_3D.md](./docs/NATIVE_2D_TO_3D.md) — native Mono2Stereo 2D-to-3D implementation plan, package-size impact, when-off lifecycle, HDR/feather/PhotonGlow integration and verification boundaries
- [docs/VERIFICATION_AND_RELEASE.md](./docs/VERIFICATION_AND_RELEASE.md) — 428 release JVM unit tests, Vibe Lab keyless permission compliance gate, release instrumentation (`testBuildType = "release"`), 16 KiB + v3 gate, GitHub Actions CI/Release/Pages (`latest.json`), `pico-cli` spatial verification, cleanup rules
- [docs/CHANGELOG.md](./docs/CHANGELOG.md) · [REPORT.md](./REPORT.md) — full version archive and current release report

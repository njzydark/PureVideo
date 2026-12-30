# YouTube Plugin for PureVideo (`plugins/youtube`)

Standalone, hot-updatable JavaScript source plugin for **PureVideo Plugin API v1** running inside PureVideo's sandboxed QuickJS-ng (`MIT`) runtime.

## Features
- **Zero Hardcoded Secrets (`v1.3.2`) — Dual Auth + Guest Mode + Dynamic BotGuard Key**:
  - Zero hardcoded Google OAuth secrets AND zero hardcoded Google API keys (`AIza...`): both TV OAuth client credentials and BotGuard `X-Goog-Api-Key` are extracted dynamically at runtime from YouTube's official web/TV JS bundles.
  - **Phone QR / Device Code OAuth (`device_code`, Default)**: Dynamically extracts YouTube TV's public OAuth client config from `https://www.youtube.com/tv` + TV JS bundle (`kabuki`), requests `oauth2.googleapis.com/device/code` (`www.google.com/device`), polls `oauth2.googleapis.com/token` (handling `authorization_pending` / `slow_down` / `expired_token` / `access_denied`), fetches account profile via `account/accounts_list`, encrypts tokens inside PureVideo's `Vault`, and silently refreshes `access_token` 120s before expiry.
  - **Secure WebView Login (`webview`, Alternate)**: One-tap switch inside the `FLAG_SECURE` login sheet (`SAPISIDHASH` + AES-GCM encrypted cookie storage).
  - **Guest Mode**: Full browsing (recommendations, live streams, search, channel, detail) and 4K HDR playback via BotGuard `PoToken` + QuickJS `base.js` solver; when an egress IP triggers YouTube's guest `LOGIN_REQUIRED` anti-bot check, surfaces a clean Chinese guidance message with a one-tap **`扫码登录`** CTA button.
- **Real BotGuard `PoToken` + QuickJS-ng `base.js` Solver**:
  - Mints and caches real BotGuard `PoToken`s via the host's warm offscreen WebView (`window.ytAtN` primary with `window.yt.config_` + cached interpreter JS, `Waa/Create` fallback, `Waa/GenerateIT` minting, and fast degraded-token guard; skipped upfront in OAuth `TVHTML5` mode for instant ~1.2s startup).
  - Deciphers both query `?n=` / `signatureCipher` and live path-segment `/n/.../` directly inside QuickJS-ng (`libpurejs.so`) using an O(N) zero-backtracking string-pool XOR solver (~0.9s on live 3.4 MB `base.js`).
- **Full Spatial Browse, Top Subscriptions Tab, HD Covers & Personal Rail**:
  - **HD Covers & Avatars**: Upgrades card thumbnails to `hq720.jpg` (`1280×720`) with automatic original-URL `artFallback`, detail banners to `maxresdefault.jpg`, and avatars to `=s240`.
  - **推荐 (`home`)**: Personalized `TVHTML5` `default` feed when OAuth-signed-in, pull-to-refresh / 换一换 swap-batch deduplication, and automatic guest showcase fallback.
  - **订阅 (`subscriptions`, Logged-in Top Tab)**: Direct top-bar access (`[推荐 | 订阅 | 直播 | 我的]`) with `[最新动态 | 已订阅频道]` sub-filters (`TVHTML5` `FEsubscriptions` `reloadContinuationData` & channel list).
  - **直播 (`live`)**: 8 live category filters (`全部 | 中文 | 游戏 | 新闻 | 音乐 | 科技 | 风景 | 体育`) with pull-to-refresh rotation (`seenIds` filtering + curated live query rotation), plus real-time `UMP_SABR` (fMP4 AV1/H.264 & 4K60 WebM VP9/Opus with automatic repeated `EBML+Segment` header stripping and clean `● LIVE` bottom bar metadata) & `HLS` playback.
  - **搜索 (`search`)**: Videos and Channels with infinite continuation pagination.
  - **频道 (`getChannel`)**: Channel header with avatar, subscriber count, live **`订阅 / 已订阅`** toggle, and uploads grid.
  - **详情 (`getDetail`)**: HD `maxresdefault` cover, creator chip with inline subscribe, Bilibili-parity **`点赞` (with unclipped 3D particle burst) / `稍后再看`** action pills, expandable full description (`ExpandableDetailDescription`), resume/restart actions, horizontal related recommendations, 4-card hot comment preview row, and a full **`ObsidianSheet` spatial comments modal** (`查看全部评论`, `热门`/`最新` segmented control, comment like burst via `like_comment`, pinned/creator badges, expandable sub-replies, infinite pagination).
  - **我的 (`me`)**: Unauthenticated guest mode shows a minimal centered sign-in prompt (no redundant left rail, matching PureVideo `v1.0.52` Bilibili). Once logged in (via QR Device Code OAuth or WebView), mounts the floating left spatial rail (`BrowseLeftRailAugment` with `220 dp` dual-window clearance) covering **历史记录** (with cloud resume progress), **订阅** (最新动态 + 已订阅频道), and **稍后再看**.
- **Bilibili `v1.0.52`-Parity Spatial Dual Wings, Auto-Next & Live Floating Danmaku**:
  - **Persistent VOD Dual Wings + Decoupled Bottom Bar**: Bottom bar **`展开双翼 / 收起双翼`** persists across videos (`pluginDualWings`) and opens the concave **Left Wing (`详情`: creator/subscribe, like burst/watch-later, collapsible description, clickable related HD videos)** alongside the concave **Right Wing (`评论`: segmented `热门`/`最新` threaded comments, per-comment like burst, sub-replies & `诊断` decoder telemetry)**; tapping the screen toggles ONLY the bottom control bar while keeping both wings pinned.
  - **5-Second Pre-End Auto-Next Countdown**: Reuses PureVideo's exact Bilibili `v1.0.52` bottom-right 5s countdown card (`即将播放相关推荐 · Xs` with **`立即播放`** / **`取消`**) and seamless next-video advance (silently preloading related recommendations; automatically disabled for `isLive == true`).
  - **Live Top Danmaku & Left Chat Wing**: Live streams keep 90 Hz top-of-screen floating spatial danmaku (`DanmakuEngine`) enabled by default (`live_chat/get_live_chat`, SuperChat highlights, custom sticker slug stripping while preserving Unicode emoji) and offer a **`实时弹幕流`** Left Wing with a **`画面开 / 仅侧边`** toggle pill.
- **Hardware-Preferred 4K HDR Multi-Codec Playback & Progress Sync**:
  - Inspects `purevideo.runtime.info().hardwareCodecs` to prefer hardware-accelerated 4K60 HDR10/HLG tracks (**VP9.2 / AV1 / H.264** + **Opus / AAC**) over CPU software decoding, paired with PureVideo's O(N) streaming 8 KiB slab-pooled `SabrMediaSource` (`Format.frameRate` enrichment, zero-spin `CompositeSequenceableLoader` contract when merged with external WebVTT captions, zero-allocation `isTrackEnded()` hot path — B3110 verified `0` hitches, `0` rebuffers, `0` audio underruns, `0` dropped frames across sustained 4K HLG refills).
  - Strictly isolates OAuth Bearer (`TVHTML5` native OAuth client + `WEB` Bearer / guest `PoToken` SABR fallback, keeping CDN `googlevideo.com` headers credential-free) from WebView Cookie (`SAPISIDHASH`) sessions, with seamless fallback to Direct Dual-Stream, Progressive, and Live HLS, official WebVTT captions, in-session quality switching (preserving position and pause state), and authenticated watchtime sync (`st <= et`) back to YouTube history.

## Declared Network Permissions (`allowedDomains`)
- `www.youtube.com`, `youtube.com`, `m.youtube.com`, `youtubei.googleapis.com`, `oauth2.googleapis.com`, `jnn-pa.googleapis.com`, `www.gstatic.com`, `www.google.com`, `accounts.google.com`, `googlevideo.com`, `ytimg.com`, `ggpht.com`

## Packaging & Hot-Update
Run the deterministic packager after editing `plugin.js` or `manifest.json`:

```bash
python3 plugins/youtube/package.py
```

This computes the SHA-256 of `plugin.js`, updates `manifest.json`, writes `plugins/youtube/dist/youtube.pvplugin.json`, and syncs the catalog bundle at `app/src/main/assets/plugin_catalog/youtube.pvplugin.json`.

# PureVideo 动态 JS 插件底座与 Media3 UMP/SABR 传输架构（`docs/JS_PLUGIN_RUNTIME.md`）

> 适用于 `feat/js-plugin-runtime-youtube`（基于 PureVideo `v1.0.56`）。

---

## 1. 架构总览

PureVideo 采用 **动态 JS 插件底座 + 纯 Kotlin Jetpack Media3 UMP/SABR 传输层 + 独立可热更 JS 插件** 架构：
- **核心层 100% 平台无关**：Android / Kotlin 主程序不硬编码任何第三方流媒体协议、API 参数或 OAuth 密钥；所有站点的发现、搜索、频道、详情、鉴权与流解析均由独立 JS 插件驱动，可热更新与一键彻底卸载。
- **GPL-3.0 协议兼容与 16 KiB 对齐**：彻底规避老旧 ExoPlayer 2、RxJava 2、SmartTube 递归子模块与 EPL-1.0 的 J2V8，全面复用 PureVideo 现有 **Jetpack Media3 `1.6.1`** 与 **QuickJS-ng `v0.19.0`（MIT）**。
- **零第三方 C 源码入库**：QuickJS-ng 通过 Gradle 锁版本 + SHA-256 校验自动拉取官方 `quickjs-amalgam.zip` 缓存编译，不污染仓库历史与 PR diff。

```mermaid
flowchart LR
    UI["空间 UI (Onboarding / Browse / PluginUi / PluginCinemaWings / Cinema / Controls)"] --> PM["PluginManager (安装 · SHA-256 校验 · 热更新 · 彻底卸载)"]
    PM --> RT["PluginRuntime (PureVideo Plugin API v1 JSON 契约 · 互动/评论/实时弹幕)"]
    RT --> QJS["libpurejs.so (QuickJS-ng v0.19.0 MIT · Gradle SHA-256 拉取 · 16 KiB PT_LOAD)"]
    QJS <--> HB["PureVideoHostBridge (域名白名单 · Vault AES-GCM · Crypto · 硬件解码能力 · 常驻隐身 WebView · 日志脱敏)"]
    PM --> Media["Media.kt (Jetpack Media3 1.6.1)"]
    Media --> Direct["DUAL_STREAM / PROGRESSIVE / HLS / DASH"]
    Media --> SABR["player/sabr/* (流式 O(N) UMP · 8 KiB Slab Pipe · 后台提取线程 · SabrMediaSource)"]
```

---

## 2. 原生 JS 引擎构建与缓存（`libpurejs.so` · QuickJS-ng `v0.19.0` MIT）

### 2.1 Gradle 锁版本自动拉取与离线缓存（零源码入库）
- [app/build.gradle.kts](../app/build.gradle.kts) 注册 `:app:prepareQuickJsSource` 任务：
  - 拉取 QuickJS-ng `v0.19.0` 官方不可变 Release 附件 `quickjs-amalgam.zip`（`572 KiB`）；
  - 强制校验 SHA-256：`755a7a2f1c432402e31d7b7e903be09ce30d73a3be6ed4c9f219e1c0621946c7`；
  - 缓存于 `~/.gradle/caches/purevideo-native/quickjs-ng-v0.19.0-amalgam.zip`（首次拉取后全流程支持 `--offline` 离线构建，也支持通过环境变量 `PUREVIDEO_QUICKJS_ARCHIVE` 或 `-Ppurevideo.quickjsArchive=<路径>` 指向本地离线归档）；
  - 解压 `quickjs-amalgam.c` 与 `quickjs.h` 到 `app/build/generated/quickjs-ng/v0.19.0/`（位于 Git 忽略目录）。
- 任务依赖自动绑定：
  - 所有 `configureCMake*` 与 `buildCMake*` 任务依赖 `:app:prepareQuickJsSource` 并注入 `-DPUREVIDEO_QUICKJS_DIR=...`（即使 CI 命中 `app/.cxx` 缓存跳过配置阶段，仍保证头文件与 amalgamation 源码就绪）；
  - 所有 JVM `Test` 任务依赖 `:app:prepareQuickJsSource` 并注入系统属性 `-Dpurevideo.quickjs.dir=...`。

### 2.2 Android NDK 与 JVM 单测编译
- [app/src/main/cpp/CMakeLists.txt](../app/src/main/cpp/CMakeLists.txt) 编译 `pure_js_jni.c + quickjs-amalgam.c`（**不定义 `QJS_BUILD_LIBC`**，零文件系统/进程能力暴露），启用 `-std=c11 -Os -g0 -ffunction-sections -fdata-sections -fvisibility=hidden` 与 `-Wl,-z,max-page-size=16384 -Wl,--gc-sections -Wl,-s`：
  - `arm64-v8a` 产物 `libpurejs.so` 仅 **`~767 KiB`**（`785,312` bytes），`PT_LOAD` 严格 `0x4000` 对齐；
  - MIT 许可证正文留存于 [`licenses/QuickJS-ng.txt`](../licenses/QuickJS-ng.txt)。
- [core/plugin/JsEngine.kt](../app/src/main/java/dev/njzy/purevideo/core/plugin/JsEngine.kt)：
  - 运行时配置 `96 MiB` 堆上限 / `4 MiB` 栈上限与单调时钟中断超时守卫（可流畅在 ~0.9s 内执行 3.4 MB 真实播放器脚本），并排空微任务 / Promise 队列；
  - 线程亲和绑定单线程工作器 `PureVideo-QuickJS`；
  - 在 JVM 单元测试环境下自动调用本机 `cc` 编译同一份 `pure_js_jni.c + quickjs-amalgam.c` 为 `libpurejs_host.{dylib,so}`，让所有插件契约测试直接在真实 QuickJS-ng 引擎上运行。

---

## 3. 沙箱安全模型与宿主桥接（`PureVideoHostBridge`）

每个 `(pluginId, sourceId)` 实例拥有完全隔离的桥接上下文（[core/plugin/PureVideoHostBridge.kt](../app/src/main/java/dev/njzy/purevideo/core/plugin/PureVideoHostBridge.kt)）：

- **`purevideo.http.request(...)`**：
  - 复用 PureVideo `OkHttpClient`；
  - 在初始 URL **以及每一次 3xx 重定向跳转** 上强制执行点边界 `manifest.allowedDomains` 白名单校验，拒绝裸 IP 字面量、`localhost` 与 `.local`；
  - 所有日志与异常透出经过 `redactSensitiveForPluginLog()` 严格脱敏，绝不打印 `cookie`、`authorization`、`access_token`、`refresh_token`、`device_code`、`user_code`、`client_secret` 等凭据。
- **`purevideo.storage.{get,set,remove,clear}`**：
  - 按 `pluginId:sourceId` 命名空间隔离，加密持久化于 `Vault`（Android Keystore AES-256-GCM）；
  - 卸载插件时连同脚本目录、运行时实例、常驻 WebView 会话与全部 Vault 命名空间一并清空。
- **`purevideo.crypto` 与二进制安全编解码**：
  - 原生提供 `sha1Hex`、`sha256Hex`、`hmacSha256Hex`、`hmacSha256Base64`、`base64Encode`、`base64Decode`、`randomBytesHex`；
  - 运行时预加载二进制安全的 Latin-1 `atob` / `btoa`，确保 Protobuf / BotGuard 字节流零损编解码。
- **`purevideo.runtime.info()`**：
  - 向插件暴露宿主版本与 `DeviceHardwareCodecCaps.detect()` 探测到的本机非软件硬件解码能力清单（`hardwareCodecs`：`av1`/`av1_hdr10`/`vp9`/`vp9_hdr10`/`hevc`/`hevc_hdr10`/`h264`），使插件和 SABR 选轨器在默认自动画质下优先挑选硬件解码的 4K HDR/SDR 轨道，避免落入 CPU 软解 4K60 AV1 掉帧。
- **`purevideo.webview.evalChallenge(...)`**（[core/plugin/WebViewChallengeRunner.kt](../app/src/main/java/dev/njzy/purevideo/core/plugin/WebViewChallengeRunner.kt)）：
  - 在 Android 主线程运行受域名白名单约束的隐身 WebView，支持按 `sessionKey` 复用的常驻预热会话（15 分钟空闲自动销毁、`callId` 精确关联异步 Promise、`1280×720` 视口、`resetSession` 与卸载期 `destroySessionsByPrefix`）。
- **错误格式化与安全交互**：
  - [ui/Library.kt](../app/src/main/java/dev/njzy/purevideo/ui/Library.kt) 的 `formatPluginTaskException()` 自动剥离 `QuickJsException` 原始 JS 堆栈帧并脱敏；
  - [ui/Dialogs.kt](../app/src/main/java/dev/njzy/purevideo/ui/Dialogs.kt) 对命中 `isPluginAuthRequiredError()`（如 `LOGIN_REQUIRED`）的插件错误自动展示白色主按钮 **`扫码登录`** 一键拉起授权。

---

## 4. PureVideo Plugin API v1 契约与生命周期管理

### 4.1 `manifest.json` 规范、版本兼容门禁与完整性校验
核心字段：`id`、`name`、`version`、`apiVersion`、`minAppVersion`（可选，向后兼容 v1 清单）、`maxAppVersion`（可选）、`requiredHostCapabilities`（可选，如 `quickjs`/`sabr`/`stage_scene`/`native_light_sampler`/`dual_wings`/`spatial_gestures`）、`description`、`author`、`accentColor`、`icon`、`allowedDomains`、`capabilities`（`tabs`/`search`/`auth`/`authMethods`/`progressSync`/`live`/`interactions`/`comments`/`liveChat`，新增能力字段均默认 `false` 保持向后兼容）、`updateUrl`、`sha256`、`entry`。

- [core/plugin/PluginCompatibility.kt](../app/src/main/java/dev/njzy/purevideo/core/plugin/PluginCompatibility.kt) 提供严格 SemVer 2.0.0 比较器（容忍 `v` 前缀、两段版本号与预发布后缀）及 `evaluatePluginCompatibility(manifest, currentAppVersion, hostCapabilities)` 纯函数评估。
- [core/plugin/PluginManager.kt](../app/src/main/java/dev/njzy/purevideo/core/plugin/PluginManager.kt) 在内置目录安装、URL 安装、本地文件导入及 `checkForUpdate` / `applyHotUpdate` 全链路强制执行版本与能力门禁：
  - 当远端新版要求的 `minAppVersion` 高于当前应用版本或缺失所需宿主能力时，**绝不覆盖已安装的可用旧版插件**，返回「需要 PureVideo vX.Y.Z 及以上版本，请先更新应用」等清晰中文提示并在目录/更新 UI 透传展示；
  - **三种安装来源**：内置目录一键导入（动态扫描 `assets/plugin_catalog/*.pvplugin.json`，零硬编码插件 ID）、HTTP(S) URL 安装、本机文件导入（`.pvplugin.json` / `.js`）；
  - **完整性与热更新**：安装与热更新均强制校验 `sha256`；原地覆盖热更新保留 `Vault` 内已登录凭据，自动重载 JS 运行时并刷新顶栏 Tab 缓存（`Library.invalidatePluginShelves()`，无需重启即可显示新增频道）；
  - **权限透明与彻底卸载**：插件管理面板支持展开查看 `allowedDomains` 权限域名，两步确认彻底卸载清理脚本、Vault 命名空间与 WebView 会话。

### 4.2 插件 JS 接口（`globalThis.PureVideoPlugin`）
- `getTabs()` — 顶栏频道定义及可选个人侧栏结构
- `getFeed({ tabId, sectionId, filterId, cursor, refresh, seenIds })` — 分区内容流、下拉刷新与换一换去重（支持 `art` 高清主封面 + `artFallback` 回退封面）
- `search({ query, cursor })` — 视频/频道搜索与无限续页
- `getChannel({ channelId, cursor })` — 频道/创作者主页（含 `interactions` 频道订阅状态与订阅数）
- `getDetail({ itemId })` — 详情页元数据、创作者、续播点、互动态与相关推荐
- `getInteractions({ itemId, channelId })` / `performAction({ action, itemId, channelId, active })` — 可扩展的通用互动契约（支持 `like` / `subscribe` / `watch_later` / `like_comment` 等平台无关动作，兼容匿名只读态与登录写操作）
- `getComments({ itemId, sort, cursor })` / `getCommentReplies({ itemId, commentId, cursor })` — 通用评论区与楼中楼二级回复契约（支持排序切换、置顶/作者标识、点赞数与分页加载）
- `pollLiveChat({ itemId, cursor })` — 通用直播实时弹幕/聊天流轮询契约（支持普通弹幕、置顶/醒目付费留言高亮、`pollIntervalMs` 节流与无刷新游标续拉）
- `getAuthState()` / `beginAuth({ method })` / `pollAuth({ sessionId })` / `completeWebAuth({ cookies, url })` / `signOut()` — 双模式授权生命周期
- `resolvePlayback({ itemId, qualityId })` — 返回统一流描述符（支持 `PROGRESSIVE`、`DUAL_STREAM`、`HLS`、`DASH` 与 `UMP_SABR`，含画质档位列表、字幕与 `isLive` 标识）
- `refreshPoToken({ itemId, force })` — 可选的动态完整性令牌刷新回调（供 SABR 长程续播与防限流使用）
- `reportProgress({ itemId, positionMs, durationMs, state, trackingToken })` — 播放进度同步回源站

---

## 5. 空间 UI 集成（`ui/PluginUi.kt`、`ui/PluginCinemaWings.kt`、`ui/Browse.kt`、`ui/Controls.kt`、`ui/CinemaMultiWindow.kt`）

- **Onboarding 与来源管理**：[ui/OnboardingPortal.kt](../app/src/main/java/dev/njzy/purevideo/ui/OnboardingPortal.kt) 挂载通用「扩展插件」卡片，与 `设置与工具 → 插件管理` 共用 `PluginManagerSheetContent`。
- **高清封面分级解码与自动回退**（[ui/Browse.kt](../app/src/main/java/dev/njzy/purevideo/ui/Browse.kt)）：
  - `resolveArtDecodeMaxDim()` 按用途放宽解码尺寸上限（视频横卡高清缩略图 `1280px`、通用封面 `960px`、详情页横幅/背景 `2048px`），配合 `Entry.artFallback` 自动无缝降级，彻底消除高分空间屏下的缩略图发虚问题。
- **`FLAG_SECURE` 双模式登录弹窗**（`PluginAuthSheetContent`）：
  - 默认发起 **手机扫码设备码登录（`method = "device_code"`）**：白底高对比二维码 + 验证网址 + 28sp 大号分组设备码 + 自动轮询（正确处理 `authorization_pending` / `slow_down` / `expired` / `error`），关闭或切换时干净取消协程；
  - 支持一键切换至 **隔离安全 WebView 登录（`method = "webview"`）**：`460 dp` 可聚焦窗口，轮询提取目标域 Cookie 后立即销毁 WebView 与临时 Cookie；
  - 整个认证弹窗受 `WindowManager.LayoutParams.FLAG_SECURE` 系统级防截屏/录屏保护。
- **左外侧悬浮空间栏与双窗避让**：
  - 未登录游客态在「我的」仅居中显示极简登录引导（不挂载多余左栏，与 B 站一致）；登录后挂载通用左外侧悬浮栏 `BrowseLeftRailAugment`；
  - [ui/CinemaMultiWindow.kt](../app/src/main/java/dev/njzy/purevideo/ui/CinemaMultiWindow.kt) 的 `resolveBrowsePlacementOffsetDp()` 对所有带左栏的来源（包括 B 站与带左栏的 `Kind.PLUGIN`）统一启用 `220.dp` 右侧避让间距，彻底消除双窗重叠。
- **对齐 B 站 `v1.0.52` 的空间双翼、点赞爆发特效、评论浮层与自动连播（[ui/PluginCinemaWings.kt](../app/src/main/java/dev/njzy/purevideo/ui/PluginCinemaWings.kt) / [ui/PluginUi.kt](../app/src/main/java/dev/njzy/purevideo/ui/PluginUi.kt) / [ui/Cinema.kt](../app/src/main/java/dev/njzy/purevideo/ui/Cinema.kt)）**：
  - **可常驻双翼 + 底栏独立显隐**：支持 `GlobalCinemaPrefs.pluginDualWings` 跨视频持久化；底部控制栏左侧提供 `展开双翼 / 收起双翼`（`PVIcons.DualWings`），一键对称展开内倾弧面 **左翼（`详情`：1:1 对齐 B 站的眼动 Hover 可点击创作者频道芯片 + 同行独立 `+ 订阅` 胶囊，点击直达作者频道空间 `ch:<channelId>`；点赞爆发胶囊/稍后再看成功态静默呈现无多余小字、可展开完整简介、点击直播的相关推荐卡片）** 与 **右翼（`评论`：1:1 对齐 B 站 `CommentEditorialItem` 极简分隔线排版，单列右对齐评论点赞按钮与可点击跳转蓝色时间戳 `TimestampedCommentBody`、统一 `ObsidianSegmentedControl` 热门/最新排序、置顶/作者标识、评论点赞爆发特效与二级回复展开分页）**；双翼常驻开启时，底栏自动淡出或点击银幕仅切换底部控制栏显隐而不收起双翼；右翼其他 Tab（`画质 | 字幕 | 声音 | 银幕 | 诊断`）仍可自由切换；
  - **点赞爆发粒子特效与静默成功态**：详情页主栏（`BiliInteractionPill` + 3D `SpatialActionBurstLayer`）、播放器左翼互动胶囊与评论区点赞按钮（`ReplyLikeBurstHostBox` + `PluginCommentLikeButton`）100% 复用 B 站无撑大、无圆角裁切粒子爆发与弹性动画；`resolvePluginActionFeedbackMessage()` 确保常规点赞/取消赞/订阅/稍后再看成功态不再按钮下弹多余小字，仅鉴权/异常时在顶部返回栏右侧以磨砂胶囊或空间 HUD 提示；
  - **详情页「查看全部评论」`ObsidianSheet` 空间浮层**：详情页底部展示 `[ 评论  总数  查看全部 > ]` 胶囊与 4 张横向热评预览卡，点击拉起与 `BiliDetailCommentsSheet` 对齐的 `ObsidianSheet` 空间浮层（含 `热门/最新` 分段切换、评论点赞粒子特效、楼中楼展开与自动分页）；
  - **片尾 5 秒提前倒计时 + 无缝自动连播**：`AutoNextKind.PLUGIN_RELATED` 复用与 B 站 100% 一致的右下角 5 秒提前倒计时浮窗（`即将播放相关推荐 · 5s`，底部按钮组右对齐：**`取消` 在左、`立即播放` 在右**，后台静默预拉取相关推荐队列，直播态 `isLive == true` 自动禁用）；
  - **直播左翼 + 90 Hz 顶部悬浮弹幕（严格保留）**：插件直播默认开启顶部 90 Hz 空间悬浮弹幕（`DanmakuEngine`），底部栏左侧提供 `实时弹幕流`（`PVIcons.SidePanel`）切换内倾弧面 **左翼（`实时弹幕`：滚动聊天气泡流、醒目 SuperChat 高亮卡片、`画面开 / 仅侧边` 快捷开关）**，右翼保持干净的 `画质 | 弹幕 | 银幕 | 诊断` 播放调节；
  - **右翼「诊断」码率与解码遥测**：`诊断` 面板展示当前视频的脱敏格式（编码 / `itag` / 声明帧率）、**`视频码率`**（`formatVideoBitrateDiagnostic`，含音频码率）、渲染管线（直通 Surface 零拷贝 P010 vs Eyes GPU）、视频解码器（`c2.*` 硬解/软解）与累计丢帧数，并已移除底部无意义的手动 3D 格式切换项；
  - **频道页与详情页规范**：全部新增交互控件严格遵守 B3110 OS 6.4 `.spatialHoverEffectGroup(...) → .clip(shape) → .silentClick(...)` 顺序。
- **直播底栏规范**：
  - [ui/Controls.kt](../app/src/main/java/dev/njzy/purevideo/ui/Controls.kt) 新增 `formatLiveControlMeta()`，直播态显示红色 `● LIVE` 徽标与干净的频道/开播信息，不出现累计直播时长或 B 站专属 `"人看过"` 后缀。

---

## 6. 纯 Kotlin Jetpack Media3 `1.6.1` 流式 UMP/SABR 传输层（`player/sabr/*`）

- **[UmpParser.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/UmpParser.kt)**：严格 **O(N)** 流式 `UmpVarInt` 状态机解析器，通过 `onMediaChunk` 零拷贝回调直出 `MEDIA` 分块，彻底消除分块重组中的 O(N²) 数组搬移与内存抖动。
- **[SabrProto.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/SabrProto.kt)**：零依赖手写 Protobuf 编解码，覆盖 `VideoPlaybackAbrRequest`、`ClientAbrState`、`MediaCapabilities`（AV1/VP9/AVC + AAC/Opus + HDR10/HLG bitmask 协商）、`FormatId`、`BufferedRange`、`MediaHeader`、`FormatInitializationMetadata`、`NextRequestPolicy`、`SabrRedirect`、`SabrError`、`SabrContextUpdate`、`SabrContextSendingPolicy`、`SabrSeek`、`StreamProtectionStatus`、`ReloadPlaybackContext`。
- **[SabrSession.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/SabrSession.kt)**：
  - **流式零积压透传（`SabrStreamingSink`）**：网络收到每个 HTTP 分块即刻下推提取管道，不再在内存中积攒整段 `16.5 MB` 4K 分片；支持 O(1) 重复分片拦截与网络中途断开时的 `onSegmentAborted` 安全回滚；
  - **硬件解码能力感知选轨**：`selectSabrTrackPair()` 结合 `DeviceHardwareCodecCaps` 在自动最高画质下优先硬件解码的 4K HDR/SDR 轨道（如硬件 VP9.2 HLG 优于无硬解时的软解 AV1），并维护真实字节吞吐 EWMA 带宽估计；
  - **IAMF 音轨过滤与分级 SABR 容错回退**：`isSabrPlayableAudioFormat()` 与 `pickBestSabrAudioForVideo()` 严格过滤 YouTube IAMF/Eclipsa Audio 多流沉浸音轨（`itag 773`、`codecs="iamf..."`、`audio/mp4` 实验性 Opus），根治高规格 HDR10 样片选入 `itag 773` 后触发 `SABR error 3: sabr.no_audio_selected` 的问题；`selectNextPluginSabrFallback()` 按三层优雅降级：① 仅音轨错误先原地切备用音轨（保 4K 分辨率零损失）→ ② 视频解码/轨道错误切换下一档最高可用 SABR 编码（如 `4K HDR10 AV1 → 4K HDR10 VP9`）并同步更新 `selectedQualityId`（画质面板实时一致）→ ③ 仅全部 SABR 方案耗尽时才回退直链并清空 `selectedQualityId` 与过期 HDR `colorHint`。
  - **统一驱动点播与直播握手**：`rn=0` 空 `initializationFormatIds`，收到 `FORMAT_INITIALIZATION_METADATA` 后在 `rn=1+` 回传并同步服务端 `FormatId`（`lmt`/`xtags`），收到直播 `SABR_SEEK` 后自动续发下一批请求；直播态不将初始头部 `endSegmentNum` 误判为 `endOfTrack`，仅响应 `END_OF_TRACK`；支持 `STREAM_PROTECTION_STATUS` 动态触发 `onRefreshPoToken`、重定向与上下文策略更新。
- **[SabrMediaSource.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/SabrMediaSource.kt)**：
  - **零 ART LOS 池化管道 + 后台提取线程**：内置 `ByteSlabPool`（`8 KiB` 固定 Slab，严格低于 Android ART `12 KiB` Large Object Space 阈值）与有界无死锁 `StreamingChunkPipe`（单轨 `~512 KiB` 在途上限），由独立后台提取线程（`PureVideo-SABR-ExtV` / `PureVideo-SABR-ExtA`）边收边解复用至 Media3 `SampleQueue`，同步 `DrainBarrier` 实现每次 `MEDIA_END` 仅 `0–3 ms` 落盘，彻底消除 4K60 播放期的 `AudioTrack` underrun 与 16 MiB GC 停顿；
  - **断流精准回滚与时间轴去重**：半途失败时调用 `sampleQueue.discardUpstreamSamples()` 精准回滚半截样本；`shouldPublishSabrTimeline()` 仅在真实时长或直播状态变化时触发 `refreshSourceInfo(timeline)`，移除原有误限 25 秒的 `continueLoading()` 阻塞，让 Media3 持续满速预缓冲；
  - **容器兼容、帧率元数据补全、无空转加载契约与双态播放**：分别驱动 `FragmentedMp4Extractor`（MP4 AV1/H.264/AAC）与 `MatroskaExtractor`（WebM VP9/Opus），并通过 `SabrEnrichingTrackOutput` / `enrichSabrExtractedFormat()` 从 `PluginFormatSpec` 向提取出的 `Format` 注入缺失的 `frameRate`；`tryAcquireSabrFetchSlot()` 严格遵循 Media3 `SequenceableLoader.continueLoading()` 契约，在途拉流期间返回 `false`（彻底消除 `MergingMediaPeriod` 挂载外挂 WebVTT 字幕时 `CompositeSequenceableLoader` 在 `ExoPlayer:Playback` 上的 100% CPU 空转与 200–486 ms 音频欠载卡顿），并配合 `SabrSession.isTrackEnded()` 零分配快路径；`stripWebmLiveChunkToCluster()` 自动剥离 YouTube WebM 直播分片头部重复的 `EBML + Segment` 直至 `Cluster (0x1F 43 B6 75)`，彻底避免 `Multiple Segment elements not supported` 异常；直播态发布 `durationUs = C.TIME_UNSET` / `isDynamic = true` / `isSeekable = false` 并以 `lastReadSampleUs` 计算多日直播水位；支持精确 Seek 与播中无缝画质切换。

### 6.1 B3110 实机周期性卡顿根因复盘与硬约束（`CompositeSequenceableLoader` 防空转红线）
- **实机现象**：B3110 实播带外挂 WebVTT 字幕的 4K HLG YouTube 视频（如 `mt8UkFYfSBk`）时，在非网络瓶颈（150–191 Mbps、`drainMs = 0–1 ms`）条件下，开播期与每约 25 秒一次的 SABR 补流期均出现 `129–486 ms` 同步卡顿、`AudioTrack` 欠载与丢帧，而补流间隔内（25 秒空闲期）及同机 B 站 4K60 均 0 卡顿。
- **实锤根因调用链**：
  `MergingMediaPeriod.continueLoading()` → `CompositeSequenceableLoader.continueLoading()`（`do { ... } while (madeProgressThisIteration)`）→ `SabrMediaPeriod.continueLoading()` → `SabrMediaPeriod.triggerFetchBatch()`。当异步拉流已在途（`loading == true`）时，旧实现错误返回 `true` 并把 `pendingReload` 置 `true`，导致 `ExoPlayer:Playback` 播放线程在整个 HTTP RTT（`200–486 ms`）期间死循环空转（且在 `getBufferedPositionUs()` → `SabrSession.isTrackEnded()` 中高频构造 `SabrFormatId.key()` 字符串），直接饿死 `AudioTrack` 并拖慢帧释放。
- **根修代码位置**：
  - [SabrMediaSource.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/SabrMediaSource.kt)：`tryAcquireSabrFetchSlot()`（在途时严格返回 `false`；仅 `seekToUs()` 传 `queuePendingIfBusy = true`，`continueLoading()` 传 `false`）；`SabrEnrichingTrackOutput` / `enrichSabrExtractedFormat()`（补全 `Format.frameRate`）。
  - [SabrSession.kt](../app/src/main/java/dev/njzy/purevideo/player/sabr/SabrSession.kt)：`videoTracker` / `audioTracker` 缓存与 `@Volatile endOfTrack`，使 `isTrackEnded()` 成为零分配整数 `itag` 快路径。
  - [SabrTransportTest.kt](../app/src/test/java/dev/njzy/purevideo/SabrTransportTest.kt)：`sabrContinueLoading_returnsFalseWhileInFlightPreventingCompositeSequenceableLoaderBusySpin` 回归单测直接驱动真实 Media3 `CompositeSequenceableLoader`。
- **B3110 实机修复前后对比（`mt8UkFYfSBk` · 4K AV1 `itag 701` HLG · `c2.qti.av1.decoder · 硬解`）**：

| 指标（SABR 补流窗口） | 修复前 | 修复后（连续 42s · `rn=2..12` 165 MB+） |
| --- | --- | --- |
| `ExoPlayer:Playback` 阻塞/空转 | `208–486 ms`（100% CPU `STALL_STACK`） | **`0 ms`**（`0` 次 `STALL_STACK`） |
| `AudioTrack` 欠载（`AUDIO_UNDERRUN`） | `486 ms` 欠载 | **`0` 次** |
| 帧间隔峰值 / 卡顿次数（`>48 ms`） | `129–232 ms`（每次补流必卡） | **`27.7–42.3 ms`（`0` 次卡顿）** |
| PTS 跳变与丢帧 | `100–300 ms` 跳变 / `5–9` 帧丢帧 | **`33.4 / 33.4 / 33.4 ms`（`0` 丢帧）** |

---

## 7. 首个生产参考插件：YouTube（`plugins/youtube/` · `v1.3.4`）

详见 [`plugins/youtube/README.md`](../plugins/youtube/README.md)。核心能力：
- **零硬编码密钥（零 OAuth 密钥、零静态 `AIza...` Google API Key）**：默认 **手机扫码设备码 OAuth** 在运行时从 `https://www.youtube.com/tv` 及 `kabuki` JS bundle 动态提取公开客户端参数，经 `oauth2.googleapis.com/device/code` 发起扫码授权，通过 `account/accounts_list` 读取真实昵称与头像，加密持久化进 `Vault` 并在过期前 120s 静默续期；BotGuard 所需的 `X-Goog-Api-Key` 同样在运行时从 YouTube 官方 `base.js` 动态提取并缓存，全仓零静态 Google API Key；
- **完整浏览、顶栏订阅、直播 8 分类筛选与高清封面**：登录后顶栏自动展示 `[推荐 | 订阅 | 直播 | 我的]`（订阅页内置 `[最新动态 | 已订阅频道]` 筛选）；**直播页内置 `[全部 | 中文 | 游戏 | 新闻 | 音乐 | 科技 | 风景 | 体育]` 8 个分类筛选与刷新轮换**（每次点击刷新或下拉刷新均过滤 `seenIds` 并轮换分类实时流池，确保刷新列表实时变化）；视频卡片默认采用 `hq720.jpg`（`1280×720`）+ 原始缩略图 `artFallback`，详情页头图使用 `maxresdefault.jpg`，头像升级至 `=s240`；
- **完整互动、楼中楼评论与实时直播弹幕**：实现 `getInteractions` / `performAction`（点赞/取消赞、订阅/退订频道、加入/移出稍后再看、评论点赞 `like_comment`）、`getComments` / `getCommentReplies`（兼容新版 `commentEntityPayload` 与旧版 `commentThreadRenderer`，支持热门/最新排序与置顶/作者标识）与 `pollLiveChat`（`live_chat/get_live_chat`，含 SuperChat 高亮与自定义贴纸短码净化），无缝接入详情页 `ObsidianSheet` 评论浮层、频道页与播放器可常驻空间双翼 / 90 Hz 顶部悬浮弹幕；
- **硬件解码优先的 4K HDR 点播、直播与云端进度同步**：结合 `purevideo.runtime.info().hardwareCodecs` 自动择优硬件解码 4K60 HDR10/HLG 轨道并过滤不兼容 IAMF 音轨（`itag 773`）；OAuth `TVHTML5` 直通播放与 `el=leanback` 云端观看历史同步（Bearer 与 WebView Cookie `SAPISIDHASH` 严格隔离，CDN `googlevideo.com` 请求头零凭据泄漏）；游客态由宿主常驻 WebView 签发真实 BotGuard `PoToken` + QuickJS O(N) `base.js` XOR 求解器驱动，出口 IP 触发 `LOGIN_REQUIRED` 时弹出清晰中文提示与一键 `扫码登录`。

---

## 8. 自动化测试覆盖

本特性共新增 **44 项** 插件/SABR/YouTube 专属 JVM 单元测试（加 `MainlineFixesTest` 多分区合并分页 1 项，全仓合计 **389 项**，覆盖 17 个测试套件，Debug / Preview / Release 三变体全绿）：
- `PluginRuntimeTest`（13 项）：QuickJS-ng 执行、超时中断、域名白名单与重定向/IP 拦截、Vault 隔离、凭据日志脱敏、插件安装/热更新/卸载、`formatLiveControlMeta`、`formatPluginTaskException` JS 堆栈剥离、`isPluginAuthRequiredError`、`resolveArtDecodeMaxDim`、插件互动/评论/实时弹幕桥接契约，以及 `pluginDualWings` 持久化/底栏解耦、`AutoNextKind.PLUGIN_RELATED` 连播与直播禁用、解码器诊断格式化、`adjustPluginCommentLikeCount`。
- `SabrTransportTest`（20 项）：`UmpVarInt` / O(N) 流式 `UmpParser` 分块解析、Protobuf 编解码、`MediaCapabilities` 协商、`DeviceHardwareCodecCaps` 硬件优先选轨、`isSabrPlayableAudioFormat` 拒绝 IAMF `itag 773`、`selectNextPluginSabrFallback` 三层分级降级（保 4K 换音轨 → 切下一 4K 编码并同步画质选中态 → 末级清空选中态与过期 HDR 提示）、`formatVideoBitrateDiagnostic` 码率格式化与 `resolvePluginActionFeedbackMessage` 静默成功策略、`SabrStreamingSink` 流式透传与半截回滚、`shouldPublishSabrTimeline` 去重、`enrichSabrExtractedFormat` `Format.frameRate` 帧率注入、`tryAcquireSabrFetchSlot` + `CompositeSequenceableLoader` 防在途空转回归与 `SabrSession.isTrackEnded()` 零分配快路径、`initializationFormatIds` 握手、直播 `SABR_SEEK` 续传与非过早结束、WebM 重复头剥离、`PoToken` 刷新与长程 Seek。
- `YouTubePluginContractTest`（11 项）：真实 QuickJS-ng 运行 `plugins/youtube/plugin.js` (`v1.3.4`)，覆盖打包目录 SHA-256 一致性与零 `AIza` 静态密钥校验、推荐/订阅/直播（含 8 分类筛选与刷新轮换）/换一换/搜索（含 `综合/视频/频道/直播` 4 分类筛选、`TVHTML5` `MUSIC`/`CHANNEL` lockup 解析、Shorts 空续页透明续跳与多分区防串区合并）/频道/详情（含 `hq720` + `artFallback`）、IAMF `itag 773` 过滤与 4K HDR10 AV1 正确配对 AAC `140`、TV 设备码动态提取/轮询/续期/Bearer 播放与进度同步/登出、OAuth HTTP 200 `LOGIN_REQUIRED` 自动续期重试/`VISITOR_DATA` 隔离/保留已认证真实报错/`verify` 验活、WebView `SAPISIDHASH`、BotGuard 动态提取 `base.js` `X-Goog-Api-Key` + `PoToken` + `base.js` XOR 求解、互动/评论/二级回复/`like_comment`/直播弹幕与贴纸短码净化及游客 `LOGIN_REQUIRED` 报错契约。

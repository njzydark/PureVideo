# PureVideo 架构设计（`docs/ARCHITECTURE.md`）

本文档记录 PureVideo **`v1.0.56` (`versionCode = 156`)** 的模块边界、源码职责、16 个原生库清单、动态 JS 插件底座与纯 Kotlin Media3 UMP/SABR 传输层、3 层设置持久化架构、离线缓存与前台通知体系、双窗口尺寸收敛持久化、双引擎数据流与 B3110 原生 Mono2Stereo 实时 2D→3D 管线。

---

## 1. 系统分层与数据流

```text
+---------------------------------------------------------------------------------+
|  媒体源层 (core/source/ · core/plugin/)                                           |
|  Emby.kt (Emby/Jellyfin) · Bili.kt (B站 VIP/弹幕/评论) · Smb.kt (SMB 3.1.1 池)   |
|  Files.kt (WebDAV/SAF) · PluginManager/PluginRuntime (QuickJS-ng 动态 JS 插件)  |
|  Http.kt (OkHttp 安全跨源 302 + 96 MiB 图床缓存)                                 |
+----------------------------------------+----------------------------------------+
                                         | Entry / PlaybackTarget / Dan / Comments
                                         v
+---------------------------------------------------------------------------------+
|  核心模型与状态层 (core/model/ · core/storage/ · ui/Library.kt)                 |
|  Models.kt (3层设置模型) · Vault.kt (AES-GCM 加密凭据 & 分层持久化)             |
|  Library.kt (导航栈 Frame · 双窗口尺寸 · 预热 MVC 句柄生命周期)                  |
+----------------------------------------+----------------------------------------+
                                         |
          +------------------------------+------------------------------+
          | 浏览 / 详情 / 弹窗 (ui/)                                    | 空间影院播放 (ui/)
          v                                                             v
+---------------------------------------+     +-----------------------------------+
|  Browse.kt (顶栏/Hero轮播/详情/片库)  |     |  Cinema.kt (总控/字幕/音量同步)    |
|  FileBrowser.kt (列表网格/下拉刷新)    |     |  Controls.kt (底控/互斥浮层/右抽屉)|
|  Dialogs.kt (来源/设置/搜索历史)      |     |  SeriesWing.kt (追剧多季左翼)      |
|  Design.kt · Icons.kt · CinemaBadges  |     |  BiliWings.kt (B站弹幕左翼/评论右) |
+---------------------------------------+     |  SpatialTimeline.kt · OverlayLayout|
                                              +-----------------+-----------------+
                                                                |
                       +----------------------------------------+------------------------------------+
                       | 2D / HDR / DV / 非 MVC 3D / 2D BD ISO / 原生 2D→3D (Mono2Stereo)             | 3D 蓝光 MVC ISO
                       v                                                                             v
+--------------------------------------------------------+     +----------------------------------------------------+
|  Media3 1.6.1 播放引擎 (player/)                       |     |  3D MVC 原盘引擎 (PureMvc.aar + player/)            |
|  Media.kt · ScreenRenderers.java · VideoColorPolicy.kt |     |  MvcPipeline.kt · MvcSource.kt · Disc.kt            |
|  Eyes.kt (RGBA16F SCRGB_LINEAR / DV_RGBA16F / BT.2390) |     |  AuthReader.java (HTTP Range) · SmbDataSource.kt    |
|  AiStereoProcessor (SBS→GLES3) · NativeMono2Stereo     |     |  TrueHd.kt (DtsHdFramer) · libpuremvc + edge264mvc  |
|  AssSubtitleEngine.kt · MkvFontScanner.kt · PgsCueCache|     |                                                     |
+---------------------------+----------------------------+     +-------------------------+--------------------------+
                            |                                                            |
                            +-----------------------------+------------------------------+
                                                          v
+---------------------------------------------------------------------------------------------------+
|  空间渲染与光学层 (ui/Screen.kt · ui/Ambient.kt · ui/VignetteOverlay.kt · Main.kt)                |
|  videoEntity (createVideoPanel · 零拷贝 P010 或 RGBA16F/GLES3 · depthWrite=false 分层)             |
|  vignetteEntity (纯黑影院零拷贝前遮罩) · 屏后 Augment (圆角 SDF PhotonGlowBitmapRenderer)           |
|  CinemaEnvironmentStage (单 Stage 双球面：12.0m -Z→+Z 定向幕布球 + 12.2m 不透明 #000000 封口球)    |
+---------------------------------------------------------------------------------------------------+
```

---

## 2. 源码目录与模块归属（`v1.0.56`）

| 分层 | 文件路径（均位于 `app/src/main/` 下） | 核心职责 |
| --- | --- | --- |
| **平台入口** | `java/dev/njzy/purevideo/platform/SpatialApplication.kt` | PICO Spatial SDK 应用初始化 |
| | `platform/LaunchActivity.kt` | 空间窗口主 Activity（`MAIN/LAUNCHER`, `singleTop`），设置 `COLOR_MODE_HDR` / `WIDE_COLOR_GAMUT`、保留 `configChanges`，并处理通知栏深链 Intent（`onCreate`/`onNewIntent`）直达「离线缓存」 |
| | `Main.kt` | 根 `SpaceScene`、`WindowContainer` 静态约束与单 Stage `CinemaEnvironmentStage` 注册 |
| **模型与存储** | `core/model/Models.kt` | `SourceInstance`、`Kind`、`Entry`、`VersionSpec`、`PlaybackTarget`、`Prefs`、`PersistedVideoPrefs`、`GlobalCinemaPrefs`、`FileViewMode`、`CinemaSceneSpec` |
| | `core/storage/Vault.kt` | Android Keystore AES-GCM 加密凭据/Cookie 存储、3 层设置持久化、搜索历史、双窗口尺寸与播放历史 |
| **离线缓存层** | `core/offline/OfflineModels.kt` | `OfflineTask`、`OfflineStatus`、`LocalSubtitleRecord` 与临时文件+原子替换的 `OfflineIndexStore`（零凭据落盘） |
| | `core/offline/OfflinePolicy.kt` | 纯 JVM 策略引擎：2 GiB 安全空间门禁、HTTP Range 206/200/401-403-410/416 决策、EMA 测速与通知文案/节流、本地缓存优先命中与深链路由解析 |
| | `core/offline/OfflineDownloadManager.kt` | 单任务串行断点续传下载器（HTTP Range + 302 刷新 + SMB 分块）、海报与同源外挂字幕同步缓存、本地 `file://` 播放目标构建与深链事件流 |
| | `core/offline/OfflineDownloadService.kt` | Android 15 `dataSync` 合规前台服务：`purevideo_offline_downloads` 实时进度/网速/暂停继续取消通知、`purevideo_offline_done` 完成通知与 `PendingIntent` 深链 |
| **媒体源层** | `core/source/Http.kt` | 共享 `OkHttpClient`（安全跨源 302 鉴权剥离）、96 MiB 并发图床缓存 `artClient`、Emby/Jellyfin `MediaBrowser` 鉴权头 |
| | `core/source/Emby.kt` | Emby 4.x & Jellyfin REST 客户端：多库筛选、Hero 策展 `selectHomeHeroEntries`、ClearLogo、ThemeMedia（`EnableThemeSongs/Videos` + 伪 `theme.strm` 提取隐藏）、合并动画库封面回退（`resolveEmbySeriesFallbackArtwork`）、多版本结构化解析、演职员与相似推荐、片头片尾章节标记、外挂字幕、302 刷新与进度回写 |
| | `core/source/LanMediaDiscovery.kt` · `ui/LanDiscoveryUi.kt` | 首次引导和添加来源门户各自启动一次 1.8 秒的 UDP 7359 扫描。两个品牌用独立套接字并发广播，逐条返回并在退出时关闭。结果只保留在本次门户会话中，顶部仅提示未添加的服务。选择结果只预填名称和地址，仍由用户确认后测试并保存。 |
| | `core/source/Bili.kt` · `core/source/bili/*` | 哔哩哔哩模块化核心门面及 13 个子模块（`BiliModels`/`BiliWbi`/`BiliAuth`/`BiliClient`/`BiliCdnSelector`/`BiliPlayUrl`/`BiliPgc`/`BiliFeed`/`BiliPersonal`/`BiliLive`/`BiliLiveDanmaku`/`BiliActions`/`BiliParsers`）：QR 登录与 RSA-OAEP Cookie 续期、WBI 签名与 `-352` 自愈、6 大频道（推荐/发现 `ranking/v2`+`newlist`/直播/热门/动态/我的）、PGC 番剧与 UGC 多 CDN 打分（SDR 规避 Media3 `HevcConfig` 崩溃）、直播 HLS + WSS 实时弹幕、全套 CSRF 互动闭环 |
| | `core/source/Smb.kt` | SMB v2/v3 URL 解析与路径拼接、引用计数 20s 保活 `SmbSessionPool`、目录浏览与 NAS 杂项过滤 |
| | `core/source/Files.kt` | WebDAV（`PROPFIND`、Basic/Digest、302 跳转、同目录外挂字幕配对）与 Android SAF 本机目录浏览 |
| **JS 插件底座** | `core/plugin/JsEngine.kt` · `PluginModels.kt` · `PureVideoHostBridge.kt` · `WebViewChallengeRunner.kt` · `PluginRuntime.kt` · `PluginManager.kt` · `PluginSourceClient.kt` | 平台无关动态 JS 插件底座：QuickJS-ng `v0.19.0`（MIT）JNI 桥接、域名白名单 + 重定向拦截 + 日志脱敏、Vault AES-GCM 命名空间存储、常驻隐身 WebView 挑战执行器、API v1 契约运行时、SHA-256 安装/热更新/彻底卸载管理（详见 [`docs/JS_PLUGIN_RUNTIME.md`](JS_PLUGIN_RUNTIME.md)） |
| | `plugins/youtube/*` | 独立可热更 YouTube JS 插件（`v1.3.4`，含零硬编码密钥 TV 设备码 OAuth 保活与 HTTP 200 `LOGIN_REQUIRED` 自愈、动态 `base.js` BotGuard `X-Goog-Api-Key` + `PoToken`、WebView 备选登录、推荐/订阅/直播 8 分类/我的/搜索 4 分类/频道/详情、互动/评论/直播弹幕与进度同步）及打包脚本 `package.py` |
| **播放引擎层** | `player/Media.kt` · `player/sabr/*` | Media3 `1.6.1` `ExoPlayer` 封装、轨道选择、纯 Kotlin UMP/SABR 传输层（`UmpParser`/`SabrProto`/`SabrSession`/`SabrMediaSource`，支持 4K HDR AV1/VP9/H.264 + Opus/AAC 点播与 WebM/fMP4 直播）、多 CDN 字节级热切 `ResilientChunkedDataSource`、同目录外挂字幕主轨识别、`AssCapturingExtractorsFactory` 与实时网速监听 |
| | `player/ScreenRenderers.java` | 自定义 `DefaultRenderersFactory`：FFmpeg 音频扩展优先、PICO 空间音频主线程安全绑定、DV Profile 8.1 解码器排序与 HEVC 回退、H.264/HEVC SEI 3D 自动探测 |
| | `player/VideoColorPolicy.kt` | Frame-0 + SPS VUI 双通道 HDR/DV/HDR Vivid 识别、`ColorMappingMode`、零拷贝/前遮罩/`DV_RGBA16F + SCRGB_LINEAR` 判定、`computeVideoTrimMarginRect`、`planSpatialAudio`、分辨率单一真相来源（`VideoResolutionTracker` / `formatVideoResolutionBadge` / `formatVideoSourceInfo`） |
| | `player/Eyes.kt` | GLES 3.0/2.0 离屏视频处理器：`RGBA16F + SCRGB_LINEAR`（含非 BT.2020 原色兜底与 DV `BT.2020 + POWER 2.16` 线性化）、`DV_RGBA16F`、`BT.2390-10` MaxRGB、`HW_SDR_LIFT`、Perlin C2 羽化、`36×144` 采样 FBO、`BlackBarStabilizer` 单调时钟四边黑边防抖锁死 |
| | `player/stereo/AiStereoProcessor.kt` · `player/stereo/NativeMono2StereoEngine.kt` · `com/ss/android/spatial/videoplayer/mono2stereo/Mono2StereoJNI.kt` | B3110 原生 Mono2Stereo 实时 2D→3D：`ImageReader(PRIVATE/HardwareBuffer)` 输入、进程级原生管线复用、全宽 SBS `SurfaceTexture` 回读、GLES3 `RGBA16F scRGB` / SDR 后处理（HDR10/HLG/DV、裁切、羽化、圆角、`24×14` 色场与 PhotonGlow）、解码尺寸/帧率策略与 `SpaceSurface` HDR 元数据桥接 |
| | `player/HeadsetPresenceMonitor.kt` | 摘下头显自动暂停检测引擎：仅认 `Sensor.TYPE_PROXIMITY`（`450 ms` 防抖）+ `ACTION_SCREEN_OFF`，`ON_STOP` 仅存进度不误停透视多窗口 |
| | `player/Disc.kt` | `libpure.so` JNI 封装、蓝光原盘标题扫描、`resolveDisc` 3D MVC 预热注册与 2D M2TS 流式读取 |
| | `player/MvcPipeline.kt` | `PureMvc.aar` 播放会话生命周期、`PrewarmedMvcRegistry` 零拷贝移交、`MvcSurfaceSwapController` 0ms 热切、`DtsHdFramer` 音频管线、PGS 字幕与 `24×14` 色场回传 |
| | `player/MvcSource.kt` | `AuthReaderMvcBlockSource`（HTTP Range）与 `SafMvcBlockSource`（本机 SAF）块源桥接 |
| | `player/SmbDataSource.kt` | 有序 4 路并行 SMB 3.1.1 `DataSource` + 32 MiB LRU 4 线程无锁 `SmbMvcBlockSource` |
| | `player/AssSubtitleEngine.kt` | `libpureass.so` JNI 封装、外挂与 MKV 内嵌 `S_TEXT/ASS` 实时位图渲染器 |
| | `player/MkvFontScanner.kt` | MKV/EBML 内嵌 `.ttf/.otf/.ttc` 字体异步扫描提取（供 `libass` 排版） |
| | `player/SubtitleCharset.kt` | UTF-8/UTF-16/GB18030/GBK/Big5/Shift_JIS/EUC-KR 自动检测与无损转 UTF-8 |
| | `player/PgsCueCache.kt` | Media3 PGS 图形字幕区间缓存（Seek 落入已见区间时瞬时恢复显示） |
| | `player/SeiStereoParser.kt` | H.264/HEVC SEI `payloadType=45` Frame Packing 3D 布局与眼序解析 |
| | `player/TrueHd.kt` | `DtsHdFramer`（BDAV `0x85` Core + XLL 访问单元拼帧）与音频包辅助 |
| | `player/PlaybackResilience.kt` | 双管线统一 `PlaybackRetryController`（3 次指数退避 `800 → 1600 → 3000 ms`）、`PendingSeekTracker`（乐观 Seek 防弹回）、`BandwidthMeterSampler`（`TrafficStats` 全协议实时网速）、`BufferingHudDebounceTracker`（350 ms 防闪缓冲胶囊）与 `formatSpeed` |
| | `probe/AuthReader.java` | 64-bit HTTP Range 读取器：32 MiB LRU、302 直链缓存、12 MiB 异步预读、`256 KiB` 紧凑随机探测与 20×50ms 滑动网速环 |
| | `androidx/media3/decoder/ffmpeg/FfmpegPcmBridge.java` | 暴露 Media3 FFmpeg 软件解码器给 3D MVC 音频管线 |
| **空间 UI 层** | `ui/Design.kt` | 单层真烟熏光学玻璃规范（`PVColors`、`frostedGlassIsland`、`obsidianWindow`、`obsidianAugment`）、通透层次 `ObsidianSheet`、`ObsidianSegmentedControl`、`SpatialEyeSliderRail`（`SliderDragArbiter` 方向仲裁）、`MakeAugmentNonTouchable()` |
| | `ui/Icons.kt` | 全套手绘空间矢量图标（`PVIcons`）：Emby/Jellyfin/B 站/WebDAV 单色品牌标、官方比例双 D 标、动态 3 态空间场景图标 |
| | `ui/CinemaBadges.kt` | 统一 `18 dp` 银白电影微章（`CinemaResolutionBadge`/`CinemaHdrBadge`/`CinemaAtmosBadge`/`Cinema3dBadge`/`FormatBadge`）与启播右上角 `CinemaActivationToast` |
| | `ui/Library.kt` | 应用主状态机：媒体源切换、导航栈（`Frame`）、`FrameRequestGate` 并发序号守卫、搜索历史、双窗口尺寸持久化、视频几何比例同步、预热句柄清理 |
| | `ui/Browse.kt` | `HomePage()`、`48 dp` 三段悬浮顶栏（含超 5 库「更多 ⌄」收纳）、Android 16 `ImageDecoder` 图床解码与零滞留刷新、响应式首页骨架屏、Hero 5 片轮播与氛围漫染、电影/剧集详情页（含正序/倒序）、`NonUniformResizable → resize → snapshotFlow converge → UniformResizable` 零卡顿窗口切换与 `CaptionBarType` 同步 |
| | `ui/BiliProfile.kt` · `ui/BiliDiscover.kt` · `ui/BiliDetail.kt` · `ui/BiliInteractions.kt` | B 站 6 大空间频道（含 1:1 官方风格 20 分区彩标晶透发现页 `BiliDiscover.kt`）、个人中心与 UP 主空间、Apple TV 风格单行动作条详情页（含楼中楼评论与 hover 状态）、全套互动浮层（点赞/投币/多收藏夹/一键三连/关注/追番） |
| | `ui/DanmakuEngine.kt` · `ui/KeyboardShortcuts.kt` | 90 Hz VSync 锁相弹幕渲染引擎（`DanmakuPlayheadClock`/`DanmakuScheduler`/`DanmakuSpriteCache`）与全平台蓝牙键盘/遥控器快捷键引擎（`AttachKeyboardShortcutWindowBridge()` + 三层 IME 隔离） |
| | `ui/SpatialFeedback.kt` · `ui/SpatialSoundEffects.kt` | 原生立体空间交互动效（主窗口按钮临时非触摸悬浮 `Augment` 无裁切 3D 光波/粒子/720° 翻转硬币 + 双翼原位动效）与 48 kHz 纯程序化玻璃钟琴/金属投币音效合成器 |
| | `ui/FileBrowser.kt` | SMB/WebDAV/SAF 文件名智能清洗（`formatDisplayFileName`）、列表/网格双视图切换、行尾/底部离线图标、`SpatialPullToRefreshBox` 与自动分页守卫 |
| | `ui/OfflineScreen.kt` | 内置零网络「离线缓存」页面（存储概览、下载任务实时进度/网速、已缓存影片本地海报/播放/删除）、剧集季缓存烟熏浮层与暗玻璃状态下载钮 |
| | `ui/Dialogs.kt` · `ui/PluginUi.kt` · `ui/VideoDetail.kt` · `ui/SharedArtLoads.kt` | 来源切换与添加表单、插件管理与 `FLAG_SECURE` 双模式登录（设备码扫码 / WebView）、通用详情控件与封面并发去重取消、应用设置（`620 dp` 限高 + 窗口预设 + AI 实验室原生 Mono2Stereo 开关）、搜索弹窗与播放记录 |
| | `ui/Cinema.kt` | 播放器总容器：Media3 / 3D MVC 分发、首帧激活微标、字幕/ASS/PGS/弹幕锁 `fittedRect`、片头片尾跳过、系统 `STREAM_MUSIC` 音量双向同步 |
| | `ui/Controls.kt` | `+7°` 前倾对称底控胶囊、音量/倍速/空间场景互斥浮层、2D/3D 严格隔离的右翼设置抽屉（含原生 2D 转 3D 开关与柔和/标准/强烈三档强度及实时状态） |
| | `ui/SeriesWing.kt` | Emby/Jellyfin 追剧左侧 `+16°`（`304 dp`, `z = 28 dp`）多季选集浮窗（含正序/倒序切换与自动连播开关） |
| | `ui/BiliWings.kt` | B 站左翼 `+16°`（`312 dp`, `z = 28 dp`）Photon 气泡弹幕流与带 16:9 缩略图/正序倒序的选集面板、右翼 `-16°`（`396 dp`, `z = 28 dp`）原生评论区与紧凑互动条 |
| | `ui/SpatialTimeline.kt` · `ui/SpatialScreenGestures.kt` · `ui/SpatialGestureHud.kt` · `ui/GestureSettingsDemo.kt` | `44 dp` 宽容眼控进度条与按需挂载悬浮时间预览；全银幕双击/长按倍速/无上限横滑调进度手势仲裁器、变形 Mini HUD 与暂停常驻提示、设置页实时矢量演示窗与手感微调 |
| | `ui/OverlayLayout.kt` | 纯 JVM 几何布局计算：`computeFittedVideoRect`、`computePlayerAugmentOffsets`（`bottomBarOffsetY = -vertInset + 14f`）、`computeTargetPlayerWindowSize`、`resolveWindowResizePlan`、`resolvePlayerCaptionBarVisible`、`computePgsCueRect`、片头片尾区间判定 |
| | `ui/Screen.kt` | `SpatialView` 3D 银幕宿主：`videoEntity`、`vignetteEntity`、屏后无裁切柔光 `Augment`、碰撞盒眼控点击与 `depthWrite = false` 渲染分层 |
| | `ui/Ambient.kt` | `24×14` 色场提取与 24 Hz 平滑、圆角 SDF `PhotonGlowBitmapRenderer`、`PhotonGlowRenderGate`、单 Stage 双球面 `CinemaEnvironmentStage`（程序化 `-Z→+Z` 极轴球 + `PICO_BITMAP_TEXTURE_V_FLIPPED` 定向幕布）与 `CinemaEnvironmentStageController` |
| | `ui/VignetteOverlay.kt` | 纯黑影院零拷贝 `P010` 前遮罩像素生成器（C2 五次 SDF + 双坐标蓝噪声三角抖动） |
| **原生与预编译** | `cpp/titles.c` · `cpp/pure_ass_jni.c` · `cpp/pure_js_jni.c` | CMake 构建的 `libpure.so`、`libpureass.so` 与 `libpurejs.so`（`-Wl,-z,max-page-size=16384`；QuickJS-ng `v0.19.0` 源码由 Gradle `:app:prepareQuickJsSource` 按 SHA-256 缓存拉取，零第三方 C 源码入库） |
| | `app/libs/PureMvc.aar` | 源自 `SpaceMvcEngine` 的 3D MVC 原生 AAR（权威 16 KiB `libpuremvc.so` + `libedge264mvc.so`） |
| | `app/libs/SpaceIsoProbe.aar` | FFmpeg JNI 音频解码库（`libffmpegJNI.so`）与辅助原生库（`libdiscprobe.so`） |
| | `player/stereo/Mono2StereoModelStore.kt` · `app/src/main/jniLibs/arm64-v8a/` | 8 个随包原生库（Mono2Stereo JNI/module、QNN HTP V81、libc++/dmabufheap）；模型不随包，在 B3110 上从当前系统播放器 APK 动态提取整个 `assets/mono2stereo/` 子树，按源快照刷新缓存，不设固定模型版本/哈希门槛；原生初始化失败时自动恢复 2D 播放 |
| | `scripts/align_elf_16k.py` | 对 3 个 `PT_LOAD` 段的 `libmono2stereo_{jni,module}.so` 执行 16 KiB 虚拟地址重排 + ADRP/动态指针/符号/重定位修正；已对齐文件幂等跳过 |
| **图标资源** | `app/src/main/res/mipmap-{mdpi..xxxhdpi}/ic_spatial_launcher.png` · `res/drawable/icon_3d_*` | 3 层 3D 空间图标与 5 档全密度启动器图标（覆盖 B3110 原生 `320 dpi`） |
| **自动化测试** | `app/src/test/java/dev/njzy/purevideo/*Test.kt` | **389 项 JVM 单元测试**（跨 17 个测试套件：`CoreTest` 186、`SpatialScreenGesturesTest` 38、`UpdatePolicyTest` 28、`SabrTransportTest` 20、`BiliHighBitrateStreamingTest` 16、`CinemaMultiWindowTest` 16、`BiliKeepAliveAndPlaybackStabilityTest` 14、`PluginRuntimeTest` 13、`EmbyJellyfinCompatTest` 11、`YouTubePluginContractTest` 11、`LanMediaDiscoveryTest` 9、`MainlineFixesTest` 7、`SpatialOnboardingTest` 6、`SmbServerRootTest` 5、`LanDiscoverySessionTest` 4、`PlayerControlsAutoHideTest` 4、`VaultSourceTest` 1），覆盖原生空间银幕快捷手势与控制栏自动收起、动态 JS 插件沙箱与真实 QuickJS-ng 插件契约、纯 Kotlin UMP/SABR 直播与点播、Emby/Jellyfin 局域网发现与方案 A 兼容回归、Vault 未来类型宽容跳过、B 站模块化核心、3 层持久化、离线缓存、HDR/DV、3D MVC、原生 Mono2Stereo 与空间交互策略 |

---

## 3. 原生动态库清单（`arm64-v8a`，共 16 个）

Release APK 中全部 16 个原生 `.so` 均强制通过 `llvm-readelf -l` 校验，所有 `PT_LOAD` 段对齐严格为 `0x4000`（16 KiB）：

1. `libpuremvc.so` — 来自 `PureMvc.aar`（`SpaceMvcEngine` 3D MVC 解复用、多线程调度与 GLES 3.0 渲染）
2. `libedge264mvc.so` — 来自 `PureMvc.aar`（`app/build.gradle.kts` 将 `PureMvc.aar` 置顶并配置 `pickFirsts` 锁定 16 KiB 权威版本）
3. `libpureass.so` — CMake 静态链接自编译 `libass 0.17.3 + harfbuzz 10.1.0 + fribidi 10.16 + freetype 2.13.3`
4. `libpure.so` — CMake 静态链接 `libbluray.a + libudfread.a`（蓝光原盘扫描）
5. `libffmpegJNI.so` — 来自 `SpaceIsoProbe.aar`（Media3 FFmpeg 多声道音频解码）
6. `libdiscprobe.so` — 来自 `SpaceIsoProbe.aar`
7. `libandroidx.graphics.path.so` — 来自 AndroidX Graphics Path
8. `libmono2stereo_jni.so` — B3110 原生 Mono2Stereo JNI 桥接（`Mono2StereoJNI.kt` 符号入口；`align_elf_16k.py` 重排）
9. `libmono2stereo_module.so` — B3110 原生 Mono2Stereo 推理/合成管线（`align_elf_16k.py` 重排）
10. `libQnnHtp.so` — Qualcomm QNN HTP 运行时
11. `libQnnSystem.so` — Qualcomm QNN System 运行时
12. `libQnnHtpV81Stub.so` — B3110 HTP V81 存根（实际 `libQnnHtpV81Skel.so` 由设备 vendor 提供，APK 中裁剪）
13. `libc++_shared.so` — NDK 27 16 KiB 对齐版 C++ 共享运行库
14. `libc++.so` — Mono2Stereo 依赖的 C++ 运行库
15. `libdmabufheap.so` — Mono2Stereo 依赖的 dmabuf heap 库
16. `libpurejs.so` — CMake 编译 `pure_js_jni.c` + Gradle SHA-256 缓存拉取的 QuickJS-ng `v0.19.0`（MIT）amalgamation（~767 KiB，不含 `QJS_BUILD_LIBC`，`-Wl,-z,max-page-size=16384`）

---

## 4. 3 层设置持久化架构（`Models.kt` / `Vault.kt`）

为彻底消除跨片状态污染与旧配置迁移负担，`v1.0.27+` 将全部播放器设置严格划分为三层边界：

| 层级 | 范围与存储载体 | 字段清单 | 生命周期规则 |
| --- | --- | --- | --- |
| **Tier 1 · 会话态** | 仅内存（**永不落盘**） | `colorMap`（恒重置 `2 / PASSTHROUGH`）、`autoCrop`（2D 恒 `1 / 关闭`）、`mvcAutoCrop`（3D MVC 恒 `0 / 开启`）、`aspect`（`0 / 原始`）、`mode` & `swap`（每次由 `detectStereoOnOpen` 自动识别）、`stereoDisparity`（`0f`）、`delay`（`0f`）、`playSpeed`（`1.0f`，仅追剧连播/切集通过内存 `carrySpeed` 继承）、`aiStereoEnabled`（恒 `false`）、`native`（恒 `false`） | 每次打开新视频自动重置或自动识别；读取旧版 JSON 时自动忽略并剔除历史残留键 |
| **Tier 2 · 单片态** | `PersistedVideoPrefs`（按 `t.key` 独立存储） | 仅 `pos`（断点进度）、`audio`（已选音轨）、`text`（已选字幕轨） | 严格单片隔离，零跨片泄漏 |
| **Tier 3 · 全局态** | `GlobalCinemaPrefs` + 窗口尺寸键 | **窗口尺寸**：`browse_w`/`browse_h`、`screen`（播放器宽度）；**空间氛围与银幕外观**：`pureBlack`、`pureBlackHideHands`、`envDim`、`envTint`、`feather`、`glowEnabled`、`glow`、`corner`；**音频与播放体验**：`spatial`、`autoPlayNext`、`autoPauseOnDoff`（默认 `true`，经 `parseGlobalCinemaPrefsJson()` 兼容旧版 JSON）；**2D 转 3D**：`aiStereoFeatureEnabled`、`aiStereoStrength`（柔和/标准/强烈映射原生 mode `1/2/3`）；**字幕外观**：`size`/`color`/`outline`/`bg`/`height`/`dim`/`depth`/`opacity`/`assRichRender`；**B 站弹幕偏好**：`dmMode`/`dmScale`/`dmAlpha`/`speed`/`dmDim`/`biliArea`/`biliDm`；**文件浏览视图**：`fileViewMode` | 跨视频、跨冷启动持久保留；`biliDm` 仅作用于 B 站，非 B 站源恒定关闭弹幕且不覆写 B 站偏好 |

- **加密凭据存储**：Emby/Jellyfin Token、SMB 账号密码、WebDAV 凭据、B 站 Cookie 均经 Android Keystore AES-GCM 加密写入 `Vault.kt`，执行 `adb shell pm clear dev.njzy.purevideo` 后 100% 清除。

---

## 5. 双窗口尺寸持久化与静态约束（`Main.kt` / `Library.kt` / `Browse.kt`）

- **浏览窗口（`browse_w` / `browse_h`）**：支持设置页三档预设（`紧凑 1120` / `标准 1280` / `宽幅 1536`）与空间自由角拖（`320 ms` 防抖持久化，安全钳位 `860..2700 × 520..1800 dp`），冷启动与退出播放页均精准还原。
- **影院窗口（`screen`）与比例收敛顺序**：持久化宽度并结合当前生效画面比例（含自动裁切后的 `2.40:1` / `4:3` / `9:16`）由 `computeTargetPlayerWindowSize()` 计算目标高度；窗口切换或比例变化时严格遵循 **`NonUniformResizable` → `resizeCurrentWindowContainer` → 收敛校验（`<= 16 dp`）→ `UniformResizable`**，并同步驱动系统底部 `CaptionBarType`（`Default` / `AutomaticHide`）随控制条显隐联动，确保底控栏、双翼与 PICO 系统图标紧贴画幅边缘。
- **两条平台硬约束**：
  1. **严禁**在切换 `isPlayer` 时动态修改 `Modifier.windowConstraints` 上下限（PICO `WorldSpace` 会在 ~140 ms 后异步派发 `BOUNDARY_CHANGED` 覆写刚设置的窗口尺寸）；
  2. `LaunchActivity` 必须保留完整 `android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|density|..."`，防止横竖屏比例拖拽触发 Activity 销毁重建。

---

## 6. 原生 Mono2Stereo 2D→3D 数据流（`v1.0.43`）

> 包体与关闭 3D 影响、完整生命周期、HDR/光学叠加及验证边界见 [docs/NATIVE_2D_TO_3D.md](NATIVE_2D_TO_3D.md)。

```text
ExoPlayer / MediaCodec (2D 视频)
  → ImageReader(PIXEL_FORMAT_PRIVATE=34, HardwareBuffer, 8 slots)
  → NativeMono2StereoRuntime.submit (JNI: libmono2stereo_jni + libmono2stereo_module + QNN HTP V81)
  → SurfaceTexture (DIRECT_3D 全宽 SBS，HDR 时默认 RGBA_1010102，SDR 时 RGBA_8888)
  → AiStereoProcessor GLES3 后处理
      ├─ HDR10/HLG: RGBA16F + SCRGB_LINEAR (0x3350)，PQ/HLG EOTF + BT.2390 MaxRGB (156 nit)
      ├─ Dolby Vision DM v4.0: DV BT.2020 Power-2.16 → extended linear scRGB
      ├─ SDR: RGBA8
      └─ 逐眼裁切 + 羽化/圆角 SDF + 65 ms 节流 24×14 色场 → PhotonGlow / Ambient
  → PICO SurfaceRenderTexture (SIDE_BY_SIDE) → videoEntity
```

- **进程级生命周期**：`NativeMono2StereoRuntime` 单例只初始化一次模型/QNN 上下文；首次先检查 `filesDir/mono2stereo/` 的非空 `mono2stereo_sv_module.cpt` 与源快照侧车，必要时从 B3110 系统播放器只读 APK 提取整个 `assets/mono2stereo/` 子树并原子替换缓存（不校验固定版本或 SHA-256）；无法提取且无可用缓存时初始化返回错误，`Cinema.kt` 关闭 AI 3D、恢复普通 2D 并提示 `2D 转 3D 开启失败，已恢复 2D 播放`；切换开关仅换绑 SBS Surface 与清空会话队列；`AiStereoProcessor.invalidateDepth()` 在 Seek 时清空待处理帧并令下一帧携带 `seek=1/min_idx`。
- **输入尺寸与帧率**：`resolveMono2StereoDecodePlan` 镜像系统播放器策略（任一边 `> 4096` 或 `>= 16,777,216` 像素拒绝；`> 30 fps` 且短边 `> 1440` 缩放到短边 1440；SBS 宽为两倍）；`resolveMono2StereoAlgorithmFrameRate` 区分解码轨正帧率与时间戳统计负帧率，未知 `-30`，上限 `60`。
- **色彩与 HDR 元数据**：`AiStereoProcessor` 不把原生 SBS 直接上屏，而是在 `RGBA16F scRGB` 或 `RGBA8` 上复用 PureVideo HDR 色彩策略与后处理；`SpaceSurfaceHdrMetadataReader` 反射复制静态 `SMPTE2086` / `CTA861.3` / `HDR10+` 元数据到最终 Surface，不可用时降级为 JSON 中的 `data_space`/`hdr.type`。
- **支持边界**：仅对非 MVC 3D 的 2D Media3 播放生效；HLG 与 Dolby Vision 的独立真机实播仍需后续在《八仙！》等片源上单独确认（当前已真机验证 HDR10 与 SDR）。

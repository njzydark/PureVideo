# 播放引擎、HDR/杜比视界、3D MVC、多源流媒体与字幕（`docs/PLAYBACK_AND_MEDIA.md`）

本文档详述 PureVideo **`v1.0.42`** 的双播放引擎调度、B3110 真机 HDR 零拷贝与 `RGBA16F` 浮点特效管线、杜比视界 DM v4.0 实证红线、2D & 3D MVC 自动去黑边防抖锁死、分辨率单一真相来源、摘下头显自动暂停、3D 蓝光 MVC 秒开架构、多协议媒体源、原生 `libpureass.so` 字幕系统与 B 站 90 Hz VSync 弹幕渲染引擎；当前 `feat/realtime-2d-to-3d-native` 分支新增原生 Mono2Stereo 实时 2D→3D（详见第 11 节）。

---

## 1. 双播放引擎调度（`ui/Cinema.kt`）

| 媒体类型 | 播放引擎 | 输出与合成路径 |
| --- | --- | --- |
| Emby / Jellyfin / SMB / WebDAV / B 站 / 本机 2D、HDR10、HDR10+、HDR Vivid、HLG、杜比视界、非 MVC 3D（SBS/OU）、2D 蓝光 ISO | **Media3 `1.6.1`（`Media.kt`）** | 默认 **100% 零拷贝直连 `SurfaceRenderTexture`**（`P010` / `NV12`）；仅在开启透视羽化、动态柔光、环境染色、自动去黑边、3D 换眼或 GPU 色调映射时按需接入 `Eyes.kt` |
| 3D 蓝光原盘 MVC ISO（SSIF / 双 M2TS） | **`PureMvc.aar`（`MvcPipeline.kt`）** | `SpaceMvcEngine` 多线程 NEON `edge264-mvc` → Triple-Buffered GLES 3.0 真双眼全宽 SBS（`3840×1080`）→ `videoEntity` |

---

## 2. HDR 方案 A：零拷贝 `P010` 直通与 `RGBA16F` 浮点特效（B3110 实证）

`LaunchActivity` 显式设置 `window.colorMode = COLOR_MODE_HDR`（回退 `WIDE_COLOR_GAMUT`）。在 `v1.0.27+` 三层策略下，每次打开视频默认以 **`ColorMappingMode.PASSTHROUGH (2)`** 与 **2D `autoCrop = OFF`** 起播，确保开箱即享最高画质与最低功耗。

### 2.1 四级硬件加速与画质保真路径（`VideoColorPolicy.kt` + `Eyes.kt` + `VignetteOverlay.kt`）

1. **纯零拷贝 `P010` 直通（默认路径）**
   - 当 `shouldBypassEyesForHdrPassthrough()` 为真（无透视羽化、无柔光、无环境染色、无自动去黑边、无 3D 换眼与 3D 裁切）时，完全绕过 `Eyes.kt`，由 MediaCodec 将 10-bit `P010` + `HAL_DATASPACE_BT2020_PQ / HLG` 硬件帧零拷贝直出至 PICO `SurfaceRenderTexture`。
2. **纯黑影院零拷贝无损羽化（`VignetteOverlay.kt`）**
   - 当处于 **纯黑影院（`pureBlack`）+ HDR 直通 + 开启边缘羽化 + 未开启柔光/换眼/去黑边**（`shouldUsePureBlackZeroCopyVignette()`）时，主视频 `videoEntity` **继续保持 100% 零拷贝 `P010`（`BlendingMode.OPAQUE`）**；
   - 在银幕前方 `+1.5 mm`（`SortAsUIElementComponent(distanceBias = -0.004f)`，**无 `CollisionComponent`** 不拦截眼控）挂载轻量 `#000000` `UnlitMaterial(BlendingMode.TRANSPARENT)` 遮罩，采用与 `Eyes.kt` 同源的 C2 五次 Smootherstep 圆角 SDF，并施加双坐标 Interleaved Gradient Noise 蓝噪声三角抖动（`[-0.5, +0.5]` LSB）根治暗部 8-bit 色带。
3. **2D 手动画幅裁切 100% 零拷贝（`VideoComponent.trimMarginRect`）**
   - `computeVideoTrimMarginRect()` 为 2D 下的 `16:9` / `2.39:1` 手动裁切计算像素矩形，直接下发给 `VideoComponent.trimMarginRect(Rect)`，无需进入 `Eyes.kt`（3D 打包 SBS/OU 自动回退 `Eyes.kt` 逐眼 UV 裁切）。
4. **开启空间光学特效时的 `RGBA16F` 浮点管线（`Eyes.kt` + `VideoColorPolicy.kt` + `Screen.kt` + `ScreenRenderers.java`）**
   - **HDR10 / HDR10+ / HDR Vivid / HLG**：协商 **GLES 3.0 `RGBA16F`（`EGL_COLOR_COMPONENT_TYPE_EXT = 0x3339 / FLOAT = 0x333B`, `visual = 0x16 HAL_PIXEL_FORMAT_RGBA_FP16`）+ `EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT (0x3350)`**。片元着色器使用 fp32 精确执行 ST.2084 PQ / HLG EOTF，标定至 B3110 原生 `156.0 nit` 参考白（`0..62.5 nit` 1:1 零损耗保持 `p0 = 0.0` 纯黑，`62.5..1000+ nit` 施加 ITU-R BT.2390-10 MaxRGB 柔肩高光滚降防止 `spruntime` 线性高光硬裁切）；同时通过 `resolveHdrLinearPrimaryBt2020()` 保留 **`uBt2020 == 0` 非 BT.2020 原色兜底**（罕见 BT.709 原色 PQ/HLG 流不做误增益矩阵转换）。独立的 `36×144` 采样 FBO 执行 BT.709 sRGB 色调映射，为 `24×14` 动态柔光与四边黑边扫描提供准确色场。
   - **杜比视界 DM v4.0 实证与防发灰红线（`v1.0.36` / `v1.0.37`）**：
     - **B3110 实证硬件行为**：PICO Space Pro（B3110）系统配置 `/vendor/etc/dolby_vision.cfg`（`TPrimaries = BT.2020`、`TEOTF = POWER`、`Tgamma = 2.16`、`Tmax = 156`）下，`c2.dolby.decoder.hevc`（DM v4.0）在 `PASSTHROUGH` / `FILMIC` 模式下**直接输出 `BT.2020 + POWER gamma 2.16`** 像素（且 4K DV 硬解实出 `2560×1440`、`cs = 6 (BT.2020)`）；而在 `AUTO` 模式（`COLOR_TRANSFER_SDR_VIDEO`）下输出 `3840×2160`、`cs = 1 (BT.709)`。
     - **不可破坏的代码红线**：`ScreenRenderers.java` 通过 `onOutputFormatChanged()` 上报解码输出色域写入 `HdrColorInfo.decodedOutputBt2020`。当 DV 启用空间特效（羽化 / 动态柔光 / 自动去黑边）且 `decodedOutputBt2020 == true`（`shouldUseDolbyVisionScrgbLinear()`）时，`Eyes.kt` **必须**协商 **`DV_RGBA16F + EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT (0x3350)`**，并在主着色器走 `uHdrLinearMode == 3`：**`pow(sampled, 2.16) → bt2020ToExtendedSrgbLinear()`**（实机色差降至 **`~1.3/255`**，与零拷贝直出几乎完全一致；8-bit 采样 FBO 与非 scRGB 回退路径走 `ShaderTransfer.DV_BT2020_SDR`）。**严禁**将其误当 ST.2084 PQ 重复做 EOTF，也**严禁**直接输出至 `EGL_NONE`（sRGB/BT.709）导致广色域坍缩发灰；仅当 `decodedOutputBt2020 == false`（如 `AUTO` 模式 `cs = 1`）时才协商 `DV_RGBA16F + EGL_NONE` 1:1 透传。无原生 DV 解码器环境下由 `ScreenRenderers.java` 自动回退至 **HEVC Main10 HDR10 基础层**。
   - **硬件映射（`AUTO`）与电影映射（`BT.2390`）**：`AUTO` 模式在 API 31+ 开启 `KEY_COLOR_TRANSFER_REQUEST = COLOR_TRANSFER_SDR_VIDEO`，并通过 `onOutputFormatChanged` 避免双重映射；针对高通 `c2.qti.*` 偏暗的 1000→100 nit 保守 LUT 启用 `ShaderTransfer.HW_SDR_LIFT` 校准（杜比视界 DM v4.0 跳过不重复提亮）；`BT.2390` 模式执行 GPU ITU-R BT.2390-10 MaxRGB 保色相映射。

### 2.2 B3110 实机硬件排雷结论（严禁回退）

- **绝不回归 HDR10 零拷贝 `P010` 直通路径**：无需要 `Eyes.kt` 的空间特效时必须保持 `shouldBypassEyesForHdrPassthrough() == true`。
- **绝不破坏 B3110 杜比视界 `BT.2020 + POWER gamma 2.16 → SCRGB_LINEAR` 路径**：`decodedOutputBt2020 == true` 必须走 `DV_RGBA16F + SCRGB_LINEAR (0x3350)`，严禁回退至 `EGL_NONE` 发灰或误走 PQ EOTF。
- **保留非 BT.2020 PQ/HLG 原色兜底**：`resolveHdrLinearPrimaryBt2020()` 在 `uBt2020 == 0` 时直通线性原色，不强乘 BT.2020→sRGB 矩阵。
- **禁用 `EGL_GL_COLORSPACE_BT2020_PQ_EXT (0x3340)` 于 RGB `SurfaceRenderTexture`**：PICO `spruntime` 对 RGB 纹理的 `BT2020_PQ` 仅做色域矩阵而不做完整 PQ EOTF，会将纯黑底噪抬灰至 `p0 = 2.5–3.4`。
- **定量择优保留 `SCRGB_LINEAR (0x3350)` 而非 `BT2020_LINEAR (0x333F)`**：两者在 B3110 上均维持 `p0 = 0.0`，但在高饱和色域像素对比零拷贝 `P010` 时，`SCRGB_LINEAR` 的 MAE 更低。
- **勿依赖 `MeshModel.colors` 顶点 Alpha 或 `RAW_AND_BLURRED` `Blurred` 路径**：B3110 实测默认 `VideoMaterial` 忽略顶点颜色；`RAW_AND_BLURRED` 的 `mx_videoreflectiontexture.glsl` 跳过 PQ/HLG EOTF 与暗场门控导致暗场灰雾且在 `SpatialView` 中遮挡画面。

---

## 2.3 2D & 3D MVC 自动去黑边防抖锁死（`v1.0.37`）

为彻底消除暗场、字幕、胶片噪点与不对称夜空触发的自动裁切频繁闪烁与窗口跳变，2D 与 3D MVC 双引擎采用统一的防抖与画幅吸附策略：

- **2D `Eyes.kt`（`detectFrameBlackBarsFromRgba` + `snapDetectedBlackBars` + `BlackBarStabilizer`）**：
  - **高精度采样 FBO**：离屏采样 FBO 升级至 **`36×144`**（`0.69%/行`，`< 0.25 ms` GPU），按单调时钟 **`~5.5 Hz`（`>= 180 ms`）** 独立节奏扫描，与 24/30/60 fps 视频帧率解耦；
  - **抗噪点与内嵌字幕侧翼采样**：允许单行/列约 `7%` 异常噪点（`lum <= 18`），并通过左右外侧翼黑边校验容忍居中内嵌字幕落入底/顶黑边区；暗场、字幕卡、不对称夜空/暗地一律返回 `null` 保持现有锁定；
  - **标准影院画幅吸附**：将对称上下/左右黑边吸附至经典画幅（`2.39:1`、`2.20:1`、`2.00:1`、`2.76:1` 及 `3:2`、`4:3`、`1:1`），消除 1–2% 量化漂移；
  - **单调时钟防抖状态机**：首锁需连续稳定 **`2.2s`**（`minInitialSamples = 6`）；一旦锁定真实电影黑边（`>= 7%`）**严禁暗场继续加深裁切**；仅当上下两侧均出现大面积真实亮画面（真 IMAX 全画幅）且持续 **`3.5s`**（`minShrinkSamples = 10`）才允许解锁回弹；每次裁切提交后强制 **`10.0s` 冷却期**；
  - **重建无缝继承**：`Eyes` 因开关羽化/柔光重建时通过 `initialActive` 无缝继承当前锁定黑边，不弹回 16:9。
- **3D MVC `SpaceMvcEngine`（`PureMvc.aar` · `detectLetterboxYuv420` + `snapMvcLetterboxFrac` + `MvcLetterboxStabilizer`）**：
  - **硬性红线**：当 Y 平面扫描遇到暗场、不对称夜空/地面或单侧模糊黑边时，**必须返回 `false` 保持上一帧裁切，严禁返回 `0.0f`**（历史上返回 `0.0f` 曾导致频繁瞬时退回满屏闪烁）；仅当上下黑边均 `< 32 px` 且双侧边缘均为真实亮画面时才可上报 `0.0f`；
  - 同样内置抗噪点（16 列容忍 `<= 1` 离群列）、居中字幕外侧翼验证、标准蓝光画幅吸附（`2.40:1 = 0.128f` / `2.20:1 = 0.096f` / `2.00:1 = 0.056f`）、锁定 `>= 7%` 禁止暗场加深、10 样本（`~1.7s`）首锁、18 样本（`~3.0s`）真 3D IMAX 解锁以及 **`220 帧 + 9,000 ms`（`~9s`）双条件冷却期**。

---

## 2.4 分辨率单一真相来源与宽幅精准分档（`v1.0.38`）

针对硬解缩放（如 B3110 4K 杜比视界在 `PASSTHROUGH` 下输出 `2560×1440`）和 2.39:1 宽幅裁切片源（如 `3840×1600`、`1920×800`）曾导致底控徽章与右侧技术面板不一致的问题，`VideoColorPolicy.kt` 建立单一真相来源：

- **`VideoResolutionTracker` & `resolveCanonicalVideoDimensions()`**：严格分离「片源原始分辨率（`sourceW × sourceH`）」与「解码器输出分辨率（`decodedW × decodedH`）」，始终优先以片源原始分辨率作为 UI 徽章与片源规格基准，仅在容器元数据缺失时回退解码输出尺寸；切集、切画质或引擎重建时统一 `reset()` 清除残留。
- **`formatVideoResolutionBadge()`**：同时兼容 16:9 与 2.39:1/2.40:1 宽幅裁切的精准分档——`8K`（`w >= 7600 || h >= 4300`）、`4K`（`w >= 3400 || h >= 2000`）、`2K`（`w >= 2400 || h >= 1350`）、`1080P`（`w >= 1800 || h >= 1000`）、`720P`（`w >= 1200 || h >= 680`）。
- **`formatVideoSourceInfo()`**：当解码输出尺寸与片源尺寸差异超出宏块对齐（`> 16 px` 且非 90°/270° 旋转）时，底控继续准确显示片源徽章（如 `4K`），右侧诊断面板透明展示 `3840 × 2160（解码输出 2560×1440）· 杜比视界 ...`。

---

## 2.5 摘下头显自动暂停红线（`v1.0.33` / `v1.0.36`）

- **`HeadsetPresenceMonitor` / `HeadsetPresenceStateMachine`（`player/HeadsetPresenceMonitor.kt`）**：
  - **严禁在 `Lifecycle.Event.ON_STOP` 或 `SpatialContainerStateEvent.ON_UNSTAGED` 触发自动暂停**：B3110 真机实测表明，在 PICO OS 6 透视多窗口（`SHARED_SPACE`）下打开其他 App 会触发焦点切换、`ON_STOP` / `ON_UNSTAGED`，若据此暂停会导致多任务观影误停。`ON_STOP` **仅用于静默保存本地播放进度**。
  - **仅认两路真实摘下/息屏信号**：
    1. Android `Sensor.TYPE_PROXIMITY`（近距传感器，`450 ms` 防抖，且要求先观测到 `NEAR` 才允许 `FAR` 触发以免疫默认 `FAR` 模拟器）；
    2. Android `Intent.ACTION_SCREEN_OFF`（息屏硬信号，立即触发）。
  - 触发后统一通过 `Session.pauseForHeadsetDoff()` 平滑暂停 Media3 与 3D MVC 双引擎、保存并上报云端进度、唤出底控栏；戴回或亮屏仅解除锁存，**绝不突兀自动续播**。全局开关 `autoPauseOnDoff` 默认 `true`（经 `parseGlobalCinemaPrefsJson()` 向后兼容旧版 JSON）。

---

## 3. 3D 蓝光 MVC 原盘秒开与 0ms 热切（`MvcPipeline.kt` / `Disc.kt` / `AuthReader.java`）

### 3.1 预热句柄零拷贝移交与随机 Seek 防风暴
- **消除二次冷扫盘**：`resolveDisc()` 以 `decoderThreads = 0`（全核自适应 NEON）打开 `MvcBlockSource` 与 `MvcDiscEngine.open()`，对包含 3D 立体标题的原盘将其连同已热好的 **32 MiB UDF/MPLS/CLPI 缓存与 302 直链缓存** 注册至线程安全的 `PrewarmedMvcRegistry`（60 秒自动过期，取消标题选择、切 2D 标题或退出播放立即 `release()`）。选片进入 `MvcPlaybackSession` 时原子 `take()` 接管，**`open_ms = 0`、`selectTitle_ms = 0–1 ms`**，从头起播首帧压至 **`~279 ms`**。
- **`AuthReader` 紧凑随机探测窗口**：针对 `BdavDemuxer::findSsifSeekOffset()` 的 SSIF 二分 Seek 小包读取，随机小探测（`sequentialStreak == 0 && length <= 256 KiB`）采用 `256 KiB` 探测窗口且不触发 `12 MiB` 后台预读；仅顺序流或 `>= 512 KiB` 大媒体块启用 `2 MiB` 窗口 + `12 MiB` 双线程异步预读，将断点续播 HTTP 请求减少 **60%**、首帧提速 **6×**。

### 3.2 播放中开关虚化 / 柔光 0ms 热切
- **引擎保活 + Surface 热切**：`MvcPlaybackSession.updateSurface()` 结合 `MvcSurfaceSwapController` 在 `renderThread` 安全执行 `eng.setSurface()` 并在解绑期挂起渲染循环；`Cinema.kt` 通过 `resolvePlayerKeepAliveKey()` 保持引擎在 Surface 变更时绝不销毁重建。
- **3D MVC 恒定透明材质**：`shouldUseTransparentVideoMaterial()` 在 `isMvc3d == true` 时恒定使用 `VideoMaterial(BlendingMode.TRANSPARENT)` + `setDepthWrite(false)`（`PureMvc` GLES3 着色器在 `uFeather == 0` 时输出 `alpha = 1.0`），开关羽化/柔光仅实时更新 uniform，**0 ms 瞬切、0 次重扫盘、0 黑屏**。

### 3.3 3D 独立自动去黑边、防晕与空间音频
- **独立 `mvcAutoCrop`**：与 2D HDR 的 `autoCrop`（默认关）分离，3D MVC 独立默认开启 `mvcAutoCrop = 0`（不破坏 2D HDR 零拷贝），避免硬编码 `2.39:1` 蓝光上下黑边吞噬羽化圆角与上下柔光，且支持 IMAX 全画幅镜头自动回弹。
- **立体模式与眼序自动识别**：每次打开经 MPLS（3D MVC）、SEI `payloadType = 45`（`SeiStereoParser.kt`）、容器 `StereoMode` 与文件名自动识别，**永不持久化 `mode`/`swap`/`stereoDisparity`**；视差偏移经 `sanitizeStereoDisparity()` 严格钳位在 **`±0.15f`** 内防晕。
- **无损多声道与 PICO 空间音频**：`DtsHdFramer`（`TrueHd.kt`）将 BDAV `0x85` 的 DTS Core（`7F FE 80 01`）与 XLL（`64 58 20 25`）配对为完整 AU 送入 `FfmpegPcmBridge`；`SpatialAudioTrackExtension` 严格在 **Android 主线程** 于 `AudioTrack.Builder.build()` 前同步挂载并随后显式 `enableSpatialAudio(true, track)`；Auto 模式自动将 `<= 2ch` 路由至 `OBJECT`（银幕定位），`>= 3ch`（5.1/7.1）路由至 `AMBIENT`（头部追踪 HRTF 空间环绕声）。

---

## 4. 全媒体源与传输韧性

- **SMB v2/v3（`Smb.kt` + `SmbDataSource.kt`）**：
  - 引用计数 20s 保活 `SmbSessionPool` 消除视频 + 字幕 + MKV 字体并发关闭时的 TCP 撕毁竞态；
  - `SmbDataSource` 实现有序 **4 路并发 SMB 3.1.1 预读流水线**（首块 `256 KiB` 快启 → 顺序播放自动拉升至 4×1 MiB，局域网实测峰值 `34.55 MB/s`）；
  - `SmbMvcBlockSource` 提供 **32 MiB（`64 × 512 KiB`）无锁 LRU + 4 线程并行预取**，47 GiB 3D 蓝光原盘局域网稳锁 `24.0 fps / 0 丢帧`。
- **WebDAV（`Files.kt` + `Http.kt`）**：支持 `PROPFIND`、Basic/Digest 鉴权、跨源 302 自动剥离鉴权头（适配云盘代理/OpenList CDN 直链）与同目录 `.srt/.vtt/.ass/.ssa` 外挂字幕自动配对。
- **Emby / Jellyfin（`Emby.kt` + `Http.kt`）**：支持透明 `ClearLogo`、结构化 `VersionSpec` 多版本自动去重命名、演职员与相似推荐、片头片尾章节标记（`IntroStart`/`IntroEnd`/`CreditsStart`）、服务端外挂字幕拉取、Frame-0 `MediaStreams` HDR 预注入及 302 过期直链自动刷新；
  - **详情页主题背景音乐加固（`v1.0.36`）**：请求 `ThemeMedia` 时显式携带 `EnableThemeSongs=true&EnableThemeVideos=true`，同时兼容 `ThemeSongsResult` / `SoundtrackSongsResult` / `ThemeVideosResult`，自动识别并从可见剧集列表中隐藏 Emby 4.10+ 误扫入的伪 `"theme"` 剧集（`theme.strm` / `theme.mp3`，经 `isEmbyFauxThemeEpisode()` 与 `extractEmbyThemeFromRawEpisodes()` 提取播放），且所有跨主机 302 重定向由 `secureRedirectInterceptor` 强制剥离 `Cookie`/`Authorization`/`X-Emby-Token`/`X-Emby-Authorization` 鉴权头；
  - **合并多目录动画库封面回退（`v1.0.36`）**：针对 Emby 多目录合并剧集在 `DateCreated` 排序下顶层 `ImageTags` 为空的场景，`resolveEmbySeriesFallbackArtwork()` / `fillMissingSeriesArtwork()` 自动回退至同源季/剧主封面与背景图。
- **哔哩哔哩（`Bili.kt` + `Media.kt`）**：VIP QR 登录、WBI 签名、推荐换一换与无缝自动分页、**2 MiB 分片 `BiliChunkedDataSource`**（防 CDN 断流限速）、4K/HDR/DV/Hi-Res/Dolby Atmos 原位切换、云端进度心跳、左翼气泡弹幕流与右翼原生评论。
- **统一自动重试与测速（`PlaybackResilience.kt` + `AuthReader.java`）**：`PlaybackRetryController` 统一处理 Media3 与 3D MVC 异常（最多 3 次指数退避 `800 → 1600 → 3000 ms`，保留断点与蓝光标题索引、刷新过期直链与 302 缓存，稳定播放 5 秒后归零）；实时 1 秒滑动窗口网速（20×50ms 桶）直显诊断面板。
- **高铁 / 无网级离线缓存与本地优先秒播（`core/offline/*` + `Media.kt` + `Disc.kt` + `AssSubtitleEngine.kt`）**：
  - 缓存目录 `getExternalFilesDir("offline")/<taskId>/`（零额外权限、卸载自动清理），内含 `media.<ext>`（下载中 `.part` 完成原子 rename，3D 原盘保持 `.iso`）、本地 `poster.jpg`、`subs/sub_<i>.<ext>`（ASS/SRT/VTT/SUP）与原子替换 `index.json`（不存任何凭据）；
  - HTTP（Emby/Jellyfin/WebDAV）走 `Range` 206/200 断点续传，遇 `401/403/410` 自动刷新 302 直链继续；SMB 复用 `Vault` 凭据走 `512 KiB` 分块续传；单任务串行下载并强制 `StatFs` 剩余空间 `>= 剩余需下载 + 2 GiB` 门禁；
  - 连网在 Emby/Jellyfin/SMB/WebDAV 点播已完整缓存版本时，由 `findCompletedOfflineMatch()` 自动切换至本地 `file://` 零流量秒播；本地播放全面打通 HDR 零拷贝直通、杜比视界、本地 `libpureass.so` 外挂字幕（`fetchExternalSubtitleUtf8` 支持 `file://`）、本地 2D/3D MVC 蓝光 ISO（`FileMvcBlockSource` + `Disc` 本地只读句柄）与离线剧集左翼选集连播。

---

## 5. 原生 `libpureass.so` 字幕与图形字幕系统

- **原生 `libpureass.so`（`pure_ass_jni.c` + `AssSubtitleEngine.kt`）**：自编译 16 KiB 对齐静态版 `libass 0.17.3 + harfbuzz 10.1.0 + fribidi 10.16 + freetype 2.13.3`，同时支持外挂 `.ass/.ssa` 与 MKV 内嵌 `S_TEXT/ASS`（`AssCapturingExtractorsFactory` 截流原始 `CodecPrivate` 与对话事件）；右侧字幕面板可随时切换原生排版/纯文本模式。
- **内嵌字体与系统字体回退（`MkvFontScanner.kt`）**：异步扫描 MKV EBML 附件提取 `.ttf/.otf/.ttc` 字体注入 `libass`，缺失时自动回退 PICO `PICOSansSC` / `NotoSansCJK`。
- **字幕编码自动转码（`SubtitleCharset.kt`）**：`SubtitleTranscodingDataSource` 自动识别并无损转码 UTF-8 BOM、UTF-16 LE/BE、GB18030/GBK、Big5、Shift_JIS、EUC-KR 至 UTF-8。
- **PGS 图形字幕与黑边坐标重映射（`PgsCueCache.kt` + `OverlayLayout.kt`）**：`PgsCueCache` 在拖进度落入已见 PGS 区间时即时恢复显示；`computePgsCueRect()` 根据黑边裁切比例自动重映射并钳位在有效画布内。

---

## 6. B 站 90 Hz VSync 丝滑弹幕引擎与离屏精灵缓存（`ui/DanmakuEngine.kt` / `ui/Cinema.kt` / `ui/BiliWings.kt`，`v1.0.39`）

1. **隔断 `Cinema()` 根部 15 Hz 重组风暴**：
   - 将 `Cinema()` 顶层直接读取 `a.time` 的派生状态（`biliDanmakuPlan`、`toastReady`、`skipSeg`）统一收敛至 `derivedStateOf`，杜绝每 65 ms 轮询更新 `a.time` 时触发整棵播放器 Compose UI 树重组。
2. **VSync `withFrameNanos` 单调锁相插值时钟（`DanmakuPlayheadClock`）**：
   - `BiliDanmakuOverlay` 独立承载画内弹幕 `Canvas`，仅在 Draw 阶段读取 `withFrameNanos` 帧时钟（跳过 Compose 重组与布局阶段），以 `snapshotFlow` 锚定 `(reportedPosMs, monoNs, isPlaying, playbackSpeed)`：播放态按单调时钟乘以倍速连续平滑推进（90 Hz 逐帧丝滑移动），暂停零 CPU 冻结，Seek 或漂移 `>= 160 ms` 瞬时硬锁相，微小抖动柔和 PLL 收敛。
3. **二分游标活跃窗口 + 有状态不追尾分轨 + 并发上限（`DanmakuScheduler`）**：
   - 摒弃每帧 `O(N)` 全量遍历与无状态重排；每条入场弹幕经入口间隙 + 追尾公式（确保高速/长弹幕绝不在退出前追上前车尾端）锁定稳定轨道直至离屏，彻底消除半路跳轨/闪现；强制同屏硬上限（滚动 `52` 条、顶/底居中各 `7` 条），超载即丢弃免疫高能刷屏爆帧。
4. **离屏 `Bitmap` 精灵缓存（`DanmakuSpriteCache`）**：
   - `96` 条 `LruCache` 为每条入场弹幕仅首次离屏光栅化一次清晰黑色圆角描边（`Paint.Style.STROKE`）+ 主色填充文字，彻底移除每帧 `setShadowLayer` CPU 高斯模糊与 `measureText`；绘制阶段仅执行像素对齐 `drawBitmap` 并通过双帧延迟回收避免硬件绘制列表竞态，退出播放时完整释放。
5. **跨 6 分钟分片预拉与左翼零冗余折叠**：
   - `resolveDanmakuSegmentPlan()` 在每 6 分钟分片结束前 `18s` 预拉 `seg + 1`，由 `mergeDanmakuSegments()` 去重合并并保留上一分片末尾 `10s` 活跃弹幕，消除跨分片满屏蒸发；左翼 `BiliDanmakuStreamTab` 先通过 `O(log N)` `computeDanmakuStreamWindowSignature()` 校验 `(startIdx, endExclusive, activeIdx)`，未变化时直接跳过 `foldDanmakuStream()` 正则折叠。

---

## 7. B 站模块化全链路与真机播放失败排查红线（`core/source/bili/*` / `player/Media.kt` / `ui/Cinema.kt`，`v1.0.40`）

### 7.1 致命坑位实证：Media3 `HevcConfig.parseImpl:162` 导致 B 站 SDR 视频起播失败/无限重连
- **真机与模拟器实证现象**：B 站大量 SDR 稿件起播立即失败并持续“正在重连”，即使网络畅通、CDN HTTP 206 返回正常。
- **真实堆栈根因**：通过 `PureVideoPlay` / `PureVideoChunk` 抓取实机堆栈证实，Media3 `1.5/1.6` 上游 `androidx.media3.extractor.HevcConfig.parseImpl(HevcConfig.java:162)` 在解析 B 站 SDR **`hev1` (`codecid = 12`)** DASH 初始化段时，未校验 `vpsData.layerInfos` 是否为空就直接调用 `vpsData.layerInfos.get(0)`，抛出 `UnexpectedLoaderException(IndexOutOfBoundsException: index (0) must be less than size (0))`。若外层错误分类未将其识别为容器/解码回退异常，播放器会将其误判为网络断流并反复用同一条 `hev1` 流重连。
- **双重根修铁律（严禁回退）**：
  1. **SDR 编码优先级（`BiliCdnSelector.kt` / `BiliPlayUrl.kt`）**：在非 HDR/杜比视界的 SDR 清晰度档位上，强制按 **`AVC (7) > AV1 (13) > HEVC (12)`** 排序，默认起播即绕开缺陷 `hev1` 流；**`HDR10 (qn=125)` 与 `杜比视界 (qn=126)` 仍保持 10-bit `HEVC/DV` 优先**不受影响；
  2. **容器解析异常自动降级（`Cinema.kt`）**：`isContainerOrDecodeFallbackError()` 显式捕获 `UnexpectedLoaderException` 包装的 `IndexOutOfBoundsException` 与 `ParserException`（`ERROR_CODE_PARSING_*`），触发 `selectNextDecodeFallback()` 立即热切至同清晰度或相邻清晰度的备用编码流，绝不原地死循环重连。

### 7.2 B 站接口风控、CDN 容灾与发现页分区实证红线
- **严禁误传导致拒流的查询参数**：
  - `pgc/player/web/v2/playurl`（`BiliPgc.kt`）**严禁**携带 `drm_tech_type=2`（会触发版权流 DRM 限制导致无法播放）；
  - `x/player/wbi/playurl`（`BiliPlayUrl.kt`）**严禁**携带 `gaia_source=view-card`（容易引发空流或风控拦截）。
- **多 CDN 字节级热切（`BiliCdnSelector.kt` + `ResilientChunkedDataSource`）**：全量保留 `baseUrl + backupUrl` 并按国内 UPOS 优先、PCDN（`mcdn.bilivideo.cn` / `szbdyd.com`）与 IP 直连降权打分；`ResilientChunkedDataSource` 遇到 HTTP 200 提前 EOF、403/410/503/567、`IOException` 或超时（`isChunkFailoverEligible()`）时，在当前字节偏移无缝切换下一候选 CDN 节点，零黑屏不断流。
- **发现页 20/20 分区接口迁移（`BiliFeed.kt`）**：旧接口 `x/web-interface/dynamic/region` 已全面返回 `-404 啥都木有`。必须使用 **`x/web-interface/ranking/v2`（首选，覆盖 18/20 分区）+ `x/web-interface/newlist`（兜底与翻页，覆盖 `番剧 13` / `国创 167` 等全部分区）** 双解析器。
- **直播拉流、`-352` 自愈与 Cookie 续期（`BiliLive.kt` / `BiliClient.kt` / `BiliAuth.kt`）**：补齐 `buvid3/4`、`b_nut`、`b_lsid`、`_uuid` 与 `dm_img_*` WBI 指纹；遇 `-352` / `412` 自动刷新 WBI 密钥与风控 Cookie 并重试一次；扫码登录持久化 `refresh_token`，支持 RSA-OAEP `CorrespondPath` 静默续期；直播间支持 HLS 多线热切与 `BiliLiveDanmakuClient`（WSS + Brotli/Zlib 解压 + 90 Hz 实时弹幕）。
- **PGC 追番状态一致性（`BiliPgc.kt`）**：`pgc/view/web/season` 主体详情默认不返回个人追番态，必须并行查询 `pgc/view/web/season/user/status` 并合并 `follow` 状态，确保详情页「追番 / 已追番」准确回显。
- **B 站投币 / 三连风控红线（`BiliAuth.kt` / `BiliClient.kt` / `BiliActions.kt`，`v1.0.40`）**：B 站 Web 端 `/x/web-interface/coin/add` 与 `/x/web-interface/archive/like/triple` 对纯 Web 扫码 Cookie 普遍返回 `-403 账号异常,操作失败`（即便携带 `bili_ticket`、`buvid_fp` 与 `ExClimbWuzhi` 激活）。扫码登录统一升级为 `passport-tv-login/qrcode/auth_code` + `poll`（一次扫码同时拿 `access_key` 与完整 Web Cookie），投币 / 三连 / 点赞优先走 `https://app.bilibili.com/x/v2/view/{coin/add, like/triple, like}` + `AppSign` 表单签名（注意 App 端 `like` 参数约定 `0 = 点赞`、`1 = 取消赞`）。

---

## 8. 乐观 Seek 防回弹与长缓冲实时网速胶囊（`player/PlaybackResilience.kt` / `ui/Cinema.kt`，`v1.0.40`）

- **乐观 Seek 锚定（`PendingSeekTracker`）**：统一接入 `Session.seek()`、`Session.seekChapter()`、ExoPlayer `onPositionDiscontinuity(DISCONTINUITY_REASON_SEEK)` 与 3D MVC `onSnapshot`。拖拽进度条、快捷键跳进或切章节后，UI 立即稳停在目标位置，拦截底层落点前的旧 PTS 回弹；支持精准落点解锁、大 GOP 关键帧推进解锁、连拖覆盖与 `15 s` 超时兜底。
- **全协议实时网速测算与 350 ms 防闪胶囊（`BandwidthMeterSampler` + `BufferingHudDebounceTracker`）**：基于 `TrafficStats.getUidRxBytes` 滑动窗口覆盖 Emby / Jellyfin / SMB / WebDAV / B 站 / 3D MVC ISO 全部协议；瞬时 Seek 零闪烁，等待超 `350 ms` 后平滑淡入银幕中央垂直居中光球与状态胶囊（顶部 `56×56` 独立毛玻璃光球 + 下方居中 `正在定位 · XX MB/s` / `正在缓冲 · XX KB/s`），本地/离线片源自动隐藏网速仅示状态。
- **3D 蓝光原盘 ISO Seek 根修红线（`SpaceMvcEngine/native/src/bdav_demuxer.cpp` + `SmbDataSource.kt` + `MvcPipeline.kt`，`v1.0.40`）**：
  1. **SSIF 二分寻址必须双 PID 匹配**：3D 蓝光 SSIF 交错文件中约 40% 为 1.5–4.5 MiB 纯 Dependent 区间（`0x1012`）。`probeFirstPtsAtOffset()` 必须同时匹配 `baseVideoPid_ (0x1011)` 与 `depVideoPid_ (0x1012)`（绝不可仅查 Base PID 并在失败时盲目 `hi = mid - 1` 丢弃右半部影片）；引入按时长比例首探与邻域回退，并将真实光盘回退余量设为 `4.5 MiB`（`768` 对齐单元）确保 Seek 后首帧即包含完整 Dependent 视图；
  2. **Open-GOP 商用蓝光随机接入点识别**：商用 3D 蓝光帧 0 之后普遍为 Open-GOP（`SPS (7) + recovery_point SEI (6) + 非 IDR I-slice (1)`），严禁仅认 `nalType == 5` 导致 `waitingForIdr_` 满速空扫全盘至 EOF；`splitAnnexBToAu()` 同时识别 `nalType == 5 / 7` 与 `hasRecoveryPointSei()`，并附带 `3 s / 300 AU` 反卡死守卫；
  3. **SMB 预读零干扰**：Seek 前通过 `SmbMvcBlockSource.cancelPrefetchOnSeek()` 递增代次取消旧顺序预读任务，同时保留热 32 MiB LRU 缓存。

---

## 9. Emby / Jellyfin / WebDAV 统一客户端标识与 302 跨源策略（`Models.kt` / `Http.kt` / `AuthReader.java`，`v1.0.41`）

- **全链路唯一出口**：所有 Emby / Jellyfin / WebDAV HTTP 流量统一通过 `resolveMediaServerIdentity()` + `SourceInstance.headersForUrl()` / `buildScopedSourceHttpClient()` 构造与透传，彻底杜绝裸 `okhttp/4.12.0` 与跨源 302 丢 `User-Agent` 问题；`Kind.BILI` 显式隔离，不覆盖 B 站自有浏览器/AppSign 请求头。
- **跨源 302 安全边界（含 `AuthReader.java`）**：跨源跳转仅剥离 4 个敏感头（`Cookie`、`Authorization`、`X-Emby-Token`、`X-Emby-Authorization`），**始终保留 `User-Agent`**，避免 115 等 302 网盘直链因首跳与直链 UA 不一致返回 403；Media3 `OkHttpDataSource` 仅通过 `setDefaultRequestProperties` 传 UA，严禁同时调用 `.setUserAgent()` 导致重复头。
- **编辑来源恒定 `DeviceId`**：`Library.updateSource()` 与 `connectMediaServer(existingId = ...)` 严格保留原 `SourceInstance.id`，避免在 Emby/Jellyfin 后台生成重复僵尸设备。

---

## 10. B 站自带外挂字幕、2D 零对焦共面景深与银幕上方空间弹幕（`BiliSubtitles.kt` / `DanmakuEngine.kt` / `Cinema.kt`，`v1.0.42`）

- **B 站外挂字幕（人工 CC + AI 字幕）**：`BiliPlayUrl` / `BiliPgc` 通过 `/x/player/wbi/v2` 拉取 `data.subtitle.subtitles` 注入 `PlaybackTarget.externalSubs`（人工中文 CC 默认开启、AI 字幕保持可选）；`SubtitleTranscodingDataSource` 识别 `*.hdslb.com` 字幕直链并绕开分片流引擎按需将 B 站 BCC JSON 透明转译为标准 WebVTT 供 Media3 渲染。
- **2D 共面零对焦跳变 + 独立弹幕景深**：移除 `Captions` 与 `BiliDanmakuOverlay` 原有硬编码 `+4 dp` 强制前置；2D 视频下字幕与弹幕默认均为 `0 dp` 与银幕共面（`3D 字幕前置景深` 仅在 3D 播放下生效），并新增完全解耦的 `弹幕景深`（`0–24 dp`，默认贴合画面）。
- **银幕上方纯浮空弹幕**：挂载于银幕顶边正上方的透明不可触控 `Augment`（`MakeAugmentNonTouchable()`），支持 `2–5 行` 有界高度、按实际视频高度等比缩放字号并自下而上排布、静止弹幕并入防碰撞滚动轨道避免窄条重叠、左右 `9%` GPU `DstIn` 柔羽渐隐消除硬裁切，以及 `0°–35°` 绕底边 X 轴可调上方倾角（默认 `0°` 竖直共面）；所有弹幕外观与空间参数均接入 Tier 3 `GlobalCinemaPrefs` 全局持久化，画内默认亮度提升至 `100%`、不透明度 `85%` 并采用原生 Medium 500 / SemiBold 600 字重。

---

## 11. 原生 Mono2Stereo 实时 2D→3D（`feat/realtime-2d-to-3d-native` 分支增量）

> 本分支基于 `v1.0.42`，将原 ZipDepth/ONNX 外置模型方案替换为 B3110 系统播放器同源的 `libmono2stereo_*` 原生管线；8 个原生/QNN 库随包内置，模型在 B3110 上从当前系统播放器只读 APK 动态提取整个 `assets/mono2stereo/` 子树（源快照刷新缓存，不设固定版本/哈希兼容门槛；原生初始化失败自动恢复 2D 播放），不再下载外部模型包。
> 包体增量、关闭 3D 时的加载行为、完整实现方案与维护红线统一见 [docs/NATIVE_2D_TO_3D.md](NATIVE_2D_TO_3D.md)。

### 11.1 数据流与进程级复用

- **入口与生效范围**：仅在非 MVC 3D 的 Media3/ExoPlayer 2D 视频上可开启（`!isMvc3d && !p.native && p.mode == "2D"`）。`aiStereoEnabled` 是 Tier 1 会话态，**每次打开视频默认关闭**；全局 `aiStereoFeatureEnabled` 与 `aiStereoStrength` 持久化，「银幕」面板的 `柔和 / 标准 / 强烈` 三档映射为原生 stereo mode `1 / 2 / 3`。
- **完整链路**：
  ```text
  ExoPlayer / MediaCodec
    → ImageReader(PIXEL_FORMAT_PRIVATE=34, HardwareBuffer, maxImages=8, usage=256)
    → Mono2StereoJNI.procMono2StereoPipeline
    → SurfaceTexture(全宽 DIRECT_3D SBS)
    → AiStereoProcessor GLES3 后处理
    → PICO SurfaceRenderTexture(SIDE_BY_SIDE)
  ```
  `AiStereoProcessor.onImageAvailable` 读取 `Image.hardwareBuffer`、`cropRect`、`dataSpace`、`transform` 与时间戳，构造元数据 JSON 并提交给 `NativeMono2StereoRuntime.submit`；原生输出直接渲染到内部 `SurfaceTexture`，再由 GLES3 后处理输出到最终银幕，确保 PureVideo 的 HDR、裁切、羽化、圆角与柔光叠加在最终 SBS 帧上。
- **进程级单例**：`NativeMono2StereoRuntime` 只初始化一次模型与 QNN 上下文；首次检查 `filesDir/mono2stereo/` 是否存在非空 `mono2stereo_sv_module.cpt`，并比较 `mono2stereo.source` 侧车记录的源快照（相对路径、未压缩大小、CRC32）；快照不一致时通过 `PackageManager` 定位 `com.picoxr.videoplayer`（回退系统 APK 路径）并用 `ZipFile` 把整个 `assets/mono2stereo/` 子树复制到临时目录后原子替换，失败保留旧缓存。模型版本、文件集合与 SHA-256 不作为兼容门槛。关闭 3D 或换片时只 `setupSurface(null)`、清空会话与队列，不重复初始化模型，避免每次切换数秒重建；`invalidateDepth()` 在 Seek 时调用 `threadSafeResetQueue(-1)`、丢弃待处理 `Image`，下一帧携带 `seek=1` 与 `min_idx` 锚点。
- **开启失败自动回退 2D**：模型缺失、原生初始化/输出画布失败、分辨率不支持或 GL 初始化失败时，`AiStereoProcessor` 通过 `onInitFailure` 回调给 `Screen` / `Cinema`；`Cinema` 关闭 `aiStereoEnabled`，`Screen` 切回普通 2D 渲染路径并重新绑定 ExoPlayer Surface，同时 HUD 显示 `2D 转 3D 开启失败，已恢复 2D 播放`，不触发“空间银幕初始化失败”的通用异常弹窗。
- **解码计划与帧率策略（与系统播放器同源）**：
  - `resolveMono2StereoDecodePlan`：拒绝任一边 `> 4096` 或像素数 `>= 16,777,216`；源帧率 `> 30 fps` 且短边 `> 1440` 时等比缩到短边 1440，SBS 宽度为 `decodeW × 2`（例如 `3840×1606@60` 实测解码 `3443×1440` → SBS `6886×1440`）。
  - `resolveMono2StereoAlgorithmFrameRate`：`DECODER_TRACK` 取正帧率（上限 60），`TIMESTAMP_STATISTICS` 取负值（上限 -60），未知 `-30`；容器缺少帧率时由 `Mono2StereoFrameRateDetector` 在累计 `>= 1s` 且 `>= 10` 帧后对齐常见标准帧率。
  - `buildMono2StereoMetadataJson`：每帧携带 `display_timestamp`、`source_frame_rate`、`source_frame_rate_source`、`transform`、`crop_rect`、`data_space`、`hdr.type` 与可选 `static_metadata`（`data_space` 缺失时按 HDR transfer/BT.2020 hint 回退）。

### 11.2 HDR 与 PureVideo 后处理叠加

- **HDR10 / HLG（PASSTHROUGH 且 2D→3D 激活）**：协商 GLES3 **`RGBA16F + SCRGB_LINEAR (0x3350)`**；`POSTPROCESS_FRAGMENT_SHADER` 对每眼 SBS 采样执行 ST.2084 PQ / HLG EOTF，并按 B3110 现有 `156 nit` 标定与 BT.2390 MaxRGB 处理高光，再进入逐眼裁切、羽化与圆角 SDF。
- **Dolby Vision DM v4.0**：`shouldUseDolbyVisionScrgbLinear(hdrInfo)` 为真时，继续走 `pow(sampled, 2.16) → bt2020ToExtendedSrgbLinear()` 的 `DV_RGBA16F / scRGB` 广色域路径；非 scRGB 回退路径使用 `ShaderTransfer.DV_BT2020_SDR`，不把 BT.2020 Power-2.16 误当 PQ 或坍缩到 `EGL_NONE`。
- **SDR**：协商 `RGBA8` 输出，保持原 SDR 色彩与透明合成。
- **静态 HDR 元数据桥接**：`SpaceSurfaceHdrMetadataReader` 通过反射调用 `android.view.SpaceSurface` 的 `getHdrMetadata / setSmpte2086Metadata / setCta8613Metadata / setHdr10PlusMetadata`，把解码输入 Surface 的 `SMPTE2086` / `CTA861.3` / `HDR10+` 元数据复制到最终输出 Surface；不可用时静默降级，仅依赖 JSON 中的 `data_space` 与 `hdr.type`。
- **光学后处理**：`POSTPROCESS_FRAGMENT_SHADER` 承担逐眼 `uCrop`、色调映射/线性化、圆角 SDF 羽化（`uFeather` / `uCorner`）；`AMBIENT_FRAGMENT_SHADER` 按 `65 ms` 节流把当前帧缩至 `24×14`，生成 `EdgePalette` 与 `AmbientField` 驱动既有屏后 PhotonGlow 与氛围染色。透明视频仍遵守 `depthWrite=false` 与既有分层顺序，不改变纯黑影院/幕布逻辑。

### 11.3 限制与 B3110 实测范围

- 仅对 2D 视频生效；3D MVC 蓝光原盘和 `p.native` 输出不进入该分支。原有 ZipDepth 的 `aiStereoPopOut` / `aiStereoQuality` 字段已移除（旧持久化 JSON 中多余键会被 Gson 自动忽略）。
- B3110 正式包实测（`dev.njzy.purevideo` `1.0.42` / `versionCode = 142`，覆盖安装复用登录态）：
  - **系统模型自动提取**：清空模型缓存后实测 `Mono2Stereo model ready source=system_player version=5.3.1.1210 elapsedMs=71`，原生管线初始化 `rc=0 elapsedMs=408`；APK 体积 `54,854,899 B`（`52.31 MiB`）。
  - **Emby《八仙！》HDR10**：约 `30:20` 起播、`30:40` Seek；`3840×1606@60` → 解码 `3443×1440` / SBS `6886×1440`；约 `52–56 ms`、Seek 后约 `60 fps`；`RGBA16F scRGB`（`data_space=0x18410000`）；Seek 后输出与视差保持正常；羽化、圆角与 PhotonGlow 色场更新正常。
  - **本地 SDR 回归**：`RGBA8`、约 `59 fps`、Seek 与强度切换正常。
  - **未单独实播验证**：HLG 与 Dolby Vision 的色彩分支已按现有 HDR 策略接入，但本轮未在《八仙！》上分别验证，交付说明不得把这两项写成真机已通过。
  - **失败回退未做真机故障注入**：`模型/原生初始化失败 → 关闭 AI 3D → 恢复 2D + HUD 提示` 已接入并通过编译及模型提取单测，但尚未在 B3110 上通过注入损坏模型或强制原生失败单独验证。

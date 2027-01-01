# 空间 UI、光学玻璃与视觉渲染体系（`docs/SPATIAL_UI_AND_OPTICS.md`）

本文档详述 PureVideo **`v1.0.43`** 的 PICO Spatial SDK `6.3.4` 空间视觉规范、首页轮播与氛围漫染、电影微章与多密度品牌图标体系、单 Stage 纯黑影院定向空间幕布动效、屏后圆角 SDF 柔光与深度排序根修、窗口比例收敛与 CaptionBar 联动、眼控交互法则，以及蓝牙键盘 / 遥控器快捷键体系。

---

## 1. 单层真烟熏中性光学玻璃体系（`ui/Design.kt`）

- **单层通透铁律**：PICO OS 6 `Material.Regular` 原生底色偏亮。PureVideo 通过单层 `.frostedGlassIsland(shape, gradient)` / `.obsidianWindow(radius)` / `.obsidianAugment(radius)` 叠加校准后的中性炭黑渐变（`#030305` / `#020204`，零蓝灰偏色），保留约 26%–41% 的环境空间光透射与清晰对比度。
- **挂载层级**：`Modifier.backgroundMaterial` 必须包裹内容容器本身，绝不可作为兄弟覆盖层遮挡文字/图标，也绝不可在嵌套容器上双层叠加。
- **去嵌套卡片冗余**：设置弹窗、右翼抽屉、文件列表与评论区均以 `0.5 dp` 细线（`HairlineHorizontalDivider`）分隔，杜绝「卡片套卡片」的视觉噪音。
- **极简加载光球**：`ObsidianBufferingCapsule` 采用居中 `56×56 dp` 正圆毛玻璃光球 + `CometSpinner`。

---

## 2. 悬浮顶栏、首页 Hero 轮播与纯净海报墙（`ui/Browse.kt` / `ui/FileBrowser.kt`）

### 2.1 对称三段式悬浮顶栏（`48 dp`）与多库自动收纳
- **结构**：左浮岛（带单色品牌图标的来源切换胶囊）· 中浮岛（主导航标签）· 右浮岛（圆形搜索 + 设置与工具按钮）。
- **显隐规则**：在浏览页与详情页均保持可见（`!isPlayer`），仅进入影院播放态（`isPlayer == true`）时隐藏；详情页不高亮任何导航标签，点击任意标签即可直接返回对应分栏。
- **超 5 库自动收纳（`partitionNavLibraryNodes()`）**：当媒体服务器暴露 `<= 5` 个视频库时全部内联显示；超过 5 个时保留前 4 个内联，其余收纳至尾部 `更多 ⌄` 胶囊及其独立中性烟熏毛玻璃 `Augment` 下拉浮层（选中收纳区媒体库后自动关闭浮层并将尾部胶囊高亮更新为当前库名，如 `纪录片 ⌄`）。

### 2.2 首页 5 片 Hero 轮播、氛围取色与续看时长
- **智能策展与平滑轮播**：`selectHomeHeroEntries()` 按「续看 + 横版 Backdrop + 透明 ClearLogo」优先级去重策展最多 5 部影片（剧集单集与母剧共享 `series:<id>` 去重键）；右下角烟熏毛玻璃指示胶囊支持 `8.5s` 自动轮播（手动切换延长至 `12.5s`，注视悬停、滚离首屏、打开浮层或进入播放自动暂停），并预加载下一帧 Backdrop 与 ClearLogo。
- **延伸视差背景与同步氛围漫染**：首页 Hero 背景向下延展 `78%` 窗口高度至「继续观看」行背后，通过 `extractHeroAtmosphereRgb()` / `computeHeroAtmosphereRgb()` 提取克制电影氛围色并随轮播帧平滑过渡、随页面滚动自然衰减；仅含竖版海报的片库自动启用 `createBlurredHeroBackdrop()` 柔焦横版底图，零拉伸失真。
- **纯净无角标海报墙与 Android 16 图像解码（`resolveCardCoverOverlays()` / `decodeArtBitmapWithFallback()`）**：电影与剧集海报封面 100% 零角标、零时长、零暗罩；「继续观看」卡片封面仅保留极细进度条，标题下方通过 `formatRemainingWatchTime()` 清晰呈现 `剩余 23 分钟` / `剩余 1 小时 15 分`；详情分集保留集号与时长；B 站保留时长。全端海报/背景/Logo 优先使用 Android 16 `ImageDecoder.decodeBitmap`（`ALLOCATOR_SOFTWARE` 按目标尺寸直接缩放解码，失败优雅回退 `BitmapFactory`），并配合 `resolveEmbySeriesFallbackArtwork()` 解决多目录合并动画库空 `ImageTags` 空白封面问题。
- **电影/剧集详情页**：优先呈现官方透明艺术 `ClearLogo`，支持详情页 `ThemeMedia`（`EnableThemeSongs=true&EnableThemeVideos=true`、兼容 `ThemeVideosResult` 与伪 `theme.strm` 提取隐藏）主题曲淡入播放（顶角独立静音键，离页或启播即刻释放）；电影详情支持多版本结构化差异选择卡（`buildDistinctVersionLabels()`），并可向下顺滑浏览「演职员」圆形头像行与「更多类似影片」推荐行。
- **文件类媒体源（`FileBrowser.kt`）**：SMB / WebDAV / 本机 SAF 支持持久化「列表 / 网格」切换；`formatDisplayFileName()` 智能将 `.`/`_` 转为清晰空格并保留 `5.1`/`7.1`/`2.0` 与 `H.264`/`H.265` 标识。

---

## 3. 单色品牌图标与 `18 dp` 银白电影微章体系（`ui/Icons.kt` / `ui/CinemaBadges.kt`）

- **全套定制单色品牌/协议图标（`PVIcons`）**：手绘 `BrandEmby`（菱形播放标）、`BrandJellyfin`（嵌套三叶水母标）、`BrandBilibili`（双天线小电视）、`BrandWebDav`（云盘标）配合 SMB NAS 与本机目录图标，全端统一于顶栏、来源切换与添加弹窗。
- **动态 3 态空间场景图标**：根据当前沉浸模式实时切换为疏朗极简图标 — **透视**（`ScenePassthrough` 四角取景框 + 中心点）、**柔暗**（`SceneDimmed` 半明半暗圆）、**纯黑影院**（`ScenePureBlack` 实心新月 + 单星）。
- **统一 `18 dp` 银白电影微章与全密度应用图标**：废除高饱和彩框，全端（首页 Hero、详情页、文件浏览、播放底控）统一采用 `18 dp` 高度、`4.5 dp` 圆角、`6%` 通透白底、`0.75 dp 24%` 白细描边与等宽银白字形，搭配官方比例实心对称双 D 矢量标（`PVIcons.DolbyDoubleD`）呈现 `VISION` / `ATMOS` 以及 `8K` / `4K` / `2K` / `1080P` / `720P`（经 `formatVideoResolutionBadge()` 精准兼容 2.39:1 宽幅裁切）/ `HDR Vivid` / `HDR10+` / `HDR10` / `HLG` / `3D MVC`。桌面与应用栏 3D 空间图标完整保留 **`mdpi` / `hdpi` / `xhdpi` / `xxhdpi` / `xxxhdpi` 全部 5 档多密度资源**（覆盖 B3110 原生 `320 dpi` 密度，避免图标缩放失真）。
- **启播激活微标（`CinemaActivationToast`）**：播放首帧呈现后，画布右上角淡入半透明烟熏微标胶囊（如 `[DD VISION | DD ATMOS]`、`[3D MVC | DD ATMOS]`），停留 `4.2 秒` 后自然淡出，不遮挡字幕与正片主体。

---

## 4. 单 Stage 纯黑影院、定向空间幕布动效与 PICO 球体/纹理避坑（`ui/Ambient.kt` / `Main.kt`）

- **单 Stage 铁律**：`CinemaEnvironmentStageController` 托管在应用级 `HomePage()`（严禁置于可销毁的 `Cinema()` 内），全局只维护 **唯一一个** `CINEMA_DIM_STAGE_ID`（`StageStyle.Mixed`）。**严禁**在已有 Stage 存活时打开第二个 Stage（PICO SDK `6.3.4` `SpatialContainerManager.findAliveStage()` 会泄漏双 Stage 导致永久滞留 `FULL_SPACE`、锁死系统沉浸滑块）。
- **定向空间幕布动效与实证 SDK 陷阱（`v1.0.35`）**：
  - **两项 PICO Spatial SDK 实证坑（严禁踩回）**：
    1. `MeshResource.createSphere` 的纹理坐标 `v` 沿**经度**分布（`v = 0` 与 `v = 1` 在 `+X` 接缝重合），并非南北极纬度；直接贴纵向渐变纹理会从侧面裂开而非前→后推进。必须使用程序化 **`-Z → +Z` 极轴球体**（`buildDirectionalCurtainSphereGeometry()` + `MeshResource.createWithMeshModel()`，`v = 0` 精确指向银幕正前方 `-Z`，`v = 0.5` 为 `z = 0` 赤道环，`v = 1` 指向脑后 `+Z`）；
    2. `TextureResource.create(Bitmap)` 在 OpenGL 中会将 Android 顶向下 Bitmap 的 **`V` 轴上下翻转**（`y = 0 → v = 1`）。生成 `4×256` 蓝噪声三角抖动幕布纹理时**必须**传入 **`PICO_BITMAP_TEXTURE_V_FLIPPED = true`**。
  - **双球面零闪架构与时序**：
    - 内层 `12.0 m` 透明过渡球面在进入纯黑时执行**前→后包裹扫幕（`760 ms`；由柔暗转纯黑 `580 ms`）**，关闭纯黑时严格反向执行**后→前消散（`680 ms`；转柔暗 `540 ms`）**，每帧上传 `4×256` 轻量纹理并即时 `close()` 旧纹理与 `recycle()` 位图；柔暗稳态切回常驻 `2×2` 白色纹理乘以实时 `setBaseColor()`（零分配且跟随 `AmbientField.average` 柔和染色）；
    - 当 `shouldSealPureBlackVoidDome()`（`dim >= 0.995 && pureBlackBlend >= 0.995 && sweepProgress >= 0.999`）满足时，原地无缝启用外层 `12.2 m` `BlendingMode.OPAQUE` `#000000` 封口球面，全程 **零 Stage 切换、零回亮闪屏**；
    - 纯黑影院下经 `LocalStageUpperLimbRenderModelManager.setUpperLimbRenderMode()` 实现零闪烁实时开关手部透视（默认显示手部 `pureBlackHideHands = false`）；
    - 退出至透视或返回片库时执行 `closeAllCinemaStagesAndVerifySharedSpace()` 闭环校验，确保 `getSelfSpaceState() == SpaceState.SHARED_SPACE`。
- **系统底部 CaptionBar 显隐联动（`v1.0.34`）**：PICO Spatial SDK `CaptionBarType` 仅有 `Default` 与 `AutomaticHide` 两态。播放态由 `resolvePlayerCaptionBarVisible()` 与 `resolvePlayerCaptionBarTransitionDelayMs()`（闲置自动淡出带 `2,200 ms` 缓冲，显式点击隐藏 `0 ms`）驱动 `HomePage()` 同步切换 `CaptionBarType`，使系统底部 App Icon 严格随播放控制条/浮层显隐联动，退出播放立即恢复 `CaptionBarType.Default`。

---

## 5. 屏后无裁切圆角 SDF Photon 柔光与深度排序根修（`ui/Screen.kt` / `ui/Ambient.kt`）

### 5.1 为什么柔光必须挂载在屏后 `Augment` 及非触摸穿透铁律（`v1.0.40`）
B3110 真机实证表明，`WindowContainer` 会将 `SpatialView` 内部的 3D 实体硬裁切在 2D 窗口边界内，导致窗口外任何 3D 光晕 100% 不可见。因此 PureVideo 将动态柔光挂载于独立屏后 `Augment`（`anchor = (0.5, 0.5, 0)`, `offset = DpOffset3D(0, 0, -36dp)`, `enableMaterialBackground = false`），尺寸为 `(videoW + 2*haloDp) × (videoH + 2*haloDp)`，彻底突破窗口裁切且**永不缩小视频画幅（`computeGlowMarginDp == 0f`）**。
- **B3110 通用眼控死区根修铁律（`MakeAugmentNonTouchable()`，`Design.kt`）**：PICO SDK `6.3.4` 的 `Augment` 底层基于 `PopupLayout`，默认**不会**设置 `FLAG_NOT_TOUCHABLE`。由于屏后柔光向左右各溢出约 `230–400 dp`，未设穿透时该隐形窗口会精准遮挡左翼右侧（`×` / 正序倒序）与右翼最左侧 4 个 Tab 的眼动射线！所有纯视觉装饰型 `Augment`（`Screen.kt` 屏后柔光与 `Controls.kt` `TimelinePreview`）**必须**调用 `MakeAugmentNonTouchable()`，对其宿主 `PopupLayout` 持续锁定 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`（使 `InputDispatcher` 的 `touchableRegion = <empty>`，与 PICO SystemUI 装饰层一致）。

### 5.2 圆角 SDF 光晕与零空转门控
- **`PhotonGlowBitmapRenderer`**：从 `Eyes.kt`（2D）或 `SpaceMvcEngine`（3D MVC）接收 `24×14` 分区色场（`24 Hz` `AmbientFieldSmoother` 平滑），在高度归一化物理比例空间下使用与 `Eyes.kt` 同源的 **圆角矩形 SDF（`computePhotonGlowRoundedOutDist()`）** 计算外溢距离（传入 `aspect`、`cornerNorm`、`featherNorm`），叠加宽扩散（3-pass 高斯）+ 紧贴内环（1-pass）双层光晕，并在外围保留 **14% 绝对零透明安全边距**，彻底消除矩形边与方角顶出。
- **`PhotonGlowRenderGate`**：启播全黑阶段与画面静止未超阈值帧 100% 跳过模糊计算与 Bitmap 分配，避免与 3D MVC 解码争抢多核 CPU。

### 5.3 透明视频深度排序与物理圆角根修（严禁回退）
PICO SDK `6.3.4` 的 `VideoMaterial(BlendingMode.TRANSPARENT)` 默认开启 `depthWrite = true`！若不显式禁用深度写入或错误设置 `distanceBias`，`videoEntity` 会将透明四角写入深度缓冲，直接把屏后 `Augment` 柔光挖出 90° 矩形空洞。PureVideo 强制执行三项铁律：
1. 创建透明视频材质时显式执行 `material.setDepthTest(true); material.setDepthWrite(false)`；
2. 严格前中后分层顺序：**① 屏后 Photon 柔光 `Augment`（`z = -36 dp`）→ ② `videoEntity`（`SortAsUIElementComponent(distanceBias = -0.008f)`）→ ③ 纯黑零拷贝前遮罩 `vignetteEntity`（`z = +0.0015 m`, `distanceBias = -0.004f`）→ ④ 银幕内弹幕（`z >= 2.5 dp` 抗 Z-fighting 下限）→ ⑤ 字幕（2D 固定 `z = 3.0 dp` / 3D `3.0..48 dp` 抗 Z-fighting 下限）与 2D 控条**；
3. **永不将 3D 物理银幕圆角清零**：`computeVideoPanelCornerRadiusMeter()` 在开启羽化时保留真实网格圆角并安全钳位至 `<= 0.92 * max(cornerNorm, featherNorm * 1.15) * heightMeter`（纯黑前遮罩同源），数学保证零裁切半透明羽化边缘，同时物理几何永不暴露 90° 直角。

---

## 6. 眼控交互、左右双翼与 `fittedRect` 锚定

- **`CustomHover` 顺序与防裁切安全余量铁律（`v1.0.40`）**：`.spatialHoverEffect { ... }` **必须**位于 `.clip(...)`、`.background(...)`、`.border(...)` 之前；海报/视频卡片严禁使用默认白雾 `.spatialHoverEffect()` 或已废弃的 `Modifier.touch()`，而是共用一个 `SpatialHoverEffectGroup` 实现柔和 `1.0 → 1.045` 缩放与 `1.5 dp` 高光描边。凡位于 `horizontalScroll(...)` 或 `zOffset { ... }` 内的可悬停控件（如片头跳过胶囊、Emby 多版本条），**必须**在其内部预留 `6–10 dp` 安全内边距（或改用无裁切 `FlowRow`），防止 hover 放大时四边被紧贴图层裁切。
- **3D 银幕真空间点击**：`videoEntity` 挂载 `CollisionComponent`（随缩放/去黑边动态更新盒体）+ `InteractableComponent`，合并 `detectSpatialTapGesture` 与 2D `detectTapGestures` 并经 `shouldAcceptScreenTap()`（`240 ms`）去重，无透明前置遮挡层。
- **`fittedRect` 统一锚定、窗口比例收敛与退出零卡顿切换（`OverlayLayout.kt` / `Browse.kt`，`v1.0.34` / `v1.0.40`）**：
  - 字幕、ASS/PGS 位图、B 站画内弹幕、底控胶囊（**保留 `bottomBarOffsetY = -vertInset + 14f`**）与左右双翼均 1:1 锚定至 `computeFittedVideoRect()`，在 `2.40:1`、`4:3`、`9:16` 与任意缩放窗口下紧贴真实视频边缘；
  - **窗口比例收敛铁律**：进入播放页、切换画幅比例或自动去黑边调整窗口比例时，必须由 `resolveWindowResizePlan()` 严格串行执行 **`NonUniformResizable`（先解锁）→ `resizeCurrentWindowContainer` → `snapshotFlow` 实时监听收敛（`hasWindowResizeConverged()` `<= 16 dp`，未收敛超时后重试一次）→ `UniformResizable`（收敛后再锁比例）**；**严禁**在 `UniformResizable` 锁定状态下直接变更窗口宽高比；
  - **退出播放器返回主页零卡顿铁律（`v1.0.40`）**：实机日志显示 PICO OS 6 窗口缩放仅需 ~14 ms，卡顿根因在于缩放前先按播放器旧尺寸挂载 `Browse`、盲等 220 ms 后又靠 `browseLayoutEpoch++` 二次销毁重建整棵主页树。退出播放器时须在组合期同步置位 `waitingBrowseWindowSettle`，待 `snapshotFlow` 确认窗口恢复至主页独立尺寸（约 40 ms）后**单次挂载** `Browse(l)` 与 `TopNavBar(l)` 并执行 `150 ms` 柔和渐显。
- **底控胶囊、互斥浮层与滑块滚动仲裁（`Controls.kt` / `SpatialTimeline.kt` / `Design.kt`）**：
  - 底控 `Augment` 使用 **正值 `+7°`**（`RotationAxis3D.X`，pivot `(0.5, 0, 0)`）使面板下沿前倾朝向双眼；剧集播放严格对称 5 键 `[上一集 | -10s | 播放/暂停 | +10s | 下一集]`；
  - `SpatialTimelinePreviewLane` 仅在拖拽/点按进度条时按需挂载独立非触摸 `Augment`（`MakeAugmentNonTouchable("TimelinePreview")`），底控上方零占位遮挡；
  - 互斥浮层（`VOLUME` / `SPEED` / `SCENE`）声明于底控之后，抬升至 `z = 44 dp` 且留足 `12 dp` 垂直净空；`SpatialEyeSliderRail` 接入 `SliderDragArbiter` 方向仲裁（纵向滑动立即放行给父容器 `verticalScroll`，横向拖拽或单击才消费）与 `±24 dp` 注视放大吸附，与系统 `AudioManager.STREAM_MUSIC` 双向实时同步；
  - `ObsidianSheet` 弹窗采用 `Material.Regular` + 深炭黑烟熏渐变（避免 `Material.Thick` 发白发浑）与克制顶缘高光描边；`.zOffset { 8.dp.toPx() }` **必须**置于 `.padding(24.dp, 22.dp)` 之前，保证弹窗内 `×` 与边缘控件悬停放大零裁切；
  - **立体空间交互动效与程序化音效（`SpatialFeedback.kt` / `SpatialSoundEffects.kt`，`v1.0.40`）**：Emby 详情页收藏与 B 站详情页/右翼的点赞、1/2 枚投币、收藏、追番与三连保持克制中性烟熏玻璃底（仅图标带宝石色点缀，杜绝荧光脏底）；主窗口内按钮触发时按 `positionInWindow()` 临时挂载非触摸悬浮 `Augment`（`280×240 dp`, `z = +44 dp`, `MakeAugmentNonTouchable("SpatialBurst")`），即使位于 Emby 右上角也能无裁切向 3D 空间绽放双层光波、立体星尘、前弹大图标与 `720°` 翻转鎏金硬币，并配合 48 kHz 纯程序化玻璃钟琴/金属投币音效。
- **对称 `±16°` 左右双翼、等宽眼控 Tab 与 2D/3D 隔离（`v1.0.40`）**：
  - Emby/Jellyfin 追剧左翼 `SeriesEpisodeLeftWing`（`SeriesWing.kt`：`304 dp`, `+16°`, `z = 28 dp`, `34 dp` 关闭键，支持院内多季切换、正序/倒序切换与自动定位当前集），与右侧技术设置抽屉彻底解耦；
  - B 站左翼 `BiliLeftWing`（`BiliWings.kt`：`312 dp`, `+16°`, `z = 28 dp`, `34 dp` 关闭键）：支持 Photon 气泡弹幕流与带 **16:9 封面缩略图 + 正序/倒序** 的分 P/合集选集；
  - 右侧设置抽屉 `Adjust`（`Controls.kt`：`396 dp`, `-16°`, `z = 28 dp`）：移除顶部 Tab `horizontalScroll`，所有 Tab 等宽平铺（`weight(1f)`, 高度 `>= 44 dp`），统一 `ObsidianOptionRow` / `SettingToggleRow` 全状态 46 dp 眼动高亮；「银幕」面板由 `resolveScreenSettingsVisibility()` 严格隔离 2D 与 3D 选项；
  - **原生 2D 转 3D 入口（`v1.0.43`）**：顶部「AI 实验室」仅保留全局功能开关与原生 Mono2Stereo / 系统模型自动提取说明，不再显示模型下载/清理；播放器 2D 非 MVC 影片的「银幕」面板提供「开启实时 2D 转 3D」开关、`柔和 / 标准 / 强烈` 三档分段控件与实时状态（原生后端、解码尺寸、延迟、FPS/错误），默认每次打开视频关闭；
  - **B 站 1:1 空间发现页与响应式主页骨架屏**：`BiliDiscover.kt` 采用原生通透空间玻璃 + 20 枚手绘多色官方风格分区矢量图标；Emby 首页刷新骨架屏（`BrowseSkeletonContent`）使用响应式 `weight(1f)` 网格与按视口自适应 Hero 高度 + `clipToBounds`，彻底消除小窗/刷新态多区卡片重叠。

---

## 7. 蓝牙键盘 / 遥控器快捷键体系与输入焦点隔离（`ui/KeyboardShortcuts.kt` / `platform/LaunchActivity.kt`，`v1.0.39`）

### 7.1 统一路由、PICO OS 6 子窗口桥接与输入焦点安全隔离（铁律）
- **LIFO 活跃处理器注册表 + `DialogWindowProvider` 桥接 + 多窗口焦点门卫**：PICO Spatial SDK `6.3.4` 将每个 `Augment`（顶栏、底控、左右翼、浮层）与 `BasicSheet` 托管在独立 `ty=98` `DialogWindowProvider` 子窗口内，挂载后会接管系统窗口焦点。除 `LaunchActivity.dispatchKeyEvent()` 外，所有交互式 `Augment` 与 `ObsidianSheet` 均调用 `AttachKeyboardShortcutWindowBridge()` 注入轻量 `Window.Callback` 桥接，将全部硬件按键统一汇入 `KeyboardShortcutRegistry`；入口处均强制校验 `hasWindowFocus()`（`LaunchActivity` 校验 `hasWindowFocus()`，子窗口校验 `window.decorView.hasWindowFocus()`），确保透视多窗口下切换至浏览器/聊天 App 或系统弹窗时 PureVideo 绝不误拦任何键盘按键。前台页面（`Browse` 或 `Cinema`）通过 `DisposableEffect` 自动注册/反注册，确保播放态仅触发播放器快捷键，返回片库仅触发媒体库快捷键。
- **配对消费与长按过滤**：`KeyboardShortcutDispatcher` 追踪已消费的 `ACTION_DOWN` 键码并配对吞掉对应 `ACTION_UP`（防止单次 `Esc`/`Space`/`Enter` 在抬起时二次触发 `BackHandler` 或 Compose 点击）；所有离散切换键严格过滤 `repeatCount > 0`，连续调节键（快进退、音量、滚屏）经 `RepeatThrottleGate` 平滑节流。
- **三层文本输入安全隔离**：
  1. Compose `Dialogs.kt` 的 `Field()`（`BasicTextField`）以唯一令牌注册/注销焦点态至 `KeyboardShortcutRegistry`（多输入框焦点切换顺序无关、销毁自动清理）；
  2. `LaunchActivity` 实时检测 `currentFocus?.onCheckIsTextEditor()`；
  3. `mapBrowseShortcut()` 与 `mapPlayerShortcut()` 遇到文本框获焦或任意输入/弹窗浮层打开（`搜索` / `打开链接` / `SMB` / `Emby` / `Jellyfin` / `WebDAV` / `扫码登录` / `设置` 等）时，**除 `Esc` 外 100% 返回不消费**，所有字母、空格、方向键与 `/` 原生交由系统输入法处理。
  - `ObsidianSheet`（基于 PICO `BasicSheet`）额外在 `onPreviewKeyEvent` 兜底 `Esc`，确保独立空间弹窗层同样响应 `Esc` 关闭。

### 7.2 播放器快捷键映射表（2D ExoPlayer & 3D MVC 双引擎通用）

| 按键 | 行为 | 重复/约束规则 |
| --- | --- | --- |
| `Space` / `Enter` / `Numpad Enter` / `DPAD_CENTER` / `MEDIA_PLAY_PAUSE` / `MEDIA_PLAY` / `MEDIA_PAUSE` | 播放 / 暂停（短显 HUD 提示并唤起控条） | 忽略 `repeatCount > 0` |
| `←` / `→` / `MEDIA_REWIND` / `MEDIA_FAST_FORWARD` | 快退 / 快进 `±10s`；按住 `Shift` 为 `±30s` | 允许长按连续聚合（`120 ms` 节流），复用 `Timeline` 与 `ObsidianSkipCapsule` |
| `↑` / `↓` | 系统媒体音量（`STREAM_MUSIC`）加 / 减 1 档并短显音量反馈 | 允许长按平滑调节（`90 ms` 节流） |
| `M` | 静音切换（记忆静音前非零音量，再按恢复） | 忽略 `repeatCount > 0` |
| `[` / `]` | 降低 / 提高播放倍速（`0.75×` / `1.0×` / `1.25×` / `1.5×` / `2.0×`） | 忽略 `repeatCount > 0`；3D MVC 遵守固定 `1.0×` 策略 |
| `P` / `N` / `MEDIA_PREVIOUS` / `MEDIA_NEXT` | 切换上一集 / 下一集 | 忽略 `repeatCount > 0`；单部影片安全无操作 |
| `Esc` | 逐层收起：异常弹窗 → 底部浮层（音量/倍速/场景）→ 右翼抽屉 → 左翼抽屉 → 锁屏 → 退出播放返回片库 | 忽略 `repeatCount > 0` |

### 7.3 媒体库轻量快捷键映射表（零海报卡片布局侵入）

| 按键 | 行为 | 适用范围与约束 |
| --- | --- | --- |
| `↑` / `↓` | 平滑滚动当前活跃主列表（`±280 px`） | 首页、分类库、详情页、文件页、B 站流、离线缓存页（`80 ms` 节流） |
| `PageUp` / `PageDown` | 平滑翻屏（约 `85%` 视口高度，至少 `520 px`） | 同上 |
| `←` / `→` | 首页切换 Hero 精选轮播；详情页支持切换多季或多版本 | 忽略 `repeatCount > 0`；无对应项时安全忽略 |
| `[` / `]` | 循环切换顶栏片库标签（含 `更多 ⌄` 收纳媒体库） | 忽略 `repeatCount > 0`；单标签源安全忽略 |
| `Enter` / `Numpad Enter` / `Space` | 详情页触发主播放/继续观看；首页无弹窗时触发当前 Hero 精选起播 | 忽略 `repeatCount > 0` |
| `/` 或 `Ctrl+K` / `Meta+K` / `Ctrl+F` / `Meta+F` | 一键打开搜索浮层并自动聚焦输入框 | 仅当前来源支持搜索（`caps.search == true`）时触发 |
| `R` / `F5` | 刷新当前媒体库或 B 站推荐流 | 离线缓存页安全忽略 |
| `Esc` | 逐层关闭：本季缓存浮层 → 更多库下拉 → 弹窗/搜索/设置/错误 → 详情页/子目录返回上一层 | 任意弹窗或输入框获焦时仍可关闭 |

# PureVideo 完整版本变更归档（`v1.0.0` → `v1.0.58`）

> 本文件完整归档 PureVideo 自 `v1.0.0` 至 `v1.0.58` 的历次正式版功能清单、B3110 真机硬件实证数据、性能基准对比与空间实拍验收矩阵。  
> 最新正式版交付概要请见根目录 [REPORT.md](../REPORT.md)。

---

## `v1.0.58` 修复 PICO OS 6.4 字幕共面闪烁/缺字与 MKV 内嵌 ASS 跳转后双行重复（2027-01-01）

<!-- release-notes:start -->
### 字幕显示与 ASS 特效排版修复
- **修复 PICO OS 6.4 字幕闪烁与竖条缺字**：为 2D/3D 字幕层与银幕内弹幕加入肉眼无浮动感的物理 Z 轴前移保底（字幕 `+3.0 dp`、银幕内弹幕 `+2.5 dp`），彻底消除与不透明视频平面共面时的深度缓冲冲突（Z-fighting），画面静止与播放时字幕始终稳定完整
- **修复 MKV 内嵌 ASS 字幕前进/后退后重复叠成两行**：修正 `libass` 内嵌字幕跨 Seek 去重逻辑，改为在分配内部序号前先按规范台词载荷精确去重，并在跳转时复位未读完的半包缓冲，前进/后退反复拖拽后每条字幕始终只显示一次

### 致谢
- 感谢 [@qimji](https://github.com/qimji) 提交详尽的真机复现信息、精准定位线索并协助在 PICO OS 6.4.0 公测版完成验证（[#22](https://github.com/njzydark/PureVideo/issues/22) / PR [#23](https://github.com/njzydark/PureVideo/pull/23)）
<!-- release-notes:end -->

> 正式版 `v1.0.58` (`versionCode = 158`) · 字节数 `55,543,539` B（`52.97 MiB`） · SHA-256 `ea000e49df506b3bc965d86b9ba14b3bb6949c91c062689167ea6f5ce6328c0b` · JVM 单测 `383 / 383 PASS`（`CoreTest` 192 + `SpatialScreenGesturesTest` 38 + `UpdatePolicyTest` 28 + `MediaSkipSegmentsTest` 18 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SeekPreviewTest` 15 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `PlayerControlsAutoHideTest` 4 + `VaultSourceTest` 1） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 三变体合规门禁 0 违规、0 新增权限。

1. **抗共面 Z-fighting 物理分层保底（`core/model/Models.kt` · `ui/DanmakuEngine.kt` · `docs/SPATIAL_UI_AND_OPTICS.md` · PR [#23](https://github.com/njzydark/PureVideo/pull/23) / Fixes [#22](https://github.com/njzydark/PureVideo/issues/22)）**
   - `Models.kt` 新增 `CAPTION_ANTI_Z_FIGHT_FLOOR_DP = 3f`（约 `2.4 mm`，清晰越过 `videoEntity (0 mm)` 与纯黑零拷贝羽化遮罩 `vignetteEntity (+1.5 mm)`，2 m 观影距离下 `< 0.0006 D` 零浮动感）与 `ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP = 2.5f`；`resolveCaptionZOffsetDp()` 在 2D 模式下固定返回 `3f`（继续忽略 3D 景深滑块）、在 3D 模式下钳制至 `[3f, 48f]`；新增 `resolveOnScreenDanmakuZOffsetDp()` 保护银幕内弹幕，同时保持 `resolveDanmakuZOffsetDp()`（`0f..24f`）用于银幕上方独立 `Augment` 与手势避让。
2. **MKV 内嵌 ASS 跨 Seek 精确去重与半包缓冲复位（`player/AssSubtitleEngine.kt` · `CoreTest.kt`）**
   - `AssDialogueConverter` 拆分 `parseMedia3MkvDialogue()` 提取 `(durationMs, originalReadOrder, canonicalBody)`，支持负 `Layer` 并保持 `convertMedia3MkvDialogue()` 向后兼容；`AssSubtitleSession` 以结构化 `ChunkDedupKey(startMs, durationMs, originalReadOrder, canonicalBody)` 替代原 20-bit 哈希，先去重再自增 `readOrderSeq` 喂给 `libass`（既 100% 拦住 Seek 重读重复块，又不误杀特效双行或全 `ReadOrder=0` 的劣质 MKV）；`AssCapturingExtractor` 在 `seek()` 与 `release()` 时同步清空全部文本轨的 `sampleBuf`。

---

## `v1.0.57` 零配置跳过片头片尾（社区库双源回退与静默预取）、进度条已缓冲轨道与服务端原生缩略图预览（2027-01-01）

<!-- release-notes:start -->
### 零配置跳过片头 / 前情提要 / 片尾
- **全源自动识别，零设置负担**：播放 Emby / Jellyfin 剧集或电影时，自动按优先级融合 Jellyfin MediaSegments、Emby `MarkerType` 与 MKV 章节，并在服务端未标注片段时后台匿名回退至社区开源片段库（**IntroDB** 与 **TheIntroDB v2**），命中的片头、前情提要或片尾区间自动在银幕右下角浮现轻盈的「跳过片头 / 跳过前情提要 / 跳过片尾」微胶囊（含彩蛋片尾保护）
- **渐进融合、弱网自愈与零等待连播**：双社区库渐进式返回（任一源先到先显示、后续互补合并），单源超时或失败绝不污染缓存并在必要时后台自动重试；进入片尾或连播倒计时前自动静默预取下一集片头数据，切集即刻命中；离线已缓存的 Emby / Jellyfin 影片在有网时也会温和补全章节与片头片尾元数据，无网时零阻塞直播

### 进度条已缓冲轨道与服务端原生缩略图预览
- **三层进度条已缓冲指示**：底部控制栏进度条与银幕横滑 Mini 进度条同步升级为克制的三层视觉轨道（底轨 `20%` → 已缓冲 `46%` → 已播放 `95%`），网络点播实时直观呈现缓冲进度，直播、本地/离线及 3D 蓝光原盘保持纯净单层
- **服务端原生拖拽缩略图预览**：拖拽进度条或银幕左右滑动调进度时，直接按需加载服务端原生预览图（完整支持 **Jellyfin 10.9+ Trickplay** 雪碧图、**Emby `.bif` HTTP Range** 单帧按需拉取与 **B 站 `/x/player/videoshot`** 10×10 雪碧图），零本机硬解抽帧开销、零起播阻塞；无预览源时自然保持简洁时间胶囊
- **零跳动锚定与顶部弹幕柔暗叠加**：Mini 进度条四位置统一采用底边中心锚定，异步缩略图淡入时进度条纹丝不动；胶囊位于银幕上方且开启 B 站顶部 3D 弹幕时，自动沿 `+Z` 浮叠并柔和压暗背景弹幕，预览画面始终清晰易读
<!-- release-notes:end -->

> 正式版 `v1.0.57` (`versionCode = 157`) · 字节数 `55,543,539` B（`52.97 MiB`） · SHA-256 `75c0463edb93387f24bbd36ccdb83fc3c2f8a71816c49d4d379bb71dff571788` · JVM 单测 `378 / 378 PASS`（`CoreTest` 187 + `SpatialScreenGesturesTest` 38 + `UpdatePolicyTest` 28 + `MediaSkipSegmentsTest` 18 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SeekPreviewTest` 15 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `PlayerControlsAutoHideTest` 4 + `VaultSourceTest` 1） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 三变体合规门禁 0 违规、0 新增权限。

1. **零配置 Emby / Jellyfin 跳过片头/前情提要/片尾与社区库高可用双源回退（`core/source/CommunitySkipDb.kt` · `core/source/Emby.kt` · `ui/OverlayLayout.kt` · `ui/Cinema.kt` · `ui/Library.kt` · `core/model/Models.kt` · `MediaSkipSegmentsTest.kt` · PR [#19](https://github.com/njzydark/PureVideo/pull/19) & PR [#21](https://github.com/njzydark/PureVideo/pull/21)）**
   - `Emby.kt` 提取 `parseEmbyChapters()` 并在 `Emby.play()` 期间回填 `/Users/{userId}/Items/{itemId}` 章节与剧集级 `ProviderIds`（`Imdb`/`Tmdb`，内存 LRU 缓存且禁止对空 `ProviderIds` 做负缓存），新增低超时无抛错 `fetchSkipMetadataBestEffort()` 为离线缓存覆盖播放补全章节、Jellyfin `skipSegments` 与 `externalIds`。
   - `CommunitySkipDb.kt` 以独立无 Cookie / 无鉴权短超时客户端（`connect 2.5s / read 3s / call 4s`）并发请求 **IntroDB** 与 **TheIntroDB v2**，实现渐进式双源互补融合（`IntroDB > TheIntroDB v2`）、按单源独立状态隔离缓存杜绝局部超时毒化、单次 12s 后台自愈重试、确认 `404` 负缓存，以及在片尾 / 末尾 30s / 自动连播倒计时期间通过 `deriveNextEpisodeExternalIds()` 静默预取下一集片头区间。
   - `OverlayLayout.kt` 统一 4 级严格优先级（**Jellyfin MediaSegments > Emby/B 站 `MarkerType` > 有效 MKV 章节名 > 社区库**），放宽长冷开场上限至 `max(6min, min(15min, 35%))`，拦截损坏章节并保留片尾彩蛋保护（`hasPostCredits`）。
2. **进度条三层已缓冲轨道、服务端原生缩略图预览与零跳动空间叠加（`core/source/SeekPreview.kt` · `ui/SpatialTimeline.kt` · `ui/SpatialGestureHud.kt` · `ui/OverlayLayout.kt` · `ui/Cinema.kt` · `ui/Controls.kt` · `core/source/Emby.kt` · `core/source/bili/*` · `SeekPreviewTest.kt` · PR [#20](https://github.com/njzydark/PureVideo/pull/20)）**
   - 在线点播源（Emby / Jellyfin / B 站 / WebDAV / SMB / 网络直链）暴露 ExoPlayer `bufferedPosition`，在底控 `SpatialTimelineRail` 与银幕横滑 `SpatialGestureHud` 统一渲染 `20% / 46% / 95%` 三层进度轨（直播、本地/离线与 3D MVC 维持 `0L`）。
   - `SeekPreview.kt` 实现全协议服务端原生缩略图按需解析（Jellyfin 10.9+ `Item.Trickplay` 优先 `320` 宽同源鉴权网格裁图、Emby 64 字节小端 Roku `.bif` HTTP `Range` 单帧拉取含 `<= 12 MiB` `200 OK` 回退与 404 负缓存、B 站 `/x/player/videoshot` 10×10 雪碧图含首零哨兵与 `Referer`），内置 `4` 张 `RGB_565` 雪碧图 + `24` 帧有界 LRU，并以离散格键去重 + 分离式单飞雪碧图拉取彻底杜绝 60–90 Hz 连续快进饿死下载。
   - 底栏预览挂载仅在拖拽/点按期存在的非触摸 `Augment`（`168×95 dp` 等比毛玻璃预览卡 + 时间戳/章节名）；`SpatialGestureHud` 4 组锚点全部统一 `BottomCenter` 零跳动固定，并在 `ABOVE_SCREEN` 遇到顶部 B 站 3D 弹幕时沿 `+Z` 浮叠并平滑压暗弹幕至 `25%`。

---

## `v1.0.56` 原生空间银幕快捷手势、变形 Mini 进度胶囊、手感微调与控制栏可靠自动收起（2026-12-31）

<!-- release-notes:start -->
### 银幕快捷手势（零干扰观影操控）
- **双击暂停 / 播放**：全银幕任意位置双击轻捏即可切换播放/暂停，无需唤出底部控制栏；支持开启 **「暂停常驻提示」**（默认开启），控制栏隐藏且暂停时常驻轻盈「已暂停」胶囊，控制栏一旦弹出自动原地淡出消失
- **长按临时倍速 + 无缝切进度**：播放中注视银幕捏住不动即可启动临时倍速（支持 `1.5× / 2.0× / 2.5× / 3.0×`），松手立即恢复原倍速；暂停态自动禁防误触发；倍速中如想直接快进/回退，横向滑动即可无缝切换为 Mini 进度条预览
- **水平滑动无上限调进度**：注视银幕捏住左右轻滑即可呼出带原进度锚点的 Mini 进度条，松手精准跳转、上抬即可取消；彻底取消 5 分钟硬顶，支持 **「自适应变速」**（前段秒级微调、后段按片长无上限平滑加速直达片头/片尾）与 **「全片比例」** 两种映射模式，暂停状态下同样支持拖动进度

### 变形 Mini 胶囊、弹幕智能避让与「手感微调」设置页
- **位置自定义与弹幕防挡**：反馈胶囊支持「银幕下方 / 银幕上方 / 银幕中央」三位置自定义且严格尊重设置（开 B 站顶部弹幕时选「银幕上方」始终上抬并沿倾角前移 Z 轴避让，不再回退底部；选「银幕中央」时屏内弹幕自动柔和淡出），配套 48 kHz 轻盈空间微音效
- **可视化操作演示与手感微调**：在 **设置 → 银幕快捷手势** 中新增置顶实时联动迷你影院演示窗，支持精细调节长按触发时间（`0.20s–0.70s`）、滑动映射模式与灵敏度倍率（`0.5×–3.0×`）、双击判定窗口、倍速中横滑切进度门槛及一键恢复默认手感

### 播放器控制栏自动收起根修
- **彻底修复控制栏不自动收起**：重构底部控制栏（`4.5s`）与锁屏胶囊（`3.0s`）自动隐藏与真实卸载状态机，消除 PICO OS 6.4 下悬停态黏滞导致控制栏常驻不退的问题，同时保留 B 站常驻双翼并联动系统底标自动收起
<!-- release-notes:end -->

> 正式版 `v1.0.56` (`versionCode = 156`) · 字节数 `55,445,235` B（`52.88 MiB`） · SHA-256 `a415135e5fbff42c5060f49e4f027604cd5f0bf862e538a64c9e65dde1b78d83` · JVM 单测 `344 / 344 PASS`（`CoreTest` 186 + `SpatialScreenGesturesTest` 38 + `UpdatePolicyTest` 28 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `PlayerControlsAutoHideTest` 4 + `VaultSourceTest` 1） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 三变体合规门禁 0 违规、0 新增权限。

1. **统一原生空间银幕快捷手势状态机、B3110 实机加固与无上限双模式进度曲线（`ui/SpatialScreenGestures.kt` · `ui/Screen.kt` · `ui/Cinema.kt` · `ui/SpatialGestureHud.kt` · `ui/OverlayLayout.kt` · `ui/SpatialSoundEffects.kt` · `core/model/Models.kt` · `SpatialScreenGesturesTest.kt` · PR [#18](https://github.com/njzydark/PureVideo/pull/18)）**
   - `SpatialScreenGestureArbiter` 以单一窗口局部 `awaitEachGesture`（过滤 `Enter`/`Exit` 与非跟踪指针 ID，匹配 `SpatialTimelineRail` 坐标系，规避 `detectSpatialPointerEvent` 空帧与世界坐标朝向偏移）统一仲裁单击、全银幕双击暂停/播放、长按临时倍速（`0–arming` 静默 → 蓄力 → 锁定倍速，暂停态自动禁用，支持 `±52dp / ±80dp` 双向横滑无缝切进进度条）与水平滑动调进度（`ADAPTIVE` 无上限 `C¹` 片长自适应尾段加速 + `FULL_DURATION` 线性全片映射，首次触达首尾单次轻触感、上抬取消与 `CANCEL` 绝不误跳、`200 ms` 释放冷却）。
   - `SpatialGestureHudOverlay` 采用非可聚焦不可触摸单层烟熏玻璃 `Augment`（`focusable = false` + `MakeAugmentNonTouchable` + `widthIn(max = 360.dp)` 防 GPU 4096px 溢出 + `key(renderPlacement.anchor)` 重锚定 + `retainedPlacement` 防淡出瞬移）；`resolveGestureHudPlacement` 严格尊重用户位置选择并按 `dmDepth + stripH * sin(dmTilt) + 12dp` 前移避让 B 站顶部弹幕；`resolveEffectiveGestureHudState` 实现控制栏隐藏时的「暂停常驻提示」及手势变形无缝衔接；`SpatialSoundEffects` 新增 7 种 48 kHz 轻盈程序化微音效。
2. **设置页置顶实时矢量迷你影院演示窗与「手感微调」持久化（`ui/GestureSettingsDemo.kt` · `ui/Dialogs.kt` · `ui/Library.kt` · `core/model/Models.kt`）**
   - `SpatialGestureSettingsDemo` 在 `ObsidianSheet` 中置顶固定、下方配置独立平滑滚动，实时联动胶囊位置、暂停常驻提示、5 档倍速（`关闭 / 1.5× / 2.0× / 2.5× / 3.0×`）、长按触发时间（`0.20s–0.70s`）、滑动映射方式与灵敏度倍率（`0.5×–3.0×`）、双击判定窗口（`0.18s / 0.23s / 0.32s`）、倍速横滑切进度门槛（`关闭 / 标准 / 防误触`）及一键「恢复默认手感」；全部新增 Tier-3 字段支持旧版 `GlobalCinemaPrefs` JSON 缺省平滑回退。
3. **播放器底栏与锁屏胶囊确定性自动收起根修（`ui/OverlayLayout.kt` · `ui/Controls.kt` · `ui/Cinema.kt` · `PlayerControlsAutoHideTest.kt`）**
   - 以确定性 `resolvePlayerControlsAutoHide` 状态机（普通底栏 `4.5s`、锁屏胶囊 `3.0s`，平滑淡出后真实 `a.visible = false` 卸载 `Augment` 并恢复释放悬浮窗输入区域）替换易受 OS 6.4 悬停黏滞影响的 `spatialHoverEffect` 假淡隐与粘滞 `libraryButtonHovered`，完整保留 B 站常驻双翼并同步联动系统 CaptionBar。

---

## `v1.0.55` Emby / Jellyfin 局域网自动服务发现、空间引导一键预填与跨版本来源兼容加固（2026-12-31）

<!-- release-notes:start -->
### Emby / Jellyfin 局域网自动发现（免手敲 IP 与端口）
- **进入即静默探测**：打开首次引导或「添加来源」弧面铁盒画廊时，后台自动并发发送标准 UDP `7359` 局域网广播（兼容全局广播与各活跃子网定向广播，无需任何新增系统权限），毫秒级发现同局域网内的 Emby 与 Jellyfin 服务；未发现或已全部添加时保持界面纯净零打扰
- **单台直达 / 多台自由选择**：发现单台新服务时，在标题下方固定位置淡入烟熏玻璃微光胶囊，点击自动滑至对应卡片并预填服务器名称与地址；发现多台服务时点击弹出 `ObsidianSheet` 局域网服务选择器（支持一键重新扫描），选中后自动切卡并预填表单；手动点进 Emby / Jellyfin 表单时也会复用本次发现结果提供一键填入建议
- **反代域名与容器内网智能兼容**：完整保留服务端通告的 HTTPS 反向代理域名、自定义端口与子路径，仅在回传地址为不可达回环或容器内网 IP 时自动替换为回包来源 IP

### 跨版本数据安全与预览包体验优化
- **向后兼容未知来源类型**：从预览/实验分支切回正式版时，安全跳过暂不支持的已保存来源类型并完整保留原始加密配置，彻底避免切换来源弹窗异常崩溃
- **PR 预览包升级**：开源 CI 预览构建改用独立签名并直接产出原生 `.apk` 文件，下载即装无需解压
<!-- release-notes:end -->

> 正式版 `v1.0.55` (`versionCode = 155`) · 字节数 `55,330,547` B（`52.77 MiB`） · SHA-256 `5dd61900e17fc5ba3ede6d89ccd687c7aba857ee88376ba1775690cddedfa896` · JVM 单测 `302 / 302 PASS`（`CoreTest` 186 + `UpdatePolicyTest` 28 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `VaultSourceTest` 1） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 三变体合规门禁 0 违规、0 新增权限。

1. **Emby / Jellyfin 并发 UDP `7359` 局域网服务发现与空间门户集成（`core/source/LanMediaDiscovery.kt` · `ui/LanDiscoveryUi.kt` · `ui/OnboardingPortal.kt` · `ui/Browse.kt` · `ui/Dialogs.kt` · `ui/Icons.kt` · `LanMediaDiscoveryTest.kt` · `LanDiscoverySessionTest.kt` · PR [#17](https://github.com/njzydark/PureVideo/pull/17)）**
   - `LanMediaDiscovery` 采用分品牌独立临时 UDP Socket 并发发送 `who is EmbyServer?` 与 `who is JellyfinServer?` 至 `255.255.255.255:7359` 及全部活跃 IPv4 非回环网卡子网广播地址，按流式回调即时吐出首包（实测 ~22 ms），退出门户自动取消协程释放 Socket；严格保留合法 HTTPS/HTTP 域名与反代子路径，兼容 Jellyfin `EndpointAddress` 回退，自动纠偏 `127.0.0.1`/`0.0.0.0` 及跨网段 `172.17–31.x.x`/`10.42.x.x` 容器内网地址并按 `(kind, id/url)` 稳定去重排序。
   - `SpatialOnboardingPortal` 在 `FIRST_LAUNCH` 与 `ADD_SOURCE` 两种模式下均启动静默异步发现，于 `PortalFloatingHeader` 下方预留固定 `42 dp` 透明槽位（零布局跳动、随 `chromeAlpha` 景深退让淡出），过滤本地已保存源后提供单台胶囊直达、多台 `ObsidianSheet` 列表选择 + 重新扫描，以及手动打开 Emby/Jellyfin 表单时的非侵入式建议胶囊；全套状态已在 PICO 空间模拟器完成真实 UDP `7359` 端到端实拍验收。
2. **加密 Vault 向前兼容保护与 CI 预览包直传优化（`core/storage/Vault.kt` · `VaultSourceTest.kt` · `.github/workflows/{ci,release}.yml` · `app/build.gradle.kts`）**
   - `Vault.sources()` 遇到其他分支写入的未知枚举 `Kind` 时安全跳过且不覆盖原始加密载荷，补齐回归测试；CI 隔离独立 `PUREVIDEO_PREVIEW_*` 预览签名并在 `upload-artifact@v7` 启用 `archive: false` 直接输出原生 `.apk`。

---

## `v1.0.54` B 站 HD 登录态 OAuth2 深度保活与 VOD / 直播防重连防缓冲全面加固（2026-12-30）

<!-- release-notes:start -->
### B 站登录态长效保活（对齐社区主流方案）
- **HD OAuth2 双通道续期**：修复此前 Android HD 扫码账号误走 Web Cookie 刷新导致续期静默失败的问题；对齐 PiliPlus / BV / bilimiao2，采用 `oauth2/info` 主动巡检 + `POST /x/passport-login/oauth2/refresh_token`（兼容 `api/v2` 回退）原子续期 `access_key`、`refresh_token` 与 Web `SESSDATA`/`bili_jct`，即便网页态已报 `-101` 也能无感救活，并自动为升级前老账号回填到期时间
- **并发防撞与同步落盘安全**：全局按来源 ID 复用受管客户端并加跨实例续期互斥锁，彻底消除游离播放器实例把有效账号刷失效的风险；新凭据先校验非空并同步落盘加密 Vault 再吊销旧票；「我的」页刷新失败时如实提示，不再误报「已刷新账号」

### 根治 B 站视频与直播反复重连和缓冲
- **满缓冲续连与稳态抗切线风暴**：修复满缓冲停读后内核 TCP 残留缓存绕过空闲重连判定、误拉黑健康主节点并反复触发「重连 1/3」的问题；已测速的慢节点冷却锁定 3 分钟防多节点每 15 秒无休止切线，断流换线即时中止旧连接并跨重建记住坏节点
- **原生官方 CDN 优先与快速交接**：遵循社区主流四层节点优先级，始终优先连接 B 站服务端原生返回的官方节点，跨云合成镜像退至官方节点之后、PCDN 之前作为兜底；放宽读取超时至 15 秒并精简外层重复重试，避免失效链接死卡缓冲
- **B 站直播追帧与多格式回退**：直播新增微倍速自动追帧（`0.97×–1.05×`）与 `BEHIND_LIVE_WINDOW` 原地回正（不再整机重建播放器或频繁切换线路），同时保留 `fmp4 → ts → flv` 多格式备用链路
<!-- release-notes:end -->

> 正式版 `v1.0.54` (`versionCode = 154`) · 字节数 `55,330,547` B（`52.77 MiB`） · SHA-256 `950a71e7090822a863800e29685be12a4bc02b8ed931c188e6876a072b05a703` · JVM 单测 `288 / 288 PASS`（`CoreTest` 186 + `UpdatePolicyTest` 28 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · PICO 模拟器完成双进程连续线上 OAuth2 真续期（`1814170710 → 1814170757 → 1814170988`）与 1080P60 实播验证。

1. **B 站 HD OAuth2 / Cookie 双通道保活与 Vault 同步落盘加固（`core/source/bili/BiliModels.kt` · `core/source/bili/BiliAuth.kt` · `core/source/bili/BiliClient.kt` · `core/storage/Vault.kt` · `ui/Library.kt` · `ui/Cinema.kt` · `ui/BiliProfile.kt`）**
   - `BiliCredentials` 新增 `accessKeyExpiresSec` 持久化字段；`BiliAuth` 新增 `checkAppOAuthInfo()`（`GET /x/passport-login/oauth2/info`，支持 `61000`/`-101`/`-663`/`86000` 失效识别与老账号 `expires_in` 回填）、`refreshAppOAuthToken()`（主路径 `POST /x/passport-login/oauth2/refresh_token` + `api/v2` 非过期错误回退）、`buildBiliAppOAuthHeaders()`（统一附带持久化 `Buvid` 与设备指纹 Cookie）。
   - 旧 Web 扫码通道新增 `Set-Cookie` 强制非空校验与 `onBeforeConfirmWebRefresh` 先同步落盘再调用 `confirm/refresh`；`Vault.save(..., commitSync = true)` 线程安全同步提交；`Library.biliFor(source)` 托管单实例替代 `Cinema.kt` 全部 5 处游离 `Bili(src)`，`BiliClient` 按 `sourceId` 加并发续期互斥锁并将非 WBI 接口与 `postAppForm()` 纳入保活与 `-101` 自愈；`BiliProfile.kt` 真实区分 `Failed` / `Expired` / `Skipped` 提示。
2. **B 站 VOD 与直播防重连、防缓冲全链路修复（`core/source/bili/BiliCdnSelector.kt` · `core/source/bili/BiliLive.kt` · `core/source/Http.kt` · `player/ChunkedStreamEngine.kt` · `player/Media.kt` · `player/PlaybackResilience.kt` · `ui/Cinema.kt` · `BiliKeepAliveAndPlaybackStabilityTest.kt`）**
   - `ResilientChunkedStreamEngine` 新增 `IDLE_RECOVERY_BUDGET_BYTES = 2 MiB` 解决满缓冲停读后内核 `SO_RCVBUF` 残留字节冲掉 `idleCandidate` 导致误封主节点；单 URL 流支持中途断连原地重连 1 次；`buildAttemptOrder()` 将 `excludeFirstIdx` 放队尾保底而非永久删除；`closeUpstream()` 中途关闭补调 `upstream.abort()`；`ChunkNodeHealthTracker` 区分未探明节点与已测速节点并加 `SLOW_REPROBE_INTERVAL_MS = 180s` 防多节点 15s 无限轮切；新增 `CdnHostHealthRegistry` 跨 `retry++` 重建保留坏节点黑名单。
   - `expandDomesticUposMirrors()` 严格遵循社区四层优先级（服务端原生 Tier 1/2/3 官方节点优先，最多 3 个跨云合成镜像排在官方之后、PCDN 之前）；`AGILE_MULTI_CDN_READ_TIMEOUT_SEC` 放宽至 `15s`；新增 `ResilientStreamLoadErrorPolicy`（HTTP 403/404/410/416 零外层重试、瞬态 IO 最多 1 次 `500ms` 重试）。
   - `BiliLive` 扩展 `BiliLivePlaySelection.fallbackUrls` 保留 `ts`/`flv` 降级线路；直播 `ExoPlayer` 启用 `DefaultLivePlaybackSpeedControl`（`0.97×–1.05×`）与 `BehindLiveWindowRecoveryTracker`（30s 内最多 3 次原地 `seekToDefaultPosition() + prepare()`），刷新直播流时清空 `triedFallbackVideoUrls`。

---

## `v1.0.53` 第三方 Emby/Jellyfin 兼容与 302 链路加固、视频诊断升级、高清封面与极速 Preview CI（2026-12-30）

<!-- release-notes:start -->
### 第三方 Emby / Jellyfin 兼容与 302 链路加固
- **反代子路径与标准播放协商**：完整支持 `/emby`、`/jellyfin`、`/secret` 等反向代理自定义子路径并自动清洗粘贴的 `/web/index.html#!/home` 后缀；升级为 `POST /Items/{id}/PlaybackInfo` 携带通配直连 `DeviceProfile`（名称同步「默认 / 兼容 / 自定义」客户端标识，完整声明常见内嵌与外挂字幕，避免无谓转码与烧录，非 `401` 异常自动回退 `GET`）；新增非管理员 API Key `GET /Users/Me` 回退
- **更稳的 3 级选链与 12 跳 302 加固**：优化为 `DirectStreamUrl` → 公开可达 `Path` → `/Videos/{id}/stream` 并自动过滤容器内网/私网 `.strm` 地址（如 `alist:5244`、`192.168.x.x`）；媒体流、外挂字幕与原盘重定向支持 12 跳、中文与空格 `Location` 编码、内存严格同源 Cookie、独立播放连接池与 `RequiredHttpHeaders` 透传
- **消除多余探测与字幕/凭据隔离**：Emby/Jellyfin 已知视频容器 0 请求跳过蓝光 UDF 探测，远端 MKV 内嵌字体扫描延后至首帧稳定 2.5 秒且关闭预读；精确保护二进制 PGS `.sup` 外挂字幕并复用 `.ass` 首次拉取；外挂字幕与主视频 CDN 凭据严格隔离，日志与离线缓存索引自动剥离 `api_key`（详见 [PR #14](https://github.com/njzydark/PureVideo/pull/14)）

### 播放器诊断升级、高清封面与空间体验精修
- **右翼视频诊断面板全面增强**：新增视频编码/帧率、实时音视频码率、渲染管线、硬件/软件解码器标注与累计丢帧统计；精简底栏冗余手动 3D 按钮；统一片尾 5 秒连播倒计时卡片为左「取消」右「立即播放」并修复直播观看人数文案
- **高清封面解码与浏览流畅度提升**：提升列表与横幅封面解码上限（`1280px` / `960px` / `2048px`）并支持封面回退链；复用详情与侧栏公共组件、收敛下拉刷新释放与多窗左侧栏 `220 dp` 避让，优化浏览去重加载体验（详见 [PR #15](https://github.com/njzydark/PureVideo/pull/15)，部分优化致谢 [@Binlogo](https://github.com/Binlogo)）

### 开源 CI 提速与 Release 同级 PR 预览包
- **可共存高性能 PR 预览包与极速 CI**：PR 构建升级为 Release 同级 R8 非 debuggable 预览包（`dev.njzy.purevideo.preview` / `PureVideo Preview`，完整 16 KiB 全检、与正式版共存）；CI 复用预装 SDK/NDK/CMake 并启用单次 Gradle 构建、Kotlin 多线程后端、PR Build Cache 与 `.cxx` 缓存，全工作流升级原生 Node 24 Actions（0 告警，详见 [PR #16](https://github.com/njzydark/PureVideo/pull/16)）
<!-- release-notes:end -->

> 正式版 `v1.0.53` (`versionCode = 153`) · 字节数 `55,314,163` B（`52.75 MiB`） · SHA-256 `4aeb5fbc28b4c23e9f55040745e032b84e3369f701b87611aa9f6d86fb77bb5a` · JVM 单测 `274 / 274 PASS`（`CoreTest` 186 + `UpdatePolicyTest` 28 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `EmbyJellyfinCompatTest` 11 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **第三方 Emby / Jellyfin 协议兼容、302 链式加固与零探测瘦身收口（`core/source/Emby.kt` · `core/source/Http.kt` · `probe/AuthReader.java` · `player/Disc.kt` · `player/Media.kt` · `player/MvcSource.kt` · `player/AssSubtitleEngine.kt` · `player/SubtitleCharset.kt` · `ui/Cinema.kt` · `ui/Library.kt` · `core/offline/OfflineModels.kt` · `EmbyJellyfinCompatTest.kt` · PR [#14](https://github.com/njzydark/PureVideo/pull/14)）**
   - **子路径安全解析与通配 `POST PlaybackInfo`**：新增 `normalizeEmbyServerRoot()`、`resolveEmbyRelativeUrl()`、`isPrivateOrUnreachableDirectPathUrl()`、`buildEmbyPlaybackInfoRequestBody()`（通配 `{ "Type": "Video" }` / `{ "Type": "Audio" }`、`DeviceProfile.Name` 同步 `resolveMediaServerIdentity(s).clientName`、全量内嵌/外挂字幕声明）、`mergeMediaSourceRequiredHeaders()`、`appendEmbyQueryAuth()` 与 `resolveEmbyPlaybackStream()` 3 级选链；`fetchPlaybackInfo` 除 `401` 外自动回退 `GET /PlaybackInfo`，`connectMediaServer` 支持 `GET /Users` `403 → /Users/Me` 回退；`Emby.play()` / `Library.kt` / `Disc.kt` / `Media.kt` 全链路透传服务端 `PlaySessionId`。
   - **12 跳重定向、内存同源 Cookie 与认证补漏**：`Http.kt` 与 `AuthReader.java` 统一升级至 `MAX_REDIRECT_HOPS = 12`、`encodeUnsafeRedirectLocation()` 中文/空格编码与 302 `user:pass@` 作用域 Basic Auth（跨源严格剥离）；新增 `(scheme, host, port)` 严格隔离的 `OriginScopedMemoryCookieJar` 与独立高并发 `playbackDispatcher` / `playbackConnectionPool`；新增 `buildSubtitleScopedHttpClient()` 与 `ExternalSubtitleFetchCache` 补齐 `v1.0.48` 外挂字幕跨协议 302 与二次拉取缺口。
   - **零误探、PGS 保护与密钥卫生**：`shouldProbeDiscUdf()` 对 Emby/Jellyfin 已知非原盘容器 0 HTTP 请求跳过 UDF 探测并补齐 `Disc.totalBytesRead()` 对 SMB 2D ISO 的字节统计；远端 HTTP MKV 内嵌字体扫描延迟至首帧稳定 2.5s 且 `disablePrefetch = true`；`SubtitleCharset` 移除宽泛 `"/subtitles/"` 匹配保护 `.sup` PGS 二进制字幕；`resolveSubtitleClientConfig()` 隔离 Emby/WebDAV 字幕与主视频 CDN 凭据；`sanitizeSubtitleTrackKeyForLog()` 与 `stripSensitiveUrlQueryParams()` 确保 Logcat 与离线缓存 `index.json` 零 `api_key` 明文泄露；新增 11 组纯 JVM + 本地 Socket Mock Server 回归测试。
2. **视频诊断面板升级、高清封面解码、公共组件收敛与 5 秒连播精修（`ui/Cinema.kt` · `ui/Controls.kt` · `ui/Browse.kt` · `ui/BiliDetail.kt` · `ui/BiliProfile.kt` · `ui/FileBrowser.kt` · `ui/Library.kt` · `ui/CinemaMultiWindow.kt` · `ui/SharedArtLoads.kt` · `ui/VideoDetail.kt` · `player/VideoColorPolicy.kt` · `core/model/Models.kt` · `MainlineFixesTest.kt` · PR [#15](https://github.com/njzydark/PureVideo/pull/15)）**
   - 右翼「视频诊断」新增 `formatVideoFormatDiagnostic`、`formatVideoBitrateDiagnostic`、`formatRenderPipelineDiagnostic`、`formatVideoDecoderDiagnostic` 与累计丢帧统计；清理底部冗余手动 3D 切换并补齐 `formatLiveControlMeta()`；统一 5 秒连播卡片为左「取消」右「立即播放」；封面解码上限升至 `1280px` / `960px` / `2048px` 并支持 `Entry.artFallback`；抽离 `SharedArtLoads.kt` 与 `VideoDetail.kt`、泛化多窗左栏 `220 dp` 避让并去重翻页条目（致谢 [@Binlogo](https://github.com/Binlogo) PR #11）。
3. **Release 同级 PR 预览包与全工作流 CI 提速 / Node 24 零告警升级（`app/build.gradle.kts` · `gradle.properties` · `app/src/preview/res/values/strings.xml` · `.github/workflows/{ci,release,pages}.yml` · `docs/VERIFICATION_AND_RELEASE.md` · PR [#15](https://github.com/njzydark/PureVideo/pull/15) & [#16](https://github.com/njzydark/PureVideo/pull/16)）**
   - 新增可共存 `preview` 变体（`dev.njzy.purevideo.preview` / `PureVideo Preview`，完整 R8 非 debuggable + 16 KiB 全检）；CI 自动复用预装 SDK 35 / NDK 27.x / CMake，合并单测、三份清单与 Preview APK 为单次 Gradle 调用并启用 `--build-cache --parallel`、`-Xmx6g -XX:+UseParallelGC`、Kotlin `-Xbackend-threads=0`、同仓 PR 写缓存、`app/.cxx` 缓存与 `cache-cleanup: never`，同步升级全部工作流至原生 Node 24 Actions（0 告警，缓存命中 `CI / android` 实测降至 `47s`）。

---

## `v1.0.52` 播放器空间双翼与无缝连播升级、B 站悬浮侧栏与 PGC 筛选、Emby 媒体库管理及全端细节焕新（2026-12-29）

<!-- release-notes:start -->
### 播放器空间体验与连播升级
- **两翼几何与控制栏精修**：升级左右翼板自适应凹面倾角与 `680–920 dp` 充裕动态高度；统一控制栏左上角及错误遮罩返回按钮为「`← 返回`」；多窗口呼出或收起独立片库窗新增轻盈空间提示音
- **B 站单键常驻双翼与智能选集**：左下角合一为「双翼」开关并支持跨片持久化记忆（直播自动兼容）；双翼常驻时底栏与系统底标自动淡出、轻点银幕仅切底栏不关双翼；左翼顶部固定呈现封面/简介/UP 主/纯图标互动栏，仅下方列表独立滚动；全类型选集支持智能定位滚动（当前集已在一屏可见时不乱滚）与倒序跨集保留
- **片尾 5 秒提前倒计时无缝连播与激活提示根修**：剧集、番剧、分 P、合集与相关推荐在片尾剩余 5 秒提前弹出连播倒计时，播完零停顿无缝切入下一集（自动与「跳过片尾」互斥防冲突）；根修右上角杜比视界/HDR 激活提示因状态重组偶发卡滞不消失的问题

### B 站浏览与视觉全面焕新
- **极简空间导航与左外侧悬浮侧栏**：顶栏左侧来源切换精简为 `48 dp` 纯圆磨砂浮球；「热门」与「我的」侧栏升级为主窗左外侧悬浮空间侧栏（主窗保持居中全宽 4 列，双窗右侧自适应避让间距，未登录态极简无冗余）
- **空间下拉刷新、PGC 多维筛选与细节精修**：重构下拉刷新为 `+Z` 悬浮磨砂水晶球与彻底防卡死回弹；电影/番剧/国创/电视剧/纪录片 5 大 PGC 索引页支持动态多维排序与筛选；直播页「正在直播的关注」默认置顶无需上滑；详情页空简介顶对齐、长简介点击弹出空间浮层阅读全文；重绘经典「`币`」标与空心/实心五角星收藏图标

### Emby / Jellyfin 媒体库管理与系统适配
- **按来源自由编排媒体库**：在「更多 → 常用 → 媒体来源 → 媒体库顺序与显示」中实时调整顶栏与首页媒体库顺序及显隐（按来源独立持久化，子页调整返回首页自动刷新，且自动跳过隐藏库的最近添加请求）
- **B3110 OS 6.4 眼动 Hover 圆角裁剪优化**：全端对齐 PICO OS 6.4 眼控注视裁剪规范，彻底消除圆角按钮、筛选胶囊、侧栏条目与互动控件注视时的直角白边（详见 [PR #10](https://github.com/njzydark/PureVideo/pull/10)）
<!-- release-notes:end -->

> 正式版 `v1.0.52` (`versionCode = 152`) · 字节数 `55,281,391` B（`52.72 MiB`） · SHA-256 `a1bd056da8a0bb1f8cfda61b29e1d88a89f9b3c2090a8641494f0d1f8dd0608a` · JVM 单测 `255 / 255 PASS`（`CoreTest` 184 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 28） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **播放器空间双翼、片尾无缝连播、选集智能滚动与右上角激活提示根修（`ui/OverlayLayout.kt` · `ui/Cinema.kt` · `ui/Controls.kt` · `ui/BiliWings.kt` · `ui/SeriesWing.kt` · `ui/SpatialSoundEffects.kt` · `core/model/Models.kt` · `core/storage/Vault.kt` · PR [#10](https://github.com/njzydark/PureVideo/pull/10)）**
   - **空间双翼几何与持久化常驻解耦**：按真实观看距离 `atan` 曲线重标定自适应凹面倾角（`12.2°–28°`）并将动态高度提升至宽屏 `680–920 dp`（竖屏等比收敛）；统一控制栏左上角及错误遮罩返回按钮为 `← 返回`；合并 B 站左下角入口为单键「双翼」（持久化 `biliDualWings`，直播自动兼容），通过 `isPersistentBiliDualWingsActive` / `hasBlockingPlayerDrawer` / `resolvePlayerScreenTapAction` / `resolvePlayerLockTransition` 将常驻双翼与阻塞式设置抽屉解耦，保障底控与 `CaptionBar` 3.5 秒自动淡出、轻点银幕只切底控且锁屏不丢持久化偏好。
   - **左翼顶栏固定、智能选集定位与倒序跨集保留**：B 站左翼重构为顶部固定区（封面、标题、可展开简介、UP 主空间直达与纯图标赞/币/藏/三连）+ 独立滚动下方列表；新增 `shouldAutoScrollToListItem` / `resolveBiliWingActiveListIndex` 与按作用域键（`biliPartsOrderScopeKey` / `biliSeasonOrderScopeKey` / `seriesOrderScopeKey`）持久化的正倒序记忆，当前集已在视口内时不乱滚且跨集切换自动保持倒序。
   - **片尾 5 秒提前倒计时零停顿连播、多窗提示音与 DV/HDR Toast 防抖根修**：新增 `resolveAutoNextCandidate` / `resolvePreEndAutoNextCountdownSec` / `shouldResetAutoNextDismissalOnSeek`，在剧集、番剧、分 P、合集与相关推荐播至片尾剩余 5 秒（按当前倍速换算真实秒数）提前呈现倒计时并在播完零停顿切集（自动与「跳过片尾」互斥，短视频保持播后 3 秒倒计时）；多窗口呼出/收起片库接入 `SpatialSoundEffects` 程序化提示音；抽象 `reduceActivationToastTrigger` / `reduceActivationToastTimeout`（`4,200 ms`）彻底消除右上角杜比视界/HDR 激活提示因重组反复重置计时导致的卡滞不消问题。
2. **B 站极简来源浮球、悬浮空间侧栏、`+Z` 水晶球下拉刷新、5 大 PGC 多维筛选与视觉重绘（`ui/Browse.kt` · `ui/BiliProfile.kt` · `ui/BiliDetail.kt` · `ui/BiliInteractions.kt` · `ui/FileBrowser.kt` · `ui/Icons.kt` · `ui/CinemaMultiWindow.kt` · `core/source/bili/BiliFeed.kt` · `core/source/bili/BiliLive.kt` · `core/source/bili/BiliParsers.kt`）**
   - **顶栏来源浮球与左外侧悬浮侧栏**：顶栏左侧来源切换精简为 `48 dp` 纯圆烟熏浮球；「热门」与「我的」升级为主窗左外侧悬浮空间侧栏 `BiliBrowseLeftRailAugment`（`+10°` 内倾、`heightIn(max)` 贴合内容高度、`resolveBrowsePlacementOffsetDp` 在双窗右侧自动扩至 `220 dp` 防重叠，未登录态不挂载侧栏并呈现极简扫码引导；已登录态顶部指标栏切栏零闪烁）。
   - **`+Z` 水晶球下拉刷新与防卡死回弹**：以 `PullGestureRuntime` 重构 `SpatialPullToRefreshBox` 为 `+Z` 悬浮磨砂水晶球 + 单色彗星弧 + 橡皮筋阻尼回弹，通过 `resolvePullReleaseOutcome` / `shouldForcePullReboundOnStateChange` 根除松手或状态切换时卡滞不回弹。
   - **PGC 动态筛选、直播关注置顶与详情/图标焕新**：接入 `pgc/season/index/condition` 为电影/番剧/国创/电视剧/纪录片 5 大索引页补齐动态多维排序与条件筛选；直播页合并「正在直播的关注」与分区栏至索引 0 统一头项默认置顶；修复详情页空简介时 UP 主胶囊漂移并支持长简介点击呼出 `ObsidianSheet` 阅读全文；重绘经典「`币`」图标与空心/实心五角星收藏图标。
3. **Emby / Jellyfin 媒体库顺序显隐管理与 B3110 OS 6.4 眼动 Hover 裁剪规范（`ui/Dialogs.kt` · `ui/Library.kt` · `core/source/Emby.kt` · `core/model/Models.kt` · `core/storage/Vault.kt` · `CoreTest.kt` · `CinemaMultiWindowTest.kt`）**
   - 新增按 `sourceId` 持久化的 `EmbyLibraryDisplayPref`（`orderEmbyViewsForManagement` / `applyEmbyViewPreferences`）与 `DirtyEmbyHomeTracker`，在「更多 → 常用 → 媒体来源 → 媒体库顺序与显示」支持实时排序与显隐切换，子页修改返回首页自动刷新并跳过隐藏库最近添加请求；同步补齐全端 `.spatialHoverEffectGroup` → `.clip(shape)` → `.silentClick` 顺序以对齐 B3110 OS 6.4 `NodeCoordinator.invalidateLayerInteractable` 裁剪约束，新增 15 项回归单测使总单测提升至 `255 / 255 PASS`。

---

## `v1.0.51` 彻底修复 B 站 20M+ 4K/8K 高码率视频频繁缓冲与快进卡顿（2026-12-28）

<!-- release-notes:start -->
### 更新亮点
- **彻底修复 B 站 20M+ 4K/8K 高码率视频频繁「正在缓冲」与快进卡顿**：移除 2 MiB 串行切片改为纯连续流直读，消除分段建连停顿；拖拽或快进时立即中止旧网络请求，进度响应更干脆利落
- **跨云 UPOS 智能热切与避坑限速节点**：新增国内多云 UPOS 镜像智能交错兜底，自动绕开 PCDN、限速及 302 劫持节点；检测到持续慢节点（低于 1.05× 实时码率）时 6 秒内跨云无感热切，满缓冲后空闲断连支持原地续连且绝不误拉黑健康节点
- **全片源自适应大缓冲池与高网速防 OOM**：为 ExoPlayer 升级堆与码率自适应缓冲策略并开启 `largeHeap`，兼顾 B 站、Emby、Jellyfin、WebDAV 与 SMB 等全来源的高码率抗抖动、-10 秒丝滑回退与长时间播放稳定不闪退（详见 [PR #9](https://github.com/njzydark/PureVideo/pull/9)）
<!-- release-notes:end -->

> 正式版 `v1.0.51` (`versionCode = 151`) · 字节数 `55,199,471` B（`52.64 MiB`） · SHA-256 `f09d60eca45ade00cdd6685d48b5138335911015b6b160b202f8e25f039d1cb0` · JVM 单测 `240 / 240 PASS`（`CoreTest` 169 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 28） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **B 站高码率连续流热切、跨云 UPOS 镜像交错兜底与全片源自适应缓冲架构（`core/source/bili/BiliCdnSelector.kt` · `player/ChunkedStreamEngine.kt` · `player/CinemaBufferPolicy.kt` · `player/Media.kt` · `core/source/Http.kt` · `ui/Cinema.kt` · `AndroidManifest.xml` · `BiliHighBitrateStreamingTest.kt` · PR [#9](https://github.com/njzydark/PureVideo/pull/9)）**
   - **CDN 评分净化、302 劫持隔离与跨云 UPOS 镜像交错（`BiliCdnSelector.kt`）**：将 `*.edge.mountaintoys.cn`、`mountaintoys.cn`、`yirujs.com` 与通用 `xy\d+x\d+x\d+x\d+xy\.` PCDN 降权至 Tier 5（`-100`），将存在 302 劫持的裸 `upos-sz-mirrorhw` / `upos-sz-mirrorhwo1` 降权至 Tier 2（`+70`），仅保留实测直出 206 的 `upos-sz-mirrorhwb` 于 Tier 1；新增纯 JVM `expandDomesticUposMirrors()`，为国内签名 `/upgcxcode/` 安全 UPOS 链接合成跨云镜像并按云厂商（`ALI / COS / HW / OTHER`）轮询交错排布，首次热切即可跳出拥塞云厂商；保持 `AVC > AV1 > HEVC` SDR 编码优先级不变。
   - **单线程纯连续流热切、快进即时中止与满缓冲空闲续连（`ChunkedStreamEngine.kt` · `Media.kt` · `Http.kt`）**：生产播放默认改为无界连续流（`chunkSizeBytes = C.LENGTH_UNSET`，即 `Range: bytes=pos-`），零额外预取线程与双缓冲数组；通过 `CancellableCallFactory` 在快进/关闭时立即中止在途 OkHttp 请求；按纯活跃读取口径（剥离 `open()` TTFB 与下游背压停顿）校准 `6s / 1 MiB` + `1.05×` 实时码率慢节点阈值、`15s` 全局节流、`>= 1.25×` 防抖乒乓保护与官方 UPOS 防降级至 PCDN 守卫；新增 `4s` 空闲套接字原地续连（`IDLE_RECONNECT_GAP_NS`），满缓冲后 CDN 主动关闭空闲连接时按精确偏移原地重连且不拉黑健康节点；仅对非直播 B 站及多候选流收紧 `8s / 10s` 超时，其余来源保持 `15s / 30s`。
   - **全片源堆/码率自适应缓冲与 `largeHeap` 防高网速 OOM（`CinemaBufferPolicy.kt` · `Cinema.kt` · `AndroidManifest.xml`）**：启用 `android:largeHeap="true"`（PICO Space OS 上限 `576 MiB`），通过 `resolveCinemaBufferConfig()` / `buildCinemaLoadControl()` 为全协议点播按堆配额自适应设置 `32–144 MiB` 缓冲上限（`576 MiB` 堆下达 `144 MiB`）、`25s / 50s / 1.5s / 3.5s` 策略与 `10s`（Remux/小堆 `5s`）关键帧回退缓存，直播保持低延迟 `5s / 15s / 1s / 2s`；新增 `BiliHighBitrateStreamingTest` 16 项回归单测，总单测提升至 `240 / 240 PASS`。

---

## `v1.0.50` 修复应用内更新多窗口授权「允许安装未知应用」后需重启才能安装的死锁

<!-- release-notes:start -->
### 更新亮点
- **应用内更新旁窗授权零重启自动续装**：修复在 PICO Space OS 多窗口模式下，下载新版本后点击「前往授权」开启「允许安装未知应用」并返回 PureVideo 时仍提示等待授权、点击再次被踢回设置且必须退出重启应用才能安装的死锁问题
- **实时权限感知与全量防重入校验**：授予安装权限后，无需重启即可自动完成 APK 存在性、SHA-256 与官方签名证书复核，并严格仅拉起一次系统安装器；若在系统设置中手动授权，更新卡片与设置项也会实时切换为「立即安装」，且播放影片期间仅静默就绪、绝不打断观影
<!-- release-notes:end -->

> 正式版 `v1.0.50` (`versionCode = 150`) · 字节数 `55,166,691` B（`52.61 MiB`） · SHA-256 `95cc5ecc0c007b780e1b9b83954a7697a3db92c034631c616136c9e4ac30f72f` · JVM 单测 `224 / 224 PASS`（`CoreTest` 169 + `CinemaMultiWindowTest` 16 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 28） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **PICO Space OS 多窗口应用内更新未知来源授权自动续装与全量防重入校验（`core/update/InstallPermissionCoordinator.kt` · `core/update/ApkInstaller.kt` · `core/update/AppUpdateManager.kt` · `platform/LaunchActivity.kt` · `ui/Browse.kt` · `ui/CinemaMultiWindow.kt` · `ui/Dialogs.kt` · `ui/UpdateUi.kt` · `UpdatePolicyTest.kt` · PR [#8](https://github.com/njzydark/PureVideo/pull/8)）**
   - **窗口获焦 + 生命周期双钩子与单飞协调（Layer 1）**：在 `LaunchActivity.onWindowFocusChanged(true)`、`Browse.kt`（`HomePage` `LocalWindowInfo.current.isWindowFocused` 与 `ON_START`/`ON_RESUME`/`ON_STOP`）及 `UpdateUi.kt`（`UpdateDetailsSheetContent` 所在 `BasicSheet` 模态子窗获焦）接入统一权限复检；新增线程安全、单飞防重入的 `InstallPermissionCoordinator`，通过 `isPureVideoPlaybackActive()` 统一守卫单/双窗口播放状态（播放中绝不打断，仅静默转至 `ReadyToInstall`），并在 `pendingInstallAfterPermission == true && !isPlayer` 时消费标记并复用与 `installReadyApk` 一致的文件存在性、SHA-256 与官方证书校验流程，严格仅拉起一次系统安装器。
   - **授权等待期实时感知（Layer 2）**：进入 `NeedInstallPermission` 且前台可见时，通过 `ApkInstaller.startWatchingInstallPermission` 安全监听 `AppOpsManager` 的 `REQUEST_INSTALL_PACKAGES` 模式变更（兼容 `permissionToOp` 与 `"android:request_install_packages"` 兜底及 PICO OS 6.3/6.4 异常隔离），配合严格受前台可见性、目标状态与 120 s 上限约束的 800 ms 轻量兜底轮询，离开状态或切后台立即注销，零常驻耗电。
   - **按钮与弹窗入口前置复检与回归单测（Layer 3）**：`AppUpdateManager.openInstallPermissionSettings(isPlayer)` 入口先复检 `ApkInstaller.canRequestPackageInstalls`，已获授权直接续装或静默就绪，不再误跳系统设置；顶栏更新微球、设置页「检查更新」项与更新详情弹窗挂载时同步调用 `syncInstallPermissionState` 消除过期文案；`UpdatePolicyTest` 新增 6 组覆盖三层场景、并发单飞与校验失败关闭的回归单测（`22 → 28`），总单测达 `224 / 224 PASS`。

---

## `v1.0.49` 全新空间电影铁盒首屏引导与来源画廊、多窗口僵尸窗根修及 B 站评论体验优化

<!-- release-notes:start -->
### 更新亮点
- **全新空间 2:3 电影铁盒首屏引导与来源画廊**：首次启动及「更多 → 添加来源」统一升级为透视空间悬浮弧面电影铁盒画廊（本机目录 / SMB / 哔哩哔哩 / Emby / Jellyfin / WebDAV），支持动态流光跟随、空间拨盘音效与上次位置记忆，呼出表单时背景自然景深退让，并可一键切入片库浏览
- **修复多窗口模式连续观影窗口滞留与卡顿**：彻底解决开启空间多窗口后在纯黑/柔暗影院下连续播放并关闭多部影片导致系统底栏滞留多个同名窗口、页面卡顿无响应的问题，全程严格保持唯一活动窗口
- **B 站视频详情页评论区空间统一与交互修复**：将视频详情页评论弹窗统一至 `ObsidianSheet` 空间浮层，修复切换「按时间（最新）」排序不即时生效的问题，并修复评论点赞爆发特效撑大行高或被边界裁切的显示异常
<!-- release-notes:end -->

> 正式版 `v1.0.49` (`versionCode = 149`) · 字节数 `55,166,691` B（`52.61 MiB`） · SHA-256 `615c998d0990f21763e659f2834cbf25e2710298f1ea4c65b0047072253984db` · JVM 单测 `218 / 218 PASS`（`CoreTest` 169 + `CinemaMultiWindowTest` 16 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 22） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **全新空间弧面 2:3 电影铁盒 Onboarding 与来源画廊（`ui/OnboardingPortal.kt` · `ui/Library.kt` · `ui/Browse.kt` · `ui/Dialogs.kt` · `core/storage/Vault.kt` · `ui/SpatialSoundEffects.kt` · `SpatialOnboardingTest.kt` · PR [#7](https://github.com/njzydark/PureVideo/pull/7)）**
   - **新老用户统一空间入口**：首次启动零配置状态直接呈现无外框透视空间电影铁盒画廊（排序：本机目录 · SMB · 哔哩哔哩 · Emby · Jellyfin · WebDAV），顶部采用无边框垂直排版与随聚焦品牌色流动的呼吸光晕，支持记忆上次聚焦来源、完整复用原有来源表单与 B 站扫码登录，并在弹层呼出时自动呈现卡片景深退让与丝滑入库动效；同步清理旧版列表式添加来源死代码。
   - **PICO OS 6.4 光学与 90 Hz 性能精修**：针对 B3110 OS 6.4 眼控注视机制采用 `SpatialHoverEffectGroup` + `clipShape(24dp)` 自定义悬停层彻底消除默认 90° 灰白四角，调整 `DstIn` 柔羽边界消除边缘卡片半虚裁切，并采用零分配 `drawWithCache` 圆角绘制与紧致底栏留白。
2. **多窗口模式纯黑/柔暗影院僵尸窗口泄漏与卡顿根修（`ui/CinemaMultiWindow.kt` · `ui/Browse.kt` · `platform/LaunchActivity.kt` · `ui/Ambient.kt` · `CinemaMultiWindowTest.kt`）**
   - 根除 `FULL_SPACE` 下依赖 `restoreWindowContainer` 在 `closeStage()` 后抛出 `IllegalStateException: There is no stage open` 触发重复 `openWindowContainer` 泄漏僵尸 `LaunchActivity` 的恶性缺陷；统一改为全模式 `CLOSE_BROWSE`（`PureVideoAppStore` 完整保留内存片库状态）、复用固定 `BROWSE_WINDOW_TAG = "primary"`、在 `REOPEN_BROWSE_CENTERED` 与系统底栏关闭链路补齐异步容器关闭/重建同步等待与单活 `LaunchActivity` 守卫，以及 `SHARED_SPACE` 下跳过冗余 `closeStage()`。
3. **B 站视频详情页评论空间弹窗统一、最新排序与点赞动效修复（`ui/BiliDetail.kt` · `ui/BiliInteractions.kt` · `ui/BiliWings.kt` · `ui/SpatialFeedback.kt` · `core/source/Bili.kt` · `core/source/bili/BiliFeed.kt` · `core/source/bili/BiliParsers.kt` · `CoreTest.kt`）**
   - 将 B 站视频详情页评论弹窗统一迁移至 `ObsidianSheet` 空间浮层，补齐层次感与一致关闭交互；修复评论弹窗切换「最新」排序未即时生效的问题；将原位 `SpatialActionBurstLayer` 锚定为零尺寸占位并抬升至滚动列表上方，彻底解决点赞特效撑大评论行或被边界裁切。

---

## `v1.0.48` 空间多窗影院、4K 特效画质与杜比视界直通修复、柔光底栏精修及 302/STRM 播放兼容

<!-- release-notes:start -->
### 更新亮点
- **空间多窗影院体验（默认单屏 + 按需唤出独立片库窗）**：默认保持纯粹单屏观影，播放中点击底栏 `⊞` 即可在「上方 / 左侧 / 右侧 / 居中」按需唤出独立片库窗，支持边看边选片并自动避让左右翼板；窄竖屏播放时左右翼板自动放平倾角、约束高度，底栏首行首尾图标对称精修
- **开启空间特效保持 4K 清晰度 + 杜比视界直通修复**：修复开启外沿柔光、羽化圆角或自动去黑边时视频渲染表面锁死 1080p 的问题，升级至最高 4K 输出；修复杜比视界 Profile 5 在默认直通模式下被误强转 SDR 的问题
- **屏后柔光与系统底栏体验优化**：1:1 物理等距裁切 44% 柔光纯透明边界，在不打折柔光亮度与扩散范围的前提下让系统底栏显著贴近银幕；移除播放控条隐藏后的冗余等待延时，系统底栏收起更利落
- **公益 / 302 Emby 与网盘 STRM 播放兼容**：放行媒体流只读 `GET/HEAD` 的 HTTPS → HTTP 跳转及 HTTP 直链并强制剥离敏感认证头；支持 Emby 302、STRM 与「打开网络链接」中含 `user:pass@` 账号密码的直链，自动转为当跳 Basic 认证安全播放
<!-- release-notes:end -->

> 正式版 `v1.0.48` (`versionCode = 148`) · 字节数 `55,101,155` B（`52.55 MiB`） · SHA-256 `9868c8706e34ac9f16dec2d8bfae0d49ffd46e5a216cc800d584451fb8b00d8d` · JVM 单测 `211 / 211 PASS`（`CoreTest` 168 + `CinemaMultiWindowTest` 16 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 22） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **独立影院窗与按需唤出片库双窗体验（`Main.kt` · `ui/Browse.kt` · `ui/Cinema.kt` · `ui/Controls.kt` · `ui/Dialogs.kt` · `ui/OverlayLayout.kt` · `ui/Library.kt` · `CinemaMultiWindowTest.kt` · PR [#5](https://github.com/njzydark/PureVideo/pull/5)）**
   - **默认单屏 + 按需双窗**：播放时默认以独立 `Cinema` 窗口纯粹观影并自动收起片库窗；点击底栏 `⊞` 按钮可随时按需唤出独立片库窗，支持「片库唤出位置」持久化空间下拉配置（上方 / 左侧 / 右侧 / 居中）与左右翼板自动互斥避让，彻底移除片库内冗余的返回悬浮胶囊，点击系统底栏关闭即可回到单屏影院。
   - **窄竖屏自适应翼板与底栏对称精修**：左右翼板根据实际拟合银幕宽度自适应放平倾角并夹紧竖屏高度，避免视角折断或溢出；底栏 Row 1 镜像对称排布、Row 3 左侧减负对齐并保障剧集 5 键窄屏保底宽度。
2. **4K 空间特效表面与杜比视界 Profile 5 直通根修（`player/Eyes.kt` · `player/VideoColorPolicy.kt` · `ui/Screen.kt` · `CoreTest.kt`）**
   - `Eyes` GLES `SurfaceRenderTexture` 分辨率上限由 1080p 提升至最高 4K（按源分辨率自适应），开启羽化、外沿柔光或自动去黑边时彻底消除 4K 片源被迫降采的问题。
   - 修正 `VideoColorPolicy` 中杜比视界 Profile 5 在 `PASSTHROUGH` 直通模式下误走 SDR 色调映射的条件判断，恢复原色直通表现。
3. **屏后柔光 44% 透明死区 1:1 无损裁切与系统底栏并行收起（`ui/Ambient.kt` · `ui/OverlayLayout.kt` · `ui/Cinema.kt` · `CinemaMultiWindowTest.kt`）**
   - 引入 `PHOTON_GLOW_DEAD_AIR_SCALE = 0.56f` 与物理 dp 等效高斯模糊/扩散映射（`dLegacy`），在保持 10–180 dp 区间 ±0.02 alpha 严格 1:1 视觉等价的前提下裁去 44% 不可见透明边框，大幅缩近系统底部 CaptionBar 与银幕的距离。
   - 将冗余 `PLAYER_CAPTION_BAR_IDLE_HIDE_DELAY_MS` 归零，使 PICO OS 6 内置 `AutomaticHide` 计时器与播放控条收起并行触发，减少底栏残留时长。
4. **公益 / 302 Emby HTTPS→HTTP 媒体直链与 `user:pass@` 兼容加固（`core/source/Http.kt` · `core/source/Emby.kt` · `core/offline/OfflineDownloadManager.kt` · `probe/AuthReader.java` · `ui/Library.kt` · `ui/Browse.kt` · `CoreTest.kt`）**
   - 媒体播放、探测（`AuthReader`）与离线缓存客户端启用只读 `GET/HEAD` 媒体重定向策略（`enableMediaStreamRedirects`），允许 HTTPS→HTTP 降级跳转与 Emby HTTP 直链并强制剥离 `Cookie` / `Authorization` / `X-Emby-Token` / `X-Emby-Authorization`（保留 URL query token 签名），而控制面 REST API 客户端继续严禁降级与内嵌凭据。
   - 新增 `sanitizeMediaUrl()` 与当跳 `ScopedRedirectBasicAuthTag`：自动剥离直链/302/STRM/网络链接中的 `http(s)://user:pass@host` 凭据并转为当跳 `Authorization: Basic`（UTF-8 百分比解码），跨跳立即清除，防凭据透传或泄露至下游 CDN；新增 4 项回归单测，总单测提升至 `211 / 211 PASS`。

---

## `v1.0.47` 应用内检查更新与安全直装 + 全新「更多」双页弹窗与层级返回导航

<!-- release-notes:start -->
### 更新亮点
- **开源版应用内检查更新与安全安装**：启动时可自动静默检查新版本，顶栏右侧克制出现独立更新微球与红点角标（注视悬浮显示纯文字气泡），点击可查看跨版本合并后的更新内容、后台断点下载、校验 SHA-256 与签名后直达系统安装；支持「跳过此版本」及在「设置 → 软件更新」中独立开关自动检查与提示音
- **全新「更多（⋯）」双页弹窗**：顶栏直接集成居中 `常用 | 设置` 分段切换；`常用` 聚合快捷操作、扫码登录与媒体来源，`设置` 收纳播放体验（含内联「实时 2D 转 3D（实验）」开关，无需再进二级实验室弹窗）、主窗口预设与软件更新
- **弹窗二级菜单支持返回上一级**：从「更多」进入添加/编辑来源、观看历史、软件更新、打开网络链接等子菜单时，弹窗左上角新增对称 `←` 返回按钮，点击或按返回键/Esc 即可逐层回到上一级，关闭弹窗仍一键退出
<!-- release-notes:end -->

> 正式版 `v1.0.47` (`versionCode = 147`) · 字节数 `55,019,195` B（`52.47 MiB`） · SHA-256 `197cdde108ea223cea68b05baa4dced0517bcbd48f20d97b757db5a597091098` · JVM 单测 `191 / 191 PASS`（`CoreTest` 164 + `SmbServerRootTest` 5 + `UpdatePolicyTest` 22） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 无私钥 Vibe Lab 合规门禁 0 违规权限。

1. **合规隔离的应用内检查更新与安全下载安装（`core/update/*` · `ui/UpdateUi.kt` · `ui/Browse.kt` · `app/build.gradle.kts` · `app/src/selfUpdate/AndroidManifest.xml` · `.github/workflows/*`）**
   - **签名与渠道合规隔离**：将 `REQUEST_INSTALL_PACKAGES` 与 `update.fileprovider` 严格隔离至条件源集 `app/src/selfUpdate/`，仅在官方开源正式签名构建（或显式 `-Ppurevideo.selfUpdate=true`）时编译注入；无私钥 Vibe Lab 与默认 PR Debug 构建零受限权限声明，且运行期校验本机签名证书 SHA-256，非开源正式签名通道自动隐藏更新入口；`ci.yml` 与 `release.yml` 同步新增自动化权限门禁。
   - **双源元数据与跨版本合并日志**：`pages.yml` 自动生成 `latest.json`（含最近 10 个稳定版 `recentReleases` 摘要），客户端优先读取 GitHub Pages `latest.json` 并自动回退 GitHub Releases API；落后多个版本时按由新到旧合并展示中间全部版本更新亮点。
   - **安全校验与后台断点续传**：下载阶段支持 Range 断点续传、后台最小化继续下载（顶栏微球显示环形进度）、安装包完整性校验（SHA-256、包名、版本号、官方签名证书一致性）及系统安装权限授权引导回流。
   - **克制空间微球与偏好开关**：顶栏最右侧新增 `48×48 dp` 独立更新微球（`TopNavBar` `offset.x` 精确补偿保持三段主岛 `0 px` 偏移）、`#FF453A` `zOffset` 空间红点角标、居中 hover 纯文字 tooltip、单版本仅响一次的程序化提示音，以及持久化「自动检查更新」「新版本提示音」开关与「跳过此版本」策略；新增 `UpdatePolicyTest.kt`（22 项单测，总计 `191 / 191 PASS`）。
2. **「更多（⋯）」弹窗重构与全应用弹窗导航栈（`ui/Design.kt` · `ui/Dialogs.kt` · `ui/Library.kt` · `ui/Browse.kt`）**
   - 移除冗余「更多」标题行，在 `ObsidianSheet` 顶栏通过 `headerContent` 直接居中承载 `常用 | 设置` 分段控件与右侧 `×` 关闭按钮；将原「AI 实验室」二级弹窗精简为「设置 → 播放体验」内的内联「实时 2D 转 3D（实验）」开关。
   - `Library` 新增 `modalStack` 状态机（`openRootModalStack` / `pushModalStack` / `popModalStack` / `dismissOrPopModal`），从「更多」进入二级/三级子弹窗时 `ObsidianSheet` 左上角自动呈现与右侧 `×` 严格对称的 `←` 返回按钮，同时接管 `BackHandler` 与键盘 `Esc` 实现逐层返回。

---

## `v1.0.46` 修复 B 站番剧短预告时长显示异常（感谢 [@ALONELUR](https://github.com/ALONELUR) 贡献）

<!-- release-notes:start -->
### 更新亮点
- **修复 B 站番剧短预告时长显示错误**：修复主剧集列表及番外/PV 分区中不足 20 秒的预告片时长被错误放大 1000 倍（例如 11 秒显示成 3 小时）的问题

### 致谢
- 再次特别感谢 [@ALONELUR](https://github.com/ALONELUR) 贡献的 PR（[#4](https://github.com/njzydark/PureVideo/pull/4)），以多组真实番剧样本精准定位并彻底修复该问题！
<!-- release-notes:end -->

> 正式版 `v1.0.46` (`versionCode = 146`) · 字节数 `54,936,827` B（`52.39 MiB`） · SHA-256 `57a7f0a82257ed11fbb62a9cff22b8727471cf8c010ae26ae33d565a360b262f` · JVM 单测 `169 / 169 PASS`（`CoreTest` 164 + `SmbServerRootTest` 5） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验。

1. **修复 B 站番剧短预告 / PV 时长解析错误（`core/source/bili/BiliPgc.kt` · `CoreTest.kt` · PR [#4](https://github.com/njzydark/PureVideo/pull/4) by [@ALONELUR](https://github.com/ALONELUR)）**
   - `pgc/view/web/season` 接口在主剧集列表和附加分区中均以毫秒返回 `duration`，移除原 `normalizePgcDurationMs` 对 `< 20000` 正数误乘 `1000` 的启发式换算，改为直接保留毫秒值（缺失或负值钳位为 `0`），同时保留 `user_status.progress.last_time` 的秒转毫秒逻辑。
   - 新增 2 项基于真实番剧/PV 样本（7s / 11s / 16s / 19s）的回归单元测试并修正原正片用例输入，总单测提升至 `169 / 169 PASS`。

---

## `v1.0.45` 添加 SMB 来源支持省略共享名自动枚举共享目录（感谢 [@qijipossible](https://github.com/qijipossible) 贡献）

<!-- release-notes:start -->
### 更新亮点
- **添加 SMB 来源更省心**：支持留空「共享名称」，连接服务器后自动列出所有可见的共享文件夹，点击即可直接浏览和播放（自动过滤隐藏共享、打印机和系统 IPC；如服务器关闭共享枚举，仍可手填共享名）

### 致谢
- 特别感谢 [@qijipossible](https://github.com/qijipossible) 贡献的 PR（[#3](https://github.com/njzydark/PureVideo/pull/3)），实现了 SMB 服务器根目录共享列表自动发现与 Android R8 完整适配！
<!-- release-notes:end -->

> 正式版 `v1.0.45` (`versionCode = 145`) · 字节数 `54,936,827` B（`52.39 MiB`） · SHA-256 `74e57c19e27365b19eaf47bfd06b9f22a3dd6a009269283b2a950cbfa434e2e6` · JVM 单测 `167 / 167 PASS`（`CoreTest` 162 + `SmbServerRootTest` 5） · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验。

1. **SMB 服务器根目录自动枚举磁盘共享（`core/source/Smb.kt` · `core/source/SmbRpcDecodeException.kt` · `ui/Dialogs.kt` · `app/build.gradle.kts` · `SmbServerRootTest.kt` · PR [#3](https://github.com/njzydark/PureVideo/pull/3) by [@qijipossible](https://github.com/qijipossible)）**
   - `parseSmbUrl()` / `buildSmbRootUrl()` 支持省略共享名生成服务器根目录地址 `smb://host[:port]/`（完整兼容 IPv6 地址格式），保留填写子目录前须指定共享名与名称非法字符校验；`requireSmbTarget()` 严格防跨主机/端口越界，`openSmbShare()` 禁止对根目录直接发起文件读取。
   - 引入 `com.rapid7.client:dcerpc:0.12.13`（BSD-3-Clause，排除重复 `smbj` 与桌面 `guava`），通过 MS-SRVS `ServerService.shares1` 列出可见磁盘共享（忽略集群标志位 `STYPE_CLUSTER_*`，过滤隐藏 `$`、打印机与 IPC 共享）。
   - 在 `app/build.gradle.kts` 新增 AGP `AndroidDcerpcExceptions` ASM 字节码转换器，将 `dcerpc` 引用的桌面端 `java.rmi.UnmarshalException` 精准重映射到 `SmbRpcDecodeException`（`IOException`），确保 R8 Release 零缺类、零崩溃；补充 5 项 `SmbServerRootTest` 单元测试。

---

## `v1.0.44` B 站多 P 选集自动定位当前播放分 P（感谢 [@ALONELUR](https://github.com/ALONELUR) 贡献）

<!-- release-notes:start -->
### 更新亮点
- **优化 B 站多 P 视频选集定位**：打开「选集」面板、切换分 P 或切换正序 / 倒序时，列表会自动滚动定位到当前正在播放的分 P，手动滑动浏览时不会被播放进度打断

### 致谢
- 特别感谢 [@ALONELUR](https://github.com/ALONELUR) 贡献的首个社区 PR（[#2](https://github.com/njzydark/PureVideo/pull/2)），完善了 B 站多 P 选集的自动定位体验！
<!-- release-notes:end -->

> 正式版 `v1.0.44` (`versionCode = 144`) · 字节数 `54,854,903` B（`52.31 MiB`） · SHA-256 `642423de2d4e295882087c6528df22efd038e6bcee63f9591517b66f390fca17` · JVM 单测 `162 / 162 PASS` · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 修复 B 站多 P 选集定位并升级 GitHub Release 自动化更新说明提取。

1. **B 站多 P 选集自动定位当前分 P（`ui/BiliWings.kt` · `CoreTest.kt` · PR [#2](https://github.com/njzydark/PureVideo/pull/2) by [@ALONELUR](https://github.com/ALONELUR)）**
   - 新增 `biliPartScrollIndex(displayParts, currentCid)`：按当前播放 CID 在当前显示顺序（正序/倒序）中计算精确目标行索引，自动计入首行分组标题偏移，首项播放或无匹配 CID 时返回 `0` 以保留分组标题。
   - `BiliPlaylistRelatedTab` 使用 `rememberLazyListState(initialFirstVisibleItemIndex = scrollIndex)` 消除首帧回顶闪烁，仅在 `currentPartCid` / `scrollIndex` / 排序状态变化时触发 `scrollToItem(scrollIndex)`，确保手动浏览滚动状态独立于播放进度刷新；补充 2 项单元测试覆盖 50 分 P 正倒序与边界条件（总单测提升至 `162 / 162 PASS`）。
2. **GitHub Release 简洁更新说明自动化提取（`.github/workflows/release.yml`）**
   - Release 发布流水线优先提取 `docs/CHANGELOG.md` 中 `<!-- release-notes:start/end -->` 区块作为面向用户的更新亮点，详细技术记录保留在仓库内并通过链接直达。

---

## `v1.0.43` B3110 原生 Mono2Stereo 实时 2D→3D + 默认 AMBIENT 影院环绕声场与高清字幕升级

<!-- release-notes:start -->
### 更新亮点
- **新增实时 2D 转 3D（实验功能）**：在「设置 → AI 实验室」开启后，播放普通 2D 影片时可在右侧「银幕」面板一键切换为立体 3D，支持柔和 / 标准 / 强烈三档深度，同时完整保留 HDR、圆角羽化与动态外沿柔光效果（依赖本机系统模型，异常时自动恢复 2D 播放）
- **默认开启影院环绕声场**：优化空间音频默认策略，解决普通立体声听感偏单薄或音量起伏的问题
- **影院字幕更清晰通透**：默认字号更大、亮度更通透，新增柔和描边与自然阴影（已手动自定义字幕样式的用户不受影响）
<!-- release-notes:end -->

> 正式版 `v1.0.43` (`versionCode = 143`) · 字节数 `54,854,903` B（`52.31 MiB`） · SHA-256 `7c42058afda84b406d3cbb7d630e0ea33eddc20498b4c2d18f8c38f6b2310688` · JVM 单测 `160 / 160 PASS` · 全部 15 个 `arm64-v8a` `.so` 通过 16 KiB `PT_LOAD` 对齐校验 · 接入 B3110 原生 Mono2Stereo 实时 2D→3D 管线（零模型入包、自动从系统播放器只读 APK 提取），同步默认启用 `AMBIENT` 影院环绕声场并升级高清立体字幕排版。

1. **B3110 原生 Mono2Stereo 实时 2D→3D 管线（`player/stereo/*` · `mono2stereo/Mono2StereoJNI.kt` · `jniLibs/arm64-v8a/*` · `AndroidManifest.xml`）**
   - 接入与 B3110 系统播放器同源的 `libmono2stereo_jni.so` / `libmono2stereo_module.so` 及 QNN HTP V81 运行库（8 个 16 KiB 对齐 `.so` 随包内置）；模型资产不随包分发，在 B3110 上首次开启时通过 `PackageManager` 定位 `com.picoxr.videoplayer`（回退系统 APK 路径），动态提取当前 `assets/mono2stereo/` 全部文件至应用私有目录 `filesDir/mono2stereo/`，按源快照（相对路径/大小/CRC32）决定缓存复用与刷新，失败时自动保留旧缓存。
   - 顶部「AI 实验室」提供全局实验功能开关（默认关闭），仅开启后在非 MVC 2D 影片右侧「银幕」面板显示「开启实时 2D 转 3D」开关与 `柔和 / 标准 / 强烈` 三档立体强度（映射原生 mode `1 / 2 / 3`）；`aiStereoEnabled` 属 Tier 1 会话态，每次打开视频默认关闭，未开启时不触发模型提取、NPU 推理或额外显存分配，不影响普通 2D 播放与模拟器常规测试。
   - **异常自动回退 2D**：模型缺失/提取失败、原生初始化或画布绑定失败、分辨率超限或 GL 初始化失败时，`AiStereoProcessor` 自动关闭 `aiStereoEnabled` 并恢复普通 2D 渲染路径，HUD 轻提示「2D 转 3D 开启失败，已恢复 2D 播放」，绝不中断观影。
   - 进程级 `NativeMono2StereoRuntime` 复用单一 QNN/模型上下文，开关切换仅换绑 SBS Surface；解码计划与帧率策略对齐系统播放器（拒绝任一边 `> 4096` 或 `>= 16,777,216` 像素；`> 30 fps` 且短边 `> 1440` 缩至短边 `1440`，SBS 宽为两倍），Seek 时原子重置原生队列。
2. **HDR 与 PureVideo 空间光学效果无损叠加（`AiStereoProcessor.kt` · `Screen.kt` · `Cinema.kt`）**
   - HDR10 / HLG 在 `RGBA16F + SCRGB_LINEAR (0x3350)` 上保留扩展宽色域完成逐眼 PQ/HLG EOTF 与 BT.2390 MaxRGB（`156 nit` 标定）；Dolby Vision DM v4.0 走 `pow(sampled, 2.16) → BT.2020→extended sRGB linear` 的 `DV_RGBA16F / scRGB` 路径；SDR 走 `RGBA8`；反射桥接 `SpaceSurface` 静态 HDR 元数据。
   - 原生全宽 SBS 帧继续叠加逐眼裁切、premultiplied alpha 圆角 SDF 羽化、`24×14` 色场与屏后 PhotonGlow 柔光，完整保留纯黑影院分层与 `depthWrite=false` 约束。
3. **默认 `AMBIENT` 空间环绕声场与影院高清字幕升级（`player/VideoColorPolicy.kt` · `core/model/Models.kt` · `ui/Cinema.kt`）**
   - **默认 `AMBIENT` 影院环绕声场**：将默认自动音频路由（`AUTO`）与 `AMBIENT` 统一调整为优先使用 `AMBIENT` 空间环绕（依次回退 `OBJECT → CHANNEL → PLAIN_PCM`），消除 2.0 立体声在旧默认 `OBJECT` 模式下听感单薄或音量忽大忽小的问题，升级后立即生效。
   - **影院文本字幕高清默认排版与无感迁移**：默认字号由 `28 sp` 提升至 `34 sp`，默认亮度由偏灰 `70%` 提升至 `96%` 通透纯白，字重升级为 `SemiBold`（`0.25 sp` 字距、按字号自适应圆角描边 + 光学软阴影）；新增 `subtitleStyleVersion` 自动为未改过旧默认值的老用户平滑升级，严格保留用户自定义字幕参数。
4. **合规例外、16 KiB 工具链与技术文档（`LICENSE-EXCEPTION.md` · `docs/NATIVE_2D_TO_3D.md` · `scripts/*`）**
   - 在 `LICENSE-EXCEPTION.md` 补充 GPLv3 第 7 条关于 B3110 Mono2Stereo 运行期动态库链接例外条款（明确不含任何预训练模型资产）。
   - `testBuildType = "release"` + `testProguardFiles` 支持直接对正式 R8 包执行真机验证；`scripts/align_elf_16k.py` 幂等重排 `libmono2stereo_{jni,module}.so`；`verify_release.sh` 全量校验 160 项 Release 单测、v3 签名与全部 15 个 `.so` 的 16 KiB 对齐。
   - B3110 正式包实测：系统模型提取约 `71 ms`、原生管线初始化约 `408 ms`；Emby HDR10（`3443×1440 → SBS 6886×1440`，约 `60 fps`，`RGBA16F scRGB` + PhotonGlow）与本地 SDR（`RGBA8`，约 `59 fps`）均通过（HLG / Dolby Vision 路径已接入，待后续单独真机实播确认）。

---

## `v1.0.42` B 站自带外挂字幕（人工 CC / AI）+ 2D 零对焦共面景深 + 银幕上方浮空弹幕与清透字形升级

> 正式版 `v1.0.42` (`versionCode = 142`) · 字节数 `25,117,099` B（`23.95 MiB`） · SHA-256 `15a1e8a6a5a3aaed09785ffd9e2e2f6e473fe939e7b8cc13c1175ecc89785b0e` · JVM 单测 `157 / 157 PASS` · 补齐 B 站外挂字幕全链路，根修 2D 弹幕/字幕切换对焦疲劳，并首创无底框左右柔羽渐隐的「银幕上方」空间弹幕体验。

1. **B 站自带外挂字幕（人工 CC + AI 字幕，`core/source/bili/BiliSubtitles.kt` / `player/SubtitleCharset.kt` / `player/Media.kt` / `ui/Controls.kt`）**
   - 接入 `/x/player/wbi/v2` 拉取 `data.subtitle.subtitles`，人工中文 CC 默认开启、AI 字幕保持可选不强行开启；
   - `SubtitleTranscodingDataSource` 识别 B 站字幕直链并绕开分片媒体引擎，按需将 B 站 BCC JSON 透明转译为标准 WebVTT 供 Media3 渲染；
   - 非直播 B 站视频右侧设置抽屉开放「字幕」Tab，当前视频存在字幕轨时底栏同步提供字幕快捷入口。
2. **2D 弹幕 / 字幕默认 `0 dp` 贴合画面（消除双目微调焦疲劳）+ 独立「弹幕景深」（`core/model/Models.kt` / `ui/Cinema.kt` / `ui/DanmakuEngine.kt`）**
   - 移除原有硬编码 `+4 dp` 强制前浮，并将弹幕与 `3D 字幕前置景深`（仅 3D 播放生效）彻底解耦；
   - 2D 视频下字幕与弹幕默认均为 `0 dp`（与画面完全共面，零切换对焦跳变）；「弹幕」Tab 新增独立 **`弹幕景深`（`0–24 dp`，默认 `贴合画面`，支持一键归零）**，喜欢立体浮出感的用户可按需调大。
3. **「银幕上方」纯浮空空间弹幕与画内清透默认调优（`ui/OverlayLayout.kt` / `ui/DanmakuEngine.kt` / `ui/Cinema.kt` / `ui/Controls.kt`）**
   - 新增「弹幕位置：`银幕内` / `银幕上方`」，切至「银幕上方」后弹幕迁入银幕顶边正上方的透明不可触控独立 `Augment`，完全不遮挡视频画面；
   - 支持 **`上方行数`（`2–5 行` 有界封顶）**、**按实际视频高度等比字号与自底向上贴边排布**、**窄条内静止弹幕并入防碰撞滚动轨道（零重影）**、**左右 `9%` GPU `DstIn` 柔羽渐隐（消除文字被硬裁切）**，以及 **`上方倾角`（`0°–35°`，默认 `0°` 竖直共面）**；
   - 修复弹幕旧默认 `70%` 亮度发灰问题：默认亮度提升至 **`100%`**（滑块更名为「弹幕亮度」）、默认不透明度提升至 **`85%`**，并升级为原生 Medium 500（画内）/ SemiBold 600（上方）字重与清晰描边阴影；「弹幕」Tab 梳理为「弹幕显示 / 空间与布局 / 外观与速度」三段，全部参数接入 Tier 3 `GlobalCinemaPrefs` 全局持久化。

---

## `v1.0.41` 统一客户端标识与 7 条请求链路透传（`默认 / 兼容 / 自定义`）+ 原位编辑来源

> 正式版 `v1.0.41` (`versionCode = 141`) · 字节数 `25,100,715` B（`23.94 MiB`） · JVM 单测 `155 / 155 PASS` · 彻底消灭裸 `okhttp/4.12.0` 与硬编码旧版本号，为 Emby / Jellyfin 提供 per-来源三态客户端标识与原位编辑能力，并升级 PR 可共存测试包 CI。

1. **统一客户端标识解析与 7 条请求链路收口（`core/model/Models.kt` / `core/source/Http.kt` / `probe/AuthReader.java` / `player/Media.kt` / `player/AssSubtitleEngine.kt` / `player/MvcSource.kt` / `ui/Browse.kt` / `core/offline/OfflineDownloadManager.kt`）**
   - **默认诚实上报**：消灭全链路裸 `okhttp/4.12.0` 与硬编码 `Version="1.0.36"`，运行时自动读取应用版本（Debug 版剥离 `-debug` 后缀），默认规范发出 `User-Agent: PureVideo/<ver> (Android; PICO Space Pro)`；WebDAV 同样统一发出规范 `PureVideo/<ver>` UA，B 站独立通道零改动零干扰。
   - **统一 `mediaHeaders()` / `headersForUrl()` / `buildScopedSourceHttpClient()` 抽象**：同源携带完整鉴权与 `User-Agent`，跨源外链及 302 跳转（含 115/网盘 CDN）**仅剥离敏感凭据（`Cookie`/`Authorization`/`X-Emby-Token`/`X-Emby-Authorization`）并始终保留 `User-Agent`**；同步接入 REST API、ExoPlayer 与 302、Media3/libass 外挂字幕、封面图 `artClient`、详情主题曲、离线缓存与 `AuthReader`（覆盖起播 UDF 探测、3D/2D ISO 与 MKV 字体扫描）。
2. **per-来源「客户端标识」三态空间 UI 与「编辑当前来源」（`ui/Dialogs.kt` / `ui/Library.kt` / `core/source/Emby.kt`）**
   - Emby / Jellyfin 添加与编辑表单新增默认收起的 `客户端标识` 折叠项，提供 **`默认` / `兼容`（`Infuse` / `SenPlayer` / `VidHub` / `Yamby` / `Hills` 五枚单行预设芯片）/ `自定义`** 三段切换，支持 `兼容 → 自定义` 自动预填、`Client ↔ User-Agent` 缺失项自动对齐推导、ASCII/防 CRLF 与双引号清洗及实时预览。
   - 「设置」弹窗新增 **`编辑当前来源`** 入口，支持在不重新输入密码/API Key 的前提下原位修改地址、显示名与客户端标识，**严格复用原 `SourceInstance.id`（`DeviceId` 保持恒定）**，避免后台产生重复设备。

---

## `v1.0.40` B 站三期完整空间升级（99%+ 播放稳定性 / 6 频道与直播 / 全互动闭环）+ 4 项真机体验根修

> 正式版 `v1.0.40` (`versionCode = 140`) · 字节数 `25,084,331` B（`23.92 MiB`） · SHA-256 `9eda96a7687fefb0c24fcaf698dd4d241fe04300ba3092192631395a81bda3ca` · JVM 单测 `152 / 152 PASS` · 完整落地 B 站三期空间影院升级、3D 蓝光 ISO Seek 根修、立体空间爆发交互动效与真机高频体验痛点修复。

1. **B 站 Phase 1 — 播放成功率 99%+、PGC 番剧影视、多 CDN 热切与 Cookie 自动续期（`core/source/bili/*` / `player/Media.kt` / `ui/Cinema.kt`）**
   - **模块化拆分与架构解耦**：将 `Bili.kt` 拆分为 `BiliModels`、`BiliWbi`、`BiliAuth`、`BiliClient`、`BiliCdnSelector`、`BiliPlayUrl`、`BiliPgc`、`BiliFeed`、`BiliPersonal`、`BiliLive`、`BiliLiveDanmaku`、`BiliActions`、`BiliParsers` 独立子模块，为未来 v2 QuickJS 插件体系保持干净契约边界。
   - **PGC 番剧 / 电影 / 纪录片全链路**：统一识别 `ss:`、`ep:`、`av`、`BV`、`b23.tv` 与版权稿件 `redirect_url`，打通 `pgc/view/web/season` 与 `pgc/player/web/v2/playurl`（v1 自动回退），自动映射 `clip_info_list`（OP/ED 跳过胶囊）与 `episodeQueue`（左翼选集 / 连播），并支持无声视频与多段 `durl` 拼接及 UGC/PGC 统一 `web/heartbeat` 进度上报。
   - **多 CDN 选路与 `DataSource` 字节级无黑屏热切**：全量保留 `baseUrl + backupUrl` 并按国内 UPOS 优先 / PCDN 与 IP 直连降权打分排序；升级 `ResilientChunkedDataSource` 修复 HTTP 200 提前 EOF 并在 403/410/503/567/超时时在当前字节偏移热切备用节点；新增解码失败自动降级编码/音轨/画质状态机与人类可读错误码映射。
   - **风控自愈与 Web Cookie 自动续期**：补齐 `buvid3/4`、`b_nut`、`b_lsid`、`_uuid` 去重指纹、`dm_img_*` WBI 签名与 6 小时/跨日缓存、`-352`/`412` 自动自愈重试；扫码登录保存 `refresh_token`，实现 RSA-OAEP `CorrespondPath` 静默 Cookie 续期与原位覆写刷新。
2. **B 站 Phase 2 — 6 大空间频道、直播 HLS 与实时弹幕、空间个人中心、视频详情页与 5 分类搜索（`ui/BiliProfile.kt` / `ui/BiliDetail.kt` / `core/source/bili/BiliLive*.kt`）**
   - **6 大空间顶栏频道**：收敛为 `推荐`、`发现`（分区与影视/番剧索引）、`直播`（关注开播行 + 分区直播流）、`热门`（综合热门 / 排行榜 / 每周必看 / 入站必刷）、`动态`（顶部关注 UP 头像筛选条 + UGC/PGC 动态流）与 `我的`。
   - **直播 HLS 播放与 WebSocket 实时弹幕**：打通直播间拉流、清晰度热切、备用线路自动切换，以及 `BiliLiveDanmakuClient`（Brotli/Zlib 解压 + 心跳保活 + 90 Hz 银幕实时弹幕渲染）。
   - **空间个人中心、UP 主空间与 Apple TV 风格视频详情页**：新增「我的」聚合页（个人资料卡 + 刷新登录态 / 历史记录 / 收藏与订阅 / 稍后再看 / 追番 / 追剧 / 我的关注）、UP 主空间头卡与排序、`BiliUgcDetailView`（大气毛玻璃头图、UP 信息卡、分 P/合集、相关推荐、可点搜索标签、4 卡热评预览与完整楼中楼评论浮层）以及「综合 / 视频 / 番剧 / 影视 / UP 主」5 分类搜索。
3. **B 站 Phase 3 — 全链路 CSRF 互动闭环（`core/source/bili/BiliActions.kt` / `ui/BiliInteractions.kt` / `ui/BiliDetail.kt` / `ui/BiliProfile.kt` / `ui/BiliWings.kt` / `ui/Cinema.kt`）**
   - 独立收口全部互动查询与写接口（均携带 `csrf = bili_jct` 校验、未登录友好提示、乐观更新与失败自动回滚）：`archive/relation` 状态回显、点赞/取消赞、1/2 枚硬币空间选择器（可选同时点赞）、`ObsidianSheet` 多选收藏夹（自动计算 `add_media_ids`/`del_media_ids` diff）、一键三连（支持长按点赞或独立三连胶囊）、UP 主关注/取关（详情页与 UP 主空间顶卡同步接通）、PGC 番剧追番/取消追番，以及详情页完整评论浮层与播放器右翼评论区的评论单点点赞（含楼中楼子评论）。
   - **严格保持播放器主底栏纯净**：不向 `Controls.kt` 主控条添加任何互动图标，仅在播放器右翼「评论」面板顶部展示紧凑 4 键互动条（`>= 44 dp` 眼手热区）。
4. **B 站刷新 / Emby 媒体库刷新与排序后封面滞留与旧卡片串槽位根修（`ui/Browse.kt` / `ui/Library.kt` / `core/source/Bili.kt`）**
   - 根修 `Art()`、`BlurredHeroArt()`、`HeroArtTitle()`、`rememberHeroAtmosphereColor()` 及 Hero 背景全部 `produceState` 图像组件：在 `key`/`url` 变更入口立即同步重置为对应新图内存缓存（未命中或空 URL 立即清空并触发异步拉取），彻底杜绝旧槽位 `value != null` 跳过加载导致封面不更新。
   - 为片库网格、横向海报行、文件列表/网格、剧集分 P 行及过滤条统一注入位置无关的稳定条目 Key（`buildStableEntrySlotKeys()` / `buildStableEntryRowKey()` + 行内 `key(slotKey)`），刷新与排序后卡片封面、`SpatialHoverEffectGroup` 与点击闭包 100% 与最新 `Entry` 一致。
   - 新增单调并发序号守卫 `FrameRequestGate` 与抢占式 `setSort()`/`refresh()`：快速切换排序（最近添加 / 按名称 / 评分 / 名称 / 时间 / 大小）或刷新时自动取消在途旧请求与旧翻页任务，杜绝旧响应晚到回写，并在数据更新后自动平滑滚回顶部；B 站分区刷新同步递增 `display_id`。
5. **播放器右侧设置面板眼动高亮统一 + 根治「字幕」Tab 滑块吞噬纵向滚动（`ui/Design.kt` / `ui/Controls.kt` / `ui/BiliWings.kt`）**
   - 升级 `ObsidianOptionRow`（最小高度 `46.dp`，不论 `selected` 状态均具备 `135 ms` 统一银白玻璃亮底 + `1.dp` 描边）、`SettingToggleRow`（整行 `46.dp` 眼动高亮与点击切换）、`ObsidianSegmentedControl`、`ObsidianDrawerTab` 与 `GlassIconButton`，使右侧全部 Tab（银幕 / 字幕 / 音轨 / 弹幕 / 画质 / 章节 / 评论 / 诊断）空间眼动反馈完全一致且底部留白充裕。
   - 引入纯逻辑方向仲裁器 `SliderDragArbiter` 重构 `SpatialEyeSliderRail`：取消按下即消费事件，仅在单击点按（沿用按下坐标防 PICO 松手抖动）或明确横向拖拽（`|dx| > |dy|` 超 `touchSlop`）时消费指针；纵向滑动立即零延迟放行给父容器 `verticalScroll`，彻底解决「字幕」等含滑块面板滚不动或误触滑块问题。
6. **2D / 3D MVC 蓝光原盘 ISO 乐观 Seek 锚定防弹回（`player/PlaybackResilience.kt` / `ui/Cinema.kt` / `ui/DanmakuEngine.kt`）**
   - 新增纯逻辑状态机 `PendingSeekTracker` 接入 `Session.seek()`、`Session.seekChapter()`、ExoPlayer `onPositionDiscontinuity(DISCONTINUITY_REASON_SEEK)` + 65 ms 轮询及 3D MVC `onSnapshot` 回调。
   - 拖动/点击进度条、快捷键跳进或切章节后，进度条滑块、当前时间与剩余时间立即稳停在目标位置，拦截底层未落点前的旧 PTS/原点回弹；支持精准落点解锁、Discontinuity+READY 解锁、蓝光大 GOP 关键帧偏移推进/MVC 新帧渲染解锁、连拖覆盖与 `15s` 超时兜底。
7. **长 Seek 等待与缓冲状态克制胶囊 + 全协议实时网速测算（`player/PlaybackResilience.kt` / `ui/Design.kt` / `ui/Cinema.kt`）**
   - 新增基于进程累计接收流量（`TrafficStats.getUidRxBytes`）的滑动窗口采样器 `BandwidthMeterSampler`（天然覆盖 Emby / Jellyfin / SMB / WebDAV / B 站 / 3D MVC ISO 全部网络协议）与 `350 ms` 防闪去抖 `BufferingHudDebounceTracker`。
   - 瞬时 Seek 与本地秒开零闪烁；超过 `350 ms` 后在银幕中央平滑淡入纯黑通透烟熏毛玻璃状态胶囊（`CometSpinner` + `正在定位 · 18.4 MB/s` / `正在缓冲 · 640 KB/s`），本地/离线片源或零流量自动省略网速仅显示状态，首帧/目标帧落地后立即淡出。
8. **B 站真机播放失败根修、1:1 发现页重构与全端空间交互精修（`core/source/bili/*` / `ui/BiliDiscover.kt` / `ui/BiliDetail.kt` / `ui/Screen.kt` / `ui/Design.kt` / `ui/Browse.kt`）**
   - **根治 B 站起播失败/持续重连**：真机抓包定位 Media3 `HevcConfig.parseImpl:162` 在解析 B 站 SDR `hev1` 流（空 `vpsData.layerInfos`）时抛 `IndexOutOfBoundsException`。SDR 清晰度改为 `AVC > AV1 > HEVC` 优先（HDR10/DV 仍优先 10-bit HEVC/DV），`isContainerOrDecodeFallbackError()` 捕获 `UnexpectedLoaderException(IndexOutOfBoundsException / ParserException)` 自动降级切流；移除引发拒流的 `drm_tech_type=2` 与 `gaia_source=view-card`；拓宽 `isChunkFailoverEligible` 覆盖范围。
   - **1:1 空间发现页与 20/20 分区修复**：新增 `BiliDiscover.kt`（原生通透空间玻璃 + 20 枚手绘多色官方风格分区矢量图标）；将失效返回 `-404` 的 `dynamic/region` 全面迁移至 `ranking/v2` + `newlist` 双解析器；同步修复直播 `-352` 风控、PGC `user/status` 追番态合并与顶栏精简为 `B 站`。
   - **左右翼通用眼控死区根修（`MakeAugmentNonTouchable()`）**：实机 `WorldSpace` 日志定位屏后柔光 `Augment` 未设 `FLAG_NOT_TOUCHABLE`，导致 `~234 dp` 外溢透明窗口吞噬左翼右侧（`×`/正序倒序）与右翼最左侧 4 个 Tab 眼动射线。通过 `MakeAugmentNonTouchable()` 将屏后柔光与进度预览条彻底设为非触摸穿透，并将左右翼对称调优为 `±16°`、`z = 28 dp`、右翼扩宽至 `396 dp` 等宽平铺 Tab、左翼选集补齐 16:9 封面缩略图与正序/倒序切换。
   - **空间细节与退出零卡顿切换**：补齐片头跳过胶囊与 Emby 多版本卡片 hover 防裁切内边距、B 站详情页单行动作条与评论入口 hover 反馈、`ObsidianSheet` 深炭黑烟熏玻璃与无裁切 `zOffset` 顺序、Emby 响应式刷新骨架屏（消除多区重叠）与垂直居中缓冲光球；退出播放器返回主页改用 `waitingBrowseWindowSettle` + `snapshotFlow` 实时收敛单次挂载与 `150 ms` 渐显，彻底消除双次重建卡顿。
9. **3D 蓝光原盘 ISO Seek 根修与立体空间交互动效 + 音效（`SpaceMvcEngine` / `PureMvc.aar` / `SmbDataSource.kt` / `SpatialFeedback.kt` / `SpatialSoundEffects.kt`）**
   - **3D 蓝光 ISO 拖动进度条根修**：`BdavDemuxer` 补齐 `basePid + depPid` 双 PID SSIF 二分寻址（含时长比例首探、邻域容错与 `4.5 MiB` DEP 前置余量）及商用 Open-GOP `SPS (7)` / `recovery_point SEI (6)` 随机接入点识别 + 反卡死守卫，并新增 `SmbMvcBlockSource.cancelPrefetchOnSeek()` 保留热 LRU 仅断旧预读，彻底解决“网速够但加载不了”。
   - **立体空间交互动效与程序化音效**：Emby 详情页收藏、B 站赞/币/藏/追番/三连全面回归克制中性烟熏玻璃底（仅图标宝石色点缀），接入无裁切全画布 `zOffset` 悬浮 `Augment` 3D 爆发动画（双层光波 + 径向星芒 + 立体星尘 + 前弹图标 + 1/2 枚 `720°` 翻转鎏金硬币 + 三连错峰级联）与 48 kHz 程序化空间音效；详情页与播放器右翼评论栏互动状态通过 `Library.biliInteractionCache` 双向实时同步。
   - **B 站 TV/HD 扫码授权与 App 签名投币/三连根修（`BiliAuth.kt` / `BiliClient.kt` / `BiliActions.kt`）**：扫码登录升级为 `passport-tv-login/qrcode/auth_code` + `poll` 单次同时签发 `access_key` 与完整 Web Cookie（异常自动回退 Web 扫码），投币（`x/v2/view/coin/add`）、一键三连（`x/v2/view/like/triple`）与点赞（`x/v2/view/like`）优先走 `app.bilibili.com` + `AppSign` 签名通道，彻底解决 Web 接口 `-403 账号异常,操作失败` 导致投币与三连不生效问题（152/152 JVM 单测 PASS）。

---

## `v1.0.39` 蓝牙键盘 / 遥控器快捷键全支持 + B 站弹幕 90 Hz VSync 丝滑渲染引擎

> 正式版 `v1.0.39` (`versionCode = 139`) · 零 UI 布局变动、蓝牙键盘/遥控器全链路（含 PICO OS 6 `Augment`/`BasicSheet` 子窗口桥接）+ B 站弹幕 90 Hz VSync 锁相与离屏精灵缓存架构。

1. **统一纯逻辑快捷键引擎、子窗口桥接与输入焦点隔离（`ui/KeyboardShortcuts.kt` / `platform/LaunchActivity.kt`）**
   - 抽象平台无关的 `ShortcutKeyInput`、`mapPlayerShortcut()`、`mapBrowseShortcut()`、`KeyboardShortcutDispatcher` 与 `RepeatThrottleGate`，无 Android Framework 硬耦合，100% JVM 单元测试覆盖。
   - **PICO OS 6 实证多窗口桥接（`AttachKeyboardShortcutWindowBridge()`）**：针对 PICO Spatial SDK `6.3.4` 将 `Augment`（顶栏、底控、左右翼、浮层）与 `BasicSheet`（弹窗）挂载为独立 `DialogWindowProvider`（`ty=98`）子窗口从而接管窗口焦点的特性，在 `LaunchActivity.dispatchKeyEvent()` 基础上对所有交互式 `Augment` / `BasicSheet` 统一注入 `Window.Callback` 桥接，确保无论焦点落于主窗口还是任意空间浮层，物理按键均 100% 路由至 `KeyboardShortcutRegistry` 并配对消费 `ACTION_DOWN` / `ACTION_UP`。
   - **三层文本输入安全隔离**：Compose `Field()`（`Dialogs.kt`）多令牌焦点追踪 + 当前活动窗口 `currentFocus?.onCheckIsTextEditor()` + 弹窗/输入表单状态守卫；任意输入框获焦或打开搜索/登录/添加片源弹窗时，除 `Esc` 外一律放行所有输入键。
2. **播放器全套快捷键（`ui/Cinema.kt` / `ui/Controls.kt` — 同时兼容 2D ExoPlayer 与 3D MVC 双引擎）**
   - `Space` / `Enter` / `Numpad Enter` / `DPAD_CENTER` / 媒体播放键：播放与暂停（过滤长按重复，唤起控条并短显轻提示）。
   - `←` / `→` / 媒体快退快进键：默认单步 `±10s`，按住 `Shift` 为 `±30s`，复用现有 `Timeline` 聚合与 `ObsidianSkipCapsule` 提示，无缝兼容 2D 与 3D MVC 双引擎。
   - `↑` / `↓` 与 `M`：复用 `AudioManager.STREAM_MUSIC` 双向同步音量逐档调节与静音记忆恢复，短显轻量音量反馈。
   - `[` / `]`：按现有倍速档位表（`0.75×`–`2.0×`）微调播放倍速（遵守 3D MVC 固定 `1.0×` 策略）。
   - `P` / `N` 与媒体上一首/下一首键：剧集上下文下安全切换上一集/下一集，单部影片无操作。
   - `Esc`：逐层收起（异常提示 → 底部音量/倍速/空间场景浮层 → 右侧设置/评论抽屉 → 左侧选集/弹幕翼 → 锁定态 → 退出播放返回片库）。
3. **媒体库轻量快捷键（`ui/Browse.kt` / `ui/Dialogs.kt` / `ui/Design.kt` — 零海报卡片布局侵入）**
   - `↑` / `↓`（单次平滑滚动 `280 px`）与 `PageUp` / `PageDown`（平滑滚动约一屏），统一覆盖首页、分类库、详情页、SMB/WebDAV/本地文件页、B 站推荐流与离线缓存页。
   - `←` / `→`：首页切换 Hero 精选轮播上一部/下一部；详情页支持多季或多版本自然切换。
   - `[` / `]`：循环切换顶栏片库标签（自动兼容超 5 库收纳项）；`Enter` / `Space`：详情页或首页无弹窗时快速起播当前主影片/续看剧集。
   - `/` 或 `Ctrl+K` / `Meta+K` / `Ctrl+F` / `Meta+F`：一键唤出搜索浮层并自动聚焦输入框；`R` / `F5`：刷新当前片库或 B 站流；`Esc`：逐层关闭浮层/弹窗 → 从详情页/子目录返回上一层。
4. **B 站弹幕 90 Hz VSync 丝滑渲染引擎与重组隔断（`ui/DanmakuEngine.kt` / `ui/Cinema.kt` / `ui/BiliWings.kt`）**
   - **隔断 `Cinema()` 15 Hz 整树重组风暴**：将 `Cinema()` 顶层对 `a.time` 的直接读取（`biliDanmakuPlan`、`toastReady`、`skipSeg`）全部收敛至 `derivedStateOf`，消除每 65 ms 触发整棵播放器 UI 树重组。
   - **VSync `withFrameNanos` 锁相单调插值时钟（`DanmakuPlayheadClock`）**：独立 `BiliDanmakuOverlay` 仅在 Draw 阶段读取 `withFrameNanos` 时间戳，结合单调时钟平滑插值（暂停零 CPU 冻结、倍速同步乘算、Seek 或漂移 `>= 160 ms` 瞬时硬锁相、微小漂移柔和 PLL 修正），彻底消除原 ~15 Hz 阶梯跳帧。
   - **二分游标窗口 + 有状态不追尾分轨 + 并发上限（`DanmakuScheduler`）**：摒弃每帧 `O(N)` 全量扫描与无状态重排，采用入场追尾公式分配稳定轨道（滚动上限 `52` 条、顶/底居中各 `7` 条），杜绝半路闪现/重叠与高能刷屏爆帧。
   - **离屏 `Bitmap` 精灵缓存（`DanmakuSpriteCache`）**：`96` 条 `LruCache` 仅首次光栅化清晰黑色 `STROKE` 描边 + 主色填充文字，彻底移除每帧 `setShadowLayer` CPU 高斯模糊与 `measureText`，绘制阶段仅执行像素对齐 `drawBitmap` 并采用双帧延迟回收避免硬件绘制竞态。
   - **左翼折叠与 6 分钟跨片优化**：`BiliDanmakuStreamTab` 引入 `O(log N)` `computeDanmakuStreamWindowSignature()` 仅在活跃窗口索引变化时运行 `foldDanmakuStream`；6 分钟弹幕分片提前 `18s` 预拉 `seg + 1` 并合并保留上一分片末尾 `10s`，彻底消除跨分片满屏弹幕瞬间蒸发。

---

## `v1.0.38` 统一底控与诊断分辨率数据源 + 补齐宽幅精准分档

> 正式版 `v1.0.38` (`versionCode = 138`) · 字节数 `24,557,627` B（23.42 MiB） · SHA-256 `94039bbc05ac3bc8ba978612dbd9b2135e704b6a7fc173b34b729302f58f6119` · JVM 单测 `92 / 92 PASS`。

1. **分辨率单一真相来源（`player/VideoColorPolicy.kt` / `ui/Cinema.kt` / `ui/Controls.kt`）**
   - 新增纯 JVM `VideoResolutionTracker` 与 `resolveCanonicalVideoDimensions()`，严格分离容器/轨道原始片源分辨率（`sourceW × sourceH`）与硬件解码输出分辨率（`decodedW × decodedH`），切集、B 站切画质或播放器重建时统一 `reset()` 消除残留。
   - 底控栏徽章与右侧技术诊断面板彻底统一到同一数据源：当 B3110 `c2.dolby.decoder.hevc` 将 4K 杜比视界片源硬解输出为 `2560×1440` 时，底控徽章准确保持 **`4K`**，右侧「片源信息」经 `formatVideoSourceInfo()` 透明展示 **`3840 × 2160（解码输出 2560×1440）`**。
2. **宽幅精准分档微章（`formatVideoResolutionBadge()`）**
   - 补齐 `8K`（`>= 7600w / 4300h`）、`4K`（`>= 3400w / 2000h`）、`2K`（`>= 2400w / 1350h`）、`1080P`（`>= 1800w / 1000h`）、`720P`（`>= 1200w / 680h`）标准分档，全面兼容 `2.39:1` / `2.40:1` 去黑边编码片源（如 `3840×1600 → 4K`、`1920×800 → 1080P`、`1280×536 → 720P`）。

---

## `v1.0.37` 彻底根治自动去黑边频繁闪烁与窗口跳变（2D + 3D MVC 双引擎防抖锁死）+ 非 BT.2020 HDR 兜底

> 正式版 `v1.0.37` (`versionCode = 137`) · 同步更新 `SpaceMvcEngine` (`PureMvc.aar`)。

1. **2D 自动去黑边防抖锁死与重建继承（`player/Eyes.kt` / `ui/Screen.kt`）**
   - 离屏采样 FBO 升级至 **`36×144`**（`< 0.25 ms` GPU），按单调时钟 `~5.5 Hz`（`>= 180 ms`）扫描，与视频帧率解耦；支持 ~7% 抗噪点容差与左右侧翼黑边校验（容忍居中内嵌字幕落入黑边区）。
   - 新增标准影院画幅吸附 `snapDetectedBlackBars()`（`2.39:1` / `2.20:1` / `2.00:1` / `2.76:1` 与 `3:2` / `4:3` / `1:1`）及单调时钟 `BlackBarStabilizer`：首锁连续确认 **`2.2s`**，锁定真实电影黑边（`>= 7%`）后**禁止暗场加深裁切**，真 IMAX 双侧亮边持续 **`3.5s`** 才允许解锁，每次变更后强制 **`10.0s` 冷却期**；`Eyes` 重建时通过 `initialActive` 无缝继承当前裁切不跳回 16:9。
2. **3D MVC 自动去黑边零闪烁根修（`SpaceMvcEngine/native/src/mvc_engine.cpp` → `app/libs/PureMvc.aar`）**
   - 根修 `detectLetterboxYuv420()` 在暗场、不对称夜空/地面检测失败时必须返回 **`false`** 保持上一帧裁切（**严禁返回 `0.0f`**，根治频繁瞬时退回满屏闪烁）；同步落地抗噪点、侧翼字幕容错、`2.40:1 (0.128f)` / `2.20:1` / `2.00:1` 吸附、防暗场加深、`~3.0s`（18 样本）真 3D IMAX 解锁与 `220 帧 + 9,000 ms` 冷却期。
3. **非 BT.2020 PQ/HLG 原色直通兜底（`player/Eyes.kt` / `ui/Screen.kt`）**
   - 新增 `resolveHdrLinearPrimaryBt2020()`，当罕见 BT.709 原色 PQ/HLG 流进入 `RGBA16F + SCRGB_LINEAR` 管线且 `uBt2020 == 0` 时直通线性原色，避免错误套用 BT.2020→sRGB 矩阵导致色偏过饱和。

---

## `v1.0.36` B3110 真机 5 项实测问题根修（自动暂停 / Emby 主题曲 / 动画封面 / 全密度图标 / 杜比 HDR 开特效不发灰）

> 正式版 `v1.0.36` (`versionCode = 136`) · B3110 实机 5/5 逐项复验通过。

1. **杜比视界开启空间特效不发灰根修（`player/VideoColorPolicy.kt` / `player/Eyes.kt` / `player/ScreenRenderers.java` / `ui/Screen.kt`）**
   - B3110 真机实证 `/vendor/etc/dolby_vision.cfg` 下 `c2.dolby.decoder.hevc`（DM v4.0）在 `PASSTHROUGH`/`FILMIC` 输出 **`BT.2020 + POWER gamma 2.16`**（`cs = 6`，4K 硬解出 `2560×1440`），而在 `AUTO` 模式输出 `BT.709`（`cs = 1`，`3840×2160`）。
   - 当 DV 启用特效且 `decodedOutputBt2020 == true`（`shouldUseDolbyVisionScrgbLinear()`）时，协商 **`DV_RGBA16F + SCRGB_LINEAR (0x3350)`** 并通过 `pow(sampled, 2.16) → bt2020ToExtendedSrgbLinear()` 精准线性化（真机实测与零拷贝直出平均色差降至 **`~1.3/255`**）；8-bit 采样 FBO 走 `ShaderTransfer.DV_BT2020_SDR`。
2. **摘下头显自动暂停仅认真实佩戴信号（`player/HeadsetPresenceMonitor.kt`）**
   - 移除 `Lifecycle.Event.ON_STOP` 与 `SpatialContainerStateEvent.ON_UNSTAGED` 的自动暂停触发，彻底消除透视多窗口（`SHARED_SPACE`）下打开其他 App 误暂停问题（保留 `ON_STOP` 静默保存进度）；严格仅认 `Sensor.TYPE_PROXIMITY`（`450 ms` 防抖）与 `Intent.ACTION_SCREEN_OFF`。
3. **Emby 详情页主题背景音乐全兼容（`core/source/Emby.kt` / `core/source/Http.kt`）**
   - 请求 `ThemeMedia` 显式携带 `EnableThemeSongs=true&EnableThemeVideos=true` 并兼容 `ThemeVideosResult`；新增 `isEmbyFauxThemeEpisode()` 与 `extractEmbyThemeFromRawEpisodes()` 自动提取伪 `theme.strm` / `theme.mp3` 剧集播放并从可见剧集列表隐藏；跨主机 302 重定向强制剥离鉴权头。
4. **合并多目录动画库空白封面修复与 Android 16 解码（`core/source/Emby.kt` / `ui/Browse.kt`）**
   - 新增 `resolveEmbySeriesFallbackArtwork()` / `fillMissingSeriesArtwork()` 对空 `ImageTags` 剧集自动回退同源季/剧封面；全端封面解码升级为 Android 16 `ImageDecoder.decodeBitmap`（`ALLOCATOR_SOFTWARE` + `BitmapFactory` 兜底）。
5. **补齐 5 档多密度启动图标（`app/src/main/res/mipmap-*`）**
   - 补全 `mdpi` / `hdpi` / `xhdpi` / `xxhdpi` / `xxxhdpi` 全部 5 档 `ic_spatial_launcher.png`，原生覆盖 B3110 `320 dpi` 显示密度。

---

## `v1.0.35` 纯黑影院定向空间幕布动效（前→后包裹 / 后→前消散）

> 正式版 `v1.0.35` (`versionCode = 135`)。

1. **程序化 `-Z → +Z` 极轴球体与定向幕布扫幕（`ui/Ambient.kt`）**
   - 针对 PICO Spatial SDK 实证陷阱（`MeshResource.createSphere` 的 `v` 沿经度分布，`TextureResource.create(Bitmap)` 在 OpenGL 中上下翻转 `V`），改用程序化 `-Z → +Z` 极轴球体（`buildDirectionalCurtainSphereGeometry()` + `MeshResource.createWithMeshModel()`）配合 `PICO_BITMAP_TEXTURE_V_FLIPPED = true` 与 `4×256` 蓝噪声三角抖动幕布纹理。
   - 实现开启纯黑影院时暗幕从银幕后方（`-Z`）向脑后（`+Z`）柔和包裹（`760 ms`；由柔暗切入 `580 ms`），关闭时严格反向从脑后向前消散（`680 ms`；切至柔暗 `540 ms`）；稳态零闪切入外层 `12.2 m` `#000000` 封口球，退出闭环确保回到 `SpaceState.SHARED_SPACE`。

---

## `v1.0.34` 底部系统 CaptionBar 随控条显隐联动 + 修复窗口比例锁死空隙

> 正式版 `v1.0.34` (`versionCode = 134`)。

1. **系统底部 CaptionBar / App Icon 随播放控制条联动（`ui/OverlayLayout.kt` / `ui/Cinema.kt` / `ui/Browse.kt`）**
   - 新增纯 JVM `resolvePlayerCaptionBarVisible()` 与 `resolvePlayerCaptionBarTransitionDelayMs()`（闲置自动淡出带 `2,200 ms` 缓冲，点击隐藏 `0 ms`），同步切换 `CaptionBarType.Default` 与 `CaptionBarType.AutomaticHide`，实现播放控制条、浮层与系统底部窗口图标一致显隐。
2. **彻底修复窗口比例锁死留白空隙（`ui/OverlayLayout.kt` / `ui/Browse.kt`）**
   - 新增 `resolveWindowResizePlan()`、`hasWindowResizeConverged()` 与 `evaluatePlayerWindowAspectDrift()`，在所有切入播放、切换画幅或自动去黑边调整窗口尺寸时严格按 **`NonUniformResizable` → `resizeCurrentWindowContainer` → 收敛校验（`<= 16 dp`）→ `UniformResizable`** 串行执行，避免 PICO OS 6 按旧锁定比例钳位产生黑隙，同时保持 `bottomBarOffsetY = -vertInset + 14f` 贴边距离。

---

## `v1.0.33` 摘下头显自动暂停（Headset-Off Auto-Pause）与多路空间佩戴检测

> 正式版 `v1.0.33` (`versionCode = 133`) · 字节数 `24,486,295` B（23.35 MiB） · SHA-256 `3539a015ffe7dea9436c433dd16c4bf16e769b7ef0ce7cad697b45b6c7db2ba7` · JVM 单测 `87 / 87 PASS`。

1. **统一多路佩戴检测与防抖状态机（`player/HeadsetPresenceMonitor.kt` / `ui/Cinema.kt`）**
   - 经 `javap` 实查 PICO Spatial SDK `6.3.4` 全部 6 个 AAR，确认 SDK 无独立佩戴/距离传感器回调，但原生暴露 `LocalSpatialContainerStateOwner` → `SpatialContainerStateObserver`（`SpatialContainerStateEvent.ON_UNSTAGED` / `ON_STAGED`）；据此构建统一主线程串行 `HeadsetPresenceMonitor` 与纯 JVM 状态机 `HeadsetPresenceStateMachine`（`450 ms` 防抖），融合 4 路可靠信号：
     1. Android `Intent.ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON`（息屏硬信号，立即触发）；
     2. Android Activity `Lifecycle` `ON_STOP` / `ON_START` / `ON_RESUME`（退后台硬信号，立即触发；即使关闭开关也仍保留本地进度落盘）；
     3. Android `Sensor.TYPE_PROXIMITY`（存在时监听远离事件，带 `450 ms` 防误触防抖，要求先观测到 `NEAR` 再触发 `FAR` 以免疫无传感器或默认 `FAR` 模拟器误触）；
     4. PICO Spatial SDK `6.3.4` `SpatialContainerStateEvent.ON_UNSTAGED` / `ON_STAGED`（带 `450 ms` 防抖，避开 `ON_UNFOCUSED`/`ON_UNSIGHTED` 移目与浮层交互误暂停及纯黑 Stage 切换瞬态）。
2. **双引擎克制暂停行为（Media3 2D/3D + 3D MVC 原盘 `MvcPlaybackSession`）**
   - 仅当 `playing && !ended && error.isEmpty()` 时触发 `Session.pauseForHeadsetDoff()`：同步平滑暂停 `ExoPlayer` 与 `MvcPlaybackSession`（含音轨暂停）、持久化本地进度并立即上报 Emby/Jellyfin `/Progress` 与 B 站历史进度，同时唤出底部控制条；
   - 戴回头显仅重置检测锁存，**绝不自动续播爆音**；已手动暂停时不重复触发或打扰。
3. **全局开关、旧版 Gson 向后兼容与 JVM 单测（`Models.kt` / `Vault.kt` / `Library.kt` / `Dialogs.kt` / `CoreTest.kt`）**
   - `Prefs` 与 `GlobalCinemaPrefs` 新增 `autoPauseOnDoff: Boolean = true`，并提供 `parseGlobalCinemaPrefsJson()` 显式兜底缺失/空字段为 `true`，确保旧版升级用户绝不因 Gson 零初始化被误置为 `false`；
   - 「设置」弹窗新增「播放体验 → 摘下头显自动暂停（`取下头显或息屏时自动暂停播放`）」开关，实时生效并持久化；`CoreTest.kt` 新增 2 组核心单测覆盖默认值、旧版 JSON 兼容及防抖状态机全路径（总计 `87 / 87 PASS`）。

---

## `v1.0.32` 高铁/无网级离线缓存下载体系 + 系统通知栏实时进度/网速与点击直达详情

> 正式版 `v1.0.32` (`versionCode = 132`) · 字节数 `24,469,911` B（23.34 MiB） · SHA-256 `059cf758ab71239cb893e470f3be544393948894efa25d32e98f1e6567e0e024` · JVM 单测 `85 / 85 PASS`。

1. **离线存储与断点续传引擎（`core/offline/OfflineModels.kt` / `OfflinePolicy.kt` / `OfflineDownloadManager.kt`）**
   - 独立零权限目录 `getExternalFilesDir("offline")/<taskId>/` 落盘 `media.<ext>`（下载中 `.part` 完成原子 rename，3D 蓝光原盘保持 `.iso`）、本地 `poster.jpg`、全量同源外挂字幕 `subs/sub_<i>.<ext>`（ASS/SRT/VTT/SUP）及临时文件+原子替换 `index.json`（不落盘凭据）；
   - Emby / Jellyfin / WebDAV 走 HTTP `Range` 断点续传（严格区分 `206` 追加与 `200` 重头写，遇 `401/403/410` 302 过期直链自动刷新继续），SMB 复用 `Vault` 凭据走 `512 KiB` 分块续传；单任务串行下载防闪存抖动，`StatFs` 强制 `剩余字节 + 2 GiB` 空间门禁，EMA 平滑测速，删除任务彻底清理本地文件与 `.part`。
2. **Android 15 `dataSync` 前台服务 + 系统通知栏实时进度/网速与点击直达（`OfflineDownloadService.kt` / `LaunchActivity.kt` / `AndroidManifest.xml`）**
   - 声明 `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_DATA_SYNC` / `POST_NOTIFICATIONS`，首次下载优雅请求通知权限且拒绝绝不崩溃；低打扰通道 `purevideo_offline_downloads` 节流刷新（~850 ms / `>= 1%`），展示 `正在下载 · <片名>`、`% · MB/s · 已下 / 总大小`、原生进度条及 **暂停/继续、取消** 快捷操作；完成后推送 `purevideo_offline_done`；
   - `LaunchActivity`（`singleTop`）打通 `onCreate` + `onNewIntent` 通知深链（`EXTRA_OPEN_OFFLINE_DOWNLOADS` / `EXTRA_OFFLINE_TASK_ID`）→ `Library.openOfflineDownloads()`，点击通知不重开窗口直达内置「离线缓存」下载任务区。
3. **克制空间 UI 入口、内置零网络「离线缓存」源与本地秒播（`OfflineScreen.kt` / `Browse.kt` / `FileBrowser.kt` / `Dialogs.kt` / `Icons.kt` / `Library.kt` / `Media.kt` / `Disc.kt` / `AssSubtitleEngine.kt`）**
   - 电影详情页左下 `▶ 播放` 保持 100% 纯净，下载图标放在右上角「收藏」旁同款 `38 dp` 暗玻璃圆形按钮（带下载中微型进度环与已缓存对勾）；剧集详情页封面零新增角标，季切换行最右侧放置单色 `↓` 图标呼出中性烟熏毛玻璃「离线缓存 · 本季」浮层；SMB/WebDAV 列表行尾与网格底部日期行右下角放置低调单色 `↓` 微图标；
   - 顶栏左浮岛「切换来源」常驻手绘单色 `PVIcons.BrandOffline`「离线缓存」源（断网 0 ms 打开，含存储概览、下载任务区与已缓存影片区）；网络源断网报错且本地有缓存时展示主按钮「前往离线缓存（已缓存 N 部）」一键引流；在线点播已缓存影片优先本地零流量秒播，离线播放完整支持 HDR 直通 / 杜比视界 / 本地 `libpureass.so` 外挂字幕 / 本地 2D&3D MVC ISO 与离线剧集左翼选集连播。

### 本机模拟器全闭环验收矩阵（`PICO_Space_Pro_63` · `evidence/v1032/`）

| 序号 | 验收场景 | 高分辨率目视与实证结论 | 实拍截图 / 证据 |
| --- | --- | --- | --- |
| 01 | **电影详情页右上角克制下载位** | 左下 `▶ 读取原盘` 100% 纯净，右上角「收藏」左侧暗玻璃圆形 `↓` 图标与整体视觉融为一体 | [`01-movie-detail-download-orb.png`](../evidence/v1032/01-movie-detail-download-orb.png) |
| 02 | **剧集详情季行右侧下载入口与缓存浮层** | 剧集封面零角标，季行最右单色 `↓` 呼出「离线缓存 · 第 1 季」烟熏浮层，支持一键「缓存本季」与按集管理 | [`02-series-season-download.png`](../evidence/v1032/02-series-season-download.png) · [`02b-series-season-sheet.png`](../evidence/v1032/02b-series-season-sheet.png) |
| 03 | **下载进行中任务页 + `dumpsys notification --noredact`** | 实拍 `98% · 68.4 MB/s · 424.9 MB / 432.0 MB` 进度与操作栏；通知栏实证进度/网速/完成通知与 `am start` 深链复用直达 | [`03-downloading-tasks.png`](../evidence/v1032/03-downloading-tasks.png) · [`notification_dumpsys.txt`](../evidence/v1032/notification_dumpsys.txt) |
| 04 | **真断网离线缓存页与断网智能引流** | 关闭 `adb reverse` 与 `18096` 隧道后 Emby 报错弹「前往离线缓存（已缓存 1 部）」；离线页 0 ms 显示本地海报、`4K/DV/Atmos` 微章与字幕数 | [`04-offline-cache-disconnected.png`](../evidence/v1032/04-offline-cache-disconnected.png) · [`04b-offline-redirect-dialog.png`](../evidence/v1032/04b-offline-redirect-dialog.png) |
| 05 | **真断网零网络本地离线出画播放** | 无网络直出《日落》4K 杜比视界 + 5.1ch 空间化全景声，底控微章与进度正常推进 | [`05-offline-playback.png`](../evidence/v1032/05-offline-playback.png) |

---

## `v1.0.31` 全新 C1「双层空间光学棱镜」3D 空间图标与 Emby/Jellyfin `.strm` / 302 反代兼容加固

> 正式版 `v1.0.31` (`versionCode = 131`) · 字节数 `24,337,435` B（23.21 MiB） · SHA-256 `2fb92ae6f20046f590a1ad74329a02a413252e1656e81783668ccc05ea59037d` · JVM 单测 `80 / 80 PASS`。

1. **C1「双层空间光学棱镜（Dual-Layer Optical Prism）」PICO OS 6 3 层 3D 空间图标（`artwork/Icon.swift` / `app/src/main/res/`）**
   - 重写 `artwork/Icon.swift` 以纯数学 Display P3 CoreGraphics 矢量渲染（`1024×1024` 圆形满幅，按 `1024/720` 等比还原拍板方案），清理旧紫蓝 `artwork/Dusk.png` / `artwork/Glass.png` 并产出 3 层独立 PNG：`ObsidianBase.png`（深黑曜石哑光垂直渐变 `#2E323A → #17191E → #0B0C0F` + 顶部克制柔光 + 底部环境反光 + 外缘金属高光细倒角 + `102.4px` 同心内凹暗光学腔与 `2px` 8.5% 白内环）、`SmokedPrism.png`（微左偏烟熏光学玻璃棱镜，保留满精度 3D SDF 与 30% 白边）、`PlatinumPrism.png`（微右偏实心铂金雕塑棱镜 `#FFFFFF → #EEF1F6 → #C2C8D2` + 左上镜面高光 + 92% 锐利白边 + 立体浮起投影）；
   - 使用官方 `pico-cli project icon create` 生成 3 层 `icon_3d_layer_{0..2}.png`、3 层满精度 `icon_3d_sdf_{0..2}.png`、`drawables_3d.xml` 与 `mipmap-xxxhdpi/ic_spatial_launcher.png`，在 PICO OS 6 桌面与窗口底栏呈现高对比工业级空间立体质感。
2. **Emby / Jellyfin `.strm` 与第三方 302 反代（emby2alist 等）起播兼容加固（`Emby.kt` / `CoreTest.kt`）**
   - `Emby.play()` 对非 ISO 影片在解析 `MediaSources` 时补充一次 `runCatching` 容错 `GET /Items/{id}/PlaybackInfo?UserId=...` 查询（异常/超时静默回退原 `/Items/{id}`，ISO 零额外请求），通过 `selectPreferredEmbyMediaSource()` 按 `e.version` 优先匹配 `PlaybackInfo.MediaSources` 以获取第三方 302 反代返回的最新 `DirectStreamUrl`、`MediaSourceId` 与真实 `Container`；
   - 新增纯辅助函数 `normalizeEmbyStreamContainer()` 与 `buildEmbyStreamPath()`：非 ISO 走兜底流路径时，对单一合法视频容器后缀白名单（`mkv`/`mp4`/`m4v`/`mov`/`ts`/`m2ts`/`webm`/`avi`/`flv`/`mpg`/`mpeg`/`wmv`，显式排除空值/`strm`/`iso`/逗号复合串与非法字符）自动拼接 `/Videos/{id}/stream.{ext}`（保留 `Static=true&MediaSourceId=...`），ISO 路径逻辑 100% 保持 `/Items/{id}/Download` 不变；补充纯 JVM 单测 `v1031EmbyStrmPlaybackInfoAndStreamPath()`。

### 本机模拟器高分目视验收矩阵（`PICO_Space_Pro_63` · `evidence/v1031/`）

| 序号 | 验收场景 | 高分辨率目视结论 | 实拍截图 |
| --- | --- | --- | --- |
| 01 | **PICO OS 6 主屏 / 应用抽屉 · C1 3 层 3D 空间图标实拍** | 与系统图标 1:1 饱满对齐，黑曜石哑光底盘、金属倒角、内凹暗腔与左烟熏/右铂金双棱镜视差立体清晰，零伪影 | [`01-v1031-launcher-icon.png`](../evidence/v1031/01-v1031-launcher-icon.png) |
| 02 | **PureVideo 窗口打开 · 底部系统窗口栏 C1 新图标实拍** | 小尺寸窗口栏下清晰呈现黑曜石圆盘 + 双棱镜轮廓，与中性烟熏光学玻璃窗口风格高度统一 | [`02-v1031-window-icon.png`](../evidence/v1031/02-v1031-window-icon.png) |

---

## `v1.0.30` 首页 Hero 多片轮播、氛围色过渡、续看剩余时长与顶栏多库收纳升级清单（归档）

1. **首页 Hero 5 片精选轮播 + 同步氛围色平滑过渡（`Emby.kt` / `Models.kt` / `Browse.kt`）**
   - `selectHomeHeroEntries()` 综合续看、最近添加电影与全站最新内容，按「续看 + 横版 Backdrop + 透明 ClearLogo」优先级自动策展最多 5 部去重精选（剧集单集与母剧共享 `series:<id>` 去重键）；
   - 新增底部右下角烟熏毛玻璃轮播指示胶囊（`<` / 动态伸展指示点 / `>`），支持 `8.5s` 自动平滑轮播（手动切换延长至 `12.5s`，注视悬停、滚离首屏、打开弹窗/浮层或进入播放自动暂停），预加载下一帧 Backdrop 与 ClearLogo，切换时前景、延伸视差背景与下方氛围色场同步过渡；
   - 针对仅含竖版海报的片库新增 `shouldUsePortraitHeroLayout()` + 离线柔焦横版氛围底图兜底（`createBlurredHeroBackdrop()`），杜绝拉伸失真。
2. **「继续观看」卡片新增「剩余 XX 分钟」清晰副标题（`Browse.kt`）**
   - 新增 `formatRemainingWatchTime()`，在续看卡片标题下方以克制等宽数字风格呈现 `剩余 23 分钟`、`剩余 1 小时 15 分`、`剩余 2 小时`、`即将播完` 等剩余时长提示，保持海报封面零遮挡。
3. **顶栏超过 5 个媒体库自动收纳至「更多 ⌄」烟熏毛玻璃下拉浮层（`Browse.kt` / `Library.kt`）**
   - 新增 `partitionNavLibraryNodes()`：媒体库 `<= 5` 个时 100% 保持原样全部内联；`> 5` 个时前 4 个保留于顶栏内联，其余收纳至尾部 `更多 ⌄` 胶囊及其独立中性烟熏毛玻璃 `Augment` 下拉浮层（零顶栏位移）；
   - 选中收纳区媒体库（如「纪录片」）后自动关闭浮层、进入目标库并将顶栏尾部高亮切换为 `纪录片 ⌄`。

### 本机模拟器全量高分目视验收矩阵（`PICO_Space_Pro_63` · `evidence/v1030/`）

| 序号 | 验收场景 | 高分辨率目视结论 | 实拍截图 |
| --- | --- | --- | --- |
| 01 | **首页 Hero 轮播第 1 帧 + 指示点 + 续看「剩余 XX 分钟」** | 《八仙！》透明艺术 Logo + `[4K] [HDR10]` + 右下角 `[ < ━━ • • • • > ]` 指示胶囊与左侧按钮齐平；续看行清晰呈现 `剩余 23/49/47/53 分钟` 且海报零遮挡 | [`01-v1030-home-hero-frame1.png`](../evidence/v1030/01-v1030-home-hero-frame1.png) |
| 02 | **切至 Hero 第 2 帧 + 下方氛围色同步过渡** | 平滑切换至《F1：狂飙飞车》（`[DD VISION] [DD ATMOS]`），指示胶囊切至第 2 点，下方氛围色场由第 1 帧暖青色自然过渡为冷钢灰，零残影 | [`02-v1030-home-hero-frame2.png`](../evidence/v1030/02-v1030-home-hero-frame2.png) |
| 03 | **顶栏 >5 媒体库（8 视频库）·「更多 ⌄」烟熏毛玻璃下拉浮层** | 顶栏内联保留 `首页 / 电影 / 电视 / 动画 / 儿童 / 收藏` + `更多 ^` 高亮，下方中性炭黑毛玻璃浮层清晰收纳 `纪录片 / 演唱会 / BiliBili / 合集`（4 个），无续看态下《Free Solo》Hero 轮播正常 | [`03-v1030-topnav-overflow-popover.png`](../evidence/v1030/03-v1030-topnav-overflow-popover.png) |
| 04 | **选中收纳区媒体库（「纪录片」）· 顶栏尾部胶囊动态高亮** | 点击「纪录片」后浮层自动收起、加载 5 部纪录片海报墙，顶栏尾部胶囊自动更新为高亮态 `纪录片 ⌄` | [`04-v1030-topnav-overflow-selected.png`](../evidence/v1030/04-v1030-topnav-overflow-selected.png) |

---

## `v1.0.29` 品牌视觉体系、杜比激活提示与细节体验升级清单（归档）

> 历史正式版 `v1.0.29` (`versionCode = 129`) · 字节数 `24,489,939` B（23.36 MiB） · SHA-256 `a5b2d65dee55f8a29c1fde283f5222fd9af94ca3cdff21661fce592ac7fe4185` · JVM 单测 `77 / 77 PASS`。

1. **顶部导航与来源选择 · 全套定制单色品牌/协议图标（`Design.kt` / `Browse.kt` / `Dialogs.kt`）**
   - 手绘 4 枚高辨识度单色矢量图标并全端统一于顶栏左浮岛、「切换来源」与「添加来源」弹窗：**Emby** 经典菱形播放标（`BrandEmby`）、**Jellyfin** 嵌套三叶水母标（`BrandJellyfin`）、**哔哩哔哩** 双天线小电视标（`BrandBilibili`）、**WebDAV** 云盘标（`BrandWebDav`），配合 SMB NAS 服务器与本机目录图标，彻底告别通用占位符号。
2. **启播右上角「杜比视界 / 杜比全景声 / HDR / 3D」激活微标提示（`Design.kt` / `OverlayLayout.kt` / `Cinema.kt`）**
   - 借鉴高端影院电视与 Apple TV 体验：播放首帧画面呈现后，视频画布右上角优雅淡入克制半透明烟熏影院微标胶囊（如 `[DD VISION | DD ATMOS]`、`[DD VISION]`、`[HDR10+ | DD ATMOS]`、`[3D MVC | DD ATMOS]`），停留 `4.2 秒` 后自然淡出，复用与底控同源的高精对称双 D 矢量标，绝不遮挡字幕与正片主体。
3. **播放器左侧选集浮窗精雕 · 院内跨季切换 + `+26°` 视野收束（`Controls.kt` / `Cinema.kt` / `Emby.kt` / `Models.kt`）**
   - 收束左翼宽度至 `304dp` 并调优 `+26°` 内包倾角，大幅提升视野收束感；支持多季剧集（如《进击的巨人》Specials / 第 1–4 季）在播放页内直接切季、实时加载分季剧集列表并跨季无缝点播。
4. **电影详情页补齐「演职员」圆形头像行与「更多类似影片」推荐行（`Emby.kt` / `Browse.kt` / `Models.kt`）**
   - 保留首屏满窗电影 Hero、ClearLogo 与双行多版本差异选择卡，同时支持向下顺滑滚动浏览 **「演职员」** 圆形头像 + 角色名行与 **「更多类似影片」** 竖版海报推荐行，点击即可无缝直达相关影片详情。
5. **片头 / 片尾一键跳过微胶囊（`OverlayLayout.kt` / `Emby.kt` / `Cinema.kt`）**
   - 接入 Emby/Jellyfin 章节标记（`IntroStart` / `IntroEnd` / `CreditsStart` 及中英日文常见 OP/ED/片头/片尾章节名），进入片头或片尾区间时在画布右下角轻柔浮现「跳过片头」/「跳过片尾」毛玻璃胶囊，一键直达正片或下一集。
6. **搜索弹窗升级：持久化「最近搜索」历史 + 键盘回车直搜（`Library.kt` / `Dialogs.kt`）**
   - 搜索记录持久化保存至 `Vault`，弹窗内展示可一键点选的「最近搜索」标签与「清空」按钮，输入框支持 `ImeAction.Search` 回车直搜。
7. **文件类媒体源智能清洗展示名（`Browse.kt`）**
   - `formatDisplayFileName()` 智能把 `.` 与 `_` 转换为清晰空格、去除扩展名，同时完整保留 `5.1` / `7.1` / `2.0` 声道小数与 `H.264` / `H.265` 编码标识（如 `Blade.Runner.2049.2017.2160p.HDR10.TrueHD.7.1.mkv` → `Blade Runner 2049 2017 2160p HDR10 TrueHD 7.1`），让网格与列表可读性大幅提升。

### 本机模拟器全量高分目视验收矩阵（`PICO_Space_Pro_63` · `evidence/v1029/`）

| 序号 | 验收场景 | 高分辨率目视结论 | 实拍截图 |
| --- | --- | --- | --- |
| 01 | **顶栏 B 站小电视图标 +「添加来源」全套定制品牌图标** | 顶栏清晰呈现双天线 B 站小电视图标；弹窗完整呈现 Emby 菱形、Jellyfin 三叶水母、SMB、WebDAV 云盘、本机目录与 B 站 6 枚定制单色图标 | [`01-v1029-brand-icons-add-source.png`](../evidence/v1029/01-v1029-brand-icons-add-source.png) |
| 02 | **WebDAV 顶栏云盘图标 + 文件网格智能展示名** | 顶栏清晰呈现 WebDAV 云盘图标；长点号文件名智能排版且精准保留 `7.1` 与 `H.265`，格式/体积/日期微章井然有序 | [`02-v1029-files-smart-grid.png`](../evidence/v1029/02-v1029-files-smart-grid.png) |
| 03 | **Emby 顶栏菱形图标 + 持久化「最近搜索」历史弹窗** | 顶栏左浮岛呈现 Emby 菱形播放图标；搜索弹窗展示可一键回搜的 `进击的巨人`、`头号玩家` 历史胶囊与「清空」入口 | [`03-v1029-emby-brand-and-search-history.png`](../evidence/v1029/03-v1029-emby-brand-and-search-history.png) |
| 04 | **电影详情页向下滚动 · 演职员圆形头像 + 更多类似影片** | 《头号玩家》满窗多版本卡自然过渡至「演职员 12」圆形人物头像行与「更多类似影片 12」海报行，排版呼吸感拉满 | [`04-v1029-movie-detail-cast-similar.png`](../evidence/v1029/04-v1029-movie-detail-cast-similar.png) |
| 05 | **播放器左侧 `304dp +26°` 选集浮窗 · 院内多季切换** | 《进击的巨人》播放页左侧浮窗完整呈现 `Specials / 第 1–4 季` 切换条、连播开关与银白集数角标，零遮挡画面与底控 | [`05-v1029-left-wing-multi-season.png`](../evidence/v1029/05-v1029-left-wing-multi-season.png) |
| 06 | **启播右上角「杜比视界 + 杜比全景声」激活微标提示** | `【4K双杜比】孙燕姿《日落》MV` 实拍：画布右上角清晰浮现 `[DD VISION \| DD ATMOS]` 半透明烟熏影院微标，与底控微章完美呼应 | [`06-v1029-dolby-vision-atmos-toast.png`](../evidence/v1029/06-v1029-dolby-vision-atmos-toast.png) |

---

## `v1.0.28` 全面 UI / UX 精雕与空间交互升级（归档）

> 历史正式版 `v1.0.28` (`versionCode = 128`) · 字节数 `24,457,167` B · SHA-256 `5f2abf9af4736c7904cd41e40b4b4d391dc43b2386fa233e644890dea356c834` · JVM 单测 `76 / 76 PASS`。

1. **电影级极简银白微章与全新「空间场景」动态图标（`Design.kt` / `Controls.kt` / `Browse.kt`）**
   - 废除高饱和彩框，统一为 Apple TV+ / Infuse / VisionOS 风格纯银白微质感（高度 `18dp`、圆角 `4.5dp`、`0.75dp` 24% 白描边、6% 通透底色），全端复用至播放底控、首页 Hero、电影/剧集详情页与文件浏览器；
   - 重绘官方比例 **实心对称双 D 徽标（`PVIcons.DolbyDoubleD`）** 搭配精致字距 `VISION` / `ATMOS`；
   - 弃用旧版复杂线稿「空间场景」图标，改为随当前模式实时切换的 3 枚疏朗极简图标（**透视**：圆角取景框 + 中心点；**柔暗**：经典半明半暗圆；**纯黑影院**：实心新月 + 单星）。
2. **彻底根修「音量设置」眼动追踪与实时双向系统音量同步（`Cinema.kt` / `Controls.kt` / `Design.kt` / `OverlayLayout.kt`）**
   - **眼控根因修复**：移除底控 `Augment` 上方常驻 `40dp` 透明 `SpatialTimelinePreviewLane` 占位（改为仅在拖拽/点按进度条时按需挂载），将音量/倍速/场景弹层声明于底控之后、抬升至 `z = 44dp` 且位于底控上方 `12dp` 零重叠区；放宽音量弹层至 `348×58dp`、放大静音/`-`/`+` 为 `36–38dp` 独立按钮，并在 `SpatialEyeSliderRail` 为滑块白点补齐与主进度条一致的独立 `±24dp` 眼控注视放大吸附；
   - **系统音量实时双向同步**：支持 `getStreamMinVolume`..`getStreamMaxVolume`、`isStreamMute` 静音态判定、`setStreamVolume` 回读校验 + `adjustStreamVolume` 兜底，并在播放页常驻轻轮询（弹层展开 `250ms`、平时 `800ms`）；在模拟器实测确认 PICO OS 6 `AudioServiceExt` 对第三方 App 启用应用独立音量虚拟化（`volume_app_all["dev.njzy.purevideo_volume_music"]`, `0..15`），App 与系统音频混音步进 1:1 实时同步。
3. **播放设置严格隔离 2D 与 3D 配置（`Controls.kt`）**
   - 新增纯 JVM `resolveScreenSettingsVisibility()`：2D 视频「银幕」面板 100% 移除所有 3D 选项，仅在「诊断」Tab 最底部保留折叠救援行（`手动切换 3D 格式（仅无标签片源）`）；3D MVC 原盘与 SDR 3D 面板聚焦 3D 专属控制，严格隐藏无关 2D 项（如 3D MVC 下隐藏 HDR 色调映射、倍速、ASS 开关）。
4. **详情页多版本选择器彻底重做（`Models.kt` / `Emby.kt` / `Browse.kt`）**
   - 提取完整结构化 `VersionSpec`（含 `.strm` 文件名中 `2160p/x265/HDR/Atmos/3D/ISO` 补全识别），通过 `buildDistinctVersionLabels()` 自动提炼每个版本的主/副标签与差异高亮徽章（自动区分 4K 杜比视界 vs 3D MVC 原盘、同 4K 不同 Remux/码率/体积、导演剪辑版 vs 剧场版及超长公共前缀去重）；
   - 详情页替换为双行烟熏毛玻璃版本卡片（如《头号玩家》清晰呈现 `3D MVC 原盘 / 1080P · H.264 · Atmos` 与 `4K HDR10 / HEVC`），零截断、一眼区分。
5. **媒体库全面精修 + Emby 透明艺术 Logo & 主题音乐 + 左侧独立选集浮窗（`Emby.kt` / `Browse.kt` / `Controls.kt` / `Cinema.kt` / `Library.kt`）**
   - **Emby / Jellyfin 透明艺术 Logo（`ClearLogo`）与主题音乐（`ThemeMedia`）**：首页 Hero、电影与剧集详情页优先呈现官方透明艺术标题（《水行侠》《头号玩家》《进击的巨人》实拍惊艳），无 Logo 时平滑回退精排标题；支持详情页主题曲淡入循环播放与顶角暗玻璃静音按钮，离开或进入播放瞬间释放；
   - **剧集详情页全面重做**：取消主播放按钮下方的大白「第 1 季」药丸与重复「剧集」标题行（单季精简为单行 `第 1 季 · 共 N 集`，多季采用烟熏毛玻璃圆角分段胶囊 + 右侧集数），收紧详情 Hero 高度使首排剧集卡完整露在首屏，统一右上角「收藏」为暗玻璃底色，并将单集角标 `S03E01` 统一为纯银白暗底微章；
   - **播放器「左侧独立选集浮窗」（`SeriesEpisodeLeftWing`）**：Emby/Jellyfin 追剧时点击底控左侧「选集」在银幕左侧（`+22°` 内包烟熏毛玻璃，与右侧技术设置抽屉解耦）展开独立选集浮窗，支持自动定位当前集、16:9 缩略图、银白集数/时长角标、观看进度条与「播完自动连播下一集」开关。
6. **B 站无缝无限滚动 + 空间下拉刷新 / 换一换 + 文件类源「列表 / 网格」视图切换（`Browse.kt` / `Library.kt` / `Bili.kt` / `Design.kt`）**
   - **B 站自动分页**：基于 `layoutInfo` 提前 2 行自动无缝加载下一页，配备防抖、防重入与连续空页止损，告别手动点「加载更多」；
   - **B 站空间下拉刷新**：基于 `NestedScrollConnection` 实现零冲突顶边过滚下拉烟熏毛玻璃刷新球（推荐栏目带 `fresh_idx` + `last_showlist` 真实换一换），并保留一键眼控「换一换 / 刷新」按钮；
   - **文件类媒体源（SMB / WebDAV / 本机 SAF）列表/网格切换**：顶栏新增持久化「列表 / 网格」切换图标组，列表模式展示 2 行完整文件名、3D/格式银白微章、日期与体积；网格模式采用自适应空间卡片展示。

### 本机模拟器全量高分目视验收矩阵（`PICO_Space_Pro_63` · `evidence/v1028/`）

| 序号 | 验收场景 | 高分辨率目视结论 | 实拍截图 |
| --- | --- | --- | --- |
| 01 | **Emby 首页（Hero + 透明艺术 Logo + 银白微章）** | 《水行侠》官方透明艺术 Logo + `[BD ISO] [3D] [TrueHD 7.1] [DD ATMOS]` 银白微章 + 海报行层次克制高级 | [`01-v1028-emby-home.png`](../evidence/v1028/01-v1028-emby-home.png) |
| 02 | **真实多版本电影详情页（《头号玩家》）** | 官方艺术 Logo + 双行版本卡完整区分 `3D MVC 原盘 (1080P · H.264 · Atmos)` 与 `4K HDR10 (HEVC)`，零截断 | [`02-v1028-movie-detail-multiversion.png`](../evidence/v1028/02-v1028-movie-detail-multiversion.png) |
| 03 | **多季剧集详情页（《进击的巨人》4 季）** | 官方艺术 Logo + 新版烟熏毛玻璃多季分段胶囊 + 银白 `S03E01` 集数角标 + 首排剧集卡完整露在首屏 | [`03-v1028-series-detail.png`](../evidence/v1028/03-v1028-series-detail.png) |
| 04 | **播放页新版微章 + 极简空间场景图标与浮层** | `【4K双杜比】孙燕姿《日落》MV` 实拍：`[4K] [DD VISION] [DD ATMOS] [1.0×]` 纯白高精实心双 D + 新版极简透视/柔暗/纯黑图标清晰疏朗 | [`04-v1028-player-badges-and-scene-icon.png`](../evidence/v1028/04-v1028-player-badges-and-scene-icon.png) |
| 05 | **新版眼控音量弹层 + 系统音量双向同步实证** | 宽大 `348×58dp` 弹层零重叠悬浮于底控上方；UI 调节与 PICO OS 6 `AudioServiceExt` (`9→8→7→8`, `47%`) 1:1 实时同步 | [`05-v1028-volume-popover-synced.png`](../evidence/v1028/05-v1028-volume-popover-synced.png) |
| 06 | **2D 视频银幕设置面板（严格 0 处 3D 选项）** | 仅展示 HDR 色调映射、画幅比例、自动去黑边、光效与圆角，零 3D 杂项 | [`06-v1028-drawer-2d-no-3d.png`](../evidence/v1028/06-v1028-drawer-2d-no-3d.png) |
| 07 | **3D MVC 原盘银幕设置面板（《海王》）** | 聚焦 `3D 立体模式` / `交换左右眼` / `3D 视差舒适度` 与 `2.40:1` 零黑边控制，严格隐藏 2D HDR/倍速等无关项 | [`07-v1028-drawer-3d-focused.png`](../evidence/v1028/07-v1028-drawer-3d-focused.png) |
| 08 | **B 站推荐无缝无限滚动自动分页 + 换一换** | 滚动自动续载 11 条新视频且无手动「加载更多」按钮；点击「换一换」拉取 8/8 全新推荐 | [`08-v1028-bili-autoload-and-refresh.png`](../evidence/v1028/08-v1028-bili-autoload-and-refresh.png) |
| 09 | **文件类媒体源 · 列表模式（List）** | 顶栏列表/网格图标组 + 完整 2 行文件名 + `[3D] [ISO]`/`[MKV]` 银白微章 + 日期 + 体积 + 外挂字幕提示 | [`09-v1028-files-list-mode.png`](../evidence/v1028/09-v1028-files-list-mode.png) |
| 10 | **文件类媒体源 · 网格模式（Grid）** | 自适应 4 列空间毛玻璃卡片 + 居中目录/原盘/视频图标 + 左上格式微章 + 右下体积角标与日期 | [`10-v1028-files-grid-mode.png`](../evidence/v1028/10-v1028-files-grid-mode.png) |
| 11 | **追剧播放 · 左侧独立选集浮窗（《进击的巨人》）** | 左翼 `+22°` 烟熏毛玻璃独立选集窗，16:9 缩略图 + 银白 `S03E01` 角标 + 正在播放高亮 + 连播开关，零遮挡正片与底控 | [`11-v1028-left-episode-wing.png`](../evidence/v1028/11-v1028-left-episode-wing.png) |

---

## `v1.0.27` 播放器设置 3 层持久化策略彻底重构（归档）

> 历史正式版 `v1.0.27` (`versionCode = 127`) · 字节数 `24,391,635` B · SHA-256 `d90f4bb0b13cb66668e830b5a2da35128db6b2075adb43ae1f7ee9043cefb472` · JVM 单测 `71 / 71 PASS`。

彻底理顺播放器全部设置的生命周期边界，消除历史版本在 `global.cinema.prefs` 与单片 `t.key` JSON 中混存临时播放状态导致的跨片污染与迁移负担（`Models.kt` + `Vault.kt` + `Cinema.kt` + `Library.kt` + `Controls.kt`）：

1. **第一层 · 每次打开自动重置 / 自动识别（绝不落盘，旧 JSON 读取一律重置）**
   - `colorMap` → 恒定重置为 `DEFAULT_COLOR_MAP_PREF (2)`（`PASSTHROUGH` 原生直通）；
   - `autoCrop` / `mvcAutoCrop` → 恒定重置为 `1`（2D 关闭保 HDR 零拷贝）与 `0`（3D MVC 默认开启裁蓝光黑边）；
   - `aspect` → 恒定重置为 `0`（原始比例）；
   - `mode` / `swap` → 每次打开由 `detectStereoOnOpen(...)`（MPLS / SEI / MKV `StereoMode` / 文件名）自动识别，绝不持久化手动切换；
   - `stereoDisparity` → 恒定重置为 `0f`；
   - `delay` → 恒定重置为 `0f`；
   - `playSpeed` → 新开视频恒定重置为 `1.0f`；**唯一内存例外**：追剧自动连播或手动切上一集/下一集/选集抽屉切集经 `Library.pendingPlaySpeed` (`carrySpeed`) 在内存延续当前倍速，取消/退出回到片库重开任意视频即干净归 `1.0×`；
   - `native` → 历史废弃字段永久强制为 `false`。
2. **第二层 · 仅单片持久化（`PersistedVideoPrefs`，按 `t.key` 独立存储）**
   - 仅落盘 `pos`（播放进度）、`audio`（已选音轨）、`text`（已选字幕轨）三项；
   - `Vault.write()` 仅写入精简 `{pos, audio, text}` JSON，`Vault.read()` 反序列化时自动忽略旧版 `v1.0.26` `t.key` JSON 中的全部历史临时字段，零跨片污染。
3. **第三层 · 全局持久化（`GlobalCinemaPrefs` + 窗口尺寸，跨视频与重启持久）**
   - **窗口与银幕尺寸**：`screenWidthDp` / `browseWidthDp` / `browseHeightDp` 逻辑保持不变；
   - **空间氛围与银幕外观**：`pureBlack`、`pureBlackHideHands`、`envDim`、`envTint`、`feather`、`glowEnabled`、`glow`、`corner`；
   - **空间音频与连播习惯**：`spatial`、`autoPlayNext`；
   - **字幕外观样式**：`size`、`color`、`outline`、`bg`、`height`、`dim`、`depth`、`opacity`、`assRichRender`；
   - **B 站弹幕偏好**：`dmMode`、`dmScale`、`dmAlpha`、`speed`、`dmDim`、`biliArea` 及新增 `biliDm: Boolean?`（仅作用于 B 站源，Emby/Jellyfin/本地/SMB/WebDAV 恒定 `dm = false` 且编辑全局设置不覆盖 B 站弹幕偏好）；
   - `Vault.readGlobalCinemaPrefs()` 首次读取旧版 `global.cinema.prefs` 时自动剔除全部旧第一层键并回写干净 JSON，实现零迁移版本哨兵、零历史残留。
4. **控制面板文案校准（`Controls.kt`）**
   - HDR 临时切换、3D MVC 临时回退 2D、自动去黑边开关补充准确简短的「仅本次播放生效」提示；字幕「时间同步」滑块补齐一键「归零」快捷按钮。

---

## `v1.0.26` 3D MVC 蓝光原盘启播极速化 + 开关虚化/柔光 0 ms 瞬切根修（归档）

> 历史正式版 `v1.0.26` (`versionCode = 126`) · 字节数 `24,391,635` B · SHA-256 `b11a1667bd10d7b74fcdb3029ea83cf95f90bcd27c6edc05060e2c94f0eac32a` · JVM 单测 `72 / 72 PASS`。

针对真机反馈「**《海王》47.13 GiB 3D MVC 原盘启播慢，尤其开启柔光 / 虚化时更慢**」，全链路落地 4 项核心根修 + 1 项实测定位的 `AuthReader` 隐藏瓶颈修复：

1. **消除 47 GiB 原盘「双次冷扫盘」——预热句柄零拷贝移交（`core/model/Models.kt` + `player/Disc.kt` + `ui/Library.kt` + `player/MvcPipeline.kt` + `ui/Cinema.kt`）**
   - 新增线程安全的一次性移交注册表 `PrewarmedSlotRegistry` / `PrewarmedMvcRegistry`（带 60 秒自动守护线程过期清理、容量上限驱逐、取消标题选择/选 2D 标题/退出播放页立即 `release()` 零泄漏）；
   - `resolveDisc()` 改为以 `decoderThreads = 0`（自适应全核 NEON，与正式播放一致）打开 `MvcBlockSource` + `MvcDiscEngine.open()`，对包含 3D 立体标题的原盘保留已热好的 32 MiB UDF/MPLS/CLPI 缓存、302 直链缓存与原生 `MvcDiscEngine` 实例，通过 `PlaybackTarget.prewarmToken` 经 `Library.select()` 零拷贝移交至 `MvcPlaybackSession`；
   - `MvcPlaybackSession.runEngineLoop()` 原子 `take()` 接管后完全跳过二次建连与二次 `eng.open()` 扫盘（`reuse_hit=true`, `open_ms=0`, `selectTitle_ms=0–1 ms`），并输出完整分阶段 `PureMvcPerf` 计时日志。
2. **彻底根治「开关虚化 / 柔光导致 3D MVC 整条引擎强杀重建重扫盘」（`player/MvcPipeline.kt` + `ui/Cinema.kt` + `ui/Screen.kt`）**
   - **修复 A（热切 Surface + 引擎保活）**：新增纯 JVM 可测 `MvcSurfaceSwapController` 与线程安全 `MvcPlaybackSession.updateSurface(newSurface)`，在 `renderThread` 安全调用原生 `eng.setSurface()` 并在解绑期挂起渲染循环绝不报错；`Cinema.kt` 将 `useMvc` 统一升级为与 `ExoPlayer` 一致的 `hasInitialOutput` 保活机制（`resolvePlayerKeepAliveKey()`），换 Surface 绝不重建 3D MVC 引擎；
   - **修复 B（3D MVC 统一透明材质，0 重建瞬切）**：`Screen.kt` 新增 `shouldUseTransparentVideoMaterial()`，在 `isMvc3d == true` 时恒定使用 `VideoMaterial(BlendingMode.TRANSPARENT)` + `setDepthTest(true); setDepthWrite(false)`（`PureMvc` GLES3 着色器在 `uFeather == 0` 时输出 `alpha = 1.0`，开启虚化仅实时改 uniform，配合 `v1.0.25` 的 `distanceBias = -0.008f` 与屏后柔光 `Augment z = -36dp` 零深度空洞），开关虚化实现 **0 ms 瞬切、零重建、零黑屏**。
3. **消除启播期柔光 24 Hz 空转与静止帧重复高斯模糊（`ui/Ambient.kt` + `ui/Screen.kt`）**
   - 新增 `AmbientField.isEffectivelyBlack()`、`AmbientFieldSmoother.isSettledBlack()` 与 `PhotonGlowRenderGate`：启播首帧前色场全黑时 100% 跳过 `Dispatchers.Default` 双层 3-pass 高斯模糊与 `asImageBitmap()` 分配，释放全部多核 CPU 给 `edge264-mvc`；画面静止或未超阈值变化时同样零模糊、零分配、零无效 Compose 重组。
4. **实测新发现并根修：`AuthReader` 随机二分 Seek 探测 2 MiB + 12 MiB 预读风暴（`probe/AuthReader.java`）**
   - 通过 `PureMvcPerf` 日志在 47.13 GiB 《海王》续播启播实测中抓到隐藏瓶颈：`BdavDemuxer::findSsifSeekOffset()` 二分定位 SSIF 断点时会执行多轮 48 KiB / 192 KiB 随机跳转读取，旧版 `AuthReader` 对每次随机小读均拉取完整 `2 MiB` 且触发 `12 MiB` 异步预读，导致单次续播启播暴涨至 `115` 次 HTTP Range（~216 MiB）并拖慢首帧至 `2,478 ms`；
   - 修复为：随机小探测（`sequentialStreak == 0 && length <= 256 KiB`）使用紧凑 `256 KiB` 探测窗口且不触发后台预读，仅在顺序流或大媒体块（`>= 512 KiB`，如 `BdavDemuxer` 768 KiB 块）才启用全速 `2 MiB` 窗口 + `12 MiB` 异步预读——使续播启播 HTTP 请求数由 **`115 → 43–49`（-60%）**、`seek_ms` 由 **`879 → 576 ms`**、`firstFrame_ms` 由 **`2,478 → 380–413 ms`（提速 6.0×）**！
5. **3D MVC 独立默认去黑边（`mvcAutoCrop = 0`，不破坏 2D HDR 零拷贝 `P010`）（`Models.kt` + `Cinema.kt` + `Controls.kt`）**
   - 放大复核《海王》实拍发现：2.39:1 蓝光原盘硬编码上下各 `140 px (13.0%)` 黑边，在 2D 全局默认关闭去黑边下会吞掉「柔和虚化」`13.5%` 的上下羽化圆角带、导致画面上下沿出现硬直线；
   - 新增独立 `mvcAutoCrop`（默认 `0` 开启，老版本 JSON 反序列化自动兼容开启，支持 IMAX 变画幅自动回退），同时 2D HDR `autoCrop` 保持默认关闭以维持 100% 零拷贝 `P010` 直通；开启后《海王》自动稳定裁切至 `2.40 : 1` 零黑边，四边四角呈现真正圆润云雾羽化与四向局部柔光。

### 真实 47.13 GiB 《海王》3D MVC 蓝光原盘实测计时对比（`PICO_Space_Pro_63` + 只读测试 Emby）

| 测试项 | `v1.0.25`（优化前） | `v1.0.26`（优化后） | 提升幅度 |
| --- | --- | --- | --- |
| **原盘扫盘（`resolveDisc_ms`）** | `3,027–5,302 ms`（UI 端到端，且扫完直接销毁） | 引擎内核 **`151–243 ms`**（7–8 请求，预热保留 `prewarmed=true`） | **热缓存 100% 保留移交** |
| **选片后二次扫盘（`open_ms`）** | 每次冷重连重扫 47 GiB ISO | **`0 ms`**（`reuse_hit=true` · `selectTitle_ms=0–1 ms`） | **100% 消除双次冷扫盘** |
| **从头启播（`pos=0`）会话首帧** | `1,113 ms`（含二次冷扫） | **`279 ms`**（`setSurface=48 ms` · `firstFrame=230 ms` · 仅 15 HTTP 请求 · 命中 99%） | **提速 4.0×** |
| **柔光 + 柔和虚化开启 · 断点续播首帧** | `2,271 ms`（24 Hz 空转柔光抢核 + 二次冷扫） | 会话总耗时 **`1,037–1,059 ms`**（含断点 Seek `576–629 ms`；`firstFrame=380–413 ms` · `cacheHit=97–99%`） | **首帧大幅提速（AuthReader 修复后 `firstFrame` `2,478→380 ms`）** |
| **播放中切换 `柔和虚化 ↔ 虚化关闭`** | **`6,395 ms`**（销毁 `VideoMaterial` + 强杀重扫 47 GiB ISO + 冷 Seek 黑屏 6.4 秒） | **`0 ms`**（Logcat 实证 0 次 `VideoMaterial init`、0 次 `Configured Full-Width SBS` 重建、0 次 `AudioTrack` 重建） | **彻底根治 · 0 ms 瞬切无黑屏** |

### 本机模拟器高分目视验收矩阵（`PICO_Space_Pro_63` · `evidence/v1026/`）

| 场景 / 验证项 | 实测结论（`1920×1080` 高分辨率目视复核） | 实拍截图 |
| --- | --- | --- |
| **《海王》3D MVC · 柔和虚化 + 动态外沿柔光同开（`2.40:1` 零黑边）** | `11:40` 潜艇场景：自动稳定裁切至 `2.40 : 1` 零黑边，**四边四角全圆润云雾羽化**、上下左右四向青绿柔光自然外溢至客厅墙面，零硬直边、零 90° 空洞 | [`01-v1026-aquaman-3d-glow-and-soft-feather.png`](../evidence/v1026/01-v1026-aquaman-3d-glow-and-soft-feather.png) |
| **《海王》3D MVC · 切换为「虚化关闭 + 仅柔光」（`2.40:1` 零黑边）** | `12:18` 黑蝠鲼场景：Logcat 实证 **0 次引擎/材质重建（0 ms 瞬切）**；`2.40:1` 无黑边实心画面四角圆润贴合四向圆角 SDF 柔光，零透底零方角 | [`02-v1026-aquaman-3d-glow-only-zero-rebuild.png`](../evidence/v1026/02-v1026-aquaman-3d-glow-only-zero-rebuild.png) |
| **《海王》3D MVC · 切回柔和虚化 + 诊断面板验收** | `12:48` 潜艇走廊场景（再次 0 重建切回柔和虚化）：顶部亮灯处局部泛出青色柔光而暗部保持通透，PGS 字幕清晰；诊断实证 **`BD 3D MVC (SSIF)` · `24.0 fps · 渲染 1742 · 丢帧 0` · `AU 48/48 · 帧池 5/6` · `32.0/32 MiB · 命中 99%` · `缺眼 0 · POC 错配 0 · 错帧 0` · `解码 0.72 / 上传 0.30 / 渲染 1.17 ms` · `AMBIENT 5.1 已激活`** | [`03-v1026-aquaman-3d-diag.png`](../evidence/v1026/03-v1026-aquaman-3d-diag.png) |

---

## `v1.0.25` 根治「开启羽化 / 柔光变 90° 直角」深度排障与三管齐下根修（归档）

> 历史正式版 `v1.0.25` (`versionCode = 125`) · 字节数 `24,375,251` B · SHA-256 `c01796bebd98e1449fe940b1c99e0081764de6a0ba66b077345937eaf2dd6da2` · JVM 单测 `67 / 67 PASS`。

### 确凿根因实证（逐像素放大 `v1.0.24/final-04b` 四角 + `PICO_Space_Pro_63` 同场景复现 + SDK 6.3.4 实测日志）
1. **核心真凶：`VideoMaterial(BlendingMode.TRANSPARENT)` 默认开启 `depthWrite = true` + 渲染顺序倒挂，把屏后 `Augment` 柔光硬挖出 90° 矩形空洞！**
   - 放大 `evidence/v1024/final-04b-f1-dv-rgba16f-drawer.png` 四角实证：透过视频透明羽化角可以清晰看到 MacBook 浏览器图标与火影手办（证明 `DV_RGBA16F` 的直通 Alpha 羽化本身正在生效），但 **屏后 `Augment` 柔光在 `videoEntity` 的 90° 矩形边界处瞬间归零**；
   - 在 `PICO_Space_Pro_63` 上使用 `v1.0.24` 100% 复现完全一致的 90° 矩形空洞，并通过 SDK 6.3.4 运行时日志实锤：`VideoMaterial(BlendingMode.TRANSPARENT)` 默认 `defaultDepth=(test=true, write=true)`！
   - 同时，`videoEntity` 原挂载 `SortAsUIElementComponent(distanceBias = -0.1f)`（`-100 mm`），排序早于屏后柔光 `Augment`（`z = -24 dp ≈ -18 mm`），导致 `videoEntity` 先绘制并向深度缓冲写入整张矩形网格（含 `alpha = 0` 的透明四角！），后续绘制的屏后柔光 `Augment` 在整个矩形区域内深度测试失败被整片剔除；
2. **放大元凶：`Screen.kt:262` 在 `featherActive == true` 时将 `cornerRadiusMeter` 粗暴清零成 `0f`**，使上述深度空洞直接暴露为丑陋的 90° 尖直角；
3. **几何割裂：`Ambient.kt` 中 `PhotonGlowBitmapRenderer` 原按 90° 直角矩形（`dxOut/dyOut`）计算外溢距离**，导致即使仅开柔光（关羽化），视频圆角背后仍顶出方角光晕。

### 落地的三项根修
1. **透明视频禁写深度 + 严格前中后分层排序（`ui/Screen.kt`）**
   - 创建 `VideoMaterial(BlendingMode.TRANSPARENT)` 时显式调用 `material.setDepthTest(true); material.setDepthWrite(false)`（实测日志 `appliedDepth=(test=true, write=false)`）；
   - 将屏后柔光 `Augment` 置于 `z = -36dp`，将 `videoEntity` 调整为 `SortAsUIElementComponent(distanceBias = -0.008f)`、纯黑前遮罩 `vignetteEntity` 调整为 `z = +0.0015m, distanceBias = -0.004f`，确保渲染顺序严格为：**① 屏后 Photon 柔光 `Augment`（`-36dp`）→ ② 透明羽化视频（`-8mm`，`depthWrite=false`，直通 Alpha 平滑叠加于柔光之上，中心 100% 不漏光灰雾）→ ③ 纯黑前遮罩（`-4mm`）→ ④ 字幕与 2D 控条（`0mm`）**。
2. **永不将 3D 物理银幕圆角清零（`ui/Screen.kt`）**
   - 新增纯 JVM `computeVideoPanelCornerRadiusMeter()`：开启羽化时保留真实的物理圆角，按 `<= 0.92 * max(cornerNorm, featherNorm * 1.15) * heightMeter` 安全钳位——数学保证被网格圆角裁掉的像素 `evaluateRoundedFeatherAlpha == 0f`（零裁切任何半透明羽化边缘），同时银幕几何层永不暴露 90° 尖角；纯黑零拷贝前遮罩 `vignetteEntity` 亦同步采用同源 `cornerRadiusMeter`。
3. **屏后 Photon 柔光升级「圆角矩形 SDF」（`ui/Ambient.kt` + `ui/Screen.kt`）**
   - 新增纯 JVM `computePhotonGlowRoundedOutDist()` 并接入 `PhotonGlowBitmapRenderer.renderBitmap(..., aspect, cornerNorm, featherNorm)`：在高度归一化物理比例空间下使用与 `Eyes.kt` 同源的圆角矩形 SDF 计算外溢距离（羽化开启时同步扩展圆角半径 `max(cornerNorm, featherNorm * 1.15)`），让 90° 几何角天然位于圆角轮廓之外（`outDist > 0`），无论仅开柔光还是羽化+柔光同开，四边四角光晕均圆润贴合、无方角无台阶，且外围仍保留 14% 绝对零透明安全边距防矩形边。

### 本机模拟器已实拍确认项（`PICO_Space_Pro_63` · `evidence/v1025/`）与待 B3110 真机复核项

| 场景 / 验证项 | 验证平台与结果 | 实拍截图 |
| --- | --- | --- |
| **已确认 · 仅开柔和虚化（SDR / B 站）** | `PICO_Space_Pro_63` 实拍：保留物理圆角 `cornerRadiusM=0.0176m`，四边四角云雾般平滑羽化、零网格裁切、零暗边（确认直通 Alpha `vec4(rgb, alpha)` 混合精准） | [`01-v1025-feather-only.png`](../evidence/v1025/01-v1025-feather-only.png) |
| **已确认 · 柔和虚化 + 动态外沿柔光同开（SDR / B 站）** | `PICO_Space_Pro_63` 实拍：90° 矩形空洞 100% 根除！画面四角顺滑羽化融进暖橙/柔白流光，黑色赛车中心清晰无灰雾，字幕浮于顶层 | [`02-v1025-feather-and-glow.png`](../evidence/v1025/02-v1025-feather-and-glow.png) |
| **已确认 · 仅开动态外沿柔光（SDR / B 站）** | `PICO_Space_Pro_63` 实拍：视频圆角与屏后圆角 SDF 柔光自然贴合，四角圆润无方角无硬边 | [`03-v1025-glow-only.png`](../evidence/v1025/03-v1025-glow-only.png) |
| **已确认 · 纯黑影院羽化（SDR / B 站）** | `PICO_Space_Pro_63` 实拍：四边四角丝滑融入 `#000000` 纯黑，零直角漏边 | [`04-v1025-pureblack-feather.png`](../evidence/v1025/04-v1025-pureblack-feather.png) |
| **已确认 · 10-bit HDR10 纯黑零拷贝前遮罩羽化** | `PICO_Space_Pro_63` 实拍（本地 WebDAV 10-bit PQ BT.2020）：日志实证 `bypassEyes=true pureBlackVignette=true cornerR=0.0176 bias=-0.004`，品红/猩红/青蓝/翠绿四角顺滑融进纯黑零色带零漏角 | [`05-v1025-hdr10-pureblack-vignette.png`](../evidence/v1025/05-v1025-hdr10-pureblack-vignette.png) |
| **已确认 · 10-bit HDR10 柔和虚化 + 动态柔光同开** | `PICO_Space_Pro_63` 实拍：高饱和四角流光与圆润羽化无缝交融，100% 无 90° 空洞与硬边 | [`06-v1025-hdr10-feather-and-glow.png`](../evidence/v1025/06-v1025-hdr10-feather-and-glow.png) |
| **已确认 · 10-bit HDR10 仅开动态柔光（极限四角检验）** | `PICO_Space_Pro_63` 实拍：品红/猩红/青蓝/翠绿四角光晕严格沿圆角 SDF 弯曲贴合银幕圆角，零方角顶出 | [`07-v1025-hdr10-glow-only.png`](../evidence/v1025/07-v1025-hdr10-glow-only.png) |
| **待 B3110 重新上线后复核** | 1) B3110 真机《F1：狂飙飞车》`DV_RGBA16F` + `柔和虚化 + 动态外沿柔光` 同开复核（确认 `depthWrite=false` + `bias=-0.008f` + `Augment z=-36dp` 在 PICO OS 6.3.3 真机硬件 `RGBA16F` 上同样 0 矩形空洞、0 中心泛雾）；<br>2) B3110 真机《八仙！》`HDR_RGBA16F` 仅开柔光 / 羽化+柔光同开与《梦响年代》纯黑零拷贝 `P010` 回归抽检 | 待真机在线复核 |

---

## `v1.0.24` B3110 真机硬件攻关与落地升级（纯黑零拷贝 `P010` 前遮罩羽化 + 杜比视界 `RGBA16F` 保真 + `trimMarginRect` 零拷贝裁切 + 探针 A/B/C 实证）

1. **纯黑影院零拷贝 `P010` 前遮罩无损羽化（`ui/VignetteOverlay.kt` + `player/VideoColorPolicy.kt` + `ui/Screen.kt` + `ui/Controls.kt`）**
   - 当处于 **纯黑影院（`p.pureBlack`）+ HDR 原生直通（`PASSTHROUGH`）+ 开启边缘羽化（`p.feather > 0`）+ 未开启柔光/3D 换眼/自动去黑边** 时，`shouldUsePureBlackZeroCopyVignette()` 生效：主视频 `videoEntity` **继续 100% 旁路 `Eyes.kt` 保持零拷贝 `P010` + `BlendingMode.OPAQUE` 原味 HDR 直通**；
   - 在 `videoEntity` 前方 `+1.5 mm`（`TransformComponent(z = +0.0015f)`、`SortAsUIElementComponent(distanceBias = -0.05f)` 介于视频 `-0.1f` 与字幕/控条 `0f` 之间，**绝不挂载 `CollisionComponent`** 以免拦截眼控点击）叠加轻量 `ModelComponent` + `UnlitMaterial(BlendingMode.TRANSPARENT)`，贴图由 `generateVignetteOverlayPixels()` 生成：全图纯黑 `#000000`（直通与预乘 Alpha 完全等价）、中心画面 `alpha = 0`（零衰减）、四周沿与 `Eyes.kt` 一致的 C2 五次 Smootherstep + 圆角 SDF 渐变至 `alpha = 255`，并在过渡带施加独立双坐标 Interleaved Gradient Noise 蓝噪声三角 PDF 抖动（`[-0.5, +0.5]` LSB）根治 8-bit 暗部色带；
   - 银幕面板与诊断面板诚实显示 **「当前生效：零拷贝 P010 原生直通（纯黑无损羽化）」**。
2. **杜比视界走特效升级 `RGBA16F` 16-bit 浮点保真管线（`player/VideoColorPolicy.kt` + `player/Eyes.kt` + `ui/Screen.kt` + `ui/Controls.kt`）**
   - 当杜比视界（`isDolbyVision && codecToneMappedToSdr`，B3110 原生 `c2.dolby.decoder.hevc` DM v4.0 输出）因开启柔光或透视羽化进入 `Eyes.kt` 时，`shouldUseDolbyVisionFp16()` 自动协商 **GLES 3.0 `RGBA16F`（`EGL_NONE` 1:1 无损透传，`visual = 0x16 HAL_PIXEL_FORMAT_RGBA_FP16`）**，避免 10→8 bit 舍入损失；
   - 真机《F1：狂飙飞车》同帧实测对比零拷贝（`p0=7.1, p5=21.9, p50=51.3, p90=169.9`）：`RGBA16F + EGL_NONE` 实测 `p0=7.0, p5=21.8, p50=51.1, p90=168.9`（`MAE = 1.595/255`，优于 `SCRGB_LINEAR` 的 `2.350/255`），零偏色、零抬灰，面板显示 **「当前生效：杜比视界 16-bit 浮点保真管线（RGBA16F）」**。
3. **验证并正式接入 `VideoComponent.trimMarginRect(Rect)` 手动裁切 100% 零拷贝（`player/VideoColorPolicy.kt` + `ui/Screen.kt`）**
   - 真机 B3110 实测 PICO Spatial SDK 6.3.4 `VideoComponent.trimMarginRect(Rect)` 在 2D 模式下对 `P010` 硬件帧精准生效（《梦响年代》4K HDR10 切 `2.39 : 1` 调用 `trimMarginRect([0,277][3840,1883])`，日志 `bypassEyes=true zeroCopy=true`，画面比例精准无变形且保持 `零拷贝 P010 原生直通`）；
   - 新增纯 JVM `computeVideoTrimMarginRect(...)` 自动计算 2D 像素裁切矩形（3D SBS/OU 打包格式自动回退 `Eyes.kt` 逐眼 UV 裁切，重置时传入 `Rect(0, 0, 0, 0)`）。
4. **B3110 真机三项硬件探针实证结论（探针 A / B / C）**
   - **探针 A（`MeshResource.createWithMeshModel` 顶点色 Alpha 零拷贝羽化）— 证伪**：构造多圈 C2 五次 SDF 顶点 `Color4(1,1,1,alpha)` 网格挂载到默认 `VideoMaterial(BlendingMode.TRANSPARENT)` 零拷贝 `P010` 上，实拍呈 90° 硬直边（默认 `VideoMaterial` 忽略顶点 `colors`）。已清理实验代码，VST 透视羽化继续走 `Eyes.kt` `RGBA16F` 管线，纯黑影院走零拷贝前遮罩羽化；
   - **探针 B（`EGL_GL_COLORSPACE_BT2020_LINEAR_EXT (0x333F)` vs `SCRGB_LINEAR (0x3350)`）— 定量择优保留 `SCRGB_LINEAR (0x3350)`**：B3110 Adreno 840 与 `spruntime` 均接受 `0x333F` 且暗场保持 `p0 = 0.0` 零抬灰；但在《梦响年代》（暗场霓虹红绿金灯）与《八仙！》（高饱和蓝橙与高光珍珠）三帧逐像素对比零拷贝 `P010` 中，`SCRGB_LINEAR (0x3350)` 全帧及高饱和色域差异像素（`Δ >= 8`）的 MAE 均低于 `BT2020_LINEAR (0x333F)`（《梦响年代》`5.885 vs 6.153`、高饱和区 `18.53 vs 22.23`；《八仙！》`30.946 vs 31.133`、高饱和区 `48.87 vs 52.29`），择优保留 `SCRGB_LINEAR (0x3350)`；
   - **探针 C（`RAW_AND_BLURRED` + `VideoBlurConfig(32,32,3)` + `.bundle` `ShaderGraphMaterial`）— 工具链跑通但视觉择优保留 `v1.0.23` Photon 柔光**：验证本机 ``spatialbundle` (PICO Spatial Editor CLI)` 可离线合法编译官方 MaterialX `ND_videoreflectiontexture_color4`（`VideoMode=1 Blurred`）至 `.bundle`（< 1s），且 B3110 实测 `RAW_AND_BLURRED` 确实可在 `bypassEyes=true` 下跨 Augment 广播模糊纹理；但 PICO 底层 `mx_videoreflectiontexture.glsl` 的 `Blurred` 路径跳过 PQ/HLG EOTF、色调映射、暗场门控与宝石提亮，导致暗场灰雾、亮场平淡且屏后 `SpatialView` 排序遮罩主画面，观感远逊 `v1.0.23` 的屏后无裁切 2D `Augment` `PhotonGlowBitmapRenderer`。已移除实验 `.bundle`，保留 `v1.0.23` Photon 柔光（开启时无缝走 `RGBA16F` 浮点管线）。

**B3110 真机实证与最终验收矩阵（`evidence/v1024/`）**：

| 验收/探针项 | B3110 真机实证结论 | 实拍截图 |
| --- | --- | --- |
| **终版 · 《梦响年代》纯黑零拷贝前遮罩羽化** | 日志实证 `bypassEyes=true pureBlackVignette=true` + `z=+0.0015m bias=-0.05`；四边与四角丝滑融入 `#000000` 零色带、字幕浮于遮罩上方，面板诚实展示 `零拷贝 P010 原生直通（纯黑无损羽化）` | [`final-01-mengxiang-pureblack-vignette.png`](../evidence/v1024/final-01-mengxiang-pureblack-vignette.png) · [`final-01b-mengxiang-pureblack-drawer.png`](../evidence/v1024/final-01b-mengxiang-pureblack-drawer.png) |
| **终版 · 《梦响年代》`trimMarginRect` 2.39:1 零拷贝** | 实测 `trimMarginRect([0,277][3840,1883])` + `bypassEyes=true zeroCopy=true`，精准裁切 2.39:1 且保持 `零拷贝 P010 原生直通` | [`06-mengxiang-trimMarginRect-239.png`](../evidence/v1024/06-mengxiang-trimMarginRect-239.png) |
| **终版 · 《F1：狂飙飞车》杜比视界 `RGBA16F` 保真** | 协商 `DV_RGBA16F (cs=0x0, visual=0x16)`；同帧 `MAE=1.595` 优于 `SCRGB_LINEAR`（`2.350`）、`p0=7.0 vs 7.1` 零抬灰；羽化 + 柔光共存清晰自然，面板显示 `杜比视界 16-bit 浮点保真管线（RGBA16F）` | [`final-04b-f1-dv-rgba16f-drawer.png`](../evidence/v1024/final-04b-f1-dv-rgba16f-drawer.png) · [`12-f1-dv-zerocopy.png`](../evidence/v1024/12-f1-dv-zerocopy.png) · [`13-f1-dv-fp16-egl-none.png`](../evidence/v1024/13-f1-dv-fp16-egl-none.png) · [`14-f1-dv-fp16-scrgb.png`](../evidence/v1024/14-f1-dv-fp16-scrgb.png) |
| **终版回归 · 《八仙！》无裁切 Photon 柔光** | 屏后无裁切 `Augment` 泛出暖金流光，100% 无矩形硬边、不遮罩主画面，完美保持 `v1.0.23` 观感 | [`final-03-baxian-photon-glow-on.png`](../evidence/v1024/final-03-baxian-photon-glow-on.png) |
| **探针 A · 顶点色 Alpha（证伪存档）** | 默认 `VideoMaterial(TRANSPARENT)` 忽略 `MeshModel.colors`，四角呈 90° 硬直边 | [`02-probeA-vcolor-feather.png`](../evidence/v1024/02-probeA-vcolor-feather.png) |
| **探针 B · `BT2020_LINEAR (0x333F)` vs `SCRGB_LINEAR (0x3350)`** | 均支持 `p0=0.0` 零抬灰；三帧同帧逐像素对比零拷贝，`SCRGB_LINEAR (0x3350)` 饱和色域误差更低（`18.53 vs 22.23` / `48.87 vs 52.29`），择优保留 `0x3350` | [`01-mengxiang-zerocopy.png`](../evidence/v1024/01-mengxiang-zerocopy.png) · [`03-probeB-mengxiang-scrgb.png`](../evidence/v1024/03-probeB-mengxiang-scrgb.png) · [`04-probeB-mengxiang-bt2020.png`](../evidence/v1024/04-probeB-mengxiang-bt2020.png) · [`08-baxian-zerocopy.png`](../evidence/v1024/08-baxian-zerocopy.png) · [`09-probeB-baxian-scrgb.png`](../evidence/v1024/09-probeB-baxian-scrgb.png) · [`10-probeB-baxian-bt2020.png`](../evidence/v1024/10-probeB-baxian-bt2020.png) |
| **探针 C · `RAW_AND_BLURRED` + `.bundle` 柔光（实证存档）** | `spatialbundle` 成功编译 `.bundle` 且跨 Augment 广播跑通，但 `Blurred` 跳过 HDR EOTF/暗场门控导致暗场灰雾并排序遮罩画面，择优保留 `v1.0.23` Photon 柔光 | [`05-probeC-mengxiang-glow.png`](../evidence/v1024/05-probeC-mengxiang-glow.png) · [`11-probeC-baxian-glow.png`](../evidence/v1024/11-probeC-baxian-glow.png) |

---

## `v1.0.23` 真机体验驱动的 9 项全面升级（默认零拷贝 HDR + 屏后无裁切 Photon 流光 + 眼控交互重做 + 电影级微章）

1. **HDR 方案 A 收口 + 「自动去除视频黑边」默认关闭与滞回防抖根修（`Models.kt` + `Vault.kt` + `Eyes.kt` + `Controls.kt`）**
   - `Prefs.autoCrop` / `GlobalCinemaPrefs.autoCrop` 默认值切换为 `1`（关闭），新增一次性版本迁移 `autoCropDefaultVersion = 2`（旧数据 `autoCrop = 0` 自动迁移一次为关闭，此后手动开启严格保留），确保默认起播 100% 旁路 `Eyes.kt` 走真零拷贝 `P010` 硬件直通（《梦响年代》实机日志验证 `bypassEyes=true needsEyes=false`）；
   - 开启羽化 / 柔光 / 自动去黑边时无缝切入 `RGBA16F + SCRGB_LINEAR` 16-bit 浮点特效管线，银幕面板诚实展示 `零拷贝 P010 原生直通` vs `已启浮点特效管线（RGBA16F · 羽化/柔光共存）`；
   - 重写 `detectFrameBlackBarsFromRgba` 与纯 JVM 状态机 `BlackBarStabilizer`：提高中心画面有效亮度覆盖率门槛 + 验证上下/左右边界内侧真实亮像素对比度（排除黑底白字片头/暗夜天际线误判），需连续 18 帧一致才首次锁边并开启滞回锁定（暗场与轻微波动绝不抖动），仅在明确全画幅（IMAX 亮像素突破黑边区连续确认 10 帧）时平滑回退。
2. **银幕设置面板大瘦身与人性化 3D 折叠（`Models.kt` + `Vault.kt` + `Controls.kt`）**
   - 彻底移除历史遗留的 `SurfaceView 直出` 开关并在加载/持久化旧数据时强制规范化 `native = false`；移除与底控倍速弹窗重复的倍速大块区域；
   - 普通 2D 片源下「3D 立体模式」默认折叠为单行紧凑入口（`3D 立体模式 · 2D ⌄`），展开后使用直白中文命名（`2D` / `左右半宽` / `左右全宽` / `上下半高` / `上下全高`，告别 `HSBS/FSBS/HOU/FOU`），未切到 3D 时不展示「交换左右眼」与「3D 视差舒适度」；3D MVC 与自动识别的非 MVC 3D 片源默认展开完整立体控制。
3. **音量面板重做：对齐 Android `AudioManager.STREAM_MUSIC` + 眼控大热区交互轨（`Cinema.kt` + `Controls.kt` + `Design.kt`）**
   - ExoPlayer / MVC 内部恒定满增益 `1.0f`，音量直接读写 `AudioManager.STREAM_MUSIC`（并在 `Cinema()` 注册 `VOLUME_CHANGED_ACTION` 广播接收器实时同步；真机实测确认 PICO OS 6.3.3 `AudioServiceExt` 自动将第三方 App 的 `STREAM_MUSIC` 映射到独立空间窗口混音步进 `0..15` 并实时联动）；
   - 替换难选小 `Slider` 为自研 `44 dp` 高大热区 `SpatialEyeSliderRail` + 两侧 `静音 / - / + / 百分比` 眼控布局，支持注视点按直达任意音量与顺滑防回跳拖拽。
4. **进度条去过度分段 Hover，保留顺滑防抖交互（`SpatialTimeline.kt`）**
   - 移除 84 格逐段 `SpatialHoverEffectGroup` 刻度针与满天飞的分段悬浮黑牌；保留 `44 dp` 宽容眼控热区、整条轨道克制统一 Hover 提亮 + 白点放大反馈、白点 `±28 dp` 相对拖拽、单颗精致拖拽时间预览胶囊、点击直跳零回跳与控条注视保活淡出。
5. **倍速升级为悬浮毛玻璃一键选择弹窗（`Controls.kt`）**
   - Row 1 倍速胶囊点击展开互斥悬浮毛玻璃弹窗，横向一排一键直选 `0.75×` / `1.0×` / `1.25×` / `1.5×` / `2.0×`。
6. **「纯黑」移位并升级为可扩展「空间场景」图标按钮 + 场景浮层（`Models.kt` + `Design.kt` + `Controls.kt`）**
   - 移除 Row 1 `纯黑` 文字胶囊，在 Row 3 右侧新增自定义矢量 `空间场景` 图标按钮（`PVIcons.SpatialScene`）；点击展开由 `CINEMA_SCENE_CATALOG` 列表驱动的互斥毛玻璃场景浮层（`透视` / `柔暗` + 压暗轨 / `纯黑影院` + 显示手部同步开关），方便后续无缝扩展星空、巨幕厅等更多 3D 场景。
7. **电影级技术微章升级（`Design.kt` + `VideoColorPolicy.kt` + `Emby.kt` + `Controls.kt`）**
   - 底控 Row 1 右侧升级为统一 `19 dp` 高度的 Apple TV / Infuse 风格电影微章：`4K`/`1080P` 紧凑细框微章、自定义双 D 矢量图标香槟金 `DD Vision` 与 `DD Atmos` 微章、支持 Emby 透传识别的 `HDR Vivid` / `HDR10+` / `HDR10` / `HLG` 微章以及立体 `3D` / `3D MVC` 微章。
8. **彻底根治并重做 Photon 级无裁切「动态外沿柔光」（`Ambient.kt` + `OverlayLayout.kt` + `Screen.kt`）**
   - **真机硬件根因排查**：在 B3110 逐像素抓屏实证发现 PICO OS 6.3.3 的 `WindowContainer` 会将 `SpatialView` 内部的 3D `glowEntity` 硬裁切在窗口矩形内（导致外沿 100% 不可见，用户反馈“开不开没区别”）；
   - **根治方案**：改用独立屏后无裁切 `Augment`（`anchor = (0.5, 0.5)`, `z = -24dp`, `enableMaterialBackground = false`）承载 `PhotonGlowBitmapRenderer`（色度与能量加权 24×14 色场提取 + 宝石色调提亮 + 3-pass 宽扩散与 1-pass 紧贴内环双层光晕 + 外围 14% 绝对零透明安全边距防矩形边 + 5%–100% 宽动态范围强度与扩散半径联动），在不缩小视频、不移动控条的前提下呈现真实鲜活的 Photon 空间光晕。
9. **右侧设置面板全部滑块统一升级为眼控友好大热区轨道（`Design.kt`）**
   - `SettingSliderRow` 全面替换为 `38 dp` 大热区 `SpatialEyeSliderRail`（注视高亮 + 指哪点哪直达 + 防松手抖动顺滑拖拽），一次性惠及柔光强度、柔暗压暗强度、3D 视差舒适度及全部字幕/弹幕调节滑块。

**B3110 真机实拍目视验收矩阵（`evidence/v1023/`）**：

| 验收项 | 实机验证结论 | 实拍截图 |
| --- | --- | --- |
| **场景 1 · 《梦响年代》默认零拷贝** | 日志实证 `bypassEyes=true needsEyes=false`（纯 `P010` 直通），片头演职员表零比例抖动，`4K` + `HDR10` + `DD Atmos` 微章与去分段进度条干净精致 | [`01-mengxiang-zerocopy-hdr10.png`](../evidence/v1023/01-mengxiang-zerocopy-hdr10.png) |
| **场景 2 · 《F1：狂飙飞车》杜比微章** | `1080P` + 香槟金双 D `DD Vision` + `DD Atmos` 微章 + 新版底控对称布局与 `空间场景` 图标实拍清晰精致 | [`02-f1-dv-atmos-badges.png`](../evidence/v1023/02-f1-dv-atmos-badges.png) |
| **场景 3 · 倍速悬浮弹窗** | 点击 `1.0×` 弹出 5 档一键直选毛玻璃倍速浮层（互斥关闭其他浮层） | [`03-speed-popover.png`](../evidence/v1023/03-speed-popover.png) |
| **场景 4 · 空间场景浮层** | 点击 Row 3 `空间场景` 图标展开 `透视 / 柔暗 / 纯黑影院` 卡片浮层 | [`04-scene-popover.png`](../evidence/v1023/04-scene-popover.png) |
| **场景 5 · 眼控音量浮层** | `44 dp` 大热区交互轨 + `静音 / - / + / 百分比`；实测点击 `-` 立即联动 `AudioServiceExt`（`15 → 14 / 93%`） | [`05-volume-popover.png`](../evidence/v1023/05-volume-popover.png) |
| **场景 6 · 瘦身银幕面板 & 中文 3D** | 移除 `SurfaceView 直出` 与冗余倍速；2D 片源 3D 默认折叠为单行，展开呈现 `左右半宽/全宽 · 上下半高/全高`；`零拷贝 P010 原生直通` 提示清晰；所有滑块升级为眼控大热区轨 | [`06-screen-drawer-slim.png`](../evidence/v1023/06-screen-drawer-slim.png) · [`06b-screen-drawer-3d-chinese.png`](../evidence/v1023/06b-screen-drawer-3d-chinese.png) · [`07b-baxian-glow-on-drawer.png`](../evidence/v1023/07b-baxian-glow-on-drawer.png) |
| **场景 7 · 《八仙！》同帧 Photon 柔光强对比** | `00:07` 同帧对比：开启后屏后无裁切 `Augment` 在银幕四周泛出丝滑鲜活的粉紫珍珠光晕，100% 无矩形硬边、无灰雾，与关闭态差异一目了然 | [`07-baxian-photon-glow-on.png`](../evidence/v1023/07-baxian-photon-glow-on.png) · [`07-baxian-photon-glow-off.png`](../evidence/v1023/07-baxian-photon-glow-off.png) |

---

## `v1.0.22` 默认 HDR 原生直通 + B3110 真机 `RGBA16F` 线性 HDR 空间特效管线实证攻关

1. **所有 HDR 片源默认「原生直通」（`ColorMappingMode.PASSTHROUGH`）+ 一次性无损版本迁移（`Models.kt` + `Vault.kt` + `VideoColorPolicy.kt`）**
   - 将新装及既有安装的默认 HDR 模式统一切换为 `ColorMappingMode.PASSTHROUGH`（`prefValue = 2`），同步更新 `Prefs.colorMap`、`GlobalCinemaPrefs.colorMap` 及 `ColorMappingMode.fromPref()` 默认回退；
   - 新增 `COLOR_MAP_DEFAULT_VERSION = 2` 一次性迁移标记（数据类无参构造默认值设为 `0`，确保 Gson 反序列化旧版 `v1.0.21` 缺失该键的 JSON 时可靠触发迁移）：旧持久化 `colorMap = 0`（旧默认 `AUTO`）一次性迁移至 `PASSTHROUGH (2)` 并写回版本标记 `2`；用户显式选过的 `BT.2390 (1)` 及迁移后手动切回 `硬件映射 (0)` / `BT.2390 (1)` 均严格尊重并持久化；
   - 新增 `colorMapDefaultPassthroughAndOneTimeMigration` 单元测试覆盖全新默认、Gson 旧 JSON 迁移、显式 `BT.2390` 保留与迁移后回切 `AUTO` 持久化全链路。
2. **真机 B3110（Adreno 840）实证攻关：HDR 原生直通全面支持「边缘羽化 / 动态外沿柔光 / 自动去黑边」（`Eyes.kt` + `Screen.kt` + `Cinema.kt` + `Controls.kt`）**
   - **架构铁律（零特效零拷贝）**：未开启羽化 / 柔光 / 环境染色 / 自动去黑边 / 3D 换眼时，`shouldBypassEyesForHdrPassthrough()` 100% 旁路 `Eyes.kt`，MediaCodec `P010` + `HAL_DATASPACE_BT2020_PQ/HLG` 零拷贝直连 PICO `SurfaceRenderTexture`；
   - **真机实测排雷（确凿硬件结论）**：
     - 枚举 Adreno 840 全部 EGLConfig 确认暴露 4 个 `RGBA16F` 浮点配置（`id=73..76`, `rgba=(16,16,16,16)`, `EGL_COLOR_COMPONENT_TYPE_EXT = 0x3339` / `FLOAT = 0x333B`, `visual = 0x16 HAL_PIXEL_FORMAT_RGBA_FP16`）；
     - 实测 **`RGBA16F + EGL_GL_COLORSPACE_BT2020_PQ_EXT (0x3340)`** 与 **`RGB10_A2 + BT2020_PQ_EXT (0x3340)`** 在《梦响年代》同帧暗场均出现黑位抬灰（零拷贝 `p0=0.0, p5=0.8, p50=6.6` → 两者均抬至 `p0=2.5–3.4, p5=5.1–6.3, p50=22.1–24.7`），经 raw `samplerExternalOES` 逐像素建模查实：Adreno 采样 `P010` 精确无误，但 PICO `spruntime` 对 RGB 格式 `SurfaceRenderTexture` 的 `BT2020_PQ` 仅执行了 BT.2020 色域转换而未执行完整 ST.2084 PQ EOTF；
     - 进一步实测 **`RGBA16F + EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT (0x3350)`**（GLES 3.0 + `GL_OES_EGL_image_external_essl3`）：暗场与黑位瞬间与零拷贝完全对齐（`p0=0.0, p5=0.7`），同时在《八仙！》高光片头实拍发现 PICO `spruntime` 会硬裁切 `> 1.0` 线性高亮值；
   - **最终生产方案**：在 `RGBA16F + SCRGB_LINEAR (0x3350)` 片元着色器中用 IEEE-754 fp32 精确执行 ST.2084 PQ / HLG EOTF，标定至 B3110 原生 `156.0 nit` 参考白（`0..62.5 nit` 暗部与中间调 1:1 零损耗直出，`62.5..1000+ nit` 施加 ITU-R BT.2390-10 MaxRGB 柔肩高光滚降至 `1.0` 杜绝高光过曝），输出无裁切宽色域有符号 fp16 RGB + 16-bit 浮点线性光羽化 Alpha；32×90 采样 FBO 独立执行 PQ/HLG→BT.709 sRGB 色调映射，为 8-bit 24×14 动态柔光面板与四边黑边扫描提供准确色场；杜比视界 `c2.dolby.decoder.hevc`（B3110 原生 `/vendor/etc/dolby_vision.cfg` DM v4.0 输出 `ct=3` 校准 SDR）经 `!hdrColor.codecToneMappedToSdr` 保护，自动避免二次 PQ 解码。

**B3110 真机三片同帧逐像素实拍验收矩阵（`evidence/v1022/`）**：

| 片源与格式 | 纯零拷贝直通实测 | 开启「柔和羽化 + 动态外沿柔光」实测 | 实拍截图 |
| --- | --- | --- | --- |
| **《梦响年代》**（4K HDR10 暗场） | `p0=0.0 · p5=3.4 · p25=8.1 · p50=15.0 · p90=65.2` | `RGBA16F SCRGB_LINEAR`: `p0=0.0 · p5=3.7 · p25=8.4 · p50=15.8 · p90=66.7`（纯黑零抬灰，全暗调误差 `< 1/255`） | [`01-mengxiang-zerocopy-passthrough.png`](../evidence/v1022/01-mengxiang-zerocopy-passthrough.png) · [`02-mengxiang-rgba16f-feather-glow.png`](../evidence/v1022/02-mengxiang-rgba16f-feather-glow.png) |
| **《八仙！》龙标**（4K HDR Vivid） | 翡翠绿背景 `(18.6, 85.6, 32.1)` · 红框 `(206.5, 32.6, 31.4)` | `RGBA16F SCRGB_LINEAR`: 翡翠绿 `(18.6, 85.5, 32.3)`（Δ仅 `0.1/255`）· 正红金龙无过曝 · 16-bit 丝滑羽化与翡翠柔光 | [`03-baxian-dragon-zerocopy-passthrough.png`](../evidence/v1022/03-baxian-dragon-zerocopy-passthrough.png) · [`04-baxian-dragon-rgba16f-feather-glow.png`](../evidence/v1022/04-baxian-dragon-rgba16f-feather-glow.png) |
| **《F1：狂飙飞车》**（杜比视界 P8.1） | `c2.dolby.decoder.hevc` DM v4.0：`p0=4.0 · p5=8.0 · p50=29.6` | `c2.dolby.decoder.hevc` + 羽化柔光：`p0=4.0 · p5=8.0 · p50=29.6`（零偏色、零灰雾、零崩溃） | [`05-f1-dv-zerocopy-passthrough.png`](../evidence/v1022/05-f1-dv-zerocopy-passthrough.png) · [`06-f1-dv-effects-feather-glow.png`](../evidence/v1022/06-f1-dv-effects-feather-glow.png) |
| **对照实验存档**（`BT2020_PQ` 抬灰实证） | `RGB10_A2` 与 `RGBA16F` + `0x3340` 暗场抬灰对比 & `SCRGB_LINEAR` 根修前后对照 | — | [`exp02-mengxiang-zerocopy-sameframe.png`](../evidence/v1022/exp02-mengxiang-zerocopy-sameframe.png) · [`exp02-mengxiang-rgb10a2-opaque-sameframe.png`](../evidence/v1022/exp02-mengxiang-rgb10a2-opaque-sameframe.png) · [`exp03-mengxiang-rgba16f-feather-glow.png`](../evidence/v1022/exp03-mengxiang-rgba16f-feather-glow.png) · [`exp06-mengxiang-scrgb-linear-feather-glow.png`](../evidence/v1022/exp06-mengxiang-scrgb-linear-feather-glow.png) |

---

## `v1.0.21` B3110 实机实测驱动的 4 项核心根修（HDR 全链路 + 控条居中对称 + 倾角校正 + 纯黑单 Stage 零闪/解锁系统沉浸滑块）

1. **B3110 真机 HDR 全链路实测与根修（`LaunchActivity.kt` + `VideoColorPolicy.kt` + `ScreenRenderers.java` + `Eyes.kt` + `Screen.kt` + `Controls.kt`）**
   - **真机硬件实测根因**：在真实 B3110（Snapdragon XR2+ Gen 2，PICO OS 6.3.3，`supportedHdrTypes=[1,2,3]`，`persist.spruntime.enable_image_color_space_protocol=true`）逐像素实测 10-bit BT.2020 ST.2084 PQ 样片，确认两项核心问题：
     1. `原生直通` 此前因 `Screen.kt` 默认开启 `autoCrop` / `glow` 被强行拉入 8-bit SDR `Eyes.kt`（`EGL_RED_SIZE=8, EGL_NONE`），剥离了 `HAL_DATASPACE_BT2020_PQ` (`0x11c60000`) 与 10-bit `P010` (`0x7fa30c09`)，导致直通发灰无效；
     2. 高通 `c2.qti.hevc.decoder` 在 `KEY_COLOR_TRANSFER_REQUEST = COLOR_TRANSFER_SDR_VIDEO` 下使用固定保守的 1000→100 nit LUT（无论有无 `max-cll`/`master-display`），实测将 203-nit 标准白压暗至 `RGB(165,165,165)`（仅 38% 线性亮度）、120-nit 肤色压暗至 `RGB(110,68,34)`（亮度减半），而 B3110 的 `c2.dolby.decoder.hevc` 使用系统校准的 `/vendor/etc/dolby_vision.cfg`（DM v4.0, `Tmax=156, Tgamma=2.16`）。
   - **三管齐下根修**：
     - **`原生直通`（`PASSTHROUGH`）**：新增 `shouldBypassEyesForHdrPassthrough(...)`，在 HDR 直通下完全绕过 `Eyes.kt`（自动跳过 8-bit 羽化/柔光/自动裁切），零拷贝输出 10-bit `P010 + HAL_DATASPACE_BT2020_PQ/HLG/DV` 直连 PICO `SurfaceRenderTexture`；3D SBS/OU 需反眼时自动协商 B3110 10-bit `RGBA_1010102` + `EGL_GL_COLORSPACE_BT2020_PQ_EXT / HLG_EXT`；`LaunchActivity` 开启 `window.colorMode = ActivityInfo.COLOR_MODE_HDR`（回退 `WIDE_COLOR_GAMUT`）。
     - **`硬件映射`（`AUTO`）**：对高通 `c2.qti.*` HDR10/HLG 硬件 SDR 映射输出加入 `ShaderTransfer.HW_SDR_LIFT`（暗部锁定 OLED 纯黑 + MaxRGB 柔肩提亮，实测校准将 `White203: 165→223`、`WarmSkin: 110,68,34→173,110,58`、`CrimsonRed: 140→204`、`RichGold: 212→246` 零高光裁切）；杜比视界 `c2.dolby.decoder.hevc` 走原生 DM v4.0 不重复提亮；同时保障杜比视界 Profile 5（IPTPQc2）在任意非直通模式下均可硬件解码。
     - **`BT.2390`（`FILMIC`）**：保持经 OLED 样片校准的 GPU ITU-R BT.2390-10 MaxRGB 色调映射。
2. **底控播放区严格镜像对称对齐（`Models.kt` + `Design.kt` + `Cinema.kt` + `Controls.kt`）**
   - `PlaybackTarget` 补齐 `prevEpisode`，`Session` 补齐 `playPrevEpisode()`，`PVIcons` 新增镜像图标 `SkipPrevious`，`GlassIconButton` 支持 `enabled` 禁用态；
   - 剧集播放（`episodeQueue.size > 1`）恒定渲染左右对称 5 键 `[上一集 | -10s | 播放/暂停 | +10s | 下一集]`（首集禁用左键、末集禁用右键），电影渲染 `[ -10s | 播放/暂停 | +10s ]`，确保主播放键与 PICO 窗口底部缩放控件 100% 中轴对齐。
3. **底控面板空间倾角符号校正（`Controls.kt`）**
   - 将底控 `Augment` 的 `Rotation3D` 由 `degree = -7f`（下沿后退朝地、视觉内凹）修正为 **`degree = +7f`**（`axis = RotationAxis3D.X, pivot = (0.5, 0, 0)`），使控制面板下沿前倾朝向用户双眼，符合空间视觉工学。
4. **纯黑影院单 Stage 零闪屏 + 彻底根治退出后系统沉浸滑块锁死（`Main.kt` + `ui/Ambient.kt`）**
   - 经反编译 PICO SDK `6.3.4` `SpatialContainerManager.findAliveStage()` 查实：旧版双 Stage（`CinemaDimStage` + `CinemaPureBlackStage`）并发切换会导致 2 个 Stage 同时存活（`find stage onCreated > 1`），`navigator.closeStage()` 仅关闭其中 1 个，永久滞留 `FULL_SPACE` 锁死系统沉浸调节；
   - 重构为 **单 Stage（`CINEMA_DIM_STAGE_ID`, `StageStyle.Mixed`）双球面架构**：透明过渡球面（12.0m）负责 C2 五次 Smootherstep + Gamma 感知曲线平滑淡入淡出，到达 100% 纯黑后原地无缝启用 12.2m `BlendingMode.OPAQUE` `#000000` 零光封口球面，全程 **零 Stage 切换、零闪屏** 且保留实时手部开关；退出至透视或返回片库时经 `closeAllCinemaStagesAndVerifySharedSpace()` 闭环校验返回 **`SpaceState.SHARED_SPACE`**，系统沉浸滑块 100% 解锁。

---

## `v1.0.20` 全沉浸纯黑影院（`StageStyle.Full`）+ 影院级平滑幕布过渡 + 手部透视开关 + 窗口底标自动隐藏

1. **纯黑影院全沉浸空间与零闪烁双阶段幕布过渡（`Main.kt` + `ui/Ambient.kt` + `ui/Browse.kt` + `ui/Cinema.kt` + `ui/Screen.kt`）**
   - 注册独立 `CinemaPureBlackStage`（`StageStyle.Full`，`useSystemEnvironment=false`），彻底关闭真实透视（VST）并 100% 屏蔽系统「极简黑」环境自带光斑；
   - 将 Stage 编排器（`CinemaEnvironmentStageController`）提升至应用级 `HomePage()` 作用域（避免退出播放页销毁 `Cinema()` 时中断收尾）；切入纯黑时先通过 `CinemaDimStage`（`StageStyle.Mixed`）360° 穹顶以 C2 五次 Smootherstep + 人眼 Gamma 感知曲线（`1 - (1 - b)^1.85`）平滑柔暗至绝对 `#000000`（~560 ms），并在 `CinemaPureBlackStage` 首帧挂载 12m 不透明纯黑球面、保持过渡幕布锁定不提前清零，彻底消除 PICO `WorldSpace` 约 1 秒容器动画期间的回亮闪屏；退出纯黑或返回片库时反向柔和渐亮回显再平滑关闭 Stage；
   - 解耦 `Screen.kt` 环境取色循环，仅更新 `avgColor`，不再覆写过渡态幕布透明度。
2. **手部透视独立开关与跨视频持久化（`core/model/Models.kt` + `ui/Ambient.kt` + `ui/Controls.kt`）**
   - `Prefs` / `GlobalCinemaPrefs` 新增 `pureBlack` 与 `pureBlackHideHands`（默认 `false` 即默认保留手部，完全兼容旧版 Gson 反序列化零初始化），跨视频持久化；
   - 纯黑影院下通过 `LocalStageUpperLimbRenderModelManager.setUpperLimbRenderMode(Visible / Hidden)` 实现零重载、零闪烁实时开关真实手部透视。
3. **播放态窗口底标自动隐藏（`ui/Browse.kt`）**
   - 进入播放页调用 `paramsUpdater.setCaptionBarType(CaptionBarType.AutomaticHide)`（`captionBarStyle=1`），3 秒无悬停自动完全隐藏窗口底部小图标；退回片库立即恢复 `CaptionBarType.Default`（`captionBarHide=0`）。
4. **一键快捷入口与「空间沉浸环境」三段控制台（`ui/Controls.kt`）**
   - 保持底控栏 Row 3「左 3｜中｜右 3」严格对称，在 Row 1 倍速胶囊旁新增紧凑「纯黑」快捷胶囊，单次注视点击即可平滑切换纯黑影院；
   - 右侧「银幕」面板升级为「空间沉浸环境」（`透视 / 柔暗 / 纯黑影院` 三段切换，柔暗保留强度滑块与画面染色，纯黑影院展开「显示手部」开关），「诊断」面板同步展示当前 Stage 状态与手部/底标状态。

**PICO 6.3.1 模拟器实拍目视验收（`1920×1080`）**：
- [`evidence/v1020/01-v1020-passthrough-captionbar-autohide.png`](../evidence/v1020/01-v1020-passthrough-captionbar-autohide.png) — 播放页透视模式：窗口底部系统小图标已自动隐藏，底控 Row 1 新增紧凑「纯黑」胶囊
- [`evidence/v1020/02-v1020-curtain-mid-fade.png`](../evidence/v1020/02-v1020-curtain-mid-fade.png) — 切入纯黑影院中途（`+0.25 s`）：360° 空间平滑柔和渐暗
- [`evidence/v1020/03-v1020-pure-black-zero-flash-handoff.png`](../evidence/v1020/03-v1020-pure-black-zero-flash-handoff.png) — `StageStyle.Full` 衔接窗实拍：首帧绝对 `#000000` 纯黑零回亮闪屏
- [`evidence/v1020/04-v1020-pure-black-drawer-hand-toggle.png`](../evidence/v1020/04-v1020-pure-black-drawer-hand-toggle.png) — 纯黑影院右侧「银幕 → 空间沉浸环境」三段切换与「显示手部」独立开关
- [`evidence/v1020/05-v1020-pure-black-hands-hidden-diag.png`](../evidence/v1020/05-v1020-pure-black-hands-hidden-diag.png) — 实时关闭「显示手部」（`UpdateResult$Success`）后诊断面板实证：`纯黑影院 (Full · 手部隐藏) · 底标自动隐藏`
- [`evidence/v1020/06-v1020-dimmed-mixed-60.png`](../evidence/v1020/06-v1020-dimmed-mixed-60.png) — 切回「柔暗 60%」混合压暗模式实拍
- [`evidence/v1020/07-v1020-exited-passthrough.png`](../evidence/v1020/07-v1020-exited-passthrough.png) — 平滑退出纯黑影院恢复透视（`closeStage() -> NONE`）
- [`evidence/v1020/08-v1020-back-to-browse-restored.png`](../evidence/v1020/08-v1020-back-to-browse-restored.png) — 退出播放器返回详情页：满窗毛玻璃与窗口底标 `Default` 完整复原

---

## `v1.0.19` SMB 3.1.1 + OpenList WebDAV 端到端实测与全链路性能优化

1. **无锁 4 路并行 SMB 3.1.1 流水线 + 引用计数会话池（`core/source/Smb.kt` + `player/SmbDataSource.kt` + `player/MvcPipeline.kt`）**
   - 根修 `sharedSmbClient` 在多路并发（视频 + 外挂字幕 + MKV 字体扫描）关闭时互相撕毁底层 TCP 连接的竞态，改为带 20s 空闲保活的引用计数 `SmbSessionPool` 与失效自动重连；
   - `SmbDataSource` 升级为 **有序 4 路并行 SMB 3.1.1 预读流水线**（首块 `256 KiB` 零浪费快启 → 顺序播放自动拉升至 4 路并发 `1 MiB`），在局域网实测吞吐从无缓冲 `6–35 KB/s` 提升至峰值 **`34.55 MB/s`**，《冰海战记》1080p 起播从 63s 压至 **6.9s**；
   - `SmbMvcBlockSource` 升级为 **32 MiB (`64 × 512 KiB`) 多槽 LRU 去重缓存 + 4 线程无锁并行预取**（移除原 `ioLock` 串行争用），并完整接入 `MvcPipeline` 诊断面板实时网速与命中率：直连局域网 SMB 实播 47.13 GB《海王》3D 蓝光 MVC ISO 从 **7.5 fps / AU 2/48** 直接稳锁 **`24.0–24.1 fps · 丢帧 0 · AU 43/48 · 5.5–6.0 MB/s · 32.0/32 MiB 命中 80–82% · AMBIENT 5.1 空间音频`**；
   - 补齐 `proguard-rules.pro` 针对 SMBJ 的精简 BouncyCastle JCA 规则（`BouncyCastleProvider / AES / SHA256 / SHA512 / MD4`）。
2. **SMB / WebDAV / SAF 同目录外挂字幕 Frame-0 自动激活与 NAS 系统杂项过滤（`player/Media.kt` + `core/source/Files.kt`）**
   - `selectPrimarySidecarIndex` 与 `inferSubtitleLanguage` 为同目录外挂字幕自动识别主字幕（优先 `.default.` / 中文 `.ass`）并挂载 `SELECTION_FLAG_DEFAULT` 与语言标签，开播即自动唤醒 `libpureass.so` 原生排版；
   - `isHiddenSystemEntry` 在目录列表统一隐藏 `#recycle`、`@eaDir`、`$RECYCLE.BIN`、`System Volume Information`、`.DS_Store`、`._*` 等 NAS/系统杂项。
3. **OpenList WebDAV（115 CDN 302 跨源跳转）全场景实播通过**
   - 真实 OpenList WebDAV (`/dav/115Media/`) 通过跨源 302 剥离 Basic Auth 直连 `115cdn.net`，实测通过中文标点目录《八仙！ (2026)》、1080p《冰海战记》多次快进 + Frame-0 外挂 `.default.ass` 原生 `libass` 排版，以及 47.13 GB《海王》3D 蓝光 ISO 12.4 秒解析并直接出帧播放 `BD 3D MVC (SSIF)`。

**PICO 6.3.1 模拟器实拍目视验收（`1920×1080`）**：
- [`evidence/v1019/01-v1019-smb-clean-root.png`](../evidence/v1019/01-v1019-smb-clean-root.png) — SMB 3.1.1 NAS `media` 根目录（`#recycle` 已自动过滤）
- [`evidence/v1019/02-v1019-smb-vinland-auto-ass.png`](../evidence/v1019/02-v1019-smb-vinland-auto-ass.png) — SMB 3.1.1 NAS《冰海战记》流畅播至 `01:17` 且同目录 `.default.ass` Frame-0 自动激活 `libass 原生排版`
- [`evidence/v1019/03-v1019-smb-lan-aquaman-3d-diag.png`](../evidence/v1019/03-v1019-smb-lan-aquaman-3d-diag.png) — 直连局域网 SMB 3.1.1 实播 47.13 GB《海王》3D 蓝光 MVC ISO（诊断面板实测 `24.1 fps · 丢帧 0 · AU 43/48 · 5.5 MB/s · 32.0/32 MiB 命中 80% · AMBIENT 5.1`）
- [`evidence/v1019/04-v1019-webdav-clean-movie.png`](../evidence/v1019/04-v1019-webdav-clean-movie.png) — 真实 OpenList WebDAV `115Media/Movie/`（`@eaDir` 已过滤，含特殊标点《八仙！ (2026)》）
- [`evidence/v1019/05-v1019-webdav-vinland-auto-ass.png`](../evidence/v1019/05-v1019-webdav-vinland-auto-ass.png) — 真实 OpenList WebDAV 115 CDN 302 实播《冰海战记》（快进至 `02:50` + Frame-0 外挂 `.default.ass` 自动激活 `libass`）
- [`evidence/v1019/06-v1019-webdav-aquaman-3d.png`](../evidence/v1019/06-v1019-webdav-aquaman-3d.png) — 真实 OpenList WebDAV 115 CDN 302 实播 47.13 GB《海王》3D MVC 原盘正片

---

## `v1.0.18` 核心升级：精准零权限眼控进度条 + 原生 `libass` 特效字幕 + 倍速/连播/外挂字幕 + SMB 一级源 + SEI 3D 自动识别

1. **精准零权限眼控进度条与控条防误触（`ui/SpatialTimeline.kt` + `ui/Controls.kt` + `ui/Cinema.kt`）**
   - **分格零权限眼控预览**：每 `10 dp` 切分独立 `SpatialHoverEffectGroup(Trigger / Responder)`，外层 `Augment` 与内层单层毛玻璃共享同一 PICO 合成器平面，视线扫过进度条无需眼动权限即可 0 ms 在落点弹出刻度针与时间胶囊；
   - **彻底根治眼控发飘与松手跳偏**：热区增至 `44 dp`，统一两端 `12 dp` 轨道留白换算，分离「点哪格跳哪格（带 `touchSlop` 防手抖）」与「捏住白点（`±28 dp`）相对拖动」，且 **松手帧绝不读取抖动坐标**，稳定提交松手前最后有效进度；
   - **注视保活 + 隐藏即去碰撞**：空闲时若视线仍在底控栏上由系统合成器自动保持可见，视线移开 `2.2 s` 后平滑淡出并同步 `clipShape(..., IntSize.Zero)` 消除不可见按钮误触。
2. **追剧刚需：播放倍速 + 剧集自动连播 + Emby/Jellyfin 服务端外挂字幕（`Models.kt` + `Emby.kt` + `Library.kt` + `Cinema.kt` + `Controls.kt`）**
   - 新增 **播放倍速**（`0.75× / 1.0× / 1.25× / 1.5× / 2.0×`）：底控顶栏一键循环切换 + 右侧「银幕」面板分段选择，并在剧集切换时自动继承当前倍速；
   - 新增 **Emby / Jellyfin 剧集自动连播与播放器内「选集」抽屉**：自动拉取/复用本季剧集列表，支持底控快捷「下一集」、右侧「选集」跨集切换与播完 5 秒倒计时自动连播卡片（带「立即播放 / 取消」与开关持久化）；
   - 新增 **Emby / Jellyfin 服务端外挂字幕拉取**（`parseEmbyExternalSubtitles`），同时将 WebDAV / SAF / SMB 同目录外挂扩展至 `.srt / .vtt / .ass / .ssa`。
3. **原生 `libass` 特效字幕引擎 + 字幕编码自动转码 + PGS Seek 恢复（`cpp/pure_ass_jni.c` + `player/AssSubtitleEngine.kt` + `player/MkvFontScanner.kt` + `player/SubtitleCharset.kt` + `player/PgsCueCache.kt`）**
   - 从官方上游源码交叉编译 16 KiB 对齐的 `arm64-v8a` 静态版 `freetype 2.13.3 + fribidi 1.0.16 + harfbuzz 10.1.0 + libass 0.17.3`，链接为独立 `libpureass.so`（`c++_static`）；
   - 完整支持 **Emby/Jellyfin/SMB/WebDAV/SAF 外挂 `.ass/.ssa`** 与 **MKV 内嵌 `S_TEXT/ASS` 轨道**（`AssCapturingExtractorsFactory` 截流原始 `CodecPrivate` 与精确时间戳对话块 + `MkvFontScanner` 异步提取 MKV 内嵌 `.ttf/.otf/.ttc` 字体 + PICO `PICOSansSC-Regular.ttf` / `NotoSansCJK` 系统字体回退），字幕面板可随时切换原生排版/纯文本；
   - 新增 `SubtitleTranscodingDataSource` 自动识别并无损转码 **UTF-8 BOM / UTF-16 LE·BE / GB18030·GBK / Big5 / Shift_JIS / EUC-KR** 外挂字幕至 UTF-8；新增 `PgsCueCache` 在 Media3 拖进度落入已见 PGS 区间时即时恢复图形字幕。
4. **SMB v2/v3 一级 NAS 数据源 + H.264/HEVC SEI Frame Packing 3D 自动识别（`core/source/Smb.kt` + `player/SmbDataSource.kt` + `player/SeiStereoParser.kt` + `player/ScreenRenderers.java` + `ui/Dialogs.kt`）**
   - 接入 `smbj 0.14.0`，新增 `Kind.SMB` 一级来源（支持 IP/主机名、共享名、子目录、访客或 `域\用户` 加密保存、目录浏览与外挂字幕自动配对），内置 Media3 直连 `SmbDataSource` 与 2 MiB 滑窗随机读 `SmbMvcBlockSource`（支持 SMB 直播 3D 蓝光 MVC ISO，零本地代理端口）；
   - 在 `ScreenRenderers` 首个视频帧队列中轻量解析 H.264/HEVC SEI `payloadType = 45`（`frame_packing_arrangement`），直接从码流识别 SBS/OU 布局与左右眼序（仍坚持零持久化防永久反眼）。

**PICO 6.3.1 模拟器实拍目视验收（`1920×1080`）**：
- [`evidence/v1018/01-v1018-add-source-smb.png`](../evidence/v1018/01-v1018-add-source-smb.png) — 「添加来源」弹窗新增「连接 SMB 局域网共享」入口（自定义 NAS 双盘图标 + 0.5dp 细线分割）
- [`evidence/v1018/02-v1018-smb-form.png`](../evidence/v1018/02-v1018-smb-form.png) — SMB 局域网共享配置表单
- [`evidence/v1018/03-v1018-libass-gbk-timeline.png`](../evidence/v1018/03-v1018-libass-gbk-timeline.png) — Emby 外挂 GBK `.ass` 自动转 UTF-8 + `libpureass.so` 顶部 `\an8` 金色横幅与底部 `\an2` 双色高亮同步渲染 + 44dp 精准眼控进度条 + `1.0×` 倍速胶囊 + 下一集按钮
- [`evidence/v1018/04-v1018-speed-125x-subtitle-libass.png`](../evidence/v1018/04-v1018-speed-125x-subtitle-libass.png) — 一键切换 `1.25×` 倍速 + 右侧「字幕」面板显示 `当前状态：libass 原生排版 (外挂 ASS)`
- [`evidence/v1018/05-v1018-episodes-drawer.png`](../evidence/v1018/05-v1018-episodes-drawer.png) — 播放器右侧「选集」面板（本季剧集列表 + 自动连播开关）
- [`evidence/v1018/06-v1018-ep2-mkv-embedded-ass.png`](../evidence/v1018/06-v1018-ep2-mkv-embedded-ass.png) — 切至第 2 集 MKV：完整继承 `1.25×` 倍速 + MKV 内嵌 `S_TEXT/ASS` 原生 `libass` 顶部金色横幅与底部双色特效零前缀零告警渲染

---

## 早期版本演进总览（`v1.0.0` → `v1.0.25`）

| 版本 | 核心里程碑 |
| --- | --- |
| **v1.0.25** | **根治「开启羽化 / 柔光变 90° 直角」**：查实 PICO SDK 6.3.4 `VideoMaterial(BlendingMode.TRANSPARENT)` 默认 `depthWrite = true` 且 `distanceBias = -0.1f` 排序早于屏后柔光 `Augment`，在开启羽化与柔光时把屏后柔光硬挖出 90° 深度空洞；根修为透明视频显式 `setDepthWrite(false)` + 严格分层（`Augment z = -36dp` → `videoEntity bias = -0.008f` → `vignetteEntity bias = -0.004f` → 字幕 `0f`）、`computeVideoPanelCornerRadiusMeter()` 永不再把物理银幕圆角清零（同步纯黑前遮罩圆角），并将 `PhotonGlowBitmapRenderer` 升级为与羽化同源的圆角矩形 SDF（`computePhotonGlowRoundedOutDist()`）；67/67 单测 PASS，`PICO_Space_Pro_63` 7 组高分实拍验收通过 |
| **v1.0.24** | **B3110 真机硬件攻关与零拷贝扩展**：纯黑影院 HDR 羽化改由前方 `+1.5 mm` 无碰撞蓝噪声抖动 `#000000` SDF 前遮罩实现（主画面保持 100% 零拷贝 `P010` 直通）；2D 手动画幅裁切接入 `VideoComponent.trimMarginRect(Rect)` 实现 100% 零拷贝裁切；杜比视界进入 `Eyes.kt` 升级 `RGBA16F`（`EGL_NONE` 1:1 透传，避免 10→8 bit 舍入损失）；完成探针 A（默认 `VideoMaterial` 忽略顶点 Alpha）、探针 B（`BT2020_LINEAR 0x333F` vs `SCRGB_LINEAR 0x3350` 实测择优保留 `0x3350`）与探针 C（`spatialbundle` + `RAW_AND_BLURRED` 跑通但观感择优保留 `v1.0.23` 屏后 `Augment` Photon 柔光）实证 |
| **v1.0.23** | **体验驱动 9 项升级**：默认关闭自动去黑边保障起播 100% 零拷贝 `P010` + 滞回防抖 `BlackBarStabilizer`；屏后无裁切 `Augment` 承载 `PhotonGlowBitmapRenderer` 彻底根治 `WindowContainer` 裁切柔光；银幕面板瘦身 + 中文 3D 折叠；系统 `STREAM_MUSIC` 眼控大热区音量/参数滑轨 + 倍速/空间场景互斥悬浮浮层 + 电影级 `4K`/`DD Vision`/`DD Atmos`/`HDR Vivid` 微章 |
| **v1.0.22** | **默认 HDR 原生直通 + `RGBA16F` 线性 HDR 空间特效管线（B3110 真机实证突破）**：默认 HDR 色彩模式切为 `ColorMappingMode.PASSTHROUGH (2)` 并为旧版 `v1.0.21` 持久化 `colorMap = 0` 增加一次性迁移标记；无特效时保持 100% 零拷贝 `P010` 旁路，开启羽化 / 柔光 / 自动去黑边时协商 **GLES 3.0 `RGBA16F` (`0x3339/0x333B`, `visual=0x16`) + `EGL_GL_COLORSPACE_SCRGB_LINEAR_EXT (0x3350)`** + fp32 ST.2084 PQ/HLG EOTF（`156 nit` 标定 + `62.5–1000+ nit` BT.2390 MaxRGB 柔肩高光滚降）+ 独立 sRGB 色调映射采样 FBO，彻底攻克 `BT2020_PQ` RGB 暗场抬灰与高光裁切，在《梦响年代》《八仙！》《F1：狂飙飞车》三片实拍中实现与零拷贝一致的纯黑/色准并同时享有 16-bit 浮点羽化与动态柔光 |
| **v1.0.21** | B3110 实机实测驱动的 4 项根修：HDR 零拷贝直通旁路 + 高通硬件映射 `HW_SDR_LIFT` 亮度校准、底控 5 键镜像对称居中、底控 `+7°` 前倾校正、纯黑影院单 Stage 双球面零闪屏并彻底根治退出后系统沉浸滑块锁死 |
| **v1.0.20** | **纯黑影院全沉浸空间（`StageStyle.Full`）+ 双阶段平滑光学幕布过渡 + 手部透视实时开关 + 播放态窗口底标自动隐藏**：`CinemaPureBlackStage` 零光纯黑 100% 屏蔽透视与系统极简黑光斑，首帧不透明黑球衔接 `CinemaDimStage` C2+Gamma 感知曲线渐暗/渐亮过渡实现零回亮闪屏；`LocalStageUpperLimbRenderModelManager` 零闪烁实时切换手部显示/隐藏并跨视频持久化；播放态自动切 `CaptionBarType.AutomaticHide`（3 秒隐藏底部窗口小图标，退回片库复原 `Default`）；底控 Row 1 新增紧凑「纯黑」快捷胶囊与右翼「空间沉浸环境」三段切换 |
| **v1.0.19** | SMB 3.1.1 + OpenList WebDAV 端到端实测调优：引用计数 20s 保活 `SmbSessionPool` 根治并发断链 · `SmbDataSource` 有序 4 路并发 1 MiB SMB 3.1.1 预读流水线（局域网实测峰值 `34.55 MB/s`）· `SmbMvcBlockSource` 32 MiB LRU + 4 路无锁并行预取并接入诊断面板（47.13 GB《海王》3D MVC 稳锁 `24.0–24.1 fps` / `0 丢帧` / `5.5–6.0 MB/s`）· 同目录外挂字幕 Frame-0 自动选轨 + 过滤 `#recycle`/`@eaDir` 等 NAS 杂项 · OpenList 115 CDN 302 全链验证 |
| **v1.0.18** | 零权限分格眼控进度条（44dp 热区 / 松手坐标防抖 / 控条注视保活与隐藏去碰撞）· 原生 `libpureass.so`（`libass+harfbuzz+fribidi+freetype`）外挂与 MKV 内嵌 ASS 特效排版 + MKV 内嵌字体扫描 · 字幕多编码自动转 UTF-8 与 PGS Seek 恢复 · 播放倍速 + Emby/Jellyfin 剧集自动连播/选集抽屉 + 服务端外挂字幕 · SMB v2/v3 一级源（含 3D MVC ISO 直读）· H.264/HEVC SEI Frame Packing 3D 自动识别 |
| **v1.0.17** | `HDR 色调映射` 社区标准文案（`硬件映射 / BT.2390 / 原生直通`）· 固定 `windowConstraints` + `android:configChanges` + 详情页 `fillMaxSize()` 根修返回详情页黑区与竖屏重建 · 播放态 `UniformResizable` + 拖拽自动贴合 + `4:3`/`9:16` 零留白收口 |
| **v1.0.16** | HDR/DV/HDR Vivid 硬件动态映射（`KEY_COLOR_TRANSFER_REQUEST` + 零双重映射）与 ITU-R BT.2390-10 MaxRGB 色准重做（《八仙！》龙标与《梦响年代》对标手机实拍）；根修 PICO 空间音频子线程 `entity.isValid()` 断言失效、补齐 `attachToEntityWithBuilder` + `enableSpatialAudio(true)` 与 5.1/7.1 `AMBIENT` 头部追踪环绕声场 |
| **v1.0.15** | 纯净无角标海报墙与卡片覆盖层收口（`resolveCardCoverOverlays`：电影/剧集海报 100% 零角标零时长零暗罩，继续观看仅留细进度条，详情分集保留集号与时长，B 站保留时长） |
| **v1.0.14** | 首页封面 `78%` 视差延展至「继续观看」背后 + 电影级克制智能取色氛围漫染（`computeHeroAtmosphereRgb` / `520 ms` 过渡 / 滚动衰减 / 剧集详情同步适配，暖冷双首页实拍验收通过） |
| **v1.0.13** | 一级 Jellyfin 媒体库支持（`MediaBrowser` 标准鉴权、过滤非视频库、4K HDR10 与 3D MVC 原盘 ISO 端到端实播验收）· 电影详情页全量满窗全屏化（含多版本内联切换） |
| **v1.0.12** | 彻底移除 `swap` 持久化 · 每次打开自动识别 3D 布局与眼序（MVC 读 MPLS / 非 MVC 读容器 `stereoMode` + 文件名 `LR/RL`）· 「交换左右眼」明确仅本次播放生效 |
| **v1.0.11** | 3D 防晕自愈与 `DisplayMode.STEREO` + 安全 `±15%` 视差舒适度微调 · 3D 银幕真空间碰撞盒注视点击唤出控制菜单 · Emby 单集/季自动解析完整剧集详情 + 移除详情空章节 + 全高电影详情卡 |
| **v1.0.10** | 主窗口持久化 · 全来源四边黑边去边 · Photon 级 24×14 色场 + GLES2 直通 Alpha 3D 无裁切柔光 + C2 羽化 · 详情页保留顶栏 · AI-Native 文档体系 |
| **v1.0.9** | 修复 3D MVC `bdav_demuxer` 预读未来 PPS 污染（0 割裂）· `DtsHdFramer` 修复 DTS-HD MA 无损 5.1 出声 · 连续壁钟 EWMA PLL 修复 AC-3 稳锁 `24.0 fps` · Frame-0/SPS VUI HDR10 映射（《梦响年代》）· 播放氛围与银幕尺寸持久化 · `fittedRect` 紧贴控件 |
| **v1.0.8** | 全量 UI 11 项硬伤收口 · 极简 `56×56` 正圆毛玻璃 Loading 光球 · 严格等高 `580 dp` 双翼与「左 3｜中｜右 3」底控胶囊 · 进度条悬浮时间预览 |
| **v1.0.7** | 全端 PICO OS 6 单层真通透中性烟熏光学玻璃 · `48 dp` 对称三段式悬浮顶栏 · 左翼 `+28°` Photon 气泡侧边弹幕流（12s 窗高频折叠 `×N` + 顶底羽化） |
| **v1.0.6** | B 站大会员登录态（动态/历史/收藏/稍后再看/进度回写）· `BiliChunkedDataSource` 2 MiB 分片 · 4K/DV/HDR/Atmos 原位切换 · 右翼 `-20°` 原生评论区与时间戳空降 |
| **v1.0.5** | 杜比视界 Profile 8.1 解码协商与 HEVC Main10 HDR10 回退 · 实时 GPU BT.2020 PQ/HLG 电影级色彩映射（《F1》实播验收）· 多声道 `CHANNEL` 直出 |
| **v1.0.4** | 双管线实时网速 · 3 次退避自动重试与 Emby/B 站 302 过期直链自动刷新 · `CustomHover` + `SpatialHoverEffectGroup` 眼控重构 · 字幕/PGS/弹幕锁定 `fittedRect` |
| **v1.0.3** | Emby 完整影视库重构（海报墙/合集/剧集季集/Hero）· 《海王》47.13 GiB 实盘压测 · 空间氛围初版 |
| **v1.0.2** | `SpaceMvcEngine` v2 三阶段多线程 Producer-Consumer + 32 MiB 异步预读 + Double PBO GLES 3.0 彻底去卡顿 |
| **v1.0.1** | 去 AI Slop，确立电影级深邃暗玻璃空间美学 |
| **v1.0.0** | 合入 3D MVC ISO 引擎、v3 持久化正式签名与 16 KiB 对齐生产首版 |

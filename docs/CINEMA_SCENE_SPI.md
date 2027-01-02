# PureVideo 虚拟影厅 SPI、外部 3D 影厅与导演轨规范（`docs/CINEMA_SCENE_SPI.md`）

> M2 + M3 里程碑：`CinemaScenePlugin` SPI、`CinemaSceneRegistry`、`CinemaSceneHost`、`NativeLightSampler`、内置极简 `builtin.grand_cinema`、通用 `.pvscene.zip` 3D `.glb` 影厅引擎（含 GPU 预算与防 ZIP 炸弹门禁）以及 `.pvdirector.json` 影片时间轴导演轨。

---

## 1. 分层架构与零耦合边界

```mermaid
flowchart LR
    UI["Cinema.kt / Controls.kt / Screen.kt / Ambient.kt"] --> REG["CinemaSceneRegistry (SPI 发现 + 动态热注册 + 优雅回退)"]
    UI --> HOST["CinemaSceneHost (单 Mixed Stage · 零黑屏切厅 · Stage 字幕/弹幕 · v1.0.56 手势桥)"]
    UI --> DIR["SceneDirectorEngine (IMDb>TMDB>标题 · T-15s 预载 · 600ms 防抖 · 用户主权)"]
    HOST --> NLS["NativeLightSampler (PixelCopy 96x56 30Hz/8Hz 单飞取色)"]
    NLS --> SLF["SceneLightFieldEngine + Filter (core/scene · scene_light_field 物理线性光场)"]
    REG --> BACKDROP["内置环境插件 (builtin.passthrough / dimmed / pure_black)"]
    REG --> GC["内置极简巨幕影厅 plugin/scene/grandcinema/ (builtin.grand_cinema · @pku-hjw)"]
    REG --> EXT["外部 3D 影厅 .pvscene.zip (ScenePackageManager + GlbInspector + GlbStageScenePresenter)"]
    GC --> SLF
    EXT --> SLF
    DIR --> PRELOAD["SceneModelPreloadCache (T-15s 后台静默预载)"]
    PRELOAD --> EXT
```

- **核心层零业务硬编码**：`Cinema.kt`、`Controls.kt`、`Ambient.kt`、`Screen.kt` 与 `core/scene/*` 均不引用具体影厅实现；底栏场景弹窗与右翼「银幕」面板全部依据插件声明的 `SceneControlSpec`（`Segmented` / `Toggle` / `Slider` / `Notice`）动态渲染。
- **内置与外部影厅清晰隔离**：
  - `builtin.grand_cinema` 独立隔离在 `app/src/main/java/dev/njzy/purevideo/plugin/scene/grandcinema/`，保持忠于 Apple TV Cinema 的极简暗黑无墙原生美学；
  - 外部 `.pvscene.zip` 影厅（含内置示例目录 `assets/scene_catalog/architectural_hall.pvscene.zip`）通过 `ScenePackageManager` 动态体检并热注册到 `CinemaSceneRegistry`，绝不覆盖 `builtin.*` 命名空间。

---

## 2. `CinemaScenePlugin` SPI、通用持久化与固定银幕影厅直角无羽化

### 2.1 规范场景 ID 与元数据（`core/scene/CinemaSceneSpi.kt`）
- 内置场景 ID：`builtin.passthrough`、`builtin.dimmed`、`builtin.pure_black`、`builtin.grand_cinema`（`normalizeSceneId()` 自动映射旧短名 `passthrough` / `dimmed` / `pure_black` / `grand_cinema`，原样保留社区命名空间 ID）。
- 能力声明 `CinemaSceneMetadata`：`id`、`title`、`subtitle`、`icon`、`requiresStage`、`ownsScreenGeometry`、`supportsDynamicLighting`、`stageBackdrop`、`supportsNativeSurface`、`defaultParams`、`controls: List<SceneControlSpec>`。

### 2.2 固定银幕影厅自动锁定 90° 直角无羽化（`Screen.kt` / `Cinema.kt` / `Controls.kt`）
- 任意 `ownsScreenGeometry == true` 的空间影厅（`builtin.grand_cinema` 及所有外部 `.pvscene.zip` 影厅）均通过 `resolveEffectiveScreenFrameStyle(p, sceneOwnsScreenGeometry)` 强制生效：
  - `effectiveCornerLevel = SQUARE_CORNER_LEVEL`、`cornerNorm = 0f`（锐利 90° 影院银幕边角）；
  - `effectiveFeatherLevel = 0`、`featherNorm = 0f`、`featherActive = false`、`mvcFeatherNorm = 0f`（关闭 `vignetteEntity` 与 Eyes/AI3D/MVC 边缘羽化，同时让 4K HDR10/DV 在影厅中保持 100% 零拷贝 `P010` 直通）；
  - **绝不篡改用户持久化的 `Prefs.corner` / `Prefs.feather`**，切回透视 / 柔暗 / 纯黑时自动无损恢复原有圆角与羽化设置；右侧「银幕」抽屉同步隐藏光效与圆角控件并给出清晰提示。

### 2.3 通用持久化与向后兼容（`Models.kt` / `core/scene/ScenePersistence.kt`）
- `Prefs` 与 `GlobalCinemaPrefs` 持久化 `activeSceneId`、`sceneParams` 与 `sceneDirectorEnabled`（默认 `true`，兼容老版本 JSON）；
- 当持久化的 `activeSceneId` 指向已卸载或未知外部场景时，自动回退至 `builtin.passthrough`（清除旧黑幕标志）；
- 卸载正在使用中的外部 `.pvscene.zip` 影厅时立即通知 `CinemaSceneRegistry` 变更并自动安全回退透视。

---

## 3. `CinemaSceneHost`（单 Stage 无缝切厅）与内置 `builtin.grand_cinema`

- **严格单 Mixed Stage 复用与零黑屏切厅**：全应用仅维护一个 `CINEMA_DIM_STAGE_ID`（`StageStyle.Mixed`）。`StageVideoBridge` 以 `(host, window, video, vignette)` 为生命周期键，切换两个 Stage 影厅（含导演轨动态切厅）时直接在位热替换 `StageScenePresenter` 与 `sceneryParent`，`videoEntity` 永不离场、零黑屏、零断音，且完整保留 M2 `WindowContainer` 0.0° 空间对齐、双容器 Recenter 收敛、稳态 `120 ms` 位姿同步、`v1.0.56` 手势、`v1.0.57` 跳过与缩略图及 `v1.0.58` 抗 Z-fighting Stage 字幕/上方弹幕。
- **绝对正中眼位对齐 & 眼高相对坐标（`computeEyeToWindowStageOriginSample`）**：入场与 Recenter 时优先取真实 HMD 眼位 `(eye.x, eye.y, eye.z)` 与 `WindowContainer` 中心构成 `eye -> windowCenter` 单位水平射线，原点直接锚定在 `StageOrigin(x = eye.x, y = eye.y, z = eye.z, yaw = atan2(-fx, -fz))`——即使 2D 窗口自身偏转 `8°`，人也 100% 坐绝对正中（`0.00 m`）且底部控制条严格共线（`0.00°`）；外部 `.glb` 影厅通过 `StageScenePresenter.originEyeHeightOffsetMeters = -1.60f` 自动适配坐姿/站姿眼高，`builtin.grand_cinema` 覆写为 `0f` 使用纯眼高相对坐标。
- **Stage 1:1 银幕内 HUD 浮层挂载（`CinemaSceneHost.stageOverlayPanel()`）**：处于 Stage 影厅时，所有银幕内浮层（`DO VISION | DO ATMOS` / `HDR10` / `3D MVC` 激活徽章、`跳过片头/片尾`微胶囊、下一集倒计时卡片、居中缓冲与快捷提示胶囊）全部与字幕共享挂载于 Stage 巨幕 1:1 等比 `AttachmentPanel`（位于巨幕 `+z` 防 Z-fighting 平面），同时在近景 `WindowContainer` 中屏蔽重复渲染，确保所有 6 档座位（排：`前/中/后` × 高度：`一楼/包厢`）均严丝合缝贴合巨幕内缘、零视差漂移。
- **内置巨幕影厅（`builtin.grand_cinema` · `@pku-hjw`）**：
  - 忠于 Apple Vision Pro 原生影院极简深邃丝绒暗空间美学：采用影院混合大画幅包络（`15.6 m × 7.45 m`：2.39:1 展开至 `15.60 m × 6.53 m`，16:9 展开至 `13.24 m × 7.45 m`）、极窄顶/底建筑暗影收口（`0.26 m` / `0.30 m`）随片源画幅动态贴合、宽域反射承载面（`halfRoomWidth >= 14.5 m`）、安全穹顶半径 `38 m`、以及 THX / Vision Pro `IMG_0063.png` 黄金 HFOV 6 档座位（排：`前 12.0 m / 中 16.5 m / 后 21.5 m` × 纯眼高相对高度：`一楼 +0.55 m / 包厢 -0.55 m`）；
  - **宿主底层物理光场能力（`core/scene/SceneLightField.kt` · `scene_light_field`）与 30/60 Hz 刀锋追光**：
    - `NativeLightSampler` 在影厅动态光影模式下单飞 `PixelCopy` 提速至 **`33 ms`（~30 Hz）**，`Eyes.kt` 改用单调时钟 `>= 32 ms`（24fps 逐帧锁帧、30/60fps ~30 Hz）；
    - `SceneLightFieldEngine` 统一提供标准 IEC `srgbChannelToLinear()` 物理线性解码、`LinearLightGrid2D`（完整 `24×14` 线性光场及 `1..24` 列 `sampleBottomReflectionStrip()` 供未来湖面/水面波纹倒影场景直采）、防单侧白角误裁的对称黑边检测、贴边指数加权 `exp(-0.65 * r)`（无高光截尾、零上下串扰）、`0.24 neutral + 0.76 color` 线性高动态 `bounceLinear()`（`peak <= 0.004` 归纯黑、纯白高光 `~0.62`）与 `[0.06, 0.88, 0.06]` 极轻扩散；
    - `SceneLightFieldFilter` 跑在 `16 ms`（~60 Hz，时间常数 **黑场 `28 ms` / 变亮 `42 ms` / 变暗 `65 ms`**，稳态零写入），由 `builtin.grand_cinema` 与 `GlbStageScenePresenter` 共同消费，彻底消除核心层对内置影厅插件的任何反向依赖；
    - `PluginCompatibility.kt` 已在 `DEFAULT_HOST_CAPABILITIES` 注册 `"scene_light_field"`，未来外部 3D 影厅及水面/户外环境包均可直接通过 `requiredHostCapabilities` 声明依赖。
  - **「上亮下沉」真实影厅反射率 + 材质分离 + 宽阔无边高斯椭圆光域与开阔微弧侧幕**：天花板保持 `16 cm` 精致吸音微格栅与更高通透反射率（`CINEMA_CEILING_LIGHT_GAIN = 0.68`），地板采用深邃吸光哑光丝绒地坪（`15 cm / 4.5%` 极淡微纹、`CINEMA_FLOOR_LIGHT_GAIN = 0.52`、近幕聚焦 GGX 光池 `peakZ = 0.65 m / 3.2 m`），6 组镜像对称 `128 × 1024` `ADD` 条带叠乘宽阔扁椭圆 C∞ 高斯包络（`rx = 16.5 m / rz = 13.8 m`）实现近锐远柔、零竖条接缝与零飞碟暗环，搭配银幕两侧 `4.6 m / 2.4 m` 开阔微弧深炭黑侧幕翼（`sideWingGain = 0.24`）及 Vision Pro 从容换座弹簧（`0.82 s / 1.10 s`、入场 `0.62 s`、退场 `0.46 s < 650 ms`）。

---

## 4. 外部 3D `.pvscene.zip` 影厅包规范与 GPU 预算门禁（`core/scene/external/*`）

### 4.1 `.pvscene.zip` 包结构与 `manifest.json`
```json
{
  "id": "community.example_hall",
  "type": "scene",
  "name": "示例建筑影厅",
  "subtitle": "3D 格栅与包厢",
  "version": "1.0.0",
  "apiVersion": 1,
  "minAppVersion": "1.0.58",
  "maxAppVersion": "",
  "requiredHostCapabilities": ["stage_scene", "glb_scene"],
  "author": "Community",
  "model": "theater.glb",
  "backdrop": "pure_black",
  "screen": { "width": 14.0, "aspect": 2.39, "centerY": 3.52887, "frontZ": -0.1, "ceilingY": 7.05774, "domeRadius": 22.0 },
  "seats": [
    { "id": "middle_floor", "row": "middle", "rowLabel": "中", "level": "floor", "levelLabel": "一楼", "screenZ": -10.0, "floorY": 0.0 }
  ],
  "lighting": {
    "supportsDynamic": true,
    "gain": 1.0,
    "environmentIblScale": 0.03,
    "staticTintHex": "#B6C6DC",
    "pointLights": [
      { "id": "screen_center", "position": [0.0, 3.7, 3.2], "zone": "center", "intensity": 135.0, "staticIntensity": 32.0, "attenuationRadius": 18.0 }
    ],
    "emissiveBindings": [
      { "nodeName": "SideWallLeft_Louvers", "zone": "left", "weight": 0.08, "staticWeight": 0.018 }
    ]
  }
}
```
- **模型坐标系约定**：银幕中心正下方地面基准点为 `(0, 0, 0)`，银幕位于 `z = 0` 面朝 `+Z` 观众席；所有建筑前墙与边框应位于 `z <= -0.06 m` 避免与 `videoEntity` Z-fighting。
- **版本与能力兼容门禁**：复用 `PluginCompatibility.kt` 的 `evaluatePluginCompatibility(...)` 校验 `minAppVersion` / `maxAppVersion` / `requiredHostCapabilities`（已声明 `stage_scene`、`native_light_sampler`、`scene_light_field`、`glb_scene`、`scene_director`），拒绝外部包冒充 `builtin.*` 命名空间。

### 4.2 `GlbInspector` 90 fps GPU 预算与 ZIP 安全门禁
- **纯 Kotlin glTF 2.0 二进制静态体检（零第三方依赖）**：校验 `glTF` v2 魔数与 chunk 边界、拒绝外部 URI 路径穿越；精确统计实例化总三角面数（`triangleCount`）、Draw Call / Primitive 数、内嵌 PNG/JPEG/WebP/KTX2 贴图解码显存 + 顶点缓冲显存（`estimatedVramBytes`），并逐一核验 `lighting.emissiveBindings[].nodeName` 均真实存在于 `.glb` 节点树中。
- **门禁阈值（本地/局域网不设 64 MiB 体积墙，聚焦 GPU 预算与安全）**：
  - 三角面数：硬拦截 **`> 200,000`**，预警 **`> 150,000`**；
  - 估算显存：硬拦截 **`> 256 MiB`**，预警 **`> 160 MiB`**；
  - Draw Call / Primitive：硬拦截 **`> 512`**，预警 **`> 200`**；
  - ZIP 安全防护：严禁 `../` / 绝对路径 / 反斜杠路径穿越；流式限制条目数 `<= 256`、总解压体积 `<= 512 MiB` 且解压超过 `4 MiB` 后膨胀比 `> 100×` 立即触发 ZIP 炸弹拦截。

### 4.3 `GlbStageScenePresenter` 与内置示例目录
- 通过 `SceneModelPreloadCache` 异步调用 PICO Spatial SDK `6.3.4` `Entity.loadSuspend(...)`（支持 `asset://` 与本地磁盘 `File`），挂载 `PointLightComponent`（`left`/`center`/`right`/`top`/`bottom`/`all`/`accent`）并遍历节点绑定 `PhysicallyBasedMaterial.setEmissiveColor` / `UnlitMaterial.setBaseColor`，直接消费 `core/scene` 宿主能力 `SceneLightFieldFilter`（60 Hz 物理线性追光）驱动画面动态反光。
- 随包提供独立示例目录包 `app/src/main/assets/scene_catalog/architectural_hall.pvscene.zip`（`sample.architectural_hall` · **「建筑影厅」**，6,314 面、含嵌入式 PBR 法线/粗糙度贴图、3D 声学格栅侧墙、吊顶横梁、阶梯座椅、U 形楼座护栏及 6 档零遮挡视线校验），可在「插件管理 → 3D 影厅」一键导入与卸载。

---

## 5. 影片与时间轴动态切换影厅导演轨（`.pvdirector.json` · `core/scene/director/*`）

### 5.1 清单结构
```json
{
  "id": "community.interstellar_director",
  "type": "director",
  "name": "星际穿越 · 空间场景同步轨",
  "version": "1.0.0",
  "apiVersion": 1,
  "minAppVersion": "1.0.58",
  "requiredHostCapabilities": ["stage_scene", "scene_director"],
  "match": {
    "imdbIds": ["tt0816692"],
    "tmdbIds": ["157336"],
    "titlePatterns": ["Interstellar", "星际穿越"]
  },
  "requiresScenes": ["builtin.grand_cinema", "sample.architectural_hall"],
  "cues": [
    {
      "id": "act1",
      "startMs": 0,
      "sceneId": "builtin.grand_cinema",
      "seatParams": { "row": "middle", "level": "floor" },
      "transition": { "kind": "curtain_sweep", "durationMs": 600 }
    },
    {
      "id": "act2",
      "startMs": 120000,
      "chapterPattern": "Launch|发射",
      "sceneId": "sample.architectural_hall",
      "seatId": "front_balcony",
      "lighting": { "dynamic": true, "gain": 1.15, "tintHex": "#C8DCFF" }
    }
  ]
}
```

### 5.2 `SceneDirectorEngine` 四项工程铁律
1. **影片匹配优先级**：严格按 **`IMDb ID > TMDB ID > 标题正则/子串`** 排序（非法正则安全降级为不区分大小写子串匹配）；
2. **二分查找 + `T - 15s` 静默预载**：按 `startMs` 二分定位当前生效 cue（并支持 `chapterPattern` 章节匹配）；当距下一 cue 剩余 `<= 15,000 ms` 时后台通过 `SceneModelPreloadCache.preload(...)` 异步预载目标 `.glb` 模型至隐藏态，切厅瞬间 0 ms 零卡顿；
3. **`600 ms` 快进/回退防抖**：拖动进度条或手势快进跳变 `> 2.5 s` 期间暂停触发切厅，松手稳定 `600 ms` 后一次性切换至目标 cue；
4. **用户手选主权与缺失降级**：提供「随片动态切换影厅」总开关（`GlobalCinemaPrefs.sceneDirectorEnabled`）；观影中用户一旦手动切换影厅立即让出当前会话自动控制权（支持一键恢复），且导演轨切换仅作用于当前会话、绝不污染 `Vault` 中用户默认影厅偏好；若 cue 引用了未安装影厅，优雅停留在当前影厅并去重轻提示，绝不中断播放。

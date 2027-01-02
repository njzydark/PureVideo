# PureVideo 虚拟影厅 SPI 与宿主架构（`docs/CINEMA_SCENE_SPI.md`）

> M2 里程碑：`CinemaScenePlugin` SPI、`CinemaSceneRegistry`、`CinemaSceneHost`、`NativeLightSampler` 通用取色与内置 `builtin.grand_cinema` 插件（为 M3 外部 `.pvscene.zip` 与 `.pvdirector.json` 导演轨奠基）。

---

## 1. 分层架构与零耦合边界

```mermaid
flowchart LR
    UI["Cinema.kt / Controls.kt / Screen.kt / Ambient.kt"] --> REG["CinemaSceneRegistry (SPI 发现 + 别名兼容 + 优雅回退)"]
    UI --> HOST["CinemaSceneHost (单 Mixed Stage · 银幕借还 · Stage 字幕/弹幕 · v1.0.56 手势桥)"]
    HOST --> NLS["NativeLightSampler (PixelCopy 96x56 单眼/2D 直通取色)"]
    REG --> BACKDROP["内置环境插件 (builtin.passthrough / dimmed / pure_black)"]
    REG --> GC["内置巨幕影厅 plugin/scene/grandcinema/ (builtin.grand_cinema · @pku-hjw)"]
    REG -.-> M3["M3 外部影厅 .pvscene.zip & 导演轨 .pvdirector.json"]
```

- **核心层零业务硬编码**：`Cinema.kt`、`Controls.kt`、`Ambient.kt`、`Screen.kt` 与 `core/scene/*` 均不引用具体影厅实现；底栏场景弹窗与右翼「银幕」面板全部依据插件声明的 `SceneControlSpec`（`Segmented` / `Toggle` / `Slider` / `Notice`）动态渲染。
- **内置插件注册**：`builtin.grand_cinema` 独立隔离在 `app/src/main/java/dev/njzy/purevideo/plugin/scene/grandcinema/`，通过 `META-INF/services/dev.njzy.purevideo.core.scene.CinemaScenePlugin` SPI 发现 + `Main.kt` 显式引导注册。

---

## 2. `CinemaScenePlugin` SPI 与通用持久化

### 2.1 规范场景 ID 与元数据（`core/scene/CinemaSceneSpi.kt`）
- 内置场景 ID：`builtin.passthrough`、`builtin.dimmed`、`builtin.pure_black`、`builtin.grand_cinema`（`normalizeSceneId()` 自动映射旧短名 `passthrough` / `dimmed` / `pure_black` / `grand_cinema`）。
- 能力声明 `CinemaSceneMetadata`：`id`、`title`、`subtitle`、`icon`、`requiresStage`、`ownsScreenGeometry`、`supportsDynamicLighting`、`stageBackdrop`、`supportsNativeSurface`、`defaultParams`、`controls: List<SceneControlSpec>`。

### 2.2 通用持久化与向后兼容（`Models.kt` / `core/scene/ScenePersistence.kt`）
- `Prefs` 与 `GlobalCinemaPrefs` 新增 `activeSceneId: String` 与 `sceneParams: Map<String, Map<String, String>>`：
  - 老版本 JSON（仅含 `pureBlack`/`envDim`/`envTint`/`pureBlackHideHands`）自动无损映射，**绝不**将纯黑老配置误升级为巨幕影厅；
  - 当持久化的 `activeSceneId` 指向已卸载或未知外部场景时，自动回退至 `builtin.passthrough`（清除旧黑幕标志）；
  - 离开某影厅时保留其 `sceneParams[sceneId]`（如排位/楼座/动态光影偏好），再次进入即时恢复；
  - 新增银幕圆角预设 **`SQUARE_CORNER_LEVEL = 3`（直角）**，在 3D MVC 启用直角时自动关闭 `PureMvc` 边缘虚化并给出清晰提示，切回圆角自动恢复。

---

## 3. `CinemaSceneHost`（单 Stage 宿主能力）与 `NativeLightSampler`

- **严格单 Mixed Stage 复用与零偏航对齐**：全应用继续仅维护一个 `CINEMA_DIM_STAGE_ID`（`StageStyle.Mixed`）；`StageVideoBridge` 以 `panel.setParent(anchor)` 零重建借出并归还 `videoEntity` / `vignetteEntity`（完整保留 4K HDR10 / 杜比视界 / 3D MVC / AI 3D 零拷贝解码），退出或销毁竞态下绝不递归销毁借出实体。入场、双容器（`Stage` + `WindowContainer`）Recenter 收敛与稳态 `120 ms` 窗口位姿同步均以 `windowAnchor` 的真实中心与水平右向轴（`up × rightHorizontal` 抗仰躺俯仰）计算 `StageOrigin`（`computeWindowAlignedStageOrigin`），仅在入场与 Recenter 时采样 HMD 观看距离并缓存，保证巨幕、底栏控制条与窗口缩放手柄 0.0° 严格共线且不随头部微动抖动。
- **Stage 字幕与上方弹幕抗 Z-fighting**：
  - `computeStageCaptionZOffsetMeters()` 保证 Stage 字幕面板物理前移量同时满足 `>= 0.02 m` 与 `v1.0.58` `CAPTION_ANTI_Z_FIGHT_FLOOR_DP`（`3 dp`），面板内字幕与银幕内弹幕保持 `+0.5 dp` 分层，不重复叠加 3D 景深；
  - `computeStageAboveDanmakuStripLayout()` 同时支持 B 站与 `Kind.PLUGIN` 直播弹幕，按天花板可用高度限行并满足 `ON_SCREEN_DANMAKU_ANTI_Z_FIGHT_FLOOR_DP`（`2.5 dp`），Stage `AttachmentPanel` 挂载失败自动回落窗口渲染。
- **Stage 银幕快捷手势桥接**：`StagePointerGestureDriver` 通过 `detectSpatialPointerEvent(TargetEntity.hit(video))` 并将世界位移投影至入座朝向（`projectStagePoseHorizontalMeters`），叠加字幕面板 `Modifier.spatialScreenGestures`，完整打通 `v1.0.56` 单击/双击暂停/长按倍速/水平拖进度 + 缩略图预览 HUD，与 `v1.0.57` 跳过片头片尾胶囊及 `v1.0.52` 双翼零冲突共存。
- **通用 `NativeLightSampler`（`ui/NativeLightSampler.kt`）**：通过 `PixelCopy` 读取 `96×56` SDR 缩略图（3D SBS/OU 仅读单眼 `48×56` / `96×28`），同时服务 `builtin.grand_cinema` 25 Hz 地板/天花板动态反光与普通 2D 直通播放的 `PhotonGlow` 外沿柔光；开启 2D 自动去黑边时 GPU 输出尺寸锁定稳定，开关动态光影零银幕重建、零掉帧，异常时自动回退静态光影。

---

## 4. 内置巨幕影厅插件（`builtin.grand_cinema`）

基于 `@pku-hjw` 贡献的 PR #6 完整插件化，隔离于 `plugin/scene/grandcinema/`：
- `14 m` 2.39:1 固定银幕框架、6 种座位（前/中/后排 `7 / 10 / 13 m` × 池座/楼座 `0 / -2 m`）平滑切换；
- 6 分区面积光积分遮罩（`GrandCinemaLightMask`）、抗字幕/亮点干扰的裁剪均值取色（`GrandCinemaLight`）、平滑滤波（`GrandCinemaLightFilter`）、程序化带沟槽 Mipmap 纹理（`GrandCinemaTextures`）与不透明底板 + `ADD` 光带合成（`GrandCinemaSurfaces`）；
- 入座一次性 HMD 朝向对齐 + 系统 Recenter 同步重置；Stage 挂载或光影异常自动降级并保留用户配置便于重试。

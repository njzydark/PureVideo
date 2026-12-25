# 原生 Mono2Stereo 实时 2D→3D 实现方案

> 适用分支：`feat/realtime-2d-to-3d-native`（基于 `v1.0.42` 未发布增量）  
> 适用设备：PICO Space Pro（`B3110` / Android API 35 / AArch64 / QNN HTP V81）  
> 本文集中说明原生 Mono2Stereo 的实现边界、包体与运行时影响、系统模型提取、数据流、HDR 叠加、生命周期和验证方式。

> 实现方式说明：当前方案不是运行时调用系统播放器 APK 的私有组件，而是把 B3110 系统播放器同源的 `libmono2stereo_*` / QNN 原生库随 PureVideo 打包；模型资产不随包，在 B3110 上开启 3D 时从当前系统播放器只读 APK 动态提取整个 `assets/mono2stereo/` 子树并缓存到应用私有目录。不设固定模型版本/哈希兼容门槛；原生初始化失败时提示并自动恢复 2D 播放。

---

## 1. 包体与关闭 3D 时的影响

### 1.1 包体积增量

当前 Release APK 只包含 8 个新增原生库，不再包含模型资产：

| 原生库 | 大小 |
| --- | ---: |
| `libmono2stereo_module.so` | `19.69 MiB` |
| `libQnnSystem.so` | `2.43 MiB` |
| `libQnnHtp.so` | `2.35 MiB` |
| `libc++_shared.so` | `1.71 MiB` |
| `libc++.so` | `1.00 MiB` |
| `libQnnHtpV81Stub.so` | `0.73 MiB` |
| `libmono2stereo_jni.so` | `0.17 MiB` |
| `libdmabufheap.so` | `0.10 MiB` |
| **合计** | **约 `28.19 MiB`** |

Release APK 实测：

| 版本 | Release APK | 对比基线 |
| --- | ---: | ---: |
| `v1.0.42` 正式版基线 | `25,117,099 B`（`23.95 MiB`） | — |
| 当前原生 2D→3D 分支 | `54,854,899 B`（`52.31 MiB`） | `+29,737,800 B`（约 `+28.36 MiB`，约 `2.18×`） |

模型资产约 `42.42 MiB`（其中 `encoder_serialized.bin.cpt2` 为 `42.41 MiB`），不再进入 APK；首次开启 3D 时从 B3110 系统播放器 APK 提取到 `filesDir/mono2stereo/`，激活后额外占用约 `42.4 MiB` 应用数据空间。

### 1.2 不开 3D 时的行为

- **安装存储**：8 个 `.so` 已进入 APK，即使从不开启 3D，安装包也会包含这部分体积。
- **默认不触发原生链路**：`aiStereoEnabled` 属于 Tier 1 会话态，每次打开视频都会重置为 `false`。只有 `aiStereoActive == true` 时才构造 `AiStereoProcessor`、创建 `ImageReader`、加载 `libmono2stereo_jni.so` / `libmono2stereo_module.so`、访问系统模型和初始化 QNN；默认 2D 播放不触发模型提取、NPU 推理或额外 GLES 后处理。
- **缓存复用**：仅当系统 APK 的模型子树快照（相对路径、未压缩大小、CRC32）与 `filesDir/mono2stereo.source` 侧车一致时复用缓存，不重复解压；系统播放器更新导致快照变化时自动重新提取，不做固定版本/哈希拦截。
- **关闭 3D 后维持原有渲染路径**：`Screen.kt` 关闭该功能时走原有 2D Media3 / `Eyes` / 零拷贝路径，不会预分配 AI 专用的 `3840×1080` 三缓冲 `SurfaceRenderTexture`。
- **同一进程内热切换的代价**：如果用户本次进程内开启过一次 3D 再关闭，`unregisterSession()` 只解绑输出 Surface 并清空队列，不会调用 `stopMono2StereoPipeline(release_model = true)`，模型与 QNN 上下文会保留到进程退出，以换取再次开启时的快速切回。这是速度优先的有意设计；当前未做关闭后立即释放模型的内存优化，常驻内存/显存增量也未单独实测。

### 1.3 可选优化方向（未实施）

1. **模型下载 / SAF 导入**：非 B3110 设备或系统播放器不含模型资源时，可提供可信模型包下载或用户导入，作为系统提取之外的通用回退；B3110 上不同模型版本不再提前拦截，原生初始化失败已自动回退 2D。
2. **释放策略可配置**：在内存优先场景，关闭 3D 或退出播放器时可考虑调用 `stopMono2StereoPipeline(release_model = true)`，代价是下次开启重新初始化。
3. **原生库外部化**：`.so` 不能简单放到普通外部存储后 `System.load()`，若要继续压缩基础 APK，需要已签名 split/插件 APK 分发方案。
4. **不盲目改模型或删依赖**：QNN 其他架构库已在 `app/build.gradle.kts` 中裁剪；继续删库或改模型需要单独验证精度、ABI 与 B3110 稳定性。

---

## 2. 总体数据流

```text
ExoPlayer / MediaCodec（2D 视频）
  → ImageReader(PIXEL_FORMAT_PRIVATE=34, HardwareBuffer, maxImages=8, usage=256)
  → NativeMono2StereoRuntime.submit
       └─ Mono2StereoJNI.procMono2StereoPipeline
            └─ libmono2stereo_jni.so + libmono2stereo_module.so + QNN HTP V81
  → 原生 DIRECT_3D 全宽 SBS 输出到内部 SurfaceTexture
  → AiStereoProcessor GLES3 后处理
       ├─ HDR10 / HLG：RGBA16F + scRGB 线性空间
       ├─ Dolby Vision：DV BT.2020 Power-2.16 → extended linear scRGB
       ├─ SDR：RGBA8
       ├─ 逐眼裁切 / 羽化 / 圆角 SDF
       └─ 24×14 色场 → AmbientField / PhotonGlow
  → PICO SurfaceRenderTexture(SIDE_BY_SIDE) → 空间银幕 videoEntity
```

原生模块负责深度与立体合成；PureVideo 在最终 SBS 帧上继续执行 HDR 色彩、裁切、羽化和光影后处理，避免直接上屏导致现有视觉效果丢失。

---

## 3. 代码与资源布局

| 路径 | 职责 |
| --- | --- |
| `app/src/main/java/com/ss/android/spatial/videoplayer/mono2stereo/Mono2StereoJNI.kt` | 与系统原生符号表严格对应的 JNI 声明；`init` 中加载 `mono2stereo_jni` 与 `mono2stereo_module` |
| `app/src/main/java/dev/njzy/purevideo/player/stereo/NativeMono2StereoEngine.kt` | 解码计划、帧率策略、元数据 JSON、HDR 元数据反射桥接、进程级 `NativeMono2StereoRuntime` 与系统 APK 定位 |
| `app/src/main/java/dev/njzy/purevideo/player/stereo/Mono2StereoModelStore.kt` | 版本无关的 `ZipFile` 全子树提取、源快照缓存刷新、路径安全校验、临时目录原子替换 |
| `app/src/main/java/dev/njzy/purevideo/player/stereo/AiStereoProcessor.kt` | 输入 `ImageReader`、SBS `SurfaceTexture`、GLES3 HDR/光学后处理、ambient 采样、Seek 与生命周期管理 |
| `app/src/main/java/dev/njzy/purevideo/ui/Screen.kt` | 判断 `aiStereoActive`、接入 `AiStereoProcessor`、配置 `SIDE_BY_SIDE` 银幕并释放资源 |
| `app/src/main/java/dev/njzy/purevideo/ui/Controls.kt` / `Dialogs.kt` | 三档强度控制、运行状态与诊断信息展示 |
| `app/src/main/java/dev/njzy/purevideo/core/model/Models.kt` | 全局开关/强度持久化与会话态 `aiStereoEnabled` 重置 |
| `app/src/main/AndroidManifest.xml` | `<queries>` 声明 `com.picoxr.videoplayer`，允许查询系统播放器 APK 路径 |
| `app/src/main/jniLibs/arm64-v8a/` | AArch64 Mono2Stereo 与 QNN HTP V81 原生库（共 8 个新增库） |
| `scripts/align_elf_16k.py` | 将 `libmono2stereo_{jni,module}.so` 幂等整理为 16 KiB `PT_LOAD` 对齐 |
| `.agents/skills/purevideo-native-monostereo-extract/SKILL.md` | B3110 只读提取流程、资源归档与接入门禁 |
| `.agents/skills/purevideo-native-monostereo-extract/scripts/extract_b3110_monostereo.py` | 从系统播放器 APK 提取模型与完整原生库、生成 16 KiB 运行库 overlay 和完整归档 |
| `.agents/skills/purevideo-native-monostereo-extract/scripts/verify_archive.py` | 独立校验归档 manifest、原始/运行时模型一致性、运行库集合与 ELF 16 KiB 对齐（模型版本/哈希仅作审计） |
| `app/src/androidTest/java/dev/njzy/purevideo/AiStereoTestRunner.kt` | Release 包真机链路验证、模型缓存重置选项与脱敏统计采集 |

---

## 4. 模型准备与进程级生命周期

### 4.1 模型来源、动态提取与失败回退

模型不随 APK 分发。B3110 系统播放器 `com.picoxr.videoplayer` 的只读 APK 内含 `assets/mono2stereo/` 资源；当前实测版本为 `5.3.1.1210`（含 `version.txt`、`mono2stereo_sv_module.cpt`、`encoder/encoder/model.json.cpt2`、`encoder/encoder/encoder_serialized.bin.cpt2`），但这些文件名、版本、大小与 SHA-256 仅作为归档审计记录，不是运行时兼容清单。

`Mono2StereoModelStore.prepareFromApk()` 流程：

1. 先检查 `filesDir/mono2stereo/` 是否已有非空 `mono2stereo_sv_module.cpt`，并读取 `filesDir/mono2stereo.source` 侧车中的源快照；当前系统 APK `assets/mono2stereo/` 条目的相对路径、未压缩大小、CRC32 与快照一致时直接复用缓存。
2. 通过 `PackageManager.getApplicationInfo("com.picoxr.videoplayer", 0)` 读取 `sourceDir` / `splitSourceDirs`，并保留 `/system/priv-app/PicoVideoPlayer/PicoVideoPlayer.apk` 作为兜底路径。
3. 用 `ZipFile` 遍历 `assets/mono2stereo/` 下全部非目录条目，原样复制到 `mono2stereo.tmp`；拒绝绝对路径、`..`、反斜杠与 NUL 路径；至少要求存在非空 `mono2stereo_sv_module.cpt`，不校验固定版本、固定文件集合或 SHA-256。
4. 成功后原子替换到 `filesDir/mono2stereo/` 并写入源快照侧车，失败自动清理临时目录且保留旧缓存。
5. 系统 APK 提取失败但已有可用旧缓存时，仍将旧缓存交给原生层尝试；无法提取且没有可用缓存时返回 `-1001`。
6. `tryStartMono2StereoPipeline` 或 `setupSurface` 失败返回 `-1002` / `-1003` 等错误；`AiStereoProcessor` 将失败原因回调给 UI，`Cinema.kt` 关闭 `aiStereoEnabled`、恢复普通 2D 渲染并短暂提示 `2D 转 3D 开启失败，已恢复 2D 播放`，不会把整个银幕标记为初始化失败，也不影响 2D 播放。

> 兼容性与安全边界：不同系统播放器版本的模型版本/文件布局可以不同，运行时不做版本或 SHA-256 兼容拦截，真正的兼容性由原生管线初始化结果决定。安全性仍由只读系统 APK 来源与路径穿越校验保证；归档 skill 会记录模型版本与每个文件的 SHA-256 供审计和独立校验，但不会把它们变成运行时门槛。只有未来新增网络下载/外部导入模型时，才应为其单独设计来源签名与完整性校验。

### 4.2 进程级生命周期

`NativeMono2StereoRuntime` 是进程级单例：

1. **未开启**：`jni` 为 `by lazy`，不触发 `System.loadLibrary`，也不读取系统 APK 或提取模型。
2. **首次开启**：准备模型（必要时按源快照刷新缓存）→ `tryStartMono2StereoPipeline(configPath, baseDir, baseDir)` 初始化模型与 QNN → 注册 process/tracker 回调，并设置 `feathering=0`（由 GLES 后处理负责羽化）。
3. **播放中**：`registerSession()` 绑定当前 SBS 输出 Surface，`submit()` 提交帧。
4. **Seek**：`invalidateDepth()` 清空待处理 `Image`，调用 `threadSafeResetQueue(-1)`，下一帧携带 `seek=1` 与 `min_idx`。
5. **关闭 / 换片**：`unregisterSession()` 幂等清空当前会话，重置队列并 `setupSurface(null, 0, 0)`，等待下一次会话重新绑定；模型保持热态。

---

## 5. 解码计划、帧率与元数据

### 5.1 解码尺寸

`resolveMono2StereoDecodePlan()` 镜像系统播放器约束：

- 任一边 `> 4096` 或总像素 `>= 16,777,216` 时拒绝；
- 源帧率 `> 30 fps` 且短边 `> 1440` 时，等比缩放到短边 `1440`；
- SBS 输出宽为解码宽的 2 倍、高与解码高一致。

实测 `3840×1606@60` 解码为 `3443×1440`，全宽 SBS 为 `6886×1440`。

### 5.2 算法帧率

`resolveMono2StereoAlgorithmFrameRate()` 保留系统播放器语义：

- `DECODER_TRACK`：取正值，上限 `60`；
- `TIMESTAMP_STATISTICS`：取负值，上限 `-60`；
- `UNKNOWN`：`-30`。

容器缺少有效帧率时，`Mono2StereoFrameRateDetector` 在累计至少 `1s` 且至少 `10` 帧后对齐标准帧率。

### 5.3 每帧元数据

`buildMono2StereoMetadataJson()` 提交：

- `display_timestamp`
- `source_frame_rate` / `source_frame_rate_source`
- `transform`、`crop_rect`
- `data_space`、`hdr.type`
- 可选 `static_metadata`（`SMPTE2086` / `CTA861.3` / `HDR10+`）

`data_space` 缺失时按 HDR transfer / BT.2020 hint 回退。

---

## 6. HDR、色彩与光学后处理

| 输入类型 | 后处理输出 | 说明 |
| --- | --- | --- |
| HDR10 / HLG（PASSTHROUGH） | `RGBA16F + SCRGB_LINEAR`（EGL `0x3350`） | 逐眼执行 PQ / HLG EOTF，沿用 B3110 `156 nit` 标定与 BT.2390 MaxRGB |
| Dolby Vision DM v4.0 | `DV_RGBA16F / scRGB` | 在 `decodedOutputBt2020` 时走 `pow(sampled, 2.16) → BT.2020→extended linear scRGB`；其他路径保留 `DV_BT2020_SDR` 回退 |
| SDR | `RGBA8` | 保持 SDR 色彩与透明合成 |

- **HDR 输出数据空间**：HDR 捕获实测 `data_space=0x18410000`（Android `DATASPACE_SCRGB_LINEAR`）。
- **静态元数据**：`SpaceSurfaceHdrMetadataReader` 通过反射调用 `android.view.SpaceSurface` 的 `getHdrMetadata` / `setSmpte2086Metadata` / `setCta8613Metadata` / `setHdr10PlusMetadata`，把输入 Surface 的静态 HDR 元数据复制到最终输出 Surface；反射不可用时静默降级。
- **画面后处理**：`POSTPROCESS_FRAGMENT_SHADER` 对左右眼分别执行裁切、线性化/色调映射、圆角 SDF 与羽化。
- **PhotonGlow / Ambient**：`AMBIENT_FRAGMENT_SHADER` 约每 `65 ms` 将当前帧缩至 `24×14`，生成 `EdgePalette` 与 `AmbientField` 供既有屏后柔光与氛围染色使用。
- **透明材质约束**：透明羽化视频保持 `depthWrite=false`，避免遮挡屏后 PhotonGlow。

---

## 7. UI、持久化与生效范围

- **生效条件**：`!isMvc3d && !p.native && p.mode == "2D" && p.aiStereoEnabled`。
- **Tier 1 会话态**：`aiStereoEnabled` 每次打开视频恒为 `false`，不会跨片自动开启。
- **Tier 3 全局态**：`aiStereoFeatureEnabled` 与 `aiStereoStrength` 持久化；界面三档 `柔和 / 标准 / 强烈` 映射原生 mode `1 / 2 / 3`。
- **开启失败自动回退 2D**：模型缺失、原生初始化/输出画布失败、分辨率不支持或 GL 初始化失败时，`AiStereoProcessor` 通过 `onInitFailure` 回传给 `Screen` / `Cinema`；`Cinema` 关闭 `aiStereoEnabled`，`Screen` 切回原有 2D 渲染路径并重新绑定 ExoPlayer Surface，同时 HUD 显示 `2D 转 3D 开启失败，已恢复 2D 播放`。该路径不触发“空间银幕初始化失败”的通用播放异常弹窗。
- **不进入该路径**：3D MVC 蓝光原盘、`p.native` 输出和已识别的 3D 模式。

---

## 8. 构建、16 KiB 对齐与发布门禁

- `app/build.gradle.kts` 仅保留 B3110 所需 QNN HTP V81 运行库，排除未使用的 DSP/GPU/旧架构 HTP 库和在线编译器。
- 新增 8 个原生库：
  - `libmono2stereo_jni.so`
  - `libmono2stereo_module.so`
  - `libQnnHtp.so`
  - `libQnnSystem.so`
  - `libQnnHtpV81Stub.so`
  - `libc++_shared.so`
  - `libc++.so`
  - `libdmabufheap.so`
- Release 包内全部 15 个 `.so` 均由 `scripts/verify_release.sh` 校验 `PT_LOAD` 对齐为 `0x4000`（或 `0x10000`）。
- `scripts/align_elf_16k.py` 对已对齐文件直接跳过，保持字节级幂等。
- `testBuildType = "release"` 与 `testProguardFiles("proguard-rules.pro")` 让真机 instrumentation 直接验证正式 R8 包。
- 模型不再位于 `app/src/main/assets/`；`AndroidManifest.xml` 的 `<queries>` 仅用于定位系统播放器 APK。

---

## 9. 验证记录与边界

### 9.1 已通过

- Release 单测：`160 / 160 PASS`（新增系统模型 APK 动态提取、任意版本/无 `version.txt` 兼容、源快照缓存刷新、路径穿越拒绝与旧缓存保留单测）。
- `bash scripts/verify_release.sh`：`VERIFY_RELEASE: ALL GATES PASS`。
- APK：`dev.njzy.purevideo`、`versionName=1.0.42`、`versionCode=142`、`54,854,899 B`（`52.31 MiB`）、APK Signature Scheme v3 PASS、ZIP 16 KiB PASS、15 个 `.so` 全部 `0x4000`。
- B3110 正式包（`adb install -r` 覆盖安装、复用现有 Emby 登录态）：
  - **模型自动提取**：带 `resetModelCache=true` 实测 `Mono2Stereo model ready source=system_player version=5.3.1.1210 elapsedMs=71`，`tryStartMono2StereoPipeline rc=0 elapsedMs=408`；无需联网或额外数据包。
  - **Emby《八仙！》HDR10**：`3840×1606@60` → 解码 `3443×1440` / SBS `6886×1440`；约 `52–56 ms`、Seek 后约 `60 fps`；Seek 后视差正常；`RGBA16F scRGB` / `data_space=0x18410000`；羽化、圆角、PhotonGlow 正常。
  - **本地 SDR 回归**：清缓存后 `RGBA8`、约 `59 fps`、Seek 与强度切换正常。
- 验证截图保留在已忽略目录 `evidence/v1.0.42-native/`。

### 9.2 尚未单独验证

- HLG 与 Dolby Vision 在《八仙！》上的独立真机实播尚未单独完成；当前仅验证了策略接入与代码路径，不应宣称两项已真机通过。
- 首次开启 3D 的模型提取耗时已实测（约 `71 ms`），但模型常驻内存/显存占用和关闭后释放模型的内存收益未做专项量化。
- “模型/原生初始化失败 → 关闭 AI 3D → 恢复 2D 并提示”的 UI 回退链路已接入并通过编译/单测覆盖提取层；尚未在 B3110 上通过注入损坏模型或强制原生失败做单独的真机失败注入验证。

---

## 10. 外部加载可行性与后续演进

当前模型已经采用“系统播放器 APK 自动提取”的外部化方案，原生 `.so` 仍随包：

| 增量资源 | 当前状态 | 后续可选方案 |
| --- | --- | --- |
| 模型资产（约 `42.42 MiB`） | 不随包；B3110 开启 3D 时从当前系统播放器 APK 动态提取并缓存，不设固定版本/哈希门槛；原生初始化失败自动回退 2D | 非 B3110 或系统播放器不含模型资源时，增加可信下载 / SAF 导入作为回退 |
| 原生 `.so`（约 `28.19 MiB`） | 随包内置 | 不可从普通外部存储/`filesDir` 直接 `System.load()`；如需继续减包，需已签名 split APK / 动态功能模块 / 插件 APK |

共同约束：

- 运行时只从只读系统播放器 APK 的规范 `assets/mono2stereo/` 子树提取，拒绝路径穿越；模型版本、文件集合与 SHA-256 不作为兼容门槛。归档完整性由 skill 生成的 manifest/SHA-256 记录用于审计；未来若增加网络下载/外部导入模型，仍需单独校验来源签名与完整性。
- 系统播放器升级可能导致路径、包名、版本或模型格式变化；不同模型版本直接动态提取并尝试初始化，失败由 UI 提示并恢复 2D，不再需要同步修改运行时版本清单。
- 系统提取依赖 B3110 系统播放器只读 APK 可读；当前已实测普通应用 UID 可读取，仍需在后续系统版本回归。
- 外置只改变“下载与占用时机”，首次启用后设备上仍需要约 `42.4 MiB` 模型缓存。
- 复用系统模型资产的授权与合规边界需在发布前确认。

---

## 11. 维护红线

1. 不修改 `Mono2StereoJNI` 的包名、类名、方法签名和回调名，否则会破坏与 `libmono2stereo_jni.so` 的符号绑定。
2. 不恢复 ZipDepth / ONNX Runtime / 外置模型包下载。
3. 不把模型重新打回 APK，除非有明确的产品决定；不要重新引入固定模型版本/大小/SHA-256 兼容门槛，系统模型变化由动态提取 + 原生初始化失败回退 2D 处理。
4. 不绕过 `verify_release.sh` 的 16 KiB ELF 与 v3 签名校验。
5. 不把 HLG / Dolby Vision 未实播项写成已验证结论。
6. 若调整模型随包方式、释放策略、系统包名或 QNN 库清单，需重新验证包体、冷启动、首次开启耗时、播放帧率、Seek 与 HDR 画面；失败回退路径必须保持“关闭 AI 3D、恢复 2D、显示开启失败提示、不触发通用银幕异常弹窗”。

---

## 12. 资源提取 skill 与完整归档

项目级 skill 位于：

- `.agents/skills/purevideo-native-monostereo-extract/SKILL.md`
- `.agents/skills/purevideo-native-monostereo-extract/scripts/extract_b3110_monostereo.py`
- `.agents/skills/purevideo-native-monostereo-extract/scripts/verify_archive.py`

提取脚本只读访问已连接的 B3110，通过 `PackageManager` 对应的系统安装路径读取 `com.picoxr.videoplayer` 的只读 APK；如果已有同源 APK 副本，可传 `--apk` 避免重复拉取约 627 MiB 的系统包。脚本不要求 root，不修改设备，也不在文档、manifest 或归档中保存设备地址与序列号。

归档名由实际提取到的模型版本动态生成（`b3110-mono2stereo-<model-version>-complete.tar.gz`，缺少 `version.txt` 时使用 `unknown`）；manifest 中记录的模型版本与 SHA-256 仅用于来源审计和归档完整性校验，不是 PureVideo 运行时的兼容门槛。

```bash
python3 .agents/skills/purevideo-native-monostereo-extract/scripts/extract_b3110_monostereo.py \
  --out artifacts/native-2d-to-3d-b3110

python3 .agents/skills/purevideo-native-monostereo-extract/scripts/verify_archive.py \
  artifacts/native-2d-to-3d-b3110/b3110-mono2stereo-<model-version>-complete.tar.gz
```

归档位于被忽略的本地目录 `artifacts/native-2d-to-3d-b3110/`，包含：

| 归档项 | 内容 |
| --- | --- |
| `raw/model/` + `raw/lib/arm64-v8a/` | 系统播放器 APK 原样提取的 `assets/mono2stereo/` 全部模型文件与 9 个 AArch64 `.so`，保留原始字节与哈希；当前 B3110 实测模型版本为 `5.3.1.1210` |
| `raw/assets/Mono2StereoEffect.bundle` | 系统播放器 Share Space 材质资产（存在时归档），仅用于完整归档，不进入 PureVideo 运行库 |
| `runtime/model/` | 与 `raw/model/` 字节一致的 PureVideo 运行时模型 |
| `runtime/lib/arm64-v8a/` | PureVideo 集成就绪的 8 个 `.so`，全部通过 16 KiB `PT_LOAD` 校验 |
| `manifest.json` / `README.md` / `SHA256SUMS` | 来源、文件大小与 SHA-256、ELF 对齐值、用途、排除项和独立校验记录 |

关键差异：

- `libmono2stereo_jni.so` 与 `libmono2stereo_module.so` 的 `raw/` 版本保持系统原样（4 KiB 对齐），`runtime/` 版本由 `scripts/align_elf_16k.py` 以幂等方式重排为 16 KiB 对齐。
- 系统 APK 原始 `libc++_shared.so` 为 4 KiB 对齐；PureVideo 运行库使用 Android NDK r27 的 16 KiB 对齐版本（`1,794,776 B`，SHA-256 `46b51d661454b9cfaf42c1dc90893b5ad601b7a7ffc2e09d44bb3cc9d20e7ae2`），两种文件在归档中分别保留于 `raw/` 与 `runtime/`。
- `libQnnHtpV79Stub.so`（B3110 使用 V81）和 `Mono2StereoEffect.bundle` 只保留在 `raw/`，不进入 `runtime/`。

归档包含系统第三方资源，产品发布前仍需确认授权与合规边界；不要把归档、模型或完整系统播放器 APK 提交进版本库。

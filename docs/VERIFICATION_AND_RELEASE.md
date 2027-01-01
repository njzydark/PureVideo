# 自动化验证、空间模拟器实拍与开源 CI/发布规范（`docs/VERIFICATION_AND_RELEASE.md`）

PureVideo **`v1.0.58`** 的离线构建测试、16 KiB（全部 15 个 `.so`）与 v3 签名门禁、Vibe Lab 无私钥合规权限隔离、GitHub Actions 开源自动化工作流、`pico-cli` 空间实拍规范、B3110 正式包真机验证与环境清理铁律。

---

## 1. 自动化单元测试与 Release 门禁

所有 Gradle 任务支持离线执行（`--offline`）：

```bash
# 1. 运行全量 Release JVM 单元测试（383 项：CoreTest 192 + SpatialScreenGesturesTest 38 + UpdatePolicyTest 28 + MediaSkipSegmentsTest 18 + BiliHighBitrateStreamingTest 16 + CinemaMultiWindowTest 16 + SeekPreviewTest 15 + BiliKeepAliveAndPlaybackStabilityTest 14 + EmbyJellyfinCompatTest 11 + LanMediaDiscoveryTest 9 + MainlineFixesTest 6 + SpatialOnboardingTest 6 + SmbServerRootTest 5 + LanDiscoverySessionTest 4 + PlayerControlsAutoHideTest 4 + VaultSourceTest 1）并编译 R8 Release APK
./gradlew :app:testReleaseUnitTest :app:assembleRelease --offline

# 1b. 构建与正式版同级性能的 Preview 预览包（R8 优化 + 非 debuggable + 包名 dev.njzy.purevideo.preview；有独立 preview-signing.properties 时使用专用预览密钥，无私钥时自动回退 debug 签名）
./gradlew :app:assemblePreview --offline

# 2. 执行完整发布验证门禁（Release CoreTest + aapt2 + apksigner v3 + zipalign 16 KiB + 全部 15 个 .so ELF 0x4000）
bash scripts/verify_release.sh
```

`scripts/verify_release.sh` 依次校验并落盘证据：
1. **Release JVM 单元测试**：运行 `:app:testReleaseUnitTest`（**383 / 383 PASS**：`CoreTest` 192 + `SpatialScreenGesturesTest` 38 + `UpdatePolicyTest` 28 + `MediaSkipSegmentsTest` 18 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SeekPreviewTest` 15 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `PlayerControlsAutoHideTest` 4 + `VaultSourceTest` 1，`0 failures, 0 errors, 0 skipped`），归档 XML 至 `evidence/TEST-dev.njzy.purevideo.CoreTest.xml`。
2. **包体元数据（`aapt2 dump badging`）**：校验包名 `dev.njzy.purevideo`、`minSdk = 35`、`targetSdk = 35`、目标 `versionName`/`versionCode`，以及 `mipmap-{mdpi..xxxhdpi}` 全部 5 档多密度启动图标齐备。
3. **签名验证（`apksigner verify`）**：确认 **APK Signature Scheme v3** 校验通过（`1 signer`）。
4. **ZIP 16 KiB 对齐（`zipalign -c -P 16 4`）**：确认 APK 内未压缩 `.so` 按 16 KiB 边界对齐。
5. **ELF 16 KiB 页面对齐（`llvm-readelf -l`）**：遍历 `lib/arm64-v8a/*.so` 全部 **15 个**原生库，确认全部 `PT_LOAD` 段对齐为 `0x4000`（或 `0x10000`），输出校验日志至 `evidence/apk.txt`：
   - 原有 7 个：`libpuremvc.so`、`libedge264mvc.so`、`libpureass.so`、`libpure.so`、`libffmpegJNI.so`、`libdiscprobe.so`、`libandroidx.graphics.path.so`；
   - Mono2Stereo/QNN 新增 8 个：`libmono2stereo_jni.so`、`libmono2stereo_module.so`、`libQnnHtp.so`、`libQnnSystem.so`、`libQnnHtpV81Stub.so`、`libc++_shared.so`、`libc++.so`、`libdmabufheap.so`。

> 对齐说明：`libmono2stereo_{jni,module}.so` 由 `scripts/align_elf_16k.py` 仅针对 3 个 `PT_LOAD` 段进行 16 KiB 虚拟地址重排并修正 ADRP/动态指针/符号/重定位；脚本带幂等检查，已对齐文件不会再次改写。`libc++_shared.so` 采用 NDK 27 的 16 KiB 对齐版本；其余 QNN 库随包即已 16 KiB 对齐。`verify_release.sh` 已启用 `set -euo pipefail`，任一校验失败立即中止。

---

## 2. 本地空间模拟器（`PICO_Space_Pro_63`）目视验收规范

任何涉及 UI、布局、光学玻璃、HDR/羽化/柔光、字幕或 3D 渲染的改动，交付前必须使用 `pico-cli` 采集 **`1920×1080` 真实空间合成截图** 并逐张高分辨率人工/视觉复核：

### 安装与启动
```bash
adb -s emulator-5554 shell am force-stop dev.njzy.purevideo || true
adb -s emulator-5554 install -r app/build/outputs/apk/release/app-release.apk
adb -s emulator-5554 shell monkey -p dev.njzy.purevideo -c android.intent.category.LAUNCHER 1
```
> 入口 Activity 为 `dev.njzy.purevideo.platform.LaunchActivity`（不存在 `.MainActivity`），推荐使用 `monkey` 拉起桌面入口。

### 空间截图采集
```bash
pico-cli capture screenshot --spatial --size 1920x1080 --replace --out evidence/v<VER>/01-shot.png
```

### `pico-cli interact` 关键操作要点
- **查询节点**：`pico-cli interact query --package dev.njzy.purevideo`
- **点击（`action-id 16`）**：`pico-cli interact perform --package dev.njzy.purevideo --node <id> --action-id 16`
- **输入文本（`action-id 2097152`）**：Compose 重组会刷新节点 ID，**每次 `set_text` 前必须重新 `interact query`**。
- **滚动（`action-id 4096`）**：定位 `role == "ScrollView"` 节点。
- **常用语义标签/角色**：开关 `role == "开关"`；播放页唤起控条 `"银幕 · 显示或隐藏控制条"`；右翼抽屉 `"更多设置"` / `"关闭面板"`；表单保存 `"测试并保存"`；蓝光原盘入口 `"读取原盘"`。

### 空间视觉验收核心检查项
1. **光学玻璃与顶栏**：单层中性炭黑烟熏质感（无发白浑浊）；`48 dp` 三段悬浮顶栏在浏览与详情页均可见、播放页隐藏；超 5 库「更多 ⌄」浮层无裁切、选中后尾部胶囊正确同步。
2. **首页轮播、详情与微章**：Hero 多片切换与下方氛围色同步过渡，续看行展示剩余时长且海报零遮挡；电影/剧集详情 ClearLogo、多版本差异卡、演职员与相似推荐排版自然；`18 dp` 银白电影微章与右上角启播激活微标清晰克制。
3. **柔光、羽化与纯黑定向幕布**：屏后圆角 SDF 柔光自然外溢无矩形硬边、无 90° 深度空洞、开启不缩小画面；纯黑影院进入前→后包裹、关闭后→前消散且零闪屏，退出后 `getSelfSpaceState() == SpaceState.SHARED_SPACE`。
4. **控条、CaptionBar、双翼与 3D MVC**：底控 `+7°` 前倾居中对称，系统底部 CaptionBar 随控制条显隐联动，音量/倍速/场景互斥浮层与底控保留净空零遮挡；窗口比例严格收敛无空隙；底控分辨率徽章与右侧诊断面板一致；左侧选集浮窗与右侧 2D/3D 隔离抽屉布局无错位；3D MVC 诊断维持 `24.0 fps`、`丢帧 0`、`缺眼 0`、`POC 错配 0`。

### B3110 正式包真机验证约定（原生 2D→3D 等）
- **正式包与测试包对齐**：`app/build.gradle.kts` 设置 `testBuildType = "release"`，并通过 `testProguardFiles("proguard-rules.pro")` 共享 keep 规则，确保 instrumentation 直接验证已签名的 R8 正式包而不是 Debug 包。
- **保留用户状态**：统一使用正式包 `dev.njzy.purevideo`，通过 `adb install -r` 覆盖安装；**禁止卸载、`pm clear`、切换 Debug 包或清除登录数据**，以便复用已有 Emby 登录态与片库。
- **设备测试命令形态**：`am instrument -w -e mode ai_stereo -e query 八仙 ...` 的具体序列号/地址只在本机环境中传入，不写入仓库或文档；验证系统模型提取时可追加 `-e resetModelCache true`（只清 `filesDir/mono2stereo/` 模型缓存，不触碰登录态与播放数据），日志应出现 `Mono2Stereo model ready source=system_player`；HDR/色彩结果以脱敏日志与截图归档到忽略目录 `evidence/v<VER>-native/`。
- **实测范围**：HDR10 的《八仙！》与本地 SDR 已通过；HLG 与 Dolby Vision 分支已接入但未在《八仙！》上单独实播，不得将两者写成已通过。
- **临时设置清理**：仅卸载测试期间临时设置的 `svc power stayon`、`deviceidle whitelist` 与 `netpolicy` 白名单，恢复设备原状；绝不清理应用数据。

---

## 3. 临时联调隧道与强制环境清理铁律

如测试期间通过只读媒体服务器或 SSH 端口转发进行模拟器联调：

```bash
# 示例：建立只读本地端口转发并反向映射至模拟器（使用个人实际测试环境参数，严禁硬编码或提交任何地址/凭据）
ssh -f -N -o ExitOnForwardFailure=yes -L 18096:<EMBY_HOST>:8096 <SSH_JUMP_HOST>
adb -s emulator-5554 reverse tcp:18096 tcp:18096
```

**测试结束后、交付前必须立即执行环境清理**（零凭据残留铁律）：

```bash
bash scripts/cleanup_emulator.sh
```

脚本自动执行：`am force-stop` → `pm clear dev.njzy.purevideo`（彻底清除加密存储中的 Token/Cookie/账号密码）→ `adb reverse --remove-all` → 终止 `18096` 临时转发进程并校验本地端口已关闭。

---

## 4. 开源 GitHub Actions 工作流与正式版发布检查单

仓库内置 3 条 GitHub Actions 自动化流水线（位于 `.github/workflows/`）：

| 工作流 | 触发条件 | 自动化任务 |
| --- | --- | --- |
| **`ci.yml`** | `push` 至 `main` 或 `pull_request`（按改动路径自动过滤） | 仅改 `website/**` 时执行官网 `typecheck + build`（PR 额外上传 `website-dist` 产物，绝不触碰线上 Pages）；仅改 Android/Gradle 时自动复用预装 SDK/Build-Tools/NDK 27.x/CMake，**先在完全无私钥环境下**执行 `:app:testPreviewUnitTest`（`main` 与 PR 共享 `preview` 变体 Build Cache）与 **Vibe Lab 无私钥合规门禁**（校验 Debug/Preview/Release 三份合并清单 0 项 `REQUEST_INSTALL_PACKAGES` 与 `update.fileprovider`）；仅在 **PR 构建 Preview 测试包阶段**（且仅同仓 PR）挂载独立的 **`PUREVIDEO_PREVIEW_*`** 专用预览密钥（与正式版私钥物理隔离），复用温热 Gradle 守护进程构建并上传 `PureVideo-pr-<N>-<SHA>-preview.apk`（包名 `dev.njzy.purevideo.preview`、完整 R8 优化 + 非 debuggable + `aapt2` / `apksigner --min-sdk-version 35` v3 校验 / `zipalign 16 KiB` / 全部 15 个 `.so` ELF `PT_LOAD 0x4000` 全检，步尾强制清理临时签名文件；外部 Fork PR 或无私钥环境自动回退 debug 测试签名；仅跳过非必需的 `lintVital*Preview` 与 `compilePreviewArtProfile`，保留 14 天，绝不触碰正式 Release 私钥） |
| **`pages.yml`** | `push` 至 `main`（改动 `website/**` 或自身）、`release: published` 或手动触发 | 构建 `website/dist` 静态产物，同步拉取最新 GitHub Release 及近 10 个稳定版生成 `website/dist/latest.json` 并部署至 GitHub Pages |
| **`release.yml`** | 推送 `v*` 标签或 `workflow_dispatch` | 强制校验 4 项正式签名 Secrets（`PUREVIDEO_KEYSTORE_BASE64`、`PUREVIDEO_STORE_PASSWORD`、`PUREVIDEO_KEY_ALIAS`、`PUREVIDEO_KEY_PASSWORD`，缺失拒绝构建）→ 优先复用预装 SDK 35 + NDK 27.x + CMake 3.22+ → **先在无私钥阶段执行 `:app:testReleaseUnitTest -Ppurevideo.selfUpdate=true`**（防止单测接触正式私钥）→ 挂载临时签名文件并复用温热守护进程运行 `:app:assembleRelease -Ppurevideo.selfUpdate=true`（完整保留 `lintVitalRelease` 与 `compileReleaseArtProfile` Baseline Profile）→ 严格校验 **自更新权限门禁 + v3 签名 + 16 KiB ZIP + 全部 `.so` `PT_LOAD 0x4000`** → 生成 `PureVideo-v<VER>-arm64-v8a.apk` 与 `SHA256SUMS.txt` 并发布 GitHub Release（无论成败自动清理临时签名文件） |

### 正式版发版检查单

1. **原生 3D MVC 联动（仅当 `SpaceMvcEngine` 有改动时）**：先在 `SpaceMvcEngine` 运行宿主机单测与 Android 16 KiB 原生构建，重新打包 `PureMvc.aar` 并同步至 `app/libs/PureMvc.aar`。
2. **版本对齐**：同步更新 `app/build.gradle.kts` 中的 `versionCode` / `versionName`、`Dialogs.kt` 回退版本文案及 `Http.kt` 客户端版本头。
3. **本地全门禁通过**：执行 `./gradlew :app:testReleaseUnitTest :app:assembleRelease --offline` 与 `bash scripts/verify_release.sh`，确保 383 项 Release 单测、v3 签名与 15 个 `.so` 16 KiB 校验全部 PASS；若同步更新官网，执行 `cd website && npm run typecheck && npm run build`。
4. **实拍验收与清理**：完成空间实拍复核并执行 `bash scripts/cleanup_emulator.sh`；如在真机联调，测试完毕必须恢复正常休眠设置且绝不对真机执行 `pm clear`。
5. **发布与归档**：更新 `REPORT.md` 与 `docs/CHANGELOG.md`（每个新版本顶部用 `<!-- release-notes:start --> ... <!-- release-notes:end -->` 编写面向普通用户的简洁更新亮点，供 `.github/workflows/release.yml` 自动提取至 GitHub Release；详细技术变更留在标记外），推送 `v<VER>` 标签由 `.github/workflows/release.yml` 自动构建并发布带 `SHA256SUMS.txt` 的 GitHub Release（若额外分发至私有存储，务必校验字节数与 SHA-256 100% 一致）。

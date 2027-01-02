<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_spatial_launcher.png" width="96" alt="PureVideo" />
</p>

<h1 align="center">PureVideo</h1>

<p align="center">
  <strong>纯粹观影，忠于每一帧光影</strong>
</p>

<p align="center">
  为 PICO Space Pro 打造的原生空间影院播放器
</p>

<p align="center">
  <a href="https://github.com/njzydark/PureVideo/releases"><img src="https://img.shields.io/badge/version-v1.0.58-18181B?style=flat-square" alt="v1.0.58" /></a>
  <img src="https://img.shields.io/badge/PICO%20OS-6.3%2B-18181B?style=flat-square" alt="PICO OS 6.3+" />
  <a href="https://github.com/njzydark/PureVideo/blob/main/LICENSE"><img src="https://img.shields.io/badge/license-GPL--3.0-18181B?style=flat-square" alt="GPL-3.0" /></a>
</p>

<p align="center">
  <a href="https://njzydark.github.io/PureVideo/">官方网站</a> &nbsp;·&nbsp;
  <a href="#下载与安装">下载安装</a> &nbsp;·&nbsp;
  <a href="#核心体验">核心体验</a> &nbsp;·&nbsp;
  <a href="#环境要求与自行构建">自行构建</a> &nbsp;·&nbsp;
  <a href="#深入技术文档">技术文档</a> &nbsp;·&nbsp;
  <a href="#开源致谢与许可">开源致谢</a>
</p>

<br />

<p align="center">
  <img src="website/public/assets/screens/library-home.webp" alt="PureVideo 空间片库首页实拍" width="100%" />
</p>

---

## 核心体验

### 全源片库，一幕尽收

直连 Emby、Jellyfin、SMB、WebDAV、哔哩哔哩与本机目录，所有影音收藏都汇聚在同一座空间片库里。纯净海报墙、多版本选片、演职员推荐与影片详情主题曲自然衔接，用眼神和手势轻捏即可开看。

<table>
  <tr>
    <td width="50%">
      <img src="website/public/assets/screens/library-detail.webp" alt="影片详情与多版本选择" width="100%" />
    </td>
    <td width="50%">
      <img src="website/public/assets/screens/all-sources.webp" alt="统一添加多种媒体来源" width="100%" />
    </td>
  </tr>
</table>

<br />

### HDR，明暗有层次

支持 4K HDR10、HDR Vivid 与杜比视界，配合 PICO 空间音频与杜比全景声；从夜空的暗部到火光的亮处，画面层次依然通透细腻。打开柔和的银幕边缘羽化与随画面流动的外沿柔光，再一键步入从正前方包裹至身后的纯黑影院，让注意力只留在电影本身。

<p align="center">
  <img src="website/public/assets/videos/photon-glow-poster.webp" alt="HDR 动态外沿柔光与纯黑影院实拍" width="100%" />
</p>

<br />

### 真双眼 3D 蓝光原盘

直接读取 3D MVC 蓝光原盘 ISO，无需提前转码，左右眼各享独立的完整 1080p 画面。自动裁去宽银幕黑边并识别左右眼序，立体深度可随观感自由调节，并原生呈现 ASS 特效字幕与蓝光图形字幕。

<p align="center">
  <img src="website/public/assets/screens/mvc-3d-drawer.webp" alt="3D 蓝光原盘自动去黑边与 3D 专属设置" width="100%" />
</p>

<br />

### 实时 2D 转 3D · 原生 Mono2Stereo

播放普通 2D 影片时可在右侧「银幕」面板一键开启实时立体化，采用与 B3110 系统播放器同源的 Mono2Stereo 原生管线；运行库随应用内置，模型在 B3110 上从当前系统播放器 APK 自动提取（不绑定固定模型版本，初始化失败时自动回退 2D 播放），无需联网下载。支持柔和 / 标准 / 强烈三档强度，并完整保留 PureVideo 的 HDR 色彩管线、羽化圆角、纯黑影院与 PhotonGlow 动态柔光。

<br />

### 空间双翼 · 离线也能看

在 B 站看视频时，左侧是流动弹幕，右侧是原生评论区，画面始终留在正中；追剧时在左翼随时切换多季选集，摘下头显自动暂停。提前将想看的影片缓存到本地，没有网络时离线也能看。

<p align="center">
  <img src="website/public/assets/screens/bili-dual-wings.webp" alt="B 站左翼弹幕流与右翼评论区" width="100%" />
</p>

<table>
  <tr>
    <td width="50%">
      <img src="website/public/assets/screens/library-series.webp" alt="追剧左翼多季选集面板" width="100%" />
    </td>
    <td width="50%">
      <img src="website/public/assets/screens/offline-cache.webp" alt="离线缓存影片管理" width="100%" />
    </td>
  </tr>
</table>

---

## 下载与安装

- **运行环境**：PICO Space Pro · PICO OS 6.3+ · Android 15+（`arm64-v8a`）
- **预构建安装包**：前往 [GitHub Releases](https://github.com/njzydark/PureVideo/releases/latest) 下载最新 `PureVideo-v*-arm64-v8a.apk`，可直接传至头显内通过文件管理安装，或使用 ADB 安装：

```bash
adb install -r PureVideo-v1.0.58-arm64-v8a.apk
```

---

## 环境要求与自行构建

- **构建环境**：JDK 17+ · Android SDK 35 · Android NDK 27+ · CMake 3.22.1

```bash
# 运行单元测试并构建 Release 同级性能的 Preview APK（R8 优化、非 debuggable、免私钥，包名 dev.njzy.purevideo.preview 可与正式版共存）
./gradlew :app:testDebugUnitTest :app:assemblePreview

# 或构建 Debug APK（包名 dev.njzy.purevideo.debug）
./gradlew :app:assembleDebug

# 通过 ADB 安装 Preview 包到设备并启动
adb install -r app/build/outputs/apk/preview/app-preview.apk
adb shell monkey -p dev.njzy.purevideo.preview -c android.intent.category.LAUNCHER 1
```

> 首次构建时 Gradle `:app:prepareQuickJsSource` 会自动下载并校验 QuickJS-ng `v0.19.0` 官方源码包（`572 KiB`，缓存至 `~/.gradle/caches/purevideo-native/`），后续可直接离线复用。

如需构建已签名的 Release 包，可通过环境变量 `PUREVIDEO_SIGNING_PROPS` 指定本地签名配置文件路径，或在本地 `local.properties` 中添加 `signing.properties=<路径>`（仅在本机读取，切勿提交至版本库），文件包含 `storeFile`、`storePassword`、`keyAlias` 与 `keyPassword` 四个字段，随后执行：

```bash
./gradlew :app:testReleaseUnitTest :app:assembleRelease
```

---

## 深入技术文档

如果你想了解底层渲染、色彩管线、原盘解码或空间光学交互的工程实现，可以进一步阅读：

- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) — 模块架构、原生库构成与设置持久化设计
- [`docs/JS_PLUGIN_RUNTIME.md`](docs/JS_PLUGIN_RUNTIME.md) — 动态 JS 插件底座（QuickJS-ng）、沙箱安全模型与纯 Kotlin Media3 UMP/SABR 传输层
- [`docs/PLAYBACK_AND_MEDIA.md`](docs/PLAYBACK_AND_MEDIA.md) — HDR 色彩链路、3D 蓝光原盘播放、多协议媒体源与离线缓存引擎
- [`docs/NATIVE_2D_TO_3D.md`](docs/NATIVE_2D_TO_3D.md) — 原生 Mono2Stereo 实时 2D→3D 完整实现方案、包体影响、HDR 叠加与验证边界
- [`docs/SPATIAL_UI_AND_OPTICS.md`](docs/SPATIAL_UI_AND_OPTICS.md) — 空间光学界面、影院光效与眼手交互规范
- [`docs/VERIFICATION_AND_RELEASE.md`](docs/VERIFICATION_AND_RELEASE.md) — 单元测试、打包对齐验证、自动化 CI 与发布流程
- [`docs/CHANGELOG.md`](docs/CHANGELOG.md) — 版本迭代记录与重要修复说明

---

## 开源致谢与许可

PureVideo 受益于以下优秀的开源项目（对应许可证正文保存在 [`licenses/`](licenses/) 目录）：

- **[AndroidX Media3](https://github.com/androidx/media)**（Apache-2.0）— [`licenses/Media3.txt`](licenses/Media3.txt)
- **[QuickJS-ng](https://github.com/quickjs-ng/quickjs)**（MIT）— [`licenses/QuickJS-ng.txt`](licenses/QuickJS-ng.txt)
- **[FFmpeg](https://ffmpeg.org/)**（LGPL / GPL）— [`licenses/FFmpeg.txt`](licenses/FFmpeg.txt)
- **[edge264-mvc](https://github.com/jens-duttke/edge264-mvc)**（BSD-3-Clause）— [`licenses/edge264-mvc.txt`](licenses/edge264-mvc.txt)
- **[libbluray](https://www.videolan.org/developers/libbluray.html)** & **[libudfread](https://code.videolan.org/videolan/libudfread)**（LGPL-2.1）— [`licenses/libbluray.txt`](licenses/libbluray.txt) · [`licenses/libudfread.txt`](licenses/libudfread.txt)
- **[libass](https://github.com/libass/libass)** · **[HarfBuzz](https://github.com/harfbuzz/harfbuzz)** · **[FriBidi](https://github.com/fribidi/fribidi)** · **[FreeType](https://freetype.org/)**
- **[SMBJ](https://github.com/hierynomus/smbj)**（Apache-2.0）· **[smbj-rpc](https://github.com/rapid7/smbj-rpc)**（BSD-3-Clause）· **[OkHttp](https://square.github.io/okhttp/)**（Apache-2.0）
- 实时 2D 转 3D 使用 B3110 原生 Mono2Stereo 运行时，模型在 B3110 上从系统播放器只读 APK 动态提取并缓存，不设固定版本/哈希兼容门槛；Qualcomm QNN 及 PICO Spatial SDK 链接例外见 [`LICENSE-EXCEPTION.md`](LICENSE-EXCEPTION.md)。
- 特别感谢 **[PiliPlus](https://github.com/bggRGjQaUbCoE/PiliPlus)**（GPL-3.0）开源社区项目，为 PureVideo 哔哩哔哩空间版客户端的播放链路、TV/HD 扫码授权与互动接口实现提供了重要参考。

本项目源代码基于 **[GNU General Public License v3.0](LICENSE)** 开源发布，并附带基于 GPLv3 第 7 条的 **[Qualcomm QNN & PICO Spatial SDK 链接例外说明](LICENSE-EXCEPTION.md)**。`PureVideo` 品牌名称、应用图标及官方视觉资产归原作者专有，分叉或二次分发请参阅 [`TRADEMARK.md`](TRADEMARK.md)；欢迎通过 [`CONTRIBUTING.md`](CONTRIBUTING.md) 参与贡献。

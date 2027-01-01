# PureVideo v1.0.58 · 正式版验收报告

2027-01-01 · 目标平台：PICO Space Pro (`B3110` / Android API 35 / `arm64-v8a`)  
技术栈：Kotlin `2.1.20` · Jetpack Compose Spatial · PICO Spatial SDK `6.3.4` · Media3 `1.6.1` · `PureMvc.aar`（`SpaceMvcEngine` 多线程 3D MVC + Triple-Buffered GLES 3.0）· 原生 `libpureass.so`（`libass 0.17.3 + harfbuzz + fribidi + freetype`）· 原生 Mono2Stereo 实时 2D→3D（QNN HTP V81 + B3110 系统模型自动提取）· `smbj 0.14.0` + `smbj-rpc 0.12.13`（4 路无锁并行 SMB 3.1.1 + 32 MiB LRU + 共享自动枚举）· FFmpeg JNI
包名：`dev.njzy.purevideo` · 版本：**`1.0.58` (`versionCode = 158`)** · R8 Release + APK Signature Scheme v3 + 全量 16 KiB 对齐

> 早期版本的完整功能细节、B3110 硬件探针数据与历史截图矩阵已全部归档至 **[docs/CHANGELOG.md](docs/CHANGELOG.md)**。

---

## 1. `v1.0.58` 正式版交付与完整性校验

| 校验项 | 结果 |
| --- | --- |
| **Release APK 大小** | `55,543,539` 字节（`52.97 MiB`，含 8 个 Mono2Stereo/QNN 运行库；模型不随包分发） |
| **SHA-256** | `ea000e49df506b3bc965d86b9ba14b3bb6949c91c062689167ea6f5ce6328c0b` |
| **包体元数据（`aapt2`）** | `dev.njzy.purevideo` · `versionName = 1.0.58` · `versionCode = 158` · `minSdk = 35` · `targetSdk = 35` · 5 档多密度图标（`mdpi..xxxhdpi`） |
| **签名与 16 KiB 对齐** | `apksigner verify` v3 PASS · `zipalign -c -P 16 4` PASS · 全部 15 个 `arm64-v8a` `.so` 均为 `PT_LOAD 0x4000`（含 `libmono2stereo_{jni,module}.so` 与 QNN HTP V81 运行库） |
| **权限合规门禁** | 官方开源正式签名包声明 `REQUEST_INSTALL_PACKAGES` 以支持应用内更新；无私钥 Vibe Lab 三变体（Debug / Preview / Release）验证 **0 项** `REQUEST_INSTALL_PACKAGES` 与 `update.fileprovider` |
| **JVM 单元测试** | **383 / 383 PASS**（Debug / Preview / Release 全三变体 16 套：`CoreTest` 192 + `SpatialScreenGesturesTest` 38 + `UpdatePolicyTest` 28 + `MediaSkipSegmentsTest` 18 + `BiliHighBitrateStreamingTest` 16 + `CinemaMultiWindowTest` 16 + `SeekPreviewTest` 15 + `BiliKeepAliveAndPlaybackStabilityTest` 14 + `EmbyJellyfinCompatTest` 11 + `LanMediaDiscoveryTest` 9 + `MainlineFixesTest` 6 + `SpatialOnboardingTest` 6 + `SmbServerRootTest` 5 + `LanDiscoverySessionTest` 4 + `PlayerControlsAutoHideTest` 4 + `VaultSourceTest` 1，`0 failures`, `0 errors`, `0 skipped`） |

---

## 2. `v1.0.39`–`v1.0.43` 核心升级概要

1. **B3110 原生 Mono2Stereo 实时 2D→3D + 默认 `AMBIENT` 环绕声场与高清字幕（`v1.0.43`）**：
   - **原生 2D→3D 管线**：接入与 B3110 系统播放器同源的 `libmono2stereo_{jni,module}.so` 与 QNN HTP V81；模型不入库、不入 APK，首次开启时在 B3110 上从系统播放器只读 APK 动态提取整个 `assets/mono2stereo/` 子树，按源快照（相对路径/大小/CRC32）刷新缓存并以 `.bak` 原子回滚保护写入 `filesDir/mono2stereo/`；原生初始化失败自动关闭 AI 3D、恢复普通 2D 播放并提示「2D 转 3D 开启失败，已恢复 2D 播放」。
   - **HDR 与空间光学叠加**：HDR10/HLG 走 `RGBA16F + SCRGB_LINEAR (0x3350)`（无截断扩展宽色域），Dolby Vision DM v4.0 保留 `BT.2020 Power-2.16 → extended linear scRGB`，SDR 走 `RGBA8`；逐眼裁切、premultiplied alpha 羽化圆角、`24×14` 色场与 PhotonGlow 柔光完整叠加；安全退出释放顺序防竞态，恢复出帧后自动清除瞬态错误提示。
   - **默认 `AMBIENT` 环绕声场与高清影院字幕**：自动音频路由统一默认优先 `AMBIENT` 空间环绕（消除 2.0 立体声单薄与音量波动）；文本字幕默认升级为 `34 sp`、`96%` 通透纯白 `SemiBold` + 自适应圆角描边与光学软阴影，并通过 `subtitleStyleVersion` 仅对未改过旧默认值的老用户自动升级。
   - **合规与工程门禁**：在 [LICENSE-EXCEPTION.md](LICENSE-EXCEPTION.md) 补充 GPLv3 Section 7 运行期动态库链接例外（明确不含模型资产）；`testBuildType = "release"` + `testProguardFiles` 支持正式 R8 包真机测试；`scripts/align_elf_16k.py` 与 `verify_release.sh` 覆盖 160 项单测与全部 15 个 `.so` 16 KiB 门禁。
2. **B 站自带外挂字幕、0dp 共面景深与银幕上方浮空弹幕（`v1.0.42`）**：
   - 接入 `/x/player/wbi/v2` 字幕列表与 BCC JSON → WebVTT 透明转译（人工 CC 默认开启、AI 字幕可选）；2D 字幕与弹幕默认 `0 dp` 共面，新增独立 `0–24 dp` 弹幕景深；新增银幕上方不可触控弹幕 `Augment`、`2–5` 行自适应排布与左右 `9%` 柔羽渐隐。
3. **统一客户端标识（`默认 / 兼容 / 自定义`）、7 条请求链路收口与原位编辑来源（`v1.0.41`）**：
   - 彻底消灭裸 `okhttp/4.12.0` 与硬编码 `Version="1.0.36"`，抽象 `resolveMediaServerIdentity()` + `headersForUrl()` / `buildScopedSourceHttpClient()` 唯一出口覆盖 REST API、ExoPlayer 与 302、Media3/libass 外挂字幕、封面图 `artClient`、详情主题曲、离线缓存与 `AuthReader`（UDF 探测 / 3D&2D ISO / MKV 字体扫描）；跨源 302 严格只剥离 4 个敏感鉴权头并始终保留 `User-Agent`，WebDAV 同步规范化 UA，B 站独立通道零干扰。
   - Emby / Jellyfin 表单新增折叠式三态客户端标识（`默认` / `兼容` 5 枚预设芯片 / `自定义` 自动推导与防注入清洗），并在设置中新增「编辑当前来源」（免重输密码、严格保持原 `DeviceId` 不变）；PR 工作流新增按改动路径过滤与可共存 `dev.njzy.purevideo.debug` 测试包产物。

4. **B 站完整三期空间影院升级（`v1.0.40`）**：
   - **播放稳定性 99%+**：模块化拆分 `core/source/bili/*`，打通 PGC 番剧/电影/纪录片与 `clip_info_list` 片头片尾跳过、多 CDN UPOS 优先打分与 `ResilientChunkedDataSource` 字节级无黑屏热切、SDR `hev1` 避坑（Media3 `HevcConfig` 崩溃自动降级）与 RSA-OAEP `CorrespondPath` 静默 Cookie 续期。
   - **6 大空间频道与直播**：`推荐 / 发现（1:1 空间玻璃与 20 枚多色分区矢量图标） / 直播（HLS + WebSocket 90 Hz 实时弹幕） / 热门 / 动态 / 我的`（个人中心、历史、收藏、稍后再看、追番/追剧、UP 主空间、Apple TV 风格视频详情页与 5 分类搜索）。
   - **全链路互动闭环与 TV/HD 扫码授权**：升级 `passport-tv-login/qrcode/auth_code` 单次同时签发 `access_key` + Web Cookie，投币/三连/点赞优先走 `app.bilibili.com` + `AppSign` 根治 Web `-403`；详情页与播放器右翼评论栏状态通过 `Library.biliInteractionCache` 双向实时同步。
5. **立体空间交互动效、程序化音效与全端光学精修（`v1.0.40`）**：
   - Emby 收藏与 B 站赞/币/藏/追番/三连接入无裁切全画布 `zOffset` 悬浮 `Augment` 3D 爆发动画（双层光波 + 星芒 + 星尘 + 翻转鎏金硬币 + 三连错峰级联）与 48 kHz 程序化音效；`MakeAugmentNonTouchable()` 根治屏后柔光拦截左右翼眼控死区；退出播放器返回主页改用 `waitingBrowseWindowSettle` 消除窗口缩放卡顿；深炭黑 `ObsidianSheet` 与垂直居中光球加载。
6. **3D 蓝光原盘 ISO Seek 根修 + 4 项真机体验根修（`v1.0.40`）**：
   - `BdavDemuxer` 双 PID SSIF 二分寻址 + `4.5 MiB` DEP 余量 + 商用 Open-GOP `SPS/SEI` 随机接入点识别 + `SmbMvcBlockSource.cancelPrefetchOnSeek()` 彻底修复 3D ISO 拖进度条卡死；
   - 新增 `PendingSeekTracker` 乐观 Seek 锚定防弹回、`BandwidthMeterSampler` 全协议实时网速与 `350 ms` 防闪胶囊、媒体库刷新/排序稳定条目 Key（消除旧封面串槽位）、`SliderDragArbiter` 方向仲裁解决字幕面板滑块吞噬滚动。
7. **蓝牙键盘 / 遥控器快捷键与 B 站 90 Hz VSync 丝滑弹幕（`v1.0.39`）**：
   - 纯逻辑 `KeyboardShortcuts.kt` + `AttachKeyboardShortcutWindowBridge()` 覆盖主窗与全部 `Augment`/`BasicSheet` 子窗口，严格遵循 `hasWindowFocus()` 与三层输入法安全隔离；B 站银幕弹幕升级为 `withFrameNanos` 锁相单调时钟 + 离屏描边精灵缓存 + 有状态不追尾分轨调度。

---

## 3. 版本演进里程碑总表（`v1.0.0` → `v1.0.58`）

> 每版详尽技术细节、硬件实证与历史实拍链接请查阅 **[docs/CHANGELOG.md](docs/CHANGELOG.md)**。

| 版本 | `versionCode` | 核心里程碑 |
| --- | :---: | --- |
| **v1.0.58** | 158 | 修复 PICO OS 6.4 字幕共面闪烁/竖条缺字与 MKV 内嵌 ASS 跳转后双行重复（PR [#23](https://github.com/njzydark/PureVideo/pull/23) / Fixes [#22](https://github.com/njzydark/PureVideo/issues/22)，致谢 [@qimji](https://github.com/qimji) 详尽定位与 PICO OS 6.4.0 真机复核：字幕层 `+3.0 dp` 与银幕内弹幕 `+2.5 dp` 抗 Z-fighting 保底越过视频面与纯黑羽化遮罩、`AssSubtitleSession` 改为结构化 `ChunkDedupKey` 先去重再分配 `readOrderSeq` 并在 `seek()`/`release()` 复位半包缓冲，383 单测 · 15 `.so` 全 16 KiB · 0 新增权限） |
| **v1.0.57** | 157 | 零配置 Emby / Jellyfin 跳过片头·前情提要·片尾与社区库双源回退（PR [#19](https://github.com/njzydark/PureVideo/pull/19) & PR [#21](https://github.com/njzydark/PureVideo/pull/21)，4 级优先级融合 Jellyfin MediaSegments / Emby `MarkerType` / MKV 章节 / 匿名社区库 `IntroDB` + `TheIntroDB v2` 渐进双源合并、单源隔离缓存防局部超时毒化与 12s 自动重试、连播倒计时前静默预取下一集片头、离线已缓存元数据无阻塞补全与片尾彩蛋保护）· 进度条三层已缓冲轨道与服务端原生缩略图预览（PR [#20](https://github.com/njzydark/PureVideo/pull/20)，底控与 Mini 手势进度条 `20% / 46% / 95%` 三层已缓冲轨 / 原生按需解析 Jellyfin 10.9+ Trickplay 雪碧图、Emby `.bif` HTTP Range 单帧与 B 站 `/x/player/videoshot` 含离散格去重抗饿死 / 四锚点 `BottomCenter` 零跳动固定与银幕上方 B 站 3D 弹幕 `+Z` 浮叠压暗，378 单测 · 15 `.so` 全 16 KiB · 0 新增权限） |
| **v1.0.56** | 156 | 原生空间银幕快捷手势、变形 Mini 进度胶囊、手感微调与控制栏确定性自动收起（PR [#18](https://github.com/njzydark/PureVideo/pull/18)，全银幕双击暂停/播放与控制栏隐藏期「暂停常驻提示」开关 / 长按临时倍速 `1.5×–3.0×` 与暂停守卫 + 双向横滑无缝切进 Mini 进度条 / 水平滑动调进度彻底取消 5 分钟硬顶并支持「自适应变速」与「全片比例」双模式 / 反馈胶囊三位置自定义严格尊重设置与 B 站顶部弹幕 Z 轴倾角避让 + 48 kHz 空间微音效 / 设置页置顶实时联动纯矢量迷你影院演示窗与长按时间·滑动灵敏度·双击窗口·切进度门槛「手感微调」+ 一键恢复默认 / 根修底栏 `4.5s` 与锁屏胶囊 `3.0s` 确定性自动淡出卸载并保留 B 站双翼，344 单测 · 15 `.so` 全 16 KiB · 0 新增权限） |
| **v1.0.55** | 155 | Emby / Jellyfin 局域网 UDP `7359` 自动服务发现与空间引导集成（PR [#17](https://github.com/njzydark/PureVideo/pull/17)，独立分品牌 UDP 并发流式探测 + 全局广播与活跃 IPv4 子网定向广播 / 首包 ~22 ms 即时浮现、退出自动取消释放 Socket / 保留合法 HTTPS 反代域名与可达局域网地址、自动纠偏回环与容器内网 IP / 首次引导与添加来源门户标题下方固定 42 dp 零跳动占位胶囊，过滤已添加源、单台直达切卡预填表单、多台呼出 `ObsidianSheet` 选择器与重新扫描、手动表单同步复用发现建议）· 增强加密 `Vault` 跨版本向前兼容（安全跳过预览版遗留未知来源类型并保留原始加密记录，防止切换来源崩溃）· 隔离 Preview 独立签名私钥与直传原生 `.apk` PR 预览产物（302 单测 · 15 `.so` 全 16 KiB · 0 新增权限） |
| **v1.0.54** | 154 | B 站 HD 登录态 OAuth2 保活全面对齐社区主流（`GET /x/passport-login/oauth2/info` 主动巡检与老账号到期回填 + `POST /x/passport-login/oauth2/refresh_token` 主路径与 `api/v2` 回退，一次原子轮换 `access_key`、`refresh_token` 与 Web `SESSDATA`/`bili_jct` / 携带固定 `Buvid` 防风控头 / 旧 Web 扫码先校验 `Set-Cookie` 并同步 `Vault.commitSync` 再吊销旧票 / 全局单实例 `biliFor` 与跨实例并发互斥锁消灭游离刷新）· 根治 B 站 VOD 与直播反复重连缓冲（`IDLE_RECOVERY_BUDGET_BYTES` 2 MiB 防止内核 TCP 接收缓存绕过空闲重连、`buildAttemptOrder` 尾兜底防删主节点、`closeUpstream` 即时 `abort()`、`SLOW_REPROBE_INTERVAL_MS` 180s 锁死根除多节点 15s 切线风暴、`CdnHostHealthRegistry` 跨重建保留坏节点黑名单、对齐社区四层 CDN 排序原生官方节点优先于跨云合成兜底、`readTimeout` 放宽至 15s + `ResilientStreamLoadErrorPolicy` 快速交接、直播 `DefaultLivePlaybackSpeedControl` + `ERROR_CODE_BEHIND_LIVE_WINDOW` 原地回正与 `fmp4 → ts → flv` 多格式回退；已在 PICO 模拟器完成双进程连续真续期与 1080P60 实播验收，288 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.53** | 153 | 第三方 Emby/Jellyfin 协议兼容与 302 链式加固（PR [#14](https://github.com/njzydark/PureVideo/pull/14)，子路径反代 + `/web/index.html` 清洗 / 通配 `POST PlaybackInfo` + `DeviceProfile.Name` 同步标识 + 完整字幕声明 + 非 401 回退 `GET` / `DirectStreamUrl > 公网 Path > /stream` 3 级选链与私网 `.strm` 屏蔽 / `/Users` `403→/Users/Me` / 12 跳 + 中文 `Location` + 内存同源 CookieJar + 独立播放连接池 / Emby 0 请求跳过 UDF 探测 + 远端 MKV 字体延迟 2.5s 禁预读 + `.sup` 保护 + 字幕 CDN 凭据隔离 + 日志与离线索引脱敏 `api_key`）· 视频诊断面板升级（格式/码率/管线/硬解标注/丢帧）、高清封面解码、5 秒连播左取消右立即播放与公共浏览组件收敛（PR [#15](https://github.com/njzydark/PureVideo/pull/15)，致谢 [@Binlogo](https://github.com/Binlogo)）· Release 同级 PR 预览包与极速 Node 24 CI（PR [#16](https://github.com/njzydark/PureVideo/pull/16)，274 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.52** | 152 | 播放器空间双翼与无缝连播升级、B 站悬浮侧栏与 PGC 筛选、Emby 媒体库管理及全端细节焕新（PR [#10](https://github.com/njzydark/PureVideo/pull/10)，两翼凹面倾角与 `680–920 dp` 高度 / 统一 `← 返回` / B 站单键常驻双翼与解耦自动淡出 / 左翼顶部固定 + 全类型选集智能定位与倒序跨集保留 / 片尾 5 秒倒计时零停顿无缝连播 / 多窗片库空间提示音 / DV&HDR 激活提示防抖根修 / 48 dp 纯圆来源浮球与「热门/我的」左外侧悬浮侧栏 / `+Z` 空间水晶球下拉刷新与防卡死回弹 / 5 大 PGC 多维动态筛选 / 直播关注默认置顶 / 详情长简介空间全文浮层与重绘 `币`&五角星图标 / Emby&Jellyfin 媒体库顺序与显隐管理 / B3110 OS 6.4 眼动 Hover 圆角裁剪规范，255 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.51** | 151 | 彻底修复 B 站 20M+ 4K/8K 高码率视频频繁缓冲与快进卡顿（PR [#9](https://github.com/njzydark/PureVideo/pull/9)，移除 2 MiB 串行切片改为纯连续流 / 跨云 UPOS 镜像智能交错兜底与 302 劫持及 PCDN 降权 / `1.05×` 慢节点 `6s` 无感热切与快进即时中止旧请求 / 满缓冲空闲原地续连不误拉黑 / 全片源堆与码率自适应缓冲池 + `largeHeap` 防高网速 OOM，240 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.50** | 150 | 修复 PICO Space OS 多窗口模式应用内更新授予「允许安装未知应用」后仍提示授权、必须退出重启才能安装的死锁（PR [#8](https://github.com/njzydark/PureVideo/pull/8)，窗口获焦 + 生命周期双钩子 / `AppOpsManager` 实时感知 + 120 s 前台受限兜底轮询 / `InstallPermissionCoordinator` 单飞防重入与 SHA-256+签名全量校验 / 入口前置复检与播放中静默就绪，224 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.49** | 149 | 全新空间 2:3 电影铁盒首屏引导与来源画廊（PR [#7](https://github.com/njzydark/PureVideo/pull/7)，透视空间悬浮弧面 / 流光品牌色与空间音效 / 上次位置记忆 / `SpatialHoverEffectGroup` 根除 OS 6.4 90° 灰白四角）· 根修多窗口模式纯黑/柔暗影院僵尸 `LaunchActivity` 滞留与连续观影卡顿（全模式 `CLOSE_BROWSE` + `primary` 标签复用 + 异步关闭同步与单活守卫）· B 站详情评论统一 `ObsidianSheet` 空间浮层、修复最新排序与评论点赞爆发特效行高/裁切异常（218 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.48** | 148 | 独立影院窗与按需唤出独立片库双窗（持久化「片库唤出位置」下拉 / 左右翼自适应倾角与自动避让 / 底栏首行镜像对称）· `Eyes` 特效表面升至最高 4K 与杜比视界 Profile 5 直通修复 · 1:1 物理等距裁切 44% 柔光死区与 CaptionBar 并行自动收起 · 媒体流只读 HTTPS→HTTP 跳转 / Emby HTTP 直链认证头剥离与 `user:pass@` 当跳 Basic Auth 兼容（211 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.47** | 147 | 开源版应用内检查更新与安全直装（Pages `latest.json` + GitHub Releases 双源 / 跨版本合并更新日志 / SHA-256 与签名校验 / 顶栏零偏移空间更新微球与红点角标 / Vibe Lab 无私钥零受限权限合规隔离）· 重构「更多（⋯）」居中 `常用 \| 设置` 双页顶栏与内联实时 2D→3D 开关 · 全应用弹窗导航栈与对称 `←` 返回按钮（191 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.46** | 146 | 修复 B 站番剧短预告 / PV 时长被误放大 1000 倍问题（感谢 [@ALONELUR](https://github.com/ALONELUR) PR [#4](https://github.com/njzydark/PureVideo/pull/4)，169 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.45** | 145 | 添加 SMB 来源支持省略共享名称自动枚举服务器可见磁盘共享与 Android R8 适配（感谢 [@qijipossible](https://github.com/qijipossible) PR [#3](https://github.com/njzydark/PureVideo/pull/3)，167 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.44** | 144 | B 站多 P 选集自动滚动定位当前播放分 P（感谢 [@ALONELUR](https://github.com/ALONELUR) 首份社区 PR [#2](https://github.com/njzydark/PureVideo/pull/2)）· GitHub Release 简洁更新亮点自动提取（162 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.43** | 143 | B3110 原生 Mono2Stereo 实时 2D→3D（QNN HTP V81 + 系统播放器模型零入包自动提取 + HDR/柔光/羽化叠加 + 失败自动回退 2D）· 默认 `AMBIENT` 影院环绕声场 · 高清影院字幕排版升级（`34 sp / 96%` 纯白 SemiBold + 自动迁移）（160 单测 · 15 `.so` 全 16 KiB） |
| **v1.0.42** | 142 | B 站自带外挂字幕（人工 CC / AI）· 2D 字幕/弹幕 `0 dp` 共面景深 · 银幕上方浮空弹幕与左右柔羽渐隐（157 单测） |
| **v1.0.41** | 141 | Emby / Jellyfin 统一客户端标识（`默认 / 兼容 / 自定义`）与 7 条 HTTP/302 链路全透传（消灭裸 `okhttp/4.12.0`、`AuthReader` 跨源 302 保留 UA、WebDAV UA 规范化、B 站严格隔离）· 设置新增原位「编辑当前来源」（免重输密码、恒定 `DeviceId`）· PR 按路径过滤 CI 与可共存 Debug 测试包（155 单测） |
| **v1.0.40** | 140 | B 站完整三期空间升级（99%+ 播放稳定性 / 6 频道与直播实时弹幕 / TV/HD 扫码授权与全互动闭环）· 3D 蓝光 ISO 双 PID/Open-GOP Seek 根修 · 立体空间爆发交互动效与程序化音效 · 屏后柔光非触摸穿透修复左右翼眼控死区 · 刷新封面防串槽位 / 字幕滑块滚动仲裁 / 乐观 Seek 防回弹与实时网速胶囊（152 单测） |
| **v1.0.39** | 139 | 蓝牙键盘 / 遥控器全套快捷键（播放器 + 媒体库轻量导航 + PICO OS 6 `Augment`/`Sheet` 子窗口桥接 + 多窗口与输入法安全隔离）· B 站弹幕 90 Hz VSync 锁相单调时钟 + 离屏描边精灵缓存（97 单测） |
| **v1.0.38** | 138 | 统一底控与右侧诊断分辨率单一真相来源（`VideoResolutionTracker`）· 补齐 `8K/4K/2K/1080P/720P` 宽幅精准分档与解码缩放透明标注（92 单测） |
| **v1.0.37** | 137 | 彻底根治自动去黑边频繁闪烁与窗口跳变（2D `Eyes.kt` `36×144` FBO + 单调防抖锁死 + 重建继承；3D MVC `PureMvc.aar` 禁返 `0.0f` + `2.40:1` 吸附 + 冷却期）· 补齐非 BT.2020 PQ/HLG 原色兜底 |
| **v1.0.36** | 136 | B3110 真机 5 项实测根修：杜比视界 DM v4.0 (`BT.2020 + gamma 2.16`) 开特效走 `DV_RGBA16F + SCRGB_LINEAR`（色差降至 `~1.3/255`）· 自动暂停仅认 `TYPE_PROXIMITY` + `ACTION_SCREEN_OFF` 免疫透视多窗口误停 · Emby 主题曲 + 伪 `theme.strm` 隐藏 · 合并动画库季封面回退 + `ImageDecoder` · 5 档多密度图标 |
| **v1.0.35** | 135 | 纯黑影院定向空间幕布动效：程序化 `-Z → +Z` 极轴球体 + `PICO_BITMAP_TEXTURE_V_FLIPPED` 实现前→后包裹（`760 ms`）/ 后→前消散（`680 ms`）单 Stage 零闪过渡 |
| **v1.0.34** | 134 | 系统底部 `CaptionBarType` 随播放控制条显隐联动 · 严格串行 `NonUniformResizable → resize → 收敛 → UniformResizable` 根除窗口比例锁死空隙 |
| **v1.0.33** | 133 | 摘下头显自动暂停初版（`HeadsetPresenceMonitor` `450 ms` 防抖状态机、兼容 Media3 与 3D MVC 双引擎、全局开关与旧版 Gson 向后兼容，87 单测） |
| **v1.0.32** | 132 | 高铁/无网级离线缓存与断点续传引擎（HTTP Range 206/200 + 302 过期自动刷新 + SMB 分块续传 + 2 GiB 安全余量门禁 + 外挂字幕/海报同步缓存）· Android 15 `dataSync` 前台服务 + 系统通知栏实时进度/网速与点击深链直达「离线缓存」· 克制右上角/季行/文件行尾下载入口 + 内置零网络源 + 断网智能引流 + 已缓存优先本地秒播（85 单测） |
| **v1.0.31** | 131 | 全新 C1「双层空间光学棱镜」Display P3 3 层 3D 空间图标（3 层满精度 SDF + 主屏/窗口栏空间实拍验收）· Emby/Jellyfin `.strm` 与 302 反代 `PlaybackInfo` + 安全容器后缀起播兼容加固（80 单测） |
| **v1.0.30** | 130 | 首页 Hero 5 片精选轮播 + 氛围色同步过渡 + 竖版柔焦兜底 · 续看卡片「剩余 XX 分钟」· 顶栏超 5 库「更多 ⌄」烟熏毛玻璃自动收纳（79 单测） |
| **v1.0.29** | 129 | 全套手绘单色品牌图标（Emby/Jellyfin/B 站/WebDAV）· 启播右上角杜比/HDR/3D 激活微标 · 左侧 `304dp +26°` 多季选集浮窗 · 电影详情演职员与相似推荐 · 片头片尾一键跳过 · 搜索历史 · 文件名智能清洗 |
| **v1.0.28** | 128 | 统一 `18dp` 银白电影微章 + 实心双 D 标 + 动态 3 态空间场景图标 · 根修眼控音量弹层与 `STREAM_MUSIC` 实时双向同步 · 2D/3D 设置严格隔离 · 多版本差异卡 · Emby `ClearLogo` / `ThemeMedia` · 左侧独立选集浮窗 · B 站无限滚动与下拉刷新 · 文件列表/网格切换 |
| **v1.0.27** | 127 | 彻底重构播放器 3 层设置持久化架构（Tier 1 会话态自动重置/识别 · Tier 2 单片 `pos/audio/text` · Tier 3 全局偏好），零跨片污染 |
| **v1.0.26** | 126 | 3D MVC 原盘预热句柄零拷贝移交（`open_ms = 0`）· 播放中开关羽化/柔光 0ms 零重建热切 · `AuthReader` `256 KiB` 随机探测根治预读风暴（续播首帧提速 6×）· 3D 独立默认去黑边 |
| **v1.0.25** | 125 | 根治羽化/柔光 90° 深度空洞：透明视频显式 `depthWrite = false` + 严格分层（`-36dp` / `-0.008f` / `-0.004f`）· 永不清零物理圆角 · `PhotonGlowBitmapRenderer` 升级圆角矩形 SDF |
| **v1.0.24** | 124 | B3110 硬件攻关：纯黑影院零拷贝 `P010` 蓝噪声抖动前遮罩羽化 · `trimMarginRect` 2D 零拷贝裁切 · 杜比视界 `DV_RGBA16F` 保真 · 探针 A/B/C 硬件实证 |
| **v1.0.23** | 123 | HDR 方案 A 默认关 2D 自动去黑边保障零拷贝 + 滞回防抖 `BlackBarStabilizer` · 屏后无裁切 `Augment` Photon 柔光 · 眼控大热区滑轨与互斥浮层 |
| **v1.0.22** | 122 | 默认 HDR 切至原生直通 `PASSTHROUGH` · B3110 实证落地 GLES 3.0 `RGBA16F + SCRGB_LINEAR (0x3350)` 线性 HDR 空间特效管线，攻克 `BT2020_PQ` 暗场抬灰 |
| **v1.0.21** | 121 | B3110 HDR 直通旁路与高通 `HW_SDR_LIFT` 校准 · 底控 5 键镜像对称 + `+7°` 前倾校正 · 单 Stage 双球面零闪纯黑影院并解锁系统沉浸滑块 |
| **v1.0.20** | 120 | 全沉浸纯黑影院光学幕布平滑过渡 · 手部透视实时开关 · 播放态窗口底标 `AutomaticHide` 自动隐藏 |
| **v1.0.19** | 119 | 引用计数 `SmbSessionPool` + 4 路并行 SMB 3.1.1 流水线（峰值 `34.55 MB/s`）· 32 MiB LRU 无锁 `SmbMvcBlockSource` · OpenList WebDAV 302 与 Frame-0 自动选轨外挂字幕 |
| **v1.0.18** | 118 | 零权限 44dp 眼控进度条 · 自编译原生 `libpureass.so`（外挂/MKV 内嵌 ASS + 内嵌字体扫描）· 多编码字幕转 UTF-8 · PGS Seek 恢复 · 倍速与连播 · SMB 一级源 · SEI 3D 自动识别 |
| **v1.0.17** | 117 | 固定 `windowConstraints` + `configChanges` 根修返回黑区与重建 · 播放态 `UniformResizable` + 拖拽比例贴合 |
| **v1.0.16** | 116 | HDR/DV/HDR Vivid 硬件映射零双重映射 + BT.2390-10 MaxRGB 色准重做 · PICO 空间音频主线程绑定修复与 5.1/7.1 `AMBIENT` 环绕声 |
| **v1.0.15** | 115 | 纯净无角标海报墙收口（`resolveCardCoverOverlays`） |
| **v1.0.14** | 114 | 首页 Hero `78%` 视差延展与克制智能氛围取色漫染 |
| **v1.0.13** | 113 | 一级 Jellyfin 媒体库支持 · 电影详情页全量满窗全屏化 |
| **v1.0.12** | 112 | 移除 `swap` 持久化 · 每次打开自动识别 3D 布局与眼序 |
| **v1.0.11** | 111 | 3D `DisplayMode.STEREO` + `±15%` 视差防晕 · 3D 银幕真空间碰撞盒眼控点击 |
| **v1.0.10** | 110 | 双窗口持久化 · 四边黑边自动裁切 · `24×14` 色场与 C2 五次羽化 · 详情页保留顶栏 · 分层文档体系 |
| **v1.0.9** | 109 | 3D MVC `bdav_demuxer` PPS 修复 · `DtsHdFramer` 无损 5.1 出声 · AC-3 稳锁 `24.0 fps` · Frame-0 HDR10 映射 |
| **v1.0.8** | 108 | UI 11 项硬伤收口 · `56×56` 极简 Loading 光球 · 等高双翼与对称底控 |
| **v1.0.7** | 107 | 全端单层真通透中性烟熏光学玻璃 · `48dp` 三段悬浮顶栏 · 左翼 `+28°` 气泡侧边弹幕流 |
| **v1.0.6** | 106 | B 站大会员登录 · `BiliChunkedDataSource` 2 MiB 分片 · 4K/DV/Atmos 原位切换 · 右翼 `-20°` 原生评论 |
| **v1.0.5** | 105 | 杜比视界 Profile 8.1 解码协商与 HEVC Main10 回退 · 实时 GPU BT.2020 色调映射 |
| **v1.0.4** | 104 | 实时网速与 3 次退避自动重试 · `CustomHover` 眼控重构 · 字幕/PGS/弹幕锁定 `fittedRect` |
| **v1.0.3** | 103 | Emby 完整影视库重构（海报墙/合集/剧集季集/Hero）· 47 GiB 3D 原盘压测 |
| **v1.0.2** | 102 | `SpaceMvcEngine` v2 三阶段多线程 + 32 MiB 异步预读 + Double PBO GLES 3.0 |
| **v1.0.1** | 101 | 确立电影级深邃暗玻璃空间美学 |
| **v1.0.0** | 100 | 合入 3D MVC ISO 引擎、v3 持久化正式签名与 16 KiB 对齐生产首版 |

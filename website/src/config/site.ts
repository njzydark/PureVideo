/**
 * PureVideo 官网统一配置文件
 * ---------------------------------------------------------------------------
 * 集中管理版本号、校验值、下载外链与实录视频路径。
 * 任意外链留空 "" 时自动降级为优雅的本地安装引导态，绝无死链。
 */

export interface SiteConfig {
  readonly appName: string;
  readonly packageName: string;
  readonly version: string;
  readonly versionCode: number;
  readonly releaseDate: string;
  readonly minRequirement: {
    readonly zh: string;
    readonly en: string;
  };
  readonly apkFileName: string;
  readonly apkSize: string;
  readonly apkSha256: string;
  readonly releaseSummary?: {
    readonly zh: string;
    readonly en: string;
  };
  readonly links: {
    readonly downloadUrl: string;
    readonly githubReleasesUrl: string;
    readonly githubRepoUrl: string;
    readonly communityUrl: string;
    readonly changelogUrl: string;
    readonly feedbackUrl: string;
  };
  readonly videos: {
    /** Hero 首屏宣传片（内嵌同步音轨，留空时显示静态首页巨幕；填入路径后滚入浮起自动播放） */
    readonly heroPromoMp4: string;
    readonly heroPromoPoster: string;
    readonly photonGlowMp4: string;
    readonly photonGlowPoster: string;
  };
}

export const SITE_CONFIG: SiteConfig = {
  appName: 'PureVideo',
  packageName: 'dev.njzy.purevideo',
  version: 'v1.0.56',
  versionCode: 156,
  releaseDate: '2026-12-31',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.56-arm64-v8a.apk',
  apkSize: '52.88 MiB',
  apkSha256: 'a415135e5fbff42c5060f49e4f027604cd5f0bf862e538a64c9e65dde1b78d83',
  releaseSummary: {
    zh: '新增原生空间银幕快捷手势（双击暂停/播放与控制栏隐藏期暂停常驻提示、长按 1.5×–3.0× 临时倍速及双向横滑无缝切进度、无上限水平滑动 Mini 进度条含自适应变速与全片比例双模式、三位置胶囊与 B 站顶部弹幕 Z 轴避让及 48 kHz 微音效）；设置页新增置顶实时矢量演示窗与全套「手感微调」；根修播放底栏与锁屏胶囊确定性自动收起并保留 B 站双翼。',
    en: 'Added native spatial screen playback gestures (full-screen double-tap play/pause with optional persistent paused pill while controls are hidden, long-press 1.5x–3.0x temp speed with paused guard and seamless bidirectional speed-to-scrub breakout, uncapped horizontal Mini progress bar supporting Adaptive and Full-Duration modes, customizable HUD placement with Bilibili overhead danmaku Z-clearance, and 48 kHz micro-SFX); added a pinned live vector gesture demo & full Feel Tuning controls in Settings; fixed deterministic control-bar and lock-pill auto-hide while preserving Bilibili dual wings.',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.56/PureVideo-v1.0.56-arm64-v8a.apk',
    githubReleasesUrl: 'https://github.com/njzydark/PureVideo/releases',
    githubRepoUrl: 'https://github.com/njzydark/PureVideo',
    communityUrl: '',
    changelogUrl: 'https://github.com/njzydark/PureVideo/blob/main/docs/CHANGELOG.md',
    feedbackUrl: 'https://github.com/njzydark/PureVideo/issues',
  },
  videos: {
    heroPromoMp4: './assets/videos/hero-promo.mp4',
    heroPromoPoster: './assets/screens/library-home.webp',
    photonGlowMp4: './assets/videos/photon-glow-demo.mp4',
    photonGlowPoster: './assets/videos/photon-glow-poster.webp',
  },
};

export function hasLink(url: string): boolean {
  return url.trim().length > 0;
}

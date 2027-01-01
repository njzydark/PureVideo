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
  version: 'v1.0.58',
  versionCode: 158,
  releaseDate: '2027-01-01',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.58-arm64-v8a.apk',
  apkSize: '52.97 MiB',
  apkSha256: 'ea000e49df506b3bc965d86b9ba14b3bb6949c91c062689167ea6f5ce6328c0b',
  releaseSummary: {
    zh: '修复 PICO OS 6.4 下 2D 字幕与不透明视频平面共面导致的轻微闪烁与截图竖条缺字（为字幕层与银幕内弹幕增加肉眼无浮动感的 +3.0 dp / +2.5 dp 抗深度冲突保底）；修复 MKV 内嵌 ASS 字幕前进/后退后重复叠成两行的问题（改用规范载荷精确去重并复位跳转半包缓冲）。感谢 @qimji 详尽反馈与 PICO OS 6.4.0 真机复核。',
    en: 'Fixed coplanar Z-fighting subtitle flicker and vertical-strip text clipping on PICO OS 6.4 by adding imperceptible anti-Z-fighting floors (+3.0 dp for subtitles, +2.5 dp for on-screen danmaku); fixed duplicate stacked MKV embedded ASS lines after seeking via canonical payload deduplication and seek sample-buffer reset. Thanks to @qimji for the detailed report and PICO OS 6.4.0 device verification.',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.58/PureVideo-v1.0.58-arm64-v8a.apk',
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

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
  version: 'v1.0.57',
  versionCode: 157,
  releaseDate: '2027-01-01',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.57-arm64-v8a.apk',
  apkSize: '52.97 MiB',
  apkSha256: '75c0463edb93387f24bbd36ccdb83fc3c2f8a71816c49d4d379bb71dff571788',
  releaseSummary: {
    zh: '新增零配置 Emby / Jellyfin 跳过片头·前情提要·片尾与社区库（IntroDB & TheIntroDB v2）渐进双源回退（单源隔离缓存防局部失败、12s 自动重试、连播前静默预取下一集与离线缓存元数据无阻塞补全）；新增底控与银幕横滑 Mini 进度条三层已缓冲轨道，并原生支持 Jellyfin Trickplay、Emby .bif HTTP Range 与 B 站 videoshot 拖拽缩略图预览（零跳动 BottomCenter 锚定与银幕上方 3D 弹幕 +Z 浮叠柔暗）。',
    en: 'Added zero-config Emby/Jellyfin intro, recap, and outro skip with progressive dual-source community DB fallback (IntroDB & TheIntroDB v2 with per-source cache isolation, automatic retry, silent next-episode prefetch, and non-blocking offline metadata backfill); added a 3-layer buffered progress rail across the bottom bar and Mini scrub HUD plus server-native seekbar thumbnail previews for Jellyfin Trickplay, Emby .bif HTTP Range, and Bilibili videoshot with zero-jump BottomCenter pinning and overhead 3D danmaku +Z dimming.',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.57/PureVideo-v1.0.57-arm64-v8a.apk',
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

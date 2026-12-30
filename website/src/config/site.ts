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
  version: 'v1.0.53',
  versionCode: 153,
  releaseDate: '2026-12-30',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.53-arm64-v8a.apk',
  apkSize: '52.75 MiB',
  apkSha256: '4aeb5fbc28b4c23e9f55040745e032b84e3369f701b87611aa9f6d86fb77bb5a',
  releaseSummary: {
    zh: '全面加固第三方 Emby/Jellyfin 兼容与 302 播放链路（支持反代子路径、通配 POST PlaybackInfo、12 跳重定向与中文 Location、内存同源 Cookie、Emby 已知容器 0 请求跳过 UDF 探测、二进制 PGS 保护与凭据/密钥隔离）；右翼视频诊断新增编码、码率、硬解与丢帧统计，升级高清封面解码与 5 秒连播按钮交互，并引入 Release 同级 PR 预览包与极速 Node 24 CI。',
    en: 'Hardened third-party Emby/Jellyfin compatibility and 302 playback (reverse-proxy subpaths, wildcard POST PlaybackInfo with aligned client identity, 12-hop & UTF-8 Location redirects, origin-scoped memory cookies, zero-request Emby UDF probe skip, binary PGS protection, and strict subtitle/offline key hygiene); enriched right-wing video diagnostics with codec, bitrate, HW/SW decoder, and dropped frames; upgraded HD cover decoding, 5s auto-next layout, and Release-grade PR preview APKs on an accelerated Node 24 CI.',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.53/PureVideo-v1.0.53-arm64-v8a.apk',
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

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
  version: 'v1.0.54',
  versionCode: 154,
  releaseDate: '2026-12-30',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.54-arm64-v8a.apk',
  apkSize: '52.77 MiB',
  apkSha256: '950a71e7090822a863800e29685be12a4bc02b8ed931c188e6876a072b05a703',
  releaseSummary: {
    zh: '全面升级 B 站 Android HD 登录态 OAuth2 保活（对齐社区主流采用 oauth2/info 主动巡检与 x/passport-login/oauth2/refresh_token 原子双续期、同步落盘 Vault 与跨实例并发互斥锁）；根治 B 站视频与直播反复重连缓冲（修复内核 TCP 缓存绕过空闲续连、消除多节点 15 秒切线风暴、回归官方原生节点优先、直播自动追帧与原地回正并保留 fmp4→ts→flv 多格式降级）。',
    en: 'Upgraded Bilibili Android HD session keep-alive to align with mainstream clients (proactive oauth2/info checks, atomic x/passport-login/oauth2/refresh_token rotation with api/v2 fallback, synchronous Vault commits, and per-source mutex locking); eliminated Bilibili VOD and live reconnect/buffering loops (kernel TCP buffer idle-reconnect fix, 180s anti-ping-pong slow-node lock, official CDN priority over cross-vendor fallbacks, 15s read timeout, live catch-up speed control, in-place BEHIND_LIVE_WINDOW recovery, and fmp4→ts→flv failover).',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.54/PureVideo-v1.0.54-arm64-v8a.apk',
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

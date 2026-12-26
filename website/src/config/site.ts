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
  version: 'v1.0.48',
  versionCode: 148,
  releaseDate: '2026-12-27',
  minRequirement: {
    zh: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
    en: 'PICO Space Pro (B3110) · PICO OS 6.3+ · Android API 35 (arm64-v8a)',
  },
  apkFileName: 'PureVideo-v1.0.48-arm64-v8a.apk',
  apkSize: '52.55 MiB',
  apkSha256: '9868c8706e34ac9f16dec2d8bfae0d49ffd46e5a216cc800d584451fb8b00d8d',
  releaseSummary: {
    zh: '新增独立影院窗与按需唤出独立片库双窗体验（持久化唤出位置下拉、翼板避让与窄竖屏自适应倾角）；修复开启空间特效时 4K 表面降采与杜比视界 Profile 5 直通误转 SDR；1:1 无损裁切 44% 柔光透明死区缩近系统底栏；兼容公益 / 302 Emby HTTPS→HTTP 媒体直链与 user:pass@ 自动转当跳 Basic 认证。',
    en: 'Added an independent Cinema window with on-demand Browse recall (persistent placement picker, wing avoidance & adaptive portrait wing yaw), raised Eyes spatial-effect surfaces to 4K and fixed Dolby Vision Profile 5 passthrough, trimmed 44% invisible PhotonGlow dead air with 1:1 optical equivalence to bring the system CaptionBar closer, and added read-only HTTPS-to-HTTP media redirect & hop-scoped Basic Auth support for 302/STRM streams.',
  },
  links: {
    downloadUrl: 'https://github.com/njzydark/PureVideo/releases/download/v1.0.48/PureVideo-v1.0.48-arm64-v8a.apk',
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

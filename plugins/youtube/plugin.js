/**
 * PureVideo Dynamic JS Plugin — YouTube v1.3.4 (Plugin API v1)
 *
 * 100% standalone JavaScript plugin executed inside PureVideo's sandboxed QuickJS-ng runtime:
 * - Zero hardcoded third-party OAuth secrets:
 *     1) Default Phone QR / Device Code OAuth (`device_code`): dynamically extracts YouTube TV's
 *        public OAuth client config from `https://www.youtube.com/tv` + TV JS bundle, requests
 *        `oauth2.googleapis.com/device/code`, polls `oauth2.googleapis.com/token`, persists tokens
 *        in Vault-encrypted `purevideo.storage`, and silently refreshes before expiry.
 *     2) Alternate Secure WebView login (`webview`): `FLAG_SECURE` + `SAPISIDHASH` cookie sync.
 *     3) Guest mode: full long-range 4K HDR playback via real BotGuard `PoToken` + Media3 SABR.
 * - Recommendations (swap-batch refresh preserving scroll/list on error or empty), Search, Channel,
 *   Detail (HD cover, creator chip, full description, related videos), Personal Left Rail
 *   (History with resume progress, Subscriptions + Subscribed Channels, Watch Later)
 * - 4K HDR10/HLG multi-codec playback (AV1 / VP9 / H.264 + Opus / AAC), Media3 UMP/SABR + direct
 *   dual-stream + live HLS waterfall, official WebVTT captions, and authenticated watchtime sync
 */
(function (global) {
  "use strict";

  var ORIGIN = "https://www.youtube.com";
  var INNERTUBE_BASE = ORIGIN + "/youtubei/v1";
  var OAUTH_DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code";
  var OAUTH_TOKEN_URL = "https://oauth2.googleapis.com/token";
  var OAUTH_DEFAULT_SCOPE =
    "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content";
  var OAUTH_DEVICE_GRANT_TYPE = "urn:ietf:params:oauth:grant-type:device_code";
  var WAA_REQUEST_KEY = "O43z0dpjhgX20SCx4KAo";
  // Extracted dynamically at runtime from YouTube's own base.js ("X-Goog-Api-Key", "...") — zero hardcoded keys in repo
  var waaApiKeyCache = "";
  var WAA_CREATE_URLS = [
    ORIGIN + "/api/jnn/v1/Create",
    "https://jnn-pa.googleapis.com/$rpc/google.internal.waa.v1.Waa/Create"
  ];
  var WAA_GENIT_URLS = [
    ORIGIN + "/api/jnn/v1/GenerateIT",
    "https://jnn-pa.googleapis.com/$rpc/google.internal.waa.v1.Waa/GenerateIT"
  ];

  var TVHTML5_CLIENT = {
    clientName: "TVHTML5",
    clientVersion: "7.20261220.19.00",
    clientNameId: "7",
    hl: "zh-CN",
    gl: "US",
    userAgent: "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
  };
  var WEB_CLIENT = {
    clientName: "WEB",
    clientVersion: "2.20260417.01.00",
    clientNameId: "1",
    hl: "zh-CN",
    gl: "US",
    utcOffsetMinutes: 480,
    userAgent:
      "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
  };
  var MWEB_CLIENT = {
    clientName: "MWEB",
    clientVersion: "2.20260417.01.00",
    clientNameId: "2",
    hl: "zh-CN",
    gl: "US",
    utcOffsetMinutes: 480,
    userAgent:
      "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
  };
  var ANDROID_VR_CLIENT = {
    clientName: "ANDROID_VR",
    clientVersion: "1.62.27",
    clientNameId: "28",
    androidSdkVersion: 32,
    deviceMake: "Oculus",
    deviceModel: "Quest 3",
    osName: "Android",
    osVersion: "12L",
    hl: "zh-CN",
    gl: "US",
    userAgent:
      "com.google.android.apps.youtube.vr.oculus/1.62.27 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"
  };
  var IOS_CLIENT = {
    clientName: "IOS",
    clientVersion: "20.10.4",
    clientNameId: "5",
    deviceMake: "Apple",
    deviceModel: "iPhone16,2",
    osName: "iPhone",
    osVersion: "18.3.2.22D82",
    hl: "zh-CN",
    gl: "US",
    userAgent:
      "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)"
  };

  var STORAGE_OAUTH = "yt_oauth_json";
  var STORAGE_COOKIES = "yt_cookies_json";
  var STORAGE_ACCOUNT = "yt_account_json";
  var STORAGE_VISITOR = "yt_visitor_data";
  var STORAGE_POT_CACHE = "yt_pot_cache_json";

  var playbackReportedCpn = {};
  var lastReportedWatchSec = {};

  // Warm in-memory caches for TV OAuth client extraction, watch-page config, base.js solver & BotGuard PoToken minter
  var tvOAuthClientCache = null; // { clientId, clientSecret, scope, clientVersion, tvJsUrl, fetchedAtMs }
  var pendingDeviceAuthSessions = {}; // sessionId -> { deviceCode, clientId, clientSecret, intervalMs, expiresAtMs, verificationUrl, userCode, deviceId }
  var oauthSessionExpired = false;
  var webCtxCache = null; // { clientVersion, sts, jsUrl, dataSyncId, fetchedAtMs }
  var baseJsSolverCache = null; // { jsUrl, mode, solveN, solveSig }
  var interpJsCache = {}; // url -> interpreter JS code
  var nParamMemo = {};
  var bgMinterState = {
    ready: false,
    expiresAtMs: 0,
    tokensById: {} // identifier -> { token, expiresAtMs }
  };

  // ---------------------------------------------------------------------------
  // Storage & Auth Helpers (Dynamic TV OAuth Device Code + WebView SAPISIDHASH)
  // ---------------------------------------------------------------------------

  function readJsonStorage(key) {
    try {
      var raw = purevideo.storage.get(key);
      return raw ? JSON.parse(raw) : null;
    } catch (e) {
      return null;
    }
  }

  function writeJsonStorage(key, obj) {
    if (obj == null) {
      purevideo.storage.remove(key);
    } else {
      purevideo.storage.set(key, JSON.stringify(obj));
    }
  }

  function safeJsonParse(raw) {
    if (!raw || typeof raw !== "string") return null;
    try {
      return JSON.parse(raw);
    } catch (e) {
      return null;
    }
  }

  function recordDiag(event, fields) {
    try {
      if (purevideo.log && typeof purevideo.log.diag === "function") {
        purevideo.log.diag(event, fields || {});
      }
    } catch (e) {}
  }

  function getOAuthRecord() {
    var rec = readJsonStorage(STORAGE_OAUTH);
    return rec && typeof rec === "object" ? rec : null;
  }

  function hasOAuthCredentials(rec) {
    var r = rec || getOAuthRecord();
    return !!(r && (r.accessToken || r.refreshToken));
  }

  function getCookiesMap() {
    var map = readJsonStorage(STORAGE_COOKIES);
    return map && typeof map === "object" ? map : {};
  }

  function getSapisid(cookies) {
    return (
      cookies["SAPISID"] ||
      cookies["__Secure-3PAPISID"] ||
      cookies["__Secure-1PAPISID"] ||
      ""
    );
  }

  function isLoggedInCookies(cookies) {
    return !!getSapisid(cookies);
  }

  function getAuthMode() {
    if (hasOAuthCredentials()) return "oauth";
    if (isLoggedInCookies(getCookiesMap())) return "webview";
    return "guest";
  }

  function isAuthenticated() {
    return getAuthMode() !== "guest";
  }

  function buildCookieHeader(cookies) {
    var keys = Object.keys(cookies);
    var parts = [];
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = cookies[k];
      if (k && v != null && String(v).length > 0) {
        parts.push(k + "=" + String(v));
      }
    }
    return parts.join("; ");
  }

  function buildSapisidHash(sapisid, origin) {
    var ts = Math.floor(Date.now() / 1000);
    var digest = purevideo.crypto.sha1Hex(ts + " " + sapisid + " " + (origin || ORIGIN));
    return "SAPISIDHASH " + ts + "_" + digest;
  }

  function getVisitorData() {
    return purevideo.storage.get(STORAGE_VISITOR) || "";
  }

  function saveVisitorDataFromResponse(json) {
    var vd = json && json.responseContext && json.responseContext.visitorData;
    if (typeof vd === "string" && vd.length > 8) {
      purevideo.storage.set(STORAGE_VISITOR, vd);
    }
  }

  function resolveAbsoluteYoutubeUrl(rawUrl) {
    if (!rawUrl || typeof rawUrl !== "string") return "";
    var clean = rawUrl.replace(/\\\//g, "/").trim();
    if (clean.indexOf("//") === 0) return "https:" + clean;
    if (clean.indexOf("/") === 0) return ORIGIN + clean;
    return clean;
  }

  /**
   * Dynamically extracts YouTube TV's public OAuth client_id & client_secret from
   * `https://www.youtube.com/tv` + its referenced TV JS bundle (zero hardcoded secrets).
   */
  function extractTvOAuthClient(forceRefresh) {
    var now = Date.now();
    if (
      !forceRefresh &&
      tvOAuthClientCache &&
      tvOAuthClientCache.clientId &&
      tvOAuthClientCache.clientSecret &&
      now - tvOAuthClientCache.fetchedAtMs < 6 * 60 * 60 * 1000
    ) {
      return tvOAuthClientCache;
    }

    var tvHeaders = {
      "User-Agent": TVHTML5_CLIENT.userAgent,
      "Accept-Language": "en-US,en;q=0.9,zh-CN;q=0.8"
    };
    var htmlResp = purevideo.http.get(ORIGIN + "/tv", tvHeaders);
    if (!htmlResp || !htmlResp.ok || !htmlResp.body) {
      throw new Error("无法加载 YouTube TV 登录页 (HTTP " + (htmlResp ? htmlResp.status : 0) + ")");
    }
    var html = htmlResp.body;

    var liveTvVer = TVHTML5_CLIENT.clientVersion;
    var mVer = /"INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"/.exec(html);
    if (mVer && mVer[1]) {
      liveTvVer = mVer[1];
      TVHTML5_CLIENT.clientVersion = liveTvVer;
    }
    var tvJsUrl = "";
    var mTvJs = /"jsUrl"\s*:\s*"([^"]+)"/.exec(html);
    if (mTvJs && mTvJs[1]) {
      tvJsUrl = resolveAbsoluteYoutubeUrl(mTvJs[1]);
    }

    // Discover candidate TV app JS bundles (primary: `/s/_/kabuki/_/js/.../m=base`, fallback: script tags)
    var candidates = [];
    function pushCandidate(u) {
      var abs = resolveAbsoluteYoutubeUrl(u);
      if (abs && abs.indexOf("https://") === 0 && candidates.indexOf(abs) < 0) {
        candidates.push(abs);
      }
    }

    var kabukiRe = /["']((?:https:\/\/www\.youtube\.com)?\/s\/_\/kabuki\/_\/js\/[^"'\s]+)["']/g;
    var mKab;
    while ((mKab = kabukiRe.exec(html)) !== null) {
      pushCandidate(mKab[1]);
    }
    var scriptSrcRe = /<script[^>]+src=["']([^"']+)["']/gi;
    var mScr;
    while ((mScr = scriptSrcRe.exec(html)) !== null) {
      if (mScr[1] && mScr[1].indexOf("player") < 0) {
        pushCandidate(mScr[1]);
      }
    }
    var genericJsRe = /["']((?:https:\/\/www\.youtube\.com)?\/s\/[^"'\s]+\.js(?:\?[^"'\s]*)?)["']/g;
    var mGen;
    while ((mGen = genericJsRe.exec(html)) !== null) {
      if (mGen[1] && mGen[1].indexOf("tv-player") < 0) {
        pushCandidate(mGen[1]);
      }
    }

    var extractedId = "";
    var extractedSecret = "";
    var extractedScope = OAUTH_DEFAULT_SCOPE;

    function scanForOAuthPair(text) {
      if (!text || text.indexOf(".apps.googleusercontent.com") < 0) return false;
      // Primary: `{clientId:"...apps.googleusercontent.com",<secretProp>:"..."}` (YouTube TV kabuki bundle)
      var m1 = /clientId\s*:\s*["']([0-9]+-[a-zA-Z0-9_]+\.apps\.googleusercontent\.com)["']\s*,\s*[a-zA-Z0-9_$]+\s*:\s*["']([a-zA-Z0-9_-]{16,64})["']/.exec(text);
      if (m1 && m1[1] && m1[2]) {
        extractedId = m1[1];
        extractedSecret = m1[2];
      } else {
        // Fallback: explicit client_id / client_secret or reversed property order
        var m2 = /(?:client_id|clientId)\s*[:=]\s*["']([0-9]+-[a-zA-Z0-9_]+\.apps\.googleusercontent\.com)["'][^;{}]{0,180}(?:client_secret|clientSecret|[a-zA-Z0-9_$]{1,12})\s*[:=]\s*["']([a-zA-Z0-9_-]{16,64})["']/.exec(text);
        if (m2 && m2[1] && m2[2]) {
          extractedId = m2[1];
          extractedSecret = m2[2];
        }
      }
      if (extractedId && extractedSecret) {
        var mScope = /scopes\s*:\s*["']([^"']*gdata\.youtube\.com[^"']*)["']/.exec(text);
        if (mScope && mScope[1]) {
          extractedScope = mScope[1].trim();
        }
        return true;
      }
      return false;
    }

    // Check inline HTML first, then fetched TV JS bundles
    if (!scanForOAuthPair(html)) {
      for (var i = 0; i < candidates.length && i < 6; i++) {
        try {
          var jsResp = purevideo.http.get(candidates[i], tvHeaders);
          if (jsResp && jsResp.ok && jsResp.body && scanForOAuthPair(jsResp.body)) {
            break;
          }
        } catch (eBundle) {
          purevideo.log.warn("TV bundle fetch skipped: " + String(eBundle));
        }
      }
    }

    if (!extractedId || !extractedSecret) {
      throw new Error("未能从 YouTube TV 动态解析设备码授权参数，请改用网页登录");
    }

    purevideo.log.info(
      "TV OAuth client extracted cidLen=" + extractedId.length +
      " secLen=" + extractedSecret.length +
      " tvVer=" + liveTvVer
    );
    tvOAuthClientCache = {
      clientId: extractedId,
      clientSecret: extractedSecret,
      scope: extractedScope || OAUTH_DEFAULT_SCOPE,
      clientVersion: liveTvVer,
      tvJsUrl: tvJsUrl,
      fetchedAtMs: now
    };
    return tvOAuthClientCache;
  }

  /**
   * Ensures a valid OAuth access_token is available, silently refreshing via refresh_token
   * when within 120 seconds of expiry. Clears credentials safely on `invalid_grant`.
   */
  function ensureOAuthAccessToken(forceRefresh) {
    var rec = getOAuthRecord();
    if (!rec) return "";
    var now = Date.now();
    if (!forceRefresh && rec.accessToken && rec.expiresAtMs && rec.expiresAtMs > now + 120000) {
      return rec.accessToken;
    }
    if (!rec.refreshToken) {
      if (rec.accessToken && rec.expiresAtMs && rec.expiresAtMs > now) {
        return rec.accessToken;
      }
      purevideo.storage.remove(STORAGE_OAUTH);
      purevideo.storage.remove(STORAGE_ACCOUNT);
      oauthSessionExpired = true;
      return "";
    }

    var clientId = rec.clientId || "";
    var clientSecret = rec.clientSecret || "";
    if (!clientId || !clientSecret) {
      try {
        var tvCfg = extractTvOAuthClient(false);
        clientId = tvCfg.clientId;
        clientSecret = tvCfg.clientSecret;
      } catch (eCfg) {
        purevideo.log.warn("OAuth refresh client lookup failed: " + String(eCfg));
        return rec.accessToken && rec.expiresAtMs > now ? rec.accessToken : "";
      }
    }

    for (var attempt = 0; attempt < 2; attempt++) {
      try {
        var resp = purevideo.http.postJson(
          OAUTH_TOKEN_URL,
          {
            client_id: clientId,
            client_secret: clientSecret,
            refresh_token: rec.refreshToken,
            grant_type: "refresh_token"
          },
          {
            "User-Agent": TVHTML5_CLIENT.userAgent,
            "Accept": "application/json"
          }
        );
        var data = (resp && resp.json) || safeJsonParse(resp && resp.body);
        if (resp && resp.ok && data && data.access_token) {
          var expiresInSec = parseInt(data.expires_in || "3600", 10) || 3600;
          var updated = {
            accessToken: String(data.access_token),
            refreshToken: data.refresh_token ? String(data.refresh_token) : rec.refreshToken,
            expiresAtMs: Date.now() + expiresInSec * 1000,
            tokenType: data.token_type || rec.tokenType || "Bearer",
            scope: data.scope || rec.scope || OAUTH_DEFAULT_SCOPE,
            clientId: clientId,
            clientSecret: clientSecret,
            deviceId: rec.deviceId || ""
          };
          writeJsonStorage(STORAGE_OAUTH, updated);
          oauthSessionExpired = false;
          purevideo.log.info("OAuth access_token refreshed ttlSec=" + expiresInSec);
          recordDiag("oauth_refresh", {
            ok: true,
            force: !!forceRefresh,
            http: resp.status,
            ttlSec: expiresInSec,
            attempt: attempt + 1
          });
          return updated.accessToken;
        }
        var errCode = data && data.error ? String(data.error) : "";
        if (
          errCode === "invalid_grant" ||
          errCode === "unauthorized_client" ||
          errCode === "invalid_client" ||
          (resp && (resp.status === 400 || resp.status === 401) && errCode)
        ) {
          purevideo.log.warn("OAuth refresh invalidated err=" + errCode + "; falling back to guest");
          recordDiag("oauth_refresh", {
            ok: false,
            force: !!forceRefresh,
            http: resp ? resp.status : 0,
            err: errCode,
            expired: true,
            attempt: attempt + 1
          });
          purevideo.storage.remove(STORAGE_OAUTH);
          purevideo.storage.remove(STORAGE_ACCOUNT);
          purevideo.storage.remove(STORAGE_POT_CACHE);
          purevideo.storage.remove(STORAGE_VISITOR);
          webCtxCache = null;
          bgMinterState.tokensById = {};
          oauthSessionExpired = true;
          return "";
        }
        recordDiag("oauth_refresh", {
          ok: false,
          force: !!forceRefresh,
          http: resp ? resp.status : 0,
          err: errCode || "http_error",
          expired: false,
          attempt: attempt + 1
        });
      } catch (eRef) {
        purevideo.log.warn("OAuth refresh transient error (attempt " + (attempt + 1) + "): " + String(eRef));
        recordDiag("oauth_refresh", {
          ok: false,
          force: !!forceRefresh,
          err: String(eRef).slice(0, 120),
          expired: false,
          attempt: attempt + 1
        });
      }
    }

    return !forceRefresh && rec.accessToken && rec.expiresAtMs && rec.expiresAtMs > now ? rec.accessToken : "";
  }

  function buildInnertubeHeaders(clientSpec, includeAuth, forceTokenRefresh) {
    var isTv = clientSpec && clientSpec.clientName === "TVHTML5";
    var mode = includeAuth !== false ? getAuthMode() : "guest";
    var headers = {
      "User-Agent": clientSpec.userAgent,
      "Origin": ORIGIN,
      "Referer": isTv ? ORIGIN + "/tv" : ORIGIN + "/",
      "Accept-Language": "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7",
      "X-YouTube-Client-Name": clientSpec.clientNameId,
      "X-YouTube-Client-Version": clientSpec.clientVersion
    };
    // Per SmartTube / yt-dlp best practices: authenticated TVHTML5 OAuth requests identify the
    // user solely via Authorization Bearer; attaching an anonymous WEB visitorData causes session
    // mismatches and triggers LOGIN_REQUIRED.
    if (mode !== "oauth") {
      var vd = getVisitorData();
      if (vd) {
        headers["X-Goog-Visitor-Id"] = vd;
      }
    }
    if (includeAuth !== false) {
      if (mode === "oauth") {
        var accessToken = ensureOAuthAccessToken(!!forceTokenRefresh);
        if (accessToken) {
          headers["Authorization"] = "Bearer " + accessToken;
        }
      } else if (mode === "webview") {
        var cookies = getCookiesMap();
        var cookieStr = buildCookieHeader(cookies);
        if (cookieStr) {
          headers["Cookie"] = cookieStr;
        }
        var sapisid = getSapisid(cookies);
        if (sapisid) {
          headers["Authorization"] = buildSapisidHash(sapisid, ORIGIN);
          headers["X-Origin"] = ORIGIN;
          headers["X-Goog-AuthUser"] = "0";
        }
      }
    }
    return headers;
  }

  function buildInnertubeContext(clientSpec, includeAuth) {
    var clientObj = {
      clientName: clientSpec.clientName,
      clientVersion: clientSpec.clientVersion,
      hl: clientSpec.hl || "zh-CN",
      gl: clientSpec.gl || "US"
    };
    if (clientSpec.utcOffsetMinutes != null) clientObj.utcOffsetMinutes = clientSpec.utcOffsetMinutes;
    if (clientSpec.androidSdkVersion != null) clientObj.androidSdkVersion = clientSpec.androidSdkVersion;
    if (clientSpec.deviceMake) clientObj.deviceMake = clientSpec.deviceMake;
    if (clientSpec.deviceModel) clientObj.deviceModel = clientSpec.deviceModel;
    if (clientSpec.osName) clientObj.osName = clientSpec.osName;
    if (clientSpec.osVersion) clientObj.osVersion = clientSpec.osVersion;
    var mode = includeAuth !== false ? getAuthMode() : "guest";
    if (mode !== "oauth") {
      var vd = getVisitorData();
      if (vd) clientObj.visitorData = vd;
    }
    return {
      client: clientObj,
      user: { lockedSafetyMode: false },
      request: { useSsl: true }
    };
  }

  function innertubePost(endpoint, payload, clientSpec, includeAuth) {
    var spec = clientSpec || WEB_CLIENT;
    var body = Object.assign({ context: buildInnertubeContext(spec, includeAuth) }, payload || {});
    var url = INNERTUBE_BASE + "/" + endpoint + "?prettyPrint=false";
    var resp = purevideo.http.postJson(url, body, buildInnertubeHeaders(spec, includeAuth, false));
    // If OAuth Bearer returns HTTP 401, attempt one silent refresh and retry cleanly
    if (
      resp &&
      resp.status === 401 &&
      includeAuth !== false &&
      getAuthMode() === "oauth"
    ) {
      var refreshed = ensureOAuthAccessToken(true);
      if (refreshed) {
        resp = purevideo.http.postJson(url, body, buildInnertubeHeaders(spec, includeAuth, false));
      }
    }
    if (!resp || !resp.ok || !resp.json) {
      var code = resp ? resp.status : 0;
      var errObj = (resp && resp.json) || safeJsonParse(resp && resp.body);
      var apiMsg =
        errObj && errObj.error && errObj.error.message
          ? " · " + String(errObj.error.message).slice(0, 120)
          : "";
      throw new Error("YouTube 接口请求失败 (HTTP " + code + apiMsg + ")");
    }
    // Never let unauthenticated WEB helper requests (getDetail/comments/liveChat) pollute
    // global STORAGE_VISITOR while a user session is active.
    if (includeAuth !== false || getAuthMode() === "guest") {
      saveVisitorDataFromResponse(resp.json);
    }
    return resp.json;
  }

  function innertubeAuthBrowse(endpoint, payload) {
    var mode = getAuthMode();
    if (mode === "oauth") {
      // YouTube TV OAuth Bearer tokens belong to TVHTML5 (WEB rejects TV Bearer with HTTP 400)
      return innertubePost(endpoint, payload, TVHTML5_CLIENT, true);
    }
    return innertubePost(endpoint, payload, WEB_CLIENT, true);
  }

  // ---------------------------------------------------------------------------
  // Text, Duration & Thumbnail Parsers
  // ---------------------------------------------------------------------------

  function readText(node) {
    if (!node) return "";
    if (typeof node === "string") return node;
    if (typeof node.simpleText === "string") return node.simpleText;
    if (Array.isArray(node.runs)) {
      var s = "";
      for (var i = 0; i < node.runs.length; i++) {
        if (node.runs[i] && typeof node.runs[i].text === "string") {
          s += node.runs[i].text;
        }
      }
      return s;
    }
    if (typeof node.content === "string") return node.content;
    return "";
  }

  function parseClockDurationMs(text) {
    if (!text) return 0;
    var clean = String(text).trim();
    if (!/^\d+(:\d{1,2}){1,2}$/.test(clean)) return 0;
    var parts = clean.split(":");
    var sec = 0;
    for (var i = 0; i < parts.length; i++) {
      sec = sec * 60 + (parseInt(parts[i], 10) || 0);
    }
    return sec * 1000;
  }

  function normalizeThumbUrl(url) {
    if (!url || typeof url !== "string") return "";
    if (url.indexOf("//") === 0) return "https:" + url;
    return url;
  }

  function upgradeAvatarUrl(url) {
    var norm = normalizeThumbUrl(url);
    if (!norm) return "";
    if (/ggpht\.com|googleusercontent\.com/i.test(norm)) {
      return norm.replace(/=s\d+(-[a-z0-9-]+)?$/i, "=s240-c-k-c0x00ffffff-no-rj");
    }
    return norm;
  }

  function pickBestThumb(thumbnailObj, videoId) {
    var list = thumbnailObj && Array.isArray(thumbnailObj.thumbnails) ? thumbnailObj.thumbnails : [];
    var best = "";
    var bestWidth = -1;
    for (var i = 0; i < list.length; i++) {
      var t = list[i];
      if (t && t.url) {
        var w = t.width || 0;
        if (w >= bestWidth) {
          bestWidth = w;
          best = t.url;
        }
      }
    }
    if (best) return normalizeThumbUrl(best);
    return videoId ? "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg" : "";
  }

  function hdCardCoverUrl(videoId, fallback, isLive) {
    if (!videoId) return fallback || "";
    var liveSuffix = isLive && fallback && fallback.indexOf("_live.jpg") >= 0 ? "_live" : "";
    return "https://i.ytimg.com/vi/" + videoId + "/hq720" + liveSuffix + ".jpg";
  }

  function hdCoverUrl(videoId, fallback, isLive) {
    if (!videoId) return fallback || "";
    var liveSuffix = isLive && fallback && fallback.indexOf("_live.jpg") >= 0 ? "_live" : "";
    return "https://i.ytimg.com/vi/" + videoId + "/maxresdefault" + liveSuffix + ".jpg";
  }

  function extractProgressMs(renderer, durationMs) {
    var overlays = Array.isArray(renderer.thumbnailOverlays) ? renderer.thumbnailOverlays : [];
    for (var i = 0; i < overlays.length; i++) {
      var resume = overlays[i] && overlays[i].thumbnailOverlayResumePlaybackRenderer;
      if (resume && typeof resume.percentDurationWatched === "number" && durationMs > 0) {
        var pct = resume.percentDurationWatched;
        if (pct > 0 && pct < 98) {
          return Math.floor((durationMs * pct) / 100);
        }
      }
    }
    var nav = renderer.navigationEndpoint && renderer.navigationEndpoint.watchEndpoint;
    if (nav && typeof nav.startTimeSeconds === "number" && nav.startTimeSeconds > 0) {
      return Math.floor(nav.startTimeSeconds * 1000);
    }
    return 0;
  }

  function extractDurationMs(renderer) {
    var text = readText(renderer.lengthText);
    var ms = parseClockDurationMs(text);
    if (ms > 0) return ms;
    var overlays = Array.isArray(renderer.thumbnailOverlays) ? renderer.thumbnailOverlays : [];
    for (var i = 0; i < overlays.length; i++) {
      var ts = overlays[i] && overlays[i].thumbnailOverlayTimeStatusRenderer;
      if (ts) {
        ms = parseClockDurationMs(readText(ts.text));
        if (ms > 0) return ms;
      }
    }
    return 0;
  }

  function isLiveRenderer(renderer) {
    var badges = Array.isArray(renderer.badges) ? renderer.badges : [];
    for (var i = 0; i < badges.length; i++) {
      var b = badges[i] && badges[i].metadataBadgeRenderer;
      if (b && (b.style === "BADGE_STYLE_TYPE_LIVE_NOW" || /LIVE|直播/i.test(b.label || ""))) {
        return true;
      }
    }
    var overlays = Array.isArray(renderer.thumbnailOverlays) ? renderer.thumbnailOverlays : [];
    for (var j = 0; j < overlays.length; j++) {
      var ts = overlays[j] && overlays[j].thumbnailOverlayTimeStatusRenderer;
      if (ts && ts.style === "LIVE") return true;
    }
    return false;
  }

  function parseVideoRenderer(r) {
    if (!r || typeof r !== "object" || !r.videoId) return null;
    var videoId = String(r.videoId);
    var title = readText(r.title) || readText(r.headline);
    if (!title) return null;
    var authorName =
      readText(r.ownerText) ||
      readText(r.shortBylineText) ||
      readText(r.longBylineText) ||
      "";
    var authorMid = "";
    var bylineRuns =
      (r.ownerText && r.ownerText.runs) ||
      (r.shortBylineText && r.shortBylineText.runs) ||
      (r.longBylineText && r.longBylineText.runs) ||
      [];
    for (var i = 0; i < bylineRuns.length; i++) {
      var ep = bylineRuns[i] && bylineRuns[i].navigationEndpoint;
      if (ep && ep.browseEndpoint && ep.browseEndpoint.browseId) {
        authorMid = ep.browseEndpoint.browseId;
        break;
      }
    }
    var authorAvatar = "";
    var chThumb =
      (r.channelThumbnailSupportedRenderers &&
        r.channelThumbnailSupportedRenderers.channelThumbnailWithLinkRenderer &&
        r.channelThumbnailSupportedRenderers.channelThumbnailWithLinkRenderer.thumbnail) ||
      r.channelThumbnail;
    if (chThumb) authorAvatar = upgradeAvatarUrl(pickBestThumb(chThumb, ""));

    var views = readText(r.shortViewCountText) || readText(r.viewCountText);
    var published = readText(r.publishedTimeText);
    var durationMs = extractDurationMs(r);
    var progressMs = extractProgressMs(r, durationMs);
    var live = isLiveRenderer(r);
    var origArt = pickBestThumb(r.thumbnail, videoId);
    var cardArt = hdCardCoverUrl(videoId, origArt, live);
    var subParts = [];
    if (authorName) subParts.push(authorName);
    if (live) subParts.push("直播中");
    else if (views) subParts.push(views);
    if (published) subParts.push(published);

    return {
      id: videoId,
      name: title,
      art: cardArt,
      artFallback: origArt || ("https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg"),
      banner: hdCoverUrl(videoId, origArt, live),
      subtitle: subParts.join(" · "),
      note: readText(r.descriptionSnippet),
      duration: durationMs,
      progress: progressMs,
      itemType: live ? "Live" : "Video",
      authorName: authorName,
      authorAvatar: authorAvatar,
      authorMid: authorMid,
      viewText: views,
      badge: live ? "LIVE" : ""
    };
  }

  function parseLockupViewModel(lockup, includeChannels) {
    if (!lockup || typeof lockup !== "object") return null;
    var ct = lockup.contentType || "";
    var meta = lockup.metadata && lockup.metadata.lockupMetadataViewModel;
    var title = meta && meta.title ? readText(meta.title) : "";
    if (!title) return null;

    var imgModel =
      lockup.contentImage &&
      lockup.contentImage.thumbnailViewModel &&
      lockup.contentImage.thumbnailViewModel.image;
    var sources = imgModel && Array.isArray(imgModel.sources) ? imgModel.sources : [];
    var art = "";
    var bestW = -1;
    for (var i = 0; i < sources.length; i++) {
      var src = sources[i];
      if (src && src.url && (src.width || 0) >= bestW) {
        bestW = src.width || 0;
        art = normalizeThumbUrl(src.url);
      }
    }

    var metaRows =
      meta &&
      meta.metadata &&
      meta.metadata.contentMetadataViewModel &&
      Array.isArray(meta.metadata.contentMetadataViewModel.metadataRows)
        ? meta.metadata.contentMetadataViewModel.metadataRows
        : [];
    var parts = [];
    for (var r = 0; r < metaRows.length; r++) {
      var mParts = metaRows[r] && Array.isArray(metaRows[r].metadataParts) ? metaRows[r].metadataParts : [];
      for (var mp = 0; mp < mParts.length; mp++) {
        var t = mParts[mp] && mParts[mp].text ? readText(mParts[mp].text) : "";
        if (t) parts.push(t);
      }
    }

    if (ct === "LOCKUP_CONTENT_TYPE_CHANNEL") {
      if (!includeChannels) return null;
      var onTapCmd =
        lockup.rendererContext &&
        lockup.rendererContext.commandContext &&
        lockup.rendererContext.commandContext.onTap &&
        lockup.rendererContext.commandContext.onTap.innertubeCommand;
      var browseId =
        (onTapCmd && onTapCmd.browseEndpoint && onTapCmd.browseEndpoint.browseId) ||
        (lockup.contentId ? String(lockup.contentId) : "");
      if (!browseId) return null;
      var chArt = upgradeAvatarUrl(art);
      return {
        id: String(browseId),
        name: title,
        art: chArt,
        banner: chArt,
        subtitle: parts.join(" · "),
        folder: true,
        itemType: "Channel",
        authorName: title,
        authorMid: String(browseId),
        authorAvatar: chArt
      };
    }

    if (!lockup.contentId) return null;
    if (ct && ct !== "LOCKUP_CONTENT_TYPE_VIDEO" && ct !== "LOCKUP_CONTENT_TYPE_MUSIC") return null;
    var videoId = String(lockup.contentId);
    if (!art) art = "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg";

    var durationMs = 0;
    var progressMs = 0;
    var live = false;
    var overlays =
      lockup.contentImage &&
      lockup.contentImage.thumbnailViewModel &&
      Array.isArray(lockup.contentImage.thumbnailViewModel.overlays)
        ? lockup.contentImage.thumbnailViewModel.overlays
        : [];
    for (var j = 0; j < overlays.length; j++) {
      var ov = overlays[j] || {};
      var badgeSets = [
        ov.thumbnailOverlayBadgeViewModel && ov.thumbnailOverlayBadgeViewModel.thumbnailBadges,
        ov.thumbnailBottomOverlayViewModel && ov.thumbnailBottomOverlayViewModel.badges
      ];
      for (var bs = 0; bs < badgeSets.length; bs++) {
        var badges = badgeSets[bs];
        if (Array.isArray(badges)) {
          for (var k = 0; k < badges.length; k++) {
            var bvm = badges[k] && badges[k].thumbnailBadgeViewModel;
            var txt = bvm && bvm.text;
            if (
              bvm &&
              (bvm.badgeStyle === "THUMBNAIL_OVERLAY_BADGE_STYLE_LIVE" ||
                /^(LIVE|直播)$/i.test(String(txt || "").trim()))
            ) {
              live = true;
            }
            var parsed = parseClockDurationMs(txt);
            if (parsed > 0) durationMs = parsed;
          }
        }
      }
      var progBar =
        (ov.thumbnailBottomOverlayViewModel &&
          ov.thumbnailBottomOverlayViewModel.progressBar &&
          ov.thumbnailBottomOverlayViewModel.progressBar.thumbnailOverlayProgressBarViewModel) ||
        ov.thumbnailOverlayProgressBarViewModel;
      if (progBar && typeof progBar.startPercent === "number" && progBar.startPercent > 0 && progBar.startPercent < 98) {
        progressMs = progBar.startPercent; // resolved to ms below once durationMs is known
      }
    }
    if (live) {
      durationMs = 0;
      progressMs = 0;
    } else if (progressMs > 0 && durationMs > 0) {
      progressMs = Math.floor((durationMs * progressMs) / 100);
    } else {
      progressMs = 0;
    }

    var authorName = parts.length > 0 ? parts[0] : "";
    var cardArt = hdCardCoverUrl(videoId, art, live);
    return {
      id: videoId,
      name: title,
      art: cardArt,
      artFallback: art || ("https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg"),
      banner: hdCoverUrl(videoId, art, live),
      subtitle: parts.join(" · "),
      duration: durationMs,
      progress: progressMs,
      itemType: live ? "Live" : "Video",
      authorName: authorName,
      viewText: parts.length > 1 ? parts[1] : "",
      badge: live ? "LIVE" : ""
    };
  }

  function extractWatchEndpointFromCommand(cmd) {
    if (!cmd || typeof cmd !== "object") return null;
    if (cmd.watchEndpoint && cmd.watchEndpoint.videoId) return cmd.watchEndpoint;
    var cmds = cmd.commandExecutorCommand && Array.isArray(cmd.commandExecutorCommand.commands)
      ? cmd.commandExecutorCommand.commands
      : [];
    for (var i = 0; i < cmds.length; i++) {
      if (cmds[i] && cmds[i].watchEndpoint && cmds[i].watchEndpoint.videoId) {
        return cmds[i].watchEndpoint;
      }
    }
    return null;
  }

  function extractBrowseEndpointFromCommand(cmd) {
    if (!cmd || typeof cmd !== "object") return null;
    if (cmd.browseEndpoint && cmd.browseEndpoint.browseId) return cmd.browseEndpoint;
    var cmds = cmd.commandExecutorCommand && Array.isArray(cmd.commandExecutorCommand.commands)
      ? cmd.commandExecutorCommand.commands
      : [];
    for (var i = 0; i < cmds.length; i++) {
      if (cmds[i] && cmds[i].browseEndpoint && cmds[i].browseEndpoint.browseId) {
        return cmds[i].browseEndpoint;
      }
    }
    return null;
  }

  function parseTileRenderer(t, includeChannels) {
    if (!t || typeof t !== "object") return null;
    var nav = t.onSelectCommand || {};
    var watchEp = extractWatchEndpointFromCommand(nav);
    var browseEp = extractBrowseEndpointFromCommand(nav);
    var meta = t.metadata && t.metadata.tileMetadataRenderer;
    var title = (meta && readText(meta.title)) || "";
    var header = t.header && t.header.tileHeaderRenderer;
    var contentVideoId =
      (watchEp && watchEp.videoId) ||
      (t.contentType === "TILE_CONTENT_TYPE_VIDEO" && t.contentId ? String(t.contentId) : "");
    var art = header && header.thumbnail ? pickBestThumb(header.thumbnail, contentVideoId) : "";

    if (contentVideoId) {
      var videoId = String(contentVideoId);
      if (!title) return null;
      var lines = (meta && Array.isArray(meta.lines) ? meta.lines : [])
        .map(function (ln) {
          var items = ln && ln.lineRenderer && Array.isArray(ln.lineRenderer.items) ? ln.lineRenderer.items : [];
          return items
            .map(function (it) {
              var txt = it && it.lineItemRenderer ? readText(it.lineItemRenderer.text) : "";
              return txt.replace(/\u00a0/g, " ").trim();
            })
            .filter(function (x) {
              return x.replace(/[\s\u200b\u2022·•|]+/g, "").length > 0;
            })
            .join(" · ");
        })
        .filter(function (x) { return !!x; });
      var live = header ? isLiveRenderer(header) : false;
      var durationMs = live ? 0 : (header ? extractDurationMs(header) : 0);
      var progressMs = live ? 0 : (header ? extractProgressMs(header, durationMs) : 0);
      if (!progressMs && watchEp && typeof watchEp.startTimeSeconds === "number" && watchEp.startTimeSeconds > 0) {
        progressMs = Math.floor(watchEp.startTimeSeconds * 1000);
      }
      var subtitle = lines.join(" · ");
      if (live && subtitle.indexOf("直播") < 0) {
        subtitle = subtitle ? subtitle + " · 直播中" : "直播中";
      }
      var origArt = art || ("https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg");
      return {
        id: videoId,
        name: title,
        art: hdCardCoverUrl(videoId, origArt, live),
        artFallback: origArt,
        banner: hdCoverUrl(videoId, origArt, live),
        subtitle: subtitle,
        duration: durationMs,
        progress: progressMs,
        itemType: live ? "Live" : "Video",
        authorName: lines.length > 0 ? lines[0] : "",
        badge: live ? "LIVE" : ""
      };
    }

    var channelId =
      (browseEp && browseEp.browseId && browseEp.browseId.indexOf("UC") === 0 ? browseEp.browseId : "") ||
      (t.contentType === "TILE_CONTENT_TYPE_CHANNEL" && t.contentId ? String(t.contentId) : "");
    if (includeChannels && channelId) {
      if (!title) return null;
      var upArt = upgradeAvatarUrl(art);
      return {
        id: String(channelId),
        name: title,
        art: upArt,
        banner: upArt,
        folder: true,
        itemType: "Channel",
        authorName: title,
        authorMid: String(channelId),
        authorAvatar: upArt
      };
    }
    return null;
  }

  function parseAvatarLockupRenderer(a) {
    if (!a || typeof a !== "object") return null;
    var browseEp = extractBrowseEndpointFromCommand(a.onSelectCommand || a.navigationEndpoint);
    var cid = (browseEp && browseEp.browseId) || a.channelId || "";
    if (!cid || String(cid).indexOf("UC") !== 0) return null;
    var name = readText(a.title) || readText(a.name);
    if (!name) return null;
    var art = upgradeAvatarUrl(pickBestThumb(a.thumbnail || a.avatar, ""));
    return {
      id: String(cid),
      name: name,
      art: art,
      banner: art,
      subtitle: readText(a.subtitle),
      folder: true,
      itemType: "Channel",
      authorName: name,
      authorMid: String(cid),
      authorAvatar: art
    };
  }

  function parseChannelRenderer(r) {
    if (!r || !r.channelId) return null;
    var name = readText(r.title);
    if (!name) return null;
    var art = upgradeAvatarUrl(pickBestThumb(r.thumbnail, ""));
    var sub = [readText(r.subscriberCountText), readText(r.videoCountText)]
      .filter(function (x) {
        return !!x;
      })
      .join(" · ");
    return {
      id: String(r.channelId),
      name: name,
      art: art,
      banner: art,
      subtitle: sub,
      note: readText(r.descriptionSnippet),
      folder: true,
      itemType: "Channel",
      authorName: name,
      authorMid: String(r.channelId),
      authorAvatar: art
    };
  }

  function collectItemsAndContinuation(root, opts) {
    var items = [];
    var seen = {};
    var continuation = "";
    var includeChannels = !!(opts && opts.includeChannels);

    function addEntry(entry) {
      if (!entry || !entry.id || seen[entry.id]) return;
      seen[entry.id] = true;
      items.push(entry);
    }

    function walk(node, depth) {
      if (!node || typeof node !== "object" || depth > 28) return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) {
          walk(node[i], depth + 1);
        }
        return;
      }

      if (node.videoRenderer) {
        addEntry(parseVideoRenderer(node.videoRenderer));
        return;
      }
      if (node.compactVideoRenderer) {
        addEntry(parseVideoRenderer(node.compactVideoRenderer));
        return;
      }
      if (node.gridVideoRenderer) {
        addEntry(parseVideoRenderer(node.gridVideoRenderer));
        return;
      }
      if (node.playlistVideoRenderer) {
        addEntry(parseVideoRenderer(node.playlistVideoRenderer));
        return;
      }
      if (node.lockupViewModel) {
        addEntry(parseLockupViewModel(node.lockupViewModel, includeChannels));
        return;
      }
      if (node.tileRenderer) {
        addEntry(parseTileRenderer(node.tileRenderer, includeChannels));
        return;
      }
      if (includeChannels && node.avatarLockupRenderer) {
        addEntry(parseAvatarLockupRenderer(node.avatarLockupRenderer));
        return;
      }
      if (includeChannels && node.channelRenderer) {
        addEntry(parseChannelRenderer(node.channelRenderer));
        return;
      }
      if (includeChannels && node.gridChannelRenderer) {
        addEntry(parseChannelRenderer(node.gridChannelRenderer));
        return;
      }

      if (!continuation && node.continuationItemRenderer) {
        var ep = node.continuationItemRenderer.continuationEndpoint;
        var token = ep && ep.continuationCommand && ep.continuationCommand.token;
        if (typeof token === "string" && token.length > 0) {
          continuation = token;
        }
        return;
      }
      if (!continuation && node.nextContinuationData && node.nextContinuationData.continuation) {
        continuation = String(node.nextContinuationData.continuation);
      }

      var keys = Object.keys(node);
      for (var k = 0; k < keys.length; k++) {
        var key = keys[k];
        if (
          key === "responseContext" ||
          key === "trackingParams" ||
          key === "frameworkUpdates" ||
          key === "topbar"
        ) {
          continue;
        }
        walk(node[key], depth + 1);
      }
    }

    walk(root, 0);
    return { entries: items, continuation: continuation };
  }

  // ---------------------------------------------------------------------------
  // Account & Auth Lifecycle (Device Code OAuth Default + Secure WebView Alternate)
  // ---------------------------------------------------------------------------

  function extractAccountHeaderFromResponse(json) {
    var active = null;
    var firstItem = null;
    (function findHeader(node, depth) {
      if (!node || typeof node !== "object" || depth > 16 || active) return;
      if (node.activeAccountHeaderRenderer) {
        active = node.activeAccountHeaderRenderer;
        return;
      }
      var item = node.accountItem || node.accountItemRenderer;
      if (item && typeof item === "object") {
        if (item.isSelected === true) {
          active = item;
          return;
        }
        if (!firstItem) firstItem = item;
      }
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) findHeader(node[i], depth + 1);
        return;
      }
      var ks = Object.keys(node);
      for (var j = 0; j < ks.length; j++) findHeader(node[ks[j]], depth + 1);
    })(json, 0);
    return active || firstItem;
  }

  function fetchAccountProfile(strictVerify) {
    var mode = getAuthMode();
    if (mode === "guest") {
      return { isLoggedIn: false, loginExpired: !!oauthSessionExpired };
    }
    if (mode === "oauth" && !ensureOAuthAccessToken(false)) {
      return {
        isLoggedIn: false,
        loginExpired: true,
        subtitle: "登录已过期，请重新扫码登录"
      };
    }

    var methodLabel = mode === "oauth" ? "device_code" : "webview";
    var callsToTry =
      mode === "oauth"
        ? [{ ep: "account/accounts_list", body: {}, client: TVHTML5_CLIENT }]
        : [{ ep: "account/account_menu", body: { deviceTheme: "DEVICE_THEME_SUPPORTED" }, client: WEB_CLIENT }];
    var sawUnauthenticated200 = false;
    var sawAuthHttpError = false;
    for (var c = 0; c < callsToTry.length; c++) {
      var callSpec = callsToTry[c];
      try {
        var json = innertubePost(callSpec.ep, callSpec.body, callSpec.client, true);
        var header = extractAccountHeaderFromResponse(json);
        if (header) {
          var handleOrEmail =
            readText(header.channelHandle) ||
            readText(header.email) ||
            readText(header.accountByline) ||
            "";
          var acc = {
            isLoggedIn: true,
            accountName: readText(header.accountName) || "YouTube 用户",
            accountId: handleOrEmail,
            avatar: pickBestThumb(header.accountPhoto, ""),
            subtitle:
              handleOrEmail ||
              (mode === "oauth" ? "已扫码登录 · 跨设备同步已开启" : "已登录 · 跨设备同步已开启"),
            authMethod: methodLabel
          };
          writeJsonStorage(STORAGE_ACCOUNT, acc);
          return acc;
        }
        sawUnauthenticated200 = true;
      } catch (e) {
        var errMsg = String(e || "");
        if (/HTTP\s*(401|403)\b/.test(errMsg)) sawAuthHttpError = true;
        purevideo.log.warn(callSpec.ep + " lookup failed (" + callSpec.client.clientName + "): " + errMsg);
      }
    }

    if (strictVerify && (sawUnauthenticated200 || sawAuthHttpError)) {
      recordDiag("auth_verify_failed", {
        mode: mode,
        unauth200: sawUnauthenticated200,
        authHttpErr: sawAuthHttpError
      });
      return {
        isLoggedIn: false,
        loginExpired: true,
        subtitle:
          mode === "webview"
            ? "网页登录 Cookie 已失效，请重新登录（推荐改用手机扫码）"
            : "账号授权已失效，请重新扫码授权",
        authMethod: methodLabel
      };
    }

    var cached = readJsonStorage(STORAGE_ACCOUNT);
    if (cached && cached.isLoggedIn) return cached;
    return {
      isLoggedIn: true,
      accountName: "YouTube 已登录",
      subtitle: mode === "oauth" ? "已通过手机扫码登录 · 凭据加密保存" : "凭据已加密保存",
      authMethod: methodLabel
    };
  }

  function getAuthState(args) {
    var verify = !!(args && args.verify);
    var mode = getAuthMode();
    if (mode === "guest") {
      return {
        isLoggedIn: false,
        loginExpired: !!oauthSessionExpired,
        subtitle: oauthSessionExpired ? "登录已过期，请重新扫码登录" : ""
      };
    }
    if (mode === "oauth") {
      var token = ensureOAuthAccessToken(false);
      if (!token) {
        return {
          isLoggedIn: false,
          loginExpired: true,
          subtitle: "登录已过期，请重新扫码登录"
        };
      }
    }
    if (verify) {
      return fetchAccountProfile(true);
    }
    var cached = readJsonStorage(STORAGE_ACCOUNT);
    if (cached && cached.isLoggedIn) {
      return cached;
    }
    return fetchAccountProfile(false);
  }

  function beginAuth(args) {
    var requested = args && args.method ? String(args.method).trim().toLowerCase() : "";
    if (requested === "webview") {
      return {
        method: "webview",
        loginUrl:
          "https://accounts.google.com/ServiceLogin?service=youtube&passive=true&continue=https%3A%2F%2Fwww.youtube.com%2F",
        targetCookieDomains: ["www.youtube.com", "youtube.com"],
        successCookieNames: ["SAPISID", "__Secure-3PAPISID"],
        instructions: "登录 Google 账号后将自动安全提取会话凭据，用于同步历史、订阅与稍后再看",
        alternateMethod: "device_code"
      };
    }

    // Default: YouTube TV Device Code OAuth (zero hardcoded secrets)
    var tvClient = extractTvOAuthClient(false);
    var deviceId = purevideo.crypto.randomBytesHex(16);
    var resp = purevideo.http.postJson(
      OAUTH_DEVICE_CODE_URL,
      {
        client_id: tvClient.clientId,
        scope: tvClient.scope || OAUTH_DEFAULT_SCOPE,
        device_id: deviceId,
        device_model: "ytlr::"
      },
      {
        "User-Agent": TVHTML5_CLIENT.userAgent,
        "Accept": "application/json"
      }
    );
    var data = (resp && resp.json) || safeJsonParse(resp && resp.body);
    if (!resp || !resp.ok || !data || !data.device_code || !data.user_code) {
      var errText = (data && (data.error_description || data.error)) || ("HTTP " + (resp ? resp.status : 0));
      throw new Error("获取设备码失败：" + errText);
    }

    var verificationUrl = String(data.verification_url || data.verification_uri || "https://www.google.com/device");
    var userCode = String(data.user_code);
    var intervalSec = Math.max(2, parseInt(data.interval || "5", 10) || 5);
    var expiresInSec = Math.max(60, parseInt(data.expires_in || "1800", 10) || 1800);
    var sessionId = purevideo.crypto.randomBytesHex(12);

    pendingDeviceAuthSessions[sessionId] = {
      deviceCode: String(data.device_code),
      clientId: tvClient.clientId,
      clientSecret: tvClient.clientSecret,
      scope: tvClient.scope || OAUTH_DEFAULT_SCOPE,
      deviceId: deviceId,
      intervalMs: intervalSec * 1000,
      expiresAtMs: Date.now() + expiresInSec * 1000,
      verificationUrl: verificationUrl,
      userCode: userCode
    };

    purevideo.log.info(
      "device_code session created url=" + verificationUrl +
      " interval=" + intervalSec + "s expiresIn=" + expiresInSec + "s"
    );

    return {
      method: "device_code",
      sessionId: sessionId,
      verificationUrl: verificationUrl,
      userCode: userCode,
      pollIntervalMs: intervalSec * 1000,
      expiresInSec: expiresInSec,
      instructions: "手机扫码后输入设备码确认，完成后自动登录",
      alternateMethod: "webview"
    };
  }

  function pollAuth(args) {
    var sessionId = (args && args.sessionId) || "";
    var sess = sessionId ? pendingDeviceAuthSessions[sessionId] : null;
    if (!sess) {
      return { status: "expired", message: "授权会话不存在或已过期，请重新获取设备码" };
    }
    if (Date.now() >= sess.expiresAtMs) {
      delete pendingDeviceAuthSessions[sessionId];
      return { status: "expired", message: "设备码已过期，请重新获取设备码" };
    }

    var resp = purevideo.http.postJson(
      OAUTH_TOKEN_URL,
      {
        client_id: sess.clientId,
        client_secret: sess.clientSecret,
        device_code: sess.deviceCode,
        grant_type: OAUTH_DEVICE_GRANT_TYPE
      },
      {
        "User-Agent": TVHTML5_CLIENT.userAgent,
        "Accept": "application/json"
      }
    );
    var data = (resp && resp.json) || safeJsonParse(resp && resp.body);

    if (resp && resp.ok && data && data.access_token) {
      var expiresInSec = parseInt(data.expires_in || "3600", 10) || 3600;
      var record = {
        accessToken: String(data.access_token),
        refreshToken: data.refresh_token ? String(data.refresh_token) : "",
        expiresAtMs: Date.now() + expiresInSec * 1000,
        tokenType: data.token_type || "Bearer",
        scope: data.scope || sess.scope || OAUTH_DEFAULT_SCOPE,
        clientId: sess.clientId,
        clientSecret: sess.clientSecret,
        deviceId: sess.deviceId || ""
      };
      writeJsonStorage(STORAGE_OAUTH, record);
      // Clear any previous WebView cookies so OAuth Bearer & Cookie auth never collide
      purevideo.storage.remove(STORAGE_COOKIES);
      purevideo.storage.remove(STORAGE_ACCOUNT);
      purevideo.storage.remove(STORAGE_POT_CACHE);
      delete pendingDeviceAuthSessions[sessionId];
      webCtxCache = null;
      bgMinterState.tokensById = {};
      oauthSessionExpired = false;
      purevideo.log.info("device_code authorized ttlSec=" + expiresInSec + " hasRefresh=" + (!!record.refreshToken));

      var authState = fetchAccountProfile();
      return {
        status: "authorized",
        message: "登录成功",
        authState: authState
      };
    }

    var errCode = data && data.error ? String(data.error) : "";
    if (errCode === "authorization_pending") {
      return {
        status: "pending",
        message: "手机扫码后输入设备码确认，完成后自动登录"
      };
    }
    if (errCode === "slow_down") {
      sess.intervalMs = Math.min(30000, (sess.intervalMs || 5000) + 5000);
      return {
        status: "pending",
        pollIntervalMs: sess.intervalMs,
        message: "等待手机确认授权…"
      };
    }
    if (errCode === "expired_token") {
      delete pendingDeviceAuthSessions[sessionId];
      return {
        status: "expired",
        message: "设备码已过期，请重新获取设备码"
      };
    }
    if (errCode === "access_denied") {
      delete pendingDeviceAuthSessions[sessionId];
      return {
        status: "error",
        message: "已在手机端取消授权，请重新获取设备码"
      };
    }
    if (resp && resp.status >= 500) {
      return {
        status: "pending",
        message: "正在等待授权确认…"
      };
    }

    delete pendingDeviceAuthSessions[sessionId];
    return {
      status: "error",
      message: "授权失败：" + (errCode || ("HTTP " + (resp ? resp.status : 0)))
    };
  }

  function completeWebAuth(args) {
    var cookies = (args && args.cookies) || {};
    if (!isLoggedInCookies(cookies)) {
      return { isLoggedIn: false };
    }
    writeJsonStorage(STORAGE_COOKIES, cookies);
    // Keep OAuth and Cookie modes mutually exclusive
    purevideo.storage.remove(STORAGE_OAUTH);
    purevideo.storage.remove(STORAGE_ACCOUNT);
    purevideo.storage.remove(STORAGE_POT_CACHE);
    pendingDeviceAuthSessions = {};
    oauthSessionExpired = false;
    // Reset cached watch context & PoToken state so subsequent requests bind to the authenticated account
    webCtxCache = null;
    bgMinterState.tokensById = {};
    return fetchAccountProfile();
  }

  function signOut() {
    purevideo.storage.remove(STORAGE_OAUTH);
    purevideo.storage.remove(STORAGE_COOKIES);
    purevideo.storage.remove(STORAGE_ACCOUNT);
    purevideo.storage.remove(STORAGE_POT_CACHE);
    purevideo.storage.remove(STORAGE_VISITOR);
    pendingDeviceAuthSessions = {};
    oauthSessionExpired = false;
    tvOAuthClientCache = null;
    webCtxCache = null;
    bgMinterState = { ready: false, expiresAtMs: 0, tokensById: {} };
    playbackReportedCpn = {};
    lastReportedWatchSec = {};
    interactionCacheByVideo = {};
    subscriptionCacheByChannel = {};
    commentBootstrapCache = {};
    commentLikedCache = {};
    commentLikeActionCache = {};
    return { ok: true };
  }

  // ---------------------------------------------------------------------------
  // Tabs, Feeds, Search, Channel, Detail
  // ---------------------------------------------------------------------------

  function getTabs() {
    var loggedIn = getAuthMode() !== "guest" && !oauthSessionExpired;
    var tabs = [{ id: "home", name: "推荐", refreshLabel: "换一换" }];
    if (loggedIn) {
      tabs.push({ id: "subscriptions", name: "订阅", refreshLabel: "刷新" });
    }
    tabs.push({ id: "live", name: "直播", refreshLabel: "刷新" });
    tabs.push({ id: "me", name: "我的", hasLeftRail: true, refreshLabel: "刷新" });
    return {
      tabs: tabs,
      personalRail: [
        { id: "history", label: "历史记录", icon: "history" },
        { id: "subscriptions", label: "订阅", icon: "subscriptions" },
        { id: "watchLater", label: "稍后再看", icon: "watch_later" }
      ]
    };
  }

  function buildProfileHeader() {
    var st = getAuthState();
    return {
      id: st.accountId || "",
      name: st.accountName || "YouTube",
      avatar: st.avatar || "",
      subtitle: st.isLoggedIn ? st.subtitle || "已登录" : "游客模式",
      isLoggedIn: !!st.isLoggedIn,
      loginExpired: !!st.loginExpired
    };
  }

  function filterSeenEntries(entries, seenIds) {
    if (!Array.isArray(seenIds) || seenIds.length === 0) return entries;
    var map = {};
    for (var i = 0; i < seenIds.length; i++) map[seenIds[i]] = true;
    var fresh = [];
    for (var j = 0; j < entries.length; j++) {
      if (!map[entries[j].id]) fresh.push(entries[j]);
    }
    return fresh;
  }

  function summarizeBrowseShape(json) {
    try {
      var c = json && json.contents ? Object.keys(json.contents).join(",") : "no_contents";
      var raw = JSON.stringify(json || {});
      var tileCnt = (raw.match(/"tileRenderer"/g) || []).length;
      var lockCnt = (raw.match(/"lockupViewModel"/g) || []).length;
      var vidCnt = (raw.match(/"videoRenderer"/g) || []).length;
      var nudgeCnt = (raw.match(/"feedNudgeRenderer"/g) || []).length;
      var shelfCnt = (raw.match(/"shelfRenderer"/g) || []).length;
      var loggedInMatch = /"logged_in","value":"(\d)"/.exec(raw);
      return "keys=" + c + " loggedIn=" + (loggedInMatch ? loggedInMatch[1] : "?") + " tile=" + tileCnt + " lockup=" + lockCnt + " vid=" + vidCnt + " shelf=" + shelfCnt + " nudge=" + nudgeCnt + " len=" + raw.length;
    } catch (e) {
      return "diag_err";
    }
  }

  function getHomeFeed(cursor, refresh, seenIds) {
    var mode = getAuthMode();
    var primaryBrowseId = mode === "oauth" ? "default" : "FEwhat_to_watch";
    var payload = cursor ? { continuation: cursor } : { browseId: primaryBrowseId };
    var json = innertubeAuthBrowse("browse", payload);
    var parsed = collectItemsAndContinuation(json, { includeChannels: false });

    if (!cursor && parsed.entries.length === 0 && mode === "oauth") {
      purevideo.log.info("TVHTML5 home default empty: " + summarizeBrowseShape(json));
      try {
        var tvWatchJson = innertubePost("browse", { browseId: "FEwhat_to_watch" }, TVHTML5_CLIENT, true);
        parsed = collectItemsAndContinuation(tvWatchJson, { includeChannels: false });
        if (parsed.entries.length === 0) {
          purevideo.log.info("TVHTML5 FEwhat_to_watch empty: " + summarizeBrowseShape(tvWatchJson));
        }
      } catch (eTvHome) {
        purevideo.log.warn("TVHTML5 FEwhat_to_watch fallback failed: " + String(eTvHome));
      }
    }

    // Brand-new guest sessions without watch history often receive an empty FEwhat_to_watch shelf;
    // transparently fall back to FEtrending / curated 4K HDR showcase so guest browse is never blank.
    if (!cursor && parsed.entries.length === 0) {
      try {
        var trendJson = innertubePost("browse", { browseId: "FEtrending" }, WEB_CLIENT, false);
        parsed = collectItemsAndContinuation(trendJson, { includeChannels: false });
      } catch (e) {
        purevideo.log.warn("FEtrending fallback failed: " + String(e));
      }
    }
    if (!cursor && parsed.entries.length === 0) {
      var searchJson = innertubePost("search", { query: "4K HDR 60fps" }, WEB_CLIENT, false);
      parsed = collectItemsAndContinuation(searchJson, { includeChannels: false });
    }

    var entries = parsed.entries;
    if (refresh && Array.isArray(seenIds) && seenIds.length > 0) {
      var fresh = filterSeenEntries(entries, seenIds);
      if (fresh.length === 0 && parsed.continuation) {
        try {
          var nextJson = innertubeAuthBrowse("browse", { continuation: parsed.continuation });
          var nextParsed = collectItemsAndContinuation(nextJson, { includeChannels: false });
          var nextFresh = filterSeenEntries(nextParsed.entries, seenIds);
          if (nextFresh.length > 0) {
            entries = nextFresh;
            parsed.continuation = nextParsed.continuation;
          }
        } catch (e2) {
          purevideo.log.warn("Home swap continuation failed: " + String(e2));
        }
      } else if (fresh.length > 0) {
        entries = fresh;
      }
    }

    return {
      sections: [
        {
          name: "推荐",
          wide: true,
          grid: true,
          action: "detail",
          entries: entries
        }
      ],
      cursor: parsed.continuation || "",
      next: !!parsed.continuation
    };
  }

  var LIVE_FILTERS = [
    { id: "all", name: "全部" },
    { id: "chinese", name: "中文" },
    { id: "gaming", name: "游戏" },
    { id: "news", name: "新闻" },
    { id: "music", name: "音乐" },
    { id: "tech", name: "科技" },
    { id: "scenery", name: "风景" },
    { id: "sports", name: "体育" }
  ];

  var LIVE_CATEGORY_QUERIES = {
    all: [
      "live 24/7",
      "直播 live",
      "music OR gaming OR news live",
      "4K live stream"
    ],
    chinese: [
      "中文 直播 OR 华语 直播",
      "台湾 直播 OR 香港 直播",
      "华语 直播 24小时",
      "中文 游戏 新闻 直播"
    ],
    gaming: [
      "gaming live OR 游戏 直播",
      "esports live OR 电竞 直播",
      "gameplay live 4K",
      "Minecraft OR Valorant OR League live"
    ],
    news: [
      "news live 24/7 OR 新闻 直播",
      "world news live",
      "财经 新闻 直播",
      "breaking news live"
    ],
    music: [
      "music live OR lofi live OR 音乐 直播",
      "jazz piano live 24/7",
      "华语 音乐 直播",
      "radio beats live"
    ],
    tech: [
      "tech OR coding OR AI OR 科技 live",
      "programming live OR software engineering",
      "science space live NASA",
      "hardware PC 装机 live"
    ],
    scenery: [
      "4K live cam OR 4K 慢直播",
      "Tokyo OR New York OR Europe live cam",
      "nature wildlife ocean live 4K",
      "train OR airport OR city walk live 4K"
    ],
    sports: [
      "sports OR football OR basketball OR 体育 live",
      "soccer OR NBA OR tennis live",
      "motorsport OR cycling OR boxing live"
    ]
  };

  var liveRefreshStepByCat = {};

  function findLiveFilterLabel(filterId) {
    for (var i = 0; i < LIVE_FILTERS.length; i++) {
      if (LIVE_FILTERS[i].id === filterId) return LIVE_FILTERS[i].name;
    }
    return "正在直播";
  }

  function mergeUniqueEntries(primary, extra) {
    var seen = {};
    var out = [];
    for (var i = 0; i < primary.length; i++) {
      if (primary[i] && primary[i].id && !seen[primary[i].id]) {
        seen[primary[i].id] = true;
        out.push(primary[i]);
      }
    }
    for (var j = 0; j < extra.length; j++) {
      if (extra[j] && extra[j].id && !seen[extra[j].id]) {
        seen[extra[j].id] = true;
        out.push(extra[j]);
      }
    }
    return out;
  }

  function fetchLiveSearchBatch(query, cursor, refresh, seenIds) {
    var payload = cursor ? { continuation: cursor } : { query: query, params: "EgJAAQ%3D%3D" };
    var json = innertubePost("search", payload, WEB_CLIENT, false);
    var parsed = collectItemsAndContinuation(json, { includeChannels: false });
    var entries = parsed.entries;
    var nextCont = parsed.continuation || "";
    if (refresh && Array.isArray(seenIds) && seenIds.length > 0) {
      var fresh = filterSeenEntries(entries, seenIds);
      if (fresh.length >= 4) {
        entries = fresh;
      } else if (nextCont) {
        try {
          var page2 = collectItemsAndContinuation(
            innertubePost("search", { continuation: nextCont }, WEB_CLIENT, false),
            { includeChannels: false }
          );
          var merged = mergeUniqueEntries(fresh, filterSeenEntries(page2.entries, seenIds));
          if (merged.length > 0) {
            entries = merged;
            nextCont = page2.continuation || "";
          }
        } catch (ePage2) {
          purevideo.log.warn("Live refresh continuation failed: " + String(ePage2));
        }
      }
    }
    return { entries: entries, continuation: nextCont };
  }

  function getLiveFeed(filterId, cursor, refresh, seenIds) {
    var cat = LIVE_CATEGORY_QUERIES[filterId] ? filterId : "all";
    var pool = LIVE_CATEGORY_QUERIES[cat] || LIVE_CATEGORY_QUERIES.all;
    var entries = [];
    var continuation = "";

    if (cursor) {
      // Paginate either TVHTML5 browse continuation or WEB live search continuation
      try {
        var nextSearch = fetchLiveSearchBatch(pool[0], cursor, false, null);
        entries = nextSearch.entries;
        continuation = nextSearch.continuation;
      } catch (eContSearch) {
        try {
          var nextBrowse = collectItemsAndContinuation(
            innertubePost("browse", { continuation: cursor }, TVHTML5_CLIENT, getAuthMode() === "oauth"),
            { includeChannels: false }
          );
          entries = nextBrowse.entries;
          continuation = nextBrowse.continuation || "";
        } catch (eContBrowse) {
          purevideo.log.warn("Live pagination failed: " + String(eContBrowse));
        }
      }
    } else if (cat === "all" && !refresh) {
      // Initial "全部" load: prioritize YouTube's official FEtopics_live hub and supplement with
      // live-filtered search when sparse or lacking pagination.
      var hubParsed = { entries: [], continuation: "" };
      try {
        var json = innertubePost("browse", { browseId: "FEtopics_live" }, TVHTML5_CLIENT, getAuthMode() === "oauth");
        hubParsed = collectItemsAndContinuation(json, { includeChannels: false });
      } catch (eHub) {
        purevideo.log.warn("FEtopics_live failed: " + String(eHub));
      }
      entries = hubParsed.entries;
      continuation = hubParsed.continuation || "";
      if (entries.length === 0) {
        try {
          var fallbackLive = fetchLiveSearchBatch(pool[0], "", false, null);
          entries = fallbackLive.entries;
          continuation = fallbackLive.continuation;
        } catch (eLive) {
          purevideo.log.warn("Live search fallback failed: " + String(eLive));
        }
      }
    } else {
      // Category browse OR explicit refresh: rotate curated live-filtered query pool so every
      // pull-to-refresh / 刷新 click visibly delivers fresh live streams.
      var prevStep = liveRefreshStepByCat[cat] || 0;
      var step = refresh ? prevStep + 1 : prevStep;
      liveRefreshStepByCat[cat] = step;
      var query = pool[step % pool.length];
      try {
        var catBatch = fetchLiveSearchBatch(query, "", refresh, seenIds);
        entries = catBatch.entries;
        continuation = catBatch.continuation;
      } catch (eCat) {
        purevideo.log.warn("Live category '" + cat + "' query failed: " + String(eCat));
        if (cat === "all") {
          var fallbackJson = innertubePost("browse", { browseId: "FEtopics_live" }, TVHTML5_CLIENT, getAuthMode() === "oauth");
          var fallbackParsed = collectItemsAndContinuation(fallbackJson, { includeChannels: false });
          entries = fallbackParsed.entries;
          continuation = fallbackParsed.continuation || "";
        }
      }
      // If refreshing returned full overlap with seenIds, advance one more query slot cleanly.
      if (refresh && Array.isArray(seenIds) && seenIds.length > 0 && pool.length > 1) {
        var unseenNow = filterSeenEntries(entries, seenIds);
        if (unseenNow.length === 0) {
          step += 1;
          liveRefreshStepByCat[cat] = step;
          try {
            var altBatch = fetchLiveSearchBatch(pool[step % pool.length], "", true, seenIds);
            if (altBatch.entries.length > 0) {
              entries = altBatch.entries;
              continuation = altBatch.continuation;
            }
          } catch (eAlt) {}
        }
      }
    }

    var sectionTitle = cat === "all" ? "正在直播" : "正在直播 · " + findLiveFilterLabel(cat);
    return {
      sections: [
        {
          name: sectionTitle,
          wide: true,
          grid: true,
          action: "detail",
          entries: entries
        }
      ],
      filters: LIVE_FILTERS,
      selectedFilterId: cat,
      cursor: continuation,
      next: !!continuation
    };
  }

  function extractTvSubscriptionChannels(json) {
    var tabs = findAllKeys(json, "tabRenderer", 16);
    var out = [];
    var seen = {};
    for (var i = 0; i < tabs.length; i++) {
      var tb = tabs[i];
      if (!tb || typeof tb !== "object") continue;
      var ep = tb.endpoint && tb.endpoint.browseEndpoint;
      var cid = ep && ep.browseId ? String(ep.browseId) : "";
      if (!cid || cid.indexOf("UC") !== 0 || seen[cid]) continue;
      var title = tb.title ? String(tb.title).trim() : "";
      if (!title) continue;
      seen[cid] = true;
      var avatar = upgradeAvatarUrl(pickBestThumb(tb.thumbnail, ""));
      out.push({
        id: cid,
        name: title,
        art: avatar,
        banner: avatar,
        folder: true,
        itemType: "Channel",
        authorName: title,
        authorMid: cid,
        authorAvatar: avatar
      });
    }
    return out;
  }

  function resolveTvSubscriptionsBrowse(browseId, includeChannels, cursor) {
    var payload = cursor ? { continuation: cursor } : { browseId: browseId };
    var json = innertubeAuthBrowse("browse", payload);
    var parsed = collectItemsAndContinuation(json, { includeChannels: includeChannels });

    // TVHTML5 FEsubscriptions wraps its feed inside tvSecondaryNavRenderer -> reloadContinuationData
    if (!cursor && parsed.entries.length === 0) {
      var reloadObj = findFirstKey(json, "reloadContinuationData", 16);
      var reloadTok = (reloadObj && reloadObj.continuation) || parsed.continuation || "";
      if (reloadTok) {
        try {
          var followJson = innertubeAuthBrowse("browse", { continuation: reloadTok });
          var followParsed = collectItemsAndContinuation(followJson, { includeChannels: includeChannels });
          if (followParsed.entries.length > 0) {
            parsed = followParsed;
          }
        } catch (eFollow) {
          purevideo.log.warn("FEsubscriptions reloadContinuation failed: " + String(eFollow));
        }
      }
    }

    if (!cursor && includeChannels && parsed.entries.length === 0) {
      var tabChannels = extractTvSubscriptionChannels(json);
      if (tabChannels.length > 0) {
        parsed = { entries: tabChannels, continuation: "" };
      } else if (browseId !== "FEsubscriptions") {
        try {
          var subJson = innertubeAuthBrowse("browse", { browseId: "FEsubscriptions" });
          var subParsed = collectItemsAndContinuation(subJson, { includeChannels: true });
          var subTabChannels = extractTvSubscriptionChannels(subJson);
          if (subParsed.entries.length > 0) parsed = subParsed;
          else if (subTabChannels.length > 0) parsed = { entries: subTabChannels, continuation: "" };
        } catch (eSubCh) {
          purevideo.log.warn("subscriptions channels fallback failed: " + String(eSubCh));
        }
      }
    }

    if (!cursor && parsed.entries.length === 0) {
      purevideo.log.info("subscriptions " + browseId + " empty: " + summarizeBrowseShape(json));
    }
    return parsed;
  }

  function getPersonalFeed(sectionId, cursor) {
    var sec = sectionId || "history";
    var profile = buildProfileHeader();
    var leftRail = [
      { id: "history", name: "历史记录", type: "history" },
      { id: "subscriptions", name: "订阅", type: "subscriptions" },
      { id: "watchLater", name: "稍后再看", type: "watch_later" }
    ];
    if (!profile.isLoggedIn) {
      return {
        sections: [],
        profileHeader: profile,
        leftRailItems: [],
        selectedFilterId: sec,
        next: false
      };
    }

    var browseId = "FEhistory";
    var title = "历史记录";
    var includeChannels = false;
    var filters = [];
    if (sec === "subscriptions") {
      browseId = "FEsubscriptions";
      title = "订阅";
      filters = [
        { id: "subscriptions", name: "最新动态" },
        { id: "channels", name: "已订阅频道" }
      ];
    } else if (sec === "channels") {
      browseId = "FEchannels";
      title = "已订阅频道";
      includeChannels = true;
      filters = [
        { id: "subscriptions", name: "最新动态" },
        { id: "channels", name: "已订阅频道" }
      ];
    } else if (sec === "watchLater") {
      browseId = "VLWL";
      title = "稍后再看";
    }

    var parsed =
      sec === "subscriptions" || sec === "channels"
        ? resolveTvSubscriptionsBrowse(browseId, includeChannels, cursor)
        : collectItemsAndContinuation(
            innertubeAuthBrowse("browse", cursor ? { continuation: cursor } : { browseId: browseId }),
            { includeChannels: includeChannels }
          );
    var entries = includeChannels
      ? parsed.entries.filter(function (x) {
          return x.folder && x.itemType === "Channel";
        })
      : parsed.entries;

    return {
      sections: [
        {
          name: title,
          wide: !includeChannels,
          grid: true,
          action: "detail",
          entries: entries
        }
      ],
      profileHeader: profile,
      leftRailItems: leftRail,
      filters: filters,
      selectedFilterId: sec,
      cursor: parsed.continuation || "",
      next: !!parsed.continuation
    };
  }

  function getSubscriptionsTabFeed(filterId, cursor) {
    var sec = filterId === "channels" ? "channels" : "subscriptions";
    var profile = buildProfileHeader();
    if (!profile.isLoggedIn) {
      return {
        sections: [],
        profileHeader: profile,
        filters: [],
        selectedFilterId: sec,
        next: false
      };
    }
    var browseId = sec === "channels" ? "FEchannels" : "FEsubscriptions";
    var includeChannels = sec === "channels";
    var parsed = resolveTvSubscriptionsBrowse(browseId, includeChannels, cursor);
    var entries = includeChannels
      ? parsed.entries.filter(function (x) {
          return x.folder && x.itemType === "Channel";
        })
      : parsed.entries;
    return {
      sections: [
        {
          name: includeChannels ? "已订阅频道" : "订阅最新动态",
          wide: !includeChannels,
          grid: true,
          action: "detail",
          entries: entries
        }
      ],
      filters: [
        { id: "subscriptions", name: "最新动态" },
        { id: "channels", name: "已订阅频道" }
      ],
      selectedFilterId: sec,
      cursor: parsed.continuation || "",
      next: !!parsed.continuation
    };
  }

  function getFeed(args) {
    var tabId = (args && args.tabId) || "home";
    var sectionId = (args && (args.sectionId || args.filterId)) || "";
    var cursor = (args && args.cursor) || "";
    var refresh = !!(args && args.refresh);
    var seenIds = (args && args.seenIds) || [];
    if (tabId === "me") {
      return getPersonalFeed(sectionId || "history", cursor);
    }
    if (tabId === "subscriptions") {
      return getSubscriptionsTabFeed(sectionId || "subscriptions", cursor);
    }
    if (tabId === "live") {
      return getLiveFeed(sectionId || "all", cursor, refresh, seenIds);
    }
    return getHomeFeed(cursor, refresh, seenIds);
  }

  var SEARCH_FILTERS = [
    { id: "all", name: "综合" },
    { id: "video", name: "视频" },
    { id: "channel", name: "频道" },
    { id: "live", name: "直播" }
  ];

  var SEARCH_FILTER_PARAMS = {
    video: "EgIQAQ%3D%3D",
    channel: "EgIQAg%3D%3D",
    live: "EgJAAQ%3D%3D"
  };

  function search(args) {
    var query = (args && args.query) || "";
    var cursor = (args && args.cursor) || "";
    var rawFilter = (args && args.filterId) || "all";
    var activeFilter =
      rawFilter === "video" || rawFilter === "channel" || rawFilter === "live"
        ? rawFilter
        : "all";
    if (!query && !cursor) {
      return {
        sections: [],
        filters: SEARCH_FILTERS,
        selectedFilterId: activeFilter,
        cursor: "",
        next: false
      };
    }

    var includeChannels = activeFilter === "all" || activeFilter === "channel";
    var videos = [];
    var channels = [];
    var seenIds = {};
    var nextCont = "";
    var currentCursor = cursor;
    var maxHops = 3; // Transparently skip up to 2 empty/Shorts-only continuation batches

    for (var hop = 0; hop < maxHops; hop++) {
      var payload;
      if (currentCursor) {
        payload = { continuation: currentCursor };
      } else {
        payload = { query: query };
        if (SEARCH_FILTER_PARAMS[activeFilter]) {
          payload.params = SEARCH_FILTER_PARAMS[activeFilter];
        }
      }
      var json = innertubeAuthBrowse("search", payload);
      var parsed = collectItemsAndContinuation(json, { includeChannels: includeChannels });
      for (var i = 0; i < parsed.entries.length; i++) {
        var item = parsed.entries[i];
        if (!item || !item.id || seenIds[item.id]) continue;
        seenIds[item.id] = true;
        var isChannel = !!(item.folder && item.itemType === "Channel");
        if (activeFilter === "channel") {
          if (isChannel) channels.push(item);
        } else if (activeFilter === "video") {
          if (!isChannel) videos.push(item);
        } else if (activeFilter === "live") {
          if (!isChannel) {
            item.itemType = "Live";
            item.badge = "LIVE";
            item.duration = 0;
            item.progress = 0;
            videos.push(item);
          }
        } else {
          if (isChannel) channels.push(item);
          else videos.push(item);
        }
      }
      var fetchedCont = parsed.continuation || "";
      nextCont = fetchedCont && fetchedCont !== currentCursor ? fetchedCont : "";
      if (videos.length > 0 || channels.length > 0 || !nextCont) {
        break;
      }
      currentCursor = nextCont;
    }

    var sections = [];
    if (activeFilter === "all") {
      // Align with Bilibili "综合" layout: horizontal channels shelf on top, infinite video grid below
      if (channels.length > 0) {
        sections.push({
          name: "相关频道",
          wide: true,
          grid: false,
          action: "detail",
          entries: channels
        });
      }
      if (videos.length > 0) {
        sections.push({
          name: "相关视频",
          wide: true,
          grid: true,
          action: "detail",
          entries: videos
        });
      }
    } else if (activeFilter === "channel") {
      if (channels.length > 0) {
        sections.push({ name: "", wide: true, grid: true, action: "detail", entries: channels });
      }
    } else {
      if (videos.length > 0) {
        sections.push({ name: "", wide: true, grid: true, action: "detail", entries: videos });
      }
    }

    return {
      sections: sections,
      filters: SEARCH_FILTERS,
      selectedFilterId: activeFilter,
      cursor: nextCont,
      next: !!nextCont
    };
  }

  // Session-local caches for social interactions, comment sort continuations, and live chat
  var interactionCacheByVideo = {};
  var subscriptionCacheByChannel = {};
  var commentBootstrapCache = {};

  function findFirstKey(root, targetKey, maxDepth) {
    var found = null;
    var limit = maxDepth || 16;
    (function walk(node, depth) {
      if (found || !node || typeof node !== "object" || depth > limit) return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) {
          walk(node[i], depth + 1);
          if (found) return;
        }
        return;
      }
      if (Object.prototype.hasOwnProperty.call(node, targetKey) && node[targetKey] != null) {
        found = node[targetKey];
        return;
      }
      var keys = Object.keys(node);
      for (var j = 0; j < keys.length; j++) {
        walk(node[keys[j]], depth + 1);
        if (found) return;
      }
    })(root, 0);
    return found;
  }

  function findAllKeys(root, targetKey, maxDepth) {
    var out = [];
    var limit = maxDepth || 18;
    (function walk(node, depth) {
      if (!node || typeof node !== "object" || depth > limit) return;
      if (Array.isArray(node)) {
        for (var i = 0; i < node.length; i++) walk(node[i], depth + 1);
        return;
      }
      if (Object.prototype.hasOwnProperty.call(node, targetKey) && node[targetKey] != null) {
        out.push(node[targetKey]);
      }
      var keys = Object.keys(node);
      for (var j = 0; j < keys.length; j++) walk(node[keys[j]], depth + 1);
    })(root, 0);
    return out;
  }

  function extractInteractionFromNextJson(nextJson, videoId, fallbackChannelId, fallbackChannelName) {
    var likeCountText = "";
    var liked = false;
    var subscribed = false;
    var subscriberCountText = "";
    var channelId = fallbackChannelId || "";
    var channelName = fallbackChannelName || "";

    var likeVm = findFirstKey(nextJson, "segmentedLikeDislikeButtonViewModel", 16);
    if (likeVm && likeVm.likeButtonViewModel) {
      var lvm = likeVm.likeButtonViewModel.likeButtonViewModel || likeVm.likeButtonViewModel;
      var tvm = lvm.toggleButtonViewModel && (lvm.toggleButtonViewModel.toggleButtonViewModel || lvm.toggleButtonViewModel);
      if (tvm) {
        if (tvm.isToggled === true) liked = true;
        var defBtn = tvm.defaultButtonViewModel && tvm.defaultButtonViewModel.buttonViewModel;
        if (defBtn && defBtn.title) likeCountText = String(defBtn.title);
      }
    }
    if (!likeCountText) {
      var toggleBtns = findAllKeys(nextJson, "toggleButtonRenderer", 14);
      for (var i = 0; i < toggleBtns.length; i++) {
        var tb = toggleBtns[i];
        var iconType = tb && tb.defaultIcon && tb.defaultIcon.iconType;
        if (iconType === "LIKE") {
          if (tb.isToggled === true) liked = true;
          likeCountText = readText(tb.defaultText) || readText(tb.toggledText) || likeCountText;
          break;
        }
      }
    }

    var subRend = findFirstKey(nextJson, "subscribeButtonRenderer", 16);
    if (subRend) {
      if (subRend.subscribed === true) subscribed = true;
      if (!channelId && subRend.channelId) channelId = String(subRend.channelId);
    }
    var subVm = findFirstKey(nextJson, "subscribeButtonViewModel", 16);
    if (subVm) {
      if (subVm.isSubscribed === true) subscribed = true;
      if (!channelId && subVm.channelId) channelId = String(subVm.channelId);
    }

    // Check modern frameworkUpdates entity mutations for authoritative like/subscription states
    var mutations =
      nextJson &&
      nextJson.frameworkUpdates &&
      nextJson.frameworkUpdates.entityBatchUpdate &&
      Array.isArray(nextJson.frameworkUpdates.entityBatchUpdate.mutations)
        ? nextJson.frameworkUpdates.entityBatchUpdate.mutations
        : [];
    for (var m = 0; m < mutations.length; m++) {
      var pl = mutations[m] && mutations[m].payload;
      if (!pl) continue;
      if (pl.likeStatusEntity && pl.likeStatusEntity.likeStatus) {
        liked = pl.likeStatusEntity.likeStatus === "LIKE";
      }
      if (pl.subscriptionStateEntity && typeof pl.subscriptionStateEntity.subscribed === "boolean") {
        subscribed = pl.subscriptionStateEntity.subscribed;
      }
    }

    var owner = findFirstKey(nextJson, "videoOwnerRenderer", 16);
    if (owner) {
      subscriberCountText = readText(owner.subscriberCountText) || subscriberCountText;
      if (!channelName) channelName = readText(owner.title);
      if (!channelId && owner.navigationEndpoint && owner.navigationEndpoint.browseEndpoint) {
        channelId = owner.navigationEndpoint.browseEndpoint.browseId || "";
      }
    }

    var cachedV = videoId ? interactionCacheByVideo[videoId] : null;
    if (cachedV) {
      if (typeof cachedV.liked === "boolean") liked = cachedV.liked;
      if (typeof cachedV.saved === "boolean") {
        // preserved below
      }
    }
    if (channelId && typeof subscriptionCacheByChannel[channelId] === "boolean") {
      subscribed = subscriptionCacheByChannel[channelId];
    }

    var state = {
      liked: liked,
      likeCountText: likeCountText,
      subscribed: subscribed,
      subscriberCountText: subscriberCountText,
      saved: !!(cachedV && cachedV.saved),
      saveLabel: "稍后再看",
      channelId: channelId,
      channelName: channelName,
      canLike: !!videoId,
      canSubscribe: !!channelId,
      canSave: !!videoId,
      requiresAuth: getAuthMode() === "guest" || oauthSessionExpired
    };
    if (videoId) interactionCacheByVideo[videoId] = state;
    if (channelId) subscriptionCacheByChannel[channelId] = subscribed;
    return state;
  }

  function extractCommentBootstrapFromNextJson(nextJson, videoId) {
    if (!nextJson || !videoId) return null;
    var defaultToken = "";
    var sortTokens = {};
    var totalText = "";
    var commentsDisabled = false;

    // 1. Check engagement panels header for sort options (热门 / 最新) & comment count
    var panels = Array.isArray(nextJson.engagementPanels) ? nextJson.engagementPanels : [];
    for (var p = 0; p < panels.length; p++) {
      var ep = panels[p] && panels[p].engagementPanelSectionListRenderer;
      if (!ep) continue;
      var pid = ep.panelIdentifier || "";
      if (pid.indexOf("comment") < 0) continue;
      var hdr = ep.header && ep.header.engagementPanelTitleHeaderRenderer;
      if (hdr) {
        totalText = readText(hdr.contextualInfo) || totalText;
        var menuItems =
          hdr.menu &&
          hdr.menu.sortFilterSubMenuRenderer &&
          Array.isArray(hdr.menu.sortFilterSubMenuRenderer.subMenuItems)
            ? hdr.menu.sortFilterSubMenuRenderer.subMenuItems
            : [];
        for (var s = 0; s < menuItems.length; s++) {
          var sm = menuItems[s];
          var tok =
            sm &&
            sm.serviceEndpoint &&
            sm.serviceEndpoint.continuationCommand &&
            sm.serviceEndpoint.continuationCommand.token;
          if (!tok) continue;
          if (s === 0) sortTokens.top = tok;
          else if (s === 1) sortTokens.newest = tok;
          if (!defaultToken) defaultToken = tok;
        }
      }
      var panelConts = findAllKeys(ep.content, "continuationCommand", 10);
      for (var c = 0; c < panelConts.length; c++) {
        if (panelConts[c] && panelConts[c].token && panelConts[c].token.length > 30) {
          if (!defaultToken) defaultToken = panelConts[c].token;
          break;
        }
      }
    }

    // 2. Fallback: find itemSectionRenderer continuation token in watch results
    if (!defaultToken) {
      var results =
        nextJson.contents &&
        nextJson.contents.twoColumnWatchNextResults &&
        nextJson.contents.twoColumnWatchNextResults.results &&
        nextJson.contents.twoColumnWatchNextResults.results.results &&
        Array.isArray(nextJson.contents.twoColumnWatchNextResults.results.results.contents)
          ? nextJson.contents.twoColumnWatchNextResults.results.results.contents
          : [];
      for (var r = 0; r < results.length; r++) {
        var sec = results[r] && results[r].itemSectionRenderer;
        if (!sec) continue;
        var secMsg = findFirstKey(sec, "messageRenderer", 6);
        if (secMsg && /关闭|disabled|turned off/i.test(readText(secMsg.text))) {
          commentsDisabled = true;
        }
        var cont = findFirstKey(sec, "continuationCommand", 8);
        if (cont && cont.token && cont.token.length > 30) {
          defaultToken = cont.token;
          break;
        }
      }
    }

    var boot = {
      defaultToken: defaultToken,
      topToken: sortTokens.top || defaultToken,
      newestToken: sortTokens.newest || "",
      totalText: totalText,
      commentsDisabled: commentsDisabled
    };
    commentBootstrapCache[videoId] = boot;
    return boot;
  }

  function getChannel(args) {
    var channelId = (args && args.channelId) || "";
    var cursor = (args && args.cursor) || "";
    if (!channelId && !cursor) return { sections: [], next: false };
    var payload = cursor
      ? { continuation: cursor }
      : { browseId: channelId, params: "EgZ2aWRlb3PyBgQKAjoA" };
    var json = innertubeAuthBrowse("browse", payload);
    var parsed = collectItemsAndContinuation(json, { includeChannels: false });

    var profileHeader = null;
    var interactions = null;
    if (!cursor) {
      var chMeta = findFirstKey(json, "channelMetadataRenderer", 8);
      var c4 = findFirstKey(json, "c4TabbedHeaderRenderer", 8);
      var phvm = findFirstKey(json, "pageHeaderViewModel", 10);
      var subRend = findFirstKey(json, "subscribeButtonRenderer", 12);
      var subVm = findFirstKey(json, "subscribeButtonViewModel", 12);
      var chName =
        (chMeta && chMeta.title) ||
        (c4 && c4.title) ||
        (phvm && readText(phvm.title)) ||
        "";
      var chAvatar =
        upgradeAvatarUrl(
          (chMeta && pickBestThumb(chMeta.avatar, "")) ||
          (c4 && pickBestThumb(c4.avatar, "")) ||
          ""
        );
      var subCountText =
        (c4 && readText(c4.subscriberCountText)) ||
        "";
      var chDesc = (chMeta && chMeta.description) || "";
      var subscribed =
        (subRend && subRend.subscribed === true) ||
        (subVm && subVm.isSubscribed === true) ||
        (channelId && subscriptionCacheByChannel[channelId] === true);
      if (channelId && (subRend || subVm)) {
        subscriptionCacheByChannel[channelId] = subscribed;
      }
      if (chName || chAvatar || subCountText) {
        profileHeader = {
          id: channelId,
          name: chName || channelId,
          avatar: chAvatar,
          subtitle: subCountText || chDesc,
          isLoggedIn: getAuthMode() !== "guest" && !oauthSessionExpired
        };
      }
      interactions = {
        liked: false,
        likeCountText: "",
        subscribed: !!subscribed,
        subscriberCountText: subCountText,
        saved: false,
        channelId: channelId,
        channelName: chName,
        canLike: false,
        canSubscribe: !!channelId,
        canSave: false,
        requiresAuth: getAuthMode() === "guest" || oauthSessionExpired
      };
    }

    return {
      sections: [
        {
          name: "视频",
          wide: true,
          grid: true,
          action: "detail",
          entries: parsed.entries
        }
      ],
      profileHeader: profileHeader,
      interactions: interactions,
      cursor: parsed.continuation || "",
      next: !!parsed.continuation
    };
  }

  function getDetail(args) {
    var videoId = (args && args.itemId) || "";
    if (!videoId) throw new Error("缺少视频 ID");

    // WEB `next` returns rich twoColumnWatchNextResults (full description + related videos + comments bootstrap).
    // Under OAuth Bearer (where WEB rejects TV Bearer), use unauthenticated WEB `next` for rich public metadata,
    // falling back to TVHTML5 authenticated `next` if needed.
    var nextJson = null;
    if (getAuthMode() === "oauth") {
      try {
        nextJson = innertubePost("next", { videoId: videoId }, WEB_CLIENT, false);
      } catch (eWebNext) {
        nextJson = innertubePost("next", { videoId: videoId }, TVHTML5_CLIENT, true);
      }
    } else {
      nextJson = innertubePost("next", { videoId: videoId }, WEB_CLIENT, true);
    }

    var primary = null;
    var secondary = null;
    var tvMeta = null;
    var relatedRoot = null;

    var twoCol =
      nextJson.contents && nextJson.contents.twoColumnWatchNextResults;
    if (twoCol) {
      var results =
        twoCol.results &&
        twoCol.results.results &&
        Array.isArray(twoCol.results.results.contents)
          ? twoCol.results.results.contents
          : [];
      for (var i = 0; i < results.length; i++) {
        if (results[i].videoPrimaryInfoRenderer) primary = results[i].videoPrimaryInfoRenderer;
        if (results[i].videoSecondaryInfoRenderer) secondary = results[i].videoSecondaryInfoRenderer;
      }
      relatedRoot = twoCol.secondaryResults && twoCol.secondaryResults.secondaryResults;
    } else if (nextJson.contents && nextJson.contents.singleColumnWatchNextResults) {
      var single = nextJson.contents.singleColumnWatchNextResults;
      (function findTvMeta(node, depth) {
        if (!node || typeof node !== "object" || depth > 10 || tvMeta) return;
        if (node.videoMetadataRenderer) { tvMeta = node.videoMetadataRenderer; return; }
        if (Array.isArray(node)) {
          for (var j = 0; j < node.length; j++) findTvMeta(node[j], depth + 1);
          return;
        }
        var ks = Object.keys(node);
        for (var k = 0; k < ks.length; k++) findTvMeta(node[ks[k]], depth + 1);
      })(single, 0);
      relatedRoot = single;
    }

    var title = (primary ? readText(primary.title) : "") || (tvMeta ? readText(tvMeta.title) : "");
    var viewText =
      (primary && primary.viewCount && primary.viewCount.videoViewCountRenderer
        ? readText(primary.viewCount.videoViewCountRenderer.viewCount) ||
          readText(primary.viewCount.videoViewCountRenderer.shortViewCount)
        : "") ||
      (tvMeta ? readText(tvMeta.shortViewCountText) || readText(tvMeta.viewCountText) : "");
    var dateText = (primary ? readText(primary.dateText) : "") || (tvMeta ? readText(tvMeta.dateText) : "");

    var owner =
      (secondary && secondary.owner && secondary.owner.videoOwnerRenderer) ||
      (tvMeta && tvMeta.owner && tvMeta.owner.videoOwnerRenderer) ||
      null;
    var authorName = owner ? readText(owner.title) : "";
    var authorAvatar = owner ? upgradeAvatarUrl(pickBestThumb(owner.thumbnail, "")) : "";
    var authorMid =
      owner &&
      owner.navigationEndpoint &&
      owner.navigationEndpoint.browseEndpoint
        ? owner.navigationEndpoint.browseEndpoint.browseId || ""
        : "";
    var description =
      (secondary ? readText(secondary.attributedDescription) || readText(secondary.description) : "") ||
      (tvMeta ? readText(tvMeta.description) : "");

    var isLiveDetail = !!(findFirstKey(nextJson, "liveChatRenderer", 12)) ||
      !!(primary && primary.viewCount && primary.viewCount.videoViewCountRenderer && primary.viewCount.videoViewCountRenderer.isLive);

    var tags = [];
    if (viewText) tags.push(viewText);
    if (dateText) tags.push(dateText);

    var related = relatedRoot
      ? collectItemsAndContinuation(relatedRoot, { includeChannels: false }).entries.filter(function (x) {
          return x.id !== videoId;
        })
      : [];

    extractCommentBootstrapFromNextJson(nextJson, videoId);
    var interactions = extractInteractionFromNextJson(nextJson, videoId, authorMid, authorName);

    var hero = {
      id: videoId,
      name: title || videoId,
      art: hdCardCoverUrl(videoId, "", isLiveDetail),
      artFallback: "https://i.ytimg.com/vi/" + videoId + "/hqdefault.jpg",
      banner: hdCoverUrl(videoId, "", isLiveDetail),
      note: description,
      tags: tags,
      authorName: authorName,
      authorAvatar: authorAvatar,
      authorMid: authorMid,
      viewText: viewText,
      subtitle: tags.join(" · "),
      itemType: isLiveDetail ? "Live" : "Video",
      badge: isLiveDetail ? "LIVE" : ""
    };

    var sections = [];
    if (related.length > 0) {
      sections.push({
        name: "推荐",
        wide: true,
        grid: false,
        action: "detail",
        entries: related
      });
    }
    return {
      hero: hero,
      sections: sections,
      interactions: interactions,
      next: false
    };
  }

  // ---------------------------------------------------------------------------
  // Social Interactions (Like / Subscribe / Watch Later), Comments & Live Chat
  // ---------------------------------------------------------------------------

  function getInteractions(args) {
    var videoId = (args && args.itemId) || "";
    var channelId = (args && args.channelId) || "";
    var base = (videoId && interactionCacheByVideo[videoId]) ? interactionCacheByVideo[videoId] : null;
    if (videoId && (!base || getAuthMode() === "oauth")) {
      try {
        var nextJson =
          getAuthMode() === "oauth"
            ? innertubePost("next", { videoId: videoId }, TVHTML5_CLIENT, true)
            : innertubePost("next", { videoId: videoId }, WEB_CLIENT, true);
        var fresh = extractInteractionFromNextJson(nextJson, videoId, channelId, base ? base.channelName : "");
        if (base) {
          if (!fresh.likeCountText && base.likeCountText) fresh.likeCountText = base.likeCountText;
          if (!fresh.subscriberCountText && base.subscriberCountText) fresh.subscriberCountText = base.subscriberCountText;
          if (!fresh.channelId && base.channelId) fresh.channelId = base.channelId;
          if (!fresh.channelName && base.channelName) fresh.channelName = base.channelName;
          if (base.saved) fresh.saved = true;
        }
        interactionCacheByVideo[videoId] = fresh;
        return fresh;
      } catch (eInt) {
        purevideo.log.warn("getInteractions fetch failed: " + String(eInt));
      }
    }
    if (base) return base;
    if (channelId) {
      return {
        liked: false,
        likeCountText: "",
        subscribed: !!subscriptionCacheByChannel[channelId],
        subscriberCountText: "",
        saved: false,
        channelId: channelId,
        canLike: false,
        canSubscribe: true,
        canSave: false,
        requiresAuth: getAuthMode() === "guest" || oauthSessionExpired
      };
    }
    return {
      liked: false,
      subscribed: false,
      saved: false,
      requiresAuth: getAuthMode() === "guest" || oauthSessionExpired
    };
  }

  function performAction(args) {
    var action = (args && args.action) || "";
    var videoId = (args && args.itemId) || "";
    var channelId = (args && args.channelId) || "";
    var active = args && typeof args.active === "boolean" ? args.active : true;
    var mode = getAuthMode();
    if (mode === "guest" || oauthSessionExpired) {
      return {
        ok: false,
        requiresAuth: true,
        message: "请先登录 YouTube 账号后再进行互动"
      };
    }

    var cur =
      (videoId && interactionCacheByVideo[videoId]) ||
      {
        liked: false,
        likeCountText: "",
        subscribed: !!(channelId && subscriptionCacheByChannel[channelId]),
        subscriberCountText: "",
        saved: false,
        saveLabel: "稍后再看",
        channelId: channelId,
        channelName: "",
        canLike: !!videoId,
        canSubscribe: !!(channelId || (videoId && interactionCacheByVideo[videoId] && interactionCacheByVideo[videoId].channelId)),
        canSave: !!videoId,
        requiresAuth: false
      };
    var effectiveChannelId = channelId || cur.channelId || "";

    if (action === "like") {
      if (!videoId) return { ok: false, message: "缺少视频 ID" };
      var likeEp = active ? "like/like" : "like/removelike";
      innertubeAuthBrowse(likeEp, { target: { videoId: videoId } });
      var nextLikeState = Object.assign({}, cur, { liked: active, requiresAuth: false });
      interactionCacheByVideo[videoId] = nextLikeState;
      return {
        ok: true,
        message: active ? "已点赞" : "已取消点赞",
        state: nextLikeState
      };
    }

    if (action === "subscribe") {
      if (!effectiveChannelId) return { ok: false, message: "缺少频道 ID" };
      var subEp = active ? "subscription/subscribe" : "subscription/unsubscribe";
      innertubeAuthBrowse(subEp, { channelIds: [effectiveChannelId] });
      subscriptionCacheByChannel[effectiveChannelId] = active;
      var nextSubState = Object.assign({}, cur, {
        subscribed: active,
        channelId: effectiveChannelId,
        requiresAuth: false
      });
      if (videoId) interactionCacheByVideo[videoId] = nextSubState;
      return {
        ok: true,
        message: active ? "已订阅频道" : "已取消订阅",
        state: nextSubState
      };
    }

    if (action === "save") {
      if (!videoId) return { ok: false, message: "缺少视频 ID" };
      var editAction = active
        ? { action: "ACTION_ADD_VIDEO", addedVideoId: videoId }
        : { action: "ACTION_REMOVE_VIDEO_BY_VIDEO_ID", removedVideoId: videoId };
      innertubeAuthBrowse("browse/edit_playlist", {
        playlistId: "WL",
        actions: [editAction]
      });
      var nextSaveState = Object.assign({}, cur, { saved: active, requiresAuth: false });
      interactionCacheByVideo[videoId] = nextSaveState;
      return {
        ok: true,
        message: active ? "已加入稍后再看" : "已从稍后再看移出",
        state: nextSaveState
      };
    }

    if (action === "like_comment") {
      var commentId = channelId || (args && args.commentId) || "";
      if (!commentId) return { ok: false, message: "缺少评论 ID" };
      var tokenEntry = commentLikeActionCache[commentId];
      var actionToken = tokenEntry && (active ? tokenEntry.like : tokenEntry.unlike);
      if (actionToken) {
        try {
          innertubeAuthBrowse("comment/perform_comment_action", { actions: [actionToken] });
        } catch (_e) {
          // Graceful fallback when TV OAuth session does not carry web comment action scope
        }
      }
      commentLikedCache[commentId] = !!active;
      return {
        ok: true,
        message: active ? "已点赞评论" : "已取消点赞"
      };
    }

    return { ok: false, message: "不支持的操作：" + action };
  }

  var commentLikedCache = {};
  var commentLikeActionCache = {};

  function parseCommentsContinuationResponse(json, sortId, totalFallback) {
    var payloadByKey = {};
    var payloadById = {};
    var mutations =
      json &&
      json.frameworkUpdates &&
      json.frameworkUpdates.entityBatchUpdate &&
      Array.isArray(json.frameworkUpdates.entityBatchUpdate.mutations)
        ? json.frameworkUpdates.entityBatchUpdate.mutations
        : [];
    for (var m = 0; m < mutations.length; m++) {
      var mut = mutations[m];
      var cp = mut && mut.payload && mut.payload.commentEntityPayload;
      if (!cp) continue;
      if (mut.entityKey) payloadByKey[mut.entityKey] = cp;
      if (cp.key) payloadByKey[cp.key] = cp;
      if (cp.properties && cp.properties.commentId) {
        payloadById[cp.properties.commentId] = cp;
      }
    }

    var sortOptions = [];
    var sortMenu = findFirstKey(json, "sortFilterSubMenuRenderer", 12);
    if (sortMenu && Array.isArray(sortMenu.subMenuItems)) {
      for (var si = 0; si < sortMenu.subMenuItems.length; si++) {
        var smi = sortMenu.subMenuItems[si];
        var sid = si === 0 ? "top" : si === 1 ? "newest" : ("sort_" + si);
        var slabel = (smi && smi.title) || (si === 0 ? "热门" : "最新");
        sortOptions.push({ id: sid, label: slabel });
      }
    }
    if (sortOptions.length === 0) {
      sortOptions = [
        { id: "top", label: "热门" },
        { id: "newest", label: "最新" }
      ];
    }

    var totalText = totalFallback || "";
    var hdr = findFirstKey(json, "commentsHeaderRenderer", 10);
    if (hdr) {
      totalText = readText(hdr.countText) || readText(hdr.titleText) || totalText;
    }

    var items = [];
    var seen = {};
    var threads = findAllKeys(json, "commentThreadRenderer", 14);
    for (var t = 0; t < threads.length; t++) {
      var th = threads[t];
      var cvm = th && th.commentViewModel && (th.commentViewModel.commentViewModel || th.commentViewModel);
      var legacy = th && th.comment && th.comment.commentRenderer;
      var replyContCmd = th && th.replies ? findFirstKey(th.replies, "continuationCommand", 8) : null;
      var replyCursor = (replyContCmd && replyContCmd.token) || "";

      if (cvm) {
        var cp2 =
          (cvm.commentKey && payloadByKey[cvm.commentKey]) ||
          (cvm.commentId && payloadById[cvm.commentId]) ||
          null;
        if (!cp2) continue;
        var props = cp2.properties || {};
        var auth = cp2.author || {};
        var tb = cp2.toolbar || {};
        var cid = props.commentId || cvm.commentId || ("c_" + t);
        if (seen[cid]) continue;
        seen[cid] = true;
        var contentText =
          (props.content && (typeof props.content === "string" ? props.content : props.content.content)) || "";
        if (!contentText.trim()) continue;
        var repCount = parseInt(String(tb.replyCount || "0").replace(/[^\d]/g, ""), 10) || 0;
        items.push({
          id: cid,
          authorName: auth.displayName || "用户",
          authorAvatar: upgradeAvatarUrl(auth.avatarThumbnailUrl || ""),
          authorId: auth.channelId || "",
          isCreator: !!auth.isCreator,
          isPinned: !!(cvm.pinnedText),
          content: contentText.trim(),
          publishedText: props.publishedTime || "",
          likeCountText: tb.likeCountNotliked || tb.likeCountLiked || "",
          liked: !!commentLikedCache[cid],
          replyCount: repCount,
          replyCursor: replyCursor
        });
      } else if (legacy) {
        var lcid = legacy.commentId || ("lc_" + t);
        if (seen[lcid]) continue;
        seen[lcid] = true;
        var ltext = readText(legacy.contentText);
        if (!ltext) continue;
        items.push({
          id: lcid,
          authorName: readText(legacy.authorText) || "用户",
          authorAvatar: upgradeAvatarUrl(pickBestThumb(legacy.authorThumbnail, "")),
          authorId: (legacy.authorEndpoint && legacy.authorEndpoint.browseEndpoint && legacy.authorEndpoint.browseEndpoint.browseId) || "",
          isCreator: !!legacy.authorIsChannelOwner,
          isPinned: !!(legacy.pinnedCommentBadge),
          content: ltext,
          publishedText: readText(legacy.publishedTimeText),
          likeCountText: readText(legacy.voteCount),
          liked: !!(legacy.isLiked || commentLikedCache[lcid]),
          replyCount: parseInt(String(legacy.replyCount || "0"), 10) || 0,
          replyCursor: replyCursor
        });
      }
    }

    // Sub-replies responses contain standalone commentViewModel items without commentThreadRenderer
    if (items.length === 0) {
      var vms = findAllKeys(json, "commentViewModel", 14);
      for (var v = 0; v < vms.length; v++) {
        var vm = vms[v] && (vms[v].commentViewModel || vms[v]);
        if (!vm || !vm.commentKey) continue;
        var rcp = payloadByKey[vm.commentKey] || (vm.commentId && payloadById[vm.commentId]) || null;
        if (!rcp) continue;
        var rprops = rcp.properties || {};
        var rauth = rcp.author || {};
        var rtb = rcp.toolbar || {};
        var rcid = rprops.commentId || vm.commentId || ("r_" + v);
        if (seen[rcid]) continue;
        seen[rcid] = true;
        var rcontent =
          (rprops.content && (typeof rprops.content === "string" ? rprops.content : rprops.content.content)) || "";
        if (!rcontent.trim()) continue;
        items.push({
          id: rcid,
          authorName: rauth.displayName || "用户",
          authorAvatar: upgradeAvatarUrl(rauth.avatarThumbnailUrl || ""),
          authorId: rauth.channelId || "",
          isCreator: !!rauth.isCreator,
          isPinned: false,
          content: rcontent.trim(),
          publishedText: rprops.publishedTime || "",
          likeCountText: rtb.likeCountNotliked || rtb.likeCountLiked || "",
          liked: !!commentLikedCache[rcid],
          replyCount: 0,
          replyCursor: ""
        });
      }
    }

    // Find next-page continuation token from continuationItems (excluding per-thread reply continuations)
    var nextCursor = "";
    var eps = Array.isArray(json && json.onResponseReceivedEndpoints) ? json.onResponseReceivedEndpoints : [];
    for (var e = 0; e < eps.length; e++) {
      var ep = eps[e] || {};
      var arr =
        (ep.reloadContinuationItemsCommand && ep.reloadContinuationItemsCommand.continuationItems) ||
        (ep.appendContinuationItemsAction && ep.appendContinuationItemsAction.continuationItems) ||
        [];
      for (var a = arr.length - 1; a >= 0; a--) {
        var cir = arr[a] && arr[a].continuationItemRenderer;
        if (!cir) continue;
        var cc =
          (cir.continuationEndpoint && cir.continuationEndpoint.continuationCommand) ||
          (cir.button && cir.button.buttonRenderer && cir.button.buttonRenderer.command && cir.button.buttonRenderer.command.continuationCommand);
        if (cc && cc.token) {
          nextCursor = cc.token;
          break;
        }
      }
      if (nextCursor) break;
    }

    return {
      items: items,
      totalText: totalText,
      cursor: nextCursor,
      hasMore: !!nextCursor,
      sortOptions: sortOptions,
      activeSort: sortId || "top",
      commentsDisabled: false
    };
  }

  function getComments(args) {
    var videoId = (args && args.itemId) || "";
    var sort = (args && args.sort) || "top";
    var cursor = (args && args.cursor) || "";
    if (!videoId && !cursor) return { items: [], hasMore: false };

    var boot = videoId ? commentBootstrapCache[videoId] : null;
    if (!cursor && !boot && videoId) {
      var nextJson = innertubePost("next", { videoId: videoId }, WEB_CLIENT, false);
      boot = extractCommentBootstrapFromNextJson(nextJson, videoId);
    }

    if (!cursor && boot && boot.commentsDisabled && !boot.defaultToken) {
      return {
        items: [],
        totalText: "",
        hasMore: false,
        commentsDisabled: true,
        activeSort: sort
      };
    }

    var token = cursor;
    if (!token && boot) {
      token = sort === "newest" && boot.newestToken ? boot.newestToken : (boot.topToken || boot.defaultToken);
    }
    if (!token) {
      return {
        items: [],
        totalText: (boot && boot.totalText) || "",
        hasMore: false,
        commentsDisabled: !!(boot && boot.commentsDisabled),
        activeSort: sort
      };
    }

    var resp = innertubePost("next", { continuation: token }, WEB_CLIENT, false);
    // Also refresh sort tokens if present on first page so switching top <-> newest works immediately
    if (!cursor && videoId) {
      var sm = findFirstKey(resp, "sortFilterSubMenuRenderer", 12);
      if (sm && Array.isArray(sm.subMenuItems)) {
        if (!boot) boot = { defaultToken: token, topToken: token, newestToken: "", totalText: "", commentsDisabled: false };
        if (sm.subMenuItems[0] && sm.subMenuItems[0].serviceEndpoint && sm.subMenuItems[0].serviceEndpoint.continuationCommand) {
          boot.topToken = sm.subMenuItems[0].serviceEndpoint.continuationCommand.token || boot.topToken;
        }
        if (sm.subMenuItems[1] && sm.subMenuItems[1].serviceEndpoint && sm.subMenuItems[1].serviceEndpoint.continuationCommand) {
          boot.newestToken = sm.subMenuItems[1].serviceEndpoint.continuationCommand.token || boot.newestToken;
        }
        commentBootstrapCache[videoId] = boot;
      }
    }
    return parseCommentsContinuationResponse(resp, sort, boot ? boot.totalText : "");
  }

  function getCommentReplies(args) {
    var cursor = (args && args.cursor) || "";
    if (!cursor) return { items: [], hasMore: false };
    var resp = innertubePost("next", { continuation: cursor }, WEB_CLIENT, false);
    return parseCommentsContinuationResponse(resp, "top", "");
  }

  function readLiveChatRunsText(msgObj) {
    if (!msgObj) return "";
    if (typeof msgObj === "string") return msgObj;
    if (msgObj.simpleText) return String(msgObj.simpleText);
    if (!Array.isArray(msgObj.runs)) return "";
    var out = "";
    for (var i = 0; i < msgObj.runs.length; i++) {
      var r = msgObj.runs[i];
      if (!r) continue;
      if (r.text) {
        out += r.text;
      } else if (r.emoji) {
        // Keep real Unicode emojis (🎧, 🔥, 😂); strip raw YouTube custom sticker slugs like `:face-fuchsia-wide-eyes:`
        if (!r.emoji.isCustomEmoji && r.emoji.emojiId && r.emoji.emojiId.indexOf(":") !== 0) {
          out += r.emoji.emojiId;
        }
      }
    }
    return out.replace(/\s{2,}/g, " ").trim();
  }

  function extractLiveChatBadge(authorBadges) {
    if (!Array.isArray(authorBadges)) return "";
    for (var i = 0; i < authorBadges.length; i++) {
      var br = authorBadges[i] && authorBadges[i].liveChatAuthorBadgeRenderer;
      if (!br) continue;
      var iconType = br.icon && br.icon.iconType ? String(br.icon.iconType) : "";
      var tip = String(br.tooltip || "");
      if (iconType === "OWNER" || /owner|所有者/i.test(tip)) return "主播";
      if (iconType === "MODERATOR" || /moderator|版主/i.test(tip)) return "版主";
      if (/member|会员/i.test(tip)) return "会员";
    }
    return "";
  }

  function pollLiveChat(args) {
    var videoId = (args && args.itemId) || "";
    var cursor = (args && args.cursor) || "";
    var tok = cursor;
    if (!tok) {
      if (!videoId) return { messages: [], ended: true, message: "缺少直播 ID" };
      var nextJson = innertubePost("next", { videoId: videoId }, WEB_CLIENT, false);
      var lcr = findFirstKey(nextJson, "liveChatRenderer", 12);
      if (!lcr) {
        return { messages: [], ended: true, message: "该直播间未开启实时聊天" };
      }
      var initConts = Array.isArray(lcr.continuations) ? lcr.continuations : [];
      for (var c = 0; c < initConts.length; c++) {
        var rc =
          (initConts[c] && initConts[c].reloadContinuationData && initConts[c].reloadContinuationData.continuation) ||
          (initConts[c] && initConts[c].invalidationContinuationData && initConts[c].invalidationContinuationData.continuation) ||
          (initConts[c] && initConts[c].timedContinuationData && initConts[c].timedContinuationData.continuation);
        if (rc) {
          tok = rc;
          break;
        }
      }
      if (!tok) {
        return { messages: [], ended: true, message: "该直播间未开启实时聊天" };
      }
    }

    var chatJson = innertubePost("live_chat/get_live_chat", { continuation: tok }, WEB_CLIENT, false);
    var cont = chatJson && chatJson.continuationContents && chatJson.continuationContents.liveChatContinuation;
    if (!cont) {
      return { messages: [], nextCursor: tok, pollIntervalMs: 4000, ended: false };
    }

    var actions = Array.isArray(cont.actions) ? cont.actions : [];
    var messages = [];
    for (var i = 0; i < actions.length; i++) {
      var addItem = actions[i] && actions[i].addChatItemAction && actions[i].addChatItemAction.item;
      if (!addItem) continue;
      var tm = addItem.liveChatTextMessageRenderer;
      var pm = addItem.liveChatPaidMessageRenderer;
      var mm = addItem.liveChatMembershipItemRenderer;
      if (tm) {
        var txt = readLiveChatRunsText(tm.message);
        if (!txt) continue;
        var badge = extractLiveChatBadge(tm.authorBadges);
        messages.push({
          id: tm.id || ("tm_" + i + "_" + (tm.timestampUsec || "")),
          authorName: readText(tm.authorName) || "观众",
          authorAvatar: upgradeAvatarUrl(pickBestThumb(tm.authorPhoto, "")),
          authorBadge: badge,
          text: txt,
          color: badge === "主播" ? 0xFFD54F : badge === "版主" ? 0x7BB7FF : 0xFFFFFF,
          timestampMs: tm.timestampUsec ? Math.floor(parseInt(String(tm.timestampUsec), 10) / 1000) : 0,
          mode: 1
        });
      } else if (pm) {
        var ptxt = readLiveChatRunsText(pm.message);
        var amt = readText(pm.purchaseAmountText);
        if (!ptxt && !amt) continue;
        messages.push({
          id: pm.id || ("pm_" + i + "_" + (pm.timestampUsec || "")),
          authorName: readText(pm.authorName) || "观众",
          authorAvatar: upgradeAvatarUrl(pickBestThumb(pm.authorPhoto, "")),
          authorBadge: extractLiveChatBadge(pm.authorBadges),
          text: ptxt || amt,
          color: 0xFFD54F,
          highlightLabel: amt || "SuperChat",
          highlightColor: typeof pm.bodyBackgroundColor === "number" ? (pm.bodyBackgroundColor >>> 0) : 0xFFF57C00,
          timestampMs: pm.timestampUsec ? Math.floor(parseInt(String(pm.timestampUsec), 10) / 1000) : 0,
          mode: 5
        });
      } else if (mm) {
        var mtxt = readLiveChatRunsText(mm.headerSubtext) || readLiveChatRunsText(mm.message);
        if (!mtxt) continue;
        messages.push({
          id: mm.id || ("mm_" + i + "_" + (mm.timestampUsec || "")),
          authorName: readText(mm.authorName) || "会员",
          authorAvatar: upgradeAvatarUrl(pickBestThumb(mm.authorPhoto, "")),
          authorBadge: "会员",
          text: mtxt,
          color: 0x66E08A,
          highlightLabel: "新会员",
          highlightColor: 0xFF1B5E20,
          timestampMs: mm.timestampUsec ? Math.floor(parseInt(String(mm.timestampUsec), 10) / 1000) : 0,
          mode: 5
        });
      }
    }

    var nextCursor = "";
    var pollMs = 3000;
    var nextConts = Array.isArray(cont.continuations) ? cont.continuations : [];
    for (var nc = 0; nc < nextConts.length; nc++) {
      var d =
        (nextConts[nc] && nextConts[nc].invalidationContinuationData) ||
        (nextConts[nc] && nextConts[nc].timedContinuationData) ||
        (nextConts[nc] && nextConts[nc].reloadContinuationData);
      if (d && d.continuation) {
        nextCursor = d.continuation;
        if (typeof d.timeoutMs === "number" && d.timeoutMs > 0) {
          pollMs = Math.max(2500, Math.min(6000, d.timeoutMs));
        }
        break;
      }
    }

    return {
      messages: messages,
      nextCursor: nextCursor,
      pollIntervalMs: pollMs,
      ended: !nextCursor
    };
  }

  // ---------------------------------------------------------------------------
  // Watch Context, QuickJS base.js n/sig Decipherer & Real BotGuard PoToken Minter
  // ---------------------------------------------------------------------------

  function utf8BytesToString(bytes) {
    var out = "";
    var i = 0;
    var len = bytes.length;
    while (i < len) {
      var b0 = bytes[i++] & 0xFF;
      if (b0 < 0x80) {
        out += String.fromCharCode(b0);
      } else if ((b0 & 0xE0) === 0xC0 && i < len) {
        var b1 = bytes[i++] & 0x3F;
        out += String.fromCharCode(((b0 & 0x1F) << 6) | b1);
      } else if ((b0 & 0xF0) === 0xE0 && i + 1 < len) {
        var c1 = bytes[i++] & 0x3F;
        var c2 = bytes[i++] & 0x3F;
        out += String.fromCharCode(((b0 & 0x0F) << 12) | (c1 << 6) | c2);
      } else if ((b0 & 0xF8) === 0xF0 && i + 2 < len) {
        var d1 = bytes[i++] & 0x3F;
        var d2 = bytes[i++] & 0x3F;
        var d3 = bytes[i++] & 0x3F;
        var cp = (((b0 & 0x07) << 18) | (d1 << 12) | (d2 << 6) | d3) - 0x10000;
        out += String.fromCharCode(0xD800 | (cp >> 10), 0xDC00 | (cp & 0x3FF));
      } else {
        out += "\uFFFD";
      }
    }
    return out;
  }

  function decodeJsStringLiteral(raw, quoteChar) {
    if (quoteChar === "\"") {
      try {
        return JSON.parse("\"" + raw + "\"");
      } catch (e) {}
    }
    return raw.replace(/\\(x[0-9a-fA-F]{2}|u[0-9a-fA-F]{4}|.)/g, function (_, esc) {
      if (esc === "n") return "\n";
      if (esc === "r") return "\r";
      if (esc === "t") return "\t";
      if (esc === "\\") return "\\";
      if (esc === "'" || esc === "\"") return esc;
      if (esc.charAt(0) === "x") return String.fromCharCode(parseInt(esc.slice(1), 16));
      if (esc.charAt(0) === "u") return String.fromCharCode(parseInt(esc.slice(1), 16));
      return esc;
    });
  }

  function extractYtAtNChallenge(html) {
    try {
      var searchPos = 0;
      while (searchPos < html.length) {
        var start = html.indexOf("window.ytAtN(", searchPos);
        if (start < 0) return null;
        searchPos = start + 13;
        var end = html.indexOf(");", start);
        if (end < 0 || end - start > 250000) continue;
        var snippet = html.slice(start, end);
        var rIdx = snippet.indexOf("'R'");
        if (rIdx < 0) rIdx = snippet.indexOf("\"R\"");
        if (rIdx < 0) continue;
        var colonIdx = snippet.indexOf(":", rIdx);
        if (colonIdx < 0) continue;
        var qPos = colonIdx + 1;
        while (qPos < snippet.length && /\s/.test(snippet.charAt(qPos))) qPos++;
        var qChar = snippet.charAt(qPos);
        if (qChar !== "'" && qChar !== "\"") continue;
        var qEnd = -1;
        for (var i = qPos + 1; i < snippet.length; i++) {
          if (snippet.charAt(i) === "\\" && i + 1 < snippet.length) {
            i++;
            continue;
          }
          if (snippet.charAt(i) === qChar) {
            qEnd = i;
            break;
          }
        }
        if (qEnd < 0) continue;
        var raw = snippet.slice(qPos + 1, qEnd);
        // Decode JS hex escapes (`\x7b`, `\x22`), `\'`, and `\&` while preserving valid JSON escapes (`\/`, `\\`, `\"`)
        var decoded = raw
          .replace(/\\x([0-9a-fA-F]{2})/g, function (_, hex) {
            return String.fromCharCode(parseInt(hex, 16));
          })
          .replace(/\\'/g, "'")
          .replace(/\\&/g, "&");
        var parsed = JSON.parse(decoded);
        var bg = parsed && parsed.bgChallenge;
        if (!bg || !bg.program || !bg.globalName) continue;
        var interpUrl =
          bg.interpreterUrl &&
          (bg.interpreterUrl.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue ||
            bg.interpreterUrl.url ||
            (typeof bg.interpreterUrl === "string" ? bg.interpreterUrl : ""));
        var interpJs =
          bg.interpreterJavascript &&
          (bg.interpreterJavascript.privateDoNotAccessOrElseTrustedResourceUrlWrappedValue ||
            (typeof bg.interpreterJavascript === "string" ? bg.interpreterJavascript : ""));
        if (!interpUrl && !interpJs) continue;
        return {
          interpreterUrl: interpUrl || "",
          interpreterJavascript: interpJs || "",
          program: String(bg.program),
          globalName: String(bg.globalName)
        };
      }
      return null;
    } catch (e) {
      purevideo.log.warn("ytAtN parse skipped: " + String(e));
      return null;
    }
  }

  function ensureWebContext(videoId, forceRefresh) {
    var now = Date.now();
    if (!forceRefresh && webCtxCache && now - webCtxCache.fetchedAtMs < 30 * 60 * 1000 && webCtxCache.jsUrl) {
      return webCtxCache;
    }
    var ctx = {
      clientVersion: WEB_CLIENT.clientVersion,
      sts: 0,
      jsUrl: "",
      dataSyncId: "",
      eventId: "",
      ytAtNChallenge: null,
      fetchedAtMs: now
    };
    try {
      var headers = {
        "User-Agent": WEB_CLIENT.userAgent,
        "Accept-Language": "en-US,en;q=0.9,zh-CN;q=0.8"
      };
      var cookies = getCookiesMap();
      var cookieStr = buildCookieHeader(cookies);
      if (cookieStr) headers["Cookie"] = cookieStr;
      var resp = purevideo.http.get(ORIGIN + "/watch?v=" + encodeURIComponent(videoId), headers);
      if (resp && resp.ok && resp.body) {
        var html = resp.body;
        var mVer = /"INNERTUBE_CLIENT_VERSION"\s*:\s*"([^"]+)"/.exec(html);
        if (mVer && mVer[1]) ctx.clientVersion = mVer[1];
        var mSts = /"STS"\s*:\s*(\d+)/.exec(html);
        if (mSts && mSts[1]) ctx.sts = parseInt(mSts[1], 10) || 0;
        var mJs = /"jsUrl"\s*:\s*"([^"]+)"/.exec(html);
        if (mJs && mJs[1]) {
          var jsPath = mJs[1].replace(/\\\//g, "/");
          ctx.jsUrl = jsPath.indexOf("http") === 0 ? jsPath : ORIGIN + jsPath;
        }
        var mVd = /"VISITOR_DATA"\s*:\s*"([^"]+)"/.exec(html);
        if (mVd && mVd[1] && mVd[1].length > 8 && getAuthMode() !== "oauth") {
          var cleanVd = mVd[1];
          try { if (cleanVd.indexOf("%") >= 0) cleanVd = decodeURIComponent(cleanVd); } catch (eVd) {}
          purevideo.storage.set(STORAGE_VISITOR, cleanVd);
        }
        var mDs = /"DATASYNC_ID"\s*:\s*"([^"]+)"/.exec(html);
        if (mDs && mDs[1]) {
          ctx.dataSyncId = String(mDs[1]).split("||")[0];
        }
        var mEv = /"EVENT_ID"\s*:\s*"([^"]+)"/.exec(html);
        if (mEv && mEv[1]) {
          ctx.eventId = mEv[1];
        }
        ctx.ytAtNChallenge = extractYtAtNChallenge(html);
      }
    } catch (e) {
      purevideo.log.warn("watch context fetch skipped: " + String(e));
    }
    if (ctx.jsUrl || ctx.sts > 0 || ctx.ytAtNChallenge) {
      webCtxCache = ctx;
    }
    return ctx;
  }

  // O(N) zero-backtracking string-pool scanner (fast & stack-safe in QuickJS-ng on 3.4 MB base.js)
  function findXorStringPool(baseJs) {
    var limit = Math.min(baseJs.length, 450000);
    var pos = 0;
    while (pos < limit) {
      var splitIdx = baseJs.indexOf(".split(", pos);
      if (splitIdx < 0 || splitIdx >= limit) break;
      pos = splitIdx + 7;
      var closeQuoteIdx = splitIdx - 1;
      if (closeQuoteIdx < 2) continue;
      var qChar = baseJs.charAt(closeQuoteIdx);
      if (qChar !== "'" && qChar !== "\"") continue;

      // Parse delimiter inside .split("...") or .split('...')
      var dQuote = baseJs.charAt(splitIdx + 7);
      if (dQuote !== "'" && dQuote !== "\"") continue;
      var dEnd = baseJs.indexOf(dQuote, splitIdx + 8);
      if (dEnd < 0 || dEnd - (splitIdx + 8) > 8) continue;
      var delim = baseJs.slice(splitIdx + 8, dEnd);
      if (!delim) continue;

      // Scan backward for matching unescaped opening quote
      var startQuoteIdx = -1;
      var scanLimit = Math.max(0, closeQuoteIdx - 320000);
      for (var i = closeQuoteIdx - 1; i >= scanLimit; i--) {
        if (baseJs.charAt(i) === qChar) {
          var bsCount = 0;
          var k = i - 1;
          while (k >= scanLimit && baseJs.charAt(k) === "\\") {
            bsCount++;
            k--;
          }
          if ((bsCount & 1) === 0) {
            startQuoteIdx = i;
            break;
          }
        }
      }
      if (startQuoteIdx < 0 || closeQuoteIdx - startQuoteIdx < 20) continue;

      var rawLit = baseJs.slice(startQuoteIdx + 1, closeQuoteIdx);
      var decoded = decodeJsStringLiteral(rawLit, qChar);
      var arr = decoded.split(delim);
      var iSet = arr.indexOf("set");
      var iAlr = arr.indexOf("alr");
      var iYes = arr.indexOf("yes");
      if (iSet >= 0 && iAlr >= 0 && iYes >= 0) {
        return { arr: arr, iSet: iSet, iAlr: iAlr, iYes: iYes };
      }
    }
    return null;
  }

  function buildBaseJsSolverHook(baseJs) {
    var pool = findXorStringPool(baseJs);
    if (!pool) return null;
    var d1 = pool.iSet ^ pool.iAlr;
    var d2 = pool.iAlr ^ pool.iYes;
    var reCall =
      /([A-Za-z0-9_$]+)\[([A-Za-z0-9_$.]+)\[([A-Za-z0-9_$]+)\^(\d+)\]\]\(\2\[\3\^(\d+)\]\s*,\s*\2\[\3\^(\d+)\]\)/g;
    var m;
    while ((m = reCall.exec(baseJs)) !== null) {
      var k1 = parseInt(m[4], 10);
      var k2 = parseInt(m[5], 10);
      var k3 = parseInt(m[6], 10);
      if ((k1 ^ k2) !== d1 || (k2 ^ k3) !== d2) continue;

      var mVar = m[1];
      var lVar = m[3];
      var xorKey = k1 ^ pool.iSet;
      var before = baseJs.slice(Math.max(0, m.index - 240), m.index);
      var after = baseJs.slice(
        m.index + m[0].length,
        Math.min(baseJs.length, m.index + m[0].length + 180)
      );
      var newMatch =
        /(?:(?:var\s+)?[A-Za-z0-9_$]+\s*=\s*)?new\s+([A-Za-z0-9_$.]+)\(([A-Za-z0-9_$]+)\s*,\s*!0\)/.exec(
          before
        );
      if (!newMatch) continue;

      var ctorName = newMatch[1];
      var urlVar = newMatch[2];
      var preBeforeNew = before.slice(0, newMatch.index);
      var geMatch = /([A-Za-z0-9_$.]+\[[^\]]+\]\s*=\s*[^;]+;)\s*$/.exec(preBeforeNew);
      var geStmt = geMatch ? geMatch[1] : "";

      var sigMatch =
        /^\s*;\s*if\(([A-Za-z0-9_$]+)\)\s*(?:var\s+[A-Za-z0-9_$]+\s*=\s*)?([A-Za-z0-9_$.]+\([^)]*\))/.exec(
          after
        );
      var sigStmt = "";
      var sigVar = "__pv_sig_unused";
      var spVar = "__pv_sp_unused";
      if (sigMatch) {
        sigVar = sigMatch[1];
        var callExpr = sigMatch[2];
        var argsMatch = /\(([^)]*)\)/.exec(callExpr);
        var argsList = argsMatch
          ? argsMatch[1].split(",").map(function (s) {
              return s.trim();
            })
          : [];
        var sigIdx = argsList.indexOf(sigVar);
        if (sigIdx > 0 && /^[A-Za-z0-9_$]+$/.test(argsList[sigIdx - 1])) {
          spVar = argsList[sigIdx - 1];
        }
        sigStmt = "if (" + sigVar + ") { " + callExpr + "; }";
      }

      return (
        "__pv_exports.decipher = function(__pv_rawUrl, __pv_spArg, __pv_sigArg) {\n" +
        "  var " + lVar + " = " + xorKey + ";\n" +
        "  var " + urlVar + " = __pv_rawUrl;\n" +
        "  var " + spVar + " = __pv_spArg || 'sig';\n" +
        "  var " + sigVar + " = __pv_sigArg || '';\n" +
        "  " + geStmt + "\n" +
        "  var " + mVar + " = new " + ctorName + "(" + urlVar + ", !0);\n" +
        "  " + sigStmt + "\n" +
        "  var __pv_nVal = '';\n" +
        "  var __pv_sVal = '';\n" +
        "  try {\n" +
        "    if (" + mVar + " && typeof " + mVar + ".get === 'function') {\n" +
        "      __pv_nVal = " + mVar + ".get('n') || '';\n" +
        "      if (__pv_sigArg) __pv_sVal = " + mVar + ".get(" + spVar + ") || '';\n" +
        "    }\n" +
        "  } catch (__pv_err) {}\n" +
        "  return { n: String(__pv_nVal || ''), sig: String(__pv_sVal || '') };\n" +
        "};\n"
      );
    }
    return null;
  }

  function injectBaseJsHook(baseJs, hookCode) {
    var tail = "})(_yt_player);";
    var tIdx = baseJs.lastIndexOf(tail);
    if (tIdx >= 0) {
      return baseJs.slice(0, tIdx) + "\n" + hookCode + "\n" + baseJs.slice(tIdx);
    }
    return baseJs + "\n" + hookCode + "\n";
  }

  function installBaseJsBrowserShims() {
    var loc = {
      href: ORIGIN + "/watch",
      hostname: "www.youtube.com",
      host: "www.youtube.com",
      protocol: "https:",
      origin: ORIGIN,
      pathname: "/watch",
      search: ""
    };
    if (!global.window) global.window = global;
    if (!global.self) global.self = global;
    if (!global.top) global.top = global;
    if (!global.parent) global.parent = global;
    if (!global.location) global.location = loc;
    if (!global.document) {
      global.document = {
        createElement: function () {
          return { style: {}, setAttribute: function () {}, getElementsByTagName: function () { return []; } };
        },
        getElementsByTagName: function () { return []; },
        getElementById: function () { return null; },
        documentElement: { style: {} },
        head: {},
        body: {},
        cookie: "",
        location: loc
      };
    }
    if (!global.navigator) {
      global.navigator = {
        userAgent: WEB_CLIENT.userAgent,
        languages: ["en-US", "zh-CN"],
        language: "en-US"
      };
    }
    if (typeof global.XMLHttpRequest !== "function") {
      global.XMLHttpRequest = function () {};
    }
    if (typeof global.setTimeout !== "function") {
      global.setTimeout = function () { return 0; };
    }
    if (typeof global.clearTimeout !== "function") {
      global.clearTimeout = function () {};
    }
    if (typeof global.setInterval !== "function") {
      global.setInterval = function () { return 0; };
    }
    if (typeof global.clearInterval !== "function") {
      global.clearInterval = function () {};
    }
    if (!global.performance) {
      global.performance = { now: function () { return Date.now(); } };
    }
    global._yt_player = {};
    global.__pv_exports = {};
  }

  function ensureBaseJsSolver(jsUrl) {
    if (!jsUrl) return null;
    if (baseJsSolverCache && baseJsSolverCache.jsUrl === jsUrl) {
      return baseJsSolverCache;
    }
    var resp = null;
    try {
      resp = purevideo.http.get(jsUrl, { "User-Agent": WEB_CLIENT.userAgent });
    } catch (e) {
      purevideo.log.warn("base.js fetch failed: " + String(e));
      return null;
    }
    if (!resp || !resp.ok || !resp.body) return null;
    var baseJs = resp.body;
    var extractedWaaKey = extractWaaApiKeyFromJs(baseJs);
    if (extractedWaaKey) {
      waaApiKeyCache = extractedWaaKey;
    }
    var hookCode = buildBaseJsSolverHook(baseJs);
    if (!hookCode) {
      purevideo.log.warn("base.js XOR hook pattern not found");
      return null;
    }
    var hookedScript = injectBaseJsHook(baseJs, hookCode);

    // Primary: compile & run directly inside QuickJS-ng (in-process, zero IPC overhead)
    try {
      installBaseJsBrowserShims();
      (0, eval)(hookedScript);
      if (global.__pv_exports && typeof global.__pv_exports.decipher === "function") {
        var fn = global.__pv_exports.decipher;
        baseJsSolverCache = {
          jsUrl: jsUrl,
          mode: "quickjs",
          decipher: function (url, sp, sig) {
            return fn(url, sp, sig);
          }
        };
        purevideo.log.info("base.js solver ready engine=quickjs");
        return baseJsSolverCache;
      }
    } catch (eQjs) {
      purevideo.log.warn("base.js QuickJS eval fallback to WebView: " + String(eQjs));
    }

    // Fallback: warm Chromium WebView session (full V8 + real DOM)
    try {
      var bootRes = purevideo.webview.evalChallenge({
        sessionKey: "yt_basejs_solver",
        url: ORIGIN + "/",
        html: "<!doctype html><html><head><meta charset='utf-8'></head><body></body></html>",
        userAgent: WEB_CLIENT.userAgent,
        resetSession: true,
        timeoutMs: 15000,
        script:
          "window._yt_player = {}; window.__pv_exports = {};\n" +
          hookedScript +
          "\nwindow.__pvResolve(typeof window.__pv_exports.decipher === 'function' ? 'OK' : 'NO_FN');"
      });
      if (bootRes && bootRes.ok && bootRes.value === "OK") {
        baseJsSolverCache = {
          jsUrl: jsUrl,
          mode: "webview",
          decipher: function (url, sp, sig) {
            var callRes = purevideo.webview.evalChallenge({
              sessionKey: "yt_basejs_solver",
              url: ORIGIN + "/",
              html: "",
              userAgent: WEB_CLIENT.userAgent,
              timeoutMs: 6000,
              script:
                "var __r = window.__pv_exports.decipher(" +
                JSON.stringify(url) + "," +
                JSON.stringify(sp || "") + "," +
                JSON.stringify(sig || "") +
                "); window.__pvResolve(JSON.stringify(__r || {}));"
            });
            if (callRes && callRes.ok && callRes.value) {
              try {
                return JSON.parse(callRes.value);
              } catch (pe) {}
            }
            return { n: "", sig: "" };
          }
        };
        purevideo.log.info("base.js solver ready engine=webview");
        return baseJsSolverCache;
      }
    } catch (eWv) {
      purevideo.log.warn("base.js WebView solver failed: " + String(eWv));
    }
    return null;
  }

  function parseQueryString(qs) {
    var out = {};
    if (!qs) return out;
    var parts = String(qs).split("&");
    for (var i = 0; i < parts.length; i++) {
      var eq = parts[i].indexOf("=");
      if (eq < 0) continue;
      var k = decodeURIComponent(parts[i].slice(0, eq).replace(/\+/g, " "));
      var v = decodeURIComponent(parts[i].slice(eq + 1).replace(/\+/g, " "));
      out[k] = v;
    }
    return out;
  }

  function replaceQueryParam(url, name, newValue) {
    var re = new RegExp("([?&])" + name + "=([^&]*)");
    var encoded = encodeURIComponent(newValue);
    if (re.test(url)) {
      return url.replace(re, "$1" + name + "=" + encoded);
    }
    return url + (url.indexOf("?") >= 0 ? "&" : "?") + name + "=" + encoded;
  }

  function extractQueryParam(url, name) {
    var re = new RegExp("[?&]" + name + "=([^&]*)");
    var m = re.exec(url);
    return m && m[1] ? decodeURIComponent(m[1]) : "";
  }

  function decipherStreamUrl(rawUrl, cipherStr, jsUrl) {
    var url = rawUrl || "";
    var encSig = "";
    var sp = "sig";
    if (!url && cipherStr) {
      var parsed = parseQueryString(cipherStr);
      url = parsed.url || "";
      encSig = parsed.s || "";
      sp = parsed.sp || "sig";
    }
    if (!url) return "";

    // Support both query-param `?n=...` (VOD/SABR) and path-segment `/n/.../` (Live HLS/DASH manifests)
    var pathNMatch = /\/n\/([^\/?#]+)/.exec(url);
    var isPathN = !extractQueryParam(url, "n") && !!pathNMatch;
    var rawN = isPathN ? decodeURIComponent(pathNMatch[1]) : extractQueryParam(url, "n");
    var needN = !!rawN && !nParamMemo[rawN];
    var needSig = !!encSig;

    function applySolvedN(targetUrl, solvedVal) {
      if (!solvedVal) return targetUrl;
      if (isPathN) {
        return targetUrl.replace(/\/n\/[^\/?#]+/, "/n/" + encodeURIComponent(solvedVal));
      }
      return replaceQueryParam(targetUrl, "n", solvedVal);
    }

    if (rawN && nParamMemo[rawN] && !needSig) {
      return applySolvedN(url, nParamMemo[rawN]);
    }
    if (!needN && !needSig) {
      return url;
    }

    var solver = ensureBaseJsSolver(jsUrl);
    if (!solver) return url;

    try {
      // Feed synthetic query `?n=<rawN>` when deciphering path-style `/n/<rawN>/` so `g.vd(c,!0)` decodes it cleanly
      var solverInputUrl = isPathN ? "https://www.youtube.com/videoplayback?n=" + encodeURIComponent(rawN) : url;
      var out = solver.decipher(solverInputUrl, sp, encSig);
      if (out && out.n && rawN && out.n !== rawN) {
        nParamMemo[rawN] = out.n;
        url = applySolvedN(url, out.n);
      } else if (rawN && nParamMemo[rawN]) {
        url = applySolvedN(url, nParamMemo[rawN]);
      }
      if (needSig && out && out.sig) {
        url = replaceQueryParam(url, sp, out.sig);
      }
    } catch (e) {
      purevideo.log.warn("decipherStreamUrl failed: " + String(e));
    }
    return url;
  }

  function resolveLiveHlsFromMobileWatch(videoId, fallbackJsUrl) {
    var iphoneUa =
      "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1";
    try {
      var resp = purevideo.http.get(
        "https://m.youtube.com/watch?v=" + encodeURIComponent(videoId),
        {
          "User-Agent": iphoneUa,
          "Accept-Language": "zh-CN,zh;q=0.9,en;q=0.8"
        }
      );
      if (!resp || !resp.ok || !resp.body) return null;
      var html = resp.body;
      var mHls = /"hlsManifestUrl"\s*:\s*"([^"]+)"/.exec(html);
      if (!mHls || !mHls[1]) return null;
      var rawHls = mHls[1].replace(/\\u0026/g, "&").replace(/\\\//g, "/");
      var jsForHls = fallbackJsUrl || "";
      if (!jsForHls) {
        var mJs = /"jsUrl"\s*:\s*"([^"]+)"/.exec(html);
        if (mJs && mJs[1]) jsForHls = resolveAbsoluteYoutubeUrl(mJs[1]);
      }
      var solvedHls = decipherStreamUrl(rawHls, "", jsForHls);
      purevideo.log.info("Live HLS resolved from m.youtube.com nSolved=" + (solvedHls !== rawHls));
      return {
        url: solvedHls,
        headers: {
          "User-Agent": iphoneUa,
          "Origin": "https://m.youtube.com",
          "Referer": "https://m.youtube.com/"
        }
      };
    } catch (e) {
      purevideo.log.warn("m.youtube.com live HLS lookup failed: " + String(e));
      return null;
    }
  }

  // ---- Real BotGuard PoToken Minter (MIT LuanRT/BgUtils protocol over OkHttp + Warm WebView) ----

  function descrambleBotGuardChallenge(scrambledBase64) {
    var bin = atob(String(scrambledBase64 || ""));
    var bytes = new Array(bin.length);
    for (var i = 0; i < bin.length; i++) {
      bytes[i] = (bin.charCodeAt(i) + 97) & 0xFF;
    }
    var decodedStr = utf8BytesToString(bytes);
    var arr = JSON.parse(decodedStr);
    if (!Array.isArray(arr)) return null;

    function pickString(node) {
      if (typeof node === "string" && node.length > 0) return node;
      if (Array.isArray(node)) {
        var best = "";
        for (var j = 0; j < node.length; j++) {
          if (typeof node[j] === "string" && node[j].length > best.length) {
            best = node[j];
          }
        }
        return best;
      }
      return "";
    }

    var interpJs = pickString(arr[1]);
    var interpUrl = pickString(arr[2]);
    var program = typeof arr[4] === "string" ? arr[4] : "";
    var globalName = typeof arr[5] === "string" ? arr[5] : "";

    if (!interpJs && interpUrl) {
      var absUrl = interpUrl.indexOf("//") === 0 ? "https:" + interpUrl : interpUrl;
      var jsResp = purevideo.http.get(absUrl, { "User-Agent": WEB_CLIENT.userAgent });
      if (jsResp && jsResp.ok && jsResp.body) {
        interpJs = jsResp.body;
      }
    }
    if (!interpJs || !program || !globalName) return null;
    return {
      interpreterJavascript: interpJs,
      program: program,
      globalName: globalName
    };
  }

  function extractWaaApiKeyFromJs(baseJs) {
    if (!baseJs) return "";
    // Matches ES5 `g.H(c,"X-Goog-Api-Key","...")`, ES6 computed property `{["X-Goog-Api-Key"]:"..."}`,
    // and plain object literal `"X-Goog-Api-Key":"..."`.
    var m = /["']X-Goog-Api-Key["']\s*\]?\s*[,:]\s*["']([^"']{25,80})["']/.exec(baseJs);
    return m && m[1] ? m[1] : "";
  }

  function resolveWaaApiKey(webCtx) {
    if (waaApiKeyCache) return waaApiKeyCache;
    var jsUrl = (webCtx && webCtx.jsUrl) || (webCtxCache && webCtxCache.jsUrl) || "";
    if (!jsUrl) return "";
    try {
      var resp = purevideo.http.get(jsUrl, { "User-Agent": WEB_CLIENT.userAgent });
      if (resp && resp.ok && resp.body) {
        var found = extractWaaApiKeyFromJs(resp.body);
        if (found) {
          waaApiKeyCache = found;
          return found;
        }
      }
    } catch (e) {
      purevideo.log.warn("Dynamic WAA key lookup failed: " + String(e));
    }
    return "";
  }

  function waaPostJson(urls, payloadArr, webCtx) {
    var cookies = getCookiesMap();
    var cookieStr = buildCookieHeader(cookies);
    var bodyStr = JSON.stringify(payloadArr);
    var apiKey = resolveWaaApiKey(webCtx);
    var lastErr = "";
    for (var i = 0; i < urls.length; i++) {
      var u = urls[i];
      var headers = {
        "Content-Type": "application/json+protobuf",
        "X-User-Agent": "grpc-web-javascript/0.1",
        "User-Agent": WEB_CLIENT.userAgent,
        "Origin": ORIGIN,
        "Referer": ORIGIN + "/"
      };
      if (apiKey) {
        headers["X-Goog-Api-Key"] = apiKey;
      }
      if (cookieStr && u.indexOf(ORIGIN) === 0) {
        headers["Cookie"] = cookieStr;
      }
      try {
        var resp = purevideo.http.request({
          url: u,
          method: "POST",
          body: bodyStr,
          contentType: "application/json+protobuf",
          headers: headers,
          timeoutMs: 12000
        });
        if (resp && resp.ok && resp.body) {
          return JSON.parse(resp.body);
        }
        lastErr = "HTTP " + (resp ? resp.status : 0);
      } catch (e) {
        lastErr = String(e);
      }
    }
    throw new Error("Waa RPC failed: " + lastErr);
  }

  function loadPersistedPoToken(id) {
    if (!id) return "";
    var now = Date.now();
    var mem = bgMinterState.tokensById[id];
    if (mem && mem.token && mem.expiresAtMs > now) return mem.token;
    var disk = readJsonStorage(STORAGE_POT_CACHE);
    if (disk && disk[id] && disk[id].token && disk[id].expiresAtMs > now) {
      bgMinterState.tokensById[id] = disk[id];
      return disk[id].token;
    }
    return "";
  }

  function savePoTokenToCache(id, token, ttlMs) {
    if (!id || !token) return;
    var exp = Date.now() + ttlMs;
    bgMinterState.tokensById[id] = { token: token, expiresAtMs: exp };
    var disk = readJsonStorage(STORAGE_POT_CACHE) || {};
    var keys = Object.keys(disk);
    var now = Date.now();
    var cleaned = {};
    var kept = 0;
    for (var i = 0; i < keys.length && kept < 24; i++) {
      var k = keys[i];
      if (disk[k] && disk[k].expiresAtMs > now) {
        cleaned[k] = disk[k];
        kept++;
      }
    }
    cleaned[id] = { token: token, expiresAtMs: exp };
    writeJsonStorage(STORAGE_POT_CACHE, cleaned);
  }

  function mintWithWarmWebView(identifiers) {
    if (!bgMinterState.ready || Date.now() >= bgMinterState.expiresAtMs) return null;
    var script =
      "(async function() {\n" +
      "  try {\n" +
      "    if (typeof window.__pvMintOne !== 'function') {\n" +
      "      window.__pvResolve('__NEED_REINIT__');\n" +
      "      return;\n" +
      "    }\n" +
      "    var ids = " + JSON.stringify(identifiers) + ";\n" +
      "    var out = {};\n" +
      "    for (var i = 0; i < ids.length; i++) {\n" +
      "      if (ids[i]) out[ids[i]] = await window.__pvMintOne(ids[i]);\n" +
      "    }\n" +
      "    out.__diag = window.__pvLastMintDiag || '';\n" +
      "    window.__pvResolve(JSON.stringify(out));\n" +
      "  } catch (err) {\n" +
      "    window.__pvReject('fastMint: ' + String(err));\n" +
      "  }\n" +
      "})();";
    var res = purevideo.webview.evalChallenge({
      sessionKey: "yt_bg_minter",
      url: ORIGIN + "/",
      html: "",
      userAgent: "",
      timeoutMs: 8000,
      script: script
    });
    if (!res || !res.ok || !res.value || res.value === "__NEED_REINIT__") {
      bgMinterState.ready = false;
      return null;
    }
    try {
      return JSON.parse(res.value);
    } catch (e) {
      return null;
    }
  }

  function resolveBotGuardChallenge(webCtx) {
    // Primary: use real page-embedded `window.ytAtN` GetAttestationChallenge (matches official 2026 WEB client)
    var ytAtN = webCtx && webCtx.ytAtNChallenge;
    if (ytAtN && ytAtN.program && ytAtN.globalName) {
      var interpJs = ytAtN.interpreterJavascript || "";
      if (!interpJs && ytAtN.interpreterUrl) {
        var absUrl = ytAtN.interpreterUrl.indexOf("//") === 0 ? "https:" + ytAtN.interpreterUrl : ytAtN.interpreterUrl;
        if (interpJsCache[absUrl]) {
          interpJs = interpJsCache[absUrl];
        } else {
          var jsResp = purevideo.http.get(absUrl, { "User-Agent": WEB_CLIENT.userAgent });
          if (jsResp && jsResp.ok && jsResp.body) {
            interpJs = jsResp.body;
            interpJsCache[absUrl] = interpJs;
          }
        }
      }
      if (interpJs) {
        purevideo.log.info("BotGuard challenge source=ytAtN global=" + ytAtN.globalName + " progLen=" + ytAtN.program.length);
        return {
          interpreterJavascript: interpJs,
          program: ytAtN.program,
          globalName: ytAtN.globalName,
          source: "ytAtN"
        };
      }
    }

    // Fallback: Waa/Create RPC
    var createArr = waaPostJson(WAA_CREATE_URLS, [WAA_REQUEST_KEY], webCtx);
    var scrambled = "";
    if (Array.isArray(createArr)) {
      for (var i = 0; i < createArr.length; i++) {
        if (typeof createArr[i] === "string" && createArr[i].length > 20) {
          scrambled = createArr[i];
          break;
        }
      }
    }
    if (!scrambled) throw new Error("Waa/Create returned empty challenge");
    var challenge = descrambleBotGuardChallenge(scrambled);
    if (!challenge) throw new Error("Failed to descramble BotGuard challenge");
    challenge.source = "waa";
    purevideo.log.info("BotGuard challenge source=waa global=" + challenge.globalName + " progLen=" + challenge.program.length);
    return challenge;
  }

  function initializeBotGuardAndMint(identifiers, webCtx, forceReset) {
    // Step 1: Resolve BotGuard challenge (`window.ytAtN` primary, `Waa/Create` fallback)
    var challenge = resolveBotGuardChallenge(webCtx);
    var ytConfigSubset = {
      EVENT_ID: (webCtx && webCtx.eventId) || "",
      VISITOR_DATA: getVisitorData() || "",
      INNERTUBE_CLIENT_VERSION: (webCtx && webCtx.clientVersion) || WEB_CLIENT.clientVersion,
      INNERTUBE_CONTEXT_CLIENT_NAME: 1,
      INNERTUBE_CONTEXT_CLIENT_VERSION: (webCtx && webCtx.clientVersion) || WEB_CLIENT.clientVersion,
      LOGGED_IN: isLoggedInCookies(getCookiesMap()),
      DATASYNC_ID: (webCtx && webCtx.dataSyncId) || ""
    };

    // Step 2: Execute BotGuard VM + asyncSnapshot inside persistent hidden Chromium WebView
    var stepAScript =
      "(function() {\n" +
      "  try {\n" +
      "    window.yt = { config_: " + JSON.stringify(ytConfigSubset) + " };\n" +
      "    var gName = " + JSON.stringify(challenge.globalName) + ";\n" +
      "    var prog = " + JSON.stringify(challenge.program) + ";\n" +
      "    var code = " + JSON.stringify(challenge.interpreterJavascript) + ";\n" +
      "    var sEl = document.createElement('script');\n" +
      "    sEl.textContent = code;\n" +
      "    (document.head || document.documentElement).appendChild(sEl);\n" +
      "    var vm = window[gName];\n" +
      "    if (!vm || typeof vm.a !== 'function') {\n" +
      "      window.__pvReject('BG VM global missing: ' + gName);\n" +
      "      return;\n" +
      "    }\n" +
      "    window.__pvWebPoSignalOutput = [];\n" +
      "    var noop = function() {};\n" +
      "    vm.a(\n" +
      "      prog,\n" +
      "      function(asyncSnapshotFn) {\n" +
      "        try {\n" +
      "          if (typeof asyncSnapshotFn !== 'function') {\n" +
      "            window.__pvReject('BG asyncSnapshotFn missing');\n" +
      "            return;\n" +
      "          }\n" +
      "          asyncSnapshotFn(\n" +
      "            function(bgResp) {\n" +
      "              if (!bgResp) window.__pvReject('BG empty snapshot');\n" +
      "              else window.__pvResolve(String(bgResp));\n" +
      "            },\n" +
      "            [undefined, undefined, window.__pvWebPoSignalOutput, undefined]\n" +
      "          );\n" +
      "        } catch (e2) {\n" +
      "          window.__pvReject('BG snapshot err: ' + String(e2));\n" +
      "        }\n" +
      "      },\n" +
      "      true, undefined, noop, [[], []], undefined, false, [noop, noop, noop, noop, noop]\n" +
      "    );\n" +
      "  } catch (e1) {\n" +
      "    window.__pvReject('BG boot err: ' + String(e1));\n" +
      "  }\n" +
      "})();";

    var snapRes = purevideo.webview.evalChallenge({
      sessionKey: "yt_bg_minter",
      url: ORIGIN + "/",
      html: "<!doctype html><html><head><meta charset='utf-8'></head><body></body></html>",
      userAgent: "",
      resetSession: !!forceReset,
      timeoutMs: 20000,
      script: stepAScript
    });
    if (!snapRes || !snapRes.ok || !snapRes.value) {
      throw new Error("BotGuard snapshot failed: " + (snapRes ? snapRes.error : "no response"));
    }

    // Step 3: Exchange BotGuard snapshot for integrityToken via Waa/GenerateIT (OkHttp)
    var genItArr = waaPostJson(WAA_GENIT_URLS, [WAA_REQUEST_KEY, snapRes.value], webCtx);
    var integrityToken = Array.isArray(genItArr) && typeof genItArr[0] === "string" ? genItArr[0] : "";
    var ttlSecs = Array.isArray(genItArr) && parseInt(genItArr[1], 10) > 60 ? parseInt(genItArr[1], 10) : 10800;
    if (!integrityToken) throw new Error("Waa/GenerateIT returned empty integrityToken");
    purevideo.log.info("BotGuard GenerateIT ok snapLen=" + snapRes.value.length + " itLen=" + integrityToken.length + " ttl=" + ttlSecs);

    // Step 4: Bind integrityToken into warm WebView minter & mint requested identifiers
    var stepCScript =
      "(async function() {\n" +
      "  try {\n" +
      "    function b64ToU8(s) {\n" +
      "      var n = String(s).replace(/-/g, '+').replace(/_/g, '/').replace(/\\./g, '=');\n" +
      "      while (n.length % 4) n += '=';\n" +
      "      var bin = atob(n);\n" +
      "      var u8 = new Uint8Array(bin.length);\n" +
      "      for (var i = 0; i < bin.length; i++) u8[i] = bin.charCodeAt(i);\n" +
      "      return u8;\n" +
      "    }\n" +
      "    function u8ToB64Url(u8) {\n" +
      "      var bin = '';\n" +
      "      for (var i = 0; i < u8.length; i++) bin += String.fromCharCode(u8[i]);\n" +
      "      return btoa(bin).replace(/\\+/g, '-').replace(/\\//g, '_');\n" +
      "    }\n" +
      "    var factory = window.__pvWebPoSignalOutput && window.__pvWebPoSignalOutput[0];\n" +
      "    if (typeof factory !== 'function') {\n" +
      "      window.__pvReject('webPoSignalOutput[0] missing');\n" +
      "      return;\n" +
      "    }\n" +
      "    window.__pvMintFn = await factory(b64ToU8(" + JSON.stringify(integrityToken) + "));\n" +
      "    if (typeof window.__pvMintFn !== 'function') {\n" +
      "      window.__pvReject('mintFn missing');\n" +
      "      return;\n" +
      "    }\n" +
      "    window.__pvMintOne = async function(identifier) {\n" +
      "      var out = await window.__pvMintFn(new TextEncoder().encode(String(identifier)));\n" +
      "      return u8ToB64Url(out);\n" +
      "    };\n" +
      "    var ids = " + JSON.stringify(identifiers) + ";\n" +
      "    var res = {};\n" +
      "    for (var i = 0; i < ids.length; i++) {\n" +
      "      if (ids[i]) res[ids[i]] = await window.__pvMintOne(ids[i]);\n" +
      "    }\n" +
      "    window.__pvResolve(JSON.stringify(res));\n" +
      "  } catch (err) {\n" +
      "    window.__pvReject('mintInit: ' + String(err));\n" +
      "  }\n" +
      "})();";

    var mintRes = purevideo.webview.evalChallenge({
      sessionKey: "yt_bg_minter",
      url: ORIGIN + "/",
      html: "",
      userAgent: "",
      timeoutMs: 12000,
      script: stepCScript
    });
    if (!mintRes || !mintRes.ok || !mintRes.value) {
      throw new Error("BotGuard mint init failed: " + (mintRes ? mintRes.error : "no response"));
    }

    var minted = JSON.parse(mintRes.value);
    var safeTtlMs = Math.max(10 * 60 * 1000, Math.min(ttlSecs * 1000 - 120000, 3 * 60 * 60 * 1000));
    bgMinterState.ready = true;
    bgMinterState.expiresAtMs = Date.now() + safeTtlMs;
    return { minted: minted, ttlMs: safeTtlMs };
  }

  function ensurePoTokens(videoId, sessionBinding, webCtx, forceRefresh) {
    var contentToken = forceRefresh ? "" : loadPersistedPoToken(videoId);
    var sessionToken = forceRefresh ? "" : loadPersistedPoToken(sessionBinding);
    var missing = [];
    if (videoId && !contentToken) missing.push(videoId);
    if (sessionBinding && sessionBinding !== videoId && !sessionToken) missing.push(sessionBinding);

    if (missing.length === 0) {
      return { contentPoToken: contentToken, sessionPoToken: sessionToken };
    }

    var minted = null;
    var ttlMs = 60 * 60 * 1000;
    try {
      if (!forceRefresh) {
        minted = mintWithWarmWebView(missing);
      }
      if (!minted) {
        var activeCtx = webCtx;
        var initOut = initializeBotGuardAndMint(missing, activeCtx, forceRefresh);
        minted = initOut.minted;
        ttlMs = initOut.ttlMs;
        // On live `ytAtN` challenges, BotGuard tokens <= 124 base64url chars (<= 93 bytes)
        // achieve immediate `sps=1` (full attestation OK) without hitting the 60s grace wall.
        // Do up to 3 fast retries (interpreter JS is cached in memory) when a degraded > 124-char token is returned.
        if (
          activeCtx &&
          activeCtx.ytAtNChallenge &&
          videoId &&
          videoId.length === 11 &&
          minted &&
          minted[videoId] &&
          String(minted[videoId]).length > 124
        ) {
          for (var retryIdx = 0; retryIdx < 3; retryIdx++) {
            try {
              var retryCtx = ensureWebContext(videoId, true);
              var retryOut = initializeBotGuardAndMint(missing, retryCtx, true);
              if (retryOut && retryOut.minted && retryOut.minted[videoId]) {
                minted = retryOut.minted;
                ttlMs = retryOut.ttlMs;
                if (String(minted[videoId]).length <= 124) break;
              }
            } catch (eRetry) {
              break;
            }
          }
        }
      }
      if (minted && typeof minted === "object") {
        if (minted.__diag) {
          purevideo.log.info("BotGuard mint diag=" + String(minted.__diag).slice(0, 180));
        }
        if (videoId && minted[videoId]) {
          contentToken = String(minted[videoId]);
          savePoTokenToCache(videoId, contentToken, ttlMs);
        }
        if (sessionBinding && minted[sessionBinding]) {
          sessionToken = String(minted[sessionBinding]);
          savePoTokenToCache(sessionBinding, sessionToken, ttlMs);
        }
      }
    } catch (e) {
      purevideo.log.warn("BotGuard PoToken mint warning: " + String(e));
    }

    return {
      contentPoToken: contentToken || "",
      sessionPoToken: sessionToken || ""
    };
  }

  function refreshPoToken(args) {
    var videoId = (args && args.itemId) || "";
    var force = !!(args && args.force);
    var webLoggedIn = getAuthMode() === "webview";
    var webCtx = ensureWebContext(videoId, force);
    var sessionBinding = webLoggedIn ? (webCtx.dataSyncId || getVisitorData()) : getVisitorData();
    var tokens = ensurePoTokens(videoId, sessionBinding, webCtx, force);
    var chosen = tokens.contentPoToken || tokens.sessionPoToken || "";
    purevideo.log.info("refreshPoToken force=" + force + " len=" + chosen.length);
    return { poToken: chosen };
  }

  // ---------------------------------------------------------------------------
  // Playback Resolution (4K HDR · AV1 / VP9 / H.264 + Opus / AAC · SABR + Direct + Live HLS)
  // ---------------------------------------------------------------------------

  function parseMimeAndCodecs(rawMime) {
    var str = String(rawMime || "");
    var semi = str.indexOf(";");
    var mime = (semi >= 0 ? str.slice(0, semi) : str).trim().toLowerCase();
    var m = /codecs="([^"]+)"/i.exec(str);
    var codecs = m ? m[1].trim() : "";
    return { mimeType: mime, codecs: codecs };
  }

  function codecFamily(codecs) {
    var c = String(codecs || "").toLowerCase();
    if (c.indexOf("av01") === 0) return "AV1";
    if (c.indexOf("vp09") === 0 || c.indexOf("vp9") === 0) return "VP9";
    if (c.indexOf("avc1") === 0 || c.indexOf("h264") >= 0) return "H.264";
    if (c.indexOf("opus") >= 0) return "Opus";
    if (c.indexOf("mp4a") === 0) return "AAC";
    return c ? c.split(".")[0].toUpperCase() : "";
  }

  function videoCodecRank(codecs) {
    var c = String(codecs || "").toLowerCase();
    if (c.indexOf("av01") === 0) return 3;
    if (c.indexOf("vp09") === 0 || c.indexOf("vp9") === 0) return 2;
    if (c.indexOf("avc1") === 0) return 1;
    return 0;
  }

  function audioCodecRank(codecs) {
    var c = String(codecs || "").toLowerCase();
    if (c.indexOf("opus") >= 0) return 2;
    if (c.indexOf("mp4a") === 0) return 1;
    return 0;
  }

  function parseColorInfo(colorInfo) {
    if (!colorInfo || typeof colorInfo !== "object") {
      return { isHdr: false, hdrTag: "", colorSpace: -1, colorTransfer: -1, colorRange: -1 };
    }
    var prim = String(colorInfo.primaries || "");
    var xfer = String(colorInfo.transferCharacteristics || "");
    var isPq = xfer.indexOf("SMPTEST2084") >= 0;
    var isHlg = xfer.indexOf("ARIB_STD_B67") >= 0;
    var isBt2020 = prim.indexOf("BT2020") >= 0;
    return {
      isHdr: isPq || isHlg,
      hdrTag: isPq ? "HDR10" : isHlg ? "HLG" : "",
      // Media3 C.ColorSpace: BT709=1, BT601=2, BT2020=6; ColorTransfer: SDR=3, ST2084=6, HLG=7
      colorSpace: isBt2020 ? 6 : prim.indexOf("BT709") >= 0 ? 1 : -1,
      colorTransfer: isPq ? 6 : isHlg ? 7 : xfer.indexOf("BT709") >= 0 ? 3 : -1,
      colorRange: 2
    };
  }

  function formatVideoLabel(height, fps, hdrTag, codecs) {
    var res = height >= 2160 ? "4K · " + height + "p" : height >= 1440 ? "2K · " + height + "p" : height + "p";
    var parts = [res];
    if (fps >= 48) parts.push(fps + "fps");
    if (hdrTag) parts.push(hdrTag);
    var fam = codecFamily(codecs);
    return fam ? parts.join(" ") + " · " + fam : parts.join(" ");
  }

  function formatShortLabel(height) {
    return height >= 4320 ? "8K" : height >= 2160 ? "4K" : height >= 1440 ? "2K" : height + "P";
  }

  function isPlayableAudioFormat(itag, mimeType, codecs) {
    // Reject YouTube IAMF / Eclipsa Audio immersive multi-stream Opus (`itag 773`, `codecs="iamf..."`,
    // or experimental `opus` inside `audio/mp4`): SABR rejects `itag 773` with
    // `SABR error 3: sabr.no_audio_selected` without IAMF client caps, and Media3 MP4 cannot decode IAMF.
    if (itag === 773) return false;
    var c = String(codecs || "").toLowerCase();
    var m = String(mimeType || "").toLowerCase();
    if (c.indexOf("iamf") >= 0 || m.indexOf("iamf") >= 0) return false;
    if (c.indexOf("mp4a.40.42") >= 0) return false;
    if (m.indexOf("mp4") >= 0) {
      return c.indexOf("mp4a") >= 0 || c.indexOf("ec-3") >= 0 || c.indexOf("ac-3") >= 0;
    }
    if (m.indexOf("webm") >= 0) {
      return c.indexOf("opus") >= 0;
    }
    return false;
  }

  function normalizeFormat(f, jsUrl) {
    if (!f || !f.itag) return null;
    var mc = parseMimeAndCodecs(f.mimeType);
    var isAudio = mc.mimeType.indexOf("audio/") === 0;
    var isVideo = mc.mimeType.indexOf("video/") === 0;
    if (!isAudio && !isVideo) return null;
    if (isAudio && !isPlayableAudioFormat(f.itag, mc.mimeType, mc.codecs)) return null;
    var color = parseColorInfo(f.colorInfo);
    var height = f.height || 0;
    var width = f.width || 0;
    var fps = f.fps || 0;
    var bitrate = f.bitrate || f.averageBitrate || 0;
    var durationMs = parseInt(f.approxDurationMs || "0", 10) || 0;
    var lastModified = parseInt(f.lastModified || "0", 10) || 0;
    var initStart = f.initRange ? parseInt(f.initRange.start || "-1", 10) : -1;
    var initEnd = f.initRange ? parseInt(f.initRange.end || "-1", 10) : -1;
    var idxStart = f.indexRange ? parseInt(f.indexRange.start || "-1", 10) : -1;
    var idxEnd = f.indexRange ? parseInt(f.indexRange.end || "-1", 10) : -1;
    var audioTrackId = f.audioTrack && f.audioTrack.id ? String(f.audioTrack.id) : "";
    var isOriginalAudio =
      !f.audioTrack ||
      f.audioTrack.audioIsDefault === true ||
      (audioTrackId && audioTrackId.indexOf(".4") >= 0);

    var rawUrl = typeof f.url === "string" ? f.url : "";
    var cipher = typeof f.signatureCipher === "string" ? f.signatureCipher : typeof f.cipher === "string" ? f.cipher : "";
    var resolvedUrl = rawUrl || cipher ? decipherStreamUrl(rawUrl, cipher, jsUrl) : "";

    return {
      itag: f.itag,
      lastModified: lastModified,
      xtags: f.xtags || "",
      mimeType: mc.mimeType,
      codecs: mc.codecs,
      width: width,
      height: height,
      fps: fps,
      bitrate: bitrate,
      qualityId: String(f.itag),
      label: isVideo
        ? formatVideoLabel(height, fps, color.hdrTag, mc.codecs)
        : (codecFamily(mc.codecs) || "Audio") + (bitrate ? " · " + Math.round(bitrate / 1000) + "kbps" : ""),
      shortLabel: isVideo ? formatShortLabel(height) : codecFamily(mc.codecs),
      url: resolvedUrl,
      urls: resolvedUrl ? [resolvedUrl] : [],
      isAudio: isAudio,
      isHdr: color.isHdr,
      hdrTag: color.hdrTag,
      colorSpace: color.colorSpace,
      colorTransfer: color.colorTransfer,
      colorRange: color.colorRange,
      audioTrackId: audioTrackId,
      _isOriginalAudio: isOriginalAudio,
      initRangeStart: initStart,
      initRangeEnd: initEnd,
      indexRangeStart: idxStart,
      indexRangeEnd: idxEnd,
      durationMs: durationMs
    };
  }

  var cachedHardwareCodecs = null;

  function getHardwareCodecs() {
    if (cachedHardwareCodecs) return cachedHardwareCodecs;
    try {
      var info = purevideo.runtime && purevideo.runtime.info ? purevideo.runtime.info() : null;
      if (info && info.hardwareCodecs && typeof info.hardwareCodecs === "object") {
        cachedHardwareCodecs = info.hardwareCodecs;
        return cachedHardwareCodecs;
      }
    } catch (e) {}
    cachedHardwareCodecs = {
      av1: true,
      av1_10bit: true,
      vp9: true,
      vp9_10bit: true,
      hevc: true,
      hevc_10bit: true,
      avc: true
    };
    return cachedHardwareCodecs;
  }

  function isVideoHardwareAccelerated(fmt) {
    var hw = getHardwareCodecs();
    var c = String((fmt && fmt.codecs) || "").toLowerCase();
    var is10 = !!(fmt && fmt.isHdr);
    if (c.indexOf("av01") === 0) return is10 ? !!hw.av1_10bit : !!hw.av1;
    if (c.indexOf("vp09") === 0 || c.indexOf("vp9") === 0) return is10 ? !!hw.vp9_10bit : !!hw.vp9;
    if (c.indexOf("hev1") === 0 || c.indexOf("hvc1") === 0) return is10 ? !!hw.hevc_10bit : !!hw.hevc;
    if (c.indexOf("avc1") === 0 || c.indexOf("h264") >= 0) return !!hw.avc;
    return false;
  }

  function sortVideos(list) {
    return list.slice().sort(function (a, b) {
      if (b.height !== a.height) return b.height - a.height;
      if ((b.isHdr ? 1 : 0) !== (a.isHdr ? 1 : 0)) return (b.isHdr ? 1 : 0) - (a.isHdr ? 1 : 0);
      if ((b.fps >= 48 ? 1 : 0) !== (a.fps >= 48 ? 1 : 0)) return (b.fps >= 48 ? 1 : 0) - (a.fps >= 48 ? 1 : 0);
      // Always prefer hardware-accelerated decoders on the active headset (e.g. hardware VP9.2
      // over CPU software AV1 dav1d on XR2+ Gen 2 / B3110) before codec generation tie-breaking.
      var hwDiff = (isVideoHardwareAccelerated(b) ? 1 : 0) - (isVideoHardwareAccelerated(a) ? 1 : 0);
      if (hwDiff !== 0) return hwDiff;
      var cr = videoCodecRank(b.codecs) - videoCodecRank(a.codecs);
      if (cr !== 0) return cr;
      return b.bitrate - a.bitrate;
    });
  }

  function sortAudios(list, preferAac) {
    return list.slice().sort(function (a, b) {
      if ((b._isOriginalAudio ? 1 : 0) !== (a._isOriginalAudio ? 1 : 0)) {
        return (b._isOriginalAudio ? 1 : 0) - (a._isOriginalAudio ? 1 : 0);
      }
      if (preferAac) {
        var aAacLc = a.itag === 140 || a.itag === 258 || a.itag === 327 ? 3 : a.codecs.indexOf("mp4a.40.2") === 0 ? 2 : a.codecs.indexOf("mp4a") === 0 ? 1 : 0;
        var bAacLc = b.itag === 140 || b.itag === 258 || b.itag === 327 ? 3 : b.codecs.indexOf("mp4a.40.2") === 0 ? 2 : b.codecs.indexOf("mp4a") === 0 ? 1 : 0;
        if (bAacLc !== aAacLc) return bAacLc - aAacLc;
      } else {
        var cr = audioCodecRank(b.codecs) - audioCodecRank(a.codecs);
        if (cr !== 0) return cr;
      }
      return b.bitrate - a.bitrate;
    });
  }

  function pickPairedAudio(audios, selectedVideo, explicitAudioItag) {
    if (!audios.length) return null;
    if (explicitAudioItag) {
      for (var i = 0; i < audios.length; i++) {
        if (String(audios[i].itag) === String(explicitAudioItag)) return audios[i];
      }
    }
    var wantWebm = selectedVideo && selectedVideo.mimeType.indexOf("webm") >= 0;
    // Prefer standard AAC-LC (itag 140/258/327) for MP4 video and WebM Opus (itag 251/250) for WebM video
    for (var j = 0; j < audios.length; j++) {
      var isWebmAud = audios[j].mimeType.indexOf("webm") >= 0;
      if (wantWebm ? isWebmAud : !isWebmAud) return audios[j];
    }
    return audios[0];
  }

  function extractSubtitles(playerJson) {
    var tracks =
      playerJson &&
      playerJson.captions &&
      playerJson.captions.playerCaptionsTracklistRenderer &&
      Array.isArray(playerJson.captions.playerCaptionsTracklistRenderer.captionTracks)
        ? playerJson.captions.playerCaptionsTracklistRenderer.captionTracks
        : [];
    var out = [];
    for (var i = 0; i < tracks.length; i++) {
      var t = tracks[i];
      if (!t || !t.baseUrl) continue;
      var url = String(t.baseUrl);
      if (url.indexOf("fmt=") < 0) {
        url += (url.indexOf("?") >= 0 ? "&" : "?") + "fmt=vtt";
      }
      var lang = String(t.languageCode || "");
      out.push({
        url: url,
        label: readText(t.name) || lang || "字幕",
        language: lang,
        mimeType: "text/vtt",
        isDefault: /^zh(-Hans|-CN)?$/i.test(lang)
      });
    }
    return out;
  }

  function randomCpn() {
    var alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    var hex = purevideo.crypto.randomBytesHex(16);
    var out = "";
    for (var i = 0; i < 16; i++) {
      var byteVal = parseInt(hex.slice(i * 2, i * 2 + 2), 16) || 0;
      out += alphabet.charAt(byteVal % alphabet.length);
    }
    return out;
  }

  function buildTrackingToken(videoId, playerJson, clientName) {
    var pt = playerJson && playerJson.playbackTracking;
    if (!pt) return "";
    var watchUrl = pt.videostatsWatchtimeUrl && pt.videostatsWatchtimeUrl.baseUrl;
    var playUrl = pt.videostatsPlaybackUrl && pt.videostatsPlaybackUrl.baseUrl;
    if (!watchUrl && !playUrl) return "";
    return JSON.stringify({
      videoId: videoId,
      cpn: randomCpn(),
      watchUrl: watchUrl || "",
      playUrl: playUrl || "",
      clientName: clientName || "WEB"
    });
  }

  function isLoginRequiredPlayability(status, reason) {
    var st = String(status || "").toUpperCase();
    var r = String(reason || "");
    return (
      st === "LOGIN_REQUIRED" ||
      /LOGIN_REQUIRED|Sign in|not a bot/i.test(r) ||
      r.indexOf("请登录") >= 0 ||
      r.indexOf("聊天机器人") >= 0
    );
  }

  function tryPlayerClient(videoId, clientSpec, extraPayload, includeAuth) {
    try {
      var body = Object.assign(
        {
          videoId: videoId,
          contentCheckOk: true,
          racyCheckOk: true
        },
        extraPayload || {}
      );
      var json = innertubePost("player", body, clientSpec, includeAuth !== false);
      var status = (json && json.playabilityStatus && json.playabilityStatus.status) || "";
      if (status === "OK" && json.streamingData) {
        return { ok: true, status: status, httpStatus: 200, json: json, clientSpec: clientSpec };
      }
      return {
        ok: false,
        status: String(status || "UNPLAYABLE"),
        httpStatus: 200,
        reason: (json && json.playabilityStatus && json.playabilityStatus.reason) || status || "UNPLAYABLE",
        json: json,
        clientSpec: clientSpec
      };
    } catch (e) {
      var errText = String(e || "");
      var mHttp = /HTTP\s+(\d{3})/.exec(errText);
      return {
        ok: false,
        status: "HTTP_ERROR",
        httpStatus: mHttp ? parseInt(mHttp[1], 10) || 0 : 0,
        reason: errText,
        json: null,
        clientSpec: clientSpec
      };
    }
  }

  function pickVideoFormat(videos, qualityId) {
    if (!videos.length) return null;
    if (qualityId) {
      var primaryId = String(qualityId).split("+")[0];
      for (var i = 0; i < videos.length; i++) {
        if (videos[i].qualityId === primaryId || String(videos[i].itag) === primaryId) {
          return videos[i];
        }
      }
    }
    return videos[0];
  }

  function stripInternalFields(fmt) {
    var copy = Object.assign({}, fmt);
    delete copy._isOriginalAudio;
    return copy;
  }

  function resolvePlayback(args) {
    var videoId = (args && args.itemId) || "";
    var qualityId = (args && args.qualityId) || "";
    var explicitAudioItag = qualityId && String(qualityId).indexOf("+") >= 0 ? String(qualityId).split("+")[1] : "";
    if (!videoId) throw new Error("缺少视频 ID");

    var authMode = getAuthMode();
    if (authMode === "oauth") {
      var oauthToken = ensureOAuthAccessToken(false);
      if (!oauthToken && hasOAuthCredentials()) {
        // Transient network hiccup on proactive refresh: attempt one forced refresh before failing
        oauthToken = ensureOAuthAccessToken(true);
      }
      if (!oauthToken) {
        if (oauthSessionExpired || !hasOAuthCredentials()) {
          recordDiag("playback_resolve_failed", {
            videoId: videoId,
            authMode: "oauth",
            reason: "oauth_expired"
          });
          throw new Error("YouTube 账号授权已失效，请重新扫码授权后继续播放");
        }
        recordDiag("playback_resolve_failed", {
          videoId: videoId,
          authMode: "oauth",
          reason: "oauth_refresh_transient"
        });
        throw new Error("YouTube 登录令牌刷新失败（网络异常），请稍后重试或重新授权");
      }
    }
    var loggedIn = authMode !== "guest";
    var webCtx = ensureWebContext(videoId, false);
    var sessionBinding = authMode === "webview" ? (webCtx.dataSyncId || getVisitorData()) : getVisitorData();
    // TVHTML5 with OAuth Bearer streams SABR with `sps=0` immediately (no BotGuard attestation gate),
    // so skip the 4-second upfront BotGuard mint in OAuth mode and mint lazily only if falling back to WEB.
    var poTokens =
      authMode === "oauth"
        ? { contentPoToken: "", sessionPoToken: "" }
        : ensurePoTokens(videoId, sessionBinding, webCtx, false);
    var activePoToken = poTokens.contentPoToken || poTokens.sessionPoToken || "";
    var hasRealPoToken = activePoToken.length >= 20;

    purevideo.log.info(
      "resolvePlayback vid=" + videoId +
      " authMode=" + authMode +
      " potLen=" + activePoToken.length +
      " sts=" + (webCtx.sts || 0) +
      " hasJs=" + (!!webCtx.jsUrl)
    );

    var liveTvSpec = Object.assign({}, TVHTML5_CLIENT, {
      clientVersion: (tvOAuthClientCache && tvOAuthClientCache.clientVersion) || TVHTML5_CLIENT.clientVersion
    });
    var liveWebSpec = Object.assign({}, WEB_CLIENT, {
      clientVersion: webCtx.clientVersion || WEB_CLIENT.clientVersion
    });
    var liveMwebSpec = Object.assign({}, MWEB_CLIENT, {
      clientVersion: webCtx.clientVersion || MWEB_CLIENT.clientVersion
    });

    var webExtra = {
      playbackContext: {
        contentPlaybackContext: {
          vis: 0,
          splay: false,
          html5Preference: "HTML5_PREF_WANTS"
        }
      }
    };
    if (webCtx.sts > 0) {
      webExtra.playbackContext.contentPlaybackContext.signatureTimestamp = webCtx.sts;
    }
    if (poTokens.sessionPoToken || activePoToken) {
      webExtra.serviceIntegrityDimensions = {
        poToken: poTokens.sessionPoToken || activePoToken
      };
    }

    // Production client waterfall (strictly isolating OAuth Bearer vs Cookie SAPISIDHASH):
    // - OAuth Bearer (`device_code`): native `TVHTML5` + Bearer first (instant `sps=0` 4K HDR SABR +
    //   account tracking, with 1-shot OAuth refresh retry on HTTP 200 LOGIN_REQUIRED), then lazy-minted
    //   BotGuard PoToken on unauthenticated `WEB`/`MWEB`, then unauthenticated `ANDROID_VR` / `IOS`
    //   (never send a TVHTML5 OAuth Bearer token to ANDROID_VR).
    // - WebView Cookie (`webview`) & Guest: `WEB` / `MWEB` + real BotGuard PoToken -> UMP_SABR primary.
    var attemptsSpec =
      authMode === "oauth"
        ? [
            { spec: liveTvSpec, extra: webExtra, includeAuth: true, preferSabr: true, needsLazyPoToken: false },
            { spec: liveWebSpec, extra: webExtra, includeAuth: false, preferSabr: true, needsLazyPoToken: true },
            { spec: liveMwebSpec, extra: webExtra, includeAuth: false, preferSabr: true, needsLazyPoToken: true },
            { spec: ANDROID_VR_CLIENT, extra: null, includeAuth: false, preferSabr: false, needsLazyPoToken: false },
            { spec: IOS_CLIENT, extra: null, includeAuth: false, preferSabr: false, needsLazyPoToken: false }
          ]
        : hasRealPoToken
        ? [
            { spec: liveWebSpec, extra: webExtra, includeAuth: true, preferSabr: true },
            { spec: liveMwebSpec, extra: webExtra, includeAuth: true, preferSabr: true },
            { spec: IOS_CLIENT, extra: null, includeAuth: false, preferSabr: false },
            { spec: ANDROID_VR_CLIENT, extra: null, includeAuth: false, preferSabr: false }
          ]
        : loggedIn
        ? [
            { spec: liveWebSpec, extra: webExtra, includeAuth: true, preferSabr: false },
            { spec: ANDROID_VR_CLIENT, extra: null, includeAuth: false, preferSabr: false },
            { spec: IOS_CLIENT, extra: null, includeAuth: false, preferSabr: false }
          ]
        : [
            { spec: IOS_CLIENT, extra: null, includeAuth: false, preferSabr: false },
            { spec: liveWebSpec, extra: webExtra, includeAuth: false, preferSabr: false },
            { spec: ANDROID_VR_CLIENT, extra: null, includeAuth: false, preferSabr: false }
          ];

    var chosen = null;
    var fallbackAttempt = null;
    var authFailure = null;
    var guestFailure = null;
    var oauthRetriedOnLoginRequired = false;

    for (var c = 0; c < attemptsSpec.length; c++) {
      var cfg = attemptsSpec[c];
      if (cfg.needsLazyPoToken && !hasRealPoToken) {
        poTokens = ensurePoTokens(videoId, sessionBinding, webCtx, false);
        activePoToken = poTokens.contentPoToken || poTokens.sessionPoToken || "";
        hasRealPoToken = activePoToken.length >= 20;
        if (poTokens.sessionPoToken || activePoToken) {
          webExtra.serviceIntegrityDimensions = {
            poToken: poTokens.sessionPoToken || activePoToken
          };
        }
      }
      var attempt = tryPlayerClient(videoId, cfg.spec, cfg.extra, cfg.includeAuth);
      // Self-heal HTTP 200 playabilityStatus=LOGIN_REQUIRED on TVHTML5 OAuth:
      // innertubePost only refreshes on HTTP 401, so proactively force-refresh the OAuth token
      // via refresh_token and retry TVHTML5 once before falling back.
      if (
        !attempt.ok &&
        cfg.includeAuth &&
        authMode === "oauth" &&
        cfg.spec.clientName === "TVHTML5" &&
        !oauthRetriedOnLoginRequired &&
        isLoginRequiredPlayability(attempt.status, attempt.reason)
      ) {
        oauthRetriedOnLoginRequired = true;
        var refreshedToken = ensureOAuthAccessToken(true);
        recordDiag("oauth_player_login_required_retry", {
          videoId: videoId,
          client: cfg.spec.clientName,
          status: attempt.status,
          refreshed: !!refreshedToken,
          expired: !!oauthSessionExpired
        });
        if (refreshedToken) {
          attempt = tryPlayerClient(videoId, cfg.spec, cfg.extra, true);
        }
      }
      if (!attempt.ok) {
        var failRec = {
          client: cfg.spec.clientName,
          status: attempt.status || "",
          httpStatus: attempt.httpStatus || 0,
          reason: attempt.reason || ""
        };
        if (cfg.includeAuth && loggedIn) {
          if (!authFailure) authFailure = failRec;
        } else {
          guestFailure = failRec;
        }
        continue;
      }
      var sdCheck = attempt.json.streamingData || {};
      var uCfgCheck =
        (attempt.json.playerConfig &&
          attempt.json.playerConfig.mediaCommonConfig &&
          attempt.json.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig &&
          attempt.json.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig.videoPlaybackUstreamerConfig) ||
        "";
      var hasSabr = !!sdCheck.serverAbrStreamingUrl && !!uCfgCheck;
      var hasHls = !!sdCheck.hlsManifestUrl;
      var adaptiveCheck = Array.isArray(sdCheck.adaptiveFormats) ? sdCheck.adaptiveFormats : [];
      var hasDirectAdaptive = false;
      for (var i = 0; i < adaptiveCheck.length; i++) {
        if (
          adaptiveCheck[i] &&
          ((typeof adaptiveCheck[i].url === "string" && adaptiveCheck[i].url.length > 0) ||
            typeof adaptiveCheck[i].signatureCipher === "string")
        ) {
          hasDirectAdaptive = true;
          break;
        }
      }

      if (cfg.preferSabr && hasSabr) {
        chosen = attempt;
        break;
      }
      if (!cfg.preferSabr && (hasHls || hasDirectAdaptive)) {
        chosen = attempt;
        break;
      }
      if (!fallbackAttempt && (hasSabr || hasDirectAdaptive || hasHls)) {
        fallbackAttempt = attempt;
      }
    }

    if (!chosen) chosen = fallbackAttempt;
    if (!chosen || !chosen.json || !chosen.json.streamingData) {
      recordDiag("playback_resolve_failed", {
        videoId: videoId,
        authMode: authMode,
        authClient: authFailure ? authFailure.client : "",
        authStatus: authFailure ? authFailure.status : "",
        authHttp: authFailure ? authFailure.httpStatus : 0,
        authReason: authFailure ? authFailure.reason : "",
        guestClient: guestFailure ? guestFailure.client : "",
        guestStatus: guestFailure ? guestFailure.status : "",
        guestReason: guestFailure ? guestFailure.reason : "",
        oauthRetried: oauthRetriedOnLoginRequired,
        oauthExpired: !!oauthSessionExpired
      });
      if (loggedIn && authFailure) {
        if (oauthSessionExpired) {
          throw new Error("YouTube 账号授权已失效，请重新扫码授权后继续播放");
        }
        if (isLoginRequiredPlayability(authFailure.status, authFailure.reason)) {
          throw new Error(
            "YouTube 已登录会话被拒绝（LOGIN_REQUIRED · " +
              authFailure.client +
              "），可能因授权会话异常或当前节点触发风控，请尝试「重新授权」或切换节点"
          );
        }
        // Preserve authenticated client's true error (e.g. UNPLAYABLE / region / members-only);
        // NEVER let trailing anonymous IOS/WEB LOGIN_REQUIRED mask the real failure!
        throw new Error(authFailure.reason || "无法解析 YouTube 播放流");
      }
      var guestReasonStr = String((guestFailure && guestFailure.reason) || "");
      var guestStatusStr = String((guestFailure && guestFailure.status) || "");
      if (!loggedIn && isLoginRequiredPlayability(guestStatusStr, guestReasonStr)) {
        throw new Error("YouTube 触发游客反爬验证（LOGIN_REQUIRED），请扫码登录账号后继续播放");
      }
      throw new Error(guestReasonStr || "无法解析 YouTube 播放流");
    }

    var playerJson = chosen.json;
    var clientSpec = chosen.clientSpec;
    var sd = playerJson.streamingData;
    var vd = playerJson.videoDetails || {};
    var isLive = !!vd.isLive || (!!vd.isLiveContent && !!sd.hlsManifestUrl && !sd.adaptiveFormats);
    var durationMs = (parseInt(vd.lengthSeconds || "0", 10) || 0) * 1000;
    var subtitles = extractSubtitles(playerJson);
    var trackingToken = buildTrackingToken(videoId, playerJson, clientSpec.clientName);
    var isTvClient = clientSpec.clientName === "TVHTML5";
    var isWebClient = clientSpec.clientName === "WEB" || clientSpec.clientName === "MWEB";
    var isBrowserClient = isWebClient || isTvClient;
    // Always prefer webCtx.jsUrl (base.js) because webCtx.sts was passed to player; tv-player-ias.js
    // uses a different hook shape and only serves as a fallback when webCtx.jsUrl is absent.
    var solverJsUrl = isBrowserClient
      ? (webCtx.jsUrl || (tvOAuthClientCache && tvOAuthClientCache.tvJsUrl) || "")
      : "";
    // Keep CDN / googlevideo headers credential-free (never send OAuth Bearer or Cookies to googlevideo.com)
    var playHeaders = isBrowserClient
      ? {
          "User-Agent": clientSpec.userAgent,
          "Origin": ORIGIN,
          "Referer": isTvClient ? ORIGIN + "/tv" : ORIGIN + "/"
        }
      : {
          "User-Agent": clientSpec.userAgent
        };

    // 1. Live HLS stream (direct manifest OR m.youtube.com iPhone Safari fallback with `/n/` deciphered)
    if (vd.isLive || isLive || (sd.hlsManifestUrl && vd.isLiveContent)) {
      if (sd.hlsManifestUrl) {
        var solvedLiveHls = decipherStreamUrl(sd.hlsManifestUrl, "", solverJsUrl || webCtx.jsUrl);
        return {
          transport: "HLS",
          videoUrl: solvedLiveHls,
          headers: playHeaders,
          durationMs: durationMs,
          isLive: true,
          subtitles: subtitles,
          trackingToken: trackingToken
        };
      }
      var mwebLive = resolveLiveHlsFromMobileWatch(videoId, solverJsUrl || webCtx.jsUrl);
      if (mwebLive && mwebLive.url) {
        return {
          transport: "HLS",
          videoUrl: mwebLive.url,
          headers: mwebLive.headers,
          durationMs: durationMs,
          isLive: true,
          subtitles: subtitles,
          trackingToken: trackingToken
        };
      }
    }

    // 2. Parse adaptive video & audio streams (AV1 / VP9 / H.264 up to 4K HDR + Opus / AAC)
    var rawAdaptive = Array.isArray(sd.adaptiveFormats) ? sd.adaptiveFormats : [];
    var allVideos = [];
    var allAudios = [];
    for (var j = 0; j < rawAdaptive.length; j++) {
      var nf = normalizeFormat(rawAdaptive[j], solverJsUrl);
      if (!nf) continue;
      if (nf.isAudio) allAudios.push(nf);
      else allVideos.push(nf);
    }
    allVideos = sortVideos(allVideos);
    allAudios = sortAudios(allAudios, clientSpec.clientName === "IOS");

    var directVideos = allVideos.filter(function (v) {
      return !!v.url;
    });
    var directAudios = allAudios.filter(function (a) {
      return !!a.url;
    });

    var muxedFormats = Array.isArray(sd.formats) ? sd.formats : [];
    var fallbackMuxedUrl = "";
    for (var m = 0; m < muxedFormats.length; m++) {
      var mf = muxedFormats[m];
      if (mf && (mf.url || mf.signatureCipher)) {
        fallbackMuxedUrl = decipherStreamUrl(mf.url || "", mf.signatureCipher || "", solverJsUrl);
        if (fallbackMuxedUrl) break;
      }
    }

    var rawSabrUrl = sd.serverAbrStreamingUrl || "";
    var sabrUrl = rawSabrUrl ? decipherStreamUrl(rawSabrUrl, "", solverJsUrl) : "";
    var ustreamerConfig =
      (playerJson.playerConfig &&
        playerJson.playerConfig.mediaCommonConfig &&
        playerJson.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig &&
        playerJson.playerConfig.mediaCommonConfig.mediaUstreamerRequestConfig.videoPlaybackUstreamerConfig) ||
      "";
    purevideo.log.info(
      "resolvePlayback stats client=" + clientSpec.clientName +
      " directV=" + directVideos.length + " directA=" + directAudios.length +
      " allV=" + allVideos.length + " hasSabr=" + (!!sabrUrl && !!ustreamerConfig) +
      " nSolved=" + (!!rawSabrUrl && sabrUrl !== rawSabrUrl)
    );

    // 3. Prefer UMP_SABR when on WEB/MWEB/TVHTML5 with SABR metadata (or whenever direct adaptive URLs are absent)
    var shouldUseSabr =
      !!sabrUrl &&
      !!ustreamerConfig &&
      allVideos.length > 0 &&
      allAudios.length > 0 &&
      ((isBrowserClient && hasRealPoToken) || !directVideos.length || !directAudios.length);

    if (shouldUseSabr) {
      var sabrVid = pickVideoFormat(allVideos, qualityId);
      var sabrAud = pickPairedAudio(allAudios, sabrVid, explicitAudioItag);
      var sabrPoToken = poTokens.contentPoToken || poTokens.sessionPoToken || "";
      purevideo.log.info(
        "resolvePlayback -> UMP_SABR client=" + clientSpec.clientName +
        " vItag=" + sabrVid.itag + " (" + codecFamily(sabrVid.codecs) + " " + sabrVid.height + "p)" +
        " aItag=" + sabrAud.itag + " (" + codecFamily(sabrAud.codecs) + ")" +
        " potLen=" + sabrPoToken.length
      );
      var sabrDurationMs = isLive ? 0 : (durationMs || sabrVid.durationMs || 0);
      return {
        transport: "UMP_SABR",
        headers: playHeaders,
        durationMs: sabrDurationMs,
        isLive: isLive,
        selectedQualityId: sabrVid.qualityId,
        videoOptions: allVideos.map(stripInternalFields),
        audioOptions: allAudios.map(stripInternalFields),
        subtitles: subtitles,
        fallbackVideoUrl: fallbackMuxedUrl,
        trackingToken: trackingToken,
        sabr: {
          serverAbrStreamingUrl: sabrUrl,
          videoPlaybackUstreamerConfig: ustreamerConfig,
          poToken: sabrPoToken,
          durationMs: sabrDurationMs,
          videoFormats: allVideos.map(stripInternalFields),
          audioFormats: allAudios.map(stripInternalFields),
          selectedVideoItag: sabrVid.itag,
          selectedAudioItag: sabrAud.itag,
          clientInfo: {
            clientName: parseInt(clientSpec.clientNameId, 10) || 1,
            clientVersion: clientSpec.clientVersion,
            osName: clientSpec.osName || (isTvClient ? "Linux" : isWebClient ? "Windows" : "Android"),
            osVersion: clientSpec.osVersion || (isWebClient ? "10.0" : "15"),
            deviceMake: clientSpec.deviceMake || "",
            deviceModel: clientSpec.deviceModel || "",
            hl: clientSpec.hl || "zh-CN"
          },
          isLive: isLive
        }
      };
    }

    // 4. Direct Dual-Stream adaptive playback (4K HDR AV1 / VP9 / H.264 + AAC / Opus)
    if (directVideos.length && directAudios.length) {
      var selVid = pickVideoFormat(directVideos, qualityId);
      var selAud = pickPairedAudio(directAudios, selVid, explicitAudioItag);
      var audioFallbackUrls = [];
      if (selAud && selAud.url) audioFallbackUrls.push(selAud.url);
      for (var ai = 0; ai < directAudios.length && audioFallbackUrls.length < 3; ai++) {
        if (directAudios[ai].url && audioFallbackUrls.indexOf(directAudios[ai].url) < 0) {
          audioFallbackUrls.push(directAudios[ai].url);
        }
      }
      purevideo.log.info(
        "resolvePlayback -> DUAL_STREAM client=" + clientSpec.clientName +
        " vItag=" + selVid.itag + " aItag=" + selAud.itag
      );
      return {
        transport: "DUAL_STREAM",
        chunkedRange: true,
        videoUrl: selVid.url,
        audioUrl: selAud.url,
        videoUrls: [selVid.url],
        audioUrls: audioFallbackUrls.length ? audioFallbackUrls : [selAud.url],
        headers: playHeaders,
        durationMs: durationMs || selVid.durationMs || 0,
        isLive: false,
        selectedQualityId: selVid.qualityId,
        videoOptions: directVideos.map(stripInternalFields),
        audioOptions: directAudios.map(stripInternalFields),
        subtitles: subtitles,
        fallbackVideoUrl: fallbackMuxedUrl,
        trackingToken: trackingToken
      };
    }

    // 5. Fallback to muxed progressive or HLS
    if (fallbackMuxedUrl) {
      return {
        transport: "PROGRESSIVE",
        chunkedRange: true,
        videoUrl: fallbackMuxedUrl,
        headers: playHeaders,
        durationMs: durationMs,
        isLive: false,
        subtitles: subtitles,
        trackingToken: trackingToken
      };
    }
    if (sd.hlsManifestUrl) {
      return {
        transport: "HLS",
        videoUrl: sd.hlsManifestUrl,
        headers: playHeaders,
        durationMs: durationMs,
        isLive: isLive,
        subtitles: subtitles,
        trackingToken: trackingToken
      };
    }

    throw new Error("未找到可用的音视频播放流");
  }

  // ---------------------------------------------------------------------------
  // Watch Progress Cloud Sync (Authenticated: OAuth Bearer OR WebView Cookie)
  // ---------------------------------------------------------------------------

  function normalizeAbsoluteUrl(url) {
    if (!url || typeof url !== "string") return "";
    if (url.indexOf("//") === 0) return "https:" + url;
    if (url.indexOf("/") === 0) return ORIGIN + url;
    return url;
  }

  function appendQueryParams(baseUrl, params) {
    var abs = normalizeAbsoluteUrl(baseUrl);
    var parts = [];
    var keys = Object.keys(params);
    for (var i = 0; i < keys.length; i++) {
      var k = keys[i];
      var v = params[k];
      if (v != null && String(v).length > 0) {
        parts.push(encodeURIComponent(k) + "=" + encodeURIComponent(String(v)));
      }
    }
    if (!parts.length) return abs;
    return abs + (abs.indexOf("?") >= 0 ? "&" : "?") + parts.join("&");
  }

  function reportProgress(args) {
    var mode = getAuthMode();
    if (mode === "guest") {
      return { ok: false, skipped: "guest" };
    }
    if (mode === "oauth" && !ensureOAuthAccessToken(false)) {
      return { ok: false, skipped: "auth_expired" };
    }
    var tokenRaw = (args && args.trackingToken) || "";
    if (!tokenRaw) return { ok: false, skipped: "no_tracking" };

    var token = null;
    try {
      token = JSON.parse(tokenRaw);
    } catch (e) {
      return { ok: false, skipped: "invalid_tracking" };
    }
    if (!token || !token.cpn) return { ok: false, skipped: "no_cpn" };

    var posSec = Math.max(0, ((args.positionMs || 0) / 1000)).toFixed(3);
    var durSec = Math.max(0, ((args.durationMs || 0) / 1000)).toFixed(3);
    var state = (args && args.state) || "playing";
    var useTvClient = mode === "oauth" && token.clientName === "TVHTML5";
    var statsClient = useTvClient ? TVHTML5_CLIENT : WEB_CLIENT;
    var elParam = useTvClient ? "leanback" : "detailpage";
    var headers = buildInnertubeHeaders(statsClient, true, false);

    if (token.playUrl && !playbackReportedCpn[token.cpn]) {
      playbackReportedCpn[token.cpn] = true;
      try {
        var playFull = appendQueryParams(token.playUrl, {
          ns: "yt",
          el: elParam,
          cpn: token.cpn,
          ver: "2",
          cmt: posSec,
          len: durSec
        });
        purevideo.http.get(playFull, headers);
      } catch (e1) {
        purevideo.log.warn("playback stats sync failed: " + String(e1));
      }
    }

    if (token.watchUrl) {
      var prevRaw = lastReportedWatchSec[token.cpn];
      var prevSec =
        prevRaw != null && parseFloat(prevRaw) <= parseFloat(posSec)
          ? prevRaw
          : posSec;
      lastReportedWatchSec[token.cpn] = posSec;
      var watchParams = {
        ns: "yt",
        el: elParam,
        cpn: token.cpn,
        ver: "2",
        cmt: posSec,
        st: prevSec,
        et: posSec,
        len: durSec,
        state: state
      };
      if (state === "ended" || state === "paused") {
        watchParams.final = "1";
      }
      var watchFull = appendQueryParams(token.watchUrl, watchParams);
      var resp = purevideo.http.get(watchFull, headers);
      return { ok: !!(resp && resp.ok) };
    }

    return { ok: true };
  }

  // Register PureVideo Plugin API v1 entry point
  global.PureVideoPlugin = {
    getTabs: getTabs,
    getFeed: getFeed,
    search: search,
    getChannel: getChannel,
    getDetail: getDetail,
    getAuthState: getAuthState,
    beginAuth: beginAuth,
    pollAuth: pollAuth,
    completeWebAuth: completeWebAuth,
    signOut: signOut,
    resolvePlayback: resolvePlayback,
    refreshPoToken: refreshPoToken,
    reportProgress: reportProgress,
    getInteractions: getInteractions,
    performAction: performAction,
    getComments: getComments,
    getCommentReplies: getCommentReplies,
    pollLiveChat: pollLiveChat
  };
})(globalThis);

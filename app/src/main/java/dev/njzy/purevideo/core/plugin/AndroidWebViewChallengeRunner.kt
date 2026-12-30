package dev.njzy.purevideo.core.plugin

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Generic Android offscreen WebView challenge evaluator (`purevideo.webview.evalChallenge`).
 *
 * Supports two clean modes (100% platform-agnostic, zero site-specific hardcoding):
 * 1. **One-shot (`sessionKey == ""`)**: spins up a short-lived sandboxed WebView and destroys it
 *    immediately on completion or timeout.
 * 2. **Warm reusable session (`sessionKey != ""`)**: keeps the WebView realm alive under a
 *    synchronized per-session lock with an automatic 15-minute idle teardown and explicit
 *    `resetSession` / `destroySessionsByPrefix` cleanup so plugins can run fast (<15 ms) follow-up
 *    evaluations inside an initialized browser integrity realm without rebooting WebView each time.
 */
class AndroidWebViewChallengeRunner(
    private val appContext: Context,
) : PluginWebViewChallengeRunner {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callIdGen = AtomicLong(1L)
    private val sessions = ConcurrentHashMap<String, PersistentChallengeSession>()

    private class PendingCall(
        val callId: Long,
        val latch: CountDownLatch = CountDownLatch(1),
        val result: AtomicReference<PluginWebViewChallengeResult?> = AtomicReference(null),
    ) {
        fun complete(res: PluginWebViewChallengeResult): Boolean {
            if (result.compareAndSet(null, res)) {
                latch.countDown()
                return true
            }
            return false
        }
    }

    private inner class PersistentChallengeSession(
        val key: String,
    ) {
        val callLock = Any()
        @Volatile var webView: WebView? = null
        @Volatile var pageLoaded: Boolean = false
        @Volatile var activeCall: PendingCall? = null
        @Volatile var idleCleanupRunnable: Runnable? = null

        fun scheduleIdleCleanup() {
            idleCleanupRunnable?.let { mainHandler.removeCallbacks(it) }
            val r = Runnable { destroy() }
            idleCleanupRunnable = r
            mainHandler.postDelayed(r, SESSION_IDLE_TTL_MS)
        }

        fun destroy() {
            sessions.remove(key, this)
            idleCleanupRunnable?.let { mainHandler.removeCallbacks(it) }
            idleCleanupRunnable = null
            activeCall?.complete(PluginWebViewChallengeResult(ok = false, error = "WebView session destroyed"))
            activeCall = null
            pageLoaded = false
            val wv = webView
            webView = null
            if (wv != null) {
                mainHandler.post {
                    runCatching {
                        wv.stopLoading()
                        wv.loadUrl("about:blank")
                        wv.removeJavascriptInterface("PureVideoChallenge")
                        wv.destroy()
                    }
                }
            }
        }
    }

    override fun evalChallenge(req: PluginWebViewChallengeRequest): PluginWebViewChallengeResult {
        val timeoutMs = req.timeoutMs.coerceIn(1_000L, 45_000L)
        if (req.sessionKey.isNotBlank()) {
            return evalPersistentSession(req, timeoutMs)
        }
        return evalOneShot(req, timeoutMs)
    }

    override fun destroySessionsByPrefix(prefix: String) {
        if (prefix.isBlank()) return
        sessions.keys.filter { it.startsWith(prefix) }.forEach { key ->
            sessions[key]?.destroy()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView(wv: WebView, userAgent: String) {
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            cacheMode = WebSettings.LOAD_DEFAULT
            if (userAgent.isNotBlank()) {
                userAgentString = userAgent
            } else {
                // Keep authentic platform/Chromium version matching navigator.userAgentData,
                // stripping only the WebView `; wv` marker.
                val nativeUa = userAgentString.orEmpty()
                if ("; wv)" in nativeUa) {
                    userAgentString = nativeUa.replace("; wv)", ")")
                }
            }
        }
        // Provide a realistic non-zero viewport so offscreen challenges observe normal window metrics
        runCatching {
            val wSpec = android.view.View.MeasureSpec.makeMeasureSpec(1280, android.view.View.MeasureSpec.EXACTLY)
            val hSpec = android.view.View.MeasureSpec.makeMeasureSpec(720, android.view.View.MeasureSpec.EXACTLY)
            wv.measure(wSpec, hSpec)
            wv.layout(0, 0, 1280, 720)
        }
        wv.webChromeClient =
            object : WebChromeClient() {
                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                    val lvl = consoleMessage?.messageLevel()
                    if (lvl == ConsoleMessage.MessageLevel.ERROR) {
                        Log.w(
                            TAG,
                            "WebView console error line=${consoleMessage.lineNumber()}: ${redactSensitiveForPluginLog(consoleMessage.message().orEmpty()).take(220)}",
                        )
                    }
                    return true
                }
            }
    }

    private fun evalPersistentSession(
        req: PluginWebViewChallengeRequest,
        timeoutMs: Long,
    ): PluginWebViewChallengeResult {
        if (req.resetSession) {
            sessions[req.sessionKey]?.destroy()
        }
        val session = sessions.computeIfAbsent(req.sessionKey) { PersistentChallengeSession(it) }
        synchronized(session.callLock) {
            if (req.resetSession && session.webView != null) {
                session.destroy()
            }
            val activeSession = sessions.computeIfAbsent(req.sessionKey) { PersistentChallengeSession(it) }
            val callId = callIdGen.getAndIncrement()
            val pending = PendingCall(callId)
            activeSession.activeCall = pending

            val needsLoad = !activeSession.pageLoaded || activeSession.webView == null || req.html.isNotBlank()
            val scriptInjected = AtomicBoolean(false)

            mainHandler.post {
                runCatching {
                    var wv = activeSession.webView
                    if (wv == null) {
                        wv = WebView(appContext.applicationContext)
                        configureWebView(wv, req.userAgent)
                        val bridge =
                            object {
                                @JavascriptInterface
                                fun resolve(value: String?) {
                                    activeSession.activeCall?.complete(
                                        PluginWebViewChallengeResult(ok = true, value = value.orEmpty())
                                    )
                                }

                                @JavascriptInterface
                                fun resolveWithId(id: Long, value: String?) {
                                    val cur = activeSession.activeCall
                                    if (cur != null && cur.callId == id) {
                                        cur.complete(PluginWebViewChallengeResult(ok = true, value = value.orEmpty()))
                                    }
                                }

                                @JavascriptInterface
                                fun reject(err: String?) {
                                    activeSession.activeCall?.complete(
                                        PluginWebViewChallengeResult(
                                            ok = false,
                                            error = err?.take(256).orEmpty().ifBlank { "Challenge rejected" },
                                        )
                                    )
                                }

                                @JavascriptInterface
                                fun rejectWithId(id: Long, err: String?) {
                                    val cur = activeSession.activeCall
                                    if (cur != null && cur.callId == id) {
                                        cur.complete(
                                            PluginWebViewChallengeResult(
                                                ok = false,
                                                error = err?.take(256).orEmpty().ifBlank { "Challenge rejected" },
                                            )
                                        )
                                    }
                                }
                            }
                        wv.addJavascriptInterface(bridge, "PureVideoChallenge")
                        activeSession.webView = wv
                    } else if (req.userAgent.isNotBlank() && wv.settings.userAgentString != req.userAgent) {
                        wv.settings.userAgentString = req.userAgent
                    }

                    val wrappedScript = wrapScriptWithCallId(callId, req.script)
                    if (needsLoad) {
                        activeSession.pageLoaded = false
                        wv.webViewClient =
                            object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean = false

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (url == "about:blank" && (req.html.isNotBlank() || req.url.isNotBlank())) return
                                    activeSession.pageLoaded = true
                                    if (wrappedScript.isNotBlank() && scriptInjected.compareAndSet(false, true)) {
                                        view?.evaluateJavascript(wrappedScript, null)
                                    }
                                }
                            }
                        val baseUrl = req.url.ifBlank { "https://localhost/" }
                        when {
                            req.html.isNotBlank() ->
                                wv.loadDataWithBaseURL(baseUrl, req.html, "text/html", "UTF-8", baseUrl)
                            req.url.isNotBlank() ->
                                wv.loadUrl(req.url)
                            else ->
                                wv.loadDataWithBaseURL(
                                    baseUrl,
                                    "<!doctype html><html><head><meta charset='utf-8'></head><body></body></html>",
                                    "text/html",
                                    "UTF-8",
                                    baseUrl,
                                )
                        }
                    } else if (wrappedScript.isNotBlank()) {
                        wv.evaluateJavascript(wrappedScript, null)
                    } else {
                        pending.complete(PluginWebViewChallengeResult(ok = true, value = ""))
                    }
                }.onFailure { err ->
                    pending.complete(
                        PluginWebViewChallengeResult(
                            ok = false,
                            error = err.message ?: "WebView init failed",
                        )
                    )
                }
            }

            val completed = pending.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!completed) {
                pending.complete(PluginWebViewChallengeResult(ok = false, error = "WebView challenge timed out"))
            }
            if (activeSession.activeCall === pending) {
                activeSession.activeCall = null
            }
            val finalRes =
                pending.result.get()
                    ?: PluginWebViewChallengeResult(ok = false, error = "WebView challenge aborted")
            if (!finalRes.ok && !activeSession.pageLoaded) {
                activeSession.destroy()
            } else {
                activeSession.scheduleIdleCleanup()
            }
            return finalRes
        }
    }

    private fun evalOneShot(
        req: PluginWebViewChallengeRequest,
        timeoutMs: Long,
    ): PluginWebViewChallengeResult {
        val callId = callIdGen.getAndIncrement()
        val pending = PendingCall(callId)
        val scriptInjected = AtomicBoolean(false)
        var webViewRef: WebView? = null

        fun finish(res: PluginWebViewChallengeResult) {
            if (pending.complete(res)) {
                mainHandler.post {
                    runCatching {
                        webViewRef?.stopLoading()
                        webViewRef?.loadUrl("about:blank")
                        webViewRef?.removeJavascriptInterface("PureVideoChallenge")
                        webViewRef?.destroy()
                    }
                    webViewRef = null
                }
            }
        }

        mainHandler.post {
            runCatching {
                val wv = WebView(appContext.applicationContext)
                webViewRef = wv
                configureWebView(wv, req.userAgent)
                val bridge =
                    object {
                        @JavascriptInterface
                        fun resolve(value: String?) {
                            finish(PluginWebViewChallengeResult(ok = true, value = value.orEmpty()))
                        }

                        @JavascriptInterface
                        fun resolveWithId(id: Long, value: String?) {
                            if (id == callId) finish(PluginWebViewChallengeResult(ok = true, value = value.orEmpty()))
                        }

                        @JavascriptInterface
                        fun reject(err: String?) {
                            finish(
                                PluginWebViewChallengeResult(
                                    ok = false,
                                    error = err?.take(256).orEmpty().ifBlank { "Challenge rejected" },
                                )
                            )
                        }

                        @JavascriptInterface
                        fun rejectWithId(id: Long, err: String?) {
                            if (id == callId) {
                                finish(
                                    PluginWebViewChallengeResult(
                                        ok = false,
                                        error = err?.take(256).orEmpty().ifBlank { "Challenge rejected" },
                                    )
                                )
                            }
                        }
                    }
                wv.addJavascriptInterface(bridge, "PureVideoChallenge")
                val wrappedScript = wrapScriptWithCallId(callId, req.script)
                wv.webViewClient =
                    object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean = false

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (wrappedScript.isNotBlank() && scriptInjected.compareAndSet(false, true)) {
                                view?.evaluateJavascript(wrappedScript, null)
                            }
                        }
                    }

                val baseUrl = req.url.ifBlank { "https://localhost/" }
                when {
                    req.html.isNotBlank() ->
                        wv.loadDataWithBaseURL(baseUrl, req.html, "text/html", "UTF-8", baseUrl)
                    req.url.isNotBlank() ->
                        wv.loadUrl(req.url)
                    else ->
                        wv.loadDataWithBaseURL(
                            baseUrl,
                            "<!doctype html><html><head><meta charset='utf-8'></head><body></body></html>",
                            "text/html",
                            "UTF-8",
                            baseUrl,
                        )
                }
            }.onFailure { err ->
                finish(PluginWebViewChallengeResult(ok = false, error = err.message ?: "WebView init failed"))
            }
        }

        val completed = pending.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        if (!completed) {
            finish(PluginWebViewChallengeResult(ok = false, error = "WebView challenge timed out"))
        }
        return pending.result.get()
            ?: PluginWebViewChallengeResult(ok = false, error = "WebView challenge aborted")
    }

    private fun wrapScriptWithCallId(callId: Long, script: String): String {
        if (script.isBlank()) return ""
        return """
            (function() {
              window.__pvCallId = $callId;
              window.__pvResolve = function(v) { PureVideoChallenge.resolveWithId($callId, v == null ? "" : String(v)); };
              window.__pvReject = function(e) { PureVideoChallenge.rejectWithId($callId, e == null ? "error" : String(e)); };
              try {
                $script
              } catch (err) {
                PureVideoChallenge.rejectWithId($callId, String(err && err.stack ? err.stack : err));
              }
            })();
        """.trimIndent()
    }

    companion object {
        private const val TAG = "PureVideoWebView"
        private const val SESSION_IDLE_TTL_MS = 15L * 60L * 1000L
    }
}

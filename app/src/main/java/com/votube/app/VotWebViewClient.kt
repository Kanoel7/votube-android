package com.votube.app

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.votube.app.bridge.VotScriptManager
import com.votube.app.bridge.WebRole
import com.votube.app.util.YouTubeUrlParser

interface WebNavigationCallbacks {
    fun onPageStarted(url: String)
    fun onPageFinished(url: String)
    fun onUrlUpdated(url: String)
    fun onMainFrameError(description: String, failingUrl: String)
    fun onVotInjected(url: String)
    fun onOpenExternalUrl(intent: Intent)

    /** Lets the app send a page-level navigation to the other WebView. Return true when handled. */
    fun onRouteNavigation(url: String): Boolean

    /** The WebView's own process died; every WebView in the app is unusable from now on. */
    fun onRendererGone(crashed: Boolean)
}

/**
 * Handles navigation rules, external link delegation, error recovery, and
 * idempotent injection of the GM bridge + MIT VOT userscript on YouTube pages.
 */
class VotWebViewClient(
    private val scriptManager: VotScriptManager,
    private val role: WebRole,
    private val documentStartSupported: Boolean,
    private val callbacks: WebNavigationCallbacks
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return false
        val url = uri.toString()

        if (uri.scheme == "intent" || uri.scheme == "vnd.youtube") {
            // Prevent m.youtube.com or Google auth flows from kicking the user out to Chrome / native YouTube
            val fallback = uri.getQueryParameter("browser_fallback_url")
            if (!fallback.isNullOrBlank() && YouTubeUrlParser.shouldOpenInsideApp(fallback)) {
                view.loadUrl(fallback)
                return true
            }
            val parsedUrl = runCatching {
                val parsed = Intent.parseUri(url, Intent.URI_INTENT_SCHEME)
                parsed.getStringExtra("browser_fallback_url") ?: parsed.dataString
            }.getOrNull()
            if (!parsedUrl.isNullOrBlank() && YouTubeUrlParser.shouldOpenInsideApp(parsedUrl)) {
                view.loadUrl(parsedUrl)
            }
            return true
        }

        if (request.isForMainFrame && callbacks.onRouteNavigation(url)) return true

        if (YouTubeUrlParser.shouldOpenInsideApp(url)) {
            // Keep auth & consent URLs untouched; normalize bare youtu.be shortlinks to m.youtube.com
            val host = uri.host?.lowercase()
            if (host == "youtu.be" || host == "www.youtu.be") {
                YouTubeUrlParser.normalizeToMobileUrl(url)?.let { normalized ->
                    view.loadUrl(normalized)
                    return true
                }
            }
            return false
        }

        // Open non-YouTube external links (e.g., from video descriptions) in the system browser
        if (uri.scheme == "https" || uri.scheme == "http") {
            Log.d(TAG, "Opening external URL outside WebView: $url")
            callbacks.onOpenExternalUrl(Intent(Intent.ACTION_VIEW, uri))
            return true
        }
        return true
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        if (!url.isNullOrBlank()) {
            callbacks.onPageStarted(url)
            if (!documentStartSupported && YouTubeUrlParser.isVotTargetHost(url)) {
                injectPolyfillFallback(view)
            }
        }
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        if (url.isNullOrBlank()) return
        callbacks.onPageFinished(url)

        if (YouTubeUrlParser.isVotTargetHost(url)) {
            injectVotEngine(view, url)
        }
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        if (!url.isNullOrBlank()) {
            callbacks.onUrlUpdated(url)
            // Ensure VOT stays injected even across SPA transitions if initial page load raced
            if (YouTubeUrlParser.isVotTargetHost(url)) {
                injectVotEngine(view, url)
            }
        }
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        super.onReceivedError(view, request, error)
        if (!request.isForMainFrame) return

        val code = error.errorCode
        val description = error.description?.toString().orEmpty()
        Log.w(TAG, "Main frame error ($code): $description for ${request.url}")

        if (code == ERROR_HOST_LOOKUP ||
            code == ERROR_CONNECT ||
            code == ERROR_TIMEOUT ||
            code == ERROR_IO ||
            code == ERROR_PROXY_AUTHENTICATION
        ) {
            callbacks.onMainFrameError(description, request.url.toString())
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        Log.e(TAG, "WebView renderer gone in $role, crashed=${detail.didCrash()}")
        callbacks.onRendererGone(detail.didCrash())
        return true // Returning false would take the whole app down.
    }

    private fun injectPolyfillFallback(view: WebView) {
        val polyfill = runCatching { scriptManager.loadGmPolyfill() }.getOrNull() ?: return
        view.evaluateJavascript(polyfill, null)
        injectShell(view)
    }

    private fun injectShell(view: WebView) {
        val shell = runCatching { scriptManager.loadShellScript(role) }.getOrNull() ?: return
        view.evaluateJavascript(shell, null)
    }

    fun injectVotEngine(view: WebView, url: String) {
        // Check idempotency guard inside the page first so SPA navigations don't re-send 1 MB
        view.evaluateJavascript(
            "(function(){ return Boolean(window.__votubeEngineInjected && window.__votubeGmBridgeReady && window.__votubeExtensionsLoaded); })()"
        ) { result ->
            if (result == "true") return@evaluateJavascript

            val polyfill = runCatching { scriptManager.loadGmPolyfill() }.getOrNull()
            val votScript = runCatching { scriptManager.loadVotScript() }.getOrElse { err ->
                Log.e(TAG, "Failed to load VOT script", err)
                return@evaluateJavascript
            }

            if (polyfill != null) {
                view.evaluateJavascript(polyfill, null)
            }
            injectShell(view)

            val wrapped = buildString(votScript.length + 256) {
                append("(function(){\n")
                append("if (!window.__votubeGmBridgeReady) return; if (window.__votubeEngineInjected) return 'already';\n")
                append("window.__votubeEngineInjected = true;\n")
                append("try {\n")
                append(votScript)
                append("\nreturn 'ok';\n")
                append("} catch (e) {\n")
                append("window.__votubeEngineInjected = false;\n")
                append("console.error('[VOTube] Engine init error:', e);\n")
                append("return 'err:' + (e && e.message ? e.message : e);\n")
                append("}\n")
                append("})();")
            }

            view.evaluateJavascript(wrapped) { status ->
                Log.i(TAG, "VOT engine injection result for $url -> $status")
                if (status?.contains("ok") == true || status?.contains("already") == true) {
                    callbacks.onVotInjected(url)
                }
            }

            // Inject optional SponsorBlock + Skip button highlight extensions cleanly after GM bridge
            val extensionsScript = runCatching { scriptManager.loadExtensionsScript() }.getOrNull()
            if (extensionsScript != null) {
                view.evaluateJavascript(extensionsScript, null)
            }
        }
    }

    companion object {
        private const val TAG = "VotWebViewClient"
    }
}

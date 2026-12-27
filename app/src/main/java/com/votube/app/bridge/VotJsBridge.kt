package com.votube.app.bridge

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

interface VotBridgeListener {
    fun onBridgeReady(url: String)
    fun onVotNotification(title: String, text: String)
    fun onXhrActivity(totalCount: Int, lastHost: String, status: Int)
    fun onPlaybackStateChanged(isPlaying: Boolean, title: String)
}

/**
 * Exposes `window.VotNative` to the YouTube WebView for GM_xmlhttpRequest,
 * GM storage, script metadata, background playback state, and status reporting.
 */
class VotJsBridge(
    private val webViewProvider: () -> WebView?,
    private val storage: VotStorage,
    private val httpClient: VotHttpClient,
    private val responseStore: VotResponseStore,
    private val scriptManager: VotScriptManager,
    private val listener: VotBridgeListener
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val xhrCounter = AtomicInteger(0)

    @JavascriptInterface
    fun getScriptVersion(token: String): String = if (token == scriptManager.bridgeToken) scriptManager.getVersion() else ""

    @JavascriptInterface
    fun reportBridgeReady(token: String, url: String) {
        if (token != scriptManager.bridgeToken) return
        mainHandler.post { listener.onBridgeReady(url) }
    }

    @JavascriptInterface
    fun onPlaybackStateChanged(token: String, isPlaying: Boolean, title: String) {
        if (token != scriptManager.bridgeToken) return
        mainHandler.post { listener.onPlaybackStateChanged(isPlaying, title) }
    }

    @JavascriptInterface
    fun notify(token: String, title: String, text: String) {
        if (token != scriptManager.bridgeToken) return
        mainHandler.post { listener.onVotNotification(title, text) }
    }

    @JavascriptInterface
    fun storageGet(token: String, key: String): String {
        if (token != scriptManager.bridgeToken) return ""
        return storage.getRaw(key) ?: ""
    }

    @JavascriptInterface
    fun storageSet(token: String, key: String, rawJson: String) {
        if (token != scriptManager.bridgeToken) return
        storage.setRaw(key, rawJson)
    }

    @JavascriptInterface
    fun storageDelete(token: String, key: String) {
        if (token != scriptManager.bridgeToken) return
        storage.delete(key)
    }

    @JavascriptInterface
    fun storageList(token: String): String {
        if (token != scriptManager.bridgeToken) return ""
        return storage.listKeysJson()
    }

    @JavascriptInterface
    fun readResponseChunk(token: String, responseId: String, offset: Int, maxLength: Int): String {
        if (token != scriptManager.bridgeToken) return ""
        return responseStore.readChunkBase64(responseId, offset, maxLength)
    }

    @JavascriptInterface
    fun releaseResponse(token: String, responseId: String) {
        if (token != scriptManager.bridgeToken) return
        responseStore.release(responseId)
    }

    @JavascriptInterface
    fun xhrAbort(token: String, requestId: String) {
        if (token != scriptManager.bridgeToken) return
        httpClient.abort(requestId)
    }

    @JavascriptInterface
    fun xhrRequest(token: String, requestJson: String) {
        if (token != scriptManager.bridgeToken) return
        val parsed = runCatching { parseRequest(requestJson) }.getOrElse { err ->
            Log.e(TAG, "Failed to parse XHR request", err)
            return
        }

        ioScope.launch {
            val result = runCatching { httpClient.execute(parsed) }.getOrElse {
                VotHttpResult(parsed.id, "error", error = "Invalid request")
            }
            val count = xhrCounter.incrementAndGet()
            val host = runCatching { java.net.URI(parsed.url).host ?: "" }.getOrDefault("")
            Log.d(TAG, "GM_XHR #$count ${parsed.method} $host -> ${result.outcome} (${result.status}, ${result.bodyLength}B)")
            mainHandler.post {
                listener.onXhrActivity(count, host, result.status)
                dispatchXhrResultToJs(result)
            }
        }
    }

    fun pushNativeStorageChange(key: String, oldRaw: String?, newRaw: String) {
        val js = "if (window.__votNativeStorageChanged) { window.__votNativeStorageChanged(${JSONObject.quote(key)}, ${JSONObject.quote(oldRaw ?: "")}, ${JSONObject.quote(newRaw)}); }"
        mainHandler.post {
            webViewProvider()?.evaluateJavascript(js, null)
        }
    }

    fun dispatchMediaCommand(command: String) {
        val js = "if (window.__votubeMediaAction) { window.__votubeMediaAction(${JSONObject.quote(command)}); }"
        mainHandler.post {
            webViewProvider()?.evaluateJavascript(js, null)
        }
    }

    fun getXhrCount(): Int = xhrCounter.get()

    fun destroy() {
        httpClient.abortAll()
        responseStore.clear()
        ioScope.cancel()
    }

    private fun dispatchXhrResultToJs(result: VotHttpResult) {
        val webView = webViewProvider()
        if (webView == null) {
            if (result.responseId.isNotEmpty()) responseStore.release(result.responseId)
            return
        }

        val metaJson = JSONObject().apply {
            put("id", result.id)
            put("outcome", result.outcome)
            put("status", result.status)
            put("statusText", result.statusText)
            put("finalUrl", result.finalUrl)
            put("responseHeaders", result.responseHeaders)
            put("responseId", result.responseId)
            put("bodyLength", result.bodyLength)
            put("error", result.error)
        }.toString()

        webView.evaluateJavascript(
            "if (window.__votNativeXhrCallback) { window.__votNativeXhrCallback($metaJson); }",
            null
        )
    }

    private fun parseRequest(requestJson: String): VotHttpRequest {
        val obj = JSONObject(requestJson)
        val headersObj = obj.optJSONObject("headers")
        val headersMap = linkedMapOf<String, String>()
        if (headersObj != null) {
            val keys = headersObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                headersMap[k] = headersObj.optString(k, "")
            }
        }
        return VotHttpRequest(
            id = obj.getString("id"),
            url = obj.getString("url"),
            method = obj.optString("method", "GET"),
            headers = headersMap,
            bodyType = obj.optString("bodyType", "none"),
            bodyData = obj.optString("bodyData", ""),
            timeoutMs = obj.optLong("timeout", 30_000L),
            redirect = obj.optString("redirect", "follow"),
            anonymous = obj.optBoolean("anonymous", false)
        )
    }

    companion object {
        private const val TAG = "VotJsBridge"
        const val JS_INTERFACE_NAME = "VotNative"
    }
}

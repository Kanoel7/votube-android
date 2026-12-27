package com.votube.app

import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebView
import com.votube.app.util.YouTubeUrlParser

interface WebChromeCallbacks {
    fun onProgressChanged(progress: Int)
    fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback)
    fun onExitFullscreen()
}

/**
 * Supports native YouTube fullscreen playback, top loading indicator,
 * EME protected media permissions on YouTube origins, and JS diagnostics logging.
 */
class VotWebChromeClient(
    private val callbacks: WebChromeCallbacks
) : WebChromeClient() {

    override fun onProgressChanged(view: WebView?, newProgress: Int) {
        super.onProgressChanged(view, newProgress)
        callbacks.onProgressChanged(newProgress)
    }

    override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
        if (view == null || callback == null) {
            super.onShowCustomView(view, callback)
            return
        }
        callbacks.onEnterFullscreen(view, callback)
    }

    override fun onHideCustomView() {
        super.onHideCustomView()
        callbacks.onExitFullscreen()
    }

    override fun onPermissionRequest(request: PermissionRequest?) {
        if (request == null) return
        val origin = request.origin?.toString()
        if (YouTubeUrlParser.isYouTubeHost(origin)) {
            val allowed = request.resources.filter {
                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            }
            if (allowed.isNotEmpty()) {
                request.grant(allowed.toTypedArray())
                return
            }
        }
        request.deny()
    }

    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
        if (consoleMessage != null) {
            val msg = "${consoleMessage.message()} (${consoleMessage.sourceId()}:${consoleMessage.lineNumber()})"
            when (consoleMessage.messageLevel()) {
                ConsoleMessage.MessageLevel.ERROR -> Log.e(TAG, msg)
                ConsoleMessage.MessageLevel.WARNING -> Log.w(TAG, msg)
                else -> Log.d(TAG, msg)
            }
        }
        return true
    }

    companion object {
        private const val TAG = "VOTubeJS"
    }
}

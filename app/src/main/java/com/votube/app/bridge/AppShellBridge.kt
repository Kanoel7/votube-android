package com.votube.app.bridge

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/** Which of the two WebViews a page runs in. */
enum class WebRole(val jsName: String) { BROWSE("browse"), PLAYER("player") }

/** Calls from `app_shell.js`, delivered on the main thread. */
interface AppShellListener {
    fun onOpenVideo(url: String)
    fun onBrowse(url: String)
    fun onOpenExternal(url: String)
    fun onMinimize()
    fun onOverlayChanged(role: WebRole, open: Boolean)

    /** Video box as fractions of the page width; [videoAspect] is 0 while unknown. */
    fun onVideoRect(left: Float, top: Float, width: Float, height: Float, videoAspect: Float)
    fun onProgress(positionSec: Double, durationSec: Double)
}

class AppShellBridge(
    private val role: WebRole,
    private val token: String,
    private val listener: AppShellListener
) {
    private val main = Handler(Looper.getMainLooper())

    private fun post(caller: String, block: AppShellListener.() -> Unit) {
        if (caller == token) main.post { listener.block() }
    }

    @JavascriptInterface
    fun openVideo(token: String, url: String) = post(token) { onOpenVideo(url) }

    @JavascriptInterface
    fun browse(token: String, url: String) = post(token) { onBrowse(url) }

    @JavascriptInterface
    fun openExternal(token: String, url: String) = post(token) { onOpenExternal(url) }

    @JavascriptInterface
    fun minimize(token: String) = post(token) { onMinimize() }

    @JavascriptInterface
    fun onOverlayChanged(token: String, open: Boolean) = post(token) { onOverlayChanged(role, open) }

    @JavascriptInterface
    fun onVideoRect(token: String, left: Double, top: Double, width: Double, height: Double, aspect: Double) =
        post(token) {
            onVideoRect(left.toFloat(), top.toFloat(), width.toFloat(), height.toFloat(), aspect.toFloat())
        }

    @JavascriptInterface
    fun onProgress(token: String, position: Double, duration: Double) =
        post(token) { onProgress(position, duration) }

    companion object {
        const val JS_INTERFACE_NAME = "YttShell"
    }
}

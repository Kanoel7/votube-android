package com.votube.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.votube.app.bridge.AppShellBridge
import com.votube.app.bridge.AppShellListener
import com.votube.app.bridge.VotBridgeListener
import com.votube.app.bridge.VotCookieProvider
import com.votube.app.bridge.VotHttpClient
import com.votube.app.bridge.VotJsBridge
import com.votube.app.bridge.VotResponseStore
import com.votube.app.bridge.VotScriptManager
import com.votube.app.bridge.VotStorage
import com.votube.app.bridge.WebRole
import com.votube.app.databinding.ActivityMainBinding
import com.votube.app.media.BackgroundPlaybackService
import com.votube.app.ui.MiniPlayerLayout
import com.votube.app.ui.VotSettingsBottomSheet
import com.votube.app.ui.VotSettingsHost
import com.votube.app.updater.AppReleaseInfo
import com.votube.app.updater.AppUpdater
import com.votube.app.util.YouTubeUrlParser
import java.io.File
import java.net.URL
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity(), VotSettingsHost {

    /** One of the two WebViews with everything that belongs to it. */
    private inner class WebSlot(val role: WebRole, val view: VotWebView) {
        var url: String = ""
        var playing = false
        val bridge = VotJsBridge(
            webViewProvider = { view.takeUnless { rendererGone } },
            storage = storage,
            httpClient = httpClient,
            responseStore = responseStore,
            scriptManager = scriptManager,
            listener = SlotListener(this)
        )

        fun js(code: String, onResult: ((String?) -> Unit)? = null) {
            if (!rendererGone) view.evaluateJavascript(code) { onResult?.invoke(it) }
        }
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: VotStorage
    private lateinit var scriptManager: VotScriptManager
    private lateinit var responseStore: VotResponseStore
    private lateinit var httpClient: VotHttpClient
    private lateinit var appUpdater: AppUpdater

    /** Feed, search, channels and Shorts. */
    private lateinit var browse: WebSlot
    /** The /watch page, shown full screen or as the floating mini window. */
    private lateinit var player: WebSlot
    private val slots get() = listOf(browse, player)

    private var customFullscreenView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var currentVideoTitle: String = ""
    private var votEngineActive: Boolean = false
    private var lastFailingUrl: String = YouTubeUrlParser.MOBILE_YOUTUBE_HOME
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var pendingInstallApk: File? = null

    private var playerVideoId: String? = null
    private var playerPosition = 0.0
    private var videoAspect = 0f
    private var pauseOnFirstPlay = false
    private var rendererGone = false
    private var pillHomeY: Float? = null

    private val clearClosedPlayer = Runnable { player.view.loadUrl(BLANK) }
    private val hidePoster = Runnable { fadeOutPoster() }
    private val syncPip = Runnable { updatePipParams() }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = mediaCommand(BackgroundPlaybackService.CMD_TOGGLE)
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    private val installPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            val apk = pendingInstallApk
            if (apk != null && apk.exists() && appUpdater.canRequestPackageInstalls()) {
                pendingInstallApk = null
                launchApkInstaller(apk)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.parseColor("#0F0F0F"))
        )
        super.onCreate(savedInstanceState)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }

        storage = VotStorage(this)
        scriptManager = VotScriptManager(this)
        responseStore = VotResponseStore()
        appUpdater = AppUpdater(this)

        val cookieProvider = object : VotCookieProvider {
            override fun getCookie(url: String): String? =
                runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()

            override fun setCookie(url: String, setCookieHeader: String) {
                runCatching { CookieManager.getInstance().setCookie(url, setCookieHeader) }
            }
        }
        httpClient = VotHttpClient(responseStore = responseStore, cookieProvider = cookieProvider)
        browse = WebSlot(WebRole.BROWSE, binding.webView)
        player = WebSlot(WebRole.PLAYER, binding.playerWebView)

        BackgroundPlaybackService.mediaCommandCallback = ::mediaCommand
        ContextCompat.registerReceiver(
            this, pipReceiver, IntentFilter(ACTION_PIP_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setupWindowInsets()
        slots.forEach(::setupWebView)
        binding.fullscreenContainer.keepAudioAliveInBackground = storage.backgroundAudioEnabled
        setupMiniPlayer()
        setupFloatingControls()
        setupErrorView()
        setupBackHandling()
        requestNotificationPermissionIfNeeded()

        // Preload bundled scripts on an IO thread so the first page injection is instantaneous
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                scriptManager.loadGmPolyfill()
                scriptManager.loadExtensionsScript()
                scriptManager.loadVotScript()
            }
        }

        if (savedInstanceState != null) restorePages(savedInstanceState) else openInitialPages()

        // Quietly check GitHub Releases for app updates (at most once every 6 hours)
        if (appUpdater.shouldAutoCheckNow()) {
            checkForAppUpdates(manual = false)
        }
    }

    private fun openInitialPages() {
        val url = resolveIntentUrl(intent)
        if (url != null && YouTubeUrlParser.watchVideoId(url) != null) {
            // Give the requested video the whole connection first; the feed is not visible yet anyway.
            openVideo(url, animate = false)
            binding.root.postDelayed({
                if (!isDestroyed && !rendererGone && browse.url.isEmpty()) loadBrowse(YouTubeUrlParser.MOBILE_YOUTUBE_HOME)
            }, 3500)
        } else {
            loadBrowse(url ?: YouTubeUrlParser.MOBILE_YOUTUBE_HOME)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_BROWSE_URL, browse.url)
        val id = playerVideoId ?: return
        if (binding.miniPlayer.state == MiniPlayerLayout.State.HIDDEN) return
        outState.putString(STATE_VIDEO_URL, YouTubeUrlParser.watchUrlAt(player.url, id, playerPosition.toInt()))
        outState.putBoolean(STATE_VIDEO_MINI, binding.miniPlayer.state == MiniPlayerLayout.State.MINI)
        outState.putBoolean(STATE_VIDEO_PLAYING, player.playing)
    }

    private fun restorePages(state: Bundle) {
        loadBrowse(state.getString(STATE_BROWSE_URL).orEmpty().ifBlank { YouTubeUrlParser.MOBILE_YOUTUBE_HOME })
        val video = state.getString(STATE_VIDEO_URL) ?: return
        pauseOnFirstPlay = !state.getBoolean(STATE_VIDEO_PLAYING)
        openVideo(video, animate = false)
        if (state.getBoolean(STATE_VIDEO_MINI)) binding.miniPlayer.minimize(animate = false)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && storage.backgroundAudioEnabled) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        resolveIntentUrl(intent)?.let { openPage(it) }
    }

    private fun resolveIntentUrl(intent: Intent?): String? {
        if (intent == null) return null
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                val shared = intent.getStringExtra(Intent.EXTRA_TEXT)
                YouTubeUrlParser.extractAndNormalize(shared)
            }
            Intent.ACTION_VIEW -> {
                val data = intent.dataString
                YouTubeUrlParser.normalizeToMobileUrl(data.orEmpty())
            }
            else -> null
        }
    }

    // --- Pages ---

    /** Shows any YouTube address in the WebView it belongs to. */
    private fun openPage(url: String) {
        exitFullscreenIfNeeded()
        hideErrorView()
        if (YouTubeUrlParser.watchVideoId(url) != null) {
            openVideo(url)
        } else {
            if (binding.miniPlayer.state == MiniPlayerLayout.State.EXPANDED) binding.miniPlayer.minimize()
            loadBrowse(url)
        }
    }

    private fun loadBrowse(url: String) {
        if (rendererGone) return
        browse.url = url
        browse.view.loadUrl(url)
    }

    private fun openVideo(url: String, animate: Boolean = true) {
        if (rendererGone) return
        val target = YouTubeUrlParser.normalizeToMobileUrl(url) ?: return
        val id = YouTubeUrlParser.watchVideoId(target) ?: return
        hideErrorView()
        browse.js(JS_PAUSE_ALL)
        if (id == playerVideoId && binding.miniPlayer.state != MiniPlayerLayout.State.HIDDEN) {
            binding.miniPlayer.expand(animate)
            return
        }
        binding.root.removeCallbacks(clearClosedPlayer)
        playerVideoId = id
        playerPosition = 0.0
        binding.playerBackdrop.clearTint()
        player.url = target
        player.playing = false
        binding.miniPlayer.setProgress(0f)
        binding.miniPlayer.swipeBlocked = false
        showPoster(id)
        player.view.loadUrl(target)
        binding.miniPlayer.expand(animate)
        hideSplash()
    }

    /** The watch page moved on by itself: show that page in the feed and bring the video back as a mini window. */
    private fun keepVideoWhilePageLeaves(url: String) {
        val id = playerVideoId ?: return
        val position = playerPosition
        val video = YouTubeUrlParser.watchUrlAt(player.url, id, position.toInt())
        val wasPlaying = player.playing
        playerVideoId = null
        openVideo(video, animate = false)
        playerPosition = position
        pauseOnFirstPlay = !wasPlaying
        binding.miniPlayer.minimize()
        loadBrowse(url)
    }

    private fun closePlayer() {
        playerVideoId = null
        player.playing = false
        pauseOnFirstPlay = false
        player.js(JS_PAUSE_ALL)
        binding.miniPlayer.hide()
        // Unload the page once the closing motion is over.
        binding.root.removeCallbacks(clearClosedPlayer)
        binding.root.postDelayed(clearClosedPlayer, 260)
        syncPlayback()
    }

    private fun showPoster(videoId: String) {
        binding.root.removeCallbacks(hidePoster)
        val width = binding.playerCard.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val height = width * 9 / 16
        binding.playerPosterImage.setImageDrawable(null)
        binding.playerPosterImage.updateLayoutParams { this.height = height }
        binding.playerSpinner.updateLayoutParams<FrameLayout.LayoutParams> {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (height - (48 * resources.displayMetrics.density).toInt()) / 2
        }
        binding.playerPoster.animate().cancel()
        binding.playerPoster.alpha = 1f
        binding.playerPoster.visibility = View.VISIBLE
        binding.root.postDelayed(hidePoster, 12_000)
        lifecycleScope.launch {
            val image = withContext(Dispatchers.IO) {
                runCatching {
                    URL("https://i.ytimg.com/vi/$videoId/hqdefault.jpg").openConnection().run {
                        connectTimeout = 5_000
                        readTimeout = 5_000
                        getInputStream().use(BitmapFactory::decodeStream)
                    }
                }.getOrNull()
            }
            if (image != null && playerVideoId == videoId) binding.playerPosterImage.setImageBitmap(image)
        }
    }

    private fun fadeOutPoster() {
        val poster = binding.playerPoster
        binding.root.removeCallbacks(hidePoster)
        if (poster.visibility != View.VISIBLE) return
        poster.animate().alpha(0f).setDuration(180).withEndAction { poster.visibility = View.GONE }.start()
    }

    private fun hideSplash() {
        val splash = binding.splashOverlay
        if (splash.visibility != View.VISIBLE) return
        splash.animate().alpha(0f).setDuration(220).withEndAction { splash.visibility = View.GONE }.start()
    }

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            // The picture-in-picture window has no bars. Keep the full-screen values for the way back.
            if (isInPictureInPictureMode) return@setOnApplyWindowInsetsListener insets
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            if (customFullscreenView == null) {
                topInsetPx = sysBars.top
                binding.playerBackdrop.barHeight = topInsetPx
                bottomInsetPx = maxOf(sysBars.bottom, ime.bottom)
                binding.webContainer.setPadding(sysBars.left, sysBars.top, sysBars.right, bottomInsetPx)
                binding.miniPlayer.setContentInsets(sysBars.left, sysBars.top, sysBars.right, bottomInsetPx)
            }
            insets
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView(slot: WebSlot) {
        val webView = slot.view
        webView.setBackgroundColor(Color.parseColor("#0F0F0F"))
        webView.keepAudioAliveInBackground = storage.backgroundAudioEnabled
        // Tell the system the page process matters even while hidden, so it is not the first to be killed.
        webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            setSupportMultipleWindows(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            cacheMode = WebSettings.LOAD_DEFAULT
            userAgentString = YouTubeUrlParser.buildMobileChromeUserAgent(userAgentString)
        }

        webView.addJavascriptInterface(slot.bridge, VotJsBridge.JS_INTERFACE_NAME)
        webView.addJavascriptInterface(
            AppShellBridge(slot.role, scriptManager.bridgeToken, shellListener),
            AppShellBridge.JS_INTERFACE_NAME
        )

        val documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
            runCatching {
                val origins = setOf(
                    "https://m.youtube.com",
                    "https://www.youtube.com",
                    "https://youtube.com",
                    "https://music.youtube.com"
                )
                WebViewCompat.addDocumentStartJavaScript(webView, scriptManager.loadGmPolyfill(), origins)
                WebViewCompat.addDocumentStartJavaScript(webView, scriptManager.loadShellScript(slot.role), origins)
            }.onFailure { err ->
                Log.w(TAG, "Failed to register DOCUMENT_START_SCRIPT, fallback will be used", err)
            }.isSuccess

        webView.webViewClient = VotWebViewClient(
            scriptManager = scriptManager,
            role = slot.role,
            documentStartSupported = documentStartSupported,
            callbacks = SlotNavigation(slot)
        )
        webView.webChromeClient = VotWebChromeClient(
            callbacks = object : WebChromeCallbacks {
                override fun onProgressChanged(progress: Int) {
                    if (slot === browse) showProgress(progress)
                }

                override fun onEnterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
                    enterFullscreen(view, callback)
                }

                override fun onExitFullscreen() {
                    exitFullscreenIfNeeded()
                }
            }
        )
    }

    private fun showProgress(progress: Int) {
        val bar = binding.progressBar
        if (progress in 1..99 && !isInPictureInPictureMode) {
            bar.visibility = View.VISIBLE
            bar.setProgress(progress, true)
        } else {
            bar.visibility = View.GONE
        }
    }

    private inner class SlotNavigation(private val slot: WebSlot) : WebNavigationCallbacks {
        override fun onPageStarted(url: String) {
            if (url == BLANK) return
            slot.url = url
            hideErrorView()
        }

        override fun onPageFinished(url: String) {
            if (url == BLANK) {
                if (slot === player && playerVideoId == null) slot.view.clearHistory()
                return
            }
            slot.url = url
            CookieManager.getInstance().flush()
            if (slot === browse) {
                hideSplash()
            } else {
                binding.root.removeCallbacks(hidePoster)
                binding.root.postDelayed(hidePoster, 1500)
                player.js(jsSetMini(binding.miniPlayer.state == MiniPlayerLayout.State.MINI))
            }
        }

        override fun onUrlUpdated(url: String) {
            if (url == BLANK) return
            val videoId = YouTubeUrlParser.watchVideoId(url)
            if (slot === player) {
                if (videoId != null) {
                    slot.url = url
                    if (videoId != playerVideoId && playerVideoId != null) {
                        playerVideoId = videoId
                        playerPosition = 0.0
                    }
                } else if (playerVideoId != null && YouTubeUrlParser.isYouTubeHost(url)) {
                    keepVideoWhilePageLeaves(url)
                }
                return
            }
            if (videoId != null && !YouTubeUrlParser.isMusicHost(url)) {
                openVideo(url)
                if (slot.view.canGoBack()) slot.view.goBack()
                return
            }
            slot.url = url
            if (slot.playing && !YouTubeUrlParser.isVideoPage(url)) {
                slot.playing = false
                syncPlayback()
            }
        }

        override fun onMainFrameError(description: String, failingUrl: String) {
            lastFailingUrl = failingUrl
            binding.splashOverlay.visibility = View.GONE
            binding.progressBar.visibility = View.GONE
            fadeOutPoster()
            binding.errorContainer.alpha = 0f
            binding.errorContainer.visibility = View.VISIBLE
            binding.errorContainer.animate().alpha(1f).setDuration(180).start()
            binding.tvErrorDetails.text = description.ifBlank { getString(R.string.error_network_subtitle) }
        }

        override fun onVotInjected(url: String) = markVotActive()

        override fun onOpenExternalUrl(intent: Intent) = openExternal(intent)

        override fun onRouteNavigation(url: String): Boolean {
            val isVideo = YouTubeUrlParser.watchVideoId(url) != null
            if (slot === browse) {
                if (!isVideo || YouTubeUrlParser.isMusicHost(url)) return false
                openVideo(url)
                return true
            }
            if (isVideo || !YouTubeUrlParser.shouldOpenInsideApp(url)) return false
            // Sign-in, consent and channel pages continue in the main page; the video keeps playing.
            openPage(url)
            return true
        }

        override fun onRendererGone(crashed: Boolean) = recoverFromRendererLoss()
    }

    private fun openExternal(intent: Intent) {
        runCatching { startActivity(intent) }.onFailure {
            Toast.makeText(this, R.string.error_no_browser, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Both WebViews share one page process. When Android kills it (usually to free memory) they can not be
     * reused, so the screen is rebuilt and the same video reopens at the same second.
     */
    private fun recoverFromRendererLoss() {
        if (rendererGone) return
        rendererGone = true
        val now = SystemClock.elapsedRealtime()
        rendererLosses.removeAll { now - it > 60_000 }
        rendererLosses += now
        if (rendererLosses.size > 3) {
            // Something on this very video keeps killing the page: go back to the feed instead of looping.
            playerVideoId = null
            browse.url = YouTubeUrlParser.MOBILE_YOUTUBE_HOME
        }
        exitFullscreenIfNeeded()
        Toast.makeText(this, R.string.renderer_restarted, Toast.LENGTH_SHORT).show()
        binding.root.post { if (!isFinishing && !isDestroyed) recreate() }
    }

    // --- Mini player ---

    private fun setupMiniPlayer() {
        val mini = binding.miniPlayer
        storage.miniPlayerPlacement?.let { mini.setPlacement(it[0], it[1], it[2]) }
        mini.listener = object : MiniPlayerLayout.Listener {
            override fun onPlayerStateChanged(state: MiniPlayerLayout.State) {
                player.js(jsSetMini(state == MiniPlayerLayout.State.MINI))
                if (state == MiniPlayerLayout.State.EXPANDED) binding.root.postDelayed({ tintStatusBar() }, 420)
                updateKeepScreenAwake()
                binding.root.postDelayed({ if (!isDestroyed) movePillAwayFromMini() }, 320)
                schedulePipSync()
            }

            override fun onMiniPlayPause() = player.bridge.dispatchMediaCommand(BackgroundPlaybackService.CMD_TOGGLE)

            override fun onMiniClosed() = closePlayer()

            override fun onMiniPlaced(xFraction: Float, yFraction: Float, widthFraction: Float) {
                storage.miniPlayerPlacement = floatArrayOf(xFraction, yFraction, widthFraction)
                binding.root.postDelayed({ if (!isDestroyed) movePillAwayFromMini() }, 330)
                schedulePipSync()
            }
        }
    }

    /** The settings pill steps aside when the mini window lands on it, and returns afterwards. */
    private fun movePillAwayFromMini() {
        val pill = binding.btnVotSettingsPill
        if (pill.height == 0) return
        val home = pillHomeY ?: pill.y
        var target = home
        if (binding.miniPlayer.state == MiniPlayerLayout.State.MINI) {
            val gap = 8 * resources.displayMetrics.density
            val v = binding.miniPlayer.videoBounds()
            val overlaps = pill.x < v.right + gap && pill.x + pill.width > v.left - gap &&
                home < v.bottom + gap && home + pill.height > v.top - gap
            if (overlaps) {
                val above = v.top - gap - pill.height
                target = if (above > topInsetPx + gap) above else v.bottom + gap
            }
        }
        pillHomeY = if (target == home) null else home
        if (abs(pill.y - target) > 1f) {
            pill.animate().y(target).setDuration(220).setInterpolator(PathInterpolator(0.2f, 0f, 0f, 1f)).start()
        }
    }

    private fun tintStatusBar() {
        if (topInsetPx == 0 || rendererGone || playerVideoId == null || !hasWindowFocus() ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) || isInPictureInPictureMode ||
            customFullscreenView != null || binding.miniPlayer.state != MiniPlayerLayout.State.EXPANDED
        ) return
        val bounds = binding.miniPlayer.videoBounds()
        if (bounds.top != topInsetPx || bounds.isEmpty) return
        binding.playerBackdrop.sample(window, bounds)
    }

    private val shellListener = object : AppShellListener {
        override fun onOpenVideo(url: String) = openVideo(url)

        override fun onBrowse(url: String) {
            if (YouTubeUrlParser.shouldOpenInsideApp(url)) openPage(url)
        }

        override fun onOpenExternal(url: String) {
            val uri = Uri.parse(url)
            if (uri.scheme == "https" || uri.scheme == "http") {
                if (YouTubeUrlParser.isYouTubeHost(url)) openPage(YouTubeUrlParser.normalizeToMobileUrl(url) ?: url)
                else openExternal(Intent(Intent.ACTION_VIEW, uri))
            }
        }

        override fun onMinimize() {
            exitFullscreenIfNeeded()
            if (binding.miniPlayer.state == MiniPlayerLayout.State.EXPANDED) binding.miniPlayer.minimize()
        }

        override fun onOverlayChanged(role: WebRole, open: Boolean) {
            if (role == WebRole.PLAYER) binding.miniPlayer.swipeBlocked = open
        }

        override fun onVideoRect(left: Float, top: Float, width: Float, height: Float, videoAspect: Float) {
            if (videoAspect > 0f) this@MainActivity.videoAspect = videoAspect
            binding.miniPlayer.setVideoRect(left, top, width, height)
            schedulePipSync()
        }

        override fun onProgress(positionSec: Double, durationSec: Double) {
            playerPosition = positionSec
            tintStatusBar()
            binding.miniPlayer.setProgress((positionSec / durationSec).toFloat())
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingControls() {
        val pill = binding.btnVotSettingsPill
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var isDragging = false

        fun press(v: View, pressed: Boolean) {
            val scale = if (pressed) 0.93f else 1f
            v.animate().scaleX(scale).scaleY(scale).setDuration(if (pressed) 90 else 160).start()
        }

        pill.setOnTouchListener { v, event ->
            val parent = binding.root
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = v.x
                    startY = v.y
                    isDragging = false
                    press(v, true)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!isDragging && (abs(dx) > 14f || abs(dy) > 14f)) {
                        isDragging = true
                    }
                    if (isDragging) {
                        val minY = (topInsetPx + 24).toFloat()
                        val maxY = (parent.height - v.height - bottomInsetPx - 24).toFloat().coerceAtLeast(minY)
                        val minX = 12f
                        val maxX = (parent.width - v.width - 12).toFloat().coerceAtLeast(minX)
                        v.x = (startX + dx).coerceIn(minX, maxX)
                        v.y = (startY + dy).coerceIn(minY, maxY)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    press(v, false)
                    if (isDragging) {
                        pillHomeY = null
                        val snapRight = (v.x + v.width / 2f) >= (parent.width / 2f)
                        val targetX = if (snapRight) {
                            (parent.width - v.width - 16).toFloat()
                        } else {
                            16f
                        }
                        v.animate().x(targetX).setDuration(180).start()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        openSettingsSheet()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun openSettingsSheet() {
        val fragments = supportFragmentManager
        if (fragments.isStateSaved || fragments.findFragmentByTag(VotSettingsBottomSheet.TAG) != null) return
        VotSettingsBottomSheet().show(fragments, VotSettingsBottomSheet.TAG)
    }

    private fun setupErrorView() {
        binding.btnRetry.setOnClickListener {
            hideErrorView()
            val url = lastFailingUrl.ifBlank { YouTubeUrlParser.MOBILE_YOUTUBE_HOME }
            if (YouTubeUrlParser.watchVideoId(url) != null) {
                playerVideoId = null
                openVideo(url)
            } else {
                loadBrowse(url)
            }
        }
    }

    private fun hideErrorView() {
        if (binding.errorContainer.visibility != View.GONE) {
            binding.errorContainer.animate().cancel()
            binding.errorContainer.visibility = View.GONE
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                val expanded = binding.miniPlayer.state == MiniPlayerLayout.State.EXPANDED
                when {
                    customFullscreenView != null -> exitFullscreenIfNeeded()
                    expanded -> closeOnPage(player) { binding.miniPlayer.minimize() }
                    else -> closeOnPage(browse) {
                        if (browse.view.canGoBack()) browse.view.goBack() else leaveApp()
                    }
                }
            }

            private fun leaveApp() {
                if (pipTarget() != null && enterPip()) return
                if (isPlaying && storage.backgroundAudioEnabled) {
                    moveTaskToBack(true)
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
                isEnabled = true
            }
        })
    }

    /** Lets the page close its own sheet or panel first; [otherwise] runs when there was none. */
    private fun closeOnPage(slot: WebSlot, otherwise: () -> Unit) {
        var answered = false
        fun answer(handled: Boolean) {
            if (answered || isDestroyed) return
            answered = true
            if (!handled) otherwise()
        }
        slot.js("Boolean(window.__yttShell && __yttShell.back())") { answer(it == "true") }
        // A frozen page must not swallow Back.
        binding.root.postDelayed({ answer(false) }, 500)
    }

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customFullscreenView != null) {
            callback.onCustomViewHidden()
            return
        }
        customFullscreenView = view
        customViewCallback = callback

        val container = binding.fullscreenContainer
        container.removeAllViews()
        container.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        container.alpha = 0f
        container.visibility = View.VISIBLE
        container.animate().alpha(1f).setDuration(160).start()
        binding.btnVotSettingsPill.visibility = View.GONE

        requestedOrientation = if (videoAspect in 0.01f..0.99f) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        setImmersiveMode(true)
        schedulePipSync()
    }

    private fun exitFullscreenIfNeeded() {
        val view = customFullscreenView ?: return
        binding.fullscreenContainer.animate().cancel()
        binding.fullscreenContainer.removeView(view)
        binding.fullscreenContainer.visibility = View.GONE
        if (!isInPictureInPictureMode) {
            binding.btnVotSettingsPill.visibility = View.VISIBLE
        }

        customFullscreenView = null
        runCatching { customViewCallback?.onCustomViewHidden() }
        customViewCallback = null

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setImmersiveMode(false)
        ViewCompat.requestApplyInsets(binding.root)
        schedulePipSync()
    }

    private fun setImmersiveMode(enabled: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (enabled) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun updateKeepScreenAwake() {
        if (storage.keepScreenAwakeInVideo && isPlaying) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    // --- Playback ---

    private val isPlaying get() = player.playing || browse.playing

    private fun mediaCommand(command: String) {
        val slot = if (binding.miniPlayer.state != MiniPlayerLayout.State.HIDDEN) player else browse
        slot.bridge.dispatchMediaCommand(command)
    }

    private fun onPlayback(slot: WebSlot, playing: Boolean, title: String) {
        // Muted previews in the feed are not playback; only Shorts count there.
        val counts = if (slot === player) playerVideoId != null else YouTubeUrlParser.isVideoPage(slot.url)
        slot.playing = playing && counts
        if (slot.playing) {
            if (title.isNotBlank()) currentVideoTitle = title
            val other = if (slot === player) browse else player
            if (other.playing) other.js(JS_PAUSE_ALL)
            if (slot === player) {
                fadeOutPoster()
                if (pauseOnFirstPlay) {
                    pauseOnFirstPlay = false
                    player.js(JS_PAUSE_ALL)
                }
            }
        }
        syncPlayback()
    }

    private fun syncPlayback() {
        val hasVideo = playerVideoId != null || YouTubeUrlParser.isVideoPage(browse.url)
        when {
            isPlaying && storage.backgroundAudioEnabled ->
                BackgroundPlaybackService.startOrUpdate(this, currentVideoTitle, true)
            hasVideo && storage.backgroundAudioEnabled -> BackgroundPlaybackService.markPaused(currentVideoTitle)
            else -> BackgroundPlaybackService.stop()
        }
        binding.miniPlayer.setPlaying(player.playing)
        updateKeepScreenAwake()
        updatePipParams()
    }

    // --- Picture-in-picture ---

    private enum class PipTarget { FULLSCREEN, PLAYER, SHORTS }

    private fun pipTarget(): PipTarget? = when {
        !storage.pipEnabled || !isPlaying || rendererGone -> null
        !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) -> null
        customFullscreenView != null -> PipTarget.FULLSCREEN
        player.playing -> PipTarget.PLAYER
        else -> PipTarget.SHORTS
    }

    private fun schedulePipSync() {
        binding.root.removeCallbacks(syncPip)
        binding.root.postDelayed(syncPip, 360)
    }

    private fun pipParams(target: PipTarget?): PictureInPictureParams {
        val aspect = when (target) {
            PipTarget.PLAYER -> binding.miniPlayer.videoAspect
            PipTarget.SHORTS -> 9f / 16f
            else -> videoAspect.takeIf { it > 0f } ?: (16f / 9f)
        }.coerceIn(0.42f, 2.38f)
        val icon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val label = getString(if (isPlaying) R.string.mini_pause else R.string.mini_play)
        val toggle = PendingIntent.getBroadcast(
            this, 10, Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return PictureInPictureParams.Builder()
            .setAspectRatio(Rational((aspect * 1000).toInt(), 1000))
            .setActions(listOf(RemoteAction(Icon.createWithResource(this, icon), label, label, toggle)))
            .apply {
                if (!isInPictureInPictureMode && target == PipTarget.PLAYER) {
                    setSourceRectHint(binding.miniPlayer.videoBounds())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    setAutoEnterEnabled(target != null)
                    setSeamlessResizeEnabled(true)
                }
            }
            .build()
    }

    private fun updatePipParams() {
        if (isDestroyed || rendererGone) return
        runCatching { setPictureInPictureParams(pipParams(pipTarget())) }
    }

    private fun enterPip(): Boolean {
        val target = pipTarget() ?: return false
        return runCatching { enterPictureInPictureMode(pipParams(target)) }.getOrDefault(false)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Locking the phone keeps plain background audio. Android 12+ enters by itself (setAutoEnterEnabled).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && isScreenInteractive() && !isInPictureInPictureMode) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        binding.miniPlayer.pip = isInPictureInPictureMode
        // A paused mini window must not cover the Shorts video that is actually playing.
        binding.miniPlayer.visibility =
            if (isInPictureInPictureMode && browse.playing && !player.playing) View.INVISIBLE else View.VISIBLE
        binding.webContainer.contentAspect = 9f / 16f
        binding.webContainer.pip = isInPictureInPictureMode
        binding.fullscreenContainer.contentAspect = videoAspect
        binding.fullscreenContainer.pip = isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            binding.btnVotSettingsPill.visibility = View.GONE
            binding.progressBar.visibility = View.GONE
            (supportFragmentManager.findFragmentByTag(VotSettingsBottomSheet.TAG) as? VotSettingsBottomSheet)
                ?.dismissAllowingStateLoss()
            return
        }
        if (customFullscreenView == null) binding.btnVotSettingsPill.visibility = View.VISIBLE
        ViewCompat.requestApplyInsets(binding.root)
        if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // The window was closed with its X rather than expanded back into the app.
            slots.forEach { it.js(JS_PAUSE_ALL) }
            BackgroundPlaybackService.stop()
        }
    }

    override fun onResume() {
        super.onResume()
        if (rendererGone) return
        slots.forEach {
            it.view.onResume()
            it.view.resumeTimers()
        }
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        // The pages stay active on purpose: WebView.onPause() would stop background audio.
    }

    override fun onDestroy() {
        unregisterReceiver(pipReceiver)
        binding.root.removeCallbacks(clearClosedPlayer)
        binding.root.removeCallbacks(hidePoster)
        binding.root.removeCallbacks(syncPip)
        BackgroundPlaybackService.mediaCommandCallback = null
        // During recovery the service stays: Android would not let us start a new one from the background.
        if (!rendererGone) BackgroundPlaybackService.stop()
        exitFullscreenIfNeeded()
        slots.forEach { slot ->
            slot.bridge.destroy()
            slot.view.apply {
                runCatching {
                    (parent as? ViewGroup)?.removeView(this)
                    removeJavascriptInterface(VotJsBridge.JS_INTERFACE_NAME)
                    removeJavascriptInterface(AppShellBridge.JS_INTERFACE_NAME)
                    destroy()
                }
            }
        }
        super.onDestroy()
    }

    // --- App In-App Auto-Updater (GitHub Releases) ---

    private fun checkForAppUpdates(manual: Boolean) {
        if (manual) {
            Toast.makeText(this, "Проверяю обновления VOTube...", Toast.LENGTH_SHORT).show()
        }
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                appUpdater.checkForUpdate(
                    currentVersion = BuildConfig.VERSION_NAME,
                    ignoreSkipped = manual
                )
            }
            if (isFinishing || isDestroyed) return@launch

            result.onSuccess { release ->
                if (release != null) {
                    showUpdateAvailableDialog(release)
                } else if (manual) {
                    Toast.makeText(
                        this@MainActivity,
                        "У вас установлена последняя версия (v${BuildConfig.VERSION_NAME})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }.onFailure { err ->
                Log.w(TAG, "App update check failed", err)
                if (manual) {
                    Toast.makeText(
                        this@MainActivity,
                        "Не удалось проверить обновления: ${err.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: AppReleaseInfo) {
        val message = buildString {
            append("Доступна версия v${release.versionName} (сейчас v${BuildConfig.VERSION_NAME}).\n\n")
            append(release.releaseNotes.take(900))
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Обновление VOTube")
            .setMessage(message)
            .setPositiveButton("Обновить") { _, _ ->
                startApkUpdateDownload(release)
            }
            .setNeutralButton("Пропустить") { _, _ ->
                appUpdater.markVersionSkipped(release.versionName)
            }
            .setNegativeButton("Позже", null)
            .show()
    }

    private fun startApkUpdateDownload(release: AppReleaseInfo) {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 36, 60, 24)
        }
        val statusText = TextView(this).apply {
            text = "Загрузка VOTube v${release.versionName}... 0%"
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.yt_text_primary))
            textSize = 14f
        }
        val progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 24 }
        }
        container.addView(statusText)
        container.addView(progressBar)

        val dialog: AlertDialog = MaterialAlertDialogBuilder(this)
            .setTitle("Скачивание обновления")
            .setView(container)
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            val downloadResult = withContext(Dispatchers.IO) {
                appUpdater.downloadApk(release) { pct, downloaded, total ->
                    runOnUiThread {
                        progressBar.progress = pct
                        val mbDone = String.format("%.1f", downloaded / (1024.0 * 1024.0))
                        val mbTotal = if (total > 0) String.format(" / %.1f МБ", total / (1024.0 * 1024.0)) else ""
                        statusText.text = "Загрузка VOTube v${release.versionName}... $pct% ($mbDone$mbTotal)"
                    }
                }
            }
            dialog.dismiss()
            if (isFinishing || isDestroyed) return@launch

            downloadResult.onSuccess { apkFile ->
                if (!appUpdater.canRequestPackageInstalls()) {
                    pendingInstallApk = apkFile
                    MaterialAlertDialogBuilder(this@MainActivity)
                        .setTitle("Разрешить установку")
                        .setMessage("Разрешите VOTube установку обновлений, после чего обновление запустится автоматически.")
                        .setPositiveButton("Открыть настройки") { _, _ ->
                            installPermissionLauncher.launch(appUpdater.buildInstallPermissionIntent())
                        }
                        .setNegativeButton("Отмена", null)
                        .show()
                } else {
                    launchApkInstaller(apkFile)
                }
            }.onFailure { err ->
                Toast.makeText(
                    this@MainActivity,
                    "Ошибка загрузки обновления: ${err.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun launchApkInstaller(apkFile: File) {
        runCatching {
            startActivity(appUpdater.buildInstallApkIntent(apkFile))
        }.onFailure { err ->
            Toast.makeText(
                this,
                "Не удалось открыть установщик: ${err.message}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // --- VOT bridge ---

    private fun markVotActive() {
        votEngineActive = true
        binding.votActiveIndicator.setBackgroundResource(R.drawable.bg_status_dot_active)
    }

    private inner class SlotListener(private val slot: WebSlot) : VotBridgeListener {
        override fun onBridgeReady(url: String) {
            Log.i(TAG, "GM bridge ready on $url")
        }

        override fun onVotNotification(title: String, text: String) {
            val msg = text.ifBlank { title }
            if (msg.isNotBlank()) Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
        }

        override fun onXhrActivity(totalCount: Int, lastHost: String, status: Int) = markVotActive()

        override fun onPlaybackStateChanged(isPlaying: Boolean, title: String) {
            if (!isDestroyed && !rendererGone) onPlayback(slot, isPlaying, title)
        }
    }

    // --- VotSettingsHost ---

    /** The page the user is looking at. */
    private val frontSlot
        get() = if (binding.miniPlayer.state == MiniPlayerLayout.State.EXPANDED) player else browse

    override fun getVotStorage(): VotStorage = storage

    override fun getVotVersion(): String = scriptManager.getVersion()

    override fun isVotCustomOverride(): Boolean = scriptManager.getScriptInfo().isCustomOverride

    override fun isVotEngineActive(): Boolean = votEngineActive

    override fun getXhrRequestCount(): Int = slots.sumOf { it.bridge.getXhrCount() }

    override fun onVotSettingUpdated(key: String, oldRaw: String?, newRaw: String) {
        slots.forEach { it.bridge.pushNativeStorageChange(key, oldRaw, newRaw) }
    }

    override fun onBackgroundAudioToggled(enabled: Boolean) {
        slots.forEach { it.view.keepAudioAliveInBackground = enabled }
        binding.fullscreenContainer.keepAudioAliveInBackground = enabled
        if (enabled) requestNotificationPermissionIfNeeded()
        syncPlayback()
    }

    override fun onPipToggled() = updatePipParams()

    override fun onNavigateHome() = openPage(YouTubeUrlParser.MOBILE_YOUTUBE_HOME)

    override fun onNavigateBack() = onBackPressedDispatcher.onBackPressed()

    override fun onReloadPage() {
        hideErrorView()
        votEngineActive = false
        if (!rendererGone) frontSlot.view.reload()
    }

    override fun onShareCurrentPage() {
        val urlToShare = playerVideoId?.takeIf { frontSlot === player }?.let { "https://youtu.be/$it" }
            ?: browse.url
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, urlToShare)
        }
        openExternal(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
    }

    override fun onCheckAppUpdateManual() {
        checkForAppUpdates(manual = true)
    }

    override fun onUpdateVotEngine(onResult: (Result<String>) -> Unit) {
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                scriptManager.updateFromOfficialGitHub().map { it.version }
            }
            onResult(result)
        }
    }

    override fun onResetVotEngine(): String {
        return scriptManager.resetToBundled().version
    }

    companion object {
        private const val TAG = "VOTubeMain"
        private const val BLANK = "about:blank"
        private const val ACTION_PIP_TOGGLE = "com.votube.app.PIP_TOGGLE"
        private const val STATE_BROWSE_URL = "browse_url"
        private const val STATE_VIDEO_URL = "video_url"
        private const val STATE_VIDEO_MINI = "video_mini"
        private const val STATE_VIDEO_PLAYING = "video_playing"
        private const val JS_PAUSE_ALL = "window.__yttShell && __yttShell.pauseAll()"

        private fun jsSetMini(mini: Boolean) = "window.__yttShell && __yttShell.setMini($mini)"

        /** Times of recent page-process deaths; survives the activity being rebuilt. */
        private val rendererLosses = mutableListOf<Long>()
    }
}

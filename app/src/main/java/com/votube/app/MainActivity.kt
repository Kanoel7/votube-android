package com.votube.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.util.Rational
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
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
import androidx.lifecycle.lifecycleScope
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.votube.app.bridge.VotBridgeListener
import com.votube.app.bridge.VotCookieProvider
import com.votube.app.bridge.VotHttpClient
import com.votube.app.bridge.VotJsBridge
import com.votube.app.bridge.VotResponseStore
import com.votube.app.bridge.VotScriptManager
import com.votube.app.bridge.VotStorage
import com.votube.app.databinding.ActivityMainBinding
import com.votube.app.media.BackgroundPlaybackService
import com.votube.app.ui.VotSettingsBottomSheet
import com.votube.app.ui.VotSettingsHost
import com.votube.app.updater.AppReleaseInfo
import com.votube.app.updater.AppUpdater
import com.votube.app.util.YouTubeUrlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

class MainActivity : AppCompatActivity(), VotBridgeListener, VotSettingsHost {

    private lateinit var binding: ActivityMainBinding
    private lateinit var storage: VotStorage
    private lateinit var scriptManager: VotScriptManager
    private lateinit var responseStore: VotResponseStore
    private lateinit var httpClient: VotHttpClient
    private lateinit var jsBridge: VotJsBridge
    private lateinit var webViewClient: VotWebViewClient
    private lateinit var appUpdater: AppUpdater

    private var customFullscreenView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var currentUrl: String = YouTubeUrlParser.MOBILE_YOUTUBE_HOME
    private var currentVideoTitle: String = "VOTube"
    private var isVideoPlaying: Boolean = false
    private var votEngineActive: Boolean = false
    private var lastFailingUrl: String = YouTubeUrlParser.MOBILE_YOUTUBE_HOME
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var pendingInstallApk: File? = null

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
            statusBarStyle = SystemBarStyle.dark(Color.parseColor("#0F0F0F")),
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
        jsBridge = VotJsBridge(
            webViewProvider = { if (::binding.isInitialized) binding.webView else null },
            storage = storage,
            httpClient = httpClient,
            responseStore = responseStore,
            scriptManager = scriptManager,
            listener = this
        )

        BackgroundPlaybackService.mediaCommandCallback = { command ->
            jsBridge.dispatchMediaCommand(command)
        }

        setupWindowInsets()
        setupWebView()
        setupFloatingControls()
        setupErrorView()
        setupBackHandling()
        requestNotificationPermissionIfNeeded()

        // Preload bundled VOT and extension scripts on IO thread so first page injection is instantaneous
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                scriptManager.loadGmPolyfill()
                scriptManager.loadExtensionsScript()
                scriptManager.loadVotScript()
            }
        }

        val initialUrl = resolveIntentUrl(intent) ?: YouTubeUrlParser.MOBILE_YOUTUBE_HOME
        currentUrl = initialUrl
        binding.webView.loadUrl(initialUrl)

        // Quietly check GitHub Releases for app updates (at most once every 6 hours)
        if (appUpdater.shouldAutoCheckNow()) {
            checkForAppUpdates(manual = false)
        }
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
        resolveIntentUrl(intent)?.let { targetUrl ->
            exitFullscreenIfNeeded()
            hideErrorView()
            currentUrl = targetUrl
            binding.webView.loadUrl(targetUrl)
        }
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

    private fun setupWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            topInsetPx = sysBars.top
            bottomInsetPx = maxOf(sysBars.bottom, ime.bottom)

            if (customFullscreenView == null) {
                binding.webContainer.setPadding(sysBars.left, sysBars.top, sysBars.right, bottomInsetPx)
            } else {
                binding.webContainer.setPadding(0, 0, 0, 0)
            }
            insets
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val webView = binding.webView
        webView.setBackgroundColor(Color.parseColor("#0F0F0F"))
        webView.keepAudioAliveInBackground = storage.backgroundAudioEnabled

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

        webView.addJavascriptInterface(jsBridge, VotJsBridge.JS_INTERFACE_NAME)

        val documentStartSupported = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (documentStartSupported) {
            runCatching {
                val polyfill = scriptManager.loadGmPolyfill()
                WebViewCompat.addDocumentStartJavaScript(
                    webView,
                    polyfill,
                    setOf(
                        "https://m.youtube.com",
                        "https://www.youtube.com",
                        "https://youtube.com",
                        "https://music.youtube.com"
                    )
                )
                Log.i(TAG, "Registered GM bridge via DOCUMENT_START_SCRIPT")
            }.onFailure { err ->
                Log.w(TAG, "Failed to register DOCUMENT_START_SCRIPT, fallback will be used", err)
            }
        }

        webViewClient = VotWebViewClient(
            scriptManager = scriptManager,
            documentStartSupported = documentStartSupported,
            callbacks = object : WebNavigationCallbacks {
                override fun onPageStarted(url: String) {
                    currentUrl = url
                    hideErrorView()
                    binding.progressBar.visibility = View.VISIBLE
                    updateKeepScreenAwake(url)
                }

                override fun onPageFinished(url: String) {
                    currentUrl = url
                    binding.progressBar.visibility = View.GONE
                    binding.splashOverlay.animate()
                        .alpha(0f)
                        .setDuration(220)
                        .withEndAction { binding.splashOverlay.visibility = View.GONE }
                        .start()
                    CookieManager.getInstance().flush()
                    updateKeepScreenAwake(url)
                }

                override fun onUrlUpdated(url: String) {
                    currentUrl = url
                    updateKeepScreenAwake(url)
                    if (!YouTubeUrlParser.isVideoPage(url)) {
                        isVideoPlaying = false
                        BackgroundPlaybackService.stop(this@MainActivity)
                    }
                }

                override fun onMainFrameError(description: String, failingUrl: String) {
                    lastFailingUrl = failingUrl
                    binding.splashOverlay.visibility = View.GONE
                    binding.progressBar.visibility = View.GONE
                    binding.errorContainer.visibility = View.VISIBLE
                    binding.tvErrorDetails.text = description.ifBlank { getString(R.string.error_network_subtitle) }
                }

                override fun onVotInjected(url: String) {
                    votEngineActive = true
                    binding.votActiveIndicator.setBackgroundResource(R.drawable.bg_status_dot_active)
                }

                override fun onOpenExternalUrl(intent: Intent) {
                    runCatching { startActivity(intent) }
                        .onFailure {
                            Toast.makeText(this@MainActivity, R.string.error_no_browser, Toast.LENGTH_SHORT).show()
                        }
                }
            }
        )

        webView.webViewClient = webViewClient
        webView.webChromeClient = VotWebChromeClient(
            callbacks = object : WebChromeCallbacks {
                override fun onProgressChanged(progress: Int) {
                    if (progress in 1..99) {
                        binding.progressBar.visibility = View.VISIBLE
                        binding.progressBar.progress = progress
                    } else {
                        binding.progressBar.visibility = View.GONE
                    }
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

    @SuppressLint("ClickableViewAccessibility")
    private fun setupFloatingControls() {
        val pill = binding.btnVotSettingsPill
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0f
        var startY = 0f
        var isDragging = false

        pill.setOnTouchListener { v, event ->
            val parent = binding.root
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = v.x
                    startY = v.y
                    isDragging = false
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
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) {
                        openSettingsSheet()
                    } else {
                        val snapRight = (v.x + v.width / 2f) >= (parent.width / 2f)
                        val targetX = if (snapRight) {
                            (parent.width - v.width - 16).toFloat()
                        } else {
                            16f
                        }
                        v.animate().x(targetX).setDuration(180).start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun openSettingsSheet() {
        if (supportFragmentManager.findFragmentByTag(VotSettingsBottomSheet.TAG) != null) return
        VotSettingsBottomSheet().show(supportFragmentManager, VotSettingsBottomSheet.TAG)
    }

    private fun setupErrorView() {
        binding.btnRetry.setOnClickListener {
            hideErrorView()
            binding.webView.loadUrl(lastFailingUrl.ifBlank { YouTubeUrlParser.MOBILE_YOUTUBE_HOME })
        }
    }

    private fun hideErrorView() {
        if (binding.errorContainer.visibility != View.GONE) {
            binding.errorContainer.visibility = View.GONE
        }
    }

    private fun setupBackHandling() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customFullscreenView != null) {
                    exitFullscreenIfNeeded()
                } else if (binding.webView.canGoBack()) {
                    binding.webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    private fun enterFullscreen(view: View, callback: WebChromeClient.CustomViewCallback) {
        if (customFullscreenView != null) {
            callback.onCustomViewHidden()
            return
        }
        customFullscreenView = view
        customViewCallback = callback

        binding.fullscreenContainer.removeAllViews()
        binding.fullscreenContainer.addView(
            view,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        binding.fullscreenContainer.visibility = View.VISIBLE
        binding.webContainer.visibility = View.INVISIBLE
        binding.btnVotSettingsPill.visibility = View.GONE

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        setImmersiveMode(true)
    }

    private fun exitFullscreenIfNeeded() {
        val view = customFullscreenView ?: return
        binding.fullscreenContainer.removeView(view)
        binding.fullscreenContainer.visibility = View.GONE
        binding.webContainer.visibility = View.VISIBLE
        if (!isInPictureInPictureMode) {
            binding.btnVotSettingsPill.visibility = View.VISIBLE
        }

        customFullscreenView = null
        runCatching { customViewCallback?.onCustomViewHidden() }
        customViewCallback = null

        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setImmersiveMode(false)
        ViewCompat.requestApplyInsets(binding.root)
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

    private fun updateKeepScreenAwake(url: String) {
        val keepAwake = storage.keepScreenAwakeInVideo && YouTubeUrlParser.isVideoPage(url)
        if (keepAwake) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private fun isScreenInteractive(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // YouTube's player pauses itself below its minimum size, which a phone PiP window is.
        // Leave playing videos to background audio when the user has it enabled.
        if (storage.backgroundAudioEnabled && isVideoPlaying) return
        // Only enter PiP when user leaves to Home while screen is still on;
        // when locking the phone, keep pure background audio running instead.
        if (storage.pipEnabled &&
            isScreenInteractive() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            YouTubeUrlParser.isVideoPage(currentUrl) &&
            !isInPictureInPictureMode
        ) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            runCatching { enterPictureInPictureMode(params) }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.btnVotSettingsPill.visibility = View.GONE
            binding.progressBar.visibility = View.GONE
        } else if (customFullscreenView == null) {
            binding.btnVotSettingsPill.visibility = View.VISIBLE
        }
    }

    override fun onResume() {
        super.onResume()
        binding.webView.onResume()
        binding.webView.resumeTimers()
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
        if (storage.backgroundAudioEnabled && (isVideoPlaying || YouTubeUrlParser.isVideoPage(currentUrl))) {
            // Keep WebView & WebAudio active when screen turns off or app goes to background
            binding.webView.onResume()
            binding.webView.resumeTimers()
            if (isVideoPlaying) {
                BackgroundPlaybackService.startOrUpdate(this, currentVideoTitle, true)
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (storage.backgroundAudioEnabled && isVideoPlaying) {
            BackgroundPlaybackService.startOrUpdate(this, currentVideoTitle, true)
        }
    }

    override fun onDestroy() {
        BackgroundPlaybackService.mediaCommandCallback = null
        BackgroundPlaybackService.stop(this)
        exitFullscreenIfNeeded()
        jsBridge.destroy()
        binding.webView.apply {
            stopLoading()
            removeJavascriptInterface(VotJsBridge.JS_INTERFACE_NAME)
            destroy()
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

    // --- VotBridgeListener ---

    override fun onBridgeReady(url: String) {
        Log.i(TAG, "GM bridge ready on $url")
    }

    override fun onVotNotification(title: String, text: String) {
        val msg = if (text.isNotBlank()) text else title
        if (msg.isNotBlank()) {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onXhrActivity(totalCount: Int, lastHost: String, status: Int) {
        votEngineActive = true
        binding.votActiveIndicator.setBackgroundResource(R.drawable.bg_status_dot_active)
    }

    override fun onPlaybackStateChanged(isPlaying: Boolean, title: String) {
        isVideoPlaying = isPlaying
        if (title.isNotBlank()) {
            currentVideoTitle = title
        }
        if (storage.backgroundAudioEnabled && isPlaying) {
            BackgroundPlaybackService.startOrUpdate(this, currentVideoTitle, true)
        } else if (!isPlaying) {
            BackgroundPlaybackService.stop(this)
        }
    }

    // --- VotSettingsHost ---

    override fun getVotStorage(): VotStorage = storage

    override fun getVotVersion(): String = scriptManager.getVersion()

    override fun isVotCustomOverride(): Boolean = scriptManager.getScriptInfo().isCustomOverride

    override fun isVotEngineActive(): Boolean = votEngineActive

    override fun getXhrRequestCount(): Int = jsBridge.getXhrCount()

    override fun onVotSettingUpdated(key: String, oldRaw: String?, newRaw: String) {
        jsBridge.pushNativeStorageChange(key, oldRaw, newRaw)
    }

    override fun onBackgroundAudioToggled(enabled: Boolean) {
        binding.webView.keepAudioAliveInBackground = enabled
        if (enabled) {
            requestNotificationPermissionIfNeeded()
            if (isVideoPlaying) {
                BackgroundPlaybackService.startOrUpdate(this, currentVideoTitle, true)
            }
        } else {
            BackgroundPlaybackService.stop(this)
        }
    }

    override fun onNavigateHome() {
        hideErrorView()
        binding.webView.loadUrl(YouTubeUrlParser.MOBILE_YOUTUBE_HOME)
    }

    override fun onNavigateBack() {
        if (binding.webView.canGoBack()) {
            binding.webView.goBack()
        }
    }

    override fun onReloadPage() {
        hideErrorView()
        votEngineActive = false
        binding.webView.reload()
    }

    override fun onShareCurrentPage() {
        val urlToShare = binding.webView.url ?: currentUrl
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, urlToShare)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.share_chooser_title)))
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
    }
}

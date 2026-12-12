
package com.mktools

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Html
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.SlowScriptResponse
import org.mozilla.geckoview.WebRequestError
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

class MainActivity : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var startButton: Button
    private lateinit var routeSelector: TextView
    private lateinit var routeMenu: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var palette: ThemePalette
    private val mainHandler = Handler(Looper.getMainLooper())
    private var isDarkTheme = false
    private var themeChangeRunnable: Runnable? = null

    private var selectedRoute = 0
    private var isRouteMenuExpanded = false
    private var gameView: GeckoView? = null
    private var gameSession: GeckoSession? = null
    private var gameFrame: FrameLayout? = null
    private var gameLoadingView: View? = null
    private var gameLoadingTitle: TextView? = null
    private var gameLoadingProgress: ProgressBar? = null
    private var gameLoadingStatus: TextView? = null
    private var gameLoadingPercentage: TextView? = null
    private var endGameButton: Button? = null
    private var diagnosticLogText: TextView? = null
    private var diagnosticLogScrollView: ScrollView? = null
    private var diagnosticLogCount: TextView? = null
    private val diagnosticLines = ArrayDeque<String>()
    private val pressedVirtualKeys = mutableMapOf<Int, Long>()
    private val virtualKeyRepeatTasks = mutableMapOf<Int, Runnable>()
    private var drawerView: View? = null
    private var drawerScrim: View? = null
    private var hangPromptView: View? = null
    private var pendingSlowScriptResponse: GeckoResult<SlowScriptResponse>? = null
    private var gameLoadTimeout: Runnable? = null
    private var gamePageUrl: String? = null
    private var lastLoggedProgressBucket = -1
    private var hasStartedGameNavigation = false
    private var hasStartedTargetPageLoad = false
    private var isDiagnosticsVisible = false
    private var isSettingsVisible = false
    private var isAnnouncementVisible = false
    private var isAgreementVisible = false
    private var announcementHtml: String? = null
    private var announcementError: String? = null
    private var announcementWebView: WebView? = null
    private var agreementButton: Button? = null
    private var agreementDeadlineElapsedRealtime: Long? = null
    private var agreementTimerRunnable: Runnable? = null
    private var virtualButtonsEnabled = false
    private var isVirtualButtonEditorVisible = false
    private var virtualButtonConfigs = defaultVirtualButtonConfigs()
    private var editingVirtualButtonConfigs: MutableList<VirtualButtonConfig>? = null
    private var selectedVirtualButtonLabel: String? = null
    private val virtualButtonEditorViews = mutableMapOf<String, TextView>()
    private var virtualButtonEditorSizeLabel: TextView? = null
    private var gameFullscreenMode = false
    private var unresponsivePromptShown = false
    private var lastBackPressedAt = 0L
    private var previousOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private var changedOrientationForGame = false
    private var isGameLoading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        isDarkTheme = isNightTime()
        setTheme(if (isDarkTheme) R.style.AppTheme_Dark else R.style.AppTheme)
        super.onCreate(savedInstanceState)
        virtualButtonsEnabled = getSharedPreferences(
            VIRTUAL_BUTTONS_PREFERENCES,
            MODE_PRIVATE,
        ).getBoolean(VIRTUAL_BUTTONS_ENABLED_KEY, false)
        virtualButtonConfigs = loadVirtualButtonConfigs()
        palette = if (isDarkTheme) ThemePalette.NIGHT else ThemePalette.DAY
        window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        applySystemBarTheme()
        fetchAnnouncement()
        if (hasAcceptedCurrentAgreement()) {
            showAnnouncement()
        } else {
            showAgreement()
        }
        recordDiagnostic(
            "INFO",
            "APP",
            "Started; Android=${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), " +
                "device=${Build.MANUFACTURER} ${Build.MODEL}, ABI=${Build.SUPPORTED_ABIS.joinToString()}, " +
                "INTERNET=${checkSelfPermission(android.Manifest.permission.INTERNET) == PackageManager.PERMISSION_GRANTED}",
        )
        recordNetworkDiagnostics("App startup")
    }

    override fun onResume() {
        super.onResume()
        refreshThemeForCurrentTime()
        scheduleThemeChange()
        recordDiagnostic("INFO", "LIFECYCLE", "Activity resumed")
        gameSession?.setActive(true)
    }

    override fun onPause() {
        releaseVirtualKeys()
        themeChangeRunnable?.let(mainHandler::removeCallbacks)
        themeChangeRunnable = null
        recordDiagnostic("INFO", "LIFECYCLE", "Activity paused")
        gameSession?.setActive(false)
        super.onPause()
    }

    @Deprecated("Use the system back dispatcher when migrating to AndroidX Activity.")
    override fun onBackPressed() {
        if (isAgreementVisible) return

        if (gameView != null) {
            if (gameFullscreenMode) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressedAt <= BACK_PRESS_WINDOW_MS) {
                    lastBackPressedAt = 0L
                    leaveGameFullscreen()
                } else {
                    lastBackPressedAt = now
                    Toast.makeText(this, "连续点击两次返回键退出全屏", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "点击“结束游戏”返回选项", Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (isVirtualButtonEditorVisible) {
            showSettings()
            return
        }

        if (isDiagnosticsVisible) {
            showAnnouncement()
            return
        }

        if (isSettingsVisible) {
            showAnnouncement()
            return
        }

        if (drawerView != null) {
            closeDrawer()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        pendingSlowScriptResponse?.complete(SlowScriptResponse.STOP)
        pendingSlowScriptResponse = null
        releaseGameView()
        agreementTimerRunnable?.let(mainHandler::removeCallbacks)
        disposeAnnouncementWebView()
        recordDiagnostic("INFO", "LIFECYCLE", "Activity destroyed")
        super.onDestroy()
    }

    private fun showOptions(message: String? = null) {
        disposeAnnouncementWebView()
        restoreOrientation()
        showSystemBars()
        isAnnouncementVisible = false
        isAgreementVisible = false
        isDiagnosticsVisible = false
        isSettingsVisible = false
        isVirtualButtonEditorVisible = false
        editingVirtualButtonConfigs = null
        diagnosticLogText = null
        diagnosticLogScrollView = null
        diagnosticLogCount = null
        isRouteMenuExpanded = false
        drawerView = null
        drawerScrim = null

        root = FrameLayout(this).apply {
            setBackgroundColor(palette.background)
        }

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(20), 0)
            setBackgroundColor(palette.surface)
        }
        toolbar.addView(createDrawerMenuButton(), LinearLayout.LayoutParams(dp(48), dp(56)))
        toolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "mktools"
        }, LinearLayout.LayoutParams(dp(32), dp(32)).apply {
            marginEnd = dp(8)
        })
        toolbar.addView(label("mktools", 20f, palette.text, true))
        page.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(24), dp(28), dp(24))
        }
        body.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "mktools"
        }, LinearLayout.LayoutParams(dp(112), dp(112)).apply {
            bottomMargin = dp(16)
        })
        body.addView(label("选项", 28f, palette.text, true))
        body.addView(label("启动游戏后将使用内置 Gecko 浏览器内核。", 15f, palette.muted, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(24))
        })
        val launchControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        startButton = Button(this).apply {
            text = "启动游戏"
            isAllCaps = false
            setTextColor(palette.text)
            background = outlinedButtonBackground(palette.surface)
            setOnClickListener { prepareGeckoAndStartGame() }
        }
        launchControls.addView(startButton, LinearLayout.LayoutParams(
            0,
            dp(52),
            1f,
        ).apply {
            marginEnd = dp(8)
        })
        routeSelector = TextView(this).apply {
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setPadding(dp(12), 0, dp(12), 0)
            background = outlinedButtonBackground(palette.surface)
            isClickable = true
            isFocusable = true
            setOnClickListener { toggleRouteMenu() }
        }
        launchControls.addView(routeSelector, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(52),
        ))
        body.addView(launchControls, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        routeMenu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            alpha = 0f
            scaleY = 0.85f
            pivotY = 0f
        }
        body.addView(routeMenu, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(8)
        })
        updateRouteSelector()
        buildRouteMenu()
        statusText = label(message.orEmpty(), 14f, palette.muted, false).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(18), 0, 0)
        }
        body.addView(statusText)
        page.addView(body, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
    }

    private fun showAgreement() {
        disposeAnnouncementWebView()
        restoreOrientation()
        showSystemBars()
        isAgreementVisible = true
        isAnnouncementVisible = false
        isDiagnosticsVisible = false
        isSettingsVisible = false
        drawerView = null
        drawerScrim = null
        if (agreementDeadlineElapsedRealtime == null) {
            agreementDeadlineElapsedRealtime =
                SystemClock.elapsedRealtime() + AGREEMENT_DELAY_MS
        }

        root = FrameLayout(this).apply { setBackgroundColor(palette.background) }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
            setPadding(dp(20), dp(20), dp(20), dp(16))
        }
        page.addView(label("用户协议", 22f, palette.text, true), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(12) })
        val agreementText = assets.open(USER_AGREEMENT_ASSET).bufferedReader().use { it.readText() }
        val agreementContent = TextView(this).apply {
            text = Html.fromHtml(markdownToHtml(agreementText), Html.FROM_HTML_MODE_COMPACT)
            textSize = 15f
            setTextColor(palette.text)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(palette.surface)
        }
        val agreementScroll = ScrollView(this).apply {
            isFillViewport = true
            addView(agreementContent)
        }
        page.addView(agreementScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        val declineButton = Button(this).apply {
            text = "拒绝"
            isAllCaps = false
            setOnClickListener {
                agreementTimerRunnable?.let(mainHandler::removeCallbacks)
                finishAffinity()
            }
        }
        actions.addView(declineButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48),
        ).apply { marginEnd = dp(8) })
        agreementButton = Button(this).apply {
            isAllCaps = false
            isEnabled = false
            setOnClickListener {
                val deadline = agreementDeadlineElapsedRealtime ?: return@setOnClickListener
                if (SystemClock.elapsedRealtime() < deadline) return@setOnClickListener
                agreementTimerRunnable?.let(mainHandler::removeCallbacks)
                getSharedPreferences(AGREEMENT_PREFERENCES, MODE_PRIVATE).edit()
                    .putInt(AGREEMENT_ACCEPTED_VERSION_KEY, BuildConfig.VERSION_CODE)
                    .apply()
                agreementDeadlineElapsedRealtime = null
                showAnnouncement()
            }
        }
        actions.addView(agreementButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48),
        ))
        page.addView(actions)
        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
        updateAgreementCountdown()
    }

    private fun updateAgreementCountdown() {
        val deadline = agreementDeadlineElapsedRealtime ?: return
        val remaining = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        agreementButton?.apply {
            isEnabled = remaining == 0L
            text = if (remaining > 0) {
                "同意（${(remaining + 999) / 1000}秒）"
            } else {
                "同意"
            }
        }
        agreementTimerRunnable?.let(mainHandler::removeCallbacks)
        if (remaining > 0 && isAgreementVisible) {
            agreementTimerRunnable = Runnable { updateAgreementCountdown() }
            mainHandler.postDelayed(agreementTimerRunnable!!, minOf(remaining, 1_000L))
        }
    }

    private fun hasAcceptedCurrentAgreement(): Boolean =
        getSharedPreferences(AGREEMENT_PREFERENCES, MODE_PRIVATE)
            .getInt(AGREEMENT_ACCEPTED_VERSION_KEY, -1) == BuildConfig.VERSION_CODE

    private fun markdownToHtml(markdown: String): String = buildString {
        append("<html><body>")
        markdown.lineSequence().forEach { line ->
            val escaped = line.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace(Regex("""\*\*(.+?)\*\*"""), "<b>$1</b>")
            when {
                line.startsWith("# ") -> append("<h1>${escaped.drop(2)}</h1>")
                line.startsWith("## ") -> append("<h2>${escaped.drop(3)}</h2>")
                line.startsWith("### ") -> append("<h3>${escaped.drop(4)}</h3>")
                line.isBlank() -> append("<br>")
                else -> append("<p>$escaped</p>")
            }
        }
        append("</body></html>")
    }

    private fun fetchAnnouncement() {
        Thread({
            val result: Result<String> = try {
                val connection = URL(ANNOUNCEMENT_URL).openConnection() as HttpURLConnection
                connection.requestMethod = "GET"
                connection.connectTimeout = ANNOUNCEMENT_TIMEOUT_MS.toInt()
                connection.readTimeout = ANNOUNCEMENT_TIMEOUT_MS.toInt()
                connection.useCaches = false
                Result.success(try {
                    val responseCode = connection.responseCode
                    if (responseCode !in 200..299) {
                        throw IOException("公告请求失败：HTTP $responseCode ${connection.responseMessage}")
                    }
                    connection.inputStream.bufferedReader().use { reader ->
                        buildString {
                            val buffer = CharArray(8_192)
                            while (true) {
                                val count = reader.read(buffer)
                                if (count < 0) break
                                if (length + count > MAX_ANNOUNCEMENT_SIZE) {
                                    throw IOException("公告内容超过大小限制")
                                }
                                append(buffer, 0, count)
                            }
                        }
                    }
                } finally {
                    connection.disconnect()
                })
            } catch (error: Exception) {
                Result.failure(error)
            }
            mainHandler.post {
                result.onSuccess {
                    announcementHtml = it
                    announcementError = null
                    recordDiagnostic("INFO", "ANNOUNCEMENT", "公告已加载")
                }.onFailure {
                    announcementHtml = null
                    announcementError = it.message ?: "未知网络错误"
                    recordDiagnostic("ERROR", "ANNOUNCEMENT", "无法加载公告：$announcementError")
                }
                if (isAnnouncementVisible && !isFinishing) showAnnouncement()
            }
        }, "announcement-fetch").apply {
            isDaemon = true
            start()
        }
    }

    private fun showAnnouncement() {
        disposeAnnouncementWebView()
        restoreOrientation()
        showSystemBars()
        isAgreementVisible = false
        isAnnouncementVisible = true
        isDiagnosticsVisible = false
        isSettingsVisible = false
        isVirtualButtonEditorVisible = false
        editingVirtualButtonConfigs = null
        drawerView = null
        drawerScrim = null
        agreementTimerRunnable?.let(mainHandler::removeCallbacks)

        root = FrameLayout(this).apply { setBackgroundColor(palette.background) }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(12), 0)
            setBackgroundColor(palette.surface)
        }
        toolbar.addView(createDrawerMenuButton(), LinearLayout.LayoutParams(dp(48), dp(56)))
        toolbar.addView(label("公告", 18f, palette.text, true))
        page.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))
        announcementWebView = null
        when {
            announcementHtml != null -> {
                val html = announcementHtml ?: return
                val webView = WebView(this).apply {
                    settings.javaScriptEnabled = false
                    settings.domStorageEnabled = false
                    settings.allowFileAccess = false
                    settings.allowContentAccess = false
                    webViewClient = WebViewClient()
                    setBackgroundColor(palette.background)
                    loadDataWithBaseURL(
                        ANNOUNCEMENT_URL,
                        html,
                        "text/html",
                        "UTF-8",
                        null,
                    )
                }
                announcementWebView = webView
                page.addView(webView, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f,
                ))
            }
            announcementError != null -> page.addView(label(
                "公告加载失败：$announcementError",
                15f,
                palette.muted,
                false,
            ).apply {
                setPadding(dp(20), dp(20), dp(20), dp(20))
            })
            else -> page.addView(label("正在加载公告…", 15f, palette.muted, false).apply {
                setPadding(dp(20), dp(20), dp(20), dp(20))
            })
        }
        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
    }

    private fun disposeAnnouncementWebView() {
        announcementWebView?.apply {
            stopLoading()
            loadUrl("about:blank")
            removeAllViews()
            destroy()
        }
        announcementWebView = null
    }

    private fun buildRouteMenu() {
        routeMenu.removeAllViews()
        ROUTE_URLS.forEachIndexed { index, _ ->
            val option = TextView(this).apply {
                text = if (index == BAIDU_TEST_ROUTE_INDEX) {
                    "线路$index（百度测试）"
                } else {
                    "线路$index"
                }
                textSize = 15f
                gravity = Gravity.CENTER_VERTICAL
                setTextColor(palette.text)
                setPadding(dp(14), 0, dp(14), 0)
                background = outlinedButtonBackground(palette.surface)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedRoute = index
                    updateRouteSelector()
                    collapseRouteMenu()
                }
            }
            routeMenu.addView(option, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(44),
            ).apply {
                if (index > 0) topMargin = dp(6)
            })
        }
    }

    private fun updateRouteSelector() {
        val routeName = if (selectedRoute == BAIDU_TEST_ROUTE_INDEX) {
            "线路$selectedRoute（百度测试）"
        } else {
            "线路$selectedRoute"
        }
        routeSelector.text = "选择线路：$routeName  ▾"
    }

    private fun toggleRouteMenu() {
        if (isRouteMenuExpanded) {
            collapseRouteMenu()
            return
        }
        isRouteMenuExpanded = true
        routeMenu.animate().cancel()
        routeMenu.visibility = View.VISIBLE
        routeMenu.alpha = 0f
        routeMenu.scaleY = 0.85f
        routeMenu.animate()
            .alpha(1f)
            .scaleY(1f)
            .setDuration(ROUTE_MENU_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        routeSelector.text = "选择线路：线路$selectedRoute  ▴"
    }

    private fun collapseRouteMenu() {
        if (!isRouteMenuExpanded) return
        isRouteMenuExpanded = false
        routeMenu.animate().cancel()
        routeMenu.animate()
            .alpha(0f)
            .scaleY(0.85f)
            .setDuration(ROUTE_MENU_ANIMATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                if (!isRouteMenuExpanded) routeMenu.visibility = View.GONE
            }
            .start()
        updateRouteSelector()
    }

    private fun outlinedButtonBackground(fillColor: Int) = GradientDrawable().apply {
        setColor(fillColor)
        cornerRadius = dp(8).toFloat()
        setStroke(dp(1), Color.rgb(92, 190, 235))
    }

    private fun toggleDrawer() {
        if (drawerView != null) {
            closeDrawer()
            return
        }

        val scrim = View(this).apply {
            alpha = 0f
            setBackgroundColor(0x99000000.toInt())
            setOnClickListener { closeDrawer() }
        }
        drawerScrim = scrim
        root.addView(scrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        val drawer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(24), 0, dp(12))
            setBackgroundColor(palette.surface)
            isClickable = true
        }
        drawer.addView(label("mktools", 22f, palette.text, true).apply {
            setPadding(dp(24), dp(8), dp(16), dp(24))
        })
        val launchOption = TextView(this).apply {
            text = "启动"
            textSize = 17f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(palette.text)
            setPadding(dp(24), 0, dp(16), 0)
            setBackgroundColor(
                if (!isSettingsVisible && !isDiagnosticsVisible && !isAnnouncementVisible) {
                    palette.accentDark
                }
                else Color.TRANSPARENT,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener {
                closeDrawer()
                showOptions()
            }
        }
        drawer.addView(launchOption, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        val announcementOption = TextView(this).apply {
            text = "公告"
            textSize = 17f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(palette.text)
            setPadding(dp(24), 0, dp(16), 0)
            setBackgroundColor(if (isAnnouncementVisible) palette.accentDark else Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                closeDrawer()
                showAnnouncement()
            }
        }
        drawer.addView(announcementOption, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        val settingsOption = TextView(this).apply {
            text = "设置"
            textSize = 17f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(palette.text)
            setPadding(dp(24), 0, dp(16), 0)
            setBackgroundColor(if (isSettingsVisible) palette.accentDark else Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                closeDrawer()
                showSettings()
            }
        }
        drawer.addView(settingsOption, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        val diagnosticsOption = TextView(this).apply {
            text = "日志"
            textSize = 17f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(palette.text)
            setPadding(dp(24), 0, dp(16), 0)
            setBackgroundColor(if (isDiagnosticsVisible) palette.accentDark else Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                closeDrawer()
                showDiagnostics()
            }
        }
        drawer.addView(diagnosticsOption, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        val drawerWidth = minOf(dp(DRAWER_WIDTH_DP), resources.displayMetrics.widthPixels - dp(48))
        drawer.translationX = -drawerWidth.toFloat()
        drawerView = drawer
        root.addView(drawer, FrameLayout.LayoutParams(
            drawerWidth,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.START,
        ))
        scrim.animate().alpha(1f).setDuration(DRAWER_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator()).start()
        drawer.animate().translationX(0f).setDuration(DRAWER_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator()).start()
    }

    private fun showSettings() {
        disposeAnnouncementWebView()
        isAnnouncementVisible = false
        isAgreementVisible = false
        isSettingsVisible = true
        isDiagnosticsVisible = false
        isVirtualButtonEditorVisible = false
        editingVirtualButtonConfigs = null
        virtualButtonEditorViews.clear()
        virtualButtonEditorSizeLabel = null
        showSystemBars()
        drawerView = null
        drawerScrim = null

        root = FrameLayout(this).apply {
            setBackgroundColor(palette.background)
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(12), 0)
            setBackgroundColor(palette.surface)
        }
        toolbar.addView(createDrawerMenuButton(), LinearLayout.LayoutParams(dp(48), dp(56)))
        toolbar.addView(label("设置", 18f, palette.text, true))
        page.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        val editVirtualButtonsButton = Button(this).apply {
            text = "编辑"
            isAllCaps = false
            visibility = if (virtualButtonsEnabled) View.VISIBLE else View.GONE
            setOnClickListener { showVirtualButtonEditor() }
        }
        val virtualButtonSwitch = Switch(this).apply {
            text = "虚拟按键"
            textSize = 16f
            setTextColor(palette.text)
            isChecked = virtualButtonsEnabled
            setOnCheckedChangeListener { _, enabled ->
                virtualButtonsEnabled = enabled
                getSharedPreferences(VIRTUAL_BUTTONS_PREFERENCES, MODE_PRIVATE)
                    .edit()
                    .putBoolean(VIRTUAL_BUTTONS_ENABLED_KEY, enabled)
                    .apply()
                editVirtualButtonsButton.visibility =
                    if (enabled) View.VISIBLE else View.GONE
            }
        }
        body.addView(virtualButtonSwitch, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))
        body.addView(editVirtualButtonsButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48),
        ).apply {
            topMargin = dp(8)
        })
        page.addView(body, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
    }

    private fun createDrawerMenuButton(): TextView = TextView(this).apply {
        text = "\u2630"
        textSize = 25f
        gravity = Gravity.CENTER
        setTextColor(palette.text)
        contentDescription = "打开侧边栏"
        isClickable = true
        isFocusable = true
        setOnClickListener { toggleDrawer() }
    }

    private fun closeDrawer() {
        val drawer = drawerView ?: return
        val scrim = drawerScrim
        drawer.animate().cancel()
        scrim?.animate()?.cancel()
        val drawerWidth = (drawer.layoutParams as? FrameLayout.LayoutParams)?.width
            ?.takeIf { it > 0 }
            ?: drawer.width.takeIf { it > 0 }
            ?: dp(DRAWER_WIDTH_DP)
        drawer.animate()
            .translationX(-drawerWidth.toFloat())
            .setDuration(DRAWER_ANIMATION_MS)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                (drawer.parent as? FrameLayout)?.removeView(drawer)
                scrim?.let { (it.parent as? FrameLayout)?.removeView(it) }
                if (drawerView === drawer) drawerView = null
                if (drawerScrim === scrim) drawerScrim = null
            }
            .start()
        scrim?.animate()?.alpha(0f)?.setDuration(DRAWER_ANIMATION_MS)
            ?.setInterpolator(AccelerateInterpolator())?.start()
    }

    private fun showDiagnostics() {
        disposeAnnouncementWebView()
        isAnnouncementVisible = false
        isAgreementVisible = false
        isDiagnosticsVisible = true
        isSettingsVisible = false
        isVirtualButtonEditorVisible = false
        editingVirtualButtonConfigs = null
        virtualButtonEditorViews.clear()
        virtualButtonEditorSizeLabel = null
        isRouteMenuExpanded = false
        showSystemBars()
        drawerView = null
        drawerScrim = null

        root = FrameLayout(this).apply {
            setBackgroundColor(palette.background)
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            setBackgroundColor(palette.surface)
        }
        toolbar.addView(createDrawerMenuButton(), LinearLayout.LayoutParams(dp(48), dp(56)))
        diagnosticLogCount = label("日志 (${diagnosticLines.size})", 17f, palette.text, true)
        toolbar.addView(diagnosticLogCount, LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            1f,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        val copyButton = diagnosticAction("复制").apply {
            setTextColor(palette.text)
            setOnClickListener { copyDiagnostics() }
        }
        toolbar.addView(copyButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44),
        ))
        val clearButton = diagnosticAction("清空").apply {
            setTextColor(palette.text)
            setOnClickListener {
                diagnosticLines.clear()
                diagnosticLogText?.text = ""
                recordDiagnostic("INFO", "LOG", "Diagnostic log cleared")
            }
        }
        toolbar.addView(clearButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44),
        ))
        page.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))

        diagnosticLogText = TextView(this).apply {
            text = diagnosticLines.joinToString("\n")
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(palette.text)
            setTextIsSelectable(true)
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        diagnosticLogScrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(diagnosticLogText)
        }
        page.addView(diagnosticLogScrollView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
        recordDiagnostic("INFO", "LOG", "Diagnostic log viewer opened")
        diagnosticLogScrollView?.post { diagnosticLogScrollView?.fullScroll(View.FOCUS_DOWN) }
    }

    private fun copyDiagnostics() {
        val text = diagnosticLines.joinToString("\n")
        if (text.isEmpty()) {
            Toast.makeText(this, "暂无日志", Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("mktools diagnostics", text))
        Toast.makeText(this, "已复制 ${diagnosticLines.size} 条日志", Toast.LENGTH_SHORT).show()
    }

    private fun recordDiagnostic(level: String, component: String, message: String) {
        val timestamp = LocalDateTime.now().format(DIAGNOSTIC_TIME_FORMAT)
        val line = "$timestamp [$level] [$component] ${message.replace("\n", "\\n")}"
        if (Looper.myLooper() == Looper.getMainLooper()) {
            storeDiagnosticLine(line)
        } else {
            mainHandler.post { storeDiagnosticLine(line) }
        }
    }

    private fun storeDiagnosticLine(line: String) {
        diagnosticLines.addLast(line)
        var trimmed = false
        while (diagnosticLines.size > DIAGNOSTIC_MAX_LINES) {
            diagnosticLines.removeFirst()
            trimmed = true
        }
        diagnosticLogCount?.text = "日志 (${diagnosticLines.size})"
        diagnosticLogText?.let { textView ->
            if (trimmed) {
                textView.text = diagnosticLines.joinToString("\n")
            } else {
                if (textView.length() > 0) textView.append("\n")
                textView.append(line)
            }
            diagnosticLogScrollView?.post {
                diagnosticLogScrollView?.fullScroll(View.FOCUS_DOWN)
            }
        }
    }

    private fun prepareGeckoAndStartGame() {
        startButton.isEnabled = false
        statusText.text = "正在启动 Gecko 内核…"
        recordDiagnostic("INFO", "GAME", "Launch requested for route $selectedRoute")
        recordNetworkDiagnostics("Game launch")
        if (BuildConfig.WEBGL1_TEST) {
            val runtime = (application as MktoolsApplication).geckoRuntime
            recordDiagnostic("INFO", "GECKO", "Disabling WebGL 2 for compatibility test")
            var preferenceCompleted = false
            val timeout = Runnable {
                if (preferenceCompleted) return@Runnable
                preferenceCompleted = true
                recordDiagnostic("ERROR", "GECKO", "Timed out setting WebGL 1 test preference")
                startButton.isEnabled = true
                statusText.text = "WebGL 1 对照设置超时，请查看日志"
            }
            mainHandler.postDelayed(timeout, WEBGL_PREFERENCE_TIMEOUT_MS)
            GeckoPreferenceController.setGeckoPref(
                "webgl.enable-webgl2",
                false,
                GeckoPreferenceController.PREF_BRANCH_USER,
            ).accept({
                runOnUiThread {
                    if (preferenceCompleted) return@runOnUiThread
                    preferenceCompleted = true
                    mainHandler.removeCallbacks(timeout)
                    recordDiagnostic("INFO", "GECKO", "WebGL 2 disabled for compatibility test")
                    openGame(runtime)
                }
            }, { error ->
                runOnUiThread {
                    if (preferenceCompleted) return@runOnUiThread
                    preferenceCompleted = true
                    mainHandler.removeCallbacks(timeout)
                    recordDiagnostic(
                        "ERROR",
                        "GECKO",
                        "Could not disable WebGL 2: ${error?.javaClass?.simpleName}: ${error?.message}",
                    )
                    startButton.isEnabled = true
                    statusText.text = "WebGL 1 对照设置失败，请查看日志"
                }
            })
        } else {
            openGame()
        }
    }

    private fun recordNetworkDiagnostics(reason: String) {
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        val network = connectivityManager.activeNetwork
        val capabilities = network?.let(connectivityManager::getNetworkCapabilities)
        val transports = buildList {
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) add("wifi")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) add("cellular")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true) add("ethernet")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true) add("vpn")
            if (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) == true) add("bluetooth")
        }
        recordDiagnostic(
            "INFO",
            "NETWORK",
            "$reason connected=${network != null}, internet=" +
                "${capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true}, " +
                "validated=${capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true}, " +
                "metered=${connectivityManager.isActiveNetworkMetered}, transports=$transports, " +
                "downKbps=${capabilities?.linkDownstreamBandwidthKbps ?: 0}, " +
                "upKbps=${capabilities?.linkUpstreamBandwidthKbps ?: 0}",
        )
    }

    private fun openGame(runtime: GeckoRuntime? = null) {
        unresponsivePromptShown = false
        isGameLoading = true
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .allowJavascript(true)
                .build(),
        )
        val activeRuntime = runtime ?: (application as MktoolsApplication).geckoRuntime
        recordDiagnostic("INFO", "GECKO", "Opening session; JavaScript enabled")
        session.open(activeRuntime)
        recordDiagnostic("INFO", "GECKO", "Session opened")
        val browser = GeckoView(this)
        browser.setSession(session)
        browser.setBackgroundColor(Color.BLACK)
        session.setActive(true)
        gameView = browser
        gameSession = session
        session.setContentDelegate(object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                if (session === gameSession) {
                    recordDiagnostic("INFO", "PAGE", "Title changed: $title")
                }
            }

            override fun onFullScreen(session: GeckoSession, fullScreen: Boolean) {
                if (session === gameSession) showSystemBars()
            }

            override fun onFirstComposite(session: GeckoSession) {
                if (session !== gameSession) return
                recordDiagnostic("INFO", "RENDER", "First compositor frame received")
            }

            override fun onFirstContentfulPaint(session: GeckoSession) {
                if (session !== gameSession || !isGameLoading) return
                recordDiagnostic("INFO", "RENDER", "First contentful paint received")
                gameLoadingStatus?.text = "游戏页面已显示，正在完成加载…"
            }

            override fun onCrash(session: GeckoSession) {
                if (session !== gameSession) return
                recordDiagnostic("ERROR", "GECKO", "Content process crashed")
            }

            override fun onKill(session: GeckoSession) {
                if (session !== gameSession) return
                recordDiagnostic("ERROR", "GECKO", "Content process was killed")
            }

            override fun onPaintStatusReset(session: GeckoSession) {
                if (session === gameSession) {
                    recordDiagnostic("INFO", "RENDER", "Paint status reset")
                }
            }

            override fun onSlowScript(
                session: GeckoSession,
                scriptFileName: String,
            ): GeckoResult<SlowScriptResponse> {
                if (session !== gameSession || unresponsivePromptShown) {
                    return GeckoResult.fromValue(SlowScriptResponse.CONTINUE)
                }
                recordDiagnostic("WARN", "SCRIPT", "Slow script detected: $scriptFileName")
                unresponsivePromptShown = true
                val response = GeckoResult<SlowScriptResponse>()
                pendingSlowScriptResponse = response
                runOnUiThread {
                    if (session !== gameSession) {
                        response.complete(SlowScriptResponse.STOP)
                        pendingSlowScriptResponse = null
                    } else {
                        val detail = "检测到长时间运行的脚本：${scriptFileName.take(300)}"
                        showUnresponsivePrompt(detail) { closeGame ->
                            pendingSlowScriptResponse = null
                            if (closeGame) {
                                response.complete(SlowScriptResponse.STOP)
                                endGame()
                            } else {
                                response.complete(SlowScriptResponse.CONTINUE)
                            }
                        }
                    }
                }
                return response
            }
        })
        session.setNavigationDelegate(object : GeckoSession.NavigationDelegate {
            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny>? {
                if (session === gameSession) {
                    recordDiagnostic(
                        "INFO",
                        "NAV",
                        "Request uri=${request.uri}, trigger=${request.triggerUri}, " +
                            "redirect=${request.isRedirect}, userGesture=${request.hasUserGesture}, " +
                            "direct=${request.isDirectNavigation}, target=${request.target}",
                    )
                }
                return null
            }

            override fun onSubframeLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<org.mozilla.geckoview.AllowOrDeny>? {
                if (session === gameSession) {
                    recordDiagnostic(
                        "INFO",
                        "NAV",
                        "Subframe request uri=${request.uri}, trigger=${request.triggerUri}, " +
                            "redirect=${request.isRedirect}",
                    )
                }
                return null
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: WebRequestError,
            ): GeckoResult<String>? {
                if (session !== gameSession) return null
                val failedUrl = uri.orEmpty()
                recordDiagnostic(
                    "ERROR",
                    "NAV",
                    "Load error uri=$failedUrl category=${error.category} code=${error.code} " +
                        "message=${error.message}",
                )
                if (isGameLoading) {
                    gameLoadingStatus?.text =
                        "页面请求失败（错误码 ${error.code}），请查看诊断日志"
                }
                return null
            }
        })
        session.setProgressDelegate(object : GeckoSession.ProgressDelegate {
            override fun onPageStart(session: GeckoSession, url: String) {
                if (session !== gameSession) return
                if (url == "about:blank" && !hasStartedTargetPageLoad) {
                    recordDiagnostic("INFO", "PAGE", "Ignoring initial about:blank navigation")
                    return
                }
                hasStartedTargetPageLoad = true
                gamePageUrl = url
                lastLoggedProgressBucket = -1
                recordDiagnostic("INFO", "PAGE", "Load started: $url")
                updateGameLoading(0, "正在连接游戏服务器…")
                scheduleGameLoadTimeout(session)
            }

            override fun onProgressChange(session: GeckoSession, progress: Int) {
                if (session !== gameSession || !isGameLoading) return
                val bucket = progress / PROGRESS_LOG_STEP
                if (bucket != lastLoggedProgressBucket) {
                    lastLoggedProgressBucket = bucket
                    recordDiagnostic("INFO", "PROGRESS", "Page load progress=$progress%")
                }
                val status = when {
                    progress < 10 -> "正在连接游戏服务器…"
                    progress < 45 -> "正在加载游戏页面…"
                    progress < 85 -> "正在加载游戏资源…"
                    else -> "正在初始化游戏…"
                }
                updateGameLoading(progress.coerceAtMost(99), status)
            }

            override fun onSecurityChange(
                session: GeckoSession,
                securityInfo: GeckoSession.ProgressDelegate.SecurityInformation,
            ) {
                if (session !== gameSession) return
                recordDiagnostic(
                    if (securityInfo.isSecure) "INFO" else "WARN",
                    "TLS",
                    "origin=${securityInfo.origin}, host=${securityInfo.host}, " +
                        "secure=${securityInfo.isSecure}, exception=${securityInfo.isException}, " +
                        "securityMode=${securityInfo.securityMode}, mixedActive=${securityInfo.mixedModeActive}, " +
                        "mixedPassive=${securityInfo.mixedModePassive}",
                )
            }

            override fun onSessionStateChange(
                session: GeckoSession,
                state: GeckoSession.SessionState,
            ) {
                if (session === gameSession) {
                    recordDiagnostic("INFO", "SESSION", "State changed; history entries=${state.size}")
                }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                if (session !== gameSession || !isGameLoading) return
                if (!hasStartedTargetPageLoad) {
                    recordDiagnostic(
                        "INFO",
                        "PAGE",
                        "Ignoring page stop before target page navigation started",
                    )
                    return
                }
                recordDiagnostic(
                    if (success) "INFO" else "ERROR",
                    "PAGE",
                    "Load stopped; success=$success url=${gamePageUrl.orEmpty()}",
                )
                cancelGameLoadTimeout()
                if (success) {
                    finishGameLoading(session)
                } else {
                    gameLoadingStatus?.text =
                        "页面加载失败，请查看诊断日志"
                }
            }
        })

        val gameFrame = FrameLayout(this).apply {
            setBackgroundColor(palette.background)
        }
        this.gameFrame = gameFrame
        gameFrame.addView(browser, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        gameLoadingView = createGameLoadingView()
        gameFrame.addView(gameLoadingView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        endGameButton = Button(this).apply {
            text = "结束游戏"
            isAllCaps = false
            setOnClickListener { endGame() }
        }
        gameFrame.addView(endGameButton, FrameLayout.LayoutParams(
            dp(180),
            dp(52),
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = dp(24)
        })
        createVirtualKeyOverlay(gameFrame)

        if (resources.configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP) {
            previousOrientation = requestedOrientation
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            changedOrientationForGame = true
        }

        setContentView(gameFrame)
        fitContentWithinSystemBars(gameFrame)
        updateGameLoading(0, "正在启动游戏内核…")
        recordDiagnostic("INFO", "VIEW", "GeckoView attached; starting page load")
        startGameNavigation(session)
    }

    private fun startGameNavigation(session: GeckoSession) {
        if (session !== gameSession || hasStartedGameNavigation) return
        hasStartedGameNavigation = true
        val url = ROUTE_URLS[selectedRoute]
        gamePageUrl = url
        hasStartedTargetPageLoad = false
        recordDiagnostic("INFO", "NAV", "Calling loadUri($url)")
        scheduleGameLoadTimeout(session)
        session.loadUri(url)
    }

    private fun createVirtualKeyOverlay(frame: FrameLayout) {
        if (!virtualButtonsEnabled) return

        val buttons = virtualButtonConfigs.map { config ->
            val button = createVirtualButtonView(config).apply {
                isClickable = true
                isFocusable = false
                setOnTouchListener { _, event ->
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> pressVirtualKey(config.keyCode)
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                            releaseVirtualKey(config.keyCode)
                    }
                    true
                }
            }
            frame.addView(button, FrameLayout.LayoutParams(
                dp(config.sizeDp),
                dp(config.sizeDp),
                Gravity.TOP or Gravity.LEFT,
            ))
            config to button
        }
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            buttons.forEach { (config, button) ->
                positionVirtualButton(frame, button, config)
            }
        }
        frame.post {
            buttons.forEach { (config, button) ->
                positionVirtualButton(frame, button, config)
            }
        }
    }

    private fun showVirtualButtonEditor() {
        val configs = virtualButtonConfigs.map { it.copy() }.toMutableList()
        editingVirtualButtonConfigs = configs
        isVirtualButtonEditorVisible = true
        isSettingsVisible = false
        isDiagnosticsVisible = false
        selectedVirtualButtonLabel = configs.firstOrNull()?.label
        virtualButtonEditorViews.clear()
        showSystemBars()

        root = FrameLayout(this).apply { setBackgroundColor(palette.background) }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(palette.background)
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            setBackgroundColor(palette.surface)
        }
        val cancelButton = diagnosticAction("取消").apply {
            textSize = 15f
            setTextColor(palette.text)
            setOnClickListener { showSettings() }
        }
        toolbar.addView(cancelButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48),
        ))
        toolbar.addView(label("编辑虚拟按键", 17f, palette.text, true), LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            1f,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
            marginStart = dp(12)
        })
        val saveButton = diagnosticAction("保存").apply {
            textSize = 15f
            setTextColor(palette.text)
            setOnClickListener {
                virtualButtonConfigs = configs.map { it.copy() }.toMutableList()
                saveVirtualButtonConfigs()
                showSettings()
            }
        }
        toolbar.addView(saveButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(48),
        ))
        page.addView(toolbar, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(56),
        ))

        val preview = FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(38, 48, 62))
        }
        configs.forEach { config ->
            val button = createVirtualButtonView(config).apply {
                isClickable = true
                setOnTouchListener(createVirtualButtonDragListener(preview, config))
            }
            virtualButtonEditorViews[config.label] = button
            preview.addView(button, FrameLayout.LayoutParams(
                dp(config.sizeDp),
                dp(config.sizeDp),
                Gravity.TOP or Gravity.LEFT,
            ))
        }
        preview.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            configs.forEach { config ->
                virtualButtonEditorViews[config.label]?.let { button ->
                    positionVirtualButton(preview, button, config)
                }
            }
        }
        page.addView(preview, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
            setBackgroundColor(palette.surface)
        }
        controls.addView(label("拖动按键调整位置；选择按键后可调整大小。", 13f, palette.muted, false))
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val sizeLabel = label("", 14f, palette.text, true)
        virtualButtonEditorSizeLabel = sizeLabel
        fun updateEditorControls() {
            val selected = configs.firstOrNull { it.label == selectedVirtualButtonLabel }
            sizeLabel.text = selected?.let { "${it.label}：${it.sizeDp} dp" } ?: "选择按键调整大小"
        }
        val shrinkButton = editorActionButton("−").apply {
            setOnClickListener {
                resizeSelectedVirtualButton(configs, -VIRTUAL_BUTTON_SIZE_STEP_DP) {
                    updateEditorControls()
                }
            }
        }
        val growButton = editorActionButton("+").apply {
            setOnClickListener {
                resizeSelectedVirtualButton(configs, VIRTUAL_BUTTON_SIZE_STEP_DP) {
                    updateEditorControls()
                }
            }
        }
        actions.addView(shrinkButton)
        actions.addView(sizeLabel, LinearLayout.LayoutParams(
            0,
            dp(44),
            1f,
        ).apply {
            gravity = Gravity.CENTER
            marginStart = dp(8)
            marginEnd = dp(8)
        })
        actions.addView(growButton)
        lateinit var addButton: Button
        addButton = editorActionButton("添加 X").apply {
            isEnabled = configs.none { it.label == "X" }
            setOnClickListener {
                if (configs.none { it.label == "X" }) {
                    val config = VirtualButtonConfig(
                        label = "X",
                        keyCode = KeyEvent.KEYCODE_X,
                        xFraction = 0.5f,
                        yFraction = 0.5f,
                        sizeDp = DEFAULT_VIRTUAL_BUTTON_SIZE_DP,
                    )
                    configs.add(config)
                    val button = createVirtualButtonView(config).apply {
                        isClickable = true
                        setOnTouchListener(createVirtualButtonDragListener(preview, config))
                    }
                    virtualButtonEditorViews[config.label] = button
                    preview.addView(button, FrameLayout.LayoutParams(
                        dp(config.sizeDp),
                        dp(config.sizeDp),
                        Gravity.TOP or Gravity.LEFT,
                    ))
                    selectedVirtualButtonLabel = config.label
                    addButton.isEnabled = false
                    updateEditorControls()
                    preview.post { positionVirtualButton(preview, button, config) }
                }
            }
        }
        actions.addView(addButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44),
        ).apply {
            marginStart = dp(8)
        })
        controls.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(48),
        ))
        page.addView(controls, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))

        root.addView(page, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        setContentView(root)
        fitContentWithinSystemBars(root)
        updateEditorControls()
    }

    private fun createVirtualButtonDragListener(
        frame: FrameLayout,
        config: VirtualButtonConfig,
    ): View.OnTouchListener {
        var startRawX = 0f
        var startRawY = 0f
        var startLeft = 0
        var startTop = 0
        return View.OnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val params = view.layoutParams as FrameLayout.LayoutParams
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startLeft = params.leftMargin
                    startTop = params.topMargin
                    selectedVirtualButtonLabel = config.label
                    updateVirtualButtonEditorSizeLabel()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val params = view.layoutParams as FrameLayout.LayoutParams
                    val maxLeft = (frame.width - view.width).coerceAtLeast(0)
                    val maxTop = (frame.height - view.height).coerceAtLeast(0)
                    val left =
                        (startLeft + event.rawX - startRawX).roundToInt().coerceIn(0, maxLeft)
                    val top =
                        (startTop + event.rawY - startRawY).roundToInt().coerceIn(0, maxTop)
                    params.leftMargin = left
                    params.topMargin = top
                    config.xFraction = if (maxLeft == 0) 0f else left.toFloat() / maxLeft
                    config.yFraction = if (maxTop == 0) 0f else top.toFloat() / maxTop
                    view.layoutParams = params
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> true
            }
        }
    }

    private fun updateVirtualButtonEditorSizeLabel() {
        val selected = editingVirtualButtonConfigs
            ?.firstOrNull { it.label == selectedVirtualButtonLabel }
        virtualButtonEditorSizeLabel?.text = selected?.let {
            "${it.label}：${it.sizeDp} dp"
        } ?: "选择按键调整大小"
    }

    private fun resizeSelectedVirtualButton(
        configs: List<VirtualButtonConfig>,
        deltaDp: Int,
        onResize: () -> Unit,
    ) {
        val config = configs.firstOrNull { it.label == selectedVirtualButtonLabel } ?: return
        config.sizeDp = (config.sizeDp + deltaDp).coerceIn(
            MIN_VIRTUAL_BUTTON_SIZE_DP,
            MAX_VIRTUAL_BUTTON_SIZE_DP,
        )
        virtualButtonEditorViews[config.label]?.let { button ->
            button.layoutParams = (button.layoutParams as FrameLayout.LayoutParams).apply {
                width = dp(config.sizeDp)
                height = dp(config.sizeDp)
            }
            val parent = button.parent as? FrameLayout
            if (parent != null) {
                button.post { positionVirtualButton(parent, button, config) }
            }
        }
        onResize()
    }

    private fun positionVirtualButton(
        frame: FrameLayout,
        button: View,
        config: VirtualButtonConfig,
    ) {
        val params = button.layoutParams as? FrameLayout.LayoutParams ?: return
        val maxLeft = (frame.width - button.width).coerceAtLeast(0)
        val maxTop = (frame.height - button.height).coerceAtLeast(0)
        params.leftMargin = (config.xFraction.coerceIn(0f, 1f) * maxLeft).roundToInt()
        params.topMargin = (config.yFraction.coerceIn(0f, 1f) * maxTop).roundToInt()
        button.layoutParams = params
    }

    private fun createVirtualButtonView(config: VirtualButtonConfig): TextView =
        TextView(this).apply {
            text = config.label
            textSize = 22f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = when (config.keyCode) {
                KeyEvent.KEYCODE_SPACE -> "长按空格键：开火"
                KeyEvent.KEYCODE_C -> "长按 C 键：吐出经验"
                else -> "长按 ${config.label} 键"
            }
            background = GradientDrawable().apply {
                setColor(Color.argb(170, 22, 32, 46))
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), Color.rgb(92, 190, 235))
            }
            elevation = dp(8).toFloat()
        }

    private fun defaultVirtualButtonConfigs() = mutableListOf(
        VirtualButtonConfig("C", KeyEvent.KEYCODE_C, 0.04f, 0.42f, DEFAULT_VIRTUAL_BUTTON_SIZE_DP),
        VirtualButtonConfig("空格", KeyEvent.KEYCODE_SPACE, 0.92f, 0.42f, DEFAULT_VIRTUAL_BUTTON_SIZE_DP),
    )

    private fun loadVirtualButtonConfigs(): MutableList<VirtualButtonConfig> {
        val encoded = getSharedPreferences(VIRTUAL_BUTTONS_PREFERENCES, MODE_PRIVATE)
            .getString(VIRTUAL_BUTTON_CONFIGS_KEY, null)
            ?: return defaultVirtualButtonConfigs()
        return try {
            val json = JSONArray(encoded)
            val loaded = mutableListOf<VirtualButtonConfig>()
            for (index in 0 until json.length()) {
                val item = json.getJSONObject(index)
                val label = item.getString("label")
                val keyCode = when (label) {
                    "C" -> KeyEvent.KEYCODE_C
                    "空格" -> KeyEvent.KEYCODE_SPACE
                    "X" -> KeyEvent.KEYCODE_X
                    else -> continue
                }
                loaded.add(VirtualButtonConfig(
                    label = label,
                    keyCode = keyCode,
                    xFraction = item.getDouble("x").toFloat().coerceIn(0f, 1f),
                    yFraction = item.getDouble("y").toFloat().coerceIn(0f, 1f),
                    sizeDp = item.getInt("size").coerceIn(
                        MIN_VIRTUAL_BUTTON_SIZE_DP,
                        MAX_VIRTUAL_BUTTON_SIZE_DP,
                    ),
                ))
            }
            if (loaded.isEmpty()) defaultVirtualButtonConfigs() else loaded
        } catch (error: JSONException) {
            recordDiagnostic("ERROR", "VIRTUAL_KEYS", "Invalid saved button layout: ${error.message}")
            defaultVirtualButtonConfigs()
        }
    }

    private fun saveVirtualButtonConfigs() {
        val json = JSONArray()
        virtualButtonConfigs.forEach { config ->
            json.put(JSONObject()
                .put("label", config.label)
                .put("x", config.xFraction)
                .put("y", config.yFraction)
                .put("size", config.sizeDp))
        }
        getSharedPreferences(VIRTUAL_BUTTONS_PREFERENCES, MODE_PRIVATE)
            .edit()
            .putString(VIRTUAL_BUTTON_CONFIGS_KEY, json.toString())
            .apply()
    }

    private fun editorActionButton(text: String): Button = Button(this).apply {
        this.text = text
        isAllCaps = false
        minWidth = dp(44)
        setTextColor(palette.text)
    }

    private data class VirtualButtonConfig(
        val label: String,
        val keyCode: Int,
        var xFraction: Float,
        var yFraction: Float,
        var sizeDp: Int,
    )

    private fun pressVirtualKey(keyCode: Int) {
        if (keyCode in pressedVirtualKeys) return
        val downTime = SystemClock.uptimeMillis()
        pressedVirtualKeys[keyCode] = downTime
        gameView?.let { view ->
            view.requestFocus()
            view.dispatchKeyEvent(createVirtualKeyEvent(
                KeyEvent.ACTION_DOWN,
                keyCode,
                downTime,
                downTime,
            ))
        }
        scheduleVirtualKeyRepeat(keyCode, downTime, 1)
    }

    private fun releaseVirtualKey(keyCode: Int) {
        val downTime = pressedVirtualKeys.remove(keyCode) ?: return
        virtualKeyRepeatTasks.remove(keyCode)?.let(mainHandler::removeCallbacks)
        gameView?.dispatchKeyEvent(createVirtualKeyEvent(
            KeyEvent.ACTION_UP,
            keyCode,
            downTime,
            SystemClock.uptimeMillis(),
        ))
    }

    private fun releaseVirtualKeys() {
        pressedVirtualKeys.keys.toList().forEach(::releaseVirtualKey)
    }

    private fun scheduleVirtualKeyRepeat(keyCode: Int, downTime: Long, repeatCount: Int) {
        val task = Runnable {
            if (pressedVirtualKeys[keyCode] != downTime) return@Runnable
            gameView?.dispatchKeyEvent(createVirtualKeyEvent(
                KeyEvent.ACTION_DOWN,
                keyCode,
                downTime,
                SystemClock.uptimeMillis(),
                repeatCount,
            ))
            scheduleVirtualKeyRepeat(keyCode, downTime, repeatCount + 1)
        }
        virtualKeyRepeatTasks[keyCode] = task
        mainHandler.postDelayed(
            task,
            if (repeatCount == 1) VIRTUAL_KEY_REPEAT_DELAY_MS else VIRTUAL_KEY_REPEAT_INTERVAL_MS,
        )
    }

    private fun createVirtualKeyEvent(
        action: Int,
        keyCode: Int,
        downTime: Long,
        eventTime: Long,
        repeatCount: Int = 0,
    ) = KeyEvent(
        downTime,
        eventTime,
        action,
        keyCode,
        repeatCount,
        0,
        KeyCharacterMap.VIRTUAL_KEYBOARD,
        0,
        KeyEvent.FLAG_SOFT_KEYBOARD or
            if (repeatCount == 1) KeyEvent.FLAG_LONG_PRESS else 0,
        InputDevice.SOURCE_KEYBOARD,
    )

    private fun diagnosticAction(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(205, 220, 235))
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            isFocusable = true
        }

    private fun createGameLoadingView(): View {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(24), dp(32), dp(24))
        }
        content.addView(ImageView(this).apply {
            setImageResource(R.drawable.logo)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = "mktools"
        }, LinearLayout.LayoutParams(dp(88), dp(88)).apply {
            bottomMargin = dp(20)
        })
        gameLoadingTitle = label("正在加载游戏", 24f, palette.text, true)
        content.addView(gameLoadingTitle)
        gameLoadingProgress = ProgressBar(
            this,
            null,
            android.R.attr.progressBarStyleHorizontal,
        ).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(palette.accentDark)
            progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(palette.surface)
        }
        content.addView(gameLoadingProgress, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(8),
        ).apply {
            topMargin = dp(28)
        })
        gameLoadingStatus = label("正在准备加载…", 15f, palette.muted, false).apply {
            gravity = Gravity.CENTER
        }
        content.addView(gameLoadingStatus, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(16)
        })
        gameLoadingPercentage = label("0%", 13f, palette.muted, false).apply {
            gravity = Gravity.CENTER
        }
        content.addView(gameLoadingPercentage, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = dp(6)
        })

        return FrameLayout(this).apply {
            setBackgroundColor(palette.background)
            addView(content, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            ))
        }
    }

    private fun updateGameLoading(progress: Int, status: String) {
        if (!isGameLoading) return
        val displayedProgress = progress.coerceIn(0, 100)
        gameLoadingProgress?.progress = displayedProgress
        gameLoadingStatus?.text = status
        gameLoadingPercentage?.text = "$displayedProgress%"
    }

    private fun finishGameLoading(session: GeckoSession) {
        if (session !== gameSession || !isGameLoading) return
        recordDiagnostic(
            "INFO",
            "PAGE",
            "Document load completed; this does not confirm game/WASM/WebGL readiness",
        )
        cancelGameLoadTimeout()
        updateGameLoading(100, "加载完成，正在进入全屏…")
        val loadingView = gameLoadingView ?: run {
            isGameLoading = false
            enterGameFullscreen()
            return
        }
        loadingView.animate()
            .alpha(0f)
            .setDuration(LOADING_FADE_OUT_MS)
            .withEndAction {
                if (session !== gameSession || !isGameLoading) return@withEndAction
                (loadingView.parent as? FrameLayout)?.removeView(loadingView)
                gameLoadingView = null
                gameLoadingTitle = null
                gameLoadingProgress = null
                gameLoadingStatus = null
                gameLoadingPercentage = null
                isGameLoading = false
                enterGameFullscreen()
            }
            .start()
    }

    private fun endGame() {
        recordDiagnostic("INFO", "GAME", "End game requested")
        releaseGameView()
        showOptions()
    }

    private fun releaseGameView() {
        recordDiagnostic("INFO", "SESSION", "Releasing GeckoView and session")
        releaseVirtualKeys()
        cancelGameLoadTimeout()
        hasStartedGameNavigation = false
        lastLoggedProgressBucket = -1
        pendingSlowScriptResponse?.complete(SlowScriptResponse.STOP)
        pendingSlowScriptResponse = null
        hangPromptView = null
        gameLoadingView?.animate()?.cancel()
        gameLoadingView = null
        gameLoadingTitle = null
        gameLoadingProgress = null
        gameLoadingStatus = null
        gameLoadingPercentage = null
        isGameLoading = false
        endGameButton = null
        gameFrame = null
        gamePageUrl = null
        gameView?.let { view ->
            (view.parent as? FrameLayout)?.removeView(view)
            view.releaseSession()
        }
        gameView = null
        gameSession?.close()
        gameSession = null
        gameFullscreenMode = false
        restoreOrientation()
        showSystemBars()
    }

    private fun scheduleGameLoadTimeout(session: GeckoSession) {
        cancelGameLoadTimeout()
        val timeout = Runnable {
            if (session === gameSession && gameView != null && pendingSlowScriptResponse == null) {
                val detail = "页面 30 秒仍未完成加载，可能是网络请求或游戏资源初始化卡住"
                recordDiagnostic("ERROR", "TIMEOUT", "$detail; url=${gamePageUrl.orEmpty()}")
                showUnresponsivePrompt(detail) { closeGame ->
                    if (closeGame) endGame()
                }
            }
        }
        gameLoadTimeout = timeout
        mainHandler.postDelayed(timeout, GAME_LOAD_TIMEOUT_MS)
    }

    private fun cancelGameLoadTimeout() {
        gameLoadTimeout?.let(mainHandler::removeCallbacks)
        gameLoadTimeout = null
    }

    private fun showUnresponsivePrompt(detail: String, onChoice: (Boolean) -> Unit) {
        if (unresponsivePromptShown && pendingSlowScriptResponse == null) return
        if (hangPromptView != null) return
        val frame = gameFrame ?: return
        unresponsivePromptShown = true

        val prompt = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(16), dp(12))
            background = GradientDrawable().apply {
                setColor(palette.promptSurface)
                cornerRadius = dp(PROMPT_CORNER_RADIUS_DP).toFloat()
            }
            elevation = dp(12).toFloat()
        }
        prompt.addView(label("游戏无响应", 18f, palette.text, true))
        prompt.addView(label(detail, 14f, palette.muted, false).apply {
            setPadding(0, dp(8), 0, dp(12))
        })
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }
        val noButton = promptAction("否", false)
        val yesButton = promptAction("是", true)
        actions.addView(noButton)
        actions.addView(yesButton.apply {
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(40),
            )
            params.marginStart = dp(8)
            layoutParams = params
        })
        prompt.addView(actions)
        frame.addView(prompt, FrameLayout.LayoutParams(
            minOf(dp(PROMPT_WIDTH_DP), resources.displayMetrics.widthPixels - dp(32)),
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END,
        ).apply {
            marginEnd = dp(16)
            bottomMargin = dp(16)
        })
        hangPromptView = prompt
        prompt.alpha = 0f
        prompt.translationX = resources.displayMetrics.widthPixels.toFloat()
        prompt.animate().translationX(0f).alpha(1f)
            .setDuration(PROMPT_IN_ANIMATION_MS)
            .setInterpolator(DecelerateInterpolator(1.5f))
            .start()
        yesButton.setOnClickListener { onChoice(true) }
        noButton.setOnClickListener {
            prompt.animate().translationX(resources.displayMetrics.widthPixels + dp(32).toFloat())
                .alpha(0f)
                .setDuration(PROMPT_OUT_ANIMATION_MS)
                .setInterpolator(AccelerateInterpolator(2f))
                .withEndAction {
                    (prompt.parent as? FrameLayout)?.removeView(prompt)
                    if (hangPromptView === prompt) hangPromptView = null
                }
                .start()
            onChoice(false)
        }
    }

    private fun promptAction(text: String, primary: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(18), 0, dp(18), 0)
            setTextColor(if (primary) Color.WHITE else palette.text)
            background = GradientDrawable().apply {
                setColor(if (primary) palette.accentDark else Color.TRANSPARENT)
                cornerRadius = dp(6).toFloat()
            }
            isClickable = true
            isFocusable = true
            minWidth = dp(64)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                dp(40),
            )
        }

    private fun enterGameFullscreen() {
        showSystemBars()
        gameFullscreenMode = true
        endGameButton?.visibility = View.GONE
    }

    private fun leaveGameFullscreen() {
        showSystemBars()
        gameFullscreenMode = false
        endGameButton?.visibility = View.VISIBLE
    }

    private fun showSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.show(android.view.WindowInsets.Type.systemBars())
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = window.decorView.systemUiVisibility and
                (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY).inv()
        }
    }

    private fun fitContentWithinSystemBars(view: View) {
        view.setOnApplyWindowInsetsListener { target, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val systemBars = insets.getInsets(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout(),
                )
                target.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            } else {
                @Suppress("DEPRECATION")
                target.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }
        view.requestApplyInsets()
    }

    private fun isNightTime(): Boolean {
        val hour = LocalTime.now().hour
        return hour >= NIGHT_THEME_START_HOUR || hour < DAY_THEME_START_HOUR
    }

    private fun refreshThemeForCurrentTime() {
        val darkTheme = isNightTime()
        if (darkTheme == isDarkTheme) return

        isDarkTheme = darkTheme
        palette = if (darkTheme) ThemePalette.NIGHT else ThemePalette.DAY
        setTheme(if (darkTheme) R.style.AppTheme_Dark else R.style.AppTheme)
        applySystemBarTheme()

        if (gameView == null && !isDiagnosticsVisible) {
            when {
                isAgreementVisible -> showAgreement()
                isAnnouncementVisible -> showAnnouncement()
                else -> showOptions()
            }
        } else if (isGameLoading) {
            gameLoadingView?.setBackgroundColor(palette.background)
            gameLoadingTitle?.setTextColor(palette.text)
            gameLoadingStatus?.setTextColor(palette.muted)
            gameLoadingPercentage?.setTextColor(palette.muted)
            gameLoadingProgress?.progressTintList =
                android.content.res.ColorStateList.valueOf(palette.accentDark)
            gameLoadingProgress?.progressBackgroundTintList =
                android.content.res.ColorStateList.valueOf(palette.surface)
        }
    }

    private fun applySystemBarTheme() {
        window.statusBarColor = if (isDarkTheme) Color.rgb(20, 39, 75) else Color.rgb(185, 227, 248)
        window.navigationBarColor =
            if (isDarkTheme) Color.rgb(11, 21, 48) else Color.rgb(234, 247, 255)
        val lightBarFlags = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or
            View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val appearance = if (isDarkTheme) 0 else
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.decorView.windowInsetsController?.setSystemBarsAppearance(
                appearance,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
            )
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                if (isDarkTheme) window.decorView.systemUiVisibility and lightBarFlags.inv()
                else window.decorView.systemUiVisibility or lightBarFlags
        }
    }

    private fun scheduleThemeChange() {
        themeChangeRunnable?.let(mainHandler::removeCallbacks)
        val now = LocalDateTime.now()
        val nextHour = if (isNightTime()) DAY_THEME_START_HOUR else NIGHT_THEME_START_HOUR
        var nextChange = now.withHour(nextHour).withMinute(0).withSecond(0).withNano(0)
        if (!nextChange.isAfter(now)) nextChange = nextChange.plusDays(1)
        val delay = Duration.between(now, nextChange).toMillis().coerceAtLeast(1L)
        val task = Runnable {
            refreshThemeForCurrentTime()
            scheduleThemeChange()
        }
        themeChangeRunnable = task
        mainHandler.postDelayed(task, delay)
    }

    private fun restoreOrientation() {
        if (changedOrientationForGame) {
            requestedOrientation = previousOrientation
            changedOrientationForGame = false
        }
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private val ROUTE_URLS = listOf(
            "https://mk48.io/",
            "https://1.mk48.io/",
            "https://2.mk48.io/",
            "https://www.baidu.com/",
        )
        private const val BAIDU_TEST_ROUTE_INDEX = 3
        private const val AGREEMENT_PREFERENCES = "user_agreement"
        private const val AGREEMENT_ACCEPTED_VERSION_KEY = "accepted_version_code"
        private const val USER_AGREEMENT_ASSET = "user-agreement.md"
        private const val AGREEMENT_DELAY_MS = 5_000L
        private const val ANNOUNCEMENT_URL = "https://kj23qaq.github.io/mktoolsat/gg1.html"
        private const val ANNOUNCEMENT_TIMEOUT_MS = 15_000L
        private const val MAX_ANNOUNCEMENT_SIZE = 512 * 1024
        private const val VIRTUAL_BUTTONS_PREFERENCES = "virtual_buttons"
        private const val VIRTUAL_BUTTONS_ENABLED_KEY = "enabled"
        private const val VIRTUAL_BUTTON_CONFIGS_KEY = "configs"
        private const val DEFAULT_VIRTUAL_BUTTON_SIZE_DP = 64
        private const val MIN_VIRTUAL_BUTTON_SIZE_DP = 40
        private const val MAX_VIRTUAL_BUTTON_SIZE_DP = 128
        private const val VIRTUAL_BUTTON_SIZE_STEP_DP = 8
        private const val VIRTUAL_KEY_REPEAT_DELAY_MS = 500L
        private const val VIRTUAL_KEY_REPEAT_INTERVAL_MS = 50L
        private const val TABLET_MIN_WIDTH_DP = 600
        private const val DRAWER_WIDTH_DP = 280
        private const val PROMPT_WIDTH_DP = 360
        private const val PROMPT_CORNER_RADIUS_DP = 10
        private const val DIAGNOSTIC_MAX_LINES = 5_000
        private const val NIGHT_THEME_START_HOUR = 18
        private const val DAY_THEME_START_HOUR = 6
        private const val BACK_PRESS_WINDOW_MS = 2_000L
        private const val WEBGL_PREFERENCE_TIMEOUT_MS = 10_000L
        private const val GAME_LOAD_TIMEOUT_MS = 30_000L
        private const val PROGRESS_LOG_STEP = 10
        private const val LOADING_FADE_OUT_MS = 180L
        private const val ROUTE_MENU_ANIMATION_MS = 220L
        private const val DRAWER_ANIMATION_MS = 260L
        private const val PROMPT_IN_ANIMATION_MS = 360L
        private const val PROMPT_OUT_ANIMATION_MS = 420L
        private val DIAGNOSTIC_TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    }

    private data class ThemePalette(
        val background: Int,
        val surface: Int,
        val text: Int,
        val accentDark: Int,
        val muted: Int,
        val promptSurface: Int,
    ) {
        companion object {
            val DAY = ThemePalette(
                background = Color.rgb(234, 247, 255),
                surface = Color.rgb(185, 227, 248),
                text = Color.rgb(16, 59, 88),
                accentDark = Color.rgb(38, 135, 184),
                muted = Color.rgb(79, 116, 140),
                promptSurface = Color.rgb(248, 252, 255),
            )
            val NIGHT = ThemePalette(
                background = Color.rgb(11, 21, 48),
                surface = Color.rgb(20, 39, 75),
                text = Color.rgb(234, 241, 255),
                accentDark = Color.rgb(49, 94, 181),
                muted = Color.rgb(169, 184, 213),
                promptSurface = Color.rgb(23, 40, 74),
            )
        }
    }
}


package com.mktools

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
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
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.SlowScriptResponse
import org.mozilla.geckoview.WebRequestError
import org.mozilla.geckoview.WebExtension
import org.mozilla.geckoview.WebExtensionController
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter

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
    private var consoleToggleButton: TextView? = null
    private var consolePanel: LinearLayout? = null
    private var consoleLogContainer: LinearLayout? = null
    private var consoleScrollView: ScrollView? = null
    private var diagnosticLogText: TextView? = null
    private var diagnosticLogScrollView: ScrollView? = null
    private var diagnosticLogCount: TextView? = null
    private var consoleExtension: WebExtension? = null
    private val consoleLines = ArrayDeque<String>()
    private val diagnosticLines = ArrayDeque<String>()
    private var drawerView: View? = null
    private var drawerScrim: View? = null
    private var hangPromptView: View? = null
    private var pendingSlowScriptResponse: GeckoResult<SlowScriptResponse>? = null
    private var gameLoadTimeout: Runnable? = null
    private var extensionLoadTimeout: Runnable? = null
    private var gamePageUrl: String? = null
    private var lastLoggedProgressBucket = -1
    private var hasStartedGameNavigation = false
    private var hasStartedTargetPageLoad = false
    private var isDiagnosticsVisible = false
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
        palette = if (isDarkTheme) ThemePalette.NIGHT else ThemePalette.DAY
        window.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        applySystemBarTheme()
        showOptions()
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
        themeChangeRunnable?.let(mainHandler::removeCallbacks)
        themeChangeRunnable = null
        recordDiagnostic("INFO", "LIFECYCLE", "Activity paused")
        gameSession?.setActive(false)
        super.onPause()
    }

    @Deprecated("Use the system back dispatcher when migrating to AndroidX Activity.")
    override fun onBackPressed() {
        if (gameView != null) {
            if (consolePanel?.visibility == View.VISIBLE) {
                setConsoleVisible(false)
                return
            }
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

        if (isDiagnosticsVisible) {
            showOptions()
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
        recordDiagnostic("INFO", "LIFECYCLE", "Activity destroyed")
        super.onDestroy()
    }

    private fun showOptions(message: String? = null) {
        restoreOrientation()
        showSystemBars()
        isDiagnosticsVisible = false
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
        val menuButton = TextView(this).apply {
            text = "\u2630"
            textSize = 25f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            contentDescription = "打开侧边栏"
            setOnClickListener { toggleDrawer() }
        }
        toolbar.addView(menuButton, LinearLayout.LayoutParams(dp(48), dp(56)))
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
            setBackgroundColor(palette.accentDark)
            setOnClickListener { closeDrawer() }
        }
        drawer.addView(launchOption, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(52),
        ))
        val diagnosticsOption = TextView(this).apply {
            text = "日志"
            textSize = 17f
            gravity = Gravity.CENTER_VERTICAL
            setTextColor(palette.text)
            setPadding(dp(24), 0, dp(16), 0)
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
        isDiagnosticsVisible = true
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
        val backButton = TextView(this).apply {
            text = "‹"
            textSize = 32f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            contentDescription = "返回"
            isClickable = true
            setOnClickListener { showOptions() }
        }
        toolbar.addView(backButton, LinearLayout.LayoutParams(dp(44), dp(56)))
        diagnosticLogCount = label("日志 (${diagnosticLines.size})", 17f, palette.text, true)
        toolbar.addView(diagnosticLogCount, LinearLayout.LayoutParams(
            0,
            LinearLayout.LayoutParams.MATCH_PARENT,
            1f,
        ).apply {
            gravity = Gravity.CENTER_VERTICAL
        })
        val copyButton = consoleAction("复制").apply {
            setTextColor(palette.text)
            setOnClickListener { copyDiagnostics() }
        }
        toolbar.addView(copyButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(44),
        ))
        val clearButton = consoleAction("清空").apply {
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
                        val detail = "检测到长时间运行的脚本：${scriptFileName.take(CONSOLE_SOURCE_MAX_CHARS)}"
                        appendConsoleLine("warn", detail, scriptFileName, null)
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
                appendConsoleLine(
                    "error",
                    "Navigation failed (category=${error.category}, code=${error.code})",
                    failedUrl,
                    null,
                )
                if (isGameLoading) {
                    gameLoadingStatus?.text =
                        "页面请求失败（错误码 ${error.code}），请打开 JS 控制台查看详情"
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
                    appendConsoleLine(
                        "error",
                        "Page load finished unsuccessfully",
                        gamePageUrl.orEmpty(),
                        null,
                    )
                    gameLoadingStatus?.text =
                        "页面加载失败，请打开 JS 控制台查看网络错误"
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
        createGameConsoleOverlay(gameFrame)

        if (resources.configuration.smallestScreenWidthDp >= TABLET_MIN_WIDTH_DP) {
            previousOrientation = requestedOrientation
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            changedOrientationForGame = true
        }

        setContentView(gameFrame)
        fitContentWithinSystemBars(gameFrame)
        updateGameLoading(0, "正在启动游戏内核…")
        recordDiagnostic("INFO", "VIEW", "GeckoView attached; starting extension diagnostics")
        if (DISABLE_ALL_WEB_EXTENSIONS_FOR_TEST) {
            disableAllWebExtensionsAndStartNavigation(session)
        } else if (selectedRoute == BAIDU_TEST_ROUTE_INDEX) {
            recordDiagnostic("INFO", "EXTENSION", "Skipping diagnostics extension for Baidu test route")
            startGameNavigation(session)
        } else {
            installConsoleExtension(session)
        }
    }

    private fun disableAllWebExtensionsAndStartNavigation(session: GeckoSession) {
        val controller = (application as MktoolsApplication).geckoRuntime.webExtensionController
        recordDiagnostic("INFO", "EXTENSION", "Disabling all WebExtensions for compatibility test")
        controller.list().accept({ extensions ->
            runOnUiThread {
                if (session !== gameSession) return@runOnUiThread
                if (extensions == null) {
                    recordDiagnostic("ERROR", "EXTENSION", "WebExtension list returned no result")
                    gameLoadingStatus?.text = "无法读取 WebExtensions，请查看诊断日志"
                    return@runOnUiThread
                }
                recordDiagnostic("INFO", "EXTENSION", "Found ${extensions.size} WebExtensions")
                disableWebExtensionAtIndex(controller, extensions, 0, session)
            }
        }, { error ->
            runOnUiThread {
                if (session !== gameSession) return@runOnUiThread
                recordDiagnostic(
                    "ERROR",
                    "EXTENSION",
                    "Could not list WebExtensions: ${error?.javaClass?.simpleName}: ${error?.message}",
                )
                gameLoadingStatus?.text = "无法禁用 WebExtensions，请查看诊断日志"
            }
        })
    }

    private fun disableWebExtensionAtIndex(
        controller: WebExtensionController,
        extensions: List<WebExtension>,
        index: Int,
        session: GeckoSession,
    ) {
        if (session !== gameSession) return
        if (index >= extensions.size) {
            recordDiagnostic("INFO", "EXTENSION", "All WebExtensions disabled")
            startGameNavigation(session)
            return
        }

        val extension = extensions[index]
        controller.disable(extension, WebExtensionController.EnableSource.APP).accept({
            runOnUiThread {
                if (session !== gameSession) return@runOnUiThread
                recordDiagnostic("INFO", "EXTENSION", "Disabled WebExtension ${extension.id}")
                disableWebExtensionAtIndex(controller, extensions, index + 1, session)
            }
        }, { error ->
            runOnUiThread {
                if (session !== gameSession) return@runOnUiThread
                recordDiagnostic(
                    "ERROR",
                    "EXTENSION",
                    "Could not disable WebExtension ${extension.id}: " +
                        "${error?.javaClass?.simpleName}: ${error?.message}",
                )
                gameLoadingStatus?.text = "无法禁用全部 WebExtensions，请查看诊断日志"
            }
        })
    }

    private fun installConsoleExtension(session: GeckoSession) {
        val runtime = (application as MktoolsApplication).geckoRuntime
        recordDiagnostic("INFO", "EXTENSION", "Installing built-in diagnostics extension")
        val fallback = Runnable {
            if (session === gameSession && !hasStartedGameNavigation) {
                recordDiagnostic(
                    "WARN",
                    "EXTENSION",
                    "Extension setup exceeded ${EXTENSION_LOAD_TIMEOUT_MS}ms; starting page load without waiting",
                )
                startGameNavigation(session)
            }
        }
        extensionLoadTimeout = fallback
        mainHandler.postDelayed(fallback, EXTENSION_LOAD_TIMEOUT_MS)
        runtime.webExtensionController.ensureBuiltIn(CONSOLE_EXTENSION_URI, CONSOLE_EXTENSION_ID)
            .accept({ extension ->
                runOnUiThread {
                    if (session !== gameSession) return@runOnUiThread
                    if (extension == null) {
                        recordDiagnostic("ERROR", "EXTENSION", "Installation returned no extension")
                        appendConsoleLine(
                            "error",
                            "Console capture unavailable: extension installation returned no extension",
                            "",
                            null,
                        )
                    } else {
                        recordDiagnostic("INFO", "EXTENSION", "Built-in extension installed")
                        consoleExtension = extension
                        try {
                            extension.setMessageDelegate(object : WebExtension.MessageDelegate {
                                override fun onMessage(
                                    nativeApp: String,
                                    message: Any,
                                    sender: WebExtension.MessageSender,
                                ): GeckoResult<Any> {
                                    if (nativeApp == CONSOLE_NATIVE_APP && message is JSONObject) {
                                        if (sender.session != null && sender.session !== session) {
                                            return GeckoResult.fromValue(true)
                                        }
                                        handleExtensionMessage(message)
                                    }
                                    return GeckoResult.fromValue(true)
                                }
                            }, CONSOLE_NATIVE_APP)
                            recordDiagnostic("INFO", "EXTENSION", "Native message delegate attached")
                        } catch (error: RuntimeException) {
                            consoleExtension = null
                            recordDiagnostic(
                                "ERROR",
                                "EXTENSION",
                                "Message delegate setup failed: ${error.javaClass.simpleName}: ${error.message}",
                            )
                            appendConsoleLine(
                                "error",
                                "Console capture unavailable: ${error.message ?: "message delegate setup failed"}",
                                "",
                                null,
                            )
                        }
                    }
                    startGameNavigation(session)
                }
            }, { error ->
                runOnUiThread {
                    if (session !== gameSession) return@runOnUiThread
                    recordDiagnostic(
                        "ERROR",
                        "EXTENSION",
                        "Installation failed: ${error?.javaClass?.simpleName}: ${error?.message}",
                    )
                    appendConsoleLine(
                        "error",
                        "Console capture unavailable: ${error?.message ?: "extension installation failed"}",
                        "",
                        null,
                    )
                    startGameNavigation(session)
                }
            })
    }

    private fun startGameNavigation(session: GeckoSession) {
        if (session !== gameSession || hasStartedGameNavigation) return
        hasStartedGameNavigation = true
        extensionLoadTimeout?.let(mainHandler::removeCallbacks)
        extensionLoadTimeout = null
        val url = ROUTE_URLS[selectedRoute]
        gamePageUrl = url
        hasStartedTargetPageLoad = false
        recordDiagnostic("INFO", "NAV", "Calling loadUri($url)")
        scheduleGameLoadTimeout(session)
        session.loadUri(url)
    }

    private fun handleExtensionMessage(message: JSONObject) {
        when (message.optString("type")) {
            "console" -> appendConsoleMessage(message)
            "network" -> {
                val event = message.optString("event", "unknown")
                val requestId = message.optString("requestId", "-")
                val url = message.optString("url", "(missing URL)")
                val details = when (event) {
                    "start" -> "START ${message.optString("method")} ${message.optString("resourceType")} $url"
                    "complete" -> "COMPLETE status=${message.optInt("statusCode")} " +
                        "cache=${message.optBoolean("fromCache")} $url"
                    "error" -> "FAILED error=${message.optString("error")} $url"
                    "redirect" -> "REDIRECT status=${message.optInt("statusCode")} " +
                        "to=${message.optString("redirectUrl")} from=$url"
                    "headers" -> "RESPONSE status=${message.optInt("statusCode")} " +
                        "type=${message.optString("contentType")} $url"
                    else -> message.toString()
                }
                recordDiagnostic(
                    if (event == "error") "ERROR" else "INFO",
                    "HTTP",
                    "id=$requestId $details",
                )
            }
            "capability" -> recordDiagnostic(
                if (message.optBoolean("supported")) "INFO" else "WARN",
                "HTTP",
                message.optString("message", "webRequest API availability reported"),
            )
        }
    }

    private fun createGameConsoleOverlay(frame: FrameLayout) {
        consoleLines.clear()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            isClickable = true
            elevation = dp(12).toFloat()
            background = GradientDrawable().apply {
                setColor(Color.argb(238, 12, 16, 24))
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), Color.rgb(80, 105, 130))
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        header.addView(label("JavaScript 控制台", 14f, Color.WHITE, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        val clearButton = consoleAction("清空").apply {
            setOnClickListener {
                consoleLines.clear()
                consoleLogContainer?.removeAllViews()
            }
        }
        header.addView(clearButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(36),
        ))
        val closeButton = consoleAction("关闭").apply {
            setOnClickListener { setConsoleVisible(false) }
        }
        header.addView(closeButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            dp(36),
        ).apply {
            marginStart = dp(6)
        })
        panel.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(44),
        ))

        val logContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(8))
        }
        consoleLogContainer = logContainer
        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(logContainer, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        consoleScrollView = scrollView
        panel.addView(scrollView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            0,
            1f,
        ))
        consolePanel = panel
        frame.addView(panel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            minOf(dp(CONSOLE_PANEL_MAX_HEIGHT_DP), (resources.displayMetrics.heightPixels * 0.48f).toInt()),
            Gravity.TOP,
        ).apply {
            leftMargin = dp(8)
            rightMargin = dp(8)
            topMargin = dp(64)
        })

        val toggle = TextView(this).apply {
            text = "JS"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            contentDescription = "打开 JavaScript 控制台"
            background = GradientDrawable().apply {
                setColor(Color.argb(220, 22, 32, 46))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.rgb(92, 190, 235))
            }
            elevation = dp(10).toFloat()
            isClickable = true
            isFocusable = true
            setPadding(dp(14), 0, dp(14), 0)
            setOnClickListener { setConsoleVisible(consolePanel?.visibility != View.VISIBLE) }
        }
        consoleToggleButton = toggle
        frame.addView(toggle, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            dp(42),
            Gravity.TOP or Gravity.END,
        ).apply {
            topMargin = dp(12)
            marginEnd = dp(12)
        })
    }

    private fun consoleAction(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(Color.rgb(205, 220, 235))
            setPadding(dp(8), 0, dp(8), 0)
            isClickable = true
            isFocusable = true
        }

    private fun setConsoleVisible(visible: Boolean) {
        consolePanel?.visibility = if (visible) View.VISIBLE else View.GONE
        consoleToggleButton?.contentDescription =
            if (visible) "关闭 JavaScript 控制台" else "打开 JavaScript 控制台"
    }

    private fun appendConsoleMessage(message: JSONObject) {
        val level = message.optString("level", "log")
            .takeIf { it in CONSOLE_LEVELS }
            ?: "log"
        val text = message.optString("message", "(no message)").take(CONSOLE_MESSAGE_MAX_CHARS)
        val source = message.optString("source").take(CONSOLE_SOURCE_MAX_CHARS)
        val line = message.optInt("line", 0).takeIf { it > 0 }
        val capability = try {
            JSONObject(text).takeIf { it.optString("type") == "browser-capabilities" }
        } catch (_: org.json.JSONException) {
            null
        }
        if (capability != null) {
            recordDiagnostic("INFO", "CAPABILITY", capability.toString())
        }
        appendConsoleLine(level, text, source, line)
    }

    private fun appendConsoleLine(level: String, text: String, source: String, line: Int?) {
        val time = LocalTime.now().format(CONSOLE_TIME_FORMAT)
        val location = if (source.isNotBlank()) {
            "$source${line?.let { ":$it" }.orEmpty()} "
        } else {
            ""
        }
        val formatted = "$time [$level] $location$text"
        consoleLines.addLast(formatted)
        recordDiagnostic(level.uppercase(), "JS", "$location$text")
        if (consoleLines.size > CONSOLE_MAX_LINES) {
            consoleLines.removeFirst()
            consoleLogContainer?.takeIf { it.childCount > 0 }?.removeViewAt(0)
        }
        val color = when (level) {
            "error", "assert" -> Color.rgb(255, 125, 125)
            "warn", "warning" -> Color.rgb(255, 211, 112)
            "info" -> Color.rgb(126, 201, 255)
            else -> Color.rgb(225, 232, 240)
        }
        val row = TextView(this).apply {
            this.text = formatted
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(color)
            setTextIsSelectable(true)
            setPadding(0, dp(3), 0, dp(3))
        }
        consoleLogContainer?.addView(row)
        consoleScrollView?.post { consoleScrollView?.fullScroll(View.FOCUS_DOWN) }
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
        cancelGameLoadTimeout()
        extensionLoadTimeout?.let(mainHandler::removeCallbacks)
        extensionLoadTimeout = null
        hasStartedGameNavigation = false
        lastLoggedProgressBucket = -1
        pendingSlowScriptResponse?.complete(SlowScriptResponse.STOP)
        pendingSlowScriptResponse = null
        consoleExtension?.setMessageDelegate(null, CONSOLE_NATIVE_APP)
        consoleExtension = null
        consoleToggleButton = null
        consolePanel = null
        consoleLogContainer = null
        consoleScrollView = null
        consoleLines.clear()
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
                appendConsoleLine("error", detail, gamePageUrl.orEmpty(), null)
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
            showOptions()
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
        private const val DISABLE_ALL_WEB_EXTENSIONS_FOR_TEST = true
        private const val TABLET_MIN_WIDTH_DP = 600
        private const val DRAWER_WIDTH_DP = 280
        private const val PROMPT_WIDTH_DP = 360
        private const val PROMPT_CORNER_RADIUS_DP = 10
        private const val CONSOLE_PANEL_MAX_HEIGHT_DP = 360
        private const val CONSOLE_MAX_LINES = 250
        private const val DIAGNOSTIC_MAX_LINES = 5_000
        private const val CONSOLE_MESSAGE_MAX_CHARS = 4_000
        private const val CONSOLE_SOURCE_MAX_CHARS = 300
        private const val NIGHT_THEME_START_HOUR = 18
        private const val DAY_THEME_START_HOUR = 6
        private const val BACK_PRESS_WINDOW_MS = 2_000L
        private const val EXTENSION_LOAD_TIMEOUT_MS = 2_500L
        private const val WEBGL_PREFERENCE_TIMEOUT_MS = 10_000L
        private const val GAME_LOAD_TIMEOUT_MS = 30_000L
        private const val PROGRESS_LOG_STEP = 10
        private const val LOADING_FADE_OUT_MS = 180L
        private const val ROUTE_MENU_ANIMATION_MS = 220L
        private const val DRAWER_ANIMATION_MS = 260L
        private const val PROMPT_IN_ANIMATION_MS = 360L
        private const val PROMPT_OUT_ANIMATION_MS = 420L
        private const val CONSOLE_EXTENSION_URI =
            "resource://android/assets/web_extensions/console/"
        private const val CONSOLE_EXTENSION_ID = "console@mktools"
        private const val CONSOLE_NATIVE_APP = "com.mktools.console"
        private val CONSOLE_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
        private val DIAGNOSTIC_TIME_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
        private val CONSOLE_LEVELS = setOf(
            "log", "info", "warn", "error", "debug", "trace", "dir", "assert",
        )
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

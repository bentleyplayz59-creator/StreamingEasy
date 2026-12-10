package com.bentleyplayz.streambridge

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.view.Gravity
import android.widget.FrameLayout
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs

class SoundAlertsOverlayService : Service() {
    private var windowManager: WindowManager? = null
    private var alertView: WebView? = null
    private var alertLayoutParams: WindowManager.LayoutParams? = null
    private var previewFrame: FrameLayout? = null
    private var previewAlert: TextView? = null
    private var menuPanel: View? = null
    private var bubble: TextView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var statusText: TextView? = null
    private var enableButton: TextView? = null
    private var liveButton: TextView? = null
    private var micButton: TextView? = null
    private var breakButton: TextView? = null
    private var pageStatus = "Browser source is disabled"
    private var alertsEnabled = false
    private var overlayHidden = false
    private var overlayVisibilityButton: TextView? = null

    override fun onCreate() {
        super.onCreate()
        // Ensure upgrades cannot leave the old standalone M1 microphone bubble running.
        stopService(Intent(this, FloatingControlsService::class.java))
        isRunning = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        alertsEnabled = getPreferences().getBoolean(PREF_ENABLED, false)
        overlayHidden = getPreferences().getBoolean(PREF_OVERLAY_HIDDEN, false)
        allowAppAudioCapture()
        addControlBubble()
        if (alertsEnabled) enableBrowserSource()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_OPEN_MENU -> showMenu()
            ACTION_ENABLE -> enableBrowserSource()
            ACTION_DISABLE -> disableBrowserSource()
            ACTION_RELOAD -> reloadBrowserSource()
            ACTION_REFRESH -> refreshMenu()
        }
        return START_STICKY
    }

    private fun getPreferences() = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun allowAppAudioCapture() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
                // The Sound Alerts WebView is part of this app. Permit its eligible MEDIA playback
                // to be included by the MediaProjection audio capture used by MixAudioSource.
                audioManager.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_ALL)
            } catch (error: Exception) {
                Log.w(TAG, "Could not set the app playback-capture policy", error)
            }
        }
    }

    private fun addControlBubble() {
        if (bubble != null) return
        val view = TextView(this).apply {
            text = if (overlayHidden) "SHOW" else "SA"
            textSize = 17f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0xEE5426A8.toInt())
            setPadding(dp(15), dp(12), dp(15), dp(12))
            elevation = dp(8).toFloat()
            contentDescription = if (overlayHidden) "Show the hidden streaming overlay" else "Open Streaming Easy Sound Alerts controls. Drag to move."
        }
        bubble = view
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(18)
            y = dp(180)
        }
        bubbleParams = params
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragged = false
        view.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    dragged = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (downX - event.rawX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) dragged = true
                    if (dragged) {
                        params.x = (startX + dx).coerceAtLeast(0)
                        params.y = (startY + dy).coerceAtLeast(0)
                        try { windowManager?.updateViewLayout(view, params) } catch (_: Exception) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragged) {
                        if (overlayHidden) setOverlayHidden(false) else showMenu()
                    }
                    true
                }
                else -> true
            }
        }
        try {
            windowManager?.addView(view, params)
        } catch (error: Exception) {
            Log.e(TAG, "Could not add Sound Alerts control bubble", error)
        }
    }

    private fun enableBrowserSource() {
        if (alertView != null) {
            alertsEnabled = true
            getPreferences().edit().putBoolean(PREF_ENABLED, true).apply()
            pageStatus = "Browser page is loaded; waiting for an alert event."
            refreshMenu()
            return
        }

        val sourceUrl = getPreferences().getString(PREF_BROWSER_SOURCE_URL, null)?.trim().orEmpty()
        if (sourceUrl.isBlank()) {
            alertsEnabled = false
            getPreferences().edit().putBoolean(PREF_ENABLED, false).apply()
            pageStatus = "Add your own Sound Alerts browser-source URL in Streaming Easy first."
            refreshMenu()
            try {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(MainActivity.EXTRA_CONFIGURE_SOUND_ALERTS, true)
                })
            } catch (error: Exception) {
                Log.w(TAG, "Could not open browser-source settings", error)
            }
            return
        }

        alertsEnabled = true
        getPreferences().edit().putBoolean(PREF_ENABLED, true).apply()
        pageStatus = "Loading your Sound Alerts browser source…"

        val webView = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            isFocusable = false
            isFocusableInTouchMode = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                javaScriptCanOpenWindowsAutomatically = true
                cacheMode = WebSettings.LOAD_DEFAULT
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                    pageStatus = "Connecting to Sound Alerts…"
                    refreshMenu()
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    pageStatus = "Browser page loaded; waiting for an alert event. Audio capture is enabled."
                    view?.evaluateJavascript(
                        "document.documentElement.style.background='transparent';" +
                            "if(document.body){document.body.style.background='transparent';}",
                        null
                    )
                    refreshMenu()
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                    error: android.webkit.WebResourceError?
                ) {
                    if (request?.isForMainFrame == true) {
                        pageStatus = "Browser source failed to load · check connection and reload."
                        refreshMenu()
                    }
                    Log.w(TAG, "Sound Alerts WebView load error: " + (error?.description ?: "unknown"))
                }

                override fun onReceivedHttpError(
                    view: WebView?,
                    request: android.webkit.WebResourceRequest?,
                    errorResponse: android.webkit.WebResourceResponse?
                ) {
                    if (request?.isForMainFrame == true) {
                        pageStatus = "Sound Alerts returned HTTP " + (errorResponse?.statusCode ?: 0)
                        refreshMenu()
                    }
                }

                override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                    pageStatus = "Sound Alerts browser process stopped · enable the source to reconnect."
                    alertsEnabled = false
                    alertView = null
                    getPreferences().edit().putBoolean(PREF_ENABLED, false).apply()
                    try { windowManager?.removeView(view) } catch (_: Exception) {}
                    view?.destroy()
                    refreshMenu()
                    return true
                }
            }
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    if (newProgress < 100 && alertsEnabled) {
                        pageStatus = "Loading Sound Alerts browser source · $newProgress%"
                        refreshMenu()
                    }
                }

                override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                    Log.d(TAG, "Sound Alerts page: " + message.message())
                    return true
                }
            }
        }
        alertView = webView

        val metrics = resources.displayMetrics
        val savedSize = getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE).coerceIn(25, 60)
        val initialWidth = (metrics.widthPixels * savedSize / 100f).toInt().coerceAtLeast(dp(120))
        val params = WindowManager.LayoutParams(
            initialWidth,
            (initialWidth * 9f / 16f).toInt(),
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            applyAnchor(this, getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION)
            alpha = if (overlayHidden) 0f else 1f
        }
        alertLayoutParams = params

        try {
            windowManager?.addView(webView, params)
            webView.loadUrl(sourceUrl)
            // Keep the independent restore control above the browser window.
            bringControlBubbleToFront()
        } catch (error: Exception) {
            pageStatus = "Could not display the Sound Alerts browser source."
            Log.e(TAG, "Could not add Sound Alerts WebView", error)
            webView.destroy()
            alertView = null
            alertsEnabled = false
            getPreferences().edit().putBoolean(PREF_ENABLED, false).apply()
        }
        refreshMenu()
    }

    private fun disableBrowserSource() {
        alertsEnabled = false
        getPreferences().edit().putBoolean(PREF_ENABLED, false).apply()
        alertView?.let { view ->
            try {
                view.stopLoading()
                view.loadUrl("about:blank")
                windowManager?.removeView(view)
                view.destroy()
            } catch (error: Exception) {
                Log.w(TAG, "Error while disabling Sound Alerts source", error)
            }
        }
        alertView = null
        alertLayoutParams = null
        pageStatus = "Browser source is disabled."
        refreshMenu()
    }

    private fun bringControlBubbleToFront() {
        val view = bubble ?: return
        val params = bubbleParams ?: return
        try {
            // Re-add the independent control after the WebView so it remains visible and tappable.
            windowManager?.removeView(view)
            windowManager?.addView(view, params)
        } catch (error: Exception) {
            Log.w(TAG, "Could not raise the overlay restore control", error)
        }
    }

    private fun setOverlayHidden(hidden: Boolean) {
        overlayHidden = hidden
        bubble?.apply {
            text = if (hidden) "SHOW" else "SA"
            contentDescription = if (hidden) "Show the hidden streaming overlay" else "Open Streaming Easy Sound Alerts controls. Drag to move."
        }
        getPreferences().edit().putBoolean(PREF_OVERLAY_HIDDEN, hidden).apply()
        alertLayoutParams?.let { params ->
            params.alpha = if (hidden) 0f else 1f
            try {
                alertView?.let { windowManager?.updateViewLayout(it, params) }
            } catch (error: Exception) {
                Log.w(TAG, "Could not update Sound Alerts overlay visibility", error)
            }
        }
        pageStatus = if (hidden) {
            "Overlay hidden from the stream. Sound Alerts remains loaded."
        } else {
            "Overlay visible to the stream."
        }
        if (hidden) bringControlBubbleToFront()
        refreshMenu()
    }

    private fun reloadBrowserSource() {
        val view = alertView
        if (view == null) {
            enableBrowserSource()
        } else {
            pageStatus = "Refreshing Sound Alerts browser source…"
            view.reload()
            refreshMenu()
        }
    }

    private fun applyAnchor(params: WindowManager.LayoutParams, position: String) {
        val vertical = if (position.startsWith("bottom")) Gravity.BOTTOM else Gravity.TOP
        val horizontal = if (position.endsWith("left")) Gravity.LEFT else Gravity.RIGHT
        params.gravity = vertical or horizontal
        params.x = dp(12)
        params.y = dp(100)
    }

    private fun applyOverlayLayout(sizePercent: Int, position: String) {
        val size = sizePercent.coerceIn(25, 60)
        getPreferences().edit()
            .putInt(PREF_OVERLAY_SIZE, size)
            .putString(PREF_OVERLAY_POSITION, position)
            .apply()
        val view = alertView
        val params = alertLayoutParams
        if (view != null && params != null) {
            val width = (resources.displayMetrics.widthPixels * size / 100f).toInt().coerceAtLeast(dp(120))
            params.width = width
            params.height = (width * 9f / 16f).toInt()
            applyAnchor(params, position)
            try { windowManager?.updateViewLayout(view, params) }
            catch (error: Exception) { Log.w(TAG, "Could not update Sound Alerts overlay layout", error) }
        }
        updatePreview()
    }

    private fun showOverlayEditor() {
        if (menuPanel != null) hideMenu()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(0xF0182035.toInt())
            elevation = dp(12).toFloat()
        }
        val heading = TextView(this).apply {
            text = "SOUND ALERTS · LAYOUT"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(8))
        }
        val description = TextView(this).apply {
            text = "Choose how much of the stream the browser overlay can use, then choose a corner. Changes save automatically."
            textSize = 12f
            setTextColor(0xFFC8D4F0.toInt())
            setPadding(0, 0, 0, dp(10))
        }
        panel.addView(heading)
        panel.addView(description)

        previewFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF090F20.toInt())
            val frameParams = LinearLayout.LayoutParams(WindowManager.LayoutParams.MATCH_PARENT, dp(157))
            frameParams.bottomMargin = dp(10)
            layoutParams = frameParams
        }
        val previewLabel = TextView(this).apply {
            text = "16:9 STREAM PREVIEW"
            textSize = 10f
            setTextColor(0xFF9EADD0.toInt())
            setPadding(dp(7), dp(5), dp(7), dp(5))
        }
        previewFrame?.addView(previewLabel, FrameLayout.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.LEFT
        ))
        previewAlert = TextView(this).apply {
            text = "SOUND ALERT"
            textSize = 9f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setBackgroundColor(0xEE5426A8.toInt())
        }
        previewFrame?.addView(previewAlert)
        panel.addView(previewFrame)
        val currentSize = getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE)
        val currentPosition = getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION
        menuButton(panel, "Small · 25% width") { applyOverlayLayout(25, getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION) }
        menuButton(panel, "Medium · 40% width") { applyOverlayLayout(40, getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION) }
        menuButton(panel, "Large · 60% width") { applyOverlayLayout(60, getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION) }
        menuButton(panel, "Top left") { applyOverlayLayout(getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE), "top_left") }
        menuButton(panel, "Top right") { applyOverlayLayout(getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE), "top_right") }
        menuButton(panel, "Bottom left") { applyOverlayLayout(getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE), "bottom_left") }
        menuButton(panel, "Bottom right") { applyOverlayLayout(getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE), "bottom_right") }
        menuButton(panel, "Reset layout") { applyOverlayLayout(DEFAULT_OVERLAY_SIZE, DEFAULT_OVERLAY_POSITION) }
        menuButton(panel, "Done") { hideMenu() }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
            addView(panel)
        }
        val params = WindowManager.LayoutParams(
            dp(310), WindowManager.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = dp(240)
        }
        menuPanel = scroll
        try {
            windowManager?.addView(scroll, params)
            previewFrame?.post { updatePreview() }
            // Keep the currently selected values visible in the preview when the editor opens.
            applyOverlayLayout(currentSize, currentPosition)
        } catch (error: Exception) {
            menuPanel = null
            previewFrame = null
            previewAlert = null
            Log.e(TAG, "Could not show Sound Alerts layout editor", error)
        }
    }

    private fun updatePreview() {
        val frame = previewFrame ?: return
        val alert = previewAlert ?: return
        val size = getPreferences().getInt(PREF_OVERLAY_SIZE, DEFAULT_OVERLAY_SIZE).coerceIn(25, 60)
        val position = getPreferences().getString(PREF_OVERLAY_POSITION, DEFAULT_OVERLAY_POSITION) ?: DEFAULT_OVERLAY_POSITION
        val width = (frame.width * size / 100f).toInt().coerceAtLeast(dp(35))
        val height = (width * 9f / 16f).toInt().coerceAtLeast(dp(20))
        val gravity = (if (position.startsWith("bottom")) Gravity.BOTTOM else Gravity.TOP) or
            (if (position.endsWith("left")) Gravity.LEFT else Gravity.RIGHT)
        val margin = dp(6)
        val params = FrameLayout.LayoutParams(width, height, gravity).apply {
            leftMargin = margin
            rightMargin = margin
            topMargin = margin
            bottomMargin = margin
        }
        alert.layoutParams = params
    }

    private fun showMenu() {
        if (menuPanel != null) {
            hideMenu()
            return
        }

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(0xF0182035.toInt())
            elevation = dp(12).toFloat()
        }
        val heading = TextView(this).apply {
            text = "STREAM BRIDGE  ·  SOUND ALERTS"
            textSize = 15f
            setTextColor(Color.WHITE)
            setPadding(0, 0, 0, dp(10))
        }
        statusText = TextView(this).apply {
            textSize = 12f
            setTextColor(0xFFC8D4F0.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        panel.addView(heading)
        panel.addView(statusText)

        enableButton = menuButton(panel, if (alertsEnabled) "Disable Sound Alerts" else "Enable Sound Alerts") {
            if (alertsEnabled) disableBrowserSource() else enableBrowserSource()
            refreshMenu()
        }
        menuButton(panel, "Set browser-source URL") {
            try {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    putExtra(MainActivity.EXTRA_CONFIGURE_SOUND_ALERTS, true)
                })
            } catch (error: Exception) {
                Log.w(TAG, "Could not open browser-source settings", error)
            }
        }
        menuButton(panel, "Reload browser source") { reloadBrowserSource() }
        overlayVisibilityButton = menuButton(panel, if (overlayHidden) "Show overlay to stream" else "Hide overlay from stream") {
            setOverlayHidden(!overlayHidden)
        }
        menuButton(panel, "Customize overlay size & position") {
            hideMenu()
            showOverlayEditor()
        }
        liveButton = menuButton(panel, if (StreamState.isStreaming || StreamState.isConnecting) "Stop streaming" else "Go live") {
            if (StreamState.isStreaming || StreamState.isConnecting) {
                stopService(Intent(this, StreamCaptureService::class.java))
                StreamState.isStreaming = false
                StreamState.isConnecting = false
                refreshMenu()
            } else {
                // Use a transparent, isolated permission activity so the StreamBridge home screen
                // does not replace the game/app the user is currently using.
                val intent = Intent(this, CapturePermissionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    startActivity(intent)
                } catch (error: Exception) {
                    Log.e(TAG, "Could not open screen-capture permission prompt", error)
                    pageStatus = "Could not open Android screen-capture permission. Open StreamBridge once and try again."
                    refreshMenu()
                }
            }
        }
        breakButton = menuButton(panel, if (StreamState.isBreakScreenActive) "End We’ll Be Right Back screen" else "Show We’ll Be Right Back screen") {
            if (!StreamState.isStreaming) {
                pageStatus = "Start streaming before showing the break screen."
                refreshMenu()
            } else {
                val active = !StreamState.isBreakScreenActive
                StreamState.isBreakScreenActive = active
                startService(Intent(this, StreamCaptureService::class.java).apply {
                    action = StreamCaptureService.ACTION_SET_BREAK_SCREEN
                    putExtra(StreamCaptureService.EXTRA_BREAK_SCREEN_ACTIVE, active)
                })
                refreshMenu()
            }
        }
        micButton = menuButton(panel, if (StreamState.microphoneMuted) "Unmute microphone" else "Mute microphone") {
            StreamState.microphoneMuted = !StreamState.microphoneMuted
            if (StreamState.isStreaming || StreamState.isConnecting) {
                startService(Intent(this, StreamCaptureService::class.java).apply {
                    action = StreamCaptureService.ACTION_SET_MIC_MUTED
                    putExtra(StreamCaptureService.EXTRA_MUTED, StreamState.microphoneMuted)
                })
            }
            refreshMenu()
        }
        menuButton(panel, "Open Sound Alerts dashboard") {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SOUND_ALERTS_DASHBOARD))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (error: Exception) {
                Log.w(TAG, "Could not open Sound Alerts dashboard", error)
            }
        }
        menuButton(panel, "Hide controls") { hideMenu() }
        menuButton(panel, "Close overlay · remove from screen") {
            // Stop the complete overlay service: remove the SA bubble, menu, and browser source.
            stopSelf()
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.TRANSPARENT)
            addView(panel)
        }
        val params = WindowManager.LayoutParams(
            dp(310),
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(12)
            y = dp(240)
        }
        menuPanel = scroll
        try {
            windowManager?.addView(scroll, params)
            refreshMenu()
        } catch (error: Exception) {
            menuPanel = null
            Log.e(TAG, "Could not show Sound Alerts menu", error)
        }
    }

    private fun menuButton(panel: LinearLayout, label: String, action: () -> Unit): TextView {
        val button = TextView(this).apply {
            text = label
            textSize = 14f
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(48)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFF303D5A.toInt())
            isClickable = true
            isFocusable = false
            setOnClickListener { action() }
        }
        val params = LinearLayout.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(7) }
        panel.addView(button, params)
        return button
    }

    private fun refreshMenu() {
        if (menuPanel == null) return
        val streamStatus = when {
            StreamState.isStreaming -> "Live"
            StreamState.isConnecting -> "Connecting"
            else -> "Offline"
        }
        statusText?.text = buildString {
            append("Browser source: ")
            append(if (alertsEnabled) "Enabled" else "Disabled")
            append("\n")
            append(pageStatus)
            append("\nStream: ")
            append(streamStatus)
            append("\nMicrophone: ")
            append(if (StreamState.microphoneMuted) "Muted" else "On")
            append("\nBreak screen: ")
            append(if (StreamState.isBreakScreenActive) "Shown to viewers" else "Off")
            append("\nA loaded page does not confirm an alert was played.")
        }
        enableButton?.text = if (alertsEnabled) "Disable Sound Alerts" else "Enable Sound Alerts"
        liveButton?.text = if (StreamState.isStreaming || StreamState.isConnecting) "Stop streaming" else "Go live"
        micButton?.text = if (StreamState.microphoneMuted) "Unmute microphone" else "Mute microphone"
        breakButton?.text = if (StreamState.isBreakScreenActive) "End We’ll Be Right Back screen" else "Show We’ll Be Right Back screen"
        overlayVisibilityButton?.text = if (overlayHidden) "Show overlay to stream" else "Hide overlay from stream"
    }

    private fun hideMenu() {
        menuPanel?.let {
            try { windowManager?.removeView(it) } catch (_: Exception) {}
        }
        menuPanel = null
        previewFrame = null
        previewAlert = null
        statusText = null
        enableButton = null
        liveButton = null
        micButton = null
        breakButton = null
        overlayVisibilityButton = null
    }

    private fun overlayType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        hideMenu()
        bubble?.let { try { windowManager?.removeView(it) } catch (_: Exception) {} }
        bubble = null
        bubbleParams = null
        disableBrowserSource()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        @Volatile var isRunning: Boolean = false
            private set

        const val ACTION_OPEN_MENU = "com.bentleyplayz.streambridge.SOUND_ALERTS_MENU"
        const val ACTION_ENABLE = "com.bentleyplayz.streambridge.SOUND_ALERTS_ENABLE"
        const val ACTION_DISABLE = "com.bentleyplayz.streambridge.SOUND_ALERTS_DISABLE"
        const val ACTION_RELOAD = "com.bentleyplayz.streambridge.SOUND_ALERTS_RELOAD"
        const val ACTION_REFRESH = "com.bentleyplayz.streambridge.SOUND_ALERTS_REFRESH"
        private const val TAG = "SoundAlertsOverlay"
        private const val PREFS_NAME = "sound_alerts"
        private const val PREF_ENABLED = "enabled"
        private const val PREF_BROWSER_SOURCE_URL = "browser_source_url"
        private const val PREF_OVERLAY_SIZE = "overlay_size_percent"
        private const val PREF_OVERLAY_POSITION = "overlay_position"
        private const val PREF_OVERLAY_HIDDEN = "overlay_hidden"
        private const val DEFAULT_OVERLAY_SIZE = 30
        private const val DEFAULT_OVERLAY_POSITION = "top_right"
        private const val SOUND_ALERTS_DASHBOARD = "https://dashboard.soundalerts.com/"
    }
}

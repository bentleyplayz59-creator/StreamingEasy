package com.bentleyplayz.streambridge

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var connectionSummary: TextView
    private val projectionRequestCode = 4101
    private val permissionRequestCode = 4102
    private var connectionDialogVisible = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Remove the legacy standalone microphone bubble; Sound Alerts owns the unified controls.
        stopService(Intent(this, FloatingControlsService::class.java))
        buildHomeScreen()
        refreshStatus()
        if (intent?.action == ACTION_START_STREAM) window.decorView.post { beginCaptureAuthorization() }
        if (intent?.getBooleanExtra(EXTRA_CONFIGURE_SOUND_ALERTS, false) == true) {
            window.decorView.post { showSoundAlertsUrlSetup() }
        }
        if (intent?.getBooleanExtra(EXTRA_CONFIGURE_SOUND_ALERTS, false) != true && hasRequiredRuntimePermissions() && !SecureStreamKeyStore(this).hasKey()) {
            window.decorView.post { showConnectionSetup() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.action) {
            ACTION_START_STREAM -> beginCaptureAuthorization()
            ACTION_STOP_STREAM -> {
                stopService(Intent(this, StreamCaptureService::class.java))
                StreamState.isStreaming = false
                refreshStatus("Stream stopped.")
            }
        }
        if (intent.getBooleanExtra(EXTRA_CONFIGURE_SOUND_ALERTS, false)) showSoundAlertsUrlSetup()
    }

    private fun buildHomeScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(34), dp(24), dp(24))
            setBackgroundColor(0xFF090F20.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val heading = TextView(this).apply {
            text = "STREAMING 101"
            textSize = 27f
            letterSpacing = 0.12f
            setTextColor(0xFFF4F6FF.toInt())
            gravity = Gravity.CENTER
        }
        val subtitle = TextView(this).apply {
            text = "Mobile gameplay streaming · Twitch"
            textSize = 14f
            setTextColor(0xFF9EADD0.toInt())
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(24))
        }
        status = TextView(this).apply {
            textSize = 14f
            setTextColor(0xFFD9E3FF.toInt())
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setBackgroundColor(0xFF151F39.toInt())
        }
        connectionSummary = TextView(this).apply {
            textSize = 13f
            setTextColor(0xFFB7C6E8.toInt())
            setPadding(dp(4), dp(16), dp(4), dp(16))
        }

        content.addView(heading, matchWrap())
        content.addView(subtitle, matchWrap())
        content.addView(status, matchWrap())
        content.addView(connectionSummary, matchWrap())
        content.addView(actionButton("Set up Android permissions") { setupPermissions() })
        content.addView(actionButton("Set up Twitch connection") { showConnectionSetup() })
        content.addView(actionButton("Set Sound Alerts browser-source URL") { showSoundAlertsUrlSetup() })
        content.addView(actionButton("Sound Alerts & overlay controls") { enableSoundAlertsOverlay() })
        content.addView(actionButton("Start streaming") { beginCaptureAuthorization() })
        content.addView(actionButton("Stop streaming") {
            stopService(Intent(this, StreamCaptureService::class.java))
            refreshStatus("Capture service stopped.")
        })
        val note = TextView(this).apply {
            text = "Streaming Easy captures your screen, microphone, and eligible game audio and sends them to Twitch. Game-audio capture depends on the game allowing Android playback capture. Set your own Sound Alerts browser-source URL in settings."
            textSize = 12f
            setTextColor(0xFF8494B8.toInt())
            setPadding(0, dp(22), 0, dp(10))
        }
        content.addView(note, matchWrap())
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        setContentView(root)
    }

    private fun actionButton(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setOnClickListener { action() }
            val params = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            params.topMargin = dp(10)
            layoutParams = params
        }

    private fun setupPermissions() {
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), permissionRequestCode)
            refreshStatus("Grant the requested permissions. The Twitch connection screen opens after the required permissions are granted.")
        } else {
            refreshStatus("Required runtime permissions are ready.")
            showConnectionSetup()
        }
    }

    private fun hasRequiredRuntimePermissions(): Boolean {
        val microphoneGranted =
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        return microphoneGranted && notificationsGranted
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == permissionRequestCode) {
            if (hasRequiredRuntimePermissions()) {
                refreshStatus("Permissions are ready. Set up your Twitch connection next.")
                showConnectionSetup()
            } else {
                refreshStatus("A required permission was not granted. You can review permissions in Android Settings.")
            }
        }
    }

    private fun showConnectionSetup() {
        if (connectionDialogVisible) return
        connectionDialogVisible = true

        val settings = getSharedPreferences("stream_connection", Context.MODE_PRIVATE)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), 0)
        }
        val intro = TextView(this).apply {
            text = "Please set up your Twitch connection. The server is prefilled; paste your private Twitch stream key in the field below."
            textSize = 14f
            setTextColor(0xFF26324B.toInt())
            setPadding(0, 0, 0, dp(12))
        }
        val serverLabel = TextView(this).apply {
            text = "RTMP server"
            textSize = 13f
        }
        val serverInput = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setText(settings.getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER)
            textSize = 14f
        }
        val keyLabel = TextView(this).apply {
            text = "Twitch stream key"
            textSize = 13f
            setPadding(0, dp(12), 0, 0)
        }
        val keyInput = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = "Paste YOUR_STREAM_KEY here"
            textSize = 14f
        }
        val existingKey = SecureStreamKeyStore(this).hasKey()
        if (existingKey) {
            keyInput.hint = "Saved securely · enter a new key to replace it"
        }
        val warning = TextView(this).apply {
            text = "Never share this key or show it on stream. Streaming Easy stores it encrypted on this device and does not display it in status messages."
            textSize = 12f
            setTextColor(0xFF68758D.toInt())
            setPadding(0, dp(10), 0, 0)
        }
        panel.addView(intro)
        panel.addView(serverLabel)
        panel.addView(serverInput, matchWrap())
        panel.addView(keyLabel)
        panel.addView(keyInput, matchWrap())
        panel.addView(warning)

        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Connect to Twitch")
            .setView(panel)
            .setPositiveButton("Save connection", null)
            .setNegativeButton("Not now", null)
            .create()
        dialog.setOnDismissListener { connectionDialogVisible = false }
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val server = serverInput.text.toString().trim().trimEnd('/')
                val newKey = keyInput.text.toString().trim()
                if (!server.startsWith("rtmp://") && !server.startsWith("rtmps://")) {
                    serverInput.error = "Enter a valid RTMP or RTMPS server URL"
                    return@setOnClickListener
                }
                if (newKey.isBlank() && !existingKey) {
                    keyInput.error = "Paste your Twitch stream key"
                    return@setOnClickListener
                }
                try {
                    if (newKey.isNotBlank()) SecureStreamKeyStore(this).save(newKey)
                    settings.edit().putString(KEY_SERVER, "$server/").apply()
                    refreshStatus("Twitch connection details saved. The stream key is encrypted on this device.")
                    dialog.dismiss()
                } catch (_: Exception) {
                    keyInput.error = "Could not securely save the key. Please try again."
                }
            }
        }
        dialog.show()
    }

    private fun beginCaptureAuthorization() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            setupPermissions()
            return
        }
        if (!SecureStreamKeyStore(this).hasKey()) {
            showConnectionSetup()
            return
        }
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(manager.createScreenCaptureIntent(), projectionRequestCode)
    }

    @Deprecated("Uses the platform activity-result callback for broad API compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == projectionRequestCode) {
            if (resultCode == RESULT_OK && data != null) {
                val streamKey = SecureStreamKeyStore(this).read()
                if (streamKey.isNullOrBlank()) {
                    refreshStatus("Your Twitch stream key is missing. Set up the connection first.")
                    showConnectionSetup()
                    return
                }
                val server = getSharedPreferences("stream_connection", Context.MODE_PRIVATE)
                    .getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
                val serviceIntent = Intent(this, StreamCaptureService::class.java).apply {
                    putExtra(StreamCaptureService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(StreamCaptureService.EXTRA_PROJECTION_DATA, data)
                    putExtra(StreamCaptureService.EXTRA_STREAM_URL, "${server.trimEnd('/')}/$streamKey")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
                else startService(serviceIntent)
                refreshStatus("Starting Twitch stream with screen video, game audio, and microphone.")
            } else {
                refreshStatus("Screen capture was not authorized.")
            }
        }
    }

    private fun showSoundAlertsUrlSetup() {
        val preferences = getSharedPreferences("sound_alerts", Context.MODE_PRIVATE)
        val input = EditText(this).apply {
            setSingleLine(true)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://source.soundalerts.com/alert/..."
            setText(preferences.getString("browser_source_url", "") ?: "")
            textSize = 14f
        }
        val help = TextView(this).apply {
            text = "Paste the browser-source URL from your own Sound Alerts dashboard. It is saved only on this device."
            textSize = 13f
            setTextColor(0xFF68758D.toInt())
            setPadding(0, 0, 0, dp(10))
        }
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(10), dp(22), 0)
            addView(help)
            addView(input, matchWrap())
        }
        val dialog = android.app.AlertDialog.Builder(this)
            .setTitle("Sound Alerts browser source")
            .setView(panel)
            .setPositiveButton("Save URL", null)
            .setNeutralButton("Clear", null)
            .setNegativeButton("Cancel", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val value = input.text.toString().trim()
                val parsed = runCatching { Uri.parse(value) }.getOrNull()
                if (parsed?.scheme != "https" || parsed.host.isNullOrBlank()) {
                    input.error = "Enter a valid HTTPS browser-source URL"
                    return@setOnClickListener
                }
                preferences.edit().putString("browser_source_url", value).putBoolean("enabled", false).apply()
                refreshStatus("Your Sound Alerts browser-source URL was saved on this device.")
                dialog.dismiss()
            }
            dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                preferences.edit().remove("browser_source_url").putBoolean("enabled", false).apply()
                refreshStatus("The saved Sound Alerts browser-source URL was cleared.")
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun enableSoundAlertsOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            refreshStatus("Allow Streaming Easy to display over other apps, then enable Sound Alerts again.")
            return
        }
        startService(Intent(this, SoundAlertsOverlayService::class.java).apply {
            action = SoundAlertsOverlayService.ACTION_OPEN_MENU
        })
        refreshStatus("Sound Alerts controls opened. Use the floating menu to enable the browser source or go live.")
    }

    private fun refreshStatus(message: String? = null) {
        if (!::status.isInitialized) return
        if (message != null) status.text = message
        else status.text = if (hasRequiredRuntimePermissions()) {
            "Permissions: ready"
        } else {
            "Permissions: setup required"
        }
        if (::connectionSummary.isInitialized) {
            val server = getSharedPreferences("stream_connection", Context.MODE_PRIVATE)
                .getString(KEY_SERVER, DEFAULT_SERVER) ?: DEFAULT_SERVER
            connectionSummary.text = if (SecureStreamKeyStore(this).hasKey()) {
                "Connection configured\nServer: $server\nStream key: saved securely"
            } else {
                "Connection not configured\nServer preset: $server"
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
    )

    companion object {
        const val EXTRA_CONFIGURE_SOUND_ALERTS = "com.bentleyplayz.streambridge.CONFIGURE_SOUND_ALERTS"
        const val ACTION_START_STREAM = "com.bentleyplayz.streambridge.START_STREAM"
        const val ACTION_STOP_STREAM = "com.bentleyplayz.streambridge.STOP_STREAM"
        private const val DEFAULT_SERVER = "rtmp://live-jfk.twitch.tv/app/"
        private const val KEY_SERVER = "rtmp_server"
    }
}

package com.bentleyplayz.streambridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import com.pedro.common.ConnectChecker
import com.pedro.encoder.input.gl.render.filters.ViewFilterRender
import com.pedro.encoder.input.sources.audio.MixAudioSource
import com.pedro.encoder.input.sources.video.ScreenSource
import com.pedro.library.rtmp.RtmpStream

class StreamCaptureService : Service() {
    private var projection: MediaProjection? = null
    private var stream: RtmpStream? = null
    private var mixedAudio: MixAudioSource? = null
    private var breakScreenFilter: ViewFilterRender? = null
    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Twitch streaming", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_SET_BREAK_SCREEN) {
            val active = intent.getBooleanExtra(EXTRA_BREAK_SCREEN_ACTIVE, false)
            StreamState.isBreakScreenActive = active
            applyBreakScreen(active)
            notifyOverlay()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_SET_MIC_MUTED) {
            val muted = intent.getBooleanExtra(EXTRA_MUTED, false)
            StreamState.microphoneMuted = muted
            mixedAudio?.microphoneVolume = if (muted) 0f else DEFAULT_MIC_VOLUME
            if (stream != null) updateNotification(if (muted) "Live · microphone muted" else "Live · microphone on")
            notifyOverlay()
            return START_NOT_STICKY
        }
        if (stream != null) {
            updateNotification("A stream is already active")
            return START_NOT_STICKY
        }
        StreamState.isConnecting = true
        notifyOverlay()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                buildNotification("Preparing screen, game audio, and microphone"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, buildNotification("Preparing stream"))
        }
        acquireStreamingLocks()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        val projectionData = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_PROJECTION_DATA)
        }
        val streamUrl = intent?.getStringExtra(EXTRA_STREAM_URL)
        if (resultCode == 0 || projectionData == null || streamUrl.isNullOrBlank()) {
            updateNotification("Missing screen permission or Twitch connection")
            StreamState.isConnecting = false
            notifyOverlay()
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startTwitchStream(resultCode, projectionData, streamUrl)
        } catch (error: Exception) {
            Log.e(TAG, "Unable to start streaming pipeline", error)
            updateNotification("Stream setup failed: ${error.javaClass.simpleName}")
            StreamState.isConnecting = false
            notifyOverlay()
            releaseMedia()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startTwitchStream(resultCode: Int, data: Intent, streamUrl: String) {
        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mediaProjection = requireNotNull(manager.getMediaProjection(resultCode, data)) {
            "Android did not return a screen-capture session"
        }
        projection = mediaProjection

        val screenSource = ScreenSource(this, mediaProjection)
        val audioSource = MixAudioSource(mediaProjection).apply {
            microphoneVolume = if (StreamState.microphoneMuted) 0f else DEFAULT_MIC_VOLUME
            internalVolume = 1f
        }
        mixedAudio = audioSource

        val metrics = resources.displayMetrics
        val scale = minOf(1f, 1280f / maxOf(metrics.widthPixels, metrics.heightPixels).toFloat())
        val width = ((metrics.widthPixels * scale).toInt().coerceAtLeast(2) / 2) * 2
        val height = ((metrics.heightPixels * scale).toInt().coerceAtLeast(2) / 2) * 2

        val rtmp = RtmpStream(this, object : ConnectChecker {
            override fun onConnectionStarted(url: String) {
                StreamState.isConnecting = true
                StreamState.isStreaming = false
                updateNotification("Connecting to Twitch")
                notifyOverlay()
            }
            override fun onConnectionSuccess() {
                StreamState.isConnecting = false
                StreamState.isStreaming = true
                updateNotification("Live on Twitch · game audio, microphone, and alerts source active")
                notifyOverlay()
            }
            override fun onConnectionFailed(reason: String) {
                StreamState.isConnecting = false
                StreamState.isStreaming = false
                updateNotification("Twitch connection failed: ${reason.take(100)}")
                notifyOverlay()
                stopSelf()
            }
            override fun onDisconnect() {
                StreamState.isConnecting = false
                StreamState.isStreaming = false
                updateNotification("Twitch stream disconnected")
                notifyOverlay()
            }
            override fun onAuthError() {
                StreamState.isConnecting = false
                StreamState.isStreaming = false
                updateNotification("Twitch rejected the stream key")
                notifyOverlay()
                stopSelf()
            }
            override fun onAuthSuccess() {
                updateNotification("Twitch authentication accepted")
            }
            override fun onNewBitrate(bitrate: Long) {}
        }, screenSource, audioSource)

        check(rtmp.prepareVideo(width, height, 3_500_000, 30, 2, 0)) {
            "This device could not prepare the screen video encoder"
        }
        check(rtmp.prepareAudio(44_100, true, 128 * 1024, true, true)) {
            "This device could not prepare the mixed audio encoder"
        }
        stream = rtmp
        rtmp.startStream(streamUrl)
        updateNotification("Connecting to Twitch · screen, game audio, and mic")
    }

    private fun applyBreakScreen(active: Boolean) {
        val currentStream = stream ?: return
        val gl = currentStream.getGlInterface()
        if (!active) {
            breakScreenFilter?.let { gl.removeFilter(it) }
            breakScreenFilter = null
            return
        }
        if (breakScreenFilter != null) return

        val size = gl.encoderSize
        val width = size.x.coerceAtLeast(2)
        val height = size.y.coerceAtLeast(2)
        val root = FrameLayout(this).apply {
            // Fully opaque so gameplay cannot remain visible behind the BRB message.
            setBackgroundColor(Color.rgb(5, 10, 24))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(24, 24, 24, 24)
        }
        val title = TextView(this).apply {
            text = "WE’LL BE RIGHT BACK"
            textSize = 34f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(8f, 0f, 2f, Color.BLACK)
        }
        val subtitle = TextView(this).apply {
            text = "STREAM RESUMING SHORTLY"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(0xFFD7E2F7.toInt())
            setPadding(0, 18, 0, 0)
        }
        content.addView(title, LinearLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        content.addView(subtitle, LinearLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ))
        root.addView(content, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))
        root.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, width, height)

        val filter = ViewFilterRender().apply { view = root }
        gl.addFilter(filter)
        breakScreenFilter = filter
    }

    private fun buildNotification(message: String): Notification =
        Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("BentleyPlayz Stream Bridge")
            .setContentText(message)
            .setSmallIcon(android.R.drawable.presence_video_online)
            .setOngoing(true)
            .build()

    private fun updateNotification(message: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(message))
    }

    private fun notifyOverlay() {
        if (!SoundAlertsOverlayService.isRunning) return
        try {
            startService(Intent(this, SoundAlertsOverlayService::class.java).apply {
                action = SoundAlertsOverlayService.ACTION_REFRESH
            })
        } catch (error: Exception) {
            Log.w(TAG, "Could not refresh Sound Alerts overlay status", error)
        }
    }

    private fun acquireStreamingLocks() {
        if (cpuWakeLock?.isHeld != true) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            cpuWakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "StreamBridge:CaptureCpu").apply {
                setReferenceCounted(false)
                acquire()
            }
        }
        if (wifiLock?.isHeld != true) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            @Suppress("DEPRECATION")
            wifiLock = wm.createWifiLock(
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                else WifiManager.WIFI_MODE_FULL_HIGH_PERF,
                "StreamBridge:StreamingWifi"
            ).apply {
                setReferenceCounted(false)
                acquire()
            }
        }
    }

    private fun releaseStreamingLocks() {
        cpuWakeLock?.let { if (it.isHeld) it.release() }
        cpuWakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun releaseMedia() {
        breakScreenFilter?.let { filter ->
            try { stream?.getGlInterface()?.removeFilter(filter) } catch (error: Exception) {
                Log.w(TAG, "Could not remove break-screen filter", error)
            }
        }
        breakScreenFilter = null
        StreamState.isBreakScreenActive = false
        try {
            stream?.release()
        } catch (error: Exception) {
            Log.w(TAG, "Error while releasing stream resources", error)
        }
        stream = null
        StreamState.isStreaming = false
        StreamState.isConnecting = false
        mixedAudio = null
        try {
            projection?.stop()
        } catch (_: Exception) {}
        projection = null
        notifyOverlay()
    }

    override fun onDestroy() {
        releaseMedia()
        releaseStreamingLocks()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val EXTRA_RESULT_CODE = "projection_result_code"
        const val EXTRA_PROJECTION_DATA = "projection_data"
        const val EXTRA_STREAM_URL = "stream_url"
        const val ACTION_SET_MIC_MUTED = "com.bentleyplayz.streambridge.SET_MIC_MUTED"
        const val ACTION_SET_BREAK_SCREEN = "com.bentleyplayz.streambridge.SET_BREAK_SCREEN"
        const val EXTRA_BREAK_SCREEN_ACTIVE = "break_screen_active"
        const val EXTRA_MUTED = "microphone_muted"
        private const val DEFAULT_MIC_VOLUME = 1f
        private const val TAG = "StreamCaptureService"
        private const val CHANNEL_ID = "stream_capture"
        private const val NOTIFICATION_ID = 4100
    }
}

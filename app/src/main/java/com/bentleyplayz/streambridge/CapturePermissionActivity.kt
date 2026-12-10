package com.bentleyplayz.streambridge

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * Transparent permission handoff launched by the Sound Alerts overlay.
 *
 * It deliberately has no app UI: Android's own MediaProjection approval is shown,
 * then the streaming foreground service starts and this activity closes. Its
 * empty task affinity keeps it separate from the existing StreamBridge home task,
 * so finishing returns the user to the game/app they were using.
 */
class CapturePermissionActivity : Activity() {
    private val projectionRequestCode = 5201
    private val permissionRequestCode = 5202
    private var permissionFlowStarted = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setBackgroundDrawableResource(android.R.color.transparent)

        if (savedInstanceState != null || permissionFlowStarted) return
        permissionFlowStarted = true

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                arrayOf(Manifest.permission.RECORD_AUDIO),
                permissionRequestCode
            )
            return
        }
        beginScreenCaptureApproval()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != permissionRequestCode) return

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            beginScreenCaptureApproval()
        } else {
            Toast.makeText(this, "Microphone permission is required to stream audio.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun beginScreenCaptureApproval() {
        if (!SecureStreamKeyStore(this).hasKey()) {
            Toast.makeText(this, "Open StreamBridge once to finish Twitch connection setup.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val manager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        try {
            startActivityForResult(manager.createScreenCaptureIntent(), projectionRequestCode)
        } catch (error: Exception) {
            Toast.makeText(this, "Android could not open screen-capture approval.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    @Deprecated("Uses the platform activity-result callback for broad API compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != projectionRequestCode) return

        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen capture was not authorized.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val streamKey = SecureStreamKeyStore(this).read()
        if (streamKey.isNullOrBlank()) {
            Toast.makeText(this, "The saved Twitch stream key is unavailable. Open StreamBridge to reconnect.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val server = getSharedPreferences("stream_connection", Context.MODE_PRIVATE)
            .getString("rtmp_server", "rtmp://live-jfk.twitch.tv/app/")
            ?: "rtmp://live-jfk.twitch.tv/app/"

        val serviceIntent = Intent(this, StreamCaptureService::class.java).apply {
            putExtra(StreamCaptureService.EXTRA_RESULT_CODE, resultCode)
            putExtra(StreamCaptureService.EXTRA_PROJECTION_DATA, data)
            putExtra(StreamCaptureService.EXTRA_STREAM_URL, "${server.trimEnd('/')}/$streamKey")
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(serviceIntent)
            else startService(serviceIntent)
            Toast.makeText(this, "Starting Twitch stream…", Toast.LENGTH_SHORT).show()
        } catch (error: Exception) {
            Toast.makeText(this, "Could not start the streaming service: ${error.javaClass.simpleName}", Toast.LENGTH_LONG).show()
        } finally {
            finish()
        }
    }
}

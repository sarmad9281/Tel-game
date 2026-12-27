package com.telgame.derakht

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import com.telgame.derakht.capture.ScreenCaptureService
import com.telgame.derakht.ui.AppState

class MainActivity : Activity() {

    private lateinit var tvStatus: TextView
    private lateinit var tvStats: TextView
    private lateinit var swDryRun: Switch
    private lateinit var btnStartStop: Button

    private val stateListener: () -> Unit = {
        runOnUiThread { renderState() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvStatus = findViewById(R.id.tvStatus)
        tvStats = findViewById(R.id.tvStats)
        swDryRun = findViewById(R.id.swDryRun)
        btnStartStop = findViewById(R.id.btnStartStop)

        swDryRun.isChecked = AppState.dryRunMode
        swDryRun.setOnCheckedChangeListener { _, isChecked ->
            AppState.dryRunMode = isChecked
            renderState()
        }

        findViewById<Button>(R.id.btnAccessibility).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        findViewById<Button>(R.id.btnOverlay).setOnClickListener {
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            }
        }

        btnStartStop.setOnClickListener {
            if (AppState.isCaptureRunning) {
                val stopIntent = Intent(this, ScreenCaptureService::class.java).apply {
                    action = ScreenCaptureService.ACTION_STOP
                }
                startService(stopIntent)
            } else {
                requestScreenCapture()
            }
        }

        AppState.addListener(stateListener)
        renderState()
    }

    override fun onDestroy() {
        AppState.removeListener(stateListener)
        super.onDestroy()
    }

    private fun requestScreenCapture() {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION && resultCode == RESULT_OK && data != null) {
            AppState.resetCounters()
            val intent = Intent(this, ScreenCaptureService::class.java).apply {
                putExtra(ScreenCaptureService.EXTRA_RESULT_CODE, resultCode)
                putExtra(ScreenCaptureService.EXTRA_RESULT_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        }
    }

    private fun renderState() {
        val acc = if (AppState.isAccessibilityConnected) "فعال" else "غیرفعال"
        val mode = if (AppState.dryRunMode) "آزمایشی (Dry-Run)" else "تپ خودکار"
        tvStatus.text = "وضعیت: ${AppState.lastStatus} | دسترسی: $acc | حالت: $mode"
        tvStats.text = "شاخه: ${AppState.lastBranch} | اقدام: ${AppState.lastAction} | تعداد: ${AppState.tapCount}"
        btnStartStop.text = if (AppState.isCaptureRunning) "توقف" else "شروع"
    }

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1001
    }
}

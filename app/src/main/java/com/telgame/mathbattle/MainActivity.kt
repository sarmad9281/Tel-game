package com.telgame.mathbattle

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.telgame.mathbattle.accessibility.AutoTapService
import com.telgame.mathbattle.capture.FrameAnalyzer
import com.telgame.mathbattle.capture.ScreenCaptureService
import com.telgame.mathbattle.core.DecisionEngine
import com.telgame.mathbattle.core.EngineConfig
import com.telgame.mathbattle.core.Observation
import com.telgame.mathbattle.overlay.OverlayHud
import com.telgame.mathbattle.ui.AppState
import com.telgame.mathbattle.ui.SettingsStore
import com.telgame.mathbattle.ui.TelegramPackages
import com.telgame.mathbattle.ui.faLabel
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlin.math.max

class MainActivity : AppCompatActivity() {

    private lateinit var statusA11y: TextView
    private lateinit var statusCapture: TextView
    private lateinit var statusTelegram: TextView
    private lateinit var statusOverlay: TextView
    private lateinit var lastOcr: TextView
    private lateinit var lastDecision: TextView
    private lateinit var logText: TextView
    private lateinit var switchAutoTap: Switch
    private lateinit var switchOverlay: Switch

    // MediaProjection consent flow (system dialog, per session)
    private val captureConsentLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val data = result.data
            if (result.resultCode == Activity.RESULT_OK && data != null) {
                ContextCompat.startForegroundService(
                    this,
                    ScreenCaptureService.startIntent(this, result.resultCode, data)
                )
                AppState.log("مجوز ضبط صفحه داده شد")
            } else {
                AppState.log("مجوز ضبط صفحه رد شد — ضبط شروع نشد")
            }
        }

    // Offline image test: system photo picker, no storage permission needed
    private val importImageLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri != null) analyzeImportedImage(uri)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SettingsStore.init(this)
        setContentView(R.layout.activity_main)

        statusA11y = findViewById(R.id.status_a11y)
        statusCapture = findViewById(R.id.status_capture)
        statusTelegram = findViewById(R.id.status_telegram)
        statusOverlay = findViewById(R.id.status_overlay)
        lastOcr = findViewById(R.id.last_ocr)
        lastDecision = findViewById(R.id.last_decision)
        logText = findViewById(R.id.log_text)
        switchAutoTap = findViewById(R.id.switch_autotap)
        switchOverlay = findViewById(R.id.switch_overlay)

        requestNotificationPermissionIfNeeded()

        findViewById<Button>(R.id.btn_accessibility).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            } catch (e: Exception) {
                Toast.makeText(this, "تنظیمات دسترسی‌پذیری باز نشد", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btn_overlay_perm).setOnClickListener {
            openOverlayPermissionSettings()
        }

        findViewById<Button>(R.id.btn_start_capture).setOnClickListener {
            if (AppState.capturing.value) {
                AppState.log("ضبط صفحه از قبل فعال است")
                return@setOnClickListener
            }
            val mpManager = getSystemService(MediaProjectionManager::class.java)
            val consent = mpManager?.createScreenCaptureIntent()
            if (consent == null) {
                AppState.log("MediaProjection در دسترس نیست")
                return@setOnClickListener
            }
            captureConsentLauncher.launch(consent)
        }

        findViewById<Button>(R.id.btn_stop_capture).setOnClickListener {
            try {
                startService(ScreenCaptureService.stopIntent(this))
            } catch (ignored: Exception) {
                stopService(Intent(this, ScreenCaptureService::class.java))
            }
        }

        findViewById<Button>(R.id.btn_import_image).setOnClickListener {
            importImageLauncher.launch(arrayOf("image/*"))
        }

        findViewById<Button>(R.id.btn_clear_log).setOnClickListener {
            AppState.logs.value = emptyList()
        }

        switchAutoTap.isChecked = SettingsStore.autoTap
        switchAutoTap.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                AlertDialog.Builder(this)
                    .setTitle("تپ خودکار واقعی فعال شود؟")
                    .setMessage(
                        "با فعال‌کردن این گزینه، اپ پس از اطمینان کامل (OCR + هر دو دکمه + " +
                            "دو فریم پایدار + تلگرام در پیش‌زمینه) دکمهٔ ✓ یا ✗ را خودکار تپ می‌کند.\n\n" +
                            "ممکن است با قوانین بازی/ربات ناسازگار باشد و ریسک جریمه دارد. " +
                            "توصیه: ابتدا در حالت آزمایشی (dry-run) چند دست بازی کنید و گزارش‌ها را بررسی کنید."
                    )
                    .setPositiveButton("فعال‌کردن تپ واقعی") { _, _ ->
                        SettingsStore.autoTap = true
                        AppState.log("⚠️ تپ خودکار واقعی فعال شد")
                    }
                    .setNegativeButton("انصراف") { _, _ ->
                        switchAutoTap.isChecked = false
                    }
                    .show()
            } else {
                SettingsStore.autoTap = false
                AppState.log("تپ خودکار غیرفعال شد (حالت آزمایشی)")
            }
        }

        switchOverlay.isChecked = SettingsStore.overlayEnabled
        switchOverlay.setOnCheckedChangeListener { _, checked ->
            SettingsStore.overlayEnabled = checked
            if (checked) {
                if (OverlayHud.canDraw(this)) {
                    OverlayHud.ensureShown(this)
                    AppState.log("HUD شناور فعال شد")
                } else {
                    AppState.log("برای HUD ابتدا مجوز «نمایش روی صفحه» را بدهید")
                    openOverlayPermissionSettings()
                }
            } else {
                OverlayHud.hide()
                AppState.log("HUD شناور غیرفعال شد")
            }
        }

        observeState()
        AppState.log("اپ آماده است — حالت پیش‌فرض: آزمایشی (بدون تپ)")
    }

    override fun onResume() {
        super.onResume()
        refreshStatuses()
        if (SettingsStore.overlayEnabled && OverlayHud.canDraw(this) && AppState.capturing.value) {
            OverlayHud.ensureShown(this)
        }
    }

    private fun observeState() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    AppState.logs.collect { entries ->
                        logText.text = entries.joinToString("\n") { "${it.time}  ${it.message}" }
                    }
                }
                launch {
                    AppState.capturing.collect { refreshStatuses() }
                }
                launch {
                    AppState.foregroundPackage.collect { refreshStatuses() }
                }
                launch {
                    AppState.lastOcrText.collect { txt ->
                        lastOcr.text = if (txt.isBlank()) "—" else txt
                    }
                }
                launch {
                    AppState.lastDecision.collect { dec ->
                        lastDecision.text = when {
                            dec == null -> "—"
                            dec.isTap -> "تپ: ${dec.action} | ${dec.equation} | ${dec.reason.faLabel()}"
                            dec.wouldTap != null -> "تصمیم: ${dec.reason.faLabel()} | would=${dec.wouldTap} | ${dec.equation} (محاسبه ${dec.computed}، نمایش ${dec.shown})"
                            else -> "تصمیم: ${dec.reason.faLabel()} | ${dec.equation}"
                        }
                    }
                }
            }
        }
    }

    private fun refreshStatuses() {
        val a11yOn = isAccessibilityEnabled()
        statusA11y.text = "دسترسی‌پذیری: ${if (a11yOn) "فعال ✅" else "غیرفعال ❌"}"
        statusCapture.text =
            "ضبط صفحه: ${if (AppState.capturing.value) "در حال اجرا ▶️" else "متوقف ⏹"}"
        val pkg = AppState.foregroundPackage.value
        statusTelegram.text = "برنامهٔ پیش‌زمینه: ${pkg ?: "نامشخص"} " +
            if (TelegramPackages.isTelegram(pkg)) "(تلگرام ✅)" else ""
        statusOverlay.text =
            "نمایش روی صفحه (HUD): ${if (OverlayHud.canDraw(this)) "مجاز" else "مجوز داده نشده"}"
    }

    private fun isAccessibilityEnabled(): Boolean {
        val expected = ComponentName(this, AutoTapService::class.java)
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return enabled.split(':').any {
            it == expected.flattenToString() || it == expected.flattenToShortString()
        }
    }

    private fun openOverlayPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
                return
            } catch (ignored: Exception) {
            }
        }
        Toast.makeText(this, "این نسخه اندروید مجوز HUD ندارد", Toast.LENGTH_SHORT).show()
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ActivityCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), 42)
        }
    }

    /**
     * Analyse a user-picked image OFFLINE and only REPORT the decision.
     * Double safety: the engine used here is hard-coded autoTap=false and
     * AutoTapService is never called from this path.
     */
    private fun analyzeImportedImage(uri: Uri) {
        AppState.log("تحلیل آفلاین تصویر انتخاب‌شده شروع شد (فقط گزارش، بدون تپ)…")
        thread {
            var bitmap: Bitmap? = null
            var analyzer: FrameAnalyzer? = null
            try {
                bitmap = decodeDownscaled(uri)
                if (bitmap == null) {
                    runOnUiThread { AppState.log("خواندن تصویر ناموفق بود") }
                    return@thread
                }
                analyzer = FrameAnalyzer()
                val analysis = analyzer.analyzeBlocking(bitmap)
                val engine = DecisionEngine(EngineConfig(autoTap = false))
                val decision = engine.decide(
                    Observation(
                        ocrText = analysis.ocrText,
                        ocrConfidence = analysis.ocrConfidence,
                        checkButton = analysis.checkButton,
                        crossButton = analysis.crossButton,
                        foregroundTelegram = true, // dry-run engine: never taps anyway
                        identityConflict = analysis.identityConflict,
                        timestampMs = 1000L
                    )
                )
                // second identical frame -> shows would-tap in dry-run report
                val decision2 = engine.decide(
                    Observation(
                        ocrText = analysis.ocrText,
                        ocrConfidence = analysis.ocrConfidence,
                        checkButton = analysis.checkButton,
                        crossButton = analysis.crossButton,
                        foregroundTelegram = true,
                        identityConflict = analysis.identityConflict,
                        timestampMs = 1300L
                    )
                )
                runOnUiThread {
                    AppState.lastOcrText.value = analysis.ocrText.replace("\n", " | ")
                    AppState.lastDecision.value = decision2
                    AppState.log("نتیجه تست تصویر: ${decision2.reason.faLabel()} | would=${decision2.wouldTap} | ${decision2.equation} (محاسبه ${decision2.computed}، نمایش ${decision2.shown})")
                    AppState.log("OCR: ${analysis.ocrText.replace("\n", " | ")}")
                    AppState.log(
                        "دکمه‌ها: ✓=${analysis.checkButton?.let { "(${it.x.toInt()},${it.y.toInt()} conf=${it.confidence} ${it.source})" } ?: "یافت نشد"} | " +
                            "✗=${analysis.crossButton?.let { "(${it.x.toInt()},${it.y.toInt()} conf=${it.confidence} ${it.source})" } ?: "یافت نشد"}"
                    )
                }
            } catch (e: Exception) {
                runOnUiThread { AppState.log("خطا در تحلیل تصویر: ${e.message}") }
            } finally {
                try { analyzer?.close() } catch (ignored: Exception) {}
                try { bitmap?.recycle() } catch (ignored: Exception) {}
            }
        }
    }

    private fun decodeDownscaled(uri: Uri): Bitmap? {
        val stream = contentResolver.openInputStream(uri) ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(stream, null, bounds)
        stream.close()
        val maxDim = max(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (maxDim / (sample * 2) >= 1600) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val s2 = contentResolver.openInputStream(uri) ?: return null
        return BitmapFactory.decodeStream(s2, null, opts)
    }
}

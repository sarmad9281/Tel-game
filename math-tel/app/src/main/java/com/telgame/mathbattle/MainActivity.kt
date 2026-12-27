package com.telgame.mathbattle

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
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
import kotlin.concurrent.thread
import kotlin.math.max

/**
 * Plain framework Activity (no AndroidX) to keep the APK tiny.
 * UI state is refreshed by a light polling loop reading AppState.
 */
class MainActivity : Activity() {

    companion object {
        private const val REQ_CAPTURE = 1001
        private const val REQ_IMPORT_IMAGE = 1002
        private const val REQ_NOTIFICATIONS = 42
    }

    private lateinit var statusA11y: TextView
    private lateinit var statusCapture: TextView
    private lateinit var statusTelegram: TextView
    private lateinit var statusOverlay: TextView
    private lateinit var lastOcr: TextView
    private lateinit var lastDecision: TextView
    private lateinit var logText: TextView
    private lateinit var switchAutoTap: Switch
    private lateinit var switchOverlay: Switch
    private lateinit var switchRecord: Switch

    private val uiHandler = Handler(Looper.getMainLooper())
    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            uiHandler.postDelayed(this, 400L)
        }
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
        switchRecord = findViewById(R.id.switch_record)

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
            if (!isAccessibilityEnabled()) {
                AppState.log("⚠️ هشدار: دسترسی‌پذیری خاموش است! تا روشنش نکنید، اپ نمی‌تواند بفهمد تلگرام باز است و تپ نمی‌کند. (اگر دکمهٔ روشن‌کردن خاکستری است: تنظیمات برنامه ← منوی سه‌نقطه ← «اجازهٔ تنظیمات محدود» را بزنید)")
            }
            if (AppState.capturing) {
                AppState.log("ضبط صفحه از قبل فعال است")
                return@setOnClickListener
            }
            val mpManager = getSystemService(MediaProjectionManager::class.java)
            val consent = mpManager?.createScreenCaptureIntent()
            if (consent == null) {
                AppState.log("MediaProjection در دسترس نیست")
                return@setOnClickListener
            }
            @Suppress("DEPRECATION") // framework result API keeps APK tiny (no AndroidX)
            startActivityForResult(consent, REQ_CAPTURE)
        }

        findViewById<Button>(R.id.btn_stop_capture).setOnClickListener {
            try {
                startService(ScreenCaptureService.stopIntent(this))
            } catch (ignored: Exception) {
                stopService(Intent(this, ScreenCaptureService::class.java))
            }
        }

        findViewById<Button>(R.id.btn_import_image).setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "image/*"
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_IMPORT_IMAGE)
        }

        findViewById<Button>(R.id.btn_clear_log).setOnClickListener {
            AppState.clearLogs()
            refreshUi()
        }

        switchAutoTap.isChecked = SettingsStore.autoTap
        switchAutoTap.setOnCheckedChangeListener { _, checked ->
            if (checked) {
                AlertDialog.Builder(this)
                    .setTitle("تپ خودکار واقعی فعال شود؟")
                    .setMessage(
                        "با فعال‌کردن این گزینه، اپ پس از اطمینان کامل (تشخیص معادله + هر دو دکمه + " +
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

        switchRecord.isChecked = SettingsStore.recordVideo
        switchRecord.setOnCheckedChangeListener { _, checked ->
            SettingsStore.recordVideo = checked
            if (checked) {
                if (AppState.capturing) {
                    try {
                        startService(Intent(this, ScreenCaptureService::class.java).apply {
                            action = ScreenCaptureService.ACTION_RECORD_START
                        })
                    } catch (ignored: Exception) {}
                    AppState.log("🎥 ضبط ویدیو فعال شد — همین حالا شروع می‌شود")
                } else {
                    AppState.log("🎥 ضبط ویدیو فعال شد — از شروع ضبط صفحهٔ بعدی ویدیو هم ذخیره می‌شود")
                }
            } else {
                if (AppState.capturing) {
                    try {
                        startService(Intent(this, ScreenCaptureService::class.java).apply {
                            action = ScreenCaptureService.ACTION_RECORD_STOP
                        })
                    } catch (ignored: Exception) {}
                }
                AppState.log("ضبط ویدیو غیرفعال شد")
            }
        }

        AppState.log("اپ آماده است — حالت پیش‌فرض: آزمایشی (بدون تپ)")
        refreshUi()
    }

    override fun onResume() {
        super.onResume()
        refreshUi()
        if (SettingsStore.overlayEnabled && OverlayHud.canDraw(this) && AppState.capturing) {
            OverlayHud.ensureShown(this)
        }
        uiHandler.removeCallbacks(pollRunnable)
        uiHandler.post(pollRunnable)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(pollRunnable)
        super.onPause()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_CAPTURE -> {
                if (resultCode == RESULT_OK && data != null) {
                    startForegroundService(
                        ScreenCaptureService.startIntent(this, resultCode, data)
                    )
                    AppState.log("مجوز ضبط صفحه داده شد")
                } else {
                    AppState.log("مجوز ضبط صفحه رد شد — ضبط شروع نشد")
                }
            }
            REQ_IMPORT_IMAGE -> {
                if (resultCode == RESULT_OK) {
                    val uri: Uri? = data?.data
                    if (uri != null) analyzeImportedImage(uri)
                }
            }
        }
        refreshUi()
    }

    private var lastLogRender = ""
    private var lastOcrRender: String? = null
    private var lastDecisionRender: String? = null

    private fun refreshUi() {
        val a11yOn = isAccessibilityEnabled()
        statusA11y.text = "دسترسی‌پذیری: ${if (a11yOn) "فعال ✅" else "غیرفعال ❌"}"
        statusCapture.text =
            "ضبط صفحه: ${if (AppState.capturing) "در حال اجرا ▶️" else "متوقف ⏹"}"
        val pkg = AppState.foregroundPackage
        statusTelegram.text = "برنامهٔ پیش‌زمینه: ${pkg ?: "نامشخص"} " +
            if (TelegramPackages.isTelegram(pkg)) "(تلگرام ✅)" else ""
        statusOverlay.text =
            "نمایش روی صفحه (HUD): ${if (OverlayHud.canDraw(this)) "مجاز" else "مجوز داده نشده"}"

        val ocr = AppState.lastOcrText
        if (ocr != lastOcrRender) {
            lastOcrRender = ocr
            lastOcr.text = if (ocr.isBlank()) "—" else ocr
        }

        val dec = AppState.lastDecision
        val decText = when {
            dec == null -> "—"
            dec.isTap -> "تپ: ${dec.action} | ${dec.equation} | ${dec.reason.faLabel()}"
            dec.wouldTap != null -> "تصمیم: ${dec.reason.faLabel()} | would=${dec.wouldTap} | ${dec.equation} (محاسبه ${dec.computed}، نمایش ${dec.shown})"
            else -> "تصمیم: ${dec.reason.faLabel()} | ${dec.equation}"
        }
        if (decText != lastDecisionRender) {
            lastDecisionRender = decText
            lastDecision.text = decText
        }

        val logRendered = AppState.logEntries().joinToString("\n") { "${it.time}  ${it.message}" }
        if (logRendered != lastLogRender) {
            lastLogRender = logRendered
            logText.text = logRendered
        }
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
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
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
                engine.decide(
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
                    AppState.lastOcrText = analysis.ocrText.replace("\n", " | ")
                    AppState.lastDecision = decision2
                    AppState.log("نتیجه تست تصویر: ${decision2.reason.faLabel()} | would=${decision2.wouldTap} | ${decision2.equation} (محاسبه ${decision2.computed}، نمایش ${decision2.shown})")
                    AppState.log("تشخیص: ${analysis.ocrText.replace("\n", " | ")}")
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

package com.telgame.mathbattle.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.Environment
import android.os.Handler
import android.os.EnvironmentThread
import android.os.IBinder
import com.telgame.mathbattle.MainActivity
import com.telgame.mathbattle.R
import com.telgame.mathbattle.accessibility.AutoTapService
import com.telgame.mathbattle.core.DecisionEngine
import com.telgame.mathbattle.core.DecisionReason
import com.telgame.mathbattle.core.EngineConfig
import com.telgame.mathbattle.core.Observation
import com.telgame.mathbattle.overlay.OverlayHud
import com.telgame.mathbattle.ui.AppState
import com.telgame.mathbattle.ui.SettingsStore
import com.telgame.mathbattle.ui.TelegramPackages
import com.telgame.mathbattle.ui.faLabel
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Foreground service (type mediaProjection, Android 14 rules):
 *  - startForeground() is called FIRST in onStartCommand, before
 *    getMediaProjection()/createVirtualDisplay() — required on API 34+.
 *  - captures frames with MediaProjection + VirtualDisplay + ImageReader,
 *    throttled to ~4 fps, one frame in flight at a time.
 *  - every frame: OCR + button detection -> DecisionEngine -> maybe tap.
 *  - the MediaProjection consent is per-session (system behaviour): after
 *    stopping, the user must grant consent again on the next start.
 */
class ScreenCaptureService : Service() {

    companion object {
        const val ACTION_START = "com.telgame.mathbattle.START_CAPTURE"
        const val ACTION_STOP = "com.telgame.mathbattle.STOP_CAPTURE"
        private const val EXTRA_RESULT_CODE = "result_code"
        private const val EXTRA_RESULT_DATA = "result_data"
        private const val NOTIF_ID = 1001
        private const val NOTIF_CHANNEL = "capture"
        private const val FRAME_INTERVAL_MS = 120L

        fun startIntent(context: Context, resultCode: Int, data: Intent): Intent =
            Intent(context, ScreenCaptureService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_RESULT_CODE, resultCode)
                putExtra(EXTRA_RESULT_DATA, data)
            }

        fun stopIntent(context: Context): Intent =
            Intent(context, ScreenCaptureService::class.java).apply { action = ACTION_STOP }
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var handler: Handler? = null
    private val analyzerExecutor = Executors.newSingleThreadExecutor()
    private val analyzer = FrameAnalyzer()
    private val busy = AtomicBoolean(false)
    @Volatile private var lastFrameStartMs = 0L

    private var recorder: MediaRecorder? = null
    private var recordDisplay: VirtualDisplay? = null
    private var recordingFile: File? = null

    private var engine: DecisionEngine? = null
    private var engineAutoTap: Boolean? = null
    private var lastLoggedReason: DecisionReason? = null
    private var lastNotifText: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        SettingsStore.init(this)
        handlerThread = HandlerThread("capture-thread").apply { start() }
        handler = Handler(handlerThread!!.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android 14: foreground start (with mediaProjection type) MUST be
        // called before creating the VirtualDisplay from the projection.
        startForegroundCompat(buildNotification("در حال آماده‌سازی ضبط صفحه…"))

        when (intent?.action) {
            ACTION_STOP -> {
                AppState.log("توقف ضبط توسط کاربر")
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (projection != null) {
                    AppState.log("ضبط صفحه از قبل فعال است")
                    return START_NOT_STICKY
                }
                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                if (data == null || resultCode != Activity.RESULT_OK) {
                    AppState.log("مجوز ضبط صفحه داده نشد")
                    stopSelf()
                    return START_NOT_STICKY
                }
                try {
                    setupCapture(resultCode, data)
                } catch (e: Exception) {
                    AppState.log("خطا در شروع ضبط صفحه: ${e.message}")
                    stopSelf()
                }
            }
            else -> {
                AppState.log("سرویس ضبط بدون دستور شروع اجرا شد؛ در انتظار…")
            }
        }
        return START_NOT_STICKY
    }

    private fun setupCapture(resultCode: Int, data: Intent) {
        val mpManager = getSystemService(MediaProjectionManager::class.java)
            ?: throw IllegalStateException("MediaProjectionManager unavailable")
        val proj = mpManager.getMediaProjection(resultCode, data)
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                AppState.log("ضبط صفحه توسط سیستم متوقف شد")
                stopSelf()
            }
        }, handler)

        val metrics = resources.displayMetrics
        val width = max(1, metrics.widthPixels)
        val height = max(1, metrics.heightPixels)
        val density = metrics.densityDpi.takeIf { it > 0 } ?: 320

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)
        imageReader = reader
        reader.setOnImageAvailableListener({ r -> onFrameAvailable(r) }, handler)
        virtualDisplay = proj.createVirtualDisplay(
            "MathBattleCapture",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, handler
        )
        AppState.capturing = true
        AppState.log("ضبط صفحه شروع شد (${width}x${height}) — حالت: ${if (SettingsStore.autoTap) "تپ خودکار فعال" else "آزمایشی (بدون تپ)"} | دسترسی‌پذیری: ${if (AutoTapService.instance != null) "فعال" else "غیرفعال — تپ ممکن نیست!" }")
        updateNotification("در حال پایش صفحهٔ تلگرام…")
        if (SettingsStore.overlayEnabled) OverlayHud.ensureShown(this)
        if (SettingsStore.recordVideo) {
            try {
                startRecording(width, height, density)
            } catch (e: Exception) {
                // Recording is a nice-to-have: never let it break tapping.
                AppState.log("شروع ضبط ویدیو ناموفق بود (${e.message}) — ضبط صفحه و تپ ادامه دارد")
            }
        }
    }

    /**
     * Optional in-app video recording on a SECOND virtual display from the
     * same projection, so recording + frame analysis + tapping all run in
     * one capture session (the system recorder would fight us for the
     * single MediaProjection session). Output: app-specific Movies dir,
     * no storage permission needed.
     */
    private fun startRecording(width: Int, height: Int, density: Int) {
        val proj = projection ?: return
        val dir = getExternalFilesDir(Environment.DIRECTORY_MOVIES)
            ?: File(filesDir, "Movies").apply { mkdirs() }
        dir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val out = File(dir, "MathBattle-$stamp.mp4")
        val rec: MediaRecorder =
            if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else MediaRecorder()
        rec.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        rec.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        rec.setVideoEncodingBitRate(4_000_000)
        rec.setVideoFrameRate(30)
        rec.setVideoSize(width, height)
        rec.setOutputFile(out.absolutePath)
        rec.prepare()
        val disp = proj.createVirtualDisplay(
            "MathBattleRecord",
            width, height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            rec.surface, null, handler
        )
        rec.start()
        recorder = rec
        recordDisplay = disp
        recordingFile = out
        AppState.log("🎥 ضبط ویدیو شروع شد: ${out.absolutePath}")
    }

    private fun stopRecording() {
        val rec = recorder ?: return
        val file = recordingFile
        var stoppedOk = true
        try { rec.stop() } catch (ignored: Exception) { stoppedOk = false }
        try { recordDisplay?.release() } catch (ignored: Exception) {}
        try { rec.release() } catch (ignored: Exception) {}
        recorder = null
        recordDisplay = null
        recordingFile = null
        if (file != null) {
            val mb = if (file.exists()) file.length() / (1024 * 1024) else 0
            AppState.log(
                if (stoppedOk) "🎥 ضبط ویدیو ذخیره شد: ${file.absolutePath} (${mb} MB)"
                else "🎥 ضبط ویدیو خیلی کوتاه بود و ذخیره نشد: ${file.absolutePath}"
            )
        }
    }

    private fun onFrameAvailable(reader: ImageReader) {
        val now = System.currentTimeMillis()
        if (now - lastFrameStartMs < FRAME_INTERVAL_MS) {
            try { reader.acquireLatestImage()?.close() } catch (ignored: Exception) {}
            return
        }
        if (!busy.compareAndSet(false, true)) {
            try { reader.acquireLatestImage()?.close() } catch (ignored: Exception) {}
            return
        }
        lastFrameStartMs = now
        val image = try {
            reader.acquireLatestImage()
        } catch (e: Exception) {
            null
        }
        if (image == null) {
            busy.set(false)
            return
        }
        val bitmap = try {
            imageToBitmap(image)
        } catch (e: Exception) {
            null
        } finally {
            try { image.close() } catch (ignored: Exception) {}
        }
        if (bitmap == null) {
            busy.set(false)
            return
        }
        analyzerExecutor.execute {
            try {
                processFrame(bitmap)
            } catch (e: Exception) {
                AppState.log("خطا در تحلیل فریم: ${e.message}")
            } finally {
                try { bitmap.recycle() } catch (ignored: Exception) {}
                busy.set(false)
            }
        }
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val bitmapWidth = image.width + rowPadding / pixelStride
        val padded = Bitmap.createBitmap(bitmapWidth, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(buffer)
        if (rowPadding == 0) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    private fun processFrame(bitmap: Bitmap) {
        val analysis = analyzer.analyzeBlocking(bitmap)
        AppState.lastOcrText = analysis.ocrText.replace("\n", " | ")

        // (Re)create the engine when the user flips the auto-tap switch.
        val wantAutoTap = SettingsStore.autoTap
        if (engine == null || engineAutoTap != wantAutoTap) {
            // Deployment tuning: on slower phones one frame analysis can take
            // >1.5s, so the default 1.5s stability gap would reset the counter
            // every frame and the app would never tap. The stability key still
            // requires the SAME equation + SAME button layout on consecutive
            // analysed frames, so a 5s window is safe.
            engine = DecisionEngine(EngineConfig(autoTap = wantAutoTap, stableMaxGapMs = 5000L, cooldownMs = 700L))
            engineAutoTap = wantAutoTap
        }

        val foregroundPkg = AutoTapService.foregroundPackage
        val obs = Observation(
            ocrText = analysis.ocrText,
            ocrConfidence = analysis.ocrConfidence,
            checkButton = analysis.checkButton,
            crossButton = analysis.crossButton,
            foregroundTelegram = TelegramPackages.isTelegram(foregroundPkg),
            identityConflict = analysis.identityConflict,
            timestampMs = System.currentTimeMillis()
        )
        val decision = engine!!.decide(obs)
        AppState.lastDecision = decision

        val summary = buildString {
            if (decision.equation.isNotEmpty()) {
                append(decision.equation)
                append("  → محاسبه: ")
                append(decision.computed)
                append(" | نمایش: ")
                append(decision.shown)
                append(" | ")
            }
            append(decision.reason.faLabel())
            decision.wouldTap?.let { append(" (would: $it)") }
        }
        if (SettingsStore.overlayEnabled) OverlayHud.update(summary)

        val shouldLog = decision.isTap ||
            decision.reason == DecisionReason.AUTO_TAP_DISABLED_DRY_RUN ||
            decision.reason != lastLoggedReason
        if (shouldLog) {
            AppState.log(summary)
            lastLoggedReason = decision.reason
        }
        if (decision.reason != DecisionReason.WAITING_STABLE_FRAMES &&
            decision.reason != DecisionReason.NO_EQUATION
        ) {
            updateNotification(summary)
        }

        if (decision.isTap && decision.button != null) {
            val b = decision.button
            AutoTapService.tapAt(b.x, b.y) { ok ->
                AppState.log(
                    if (ok) "تپ انجام شد: ${decision.action} | ${decision.equation} | محاسبه ${decision.computed} نمایش ${decision.shown} | در (${b.x.toInt()},${b.y.toInt()})"
                    else "تپ ناموفق بود — سرویس دسترسی‌پذیری فعال است؟"
                )
            }
        }
    }

    private fun updateNotification(text: String) {
        if (text == lastNotifText) return
        lastNotifText = text
        try {
            getSystemService(NotificationManager::class.java)?.notify(
                NOTIF_ID, buildNotification(text)
            )
        } catch (ignored: Exception) {
        }
    }

    override fun onDestroy() {
        AppState.capturing = false
        stopRecording()
        try { virtualDisplay?.release() } catch (ignored: Exception) {}
        try { imageReader?.close() } catch (ignored: Exception) {}
        try { projection?.stop() } catch (ignored: Exception) {}
        try { analyzer.close() } catch (ignored: Exception) {}
        try { analyzerExecutor.shutdownNow() } catch (ignored: Exception) {}
        try { handlerThread?.quitSafely() } catch (ignored: Exception) {}
        OverlayHud.hide()
        AppState.log("ضبط صفحه متوقف شد")
        super.onDestroy()
    }

    // ------------------------------------------------------------------
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                NOTIF_CHANNEL, "ضبط صفحه MathBattle", NotificationManager.IMPORTANCE_LOW
            ).apply { description = "وضعیت پایش صفحه و دکمهٔ توقف" }
            mgr?.createNotificationChannel(channel)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(NOTIF_ID, notification)
            }
        } catch (e: Exception) {
            // Fallback without type (older Android versions / rare OEM paths)
            try { startForeground(NOTIF_ID, notification) } catch (ignored: Exception) {}
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPendingIntent = PendingIntent.getService(
            this, 1,
            stopIntent(this),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, NOTIF_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_capture)
            .setContentTitle("MathBattle Tapper")
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "توقف", stopPendingIntent)
            .build()
    }
}

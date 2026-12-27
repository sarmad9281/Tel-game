package com.telgame.derakht.capture

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.WindowManager
import com.telgame.derakht.accessibility.AutoTapService
import com.telgame.derakht.core.Action
import com.telgame.derakht.core.Side
import com.telgame.derakht.overlay.OverlayHud
import com.telgame.derakht.ui.AppState

class ScreenCaptureService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var overlayHud: OverlayHud? = null

    private val analyzer = FrameAnalyzer()
    private var lastFrameMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        overlayHud = OverlayHud(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopCapture()
            stopSelf()
            return START_NOT_STICKY
        }

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification())
        startCapture(resultCode, resultData)
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        stopCapture()
        analyzer.reset()
        AppState.isCaptureRunning = true
        AppState.lastStatus = "در حال اجرا..."
        AppState.notifyChanged()
        overlayHud?.show("Derakht: در حال اجرا")

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = projectionManager.getMediaProjection(resultCode, data) ?: return
        mediaProjection = projection

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(metrics)
        val width = metrics.widthPixels.coerceAtLeast(320)
        val height = metrics.heightPixels.coerceAtLeast(480)
        val density = metrics.densityDpi

        workerThread = HandlerThread("DerakhtCapture").apply { start() }
        workerHandler = Handler(workerThread!!.looper)

        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val now = System.currentTimeMillis()
            val image = r.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (now - lastFrameMs < FRAME_INTERVAL_MS) return@setOnImageAvailableListener
                lastFrameMs = now
                val bitmap = imageToBitmap(image) ?: return@setOnImageAvailableListener
                try {
                    processFrame(bitmap, now)
                } finally {
                    bitmap.recycle()
                }
            } finally {
                image.close()
            }
        }, workerHandler)

        virtualDisplay = projection.createVirtualDisplay(
            "DerakhtCapture",
            width,
            height,
            density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            workerHandler
        )
    }

    private fun processFrame(bitmap: Bitmap, nowMs: Long) {
        if (AppState.isPaused) {
            overlayHud?.update("متوقف (مکث)")
            return
        }
        val result = analyzer.analyze(bitmap, nowMs)
        AppState.lastBranch = result.detection.lowestBranch.name

        when (val action = result.action) {
            is Action.Wait -> {
                AppState.lastAction = "WAIT (${action.reason})"
                overlayHud?.update("شاخه: ${AppState.lastBranch} | ${action.reason} | #${AppState.tapCount}")
            }
            is Action.Tap -> {
                val x = if (action.side == Side.LEFT) result.buttons.leftX else result.buttons.rightX
                val y = if (action.side == Side.LEFT) result.buttons.leftY else result.buttons.rightY
                AppState.tapCount++
                val modeTag = if (AppState.dryRunMode) "DRY" else "TAP"
                AppState.lastAction = "$modeTag ${action.side.name}"
                overlayHud?.update("شاخه: ${AppState.lastBranch} -> $modeTag ${action.side.name} (#${AppState.tapCount})")

                if (!AppState.dryRunMode) {
                    AutoTapService.instance?.tap(x, y)
                }
            }
        }
        AppState.notifyChanged()
    }

    private fun imageToBitmap(image: android.media.Image): Bitmap? {
        val plane = image.planes.firstOrNull() ?: return null
        val buffer = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride
        val rowPadding = rowStride - pixelStride * image.width
        val fullWidth = image.width + rowPadding / pixelStride
        val fullBitmap = Bitmap.createBitmap(fullWidth, image.height, Bitmap.Config.ARGB_8888)
        fullBitmap.copyPixelsFromBuffer(buffer)
        return if (fullWidth == image.width) {
            fullBitmap
        } else {
            val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, image.width, image.height)
            fullBitmap.recycle()
            cropped
        }
    }

    private fun stopCapture() {
        AppState.isCaptureRunning = false
        AppState.lastStatus = "متوقف"
        AppState.notifyChanged()
        overlayHud?.hide()
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.stop()
        mediaProjection = null
        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Derakht Tapper",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle("Derakht Tapper")
            .setContentText("در حال بررسی بازی LumberJack")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }

    companion object {
        const val ACTION_STOP = "com.telgame.derakht.STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "derakht_capture"
        private const val NOTIFICATION_ID = 2001
        private const val FRAME_INTERVAL_MS = 95L
    }
}

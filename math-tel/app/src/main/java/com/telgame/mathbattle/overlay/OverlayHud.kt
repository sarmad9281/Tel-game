package com.telgame.mathbattle.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.telgame.mathbattle.ui.AppState

/**
 * Optional floating status pill (only when the user enables it AND grants
 * the "display over other apps" permission). Shows the last detected
 * equation + decision reason while playing. Default: OFF.
 */
object OverlayHud {

    @Volatile
    private var view: TextView? = null
    private var windowManager: WindowManager? = null

    fun canDraw(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M || Settings.canDrawOverlays(context)

    fun ensureShown(context: Context) {
        if (view != null) return
        if (!canDraw(context)) return
        try {
            val wm = context.getSystemService(WindowManager::class.java) ?: return
            windowManager = wm
            val tv = TextView(context).apply {
                text = "MathBattle Tapper"
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(24, 12, 24, 12)
                setBackgroundColor(Color.argb(200, 20, 24, 32))
            }
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                // Pre-Android O fallback window type (deprecated constant,
                // warning only).
                WindowManager.LayoutParams.TYPE_SYSTEM_ALERT
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                y = 40
            }
            wm.addView(tv, params)
            view = tv
        } catch (e: Exception) {
            AppState.log("خطا در نمایش HUD: ${e.message}")
            view = null
        }
    }

    fun update(text: String) {
        val v = view ?: return
        v.post { v.text = text }
    }

    fun hide() {
        val v = view ?: return
        view = null
        try {
            windowManager?.removeView(v)
        } catch (ignored: Exception) {
        }
    }
}

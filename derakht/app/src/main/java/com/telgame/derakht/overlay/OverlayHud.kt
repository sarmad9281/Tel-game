package com.telgame.derakht.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView

class OverlayHud(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var view: TextView? = null

    fun show(initialText: String = "Derakht: آماده") {
        mainHandler.post {
            if (view != null) return@post
            val tv = TextView(context).apply {
                text = initialText
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(24, 12, 24, 12)
                background = GradientDrawable().apply {
                    setColor(Color.argb(190, 22, 27, 34))
                    cornerRadius = 24f
                }
            }
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 180
            }
            try {
                wm.addView(tv, params)
                view = tv
            } catch (_: Throwable) {
                view = null
            }
        }
    }

    fun update(text: String) {
        mainHandler.post {
            view?.text = text
        }
    }

    fun hide() {
        mainHandler.post {
            val v = view ?: return@post
            try {
                wm.removeView(v)
            } catch (_: Throwable) {
            }
            view = null
        }
    }
}

package com.telgame.derakht.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.telgame.derakht.ui.AppState

class OverlayHud(private val context: Context) {

    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var container: LinearLayout? = null
    private var statusText: TextView? = null
    private var toggleButton: Button? = null

    fun show(initialText: String = "Derakht: آماده") {
        mainHandler.post {
            if (container != null) return@post

            val root = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 12, 16, 12)
                background = GradientDrawable().apply {
                    setColor(Color.argb(215, 15, 23, 42))
                    cornerRadius = 32f
                }
            }

            val tv = TextView(context).apply {
                text = initialText
                setTextColor(Color.WHITE)
                textSize = 12f
                setPadding(0, 0, 18, 0)
            }

            val btn = Button(context).apply {
                textSize = 12f
                setTextColor(Color.WHITE)
                setPadding(22, 8, 22, 8)
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                setOnClickListener {
                    AppState.isPaused = !AppState.isPaused
                    AppState.lastStatus = if (AppState.isPaused) "مکث" else "در حال اجرا..."
                    AppState.notifyChanged()
                    refreshToggleVisual()
                }
            }

            root.addView(tv)
            root.addView(btn)

            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = 24
                y = 180
            }

            try {
                wm.addView(root, params)
                container = root
                statusText = tv
                toggleButton = btn
                refreshToggleVisual()
            } catch (_: Throwable) {
                container = null
                statusText = null
                toggleButton = null
            }
        }
    }

    private fun refreshToggleVisual() {
        val btn = toggleButton ?: return
        if (AppState.isPaused) {
            btn.text = "شروع"
            btn.background = GradientDrawable().apply {
                setColor(Color.rgb(22, 163, 74))
                cornerRadius = 20f
            }
        } else {
            btn.text = "توقف"
            btn.background = GradientDrawable().apply {
                setColor(Color.rgb(220, 38, 38))
                cornerRadius = 20f
            }
        }
    }

    fun update(text: String) {
        mainHandler.post {
            statusText?.text = text
            refreshToggleVisual()
        }
    }

    fun hide() {
        mainHandler.post {
            val v = container ?: return@post
            try {
                wm.removeView(v)
            } catch (_: Throwable) {
            }
            container = null
            statusText = null
            toggleButton = null
        }
    }
}

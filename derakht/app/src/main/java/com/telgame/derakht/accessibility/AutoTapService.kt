package com.telgame.derakht.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import com.telgame.derakht.ui.AppState

class AutoTapService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppState.isAccessibilityConnected = true
        AppState.notifyChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Screen-capture driven; no event parsing needed.
    }

    override fun onInterrupt() {
        // No-op.
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        AppState.isAccessibilityConnected = false
        AppState.notifyChanged()
    }

    fun tap(x: Float, y: Float, durationMs: Long = 35L): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, durationMs)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    companion object {
        @Volatile
        var instance: AutoTapService? = null
            private set
    }
}

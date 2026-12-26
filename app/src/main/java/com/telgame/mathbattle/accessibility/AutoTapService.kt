package com.telgame.mathbattle.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.telgame.mathbattle.ui.AppState

/**
 * Minimal accessibility service with exactly two jobs:
 *  1. track the foreground package name (window-state events ONLY,
 *     canRetrieveWindowContent=false — we never read other apps' UI trees);
 *  2. dispatch a single tap gesture at coordinates given by the
 *     DecisionEngine (dispatchGesture requires canPerformGestures=true).
 *
 * No key-event filtering, no window-content reading, no network.
 */
class AutoTapService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: AutoTapService? = null
            private set

        @Volatile
        var foregroundPackage: String? = null
            private set

        /** Dispatch a tap. Returns false if the service is not enabled. */
        fun tapAt(x: Float, y: Float, onDone: (Boolean) -> Unit = {}) {
            val svc = instance
            if (svc == null) {
                onDone(false)
                return
            }
            svc.dispatchTap(x, y, onDone)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AppState.log("سرویس دسترسی‌پذیری فعال شد")
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (instance === this) instance = null
        AppState.log("سرویس دسترسی‌پذیری غیرفعال شد")
        return super.onUnbind(intent)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg.isNotEmpty()) {
            foregroundPackage = pkg
            AppState.foregroundPackage.value = pkg
        }
    }

    override fun onInterrupt() {
        // Nothing to interrupt: we never hold an ongoing gesture.
    }

    private fun dispatchTap(x: Float, y: Float, onDone: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            onDone(false)
            return
        }
        val path = Path().apply {
            moveTo(x, y)
            lineTo(x + 1f, y + 1f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, 60L))
            .build()
        val dispatched = try {
            dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    onDone(true)
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    onDone(false)
                }
            }, null)
        } catch (e: Exception) {
            AppState.log("خطا در ارسال تپ: ${e.message}")
            false
        }
        if (!dispatched) onDone(false)
    }
}

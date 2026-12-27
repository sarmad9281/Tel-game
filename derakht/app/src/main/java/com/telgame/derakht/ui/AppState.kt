package com.telgame.derakht.ui

import java.util.concurrent.CopyOnWriteArrayList

object AppState {
    @Volatile var isCaptureRunning: Boolean = false
    @Volatile var isPaused: Boolean = false
    @Volatile var isAccessibilityConnected: Boolean = false
    @Volatile var dryRunMode: Boolean = true
    @Volatile var tapCount: Int = 0
    @Volatile var lastStatus: String = "آماده"
    @Volatile var lastBranch: String = "-"
    @Volatile var lastAction: String = "-"

    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyChanged() {
        listeners.forEach { it() }
    }

    fun resetCounters() {
        tapCount = 0
        lastBranch = "-"
        lastAction = "-"
        lastStatus = "آماده"
        notifyChanged()
    }
}

package com.telgame.derakht.capture

import android.graphics.Bitmap
import com.telgame.derakht.core.Action
import com.telgame.derakht.core.BranchSnapshot
import com.telgame.derakht.core.DecisionEngine

data class FrameResult(
    val detection: BranchDetection,
    val buttons: ButtonLayout,
    val action: Action
)

class FrameAnalyzer(
    private val engine: DecisionEngine = DecisionEngine()
) {
    private var cachedButtons: ButtonLayout? = null

    fun analyze(bitmap: Bitmap, timestampMs: Long = System.currentTimeMillis()): FrameResult {
        val buttons = cachedButtons ?: ButtonDetector.detect(bitmap).also {
            if (it.found) cachedButtons = it
        }
        val detection = BranchDetector.detect(bitmap)
        val snapshot = BranchSnapshot(
            lowestBranch = detection.lowestBranch,
            branchStack = detection.branchStack,
            playerSide = detection.playerSide,
            buttonsFound = buttons.found,
            confidence = detection.confidence,
            timestampMs = timestampMs
        )
        val action = engine.decide(snapshot)
        return FrameResult(detection, buttons, action)
    }

    fun reset() {
        cachedButtons = null
        engine.reset()
    }
}

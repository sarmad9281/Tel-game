package com.telgame.mathbattle.capture

import android.graphics.Bitmap
import com.telgame.mathbattle.core.ButtonObs
import kotlin.math.max

/**
 * One-frame analysis WITHOUT any OCR library:
 *  - equation text from EquationTemplateReader (pure pixel template
 *    matching, templates derived from a real game screenshot),
 *  - button identity from ButtonDetector colour clusters.
 *
 * No ML Kit, no native OCR engine, no network: the APK stays tiny
 * (see README size report). Unknown glyphs make the reader return
 * confidence 0.0, and the DecisionEngine then abstains.
 *
 * "ocrConfidence" here is the template-match confidence proxy:
 * all glyphs matched closely = 0.95, matched loosely = 0.85,
 * any unknown glyph / nothing found = 0.0. The engine additionally
 * requires the same result on 2+ consecutive stable frames.
 */
class FrameAnalyzer {

    data class Analysis(
        val ocrText: String,
        val ocrConfidence: Double,
        val checkButton: ButtonObs?,
        val crossButton: ButtonObs?,
        /** Always false now: identity comes from colour clusters only. */
        val identityConflict: Boolean = false
    ) {
        companion object {
            val EMPTY = Analysis("", 0.0, null, null)
        }
    }

    fun analyzeBlocking(bitmap: Bitmap): Analysis {
        // Downscale once for both detectors (coords scaled back for buttons).
        var scaled: Bitmap = bitmap
        var coordScale = 1f
        val maxDim = 1280
        val largest = max(bitmap.width, bitmap.height)
        if (largest > maxDim) {
            val factor = maxDim.toFloat() / largest.toFloat()
            val nw = (bitmap.width * factor).toInt().coerceAtLeast(1)
            val nh = (bitmap.height * factor).toInt().coerceAtLeast(1)
            scaled = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
            coordScale = bitmap.width.toFloat() / nw.toFloat()
        }
        try {
            val reading = try {
                EquationTemplateReader.read(scaled)
            } catch (e: Exception) {
                EquationTemplateReader.Result("", 0.0)
            }
            // No '=' in the read text => the engine will abstain with
            // NO_EQUATION regardless of buttons: skip the (relatively
            // expensive) button scan on such frames.
            val detection = if ('=' in reading.text) {
                try {
                    ButtonDetector.detect(scaled, coordScale)
                } catch (e: Exception) {
                    ButtonDetector.Result(null, null)
                }
            } else {
                ButtonDetector.Result(null, null)
            }
            return Analysis(
                ocrText = reading.text,
                ocrConfidence = reading.confidence,
                checkButton = detection.check,
                crossButton = detection.cross,
                identityConflict = false
            )
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    fun close() {
        // No recognizer to close: the template reader is stateless.
    }
}

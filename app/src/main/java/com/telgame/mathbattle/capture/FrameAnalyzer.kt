package com.telgame.mathbattle.capture

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.telgame.mathbattle.core.ButtonKind
import com.telgame.mathbattle.core.ButtonObs
import com.telgame.mathbattle.core.EquationParser
import java.util.concurrent.TimeUnit
import kotlin.math.hypot
import kotlin.math.max

/**
 * One-frame analysis: ML Kit on-device OCR (Latin model, bundled with the
 * app — no network, no INTERNET permission) + colour button detection +
 * OCR-glyph cross-check.
 *
 * IMPORTANT (honest limitation): ML Kit Text Recognition v2 does NOT expose
 * per-character confidence scores. Our "ocrConfidence" is therefore a CLI
 * proxy computed here: strict parse = 0.95, confusable-corrected parse =
 * 0.85, no parse = 0.50, OCR failure = 0.0. The DecisionEngine additionally
 * requires the same result on 2+ consecutive stable frames, which is the
 * real confidence mechanism.
 */
class FrameAnalyzer {

    data class Analysis(
        val ocrText: String,
        val ocrConfidence: Double,
        val checkButton: ButtonObs?,
        val crossButton: ButtonObs?,
        val identityConflict: Boolean
    ) {
        companion object {
            val EMPTY = Analysis("", 0.0, null, null, false)
        }
    }

    private val recognizer: TextRecognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    fun analyzeBlocking(bitmap: Bitmap): Analysis {
        // --- OCR (blocking await on the capture/analyzer thread) ---
        val visionText = try {
            val task = recognizer.process(InputImage.fromBitmap(bitmap, 0))
            Tasks.await(task, 3, TimeUnit.SECONDS)
        } catch (e: Exception) {
            return Analysis.EMPTY
        }
        val fullText = visionText.text ?: ""

        // --- colour buttons on a downscaled copy (coords scaled back) ---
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
        val detection = try {
            ButtonDetector.detect(scaled, coordScale)
        } catch (e: Exception) {
            ButtonDetector.Result(null, null)
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }

        // --- OCR glyphs (✓/✗ elements) for identity cross-check ---
        val glyphs = mutableListOf<Pair<ButtonKind, Pair<Float, Float>>>()
        try {
            for (block in visionText.textBlocks) {
                for (line in block.lines) {
                    for (el in line.elements) {
                        val t = el.text.trim()
                        val box: Rect? = el.boundingBox
                        if (box == null || t.length > 2) continue
                        val kind = when (t) {
                            "✓", "✔" -> ButtonKind.CHECK
                            "✗", "✘", "✕", "✖" -> ButtonKind.CROSS
                            else -> null
                        } ?: continue
                        glyphs.add(kind to (box.exactCenterX() to box.exactCenterY()))
                    }
                }
            }
        } catch (ignored: Exception) {
            // Glyph association is best-effort; colour identity still applies.
        }

        var conflict = false
        fun associate(btn: ButtonObs?): ButtonObs? {
            if (btn == null) return null
            val box = detection.boxes[btn.kind]
            val radius = if (box != null) {
                max(box[2] - box[0], box[3] - box[1]) * 1.1f
            } else {
                120f
            }
            var nearest: Pair<ButtonKind, Pair<Float, Float>>? = null
            var nearestDist = Double.MAX_VALUE
            for (g in glyphs) {
                val d = hypot((g.second.first - btn.x).toDouble(), (g.second.second - btn.y).toDouble())
                if (d < nearestDist) {
                    nearestDist = d
                    nearest = g
                }
            }
            val g = nearest ?: return btn
            if (nearestDist > radius) return btn
            return if (g.first == btn.kind) {
                btn.copy(source = "glyph+color", confidence = maxOf(btn.confidence, 0.90))
            } else {
                conflict = true
                btn
            }
        }

        var check = associate(detection.check)
        var cross = associate(detection.cross)

        // Glyph-only fallback per kind (e.g. monochrome buttons).
        fun glyphButton(kind: ButtonKind): ButtonObs? {
            val g = glyphs.firstOrNull { it.first == kind } ?: return null
            return ButtonObs(kind, g.second.first, g.second.second, 0.75, "glyph")
        }
        if (check == null) check = glyphButton(ButtonKind.CHECK)
        if (cross == null) cross = glyphButton(ButtonKind.CROSS)

        // --- OCR confidence proxy (see class doc) ---
        val candidates = EquationParser.extractCandidates(fullText)
        val confidence = when {
            candidates.isEmpty() -> 0.50
            candidates.any { !it.corrected } -> 0.95
            else -> 0.85
        }

        return Analysis(fullText, confidence, check, cross, conflict)
    }

    fun close() {
        try {
            recognizer.close()
        } catch (ignored: Exception) {
        }
    }
}

package com.telgame.derakht.capture

import android.graphics.Bitmap

data class ButtonLayout(
    val leftX: Float,
    val leftY: Float,
    val rightX: Float,
    val rightY: Float,
    val found: Boolean,
    val confidence: Float
)

/**
 * Finds the two large circular wooden arrow buttons at the bottom of the
 * LumberJack screen (left arrow <- and right arrow ->).
 */
object ButtonDetector {

    fun detect(bitmap: Bitmap): ButtonLayout {
        val w = bitmap.width
        val h = bitmap.height
        val yStart = (h * 0.69f).toInt()
        val yEnd = (h * 0.94f).toInt()
        val regionH = (yEnd - yStart).coerceAtLeast(1)

        val pixels = IntArray(w * regionH)
        bitmap.getPixels(pixels, 0, w, 0, yStart, w, regionH)

        val step = (w / 100).coerceAtLeast(3)
        var leftSumX = 0L
        var leftSumY = 0L
        var leftCount = 0
        var rightSumX = 0L
        var rightSumY = 0L
        var rightCount = 0

        val midX = w / 2
        var yy = 0
        while (yy < regionH) {
            val rowOff = yy * w
            var x = (w * 0.08f).toInt()
            while (x < (w * 0.92f).toInt()) {
                val p = pixels[rowOff + x]
                if (isWoodButton(p)) {
                    if (x < midX) {
                        leftSumX += x
                        leftSumY += (yStart + yy)
                        leftCount++
                    } else {
                        rightSumX += x
                        rightSumY += (yStart + yy)
                        rightCount++
                    }
                }
                x += step
            }
            yy += step
        }

        val found = leftCount > 40 && rightCount > 40
        if (!found) {
            // Safe fallback coordinates matching standard LumberJack portrait layout
            return ButtonLayout(
                leftX = w * 0.30f,
                leftY = h * 0.82f,
                rightX = w * 0.70f,
                rightY = h * 0.82f,
                found = false,
                confidence = 0f
            )
        }

        return ButtonLayout(
            leftX = leftSumX.toFloat() / leftCount,
            leftY = leftSumY.toFloat() / leftCount,
            rightX = rightSumX.toFloat() / rightCount,
            rightY = rightSumY.toFloat() / rightCount,
            found = true,
            confidence = 1.0f
        )
    }

    private fun isWoodButton(pixel: Int): Boolean {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        return r in 170..248 && g in 135..220 && b in 75..175 && (r - b) > 40 && r >= g
    }
}

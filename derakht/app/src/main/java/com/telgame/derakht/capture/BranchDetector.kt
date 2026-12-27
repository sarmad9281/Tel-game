package com.telgame.derakht.capture

import android.graphics.Bitmap
import com.telgame.derakht.core.Side
import kotlin.math.abs

data class BranchDetection(
    val lowestBranch: Side,
    val branchStack: List<Side>,
    val playerSide: Side,
    val confidence: Float
)

/**
 * Fast color/geometry detector for Telegram LumberJack branches.
 * Uses bulk Bitmap.getPixels() with coarse sampling so it runs in a few milliseconds
 * on any Android device with zero external libraries.
 */
object BranchDetector {

    fun detect(bitmap: Bitmap): BranchDetection {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 64 || h < 64) {
            return BranchDetection(Side.NONE, emptyList(), Side.NONE, 0f)
        }

        val yStart = (h * 0.16f).toInt()
        val yEnd = (h * 0.56f).toInt()
        val regionH = (yEnd - yStart).coerceAtLeast(1)

        val xLeftStart = (w * 0.14f).toInt()
        val xLeftEnd = (w * 0.42f).toInt()
        val xRightStart = (w * 0.58f).toInt()
        val xRightEnd = (w * 0.86f).toInt()

        val pixels = IntArray(w * regionH)
        bitmap.getPixels(pixels, 0, w, 0, yStart, w, regionH)

        // Step rows into vertical bands (~3.2% of screen height per band)
        val bandHeight = (h * 0.032f).toInt().coerceAtLeast(8)
        val stepX = (w / 120).coerceAtLeast(2)
        val stepY = (h / 240).coerceAtLeast(2)

        val branchStack = mutableListOf<Side>()
        var lastBandSide = Side.NONE
        var lowestBranch = Side.NONE
        var lowestConfidence = 0f

        var yRel = regionH - 1
        while (yRel >= 0) {
            val bandTop = (yRel - bandHeight + 1).coerceAtLeast(0)
            var leftScore = 0
            var rightScore = 0
            var leftSamples = 0
            var rightSamples = 0

            var yy = bandTop
            while (yy <= yRel) {
                val rowOff = yy * w
                var x = xLeftStart
                while (x < xLeftEnd) {
                    val p = pixels[rowOff + x]
                    if (isBranchOrLeaf(p)) leftScore++
                    leftSamples++
                    x += stepX
                }
                x = xRightStart
                while (x < xRightEnd) {
                    val p = pixels[rowOff + x]
                    if (isBranchOrLeaf(p)) rightScore++
                    rightSamples++
                    x += stepX
                }
                yy += stepY
            }

            val leftRatio = if (leftSamples > 0) leftScore.toFloat() / leftSamples else 0f
            val rightRatio = if (rightSamples > 0) rightScore.toFloat() / rightSamples else 0f

            val bandSide = when {
                leftRatio > 0.25f && leftRatio > rightRatio + 0.10f -> Side.LEFT
                rightRatio > 0.25f && rightRatio > leftRatio + 0.10f -> Side.RIGHT
                else -> Side.NONE
            }

            if (bandSide != Side.NONE) {
                val conf = abs(leftRatio - rightRatio).coerceIn(0f, 1f)
                if (lowestBranch == Side.NONE) {
                    lowestBranch = bandSide
                    lowestConfidence = (conf * 2.5f).coerceIn(0.5f, 1.0f)
                }
                if (bandSide != lastBandSide) {
                    branchStack.add(bandSide)
                    lastBandSide = bandSide
                }
            } else {
                lastBandSide = Side.NONE
            }

            yRel -= bandHeight
        }

        val playerSide = detectPlayerSide(bitmap)
        return BranchDetection(
            lowestBranch = lowestBranch,
            branchStack = branchStack,
            playerSide = playerSide,
            confidence = if (lowestBranch != Side.NONE) lowestConfidence else 0.1f
        )
    }

    private fun detectPlayerSide(bitmap: Bitmap): Side {
        val w = bitmap.width
        val h = bitmap.height
        val yStart = (h * 0.49f).toInt()
        val yEnd = (h * 0.61f).toInt()
        val regionH = (yEnd - yStart).coerceAtLeast(1)
        val pixels = IntArray(w * regionH)
        bitmap.getPixels(pixels, 0, w, 0, yStart, w, regionH)

        var leftRed = 0
        var rightRed = 0
        val step = (w / 100).coerceAtLeast(2)
        var yy = 0
        while (yy < regionH) {
            val rowOff = yy * w
            var x = (w * 0.22f).toInt()
            while (x < (w * 0.44f).toInt()) {
                if (isRedShirt(pixels[rowOff + x])) leftRed++
                x += step
            }
            x = (w * 0.56f).toInt()
            while (x < (w * 0.78f).toInt()) {
                if (isRedShirt(pixels[rowOff + x])) rightRed++
                x += step
            }
            yy += step
        }
        return when {
            leftRed > rightRed + 6 && leftRed > 10 -> Side.LEFT
            rightRed > leftRed + 6 && rightRed > 10 -> Side.RIGHT
            else -> Side.NONE
        }
    }

    private fun isBranchOrLeaf(pixel: Int): Boolean {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        // Branch wood brown
        val isBrown = r in 120..215 && g in 75..165 && b in 30..115 && (r - b) > 45 && r > g
        // Branch bush green
        val isGreen = g in 125..235 && r in 75..185 && b in 35..135 && (g - r) > 15 && (g - b) > 35
        return isBrown || isGreen
    }

    private fun isRedShirt(pixel: Int): Boolean {
        val r = (pixel ushr 16) and 0xFF
        val g = (pixel ushr 8) and 0xFF
        val b = pixel and 0xFF
        return r > 165 && g < 100 && b < 100 && (r - g) > 70
    }
}

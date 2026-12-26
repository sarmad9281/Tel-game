package com.telgame.mathbattle.capture

import android.graphics.Bitmap
import android.graphics.Color
import com.telgame.mathbattle.core.ButtonKind
import com.telgame.mathbattle.core.ButtonObs
import java.util.ArrayDeque

/**
 * Colour-blob button detector. Mirror of tools/harness/button_detector_synth.py:
 * sampled pixels -> green/red dominant classification -> 24px grid buckets ->
 * largest 4-connected cluster per colour -> centroid.
 *
 * Identity comes from COLOUR (green = CHECK, red = CROSS), never from
 * left/right position. Tiny decoy dots and frame-dominant colours are
 * rejected by area. [coordScale] maps bitmap coordinates back to the
 * original screen coordinates when a downscaled copy was analysed.
 */
object ButtonDetector {

    private const val CELL = 24

    data class Result(
        val check: ButtonObs?,
        val cross: ButtonObs?,
        /** Screen-space bounding boxes per kind, for glyph association. */
        val boxes: Map<ButtonKind, FloatArray> = emptyMap()
    )

    private fun classify(r: Int, g: Int, b: Int): ButtonKind? = when {
        g > r + 30 && g > b + 20 && g > 80 -> ButtonKind.CHECK
        r > g + 40 && r > b + 30 && r > 80 -> ButtonKind.CROSS
        else -> null
    }

    private fun areaConfidence(frac: Double): Double = when {
        frac >= 0.01 -> 0.90
        frac >= 0.003 -> 0.80
        frac >= 0.0008 -> 0.65
        else -> 0.50
    }

    /** cell -> [count, sumX, sumY] */
    private class Cluster(
        val count: Int,
        val cx: Float,
        val cy: Float,
        val box: FloatArray
    )

    private fun largestCluster(cells: Map<Pair<Int, Int>, LongArray>): Cluster? {
        val visited = HashSet<Pair<Int, Int>>()
        var best: Cluster? = null
        for (seed in cells.keys) {
            if (seed in visited) continue
            val queue = ArrayDeque<Pair<Int, Int>>()
            queue.add(seed)
            visited.add(seed)
            val comp = mutableListOf<Pair<Int, Int>>()
            while (!queue.isEmpty()) {
                val c = queue.poll()
                comp.add(c)
                val neighbours = listOf(c.first + 1 to c.second, c.first - 1 to c.second,
                    c.first to c.second + 1, c.first to c.second - 1)
                for (nb in neighbours) {
                    if (nb in cells && nb !in visited) {
                        visited.add(nb)
                        queue.add(nb)
                    }
                }
            }
            var count = 0L
            var sx = 0L
            var sy = 0L
            var minCx = Int.MAX_VALUE
            var minCy = Int.MAX_VALUE
            var maxCx = Int.MIN_VALUE
            var maxCy = Int.MIN_VALUE
            for (c in comp) {
                val v = cells.getValue(c)
                count += v[0]; sx += v[1]; sy += v[2]
                minCx = minOf(minCx, c.first); maxCx = maxOf(maxCx, c.first)
                minCy = minOf(minCy, c.second); maxCy = maxOf(maxCy, c.second)
            }
            if (best == null || count > best.count) {
                best = Cluster(
                    count.toInt(),
                    sx.toFloat() / count,
                    sy.toFloat() / count,
                    floatArrayOf(
                        minCx * CELL.toFloat(), minCy * CELL.toFloat(),
                        (maxCx + 1) * CELL.toFloat(), (maxCy + 1) * CELL.toFloat()
                    )
                )
            }
        }
        return best
    }

    fun detect(bitmap: Bitmap, coordScale: Float = 1f): Result {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return Result(null, null)
        val step = maxOf(1, minOf(w, h) / 480)
        val grids = HashMap<ButtonKind, HashMap<Pair<Int, Int>, LongArray>>().apply {
            put(ButtonKind.CHECK, HashMap())
            put(ButtonKind.CROSS, HashMap())
        }
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val kind = classify(Color.red(px), Color.green(px), Color.blue(px))
                if (kind != null) {
                    val cell = (x / CELL) to (y / CELL)
                    val grid = grids.getValue(kind)
                    val slot = grid[cell]
                    if (slot == null) {
                        grid[cell] = longArrayOf(1L, x.toLong(), y.toLong())
                    } else {
                        slot[0]++; slot[1] += x; slot[2] += y
                    }
                }
                x += step
            }
            y += step
        }

        val frameArea = w.toDouble() * h.toDouble()
        val minArea = frameArea * 0.0005
        val maxArea = frameArea * 0.25
        val out = mutableMapOf<ButtonKind, ButtonObs>()
        val boxes = mutableMapOf<ButtonKind, FloatArray>()
        for (kind in ButtonKind.values()) {
            val cells = grids.getValue(kind).filterValues { it[0] >= 3 }
            val best = largestCluster(cells) ?: continue
            val area = best.count.toDouble() * step * step
            if (area < minArea || area > maxArea) continue
            out[kind] = ButtonObs(
                kind = kind,
                x = best.cx * coordScale,
                y = best.cy * coordScale,
                confidence = areaConfidence(area / frameArea),
                source = "color"
            )
            boxes[kind] = FloatArray(4) { best.box[it] * coordScale }
        }
        return Result(out[ButtonKind.CHECK], out[ButtonKind.CROSS], boxes)
    }
}

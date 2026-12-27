package com.telgame.mathbattle.capture

import android.graphics.Bitmap
import android.graphics.Color
import com.telgame.mathbattle.core.ButtonKind
import com.telgame.mathbattle.core.ButtonObs
import java.util.ArrayDeque

/**
 * Colour-blob button detector. Mirror of tools/harness/button_detector_synth.py:
 * sampled pixels -> green/red dominant classification -> 24px grid buckets ->
 * ALL 4-connected clusters per colour, keeping the largest button-sized one
 * (area 0.05%..15% of frame, bbox aspect 0.5..2.0) -> centroid. Multi-cluster
 * selection matters on the real game frame: the check button is the same teal
 * as the large game background (one giant cluster, rejected by area), while
 * the button itself is a separate compact circle on the white band below.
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
        // Real game teal is RGB ~(65,154,134): g-b is only 20, hence the
        // small b margin (calibrated on tools/harness/real/sample1.jpg).
        g > r + 30 && g > b + 10 && g > 80 -> ButtonKind.CHECK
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

    private fun allClusters(cells: Map<Int, LongArray>): List<Cluster> {
        val visited = HashSet<Int>()
        val clusters = mutableListOf<Cluster>()
        for (seed in cells.keys) {
            if (seed in visited) continue
            val queue = ArrayDeque<Int>()
            queue.add(seed)
            visited.add(seed)
            val comp = mutableListOf<Int>()
            while (!queue.isEmpty()) {
                val c = queue.poll()
                comp.add(c)
                // packed keys: (cellX shl 16) or cellY
                val neighbours = intArrayOf(c + 65536, c - 65536, c + 1, c - 1)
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
                val ccx = c shr 16
                val ccy = c and 0xFFFF
                minCx = minOf(minCx, ccx); maxCx = maxOf(maxCx, ccx)
                minCy = minOf(minCy, ccy); maxCy = maxOf(maxCy, ccy)
            }
            clusters.add(
                Cluster(
                    count.toInt(),
                    sx.toFloat() / count,
                    sy.toFloat() / count,
                    floatArrayOf(
                        minCx * CELL.toFloat(), minCy * CELL.toFloat(),
                        (maxCx + 1) * CELL.toFloat(), (maxCy + 1) * CELL.toFloat()
                    )
                )
            )
        }
        return clusters
    }

    fun detect(bitmap: Bitmap, coordScale: Float = 1f): Result {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return Result(null, null)
        // Buttons are large colour blobs: scanning ~140k pixels is plenty
        // and keeps per-frame latency low on modest phones.
        val step = maxOf(1, Math.round(Math.sqrt(w.toDouble() * h / 140000.0)).toInt())
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val grids = HashMap<ButtonKind, HashMap<Int, LongArray>>().apply {
            put(ButtonKind.CHECK, HashMap())
            put(ButtonKind.CROSS, HashMap())
        }
        var y = ((h * 0.60).toInt() / step) * step
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = pixels[y * w + x]
                val kind = classify(Color.red(px), Color.green(px), Color.blue(px))
                if (kind != null) {
                    val cell = ((x / CELL) shl 16) or (y / CELL)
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
        val maxArea = frameArea * 0.15
        val out = mutableMapOf<ButtonKind, ButtonObs>()
        val boxes = mutableMapOf<ButtonKind, FloatArray>()
        for (kind in ButtonKind.values()) {
            val cells = grids.getValue(kind).filterValues { it[0] >= 3 }
            // Largest BUTTON-SIZED cluster wins: giant colour regions (the
            // real game's teal background) fall outside the area window.
            var best: Cluster? = null
            for (cand in allClusters(cells)) {
                val candArea = cand.count.toDouble() * step * step
                if (candArea < minArea || candArea > maxArea) continue
                val bw = (cand.box[2] - cand.box[0]).coerceAtLeast(1f)
                val bh = (cand.box[3] - cand.box[1]).coerceAtLeast(1f)
                val aspect = bw / bh
                if (aspect < 0.5f || aspect > 2.0f) continue
                if (best == null || cand.count > best.count) best = cand
            }
            val chosen = best ?: continue
            val area = chosen.count.toDouble() * step * step
            out[kind] = ButtonObs(
                kind = kind,
                x = chosen.cx * coordScale,
                y = chosen.cy * coordScale,
                confidence = areaConfidence(area / frameArea),
                source = "color"
            )
            boxes[kind] = FloatArray(4) { chosen.box[it] * coordScale }
        }
        return Result(out[ButtonKind.CHECK], out[ButtonKind.CROSS], boxes)
    }
}

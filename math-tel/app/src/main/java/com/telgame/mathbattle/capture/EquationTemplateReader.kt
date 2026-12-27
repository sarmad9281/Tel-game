package com.telgame.mathbattle.capture

import android.graphics.Bitmap
import android.graphics.Color
import java.util.ArrayDeque

/**
 * Lightweight in-app equation reader: NO OCR library, no native code,
 * no network. Pure pixel logic, mirror of
 * tools/harness/template_reader_proto.py (validated offline on a real
 * MathBattle screenshot).
 *
 * Pipeline (on the downscaled frame):
 *  1. bright-pixel mask (near-white glyphs), grid step 2 in the y-band
 *     16%..62% of the frame (skips Telegram header, small SCORE label
 *     and the buttons),
 *  2. connected components; keep glyphs and their small parts, merge
 *     vertically stacked parts (the two bars of '=', ':', '÷'),
 *  3. group into lines, normalise each glyph to 16x24 bits,
 *  4. nearest-template match against GlyphTemplates (real glyphs taken
 *     from a real screenshot + generic fallback shapes).
 *
 * Unknown glyph -> '?' and confidence 0.0, so the decision engine
 * abstains instead of guessing. This reader is deliberately strict:
 * it only ever returns text it can match confidently.
 */
object EquationTemplateReader {

    private const val TW = 16
    private const val TH = 24

    data class Result(val text: String, val confidence: Double)

    private class Glyph(
        var minx: Int, var maxx: Int, var miny: Int, var maxy: Int,
        val cells: MutableList<Int>,
        val gw: Int,
        val step: Int,
        var parts: Int = 1
    ) {
        val bw: Int get() = maxx - minx
        val bh: Int get() = maxy - miny
        val cx: Float get() = (minx + maxx) / 2f
        val cy: Float get() = (miny + maxy) / 2f
    }

    private val templates: Map<Char, LongArray> =
        GlyphTemplates.GENERIC + GlyphTemplates.REAL

    fun read(bitmap: Bitmap): Result {
        var glyphs = segment(bitmap, dark = false)
        if (glyphs.isEmpty()) glyphs = segment(bitmap, dark = true)
        val lines = groupLines(glyphs)
        val outLines = mutableListOf<String>()
        var worst = 0.0
        var sawUnknown = glyphs.isEmpty()
        for (line in lines) {
            val widths = line.map { it.bw }.sorted()
            val medW = if (widths.isEmpty()) 1 else widths[widths.size / 2]
            val sb = StringBuilder()
            var prev: Glyph? = null
            for (g in line) {
                val words = glyphWords(g, bitmap.width)
                var bestCh = '?'
                var secondCh = '?'
                var bestDist = Int.MAX_VALUE
                var secondDist = Int.MAX_VALUE
                for ((ch, template) in templates) {
                    val d = hamming(words, template)
                    if (d < bestDist) {
                        secondDist = bestDist; secondCh = bestCh
                        bestDist = d; bestCh = ch
                    } else if (d < secondDist) {
                        secondDist = d; secondCh = ch
                    }
                }
                // '=' and ':' are both two stacked parts and can confuse
                // the bitset matcher after stretch-normalisation; the raw
                // glyph aspect separates them ('=' wide, ':' narrow).
                if ((bestCh == '=' || bestCh == ':') &&
                    (secondCh == '=' || secondCh == ':') && bestCh != secondCh
                ) {
                    val aspect = g.bw.toDouble() / maxOf(1, g.bh).toDouble()
                    bestCh = if (aspect >= 0.62) '=' else ':'
                }
                val dist = bestDist.toDouble() / (TW * TH)
                val dist2 = secondDist.toDouble() / (TW * TH)
                if (dist > worst) worst = dist
                // Accept a close match outright; accept a looser match
                // only when it wins by a clear margin over the runner-up.
                val accepted = dist <= 0.34 || (dist <= 0.42 && (dist2 - dist) >= 0.05)
                if (!accepted) sawUnknown = true
                val ch = if (accepted) bestCh else '?'
                val p = prev
                if (p != null && g.minx - p.maxx > 0.4f * medW) sb.append(' ')
                sb.append(ch)
                prev = g
            }
            outLines.add(sb.toString().trim())
        }
        val text = outLines.joinToString("\n")
        val confidence = when {
            sawUnknown -> 0.0
            worst <= 0.22 -> 0.95
            else -> 0.85
        }
        return Result(text, confidence)
    }

    private fun segment(bitmap: Bitmap, dark: Boolean): List<Glyph> {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return emptyList()
        val step = if (w > 700) 2 else 1
        val gw = (w + step - 1) / step
        val gh = (h + step - 1) / step
        val y0 = (h * 0.16).toInt()
        val y1 = (h * 0.62).toInt()  // 62%: timer progress bar (~65%) stays out
        val mask = ByteArray(gw * gh)
        // Bulk-fetch once: per-pixel getPixel() in this loop dominated
        // the per-frame latency on real phones.
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        var gy = 0
        while (gy < gh) {
            val y = gy * step
            if (y in y0..y1) {
                var gx = 0
                while (gx < gw) {
                    val px = pixels[y * w + gx * step]
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val mn = minOf(r, g, b)
                    val mx = maxOf(r, g, b)
                    val hit = if (dark) mx <= 120 else (mn >= 185 && mx - mn <= 70)
                    if (hit) {
                        mask[gy * gw + gx] = 1
                    }
                    gx++
                }
            }
            gy++
        }

        val visited = ByteArray(gw * gh)
        val comps = mutableListOf<Glyph>()
        for (start in mask.indices) {
            if (mask[start].toInt() == 0 || visited[start].toInt() != 0) continue
            val queue = ArrayDeque<Int>()
            queue.add(start)
            visited[start] = 1
            val cells = mutableListOf<Int>()
            var minGx = start % gw
            var maxGx = minGx
            var minGy = start / gw
            var maxGy = minGy
            while (!queue.isEmpty()) {
                val cur = queue.poll()
                cells.add(cur)
                val cx = cur % gw
                val cy = cur / gw
                if (cx < minGx) minGx = cx
                if (cx > maxGx) maxGx = cx
                if (cy < minGy) minGy = cy
                if (cy > maxGy) maxGy = cy
                val neighbours = intArrayOf(
                    if (cx > 0) cur - 1 else -1,
                    if (cx < gw - 1) cur + 1 else -1,
                    if (cy > 0) cur - gw else -1,
                    if (cy < gh - 1) cur + gw else -1
                )
                for (nb in neighbours) {
                    if (nb >= 0 && mask[nb].toInt() != 0 && visited[nb].toInt() == 0) {
                        visited[nb] = 1
                        queue.add(nb)
                    }
                }
            }
            comps.add(
                Glyph(
                    minGx * step, (maxGx + 1) * step,
                    minGy * step, (maxGy + 1) * step,
                    cells, gw, step
                )
            )
        }

        // Stage 1: glyphs and their small parts (bars of '=', dots of ':').
        val glyphs = comps.filter { c ->
            c.bh in 3 until (0.14 * h).toInt() + 1 &&
                c.bw >= 0.006 * w && c.bw <= 0.12 * w &&
                c.cells.size >= 3
        }.toMutableList()

        val fullHeights = glyphs.filter { it.bh >= 0.025 * h }.map { it.bh }.sorted()
        val medFull = if (fullHeights.isEmpty()) (0.03 * h).toInt()
        else fullHeights[fullHeights.size / 2]

        // Merge vertically stacked parts. The vertical-gap limit (well
        // below one full glyph height) prevents merging separate lines.
        var merged = true
        while (merged) {
            merged = false
            glyphs.sortWith(compareBy<Glyph> { it.cx }.thenBy { it.cy })
            outer@ for (i in glyphs.indices) {
                for (j in i + 1 until glyphs.size) {
                    val a = glyphs[i]
                    val b = glyphs[j]
                    val ox = minOf(a.maxx, b.maxx) - maxOf(a.minx, b.minx)
                    val narrow = minOf(a.bw, b.bw)
                    val ygap = maxOf(a.miny, b.miny) - minOf(a.maxy, b.maxy)
                    val combinedBh = maxOf(a.maxy, b.maxy) - minOf(a.miny, b.miny)
                    if (ox > 0.4f * narrow && ygap in 0 until (0.6f * medFull).toInt() &&
                        combinedBh <= 0.15 * h
                    ) {
                        a.cells.addAll(b.cells)
                        a.parts += b.parts
                        a.minx = minOf(a.minx, b.minx); a.maxx = maxOf(a.maxx, b.maxx)
                        a.miny = minOf(a.miny, b.miny); a.maxy = maxOf(a.maxy, b.maxy)
                        glyphs.removeAt(j)
                        merged = true
                        break@outer
                    }
                }
            }
        }

        // Stage 2: full-height glyphs, merged multi-part glyphs (such as
        // '='), and dash-like single bars.
        return glyphs.filter { g ->
            g.bh >= 0.025 * h || g.parts >= 2 ||
                // thin single bar ('-'/'−') — height-capped so the thick
                // timer progress bar can never masquerade as a minus sign
                (g.bw >= 0.015 * w && g.bh in 3..(0.012 * h).toInt() && g.bw >= 3 * g.bh) ||
                // small operator glyph such as '×' (shorter than digits)
                (g.bh >= 0.02 * h && g.bw >= 0.012 * w &&
                    g.bw.toDouble() / maxOf(1, g.bh) in 0.45..1.8)
        }
    }

    private fun groupLines(glyphs: List<Glyph>): List<MutableList<Glyph>> {
        if (glyphs.isEmpty()) return emptyList()
        val heights = glyphs.map { it.bh }.sorted()
        val medH = heights[heights.size / 2]
        val lines = mutableListOf<MutableList<Glyph>>()
        for (g in glyphs.sortedBy { it.cy }) {
            var placed = false
            for (line in lines) {
                val meanCy = line.sumOf { it.cy.toDouble() } / line.size // prefer stdlib sumOf(Double)
                if (kotlin.math.abs(g.cy - meanCy) < 0.6 * medH) {
                    line.add(g)
                    placed = true
                    break
                }
            }
            if (!placed) lines.add(mutableListOf(g))
        }
        for (line in lines) line.sortBy { it.minx }
        lines.sortBy { line -> line.sumOf { it.cy.toDouble() } / line.size }
        return lines
    }

    /** Normalise a glyph component to TW x TH bits, packed into 6 Longs. */
    private fun glyphWords(g: Glyph, @Suppress("UNUSED_PARAMETER") bitmapWidth: Int): LongArray {
        val cellSet = HashSet<Int>(g.cells)
        val words = LongArray(6)
        val bw = maxOf(1, g.bw)
        val bh = maxOf(1, g.bh)
        for (ty in 0 until TH) {
            val cyPx = g.miny + ((ty + 0.5) * bh / TH).toInt()
            val gy = minOf(g.gw - 1, cyPx / g.step)
            for (tx in 0 until TW) {
                val cxPx = g.minx + ((tx + 0.5) * bw / TW).toInt()
                val gx = minOf(g.gw - 1, cxPx / g.step)
                if (cellSet.contains(gy * g.gw + gx)) {
                    val bit = ty * TW + tx
                    words[bit / 64] = words[bit / 64] or (1L shl (bit % 64))
                }
            }
        }
        return words
    }

    private fun hamming(words: LongArray, template: LongArray): Int {
        var dist = 0
        for (i in words.indices) {
            dist += java.lang.Long.bitCount(words[i] xor template[i])
        }
        return dist
    }
}

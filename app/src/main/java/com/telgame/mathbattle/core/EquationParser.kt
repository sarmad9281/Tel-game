package com.telgame.mathbattle.core

import java.math.BigInteger
import java.text.Normalizer as JavaNormalizer

/**
 * Pure-Kotlin mirror of tools/harness/mathbattle_core.py (normalisation,
 * exact parser, candidate extraction). No Android imports: unit-testable
 * on the plain JVM. Keep the two implementations in sync.
 */

class ParseException(message: String) : Exception(message)

/** Normalises OCR text into: digits, '.', operators, parentheses, '='. */
object TextNormalizer {

    private val opMap = listOf(
        '×' to "*", '✕' to "*", '✖' to "*", '✗' to "*",
        '·' to "*", '•' to "*", '∙' to "*",
        '÷' to "/", '➗' to "/", '∕' to "/",
        '−' to "-", '–' to "-", '—' to "-", '‒' to "-",
        '٫' to ".",      // Arabic decimal separator
        '٬' to ","       // Arabic thousands separator (grouping handled below)
    )

    private val xPattern = Regex("""(?<=[0-9\)])\s*[xX]\s*(?=[0-9\(])""")
    private val xPatternNeg = Regex("""(?<=[0-9\)])\s*[xX]\s*(?=-[0-9])""")
    private val thousandsPattern = Regex("""\d{1,3}(?:,\d{3})+(?![\d,])""")
    private val decimalCommaPattern = Regex("""(?<=\d),(?=\d)""")

    fun normalize(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = JavaNormalizer.normalize(raw, JavaNormalizer.Form.NFKC)
        // Persian digits U+06F0.. and Arabic-Indic digits U+0660..
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(
                when {
                    ch in '۰'..'۹' -> '0' + (ch - '۰')
                    ch in '٠'..'٩' -> '0' + (ch - '٠')
                    else -> ch
                }
            )
        }
        s = sb.toString()
        for ((k, v) in opMap) s = s.replace(k.toString(), v)
        s = xPattern.replace(s, "*")
        s = xPatternNeg.replace(s, "*")
        s = thousandsPattern.replace(s) { it.value.replace(",", "") }
        s = decimalCommaPattern.replace(s, ".")
        return s
    }
}

data class Candidate(
    val rawLhs: String,
    val normalizedLhs: String,
    val rhsToken: String,
    val computed: Fraction,
    val shown: Fraction,
    val corrected: Boolean = false
) {
    val isCorrect: Boolean get() = computed == shown

    val key: String
        get() = "${normalizedLhs.replace(Regex("""\s+"""), "")}=${shown.toDisplayString()}"

    val display: String
        get() = "${rawLhs.replace(Regex("""\s+"""), " ").trim()} = $rhsToken"
}

object EquationParser {

    private enum class TokKind { NUM, OP, LPAREN, RPAREN }
    private data class Tok(val kind: TokKind, val num: String = "", val op: Char = ' ')

    private val lhsAllowed = Regex("""^[0-9\.\+\-\*/\%\^\(\)\:\sOoQlISB|]+$""")
    private val numberInLhs = Regex("""\d+(?:\.\d*)?|\.\d+""")
    private val rhsPattern = Regex("""^\s*([+-]?(?:[\dOoQlI|]+(?:\.[\dOoQlI|]*)?|\.\d+))""")
    private val tailStrip = Regex("""[✓✔✗✘✕✖\?\.!,،؛\s]""")
    private val digitSearch = Regex("""\d""")
    private const val LHS_SCAN_CHARS = "0123456789.+-*/%^(): \tOoQlISB|"
    private const val OPERATOR_CHARS = "+-*/%^:"

    // ------------------------------------------------------------------
    // Exact evaluator
    //   expr   := term (('+'|'-') term)*
    //   term   := factor (('*'|'/'|'%') factor)*
    //   factor := unary ('^' factor)?
    //   unary  := ('-'|'+') unary | atom
    //   atom   := NUMBER | '(' expr ')'
    // ------------------------------------------------------------------

    fun evaluate(lhs: String): Fraction {
        if (lhs.length > 120) throw ParseException("expression too long")
        val toks = tokenize(lhs)
        if (toks.isEmpty()) throw ParseException("empty expression")
        val p = Parser(toks)
        val v = p.expr()
        if (p.index != toks.size) throw ParseException("trailing tokens")
        if (v.numerator.abs() > BigInteger.TEN.pow(18) ||
            v.denominator > BigInteger.TEN.pow(12)
        ) throw ParseException("result magnitude out of supported range")
        return v
    }

    private fun tokenize(lhs: String): List<Tok> {
        val toks = mutableListOf<Tok>()
        var i = 0
        val text = lhs.trim()
        while (i < text.length) {
            val c = text[i]
            when {
                c.isWhitespace() -> i++
                c.isDigit() || c == '.' -> {
                    val start = i
                    var dots = 0
                    var digits = 0
                    while (i < text.length && (text[i].isDigit() || text[i] == '.')) {
                        if (text[i] == '.') dots++ else digits++
                        i++
                    }
                    val num = text.substring(start, i)
                    if (dots > 1 || digits == 0) throw ParseException("bad number '$num'")
                    if (num.replace(".", "").length > 12) throw ParseException("number too long")
                    toks.add(Tok(TokKind.NUM, num = num))
                }
                c == '(' -> { toks.add(Tok(TokKind.LPAREN)); i++ }
                c == ')' -> { toks.add(Tok(TokKind.RPAREN)); i++ }
                c in "+-*/%^" -> { toks.add(Tok(TokKind.OP, op = c)); i++ }
                c == ':' -> { toks.add(Tok(TokKind.OP, op = '/')); i++ }
                else -> throw ParseException("unexpected char '$c'")
            }
        }
        return toks
    }

    private class Parser(private val toks: List<Tok>) {
        var index: Int = 0
            private set

        private fun peek(): TokKind? = toks.getOrNull(index)?.kind
        private fun peekOp(): Char? =
            toks.getOrNull(index)?.takeIf { it.kind == TokKind.OP }?.op

        private fun next(): Tok = toks[index++]

        fun expr(): Fraction {
            var v = term()
            while (peek() == TokKind.OP && (peekOp() == '+' || peekOp() == '-')) {
                val op = next().op
                val rhs = term()
                v = if (op == '+') v + rhs else v - rhs
            }
            return v
        }

        private fun term(): Fraction {
            var v = factor()
            while (peek() == TokKind.OP && peekOp() in listOf('*', '/', '%')) {
                val op = next().op
                val rhs = factor()
                v = when (op) {
                    '*' -> v * rhs
                    '/' -> {
                        if (rhs == Fraction.ZERO) throw ParseException("division by zero")
                        v / rhs
                    }
                    else -> { // '%': integers only, non-negative school remainder
                        if (v.denominator != BigInteger.ONE || rhs.denominator != BigInteger.ONE)
                            throw ParseException("modulo needs integers")
                        if (rhs == Fraction.ZERO || v < Fraction.ZERO || rhs < Fraction.ZERO)
                            throw ParseException("modulo operand out of supported range")
                        Fraction.of(v.numerator % rhs.numerator, BigInteger.ONE)
                    }
                }
            }
            return v
        }

        private fun factor(): Fraction {
            val base = unary()
            if (peek() == TokKind.OP && peekOp() == '^') {
                next()
                val exp = factor() // right-associative
                if (exp.denominator != BigInteger.ONE ||
                    exp.numerator.abs() > BigInteger.valueOf(12)
                ) throw ParseException("unsupported exponent")
                val e = exp.numerator.toInt()
                if (base == Fraction.ZERO && e < 0) throw ParseException("zero to negative power")
                if (base.numerator.abs() > BigInteger.TEN.pow(6) ||
                    base.denominator > BigInteger.TEN.pow(6)
                ) throw ParseException("power operand too large")
                return base.powInt(e)
            }
            return base
        }

        private fun unary(): Fraction {
            return when {
                peek() == TokKind.OP && peekOp() == '-' -> { next(); -unary() }
                peek() == TokKind.OP && peekOp() == '+' -> { next(); unary() }
                else -> atom()
            }
        }

        private fun atom(): Fraction {
            return when (peek()) {
                TokKind.NUM -> Fraction.fromDecimal(next().num)
                TokKind.LPAREN -> {
                    next()
                    val v = expr()
                    if (peek() != TokKind.RPAREN) throw ParseException("missing ')'")
                    next()
                    v
                }
                else -> throw ParseException("expected number or '('")
            }
        }
    }

    // ------------------------------------------------------------------
    // Candidate extraction (same rules as the Python harness)
    // ------------------------------------------------------------------

    private fun lhsAround(text: String, eqIndex: Int): String {
        var start = eqIndex
        while (start > 0 && text[start - 1] in LHS_SCAN_CHARS) start--
        return text.substring(start, eqIndex).trim()
    }

    private fun confusableVariants(lhs: String): List<String> {
        val variants = mutableListOf<String>()
        fun mapChars(s: String, m: Map<Char, Char>): String =
            s.map { m[it] ?: it }.joinToString("")

        val v = mapChars(lhs, mapOf('O' to '0', 'o' to '0', 'Q' to '0'))
        if (v != lhs) variants.add(v)
        val v2 = mapChars(lhs, mapOf('l' to '1', 'I' to '1', '|' to '1', '!' to '1'))
        if (v2 != lhs) variants.add(v2)
        var v3 = Regex("""(?<=[0-9\+\-\*/\(])S(?=[0-9\+\-\*/\)])""").replace(lhs, "5")
        v3 = Regex("""(?<=[0-9\+\-\*/\(])B(?=[0-9\+\-\*/\)])""").replace(v3, "8")
        if (v3 != lhs) variants.add(v3)
        val both = mapChars(v, mapOf('l' to '1', 'I' to '1', '|' to '1', '!' to '1'))
        if (both != lhs && both !in variants) variants.add(both)
        return variants
    }

    fun extractCandidates(rawText: String?): List<Candidate> {
        val text = TextNormalizer.normalize(rawText).replace("\n", " ")
        val out = mutableListOf<Candidate>()
        val seen = mutableSetOf<String>()
        var i = 0
        while (true) {
            val eq = text.indexOf('=', i)
            if (eq < 0) break
            i = eq + 1
            var lhs = lhsAround(text, eq).trimStart(' ', '\t', ':', '*', '/', '%', '^')
            if (lhs.isEmpty() || !lhsAllowed.matches(lhs)) continue
            if (numberInLhs.findAll(lhs).count() < 2) continue
            if (lhs.none { it in OPERATOR_CHARS }) continue

            val rest = text.substring(eq + 1)
            val m = rhsPattern.find(rest) ?: continue
            val rhsRaw = m.groupValues[1]
            val rhsToken = rhsRaw.map {
                when (it) {
                    'O', 'o', 'Q' -> '0'
                    'l', 'I', '|' -> '1'
                    else -> it
                }
            }.joinToString("")
            val rhsCorrected = rhsToken != rhsRaw
            if (rhsToken.replace(".", "").trimStart('+', '-').length > 12) continue

            var tail = rest.substring(m.range.last + 1).trim()
            tail = tailStrip.replace(tail, "")
            if (tail.isNotEmpty() && tail[0] !in "=+*/%^-0123456789" && digitSearch.containsMatchIn(tail)) continue
            if (tail.startsWith("=")) continue

            val shown = try {
                Fraction.fromDecimal(rhsToken)
            } catch (e: Exception) {
                continue
            }

            var computed: Fraction? = null
            var corrected = rhsCorrected
            // Try the maximal LHS first, then suffixes at whitespace
            // boundaries. Drops glued junk like "SCORE:0" in front of a
            // two-line equation (real MathBattle frame); every suffix must
            // still parse as a standalone equation (>= 2 numbers + operator).
            val lhsAttempts = mutableListOf(lhs)
            for (idx in lhs.indices) {
                if (lhs[idx].isWhitespace()) {
                    val suffix = lhs.substring(idx).trimStart(' ', '\t', ':', '*', '/', '%', '^')
                    if (suffix.isNotEmpty() && suffix != lhs) lhsAttempts.add(suffix)
                }
            }
            for (attempt in lhsAttempts) {
                if (numberInLhs.findAll(attempt).count() < 2) continue
                if (attempt.none { it in OPERATOR_CHARS }) continue
                try {
                    computed = evaluate(attempt)
                    lhs = attempt
                    break
                } catch (e: ParseException) {
                    for (variant in confusableVariants(attempt)) {
                        try {
                            computed = evaluate(variant)
                            lhs = variant
                            corrected = true
                            break
                        } catch (ignored: ParseException) {
                        }
                    }
                    if (computed != null) break
                }
            }
            if (computed == null) continue

            val cand = Candidate(lhs, lhs, rhsToken, computed, shown, corrected)
            if (seen.add(cand.key)) out.add(cand)
        }
        return out
    }
}

package com.telgame.mathbattle.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.math.BigInteger

/**
 * Mirrors tools/harness/vectors.json cases. The Python harness is the
 * executable reference; keep these in sync when logic changes.
 */
class EquationParserTest {

    private fun onlyCandidate(ocr: String): Candidate {
        val c = EquationParser.extractCandidates(ocr)
        assertEquals("expected exactly 1 candidate for '$ocr', got $c", 1, c.size)
        return c[0]
    }

    @Test
    fun basicCorrectAndWrong() {
        assertTrue(onlyCandidate("12 + 7 = 19").isCorrect)
        assertFalse(onlyCandidate("15 - 6 = 8").isCorrect)
        assertEquals("19", onlyCandidate("12 + 7 = 19").computed.toDisplayString())
    }

    @Test
    fun multidigitDivisionAndMultiplyGlyphs() {
        assertTrue(onlyCandidate("144 ÷ 12 = 12").isCorrect)
        assertTrue(onlyCandidate("6 x 7 = 42").isCorrect)
        assertTrue(onlyCandidate("6 × 7 = 42").isCorrect)
        assertFalse(onlyCandidate("20 : 4 = 6").isCorrect) // 20:4 = 5
    }

    @Test
    fun precedenceAndParentheses() {
        assertEquals("14", EquationParser.evaluate("2 + 3 * 4").toDisplayString())
        assertFalse(onlyCandidate("2 + 3 × 4 = 20").isCorrect)
        assertTrue(onlyCandidate("(8 + 2) × 3 = 30").isCorrect)
    }

    @Test
    fun persianAndArabicDigits() {
        assertTrue(onlyCandidate("۱۲ + ۵ = ۱۷").isCorrect)
        assertFalse(onlyCandidate("٩ - ٤ = ٤").isCorrect)
    }

    @Test
    fun decimalsCommasAndThousands() {
        assertTrue(onlyCandidate("12.5 + 7.5 = 20").isCorrect)
        assertTrue(onlyCandidate("12,5 + 7,5 = 20").isCorrect)
        assertTrue(onlyCandidate("1,250 + 250 = 1500").isCorrect)
        assertEquals("12.5", Fraction.fromDecimal("12.5").toDisplayString())
    }

    @Test
    fun exactFractionArithmeticNoFloat() {
        // 1/3 is not 0.33 — exact rational comparison must say "wrong".
        assertFalse(onlyCandidate("1 ÷ 3 = 0.33").isCorrect)
        assertEquals(Fraction.of(BigInteger.ONE, BigInteger.valueOf(3)), EquationParser.evaluate("1 / 3"))
    }

    @Test
    fun negativeResultAndSmallPower() {
        assertTrue(onlyCandidate("5 - 9 = -4").isCorrect)
        assertTrue(onlyCandidate("2 ^ 3 = 8").isCorrect)
    }

    @Test
    fun unsupportedCasesYieldNoCandidate() {
        assertTrue(EquationParser.extractCandidates("5 ÷ 0 = 0").isEmpty())
        assertTrue(EquationParser.extractCandidates("2 ^ 99 = 0").isEmpty())
        assertTrue(EquationParser.extractCandidates("x + 3 = 7").isEmpty())
        assertTrue(EquationParser.extractCandidates("Score 100").isEmpty())
    }

    @Test
    fun divisionByZeroThrows() {
        try {
            EquationParser.evaluate("5 / 0")
            fail("expected ParseException")
        } catch (expected: ParseException) {
            // expected
        }
    }

    @Test
    fun confusableCorrectionsAreMarked() {
        val o = onlyCandidate("10 + 10 = 2O")
        assertTrue(o.isCorrect)
        assertTrue(o.corrected)
        val l = onlyCandidate("1l + 3 = 14")
        assertTrue(l.isCorrect)
        assertTrue(l.corrected)
        assertFalse(onlyCandidate("12 + 7 = 19").corrected)
    }

    @Test
    fun junkAroundEquationStillExtracts() {
        assertTrue(onlyCandidate("MathBattle   12 + 7 = 19 ✓ ✗").isCorrect)
    }

    @Test
    fun realTwoLineEquationWithGluedScore() {
        // Real game frame: "SCORE:0" on its own line, equation split as
        // "2 + 50" / "= 53". 2+50=52, shown 53 -> wrong (cross).
        val cand = onlyCandidate("SCORE:0\n2 + 50\n= 53")
        assertEquals("52", cand.computed.toDisplayString())
        assertFalse(cand.isCorrect)
    }
}

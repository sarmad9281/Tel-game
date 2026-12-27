package com.telgame.mathbattle.core

import java.math.BigInteger

/**
 * Exact rational number (normalised: denominator > 0, gcd reduced).
 * Mirrors Python's fractions.Fraction used by the offline harness so the
 * Kotlin app and tools/harness/mathbattle_core.py agree bit-for-bit on
 * equation evaluation. No floating point is used anywhere.
 */
class Fraction private constructor(val numerator: BigInteger, val denominator: BigInteger) :
    Comparable<Fraction> {

    init {
        require(denominator != BigInteger.ZERO) { "zero denominator" }
    }

    operator fun plus(o: Fraction): Fraction =
        of(numerator * o.denominator + o.numerator * denominator, denominator * o.denominator)

    operator fun minus(o: Fraction): Fraction =
        of(numerator * o.denominator - o.numerator * denominator, denominator * o.denominator)

    operator fun times(o: Fraction): Fraction =
        of(numerator * o.numerator, denominator * o.denominator)

    operator fun div(o: Fraction): Fraction =
        of(numerator * o.denominator, denominator * o.numerator)

    operator fun unaryMinus(): Fraction = Fraction(-numerator, denominator)

    fun powInt(e: Int): Fraction {
        require(!(numerator == BigInteger.ZERO && e < 0)) { "zero to negative power" }
        return if (e >= 0) {
            of(numerator.pow(e), denominator.pow(e))
        } else {
            of(denominator.pow(-e), numerator.pow(-e))
        }
    }

    override fun compareTo(o: Fraction): Int =
        (numerator * o.denominator).compareTo(o.numerator * denominator)

    override fun equals(other: Any?): Boolean =
        other is Fraction && numerator == other.numerator && denominator == other.denominator

    override fun hashCode(): Int = 31 * numerator.hashCode() + denominator.hashCode()

    override fun toString(): String = toDisplayString()

    /** Decimal string when the fraction terminates, otherwise "num/den". */
    fun toDisplayString(): String {
        if (denominator == BigInteger.ONE) return numerator.toString()
        var x = denominator
        var twos = 0
        var fives = 0
        val two = BigInteger.valueOf(2)
        val five = BigInteger.valueOf(5)
        while (x > BigInteger.ONE && x.mod(two) == BigInteger.ZERO) { x /= two; twos++ }
        while (x > BigInteger.ONE && x.mod(five) == BigInteger.ZERO) { x /= five; fives++ }
        if (x != BigInteger.ONE) return "$numerator/$denominator"
        val places = maxOf(twos, fives)
        if (places == 0) return numerator.toString()
        val scaled = numerator * BigInteger.TEN.pow(places) / denominator
        val sign = if (scaled.signum() < 0) "-" else ""
        val digits = scaled.abs().toString().padStart(places + 1, '0')
        return sign + digits.dropLast(places) + "." + digits.takeLast(places)
    }

    companion object {
        val ZERO: Fraction = Fraction(BigInteger.ZERO, BigInteger.ONE)

        fun of(n: BigInteger, d: BigInteger): Fraction {
            require(d != BigInteger.ZERO) { "zero denominator" }
            var num = n
            var den = d
            if (den.signum() < 0) { num = -num; den = -den }
            val g = num.gcd(den).abs()
            if (g != BigInteger.ZERO && g != BigInteger.ONE) { num /= g; den /= g }
            if (num == BigInteger.ZERO) den = BigInteger.ONE
            return Fraction(num, den)
        }

        fun ofLong(n: Long): Fraction = of(BigInteger.valueOf(n), BigInteger.ONE)

        /** Parse "12", "-12.5", ".5", "12." exactly. Caller validates shape. */
        fun fromDecimal(tokenRaw: String): Fraction {
            var token = tokenRaw.trim()
            val neg = token.startsWith("-")
            if (token.startsWith("+") || token.startsWith("-")) token = token.substring(1)
            if (token.startsWith(".")) token = "0$token"
            if (token.endsWith(".")) token = "${token}0"
            val f = if (token.contains('.')) {
                val parts = token.split(".")
                val intPart = parts[0].ifEmpty { "0" }
                val fracPart = parts[1]
                of(BigInteger((intPart + fracPart).ifEmpty { "0" }), BigInteger.TEN.pow(fracPart.length))
            } else {
                of(BigInteger(token), BigInteger.ONE)
            }
            return if (neg) -f else f
        }
    }
}

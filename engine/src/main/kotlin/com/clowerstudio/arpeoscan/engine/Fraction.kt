package com.clowerstudio.arpeoscan.engine

/** Fraction exacte (équivalent de `fractions.Fraction` en Python), toujours réduite, dénominateur > 0. */
class Fraction private constructor(val num: Long, val den: Long, @Suppress("UNUSED_PARAMETER") reduced: Unit) :
    Comparable<Fraction> {

    operator fun plus(o: Fraction) = of(num * o.den + o.num * den, den * o.den)
    operator fun minus(o: Fraction) = of(num * o.den - o.num * den, den * o.den)
    operator fun times(o: Fraction) = of(num * o.num, den * o.den)
    operator fun times(o: Int) = of(num * o, den)
    operator fun div(o: Fraction) = of(num * o.den, den * o.num)
    operator fun div(o: Int) = of(num, den * o)

    fun abs() = if (num < 0) of(-num, den) else this

    /** Troncature vers zéro, comme `int(Fraction)`. */
    fun toInt(): Int = (num / den).toInt()
    fun toDouble(): Double = num.toDouble() / den

    /** Arrondi au pair le plus proche, comme `round(Fraction)`. */
    fun roundToInt(): Int {
        val floor = Math.floorDiv(num, den)
        val twice = 2 * Math.floorMod(num, den)
        return when {
            twice < den -> floor
            twice > den -> floor + 1
            floor % 2 == 0L -> floor
            else -> floor + 1
        }.toInt()
    }

    override fun compareTo(other: Fraction): Int = (num * other.den).compareTo(other.num * den)
    override fun equals(other: Any?) = other is Fraction && num == other.num && den == other.den
    override fun hashCode() = 31 * num.hashCode() + den.hashCode()
    override fun toString() = if (den == 1L) "$num" else "$num/$den"

    companion object {
        val ZERO = of(0, 1)
        val ONE = of(1, 1)

        fun of(num: Long, den: Long = 1): Fraction {
            if (den == 0L) throw ArithmeticException("Fraction($num, 0)")
            val g = gcd(kotlin.math.abs(num), kotlin.math.abs(den)).coerceAtLeast(1)
            val sign = if (den < 0) -1 else 1
            return Fraction(sign * num / g, sign * den / g, Unit)
        }

        fun of(num: Int, den: Int = 1) = of(num.toLong(), den.toLong())

        fun gcd(a: Long, b: Long): Long {
            var x = a
            var y = b
            while (y != 0L) {
                val t = x % y
                x = y
                y = t
            }
            return x
        }

        fun lcm(a: Long, b: Long): Long = a / gcd(a, b) * b

        /** Médiane exacte. */
        fun median(values: List<Fraction>): Fraction {
            val s = values.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
        }
    }
}

fun Iterable<Fraction>.sumFractions(): Fraction = fold(Fraction.ZERO) { a, b -> a + b }

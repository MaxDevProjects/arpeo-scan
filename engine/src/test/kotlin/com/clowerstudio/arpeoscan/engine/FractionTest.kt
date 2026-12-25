package com.clowerstudio.arpeoscan.engine

import org.junit.Assert.assertEquals
import org.junit.Test

class FractionTest {
    @Test
    fun `les opérations restent exactes et réduites`() {
        assertEquals(Fraction.of(1, 2), Fraction.of(1, 3) + Fraction.of(1, 6))
        assertEquals(Fraction.of(-1, 2), Fraction.of(3, -6))
        assertEquals("3/8", (Fraction.of(3, 4) / 2).toString())
    }

    @Test
    fun `l'arrondi va au pair le plus proche, comme en Python`() {
        assertEquals(listOf(0, 2, 2, -2, 1), listOf(1 to 2, 3 to 2, 5 to 2, -3 to 2, 2 to 3).map { (n, d) -> Fraction.of(n, d).roundToInt() })
    }

    @Test
    fun `les durées kern sont converties en fractions de ronde`() {
        fun length(rhythm: String) = EncodedSymbol(rhythm).duration().fraction
        assertEquals(Fraction.of(1, 4), length("note_4"))
        assertEquals(Fraction.of(3, 8), length("note_4."))
        assertEquals(Fraction.of(1, 12), length("note_12"))
    }
}

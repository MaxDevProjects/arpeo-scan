package com.clowerstudio.arpeoscan.engine

import com.clowerstudio.arpeoscan.engine.text.StaffLines
import com.clowerstudio.arpeoscan.engine.text.TextGlyph
import com.clowerstudio.arpeoscan.engine.text.TextReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/** Lit le texte d'images de feuilles d'accords avec les vrais réseaux. */
class ChordSheetTest {
    private fun image(name: String) = Desktop.image(File(checkNotNull(javaClass.getResource("/$name")).toURI()).path)

    /** Les lignes de la page, de haut en bas, sans leurs espaces. */
    private fun lines(name: String): List<String> {
        val glyphs = TextReader(Desktop.models, threads = 4).use { it.read(image(name)) }
        val rows = ArrayList<ArrayList<TextGlyph>>()
        for (glyph in glyphs.sortedBy { it.y }) {
            if (rows.isEmpty() || abs(rows.last().map { it.y }.average() - glyph.y) > glyph.size / 2) rows += ArrayList<TextGlyph>()
            rows.last() += glyph
        }
        return rows.map { row -> row.sortedBy { it.left }.joinToString("") { it.char.toString() }.filterNot(Char::isWhitespace) }
    }

    private fun check(name: String) {
        val text = lines(name).joinToString("\n")
        for (expected in listOf("Lanuittombedéjàsurlevieuxport", "Êtrelà,compterlesétoiles", "Etneplusjamaisavoirfroid", "Dm7", "F#m", "Cmaj7", "E7sus4")) assertTrue("$expected dans\n$text", expected in text)
    }

    @Test
    fun `une capture d'écran`() = check("chanson.png")

    @Test
    fun `une photo de travers`() = check("chanson-photo.jpg")

    @Test
    fun `une portée se voit tout de suite`() {
        assertTrue(StaffLines.isIn(image("au-clair-de-la-lune.png")))
        assertFalse(StaffLines.isIn(image("chanson.png")))
    }

    @Test
    fun `le moteur dit si une page a des portées, même de travers`() = Desktop.engine().use {
        assertEquals(true to false, it.hasStaves(image("au-clair-de-la-lune-photo.jpg")) to it.hasStaves(image("chanson-photo.jpg")))
    }
}

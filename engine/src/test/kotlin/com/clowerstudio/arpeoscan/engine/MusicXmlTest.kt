package com.clowerstudio.arpeoscan.engine

import com.clowerstudio.arpeoscan.engine.musicxml.writeScore
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import javax.xml.parsers.DocumentBuilderFactory

class MusicXmlTest {
    private val chord = EncodedSymbol("chord", ".", ".", ".", ".", ".")

    private fun note(rhythm: String, pitch: String, position: String) =
        EncodedSymbol(rhythm, pitch, position = position)

    /** Une mesure à deux temps : deux noires à droite, une blanche à gauche. */
    private fun page(key: String = "keySignature_1", vararg melody: String) = listOf(
        note("clef_G2", NONOTE, "upper"), chord, note("clef_F4", NONOTE, "lower"),
        EncodedSymbol(key), EncodedSymbol("timeSignature2/4"),
        note("note_4", melody[0], "upper"), chord, note("note_2", "G2", "lower"),
        note("note_4", melody[1], "upper"),
        EncodedSymbol("barline"),
    )

    private fun parse(xml: String): Document = DocumentBuilderFactory.newInstance().run {
        setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        newDocumentBuilder().parse(xml.byteInputStream())
    }

    private fun Document.all(name: String) = getElementsByTagName(name).let { list -> List(list.length) { list.item(it) as Element } }
    private fun Element.text(name: String) = getElementsByTagName(name).item(0)?.textContent

    @Test
    fun `les deux mains sont sur leur portée, avec les bonnes durées`() {
        val score = parse(writeScore(listOf(listOf(page(melody = arrayOf("B4", "D5"))))))
        val divisions = score.all("divisions").first().textContent.toInt()
        val notes = score.all("note").map { Triple(it.text("step") + it.text("octave"), it.text("staff"), it.text("duration")!!.toDouble() / divisions) }
        assertEquals(setOf(Triple("B4", "1", 1.0), Triple("D5", "1", 1.0), Triple("G2", "2", 2.0)), notes.toSet())
        assertEquals("1", score.all("fifths").single().textContent)
        assertEquals("2", score.all("staves").single().textContent)
    }

    @Test
    fun `une altération n'est écrite que si l'armure ne la donne pas`() {
        // Le lecteur donne le son réel : un fa dièse en sol majeur est lu avec son dièse
        val measure = page(melody = arrayOf("F5", "F5"))
        measure[5].lift = "#"
        val (sharp, natural) = parse(writeScore(listOf(listOf(measure)))).all("note").filter { it.text("step") == "F" }
        assertEquals("1" to null, sharp.text("alter") to sharp.text("accidental"))
        assertEquals("natural", natural.text("accidental"))
    }

    @Test
    fun `les pages se suivent sans répéter l'armure ni la mesure`() {
        val pages = List(2) { listOf(page(melody = arrayOf("B4", "D5"))) }
        val score = parse(writeScore(pages))
        assertEquals(listOf("1", "2"), score.all("measure").map { it.getAttribute("number") })
        assertEquals(1, score.all("fifths").size)
        assertEquals(1, score.all("beats").size)
    }

    @Test
    fun `une nouvelle armure en haut de page est gardée`() {
        val score = parse(writeScore(listOf(listOf(page(melody = arrayOf("B4", "D5"))), listOf(page("keySignature_-2", "B4", "D5")))))
        assertEquals(listOf("1", "-2"), score.all("fifths").map { it.textContent })
    }
}

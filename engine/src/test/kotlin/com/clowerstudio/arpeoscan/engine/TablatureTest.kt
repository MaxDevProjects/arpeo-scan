package com.clowerstudio.arpeoscan.engine

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Lit de vraies images de tablatures. */
class TablatureTest {
    /** Chaque accord sous la forme « corde:case », et les barres. */
    private fun read(resource: String): Pair<ReadScore, String> {
        val file = File(checkNotNull(javaClass.getResource("/$resource")).toURI())
        val reading = OmrEngine.assemble(listOf(Desktop.engine().use { it.readPage(Desktop.image(file.path)) }))
        val page = reading.pages.single()
        assertTrue(reading.isTablature)
        assertEquals(page.tablature.sumOf { system -> system.events.sumOf { it.notes.size } }, page.frets.size)
        val text = page.tablature.joinToString(" ") { system ->
            val chords = system.events.map { event -> event.x to event.notes.joinToString("+") { "${it.string}:${it.fret}" } }
            // Le nom des cordes, devant la première barre d'un texte, peut passer pour une case
            (chords + system.bars.map { it.x to "|" }).sortedBy { it.first }.map { it.second }.dropWhile { it != "|" }.drop(1).joinToString(" ")
        }
        return reading to text
    }

    @Test
    fun `tablature imprimée avec ses hampes`() {
        val (reading, text) = read("au-clair-de-la-lune-tablature.png")
        assertEquals(
            "3:0+6:3 3:0 3:0 3:2 | 2:0+4:0 3:2+4:0 | 3:0+6:3 2:0 3:2+4:0 3:2 | 3:0+6:3 | " +
                "3:2+4:0 3:2 3:2+4:0 3:2 | 4:2+5:0 4:2 | 3:2+5:0 3:0 4:4+5:0 4:2 | 4:0+5:0 |",
            text,
        )
        assertTrue(reading.pages.single().tablature.flatMap { it.events }.count { it.up.isPresent || it.down.isPresent } > 15)
    }

    @Test
    fun `tablature en texte`() {
        val (reading, text) = read("au-clair-de-la-lune-texte.png")
        assertEquals("3:0 3:0 3:0 3:2 | 2:0 3:2 | 3:0 2:0 3:2 3:2 | 3:0 | 3:2 3:2 3:2 3:2 | 4:2 4:2 | 3:2 3:0 4:4 4:2 | 4:0 |", text)
        assertNull(reading.musicXml)
        val json = JSONObject(ReadingJson.of(reading, listOf(2)))
        assertTrue(json.isNull("musicXml"))
        assertEquals(2, json.getJSONArray("pages").getJSONObject(0).getInt("page"))
    }

    private fun readPage(resource: String, asNotation: Boolean = false): PageResult =
        Desktop.engine().use { it.readPage(Desktop.image(File(checkNotNull(javaClass.getResource("/$resource")).toURI()).path), asNotation) }

    /** De loin, les portées de cette photo se suivent aussi régulièrement que six cordes. */
    @Test
    fun `des portées empilées ne sont pas une tablature`() {
        val page = readPage("exercice-photo.jpg")
        assertFalse(page.isTablature)
        assertTrue(page.systemCount >= 5)
    }

    @Test
    fun `une tablature se relit en partition si on le demande`() {
        val asked = readPage("au-clair-de-la-lune-tablature.png", asNotation = true)
        assertFalse(asked.isTablature)
        assertFalse(OmrEngine.assemble(listOf(asked)).isTablature)
    }

    @Test
    fun `une page mal comprise ne change pas les autres`() {
        val tab = readPage("au-clair-de-la-lune-tablature.png")
        val score = readPage("exercice-photo.jpg")
        assertFalse(OmrEngine.assemble(listOf(score, tab)).isTablature)
        assertTrue(OmrEngine.assemble(listOf(tab, score, tab)).isTablature)
    }
}

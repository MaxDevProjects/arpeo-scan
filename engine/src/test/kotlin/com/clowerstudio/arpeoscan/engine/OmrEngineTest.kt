package com.clowerstudio.arpeoscan.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import java.io.File
import java.util.concurrent.CancellationException

/** Lit de vraies images avec les vrais réseaux, et compare aux notes gravées. */
class OmrEngineTest {
    private val upper = "G4 G4 G4 A4 | B4 A4 | G4 B4 A4 A4 | G4 | A4 A4 A4 A4 | E4 E4 | A4 G4 F4 E4 | D4"
    private val lower = "G3 D4 B3 D4 G3 D4 B3 D4 | G3 F3 | G3 D3 | G3 | D3 F3 | C3 C3 | C3 A2 | D3"

    private fun read(resource: String): PageResult {
        val file = File(checkNotNull(javaClass.getResource("/$resource")).toURI())
        return Desktop.engine().use { it.readPage(Desktop.image(file.path)) }
    }

    private fun melody(page: PageResult, isLower: Boolean): String {
        val symbols = page.parts.single()
        val end = symbols.indexOfLast { "barline" in it.rhythm }
        return symbols.take(end).mapNotNull {
            when {
                "barline" in it.rhythm -> "|"
                it.rhythm.startsWith("note") && isLowerPosition(it.position) == isLower -> it.pitch
                else -> null
            }
        }.joinToString(" ")
    }

    private fun check(page: PageResult) {
        assertEquals(upper, melody(page, isLower = false))
        assertEquals(lower, melody(page, isLower = true))
        assertEquals(2, page.systemCount)
        // Chaque note sait dans quelle mesure elle est, et les mesures de la seconde page suivent celles de la première
        val reading = OmrEngine.assemble(listOf(page))
        val xml = checkNotNull(reading.musicXml)
        val measures = reading.notes.single().map { it.measure }
        assertEquals((0..7).toList(), measures.distinct())
        assertEquals("chaque hauteur du fichier a sa note", measures.size, Regex("<pitch>").findAll(xml).count())
        assertEquals(measures.map { it + 8 }, OmrEngine.assemble(listOf(page, page)).notes[1].map { it.measure })
        assertTrue("<fifths>1</fifths>" in xml)
        assertTrue("<beats>4</beats>" in xml)
        assertEquals(8, Regex("<measure ").findAll(xml).count())
    }

    @Test
    fun `page gravée`() = check(read("au-clair-de-la-lune.png"))

    @Test
    fun `photo de travers sur une table`() = check(read("au-clair-de-la-lune-photo.jpg"))

    @Test
    fun `une page blanche n'a pas de portée`() {
        val blank = Mat(1600, 1200, CvType.CV_8UC3, Scalar(250.0, 250.0, 250.0))
        Desktop.engine().use { engine -> assertThrows(NoStaffException::class.java) { engine.readPage(blank) } }
    }

    @Test
    fun `l'annulation arrête la lecture`() {
        val file = File(checkNotNull(javaClass.getResource("/au-clair-de-la-lune.png")).toURI())
        var calls = 0
        Desktop.engine().use { engine ->
            assertThrows(CancellationException::class.java) {
                engine.readPage(Desktop.image(file.path), checkCancelled = { if (++calls == 2) throw CancellationException() })
            }
        }
    }
}

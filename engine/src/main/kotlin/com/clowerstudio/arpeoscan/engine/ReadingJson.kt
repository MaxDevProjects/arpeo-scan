package com.clowerstudio.arpeoscan.engine

import com.clowerstudio.arpeoscan.engine.tab.ScannedStem
import com.clowerstudio.arpeoscan.engine.tab.ScannedSystem
import com.clowerstudio.arpeoscan.engine.text.TextGlyph
import org.json.JSONArray
import org.json.JSONObject

/** Met en JSON ce que le moteur a lu, comme le décrit docs/PROTOCOLE.md. */
object ReadingJson {
    /** [read] : le rang de chaque page lue, parmi celles qu'on a reçues. */
    fun of(reading: ReadScore, read: List<Int>): String {
        val pages = reading.pages.mapIndexed { i, page ->
            JSONObject().put("page", read[i])
                .put("notes", array(reading.notes[i]) { JSONArray().number(it.x).number(it.y).put(if (it.isLowerStaff) 1 else 0).put(it.measure) })
                .put("tablature", array(page.tablature, ::system))
                .put("frets", array(page.frets) { JSONArray().number(it.x).number(it.y).put(it.system).put(it.event) })
        }
        return JSONObject().put("isTablature", reading.isTablature).put("musicXml", reading.musicXml ?: JSONObject.NULL).put("pages", JSONArray(pages)).toString()
    }

    fun of(glyphs: List<TextGlyph>): String = JSONObject()
        .put("text", glyphs.joinToString("") { it.char.toString() })
        .put("places", array(glyphs) { JSONArray().number(it.left).number(it.right).number(it.y).number(it.size) }).toString()

    private fun system(system: ScannedSystem) = JSONObject()
        .put("events", array(system.events) { event ->
            JSONObject().put("x", event.x).put("up", stem(event.up)).put("down", stem(event.down))
                .put("notes", array(event.notes) { JSONArray().put(it.string).put(it.fret ?: -1).put(if (it.inBrackets) 1 else 0) })
        })
        .put("rests", array(system.rests) { JSONArray().put(it.x).put(it.type).put(if (it.isDotted) 1 else 0) })
        .put("bars", array(system.bars) { JSONArray().put(it.x).put(it.kind.name) })
        .put("times", array(system.times) { JSONArray().put(it.x).put(it.beats).put(it.beatType) })

    private fun stem(stem: ScannedStem) = JSONArray().apply { (stem.values.toList() + stem.dot + stem.tuplet).forEach { number(it) } }

    private fun <T> array(list: List<T>, write: (T) -> Any) = JSONArray().apply { list.forEach { put(write(it)) } }

    /** L'org.json d'Android ne connaît que les Double. */
    private fun JSONArray.number(value: Float) = put(value.toDouble())
}

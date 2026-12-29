// Port en Kotlin de homr/music_xml/writer.py, homr/music_xml_generator.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine.musicxml

import com.clowerstudio.arpeoscan.engine.EncodedSymbol
import com.clowerstudio.arpeoscan.engine.isLowerPosition

// Port de homr/music_xml/writer.py et music_xml_generator.py, et assemblage des pages.

internal class Xml(val name: String, vararg attributes: Pair<String, Any>) {
    private val attributes = attributes.toList()
    private val children = mutableListOf<Xml>()
    private var text: String? = null

    fun add(name: String, text: Any? = null, vararg attributes: Pair<String, Any>): Xml =
        Xml(name, *attributes).also {
            it.text = text?.toString()
            children += it
        }

    fun writeTo(out: StringBuilder, indent: String = "") {
        out.append(indent).append('<').append(name)
        for ((key, value) in attributes) out.append(' ').append(key).append("=\"").append(escapeXml(value.toString())).append('"')
        if (children.isEmpty() && text.isNullOrEmpty()) {
            out.append("/>\n")
            return
        }
        out.append('>')
        text?.let { out.append(escapeXml(it)) }
        if (children.isNotEmpty()) {
            out.append('\n')
            children.forEach { it.writeTo(out, "$indent ") }
            out.append(indent)
        }
        out.append("</").append(name).append(">\n")
    }
}

internal fun escapeXml(text: String) =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

/** Écrit la partition complète. Chaque page est la liste de ses parties, chaque partie ses symboles. */
internal fun writeScore(pages: List<List<List<EncodedSymbol>>>): String {
    val partCount = pages.maxOf { it.size }
    val twoStaves = List(partCount) { i -> pages.any { page -> page.getOrNull(i).orEmpty().any { isLowerPosition(it.position) } } }
    val times = arrayOfNulls<TimeSignature>(partCount)
    var firstMeasure = 0
    val pageParts = pages.map { page ->
        page.flatten().forEach { it.imageCoordinates?.measure = -1 }
        val parts = twoStaves.mapIndexed { i, two ->
            Part(two).also { PartBuilder(page.getOrNull(i).orEmpty(), it, times[i]).build() }
        }
        parts.forEach(::completePart)
        shortenMeasureRestsInPickup(parts)
        padParts(parts)
        // Chaque note sait dans quelle mesure du morceau elle est, pour la retrouver sur l'image
        page.flatten().mapNotNull { it.imageCoordinates }.distinct().forEach { if (it.measure >= 0) it.measure += firstMeasure }
        firstMeasure += parts.first().measures.size
        parts.forEachIndexed { i, part ->
            part.measures.flatMap { it.items }.filterIsInstance<Time>().lastOrNull()?.let {
                times[i] = TimeSignature(it.beats.toInt(), it.beatType.toInt())
            }
        }
        parts
    }

    val root = Xml("score-partwise", "version" to "4.0")
    root.add("work").add("work-title", "")
    root.add("identification").add("encoding").add("software", "Scan Partition (homr)")
    val partList = root.add("part-list")
    twoStaves.forEachIndexed { i, two ->
        // Une portée seule est une voix si un piano l'accompagne, sinon un piano à une main
        val isPiano = two || twoStaves.none { it }
        val part = partList.add("score-part", null, "id" to "P${i + 1}")
        part.add("part-name", if (isPiano) "Piano" else "Voice")
        val instrument = part.add("score-instrument", null, "id" to "P${i + 1}-I1")
        instrument.add("instrument-name", if (isPiano) "Piano" else "Voice")
        instrument.add("instrument-sound", if (isPiano) "keyboard.piano" else "voice")
        val midi = part.add("midi-instrument", null, "id" to "P${i + 1}-I1")
        midi.add("midi-channel", (if (i >= 9) i + 1 else i) % 16 + 1) // le canal 10 est la batterie
        midi.add("midi-program", if (isPiano) 1 else 54)
        midi.add("volume", 100)
        midi.add("pan", 0)
    }
    for (i in 0 until partCount) {
        val xml = root.add("part", null, "id" to "P${i + 1}")
        var offset = 0
        var keyInForce: Int? = null
        var timeInForce: Pair<String, String>? = null
        pageParts.forEachIndexed { pageNo, parts ->
            val part = parts[i]
            part.measures.forEachIndexed { index, measure ->
                if (index == 0 && pageNo > 0) {
                    // L'armure et la mesure rappelées en haut d'une page ne sont pas des changements
                    measure.items.removeAll { item ->
                        (item is Key && item.fifths == keyInForce) || (item is Time && item.beats to item.beatType == timeInForce)
                    }
                }
                measure.items.forEach { item ->
                    if (item is Key) keyInForce = item.fifths
                    if (item is Time) timeInForce = item.beats to item.beatType
                }
                val writer = MeasureWriter(xml.add("measure", null, "number" to measure.number + offset))
                if (index == 0) writer.header = Header(part.divisions, part.hasTwoStaves && pageNo == 0)
                writer.write(measure)
            }
            offset += part.measures.last().number
        }
    }
    return buildString {
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        root.writeTo(this)
    }
}

/** Toutes les parties d'une page doivent avoir autant de mesures, sinon la page suivante se décale. */
private fun padParts(parts: List<Part>) {
    val count = parts.maxOf { it.measures.size }
    for (part in parts) {
        val time = part.measures.flatMap { it.items }.filterIsInstance<Time>().last()
        val length = maxOf(1, 4 * part.divisions * time.beats.toInt() / time.beatType.toInt())
        while (part.measures.size < count) {
            val filler = Measure(part.measures.last().number + 1, isRestFiller = true)
            part.staves.mapTo(filler.items) { staff ->
                Note(staff, xmlVoice(staff, 0)).apply {
                    isMeasureRest = true
                    duration = length
                }
            }
            part.measures += filler
        }
    }
}

private class Header(val divisions: Int, val declaresTwoStaves: Boolean)

/** Écrit une voix après l'autre, avec un retour au début de la mesure entre deux voix. */
private class MeasureWriter(private val xml: Xml) {
    var header: Header? = null
    private var cursor = 0

    fun write(measure: Measure) {
        if (measure.items.any { it is NewSystem }) xml.add("print", null, "new-system" to "yes")
        val (left, right) = measure.items.filterIsInstance<Barline>().partition { it.location == "left" }
        left.forEach(::barline)
        for (voice in voices(measure)) {
            moveTo(0)
            var i = 0
            while (i < voice.size) {
                val item = voice[i]
                if (item is Attribute) {
                    val group = voice.drop(i).takeWhile { it is Attribute && it.time == item.time }.map { it as Attribute }
                    moveTo(item.time)
                    attributes(group)
                    i += group.size
                    continue
                }
                write(item)
                i++
            }
        }
        if (right.isNotEmpty()) moveTo(maxOf(cursor, measure.end()))
        right.forEach(::barline)
    }

    private fun write(item: Item) {
        if (item is Note) {
            if (!item.isChord) {
                moveTo(item.start)
                cursor = item.end
            }
            note(item)
            return
        }
        moveTo(item.time)
        if (item is Dynamics) {
            val direction = xml.add("direction", null, "placement" to "below")
            val marks = direction.add("direction-type").add("dynamics")
            item.marks.forEach { (tag, text) -> marks.add(tag, text) }
            direction.add("staff", item.staff)
        } else if (item is OctaveShift) {
            val direction = xml.add("direction", null, "placement" to item.placement)
            direction.add("direction-type").add("octave-shift", null, "type" to item.type, "size" to 8, "number" to item.staff)
            direction.add("staff", item.staff)
        }
    }

    private fun moveTo(time: Int) {
        if (time < cursor) xml.add("backup").add("duration", cursor - time)
        else if (time > cursor) xml.add("forward").add("duration", time - cursor)
        cursor = time
    }

    private fun voices(measure: Measure): List<List<Item>> {
        val voices = measure.notes().groupBy { it.voice }.toSortedMap().values.map { it.toMutableList<Item>() }
            .ifEmpty { listOf(mutableListOf()) }
        val firstOnStaff = HashMap<Int, Int>()
        voices.forEachIndexed { i, voice -> voice.forEach { firstOnStaff.putIfAbsent((it as Note).staff, i) } }
        for (item in measure.items) when (item) {
            is Dynamics -> voices[firstOnStaff[item.staff] ?: 0] += item
            is OctaveShift -> voices[firstOnStaff[item.staff] ?: 0] += item
            is Attribute -> voices[0] += item
            else -> Unit
        }
        return voices.map { voice -> voice.sortedWith(compareBy({ it.time }, { it is Note })) }
    }

    private fun attributes(items: List<Attribute>) {
        val attributes = xml.add("attributes")
        header?.let { attributes.add("divisions", it.divisions) }
        items.filterIsInstance<Key>().forEach { attributes.add("key").add("fifths", it.fifths) }
        items.filterIsInstance<Time>().forEach {
            val time = attributes.add("time")
            time.add("beats", it.beats)
            time.add("beat-type", it.beatType)
        }
        if (header?.declaresTwoStaves == true) {
            attributes.add("staves", 2)
            attributes.add("part-symbol", "brace")
        }
        items.filterIsInstance<Clef>().sortedBy { it.staff }.forEach {
            val clef = attributes.add("clef", null, "number" to it.staff)
            clef.add("sign", it.sign)
            clef.add("line", it.line)
            if (it.octaveChange != 0) clef.add("clef-octave-change", it.octaveChange)
        }
        items.filterIsInstance<StaffDetails>().forEach {
            attributes.add("staff-details", null, "number" to it.staff, "print-object" to if (it.isPrinted) "yes" else "no")
        }
        items.filterIsInstance<MultipleRest>().forEach { attributes.add("measure-style").add("multiple-rest", it.measures) }
        header = null
    }

    private fun note(note: Note) {
        val out = xml.add("note")
        if (note.isGrace) out.add("grace")
        if (note.isChord) out.add("chord")
        val p = note.pitch
        if (p == null) {
            if (note.isMeasureRest) out.add("rest", null, "measure" to "yes") else out.add("rest")
        } else {
            val pitch = out.add("pitch")
            pitch.add("step", p.step)
            p.alter?.let { pitch.add("alter", it) }
            pitch.add("octave", p.octave)
        }
        note.duration?.let { out.add("duration", it) }
        note.ties.forEach { out.add("tie", null, "type" to it) }
        out.add("voice", note.voice)
        note.type?.let { out.add("type", it) }
        repeat(note.dots) { out.add("dot") }
        note.accidental?.let { out.add("accidental", it) }
        note.timeModification?.let { (actual, normal) ->
            val modification = out.add("time-modification")
            modification.add("actual-notes", actual)
            modification.add("normal-notes", normal)
        }
        note.stem?.let { out.add("stem", it) }
        out.add("staff", note.staff)
        note.beams.forEach { (number, beam) -> out.add("beam", beam, "number" to number) }
        notations(out, note)
    }

    private fun notations(out: Xml, note: Note) {
        val lists = listOf(note.ties, note.slurs, note.tuplets, note.ornaments, note.articulations, note.direct)
        if (lists.all { it.isEmpty() } && !note.hasTremolo) return
        val notations = out.add("notations")
        note.ties.forEach { notations.add("tied", null, "type" to it) }
        note.slurs.forEach { notations.add("slur", null, "type" to it.type, "number" to it.number) }
        note.tuplets.forEach { notations.add("tuplet", null, "type" to it) }
        if (note.ornaments.isNotEmpty() || note.hasTremolo) {
            val ornaments = notations.add("ornaments")
            note.ornaments.forEach { ornaments.add(it) }
            if (note.hasTremolo) ornaments.add("tremolo", 3, "type" to "single")
        }
        if (note.articulations.isNotEmpty()) {
            val articulations = notations.add("articulations")
            note.articulations.forEach { articulations.add(it) }
        }
        note.direct.forEach { notations.add(it) }
    }

    private fun barline(barline: Barline) {
        val out = xml.add("barline", null, "location" to barline.location)
        barline.style?.let { out.add("bar-style", it) }
        barline.ending?.let { (type, number) -> out.add("ending", null, "type" to type, "number" to number) }
        barline.repeat?.let { out.add("repeat", null, "direction" to it) }
    }
}

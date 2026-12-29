// Port en Kotlin de homr/music_xml/builder.py, mapping.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine.musicxml

import com.clowerstudio.arpeoscan.engine.EMPTY
import com.clowerstudio.arpeoscan.engine.EncodedSymbol
import com.clowerstudio.arpeoscan.engine.Fraction
import com.clowerstudio.arpeoscan.engine.NONOTE
import com.clowerstudio.arpeoscan.engine.OCTAVE_SHIFT_STOP
import com.clowerstudio.arpeoscan.engine.isLowerPosition
import com.clowerstudio.arpeoscan.engine.octavesOfClef
import com.clowerstudio.arpeoscan.engine.octavesOfShift
import com.clowerstudio.arpeoscan.engine.splitSlurAndBeam
import com.clowerstudio.arpeoscan.engine.transposeOctaves

// Port de homr/music_xml/builder.py et mapping.py : range les symboles d'une partie dans des mesures.

internal data class TimeSignature(val beats: Int, val beatType: Int) {
    val length get() = Fraction.of(beats, beatType)
}

private val DURATION_NAMES = mapOf(
    0 to "breve", 1 to "whole", 2 to "half", 4 to "quarter", 8 to "eighth", 16 to "16th", 32 to "32nd", 64 to "64th", 128 to "128th",
)
private val LIFT_TO_ALTER = mapOf("N" to 0, "#" to 1, "##" to 2, "b" to -1, "bb" to -2)
private val BEAM_STATES = mapOf("beamStart" to "begin", "beamContinue" to "continue", "beamStop" to "end")
private val ARTICULATIONS = mapOf(
    "accent" to "accent", "accentStrong" to "strong-accent", "mordent" to "mordent", "staccato" to "staccato",
    "staccatissimo" to "staccatissimo", "tenuto" to "tenuto", "breathMark" to "breath-mark",
)
private val ORNAMENTS = mapOf("trill" to "trill-mark", "turn" to "inverted-turn")

private fun staffOf(symbol: EncodedSymbol) = if (isLowerPosition(symbol.position)) 2 else 1

internal class PartBuilder(voice: List<EncodedSymbol>, private val part: Part, inherited: TimeSignature?) {
    private val groups = groupIntoChords(voice)
    private val lengths = measureLengths(groups)

    /** Sans mesure imprimée en tête, une page continue dans celle de la page précédente. */
    private val inheritedTime = inherited?.takeUnless { startsWithTimeSignature(groups) }
    private var measureLength = inheritedTime?.length ?: lengths.leading
    private var beats = 64
    private var timeSignatureNo = 0
    private var voltaNumber = 1
    private var lastVoltaMeasure = -10
    private val clefOctaves = HashMap<Int, Int>()
    private val shiftOctaves = LinkedHashMap<Int, Int>()
    private var time = 0
    private var restMeasures = 0
    private var measure = Measure(1)
    private var systemNo = 0

    /** Pour chaque système : montre-t-il une portée du bas ? */
    private val lowerStaffShown: List<Boolean> = buildList {
        add(false)
        for (group in groups) {
            if (group.rhythm == "newline") add(false)
            else if (group.symbols.any { isLowerPosition(it.position) }) set(lastIndex, true)
        }
    }

    fun build() {
        part.divisions = (lengths.division / 4).toInt()
        showLowerStaff()
        groups.forEachIndexed { index, group ->
            time = divisions(group.start, minimum = 0)
            handle(group, isLast = index == groups.lastIndex)
        }
        if (measure.hasNotes() || part.measures.isEmpty()) {
            stopOctaveShifts(measure)
            closeMeasure()
        } else {
            stopOctaveShifts(part.measures.last())
        }
        val first = part.measures[0]
        if (first.items.none { it is Time }) {
            val (count, type) = inheritedTime?.let { it.beats to it.beatType } ?: timeSignatureOf("timeSignature/4", lengths.leading)
            first.items += Time(count.toString(), type.toString())
        }
    }

    private fun handle(group: SymbolChord, isLast: Boolean) {
        val rhythm = group.rhythm
        when {
            group.isMultiRest -> onMultiRest(group)
            group.isNotes -> group.intoPositions().forEach { measure.items += noteChord(it) }
            rhythm == "measureRest" -> group.symbols.map(::staffOf).sorted().forEach { measure.items += measureRest(it) }
            rhythm == "newline" -> onNewline(isLast)
            rhythm.startsWith("clef") -> onClef(group)
            rhythm.startsWith("keySignature") -> measure.items += Key(rhythm.substringAfter('_').toInt(), time)
            rhythm.startsWith("timeSignature") -> onTime(rhythm)
            group.isBarline -> onBarline(rhythm)
            rhythm.startsWith("volta") -> onVolta(rhythm)
            else -> group.symbols.forEach { if (it.rhythm.startsWith("octaveShift")) octaveShift(it) else dynamic(it) }
        }
    }

    /** Une partie qui a une portée du bas quelque part l'a partout, masquée là où l'image n'en montre pas. */
    private fun showLowerStaff() {
        if (!part.hasTwoStaves) return
        val shown = lowerStaffShown[minOf(systemNo, lowerStaffShown.lastIndex)]
        if (systemNo > 0 && shown == lowerStaffShown[systemNo - 1]) return
        if (systemNo == 0) measure.items += NewSystem(time)
        measure.items += StaffDetails(2, shown, time)
        if (systemNo == 0 && !shown) {
            groups.firstNotNullOfOrNull { group ->
                group.symbols.filter { it.rhythm.startsWith("clef") && staffOf(it) == 2 }.takeIf { it.isNotEmpty() }
            }?.let { onClef(SymbolChord(it)) }
        }
    }

    private fun closeMeasure() {
        markWholeMeasureRests()
        part.measures += measure
        var number = measure.number
        repeat(restMeasures) {
            val filler = Measure(++number, isRestFiller = true)
            part.staves.mapTo(filler.items) { measureRest(it) }
            part.measures += filler
        }
        restMeasures = 0
        measure = Measure(number + 1)
    }

    private fun closeOrReuseMeasure() = if (measure.hasNotes()) measure else part.measures.lastOrNull()

    private fun onMultiRest(group: SymbolChord) {
        if (measure.items.any { it is MultipleRest }) return
        val count = group.rhythm.substringAfter('_').removeSuffix("m").toIntOrNull() ?: return
        measure.items += MultipleRest(count, time)
        if (count > 0) {
            part.staves.mapTo(measure.items) { measureRest(it) }
            restMeasures = count - 1
        }
    }

    private fun onNewline(isLast: Boolean) {
        stopOctaveShifts(measure)
        if (isLast) return
        measure.items += NewSystem(time)
        systemNo++
        showLowerStaff()
    }

    private fun onClef(group: SymbolChord) {
        for (symbol in group.symbols.filter { it.rhythm.startsWith("clef") }) {
            val signAndLine = symbol.rhythm.split("_")[1]
            val octaves = octavesOfClef(symbol.rhythm)
            val staff = staffOf(symbol)
            // clef_TAB5 n'existe pas au piano : homr n'en garde que la première lettre
            measure.items += Clef(staff, signAndLine[0], signAndLine[1], octaves, time)
            clefOctaves[staff] = octaves
        }
    }

    private fun onTime(rhythm: String) {
        val estimate = lengths.measures[minOf(timeSignatureNo++, lengths.measures.lastIndex)]
        val (count, type) = timeSignatureOf(rhythm, estimate)
        beats = count
        measureLength = Fraction.of(count, type)
        measure.items += Time(count.toString(), type.toString(), time)
    }

    /** Une barre ferme la mesure, ou s'ajoute à la précédente si celle-ci n'a encore aucune note. */
    private fun onBarline(rhythm: String) {
        if (rhythm != "repeatStart") {
            val isEmptyPickup = "barline" in rhythm && part.measures.isEmpty()
            val ending = if (isEmptyPickup) measure else closeOrReuseMeasure()
            if (ending != null && rhythm != "barline") {
                val barline = ending.barline("right")
                when (rhythm) {
                    "repeatEnd", "repeatEndStart" -> if (barline.repeat == null) barline.repeat = "backward"
                    "bolddoublebarline" -> barline.style = "heavy-heavy"
                    else -> barline.style = "light-light"
                }
            }
            if (ending === measure) closeMeasure()
        } else if (measure.hasNotes()) {
            closeMeasure()
        }
        if (rhythm == "repeatStart" || rhythm == "repeatEndStart") {
            measure.barline("left").let { if (it.repeat == null) it.repeat = "forward" }
        }
    }

    private fun onVolta(rhythm: String) {
        if (rhythm == "voltaStart") {
            voltaNumber = if (measure.number == lastVoltaMeasure + 1) voltaNumber + 1 else 1
            measure.barline("left").ending = "start" to voltaNumber
            return
        }
        val stopped = closeOrReuseMeasure() ?: return
        lastVoltaMeasure = stopped.number
        stopped.barline("right").ending = (if (rhythm == "voltaStop") "stop" else "discontinue") to voltaNumber
    }

    private fun divisions(duration: Fraction, minimum: Int = 1) = maxOf(minimum, (duration * lengths.division.toInt()).toInt())

    private fun measureRest(staff: Int) = Note(staff, voice = 1).apply {
        isMeasureRest = true
        duration = divisions(measureLength)
    }

    /** Une pause seule sur sa portée remplit la mesure, quelle que soit la mesure. */
    private fun markWholeMeasureRests() {
        for (notes in measure.notes().filter { !it.isGrace }.groupBy { it.staff }.values) {
            val rest = notes.singleOrNull() ?: continue
            if (!rest.isRest || rest.type != "whole" || rest.dots != 0 || rest.timeModification != null) continue
            rest.isMeasureRest = true
            rest.start = 0
            rest.duration = divisions(measureLength)
        }
    }

    private fun dynamic(symbol: EncodedSymbol) {
        val marks = mutableListOf<Pair<String, String?>>()
        if (symbol.rhythm.startsWith("dynamic") && symbol.rhythm != "dynamic_empty") marks += symbol.rhythm.substringAfter('_') to null
        if (symbol.articulation.startsWith("dynamic")) {
            marks += "other-dynamics" to symbol.articulation.substringAfter('_').replace("piu", "più")
        }
        if (marks.isNotEmpty()) measure.items += Dynamics(staffOf(symbol), marks, time)
    }

    private fun octaveShift(symbol: EncodedSymbol) {
        val staff = staffOf(symbol)
        if ((shiftOctaves[staff] ?: 0) != 0) {
            measure.items += OctaveShift(staff, "stop", "above", time)
            shiftOctaves[staff] = 0
        }
        val octaves = octavesOfShift(symbol.rhythm)
        if (symbol.rhythm == OCTAVE_SHIFT_STOP || octaves == 0) return
        // MusicXML nomme le sens dans lequel les notes sont imprimées : 8va est « down »
        val (type, placement) = if (octaves > 0) "down" to "above" else "up" to "below"
        measure.items += OctaveShift(staff, type, placement, time)
        shiftOctaves[staff] = octaves
    }

    private fun stopOctaveShifts(measure: Measure) {
        for ((staff, octaves) in shiftOctaves) if (octaves != 0) measure.items += OctaveShift(staff, "stop", "above", measure.end())
        shiftOctaves.clear()
    }

    /** Les notes d'une voix : un accord par durée, le silence après les notes. */
    private fun noteChord(chord: SymbolChord): List<Note> {
        val start = divisions(chord.start, minimum = 0)
        val longest = chord.symbols.maxOf { it.length }
        val byLength = chord.symbols.groupBy {
            if (it.isGrace) Fraction.ZERO else if (it.length == Fraction.ZERO) longest else it.length
        }.toSortedMap()
        return byLength.entries.flatMapIndexed { layer, (length, symbols) ->
            val (rests, notes) = symbols.partition { it.pitch == EMPTY || it.pitch == NONOTE }
            notes.mapIndexed { i, symbol -> note(symbol, layer, i > 0, start) } +
                rests.take(if (length > Fraction.ZERO) 1 else 0).map { note(it, layer, false, start) }
        }
    }

    private fun note(symbol: EncodedSymbol, layer: Int, isChord: Boolean, start: Int): Note {
        symbol.imageCoordinates?.measure = measure.number - 1
        val staff = staffOf(symbol)
        val length = symbol.duration()
        val note = Note(staff, xmlVoice(staff, layer))
        note.isChord = isChord
        note.start = start
        note.isGrace = symbol.isGrace
        note.position = symbol.position
        if (symbol.pitch == EMPTY) {
            note.isMeasureRest = length.fraction == Fraction.ZERO
        } else if (symbol.pitch != NONOTE) {
            val sounding = transposeOctaves(symbol.pitch, (clefOctaves[staff] ?: 0) + (shiftOctaves[staff] ?: 0))
            note.pitch = Pitch(sounding[0], sounding.drop(1), LIFT_TO_ALTER[symbol.lift])
        }
        if (note.isGrace) {
            note.type = DURATION_NAMES[length.kern]
        } else if (length.fraction > Fraction.ZERO) {
            note.duration = divisions(length.fraction)
            note.type = DURATION_NAMES[if (length.kern == 0) 1 else length.kern]
        } else {
            note.duration = beats
            note.type = DURATION_NAMES[0]
        }
        note.dots = length.dots
        if (length.actualNotes != length.normalNotes) note.timeModification = length.actualNotes to length.normalNotes
        val (slurs, beam) = splitSlurAndBeam(symbol.slur)
        if (note.pitch != null) note.beamState = BEAM_STATES[beam]
        addArticulations(note, symbol.articulation)
        if ("slurStop" in slurs) note.slurs += Slur("stop", staff)
        if ("slurStart" in slurs) note.slurs += Slur("start", staff)
        return note
    }

    private fun addArticulations(note: Note, articulations: String) {
        if (articulations.startsWith("dynamic")) return
        for (name in articulations.split("_")) {
            when (name) {
                "fermata", "arpeggiate" -> note.direct += name
                "tremolo" -> note.hasTremolo = true
                else -> {
                    ARTICULATIONS[name]?.let { note.articulations += it }
                    ORNAMENTS[name]?.let { note.ornaments += it }
                }
            }
        }
    }
}

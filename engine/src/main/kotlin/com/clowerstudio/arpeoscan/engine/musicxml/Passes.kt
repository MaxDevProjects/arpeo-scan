// Port en Kotlin de homr/music_xml/passes.py, accidentals.py, tuplets.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine.musicxml

import com.clowerstudio.arpeoscan.engine.Fraction

// Port de homr/music_xml/passes.py, accidentals.py et tuplets.py : complète une partie une fois ses mesures posées.

internal fun completePart(part: Part) {
    part.measures.filter { !it.isRestFiller }.forEach(::rebalanceVoices)
    convertTies(part)
    addAccidentals(part)
    addStems(part)
    convertBeams(part)
    markTuplets(part)
}

/** Des voix stables et sans chevauchement sur chaque portée. */
private fun rebalanceVoices(measure: Measure) {
    val events = mutableListOf<MutableList<Note>>()
    for (note in measure.notes()) {
        val last = events.lastOrNull()?.first()
        if (note.isChord && last != null && last.staff == note.staff && last.start == note.start && last.end == note.end) {
            events.last() += note
        } else {
            events += mutableListOf(note)
        }
    }
    for ((staff, staffEvents) in events.groupBy { it[0].staff }) {
        var active = listOf<Pair<Int, Int>>() // fin et voix
        for (event in staffEvents.sortedWith(compareBy({ it[0].start }, { it[0].end }))) {
            val first = event[0]
            active = active.filter { (end, _) -> end > first.start }
            val used = active.map { it.second }.toSet()
            var voice = if (first.isSecondVoice) 2 else 1
            if (voice in used) voice = generateSequence(1) { it + 1 }.first { it !in used }
            active = active + (first.end to voice)
            event.forEach { it.voice = xmlVoice(staff, voice - 1) }
        }
    }
}

/** Le modèle confond liaisons de phrasé et de prolongation : même hauteur à l'accord suivant = prolongation. */
private fun convertTies(part: Part) {
    val previous = HashMap<Pair<Int, Int>, List<Note>>()
    for (measure in part.measures) for (event in measure.chords()) {
        previous.put(event[0].staff to event[0].voice, event)?.let { tie(it, event) }
    }
}

private fun tie(before: List<Note>, after: List<Note>) {
    fun link(start: Note, stop: Note) {
        start.ties.add(0, "start")
        stop.ties.add(0, "stop")
    }
    var isTied = false
    for (start in before) {
        val begin = start.slurs.firstOrNull { it.type == "start" }
        if (begin == null || start.pitch == null) continue
        val stop = after.firstOrNull { note -> note.pitch == start.pitch && note.slurs.any { it.type == "stop" } } ?: continue
        start.slurs.remove(begin)
        stop.slurs.remove(stop.slurs.first { it.type == "stop" })
        link(start, stop)
        isTied = true
    }
    if (!isTied || before.size < 2 || after.size < 2) return
    val afterByPitch = after.filter { it.pitch != null }.associateBy { it.pitch }
    for (start in before) {
        val held = afterByPitch[start.pitch ?: continue] ?: continue
        if ("start" !in start.ties && "stop" !in held.ties) link(start, held)
    }
}

private fun keyAlters(fifths: Int): Map<Char, Int> =
    if (fifths > 0) "FCGDAEB".take(fifths).associateWith { 1 } else "BEADGCF".take(-fifths).associateWith { -1 }

private val ACCIDENTALS = mapOf(0 to "natural", 1 to "sharp", 2 to "double-sharp", -1 to "flat", -2 to "flat-flat")

/** Altérations imprimées, d'après les hauteurs réelles. */
private fun addAccidentals(part: Part) {
    var alters = emptyMap<Char, Int>()
    for (measure in part.measures) {
        measure.items.filterIsInstance<Key>().lastOrNull()?.let { alters = keyAlters(it.fifths) }
        val newLine = measure.items.any { it is NewSystem }
        val active = HashMap<Triple<Int, Char, String>, Int>()
        val printed = HashSet<Triple<Int, Any, Int>>()
        for (note in measure.notes().sortedWith(compareBy({ it.start }, { !it.isGrace }))) {
            val pitch = note.pitch ?: continue
            if ("stop" in note.ties && !(newLine && note.start == 0)) continue
            val place = Triple(note.staff, pitch.step, pitch.octave)
            val alter = pitch.alter ?: 0
            if (alter != (active[place] ?: alters[pitch.step] ?: 0)) {
                val unison = Triple(note.start, place, alter)
                if (note.isGrace || unison !in printed) {
                    note.accidental = ACCIDENTALS[alter]
                    if (!note.isGrace) printed += unison
                }
            }
            active[place] = alter
        }
    }
}

/** Deux voix sur une portée : hampes en haut pour la première, en bas pour la seconde. */
private fun addStems(part: Part) {
    for (measure in part.measures) for (onStaff in measure.notes().filter { !it.isRest }.groupBy { it.staff }.values) {
        if (onStaff.filter { !it.position.isNullOrEmpty() }.map { it.isSecondVoice }.toSet().size < 2) continue
        onStaff.forEach { it.stem = if (it.isSecondVoice) "down" else "up" }
    }
}

private data class Moment(val measure: Int, val time: Int) : Comparable<Moment> {
    override fun compareTo(other: Moment) = compareValuesBy(this, other, { it.measure }, { it.time })
}

private class BeamEvent(val notes: List<Note>, val state: String?, val start: Moment, val end: Moment) {
    val first get() = notes[0]
    val key = first.position.orEmpty() to first.isGrace
}

private val BEAMS_PER_TYPE = mapOf("eighth" to 1, "16th" to 2, "32nd" to 3, "64th" to 4, "128th" to 5)
private val Note.beamCount get() = BEAMS_PER_TYPE[type] ?: 0

private fun convertBeams(part: Part) {
    val open = LinkedHashMap<Pair<String, Boolean>, MutableList<BeamEvent>>()
    val groups = mutableListOf<List<BeamEvent>>()
    fun close(key: Pair<String, Boolean>) {
        open.remove(key)?.takeIf { it.size >= 2 }?.let { groups += it }
    }
    val events = part.measures.flatMapIndexed { no, measure ->
        measure.chords().filter { it[0].position != null && !it[0].isRest }.map { chord ->
            BeamEvent(chord, chord.firstNotNullOfOrNull { it.beamState }, Moment(no, chord[0].start), Moment(no, chord[0].end))
        }
    }.sortedBy { it.start }
    for (event in events) {
        val key = event.key
        if (event.state == null || event.first.beamCount == 0) {
            close(key)
            continue
        }
        if (event.state == "begin") {
            close(key)
        } else if (key !in open) {
            // La ligature peut continuer un groupe ouvert sur l'autre portée
            val other = open.entries.filter { (k, group) ->
                k.second == event.first.isGrace && group[0].first.staff != event.first.staff && group.last().end <= event.start
            }.singleOrNull()?.key
            if (other != null) {
                open.getValue(other) += event
                if (event.state == "end") close(other)
                continue
            }
        }
        open.getOrPut(key) { mutableListOf() } += event
        if (event.state == "end") close(key)
    }
    open.keys.toList().forEach(::close)
    for (group in groups) {
        // Une ligature entre deux portées appartient à la voix de celle qui a le plus de notes
        val staves = group.groupingBy { it.first.staff }.eachCount()
        val main = staves.entries.maxWith(compareBy({ it.value }, { it.key })).key
        val voice = group.first { it.first.staff == main }.first.voice
        group.forEach { event -> event.notes.forEach { it.voice = voice } }
        writeBeams(group.map { it.first })
    }
}

private fun writeBeams(notes: List<Note>) {
    notes.forEachIndexed { index, note ->
        for (level in 1..note.beamCount) {
            val hasPrevious = index > 0 && notes[index - 1].beamCount >= level
            val hasNext = index < notes.lastIndex && notes[index + 1].beamCount >= level
            note.beams += level to when {
                hasPrevious && hasNext -> "continue"
                hasPrevious -> "end"
                hasNext -> "begin"
                index == 0 -> "forward hook"
                else -> "backward hook"
            }
        }
    }
}

private class TupletChord(val notes: List<Note>, val start: Fraction, val duration: Fraction)

private fun markTuplets(part: Part) {
    val whole = 4 * part.divisions
    if (whole <= 0) return
    for (measure in part.measures) {
        for (chords in measure.chords().filter { !it[0].isGrace }.groupBy { it[0].voice }.values) {
            var run = mutableListOf<TupletChord>()
            var format: Pair<Int, Int>? = null
            for (chord in chords.sortedBy { it[0].start }) {
                val tuplet = chord.filter { it.timeModification != null }
                val chordFormat = tuplet.firstOrNull()?.timeModification
                if (chordFormat != format) {
                    markRun(run)
                    run = mutableListOf()
                }
                format = chordFormat
                if (tuplet.isNotEmpty()) {
                    run += TupletChord(tuplet, Fraction.of(chord[0].start, whole), Fraction.of(tuplet[0].duration ?: 0, whole))
                }
            }
            markRun(run)
        }
    }
}

/** Un n-olet se termine quand ses notes s'additionnent en une durée simple, sinon quand il retombe sur le temps. */
private fun markRun(run: List<TupletChord>) {
    if (run.isEmpty()) return
    val byLength = splitRun(run) { total, _ -> total }
    val byGrid = splitRun(run) { _, end -> end }
    val (tuplets, leftOver) = if (byLength.second.size <= byGrid.second.size) byLength else byGrid
    val all = if (leftOver.isEmpty()) tuplets else tuplets + listOf(leftOver.first()..leftOver.last())
    for (range in all) {
        run[range.first].notes.forEach { it.tuplets += "start" }
        run[range.last].notes.forEach { it.tuplets += "stop" }
    }
}

private fun splitRun(run: List<TupletChord>, measure: (Fraction, Fraction) -> Fraction): Pair<List<IntRange>, List<Int>> {
    val tuplets = mutableListOf<IntRange>()
    var pending = listOf<Int>()
    var total = Fraction.ZERO
    run.forEachIndexed { index, chord ->
        pending = pending + index
        total += chord.duration
        val denominator = measure(total, chord.start + chord.duration).den
        if (denominator and (denominator - 1) == 0L) {
            tuplets += pending.first()..index
            pending = emptyList()
            total = Fraction.ZERO
        }
    }
    return tuplets to pending
}

/** Si une partie se tait pendant la levée, son silence doit être aussi court que la levée. */
internal fun shortenMeasureRestsInPickup(parts: List<Part>) {
    if (parts.any { it.measures.isEmpty() || it.divisions <= 0 }) return
    val pickup = parts.filter { part -> part.measures[0].notes().any { !it.isRest } }
        .maxOfOrNull { Fraction.of(it.measures[0].end(), it.divisions) } ?: return
    for (part in parts) {
        val measure = part.measures[0]
        val rest = maxOf(1, (pickup * part.divisions).toInt())
        val notes = measure.notes()
        if (notes.isEmpty()) {
            part.staves.mapTo(measure.items) { staff ->
                Note(staff, xmlVoice(staff, 0)).apply {
                    isMeasureRest = true
                    duration = rest
                }
            }
        } else if (notes.all { it.isMeasureRest } && Fraction.of(measure.end(), part.divisions) > pickup) {
            notes.forEach { it.duration = rest }
        }
    }
}

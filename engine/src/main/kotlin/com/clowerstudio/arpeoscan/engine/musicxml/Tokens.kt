// Port en Kotlin de homr/music_xml/tokens.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine.musicxml

import com.clowerstudio.arpeoscan.engine.EncodedSymbol
import com.clowerstudio.arpeoscan.engine.Fraction
import com.clowerstudio.arpeoscan.engine.sortTokenChords

// Port de homr/music_xml/tokens.py : les symboles qui commencent ensemble, et quand.

internal val EncodedSymbol.isGrace get() = 'G' in rhythm
internal val EncodedSymbol.length: Fraction get() = duration().fraction

internal class SymbolChord(val symbols: List<EncodedSymbol>, var start: Fraction = Fraction.ZERO) {
    val rhythm get() = symbols.firstOrNull()?.rhythm.orEmpty()
    val isBarline get() = "barline" in rhythm || "repeat" in rhythm
    val isMultiRest get() = symbols.size == 1 && rhythm.startsWith("rest") && rhythm.endsWith("m")
    val isNotes get() = symbols.isNotEmpty() && symbols[0].isTimed && !isMultiRest

    fun timed() = symbols.filter { it.isTimed && it.length > Fraction.ZERO }

    /** Un accord par voix, les voix qui n'ont que des silences d'abord. */
    fun intoPositions() = symbols.groupBy { it.position }.values.map { SymbolChord(it, start) }
        .sortedBy { chord -> !chord.symbols.all { it.rhythm.startsWith("rest") } }
}

internal fun groupIntoChords(voice: List<EncodedSymbol>): List<SymbolChord> =
    splitMixedChords(sortTokenChords(voice).map { SymbolChord(it) }).also(::setStartTimes)

/** Un groupe commence quand la première note encore tenue se termine, mais après les notes de ses propres voix. */
private fun setStartTimes(groups: List<SymbolChord>) {
    var time = Fraction.ZERO
    var sounding = listOf<Fraction>()
    val voiceFree = HashMap<String, Fraction>()
    for (group in groups) {
        if (group.isBarline) {
            group.start = time
            time = Fraction.ZERO
            sounding = emptyList()
            voiceFree.clear()
            continue
        }
        val timed = if (group.isNotes) group.timed() else emptyList()
        timed.forEach { s -> voiceFree[s.position]?.let { if (it > time) time = it } }
        val now = time
        group.start = now
        if (timed.isEmpty()) {
            sounding = sounding.filter { it > now }
            continue
        }
        // Une voix est libérée par sa note la plus courte
        timed.groupBy { it.position }.forEach { (position, notes) -> voiceFree[position] = now + notes.minOf { it.length } }
        val ends = sounding.filter { it > now } + timed.map { now + it.length }
        time = ends.min()
        sounding = ends.filter { it > time }
    }
}

private val BEFORE_NOTES = listOf("clef", "keySignature", "timeSignature")

/** Sépare une clé, une armure ou une barre jointe par erreur à un accord. */
private fun splitMixedChord(symbols: List<EncodedSymbol>): List<List<EncodedSymbol>> {
    val (notes, others) = symbols.partition { it.isTimed }
    if (notes.isEmpty() || others.isEmpty()) return listOf(symbols)
    val (after, before) = others.partition { "barline" in it.rhythm || "repeat" in it.rhythm }
    val kinds = before.groupBy { it.rhythm.substringBefore('_').substringBefore('/') }
    val ordered = kinds.entries.sortedBy { (kind, _) -> BEFORE_NOTES.indexOf(kind).let { if (it < 0) BEFORE_NOTES.size else it } }
    return ordered.map { it.value } + listOf(notes) + after.map { listOf(it) }
}

private fun splitMixedChords(groups: List<SymbolChord>): List<SymbolChord> {
    val result = mutableListOf<SymbolChord>()
    var splitBarline = false
    for (group in groups) {
        val parts = splitMixedChord(group.symbols)
        if (splitBarline && group.isBarline && parts.size == 1) {
            // Deux fois la même barre : on garde la plus précise
            if (group.rhythm == "barline" && result.last().rhythm != "barline") {
                splitBarline = false
                continue
            }
            result.removeAt(result.lastIndex)
        }
        parts.mapTo(result) { SymbolChord(it) }
        splitBarline = parts.size > 1 && result.last().isBarline
    }
    return result
}

/** [division] par ronde, une longueur de mesure par indication de mesure, et celle d'avant la première. */
internal class Lengths(val division: Long, val measures: List<Fraction>, val leading: Fraction)

internal fun measureLengths(groups: List<SymbolChord>): Lengths {
    val division = groups.filter { it.isNotes }.flatMap { it.timed() }.fold(4L) { d, s -> Fraction.lcm(d, s.length.den) }
    val segments = mutableListOf(mutableListOf<Fraction>())
    var leading = emptyList<Fraction>()
    var hasTime = false
    var end = Fraction.ZERO
    fun closeMeasure() {
        if (end > Fraction.ZERO) segments.last() += end
        end = Fraction.ZERO
    }
    for (group in groups) {
        if (group.rhythm.startsWith("timeSignature")) {
            closeMeasure()
            if (hasTime) segments += mutableListOf<Fraction>() else leading = segments[0].toList()
            hasTime = true
        } else if (group.isBarline) {
            closeMeasure()
        } else if (group.isNotes) {
            group.timed().forEach { end = maxOf(end, group.start + it.length) }
        }
    }
    closeMeasure()
    val all = segments.flatten()
    if (all.isEmpty()) return Lengths(division, List(segments.size) { Fraction.ONE }, Fraction.ONE)
    var following = Fraction.median(all)
    val result = segments.asReversed().map { segment ->
        if (segment.isNotEmpty()) following = Fraction.median(segment)
        following
    }.reversed()
    return Lengths(division, result, if (leading.isEmpty()) result[0] else Fraction.median(leading))
}

/** Temps et unité de temps ; sans numérateur lu, on le déduit de la longueur des mesures. */
internal fun timeSignatureOf(rhythm: String, measureLength: Fraction): Pair<Int, Int> {
    val (numerator, denominatorText) = rhythm.removePrefix("timeSignature").split("/")
    val denominator = denominatorText.toInt()
    if (numerator.isNotEmpty()) return numerator.toInt() to denominator
    for (candidate in listOf(denominator, 2 * denominator, 4 * denominator)) {
        val beats = measureLength * candidate
        if (beats.den == 1L && candidate <= 16) return maxOf(beats.toInt(), 1) to candidate
    }
    return maxOf((measureLength * denominator).roundToInt(), 1) to denominator
}

internal fun startsWithTimeSignature(groups: List<SymbolChord>): Boolean {
    for (group in groups) {
        if (group.rhythm.startsWith("timeSignature")) return true
        if (group.rhythm.startsWith("note") || group.rhythm.startsWith("rest") || group.rhythm.startsWith("measureRest") ||
            group.isBarline
        ) {
            return false
        }
    }
    return false
}

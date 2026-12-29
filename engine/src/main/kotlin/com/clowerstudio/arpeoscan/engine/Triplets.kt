// Port en Kotlin de homr/triplet_restoration.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

// Port de homr/triplet_restoration.py : retrouve les triolets imprimés sans leur « 3 », en cherchant ceux
// qui font mieux se raccorder les voix d'une mesure.

private class TimedNote(val voice: String, val duration: Fraction, val index: Int)

private typealias TimedMeasure = List<List<TimedNote>>

/** Trois accords consécutifs : indices de leurs notes, et s'ils commencent à contretemps. */
private class Three(val indices: Set<Int>, val offBeat: Boolean)

private data class ThreePlace(val places: List<Int>, val value: String)

private const val MAX_THREES_IN_A_ROW = 4
private const val MIN_TRIPLETS_ON_A_PAGE = 3
private val PLAIN = Regex("^(note|rest)_(4|8|16|32|64)$")

private val lexicographic = Comparator<List<Int>> { a, b ->
    a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x.compareTo(y) } ?: a.size.compareTo(b.size)
}

private fun splitIntoMeasures(symbols: List<EncodedSymbol>): List<TimedMeasure> {
    val indexOf = symbols.withIndex().associate { it.value to it.index }
    val measures = mutableListOf(mutableListOf<List<TimedNote>>())
    for (chord in sortTokenChords(symbols)) {
        val rhythm = chord[0].rhythm
        if ("barline" in rhythm || "repeat" in rhythm) {
            measures += mutableListOf<List<TimedNote>>()
        } else if (chord[0].isTimed && !rhythm.endsWith("m")) {
            measures.last() += chord.filter { it.isTimed }.map { TimedNote(it.position, it.duration().fraction, indexOf.getValue(it)) }
        }
    }
    return measures
}

/** Joue la mesure : un accord commence quand la première note encore tenue se termine. */
private fun play(measure: TimedMeasure, triplets: Set<Int>, onChord: (Fraction, List<Pair<String, Fraction>>) -> Unit) {
    var clock = Fraction.ZERO
    var sounding = listOf<Fraction>()
    for (chord in measure) {
        val notes = chord.mapNotNull {
            val played = if (it.index in triplets) it.duration * 2 / 3 else it.duration
            if (played > Fraction.ZERO) it.voice to clock + played else null
        }
        onChord(clock, notes)
        if (notes.isEmpty()) continue
        val now = clock
        sounding = (sounding + notes.map { it.second }).filter { it > now }
        clock = sounding.min()
        sounding = sounding.filter { it > clock }
    }
}

private class Breaks(val count: Int, val size: Fraction) : Comparable<Breaks> {
    override fun compareTo(other: Breaks) = compareValuesBy(this, other, { it.count }, { it.size })
}

/** Endroits où une voix ne reprend pas exactement là où sa note précédente s'est terminée. */
private fun countBreaks(measure: TimedMeasure, triplets: Set<Int> = emptySet()): Breaks {
    val endOfVoice = HashMap<String, Fraction>()
    var count = 0
    var size = Fraction.ZERO
    play(measure, triplets) { start, notes ->
        val ends = notes.groupBy({ it.first }, { it.second }).mapValues { it.value.max() }
        for (voice in ends.keys) {
            val before = endOfVoice[voice] ?: continue
            if (before != start) {
                count++
                size += (start - before).abs()
            }
        }
        endOfVoice += ends
    }
    val last = endOfVoice.values.maxOrNull() ?: return Breaks(count, size)
    for (end in endOfVoice.values) if (end != last) {
        count++
        size += last - end
    }
    return Breaks(count, size)
}

private fun lengthOf(measure: TimedMeasure): Fraction {
    var end = Fraction.ZERO
    play(measure, emptySet()) { _, notes -> end = (notes.map { it.second } + end).max() }
    return end
}

private fun singleThrees(measure: TimedMeasure, symbols: List<EncodedSymbol>): Map<ThreePlace, Three> {
    val found = LinkedHashMap<ThreePlace, Three>()
    for (voice in measure.flatten().map { it.voice }.toSortedSet()) {
        val chords = measure.mapIndexed { place, chord -> place to chord.filter { it.voice == voice }.map { it.index } }
            .filter { it.second.isNotEmpty() }
        val values = chords.map { (_, notes) ->
            val matches = notes.map { PLAIN.find(symbols[it].rhythm)?.groupValues?.get(2) }
            matches[0].takeIf { matches.toSet().size == 1 }
        }
        var startOfRun = 0
        values.forEachIndexed { i, value ->
            if (i > 0 && (value == null || value != values[i - 1])) startOfRun = i
            if (value == null || i + 3 > values.size || values[i + 1] != value || values[i + 2] != value) return@forEachIndexed
            val three = chords.subList(i, i + 3)
            val inVoice = three.flatMap { it.second }
            if (inVoice.none { symbols[it].rhythm.startsWith("note") }) return@forEachIndexed
            val key = ThreePlace(three.map { it.first }, value)
            val before = found[key]
            found[key] = Three(before?.indices.orEmpty() + inVoice, before?.offBeat == true || (i - startOfRun) % 3 != 0)
        }
    }
    return found
}

/** Prolonge chaque suite par le groupe de trois qui la suit directement dans les mêmes voix. */
private fun addFollowing(
    inARow: Map<ThreePlace, Three>, single: Map<ThreePlace, Three>, measure: TimedMeasure, symbols: List<EncodedSymbol>,
): Map<ThreePlace, Three> {
    val longer = LinkedHashMap<ThreePlace, Three>()
    for ((key, three) in inARow) {
        val voices = three.indices.map { symbols[it].position }.toSet()
        val next = (key.places.last() + 1 until measure.size).firstOrNull { p -> measure[p].any { it.voice in voices } }
        for ((nextKey, nextThree) in single) {
            if (nextKey.value == key.value && nextKey.places[0] == next && nextThree.indices.none { it in three.indices } &&
                nextThree.indices.map { symbols[it].position }.toSet() == voices
            ) {
                longer[ThreePlace(key.places + nextKey.places, key.value)] = Three(three.indices + nextThree.indices, three.offBeat)
            }
        }
    }
    return longer
}

private fun findThrees(measure: TimedMeasure, symbols: List<EncodedSymbol>): List<Three> {
    val single = singleThrees(measure, symbols)
    val threes = LinkedHashMap<Set<Int>, Three>()
    single.values.forEach { threes[it.indices] = it }
    var inARow = single
    repeat(MAX_THREES_IN_A_ROW - 1) {
        inARow = addFollowing(inARow, single, measure, symbols)
        inARow.values.forEach { threes.putIfAbsent(it.indices, it) }
    }
    return threes.values.sortedWith(compareBy(lexicographic) { it.indices.sorted() })
}

private fun chooseTriplets(measure: TimedMeasure, symbols: List<EncodedSymbol>): List<Set<Int>> {
    var breaks = countBreaks(measure)
    // Au-delà de deux rondes, il manque des barres : il n'y a pas de mesure à raccorder
    if (breaks.count == 0 || lengthOf(measure) > Fraction.of(2)) return emptyList()
    val chosen = mutableListOf<Set<Int>>()
    var triplets = emptySet<Int>()
    val threes = findThrees(measure, symbols)
    while (true) {
        val (best, bestBreaks) = threes.filter { t -> t.indices.none { it in triplets } }
            .map { it to countBreaks(measure, triplets + it.indices) }
            .minWithOrNull(compareBy<Pair<Three, Breaks>> { it.second }.thenBy { it.first.offBeat }) ?: break
        if (bestBreaks.count >= breaks.count) break
        chosen += best.indices
        triplets = triplets + best.indices
        breaks = bestBreaks
    }
    return chosen
}

internal fun restoreUnmarkedTriplets(symbols: List<EncodedSymbol>): List<EncodedSymbol> {
    fun valueOf(indices: Set<Int>) = symbols[indices.min()].rhythm.split("_")[1]
    val chosen = splitIntoMeasures(symbols).flatMap { chooseTriplets(it, symbols) }
    // Une page qui n'en montre qu'un ou deux n'a pas de triolets : la mesure est mal lue autrement
    val shown = chosen.groupingBy(::valueOf).eachCount()
    val triplets = chosen.filter { shown.getValue(valueOf(it)) >= MIN_TRIPLETS_ON_A_PAGE }.flatten().toSet()
    return symbols.mapIndexed { i, symbol ->
        val match = if (i in triplets) PLAIN.find(symbol.rhythm) else null
        if (match == null) symbol
        else symbol.copy(rhythm = "${match.groupValues[1]}_${match.groupValues[2].toInt() * 3 / 2}", keepDuration = false)
    }
}

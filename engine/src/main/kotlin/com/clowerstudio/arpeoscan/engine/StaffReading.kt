// Port en Kotlin de homr/staff_parsing.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Mat

// Port de homr/staff_parsing.py : lit chaque portée puis réunit les systèmes, voix par voix.

/** Pour chaque système, les parties auxquelles appartiennent ses portées ; null si c'est ambigu. */
private fun assignParts(rows: List<MultiStaff>): List<List<Int>>? {
    val layouts = rows.map { it.layout }.toSet()
    val largest = layouts.maxBy { it.size }
    if (layouts.any { it.size == largest.size && it != largest }) return null
    fun slots(row: Layout, from: Int): List<List<Int>> {
        if (row.isEmpty()) return listOf(emptyList())
        return (from until largest.size).filter { largest[it] == row[0] }
            .flatMap { slot -> slots(row.drop(1), slot + 1).map { listOf(slot) + it } }
    }
    return rows.map { slots(it.layout, 0).singleOrNull() ?: return null }
}

private fun EncodedSymbol.startsWithAny(prefixes: List<String>) = prefixes.any { rhythm.startsWith(it) }

/** Clés, armures ou mesures placées avant la première note. */
private fun leadingSigns(symbols: List<EncodedSymbol>, prefixes: List<String>): List<EncodedSymbol> {
    val result = mutableListOf<EncodedSymbol>()
    for (symbol in symbols) {
        if (symbol.startsWithAny(listOf("note", "rest", "measureRest")) || "barline" in symbol.rhythm) break
        if (!symbol.startsWithAny(prefixes)) continue
        val last = result.lastOrNull()
        if (last != null && (last.rhythm.startsWith("clef") || symbol.rhythm.startsWith("clef"))) result += EncodedSymbol("chord")
        result += symbol
    }
    return result
}

/** Silences pour une portée masquée dans un système : un par mesure de la portée visible. */
private fun measureRestsLike(symbols: List<EncodedSymbol>, isGrandStaff: Boolean, clefs: List<EncodedSymbol>): List<EncodedSymbol> {
    val result = clefs.toMutableList()
    result += leadingSigns(symbols, listOf("keySignature", "timeSignature")).filter { it.rhythm != "chord" }
    var inMeasure = false
    for (symbol in symbols) {
        if (symbol.isTimed && !inMeasure) {
            result += EncodedSymbol("measureRest", position = "upper")
            if (isGrandStaff) {
                result += EncodedSymbol("chord")
                result += EncodedSymbol("measureRest", position = "lower")
            }
            inMeasure = true
        } else if ("barline" in symbol.rhythm || "repeat" in symbol.rhythm) {
            result += EncodedSymbol(symbol.rhythm)
            inMeasure = false
        }
    }
    return result
}

internal fun readStaffs(
    detected: List<MultiStaff>,
    page: Mat,
    transformer: Transformer,
    numbers: NumberReader,
    pageToInput: (Pt) -> Pt,
    checkCancelled: () -> Unit,
    progress: (done: Int, total: Int) -> Unit,
): List<List<EncodedSymbol>> {
    var rows = detected
    var parts = rows.map { row -> row.staffs.indices.toList() }
    if (rows.map { it.staffs.size }.toSet().size > 1) {
        val assigned = assignParts(rows)
        if (assigned == null) {
            // La disposition change au milieu de la page : chaque portée est lue pour elle-même
            rows = rows.flatMap { it.breakApart() }
            parts = List(rows.size) { listOf(0) }
        } else {
            parts = assigned
        }
    }
    val voices = rows.maxOf { it.staffs.size }
    val layout = rows.first { it.staffs.size == voices }.layout
    val regions = StaffRegions(rows)
    val total = rows.sumOf { it.staffs.size }
    var done = 0
    val results = HashMap<Pair<Int, Int>, List<EncodedSymbol>>()
    for (voice in 0 until voices) rows.forEachIndexed { index, row ->
        val slot = parts[index].indexOf(voice)
        if (slot < 0) return@forEachIndexed
        checkCancelled()
        val staff = row.staffs[slot]
        val prepared = prepareStaffImage(staff, page, regions)
        var symbols = transformer.predict(prepared.image, checkCancelled)
        if (!staff.isGrandStaff) symbols = symbols.filter { !isLowerPosition(it.position) }
        symbols = numbers.read(prepared.image, symbols, prepared.staff)
        prepared.image.release()
        for (symbol in symbols) {
            if (symbol.rhythm.startsWith("chord")) continue
            symbol.imageCoordinates = symbol.coordinates?.let { PagePlace(pageToInput(prepared.toPage(it))) }
        }
        if (symbols.isNotEmpty()) results[index to voice] = symbols
        progress(++done, total)
    }
    return (0 until voices).map { voice ->
        val clefs = rows.indices.firstNotNullOfOrNull { results[it to voice] }?.let { leadingSigns(it, listOf("clef")) }.orEmpty()
        val symbols = mutableListOf<EncodedSymbol>()
        parts.forEachIndexed { index, slots ->
            val shown = slots.firstNotNullOfOrNull { results[index to it] }
            val own = if (voice !in slots && shown != null) measureRestsLike(shown, layout[voice], clefs) else results[index to voice]
            if (own != null) {
                symbols += own
                symbols += EncodedSymbol("newline")
            }
        }
        restoreUnmarkedTriplets(removeDuplicatedSymbols(symbols))
    }
}

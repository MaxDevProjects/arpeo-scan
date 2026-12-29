// Port en Kotlin de homr/system_repair.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

// Port de homr/system_repair.py : corrige le regroupement des portées en systèmes d'après la disposition
// la plus fréquente de la page (accolade manquée, pli de la feuille qui relie deux systèmes...).

/** Pour chaque portée du système : est-ce une portée double de piano ? */
internal typealias Layout = List<Boolean>

internal val MultiStaff.layout: Layout get() = staffs.map { it.isGrandStaff }

private fun List<MultiStaff>.flat() = flatMap { it.staffs }

private fun isUniform(rows: List<MultiStaff>) = rows.map { it.layout }.toSet().size == 1

private fun countLayouts(layouts: List<Layout>): Map<Layout, Int> = layouts.groupingBy { it }.eachCountTo(LinkedHashMap())

private fun mostCommon(counts: Map<Layout, Int>): Layout? {
    val top = counts.entries.sortedByDescending { it.value }
    return if (top.isEmpty() || (top.size > 1 && top[1].value == top[0].value)) null else top[0].key
}

private fun verticalGap(upper: Staff, lower: Staff): Double? {
    val points = upper.grid.associateBy { pyRound(it.x) }
    return lower.grid.mapNotNull { p -> points[pyRound(p.x)]?.let { p.y.first() - it.y.last() } }.takeIf { it.isNotEmpty() }?.median()
}

private fun possibleGrandStaffs(rows: List<MultiStaff>, strict: Boolean, guessLoneStaffs: Boolean): Set<Pair<Staff, Staff>> {
    val flat = rows.flat()
    val systemOf = rows.flatMap { row -> row.staffs.map { it to row } }.toMap()
    val knownGaps = flat.filter { it.isGrandStaff }.flatMap { it.grid }.filter { it.y.size == 2 * LINES }
        .map { (it.y[LINES] - it.y[LINES - 1]) * (LINES - 1) / (it.y[LINES - 1] - it.y[0]) }
    val maxGap = if (knownGaps.isEmpty()) Double.POSITIVE_INFINITY else 1.5 * knownGaps.median()
    val measured = flat.zipWithNext(::verticalGap)
    val gaps = flat.zipWithNext { a, b -> b.minY - a.maxY }.mapIndexed { i, distance -> measured[i] ?: distance }
    val result = HashSet<Pair<Staff, Staff>>()
    flat.zipWithNext().forEachIndexed { i, (upper, lower) ->
        val gap = measured[i]
        val unit = minOf(upper.averageUnitSize, lower.averageUnitSize)
        if (upper.isGrandStaff || lower.isGrandStaff || gap == null || gap > maxGap * unit) return@forEachIndexed
        val neighbors = listOf(i - 1, i + 1)
            .filter { it in gaps.indices && !flat[it].isGrandStaff && !flat[it + 1].isGrandStaff }.map { gaps[it] }
        val connected = systemOf[upper] === systemOf[lower]
        val lone = listOf(upper, lower).all { systemOf.getValue(it).staffs.size == 1 }
        val guess = !strict && (guessLoneStaffs || !lone)
        if (guess || connected || neighbors.all { gap < 0.8 * it }) result += upper to lower
    }
    return result
}

private fun fitToLayout(staffs: List<Staff>, layout: Layout, grandStaffs: Set<Pair<Staff, Staff>>): List<Staff>? {
    val result = mutableListOf<Staff>()
    var i = 0
    for (isGrand in layout) {
        if (i < staffs.size && staffs[i].isGrandStaff == isGrand) {
            result += staffs[i++]
        } else if (isGrand && i + 1 < staffs.size && (staffs[i] to staffs[i + 1]) in grandStaffs) {
            result += staffs[i].merge(staffs[i + 1])
            i += 2
        } else {
            return null
        }
    }
    return result.takeIf { i == staffs.size }
}

private fun fitNeighbors(
    rows: List<MultiStaff>, start: Int, layout: Layout, grandStaffs: Set<Pair<Staff, Staff>>,
): Pair<List<Staff>, Int>? {
    for (end in start + 1..rows.size) {
        val group = rows.subList(start, end).flat()
        if (group.size > 2 * layout.size) return null
        if (layout.none { it } && group.size == end - start && group.size > 1) continue
        fitToLayout(group, layout, grandStaffs)?.let { return it to end }
    }
    return null
}

private fun repair(rows: List<MultiStaff>, layout: Layout, strict: Boolean, guessLoneStaffs: Boolean): List<MultiStaff> {
    val grandStaffs = possibleGrandStaffs(rows, strict, guessLoneStaffs)
    val result = mutableListOf<MultiStaff>()
    var i = 0
    while (i < rows.size) {
        val row = rows[i]
        val repeats = row.staffs.size / layout.size
        if (row.layout == layout) {
            result += row
            i++
        } else if (repeats > 1 && !row.certain && row.layout == List(repeats) { layout }.flatten()) {
            row.staffs.chunked(layout.size).mapTo(result) { MultiStaff(it) }
            i++
        } else {
            val fit = fitNeighbors(rows, i, layout, grandStaffs)
            result += if (fit == null) row else MultiStaff(fit.first)
            i = fit?.second ?: (i + 1)
        }
    }
    return result
}

private fun repairScore(rows: List<MultiStaff>, layout: Layout): Double {
    val systemOf = rows.flatMap { row -> row.staffs.map { it to row } }.toMap()
    return repair(rows, layout, strict = true, guessLoneStaffs = true).filter { it.layout == layout }.sumOf { row ->
        val own = row.staffs.toSet()
        val contradicts = row.staffs.any { staff -> systemOf[staff]?.let { own.containsAll(it.staffs) } != true }
        (row.staffs.size + layout.count { it }) * if (contradicts) 0.5 else 1.0
    }
}

private fun mixedLayouts(rows: List<MultiStaff>): Map<Layout, Int> {
    val mixed = rows.map { it.layout }.filter { it.toSet().size > 1 }
    val neighbors = rows.zipWithNext { a, b -> a.layout + b.layout }.filter { it.size == 2 && it[0] != it[1] }
    return countLayouts(mixed + neighbors)
}

private fun commonLayout(rows: List<MultiStaff>): Layout? {
    val mixed = mixedLayouts(rows)
    mostCommon(mixed)?.let { if (mixed.getValue(it) > 1) return it }
    val counts = countLayouts(rows.map { it.layout })
    val order = Comparator<Layout> { a, b ->
        a.zip(b).firstOrNull { (x, y) -> x != y }?.let { (x, y) -> x.compareTo(y) } ?: a.size.compareTo(b.size)
    }
    return (counts.keys + mixed.keys).sortedWith(order)
        .filter { !(it.size > 1 && it.all { grand -> grand } && (counts[it] ?: 0) < 2) }
        .maxWithOrNull(compareBy<Layout> { repairScore(rows, it) }.thenBy { counts[it] ?: 0 })
}

/** Motif de portées simples et doubles qui se répète, avec le moins de portées ignorées en haut et en bas. */
private fun periodicCore(layout: Layout): Triple<Int, Int, Int>? {
    var best: Triple<Int, Int, Int>? = null
    for (period in 1..layout.size / 2) for (front in 0..period) for (back in 0..period) {
        val core = layout.subList(front, maxOf(front, layout.size - back))
        if (core.size < 2 * period || core.size % period != 0 || core.chunked(period).toSet().size != 1) continue
        val trim = front + back
        val current = best
        if (current == null || trim < current.second + current.third ||
            (trim == current.second + current.third && period < current.first)
        ) {
            best = Triple(period, front, back)
        }
    }
    return best
}

private fun regroupByPattern(rows: List<MultiStaff>): List<MultiStaff>? {
    val flat = rows.flat()
    val (period, front, back) = periodicCore(flat.map { it.isGrandStaff }) ?: return null
    val end = flat.size - back
    val mixes = flat.subList(front, front + period).map { it.isGrandStaff }.toSet().size == 2
    if (!mixes || (front + back > 0 && rows.any { it.staffs.size > 1 })) return null
    return flat.subList(0, front).map { MultiStaff(listOf(it)) } +
        flat.subList(front, end).chunked(period).map { MultiStaff(it) } +
        flat.subList(end, flat.size).map { MultiStaff(listOf(it)) }
}

private fun convertToLayout(row: MultiStaff, layout: Layout): MultiStaff? {
    if (row.layout == layout) return row
    val singles = row.staffs.flatMap { staff ->
        if (staff.isGrandStaff) staff.split()?.toList() ?: return null else listOf(staff)
    }.iterator()
    val staffs = layout.map { isGrand ->
        val staff = singles.next()
        if (!isGrand) return@map staff
        val lower = singles.next()
        if (verticalGap(staff, lower) == null) return null
        staff.merge(lower)
    }
    return MultiStaff(staffs, row.certain)
}

/** Si tous les systèmes ont autant de portées, corrige les accolades manquées ou inventées. */
private fun unifyGrandStaffs(rows: List<MultiStaff>): List<MultiStaff> {
    if (rows.map { row -> row.staffs.size + row.staffs.count { it.isGrandStaff } }.toSet().size != 1) return rows
    val layout = mostCommon(countLayouts(rows.map { it.layout })) ?: return rows
    return rows.map { convertToLayout(it, layout) ?: return rows }
}

internal fun repairSystems(detected: List<MultiStaff>): List<MultiStaff> {
    val rows = unifyGrandStaffs(detected)
    if (isUniform(rows) && rows[0].staffs.size > 1) return rows
    val layout = commonLayout(rows)
    val repaired = if (layout == null) {
        rows
    } else {
        // Les portées isolées ne sont appariées au jugé que si d'autres systèmes montrent la disposition
        val mixed = mixedLayouts(rows)
        val shown = mostCommon(mixed) == layout && mixed.getValue(layout) > 1
        repair(rows, layout, strict = false, guessLoneStaffs = shown)
    }
    if (!isUniform(repaired) && rows.none { it.certain }) regroupByPattern(rows)?.let { return it }
    if (layout == null) return repaired
    // Une portée simple tout en bas d'une page de piano est presque toujours une fausse détection
    val singles = repaired.filter { it.layout == listOf(false) }
    val dropLast = false !in layout && singles.size == 1 && singles[0] === repaired.last() && repaired.size >= 3
    return if (dropLast) repaired.dropLast(1) else repaired
}

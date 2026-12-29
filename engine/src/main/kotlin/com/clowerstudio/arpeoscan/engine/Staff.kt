// Port en Kotlin de homr/model.py, homr/constants.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import kotlin.math.abs
import kotlin.math.max

// Port de homr/model.py et homr/constants.py (les notes de la segmentation ne servent pas à la transcription).

internal const val LINES = 5

internal fun maxLineGapSize(unitSize: Double) = 5 * unitSize

/** Hauteur des lignes d'une portée (5) ou d'un système de piano (10) à une abscisse donnée. */
internal class StaffPoint(val x: Double, val y: DoubleArray, val angle: Double) {
    init {
        require(y.isNotEmpty() && y.size % LINES == 0) { "Une portée a 5 ou 10 lignes" }
    }

    val averageUnitSize = (y.last() - y.first()) / (y.size - 1)

    fun merge(other: StaffPoint) = StaffPoint(x, (y + other.y).also { it.sort() }, (angle + other.angle) / 2)

    fun transform(f: (Pt) -> Pt): StaffPoint {
        val points = y.map { f(Pt(x, it)) }
        return StaffPoint(points.map { it.x }.mean(), DoubleArray(y.size) { points[it].y }, angle)
    }
}

/** Une portée ; [barLines] contient le centre de ses barres de mesure. */
internal class Staff(val grid: List<StaffPoint>, val isGrandStaff: Boolean = false) {
    val minX = grid.first().x
    val maxX = grid.last().x
    val minY = grid.minOf { it.y.min() }
    val maxY = grid.maxOf { it.y.max() }
    val averageUnitSize = grid.map { it.averageUnitSize }.median()
    val barLines = mutableListOf<Pt>()

    fun at(x: Double): StaffPoint? {
        val closest = grid.minBy { abs(it.x - x) }
        return closest.takeIf { abs(it.x - x) <= 50 }
    }

    /** Réunit la main droite et la main gauche. */
    fun merge(other: Staff): Staff {
        val a = grid.associateBy { pyRound(it.x) }
        val b = other.grid.associateBy { pyRound(it.x) }
        val merged = a.keys.filter { it in b }.sorted().map { a.getValue(it).merge(b.getValue(it)) }
        return Staff(merged, isGrandStaff = true).also {
            it.barLines += barLines
            it.barLines += other.barLines
        }
    }

    fun split(): Pair<Staff, Staff>? {
        val points = grid.filter { it.y.size == 2 * LINES }
        if (points.isEmpty()) return null
        val upper = Staff(points.map { StaffPoint(it.x, it.y.copyOfRange(0, LINES), it.angle) })
        val lower = Staff(points.map { StaffPoint(it.x, it.y.copyOfRange(LINES, 2 * LINES), it.angle) })
        val boundary = points.map { (it.y[LINES - 1] + it.y[LINES]) / 2 }.median()
        for (bar in barLines) (if (bar.y < boundary) upper else lower).barLines += bar
        return upper to lower
    }

    fun transform(f: (Pt) -> Pt) = Staff(grid.map { it.transform(f) }, isGrandStaff).also { copy ->
        barLines.mapTo(copy.barLines, f)
    }

    /** Ordonnée d'une ligne, constante au-delà des extrémités. */
    fun lineAt(line: Int, x: DoubleArray): DoubleArray {
        val xs = DoubleArray(grid.size) { grid[it].x }
        val ys = DoubleArray(grid.size) { grid[it].y.let { y -> if (line < 0) y[y.size + line] else y[line] } }
        return DoubleArray(x.size) { interp(x[it], xs, ys) }
    }
}

/** Un système : les portées jouées ensemble. */
internal class MultiStaff(staffs: List<Staff>, val certain: Boolean = false) {
    val staffs = staffs.sortedBy { it.minY }

    fun breakApart() = staffs.map { MultiStaff(listOf(it)) }
}

/** Limites verticales des portées voisines, pour ne pas découper dedans. */
internal class StaffRegions(systems: List<MultiStaff>) {
    private val staffs = systems.flatMap { it.staffs }

    private fun overlaps(a: Staff, b: Staff) = !(b.minX > a.maxX || a.minX > b.maxX)

    fun endOfStaffAbove(staff: Staff) =
        staffs.filter { it.minY < staff.minY && overlaps(staff, it) }.maxOfOrNull { it.maxY } ?: 0.0

    fun startOfStaffBelow(staff: Staff) =
        staffs.filter { it.maxY > staff.maxY && overlaps(staff, it) }.minOfOrNull { it.minY } ?: 1e12
}

private const val MAX_BAR_WIDTH_UNITS = 2
private const val MIN_BAR_HEIGHT_UNITS = 3

internal fun detectBarLines(candidates: List<RotatedBox>, unitSize: Double) =
    candidates.filter { it.h >= MIN_BAR_HEIGHT_UNITS * unitSize && it.w <= MAX_BAR_WIDTH_UNITS * unitSize }

/** Rattache aux portées les barres qui vont de la première à la dernière ligne. */
internal fun addBarLinesToStaffs(staffs: List<Staff>, barLines: List<RotatedBox>) {
    for (bar in barLines) {
        val p = bar.box.points()
        val x = (p[0] + p[2] + p[4] + p[6]) / 4.0
        val top = minOf(minOf(p[1], p[3]), minOf(p[5], p[7])).toDouble()
        val bottom = maxOf(maxOf(p[1], p[3]), maxOf(p[5], p[7])).toDouble()
        for (staff in staffs) {
            val point = staff.at(x) ?: continue
            val unit = point.averageUnitSize
            if (top <= point.y.first() + 0.5 * unit && bottom >= point.y.last() - 0.5 * unit) {
                staff.barLines += Pt(x, (point.y.first() + point.y.last()) / 2)
            }
        }
    }
}

internal class NoteheadWithStem(val notehead: EllipseBox, val stem: RotatedBox?)

/** Associe chaque tête de note à sa hampe : les traits verticaux restants peuvent être des barres de mesure. */
internal fun combineNoteheadsWithStems(noteheads: List<EllipseBox>, stems: List<RotatedBox>): List<NoteheadWithStem> {
    val filter = TouchFilter(stems)
    return noteheads.sortedBy { it.cy }.map { notehead ->
        val thick = notehead.thicker(15)
        NoteheadWithStem(notehead, filter.candidates(thick).map { stems[it] }.firstOrNull { it.isOverlapping(thick) })
    }
}

internal fun overlapsHorizontally(a: Staff, b: Staff): Boolean {
    val overlap = minOf(a.maxX, b.maxX) - max(a.minX, b.minX)
    return overlap > 0.3 * minOf(a.maxX - a.minX, b.maxX - b.minX)
}

// Port en Kotlin de homr/staff_detection.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

// Port de homr/staff_detection.py : retrouve les cinq lignes de chaque portée, même courbées ou interrompues.

internal fun makeLinesStronger(img: Mat, width: Int, height: Int): Mat {
    val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(width.toDouble(), height.toDouble()))
    val out = Mat()
    Imgproc.dilate(img, out, kernel)
    Imgproc.threshold(out, out, 0.1, 1.0, Imgproc.THRESH_BINARY)
    return out
}

private class LineSegment(fragments: List<RotatedBox>) {
    val fragments = fragments.sortedBy { it.cx }
    val fragmentSet: Set<RotatedBox> by lazy(LazyThreadSafetyMode.NONE) { this.fragments.toHashSet() }
    val minX = fragments.minOf { it.left }
    val maxX = fragments.maxOf { it.right }
    val minY = fragments.minOf { it.cy - it.h / 2 }
    val maxY = fragments.maxOf { it.cy + it.h / 2 }

    fun merge(other: LineSegment) =
        LineSegment(fragments + other.fragments.filter { it !in fragmentSet }.distinct())

    fun at(x: Double): RotatedBox? = fragments.firstOrNull { x >= it.left - 10 && x <= it.right + 10 }

    fun extrapolatedY(x: Double) = (at(x) ?: fragments[0]).centerAt(x)

    fun containsAll(other: LineSegment) = fragmentSet.containsAll(other.fragmentSet)
}

/** Cinq lignes parallèles autour d'un symbole qui est toujours sur une portée (clé, barre de mesure). */
private class StaffAnchor(val lines: List<LineSegment>, val symbol: RotatedBox) {
    val averageUnitSize = lines.map { it.fragments[0].centerAt(symbol.cx) }.sorted().zipWithNext { a, b -> abs(b - a) }.mean()
    val zoneStart = (lines.minOf { it.minY } - 5 * averageUnitSize).toInt()
    val zoneStop = (lines.maxOf { it.maxY } + 5 * averageUnitSize).toInt()
}

private fun lineContour(lines: List<LineSegment>) = Contour.concat(lines.flatMap { l -> l.fragments.map { it.contour } })

/** Portée brute : lignes trouvées dans l'image, avec des trous et des extrémités inégales. */
private class RawStaff private constructor(
    val lines: List<LineSegment>,
    val anchors: List<StaffAnchor>,
    contour: Contour,
) : RotatedBox(minAreaRect(contour), contour) {
    constructor(lines: List<LineSegment>, anchors: List<StaffAnchor>) : this(lines, anchors, lineContour(lines))

    val minX = left
    val maxX = right
    val minY = cy - h / 2
    val maxY = cy + h / 2

    fun merge(other: RawStaff) = RawStaff(lines.mapIndexed { i, line -> other.lines[i].merge(line) }, anchors + other.anchors)
}

private class StaffDraft(val lines: List<LineSegment>, val anchors: List<StaffAnchor>) {
    fun merge(other: StaffDraft) =
        StaffDraft(lines.mapIndexed { i, line -> other.lines[i].merge(line) }, anchors + other.anchors)
}

/** Relie les fragments qui se prolongent les uns les autres. */
private fun connectStaffLines(fragments: List<RotatedBox>, unitSize: Double): List<LineSegment> {
    // Parcours de gauche à droite, à égalité dans l'ordre inverse de la liste comme dans homr
    val leftToRight = fragments.sortedByDescending { it.left }.asReversed()
    val result = mutableListOf<MutableList<RotatedBox>>()
    var active = mutableListOf<MutableList<RotatedBox>>()
    var lastCleanup = 0.0
    val maxGap = maxLineGapSize(unitSize)
    for (fragment in leftToRight) {
        val x = fragment.left
        if (x - lastCleanup > maxGap) {
            active = active.filter { x - it.last().right < maxGap }.toMutableList()
            lastCleanup = x
        }
        if (fragment.w < unitSize / 5) continue
        var connected = false
        for (line in active) {
            if (line.last().isOverlappingExtrapolated(fragment, unitSize)) {
                line.add(fragment)
                connected = true
            }
        }
        if (!connected) {
            val line = mutableListOf(fragment)
            result.add(line)
            active.add(line)
        }
    }
    return result.sortedBy { it[0].cy }.map { LineSegment(it) }
}

private fun anchorFitsLines(anchor: StaffAnchor, lines: List<LineSegment>): Boolean {
    var matched = false
    anchor.lines.forEachIndexed { i, anchorLine ->
        lines.forEachIndexed { j, line ->
            if (line.containsAll(anchorLine)) {
                if (i != j) return false
                matched = true
            }
        }
    }
    return matched
}

private fun findRawStaffs(anchors: List<StaffAnchor>, fragments: List<RotatedBox>): List<RawStaff> {
    val staffs = mutableListOf<StaffDraft>()
    for (anchor in anchors) {
        val existing = staffs.firstOrNull { s -> anchor.lines.indices.any { s.lines[it].containsAll(anchor.lines[it]) } }
        val inZone = fragments.filter { it.cy >= anchor.zoneStart && it.cy <= anchor.zoneStop }
        val connected = connectStaffLines(inZone, anchor.averageUnitSize)
        val lines = anchor.lines.map { line -> connected.filter { it.containsAll(line) }.singleOrNull() ?: line }
        val draft = StaffDraft(lines, listOf(anchor))
        if (existing != null) {
            staffs.remove(existing)
            staffs.add(existing.merge(draft))
            continue
        }
        var covered = staffs.filter { s -> s.anchors.any { anchorFitsLines(it, lines) } }
        if (covered.isNotEmpty()) {
            // Une ébauche plus à gauche et non couverte porte sans doute la clé : ne pas la mettre en minorité
            val box = RawStaff(lines, listOf(anchor))
            for (other in staffs) {
                if (other in covered) continue
                val otherBox = RawStaff(other.lines, other.anchors)
                if (otherBox.minX < box.minX && box.isOverlapping(otherBox)) {
                    covered = emptyList()
                    break
                }
            }
        }
        if (covered.isEmpty()) {
            staffs.add(draft)
        } else {
            val merged = (covered.drop(1) + draft).fold(covered[0]) { a, b -> a.merge(b) }
            staffs.removeAll(covered.toSet())
            staffs.add(merged)
        }
    }
    return staffs.map { RawStaff(it.lines, it.anchors) }
}

private fun removeDuplicateStaffs(staffs: List<RawStaff>): List<RawStaff> {
    var result = mutableListOf<RawStaff>()
    for (staff in staffs) {
        val overlapping = result.filter { staff.isOverlapping(it) }
        if (overlapping.isEmpty()) {
            result.add(staff)
        } else if (overlapping.size == 1 && overlapping[0].anchors.size < staff.anchors.size) {
            result = result.filter { it != overlapping[0] }.toMutableList()
            result.add(staff)
        }
    }
    return result
}

/** Vrai si l'espace entre les deux portées contient de l'encre : la gouttière entre deux pages est vide. */
private fun gapHasInk(left: RawStaff, right: RawStaff, ink: Mat): Boolean {
    val x0 = max(left.maxX.toInt(), 0)
    val x1 = right.minX.toInt()
    if (x1 <= x0) return true
    val y0 = max(min(left.minY, right.minY).toInt(), 0)
    val y1 = min(ink.rows(), max(left.maxY, right.maxY).toInt())
    if (y1 <= y0) return false
    val columns = Mat()
    Core.reduce(ink.submat(y0, y1, x0, min(x1, ink.cols())), columns, 0, Core.REDUCE_MAX)
    return Core.countNonZero(columns).toDouble() / columns.cols() >= 0.5
}

private fun continues(left: RawStaff, right: RawStaff): Boolean {
    val unitSize = (left.anchors + right.anchors).map { it.averageUnitSize }.mean()
    val gap = right.minX - left.maxX
    if (unitSize <= 0 || gap < 0 || gap > 15 * unitSize) return false
    val aligned = left.lines.zip(right.lines).count { (l, r) ->
        abs(l.fragments.last().centerAt(l.maxX) - r.fragments.first().centerAt(r.minX)) <= unitSize / 2
    }
    return aligned >= LINES - 1
}

private fun mergeStaffsInSameRow(staffs: List<RawStaff>, ink: Mat): List<RawStaff> {
    val result = staffs.sortedBy { it.minX }.toMutableList()
    var i = 0
    while (i < result.size) {
        val right = result.drop(i + 1).firstOrNull { continues(result[i], it) && gapHasInk(result[i], it, ink) }
        if (right == null) {
            i++
            continue
        }
        val merged = result[i].merge(right)
        result.remove(right)
        result[i] = merged
    }
    return result
}

private fun areLinesCrossing(lines: List<LineSegment>): Boolean {
    for (i in lines.indices) for (j in i + 1 until lines.size) {
        val start = max(lines[i].minX, lines[j].minX)
        val stop = min(lines[i].maxX, lines[j].maxX)
        if (start >= stop) continue
        val a = lines[i].extrapolatedY(start) - lines[j].extrapolatedY(start)
        val b = lines[i].extrapolatedY(stop) - lines[j].extrapolatedY(stop)
        if (a == 0.0 || b == 0.0 || (a > 0) != (b > 0)) return true
    }
    return false
}

private fun areLinesParallel(lines: List<LineSegment>, unitSize: Double): Boolean {
    val all = lines.flatMap { it.fragments }
    if (all.isEmpty()) return false
    val average = all.map { it.angle }.mean()
    return all.none { abs(it.angle - average) > 10 && it.w > 2 * unitSize }
}

private fun findStaffAnchors(
    fragments: List<RotatedBox>, symbols: List<RotatedBox>, areClefs: Boolean,
): List<StaffAnchor> {
    val filter = TouchFilter(fragments)
    // Le symbole coupe les lignes : on cherche aussi à sa gauche et à sa droite
    val offsets = if (areClefs) listOf(-10, 0, 10, 30, 60, 80) else listOf(-10, -5, 0, 5, 10)
    val result = mutableListOf<StaffAnchor>()
    for (center in symbols) for (offset in offsets) {
        val symbol = if (offset == 0) center else center.moveX(offset)
        val unitSize = pyRound(symbol.h / (LINES - 1))
        val thick = symbol.taller(unitSize)
        val touching = filter.candidates(thick).map { fragments[it] }.filter { it.isIntersecting(thick) }
        var lines = connectStaffLines(touching, unitSize.toDouble())
        if (lines.size > LINES) lines = lines.filter { it.maxX - it.minX > 2 * unitSize }
        if (lines.size != LINES || !areLinesParallel(lines, unitSize.toDouble()) || areLinesCrossing(lines)) continue
        val startsOnLine = areClefs || lines.any { line ->
            val y = line.at(symbol.cx)?.centerAt(symbol.cx)
            y != null && abs(y - symbol.cy) < unitSize
        }
        if (startsOnLine) result.add(StaffAnchor(lines, symbol))
    }
    return result
}

private fun resampleSegment(anchor: StaffAnchor, staff: RawStaff, xs: IntProgression): List<StaffPoint> {
    val unit = anchor.averageUnitSize
    var previous = DoubleArray(LINES) { anchor.lines[it].fragments[0].centerAt(anchor.symbol.cx) }
    val result = mutableListOf<StaffPoint>()
    for (xi in xs) {
        val x = xi.toDouble()
        val lines = staff.lines.map { it.at(x) }
        val centers = Array(lines.size) { lines[it]?.centerAt(x) }
        val values = centers.filterNotNull()
        if (values.isEmpty()) continue
        for (i in 0 until values.size - 1) {
            if (values[i + 1] - values[i] < 0.5 * unit) {
                centers[i] = null
                centers[i + 1] = null
            }
        }
        for (i in previous.indices) centers[i]?.let { if (abs(it - previous[i]) > 0.5 * unit) centers[i] = null }
        var known = -1
        for (i in centers.indices.toList() + centers.indices.reversed()) {
            if (centers[i] != null) known = i else if (known >= 0) centers[i] = centers[known]!! + unit * (i - known)
        }
        if (centers.any { it == null }) continue
        previous = DoubleArray(centers.size) { centers[it]!! }
        result.add(StaffPoint(x, previous, lines.filterNotNull().map { it.angle }.mean()))
    }
    return result
}

/** Rééchantillonne la portée : tous les 10 px, la hauteur de ses cinq lignes. */
private fun resampleStaff(staff: RawStaff): Staff? {
    val density = 10
    fun snap(x: Double) = pyRound(x / density) * density
    val anchors = staff.anchors.sortedBy { it.symbol.cx }
    val stop = (floor(staff.maxX / density) + 1) * density
    var x = floor(staff.minX / density) * density
    val grid = mutableListOf<StaffPoint>()
    anchors.forEachIndexed { i, anchor ->
        val center = anchor.symbol.cx
        val toLeft = snap(x) until snap(center) step density
        val rightStart: Int
        val rightStop: Int
        if (i < anchors.size - 1) {
            rightStart = center.toInt()
            rightStop = ((center + anchors[i + 1].symbol.cx) / 2).toInt()
        } else {
            rightStart = snap(center)
            rightStop = snap(stop)
        }
        x = rightStop.toDouble()
        grid += resampleSegment(anchor, staff, toLeft.reversed()).reversed()
        grid += resampleSegment(anchor, staff, rightStart until rightStop step density)
    }
    return if (grid.isEmpty()) null else Staff(grid)
}

private fun filterEdgeOfVision(staffs: List<Staff>, rows: Int, cols: Int): List<Staff> {
    if (staffs.isEmpty()) return staffs
    val usual = staffs.map { it.maxX - it.minX }.mean()
    return staffs.filter {
        val atEdge = it.minX < 0.01 * cols || it.maxX > 0.99 * cols
        it.maxY < rows && it.minY >= 0 && !(atEdge && it.maxX - it.minX < usual / 2)
    }
}

/** Étendue horizontale des longues portées de la page. */
private fun mainColumn(extents: List<Pair<Double, Double>>): Pair<Double, Double> {
    val longest = extents.maxOf { it.second - it.first }
    val long = extents.filter { it.second - it.first >= 0.75 * longest }
    return long.map { it.first }.median() to long.map { it.second }.median()
}

private fun shareInColumn(left: Double, right: Double, column: Pair<Double, Double>) =
    if (right > left) (min(right, column.second) - max(left, column.first)) / (right - left) else 0.0

/** Si la photo montre deux pages côte à côte, ne garde que celle de gauche. */
private fun leftPage(staffs: List<Staff>): List<Staff> {
    val unit = staffs.map { it.averageUnitSize }.median()
    for (split in staffs.map { it.maxX }.distinct().sorted()) {
        val (left, right) = staffs.partition { it.maxX <= split }
        if (left.size < 2 || right.size < 2 || right.minOf { it.minX } - split < 2 * unit) continue
        if (left.map { it.maxX - it.minX }.median() >= right.map { it.maxX - it.minX }.median() / 2) return left
    }
    return staffs
}

private fun filterNeighborPage(all: List<Staff>): List<Staff> {
    if (all.isEmpty()) return all
    val staffs = leftPage(all)
    val column = mainColumn(staffs.map { it.minX to it.maxX })
    val minWidth = (column.second - column.first) / 2
    return staffs.filter { it.maxX - it.minX >= minWidth || shareInColumn(it.minX, it.maxX, column) >= 0.5 }
}

private fun filterUnusualAnchors(anchors: List<StaffAnchor>): List<StaffAnchor> {
    if (anchors.isEmpty()) return anchors
    val sizes = anchors.map { it.averageUnitSize }
    val mean = sizes.mean()
    val deviation = sizes.std()
    return anchors.filter { abs(it.averageUnitSize - mean) <= 3 * deviation }
}

/** Lignes horizontales groupées par cinq dans une tranche verticale de l'image. */
private fun findFiveLineGroups(image: Mat, zones: List<IntRange>, unitSize: Double): List<RotatedBox> =
    zones.filter { !it.isEmpty() }.flatMap { zone ->
        val width = zone.last + 1 - zone.first
        horizontalLineGroups(image.submat(0, image.rows(), zone.first, zone.last + 1), unitSize).map { group ->
            val cx = zone.first + width / 2.0
            val cy = (group.min() + group.max()) / 2.0
            val box = RRect(cx.toInt().toDouble(), cy.toInt().toDouble(), width.toDouble(), (group.max() - group.min()).toDouble(), 0.0)
            RotatedBox(box, Contour.NONE)
        }
    }

private fun horizontalLineGroups(slice: Mat, unitSize: Double): List<List<Int>> {
    val counts = DoubleArray(slice.rows() + 2)
    val row = ByteArray(slice.cols())
    for (y in 0 until slice.rows()) {
        slice.get(y, 0, row)
        counts[y + 1] = row.count { it.toInt() != 0 }.toDouble()
    }
    val list = counts.toList()
    val std = list.std()
    if (std == 0.0) return emptyList()
    val mean = list.mean()
    val norm = DoubleArray(counts.size) { (counts[it] - mean) / std }
    val centers = findPeaks(norm, height = 0.0, distance = 0.7 * unitSize, prominence = 1.0).map { it - 1 }
    if (centers.size < LINES) return emptyList()
    val gaps = centers.zipWithNext { a, b -> (b - a).toDouble() }
    val maxGap = gaps.sorted().take(max(5, pyRound(centers.size * 0.2))).mean() * 1.5
    val groups = mutableListOf(mutableListOf(centers[0]))
    for (i in 1 until centers.size) {
        if (gaps[i - 1] > maxGap) groups.add(mutableListOf())
        groups.last().add(centers[i])
    }
    return groups.filter { it.size == LINES }
}

private fun predictOtherAnchorsFromClefs(clefs: List<StaffAnchor>, image: Mat): List<RotatedBox> {
    if (clefs.isEmpty()) return emptyList()
    val zones = clefs
        .map { max(it.symbol.left.toInt(), 0) to min((it.symbol.right + 10).toInt(), image.cols()) }
        .sortedBy { it.first }
    val merged = mutableListOf<Pair<Int, Int>>()
    for (zone in zones) {
        if (merged.isNotEmpty() && zone.first < merged.last().second) {
            merged[merged.size - 1] = merged.last().first to zone.second
        } else {
            merged.add(zone)
        }
    }
    val symbols = clefs.map { it.symbol }
    return findFiveLineGroups(image, merged.map { it.first until it.second }, clefs.map { it.averageUnitSize }.mean())
        .filter { !it.isOverlappingWithAny(symbols) }
}

/** Portées dont la clé et les barres ont été manquées, par exemple sur une photo floue. */
private fun findStaffsWithoutClef(
    raw: List<RawStaff>, clefs: List<StaffAnchor>, fragments: List<RotatedBox>, image: Mat,
): List<RawStaff> {
    if (raw.isEmpty() || clefs.isEmpty()) return emptyList()
    val unitSize = clefs.map { it.averageUnitSize }.mean()
    val sliceWidth = max(10, (2 * unitSize).toInt())
    val zones = listOf(0.2, 0.35, 0.5, 0.65, 0.8).map {
        val start = (it * image.cols()).toInt()
        start until min(image.cols(), start + sliceWidth)
    }
    val boxes = findFiveLineGroups(image, zones, unitSize).filter { !it.isOverlappingWithAny(raw) }
    val anchors = filterUnusualAnchors(findStaffAnchors(fragments, boxes, areClefs = true))
    val column = mainColumn(raw.map { it.minX to it.maxX })
    val minWidth = (column.second - column.first) / 2
    return removeDuplicateStaffs(findRawStaffs(anchors, fragments)).filter { c ->
        c.maxX - c.minX >= minWidth && shareInColumn(c.minX, c.maxX, column) >= 0.9 && !c.isOverlappingWithAny(raw)
    }
}

/** Coupe les longs fragments courbés en morceaux qui suivent mieux la courbe. */
internal fun breakWideFragments(fragments: List<RotatedBox>, limit: Int = 100): List<RotatedBox> {
    val result = mutableListOf<RotatedBox>()
    fun box(points: List<Pair<Int, Int>>): RotatedBox {
        val contour = Contour(IntArray(points.size * 2) { if (it % 2 == 0) points[it / 2].first else points[it / 2].second })
        return RotatedBox(minAreaRect(contour), contour)
    }
    for (fragment in fragments) {
        var remaining = fragment
        while (remaining.w > limit) {
            val points = List(remaining.contour.size) { remaining.contour.x(it) to remaining.contour.y(it) }
            val split = points.minOf { it.first } + limit
            val (left, right) = points.partition { it.first < split }
            if (left.isEmpty() || right.isEmpty()) break
            val sortedRight = right.sortedBy { it.first }
            // Le premier point de droite relie les deux morceaux
            result += box(left.sortedBy { it.first } + sortedRight[0])
            remaining = box(sortedRight + sortedRight[0])
        }
        result += remaining
    }
    return result
}

/** Interligne estimé autour des clés, quand la page n'a aucune tête de note. */
internal fun estimateUnitSizeFromClefs(fragments: List<RotatedBox>, clefsKeys: List<RotatedBox>): Double? =
    findStaffAnchors(fragments, clefsKeys, areClefs = true).map { it.averageUnitSize }.takeIf { it.isNotEmpty() }?.median()

internal fun detectStaffs(
    staffImage: Mat, symbols: Mat, fragments: List<RotatedBox>, clefsKeys: List<RotatedBox>, barLines: List<RotatedBox>,
): List<Staff> {
    val clefs = findStaffAnchors(fragments, clefsKeys, areClefs = true)
    val otherClefs = predictOtherAnchorsFromClefs(clefs, staffImage)
    val anchors = filterUnusualAnchors(
        clefs + findStaffAnchors(fragments, otherClefs, areClefs = true) + findStaffAnchors(fragments, barLines, areClefs = false),
    )
    val unique = removeDuplicateStaffs(findRawStaffs(anchors, fragments))
    val ink = Mat()
    Core.bitwise_or(staffImage, symbols, ink)
    val raw = mergeStaffsInSameRow(unique, ink)
    ink.release()
    val all = raw + findStaffsWithoutClef(raw, clefs, fragments, staffImage)
    val staffs = filterEdgeOfVision(all.mapNotNull(::resampleStaff), staffImage.rows(), staffImage.cols())
    return filterNeighborPage(staffs).sortedBy { it.minY }
}

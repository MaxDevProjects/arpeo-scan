// Port en Kotlin de homr/staff_relations.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

// Port de homr/staff_relations.py : de petits réseaux regardent la marge gauche (accolades, crochets) pour savoir
// quelles portées vont ensemble, et si deux morceaux alignés sont la même portée.

private const val SEPARATE = 0
private const val GRAND_STAFF = 2
private const val SAME_STAFF = 1
private const val CERTAIN = 0.9

private const val PIXELS_PER_UNIT = 4
private const val MARGIN_UNITS = 10
private const val START_UNITS = 14
private const val STAFF_ROWS = 16
private const val OUTER_ROWS = 12
private const val GAP_ROWS = 40
private const val CHANNELS = 5
private const val CROP_HEIGHT = 2 * (OUTER_ROWS + STAFF_ROWS) + GAP_ROWS
private const val CROP_WIDTH = (MARGIN_UNITS + START_UNITS) * PIXELS_PER_UNIT

private const val END_UNITS = 16
private const val END_WIDTH = END_UNITS * PIXELS_PER_UNIT
private const val GAP_WIDTH = 64
private const val PIECE_WIDTH = 2 * END_WIDTH + GAP_WIDTH
private const val PIECE_HEIGHT = 2 * OUTER_ROWS + STAFF_ROWS

internal class StaffRelations(models: ModelSource, threads: Int) : AutoCloseable {
    private val relations = SmallModel(models, Models.STAFF_RELATIONS, threads)
    private val pieces = SmallModel(models, Models.STAFF_PIECES, threads)

    fun group(predictions: Predictions, detected: List<Staff>): List<MultiStaff> {
        val staffs = joinPieces(predictions, detected)
        val pairs = verticalPairs(staffs)
        val probabilities = if (pairs.isEmpty()) {
            emptyList()
        } else {
            ScaledPage(predictions, staffs.map { it.averageUnitSize }.median()).use { page ->
                val crops = FloatArray(pairs.size * CHANNELS * CROP_HEIGHT * CROP_WIDTH)
                pairs.forEachIndexed { k, (i, j) -> page.pairCrop(staffs[i], staffs[j], crops, k) }
                val logits = relations.run(
                    "crop" to floatTensor(crops, pairs.size.toLong(), CHANNELS.toLong(), CROP_HEIGHT.toLong(), CROP_WIDTH.toLong()),
                )[0]
                pairs.indices.map { softmax(logits.copyOfRange(3 * it, 3 * it + 3)) }
            }
        }
        return groupStaffs(staffs, pairs, probabilities)
    }

    private fun joinPieces(predictions: Predictions, staffs: List<Staff>): List<Staff> {
        val pairs = staffs.indices.mapNotNull { i ->
            staffs.indices.filter { it != i && isSameRow(staffs[i], staffs[it]) }.minByOrNull { staffs[it].minX }?.let { i to it }
        }
        if (pairs.isEmpty()) return staffs
        val crops = FloatArray(pairs.size * CHANNELS * PIECE_HEIGHT * PIECE_WIDTH)
        val features = FloatArray(pairs.size * 5)
        ScaledPage(predictions, staffs.map { it.averageUnitSize }.median()).use { page ->
            pairs.forEachIndexed { k, (i, j) ->
                page.pieceCrop(staffs[i], staffs[j], crops, k)
                pieceFeatures(staffs[i], staffs[j]).copyInto(features, 5 * k)
            }
        }
        val logits = pieces.run(
            "crop" to floatTensor(crops, pairs.size.toLong(), CHANNELS.toLong(), PIECE_HEIGHT.toLong(), PIECE_WIDTH.toLong()),
            "features" to floatTensor(features, pairs.size.toLong(), 5),
        )[0]
        val rightOf = pairs.filterIndexed { k, _ -> softmax(logits.copyOfRange(2 * k, 2 * k + 2))[SAME_STAFF] > 0.5 }.toMap()
        val used = HashSet<Int>()
        val result = mutableListOf<Staff>()
        for (i in staffs.indices.sortedBy { staffs[it].minX }) {
            if (!used.add(i)) continue
            var staff = staffs[i]
            var j = rightOf[i]
            while (j != null && used.add(j)) {
                val left = staff
                val right = staffs[j]
                staff = Staff(left.grid + right.grid.filter { it.x > left.maxX }).also {
                    it.barLines += left.barLines
                    it.barLines += right.barLines
                }
                j = rightOf[j]
            }
            result += staff
        }
        return result.sortedBy { it.minY }
    }

    override fun close() {
        relations.close()
        pieces.close()
    }
}

/** L'image et la segmentation, réduites à 4 pixels par interligne. */
private class ScaledPage(predictions: Predictions, unitSize: Double) : AutoCloseable {
    private val scale = min(1.0, PIXELS_PER_UNIT / unitSize)
    private val layers: List<Mat>

    init {
        val page = predictions.page
        val size = Size(max(1, pyRound(page.cols() * scale)).toDouble(), max(1, pyRound(page.rows() * scale)).toDouble())
        val inverted = Mat()
        Core.bitwise_not(page, inverted)
        layers = listOf(inverted, predictions.staff, predictions.symbols, predictions.stemsRest, predictions.clefsKeys)
            .mapIndexed { i, layer ->
                val full = if (i == 0) layer else Mat().also { Core.multiply(layer, Scalar(255.0), it) }
                val small = Mat()
                Imgproc.resize(full, small, size, 0.0, 0.0, Imgproc.INTER_AREA)
                full.release()
                Mat().also {
                    small.convertTo(it, CvType.CV_32F, 1 / 255.0)
                    small.release()
                }
            }
    }

    private fun remap(xs: DoubleArray, rows: Array<DoubleArray>, out: FloatArray, index: Int) {
        val h = rows.size
        val w = xs.size
        val mapX = Mat(h, w, CvType.CV_32F)
        val mapY = Mat(h, w, CvType.CV_32F)
        val scaledX = FloatArray(w) { (xs[it] * scale).toFloat() }
        for (y in 0 until h) {
            mapX.put(y, 0, scaledX)
            mapY.put(y, 0, FloatArray(w) { (rows[y][it] * scale).toFloat() })
        }
        val crop = Mat()
        val buffer = FloatArray(h * w)
        layers.forEachIndexed { c, layer ->
            Imgproc.remap(layer, crop, mapX, mapY, Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(0.0))
            crop.get(0, 0, buffer)
            buffer.copyInto(out, (index * CHANNELS + c) * h * w)
        }
        listOf(mapX, mapY, crop).forEach { it.release() }
    }

    /** Hauteur de chaque ligne du découpage, interpolée entre des repères. */
    private fun interpolateRows(sizes: List<Int>, anchors: List<DoubleArray>): Array<DoubleArray> {
        val width = anchors[0].size
        return sizes.flatMapIndexed { i, count ->
            List(count) { row ->
                val share = row.toDouble() / count
                DoubleArray(width) { anchors[i][it] + share * (anchors[i + 1][it] - anchors[i][it]) }
            }
        }.toTypedArray()
    }

    private fun DoubleArray.shifted(by: Double) = DoubleArray(size) { this[it] + by }

    /** Marge gauche et début de deux portées superposées. */
    fun pairCrop(upper: Staff, lower: Staff, out: FloatArray, index: Int) {
        val unit = (upper.averageUnitSize + lower.averageUnitSize) / 2
        val left = min(upper.minX, lower.minX)
        val x = DoubleArray(CROP_WIDTH) { left + (it.toDouble() / PIXELS_PER_UNIT - MARGIN_UNITS) * unit }
        val upperTop = upper.lineAt(0, x)
        val lowerBottom = lower.lineAt(-1, x)
        val rows = interpolateRows(
            listOf(OUTER_ROWS, STAFF_ROWS, GAP_ROWS, STAFF_ROWS, OUTER_ROWS),
            listOf(
                upperTop.shifted(-3 * unit), upperTop, upper.lineAt(-1, x),
                lower.lineAt(0, x), lowerBottom, lowerBottom.shifted(3 * unit),
            ),
        )
        remap(x, rows, out, index)
    }

    /** Fin de la portée de gauche, trou, et début de celle de droite. */
    fun pieceCrop(left: Staff, right: Staff, out: FloatArray, index: Int) {
        val unit = (left.averageUnitSize + right.averageUnitSize) / 2
        val x = DoubleArray(PIECE_WIDTH)
        val blend = DoubleArray(PIECE_WIDTH)
        for (i in 0 until END_WIDTH) {
            val share = i.toDouble() / END_WIDTH
            x[i] = left.maxX + (share - 1) * END_UNITS * unit
            x[END_WIDTH + GAP_WIDTH + i] = right.minX + share * END_UNITS * unit
            blend[END_WIDTH + GAP_WIDTH + i] = 1.0
        }
        for (i in 0 until GAP_WIDTH) {
            blend[END_WIDTH + i] = i.toDouble() / (GAP_WIDTH - 1)
            x[END_WIDTH + i] = left.maxX + blend[END_WIDTH + i] * (right.minX - left.maxX)
        }
        fun mix(line: Int): DoubleArray {
            val a = left.lineAt(line, x)
            val b = right.lineAt(line, x)
            return DoubleArray(PIECE_WIDTH) { (1 - blend[it]) * a[it] + blend[it] * b[it] }
        }
        val tops = mix(0)
        val bottoms = mix(-1)
        val rows = interpolateRows(
            listOf(OUTER_ROWS, STAFF_ROWS, OUTER_ROWS),
            listOf(tops.shifted(-3 * unit), tops, bottoms, bottoms.shifted(3 * unit)),
        )
        remap(x, rows, out, index)
    }

    override fun close() = layers.forEach { it.release() }
}

private fun verticalPairs(staffs: List<Staff>): List<Pair<Int, Int>> {
    val order = staffs.indices.sortedBy { staffs[it].minY }
    return order.mapIndexedNotNull { position, i ->
        order.drop(position + 1)
            .filter { overlapsHorizontally(staffs[i], staffs[it]) && staffs[it].minY > staffs[i].minY }
            .minByOrNull { staffs[it].minY }
            ?.let { i to it }
    }
}

/** Ordonnée de la ligne du milieu, prolongée selon la pente des 20 derniers interlignes. */
private fun centerAt(staff: Staff, x: Double): Double {
    val xs = DoubleArray(staff.grid.size) { staff.grid[it].x }
    val ys = DoubleArray(staff.grid.size) { i -> staff.grid[i].y.let { (it.first() + it.last()) / 2 } }
    if ((x >= xs.first() && x <= xs.last()) || xs.size < 2) return interp(x, xs, ys)
    val reach = 20 * staff.averageUnitSize
    val after = x > xs.last()
    var near = xs.indices.filter { if (after) xs[it] >= xs.last() - reach else xs[it] <= xs.first() + reach }
    if (near.size < 2) near = if (after) listOf(xs.size - 2, xs.size - 1) else listOf(0, 1)
    val meanX = near.map { xs[it] }.mean()
    val meanY = near.map { ys[it] }.mean()
    val slope = near.sumOf { (xs[it] - meanX) * (ys[it] - meanY) } / near.sumOf { (xs[it] - meanX) * (xs[it] - meanX) }
    return meanY + slope * (x - meanX)
}

private fun verticalOffset(left: Staff, right: Staff): Double {
    val middle = (left.maxX + right.minX) / 2
    return centerAt(right, middle) - centerAt(left, middle)
}

private fun isSameRow(left: Staff, right: Staff): Boolean {
    if (right.minX <= left.minX || right.maxX <= left.maxX) return false
    return abs(verticalOffset(left, right)) < 4 * (left.averageUnitSize + right.averageUnitSize) / 2
}

private fun pieceFeatures(left: Staff, right: Staff): FloatArray {
    val unit = (left.averageUnitSize + right.averageUnitSize) / 2
    return floatArrayOf(
        (verticalOffset(left, right) / unit).toFloat(),
        ((right.minX - left.maxX) / unit / 10).toFloat(),
        ln(left.averageUnitSize / right.averageUnitSize).toFloat(),
        ((left.maxX - left.minX) / unit / 100).toFloat(),
        ((right.maxX - right.minX) / unit / 100).toFloat(),
    )
}

private fun mergeGrandStaff(upper: Staff, lower: Staff): Staff {
    val common = upper.grid.map { pyRound(it.x) }.toSet() intersect lower.grid.map { pyRound(it.x) }.toSet()
    if (common.size >= 2) return upper.merge(lower)
    // Aucune abscisse commune : on rééchantillonne la portée du bas sur la grille de celle du haut
    val points = upper.grid.filter { it.x >= lower.minX && it.x <= lower.maxX }
    if (points.isEmpty()) return upper
    val x = DoubleArray(points.size) { points[it].x }
    val lines = List(lower.grid[0].y.size) { lower.lineAt(it, x) }
    val resampled = Staff(points.mapIndexed { k, p -> StaffPoint(p.x, DoubleArray(lines.size) { lines[it][k] }, p.angle) })
    resampled.barLines += lower.barLines
    val cut = Staff(points)
    cut.barLines += upper.barLines
    return cut.merge(resampled)
}

private fun groupStaffs(staffs: List<Staff>, pairs: List<Pair<Int, Int>>, probabilities: List<FloatArray>): List<MultiStaff> {
    val systemOf = IntArray(staffs.size) { it }
    fun find(start: Int): Int {
        var i = start
        while (systemOf[i] != i) i = systemOf[i]
        return i
    }
    pairs.zip(probabilities).forEach { (pair, p) -> if (p[SEPARATE] < 0.5) systemOf[find(pair.second)] = find(pair.first) }

    val used = HashSet<Int>()
    val grandStaffs = HashMap<Int, Int>()
    pairs.indices
        .filter { probabilities[it].let { p -> p[GRAND_STAFF] == p.max() && p[SEPARATE] < 0.5 } }
        .sortedBy { -probabilities[it][GRAND_STAFF] }
        .forEach { k ->
            val (upper, lower) = pairs[k]
            if (upper !in used && lower !in used) {
                used += upper
                used += lower
                grandStaffs[upper] = lower
            }
        }
    val lowerStaffs = grandStaffs.values.toSet()
    val systems = LinkedHashMap<Int, MutableList<Staff>>()
    staffs.forEachIndexed { i, staff ->
        if (i in lowerStaffs) return@forEachIndexed
        val merged = grandStaffs[i]?.let { mergeGrandStaff(staff, staffs[it]) } ?: staff
        systems.getOrPut(find(i)) { mutableListOf() } += merged
    }
    val uncertain = pairs.zip(probabilities)
        .filter { (pair, p) -> find(pair.first) == find(pair.second) && p[SEPARATE] > 1 - CERTAIN }
        .map { (pair, _) -> find(pair.first) }.toSet()
    return systems.map { (root, system) -> MultiStaff(system, certain = system.size > 1 && root !in uncertain) }
        .sortedBy { it.staffs[0].minY }
}

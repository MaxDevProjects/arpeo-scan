// Port en Kotlin de homr/number_recognition.py (https://github.com/liebharc/homr, commit 36cd065)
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
import kotlin.math.max

// Port de homr/number_recognition.py : chiffres des indications de mesure et des silences de plusieurs mesures,
// que le transformer ne sait pas lire.

private const val PX = 8
private const val ABOVE = 5
private const val CROP_W = 2 * 3 * PX
private const val CROP_H = (ABOVE + 4 + 1) * PX
private const val DIGIT_CLASSES = 11
private const val MIN_PROBABILITY = 0.6
private val DENOMINATORS = listOf(0, 1, 2, 4, 8, 16, 32)
private val READABLE_DENOMINATORS = setOf(2, 4, 8, 16)
private val BARLINES =
    setOf("barline", "doublebarline", "bolddoublebarline", "repeatStart", "repeatEnd", "repeatEndStart")

private class Lines(val top: Double, val unit: Double)

private class Reading(
    val numerator: Int?, val denominator: Int, val count: Int?, val timeProbability: Double, val countProbability: Double,
)

private typealias Interval = Pair<Double, Double>

internal class NumberReader(models: ModelSource, threads: Int) : AutoCloseable {
    private val model = SmallModel(models, Models.NUMBERS, threads)

    /** Complète les symboles : `timeSignature/4` devient `timeSignature3/4`, un silence numéroté `rest_14m`. */
    fun read(image: Mat, symbols: List<EncodedSymbol>, staff: Staff): List<EncodedSymbol> {
        val lines = staffLines(staff, image.rows())
        readTimeSignatures(image, symbols, lines)
        return if (staff.isGrandStaff) symbols else readRests(image, symbols, staff, lines)
    }

    private fun readTimeSignatures(image: Mat, symbols: List<EncodedSymbol>, lines: Lines) {
        val times = symbols.filter { it.rhythm.startsWith("timeSignature/") && it.coordinates != null }
        predict(image, times.map { it.coordinates!!.x }, lines).forEachIndexed { i, reading ->
            if (reading.numerator != null && reading.denominator in READABLE_DENOMINATORS &&
                reading.timeProbability >= MIN_PROBABILITY
            ) {
                times[i].rhythm = "timeSignature${reading.numerator}/${reading.denominator}"
            }
        }
    }

    private fun readRests(image: Mat, symbols: List<EncodedSymbol>, staff: Staff, lines: Lines): List<EncodedSymbol> {
        val measures = measuresOf(symbols)
        var intervals = measureIntervals(staff.barLines.map { it.x }.sorted(), lines, staffExtent(image, lines))
        val firstSign = symbols.firstOrNull { it.takesTime || it.rhythm in BARLINES }
        if (firstSign != null && !firstSign.takesTime) intervals = intervals.drop(1)
        val matches = intervals.size == measures.size
        val lengths = measures.filter { m -> m.count { it.takesTime } > 1 }
            .map { m -> m.filter { it.takesTime }.map { it.duration().fraction }.sumFractions() }.sorted()
        val typical = lengths.getOrNull(lengths.size / 2)

        class Rest(val symbol: EncodedSymbol, val others: List<EncodedSymbol>, val bounds: Interval?)
        val rests = measures.mapIndexedNotNull { i, measure ->
            val rest = fullMeasureRest(measure, typical) ?: return@mapIndexedNotNull null
            val x = rest.coordinates?.x
            val bounds = when {
                matches -> intervals[i]
                x == null -> null
                else -> intervals.firstOrNull { x >= it.first && x <= it.second }
            }
            val others = measure.filter { it !== rest && (it.rhythm.startsWith("rest") || it.rhythm.startsWith("chord")) }
            Rest(rest, others, bounds?.let { contentStart(measure, it.first, lines) to it.second })
        }
        // Si deux silences visent la même mesure, aucun des deux n'est fiable
        val readable = rests.filter { r -> r.bounds != null && (matches || rests.count { it.bounds == r.bounds } == 1) }
        val readings = predict(image, readable.map { (it.bounds!!.first + it.bounds.second) / 2 }, lines)
        val numbers = readable.indices.filter { readings[it].countProbability >= MIN_PROBABILITY }
            .associate { readable[it].symbol to readings[it].count }
        val dropped = HashSet<EncodedSymbol>()
        for (rest in rests) {
            val symbol = rest.symbol
            val number = numbers[symbol]?.takeIf { it >= 1 } ?: if (symbol.isMultiRest) 1 else continue
            dropped += rest.others
            if (number == 1) {
                symbol.rhythm = "measureRest"
                symbol.pitch = NONOTE
                symbol.lift = NONOTE
                symbol.articulation = NONOTE
                symbol.slur = NONOTE
            } else {
                symbol.rhythm = "rest_${number}m"
            }
        }
        return symbols.filter { it !in dropped }
    }

    private fun predict(image: Mat, centers: List<Double>, lines: Lines): List<Reading> {
        if (centers.isEmpty()) return emptyList()
        val batch = FloatArray(centers.size * CROP_W * CROP_H)
        val scale = PX / lines.unit
        val matrix = Mat(2, 3, CvType.CV_64F)
        val crop = Mat()
        val pixels = ByteArray(CROP_W * CROP_H)
        centers.forEachIndexed { i, x ->
            val values = listOf(scale, 0.0, CROP_W / 2.0 - x * scale, 0.0, scale, ABOVE * PX - lines.top * scale)
            matrix.put(0, 0, *values.map { it.toFloat().toDouble() }.toDoubleArray())
            Imgproc.warpAffine(
                image, crop, matrix, Size(CROP_W.toDouble(), CROP_H.toDouble()),
                Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(255.0),
            )
            crop.get(0, 0, pixels)
            for (k in pixels.indices) batch[i * pixels.size + k] = (pixels[k].toInt() and 255) / 255f
        }
        matrix.release()
        crop.release()
        val (numerators, denominators, counts) =
            model.run("crops" to floatTensor(batch, centers.size.toLong(), 1, CROP_H.toLong(), CROP_W.toLong()))
        return centers.indices.map { i ->
            val (numerator, pNumerator) = decodeDigits(numerators, i, 2)
            val size = DENOMINATORS.size
            val pDenominators = softmax(denominators.copyOfRange(i * size, (i + 1) * size))
            val (count, pCount) = decodeDigits(counts, i, 3)
            Reading(numerator, DENOMINATORS[argmax(pDenominators)], count, pNumerator * pDenominators.max(), pCount)
        }
    }

    override fun close() = model.close()
}

private val EncodedSymbol.takesTime get() = isTimed && 'G' !in rhythm
private val EncodedSymbol.isMultiRest get() = rhythm.startsWith("rest_") && rhythm.endsWith("m")

/** Chiffres alignés à droite ; la classe 0 est une case vide. */
private fun decodeDigits(logits: FloatArray, index: Int, slots: Int): Pair<Int?, Double> {
    var probability = 1.0
    val classes = (0 until slots).map { slot ->
        val from = (index * slots + slot) * DIGIT_CLASSES
        val p = softmax(logits.copyOfRange(from, from + DIGIT_CLASSES))
        probability *= p.max()
        argmax(p)
    }
    val digits = classes.dropWhile { it == 0 }
    if (digits.isEmpty() || 0 in digits || digits[0] == 1) return null to probability
    return digits.joinToString("") { (it - 1).toString() }.toInt() to probability
}

/** Les cinq lignes les plus proches du milieu de l'image. */
private fun staffLines(staff: Staff, height: Int): Lines {
    val length = staff.grid.groupingBy { it.y.size }.eachCount().maxBy { it.value }.key
    val points = staff.grid.filter { it.y.size == length }
    val ys = List(length) { line -> points.map { it.y[line] }.median() }
    val group = ys.chunked(LINES).minBy { abs(it.mean() - height / 2.0) }
    return Lines(group[0], group.zipWithNext { a, b -> b - a }.median())
}

private fun measuresOf(symbols: List<EncodedSymbol>): List<List<EncodedSymbol>> {
    val measures = mutableListOf(mutableListOf<EncodedSymbol>())
    for (symbol in symbols) {
        if (symbol.rhythm !in BARLINES) {
            measures.last() += symbol
        } else if (measures.last().any { it.takesTime }) {
            measures += mutableListOf<EncodedSymbol>()
        }
    }
    return measures.filter { m -> m.any { it.takesTime } }
}

/** Première et dernière abscisses où la plupart des lignes de la portée ont de l'encre. */
private fun staffExtent(image: Mat, lines: Lines): Interval {
    val binary = Mat()
    Imgproc.threshold(image, binary, 0.0, 1.0, Imgproc.THRESH_BINARY_INV + Imgproc.THRESH_OTSU)
    val counts = IntArray(image.cols())
    val row = ByteArray(image.cols())
    for (i in 0 until LINES) {
        binary.get(pyRound(lines.top + i * lines.unit).coerceIn(0, image.rows() - 1), 0, row)
        for (x in row.indices) counts[x] += row[x]
    }
    binary.release()
    val hasLines = Mat(1, image.cols(), CvType.CV_8U)
    hasLines.put(0, 0, ByteArray(counts.size) { if (counts[it] >= 3) 1 else 0 })
    Imgproc.morphologyEx(hasLines, hasLines, Imgproc.MORPH_CLOSE, Mat.ones(1, max(1, pyRound(lines.unit)), CvType.CV_8U))
    hasLines.get(0, 0, row)
    hasLines.release()
    val first = row.indexOfFirst { it.toInt() != 0 }
    return if (first < 0) 0.0 to image.cols().toDouble() else first.toDouble() to row.indexOfLast { it.toInt() != 0 }.toDouble()
}

private fun measureIntervals(barLines: List<Double>, lines: Lines, extent: Interval): List<Interval> {
    val (start, end) = extent
    val bounds = barLines.filter { it > start + 4 * lines.unit && it < end - 2 * lines.unit }
    return (listOf(start) + bounds + end).zipWithNext().filter { (a, b) -> b - a > 2 * lines.unit }
}

/** Le silence qui remplit la mesure, si elle ne contient que des silences. */
private fun fullMeasureRest(measure: List<EncodedSymbol>, typical: Fraction?): EncodedSymbol? {
    val timed = measure.filter { it.takesTime }
    if (timed.isEmpty() || timed.any { !it.rhythm.startsWith("rest") }) return null
    timed.firstOrNull { it.isMultiRest }?.let { return it }
    val longest = timed.maxBy { it.duration().fraction }
    val duration = longest.duration().fraction
    return longest.takeIf { duration >= Fraction.of(1, 2) || (typical != null && duration >= typical) }
}

private fun contentStart(measure: List<EncodedSymbol>, start: Double, lines: Lines): Double = measure
    .filter { s -> listOf("clef", "keySignature", "timeSignature").any { s.rhythm.startsWith(it) } }
    .mapNotNull { it.coordinates?.x }.filter { it > start }.maxOrNull()?.let { it + 1.5 * lines.unit } ?: start

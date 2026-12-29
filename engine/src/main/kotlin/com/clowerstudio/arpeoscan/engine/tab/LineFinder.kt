package com.clowerstudio.arpeoscan.engine.tab

import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.tan

/** Des lignes parallèles sur la page. Entre [left] et [right], la ligne i est à `top(x) + i * spacing(x)`. */
internal class RuledLines(val count: Int, private val xs: DoubleArray, private val tops: DoubleArray, private val spacings: DoubleArray, val left: Double, val right: Double) {

    val spacing = spacings.average()
    val middle = (left + right) / 2

    fun top(x: Double) = interpolate(tops, x)
    fun spacing(x: Double) = interpolate(spacings, x)
    fun bottom(x: Double) = top(x) + (count - 1) * spacing(x)

    /** Les mêmes lignes sur une image [factor] fois plus grande. */
    fun scaled(factor: Double) = RuledLines(count, scale(xs, factor), scale(tops, factor), scale(spacings, factor), left * factor, right * factor)

    private fun scale(values: DoubleArray, factor: Double) = DoubleArray(values.size) { values[it] * factor }

    /** Vrai si les deux groupes sont au même endroit de la page. */
    fun overlaps(other: RuledLines): Boolean {
        val x = (max(left, other.left) + min(right, other.right)) / 2
        return min(right, other.right) > max(left, other.left) && top(x) < other.bottom(x) && other.top(x) < bottom(x)
    }

    private fun interpolate(values: DoubleArray, x: Double): Double {
        if (xs.size == 1) return values[0]
        val i = (xs.indexOfLast { it <= x }).coerceIn(0, xs.size - 2)
        // Au-delà des bords mesurés, la ligne continue tout droit
        return values[i] + (values[i + 1] - values[i]) * (x - xs[i]) / (xs[i + 1] - xs[i])
    }
}

/**
 * Cherche sur une page en niveaux de gris des groupes de lignes à égale distance, sans autre ligne au-dessus ni en
 * dessous. La page est coupée en bandes verticales étroites où une ligne un peu courbe ou penchée reste presque droite,
 * puis les peignes trouvés dans chaque bande sont enchaînés de proche en proche.
 */
internal class LineFinder(gray: Mat) {
    private class Comb(val strip: Int, var top: Double, var spacing: Double, val score: Float) {
        var isUsed = false
    }

    private val h = gray.rows()
    private val w = gray.cols()

    /** Tout ce qui est noir, puis les seuls traits horizontaux. */
    private val ink = ByteArray(h * w)
    private val pixels = ByteArray(h * w)

    init {
        val image = Mat()
        // Lisser en largeur efface le grain d'une photo, mais pas les lignes, même pâles
        Imgproc.blur(gray, image, Size(9.0, 1.0))
        Imgproc.adaptiveThreshold(image, image, 1.0, Imgproc.ADAPTIVE_THRESH_MEAN_C, Imgproc.THRESH_BINARY_INV, 41, 5.0)
        image.get(0, 0, ink)
        keepLines(image)
        image.get(0, 0, pixels)
        image.release()
    }

    private val slope = tan(Math.toRadians(findTilt()))
    private val profiles = profiles(slope)

    /** Les groupes de [lines] lignes : six pour une tablature, cinq pour une portée. */
    fun find(lines: Int): List<RuledLines> {
        val combs = profiles.mapIndexed { k, profile -> combs(lines, k, profile) }
        val found = ArrayList<RuledLines>()
        for (chain in chains(lines, combs, slope * STRIP).sortedByDescending { chain -> chain.sumOf { it.score.toDouble() } }) {
            val staff = fit(lines, extended(lines, chain)) ?: continue
            if (isRuled(staff) && found.none(staff::overlaps)) found += staff
        }
        return found.sortedBy { it.top(it.middle) }
    }

    /** La part des espaces entre les lignes de [staff] où passe encore une autre ligne : une tablature n'y a que des chiffres. */
    fun ruledBetween(staff: RuledLines): Double {
        val seen = profiles.indices.map { it to it * STRIP + STRIP / 2.0 }.filter { (_, x) -> x in staff.left..staff.right }.flatMap { (strip, x) ->
            (0 until staff.count - 1).map { line ->
                val y = staff.top(x) + line * staff.spacing(x)
                ((y + 0.15 * staff.spacing).roundToInt()..(y + 0.85 * staff.spacing).roundToInt()).any { profiles[strip].getOrElse(it) { 0f } > 0.7f }
            }
        }
        return if (seen.isEmpty()) 0.0 else seen.count { it }.toDouble() / seen.size
    }

    /** Ne garde que les traits horizontaux et fins de la page, tirets compris. */
    private fun keepLines(ink: Mat) {
        fun kernel(width: Double, height: Double) = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(width, height))
        // Un chiffre lissé est assez large pour passer pour un bout de ligne, mais il est haut
        val thick = Mat()
        Imgproc.morphologyEx(ink, thick, Imgproc.MORPH_OPEN, kernel(1.0, THICK))
        Core.subtract(ink, thick, ink)
        thick.release()
        Imgproc.morphologyEx(ink, ink, Imgproc.MORPH_CLOSE, kernel(11.0, 1.0))
        Imgproc.morphologyEx(ink, ink, Imgproc.MORPH_OPEN, kernel(17.0, 1.0))
    }

    /** L'inclinaison de la page en degrés : celle qui aligne le mieux les traits d'une bande à l'autre. */
    private fun findTilt(): Double {
        val profiles = profiles(0.0)
        fun sharpness(degrees: Double): Double {
            val step = tan(Math.toRadians(degrees)) * STRIP
            val sum = FloatArray(h)
            for ((k, profile) in profiles.withIndex()) {
                val shift = ((k - profiles.size / 2) * step).roundToInt()
                for (y in max(0, -shift) until min(h, h - shift)) sum[y] += profile[y + shift]
            }
            return sum.sumOf { (it * it).toDouble() }
        }
        return (-12..12).map { it * 0.5 }.maxBy { sharpness(it) - 1e-9 * abs(it) }
    }

    /** Pour chaque bande, la part de sa largeur couverte par un trait à chaque hauteur. */
    private fun profiles(slope: Double): List<FloatArray> = List(max(1, w / STRIP)) { k ->
        val counts = FloatArray(h)
        for (i in 0 until min(STRIP, w)) {
            val x = k * STRIP + i
            val shift = ((i - STRIP / 2) * slope).roundToInt()
            for (y in max(0, -shift) until min(h, h - shift)) counts[y] += pixels[(y + shift) * w + x]
        }
        for (y in counts.indices) counts[y] /= STRIP
        counts
    }

    private fun combs(lines: Int, strip: Int, profile: FloatArray): List<Comb> {
        // Une ligne peut être décalée d'un point sans perdre son peigne
        val wide = FloatArray(h) { y -> max(profile[y], max(profile[max(0, y - 1)], profile[min(h - 1, y + 1)])) }
        val scores = FloatArray(h)
        val best = DoubleArray(h)
        var spacing = MIN_SPACING
        while (spacing <= MAX_SPACING) {
            val offsets = IntArray(lines + 2) { ((it - 1) * spacing).roundToInt() }
            for (y in 0 until h - offsets[lines]) {
                if (wide[y] < 0.2f) continue
                var sum = 0f
                for (i in 1..lines) sum += wide[y + offsets[i]]
                if (y + offsets[0] >= 0) sum -= wide[y + offsets[0]]
                if (y + offsets[lines + 1] < h) sum -= wide[y + offsets[lines + 1]]
                if (sum > scores[y]) {
                    scores[y] = sum
                    best[y] = spacing
                }
            }
            spacing *= 1.015
        }
        val found = ArrayList<Comb>()
        for (y in scores.indices.sortedByDescending { scores[it] }) {
            if (scores[y] < 0.45f * lines) break
            if (found.none { abs(it.top - y) < 0.45 * it.spacing }) found += Comb(strip, y.toDouble(), best[y], scores[y])
        }
        return found
    }

    private fun chains(lines: Int, combs: List<List<Comb>>, rise: Double): List<List<Comb>> {
        val chains = ArrayList<List<Comb>>()
        for (seed in combs.flatten().sortedByDescending { it.score }) {
            if (seed.isUsed) continue
            val chain = ArrayDeque(listOf(seed))
            seed.isUsed = true
            for (direction in intArrayOf(-1, 1)) {
                while (true) {
                    val end = if (direction < 0) chain.first() else chain.last()
                    val next = (1..MAX_GAP).firstNotNullOfOrNull { gap ->
                        combs.getOrNull(end.strip + direction * gap)?.filter {
                            !it.isUsed && abs(it.top - end.top - direction * gap * rise) < (0.2 + 0.08 * gap) * end.spacing && abs(it.spacing / end.spacing - 1) < 0.07
                        }?.maxByOrNull { it.score }
                    } ?: break
                    next.isUsed = true
                    if (direction < 0) chain.addFirst(next) else chain.addLast(next)
                }
            }
            // Ce qui traverse la tablature trouvée n'en est pas une autre
            for (link in chain) for (other in combs[link.strip]) if (other.top + (lines - 1) * other.spacing > link.top && other.top < link.top + (lines - 1) * link.spacing) other.isUsed = true
            if (chain.size >= MIN_STRIPS) chains += chain
        }
        return chains
    }

    /** Là où des chiffres serrés cachent une ligne ou deux, le peigne n'est plus trouvé : on continue avec les autres lignes. */
    private fun extended(lines: Int, chain: List<Comb>): List<Comb> {
        val result = ArrayDeque(chain)
        for (direction in intArrayOf(-1, 1)) {
            while (true) {
                val end = if (direction < 0) result.first() else result.last()
                val strip = end.strip + direction
                val profile = profiles.getOrNull(strip) ?: break
                val comb = Comb(strip, end.top + direction * slope * STRIP, end.spacing, 0f)
                val seen = (0 until lines).count { line -> (comb.top + line * comb.spacing).roundToInt().let { y -> (y - 1..y + 1).any { profile.getOrElse(it) { 0f } > 0.5f } } }
                if (seen < lines - 2) break
                refine(lines, comb, profile)
                if (abs(comb.spacing / end.spacing - 1) > 0.05) break
                if (direction < 0) result.addFirst(comb) else result.addLast(comb)
            }
        }
        return result
    }

    private fun fit(lines: Int, chain: List<Comb>): RuledLines? {
        fun strength(comb: Comb, line: Int): Float {
            val y = (comb.top + line * comb.spacing).roundToInt()
            return (y - 1..y + 1).maxOf { profiles[comb.strip].getOrElse(it) { 0f } }
        }
        // Dans une portée de cinq lignes, la sixième manquerait partout
        val strengths = (0 until lines).map { line -> chain.map { strength(it, line) }.average() }
        val outside = max(chain.map { strength(it, -1) }.average(), chain.map { strength(it, lines) }.average())
        if (strengths.min() < 0.2 || strengths.min() < 0.3 * strengths.average() || outside > 0.6 * strengths.average()) return null

        for (comb in chain) refine(lines, comb, profiles[comb.strip])
        val xs = DoubleArray(chain.size) { chain[it].strip * STRIP + STRIP / 2.0 }
        val tops = smooth(xs, DoubleArray(chain.size) { chain[it].top })
        val spacings = smooth(xs, DoubleArray(chain.size) { chain[it].spacing })
        val staff = RuledLines(lines, xs, tops, spacings, xs.first(), xs.last())
        // Les bords exacts : là où presque toutes les lignes commencent et finissent
        fun hasLines(x: Int): Boolean = (0 until lines).count { line ->
            val y = (staff.top(x.toDouble()) + line * staff.spacing(x.toDouble())).roundToInt()
            (y - 2..y + 2).any { it in 0 until h && pixels[it * w + x].toInt() != 0 }
        } >= lines - 2
        fun edge(from: Double, direction: Int): Double {
            var x = from.toInt()
            var last = x
            while (x in 0 until w && abs(x - last) <= staff.spacing * 1.2) {
                if (hasLines(x)) last = x
                x += direction
            }
            return last.toDouble()
        }
        return RuledLines(lines, xs, tops, spacings, edge(xs.first(), -1), edge(xs.last(), 1))
    }

    /**
     * Vrai si les lignes sont de vraies lignes, fines, qu'on aperçoit entre les chiffres. Une rangée de doigtés ou de
     * ligatures au-dessus d'une portée ordinaire peut passer pour une ligne de plus, mais elle est épaisse.
     */
    private fun isRuled(staff: RuledLines): Boolean {
        val thickest = max(4, (0.3 * staff.spacing).roundToInt())
        val reach = max(1, (0.1 * staff.spacing).roundToInt())
        val window = max(4, staff.spacing.roundToInt())
        val shares = (0 until staff.count).map { line ->
            var windows = 0
            var covered = 0
            var seen = 0
            for (x in max(0, staff.left.toInt())..min(w - 1, staff.right.toInt())) {
                val y = (staff.top(x.toDouble()) + line * staff.spacing(x.toDouble())).roundToInt()
                if (isThinAt(x, y, reach, thickest)) seen++
                if (x % window == window - 1) {
                    windows++
                    // Un chiffre cache la ligne, mais elle reparaît juste après
                    if (seen >= 0.2 * window) covered++
                    seen = 0
                }
            }
            covered.toDouble() / max(1, windows)
        }
        // Sur les pages d'essai, presque tous les vrais groupes sont au-dessus de 0,85, et les faux sous 0,65
        val evenness = shares.min() / shares.sorted()[staff.count / 2].coerceAtLeast(0.15)
        // Entre les deux, on regarde le début de la ligne : la clé laisse voir la première et la dernière corde
        fun isDrawnFromStart(line: Int): Boolean {
            val start = staff.left.toInt()..(staff.left + 2 * staff.spacing).toInt()
            return start.count { x -> x in 0 until w && isThinAt(x, (staff.top(x.toDouble()) + line * staff.spacing(x.toDouble())).roundToInt(), reach, thickest) } > 0.7 * start.count()
        }
        return evenness > 0.75 || evenness > 0.35 && isDrawnFromStart(0) && isDrawnFromStart(staff.count - 1)
    }

    /** Vrai s'il y a à moins de [reach] de ce point un trait plus fin que [thickest]. */
    private fun isThinAt(x: Int, y: Int, reach: Int, thickest: Int): Boolean {
        val on = (0..2 * reach).map { if (it % 2 == 0) y + it / 2 else y - it / 2 - 1 }.firstOrNull { it in 0 until h && ink[it * w + x].toInt() != 0 } ?: return false
        var from = on
        var to = on
        while (from > 0 && on - from <= thickest && ink[(from - 1) * w + x].toInt() != 0) from--
        while (to < h - 1 && to - from <= thickest && ink[(to + 1) * w + x].toInt() != 0) to++
        return to - from < thickest
    }

    /** Place chaque ligne au centre de son trait, puis règle l'écart au mieux. */
    private fun refine(lines: Int, comb: Comb, profile: FloatArray) {
        val reach = max(2, (comb.spacing * 0.2).roundToInt())
        var n = 0.0
        var sumI = 0.0
        var sumY = 0.0
        var sumII = 0.0
        var sumIY = 0.0
        for (line in 0 until lines) {
            val center = (comb.top + line * comb.spacing).roundToInt()
            var weight = 0.0
            var moment = 0.0
            for (y in center - reach..center + reach) {
                val v = profile.getOrElse(y) { 0f }.toDouble().let { it * it }
                weight += v
                moment += v * y
            }
            if (weight < 0.02) continue
            val y = moment / weight
            n++
            sumI += line
            sumY += y
            sumII += line * line
            sumIY += line * y
        }
        val spread = n * sumII - sumI * sumI
        if (n < 4 || spread <= 0) return
        comb.spacing = (n * sumIY - sumI * sumY) / spread
        comb.top = (sumY - comb.spacing * sumI) / n
    }

    /** Régression linéaire sur les bandes voisines. */
    private fun smooth(xs: DoubleArray, values: DoubleArray) = DoubleArray(xs.size) { i ->
        val near = max(0, i - 3)..min(xs.lastIndex, i + 3)
        val sorted = near.map { values[it] }.sorted()
        val median = sorted[sorted.size / 2]
        val x0 = near.map { xs[it] }.average()
        val y0 = near.map { values[it] }.average()
        val slope = near.sumOf { (xs[it] - x0) * (values[it] - y0) } / near.sumOf { (xs[it] - x0) * (xs[it] - x0) }.coerceAtLeast(1e-9)
        (y0 + slope * (xs[i] - x0)).coerceIn(median - 12, median + 12)
    }

    private companion object {
        const val STRIP = 48
        const val THICK = 9.0
        const val MIN_SPACING = 9.0
        const val MAX_SPACING = 70.0
        const val MIN_STRIPS = 4
        const val MAX_GAP = 3
    }
}

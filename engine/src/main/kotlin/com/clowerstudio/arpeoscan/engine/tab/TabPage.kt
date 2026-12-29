package com.clowerstudio.arpeoscan.engine.tab

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Une page de tablatures. [withoutTabs] : la même page où ne restent que les portées, s'il y en a au-dessus des tablatures. */
internal class TabPage private constructor(val tabs: List<ReadTab>, val withoutTabs: Mat?) {
    val hasNotation get() = withoutTabs != null

    companion object {
        /** Moins de notes que ça sur une page, et ce ne sont sans doute pas des tablatures. */
        private const val MIN_EVENTS = 4

        /** Voir [LineFinder.ruledBetween] : 0,11 au plus sur 125 pages de tablatures, 0,36 au moins sur des portées empilées. */
        private const val MAX_RULED = 0.25

        /** Renvoie null si la page [bgr] n'a pas de tablature. */
        fun read(bgr: Mat, reader: TabReader, checkCancelled: () -> Unit): TabPage? {
            val gray = Mat()
            Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
            try {
                val finder = LineFinder(gray)
                // De loin, plusieurs portées l'une sous l'autre ressemblent à une seule tablature, aux lignes très écartées
                val sixes = ofSameSize(withLarge(finder.find(6), gray).filter { finder.ruledBetween(it) < MAX_RULED })
                if (sixes.isEmpty()) return null
                val fives = finder.find(5).filter { staff -> sixes.none(staff::overlaps) }
                val rows = InkRows(gray)
                val tabs = sixes.map {
                    checkCancelled()
                    val (above, below) = roomAround(it, sixes + fives - it, rows)
                    ReadTab(it, reader.read(gray, it, above, below))
                }.filter { it.system.events.isNotEmpty() }
                if (tabs.sumOf { it.system.events.size } < MIN_EVENTS) return null
                val above = tabs.map { tab -> fives.filter { isAbove(it, tab.lines) }.minByOrNull { tab.lines.top(tab.lines.middle) - it.top(tab.lines.middle) } }
                // Des portées sans tablature en dessous : c'est de la musique ordinaire, où autre chose a passé pour une tablature
                if ((fives - above.filterNotNull().toSet()).size > tabs.size) return null
                if (above.count { it != null } * 2 < tabs.size) return TabPage(tabs, null)
                return TabPage(tabs, erase(bgr, rows, tabs, above, fives))
            } finally {
                gray.release()
            }
        }

        /**
         * Une capture d'écran agrandie a des lignes très écartées, et des tirets trop éloignés pour se toucher : on la
         * cherche aussi sur une image deux fois plus petite.
         */
        private fun withLarge(found: List<RuledLines>, gray: Mat): List<RuledLines> {
            val half = Mat()
            Imgproc.resize(gray, half, Size(), 0.5, 0.5, Imgproc.INTER_AREA)
            val large = LineFinder(half).find(6).map { it.scaled(2.0) }.filter { wide -> found.none { it.overlaps(wide) && it.right - it.left > 0.8 * (wide.right - wide.left) } }
            half.release()
            return (found.filter { small -> large.none(small::overlaps) } + large).sortedBy { it.top(it.middle) }
        }

        /**
         * Les tablatures d'une page ont toutes le même interligne. Une portée dont les notes aiguës alignent leurs lignes
         * supplémentaires peut passer pour une tablature de plus, mais plus serrée.
         */
        private fun ofSameSize(found: List<RuledLines>): List<RuledLines> {
            fun like(size: Double) = found.filter { it.spacing in 0.8 * size..1.25 * size }
            return found.map { like(it.spacing) }.maxWithOrNull(compareBy({ it.size }, { group -> group.maxOf { it.spacing } })).orEmpty()
        }

        /** Jusqu'où va ce qui appartient à cette tablature, au-dessus et en dessous : au-delà, ce sont les hampes des voisines. */
        private fun roomAround(tab: RuledLines, others: List<RuledLines>, rows: InkRows): Pair<Double, Double> {
            val x = tab.middle
            fun cut(direction: Int, gap: (RuledLines) -> Double): Double {
                val next = others.filter { gap(it) > 0 }.minByOrNull(gap) ?: return Double.MAX_VALUE
                // Entre une portée et sa tablature, les ligatures de la tablature montent presque jusqu'à la portée
                val (nearest, preferred, farthest) = if (next.count == 5 && direction < 0) listOf(0.45, 0.8, 0.92) else listOf(0.3, 0.5, 0.7)
                return rows.cut(tab, nearest * gap(next), farthest * gap(next), direction, preferred * gap(next))
            }
            return cut(-1) { tab.top(x) - it.bottom(x) } to cut(1) { it.top(x) - tab.bottom(x) }
        }

        private fun isAbove(staff: RuledLines, tab: RuledLines): Boolean {
            val x = tab.middle
            return x in staff.left..staff.right && tab.top(x) - staff.bottom(x) in 0.0..9 * tab.spacing
        }

        /** Peint les tablatures et leurs hampes de la couleur du papier. */
        private fun erase(bgr: Mat, rows: InkRows, tabs: List<ReadTab>, above: List<RuledLines?>, staffs: List<RuledLines>): Mat {
            val mask = Mat.zeros(bgr.size(), CvType.CV_8U)
            for ((i, tab) in tabs.withIndex()) {
                val lines = tab.lines
                val x = lines.middle
                val events = tab.system.events
                fun height(share: Int) = (if (share * 4 > events.size) 3.0 else 0.7) * lines.spacing

                val staffBottom = above[i]?.bottom(x)
                val next = staffs.map { it.top(x) }.filter { it > lines.bottom(x) }.minOrNull()
                val up = height(events.count { it.up.isPresent })
                val down = height(events.count { it.down.isPresent })
                val before = if (staffBottom == null) up else rows.cut(lines, up, lines.top(x) - staffBottom - 0.3 * lines.spacing, -1)
                val after = if (next == null) down + lines.spacing else rows.cut(lines, down, next - lines.bottom(x) - 0.3 * lines.spacing, 1)
                val left = lines.left - lines.spacing
                val right = lines.right + lines.spacing
                val xs = (0..16).map { left + (right - left) * it / 16 }
                val outline = xs.map { Point(it, lines.top(it) - before) } + xs.reversed().map { Point(it, lines.bottom(it) + after) }
                Imgproc.fillPoly(mask, listOf(MatOfPoint(*outline.toTypedArray())), Scalar(255.0))
            }
            val paper = Mat()
            Imgproc.dilate(bgr, paper, Mat.ones(31, 31, CvType.CV_8U))
            Imgproc.blur(paper, paper, Size(41.0, 41.0))
            val result = bgr.clone()
            paper.copyTo(result, mask)
            paper.release()
            mask.release()
            return result
        }
    }
}

/** Trouve où couper entre deux systèmes voisins. */
private class InkRows(gray: Mat) {
    private val h = gray.rows()
    private val w = gray.cols()
    private val pixels = ByteArray(h * w).also { gray.get(0, 0, it) }

    /**
     * À quelle distance de [lines], entre [nearest] et [farthest], une coupe parallèle traverse le moins d'encre.
     * [direction] : -1 au-dessus, 1 en dessous. À égalité, au plus près de [preferred].
     */
    fun cut(lines: RuledLines, nearest: Double, farthest: Double, direction: Int, preferred: Double = nearest): Double {
        if (farthest <= nearest) return max(0.0, farthest)
        return (0..CUTS).map { nearest + (farthest - nearest) * it / CUTS }.sortedBy { abs(it - preferred) }.minBy { ink(lines, direction * it) }
    }

    private fun ink(lines: RuledLines, offset: Double): Int = (max(0, lines.left.toInt())..min(w - 1, lines.right.toInt()) step 2).count { column ->
        val x = column.toDouble()
        val y = ((if (offset < 0) lines.top(x) else lines.bottom(x)) + offset).toInt()
        y in 0 until h && pixels[y * w + column].toInt() and 255 < DARK
    }

    private companion object {
        const val CUTS = 40
        const val DARK = 140
    }
}

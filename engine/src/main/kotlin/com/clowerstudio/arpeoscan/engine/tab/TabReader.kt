package com.clowerstudio.arpeoscan.engine.tab

import ai.onnxruntime.OnnxTensor
import com.clowerstudio.arpeoscan.engine.Pt
import com.clowerstudio.arpeoscan.engine.SmallModel
import com.clowerstudio.arpeoscan.engine.floatTensor
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Une tablature lue, et sa place sur l'image. */
internal class ReadTab(val lines: RuledLines, val system: ScannedSystem) {
    /** Où se trouve, sur la page, un point donné en interlignes depuis le bord gauche. */
    fun x(position: Double) = lines.left + position * lines.spacing
    fun y(position: Double, string: Int) = x(position).let { lines.top(it) + (string - 1) * lines.spacing(it) }

    /** La place de chaque case, et le rang de son accord. */
    fun places() = system.events.flatMapIndexed { rank, event -> event.notes.map { Pt(x(event.x), y(event.x, it.string)) to rank } }
}

/**
 * Lit les cases, les barres et le rythme des tablatures d'une page.
 *
 * Chaque tablature est redressée à 20 points par interligne, puis un réseau convolutif, entraîné sur des tablatures de
 * synthèse de tous styles, dit pour chaque colonne de 4 points ce que porte chaque corde.
 */
internal class TabReader(threads: Int) : AutoCloseable {
    private val network = SmallModel({ loadModel() }, "", threads)

    /**
     * [gray] : la page en niveaux de gris, [staff] : les six lignes d'une tablature. Ce qui est à plus de [above] points
     * au-dessus ou de [below] en dessous n'est pas à elle.
     */
    fun read(gray: Mat, staff: RuledLines, above: Double, below: Double): ScannedSystem {
        val strip = straighten(gray, staff)
        val width = strip.cols()
        val ink = ink(strip)
        strip.release()
        val first = (TOP - above / staff.spacing * SPACING).roundToInt().coerceIn(0, TOP)
        val last = (TOP + 5 * SPACING + below / staff.spacing * SPACING).roundToInt().coerceIn(0, HEIGHT)
        ink.fill(0f, 0, first * width)
        ink.fill(0f, last * width)
        val (strings, columns) = network.run("image" to floatTensor(ink, 1, 1, HEIGHT.toLong(), width.toLong()))
        return decode(strings, columns, width / COLUMN)
    }

    /** La tablature à plat, avec de quoi voir les hampes au-dessus et en dessous. */
    private fun straighten(gray: Mat, staff: RuledLines): Mat {
        val scale = staff.spacing / SPACING
        val width = (((staff.right - staff.left) / scale + 2 * MARGIN) / 32).toInt() * 32 + 32
        val mapX = FloatArray(width * HEIGHT)
        val mapY = FloatArray(width * HEIGHT)
        for (x in 0 until width) {
            val sourceX = staff.left + (x - MARGIN) * scale
            val top = staff.top(sourceX)
            val spacing = staff.spacing(sourceX)
            for (y in 0 until HEIGHT) {
                mapX[y * width + x] = sourceX.toFloat()
                mapY[y * width + x] = (top + (y - TOP) / SPACING * spacing).toFloat()
            }
        }
        val source = if (scale > 1.25) Mat().also { Imgproc.GaussianBlur(gray, it, Size(0.0, 0.0), 0.4 * scale) } else gray
        val out = Mat()
        fun mat(values: FloatArray) = Mat(HEIGHT, width, CvType.CV_32F).also { it.put(0, 0, values) }
        Imgproc.remap(source, out, mat(mapX), mat(mapY), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(255.0))
        if (source !== gray) source.release()
        return out
    }

    /** L'encre entre 0 et 1, sans les ombres du papier. */
    private fun ink(strip: Mat): FloatArray {
        val paper = Mat()
        Imgproc.blur(strip, paper, Size(3.0, 3.0))
        Imgproc.dilate(paper, paper, Mat.ones(25, 25, CvType.CV_8U))
        Imgproc.blur(paper, paper, Size(41.0, 41.0))
        val n = strip.rows() * strip.cols()
        val value = ByteArray(n).also { strip.get(0, 0, it) }
        val white = ByteArray(n).also { paper.get(0, 0, it) }
        paper.release()
        val ink = FloatArray(n) { (1 - (value[it].toInt() and 255) / max(1, white[it].toInt() and 255).toFloat()).coerceIn(0f, 1f) }
        val staff = ink.copyOfRange(TOP * strip.cols(), (TOP + 101) * strip.cols()).apply { sort() }
        val darkest = max(0.12f, staff[(staff.lastIndex * 0.985).roundToInt()])
        for (i in ink.indices) ink[i] = min(1.2f, ink[i] / darkest)
        return ink
    }

    // --- Décodage

    private class Spot(val x: Double, val kind: Int, val weight: Double)

    private fun decode(strings: FloatArray, columns: FloatArray, n: Int): ScannedSystem {
        fun probabilities(from: FloatArray, start: Int, count: Int, row: Int, rows: Int): Array<FloatArray> = Array(n) { c ->
            val values = FloatArray(count) { from[((start + it) * rows + row) * n + c] }
            val top = values.max()
            var sum = 0f
            for (i in values.indices) {
                values[i] = exp(values[i] - top)
                sum += values[i]
            }
            for (i in values.indices) values[i] /= sum
            values
        }

        val notes = ArrayList<Pair<Double, ScannedNote>>()
        for (string in 0 until STRINGS) {
            for (spot in spots(probabilities(strings, 0, FRETS, string, STRINGS))) {
                val inBrackets = strings[(FRETS * STRINGS + string) * n + (spot.x / COLUMN).toInt().coerceIn(0, n - 1)] > 0
                notes += spot.x to ScannedNote(string + 1, if (spot.kind == MUTED) null else spot.kind - 1, inBrackets)
            }
        }
        val starts = SIZES.runningFold(0, Int::plus)
        fun head(index: Int) = probabilities(columns, starts[index], SIZES[index], 0, 1)
        fun position(x: Double) = (x - MARGIN) / SPACING

        val times = spots(head(TIME))
        // Les chiffres d'une mesure « 6/8 » ne sont pas des cases
        notes.removeAll { (x, _) -> times.any { abs(it.x - x) < SPACING } }
        // Deux hampes dans le prolongement l'une de l'autre traversent la tablature comme une barre, mais avec une note
        val bars = spots(head(BAR)).filter { bar -> notes.none { (x, _) -> abs(x - bar.x) < 0.4 * SPACING } }
        fun stems(value: Array<FloatArray>, dot: Array<FloatArray>, tuplet: Array<FloatArray>): (Double) -> ScannedStem = { x ->
            val near = ((x / COLUMN).toInt() - 1..(x / COLUMN).toInt() + 1).filter { it in 0 until n }
            fun average(head: Array<FloatArray>, kind: Int) = near.map { head[it][kind] }.average().toFloat()
            ScannedStem(FloatArray(SIZES[UP]) { average(value, it) }, average(dot, 1), average(tuplet, 1))
        }
        val up = stems(head(UP), head(UP + 1), head(UP + 2))
        val down = stems(head(DOWN), head(DOWN + 1), head(DOWN + 2))
        val restDots = head(REST + 1)
        val rests = spots(head(REST)).map { ScannedRest(position(it.x), it.kind - 1, restDots[(it.x / COLUMN).toInt()][1] > 0.5f) }

        // Les cases d'un même accord sont l'une sous l'autre ; dans du texte, la colonne d'à côté est à un demi-interligne
        val events = ArrayList<ScannedEvent>()
        var chord = ArrayList<Pair<Double, ScannedNote>>()
        fun close() {
            if (chord.isEmpty()) return
            val x = chord.map { it.first }.average()
            events += ScannedEvent(position(x), chord.map { it.second }.distinctBy { it.string }.sortedBy { it.string }, up(x), down(x))
            chord = ArrayList()
        }
        for (note in notes.sortedBy { it.first }) {
            if (chord.isNotEmpty() && note.first - chord.map { it.first }.average() > 0.36 * SPACING) close()
            chord += note
        }
        close()
        return ScannedSystem(
            events,
            rests,
            bars.map { ScannedBar(position(it.x), ScannedBar.Kind.entries[it.kind - 1]) },
            times.map { spot -> TIMES[spot.kind - 1].let { (beats, type) -> ScannedTime(position(spot.x), beats, type) } },
        )
    }

    /** Chaque suite de colonnes qui voit autre chose que du vide donne un symbole, ou plusieurs s'ils se touchent. */
    private fun spots(columns: Array<FloatArray>): List<Spot> {
        val found = ArrayList<Spot>()
        var end = 0
        while (end < columns.size) {
            val start = end
            while (end < columns.size && columns[end][0] < 0.5f) end++
            val length = end - start
            // Un symbole couvre trois colonnes, et deux chiffres sont distants d'au moins cinq
            val count = max(1, ((length + 2) / 5.5).roundToInt())
            for (part in 0 until count) {
                val range = start + part * length / count until start + (part + 1) * length / count
                if (range.isEmpty()) continue
                val kind = (1 until columns[0].size).maxBy { kind -> range.sumOf { columns[it][kind].toDouble() } }
                val weight = range.sumOf { columns[it][kind].toDouble() }
                if (weight > 0.6) found += Spot(range.sumOf { columns[it][kind] * (it + 0.5) } / weight * COLUMN, kind, weight)
            }
            end++
        }
        // Le même symbole vu deux fois, presque au même endroit
        return found.filter { spot -> found.none { it !== spot && abs(it.x - spot.x) < 0.7 * SPACING && it.weight > spot.weight } }
    }

    override fun close() = network.close()

    companion object {
        const val STRINGS = 6
        private const val SPACING = 20.0
        private const val TOP = 88
        private const val HEIGHT = 280
        private const val COLUMN = 4
        private const val MARGIN = 30.0

        /** Rien, les cases 0 à 24, puis la croix d'une corde étouffée. */
        private const val FRETS = 27
        private const val MUTED = 26

        /** Ce que dit chaque sortie du réseau sur une colonne entière. */
        private val SIZES = intArrayOf(7, 17, 7, 2, 2, 7, 2, 2, 7, 2)
        private const val BAR = 0
        private const val TIME = 1
        private const val UP = 2
        private const val DOWN = 5
        private const val REST = 8
        private val TIMES = listOf(2 to 4, 3 to 4, 4 to 4, 5 to 4, 6 to 4, 7 to 4, 3 to 8, 5 to 8, 6 to 8, 7 to 8, 9 to 8, 12 to 8, 2 to 2, 3 to 2, 4 to 4, 2 to 2)

        private fun loadModel(): ByteBuffer {
            val bytes = checkNotNull(TabReader::class.java.getResourceAsStream("/tablature.onnx")).use { it.readBytes() }
            return ByteBuffer.allocateDirect(bytes.size).put(bytes).apply { flip() }
        }
    }
}

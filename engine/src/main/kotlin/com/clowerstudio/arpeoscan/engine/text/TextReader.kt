package com.clowerstudio.arpeoscan.engine.text

import com.clowerstudio.arpeoscan.engine.CharacterModel
import com.clowerstudio.arpeoscan.engine.ModelSource
import com.clowerstudio.arpeoscan.engine.Models
import com.clowerstudio.arpeoscan.engine.SmallModel
import com.clowerstudio.arpeoscan.engine.floatTensor
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.RotatedRect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Une lettre de la page : ses bords et sa ligne de base, vers le bas, en points de l'image. */
class TextGlyph(val char: Char, val left: Float, val right: Float, val y: Float, val size: Float)

/**
 * Lit le texte d'une image : photo d'un livre, capture d'écran, PDF dont les pages sont des images. Un premier réseau
 * repère les lignes, un second les déchiffre (PP-OCR de PaddleOCR, préparé comme dans RapidOCR). OpenCV doit être chargé.
 */
class TextReader(models: ModelSource, threads: Int) : AutoCloseable {
    private val finder = SmallModel(models, Models.TEXT_LINES, threads)
    private val reader = CharacterModel(models, Models.TEXT, threads)

    /** Les quatre coins d'une ligne : en haut à gauche, puis dans le sens des aiguilles d'une montre. */
    private class Line(val corners: List<Point>) {
        val width get() = max(distance(0, 1), distance(3, 2))
        val height get() = max(distance(0, 3), distance(1, 2))
        val angle get() = atan2(corners[1].y - corners[0].y, corners[1].x - corners[0].x)

        /** Le point de son axe à cette part de sa longueur. */
        fun along(part: Double): Point {
            fun between(a: Double, b: Double) = a + (b - a) * part
            return Point(between((corners[0].x + corners[3].x) / 2, (corners[1].x + corners[2].x) / 2), between((corners[0].y + corners[3].y) / 2, (corners[1].y + corners[2].y) / 2))
        }

        private fun distance(a: Int, b: Int) = hypot(corners[a].x - corners[b].x, corners[a].y - corners[b].y)
    }

    /** Les lettres de [bgr], une image à 3 canaux qui n'est pas modifiée. La page est redressée si elle penche un peu. */
    fun read(bgr: Mat, checkCancelled: () -> Unit = {}): List<TextGlyph> {
        val lines = find(bgr)
        // Les longues lignes disent mieux que les courtes de combien la page penche
        val long = lines.filter { it.width > it.height * 3 }.sortedBy { it.angle }
        val tilt = if (long.isEmpty()) 0.0 else long[long.size / 2].angle
        return lines.flatMap { line ->
            checkCancelled()
            glyphsOf(line, decipher(bgr, line), tilt)
        }
    }

    // --- Repérer les lignes

    private fun find(bgr: Mat): List<Line> {
        // Un côté trop petit perd les lettres fines, une image trop grande ne fait que ralentir
        val longest = max(bgr.cols(), bgr.rows())
        val shortest = min(bgr.cols(), bgr.rows())
        val scale = min(MAX_SIDE / longest.toDouble(), max(1.0, MIN_SIDE / shortest.toDouble()))
        fun side(length: Int) = max(1, (length * scale / STEP).roundToInt()) * STEP
        val width = side(bgr.cols())
        val height = side(bgr.rows())
        val resized = Mat()
        Imgproc.resize(bgr, resized, Size(width.toDouble(), height.toDouble()), 0.0, 0.0, if (scale < 1) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
        val input = normalized(resized, width)
        resized.release()
        val heat = Mat(height, width, CvType.CV_32F)
        heat.put(0, 0, finder.run("x" to floatTensor(input, 1, 3, height.toLong(), width.toLong())).single())

        val mask = Mat()
        Core.compare(heat, Scalar(INK), mask, Core.CMP_GT)
        val kernel = Mat.ones(2, 2, CvType.CV_8U)
        Imgproc.dilate(mask, mask, kernel)
        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)
        val scaleX = bgr.cols() / width.toDouble()
        val scaleY = bgr.rows() / height.toDouble()
        val lines = contours.sortedByDescending { it.rows() }.take(MAX_LINES).mapNotNull { contour ->
            val points = MatOfPoint2f(*contour.toArray())
            val box = Imgproc.minAreaRect(points)
            points.release()
            if (min(box.size.width, box.size.height) < 3 || confidence(heat, box) < MIN_CONFIDENCE) return@mapNotNull null
            // Le réseau montre le cœur des lignes : on leur rend leur épaisseur
            val margin = box.size.width * box.size.height * MARGIN / (box.size.width + box.size.height)
            val whole = RotatedRect(box.center, Size(box.size.width + margin, box.size.height + margin), box.angle)
            val corners = Array(4) { Point() }.also(whole::points).map { Point((it.x * scaleX).coerceIn(0.0, bgr.cols() - 1.0), (it.y * scaleY).coerceIn(0.0, bgr.rows() - 1.0)) }
            Line(inOrder(corners)).takeIf { it.width > 3 && it.height > 3 }
        }
        (contours + listOf(heat, mask, kernel, hierarchy)).forEach(Mat::release)
        return lines
    }

    private fun confidence(heat: Mat, box: RotatedRect): Double {
        val corners = Array(4) { Point() }.also(box::points)
        val left = corners.minOf { it.x }.toInt().coerceIn(0, heat.cols() - 1)
        val top = corners.minOf { it.y }.toInt().coerceIn(0, heat.rows() - 1)
        val area = Rect(left, top, ceil(corners.maxOf { it.x }).toInt().coerceIn(left, heat.cols() - 1) - left + 1, ceil(corners.maxOf { it.y }).toInt().coerceIn(top, heat.rows() - 1) - top + 1)
        val shape = Mat.zeros(area.height, area.width, CvType.CV_8U)
        val outline = MatOfPoint(*corners.map { Point(it.x - left, it.y - top) }.toTypedArray())
        Imgproc.fillPoly(shape, listOf(outline), Scalar(1.0))
        val part = heat.submat(area)
        return Core.mean(part, shape).`val`[0].also { listOf(shape, outline, part).forEach(Mat::release) }
    }

    private fun inOrder(corners: List<Point>): List<Point> {
        val (left, right) = corners.sortedBy { it.x }.chunked(2).map { side -> side.sortedBy { it.y } }
        return listOf(left[0], right[0], right[1], left[1])
    }

    // --- Les déchiffrer

    private class Letter(val char: Char, /** Sa place sur la ligne, entre 0 et 1. */ val at: Double)

    private fun decipher(bgr: Mat, line: Line): List<Letter> {
        val textWidth = ceil(HEIGHT * line.width / line.height).toInt().coerceIn(8, MAX_WIDTH)
        val from = MatOfPoint2f(*line.corners.toTypedArray())
        val right = textWidth.toDouble()
        val to = MatOfPoint2f(Point(0.0, 0.0), Point(right, 0.0), Point(right, HEIGHT.toDouble()), Point(0.0, HEIGHT.toDouble()))
        val transform = Imgproc.getPerspectiveTransform(from, to)
        val strip = Mat()
        Imgproc.warpPerspective(bgr, strip, transform, Size(right, HEIGHT.toDouble()), Imgproc.INTER_CUBIC, Core.BORDER_REPLICATE)
        val width = max(textWidth, MIN_WIDTH)
        val input = normalized(strip, width)
        listOf(from, to, transform, strip).forEach(Mat::release)

        val (classes, scores) = reader.read(floatTensor(input, 1, 3, HEIGHT.toLong(), width.toLong()))
        val letters = ArrayList<Letter>()
        var certainty = 0.0
        var i = 0
        while (i < classes.size) {
            // La même lettre s'étale sur plusieurs colonnes ; la classe 0 sépare deux lettres
            val first = i
            while (i < classes.size && classes[i] == classes[first]) i++
            if (classes[first] == 0) continue
            certainty += scores[first]
            val at = ((first + i) / 2.0 / classes.size * width / textWidth).coerceIn(0.0, 1.0)
            LETTERS[classes[first]]?.forEach { letters += Letter(it, at) }
        }
        return if (letters.isEmpty() || certainty / letters.size < MIN_CONFIDENCE) emptyList() else letters
    }

    /** Couleurs entre -1 et 1, un canal après l'autre, complétées à droite jusqu'à [width]. */
    private fun normalized(image: Mat, width: Int): FloatArray {
        val columns = image.cols()
        val rows = image.rows()
        val pixels = ByteArray(columns * rows * 3)
        val whole = if (image.isContinuous) image else image.clone()
        whole.get(0, 0, pixels)
        val out = FloatArray(3 * rows * width)
        for (y in 0 until rows) for (x in 0 until columns) for (c in 0 until 3) out[(c * rows + y) * width + x] = (pixels[(y * columns + x) * 3 + c].toInt() and 255) / 127.5f - 1f
        return out
    }

    // --- Les poser sur la page

    private fun glyphsOf(line: Line, letters: List<Letter>, tilt: Double): List<TextGlyph> {
        if (letters.isEmpty()) return emptyList()
        val size = (line.height * LETTER_SIZE).toFloat()
        fun turned(point: Point) = Point(point.x * cos(tilt) + point.y * sin(tilt), point.y * cos(tilt) - point.x * sin(tilt))
        val y = turned(line.along(0.5)).y.toFloat()
        val centers = letters.map { turned(line.along(it.at)).x.toFloat() }
        val steps = centers.zipWithNext { a, b -> abs(b - a) }.sorted()
        val half = min(size * 0.6f, if (steps.isEmpty()) size * 0.5f else steps[steps.size / 2]) / 2
        // Dans un mot, les lettres se touchent : seul un vrai blanc les sépare
        fun edge(i: Int) = if (centers[i + 1] - centers[i] > size * BLANK) null else (centers[i] + centers[i + 1]) / 2
        return letters.indices.map { i ->
            val left = (if (i > 0) edge(i - 1) else null) ?: (centers[i] - half)
            val right = (if (i < letters.lastIndex) edge(i) else null) ?: (centers[i] + half)
            TextGlyph(letters[i].char, left, right, y, size)
        }
    }

    override fun close() {
        finder.close()
        reader.close()
    }

    private companion object {
        const val MIN_SIDE = 736
        const val MAX_SIDE = 2016
        const val STEP = 32
        const val INK = 0.3
        const val MIN_CONFIDENCE = 0.5
        const val MARGIN = 1.6
        const val MAX_LINES = 1000

        /** Le second réseau lit des bandes de cette hauteur, et d'au moins cette largeur. */
        const val HEIGHT = 48
        const val MIN_WIDTH = 320
        const val MAX_WIDTH = 3200

        /** Taille de la police, en parts de la hauteur de la bande. */
        const val LETTER_SIZE = 0.72

        /** Au-delà de cet écart entre deux lettres, en parts de leur taille, ce sont deux mots. */
        const val BLANK = 1.4f

        /**
         * Les lettres du second réseau, par classe, et leur équivalent ordinaire pour les signes larges de l'Asie. Il
         * connaît 18 000 autres signes, surtout chinois : on les oublie, il ne pourrait les lire ici que par erreur.
         */
        val LETTERS: Map<Int, String> by lazy {
            checkNotNull(TextReader::class.java.getResourceAsStream("lettres.txt")).bufferedReader().useLines { lines ->
                lines.associate { it.substringBefore(' ').toInt() to it.substringAfter(' ') }
            }
        }
    }
}

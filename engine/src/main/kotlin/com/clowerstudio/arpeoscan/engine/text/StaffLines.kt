package com.clowerstudio.arpeoscan.engine.text

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs

/** Distingue une vraie partition, où les accords et les paroles entourent une portée, d'une page de texte. */
object StaffLines {
    private const val STAFF = 5
    private const val INK = 185

    /** Assez large pour que les lignes d'une portée restent nettes. */
    private const val CHECK_WIDTH = 1600

    /** Vrai si [bgr], bien droite, montre une portée : c'est immédiat, alors que lire le texte prend quelques secondes. */
    fun isIn(bgr: Mat): Boolean {
        val gray = Mat()
        Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
        val small = Mat()
        Imgproc.resize(gray, small, Size(CHECK_WIDTH.toDouble(), gray.rows() * CHECK_WIDTH.toDouble() / gray.cols()), 0.0, 0.0, Imgproc.INTER_AREA)
        small.convertTo(gray, CvType.CV_32S)
        val pixels = IntArray(gray.rows() * gray.cols()).also { gray.get(0, 0, it) }
        gray.release()
        small.release()
        return isIn(pixels, CHECK_WIDTH)
    }

    /** Vrai si [pixels] (entre 0 et 255, par rangées de [width]) montre au moins une portée ou une tablature. */
    private fun isIn(pixels: IntArray, width: Int): Boolean {
        val lines = ArrayList<Float>()
        var start = -1
        val height = pixels.size / width
        for (y in 0..height) {
            val isLine = y < height && (y * width until (y + 1) * width).count { pixels[it] < INK } > width * 0.4
            if (isLine && start < 0) start = y
            if (!isLine && start >= 0) {
                // Un aplat de couleur n'est pas une ligne
                if (y - start <= maxOf(3, width / 250)) lines += (start + y - 1) / 2f
                start = -1
            }
        }
        // Cinq lignes serrées, à écarts égaux
        return (0..lines.size - STAFF).any { i ->
            val gaps = (i until i + STAFF - 1).map { lines[it + 1] - lines[it] }
            val gap = gaps.average()
            gap < width / 40.0 && gaps.all { abs(it - gap) <= maxOf(1.0, gap * 0.15) }
        }
    }
}

// Port en Kotlin de homr/autocrop.py, resize.py, color_adjust.py, noise_filtering.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

// Ports de homr/autocrop.py, resize.py, color_adjust.py, noise_filtering.py.

private const val MAX_CHROMATICITY_DIFFERENCE = 0.07
private const val TARGET_WIDTH = 1920

internal class Cropped(val image: Mat, val left: Int, val top: Int)

private fun Mat.bytes(): ByteArray {
    val m = if (isContinuous) this else clone()
    return ByteArray((m.total() * m.channels()).toInt()).also { m.get(0, 0, it) }
}

private fun median(values: FloatArray): Float {
    values.sort()
    val n = values.size
    return if (n % 2 == 1) values[n / 2] else (values[n / 2 - 1] + values[n / 2]) / 2
}

/** Médiane par canal de la couleur sans la luminosité. */
private fun medianChromaticity(bgr: ByteArray): FloatArray {
    val n = bgr.size / 3
    val channels = Array(3) { FloatArray(n) }
    for (i in 0 until n) {
        val b = (bgr[3 * i].toInt() and 255) + 1f
        val g = (bgr[3 * i + 1].toInt() and 255) + 1f
        val r = (bgr[3 * i + 2].toInt() and 255) + 1f
        val sum = b + g + r
        channels[0][i] = b / sum
        channels[1][i] = g / sum
        channels[2][i] = r / sum
    }
    return FloatArray(3) { median(channels[it]) }
}

/**
 * Trouve la feuille sur la photo et retire ce qui l'entoure (bureau, table...).
 * Renvoie l'image telle quelle si la page occupe déjà toute la vue.
 */
internal fun autocrop(img: Mat): Cropped {
    val full = Cropped(img, 0, 0)
    val gray = Mat()
    Imgproc.cvtColor(img, gray, Imgproc.COLOR_BGR2GRAY)
    val hist = Mat()
    Imgproc.calcHist(listOf(img), MatOfInt(0), Mat(), hist, MatOfInt(256), MatOfFloat(0f, 256f))
    val counts = FloatArray(256).also { hist.get(0, 0, it) }
    val dominant = argmax(counts)

    val thresh = Mat()
    Imgproc.threshold(gray, thresh, dominant - 30.0, 255.0, Imgproc.THRESH_BINARY)
    gray.release()
    val morph = Mat()
    Imgproc.morphologyEx(thresh, morph, Imgproc.MORPH_CLOSE, Mat.ones(7, 7, CvType.CV_8U))
    Imgproc.morphologyEx(morph, morph, Imgproc.MORPH_ERODE, Mat.ones(9, 9, CvType.CV_8U))
    var sheet: Contour? = null
    var sheetArea = 0.0
    for (contour in findContours(morph, Imgproc.RETR_EXTERNAL)) {
        val mat = contour.toMat2f()
        val area = Imgproc.contourArea(mat)
        mat.release()
        if (area > sheetArea) {
            sheetArea = area
            sheet = contour
        }
    }
    morph.release()
    if (sheet == null) return full
    val sheetMat = sheet.toMat2f()
    val r = Imgproc.boundingRect(sheetMat)
    sheetMat.release()
    val pageW = img.cols()
    val pageH = img.rows()
    if (r.width < pageW * 0.25 || r.height < pageH * 0.25) return full

    // Un échantillon du papier suffit pour connaître sa couleur
    val inside = img.submat(r).bytes()
    val mask = thresh.submat(r).bytes()
    thresh.release()
    val paperBytes = java.io.ByteArrayOutputStream()
    var seen = 0
    for (i in mask.indices) {
        if (mask[i].toInt() != 0) {
            if (seen % 10 == 0) paperBytes.write(inside, 3 * i, 3)
            seen++
        }
    }
    val paper = paperBytes.toByteArray()
    if (paper.isEmpty()) return full
    val paperChroma = medianChromaticity(paper)

    val margin = max(5, max(pageW, pageH) / 100)
    val x0 = max(0, r.x - margin)
    val y0 = max(0, r.y - margin)
    val x1 = min(pageW, r.x + r.width + margin)
    val y1 = min(pageH, r.y + r.height + margin)

    fun isPaper(rows: IntRange, cols: IntRange): Boolean {
        if (rows.isEmpty() || cols.isEmpty()) return true
        val strip = img.submat(rows.first, rows.last + 1, cols.first, cols.last + 1)
        val chroma = medianChromaticity(strip.bytes())
        return (0..2).sumOf { abs(chroma[it] - paperChroma[it]).toDouble() } <= MAX_CHROMATICITY_DIFFERENCE
    }

    // On garde les bords où la bande voisine est encore du papier, par exemple dans l'ombre
    val left = if (isPaper(y0 until y1, 0 until x0)) 0 else x0
    val right = if (isPaper(y0 until y1, x1 until pageW)) pageW else x1
    val top = if (isPaper(0 until y0, x0 until x1)) 0 else y0
    val bottom = if (isPaper(y1 until pageH, x0 until x1)) pageH else y1
    if (left == 0 && top == 0 && right == pageW && bottom == pageH) return full
    val crop = img.submat(top, bottom, left, right).clone()
    val shifted = Contour(IntArray(sheet.xy.size) { sheet.xy[it] - if (it % 2 == 0) left else top })
    removeSurroundings(crop, shifted, paper, paperChroma)
    return Cropped(crop, left, top)
}

/** Peint de la couleur du papier ce qui est à côté de la feuille. */
private fun removeSurroundings(crop: Mat, sheet: Contour, paper: ByteArray, paperChroma: FloatArray) {
    val beside = Mat(crop.size(), CvType.CV_8U, Scalar(1.0))
    val hull = convexHull(sheet)
    val hullPts = MatOfPoint(*Array(hull.size) { Point(hull.x(it).toDouble(), hull.y(it).toDouble()) })
    Imgproc.fillPoly(beside, listOf(hullPts), Scalar(0.0))
    val n = paper.size / 3
    val paperColor = DoubleArray(3) { c -> median(FloatArray(n) { (paper[3 * it + c].toInt() and 255).toFloat() }).toDouble() }
    val brightLimit = 0.25 * paperColor.average()
    val smooth = Mat()
    Imgproc.blur(crop, smooth, Size(7.0, 7.0))

    val w = crop.cols()
    val background = Mat.zeros(crop.size(), CvType.CV_8U)
    val pixels = ByteArray(3 * w)
    val besideRow = ByteArray(w)
    val out = ByteArray(w)
    for (y in 0 until crop.rows()) {
        beside.get(y, 0, besideRow)
        smooth.get(y, 0, pixels)
        for (x in 0 until w) {
            out[x] = 0
            if (besideRow[x].toInt() == 0) continue
            val b = pixels[3 * x].toInt() and 255
            val g = pixels[3 * x + 1].toInt() and 255
            val red = pixels[3 * x + 2].toInt() and 255
            if ((b + g + red) / 3.0 <= brightLimit) continue
            val sum = b + g + red + 3f
            val diff = abs((b + 1f) / sum - paperChroma[0]) + abs((g + 1f) / sum - paperChroma[1]) +
                abs((red + 1f) / sum - paperChroma[2])
            if (diff > MAX_CHROMATICITY_DIFFERENCE) out[x] = 1
        }
        background.put(y, 0, out)
    }
    smooth.release()
    Imgproc.dilate(background, background, Mat.ones(5, 5, CvType.CV_8U))
    Core.bitwise_and(background, beside, background)
    crop.setTo(Scalar(paperColor.map { it.toInt().toDouble() }.toDoubleArray()), background)
    beside.release()
    background.release()
}

/** Largeur fixe de 1920 px, avec le filtre bicubique de Pillow sur lequel les modèles ont été réglés. */
internal fun resizeToTargetWidth(img: Mat): Mat {
    if (img.cols() == TARGET_WIDTH) return img
    val ratio = TARGET_WIDTH.toDouble() / img.cols()
    return pillowBicubic(img, TARGET_WIDTH, pyRound(img.rows() * ratio))
}

private class ResampleCoefficients(val size: Int, val start: IntArray, val length: IntArray, val weights: IntArray)

private const val PRECISION_BITS = 32 - 8 - 2

private fun bicubic(v: Double): Double {
    val a = -0.5
    val x = abs(v)
    return when {
        x < 1 -> ((a + 2) * x - (a + 3)) * x * x + 1
        x < 2 -> (((x - 5) * x + 8) * x - 4) * a
        else -> 0.0
    }
}

private fun coefficients(inSize: Int, outSize: Int): ResampleCoefficients {
    val scale = inSize.toDouble() / outSize
    val filterScale = max(scale, 1.0)
    val support = 2.0 * filterScale
    val k = ceil(support).toInt() * 2 + 1
    val start = IntArray(outSize)
    val length = IntArray(outSize)
    val weights = IntArray(outSize * k)
    val w = DoubleArray(k)
    for (i in 0 until outSize) {
        val center = (i + 0.5) * scale
        val from = max(0, (center - support + 0.5).toInt())
        val count = min(inSize, (center + support + 0.5).toInt()) - from
        var total = 0.0
        for (j in 0 until count) {
            w[j] = bicubic((j + from - center + 0.5) / filterScale)
            total += w[j]
        }
        for (j in 0 until count) {
            val v = if (total != 0.0) w[j] / total else w[j]
            weights[i * k + j] = (v * (1 shl PRECISION_BITS) + if (v < 0) -0.5 else 0.5).toInt()
        }
        start[i] = from
        length[i] = count
    }
    return ResampleCoefficients(k, start, length, weights)
}

private fun clip8(v: Int): Byte = (v shr PRECISION_BITS).coerceIn(0, 255).toByte()

private fun pillowBicubic(img: Mat, outW: Int, outH: Int): Mat {
    val ch = img.channels()
    val inW = img.cols()
    val inH = img.rows()
    val half = 1 shl (PRECISION_BITS - 1)
    val horizontal = coefficients(inW, outW)
    val rowBytes = outW * ch
    val temp = ByteArray(inH * rowBytes)
    val row = ByteArray(inW * ch)
    for (y in 0 until inH) {
        img.get(y, 0, row)
        for (x in 0 until outW) {
            val from = horizontal.start[x]
            val n = horizontal.length[x]
            val kAt = x * horizontal.size
            for (c in 0 until ch) {
                var sum = half
                for (j in 0 until n) sum += (row[(from + j) * ch + c].toInt() and 255) * horizontal.weights[kAt + j]
                temp[y * rowBytes + x * ch + c] = clip8(sum)
            }
        }
    }
    if (inH == outH) return Mat(outH, outW, img.type()).also { it.put(0, 0, temp) }
    val vertical = coefficients(inH, outH)
    val out = Mat(outH, outW, img.type())
    val outRow = ByteArray(rowBytes)
    val sums = IntArray(rowBytes)
    for (y in 0 until outH) {
        sums.fill(half)
        for (j in 0 until vertical.length[y]) {
            val weight = vertical.weights[y * vertical.size + j]
            val at = (vertical.start[y] + j) * rowBytes
            for (i in 0 until rowBytes) sums[i] += (temp[at + i].toInt() and 255) * weight
        }
        for (i in 0 until rowBytes) outRow[i] = clip8(sums[i])
        out.put(y, 0, outRow)
    }
    return out
}

internal fun applyClahe(bgr: Mat): Mat {
    val gray = Mat()
    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
    Imgproc.createCLAHE(1.0, Size(8.0, 8.0)).apply(gray, gray)
    return gray
}

/** Ce que la segmentation voit sur la page, tout à la même taille. */
internal class Predictions(
    val page: Mat,
    val notehead: Mat,
    val symbols: Mat,
    val staff: Mat,
    val clefsKeys: Mat,
    val stemsRest: Mat,
) {
    private fun all() = listOf(page, notehead, symbols, staff, clefsKeys, stemsRest)

    fun masked(mask: Mat): Predictions {
        val m = all().map { src ->
            Mat.zeros(src.size(), src.type()).also { src.copyTo(it, mask) }
        }
        return Predictions(m[0], m[1], m[2], m[3], m[4], m[5])
    }

    fun release() = all().forEach { it.release() }
}

private const val IMAGE_NOISE_LIMIT = 50

/** Efface les zones où la détection des portées n'est que du bruit. */
internal fun filterNoise(p: Predictions): Predictions {
    val h = p.staff.rows()
    val w = p.staff.cols()
    val cellH = h / 20
    val cellW = w / 20
    if (cellH == 0 || cellW == 0) return p
    val staff255 = Mat()
    Core.multiply(p.staff, Scalar(255.0), staff255)
    val kernel = Mat(3, 3, CvType.CV_64F)
    kernel.put(0, 0, 1.0, -2.0, 1.0, -2.0, 4.0, -2.0, 1.0, -2.0, 1.0)
    val rows = (h + cellH - 1) / cellH
    val cols = (w + cellW - 1) / cellW
    val filtered = Mat()
    val grid = Array(rows) { i ->
        IntArray(cols) { j ->
            val tile = staff255.submat(
                i * cellH, min(h, (i + 1) * cellH), j * cellW, min(w, (j + 1) * cellW),
            ).clone()
            Imgproc.filter2D(tile, filtered, CvType.CV_64F, kernel)
            val noise = Core.norm(filtered, Core.NORM_L1) / (tile.rows() * tile.cols())
            tile.release()
            noise.toInt() and 0xFF
        }
    }
    filtered.release()
    staff255.release()
    val mask = Mat(h, w, CvType.CV_8U, Scalar(255.0))
    var dropped = 0
    for (i in 0 until rows) for (j in 0 until cols) {
        if (grid[i][j] <= IMAGE_NOISE_LIMIT) continue
        val noisyNeighbor = (i > 0 && grid[i - 1][j] > IMAGE_NOISE_LIMIT) || (j > 0 && grid[i][j - 1] > IMAGE_NOISE_LIMIT) ||
            (i < rows - 1 && grid[i + 1][j] > IMAGE_NOISE_LIMIT) || (j < cols - 1 && grid[i][j + 1] > IMAGE_NOISE_LIMIT)
        if (!noisyNeighbor) continue
        dropped++
        val rect = Rect(j * cellW, i * cellH, min(cellW, w - j * cellW), min(cellH, h - i * cellH))
        mask.submat(rect).setTo(Scalar(0.0))
    }
    if (dropped == 0 || dropped.toDouble() / (rows * cols) > 0.5) {
        mask.release()
        return p
    }
    return p.masked(mask).also {
        mask.release()
        p.release()
    }
}

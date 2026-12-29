// Port en Kotlin de homr/staff_dewarping.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Core
import org.opencv.core.CvException
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfFloat6
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.imgproc.Subdiv2D
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Port de homr/staff_dewarping.py et de prepare_staff_image : une portée découpée, redressée et mise à l'échelle.

private class Triangle(val src: FloatArray, val dst: FloatArray, val matrix: DoubleArray?, val inverse: DoubleArray?)

private fun area(t: FloatArray) = abs((t[2] - t[0]) * (t[5] - t[1]) - (t[3] - t[1]) * (t[4] - t[0])) / 2.0

private fun FloatArray.toMat() = MatOfPoint2f(*Array(3) { Point(this[2 * it].toDouble(), this[2 * it + 1].toDouble()) })

private fun affine(src: FloatArray, dst: FloatArray): Mat {
    val a = src.toMat()
    val b = dst.toMat()
    return Imgproc.getAffineTransform(a, b).also {
        a.release()
        b.release()
    }
}

private fun apply(m: DoubleArray, p: Pt) = Pt(m[0] * p.x + m[1] * p.y + m[2], m[3] * p.x + m[4] * p.y + m[5])

/** Redresse une portée courbée par morceaux triangulaires. Sans triangles, ne change rien. */
internal class Dewarping private constructor(private val triangles: List<Triangle>?) {

    fun dewarpPoint(p: Pt): Pt {
        val hit = triangles?.firstOrNull { contains(it.src, p.x.toFloat(), p.y.toFloat()) } ?: return p
        return hit.matrix?.let { apply(it, p) } ?: p
    }

    fun undewarpPoint(p: Pt): Pt {
        val hit = triangles?.firstOrNull { it.inverse != null && isInside(it.dst, p) } ?: return p
        return apply(hit.inverse!!, p)
    }

    fun dewarp(image: Mat): Mat {
        if (triangles == null) return image
        val output = Mat(image.size(), image.type(), Scalar(1.0))
        for (t in triangles) {
            if (t.matrix == null) continue
            val src = bounds(t.src)
            val dst = bounds(t.dst)
            val source = Rect(src.x, src.y, min(src.width, image.cols() - src.x), min(src.height, image.rows() - src.y))
            if (source.width <= 0 || source.height <= 0 || dst.width <= 0 || dst.height <= 0) continue
            val srcLocal = local(t.src, src)
            val dstLocal = local(t.dst, dst)
            val matrix = affine(srcLocal, dstLocal)
            val warped = Mat()
            Imgproc.warpAffine(
                image.submat(source), warped, matrix, dst.size(), Imgproc.INTER_LINEAR, Core.BORDER_CONSTANT, Scalar(1.0),
            )
            matrix.release()
            val mask = Mat.zeros(dst.size(), CvType.CV_8U)
            val corners = MatOfPoint(*Array(3) { Point(dstLocal[2 * it].toInt().toDouble(), dstLocal[2 * it + 1].toInt().toDouble()) })
            Imgproc.fillConvexPoly(mask, corners, Scalar(255.0))
            corners.release()
            val x0 = max(0, dst.x)
            val y0 = max(0, dst.y)
            val x1 = min(image.cols(), dst.x + dst.width)
            val y1 = min(image.rows(), dst.y + dst.height)
            if (x1 > x0 && y1 > y0) {
                val part = Rect(x0 - dst.x, y0 - dst.y, x1 - x0, y1 - y0)
                warped.submat(part).copyTo(output.submat(Rect(x0, y0, x1 - x0, y1 - y0)), mask.submat(part))
            }
            warped.release()
            mask.release()
        }
        return output
    }

    companion object {
        fun of(image: Mat, staff: Staff): Dewarping = try {
            Dewarping(triangulate(image, staff))
        } catch (_: CvException) {
            Dewarping(null) // Une portée non redressée reste souvent lisible
        }

        private fun bounds(t: FloatArray): Rect = t.toMat().let { m -> Imgproc.boundingRect(m).also { m.release() } }

        private fun local(t: FloatArray, r: Rect) = FloatArray(6) { t[it] - if (it % 2 == 0) r.x else r.y }

        private fun contains(t: FloatArray, x: Float, y: Float): Boolean {
            val denominator = (t[3] - t[5]) * (t[0] - t[4]) + (t[4] - t[2]) * (t[1] - t[5])
            if (abs(denominator) < 1e-10) return false
            val a = ((t[3] - t[5]) * (x - t[4]) + (t[4] - t[2]) * (y - t[5])) / denominator
            val b = ((t[5] - t[1]) * (x - t[4]) + (t[0] - t[4]) * (y - t[5])) / denominator
            return a >= -1e-10 && b >= -1e-10 && 1 - a - b >= -1e-10
        }

        private fun isInside(t: FloatArray, p: Pt): Boolean {
            fun cross(a: Int, b: Int) =
                (t[2 * b] - t[2 * a]) * (p.y - t[2 * a + 1]) - (t[2 * b + 1] - t[2 * a + 1]) * (p.x - t[2 * a])
            val d = doubleArrayOf(cross(0, 1), cross(1, 2), cross(2, 0))
            return !(d.any { it < 0 } && d.any { it > 0 })
        }

        private fun triangulate(image: Mat, staff: Staff): List<Triangle> {
            val w = image.cols()
            val h = image.rows()
            val source = mutableListOf<Pair<Int, Int>>()
            val target = mutableListOf<Pair<Int, Int>>()
            fun edge(y: Int) = listOf(0 to y, w to y)
            source += edge(0)
            target += edge(0)
            if (h / 6 > 0) {
                var firstOffset = 0.0
                for (y in 2 until h - 2 step h / 6) {
                    val line = mutableListOf<Pair<Int, Int>>()
                    for (x in 2 until w step 80) {
                        val offset = staff.at(x.toDouble())?.y?.get(2) ?: continue
                        if (firstOffset == 0.0) firstOffset = offset
                        val py = y + (offset - firstOffset).toInt()
                        if (x >= 10 && x <= w - 10 && py >= 10 && py <= h - 10) line += x to py
                    }
                    if (line.size <= 2) continue
                    val flat = (line.sumOf { it.second }.toDouble() / line.size).toInt()
                    source += listOf(0 to line.first().second) + line + (w to line.last().second)
                    target += listOf(0 to flat) + line.map { it.first to flat } + (w to flat)
                }
            }
            source += edge(h)
            target += edge(h)

            val left = source.minOf { it.first }
            val top = source.minOf { it.second }
            val subdivision = Subdiv2D(
                Rect(left - 10, top - 10, source.maxOf { it.first } - left + 21, source.maxOf { it.second } - top + 21),
            )
            source.forEach { subdivision.insert(Point(it.first.toDouble(), it.second.toDouble())) }
            val list = MatOfFloat6()
            subdivision.getTriangleList(list)
            val corners = list.toArray()
            list.release()
            fun indexOf(x: Float, y: Float): Int? {
                val i = source.indices.minBy { hypot((source[it].first - x).toDouble(), (source[it].second - y).toDouble()) }
                return i.takeIf { hypot((source[i].first - x).toDouble(), (source[i].second - y).toDouble()) < 1e-3 }
            }
            fun corners(points: List<Pair<Int, Int>>, index: List<Int>) =
                FloatArray(6) { points[index[it / 2]].let { p -> if (it % 2 == 0) p.first else p.second }.toFloat() }
            return (0 until corners.size / 6).mapNotNull { t ->
                val index = (0..2).map { indexOf(corners[6 * t + 2 * it], corners[6 * t + 2 * it + 1]) ?: return@mapNotNull null }
                val src = corners(source, index)
                val dst = corners(target, index)
                if (area(src) < 1e-6 || area(dst) < 1e-6) return@mapNotNull Triangle(src, dst, null, null)
                val matrix = affine(src, dst)
                val inverse = Mat()
                Imgproc.invertAffineTransform(matrix, inverse)
                Triangle(src, dst, DoubleArray(6).also { matrix.get(0, 0, it) }, DoubleArray(6).also { inverse.get(0, 0, it) })
                    .also {
                        matrix.release()
                        inverse.release()
                    }
            }
        }
    }
}

private class Crop(val image: Mat, val left: Int, val top: Int)

private fun crop(image: Mat, region: DoubleArray): Crop {
    fun limitX(x: Double) = pyRound(x).coerceIn(0, image.cols() - 1)
    fun limitY(y: Double) = pyRound(y).coerceIn(0, image.rows() - 1)
    val left = limitX(min(region[0], region[2]))
    val top = limitY(min(region[1], region[3]))
    val right = limitX(max(region[0], region[2]))
    val bottom = limitY(max(region[1], region[3]))
    return Crop(image.submat(top, bottom, left, right), left, top)
}

/** Efface les taches noires collées au bord : souvent le fond de la photo. */
private fun removeDarkSpotsAtEdges(gray: Mat, unitSize: Double) {
    val ink = Mat()
    Imgproc.threshold(gray, ink, 97.0, 255.0, Imgproc.THRESH_BINARY_INV)
    val minSize = 2 * unitSize
    for (contour in findContours(ink)) {
        val points = contour.toMat2f()
        val r = Imgproc.boundingRect(points)
        points.release()
        if (r.width < minSize || r.height < minSize) continue
        val atEdge = r.x == 0 || r.y == 0 || r.x + r.width == gray.cols() || r.y + r.height == gray.rows()
        if (atEdge && Core.mean(ink.submat(r)).`val`[0] >= 127) gray.submat(r).setTo(Scalar(255.0))
    }
    ink.release()
}

/** L'image d'une portée pour le transformer, la portée dans ses coordonnées, et le retour vers la page. */
internal class StaffImage(val image: Mat, val staff: Staff, val toPage: (Pt) -> Pt)

internal fun prepareStaffImage(staff: Staff, page: Mat, regions: StaffRegions): StaffImage {
    val unit = staff.averageUnitSize
    val region = intArrayOf(
        (staff.minX - 2 * unit).toInt(),
        max(staff.minY - 4 * unit, regions.endOfStaffAbove(staff)).toInt(),
        (staff.maxX + 2 * unit).toInt(),
        min(staff.maxY + 4 * unit, regions.startOfStaffBelow(staff)).toInt(),
    )
    val width = region[2] - region[0]
    val height = region[3] - region[1]
    val canvasW: Int
    val canvasH: Int
    if (height.toDouble() / width > Transformer.HEIGHT.toDouble() / Transformer.WIDTH) {
        canvasW = (width.toDouble() / height * Transformer.HEIGHT).toInt()
        canvasH = Transformer.HEIGHT
    } else {
        canvasW = Transformer.WIDTH
        canvasH = (height.toDouble() / width * Transformer.WIDTH).toInt()
    }
    val scaling = canvasH.toDouble() / height
    val scaled = Mat()
    Imgproc.resize(page, scaled, Size((page.cols() * scaling).toInt().toDouble(), (page.rows() * scaling).toInt().toDouble()))
    val pageScaleX = scaled.cols().toDouble() / page.cols()
    val pageScaleY = scaled.rows().toDouble() / page.rows()

    val inner = DoubleArray(4) { Math.rint(region[it] * scaling) }
    val outer = crop(scaled, doubleArrayOf(inner[0] - 10, inner[1] - 50, inner[2] + 10, inner[3] + 50))
    val inOuter = staff.transform { Pt((it.x - outer.left / scaling) * scaling, (it.y - outer.top / scaling) * scaling) }
    val dewarping = Dewarping.of(outer.image, inOuter)
    val straight = dewarping.dewarp(outer.image)
    val tight = crop(
        straight,
        doubleArrayOf(inner[0] - outer.left, inner[1] - outer.top, inner[2] - outer.left, inner[3] - outer.top),
    )
    removeDarkSpotsAtEdges(tight.image, inOuter.averageUnitSize)

    val canvas = Mat(Transformer.HEIGHT, Transformer.WIDTH, CvType.CV_8U, Scalar(255.0))
    val top = (Transformer.HEIGHT - canvasH) / 2
    val content = Mat()
    Imgproc.resize(tight.image, content, Size(canvasW.toDouble(), canvasH.toDouble()))
    content.copyTo(canvas.submat(top, top + canvasH, 0, canvasW))
    val scaleX = canvasW.toDouble() / tight.image.cols()
    val scaleY = canvasH.toDouble() / tight.image.rows()
    listOf(content, tight.image, straight, outer.image, scaled).forEach { it.release() }

    return StaffImage(
        canvas,
        inOuter.transform { p ->
            val q = dewarping.dewarpPoint(p)
            Pt((q.x - tight.left) * scaleX, (q.y - tight.top) * scaleY + top)
        },
        toPage = { p ->
            val q = dewarping.undewarpPoint(Pt(p.x / scaleX + tight.left, (p.y - top) / scaleY + tight.top))
            Pt((q.x + outer.left) / pageScaleX, (q.y + outer.top) / pageScaleY)
        },
    )
}

// Port en Kotlin de homr/bounding_boxes.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import org.opencv.core.Mat
import org.opencv.core.MatOfInt
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.RotatedRect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.tan

// Port de homr/bounding_boxes.py.

/** Un point en coordonnées d'image. */
data class Pt(val x: Double, val y: Double)

/** Contour OpenCV : x0, y0, x1, y1, ... */
internal class Contour(val xy: IntArray) {
    val size get() = xy.size / 2
    fun x(i: Int) = xy[2 * i]
    fun y(i: Int) = xy[2 * i + 1]

    fun toMat2f() = MatOfPoint2f(*Array(size) { Point(x(it).toDouble(), y(it).toDouble()) })

    companion object {
        val NONE = Contour(IntArray(0))

        fun of(mat: MatOfPoint): Contour {
            val data = IntArray(mat.rows() * 2)
            if (data.isNotEmpty()) mat.get(0, 0, data)
            return Contour(data)
        }

        fun concat(parts: List<Contour>): Contour {
            val out = IntArray(parts.sumOf { it.xy.size })
            var at = 0
            for (p in parts) {
                p.xy.copyInto(out, at)
                at += p.xy.size
            }
            return Contour(out)
        }
    }
}

internal data class RRect(val cx: Double, val cy: Double, val w: Double, val h: Double, val angle: Double) {
    fun toCv() = RotatedRect(Point(cx, cy), Size(w, h), angle)

    /** Mêmes calculs en simple précision que `cv::RotatedRect::points`. */
    fun points(): FloatArray {
        val rad = angle.toFloat() * PI / 180.0
        val b = cos(rad).toFloat() * 0.5f
        val a = sin(rad).toFloat() * 0.5f
        val x = cx.toFloat()
        val y = cy.toFloat()
        val fw = w.toFloat()
        val fh = h.toFloat()
        val x0 = x - a * fh - b * fw
        val y0 = y + b * fh - a * fw
        val x1 = x + a * fh - b * fw
        val y1 = y - b * fh - a * fw
        return floatArrayOf(x0, y0, x1, y1, 2 * x - x0, 2 * y - y0, 2 * x - x1, 2 * y - y1)
    }

    companion object {
        fun of(r: RotatedRect) = RRect(r.center.x, r.center.y, r.size.width, r.size.height, r.angle)

        /** Ramène l'angle dans [-45°, 45°]. */
        fun normalized(b: RRect): RRect = when {
            b.angle > 135 -> b.copy(angle = b.angle - 180)
            b.angle < -135 -> b.copy(angle = b.angle + 180)
            b.angle > 45 -> b.copy(w = b.h, h = b.w, angle = b.angle - 90)
            b.angle < -45 -> b.copy(w = b.h, h = b.w, angle = b.angle + 90)
            else -> b
        }
    }
}

internal fun minAreaRect(contour: Contour): RRect {
    val mat = contour.toMat2f()
    return RRect.of(Imgproc.minAreaRect(mat)).also { mat.release() }
}

/** Boîte orientée. L'égalité porte sur la boîte normalisée, comme dans homr. */
internal abstract class AngledBox(raw: RRect, val contour: Contour) {
    val box = RRect.normalized(raw)
    val cx get() = box.cx
    val cy get() = box.cy
    val w get() = box.w
    val h get() = box.h
    val angle get() = box.angle
    val left get() = box.cx - box.w / 2
    val right get() = box.cx + box.w / 2

    /** Polygone en coordonnées entières. */
    abstract val polygon: IntArray

    fun isOverlapping(other: AngledBox): Boolean {
        if (hypot(cx - other.cx, cy - other.cy) > max(w, h) + max(other.w, other.h)) return false
        return doPolygonsOverlap(polygon, other.polygon)
    }

    fun isOverlappingWithAny(others: List<AngledBox>) = others.any { isOverlapping(it) }

    override fun equals(other: Any?) = other is AngledBox && box == other.box
    override fun hashCode() = box.hashCode()
}

internal open class RotatedBox(raw: RRect, contour: Contour) : AngledBox(raw, contour) {
    override val polygon: IntArray by lazy(LazyThreadSafetyMode.NONE) {
        val p = raw.points()
        IntArray(8) { p[it].toInt() }
    }

    fun isIntersecting(other: RotatedBox): Boolean {
        if (hypot(cx - other.cx, cy - other.cy) > max(w, h) + max(other.w, other.h)) return false
        val out = Mat()
        return (Imgproc.rotatedRectangleIntersection(box.toCv(), other.box.toCv(), out) != Imgproc.INTERSECT_NONE)
            .also { out.release() }
    }

    fun moveX(dx: Int) = RotatedBox(box.copy(cx = box.cx + dx), contour)
    fun taller(thickness: Int) = RotatedBox(box.copy(h = box.h + thickness), contour)

    /** Ordonnée de l'axe de la boîte prolongé jusqu'à x. */
    fun centerAt(x: Double) = (x - box.cx) * tan(box.angle / 180 * PI) + box.cy

    fun isOverlappingExtrapolated(other: RotatedBox, unitSize: Double): Boolean {
        val (l, r) = if (cx > other.cx) other to this else this to other
        val centerX = (l.cx + r.cx) * 0.5
        val maxGap = maxLineGapSize(unitSize)
        if (centerX - l.cx - floor(l.w / 2) > maxGap || r.cx - centerX - floor(r.w / 2) > maxGap) return false
        return abs(l.centerAt(centerX) - r.centerAt(centerX)) <= unitSize / 3
    }
}

internal class EllipseBox(private val raw: RRect, contour: Contour) : AngledBox(raw, contour) {
    override val polygon: IntArray by lazy(LazyThreadSafetyMode.NONE) {
        val pts = MatOfPoint()
        Imgproc.ellipse2Poly(
            Point(raw.cx.toInt().toDouble(), raw.cy.toInt().toDouble()),
            Size((raw.w / 2).toInt().toDouble(), (raw.h / 2).toInt().toDouble()),
            raw.angle.toInt(), 0, 360, 1, pts,
        )
        Contour.of(pts).xy.also { pts.release() }
    }

    fun thicker(thickness: Int) = EllipseBox(box.copy(w = box.w + thickness, h = box.h + thickness), contour)
}

/** Vrai si une arête de [a] sépare strictement les deux polygones convexes : ils ne se touchent alors pas. */
private fun hasSeparatingEdge(a: IntArray, b: IntArray): Boolean {
    val n = a.size / 2
    for (i in 0 until n) {
        val j = (i + 1) % n
        val nx = (a[2 * j + 1] - a[2 * i + 1]).toLong()
        val ny = (a[2 * i] - a[2 * j]).toLong()
        if (nx == 0L && ny == 0L) continue
        var minA = Long.MAX_VALUE
        var maxA = Long.MIN_VALUE
        for (k in 0 until n) {
            val d = nx * a[2 * k] + ny * a[2 * k + 1]
            if (d < minA) minA = d
            if (d > maxA) maxA = d
        }
        var minB = Long.MAX_VALUE
        var maxB = Long.MIN_VALUE
        for (k in 0 until b.size / 2) {
            val d = nx * b[2 * k] + ny * b[2 * k + 1]
            if (d < minB) minB = d
            if (d > maxB) maxB = d
        }
        if (maxA < minB || maxB < minA) return true
    }
    return false
}

private fun doPolygonsOverlap(p1: IntArray, p2: IntArray): Boolean {
    if (hasSeparatingEdge(p1, p2) || hasSeparatingEdge(p2, p1)) return false
    val m1 = Contour(p1).toMat2f()
    val m2 = Contour(p2).toMat2f()
    val out = Mat()
    try {
        if (Imgproc.intersectConvexConvex(m1, m2, out) > 0) return true
        for (i in 0 until p1.size / 2) {
            if (Imgproc.pointPolygonTest(m2, Point(p1[2 * i].toDouble(), p1[2 * i + 1].toDouble()), false) >= 0) return true
        }
        for (i in 0 until p2.size / 2) {
            if (Imgproc.pointPolygonTest(m1, Point(p2[2 * i].toDouble(), p2[2 * i + 1].toDouble()), false) >= 0) return true
        }
        return false
    } finally {
        m1.release()
        m2.release()
        out.release()
    }
}

internal fun findContours(img: Mat, mode: Int = Imgproc.RETR_TREE): List<Contour> {
    val found = ArrayList<MatOfPoint>()
    val hierarchy = Mat()
    Imgproc.findContours(img, found, hierarchy, mode, Imgproc.CHAIN_APPROX_SIMPLE)
    hierarchy.release()
    return found.map { m -> Contour.of(m).also { m.release() } }
}

private fun hasValidSize(b: RRect) = !b.w.isNaN() && !b.h.isNaN() && b.w > 0 && b.h > 0

internal fun createRotatedBoxes(
    img: Mat,
    skipMerging: Boolean = false,
    minSize: Pair<Int, Int>? = null,
    maxSize: Pair<Int, Int>? = null,
): List<RotatedBox> {
    val boxes = findContours(img).mapNotNull { contour ->
        val fit = minAreaRect(contour)
        if (!hasValidSize(fit)) return@mapNotNull null
        val box = RotatedBox(fit, contour)
        if (minSize != null && (box.w < minSize.first || box.h < minSize.second)) return@mapNotNull null
        if (maxSize != null && (box.w > maxSize.first || box.h > maxSize.second)) return@mapNotNull null
        box
    }
    if (skipMerging) return boxes
    return mergeOverlapping(boxes).map { group ->
        val contour = Contour.concat(group.map { it.contour })
        RotatedBox(minAreaRect(contour), contour)
    }
}

internal fun createEllipses(img: Mat, minWidth: Int, minHeight: Int): List<EllipseBox> {
    val boxes = findContours(img).mapNotNull { contour ->
        if (contour.size < 5) return@mapNotNull null // minimum exigé par OpenCV
        val mat = contour.toMat2f()
        val fit = RRect.of(Imgproc.fitEllipse(mat))
        mat.release()
        if (!hasValidSize(fit)) return@mapNotNull null
        EllipseBox(fit, contour).takeIf { it.w >= minWidth && it.h >= minHeight }
    }
    return mergeOverlapping(boxes).map { group ->
        val contour = Contour.concat(group.map { it.contour })
        EllipseBox(minAreaRect(contour), contour)
    }
}

/** Préfiltre rapide : indices des boîtes qui peuvent toucher une boîte donnée. */
internal class TouchFilter(boxes: List<AngledBox>) {
    private val cx = DoubleArray(boxes.size) { boxes[it].cx }
    private val cy = DoubleArray(boxes.size) { boxes[it].cy }
    private val major = DoubleArray(boxes.size) { max(boxes[it].w, boxes[it].h) }

    fun candidates(box: AngledBox, start: Int = 0): List<Int> {
        val limit = max(box.w, box.h) + 1
        val out = ArrayList<Int>()
        for (i in start until cx.size) {
            val dx = cx[i] - box.cx
            val dy = cy[i] - box.cy
            val reach = major[i] + limit
            if (dx * dx + dy * dy <= reach * reach) out.add(i)
        }
        return out
    }
}

private fun <T : AngledBox> mergeOverlapping(boxes: List<T>): List<List<T>> {
    val parent = IntArray(boxes.size) { it }
    val rank = IntArray(boxes.size)
    fun find(x: Int): Int {
        var r = x
        while (parent[r] != r) r = parent[r]
        var c = x
        while (parent[c] != r) c = parent[c].also { parent[c] = r }
        return r
    }
    val filter = TouchFilter(boxes)
    for (i in 0 until boxes.size - 1) {
        for (j in filter.candidates(boxes[i], i + 1)) {
            val a = find(i)
            val b = find(j)
            if (a == b || !boxes[i].isOverlapping(boxes[j])) continue
            when {
                rank[a] > rank[b] -> parent[b] = a
                rank[a] < rank[b] -> parent[a] = b
                else -> {
                    parent[b] = a
                    rank[a]++
                }
            }
        }
    }
    val groups = LinkedHashMap<Int, MutableList<T>>()
    boxes.forEachIndexed { i, box -> groups.getOrPut(find(i)) { mutableListOf() }.add(box) }
    return groups.values.toList()
}

internal fun convexHull(contour: Contour): Contour {
    val pts = MatOfPoint(*Array(contour.size) { Point(contour.x(it).toDouble(), contour.y(it).toDouble()) })
    val idx = MatOfInt()
    Imgproc.convexHull(pts, idx)
    val hull = idx.toArray()
    pts.release()
    idx.release()
    return Contour(IntArray(hull.size * 2) { if (it % 2 == 0) contour.x(hull[it / 2]) else contour.y(hull[it / 2]) })
}

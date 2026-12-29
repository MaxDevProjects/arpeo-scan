// Port en Kotlin de homr/find_peaks.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import kotlin.math.sqrt

// Petites fonctions numériques qui reproduisent le comportement de Python / numpy.

/** `int(round(x))` : arrondi au pair le plus proche. */
internal fun pyRound(x: Double): Int = Math.rint(x).toInt()

internal fun List<Double>.mean(): Double = if (isEmpty()) Double.NaN else sum() / size

internal fun List<Double>.median(): Double {
    if (isEmpty()) return Double.NaN
    val s = sorted()
    val n = s.size
    return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
}

/** Écart type de population, comme `np.std`. */
internal fun List<Double>.std(): Double {
    val m = mean()
    return sqrt(sumOf { (it - m) * (it - m) } / size)
}

/** `np.interp` : interpolation linéaire, constante au-delà des extrémités. */
internal fun interp(x: Double, xs: DoubleArray, ys: DoubleArray): Double {
    if (x <= xs[0]) return ys[0]
    val last = xs.size - 1
    if (x >= xs[last]) return ys[last]
    var lo = 0
    var hi = last
    while (hi - lo > 1) {
        val mid = (lo + hi) ushr 1
        if (xs[mid] <= x) lo = mid else hi = mid
    }
    val dx = xs[hi] - xs[lo]
    if (dx == 0.0) return ys[lo]
    return ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / dx
}

internal fun softmax(logits: FloatArray): FloatArray {
    val max = logits.max()
    val exp = FloatArray(logits.size) { kotlin.math.exp(logits[it] - max) }
    val sum = exp.sum()
    return FloatArray(exp.size) { exp[it] / sum }
}

internal fun argmax(values: FloatArray): Int {
    var best = 0
    for (i in 1 until values.size) if (values[i] > values[best]) best = i
    return best
}

/** Pics d'un signal 1D (hauteur, proéminence, distance), port de homr/find_peaks.py. */
internal fun findPeaks(values: DoubleArray, height: Double, distance: Double, prominence: Double): List<Int> {
    if (values.size < 3) return emptyList()
    val last = values.size - 1
    var peaks = mutableListOf<Int>()
    var i = 1
    while (i < last) {
        if (values[i] >= values[i - 1]) {
            var j = i
            while (j < last && values[j] == values[j + 1]) j++
            if (j < last && values[j] > values[j + 1]) peaks.add((i + j) / 2)
            i = j + 1
        } else {
            i++
        }
    }
    peaks = peaks.filter { values[it] >= height }.toMutableList()
    peaks = peaks.filter { peak ->
        var leftMin = values[peak]
        var k = peak - 1
        while (k >= 0 && values[k] <= values[peak]) leftMin = minOf(leftMin, values[k--])
        var rightMin = values[peak]
        k = peak + 1
        while (k <= last && values[k] <= values[peak]) rightMin = minOf(rightMin, values[k++])
        values[peak] - maxOf(leftMin, rightMin) >= prominence
    }.toMutableList()
    if (peaks.size <= 1) return peaks
    val keep = mutableListOf<Int>()
    for (peak in peaks.sortedBy { values[it] }.reversed()) {
        if (keep.all { kotlin.math.abs(it - peak) >= distance }) keep.add(peak)
    }
    return keep.sorted()
}

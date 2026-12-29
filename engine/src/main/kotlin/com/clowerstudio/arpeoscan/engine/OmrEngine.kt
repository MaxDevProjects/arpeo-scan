// Port en Kotlin de homr/main.py (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import com.clowerstudio.arpeoscan.engine.musicxml.writeScore
import com.clowerstudio.arpeoscan.engine.tab.ScannedSystem
import com.clowerstudio.arpeoscan.engine.tab.TabPage
import com.clowerstudio.arpeoscan.engine.tab.TabReader
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

enum class OmrStep { SEGMENTATION, LAYOUT, READING }

/** La page ne contient aucune portée lisible. */
class NoStaffException : Exception("Aucune portée trouvée")

/**
 * Une note reconnue, à sa place approximative sur l'image d'origine. [measure] : le rang de sa mesure dans le MusicXML,
 * ou -1 si elle n'y est pas.
 */
class RecognizedNote(val x: Float, val y: Float, val isLowerStaff: Boolean, val measure: Int = -1)

/** Une case lue sur une tablature : sa place sur l'image, et l'accord dont elle fait partie. */
class RecognizedFret(val x: Float, val y: Float, val system: Int, val event: Int)

/** Lecture d'une page, à réunir avec les autres dans [OmrEngine.assemble]. */
class PageResult internal constructor(
    internal val parts: List<List<EncodedSymbol>>,
    val systemCount: Int,
    /** Ses lignes de tablature. [parts] est alors la portée imprimée au-dessus, s'il y en a une. */
    val tablature: List<ScannedSystem> = emptyList(),
    val frets: List<RecognizedFret> = emptyList(),
) {
    val isTablature get() = tablature.isNotEmpty()

    /** Les notes de ses portées, une fois la partition écrite. */
    internal fun notes(): List<RecognizedNote> = parts.flatten().filter { it.rhythm.startsWith("note") }.mapNotNull { symbol ->
        symbol.imageCoordinates?.let { RecognizedNote(it.at.x.toFloat(), it.at.y.toFloat(), isLowerPosition(symbol.position), it.measure) }
    }
}

/**
 * Des pages lues, dans l'ordre. [isTablature] : ce sont surtout des tablatures, et [musicXml] n'est que la portée
 * imprimée au-dessus, ou null s'il n'y en a pas. [notes] : pour chaque page, les notes de ses portées.
 */
class ReadScore(val isTablature: Boolean, val musicXml: String?, val pages: List<PageResult>, val notes: List<List<RecognizedNote>>)

/**
 * Reconnaissance optique de partitions : une photo en entrée, du MusicXML en sortie.
 *
 * Port en Kotlin de homr (https://github.com/liebharc/homr, AGPL-3.0). OpenCV doit être chargé avant l'emploi.
 * Les réseaux sont ouverts un par un pour limiter la mémoire ; une instance ne sert qu'à un fil d'exécution à la fois.
 */
class OmrEngine(private val models: ModelSource, private val threads: Int) : AutoCloseable {
    private val transformer = lazy { Transformer(models, threads) }
    private val relations = lazy { StaffRelations(models, threads) }
    private val numbers = lazy { NumberReader(models, threads) }
    private val tabReader = lazy { TabReader(threads) }

    /**
     * Lit une page. [bgr] est une image OpenCV 8 bits à 3 canaux ; elle n'est pas modifiée.
     * [asNotation] : n'y chercher que des portées, même si elle semble montrer des tablatures.
     * [checkCancelled] est appelé souvent et peut lancer une exception pour arrêter.
     */
    fun readPage(
        bgr: Mat,
        asNotation: Boolean = false,
        checkCancelled: () -> Unit = {},
        progress: (OmrStep, Double) -> Unit = { _, _ -> },
    ): PageResult {
        require(bgr.type() == CvType.CV_8UC3) { "Image BGR 8 bits attendue" }
        val cropped = autocrop(bgr)
        val resized = resizeToTargetWidth(cropped.image)
        val scaleX = resized.cols().toDouble() / cropped.image.cols()
        val scaleY = resized.rows().toDouble() / cropped.image.rows()
        if (cropped.image !== resized && cropped.image !== bgr) cropped.image.release()
        val pageToInput = { p: Pt -> Pt(p.x / scaleX + cropped.left, p.y / scaleY + cropped.top) }

        progress(OmrStep.SEGMENTATION, 0.0)
        val tablature = if (asNotation) null else TabPage.read(resized, tabReader.value, checkCancelled)
        val page = tablature?.withoutTabs ?: resized
        val gray = applyClahe(page)
        if (page !== resized) page.release()
        if (resized !== bgr) resized.release()
        if (tablature == null) return readNotation(gray, pageToInput, checkCancelled, progress)
        val frets = tablature.tabs.flatMapIndexed { system, tab ->
            tab.places().map { (at, event) -> pageToInput(at).let { RecognizedFret(it.x.toFloat(), it.y.toFloat(), system, event) } }
        }
        val notation = if (!tablature.hasNotation) emptyList() else try {
            readNotation(gray, pageToInput, checkCancelled, progress).parts
        } catch (_: NoStaffException) {
            emptyList() // la tablature se lit aussi sans la portée
        }
        return PageResult(notation, tablature.tabs.size, tablature.tabs.map { it.system }, frets)
    }

    /** Lit les portées de cinq lignes. [gray] est libérée. */
    private fun readNotation(gray: Mat, pageToInput: (Pt) -> Pt, checkCancelled: () -> Unit, progress: (OmrStep, Double) -> Unit): PageResult {
        val predictions = segment(gray, checkCancelled) { progress(OmrStep.SEGMENTATION, it) }
        progress(OmrStep.LAYOUT, 0.0)
        try {
            val staffs = findStaffs(predictions)
            checkCancelled()
            val systems = repairSystems(relations.value.group(predictions, staffs))
            progress(OmrStep.READING, 0.0)
            val parts = readStaffs(
                systems, predictions.page, transformer.value, numbers.value,
                pageToInput, checkCancelled,
            ) { done, total -> progress(OmrStep.READING, done.toDouble() / total) }
            if (parts.all { it.isEmpty() }) throw NoStaffException()
            return PageResult(parts, systems.size)
        } finally {
            predictions.release()
        }
    }

    private fun segment(gray: Mat, checkCancelled: () -> Unit, progress: (Double) -> Unit): Predictions = Segmentation(models, threads).use { segmentation ->
        filterNoise(
            segmentation.run(gray) {
                checkCancelled()
                progress(it)
            },
        ).withStrongerStaff()
    }

    /** Vrai si [bgr] montre une portée ou une tablature, sans la lire : bien plus rapide que [readPage]. */
    fun hasStaves(bgr: Mat, checkCancelled: () -> Unit = {}): Boolean {
        val cropped = autocrop(bgr).image
        val resized = resizeToTargetWidth(cropped)
        if (cropped !== resized && cropped !== bgr) cropped.release()
        val tablature = TabPage.read(resized, tabReader.value, checkCancelled)
        tablature?.withoutTabs?.release()
        val gray = if (tablature == null) applyClahe(resized) else null
        if (resized !== bgr) resized.release()
        if (gray == null) return true
        val predictions = segment(gray, checkCancelled) {}
        return try {
            findStaffs(predictions).isNotEmpty()
        } catch (_: NoStaffException) {
            false
        } finally {
            predictions.release()
        }
    }

    override fun close() {
        if (transformer.isInitialized()) transformer.value.close()
        if (relations.isInitialized()) relations.value.close()
        if (numbers.isInitialized()) numbers.value.close()
        if (tabReader.isInitialized()) tabReader.value.close()
    }

    companion object {
        /** Réunit les pages, dans l'ordre : une tablature si la plupart des pages en sont. À égalité, les lignes les départagent. */
        fun assemble(pages: List<PageResult>): ReadScore {
            val (tabs, others) = pages.partition { it.isTablature }
            val isTablature = if (tabs.size != others.size) tabs.size > others.size else tabs.sumOf { it.systemCount } > others.sumOf { it.systemCount }
            val parts = (if (isTablature) pages.filter { it.isTablature } else pages).map { it.parts }.filter { it.isNotEmpty() }
            val musicXml = if (isTablature && parts.isEmpty()) null else writeScore(parts)
            return ReadScore(isTablature, musicXml, pages, pages.map { it.notes() })
        }
    }
}

private fun Predictions.withStrongerStaff(): Predictions {
    val stronger = makeLinesStronger(staff, 1, 2)
    staff.release()
    return Predictions(page, notehead, symbols, stronger, clefsKeys, stemsRest)
}

private fun findStaffs(p: Predictions): List<Staff> {
    val noteheads = createEllipses(p.notehead, 4, 4)
    val fragments = breakWideFragments(createRotatedBoxes(p.staff, skipMerging = true, minSize = 5 to 1, maxSize = 10000 to 100))
    val clefsKeys = createRotatedBoxes(p.clefsKeys, minSize = 20 to 40, maxSize = 1000 to 1000)
    val stems = createRotatedBoxes(p.stemsRest)
    val barLineImage = Mat()
    Imgproc.dilate(p.stemsRest, barLineImage, Mat.ones(5, 3, CvType.CV_8U))
    val verticals = createRotatedBoxes(barLineImage, skipMerging = true, minSize = 1 to 5)
    barLineImage.release()

    val notes = combineNoteheadsWithStems(noteheads, stems)
    val noteHeight = if (notes.isNotEmpty()) notes.map { it.notehead.h }.median()
    else estimateUnitSizeFromClefs(fragments, clefsKeys) ?: throw NoStaffException()
    val heads = TouchTest(notes.map { it.notehead })
    val noteStems = TouchTest(notes.mapNotNull { it.stem })
    val barLines = detectBarLines(verticals.filter { !heads.touches(it) && !noteStems.touches(it) }, noteHeight)
    val staffs = detectStaffs(p.staff, p.symbols, fragments, clefsKeys, barLines)
    if (staffs.isEmpty()) throw NoStaffException()
    addBarLinesToStaffs(staffs, barLines)
    return staffs
}

private class TouchTest(private val boxes: List<AngledBox>) {
    private val filter = TouchFilter(boxes)
    fun touches(box: AngledBox) = filter.candidates(box).any { box.isOverlapping(boxes[it]) }
}

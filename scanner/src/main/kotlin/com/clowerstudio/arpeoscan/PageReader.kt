package com.clowerstudio.arpeoscan

import android.os.ParcelFileDescriptor
import com.clowerstudio.arpeoscan.engine.ModelSource
import com.clowerstudio.arpeoscan.engine.NoStaffException
import com.clowerstudio.arpeoscan.engine.OmrEngine
import com.clowerstudio.arpeoscan.engine.OmrStep
import com.clowerstudio.arpeoscan.engine.PageResult
import com.clowerstudio.arpeoscan.engine.ReadingJson
import com.clowerstudio.arpeoscan.engine.text.StaffLines
import com.clowerstudio.arpeoscan.engine.text.TextReader
import org.opencv.android.OpenCVLoader
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel

/** Projette en mémoire les réseaux téléchargés par [ScanData]. */
private class DownloadedModels(private val folder: File) : ModelSource {
    override fun open(name: String): MappedByteBuffer =
        FileInputStream(File(folder, name)).use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.channel.size()) }
}

/** Répond aux trois demandes du protocole. Ne sert qu'à un fil d'exécution à la fois. */
internal class PageReader(folder: File) : AutoCloseable {
    private val models = DownloadedModels(folder)

    /** Gardé d'une page à l'autre d'une même feuille, puis fermé pour laisser sa mémoire aux portées. */
    private var text: TextReader? = null

    /** Le texte de [page] en JSON, ou null si elle montre une portée. */
    fun readText(page: ParcelFileDescriptor, evenWithStaves: Boolean, checkCancelled: () -> Unit): String? = use(page) { image ->
        if (!evenWithStaves && StaffLines.isIn(image)) return@use null
        val reader = text ?: TextReader(models, THREADS).also { text = it }
        ReadingJson.of(reader.read(image, checkCancelled))
    }

    fun hasStaves(page: ParcelFileDescriptor, checkCancelled: () -> Unit): Boolean {
        close()
        return OmrEngine(models, THREADS).use { engine -> use(page) { engine.hasStaves(it, checkCancelled) } }
    }

    /** La musique de [pages] en JSON. [asNotation] : elles ne montrent pas de tablature, quoi qu'il semble. @throws NoStaffException si aucune n'en montre. */
    fun readMusic(pages: List<ParcelFileDescriptor>, asNotation: Boolean, checkCancelled: () -> Unit, progress: (page: Int, step: OmrStep, done: Double) -> Unit): String {
        close()
        val results = ArrayList<PageResult>()
        val read = ArrayList<Int>()
        OmrEngine(models, THREADS).use { engine ->
            pages.forEachIndexed { index, page ->
                checkCancelled()
                try {
                    results += use(page) { image -> engine.readPage(image, asNotation, checkCancelled) { step, done -> progress(index, step, done) } }
                    read += index
                } catch (_: NoStaffException) {
                    // Une couverture ou une page de texte
                }
            }
        }
        if (results.isEmpty()) throw NoStaffException()
        return ReadingJson.of(OmrEngine.assemble(results), read)
    }

    private fun <T> use(page: ParcelFileDescriptor, read: (Mat) -> T): T {
        check(OpenCVLoader.initLocal()) { "OpenCV n'a pas pu être chargé" }
        val bytes = MatOfByte(*FileInputStream(page.fileDescriptor).readBytes())
        val image = Imgcodecs.imdecode(bytes, Imgcodecs.IMREAD_COLOR)
        bytes.release()
        try {
            if (image.empty()) throw IOException("image illisible")
            return read(image)
        } finally {
            image.release()
        }
    }

    override fun close() {
        text?.close()
        text = null
    }

    private companion object {
        /** Les téléphones récents ont quatre cœurs rapides ; les autres ralentiraient l'ensemble. */
        const val THREADS = 4
    }
}

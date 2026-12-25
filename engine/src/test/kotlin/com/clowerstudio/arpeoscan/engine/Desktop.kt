package com.clowerstudio.arpeoscan.engine

import org.bytedeco.javacpp.Loader
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import java.io.File
import java.nio.channels.FileChannel

/** Fait tourner le moteur sur un ordinateur, avec les versions de bureau d'OpenCV et d'ONNX Runtime. */
object Desktop {
    init {
        Loader.load(Class.forName("org.bytedeco.opencv.opencv_java"))
    }

    val models = ModelSource { name ->
        FileChannel.open(File(System.getProperty("models"), name).toPath()).use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }
    }

    fun engine() = OmrEngine(models, threads = Runtime.getRuntime().availableProcessors())

    fun image(path: String): Mat = Imgcodecs.imread(path).also { require(!it.empty()) { "Image illisible : $path" } }
}

/** Lit des images : le MusicXML d'une partition, ou en .json tout ce que le moteur a vu. */
fun main(args: Array<String>) {
    val output = File(args.last())
    val pages = Desktop.engine().use { engine ->
        args.dropLast(1).map { path ->
            val start = System.nanoTime()
            engine.readPage(Desktop.image(path)).also { println("$path : ${it.systemCount} systèmes, ${(System.nanoTime() - start) / 1_000_000} ms") }
        }
    }
    val reading = OmrEngine.assemble(pages)
    output.writeText(if (output.extension == "json") ReadingJson.of(reading, pages.indices.toList()) else reading.musicXml ?: error("Une tablature seule n'a pas de MusicXML : demander un .json"))
}

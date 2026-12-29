// Port en Kotlin de homr/segmentation/inference_segnet.py, homr/transformer/ (https://github.com/liebharc/homr, commit 36cd065)
// Copyright (C) les contributeurs de homr
// Modifié depuis le 24 décembre 2026 par MaxDevProjects : traduit de Python en Kotlin et adapté à Android
// AGPL-3.0 with the homr app permission, voir LICENSE et LICENSE_EXCEPTION.md

package com.clowerstudio.arpeoscan.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.opencv.core.CvType
import org.opencv.core.Mat
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.LongBuffer
import kotlin.math.max
import kotlin.math.min

/** Donne accès aux réseaux : dans l'APK sur Android, dans un dossier sur ordinateur. */
fun interface ModelSource {
    /** Le modèle [name] (l'un de [Models]) en mémoire directe, par exemple un fichier projeté. */
    fun open(name: String): ByteBuffer
}

object Models {
    const val SEGMENTATION = "segmentation.onnx"
    const val ENCODER = "encoder.onnx"
    const val DECODER = "decoder.onnx"
    const val STAFF_RELATIONS = "staff_relations.onnx"
    const val STAFF_PIECES = "staff_pieces.onnx"
    const val NUMBERS = "numbers.onnx"
    const val TEXT_LINES = "text_lines.onnx"
    const val TEXT = "text.onnx"
}

internal val ortEnvironment: OrtEnvironment by lazy { OrtEnvironment.getEnvironment().also { it.setTelemetry(false) } }

private fun openSession(models: ModelSource, name: String, threads: Int): OrtSession =
    OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(threads)
        // Par défaut, les fils tournent à vide en attendant leur tour : autant de chaleur et de batterie pour rien
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        // Sur les processeurs ARM dotés de SME, ces calculs-là faussent les réseaux en entiers 8 bits (onnxruntime 1.32.0)
        options.addConfigEntry("mlas.disable_kleidiai", "1")
        ortEnvironment.createSession(models.open(name), options)
    }

internal fun floatTensor(data: FloatArray, vararg shape: Long): OnnxTensor {
    val buffer = ByteBuffer.allocateDirect(max(4, data.size * 4)).order(ByteOrder.nativeOrder()).asFloatBuffer()
    buffer.put(data)
    buffer.flip()
    return OnnxTensor.createTensor(ortEnvironment, buffer, shape)
}

private fun OnnxTensor.floats(): FloatArray = floatBuffer.let { b -> FloatArray(b.remaining()).also { b.get(it) } }

/** Un petit réseau dont on lit toutes les sorties d'un coup. */
internal class SmallModel(models: ModelSource, name: String, threads: Int) : AutoCloseable {
    private val session = openSession(models, name, threads)

    fun run(vararg inputs: Pair<String, OnnxTensor>): List<FloatArray> {
        try {
            session.run(inputs.toMap()).use { result -> return result.map { (_, v) -> (v as OnnxTensor).floats() } }
        } finally {
            inputs.forEach { it.second.close() }
        }
    }

    override fun close() = session.close()
}

/** Le réseau qui déchiffre une ligne de texte : dans chaque colonne, la lettre la plus probable. */
internal class CharacterModel(models: ModelSource, name: String, threads: Int) : AutoCloseable {
    private val session = openSession(models, name, threads)

    /** La classe de chaque colonne (0 : aucune lettre) et sa probabilité. */
    fun read(strip: OnnxTensor): Pair<IntArray, FloatArray> = strip.use {
        session.run(mapOf("x" to strip)).use { result ->
            val output = result[0] as OnnxTensor
            val (_, columns, count) = output.info.shape.map(Long::toInt)
            val values = output.floatBuffer
            val classes = IntArray(columns)
            val scores = FloatArray(columns)
            // Des millions de valeurs par ligne : les copier d'abord dans un tableau est bien plus rapide que de les demander une à une
            val column = FloatArray(count)
            for (x in 0 until columns) {
                values.get(column)
                classes[x] = argmax(column)
                scores[x] = column[classes[x]]
            }
            classes to scores
        }
    }

    override fun close() = session.close()
}

/** Segmentation de la page (port de homr/segmentation/inference_segnet.py). */
internal class Segmentation(models: ModelSource, threads: Int) : AutoCloseable {
    private val session = openSession(models, Models.SEGMENTATION, threads)

    fun run(page: Mat, progress: (Double) -> Unit): Predictions {
        val h = page.rows()
        val w = page.cols()
        val gray = ByteArray(h * w).also { page.get(0, 0, it) }
        val windows = buildList {
            for (iy in 0 until max(h, WINDOW) step WINDOW) for (ix in 0 until max(w, WINDOW) step WINDOW) {
                add(max(0, min(iy, h - WINDOW)) to max(0, min(ix, w - WINDOW)))
            }
        }
        val sum = ByteArray(h * w)
        val weight = ByteArray(h * w)
        val buffer = ByteBuffer.allocateDirect(BATCH * 3 * WINDOW * WINDOW * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val row = FloatArray(WINDOW)
        var done = 0
        for (batch in windows.chunked(BATCH)) {
            buffer.clear()
            for ((y0, x0) in batch) repeat(3) {
                for (y in y0 until y0 + WINDOW) {
                    for (i in 0 until WINDOW) {
                        val x = x0 + i
                        row[i] = if (y < h && x < w) (gray[y * w + x].toInt() and 255).toFloat() else 255f
                    }
                    buffer.put(row)
                }
            }
            buffer.flip()
            val shape = longArrayOf(batch.size.toLong(), 3, WINDOW.toLong(), WINDOW.toLong())
            OnnxTensor.createTensor(ortEnvironment, buffer, shape).use { input ->
                session.run(mapOf("input" to input)).use { result ->
                    val classes = (result[0] as OnnxTensor).byteBuffer
                    for ((index, window) in batch.withIndex()) {
                        val (y0, x0) = window
                        for (y in y0 until min(h, y0 + WINDOW)) for (x in x0 until min(w, x0 + WINDOW)) {
                            val at = y * w + x
                            sum[at] = (sum[at] + classes.get((index * WINDOW + y - y0) * WINDOW + x - x0)).toByte()
                            weight[at]++
                        }
                    }
                }
            }
            done += batch.size
            progress(done.toDouble() / windows.size)
        }
        val masks = Array(6) { ByteArray(h * w) }
        for (i in sum.indices) {
            val label = sum[i] / max(1, weight[i].toInt())
            if (label in 1..5) masks[label][i] = 1
        }
        fun mat(label: Int) = Mat(h, w, CvType.CV_8U).also { it.put(0, 0, masks[label]) }
        return Predictions(
            page = page, stemsRest = mat(1), notehead = mat(2), clefsKeys = mat(3), staff = mat(4), symbols = mat(5),
        )
    }

    override fun close() = session.close()

    private companion object {
        const val WINDOW = 320
        const val BATCH = 4
    }
}

/** Lecture des symboles d'une portée : encodeur + décodeur autorégressif avec cache. */
internal class Transformer(models: ModelSource, threads: Int) : AutoCloseable {
    private val encoder = openSession(models, Models.ENCODER, threads)
    private val decoder = openSession(models, Models.DECODER, threads)

    fun predict(image: Mat, checkCancelled: () -> Unit): List<EncodedSymbol> {
        val pixels = ByteArray(WIDTH * HEIGHT).also { image.get(0, 0, it) }
        val normalized = FloatArray(pixels.size) { (((pixels[it].toInt() and 255) / 255.0 - 0.7931) / 0.1738).toFloat() }
        floatTensor(normalized, 1, 1, HEIGHT.toLong(), WIDTH.toLong()).use { input ->
            encoder.run(mapOf("input" to input)).use { return decode(it[0] as OnnxTensor, checkCancelled) }
        }
    }

    private fun decode(context: OnnxTensor, checkCancelled: () -> Unit): List<EncodedSymbol> {
        val symbols = mutableListOf<EncodedSymbol>()
        var rhythm = 1L
        var pitch = 0L
        var lift = 0L
        var articulation = 0L
        var slur = 0L
        val dim = context.info.shape[2]
        // Après le premier pas, le décodeur s'appuie sur ses caches : homr ne lui passe plus que la première colonne
        val firstColumn = floatTensor(FloatArray(dim.toInt()).also { context.floatBuffer.get(it) }, 1, 1, dim)
        val emptyCache = List(CACHES) { floatTensor(FloatArray(0), 1, HEADS, 0, HEAD_DIM) }
        var previous: OrtSession.Result? = null
        try {
            for (step in 0 until MAX_LENGTH) {
                checkCancelled()
                val scalars = mapOf(
                    "rhythms" to rhythm, "pitchs" to pitch, "lifts" to lift, "articulations" to articulation, "slurs" to slur,
                ).mapValues { OnnxTensor.createTensor(ortEnvironment, LongBuffer.wrap(longArrayOf(it.value)), longArrayOf(1, 1)) } +
                    ("cache_len" to OnnxTensor.createTensor(ortEnvironment, LongBuffer.wrap(longArrayOf(step.toLong())), longArrayOf(1)))
                val inputs = HashMap<String, OnnxTensor>(scalars)
                inputs["context"] = if (step == 0) context else firstColumn
                for (i in 0 until CACHES) {
                    inputs["cache_in$i"] = previous?.let { it["cache_out$i"].get() as OnnxTensor } ?: emptyCache[i]
                }
                val result = decoder.run(inputs)
                scalars.values.forEach { it.close() }
                previous?.close()
                previous = result

                fun best(name: String) = argmax((result[name].get() as OnnxTensor).floats())
                val r = best("out_rhythms")
                if (r == END) break
                val p = best("out_pitchs")
                val l = best("out_lifts")
                val a = best("out_articulations")
                val s = best("out_slurs")
                val attention = (result["attention"].get() as OnnxTensor).floats()
                symbols.add(
                    EncodedSymbol(
                        Vocabulary.rhythm[r], Vocabulary.pitch[p], Vocabulary.lift[l], Vocabulary.articulation[a],
                        Vocabulary.slur[s], Vocabulary.position[best("out_positions")],
                        Pt(attention[0].toDouble(), attention[1].toDouble()).takeUnless { it.x.isNaN() || it.y.isNaN() },
                    ),
                )
                rhythm = r.toLong()
                pitch = p.toLong()
                lift = l.toLong()
                articulation = a.toLong()
                slur = s.toLong()
            }
        } finally {
            previous?.close()
            emptyCache.forEach { it.close() }
            firstColumn.close()
        }
        return symbols
    }

    override fun close() {
        encoder.close()
        decoder.close()
    }

    companion object {
        const val WIDTH = 1280
        const val HEIGHT = 256
        private const val MAX_LENGTH = 608
        private const val END = 2
        private const val CACHES = 32
        private const val HEADS = 8L
        private const val HEAD_DIM = 64L
    }
}

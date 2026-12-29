import java.net.URI
import java.security.MessageDigest
import java.util.zip.ZipInputStream

plugins {
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.kotlin.jvm) apply false
}

/** Télécharge les réseaux de neurones (environ 205 Mo), trop lourds pour le dépôt, et vérifie leur empreinte. */
abstract class DownloadModels : DefaultTask() {
    /** Nom local -> « adresse de l'archive zip, fin du nom du modèle dans l'archive, empreinte SHA-256 du modèle ». */
    @get:Input
    abstract val models: MapProperty<String, String>

    @get:OutputDirectory
    abstract val directory: DirectoryProperty

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    @TaskAction
    fun download() {
        models.get().forEach { (name, source) ->
            val (archive, suffix, expected) = source.split(" ")
            val target = directory.file(name).get().asFile
            if (target.isFile && sha256(target) == expected) return@forEach
            logger.lifecycle("Téléchargement de $name")
            ZipInputStream(URI(archive).toURL().openStream().buffered()).use { zip ->
                val entry = generateSequence { zip.nextEntry }.firstOrNull { it.name.endsWith(suffix) }
                    ?: throw GradleException("Aucun modèle dans $archive")
                logger.info("Extraction de ${entry.name}")
                target.outputStream().use { zip.copyTo(it) }
            }
            if (sha256(target) != expected) {
                target.delete()
                throw GradleException("Empreinte inattendue pour $name")
            }
        }
    }
}

tasks.register<DownloadModels>("downloadModels") {
    group = "build setup"
    description = "Télécharge et vérifie les modèles ONNX de homr et de PaddleOCR"
    directory = layout.projectDirectory.dir("models")
    fun homr(name: String, sha256: String) = "https://github.com/liebharc/homr/releases/download/onnx_checkpoints/$name.zip .onnx $sha256"
    // RapidOCR publie les réseaux de PaddleOCR au format ONNX dans son paquet Python, une archive zip
    fun paddle(name: String, sha256: String) =
        "https://files.pythonhosted.org/packages/95/6b/9867b4316ef83931a631470c9a79145a4f1206866085363b012b7bf58c75/rapidocr-3.10.1-py3-none-any.whl /$name.onnx $sha256"
    models = mapOf(
        "segmentation.onnx" to homr("segnet_308-3296ccd40960f90ca6ab9c035cca945675d30a0f_argmax", "bece3dd7a4433235fea7807bbd9bfcae6971365d50886de0cc9e3b9527cd9560"),
        "encoder.onnx" to homr("encoder_pytorch_model_617-b37c78a93962ecd3b4d64c17c1e4e9452e695497", "5d3e126bf82659119f043d02e175049fb6caee258d10722655baa2e5dbbc0101"),
        "decoder.onnx" to homr("decoder_pytorch_model_617-b37c78a93962ecd3b4d64c17c1e4e9452e695497", "a9ec701ded132e720807b1d0910bc6ee0677cba1c2807a4d4c82cdf5ba48c691"),
        "staff_relations.onnx" to homr("staff_relations_pdmx2-cc40992a36690003f7ed2bebe197016f19242fa6", "893336b40287303b335b3c9ff9c678316e6f00d95e87973fe12cd0e4d0b2a582"),
        "staff_pieces.onnx" to homr("staff_pieces_h1-165e413e0edb2d8d2486e2bface8f345e6641ec9", "24c77f647cb0f8f01480089c2f43648c7aead76e75d0ab26667445f3e2fd3f65"),
        "numbers.onnx" to homr("numbers_v1", "9631b7de3c1300f1388d1580d1ed455a9bf19bf4c65be68c16da93ee5b4f8f48"),
        "text_lines.onnx" to paddle("PP-OCRv6_det_small", "090f04abcd9d9a7498bc4ebf677e4cb9bdce1fe4197ddb7e529f1ef44e1ff94f"),
        "text.onnx" to paddle("PP-OCRv6_rec_small", "6f327246b50388f3c176ae304bd95767ea6dc0c9ae92153ef8cbe210b3c14884"),
    )
}

/** Ce que l'on télécharge vraiment : les mêmes réseaux, deux fois plus légers. */
abstract class ShrinkModels : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val models: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val directory: DirectoryProperty

    @TaskAction
    fun shrink() = models.forEach { directory.file(it.name).get().asFile.writeBytes(HalfPrecision.shrink(it.readBytes())) }
}

tasks.register<ShrinkModels>("shrinkModels") {
    group = "build setup"
    description = "Range les poids des modèles sur 16 bits"
    dependsOn("downloadModels")
    models.from(fileTree("models") { include("*.onnx") })
    directory = layout.buildDirectory.dir("models")
}

subprojects {
    // Le nom sous lequel une application qui inclut ce dépôt demande ses bibliothèques
    group = "com.clowerstudio.arpeoscan"

    // Les rapports HTML portent le nom des tests, accents compris, que tous les systèmes n'acceptent pas
    tasks.withType<Test>().configureEach { reports.html.required = false }
}

package com.clowerstudio.arpeoscan

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest

/** Ce qui a empêché un téléchargement d'aboutir. */
class ScanDownloadException(val reason: Reason, cause: Throwable? = null) : IOException(reason.name, cause) {
    enum class Reason { /** Pas assez de place : [ScanDownload.missingBytes] dit combien il en faut. */ NO_SPACE, /** Pas d'accès à Internet, ou coupé trop souvent. */ NETWORK, /** Reçu, mais pas ce qui était attendu. */ DAMAGED }
}

/** Télécharge [files] depuis [address] dans [folder], en reprenant ce qui est commencé, et vérifie l'empreinte de chacun. */
class ScanDownload(private val files: List<ScanFile>, private val address: String, private val folder: File, private val retryMillis: Long = 1500) {
    private fun target(file: ScanFile) = File(folder, file.name)

    /** Porte le début de l'empreinte : le reste d'une ancienne version ne se mélange pas à la nouvelle. */
    private fun part(file: ScanFile) = File(folder, "${file.name}.${file.sha256.take(8)}.part")
    private fun mark(file: ScanFile) = File(folder, "${file.name}.${file.sha256.take(8)}.ok")

    private fun has(file: ScanFile) = mark(file).exists() && target(file).length() == file.bytes

    val isReady: Boolean get() = files.all(::has)

    /** Ce qu'il reste à recevoir. */
    val missingBytes: Long get() = files.sumOf { if (has(it)) 0 else it.bytes - part(it).length().coerceAtMost(it.bytes) }

    /**
     * Rend la main quand tout est là. [checkCancelled] est appelé souvent et peut lancer une exception pour arrêter ; ce qui
     * est reçu reste. [onProgress] donne le total déjà là, en octets.
     *
     * @throws ScanDownloadException si ça n'a pas pu se faire.
     */
    fun run(checkCancelled: () -> Unit, onProgress: (Long) -> Unit) {
        folder.mkdirs()
        // Une avance : Android ralentit et refuse des écritures quand il ne reste presque rien
        if (missingBytes > 0 && folder.usableSpace < missingBytes + SPARE_BYTES) throw ScanDownloadException(ScanDownloadException.Reason.NO_SPACE)
        val kept = files.flatMap { listOf(target(it), part(it), mark(it)) }.toSet()
        folder.listFiles().orEmpty().filter { it !in kept }.forEach { it.delete() }
        var before = 0L
        for (file in files) {
            if (!has(file)) fetch(file, checkCancelled) { onProgress(before + it) }
            before += file.bytes
            onProgress(before)
        }
    }

    private fun fetch(file: ScanFile, checkCancelled: () -> Unit, onProgress: (Long) -> Unit) {
        val part = part(file)
        var failures = 0
        var isDamaged = false
        while (true) {
            checkCancelled()
            val had = part.length()
            try {
                if (had != file.bytes) receive(file, part, checkCancelled, onProgress)
                if (sha256(part, checkCancelled) == file.sha256) break
                part.delete()
                // Une fois peut être un accident ; deux fois, ce n'est pas le bon fichier
                if (isDamaged) throw ScanDownloadException(ScanDownloadException.Reason.DAMAGED)
                isDamaged = true
            } catch (e: ScanDownloadException) {
                throw e
            } catch (e: IOException) {
                // Une connexion qui avance un peu à chaque fois finira par y arriver
                failures = if (part.length() > had) 1 else failures + 1
                if (failures >= ATTEMPTS) throw ScanDownloadException(ScanDownloadException.Reason.NETWORK, e)
                val until = System.nanoTime() + retryMillis * failures * 1_000_000
                while (System.nanoTime() < until) {
                    checkCancelled()
                    Thread.sleep(minOf(100, retryMillis))
                }
            }
        }
        mark(file).delete()
        target(file).delete()
        if (!part.renameTo(target(file))) throw ScanDownloadException(ScanDownloadException.Reason.NO_SPACE)
        mark(file).createNewFile()
    }

    private fun receive(file: ScanFile, part: File, checkCancelled: () -> Unit, onProgress: (Long) -> Unit) {
        if (part.length() > file.bytes) part.delete()
        val start = part.length()
        val connection = URI(address + file.name).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MILLIS
            connection.readTimeout = TIMEOUT_MILLIS
            // Compressé, le début déjà reçu ne servirait plus à rien
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (start > 0) connection.setRequestProperty("Range", "bytes=$start-")
            val isResumed = when (val code = connection.responseCode) {
                HttpURLConnection.HTTP_PARTIAL -> true
                HttpURLConnection.HTTP_OK -> false
                else -> throw IOException("réponse $code")
            }
            var received = if (isResumed) start else 0
            FileOutputStream(part, isResumed).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        checkCancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        received += n
                        if (received > file.bytes) break // ce n'est pas lui : l'empreinte le dira
                        onProgress(received)
                    }
                }
                output.fd.sync()
            }
            if (received < file.bytes) throw IOException("coupé à $received octets")
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(file: File, checkCancelled: () -> Unit): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val ATTEMPTS = 4
        const val TIMEOUT_MILLIS = 20_000
        const val SPARE_BYTES = 50_000_000L
    }
}

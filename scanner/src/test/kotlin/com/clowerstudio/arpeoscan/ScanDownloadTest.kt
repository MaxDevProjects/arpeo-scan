package com.clowerstudio.arpeoscan

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import kotlin.random.Random

class ScanDownloadTest {
    @get:Rule val temporary = TemporaryFolder()

    private val contents = mapOf("a.onnx" to Random(1).nextBytes(300_000), "b.onnx" to Random(2).nextBytes(200_000))
    private val files = contents.map { (name, bytes) -> ScanFile(name, bytes.size.toLong(), sha256(bytes)) }
    private val folder by lazy { File(temporary.root, "arpeo-scan") }

    /** Ce que chaque demande a voulu : le nom, et l'octet de départ. */
    private val asked = ArrayList<Pair<String, Int>>()
    private var served = contents
    private var knowsRanges = true

    /** Coupe la connexion après tant d'octets, tant qu'il reste des coupures. */
    private var cuts = 0
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val name = exchange.requestURI.path.substringAfterLast('/')
            val start = exchange.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()?.takeIf { knowsRanges } ?: 0
            asked += name to start
            val body = served.getValue(name).let { it.copyOfRange(start, it.size) }
            exchange.sendResponseHeaders(if (start > 0) 206 else 200, body.size.toLong())
            runCatching {
                if (cuts > 0) {
                    cuts--
                    exchange.responseBody.write(body, 0, minOf(100_000, body.size - 1))
                    exchange.responseBody.flush()
                } else exchange.responseBody.write(body)
            }
            exchange.close()
        }
        start()
    }
    private val download by lazy { ScanDownload(files, "http://127.0.0.1:${server.address.port}/", folder, retryMillis = 1) }

    @After fun stop() = server.stop(0)

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun checkAllThere() {
        assertTrue(download.isReady)
        assertEquals(0, download.missingBytes)
        for ((name, bytes) in contents) assertArrayEquals(bytes, File(folder, name).readBytes())
    }

    @Test fun `tout arrive, et ne se redemande pas`() {
        assertFalse(download.isReady)
        val seen = ArrayList<Long>()
        download.run({}, seen::add)
        checkAllThere()
        assertEquals(seen.sorted(), seen)
        assertEquals(500_000L, seen.last())
        download.run({}, {})
        assertEquals(2, asked.size)
    }

    @Test fun `une connexion coupée reprend là où elle en était`() {
        cuts = 2
        download.run({}, {})
        checkAllThere()
        assertEquals(listOf("a.onnx" to 0, "a.onnx" to 100_000, "a.onnx" to 200_000, "b.onnx" to 0), asked)
    }

    @Test fun `un serveur qui ne sait pas reprendre renvoie tout`() {
        knowsRanges = false
        cuts = 1
        download.run({}, {})
        checkAllThere()
    }

    @Test fun `une annulation garde ce qui est reçu`() {
        assertThrows(CancellationException::class.java) {
            var received = 0L
            download.run({ if (received > 100_000) throw CancellationException() }, { received = it })
        }
        assertFalse(download.isReady)
        assertTrue(download.missingBytes < 400_000)
        download.run({}, {})
        checkAllThere()
    }

    @Test fun `un mauvais fichier n'est jamais gardé`() {
        served = contents + ("b.onnx" to Random(3).nextBytes(200_000))
        val failure = assertThrows(ScanDownloadException::class.java) { download.run({}, {}) }
        assertEquals(ScanDownloadException.Reason.DAMAGED, failure.reason)
        assertFalse(download.isReady)
        assertFalse(File(folder, "b.onnx").exists())
        served = contents
        download.run({}, {})
        checkAllThere()
    }

    @Test fun `sans réseau, on le dit`() {
        server.stop(0)
        val failure = assertThrows(ScanDownloadException::class.java) { download.run({}, {}) }
        assertEquals(ScanDownloadException.Reason.NETWORK, failure.reason)
    }

    @Test fun `une nouvelle version ne redemande que ce qui change`() {
        download.run({}, {})
        asked.clear()
        val newer = Random(4).nextBytes(200_000)
        served = contents + ("b.onnx" to newer)
        val next = ScanDownload(listOf(files[0], ScanFile("b.onnx", 200_000, sha256(newer))), "http://127.0.0.1:${server.address.port}/", folder, retryMillis = 1)
        assertFalse(next.isReady)
        next.run({}, {})
        assertEquals(listOf("b.onnx" to 0), asked)
        assertArrayEquals(newer, File(folder, "b.onnx").readBytes())
    }
}

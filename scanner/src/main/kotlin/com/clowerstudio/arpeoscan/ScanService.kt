package com.clowerstudio.arpeoscan

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.util.Log
import com.clowerstudio.arpeoscan.engine.NoStaffException
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors

/** Le point d'entrée de la lecture : l'application s'y relie, lui confie des images, et reçoit ce qu'elles contiennent. */
class ScanService : Service() {
    /** Une lecture demandée : elle attend son tour, une seule à la fois. */
    private class Request(val id: Int, val client: Messenger, val pages: List<ParcelFileDescriptor>, val result: ParcelFileDescriptor?) {
        @Volatile
        var isCancelled = false

        fun checkCancelled() {
            if (isCancelled) throw CancellationException()
        }

        fun isFrom(other: Messenger?, id: Int) = this.id == id && client == other
    }

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "lecture") }
    private val reader by lazy { PageReader(ScanData.folder(this)) }

    /** Les demandes en attente ou en cours ; seul le fil principal y touche. */
    private val requests = ArrayList<Request>()
    private val main = Handler(Looper.getMainLooper())

    private val incoming = Messenger(Handler(Looper.getMainLooper()) { message ->
        when (message.what) {
            Protocol.CANCEL -> requests.filter { it.isFrom(message.replyTo, message.arg1) }.forEach { it.isCancelled = true }
            Protocol.READ_TEXT, Protocol.FIND_STAVES, Protocol.READ_MUSIC -> accept(message)
        }
        true
    })

    override fun onBind(intent: Intent?) = incoming.binder

    private fun accept(message: Message) {
        val client = message.replyTo ?: return
        val what = message.what
        val data = message.data.apply { classLoader = ParcelFileDescriptor::class.java.classLoader }
        val request = Request(message.arg1, client, data.files(Protocol.PAGES), data.files(Protocol.RESULT).firstOrNull())
        val evenWithStaves = data.getBoolean(Protocol.EVEN_WITH_STAVES)
        val asNotation = data.getBoolean(Protocol.AS_NOTATION)
        requests += request
        worker.execute {
            val answer = try {
                Protocol.DONE to answer(what, request, evenWithStaves, asNotation)
            } catch (_: CancellationException) {
                failure(Protocol.CANCELLED)
            } catch (e: NoStaffException) {
                failure(Protocol.NO_STAFF, e.message)
            } catch (e: OutOfMemoryError) {
                Log.e(TAG, "Mémoire insuffisante", e)
                failure(Protocol.OUT_OF_MEMORY)
            } catch (e: Exception) {
                Log.e(TAG, "Échec de la lecture", e)
                failure(Protocol.ERROR, e.message ?: e.javaClass.simpleName)
            }
            (request.pages + listOfNotNull(request.result)).forEach { runCatching { it.close() } }
            main.post { requests -= request }
            send(request, answer.first, answer.second)
        }
    }

    private fun answer(what: Int, request: Request, evenWithStaves: Boolean, asNotation: Boolean): Bundle {
        request.checkCancelled()
        require(request.pages.isNotEmpty()) { "aucune image reçue" }
        val answer = Bundle()
        when (what) {
            Protocol.READ_TEXT -> {
                val text = reader.readText(request.pages.first(), evenWithStaves, request::checkCancelled)
                answer.putBoolean(Protocol.HAS_STAVES, text == null)
                if (text != null) write(request, text)
            }
            Protocol.FIND_STAVES -> answer.putBoolean(Protocol.HAS_STAVES, reader.hasStaves(request.pages.first(), request::checkCancelled))
            Protocol.READ_MUSIC -> write(request, reader.readMusic(request.pages, asNotation, request::checkCancelled) { page, step, done ->
                send(request, Protocol.PROGRESS, Bundle().apply {
                    putInt(Protocol.PAGE, page)
                    putString(Protocol.STEP, step.name)
                    putFloat(Protocol.DONE_PART, done.toFloat())
                })
            })
        }
        return answer
    }

    private fun write(request: Request, json: String) {
        val file = requireNotNull(request.result) { "aucun fichier pour le résultat" }
        ParcelFileDescriptor.AutoCloseOutputStream(file).use { it.write(json.toByteArray()) }
    }

    private fun failure(reason: String, message: String? = null) = Protocol.FAILED to Bundle().apply {
        putString(Protocol.REASON, reason)
        putString(Protocol.MESSAGE, message)
    }

    private fun send(request: Request, what: Int, data: Bundle) {
        try {
            request.client.send(Message.obtain(null, what, request.id, 0).also { it.data = data })
        } catch (_: RemoteException) {
            request.isCancelled = true // plus personne n'attend la réponse
        }
    }

    private fun Bundle.files(key: String): List<ParcelFileDescriptor> =
        if (Build.VERSION.SDK_INT >= 34) getParcelableArrayList(key, ParcelFileDescriptor::class.java).orEmpty()
        else @Suppress("DEPRECATION") getParcelableArrayList<ParcelFileDescriptor>(key).orEmpty()

    /** Plus aucune application n'est reliée. */
    override fun onDestroy() {
        requests.forEach { it.isCancelled = true }
        worker.execute(reader::close)
        worker.shutdown()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "ArpeoScan"
    }
}

package app.hopline.service

import android.os.Handler
import android.os.Looper

/**
 * Process-wide relay from the ride service to the Flutter UI.
 *
 * Events are maps with a "type" key: "status" (latest full state; replayed to each new
 * listener), "alert" (rider lost or returned, or a group signal) and "error". Delivery happens on the main thread.
 */
object StatusHub {
    private val main = Handler(Looper.getMainLooper())
    private var sink: ((Map<String, Any?>) -> Unit)? = null

    @Volatile private var lastStatus: Map<String, Any?> = idleStatus()

    fun attach(listener: (Map<String, Any?>) -> Unit) {
        main.post {
            sink = listener
            listener(lastStatus)
        }
    }

    fun detach() {
        main.post { sink = null }
    }

    fun publishStatus(status: Map<String, Any?>) {
        val event = status + ("type" to "status")
        lastStatus = event
        deliver(event)
    }

    /** [kind] is "lost", "returned" or "signal"; [text] is what to show, as it is also spoken. */
    fun publishAlert(kind: String, riderName: String, text: String) =
        deliver(mapOf("type" to "alert", "kind" to kind, "name" to riderName, "text" to text))

    fun publishError(message: String) = deliver(mapOf("type" to "error", "message" to message))

    fun publishIdle() = publishStatus(idleStatus())

    private fun deliver(event: Map<String, Any?>) {
        main.post { sink?.invoke(event) }
    }

    private fun idleStatus(): Map<String, Any?> = mapOf("type" to "status", "running" to false)
}

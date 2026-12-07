package app.hopline.nearby

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.os.HandlerCompat
import app.hopline.core.transport.Backoff
import app.hopline.core.transport.LinkQuality
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.Transport
import app.hopline.core.transport.TransportListener
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.BandwidthInfo
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionOptions
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import java.util.Random

/**
 * [Transport] over Google Nearby Connections (P2P_CLUSTER: every phone advertises and discovers,
 * many-to-many links over Bluetooth, BLE and Wi-Fi as Play services sees fit).
 *
 * Endpoint info is the public group tag plus a random per-session node nonce. Phones only connect
 * to matching tags; after a key change ([retag]) advertising restarts under the new tag and phones
 * found under the old one are forgotten, so a removed rider's phone is not called back. To avoid simultaneous requests, the side with the lower nonce requests at once
 * and the other only after [FALLBACK_REQUEST_MS]. Failed attempts retry with exponential backoff.
 * Once linked to at least one neighbour, advertising and discovery drop to low-power mode.
 * Nearby's bandwidth ratings (it moves busy links from Bluetooth to Wi-Fi by itself) are passed on
 * as [LinkQuality].
 *
 * Nearby calls back on the main thread, and all state here is confined to it. Listener events
 * are posted to [callbackHandler].
 */
class NearbyTransport(
    context: Context,
    groupTag: ByteArray,
    private val random: Random,
    private val callbackHandler: Handler,
    private val onError: (String) -> Unit,
) : Transport {
    private val client = Nearby.getConnectionsClient(context)
    private val main = Handler(Looper.getMainLooper())
    private var tag = groupTag.copyOf()
    private val nonce = ByteArray(NONCE_SIZE).also(random::nextBytes)
    private val endpointInfo: ByteArray get() = tag + nonce
    private val connected = LinkedHashSet<String>()
    private val pending = HashSet<String>()
    private val discovered = HashMap<String, ByteArray>()
    private val backoffs = HashMap<String, Backoff>()
    private var listener: TransportListener? = null
    private var lowPower = false
    private val token = Any()

    @Volatile override var peers: Set<PeerId> = emptySet()
        private set

    @Volatile override var state: LinkState = LinkState.IDLE
        private set

    override fun start(listener: TransportListener) {
        main.post {
            this.listener = listener
            startRadios(lowPower = false)
            publish()
        }
    }

    override fun stop() {
        main.post {
            listener = null
            main.removeCallbacksAndMessages(token)
            client.stopAdvertising()
            client.stopDiscovery()
            client.stopAllEndpoints()
            connected.clear()
            pending.clear()
            discovered.clear()
            peers = emptySet()
            state = LinkState.IDLE
        }
    }

    override fun send(to: Collection<PeerId>, bytes: ByteArray) {
        val targets = to.filter { it in peers }
        if (targets.isEmpty()) return
        client.sendPayload(targets, Payload.fromBytes(bytes))
            .addOnFailureListener { Log.d(TAG, "send failed: ${it.message}") }
    }

    override fun disconnect(peer: PeerId) {
        main.post {
            discovered.remove(peer)
            backoffs.remove(peer)
            client.disconnectFromEndpoint(peer)
            if (connected.remove(peer)) publish()
        }
    }

    override fun retag(groupTag: ByteArray) {
        val newTag = groupTag.copyOf()
        main.post {
            tag = newTag
            discovered.clear()
            backoffs.clear()
            if (listener != null) startRadios(lowPower)
        }
    }

    private fun startRadios(lowPower: Boolean) {
        this.lowPower = lowPower
        client.stopAdvertising()
        client.stopDiscovery()
        val advertising = AdvertisingOptions.Builder().setStrategy(STRATEGY).setLowPower(lowPower).build()
        client.startAdvertising(endpointInfo, SERVICE_ID, lifecycle, advertising)
            .addOnFailureListener { reportError("advertising", it) }
        val discovery = DiscoveryOptions.Builder().setStrategy(STRATEGY).setLowPower(lowPower).build()
        client.startDiscovery(SERVICE_ID, discoveryCallback, discovery)
            .addOnFailureListener { reportError("discovery", it) }
    }

    private val discoveryCallback = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
            val theirNonce = nonceIfSameGroup(info.endpointInfo) ?: return
            discovered[endpointId] = theirNonce
            val delay = if (compareNonces(nonce, theirNonce) < 0) 0L else FALLBACK_REQUEST_MS
            schedule(delay) { maybeRequest(endpointId) }
        }

        override fun onEndpointLost(endpointId: String) {
            discovered.remove(endpointId)
        }
    }

    private val lifecycle = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            val full = connected.size >= MAX_NEIGHBOURS && endpointId !in connected
            if (nonceIfSameGroup(info.endpointInfo) == null || full) {
                client.rejectConnection(endpointId)
                return
            }
            pending += endpointId
            client.acceptConnection(endpointId, payloadCallback)
                .addOnFailureListener { pending -= endpointId }
        }

        override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
            pending -= endpointId
            if (resolution.status.isSuccess) {
                connected += endpointId
                backoffs.remove(endpointId)
                publish()
            } else {
                retryLater(endpointId)
            }
        }

        override fun onDisconnected(endpointId: String) {
            connected -= endpointId
            publish()
            retryLater(endpointId)
        }

        override fun onBandwidthChanged(endpointId: String, info: BandwidthInfo) {
            val target = listener ?: return
            val quality = qualityOf(info.quality)
            callbackHandler.post { target.onLinkQuality(endpointId, quality) }
        }
    }

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            val target = listener ?: return
            callbackHandler.post { target.onReceive(endpointId, bytes) }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    private fun maybeRequest(endpointId: String) {
        if (listener == null || endpointId in connected || endpointId in pending) return
        if (endpointId !in discovered || connected.size >= MAX_NEIGHBOURS) return
        pending += endpointId
        val options = ConnectionOptions.Builder().setLowPower(lowPower).build()
        client.requestConnection(endpointInfo, endpointId, lifecycle, options)
            .addOnFailureListener {
                pending -= endpointId
                retryLater(endpointId)
            }
    }

    private fun retryLater(endpointId: String) {
        if (endpointId !in discovered) return
        val backoff = backoffs.getOrPut(endpointId) { Backoff(random) }
        schedule(backoff.nextDelayMs()) { maybeRequest(endpointId) }
    }

    private fun publish() {
        val target = listener ?: return
        val snapshot = connected.toSet()
        val newState = if (snapshot.isEmpty()) LinkState.SEARCHING else LinkState.CONNECTED
        peers = snapshot
        state = newState
        if (snapshot.isNotEmpty() != lowPower) startRadios(lowPower = snapshot.isNotEmpty())
        callbackHandler.post {
            target.onPeersChanged(snapshot)
            target.onStateChanged(newState)
        }
    }

    private fun nonceIfSameGroup(info: ByteArray?): ByteArray? {
        if (info == null || info.size != tag.size + NONCE_SIZE) return null
        if (!info.copyOfRange(0, tag.size).contentEquals(tag)) return null
        return info.copyOfRange(tag.size, info.size)
    }

    private fun schedule(delayMs: Long, action: () -> Unit) {
        HandlerCompat.postDelayed(main, action, token, delayMs)
    }

    private fun reportError(what: String, error: Exception) {
        Log.w(TAG, "$what failed", error)
        onError("Nearby $what failed: ${error.message}")
    }

    private companion object {
        const val TAG = "HoplineNearby"
        const val SERVICE_ID = "app.hopline.intercom"
        const val NONCE_SIZE = 8
        const val MAX_NEIGHBOURS = 4
        const val FALLBACK_REQUEST_MS = 3_000L
        val STRATEGY: Strategy = Strategy.P2P_CLUSTER

        fun qualityOf(quality: Int): LinkQuality = when (quality) {
            BandwidthInfo.Quality.LOW -> LinkQuality.LOW
            BandwidthInfo.Quality.MEDIUM -> LinkQuality.MEDIUM
            BandwidthInfo.Quality.HIGH -> LinkQuality.HIGH
            else -> LinkQuality.UNKNOWN
        }

        fun compareNonces(a: ByteArray, b: ByteArray): Int {
            for (i in a.indices) {
                val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (diff != 0) return diff
            }
            return 0
        }
    }
}

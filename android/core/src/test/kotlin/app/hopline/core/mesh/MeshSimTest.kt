package app.hopline.core.mesh

import app.hopline.core.Clock
import app.hopline.core.crypto.Aead
import app.hopline.core.crypto.GroupKeys
import app.hopline.core.crypto.VoiceNonce
import app.hopline.core.packet.Flags
import app.hopline.core.packet.Packet
import app.hopline.core.packet.PacketCodec
import app.hopline.core.packet.PacketHeader
import app.hopline.core.transport.LinkProfile
import app.hopline.core.transport.LinkState
import app.hopline.core.transport.PeerId
import app.hopline.core.transport.SimNetwork
import app.hopline.core.transport.TransportListener
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val SECRET = ByteArray(GroupKeys.SECRET_SIZE) { 3 }
private const val FRAME_MS = 20L
private const val HEARTBEAT_MS = 2000L

/** One simulated phone running a real [MeshRouter] over a [SimNetwork] node. */
private class Rider(
    private val net: SimNetwork,
    val id: PeerId,
    val sender: Int,
    private val wallClock: Clock = net,
) : MeshListener {
    val voice = mutableListOf<VoiceFrame>()
    val heartbeatDistance = HashMap<Int, Int>()
    val skews = mutableListOf<Long>()
    val otherControl = mutableListOf<ControlMessage>()
    val foreignVersions = mutableListOf<Int>()
    var router = newRouter(bootId = 1, seed = sender.toLong())

    fun restart(bootId: Long) {
        router.stop()
        router = newRouter(bootId, seed = sender * 1000L + bootId)
        router.start()
    }

    fun heartbeat() = router.broadcast(ControlMessage.Heartbeat(router.epochs, id, 90, emptyList()))

    fun heardFrom(other: Rider) = voice.filter { it.sender == other.sender }

    override fun onVoice(frame: VoiceFrame) {
        voice += frame
    }

    override fun onControl(sender: Int, distance: Int, via: PeerId, message: ControlMessage) {
        if (message is ControlMessage.Heartbeat) heartbeatDistance[sender] = distance else otherControl += message
    }

    override fun onVersionMismatch(version: Int) {
        foreignVersions += version
    }

    override fun onNeighboursChanged(peers: Set<PeerId>) = Unit

    override fun onLinkStateChanged(state: LinkState) = Unit

    override fun onSenderIdCollision() = Unit

    override fun onClockSkew(sender: Int, skewMs: Long) {
        skews += skewMs
    }

    private fun newRouter(bootId: Long, seed: Long) =
        MeshRouter(net.node(id), GroupKeys.derive(SECRET), sender, bootId, wallClock, Random(seed), this)
}

/** Records every raw packet a node receives, like an eavesdropper inside the radio mesh. */
private class Sniffer : TransportListener {
    val captured = mutableListOf<ByteArray>()

    override fun onReceive(from: PeerId, bytes: ByteArray) {
        captured += bytes
    }

    override fun onPeersChanged(peers: Set<PeerId>) = Unit

    override fun onStateChanged(state: LinkState) = Unit
}

class MeshSimTest {
    private val net = SimNetwork(seed = 7)

    private fun riders(n: Int) = List(n) { Rider(net, "n${it + 1}", sender = 100 + it) }

    private fun startAndAnnounce(riders: List<Rider>, rounds: Int = 1) {
        riders.forEach { it.router.start() }
        repeat(rounds) {
            riders.forEach { it.heartbeat() }
            net.advanceBy(HEARTBEAT_MS)
        }
    }

    private fun talk(rider: Rider, frames: Int) {
        repeat(frames) { i ->
            net.schedule(i * FRAME_MS) { rider.router.sendVoice("f$i".encodeToByteArray(), lowBitrate = false) }
        }
        net.advanceBy(frames * FRAME_MS + 1000)
    }

    @Test
    fun `five node chain delivers every frame to the far end exactly once`() {
        val r = riders(5)
        net.chain(r.map { it.id })
        startAndAnnounce(r)

        talk(r[0], frames = 50)

        r.drop(1).forEach { rider ->
            val heard = rider.heardFrom(r[0])
            assertEquals(50, heard.size, "${rider.id} frame count")
            assertEquals(50, heard.map { it.seq }.toSet().size, "${rider.id} no duplicates")
        }
        assertEquals(4, r[4].heardFrom(r[0]).first().distance)
        assertEquals(4, r[4].heartbeatDistance[r[0].sender])
    }

    @Test
    fun `a node one hop beyond the limit hears nothing`() {
        val r = riders(6)
        net.chain(r.map { it.id })
        startAndAnnounce(r)

        talk(r[0], frames = 10)

        assertEquals(10, r[4].heardFrom(r[0]).size)
        assertTrue(r[5].heardFrom(r[0]).isEmpty())
        assertTrue(r[0].sender !in r[5].heartbeatDistance)
    }

    @Test
    fun `relays never send a packet back to the neighbour it came from`() {
        val r = riders(3)
        net.chain(r.map { it.id })
        startAndAnnounce(r)
        val backBefore = net.sentCount("n2", "n1")
        val onwardBefore = net.sentCount("n2", "n3")

        talk(r[0], frames = 20)

        assertEquals(backBefore, net.sentCount("n2", "n1"))
        assertEquals(20, net.sentCount("n2", "n3") - onwardBefore)
    }

    @Test
    fun `lossy chain still delivers most frames without duplicates`() {
        val r = riders(5)
        net.chain(r.map { it.id }, LinkProfile(lossRate = 0.1, delayMs = 10, jitterMs = 15))
        startAndAnnounce(r, rounds = 3)

        talk(r[0], frames = 500)

        val heard = r[4].heardFrom(r[0])
        assertEquals(heard.size, heard.map { it.seq }.toSet().size)
        assertTrue(heard.size > 0.55 * 500, "far end got ${heard.size}/500 (expected about 0.9^4)")
    }

    @Test
    fun `full mesh with heavy loss relies on relays and never floods`() {
        val r = riders(5)
        r.forEach { a -> r.forEach { b -> if (a.id < b.id) net.connect(a.id, b.id, LinkProfile(lossRate = 0.2)) } }
        startAndAnnounce(r, rounds = 3)

        talk(r[0], frames = 500)

        r.drop(1).forEach { rider ->
            val heard = rider.heardFrom(r[0])
            assertEquals(heard.size, heard.map { it.seq }.toSet().size)
            assertTrue(heard.size >= 0.95 * 500, "${rider.id} got ${heard.size}/500")
            assertTrue(rider.router.stats.relayed <= 500 + 3 * 5 * 2, "${rider.id} relays bounded")
        }
    }

    @Test
    fun `a duplicate with more hops left is re-forwarded so a slow short path keeps full reach`() {
        val r = riders(4)
        val (s, a, b, x) = r
        val far = List(3) { Rider(net, "t${it + 1}", sender = 200 + it) }
        net.connect(s.id, a.id, LinkProfile(delayMs = 1))
        net.connect(a.id, b.id, LinkProfile(delayMs = 1))
        net.connect(b.id, x.id, LinkProfile(delayMs = 1))
        net.connect(s.id, x.id, LinkProfile(delayMs = 50))
        net.chain(listOf(x.id) + far.map { it.id }, LinkProfile(delayMs = 1))
        startAndAnnounce(r + far, rounds = 2)

        talk(s, frames = 5)

        assertEquals(5, far[1].heardFrom(s).size, "t2 reached via the short path budget")
        far.forEach { assertEquals(5, it.heardFrom(s).map { f -> f.seq }.toSet().size) }
    }

    @Test
    fun `node drops out, returns with a new epoch, and captured old traffic is rejected`() {
        val r = riders(3)
        val (n1, n2, n3) = r
        val eve = Sniffer()
        net.node("eve").start(eve)
        net.chain(r.map { it.id })
        net.connect("n2", "eve")
        startAndAnnounce(r)
        talk(n1, frames = 20)
        assertEquals(20, n3.heardFrom(n1).size)

        net.disconnect("n1", "n2")
        talk(n1, frames = 20)
        assertEquals(20, n3.heardFrom(n1).size, "nothing while n1 is out of range")

        net.connect("n1", "n2")
        n1.restart(bootId = 2)
        n1.heartbeat()
        net.advanceBy(HEARTBEAT_MS)
        talk(n1, frames = 20)
        assertEquals(40, n3.heardFrom(n1).size, "new epoch accepted after return")

        val n2Before = n2.voice.size
        val n3Before = n3.voice.size
        val n2Delivered = n2.router.stats.delivered
        val captured = eve.captured.toList()
        assertTrue(captured.size > 40, "eve captured voice from both boots plus heartbeats")
        captured.forEach { net.node("eve").send(listOf("n2"), it) }
        net.advanceBy(1000)

        assertEquals(n2Before, n2.voice.size, "relay n2 rejected every replayed frame")
        assertEquals(n3Before, n3.voice.size, "nothing replayed reached n3")
        assertEquals(n2Delivered, n2.router.stats.delivered, "no replayed voice or control accepted")
    }

    /** Seals [plain] as group traffic from a phone that is not one of the simulated riders. */
    private fun sealedFromOutsider(header: PacketHeader, key: ByteArray, nonce: ByteArray, plain: ByteArray, prefixNonce: Boolean): ByteArray {
        val sealed = Aead(key).seal(nonce, PacketCodec.aad(header), plain)
        return PacketCodec.encode(Packet(header, if (prefixNonce) nonce + sealed else sealed))
    }

    @Test
    fun `a packet from an older protocol version raises the update warning`() {
        val r = riders(1)
        net.connect("old", r[0].id)
        startAndAnnounce(r)
        net.node("old").start(Sniffer())
        val v1 = PacketCodec.encode(Packet(PacketHeader(PacketCodec.VERSION, 0, 7, 1, 4), ByteArray(40))).also { it[0] = 1 }
        net.node("old").send(listOf(r[0].id), v1)
        net.advanceBy(100)
        assertEquals(listOf(1), r[0].foreignVersions)
    }

    @Test
    fun `control types from newer versions are relayed onward but not handled`() {
        val r = riders(2)
        net.chain(listOf("new", r[0].id, r[1].id, "end"))
        startAndAnnounce(r)
        val end = Sniffer().also { net.node("end").start(it) }
        net.node("new").start(Sniffer())
        val plain = ControlCodec.encode(ControlEnvelope(77L, 1, net.nowMs(), ControlMessage.Ping(0))).also { it[0] = 42 }
        val header = PacketHeader(PacketCodec.VERSION, Flags.CONTROL, 999, 1, PacketCodec.MAX_HOPS)
        val nonce = ByteArray(Aead.NONCE_SIZE) { 1 }
        net.node("new").send(listOf(r[0].id), sealedFromOutsider(header, GroupKeys.derive(SECRET).controlKey, nonce, plain, prefixNonce = true))
        net.advanceBy(100)

        assertTrue(r.all { it.otherControl.isEmpty() })
        assertEquals(1, end.captured.count { PacketCodec.decode(it)?.header?.sender == 999 })
    }

    @Test
    fun `private voice is verified, relayed and delivered flagged for loss accounting`() {
        val r = riders(3)
        net.chain(r.map { it.id } + "end")
        startAndAnnounce(r)
        val end = Sniffer().also { net.node("end").start(it) }
        val epochs = r[0].router.epochs
        val seq = 500
        val flags = Flags.PRIVATE or if (epochs.current == 1) Flags.KEY_PHASE else 0
        val header = PacketHeader(PacketCodec.VERSION, flags, r[0].sender, seq, PacketCodec.MAX_HOPS)
        val nonce = VoiceNonce.build(epochs.epoch(epochs.current), r[0].sender, seq)
        net.node(r[0].id).send(listOf(r[1].id), sealedFromOutsider(header, GroupKeys.derive(SECRET).voiceKey, nonce, ByteArray(30), prefixNonce = false))
        net.advanceBy(100)

        assertEquals(listOf(true, true), r.drop(1).map { rider -> rider.voice.single().isPrivate })
        val atEnd = end.captured.mapNotNull(PacketCodec::decode).filter { it.header.isPrivate }
        assertEquals(listOf(PacketCodec.MAX_HOPS - 2), atEnd.map { it.header.hops }, "relayed by both riders")
    }

    @Test
    fun `control messages from a clock far in the past are rejected`() {
        val stale = Rider(net, "old", sender = 300, wallClock = { net.nowMs() - MeshRouter.MAX_CLOCK_SKEW_MS - 1 })
        val fresh = Rider(net, "new", sender = 301)
        net.connect("old", "new")
        stale.router.start()
        fresh.router.start()

        stale.heartbeat()
        net.advanceBy(100)

        assertTrue(stale.sender !in fresh.heartbeatDistance)
        assertEquals(1L, fresh.router.stats.rejected)
        assertEquals(listOf(-MeshRouter.MAX_CLOCK_SKEW_MS - 1 - LinkProfile().delayMs), fresh.skews, "skew (plus transit) reported for the UI")
    }
}

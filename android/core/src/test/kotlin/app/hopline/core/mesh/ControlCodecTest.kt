package app.hopline.core.mesh

import app.hopline.core.geo.GeoFix
import app.hopline.core.geo.SharedLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlCodecTest {
    private val heartbeat = ControlMessage.Heartbeat(
        epochs = EpochPair(-5, Long.MAX_VALUE, 1),
        name = "Asha",
        batteryPct = 77,
        lossReports = listOf(LossReport(0xFFFE, 12), LossReport(3, 0)),
    )

    @Test
    fun `heartbeat round trips`() {
        val env = ControlEnvelope(bootId = 123456789L, counter = 0xFFFF_FFFEL, sentAtMs = 1_765_000_000_000L, message = heartbeat)
        assertEquals(env, ControlCodec.decode(ControlCodec.encode(env)))
    }

    @Test
    fun `ping, pong and signal round trip`() {
        listOf(ControlMessage.Ping(-1), ControlMessage.Pong(99), ControlMessage.Signal(250)).forEach {
            val env = ControlEnvelope(1, 2, 3, it)
            assertEquals(env, ControlCodec.decode(ControlCodec.encode(env)))
        }
    }

    @Test
    fun `a public key rides next to the location in a heartbeat`() {
        val location = SharedLocation(GeoFix(185_204_000, 738_567_000, 12), 3)
        val key = Bytes(ByteArray(65) { it.toByte() })
        val env = ControlEnvelope(1, 2, 3, heartbeat.copy(location = location, publicKey = key))
        assertEquals(env, ControlCodec.decode(ControlCodec.encode(env)))
    }

    @Test
    fun `the largest key update fits one packet and round trips`() {
        val update = ControlMessage.KeyUpdate(
            removed = List(ControlCodec.MAX_REMOVED) { 0xFFF0 + it },
            nonce = Bytes(ByteArray(ControlCodec.GRANT_NONCE_SIZE) { 7 }),
            grants = List(ControlCodec.MAX_GRANTS) { KeyGrant(it, Bytes(ByteArray(ControlCodec.GRANT_SEALED_SIZE) { b -> b.toByte() })) },
        )
        val env = ControlEnvelope(9, 8, 7, update)
        val bytes = ControlCodec.encode(env)
        assertTrue(bytes.size <= ControlCodec.MAX_PLAIN_SIZE)
        assertEquals(env, ControlCodec.decode(bytes))
        assertNull(ControlCodec.decode(bytes + 0), "trailing bytes")
    }

    @Test
    fun `truncated input is rejected`() {
        val bytes = ControlCodec.encode(ControlEnvelope(1, 2, 3, heartbeat))
        assertNull(ControlCodec.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(ControlCodec.decode(ByteArray(0)))
    }

    @Test
    fun `types from newer versions decode as unsupported so they can be relayed`() {
        val bytes = ControlCodec.encode(ControlEnvelope(1, 2, 3, ControlMessage.Ping(5))).also { it[0] = 42 }
        assertEquals(ControlEnvelope(1, 2, 3, ControlMessage.Unsupported(42)), ControlCodec.decode(bytes))
    }

    @Test
    fun `heartbeat location and sos round trip`() {
        val here = SharedLocation(GeoFix(185_204_000, 738_567_000, 12), ageS = 3)
        listOf(
            heartbeat.copy(location = here),
            ControlMessage.Sos(active = true, location = here),
            ControlMessage.Sos(active = false, location = null),
        ).forEach {
            val env = ControlEnvelope(1, 2, 3, it)
            assertEquals(env, ControlCodec.decode(ControlCodec.encode(env)))
        }
    }

    @Test
    fun `a location extension sits among unknown ones`() {
        val here = SharedLocation(GeoFix(-338_688_000, 1_512_093_000, 5), ageS = 0)
        val bytes = ControlCodec.encode(ControlEnvelope(1, 2, 3, heartbeat.copy(location = here)))
        val withUnknown = bytes + byteArrayOf(99, 2, 7, 7)
        assertEquals(here, (ControlCodec.decode(withUnknown)?.message as ControlMessage.Heartbeat).location)
    }

    @Test
    fun `heartbeat extensions from newer versions are skipped`() {
        val env = ControlEnvelope(1, 2, 3, heartbeat)
        val extended = ControlCodec.encode(env) + byteArrayOf(77, 3, 1, 2, 3, 78, 0)
        assertEquals(env, ControlCodec.decode(extended))
        assertNull(ControlCodec.decode(ControlCodec.encode(env) + byteArrayOf(77, 5, 1)), "truncated extension")
    }

    @Test
    fun `long names are cut on a character boundary`() {
        val name = "€".repeat(20)
        val cut = ControlCodec.truncateUtf8(name, ControlCodec.MAX_NAME_BYTES)
        assertEquals("€".repeat(10), cut.decodeToString())

        val env = ControlEnvelope(1, 1, 1, heartbeat.copy(name = name))
        val decoded = ControlCodec.decode(ControlCodec.encode(env))?.message as ControlMessage.Heartbeat
        assertEquals("€".repeat(10), decoded.name)
    }
}

package app.hopline.core.mesh

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
    fun `ping and pong round trip`() {
        listOf(ControlMessage.Ping(-1), ControlMessage.Pong(99)).forEach {
            val env = ControlEnvelope(1, 2, 3, it)
            assertEquals(env, ControlCodec.decode(ControlCodec.encode(env)))
        }
    }

    @Test
    fun `truncated or unknown input is rejected`() {
        val bytes = ControlCodec.encode(ControlEnvelope(1, 2, 3, heartbeat))
        assertNull(ControlCodec.decode(bytes.copyOf(bytes.size - 1)))
        assertNull(ControlCodec.decode(bytes.copyOf().also { it[0] = 9 }))
        assertNull(ControlCodec.decode(ByteArray(0)))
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

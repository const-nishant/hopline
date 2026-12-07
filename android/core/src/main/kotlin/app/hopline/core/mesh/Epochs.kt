package app.hopline.core.mesh

import java.util.Random

/** The voice nonce inputs chosen for one outgoing frame. */
data class VoiceSlot(val epoch: Long, val keyPhase: Int, val seq: Int)

/**
 * Sender-side epoch and sequence state.
 *
 * Two epoch slots are announced in every heartbeat. Frames use the current slot with seq counting
 * up from 0. When seq would pass 0xFFFF, the sender switches to the other slot, which was
 * announced long before and never used, so a voice nonce never repeats. Halfway through a slot,
 * the idle slot gets a fresh random epoch, about 11 minutes of talk time before it is needed.
 */
class OutboundStream(private val random: Random) {
    private val epochs = longArrayOf(random.nextLong(), random.nextLong())
    private var phase = 0
    private var nextSeq = 0

    val announcement: EpochPair get() = EpochPair(epochs[0], epochs[1], phase)

    fun next(): VoiceSlot {
        if (nextSeq > MAX_SEQ) {
            phase = 1 - phase
            nextSeq = 0
        }
        if (nextSeq == REFRESH_AT) epochs[1 - phase] = random.nextLong()
        return VoiceSlot(epochs[phase], phase, nextSeq++)
    }

    companion object {
        const val MAX_SEQ = 0xFFFF
        const val REFRESH_AT = 0x8000
    }
}

/**
 * Receiver-side record of each sender's announced epochs, each with its own replay window.
 *
 * The caller must only feed it announcements that passed control-plane replay checks.
 */
class EpochBook {
    private class Slot(val epoch: Long) {
        val window = ReplayWindow()
    }

    private val slots = HashMap<Int, Array<Slot?>>()

    /**
     * Records [pair] for [sender]. Returns the slot indices whose epoch changed, so the caller can
     * purge cached state tied to the old epoch.
     */
    fun announce(sender: Int, pair: EpochPair): List<Int> {
        val entry = slots.getOrPut(sender) { arrayOfNulls(2) }
        return (0..1).filter { i ->
            val epoch = pair.epoch(i)
            val changed = entry[i]?.epoch != epoch
            if (changed) entry[i] = Slot(epoch)
            changed
        }
    }

    fun epoch(sender: Int, slot: Int): Long? = slots[sender]?.get(slot)?.epoch

    /** Checks and records [seq] against the replay window of [sender]'s [slot]. */
    fun acceptSeq(sender: Int, slot: Int, seq: Int): Boolean =
        slots[sender]?.get(slot)?.window?.accept(seq.toLong()) ?: false

    fun forget(sender: Int) {
        slots.remove(sender)
    }
}

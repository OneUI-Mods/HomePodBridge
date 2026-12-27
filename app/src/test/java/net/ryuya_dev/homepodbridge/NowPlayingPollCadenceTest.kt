package net.ryuya_dev.homepodbridge

import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingPollCadenceTest {
    @Test
    fun consecutiveMissesBackOffAndStayAtFifteenSeconds() {
        val cadence = NowPlayingPollCadence()

        assertEquals(2_000L, cadence.nextDelayMs(hasSession = false))
        assertEquals(4_000L, cadence.nextDelayMs(hasSession = false))
        assertEquals(8_000L, cadence.nextDelayMs(hasSession = false))
        repeat(3) { assertEquals(15_000L, cadence.nextDelayMs(hasSession = false)) }
    }

    @Test
    fun activeSessionPollsEveryFifteenSecondsAndClearsMisses() {
        for (missCount in 0..4) {
            val cadence = NowPlayingPollCadence()
            repeat(missCount) { cadence.nextDelayMs(hasSession = false) }

            assertEquals(15_000L, cadence.nextDelayMs(hasSession = true))
            assertEquals(15_000L, cadence.nextDelayMs(hasSession = true))
            assertEquals(2_000L, cadence.nextDelayMs(hasSession = false))
        }
    }

    @Test
    fun resetAfterDisconnectRestartsBackoffAtTwoSeconds() {
        val cadence = NowPlayingPollCadence()
        repeat(4) { cadence.nextDelayMs(hasSession = false) }

        cadence.reset()

        assertEquals(2_000L, cadence.nextDelayMs(hasSession = false))
        assertEquals(4_000L, cadence.nextDelayMs(hasSession = false))
    }
}

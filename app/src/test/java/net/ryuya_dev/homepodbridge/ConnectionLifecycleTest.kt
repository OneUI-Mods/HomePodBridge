package net.ryuya_dev.homepodbridge

import org.junit.Assert.*
import org.junit.Test

class ConnectionLifecycleTest {
    @Test
    fun oldOwnerAndUnacknowledgedSenderCannotRaiseVolume() {
        val sent = mutableListOf<Pair<Long, Int>>()
        val cancelled = mutableListOf<Long>()
        val send = { id: Long, value: Int -> sent.add(id to value) }
        val old = CaptureGeneration(1, Any(), cancelled::add) {}
        val next = CaptureGeneration(2, Any(), cancelled::add) {}
        assertTrue(old.bindSender(11))
        assertTrue(old.ready(11))
        assertTrue(old.volume(old.lifetime, 12, send))
        old.close()
        assertFalse(old.volume(old.lifetime, 70, send))
        assertTrue(next.bindSender(12))
        assertFalse(next.volume(next.lifetime, 70, send))
        assertFalse(next.ready(11))
        assertTrue(next.bindSender(13))
        assertFalse(next.ready(12))
        assertFalse(next.volume(next.lifetime, 70, send))
        assertTrue(next.ready(13))
        assertFalse(next.volume(old.lifetime, 70, send))
        assertTrue(next.volume(next.lifetime, 100, send))
        assertEquals(listOf(11L to 12, 13L to 100), sent)
        next.close()
        assertFalse(next.bindSender(14))
        assertEquals(listOf(11L, 13L, 14L), cancelled)
    }

    @Test
    fun delayedOpenReleasesOnlyTheTokenThatStartedIt() {
        val released = mutableListOf<Any>()
        val first = CaptureGeneration(1, Any(), {}, released::add)
        val second = CaptureGeneration(2, Any(), {}, released::add)
        var pipes = 0
        var hal = 0
        first.close()
        assertTrue(second.opened { pipes++ })
        assertFalse(first.opened { pipes++ })
        assertFalse(first.own { hal++ })
        assertEquals(listOf(first.lifetime), released)
        assertEquals(1, pipes)
        assertEquals(1, hal)
        assertTrue(second.own { hal++ })
        second.close()
        second.close()
        assertEquals(listOf(first.lifetime, second.lifetime), released)
        assertEquals(2, pipes)
        assertEquals(2, hal)
    }

    @Test
    fun pipeCloseFailureStillReleasesBinderAndOtherInputsOnce() {
        val token = Any()
        val released = mutableListOf<Any>()
        val generation = CaptureGeneration(1, token, {}, released::add)
        var closes = 0
        assertTrue(generation.own { closes++ })
        assertTrue(generation.opened { throw java.io.IOException() })
        generation.close()
        generation.close()
        assertEquals(listOf(token), released)
        assertEquals(1, closes)
    }

    @Test
    fun volumeChangesDoNotRebuildSpeakersAndStopClearsMissingRoute() {
        var changes = 0
        var volumes = 0
        val observer =
            object : BridgeState.Observer {
                override fun changed() {
                    changes++
                }

                override fun volumeChanged() {
                    volumes++
                }
            }
        val speaker = Receiver("room", "speaker", "localhost", 7000, "id")
        val previous = BridgeState.receivers
        try {
            BridgeState.observe(observer)
            BridgeState.selected = speaker
            BridgeState.connected = true
            BridgeState.receivers = mutableListOf()
            BridgeState.volume = 35
            BridgeState.publishVolume()
            assertEquals(1, changes)
            assertEquals(1, volumes)
            assertEquals(listOf(speaker), BridgeState.receivers)
            BridgeState.endConnection()
            assertEquals(0, BridgeState.volume)
            assertFalse(BridgeState.connected)
            assertTrue(BridgeState.receivers!!.isEmpty())
        } finally {
            BridgeState.remove(observer)
            BridgeState.endConnection()
            BridgeState.receivers = previous
        }
    }

    @Test
    fun startFailureReleasesRecorderBeforeFallback() {
        val events = mutableListOf<String>()
        val result =
            openRecorder(
                create = { rate ->
                    events += "open $rate"
                    rate
                },
                start = { rate -> if (rate == 44100) throw IllegalStateException() else true },
                release = { rate -> events += "release $rate" },
            )
        assertEquals(48000 to 48000, result)
        assertEquals(listOf("open 44100", "release 44100", "open 48000"), events)
        val released = mutableListOf<Int>()
        assertNull(
            openRecorder(
                create = { rate -> if (rate == 44100) throw IllegalArgumentException() else rate },
                start = { false },
                release = released::add,
            ),
        )
        assertEquals(listOf(48000), released)
    }

    @Test
    fun stopTimeoutAndOutOfOrderAcknowledgementsOnlyRemoveTheirOwnRequest() {
        val timers = mutableListOf<Runnable>()
        val stops =
            TransferStops<String> { timer, delay ->
                assertEquals(5000L, delay)
                timers.add(timer)
            }
        val old = stops.begin("room", "first")
        val latest = stops.begin("room", "second")
        assertNotEquals(old.token, latest.token)
        assertNull(stops.finish("room", old.token))
        timers.first().run()
        assertFalse(stops.isEmpty())
        assertEquals("second", stops.finish("room", latest.token))
        assertTrue(stops.isEmpty())
        stops.begin("room", "missing session")
        timers[1].run()
        assertFalse(stops.isEmpty())
        timers.last().run()
        assertTrue(stops.isEmpty())
    }

    @Test
    fun stopCancelsQueuedPlaybackAndEachRequestRunsOnlyOnce() {
        val requests = PlaybackRequests()
        val old = requests.reserve()
        requests.cancel()
        var starts = 0
        requests.startIfCurrent(old) { starts++ }
        assertEquals(0, starts)
        val fresh = requests.reserve()
        repeat(2) { requests.startIfCurrent(fresh) { starts++ } }
        assertEquals(1, starts)
    }
}

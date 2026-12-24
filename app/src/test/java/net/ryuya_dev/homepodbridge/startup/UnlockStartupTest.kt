package net.ryuya_dev.homepodbridge.startup

import org.junit.Assert.assertEquals
import org.junit.Test

class UnlockStartupTest {
    @Test
    fun unlockedHostInstallsImmediatelyWithoutAReceiver() {
        var calls = 0
        UnlockStartup({ true }, { error("No receiver needed") }).run { calls++ }
        assertEquals(1, calls)
    }

    @Test
    fun lockedHostWaitsAndDuplicateSignalsInstallOnlyOnce() {
        var unlocked = false
        var calls = 0
        var disposed = 0
        lateinit var signal: () -> Unit
        UnlockStartup(
                { unlocked },
                { callback ->
                    signal = callback
                    val removeListener: () -> Unit = { disposed++ }
                    removeListener
                },
            )
            .run { calls++ }
        signal()
        assertEquals(0, calls)
        unlocked = true
        signal()
        signal()
        assertEquals(1, calls)
        assertEquals(1, disposed)
    }

    @Test
    fun unlockBetweenCheckAndRegistrationDoesNotLoseStartup() {
        var unlocked = false
        var calls = 0
        var disposed = 0
        UnlockStartup(
                { unlocked },
                {
                    unlocked = true
                    val removeListener: () -> Unit = { disposed++ }
                    removeListener
                },
            )
            .run { calls++ }
        assertEquals(1, calls)
        assertEquals(1, disposed)
    }

    @Test
    fun synchronousSignalDuringRegistrationDisposesTheNewReceiverOnce() {
        var unlocked = false
        var calls = 0
        var disposed = 0
        UnlockStartup(
                { unlocked },
                { callback ->
                    unlocked = true
                    callback()
                    callback()
                    val removeListener: () -> Unit = { disposed++ }
                    removeListener
                },
            )
            .run { calls++ }
        assertEquals(1, calls)
        assertEquals(1, disposed)
    }

    @Test
    fun cancelWhileLockedRemovesReceiverAndSuppressesLateSignal() {
        val host = LockedHost()
        host.handle.cancel()
        assertEquals(1, host.disposed)
        host.unlock()
        assertEquals(0, host.calls)
        assertEquals(1, host.disposed)
    }

    @Test
    fun repeatedCancelRemovesReceiverOnlyOnce() {
        val host = LockedHost()
        host.handle.cancel()
        host.handle.cancel()
        assertEquals(1, host.disposed)
        assertEquals(0, host.calls)
    }

    @Test
    fun cancelAfterUnlockDoesNotDisposeOrInitializeAgain() {
        val host = LockedHost()
        host.unlock()
        assertEquals(1, host.calls)
        assertEquals(1, host.disposed)
        host.handle.cancel()
        assertEquals(1, host.calls)
        assertEquals(1, host.disposed)
    }

    private class LockedHost {
        private var unlocked = false
        private lateinit var signal: () -> Unit
        var calls = 0
        var disposed = 0
        val handle =
            UnlockStartup(
                    isUnlocked = { unlocked },
                    subscribe = { callback ->
                        signal = callback
                        val removeListener: () -> Unit = { disposed++ }
                        removeListener
                    },
                )
                .run { calls++ }

        fun unlock() {
            unlocked = true
            // 解除前に配信が予約されていた通知も再現する。
            signal()
        }
    }
}

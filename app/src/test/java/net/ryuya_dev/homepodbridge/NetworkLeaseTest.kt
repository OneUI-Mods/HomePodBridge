package net.ryuya_dev.homepodbridge

import java.util.concurrent.Executor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkLeaseTest {
    @Test
    fun boundedRestorePropagatesFailureAndStopsOnFirstSuccess() {
        var attempts = 0
        assertFalse(
            NetworkLease.restoreOwnedMode {
                attempts++
                false
            },
        )
        assertEquals(3, attempts)
        attempts = 0
        assertTrue(NetworkLease.restoreOwnedMode { ++attempts == 2 })
        assertEquals(2, attempts)
    }

    @Test
    fun wifiLockPermissionDenialKeepsRootControlAvailable() {
        verifyRootControlAfterWifiLockFailure(SecurityException())
    }

    @Test
    fun wifiLockRuntimeFailureKeepsRootControlAvailable() {
        verifyRootControlAfterWifiLockFailure(RuntimeException())
    }

    private fun verifyRootControlAfterWifiLockFailure(failure: RuntimeException) {
        val commands = mutableListOf<String>()
        var lockAttempts = 0
        val lease =
            NetworkLease(
                requested = true,
                allowRootForceLowLatency = true,
                onWifi = { true },
                createWifiLock = {
                    lockAttempts++
                    throw failure
                },
                acquireRootLowLatency = {
                    commands += "acquire"
                    true
                },
                releaseRootLowLatency = { commands += "release" },
                controlExecutor = Executor { it.run() },
            )
        assertEquals(1, lockAttempts)
        assertEquals(listOf("acquire"), commands)
        assertFalse(lease.isLowLatencySuspended())

        lease.setLowLatencySuspended(true)
        assertTrue(lease.isLowLatencySuspended())
        assertEquals(listOf("acquire", "release"), commands)
        lease.setLowLatencySuspended(false)
        assertFalse(lease.isLowLatencySuspended())
        assertEquals(listOf("acquire", "release", "acquire"), commands)

        lease.close()
        val expected = listOf("acquire", "release", "acquire", "release")
        assertEquals(expected, commands)
        lease.setLowLatencySuspended(true)
        assertFalse(lease.isLowLatencySuspended())
        lease.setLowLatencySuspended(false)
        lease.close()
        assertEquals(expected, commands)
    }
}

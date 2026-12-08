package net.ryuya_dev.homepodbridge

import android.app.ApplicationExitInfo
import org.junit.Assert.*
import org.junit.Test

/** SystemUI CrashGuard の判定・自動解除・手動リセット・直列化のユニットテスト。 */
class SystemUiCrashGuardTest {
    @Test
    fun threeConfirmedCrashesWithinWindowBlockHooks() {
        val state = SystemUiCrashGuardState()
        val fp = "samsung/test/36"

        // 1 回目クラッシュ（REASON_CRASH）
        state.observe(1_000L, 1, 100, 0L, emptyList(), 69, 36L, fp)
        state.arm(100, 1_000L)
        state.observe(
            now = 20_000L,
            currentBoot = 1,
            currentPid = 101,
            requestedResetEpoch = 0L,
            exits = listOf(SystemUiCrashGuardState.ExitRecord(100, 15_000L, ApplicationExitInfo.REASON_CRASH, 0)),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertFalse(state.blocked)
        assertEquals(1, state.crashes.size)

        // 2 回目クラッシュ（REASON_CRASH_NATIVE）
        state.arm(101, 20_000L)
        state.markHealthy(101)
        state.observe(
            now = 100_000L,
            currentBoot = 1,
            currentPid = 102,
            requestedResetEpoch = 0L,
            exits = listOf(
                SystemUiCrashGuardState.ExitRecord(101, 90_000L, ApplicationExitInfo.REASON_CRASH_NATIVE, 11),
            ),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertFalse(state.blocked)
        assertEquals(2, state.crashes.size)

        // 3 回目クラッシュ（フォアグラウンド REASON_ANR）でブロック発動
        state.arm(102, 100_000L)
        state.observe(
            now = 300_000L,
            currentBoot = 1,
            currentPid = 103,
            requestedResetEpoch = 0L,
            exits = listOf(
                SystemUiCrashGuardState.ExitRecord(
                    pid = 102,
                    time = 290_000L,
                    reason = ApplicationExitInfo.REASON_ANR,
                    signal = 0,
                    importance = 100,
                    description = "Input dispatching timed out",
                ),
            ),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertTrue(state.blocked)
        assertEquals(SystemUiCrashGuardState.CAUSE_CRASH_LOOP, state.cause)
        assertEquals(3, state.crashes.size)
    }

    @Test
    fun unreachedHealthyCountsWhenNoBenignExitAndBenignExitsDoNotCount() {
        val state = SystemUiCrashGuardState()
        val fp = "samsung/test/36"

        // 手動再起動 (SIGKILL) は healthy 未到達でもカウントしない
        state.observe(1_000L, 1, 200, 0L, emptyList(), 69, 36L, fp)
        state.arm(200, 1_000L)
        state.observe(
            now = 5_000L,
            currentBoot = 1,
            currentPid = 201,
            requestedResetEpoch = 0L,
            exits = listOf(SystemUiCrashGuardState.ExitRecord(200, 4_000L, ApplicationExitInfo.REASON_SIGNALED, 9)),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertEquals(0, state.crashes.size)

        // 背景 ANR もカウントしない
        state.arm(201, 5_000L)
        state.observe(
            now = 10_000L,
            currentBoot = 1,
            currentPid = 202,
            requestedResetEpoch = 0L,
            exits = listOf(
                SystemUiCrashGuardState.ExitRecord(
                    pid = 201,
                    time = 9_000L,
                    reason = ApplicationExitInfo.REASON_ANR,
                    signal = 0,
                    importance = 230,
                    description = "bg anr: Broadcast",
                ),
            ),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertEquals(0, state.crashes.size)

        // ExitInfo 不在かつ healthy() 未到達が 3 回連続すると抑止発動
        var now = 20_000L
        for (i in 0 until 3) {
            val pid = 300 + i
            state.arm(pid, now)
            now += 5_000L
            state.observe(now, 1, pid + 1, 0L, emptyList(), 69, 36L, fp)
        }
        assertTrue(state.blocked)
        assertEquals(SystemUiCrashGuardState.CAUSE_UNHEALTHY_LOOP, state.cause)
    }

    @Test
    fun healthyProcessWithoutCrashExitAndStaleWindowDoNotBlock() {
        val state = SystemUiCrashGuardState()
        val fp = "samsung/test/36"

        // healthy() 到達済みなら ExitInfo 不在の再起動はカウントしない
        state.observe(1_000L, 1, 400, 0L, emptyList(), 69, 36L, fp)
        state.arm(400, 1_000L)
        assertTrue(state.markHealthy(400))
        state.observe(30_000L, 1, 401, 0L, emptyList(), 69, 36L, fp)
        assertEquals(0, state.crashes.size)

        // 600 秒超の過去クラッシュは窓から失効する
        state.arm(401, 30_000L)
        state.observe(
            now = 40_000L,
            currentBoot = 1,
            currentPid = 402,
            requestedResetEpoch = 0L,
            exits = listOf(SystemUiCrashGuardState.ExitRecord(401, 35_000L, ApplicationExitInfo.REASON_CRASH, 0)),
            currentModuleVersion = 69,
            currentHostVersion = 36L,
            currentFingerprint = fp,
        )
        assertEquals(1, state.crashes.size)
        state.observe(700_000L, 1, 402, 0L, emptyList(), 69, 36L, fp)
        assertEquals(0, state.crashes.size)
        assertFalse(state.blocked)
    }

    @Test
    fun versionFingerprintAndManualResetReleaseSuppression() {
        fun blockedState(): SystemUiCrashGuardState {
            val s = SystemUiCrashGuardState()
            var now = 10_000L
            s.observe(now, 1, 500, 0L, emptyList(), 69, 36L, "fp-a")
            for (i in 0 until 3) {
                val pid = 500 + i
                s.arm(pid, now)
                now += 2_000L
                s.observe(now, 1, pid + 1, 0L, emptyList(), 69, 36L, "fp-a")
            }
            assertTrue(s.blocked)
            return s
        }

        // モジュール更新で自動解除
        val byModule = blockedState()
        byModule.observe(30_000L, 1, 510, 0L, emptyList(), 70, 36L, "fp-a")
        assertFalse(byModule.blocked)
        assertTrue(byModule.crashes.isEmpty())

        // SystemUI 版更新で自動解除
        val byHost = blockedState()
        byHost.observe(30_000L, 1, 510, 0L, emptyList(), 69, 37L, "fp-a")
        assertFalse(byHost.blocked)

        // Build.FINGERPRINT 更新で自動解除
        val byOs = blockedState()
        byOs.observe(30_000L, 1, 510, 0L, emptyList(), 69, 36L, "fp-b")
        assertFalse(byOs.blocked)

        // 手動リセットエポック更新で解除
        val byReset = blockedState()
        byReset.observe(30_000L, 1, 510, 1_000_000L, emptyList(), 69, 36L, "fp-a")
        assertFalse(byReset.blocked)
        assertEquals(1_000_000L, byReset.resetEpoch)
    }

    @Test
    fun encodeDecodeRoundTripAndGuardStoreAutoRelease() {
        val original = SystemUiCrashGuardState().apply {
            blocked = true
            cause = SystemUiCrashGuardState.CAUSE_CRASH_LOOP
            moduleVersion = 69
            hostVersion = 36L
            fingerprint = "samsung/fp/36"
            resetEpoch = 42L
            boot = 7
            lastObserved = 123_456L
            lastStopAt = 123_000L
            armedPid = 999
            armedAt = 120_000L
            armedHealthy = true
            crashes.addAll(listOf(100_000L, 110_000L, 120_000L))
        }
        val restored = SystemUiCrashGuardState.decode(original.encode())
        assertEquals(original.blocked, restored.blocked)
        assertEquals(original.cause, restored.cause)
        assertEquals(original.moduleVersion, restored.moduleVersion)
        assertEquals(original.hostVersion, restored.hostVersion)
        assertEquals(original.fingerprint, restored.fingerprint)
        assertEquals(original.resetEpoch, restored.resetEpoch)
        assertEquals(original.boot, restored.boot)
        assertEquals(original.armedPid, restored.armedPid)
        assertEquals(original.armedHealthy, restored.armedHealthy)
        assertEquals(original.crashes, restored.crashes)

        val status = SystemUiGuardStore.Status(
            blocked = true,
            crashCount = 3,
            cause = SystemUiCrashGuardState.CAUSE_CRASH_LOOP,
            resetEpoch = 10L,
            updatedAt = 500L,
            moduleVersion = 69,
            hostVersion = 36L,
            fingerprint = "fp-a",
        )
        assertFalse(SystemUiGuardStore.shouldAutoRelease(status, 69, 36L, "fp-a"))
        assertTrue(SystemUiGuardStore.shouldAutoRelease(status, 70, 36L, "fp-a"))
        assertTrue(SystemUiGuardStore.shouldAutoRelease(status, 69, 37L, "fp-a"))
        assertTrue(SystemUiGuardStore.shouldAutoRelease(status, 69, 36L, "fp-b"))
        assertEquals(11L, SystemUiGuardStore.nextResetEpoch(10L, 5L))
        assertEquals(100L, SystemUiGuardStore.nextResetEpoch(10L, 100L))
    }
}

package net.ryuya_dev.homepodbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleWifiPolicyTest {
    @Test
    fun screenOnNeverSuspendsEvenDuringLongSilence() {
        val policy = IdleWifiPolicy(15_000L)
        policy.onScreenStateChanged(true, 1_000L)
        assertEquals(-1L, policy.evaluate(true, 120_000L))
        assertFalse(policy.isSuspended())
    }

    @Test
    fun screenOffWithAudioStaysActiveThenSuspendsAfterSilenceTimeout() {
        val policy = IdleWifiPolicy(15_000L)
        policy.onScreenStateChanged(false, 10_000L)
        // 画面オフから 5 秒経過時はまだ低遅延を維持し、残り 10 秒後に再評価
        assertEquals(10_000L, policy.evaluate(false, 15_000L))
        assertFalse(policy.isSuspended())

        // ゲームや音楽など任意の有音 PCM が届くとタイマーが延長される
        policy.onAudioDetected(20_000L)
        assertEquals(10_000L, policy.evaluate(false, 25_000L))
        assertFalse(policy.isSuspended())

        // 最終有音から 14.999 秒はまだ維持
        assertEquals(1L, policy.evaluate(false, 34_999L))
        assertFalse(policy.isSuspended())

        // 最終有音から 15 秒で省電力へ移行
        assertEquals(-1L, policy.evaluate(false, 35_000L))
        assertTrue(policy.isSuspended())
    }

    @Test
    fun screenOnOrBackgroundAudioImmediatelyResumesLowLatency() {
        val policy = IdleWifiPolicy(15_000L)
        policy.onScreenStateChanged(false, 1_000L)
        assertEquals(-1L, policy.evaluate(false, 16_000L))
        assertTrue(policy.isSuspended())

        // 画面点灯で即復帰
        assertFalse(policy.onScreenStateChanged(true, 17_000L))
        assertFalse(policy.isSuspended())

        // 再度画面オフ＋15秒無音で省電力へ
        policy.onScreenStateChanged(false, 20_000L)
        assertEquals(-1L, policy.evaluate(false, 35_000L))
        assertTrue(policy.isSuspended())

        // 画面オフのまま通知音・音楽・ゲーム音などの有音 PCM が来たら即復帰し、再度 15 秒待機する
        assertFalse(policy.onAudioDetected(40_000L))
        assertFalse(policy.isSuspended())
        assertEquals(10_000L, policy.evaluate(false, 45_000L))
        assertFalse(policy.isSuspended())
        assertEquals(-1L, policy.evaluate(false, 55_000L))
        assertTrue(policy.isSuspended())
    }
}

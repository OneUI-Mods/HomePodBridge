package net.ryuya_dev.homepodbridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformanceOptimizationTest {
    @Test
    fun nowPlayingPolicyDeduplicatesSteadyPlaybackButPublishesStateAndSeeks() {
        val policy = NowPlayingPublishPolicy(periodicSyncMs = 30_000L, driftThresholdMs = 2_500L)

        // 初回は必ず送信する
        assertTrue(policy.shouldPublish(1L, playing = true, positionMs = 10_000L, nowElapsedMs = 1_000L))
        policy.recordPublished(1L, playing = true, positionMs = 10_000L, nowElapsedMs = 1_000L)

        // 5秒経過して位置も自然に5秒進んだだけなら再送しない
        assertFalse(policy.shouldPublish(1L, playing = true, positionMs = 15_000L, nowElapsedMs = 6_000L))

        // 2.5秒以上のシークが発生したら即時送信する
        assertTrue(policy.shouldPublish(1L, playing = true, positionMs = 45_000L, nowElapsedMs = 7_000L))
        policy.recordPublished(1L, playing = true, positionMs = 45_000L, nowElapsedMs = 7_000L)

        // 30秒経過した定常再生時は進捗同期として再送する
        assertTrue(policy.shouldPublish(1L, playing = true, positionMs = 75_000L, nowElapsedMs = 37_000L))
        policy.recordPublished(1L, playing = true, positionMs = 75_000L, nowElapsedMs = 37_000L)

        // 一時停止へ遷移したら即時送信し、停止中は位置が変わらない限り再送しない
        assertTrue(policy.shouldPublish(1L, playing = false, positionMs = 76_000L, nowElapsedMs = 38_000L))
        policy.recordPublished(1L, playing = false, positionMs = 76_000L, nowElapsedMs = 38_000L)
        assertFalse(policy.shouldPublish(1L, playing = false, positionMs = 76_000L, nowElapsedMs = 120_000L))

        // 曲変更（metadataRevision変化）は即時送信する
        assertTrue(policy.shouldPublish(2L, playing = false, positionMs = 0L, nowElapsedMs = 121_000L))
    }

    @Test
    fun hasNonZeroPcmDetectsSignalAcrossAlignedAndTrailingFrames() {
        val pcm = ByteBuffer.allocateDirect(20).order(ByteOrder.LITTLE_ENDIAN)
        assertFalse(CaptureService.hasNonZeroPcm(pcm, 20))

        // 8バイト境界の先頭
        pcm.putShort(0, 1)
        assertTrue(CaptureService.hasNonZeroPcm(pcm, 20))
        pcm.putShort(0, 0)

        // 8バイト境界の中間
        pcm.putShort(10, -42)
        assertTrue(CaptureService.hasNonZeroPcm(pcm, 20))
        pcm.putShort(10, 0)

        // 8の倍数でない末尾4バイト（16..19）
        pcm.putShort(18, 7)
        assertTrue(CaptureService.hasNonZeroPcm(pcm, 20))
        assertFalse(CaptureService.hasNonZeroPcm(pcm, 16))
    }

    @Test
    fun bridgeStateTracksTimingObserversAccurately() {
        val routeObserver =
            object : BridgeState.Observer {
                override fun changed() {}
            }
        val uiObserver =
            object : BridgeState.Observer {
                override fun changed() {}

                override fun wantsTimingUpdates(): Boolean = true
            }

        assertFalse(BridgeState.hasTimingObserver())
        BridgeState.observe(routeObserver)
        assertFalse(BridgeState.hasTimingObserver())
        BridgeState.observe(uiObserver)
        assertTrue(BridgeState.hasTimingObserver())
        BridgeState.remove(uiObserver)
        assertFalse(BridgeState.hasTimingObserver())
        BridgeState.remove(uiObserver)
        assertFalse(BridgeState.hasTimingObserver())
        BridgeState.remove(routeObserver)
    }

    @Test
    fun streamSettingsDetectsLowLatencyTargetForPresetAndManual() {
        // 標準・高音質プリセットは非低遅延
        assertFalse(StreamSettings(false, 150, 10, 1500, false).isLowLatencyTarget())
        assertFalse(StreamSettings(false, 150, 10, 1500, false, true).isLowLatencyTarget())

        // 低遅延プリセットは低遅延対象
        assertTrue(StreamSettings(false, 150, 10, 1500, true).isLowLatencyTarget())

        // マニュアルモードでも低遅延パラメータ指定時は1ms待機・FAST要求の対象になる
        val manualLow =
            StreamSettings(true, 0, 2, 50, false)
                .withManualMode(true)
                .withReceiverTiming(ReceiverTiming(true, 45, 50, 35))
        assertTrue(manualLow.isLowLatencyTarget())

        // マニュアルモードで高遅延設定の場合は非低遅延
        val manualSlow =
            StreamSettings(true, 150, 20, 1500, false)
                .withManualMode(true)
                .withReceiverTiming(ReceiverTiming(true, 250, 1500, 1500))
        assertFalse(manualSlow.isLowLatencyTarget())
    }
}

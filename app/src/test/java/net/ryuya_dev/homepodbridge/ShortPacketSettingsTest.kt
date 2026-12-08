package net.ryuya_dev.homepodbridge

import net.ryuya_dev.homepodbridge.halprobe.PhoneTiming
import org.junit.Assert.*
import org.junit.Test

class ShortPacketSettingsTest {
    @Test
    fun defaultAndFallbackPreserveTheNormalPacketSize() {
        // 低遅延プリセットは専用HAL・標準経路ともに既定で88フレーム(2ms)パケットを使用する
        val lowPreset = StreamSettings(true, 0, 2, 50, true).withDedicatedCapture(true)
        assertEquals(88, lowPreset.requestedPacketFrames())
        assertEquals(88, lowPreset.packetFramesForBackend(false))
        // マニュアルモードでは shortAudioPackets が明示指定されない限り 352 フレームを維持する
        val manual = StreamSettings(true, 0, 2, 50, false).withManualMode(true).withDedicatedCapture(true)
        assertEquals(352, manual.requestedPacketFrames())
        val shortPackets = manual.withShortAudioPackets(true)
        assertEquals(88, shortPackets.packetFramesForBackend(true))
        assertEquals(88, shortPackets.packetFramesForBackend(false))
        assertEquals(88, shortPackets.withDedicatedCapture(false).requestedPacketFrames())
        assertEquals(352, shortPackets.withProfile(2).requestedPacketFrames())
        assertEquals(352, shortPackets.withShortAudioPackets(false).requestedPacketFrames())
    }

    @Test
    fun savedPreferenceSurvivesUnrelatedSettingsAndDoesNotChangeTheReserve() {
        val base = StreamSettings(true, 0, 2, 50, true).withDedicatedCapture(true)
        val changed =
            base
                .withShortAudioPackets(true)
                .withWholeDevice(false)
                .withCompression(true)
                .withAdaptiveBuffer(true)
                .withDeviceBuffer(true)
                .withDeviceBufferFrames(928)
                .withReceiverTiming(ReceiverTiming(true, 50, 80, 20))
        assertTrue(changed.shortAudioPackets())
        assertEquals(8, changed.effectiveBufferMs())
        assertTrue(changed.withBuffers(0, 2, 40).withProfile(1).shortAudioPackets())
        assertEquals(
            (base.captureUnitMs()).toDouble(),
            (changed.captureUnitMs()).toDouble(),
            (0.00001).toDouble(),
        )
        assertEquals(20, changed.requestedPresentationMs())
    }

    @Test
    fun oneMillisecondPacketsRemainManualAndSurviveCopies() {
        val settings =
            StreamSettings(true, 0, 2, 35, false)
                .withDedicatedCapture(true)
                .withManualMode(true)
                .withShortAudioPackets(true)
                .withShortPacketFrames(44)
                .withWholeDevice(false)
                .withCompression(true)
                .withAdaptiveBuffer(false)
                .withDeviceBuffer(false)
                .withDeviceBufferFrames(928)
                .withReceiverTiming(ReceiverTiming(true, 45, 50, 35))
                .withShortMixerPeriod(true)
                .withPhoneTiming(PhoneTiming(1, 64))
                .withBuffers(0, 2, 35)
                .withProfile(3)
        assertEquals(44, settings.requestedPacketFrames())
        assertEquals(44, settings.asManual().requestedPacketFrames())
        // 非専用経路では 44 フレーム指定時でも安定した 88 フレーム (2ms) へ正規化される
        assertEquals(88, settings.packetFramesForBackend(false))
        // 低遅延プリセットへ切り替えると既定の88フレームへ正規化される
        assertEquals(88, settings.preset(1).requestedPacketFrames())
        assertEquals(352, settings.withProfile(2).requestedPacketFrames())
        assertThrows(IllegalArgumentException::class.java, { settings.withShortPacketFrames(43) })
    }
}

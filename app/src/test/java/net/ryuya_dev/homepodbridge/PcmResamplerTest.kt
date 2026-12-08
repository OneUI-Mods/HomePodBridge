package net.ryuya_dev.homepodbridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PcmResampler] の 48000 Hz → 44100 Hz 変換精度とブロック境界連続性を検証する。 */
class PcmResamplerTest {
    @Test
    fun fortyEightToFortyFourPointOneProducesExpectedFrameRatio() {
        val resampler = PcmResampler(48000, 44100)
        // 1秒分（48000フレーム）を 480フレーム(10ms) ずつ100回に分けて投入する
        val blockFrames = 480
        val input = ByteBuffer.allocateDirect(blockFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocateDirect(resampler.maxOutputBytes(blockFrames * 4)).order(ByteOrder.LITTLE_ENDIAN)

        var totalOutFrames = 0
        var sampleIndex = 0
        val freq = 1000.0
        for (block in 0 until 100) {
            input.clear()
            for (i in 0 until blockFrames) {
                val sample = (sin(2.0 * PI * freq * sampleIndex / 48000.0) * 16000.0).toInt().toShort()
                input.putShort(sample)
                input.putShort((-sample).toShort())
                sampleIndex++
            }
            val written = resampler.process(input, blockFrames * 4, output)
            assertEquals(0, written % 4)
            totalOutFrames += written / 4
        }

        // 1秒間の変換結果は 44100 フレーム（末尾端数の最大2フレーム以内）になること
        assertTrue("出力フレーム数が想定外: $totalOutFrames", abs(totalOutFrames - 44100) <= 2)
    }

    @Test
    fun constantDcSignalPreservedAcrossBlockBoundaries() {
        val resampler = PcmResampler(48000, 44100)
        val blockFrames = 240
        val input = ByteBuffer.allocateDirect(blockFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val output = ByteBuffer.allocateDirect(resampler.maxOutputBytes(blockFrames * 4)).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until blockFrames) {
            input.putShort(12345)
            input.putShort(-23456)
        }

        for (block in 0 until 10) {
            val written = resampler.process(input, blockFrames * 4, output)
            assertTrue(written > 0)
            var offset = 0
            while (offset < written) {
                assertEquals(12345.toShort(), output.getShort(offset))
                assertEquals((-23456).toShort(), output.getShort(offset + 2))
                offset += 4
            }
        }
    }
}

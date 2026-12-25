package net.ryuya_dev.homepodbridge

import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PcmResampler] の 48000 Hz → 44100 Hz 変換精度とブロック境界連続性を検証する。 */
class PcmResamplerTest {
    @Test
    fun reusesLittleEndianViewWithoutChangingTheInputCursor() {
        val resampler = PcmResampler(48000)
        val input = ByteBuffer.allocateDirect(64).order(ByteOrder.BIG_ENDIAN)
        input.position(3).limit(12)
        val view = resampler.inputView(input)
        val output = ByteBuffer.allocateDirect(resampler.maxOutputBytes(64))
        repeat(50) {
            resampler.process(input, if (it % 2 == 0) 8 else 64, output)
            assertTrue(view === resampler.inputView(input))
            assertEquals(ByteOrder.LITTLE_ENDIAN, view.order())
            assertEquals(3, input.position())
            assertEquals(12, input.limit())
            assertEquals(ByteOrder.BIG_ENDIAN, input.order())
        }
        assertTrue(view !== resampler.inputView(ByteBuffer.allocateDirect(64)))
    }

    @Test
    fun timedPipeReceivesEveryResampledBlockIncludingFractionalFrameCarry() {
        for (blockMs in listOf(2, 3, 7)) {
            val settings = StreamSettings(false, 150, blockMs, 1500)
            val baseBytes = settings.samplesPerRead() * 2
            val capacity = PcmResampler.fallbackReceiveCapacityBytes(blockMs, baseBytes)
            val resampler = PcmResampler(48000, 44100)
            val input = ByteBuffer.allocateDirect(48000 * blockMs / 1000 * 4)
            val output = ByteBuffer.allocateDirect(resampler.maxOutputBytes(input.capacity()))
            assertEquals(output.capacity(), capacity)
            assertEquals(4096, PcmResampler.fallbackReceiveCapacityBytes(blockMs, 4096))

            val blockCount = 128
            val records = ByteBuffer.allocate(blockCount * (16 + output.capacity()))
            val lengths =
                IntArray(blockCount) { index ->
                    val written = resampler.process(input, input.capacity(), output)
                    records.putInt(PcmPipe.MAGIC).putInt(written).putLong(index + 1L).put(output)
                    written
                }

            fun openPipe(): PcmPipe {
                val stream = ByteArrayInputStream(records.array(), 0, records.position())
                return PcmPipe(Channels.newChannel(stream), timed = true)
            }

            // 端数が繰り上がったブロックを従来の固定容量では受信できないことも確認する。
            val firstLarge = lengths.indexOfFirst { it > baseBytes }
            assertTrue(firstLarge >= 0)
            if (blockMs == 2) {
                assertEquals(352, baseBytes)
                assertEquals(356, lengths[firstLarge])
                val oldPipe = openPipe()
                val fixed = ByteBuffer.allocateDirect(baseBytes)
                repeat(firstLarge) { assertEquals(lengths[it], oldPipe.read(fixed)) }
                val error = assertThrows(IOException::class.java) { oldPipe.read(fixed) }
                assertEquals("Invalid PCM block length", error.message)
            }

            val pipe = openPipe()
            val pcm = ByteBuffer.allocateDirect(capacity).order(ByteOrder.LITTLE_ENDIAN)
            for (length in lengths) {
                assertEquals(length, pipe.read(pcm))
                assertEquals(length, pcm.remaining())
            }
            assertEquals(-1, pipe.read(pcm))
        }
    }

    @Test
    fun fortyEightToFortyFourPointOneProducesExpectedFrameRatio() {
        val resampler = PcmResampler(48000, 44100)
        // 1秒分（48000フレーム）を 480フレーム(10ms) ずつ100回に分けて投入する
        val blockFrames = 480
        val input = ByteBuffer.allocateDirect(blockFrames * 4).order(ByteOrder.LITTLE_ENDIAN)
        val output =
            ByteBuffer.allocateDirect(resampler.maxOutputBytes(blockFrames * 4))
                .order(ByteOrder.LITTLE_ENDIAN)

        var totalOutFrames = 0
        var sampleIndex = 0
        val freq = 1000.0
        for (block in 0 until 100) {
            input.clear()
            for (i in 0 until blockFrames) {
                val sample =
                    (sin(2.0 * PI * freq * sampleIndex / 48000.0) * 16000.0).toInt().toShort()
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
        val output =
            ByteBuffer.allocateDirect(resampler.maxOutputBytes(blockFrames * 4))
                .order(ByteOrder.LITTLE_ENDIAN)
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

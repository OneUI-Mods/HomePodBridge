package net.ryuya_dev.homepodbridge

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.ceil
import kotlin.math.max

/**
 * ステレオ 16-bit PCM (リトルエンディアン) を任意のサンプルレートから 44100 Hz へ変換する ゼロアロケーションの連続線形補間リサンプラー。
 *
 * `r_submix` が 48000 Hz 固定の端末（HIDL Audio HAL 等）でキャプチャした PCM を AirPlay 2 標準の 44100 Hz
 * ストリームへ途切れなく供給するために使用する。
 */
internal class PcmResampler(
    private val inputRate: Int,
    private val outputRate: Int = TARGET_RATE,
) {
    private var source: ByteBuffer? = null
    private var view: ByteBuffer? = null

    internal fun inputView(input: ByteBuffer): ByteBuffer {
        if (source !== input) {
            view = input.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            source = input
        }
        return checkNotNull(view)
    }

    private val step: Double = inputRate.toDouble() / outputRate.toDouble()
    private var hasPrevious: Boolean = false
    private var prevLeft: Short = 0
    private var prevRight: Short = 0
    /** 現在の入力ブロック先頭フレームを 0.0 としたときの次の出力サンプル位置。 */
    private var phase: Double = 0.0

    init {
        require(inputRate > 0 && outputRate > 0) { "サンプルレートは正の値である必要があります" }
    }

    /** 指定入力バイト数に対して必要な出力バッファ最大バイト数（4バイト境界）を返す。 */
    fun maxOutputBytes(inputBytes: Int): Int {
        val inputFrames = inputBytes / FRAME_BYTES
        val estimatedFrames =
            ceil((inputFrames + 2).toDouble() * outputRate / inputRate).toInt() + 4
        return estimatedFrames * FRAME_BYTES
    }

    /**
     * [input] の先頭 [inputBytes] バイト（4バイト境界のステレオ S16LE）を変換し、[output] へ書き込む。 戻り値は書き込んだバイト数（常に 4
     * バイトの倍数）。
     */
    fun process(input: ByteBuffer, inputBytes: Int, output: ByteBuffer): Int {
        require(inputBytes >= 0 && inputBytes % FRAME_BYTES == 0) { "入力サイズは4バイト単位である必要があります" }
        val inFrames = inputBytes / FRAME_BYTES
        output.order(ByteOrder.LITTLE_ENDIAN)
        output.clear()
        if (inFrames == 0) {
            output.limit(0)
            return 0
        }
        val inView = inputView(input)
        inView.position(0).limit(inputBytes)

        var outBytes = 0
        val maxOut = output.capacity() - (output.capacity() % FRAME_BYTES)
        var pos = phase

        while (pos < inFrames.toDouble() && outBytes + FRAME_BYTES <= maxOut) {
            val left: Int
            val right: Int
            if (pos < 0.0) {
                // 前ブロック末尾（index = -1）と現ブロック先頭（index = 0）の間を補間する
                val frac = pos + 1.0
                val l0 = if (hasPrevious) prevLeft.toInt() else inView.getShort(0).toInt()
                val r0 = if (hasPrevious) prevRight.toInt() else inView.getShort(2).toInt()
                val l1 = inView.getShort(0).toInt()
                val r1 = inView.getShort(2).toInt()
                left = (l0 + (l1 - l0) * frac).toInt()
                right = (r0 + (r1 - r0) * frac).toInt()
            } else {
                val idx0 = pos.toInt()
                val frac = pos - idx0.toDouble()
                val off0 = idx0 * FRAME_BYTES
                val l0 = inView.getShort(off0).toInt()
                val r0 = inView.getShort(off0 + 2).toInt()
                if (idx0 + 1 < inFrames) {
                    val off1 = (idx0 + 1) * FRAME_BYTES
                    val l1 = inView.getShort(off1).toInt()
                    val r1 = inView.getShort(off1 + 2).toInt()
                    left = (l0 + (l1 - l0) * frac).toInt()
                    right = (r0 + (r1 - r0) * frac).toInt()
                } else {
                    // 最終フレームを超えた端数位置は次ブロック先頭との補間に持ち越す
                    break
                }
            }
            output.putShort(clampShort(left))
            output.putShort(clampShort(right))
            outBytes += FRAME_BYTES
            pos += step
        }

        val lastOff = (inFrames - 1) * FRAME_BYTES
        prevLeft = inView.getShort(lastOff)
        prevRight = inView.getShort(lastOff + 2)
        hasPrevious = true
        // 次ブロック基準の相対位相へ進める（通常 -1.0 <= phase < step）
        phase = pos - inFrames.toDouble()

        output.flip()
        return outBytes
    }

    private fun clampShort(value: Int): Short =
        when {
            value > Short.MAX_VALUE -> Short.MAX_VALUE
            value < Short.MIN_VALUE -> Short.MIN_VALUE
            else -> value.toShort()
        }

    companion object {
        const val TARGET_RATE: Int = 44100
        const val FALLBACK_RATE: Int = 48000
        private const val FRAME_BYTES: Int = 4

        /** 48000 Hz フォールバック時のリサンプリング最大出力を考慮した受信 PCM バッファ容量（バイト）を返す。 */
        fun fallbackReceiveCapacityBytes(blockMs: Int, baseBytes: Int): Int {
            val fallbackInputBytes = max(1, FALLBACK_RATE * blockMs / 1000) * FRAME_BYTES
            val resampledMaxBytes =
                PcmResampler(FALLBACK_RATE, TARGET_RATE).maxOutputBytes(fallbackInputBytes)
            return max(baseBytes, resampledMaxBytes)
        }
    }
}

package net.ryuya_dev.homepodbridge.halprobe

import java.io.DataInputStream
import java.io.DataOutputStream

/** 認証済みソケットで最初の PCM レコードの前に渡す、登録先と確認済みの待ち目標。 */
internal data class HalCaptureReady(val registration: String, val reserveFrames: Int?) {
    fun write(output: DataOutputStream, nonce: String) {
        output.writeInt(MAGIC)
        output.writeUTF(nonce)
        output.writeUTF(registration)
        output.writeInt(reserveFrames ?: 0)
        output.flush()
    }

    companion object {
        private const val MAGIC = 0x48505232

        fun read(
            input: DataInputStream,
            nonce: String,
            target: Int,
            timing: PhoneTiming?,
        ): HalCaptureReady {
            if (input.readInt() != MAGIC || input.readUTF() != nonce)
                throw SecurityException("Capture handshake mismatch")
            val registration = input.readUTF()
            if (!PolicyRegistration.isValid(registration))
                throw SecurityException("Invalid registration")
            val frames = input.readInt()
            // 端末既定値を示す 0 は通常取り込みだけで受け入れ、明示的な変更試験では拒否する。
            if (
                frames != (timing?.reserveFrames ?: target) &&
                    !(frames == 0 && timing == null && target == 800)
            )
                throw SecurityException("Unexpected reserve target")
            return HalCaptureReady(registration, frames.takeIf { it != 0 })
        }
    }
}

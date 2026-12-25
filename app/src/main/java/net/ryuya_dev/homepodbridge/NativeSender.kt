package net.ryuya_dev.homepodbridge

import java.nio.ByteBuffer
import kotlin.jvm.JvmStatic

object NativeSender {
    init {
        System.loadLibrary("homepod_bridge")
    }

    @JvmStatic
    external fun start(
        host: String?,
        port: Int,
        name: String?,
        deviceId: String?,
        identity: String?,
        volumeLimit: Int,
        bufferMs: Int,
        latencyMs: Int,
        independentTiming: Boolean,
        receiverMinimumMs: Int,
        receiverMaximumMs: Int,
        packetFrames: Int,
        compressedAudio: Boolean,
        preferRawPcm: Boolean,
        nonMediaLowLatency: Boolean,
        adaptiveBuffer: Boolean,
        networkPriority: Boolean,
        awaitCapture: Boolean,
    ): Long

    @JvmStatic external fun write(pcm: ByteBuffer?, byteCount: Int): Boolean

    @JvmStatic external fun state(): Int

    @JvmStatic external fun timing(): IntArray?

    @JvmStatic external fun receiverRejection(): IntArray?

    @JvmStatic external fun network(): LongArray?

    @JvmStatic external fun preparedAtNanos(): Long

    @JvmStatic external fun inputReady()

    @JvmStatic external fun pipeline(): LongArray?

    @JvmStatic external fun volume(instance: Long, volume: Int): Boolean

    @JvmStatic external fun cancel(instance: Long)

    @JvmStatic external fun metadataStatus(): LongArray?

    @JvmStatic external fun instanceId(): Long

    // 補助文字を含む曲名も標準 UTF-8 で渡す。
    @JvmStatic
    external fun nowPlaying(
        instance: Long,
        title: ByteArray,
        artist: ByteArray,
        album: ByteArray,
        artwork: ByteArray,
        positionMs: Long,
        durationMs: Long,
    )

    @JvmStatic external fun stop()

    @JvmStatic external fun diagnostic(): String?

    @JvmStatic external fun openZeroCodecProbe(): Boolean

    @JvmStatic external fun encodeZeroProbe(pcm: ByteBuffer?, frames: Int): LongArray?

    @JvmStatic external fun closeZeroCodecProbe()
}

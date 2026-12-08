package net.ryuya_dev.homepodbridge

import android.content.Context
import android.content.SharedPreferences
import net.ryuya_dev.homepodbridge.halprobe.PhoneTiming
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic
import kotlin.math.min

class StreamSettings
@JvmOverloads
constructor(
    wholeDevice: Boolean,
    bufferMs: Int,
    blockMs: Int,
    latencyMs: Int,
    lowLatency: Boolean = false,
    highQuality: Boolean = false,
    compressedAudio: Boolean = false,
    adaptiveBuffer: Boolean = true,
    deviceBuffer: Boolean = false,
    deviceBufferFrames: Int = 1856,
    dedicatedCapture: Boolean = false,
    receiverTiming: ReceiverTiming? = null,
    shortAudioPackets: Boolean = false,
    shortMixerPeriod: Boolean = false,
    manualMode: Boolean = false,
    phoneTiming: PhoneTiming? = PhoneTiming.fastest(),
    shortPacketFrames: Int = 88,
    ultraLowLatency: Boolean = false,
    nativePcm: Boolean = true,
    ambientLowLatency: Boolean = false,
    ultraLatencyMs: Int = DEFAULT_ULTRA_LATENCY_MS,
) {
    val wholeDevice: Boolean
    val bufferMs: Int
    val blockMs: Int
    val latencyMs: Int
    val lowLatency: Boolean
    val highQuality: Boolean
    val compressedAudio: Boolean
    val adaptiveBuffer: Boolean
    val deviceBuffer: Boolean
    val deviceBufferFrames: Int
    val dedicatedCapture: Boolean
    val receiverTiming: ReceiverTiming?
    val shortAudioPackets: Boolean
    val shortMixerPeriod: Boolean
    val manualMode: Boolean
    val phoneTiming: PhoneTiming
    val shortPacketFrames: Int
    /** 全項目を物理限界付近まで切り詰めた超低遅延プリセットが有効か。 */
    val ultraLowLatency: Boolean
    /** 非圧縮時に AirPlay 2 ネイティブPCM (ct=1, audioFormat=0x800) を優先使用するか（false時は通常ALAC ct=2）。 */
    val nativePcm: Boolean
    /** HomePod mini の Ambient セッション (isMedia=false) で LLVAD (256フレーム=5.33ms) を使うか。 */
    val ambientLowLatency: Boolean
    /** 超低遅延モードで単一枠・スライダーから調整する目標遅延 (ms)。 */
    val ultraLatencyMs: Int

    fun save(context: Context) {
        saveTo(context.getSharedPreferences("stream", Context.MODE_PRIVATE))
        if (manualMode) saveTo(context.getSharedPreferences("manualStream", Context.MODE_PRIVATE))
    }

    private fun saveTo(preferences: SharedPreferences) {
        preferences
            .edit()
            .putBoolean("wholeDevice", wholeDevice)
            .putInt("bufferMs", bufferMs)
            .putInt("blockMs", blockMs)
            .putInt("latencyMs", latencyMs)
            .putBoolean("lowLatency", lowLatency)
            .putBoolean("ultraLowLatency", ultraLowLatency)
            .putBoolean("highQuality", highQuality)
            .putBoolean("compressedAudio", compressedAudio)
            .putBoolean("nativePcm", nativePcm)
            .putBoolean("ambientLowLatency", ambientLowLatency)
            .putInt("ultraLatencyMs", ultraLatencyMs)
            .putBoolean("adaptiveBuffer", adaptiveBuffer)
            .putBoolean("deviceBuffer", deviceBuffer)
            .putBoolean("dedicatedCapture", dedicatedCapture)
            .putBoolean("shortAudioPackets", shortAudioPackets)
            .putInt("shortPacketFrames", shortPacketFrames)
            .putBoolean("shortMixerPeriod", shortMixerPeriod)
            .putBoolean("manualMode", manualMode)
            .putInt("phonePeriodMs", phoneTiming!!.periodMs)
            .putInt("phoneReserveFrames", phoneTiming!!.reserveFrames)
            .putBoolean("independentReceiverTiming", receiverTiming!!.independent)
            .putInt("receiverMinimumMs", receiverTiming!!.minimumMs)
            .putInt("receiverMaximumMs", receiverTiming!!.maximumMs)
            .putInt("presentationOffsetMs", receiverTiming!!.presentationMs)
            .putInt("deviceBufferFrames", deviceBufferFrames)
            .apply()
    }

    fun withWholeDevice(enabled: Boolean): StreamSettings {
        return StreamSettings(
            enabled,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withProfile(profile: Int): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            profile == 1,
            profile == 2,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            profile == 3,
            phoneTiming,
            shortPacketFrames,
            profile == 4,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withCompression(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            enabled,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    /** ネイティブ低遅延PCM (ct=1) と通常ALAC (ct=2) の優先設定を切り替える。 */
    fun withNativePcm(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            enabled,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    /** HomePod mini の Ambient セッション (isMedia=false / LLVAD 256フレーム) 使用可否を切り替える。 */
    fun withAmbientLowLatency(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            enabled,
            ultraLatencyMs,
        )
    }

    /** 超低遅延モードの目標遅延 (ms) を更新する。超低遅延モード有効時は連動タイミングも同時に更新する。 */
    fun withUltraLatencyMs(ms: Int): StreamSettings {
        val clamped = BufferLimits.clamp(ms, BufferLimits.TIMING_MIN_MS, BufferLimits.TIMING_MAX_MS)
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            if (ultraLowLatency) clamped else latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            if (ultraLowLatency) ReceiverTiming.linked(clamped) else receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            clamped,
        )
    }

    /** 転送形式（0=低遅延ネイティブPCM, 1=通常ALAC非圧縮, 2=可逆圧縮ALAC）を一括設定する。 */
    fun withTransferFormat(format: Int): StreamSettings {
        return when (format) {
            0 -> withCompression(false).withNativePcm(true)
            1 -> withCompression(false).withNativePcm(false)
            2 -> withCompression(true).withNativePcm(false)
            else -> throw IllegalArgumentException("Unsupported transfer format")
        }
    }

    /** 現在の転送形式（0=低遅延ネイティブPCM, 1=通常ALAC非圧縮, 2=可逆圧縮ALAC）を返す。 */
    fun transferFormat(): Int {
        return if (compressedAudio) 2 else if (nativePcm) 0 else 1
    }

    /** 実際にネイティブ低遅延PCM (ct=1) を優先要求するかどうかを返す。 */
    fun effectiveNativePcm(): Boolean {
        return !compressedAudio && nativePcm
    }

    /** 実際に Ambient/LLVAD 経路 (isMedia=false) を要求するかどうかを返す。 */
    fun effectiveAmbientLowLatency(): Boolean {
        return ultraLowLatency || ambientLowLatency
    }

    fun withBuffers(buffer: Int, block: Int, latency: Int): StreamSettings {
        return StreamSettings(
            wholeDevice,
            buffer,
            block,
            latency,
            false,
            false,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            false,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withAdaptiveBuffer(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            enabled,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withDeviceBuffer(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            enabled,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withDeviceBufferFrames(frames: Int): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            frames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withDedicatedCapture(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            enabled,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withReceiverTiming(timing: ReceiverTiming?): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            timing,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withShortAudioPackets(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            enabled,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withShortMixerPeriod(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            enabled,
            manualMode,
            phoneTiming,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withManualMode(enabled: Boolean): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            if (enabled) false else lowLatency,
            if (enabled) false else highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            enabled,
            phoneTiming,
            shortPacketFrames,
            if (enabled) false else ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun withPhoneTiming(timing: PhoneTiming?): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            timing,
            shortPacketFrames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun effectivePhoneTiming(): PhoneTiming {
        return (if (manualMode) phoneTiming else PhoneTiming.fastest())!!
    }

    fun asManual(): StreamSettings {
        return StreamSettings(
            wholeDevice,
            effectiveBufferMs(),
            effectiveBlockMs(),
            requestedPresentationMs(),
            false,
            false,
            compressedAudio,
            false,
            deviceBuffer,
            deviceBufferFrames,
            effectiveDedicatedCapture(),
            ReceiverTiming(
                true,
                requestedReceiverMinimumMs(),
                requestedReceiverMaximumMs(),
                requestedPresentationMs(),
            ),
            effectiveShortAudioPackets(),
            effectiveShortMixerPeriod(),
            true,
            if (effectiveShortMixerPeriod()) effectivePhoneTiming() else PhoneTiming(21, 800),
            if (ultraLowLatency) 88 else shortPacketFrames,
            false,
            nativePcm,
            effectiveAmbientLowLatency(),
            ultraLatencyMs,
        )
    }

    fun preset(selected: Int): StreamSettings {
        if (selected == 3) return asManual()
        require(!(selected < 0 || selected > 4))
        if (selected == 4) {
            // 超低遅延モード：専用HAL・1.09ms周期・64フレーム待ち・送信前0ms・
            // 88フレーム(2ms, 500pkt/s)ネイティブPCM・Ambient LLVAD (isMedia=false)・
            // latencyMin=0ms・ユーザー調整可能な目標遅延(ultraLatencyMs)・標準経路時も最小928フレーム。
            // ※ 44フレーム(1000pkt/s)はWi-Fi途切れを増やすため既定は88フレームとし、必要時は完全マニュアルで選択可能。
            val targetMs = ultraLatencyMs
            return StreamSettings(
                wholeDevice = wholeDevice,
                bufferMs = 0,
                blockMs = 2,
                latencyMs = targetMs,
                lowLatency = false,
                highQuality = false,
                compressedAudio = false,
                adaptiveBuffer = false,
                deviceBuffer = true,
                deviceBufferFrames = 928,
                dedicatedCapture = true,
                receiverTiming = ReceiverTiming.linked(targetMs),
                shortAudioPackets = true,
                shortMixerPeriod = true,
                manualMode = false,
                phoneTiming = PhoneTiming.fastest(),
                shortPacketFrames = 88,
                ultraLowLatency = true,
                nativePcm = true,
                ambientLowLatency = true,
                ultraLatencyMs = targetMs,
            )
        }
        var base = withProfile(selected)
        if (selected == 0) base = base!!.withBuffers(150, 10, 1500)
        return base!!
            .withAdaptiveBuffer(false)!!
            .withCompression(false)!!
            .withAmbientLowLatency(false)!!
            .withDedicatedCapture(selected == 1)!!
            .withShortMixerPeriod(selected == 1)!!
            .withShortAudioPackets(selected == 1)!!
            .withShortPacketFrames(88)!!
            .withReceiverTiming(
                ReceiverTiming.linked(if (selected == 1) DEFAULT_LOW_LATENCY_MS else 1500),
            )
    }

    fun effectiveShortMixerPeriod(): Boolean {
        return effectiveDedicatedCapture() && (manualMode || ultraLowLatency || shortMixerPeriod)
    }

    fun effectiveShortAudioPackets(): Boolean {
        // 低遅延・超低遅延プリセット、およびマニュアルで短縮パケットを指定した場合は
        // 専用HAL・標準SystemUI経路の双方で短縮パケットを有効化し、352フレーム(8ms)時の先行遅延を防ぐ。
        return ultraLowLatency || lowLatency || (manualMode && shortAudioPackets)
    }

    fun withShortPacketFrames(frames: Int): StreamSettings {
        return StreamSettings(
            wholeDevice,
            bufferMs,
            blockMs,
            latencyMs,
            lowLatency,
            highQuality,
            compressedAudio,
            adaptiveBuffer,
            deviceBuffer,
            deviceBufferFrames,
            dedicatedCapture,
            receiverTiming,
            shortAudioPackets,
            shortMixerPeriod,
            manualMode,
            phoneTiming,
            frames,
            ultraLowLatency,
            nativePcm,
            ambientLowLatency,
            ultraLatencyMs,
        )
    }

    fun requestedPacketFrames(): Int {
        return packetFramesForBackend(effectiveDedicatedCapture())
    }

    fun packetFramesForBackend(dedicatedActive: Boolean): Int {
        if (!effectiveShortAudioPackets()) return 352
        if (!dedicatedActive) {
            // System UI 標準取り込み経路（arrows M08 / HIDL 端末など）でも 2 ms 読み出しと組み合わせて
            // 88 フレーム (2.00 ms) ショートパケットを許可し、パケット化遅延を 8 ms → 2 ms へ短縮する。
            return 88
        }
        return if (ultraLowLatency) 88 else shortPacketFrames
    }

    fun requestedReceiverMinimumMs(): Int {
        // 連動モードでは Apple 標準システム音声と同様に 0 ms を要求し、
        // AirPlayReceiver の latencyMin 二重加算による実遅延増大を防ぐ。
        return if (receiverTiming!!.independent) receiverTiming!!.minimumMs else 0
    }

    fun requestedReceiverMaximumMs(): Int {
        return if (receiverTiming!!.independent) receiverTiming!!.maximumMs
        else effectiveLatencyMs()
    }

    fun requestedPresentationMs(): Int {
        return if (receiverTiming!!.independent) receiverTiming!!.presentationMs
        else effectiveLatencyMs()
    }

    fun effectiveDedicatedCapture(): Boolean {
        return (ultraLowLatency || lowLatency || manualMode) && dedicatedCapture
    }

    fun effectiveDeviceBuffer(): Boolean {
        return (ultraLowLatency || lowLatency || manualMode) && deviceBuffer
    }

    fun effectiveAdaptiveBuffer(): Boolean {
        return !manualMode && !ultraLowLatency && lowLatency && adaptiveBuffer
    }

    fun profile(): Int {
        return if (manualMode) 3
        else if (ultraLowLatency) 4
        else if (lowLatency) 1
        else if (highQuality) 2 else 0
    }

    fun samplesPerRead(): Int {
        return 2 * (44100 * effectiveBlockMs() / 1000)
    }

    fun captureUnitMs(): Double {
        return if (effectiveDedicatedCapture()) BufferLimits.DEDICATED_FRAMES * 1000.0 / 44100
        else effectiveBlockMs().toDouble()
    }

    fun effectiveBufferMs(): Int {
        return if (ultraLowLatency) 0
        else if (lowLatency) (if (adaptiveBuffer) 8 else 0)
        else if (highQuality) 150 else bufferMs
    }

    fun effectiveBlockMs(): Int {
        return if (ultraLowLatency || lowLatency) 2 else if (highQuality) 10 else blockMs
    }

    fun effectiveLatencyMs(): Int {
        return if (ultraLowLatency) ultraLatencyMs
        else if (lowLatency) DEFAULT_LOW_LATENCY_MS
        else if (highQuality) 1500 else latencyMs
    }

    /** プリセット低遅延・超低遅延またはマニュアル設定で低遅延構成を選んでいるかどうかを返す。 */
    fun isLowLatencyTarget(): Boolean {
        return ultraLowLatency ||
            lowLatency ||
            (manualMode &&
                (effectiveBlockMs() <= 5 ||
                    requestedPresentationMs() <= 100 ||
                    effectiveDedicatedCapture()))
    }

    init {

        var bufferMs: Int = bufferMs
        var blockMs: Int = blockMs
        var latencyMs: Int = latencyMs
        var lowLatency: Boolean = lowLatency
        var highQuality: Boolean = highQuality
        var ultraLowLatency: Boolean = ultraLowLatency
        var ultraLatencyMs: Int = ultraLatencyMs
        var deviceBufferFrames: Int = deviceBufferFrames
        var receiverTiming: ReceiverTiming? = receiverTiming
        var manualMode: Boolean = manualMode
        var phoneTiming: PhoneTiming? = phoneTiming
        require(!(shortPacketFrames != 44 && shortPacketFrames != 88)) { "Unsupported packet size" }
        bufferMs =
            BufferLimits.clamp(bufferMs, BufferLimits.RESERVE_MIN_MS, BufferLimits.RESERVE_MAX_MS)
        blockMs =
            BufferLimits.clamp(blockMs, BufferLimits.CAPTURE_MIN_MS, BufferLimits.CAPTURE_MAX_MS)
        latencyMs =
            BufferLimits.clamp(latencyMs, BufferLimits.TIMING_MIN_MS, BufferLimits.TIMING_MAX_MS)
        ultraLatencyMs =
            BufferLimits.clamp(
                ultraLatencyMs,
                BufferLimits.TIMING_MIN_MS,
                BufferLimits.TIMING_MAX_MS,
            )
        deviceBufferFrames = if (deviceBufferFrames == 928) 928 else 1856
        if (ultraLowLatency) {
            lowLatency = false
            highQuality = false
            manualMode = false
        }
        if (lowLatency) highQuality = false
        if (lowLatency || highQuality) manualMode = false
        if (phoneTiming == null) phoneTiming = PhoneTiming.fastest()
        if (receiverTiming == null) {
            receiverTiming =
                ReceiverTiming.linked(
                    if (ultraLowLatency) ultraLatencyMs
                    else if (lowLatency) DEFAULT_LOW_LATENCY_MS
                    else if (highQuality) 1500 else latencyMs
                )
        }

        this.wholeDevice = wholeDevice
        this.bufferMs = bufferMs
        this.blockMs = blockMs
        this.latencyMs = latencyMs
        this.lowLatency = lowLatency
        this.highQuality = highQuality
        this.compressedAudio = compressedAudio
        this.adaptiveBuffer = adaptiveBuffer
        this.deviceBuffer = deviceBuffer
        this.deviceBufferFrames = deviceBufferFrames
        this.dedicatedCapture = dedicatedCapture
        this.receiverTiming = receiverTiming
        this.shortAudioPackets = shortAudioPackets
        this.shortMixerPeriod = shortMixerPeriod
        this.manualMode = manualMode
        this.phoneTiming = phoneTiming
        this.shortPacketFrames = shortPacketFrames
        this.ultraLowLatency = ultraLowLatency
        this.nativePcm = nativePcm
        this.ambientLowLatency = ambientLowLatency
        this.ultraLatencyMs = ultraLatencyMs
    }

    companion object {
        /** 低遅延モードの既定目標遅延 (ms)。攻める用途の超低遅延モードと分け、普段使いで途切れにくい余裕を持たせる。 */
        const val DEFAULT_LOW_LATENCY_MS: Int = 100
        /** 超低遅延モードの初期目標遅延 (ms)。環境別の最小発音値（目安55ms前後）に対し一定の余裕を持つ値。 */
        const val DEFAULT_ULTRA_LATENCY_MS: Int = 80
        /** 超低遅延モードの調整スライダー下限 (ms)。数値入力枠では10msまで入力可能。 */
        const val ULTRA_SLIDER_MIN_MS: Int = 40
        /** 超低遅延モードの調整スライダー上限 (ms)。数値入力枠では2000msまで入力可能。 */
        const val ULTRA_SLIDER_MAX_MS: Int = 200

        @JvmStatic
        fun load(context: Context): StreamSettings {
            return StreamSettings.read(context.getSharedPreferences("stream", Context.MODE_PRIVATE))
        }

        @JvmStatic
        private fun read(preferences: SharedPreferences): StreamSettings {
            val saved =
                StreamSettings(
                    wholeDevice = preferences.getBoolean("wholeDevice", false),
                    bufferMs = preferences.getInt("bufferMs", 150),
                    blockMs = preferences.getInt("blockMs", 10),
                    latencyMs = preferences.getInt("latencyMs", 1500),
                    lowLatency = preferences.getBoolean("lowLatency", false),
                    highQuality = preferences.getBoolean("highQuality", false),
                    compressedAudio = preferences.getBoolean("compressedAudio", false),
                    adaptiveBuffer = preferences.getBoolean("adaptiveBuffer", true),
                    deviceBuffer = preferences.getBoolean("deviceBuffer", false),
                    deviceBufferFrames = preferences.getInt("deviceBufferFrames", 1856),
                    dedicatedCapture = preferences.getBoolean("dedicatedCapture", false),
                    ultraLowLatency = preferences.getBoolean("ultraLowLatency", false),
                    nativePcm = preferences.getBoolean("nativePcm", true),
                    ambientLowLatency = preferences.getBoolean("ambientLowLatency", false),
                    ultraLatencyMs =
                        preferences.getInt("ultraLatencyMs", DEFAULT_ULTRA_LATENCY_MS),
                )
            val target = saved.effectiveLatencyMs()
            return saved
                .withReceiverTiming(
                    ReceiverTiming(
                        preferences.getBoolean("independentReceiverTiming", false),
                        preferences.getInt("receiverMinimumMs", 0),
                        preferences.getInt("receiverMaximumMs", target),
                        preferences.getInt("presentationOffsetMs", target),
                    )
                )!!
                .withShortAudioPackets(preferences.getBoolean("shortAudioPackets", false))!!
                .withShortPacketFrames(
                    if (preferences.getInt("shortPacketFrames", 88) == 44) 44 else 88
                )!!
                .withShortMixerPeriod(preferences.getBoolean("shortMixerPeriod", false))!!
                .withManualMode(preferences.getBoolean("manualMode", false))!!
                .withPhoneTiming(
                    PhoneTiming.fromStored(
                        preferences.getInt("phonePeriodMs", 2),
                        preferences.getInt("phoneReserveFrames", 96),
                    )
                )
        }

        @JvmStatic
        fun savedManual(context: Context): StreamSettings {
            val current = StreamSettings.load(context)
            val saved = context.getSharedPreferences("manualStream", Context.MODE_PRIVATE)
            return (if (saved.contains("manualMode"))
                    StreamSettings.read(saved)!!.withManualMode(true)
                else current!!.asManual())!!
                .withWholeDevice(current!!.wholeDevice)
        }
    }

    fun wholeDevice(): Boolean = wholeDevice

    fun bufferMs(): Int = bufferMs

    fun blockMs(): Int = blockMs

    fun latencyMs(): Int = latencyMs

    fun lowLatency(): Boolean = lowLatency

    fun ultraLowLatency(): Boolean = ultraLowLatency

    fun highQuality(): Boolean = highQuality

    fun compressedAudio(): Boolean = compressedAudio

    fun nativePcm(): Boolean = nativePcm

    fun ambientLowLatency(): Boolean = ambientLowLatency

    fun ultraLatencyMs(): Int = ultraLatencyMs

    fun adaptiveBuffer(): Boolean = adaptiveBuffer

    fun deviceBuffer(): Boolean = deviceBuffer

    fun deviceBufferFrames(): Int = deviceBufferFrames

    fun dedicatedCapture(): Boolean = dedicatedCapture

    fun receiverTiming(): ReceiverTiming? = receiverTiming

    fun shortAudioPackets(): Boolean = shortAudioPackets

    fun shortMixerPeriod(): Boolean = shortMixerPeriod

    fun manualMode(): Boolean = manualMode

    fun phoneTiming(): PhoneTiming = phoneTiming!!

    fun shortPacketFrames(): Int = shortPacketFrames

    override fun equals(other: Any?): Boolean =
        other is StreamSettings &&
            wholeDevice == other.wholeDevice &&
            bufferMs == other.bufferMs &&
            blockMs == other.blockMs &&
            latencyMs == other.latencyMs &&
            lowLatency == other.lowLatency &&
            ultraLowLatency == other.ultraLowLatency &&
            highQuality == other.highQuality &&
            compressedAudio == other.compressedAudio &&
            nativePcm == other.nativePcm &&
            ambientLowLatency == other.ambientLowLatency &&
            ultraLatencyMs == other.ultraLatencyMs &&
            adaptiveBuffer == other.adaptiveBuffer &&
            deviceBuffer == other.deviceBuffer &&
            deviceBufferFrames == other.deviceBufferFrames &&
            dedicatedCapture == other.dedicatedCapture &&
            receiverTiming == other.receiverTiming &&
            shortAudioPackets == other.shortAudioPackets &&
            shortMixerPeriod == other.shortMixerPeriod &&
            manualMode == other.manualMode &&
            phoneTiming == other.phoneTiming &&
            shortPacketFrames == other.shortPacketFrames

    override fun hashCode(): Int {
        var result = wholeDevice.hashCode()
        result = 31 * result + bufferMs.hashCode()
        result = 31 * result + blockMs.hashCode()
        result = 31 * result + latencyMs.hashCode()
        result = 31 * result + lowLatency.hashCode()
        result = 31 * result + ultraLowLatency.hashCode()
        result = 31 * result + highQuality.hashCode()
        result = 31 * result + compressedAudio.hashCode()
        result = 31 * result + nativePcm.hashCode()
        result = 31 * result + ambientLowLatency.hashCode()
        result = 31 * result + ultraLatencyMs.hashCode()
        result = 31 * result + adaptiveBuffer.hashCode()
        result = 31 * result + deviceBuffer.hashCode()
        result = 31 * result + deviceBufferFrames.hashCode()
        result = 31 * result + dedicatedCapture.hashCode()
        result = 31 * result + receiverTiming.hashCode()
        result = 31 * result + shortAudioPackets.hashCode()
        result = 31 * result + shortMixerPeriod.hashCode()
        result = 31 * result + manualMode.hashCode()
        result = 31 * result + phoneTiming.hashCode()
        result = 31 * result + shortPacketFrames.hashCode()
        return result
    }

    override fun toString(): String =
        "StreamSettings[wholeDevice=$wholeDevice, bufferMs=$bufferMs, blockMs=$blockMs, latencyMs=$latencyMs, lowLatency=$lowLatency, ultraLowLatency=$ultraLowLatency, highQuality=$highQuality, compressedAudio=$compressedAudio, nativePcm=$nativePcm, ambientLowLatency=$ambientLowLatency, ultraLatencyMs=$ultraLatencyMs, adaptiveBuffer=$adaptiveBuffer, deviceBuffer=$deviceBuffer, deviceBufferFrames=$deviceBufferFrames, dedicatedCapture=$dedicatedCapture, receiverTiming=$receiverTiming, shortAudioPackets=$shortAudioPackets, shortMixerPeriod=$shortMixerPeriod, manualMode=$manualMode, phoneTiming=$phoneTiming, shortPacketFrames=$shortPacketFrames]"
}

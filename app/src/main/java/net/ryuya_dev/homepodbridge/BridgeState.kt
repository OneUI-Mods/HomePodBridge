package net.ryuya_dev.homepodbridge

import android.os.Handler
import android.os.Looper
import java.util.ArrayList
import java.util.LinkedHashSet
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.JvmStatic
import net.ryuya_dev.homepodbridge.halprobe.PhoneTiming

/** アプリのプロセス内だけで共有する状態。 */
object BridgeState {
    @JvmField var captureBackend: BridgeState.CaptureBackend? = BridgeState.CaptureBackend.STANDARD
    const val MUSIC: String = "com.apple.android.music"
    const val PACKAGE: String = "net.ryuya_dev.homepodbridge"

    private val MAIN: Handler by lazy { Handler(Looper.getMainLooper()) }
    private val OBSERVERS: MutableList<BridgeState.Observer?> = ArrayList<BridgeState.Observer?>()
    private var discovered: MutableList<Receiver?>? = java.util.List.of<Receiver?>()
    var receivers: MutableList<Receiver?>?
        get() {
            val active = selected ?: return discovered
            val visible = discovered.orEmpty()
            // 探索結果が途切れても、接続の終了までは選択した経路を公開する。
            if (visible.any { it?.id == active.id }) return discovered
            return ArrayList(visible).apply { add(active) }
        }
        set(value) {
            discovered = value
        }

    @JvmField val castCategories: MutableSet<String?> = LinkedHashSet<String?>()
    @JvmField var capture: CaptureService? = null
    @JvmField var selected: Receiver? = null
    @JvmField var connected: Boolean = false
    @JvmField var volume: Int = 0
    @JvmField var timing: IntArray? = null
    @JvmField var pipeline: PipelineTiming? = null
    @JvmField var networkTiming: NetworkTiming? = null
    @JvmField var connectionTiming: ConnectionTiming? = null
    @JvmField var activePhoneTiming: PhoneTiming? = null
    @JvmField var activeReserveFrames: Int? = null
    @JvmField @Volatile var captureRegistration: String? = null
    @JvmField @Volatile var phonePath: OwnedAudioPath.Update? = null
    @JvmField var status: Int = R.string.idle
    @JvmField var receiverRejection: ReceiverRejection? = ReceiverRejection.NONE

    @JvmField @Volatile var timingObserverCount: Int = 0

    @JvmStatic
    fun observe(observer: BridgeState.Observer) {
        BridgeState.OBSERVERS.add(observer)
        if (observer.wantsTimingUpdates()) timingObserverCount++
        observer.changed()
    }

    @JvmStatic
    fun remove(observer: BridgeState.Observer?) {
        if (BridgeState.OBSERVERS.remove(observer) && observer?.wantsTimingUpdates() == true) {
            timingObserverCount = (timingObserverCount - 1).coerceAtLeast(0)
        }
    }

    /** UI画面などのタイミング監視オブザーバが接続中かどうかを返す。 */
    @JvmStatic fun hasTimingObserver(): Boolean = timingObserverCount > 0

    @JvmStatic
    fun publish() {
        for (observer in ArrayList<BridgeState.Observer?>(BridgeState.OBSERVERS)) observer!!
            .changed()
    }

    internal fun endConnection() {
        connected = false
        volume = 0
        selected = null
        captureRegistration = null
        phonePath = null
        networkTiming = null
        activePhoneTiming = null
        activeReserveFrames = null
        pipeline = null
        timing = null
    }

    internal fun publishVolume() {
        for (observer in OBSERVERS.toList()) observer?.volumeChanged()
    }

    @JvmStatic
    fun publishTiming() {
        for (observer in ArrayList<BridgeState.Observer?>(BridgeState.OBSERVERS)) observer!!
            .timingChanged()
    }

    @JvmStatic
    fun status(statusId: Int) {
        BridgeState.MAIN.post(
            Runnable {
                BridgeState.status = statusId
                BridgeState.publish()
            },
        )
    }

    enum class CaptureBackend {
        STANDARD,
        CHECKING,
        DEDICATED,
        DEDICATED_SHORT,
        DEDICATED_TEST,
        FALLBACK,
    }

    fun interface Observer {
        fun changed()

        fun volumeChanged() {}

        fun timingChanged() {}

        /** 詳細なタイミング統計（2秒間隔更新）を必要とするUIオブザーバのみtrueを返す。 */
        fun wantsTimingUpdates(): Boolean = false
    }
}

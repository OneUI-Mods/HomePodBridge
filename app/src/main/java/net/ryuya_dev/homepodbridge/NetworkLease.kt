package net.ryuya_dev.homepodbridge

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.net.wifi.WifiManager.WifiLock
import android.os.PowerManager
import android.util.Log
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic

/* セッション単位の Wi-Fi 低遅延リース。非 root は WifiLock、root 環境では画面オフ・背面再生中も強制低遅延モードを維持し、スリープ＋無音時のみ省電力へ一時解放する。 */
class NetworkLease
internal constructor(
    requested: Boolean,
    allowRootForceLowLatency: Boolean,
    onWifi: () -> Boolean,
    createWifiLock: () -> WifiLock?,
    private val acquireRootLowLatency: () -> Boolean,
    private val releaseRootLowLatency: () -> Unit,
    private val controlExecutor: Executor,
) : AutoCloseable {
    @JvmOverloads
    constructor(
        context: Context,
        requested: Boolean,
        allowRootForceLowLatency: Boolean = false,
    ) : this(
        requested = requested,
        allowRootForceLowLatency = allowRootForceLowLatency,
        onWifi = { NetworkLease.onWifi(context) },
        createWifiLock = {
            context.applicationContext
                .getSystemService(WifiManager::class.java)
                ?.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "HomePodBridge:audio")
        },
        acquireRootLowLatency = Companion::acquireSystemLowLatency,
        releaseRootLowLatency = Companion::releaseSystemLowLatency,
        controlExecutor = wifiControlExecutor,
    )

    private var lock: WifiLock? = null
    private var unavailable: Int = 0
    private var rootLowLatencyAllowed: Boolean = false
    private val closed = AtomicBoolean(false)
    private val forcedActive = AtomicBoolean(false)
    private val suspendedForIdle = AtomicBoolean(false)

    init {
        initialize(requested, allowRootForceLowLatency, onWifi, createWifiLock)
    }

    private fun initialize(
        requested: Boolean,
        allowRootForceLowLatency: Boolean,
        onWifi: () -> Boolean,
        createWifiLock: () -> WifiLock?,
    ) {
        if (!requested) return
        if (!onWifi()) {
            unavailable = 3
            return
        }
        try {
            lock = createWifiLock()
            lock?.setReferenceCounted(false)
            lock?.acquire()
        } catch (denied: SecurityException) {
            releaseWifiLock()
            unavailable = 4
        } catch (unsupported: RuntimeException) {
            releaseWifiLock()
            unavailable = 5
        }
        // Android の標準 WifiLock は前面かつ画面点灯中のみ有効のため、root 環境では
        // 背面再生・画面オフ中も Wi-Fi 省電力スリープ／オフチャネルスキャンを抑止する。
        if (allowRootForceLowLatency && acquireRootLowLatency()) {
            rootLowLatencyAllowed = true
            forcedActive.set(true)
        }
    }

    /** スリープ＋連続無音時に Wi-Fi 強制低遅延モードを一時解除（true）し、 画面点灯または有音 PCM 再開時に再接続なしで即座に復帰（false）させる。 */
    fun setLowLatencySuspended(suspended: Boolean) {
        if (!rootLowLatencyAllowed || closed.get()) return
        if (suspendedForIdle.getAndSet(suspended) == suspended) return
        controlExecutor.execute {
            if (closed.get()) return@execute
            val wantActive = !suspendedForIdle.get()
            if (wantActive) {
                if (forcedActive.compareAndSet(false, true)) {
                    if (!acquireRootLowLatency()) {
                        forcedActive.set(false)
                    }
                }
            } else {
                if (forcedActive.compareAndSet(true, false)) {
                    releaseRootLowLatency()
                }
            }
        }
    }

    fun isLowLatencySuspended(): Boolean = suspendedForIdle.get()

    fun status(context: Context): Int {
        if (rootLowLatencyAllowed && NetworkLease.onWifi(context)) {
            if (suspendedForIdle.get() && !forcedActive.get()) return 7
            if (forcedActive.get()) return 6
        }
        if (lock == null || !lock!!.isHeld()) return unavailable
        val process = RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(process)
        val eligible: Boolean =
            NetworkLease.onWifi(context) &&
                (context
                    .getSystemService<PowerManager?>(PowerManager::class.java)
                    ?.isInteractive() == true) &&
                process.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        return if (eligible) 2 else 1
    }

    private fun releaseWifiLock() {
        val current = lock ?: return
        lock = null
        try {
            if (current.isHeld) current.release()
        } catch (_: RuntimeException) {}
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        releaseWifiLock()
        if (rootLowLatencyAllowed || forcedActive.get()) {
            val future =
                FutureTask<Unit> {
                    if (forcedActive.compareAndSet(true, false)) {
                        releaseRootLowLatency()
                    }
                }
            controlExecutor.execute(future)
            try {
                future.get(ROOT_CMD_TIMEOUT_MS + 500L, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (_: ExecutionException) {} catch (_: TimeoutException) {}
        }
    }

    companion object {
        private const val TAG = "HomePodBridge"
        private const val ROOT_CMD_TIMEOUT_MS = 1500L
        private val wifiControlExecutor: Executor = BackgroundExecutors.serial("HomePodWifiLease")
        private val forceLock = Any()
        private var forcedActiveCount: Int = 0

        /** 参照カウント付きで WifiService の低遅延モード強制を有効化する（0→1 遷移時のみ実行）。 */
        private fun acquireSystemLowLatency(): Boolean {
            synchronized(forceLock) {
                if (forcedActiveCount > 0) {
                    forcedActiveCount++
                    return true
                }
                if (runRootWifiCommand("cmd wifi force-low-latency-mode enabled")) {
                    forcedActiveCount = 1
                    Log.i(TAG, "Wi-Fi system low-latency mode enabled (root)")
                    return true
                }
                return false
            }
        }

        /** 参照カウントを減算し、最後のリース終了時 (1→0) に通常モードへ復元する。 */
        private fun releaseSystemLowLatency() {
            synchronized(forceLock) {
                if (forcedActiveCount <= 0) return
                forcedActiveCount--
                if (forcedActiveCount == 0) {
                    // 復元中に別のリースが有効にならないよう所有ロックを維持する。
                    val restored = restoreOwnedMode {
                        runRootWifiCommand("cmd wifi force-low-latency-mode disabled")
                    }
                    if (restored) Log.i(TAG, "Wi-Fi system low-latency mode restored (root)")
                    else Log.w(TAG, "Wi-Fi low-latency mode restoration failed (root)")
                }
            }
        }

        internal fun restoreOwnedMode(disable: () -> Boolean): Boolean {
            repeat(3) {
                if (Thread.currentThread().isInterrupted) return false
                if (disable()) return true
            }
            return false
        }

        private fun runRootWifiCommand(command: String): Boolean {
            var process: Process? = null
            return try {
                process = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
                if (!process.waitFor(ROOT_CMD_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    process.destroyForcibly()
                    false
                } else {
                    process.exitValue() == 0
                }
            } catch (_: IOException) {
                false
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                false
            } catch (_: RuntimeException) {
                false
            } finally {
                process?.destroy()
            }
        }

        @JvmStatic
        private fun onWifi(context: Context): Boolean {
            val manager =
                context.getSystemService<ConnectivityManager?>(ConnectivityManager::class.java)
                    ?: return false
            var network = manager.getBoundNetworkForProcess()
            if (network == null) network = manager.getActiveNetwork()
            val capabilities: NetworkCapabilities? =
                if (network == null) null else manager.getNetworkCapabilities(network)
            return capabilities != null &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }
}

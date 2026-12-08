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
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic

/* セッション単位の Wi-Fi 低遅延リース。非 root は WifiLock、root 環境では画面オフ・背面再生中も強制低遅延モードを維持する。 */
class NetworkLease
@JvmOverloads
constructor(
    context: Context,
    requested: Boolean,
    allowRootForceLowLatency: Boolean = false,
) : AutoCloseable {
    private var lock: WifiLock? = null
    private var unavailable: Int = 0
    private val forcedSystemLease = AtomicBoolean(false)

    init {
        initialize(context, requested, allowRootForceLowLatency)
    }

    private fun initialize(
        context: Context,
        requested: Boolean,
        allowRootForceLowLatency: Boolean,
    ) {
        if (!requested) return
        if (!NetworkLease.onWifi(context)) {
            unavailable = 3
            return
        }
        try {
            val wifi =
                context
                    .getApplicationContext()
                    .getSystemService<WifiManager?>(WifiManager::class.java)
            if (wifi != null) {
                lock =
                    wifi.createWifiLock(
                        WifiManager.WIFI_MODE_FULL_LOW_LATENCY,
                        "HomePodBridge:audio",
                    )
                lock!!.setReferenceCounted(false)
                lock!!.acquire()
            }
        } catch (denied: SecurityException) {
            close()
            unavailable = 4
        } catch (unsupported: RuntimeException) {
            close()
            unavailable = 5
        }
        // Android の標準 WifiLock は前面かつ画面点灯中のみ有効のため、root 環境では
        // 背面再生・画面オフ中も Wi-Fi 省電力スリープ／オフチャネルスキャンを抑止する。
        if (allowRootForceLowLatency && unavailable != 3) {
            if (acquireSystemLowLatency()) {
                forcedSystemLease.set(true)
            }
        }
    }

    fun status(context: Context): Int {
        if (forcedSystemLease.get() && NetworkLease.onWifi(context)) return 6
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

    override fun close() {
        val current: WifiLock? = lock
        lock = null
        if (current != null && current.isHeld()) {
            try {
                current.release()
            } catch (ignored: RuntimeException) {}
        }
        if (forcedSystemLease.compareAndSet(true, false)) {
            releaseSystemLowLatency()
        }
    }

    companion object {
        private const val TAG = "HomePodBridge"
        private const val ROOT_CMD_TIMEOUT_MS = 1500L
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
                    runRootWifiCommand("cmd wifi force-low-latency-mode disabled")
                    Log.i(TAG, "Wi-Fi system low-latency mode restored (root)")
                }
            }
        }

        private fun runRootWifiCommand(command: String): Boolean {
            var process: Process? = null
            return try {
                process =
                    ProcessBuilder("su", "-c", command)
                        .redirectErrorStream(true)
                        .start()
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
                context.getSystemService<ConnectivityManager?>(ConnectivityManager::class.java) ?: return false
            var network = manager.getBoundNetworkForProcess()
            if (network == null) network = manager.getActiveNetwork()
            val capabilities: NetworkCapabilities? =
                if (network == null) null else manager.getNetworkCapabilities(network)
            return capabilities != null &&
                capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }
    }
}

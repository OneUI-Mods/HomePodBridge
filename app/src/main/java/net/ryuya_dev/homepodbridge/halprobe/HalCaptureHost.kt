package net.ryuya_dev.homepodbridge.halprobe

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.LocalSocketAddress.Namespace
import android.os.Looper
import java.io.DataOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.BooleanSupplier
import kotlin.jvm.JvmStatic
import net.ryuya_dev.homepodbridge.compat.DexSymbols
import net.ryuya_dev.homepodbridge.compat.compatibleMethod
import org.json.JSONObject

/** 認証済みのソケットごとに、待機・再開を含めて root 側でポリシーを管理する。 */
object HalCaptureHost {
    /** null は端末の既定値を維持し、変更も復元も行わないことを表す。 */
    internal fun reserveTarget(mode: String, verified: Boolean): Int? {
        if (!verified) {
            if (mode.endsWith("-short") || mode.startsWith("test-target-"))
                throw SecurityException("Unverified HAL layout")
            return null
        }
        return when (mode) {
            "test-target-752" -> 752
            "test-target-768" -> 768
            else -> 800
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val result = JSONObject()
        var allocations: Boolean = false
        var captureEntered: Boolean = false
        var state: ReadOnlyHalState? = null
        var baseline: String? = null
        var registration: String? = null
        val periods = arrayOf<HalPeriodExperiment?>(null, null)
        try {
            if (
                (args.size != 3 && args.size != 5) ||
                    (UUID.fromString(args[0]).toString() != args[0]) ||
                    !args[2].matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+".toRegex()) ||
                    args[2].length > 255
            )
                throw SecurityException()
            val shortPeriod = args[1].endsWith("-short")
            val process = HalPortProbe.rootPreflight()
            val target = reserveTarget(args[1], VerifiedHalLayout.supports(process.service))
            state = ReadOnlyHalState()
            baseline = state.snapshot().toString()
            if (Looper.myLooper() == null) Looper.prepare()
            val activity = DexSymbols.findClass("android.app.ActivityThread")
            val thread = activity.compatibleMethod("systemMain").invoke(null)
            val context: Context? =
                activity.compatibleMethod("getSystemContext").invoke(thread) as Context?
            val bridgeUid =
                context!!
                    .getPackageManager()
                    .getApplicationInfo("net.ryuya_dev.homepodbridge", 0)
                    .uid
            val selectedUid = context!!.getPackageManager().getApplicationInfo(args[2], 0).uid
            if (selectedUid == bridgeUid) throw SecurityException("Cannot capture Bridge itself")
            val scope = CaptureScope.parse(args[1], selectedUid, bridgeUid)
            if (args.size == 5 && !shortPeriod) throw SecurityException()
            val timing: PhoneTiming? =
                if (args.size == 5) PhoneTiming(args[3].toInt(), args[4].toInt())
                else PhoneTiming.fastest()
            LocalSocket().use { socket ->
                socket.connect(LocalSocketAddress("hpb-live-" + args[0], Namespace.ABSTRACT))
                if (socket.getPeerCredentials().getUid() != bridgeUid)
                    throw SecurityException("Bridge client required")
                val stopped = AtomicBoolean()
                val control =
                    Thread(
                        Runnable {
                            try {
                                socket.getInputStream().read()
                            } catch (ignored: IOException) {} finally {
                                stopped.set(true)
                                try {
                                    socket.close()
                                } catch (ignored: IOException) {}
                            }
                        },
                        "HomePod-HAL-client",
                    )
                control.setDaemon(true)
                control.start()
                allocations = true
                (if (shortPeriod)
                        HalQueueMapping.PreparedWorker(
                            args[0],
                            if (scope!!.zeroOnly) ProbeScenario.LIVE_ZERO else ProbeScenario.LIVE,
                        )
                    else null)
                    .use { prepared ->
                        RegisteredPolicy(
                                context!!,
                                scope!!,
                                RegisteredPolicy.BeforeRoute { address: String? ->
                                    // BeforeRoute 内で失敗しても自分の登録ポートを確実に照合できるよう先に記録する。
                                    registration = address
                                    if (shortPeriod) {
                                        if (stopped.get()) throw IOException("Client stopped")
                                        periods[0] = HalPeriodExperiment(address, false, timing!!)
                                        periods[1] = HalPeriodExperiment(address, true, timing!!)
                                    }
                                },
                            )
                            .use { policy ->
                                registration = policy.address
                                val output = socket.getOutputStream()
                                val ready = HalPortProbe.Ready {
                                    HalCaptureReady(
                                            policy.address,
                                            if (shortPeriod) timing!!.reserveFrames else target,
                                        )
                                        .write(DataOutputStream(output), args[0])
                                }
                                if (shortPeriod) {
                                    result.put(
                                        "shortPeriod",
                                        HalPeriodExperiment.requireOutput(
                                            state,
                                            policy.address,
                                            timing!!,
                                        ),
                                    )
                                    captureEntered = true
                                    result.put(
                                        "capture",
                                        HalPortProbe.livePeriodCapture(
                                            policy.address,
                                            UUID.fromString(args[0]),
                                            scope.zeroOnly,
                                            scope.pulse,
                                            output,
                                            BooleanSupplier { stopped.get() },
                                            ready,
                                            socket.getFileDescriptor(),
                                            HalPortProbe.Ready {
                                                periods[1]!!.close()
                                                periods[0]!!.close()
                                                if (stopped.get())
                                                    throw IOException("Client stopped")
                                            },
                                            timing!!,
                                        ),
                                    )
                                } else {
                                    captureEntered = true
                                    result.put(
                                        "capture",
                                        HalPortProbe.inputSession(
                                            policy.address,
                                            UUID.fromString(args[0]),
                                            target,
                                            false,
                                            true,
                                            scope.zeroOnly,
                                            scope.pulse,
                                            output,
                                            BooleanSupplier { stopped.get() },
                                            ready,
                                            socket.getFileDescriptor(),
                                        ),
                                    )
                                }
                            }
                    }
            }
        } catch (failure: Throwable) {
            try {
                result.put("failure", failure.javaClass.getSimpleName())
                failure.message?.take(200)?.let { result.put("failureMessage", it) }
            } catch (ignored: Exception) {}
        }
        for (i in periods.indices.reversed()) if (periods[i] != null)
            try {
                periods[i]!!.close()
            } catch (error: Exception) {
                try {
                    result.put("periodCleanupFailure", error.javaClass.getSimpleName())
                } catch (ignored: Exception) {}
            }
        var periodClean: Boolean = true
        for (period in periods) if (period != null && !period.cleanupConfirmed())
            periodClean = false
        try {
            result.put("periodCleanupConfirmed", periodClean)
        } catch (ignored: Exception) {}
        try {
            var restored: Boolean = !allocations
            var ownedReleased: Boolean = !allocations
            if (allocations && state != null)
                for (i in 0..59) {
                    val after = state.snapshot()
                    restored = baseline == after.toString()
                    var ownPort: Boolean = false
                    val ports = after!!.getJSONArray("ports")
                    for (j in 0 until ports.length()) if (
                        registration != null &&
                            registration == ports.getJSONObject(j).optString("address")
                    )
                        ownPort = true
                    val capture = result.optJSONObject("capture")
                    ownedReleased =
                        isOwnedCleanupConfirmed(
                            allocations = allocations,
                            registration = registration,
                            captureEntered = captureEntered,
                            ownPortPresent = ownPort,
                            ownedInputReleased =
                                capture != null && capture.optBoolean("ownedInputReleased"),
                        )
                    if (restored || ownedReleased) break
                    Thread.sleep(50)
                }
            result
                .put("resourcesRestoredExactly", restored)
                .put("ownedResourcesReleased", ownedReleased)
                .put("noAllocations", !allocations)
            if (!restored && baseline != null)
                result.put("before", JSONObject(baseline)).put("after", state!!.snapshot())
        } catch (uncertain: Exception) {
            try {
                result.put("resourcesRestoredExactly", false)
            } catch (ignored: Exception) {}
        }
        println(result)
        System.out.flush()
        if (
            periodClean &&
                (result.optBoolean("resourcesRestoredExactly") ||
                    result.optBoolean("ownedResourcesReleased"))
        )
            System.exit(0)
    }

    /**
     * 自プロセスが確保した HAL リソースが完全に解放されたかを判定する。
     *
     * キャプチャ入力セッション開始前（`RegisteredPolicy` / 短縮ミキサー周期準備段階）に失敗した場合、 自分の仮想出力ポートが HAL
     * から消えていれば他アプリの再生状態変化に関わらず解放済みとみなす。
     */
    internal fun isOwnedCleanupConfirmed(
        allocations: Boolean,
        registration: String?,
        captureEntered: Boolean,
        ownPortPresent: Boolean,
        ownedInputReleased: Boolean,
    ): Boolean {
        if (!allocations) return true
        if (ownPortPresent) return false
        if (!captureEntered) return true
        return registration != null && ownedInputReleased
    }
}

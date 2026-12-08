package net.ryuya_dev.homepodbridge

import android.content.Context
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import net.ryuya_dev.homepodbridge.halprobe.PhoneTiming
import net.ryuya_dev.homepodbridge.halprobe.PolicyRegistration
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.SequenceInputStream
import java.lang.ProcessBuilder.Redirect
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.LongSupplier
import kotlin.concurrent.Volatile
import kotlin.jvm.JvmField
import kotlin.jvm.JvmOverloads
import org.json.JSONObject

/* App side of a root-owned playback policy. LocalSocket close is immediate and cancels capture. */
class RootHalInput
private constructor(
    context: Context,
    source: String,
    whole: Boolean,
    zero: Boolean,
    pulse: Boolean,
    testTarget: Int,
    shortPeriod: Boolean,
    timing: PhoneTiming? = if (shortPeriod) PhoneTiming.fastest() else null,
) : AutoCloseable {
    class StartupException(cause: Throwable?, safe: Boolean) :
        IOException("Dedicated capture unavailable", cause) {
        @JvmField val safeFallback: Boolean

        init {
            safeFallback = safe
        }
    }

    @JvmField val nonce: String? = UUID.randomUUID().toString()
    private var process: Process? = null
    private var socket: LocalSocket? = null
    private var data: InputStream? = null
    private val finished: CountDownLatch = CountDownLatch(1)
    @Volatile private var result: JSONObject? = null
    @JvmField var registration: String? = null

    @JvmOverloads
    constructor(
        context: Context,
        source: String,
        whole: Boolean,
        zero: Boolean,
        pulse: Boolean,
        testTarget: Int = 800,
    ) : this(context, source, whole, zero, pulse, testTarget, false)

    constructor(
        context: Context,
        source: String,
        whole: Boolean,
        zero: Boolean,
        pulse: Boolean,
        shortPeriod: Boolean,
    ) : this(context, source, whole, zero, pulse, 800, shortPeriod)

    constructor(
        context: Context,
        source: String,
        whole: Boolean,
        zero: Boolean,
        pulse: Boolean,
        timing: PhoneTiming?,
    ) : this(context, source, whole, zero, pulse, 800, timing != null, timing)

    init {
        var hostConnected = false
        try {
            if (
                testTarget != 800 &&
                    ((testTarget != 752 && testTarget != 768) || !zero || whole || pulse)
            )
                throw SecurityException(
                    "Only fixed self-UID zero tests may change the candidate reserve"
                )
            if (
                BridgeState.connected ||
                    BridgeState.volume != 0 ||
                    !source.matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+".toRegex())
            )
                throw SecurityException()
            val apk = context.getApplicationInfo().sourceDir
            if (!apk.matches("/data/app/[A-Za-z0-9_=/+.~-]+/base\\.apk".toRegex()))
                throw SecurityException()
            var mode: String? =
                if (zero)
                    (if (pulse) "test-cycle" else if (whole) "test-whole" else "test-selected")
                else if (whole) "whole" else "selected"
            if (testTarget != 800) mode = "test-target-" + testTarget
            if (shortPeriod) {
                if (testTarget != 800) throw SecurityException()
                mode = mode + "-short"
            }
            LocalServerSocket("hpb-live-" + nonce).use { server ->
                process =
                    ProcessBuilder(
                            "su",
                            "-c",
                            ("CLASSPATH='" +
                                apk +
                                "' exec app_process /system/bin " +
                                "net.ryuya_dev.homepodbridge.halprobe.HalCaptureHost " +
                                nonce +
                                " " +
                                mode +
                                " " +
                                source +
                                (if (shortPeriod)
                                    " " + timing!!.periodMs + " " + timing!!.reserveFrames
                                else "")),
                        )
                        .redirectError(Redirect.to(File("/dev/null")))
                        .start()
                val app = context.getApplicationContext()
                val monitor =
                    Thread(
                        Runnable {
                            try {
                                BufferedReader(
                                        InputStreamReader(
                                            process!!.getInputStream(),
                                            StandardCharsets.UTF_8,
                                        )
                                    )
                                    .use { input ->
                                        var line: String? = null
                                        while ((input.readLine().also { line = it }) != null) if (
                                            line!!.startsWith("{") && line!!.length <= 16384
                                        ) {
                                            result = JSONObject(line)
                                            finished.countDown()
                                            app.openFileOutput(
                                                    "last-hal-capture.txt",
                                                    Context.MODE_PRIVATE,
                                                )
                                                .use { output ->
                                                    output.write(
                                                        ("nonce=" + nonce + "\n" + line)
                                                            .toByteArray(StandardCharsets.UTF_8)
                                                    )
                                                }
                                        }
                                    }
                            } catch (ignored: Exception) {} finally {
                                finished.countDown()
                            }
                        },
                        "HomePod-HAL-result",
                    )
                monitor.setDaemon(true)
                monitor.start()
                val poll = StructPollfd()
                poll.fd = server.getFileDescriptor()
                poll.events = OsConstants.POLLIN.toShort()
                val polls = arrayOf<StructPollfd?>(poll)
                val deadline: Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (System.nanoTime() < deadline && process!!.isAlive()) {
                    Os.poll(polls, 100)
                    if ((poll.revents.toInt() and OsConstants.POLLIN) != 0) break
                }
                if ((poll.revents.toInt() and OsConstants.POLLIN) == 0)
                    throw IOException("No HAL host")
                socket = server.accept()
                hostConnected = true
                socket!!.setSoTimeout(if (shortPeriod) 16000 else 8000)
                if (socket!!.getPeerCredentials().getUid() != 0)
                    throw SecurityException("Root host required")
                val input = DataInputStream(socket!!.getInputStream())
                if (input.readInt() != 0x48505231 || input.readUTF() != nonce)
                    throw SecurityException("Capture handshake mismatch")
                registration = input.readUTF()
                if (!PolicyRegistration.isValid(registration))
                    throw SecurityException()
                val header = ByteArray(24)
                input.readFully(header)
                val payload = ByteBuffer.wrap(header).getInt(4)
                if (payload != 88 && payload != 176) throw IOException("Invalid HAL block")
                val first = ByteArray(24 + payload)
                System.arraycopy(header, 0, first, 0, header.size)
                input.readFully(first, 24, payload)
                // Decode it before accepting the backend. The first record may represent idle
                // silence.
                PcmPipe(
                        Channels.newChannel(ByteArrayInputStream(first)),
                        true,
                        LongSupplier { System.nanoTime() },
                        PcmPipe.HAL_MAGIC,
                    )
                    .read(ByteBuffer.allocateDirect(176))
                socket!!.setSoTimeout(3000)
                data =
                    SequenceInputStream(
                        ByteArrayInputStream(first),
                        socket!!.getInputStream(),
                    )
            }
        } catch (unavailable: Throwable) {
            close()
            // ホストがソケット接続前（su 拒否・起動失敗など）に終了しており HAL 未操作であれば安全にフォールバック可能
            val safe = awaitCleanup(5000) || (!hostConnected && result == null && process?.isAlive != true)
            throw RootHalInput.StartupException(unavailable, safe)
        }
    }

    fun input(): InputStream? {
        return data
    }

    fun awaitCleanup(milliseconds: Long): Boolean {
        if (process == null) return true
        try {
            finished.await(milliseconds, TimeUnit.MILLISECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val report: JSONObject? = result
        return report != null &&
            report.optBoolean("periodCleanupConfirmed", true) &&
            (report.optBoolean("resourcesRestoredExactly") ||
                report.optBoolean("ownedResourcesReleased"))
    }

    override fun close() {
        try {
            if (socket != null) socket!!.close()
        } catch (ignored: IOException) {}
        try {
            if (process != null) process!!.getOutputStream().close()
        } catch (ignored: IOException) {}
    }

    companion object {
        private const val AIDL_R_SUBMIX_DESCRIPTOR = "android.hardware.audio.core.IModule"
        private const val AIDL_R_SUBMIX_SERVICE = "$AIDL_R_SUBMIX_DESCRIPTOR/r_submix"
        private const val PINNED_AUDIOSERVER_SHA256 =
            "78d47cf72768eff61e5e47ad96c5cd10e6779b97301cf01c135bccda05c9e201"
        @Volatile private var cachedDedicatedHalAvailable: Boolean? = null
        @Volatile private var cachedShortMixerPeriodAvailable: Boolean? = null

        /**
         * 端末が専用 HAL 経路の対応対象（AIDL `IModule/r_submix` V3/V4 + 既知公式ハッシュ）を搭載しているかを軽量判定する。
         * HIDL Audio HAL 端末（arrows 等）では即座に false を返し、Pixel 9 (V4) や Galaxy (V3) では true を返す。
         */
        @JvmStatic
        fun isDedicatedHalAvailable(): Boolean {
            cachedDedicatedHalAvailable?.let { return it }
            val detected =
                try {
                    val manager = Class.forName("android.os.ServiceManager")
                    val checkService = manager.getMethod("checkService", String::class.java)
                    val binder =
                        checkService.invoke(null, AIDL_R_SUBMIX_SERVICE) as? android.os.IBinder
                    if (binder == null) {
                        false
                    } else {
                        checkAidlCompatibility(binder)
                    }
                } catch (_: Throwable) {
                    // 非公開 API アクセス制限時のみ従来どおり実行時フォールバックに委ねる
                    true
                }
            cachedDedicatedHalAvailable = detected
            return detected
        }

        /**
         * 短縮ミキサー周期（バイナリ固定オフセット依存）が現在の端末ビルドでサポートされているかを事前判定する。
         * 非対応ビルド（Pixel 9 V4 等）では不要な初回起動失敗・リトライ遅延を省き、直接通常の専用 HAL FMQ 経路へ進む。
         */
        @JvmStatic
        fun isShortMixerPeriodAvailable(): Boolean {
            cachedShortMixerPeriodAvailable?.let { return it }
            val supported =
                try {
                    val file = File("/system/bin/audioserver")
                    if (!file.canRead() || file.length() <= 0L || file.length() > 4194304L) {
                        // 読み取り権限がない場合のみ従来の実行時フォールバックに委ねる
                        true
                    } else {
                        val digest = java.security.MessageDigest.getInstance("SHA-256")
                        file.inputStream().use { input ->
                            val buf = ByteArray(16384)
                            while (true) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                digest.update(buf, 0, read)
                            }
                        }
                        val hex = digest.digest().joinToString("") { "%02x".format(it) }
                        hex == PINNED_AUDIOSERVER_SHA256
                    }
                } catch (_: Throwable) {
                    true
                }
            cachedShortMixerPeriodAvailable = supported
            return supported
        }

        private fun checkAidlCompatibility(binder: android.os.IBinder): Boolean {
            val version = transactReadInt(binder, 16777215) ?: return true
            val hash = transactReadString(binder, 16777214) ?: return true
            return net.ryuya_dev.homepodbridge.halprobe.ReadOnlyHalState.isSupportedVersionHash(
                version,
                hash,
            )
        }

        private fun transactReadInt(binder: android.os.IBinder, code: Int): Int? {
            val input = android.os.Parcel.obtain()
            val reply = android.os.Parcel.obtain()
            return try {
                input.writeInterfaceToken(AIDL_R_SUBMIX_DESCRIPTOR)
                if (!binder.transact(code, input, reply, 0)) null
                else {
                    reply.readException()
                    reply.readInt()
                }
            } catch (_: Throwable) {
                null
            } finally {
                input.recycle()
                reply.recycle()
            }
        }

        private fun transactReadString(binder: android.os.IBinder, code: Int): String? {
            val input = android.os.Parcel.obtain()
            val reply = android.os.Parcel.obtain()
            return try {
                input.writeInterfaceToken(AIDL_R_SUBMIX_DESCRIPTOR)
                if (!binder.transact(code, input, reply, 0)) null
                else {
                    reply.readException()
                    reply.readString()
                }
            } catch (_: Throwable) {
                null
            } finally {
                input.recycle()
                reply.recycle()
            }
        }
    }
}

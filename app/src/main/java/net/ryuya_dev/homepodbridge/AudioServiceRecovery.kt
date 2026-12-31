package net.ryuya_dev.homepodbridge

import android.content.Context
import java.io.File
import java.io.IOException
import java.lang.ProcessBuilder.Redirect
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.List
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import kotlin.jvm.JvmOverloads
import kotlin.jvm.JvmStatic
import net.ryuya_dev.homepodbridge.halprobe.AudioHalProcess
import net.ryuya_dev.homepodbridge.halprobe.AudioHalService
import org.json.JSONObject

/** DUMP 権限で保護された明示的な操作で、残留した自分の試験経路だけを復旧する。 */
object AudioServiceRecovery {
    @JvmStatic
    fun validNonce(value: String?): Boolean {
        try {
            return value != null && UUID.fromString(value).toString() == value
        } catch (invalid: IllegalArgumentException) {
            return false
        }
    }

    @JvmStatic
    fun onlyUnstartedOwnedRoute(dump: String, nonce: String): Boolean {
        if (!AudioServiceRecovery.validNonce(nonce)) return false
        val expected: String =
            ("SubmixRoutes:\n - AudioDeviceAddress{id: HomePodBridgeDirect:" +
                nonce +
                "}: Input closed, standby, refcount: 0, framesRead: 0;" +
                " Output open, standby, framesWritten: 0")
        return dump.replace("\r", "").trim { it <= ' ' } == expected
    }

    @JvmStatic
    fun onlyOwnedZeroRoute(dump: String, nonce: String?): Boolean {
        if (!AudioServiceRecovery.validNonce(nonce)) return false
        val prefix =
            Pattern.quote(
                "SubmixRoutes:\n - AudioDeviceAddress{id: HomePodBridgeDirect:" +
                    nonce +
                    "}: Input ",
            )
        return dump
            .replace("\r", "")
            .trim { it <= ' ' }
            .matches(
                (prefix +
                        "(?:closed, (?:standby|active), refcount: 0|open, (?:standby|active), refcount:" +
                        " 1), framesRead: [0-9]+; Output (?:open|closed), (?:standby|active)," +
                        " framesWritten: [0-9]+")
                    .toRegex(),
            )
    }

    @JvmStatic
    @Throws(Exception::class)
    private fun ownsZeroJournal(nonce: String, epoch: String): Boolean {
        val journal = Path.of("/data/local/tmp/homepod-direct-" + nonce + ".json")
        if (
            Files.isSymbolicLink(journal) ||
                Files.size(journal) > 65536 ||
                ((Files.getAttribute(
                        journal,
                        "unix:uid",
                        LinkOption.NOFOLLOW_LINKS,
                    ) as Number)
                    .toInt() != 0)
        )
            return false
        val saved = JSONObject(String(Files.readAllBytes(journal), Charsets.UTF_8))
        return saved.optBoolean("zeroOnly", false) && epoch == saved.getString("epoch")
    }

    @JvmStatic
    fun restart(context: Context, nonce: String?): String? {
        if (
            !AudioServiceRecovery.validNonce(nonce) ||
                BridgeState.connected ||
                BridgeState.volume != 0
        )
            return "RECOVERY_REFUSED"
        try {
            val apk = context.getApplicationInfo().sourceDir
            if (!apk.matches("/data/app/[A-Za-z0-9_=/+.~-]+/base\\.apk".toRegex()))
                return "RECOVERY_REFUSED"
            return run(
                    List.of<String?>(
                        "su",
                        "-c",
                        ("CLASSPATH='" +
                            apk +
                            "' exec app_process /system/bin" +
                            " net.ryuya_dev.homepodbridge.AudioServiceRecovery " +
                            nonce),
                    ),
                    256,
                    20,
                )!!
                .trim { it <= ' ' }
        } catch (unavailable: Exception) {
            return "RECOVERY_UNAVAILABLE"
        }
    }

    @JvmStatic
    @JvmOverloads
    @Throws(Exception::class)
    fun run(
        args: MutableList<String?>?,
        maximum: Int,
        seconds: Int,
        retainFailure: Boolean = false,
    ): String? {
        val process = ProcessBuilder(args).redirectError(Redirect.to(File("/dev/null"))).start()
        val watchdog = Executors.newSingleThreadScheduledExecutor()
        val timeout =
            watchdog.schedule<Process?>(
                Callable { process.destroyForcibly() },
                seconds.toLong(),
                TimeUnit.SECONDS,
            )
        try {
            val output = process.getInputStream().readNBytes(maximum + 1)
            if (
                output.size > maximum ||
                    !process.waitFor(seconds.toLong(), TimeUnit.SECONDS) ||
                    (!retainFailure && process.exitValue() != 0)
            )
                throw IOException("Recovery command unavailable")
            return String(output, StandardCharsets.UTF_8)
        } finally {
            timeout.cancel(false)
            watchdog.shutdownNow()
            process.destroy()
        }
    }

    internal fun verifiedRestartTarget(
        nonce: String,
        original: AudioHalProcess,
        audioDump: String,
        routes: String,
        ownsJournal: (String, String) -> Boolean,
        property: (String) -> String,
        current: () -> AudioHalProcess,
    ): AudioHalService {
        val owner =
            audioDump
                .lineSequence()
                .map { it.trimStart() }
                .singleOrNull { it.startsWith("mAudioModeOwner:") }
        if (owner?.startsWith("mAudioModeOwner: AudioDeviceBroker\$AudioModeInfo[mMode=0,") != true)
            throw SecurityException("Normal audio mode required")
        if (
            !onlyUnstartedOwnedRoute(routes, nonce) &&
                !(onlyOwnedZeroRoute(routes, nonce) && ownsJournal(nonce, original.epoch))
        )
            throw SecurityException("Route ownership unconfirmed")
        // 再起動の直前に同じ実行ファイル、UID、PID と起動時刻を再確認する。
        if (property(original.service.stateProperty) != "running" || current() != original)
            throw SecurityException("Audio service changed")
        return original.service
    }

    private fun routes(): String = run(List.of("dumpsys", AudioHalProcess.MODULE), 8192, 3)!!

    private fun property(name: String): String = run(List.of("getprop", name), 128, 2)!!.trim()

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            require(args.size == 1 && validNonce(args[0]))
            val original = AudioHalProcess.current()
            val service =
                verifiedRestartTarget(
                    args[0],
                    original,
                    run(List.of("dumpsys", "audio"), 1048576, 4)!!,
                    routes(),
                    ::ownsZeroJournal,
                    ::property,
                    AudioHalProcess.Companion::current,
                )
            run(List.of("setprop", "ctl.restart", service.initName), 128, 2)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
            while (System.nanoTime() < deadline) {
                try {
                    val replacement = AudioHalProcess.current()
                    if (
                        replacement.pid != original.pid &&
                            replacement.service == service &&
                            property(service.stateProperty) == "running" &&
                            AudioHalProcess.routesEmpty(routes())
                    ) {
                        println("RECOVERY_COMPLETE")
                        return
                    }
                } catch (restarting: Exception) {
                    // init による再起動中は一時的にサービスが見つからなくなる。
                }
                Thread.sleep(200)
            }
            println("RECOVERY_NOT_CONFIRMED")
        } catch (refused: Exception) {
            println("RECOVERY_REFUSED")
        }
    }
}

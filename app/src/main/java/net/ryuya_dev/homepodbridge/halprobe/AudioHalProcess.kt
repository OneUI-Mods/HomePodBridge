package net.ryuya_dev.homepodbridge.halprobe

import java.nio.file.Files
import java.nio.file.Path
import net.ryuya_dev.homepodbridge.AudioServiceRecovery

/** 実行ファイルと init サービスの組は固定し、外部からサービス名を受け取らない。 */
internal enum class AudioHalService(val executable: String, val initName: String) {
    QUALCOMM("/vendor/bin/hw/audiohalservice.qti", "vendor.audio-hal-aidl"),
    SAMSUNG("/vendor/bin/hw/secaudiohalaidl", "vendor.secaudiohal-aidl"),
    HIDL("/vendor/bin/hw/android.hardware.audio.service", "vendor.audio-hal"),
    REFERENCE(
        "/vendor/bin/hw/android.hardware.audio.service-aidl.example",
        "vendor.audio-hal-aidl",
    );

    val stateProperty: String
        get() = "init.svc.$initName"
}

/** 登録中の r_submix を起点にする。サービス名や配置済みのファイルから PID を推測しない。 */
internal data class AudioHalProcess(
    val service: AudioHalService,
    val pid: String,
    val startTime: String,
) {
    val epoch: String
        get() = "$pid:$startTime"

    companion object {
        const val MODULE = "${ReadOnlyHalState.DESCRIPTOR}/r_submix"
        private val validPid = Regex("[1-9][0-9]{0,6}")
        private val audioUid = Regex("""Uid:[ \t]+1041[ \t]+1041[ \t]+1041[ \t]+1041[ \t]*""")
        private val emptyRoutes = Regex("""SubmixRoutes:\n[ \t]*<Empty>""")

        fun routesEmpty(dump: String): Boolean =
            emptyRoutes.matches(dump.replace("\r\n", "\n").trim())

        private fun readProc(path: Path): String = String(Files.readAllBytes(path), Charsets.UTF_8)

        fun current(): AudioHalProcess {
            val pid =
                AudioServiceRecovery.run(java.util.List.of("dumpsys", "--pid", MODULE), 128, 3)!!
                    .trim()
            if (!validPid.matches(pid) || pid == "1")
                throw SecurityException("Module PID unavailable")
            val proc = Path.of("/proc", pid)
            val stat = readProc(proc.resolve("stat"))
            val process =
                identify(
                    pid,
                    readProc(proc.resolve("cmdline")),
                    Files.readSymbolicLink(proc.resolve("exe")).toString(),
                    readProc(proc.resolve("status")),
                    stat,
                )
            if (startTime(pid, readProc(proc.resolve("stat"))) != process.startTime)
                throw SecurityException("Module changed during inspection")
            return process
        }

        fun identify(
            pid: String,
            command: String,
            executable: String,
            status: String,
            stat: String,
        ): AudioHalProcess {
            val service =
                AudioHalService.entries.singleOrNull { it.executable == executable }
                    ?: throw SecurityException("Unexpected module executable")
            val uid = status.lineSequence().singleOrNull { it.startsWith("Uid:") }
            if (
                command.substringBefore('\u0000') != executable ||
                    uid == null ||
                    !audioUid.matches(uid)
            )
                throw SecurityException("Unexpected module identity")
            if (
                status.lineSequence().any {
                    it.startsWith("State:") &&
                        it.substringAfter(':').trimStart().firstOrNull() in listOf('T', 't')
                }
            )
                throw SecurityException("Module already stopped")
            return AudioHalProcess(service, pid, startTime(pid, stat))
        }

        private fun startTime(pid: String, stat: String): String {
            // comm に空白や閉じ括弧があっても、最後の閉じ括弧の後から第 22 フィールドを数える。
            val end = stat.lastIndexOf(") ")
            if (
                !validPid.matches(pid) ||
                    pid == "1" ||
                    !stat.startsWith("$pid (") ||
                    end < pid.length + 2
            )
                throw SecurityException("Invalid module stat")
            val start = stat.substring(end + 2).split(Regex("\\s+")).getOrNull(19)
            if (start == null || !start.matches(Regex("[0-9]+")) || start.toLongOrNull() == null)
                throw SecurityException("Module start time unavailable")
            return start
        }
    }
}

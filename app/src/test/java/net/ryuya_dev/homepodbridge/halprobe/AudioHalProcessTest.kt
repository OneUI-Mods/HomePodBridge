package net.ryuya_dev.homepodbridge.halprobe

import net.ryuya_dev.homepodbridge.AudioServiceRecovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioHalProcessTest {
    private val nonce = "12345678-1234-5678-1234-567812345678"
    private val normal = "  mAudioModeOwner: AudioDeviceBroker\$AudioModeInfo[mMode=0, mPid=0]"
    private val dump =
        "SubmixRoutes:\n - AudioDeviceAddress{id: HomePodBridgeDirect:$nonce}: " +
            "Input closed, standby, refcount: 0, framesRead: 0; Output open, standby, framesWritten: 0"
    private val samsung = "/vendor/bin/hw/secaudiohalaidl"
    private val hidl = "/vendor/bin/hw/android.hardware.audio.service"
    private val uid = "Uid:\t1041\t1041\t1041\t1041"
    private val stat = "274 (audio ) hal) S " + "0 ".repeat(18) + "38929 0 0\n"

    private fun process(
        executable: String = samsung,
        command: String = "$executable\u0000",
        status: String = "Name:\taudio\nState:\tS (sleeping)\n$uid\n",
        pid: String = "274",
        fields: String = stat,
    ) = AudioHalProcess.identify(pid, command, executable, status, fields)

    private fun target(
        original: AudioHalProcess = process(),
        audio: String = normal,
        routes: String = dump,
        journal: (String, String) -> Boolean = { _, _ -> false },
        property: (String) -> String = { "running" },
        current: () -> AudioHalProcess = { original },
    ) =
        AudioServiceRecovery.verifiedRestartTarget(
            nonce,
            original,
            audio,
            routes,
            journal,
            property,
            current,
        )

    @Test
    fun onlyTheFourExactExecutableAndInitPairsCanRestart() {
        val services =
            mapOf(
                samsung to "vendor.secaudiohal-aidl",
                hidl to "vendor.audio-hal",
                "/vendor/bin/hw/audiohalservice.qti" to "vendor.audio-hal-aidl",
                "/vendor/bin/hw/android.hardware.audio.service-aidl.example" to
                    "vendor.audio-hal-aidl",
            )
        assertEquals(services.keys, AudioHalService.entries.map { it.executable }.toSet())
        for ((path, name) in services) {
            val original = process(path, "$path\u0000--flag\u0000")
            assertEquals("274:38929", original.epoch)
            val properties = mutableListOf<String>()
            val service =
                target(
                    original,
                    property = {
                        properties.add(it)
                        "running"
                    },
                )
            assertEquals(listOf("init.svc.$name"), properties)
            assertEquals(name, service.initName)
            assertEquals(path, service.executable)
        }
    }

    @Test
    fun runningOtherHalOnExynosCannotSubstituteForRegisteredModule() {
        for (path in listOf(samsung, hidl)) {
            val original = process(path)
            assertThrows(SecurityException::class.java) {
                target(
                    original,
                    property = {
                        if (it == original.service.stateProperty) "stopped" else "running"
                    },
                )
            }
            assertThrows(SecurityException::class.java) {
                target(original, current = { process(if (path == samsung) hidl else samsung) })
            }
        }
    }

    @Test
    fun refusesLookalikesSpoofedArgumentsAndMixedOrDuplicateUids() {
        for (path in
            listOf(
                "/tmp/audiohalservice.qti",
                "$samsung.bak",
                "$hidl-aidl",
                "secaudiohalaidl",
                "/vendor/bin/hw/../hw/secaudiohalaidl",
                "$samsung;id",
                "/system/bin/audioserver",
            )) {
            assertThrows(SecurityException::class.java) { process(path) }
        }
        assertThrows(SecurityException::class.java) { process(command = "$hidl\u0000$samsung") }
        for (field in 0..3) {
            val ids = MutableList(4) { "1041" }
            ids[field] = "0"
            assertThrows(SecurityException::class.java) {
                process(status = "Uid: " + ids.joinToString(" "))
            }
        }
        for (status in listOf("", "$uid\n$uid", "$uid 1041", "$uid\nState:\tT (stopped)")) {
            assertThrows(SecurityException::class.java) { process(status = status) }
        }
    }

    @Test
    fun refusesMissingModulePidTruncatedStatAndPidReuse() {
        for (pid in listOf("", "0", "1", "-2", "274 275", "12345678", "275")) {
            assertThrows(SecurityException::class.java) { process(pid = pid) }
        }
        for (fields in
            listOf("274 (audio) S", stat.replace("38929", "-1"), stat.replace("38929", "x"))) {
            assertThrows(SecurityException::class.java) { process(fields = fields) }
        }
        assertThrows(SecurityException::class.java) {
            target(current = { process(fields = stat.replace("38929", "38930")) })
        }
        assertThrows(SecurityException::class.java) {
            target(current = { process(pid = "275", fields = stat.replace("274", "275")) })
        }
        assertEquals(
            AudioHalService.SAMSUNG,
            target(current = { process(fields = stat.replace("S 0", "R 4")) }),
        )
    }

    @Test
    fun requiresOneNormalModeOwnerAndOneOwnedRouteBeforeRestart() {
        for (audio in
            listOf("", normal.replace("=0,", "=2,"), "$normal\n$normal", "history: $normal")) {
            assertThrows(SecurityException::class.java) { target(audio = audio) }
        }
        for (routes in
            listOf("", dump + dump, dump.replace(nonce, "foreign"), "SubmixRoutes:\n <Empty>")) {
            assertThrows(SecurityException::class.java) {
                target(routes = routes, journal = { _, _ -> true })
            }
        }
        val started = dump.replace("framesWritten: 0", "framesWritten: 14")
        assertThrows(SecurityException::class.java) { target(routes = started) }
        val service =
            target(
                process(hidl),
                routes = started,
                journal = { id, epoch ->
                    id == nonce && epoch == "274:38929"
                },
            )
        assertEquals(AudioHalService.HIDL, service)
    }

    @Test
    fun acceptsOnlyAnEmptySubmixInventory() {
        assertTrue(AudioHalProcess.routesEmpty("SubmixRoutes:\n <Empty>\n"))
        assertTrue(AudioHalProcess.routesEmpty("SubmixRoutes:\r\n<Empty>\r\n"))
        assertFalse(AudioHalProcess.routesEmpty("SubmixRoutes:\n <Empty>\n$dump"))
        assertFalse(AudioHalProcess.routesEmpty("<Empty>"))
        assertFalse(AudioHalProcess.routesEmpty(""))
    }
}

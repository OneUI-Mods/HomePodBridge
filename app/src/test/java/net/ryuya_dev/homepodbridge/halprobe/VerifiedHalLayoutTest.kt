package net.ryuya_dev.homepodbridge.halprobe

import java.io.IOException
import net.ryuya_dev.homepodbridge.HalInspection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifiedHalLayoutTest {
    private val hashes =
        mapOf(
            "/system/bin/audioserver" to
                "78d47cf72768eff61e5e47ad96c5cd10e6779b97301cf01c135bccda05c9e201",
            "/vendor/lib64/libaudioserviceexampleimpl.so" to
                "ef1bad7d1ae1d66a6ac6b39a009fba43e00031bb9a3316e435965d4e91564d61",
            "/vendor/lib64/libnbaio_mono.so" to
                "c363ecab034babaa344163bc4aaf67dfe42945055c433e0640ba555b86d159aa",
        )

    @Test
    fun exynosAndReferenceModulesUseStockReserveWithoutReadingQualcommFiles() {
        for (service in
            listOf(AudioHalService.SAMSUNG, AudioHalService.HIDL, AudioHalService.REFERENCE)) {
            val verified = VerifiedHalLayout.supports(service) { error("Unexpected digest lookup") }
            assertFalse(verified)
            for (mode in
                listOf(
                    "selected",
                    "whole",
                    "test-selected",
                    "test-whole",
                    "test-cycle",
                )) assertNull(HalCaptureHost.reserveTarget(mode, verified))
            for (operation in
                listOf(
                    "policy-input",
                    "policy-route",
                    "policy-capture",
                    "policy-forward",
                    "policy-capture-poll",
                    "policy-capture-half",
                )) assertNull(HalPortProbe.policyTarget(operation, service))
            assertThrows(SecurityException::class.java) {
                HalPortProbe.policyTarget("policy-capture-fast", service)
            }
        }
    }

    @Test
    fun eachMissingOrChangedBinaryDisablesAllLayoutDependentTrials() {
        for (file in hashes.keys) {
            for (replacement in listOf(null, "0".repeat(64))) {
                val verified =
                    VerifiedHalLayout.supports(AudioHalService.QUALCOMM) {
                        if (it == file) replacement else hashes[it]
                    }
                assertFalse(verified)
                assertNull(HalCaptureHost.reserveTarget("selected", verified))
                for (mode in
                    listOf(
                        "selected-short",
                        "whole-short",
                        "test-cycle-short",
                        "test-target-752",
                        "test-target-768",
                    )) assertThrows(SecurityException::class.java) {
                    HalCaptureHost.reserveTarget(mode, verified)
                }
            }
        }
    }

    @Test
    fun retainsExistingTargetsOnlyForTheVerifiedCombination() {
        val verified = VerifiedHalLayout.supports(AudioHalService.QUALCOMM, hashes::get)
        assertTrue(verified)
        assertEquals(800, HalCaptureHost.reserveTarget("selected", verified))
        assertEquals(752, HalCaptureHost.reserveTarget("test-target-752", verified))
        assertEquals(768, HalCaptureHost.reserveTarget("test-target-768", verified))
    }

    @Test
    fun readOnlyInspectionFindsSamsungOrSubmixWithoutChangingExistingIndices() {
        val samsung = "/vendor/lib64/hw/libsecaudiohal_aidl.so"
        val submix = "/vendor/lib64/hw/audio.r_submix.default.so"
        val pipe = "/vendor/lib64/libnbaio_mono.so"
        for (files in listOf(setOf(samsung, submix, pipe), setOf(submix, pipe))) {
            val reader = { path: String ->
                if (path in files) byteArrayOf(1) else throw IOException()
            }
            assertEquals(
                if (samsung in files) samsung else submix,
                HalInspection.readImage(0, reader).first,
            )
            assertEquals(pipe, HalInspection.readImage(1, reader).first)
            assertEquals(submix, HalInspection.readImage(2, reader).first)
        }
        assertEquals(VerifiedHalLayout.MODULE, HalInspection.readImage(0) { byteArrayOf(1) }.first)
        assertThrows(IOException::class.java) { HalInspection.readImage(0) { throw IOException() } }
    }
}

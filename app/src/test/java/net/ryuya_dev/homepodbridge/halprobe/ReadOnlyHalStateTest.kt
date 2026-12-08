package net.ryuya_dev.homepodbridge.halprobe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadOnlyHalStateTest {
    @Test
    fun absentVendorModuleReachesTheExistingSecurityGuard() {
        assertThrows(SecurityException::class.java) { ReadOnlyHalState() }
    }

    @Test
    fun supportsVerifiedAidlV3AndV4HashesOnly() {
        assertTrue(
            ReadOnlyHalState.isSupportedVersionHash(3, "eb5f1f5af402830af56b50eb66bdd60fd8cc774e")
        )
        assertTrue(
            ReadOnlyHalState.isSupportedVersionHash(4, "bd0612235335e8a7bd07714095b17d06e54fbd0e")
        )
        assertFalse(
            ReadOnlyHalState.isSupportedVersionHash(4, "eb5f1f5af402830af56b50eb66bdd60fd8cc774e")
        )
        assertFalse(ReadOnlyHalState.isSupportedVersionHash(5, "bd0612235335e8a7bd07714095b17d06e54fbd0e"))
        assertFalse(ReadOnlyHalState.isSupportedVersionHash(3, null))
    }
}

package net.ryuya_dev.homepodbridge.halprobe

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Android 17 の負数プレフィックスを含む AudioPolicy 登録アドレス検証の単体テスト。 */
class PolicyRegistrationTest {
    @Test
    fun acceptsPositiveAndNegativeAndroid17Registrations() {
        assertTrue(PolicyRegistration.isValid("123:ap:7mixp:0"))
        assertTrue(PolicyRegistration.isValid("0:ap:0mixp:1"))
        assertTrue(PolicyRegistration.isValid("-740755611:ap:4mixp:0"))
        assertTrue(PolicyRegistration.isValid("-1:ap:12mixp:3"))
    }

    @Test
    fun rejectsMalformedOrInjectedRegistrations() {
        assertFalse(PolicyRegistration.isValid(null))
        assertFalse(PolicyRegistration.isValid(""))
        assertFalse(PolicyRegistration.isValid("--1:ap:4mixp:0"))
        assertFalse(PolicyRegistration.isValid("-740755611:ap:-4mixp:0"))
        assertFalse(PolicyRegistration.isValid("-740755611:ap:4mixp:-1"))
        assertFalse(PolicyRegistration.isValid("-740755611:ap:4mixp:0;id"))
        assertFalse(PolicyRegistration.isValid("foreign"))
    }
}

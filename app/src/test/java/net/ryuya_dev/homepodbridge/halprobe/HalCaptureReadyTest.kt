package net.ryuya_dev.homepodbridge.halprobe

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HalCaptureReadyTest {
    private val nonce = "12345678-1234-5678-1234-567812345678"
    private val address = "-101:ap:0mixp:4"

    private fun receive(
        message: HalCaptureReady,
        target: Int = 800,
        timing: PhoneTiming? = null,
        clientNonce: String = nonce,
    ): HalCaptureReady {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        message.write(output, nonce)
        output.writeInt(0x12345678)
        val input = DataInputStream(ByteArrayInputStream(bytes.toByteArray()))
        val ready = HalCaptureReady.read(input, clientNonce, target, timing)
        assertEquals(0x12345678, input.readInt())
        return ready
    }

    @Test
    fun preservesStockOrConfirmedReserveAndLeavesPcmAligned() {
        for (frames in listOf(null, 800, 752, 768)) {
            val message = HalCaptureReady(address, frames)
            assertEquals(message, receive(message, frames ?: 800))
        }
        val short = HalCaptureReady(address, 96)
        assertEquals(short, receive(short, timing = PhoneTiming(2, 96)))
    }

    @Test
    fun rejectsMismatchedTargetRegistrationOrSession() {
        val stock = HalCaptureReady(address, null)
        assertThrows(SecurityException::class.java) { receive(stock, 752) }
        assertThrows(SecurityException::class.java) {
            receive(stock, timing = PhoneTiming.fastest())
        }
        assertThrows(SecurityException::class.java) { receive(stock, clientNonce = "foreign") }
        assertThrows(SecurityException::class.java) { receive(HalCaptureReady("foreign", 800)) }
        assertThrows(SecurityException::class.java) { receive(HalCaptureReady(address, 752)) }
    }
}

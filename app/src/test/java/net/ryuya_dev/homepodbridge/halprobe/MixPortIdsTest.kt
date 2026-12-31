package net.ryuya_dev.homepodbridge.halprobe

import net.ryuya_dev.homepodbridge.halprobe.MixPortIds.Direction.INPUT
import net.ryuya_dev.homepodbridge.halprobe.MixPortIds.Direction.OUTPUT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MixPortIdsTest {
    class Tag(val tag: Int) {
        companion object {
            const val mix = 2
            const val input = 0
            const val output = 1
        }
    }

    class Port(@JvmField val ext: Tag, @JvmField val flags: Tag)

    @Test
    fun readsOnlyMixDirectionFromAidlUnionTags() {
        assertEquals(INPUT, MixPortIds.direction(Port(Tag(Tag.mix), Tag(Tag.input))))
        assertEquals(OUTPUT, MixPortIds.direction(Port(Tag(Tag.mix), Tag(Tag.output))))
        assertEquals(null, MixPortIds.direction(Port(Tag(1), Tag(Tag.output))))
        assertThrows(SecurityException::class.java) {
            MixPortIds.direction(Port(Tag(Tag.mix), Tag(10)))
        }
    }

    @Test
    fun periodExperimentsStillRequireTheVerifiedPortLayout() {
        VerifiedHalLayout.requirePeriodPorts(MixPortIds(3, 4))
        assertThrows(SecurityException::class.java) {
            VerifiedHalLayout.requirePeriodPorts(MixPortIds(19, 12))
        }
        assertThrows(SecurityException::class.java) {
            VerifiedHalLayout.requirePeriodPorts(MixPortIds(4, 3))
        }
    }

    @Test
    fun usesDirectionsRegardlessOfPortNumbersAndInventoryOrder() {
        assertEquals(MixPortIds(3, 4), MixPortIds.resolve(listOf(3 to OUTPUT, 4 to INPUT)))
        assertEquals(MixPortIds(19, 12), MixPortIds.resolve(listOf(12 to INPUT, 19 to OUTPUT)))
    }

    @Test
    fun rejectsMissingAmbiguousAndReusedMixNumbers() {
        for (ports in
            listOf(
                emptyList(),
                listOf(3 to OUTPUT),
                listOf(4 to INPUT),
                listOf(3 to OUTPUT, 4 to INPUT, 7 to INPUT),
                listOf(3 to OUTPUT, 4 to INPUT, 9 to OUTPUT),
                listOf(3 to OUTPUT, 3 to INPUT),
                listOf(0 to OUTPUT, 4 to INPUT),
            )) assertThrows(SecurityException::class.java) { MixPortIds.resolve(ports) }
    }
}

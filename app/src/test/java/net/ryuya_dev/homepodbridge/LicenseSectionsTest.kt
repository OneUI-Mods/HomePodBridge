package net.ryuya_dev.homepodbridge

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LicenseSectionsTest {
    @Test
    fun preservesEveryCharacterAndExtractsRuntimeIds() {
        val original = File("src/main/assets/licenses.txt").readText()
        val sections = LicenseSections.split(original)
        assertEquals(9, sections.size)
        assertEquals(
            File("../LICENSE").readText(),
            LicenseSections.apache(sections.getValue("project")),
        )
        assertTrue(sections.getValue("xposedkit").contains("MIT License"))
        assertEquals(original, sections.values.joinToString(""))
        val ids = LicenseSections.coordinates(sections.getValue("runtime"))
        assertTrue(ids.any { it.startsWith("com.google.android.material:material:") })
        assertEquals(ids.distinct(), ids)
    }

    @Test
    fun incompleteDocumentUsesFallback() {
        assertTrue(LicenseSections.split("short").isEmpty())
    }
}

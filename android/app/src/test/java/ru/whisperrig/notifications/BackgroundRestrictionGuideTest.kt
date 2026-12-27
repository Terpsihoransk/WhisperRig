package ru.whisperrig.notifications

import org.junit.Assert.assertEquals
import org.junit.Test

class BackgroundRestrictionGuideTest {
    @Test
    fun `detects xiaomi brands as miui guide`() {
        assertEquals(BackgroundRestrictionGuide.MIUI, backgroundGuideFor("Xiaomi"))
        assertEquals(BackgroundRestrictionGuide.MIUI, backgroundGuideFor("Redmi"))
        assertEquals(BackgroundRestrictionGuide.MIUI, backgroundGuideFor("POCO"))
    }

    @Test
    fun `detects huawei and honor as harmony guide`() {
        assertEquals(BackgroundRestrictionGuide.HARMONY, backgroundGuideFor("HUAWEI"))
        assertEquals(BackgroundRestrictionGuide.HARMONY, backgroundGuideFor("HONOR"))
    }

    @Test
    fun `detects lenovo and falls back to generic`() {
        assertEquals(BackgroundRestrictionGuide.LENOVO, backgroundGuideFor("Lenovo"))
        assertEquals(BackgroundRestrictionGuide.GENERIC, backgroundGuideFor("motorola"))
        assertEquals(BackgroundRestrictionGuide.GENERIC, backgroundGuideFor("Google"))
        assertEquals(BackgroundRestrictionGuide.GENERIC, backgroundGuideFor(null))
        assertEquals(BackgroundRestrictionGuide.GENERIC, backgroundGuideFor(""))
    }
}

package se.trackky.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TrackerRulesTest {
    private val others = listOf("Snus", "Coffee")

    @Test
    fun nameError_table() {
        val cases =
            listOf(
                "Tea" to null,
                "  Tea  " to null,
                "" to TrackerError.NAME_EMPTY,
                "   " to TrackerError.NAME_EMPTY,
                "a".repeat(64) to null,
                " " + "a".repeat(64) + " " to null, // trimmed first
                "a".repeat(65) to TrackerError.NAME_TOO_LONG,
                "Snus" to TrackerError.NAME_TAKEN,
                "snus" to TrackerError.NAME_TAKEN,
                "  COFFEE " to TrackerError.NAME_TAKEN,
            )
        cases.forEach { (raw, expected) -> assertEquals("'$raw'", expected, TrackerRules.nameError(raw, others)) }
    }

    @Test
    fun nameKey_trimsAndLowerCasesIndependentOfDeviceLanguage() {
        val saved = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"))
            // Turkish default lower-casing would turn "I" into a dotless i and split these two names.
            assertEquals(TrackerRules.nameKey("  TITLE "), TrackerRules.nameKey("title"))
            assertEquals(TrackerError.NAME_TAKEN, TrackerRules.nameError("TITLE", listOf("title")))
        } finally {
            java.util.Locale.setDefault(saved)
        }
    }

    @Test
    fun nameError_withNoOtherLiveNames_allowsAnyValidName() {
        assertNull(TrackerRules.nameError("Snus", emptyList()))
    }

    @Test
    fun iconError_acceptsOnlyAllowListedKeys() {
        assertNull(TrackerRules.iconError("coffee"))
        assertEquals(TrackerError.ICON_INVALID, TrackerRules.iconError("nope"))
        assertEquals(TrackerError.ICON_INVALID, TrackerRules.iconError("Coffee"))
        assertEquals(TrackerError.ICON_INVALID, TrackerRules.iconError(""))
    }

    @Test
    fun colorError_acceptsOnlyPaletteColors() {
        assertNull(TrackerRules.colorError(TrackerColors.palette.first()))
        assertEquals(TrackerError.COLOR_INVALID, TrackerRules.colorError(0x12345678))
    }

    @Test
    fun palette_hasNoDuplicates() {
        assertEquals(TrackerColors.palette.size, TrackerColors.palette.toSet().size)
    }
}

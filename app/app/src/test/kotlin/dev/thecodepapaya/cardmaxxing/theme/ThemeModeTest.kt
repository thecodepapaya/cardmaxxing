package dev.thecodepapaya.cardmaxxing.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stored theme choice (ui-design.md 2.1): dark by default, unknown values fall back to dark. */
class ThemeModeTest {
    @Test fun defaultIsDark() = assertEquals(ThemeMode.Dark, ThemeMode.Default)

    @Test fun missingOrUnknownStoredValueIsDark() {
        assertEquals(ThemeMode.Dark, ThemeMode.fromStored(null))
        assertEquals(ThemeMode.Dark, ThemeMode.fromStored("Sepia"))
    }

    @Test fun storedNamesRoundTrip() = ThemeMode.entries.forEach { assertEquals(it, ThemeMode.fromStored(it.name)) }

    @Test fun resolvesAgainstTheSystem() {
        assertTrue(ThemeMode.Dark.isDark(systemDark = false))
        assertFalse(ThemeMode.Light.isDark(systemDark = true))
        assertTrue(ThemeMode.System.isDark(systemDark = true))
        assertFalse(ThemeMode.System.isDark(systemDark = false))
    }
}

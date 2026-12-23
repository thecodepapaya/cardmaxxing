package dev.thecodepapaya.cardmaxxing.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The user's theme choice (Settings → Appearance). Dark is the default. */
enum class ThemeMode(val label: String) {
    Dark("Dark"),
    Light("Light"),
    System("Follow system");

    /** Whether this mode draws dark, given whether the system is in dark mode. */
    fun isDark(systemDark: Boolean): Boolean = when (this) {
        Dark -> true
        Light -> false
        System -> systemDark
    }

    companion object {
        val Default = Dark

        /** The stored value, or [Default] for a missing or unknown one. */
        fun fromStored(value: String?): ThemeMode = entries.firstOrNull { it.name == value } ?: Default
    }
}

/**
 * The current [mode] and a way to change it, provided to the screens by MainActivity through [LocalThemeController].
 * Settings reads and writes it; nothing else should.
 */
@Immutable
class ThemeController(val mode: ThemeMode, val setMode: (ThemeMode) -> Unit) {
    override fun equals(other: Any?): Boolean = other is ThemeController && other.mode == mode && other.setMode === setMode
    override fun hashCode(): Int = mode.hashCode() * 31 + setMode.hashCode()
}

/** Defaults to dark and a no-op setter, which is what previews and screenshots see. */
val LocalThemeController = staticCompositionLocalOf { ThemeController(ThemeMode.Default) {} }

/**
 * Where the theme choice is kept: key `theme_mode` (a [ThemeMode] name) in the `ui` preferences file, beside
 * `onboarding_done` (phone-data-model.md, "Preferences"). A UI preference only: no personal data, not in the
 * encrypted database, not part of the rebuildable state.
 *
 * MainActivity reads it once, synchronously, before the first frame (a one-key XML file, read once per process), so
 * the window, the system bars and the first composition already use the right theme and nothing flashes.
 */
class ThemePreference private constructor(private val prefs: SharedPreferences) {
    private val state = MutableStateFlow(ThemeMode.fromStored(prefs.getString(KEY, null)))

    val mode: StateFlow<ThemeMode> = state.asStateFlow()

    fun set(mode: ThemeMode) {
        if (state.value == mode) return
        state.value = mode
        prefs.edit { putString(KEY, mode.name) }
    }

    companion object {
        const val FILE = "ui"
        const val KEY = "theme_mode"

        @Volatile private var instance: ThemePreference? = null

        fun get(context: Context): ThemePreference = instance ?: synchronized(this) {
            instance ?: ThemePreference(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)).also { instance = it }
        }
    }
}

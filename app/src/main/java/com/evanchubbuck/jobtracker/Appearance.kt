package com.evanchubbuck.jobtracker

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration

internal enum class Appearance(val label: String) {
    SYSTEM("Automatic"), LIGHT("Light"), DARK("Dark");

    fun isDark(phoneIsDark: Boolean) = if (this == SYSTEM) phoneIsDark else this == DARK

    /** "dark_mode" is the older on/off setting, so phones that already chose keep their choice. */
    fun save(prefs: SharedPreferences) = prefs.edit().putBoolean("follow_phone_theme", this == SYSTEM)
        .apply { if (this@Appearance != SYSTEM) putBoolean("dark_mode", this@Appearance == DARK) }.apply()

    companion object {
        fun load(prefs: SharedPreferences) = when {
            prefs.getBoolean("follow_phone_theme", false) -> SYSTEM
            prefs.getBoolean("dark_mode", true) -> DARK
            else -> LIGHT
        }
    }
}

internal fun Context.phoneIsDark() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

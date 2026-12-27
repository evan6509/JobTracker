package com.evanchubbuck.jobtracker

import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import com.evanchubbuck.jobtracker.ui.theme.Look

/** Names are saved on the phone, so don't rename them. */
internal enum class Appearance(val label: String, private val fixed: Look?) {
    SYSTEM("Automatic", null), LIGHT("Light", Look.Light), DARK("Dark", Look.Dark),
    OCEAN("Ocean", Look.Ocean), SUNSET("Sunset", Look.Sunset), LAVENDER("Lavender", Look.Lavender),
    MIDNIGHT("Midnight", Look.Midnight), EMBER("Ember", Look.Ember);

    fun look(phoneIsDark: Boolean) = fixed ?: if (phoneIsDark) Look.Dark else Look.Light

    /** "dark_mode" is the older on/off setting, kept in step for older versions of the app. */
    fun save(prefs: SharedPreferences) = prefs.edit().putString("appearance", name)
        .apply { fixed?.let { putBoolean("dark_mode", it.dark) } }.apply()

    companion object {
        fun load(prefs: SharedPreferences) = entries.firstOrNull { it.name == prefs.getString("appearance", null) } ?: when {
            prefs.getBoolean("follow_phone_theme", false) -> SYSTEM
            prefs.getBoolean("dark_mode", true) -> DARK
            else -> LIGHT
        }
    }
}

internal fun Context.phoneIsDark() = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

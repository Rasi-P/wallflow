package com.wallflow.capture

import android.content.Context
import android.content.res.Configuration

private const val PREFERENCES = "wallflow-interface"

internal fun Context.systemUsesDarkTheme() =
    resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

internal fun Context.wallflowUsesDarkTheme() =
    when (getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE).getString("theme", "system")) {
        "light" -> false
        "dark" -> true
        else -> systemUsesDarkTheme()
    }

internal fun Context.saveInterfaceTheme(value: String): Boolean {
    if (value !in setOf("system", "light", "dark")) return false
    val preferences = getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
    if (preferences.getString("theme", "system") != value) preferences.edit().putString("theme", value).apply()
    return true
}

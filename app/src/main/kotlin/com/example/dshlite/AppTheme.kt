package com.example.dshlite

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ui.feice.mochi.theme.ColorSchemeMode
import ui.feice.mochi.theme.ThemeController

private const val PREF_NAME = "dshlite_theme"
private const val PREF_MODE = "mode"

/** 主题模式：跟随系统 / 浅色 / 深色。 */
enum class AppThemeMode(val label: String, val mochi: ColorSchemeMode) {
    System("跟随系统", ColorSchemeMode.System),
    Light("浅色", ColorSchemeMode.Light),
    Dark("深色", ColorSchemeMode.Dark),
    ;

    companion object {
        fun fromKey(key: String?): AppThemeMode =
            entries.firstOrNull { it.name == key } ?: System
    }
}

object AppTheme {
    private val controller = ThemeController(ColorSchemeMode.System)
    var mode by mutableStateOf(AppThemeMode.System)
        private set

    fun attach(context: Context) {
        val pref = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        mode = AppThemeMode.fromKey(pref.getString(PREF_MODE, null))
        controller.colorSchemeMode = mode.mochi
    }

    fun controller(): ThemeController = controller

    fun setMode(context: Context, next: AppThemeMode) {
        mode = next
        controller.colorSchemeMode = next.mochi
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putString(PREF_MODE, next.name).apply()
    }
}

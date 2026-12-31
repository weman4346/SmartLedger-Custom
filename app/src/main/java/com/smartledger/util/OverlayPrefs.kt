package com.smartledger.util

import android.content.Context

class OverlayPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("smart_ledger_overlay", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", true)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    var autoOffsetUniqueRecentRefund: Boolean
        get() = prefs.getBoolean("autoOffsetUniqueRecentRefund", true)
        set(value) { prefs.edit().putBoolean("autoOffsetUniqueRecentRefund", value).apply() }

    private fun validWindow(minutes: Int) = if (minutes == 1440) 1440 else 30

    var autoOffsetWindowMinutes: Int
        get() = validWindow(prefs.getInt("autoOffsetWindowMinutes", 30))
        set(value) { prefs.edit().putInt("autoOffsetWindowMinutes", validWindow(value)).apply() }

    var autoDismissSeconds: Int
        get() = prefs.getInt("autoDismissSeconds", 4).coerceIn(3, 5)
        set(value) { prefs.edit().putInt("autoDismissSeconds", value.coerceIn(3, 5)).apply() }
}

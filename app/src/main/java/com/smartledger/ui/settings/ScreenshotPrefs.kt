package com.smartledger.ui.settings

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object ScreenshotPrefs {
    private const val KEY_ENABLED = "screenshot_auto_bookkeeping"
    private const val KEY_WALLET_ONLY = "screenshot_wallet_only"
    internal const val KEY_LAST_STATUS = "screenshot_last_status"
    private val statusTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    private fun prefs(context: Context) =
        context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)

    fun requiredImagePermission(sdkInt: Int): String =
        if (sdkInt >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE

    fun hasFullImagePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, requiredImagePermission(Build.VERSION.SDK_INT)) ==
            PackageManager.PERMISSION_GRANTED

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun isWalletOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WALLET_ONLY, true)

    fun setWalletOnly(context: Context, walletOnly: Boolean) {
        prefs(context).edit().putBoolean(KEY_WALLET_ONLY, walletOnly).apply()
    }

    fun recordLastStatus(context: Context, summary: String) {
        val status = LocalTime.now().format(statusTime) + " " + summary.trim()
        prefs(context).edit().putString(KEY_LAST_STATUS, status).apply()
    }

    fun lastStatus(context: Context): String = prefs(context).getString(KEY_LAST_STATUS, null).orEmpty()
}

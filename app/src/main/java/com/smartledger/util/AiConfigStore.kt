package com.smartledger.util

import android.content.Context

data class AiConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
)

object AiConfigStore {
    private fun prefs(context: Context) =
        context.getSharedPreferences("smart_ledger_ai", Context.MODE_PRIVATE)

    fun load(context: Context): AiConfig = with(prefs(context)) {
        val defaults = AiConfig()
        AiConfig(
            getBoolean("enabled", false),
            getString("baseUrl", defaults.baseUrl).orEmpty(),
            getString("apiKey", "").orEmpty(),
            getString("model", defaults.model).orEmpty(),
        )
    }

    fun save(context: Context, config: AiConfig) {
        prefs(context).edit()
            .putBoolean("enabled", config.enabled)
            .putString("baseUrl", config.baseUrl.trim())
            .putString("apiKey", config.apiKey.trim())
            .putString("model", config.model.trim())
            .apply()
    }
}

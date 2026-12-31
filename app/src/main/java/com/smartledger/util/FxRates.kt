package com.smartledger.util

import android.content.Context
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

object FxRates {
    private const val PREFS = "smart_ledger_fx"
    private val defaults = mapOf("USD" to 7.25, "HKD" to 0.93, "EUR" to 7.85, "GBP" to 9.20, "JPY" to 0.046, "CNY" to 1.0)

    fun defaultRate(currency: String): Double = defaults[currency.uppercase()] ?: 1.0

    fun getRate(context: Context, currency: String): Double {
        val code = currency.uppercase()
        if (code == "CNY") return 1.0
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(code, null)?.toDoubleOrNull()
        return saved?.takeIf { it.isFinite() && it > 0 } ?: defaultRate(code)
    }

    fun setRate(context: Context, currency: String, rate: Double) {
        val code = currency.uppercase()
        require(code in defaults && rate.isFinite() && rate > 0)
        require(code != "CNY" || rate == 1.0)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(code, rate.toString()).apply()
    }

    fun convertToCny(originalAmount: Double, currency: String, rateOverride: Double? = null): Double {
        val rate = if (currency.equals("CNY", true)) 1.0 else rateOverride ?: defaultRate(currency)
        require(rate.isFinite() && rate > 0)
        return BigDecimal.valueOf(originalAmount).multiply(BigDecimal.valueOf(rate))
            .setScale(2, RoundingMode.HALF_UP).toDouble()
    }

    // 人民币结算和外币通知可配对，两种不同的外币则不能合并。
    internal fun compatibleCurrencies(a: String, b: String) = a == b || a == "CNY" || b == "CNY"

    /** 仅外币估值和人民币结算之间放宽容差，以外币折算值为基准。 */
    fun matchesSettlement(a: Double, currencyA: String, b: Double, currencyB: String): Boolean {
        if ((currencyA == "CNY") == (currencyB == "CNY")) return false
        val estimate = if (currencyA == "CNY") b else a
        return abs(a - b) <= estimate * 0.03 + 1e-9
    }
}

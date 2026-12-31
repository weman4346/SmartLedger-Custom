package com.smartledger.util

import com.smartledger.ui.home.decodeInitialBalance
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.Executors

class LedgerFormattingTest {
    @Test fun editableConfirmationUsesADecimalPointEvenWithCommaLocale() {
        val original = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.GERMANY)
            assertEquals("19.90", CurrencyUtil.fixed(19.9))
            assertEquals(19.9, CurrencyUtil.fixed(19.9).toDouble(), 0.0)
        } finally {
            java.util.Locale.setDefault(original)
        }
    }

    @Test fun legacyBalanceAndCorruptPreferences() {
        assertEquals(-25.75, decodeInitialBalance(-25.75f), 0.0)
        assertEquals(123.45, decodeInitialBalance("123.45"), 0.0)
        for (invalid in listOf(null, true, "invalid", "NaN", Float.NEGATIVE_INFINITY)) {
            assertEquals(0.0, decodeInitialBalance(invalid), 0.0)
        }
    }

    @Test fun concurrentWidgetAndUiFormattingKeepsLocalMonthBoundaries() {
        val pool = Executors.newFixedThreadPool(8)
        val zone = ZoneId.systemDefault()
        try {
            val work = (0..15).map { i ->
                val local = LocalDate.of(2020 + i, i % 12 + 1, 1)
                val ym = local.toString().take(7)
                val next = local.plusMonths(1)
                val start = local.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = next.atStartOfDay(zone).toInstant().toEpochMilli() - 1
                val amount = 1234.5 * (i + 1)
                val money = CurrencyUtil.format(amount)
                pool.submit {
                    repeat(100) {
                        assertEquals(start, DateUtil.getMonthStartTime(ym))
                        assertEquals(end, DateUtil.getMonthEndTime(ym))
                        assertEquals(local.toString(), DateUtil.formatDate(start))
                        assertEquals(ym, DateUtil.formatMonth(end))
                        assertEquals(next.toString().take(7), DateUtil.shiftYearMonth(ym, 1))
                        assertEquals("${next.minusDays(1)} 23:59", DateUtil.formatDateTime(end))
                        assertEquals(money, CurrencyUtil.format(amount))
                    }
                }
            }
            work.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
    }
}

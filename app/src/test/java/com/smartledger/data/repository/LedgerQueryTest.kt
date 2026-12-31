package com.smartledger.data.repository

import com.smartledger.data.db.entity.Transaction
import com.smartledger.util.BillCalendar
import com.smartledger.util.DateUtil
import org.junit.Assert.*
import org.junit.Test

class LedgerQueryTest {
    @Test fun searchTreatsWildcardsAndEscapeCharactersLiterally() {
        assertEquals("%100!%!_!!%", searchPattern("100%_!"))
        assertEquals("%商店%", searchPattern("商店"))
    }

    @Test fun amountTermsMapToExactCentsOnly() {
        for (term in listOf("1234.50", "￥1,234.5", " ¥ 1234.50元 ", "1,234.50元")) {
            assertEquals(term, 123450L, searchAmountCents(term))
        }
        assertEquals(1L, searchAmountCents("0.01"))
        for (term in listOf("1,23.00", "1.001", "coffee", "-1", "1e5", "9".repeat(30), "%", "")) {
            assertNull(term, searchAmountCents(term))
        }
    }

    @Test fun monthlyIndexKeepsFullyRefundedRowsButSumsNetOnOriginalDay() {
        val start = DateUtil.getMonthStartTime("2024-02")
        val end = DateUtil.getMonthEndTime("2024-02")
        val tx = Transaction(id = 1, type = "expense", amount = 70.0, refundedAmount = 20.0,
            transactionTime = start, source = "auto")
        val full = tx.copy(id = 2, refundedAmount = 70.0, transactionTime = start + 1000)
        val income = tx.copy(id = 3, type = "income", refundedAmount = 0.0, transactionTime = end)
        val month = BillCalendar.summarize("2024-02", listOf(income, full, tx))
        assertEquals(listOf(full, tx), month.byDay[1])
        assertEquals(listOf(income), month.byDay[29])
        assertEquals(BillCalendar.DayMoney(50.0, 0.0), month.totals[1])
        assertEquals(BillCalendar.DayMoney(0.0, 70.0), month.totals[29])
        assertEquals(29, BillCalendar.daysInMonth(month.yearMonth))
    }
}

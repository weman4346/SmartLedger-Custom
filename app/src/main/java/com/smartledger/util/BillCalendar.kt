package com.smartledger.util

import com.smartledger.data.db.entity.Transaction
import java.time.YearMonth
import java.util.Calendar

/**
 * 账单日历只按交易时间把已有账分到某一天，不产生新记录。
 * 一周从周一开始。
 */
object BillCalendar {

    data class DayMoney(val expense: Double, val income: Double)

    fun daysInMonth(yearMonth: String): Int = YearMonth.parse(yearMonth).lengthOfMonth()

    /** 1 日之前要空出的格子。周一为 0。 */
    fun leadingBlanks(yearMonth: String): Int = YearMonth.parse(yearMonth).atDay(1).dayOfWeek.value - 1

    data class Month(
        val yearMonth: String,
        val byDay: Map<Int, List<Transaction>>,
        val totals: Map<Int, DayMoney>
    )

    fun summarize(yearMonth: String, rows: List<Transaction>): Month {
        val calendar = Calendar.getInstance()
        val byDay = mutableMapOf<Int, MutableList<Transaction>>()
        val totals = mutableMapOf<Int, DayMoney>()
        for (row in rows) {
            calendar.timeInMillis = row.transactionTime
            val day = calendar.get(Calendar.DAY_OF_MONTH)
            byDay.getOrPut(day) { mutableListOf() }.add(row)
            totals.addAmount(day, row.type, row.netAmount)
        }
        return Month(yearMonth, byDay, totals)
    }

    fun canSelect(
        yearMonth: String,
        day: Int,
        todayMonth: String = DateUtil.getCurrentYearMonth(),
        today: Int = Calendar.getInstance().get(Calendar.DAY_OF_MONTH),
    ): Boolean {
        if (yearMonth < todayMonth) return true
        if (yearMonth > todayMonth) return false
        return day in 1..today
    }

    fun dayOfMonth(time: Long): Int {
        val calendar = Calendar.getInstance()
        calendar.timeInMillis = time
        return calendar.get(Calendar.DAY_OF_MONTH)
    }

    /**
     * 已到且没有支出的日期用 0 占位，和有金额的格子对齐。未到的日期留空。
     * 有支出时返回格式化后的金额。
     */
    fun dayExpenseMark(selectable: Boolean, expense: Double, formatted: String): String {
        if (!selectable) return ""
        if (expense <= 0.0) return "0"
        return formatted
    }

    fun moneyByDay(items: List<Triple<Long, String, Double>>): Map<Int, DayMoney> {
        val totals = mutableMapOf<Int, DayMoney>()
        for ((time, type, amount) in items) totals.addAmount(dayOfMonth(time), type, amount)
        return totals
    }

    private fun MutableMap<Int, DayMoney>.addAmount(day: Int, type: String, amount: Double) {
        if (amount <= 0.0) return
        val current = this[day] ?: DayMoney(0.0, 0.0)
        this[day] = if (type == "income") current.copy(income = current.income + amount)
            else current.copy(expense = current.expense + amount)
    }
}

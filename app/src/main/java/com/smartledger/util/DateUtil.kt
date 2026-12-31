package com.smartledger.util

import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.*

object DateUtil {

    private val dateFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.CHINA)
    private val dateTimeFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.CHINA)
    private val dayFormat = DateTimeFormatter.ofPattern("MM-dd", Locale.CHINA)
    private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

    private fun localTime(timestamp: Long) = Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault())

    fun formatDate(timestamp: Long): String = dateFormat.format(localTime(timestamp))

    fun formatDateTime(timestamp: Long): String = dateTimeFormat.format(localTime(timestamp))

    fun formatMonth(timestamp: Long): String = YearMonth.from(localTime(timestamp)).toString()

    fun formatDay(timestamp: Long): String = dayFormat.format(localTime(timestamp))

    fun formatTime(timestamp: Long): String = timeFormat.format(localTime(timestamp))

    fun getCurrentYearMonth(): String = YearMonth.now().toString()

    fun shiftYearMonth(yearMonth: String, deltaMonths: Int): String =
        YearMonth.parse(yearMonth).plusMonths(deltaMonths.toLong()).toString()

    private fun YearMonth.startMillis() = atDay(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()

    fun getMonthStartTime(yearMonth: String): Long = YearMonth.parse(yearMonth).startMillis()

    fun getMonthEndTime(yearMonth: String): Long = YearMonth.parse(yearMonth).plusMonths(1).startMillis() - 1L

    fun getTodayStartTime(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun getTodayEndTime(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
        return cal.timeInMillis
    }

    fun isToday(timestamp: Long): Boolean {
        val today = Calendar.getInstance()
        val target = Calendar.getInstance().apply { timeInMillis = timestamp }
        return today.get(Calendar.YEAR) == target.get(Calendar.YEAR) &&
                today.get(Calendar.DAY_OF_YEAR) == target.get(Calendar.DAY_OF_YEAR)
    }

    fun getDayOfWeek(timestamp: Long): String {
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        return when (cal.get(Calendar.DAY_OF_WEEK)) {
            Calendar.MONDAY -> "周一"
            Calendar.TUESDAY -> "周二"
            Calendar.WEDNESDAY -> "周三"
            Calendar.THURSDAY -> "周四"
            Calendar.FRIDAY -> "周五"
            Calendar.SATURDAY -> "周六"
            Calendar.SUNDAY -> "周日"
            else -> ""
        }
    }

    // ═══ 周时间范围（周一 00:00 ～ 周日 23:59:59，不受 firstDayOfWeek 影响）═══
    fun getWeekStartTime(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        // Calendar.SUNDAY=1 ... SATURDAY=7；周一向前偏移天数
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val daysFromMonday = if (dayOfWeek == Calendar.SUNDAY) 6 else dayOfWeek - Calendar.MONDAY
        cal.add(Calendar.DAY_OF_MONTH, -daysFromMonday)
        return cal.timeInMillis
    }

    fun getWeekEndTime(): Long {
        val cal = Calendar.getInstance()
        cal.timeInMillis = getWeekStartTime()
        cal.add(Calendar.DAY_OF_MONTH, 6)
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
        return cal.timeInMillis
    }

    // ═══ 年时间范围 ═══
    fun getYearStartTime(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.MONTH, Calendar.JANUARY)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    fun getYearEndTime(): Long {
        val cal = Calendar.getInstance()
        cal.set(Calendar.MONTH, Calendar.DECEMBER)
        cal.set(Calendar.DAY_OF_MONTH, 31)
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
        return cal.timeInMillis
    }
}

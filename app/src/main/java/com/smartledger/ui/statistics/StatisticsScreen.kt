package com.smartledger.ui.statistics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartledger.data.db.dao.CategoryTotal
import com.smartledger.data.db.dao.LedgerTotals
import com.smartledger.ui.navigation.OnTabResumed
import com.smartledger.ui.navigation.ledgerContentPadding
import com.smartledger.ui.theme.HomeSkin
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CurrencyUtil
import kotlin.math.abs

private val PageCard = RoundedCornerShape(16.dp)

private val ChartPalette = listOf(
    Color(0xFF6C63FF),
    Color(0xFF5B8DEF),
    Color(0xFFE86A92),
    Color(0xFF2D9D63),
    Color(0xFFA39EAD),
)

@Composable
private fun chartPalette() =
    if (SkinManager.skin.value == HomeSkin.LAVENDER_CASTLE) SmartLedgerColors.chartColors else ChartPalette

@Composable
fun StatisticsScreen(
    onCreateProject: () -> Unit = {},
    onOpenProject: (Long) -> Unit = {},
    isActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp,
    viewModel: StatisticsViewModel = viewModel(),
    projectViewModel: ProjectViewModel = viewModel(),
) {
    val selectedPeriod by viewModel.selectedPeriod.collectAsState(initial = "month")
    val totals by viewModel.totals.collectAsState(initial = LedgerTotals())
    val expenseByCategory by viewModel.expenseByCategory.collectAsState(initial = emptyList())
    val categories by viewModel.categories.collectAsState(initial = emptyList())
    val projects by projectViewModel.projects.collectAsState()

    OnTabResumed(isActive) { viewModel.refreshTimeRange() }

    val categoryNames = remember(categories) { categories.associate { it.id to it.name } }
    val periodLabel = when (selectedPeriod) {
        "day" -> "今日支出"
        "week" -> "本周支出"
        "year" -> "本年支出"
        else -> "本月支出"
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(SmartLedgerColors.bg).ledgerContentPadding(bottomBarPadding),
        contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text(
                text = "统计",
                color = SmartLedgerColors.fg,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        item {
            PeriodSegment(selected = selectedPeriod, onSelect = viewModel::setPeriod)
        }
        item {
            SummaryCard(expense = totals.expense, income = totals.income)
            Column(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp)) {
                Text("统计口径：净支出（跨月退款冲减原月）", fontSize = 12.sp, color = SmartLedgerColors.fgSecondary)
                if (totals.refunded > 0) {
                    Text("已冲减退款 ¥${CurrencyUtil.fixed(totals.refunded)}", fontSize = 13.sp,
                        color = SmartLedgerColors.accent, fontWeight = FontWeight.Medium)
                }
            }
        }
        item {
            DonutCard(
                periodExpense = totals.expense,
                periodLabel = periodLabel,
                expenseByCategory = expenseByCategory,
            )
        }
        item {
            CategoryCard(
                expenseByCategory = expenseByCategory,
                categoryNames = categoryNames,
                totalExpense = totals.expense,
            )
        }
        item {
            ProjectSection(
                projects = projects,
                onCreate = onCreateProject,
                onOpen = onOpenProject,
            )
        }
    }
}

@Composable
private fun PeriodSegment(selected: String, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(SmartLedgerColors.surfaceHover)
            .padding(4.dp),
    ) {
        listOf("日" to "day", "周" to "week", "月" to "month", "年" to "year").forEach { (label, value) ->
            val on = selected == value
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(9.dp))
                    .background(if (on) SmartLedgerColors.surface else Color.Transparent)
                    .clickable { onSelect(value) }
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    fontSize = 13.sp,
                    fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) SmartLedgerColors.accent else SmartLedgerColors.fgSecondary,
                )
            }
        }
    }
}

@Composable
private fun SummaryCard(expense: Double, income: Double) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(PageCard)
            .background(SmartLedgerColors.surface)
            .border(0.5.dp, SmartLedgerColors.border, PageCard)
            .padding(vertical = 14.dp, horizontal = 8.dp),
    ) {
        SummaryCell("净支出", expense, SmartLedgerColors.expense)
        SummaryCell("收入", income, SmartLedgerColors.income)
        SummaryCell("结余", income - expense, SmartLedgerColors.fg, showSign = true)
    }
}

@Composable
private fun RowScope.SummaryCell(label: String, amount: Double, color: Color, showSign: Boolean = false) {
    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = money(amount, showSign),
            color = color,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            maxLines = 1,
            style = TextStyle(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun DonutCard(
    periodExpense: Double,
    periodLabel: String,
    expenseByCategory: List<CategoryTotal>,
) {
    val palette = chartPalette()
    val track = SmartLedgerColors.border
    val total = remember(expenseByCategory) { expenseByCategory.sumOf { it.total }.toFloat() }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(PageCard)
            .background(SmartLedgerColors.surface)
            .border(0.5.dp, SmartLedgerColors.border, PageCard)
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(modifier = Modifier.size(136.dp), contentAlignment = Alignment.Center) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 12.dp.toPx()
                val radius = (size.minDimension - stroke) / 2
                val topLeft = Offset(center.x - radius, center.y - radius)
                val arcSize = Size(radius * 2, radius * 2)
                if (total <= 0f) {
                    drawArc(
                        color = track,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Butt),
                    )
                } else {
                    var start = -90f
                    expenseByCategory.forEachIndexed { index, item ->
                        val sweep = item.total.toFloat() / total * 360f
                        drawArc(
                            color = palette[index % palette.size],
                            startAngle = start,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = topLeft,
                            size = arcSize,
                            style = Stroke(width = stroke, cap = StrokeCap.Butt),
                        )
                        start += sweep
                    }
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(periodLabel, color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
                Text(
                    text = "¥${CurrencyUtil.format(periodExpense)}",
                    color = SmartLedgerColors.fg,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}

@Composable
private fun CategoryCard(
    expenseByCategory: List<CategoryTotal>,
    categoryNames: Map<Long, String>,
    totalExpense: Double,
) {
    val palette = chartPalette()
    val maxExpense = expenseByCategory.firstOrNull()?.total ?: 1.0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .clip(PageCard)
            .background(SmartLedgerColors.surface)
            .border(0.5.dp, SmartLedgerColors.border, PageCard)
            .padding(horizontal = 16.dp, vertical = 14.dp),
    ) {
        Text("分类", color = SmartLedgerColors.fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        if (expenseByCategory.isEmpty()) {
            Text(
                text = "这段时间还没有支出记录",
                color = SmartLedgerColors.fgSecondary,
                fontSize = 14.sp,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
        } else {
            expenseByCategory.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = SmartLedgerColors.border, thickness = 0.5.dp)
                val name = item.categoryId?.let { categoryNames[it] } ?: "未分类"
                val percent = if (totalExpense > 0) (item.total / totalExpense * 100).toInt() else 0
                val fraction = if (maxExpense > 0) (item.total / maxExpense).toFloat() else 0f
                val color = palette[index % palette.size]
                Row(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(RoundedCornerShape(50))
                            .background(color),
                    )
                    Text(
                        text = name,
                        color = SmartLedgerColors.fg,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 10.dp).width(48.dp),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(50))
                            .background(SmartLedgerColors.bg),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                                .height(5.dp)
                                .background(color),
                        )
                    }
                    Text(
                        text = "¥${CurrencyUtil.format(item.total)}",
                        color = SmartLedgerColors.fg,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        textAlign = TextAlign.End,
                        style = TextStyle(fontFeatureSettings = "tnum"),
                        modifier = Modifier.padding(start = 8.dp).width(64.dp),
                    )
                    Text(
                        text = "$percent%",
                        color = SmartLedgerColors.fgSecondary,
                        fontSize = 12.sp,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(36.dp),
                    )
                }
            }
        }
    }
}

private fun money(amount: Double, showSign: Boolean): String {
    val text = "¥${CurrencyUtil.format(abs(amount))}"
    return if (showSign && amount < 0) "-$text" else text
}

@androidx.compose.ui.tooling.preview.Preview(showBackground = true, widthDp = 393, heightDp = 852, name = "StatisticsScreen")
@Composable
private fun StatisticsScreenPreview() {
    com.smartledger.ui.theme.SmartLedgerTheme {
        StatisticsScreen()
    }
}

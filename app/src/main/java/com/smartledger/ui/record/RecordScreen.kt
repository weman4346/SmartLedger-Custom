package com.smartledger.ui.record

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Backspace
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartledger.data.db.entity.Category
import com.smartledger.ui.category.CategoryIcons
import com.smartledger.ui.components.PaymentChannelPicker
import com.smartledger.ui.navigation.OnTabResumed
import com.smartledger.ui.navigation.ledgerContentPadding
import com.smartledger.ui.theme.SmartLedgerColors
import java.time.LocalDate

private val keypad = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", ".", "0", "记")

@Composable
fun RecordScreen(
    onSaved: () -> Unit = {},
    isActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp,
    viewModel: RecordViewModel = viewModel()
) {
    var transactionType by remember { mutableStateOf("expense") }
    var amountText by remember { mutableStateOf("0") }
    var selectedId by remember(transactionType) { mutableStateOf<Long?>(null) }
    var merchant by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var paymentMethod by remember { mutableStateOf("微信") }

    val categories by key(transactionType) {
        remember(viewModel, transactionType) { viewModel.getCategories(transactionType) }
            .collectAsState(initial = emptyList())
    }
    val categoryRows = remember(categories) { categories.chunked(4) }
    val selectedCategory = remember(categories, selectedId) { categories.find { it.id == selectedId } }
    var today by remember { mutableStateOf(LocalDate.now()) }
    OnTabResumed(isActive) { today = LocalDate.now() }
    val dateLabel = remember(today) { "${today.monthValue}月${today.dayOfMonth}日" }
    val textFieldColors = fieldColors()

    Box(Modifier.fillMaxSize().background(SmartLedgerColors.bg).ledgerContentPadding(bottomBarPadding)) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                horizontalArrangement = Arrangement.Center
            ) {
                TypeTab(
                    text = "支出",
                    selected = transactionType == "expense",
                    onClick = { transactionType = "expense" }
                )
                Spacer(modifier = Modifier.width(48.dp))
                TypeTab(
                    text = "收入",
                    selected = transactionType == "income",
                    onClick = { transactionType = "income" }
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = "¥",
                    fontSize = 18.sp,
                    color = SmartLedgerColors.fgSecondary,
                    modifier = Modifier.padding(bottom = 4.dp, end = 2.dp)
                )
                Text(
                    text = amountText,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 36.sp,
                    color = if (transactionType == "expense") SmartLedgerColors.expense else SmartLedgerColors.income
                )
                IconButton(onClick = { amountText = handleKeyPress(amountText, "⌫") }) {
                    Icon(Icons.AutoMirrored.Outlined.Backspace, contentDescription = "删除", tint = SmartLedgerColors.fgSecondary)
                }
            }

            OutlinedTextField(
                value = merchant,
                onValueChange = { merchant = it },
                placeholder = { Text("商户名称", color = SmartLedgerColors.fgSecondary) },
                trailingIcon = {
                    Text(
                        text = dateLabel,
                        fontSize = 13.sp,
                        color = SmartLedgerColors.fg,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(52.dp),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = textFieldColors
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = note,
                onValueChange = { note = it },
                placeholder = { Text("添加备注", color = SmartLedgerColors.fgSecondary) },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(52.dp),
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                colors = textFieldColors
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                PaymentChannelPicker(
                    selected = paymentMethod,
                    onSelected = { paymentMethod = it },
                    showLabel = false,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                categoryRows.forEach { row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        row.forEach { category ->
                            CategoryItem(
                                category = category,
                                selected = selectedCategory?.id == category.id,
                                onClick = { selectedId = category.id },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        repeat(4 - row.size) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                for (row in 0..3) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        for (col in 0..2) {
                            val key = keypad[row * 3 + col]
                            val save = key == "记"
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (save) SmartLedgerColors.accent else SmartLedgerColors.surface)
                                    .clickable {
                                        if (save) saveBill(
                                            amountText, transactionType, selectedCategory, merchant, paymentMethod, note,
                                            viewModel
                                        ) {
                                            amountText = "0"
                                            merchant = ""
                                            note = ""
                                            selectedId = null
                                            transactionType = "expense"
                                            paymentMethod = "微信"
                                            onSaved()
                                        }
                                        else amountText = handleKeyPress(amountText, key)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (save) "记一笔" else key,
                                    fontSize = if (save) 15.sp else 20.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = if (save) SmartLedgerColors.onAccent else SmartLedgerColors.fg
                                )
                            }
                        }
                    }
                    if (row < 3) Spacer(modifier = Modifier.height(6.dp))
                }
            }
        }
    }
}
// ═══════════════════════════════════════════════════════
// 类型切换标签
// ═══════════════════════════════════════════════════════

@Composable
private fun TypeTab(text: String, selected: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) SmartLedgerColors.fg else SmartLedgerColors.fgSecondary
        )
        if (selected) {
            Spacer(modifier = Modifier.height(6.dp))
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(2.dp)
                    .background(SmartLedgerColors.accent, RoundedCornerShape(1.dp))
            )
        }
    }
}

// ═══════════════════════════════════════════════════════
// 分类项 — 线条图标风格
// ═══════════════════════════════════════════════════════

@Composable
private fun CategoryItem(
    category: Category,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val icon = remember(category.icon, category.name) { CategoryIcons.resolve(category.icon, category.name) }
    val iconColor = if (selected) SmartLedgerColors.accent else SmartLedgerColors.fgSecondary
    val bgColor = if (selected) SmartLedgerColors.accentDim else Color.Transparent

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .background(bgColor)
            .padding(vertical = 10.dp)
    ) {
        Icon(
            icon,
            contentDescription = category.name,
            tint = iconColor,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = category.name,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) SmartLedgerColors.fg else SmartLedgerColors.fgSecondary,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
        )
    }
}

private fun saveBill(
    amountText: String,
    transactionType: String,
    selectedCategory: Category?,
    merchant: String,
    paymentMethod: String,
    note: String,
    viewModel: RecordViewModel,
    onSuccess: () -> Unit,
) {
    val amount = amountText.toDoubleOrNull() ?: return
    if (!amount.isFinite() || amount <= 0) return
    viewModel.saveTransaction(
        amount = amount,
        type = transactionType,
        category = selectedCategory,
        merchant = merchant.ifBlank { null },
        paymentMethod = paymentMethod.trim().ifBlank { "其他" },
        note = note.ifBlank { null },
        onSuccess = onSuccess
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = SmartLedgerColors.accent,
    unfocusedBorderColor = SmartLedgerColors.border,
    focusedContainerColor = SmartLedgerColors.surface,
    unfocusedContainerColor = SmartLedgerColors.surface,
    cursorColor = SmartLedgerColors.accent,
)

// ═══════════════════════════════════════════════════════
// 按键处理
// ═══════════════════════════════════════════════════════

private fun handleKeyPress(current: String, key: String): String {
    return when (key) {
        "⌫" -> if (current.length <= 1) "0" else current.dropLast(1)
        "." -> if (current.contains(".")) current else "$current."
        else -> {
            if (current == "0") key
            else {
                val dotIndex = current.indexOf('.')
                if (dotIndex != -1 && current.length - dotIndex > 2) current else current + key
            }
        }
    }
}

// ═══════════════════════════════════════════════════════
// Preview
// ═══════════════════════════════════════════════════════

@androidx.compose.ui.tooling.preview.Preview(
    showBackground = true,
    widthDp = 393,
    heightDp = 852,
    name = "RecordScreen"
)
@Composable
private fun RecordScreenPreview() {
    com.smartledger.ui.theme.SmartLedgerTheme {
        RecordScreen()
    }
}

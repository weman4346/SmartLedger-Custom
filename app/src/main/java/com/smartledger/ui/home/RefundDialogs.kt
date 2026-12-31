package com.smartledger.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.DateUtil

@Composable
internal fun LedgerBadge(label: String) {
    Text(label, Modifier.padding(top = 4.dp)
        .background(SmartLedgerColors.accentDim, RoundedCornerShape(6.dp))
        .padding(horizontal = 7.dp, vertical = 3.dp),
        color = SmartLedgerColors.accent, fontSize = 12.sp)
}

@Composable
internal fun PendingRefundDialog(
    refunds: List<RefundRecord>, viewModel: HomeViewModel, onClose: () -> Unit,
) {
    Dialog(onDismissRequest = onClose) {
        Surface(shape = RoundedCornerShape(20.dp), color = SmartLedgerColors.surface) {
            Column(Modifier.fillMaxWidth().padding(18.dp)) {
                Text("待关联退款 (${refunds.size})", fontWeight = FontWeight.Bold,
                    color = SmartLedgerColors.fg, fontSize = 19.sp)
                Text("点选近 30 天内的原账单，冲减对应月份支出。", fontSize = 13.sp,
                    color = SmartLedgerColors.fgSecondary, modifier = Modifier.padding(vertical = 8.dp))
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    items(refunds, key = { it.id }) { refund ->
                        val candidates by remember(refund) { viewModel.candidateOriginalExpenses(refund) }
                            .collectAsState(initial = emptyList())
                        var expanded by remember { mutableStateOf(false) }
                        HorizontalDivider(color = SmartLedgerColors.border)
                        Text("¥${CurrencyUtil.fixed(refund.amount)}  ${refund.merchant ?: refund.paymentMethod ?: "退款"}",
                            Modifier.padding(top = 12.dp), color = SmartLedgerColors.fg, fontWeight = FontWeight.SemiBold)
                        Text(DateUtil.formatDateTime(refund.refundTime), color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
                        if (candidates.isEmpty()) Text("暂无可冲减的支出", color = SmartLedgerColors.fgSecondary,
                            fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp))
                        for (tx in if (expanded) candidates else candidates.take(3)) {
                            FilledTonalButton(
                                onClick = { viewModel.linkPendingRefund(refund.id, tx.id) },
                                shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(10.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = SmartLedgerColors.accentDim, contentColor = SmartLedgerColors.accent
                                )
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("${tx.merchant ?: tx.paymentMethod ?: "支出"} · ¥${CurrencyUtil.fixed(tx.netAmount)}")
                                    Text(DateUtil.formatDateTime(tx.transactionTime), fontSize = 12.sp)
                                }
                                Text("关联")
                            }
                        }
                        if (candidates.size > 3) TextButton(onClick = { expanded = !expanded }) {
                            Text(if (expanded) "收起" else "查看全部 ${candidates.size} 笔")
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            TextButton(onClick = { viewModel.convertPendingRefundToIncome(refund.id) }) {
                                Text("记为普通收入", color = SmartLedgerColors.accent)
                            }
                            TextButton(onClick = { viewModel.ignorePendingRefund(refund.id) }) {
                                Text("忽略", color = SmartLedgerColors.fgSecondary)
                            }
                        }
                    }
                }
                TextButton(onClick = onClose, modifier = Modifier.align(Alignment.End)) { Text("完成") }
            }
        }
    }
}

@Composable
internal fun RefundHistory(id: Long, viewModel: HomeViewModel) {
    val refunds by remember(id) { viewModel.getRefundsForTransaction(id) }.collectAsState(initial = emptyList())
    var deleting by remember { mutableStateOf<RefundRecord?>(null) }
    refunds.forEach { refund ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("已退 ¥${CurrencyUtil.fixed(refund.amount)}", color = SmartLedgerColors.accent)
                Text(DateUtil.formatDateTime(refund.refundTime), color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
            }
            TextButton(onClick = { deleting = refund }) { Text("删除退款", color = SmartLedgerColors.expense) }
        }
    }
    deleting?.let { refund ->
        AlertDialog(
            onDismissRequest = { deleting = null }, title = { Text("删除退款？") },
            text = { Text("删除 ¥${CurrencyUtil.fixed(refund.amount)} 的退款记录后，将重新计算原月支出。") },
            confirmButton = {
                TextButton(onClick = { viewModel.deleteRefund(refund.id); deleting = null }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }
        )
    }
}

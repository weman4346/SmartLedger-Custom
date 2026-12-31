package com.smartledger.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.smartledger.data.db.entity.Transaction
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.DateUtil

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    onBack: () -> Unit = {},
    viewModel: SearchViewModel = viewModel()
) {
    val searchText by viewModel.keyword.collectAsState()
    val categories by viewModel.categories.collectAsState(initial = emptyList())

    // 筛选状态
    var selectedType by remember { mutableStateOf<String?>(null) }
    var selectedCategoryName by remember { mutableStateOf<String?>(null) }
    var selectedPayment by remember { mutableStateOf<String?>(null) }

    val idle = searchText.isBlank() && selectedType == null && selectedCategoryName == null && selectedPayment == null
    val searchResults = if (idle) emptyList() else viewModel.searchResults.collectAsState(initial = emptyList()).value

    // 支付方式列表
    val paymentMethods = com.smartledger.util.PaymentMethods.PRESETS

    // 应用筛选
    val categoryById = remember(categories) { categories.associate { it.id to it.name } }
    val categoryNames = remember(categories, selectedType) {
        categories.filter { selectedType == null || it.type == selectedType }.map { it.name }.distinct()
    }
    LaunchedEffect(selectedType, categoryNames) {
        if (selectedCategoryName != null && selectedCategoryName !in categoryNames) {
            selectedCategoryName = null
        }
    }
    val filteredResults = remember(searchResults, selectedType, selectedCategoryName, selectedPayment, categoryById) {
        val payment = selectedPayment
        searchResults.filter { t ->
            (selectedType == null || t.type == selectedType) &&
                (selectedCategoryName == null || categoryById[t.categoryId] == selectedCategoryName) &&
                (payment == null || com.smartledger.util.PaymentMethods.matches(payment, t.paymentMethod))
        }
    }

    Scaffold(
        containerColor = SmartLedgerColors.bg,
        topBar = {
            TopAppBar(
                title = {
                    OutlinedTextField(
                        value = searchText,
                        onValueChange = viewModel::search,
                        placeholder = { Text("搜索商户名、备注、金额...", color = SmartLedgerColors.fgSecondary) },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        trailingIcon = {
                            if (searchText.isNotEmpty()) {
                                IconButton(onClick = { viewModel.search("") }) {
                                    Icon(Icons.Default.Clear, contentDescription = "清空")
                                }
                            }
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, tint = SmartLedgerColors.fgSecondary)
                        },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = SmartLedgerColors.accent,
                            cursorColor = SmartLedgerColors.accent,
                            unfocusedContainerColor = SmartLedgerColors.surface,
                            focusedContainerColor = SmartLedgerColors.surface
                        )
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = SmartLedgerColors.fg)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = SmartLedgerColors.bg)
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            // ═══ 筛选栏 ═══
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                // 类型筛选
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterPill("全部", selectedType == null) { selectedType = null }
                    }
                    item {
                        FilterPill("支出", selectedType == "expense") { selectedType = "expense" }
                    }
                    item {
                        FilterPill("收入", selectedType == "income") { selectedType = "income" }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 支付方式筛选
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterPill("全部渠道", selectedPayment == null) { selectedPayment = null }
                    }
                    items(paymentMethods) { method ->
                        FilterPill(method, selectedPayment == method) { selectedPayment = method }
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                // 分类筛选
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item {
                        FilterPill("全部分类", selectedCategoryName == null) { selectedCategoryName = null }
                    }
                    items(categoryNames, key = { it }) { name ->
                        FilterPill(name, selectedCategoryName == name) {
                            selectedCategoryName = if (selectedCategoryName == name) null else name
                        }
                    }
                }
            }

            HorizontalDivider(color = SmartLedgerColors.border, thickness = 0.5.dp)

            // ═══ 搜索结果 ═══
            if (idle || filteredResults.isEmpty()) {
                Column(
                    modifier = Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = SmartLedgerColors.accent,
                        modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = if (idle) "搜索账单" else "没有找到匹配的记录",
                        style = MaterialTheme.typography.titleLarge,
                        color = SmartLedgerColors.fg
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = if (idle) "输入商户名、备注或金额，也可以直接筛选" else "试试其他关键词，或减少筛选条件",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SmartLedgerColors.fgSecondary
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item { Spacer(modifier = Modifier.height(8.dp)) }

                    item {
                        Text(
                            text = "找到 ${filteredResults.size} 条记录",
                            style = MaterialTheme.typography.labelMedium,
                            color = SmartLedgerColors.fgSecondary
                        )
                    }

                    items(filteredResults, key = { it.id }) { transaction ->
                        SearchResultItem(
                            transaction = transaction,
                            categoryName = categoryById[transaction.categoryId] ?: "其他"
                        )
                    }

                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun FilterPill(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(
                if (selected) SmartLedgerColors.accent
                else SmartLedgerColors.surface
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            color = if (selected) SmartLedgerColors.onAccent else SmartLedgerColors.fg
        )
    }
}

@Composable
private fun SearchResultItem(transaction: Transaction, categoryName: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.5.dp, SmartLedgerColors.border),
        colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = SmartLedgerColors.surfaceHover,
                        shape = RoundedCornerShape(12.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = categoryName.take(1),
                    fontWeight = FontWeight.Bold,
                    color = SmartLedgerColors.fg
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = categoryName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = SmartLedgerColors.fg
                )
                Row {
                    val subtitle = buildString {
                        transaction.merchant?.let { append(it) }
                        if (transaction.merchant != null && transaction.note != null) append(" · ")
                        transaction.note?.let { append(it) }
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = SmartLedgerColors.fgSecondary
                        )
                    }
                    if (transaction.paymentMethod != null) {
                        Text(
                            text = " · ${transaction.paymentMethod}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SmartLedgerColors.accent
                        )
                    }
                }
                Text(
                    text = remember(transaction.transactionTime) { DateUtil.formatDateTime(transaction.transactionTime) },
                    style = MaterialTheme.typography.labelSmall,
                    color = SmartLedgerColors.fgSecondary
                )
            }
            Text(
                text = "${if (transaction.type == "expense") "-" else "+"}￥${CurrencyUtil.format(transaction.amount)}",
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                fontWeight = FontWeight.Bold,
                color = if (transaction.type == "expense") SmartLedgerColors.expense else SmartLedgerColors.income
            )
        }
    }
}

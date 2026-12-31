package com.smartledger.ui.profile

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.smartledger.data.db.AppDatabase
import com.smartledger.service.PendingConfirmStore
import com.smartledger.ui.components.SmartLedgerInputDialog
import com.smartledger.ui.navigation.OnTabResumed
import com.smartledger.ui.navigation.ledgerContentPadding
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.util.UpdateChecker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun ProfileScreen(
    onNavigateToPending: () -> Unit = {},
    onNavigateToBillImport: () -> Unit = {},
    onNavigateToCalendar: () -> Unit = {},
    onNavigateToBudget: () -> Unit = {},
    onNavigateToCategory: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToBackup: () -> Unit = {},
    onExport: () -> Unit = {},
    isActive: Boolean = true,
    bottomBarPadding: Dp = 0.dp
) {
    val context = LocalContext.current.applicationContext
    var prefs by remember { mutableStateOf<SharedPreferences?>(null) }
    var nickname by remember { mutableStateOf("记账用户") }
    var appVersionLabel by remember { mutableStateOf("") }
    var showEditName by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val (store, name) = withContext(Dispatchers.IO) {
            val store = context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
            store to (store.all["nickname"] as? String).orEmpty().ifBlank { "记账用户" }
        }
        prefs = store
        nickname = name
        appVersionLabel = withContext(Dispatchers.IO) { UpdateChecker.currentVersionLabel(context) }
    }

    var pendingCount by remember { mutableIntStateOf(0) }
    var daysSinceFirst by remember { mutableIntStateOf(1) }
    OnTabResumed(isActive) {
        val (count, days) = withContext(Dispatchers.IO) {
            val count = PendingConfirmStore.list(context).size
            val first = try {
                AppDatabase.getInstance(context).transactionDao().getFirstTransactionTime()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            val days = if (first != null && first > 0)
                ((System.currentTimeMillis() - first) / 86_400_000L).toInt().coerceAtLeast(1)
            else 1
            count to days
        }
        pendingCount = count
        daysSinceFirst = days
    }

    Box(Modifier.fillMaxSize().background(SmartLedgerColors.bg).ledgerContentPadding(bottomBarPadding)) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(modifier = Modifier.height(48.dp))

            // ═══ 头像 ═══
            Box(
                modifier = Modifier
                    .size(80.dp)
                    .clip(CircleShape)
                    .background(SmartLedgerColors.accentDim)
                    .clickable(enabled = prefs != null) { showEditName = true },
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = nickname.first().toString(),
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = SmartLedgerColors.accent
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            // ═══ 昵称（可点击修改）═══
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.clickable(enabled = prefs != null) { showEditName = true }
            ) {
                Text(
                    text = nickname,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = SmartLedgerColors.fg
                )
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    Icons.Outlined.Edit,
                    contentDescription = "修改昵称",
                    tint = SmartLedgerColors.fgSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            // ═══ 陪伴天数 ═══
            Text(
                text = "智能记账已陪伴您 $daysSinceFirst 天",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.fgSecondary
            )

            Spacer(modifier = Modifier.height(40.dp))

            // ═══ 功能列表 ═══
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(SmartLedgerColors.surface)
                    .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp))
            ) {
                MenuItem(
                    icon = Icons.AutoMirrored.Outlined.FactCheck,
                    label = "待确认",
                    detail = if (pendingCount > 0) "$pendingCount 笔" else null,
                    onClick = onNavigateToPending
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.CalendarMonth,
                    label = "账单日历",
                    onClick = onNavigateToCalendar
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.FileDownload,
                    label = "账单导入",
                    onClick = onNavigateToBillImport
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.Schedule,
                    label = "预算管理",
                    onClick = onNavigateToBudget
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.GridView,
                    label = "分类管理",
                    onClick = onNavigateToCategory
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.Download,
                    label = "数据导出",
                    onClick = onExport
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.SaveAlt,
                    label = "数据备份",
                    onClick = onNavigateToBackup
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = SmartLedgerColors.border,
                    thickness = 0.5.dp
                )
                MenuItem(
                    icon = Icons.Outlined.Settings,
                    label = "设置",
                    onClick = onNavigateToSettings
                )
            }

            Spacer(modifier = Modifier.height(24.dp))

            // ═══ 版本号（读安装包，勿写死）═══
            Text(
                text = appVersionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = SmartLedgerColors.fgSecondary
            )

            Spacer(modifier = Modifier.height(32.dp))
        }
    }

    // ═══ 修改昵称弹窗 ═══
    if (isActive && showEditName) {
        var editName by remember { mutableStateOf(nickname) }
        SmartLedgerInputDialog(
            onDismissRequest = { showEditName = false },
            title = "修改昵称",
            label = "昵称",
            value = editName,
            onValueChange = { editName = it },
            confirmText = "保存",
            onConfirm = {
                val newName = editName.trim()
                if (newName.isNotBlank()) {
                    nickname = newName
                    prefs?.edit()?.putString("nickname", newName)?.apply()
                }
                showEditName = false
            }
        )
    }
}

// ═══════════════════════════════════════════════════════
// 菜单项
// ═══════════════════════════════════════════════════════

@Composable
private fun MenuItem(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    detail: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = SmartLedgerColors.fg,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = SmartLedgerColors.fg,
            modifier = Modifier.weight(1f)
        )
        if (!detail.isNullOrBlank()) {
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.accent
            )
            Spacer(modifier = Modifier.width(4.dp))
        }
        Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = SmartLedgerColors.fgSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

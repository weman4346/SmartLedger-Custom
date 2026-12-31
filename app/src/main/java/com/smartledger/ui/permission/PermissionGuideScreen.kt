package com.smartledger.ui.permission

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.service.CaptureScenario
import com.smartledger.service.CaptureSimulator
import com.smartledger.service.PaymentAccessibilityService
import com.smartledger.util.RawCaptureLogStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

@Composable
fun PermissionGuideScreen(
    onBack: () -> Unit = {},
    onComplete: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var notificationListenerEnabled by remember { mutableStateOf(isNotificationListenerEnabled(context)) }
    var accessibilityEnabled by remember { mutableStateOf(isRefundServiceEnabled(context)) }
    var canDrawOverlays by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var batteryOptimized by remember { mutableStateOf(isBatteryOptimizationIgnored(context)) }
    val smsPermissions = remember {
        arrayOf(android.Manifest.permission.RECEIVE_SMS, android.Manifest.permission.READ_SMS)
    }
    fun smsGranted() = smsPermissions.all {
        androidx.core.content.ContextCompat.checkSelfPermission(context, it) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    var smsPermissionGranted by remember { mutableStateOf(smsGranted()) }
    val smsLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { smsPermissionGranted = smsGranted() }
    var postNotificationsGranted by remember {
        mutableStateOf(isPostNotificationsGranted(context))
    }

    val postNotificationLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        postNotificationsGranted = granted
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                notificationListenerEnabled = isNotificationListenerEnabled(context)
                accessibilityEnabled = isRefundServiceEnabled(context)
                canDrawOverlays = Settings.canDrawOverlays(context)
                batteryOptimized = isBatteryOptimizationIgnored(context)
                smsPermissionGranted = smsGranted()
                postNotificationsGranted = isPostNotificationsGranted(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Scaffold(
        containerColor = SmartLedgerColors.bg,
        bottomBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .background(SmartLedgerColors.bg)
                    .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Button(
                    onClick = onComplete,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = SmartLedgerColors.accent),
                    enabled = notificationListenerEnabled
                ) {
                    Text(
                        "完成设置，开始使用",
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )
                }
                TextButton(
                    onClick = onComplete,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (notificationListenerEnabled) "进入软件"
                        else "稍后设置，先手动记账",
                        color = SmartLedgerColors.fgSecondary
                    )
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.accentDim)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(SmartLedgerColors.accent),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Notifications,
                            contentDescription = null,
                            tint = SmartLedgerColors.onAccent,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "清账 · 自动记账",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = SmartLedgerColors.fg
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "识别支付通知与银行短信，自动合并重复账单",
                        style = MaterialTheme.typography.bodyMedium,
                        textAlign = TextAlign.Center,
                        color = SmartLedgerColors.fgSecondary
                    )
                }
            }

            Text("小米 HyperOS 3.0.8.0 授权清单", fontWeight = FontWeight.Bold,
                color = SmartLedgerColors.fg, fontSize = 18.sp, modifier = Modifier.padding(vertical = 6.dp))
            PermissionItem(
                "1. 通知使用权", "允许清账识别支付通知。", notificationListenerEnabled,
                "通知使用权设置", { openNotificationListenerSettings(context) }
            )
            PermissionItem(
                "2. 悬浮窗权限", "入账后可立即修改分类或撤销。未授权时尝试发送本地通知。", canDrawOverlays,
                "悬浮窗设置", { openOverlaySettings(context) }
            )
            PermissionItem(
                "3. 短信权限 + 小米「读取通知类短信」",
                "系统设置 → 应用设置 → 应用管理 → 清账 → 权限管理 → 短信 → 设为允许，并开启「读取通知类短信」\n本版本在系统中显示为「智能记账」。",
                smsPermissionGranted, "申请短信权限", { smsLauncher.launch(smsPermissions) },
                "应用信息", { openAppDetails(context) }, "系统短信权限"
            )
            PermissionItem(
                "4. 无障碍服务（识别退款详情）",
                "可选。仅在本机读取支付宝、美团、拼多多、京东、抖音、闲鱼的退款完成页，识别退款金额和原单线索。已移除微信读取。若开关置灰，请到应用信息 → 右上角⋮ → 允许受限设置。",
                accessibilityEnabled, "无障碍设置", {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                        .onFailure { openAppDetails(context) }
                }, "应用信息", { openAppDetails(context) }
            )
            Text(
                "已彻底关闭微信监听与无障碍读取。微信绑卡消费/退款请在「交通银行」「招商银行 / 掌上生活」App 开启免费 0 元动账通知，配合 5 大电商退款即可全程自动记账。",
                style = MaterialTheme.typography.bodyMedium,
                color = SmartLedgerColors.fgSecondary
            )
            PermissionItem(
                "5. 允许受限设置（HyperOS 侧载解锁）",
                "若通知使用权开关置灰，请到 应用信息 → 右上角⋮ → 允许受限设置",
                null, "应用信息", { openAppDetails(context) }
            )
            PermissionItem(
                "6. 自启动与省电无限制",
                "在应用信息中允许后台自启动，并将省电策略设为无限制。自启动状态需手动核对。",
                batteryOptimized, "电池优化", { openBatteryOptimization(context) },
                "应用信息", { openAppDetails(context) }, "电池优化豁免"
            )
            TextButton(onClick = { openAutoStartSettings(context) }) { Text("打开自启动管理") }
            PermissionItem(
                "发送通知（推荐）", "用于显示入账提示和后台运行状态。", postNotificationsGranted,
                "通知设置", {
                    if (!postNotificationsGranted && android.os.Build.VERSION.SDK_INT >= 33) {
                        postNotificationLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    } else openAppDetails(context)
                }
            )
            SimulatorPanel()
            CaptureLogPanel()
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun isRefundServiceEnabled(context: Context): Boolean {
    val target = ComponentName(context, PaymentAccessibilityService::class.java)
    return Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == target }
}

@Composable
private fun CaptureLogPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember { mutableStateOf(emptyList<RawCaptureLogStore.Entry>()) }
    var busy by remember { mutableStateOf(false) }
    var limit by remember { mutableIntStateOf(10) }
    val date = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()) }
    suspend fun reload(clear: Boolean = false) {
        busy = true
        entries = withContext(Dispatchers.IO) {
            if (clear) RawCaptureLogStore.clear(context)
            RawCaptureLogStore.getAll(context)
        }
        limit = 10
        busy = false
    }
    LaunchedEffect(Unit) { reload() }
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("最近捕获日志", fontWeight = FontWeight.Bold, color = SmartLedgerColors.fg, fontSize = 18.sp)
            Text("仅本机保留最近 100 条。复制会将全部日志放入系统剪贴板，分享前请检查敏感信息。",
                color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
            Row {
                TextButton(enabled = !busy, onClick = { scope.launch { reload() } }) { Text("刷新") }
                TextButton(enabled = !busy && entries.isNotEmpty(), onClick = {
                    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                    val clip = android.content.ClipData.newPlainText("捕获日志", RawCaptureLogStore.formatForCopy(entries))
                    clip.description.extras = android.os.PersistableBundle().apply {
                        putBoolean("android.content.extra.IS_SENSITIVE", true)
                    }
                    clipboard?.setPrimaryClip(clip)
                    android.widget.Toast.makeText(context, "日志已复制", android.widget.Toast.LENGTH_SHORT).show()
                }) { Text("复制") }
                TextButton(enabled = !busy && entries.isNotEmpty(),
                    onClick = { scope.launch { reload(clear = true) } }) { Text("清空", color = SmartLedgerColors.expense) }
            }
            if (entries.isEmpty() && !busy) Text("暂无捕获记录", color = SmartLedgerColors.fgSecondary)
            entries.take(limit).forEach { row ->
                HorizontalDivider(color = SmartLedgerColors.border)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(date.format(Instant.ofEpochMilli(row.time)), color = SmartLedgerColors.fgSecondary, fontSize = 11.sp)
                    Text(row.source, Modifier.background(SmartLedgerColors.surfaceHover, RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, color = SmartLedgerColors.fg)
                    Text(row.status, Modifier.background(SmartLedgerColors.accentDim, RoundedCornerShape(8.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, color = SmartLedgerColors.accent)
                }
                Text(row.summary, color = SmartLedgerColors.fg, fontSize = 14.sp)
                Text(listOf(row.appOrSender, row.detail).filter(String::isNotBlank).joinToString(" · "),
                    color = SmartLedgerColors.fgSecondary, fontSize = 12.sp)
            }
            if (limit < entries.size) TextButton(onClick = { limit += 10 }) { Text("查看更多") }
        }
    }
}

@Composable
private fun PermissionItem(
    title: String, description: String, granted: Boolean?,
    action: String, onAction: () -> Unit,
    extraAction: String? = null, onExtra: () -> Unit = {}, statusLabel: String = "",
) {
    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = SmartLedgerColors.fg)
            val status = when (granted) {
                true -> "已开启"
                false -> "未开启"
                null -> "需手动确认"
            }
            Text(listOf(statusLabel, status).filter { it.isNotEmpty() }.joinToString(" · "), Modifier.background(
                if (granted == true) SmartLedgerColors.accentDim else SmartLedgerColors.surfaceHover,
                RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                color = if (granted == true) SmartLedgerColors.accent else SmartLedgerColors.fgSecondary,
                fontSize = 12.sp)
            Text(description, style = MaterialTheme.typography.bodySmall, color = SmartLedgerColors.fgSecondary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = onAction) { Text(action) }
                if (extraAction != null) TextButton(onClick = onExtra) { Text(extraAction) }
            }
        }
    }
}

@Composable
private fun SimulatorPanel() {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    Text("真机功能模拟测试", color = SmartLedgerColors.fg, fontWeight = FontWeight.Bold,
        fontSize = 18.sp, modifier = Modifier.padding(top = 12.dp))
    Text("每次会在本机新增测试账单，计入统计。可在悬浮窗撤销或在首页删除。测试记录只与本次模拟匹配。",
        color = SmartLedgerColors.fgSecondary, fontSize = 13.sp)
    CaptureScenario.entries.forEach { scenario ->
        OutlinedButton(
            modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
            enabled = !running,
            onClick = {
                running = true
                status = "正在模拟…"
                scope.launch {
                    try {
                        status = CaptureSimulator.run(app, scenario)
                    } catch (_: Exception) {
                        status = "模拟未完成，请检查已生成的账单"
                    } finally {
                        running = false
                    }
                }
            }
        ) { Text(scenario.title, textAlign = TextAlign.Center) }
    }
    if (status.isNotEmpty()) {
        Text(status, Modifier.fillMaxWidth().background(SmartLedgerColors.accentDim, RoundedCornerShape(12.dp))
            .padding(14.dp), color = SmartLedgerColors.accent, fontSize = 14.sp)
    }
}

private fun isNotificationListenerEnabled(context: Context): Boolean {
    return com.smartledger.service.ListenerStatus.isEnabledInSettings(context)
}

private fun isPostNotificationsGranted(context: Context): Boolean {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return true
    return androidx.core.content.ContextCompat.checkSelfPermission(
        context,
        android.Manifest.permission.POST_NOTIFICATIONS
    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
}

private fun isBatteryOptimizationIgnored(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openNotificationListenerSettings(context: Context) {
    com.smartledger.service.ListenerStatus.openListenerSettings(context)
}

private fun openOverlaySettings(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                data = android.net.Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    } catch (e: Exception) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

private fun openAutoStartSettings(context: Context) {
    try {
        val intent = Intent().apply {
            component = ComponentName(
                "com.vivo.permissionmanager",
                "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"
            )
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (e: Exception) {
        try {
            val intent = Intent().apply {
                component = ComponentName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.autostart.AutoStartManagementActivity"
                )
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e2: Exception) {
            openAppDetails(context)
        }
    }
}

private fun openBatteryOptimization(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    } catch (e: Exception) {
        openAppDetails(context)
    }
}

private fun openAppDetails(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = android.net.Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    } catch (e: Exception) {
        context.startActivity(Intent(Settings.ACTION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

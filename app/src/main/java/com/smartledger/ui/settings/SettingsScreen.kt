package com.smartledger.ui.settings

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.smartledger.service.AutoCapture
import com.smartledger.service.KeepAliveService
import com.smartledger.service.ParsedScreenshotReceipt
import com.smartledger.service.ScreenshotOcrEngine
import com.smartledger.service.ScreenshotParseOutcome
import com.smartledger.service.ScreenshotPaymentParser
import com.smartledger.ui.components.SkinPicker
import com.smartledger.ui.components.SmartLedgerDialog
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.ui.theme.ThemeManager
import com.smartledger.ui.theme.ThemeMode
import com.smartledger.util.CurrencyUtil
import com.smartledger.util.OverlayPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    onBack: () -> Unit = {},
    onPermissions: () -> Unit = {},
    onNavigateToFeedback: () -> Unit = {},
    onNavigateToPrivacy: () -> Unit = {}
) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE) }
    val overlay = remember { OverlayPrefs(context) }
    var autoOffset by remember { mutableStateOf(overlay.autoOffsetUniqueRecentRefund) }
    var refundWindow by remember { mutableIntStateOf(overlay.autoOffsetWindowMinutes) }

    // 深色模式状态
    val themeMode by ThemeManager.themeMode
    var showSkins by rememberSaveable { mutableStateOf(false) }
    if (showSkins) SkinPicker { showSkins = false }
    var autoBackupEnabled by remember {
        mutableStateOf(prefs.getBoolean("auto_backup", true))
    }
    var debugToastsEnabled by remember {
        mutableStateOf(prefs.getBoolean("debug_toasts", false))
    }
    var confirmUncertain by remember {
        mutableStateOf(prefs.getBoolean("confirm_uncertain", true))
    }
    var confirmAllAuto by remember {
        mutableStateOf(prefs.getBoolean("confirm_all_auto", false))
    }
    var screenshotAutoEnabled by remember { mutableStateOf(ScreenshotPrefs.isEnabled(context)) }
    var walletOnly by remember { mutableStateOf(ScreenshotPrefs.isWalletOnly(context)) }
    var hasImagePermission by remember { mutableStateOf(ScreenshotPrefs.hasFullImagePermission(context)) }
    var lastStatus by remember { mutableStateOf(ScreenshotPrefs.lastStatus(context)) }
    val scope = rememberCoroutineScope()
    var testResult by remember { mutableStateOf<ScreenshotTestResult?>(null) }
    var testing by remember { mutableStateOf(false) }

    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == ScreenshotPrefs.KEY_LAST_STATUS) lastStatus = ScreenshotPrefs.lastStatus(context)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val pickScreenshot = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && !testing) {
            testing = true
            scope.launch {
                try {
                    val result = try {
                        withContext(Dispatchers.IO) {
                            val lines = ScreenshotOcrEngine(context.contentResolver).use { it.recognize(uri) }
                            ScreenshotTestResult(lines, ScreenshotPaymentParser.parseDetailed(lines, walletOnly))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        ScreenshotTestResult(emptyList(), ScreenshotParseOutcome(null, "截图识别失败"))
                    }
                    testResult = result
                    val summary = result.outcome.receipt?.let { "识别到${it.typeLabel} ¥${CurrencyUtil.fixed(it.amount)}，尚未记账" }
                        ?: result.outcome.rejectReason
                    ScreenshotPrefs.recordLastStatus(context, "截图测试 $summary")
                } finally {
                    testing = false
                }
            }
        }
    }

    testResult?.let { result ->
        ScreenshotTestDialog(
            result = result,
            onDismiss = { testResult = null },
            onRecord = { receipt ->
                if (testResult == null) return@ScreenshotTestDialog
                testResult = null
                scope.launch {
                    val message = try {
                        withContext(Dispatchers.IO) { recordTestReceipt(context, receipt, result.lines) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        "记账失败，请检查账单"
                    }
                    ScreenshotPrefs.recordLastStatus(context, "手动记账 $message")
                    Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                }
            },
        )
    }

    fun setScreenshotAuto(enabled: Boolean) {
        ScreenshotPrefs.setEnabled(context, enabled)
        screenshotAutoEnabled = enabled
        KeepAliveService.syncScreenshotObserver(context)
    }

    val imagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        hasImagePermission = granted && ScreenshotPrefs.hasFullImagePermission(context)
        setScreenshotAuto(hasImagePermission)
        if (!hasImagePermission) {
            Toast.makeText(context, "请将照片权限设为“允许全部”，否则后台无法检测新截图", Toast.LENGTH_LONG).show()
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        hasImagePermission = ScreenshotPrefs.hasFullImagePermission(context)
        if (screenshotAutoEnabled) KeepAliveService.syncScreenshotObserver(context)
        lastStatus = ScreenshotPrefs.lastStatus(context)
    }

    val appVersionLabel = remember {
        com.smartledger.util.UpdateChecker.currentVersionLabel(context)
    }

    Box(modifier = Modifier.fillMaxSize().background(SmartLedgerColors.bg)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 32.dp)
        ) {
            // ═══ 顶部栏 ═══
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回", tint = SmartLedgerColors.fg)
                    }
                    Text(
                        text = "设置",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = SmartLedgerColors.fg
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }

            // ═══ 外观 ═══
            item {
                SectionTitle("外观")
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column {
                        ThemeOption(
                            label = "跟随系统",
                            selected = themeMode == ThemeMode.SYSTEM,
                            onClick = {
                                ThemeManager.setTheme(ThemeMode.SYSTEM)
                                prefs.edit().putString("theme_mode", "SYSTEM").apply()
                            }
                        )
                        DividerLine()
                        ThemeOption(
                            label = "浅色模式",
                            selected = themeMode == ThemeMode.LIGHT,
                            onClick = {
                                ThemeManager.setTheme(ThemeMode.LIGHT)
                                prefs.edit().putString("theme_mode", "LIGHT").apply()
                            }
                        )
                        DividerLine()
                        ThemeOption(
                            label = "深色模式",
                            selected = themeMode == ThemeMode.DARK,
                            onClick = {
                                ThemeManager.setTheme(ThemeMode.DARK)
                                prefs.edit().putString("theme_mode", "DARK").apply()
                            }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }

            item {
                Card(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    MenuSettingItem("切换皮肤", subtitle = SkinManager.skin.value.title,
                        onClick = { showSkins = true })
                }
            }
            item { Spacer(Modifier.height(20.dp)) }

            // ═══ 数据 ═══
            item {
                SectionTitle("数据")
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column {
                        SwitchItem(
                            label = "自动备份",
                            description = "每周自动备份一次，只保留近 30 天的备份文件",
                            checked = autoBackupEnabled,
                            onCheckedChange = { enabled ->
                                autoBackupEnabled = enabled
                                prefs.edit().putBoolean("auto_backup", enabled).apply()
                                if (enabled) {
                                    com.smartledger.util.AutoBackupScheduler.schedule(context)
                                    Toast.makeText(context, "已开启每周自动备份", Toast.LENGTH_SHORT).show()
                                } else {
                                    com.smartledger.util.AutoBackupScheduler.cancel(context)
                                    Toast.makeText(context, "已关闭自动备份", Toast.LENGTH_SHORT).show()
                                }
                            }
                        )
                        DividerLine()
                        SwitchItem(
                            label = "调试提示",
                            description = "自动记账时弹出 Toast 提示（排查问题用）",
                            checked = debugToastsEnabled,
                            onCheckedChange = { enabled ->
                                debugToastsEnabled = enabled
                                prefs.edit().putBoolean("debug_toasts", enabled).apply()
                            }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }

            item { SectionTitle("桌面与快捷") }
            item {
                var ballEnabled by remember { mutableStateOf(com.smartledger.service.FloatBallPrefs.isEnabled(context)) }
                var ballSize by remember { mutableIntStateOf(com.smartledger.service.FloatBallPrefs.sizeDp(context)) }
                var waitingOverlay by remember { mutableStateOf(false) }
                val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
                DisposableEffect(lifecycleOwner) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                            if (waitingOverlay) {
                                waitingOverlay = false
                                if (com.smartledger.service.FloatBallPrefs.canDraw(context)) {
                                    com.smartledger.service.FloatBallPrefs.setEnabled(context, true)
                                }
                            }
                            ballEnabled = com.smartledger.service.FloatBallPrefs.isEnabled(context)
                            ballSize = com.smartledger.service.FloatBallPrefs.sizeDp(context)
                            com.smartledger.service.FloatBallService.sync(context)
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column {
                        SwitchItem(
                            label = "悬浮球",
                            description = "在其他应用界面显示快捷入口，可查看今日支出并记一笔。默认关闭。",
                            checked = ballEnabled,
                            onCheckedChange = { enabled ->
                                if (enabled && !com.smartledger.service.FloatBallPrefs.canDraw(context)) {
                                    waitingOverlay = true
                                    context.startActivity(
                                        Intent(
                                            android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${context.packageName}")
                                        )
                                    )
                                } else {
                                    ballEnabled = enabled
                                    com.smartledger.service.FloatBallPrefs.setEnabled(context, enabled)
                                    com.smartledger.service.FloatBallService.sync(context)
                                }
                            }
                        )
                        if (ballEnabled) {
                            DividerLine()
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                                Text(
                                    "大小 ${ballSize}",
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = SmartLedgerColors.fg
                                )
                                Slider(
                                    value = ballSize.toFloat(),
                                    onValueChange = { ballSize = it.toInt() },
                                    onValueChangeFinished = {
                                        com.smartledger.service.FloatBallPrefs.setSizeDp(context, ballSize)
                                        com.smartledger.service.FloatBallService.sync(context)
                                    },
                                    valueRange = 40f..64f
                                )
                            }
                        }
                        DividerLine()
                        var widgetEnabled by remember {
                            mutableStateOf(com.smartledger.widget.LedgerWidgetProvider.isEnabled(context))
                        }
                        SwitchItem(
                            label = "桌面小组件",
                            description = "在主屏幕显示今日支出和本月剩余预算。关闭后，已添加到桌面的小组件不会被移除，仅停止显示金额。",
                            checked = widgetEnabled,
                            onCheckedChange = { enabled ->
                                widgetEnabled = enabled
                                com.smartledger.widget.LedgerWidgetProvider.setEnabled(context, enabled)
                                if (enabled) {
                                    com.smartledger.widget.LedgerWidgetProvider.requestPin(context)
                                }
                            }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }

            // ═══ 自动记账 ═══
            item {
                SectionTitle("自动记账")
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column {
                        SwitchItem(
                            label = "截图自动记账",
                            description = "截取付款或退款页后在本机离线识别，只看新截图，不读取微信界面",
                            checked = screenshotAutoEnabled,
                            onCheckedChange = { enabled ->
                                hasImagePermission = ScreenshotPrefs.hasFullImagePermission(context)
                                if (enabled && !hasImagePermission) {
                                    imagePermission.launch(ScreenshotPrefs.requiredImagePermission(Build.VERSION.SDK_INT))
                                } else {
                                    setScreenshotAuto(enabled)
                                }
                            }
                        )
                        if (screenshotAutoEnabled) {
                            Text(
                                text = "最近状态  " + lastStatus.ifBlank { "等待新截图" },
                                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = SmartLedgerColors.fgSecondary,
                            )
                            DividerLine()
                            MenuSettingItem(
                                label = "选一张截图测试识别",
                                subtitle = if (testing) "正在本机识别…" else "查看识别文字和结果，确认后才会记账",
                                onClick = if (testing) null else ({
                                    pickScreenshot.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                                }),
                            )
                            if (!hasImagePermission) {
                                DividerLine()
                                MenuSettingItem(
                                    label = "照片权限不足，点此打开设置",
                                    onClick = {
                                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)))
                                    }
                                )
                            }
                            DividerLine()
                            SwitchItem(
                                label = "跳过银行卡截图",
                                description = "只记零钱、零钱通、余额等没有银行短信的交易，避免重复记账",
                                checked = walletOnly,
                                onCheckedChange = {
                                    ScreenshotPrefs.setWalletOnly(context, it)
                                    walletOnly = it
                                }
                            )
                        }
                        DividerLine()
                        SwitchItem(
                            label = "模糊账单需确认",
                            description = "金额截断、券类推送等不确定时，先弹窗确认并可改金额",
                            checked = confirmUncertain,
                            onCheckedChange = { enabled ->
                                confirmUncertain = enabled
                                prefs.edit().putBoolean("confirm_uncertain", enabled).apply()
                            }
                        )
                        DividerLine()
                        SwitchItem(
                            label = "全部自动记账需确认",
                            description = "支付宝/银行卡等所有识别结果都先确认再入账",
                            checked = confirmAllAuto,
                            onCheckedChange = { enabled ->
                                confirmAllAuto = enabled
                                prefs.edit().putBoolean("confirm_all_auto", enabled).apply()
                            }
                        )
                        DividerLine()
                        SwitchItem(
                            "无金额退款自动冲销近期唯一单",
                            "支付宝退款通知未显示金额时，若所选时段仅有一笔可退款消费，自动冲销其剩余金额。可撤销或换一笔。",
                            autoOffset
                        ) {
                            autoOffset = it
                            overlay.autoOffsetUniqueRecentRefund = it
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for ((minutes, label) in listOf(30 to "30分钟", 1440 to "当天")) {
                                FilterChip(selected = refundWindow == minutes, enabled = autoOffset,
                                    onClick = {
                                        refundWindow = minutes
                                        overlay.autoOffsetWindowMinutes = minutes
                                    }, label = { Text(label) }, modifier = Modifier.weight(1f))
                            }
                        }
                        DividerLine()
                        MenuSettingItem(
                            label = "授权清单与真机模拟测试",
                            subtitle = "小米 HyperOS 3.0.8.0 · 通知、短信与后台运行",
                            onClick = onPermissions
                        )
                        DividerLine()
                        MenuSettingItem(
                            label = "通知使用权",
                            onClick = { openNotificationListenerSettings(context) }
                        )
                        DividerLine()
                        MenuSettingItem(
                            label = "悬浮窗权限",
                            onClick = {
                                try {
                                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
                                        data = android.net.Uri.fromParts("package", context.packageName, null)
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                } catch (_: Exception) {}
                            }
                        )
                        DividerLine()
                        MenuSettingItem(
                            label = "电池优化",
                            onClick = {
                                try {
                                    context.startActivity(android.content.Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    })
                                } catch (_: Exception) {}
                            }
                        )
                    }
                }
            }

            // 自动记账故障提示
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                        .clickable { openNotificationListenerSettings(context) },
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.accentDim)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            Icons.Outlined.Info,
                            contentDescription = null,
                            tint = SmartLedgerColors.accent,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "没有自动记账？",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = SmartLedgerColors.fg
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "1. 安装或更新 App 后：系统会强制关闭通知使用权，需重新开启一次（Android 限制，无法跳过）。\n" +
                                    "2. 日常杀后台导致断开：打开应用会先尝试重连。仍无效时，点下面打开「智能记账」这一项，把开关关掉再打开。\n" +
                                    "3. 请允许自启动和后台高耗电，并在最近任务里锁定本应用。",
                                style = MaterialTheme.typography.bodySmall,
                                color = SmartLedgerColors.fgSecondary,
                                lineHeight = 20.sp
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "点此去开启 / 开关通知使用权 →",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Medium,
                                color = SmartLedgerColors.accent
                            )
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }

            // ═══ 关于 ═══
            item { SectionTitle("悬浮窗确认设置") }
            item { OverlaySettings() }
            item { SectionTitle("外币汇率设置") }
            item { RateSettings() }
            item { SectionTitle("可选 AI 自动分类接口设置") }
            item { AiSettings() }
            item {
                SectionTitle("关于")
            }
            item {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                        .border(0.5.dp, SmartLedgerColors.border, RoundedCornerShape(16.dp)),
                    shape = RoundedCornerShape(16.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    colors = CardDefaults.cardColors(containerColor = SmartLedgerColors.surface)
                ) {
                    Column {
                        MenuSettingItem(
                            label = "反馈建议",
                            onClick = onNavigateToFeedback
                        )
                        DividerLine()
                        MenuSettingItem(
                            label = "隐私政策",
                            onClick = onNavigateToPrivacy
                        )
                        DividerLine()
                        MenuSettingItem(
                            label = "本地安全定制版（已禁用联网更新）",
                            subtitle = appVersionLabel
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String) {
    Text(
        text = title,
        fontSize = 13.sp,
        fontWeight = FontWeight.Medium,
        color = SmartLedgerColors.fgSecondary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
    )
}

@Composable
private fun ThemeOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
            color = SmartLedgerColors.fg,
            modifier = Modifier.weight(1f)
        )
        RadioButton(
            selected = selected,
            onClick = onClick,
            colors = RadioButtonDefaults.colors(
                selectedColor = SmartLedgerColors.accent,
                unselectedColor = SmartLedgerColors.fgSecondary
            )
        )
    }
}

@Composable
internal fun SwitchItem(
    label: String,
    description: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = SmartLedgerColors.fg
            )
            Text(
                description,
                modifier = Modifier.padding(top = 3.dp),
                fontSize = 13.sp,
                lineHeight = 18.sp,
                color = SmartLedgerColors.fgSecondary
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = SmartLedgerColors.onAccent,
                checkedTrackColor = SmartLedgerColors.accent,
                uncheckedThumbColor = androidx.compose.ui.graphics.Color.White,
                uncheckedTrackColor = SmartLedgerColors.border
            )
        )
    }
}

private data class ScreenshotTestResult(val lines: List<String>, val outcome: ScreenshotParseOutcome)

private val invisibleOcrCharacter = Regex("""(?! )[\p{Z}\p{Cc}\p{Cf}\uFE00-\uFE0F]""")

internal fun escapeOcrLine(line: String): String = invisibleOcrCharacter.replace(line) {
    val hex = it.value.codePointAt(0).toString(16).uppercase().padStart(4, '0')
    "[U+$hex]"
}

private suspend fun recordTestReceipt(context: Context, receipt: ParsedScreenshotReceipt, lines: List<String>): String {
    val time = System.currentTimeMillis()
    val cents = CurrencyUtil.toCents(receipt.amount)
    val key = "screenshot:manual:$time:$cents:${receipt.type}"
    val outcome = AutoCapture.record(
        context, receipt.toPayment(key), ScreenshotPaymentParser.captureText(lines), time, listOf(key),
    )
    return "${outcome.status} ${receipt.paymentMethod} ¥${CurrencyUtil.fixed(receipt.amount)}"
}

@Composable
private fun ScreenshotTestDialog(
    result: ScreenshotTestResult,
    onDismiss: () -> Unit,
    onRecord: (ParsedScreenshotReceipt) -> Unit,
) {
    val receipt = result.outcome.receipt
    SmartLedgerDialog(
        title = "截图识别测试",
        onDismissRequest = onDismiss,
        dismissText = if (receipt == null) "关闭" else "取消",
        confirmText = if (receipt == null) null else "立即记入账本",
        onConfirm = { if (receipt != null) onRecord(receipt) },
        scrollable = true,
    ) {
        if (receipt == null) {
            Text("已跳过  ${result.outcome.rejectReason}", color = SmartLedgerColors.fg, fontWeight = FontWeight.Medium)
        } else {
            Text("金额  ¥${CurrencyUtil.fixed(receipt.amount)}", fontWeight = FontWeight.SemiBold, color = SmartLedgerColors.accent)
            Text("类型  ${receipt.typeLabel}", color = SmartLedgerColors.fg)
            Text("支付方式  ${receipt.paymentMethod}", color = SmartLedgerColors.fg)
            Text("商户  ${receipt.recordingMerchant ?: "未识别"}", color = SmartLedgerColors.fg)
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = SmartLedgerColors.border)
        Spacer(Modifier.height(10.dp))
        val diagnostics = receipt == null && result.lines.isNotEmpty()
        Text(
            text = when {
                diagnostics -> "OCR 原文（共 ${result.lines.size} 行，隐藏字符以 [U+XXXX] 显示）"
                result.lines.size > 10 -> "OCR 原文（前 10 行）"
                else -> "OCR 原文"
            },
            color = SmartLedgerColors.fgSecondary, fontSize = 13.sp,
        )
        Text(
            text = if (diagnostics) result.lines.joinToString("\n", transform = ::escapeOcrLine)
                else result.lines.take(10).joinToString("\n").ifBlank { "未识别到文字" },
            color = SmartLedgerColors.fgSecondary, fontSize = 13.sp, lineHeight = 18.sp,
        )
    }
}

@Composable
private fun MenuSettingItem(
    label: String,
    subtitle: String? = null,
    onClick: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = SmartLedgerColors.fg
            )
            if (subtitle != null) {
                Text(
                    subtitle,
                    modifier = Modifier.padding(top = 3.dp),
                    fontSize = 13.sp,
                    color = SmartLedgerColors.fgSecondary
                )
            }
        }
        if (onClick != null) Icon(
            Icons.Outlined.ChevronRight,
            contentDescription = null,
            tint = SmartLedgerColors.fgSecondary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun DividerLine() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        color = SmartLedgerColors.border,
        thickness = 0.5.dp
    )
}

private fun openNotificationListenerSettings(context: Context) {
    com.smartledger.service.ListenerStatus.openListenerSettings(context)
}

package com.smartledger

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.smartledger.ui.home.CosmicPalette
import com.smartledger.ui.home.HomeScreen
import com.smartledger.ui.home.HomeViewModel
import com.smartledger.ui.home.PendingRefundDialog
import com.smartledger.data.db.entity.RefundRecord
import com.smartledger.service.DedupHelper
import com.smartledger.service.ListenerRecovery
import com.smartledger.service.ListenerStatus
import com.smartledger.service.NotificationParser
import com.smartledger.service.RefundReconciler
import com.smartledger.ui.home.SearchScreen
import com.smartledger.ui.components.SmartLedgerDialog
import com.smartledger.ui.navigation.MainTabShellState
import com.smartledger.ui.navigation.Screen
import com.smartledger.ui.navigation.TabHostBox
import com.smartledger.ui.navigation.bottomNavItems
import com.smartledger.ui.navigation.ledgerContentPadding
import com.smartledger.ui.permission.PermissionGuideScreen
import com.smartledger.ui.profile.ProfileScreen
import com.smartledger.ui.record.RecordScreen
import com.smartledger.ui.statistics.ProjectDetailScreen
import com.smartledger.ui.statistics.ProjectEditorScreen
import com.smartledger.ui.statistics.StatisticsScreen
import com.smartledger.ui.theme.CustomPhotoStore
import com.smartledger.ui.theme.HomeSkin
import com.smartledger.ui.theme.SkinManager
import com.smartledger.ui.theme.systemBarPolarity
import com.smartledger.ui.theme.SmartLedgerColors
import com.smartledger.ui.theme.SmartLedgerTheme
import com.smartledger.ui.theme.SystemBarIcons
import com.smartledger.ui.theme.ThemeManager
import com.smartledger.ui.theme.ThemeMode
import com.smartledger.ui.theme.isLedgerDarkTheme
import com.smartledger.util.CsvExporter
import android.widget.Toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    /** 通知点击深链：支持 onNewIntent 热启动 */
    var deepLinkTransactionId by mutableStateOf(-1L)
        private set

    var manualRefundWallet by mutableStateOf<String?>(null)
    var openPendingRefunds by mutableStateOf(false)

    var editTransactionId by mutableStateOf(-1L)
        private set

    fun consumeEditRequest() {
        editTransactionId = -1L
        intent?.removeExtra(EXTRA_EDIT_TRANSACTION_ID)
    }

    /** 每次从「监听已断开」通知进入都加一，保证重复点击也会重新处理 */
    var repairListenerSeq by mutableStateOf(0)
    var openRecordSeq by mutableStateOf(0)
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val transparent = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = transparent, navigationBarStyle = transparent)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        setIntent(intent)
        applyIncomingIntent(intent)

        // 初始化主题模式
        val prefs = getSharedPreferences("smart_ledger", MODE_PRIVATE)
        SkinManager.init(HomeSkin.fromId(prefs.getString(SkinManager.KEY, null)), prefs,
            hasCustomPhoto = CustomPhotoStore.exists(this))
        val savedTheme = prefs.getString("theme_mode", "SYSTEM")
        ThemeManager.init(
            try {
                ThemeMode.valueOf(savedTheme ?: "SYSTEM")
            } catch (_: Exception) {
                ThemeMode.SYSTEM
            }
        )

        // 启动保活 + 若监听已授权但 binder 断开则 requestRebind
        try {
            com.smartledger.service.KeepAliveService.start(this)
            ListenerStatus.requestRebindIfNeeded(this)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        // 注册自动备份（如果已开启）
        val autoBackupEnabled = prefs.getBoolean("auto_backup", true)
        if (autoBackupEnabled) {
            com.smartledger.util.AutoBackupScheduler.schedule(this)
        }

        val firstLaunch = prefs.getBoolean("first_launch", true)
        setContent {
            SmartLedgerTheme(syncSystemBars = false) {
                MainApp(firstLaunch)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyIncomingIntent(intent)
    }

    private fun applyIncomingIntent(intent: Intent?) {
        manualRefundWallet = intent?.getStringExtra(EXTRA_MANUAL_REFUND)?.takeIf { it == "微信" || it == "支付宝" }
        openPendingRefunds = intent?.getBooleanExtra(EXTRA_PENDING_REFUNDS, false) == true
        intent?.removeExtra(EXTRA_MANUAL_REFUND)
        intent?.removeExtra(EXTRA_PENDING_REFUNDS)
        editTransactionId = intent?.getLongExtra(EXTRA_EDIT_TRANSACTION_ID, -1L) ?: -1L
        deepLinkTransactionId = intent?.getLongExtra(EXTRA_OPEN_TRANSACTION_ID, -1L) ?: -1L
        if (intent?.getBooleanExtra(EXTRA_OPEN_RECORD, false) == true) {
            openRecordSeq += 1
            intent.removeExtra(EXTRA_OPEN_RECORD)
        }
        if (intent?.getBooleanExtra(EXTRA_REPAIR_LISTENER, false) == true) {
            repairListenerSeq += 1
            intent.removeExtra(EXTRA_REPAIR_LISTENER)
        }
    }

    fun clearDeepLink() {
        deepLinkTransactionId = -1L
        intent?.removeExtra(EXTRA_OPEN_TRANSACTION_ID)
    }

    companion object {
        const val EXTRA_MANUAL_REFUND = "manualRefundWallet"
        const val EXTRA_PENDING_REFUNDS = "openPendingRefunds"
        const val EXTRA_EDIT_TRANSACTION_ID = "edit_transaction_id"
        const val EXTRA_OPEN_TRANSACTION_ID = "openTransactionId"
        const val EXTRA_REPAIR_LISTENER = "repairListener"
        const val EXTRA_OPEN_RECORD = "openRecord"
    }
}

@Composable
private fun InstantNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
    startDestination: String = Screen.Home.route,
    builder: NavGraphBuilder.() -> Unit
) {
    NavHost(
        navController = navController,
        startDestination = startDestination,
        modifier = modifier,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
        builder = builder
    )
}

@Composable
private fun MainApp(firstLaunch: Boolean) {
    val context = LocalContext.current
    val activity = context as? MainActivity
    val scope = rememberCoroutineScope()
    val rootController = rememberNavController()
    val navController = rememberNavController()
    val activeTab = rememberSaveable {
        mutableStateOf(if ((activity?.openRecordSeq ?: 0) > 0) Screen.Record.route else Screen.Home.route)
    }
    val tabState = remember { MainTabShellState(activeTab.value) { activeTab.value = it } }
    val openTab: (String) -> Unit = { route ->
        tabState.openTab(route, navController.currentDestination?.route) {
            navController.popBackStack(Screen.Home.route, inclusive = false)
        }
    }
    var isFirstLaunch by remember { mutableStateOf(firstLaunch) }

    suspend fun openIntentTab(route: String) {
        // The detail NavHost is first composed during Scaffold measurement. A restored detail
        // may not be available to pop when a cold-start notification effect first runs.
        if (!isFirstLaunch && navController.currentDestination == null) {
            navController.currentBackStackEntryFlow.first()
        }
        openTab(route)
    }

    // 重装恢复：完成引导进入首页后，扫描「下载/SmartLedger」等持久目录
    var showRestoreDialog by remember { mutableStateOf(false) }
    var backupFileToRestore by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(isFirstLaunch) {
        // 等权限引导结束后再提示，避免被挡住
        if (isFirstLaunch) return@LaunchedEffect
        val prefs = context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
        if (prefs.getBoolean("has_shown_restore_prompt", false)) return@LaunchedEffect
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val latest = com.smartledger.util.BackupStorage.findLatest(context)
            val db = com.smartledger.data.db.AppDatabase.getInstance(context)
            val count = db.transactionDao().getCount()
            if (latest != null && count == 0) {
                backupFileToRestore = latest.fileName
                showRestoreDialog = true
            }
        }
        prefs.edit().putBoolean("has_shown_restore_prompt", true).apply()
    }

    // 权限状态（每次 resume 时刷新）
    var showPermissionWarning by remember { mutableStateOf(false) }
    var showUpdateNlsPrompt by remember {
        mutableStateOf(ListenerStatus.shouldPromptAfterUpdate(context))
    }
    var showReconnectFailed by remember { mutableStateOf(false) }
    var permissionWarnedThisSession by remember { mutableStateOf(false) }
    // 触发一次「静默重绑后复查」
    var pendingReconnectCheck by remember { mutableStateOf(false) }

    // 监听生命周期，每次回到前台时检查权限并尝试重绑
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                val enabled = ListenerStatus.isEnabledInSettings(context)
                val connected = ListenerStatus.isConnected(context)
                    // 后台巡检留下的标记：打开软件再弹应用内提示（不发系统通知）
                val pendingPrompt =
                    ListenerStatus.consumePendingInAppPrompt(context)

                if (!enabled) {
                    pendingReconnectCheck = false
                    if (ListenerStatus.hasAccessMismatch(context)) {
                        showReconnectFailed = true
                    } else if (ListenerStatus.shouldPromptAfterUpdate(context)) {
                        // 覆盖安装后系统强制撤销：必须提示重新开启（仅此一次）
                        showUpdateNlsPrompt = true
                    } else if (!isFirstLaunch &&
                        (!permissionWarnedThisSession ||
                            pendingPrompt == ListenerStatus.PROMPT_DISABLED)
                    ) {
                        showPermissionWarning = true
                        permissionWarnedThisSession = true
                    }
                } else {
                    ListenerStatus.clearAfterUpdatePrompt(context)
                    showUpdateNlsPrompt = false
                    if (!connected ||
                        pendingPrompt == ListenerStatus.PROMPT_RECONNECT
                    ) {
                        // 设置仍开着但 binder 断了：静默重绑，仍失败再弹窗
                        ListenerStatus.requestRebind(context, force = true)
                        com.smartledger.service.KeepAliveService.start(context)
                        pendingReconnectCheck = true
                    } else {
                        pendingReconnectCheck = false
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // 从「监听已断开」通知点进来：回到首页、立即重连，仍失败再弹出恢复说明
    val repairListenerSeq = activity?.repairListenerSeq ?: 0
    val openRecordSeq = activity?.openRecordSeq ?: 0
    LaunchedEffect(openRecordSeq) {
        if (openRecordSeq <= 0) return@LaunchedEffect
        openIntentTab(Screen.Record.route)
    }
    LaunchedEffect(repairListenerSeq) {
        if (repairListenerSeq <= 0) return@LaunchedEffect
        openIntentTab(Screen.Home.route)
        com.smartledger.util.NotificationStyle.cancelListenerDown(context)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            ListenerStatus.repairConnection(context, userInitiated = true)
        }
        com.smartledger.service.KeepAliveService.start(context)
        // 红米等系统重绑经常超过 2 秒，最多等 8 秒；中途连上就结束
        val connected = run {
            var ok = false
            repeat(16) {
                if (ListenerStatus.isBinderConnected()) {
                    ok = true
                    return@run true
                }
                delay(500)
            }
            ok
        }
        if (connected) {
            Toast.makeText(context, "支付监听已恢复", Toast.LENGTH_SHORT).show()
        } else {
            showReconnectFailed = true
        }
    }

    // 静默重绑后复查：连上则不打扰；仍断则引导「关掉再开」通知使用权
    LaunchedEffect(pendingReconnectCheck) {
        if (!pendingReconnectCheck) return@LaunchedEffect
        // OEM 重绑可能较慢，多等一会再判定失败
        kotlinx.coroutines.delay(5000)
        if (!ListenerStatus.isEnabledInSettings(context)) {
            showPermissionWarning = true
        } else if (!ListenerRecovery.recheckConnection(
                connected = ListenerStatus::isBinderConnected,
                rebind = { ListenerStatus.requestRebind(context, force = true) }
            )
        ) {
            showReconnectFailed = true
        }
        pendingReconnectCheck = false
    }

    // 通知深链：冷启动 + 热启动（onNewIntent）均可
    activity?.manualRefundWallet?.let { wallet ->
        ManualRefundDialog(wallet, onClose = { activity.manualRefundWallet = null },
            onPending = { activity.manualRefundWallet = null; activity.openPendingRefunds = true })
    }
    if (activity?.openPendingRefunds == true) {
        val home: HomeViewModel = viewModel()
        val pending by home.pendingRefunds.collectAsState()
        if (pending.isNotEmpty()) {
            PendingRefundDialog(pending, home) { activity.openPendingRefunds = false }
        } else {
            LaunchedEffect(Unit) {
                val db = (context.applicationContext as SmartLedgerApp).database
                if (db.refundDao().getPendingOnce().isEmpty()) activity.openPendingRefunds = false
            }
        }
    }
    val editId = activity?.editTransactionId ?: -1L
    LaunchedEffect(editId) {
        if (editId > 0) {
            showPermissionWarning = false
            showReconnectFailed = false
            showUpdateNlsPrompt = false
            openIntentTab(Screen.Home.route)
        }
    }
    val openTransactionId = activity?.deepLinkTransactionId ?: -1L
    LaunchedEffect(openTransactionId) {
        if (openTransactionId > 0) {
            openIntentTab(Screen.Home.route)
            activity?.clearDeepLink()
        }
    }

    // CSV导出状态
    var showExportDialog by remember { mutableStateOf(false) }
    var exportResult by remember { mutableStateOf<Uri?>(null) }

    // First-run onboarding replaces the root. Normal navigation only covers it.
    InstantNavHost(
        navController = rootController,
        startDestination = if (firstLaunch) "permission" else Screen.Home.route
    ) {
        composable("permission") {
            SystemBarIcons(!isLedgerDarkTheme())
            PermissionGuideScreen(
                onBack = { activity?.finish() },
                onComplete = {
                    context.getSharedPreferences("smart_ledger", Context.MODE_PRIVATE)
                        .edit().putBoolean("first_launch", false).apply()
                    isFirstLaunch = false
                    rootController.navigate(Screen.Home.route) {
                        popUpTo("permission") { inclusive = true }
                    }
                }
            )
        }
        composable(Screen.Home.route) {
            MainTabScaffold(
                navController = navController,
                tabState = tabState,
                activeTab = activeTab.value,
                openTab = openTab,
                onExport = {
                    scope.launch {
                        val uri = CsvExporter.export(context)
                        if (uri != null) {
                            exportResult = uri
                            showExportDialog = true
                        }
                    }
                }
            )
        }
    }

    // CSV导出成功弹窗
    if (showExportDialog && exportResult != null) {
        SmartLedgerDialog(
            onDismissRequest = { showExportDialog = false },
            iconTint = SmartLedgerColors.income,
            title = "导出成功",
            text = "记账数据已导出到 Documents/SmartLedger/ 目录",
            confirmText = "打开文件",
            onConfirm = {
                exportResult?.let { uri ->
                    try {
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, "text/csv")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    } catch (e: Exception) {
                        Toast.makeText(context, "无法打开文件", Toast.LENGTH_SHORT).show()
                    }
                }
                showExportDialog = false
            },
            dismissText = "确定",
            onDismiss = { showExportDialog = false }
        )
    }

    // ═══ 覆盖安装后：系统强制撤销通知使用权（无法自动恢复）═══
    if (showUpdateNlsPrompt && !isFirstLaunch) {
        SmartLedgerDialog(
            onDismissRequest = {
                showUpdateNlsPrompt = false
                ListenerStatus.clearAfterUpdatePrompt(context)
            },
            iconTint = SmartLedgerColors.accent,
            title = "更新后需重新开启通知权限",
            text = "这是 Android 系统安全限制：每次安装或更新应用后，都会自动关闭通知使用权，应用无法替你静默打开。\n\n日常使用中若监听断开，应用会自动尝试重连；仅更新后需要你重新开启一次。",
            confirmText = "去开启",
            onConfirm = {
                showUpdateNlsPrompt = false
                ListenerStatus.clearAfterUpdatePrompt(context)
                navController.navigate("permission")
            },
            dismissText = "稍后再说",
            onDismiss = {
                showUpdateNlsPrompt = false
                ListenerStatus.clearAfterUpdatePrompt(context)
            }
        )
    }

    // ═══ 权限未开启（非更新场景）═══
    if (showPermissionWarning && !showUpdateNlsPrompt) {
        SmartLedgerDialog(
            onDismissRequest = { showPermissionWarning = false },
            iconTint = SmartLedgerColors.expense,
            title = "通知使用权未开启",
            text = "开启后才能自动识别支付宝、银行卡等支付通知。\n\n若设置里已开启但仍不记账，请关掉再打开一次「智能记账」的通知使用权。",
            confirmText = "去开启",
            onConfirm = {
                showPermissionWarning = false
                navController.navigate("permission")
            },
            dismissText = "稍后再说",
            onDismiss = { showPermissionWarning = false }
        )
    }

    // ═══ 监听断连且自动恢复失败 ═══
    if (showReconnectFailed && !showPermissionWarning && !showUpdateNlsPrompt) {
        SmartLedgerDialog(
            onDismissRequest = { showReconnectFailed = false },
            iconTint = SmartLedgerColors.expense,
            title = "自动记账已暂停",
            content = { com.smartledger.ui.components.ListenerPausedBody() },
            confirmText = "去恢复",
            onConfirm = {
                showReconnectFailed = false
                ListenerStatus.openListenerSettings(context)
            },
            dismissText = "稍后再说",
            onDismiss = { showReconnectFailed = false }
        )
    }

    // ═══ 重装恢复备份弹窗 ═══
    if (showRestoreDialog && backupFileToRestore != null) {
        val coroutineScope = rememberCoroutineScope()
        var isRestoring by remember { mutableStateOf(false) }
        SmartLedgerDialog(
            onDismissRequest = { showRestoreDialog = false },
            title = "发现历史备份",
            text = "检测到您之前有备份数据「${backupFileToRestore}」。\n\n是否恢复这些数据？恢复后您的历史账单将重新出现。",
            confirmText = if (isRestoring) "恢复中..." else "恢复数据",
            onConfirm = {
                if (!isRestoring) {
                    isRestoring = true
                    coroutineScope.launch {
                        val count = com.smartledger.util.CsvImporter.restore(context, backupFileToRestore!!)
                        isRestoring = false
                        showRestoreDialog = false
                        if (count > 0) {
                            android.widget.Toast.makeText(context, "已恢复 $count 条记录", android.widget.Toast.LENGTH_SHORT).show()
                            // 触发首页刷新
                            isFirstLaunch = false
                        }
                    }
                }
            },
            dismissText = "暂不恢复",
            onDismiss = { showRestoreDialog = false }
        )
    }
}

@Composable
private fun MainTabScaffold(
    navController: NavHostController,
    tabState: MainTabShellState,
    activeTab: String,
    openTab: (String) -> Unit,
    onExport: () -> Unit
) {
    val activity = LocalContext.current as? MainActivity
    val entry by navController.currentBackStackEntryAsState()
    val currentRoute = entry?.destination?.route ?: Screen.Home.route
    val isMainShellVisible = currentRoute == Screen.Home.route
    val onHome = isMainShellVisible && activeTab == Screen.Home.route
    val activeSkin by SkinManager.skin
    val lavenderHome = onHome && activeSkin == HomeSkin.LAVENDER_CASTLE
    val photoHome = onHome && activeSkin == HomeSkin.CUSTOM_PHOTO
    val (lightStatus, lightNav) = systemBarPolarity(onHome, activeSkin, isLedgerDarkTheme())
    SystemBarIcons(lightStatus, lightNav)
    BackHandler(enabled = isMainShellVisible && activeTab != Screen.Home.route) {
        tabState.handleBack()
    }

    Scaffold(
        containerColor = when {
            lavenderHome -> Color(0xFF2B1B54)
            photoHome -> Color(0xFF10131A)
            onHome -> CosmicPalette.SpaceAbyss
            else -> SmartLedgerColors.bg
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (currentRoute != "permission" && currentRoute != "search") {
                val divider = SmartLedgerColors.border
                NavigationBar(
                    modifier = if (photoHome) Modifier.background(Brush.verticalGradient(
                        0f to Color.Transparent, 0.35f to Color(0x520B0D14), 1f to Color(0xA8080A10)
                    )) else if (lavenderHome) Modifier.background(Brush.verticalGradient(
                        0f to Color.Transparent, 0.35f to Color(0x52211245), 1f to Color(0xA6190C36)
                    )) else if (onHome) Modifier.background(Brush.verticalGradient(
                        0f to Color.Transparent, 0.35f to Color(0x4D060E24), 1f to Color(0x94050B1C)
                    )) else Modifier.drawWithCache {
                        val line = 0.5.dp.toPx().coerceAtLeast(1f)
                        onDrawWithContent {
                            drawContent()
                            drawRect(divider, size = size.copy(height = line))
                        }
                    },
                    containerColor = if (onHome) Color.Transparent else SmartLedgerColors.surface,
                    tonalElevation = 0.dp
                ) {
                    bottomNavItems.forEach { screen ->
                        val selected = (isMainShellVisible && activeTab == screen.route) ||
                            (screen == Screen.Statistics && currentRoute.startsWith("project"))
                        NavigationBarItem(
                            icon = {
                                val halo = if (onHome && !photoHome && screen == Screen.Home) Modifier.drawWithCache {
                                    val radius = size.minDimension * 1.12f
                                    val aura = Brush.radialGradient(
                                        listOf(if (lavenderHome) Color(0x75FFE4FA)
                                            else CosmicPalette.SunGold.copy(alpha = 0.32f), Color.Transparent),
                                        radius = radius
                                    )
                                    onDrawBehind { drawCircle(aura, radius) }
                                } else Modifier
                                Icon(screen.icon, contentDescription = screen.title, modifier = halo)
                            },
                            label = {
                                if (onHome) Text(screen.title)
                                else Text(screen.title, style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                            },
                            selected = selected,
                            colors = if (photoHome) NavigationBarItemDefaults.colors(
                                selectedIconColor = Color.White,
                                selectedTextColor = Color.White,
                                unselectedIconColor = Color(0xFFC8CEDB),
                                unselectedTextColor = Color(0xFFC8CEDB),
                                indicatorColor = Color.Transparent
                            ) else if (lavenderHome) NavigationBarItemDefaults.colors(
                                selectedIconColor = Color(0xFFFFFDF8),
                                selectedTextColor = Color(0xFFFFFDF8),
                                unselectedIconColor = Color(0xFFDDD2F7),
                                unselectedTextColor = Color(0xFFDDD2F7),
                                indicatorColor = Color.Transparent
                            ) else if (onHome) NavigationBarItemDefaults.colors(
                                selectedIconColor = CosmicPalette.SunGold,
                                selectedTextColor = CosmicPalette.SunGold,
                                unselectedIconColor = Color(0xFF7D8DB8),
                                unselectedTextColor = Color(0xFF7D8DB8),
                                indicatorColor = Color.Transparent
                            ) else NavigationBarItemDefaults.colors(
                                selectedIconColor = SmartLedgerColors.navSelected,
                                selectedTextColor = SmartLedgerColors.navSelected,
                                unselectedIconColor = SmartLedgerColors.navUnselected,
                                unselectedTextColor = SmartLedgerColors.navUnselected,
                                indicatorColor = SmartLedgerColors.accentDim
                            ),
                            onClick = { openTab(screen.route) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        val bottomBarPadding = innerPadding.calculateBottomPadding()
        Box(Modifier.fillMaxSize()) {
            TabHostBox(
                activeRoute = activeTab.takeIf { isMainShellVisible },
                mountedTabs = tabState.mountedTabs
            ) { route, isActive ->
                when (route) {
                    Screen.Home.route -> SmartLedgerTheme(syncSystemBars = false, home = true) {
                        HomeScreen(
                            isActive = isActive,
                            bottomBarPadding = bottomBarPadding,
                            editTransactionId = activity?.editTransactionId ?: -1L,
                            onEditConsumed = { activity?.consumeEditRequest() },
                            onNavigateToPending = { navController.navigate("pending") },
                            onNavigateToCalendar = { month -> navController.navigate("calendar/$month") },
                            onNavigateToRecord = { tabState.select(Screen.Record.route) },
                            onNavigateToSearch = { navController.navigate("search") },
                            onExport = onExport
                        )
                    }
                    Screen.Record.route -> RecordScreen(
                        isActive = isActive,
                        bottomBarPadding = bottomBarPadding,
                        onSaved = {
                            // A late Room completion must not override a newer navigation request.
                            if (tabState.activeTab == Screen.Record.route) tabState.select(Screen.Home.route)
                        }
                    )
                    Screen.Statistics.route -> StatisticsScreen(
                        isActive = isActive,
                        bottomBarPadding = bottomBarPadding,
                        onCreateProject = { navController.navigate("project/new") },
                        onOpenProject = { id -> navController.navigate("project/$id") }
                    )
                    Screen.Profile.route -> ProfileScreen(
                        isActive = isActive,
                        bottomBarPadding = bottomBarPadding,
                        onNavigateToPending = { navController.navigate("pending") },
                        onNavigateToBillImport = { navController.navigate("bill-import") },
                        onNavigateToCalendar = {
                            navController.navigate("calendar/${com.smartledger.util.DateUtil.getCurrentYearMonth()}")
                        },
                        onNavigateToBudget = { navController.navigate("budget") },
                        onNavigateToCategory = { navController.navigate("category") },
                        onNavigateToSettings = { navController.navigate("settings") },
                        onNavigateToBackup = { navController.navigate("backup") },
                        onExport = { navController.navigate("export") }
                    )
                }
            }

            // A zero-duration NavHost still disposes its outgoing destination. Only detail
            // content participates in this stack, so even Search cannot detach Home's EGL view.
            DetailHost(navController, Modifier.fillMaxSize().ledgerContentPadding(bottomBarPadding))
        }
    }
}

@Composable
private fun DetailHost(navController: NavHostController, modifier: Modifier) {
    InstantNavHost(navController, modifier) {
        composable(Screen.Home.route) { /* The permanent shell is visible through this entry. */ }
        composable("project/new") {
            ProjectEditorScreen(
                projectId = null,
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() },
            )
        }
        composable(
            "project/{projectId}/add",
            arguments = listOf(navArgument("projectId") { type = NavType.LongType }),
        ) { entry ->
            ProjectEditorScreen(
                projectId = entry.arguments?.getLong("projectId") ?: 0L,
                onBack = { navController.popBackStack() },
                onDone = { navController.popBackStack() },
            )
        }
        composable(
            "project/{projectId}",
            arguments = listOf(navArgument("projectId") { type = NavType.LongType }),
        ) { entry ->
            val projectId = entry.arguments?.getLong("projectId") ?: 0L
            ProjectDetailScreen(
                projectId = projectId,
                onBack = { navController.popBackStack() },
                onAdd = { navController.navigate("project/$projectId/add") },
            )
        }
        composable("bill-import") {
            com.smartledger.ui.importing.BillImportScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("calendar/{month}") { entry ->
            com.smartledger.ui.calendar.BillCalendarScreen(
                startMonth = entry.arguments?.getString("month").orEmpty(),
                onBack = { navController.popBackStack() }
            )
        }
        composable("pending") {
            com.smartledger.ui.pending.PendingConfirmScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("budget") {
            com.smartledger.ui.budget.BudgetScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("category") {
            com.smartledger.ui.category.CategoryManageScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("export") {
            com.smartledger.ui.export.ExportScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("backup") {
            com.smartledger.ui.backup.BackupScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("settings") {
            com.smartledger.ui.settings.SettingsScreen(
                onPermissions = { navController.navigate("permission") },
                onBack = { navController.popBackStack() },
                onNavigateToFeedback = { navController.navigate("feedback") },
                onNavigateToPrivacy = { navController.navigate("privacy") }
            )
        }
        composable("feedback") {
            com.smartledger.ui.settings.FeedbackScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("privacy") {
            com.smartledger.ui.settings.PrivacyPolicyScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("search") {
            SearchScreen(
                onBack = { navController.popBackStack() }
            )
        }
        composable("permission") {
            PermissionGuideScreen(
                onBack = { navController.popBackStack() },
                onComplete = { navController.popBackStack(Screen.Home.route, inclusive = false) }
            )
        }
    }
}

@Composable
private fun ManualRefundDialog(wallet: String, onClose: () -> Unit, onPending: () -> Unit) {
    val app = LocalContext.current.applicationContext as SmartLedgerApp
    val scope = rememberCoroutineScope()
    var input by remember(wallet) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    val amount = NotificationParser.parseAmountToken(input)
    AlertDialog(
        onDismissRequest = { if (!saving) onClose() },
        title = { Text("手动记${wallet}退款") },
        text = {
            Column {
                Text("按实际到账金额填写，下一步选择要冲减的原单。")
                OutlinedTextField(input, { input = it }, enabled = !saving, singleLine = true,
                    label = { Text("退款金额（人民币）") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
            }
        },
        confirmButton = {
            TextButton(enabled = amount != null && !saving, onClick = {
                if (amount == null) return@TextButton
                saving = true
                scope.launch {
                    val now = System.currentTimeMillis()
                    val keys = DedupHelper.withChannelHint(listOf("manual_refund:$now"), wallet, DedupHelper.ORIGIN_WALLET)
                    val row = runCatching {
                        RefundReconciler.reconcileIncomingRefund(app.database, RefundRecord(
                            amount = amount, paymentMethod = wallet, channelHint = wallet, refundTime = now,
                            noticeKeys = DedupHelper.appendNoticeKeys(null, keys)
                        ), "退款成功", holdForReview = true)
                    }.getOrNull()
                    saving = false
                    when (row?.status) {
                        "pending" -> onPending()
                        null -> Toast.makeText(app, "保存失败，请重试", Toast.LENGTH_SHORT).show()
                        else -> {
                            Toast.makeText(app, "该退款已处理，请在首页核对", Toast.LENGTH_SHORT).show()
                            onClose()
                        }
                    }
                }
            }) { Text("保存并关联") }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onClose) { Text("取消") } }
    )
}

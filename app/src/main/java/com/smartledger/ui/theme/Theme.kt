package com.smartledger.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// ═══════════════════════════════════════════════════════
// 首页与首页弹窗保持原配色
// ═══════════════════════════════════════════════════════

// 亮色基础色
val Background = Color(0xFFFAFAF8)
val Surface = Color(0xFFFFFFFF)
val SurfaceHover = Color(0xFFF5F5F3)
val Foreground = Color(0xFF1A1A1A)
val ForegroundSecondary = Color(0xFF8B8B8B)
val Border = Color(0xFFE8E8E4)
val BorderSubtle = Color(0xFFF0F0EC)

// 深色基础色
val DarkBackground = Color(0xFF111113)
val DarkSurface = Color(0xFF1A1A1E)
val DarkSurfaceHover = Color(0xFF232328)
val DarkForeground = Color(0xFFE8E8EA)
val DarkForegroundSecondary = Color(0xFF8A8A8E)
val DarkBorder = Color(0xFF2A2A2E)
val DarkBorderSubtle = Color(0xFF222226)

// 强调色
val Accent = Color(0xFF6C63FF)
val AccentDim = Color(0x1F6C63FF)
val DarkAccentDim = Color(0x336C63FF)

// 收支配色
val ExpenseRed = Color(0xFFD94848)
val ExpenseRedDim = Color(0x1AD94848)
val IncomeGreen = Color(0xFF2D9D63)
val IncomeGreenDim = Color(0x1A2D9D63)

// 图表色
val ChartGray1 = Color(0xFF94A3B8)
val ChartGray2 = Color(0xFFA8B8CC)
val ChartGray3 = Color(0xFFBCC8DA)
val ChartGray4 = Color(0xFFCBD5E1)
val ChartGray5 = Color(0xFFDDE4ED)
val ChartGray6 = Color(0xFFE8EDF3)

val DarkChartGray1 = Color(0xFF475569)
val DarkChartGray2 = Color(0xFF526275)
val DarkChartGray3 = Color(0xFF5D6F85)
val DarkChartGray4 = Color(0xFF687C95)
val DarkChartGray5 = Color(0xFF7389A5)
val DarkChartGray6 = Color(0xFF7E96B5)

// 底部导航
val NavUnselected = Color(0xFFB0B0B0)
val NavSelected = Foreground
val DarkNavUnselected = Color(0xFF666668)
val DarkNavSelected = DarkForeground

// ═══════════════════════════════════════════════════════
// 自定义颜色扩展
// ═══════════════════════════════════════════════════════

@Immutable
data class ExtendedColors(
    val expense: Color = ExpenseRed,
    val expenseDim: Color = ExpenseRedDim,
    val income: Color = IncomeGreen,
    val incomeDim: Color = IncomeGreenDim,
    val accent: Color = Accent,
    val accentDim: Color = AccentDim,
    val background: Color = Background,
    val surface: Color = Surface,
    val surfaceHover: Color = SurfaceHover,
    val foreground: Color = Foreground,
    val foregroundSecondary: Color = ForegroundSecondary,
    val border: Color = Border,
    val navUnselected: Color = NavUnselected,
    val navSelected: Color = NavSelected,
    val chartColors: List<Color> = listOf(
        ChartGray1, ChartGray2, ChartGray3, ChartGray4, ChartGray5, ChartGray6
    )
)

private val homeLight = ExtendedColors()
private val homeDark = ExtendedColors(
    accentDim = DarkAccentDim, background = DarkBackground, surface = DarkSurface,
    surfaceHover = DarkSurfaceHover, foreground = DarkForeground, foregroundSecondary = DarkForegroundSecondary,
    border = DarkBorder, navUnselected = DarkNavUnselected, navSelected = DarkNavSelected,
    chartColors = listOf(DarkChartGray1, DarkChartGray2, DarkChartGray3, DarkChartGray4, DarkChartGray5, DarkChartGray6)
)

internal val ledgerLight = homeLight.copy(
    background = Color(0xFFF6F8FC), surfaceHover = Color(0xFFEBF0F9), border = Color(0xFFD9E1EE),
    foreground = Color(0xFF152239), foregroundSecondary = Color(0xFF52617A),
    accent = Color(0xFF39559D), accentDim = Color(0xFFE4ECFF),
    expense = Color(0xFFAF3044), expenseDim = Color(0xFFFFE8EC),
    income = Color(0xFF096C51), incomeDim = Color(0xFFDFF5ED),
    navSelected = Color(0xFF304A87), navUnselected = Color(0xFF596881)
)

internal val ledgerDark = homeDark.copy(
    background = Color(0xFF080F21), surface = Color(0xFF121D33),
    surfaceHover = Color(0xFF1C2A44), border = Color(0xFF2B3B56),
    foreground = Color(0xFFF1F5FF), foregroundSecondary = Color(0xFFAFBED9),
    accent = Color(0xFFF8D68A), accentDim = Color(0xFF36312D),
    expense = Color(0xFFFF9D9A), expenseDim = Color(0xFF402733),
    income = Color(0xFF76DBB4), incomeDim = Color(0xFF113B38),
    navSelected = Color(0xFFF8D68A), navUnselected = Color(0xFF99ADCE)
)

internal val lavenderLight = ExtendedColors(
    background = Color(0xFFFAF8FD), surface = Color(0xFFFFFFFF),
    surfaceHover = Color(0xFFF1ECFA), border = Color(0xFFE2D9F3),
    foreground = Color(0xFF24163B), foregroundSecondary = Color(0xFF665882),
    accent = Color(0xFF7A5AF8), accentDim = Color(0xFFEFEAFF),
    expense = Color(0xFFC83E5B), expenseDim = Color(0xFFFFEAF0),
    income = Color(0xFF1D8362), incomeDim = Color(0xFFE2F6EE),
    navSelected = Color(0xFF6443DE), navUnselected = Color(0xFF7E7299),
    chartColors = listOf(Color(0xFF7053C7), Color(0xFFA05CA7), Color(0xFF507AB7),
        Color(0xFF338473), Color(0xFFC8757A), Color(0xFF967DD9))
)

internal val lavenderDark = ExtendedColors(
    background = Color(0xFF120E1F), surface = Color(0xFF1C1630),
    surfaceHover = Color(0xFF271F42), border = Color(0xFF342A52),
    foreground = Color(0xFFF3EEFF), foregroundSecondary = Color(0xFFB5A8D4),
    accent = Color(0xFFC4A5FF), accentDim = Color(0xFF31264D),
    expense = Color(0xFFFF99B0), expenseDim = Color(0xFF422335),
    income = Color(0xFF7CE0BC), incomeDim = Color(0xFF153D37),
    navSelected = Color(0xFFC4A5FF), navUnselected = Color(0xFF9387B5),
    chartColors = listOf(Color(0xFFC5AAFF), Color(0xFFF7B5EB), Color(0xFF94C5FF),
        Color(0xFF87D7C8), Color(0xFFFFAFA1), Color(0xFFA699E5))
)

val LocalExtendedColors = staticCompositionLocalOf { ledgerLight }

// ═══════════════════════════════════════════════════════
// Material 3 配色方案
// ═══════════════════════════════════════════════════════

private val LightColorScheme = lightColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFEDE9FF),
    onPrimaryContainer = Color(0xFF3D2DB5),
    secondary = ForegroundSecondary,
    onSecondary = Color.White,
    secondaryContainer = SurfaceHover,
    onSecondaryContainer = Foreground,
    tertiary = IncomeGreen,
    onTertiary = Color.White,
    background = Background,
    onBackground = Foreground,
    surface = Surface,
    onSurface = Foreground,
    surfaceVariant = SurfaceHover,
    onSurfaceVariant = ForegroundSecondary,
    outline = Border,
    outlineVariant = BorderSubtle,
)

private val DarkColorScheme = darkColorScheme(
    primary = Accent,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF2D2466),
    onPrimaryContainer = Color(0xFFCBC2FF),
    secondary = DarkForegroundSecondary,
    onSecondary = Color.White,
    secondaryContainer = DarkSurfaceHover,
    onSecondaryContainer = DarkForeground,
    tertiary = IncomeGreen,
    onTertiary = Color.White,
    background = DarkBackground,
    onBackground = DarkForeground,
    surface = DarkSurface,
    onSurface = DarkForeground,
    surfaceVariant = DarkSurfaceHover,
    onSurfaceVariant = DarkForegroundSecondary,
    outline = DarkBorder,
    outlineVariant = DarkBorderSubtle,
)

// ═══════════════════════════════════════════════════════
// 主题模式管理
// ═══════════════════════════════════════════════════════

private fun ExtendedColors.material(base: ColorScheme, ink: Color) = base.copy(
    primary = accent, onPrimary = ink, primaryContainer = accentDim, onPrimaryContainer = accent,
    secondary = foregroundSecondary, onSecondary = ink,
    secondaryContainer = surfaceHover, onSecondaryContainer = foreground,
    tertiary = income, onTertiary = ink, error = expense, onError = ink,
    background = background, onBackground = foreground, surface = surface, onSurface = foreground,
    surfaceVariant = surfaceHover, onSurfaceVariant = foregroundSecondary,
    surfaceContainerLow = surface, surfaceContainer = surface, surfaceContainerHigh = surfaceHover,
    surfaceContainerHighest = surfaceHover, surfaceTint = accent,
    outline = foregroundSecondary, outlineVariant = border
)

internal val ledgerLightScheme = ledgerLight.material(LightColorScheme, Color.White)
internal val ledgerDarkScheme = ledgerDark.material(DarkColorScheme, Color(0xFF211B11))

private val lavenderLightScheme = lavenderLight.material(LightColorScheme, Color.White)
private val lavenderDarkScheme = lavenderDark.material(DarkColorScheme, Color(0xFF24163B))

enum class ThemeMode { SYSTEM, LIGHT, DARK }

object ThemeManager {
    private val _themeMode = mutableStateOf(ThemeMode.SYSTEM)
    val themeMode: State<ThemeMode> = _themeMode

    fun setTheme(mode: ThemeMode) {
        _themeMode.value = mode
    }

    fun init(mode: ThemeMode) {
        _themeMode.value = mode
    }
}

// ═══════════════════════════════════════════════════════
// 主题入口
// ═══════════════════════════════════════════════════════

@Composable
internal fun isLedgerDarkTheme(): Boolean = when (ThemeManager.themeMode.value) {
    ThemeMode.DARK -> true
    ThemeMode.LIGHT -> false
    ThemeMode.SYSTEM -> isSystemInDarkTheme()
}

@Composable
internal fun SystemBarIcons(wantLightStatus: Boolean, wantLightNav: Boolean = wantLightStatus) {
    val view = LocalView.current
    if (view.isInEditMode) return
    val window = (view.context as? Activity)?.window ?: return
    LaunchedEffect(window, view, wantLightStatus, wantLightNav) {
        val controller = WindowCompat.getInsetsController(window, view)
        if (controller.isAppearanceLightStatusBars != wantLightStatus) {
            controller.isAppearanceLightStatusBars = wantLightStatus
        }
        if (controller.isAppearanceLightNavigationBars != wantLightNav) {
            controller.isAppearanceLightNavigationBars = wantLightNav
        }
    }
}

@Composable
fun SmartLedgerTheme(
    /** 半透明确认页等场景勿改状态栏，避免与系统遮罩违和 */
    syncSystemBars: Boolean = true,
    home: Boolean = false,
    content: @Composable () -> Unit
) {
    val isDark = isLedgerDarkTheme()

    val skin = SkinManager.skin.value
    val lavender = skin == HomeSkin.LAVENDER_CASTLE
    val galaxyHome = home && skin == HomeSkin.GALAXY
    val colorScheme = when {
        lavender -> if (isDark && !home) lavenderDarkScheme else lavenderLightScheme
        galaxyHome -> if (isDark) DarkColorScheme else LightColorScheme
        isDark -> ledgerDarkScheme
        else -> ledgerLightScheme
    }
    val extendedColors = when {
        lavender -> if (isDark && !home) lavenderDark else lavenderLight
        galaxyHome -> if (isDark) homeDark else homeLight
        isDark -> ledgerDark
        else -> ledgerLight
    }

    if (syncSystemBars) SystemBarIcons(!isDark)

    CompositionLocalProvider(LocalExtendedColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            content = content
        )
    }
}

// 便捷访问扩展色
object SmartLedgerColors {
    val expense: Color
        @Composable get() = LocalExtendedColors.current.expense
    val expenseDim: Color
        @Composable get() = LocalExtendedColors.current.expenseDim
    val income: Color
        @Composable get() = LocalExtendedColors.current.income
    val incomeDim: Color
        @Composable get() = LocalExtendedColors.current.incomeDim
    val accent: Color
        @Composable get() = LocalExtendedColors.current.accent
    val onAccent: Color
        @Composable get() = MaterialTheme.colorScheme.onPrimary
    val accentDim: Color
        @Composable get() = LocalExtendedColors.current.accentDim
    val bg: Color
        @Composable get() = LocalExtendedColors.current.background
    val surface: Color
        @Composable get() = LocalExtendedColors.current.surface
    val surfaceHover: Color
        @Composable get() = LocalExtendedColors.current.surfaceHover
    val fg: Color
        @Composable get() = LocalExtendedColors.current.foreground
    val fgSecondary: Color
        @Composable get() = LocalExtendedColors.current.foregroundSecondary
    val border: Color
        @Composable get() = LocalExtendedColors.current.border
    val navUnselected: Color
        @Composable get() = LocalExtendedColors.current.navUnselected
    val navSelected: Color
        @Composable get() = LocalExtendedColors.current.navSelected
    val chartColors: List<Color>
        @Composable get() = LocalExtendedColors.current.chartColors
}

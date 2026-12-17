package com.lecturepal.app.feature.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * LecturePal 品牌色板 —— 「学院笔记本」。
 *
 * 此前用的是 Material 默认紫 #6200EE + 青 #03DAC6 —— 即 Android Studio
 * “New Project”模板原样未动的配色，视觉上一眼“生成感 / 模板感”。
 * 改为“学院笔记本”取向：暖纸底 + 深墨蓝主色 + 暖陶土副色 + 鼠尾草绿点缀，
 * 像一本好用的笔记本，而不是一个初创 demo。
 *
 * 2026-12-17 视觉精修（软著说明书截图用）：
 * - 补齐 M3 的 surfaceContainer 色阶。以前全用 surfaceVariant 一种灰，
 *   卡片 / 输入框 / 胶囊挤在同一层级，整屏没有纵深；现在纸面由浅到深分五档，
 *   列表用 surface、输入区用 containerLow、分段控件底用 containerHigh，
 *   层次靠明度差而不是阴影堆出来（大厂 App 基本都不加投影）。
 * - onSurface 从纯黑 #1A1C1E 改为暖近黑 #1C1B18，和暖纸底同色温，避免“黑字发蓝”。
 * - 主色 / 副色 / 点缀色的色相不变（CLAUDE.md 的品牌约定），只微调容器色亮度。
 *
 * 主色 ink 不用纯蓝，略带灰度，避免“科技蓝”廉价感；
 * 副色 terracotta 给列表项 / FAB 一点人味温度；
 * 背景用暖白 #FAF7F2 而非冷白，长时间看更舒服。
 */

// ---- Light ----
private val InkBlue = Color(0xFF2E5C8A)
private val InkBlueContainer = Color(0xFFDCE7F3)
private val Terracotta = Color(0xFFB8704F)
private val TerracottaContainer = Color(0xFFF4E3D8)
private val Sage = Color(0xFF5C7A52)
private val SageContainer = Color(0xFFDFEAD6)

private val PaperBg = Color(0xFFFAF7F2)
private val WarmSurface = Color(0xFFFFFDFA)
private val WarmSurfaceLowest = Color(0xFFFFFFFF)
private val WarmSurfaceLow = Color(0xFFF7F2EA)
private val WarmSurfaceContainer = Color(0xFFF1EBE2)
private val WarmSurfaceHigh = Color(0xFFEAE3D8)
private val WarmSurfaceHighest = Color(0xFFE3DBD0)
private val WarmOnSurface = Color(0xFF1C1B18)
private val WarmOnSurfaceVariant = Color(0xFF57514A)
private val WarmOutline = Color(0xFF8C857C)
private val WarmOutlineVariant = Color(0xFFE2DAD0)

// ---- Dark（深色不是简单反相：主色提亮、容器色加深，保持暖调不偏冷） ----
private val InkBlueDark = Color(0xFF9EC5F2)
private val InkBlueContainerDark = Color(0xFF1A4470)
private val TerracottaDark = Color(0xFFD8A584)
private val TerracottaContainerDark = Color(0xFF5A3B2A)
private val SageDark = Color(0xFFA4C298)
private val SageContainerDark = Color(0xFF3A4A33)

private val DarkBg = Color(0xFF141517)
private val DarkSurface = Color(0xFF1B1D1F)
private val DarkSurfaceLowest = Color(0xFF0F1011)
private val DarkSurfaceLow = Color(0xFF1F2124)
private val DarkSurfaceContainer = Color(0xFF24262A)
private val DarkSurfaceHigh = Color(0xFF2B2E32)
private val DarkSurfaceHighest = Color(0xFF33363A)
private val DarkOnSurface = Color(0xFFE8E4DD)
private val DarkOnSurfaceVariant = Color(0xFFC9C2B8)
private val DarkOutline = Color(0xFF8E8A82)
private val DarkOutlineVariant = Color(0xFF3C3F43)

private val DarkColorScheme = darkColorScheme(
    primary = InkBlueDark,
    onPrimary = Color(0xFF0A2540),
    primaryContainer = InkBlueContainerDark,
    onPrimaryContainer = Color(0xFFDCE7F3),
    secondary = TerracottaDark,
    onSecondary = Color(0xFF3A2418),
    secondaryContainer = TerracottaContainerDark,
    onSecondaryContainer = Color(0xFFF4E3D8),
    tertiary = SageDark,
    onTertiary = Color(0xFF1A2A14),
    tertiaryContainer = SageContainerDark,
    onTertiaryContainer = Color(0xFFDFEAD6),
    background = DarkBg,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceHigh,
    onSurfaceVariant = DarkOnSurfaceVariant,
    surfaceTint = InkBlueDark,
    surfaceDim = DarkBg,
    surfaceBright = DarkSurfaceHigh,
    surfaceContainerLowest = DarkSurfaceLowest,
    surfaceContainerLow = DarkSurfaceLow,
    surfaceContainer = DarkSurfaceContainer,
    surfaceContainerHigh = DarkSurfaceHigh,
    surfaceContainerHighest = DarkSurfaceHighest,
    inverseSurface = Color(0xFFE8E4DD),
    inverseOnSurface = Color(0xFF2B2E31),
    inversePrimary = InkBlue,
    outline = DarkOutline,
    outlineVariant = DarkOutlineVariant,
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    scrim = Color(0xFF000000),
)

private val LightColorScheme = lightColorScheme(
    primary = InkBlue,
    onPrimary = Color.White,
    primaryContainer = InkBlueContainer,
    onPrimaryContainer = Color(0xFF0E2A45),
    secondary = Terracotta,
    onSecondary = Color.White,
    secondaryContainer = TerracottaContainer,
    onSecondaryContainer = Color(0xFF3A2418),
    tertiary = Sage,
    onTertiary = Color.White,
    tertiaryContainer = SageContainer,
    onTertiaryContainer = Color(0xFF1A2A14),
    background = PaperBg,
    onBackground = WarmOnSurface,
    surface = WarmSurface,
    onSurface = WarmOnSurface,
    surfaceVariant = WarmSurfaceHigh,
    onSurfaceVariant = WarmOnSurfaceVariant,
    surfaceTint = InkBlue,
    surfaceDim = WarmSurfaceHigh,
    surfaceBright = WarmSurfaceLowest,
    surfaceContainerLowest = WarmSurfaceLowest,
    surfaceContainerLow = WarmSurfaceLow,
    surfaceContainer = WarmSurfaceContainer,
    surfaceContainerHigh = WarmSurfaceHigh,
    surfaceContainerHighest = WarmSurfaceHighest,
    inverseSurface = Color(0xFF2F2E2B),
    inverseOnSurface = Color(0xFFF4F0E9),
    inversePrimary = InkBlueDark,
    outline = WarmOutline,
    outlineVariant = WarmOutlineVariant,
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    scrim = Color(0xFF000000),
)

/**
 * 字体微调：系统默认字体族（不引入额外字体资产，避免增包体），
 * 但把标题加重、正文行高放宽、label 加字间距——这一点点调整就能把
 * “模板感”拉低，读起来更像有人排过版。
 *
 * 2026-12-17：补齐 display / headline / titleSmall / bodySmall / labelMedium，
 * 让页面能用“大标题 → 分区小标题 → 正文 → 辅助说明”四级落差建立层级。
 * 大字号统一收紧字距（-0.5sp 左右），小字号统一放宽（+0.4~0.8sp），
 * 这是编辑部排版的常规做法，也是大厂 App 和模板 App 最明显的观感差。
 */
private val AppTypography = Typography(
    displaySmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 34.sp,
        lineHeight = 42.sp,
        letterSpacing = (-0.6).sp,
    ),
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 30.sp,
        lineHeight = 38.sp,
        letterSpacing = (-0.5).sp,
    ),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 29.sp,
        letterSpacing = (-0.3).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 26.sp,
        letterSpacing = 0.2.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.2.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.3.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.3.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp,
        letterSpacing = 0.7.sp,
    ),
)

/**
 * 形状：整体比 M3 默认更大一档。
 * 卡片 20dp、输入框 14dp、胶囊 50%、对话框 28dp——
 * 大圆角 + 细描边是 2026 年主流 App（Notion / Linear / Things）的通用观感。
 */
private val AppShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(10.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(14.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

@Composable
fun LecturePalTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // 默认关闭 Material You 动态取色：壁纸色不可控，会盖掉这套设计好的品牌色，
    // 也容易和主色撞色。保留参数，将来若做“跟随壁纸”开关可再打开。
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            // statusBarColor 在 API 35 已废弃，改用 WindowCompat 设置状态栏背景色。
            // 旧调用 window.statusBarColor = ... 在 targetSdk 35 下会产生废弃警告。
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        shapes = AppShapes,
        content = content
    )
}

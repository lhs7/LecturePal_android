package com.lecturepal.app.feature.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/**
 * LecturePal 品牌色板
 *
 * 此前用的是 Material 默认紫 #6200EE + 青 #03DAC6 —— 即 Android Studio
 * “New Project”模板原样未动的配色，视觉上一眼“生成感 / 模板感”。
 * 改为“学院笔记本”取向：暖纸底 + 深墨蓝主色 + 暖陶土副色 + 鼠尾草绿点缀，
 * 像一本好用的笔记本，而不是一个初创 demo。
 *
 * 主色 ink 不用纯蓝，略带灰度，避免“科技蓝”廉价感；
 * 副色 terracotta 给列表项 / FAB 一点人味温度；
 * 背景用暖白 #FAF7F2 而非冷白，长时间看更舒服。
 */

// ---- Light ----
private val InkBlue = Color(0xFF2E5C8A)
private val InkBlueContainer = Color(0xFFD6E4F5)
private val Terracotta = Color(0xFFB8704F)
private val TerracottaContainer = Color(0xFFF4E4DA)
private val Sage = Color(0xFF5C7A52)
private val SageContainer = Color(0xFFDCE8D2)
private val PaperBg = Color(0xFFFAF7F2)
private val WarmSurface = Color(0xFFFFFDFA)
private val WarmSurfaceVariant = Color(0xFFEDE7DE)
private val WarmOutline = Color(0xFF9A938A)

// ---- Dark（深色不是简单反相：主色提亮、容器色加深，保持暖调不偏冷） ----
private val InkBlueDark = Color(0xFF9EC5F2)
private val InkBlueContainerDark = Color(0xFF1A4470)
private val TerracottaDark = Color(0xFFD8A584)
private val TerracottaContainerDark = Color(0xFF5A3B2A)
private val SageDark = Color(0xFFA4C298)
private val SageContainerDark = Color(0xFF3A4A33)
private val DarkBg = Color(0xFF16181A)
private val DarkSurface = Color(0xFF1E2124)
private val DarkSurfaceVariant = Color(0xFF43474C)
private val DarkOutline = Color(0xFF8E8A82)

private val DarkColorScheme = darkColorScheme(
    primary = InkBlueDark,
    onPrimary = Color(0xFF0A2540),
    primaryContainer = InkBlueContainerDark,
    onPrimaryContainer = Color(0xFFD6E4F5),
    secondary = TerracottaDark,
    onSecondary = Color(0xFF3A2418),
    secondaryContainer = TerracottaContainerDark,
    onSecondaryContainer = Color(0xFFF4E4DA),
    tertiary = SageDark,
    onTertiary = Color(0xFF1A2A14),
    tertiaryContainer = SageContainerDark,
    onTertiaryContainer = Color(0xFFDCE8D2),
    background = DarkBg,
    onBackground = Color(0xFFE4E2DC),
    surface = DarkSurface,
    onSurface = Color(0xFFE4E2DC),
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = Color(0xFFCFC6BA),
    outline = DarkOutline,
    outlineVariant = Color(0xFF43474C),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
)

private val LightColorScheme = lightColorScheme(
    primary = InkBlue,
    onPrimary = Color.White,
    primaryContainer = InkBlueContainer,
    onPrimaryContainer = Color(0xFF102A45),
    secondary = Terracotta,
    onSecondary = Color.White,
    secondaryContainer = TerracottaContainer,
    onSecondaryContainer = Color(0xFF3A2418),
    tertiary = Sage,
    onTertiary = Color.White,
    tertiaryContainer = SageContainer,
    onTertiaryContainer = Color(0xFF1A2A14),
    background = PaperBg,
    onBackground = Color(0xFF1A1C1E),
    surface = WarmSurface,
    onSurface = Color(0xFF1A1C1E),
    surfaceVariant = WarmSurfaceVariant,
    onSurfaceVariant = Color(0xFF4B4640),
    outline = WarmOutline,
    outlineVariant = Color(0xFFE0D8CD),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
)

/**
 * 字体微调：系统默认字体族（不引入额外字体资产，避免增包体），
 * 但把标题加重、正文行高放宽、label 加字间距——这一点点调整就能把
 * “模板感”拉低，读起来更像有人排过版。
 */
private val AppTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.25).sp,
    ),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.1.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.25.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.2.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.4.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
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
            }
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = AppTypography,
        content = content
    )
}

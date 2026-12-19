package com.lecturepal.app.feature.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lecturepal.app.feature.ui.agent.AgentHubScreen
import com.lecturepal.app.feature.ui.home.HomeScreen
import com.lecturepal.app.feature.ui.playback.PlaybackScreen
import com.lecturepal.app.feature.ui.playback.VideoPlayerScreen
import com.lecturepal.app.feature.ui.record.RecordScreen
import com.lecturepal.app.feature.ui.search.SearchScreen
import com.lecturepal.app.feature.ui.settings.SettingsScreen
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 底部导航的三个一级页面。录制不是一级页（它挂在首页 FAB 上），
 * 播放 / 单讲座问答 / 搜索页都是二级页。
 *
 * 选中态用实心图标、未选中用线框图标 —— iOS 与主流 Android App 的通行做法，
 * 比「同一枚图标换个颜色」更容易一眼看出当前位置（用户 2026-12-19 要求
 * 「换掉搜索、做成美观的导航栏」）。
 */
private data class BottomTab(
    val route: String,
    val label: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector
)

private val BOTTOM_TABS = listOf(
    BottomTab("home", "讲座", Icons.Outlined.MenuBook, Icons.AutoMirrored.Filled.MenuBook),
    BottomTab("agent", "问答", Icons.Outlined.AutoAwesome, Icons.Filled.AutoAwesome),
    BottomTab("settings", "设置", Icons.Outlined.Settings, Icons.Filled.Settings)
)

@Composable
fun AppNavigation(
    requestPermissions: (callback: (Boolean) -> Unit) -> Unit,
    onVolumeKeyPressed: () -> Unit = {}
) {
    val navController = rememberNavController()

    // 页面转场：柔和 fade + 短横移，贴合「学院笔记本」的纸感，不做夸张缩放。
    // 进入（前进）：新页从右侧轻推入 + 淡入；离开：淡出即可（不必横移，避免两页都动显得晃）。
    // 返回（pop）：新页从左侧轻推入 + 淡入；退出页向右滑出 + 淡出。
    // 时长压在 220~260ms，短到不拖沓、长到能感知方向。2.7.7 即支持这四个参数，
    // 无需升级 navigation-compose（预测性返回的默认 crossfade 要 2.8.0+，但自定义转场现在就能用）。
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    // 底部导航只在三个一级页显示。录制 / 播放 / 问答 / 图片查看器都是二级页，
    // 全屏更沉浸，也让录制页的停止控件不被一条导航栏顶着。
    val showBottomBar = BOTTOM_TABS.any { currentRoute == it.route }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            if (showBottomBar) {
                LectureBottomBar(
                    currentRoute = currentRoute,
                    onSelect = { tab ->
                        navController.navigate(tab.route) {
                            // 与一级页互相切换时保留各自的滚动位置与搜索词，
                            // 同时把栈压回首页，避免来回点把返回栈堆成十层。
                            popUpTo(navController.graph.startDestinationId) { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            modifier = Modifier.padding(innerPadding),
            navController = navController,
            startDestination = "home",
            enterTransition = {
                fadeIn(tween(260)) + slideInHorizontally(tween(260)) { it / 6 }
            },
            exitTransition = {
                fadeOut(tween(200))
            },
            popEnterTransition = {
                fadeIn(tween(260)) + slideInHorizontally(tween(260)) { -it / 6 }
            },
            popExitTransition = {
                fadeOut(tween(200)) + slideOutHorizontally(tween(220)) { it / 6 }
            }
        ) {
            composable("agent") {
            AgentHubScreen(
                onOpenLecture = { lectureId ->
                    navController.navigate("ai_analysis/$lectureId")
                }
            )
        }
        composable("home") {
                HomeScreen(
                    onStartRecording = {
                        navController.navigate("record")
                    },
                    onViewLecture = { lectureId ->
                        navController.navigate("playback/$lectureId")
                    },
                    onOpenSettings = {
                        navController.navigate("settings")
                    },
                    onOpenAiAnalysis = { lectureId ->
                        navController.navigate("ai_analysis/$lectureId")
                    },
                    onOpenSearch = { query ->
                        val encoded = URLEncoder.encode(query, "UTF-8")
                        navController.navigate("search?q=$encoded")
                    }
                )
            }
            composable("record") {
                RecordScreen(
                    onBack = {
                        navController.popBackStack()
                    },
                    onRecordingComplete = {
                        navController.popBackStack()
                    },
                    requestPermissions = requestPermissions,
                    onVolumeKeyPressed = onVolumeKeyPressed
                )
            }
            composable(
                "playback/{lectureId}?subtitleId={subtitleId}",
                arguments = listOf(
                    navArgument("lectureId") { type = NavType.StringType },
                    navArgument("subtitleId") { type = NavType.StringType; defaultValue = "" }
                )
            ) { backStackEntry ->
                val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
                val subtitleId = backStackEntry.arguments?.getString("subtitleId")
                    ?.takeIf { it.isNotEmpty() }
                PlaybackScreen(
                    lectureId = lectureId,
                    initialSubtitleId = subtitleId,
                    onBack = {
                        navController.popBackStack()
                    },
                    onPlayVideo = { lid, videoPath, subtitlePath, startTimeMs ->
                        val encodedVideo = URLEncoder.encode(videoPath, "UTF-8")
                        val encodedSub = if (subtitlePath != null) URLEncoder.encode(subtitlePath, "UTF-8") else ""
                        navController.navigate("video_player/$lid?path=$encodedVideo&sub=$encodedSub&t=$startTimeMs")
                    },
                    onOpenImage = { index ->
                        navController.navigate("image_viewer/$lectureId?index=$index")
                    }
                )
            }
            composable(
                "image_viewer/{lectureId}?index={index}",
                arguments = listOf(
                    navArgument("lectureId") { type = NavType.StringType },
                    navArgument("index") { type = NavType.IntType; defaultValue = 0 }
                )
            ) { backStackEntry ->
                val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
                com.lecturepal.app.feature.ui.playback.ImageViewerScreen(
                    lectureId = lectureId,
                    initialIndex = backStackEntry.arguments?.getInt("index") ?: 0,
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                "video_player/{lectureId}?path={videoPath}&sub={subtitlePath}&t={startMs}",
                arguments = listOf(
                    navArgument("lectureId") { type = NavType.StringType },
                    navArgument("videoPath") { type = NavType.StringType; defaultValue = "" },
                    navArgument("subtitlePath") { type = NavType.StringType; defaultValue = "" },
                    navArgument("startMs") { type = NavType.LongType; defaultValue = 0L }
                )
            ) { backStackEntry ->
                val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
                val videoPath = URLDecoder.decode(
                    backStackEntry.arguments?.getString("videoPath") ?: "", "UTF-8"
                )
                val subtitlePath = URLDecoder.decode(
                    backStackEntry.arguments?.getString("subtitlePath") ?: "", "UTF-8"
                ).takeIf { it.isNotEmpty() }
                VideoPlayerScreen(
                    lectureId = lectureId,
                    videoPath = videoPath,
                    subtitlePath = subtitlePath,
                    startTimeMs = backStackEntry.arguments?.getLong("startMs") ?: 0L,
                    onBack = {
                        navController.popBackStack()
                    }
                )
            }
            composable(
                "search?q={query}",
                arguments = listOf(
                    navArgument("query") { type = NavType.StringType; defaultValue = "" }
                )
            ) { backStackEntry ->
                val query = URLDecoder.decode(
                    backStackEntry.arguments?.getString("query") ?: "", "UTF-8"
                )
                SearchScreen(
                    initialQuery = query,
                    onBack = { navController.popBackStack() },
                    onOpenLecture = { lectureId, subtitleId ->
                        val suffix = subtitleId?.let { "?subtitleId=${URLEncoder.encode(it, "UTF-8")}" } ?: ""
                        navController.navigate("playback/$lectureId$suffix")
                    }
                )
            }
            composable("settings") {
                SettingsScreen(
                    onBack = {
                        navController.popBackStack()
                    }
                )
            }
            composable(
                "ai_analysis/{lectureId}",
                arguments = listOf(navArgument("lectureId") { type = androidx.navigation.NavType.StringType })
            ) { backStackEntry ->
                val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
                com.lecturepal.app.feature.ui.analysis.AiAnalysisScreen(
                    lectureId = lectureId,
                    onBack = {
                        navController.popBackStack()
                    },
                    onOpenVideo = { videoPath, subtitlePath, startMs ->
                        // 与播放页字幕跳转走同一条路由：回答里的 [12:34] 点一下就能回放那一秒。
                        val encodedVideo = URLEncoder.encode(videoPath, "UTF-8")
                        val encodedSub = if (subtitlePath != null) URLEncoder.encode(subtitlePath, "UTF-8") else ""
                        navController.navigate("video_player/$lectureId?path=$encodedVideo&sub=$encodedSub&t=$startMs")
                    }
                )
            }
        }
    }
}
/**
 * 底部导航栏（2026-12-19 加，用户要求「像微信那样」，后又嫌 M3 默认版太高、太丑）。
 *
 * 设计要点（照着主流导航栏的通行规则做的）：
 * - **3 个一级入口**：讲座 / 问答 / 设置。录制是主操作，继续挂在首页 FAB 上。
 * - **高度 64dp**（M3 默认 80dp 偏高；Android 规范下限 56dp，触控区仍 ≥48dp）。
 * - **选中态两重信号**：实心图标 + 主色 + 图标背后的 52×28 圆角指示块。
 *   只换颜色在低对比的暖纸底上不够显眼，加一块淡色底托住图标即可。
 * - **未选中用线框图标**：iOS / 主流 Android App 的通行做法，一眼区分层级。
 * - **一条 1px 顶边 + 半透明底**：交代边界，但不做成一块压暗页面的实心板。
 * - 文字 12sp、图标 24dp：再小在小屏上就难读了。
 */
@Composable
private fun LectureBottomBar(
    currentRoute: String?,
    onSelect: (BottomTab) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
            .navigationBarsPadding()
    ) {
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
        ) {
            BOTTOM_TABS.forEach { tab ->
                val selected = currentRoute == tab.route
                val tint = if (selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable(enabled = !selected) { onSelect(tab) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Box(
                        modifier = Modifier
                            .width(52.dp)
                            .height(28.dp)
                            .background(
                                if (selected) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                } else {
                                    androidx.compose.ui.graphics.Color.Transparent
                                },
                                RoundedCornerShape(14.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            if (selected) tab.selectedIcon else tab.icon,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        color = tint
                    )
                }
            }
        }
    }
}

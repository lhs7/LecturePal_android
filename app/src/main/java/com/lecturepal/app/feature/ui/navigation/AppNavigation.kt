package com.lecturepal.app.feature.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lecturepal.app.feature.ui.home.HomeScreen
import com.lecturepal.app.feature.ui.playback.PlaybackScreen
import com.lecturepal.app.feature.ui.playback.VideoPlayerScreen
import com.lecturepal.app.feature.ui.record.RecordScreen
import com.lecturepal.app.feature.ui.search.SearchScreen
import com.lecturepal.app.feature.ui.settings.SettingsScreen
import java.net.URLDecoder
import java.net.URLEncoder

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
    NavHost(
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
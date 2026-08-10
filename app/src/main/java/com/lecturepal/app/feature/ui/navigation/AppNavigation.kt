package com.lecturepal.app.feature.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lecturepal.app.feature.ui.home.HomeScreen
import com.lecturepal.app.feature.ui.playback.LectureReplayScreen
import com.lecturepal.app.feature.ui.playback.PlaybackScreen
import com.lecturepal.app.feature.ui.record.RecordScreen
import com.lecturepal.app.feature.ui.settings.SettingsScreen

@Composable
fun AppNavigation(
    requestPermissions: (callback: (Boolean) -> Unit) -> Unit,
    onVolumeKeyPressed: () -> Unit = {}
) {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = "home"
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
            "playback/{lectureId}",
            arguments = listOf(navArgument("lectureId") { type = androidx.navigation.NavType.StringType })
        ) { backStackEntry ->
            val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
            PlaybackScreen(
                lectureId = lectureId,
                onBack = {
                    navController.popBackStack()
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
        composable("lecture_replay") {
            LectureReplayScreen()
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
                }
            )
        }
    }
}
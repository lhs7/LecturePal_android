package com.lecturepal.ui

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.lecturepal.ui.pages.HomePage
import com.lecturepal.ui.pages.LectureDetailPage
import com.lecturepal.ui.pages.ProcessingPage
import com.lecturepal.ui.pages.RecordingPage

/**
 * 应用导航图
 * 路由定义：
 * - home: 首页
 * - record: 录制页
 * - processing/{lectureId}: 处理页
 * - detail/{lectureId}: 详情页
 */
@Composable
fun AppNavigation() {
    val navController = rememberNavController()

    NavHost(
        navController = navController,
        startDestination = "home"
    ) {
        composable("home") {
            HomePage(
                onStartRecording = {
                    navController.navigate("record")
                },
                onViewLecture = { lectureId ->
                    navController.navigate("detail/$lectureId")
                },
                onOpenSettings = {
                    // Phase 2: 实现设置页面
                }
            )
        }

        composable("record") {
            RecordingPage(
                onBack = {
                    navController.popBackStack()
                },
                onRecordingComplete = { lectureId ->
                    navController.navigate("processing/$lectureId") {
                        popUpTo("home")
                    }
                }
            )
        }

        composable(
            route = "processing/{lectureId}",
            arguments = listOf(navArgument("lectureId") { type = NavType.StringType })
        ) { backStackEntry ->
            val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
            ProcessingPage(
                lectureId = lectureId,
                onComplete = { id ->
                    navController.navigate("detail/$id") {
                        popUpTo("home")
                    }
                },
                onBack = {
                    navController.popBackStack()
                }
            )
        }

        composable(
            route = "detail/{lectureId}",
            arguments = listOf(navArgument("lectureId") { type = NavType.StringType })
        ) { backStackEntry ->
            val lectureId = backStackEntry.arguments?.getString("lectureId") ?: return@composable
            LectureDetailPage(
                lectureId = lectureId,
                onBack = {
                    navController.popBackStack()
                }
            )
        }
    }
}
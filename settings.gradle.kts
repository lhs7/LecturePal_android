pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}
plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
        // Sherpa-ONNX 官方 Android AAR 通过 Jitpack 发布
        // (com.github.k2-fsa.sherpa-onnx:sherpa-onnx)。
        // 仅此一项走 Jitpack，其余依赖仍从 google()/mavenCentral() 解析。
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.k2-fsa.sherpa-onnx")
            }
        }
    }
}

rootProject.name = "LecturePal"
include(":app")
// Baseline Profile 录制模块（com.android.test）：用 macrobenchmark 规则跑一遍
// 冷启动 → 首页 → 播放页，产出 baseline-prof.txt 打进 release 包。
include(":baselineprofile")

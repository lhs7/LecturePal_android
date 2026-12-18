plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.androidx.baselineprofile)
}

/**
 * Baseline Profile 录制模块。
 *
 * 这个模块不产出任何业务代码，只负责在真机 / 模拟器上跑一遍 [BaselineProfileGenerator]，
 * 把冷启动热路径的 AOT 编译结果写成 `app/src/main/baselineProfiles/` 下的 profile，
 * 随 release 包一起下发，由 profileinstaller 在首次启动后交给 ART 编译。
 *
 * ⚠️ 生成条件：`./gradlew :app:generateBaselineProfile` 需要**未 debuggable** 的包 +
 * 满足以下任一条件的设备：已 root，或系统为 API 33+。
 * 本机真机是 vivo V2057A（API 29，未 root），且 SDK 里没有 system-images / AVD，
 * 所以现阶段只有脚手架，profile 尚未生成 —— 详见 OPTIMIZATION_TODO.md #53 第 1 项。
 */
android {
    namespace = "com.lecturepal.app.baselineprofile"

    // 必须与 :app 完全一致，否则被测包与本模块的编译产物对不上
    compileSdk = 37
    compileSdkMinor = 1

    defaultConfig {
        minSdk = 29
        targetSdk = 36
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // 与被测 app 同编译、同安装（applicationId 取 :app 的）
    targetProjectPath = ":app"
    // macrobenchmark 自己就是 instrumentation 的目标进程
    experimentalProperties["android.experimental.self-instrumenting"] = true

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }
}

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.androidx.espresso.core)
    implementation(libs.androidx.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
}

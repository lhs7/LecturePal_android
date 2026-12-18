// Top-level build file where you can add configuration options common to all sub-projects/modules.



plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.dagger.hilt) apply false
    // 🔴 com.android.test 必须在根声明 apply false：否则子模块里带版本 apply 会报
    // 「plugin is already on the classpath with an unknown version」（AGP 是作为
    // com.android.application 的传递依赖上来的，Gradle 认不出它的版本）。
    alias(libs.plugins.android.test) apply false
    // baselineprofile 插件同时被 :app 与 :baselineprofile 应用，同理在根统一声明
    alias(libs.plugins.androidx.baselineprofile) apply false
}
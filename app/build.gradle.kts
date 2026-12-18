plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.dagger.hilt)
    alias(libs.plugins.androidx.baselineprofile)
}

android {
    namespace = "com.lecturepal"

    // compileSdk 37（Android 17）+ targetSdk 36：AGP 9.5.3 支持的最高 API 是 37，
    // 而 Compose 1.13 / material3 1.5 / navigation 2.10 / core-ktx 1.20 的
    // aar-metadata 都写着 minCompileSdk=37 + minAgp=9.1.0，所以 37 是升依赖的总闸门。
    // targetSdk 36 是 Play 自 2026-08-31 起的硬要求。
    // ⚠️ 本机真机是 Android 10（API 29），targetSdk 36 的行为变更（edge-to-edge 强制、
    // 预测式返回、大屏方向）**验不了**，只能靠代码审查：MainActivity 已 enableEdgeToEdge()、
    // 主题里没有 windowOptOutEdgeToEdgeEnforcement、manifest 未锁 screenOrientation。
    compileSdk = 37
    // 🔴 必须是 37.1 而不是 37.0：`androidx.compose.ui:ui-android:1.13.1` 的
    // aar-metadata 里写着 minCompileSdk=37 **且 minCompileMinorSdk=1**，
    // 只升主版本会在 assembleDebug 的依赖校验阶段报
    // 「requires ... 37.1 or later, :app is currently compiled against android-37.0」。
    // 注意 compileDebugKotlin 是能过的 —— 这条校验只在打包时跑，别被「编译绿」骗了。
    compileSdkMinor = 1

    // 项目没有任何 native 编译步骤（无 jniLibs / CMakeLists / externalNativeBuild），
    // 所有 .so 均来自 AAR（opencv / sherpa-onnx / camera image_processing），
    // 因此不需要指定 ndkVersion——它既不影响构建也不影响上游预编译库。
    //
    // ⚠️ APK 体积：debug APK 曾达 ~550MB，其中 .so 覆盖 7 个 ABI。x86 / x86_64
    // 只有模拟器用得到，真机全是 ARM，却在包里占了约 180MB。2026-12-17 实测
    // AGP 8.7.3 上 `ndk { abiFilters }` 依然有效（旧注释断言「已被 AGP 移除」是错的），
    // 因此这里只保留真机 ABI。注意：
    //   - 若要在 x86_64 模拟器上跑 connectedAndroidTest，需临时加回 "x86_64"；
    //   - 发布仍推荐 `bundleRelease`（AAB），bundletool 会按设备 ABI 下发，
    //     实机安装体积约 40MB——含 OpenCV/Sherpa 的 App 的标准做法。

    defaultConfig {
        applicationId = "com.lecturepal.app"
        minSdk = 29
        // Play 自 2026-08-31 起不接受 targetSdk < 36 的更新
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                // 不用优化变体：OpenCV / Sherpa-ONNX 通过 JNI 反射调用，
                // 激进内联与重排类容易误伤。AGP 9 起 `proguard-android.txt`
                // 被直接拒绝（它内建 -dontoptimize），官方迁移路径是改用
                // `-optimize.txt` + 在 proguard-rules.pro 顶部显式 `-dontoptimize`，
                // 语义等价，见该文件注释
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    // Room 的 MigrationTestHelper 从 test assets 里按
    // <包名路径>/<version>.json 读取 schema。ksp 的 room.schemaLocation 生成到
    // app/schemas，这里把同一份目录挂进 androidTest 的 assets。
    sourceSets {
        getByName("androidTest").assets.srcDirs("$projectDir/schemas")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlin {
        jvmToolchain(17)
    }

    buildFeatures {
        compose = true
        buildConfig = true
        // 纯 Compose 项目，无 res/layout 目录，不需要 viewBinding
    }

    testOptions {
        unitTests {
            // 🔴 JVM 单测里 android.util.Log / Uri 等 framework 方法默认未 mock 会直接抛
            // "not mocked"，导致任何带 Log 的 catch 分支都没法测（LectureManageUseCase.
            // deleteSession 的 catch 里就有 Log.e）。isReturnDefaultValues 让未 mock 的
            // framework 方法返回默认值（Log.e 返回 0）而非抛异常。标准做法。
            isReturnDefaultValues = true
        }
    }

    // Kotlin 2.x 起 Compose 编译器版本由 kotlin-compose-compiler 插件接管，
    // 在此显式指定（原先锁的 1.5.12 对应 Kotlin 1.9.23）会与编译器版本矩阵冲突。

    ksp {
        arg("room.schemaLocation", "$projectDir/schemas")
    }

    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
}

// Baseline Profile：把 profile 合并进 release 包。
//   - saveInSrc = true  → 生成结果回写到源码目录（可提交进 Git，别人构建也能受益）
//   - mergeIntoMain = true → 把 profile 真正合进 main 变体的 resources
// ⚠️ 本机的 profile **不是** `generateBaselineProfile` 录出来的：那个任务要求
// 未 debuggable 的包 + 设备 API 33+ 或 root，本机真机是 API 29、未 root。
// 实际来源是 `scripts/dump_baseline_profile.bat`——用设备自己的 `pm dump-profiles`
// 取 ART profile 再转格式，产出 `src/main/baselineProfiles/baseline-prof.txt`。
// 详见 `scripts/baseline_profile_from_device.py` 的类注释。
baselineProfile {
    saveInSrc = true
    mergeIntoMain = true
}

// 预构建检查：Sherpa 模型 assets 是否存在
tasks.register("checkSherpaModel") {
    doLast {
        val modelDir = file("src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20")
        val tokensFile = file("$modelDir/tokens.txt")
        val encoderFile = file("$modelDir/encoder-epoch-99-avg-1.int8.onnx")
        if (!tokensFile.exists() || !encoderFile.exists()) {
            logger.warn("============================================")
            logger.warn("  SHERPA 模型文件缺失!")
            logger.warn("  请运行 scripts/download_sherpa_model.bat")
            logger.warn("  或从 https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/")
            logger.warn("  sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20.tar.bz2 下载解压到:")
            logger.warn("  $modelDir")
            logger.warn("============================================")
        }
    }
}
tasks.named("preBuild") { dependsOn("checkSherpaModel") }



dependencies {
    // 负责把包里的 baseline profile 交给 ART（Android 12+ 由系统直接装，9~11 由本库代劳）
    implementation(libs.androidx.profileinstaller)
    // 只在 generateBaselineProfile 时参与，不打进 APK
    baselineProfile(project(":baselineprofile"))

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.process)
    // LocalLifecycleOwner 已从 androidx.compose.ui.platform 迁到这里
    // （Compose 1.13 / lifecycle 2.11 起旧位置 deprecated）
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.androidx.camera.video)
    implementation(libs.androidx.media)
    implementation(libs.androidx.media3.transformer)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.ui)
    // guava 已移除：全项目仅 2 处用了 ImmutableList（已改为 listOf()），
    // 换来 3MB+ 的 JRE 变体 jar 与 failureaccess 传递依赖不值得
    implementation(libs.opencv.android)
    implementation(libs.sherpa.onnx)
    implementation(libs.coil.compose)
    implementation(libs.androidx.security.crypto)

    implementation(libs.dagger.hilt.android)
    ksp(libs.dagger.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    ksp(libs.androidx.room.compiler)

    testImplementation(libs.junit)
    // 单元测试：mockk（可 mock final class，Hilt 注入的具体 Provider 类用得上）
    // + coroutines-test（suspend 方法 / runTest）。逐步给核心业务逻辑补测试，
    // 优先锁定有历史 bug 的分支（如 AI Provider 选择）。
    testImplementation(libs.mockk)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    // Room 迁移测试（MigrationTestHelper 需要 Android 运行时，故放 androidTest）：
    // 逐步验证 1→…→8 的迁移链是否与 Room 期望的 schema 逐列等价。
    // 此前零测试，漏迁移直接导致升级用户数据库被整库清空。
    androidTestImplementation(libs.androidx.room.testing)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
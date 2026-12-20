import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose.compiler)
    alias(libs.plugins.ksp)
    alias(libs.plugins.dagger.hilt)
}

// 发布签名：口令与 keystore 路径放在仓库根目录的 keystore.properties（.gitignore 里，
// 永不入库）。文件不存在时 release 变体退化为 unsigned 包——这样在没有签名的机器上
// （比如别人 clone 下来、或 CI 只跑测试）`assembleDebug` / 单测仍然照常工作。
// 生成 keystore 的完整步骤见 docs/RELEASING.md。
val keystoreProps = Properties().apply {
    // 必须显式按 UTF-8 读：Properties.load(InputStream) 默认 ISO-8859-1，
    // 路径里的中文（D:/release发布/...）会被读成乱码，报的却是「keystore 不存在」
    rootProject.file("keystore.properties").takeIf { it.exists() }
        ?.reader(Charsets.UTF_8)?.use { load(it) }
}

// 版本号唯一出口：改这里，versionName 与产物文件名同时变，不会出现「APK 叫 1.0、
// 商店后台写 1.1」的错位。versionCode 必须每次发版 +1，否则安装时不认作升级。
val appVersionCode = 1
val appVersionName = "1.0"

android {
    namespace = "com.lecturepal"

    compileSdk = 35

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
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        vectorDrawables {
            useSupportLibrary = true
        }

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }
    }

    signingConfigs {
        // 四个字段都填齐才建签名配置。填一半时只警告、出 unsigned 包——
        // 否则报的是「密码不正确」，会让人误以为密钥坏了。
        val signingReady = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
            .all { !keystoreProps.getProperty(it).isNullOrBlank() }
        if (signingReady) {
            create("release") {
                // 路径相对于仓库根目录解析；keystore 本体放在仓库之外（见 docs/RELEASING.md）
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        } else if (keystoreProps.isNotEmpty()) {
            logger.warn("⚠️ keystore.properties 存在但没填全，release 会产出 unsigned 包（见 docs/RELEASING.md）")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 没有 keystore.properties 时 findByName 返回 null → 出 unsigned 包，不报错
            signingConfig = signingConfigs.findByName("release")
            proguardFiles(
                // 不用 -optimize 变体：OpenCV / Sherpa-ONNX 通过 JNI 反射调用，
                // 激进内联与重排类容易误伤，先用保守的默认配置
                getDefaultProguardFile("proguard-android.txt"),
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

// 产物改名：默认的 app-release.apk 在手里同时放着几个版本时根本分不清谁是谁。
// `./gradlew :app:stageReleaseApk` → app/build/outputs/dist/LecturePal-<版本号>.apk
tasks.register<Copy>("stageReleaseApk") {
    dependsOn("assembleRelease")
    from(layout.buildDirectory.dir("outputs/apk/release")) { include("app-release.apk") }
    into(layout.buildDirectory.dir("outputs/dist"))
    rename("app-release.apk", "LecturePal-$appVersionName.apk")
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
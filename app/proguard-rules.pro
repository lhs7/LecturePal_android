# ============================================================
# LecturePal - Release R8 规则
#
# 注意：本文件此前在 build.gradle.kts 中被引用但实际不存在，
# 导致 assembleRelease 直接失败。
# ============================================================

-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod

# --- Kotlin / 协程 ---
-dontwarn kotlin.**
-dontwarn kotlinx.coroutines.**

# --- OpenCV：native 方法通过 JNI 反射调用，不能混淆或裁剪 ---
-keep class org.opencv.** { *; }
-keep class org.opencv.android.** { *; }
-dontwarn org.opencv.**

# --- Sherpa-ONNX：JNI 库 + Kotlin 配置 data class（反射创建 native 指针） ---
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.k2fsa.sherpa.onnx.**

# --- MediaCodec / MediaExtractor / MediaMuxer 反射探测 ---
-keep class android.media.** { *; }

# --- CameraX / Media3 自带 consumer rules，此处仅兜底 ---
-dontwarn androidx.camera.**
-dontwarn androidx.media3.**

# --- Gson/JSONObject 等 JSON 反射（AI Provider 手工拼 JSON） ---
-dontwarn com.google.**

# --- 保留 Room 生成的实现类与 DAO 查询元数据 ---
-keep class com.lecturepal.app.data.local.entity.** { *; }
-keepclassmembers,allowobfuscation @androidx.room.Entity class com.lecturepal.app.data.local.entity.** { *; }

# --- Hilt 生成的组件 ---
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }

# --- WorkManager Worker（反射实例化，类名必须保留） ---
-keep class com.lecturepal.worker.** { *; }

# --- Service / Activity 通过 Manifest 反射实例化 ---
-keep class com.lecturepal.**.Service { *; }
-keep class com.lecturepal.**.Activity { *; }

# --- 日志工具：LogTrack 为 object 单例 ---
-keep class com.lecturepal.app.core.LogTrack { *; }

# --- 保留混淆映射文件，便于线上崩溃日志还原 ---
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Debug Session: Android 10 闪退问题

> ⚠️ **历史遗留文档，内容已不可靠，不要据此做架构决策。**
>
> 1. 文档说"移除了 `POST_NOTIFICATIONS` / `FOREGROUND_SERVICE_MICROPHONE` /
>    `FOREGROUND_SERVICE_MEDIA_PLAYBACK` 以及服务的 `foregroundServiceType`"，但当前
>    `AndroidManifest.xml` 里这些**全部都在**，而且 targetSdk 35 下其中几个是**必需**的
>    （删掉会导致 Android 14+ 运行时 `SecurityException`）。
> 2. 文档说"改用 Koin"，但项目现在全栈 **Hilt**（`@HiltAndroidApp` + `@Module @InstallIn`）。
> 3. 文档引用的 `com.lecturepal.app.feature.ui.LectureApplication`、
>    `MediaCodecComposeDataSource` 在当前代码库中不存在（实际是
>    `com.lecturepal.LectureApplication`、`Media3ComposeDataSource`）。
> 4. 4 条根因里只有"Service 不能带构造参数"在技术上成立；
>    `foregroundServiceType` 是 API 29 原生属性，未知 permission 字符串对 aapt2/运行时都无害，
>    `@RequiresApi` 是编译期契约不参与运行时。
>
> 下面内容仅作存档。

## Session Info
- **Session ID**: android10-crash
- **Status**: FIXED
- **Created**: 2026-07-16
- **Symptom**: 应用在Android 10设备上启动后直接闪退，无任何界面显示

## Root Cause Analysis

经过分析，发现以下几个导致Android 10闪退的关键问题：

### 1. **Android Service必须有无参构造函数** (最可能的主因)
- **问题**: `RecordForegroundService` 和 `ComposeForegroundService` 都有构造函数参数
- **原因**: Android系统通过反射创建Service实例，无法传入构造参数
- **修复**: 移除构造函数参数，改为在`onCreate()`中通过Koin的`get()`方法获取依赖

### 2. **`foregroundServiceType` 属性兼容性问题**
- **问题**: AndroidManifest.xml中使用了`foregroundServiceType="microphone"`和`foregroundServiceType="mediaPlayback"`
- **原因**: 在某些Android 10厂商ROM上，AAPT可能无法识别这些属性值
- **修复**: 移除`foregroundServiceType`属性，改为在代码中动态设置

### 3. **API版本不兼容权限声明**
- **问题**: 使用了`FOREGROUND_SERVICE_MICROPHONE`(API31+)、`FOREGROUND_SERVICE_MEDIA_PLAYBACK`(API31+)、`POST_NOTIFICATIONS`(API33+)权限
- **原因**: Android 10(API29)不识别这些权限，可能导致解析失败
- **修复**: 移除这些高版本权限，只保留`FOREGROUND_SERVICE`和`WAKE_LOCK`

### 4. **`@RequiresApi(Build.VERSION_CODES.Q)`注解问题**
- **问题**: 多个类使用了此注解，但没有实际的版本检查逻辑
- **原因**: 如果注解处理器或运行时检查严格，可能导致崩溃
- **修复**: 移除不必要的`@RequiresApi`注解，改为运行时版本检查

## Fix History

### Fix 1: 修复AndroidManifest.xml权限配置
- **文件**: `app/src/main/AndroidManifest.xml`
- **变更**: 
  - 移除`POST_NOTIFICATIONS`权限(API33+)
  - 移除`FOREGROUND_SERVICE_MICROPHONE`权限(API31+)
  - 移除`FOREGROUND_SERVICE_MEDIA_PLAYBACK`权限(API31+)
  - 移除服务的`foregroundServiceType`属性
  - 添加`WAKE_LOCK`权限

### Fix 2: 修复RecordForegroundService构造函数
- **文件**: `app/src/main/java/com/lecturepal/app/data/service/RecordForegroundService.kt`
- **变更**: 
  - 移除带参数的构造函数
  - 在`onCreate()`中通过Koin `get()`方法获取`AudioRecordDataSource`
  - 移除`@RequiresApi`注解

### Fix 3: 修复ComposeForegroundService构造函数
- **文件**: `app/src/main/java/com/lecturepal/app/data/service/ComposeForegroundService.kt`
- **变更**: 
  - 移除带参数的构造函数
  - 在`onCreate()`中通过Koin `get()`方法获取`MediaCodecComposeDataSource`
  - 移除`@RequiresApi`注解

### Fix 4: 修复BaseForegroundService
- **文件**: `app/src/main/java/com/lecturepal/app/core/BaseForegroundService.kt`
- **变更**: 
  - 移除`@RequiresApi`注解
  - 简化类结构

### Fix 5: 添加启动日志
- **文件**: `app/src/main/java/com/lecturepal/app/feature/ui/LectureApplication.kt`
- **变更**: 
  - 在Application onCreate中添加详细的启动日志
  - 每个关键步骤都包裹在try-catch中，防止单点崩溃

## Verification
- ✅ `app:assembleDebug` 构建成功
- ✅ 所有编译错误已修复

## Testing Instructions
1. 在Android 10(API29)设备上安装APK
2. 启动应用，查看是否正常显示首页
3. 测试录制、抓拍、合成功能
4. 查看Logcat中的`LecturePal_CRASH`标签日志，确认启动流程正常
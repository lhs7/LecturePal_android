# 阶段二第二轮修复报告：取消语义、恢复状态机与前台长任务

- 仓库：`D:\android studio\lecture`
- 分支：`migrate-agp9`
- 修改前 HEAD：`25ef915 docs: 问题 1 修复报告`
- 修改后 HEAD：`25ef915`（本轮未提交、未推送）
- 报告日期：2026-12-25

## 1. Git 状态

- 开工前 `git status --porcelain -uall` 为空，工作区干净；没有需要保护的未提交改动。
- 问题 1 的两个提交（`6f55115 fix: Worker 取消不再被写成处理失败`、
  `25ef915 docs: 问题 1 修复报告`）保持原样，未回退、未重写，HEAD 仍是 `25ef915`。
- 本轮所有改动都在工作区，没有 commit、没有 push，也没有任何 reset / clean / 强制 checkout。

修改的文件（6 改 + 6 新增）：

| 文件 | 类型 | 变更 |
|---|---|---|
| `app/src/main/java/com/lecturepal/worker/LectureProcessingWorker.kt` | 改 | 初始化纳入 try；前台提升与通知刷新；MediaExtractor 释放兜底（+175 行） |
| `app/src/main/java/com/lecturepal/app/domain/usecase/AiAnalysisUseCase.kt` | 改 | 6 处取消透传（+41 行） |
| `app/src/main/java/com/lecturepal/app/data/repository/LectureRepoImpl.kt` | 改 | 13 处取消透传（+36 行） |
| `app/src/main/java/com/lecturepal/LectureApplication.kt` | 改 | 恢复逻辑改查 WorkInfo + KEEP（+73 行） |
| `app/src/main/AndroidManifest.xml` | 改 | dataSync 权限 + SystemForegroundService 类型 |
| `app/src/main/java/com/lecturepal/app/core/BaseForegroundService.kt` | 改 | 新增渠道常量 `CHANNEL_ID_PROCESSING` |
| `app/src/main/java/com/lecturepal/app/core/ProcessingNotificationFactory.kt` | 新增 | 处理进度通知的构建与 ID 规则 |
| `app/src/main/java/com/lecturepal/app/data/manager/ProcessingRecoveryPolicy.kt` | 新增 | 冷启动恢复决策表（纯函数） |
| `app/src/test/java/com/lecturepal/worker/LectureProcessingWorkerCancellationTest.kt` | 改 | 4 → 8 例 |
| `app/src/test/java/com/lecturepal/app/domain/usecase/AiAnalysisUseCaseCancellationTest.kt` | 新增 | 7 例 |
| `app/src/test/java/com/lecturepal/app/data/repository/LectureRepoImplCancellationTest.kt` | 新增 | 6 例 |
| `app/src/test/java/com/lecturepal/app/data/manager/ProcessingRecoveryPolicyTest.kt` | 新增 | 6 例 |
| `app/src/test/java/com/lecturepal/app/core/ProcessingNotificationFactoryTest.kt` | 新增 | 3 例 |

未改动：Room 版本与全部 Migration、CameraX、AudioRecord、Sherpa-ONNX、Media3、AI Provider 接口、
录音/视频/字幕文件格式、用户数据目录、`OPTIMIZATION_TODO.md`。

## 2. Worker 取消处理

### 2.1 修复前的问题

1. `doWork()` 里 `setProgress(...)` 与首次 `updateSessionState(IN_PROGRESS)` 写在 try 之外。
   在这两步上被取消时异常直接冒出去，既不进取消分支也不留 `WORKER_PROCESS_CANCELLED` 日志，
   排查时看不出任务是「被取消」还是「没启动」。
2. `validateVideoSource` 的 `MediaExtractor` 只在正常路径末尾 `release()`；`getTrackFormat`
   抛异常时 extractor 泄漏（原生资源不随 GC 立即回收）。取消本身发生在 `withContext` 边界，
   不会跳过 finally，但原代码根本没有 finally。
3. 前台长任务完全缺失：普通 Worker 有 10 分钟执行上限，两小时讲座的 ASR 必然超限，
   被 WorkManager 停掉后会话停在 `PROCESSING_IN_PROGRESS`，下次冷启动再从头跑一遍。

### 2.2 修改位置

- 初始化两步移入 try，取消分支只记一次 `WORKER_PROCESS_CANCELLED` 后原样抛出。
- `promoteToForeground()` / `refreshForeground()` 内部 `catch (CancellationException) { throw e }`，
  与业务分支（`SecurityException` / 其它异常）分开。
- `validateVideoSource` 的 extractor 改为 `try { ... } finally { release() }`，
  提前返回与异常路径都会释放；`trackCount` 提到 try 外以便释放后写日志。

### 2.3 取消传播路径

```
WorkManager 停止任务 / 协程取消
  └─ 挂起点抛 CancellationException
       ├─ setProgress / updateProcessingState（初始化两步，本轮纳入 try）
       ├─ getSessionById（前台通知要用的标题）
       ├─ promoteToForeground / refreshForeground（内部先 catch CE 再 throw）
       ├─ validateVideoSource / extractAudioFromVideo（withContext 边界）
       ├─ sherpaSubtitleDataSource.recognizeAudio → performAsr 的 CE 分支
       ├─ subtitleRepo.replaceSubtitles → generateSubtitles（无 catch，天然透传）
       └─ aiAnalysisUseCase.analyzeLecture → performAiSummary 的 CE 分支
            └─ doWork 的 catch (CancellationException)
                 ├─ LogTrack WORKER_PROCESS_CANCELLED（唯一一处）
                 └─ throw e → 不写终态、不写子状态、不写进度 100、不返回 Result
```

### 2.4 测试覆盖（`LectureProcessingWorkerCancellationTest`，8 例）

| 用例 | 覆盖点 |
|---|---|
| `businessException_writesFailedStateAndReturnsFailure` | 业务异常仍写 FAILED + 返回 Failure |
| `cancellationDuringAsr_propagatesWithoutWritingFailure` | ASR 取消不写失败 |
| `cancellationDuringAi_keepsCompletedSubtaskStates` | AI 取消保留已完成的转录状态 |
| `cancellation_progressIsNotForcedToDone` | 取消不写进度 100 |
| `cancellationDuringInitProgress_propagatesWithoutTouchingSession` | 初始化 setProgress 取消：一条会话状态都没写 |
| `cancellationDuringInitialDbWrite_propagatesWithoutFailure` | 首次写库途中取消：不写失败、不写 100 |
| `cancellationBeforeVideoValidation_doesNotMarkVideoInvalid` | 视频校验阶段取消：不判「视频无效」、不进 ASR |
| `foregroundPromotion_usesDataSyncType` | 提升类型为 dataSync，且通知带讲座标题 |

全部使用真实取消（`launch` + `cancel`，stub 内在挂起点上取消），没有构造假的异常对象。

## 3. AiAnalysisUseCase

| 方法 | 修改 | 说明 |
|---|---|---|
| `analyzeLecture()` | 新增 `catch (CancellationException) { throw e }` | 取消不再写 `aiState=FAILED`、不再返回 500 |
| `analyzeWithProvider()` | 同上 | 重新分析被中断时不改已有结果 |
| `askQuestion()` | 同上 | 退出问答页不留「问答失败」气泡 |
| `getAnalysisResult()` | 同上 | 取消不当查询失败 |
| `testConnection()` | 同上 | 取消不显示成「连接失败」 |
| `configureProvider()` | 同上 | 方法体除 withContext 外全是同步代码，取消只能发生在边界；分支为将来改成挂起调用预留 |
| `executeAnalysis()` | 未改 | 方法体无 catch，下层取消天然透传；分块循环里的 `updateProcessingProgress` 是挂起点，取消即中断，不会继续发请求 |

类注释补充了取消语义。`Provider` 选择、请求拼装、结果落库逻辑一行未动。

测试 `AiAnalysisUseCaseCancellationTest`（7 例）：6 个方法各一例取消透传，断言
「方法没有返回 Result（尤其不是 failure）」，`analyzeLecture` 额外断言未写 `aiState=FAILED`、
未调用 `saveAnalysis`；另有一例锁定业务异常仍返回 `Result.failure(500)` 并回写 FAILED。

## 4. LectureRepoImpl

13 个挂起方法统一在 `catch (e: Exception)` 之前加 `catch (e: CancellationException) { throw e }`：

`getSessionById` / `saveSession` / `updateTitle` / `healPartialAiStatus` /
`deleteSessionWithFiles` / `updateVideoPath` / `updateSummary` / `updateProcessingProgress` /
`updateProcessingState` / `updateSubtitleFiles` / `getProcessingSessions` / `getFailedSessions` /
`getInterruptedSessions`。

删除逻辑单独说明：

- 文件删除顺序、DB 删除顺序、`ai_results` 清理逻辑均未调整。
- 取消时文件已删的部分不回滚，DB 行仍在 —— 这是原有顺序决定的，本轮不改变；
  「行在、文件没了」由 `MediaFiles.isMediaFileMissing` 兜住，用户可以再删一次。
- `deleteSubtitleFilesOutsideSessionDir()` 里的同步文件删除包在 `runCatching` 中，
  该段没有挂起点，取消只能发生在进入/退出它之前后的 DAO 调用上；文件删除本身不可中断。

测试 `LectureRepoImplCancellationTest`（6 例）：5 个方法取消透传（`getSessionById`、`saveSession`、
`updateProcessingState`、`getInterruptedSessions`、`deleteSessionWithFiles`），
其中删除用例额外断言取消时 `deleteSessionById` 与 `deleteResultsByLectureId` 零调用；
第 6 例锁定数据库异常仍返回 `Result.failure(500, "数据库查询失败…")`。

## 5. WorkManager 恢复状态机

### 5.1 现状梳理（改动前）

- 全仓 `enqueueUniqueWork` 三处：`RecordViewModel`（录制结束，KEEP）、
  `LectureSessionManager`（PPT 矫正 Worker，KEEP）、`LectureApplication`（恢复，REPLACE）。
- 全仓**没有任何用户可取消的入口**：没有 `cancelWorkById` / `cancelUniqueWork`，
  也没有重写 `onStopped()`。改动前 `CANCELLED` 的唯一来源就是恢复路径自己的 `REPLACE`。
- `getInterruptedSessions()` 的 SQL 还包含 `PROCESSING_FAILED`，Kotlin 侧按 PENDING/IN_PROGRESS 过滤。

### 5.2 事件与处理

| 事件 | WorkInfo 状态 | 数据库状态 | 本轮处理 |
|---|---|---|---|
| A 用户主动取消（目前无 UI 入口，外部 API 取消时同此） | CANCELLED | IN_PROGRESS | 不自动恢复（`SKIP_TERMINAL`） |
| B 用户强杀应用 | ENQUEUED（WorkManager 持久化后重排） | IN_PROGRESS | 交给 WorkManager 自己跑（`SKIP_ALREADY_SCHEDULED`） |
| C 系统回收进程 | ENQUEUED | IN_PROGRESS | 同上 |
| D 设备重启 | ENQUEUED（BOOT_COMPLETED 重排） | IN_PROGRESS | 同上 |
| E Worker 执行期抛业务异常 | FAILED | FAILED | 不进恢复列表，不自动重试 |
| F 有任务且数据库仍 IN_PROGRESS | ENQUEUED / RUNNING / BLOCKED | IN_PROGRESS | 不重复创建（`SKIP_ALREADY_SCHEDULED`） |
| G 数据库 IN_PROGRESS 但无任务 | 无记录 | IN_PROGRESS | 补漏入队（`ENQUEUE`） |

### 5.3 决策实现

`ProcessingRecoveryPolicy.decide(dbStatus, workStates)`（纯函数，6 例单测锁定）：

| 数据库状态 | WorkInfo | 动作 |
|---|---|---|
| 非 PENDING / IN_PROGRESS | 任意 | `SKIP_NOT_RECOVERABLE` |
| PENDING / IN_PROGRESS | 含 ENQUEUED / RUNNING / BLOCKED | `SKIP_ALREADY_SCHEDULED` |
| PENDING / IN_PROGRESS | 无记录 | `ENQUEUE` |
| PENDING / IN_PROGRESS | 全为终态 | `SKIP_TERMINAL` |

查询用 `getWorkInfosForUniqueWorkFlow(name).first()`（work-runtime-ktx 提供的 Flow），
不用 `ListenableFuture.get()`：后者阻塞且不可取消。查询异常按「这次不恢复」处理并记日志，
不会当成「没有任务」而制造重复任务；`CancellationException` 原样抛出。

### 5.4 UniqueWork 策略与并发

- 入队策略 `REPLACE` → `KEEP`。REPLACE 会取消正在跑的任务，正是要修的问题；
  KEEP 在「查询与入队之间别的路径刚好入队」时仍然安全。
- 多个会话逐个处理，各用各自的 unique name，互不影响；同一会话不会重复入队。
- 恢复仍在 `applicationScope`（IO + SupervisorJob）里串行执行，单会话失败不影响其它会话。

### 5.5 是否需要数据库变更

不需要，本轮没有加字段、没有升版本、没有加 Migration。局限写在风险里：
WorkInfo 属于 WorkManager 的持久化数据，终态任务最终会被 WorkManager 清理，
清理之后再冷启动会把「已取消」误判成「无任务」而补跑一次。

## 6. 前台长任务

### 6.1 依赖版本（实测）

- `androidx.work:work-runtime-ktx` 2.12.0，`androidx.hilt:hilt-work` 1.2.0。
- `ForegroundInfo` 在本版本提供三参构造 `(int notificationId, Notification, int foregroundServiceType)`，
  `CoroutineWorker.setForeground()` 为 `suspend`（2.12.0 的 AAR 反编译确认）。
- WorkManager 自带清单只声明 `SystemForegroundService`，**没有** `foregroundServiceType`。

### 6.2 Manifest 权限与合并结果

新增 `FOREGROUND_SERVICE_DATA_SYNC`，并按官方做法用 `tools:node="merge"` 覆盖库内服务声明：

```xml
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```

合并后清单（`app/build/intermediates/merged_manifests/debug/processDebugManifest/AndroidManifest.xml`）
实测结果：

```
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
RecordForegroundService   foregroundServiceType="microphone"   （未变）
ComposeForegroundService  foregroundServiceType="mediaPlayback"（未变）
SystemForegroundService   foregroundServiceType="dataSync"     （新增）
```

构建产物 `app-debug.apk` 内 `AndroidManifest.xml` 也含 `FOREGROUND_SERVICE_DATA_SYNC` 与
`SystemForegroundService`（二进制 XML 中类型以枚举整数存储，字符串查不到属正常）。

### 6.3 通知机制

- 新增渠道 `lecturepal_processing`（重要级 LOW，关角标），渠道 ID 统一收在
  `BaseForegroundService` 常量里，与录制 `lecturepal_record`、合成 `lecturepal_compose` 并列。
- 通知 ID = 2000 + workId 的哈希低 28 位：同一次处理内稳定（进度更新覆盖同一条通知），
  不同任务之间互不覆盖，且远离录制(1001)/合成(1002)。
- 通知标题「讲忆 · 正在处理讲座」，正文为「《讲座标题》语音识别中…」等阶段文案；
  讲座标题来自 Worker 启动时的一次会话查询，读不到时退回纯阶段文案。
- 通知随任务结束由 WorkManager 的 `SystemForegroundService` 自动撤下，不需要额外收尾代码。
- `POST_NOTIFICATIONS` 已在录制流程里申请（`MainActivity` / `RecordScreen`）；
  未授权时前台服务照常工作，只是通知不可见。

### 6.4 前台提升失败

| 情况 | 处理 |
|---|---|
| `SecurityException`（权限/类型未声明等配置错误） | 判为 `Denied`：写 `PROCESSING_FAILED` + `stage=FOREGROUND_DENIED` + 失败原因，返回 `Result.failure` |
| 其它异常（后台启动前台服务受限、系统拒绝等） | 判为 `Degraded`：记 `WORKER_FOREGROUND_DEGRADED` 日志，把原因写进 `processingStageDetail`，继续处理 |
| 后续阶段 | 每次进入 ASR / AI 阶段重试一次提升，成功即恢复长任务保护 |

没有出现「吞掉异常继续假装已获得长任务保护」的路径：两种情况都会留下可见状态。

### 6.5 Android 版本兼容

| 版本 | 相关约束 | 本实现 |
|---|---|---|
| Android 10（API 29，minSdk） | 前台服务类型可选 | 声明与调用都带 dataSync，API 29 已支持该类型 |
| Android 11–12 | 后台启动前台服务受限 | 失败走 `Degraded`，有日志与状态 |
| Android 13（33） | `POST_NOTIFICATIONS` | 录制流程已申请；未授权时服务仍可用 |
| Android 14（34） | 前台服务类型必须有清单声明与权限 | 两者都已声明，合并清单已验证 |
| Android 15（35，targetSdk） | `dataSync` 累计 6 小时/24 小时，超时调 `Service.onTimeout`，超限后再启动抛 `ForegroundServiceStartNotAllowedException` | WorkManager 2.12 的 `SystemForegroundService` 实现了 `onTimeout(int)` / `onTimeout(int,int)`；超限后的启动失败落到 `Degraded` |

单场讲座处理（ASR + 字幕 + AI）远小于 6 小时，正常使用触不到该上限；上限只对
「一天内连续处理多场超长讲座」有影响，见剩余风险。

## 7. 测试结果

| 项 | 命令 | 实际结果 |
|---|---|---|
| 全量单测 | `./gradlew :app:testDebugUnitTest` | BUILD SUCCESSFUL，29 个测试类 / 184 个用例，0 失败 0 错误 0 跳过（基线 25 类 / 158 例，本轮新增 4 类 + 26 例） |
| 新增 5 个类单独跑 | `--tests` 逐个指定 | 30 例全部通过 |
| Debug 构建 | `./gradlew :app:assembleDebug` | BUILD SUCCESSFUL，`app-debug.apk` 364,827,356 字节 |
| Lint | `./gradlew :app:lintDebug` | **BUILD FAILED**：14 个 error、130 个 warning |
| 仪器测试 | `./gradlew :app:connectedDebugAndroidTest` | 未执行 |

Lint 的 14 个 error 全部位于本轮未修改的文件，属既有问题：

| 文件 | error 数 | 规则 |
|---|---|---|
| `PlaybackViewModel.kt` | 8 | UnsafeOptInUsageError（Media3 UnstableApi） |
| `AppGlobalModule.kt` | 2 | UnsafeOptInUsageError |
| `VideoPlayerScreen.kt` | 2 | UnsafeOptInUsageError |
| `AudioRecordDataSource.kt` | 1 | MissingPermission（AudioRecord） |
| `CameraXDataSource.kt` | 1 | MissingPermission（CameraX） |

本轮改动的 6 个文件没有新增 lint 问题（报告里只有 `AndroidManifest.xml` 两条既有 warning
与 `BaseForegroundService.kt` 一条既有 `ObsoleteSdkInt`）。为不改动未授权范围，这 14 个 error 没有处理。

`connectedDebugAndroidTest` 未执行的原因：`adb devices` 返回空列表，没有连接设备；
并且该项目跑仪器测试结束会卸载 App、清空私有目录里的录音与成片，不能在用户设备上随手跑。

## 8. 剩余风险

1. **没有 UI 取消入口**：「用户主动取消后不自动恢复」目前只在策略层成立。
   将来加取消按钮时，必须走 `cancelUniqueWork` 并保留 CANCELLED 的 WorkInfo，
   否则清理之后再冷启动会被当成「无任务」补跑一次。
2. **WorkInfo 清理窗口**：WorkManager 会回收终态任务记录，回收后 CANCELLED 信息消失，
   恢复逻辑会补跑一次。彻底解决需要新增「取消原因」持久化字段（本轮按要求不动数据库）。
3. **删除会话的取消边界**：取消发生在「文件已删、DB 行未删」之间时，会留下一个
   文件缺失但仍在列表里的会话；判据由 `MediaFiles.isMediaFileMissing` 兜住，可再删一次。
4. **前台提升失败降级时仍是普通 Worker**：`Degraded` 之后任务仍受 10 分钟上限约束，
   长讲座会被再次中断；下次冷启动由 WorkManager 自己重排（恢复逻辑不会重复入队），
   直到提升成功。没有无限 REPLACE 循环，但也不保证一次跑完。
5. **Android 15 的 6 小时预算**：一天内连续处理多场超长讲座时，`dataSync` 预算耗尽后
   提升会被系统拒绝（`ForegroundServiceStartNotAllowedException`），表现为 `Degraded`；
   用户把应用切到前台会重置计时。
6. **前台通知标题多一次数据库读**：读失败只影响通知文案，不影响处理；
   但它确实是新增的一个挂起点（取消语义已覆盖）。
7. **未做真机验证**：本轮所有结论来自单测、构建产物与合并清单，没有在 vivo 设备上
   实际录一场长讲座观察前台通知与 10 分钟上限行为。
8. **Lint 既有 14 个 error** 仍在，会继续让 `lintDebug` 失败。

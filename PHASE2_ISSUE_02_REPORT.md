# 阶段二问题 2 修复报告：录制启动失败回滚

- 仓库：`D:\android studio\lecture`
- 分支：`migrate-agp9`
- 修改前 HEAD：`dc3ccd1 docs: 第二轮修复报告`
- 报告日期：2026-12-25

## 1. Git 状态

- 开工前 `git status --porcelain -uall` 为空，工作区干净，没有需要保护的未提交改动。
- 前两轮共 6 个提交（`6f55115` / `25ef915` / `a0857ca` / `b41347a` / `6ed17af` / `dc3ccd1`）
  保持原样，未回退、未重写历史，也没有任何 reset / clean / 强制 checkout。
- 待应用的补丁 `D:\work\lecturePal_patches\phase2_pending_issue2_3.patch` 只取了问题 2 相关部分；
  补丁里与第二轮已落地内容重叠的部分（Worker 前台任务、取消透传）没有重复引入。

修改的文件（5 改 + 5 新增）：

| 文件 | 类型 | 变更 |
|---|---|---|
| `app/src/main/java/com/lecturepal/app/data/manager/LectureSessionManager.kt` | 改 | 启动流程改为阶段机 + 统一回滚（+239/-59） |
| `app/src/main/java/com/lecturepal/app/data/service/RecordForegroundService.kt` | 改 | 删除 `ACTION_STOP_RECORDING` 与 `stopService()`（-7） |
| `app/src/main/java/com/lecturepal/app/feature/ui/record/RecordViewModel.kt` | 改 | 透传降级提示；取消不再显示成启动失败（+6） |
| `app/src/main/java/com/lecturepal/app/feature/ui/record/RecordScreen.kt` | 改 | 录制页显示降级提示（+14） |
| `app/src/main/java/com/lecturepal/worker/PptCorrectionWorker.kt` | 改 | 取消透传（+4） |
| `app/src/main/java/com/lecturepal/app/core/CoroutineCancellation.kt` | 新增 | `Throwable.rethrowIfCancellation()` |
| `app/src/main/java/com/lecturepal/app/domain/model/RecordingStartup.kt` | 新增 | 启动阶段与回滚顺序（纯函数） |
| `app/src/test/java/com/lecturepal/app/data/manager/LectureSessionManagerStartupRollbackTest.kt` | 新增 | 7 例 |
| `app/src/test/java/com/lecturepal/app/domain/model/RecordingStartupTest.kt` | 新增 | 7 例 |
| `app/src/test/java/com/lecturepal/app/core/CoroutineCancellationTest.kt` | 新增 | 3 例 |

## 2. 修复前的问题

启动链路是五步：建会话 → 相机 → 录音 → 前台服务 → 视频录制。旧实现每个失败点各写一份
处理，彼此不一致：

| 失败点 | 旧行为 | 后果 |
|---|---|---|
| 相机初始化 | 释放相机、写 FAILED、返回失败 | 唯一处理正确的一步 |
| 录音启动 | 只把状态机置 FAILED，直接返回 | 相机不释放（下一场拿不到相机）；会话行仍是 `RECORDING_IN_PROGRESS` 孤儿 |
| 前台服务启动 | `catch` 后只打日志，继续录制 | 没有进程保活，切后台/锁屏即被回收；用户以为在录 |
| 视频录制启动 | `catch` 后只置一个内存标志 | 不提示用户，录完才发现没有画面；详情页也没有任何记录 |
| 启动过程中取消 | `catch (e: Exception)` 吞掉取消 | 取消被当成业务失败，或资源完全不释放 |
| 启动成功 | `Result.success(session)` 返回创建时的对象 | 返回的会话里 `audioPath` 是空串，调用方拿不到刚写入的录音路径 |
| 会话行落库失败 | 不看 `saveSession` 的返回值 | 行没写进库，后续所有定向 UPDATE 静默落空，录完的讲座在列表里不存在 |

## 3. 设计：阶段机 + 逆序回滚

新增 `domain/model/RecordingStartup.kt`：

- `RecordingStartupPhase`：`SESSION_CREATED / CAMERA_READY / AUDIO_READY / FOREGROUND_READY / VIDEO_READY`。
- `RecordingRollbackStep`：`STOP_VIDEO / STOP_FOREGROUND / STOP_AUDIO / RELEASE_CAMERA / FINALIZE_SESSION`。
- `rollbackSteps(failedAt, alsoStopVideo)`：纯函数，语义是「失败发生在该阶段」，因此该阶段
  自己的资源也可能只建了一半，清理要包含它；按「后建的后释放」逆序排列，`FINALIZE_SESSION` 永远最后。

回滚顺序表：

| 失败阶段 | 回滚动作（执行顺序） |
|---|---|
| `SESSION_CREATED` | FINALIZE |
| `CAMERA_READY` | RELEASE_CAMERA → FINALIZE |
| `AUDIO_READY` | STOP_AUDIO → RELEASE_CAMERA → FINALIZE |
| `FOREGROUND_READY` | STOP_FOREGROUND → STOP_AUDIO → RELEASE_CAMERA → FINALIZE |
| `VIDEO_READY`（业务失败） | 空列表：降级继续，本次仅保存音频 |
| `VIDEO_READY`（取消） | STOP_VIDEO → STOP_FOREGROUND → STOP_AUDIO → RELEASE_CAMERA → FINALIZE |

`LectureSessionManager.startRecording` 相应改写：

- `phase` 变量表示「可能已经建好的最后一个资源」，在调用每个阶段**之前**推进。
- 整段启动包在一个 `try` 里，`catch (e: Exception)` 统一调 `rollbackStartup(...)`，
  不再按调用点各写一份清理。
- 主动中止（前台服务没起来）用 `throw IllegalStateException` 交给同一个 catch，
  避免在 `try` 内直接调回滚函数导致取消异常再次落进 catch、把回滚跑两遍。
- `rollbackStartup` 整体跑在 `withContext(NonCancellable)`：单步失败只记日志继续下一步；
  最后把状态机置 FAILED，再 `cause?.rethrowIfCancellation()`。
- `finalizeFailedStartup` 用 `currentSession`（启动过程中最新的快照，可能已带 `audioPath`）
  写终结行：`isCompleted=true`、`recordingState=FAILED`、`processingStage=STARTUP_FAILED`，
  `processingStatus` 保持 `NONE`——写成 `PROCESSING_FAILED` 会被 `getInterruptedSessions()`
  匹配上，对一场没有音频也没有视频的会话做无意义恢复。

## 4. 取消语义

新增 `core/CoroutineCancellation.kt` 的 `rethrowIfCancellation()`：`CancellationException`
是 `Exception` 的子类，任何 `catch (e: Exception)` 都会把它吞掉。

本轮落地位置：

- `LectureSessionManager.rollbackStartup`：资源释放完后重新抛出取消，取消不能变成「启动失败」。
- `LectureSessionManager` 视频降级路径的状态写失败分支：业务异常吞掉，取消继续传播。
- `RecordViewModel.initializeCamera`：页面退出导致的取消不再显示「录制启动失败」错误页。
- `PptCorrectionWorker`：WorkManager 停掉任务时不再把 capture 标成 `CorrectionStatus.FAILED`、
  也不再返回 success 伪装成跑过了。

`TimeoutCancellationException` 同样属于取消，单测里用 `withTimeout` 真实触发锁住了这条。

## 5. 降级路径与用户提示

视频录制失败按「仅录音」降级，但必须让用户当场知道：

- `CameraXDataSource.startVideoRecording` 自己吞掉异常，因此判据是调用后 `isVideoRecording()`；
  false 时置 `videoRecordingFailed`、写 `_recordingWarning`，并用
  `updateProcessingState(stage="VIDEO_START_FAILED", stageDetail=...)` 落进会话行。
- `LectureSessionManager.recordingWarning: StateFlow<String?>` 是新的一路提示流，
  不塞进 `SessionState`：状态机只表达生命周期，提示不改变状态。新录制开始、停止完成、
  `release()` 时清空。
- `RecordViewModel` 透传，`RecordScreen` 的录制控制面板在状态胶囊下方显示这行提示——
  否则用户要等录完进详情页才发现没有画面。

## 6. 前台服务相关改动

- `startForegroundService` 改为返回 `Boolean`，失败时调用方中止启动并回滚：
  没有前台服务就没有进程保活，切后台后录音会被系统回收而用户看不出来。
- `stopForegroundService` 改用 `context.stopService(...)`，不再发一次
  `startForegroundService(ACTION_STOP_RECORDING)`：停止与回滚都可能发生在应用退到后台之后，
  此时启动前台服务会被 Android 12+ 拒绝（`ForegroundServiceStartNotAllowedException`），
  服务永远停不掉。`RecordForegroundService` 里的 `ACTION_STOP_RECORDING` 分支与私有
  `stopService()` 随之删除。

## 7. 测试结果（实际执行）

- `:app:testDebugUnitTest`：32 类 / **201 例全绿**，0 失败 0 跳过（上轮 29 类 / 184 例，+3 类 / +17 例）。
  - `LectureSessionManagerStartupRollbackTest`（7 例）：会话行落库失败不启相机；相机失败释放相机并终结；
    录音失败释放相机并终结；前台服务失败停音频/停服务/释放相机并终结；视频失败降级且返回带
    `audioPath` 的会话、提示流有值、会话行写 `VIDEO_START_FAILED`；相机初始化途中取消；
    录音启动途中取消。取消用例断言「取消向上传播 + 资源释放 + 会话已终结 + `isRunning` 为 false」。
  - `RecordingStartupTest`（7 例）：每个阶段的回滚顺序、视频降级返回空列表、取消时额外停视频、
    `FINALIZE_SESSION` 永远是最后一步。
  - `CoroutineCancellationTest`（3 例）：取消原样抛出、超时同属取消、业务异常不抛。
- `:app:assembleDebug`：BUILD SUCCESSFUL，`app-debug.apk` = 364,827,356 字节。
- `:app:lintDebug`：**BUILD FAILED**，14 error / 136 warning。14 个 error 全部在未修改文件
  （PlaybackViewModel 8、AppGlobalModule 2、VideoPlayerScreen 2、AudioRecordDataSource 1、
  CameraXDataSource 1），本轮改动文件 **0 新增 lint 问题**。
- **未执行**：真机验收（`adb devices` 为空，没插设备）；真机跑一次「录音启动失败」需要拔掉
  麦克风权限或占用设备，本轮只做到单测级验证。

## 8. 剩余风险

- 会话行落库失败时直接返回失败、不写库：此时没有任何资源被占用，但如果用户的存储真的写不进去，
  失败原因只存在于日志与界面提示里，列表里不会留下记录。
- 前台服务启动失败按「中止录制」处理：在极少数系统会短暂拒绝启动前台服务的机型上，
  表现为「点了开始录制又立刻失败」，而不是「录了但没保活」。这是有意选择。
- 视频降级只提示、不回滚：用户会得到一场只有音频的讲座，音频仍会正常进入 Worker 流程。
- 取消发生在视频启动途中时整场回滚，已录的几秒音频会被丢弃并终结会话——取消意味着用户
  主动退出，不能留一条「录制中」的孤儿会话。
- 真机上 `CameraXDataSource.startVideoRecording` 是异步回调（`VideoRecordEvent.Start`），
  `isVideoRecording()` 只看 `activeRecording != null`，极端情况下可能误报「已开录」；
  停止时仍有 `checkMp4Integrity` 兜底，不在本轮范围。
- 问题 3（停止与资源释放）仍未做：`stopVideoRecording` 超时后走 `recoverExistingVideo`、
  音频 stop 失败不得冒充成功。

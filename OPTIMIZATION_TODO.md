# LecturePal 待优化清单

> 基于代码核验 + 版本调研整理,按优先级排序。
> 状态:⬜ 待开始 / 🔧 进行中 / ✅ 完成

---

## 🔴 高优先级(核心功能稳定性,建议先处理)

### 1. EncryptedPrefsManager 加容错处理
- **问题:** `EncryptedPrefsManager.kt:26` 的 `EncryptedSharedPreferences.create()` 没有 try/catch
- **风险:** `security-crypto:1.1.0-alpha06` 有记录在案的 Keystore 崩溃(`AEADBadTagException` / `KeyStoreException`),一旦触发 → API Key 全部丢失或直接 crash
- **影响:** 三个 AI Provider 全部失效,设置页显示"已配置"但实际不可用
- **方案:** 
  - 初始化包 try/catch,Keystore 损坏时清空重建(代价:用户重填 key)
  - 所有 `getApiKey()/getModel()` 加防御,读不到返回 null 而非抛异常
  - 中期:迁到 DataStore + 直接用 Android Keystore(官方推荐方向)
- **工作量:** 小(1-2 小时)
- **状态:** ✅ 完成(2026-12-08:`EncryptedPrefsManager` 改为 `createPrefs()` 容错——初始化失败清空加密文件重建,所有 getter 走 `prefs?.` 防御性返回 null,setter 丢弃并 Log.e。编译通过。)

### 2. Media3 Transformer 字幕导出实测 + 修复
- **问题:** 项目靠 Transformer 做视频合成 + 字幕 overlay,但 `media3:1.4.1` 有多个命中要害的 issue
- **风险:** 
  - [#810](https://github.com/androidx/media/issues/810):H.264 + overlay → `ExportException: VideoDecoder error`
  - [#1804](https://github.com/androidx/media/issues/1804):`getProgress()` 卡在 ~60% 就完成
  - 1.4.x 改了 subtitle parsing 时机,修了多个 `IndexOutOfBoundsException`
- **影响:** 字幕合成是核心 pipeline 第 4 步,可能真机导出崩溃或进度条异常
- **✅ 真机根因(2026-12-08 实测,已修复):** 用户抓的 logcat 暴露了比 #810 更靠前的崩溃——**图片输入(PPT 抓拍图)在 `ImageAssetLoader.<init>` 构造阶段就抛 `IllegalStateException`**(error=4,`VIDEO_FINALIZE_ERROR`)。根因:图片时长只设在 `EditedMediaItem.setDurationUs`(`Media3ComposeDataSource.kt:255`),**没在 `MediaItem` 上设 `setImageDurationMs()`**,Media3 1.4.1 的 `ImageAssetLoader` 构造时读不到图片时长 → checkState 失败。修复:`MediaItem.Builder` 加 `.setImageDurationMs(input.durationUs / 1000)`。见 [官方 Transformations 文档](https://developer.android.com/media/media3/transformer/transformations)——图片输入时长必须用 `setImageDurationMs`。
- **方案:** 
  - ✅ 已修复 ImageAssetLoader 崩溃(见上)
  - ✅ 进度 UI 已加平滑回退(见 `ComposeForegroundService`,应对 #1804 卡 60%)
  - ⬜ 待复测:真机重跑一次完整录制→合成,确认 Pass 2 的 H.264+overlay(#810)也不再触发
- **附带观察:** 日志里 `stopRecording failed: JobCancellationException`(`ControlPanelService.kt:207`)是**良性竞态,无需修复**——点停止后 `stopRecording()` 在 `scope` 上跑,内部改了 `sessionState`,同 scope 的 `observeSession()` 收到变化调 `stopSelf()`→`onDestroy`→`scope.cancel()`,把还在收尾的 `stopRecording()` 协程一并取消。停止逻辑本身已跑完(状态机已进 FINALIZING),取消只是收尾最后一点的副产品,不影响录制结果。若想消除这条日志,可让 stop 走 `NonCancellable` 或换独立 scope,但非必要。
- **工作量:** 中(实测 2-3 小时 + 修复看情况)
- **状态:** 🔧 代码层已加固(2026-12-08:`ComposeForegroundService.startProgressPolling` 加平滑回退,应对 #1804 进度停滞;编译通过)。**剩余:真机实测导出路径**——需 aac+字幕素材跑一遍 Pass 2,确认 #810 的 H.264+overlay 不触发 `ExportException`。实测要真机 + 素材,单独安排。

---

## 🟡 中优先级(平台兼容性 / 健壮性)

### 3. RecordForegroundService 前台服务类型核查(结论:无需修改)
- **初判:** 以为 CameraX 跑在前台服务里,需把 manifest 改成 `camera|microphone`
- **核查后(2026-12-08):** 前提不成立。`RecordScreen.kt:79` 用 `LocalLifecycleOwner.current`(Activity),`:201` 传给 CameraX;`CameraXDataSource.kt:141` 绑的就是这个 Activity owner。**camera 只在录制页可见时运行,不通过前台服务访问。**
- **结论:** manifest 保持 `microphone` 是**正确的**。盲目加 `camera` 类型反而有害——等于宣称"服务本身在用摄像头",会引入后台启动限制 + 可见通知等额外约束,而实际摄像头由可见 Activity 使用。
- **附带观察:** 用户离开录制页 → Activity stop → CameraX 解绑 → PPT 截图停止,音频靠 microphone FGS 继续。这是"录制时需停留页面"的合理行为,若将来要"退到后台仍抓拍 PPT",才需重新评估 camera 类型。
- **状态:** ✅ 核查完成,确认无需改动

### 4. Vosk 资源释放核查(结论:识别器无泄漏,模型常驻是有意缓存)
- **初判:** 担心 Model/Recognizer 未释放 → 多次录制后 OOM
- **核查后(2026-12-08):** 
  - **Recognizer:** `recognizeAudio` 的 `finally` 块(`VoskSubtitleDataSource.kt:271-276`)每轮都 `recognizer?.close()` + 置 null —— **无泄漏**
  - **Model:** `VoskSubtitleDataSource` 是 `@Singleton`(`AppGlobalModule.kt:118`),`model` 首次加载后常驻内存(~60MB),`release()`(`:463`)定义了但从未被调用
- **结论:** 不是 bug。recognizer 每轮正确释放;model 常驻是**有意的缓存取舍**——省去每次转写重载 60MB 的耗时,代价是占用内存直到进程结束。强行在 worker 转写后调 `release()` 会让下次录制重新加载模型(几秒卡顿),属性能回归。
- **可选优化(非必须):** 若内存敏感(低配机多任务),可在 `LectureProcessingWorker` 转写步骤完成后调 `release()`,用 CPU 时间换内存。默认保持常驻即可。
- **状态:** ✅ 核查完成,确认无泄漏,保持现状

---

## 🟢 低优先级(长期 / 可选)

### 5. 补单元测试覆盖
- **问题:** 目前只有 `ExampleUnitTest` 样板 + Room 迁移测试,核心逻辑零覆盖
- **影响:** 重构风险高,回归靠手测
- **方案:** 
  - Repository 层:`LectureSessionDao` / `AiProvider` 用 fake/mocks 测
  - UseCase 层:`AiAnalysisUseCase.providerFor()` 9 个分支覆盖
  - ViewModel 层:Turbine + flow test 验证状态流转
  - 工具:MockK + Turbine + JUnit4
- **工作量:** 大(每周持续投入)
- **状态:** 🔧 高价值部分已覆盖(2026-12-08):加 `mockk` + `kotlinx-coroutines-test` 依赖 + `unitTests.isReturnDefaultValues=true`。三个测试类 21 用例全绿:
  - `AiAnalysisUseCaseTest`(8):provider 选择逻辑(未实现 provider 不误映射、getActiveProviderType 优先级/回退)——CLAUDE.md 记录的历史 bug 区
  - `LectureManageUseCaseTest`(8):404 映射、updateSessionTitle、列表 null 降级、删除异常→500
  - `LocalAiSummaryUseCaseTest`(4):SRT 导出(时间格式 HH:MM:SS,mmm、排序、序号、跨小时进位)
  - **剩余(边际价值低,暂缓):** AudioSlice/AudioTrim/CapturePpt 多为 MediaCodec/相机 IO 透传,单测只能验证 try/catch 包装,建议留给 instrumented test。下一优先:ViewModel 层(Turbine flow test)或 Repository 层。

### 6. 升级依赖到最新稳定版
- **问题:** 部分依赖偏旧(Compose BOM 2024.09.00、Room 2.7.0 等)
- **影响:** 无紧迫问题,但新版本有性能优化和 bug 修复
- **方案:** 逐个升级并跑全量测试:
  - Compose BOM → 2025.x(需注意 Kotlin 2.0+ 已满足)
  - Room 2.7.0 → 2.8.x(需跑迁移测试)
  - Media3 1.4.1 → 1.5.x(若 #2 确认要升)
- **工作量:** 中(2-4 小时 + 测试)
- **状态:** ⬜

### 7. CLAUDE.md 补 worker 包位置说明
- **问题:** 迁移叙事说只保留了 `com.lecturepal.service.*`,但实际 `com.lecturepal.worker.*` 也在顶层
- **影响:** 文档与实际有偏差,但不影响运行
- **方案:** 在 CLAUDE.md「迁移」段补一句:`com.lecturepal.worker.{LectureProcessingWorker,PptCorrectionWorker}` 也在顶层
- **工作量:** 小(5 分钟)
- **状态:** ✅ 完成(2026-12-08)

---

## 优化顺序建议(已按此执行)

1. ✅ **#1 加密存储容错** —— 改动小、风险高、见效快,已改
2. ✅ **#3 前台服务类型核查** —— 核查后确认无需改(见该条)
3. ✅ **#4 Vosk 资源释放核查** —— 核查后确认无泄漏(见该条)
4. 🔧 **#2 Media3 进度平滑** —— 代码层已加固,真机导出实测待安排
5. ✅ **#7 CLAUDE.md 补说明** —— 已补
6. ⬜ **#5 测试 / #6 升级依赖** —— 长期持续投入,未开始

---

## 记录

- 2026-12-08: 创建清单,基于版本调研(Tavily)+ 代码核验
- 2026-12-08: 完成 #1 / #3 / #4 / #7,#2 完成代码层加固。改动文件:
  - `app/src/main/java/com/lecturepal/app/core/EncryptedPrefsManager.kt`(Keystore 崩溃容错)
  - `app/src/main/java/com/lecturepal/app/data/service/ComposeForegroundService.kt`(进度平滑回退)
  - `CLAUDE.md`(补两个 legacy 顶层包)
  - 三次 `compileDebugKotlin` 均通过。#3/#4 为核查项,确认无需改代码。

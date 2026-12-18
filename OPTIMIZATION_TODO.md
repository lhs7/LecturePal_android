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

### 4. ASR 资源释放核查(结论:识别器无泄漏,模型常驻是有意缓存) — 2026-12-09 引擎已迁移 Sherpa
- **初判:** 担心 Model/Recognizer 未释放 → 多次录制后 OOM
- **核查后(2026-12-08):** 
  - **Recognizer:** `recognizeAudio` 的 `finally` 块每轮都释放 stream/codec/extractor —— **无泄漏**
  - **Model:** `SherpaModelManager` 是 `@Singleton`,`OnlineRecognizer` 首次加载后常驻内存(~95MB),`release()` 定义了但未被调用
- **结论:** 不是 bug。stream 每轮正确释放;recognizer 常驻是**有意的缓存取舍**——省去每次转写重载 95MB 的耗时,代价是占用内存直到进程结束。强行在 worker 转写后调 `release()` 会让下次录制重新加载模型(几秒卡顿),属性能回归。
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

## 📅 2026-12-14 网络调研新增(Tavily,按建议执行顺序排列)

> 当日环境变化:本机已有 Android SDK(`D:\android_SDK`,platforms 35/37),`assembleDebug`/`testDebugUnitTest` 均可本地跑。
> Sherpa 模型 4 文件已从 hf-mirror.com 下载入 assets(GitHub 直连超时,镜像可用),编译 ✅、21 单测全绿 ✅。

### 8. Sherpa-ONNX v2.0.3 → 2.0.4(顺手升)
- **依据:** 2.0.4 发布于 2026-12-09;且 **v2.0.1 起修复"静音音频产生幻觉识别"** —— 录课场景大量静音/翻页间隙,直接相关
- **方案:** `libs.versions.toml` 改 `sherpaOnnx = "v2.0.4"`(JitPack 坐标带 v 前缀),跑一次 `assembleDebug` + 单测
- **工作量:** 小(10 分钟 + 构建)
- **状态:** ✅ 完成(2026-12-15:已升 v2.0.4,JitPack 拉取正常,编译+单测全绿)

### 9. Media3 1.4.1 → 1.9.x(最新 1.9.3,2026-03)⭐ 核心 pipeline 受益最大
- **依据:** 
  - **1.5.0 起 `ImageAssetLoader` 不再抛 `IllegalStateException`,改为 `AssetLoader.onError` 优雅上报** —— 正是 #2 真机踩过的崩溃根因,升级后同类输入问题从"崩溃"降级为"可处理错误"
  - 1.5.0 起官方**强制** `MediaItem.Builder.setImageDurationMs` —— 我们 #2 的修复方向与官方演进一致,等于提前对齐
- **风险:** 跨 5 个大版本,Transformer API 有 breaking change;必须真机回归录制→合成全链路(含 #810 H.264+overlay)
- **工作量:** 中(适配 2-4 小时 + 真机回归)
- **版本天花板(2026-12-15 查 Google Maven):** 已升到 **1.9.4**(1.9.x 最新)。**1.10.0+ 要求 `compileSdk 36`**(AAR metadata `minCompileSdk=36`),与 #11 CameraX 1.6.2 同一条锁——被 AGP 8.7.3 + compileSdk 35 卡住,只能等 #14 的 AGP 9.x 迁移一起升。
- **状态:** ✅ 代码层完成(2026-12-15:`libs.versions.toml` media3 1.4.1→1.9.4;适配 3 处 breaking change:①`EditedMediaItemSequence(List)` 构造器改 private → 改走 `Builder(Set)`+`addItems`(连旧的 `Builder(List/vararg)` 都已 @Deprecated);②`OverlaySettings` 从 `effect` 包移到 `common` 且**变成接口**,原 `OverlaySettings.Builder` 删除 → `SubtitleOverlay` 改用实现类 `StaticOverlaySettings.Builder`(逐帧 `getOverlaySettings` 回调仍保留,按帧切 alpha 不受影响);③`setImageDurationMs` 官方强制化,我们早已设置,无需改动。编译+21 单测全绿。**剩余:真机回归 Pass1/Pass2 导出(含字幕烧录位置/尺寸)**)
  - 顺带发现(未做,可选):1.9 新增 `DefaultEncoderFactory.setEnableCodecDbLite(true)`,按芯片型号优化编码参数,默认关闭;若要开需在 Transformer.Builder 上换 encoderFactory 并在真机对比导出速度/画质。

### 10. security-crypto 已停止维护 → 中期迁 DataStore + Keystore/Tink
- **依据:** `EncryptedSharedPreferences` 自 1.1.0-alpha07 起 deprecated;**2025-07 发布 1.1.0 稳定版即宣布终止支持,不会再有新版**(当前锁 1.1.0-alpha06 停在废弃前)。官方推荐 DataStore + 直接用 Android Keystore(或 Tink)
- **现状:** #1 已做 Keystore 崩溃容错,短期不紧迫
- **方案:** DataStore 做持久化 + Keystore AES/GCM 直接加密(或引 Tink);迁移时需读旧 EncryptedSharedPreferences 数据写入新存储后再删
- **工作量:** 中(半天)
- **状态:** ✅ 代码层完成(2026-12-15:`EncryptedPrefsManager` 重写为 **Keystore AES/GCM(值加密)+ 普通 SharedPreferences(持久化)**,公开 API 与调用契约(同步 getter 实时读盘)零改动。**有意偏离原方案的 DataStore**——Provider 的 apiKey/model 是非 suspend getter,DataStore 只能 runBlocking/内存缓存,会破坏契约,持久化层保持 SharedPreferences(安全性等价)。首启动自动迁移旧 `lecturepal_secure_prefs` 数据并删旧文件;security-crypto 依赖暂保留仅供迁移路径,确认无旧版残留后可移除。容错沿用 #1:Keystore 失效→删 alias 清文件重建;单值解密失败→按未配置返回 null。编译+21 单测全绿。**剩余:真机验证(加解密往返 + 旧数据迁移 + 设置页保存/读取),Keystore 无法单测**)

### 11. CameraX 1.4.0 → 1.6.2(稳定版,2026-08)
- **依据:** 
  - 1.5 起 `ImageAnalysis` **支持直接输出 NV21**(`setOutputImageFormat`)—— 喂 OpenCV 透视矫正可省一次 YUV 转换
  - SessionConfig API 简化绑定;低光增强(教室暗光拍 PPT 有用)
- **工作量:** 中(API 适配 + 真机验抓拍)
- **状态:** 🔧 部分完成(2026-12-15:已升 **1.5.3**(1.5.x 最新补丁),编译+21 单测全绿。**1.6.2 被卡死:要求 AGP ≥8.9.1 + compileSdk ≥36,而 AGP 锁在 8.7.3(见 #14)——只能等 AGP 9.x 迁移时一起升**。1.5.3 已具备 NV21 直出能力,但 `setOutputImageFormat` 改 OpenCV 输入路径属行为变更,需真机验抓拍后再启用;真机回归项:PPT 抓拍/预览/绑定生命周期)

### 12. Room 2.7.0 → 2.8.5 / WorkManager 2.8.1 → 2.12.0
- **依据:** 
  - Room 2.8.4 加预编译语句缓存,重复 SQL 提速;2.8.5(2026-09)为 2.x 最新
  - **Room 3.0 已稳定(2026-07)但换包名 `androidx.room3`、主打 KMP、迁移 API 全变 —— 不建议现在跳**
  - WorkManager 2.11 修 Android 15+ 网络约束误判(AI 摘要走网络约束时受益);2.12.0(2026-09)最新稳定
- **注意:** Room 升级必须跑 androidTest 里的 MigrationTestHelper 迁移测试
- **工作量:** 小-中
- **状态:** ✅ 完成(2026-12-15:Room 2.7.0→2.8.5 + WorkManager 2.8.1→2.12.0;适配 2.12 的 `Configuration.Provider` 属性化。**真机(vivo V2057A, Android 10)跑通 MigrationTestHelper,6 用例全绿**——并借此揪出三个历史性迁移 bug:①历史迁移 SQL 系统性把实体非空列加成可空带默认值(Room 校验必炸,此前从未真机跑过这套测试);②`speakerLabel` 加了实体却漏升版本号,两种 v8 库并存 → 升 v9 + `MIGRATION_8_9` 防御性补列;③`ai_results` 索引只在迁移里建、实体没声明,新装库缺索引 → 实体补 `indices`。固化规则见 LectureDatabase.kt 尾部注释与 CLAUDE.md)

### 13. Compose BOM 2024.09 → 2026.x —— ❌ 被 AGP 卡死,暂缓
- **依据:** Compose 1.12 起要求 **AGP 9.2+ 且 compileSdk 37**;当前 AGP 8.7.3 不满足
- **结论:** 顺序必须是先 AGP 9.x 迁移,Compose 跟着走;不单独动
- **2026-12-18 更新:** 已核实当前最新为 **BOM 2026.11.01**（Compose 1.13 / Material3 1.4+）、AGP 9.5.3。三步迁移路线、Play 硬期限（targetSdk 36 / 16 KB 页）与风险点见下方 **#51**

### 14. AGP 升级的正确姿势(吸取 2026-12-14 教训)
- **事件:** AS 弹「AGP 8.7.3 有更新」提示,升级助手一度把构建切到 **AGP 8.13.2** → 立即挂:`InternalProblems` 是 Gradle 9.6 移除的内部 API,AGP 8.x 全系列与 Gradle ≥9.6 不兼容(本机 wrapper 已是 9.9.3)。回退 8.7.3 后编译+单测恢复全绿
- **结论:** 
  - **不要点 AS 的 AGP 升级弹窗** —— 它升到的 8.13.x 恰好在不兼容区间
  - 将来升级路径:AGP 8.7.3 → **9.x**(为 Gradle 9.6+ 设计),作为独立任务规划,带着 #13 Compose 一起
  - 当前 8.7.3 + Gradle 9.9.3 是已验证可用组合,不动
- **状态:** ⬜(长期规划项;2026-12-18 已核实目标版本与迁移步骤,见 #51)

---

## 📅 2026-12-14 代码扫描新增(只读代理全库扫描,Top3 已人工复核确认)

### 🔴 高优先级

### 15. 录音结尾 AAC 帧丢失:ByteBuffer 编码器误用 `signalEndOfInputStream()` ✅已复核
- **位置:** `data/local/AudioRecordDataSource.kt:352`
- **问题:** `signalEndOfInputStream()` 只对 **Surface 输入**的编码器合法;本类用 ByteBuffer 输入,必抛 `IllegalStateException` 并被 :367 的空 catch 吞掉 → drain 循环从未执行,**录音末尾残留在编码器里的 AAC 帧丢失(结尾被截)**
- **方案:** 改用 `queueInputBuffer` 送一个带 `BUFFER_FLAG_END_OF_STREAM` 的空输入缓冲,再排空输出
- **附带:** :291 `dequeueInputBuffer` 超时返回 <0 时已读出的 pcmBuffer 数据被静默丢弃(无重试)→ 偶发音频空洞
- **状态:** ✅ 完成(2026-12-14:drain 改为空输入缓冲 + `BUFFER_FLAG_END_OF_STREAM`,轮询至 EOS 旗标(限 ~2s 防卡死);输入入队改为「超时→排空输出腾位→重试」分段循环,不再丢 PCM;输出排空提取为 `drainEncoderOutput` 复用。编译+21 单测通过)

### 16. 字幕重复入库:UI 重新生成字幕不删旧行 ✅已复核
- **位置:** `domain/usecase/LocalAiSummaryUseCase.kt:74`
- **问题:** `subtitles.forEach { subtitleRepo.saveSubtitle(it) }` 逐条插入、不删旧行、无事务;PlaybackScreen「生成字幕/重新生成字幕与摘要」走这条路,**每点一次整套字幕重复入库**(Worker 路径已用 `replaceSubtitles`,这里漏了)
- **方案:** 改 `subtitleRepo.replaceSubtitles(lectureId, subtitles)`
- **状态:** ✅ 完成(2026-12-14:`LocalAiSummaryUseCase` 改用 `replaceSubtitles` 原子替换,编译+单测通过)

### 17. SubtitleGenerator 是把压缩 AAC 当 PCM 喂 ASR 的死代码 ✅已复核
- **位置:** `data/local/SubtitleGenerator.kt:187-231`(`extractPcm`)
- **问题:** `MediaExtractor.readSampleData` 读出的是**压缩 AAC 帧**,未经 MediaCodec 解码就写进 ".pcm";:77 `pcmFile.readBytes()` 整文件读进内存(1 小时≈115MB,OOM 风险)再当 16kHz PCM 喂 `acceptWaveform` → 识别必乱码。且临时文件写 **cacheDir**(违反存储不变量)。全项目无调用方(仅 DI provider + `SubtitleGenerateUseCase` 空壳),是带雷死代码
- **方案:** 删除 `SubtitleGenerator` + `SubtitleGenerateUseCase` + DI provider;或改为复用 `SherpaSubtitleDataSource.recognizeAudio` 的解码流式路径
- **状态:** ✅ 完成(2026-12-14:已删 `SubtitleGenerator.kt` + `SubtitleGenerateUseCase.kt` + `AppGlobalModule.provideSubtitleGenerator`;全库仅这 3 处引用,编译+单测通过)

### 18. ComposeForegroundService 取消/销毁时 Transformer 成孤儿
- **位置:** `data/service/ComposeForegroundService.kt:328-334, 370-374`
- **问题:** `cancelCompose()` 先 launch 取消协程再立即 `stopSelf()`,`onDestroy` 的 `cancelChildren()` 会把取消协程一并杀掉 → 通知栏点「取消」后 Transformer 很可能仍在跑;服务被系统销毁时 `onDestroy` 不调 `media3ComposeDataSource.cancelCompose()`,导出成孤儿(进度停更、DB 不回写、半成品残留)
- **方案:** `onDestroy` 中同步调 `cancelCompose()`;取消完成后再 `stopSelf()`
- **状态:** ✅ 完成(2026-12-14:`Media3ComposeDataSource` 新增 `cancelComposeOnMainThread()`(Transformer 有主线程约束,cancelChildren→invokeOnCancellation 路径在任意线程调 cancel 不可靠);Service `onDestroy` 先同步取消再 cancelChildren 双兜底;`cancelCompose()` 改为等取消+半成品清理完(限 5s)再 stopSelf)

### 🟡 中优先级

### 19. 录制通知 1Hz 全量重建 + 重复启动叠加刷新循环
- **位置:** `data/service/RecordForegroundService.kt:97-107`
- **问题:** 每次 `onStartCommand` 都起一条自链 `postDelayed` 1Hz 循环,重复启动会叠加多条;每条每秒重建整个 Notification(1 小时 = 3600+ 次)
- **方案:** Runnable 提成字段做重入守卫;或 `NotificationCompat.setUsesChronometer(true)` 去掉刷新循环
- **状态:** ✅ 完成(2026-12-14:Handler+Runnable 提成字段 + `durationUpdaterRunning` 重入守卫,onDestroy removeCallbacks)

### 20. WakeLock 无超时兜底
- **位置:** `data/service/RecordForegroundService.kt:53-59`
- **问题:** `wakeLock.acquire()` 无 timeout,异常路径 `onDestroy` 未执行时 PARTIAL_WAKE_LOCK 只能等进程死才释放
- **方案:** `acquire(timeoutMs)` 兜底(如 3 小时上限),release 前判 `isHeld`
- **状态:** ✅ 完成(2026-12-14:`acquire(3h)` 超时兜底 + release 前判 `isHeld`)

### 21. RecordScreen 每秒 10 次全树重组
- **位置:** `feature/ui/record/RecordScreen.kt:74` + `RecordViewModel.kt:406-411`
- **问题:** `recordedDuration` 每 100ms 更新且在 Screen 顶层 `collectAsState` → 整棵 Compose 树(Scaffold/TopAppBar/控制面板)10Hz 重组,整场录制持续
- **方案:** duration 的 collect 下沉到 RecordingControlPanel 内部,或量化到 1s
- **状态:** ✅ 完成(2026-12-14:两者都做——订阅下沉到 RecordingControlPanel 内部 + `map{it/1000}.distinctUntilChanged()` 量化到 1Hz;Completed 分支改一次性 `.value` 读取)

### 22. PerspectiveCorrector 每张图 13 轮检测无早退
- **位置:** `data/local/PerspectiveCorrector.kt:116-163`
- **问题:** 每张抓拍跑 3 尺度 × 2 核 × 2 策略 + Hough 共 13 轮完整检测(每轮含 resize/gray/blur/Canny/findContours),无早退;5s 一张连拍下 CPU 可观
- **方案:** 某轮 score 明显超阈值即跳过后续;或 0.5x 粗筛命中后再精修
- **状态:** ✅ 完成(2026-12-14:每轮后查当前最优分,≥ 8.5(`EARLY_EXIT_SCORE`,实测正确检测 ≥8.2、错误 5~7)即跳过后续轮次;7.5~8.5 拿不准的照旧跑满)

### 23. AI 分析 4 次 HTTP 串行
- **位置:** `data/ai/OpenAiProvider.kt:107-114`(Claude/Gemini 大概率同模式)
- **问题:** 摘要→重点→图谱→关键词 4 次请求串行,总延迟 = 4 RTT
- **方案:** `async` 并发 + `awaitAll`(注意 Prompt 间无依赖才可并发)
- **状态:** ✅ 完成(2026-12-14:三家 Provider 的 `analyze()` 全改 `async`+`await`(各 Prompt 只依赖 content,相互独立);OpenAI 4 并发、Claude/Gemini 3 并发;失败语义不变——任一失败整体失败)

### 🟢 低优先级

### 24. Media3ComposeDataSource 进度轮询 scope 泄漏隐患
- **位置:** `data/local/Media3ComposeDataSource.kt:358` —— `startProgressPolling()` 每次新建 `CoroutineScope(Dispatchers.Main)`,只取消 job 不取消 scope
- **方案:** 单个 SupervisorJob scope 复用,或并入 composeWithTransformer 结构化协程
- **状态:** ✅ 完成(2026-12-14:改共用 `pollingScope`(SupervisorJob+Main),修 #18 时顺手)

### 25. CameraX takePicture 错误路径线程泄漏
- **位置:** `data/local/CameraXDataSource.kt:219` —— `cameraExecutor ?: Executors.newSingleThreadExecutor()`,为 null 时孤儿 executor 永不 shutdown
- **方案:** 为 null 直接走失败分支,不创建孤儿 executor
- **状态:** ✅ 完成(2026-12-15:executor 为 null 时直接回 CAPTURE_FAILED 并 resume failure)

### 26. SherpaSubtitleDataSource 重采样只降不升 + release() 双重所有权
- **位置:** `data/local/SherpaSubtitleDataSource.kt:345-349, 414-417` —— 源 <16kHz 会按错误采样率喂模型;`release()` 会释放 `SherpaModelManager` 持有的单例 recognizer(当前无调用方,是地雷)
- **方案:** 不支持上采样就显式拒绝+记日志;`release()` 只清本地引用或删除
- **状态:** ✅ 完成(2026-12-15:重采样改为真·线性插值、升降采样都支持;`release()` 整个删除,单例生命周期归 SherpaModelManager)

### 27. PlaybackViewModel 合成完成靠 1s 轮询 DB(最多 900 次)
- **位置:** `feature/ui/playback/PlaybackViewModel.kt:218-238` —— 轮询等 videoPath,`attempts > 30` 启发式慢设备可能误判
- **方案:** 改 collect Room 会话 Flow,或服务完成时广播/回调
- **状态:** ✅ 完成(2026-12-15:完成监测改 `getAllSessions()` Flow 订阅(videoPath 回写即时触发),与 1s isComposing 失败检测竞速;超时仍 15 分钟)

---

## 记录

- 2026-12-08: 创建清单,基于版本调研(Tavily)+ 代码核验
- 2026-12-08: 完成 #1 / #3 / #4 / #7,#2 完成代码层加固。改动文件:
  - `app/src/main/java/com/lecturepal/app/core/EncryptedPrefsManager.kt`(Keystore 崩溃容错)
  - `app/src/main/java/com/lecturepal/app/data/service/ComposeForegroundService.kt`(进度平滑回退)
  - `CLAUDE.md`(补两个 legacy 顶层包)
  - 三次 `compileDebugKotlin` 均通过。#3/#4 为核查项,确认无需改代码。
- 2026-12-14: 本机 SDK 就位(`D:\android_SDK`)。Sherpa 模型经 hf-mirror 下载入 assets(GitHub 直连超时);`compileDebugKotlin` ✅、`testDebugUnitTest` 21 用例全绿 ✅。新增 #8~#14(网络调研)、#15~#27(只读代理全库代码扫描,Top3 #15/#16/#17 已人工复核确认)。教训:AGP 8.13.2+Gradle 9.9.3 不兼容,见 #14。扫描已核查无问题区域:HomeScreen/HomeViewModel、AiAnalysisViewModel、DAO 索引、悬浮窗服务释放、LectureProcessingWorker、proguard 规则。
- 2026-12-14: 完成 #15 / #16 / #17 / #18 / #24(全部高优先级 + 顺手一个低优先级)。改动文件:
  - `data/local/AudioRecordDataSource.kt`(EOS drain 修复 + 输入入队重试 + `drainEncoderOutput` 提取)
  - `domain/usecase/LocalAiSummaryUseCase.kt`(字幕改 `replaceSubtitles`)
  - 删除 `data/local/SubtitleGenerator.kt`、`domain/usecase/SubtitleGenerateUseCase.kt`(死代码)
  - `di/AppGlobalModule.kt`(移除 SubtitleGenerator provider)
  - `data/local/Media3ComposeDataSource.kt`(`cancelComposeOnMainThread` + 共用 pollingScope)
  - `data/service/ComposeForegroundService.kt`(onDestroy 兜底取消 + cancelCompose 先取消后 stopSelf)
  - `compileDebugKotlin` ✅、`testDebugUnitTest` 全绿 ✅。#15/#18 涉及录制/合成真机行为,下次真机 Pass1/Pass2 时回归验证。
- 2026-12-14: 完成 #19~#23(中优先级全部) + #24(顺手)。改动文件:
  - `data/service/RecordForegroundService.kt`(#19 通知刷新循环重入守卫 + #20 WakeLock 3h 超时)
  - `data/ai/OpenAiProvider.kt` / `ClaudeAiProvider.kt` / `GeminiAiProvider.kt`(#23 analyze 并发化)
  - `feature/ui/record/RecordScreen.kt`(#21 duration 订阅下沉 + 1s 量化)
  - `data/local/PerspectiveCorrector.kt`(#22 EARLY_EXIT_SCORE=8.5 早退)
  - `compileDebugKotlin` ✅、`testDebugUnitTest` 全绿 ✅。**本批尚未 commit**。#21/#22 需真机回归(录制页 UI、PPT 矫正效果)。
  - 剩余:依赖升级 #8~#12(建议顺序 #8→#9→#10→#11/#12,见各条)、低优先级 #25/#26/#27、AGP/Compose 长期规划 #13/#14。
- 2026-12-15: 完成 #25 / #26 / #27(低优先级全部清零) + #8(Sherpa v2.0.4)。改动文件:
  - `data/local/CameraXDataSource.kt`(#25 孤儿 executor 改失败分支)
  - `data/local/SherpaSubtitleDataSource.kt`(#26 重采样支持上采样 + 删 release() 地雷)
  - `feature/ui/playback/PlaybackViewModel.kt`(#27 完成监测改 Room Flow 订阅)
  - `gradle/libs.versions.toml`(#8 sherpaOnnx v2.0.3→v2.0.4)
  - `compileDebugKotlin` ✅、`testDebugUnitTest` 全绿 ✅。
  - **代码问题已全部清零(#15~#27)。剩余:依赖升级 #9~#12(#9 Media3 跨 5 大版本需真机回归、#10 DataStore 迁移半天)、#13/#14 AGP/Compose 长期规划、#2/#5 的尾巴(真机导出复测 / 单测继续覆盖)。**
- 2026-12-15: 完成 #12(Room 2.7.0→2.8.5 + WorkManager 2.8.1→2.12.0)。改动文件:
  - `gradle/libs.versions.toml`(room/workManager 版本)
  - `LectureApplication.kt`(适配 2.12 breaking change:`Configuration.Provider` 方法→属性 `workManagerConfiguration`)
  - 官方确认版本(2026-12-15 查 developer.android.com):Room 最新稳定 2.8.5、WorkManager 2.12.0(minSdk 升 24,本项目 29 无影响)。
  - Room 编译器重新导出的 schema JSON 与 v8 无 diff;`compileDebugKotlin` ✅、`testDebugUnitTest` 全绿 ✅。androidTest 迁移测试需真机/模拟器,与真机回归合并跑。
- 2026-12-15: 完成 #10(security-crypto → Keystore AES/GCM 直加密)。改动文件:
  - `core/EncryptedPrefsManager.kt`(整体重写;公开 API 不变;首启动迁移旧数据;security-crypto 依赖保留仅供迁移)
  - 踩坑:迁移跑在 `prefs` 属性初始化器内,此时 `this.prefs` 为 null,迁移写入必须显式传 store 参数,否则被静默丢弃。
  - `compileDebugKotlin` ✅、`testDebugUnitTest` 全绿 ✅。**Keystore 行为需真机验证(加解密往返/旧数据迁移/设置页)。**
- 2026-12-15: #11 部分完成(CameraX 1.4.0→**1.5.3**;1.6.2 要求 AGP ≥8.9.1+compileSdk 36,被 #14 的 AGP 锁定卡死,待 AGP 9.x 时一起)。仅改 `gradle/libs.versions.toml`,无 API 适配工作量。编译+21 单测全绿。NV21 直出(`setOutputImageFormat`)属行为变更,留待真机验证后启用。
- 2026-12-15: **真机迁移测试首跑(vivo V2057A, Android 10),揪出并修复三个历史迁移 bug,6 用例全绿:**
  - 历史迁移 SQL(1_2~7_8)系统性把实体非空列写成「可空 + DEFAULT」→ Room 校验「期望非空 vs 实际可空」必炸。修复:全部改 `NOT NULL DEFAULT`,并在实体加 `@ColumnInfo(defaultValue)` 与 SQL 三方对齐(LectureSessionEntity/CaptureImageEntity/AiResultEntity/SubtitleEntity)。
  - `SubtitleEntity.speakerLabel` 注释标「v9 新增」但 `@Database` 一直没升版本 → 两种 v8 库并存。修复:升 v9 + `MIGRATION_8_9`(先 PRAGMA 查列存在再 ALTER,兼容已有列的 v8 库)。
  - `ai_results` 的 `index_ai_results_lectureId` 只在 5_6 迁移里建、实体未声明 → 新装库缺索引。修复:`AiResultEntity` 补 `indices = [Index("lectureId")]`。
  - 测试侧:`CURRENT_VERSION` 升 9;`emptySet()` 显式类型参数;capture_images fixture 补回 DROP TABLE 连带删掉的两个索引。
  - 注意:androidTest 打 APK 与 KSP 重生成 schema JSON 存在任务顺序问题,实体改动后**需跑两次** connectedDebugAndroidTest(第一次可能打包旧 JSON)。
  - 设备真实库验证:启动无崩溃,user_version=9,speakerLabel 已补,数据完好。
  - vivo 真机注意:USB 安装弹窗超时极短,253MB APK 上传未完弹窗已自动拒绝 → 需在开发者选项开「USB 安装」或盯屏手点。
- 2026-12-15: 完成 #9(Media3 1.4.1 → **1.9.4**)。改动文件:
  - `gradle/libs.versions.toml`(media3 版本)
  - `data/local/Media3ComposeDataSource.kt`(三处 `EditedMediaItemSequence(...)` → `Builder(emptySet<Int>()).addItems(...)`,抽了 `newSequence()` 小工具;List/vararg 构造器在 1.9 已 @Deprecated)
  - `data/local/SubtitleOverlay.kt`(`OverlaySettings` 包迁移 effect→common 且变接口,Builder 用 `StaticOverlaySettings.Builder`;注释记录原因)
  - `compileDebugKotlin` ✅、`testDebugUnitTest` 21 用例全绿 ✅。**剩余:真机回归 Pass1/Pass2(含字幕烧录位置/尺寸——1.4.0 起 overlay 矩阵有坐标翻转调整,我们 x=0 不受影响,但需肉眼确认字幕在底部居中)**
- 2026-12-15: 依赖天花板调研(Google Maven 实测 aar-metadata):**core-ktx 最新 1.19.1 需 compileSdk 37 + AGP 9.1.0;activity 1.13.0 需 compileSdk 36 + AGP 8.9.1** → 均被 AGP 8.7.3 锁死。lifecycle 2.11.1 / navigation 2.10.2 的 `-android` aar 只要求 compileSdk 34,理论可单独升,但会连带拉高 Compose 版本,建议与 #13/#14 一起做。结论:**当前技术栈下依赖升级已到天花板,只剩 AGP 9.x 一条路。**

---

- 2026-12-16: **第二轮全库审计**(用户要求「重新通读整个项目,结合本清单看还有哪里要优化」)。三路并行只读扫描(data 层 / UI 层 / worker+编排+构建),主会话逐条复核后收录 #28~#44 共 17 项。**本轮未改任何代码**,只做记录。最重的三条:#28 删除讲座不删文件(`deleteSessionWithFiles` 零调用)、#32「AI 摘要」只是字幕拼接却标 SUCCESS、#33 悬浮面板停止后录制页永远停在「录制中」。建议顺序见新增段落末尾。

## 📅 2026-12-16 第二轮全库审计新增(#28~#44)

> 触发:第一轮 #1~#27 清零后,要求「重新通读全项目 + 结合本清单,找还有哪里要优化」。
> 方法:三路并行只读扫描(data 层 / UI 层 / worker+编排+构建),主会话逐条复核代码后再收录。
> 标注:**✅已复核**(读过代码确认)/ **⚠️待验证**(结构对得上,但依赖 Compose 语义或需真机/实测确认)。
> **本轮只记录,不动代码。**

### 🔴 P0 — 不可逆数据丢失 / 永久卡死

### 28. 删除讲座只删 DB 行,媒体文件永不删除 ✅已复核
- **位置:** `data/repository/LectureRepoImpl.kt:94-104`(`deleteSession` 只调 `deleteSessionById`);真正删目录的 `deleteSessionWithFiles` 在 `:106-123`,**全仓零调用方**(只在注释里被提到)
- **调用链:** `HomeViewModel.kt:23` → `LectureManageUseCase.kt:34-41` → `ILectureRepo.deleteSession` → `deleteSessionById`
- **失败场景:** 录一场 1 小时讲座(原片 47MB + 合成片 32MB + 几十张矫正图,共数百 MB),在首页删除 → DB 行和子表没了,但 `files/lecture/{id}/` 整个目录原样留着。反复录/删后存储只增不减,用户只能「清除 App 数据」才能回收
- **附带:** `ai_results` 表没有 FK(`AiResultEntity` 只有 `Index("lectureId")`),级联也清不到
- **方案:** `deleteSession` 内改调 `deleteSessionWithFiles`,并检查 `deleteRecursively()` 返回值;补删 `aiResultDao.deleteResultsByLectureId`;可选:启动时一次性扫描无 DB 引用的孤儿目录
- **价值:** 用户可感知(「删了课存储不降」),且持续累积。**与刚修的矫正图孤儿是同一类问题的另一个入口**
- **状态:** ✅ 完成（2026-12-16 第三轮：删除时一并删 `files/lecture/{id}/` 目录 + `ai_results`（`deleteSession` 直接委托 `deleteSessionWithFiles`））

### 29. 录制中按返回键 → 会话不落库,录音变孤儿 ✅已复核
- **位置:** `feature/ui/record/RecordScreen.kt`(全工程 grep `BackHandler` = **0 处**);`RecordViewModel.kt:103-106`(`onCleared` → `release()`);`data/manager/LectureSessionManager.kt:576-595`(`release()` 实现)
- **缺陷:** `release()` 只做 `releaseCamera()` + `audioRecordRepo.stopRecording()` + `stopForegroundService()`,**不 finalize 视频、不写 `audioPath`/`isCompleted`/`endTime`、不调度 Worker**。只有 `stopRecordingLocked()`(`:237-241` 附近)才写终态
- **失败场景:** 录了 40 分钟,vivo 手势返回很容易误触 → 路由弹出 → `onCleared` → 音频被 finalize 但 DB 里该会话仍是 `isCompleted=false, durationMs=0, processingStatus=NONE` → 首页显示「未处理 00:00」幽灵记录,永不转写、永不合成,音频文件成为磁盘孤儿。零提示、零确认
- **方案:** `BackHandler(enabled = uiState is Recording)` 里走 `stopRecording()`(或弹确认框);`release()` 在有 active session 时走与 `stopRecordingLocked` 相同的 finalize
- **价值:** 用户可感知,不可逆数据丢失
- **状态:** ✅ 完成（2026-12-16 第三轮：RecordScreen 加 `BackHandler`：录制中按返回 = 停止录制（幂等）。**待真机**）

### 30. 无音频的会话永久停在「处理中」,且每次冷启动重跑一遍 ✅已复核
- **位置:** `worker/LectureProcessingWorker.kt:159-167`(NO_AUDIO 分支);`partialSuccess()` 在 `:812-828`;`LectureSessionManager.kt` 的 `stopRecordingLocked` 无条件写 `processingStatus=PENDING`
- **缺陷:** NO_AUDIO 分支只写 `transcriptionState/aiState=UNAVAILABLE` + stage,**不写 `processingStatus`**;`partialSuccess()` 只返回 WorkManager 的 Result data,不落库。会话停在 Worker 开头写的 `PROCESSING_IN_PROGRESS`
- **失败场景:** 音频 finalize 失败 → `stopRecordingLocked` 写 `PENDING` → `RecordViewModel.kt:300-315` 因 `audioUsable=false` 不调度 Worker → 下次冷启动 `recoverInterruptedSessions` 把 PENDING 捞出来跑 Worker → 走 NO_AUDIO 分支 → 仍是 IN_PROGRESS → **首页永远「处理中」,且每次启动都白跑一遍该 Worker**(`getInterruptedSessions` 精确匹配 PENDING/IN_PROGRESS,恢复路径用 REPLACE)
- **方案:** NO_AUDIO 分支显式写终态(`PARTIAL_SUBTITLE_FAILED` 或 `FAILED`)再 return
- **价值:** 用户可感知
- **状态:** ✅ 完成（2026-12-16 第三轮：NO_AUDIO 分支写 `PARTIAL_SUBTITLE_FAILED` 终态，不再每次冷启动重跑）

### 31. 录音初始化抛异常后状态卡 `INITIALIZING`,之后整场无法再录 ⚠️待验证
- **位置:** `data/local/AudioRecordDataSource.kt:105-158`;`LectureSessionManager.kt:233-238`
- **缺陷:** `:105` 置 `INITIALIZING` 后,`:117` 建 AudioRecord、`:137` 建编码器、`:142` 建 MediaMuxer **都没有 try/catch**;只有 `startRecording()` 启动失败那条(`:149-153`)会 `stopRecordingInternal()`
- **失败场景:** 磁盘满/路径异常时 `MediaMuxer(...)` 抛异常 → 冒到 `LectureSessionManager.kt:233-238`,那里只把会话标 FAILED、**不调 stop** → `audioState` 仍是 INITIALIZING、`audioRecord` 已分配 → 回首页再点录制,在 `:97-99` 抛 `Cannot start: audio state is INITIALIZING`,之后每次重试都失败,直到杀进程
- **方案:** 把 `:105-155` 的资源创建包进 try/catch,失败先 `stopRecordingInternal()` 再 rethrow;或在 manager 的 catch 里补调 `audioRecordRepo.stopRecording()`
- **价值:** 用户可感知(一次启动失败后整场无法再录),违反幂等契约
- **状态:** ✅ 完成（2026-12-16 第三轮：`AudioRecordDataSource.startRecording` 资源创建包 try/catch，失败 `stopRecordingInternal()` 复位 IDLE。**待真机**）

### 🟠 P1 — 功能名不副实 / 必现卡住

### 32. 「AI 摘要」根本不是 AI:只是把字幕拼成一段文本,却标 `aiState=SUCCESS` ✅已复核
- **位置:** `worker/LectureProcessingWorker.kt:458-469`(`performAiSummary`);`domain/usecase/LocalAiSummaryUseCase.kt:24-27`
- **缺陷:** `generateSummary()` 只做 `subtitles.joinToString(" ")` → `updateSummary()`,**不读 `EncryptedPrefsManager`、不调任何 `AiProvider`**;Worker 随后写 `aiState=SUCCESS`、`processingStageDetail="AI 分析完成"`。函数注释写着「AI 未配置 → SKIPPED_NOT_CONFIGURED」,代码里**没有这个判断**。真正的 `AiAnalysisUseCase.analyzeLecture` 只在「AI 分析」页被手动调用
- **失败场景:** 用户配好 OpenAI/Claude/Gemini,录完课 → 播放页显示「AI 成功」+「摘要: <整段字幕连成的一行>」;不点进 AI 分析页就永远拿不到真正的摘要
- **方案:** Worker 改调 `AiAnalysisUseCase.analyzeLecture(lectureId)`;未配置时写 `SKIPPED_NOT_CONFIGURED`,**不要用字幕冒充摘要并标成功**
- **价值:** 用户可感知(功能名不副实,摘要是一堵字墙)
- **状态:** ✅ 完成（2026-12-16 第三轮：Worker 改调 `AiAnalysisUseCase.analyzeLecture`；未配置 → `SKIPPED_NOT_CONFIGURED` 且不判失败。`LocalAiSummaryUseCase.generateSummary`（字幕拼接冒充摘要）已删除）

### 33. 用悬浮面板停止后,录制页永远停在「录制中」 ✅已复核
- **位置:** `data/service/ControlPanelService.kt:205`(直接调 `lectureSessionManager.stopRecording()`);`feature/ui/record/RecordViewModel.kt`(全文件**没有一处 collect `sessionState`**,只有 `:119` `:140` 两次 `.value` 读);`RecordScreen.kt`(只 collect 自己 VM 的 StateFlow)
- **缺陷:** 悬浮面板绕过 RecordViewModel 直接停录制,`_uiState` 永远不会变成 `Completed`
- **失败场景:** 手机架在支架上、前台停在录制页,点悬浮红钮 → 面板 →「停止录制」。面板收起、悬浮钮消失,但录制页仍是 `Recording`:预览冻结、计时冻结、「抓拍」从此每次都报失败。此时 Compose 停止钮又因 overlay 授权被隐藏 → **卡死,只能退出页面重进**。这是录制期唯一的正常停止入口
- **方案:** RecordViewModel 里 collect `sessionState`,离开 RECORDING 且自己不是发起方时置 `Completed`;停止序列期间不要恢复 Compose 停止钮
- **价值:** 用户可感知,必现
- **状态:** ✅ 完成（2026-12-16 第三轮：RecordViewModel `init` 订阅 `sessionState`，与 `stopRecording()` 共用 `finishSession()` 收尾）

### 34. AI 分析页配好 Key 后仍卡在「请先配置」 ✅已复核
- **位置:** `feature/ui/analysis/AiAnalysisViewModel.kt:142-147`(`configureApiKey`);`AiAnalysisScreen.kt:82`(`LaunchedEffect(lectureId)`)、`:152`(NotConfigured 分支)
- **缺陷:** `configureApiKey()` 只写 key + 关弹窗,不重算 `_uiState`;`LaunchedEffect` 不会重跑
- **失败场景:** 首次进 AI 分析页 → 「请先配置 AI 服务」→ 点「去配置」→ 选 Claude、填 Key →「保存」→ 弹窗关闭,页面**还是**「请先配置」,唯一按钮又是「去配置」。反复配也出不来,只能返回首页再进
- **方案:** `configureApiKey` 成功后调 `loadAnalysis(currentLectureId)`(或直接置 `Idle`)
- **价值:** 用户可感知,首次使用必踩
- **状态:** ✅ 完成（2026-12-16 第三轮：`configureApiKey` 保存成功后调 `loadAnalysis()` 重算状态；失败会提示）

### 35. 视频播完后点播放键没有任何反应 ✅已复核
- **位置:** `feature/ui/playback/VideoPlayerViewModel.kt:234-237`
- **缺陷:** `togglePlayPause()` = `if (isPlaying) pause() else play()`;`STATE_ENDED` 时 `isPlaying=false` 但 ExoPlayer 停在尾帧,`play()` 不会重播(必须 seek)
- **失败场景:** 看到结尾 → 点中间播放键 → 毫无反应,画面还是最后一帧,用户以为播放器卡死
- **方案:** 判断 `playbackState == STATE_ENDED` 时先 `seekTo(0)` 再 `play()`
- **价值:** 用户可感知(「看完想重看一遍」)
- **状态:** ✅ 完成（2026-12-16 第三轮：`STATE_ENDED` 时先 `seekTo(0)` 再 `play()`）

### 36. 处理中的讲座详情页永不刷新,字幕/AI 结果出来后仍是「暂无」 ✅已复核
- **位置:** `domain/repository/ILectureRepo.kt:13`(`getSessionById` 是 `suspend` 一次性查询);`feature/ui/playback/PlaybackViewModel.kt:92-108`(`loadSession` 只查一次);`:315`(用 `getAllSessions().filter{}.first{}` 等合成完成,不是持续订阅)
- **失败场景:** 录完点「确定」回首页,列表「处理中」;用户马上点进去 → 「字幕 暂无 / AI 待处理」。几分钟后 ASR 跑完,首页胶囊变成「待合成」,但**正开着的详情页依旧「暂无」**,只能返回再进。此时点「合成视频」还会合成出一个没有烧录字幕的视频
- **方案:** 加载后若 `processingStatus` 非终态,订阅按 id 的 Room Flow(需在 DAO 加 `Flow<LectureSessionEntity?>`,**纯查询不改 schema,无需迁移**),直到 COMPLETED/FAILED
- **价值:** 用户可感知
- **状态:** ✅ 完成（2026-12-16 第三轮：非终态时订阅 `getAllSessions()` Flow 过滤本条，终态后重拉字幕/矫正图）

### 37. 「新建录制」→ 再次开始会卡在「准备相机中」 ⚠️待验证
- **位置:** `feature/ui/record/RecordScreen.kt:90`(`previewViewRef` 用 `remember` 跨状态存活)、`:213-216`(缓存命中直接 `return@AndroidView`)、`:223`(`initializeCamera` 只在新创建时调用)、`:226-237`(`update` 只调 `rebindPreviewSurface`)
- **缺陷:** 从 Completed 回到 Idle 时 AndroidView 重进组合,factory 命中缓存返回旧 PreviewView → **跳过 `initializeCamera`**;而相机已被 `releaseCamera()` 释放,`rebindPreviewSurface` 是空操作
- **失败场景:** 停止录制 → 点「新建录制」→ 回 Idle → 点「开始录制」→ 一直「准备相机中」,manager 从未 `startRecording`。只能退出录制页再进
- **方案:** 不要用「PreviewView 是否新建」作为 `initializeCamera` 的门槛——在 `update` 里发现 manager 处于 IDLE 就初始化,或在 `resetToIdle()` 时清空 `previewViewRef[0]`
- **价值:** 用户可感知,硬卡死。**依赖 Compose「分支切换后重走 factory」的语义,需真机走一遍确认**
- **状态:** ✅ 完成（2026-12-16 第三轮：AndroidView factory 每次重走都调 `initializeCamera`（幂等守卫决定启动还是仅重绑）。**待真机**）

### 🟡 P2 — 数据一致性

### 38. 改标题会覆盖掉并发的合成结果 / 处理进度 ✅已复核
- **位置:** `domain/usecase/LectureManageUseCase.kt:49-52`(`getSessionById` → `copy(title)` → `saveSession`);`LectureRepoImpl.kt:82-92`(`saveSession` = 整行 `upsertSession`)
- **缺陷:** `LectureSessionDao` 的注释里已为 Worker 记录过「读整行→copy→整行写回 = last-writer-wins」,Worker 已改走 `updateProcessingState`,但**改名路径仍是整行覆盖**
- **失败场景:** 合成服务正在跑(或刚 `updateVideoPath` 回写 `final_*.mp4`)时,用户在首页改名 → 读到旧 `videoPath`/进度 → 写回:成片路径丢失、`isVideoGenerated` 回退、进度条回跳,用户看到「合成完了却没有视频」
- **方案:** 新增 `updateTitle(id, title)` 定向 UPDATE DAO 方法,改名不要整行 upsert
- **价值:** 用户可感知,属已修 bug 的遗漏入口
- **状态:** ✅ 完成（2026-12-16 第三轮：新增 DAO `updateTitle` 定向 UPDATE，改名不再整行 upsert）

### 39. 合成无互斥保护,且旧成片从不清理 ✅已复核
- **位置:** `data/local/Media3ComposeDataSource.kt:145`(`isComposing.set(true)`,不是 `compareAndSet`);`data/service/ComposeForegroundService.kt:113`(检查在启动协程之前,TOCTOU);`:218`(`final_<ts>.mp4`);`:181`(成功只删 slideshow)
- **缺陷:** ① 入口无原子互斥,两次 `startForegroundService` 都能通过服务层检查;② 每次成功重合成都留下一个新的 `final_*.mp4`,旧的不删
- **失败场景 A:** 快速双击「重新合成」→ 两个协程共用 `transformer`/`progressJob`/`isCancelled` 字段,第二个覆盖第一个的 `transformer`,第一个 Transformer 无人取消继续导出 → 两个输出文件、DB 只记一个
- **失败场景 B:** 改字幕重合成 2-3 次就多出几百 MB,叠加 #28 永不释放
- **方案:** 入口用 `isComposing.compareAndSet(false,true)` 直接拒绝并发;成功后删除会话目录里除最新 `final_*` 外的旧产物(或固定输出名覆盖)
- **价值:** 用户可感知(空间、偶发两次导出)
- **状态:** ✅ 完成（2026-12-16 第三轮：入口改 `isComposing.compareAndSet`；成功后删除同目录旧 `final_*.mp4`。**待真机**）

### 40. `video_` 前缀撞车,播放页「原始录像」可能打开的是幻灯片 ✅已复核
- **位置:** `data/local/ScopedStorageDataSource.kt:87-92`(`createVideoFile` → `video_<ts>.mp4`)、`:102-109`(`findRawVideoPath` 取 `video_*` 中**最大**的);调用方 `CameraXDataSource.kt:444`(原始录像)与 `Media3ComposeDataSource.kt:156`(Pass 1 幻灯片)
- **失败场景:** 字幕为空时(ASR 模型缺失/转写失败/关闭字幕——CLAUDE.md 明确这是可预期降级)Pass 1 产物不会像 Pass 2 那样被删(`:181` 只在有字幕时删),它与原始录像同为 `video_*.mp4` 躺在同一目录 → 按大小取最大者可能返回幻灯片 → 播放页「原片」入口打开的是剪辑版,真正的摄像头录像在 UI 上不可达(但占着空间)
- **方案:** Pass 1 改用独立前缀(`slideshow_<ts>.mp4`),或在会话元数据里显式保存原始录像路径
- **价值:** 用户可感知(降级场景下「原片」行为错误)
- **状态:** ✅ 完成（2026-12-16 第三轮：Pass 1 改用新前缀 `slideshow_<ts>.mp4`（`createSlideshowFile`）。**待真机**）

### 41. Keystore 运行期失效时,API Key 保存被静默吞掉 ✅已复核
- **位置:** `core/EncryptedPrefsManager.kt:119-132`(`KeyPermanentlyInvalidatedException` 的 catch 包在 `generateSecretKey()` 外层)、`:149-162`(`encrypt` 失败只 `Log.e` 返回 false)、`:224-242`(`saveApiKey`/`saveModel` 返回 Unit)
- **缺陷:** `KeyPermanentlyInvalidatedException` 实际由 `Cipher.init` 抛出,不是 `KeyGenerator.generateKey`,所以那个 catch **基本是死路径**;`createStore()` 早已成功返回,`resetKeyAndFiles` 不会再跑
- **失败场景:** 进程启动后 Keystore 条目变得不可用(系统升级、厂商 Keystore 异常)→ 每次保存 API key,`encrypt` 都返回 false 被丢弃,而设置页仍显示「已保存」(同步方法无返回值),Provider 的 `getApiKey` 恒为 null → 用户陷入「设置页保存成功但每次提示请先配置」,只有杀进程重开才恢复
- **方案:** `encrypt`/`decrypt` 捕获 `KeyPermanentlyInvalidatedException`/`UnrecoverableKeyException` 时删 alias、重建 key 并重试一次;`saveApiKey`/`saveModel` 返回 Boolean 让 UI 能提示失败
- **价值:** 用户可感知(API key 静默丢失),是 #1/#10 未覆盖的新缺陷
- **状态:** ✅ 完成（2026-12-16 第三轮：`encrypt`/`decrypt` 捕获失效类异常→删 alias 重建重试；`saveApiKey/saveModel/saveBaseUrl` 返回 Boolean，设置页与配置页据此提示失败）

### 🟢 P3 — 卫生 / 开发体验 / 文档

### 42. 约 600 行死代码,含两个地雷 ✅已复核(grep 验证调用方为 0)
- `core/MediaStoreManager.kt`(358 行,只在 `AppGlobalModule.kt:140` 提供,**全仓无注入点**)。⚠️ **地雷:它写的是根 `Pictures`/`Music`,`RELATIVE_PATH` 没有「讲忆」子目录**,违反 CLAUDE.md 的命名约定——一旦有人以为它还在用而恢复调用,导出目录立刻跑偏
- `core/CodecCompatUtil.kt`(121 行,只在 `AppGlobalModule.kt:128` 提供)
- `data/local/AudioTrimmer.kt` + `domain/usecase/AudioTrimUseCase.kt`(从未被注入)
- `data/local/dao/AppConfigDao.kt` + `entity/AppConfigEntity.kt`(`autoSaveAlbum` 从未被读取)
- `data/local/MediaInput.kt` 的 `VideoClip`(从未构造,`Media3ComposeDataSource.kt:259/337` 两个分支不可达)
- `core/FileUtils` 的 `copyFile/getFileName/getFileSize/isFileExists/deleteFile`
- **`core/CrashHandler.kt` 从未 `install()`**——只有 `AppGlobalModule.kt:134` 一个没人用的 provider,**等于这个 App 根本没有崩溃处理器**
- 另有 **24 个 repository 接口方法全库无调用方**:`getFullSessionData / insertCaptureImages / insertSubtitles / updateCaptureImageCorrectedPath / getCaptureImages / getSubtitles / updateProcessingStatus / getCompletedSessions / deleteImage / getAnalysisResults / deleteAnalysis / saveSlice / saveSubtitle / deleteSubtitle / pauseRecording / resumeRecording / addTimestampAnchor / hasAudioPermission / getSliceById / updateProcessedStatus / countSlicesByLectureId / getSubtitleById / countSubtitlesByLectureId`
- **方案:** 删除上述死类/死接口并同步删 DI provider;`CrashHandler` 二选一——要么在 `LectureApplication.onCreate` 里 install,要么删掉
- **价值:** 维护成本(不是用户可见 bug),但体量大且含「错误目录」地雷
- **状态:** ✅ 完成(2026-12-17:删除 `MediaStoreManager` / `CodecCompatUtil` / `AudioTrimmer` + `AudioTrimUseCase` / `AppConfigEntity` + `AppConfigDao` / `MediaInput.VideoClip`(含 `Media3ComposeDataSource` 两条不可达分支)/ `FileUtils` 四个无调用方方法 / `LectureFullData` 模型 / `AudioRecordDataSource.pause·resume·addTimestampAnchor`(连同 `isPaused` 状态),以及 **~30 个零调用方 repository/DAO 方法**(清单里 24 个中 `saveSubtitle` / `getSubtitleById` / `hasAudioPermission` 实为在用,保留;另补删 DAO 层 `upsertSessions` / `deleteAllSessions` / `resetProcessingStatus` / `updateCompletedStatus` / `countSessions` / `getCompletedSessions` / `getResultById` / `deleteResultById` / `countResultsByLectureId` / `upsertImages` / `deleteImageById` / `getCorrectedImagesByLectureId` / `getSliceById` / `updateProcessedStatus` / `updateAllProcessedStatus` / `countSlicesByLectureId` / `getUnprocessedSlicesByLectureId` / `deleteSubtitleById` / `countSubtitlesByLectureId` / `deleteAnalysis`)。**删 `AppConfigEntity` 配了 Room v10 + `MIGRATION_9_10`(`DROP TABLE IF EXISTS app_config`)**,schema JSON `10.json` 已导出,迁移测试 `CURRENT_VERSION` 升 10 并新增「app_config 必须消失」用例。`compileDebugKotlin` ✅、40 单测 ✅)

### 43. debug 构建没做 ABI 过滤,552MB APK 里约 180MB 是设备用不到的 x86 ⚠️待验证
- **位置:** `app/build.gradle.kts:16-24`(注释)、`defaultConfig`(`:26-38`,无 `ndk { abiFilters }`)
- **现状:** debug APK 552MB,`.so` 按 ABI:arm64-v8a 59.6MB、armeabi-v7a 40.7MB、**x86 83.8MB、x86_64 97.6MB**;另有 Sherpa 模型 assets ~190MB
- **待验证:** 注释断言「当前 AGP 版本已移除 `android.ndk.abiFilters`」——AGP 8.7 应仍支持 `defaultConfig { ndk { abiFilters += listOf("arm64-v8a","armeabi-v7a") } }`。**需实测**:加上后跑 `assembleDebug`,确认能构建且 APK 体积下降
- **注意:** 若团队常用 x86_64 模拟器,需用 productFlavor 保留该 ABI
- **价值:** 开发体验(每次 `assembleDebug` + `adb install` 传 552MB);release 走 AAB 不受影响
- **状态:** ✅ 完成(2026-12-17 实测:AGP 8.7.3 上 `defaultConfig { ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") } }` **完全有效**,旧注释「AGP 已移除 abiFilters」是错的。debug APK **552,959,802 → 362,189,759 字节(527.3MB → 345.4MB,−34.5%)**,包内 `lib/` 只剩两个 ARM ABI(100.4MB;原 281.8MB,其中 x86 83.8MB + x86_64 97.6MB 是白占)。注意:在 x86_64 模拟器上跑 `connectedAndroidTest` 需临时加回 `"x86_64"`;release 仍建议 `bundleRelease`)

### 44. 文档与仓库卫生:CLAUDE.md / AGENTS.md / README 均有过时内容 ✅已复核
- `CLAUDE.md:13`、`AGENTS.md:7` 写 **Room v8**,实际 `LectureDatabase.kt:27` 是 **v9**(同一份 CLAUDE.md 的 invariants 段又写 v9,自相矛盾)
- `CLAUDE.md:87`(Known issues「Uncommitted work」)说 Vosk→Sherpa 迁移 + `OPTIMIZATION_TODO.md` 更新**还躺在工作区未暂存**——实际工作区干净、全部已提交推送。**这条最误导**:会让下一次会话去做无用的 `git status` 排查
- `README.md:44` 技术栈写 Room **2.7** / Media3 **1.4** /「EncryptedSharedPreferences(DataStore 迁移规划中)」——实际 Room **2.8.5** / Media3 **1.9.4** / 早已迁到 **Keystore AES-GCM**
- `README.md:115` 路线图里「依赖升级(Media3 1.9 / Room 2.8 / Sherpa 2.0.4)」未打勾,三项**全部做完**;「真机全链路回归测试」也跑了六轮
- `.gitignore` 未包含 `.idea/.name`(CLAUDE.md 明令不得提交,应加一行 `/.idea/.name` 把约束变成机制);另有一条 Vosk 模型的忽略规则,Vosk 已删除
- **价值:** 文档可信度;`CLAUDE.md` 那条直接影响后续会话的判断
- **状态:** ✅ 完成(2026-12-17:README 技术栈/路线图/APK 体积、CLAUDE.md(Room v10、ABI 过滤实测结论、复习能力章节、死代码已删)、`.gitignore` 早已含 `/.idea/.name`。**`AGENTS.md` 不再维护副本,改写为指向 `CLAUDE.md` 的简短指针**——之前那份手工副本正是漂移的根源)

### 45. 视频导出没走「讲忆」目录约定 ✅已复核
- **位置:** `data/local/ScopedStorageDataSource.kt:132`(`copyVideoToPublicAlbum`)
- **现状:** `RELATIVE_PATH = Environment.DIRECTORY_MOVIES`(即根 `Movies/`),文件名 `"${title}_${timestamp}.mp4"`;而 CLAUDE.md 与用户约定的是 `Pictures/讲忆`(图片)、`Music/讲忆`(音频/视频)。对照 `CorrectedImageGallerySaver.kt:35` 用的是 `Pictures/讲忆`,是对的
- **失败场景:** 用户按文档去 `Music/讲忆` 找导出视频,实际躺在 `Movies/` 根目录;多门课的视频全混在系统相册根目录,没有按 App 归类
- **方案:** 改成 `"Movies/讲忆"`(或按约定用 `Music/讲忆`),文件名前缀补「讲忆」;同时把 `saveToDownloadsFolder` 的兜底路径一起对齐
- **注意:** CLAUDE.md「命名」段写的是 `Pictures/讲忆` + `Music/讲忆`,如果最终确定视频归 `Movies/讲忆`,要同步改文档,别让两边继续不一致
- **价值:** 用户可感知(找不到导出的视频)
- **状态:** ✅ 完成（2026-12-16 第三轮：改为 `Movies/讲忆` + 文件名前缀「讲忆_」，兜底下载目录对齐 `Download/讲忆`。**待真机**）

---

### 2026-12-16 审计结论与建议顺序

**先做 3 条用户直接撞上的**:#28(删课不清文件)、#32(AI 摘要是假的)、#33(悬浮停止后 UI 卡死)——改动都不大。
**再批量做**:#29 / #30 / #34 / #35 / #36(都是几行到十几行)。
**先真机确认再动**:#31、#37。
**独立一批**:#42 / #44(清理)、#43(需实测)、#39 / #40 / #41。

**提交纪律**:一次只提交一组,每组跑 `compileDebugKotlin` + `testDebugUnitTest`;涉及录制/合成的(#29、#37、#39、#40)留到真机回归那轮一起验,不在纯代码提交里声称已修好。

---

## 📅 2026-12-16 第三轮：批量修复(#28~#41 / #45)

> 用户要求「按 OPTIMIZATION_TODO 优化一下，然后优化 README，提交」。
> 验证：`:app:compileDebugKotlin` ✅、`:app:testDebugUnitTest` ✅（21 用例）。
> **标注「待真机」的条目改的是录制 / 合成 / 相册路径，必须真机跑一遍再声称修好。**

**改动文件：**
- `data/repository/LectureRepoImpl.kt`（#28 删课连文件一起删 + 清 `ai_results`；#38 `updateTitle` 定向 UPDATE）
- `domain/repository/ILectureRepo.kt`、`domain/usecase/LectureManageUseCase.kt`（#38 新接口，改名不再整行写回）
- `data/local/dao/LectureSessionDao.kt`（#38 新增 `updateTitle`，纯查询/UPDATE，**不改 schema、无需迁移**）
- `worker/LectureProcessingWorker.kt`（#30 NO_AUDIO 写终态；#32 改调 `AiAnalysisUseCase`，未配置 → `SKIPPED_NOT_CONFIGURED`）
- `domain/usecase/LocalAiSummaryUseCase.kt`（删除 `generateSummary`——它就是「把字幕拼成一行」冒充摘要）
- `feature/ui/record/RecordViewModel.kt` + `RecordScreen.kt`（#33 订阅 `sessionState` 兜底悬浮面板停止；#29 `BackHandler`；#37 factory 每次都初始化相机）
- `feature/ui/analysis/AiAnalysisViewModel.kt`（#34 保存 key 后重算状态）
- `feature/ui/playback/VideoPlayerViewModel.kt`（#35 播完回 0 再播）、`PlaybackViewModel.kt`（#36 非终态订阅 Room Flow；摘要改走 `AiAnalysisUseCase`）
- `data/local/AudioRecordDataSource.kt`（#31 资源创建失败复位 IDLE）
- `data/local/Media3ComposeDataSource.kt`（#39 `compareAndSet` 互斥 + 清理旧 `final_*`；#40 Pass1 改用 `slideshow_` 前缀）
- `data/local/ScopedStorageDataSource.kt`（#40 `createSlideshowFile`；#45 导出到 `Movies/讲忆` + 「讲忆_」前缀）
- `core/EncryptedPrefsManager.kt`（#41 运行期 Keystore 失效重试；setter 返回 Boolean）
- `feature/ui/settings/SettingsViewModel.kt`（#41 保存失败不再假装成功）
- `LectureApplication.kt`（#42 部分：`CrashHandler.register()` —— 此前从未安装，App 实际没有崩溃处理器）
- `README.md`（技术栈/路线图过时内容修正，见 #44）
- `app/src/test/.../LectureManageUseCaseTest.kt`（改名测试改验证定向 UPDATE）

**仍开着：**
- **#42** 只做了 `CrashHandler` 接线，约 600 行死代码与 24 个无调用方的 repo 方法**未删**。
  注意：删 `AppConfigEntity` 会改变 Room identityHash → 现有库会因校验失败打不开，
  必须配一次迁移，不能顺手删。
- **#43** ABI 过滤未实测（要跑一次 `assembleDebug` 看体积）。
- **#44** README/CLAUDE.md 已修一部分，`.gitignore` 仍缺 `/.idea/.name`。

---

## 📅 2026-12-17 第四轮：清死代码 + ABI 过滤 + 文档收口(#42 / #43 / #44)

> 用户要求「完整优化一下，我说 handoff 再停」。本轮把清单里最后三项全部关掉。
> 验证：`:app:compileDebugKotlin` ✅、`:app:testDebugUnitTest` ✅（40 用例）、`:app:assembleDebug` ✅。

**改动文件：**
- 删除：`core/MediaStoreManager.kt`、`core/CodecCompatUtil.kt`、`data/local/AudioTrimmer.kt`、`domain/usecase/AudioTrimUseCase.kt`、`data/local/dao/AppConfigDao.kt`、`data/local/entity/AppConfigEntity.kt`、`domain/model/LectureFullData.kt`
- `di/AppGlobalModule.kt`（删 3 个死 provider + 无用 import）
- `data/local/LectureDatabase.kt`（v9→v10、删 `AppConfigEntity`/`appConfigDao()`、新增 `MIGRATION_9_10`）
- `app/schemas/.../10.json`（KSP 重新导出，表只剩 5 张）
- `androidTest/.../LectureDatabaseMigrationTest.kt`（`CURRENT_VERSION`=10、新增「app_config 必须消失」用例）
- `data/local/MediaInput.kt` + `Media3ComposeDataSource.kt`（删 `VideoClip` 及两条不可达分支）
- `core/FileUtils.kt`（删 `copyFile`/`getFileSize`/`deleteFile`/`isFileExists`）
- `data/local/AudioRecordDataSource.kt`（删 pause/resume/addTimestampAnchor 与 `isPaused`）
- 5 个 repository 接口 + 实现 + 5 个 DAO（删零调用方方法，详见 #42）
- `app/build.gradle.kts`（`ndk.abiFilters`，并改正「AGP 已移除该 DSL」的错误注释）
- `AGENTS.md`（改写为指向 CLAUDE.md 的指针）、`README.md`、`CLAUDE.md`

**结论：** 清单 45 项全部关闭（其中录制/合成/相册路径类仍需真机回归，已在各条标注「待真机」）。

---

## 📅 2026-12-17 第五轮：磁盘尾巴 + 视觉收口（#46~#48）

> 用户要求「继续优化剩余的问题」。45 项已全关，这轮处理的是各条状态里剩下的
> 「未解决 / 风险」项（见 `current-progress.md`），都是**不影响主流程但会慢慢漏**的：
> 老数据清不掉、颜色散落在 View 代码里、搜索定位会抢 Tab。
> 验证：`:app:compileDebugKotlin` ✅、`:app:testDebugUnitTest` ✅（49 用例）。

### 46. 老字幕文件留在共享目录 + 孤儿会话目录永不回收 ✅已复核
- **现状：** 旧 Worker 把 SRT/VTT 写进共享的 `files/subtitles/`（文件名只带 lectureId 前 8 位）。
  新写入早已改到会话目录，但**历史文件没人搬**：`deleteSessionWithFiles()` 只删
  `files/lecture/{id}/`，这些文件既清不掉也找不到主人。另外 #28 修复前删课只删 DB 行，
  历史遗留的孤儿会话目录（原片 + 成片 + 矫正图，实测数百 MB/场）也没人回收。
- **方案：** 新增 `LegacySubtitleDirMigration`（搬文件 + 只更新 `subtitleSrtPath`/`subtitleVttPath`
  两列，旧目录残留按「有没有 DB 行引用」清理）与 `OrphanSessionDirCleanup`
  （删「有目录、没 DB 行」的会话目录）。两者都在 `LectureApplication` 里、**Worker 恢复之前**跑。
  `deleteSessionWithFiles()` 再补一道：按 DB 里记的绝对路径删会话目录**之外**的字幕文件。
- **安全约束（误删代价不可逆，已单测锁住）：** 查不到 DB 就不动手；跳过 `corrected/`
  （归矫正图迁移管）；只删静默 ≥1 小时的目录（录制中 `lastModified` 一直在变）。
- **状态：** ✅ 完成（2026-12-17：`LegacySubtitleDirMigration.kt`、`OrphanSessionDirCleanup.kt`、
  `LectureSessionDao` 三个纯查询/定向 UPDATE（`getSessionsWithLegacySubtitlePaths` /
  `getAllSessionIds` / `updateSubtitlePaths`，**不改 schema、无需迁移**）、
  `LectureRepoImpl.deleteSubtitleFilesOutsideSessionDir`、`LectureApplication` 接线。
  `OrphanSessionDirCleanupTest` 4 用例锁安全约束、`LegacySubtitleDirMigrationTest` 5 用例锁「先复制→写库→删旧文件」的顺序（DB 写失败必须回滚，不能留死链）。**待真机**：冷启动后 `files/subtitles/` 应消失、
  字幕仍能播）

### 47. 系统 overlay 的四个颜色硬编码在 Kotlin 里 ✅已复核
- **位置：** `ControlPanelService.kt`（`#E6000000` / `#E53935` / `#B0FFFFFF`）、
  `RecordFloatButtonService.kt`（`#E53935`）
- **问题：** 违反 CLAUDE.md「不要硬编码新的 hex」；而且同一份红色在两个服务里各写一遍，
  没人知道它是设计决定还是随手取色。这两个服务是录制期唯一的停止入口，视觉上也不该
  和 App 内其它界面脱节。
- **方案：** 收进 `res/values/colors.xml` 的 `overlay_panel_scrim` / `overlay_stop` /
  `overlay_text_secondary`，两处共用 `ContextCompat.getColor`；悬浮按钮的颜色在构造时
  解析一次（`onDraw` 每次拖动都会重画，别每帧查资源表）。
- **不做：** 不把 overlay 改写成 ComposeView —— 需要自建 Lifecycle / SavedStateRegistryOwner，
  面板空白 = 录不下来也停不掉，风险大于收益。已在 CLAUDE.md 写明这是有意的例外。
- **状态：** ✅ 完成（2026-12-17）

### 48. 从搜索进入详情页的定位会反复抢 Tab ✅已复核
- **位置：** `PlaybackScreen.kt` 的 `LaunchedEffect(initialSubtitleId, subtitles)`
- **问题：** key 里有 `subtitles`，而编辑一条字幕（保存后重载）、处理完成（重拉字幕）
  都会让这个列表换新引用 → 每次都会 `activeTab = 1` + 滚回搜索命中的那条。用户切到
  「会话」Tab 改完一条字幕就被硬拉回「字幕」Tab。
- **方案：** 加 `rememberSaveable(lectureId)` 的一次性门闩 `didScrollToHit`，只在首次定位。
- **状态：** ✅ 完成（2026-12-17。**待真机**：搜索进入 → 切 Tab → 编辑字幕 → 不应被拉回）

**顺手的小清理：**
- `LocalAiSummaryUseCase.updateSubtitleText` 补空文本守卫（UI 已禁用保存按钮，这里是兜底）
- `ScopedStorageDataSource` 删掉两个无用 import（`MediaScannerConnection` / `Uri`）

**仍然开着（都要真机，不在纯代码轮里做）：** 老会话字幕/矫正图迁移的真机验证、
导出 `.md` 在 vivo 文件管理是否可见、混合朝向讲座的回退图仍是竖条、约 2/3 出画图检测不到、
`ControlPanelService` 保持 View 实现（有意）。

---

## 📅 2026-12-18 第六轮：真机回归（vivo V2057A / Android 10）

> 用户要求「现在开始真机测试」。这一轮不新增功能，而是把第五轮的改动全部放到真机上验，
> 顺带查出并修掉一个**只有真机才暴露**的存储泄漏（#49）。
> 验证方式按 CLAUDE.md 的约定：**只看 DB + 产物，不看日志**（这台 vivo 只留 E 级日志）。

### 49. 没有字幕的讲座每重合一次就多一份 `slideshow_*.mp4`，永远删不掉 ✅已修
- **真机证据：** 同一个会话目录里堆了三份 `slideshow_<ts>.mp4`（5.47MB × 3，23:10 两份 + 23:21 一份）。
- **根因：** #40 把 Pass 1 的前缀从 `final_` 改成 `slideshow_`（避免和摄像头原片 `video_` 撞车），
  但 `cleanupOldFinals()` 的过滤条件仍是 `startsWith("final_")`。而**没有字幕时 Pass 2 不跑**，
  `finalPath = slideshowPath`，于是上一轮的「成品」根本不进清理名单。
  叠加 `LectureSession.isComposedVideo` 只认 `final_` 前缀 → 详情页一直显示「待合成」→
  用户会再点一次「合成视频」→ 再漏一份。
- **修复：** 判据抽成 `ScopedStorageDataSource.isStaleCompositionOutput(name)`
  （`final_*.mp4` 或 `slideshow_*.mp4`，只认 `.mp4`，绝不碰 `video_` / `audio_` / `image_`），
  `cleanupOldFinals()` 改用它。新增 `CompositionOutputCleanupTest` 4 用例锁住这条规则。
- **真机复验：** 重装后对同一会话再点一次「合成视频」，目录里的三份旧 `slideshow_*` 全被清掉，
  只剩本次产物 + 原始素材 ✅

### 真机验证清单（第五轮遗留九项）

| # | 项 | 结果 |
|---|---|---|
| ① | 冷启动搬迁老字幕（`files/subtitles/` → 会话目录） | ✅ 旧目录消失、`files/lecture/{id}/subtitles.{srt,vtt}` 到位、DB 两列改写、cueCount 不变；再造一次旧布局后重启，搬迁照样生效（幂等） |
| ② | 删讲座后会话目录外无残留 | ✅ 会话目录、字幕、DB 行、`ai_results` 全部清掉 |
| ③ | 搜索结果定位只做一次（`didScrollToHit` 门闩） | ⚠️ 未能在真机复现：重新加载字幕的触发条件是「处理中 → 完成」，而「重新生成字幕与摘要」会跳到独立页面。以代码 + 单测为准 |
| ④ | overlay 面板配色 | ✅ 截图取色：面板 `(25,24,24)`＝`#E6000000` 叠暖纸底的理论值，停止键 `(229,57,53)`＝`#E53935` |
| ⑤ | 字幕编辑 → 播放器 VTT 同步 | ✅ 编辑后 `.srt` 与 `.vtt` 同时被重写，cue 编号与时间轴正确 |
| ⑤ | 导出 `.md` 在 vivo 文件管理可见 | ✅ `/sdcard/Download/讲忆/讲忆_<标题>_<ts>.md` 落盘，内容含逐字稿（含刚改过的那条） |
| ⑤ | 点字幕跳到视频对应时刻 | ✅ 点第二条 cue（3.000s）→ 播放器停在 `00:03`，烧录字幕同屏可见 |
| ⑤ | 字幕烧录（Pass 2） | ✅ 造了两条字幕再合成，产出 `final_<ts>.mp4`，中间 `slideshow_*` 被删；成片里字幕位置/字号正常 |
| ⑤ | Room v9→v10 升级能打开 | ✅ 真机跑 `connectedDebugAndroidTest`：**7/7 通过**（含 4→10 整链、`app_config` 必须消失、`lecture_sessions` 结构不变） |

**另外发现（未改，属设计取舍）：** 没有字幕的讲座合成后 `videoPath` 指向 `slideshow_*.mp4`，
而 `isComposedVideo` 只认 `final_` 前缀 → 详情页仍显示「待合成」，用户会反复点合成。
是否把「无字幕的 slideshow」也视为已合成，需要在「状态不误报」和「别诱导重复合成」之间选一个。


---

## 📅 2026-12-18 第七轮：实景素材真机测试 + 图片查看器

> 用户拍了一整场真实课堂素材（6 场讲座、30 分钟、373 张抓拍），要求在真机上测一遍，
> 并明确「不要删掉」。测试结论如下；同时补上了「点图片看不了大图」的缺口。

### 50. 抓拍图只能看 16:9 缩略图，点不开也放大不了 ✅已修
- **问题：** `ImagesTab` 的 `ImageTile` 只有 `AsyncImage(Crop)`，没有点击回调，
  整块卡片点了没反应；PPT 小字在 2 列网格里根本看不清。
- **方案：** 新增全屏查看器 `ImageViewerScreen`（路由 `image_viewer/{lectureId}?index=`）：
  - `HorizontalPager` 左右切换（顶部「第 n / N 张」+ 抓拍时刻 + 矫正状态）
  - 双指缩放 1x~5x、放大后单指拖动（带边界钳制）
  - 双击以点击点为锚放大到 2.5x，再双击还原
  - 放大到图片边缘后横向拖动放行给 Pager（不用先缩回 1x 才能翻页）
  - 点按隐藏/显示信息条；有矫正图的张可「看原图 / 看矫正图」对照
  - Coil 请求 `Size.ORIGINAL`（不降采样），缩放后文字仍然清晰
- **手势实现：** 不用 `detectTransformGestures`（会吞掉全部事件、Pager 收不到横滑），
  改 `awaitEachGesture` 手写循环，只在「两指」或「已放大」时消费事件。
- **测试：** `ImageZoomGestureTest`（androidTest，真机通过）断言
  `stateDescription`「缩放 250% / 100% / 500%」。像素比对在真机抓帧不稳，弃用。
  🔴 这台 vivo 会拦掉「后台进程启动 ui-test-manifest 的空 Activity」，
  `createComposeRule()` 会挂死；必须用 `createAndroidComposeRule<MainActivity>()`
  + 手动挂 `ComposeView`（它已经 setContent 过，规则的 setContent 会抛异常）。

### 实景素材测试结论（6 场讲座 / 30 分钟 / 373 张）
| 项 | 结果 |
|---|---|
| 录制 + Worker 处理 + 自动合成 | ✅ 6 场全部 `PROCESSING_COMPLETED`，音视频时长差 < 20ms，字幕烧录可见 |
| ASR（真实课堂人声） | ⚠️ 可用但错字多：洛伦兹→「资历/历史良」、磁场→「面场/纪念厂」、麦克斯韦→「大家思维」。无标点 |
| 透视矫正 | ⚠️ **106/373（28%）判定成功，且多数是错的**：检测框经常框住「屏幕+白板+课桌」这一大片，而不是投影幕本身。长焦远景 + 竖拍是该算法的弱区 |
| 公开相册 | ⚠️ 每次重合成都往 `Movies/讲忆` 新写一份，从不删旧的（实测同一场 5 份）——真机复现，待修 |

---

## 📅 2026-12-18 第八轮：依赖版本现状调研（网上核实，只调研不动手）

> 起因：用户问「现在主流的安卓 app 是什么版本」。结论是**全栈落后约两代**，
> 而且 Compose 新版本对 AGP 是硬门槛（不升 AGP 就永远拿不到新 Compose）。

### 51. 版本对照表（2026-12-18 核实）🟡部分完成
| 组件 | 本项目 | 2026-12 主流 | 说明 |
|---|---|---|---|
| AGP | **8.7.3**（2024-10） | **9.5.3**（2026-11-25，9.6 在 alpha） | 差 2 个大版本 |
| Gradle | 9.9.3 | AGP 9.2 起要求 ≥9.4.1 | 已满足，无需动 |
| Kotlin | **2.2.10**（2025-06，已 EOL） | **2.5.0**（2026-12-02）/ 2.4.21 维护线 | 差 3 个语言版本 |
| KSP | 2.2.10-2.0.2 | 跟随 Kotlin 2.5.x | 与 Kotlin 同升 |
| Compose BOM | **2024.09.00**（Compose 1.7.0） | **2026.11.01**（Compose 1.13 / Material3 1.4+） | 差 ~2 年 |
| compileSdk | **35** | **37**（Android 17，2026-06-16 稳定） | 差 2 个 |
| targetSdk | **35** | **36**（Google Play 硬性要求） | 见下「两条硬期限」 |
| Coil | 2.6.0 | 3.6.x（包名换成 `coil3`） | 大版本，不急着动 |
| minSdk | 29 | 新项目多为 24–26 | 我们偏高，不是问题 |

**两条 Google Play 硬期限（只在要上架时生效）**
1. **targetSdk 36**：自 **2026-08-31** 起，Play 不接受 targetSdk < 36 的新应用与更新（延期窗口到 11-01，已过）。我们 35 → 现在提交更新会被直接拒。
2. **16 KB 内存页**：targetSdk ≥ 35 且含原生库的应用必须支持 16 KB 页；Google 口径是 **2027-02-01 起不支持的更新无法发布**。本项目有 OpenCV 4.13 / Sherpa-ONNX v2.0.4 / Media3 三个带 `.so` 的依赖，全部在范围内。

**为什么必须动 AGP**：Compose 1.12+ 要求 `compileSdk = 37` 且 **AGP ≥ 9.2.0**（Material 要求 9.2.0，Foundation 才可能容忍 9.1.1）。不升 AGP 就永远停在 Compose 1.7，这条锁只会越收越紧。所以 #13 不是「想升」，是「必须连 AGP 一起升」。

### 迁移路线（建议分三步，每步单独提交、可回滚）
1. **AGP 8.7.3 → 9.5.3**（最痛）：AGP 9 是 breaking —— 内置 Kotlin（不再需要 `kotlin-android` 插件）、旧 DSL/变体 API 移除、`applicationVariants` → `androidComponents`。过渡期可用 `android.builtInKotlin=false` + `android.newDsl=false` 两个开关降风险（AGP 10 会移除这两个开关）。
2. **Kotlin 2.2.10 → 2.4.21 → 2.5.0 + KSP 同步 + compileSdk 37**：Hilt 2.58 走 KSP 生成代码，跨 3 个小版本风险高，分两步走更稳。
3. **Compose BOM 2024.09.00 → 2026.11.01**：最后做，单独一次提交方便回滚。Material3 1.4 有一批 API 变更，是本轮主要工作量。

**每步都要过的验证清单**
`./gradlew :app:compileDebugKotlin` → `./gradlew test`（53 个 JVM 单测）→ 真机 Room 迁移测试（7 个）→ 真机录制/合成/相册回归 → `aapt dump badging` 查 APK 体积 → 检查各 `.so` 的 16 KB 对齐（`readelf -l` 看 LOAD 段 align 是否为 0x4000）。

**最大风险点**：Sherpa-ONNX v2.0.4 与 OpenCV 4.13 是预编译 AAR，若上游没做 16 KB 对齐，升 AGP 也解决不了，只能等上游发版或自行重编。这是整条链上唯一可能卡死的地方，**先验证这一点，再决定要不要启动迁移**。

**判断：** 只在软著 / 自己装机场景下不紧急；一旦要上架 Play，或者想用新 Compose 能力，就必须走这三步。

**✅ 2026-12-18 实际执行结果（第 1~4 步已落地，Kotlin 待办）**

| 项 | 升级前 | 现在 | 验证 |
|---|---|---|---|
| AGP | 8.7.3 | **9.5.3** | `compileDebugKotlin` ✅ / 53 单测 ✅ / `assembleDebug` ✅ / `assembleRelease`（R8 + lintVital）✅ |
| compileSdk | 35 | **37.1**（`compileSdkMinor = 1`） | 见下方坑 |
| targetSdk | 35 | **36** | 行为变更无法在 API 29 真机验证，已做代码审查 |
| Compose BOM | 2024.09.00 | **2026.12.00**（Compose 1.13.1 + material3 1.5.0） | 编译零错误 |
| core-ktx / activity / lifecycle / navigation | 1.13.1 / 1.9.0 / 2.6.1 / 2.7.7 | **1.20.0 / 1.13.0 / 2.11.1 / 2.10.2** | ✅ |
| media3 / camera / androidx.media / coil | 1.9.4 / 1.5.3 / 1.7.0 / 2.6.0 | **1.11.1 / 1.7.0 / 1.8.0 / 2.7.0** | ✅ |
| Kotlin / KSP | 2.2.10 / 2.2.10-2.0.2 | 未动 | **被 AGP 9.5 钉死，见下** |
| debug APK | 362.2MB | **382.6MB**（+5.6%） | 包内仍只有 2 个 ABI，64 位 `.so` 全 0x4000 |

**执行中实测出的四个坑（都已写进 `lessons-learned`）**
1. `getDefaultProguardFile("proguard-android.txt")` 被 AGP 9 直接拒绝 → 换 `-optimize.txt` + 显式 `-dontoptimize`。
2. `foundation` / `material-icons` 原本钉了独立版本，BOM 管不到 → 升级前就已错配，必须交还 BOM。
3. `androidx.compose.ui:ui-android:1.13.1` 要 **`minCompileMinorSdk=1`**（android-37.1）→ 只有 `assembleDebug` 会报，`compileDebugKotlin` 不报。
4. AGP 自动下载 SDK 平台在代理环境下失败 → 手工下 `platform-37.1_r01.zip` + 自造 `package.xml`。

**Kotlin 2.5.0 仍然卡住**：AGP 9.5 运行时把 `symbol-processing-gradle-plugin` 钉在 `2.2.10-2.0.2`；Kotlin 2.5.0 / KSP 2.3.16 都是正式版，但 AGP 9.6 只有 `rc01`（另有 9.7.0-alpha01）。→ 等 AGP 9.6 stable，或用 `version { strictly(...) }` 硬覆盖后单独验证。

### 53. 性能优化清单（2026-12-18 联网核实，按收益排序）🟡进行中（第 1/2/7 项已完成）
> 依据：Google 官方 baseline profiles 文档 / Compose 2026-11 发布博客 / AGP 9.0 release notes + 多篇 2026 实测文章。核心结论：**这个项目最大的性能短板是「冷启动」和「包体积」，不是 UI 渲染。**

1. **Baseline Profile（收益最大，官方数据冷启动 −30~40%）** ✅ 2026-12-18 profile 已生成并打进 release 包
   > 本项目原本**一个 profile 都没有**，release 包里只有依赖自带的（navigation 等）。
   - ✅ **录制路径换了**：`./gradlew :app:generateBaselineProfile` 要求未 debuggable 的包 + 设备 API 33+ 或 root（它靠 `pm dump-profiles --dump-classes-and-methods` 读 ART profile），本机真机 vivo V2057A 是 API 29、未 root、SDK 无 system-images → 官方工具走不了。改用**设备自己的能力**：API 29 的 `pm dump-profiles <pkg>` 会把人类可读的 profile 写到 `/data/misc/profman/<pkg>-primary.prof.txt`（root:root 0644，shell 可读）。
     - `scripts/dump_baseline_profile.bat` —— force-stop → 冷启动一次 → `pm dump-profiles` → 拉回文本
     - `scripts/baseline_profile_from_device.py` —— 转成 `HSPL<类描述符>->方法(参数)返回` 格式。取 `startup methods` + `hot methods` + `classes` 三段，**丢 `post startup methods`**（与冷启动无关，白占 dexopt 预算）；剥掉行尾 inline cache `[{...}]`（绑死录制时的 dex 布局）与 ART 的 `-` 非公开标记
   - 产物：`app/src/main/baselineProfiles/baseline-prof.txt`，**20,188 条 / 1.99MB 文本**，其中 app 自身 589 个方法 + 466 个类。
   - 构建链路：`:app:mergeReleaseArtProfile` 把它与依赖自带 profile 合并 → R8 按 mapping 重写混淆后的名字（`HomeScreenKt -> si2`，合并后的文本里确实出现 `Lsi2;`）→ 打进 `assets/dexopt/baseline.prof`；API 29 上由 `androidx.profileinstaller` 安装（`ProfileInstallReceiver` 已在合并后的 manifest 里）。
   - 体积代价（A/B 实测，同一份代码只切换 profile 文件）：release 未签名包 294,364,143 → 294,380,527 字节，**只多 16,384 字节**。`baseline.prof` 26,556 B（zlib 压缩）/ 127,905 B（解压后），远低于 1.5MB 上限。
   - ⚠️ **类级规则不能带 `HSP` 前缀**，否则 `expandReleaseArtProfileWildcards` 直接报 `Class rules don't support flags, but 'HSP' were specified`（方法级才带）。
   - ⚠️ **inline cache 后缀要锚在 `)[` 上剥**，不能用 `rfind(")")`：`getOrDefault(int, int)[{0:(2,3480)}]` 花括号里自己带括号，从最后一个 `)` 往回切会切出半个签名，构建期报 `Illegal token '('`。
   - ⚠️ `mergeReleaseArtProfile` 成功**不代表格式对** —— 真正的语法校验在 `expandReleaseArtProfileWildcards`（`assembleRelease` 才跑到）。
   - ⚠️ 这份 dump 是**累计** profile（装过之后跑过的所有代码），不是干净的一次冷启动 —— API 29 没有重置 profile 的手段（`pm compile --reset` 不存在）。
   - `:baselineprofile` 模块（`com.android.test` + `androidx.baselineprofile` 1.5.0 + `benchmark-macro-junit4` 1.5.0，`BaselineProfileGenerator.startup()` 采集「冷启动 → 首页 → 上下滚动」）**保留**：将来有 API 33+ 设备时用官方路径重录，覆盖同一个 `baseline-prof.txt` 即可。
   - ⬜ 未验证：profile 对 ART 的实际效果。debug 包是 debuggable，ART 根本不套 profile；要量收益得装 release 包（需先卸载 debug 包 = 内部数据全灭），或临时用 `applicationIdSuffix` 造一个独立包做 A/B。
   - 采集范围只取真实热点：冷启动 → 首页列表 → 播放页，别把设置页也塞进去（会摊薄 AOT 预算）。
2. ~~`LectureApplication.onCreate()` 里 `initOpenCV()` 同步加载 ~30MB 原生库~~ ✅ 2026-12-18 已修：改后台预热 + `PerspectiveCorrector` 同步兜底（`core/OpenCvInit.kt`）
3. **包体积：Sherpa 模型 assets ~190MB 全打在 base 里** —— 官方推荐 >100MB 的模型走 **Play Asset Delivery**（asset pack 安装时下发），base APK 能瘦一大截；不上 Play 的话改成首次启动下载 + 校验。当前 debug 382.6MB / release 292.5MB（未签名）。
4. **R8 优化被我们自己关掉了**（`-dontoptimize`，为保 JNI 反射）。AGP 9 还把 `android.r8.strictFullModeForKeepRules` 默认改成 true。**这是刻意取舍，不是疏漏**；若要收回来，得先在真机上跑通录制/矫正/合成/ASR 四条 JNI 路径再开。
5. **Compose 1.13 顺带获得的收益（无需改代码）**：`VectorPainter` 会自动共享同 `ImageVector` 的栅格缓存 —— 项目 83 处图标都是 `Icons.Default.X` 单例，直接受益。可用但本项目暂无必要的：`computedStateOf`（全项目零 `derivedStateOf`）、`LazyLayoutCacheWindow`（8 处懒加载列表的预取调节）。
6. **该清的 deprecation（本轮升级带出来）**：`hiltViewModel` 换包 ×8 ✅已清、`LocalLifecycleOwner` 换包 ×1 ✅已清；`PasswordVisualTransformation` ×2（→ `BasicSecureTextField`）、`Slider(value=…)` ×1（→ `SliderState`）待做。Material2 已整体废弃，本项目只用 `material-icons`，无 M2 组件。
7. **懒加载列表的稳定 `key`** ✅ 2026-12-18 已补三处：`PlaybackScreen` 字幕（`subtitleId`）、音频切片（`sliceId`）、抓拍图网格（`captureId`）。这三张表都会「整表重载」（编辑字幕 / 重新切片 / Worker 补矫正），没 key 时 Lazy 按 index 复用节点，会出现滚动位置错位与缩略图闪旧内容。
   - **刻意不给 key 的两处**：`AiAnalysisScreen` 的重点列表（`List<String>`，同一份分析里两条重点可能一模一样，用文本当 key 会抛 `Key was already used`）与 QA 历史（`AiQA` 没有 id、只追加不重排）。index 复用在这两处就是正确语义。

### 52. 图片查看器偶发黑屏（用户真机报告，未复现）🟡部分完成（失败态加固已做，根因待查）
- **现象：** 用户报「点开图片放大后屏幕变黑，退出去又恢复」。
- **已排除：** 恢复数据后在本机逐张验证（第 1 张原图、第 4 张矫正图、第 14 张错框矫正图）都正常；快速连滑 14 张无黑屏；`dumpsys meminfo` Graphics 77MB / 进程 226MB，无 OOM，E 级日志无异常。
- **待查方向：** ① 缩放动作之后才黑（`graphicsLayer` 缩放 + Coil 默认解出的 **HARDWARE 位图**，在软件画布上会静默不画，见 coil #1560）；② 特定几张图（解码失败时当前实现只有黑底，没有错误态）。
- **已加的测试：** `androidTest/ImageZoomRenderTest.kt` —— 用真实抓拍分辨率 2256×4000 渲染，统计「非黑像素占比」，覆盖加载 / 双击 / 捏合三个阶段。⚠️ 本机连跑两次都卡在测试 Activity 启动（前台掉回桌面），**尚未跑通**。
- **✅ 已做的加固（2026-12-18，不管根因是什么都值得）：**
  - `ImageViewerScreen.ZoomableImagePage` 补 `onError` → `Log.e`（vivo 只持久化 E 级，所以用 E 不用 W）+ **失败态 UI**（图标 +「图片加载失败 / 文件可能已被删除或损坏」+「重试」按钮）。
  - 重试换请求：`attempt++` 后把 `memoryCachePolicy` 从 `ENABLED` 切成 `DISABLED` —— 请求对象随之不等，`AsyncImage` 才会真的重新读盘（Coil 不缓存失败结果，重读是安全的）。
  - `PlaybackScreen.ImageTile` 缩略图改成「软底 + 幻灯片图标打底，AsyncImage 盖上去」，与首页 `LectureThumbnail` 同一口径：解码失败时不会再留一块空白，而是露出占位图标。
  - 判据：**解码失败必须落到一个看得见的状态上**，否则「打不开」和「黑屏」在用户眼里是同一件事。
- **仍未解决：** 根因（hardware bitmap / 特定文件解码失败）未确认；下次复现时把 `Log.e` 那行拉出来，就能区分「文件读不到」还是「解码失败」，再决定要不要加 `.allowHardware(false)` 做 A/B（代价是 36MB 位图从 GPU 内存挪进堆，低内存机型更吃紧，别盲开）。

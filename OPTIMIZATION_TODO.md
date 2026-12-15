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

### 14. AGP 升级的正确姿势(吸取 2026-12-14 教训)
- **事件:** AS 弹「AGP 8.7.3 有更新」提示,升级助手一度把构建切到 **AGP 8.13.2** → 立即挂:`InternalProblems` 是 Gradle 9.6 移除的内部 API,AGP 8.x 全系列与 Gradle ≥9.6 不兼容(本机 wrapper 已是 9.9.3)。回退 8.7.3 后编译+单测恢复全绿
- **结论:** 
  - **不要点 AS 的 AGP 升级弹窗** —— 它升到的 8.13.x 恰好在不兼容区间
  - 将来升级路径:AGP 8.7.3 → **9.x**(为 Gradle 9.6+ 设计),作为独立任务规划,带着 #13 Compose 一起
  - 当前 8.7.3 + Gradle 9.9.3 是已验证可用组合,不动
- **状态:** ⬜(长期规划项)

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

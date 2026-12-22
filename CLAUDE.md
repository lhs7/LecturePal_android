# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

**应用中文名是「讲忆」，英文名保持 LecturePal**（用户 2026-12-15 确认）：`strings.xml` 的 `app_name`、首页大标题、设置页关于信息、导出目录 `Pictures/讲忆`（矫正图）、`Music/讲忆`（Worker 抽出的音频）、`Movies/讲忆`（成片，2026-12-16 从 `Movies/` 根目录改正）、相册文件名前缀「讲忆_」；首页副标题仍是「LecturePal · 我的课堂笔记」，包名 `com.lecturepal.app`、类名、日志 TAG、主题名 `Theme.LecturePal` 也保持英文，**不要跟着改成中文**。

LecturePal is an Android app that records a lecture (audio + periodic PPT captures via CameraX), runs offline ASR (Sherpa-ONNX) to build subtitles, optionally runs AI analysis, and composes a final video with subtitles overlaid (Media3 Transformer). Single-Activity + Jetpack Compose, clean architecture (domain/data/feature layers), Hilt DI, Room v10, WorkManager for post-recording processing. minSdk 29 / targetSdk 35, Kotlin 2.2, Java 17.

The project was migrated from a HarmonyOS/ArkTS codebase and the migration is essentially complete; the old `com.lecturepal.{model,ui,viewmodel,di}` packages have been removed in favor of `com.lecturepal.app.{domain,data,feature}`. **Two legacy top-level locations survive** (not under `com.lecturepal.app.*`): `com.lecturepal.service.{SherpaModelAssets,SherpaModelManager}` (imported by `data/local/SherpaSubtitleDataSource.kt`) and `com.lecturepal.worker.{LectureProcessingWorker,PptCorrectionWorker}` (imported by `LectureSessionManager`, `RecordViewModel`, `LectureApplication`) — don't delete these without relocating them first. `com.lecturepal.LectureApplication` also lives at the root package.

## Build & run

Standard Gradle wrapper on Windows (use `./gradlew` in this bash shell; `gradlew.bat` in cmd):

```bash
./gradlew :app:compileDebugKotlin     # fastest compile check — use this after edits
./gradlew :app:assembleDebug          # debug APK (~363MB — see APK size below)
./gradlew :app:assembleRelease        # R8 + resource shrinking; needs signing config
./gradlew :app:bundleRelease          # AAB — preferred for distribution (per-ABI, ~40MB installed)
./gradlew test                        # JVM unit tests
./gradlew connectedAndroidTest        # instrumented tests (needs device/emulator)
./gradlew :app:testDebugUnitTest --tests "com.lecturepal.app.domain.usecase.AiAnalysisUseCaseTest"  # single class
./gradlew checkSherpaModel            # verifies Sherpa model assets present (runs in preBuild)
```

**Tests:** 17 files / 98 JVM tests in `app/src/test`. The load-bearing ones: `AgentRuntimeTest` (runtime step/budget limits), `AiAnalysisUseCaseTest` (provider wiring), `LectureAgentToolsTest` (tool contracts), `ApiErrorMessageTest` (HTTP code → 中文提示), `LegacySubtitleDirMigrationTest` / `OrphanSessionDirCleanupTest` / `CompositionOutputCleanupTest` (disk cleanup). They run against a stub `android.jar` with `isReturnDefaultValues = true` (`app/build.gradle.kts`), so **`Log`/`Uri` return defaults and `org.json` is a stub that parses nothing** — domain code passes `Map<String, Any?>`, never JSON objects.

The only instrumented test is `LectureDatabaseMigrationTest` (Room `MigrationTestHelper`; 7/7 green on the vivo device 2026-12-18, including the full 4→10 chain). **跑它之前先提醒用户：`connectedAndroidTest` 结束会卸载 app，私有目录的录音 / 原片 / 字幕 / 成片会被清空**（2026-12-18 真机事故，见 #52）。

No custom lint config beyond AGP defaults. There is no `lint` task tuning — `./gradlew :app:lintDebug` works as standard.

**AGP/Gradle are pinned — do not accept Android Studio's AGP upgrade prompt.** AGP 8.7.3 + Gradle 9.9.3 is the verified-working combo. The AS Upgrade Assistant offers 8.13.x, which fails at plugin apply on Gradle ≥9.6 (`InternalProblems` internal API removed). The only future path is a deliberate AGP 8.7.3 → 9.x migration (see `OPTIMIZATION_TODO.md` #13/#14).

**发布签名 / 出包 / 发 GitHub Release 的完整步骤见 `docs/RELEASING.md`。** 三个不能忘的点：keystore（`D:\release发布\android_key\1`）与 `keystore.properties` 都在仓库之外 / `.gitignore` 里，**永不入库**；版本号只在 `app/build.gradle.kts` 顶部 `appVersionCode` / `appVersionName` 改；`./gradlew :app:stageReleaseApk` 出 `app/build/outputs/dist/LecturePal-<版本>.apk`。**第一次把 release 包装到已有 debug 包的手机上必须卸载重装（签名不同），所以先备份 `databases/` + `files/lecture/`。**

**Adding a dependency needs the local proxy running** (`127.0.0.1:7897`); with it off, any new coordinate fails as `Could not resolve` — that is the network, not a typo. `compileDebugKotlin` does not check dependency thresholds; `assembleDebug` does, so a green compile is not proof the dependency landed.

## Sherpa model dependency (hard prerequisite)

The offline ASR model is **not** committed. `app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20` must contain `tokens.txt` + `encoder-epoch-99-avg-1.int8.onnx` + `decoder-epoch-99-avg-1.onnx` + `joiner-epoch-99-avg-1.int8.onnx`. Run `scripts/download_sherpa_model.bat` to fetch it from k2-fsa GitHub releases; **if GitHub direct download stalls (common on CN networks), download the same 4 files from `hf-mirror.com`** (the .bat documents the mirror URLs). `preBuild` depends on `checkSherpaModel` and only *warns* on missing — the build succeeds but the app crashes at first ASR use. If ASR-related work fails, verify the model dir first. Migration details & API reference: `docs/ASR-Sherpa-ONNX-Migration.md`.

## Architecture: the recording → processing pipeline

This is the core flow that spans multiple files and is not obvious from any single one:

1. **RecordScreen / RecordViewModel** → starts `RecordForegroundService` (foregroundServiceType=`microphone`, holds WakeLock) and `RecordFloatButtonService` (overlay, see next section).
2. **`LectureSessionManager`** (`data/manager`, `@Singleton`) is the orchestrator. It owns the session state machine, drives `AudioRecordDataSource` (audio: AudioRecord→MediaCodec AAC→MediaMuxer, 16kHz/mono/16-bit, 1280-byte = 40ms slices) and `CameraXDataSource` (periodic PPT capture + `PerspectiveCorrector`/`PptCorrectionProcessor` via OpenCV). Start/stop are idempotent; stop order is fixed: PPT scheduler → video stop → audio stop → verify → DB → WorkManager enqueue.
3. On stop, a **`LectureProcessingWorker`** (`@HiltWorker`, `worker/`) is enqueued as unique work `lecture_processing_{lectureId}`. Pipeline: validate video → extract audio → ASR (Sherpa-ONNX) → generate subtitles (SRT/VTT) → AI 分析 (`AiAnalysisUseCase.analyzeLecture()`；未配置 Key 记 `SKIPPED_NOT_CONFIGURED`) → auto-compose → update DB. Each component has its own success/failure flag; **failures are degraded, not fatal** — e.g. Sherpa unavailable → `transcriptionState=UNAVAILABLE` but recording stays SUCCESS.
4. Results land in Room (`lecture_sessions`, `capture_images`, `audio_slices`, `subtitles`, `ai_results` tables).

**Recovery on cold start:** `LectureApplication.recoverInterruptedSessions()` re-enqueues sessions stuck in `PENDING`/`IN_PROGRESS`. The DAO query also returns `PROCESSING_FAILED`, and the Kotlin filter drops those on purpose — retrying them would loop forever, so the guard lives in code, not in the SQL. Any change to the processing-status string values must keep `LectureSessionDao.getInterruptedSessions()` `IN(...)` matching exactly — it does prefix-free exact match, so a status like `"PROCESSING"` (vs `"PROCESSING_IN_PROGRESS"`) silently orphans the session forever. This has bitten before.

## 复习能力（2026-12-17 新增，别退化）

录完能看之后，下面这几项是「能拿来复习」的最小集合：

- **字幕编辑**：`LocalAiSummaryUseCase.updateSubtitleText()` 同时改 Room `subtitles` 行**和**会话目录下的 `.srt`/`.vtt` 文件。字幕有两个事实来源——Room 喂 UI、文件喂播放器——只改一边就会「界面改了、播放器还是旧字幕」。
- **跨讲座全文搜索**：`LectureSearchUseCase` 合并三路结果（标题 `LIKE`、字幕 `LIKE`、`ai_results` 的摘要/重点/关键词 `LIKE`）。转义统一走 `data/local/SqlLike.kt` 的 `escapeLike()`，**不要在 DAO 调用点自己拼转义**；AI 查询失败降级为空列表，不让整次搜索失败。
- **Markdown 笔记导出**：`ExportNotesUseCase` + 纯函数 `LectureNotesFormatter`，写 `Download/讲忆/讲忆_<标题>_<时间戳>.md`。没有 AI 结果就省略对应章节（不写占位），字幕与 AI 都为空时直接失败，不产出空文件。
- **点字幕跳视频时刻**：导航路由 `video_player/{lectureId}?path=&sub=&t={startMs}`，播放器在 `STATE_READY` 后 seek 一次。没有成片的会话 `onJumpTo = null`，字幕行退回「点按编辑」。
- **搜索结果定位**：`PlaybackScreen` 里 `LaunchedEffect(initialSubtitleId, subtitles)` 切到「字幕」Tab 并 `scrollToItem`。**只做一次**（`didScrollToHit` 门闩）——否则编辑字幕或处理完成触发重载时，会把用户从别的 Tab 硬拉回来。

## 视频源解析：内部文件优先，相册兜底（2026-12-19 新增，别绕过）

播放页与问答页引用跳转**都不直接拿 `session.videoPath` 播放**，而是先解析：

1. DB 记的路径文件存在且非空 → 用它（文件路径）；
2. 否则按 `lecture_<id8>` 去 `Movies/讲忆` 的 MediaStore 反查（`ScopedStorageDataSource.findAlbumVideoUri`），拿到 `content://` URI；
3. 都没有 → `videoSource = null`，不显示播放入口；若「本来该有文件却没了」则显示「从相册找回视频」入口。

`PlaybackViewModel.resolveVideoSource()` 与 `AiAnalysisViewModel.resolveVideoSource()` 是同一套规则，改一处必须同步另一处（否则「详情页能播、问答页引用点了报错」）。`VideoPlayerViewModel.verifyMedia` / ExoPlayer 两条路径都同时接受文件路径与 `content://`，别再假设 `File(path)` 一定成立。

**相册查询需要读媒体权限**：vivo 的 MediaProvider 不给 MediaStore 行写 `owner_package_name`（实测 NULL），没有 `READ_EXTERNAL_STORAGE`（API ≤32）/ `READ_MEDIA_VIDEO`（33+）时查询会被过滤成 0 行。权限只在用户点「从相册找回视频」时申请，**不要**在启动时弹。

**状态展示同样先问磁盘、再问库表（2026-12-21）**：`audioPath` / `videoPath` 非空 **不代表文件还在**——2026-12-20 那次恢复只带回了 DB 行 + 抓拍图 + 字幕，音频与录像一个没回来，状态卡却写「音频 已生成」。判据只有一处：`domain/model/MediaFiles.kt` 的 `isMediaFileMissing(path)`（空路径 = 从没录到，不算丢失；0 字节空壳算丢失）。详情页（`PlaybackViewModel.isRecordedFileMissing` → `videoFileMissing` / `audioFileMissing` / `videoFromAlbum`）与首页列表（`HomeViewModel.videoMissingIds` → `sessionStatus(session, videoMissing)`）共用它；状态卡、页头胶囊、主按钮文案、合成按钮的可用性都读这些标志，**别再直接判 `session.audioPath.isNotEmpty()`，也别另写 `File(path).exists()`**。`sessionStatus` 里 `videoMissing` 排在「处理失败 / 处理中 / 部分完成」之后——处理失败但录像还在的会话要显示失败原因。首页仍有一条边界：列表不做相册反查（要读媒体权限，首页不申请），只剩相册副本的会话在列表里写「视频丢失」，点进详情页才是「已合成（相册副本）」。

## Overlay services (in-recording stop control)

When recording starts and the overlay permission is granted, `RecordViewModel` starts `RecordFloatButtonService` (`data/service`) — a system-level floating stop button (`TYPE_APPLICATION_OVERLAY`, draggable, edge-snapping). Tapping it does **not** stop recording; it starts `ControlPanelService` (`ACTION_TOGGLE`) which shows a bottom panel with duration + a big stop button that calls `LectureSessionManager.stopRecording()`. Both services auto-dismiss by collecting `LectureSessionManager.sessionState` and stopping themselves when it leaves `RECORDING` — this covers normal stop, failure, and user exit in one place, so don't add per-callsite dismiss logic.

`SYSTEM_ALERT_WINDOW` is a **special permission** — it cannot be requested via the runtime dialog; `RecordScreen` guides the user to `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` before first recording, and on return re-requests camera/mic permissions. **Deliberate fallback:** when overlay permission is denied, `RecordScreen` keeps its Compose stop button (normally removed once the overlay panel takes over) — recording must always be stoppable. Both services also defensively check `Settings.canDrawOverlays` before `addView` to avoid `BadTokenException`. These are plain (non-foreground) Services — process lifetime is guaranteed by `RecordForegroundService`, so they need no notification of their own.

## Critical invariants (do not break these)

- **Room migrations are mandatory.** `LectureDatabase` is at `version = 10` with `ALL_MIGRATIONS` covering 1→10. `AppGlobalModule` intentionally does **not** use `fallbackToDestructiveMigration()` (only `...OnDowngrade`). Adding/modifying an entity field requires: (a) a new `MIGRATION_N_N+1` with the matching `ALTER TABLE`, (b) bump `version`, (c) verify the exported schema JSON in `app/schemas/com.lecturepal.app.data.local.LectureDatabase/{N}.json` matches column-for-column — Room's `onOpen` integrity check will throw `IllegalStateException` on mismatch. Migration tests live in `androidTest` (uses `MigrationTestHelper` reading schemas from `androidTest.assets`). **2026-12-15 真机迁移测试固化的三条规则**:实体非空列的 `ALTER TABLE ADD COLUMN` 必须写 `NOT NULL DEFAULT`(可空性比对严格);迁移 SQL 的 `DEFAULT` 字面量必须与实体 `@ColumnInfo(defaultValue)` 一致(Kotlin 构造默认值不进 schema,不算数);迁移里建的索引必须在实体 `indices` 里同步声明,否则新装库缺索引。**删实体同样必须配迁移**(删表改变 identityHash),见 `MIGRATION_9_10`。
- **WorkManager is manually initialized** in `LectureApplication.onCreate()` (the default `WorkManagerInitializer` ContentProvider is removed in the manifest) because the ContentProvider runs before Hilt injects `HiltWorkerFactory`. Do not re-enable the default initializer.
- **`foregroundServiceType` on services is required, not optional** under targetSdk 35: `RecordForegroundService`=microphone, `ComposeForegroundService`=mediaPlayback. Removing them causes `SecurityException` on Android 14+.
- **Overlay windows use `FLAG_NOT_FOCUSABLE`** (`RecordFloatButtonService`/`ControlPanelService`). Removing it makes the overlay steal focus from the app behind it (breaks keyboards, back key). Drag-vs-click discrimination uses `ViewConfiguration.scaledTouchSlop` — don't replace with a fixed pixel threshold.
- **新建讲座的默认标题必须带日期时间**（`domain/model/DefaultLectureTitle.kt`，形如 `12月18日 15:00 的讲座`），不要再写死「未命名讲座」——录几场后首页一列同名行无法区分（2026-12-19 用户反馈）。历史占位标题由 `LegacyTitleRename` 在启动期一次性改名：只匹配**正好等于**占位串的行，走 `updateTitle` 定向 UPDATE，幂等。
- **`AiAnalysisUseCase.executeAnalysis()` 必须回写 `aiState`**：成功写 `SUCCESS`、异常写 `FAILED`。只写 `summaryText` 会让详情页「处理状态」永远停在录制收尾时的 `SKIPPED_NOT_CONFIGURED`，出现「显示未配置、正下方却是完整摘要」的矛盾（2026-12-19 真机发现）。UI 侧另有一层兜底：`summaryText` 非空就按「已完成」展示。

## Storage layout

All media is written under `context.filesDir/lecture/{lectureId}/` — audio `.aac`, raw captures `.jpg`, corrected images in `corrected/`, subtitles, composed video. `ScopedStorageDataSource` owns this layout. **Never use `cacheDir`** for anything that must survive the session — Android may evict it mid-processing.

Corrected images used to land in a *shared* `files/lecture/corrected/` (the path stepped one level too far up), so deleting a session never cleaned them. They now live in `files/lecture/{lectureId}/corrected/`; `LegacyCorrectedDirMigration` moves the old files and rewrites the absolute `capture_images.correctedImagePath` values on first launch. Keep that call **before** worker recovery in `LectureApplication` — composing and playback read the absolute path straight from the DB, so a half-migrated state is a dead link.

**启动期三个磁盘维护任务，顺序不能乱**（`LectureApplication.recoverInterruptedSessions()` 里依次调用，都在 Worker 恢复之前）：
1. `LegacyCorrectedDirMigration` —— 搬矫正图（见上）。
2. `LegacySubtitleDirMigration` —— 旧 Worker 把 SRT/VTT 写在共享的 `files/subtitles/`（文件名只带 lectureId 前 8 位），删课清不掉。这个类把文件搬进 `files/lecture/{lectureId}/subtitles.{srt,vtt}` 并**只**更新 `subtitleSrtPath`/`subtitleVttPath` 两列，然后删掉旧目录里没人引用的残留。
3. `OrphanSessionDirCleanup` —— 回收「有目录、没 DB 行」的 `files/lecture/{id}/`（#28 修复前的历史遗留）。安全约束：查不到 DB 就不动、跳过 `corrected/`、只删静默 ≥1 小时的目录（录制中目录 `lastModified` 一直在变）。
另外 `deleteSessionWithFiles()` 会**额外**按 DB 里记的绝对路径删一次会话目录之外的字幕文件 —— 迁移没跑成时也不漏。这三处任何一处被删掉，都会回到「删了课存储不降」。

Gallery export: corrected images → `Pictures/讲忆` (`CorrectedImageGallerySaver`); composed video → `Movies/讲忆`, filename prefix `讲忆_` (`copyVideoToPublicAlbum`); the Downloads fallback goes to `Download/讲忆`. `MediaStoreManager`（写根目录 `Pictures`/`Music`，违反命名约定）与整个 `app_config` 表已于 2026-12-17 删除：Room 升 v10 + `MIGRATION_9_10` 里 `DROP TABLE app_config`（删实体必然改变 identityHash，不配迁移老库就打不开）。别再把导出逻辑往「根相册目录」写。

## AI providers

`AiProvider` interface with **14 implementations** (2026-12-22 批量接入，`data/ai/`）：国产 11 家
`SenseNovaProvider` / `DeepSeekProvider` / `QwenProvider` / `ZhipuProvider` / `MoonshotProvider`（Kimi）/
`DoubaoProvider` / `ErnieProvider`（千帆）/ `HunyuanProvider` / `SparkProvider` / `MiniMaxProvider` /
`SiliconFlowProvider`，海外 3 家 `OpenAiProvider` / `ClaudeAiProvider` / `GeminiAiProvider`。
Selected via `AiProviderType` enum（**枚举顺序＝UI 顺序＝多 Key 同时存在时的优先级：国产在前、海外在后**）。
API keys are stored encrypted via `EncryptedPrefsManager` — **Android Keystore AES/GCM for the values, plain `SharedPreferences` for persistence** (migrated off the EOL `androidx.security.crypto`; that AAR stays on the classpath only for the one-shot legacy migration) — not in Room. The `INTERNET` permission is required and present (its absence once caused every provider request to throw `UnknownHostException`).

**厂商选择只有一个入口：`data/ai/AiProviderRegistry`（2026-12-22 加）。** 每个 Provider 通过
`di/AiProviderModule` 的 `@Binds @IntoSet` 汇进 `Set<AiProvider>`，Registry 按枚举顺序排列、
按设置页保存的 `getCurrentProvider()` 优先选当前厂商（**此前只按固定顺序找，用户同时存了 OpenAI 与
商汤 Key 时会「设置页选商汤、实际发去 OpenAI」**），全未配置才回退 `OPEN_AI`。
`AiAnalysisUseCase` 与 `OpenAiAgentLlmClient` 都只读 Registry，**不要再在任何 UseCase 里写
provider 的 when 分支或优先级列表**——旧代码接一家要改四处，漏改就是「已配置却提示未配置」。

**新增一家厂商的完整步骤（缺一不可）：** ① `AiProviderType` 加枚举（`region` / `defaultModel` /
`defaultBaseUrl` / `isOpenAiCompatible`，标 `isImplemented=true`）；② 写一个继承
`OpenAiCompatibleProvider` 的类，只给出 `type` 与 `defaultEndpoint`；③ 在 `di/AiProviderModule`
加一行 `@Binds @IntoSet`；④ 在 `feature/ui/components/ProviderLogo.kt` 补 Logo 映射（可选，
缺了会退回通用图标）。**单测 `AiProviderTypeTest` 会检查默认模型/HTTPS 地址/国产在前，漏填直接红。**

**Logo 用官方图形，不要自己画（2026-12-22 用户要求）**：`res/drawable/ic_provider_*.xml` 是
`VectorDrawable`，路径取自 **LobeHub Icons（MIT）** 的品牌 SVG，用脚本原样转格式、未重绘；
统一用 `LocalContentColor` 着色，不引入品牌色（保持学院笔记本色板）。OpenAI / Claude / Gemini /
DeepSeek / 通义 / 智谱 / Kimi / 豆包 / 文心 / 混元 / 星火 / MiniMax / 硅基流动 / 商汤 都有资源。

**`OpenAiCompatibleProvider` 是 OpenAI 兼容协议的基类（2026-12-19 抽出）：** `OpenAiProvider`、`SenseNovaProvider`
以及全部国产厂商都只继承它，各自给出 `type` 与 `defaultEndpoint`。基类会优先用设置页保存的 Base URL
（`EncryptedPrefsManager.getBaseUrl`，用户填 `https://xxx/v1` 或完整 endpoint 都行），再拼接 `/chat/completions`。
接国内厂商基本都是这套协议，照抄 `SenseNovaProvider` 即可。

**Provider 装配方式（曾踩坑，勿回退）：** 所有 Provider 都是 `@Inject constructor(EncryptedPrefsManager)`，
`apiKey` 与 `model` 都是实时从 `EncryptedPrefsManager` 读取的 getter，**没有内存 `configure()` 方法、没有可变 `var`**。
这是修复两个旧 Bug 的结果——(1) 此前 `configure(key)` 只设内存变量，杀进程后 `isConfigured` 立即变 false
（设置页明明显示已配好却提示"请先配置"）；(2) 设置页保存的 model 从不被 Provider 读取，用户改模型名根本不生效。
现在 key/model 只存在 `EncryptedPrefsManager` 一处，保存即生效、冷启动自动恢复，**不要再在
`LectureApplication.onCreate()` 加恢复逻辑**（getter 实时读盘，无需预热）。

**国产厂商默认值（2026-12-22 按官方文档核对，用户可在设置页覆盖）：**

| 厂商 | Base URL | 默认模型 | 备注 |
|---|---|---|---|
| 商汤日日新 | `token.sensenova.cn/v1` | `sensenova-6.8-flash-lite` | 公测免费；另一套 `api.sensenova.cn` 需改 Base URL |
| DeepSeek | `api.deepseek.com/v1` | `deepseek-chat` | `deepseek-reasoner` 是思考模式，更慢更贵 |
| 通义千问 | `dashscope.aliyuncs.com/compatible-mode/v1` | `qwen-plus` | 国内站/新加坡站 Key 不通用 |
| 智谱 GLM | `open.bigmodel.cn/api/paas/v4` | `glm-4.6` | `glm-4-flash` 有免费额度 |
| Kimi | `api.moonshot.cn/v1` | `kimi-k3` | K2 系列 2026 年底下线，别再用 `moonshot-v1-*` |
| 豆包 | `ark.cn-beijing.volces.com/api/v3` | `doubao-seed-2.1-pro` | 模型名可填接入点 `ep-…` |
| 文心一言 | `qianfan.baidubce.com/v2` | `ernie-4.5-turbo-128k` | v2 才是 OpenAI 兼容入口 |
| 腾讯混元 | `api.hunyuan.cloud.tencent.com/v1` | `hunyuan-turbos-latest` | |
| 讯飞星火 | `spark-api-open.xf-yun.com/v1` | `4.0Ultra` | Key 填 APIPassword，不是 APPID |
| MiniMax | `api.minimaxi.com/v1` | `MiniMax-M2.7` | 国际站是 `api.minimax.io` |
| 硅基流动 | `api.siliconflow.cn/v1` | `Qwen/Qwen3-8B` | 模型名必须带厂商前缀，否则 404 |
| 百川 | — | — | `isImplemented=false`，只保留枚举避免老配置读不出来 |

`AiProviderType` 枚举现在 15 个值（14 已实现 + 百川未实现）。**UI 下拉一律用
`AiProviderType.implemented`，按 `region` 分「国内厂商 / 海外厂商」两段**（2026-12-22）；
未实现的百川只保留枚举，`AiProviderRegistry.provider()` 对它返回 `null`，配置入口会提示「暂未实现」。
此前未实现的厂商会被误映射到 `openAiProvider`（用户选"DeepSeek"实际存的是 OpenAI 的 key、
发的是 OpenAI 的地址），现已杜绝，单测 `AiAnalysisUseCaseTest` 锁着这条。
`isOpenAiCompatible=false` 的只有 Claude / Gemini：它们走原生协议，「问这节课」退回单轮问答
（`AgentQaUseCase` 读这个标志，别再写死枚举值）；其余厂商自动获得工具调用能力。

## Agent 问答（2026-12-19 新增，P0 单讲座问答）

「问这节课」不再是「检索一次 + 生成一次」，而是模型自己决定调用哪些工具。
设计稿见 `docs/AGENT-ARCHITECTURE.md`，P0 只落地只读工具。

- **分层**：`domain/agent` 是协议无关的运行时（`AgentTool` / `AgentMessage` /
  `AgentRuntime` / `AgentEvent`），`data/ai/OpenAiAgentLlmClient` 是 OpenAI 兼容的
  function calling 适配器，`domain/usecase/AgentQaUseCase` 负责选厂商与降级。
  **domain 层不碰 `org.json`**（JVM 单测里 android.jar 的 org.json 是空壳，
  一调用就抛 "not mocked"），参数一律用 `Map<String, Any?>`，schema 用 JSON 字符串。
- **运行时约束写在代码里，不写在 Prompt 里**：`maxSteps=5`、`maxToolCalls=8`、
  工具异常回灌给模型（让它自己纠正参数）而不终止、空回答判定失败。
  这些路径由 `AgentRuntimeTest` 用 FakeLlmClient 锁定，**别把约束改成靠模型自觉**。
- **预算 / 步数用尽先「收尾」再判失败**（2026-12-19 真机发现）：商汤 6.8 一轮
  会并行返回 3 个 `tool_calls`，两轮就吃光 8 次预算，原先直接报「超出预算」——
  其实模型已经查到资料了。现在超限时改为发一条 `tool_choice="none"` 的请求
  逼它用现有资料作答，只有收尾也是空回答才判失败。同时请求里固定
  `parallel_tool_calls=false`（串行执行也让 UI 轨迹行不会乱序）。
- **商汤关思考模式**：`sensenova-6.8-flash-lite` 默认 `reasoning_effort=high`，
  先花几千 token 想一遍；讲座问答是检索型任务，请求里显式发 `reasoning_effort=none`。
- **三个只读工具**（`LectureAgentTools`）：`search_subtitles`（中文二元组召回，
  单字查询退化为包含匹配）、`get_transcript`（按时间区间读原文，带 `maxChars`）、
  `get_lecture_meta`。写工具（导出、改名、删除）要配 UI 确认，尚未接入。
- **引用**：回答里写 `[MM:SS]`，`AgentCitations` 抽出来变成可点的 chip，点一下走
  已有的 `video_player/{id}?path=&sub=&t=` 跳到那一秒；没有视频的会话 chip 不可点。
- **多轮追问**（2026-12-21）：`AgentRuntime.run(question, history)` 接受本场此前已完成的
  问答，回放成 `user/assistant` 消息对；裁剪只在 `domain/agent/AgentHistory.trim()` 一处
  （最近 6 轮 + 4000 字符，超了从最旧的整轮丢，单轮超预算截断答案但保留问题）。
  **只回放「问题 + 最终回答」，不回放 `tool_calls` / 工具结果**——旧检索结果再带一遍，
  模型会把它当成新证据。`AiQA.isError` 标记失败气泡（"问答失败: …"），
  ViewModel 收集历史时过滤掉；Claude / Gemini 的降级路径把历史以纯文本前缀并进 context。
  **落盘（2026-12-21）**：`data/local/QaHistoryStore` 把**成功**的问答写进
  `files/lecture/{id}/qa_history.json`（最多 50 条、原子写、解析失败当没有），
  退出详情页再回来还能接着问；问答 Tab 顶部有「清空对话记录」。
  注意 `ScopedStorageDataSource.getLectureDirPath(createIfMissing = false)`——
  打开问答页读历史**不该**在磁盘上留一个空的会话目录。
- **降级**：Claude / Gemini 不是 OpenAI 兼容协议，`AgentQaUseCase` 对它们退回原来的
  单轮问答（能用、但没有工具轨迹）。要补，需给两家各写一个 `AgentLlmClient`。
- **入口页**（2026-12-19）：底部导航的「问答」打开 `feature/ui/agent/AgentHubScreen`
  —— 只做「挑一节课 → 进单讲座问答」，**没有全局聊天框**。全局问答要等 P1 的跨讲座
  工具；现在放一个只能问单场的聊天框等于骗人。

## UI 设计语言（学院笔记本，勿回退）

`LecturePalTheme` 使用一套刻意设计的「学院笔记本」色板，**不是** Material 默认紫 `#6200EE` + 青 `#03DAC6` 模板色：暖纸底 `#FAF7F2`、墨蓝主色 `#2E5C8A`、陶土副色 `#B8704F`、鼠尾草绿点缀 `#5C7A52`。深色模式是**手工调校、不是简单反相**（主色提亮、容器色加深，保持暖调不偏冷）。

- **`dynamicColor = false` 是默认**：Material You 动态取色会被壁纸色覆盖、破坏这套品牌色，不要默认打开（`LecturePalTheme` 保留参数供将来做「跟随壁纸」开关）。
- **不引入字体资产**：主题只用系统字体族，靠字重/行高/字距微调营造排版感。这是有意取舍（APK 已 363MB），不是疏漏。
- 界面改动应沿用 `MaterialTheme.colorScheme.{primary,secondary,tertiary,...}` 语义色，**不要硬编码新的 hex**；卡片「装订脊」色条、状态胶囊、呼吸红点等细节风格见 `HomeScreen`/`RecordScreen` 注释。
- **LLM 回答一律走 `components/MarkdownText.kt`**（2026-12-19）：模型输出的是 Markdown，
  直接 `Text()` 会把 `**标题**` 原样显示成星号（真机截图踩过）。它只实现
  标题 / 加粗 / 列表 / 引用 / 分隔线 / 行内代码，解析函数 `parseMarkdownBlocks`
  是纯函数；不要为此引完整 Markdown 库。
- **系统 overlay 是 Compose 管不到的唯一例外**：`RecordFloatButtonService` / `ControlPanelService` 用裸 View 绘制，颜色统一收在 `res/values/colors.xml` 的 `overlay_*`（卡片半透明墨底、停止暖红、次要文字），不要再往 Kotlin 里写 `Color.parseColor("#...")`。这两处是录制期唯一的停止入口，改成 ComposeView 需要自建 Lifecycle/SavedStateRegistryOwner，风险（面板空白 = 停不下来）大于收益，保持 View 实现。
- **底部导航栏是自绘的，别换回 M3 `NavigationBar`**（2026-12-19）：一级页三个
  —— 讲座 / 问答 / 设置，录制仍是首页 FAB（它不是一级页）。`AppNavigation.kt` 里的
  `LectureBottomBar` 高 64dp（M3 默认 80dp，用户嫌高；`Modifier.height(64.dp)` 压
  `NavigationBar` 会把标签切掉，因为指示块+图标的垂直间距写死在 `NavigationBarItem`
  里）。选中态 = 实心图标 + 主色 + 52×28 的淡主色圆角指示块，未选中 = 线框图标，
  这是 iOS / 主流 Android App 的通行做法。
- **内层页面不要再算系统栏 inset**：`AppNavigation` 的外层 `Scaffold` 已经扣过
  （bottomBar 自带 `navigationBarsPadding`）。`SettingsScreen` / `SearchScreen` 的
  内层 `Scaffold` 必须写 `contentWindowInsets = WindowInsets(0)`，否则内容与导航栏
  之间会空出一条 48dp 的缝（2026-12-19 真机发现，用户描述为「挡住一部分」）。
- **首页列表的删除入口有三条**（2026-12-19）：左滑（`SwipeToDismissBox`，滑过阈值
  只弹确认框、`confirmValueChange` 返回 false 让行弹回去）、长按进多选模式
  （`selectedIds` 非空即选择模式，`BackHandler` 先退选择）、以及原来的三点菜单。
  多选删除逐条走 `LectureManageUseCase.deleteSession`，**不要**另写批量 SQL——
  删课还要清目录、矫正图、字幕和 `ai_results`，复制一份只会多一个「删了课存储不降」。
- 若有人想改回 Material 默认紫、加字体资产或默认打开动态取色，先读下面「Known issues / contracts」里的 APK size 再动手。

## Known issues / contracts

- **`OPTIMIZATION_TODO.md` is the live roadmap** (59 items, ✅/🔧/⬜ per entry, with 待真机 notes and history). Read it before proposing work; don't restate its entries here.
- **Behaviour contracts — don't regress these:**
  - The worker's AI step calls `AiAnalysisUseCase.analyzeLecture()`; **not configured ⇒ `SKIPPED_NOT_CONFIGURED`, never "success"**. The subtitle-join `LocalAiSummaryUseCase.generateSummary` was deleted on purpose — nothing may masquerade as an AI summary.
  - Renaming a lecture goes through `LectureSessionDao.updateTitle` (targeted UPDATE). Never `getSessionById → copy(title) → saveSession` — that overwrites concurrent `videoPath`/progress writes.
  - `LectureRepoImpl.deleteSession()` deletes files too (it delegates to `deleteSessionWithFiles`, which also clears `ai_results` — that table has no FK).
  - `RecordViewModel` observes `LectureSessionManager.sessionState`, so a stop initiated by the floating panel (which bypasses the ViewModel) still finalises the UI and schedules the Worker.
  - Pass 1 of composition writes `slideshow_<ts>.mp4`; only the camera recording may use the `video_` prefix (`findRawVideoPath` picks the largest `video_*`). **`final_` 和 `slideshow_` 都是「合成产物」，判据只有 `LectureSession.isCompositionOutputName` 一处**（`isComposedVideo` 与旧成片清理 `ScopedStorageDataSource.isStaleCompositionOutput` 都调它）：没有字幕时 Pass 2 不跑，`finalPath` 就是 Pass 1 的 `slideshow_*.mp4`——只认 `final_` 会让清理漏删（2026-12-18 真机同一目录堆三份），也会让详情页对着能播的成片写「待合成」、旁边却是「音频 已生成」（2026-12-21 修）。
  - **Provider 报错统一走 `data/ai/ApiErrors.kt`**（2026-12-19）：`apiErrorMessage(provider, code, body)` 把 HTTP 码翻成中文可执行提示并附截断的服务端 message。新增 Provider 必须调用它，别再抛裸 `HTTP 401`。
- **APK size:** debug APK 363MB (347 MiB) — 2 ABIs of `.so` (arm64-v8a 59.6MB + armeabi-v7a 40.7MB, OpenCV + Sherpa-ONNX + CameraX image_processing) plus ~190MB of Sherpa assets. `android.ndk.abiFilters` **does** work on AGP 8.7 (measured 2026-12-17; the old "AGP removed it" comment was wrong). Release should still ship as an **AAB** (`bundleRelease`) so bundletool delivers the per-device ABI (~40MB installed).

## Verifying on the real device (vivo V2057A, Android 10 / API 29)

- **This device only persists E-level logcat for apps.** `Log.i`/`Log.d` never reach the main buffer, so "I see no logs" does not mean the code didn't run. Don't design verification steps around log output, and don't resize the logd buffer (`logcat -G 16M` made it strictly worse; the device default is 1M).
- **Verify against the DB and the artifacts instead.** Pull `databases/lecture_pal_db` **and** `-wal` (row data lives in the WAL — a lone `.db` is a 4KB shell) and query it with Python `sqlite3`; inspect `files/lecture/{id}/`; use `ffprobe` on the composed video and extract frames to measure black bars.
- **`adb exec-out run-as com.lecturepal.app cat` needs paths relative to the app data dir** (`files/lecture/...`, `databases/...`). Absolute `/data/user/0/com.lecturepal.app/...` paths return a 142-byte error. Always use `exec-out`, never `shell cat` — the latter corrupts binaries via CRLF translation.
- **Run `adb shell am force-stop com.lecturepal.app` before a regression recording.** A killed process leaves `recordingState=RECORDING_IN_PROGRESS` in the DB (cold start does not self-heal it) and can leave the floating overlay on screen.
- **Never uninstall the app to "clean up".** Uninstalling wipes `databases/` and `files/lecture/` — the user's recordings, subtitles and composed videos are gone (only album copies survive; this cost a full restore on 2026-12-18). Update with `adb install -r`; the vivo interceptor page needs 已了解风险检测结果 → 继续安装.
- **The vivo USB install dialog times out almost immediately** — a ~363MB debug APK can still be rejected (`INSTALL_FAILED_ABORTED`) unless "USB 安装" is enabled in developer options or someone taps it on screen. `connectedAndroidTest` uninstalls both APKs when it finishes.
- `.idea/.name` is untracked and **must never be committed**.

## Code conventions

- **注释按企业级规范书写（2026-12-22 全量清理，勿回退）**，依据 Google Android Kotlin Style Guide 与《阿里巴巴 Java 开发手册》注释规约：
  - 类、接口、公开方法与公开属性用 `/** */` KDoc；方法体内用 `//` 单独成行写在被注释语句上方，不写行尾注释。
  - KDoc 首行是一句话摘要（名词/动词短语），不以「这是一个…」「本方法返回…」开头；`@param` / `@return` 仅在描述较长、塞不进正文时使用。
  - 注释解释**约束与原因**，不复述代码做了什么。约束用陈述句（「必须…，否则…」），不用第二人称祈使句（「别…」「记得…」），不写反问式小标题（「为什么…：」）。
  - **不使用 emoji 标记**（🔴 / ⚠️ / ✅）、**不使用加粗 `**…**`**、**不在注释里写变更日期**（`（2026-12-22 加）`）。缺陷历史归 commit message；注释里最多保留一句「旧实现 X，导致 Y」，必要时附 issue 号（`#52`）或回归用例名（`MathTextTest`）。
  - 中文注释，专有名词与 API 名保持英文原文；单行 ≤ 100 字符。
  - 已用脚本对 `app/src/main` 与测试源码做过一轮清理（emoji、加粗、日期、反问式标题、第二人称），新增注释照此办理。
- ProGuard (`app/proguard-rules.pro`) keeps OpenCV/Sherpa-ONNX/MediaCodec classes intact due to JNI reflection — release minify uses `proguard-android.txt` (not `-optimize`) deliberately to avoid breaking JNI. Don't switch to aggressive optimization without testing native calls.

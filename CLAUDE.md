# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## What this is

**应用中文名是「讲忆」，英文名保持 LecturePal**（用户 2026-12-15 确认）：`strings.xml` 的 `app_name`、首页大标题、设置页关于信息、导出目录 `Pictures/讲忆`、`Music/讲忆`、相册文件名前缀用中文名；首页副标题仍是「LecturePal · 我的课堂笔记」，包名 `com.lecturepal.app`、类名、日志 TAG、主题名 `Theme.LecturePal` 也保持英文，**不要跟着改成中文**。

LecturePal is an Android app that records a lecture (audio + periodic PPT captures via CameraX), runs offline ASR (Sherpa-ONNX) to build subtitles, optionally generates an AI summary, and composes a final video with subtitles overlaid (Media3 Transformer). Single-Activity + Jetpack Compose, clean architecture (domain/data/feature layers), Hilt DI, Room v8, WorkManager for post-recording processing. minSdk 29 / targetSdk 35, Kotlin 2.2, Java 17.

The project was migrated from a HarmonyOS/ArkTS codebase and the migration is essentially complete; the old `com.lecturepal.{model,ui,viewmodel,di}` packages have been removed in favor of `com.lecturepal.app.{domain,data,feature}`. **Two legacy top-level locations survive** (not under `com.lecturepal.app.*`): `com.lecturepal.service.{SherpaModelAssets,SherpaModelManager}` (imported by `data/local/SherpaSubtitleDataSource.kt` and `data/local/SubtitleGenerator.kt`) and `com.lecturepal.worker.{LectureProcessingWorker,PptCorrectionWorker}` (imported by `LectureSessionManager`, `RecordViewModel`, `LectureApplication`) — don't delete these without relocating them first. `com.lecturepal.LectureApplication` also lives at the root package.

## Build & run

Standard Gradle wrapper on Windows (use `./gradlew` in this bash shell; `gradlew.bat` in cmd):

```bash
./gradlew :app:assembleDebug          # debug APK (~253MB — see APK size below)
./gradlew :app:assembleRelease        # R8 + resource shrinking; needs signing config
./gradlew :app:bundleRelease          # AAB — preferred for distribution (per-ABI, ~40MB installed)
./gradlew test                        # JVM unit tests
./gradlew connectedAndroidTest       # instrumented tests (needs device/emulator)
./gradlew :app:testDebugUnitTest --tests "com.lecturepal.SomeClass"   # single test class
./gradlew checkSherpaModel            # verifies Sherpa model assets present (runs in preBuild)
```

No custom lint config beyond AGP defaults. There is no `lint` task tuning — `./gradlew :app:lintDebug` works as standard.

**AGP/Gradle are pinned — do not accept Android Studio's AGP upgrade prompt.** AGP 8.7.3 + Gradle 9.9.3 is the verified-working combo. The AS Upgrade Assistant offers 8.13.x, which fails at plugin apply on Gradle ≥9.6 (`InternalProblems` internal API removed). The only future path is a deliberate AGP 8.7.3 → 9.x migration (see `OPTIMIZATION_TODO.md` #13/#14).

## Sherpa model dependency (hard prerequisite)

The offline ASR model is **not** committed. `app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20` must contain `tokens.txt` + `encoder-epoch-99-avg-1.int8.onnx` + `decoder-epoch-99-avg-1.onnx` + `joiner-epoch-99-avg-1.int8.onnx`. Run `scripts/download_sherpa_model.bat` to fetch it from k2-fsa GitHub releases; **if GitHub direct download stalls (common on CN networks), download the same 4 files from `hf-mirror.com`** (the .bat documents the mirror URLs). `preBuild` depends on `checkSherpaModel` and only *warns* on missing — the build succeeds but the app crashes at first ASR use. If ASR-related work fails, verify the model dir first. Migration details & API reference: `docs/ASR-Sherpa-ONNX-Migration.md`.

## Architecture: the recording → processing pipeline

This is the core flow that spans multiple files and is not obvious from any single one:

1. **RecordScreen / RecordViewModel** → starts `RecordForegroundService` (foregroundServiceType=`microphone`, holds WakeLock) and `RecordFloatButtonService` (overlay, see next section).
2. **`LectureSessionManager`** (`data/manager`, `@Singleton`) is the orchestrator. It owns the session state machine, drives `AudioRecordDataSource` (audio: AudioRecord→MediaCodec AAC→MediaMuxer, 16kHz/mono/16-bit, 1280-byte = 40ms slices) and `CameraXDataSource` (periodic PPT capture + `PerspectiveCorrector`/`PptCorrectionProcessor` via OpenCV). Start/stop are idempotent; stop order is fixed: PPT scheduler → video stop → audio stop → verify → DB → WorkManager enqueue.
3. On stop, a **`LectureProcessingWorker`** (`@HiltWorker`, `worker/`) is enqueued as unique work `lecture_processing_{lectureId}`. Pipeline: validate video → extract audio → ASR (Sherpa-ONNX) → generate subtitles (SRT/VTT) → AI summary → update DB. Each component has its own success/failure flag; **failures are degraded, not fatal** — e.g. Sherpa unavailable → `transcriptionState=UNAVAILABLE` but recording stays SUCCESS.
4. Results land in Room (`lecture_sessions`, `capture_images`, `audio_slices`, `subtitles`, `ai_results`, `app_config` tables).

**Recovery on cold start:** `LectureApplication.onCreate()` queries for sessions stuck in `PENDING`/`IN_PROGRESS` and re-enqueues their workers (FAILED sessions are deliberately *not* retried, to avoid infinite loops). Any change to the processing-status string values must keep `LectureSessionDao.getInterruptedSessions()` SQL `IN(...)` matching exactly — it does prefix-free exact match, so a status like `"PROCESSING"` (vs `"PROCESSING_IN_PROGRESS"`) silently orphans the session forever. This has bitten before.

## Overlay services (in-recording stop control)

When recording starts and the overlay permission is granted, `RecordViewModel` starts `RecordFloatButtonService` (`data/service`) — a system-level floating stop button (`TYPE_APPLICATION_OVERLAY`, draggable, edge-snapping). Tapping it does **not** stop recording; it starts `ControlPanelService` (`ACTION_TOGGLE`) which shows a bottom panel with duration + a big stop button that calls `LectureSessionManager.stopRecording()`. Both services auto-dismiss by collecting `LectureSessionManager.sessionState` and stopping themselves when it leaves `RECORDING` — this covers normal stop, failure, and user exit in one place, so don't add per-callsite dismiss logic.

`SYSTEM_ALERT_WINDOW` is a **special permission** — it cannot be requested via the runtime dialog; `RecordScreen` guides the user to `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` before first recording, and on return re-requests camera/mic permissions. **Deliberate fallback:** when overlay permission is denied, `RecordScreen` keeps its Compose stop button (normally removed once the overlay panel takes over) — recording must always be stoppable. Both services also defensively check `Settings.canDrawOverlays` before `addView` to avoid `BadTokenException`. These are plain (non-foreground) Services — process lifetime is guaranteed by `RecordForegroundService`, so they need no notification of their own.

## Critical invariants (do not break these)

- **Room migrations are mandatory.** `LectureDatabase` is at `version = 9` with `ALL_MIGRATIONS` covering 1→9. `AppGlobalModule` intentionally does **not** use `fallbackToDestructiveMigration()` (only `...OnDowngrade`). Adding/modifying an entity field requires: (a) a new `MIGRATION_N_N+1` with the matching `ALTER TABLE`, (b) bump `version`, (c) verify the exported schema JSON in `app/schemas/com.lecturepal.app.data.local.LectureDatabase/{N}.json` matches column-for-column — Room's `onOpen` integrity check will throw `IllegalStateException` on mismatch. Migration tests live in `androidTest` (uses `MigrationTestHelper` reading schemas from `androidTest.assets`). **2026-12-15 真机迁移测试固化的三条规则**:实体非空列的 `ALTER TABLE ADD COLUMN` 必须写 `NOT NULL DEFAULT`(可空性比对严格);迁移 SQL 的 `DEFAULT` 字面量必须与实体 `@ColumnInfo(defaultValue)` 一致(Kotlin 构造默认值不进 schema,不算数);迁移里建的索引必须在实体 `indices` 里同步声明,否则新装库缺索引。
- **WorkManager is manually initialized** in `LectureApplication.onCreate()` (the default `WorkManagerInitializer` ContentProvider is removed in the manifest) because the ContentProvider runs before Hilt injects `HiltWorkerFactory`. Do not re-enable the default initializer.
- **`foregroundServiceType` on services is required, not optional** under targetSdk 35: `RecordForegroundService`=microphone, `ComposeForegroundService`=mediaPlayback. Removing them causes `SecurityException` on Android 14+.
- **`debug-android10-crash.md` is stale and wrong.** Its own header says so. It claims permissions/`foregroundServiceType` were removed and that DI was switched to Koin — none of that is true (project uses Hilt, manifest keeps the permissions). Do not make architecture decisions based on it.
- **Overlay windows use `FLAG_NOT_FOCUSABLE`** (`RecordFloatButtonService`/`ControlPanelService`). Removing it makes the overlay steal focus from the app behind it (breaks keyboards, back key). Drag-vs-click discrimination uses `ViewConfiguration.scaledTouchSlop` — don't replace with a fixed pixel threshold.

## Storage layout

All media is written under `context.filesDir/lecture/{lectureId}/` (audio `.aac`, image `.jpg`, corrected images, subtitles, composed video). `ScopedStorageDataSource` owns this. **Never use `cacheDir`** for anything that must survive the session — Android may evict it mid-processing. `MediaStoreManager` handles optional gallery export (controlled by `app_config.autoSaveAlbum`).

## AI providers

`AiProvider` interface with three implementations: `OpenAiProvider`, `ClaudeAiProvider`, `GeminiAiProvider` (`data/ai/`). Selected via `AiProviderType` enum. API keys are stored encrypted via `EncryptedPrefsManager` (androidx.security.crypto) — not in `app_config` Room table. The `INTERNET` permission is required and present (its absence once caused every provider request to throw `UnknownHostException`).

**Provider 装配方式（曾踩坑，勿回退）：** 三个 Provider 都是 `@Inject constructor(EncryptedPrefsManager)`，`apiKey` 与 `model` 都是实时从 `EncryptedPrefsManager` 读取的 getter，**没有内存 `configure()` 方法、没有可变 `var`**。这是修复两个旧 Bug 的结果——(1) 此前 `configure(key)` 只设内存变量，杀进程后 `isConfigured` 立即变 false（设置页明明显示已配好却提示"请先配置"）；(2) 设置页保存的 model 从不被 Provider 读取，用户改模型名根本不生效。现在 key/model 只存在 `EncryptedPrefsManager` 一处，保存即生效、冷启动自动恢复，**不要再在 `LectureApplication.onCreate()` 加恢复逻辑**（getter 实时读盘，无需预热）。

`AiProviderType` 枚举有 9 个值，但只有 `OPEN_AI`/`CLAUDE`/`GEMINI` 标了 `isImplemented=true`。其余 6 个（DeepSeek/Qwen/智谱/Moonshot/百川）只保留枚举，**未实现**——`AiAnalysisUseCase.providerFor()` 对它们返回 `null`，UI 下拉用 `AiProviderType.implemented` 只列已实现的三家。此前它们会被误映射到 `openAiProvider`（用户选"DeepSeek"实际存的是 OpenAI 的 key、发的是 OpenAI 的地址），现已杜绝。若要新增一家，需同时：实现 `AiProvider` 子类 + 在 `providerFor()` 加分支 + 把枚举的 `isImplemented` 改 true。

## UI 设计语言（学院笔记本，勿回退）

`LecturePalTheme` 使用一套刻意设计的「学院笔记本」色板，**不是** Material 默认紫 `#6200EE` + 青 `#03DAC6` 模板色：暖纸底 `#FAF7F2`、墨蓝主色 `#2E5C8A`、陶土副色 `#B8704F`、鼠尾草绿点缀 `#5C7A52`。深色模式是**手工调校、不是简单反相**（主色提亮、容器色加深，保持暖调不偏冷）。

- **`dynamicColor = false` 是默认**：Material You 动态取色会被壁纸色覆盖、破坏这套品牌色，不要默认打开（`LecturePalTheme` 保留参数供将来做「跟随壁纸」开关）。
- **不引入字体资产**：主题只用系统字体族，靠字重/行高/字距微调营造排版感。这是有意取舍（APK 已 ~253MB），不是疏漏。
- 界面改动应沿用 `MaterialTheme.colorScheme.{primary,secondary,tertiary,...}` 语义色，**不要硬编码新的 hex**；卡片「装订脊」色条、状态胶囊、呼吸红点等细节风格见 `HomeScreen`/`RecordScreen` 注释。
- 若有人想改回 Material 默认紫、加字体资产或默认打开动态取色，先读下面「APK 大小」已知问题再动手。

## Known issues / not yet actioned

- **`OPTIMIZATION_TODO.md` is the live optimization roadmap** — 27 prioritized items (dependency upgrades, verified bugs like `AudioRecordDataSource` trailing-frame loss, dead code to delete). Check it before planning fix/refactor work.
- **APK size:** debug APK ~253MB, 179.5MB of `.so` across 7 ABIs (OpenCV + Sherpa-ONNX + CameraX image_processing). Current AGP removed `android.ndk.abiFilters`; `splits.abi` doesn't apply when disabled. Resolution is **AAB release** (`bundleRelease`) — bundletool delivers per-device ABI, ~40MB installed. Noted in `app/build.gradle.kts`.
- **Uncommitted work:** the Vosk → Sherpa-ONNX ASR migration (new `SherpaSubtitleDataSource`, `SherpaModelManager`/`SherpaModelAssets`, deleted Vosk files) plus `OPTIMIZATION_TODO.md` updates are sitting in the working tree unstaged.

## Code conventions

- Inline comments are dense and often document *why a previous approach failed* (look for 🔴 / ⚠️ markers and "此前…" / "原先…" phrasing). These encode real bug history — preserve them when editing the surrounding code, and match the style for new hard-won decisions.
- ProGuard (`app/proguard-rules.pro`) keeps OpenCV/Sherpa-ONNX/MediaCodec classes intact due to JNI reflection — release minify uses `proguard-android.txt` (not `-optimize`) deliberately to avoid breaking JNI. Don't switch to aggressive optimization without testing native calls.

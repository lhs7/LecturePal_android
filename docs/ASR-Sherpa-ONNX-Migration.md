# 技术设计文档：ASR 引擎迁移（Vosk → Sherpa-ONNX）

| 项 | 值 |
|---|---|
| 文档编号 | TECH-ASR-001 |
| 版本 | v1.0 |
| 状态 | 已实现（待真机验证） |
| 日期 | 2026-12-09 |
| 作者 | Claude Code（项目方） |
| 适用模块 | `data/local`、`service`、`worker`、`di`、构建脚本 |

---

## 1. 背景与问题

LecturePal 的离线语音识别（ASR）此前基于 **Vosk**（Alpha Cephei，Kaldi 血统），使用中文小模型 `vosk-model-small-cn-0.22`（~42MB）。

**核心痛点（用户反馈 + 代码注释记录）：**

1. **识别率低**：Vosk small-cn 模型在真实课堂音频上准确率明显不足（小模型 WER 约 10~15%，实际测试更低），生成的字幕错漏多。
2. **端点检测失效**：Vosk 默认端点检测器对连续中文讲话几乎不触发静音断句（`acceptWaveform` 很少返回 `true`）。为兜底，代码被迫引入 `PARTIAL_STABLE_MS` / `MAX_CUE_MS` 的 partial 稳定性 hack（`VoskSubtitleDataSource.kt` 旧版）。这是"整段 12s 讲话只产 1 条字幕"等真机 Bug 的根源。
3. **生态停滞**：Vosk 官方维护者已在 issue 中明确建议新项目改用 Sherpa-ONNX（k2-fsa），模型更新停滞。

## 2. 需求

### 目标
- 将 ASR 引擎从 Vosk 迁移到 **Sherpa-ONNX**，显著提升中文（含中英混讲）识别准确率。
- 用 Sherpa 的**内置端点检测**替代 Vosk 的 partial 兜底 hack，使字幕切句更自然、代码更简洁可靠。
- 保留对外契约不变：`recognizeAudio(audioPath): List<SubtitleResult>` + `ModelUnavailableException`，调用方（Worker / UseCase）零逻辑改动。

### 非目标
- 不引入云端/在线识别（保持**完全离线**，音频不出设备）。
- 不做说话人分离、噪声抑制（列为后续工作，见 §12）。
- 不改变字幕后处理（SRT/VTT 导出、Media3 烧录）逻辑。

### 成功标准
- 同一段课堂音频，Sherpa 识别结果的可读性/准确率显著优于旧 Vosk。
- 字幕切句在自然停顿处，不再出现"整段一条"或"字间空格"问题。
- 模型不可用时仍走 `UNAVAILABLE` 降级（录制不判失败）。

## 3. 技术选型对比

| 引擎 | 架构 | 模型体积 | 准确率 | 流式 | 结论 |
|---|---|---|---|---|---|
| **Vosk**（旧） | Kaldi GMM-HMM + TDNN-F | ~42MB | 低 | ✅ | 已弃用 |
| **Sherpa-ONNX**（选） | Zipformer transducer（onnxruntime） | ~95MB | 明显优于 Vosk | ✅ | **采用**：Vosk 官方推荐、中英双语模型适配课堂、离线不变 |
| Whisper (whisper.cpp) | 端到端 Transformer | tiny~large | 最高 | 准实时 | 体积/延迟大，非首选 |
| Parakeet TDT | ONNX | ~135MB | 很高 | ✅ | 英文为主，中文支持弱 |

**选型理由：** Sherpa-ONNX 与 Vosk 同属 Kaldi 血统，迁移成本最低（前端 16kHz/mono PCM 不变）；提供 `bilingual-zh-en` Zipformer 流式模型，正好覆盖中文课堂夹带英文术语的常见场景；离线、全本地、Apache-2.0。模型选 **int8 encoder/joiner + fp32 decoder**（官方 type 8 配置），体积/精度折中。

## 4. 总体架构

### 迁移前
```
LectureProcessingWorker ──▶ VoskSubtitleDataSource ──▶ org.vosk.Model/Recognizer
                                        │                    └─ vosk-model-small-cn-0.22 (assets→filesDir 复制)
                                        └─ ModelUnavailableException
LocalAiSummaryUseCase ──▶ VoskSubtitleDataSource
SubtitleGenerateUseCase ──▶ SubtitleGenerator ──▶ org.vosk.*
```

### 迁移后
```
LectureProcessingWorker ──▶ SherpaSubtitleDataSource ──▶ com.k2fsa.sherpa.onnx.OnlineRecognizer
                                        │                    └─ SherpaModelManager (@Singleton)
                                        │                    └─ SherpaModelAssets (assets 校验)
                                        └─ ModelUnavailableException
LocalAiSummaryUseCase ──▶ SherpaSubtitleDataSource
SubtitleGenerateUseCase ──▶ SubtitleGenerator ──▶ SherpaModelManager（复用同一识别器）
```

**关键差异：**
- 模型直接从 **AssetManager** 加载（`OnlineRecognizer(assetManager, config)`），**无需复制到 filesDir**（旧 Vosk 的 `Model()` 需真实目录路径，`VoskModelAssets.ensureModelReady` 做复制+校验）。
- `acceptWaveform` 接收 **FloatArray（归一化浮点）**，不再是 16-bit PCM `ByteArray` → 需 `pcmBytesToFloat()` 转换。
- 切句用 **`isEndpoint`/`reset`** 原生端点检测，删除 partial 稳定性 hack。

## 5. 文件变更清单

### 新增
| 文件 | 说明 |
|---|---|
| `app/.../data/local/SherpaSubtitleDataSource.kt` | 主 ASR 数据源（自动流水线），契约与旧 Vosk 版一致 |
| `app/.../service/SherpaModelAssets.kt` | 模型 assets 校验 + `OnlineRecognizerConfig` 构建（统一入口） |
| `app/.../service/SherpaModelManager.kt` | `OnlineRecognizer` 生命周期（`@Singleton` 常驻，复用旧 Vosk 模式） |
| `scripts/download_sherpa_model.bat` | 模型下载脚本（GitHub Release tar.bz2） |
| `docs/ASR-Sherpa-ONNX-Migration.md` | 本文档 |

### 修改
| 文件 | 改动 |
|---|---|
| `app/.../worker/LectureProcessingWorker.kt` | 类型/字段/调用 `VoskSubtitleDataSource`→`SherpaSubtitleDataSource`，日志文案 |
| `app/.../domain/usecase/LocalAiSummaryUseCase.kt` | 同上 |
| `app/.../data/local/SubtitleGenerator.kt` | 引擎 Vosk→Sherpa，保留类名与 `generateSubtitle(uri)` 契约 |
| `app/.../di/AppGlobalModule.kt` | `provideVoskSubtitleDataSource`→`provideSherpaSubtitleDataSource`；`provideSubtitleGenerator` 注入 `SherpaModelManager` |
| `gradle/libs.versions.toml` | `vosk`→`sherpaOnnx`（`v2.0.3`） |
| `app/build.gradle.kts` | 依赖、`checkVoskModel`→`checkSherpaModel`、注释 |
| `app/proguard-rules.pro` | `org.vosk`→`com.k2fsa.sherpa.onnx` |
| `settings.gradle.kts` | 增加 `jitpack.io`（仅 `com.github.k2-fsa.sherpa-onnx` 组） |
| `app/src/test/.../LocalAiSummaryUseCaseTest.kt` | mock 类型随构造参数更新 |

### 删除（引擎替换，非架构文件）
| 文件 | 说明 |
|---|---|
| `app/.../data/local/VoskSubtitleDataSource.kt` | 被 `SherpaSubtitleDataSource` 取代 |
| `app/.../service/VoskModelAssets.kt` | 被 `SherpaModelAssets` 取代 |
| `app/.../service/VoskModelManager.kt` | 被 `SherpaModelManager` 取代 |
| `scripts/download_vosk_model.bat` | 被 `download_sherpa_model.bat` 取代 |

> 注：`com.lecturepal.service` 包按 CLAUDE.md 约定**保留**（改为 Sherpa 变体），未删除该包。

## 6. 详细设计

### 6.1 解码与识别流水线（`SherpaSubtitleDataSource.recognizeAudio`）
```
AAC/m4a 文件 → MediaExtractor 取音轨 → MediaCodec 解码 → PCM
  → convertToPcm16k()：立体声→单声道 + 重采样到 16kHz
  → pcmBytesToFloat()：16-bit 小端 PCM → 归一化 FloatArray (/32768)
  → activeStream.acceptWaveform(floatArray, 16000)
  → while (isReady) decode            // 排空解码器就绪帧
  → if (isEndpoint) { getResult → emitCue; reset }   // 原生端点切句
  → 收尾 inputFinished() + 排空 + 最后一条 cue
```

### 6.2 端点切句（替代旧 partial hack）
- `enableEndpoint=true`，规则（官方默认）：rule1 无强制语音/尾静音 2.4s；rule2 必须含语音/尾静音 1.4s；rule3 最长 20s。
- 每次 `isEndpoint` 为真 → `getResult(stream)` 拿完整一句 → `emitCue` → `reset(stream)`。
- 时间轴：`result.timestamps`（每 token 起始秒）+ `ENDING_PADDING_MS=600` 补尾，`MAX_CUE_CHARS=16` 兜底拆分。

### 6.3 中英混排与空格
Sherpa bilingual 模型输出英文词间有空格、中文词间无空格。复用旧实现的 `cleanChineseText()`：丢弃与 CJK 相邻的空格，保留英文/数字内部空格（如 `GPT 4`）。

### 6.4 模型加载（`SherpaModelAssets` / `SherpaModelManager`）
- `validateModelDir()`：校验 assets 下 4 个文件（encoder/decoder/joiner onnx + tokens.txt）存在。
- `buildRecognizerConfig()`：统一构建 `OnlineRecognizerConfig`，避免各调用方拼配置漂移。
- `getRecognizer()`：`@Singleton` 常驻，首次 ASR 用时加载（~95MB），之后复用（与旧 Vosk 一致，有意缓存）。

## 7. 外部 API 参考（Sherpa-ONNX Kotlin）

> 以下签名均从官方源码逐行核对（`sherpa-onnx/kotlin-api/*.kt`），非凭记忆。

```kotlin
// package com.k2fsa.sherpa.onnx
class OnlineRecognizer(assetManager: AssetManager? = null, config: OnlineRecognizerConfig)
fun createStream(hotwords: String = ""): OnlineStream
fun decode(stream: OnlineStream); fun isReady(stream): Boolean
fun isEndpoint(stream): Boolean; fun reset(stream); fun getResult(stream): OnlineRecognizerResult
fun release()

class OnlineStream { fun acceptWaveform(samples: FloatArray, sampleRate: Int); fun inputFinished(); fun release() }
data class OnlineRecognizerResult(val text: String, val tokens: Array<String>, val timestamps: FloatArray, val ysProbs: FloatArray)

data class FeatureConfig(var sampleRate: Int = 16000, var featureDim: Int = 80, var dither: Float = 0.0f)
data class OnlineModelConfig(var transducer: OnlineTransducerModelConfig, ..., var tokens: String, var numThreads: Int = 1, var provider: String = "cpu", var modelType: String, ...)
data class OnlineTransducerModelConfig(var encoder: String, var decoder: String, var joiner: String, ...)
data class OnlineRecognizerConfig(var featConfig, var modelConfig, var endpointConfig, var enableEndpoint: Boolean = true, var decodingMethod: String = "greedy_search", ...)
```

**原生库：** AAR 自带 `libsherpa-onnx-jni.so` + onnxruntime，`System.loadLibrary("sherpa-onnx-jni")` 在类初始化时执行。

## 8. 依赖与模型资产

| 项 | 值 |
|---|---|
| 依赖坐标 | `com.github.k2-fsa.sherpa-onnx:sherpa-onnx:v2.0.3`（Jitpack，官方 Android 示例同款） |
| 仓库 | `settings.gradle.kts` 增加 `jitpack.io`，`content.includeGroup` 限定该组 |
| 模型 | `sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20`（~95MB，int8 encoder/joiner + fp32 decoder） |
| 模型来源 | `github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/…tar.bz2` |
| 下载脚本 | `scripts/download_sherpa_model.bat`（curl + bsdtar，自动拷贝 4 文件到 assets，剔除 test_wavs） |
| 预构建检查 | `checkSherpaModel`（preBuild 依赖，缺失仅告警——与旧 Vosk 一致，构建不失败但首次 ASR 崩） |
| 模型资产路径 | `app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/` |

**体积影响：** 模型由 ~42MB（Vosk）增至 ~95MB（Sherpa），但识别准确率显著提升；`.so` 由 vosk-android 换为 sherpa-onnx AAR（ABI 数量相同）。整体 APK 体积预计小幅增加，AAB 发布仍为推荐路径。

## 9. 风险与对策

| 风险 | 等级 | 对策 |
|---|---|---|
| 本机无 Android SDK，无法编译验证 | 高 | 所有 API 从官方源码核对；逐文件审查类型/可空/导入；用户需在 Android Studio 构建。已知修正：`@ApplicationContext` 缺失、可空 stream 传参 |
| Sherpa Kotlin API 首次实测（native 行为） | 高 | 用官方 APK 对照；真机 Pass1 先跑通最小示例再整链路 |
| 端点参数对课堂节奏不理想 | 中 | `EndpointConfig` 集中在 `SherpaModelAssets`，可单点调参 |
| 模型体积增大 | 中 | 已选 int8 变体；后续可换 `zipformer-zh-14M`（~小得多）降体积 |
| native 库冲突（OpenCV 已有 .so） | 低 | Sherpa AAR 与 OpenCV AAR 的 .so 文件名不同，可共存；无 jniLibs 手动注入 |
| 中英混排空格 | 低 | `cleanChineseText` 已复用旧实现并单测 |

## 10. 测试计划

### 单元测试（JVM）
- 更新 `LocalAiSummaryUseCaseTest` mock 类型为 `SherpaSubtitleDataSource`（已改）。
- 新增纯逻辑测试（建议）：`pcmBytesToFloat` 边界（0/±32768）、`cleanChineseText` 中英混排、`emitCue` 时间戳回退。

### 真机验证（需 Android Studio + 设备，用户执行）
1. 运行 `scripts/download_sherpa_model.bat`，确认 assets 4 文件到位。
2. 构建 `:app:assembleDebug`，安装。
3. Pass1：录一段含中英术语的讲课，验证字幕切句自然、无整段一条、无字间空格。
4. Pass2：验证 Media3 字幕烧录导出（回归 #810 ExportException 场景）。
5. 降级：删模型 assets，验证 `transcriptionState=UNAVAILABLE` 且录制仍 SUCCESS。

### 验收标准
- 字幕可读性显著优于旧 Vosk；`cueCount` 与自然语句数匹配；SRT/VTT 时间轴单调。

## 11. 回滚方案

- 代码：`git revert <migration commit>` 即可整体回退（所有改动集中在单提交）。
- 模型：删除 `app/src/main/assets/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20/`，重新运行旧 `download_vosk_model.bat`（git 历史中有）。
- 依赖：version catalog 保留旧 `vosk` 版本注释可恢复。

## 12. 后续工作（可选）

- **噪声抑制**：参考 LiveSub 的 GTCRN 语音增强（0.5MB）在 ASR 前降噪，提升嘈杂教室场景（与 Sherpa 可叠加）。
- **说话人分离**：Sherpa 原生支持（speaker diarization），可给字幕标注"教师/学生"。
- **模型升级**：Sherpa 有更新的中文 Zipformer CTC 模型（2025-06-30），WER 更低，可后续评估。

---

*本文档随实现同步维护；代码中的 🔴 注释保留历史踩坑记录，勿删。*

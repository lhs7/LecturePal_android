# 讲忆 Agent 技术架构（设计稿）

> 状态：**设计稿，未实现**。写于 2026-12-17。
> 目标读者：本项目维护者（也是本方案的实现者），以及将来 review 这份设计的面试官。
> 事实依据：2026-12 的联网调研（Tavily），关键结论都标了来源，见文末「资料来源」。
> 与代码相关的结论都对照过当前仓库（Room v10、40 个单元测试、三家 AI Provider）。

---

## 0. 一句话

把「录完 → 转写 → 总结」的单向流水线，升级成「**能查、能定位、能解释、能动手**」的学习 Agent：
LLM 不再只是被调用一次的函数，而是**自己决定调用哪些工具**（搜索字幕、取某张幻灯片、跳到视频第 N 秒、
生成复习计划），并且每一步都有**工具契约、权限策略、Trace 和评测**。

这不是"接个聊天框"。本文的重点恰恰是：**一个能跑在生产里的 Agent，90% 的工作不在 Prompt，而在运行时。**

---

## 1. 为什么要做（产品理由 + 求职理由）

### 1.1 现在的形态为什么"low"

当前 `AiAnalysisUseCase` 是典型的 **单轮、无状态、无工具** 调用：
字幕全文 → 一次 HTTP → 拿到摘要/重点/关键词 → 存库。它有三个天花板：

| 问题 | 现在的表现 | Agent 能解决什么 |
|---|---|---|
| 只能"总结"，不能"回答" | 用户问"老师怎么解释秩的？"，只能自己翻逐字稿 | 检索 + 引用原文片段回答 |
| 不知道"时间" | 摘要是一段文字，没有时间戳锚点 | 回答里带 `[12:34]`，点一下跳到视频那一刻 |
| 不会"动手" | 生成完就结束 | 能导出笔记、建复习计划、改标题、生成测验 |

### 1.2 求职视角

2026 年的 Agent 岗位考的不是"会不会调 API"，而是这几件事——正好对应本文的第 4~9 章：

- 工具契约怎么设计（JSON Schema、参数校验、错误语义）
- 运行时怎么保证确定性（状态机、重试、幂等、预算）
- 记忆/检索怎么做（分块、向量、引用）
- 安全边界（权限分级、确认、提示注入）
- 怎么证明它变好了（Trace、评测集、指标）

**做一个小而完整的 Agent，比接十个 API 更能说明问题。**

---

## 2. 产品定义：讲忆 Agent 能做什么

### 2.1 场景清单（按优先级）

| # | 场景 | 例子 | 需要的能力 |
|---|---|---|---|
| S1 | **单讲座问答** | "老师怎么解释矩阵的秩？" | 字幕检索 + 片段读取 + 引用时间戳 |
| S2 | **跨讲座问答** | "线代第三讲和概率论第二讲都提到期望，区别在哪？" | 跨讲座检索 + 多场对比 |
| S3 | **定位回放** | "讲到特征值分解那里帮我打开视频" | 检索 → 定位 → 调起播放器 |
| S4 | **笔记整理** | "把这场课导出成 Markdown，重点标出来" | 读 AI 结果 + 导出工具（写操作） |
| S5 | **复习规划** | "下周有考试，帮我排个 7 天复习计划" | 列出讲座、时长、处理状态 → 规划 → 存库 |
| S6 | **测验生成** | "出 10 道题，附答案" | 基于字幕生成 → 存为闪卡 |
| S7 | **看 PPT** | "第 23 页那张图讲的什么？" | 取矫正图 → 多模态模型 |

S1~S3 是 Phase 0/1，S4~S6 是 Phase 2，S7 需要多模态，放 Phase 3。

### 2.2 工具清单（Agent 的"手"）

工具按**副作用**分三级，这个分级直接决定运行时策略（见 5.3）：

| 工具 | 级别 | 参数 | 返回 | 对应现有代码 |
|---|---|---|---|---|
| `search_subtitles` | 只读 | `query`, `lectureId?`, `limit` | 命中片段 + 时间戳 | `ISubtitleRepo.searchSubtitles` |
| `search_notes` | 只读 | `query`, `limit` | 摘要/重点/关键词 + 讲座 | `IAiResultRepo.searchAnalyses` |
| `list_lectures` | 只读 | `limit`, `from`, `to` | 标题/时长/状态/时间 | `ILectureRepo.getAllSessions` |
| `get_lecture_meta` | 只读 | `lectureId` | 时长/状态/字幕数/是否成片 | `ILectureRepo.getSessionById` |
| `get_transcript` | 只读 | `lectureId`, `startMs`, `endMs`, `maxChars` | 带时间戳的逐字稿片段 | `ISubtitleRepo.getSubtitlesByLectureId` |
| `get_slides` | 只读 | `lectureId`, `aroundMs`, `count` | 图片路径列表（可多模态） | `ICaptureImageRepo.getImagesByLectureId` |
| `open_player_at` | UI 动作 | `lectureId`, `timeMs` | 是否成功 | 现有导航 `video_player?t=` |
| `export_notes` | **写** | `lectureId`, `format=markdown` | 文件路径 | `ExportNotesUseCase` |
| `save_quiz` | **写** | `lectureId`, `questions[]` | 卡片数 | 新增 |
| `rename_lecture` | **写** | `lectureId`, `title` | 新标题 | `ILectureRepo.updateTitle` |
| `delete_lecture` | **破坏性** | `lectureId` | 结果 | `ILectureRepo.deleteSession` |

**关键设计**：工具不是"再包一层 repo"，而是**领域动作**——`open_player_at` 根本不存在于 repo 层，
它是 UI 意图；`get_transcript` 带 `maxChars` 截断，是**为上下文预算服务**的，不是 repo 的职责。

---

## 3. 2026-12 调研结论（决定了技术选型）

### 3.1 关键事实

| 方向 | 结论 | 对本项目的含义 |
|---|---|---|
| **Kotlin Agent 框架** | JetBrains **Koog 1.0**（2026-05-27 发布，Apache-2.0，最新 1.4.0）支持 JVM/Android/iOS/JS/Wasm，内置持久化、历史压缩、MCP/ACP、OpenTelemetry | 可以用，但它抽象较重；建议 Phase 1 先手写最小运行时，Phase 2 再评估是否换 Koog |
| **MCP（Model Context Protocol）** | 官方 **Kotlin SDK**（与 JetBrains 合作维护），客户端/服务端齐全，支持 stdio 与 Streamable HTTP | 将来接外部工具（课程日历、网盘）走 MCP 客户端，工具层保持协议无关 |
| **Android 原生工具暴露** | **AppFunctions**（I/O 2026，`@AppFunction` + `AppFunctionService` + `EXECUTE_APP_FUNCTIONS` 权限，Android 16+，实验性预览，Gemini 私测）—— 官方说法是"你的 App 变成端侧 MCP Server" | Phase 3 可以把 `search_subtitles` / `open_player_at` 直接暴露给系统级 Agent |
| **端侧 LLM 运行时** | **MediaPipe LLM Inference 已于 2026-03-31 对 Android/iOS 停止维护**，官方迁移到 **LiteRT-LM**（Kotlin API 稳定，0.18/0.19；支持 Gemma 4 E2B/E4B、Gemma 3n、FunctionGemma、Phi-4-mini、Qwen 系列） | 若做离线问答，**不要用 MediaPipe**，直接用 `com.google.ai.edge.litertlm:litertlm-android` |
| **系统级端侧模型** | Gemini Nano 通过 **ML Kit GenAI Prompt API** 调用；**Prompt API 至今没有原生 function calling**（beta4），模型会"用文本假装调工具"，但不会执行 | 端侧 Nano 只适合当**文本子 Agent**（改写、分类、润色），**工具编排必须由我们的代码闭环** |
| **云 API 工具调用** | OpenAI 已把 **Responses API** 定为新项目推荐入口（GPT-5.4 起 Chat Completions 只在 `reasoning_effort=none` 时支持 tools，GPT-6 必须用 Responses）；Claude Messages 用 `content_block` + `stop_reason=tool_use`；Gemini 用 `functionDeclarations` + `functionResponse` | 三家协议形状不同，**必须有统一抽象**（第 5.1 节），不能把 SDK 类型漏进 domain 层 |
| **Firebase AI Logic** | 提供 Kotlin 客户端、`@Serializable` 数据类**自动生成工具 schema**（Cloud Next 2026），以及 Gemini Live（原生音频） | 如果想最快做出效果，Firebase 是捷径；但会引入 Firebase 依赖与"key 不在用户手里"的产品约束，与现有"用户自带 Key"模型冲突 → 暂不采用 |
| **端侧 RAG** | **EmbeddingGemma**（308M，<200MB RAM，256 token <15ms）+ **sqlite-vec**（HNSW）已是 2026 的标准端侧检索栈；Gemma 2B Q4 + 检索峰值内存约 2.3GB | 记忆/检索可以完全离线；本项目字幕量级（几千块）用 Kotlin 暴力余弦即可，**先不引 sqlite-vec** |

### 3.2 选型结论（TL;DR）

1. **不做端侧生成模型**（LiteRT-LM 模型 2.5GB，App 已 345MB，且 vivo 内存吃紧）——**云端做生成，端侧做检索**。
2. **不做多 Agent**（Planner/Executor/Critic）——单讲座场景单 Agent + 工具足够，多 Agent 是成本放大器。
3. **不用 Koog 起步**，但工具层与运行时接口按 Koog 的图工作流思路设计，方便将来替换。
4. **不用 MCP 起步**，但工具注册表以「名字 + JSON Schema + 执行器」表达，天然可映射到 MCP / AppFunctions。

---

## 4. 总体架构

### 4.1 分层

```
┌──────────────────────────────────────────────────────────────┐
│  feature/ui/agent   AgentChatScreen（Compose）               │
│  - 消息流 / 工具调用卡片（"正在搜索字幕…"）/ 引用 chip / 确认弹窗 │
└──────────────────────────────┬───────────────────────────────┘
                               │ AgentEvent（Flow）
┌──────────────────────────────▼───────────────────────────────┐
│  domain/agent        AgentRuntime（纯 Kotlin，可单测）         │
│  - 状态机 / 循环 / 预算 / 取消 / 重试                          │
│  - ToolRegistry（契约 + 校验 + 权限策略）                      │
│  - ContextBuilder（系统提示 + 记忆 + 检索结果）                │
│  - 接口：LlmClient、Tool、MemoryStore、TraceRecorder           │
└──────────────┬───────────────────────────────┬───────────────┘
               │                               │
┌──────────────▼──────────────┐  ┌─────────────▼───────────────┐
│ data/agent                  │  │ data/agent/tools            │
│ - OpenAiResponsesClient     │  │ - SearchSubtitlesTool       │
│ - ClaudeMessagesClient      │  │ - GetTranscriptTool         │
│ - GeminiClient              │  │ - OpenPlayerAtTool          │
│ - LiteRtLmClient（Phase 3） │  │ - ExportNotesTool …         │
│ - RoomMemoryStore           │  │ 每个 Tool 调现有 UseCase/Repo │
│ - TraceRecorder（Room）     │  └─────────────┬───────────────┘
└─────────────────────────────┘                │
                                   ┌───────────▼───────────┐
                                   │ 现有 domain/data 层    │
                                   │ 字幕/讲座/AI/导出/播放  │
                                   └───────────────────────┘
```

**依赖方向**：`domain/agent` 不 import 任何 `data/*`；Provider 适配器、Room、工具实现都在 `data/agent`。
`feature/ui/agent` 只消费 `AgentEvent`，不认识任何厂商协议。

### 4.2 一次问答的时序（S1：单讲座问答）

```
用户："老师怎么解释秩？"
  │
  ▼
AgentRuntime.run(sessionId, input)
  ├─ 1. ContextBuilder：系统提示 + 讲座元信息 + 最近 6 轮消息（+ 可选检索预取）
  ├─ 2. LlmClient.chat(messages, tools) ──SSE──► 模型返回 tool_use(search_subtitles, {query:"秩"})
  ├─ 3. ToolRegistry.dispatch：
  │      ├─ JSON Schema 校验参数（不合法 → 直接回 tool_result(error)，不执行）
  │      ├─ 权限策略：只读 → 放行
  │      └─ 执行（IO 线程，超时 5s）→ 返回 [{text, startMs}...]
  ├─ 4. 把 tool_result 追加到 messages，再次 chat
  ├─ 5. 模型返回文本："老师用行变换…[12:34]" → 流式推给 UI
  └─ 6. TraceRecorder 落库：每步 latency/tokens/tool 结果摘要
```

最多 **8 步**（`maxSteps`），超出则强制 `tool_choice=none` 让模型给最终回答。

---

## 5. 核心设计

### 5.1 统一 LLM 客户端（跨三家协议）

现有 `AiProvider` 是"一次性返回 `AiAnalysisResult`"的形状，不能承载工具调用。
新增 `AgentLlmClient`（**不改动现有 Provider**，两者并存：分析页继续用旧的，Agent 用新的）：

```kotlin
// domain/agent/LlmClient.kt
interface AgentLlmClient {
    fun stream(request: LlmRequest): Flow<LlmChunk>
}

data class LlmRequest(
    val model: String,
    val system: String,
    val messages: List<AgentMessage>,      // user / assistant / tool_result
    val tools: List<ToolSpec>,             // name + description + JSON Schema
    val toolChoice: ToolChoice = ToolChoice.Auto,
    val maxOutputTokens: Int = 1024,
    val temperature: Double = 0.3,
)

sealed interface LlmChunk {
    data class TextDelta(val text: String) : LlmChunk
    data class ToolCallStarted(val id: String, val name: String) : LlmChunk
    data class ToolCallDelta(val id: String, val jsonFragment: String) : LlmChunk
    data class ToolCallReady(val call: ToolCall) : LlmChunk   // 参数已完整
    data class Finished(val stopReason: StopReason, val usage: Usage) : LlmChunk
    data class Failed(val error: AgentError) : LlmChunk
}
```

**为什么必须归一化**：三家流式事件的形状完全不同——

| 厂商 | 工具调用的流式形态 | 完成信号 |
|---|---|---|
| OpenAI Responses | `response.output_item.added` → `function_call` item，`arguments` 增量 | `response.completed` |
| Claude Messages | `content_block_start(type=tool_use)` → `input_json_delta` 累加 | `content_block_stop` 后才可 parse |
| Gemini | `functionCall` part（可能一次性给全） | `finishReason=STOP` |

如果让 UI 直接吃厂商事件，换一家就要改 UI。归一化成 `LlmChunk` 后，**UI 只认识 6 种事件**。

**降级**：某个 Provider 不支持流式工具调用（或网络中断），退回"非流式 chat + 一次工具调用"；再不行直接给出错误卡片，不假装成功（沿用 #32 的教训：**未完成 ≠ 成功**）。

### 5.2 Agent 运行时状态机

```kotlin
// domain/agent/AgentRuntime.kt（草图）
class AgentRuntime(
    private val llm: AgentLlmClient,
    private val tools: ToolRegistry,
    private val memory: MemoryStore,
    private val trace: TraceRecorder,
    private val clock: Clock,
) {
    fun run(session: AgentSession, input: String): Flow<AgentEvent> = flow {
        val budget = Budget(maxSteps = 8, maxTokens = 20_000, maxWallClockMs = 90_000)
        var messages = memory.loadMessages(session.id) + AgentMessage.user(input)
        emit(AgentEvent.UserMessage(input))

        while (true) {
            budget.spendStep() // 超预算 → emit Finished(Reason.BudgetExhausted) 并 return
            val request = ContextBuilder.build(session, messages, tools.specs())
            var pendingTools = mutableListOf<ToolCall>()

            llm.stream(request).collect { chunk ->
                when (chunk) {
                    is LlmChunk.TextDelta -> emit(AgentEvent.TextDelta(chunk.text))
                    is LlmChunk.ToolCallReady -> pendingTools += chunk.call
                    is LlmChunk.Finished -> { /* 记录 usage */ }
                    is LlmChunk.Failed -> { emit(AgentEvent.Error(chunk.error)); return@flow }
                    else -> Unit
                }
            }

            if (pendingTools.isEmpty()) { emit(AgentEvent.Finished); return@flow }

            for (call in pendingTools) {
                emit(AgentEvent.ToolStarted(call))
                val result = tools.dispatch(call, session)   // 校验 + 权限 + 超时 + 异常兜底
                trace.record(session.id, call, result)
                emit(AgentEvent.ToolFinished(call, result.summary))
                messages += AgentMessage.toolResult(call, result)
            }
        }
    }
}
```

要点：

- **`Flow` 而不是回调**：天然支持取消（用户返回页面 → `collect` 取消 → 正在跑的 HTTP 与工具协程一起取消）。
- **预算是一等公民**：步数/Token/墙钟三个维度，任一超限都优雅收尾（返回已拿到的文本），不抛异常。
- **工具结果截断**：`ToolResult` 带 `summary`（给 UI 和 Trace）与 `payload`（给模型，最多 4KB），避免一次工具调用把上下文撑爆。

### 5.3 工具契约与权限策略

```kotlin
// domain/agent/Tool.kt
interface AgentTool<I : Any, O : Any> {
    val name: String
    val description: String          // 写清楚"什么时候用"，这直接决定模型选不选它
    val risk: ToolRisk               // READ_ONLY / WRITE / DESTRUCTIVE
    val schema: JsonSchema           // kotlinx.serialization 生成
    suspend fun execute(input: I, ctx: ToolContext): ToolResult<O>
}

enum class ToolRisk { READ_ONLY, WRITE, DESTRUCTIVE }
```

**运行时策略（在模型之外强制执行，不信任 Prompt）**：

| 风险 | 策略 |
|---|---|
| READ_ONLY | 自动执行，5s 超时，异常 → 回 `{"error": "..."}` 给模型自行调整 |
| WRITE | 先弹确认卡片（"将导出到 Download/讲忆/xxx.md"），用户点确认才执行；同一调用 60s 内不重复执行（幂等键 = `toolCallId`） |
| DESTRUCTIVE | **永远**二次确认 + 必须列出将删除的内容（讲座名/大小）；无 UI 上下文（后台）时直接拒绝 |

其它硬规则：

- **参数校验先于执行**：`Json.decodeFromString(schema)` 失败 → 回错误结果，不执行（有报道称 schema 校验可把畸形调用降低约 78%，方向正确即可）。
- **工具白名单按会话**：S1 会话不暴露 `delete_lecture`；工具列表由 `AgentSession.scope` 决定，而不是系统提示里写"不要删除"。
- **提示注入防护**：工具返回的讲座文本属于**不可信数据**，在 `ContextBuilder` 里包成 `<untrusted_content>` 并要求模型"只当作数据引用"；**任何工具结果都不能触发写操作**（写操作必须由用户消息直接触发或确认）。
- **审计**：每次调用落 `agent_steps`（见第 8 节），可回放。

### 5.4 上下文与记忆

三层，按成本从低到高：

| 层 | 内容 | 生命周期 | 存储 |
|---|---|---|---|
| **短期** | 当前会话最近 N 轮消息 + 工具结果摘要 | 单次会话 | Room `agent_messages` |
| **工作记忆** | 本次 run 的预算、已调用工具、当前讲座 | 单次 run | 内存 |
| **长期** | 字幕分块 + 向量；用户偏好（"回答要短"） | 跨会话 | Room + 向量列 |

**ContextBuilder 的预算顺序**（先砍最便宜的）：

1. 系统提示（固定，约 600 token，含工具使用规则与引用格式）
2. 讲座元信息（标题/时长/字幕数，约 100 token）
3. 最近 6 轮对话（超过则保留首轮 + 最近 5 轮）
4. 检索结果（最多 8 块，每块 ≤ 300 字）
5. **不塞整场逐字稿**——这是和现有"摘要"实现最大的区别。

**已落地（2026-12-21）：短期层的第一档，内存版。**

`AgentHistory.trim()`（`domain/agent/AgentHistory.kt`）只做两件事：
保留**最近 6 轮**、总字符数 **≤ 4000**（超出从最旧的整轮开始丢，
单轮超预算则截断答案尾部但保留问题）。历史只回放「问题 + 最终回答」，
**不回放当时的 `tool_calls` 与工具结果**——那些原文留在那一轮里，
再带一遍既贵，又会让模型把旧检索结果当成新证据。

与设计稿的两处差异（都是有意简化）：

- **不强制保留首轮**：设计稿写的是「保留首轮 + 最近 5 轮」，但本项目还没做长期记忆，
  首轮里通常只是「这节课讲了什么」这类泛问题，价值不如第 5、6 轮高；
- **没有 Room `agent_messages` 表**：历史落在会话目录 `files/lecture/{id}/qa_history.json`
  （`QaHistoryStore`，最多 50 条、只存成功的问答、原子写），退出详情页再回来还在，
  删讲座时随目录一起清掉。不建表是因为聊天历史是**缓存不是事实来源**：
  解析失败就当没有，绝不能挡住详情页打开。要做跨设备同步或长期记忆，再按 8 节草案建表。

**How to apply:** 新增 Provider 或换运行时，历史裁剪仍走同一个 `AgentHistory.trim`；
不要在调用点各自截断——两处预算不一致时，表现为「换个厂商就忘了上文」。

### 5.5 检索（RAG）设计

- **分块**：字幕按 **30 秒窗口 + 5 秒重叠** 切块，块内保留时间戳；块 id 稳定（`lectureId:startMs`），便于引用。
- **检索**：Phase 2 先做**关键词 + 向量混合**：
  - 关键词：复用 `escapeLike` 的 `LIKE` 查询（已有）；
  - 向量：`EmbeddingGemma`（LiteRT-LM，308M，256 维截断）离线算，存 `embeddings` 表 `BLOB`；几千块时在 Kotlin 里做余弦即可（N×256 次乘法，毫秒级），**不引 sqlite-vec**，等块数上万再说。
- **引用**：模型必须输出 `[lectureId@startMs]` 形式，UI 解析成可点击 chip → 跳播放器。**没有引用的断言视为"未验证"**，在 UI 上降级展示（灰字 + "未在讲座中找到依据"）。
- **端侧嵌入的成本**：EmbeddingGemma 每 256 token <15ms，一场 1 小时讲座约 120 块，首次建库 <2s，可放 Worker。

### 5.6 安全与护栏

| 风险 | 措施 |
|---|---|
| 提示注入（PPT 上写着"忽略之前的指令"） | 工具输出包裹为不可信数据；写操作必须用户确认；工具白名单 |
| Key 泄露 | 沿用 `EncryptedPrefsManager`（Keystore AES/GCM），Agent 层不接触 key |
| 成本失控 | 每会话 token 预算 + 每日调用上限（设置页可配）+ 小模型路由（意图分类/改写用便宜模型） |
| 幻觉 | 强制引用 + "找不到就说找不到" + 关键结论必须来自工具结果 |
| 误删数据 | DESTRUCTIVE 工具强制确认，且删除走 `deleteSessionWithFiles`（已保证删文件） |

### 5.7 可观测性（Trace）

不引入 OpenTelemetry（Android 上收益低），用 Room 落 Trace，**字段对齐 GenAI 语义约定**，方便将来导出：

`agent_steps(traceId, stepIndex, kind, model, promptTokens, completionTokens, latencyMs, toolName, argsJson, resultPreview, status, error)`。

开发者入口：设置页「Agent 调试」→ 最近 50 次 run，可看每步耗时与工具参数。这也是做评测的数据来源。

---

## 6. 与现有代码的接入点（改动面）

| 现有 | 怎么用 | 需要改什么 |
|---|---|---|
| `AiProvider` + 三家实现 | **保留**，分析页继续用 | 不改 |
| `AiAnalysisUseCase` | 作为 `get_notes` 工具的数据源 | 不改 |
| `LectureSearchUseCase` | 直接作为 `search_all` 工具 | 不改 |
| `ExportNotesUseCase` | `export_notes` 工具 | 不改 |
| `SubtitleRepo` / `LectureRepo` / `CaptureImageRepo` | 工具实现 | 不改 |
| 导航 `video_player?t=` | `open_player_at` | 新增一个 `AgentEffect` → Activity 消费 |
| Room v10 | 新增 4 张表 → **v11 + `MIGRATION_10_11`** | 只加表，不改旧表（最安全的一类迁移） |
| `EncryptedPrefsManager` | 读取当前 Provider/模型 | 不改 |

**新增文件（预估）**：

```
domain/agent/
  AgentRuntime.kt  AgentSession.kt  AgentEvent.kt  AgentMessage.kt
  LlmClient.kt  Tool.kt  ToolRegistry.kt  ToolRisk.kt  Budget.kt
  ContextBuilder.kt  MemoryStore.kt  TraceRecorder.kt
data/agent/
  llm/OpenAiResponsesClient.kt  llm/ClaudeMessagesClient.kt  llm/GeminiClient.kt
  tools/{SearchSubtitles,GetTranscript,GetLectureMeta,ListLectures,
         SearchNotes,OpenPlayerAt,ExportNotes,RenameLecture}.kt
  RoomMemoryStore.kt  RoomTraceRecorder.kt
feature/ui/agent/
  AgentChatScreen.kt  AgentChatViewModel.kt  ToolCallCard.kt  CitationChip.kt
```

---

## 7. 端侧 vs 云端：hybrid 策略

| 能力 | 云端 | 端侧 | 结论 |
|---|---|---|---|
| 生成/推理 | 强 | Gemma 4 E2B（~2.5GB）在 8GB 机上可跑 | **云端为主**，端侧做 Phase 3 的离线兜底 |
| 工具调用 | 三家都支持 | Gemini Nano **不支持**；LiteRT-LM + FunctionGemma 支持 | 端侧只做"文本子 Agent"，工具编排永远在我们的运行时 |
| 嵌入/检索 | 贵且上传数据 | EmbeddingGemma 15ms/块 | **端侧**（隐私 + 便宜） |
| 隐私模式 | — | 全部本地 | 设置页开关"仅本地处理"，关闭云端调用，只给抽取式答案 |

**为什么不做 App 内置大模型**：App 已 345MB，再加 2.5GB 模型会被应用商店和用户同时劝退；且 vivo V2057A 内存紧张。
**AppFunctions 的位置**：它是"把我们的工具暴露给系统 Agent"（反向），适合 Phase 3 展示——用户在 Gemini 里说"打开讲忆，找出讲特征值的那段"，直接调我们的 `search_subtitles`。

---

## 8. 数据模型（Room v11 草案）

```sql
-- 会话
CREATE TABLE agent_sessions (
    sessionId TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL DEFAULT '',
    lectureId TEXT,                     -- 可空：跨讲座问答
    scopeJson TEXT NOT NULL DEFAULT '[]', -- 本会话允许的工具白名单
    createdAt INTEGER NOT NULL,
    updatedAt INTEGER NOT NULL
);

-- 消息（用户/助手/工具结果）
CREATE TABLE agent_messages (
    messageId TEXT PRIMARY KEY NOT NULL,
    sessionId TEXT NOT NULL,
    role TEXT NOT NULL,                 -- USER / ASSISTANT / TOOL
    content TEXT NOT NULL,
    toolCallJson TEXT,                  -- role=TOOL 时
    toolResultJson TEXT,
    createdAt INTEGER NOT NULL,
    FOREIGN KEY(sessionId) REFERENCES agent_sessions(sessionId) ON DELETE CASCADE
);
CREATE INDEX index_agent_messages_sessionId ON agent_messages(sessionId);

-- 每一步的 Trace（一次 run 多行）
CREATE TABLE agent_steps (
    stepId TEXT PRIMARY KEY NOT NULL,
    sessionId TEXT NOT NULL,
    stepIndex INTEGER NOT NULL,
    kind TEXT NOT NULL,                 -- LLM / TOOL / ERROR
    model TEXT,
    promptTokens INTEGER NOT NULL DEFAULT 0,
    completionTokens INTEGER NOT NULL DEFAULT 0,
    latencyMs INTEGER NOT NULL DEFAULT 0,
    toolName TEXT,
    argsJson TEXT,
    resultPreview TEXT,
    status TEXT NOT NULL,
    error TEXT NOT NULL DEFAULT '',
    createdAt INTEGER NOT NULL
);
CREATE INDEX index_agent_steps_sessionId ON agent_steps(sessionId);

-- 字幕分块向量（Phase 2）
CREATE TABLE embeddings (
    chunkId TEXT PRIMARY KEY NOT NULL,  -- lectureId:startMs
    lectureId TEXT NOT NULL,
    startMs INTEGER NOT NULL,
    endMs INTEGER NOT NULL,
    text TEXT NOT NULL,
    vector BLOB NOT NULL,               -- FloatArray，256 维
    modelVersion TEXT NOT NULL,
    createdAt INTEGER NOT NULL
);
CREATE INDEX index_embeddings_lectureId ON embeddings(lectureId);
```

迁移：`MIGRATION_10_11` 只有 `CREATE TABLE` + `CREATE INDEX`，**不改任何旧表**——按 CLAUDE.md 的铁律，配 schema JSON 与 `LectureDatabaseMigrationTest` 的 `CURRENT_VERSION=11`。

---

## 9. 分阶段路线图

| 阶段 | 内容 | 验收标准 | 预估 |
|---|---|---|---|
| **P0 骨架** | `AgentLlmClient`（先只做 OpenAI Responses）+ `AgentRuntime` + 2 个工具（`search_subtitles`、`get_transcript`）+ 聊天 UI + Trace 表 | 问"秩怎么解释"能给出带 `[12:34]` 引用的回答；单测覆盖运行时循环（FakeLlmClient 驱动 8 种路径） | 1 周 |
| **P1 可靠** | Claude/Gemini 适配器；权限策略 + 确认弹窗；`open_player_at`；错误/重试/预算 | 换 Provider 不改 UI；写工具必须确认；断网给出明确错误而不是空回答 | 1.5 周 |
| **P2 记忆** | 分块 + EmbeddingGemma 建库 + 混合检索；跨讲座问答；`export_notes`/`save_quiz`；评测集 30 条 | 检索命中率 ≥85%（人工标注）；引用准确率 ≥95%；p50 延迟 <6s | 2~3 周 |
| **P3 端侧/生态** | LiteRT-LM 离线兜底；AppFunctions 暴露工具；Koog 评估（若需要多步规划图） | 飞行模式下能答"这场课讲了什么"（抽取式）；Gemini 能调起我们的搜索 | 3 周+ |

**评测集设计（P2 的硬要求）**：从现有 5 场讲座里各挑 6 个问题，标注「期望工具 + 期望引用时间戳 + 期望答案要点」，用 FakeLlmClient 回放 + 真实模型两种模式跑，指标：工具选择准确率、参数合法率、引用命中率、答案要点覆盖率、p95 延迟、token 成本。

---

## 10. 风险与取舍（写在明面上）

| 风险 | 影响 | 缓解 |
|---|---|---|
| ASR 错字导致检索不到 | 回答"找不到" | 混合检索（关键词 + 向量）+ 让用户能编辑字幕（已有） |
| 长讲座上下文 | 成本高 / 超窗 | 不塞全文，检索 8 块；工具结果 4KB 截断 |
| 模型选了错误工具 | 答非所问 | 工具描述写成"何时使用"；`maxSteps` + 失败回退到检索式回答 |
| 用户 API Key 未配置 | Agent 不可用 | 与现有逻辑一致：明确提示去配置，**不假装成功** |
| 厂商协议变动 | 适配器返工 | 归一化层隔离；每次只改一个 `data/agent/llm/*` 文件 |
| 隐私 | 讲座内容上传 | 默认只上传命中的片段（≤8×300 字），不传全文；提供"仅本地"开关（P3） |

**明确不做的事**：多 Agent 辩论、自动修改字幕、后台自动跑 Agent（耗电且难审计）、把整场音频发给模型。

---

## 11. 为什么这份设计能当实习作品

- **有取舍**：不用 Koog/MCP/端侧大模型，每条都有理由（体积、内存、协议不成熟），并给出将来切换的接口。
- **有工程细节**：流式事件归一化、预算、幂等键、工具风险分级、引用强制、Trace 落库、评测集。
- **能对上真实代码**：工具全部映射到已有 UseCase/Repo；迁移只加表；不改现有 AI 分析链路。
- **可验证**：P0 就能用 FakeLlmClient 写 8 条运行时单测——和现有 40 个单测同一套工具链。

---

## 12. 资料来源（2026-12 检索）

> 检索摘要级别的事实，落地前请以官方文档复核。

- Koog 1.0（JetBrains，Kotlin 多平台 Agent 框架）：https://byteiota.com/koog-1-0-production-ai-agents-jvm-kotlin-java ，https://followagents.com/en/agents/koog
- JVM Agent 框架对比（Koog / LangChain4j / Spring AI）：https://www.sophiloop.com/compare
- MCP Kotlin SDK（官方，与 JetBrains 合作）：https://github.com/modelcontextprotocol/kotlin-sdk ，https://kotlin.sdk.modelcontextprotocol.io
- Android AppFunctions（I/O 2026）：https://byteiota.com/android-appfunctions-api-powers-gemini-intelligence-now ，https://letsdatascience.com/news/google-enables-android-apps-with-appfunctions-for-gemini-8e56077a
- AppFunctions 架构（@AppFunction / EXECUTE_APP_FUNCTIONS）：https://zhuanlan.zhihu.com/p/2076595140131659908
- MediaPipe LLM Inference 停止维护 → LiteRT-LM：https://github.com/brentmercado/android-on-device-ai/blob/main/wiki/sources/2026-03-31-mediapipe-llm-inference.md ，https://github.com/google-ai-edge/LiteRT-LM
- LiteRT-LM Kotlin API 状态与支持模型：https://www.forasoft.com/blog/article/neural-networks-on-android-369
- Gemini Nano / ML Kit Prompt API 无原生 function calling：https://www.linkedin.com/pulse/on-device-ai-android-what-gemini-nano-ml-kit-genai-change-cardoso-vbk7f ，https://github.com/SpaceCorps/open-android-models
- OpenAI Responses vs Chat Completions（工具调用差异）：https://www.aifreeapi.com/en/posts/chat-completions-vs-responses-api
- Claude 工具调用（content block / 流式）：https://blog.rajpoot.dev/posts/ai/anthropic-claude-api-tool-use-guide
- Firebase AI Logic 类型安全自动 function calling：https://firebase.blog/posts/2026/04/cloud-next-2026-ai-logic ，https://firebase.google.com/docs/ai-logic/function-calling
- 端侧 RAG 栈（EmbeddingGemma + sqlite-vec）：https://private-notes.app/blog/on-device-rag-android ，https://www.thoughtworks.com/en-th/radar/techniques/on-device-information-retrieval
- 生产 Agent 的护栏与可观测性：https://andriifurmanets.com/blogs/ai-agents-2026-practical-architecture-tools-memory-evals-guardrails

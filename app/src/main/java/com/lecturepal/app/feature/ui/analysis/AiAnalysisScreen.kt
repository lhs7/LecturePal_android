package com.lecturepal.app.feature.ui.analysis

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.app.domain.agent.LectureAgentTools
import com.lecturepal.app.domain.ai.AiProviderType
import kotlinx.coroutines.delay
import com.lecturepal.app.feature.ui.analysis.AiAnalysisViewModel.UiState
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.HairlineDivider
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.MarkdownText
import com.lecturepal.app.feature.ui.components.PillTabRow
import com.lecturepal.app.feature.ui.components.ProviderLogo
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.SurfaceCard

/**
 * AI 分析页。
 *
 * 视觉精修（软著说明书截图用）：
 * - TabRow 换成分段胶囊；四个 Tab 的排版各自做了信息设计：
 *   总结用大行高正文卡、重点用编号徽标列表、关键词用流式标签云、问答用聊天气泡。
 * - 「AI 服务」配置条从一张塞满下拉框和两个按钮的灰卡，改成
 *   「厂商胶囊（点开菜单）+ 测试连接 + 重新分析」一行，视觉权重更低。
 * - 所有空 / 加载 / 未配置 / 失败状态统一走 EmptyState，配色走语义色
 *   （旧实现测试结果成功色是硬编码的 0xFF4CAF50）。
 * 业务逻辑（加载、分析、重跑、测试连接、问答、API Key 配置）保持原样。
 */

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AiAnalysisScreen(
    lectureId: String,
    onBack: () -> Unit,
    /**
     * 点击回答里的时间引用 [12:34] 时跳到视频那一刻。
     * 为 null 或会话没有视频时，引用 chip 只展示时间、不可点。
     */
    onOpenVideo: ((videoPath: String, subtitlePath: String?, startMs: Long) -> Unit)? = null,
    viewModel: AiAnalysisViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val qaHistory by viewModel.qaHistory.collectAsState()
    val agentTrace by viewModel.agentTrace.collectAsState()
    val showApiKeyDialog by viewModel.showApiKeyDialog.collectAsState()
    val providerType by viewModel.providerType.collectAsState()
    val testResult by viewModel.testResult.collectAsState()
    val context = LocalContext.current

    // 页面加载时自动获取分析结果
    androidx.compose.runtime.LaunchedEffect(lectureId) {
        viewModel.loadAnalysis(lectureId)
    }

    // API Key 配置对话框
    if (showApiKeyDialog) {
        ApiKeyDialog(
            currentProvider = providerType,
            onDismiss = { viewModel.dismissApiKeyDialog() },
            onConfigure = { provider, apiKey ->
                viewModel.setProviderType(provider)
                viewModel.configureApiKey(apiKey)
            },
            onOpenUrl = { url ->
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                context.startActivity(intent)
            }
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            LectureTopBar(
                title = "AI 分析",
                onBack = onBack,
                actions = {
                    IconButton(onClick = { viewModel.showApiKeyDialog() }) {
                        Icon(
                            Icons.Default.Settings,
                            contentDescription = "API 配置",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (val state = uiState) {
                is UiState.Idle -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.AutoAwesome,
                            title = "让 AI 帮你读懂这节课",
                            description = "生成课堂总结、提取重点与关键词，\n还可以就讲座内容向 AI 提问",
                            action = {
                                Button(
                                    onClick = { viewModel.startAnalysis(lectureId) },
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Text("开始分析")
                                }
                            }
                        )
                    }
                }

                is UiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "AI 正在阅读这场讲座…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                is UiState.NotConfigured -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.Settings,
                            title = "请先配置 AI 服务",
                            description = "需要配置 LLM 厂商的 API Key 才能使用 AI 分析。\nKey 只保存在本机。",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            container = MaterialTheme.colorScheme.surfaceContainerHigh,
                            action = {
                                Button(
                                    onClick = { viewModel.showApiKeyDialog() },
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Text("去配置")
                                }
                            }
                        )
                    }
                }

                is UiState.NoData -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.AutoAwesome,
                            title = "暂无分析结果",
                            description = "分析完成后，这里会显示总结、重点、关键词与问答",
                            action = {
                                Button(
                                    onClick = { viewModel.startAnalysis(lectureId) },
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Text("开始 AI 分析")
                                }
                            }
                        )
                    }
                }

                is UiState.Success -> {
                    AnalysisContent(
                        result = state.result,
                        isLoadingQA = state.isLoadingQA,
                        selectedTab = selectedTab,
                        qaHistory = qaHistory,
                        agentTrace = agentTrace,
                        providerType = providerType,
                        testResult = testResult,
                        onTabSelected = { viewModel.selectTab(it) },
                        onAskQuestion = { viewModel.askQuestion(it) },
                        onClearHistory = { viewModel.clearQaHistory() },
                        onCitationClick = onOpenVideo?.let { open ->
                            { startMs: Long ->
                                viewModel.videoTarget()?.let { (videoPath, subtitlePath) ->
                                    open(videoPath, subtitlePath, startMs)
                                }
                            }
                        },
                        onStartAnalysis = { viewModel.startAnalysis(lectureId) },
                        onReAnalyze = { viewModel.reAnalyze(lectureId, it) },
                        onTestConnection = { viewModel.testConnection(it) },
                        onClearTestResult = { viewModel.clearTestResult() }
                    )
                }

                is UiState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        EmptyState(
                            icon = Icons.Default.Close,
                            title = "分析失败",
                            description = state.message,
                            tint = MaterialTheme.colorScheme.error,
                            container = MaterialTheme.colorScheme.errorContainer,
                            action = {
                                OutlinedButton(
                                    onClick = { viewModel.startAnalysis(lectureId) },
                                    shape = RoundedCornerShape(24.dp)
                                ) {
                                    Text("重试")
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AnalysisContent(
    result: com.lecturepal.app.domain.ai.AiAnalysisResult,
    isLoadingQA: Boolean,
    selectedTab: Int,
    qaHistory: List<com.lecturepal.app.domain.ai.AiQA>,
    agentTrace: List<AgentTraceRow>,
    providerType: AiProviderType,
    testResult: String?,
    onTabSelected: (Int) -> Unit,
    onAskQuestion: (String) -> Unit,
    onClearHistory: () -> Unit,
    onCitationClick: ((Long) -> Unit)?,
    onStartAnalysis: () -> Unit,
    onReAnalyze: (AiProviderType) -> Unit,
    onTestConnection: (AiProviderType) -> Unit,
    onClearTestResult: () -> Unit
) {
    val tabs = listOf("总结", "重点", "关键词", "问答")

    Column(Modifier.fillMaxSize()) {
        ProviderReAnalyzeBar(
            currentProvider = providerType,
            testResult = testResult,
            onReAnalyze = onReAnalyze,
            onTestConnection = onTestConnection,
            onClearTestResult = onClearTestResult
        )

        PillTabRow(
            labels = tabs,
            selectedIndex = selectedTab,
            onSelect = onTabSelected,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
        )
        Spacer(Modifier.height(12.dp))

        when (selectedTab) {
            0 -> SummaryTab(result.summary, onStartAnalysis)
            1 -> KeyPointsTab(result.keyPoints)
            2 -> KeywordsTab(result.keywords)
            3 -> QATab(qaHistory, isLoadingQA, agentTrace, onCitationClick, onAskQuestion, onClearHistory)
        }
    }
}

/** AI 服务配置条：厂商胶囊（可点开切换）+ 测试连接 + 重新分析。 */
@Composable
private fun ProviderReAnalyzeBar(
    currentProvider: AiProviderType,
    testResult: String?,
    onReAnalyze: (AiProviderType) -> Unit,
    onTestConnection: (AiProviderType) -> Unit,
    onClearTestResult: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var selectedProvider by remember { mutableStateOf(currentProvider) }

    SurfaceCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 4.dp)
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconBadge(
                    icon = Icons.Default.AutoAwesome,
                    size = 36.dp,
                    container = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    iconSize = 18.dp
                )
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    SectionLabel("AI 服务")
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .clickableNoIndication { expanded = true }
                                    .padding(horizontal = 12.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ProviderLogo(selectedProvider, Modifier.size(14.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    selectedProvider.displayName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("▾", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 11.sp)
                            }
                        }
                        DropdownMenu(
                            expanded = expanded,
                            onDismissRequest = { expanded = false },
                            shape = RoundedCornerShape(16.dp),
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ) {
                            AiProviderType.implemented.forEach { provider ->
                                DropdownMenuItem(
                                    leadingIcon = {
                                        ProviderLogo(provider, Modifier.size(18.dp))
                                    },
                                    text = {
                                        Column {
                                            Text(provider.displayName, style = MaterialTheme.typography.titleSmall)
                                            Text(
                                                provider.description,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    trailingIcon = if (selectedProvider == provider) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        selectedProvider = provider
                                        expanded = false
                                    }
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = {
                    onClearTestResult()
                    onTestConnection(selectedProvider)
                }) {
                    Text("测试连接", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = {
                        onClearTestResult()
                        onReAnalyze(selectedProvider)
                    },
                    shape = RoundedCornerShape(50),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    Text("重新分析", style = MaterialTheme.typography.labelMedium)
                }
            }

            // 说明「测试连接」测的是什么、花多少
            if (testResult == null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "「测试连接」用已保存的配置发一句问候，验证 Key、地址与模型名，约消耗几十个 token",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (testResult != null) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = testResult,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (testResult.contains("成功")) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun SummaryTab(summary: String, onStartAnalysis: () -> Unit) {
    if (summary.isBlank()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                icon = Icons.Default.AutoAwesome,
                title = "暂无摘要",
                description = "点击下方按钮生成课堂总结",
                action = {
                    Button(onClick = onStartAnalysis, shape = RoundedCornerShape(24.dp)) {
                        Text("生成摘要")
                    }
                }
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(20.dp)) {
                    SectionLabel("课堂总结")
                    Spacer(Modifier.height(10.dp))
                    // 这里旧实现是裸 Text，数学课的摘要里
                    // `\(A-B)\cup(B-A)\)`、`**` 原样显示成一堆反斜杠和星号。
                    // 模型产出的一律走 MarkdownText（与问答回答卡同一口径）。
                    MarkdownText(
                        markdown = summary,
                        baseStyle = MaterialTheme.typography.bodyLarge,
                        lineHeight = 27.sp
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun KeyPointsTab(keyPoints: List<String>) {
    if (keyPoints.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                icon = Icons.Default.AutoAwesome,
                title = "暂无重点提取",
                description = "分析完成后，这里会按重要程度列出课堂重点"
            )
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            itemsIndexed(keyPoints) { index, point ->
                SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = String.format("%02d", index + 1),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        // 重点条目同样可能带公式（概率课的「A∪B」），
                        // 与摘要走同一个渲染器，不要退回裸 Text。
                        MarkdownText(
                            markdown = point,
                            baseStyle = MaterialTheme.typography.bodyLarge,
                            lineHeight = 24.sp,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeywordsTab(keywords: List<String>) {
    if (keywords.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            EmptyState(
                icon = Icons.Default.AutoAwesome,
                title = "暂无关键词",
                description = "分析完成后，这里会显示这节课的核心术语"
            )
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
        ) {
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    SectionLabel("核心术语")
                    Spacer(Modifier.height(12.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        keywords.forEach { keyword ->
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                            ) {
                                Text(
                                    text = keyword,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun QATab(
    qaHistory: List<com.lecturepal.app.domain.ai.AiQA>,
    isLoadingQA: Boolean,
    agentTrace: List<AgentTraceRow>,
    onCitationClick: ((Long) -> Unit)?,
    onAskQuestion: (String) -> Unit,
    onClearHistory: () -> Unit
) {
    var question by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val canSend = question.isNotBlank() && !isLoadingQA

    // 自动滚动：
    // 原实现用 layoutInfo.totalItemsCount-1 当目标，可回答落地那一刻列表还没重组完，
    // 计数里仍留着「思考气泡」，于是滚到了不存在的下标 → 被夹到内容末尾，
    // 用户一抬头看到的是长回答的后半截。现在目标由状态算，不依赖布局：
    // 回答中滚到思考气泡，回答落地滚到「问题」那一项的顶部，从头读。
    LaunchedEffect(qaHistory.size, isLoadingQA, agentTrace.size) {
        when {
            isLoadingQA -> listState.animateScrollToItem(qaHistory.size)
            qaHistory.isNotEmpty() -> listState.animateScrollToItem(qaHistory.lastIndex)
        }
    }

    fun submit(text: String) {
        if (text.isBlank() || isLoadingQA) return
        onAskQuestion(text)
        question = ""
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // 历史会落盘、也会作为追问上下文喂给模型，所以给一个显式的「重新开始」出口。
        // 只在有对话时出现，免得空页面顶部挂个没用的按钮。
        if (qaHistory.isNotEmpty() && !isLoadingQA) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 2.dp),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onClearHistory) {
                    Text(
                        "清空对话记录",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp)
        ) {
            if (qaHistory.isEmpty() && !isLoadingQA) {
                item { QAEmptyState(onPick = { submit(it) }) }
            }
            itemsIndexed(qaHistory) { _, qa ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    QuestionBubble(qa.question)
                    AnswerCard(
                        qa = qa,
                        onCitationClick = onCitationClick
                    )
                }
            }
            if (isLoadingQA) {
                item { ThinkingBubble(agentTrace) }
            }
        }

        // 输入区：贴在纸面底部的一条，用一条发丝线而不是整块深色面板分隔，
        // 免得抢走回答的视觉重心（旧版是一整块 surfaceContainerLowest 大圆角）。
        Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxWidth()) {
            Column {
                HairlineDivider()
                Row(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.Bottom
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f)
                    ) {
                        TextField(
                            value = question,
                            onValueChange = { question = it },
                            placeholder = {
                                // 已经问过一轮就明说「可以接着问」：多轮上下文已上线，
                                // 但用户不会自己发现「第三点呢」这种追问能接上。
                                Text(
                                    if (qaHistory.any { !it.isError }) "接着追问，比如「第三点呢」"
                                    else "问点这节课的事…",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            },
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp),
                            textStyle = MaterialTheme.typography.bodyLarge,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                disabledContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                                cursorColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    FilledIconButton(
                        onClick = { submit(question) },
                        enabled = canSend,
                        modifier = Modifier.size(48.dp)
                    ) {
                        if (isLoadingQA) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                        }
                    }
                }
            }
        }
    }
}

private data class ExamplePrompt(val icon: ImageVector, val text: String, val hint: String)

/**
 * 空状态的三个示例问题。每个都写明"问了能得到什么"，
 * 比一排光秃秃的 chip 更像一个能用的入口（实机截图里旧版 chip 几乎看不出可点）。
 */
private val EXAMPLE_PROMPTS = listOf(
    ExamplePrompt(Icons.Default.MenuBook, "这节课讲了什么？", "用一分钟理清整节课的脉络"),
    ExamplePrompt(Icons.Default.Lightbulb, "老师强调了哪些重点？", "挑出反复讲到的考点和结论"),
    ExamplePrompt(Icons.Default.Star, "帮我梳理一下知识脉络", "按顺序列出概念之间的推导关系")
)

/** 空状态：叠影圆形徽章 + 标题 + 三张示例问题卡（点一下直接问）。 */
@Composable
private fun QAEmptyState(onPick: (String) -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 三层同心圆做"纸片叠影"：最外一层几乎透明，视觉上像一张纸压在另一张上
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(116.dp)) {
            Box(
                Modifier
                    .size(112.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.05f), CircleShape)
            )
            Box(
                Modifier
                    .size(80.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f), CircleShape)
            )
            Box(
                Modifier
                    .size(56.dp)
                    .background(
                        Brush.linearGradient(
                            listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.tertiary
                            )
                        ),
                        CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(26.dp)
                )
            }
        }
        Spacer(Modifier.height(16.dp))
        Text(
            "就这节课问点什么",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(Modifier.height(8.dp))
        Text(
            "先翻逐字稿再回答，每条结论都带讲解时间",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(18.dp))
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            EXAMPLE_PROMPTS.forEach { prompt ->
                ExamplePromptCard(prompt, onPick)
            }
        }
    }
}

@Composable
private fun ExamplePromptCard(prompt: ExamplePrompt, onPick: (String) -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPick(prompt.text) }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    prompt.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    prompt.text,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    prompt.hint,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                Icons.Default.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/** 用户问题：右对齐实心气泡，右下角收一个小圆角做"尾巴"。 */
@Composable
private fun QuestionBubble(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp, bottomStart = 18.dp, bottomEnd = 6.dp),
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            // 短问题不该被拉成一条 86% 宽的色块：按内容收，只限最大宽度
            modifier = Modifier.widthIn(max = 300.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                lineHeight = 24.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
    }
}

/**
 * AI 回答卡：一整张"纸"卡片，而不是聊天气泡。
 *
 * 第二次重做：旧版是左侧装订脊 + 小字标题 +
 * 常驻轨迹行，信息挤在一起、正文只有 14sp，长回答读起来累。现在——
 * - 头部用渐变徽章 + 两行身份（讲忆助手 / 查了 N 处资料），回答正文升到 16sp / 26sp 行高；
 * - 工具轨迹默认收起（回答才是主角），点开才展开；
 * - 引用 chip 单独成组，前面加「跳到讲解」小标签，明确告诉用户这个能点。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnswerCard(
    qa: com.lecturepal.app.domain.ai.AiQA,
    onCitationClick: ((Long) -> Unit)?
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember { mutableStateOf(false) }
    var showSteps by remember { mutableStateOf(false) }
    // 复制成功的提示两秒后自动收回，否则"已复制"会一直挂在那里。
    LaunchedEffect(copied) {
        if (copied) {
            delay(1800)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistantAvatar(size = 30.dp, iconSize = 16.dp)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "讲忆助手",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (qa.steps.isEmpty()) "基于本课逐字稿" else "查了 ${qa.steps.size} 处资料",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Row(
                    modifier = Modifier
                        .clickable {
                            clipboard.setText(AnnotatedString(qa.answer))
                            copied = true
                        }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = "复制回答",
                        tint = if (copied) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        if (copied) "已复制" else "复制",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (copied) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            // 模型回答几乎总是 Markdown：标题、编号列表、加粗。
            // 实机截图里 `五、计算题方法` 原样显示成一堆星号，
            // 这里交给 MarkdownText 按块排版（标题放大、列表带圆点/编号、加粗加黑）。
            MarkdownText(
                markdown = qa.answer,
                baseStyle = MaterialTheme.typography.bodyLarge,
                lineHeight = 26.sp
            )

            // 时间引用：有视频才能点，没有视频就只是标签（与字幕行同一降级规则）。
            if (qa.citations.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                HairlineDivider()
                Spacer(Modifier.height(12.dp))
                Text(
                    "跳到讲解",
                    style = MaterialTheme.typography.labelSmall,
                    letterSpacing = 0.8.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    qa.citations.forEach { citation ->
                        CitationChip(
                            label = citation.label,
                            clickable = onCitationClick != null,
                            onClick = { onCitationClick?.invoke(citation.startMs) }
                        )
                    }
                }
            }

            // 工具轨迹默认收起：回答是主角，轨迹是「它是怎么查出来的」的旁注。
            if (qa.steps.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                val chevron by animateFloatAsState(
                    targetValue = if (showSteps) 180f else 0f,
                    label = "chevron"
                )
                Row(
                    modifier = Modifier
                        .clickable { showSteps = !showSteps }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(13.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "查看检索过程（${qa.steps.size} 步）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(chevron)
                    )
                }
                AnimatedVisibility(visible = showSteps) {
                    Column(
                        modifier = Modifier.padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        qa.steps.forEach { step ->
                            AgentStepRow(
                                text = traceText(step.label),
                                status = if (step.ok) TraceStatus.DONE else TraceStatus.FAILED
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 助手头像：主色 → 鼠尾草绿的斜向渐变圆，和空状态徽章同一套视觉。 */
@Composable
private fun AssistantAvatar(size: androidx.compose.ui.unit.Dp = 30.dp, iconSize: androidx.compose.ui.unit.Dp = 16.dp) {
    Box(
        modifier = Modifier
            .size(size)
            .background(
                Brush.linearGradient(
                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
                ),
                CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            Icons.Default.AutoAwesome,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** 思考中的占位卡：和正式回答同一形状，避免"转圈 → 文字"时布局跳一下。 */
@Composable
private fun ThinkingBubble(trace: List<AgentTraceRow>) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        shadowElevation = 1.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AssistantAvatar(size = 26.dp, iconSize = 14.dp)
                Spacer(Modifier.width(10.dp))
                Text(
                    if (trace.isEmpty()) "正在翻这节课的逐字稿" else "正在查资料",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                TypingDots(color = MaterialTheme.colorScheme.primary)
            }
            // 工具执行中：实时列出每一步，比一个转圈更能说明"它在干什么"。
            if (trace.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    trace.forEach { row ->
                        AgentStepRow(text = traceText(row.text), status = row.status)
                    }
                }
            }
        }
    }
}

/** 三个呼吸圆点：回答生成要几秒，静止的转圈会让页面看起来卡住。 */
@Composable
private fun TypingDots(color: Color) {
    val transition = rememberInfiniteTransition(label = "typing")
    Row(verticalAlignment = Alignment.CenterVertically) {
        repeat(3) { index ->
            val alpha by transition.animateFloat(
                initialValue = 0.25f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 600, delayMillis = index * 160),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "dot$index"
            )
            Box(
                Modifier
                    .padding(start = if (index == 0) 0.dp else 4.dp)
                    .size(5.dp)
                    .background(color.copy(alpha = alpha), CircleShape)
            )
        }
    }
}

/** 把 `search_subtitles：秩` 这类内部工具名翻成用户看得懂的话。 */
private fun traceText(label: String): String {
    val parts = label.split("：", limit = 2)
    val friendly = when (parts[0]) {
        LectureAgentTools.TOOL_SEARCH_SUBTITLES -> "检索字幕"
        LectureAgentTools.TOOL_GET_TRANSCRIPT -> "读取原文"
        LectureAgentTools.TOOL_GET_LECTURE_META -> "课程信息"
        else -> parts[0]
    }
    val detail = parts.getOrNull(1)
    return if (detail.isNullOrBlank()) friendly else "$friendly · $detail"
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Modifier.clickableNoIndication(onClick: () -> Unit): Modifier =
    this.then(
        Modifier.clickable(
            interactionSource = androidx.compose.foundation.interaction.MutableInteractionSource(),
            indication = null,
            onClick = onClick
        )
    )

@Composable
private fun ApiKeyDialog(
    currentProvider: AiProviderType,
    onDismiss: () -> Unit,
    onConfigure: (AiProviderType, String) -> Unit,
    onOpenUrl: (String) -> Unit
) {
    var selectedProvider by remember { mutableStateOf(currentProvider) }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var saveResult by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(28.dp),
        title = { Text("配置 AI API Key", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 厂商选择
                Box {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .clickableNoIndication { expanded = true }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                SectionLabel("LLM 厂商")
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    selectedProvider.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Text("▾", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    DropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        shape = RoundedCornerShape(16.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        AiProviderType.implemented.forEach { provider ->
                            DropdownMenuItem(
                                leadingIcon = {
                                    ProviderLogo(provider, Modifier.size(18.dp))
                                },
                                text = {
                                    Column {
                                        Text(provider.displayName, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            provider.description,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                trailingIcon = if (selectedProvider == provider) {
                                    {
                                        Icon(
                                            Icons.Default.Check,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else null,
                                onClick = {
                                    selectedProvider = provider
                                    expanded = false
                                    apiKey = ""
                                    saveResult = null
                                }
                            )
                        }
                    }
                }

                // API Key 输入
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it; saveResult = null },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("${selectedProvider.displayName} API Key") },
                    placeholder = { Text("sk-...") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    visualTransformation = if (showKey)
                        VisualTransformation.None
                    else
                        PasswordVisualTransformation(),
                    trailingIcon = {
                        TextButton(onClick = { showKey = !showKey }) {
                            Text(if (showKey) "隐藏" else "显示", fontSize = 11.sp)
                        }
                    }
                )

                // 获取 API Key 链接
                OutlinedButton(
                    onClick = { onOpenUrl(selectedProvider.apiKeyUrl) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("获取 ${selectedProvider.displayName} API Key", style = MaterialTheme.typography.labelMedium)
                }

                // 保存结果
                if (saveResult != null) {
                    Text(
                        saveResult!!,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }

                // 保存按钮
                Button(
                    onClick = {
                        onConfigure(selectedProvider, apiKey)
                        saveResult = "${selectedProvider.displayName} 配置完成"
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    enabled = apiKey.isNotBlank(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("保存配置")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

/**
 * Agent 工具轨迹的一行：运行中转圈、完成打勾、失败打叉。
 *
 * 用图标 + 文字而不是进度条，是因为工具调用是离散事件（0.3~3 秒一次），
 * 用户需要的是「它查了什么」，不是「完成百分之几」。
 *
 * 不再给每行套小纸条底色：回答卡里已经有一层卡面，
 * 每行再加一块 surfaceContainerHigh 会显得碎；这里用裸行 + 状态图标，
 * 整组由外面的折叠区承担层次。
 */
@Composable
private fun AgentStepRow(text: String, status: TraceStatus) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
            when (status) {
                TraceStatus.RUNNING -> CircularProgressIndicator(
                    modifier = Modifier.size(11.dp),
                    strokeWidth = 1.5.dp,
                    color = MaterialTheme.colorScheme.primary
                )
                TraceStatus.DONE -> Icon(
                    Icons.Default.Check,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(13.dp)
                )
                TraceStatus.FAILED -> Icon(
                    Icons.Default.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(13.dp)
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 时间引用 chip：`[12:34]`，有视频时可点击跳到那一刻。 */
@Composable
private fun CitationChip(label: String, clickable: Boolean, onClick: () -> Unit) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f),
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.secondary.copy(alpha = 0.30f)),
        modifier = Modifier
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

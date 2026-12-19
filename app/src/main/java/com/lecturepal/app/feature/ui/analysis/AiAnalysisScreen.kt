package com.lecturepal.app.feature.ui.analysis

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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.feature.ui.analysis.AiAnalysisViewModel.UiState
import com.lecturepal.app.feature.ui.components.EmptyState
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.PillTabRow
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.SurfaceCard

/**
 * AI 分析页。
 *
 * 2026-12-17 视觉精修（软著说明书截图用）：
 * - TabRow 换成分段胶囊；四个 Tab 的排版各自做了信息设计：
 *   总结用大行高正文卡、重点用编号徽标列表、关键词用流式标签云、问答用聊天气泡。
 * - 「AI 服务」配置条从一张塞满下拉框和两个按钮的灰卡，改成
 *   「厂商胶囊（点开菜单）+ 测试连接 + 重新分析」一行，视觉权重更低。
 * - 所有空 / 加载 / 未配置 / 失败状态统一走 EmptyState，配色走语义色
 *   （此前测试结果成功色是硬编码的 0xFF4CAF50）。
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
            3 -> QATab(qaHistory, isLoadingQA, agentTrace, onCitationClick, onAskQuestion)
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
                    Text("测试", style = MaterialTheme.typography.labelMedium)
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
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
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
                        Text(
                            text = point,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QATab(
    qaHistory: List<com.lecturepal.app.domain.ai.AiQA>,
    isLoadingQA: Boolean,
    agentTrace: List<AgentTraceRow>,
    onCitationClick: ((Long) -> Unit)?,
    onAskQuestion: (String) -> Unit
) {
    var question by remember { mutableStateOf("") }

    Column(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (qaHistory.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth().padding(top = 40.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            IconBadge(
                                icon = Icons.Default.AutoAwesome,
                                size = 56.dp,
                                container = MaterialTheme.colorScheme.primaryContainer,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                iconSize = 26.dp
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                "就这节课的内容提问",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                "例如：这节课讲了哪些公式？",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            itemsIndexed(qaHistory) { _, qa ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    // 用户问题：右对齐
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        Surface(
                            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomStart = 20.dp, bottomEnd = 6.dp),
                            color = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.fillMaxWidth(0.82f)
                        ) {
                            Text(
                                text = qa.question,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                    }
                    // AI 回答：左对齐
                    Row(modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            shape = RoundedCornerShape(topStart = 6.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth(0.9f)
                        ) {
                            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Default.AutoAwesome,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        "AI",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                // Agent 轨迹：让用户看到「它是怎么查出来的」，而不是一个黑盒答案。
                                if (qa.steps.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                        qa.steps.forEach { step ->
                                            AgentStepRow(
                                                text = step.label,
                                                status = if (step.ok) TraceStatus.DONE else TraceStatus.FAILED
                                            )
                                        }
                                    }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = qa.answer,
                                    style = MaterialTheme.typography.bodyMedium,
                                    lineHeight = 22.sp
                                )
                                // 时间引用：有视频才能点，没有视频就只是标签（与字幕行同一降级规则）。
                                if (qa.citations.isNotEmpty()) {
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
                            }
                        }
                    }
                }
            }
            if (isLoadingQA) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (agentTrace.isEmpty()) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    "AI 正在思考…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            // 工具执行中：把每一步实时列出来，比一个转圈更能说明「它在干什么」。
                            agentTrace.forEach { row -> AgentStepRow(text = row.text, status = row.status) }
                        }
                    }
                }
            }
        }

        // 输入栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                placeholder = {
                    Text(
                        "输入你的问题",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                singleLine = true,
                shape = CircleShape,
                textStyle = MaterialTheme.typography.bodyMedium,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    cursorColor = MaterialTheme.colorScheme.primary
                )
            )
            Spacer(Modifier.width(10.dp))
            FilledIconButton(
                onClick = {
                    onAskQuestion(question)
                    question = ""
                },
                enabled = question.isNotBlank() && !isLoadingQA,
                modifier = Modifier.size(48.dp)
            ) {
                if (isLoadingQA) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                }
            }
        }
    }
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
 */
@Composable
private fun AgentStepRow(text: String, status: TraceStatus) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        when (status) {
            TraceStatus.RUNNING -> CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp,
                color = MaterialTheme.colorScheme.primary
            )
            TraceStatus.DONE -> Icon(
                Icons.Default.Check,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.tertiary,
                modifier = Modifier.size(12.dp)
            )
            TraceStatus.FAILED -> Icon(
                Icons.Default.Close,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(12.dp)
            )
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2
        )
    }
}

/** 时间引用 chip：`[12:34]`，有视频时可点击跳到那一刻。 */
@Composable
private fun CitationChip(label: String, clickable: Boolean, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(12.dp)
            )
            Spacer(Modifier.width(3.dp))
            Text(label, style = MaterialTheme.typography.labelSmall)
        }
    }
}

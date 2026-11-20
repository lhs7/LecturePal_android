package com.lecturepal.app.feature.ui.analysis

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiAnalysisScreen(
    lectureId: String,
    onBack: () -> Unit,
    viewModel: AiAnalysisViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectedTab by viewModel.selectedTab.collectAsState()
    val qaHistory by viewModel.qaHistory.collectAsState()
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
        topBar = {
            TopAppBar(
                title = { Text("AI 分析") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.KeyboardArrowLeft, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.showApiKeyDialog() }) {
                        Icon(Icons.Default.Settings, contentDescription = "API 配置")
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
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.height(64.dp), tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(16.dp))
                            Text("AI 讲座分析", style = MaterialTheme.typography.headlineSmall)
                            Spacer(Modifier.height(8.dp))
                            Text("点击下方按钮开始分析", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(24.dp))
                            Button(onClick = { viewModel.startAnalysis(lectureId) }) {
                                Text("开始分析")
                            }
                        }
                    }
                }
                is UiState.Loading -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator()
                            Spacer(Modifier.height(16.dp))
                            Text("AI 分析中...")
                        }
                    }
                }
                is UiState.NotConfigured -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Default.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(64.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                "请先配置 AI 服务",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "需要配置 LLM 厂商的 API Key 才能使用 AI 分析功能",
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 32.dp)
                            )
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { viewModel.showApiKeyDialog() }) {
                                Text("去配置")
                            }
                        }
                    }
                }
                is UiState.NoData -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("暂无分析结果", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(16.dp))
                            Button(onClick = { viewModel.startAnalysis(lectureId) }) {
                                Text("开始 AI 分析")
                            }
                        }
                    }
                }
                is UiState.Success -> {
                    AnalysisContent(
                        result = state.result,
                        isLoadingQA = state.isLoadingQA,
                        selectedTab = selectedTab,
                        qaHistory = qaHistory,
                        providerType = providerType,
                        testResult = testResult,
                        onTabSelected = { viewModel.selectTab(it) },
                        onAskQuestion = { viewModel.askQuestion(it) },
                        onStartAnalysis = { viewModel.startAnalysis(lectureId) },
                        onReAnalyze = { viewModel.reAnalyze(lectureId, it) },
                        onTestConnection = { viewModel.testConnection(it) },
                        onClearTestResult = { viewModel.clearTestResult() }
                    )
                }
                is UiState.Error -> {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("分析失败: ${state.message}", color = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.height(16.dp))
                            OutlinedButton(onClick = { viewModel.startAnalysis(lectureId) }) {
                                Text("重试")
                            }
                        }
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
    providerType: AiProviderType,
    testResult: String?,
    onTabSelected: (Int) -> Unit,
    onAskQuestion: (String) -> Unit,
    onStartAnalysis: () -> Unit,
    onReAnalyze: (AiProviderType) -> Unit,
    onTestConnection: (AiProviderType) -> Unit,
    onClearTestResult: () -> Unit
) {
    val tabs = listOf("总结", "重点", "关键词", "问答")

    Column(Modifier.fillMaxSize()) {
        // Provider 选择器 + 重新分析
        ProviderReAnalyzeBar(
            currentProvider = providerType,
            testResult = testResult,
            onReAnalyze = onReAnalyze,
            onTestConnection = onTestConnection,
            onClearTestResult = onClearTestResult
        )

        TabRow(selectedTabIndex = selectedTab) {
            tabs.forEachIndexed { index, title ->
                Tab(
                    selected = selectedTab == index,
                    onClick = { onTabSelected(index) },
                    text = { Text(title) }
                )
            }
        }

        when (selectedTab) {
            0 -> SummaryTab(result.summary, onStartAnalysis)
            1 -> KeyPointsTab(result.keyPoints)
            2 -> KeywordsTab(result.keywords)
            3 -> QATab(qaHistory, isLoadingQA, onAskQuestion)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    var isTesting by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("AI 服务", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                // Provider 下拉
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedProvider.displayName,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.width(140.dp).menuAnchor(MenuAnchorType.PrimaryNotEditable),
                        textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
                        singleLine = true
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        AiProviderType.implemented.forEach { provider ->
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(provider.displayName, fontSize = 13.sp)
                                        Text(provider.description, fontSize = 10.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                },
                                onClick = {
                                    selectedProvider = provider
                                    expanded = false
                                }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // 重新分析
                Button(
                    onClick = {
                        onClearTestResult()
                        onReAnalyze(selectedProvider)
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("重新分析", fontSize = 12.sp)
                }
                // 测试连接
                OutlinedButton(
                    onClick = {
                        isTesting = true
                        onTestConnection(selectedProvider)
                    },
                    modifier = Modifier.weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("测试连接", fontSize = 12.sp)
                }
            }

            // 测试结果
            if (testResult != null) {
                Spacer(Modifier.height(4.dp))
                Text(
                    testResult,
                    fontSize = 12.sp,
                    color = if (testResult.contains("成功"))
                        Color(0xFF4CAF50)
                    else
                        MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun SummaryTab(summary: String, onStartAnalysis: () -> Unit) {
    if (summary.isBlank()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("暂无摘要", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onStartAnalysis) {
                    Text("生成摘要")
                }
            }
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Text(
                    text = summary,
                    modifier = Modifier.padding(16.dp),
                    fontSize = 15.sp,
                    lineHeight = 24.sp
                )
            }
        }
    }
}

@Composable
private fun KeyPointsTab(keyPoints: List<String>) {
    if (keyPoints.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无重点提取", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(keyPoints) { point ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text("•", fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(point, fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun KeywordsTab(keywords: List<String>) {
    if (keywords.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("暂无关键词", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    } else {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp)
        ) {
            // FlowRow-like layout using multiple rows
            val chunks = keywords.chunked(3)
            chunks.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    row.forEach { keyword ->
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                        ) {
                            Text(
                                text = keyword,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                fontSize = 13.sp
                            )
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun QATab(
    qaHistory: List<com.lecturepal.app.domain.ai.AiQA>,
    isLoadingQA: Boolean,
    onAskQuestion: (String) -> Unit
) {
    var question by remember { mutableStateOf("") }

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        // 问答历史
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (qaHistory.isEmpty()) {
                item {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Text("输入问题开始 AI 问答", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            items(qaHistory) { qa ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("问: ${qa.question}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                        Spacer(Modifier.height(4.dp))
                        Text("答: ${qa.answer}", fontSize = 14.sp, lineHeight = 20.sp)
                    }
                }
            }
        }

        // 输入框
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("输入问题...") },
                singleLine = true,
                shape = RoundedCornerShape(24.dp)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = {
                    onAskQuestion(question)
                    question = ""
                },
                enabled = question.isNotBlank() && !isLoadingQA,
                shape = RoundedCornerShape(24.dp)
            ) {
                if (isLoadingQA) {
                    CircularProgressIndicator(modifier = Modifier.width(20.dp).height(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Default.Chat, contentDescription = "发送")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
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
    var isSaving by remember { mutableStateOf(false) }
    var saveResult by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("配置 AI API Key", fontWeight = FontWeight.Bold)
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 厂商选择
                ExposedDropdownMenuBox(
                    expanded = expanded,
                    onExpandedChange = { expanded = it }
                ) {
                    OutlinedTextField(
                        value = selectedProvider.displayName,
                        onValueChange = {},
                        readOnly = true,
                        modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable),
                        label = { Text("LLM 厂商") },
                        trailingIcon = {
                            ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                        }
                    )
                    ExposedDropdownMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false }
                    ) {
                        AiProviderType.implemented.forEach { provider ->
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column {
                                            Text(provider.displayName)
                                            Text(
                                                provider.description,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        if (selectedProvider == provider) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                },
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
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(
                        Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("获取 ${selectedProvider.displayName} API Key", fontSize = 13.sp)
                }

                // 保存结果
                if (saveResult != null) {
                    Text(
                        saveResult!!,
                        fontSize = 13.sp,
                        color = if (saveResult!!.contains("成功"))
                            MaterialTheme.colorScheme.primary
                        else
                            MaterialTheme.colorScheme.error
                    )
                }

                // 保存按钮
                Button(
                    onClick = {
                        isSaving = true
                        onConfigure(selectedProvider, apiKey)
                        isSaving = false
                        saveResult = "${selectedProvider.displayName} 配置完成"
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isSaving && apiKey.isNotBlank()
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
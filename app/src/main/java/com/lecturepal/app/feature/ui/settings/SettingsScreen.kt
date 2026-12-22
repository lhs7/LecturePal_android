package com.lecturepal.app.feature.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.RecordVoiceOver
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.lecturepal.R
import com.lecturepal.app.domain.ai.AiProviderRegion
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.feature.ui.components.ChipTone
import com.lecturepal.app.feature.ui.components.IconBadge
import com.lecturepal.app.feature.ui.components.LectureTopBar
import com.lecturepal.app.feature.ui.components.ProviderLogo
import com.lecturepal.app.feature.ui.components.SectionLabel
import com.lecturepal.app.feature.ui.components.StatusChip
import com.lecturepal.app.feature.ui.components.SurfaceCard

/**
 * 设置页。
 *
 * 2026-12-17 视觉精修（软著说明书截图用）：
 * - 厂商选择从下拉框改成三张可选卡片（图标 + 名称 + 模型说明 + 单选圆点），
 *   一屏就能看清支持哪三家、当前选的是哪家、哪家已经配过 Key。
 * - 表单收进一张卡：Key / Model / Base URL 依次排列，保存结果用语义色横幅回显。
 * - 关于区单独成卡，写明版本、系统要求与“Key 只存本机”。
 * 保存逻辑、Keystore 失效处理、保存失败回显均保持原样。
 */

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    viewModel: SettingsViewModel = hiltViewModel()
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val scrollState = rememberScrollState()

    // 外层 AppNavigation 的 Scaffold 已经把底部导航栏占位扣掉了；
    // 这里若再按系统栏算一次 inset，内容就会离导航栏空出一条 48dp 的缝。
    // 顶栏自己带 statusBarsPadding，所以顶部也不需要这里补。
    Scaffold(
        contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { LectureTopBar(title = "设置", onBack = onBack) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState)
                .padding(horizontal = 20.dp)
        ) {
            Spacer(Modifier.height(8.dp))

            // 当前配置状态
            StatusHero(configuredProvider = uiState.configuredProvider)

            Spacer(Modifier.height(20.dp))
            SectionLabel("LLM 厂商")
            Spacer(Modifier.height(8.dp))
            ProviderSelector(
                providers = uiState.providers,
                selectedProvider = uiState.selectedProvider,
                configuredProvider = uiState.configuredProvider,
                onSelect = { viewModel.selectProvider(it) }
            )

            Spacer(Modifier.height(24.dp))
            SectionLabel("凭据")
            Spacer(Modifier.height(10.dp))

            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(
                            icon = Icons.Default.Key,
                            size = 36.dp,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            iconSize = 18.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                "${uiState.selectedProvider.displayName} API Key",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                uiState.selectedProvider.description,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // 已配置的 API Key 显示掩码
                    if (uiState.maskedApiKey != null && uiState.apiKey.isBlank()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    MaterialTheme.colorScheme.surfaceContainerLow,
                                    RoundedCornerShape(10.dp)
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "当前：${uiState.maskedApiKey}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                    }

                    var showKey by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = uiState.apiKey,
                        onValueChange = { viewModel.updateApiKey(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = {
                            Text(if (uiState.maskedApiKey != null) "新 API Key（留空保持不变）" else "API Key")
                        },
                        placeholder = { Text("sk-...") },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        visualTransformation = if (showKey)
                            VisualTransformation.None
                        else
                            PasswordVisualTransformation(),
                        trailingIcon = {
                            TextButton(onClick = { showKey = !showKey }) {
                                Text(if (showKey) "隐藏" else "显示", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    )

                    Spacer(Modifier.height(10.dp))

                    OutlinedTextField(
                        value = uiState.model,
                        onValueChange = { viewModel.updateModel(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Model") },
                        placeholder = { Text(uiState.selectedProvider.defaultModel) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )

                    Spacer(Modifier.height(10.dp))

                    OutlinedTextField(
                        value = uiState.baseUrl,
                        onValueChange = { viewModel.updateBaseUrl(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Base URL") },
                        placeholder = { Text(uiState.selectedProvider.defaultBaseUrl) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp)
                    )

                    Spacer(Modifier.height(16.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val intent = viewModel.openApiKeyUrl()
                                context.startActivity(intent)
                            },
                            modifier = Modifier.weight(1f).height(48.dp),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("获取 Key", style = MaterialTheme.typography.labelMedium)
                        }
                        Button(
                            onClick = { viewModel.saveConfig() },
                            modifier = Modifier.weight(1f).height(48.dp),
                            enabled = !uiState.isSaving &&
                                (uiState.apiKey.isNotBlank() || uiState.maskedApiKey != null),
                            shape = RoundedCornerShape(14.dp)
                        ) {
                            if (uiState.isSaving) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Text("保存配置", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    // 测试连接（2026-12-20）：保存完当场验证 Key/地址/模型是否可用。
                    // 用户此前踩过「Key 多了个空格 → 401」，界面只回一句 HTTP 错误，
                    // 所以这里把「测什么、花多少」写在按钮旁边。
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "测试连接",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "用已保存的配置发一句问候，约消耗几十个 token",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = { viewModel.testConnection() },
                            enabled = !uiState.isTesting && uiState.configuredProvider != null
                        ) {
                            if (uiState.isTesting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("测试", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    if (uiState.testResult != null) {
                        val testOk = uiState.testResult!!.startsWith("连接成功")
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (testOk) Icons.Default.Check else Icons.Default.Info,
                                contentDescription = null,
                                tint = if (testOk) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                uiState.testResult!!,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (testOk) MaterialTheme.colorScheme.tertiary
                                else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            }

            // 保存结果
            if (uiState.saveResult != null) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = if (uiState.isSaveSuccess) MaterialTheme.colorScheme.tertiaryContainer
                    else MaterialTheme.colorScheme.errorContainer,
                    contentColor = if (uiState.isSaveSuccess) MaterialTheme.colorScheme.onTertiaryContainer
                    else MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            if (uiState.isSaveSuccess) Icons.Default.Check else Icons.Default.Info,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            uiState.saveResult!!,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            SectionLabel("识别热词")
            Spacer(Modifier.height(10.dp))

            // 2026-12-19：ASR 换成 modified_beam_search 后支持热词加权。
            // 课程名 / 专业术语 / 人名这些模型最容易听错的词，填进来能显著提高召回。
            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconBadge(
                            icon = Icons.Default.RecordVoiceOver,
                            size = 36.dp,
                            container = MaterialTheme.colorScheme.secondaryContainer,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            iconSize = 18.dp
                        )
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(
                                "课堂术语",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "课程名、专业术语、老师姓名等容易听错的词",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    OutlinedTextField(
                        value = uiState.hotwords,
                        onValueChange = { viewModel.updateHotwords(it) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("热词（逗号或换行分隔）") },
                        placeholder = { Text("解析几何，傅里叶变换，泰勒展开") },
                        minLines = 3,
                        shape = RoundedCornerShape(14.dp),
                        supportingText = {
                            Text(
                                "已填 ${uiState.hotwordsCount} 个 · 仅中文术语生效 · 上限 60 个",
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )

                    Spacer(Modifier.height(10.dp))

                    Button(
                        onClick = { viewModel.saveHotwords() },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Text("保存热词", style = MaterialTheme.typography.labelMedium)
                    }

                    if (uiState.hotwordsSaveResult != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = uiState.hotwordsSaveResult ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (uiState.isHotwordsSaved) MaterialTheme.colorScheme.tertiary
                            else MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
            SectionLabel("关于")
            Spacer(Modifier.height(10.dp))

            SurfaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // 2026-12-22：关于区改用 App 自己的图标（原先是一个通用星星，
                        // 和「讲忆」没有关系）。直接取启动图标的前景图，圆角裁切。
                        Image(
                            painter = painterResource(R.drawable.ic_launcher_foreground),
                            contentDescription = null,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(12.dp))
                        )
                        Spacer(Modifier.width(14.dp))
                        Column {
                            Text(
                                "讲忆 LecturePal",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                "v1.0.0 · 支持 Android 10 及以上",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Row(verticalAlignment = Alignment.Top) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.tertiary,
                            modifier = Modifier.size(15.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "AI 分析需要配置至少一个 LLM 厂商的 API Key。" +
                                "所有 API Key 使用 Android Keystore 加密后仅存储在本机，" +
                                "不会上传到任何服务器。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            lineHeight = 18.sp
                        )
                    }
                }
            }

            Spacer(Modifier.height(32.dp))
        }
    }
}

/**
 * AI 服务状态：一行式状态条（2026-12-20 重做）。
 *
 * 🔴 原先是一整块主色填充的大卡 + 44dp 图标，用户评价「界面很丑」。
 * 状态信息只需要「一行 + 一个圆点」：整块染色把真正要操作的厂商选择压成了配角。
 * 按 CLAUDE.md「状态卡用 6dp 圆点表达状态，不整串染色」的约定收成一行。
 */
@Composable
private fun StatusHero(configuredProvider: AiProviderType?) {
    val configured = configuredProvider != null
    SurfaceCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .background(
                        if (configured) MaterialTheme.colorScheme.tertiary
                        else MaterialTheme.colorScheme.outlineVariant,
                        CircleShape
                    )
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (configured) "AI 服务已就绪" else "尚未配置 AI 服务",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (configured) "当前使用 ${configuredProvider!!.displayName}"
                    else "配置后可生成摘要、重点与问答",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            StatusChip(
                text = if (configured) "已配置" else "未配置",
                tone = if (configured) ChipTone.Success else ChipTone.Neutral,
                showDot = false
            )
        }
    }
}

/**
 * 厂商选择：按「国内 / 海外」分组的胶囊（Logo + 名称），选中填主色容器，
 * 已配置的加一个小圆点。
 *
 * 🔴 2026-12-22 扩到 11 家国产 + 3 家海外：平铺会变成一大片没有层次的胶囊，
 * 所以按归属分两段，国产在前（用户在国内，Key 与网络都更顺）。
 * 顺序由 `AiProviderType.implemented`（枚举顺序）决定，这里不另排序。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderSelector(
    providers: List<AiProviderType>,
    selectedProvider: AiProviderType,
    configuredProvider: AiProviderType?,
    onSelect: (AiProviderType) -> Unit
) {
    AiProviderRegion.entries.forEach { region ->
        val group = providers.filter { it.region == region }
        if (group.isEmpty()) return@forEach
        // 小一号的分组标题：外层「LLM 厂商」是 SectionLabel，这里再同级重复会没有层次
        Text(
            text = region.label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.75f),
            letterSpacing = 1.sp
        )
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            group.forEach { provider ->
                val selected = provider == selectedProvider
                Surface(
                    shape = CircleShape,
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow,
                    contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    border = BorderStroke(
                        1.dp,
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
                    ),
                    modifier = Modifier
                        .height(40.dp)
                        .clickable { onSelect(provider) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ProviderLogo(provider, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(provider.displayName, style = MaterialTheme.typography.labelMedium)
                        if (configuredProvider == provider) {
                            Spacer(Modifier.width(6.dp))
                            Box(
                                Modifier
                                    .size(6.dp)
                                    .background(MaterialTheme.colorScheme.tertiary, CircleShape)
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
    Text(
        text = selectedProvider.description,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

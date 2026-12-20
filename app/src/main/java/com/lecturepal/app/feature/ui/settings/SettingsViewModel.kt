package com.lecturepal.app.feature.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lecturepal.app.core.EncryptedPrefsManager
import com.lecturepal.app.data.local.AsrPrefs
import com.lecturepal.app.domain.ai.AiProviderType
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SettingsUiState(
    // 只列出已实现的 provider；未实现的（DeepSeek/Qwen/智谱/Moonshot/百川）
    // 此前会被误映射到 OpenAI，现在直接不提供选择
    val providers: List<AiProviderType> = AiProviderType.implemented,
    val selectedProvider: AiProviderType = AiProviderType.OPEN_AI,
    val apiKey: String = "",
    val model: String = "",
    val baseUrl: String = "",
    val configuredProvider: AiProviderType? = null,
    val maskedApiKey: String? = null,
    val isSaving: Boolean = false,
    val saveResult: String? = null,
    val isSaveSuccess: Boolean = false,
    // 识别热词（2026-12-19）：原始输入 + 解析后的条数，条数实时回显让用户知道有没有生效
    val hotwords: String = "",
    val hotwordsCount: Int = 0,
    val hotwordsSaveResult: String? = null,
    val isHotwordsSaved: Boolean = false
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val aiAnalysisUseCase: AiAnalysisUseCase,
    private val encryptedPrefs: EncryptedPrefsManager,
    private val asrPrefs: AsrPrefs
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        refreshState()
    }

    private fun refreshState() {
        val currentProviderId = encryptedPrefs.getCurrentProvider()
        val currentProvider = currentProviderId?.let { id ->
            AiProviderType.entries.find { it.name == id }
        }
        val maskedKey = currentProviderId?.let { encryptedPrefs.getMaskedApiKey(it) }
        val savedModel = currentProviderId?.let { encryptedPrefs.getModel(it) }
        val savedBaseUrl = currentProviderId?.let { encryptedPrefs.getBaseUrl(it) }
        val savedHotwords = asrPrefs.getRawHotwords()

        _uiState.value = _uiState.value.copy(
            configuredProvider = currentProvider,
            selectedProvider = currentProvider ?: AiProviderType.OPEN_AI,
            maskedApiKey = maskedKey,
            model = savedModel ?: (currentProvider?.defaultModel ?: ""),
            baseUrl = savedBaseUrl ?: (currentProvider?.defaultBaseUrl ?: ""),
            hotwords = savedHotwords,
            hotwordsCount = asrPrefs.parseHotwords(savedHotwords).size
        )
    }

    fun updateHotwords(raw: String) {
        _uiState.value = _uiState.value.copy(
            hotwords = raw,
            hotwordsCount = asrPrefs.parseHotwords(raw).size,
            hotwordsSaveResult = null,
            isHotwordsSaved = false
        )
    }

    fun saveHotwords() {
        val raw = _uiState.value.hotwords
        // 落盘是文件 IO（写 files/asr/hotwords.txt），别在 Main 线程上做
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                asrPrefs.saveHotwords(raw)
                asrPrefs.parseHotwords(raw).size
            }
            _uiState.value = _uiState.value.copy(
                hotwordsCount = count,
                hotwordsSaveResult = if (count == 0) "已清空，下次识别不再使用热词"
                else "已保存 $count 个热词，下次转写生效",
                isHotwordsSaved = true
            )
        }
    }

    fun selectProvider(provider: AiProviderType) {
        val savedModel = encryptedPrefs.getModel(provider.name)
        val savedBaseUrl = encryptedPrefs.getBaseUrl(provider.name)
        val maskedKey = encryptedPrefs.getMaskedApiKey(provider.name)
        _uiState.value = _uiState.value.copy(
            selectedProvider = provider,
            apiKey = "",
            model = savedModel ?: provider.defaultModel,
            baseUrl = savedBaseUrl ?: provider.defaultBaseUrl,
            maskedApiKey = maskedKey,
            saveResult = null
        )
    }

    fun updateApiKey(key: String) {
        _uiState.value = _uiState.value.copy(apiKey = key, saveResult = null)
    }

    fun updateModel(model: String) {
        _uiState.value = _uiState.value.copy(model = model, saveResult = null)
    }

    fun updateBaseUrl(baseUrl: String) {
        _uiState.value = _uiState.value.copy(baseUrl = baseUrl, saveResult = null)
    }

    fun saveConfig() {
        val state = _uiState.value
        if (state.apiKey.isBlank() && state.maskedApiKey == null) {
            _uiState.value = state.copy(saveResult = "API Key 不能为空", isSaveSuccess = false)
            return
        }

        _uiState.value = state.copy(isSaving = true, saveResult = null)
        viewModelScope.launch {
            try {
                val provider = state.selectedProvider
                // 🔴 三个 setter 现在都返回 Boolean：Keystore 运行期失效时加密会失败并
                // 丢弃写入，此前无条件显示「已保存」，用户陷入「保存成功但一直提示请先配置」。
                var saved = true
                // 保存 API Key（如果有新输入）
                if (state.apiKey.isNotBlank()) {
                    saved = encryptedPrefs.saveApiKey(provider.name, state.apiKey) && saved
                }
                // 保存 Model
                if (state.model.isNotBlank()) {
                    saved = encryptedPrefs.saveModel(provider.name, state.model) && saved
                }
                // 保存 Base URL
                if (state.baseUrl.isNotBlank()) {
                    saved = encryptedPrefs.saveBaseUrl(provider.name, state.baseUrl) && saved
                }
                if (!saved) {
                    _uiState.value = _uiState.value.copy(
                        isSaving = false,
                        saveResult = "保存失败：本机加密存储不可用，请重启应用后重试",
                        isSaveSuccess = false
                    )
                    return@launch
                }
                // 设置当前 Provider
                encryptedPrefs.setCurrentProvider(provider.name)

                // 同步到 AI 分析用例
                if (state.apiKey.isNotBlank()) {
                    aiAnalysisUseCase.configureProvider(provider, state.apiKey)
                }

                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    configuredProvider = provider,
                    apiKey = "",
                    maskedApiKey = encryptedPrefs.getMaskedApiKey(provider.name),
                    saveResult = "${provider.displayName} 配置已保存",
                    isSaveSuccess = true
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(
                    isSaving = false,
                    saveResult = "配置失败: ${e.message}",
                    isSaveSuccess = false
                )
            }
        }
    }

    fun openApiKeyUrl(): Intent {
        val url = _uiState.value.selectedProvider.apiKeyUrl
        return Intent(Intent.ACTION_VIEW, Uri.parse(url))
    }

    fun clearSaveResult() {
        _uiState.value = _uiState.value.copy(saveResult = null)
    }
}
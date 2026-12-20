package com.lecturepal.app.data.local

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 课堂热词的存储与格式（2026-12-19 加，配合 ASR 的 modified_beam_search）。
 *
 * 为什么单独一个 SharedPreferences，而不是塞进 [com.lecturepal.app.core.EncryptedPrefsManager]：
 * 那里存的是 API Key 密文，每个值都要过 Keystore AES/GCM；热词是明文、要频繁改写，
 * 走加密通道只会多一层「Keystore 失效就丢配置」的风险。
 *
 * 热词文本格式（sherpa-onnx 规定）：
 *   一行一个词组，词组内**每个汉字用空格分开**，例如「解析 几何」要写成 `解 析 几 何`。
 *   cjkchar 建模单元下 sherpa 按字查 tokens.txt，空格是唯一的分隔符。
 *
 * 🔴 不落文件：模型是用 `newFromAsset` 从 AssetManager 加载的，sherpa v2.0.4 校验
 * `hotwords_file` 时用 `FileExists(AAssetManager*, path)` —— **只查 APK 资产，不回落
 * 文件系统**（sherpa-onnx/csrc/file-utils.cc）。此前把热词写到 filesDir 再传路径，
 * 原生侧判定「文件不存在」，识别器直接构造失败，整场转写降级成「模型不可用」。
 * 现在热词随每条 stream 传入（`OnlineRecognizer.createStream(hotwords)`），
 * 顺带的好处是改热词**不需要重建识别器**。
 *
 * 🔴 英文术语暂不支持：本模型的英文是 BPE 子词（`▁AS` / `▁COMP` 这种），
 * 要拆成子词得带 `bpe.vocab`（assets 里没有，约 200KB 起），且 cjkchar 单元下
 * 拉丁字符本来就不会被编码进热词。所以这里只输出中文词组，设置页文案也如实写明。
 */
@Singleton
class AsrPrefs @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        // 旧版本（12-19 首版）把热词落成 files/asr/hotwords.txt 交给 sherpa，现已不用。
        // 清掉避免有人看到文件以为它还在生效。
        runCatching { File(context.filesDir, LEGACY_HOTWORDS_FILE).delete() }
    }

    companion object {
        private const val TAG = "LecturePal_AsrPrefs"
        private const val PREFS_NAME = "lecturepal_asr_prefs"
        private const val KEY_HOTWORDS = "hotwords_raw"
        private const val LEGACY_HOTWORDS_FILE = "asr/hotwords.txt"

        /** 热词条数上限：太多会拉低整体准确率（每个 token 都被加分）。 */
        const val MAX_HOTWORDS = 60

        private val SEPARATORS = Regex("[,，、;；\\s]+")

        /**
         * 解析成词组列表：去掉空串、去重、截到 [MAX_HOTWORDS] 条。
         * 纯函数（不碰磁盘），供设置页实时预览条数与 JVM 单测直接调用。
         */
        fun parseHotwords(raw: String): List<String> {
            if (raw.isBlank()) return emptyList()
            return raw.split(SEPARATORS)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(MAX_HOTWORDS)
        }

        /**
         * 热词文本 —— 直接喂给 `OnlineRecognizer.createStream(hotwords)`：
         * 一行一个词组，词组内每个字用空格分开。没有热词时是空串。
         *
         * 纯函数，便于 JVM 单测锁死格式（写错格式 sherpa 不报错，只是静默不生效）。
         */
        fun buildHotwordsText(phrases: List<String>): String {
            if (phrases.isEmpty()) return ""
            return phrases.joinToString("\n") { phrase ->
                // 中文按字拆；英文字母/数字会被拆成单个字符（不会命中，但格式仍合法）
                phrase.toCharArray().joinToString(" ")
            }
        }
    }

    /** 用户原始输入（可能是「解析几何，微积分」这种混排）。 */
    fun getRawHotwords(): String = prefs.getString(KEY_HOTWORDS, "") ?: ""

    fun parseHotwords(raw: String): List<String> = Companion.parseHotwords(raw)

    /** 当前热词对应的 stream 热词文本；没有热词时是空串（调用方按不启用处理）。 */
    fun hotwordsText(): String = Companion.buildHotwordsText(parseHotwords(getRawHotwords()))

    fun saveHotwords(raw: String) {
        prefs.edit().putString(KEY_HOTWORDS, raw).apply()
        android.util.Log.d(TAG, "HOTWORDS_SAVED count=${parseHotwords(raw).size}")
    }
}

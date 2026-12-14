package com.lecturepal.service

import android.content.Context
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/**
 * Sherpa-ONNX 模型资源管理（由原 VoskModelAssets 迁移而来）
 *
 * 负责：
 *  1. 校验 assets 中 Sherpa 模型文件是否齐全（tokens.txt + encoder/decoder/joiner onnx）；
 *  2. 构建 OnlineRecognizerConfig（统一入口，避免各调用方拼配置漂移）。
 *
 * Sherpa 与旧 Vosk 的关键区别：模型直接从 AssetManager 加载（newFromAsset），
 * 无需像 Kaldi Model() 那样复制到 filesDir，因此这里只做"存在性校验"，不做复制。
 *
 * 模型：sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20
 *  - 中英双语（适配中文讲课夹带英文术语的常见场景）
 *  - Zipformer transducer，int8 encoder/joiner + fp32 decoder（~95MB）
 *  - 文件清单见 [download_sherpa_model.bat]，下载后放入 app/src/main/assets/
 */
object SherpaModelAssets {

    const val MODEL_ASSET_DIR = "sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20"

    // int8 encoder/joiner + fp32 decoder：体积/精度折中（官方 type 8 配置）
    const val ENCODER_FILE = "encoder-epoch-99-avg-1.int8.onnx"
    const val DECODER_FILE = "decoder-epoch-99-avg-1.onnx"
    const val JOINER_FILE = "joiner-epoch-99-avg-1.int8.onnx"
    const val TOKENS_FILE = "tokens.txt"

    private const val SAMPLE_RATE = 16000
    private const val FEATURE_DIM = 80
    private const val NUM_THREADS = 2

    data class Validation(val ready: Boolean, val errorReason: String = "")

    /**
     * 校验 assets 中模型文件是否齐全。Sherpa 从 AssetManager 直接加载，
     * 因此校验的是 assets 目录（而非 filesDir）。
     */
    fun validateModelDir(context: Context): Validation {
        return try {
            val files = context.assets.list(MODEL_ASSET_DIR) ?: emptyArray()
            if (files.isEmpty()) {
                return Validation(
                    false,
                    "MODEL_ASSET_NOT_FOUND: assets/$MODEL_ASSET_DIR 为空，" +
                        "请运行 scripts/download_sherpa_model.bat"
                )
            }
            val missing = listOf(ENCODER_FILE, DECODER_FILE, JOINER_FILE, TOKENS_FILE)
                .filter { it !in files }
            if (missing.isNotEmpty()) {
                return Validation(false, "MODEL_FILES_MISSING: ${missing.joinToString(", ")}")
            }
            Validation(true)
        } catch (e: Exception) {
            Validation(false, e.message ?: "unknown")
        }
    }

    /**
     * 构建流式识别的配置。
     *
     * 端点检测默认规则（与官方 Kotlin 默认一致）：
     *  rule1: 无强制语音，尾静音 2.4s 即切
     *  rule2: 必须含语音，尾静音 1.4s 即切
     *  rule3: 最长 20s 强制切
     * 这套规则对"教师连续讲课、偶尔停顿"的课堂场景较为自然。
     */
    fun buildRecognizerConfig(): OnlineRecognizerConfig {
        return OnlineRecognizerConfig(
            featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = FEATURE_DIM),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$MODEL_ASSET_DIR/$ENCODER_FILE",
                    decoder = "$MODEL_ASSET_DIR/$DECODER_FILE",
                    joiner = "$MODEL_ASSET_DIR/$JOINER_FILE",
                ),
                tokens = "$MODEL_ASSET_DIR/$TOKENS_FILE",
                numThreads = NUM_THREADS,
                provider = "cpu",
                modelType = "zipformer",
                debug = false,
            ),
            enableEndpoint = true,
            endpointConfig = EndpointConfig(
                rule1 = EndpointRule(false, 2.4f, 0.0f),
                rule2 = EndpointRule(true, 1.4f, 0.0f),
                rule3 = EndpointRule(false, 0.0f, 20.0f),
            ),
            decodingMethod = "greedy_search",
        )
    }
}

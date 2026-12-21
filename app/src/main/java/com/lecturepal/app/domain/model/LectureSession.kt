package com.lecturepal.app.domain.model

data class LectureSession(
    val lectureId: String,
    val title: String,
    val durationMs: Long,
    val startTime: Long,
    val endTime: Long,
    val audioPath: String,
    val videoPath: String?,
    val imageCount: Int,
    val summaryText: String?,
    val isCompleted: Boolean,
    val isVideoGenerated: Boolean,
    val processingStatus: String,
    val processingProgress: Int,
    val processingStage: String,
    val processingStageDetail: String,
    val lastError: String,
    val errorCode: Int,
    val createTime: Long,
    // 新增：细粒度状态字段
    val recordingState: String = RecordingState.IDLE,
    val pptState: String = ProcessingSubState.IDLE,
    val transcriptionState: String = ProcessingSubState.IDLE,
    val aiState: String = ProcessingSubState.IDLE,
    // 字幕文件路径
    val subtitleSrtPath: String? = null,
    val subtitleVttPath: String? = null,
    val subtitleCueCount: Int = 0
) {
    /**
     * 是否已产出"合成视频"（幻灯片画面 + 音频，字幕有则已烧进去）。
     *
     * ⚠️ 不能用 isVideoGenerated 判断——它在录制成功后即为 true（原始摄像头录像
     * 已存在），此时还没合成。判据是 videoPath 的文件名前缀。
     *
     * 🔴 前缀有两个，必须都认（2026-12-21 修）：有字幕时 Pass 2 产出
     * `final_<ts>.mp4`；**没有字幕时 Pass 2 根本不跑**，`finalPath = slideshowPath`，
     * 成品就是 Pass 1 的 `slideshow_<ts>.mp4`。此前只认 `final_`，于是无字幕讲座
     * 合成完详情页仍写「视频 待合成」、按钮写「播放原始录像」、还挂着「合成视频」，
     * 旁边却是「音频 已生成」——用户看到的状态互相打架，还会被诱导重复合成。
     *
     * 与 `ScopedStorageDataSource.isStaleCompositionOutput`（清理旧成片）共用同一个
     * 判据 [isCompositionOutputName]，避免「写路径的人」和「认路径的人」各说各话。
     */
    val isComposedVideo: Boolean
        get() = isCompositionOutputName(videoPath?.substringAfterLast('/'))

    companion object {
        /**
         * 文件名是不是合成产物（`final_` / `slideshow_`，且是 `.mp4`）。
         *
         * 绝不匹配 `video_`（原始摄像头录像）、`audio_` / `image_` 等原始素材。
         * 传 null 或空串返回 false。
         */
        fun isCompositionOutputName(name: String?): Boolean =
            name != null &&
                name.endsWith(".mp4") &&
                (name.startsWith("final_") || name.startsWith("slideshow_"))
    }

    object RecordingState {
        const val IDLE = "RECORDING_IDLE"
        const val RECORDING = "RECORDING_IN_PROGRESS"
        const val STOPPING = "RECORDING_STOPPING"
        const val FINALIZING_VIDEO = "RECORDING_FINALIZING_VIDEO"
        const val FINALIZING_AUDIO = "RECORDING_FINALIZING_AUDIO"
        const val VIDEO_FINALIZED = "RECORDING_VIDEO_FINALIZED"
        const val VIDEO_INTEGRITY_CHECKING = "RECORDING_VIDEO_INTEGRITY_CHECKING"
        const val SESSION_FINALIZING = "RECORDING_SESSION_FINALIZING"
        const val SUCCESS = "RECORDING_SUCCESS"
        // 细化错误状态
        const val VIDEO_STOP_FAILED = "RECORDING_VIDEO_STOP_FAILED"
        const val VIDEO_FINALIZE_FAILED = "RECORDING_VIDEO_FINALIZE_FAILED"
        const val VIDEO_INTEGRITY_FAILED = "RECORDING_VIDEO_INTEGRITY_FAILED"
        const val AUDIO_STOP_FAILED = "RECORDING_AUDIO_STOP_FAILED"
        // PPT 相关状态（与主录制解耦）
        const val PPT_CAPTURE_FAILED = "RECORDING_PPT_CAPTURE_FAILED"
        const val PPT_CORRECTION_FAILED = "RECORDING_PPT_CORRECTION_FAILED"
        // 处理相关
        const val PROCESS_WORK_ENQUEUED = "RECORDING_PROCESS_WORK_ENQUEUED"
        const val PROCESS_WORK_FAILED = "RECORDING_PROCESS_WORK_FAILED"
        // 兼容旧状态
        const val FAILED = "RECORDING_FAILED"
    }

    object ProcessingSubState {
        const val IDLE = "IDLE"
        const val PENDING = "PENDING"
        const val IN_PROGRESS = "IN_PROGRESS"
        const val SUCCESS = "SUCCESS"
        const val FAILED = "FAILED"
        const val UNAVAILABLE = "UNAVAILABLE"
        const val SKIPPED = "SKIPPED"
        const val SKIPPED_NOT_CONFIGURED = "SKIPPED_NOT_CONFIGURED"
    }

    /**
     * 后台处理状态（写入 lecture_sessions.processingStatus）
     *
     * 状态流：NONE → PENDING（停止录制、等待 Worker）→ IN_PROGRESS → COMPLETED
     *                                                  ↘ PARTIAL_* / FAILED
     *
     * ⚠️ 注意：LectureSessionDao 里的 @Query 是硬编码 SQL 字面量，
     * 修改这里的常量值时必须同步更新 DAO 中的字符串，否则读写会脱节。
     */
    object ProcessingStatus {
        const val NONE = "PROCESSING_NONE"
        const val PENDING = "PROCESSING_PENDING"
        const val IN_PROGRESS = "PROCESSING_IN_PROGRESS"
        const val COMPLETED = "PROCESSING_COMPLETED"
        const val FAILED = "PROCESSING_FAILED"
        const val PARTIAL_AI_FAILED = "PROCESSING_PARTIAL_AI_FAILED"
        const val PARTIAL_SUBTITLE_FAILED = "PROCESSING_PARTIAL_SUBTITLE_FAILED"

        /** 尚未到达终态的处理状态 */
        val PENDING_OR_IN_PROGRESS = listOf(NONE, PENDING, IN_PROGRESS)

        /** 需要重试/恢复处理的状态 */
        val RECOVERABLE = listOf(PENDING, IN_PROGRESS, FAILED)

        fun isTerminal(status: String): Boolean =
            status == COMPLETED ||
                status == PARTIAL_AI_FAILED ||
                status == PARTIAL_SUBTITLE_FAILED
    }

    /**
     * 字幕生成状态机
     * 完整流水线：PENDING → AUDIO_READY → ASR_RUNNING → ASR_SUCCESS → GENERATING → SUCCESS
     */
    object SubtitleState {
        const val SUBTITLE_PENDING = "SUBTITLE_PENDING"
        const val SUBTITLE_AUDIO_READY = "SUBTITLE_AUDIO_READY"
        const val SUBTITLE_ASR_RUNNING = "SUBTITLE_ASR_RUNNING"
        const val SUBTITLE_ASR_SUCCESS = "SUBTITLE_ASR_SUCCESS"
        const val SUBTITLE_GENERATING = "SUBTITLE_GENERATING"
        const val SUBTITLE_SUCCESS = "SUBTITLE_SUCCESS"
        const val SUBTITLE_FAILED = "SUBTITLE_FAILED"
        const val SUBTITLE_UNAVAILABLE = "SUBTITLE_UNAVAILABLE"
    }

    /**
     * AI 分析状态机
     * 完整流水线：IDLE → WAITING_CONFIG → RUNNING → SUCCESS / FAILED
     */
    object AiAnalysisState {
        const val AI_ANALYSIS_IDLE = "AI_ANALYSIS_IDLE"
        const val AI_ANALYSIS_WAITING_CONFIG = "AI_ANALYSIS_WAITING_CONFIG"
        const val AI_ANALYSIS_RUNNING = "AI_ANALYSIS_RUNNING"
        const val AI_ANALYSIS_SUCCESS = "AI_ANALYSIS_SUCCESS"
        const val AI_ANALYSIS_FAILED = "AI_ANALYSIS_FAILED"
    }
}
package com.lecturepal.worker

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.hilt.work.HiltWorker
import androidx.media3.common.util.UnstableApi
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.lecturepal.app.core.FileUtils
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.ProcessingNotificationFactory
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SherpaSubtitleDataSource
import com.lecturepal.app.data.service.ComposeForegroundService
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import com.lecturepal.app.domain.usecase.AiAnalysisUseCase
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File
import java.nio.ByteBuffer
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 讲座处理 Worker
 *
 * 输入：lectureId, videoUri, audioUri
 * 流程：
 *   1. 提取音频（如需要）
 *   2. ASR 语音识别（Sherpa-ONNX）
 *   3. 生成字幕
 *   4. AI 总结
 *   5. 更新数据库状态
 *
 * 降级策略：
 *   - Sherpa 模型不可用 → transcriptionState = UNAVAILABLE，录制仍为 SUCCESS
 *   - ASR 返回空结果 → transcriptionState = EMPTY
 *   - AI 未配置 → aiState = SKIPPED_NOT_CONFIGURED
 *   - 处理失败不影响录制成功状态
 *
 * 取消语义：协程取消（WorkManager 停止任务、用户取消）必须原样抛出，不得写成
 * FAILED。会话保持 PROCESSING_IN_PROGRESS，由冷启动恢复流程重新入队；
 * 已完成的 ASR / 字幕 / AI 子任务状态保持原值。
 *
 * 长任务：普通 Worker 有 10 分钟执行上限，两小时讲座的 ASR 远超该上限，
 * 因此处理开始前必须提升为前台任务（dataSync），见 [promoteToForeground]。
 */
@HiltWorker
class LectureProcessingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val lectureRepo: ILectureRepo,
    private val subtitleRepo: ISubtitleRepo,
    private val sherpaSubtitleDataSource: SherpaSubtitleDataSource,
    private val aiAnalysisUseCase: AiAnalysisUseCase,
    private val scopedStorageDataSource: ScopedStorageDataSource,
    private val notificationFactory: ProcessingNotificationFactory
) : CoroutineWorker(appContext, workerParams) {

    companion object {
        const val TAG = "LecturePal_Worker"
        const val KEY_LECTURE_ID = "lecture_id"
        const val KEY_VIDEO_URI = "video_uri"
        const val KEY_AUDIO_URI = "audio_uri"
        const val KEY_RESULT = "result"
        // 分组件状态
        const val KEY_VIDEO_SUCCESS = "video_success"
        const val KEY_AUDIO_SUCCESS = "audio_success"
        const val KEY_SUBTITLE_SUCCESS = "subtitle_success"
        const val KEY_AI_SUCCESS = "ai_success"
        const val KEY_SUBTITLE_COUNT = "subtitle_count"

        const val PROGRESS_EXTRACT_AUDIO = 10
        const val PROGRESS_ASR = 40
        const val PROGRESS_SUBTITLE = 60
        const val PROGRESS_DONE = 100
    }

    override suspend fun doWork(): Result {
        val lectureId = inputData.getString(KEY_LECTURE_ID) ?: return failure("Missing lecture_id")
        val videoUriStr = inputData.getString(KEY_VIDEO_URI)
        val audioUriStr = inputData.getString(KEY_AUDIO_URI)

        LogTrack.lectureWorker(lectureId, "WORKER_INPUT",
            "video=$videoUriStr audio=$audioUriStr")
        LogTrack.lectureI(lectureId, "PROCESSING_RUNNING", "workerId=${id}")

        // 记录视频源路径标签
        if (!videoUriStr.isNullOrEmpty()) {
            LogTrack.lectureI(lectureId, "VIDEO_SOURCE_WORKER", "path=$videoUriStr")
        }

        // 分组件追踪
        var videoSuccess = false
        var audioSuccess = false
        var subtitleSuccess = false
        var aiSuccess = false
        var subtitleCount = 0
        // 讲座标题缓存给前台通知用，读不到时为空串
        var foregroundTitle = ""

        try {
            // 初始化阶段（进度上报 + 首次写库）也在 try 内：两步都是挂起点，
            // 取消必须走与主流程相同的处理，不能抛在外面连一条诊断日志都不留。
            setProgress(workDataOf("progress" to 0, "stage" to "WORKER_START"))

            // 必须写成 PROCESSING_IN_PROGRESS（ProcessingStatus.IN_PROGRESS）。
            // 旧实现写成裸字符串 "PROCESSING"，而恢复用的
            // LectureSessionDao.getProcessingSessions()/getInterruptedSessions() 只匹配
            // 'PROCESSING_PENDING' / 'PROCESSING_IN_PROGRESS' / 'PROCESSING_FAILED'，
            // SQL IN() 是精确匹配不做前缀匹配 —— 于是 Worker 中途被杀时 session 停在
            // "PROCESSING"，不匹配任何恢复查询，整条会话永久孤儿化：不重试、不恢复、不显示。
            updateSessionState(
                lectureId,
                processingStatus = ProcessingStatus.IN_PROGRESS,
                processingStage = "WORKER_START"
            )

            // 讲座标题只用于前台通知，取不到就退回通用文案，不影响处理本身
            foregroundTitle = lectureRepo.getSessionById(lectureId).data?.title.orEmpty()
            val promotion = promoteToForeground(foregroundTitle)
            if (promotion is ForegroundPromotion.Denied) {
                // 权限或配置错误不是「外部条件」，继续跑只会被系统在 10 分钟处停掉，
                // 与其让用户看到一场「处理中」永远不动，不如明确失败并留下原因。
                LogTrack.lectureFail(lectureId, "WORKER_FOREGROUND_DENIED", "WORKER",
                    promotion.reason, true)
                updateSessionState(lectureId,
                    processingStatus = ProcessingStatus.FAILED,
                    processingProgress = PROGRESS_DONE,
                    processingStage = "FOREGROUND_DENIED",
                    processingStageDetail = "无法启动前台处理服务: ${promotion.reason}"
                )
                setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "FOREGROUND_DENIED"))
                return Result.failure(workDataOf(KEY_RESULT to "foreground_denied: ${promotion.reason}"))
            }
            if (promotion is ForegroundPromotion.Degraded) {
                // 系统限制（如后台启动前台服务受限）不是缺陷：降级继续，但必须留下痕迹，
                // 不能让任务在失去前台保护后悄悄退化成普通 Worker。
                LogTrack.lectureW(lectureId, "WORKER_FOREGROUND_DEGRADED", promotion.reason)
                updateSessionState(lectureId,
                    processingStageDetail = "前台任务提升失败，处理可能被系统中途停止: ${promotion.reason}"
                )
            }

            // Step 0: 解析并验证视频源
            val videoValidation = if (!videoUriStr.isNullOrEmpty()) {
                validateVideoSource(videoUriStr, lectureId)
            } else {
                VideoValidationResult.Missing
            }
            videoSuccess = videoValidation is VideoValidationResult.Valid

            // Step 1: 确定有效音频源
            // 优先用原始录音（audioUriStr = session.audioPath），而不是从视频里
            // 再提取一遍音频。原因：
            //   1. 原始 .aac 是 MediaMuxer 写的合法 MP4 容器，MediaExtractor 可直接解析
            //      （实测 sampleRate=44100 mono，ASR 可正常处理），无需再提。
            //   2. extractAudioFromVideo 要完整解码+重封装+写 MediaStore，长讲座要好几秒。
            //   3. 两者是同一路麦克风的同一次录制，内容一致。
            // 仅当原始音频缺失/为空时才回退到从视频提取。
            val standaloneAudio = audioUriStr?.takeIf {
                it.isNotEmpty() && File(it).exists() && File(it).length() > 0
            }
            val effectiveAudioUri: String = if (standaloneAudio != null) {
                LogTrack.lectureI(lectureId, "WORKER_AUDIO_PREFER_STANDALONE",
                    "path=$standaloneAudio (skip extractAudioFromVideo)")
                standaloneAudio
            } else when (videoValidation) {
                is VideoValidationResult.Valid -> {
                    LogTrack.lectureI(lectureId, "WORKER_VIDEO_OPEN_SUCCESS",
                        "path=${videoValidation.path} size=${videoValidation.fileSize}")
                    extractAudioFromVideo(videoUriStr!!, lectureId)
                }
                is VideoValidationResult.Invalid -> {
                    LogTrack.lectureW(lectureId, "WORKER_VIDEO_OPEN_FAILED",
                        "reason=${videoValidation.reason} fallbackToAudio=${audioUriStr}")
                    audioUriStr ?: ""
                }
                is VideoValidationResult.Missing -> {
                    LogTrack.lectureI(lectureId, "WORKER_AUDIO_SOURCE", "noVideo audio=$audioUriStr")
                    audioUriStr ?: ""
                }
            }

            audioSuccess = effectiveAudioUri.isNotEmpty()

            if (effectiveAudioUri.isEmpty()) {
                // 必须写终态 processingStatus。旧实现这里只写 transcriptionState/aiState，
                // 会话停在 Worker 开头写入的 PROCESSING_IN_PROGRESS —— 而
                // LectureSessionDao.getInterruptedSessions() 会把它当成「被中断」，
                // 于是每次冷启动都重新跑一遍这个 Worker，却永远到不了终态，
                // 首页永远显示「处理中」。
                // 用 PARTIAL_SUBTITLE_FAILED 而不是 FAILED：后者同样在
                // getInterruptedSessions() 的匹配范围内，会继续被反复重试。
                updateSessionState(lectureId,
                    processingStatus = ProcessingStatus.PARTIAL_SUBTITLE_FAILED,
                    processingProgress = PROGRESS_DONE,
                    transcriptionState = LectureSession.ProcessingSubState.UNAVAILABLE,
                    aiState = LectureSession.ProcessingSubState.UNAVAILABLE,
                    processingStage = "NO_AUDIO",
                    processingStageDetail = "无音频源可用"
                )
                setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "NO_AUDIO"))
                return partialSuccess(
                    lectureId,
                    videoSuccess,
                    audioSuccess = false,
                    subtitleSuccess = false,
                    aiSuccess = false,
                    subtitleCount = 0
                )
            }

            setProgress(workDataOf("progress" to PROGRESS_EXTRACT_AUDIO, "stage" to "AUDIO_EXTRACTED"))

            // Step 2: ASR 语音识别
            LogTrack.lectureI(lectureId, LectureSession.SubtitleState.SUBTITLE_AUDIO_READY,
                "audio=$effectiveAudioUri")
            LogTrack.lectureI(lectureId, LectureSession.SubtitleState.SUBTITLE_ASR_RUNNING, "start")

            refreshForeground(lectureId, foregroundTitle, "语音识别中…")
            val asrRecords = performAsr(effectiveAudioUri, lectureId)

            LogTrack.lectureI(lectureId, LectureSession.SubtitleState.SUBTITLE_GENERATING,
                "records=${asrRecords.size}")
            subtitleCount = generateSubtitles(asrRecords, lectureId)
            subtitleSuccess = subtitleCount > 0

            setProgress(workDataOf("progress" to PROGRESS_SUBTITLE, "stage" to "SUBTITLE_GENERATED"))

            // Step 3: AI 分析（未配置 Provider → 跳过，不算失败）
            refreshForeground(lectureId, foregroundTitle, "AI 分析中…")
            val aiState = performAiSummary(lectureId)
            aiSuccess = aiState == LectureSession.ProcessingSubState.SUCCESS
            val aiSkipped = aiState == LectureSession.ProcessingSubState.SKIPPED_NOT_CONFIGURED

            // 标记处理完成，记录各组件独立状态
            // 注：「未配置 AI」是用户没配 key，不是处理失败 —— 归 COMPLETED，
            // 否则没配 key 的用户每场课都被标成「AI 处理失败」。
            val overallProcessingStatus = when {
                subtitleSuccess && (aiSuccess || aiSkipped) -> ProcessingStatus.COMPLETED
                subtitleSuccess -> ProcessingStatus.PARTIAL_AI_FAILED
                audioSuccess -> ProcessingStatus.PARTIAL_SUBTITLE_FAILED
                else -> ProcessingStatus.PARTIAL_SUBTITLE_FAILED
            }
            // 注：aiSuccess=true 且 subtitleSuccess=false 时也归入 PARTIAL_SUBTITLE_FAILED，
            // 字幕缺失是更严重的缺口；旧实现 else 分支写 COMPLETED 会把"无字幕"标成成功。
            updateSessionState(lectureId,
                processingStatus = overallProcessingStatus,
                processingProgress = PROGRESS_DONE,
                processingStage = "COMPLETED",
                processingStageDetail = "处理完成"
            )

            // 记录各组件独立状态
            LogTrack.lectureI(lectureId, "COMPONENT_STATES",
                "VIDEO_SUCCESS=${videoSuccess} " +
                "AUDIO_SUCCESS=${audioSuccess} " +
                "SUBTITLE_SUCCESS=${subtitleSuccess} " +
                "AI_SUCCESS=${aiSuccess} " +
                "subtitleCount=$subtitleCount")

            LogTrack.lectureWorker(lectureId, "WORKER_VIDEO_SUCCESS", id.toString(), "$videoSuccess")
            LogTrack.lectureWorker(lectureId, "WORKER_AUDIO_SUCCESS", id.toString(), "$audioSuccess")
            LogTrack.lectureWorker(lectureId, "WORKER_SUBTITLE_${if (subtitleSuccess) "SUCCESS" else "FAILED"}", id.toString(), "count=$subtitleCount")
            LogTrack.lectureWorker(lectureId, "WORKER_AI_${if (aiSuccess) "SUCCESS" else "FAILED"}", id.toString())

            if (!subtitleSuccess && !aiSuccess) {
                LogTrack.lectureWorker(lectureId, "WORKER_PARTIAL_SUCCESS", id.toString(),
                    "subtitle and AI failed, but video/audio preserved")
            } else if (!subtitleSuccess) {
                LogTrack.lectureWorker(lectureId, "WORKER_PARTIAL_SUCCESS", id.toString(),
                    "subtitle failed, but video/audio/AI preserved")
            } else if (!aiSuccess) {
                LogTrack.lectureWorker(lectureId, "WORKER_PARTIAL_SUCCESS", id.toString(),
                    "AI failed, but video/audio/subtitle preserved")
            }

            if (!subtitleSuccess) {
                LogTrack.lectureW(lectureId, "SUBTITLE_FAILED",
                    "subtitleCount=0 audioSuccess=$audioSuccess")
            }
            if (!aiSuccess && !aiSkipped) {
                LogTrack.lectureW(lectureId, "AI_FAILED",
                    "aiState=$aiState")
            }

            // 记录最终视频输出路径
            if (!videoUriStr.isNullOrEmpty()) {
                LogTrack.lectureI(lectureId, "VIDEO_OUTPUT_FINAL", "path=$videoUriStr")
            }

            setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "COMPLETED"))
            LogTrack.lectureI(lectureId, "PROCESSING_COMPLETED",
                "video=$videoSuccess audio=$audioSuccess subtitle=$subtitleSuccess ai=$aiSuccess")
            LogTrack.lectureWorker(lectureId, "WORKER_PROCESS_SUCCESS", id.toString())

            // 自动合成：后处理（ASR/字幕/AI）跑完就排队合成「矫正图幻灯片 + 音频 +
            // 烧录字幕」，用户不用再手动点「合成视频」。合成跑在
            // ComposeForegroundService（前台通知），失败时播放页仍保留手动重试入口。
            startAutoCompose(lectureId)

            return partialSuccess(lectureId, videoSuccess, audioSuccess, subtitleSuccess, aiSuccess, subtitleCount)

        } catch (e: CancellationException) {
            // 取消不是失败：不写终态、不返回 failure，原样抛给 WorkManager。
            // 会话保持 PROCESSING_IN_PROGRESS，由冷启动的 getInterruptedSessions()
            // 重新入队；已完成的子任务状态（ASR / 字幕 / AI）一律保持原值。
            LogTrack.lectureWorker(lectureId, "WORKER_PROCESS_CANCELLED", id.toString())
            throw e
        } catch (e: Exception) {
            LogTrack.lectureFail(lectureId, "WORKER_PROCESS_FAILED", "WORKER", e.message ?: "unknown", true)
            updateSessionState(lectureId,
                processingStatus = ProcessingStatus.FAILED,
                processingProgress = PROGRESS_DONE,
                processingStage = "FAILED",
                processingStageDetail = "处理失败: ${e.message}"
            )
            setProgress(workDataOf("progress" to PROGRESS_DONE, "stage" to "FAILED"))
            return Result.failure(workDataOf(KEY_RESULT to "failed: ${e.message}"))
        }
    }

    /**
     * 执行 ASR 语音识别
     *
     * transcriptionState 在本方法内部已通过 updateSessionState 落库，
     * 因此返回值只需携带识别结果。旧实现返回 Pair 的第二个元素被调用方
     * 用 `val (records, _) =` 直接丢弃，是纯噪音。
     *
     * @return 识别出的字幕记录；模型不可用或识别为空时返回空列表
     */
    private suspend fun performAsr(
        audioUri: String, lectureId: String
    ): List<SherpaSubtitleDataSource.SubtitleResult> {
        return try {
            android.util.Log.d(TAG, "ASR_STARTED lectureId=$lectureId")
            setProgress(workDataOf("progress" to PROGRESS_EXTRACT_AUDIO, "stage" to "ASR_STARTED"))
            val records = sherpaSubtitleDataSource.recognizeAudio(audioUri)
            android.util.Log.d(TAG, "ASR_FINISHED lectureId=$lectureId words=${records.size}")

            if (records.isEmpty()) {
                android.util.Log.w(TAG, "ASR_EMPTY: no words recognized")
                updateSessionState(lectureId,
                    transcriptionState = LectureSession.ProcessingSubState.FAILED,
                    processingStage = "ASR_EMPTY",
                    processingStageDetail = "语音识别完成，未识别到文字"
                )
                emptyList<SherpaSubtitleDataSource.SubtitleResult>()
            } else {
                updateSessionState(lectureId,
                    transcriptionState = LectureSession.ProcessingSubState.SUCCESS,
                    processingProgress = PROGRESS_ASR,
                    processingStage = "ASR_FINISHED",
                    processingStageDetail = "语音识别完成"
                )
            }
            records
        } catch (e: SherpaSubtitleDataSource.ModelUnavailableException) {
            // Sherpa 模型缺失/损坏 → 预期内的降级，不算处理失败。
            // 旧实现只靠字符串匹配判断，而 VoskSubtitleDataSource 模型缺失时
            // 静默返回空列表，导致这个分支实际不可达、降级策略形同虚设。
            LogTrack.lectureW(lectureId, "ASR_MODEL_UNAVAILABLE",
                "Sherpa 模型不可用，跳过转写: ${e.message}")
            updateSessionState(lectureId,
                transcriptionState = LectureSession.ProcessingSubState.UNAVAILABLE,
                processingStage = "ASR_UNAVAILABLE",
                processingStageDetail = "Sherpa 模型不可用"
            )
            emptyList<SherpaSubtitleDataSource.SubtitleResult>()
        } catch (e: CancellationException) {
            // 取消不写 transcriptionState=FAILED：识别被中断不代表识别出错。
            throw e
        } catch (e: Exception) {
            android.util.Log.e(TAG, "ASR_FAILED: ${e.message}", e)
            updateSessionState(lectureId,
                transcriptionState = LectureSession.ProcessingSubState.FAILED,
                processingStage = "ASR_FAILED",
                processingStageDetail = "语音识别失败: ${e.message}"
            )
            emptyList<SherpaSubtitleDataSource.SubtitleResult>()
        }
    }

    private suspend fun generateSubtitles(
        records: List<SherpaSubtitleDataSource.SubtitleResult>,
        lectureId: String
    ): Int {
        if (records.isEmpty()) return 0

        android.util.Log.d(TAG, "SUBTITLE_STARTED lectureId=$lectureId")
        val subtitles = records.mapIndexed { index, result ->
            com.lecturepal.app.domain.model.Subtitle(
                subtitleId = java.util.UUID.randomUUID().toString(),
                lectureId = lectureId,
                text = result.text,
                startTimeMs = result.startTimeMs,
                endTimeMs = result.endTimeMs,
                confidence = result.confidence,
                orderIndex = index,
                createTime = System.currentTimeMillis()
            )
        }
        // 每轮都会生成全新 subtitleId，必须清理旧行，否则 Worker 重试会让同一场
        // 讲座的字幕成倍重复入库。删+插放在同一个 Room 事务里并批量写入：
        // 旧实现是先无条件 delete 再逐条 upsert，插入中途异常会留下半空字幕且旧数据已丢。
        subtitleRepo.replaceSubtitles(lectureId, subtitles)

        // 生成 SRT + VTT 文件
        val srtPath = generateSrtFile(lectureId, subtitles)
        val vttPath = generateVttFile(lectureId, subtitles)

        // 字幕时间轴对齐日志
        if (subtitles.isNotEmpty()) {
            val firstCue = subtitles.minBy { it.startTimeMs }
            val lastCue = subtitles.maxBy { it.endTimeMs }
            val subtitleDuration = lastCue.endTimeMs - firstCue.startTimeMs
            LogTrack.lectureI(lectureId, "SUBTITLE_FIRST_CUE",
                "text=${firstCue.text} startMs=${firstCue.startTimeMs}")
            LogTrack.lectureI(lectureId, "SUBTITLE_LAST_CUE",
                "text=${lastCue.text} endMs=${lastCue.endTimeMs}")
            LogTrack.lectureI(lectureId, "SUBTITLE_DURATION",
                "durationMs=$subtitleDuration cueCount=${subtitles.size}")
        }

        LogTrack.lectureI(lectureId, "SUBTITLE_FILE_SRT", "path=$srtPath")
        LogTrack.lectureI(lectureId, "SUBTITLE_FILE_VTT", "path=$vttPath")

        android.util.Log.d(TAG, "SUBTITLE_GENERATED lectureId=$lectureId subtitles=${subtitles.size}")
        LogTrack.lectureI(lectureId, LectureSession.SubtitleState.SUBTITLE_SUCCESS,
            "count=${subtitles.size} srt=$srtPath vtt=$vttPath")

        // 更新 Session 字幕路径
        updateSessionState(lectureId,
            processingProgress = PROGRESS_SUBTITLE,
            processingStage = "SUBTITLE_GENERATED",
            processingStageDetail = "字幕生成完成，共 ${subtitles.size} 条"
        )
        // 持久化字幕文件路径 —— 定向 UPDATE，避免整行覆盖冲掉并发写入的进度字段
        lectureRepo.updateSubtitleFiles(lectureId, srtPath, vttPath, subtitles.size)

        return subtitles.size
    }

    /**
     * 生成 SRT 字幕文件
     *
     * 落点必须在会话目录（`files/lecture/{lectureId}/`）。旧实现写进共享的
     * `files/subtitles/`，文件名只带 lectureId 前 8 位——删课清不掉、也不符合
     * 存储布局约定。固定文件名，重跑字幕与用户编辑都原地覆盖。
     */
    private fun generateSrtFile(
        lectureId: String,
        subtitles: List<com.lecturepal.app.domain.model.Subtitle>
    ): String {
        val srtFile = scopedStorageDataSource.createSubtitleFile(lectureId, "srt")

        val sorted = subtitles.sortedBy { it.startTimeMs }
        val sb = StringBuilder()
        sorted.forEachIndexed { index, sub ->
            sb.appendLine(index + 1)
            sb.appendLine("${formatSrtTime(sub.startTimeMs)} --> ${formatSrtTime(sub.endTimeMs)}")
            sb.appendLine(sub.text)
            sb.appendLine()
        }
        srtFile.writeText(sb.toString())
        return srtFile.absolutePath
    }

    /**
     * 生成 WebVTT 字幕文件
     */
    private fun generateVttFile(
        lectureId: String,
        subtitles: List<com.lecturepal.app.domain.model.Subtitle>
    ): String {
        val vttFile = scopedStorageDataSource.createSubtitleFile(lectureId, "vtt")

        val sorted = subtitles.sortedBy { it.startTimeMs }
        val sb = StringBuilder()
        sb.appendLine("WEBVTT")
        sb.appendLine()
        sorted.forEach { sub ->
            sb.appendLine("${formatVttTime(sub.startTimeMs)} --> ${formatVttTime(sub.endTimeMs)}")
            sb.appendLine(sub.text)
            sb.appendLine()
        }
        vttFile.writeText(sb.toString())
        return vttFile.absolutePath
    }

    /**
     * SRT 时间格式: HH:MM:SS,mmm
     *
     * 必须显式 `Locale.US`：字幕文件是数据格式，播放器只认 ASCII 数字。
     * 用默认 locale 时，阿拉伯语 / 波斯语等区域会输出本地数字（`٠٠:٠١`），
     * 字幕整份解析失败，而中文环境下永远看不出来。
     */
    private fun formatSrtTime(ms: Long): String {
        val hours = (ms / 3600000).toInt()
        val minutes = ((ms % 3600000) / 60000).toInt()
        val seconds = ((ms % 60000) / 1000).toInt()
        val millis = (ms % 1000).toInt()
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, minutes, seconds, millis)
    }

    /**
     * VTT 时间格式: HH:MM:SS.mmm
     */
    private fun formatVttTime(ms: Long): String {
        val hours = (ms / 3600000).toInt()
        val minutes = ((ms % 3600000) / 60000).toInt()
        val seconds = ((ms % 60000) / 1000).toInt()
        val millis = (ms % 1000).toInt()
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", hours, minutes, seconds, millis)
    }

    /**
     * 执行 AI 分析（真的调 Provider）。
     *
     * 旧实现这里调的是 `LocalAiSummaryUseCase.generateSummary()` —— 它只是
     * `subtitles.joinToString(" ")` 把整段字幕拼成一行文本，不读 API Key、
     * 不调任何 Provider，而 Worker 随后照样写 `aiState=SUCCESS` +
     * 「AI 分析完成」。结果：用户配好 OpenAI/Claude/Gemini，拿到的是"摘要"= 一堵字墙，
     * 真正的 `AiAnalysisUseCase.analyzeLecture` 只在「AI 分析」页被手动调用。
     *
     * @return 写入的 AI 子状态：SUCCESS / SKIPPED_NOT_CONFIGURED / FAILED
     */
    private suspend fun performAiSummary(lectureId: String): String {
        // 未配置 Provider 是可预期的跳过，不是失败：不要用字幕冒充摘要。
        if (!aiAnalysisUseCase.isAnyProviderConfigured()) {
            LogTrack.lectureW(lectureId, "AI_SKIPPED_NOT_CONFIGURED", "no provider configured")
            updateSessionState(lectureId,
                aiState = LectureSession.ProcessingSubState.SKIPPED_NOT_CONFIGURED,
                processingStage = "AI_SKIPPED",
                processingStageDetail = "未配置 AI 服务，已跳过分析"
            )
            return LectureSession.ProcessingSubState.SKIPPED_NOT_CONFIGURED
        }
        return try {
            android.util.Log.d(TAG, "AI_REQUEST_START lectureId=$lectureId")
            val result = aiAnalysisUseCase.analyzeLecture(lectureId)
            if (result.isSuccess) {
                android.util.Log.d(TAG, "AI_ANALYSIS_COMPLETED lectureId=$lectureId")
                updateSessionState(lectureId,
                    aiState = LectureSession.ProcessingSubState.SUCCESS,
                    processingStage = "AI_DONE",
                    processingStageDetail = "AI 分析完成"
                )
                LectureSession.ProcessingSubState.SUCCESS
            } else {
                android.util.Log.w(TAG, "AI_ANALYSIS_FAILED lectureId=$lectureId: ${result.message}")
                updateSessionState(lectureId,
                    aiState = LectureSession.ProcessingSubState.FAILED,
                    processingStage = "AI_FAILED",
                    processingStageDetail = "AI 分析失败: ${result.message}"
                )
                LectureSession.ProcessingSubState.FAILED
            }
        } catch (e: CancellationException) {
            // 取消不写 aiState=FAILED：请求被中断不代表分析出错。
            throw e
        } catch (e: Exception) {
            android.util.Log.e(TAG, "AI_EXCEPTION lectureId=$lectureId: ${e.message}", e)
            updateSessionState(lectureId,
                aiState = LectureSession.ProcessingSubState.FAILED,
                processingStage = "AI_FAILED",
                processingStageDetail = "AI 分析异常: ${e.message}"
            )
            LectureSession.ProcessingSubState.FAILED
        }
    }

    /**
     * 定向更新处理状态（单条原子 UPDATE）。
     *
     * 旧实现是 getSessionById → copy → saveSession 的整行读-改-写：
     * RecordViewModel 的 WorkInfo 观察者会并发写 processingProgress/processingStage，
     * 整行写回会用 Worker 读到的旧值把对方刚写入的值冲掉（last-writer-wins）。
     * 现在只更新传入的非 null 字段，其余保持原值。
     */
    private suspend fun updateSessionState(
        lectureId: String,
        processingStatus: String? = null,
        processingProgress: Int? = null,
        processingStage: String? = null,
        processingStageDetail: String? = null,
        transcriptionState: String? = null,
        aiState: String? = null
    ) {
        lectureRepo.updateProcessingState(
            lectureId,
            processingStatus,
            processingProgress,
            processingStage,
            processingStageDetail,
            transcriptionState,
            aiState
        )
    }

    /**
     * 把 Worker 提升为前台任务（dataSync）。
     *
     * 普通 Worker 执行超过 10 分钟会被 WorkManager 停止，而一场两小时讲座的
     * ASR 远超这个上限，不提升就只能反复「跑十分钟、被停、再跑十分钟」。
     * 失败按原因分流：权限或配置错误（SecurityException）明确失败；
     * 系统限制（后台启动前台服务受限等）降级继续，由调用方记录到会话状态里。
     */
    private suspend fun promoteToForeground(lectureTitle: String): ForegroundPromotion {
        return try {
            setForeground(foregroundInfoFor(lectureTitle, "准备处理"))
            ForegroundPromotion.Granted
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            ForegroundPromotion.Denied(e.message ?: "前台服务权限缺失")
        } catch (e: Exception) {
            ForegroundPromotion.Degraded(e.message ?: "前台提升失败")
        }
    }

    /**
     * 刷新前台通知文案，顺带重试一次提升。
     *
     * 首次提升失败可能只是应用当时在后台；进入新阶段再试一次，成功后恢复长任务保护。
     * 这里失败只记日志，不改变处理流程 —— 处理本身不依赖前台通知。
     */
    private suspend fun refreshForeground(
        lectureId: String,
        lectureTitle: String,
        stageText: String
    ) {
        try {
            setForeground(foregroundInfoFor(lectureTitle, stageText))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LogTrack.lectureW(lectureId, "WORKER_FOREGROUND_REFRESH_FAILED", e.message ?: "")
        }
    }

    private fun foregroundInfoFor(lectureTitle: String, stageText: String): ForegroundInfo {
        return ForegroundInfo(
            notificationFactory.notificationIdFor(id),
            notificationFactory.build(lectureTitle, stageText),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        )
    }

    /** 前台提升结果。Denied 是缺陷，Degraded 是外部条件，两者的处理不同。 */
    private sealed class ForegroundPromotion {
        object Granted : ForegroundPromotion()
        data class Degraded(val reason: String) : ForegroundPromotion()
        data class Denied(val reason: String) : ForegroundPromotion()
    }

    private suspend fun extractAudioFromVideo(videoUriStr: String, lectureId: String): String {
        return withContext(Dispatchers.IO) {
            // 统一处理三种输入：content:// Uri、file:// Uri、绝对路径
            val source = resolveLocalFileOrContentUri(videoUriStr)
            android.util.Log.d(TAG, "EXTRACT_AUDIO source=$source videoUriStr=$videoUriStr")

            val outputFile = File(applicationContext.cacheDir, "audio_${lectureId}_${System.currentTimeMillis()}.m4a")
            var extractor: MediaExtractor? = null
            var muxer: MediaMuxer? = null
            var keepLocalCopy = false
            try {
                extractor = MediaExtractor()
                when (source) {
                    is MediaSource.ContentUri -> extractor.setDataSource(applicationContext, source.uri, null)
                    is MediaSource.FilePath -> {
                        // 绝对路径：检查文件是否存在
                        val file = File(source.path)
                        if (!file.exists()) {
                            throw java.io.IOException("Video file not found: ${source.path}")
                        }
                        extractor.setDataSource(source.path)
                    }
                }

                var audioTrackIndex = -1
                var trackFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(i)
                    if ((format.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                        audioTrackIndex = i; trackFormat = format; break
                    }
                }
                if (audioTrackIndex < 0 || trackFormat == null) throw IllegalStateException("No audio track")
                extractor.selectTrack(audioTrackIndex)
                muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                val writeTrackIndex = muxer.addTrack(trackFormat)
                muxer.start()
                val buffer = ByteBuffer.allocate(64 * 1024)
                val bufferInfo = MediaCodec.BufferInfo()
                while (true) {
                    buffer.clear()
                    val sampleSize = extractor.readSampleData(buffer, 0)
                    if (sampleSize < 0) break
                    buffer.rewind(); buffer.limit(sampleSize)
                    // 音频没有关键帧概念，但 muxer 仍需要正确的 sync 标记。
                    // 旧实现无条件标记 BUFFER_FLAG_KEY_FRAME，等于声明每个样本都是 sync，
                    // 语义错误；应从 extractor.sampleFlags 读取真实标记。
                    val syncFlag = if (extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0)
                        MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    bufferInfo.set(0, sampleSize, extractor.sampleTime, syncFlag)
                    muxer.writeSampleData(writeTrackIndex, buffer, bufferInfo)
                    extractor.advance()
                }
                muxer.stop()
                val audioFileUri = saveToMediaStore(outputFile, lectureId)
                // 只有真正成功写入 MediaStore 才能删除本地副本。
                // 一旦 insert/copy 失败，保留本地文件作为降级音频源，否则后续
                // performAsr 会去读一个已不存在的音频文件。
                if (!audioFileUri.startsWith("content://")) {
                    keepLocalCopy = true
                    LogTrack.lectureW(lectureId, "MEDIASTORE_SAVE_FALLBACK",
                        "insert/copy failed, keeping local file: $audioFileUri")
                }
                audioFileUri
            } finally {
                try { extractor?.release() } catch (_: Exception) { }
                try { muxer?.release() } catch (_: Exception) { }
                // 异常路径下也必须清理临时文件：旧实现每次提取失败都会在 cacheDir
                // 残留一个 audio_<lectureId>_<ts>.m4a，永不回收。
                if (!keepLocalCopy && outputFile.exists() && !outputFile.delete()) {
                    LogTrack.lectureW(lectureId, "TEMP_AUDIO_DELETE_FAILED",
                        outputFile.absolutePath)
                }
            }
        }
    }

    /**
     * 统一媒体源解析
     *
     * 支持三种输入：
     *   A. content:// Uri → ContentUri
     *   B. file:// Uri → FilePath
     *   C. 普通绝对路径 → FilePath
     */
    private fun resolveLocalFileOrContentUri(input: String): MediaSource {
        if (input.isEmpty()) throw java.io.IOException("Empty media source")
        // `Uri.parse` 不会抛异常（非法输入也只会得到一个没有 scheme 的 opaque Uri），
        // 所以这里不需要 try/catch；未知 scheme 一律按文件路径处理。
        val uri = Uri.parse(input)
        return when (uri.scheme) {
            "content" -> MediaSource.ContentUri(uri)
            "file" -> MediaSource.FilePath(uri.path ?: input)
            else -> MediaSource.FilePath(input)
        }
    }

    /** 媒体源统一抽象 */
    private sealed class MediaSource {
        data class ContentUri(val uri: Uri) : MediaSource()
        data class FilePath(val path: String) : MediaSource()
    }

    /**
     * 视频源验证结果
     */
    private sealed class VideoValidationResult {
        data class Valid(val path: String, val fileSize: Long) : VideoValidationResult()
        data class Invalid(val reason: String) : VideoValidationResult()
        object Missing : VideoValidationResult()
    }

    /**
     * 验证视频源是否有效
     *
     * 检查链：
     *   1. 解析 URI → 确定文件路径
     *   2. 文件存在
     *   3. 文件大小 > 0
     *   4. MediaExtractor 可打开
     *   5. 至少存在 video track
     */
    private suspend fun validateVideoSource(
        videoUriStr: String, lectureId: String
    ): VideoValidationResult = withContext(Dispatchers.IO) {
        try {
            // 1. 解析媒体源
            val source = resolveLocalFileOrContentUri(videoUriStr)
            val filePath = when (source) {
                is MediaSource.ContentUri -> {
                    LogTrack.lectureI(lectureId, "WORKER_VIDEO_SOURCE_TYPE", "content_uri")
                    // content:// URI 不是文件系统路径，File("content://...").exists() 恒为 false。
                    // 原实现这里直接返回原始 URI 字符串，导致校验必失败 → 永远降级为纯音频。
                    // 必须先通过 ContentResolver 复制到私有目录再校验。
                    FileUtils.uriToFile(applicationContext, source.uri)?.absolutePath
                        ?: return@withContext VideoValidationResult.Invalid(
                            "CANNOT_READ_CONTENT_URI: $videoUriStr"
                        )
                }
                is MediaSource.FilePath -> {
                    LogTrack.lectureI(lectureId, "WORKER_VIDEO_SOURCE_TYPE", "file_path")
                    source.path
                }
            }

            LogTrack.lectureI(lectureId, "WORKER_VIDEO_PATH", filePath)

            // 2. 文件存在检查
            val file = File(filePath)
            if (!file.exists()) {
                return@withContext VideoValidationResult.Invalid("FILE_NOT_FOUND: $filePath")
            }
            LogTrack.lectureI(lectureId, "VIDEO_FILE_EXISTS", "true")

            // 3. 文件大小检查
            val fileSize = file.length()
            if (fileSize <= 0) {
                return@withContext VideoValidationResult.Invalid("FILE_EMPTY: size=$fileSize")
            }
            LogTrack.lectureI(lectureId, "VIDEO_FILE_SIZE", "$fileSize")

            // 4. MediaExtractor 可打开检查
            val extractor = MediaExtractor()
            // trackCount 在 finally 之后还要写日志，声明必须放在 try 外面
            var trackCount = 0
            try {
                try {
                    extractor.setDataSource(filePath)
                } catch (e: Exception) {
                    return@withContext VideoValidationResult.Invalid("CANNOT_OPEN: ${e.message}")
                }

                // 5. track 检查
                var hasVideoTrack = false
                var hasAudioTrack = false
                for (i in 0 until extractor.trackCount) {
                    trackCount++
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("video/")) hasVideoTrack = true
                    if (mime.startsWith("audio/")) hasAudioTrack = true
                }

                LogTrack.lectureI(lectureId, "VIDEO_TRACK_COUNT",
                    "$trackCount video=$hasVideoTrack audio=$hasAudioTrack")

                if (!hasVideoTrack && !hasAudioTrack) {
                    return@withContext VideoValidationResult.Invalid("NO_TRACKS: trackCount=0")
                }

                if (!hasVideoTrack) {
                    return@withContext VideoValidationResult.Invalid("NO_VIDEO_TRACK: only audio tracks")
                }
            } finally {
                // 提前返回与异常路径都必须释放，原生资源不会随 GC 立即回收
                try { extractor.release() } catch (_: Exception) { }
            }

            // 额外：MediaMetadataRetriever 验证
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(filePath)
                val durationStr = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                val duration = durationStr?.toLongOrNull() ?: 0L
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                LogTrack.lectureI(lectureId, "VIDEO_DURATION", "$duration")
                LogTrack.lectureI(lectureId, "VIDEO_WIDTH", "$width")
                LogTrack.lectureI(lectureId, "VIDEO_HEIGHT", "$height")

                if (duration <= 0) {
                    return@withContext VideoValidationResult.Invalid("ZERO_DURATION: dur=$duration")
                }
            } catch (e: Exception) {
                // retriever 失败不影响 extractor 的结果
                LogTrack.lectureW(lectureId, "VIDEO_METADATA_WARN", e.message ?: "")
            } finally {
                try { retriever.release() } catch (_: Exception) { }
            }

            LogTrack.lectureI(lectureId, "VIDEO_INTEGRITY_SUCCESS",
                "size=$fileSize tracks=$trackCount")
            VideoValidationResult.Valid(filePath, fileSize)
        } catch (e: CancellationException) {
            // 取消不判「视频无效」：中断不是文件损坏。
            throw e
        } catch (e: Exception) {
            LogTrack.lectureE(lectureId, "VIDEO_INTEGRITY_FAILED",
                "validation exception: ${e.message}", e)
            VideoValidationResult.Invalid("EXCEPTION: ${e.message}")
        }
    }

    /**
     * 把音频转存到公共 Music/讲忆 目录。
     *
     * @return 成功返回 content:// URI；失败返回 [file] 的绝对路径（调用方应保留本地文件）。
     */
    private fun saveToMediaStore(file: File, lectureId: String): String {
        val contentValues = ContentValues().apply {
            put(MediaStore.Audio.Media.DISPLAY_NAME, "lecture_audio_${lectureId.take(8)}.m4a")
            put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
            put(MediaStore.Audio.Media.RELATIVE_PATH, "${android.os.Environment.DIRECTORY_MUSIC}/讲忆")
            put(MediaStore.Audio.Media.IS_PENDING, 1)
        }
        val uri = applicationContext.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, contentValues)
            ?: return file.absolutePath

        val copied = try {
            applicationContext.contentResolver.openOutputStream(uri)?.use { output ->
                file.inputStream().use { input -> input.copyTo(output) }
                true
            } ?: false
        } catch (e: Exception) {
            LogTrack.lectureW(lectureId, "MEDIASTORE_COPY_FAILED", "${e.message}")
            false
        }

        if (!copied) {
            // 清理空的 MediaStore 占位记录，避免相册里留下一个 0 字节文件
            try { applicationContext.contentResolver.delete(uri, null, null) } catch (_: Exception) { }
            return file.absolutePath
        }

        val updateValues = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
        applicationContext.contentResolver.update(uri, updateValues, null, null)
        return uri.toString()
    }

    /**
     * 处理完成后自动触发视频合成。
     *
     * Android 12+ 有「后台启动前台服务」限制，Worker 里直接
     * `startForegroundService` 可能抛 `ForegroundServiceStartNotAllowedException`。
     * 所以这里只做尽力而为：失败只记日志，播放页打开时还有一次机会
     * （`PlaybackViewModel.loadSession()` 里会补一次，那时应用在前台）。
     *
     * `ComposeForegroundService` 标了 media3 的 `@UnstableApi`（它内部用 Transformer），
     * 引用它的类/常量需要显式 opt-in，否则 lint 的 `UnsafeOptInUsageError` 会报红。
     */
    @androidx.annotation.OptIn(UnstableApi::class)
    private fun startAutoCompose(lectureId: String) {
        try {
            val intent = Intent(applicationContext, ComposeForegroundService::class.java).apply {
                action = ComposeForegroundService.ACTION_START_COMPOSE
                putExtra(ComposeForegroundService.EXTRA_LECTURE_ID, lectureId)
            }
            ContextCompat.startForegroundService(applicationContext, intent)
            LogTrack.lectureI(lectureId, "COMPOSE_AUTO_ENQUEUED", "trigger=processing_completed")
        } catch (e: Exception) {
            LogTrack.lectureW(lectureId, "COMPOSE_AUTO_ENQUEUE_FAILED", "reason=${e.message}")
        }
    }

    private fun partialSuccess(
        lectureId: String,
        videoSuccess: Boolean, audioSuccess: Boolean,
        subtitleSuccess: Boolean, aiSuccess: Boolean,
        subtitleCount: Int
    ): Result {
        val overallSuccess = videoSuccess || audioSuccess
        android.util.Log.d(TAG, "WORKER_PARTIAL_SUCCESS lectureId=$lectureId: video=$videoSuccess audio=$audioSuccess subtitle=$subtitleSuccess ai=$aiSuccess count=$subtitleCount")
        return Result.success(workDataOf(
            KEY_RESULT to if (overallSuccess) "partial_success" else "no_usable_output",
            KEY_VIDEO_SUCCESS to videoSuccess,
            KEY_AUDIO_SUCCESS to audioSuccess,
            KEY_SUBTITLE_SUCCESS to subtitleSuccess,
            KEY_AI_SUCCESS to aiSuccess,
            KEY_SUBTITLE_COUNT to subtitleCount
        ))
    }

    private fun failure(message: String): Result {
        android.util.Log.e(TAG, "WORKER_RETURN_FAILURE: $message")
        return Result.failure(workDataOf(KEY_RESULT to message))
    }
}

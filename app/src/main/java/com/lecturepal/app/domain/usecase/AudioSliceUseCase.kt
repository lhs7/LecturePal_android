package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.repository.IAudioSliceRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AudioSliceUseCase @Inject constructor(
    private val audioSliceRepo: IAudioSliceRepo,
    private val lectureRepo: ILectureRepo
) {

    suspend fun sliceAudio(
        lectureId: String,
        startTimeMs: Long,
        endTimeMs: Long
    ): Result<AudioSlice> {
        return withContext(Dispatchers.IO) {
            try {
                val sessionResult = lectureRepo.getSessionById(lectureId)
                val session = sessionResult.data ?: return@withContext Result.failure(404, "会话不存在")

                if (startTimeMs >= endTimeMs) {
                    return@withContext Result.failure(400, "开始时间必须小于结束时间")
                }

                if (endTimeMs > session.durationMs) {
                    return@withContext Result.failure(400, "结束时间超出音频时长")
                }

                val audioPath = session.audioPath
                if (audioPath.isEmpty()) {
                    return@withContext Result.failure(400, "音频文件不存在")
                }

                lectureRepo.updateProcessingProgress(lectureId, 0, "AUDIO_SLICE", "音频切片中")

                val slice = audioSliceRepo.sliceAudio(audioPath, lectureId, startTimeMs, endTimeMs)

                lectureRepo.updateProcessingProgress(lectureId, 100, "AUDIO_SLICE", "音频切片完成")

                Result.success(slice)
            } catch (e: Exception) {
                android.util.Log.e("AudioSliceUseCase", "Slice audio failed: ${e.message}", e)
                lectureRepo.updateProcessingProgress(lectureId, -1, "AUDIO_SLICE", e.message ?: "切片失败")
                Result.failure(500, e.message ?: "音频切片失败")
            }
        }
    }

    suspend fun sliceAudioIntoSegments(
        lectureId: String,
        segmentDurationMs: Long
    ): Result<List<AudioSlice>> {
        return withContext(Dispatchers.IO) {
            try {
                val sessionResult = lectureRepo.getSessionById(lectureId)
                val session = sessionResult.data ?: return@withContext Result.failure(404, "会话不存在")

                val audioPath = session.audioPath
                if (audioPath.isEmpty()) {
                    return@withContext Result.failure(400, "音频文件不存在")
                }

                if (segmentDurationMs < 1000) {
                    return@withContext Result.failure(400, "分段时长不能小于1秒")
                }

                lectureRepo.updateProcessingProgress(lectureId, 0, "AUDIO_SEGMENT", "音频分段中")

                val slices = audioSliceRepo.sliceAudioIntoSegments(audioPath, lectureId, segmentDurationMs)

                lectureRepo.updateProcessingProgress(lectureId, 100, "AUDIO_SEGMENT", "音频分段完成")

                Result.success(slices)
            } catch (e: Exception) {
                android.util.Log.e("AudioSliceUseCase", "Segment audio failed: ${e.message}", e)
                lectureRepo.updateProcessingProgress(lectureId, -1, "AUDIO_SEGMENT", e.message ?: "分段失败")
                Result.failure(500, e.message ?: "音频分段失败")
            }
        }
    }

    suspend fun getSlicesByLectureId(lectureId: String): Result<List<AudioSlice>> {
        return withContext(Dispatchers.IO) {
            try {
                val slices = audioSliceRepo.getSlicesByLectureId(lectureId)
                Result.success(slices)
            } catch (e: Exception) {
                android.util.Log.e("AudioSliceUseCase", "Get slices failed: ${e.message}", e)
                Result.failure(500, e.message ?: "获取切片列表失败")
            }
        }
    }

    suspend fun deleteSlice(sliceId: String): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                audioSliceRepo.deleteSlice(sliceId)
                Result.success()
            } catch (e: Exception) {
                android.util.Log.e("AudioSliceUseCase", "Delete slice failed: ${e.message}", e)
                Result.failure(500, e.message ?: "删除切片失败")
            }
        }
    }

    suspend fun deleteAllSlices(lectureId: String): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                audioSliceRepo.deleteSlicesByLectureId(lectureId)
                Result.success()
            } catch (e: Exception) {
                android.util.Log.e("AudioSliceUseCase", "Delete all slices failed: ${e.message}", e)
                Result.failure(500, e.message ?: "删除所有切片失败")
            }
        }
    }
}
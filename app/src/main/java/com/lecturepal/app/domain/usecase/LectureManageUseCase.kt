package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.Subtitle
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

class LectureManageUseCase @Inject constructor(
    private val lectureRepo: ILectureRepo,
    private val subtitleRepo: ISubtitleRepo,
    private val captureImageRepo: ICaptureImageRepo
) {

    fun getAllSessions(): Flow<List<LectureSession>> = lectureRepo.getAllSessions()

    suspend fun getSessionById(id: String): Result<LectureSession> {
        return withContext(Dispatchers.IO) {
            val result = lectureRepo.getSessionById(id)
            if (result.isSuccess && result.data != null) {
                Result.success(result.data)
            } else {
                Result.failure(404, result.message)
            }
        }
    }

    suspend fun deleteSession(id: String): Result<Unit> {
        return withContext(Dispatchers.IO) {
            try {
                lectureRepo.deleteSession(id)
                Result.success()
            } catch (e: Exception) {
                android.util.Log.e("LectureManageUseCase", "Delete session failed: ${e.message}", e)
                Result.failure(500, e.message ?: "删除失败")
            }
        }
    }

    /**
     * 改名。
     *
     * 🔴 走仓库的定向 UPDATE，不再「读整行 → copy(title) → 整行写回」：
     * 后者与合成服务回写 videoPath / Worker 回写进度是并发写，整行写回会用旧值
     * 冲掉对方刚写入的结果。
     */
    suspend fun updateSessionTitle(id: String, title: String): Result<LectureSession> {
        return withContext(Dispatchers.IO) {
            try {
                val result = lectureRepo.updateTitle(id, title)
                if (result.isSuccess && result.data != null) {
                    Result.success(result.data)
                } else {
                    Result.failure(
                        result.errorCode.takeIf { it != 0 } ?: 404,
                        result.message
                    )
                }
            } catch (e: Exception) {
                android.util.Log.e("LectureManageUseCase", "Update title failed: ${e.message}", e)
                Result.failure(500, e.message ?: "更新失败")
            }
        }
    }

    suspend fun getProcessingSessions(): Result<List<LectureSession>> {
        return withContext(Dispatchers.IO) {
            val result = lectureRepo.getProcessingSessions()
            Result.success(result.data ?: emptyList())
        }
    }

    suspend fun getFailedSessions(): Result<List<LectureSession>> {
        return withContext(Dispatchers.IO) {
            val result = lectureRepo.getFailedSessions()
            Result.success(result.data ?: emptyList())
        }
    }

    suspend fun getSubtitlesByLectureId(lectureId: String): Result<List<Subtitle>> {
        return withContext(Dispatchers.IO) {
            try {
                val subtitles = subtitleRepo.getSubtitlesByLectureId(lectureId)
                Result.success(subtitles)
            } catch (e: Exception) {
                android.util.Log.e("LectureManageUseCase", "Get subtitles failed: ${e.message}", e)
                Result.failure(500, e.message ?: "获取字幕失败")
            }
        }
    }

    suspend fun getImagesByLectureId(lectureId: String): Result<List<CaptureImage>> {
        return withContext(Dispatchers.IO) {
            try {
                val images = captureImageRepo.getImagesByLectureId(lectureId)
                Result.success(images)
            } catch (e: Exception) {
                android.util.Log.e("LectureManageUseCase", "Get images failed: ${e.message}", e)
                Result.failure(500, e.message ?: "获取图片失败")
            }
        }
    }
}
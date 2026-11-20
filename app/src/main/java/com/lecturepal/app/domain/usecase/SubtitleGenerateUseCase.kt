package com.lecturepal.app.domain.usecase

import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.SubtitleGenerator
import javax.inject.Inject

/**
 * 字幕生成。
 *
 * 直接依赖 [SubtitleGenerator] —— 之前经 LectureRepository 转发，
 * 该门面类只做单行透传，不接触任何 DAO，已删除。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class SubtitleGenerateUseCase @Inject constructor(private val subtitleGenerator: SubtitleGenerator) {

    suspend operator fun invoke(
        audioUri: Uri,
        onProgress: (Float) -> Unit
    ): Result<String> {
        return subtitleGenerator.generateSubtitle(audioUri, onProgress)
    }
}

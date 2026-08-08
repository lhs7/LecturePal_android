package com.lecturepal.app.domain.usecase

import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.repository.LectureRepository

@RequiresApi(Build.VERSION_CODES.Q)
class SubtitleGenerateUseCase(private val repository: LectureRepository) {

    suspend operator fun invoke(
        audioUri: Uri,
        onProgress: (Float) -> Unit
    ): Result<String> {
        return repository.generateSubtitle(audioUri, onProgress)
    }
}
package com.lecturepal.app.domain.usecase

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.repository.LectureRepository

@RequiresApi(Build.VERSION_CODES.Q)
class AudioTrimUseCase(private val repository: LectureRepository) {

    suspend operator fun invoke(
        context: Context,
        srcUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFileName: String = "trimmed.m4a"
    ): Result<Uri> {
        return repository.trimAudio(context, srcUri, startMs, endMs, outputFileName)
    }
}
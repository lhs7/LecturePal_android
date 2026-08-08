package com.lecturepal.app.domain.usecase

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.repository.LectureRepository
import javax.inject.Inject

@RequiresApi(Build.VERSION_CODES.Q)
class VideoComposeUseCase @Inject constructor(private val repository: LectureRepository) {

    suspend operator fun invoke(
        context: Context,
        videoUris: List<Uri>,
        imageUris: List<Uri>,
        imageDurationMs: Long = 3000,
        bgMusicUri: Uri?,
        outputFileName: String
    ): Result<Uri> {
        return repository.composeVideo(context, videoUris, imageUris, imageDurationMs, bgMusicUri, outputFileName)
    }
}
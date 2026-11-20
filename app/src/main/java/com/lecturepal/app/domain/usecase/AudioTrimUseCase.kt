package com.lecturepal.app.domain.usecase

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.AudioTrimmer
import javax.inject.Inject

/**
 * 音频裁剪。
 *
 * 直接依赖 [AudioTrimmer] —— 之前多套了一层 LectureRepository 门面，
 * 但那层对每个方法都是单行转发、不接触任何 DAO，没有承担 repository 的职责。
 */
@RequiresApi(Build.VERSION_CODES.Q)
class AudioTrimUseCase @Inject constructor(private val audioTrimmer: AudioTrimmer) {

    suspend operator fun invoke(
        context: Context,
        srcUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFileName: String = "trimmed.m4a"
    ): Result<Uri> {
        return audioTrimmer.trimAudio(context, srcUri, startMs, endMs, outputFileName)
    }
}

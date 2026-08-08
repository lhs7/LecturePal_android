package com.lecturepal.app.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.annotation.RequiresApi
import com.lecturepal.app.core.Result
import com.lecturepal.app.data.local.AudioTrimmer
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.data.local.SubtitleGenerator
import com.lecturepal.app.data.local.VideoComposer

@RequiresApi(Build.VERSION_CODES.Q)
class LectureRepository(
    private val audioTrimmer: AudioTrimmer,
    private val perspectiveCorrector: PerspectiveCorrector,
    private val subtitleGenerator: SubtitleGenerator,
    private val videoComposer: VideoComposer
) {

    suspend fun trimAudio(
        context: Context,
        srcUri: Uri,
        startMs: Long,
        endMs: Long,
        outputFileName: String = "trimmed.m4a"
    ): Result<Uri> {
        return audioTrimmer.trimAudio(context, srcUri, startMs, endMs, outputFileName)
    }

    fun correctPerspective(bitmap: Bitmap): Bitmap {
        return perspectiveCorrector.correctPerspective(bitmap)
    }

    suspend fun generateSubtitle(
        audioUri: Uri,
        onProgress: (Float) -> Unit
    ): Result<String> {
        return subtitleGenerator.generateSubtitle(audioUri, onProgress)
    }

    suspend fun composeVideo(
        context: Context,
        videoUris: List<Uri>,
        imageUris: List<Uri>,
        imageDurationMs: Long = 3000,
        bgMusicUri: Uri?,
        outputFileName: String
    ): Result<Uri> {
        return videoComposer.composeVideo(context, videoUris, imageUris, imageDurationMs, bgMusicUri, outputFileName)
    }
}
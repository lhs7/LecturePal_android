package com.lecturepal.app.data.repository

import android.net.Uri
import com.lecturepal.app.data.local.Media3ComposeDataSource
import com.lecturepal.app.data.local.MediaInput
import com.lecturepal.app.domain.repository.IVideoComposeRepo
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class VideoComposeRepoImpl @Inject constructor(
    private val media3ComposeDataSource: Media3ComposeDataSource
) : IVideoComposeRepo {

    override suspend fun composeVideo(
        lectureId: String,
        mediaInputs: List<MediaInput>,
        backgroundMusicUri: Uri?
    ): String {
        return media3ComposeDataSource.composeVideo(
            lectureId = lectureId,
            mediaInputs = mediaInputs,
            backgroundMusicUri = backgroundMusicUri
        )
    }

    override suspend fun composeVideo(
        lectureId: String,
        audioPath: String,
        imagePaths: List<String>,
        imageTimestamps: List<Long>,
        subtitleList: List<Pair<String, LongRange>>
    ): String {
        return media3ComposeDataSource.composeVideo(
            lectureId = lectureId,
            audioPath = audioPath,
            imagePaths = imagePaths,
            imageTimestamps = imageTimestamps,
            subtitleList = subtitleList
        )
    }

    override suspend fun copyToPublicAlbum(videoPath: String, title: String): Boolean {
        return media3ComposeDataSource.copyToPublicAlbum(videoPath, title)
    }

    override fun getComposeProgress(): Flow<Int> {
        return media3ComposeDataSource.getComposeProgress()
    }

    override fun getComposeStage(): Flow<String> {
        return media3ComposeDataSource.getComposeStage()
    }

    override fun isComposing(): Boolean {
        return media3ComposeDataSource.isComposing()
    }

    override suspend fun cancelCompose() {
        media3ComposeDataSource.cancelCompose()
    }
}

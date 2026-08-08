package com.lecturepal.app.domain.repository

import android.net.Uri
import com.lecturepal.app.data.local.MediaInput
import kotlinx.coroutines.flow.Flow

interface IVideoComposeRepo {
    suspend fun composeVideo(
        lectureId: String,
        mediaInputs: List<MediaInput>,
        backgroundMusicUri: Uri? = null
    ): String

    suspend fun composeVideo(
        lectureId: String,
        audioPath: String,
        imagePaths: List<String>,
        imageTimestamps: List<Long>,
        subtitleList: List<Pair<String, LongRange>>
    ): String

    suspend fun copyToPublicAlbum(videoPath: String, title: String): Boolean

    fun getComposeProgress(): Flow<Int>
    fun getComposeStage(): Flow<String>
    fun isComposing(): Boolean
    suspend fun cancelCompose()
}
package com.lecturepal.app.data.local

import android.net.Uri

sealed class MediaInput {
    data class Image(val uri: Uri, val durationUs: Long) : MediaInput()
    data class VideoClip(val uri: Uri) : MediaInput()
}

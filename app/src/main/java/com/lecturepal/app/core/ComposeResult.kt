package com.lecturepal.app.core

data class ComposeResult(
    val success: Boolean,
    val errorCode: ComposeErrorCode,
    val outputPath: String?,
    val errorMessage: String?,
    val durationMs: Long = 0,
    val frameCount: Int = 0,
    val savedToAlbum: Boolean = false
) {
    companion object {
        fun success(
            outputPath: String,
            durationMs: Long = 0,
            frameCount: Int = 0,
            savedToAlbum: Boolean = false
        ): ComposeResult {
            return ComposeResult(
                success = true,
                errorCode = ComposeErrorCode.SUCCESS,
                outputPath = outputPath,
                errorMessage = null,
                durationMs = durationMs,
                frameCount = frameCount,
                savedToAlbum = savedToAlbum
            )
        }

        fun failure(
            errorCode: ComposeErrorCode,
            errorMessage: String? = null,
            outputPath: String? = null
        ): ComposeResult {
            return ComposeResult(
                success = false,
                errorCode = errorCode,
                outputPath = outputPath,
                errorMessage = errorMessage ?: errorCode.internalMessage
            )
        }
    }
}
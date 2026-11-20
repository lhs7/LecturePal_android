package com.lecturepal.app.domain.model

data class CaptureImage(
    val captureId: String,
    val lectureId: String,
    val imagePath: String,
    val audioTimestampUs: Long,
    val correctedImagePath: String?,
    val orderIndex: Int,
    val createTime: Long,
    val correctionStatus: String = CorrectionStatus.PENDING,
    val correctionMode: String = "",  // "CORRECTED", "FALLBACK_ORIGINAL", or ""
    val sessionRelativeMs: Long = 0L,  // 用户触发拍照瞬间相对于 session 开始的时间（ms）
    val galleryUri: String? = null     // 矫正后保存到系统相册的 content:// URI
) {
    object CorrectionStatus {
        const val PENDING = "PENDING"
        const val ENQUEUED = "ENQUEUED"
        const val RUNNING = "RUNNING"
        const val SUCCEEDED = "SUCCEEDED"
        const val FAILED = "FAILED"
        const val SKIPPED = "SKIPPED"
    }
}
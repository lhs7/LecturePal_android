package com.lecturepal.app.domain.repository

import com.lecturepal.app.domain.model.CaptureImage

interface ICaptureImageRepo {
    suspend fun getImagesByLectureId(lectureId: String): List<CaptureImage>
    suspend fun getImageById(id: String): CaptureImage?
    suspend fun saveImage(image: CaptureImage)
    suspend fun deleteImagesByLectureId(lectureId: String)
    suspend fun updateCorrectedPath(id: String, correctedPath: String)
    suspend fun updateCorrectedPath(id: String, correctedPath: String, mode: String)
    suspend fun updateCorrectionStatus(id: String, status: String)
    suspend fun updateGalleryUri(id: String, galleryUri: String)
    suspend fun countImagesByLectureId(lectureId: String): Int

    /** 每场讲座的第一张图（lectureId → 本地绝对路径），供首页列表缩略图使用。 */
    suspend fun getFirstImagePaths(): Map<String, String>
}
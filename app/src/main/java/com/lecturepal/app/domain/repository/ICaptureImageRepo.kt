package com.lecturepal.app.domain.repository

import com.lecturepal.app.domain.model.CaptureImage

interface ICaptureImageRepo {
    suspend fun getImagesByLectureId(lectureId: String): List<CaptureImage>
    suspend fun getImageById(id: String): CaptureImage?
    suspend fun saveImage(image: CaptureImage)
    suspend fun deleteImage(id: String)
    suspend fun deleteImagesByLectureId(lectureId: String)
    suspend fun updateCorrectedPath(id: String, correctedPath: String)
    suspend fun countImagesByLectureId(lectureId: String): Int
}
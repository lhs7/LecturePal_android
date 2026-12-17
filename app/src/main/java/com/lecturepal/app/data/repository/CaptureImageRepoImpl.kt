package com.lecturepal.app.data.repository

import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.entity.CaptureImageEntity
import com.lecturepal.app.domain.model.CaptureImage
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import javax.inject.Inject

class CaptureImageRepoImpl @Inject constructor(
    private val database: LectureDatabase
) : ICaptureImageRepo {

    override suspend fun getImagesByLectureId(lectureId: String): List<CaptureImage> {
        return database.captureImageDao().getImagesByLectureId(lectureId).map { it.toDomain() }
    }

    override suspend fun getImageById(id: String): CaptureImage? {
        return database.captureImageDao().getImageById(id)?.toDomain()
    }

    override suspend fun saveImage(image: CaptureImage) {
        database.captureImageDao().upsertImage(image.toEntity())
    }

    override suspend fun deleteImagesByLectureId(lectureId: String) {
        database.captureImageDao().deleteImagesByLectureId(lectureId)
    }

    override suspend fun updateCorrectedPath(id: String, correctedPath: String) {
        database.captureImageDao().updateCorrectedPath(id, correctedPath)
    }

    override suspend fun updateCorrectedPath(id: String, correctedPath: String, mode: String) {
        database.captureImageDao().updateCorrectedPathWithMode(id, correctedPath, mode)
    }

    override suspend fun updateCorrectionStatus(id: String, status: String) {
        database.captureImageDao().updateCorrectionStatus(id, status)
    }

    override suspend fun updateGalleryUri(id: String, galleryUri: String) {
        database.captureImageDao().updateGalleryUri(id, galleryUri)
    }

    override suspend fun countImagesByLectureId(lectureId: String): Int {
        return database.captureImageDao().countImagesByLectureId(lectureId)
    }

    override suspend fun getFirstImagePaths(): Map<String, String> {
        return database.captureImageDao().getFirstImagePaths()
            .associate { it.lectureId to it.path }
    }

    private fun CaptureImageEntity.toDomain(): CaptureImage {
        return CaptureImage(
            captureId = captureId,
            lectureId = lectureId,
            imagePath = imagePath,
            audioTimestampUs = audioTimestampUs,
            correctedImagePath = correctedImagePath,
            orderIndex = orderIndex,
            createTime = createTime,
            correctionStatus = correctionStatus,
            correctionMode = correctionMode,
            sessionRelativeMs = sessionRelativeMs,
            galleryUri = galleryUri
        )
    }

    private fun CaptureImage.toEntity(): CaptureImageEntity {
        return CaptureImageEntity(
            captureId = captureId,
            lectureId = lectureId,
            imagePath = imagePath,
            audioTimestampUs = audioTimestampUs,
            correctedImagePath = correctedImagePath,
            orderIndex = orderIndex,
            createTime = createTime,
            correctionStatus = correctionStatus,
            correctionMode = correctionMode,
            sessionRelativeMs = sessionRelativeMs,
            galleryUri = galleryUri
        )
    }
}
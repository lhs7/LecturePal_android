package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.CaptureImageEntity

@Dao
interface CaptureImageDao {

    @Query("SELECT * FROM capture_images WHERE lectureId = :lectureId ORDER BY orderIndex")
    suspend fun getImagesByLectureId(lectureId: String): List<CaptureImageEntity>

    @Query("SELECT * FROM capture_images WHERE captureId = :id")
    suspend fun getImageById(id: String): CaptureImageEntity?

    @Upsert
    suspend fun upsertImage(image: CaptureImageEntity)

    @Upsert
    suspend fun upsertImages(images: List<CaptureImageEntity>)

    @Query("DELETE FROM capture_images WHERE captureId = :id")
    suspend fun deleteImageById(id: String)

    @Query("DELETE FROM capture_images WHERE lectureId = :lectureId")
    suspend fun deleteImagesByLectureId(lectureId: String)

    @Query("UPDATE capture_images SET correctedImagePath = :correctedPath WHERE captureId = :id")
    suspend fun updateCorrectedPath(id: String, correctedPath: String)

    @Query("UPDATE capture_images SET correctedImagePath = :correctedPath, correctionMode = :mode WHERE captureId = :id")
    suspend fun updateCorrectedPathWithMode(id: String, correctedPath: String, mode: String)

    @Query("UPDATE capture_images SET correctionStatus = :status WHERE captureId = :id")
    suspend fun updateCorrectionStatus(id: String, status: String)

    @Query("UPDATE capture_images SET galleryUri = :galleryUri WHERE captureId = :id")
    suspend fun updateGalleryUri(id: String, galleryUri: String)

    @Query("SELECT COUNT(*) FROM capture_images WHERE lectureId = :lectureId")
    suspend fun countImagesByLectureId(lectureId: String): Int

    @Query("SELECT * FROM capture_images WHERE lectureId = :lectureId AND correctedImagePath IS NOT NULL ORDER BY orderIndex")
    suspend fun getCorrectedImagesByLectureId(lectureId: String): List<CaptureImageEntity>

    /**
     * 查出矫正图仍指向旧共享目录（`files/lecture/corrected/`）的行。
     * 只给 [com.lecturepal.app.data.local.LegacyCorrectedDirMigration] 用。
     */
    @Query("SELECT * FROM capture_images WHERE correctedImagePath LIKE '%/lecture/corrected/%'")
    suspend fun getImagesInLegacyCorrectedDir(): List<CaptureImageEntity>
}
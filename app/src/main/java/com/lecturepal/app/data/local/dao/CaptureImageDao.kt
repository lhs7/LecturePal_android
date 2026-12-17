package com.lecturepal.app.data.local.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import com.lecturepal.app.data.local.entity.CaptureImageEntity

/**
 * 首页缩略图投影：每场讲座的第一张图。
 *
 * 优先用矫正后的图（`correctedImagePath`），没矫正成功才回退原图；
 * `orderIndex` 取 MIN 保证拿到的是第一张幻灯片而不是任意一张。
 * 这是纯查询，不改表结构，不触发 Room 迁移。
 */
data class LectureThumbnail(
    val lectureId: String,
    val path: String
)

@Dao
interface CaptureImageDao {

    @Query("SELECT * FROM capture_images WHERE lectureId = :lectureId ORDER BY orderIndex")
    suspend fun getImagesByLectureId(lectureId: String): List<CaptureImageEntity>

    @Query("SELECT * FROM capture_images WHERE captureId = :id")
    suspend fun getImageById(id: String): CaptureImageEntity?

    @Upsert
    suspend fun upsertImage(image: CaptureImageEntity)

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

    /**
     * 查出矫正图仍指向旧共享目录（`files/lecture/corrected/`）的行。
     * 只给 [com.lecturepal.app.data.local.LegacyCorrectedDirMigration] 用。
     */
    @Query("SELECT * FROM capture_images WHERE correctedImagePath LIKE '%/lecture/corrected/%'")
    suspend fun getImagesInLegacyCorrectedDir(): List<CaptureImageEntity>

    /** 首页列表缩略图：每场讲座取第一张（见 [LectureThumbnail] 注释）。 */
    @Query(
        """
        SELECT c.lectureId AS lectureId,
               COALESCE(NULLIF(c.correctedImagePath, ''), c.imagePath) AS path
        FROM capture_images c
        WHERE c.orderIndex = (
            SELECT MIN(orderIndex) FROM capture_images WHERE lectureId = c.lectureId
        )
        GROUP BY c.lectureId
        """
    )
    suspend fun getFirstImagePaths(): List<LectureThumbnail>
}
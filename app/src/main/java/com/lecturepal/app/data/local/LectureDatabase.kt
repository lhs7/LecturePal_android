package com.lecturepal.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lecturepal.app.data.local.dao.AppConfigDao
import com.lecturepal.app.data.local.dao.AudioSliceDao
import com.lecturepal.app.data.local.dao.CaptureImageDao
import com.lecturepal.app.data.local.dao.LectureSessionDao
import com.lecturepal.app.data.local.dao.SubtitleDao
import com.lecturepal.app.data.local.entity.AppConfigEntity
import com.lecturepal.app.data.local.entity.AudioSliceEntity
import com.lecturepal.app.data.local.entity.CaptureImageEntity
import com.lecturepal.app.data.local.entity.LectureSessionEntity
import com.lecturepal.app.data.local.entity.SubtitleEntity

@Database(
    entities = [
        LectureSessionEntity::class,
        CaptureImageEntity::class,
        AudioSliceEntity::class,
        SubtitleEntity::class,
        AppConfigEntity::class,
        com.lecturepal.app.data.local.entity.AiResultEntity::class
    ],
    version = 6,
    exportSchema = true
)
abstract class LectureDatabase : RoomDatabase() {

    abstract fun lectureSessionDao(): LectureSessionDao
    abstract fun captureImageDao(): CaptureImageDao
    abstract fun audioSliceDao(): AudioSliceDao
    abstract fun subtitleDao(): SubtitleDao
    abstract fun appConfigDao(): AppConfigDao
    abstract fun aiResultDao(): com.lecturepal.app.data.local.dao.AiResultDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStatus TEXT DEFAULT 'PROCESSING_NONE'")
                db.execSQL("ALTER TABLE lectures ADD COLUMN lastError TEXT DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingProgress INTEGER DEFAULT 0")
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStage TEXT DEFAULT ''")
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStageDetail TEXT DEFAULT ''")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS lecture_sessions (
                        lectureId TEXT PRIMARY KEY NOT NULL,
                        title TEXT NOT NULL,
                        durationMs INTEGER NOT NULL,
                        startTime INTEGER NOT NULL,
                        endTime INTEGER NOT NULL,
                        audioPath TEXT NOT NULL,
                        videoPath TEXT,
                        imageCount INTEGER NOT NULL,
                        summaryText TEXT,
                        isCompleted INTEGER NOT NULL,
                        isVideoGenerated INTEGER NOT NULL,
                        processingStatus TEXT DEFAULT 'PROCESSING_NONE',
                        processingProgress INTEGER DEFAULT 0,
                        processingStage TEXT DEFAULT '',
                        processingStageDetail TEXT DEFAULT '',
                        lastError TEXT DEFAULT '',
                        errorCode INTEGER DEFAULT 0,
                        createTime INTEGER DEFAULT 0
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS capture_images (
                        captureId TEXT PRIMARY KEY NOT NULL,
                        lectureId TEXT NOT NULL,
                        imagePath TEXT NOT NULL,
                        audioTimestampUs INTEGER NOT NULL,
                        correctedImagePath TEXT,
                        orderIndex INTEGER DEFAULT 0,
                        createTime INTEGER DEFAULT 0,
                        FOREIGN KEY(lectureId) REFERENCES lecture_sessions(lectureId) ON DELETE CASCADE
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS audio_slices (
                        sliceId TEXT PRIMARY KEY NOT NULL,
                        lectureId TEXT NOT NULL,
                        slicePath TEXT NOT NULL,
                        startTimeUs INTEGER NOT NULL,
                        endTimeUs INTEGER NOT NULL,
                        durationUs INTEGER NOT NULL,
                        isProcessed INTEGER DEFAULT 0,
                        createTime INTEGER DEFAULT 0,
                        FOREIGN KEY(lectureId) REFERENCES lecture_sessions(lectureId) ON DELETE CASCADE
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS subtitles (
                        subtitleId TEXT PRIMARY KEY NOT NULL,
                        lectureId TEXT NOT NULL,
                        text TEXT NOT NULL,
                        startTimeMs INTEGER NOT NULL,
                        endTimeMs INTEGER NOT NULL,
                        confidence REAL DEFAULT -1,
                        orderIndex INTEGER DEFAULT 0,
                        createTime INTEGER DEFAULT 0,
                        FOREIGN KEY(lectureId) REFERENCES lecture_sessions(lectureId) ON DELETE CASCADE
                    )
                """.trimIndent())

                db.execSQL("""
                    INSERT INTO lecture_sessions (
                        lectureId, title, durationMs, startTime, endTime, audioPath, videoPath,
                        imageCount, summaryText, isCompleted, isVideoGenerated, processingStatus,
                        processingProgress, processingStage, processingStageDetail, lastError
                    )
                    SELECT lectureId, title, durationMs, startTime, endTime, audioPath, videoPath,
                           imageCount, summaryText, isCompleted, isVideoGenerated, processingStatus,
                           processingProgress, processingStage, processingStageDetail, lastError
                    FROM lectures
                """.trimIndent())

                db.execSQL("DROP TABLE lectures")

                db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_images_lectureId ON capture_images(lectureId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_images_audioTimestampUs ON capture_images(audioTimestampUs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audio_slices_lectureId ON audio_slices(lectureId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_audio_slices_startTimeUs ON audio_slices(startTimeUs)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subtitles_lectureId ON subtitles(lectureId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_subtitles_startTimeMs ON subtitles(startTimeMs)")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS app_config (
                        configKey TEXT PRIMARY KEY NOT NULL,
                        defaultVideoQuality TEXT NOT NULL,
                        defaultAudioBitrate INTEGER NOT NULL,
                        autoSaveAlbum INTEGER NOT NULL,
                        enableSubtitle INTEGER NOT NULL,
                        lastSessionId TEXT NOT NULL,
                        versionCode INTEGER NOT NULL,
                        createTime INTEGER NOT NULL,
                        updateTime INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS ai_results (
                        resultId TEXT PRIMARY KEY NOT NULL,
                        lectureId TEXT NOT NULL,
                        summaryText TEXT NOT NULL DEFAULT '',
                        keyPointsJson TEXT NOT NULL DEFAULT '[]',
                        knowledgeGraphJson TEXT NOT NULL DEFAULT '{}',
                        keywordsJson TEXT NOT NULL DEFAULT '[]',
                        providerType TEXT NOT NULL DEFAULT 'openai',
                        status TEXT NOT NULL DEFAULT 'PENDING',
                        errorMessage TEXT NOT NULL DEFAULT '',
                        createTime INTEGER NOT NULL,
                        updateTime INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("CREATE INDEX IF NOT EXISTS index_ai_results_lectureId ON ai_results(lectureId)")
            }
        }

        val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
    }
}
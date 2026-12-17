package com.lecturepal.app.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.lecturepal.app.data.local.dao.AudioSliceDao
import com.lecturepal.app.data.local.dao.CaptureImageDao
import com.lecturepal.app.data.local.dao.LectureSessionDao
import com.lecturepal.app.data.local.dao.SubtitleDao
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
        com.lecturepal.app.data.local.entity.AiResultEntity::class
    ],
    version = 10,
    exportSchema = true
)
abstract class LectureDatabase : RoomDatabase() {

    abstract fun lectureSessionDao(): LectureSessionDao
    abstract fun captureImageDao(): CaptureImageDao
    abstract fun audioSliceDao(): AudioSliceDao
    abstract fun subtitleDao(): SubtitleDao
    abstract fun aiResultDao(): com.lecturepal.app.data.local.dao.AiResultDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 🔴 NOT NULL DEFAULT 是铁律：实体字段是非空类型，迁移加的列必须
                // 同为 NOT NULL（带 DEFAULT 兼容存量行），否则 Room onOpen 校验
                // 「期望非空 vs 实际可空」直接抛 IllegalStateException。
                // 本文件历史上系统性地写成了可空带默认值，2026-12-15 由真机迁移测试揪出。
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStatus TEXT NOT NULL DEFAULT 'PROCESSING_NONE'")
                db.execSQL("ALTER TABLE lectures ADD COLUMN lastError TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingProgress INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStage TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE lectures ADD COLUMN processingStageDetail TEXT NOT NULL DEFAULT ''")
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
                        processingStatus TEXT NOT NULL DEFAULT 'PROCESSING_NONE',
                        processingProgress INTEGER NOT NULL DEFAULT 0,
                        processingStage TEXT NOT NULL DEFAULT '',
                        processingStageDetail TEXT NOT NULL DEFAULT '',
                        lastError TEXT NOT NULL DEFAULT '',
                        errorCode INTEGER NOT NULL DEFAULT 0,
                        createTime INTEGER NOT NULL DEFAULT 0
                    )
                """.trimIndent())

                db.execSQL("""
                    CREATE TABLE IF NOT EXISTS capture_images (
                        captureId TEXT PRIMARY KEY NOT NULL,
                        lectureId TEXT NOT NULL,
                        imagePath TEXT NOT NULL,
                        audioTimestampUs INTEGER NOT NULL,
                        correctedImagePath TEXT,
                        orderIndex INTEGER NOT NULL DEFAULT 0,
                        createTime INTEGER NOT NULL DEFAULT 0,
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
                        isProcessed INTEGER NOT NULL DEFAULT 0,
                        createTime INTEGER NOT NULL DEFAULT 0,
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
                        confidence REAL NOT NULL DEFAULT -1,
                        orderIndex INTEGER NOT NULL DEFAULT 0,
                        createTime INTEGER NOT NULL DEFAULT 0,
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
                // v5→v6 同时给 capture_images 补上矫正状态列（原先漏迁移，
                // 会导致升级用户的表结构与 Room 期望不一致）
                db.execSQL("ALTER TABLE capture_images ADD COLUMN correctionStatus TEXT NOT NULL DEFAULT 'PENDING'")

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

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // capture_images 的矫正模式与相对时间戳（原先漏迁移）
                db.execSQL("ALTER TABLE capture_images ADD COLUMN correctionMode TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE capture_images ADD COLUMN sessionRelativeMs INTEGER NOT NULL DEFAULT 0")

                // 添加细粒度状态字段
                // 🔴 全部 NOT NULL DEFAULT：此前写成可空带默认值，Room 校验
                // 「期望非空 vs 实际可空」必炸（2026-12-15 真机迁移测试揪出）
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN recordingState TEXT NOT NULL DEFAULT 'RECORDING_IDLE'")
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN pptState TEXT NOT NULL DEFAULT 'IDLE'")
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN transcriptionState TEXT NOT NULL DEFAULT 'IDLE'")
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN aiState TEXT NOT NULL DEFAULT 'IDLE'")
                // 添加字幕文件路径字段（实体为可空类型，这两列保持可空、无默认值）
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN subtitleSrtPath TEXT")
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN subtitleVttPath TEXT")
                db.execSQL("ALTER TABLE lecture_sessions ADD COLUMN subtitleCueCount INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE capture_images ADD COLUMN galleryUri TEXT")
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // 🔴 speakerLabel 是 v8 周期内漏升版本号的实体字段（实体注释标着
                // "v9 新增"但 @Database 一直没升 9），导致两种 v8 库并存：
                //   - 新装/重建的 v8 库：subtitles 已含 speakerLabel
                //   - 从 ≤v7 升级来的 v8 库：subtitles 没有 speakerLabel
                // 后者 onOpen 校验必崩。升 9 + 本迁移补齐；先查列存在性再加，
                // 避免「已有列的 v8 库」跑 ALTER 报 duplicate column。
                val hasColumn = db.query("PRAGMA table_info(subtitles)").use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(1) == "speakerLabel") {
                            found = true
                            break
                        }
                    }
                    found
                }
                if (!hasColumn) {
                    db.execSQL("ALTER TABLE subtitles ADD COLUMN speakerLabel TEXT NOT NULL DEFAULT ''")
                }
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // v10 删除 app_config 表：它是从 HarmonyOS 迁移时代留下的死代码
                // （`autoSaveAlbum` 等字段全仓零读取，key 早已搬到 EncryptedPrefsManager）。
                // 删实体必然改变 Room identityHash —— 不配这条迁移，所有老库升级后
                // 都会在 onOpen 完整性校验时抛 IllegalStateException（等于打不开）。
                db.execSQL("DROP TABLE IF EXISTS app_config")
            }
        }

        // 迁移链必须与 Room 生成的 schema 逐列等价，否则 Room 在 onOpen 做完整性校验时会抛
        // IllegalStateException。规则（2026-12-15 真机迁移测试固化）：
        //   1. 可空性必须与实体一致：实体非空 → SQL 必须 NOT NULL DEFAULT（ALTER ADD COLUMN
        //      的 NOT NULL 必须带默认值，SQLite 限制；默认值同时兼容存量行）。
        //   2. defaultValue 必须三方一致：迁移 SQL 的 DEFAULT 字面量 = 实体
        //      @ColumnInfo(defaultValue) = schema JSON。MigrationTestHelper 对
        //      defaultValue 严格比对；Kotlin 构造默认值不进 schema，不算数。
        //   3. 升 version + 对照 app/schemas/ 新增的版本 JSON 人工核对 +
        //      跑 androidTest 的 LectureDatabaseMigrationTest。
        val ALL_MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10)
    }
}
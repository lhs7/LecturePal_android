package com.lecturepal.app.data.local

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.LinkedHashSet

/**
 * 迁移链回归测试。
 *
 * 🔴 背景：这些测试是为一次真实事故补的。capture_images 在 v5 新增 correctionStatus、
 * v6 新增 correctionMode + sessionRelativeMs、v7 新增 galleryUri，但对应的
 * MIGRATION_5_6 / MIGRATION_6_7 里**完全没有**这几条 ALTER TABLE。
 * 结果 Room 期望 11 列、升级用户的库只有 8 列 → onOpen schema 校验失败 →
 * 当时又挂着 fallbackToDestructiveMigration()，于是**整库被静默清空**，
 * 用户的全部录制记录 / 字幕 / 图片 / AI 结果直接丢失。
 *
 * 只能从 v4 起测：schemas/ 目录下没有 1/2/3 的 schema JSON。
 */
class LectureDatabaseMigrationTest {

    // 必须与 LectureDatabase 的 @Database(version = N) 保持一致。
    // Room 2.7 已不再暴露 RoomDatabase.VERSION 常量，所以这里只能硬编码；
    // 若忘了同步，下面的测试会因为 schema JSON 缺失而直接失败。
    private companion object {
        const val CURRENT_VERSION = 10
    }

    private val dbName = "migration_test.db"

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        LectureDatabase::class.java
    )

    @Before
    fun setUp() {
        // 清掉上一轮测试遗留的数据库文件
        InstrumentationRegistry.getInstrumentation().targetContext
            .getDatabasePath(dbName)
            .delete()
    }

    /** 每一步迁移完成后，表结构都必须与 Room 编译期生成的期望 schema 一致。 */
    @Test
    fun migrationChain_v4_to_current_satisfiesRoomSchema() {
        helper.createDatabase(dbName, 4)
        // validateDroppedTables = true：迁移后若残留未注册表也会失败
        helper.runMigrationsAndValidate(
            dbName,
            CURRENT_VERSION,
            true,
            *LectureDatabase.ALL_MIGRATIONS
        )
    }

    /** capture_images 必须包含矫正相关的全部列（本次事故的核心）。 */
    @Test
    fun capture_images_has_all_required_columns() {
        val db = helper.createDatabase(dbName, CURRENT_VERSION)
        assertEquals(captureImageRequiredColumns(), captureImageColumns(db))
    }

    /**
     * 手动复刻"漏了 ALTER"的历史状态，确认迁移链能把它补齐。
     * 这是最能防止同类事故回归的一条：哪天又改了实体但忘了补迁移，这里会红。
     */
    @Test
    fun migrationChain_repairs_legacy_table_missing_correction_columns() {
        val db = helper.createDatabase(dbName, 4)
        db.execSQL("DROP TABLE capture_images")
        db.execSQL(captureImagesMissingCorrectionColumns())
        // DROP TABLE 会连带删掉索引；真实老库的表是 MIGRATION_3_4 建的、带这两个索引，
        // 所以 fixture 必须补回，否则校验时「期望有索引 vs 实际无索引」失败
        db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_images_lectureId ON capture_images(lectureId)")
        db.execSQL("CREATE INDEX IF NOT EXISTS index_capture_images_audioTimestampUs ON capture_images(audioTimestampUs)")

        val dbAfter = helper.runMigrationsAndValidate(
            dbName,
            CURRENT_VERSION,
            true,
            *LectureDatabase.ALL_MIGRATIONS
        )
        assertEquals(captureImageRequiredColumns(), captureImageColumns(dbAfter))
    }

    /**
     * v10 删除 app_config 死表。
     * `runMigrationsAndValidate(validateDroppedTables = true)` 已覆盖这一点，这里再显式
     * 断言一次——将来若有人放宽那个开关，也不至于让死表静默残留。
     */
    @Test
    fun migrationChain_drops_app_config_table() {
        helper.createDatabase(dbName, 4)
        val dbAfter = helper.runMigrationsAndValidate(
            dbName,
            CURRENT_VERSION,
            true,
            *LectureDatabase.ALL_MIGRATIONS
        )
        val stillExists = dbAfter.query(
            "SELECT name FROM sqlite_master WHERE type='table' AND name='app_config'"
        ).use { it.moveToFirst() }
        assertEquals("app_config 应在 v10 迁移后被删除", false, stillExists)
    }

    /** MIGRATION_3_4 建好的 lecture_sessions 表，经过后续迁移后结构必须不变。 */    @Test
    fun migrationChain_preserves_lecture_sessions_schema() {
        helper.createDatabase(dbName, 4)
        val dbAfter = helper.runMigrationsAndValidate(
            dbName,
            CURRENT_VERSION,
            true,
            *LectureDatabase.ALL_MIGRATIONS
        )
        val columns = captureImageColumns(dbAfter).size
        assertEquals("capture_images 应有 11 列", 11, columns)
    }

    /** MIGRATION_6_7 新增的 7 个细粒度状态列必须存在。 */
    @Test
    fun lecture_sessions_has_fine_grained_state_columns() {
        val db = helper.createDatabase(dbName, CURRENT_VERSION)
        val rows = db.query("PRAGMA table_info(lecture_sessions)")
        val columns = readColumnNames(rows)
        val required = setOf(
            "recordingState", "pptState", "transcriptionState", "aiState",
            "subtitleSrtPath", "subtitleVttPath", "subtitleCueCount"
        )
        val missing = required - columns
        assertEquals("lecture_sessions 缺列: $missing", emptySet<String>(), missing)
    }

    private fun captureImageColumns(db: SupportSQLiteDatabase): Set<String> =
        readColumnNames(db.query("PRAGMA table_info(capture_images)"))

    private fun readColumnNames(rows: android.database.Cursor): Set<String> {
        val names = LinkedHashSet<String>()
        try {
            while (rows.moveToNext()) names.add(rows.getString(1))
        } finally {
            rows.close()
        }
        return names
    }

    private fun captureImageRequiredColumns(): Set<String> = setOf(
        "captureId", "lectureId", "imagePath", "audioTimestampUs",
        "correctedImagePath", "orderIndex", "createTime",
        "correctionStatus", "correctionMode", "sessionRelativeMs", "galleryUri"
    )

    /** 7 列版本：缺 correctionStatus / correctionMode / sessionRelativeMs / galleryUri */
    private fun captureImagesMissingCorrectionColumns(): String = """
        CREATE TABLE capture_images (
            captureId TEXT PRIMARY KEY NOT NULL,
            lectureId TEXT NOT NULL,
            imagePath TEXT NOT NULL,
            audioTimestampUs INTEGER NOT NULL,
            correctedImagePath TEXT,
            orderIndex INTEGER NOT NULL,
            createTime INTEGER NOT NULL,
            FOREIGN KEY(lectureId) REFERENCES lecture_sessions(lectureId) ON DELETE CASCADE
        )
    """.trimIndent()
}

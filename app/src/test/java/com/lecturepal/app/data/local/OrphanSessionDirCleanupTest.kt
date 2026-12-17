package com.lecturepal.app.data.local

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 孤儿会话目录清理的安全约束。
 *
 * 这个类干的是**删磁盘**的活：误删一个活会话（原片 + 成片几百 MB）不可逆，
 * 代价远高于少回收几 MB 垃圾。所以三条「不许删」的判断单独锁在这里：
 * DB 里还有行的、刚改动过的（录制中）、以及归
 * [LegacyCorrectedDirMigration] 管的旧共享 `corrected/`。
 */
class OrphanSessionDirCleanupTest {

    private val now = 1_766_000_000_000L
    private val cutoff = now - 60 * 60 * 1000L
    private val knownIds = setOf("lec-alive")

    private fun candidate(name: String, lastModified: Long, ids: Set<String> = knownIds) =
        OrphanSessionDirCleanup.isOrphanCandidate(name, lastModified, ids, cutoff)

    @Test
    fun `DB 里还有行的目录一律不删`() {
        assertFalse(candidate("lec-alive", lastModified = cutoff - 86_400_000L))
    }

    @Test
    fun `旧共享 corrected 目录归矫正图迁移管 不删`() {
        assertFalse(
            candidate(
                ScopedStorageDataSource.CORRECTED_DIR_NAME,
                lastModified = cutoff - 86_400_000L,
                ids = emptySet()
            )
        )
    }

    @Test
    fun `没有 DB 行且静默超过一小时的目录才删`() {
        assertTrue(candidate("lec-orphan", lastModified = cutoff - 1, ids = emptySet()))
        // 恰好卡在 cutoff 上也算静默够了
        assertTrue(candidate("lec-orphan", lastModified = cutoff, ids = emptySet()))
    }

    @Test
    fun `录制中的目录（刚有文件写入）不删`() {
        // 录制开始就先落 DB 行，但文件持续写入会让 lastModified 一直在变；
        // 这条守的是「DB 行还没写进去的那一瞬间」
        assertFalse(candidate("lec-orphan", lastModified = cutoff + 1, ids = emptySet()))
        assertFalse(candidate("lec-orphan", lastModified = now, ids = emptySet()))
    }
}

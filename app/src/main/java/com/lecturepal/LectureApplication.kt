package com.lecturepal

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.lecturepal.app.core.CrashHandler
import com.lecturepal.app.data.manager.ProcessingRecoveryPolicy
import com.lecturepal.app.domain.model.LectureSession
import com.lecturepal.app.domain.model.LectureSession.ProcessingStatus
import com.lecturepal.app.data.local.LegacyCorrectedDirMigration
import com.lecturepal.app.data.local.LegacySubtitleDirMigration
import com.lecturepal.app.data.local.LegacyTitleRename
import com.lecturepal.app.data.local.OrphanSessionDirCleanup
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.worker.LectureProcessingWorker
import dagger.hilt.android.HiltAndroidApp
import org.opencv.android.OpenCVLoader
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * 应用 Application 类
 * 使用 Hilt 依赖注入
 *
 * 实现 Configuration.Provider 以支持 @HiltWorker 注解的 Worker 实例化。
 * 注意：已禁用默认 WorkManagerInitializer（ContentProvider），
 * 改为在 onCreate() 中手动调用 WorkManager.initialize()，
 * 确保 HiltWorkerFactory 在 Hilt 注入完成后才被传给 WorkManager。
 */
@HiltAndroidApp
class LectureApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var lectureRepo: ILectureRepo

    @Inject
    lateinit var legacyCorrectedMigration: LegacyCorrectedDirMigration

    @Inject
    lateinit var legacySubtitleMigration: LegacySubtitleDirMigration

    @Inject
    lateinit var orphanSessionDirCleanup: OrphanSessionDirCleanup

    @Inject
    lateinit var legacyTitleRename: LegacyTitleRename

    @Inject
    lateinit var crashHandler: CrashHandler

    private val applicationScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    // WorkManager 2.12 起 Configuration.Provider 由方法改为属性
    // （getWorkManagerConfiguration() 已移除，override 旧签名会编译失败）。
    // 保持 getter 内实时 build：onCreate() 中调用时 Hilt 已注入 workerFactory。
    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        // CrashHandler 一直「写好了、DI 也提供了，但没人 register()」——
        // 等于这个 App 根本没有崩溃处理器：闪退后设备上没有任何 crash_*.log 可查
        // （这台 vivo 还只保留 E 级日志，事后基本无法定位）。
        crashHandler.register()
        // 手动初始化 WorkManager —— 必须在 super.onCreate() 之后，
        // 因为 Hilt 注入在 Hilt_LectureApplication.onCreate() 中完成
        WorkManager.initialize(this, workManagerConfiguration)
        initOpenCV()
        recoverInterruptedSessions()
    }

    /**
     * 启动时恢复被中断的后台处理。
     *
     * 只恢复 PENDING / IN_PROGRESS（真正被中断的）；FAILED 保持原样 ——
     * 否则每次冷启动都会给失败会话加一次新尝试，变成无限重试。
     *
     * 是否重新入队由 [ProcessingRecoveryPolicy] 决定：先查同名 unique work 的 WorkInfo，
     * 已经有任务在排队或在跑就交给它自己跑完。旧实现对每个会话无条件
     * `ExistingWorkPolicy.REPLACE`，冷启动时会取消一个正在跑的处理任务，
     * 取消后会话又停在 PROCESSING_IN_PROGRESS，下一次启动再取消一次。
     */
    private fun recoverInterruptedSessions() {
        applicationScope.launch {
            // 必须先搬矫正图再恢复 Worker：合成与播放页都直接读 DB 里的
            // correctedImagePath 绝对路径，若 DB 已指向新位置而文件还在旧目录，
            // 那一刻读到的就是死链。详见 LegacyCorrectedDirMigration 的注释。
            legacyCorrectedMigration.migrateIfNeeded()
            // 老字幕同样在共享目录 files/subtitles/ 里，播放器读的是 DB 里的绝对路径，
            // 搬完才谈得上「删课删字幕」。必须早于 Worker 恢复与播放。
            legacySubtitleMigration.migrateIfNeeded()
            // 没有 DB 行的会话目录是纯垃圾（#28 修复前的历史遗留），顺手回收。
            // 放在迁移之后：旧共享目录搬空后这里才好判断。
            orphanSessionDirCleanup.cleanUpIfNeeded()
            // 老讲座的占位标题「未命名讲座」改成带时间的默认标题：
            // 只动标题正好等于占位串的行，用户改过的一律不碰，幂等。
            legacyTitleRename.renameIfNeeded()
            // 状态自愈：Worker 里 AI 失败留下 PARTIAL_AI_FAILED，
            // 后来重新分析成功只改了 aiState —— 首页于是写「部分完成」、状态卡却写
            // 「AI 分析 已完成」。只修「AI 失败 + aiState SUCCESS」这一种组合，幂等。
            lectureRepo.healPartialAiStatus()
            // 让 WorkManager 先处理磁盘上已持久化的任务，再补漏
            delay(1000)
            val result = lectureRepo.getInterruptedSessions()
            if (!result.isSuccess || result.data == null) return@launch

            val interrupted = result.data.filter {
                it.processingStatus == ProcessingStatus.PENDING ||
                    it.processingStatus == ProcessingStatus.IN_PROGRESS
            }
            if (interrupted.isEmpty()) return@launch

            Log.d(TAG, "RECOVERY: 发现 ${interrupted.size} 个被中断的会话")
            val workManager = WorkManager.getInstance(this@LectureApplication)
            for (session in interrupted) {
                val workName = "lecture_processing_${session.lectureId}"
                // 用 Flow 而不是 ListenableFuture.get()：阻塞等待不可取消，
                // 应用退到后台时恢复协程被取消也要能立刻退出
                val states = try {
                    workManager.getWorkInfosForUniqueWorkFlow(workName).first().map { it.state }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // 查询失败不能当成「没有任务」：宁可这次不恢复，也不制造重复任务
                    Log.e(TAG, "RECOVERY_QUERY_FAILED lectureId=${session.lectureId}", e)
                    continue
                }
                val action = ProcessingRecoveryPolicy.decide(session.processingStatus, states)
                if (action == ProcessingRecoveryPolicy.Action.ENQUEUE) {
                    Log.d(TAG, "RECOVERY_ENQUEUE lectureId=${session.lectureId} " +
                        "status=${session.processingStatus} workStates=$states")
                    enqueueProcessing(workManager, session)
                } else {
                    Log.d(TAG, "RECOVERY_SKIP lectureId=${session.lectureId} " +
                        "action=$action status=${session.processingStatus} workStates=$states")
                }
            }
        }
    }

    private fun enqueueProcessing(workManager: WorkManager, session: LectureSession) {
        val inputData = workDataOf(
            LectureProcessingWorker.KEY_LECTURE_ID to session.lectureId,
            LectureProcessingWorker.KEY_VIDEO_URI to (session.videoPath ?: ""),
            LectureProcessingWorker.KEY_AUDIO_URI to session.audioPath
        )
        val request = OneTimeWorkRequest.Builder(LectureProcessingWorker::class.java)
            .setInputData(inputData)
            .addTag("lecture_processing_${session.lectureId}")
            .build()
        // KEEP 而不是 REPLACE：上面已经确认没有排队中的任务，KEEP 只防「查询与入队之间
        // 别的路径刚好入队」的竞态；REPLACE 会取消正在跑的任务，正是要修的问题
        workManager.enqueueUniqueWork(
            "lecture_processing_${session.lectureId}",
            ExistingWorkPolicy.KEEP,
            request
        )
    }

    private fun initOpenCV() {
        if (OpenCVLoader.initLocal()) {
            android.util.Log.d("LectureApplication", "OpenCV initialized successfully")
        } else {
            android.util.Log.e("LectureApplication", "OpenCV initialization failed")
        }
    }

    companion object {
        private const val TAG = "LectureApplication"
    }
}

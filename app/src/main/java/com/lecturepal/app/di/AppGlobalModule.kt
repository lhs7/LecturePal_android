package com.lecturepal.app.di

import android.content.Context
import androidx.room.Room
import com.lecturepal.app.core.CodecCompatUtil
import com.lecturepal.app.core.CrashHandler
import com.lecturepal.app.core.DefaultDispatcherProvider
import com.lecturepal.app.core.DispatcherProvider
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.MediaStoreManager
import com.lecturepal.app.data.local.AudioRecordDataSource
import com.lecturepal.app.data.local.AudioSliceDataSource
import com.lecturepal.app.data.local.AudioTrimmer
import com.lecturepal.app.data.local.CameraXDataSource
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.Media3ComposeDataSource
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.data.local.PptCorrectionProcessor
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SubtitleGenerator
import com.lecturepal.app.data.local.TimelineManager
import com.lecturepal.app.data.local.VoskSubtitleDataSource
import com.lecturepal.app.data.manager.LectureSessionManager
import com.lecturepal.app.data.repository.AudioRecordRepoImpl
import com.lecturepal.app.data.repository.AudioSliceRepoImpl
import com.lecturepal.app.data.repository.CameraCaptureRepoImpl
import com.lecturepal.app.data.repository.CaptureImageRepoImpl
import com.lecturepal.app.data.repository.LectureRepoImpl
import com.lecturepal.app.data.repository.SubtitleRepoImpl
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.IAudioSliceRepo
import com.lecturepal.app.domain.repository.ICameraCaptureRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppGlobalModule {

    @Provides
    @Singleton
    fun provideApplicationContext(@ApplicationContext context: Context): Context = context

    @Provides
    @Singleton
    fun provideLectureDatabase(@ApplicationContext context: Context): LectureDatabase {
        return Room.databaseBuilder(
            context.applicationContext,
            LectureDatabase::class.java,
            "lecture_pal_db"
        )
            .addMigrations(*LectureDatabase.ALL_MIGRATIONS)
            // 注意：不使用 fallbackToDestructiveMigration()。
            // 无条件兜底会让任何一次迁移遗漏都变成"整库清空"——用户的全部
            // 录制记录/字幕/图片/AI 结果会静默丢失。迁移链已覆盖 1→8，
            // 此处仅保留 downgrade 兜底（版本回退场景），其余情况让 Room
            // 显式抛错，好过悄悄清库。
            .fallbackToDestructiveMigrationOnDowngrade()
            .build()
    }

    @Provides
    @Singleton
    fun provideDispatcherProvider(): DispatcherProvider {
        return DefaultDispatcherProvider()
    }

    @Provides
    @Singleton
    fun provideScopedStorageDataSource(@ApplicationContext context: Context): ScopedStorageDataSource {
        return ScopedStorageDataSource(context)
    }

    @Provides
    @Singleton
    fun provideAudioRecordDataSource(
        @ApplicationContext context: Context,
        scopedStorageDataSource: ScopedStorageDataSource
    ): AudioRecordDataSource {
        return AudioRecordDataSource(context, scopedStorageDataSource)
    }

    @Provides
    @Singleton
    fun provideCameraXDataSource(
        @ApplicationContext context: Context,
        scopedStorageDataSource: ScopedStorageDataSource
    ): CameraXDataSource {
        return CameraXDataSource(context, scopedStorageDataSource)
    }

    @Provides
    @Singleton
    fun provideMedia3ComposeDataSource(
        @ApplicationContext context: Context,
        scopedStorageDataSource: ScopedStorageDataSource
    ): Media3ComposeDataSource {
        return Media3ComposeDataSource(context, scopedStorageDataSource)
    }

    @Provides
    @Singleton
    fun provideAudioSliceDataSource(
        @ApplicationContext context: Context,
        scopedStorageDataSource: ScopedStorageDataSource
    ): AudioSliceDataSource {
        return AudioSliceDataSource(context, scopedStorageDataSource)
    }

    @Provides
    @Singleton
    fun provideVoskSubtitleDataSource(
        @ApplicationContext context: Context,
        scopedStorageDataSource: ScopedStorageDataSource
    ): VoskSubtitleDataSource {
        return VoskSubtitleDataSource(context, scopedStorageDataSource)
    }

    @Provides
    @Singleton
    fun provideCodecCompatUtil(): CodecCompatUtil {
        return CodecCompatUtil()
    }

    @Provides
    @Singleton
    fun provideCrashHandler(@ApplicationContext context: Context): CrashHandler {
        return CrashHandler(context)
    }

    @Provides
    @Singleton
    fun provideMediaStoreManager(@ApplicationContext context: Context): MediaStoreManager {
        return MediaStoreManager(context)
    }

    @Provides
    @Singleton
    fun provideLectureRepo(
        database: LectureDatabase,
        dispatcherProvider: DispatcherProvider,
        @ApplicationContext context: Context
    ): ILectureRepo {
        return LectureRepoImpl(database, dispatcherProvider, context)
    }

    @Provides
    @Singleton
    fun provideCaptureImageRepo(database: LectureDatabase): ICaptureImageRepo {
        return CaptureImageRepoImpl(database)
    }

    @Provides
    @Singleton
    fun provideSubtitleRepo(database: LectureDatabase): ISubtitleRepo {
        return SubtitleRepoImpl(database)
    }

    @Provides
    @Singleton
    fun provideAudioRecordRepo(audioRecordDataSource: AudioRecordDataSource): IAudioRecordRepo {
        return AudioRecordRepoImpl(audioRecordDataSource)
    }

    @Provides
    @Singleton
    fun provideCameraCaptureRepo(cameraXDataSource: CameraXDataSource): ICameraCaptureRepo {
        return CameraCaptureRepoImpl(cameraXDataSource)
    }

    @Provides
    @Singleton
    fun provideAudioSliceRepo(
        audioSliceDataSource: AudioSliceDataSource,
        database: LectureDatabase
    ): IAudioSliceRepo {
        return AudioSliceRepoImpl(audioSliceDataSource, database)
    }

    @Provides
    @Singleton
    fun provideAudioTrimmer(): AudioTrimmer {
        return AudioTrimmer()
    }

    @Provides
    @Singleton
    fun providePerspectiveCorrector(): PerspectiveCorrector {
        return PerspectiveCorrector()
    }

    @Provides
    @Singleton
    fun providePptCorrectionProcessor(
        perspectiveCorrector: PerspectiveCorrector
    ): PptCorrectionProcessor {
        return PptCorrectionProcessor(perspectiveCorrector)
    }

    @Provides
    @Singleton
    fun provideTimelineManager(
        lectureRepo: ILectureRepo
    ): TimelineManager {
        return TimelineManager(lectureRepo)
    }

    @Provides
    @Singleton
    fun provideLectureSessionManager(
        @ApplicationContext context: Context,
        cameraXDataSource: CameraXDataSource,
        audioRecordRepo: IAudioRecordRepo,
        captureImageRepo: ICaptureImageRepo,
        lectureRepo: ILectureRepo,
        timelineManager: TimelineManager
    ): LectureSessionManager {
        return LectureSessionManager(
            context, cameraXDataSource, audioRecordRepo,
            captureImageRepo, lectureRepo, timelineManager
        )
    }

    @Provides
    @Singleton
    fun provideSubtitleGenerator(@ApplicationContext context: Context): SubtitleGenerator {
        return SubtitleGenerator(context)
    }

    @Provides
    @Singleton
    fun provideAiResultDao(database: LectureDatabase): com.lecturepal.app.data.local.dao.AiResultDao {
        return database.aiResultDao()
    }

    @Provides
    @Singleton
    fun provideAiResultRepo(
        aiResultDao: com.lecturepal.app.data.local.dao.AiResultDao
    ): com.lecturepal.app.domain.repository.IAiResultRepo {
        return com.lecturepal.app.data.repository.AiResultRepoImpl(aiResultDao)
    }
}

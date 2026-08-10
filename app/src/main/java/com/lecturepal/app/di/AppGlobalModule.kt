package com.lecturepal.app.di

import android.content.Context
import androidx.room.Room
import com.lecturepal.app.core.CodecCompatUtil
import com.lecturepal.app.core.CrashHandler
import com.lecturepal.app.core.DefaultDispatcherProvider
import com.lecturepal.app.core.DispatcherProvider
import com.lecturepal.app.core.ImagePerspectiveUtil
import com.lecturepal.app.core.LogTrack
import com.lecturepal.app.core.MediaStoreManager
import com.lecturepal.app.core.PermissionManager
import com.lecturepal.app.data.local.AudioRecordDataSource
import com.lecturepal.app.data.local.AudioSliceDataSource
import com.lecturepal.app.data.local.AudioTrimmer
import com.lecturepal.app.data.local.CameraXDataSource
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.Media3ComposeDataSource
import com.lecturepal.app.data.local.PerspectiveCorrector
import com.lecturepal.app.data.local.ScopedStorageDataSource
import com.lecturepal.app.data.local.SubtitleGenerator
import com.lecturepal.app.data.local.VideoComposer
import com.lecturepal.app.data.local.VoskSubtitleDataSource
import com.lecturepal.app.data.manager.LectureProcessManager
import com.lecturepal.app.data.repository.AudioRecordRepoImpl
import com.lecturepal.app.data.repository.AudioSliceRepoImpl
import com.lecturepal.app.data.repository.CameraCaptureRepoImpl
import com.lecturepal.app.data.repository.CaptureImageRepoImpl
import com.lecturepal.app.data.repository.LectureRepoImpl
import com.lecturepal.app.data.repository.LectureRepository
import com.lecturepal.app.data.repository.SubtitleRepoImpl
import com.lecturepal.app.data.repository.VideoComposeRepoImpl
import com.lecturepal.app.domain.repository.IAudioRecordRepo
import com.lecturepal.app.domain.repository.IAudioSliceRepo
import com.lecturepal.app.domain.repository.ICameraCaptureRepo
import com.lecturepal.app.domain.repository.ICaptureImageRepo
import com.lecturepal.app.domain.repository.ILectureRepo
import com.lecturepal.app.domain.repository.ISubtitleRepo
import com.lecturepal.app.domain.repository.IVideoComposeRepo
import com.lecturepal.app.domain.usecase.AudioSliceUseCase
import com.lecturepal.app.domain.usecase.AudioTrimUseCase
import com.lecturepal.app.domain.usecase.CapturePptUseCase
import com.lecturepal.app.domain.usecase.LectureManageUseCase
import com.lecturepal.app.domain.usecase.LectureRecordUseCase
import com.lecturepal.app.domain.usecase.LocalAiSummaryUseCase
import com.lecturepal.app.domain.usecase.PerspectiveCorrectUseCase
import com.lecturepal.app.domain.usecase.SubtitleGenerateUseCase
import com.lecturepal.app.domain.usecase.VideoComposeUseCase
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
            .fallbackToDestructiveMigration()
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
        scopedStorageDataSource: ScopedStorageDataSource,
        perspectiveCorrector: PerspectiveCorrector
    ): CameraXDataSource {
        return CameraXDataSource(context, scopedStorageDataSource, perspectiveCorrector)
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
    fun providePermissionManager(@ApplicationContext context: Context): PermissionManager {
        return PermissionManager(context)
    }

    @Provides
    @Singleton
    fun provideImagePerspectiveUtil(): ImagePerspectiveUtil {
        return ImagePerspectiveUtil()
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
    fun provideVideoComposeRepo(media3ComposeDataSource: Media3ComposeDataSource): IVideoComposeRepo {
        return VideoComposeRepoImpl(media3ComposeDataSource)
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
    fun provideSubtitleGenerator(@ApplicationContext context: Context): SubtitleGenerator {
        return SubtitleGenerator(context)
    }

    @Provides
    @Singleton
    fun provideVideoComposer(): VideoComposer {
        return VideoComposer()
    }

    @Provides
    @Singleton
    fun provideLectureRepository(
        audioTrimmer: AudioTrimmer,
        perspectiveCorrector: PerspectiveCorrector,
        subtitleGenerator: SubtitleGenerator,
        videoComposer: VideoComposer
    ): LectureRepository {
        return LectureRepository(audioTrimmer, perspectiveCorrector, subtitleGenerator, videoComposer)
    }

    @Provides
    @Singleton
    fun provideAudioTrimUseCase(repository: LectureRepository): AudioTrimUseCase {
        return AudioTrimUseCase(repository)
    }

    @Provides
    @Singleton
    fun providePerspectiveCorrectUseCase(repository: LectureRepository): PerspectiveCorrectUseCase {
        return PerspectiveCorrectUseCase(repository)
    }

    @Provides
    @Singleton
    fun provideSubtitleGenerateUseCase(repository: LectureRepository): SubtitleGenerateUseCase {
        return SubtitleGenerateUseCase(repository)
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

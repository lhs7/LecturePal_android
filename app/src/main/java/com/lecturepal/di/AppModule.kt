package com.lecturepal.di

import com.lecturepal.service.ImageCorrectionService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * 应用依赖注入模块
 */
@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideImageCorrectionService(): ImageCorrectionService {
        return ImageCorrectionService()
    }
}
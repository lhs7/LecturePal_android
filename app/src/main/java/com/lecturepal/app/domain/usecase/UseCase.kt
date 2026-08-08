package com.lecturepal.app.domain.usecase

import com.lecturepal.app.core.Result
import kotlinx.coroutines.flow.Flow

interface UseCase<in Params, T> {
    suspend operator fun invoke(params: Params): Result<T>
}

interface FlowUseCase<in Params, out T> {
    operator fun invoke(params: Params): Flow<T>
}

interface NoParamsUseCase<T> {
    suspend operator fun invoke(): Result<T>
}
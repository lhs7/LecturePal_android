package com.lecturepal.app.core

data class Result<T>(
    val isSuccess: Boolean,
    val errorCode: Int,
    val message: String,
    val data: T?
) {
    companion object {
        fun <T> success(data: T? = null, message: String = "操作成功"): Result<T> {
            return Result(
                isSuccess = true,
                errorCode = 0,
                message = message,
                data = data
            )
        }

        fun <T> failure(errorCode: Int, message: String, data: T? = null): Result<T> {
            return Result(
                isSuccess = false,
                errorCode = errorCode,
                message = message,
                data = data
            )
        }

        fun <T> failure(errorCode: ComposeErrorCode, data: T? = null): Result<T> {
            return Result(
                isSuccess = false,
                errorCode = errorCode.code,
                message = errorCode.userMessage,
                data = data
            )
        }
    }
}
package com.lecturepal.model

/**
 * 讲座处理状态枚举
 */
enum class LectureStatus {
    /** 录制中 */
    RECORDING,
    /** 已录制待处理 */
    PENDING,
    /** 处理中 */
    PROCESSING,
    /** 处理完成 */
    COMPLETED,
    /** 处理失败 */
    FAILED
}
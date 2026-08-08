package com.lecturepal.app.core

enum class ComposeErrorCode(
    val code: Int,
    val userMessage: String,
    val internalMessage: String
) {
    SUCCESS(0, "合成成功", "合成成功"),

    ERR_AUDIO_FILE_INVALID(1001, "音频文件损坏，无法生成视频", "音频文件不存在或已损坏"),
    ERR_AUDIO_TRACK_NOT_FOUND(2003, "音轨解析失败，请重试", "MediaExtractor未找到音轨"),
    ERR_AUDIO_DURATION_ZERO(1001, "音频文件损坏，无法生成视频", "音频文件时长为0"),
    ERR_ALL_IMAGES_INVALID(1002, "无可用素材，已生成纯音频视频", "所有PPT图片无法解码或不存在"),
    ERR_STORAGE_INSUFFICIENT(1003, "存储空间不足，请清理后重试", "设备剩余空间不足，无法合成视频"),
    ERR_OUTPUT_DIR_CREATE_FAILED(3001, "文件保存失败，请重试", "合成视频输出目录创建失败"),

    ERR_ENCODER_INIT_FAILED(2001, "视频编码器启动失败，请重试", "MediaCodec编码器配置或启动失败"),
    ERR_ENCODER_NO_HARDWARE_SUPPORT(2001, "视频编码器启动失败，请重试", "设备不支持指定编码参数，已降级软件编码"),
    ERR_ENCODER_COLOR_FORMAT(2004, "画面格式不兼容，已自动降级重试", "编码器颜色格式配置失败"),
    ERR_ENCODER_TIMEOUT(2002, "视频生成超时，请缩短时长重试", "编码器长时间无输出"),
    ERR_ENCODER_EOS_TIMEOUT(2002, "视频生成超时，请缩短时长重试", "等待编码器结束信号超时"),
    ERR_MUXER_INIT_FAILED(3001, "文件保存失败，请重试", "MediaMuxer创建或启动失败"),
    ERR_MUXER_WRITE_FAILED(3001, "文件保存失败，请重试", "MediaMuxer写入数据失败"),
    ERR_TIME_STAMP_BACKWARD(2002, "视频生成超时，请缩短时长重试", "音视频时间戳回退"),

    ERR_FILE_WRITE_FAILED(3001, "文件保存失败，请重试", "视频文件写入磁盘失败"),
    ERR_ALBUM_SYNC_FAILED(3002, "已保存至应用内，同步到系统相册失败", "视频已保存至应用目录，但未能同步到系统相册"),
    ERR_FILE_VALIDATION_FAILED(3003, "生成的视频文件损坏，请重试", "合成的视频文件无效"),

    ERR_USER_CANCELLED(9001, "已取消生成", "用户取消了视频合成"),
    ERR_SYSTEM_KILLED(9002, "系统资源不足，生成中断，请重试", "系统资源紧张，合成被中断"),
    ERR_UNKNOWN(9999, "合成失败", "视频合成过程中发生未知错误");

    companion object {
        fun fromCode(code: Int): ComposeErrorCode {
            return values().find { it.code == code } ?: ERR_UNKNOWN
        }
    }
}
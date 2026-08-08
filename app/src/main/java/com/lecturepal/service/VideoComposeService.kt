package com.lecturepal.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.view.Surface
import com.lecturepal.model.CompositionResult
import com.lecturepal.model.SlideRecord
import com.lecturepal.model.SubtitleRecord
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 视频合成服务
 *
 * 将 PPT 图片、音频、字幕合成为讲座回放视频（MP4）。
 *
 * 处理流程：
 * 1. 解码音频 → PCM 临时文件
 * 2. 按 30fps 逐帧渲染视频画面（PPT 图片 + 字幕叠加）
 * 3. H.264 编码视频帧 + AAC 编码音频
 * 4. MediaMuxer 混合输出 MP4
 *
 * 时间轴同步：
 * - SlideRecord.audioTimestamp 决定何时切换 PPT
 * - SubtitleRecord.startTime/endTime 决定何时显示字幕
 * - 所有时间戳基于音频时间轴（毫秒）
 */
@Singleton
class VideoComposeService @Inject constructor(
    @ApplicationContext private val context: Context
) {

    companion object {
        private const val TAG = "LecturePal_VideoComp"

        // 视频参数
        private const val VIDEO_WIDTH = 1920
        private const val VIDEO_HEIGHT = 1080
        private const val FRAME_RATE = 30
        private const val BIT_RATE_VIDEO = 8_000_000   // 8 Mbps
        private const val I_FRAME_INTERVAL = 2          // 关键帧间隔（秒）

        // 音频参数
        private const val AUDIO_SAMPLE_RATE = 44100
        private const val AUDIO_CHANNELS = 1
        private const val BIT_RATE_AUDIO = 128_000

        // 字幕渲染
        private const val SUBTITLE_MARGIN_DP = 48
        private const val SUBTITLE_TEXT_SIZE = 36f
        private const val SUBTITLE_BG_ALPHA = 180
    }

    /**
     * 进度回调
     */
    fun interface ProgressCallback {
        fun onProgress(percent: Int, message: String)
    }

    // =========================================================================
    // 公开 API
    // =========================================================================

    /**
     * 合成讲座回放视频
     *
     * @param audioPath 音频文件路径
     * @param slides PPT 幻灯片列表（需按 audioTimestamp 排序）
     * @param subtitles 字幕列表
     * @param lectureId 讲座 ID
     * @param outputDir 输出目录（默认 filesDir/lecture/{lectureId}/video）
     * @param progressCallback 进度回调
     * @return CompositionResult
     */
    suspend fun compose(
        audioPath: String,
        slides: List<SlideRecord>,
        subtitles: List<SubtitleRecord>,
        lectureId: String,
        outputDir: String? = null,
        progressCallback: ProgressCallback? = null
    ): CompositionResult = withContext(Dispatchers.Default) {
        val startTime = System.currentTimeMillis()

        val outputPath = if (outputDir != null) {
            File(outputDir, "$lectureId/video").also { it.mkdirs() }
        } else {
            File(context.filesDir, "lecture/$lectureId/video").also { it.mkdirs() }
        }
        val videoFile = File(outputPath, "replay_${System.currentTimeMillis()}.mp4")

        // 排序输入数据
        val sortedSlides = slides.sortedBy { it.audioTimestamp }
        val sortedSubtitles = subtitles.sortedBy { it.startTime }

        if (sortedSlides.isEmpty()) {
            return@withContext CompositionResult(
                videoPath = "", durationMs = 0, success = false,
                errorMessage = "No slides provided"
            )
        }

        var muxer: MediaMuxer? = null
        var videoEncoder: MediaCodec? = null
        var audioDecoder: MediaCodec? = null
        var audioEncoder: MediaCodec? = null
        var extractor: MediaExtractor? = null
        var pcmFile: File? = null
        var inputSurface: Surface? = null

        try {
            progressCallback?.onProgress(0, "准备解码音频...")

            // =================================================================
            // 第1步：解码音频到 PCM 临时文件
            // =================================================================
            pcmFile = decodeAudioToPcm(audioPath)
            val audioDurationMs = getAudioDuration(audioPath)
            val totalFrames = ((audioDurationMs * FRAME_RATE) / 1000).toInt() + 1

            progressCallback?.onProgress(5, "音频解码完成，时长 ${audioDurationMs}ms")

            // =================================================================
            // 第2步：设置视频编码器
            // =================================================================
            val videoFormat = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC, VIDEO_WIDTH, VIDEO_HEIGHT
            ).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE_VIDEO)
                setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, I_FRAME_INTERVAL)
                setInteger(MediaFormat.KEY_CAPTURE_RATE, FRAME_RATE)
                setInteger(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1000)
            }

            videoEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            videoEncoder.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            inputSurface = videoEncoder.createInputSurface()
            videoEncoder.start()

            // =================================================================
            // 第3步：设置音频编码器
            // =================================================================
            val audioFormat = MediaFormat.createAudioFormat(
                MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_SAMPLE_RATE, AUDIO_CHANNELS
            ).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE_AUDIO)
                setInteger(MediaFormat.KEY_AAC_PROFILE,
                    MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 8192)
            }

            audioEncoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            audioEncoder.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audioEncoder.start()

            // =================================================================
            // 第4步：设置 Muxer
            // =================================================================
            muxer = MediaMuxer(
                videoFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )

            // =================================================================
            // 第5步：渲染视频帧 + 编码音频
            // =================================================================
            progressCallback?.onProgress(10, "开始合成视频...")

            val videoTrackIndex = muxer.addTrack(videoEncoder.outputFormat)
            val audioTrackIndex = muxer.addTrack(audioEncoder.outputFormat)
            muxer.start()

            // 预加载所有幻灯片图片
            val slideBitmaps = preloadSlideBitmaps(sortedSlides)
            progressCallback?.onProgress(15, "图片加载完成")

            // 渲染帧 + 编码音频
            muxVideoAndAudio(
                videoEncoder = videoEncoder,
                audioEncoder = audioEncoder,
                muxer = muxer,
                videoTrackIndex = videoTrackIndex,
                audioTrackIndex = audioTrackIndex,
                inputSurface = inputSurface!!,
                pcmFile = pcmFile,
                slideBitmaps = slideBitmaps,
                slides = sortedSlides,
                subtitles = sortedSubtitles,
                totalFrames = totalFrames,
                audioDurationMs = audioDurationMs,
                progressCallback = progressCallback
            )

            val elapsed = System.currentTimeMillis() - startTime
            android.util.Log.d(TAG, "Video composition complete: ${videoFile.absolutePath} in ${elapsed}ms")

            progressCallback?.onProgress(100, "合成完成")

            CompositionResult(
                videoPath = videoFile.absolutePath,
                durationMs = audioDurationMs,
                success = true
            )

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Video composition failed: ${e.message}", e)
            CompositionResult(
                videoPath = "", durationMs = 0, success = false,
                errorMessage = e.message
            )
        } finally {
            // 释放资源
            try { videoEncoder?.stop() } catch (_: Exception) {}
            try { videoEncoder?.release() } catch (_: Exception) {}
            try { audioEncoder?.stop() } catch (_: Exception) {}
            try { audioEncoder?.release() } catch (_: Exception) {}
            try { muxer?.stop() } catch (_: Exception) {}
            try { muxer?.release() } catch (_: Exception) {}
            try { extractor?.release() } catch (_: Exception) {}
            try { pcmFile?.delete() } catch (_: Exception) {}
            inputSurface?.release()
        }
    }

    // =========================================================================
    // 帧渲染 + 音频编码 主循环
    // =========================================================================

    private fun muxVideoAndAudio(
        videoEncoder: MediaCodec,
        audioEncoder: MediaCodec,
        muxer: MediaMuxer,
        videoTrackIndex: Int,
        audioTrackIndex: Int,
        inputSurface: Surface,
        pcmFile: File,
        slideBitmaps: List<Bitmap?>,
        slides: List<SlideRecord>,
        subtitles: List<SubtitleRecord>,
        totalFrames: Int,
        audioDurationMs: Long,
        progressCallback: ProgressCallback?
    ) {
        val videoBufferInfo = MediaCodec.BufferInfo()
        val audioBufferInfo = MediaCodec.BufferInfo()
        val pcmData = pcmFile.readBytes()
        val pcmTotalSize = pcmData.size
        val bytesPerFrame = (AUDIO_SAMPLE_RATE * 2) / FRAME_RATE  // 16-bit mono
        var pcmOffset = 0
        var audioInputDone = false
        var lastReportedProgress = 0

        try {
            // 字幕渲染参数
            val subtitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = SUBTITLE_TEXT_SIZE * 3  // 1080p 缩放
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
            }
            val subtitleBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.argb(SUBTITLE_BG_ALPHA, 0, 0, 0)
            }
            val textBounds = Rect()

            // 主循环：逐帧渲染
            for (frameIndex in 0 until totalFrames) {
                val frameTimeUs = (frameIndex * 1000000L) / FRAME_RATE
                val frameTimeMs = frameTimeUs / 1000

                // --- 渲染视频帧 ---
                val canvas = inputSurface.lockHardwareCanvas()
                try {
                    drawFrame(
                        canvas = canvas,
                        frameTimeMs = frameTimeMs,
                        slideBitmaps = slideBitmaps,
                        slides = slides,
                        subtitles = subtitles,
                        subtitlePaint = subtitlePaint,
                        subtitleBgPaint = subtitleBgPaint,
                        textBounds = textBounds
                    )
                } finally {
                    // 解锁画布 → 自动发送帧到编码器
                    inputSurface.unlockCanvasAndPost(canvas)
                }

                // --- 编码音频 PCM → AAC ---
                val audioInputBufferIndex = audioEncoder.dequeueInputBuffer(10000)
                if (audioInputBufferIndex >= 0 && pcmOffset < pcmTotalSize) {
                    val inputBuffer = audioEncoder.getInputBuffer(audioInputBufferIndex)
                    if (inputBuffer != null) {
                        val bytesToWrite = minOf(bytesPerFrame, pcmTotalSize - pcmOffset)
                        inputBuffer.clear()
                        inputBuffer.put(pcmData, pcmOffset, bytesToWrite)
                        pcmOffset += bytesToWrite
                        audioEncoder.queueInputBuffer(
                            audioInputBufferIndex, 0, bytesToWrite,
                            frameTimeUs, 0
                        )
                    }
                } else if (pcmOffset >= pcmTotalSize && !audioInputDone) {
                    audioEncoder.signalEndOfInputStream()
                    audioInputDone = true
                }

                // 取出编码后的视频数据
                drainVideoEncoder(videoEncoder, muxer, videoTrackIndex, videoBufferInfo)

                // 取出编码后的音频数据
                drainAudioEncoder(audioEncoder, muxer, audioTrackIndex, audioBufferInfo)

                // 进度报告
                val progress = 10 + ((frameIndex * 90) / totalFrames)
                if (progress > lastReportedProgress) {
                    lastReportedProgress = progress
                    progressCallback?.onProgress(progress, "合成中 ${frameIndex + 1}/$totalFrames 帧")
                }
            }

            // 通知编码器结束
            videoEncoder.signalEndOfInputStream()
            audioEncoder.signalEndOfInputStream()

            // 取出剩余编码数据
            drainVideoEncoder(videoEncoder, muxer, videoTrackIndex, videoBufferInfo)
            drainAudioEncoder(audioEncoder, muxer, audioTrackIndex, audioBufferInfo)

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Mux loop error: ${e.message}", e)
            throw e
        }
    }

    // =========================================================================
    // 帧绘制
    // =========================================================================

    private fun drawFrame(
        canvas: Canvas,
        frameTimeMs: Long,
        slideBitmaps: List<Bitmap?>,
        slides: List<SlideRecord>,
        subtitles: List<SubtitleRecord>,
        subtitlePaint: Paint,
        subtitleBgPaint: Paint,
        textBounds: Rect
    ) {
        // 清空画布
        canvas.drawColor(Color.BLACK)

        // 1. 查找当前时间轴对应的幻灯片
        val activeSlideIndex = findActiveSlideIndex(slides, frameTimeMs)
        val slideBitmap = if (activeSlideIndex >= 0 && activeSlideIndex < slideBitmaps.size) {
            slideBitmaps[activeSlideIndex]
        } else null

        // 2. 绘制幻灯片背景
        if (slideBitmap != null) {
            val srcRect = Rect(0, 0, slideBitmap.width, slideBitmap.height)
            val dstRect = calculateFitRect(
                slideBitmap.width, slideBitmap.height,
                VIDEO_WIDTH, VIDEO_HEIGHT
            )
            canvas.drawBitmap(slideBitmap, srcRect, dstRect, null)
        } else {
            // 无幻灯片时显示纯色背景
            canvas.drawColor(Color.rgb(30, 30, 40))
        }

        // 3. 绘制字幕
        val activeSubtitle = findActiveSubtitle(subtitles, frameTimeMs)
        if (activeSubtitle != null) {
            val text = activeSubtitle.text
            subtitlePaint.getTextBounds(text, 0, text.length, textBounds)

            val textWidth = subtitlePaint.measureText(text)
            val textHeight = textBounds.height()
            val centerX = VIDEO_WIDTH / 2f
            val centerY = (VIDEO_HEIGHT - SUBTITLE_MARGIN_DP * 3).toFloat()

            // 背景矩形
            val bgLeft = centerX - textWidth / 2f - 40f
            val bgRight = centerX + textWidth / 2f + 40f
            val bgTop = centerY - textHeight - 20f
            val bgBottom = centerY + 20f

            canvas.drawRoundRect(bgLeft, bgTop, bgRight, bgBottom, 16f, 16f, subtitleBgPaint)

            // 文字
            canvas.drawText(text, centerX, centerY, subtitlePaint)
        }
    }

    /**
     * 查找当前时间对应的幻灯片索引
     */
    private fun findActiveSlideIndex(slides: List<SlideRecord>, timeMs: Long): Int {
        if (slides.isEmpty()) return -1
        var lastIndex = 0
        for (i in slides.indices) {
            if (slides[i].audioTimestamp <= timeMs) {
                lastIndex = i
            } else {
                break
            }
        }
        return lastIndex
    }

    /**
     * 查找当前时间对应的字幕
     */
    private fun findActiveSubtitle(subtitles: List<SubtitleRecord>, timeMs: Long): SubtitleRecord? {
        // 字幕数量少，线性查找即可
        for (sub in subtitles) {
            if (timeMs >= sub.startTime && timeMs <= sub.endTime) {
                return sub
            }
        }
        return null
    }

    /**
     * 计算图片居中填充的绘制区域
     */
    private fun calculateFitRect(imageWidth: Int, imageHeight: Int, canvasWidth: Int, canvasHeight: Int): Rect {
        val scaleX = canvasWidth.toFloat() / imageWidth
        val scaleY = canvasHeight.toFloat() / imageHeight
        val scale = minOf(scaleX, scaleY)

        val drawWidth = (imageWidth * scale).toInt()
        val drawHeight = (imageHeight * scale).toInt()
        val offsetX = (canvasWidth - drawWidth) / 2
        val offsetY = (canvasHeight - drawHeight) / 2

        return Rect(offsetX, offsetY, offsetX + drawWidth, offsetY + drawHeight)
    }

    // =========================================================================
    // 音频解码
    // =========================================================================

    /**
     * 将 AAC/M4A 音频解码为 PCM 16-bit mono 文件
     */
    private fun decodeAudioToPcm(audioPath: String): File {
        val pcmFile = File(context.cacheDir, "temp_pcm_${System.currentTimeMillis()}.raw")
        val extractor = MediaExtractor().apply { setDataSource(audioPath) }

        val audioTrackIndex = findAudioTrack(extractor)
        extractor.selectTrack(audioTrackIndex)

        val format = extractor.getTrackFormat(audioTrackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME) ?: "audio/mp4a-latm"

        val decoder = MediaCodec.createDecoderByType(mime)
        decoder.configure(format, null, null, 0)
        decoder.start()

        val outputStream = FileOutputStream(pcmFile)
        val bufferInfo = MediaCodec.BufferInfo()
        val inputBuffers = arrayOfNulls<ByteBuffer>(0)  // 不直接使用

        var sawInputEOS = false
        var sawOutputEOS = false

        try {
            while (!sawOutputEOS) {
                // 输入
                if (!sawInputEOS) {
                    val inputIndex = decoder.dequeueInputBuffer(10000)
                    if (inputIndex >= 0) {
                        val inputBuffer = decoder.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val bytesRead = extractor.readSampleData(inputBuffer, 0)
                            if (bytesRead < 0) {
                                decoder.queueInputBuffer(
                                    inputIndex, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                sawInputEOS = true
                            } else {
                                decoder.queueInputBuffer(
                                    inputIndex, 0, bytesRead,
                                    extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }

                // 输出
                val outputIndex = decoder.dequeueOutputBuffer(bufferInfo, 10000)
                when {
                    outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {}
                    outputIndex >= 0 -> {
                        if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                            sawOutputEOS = true
                        }

                        if (bufferInfo.size > 0) {
                            val outputBuffer = decoder.getOutputBuffer(outputIndex)
                            if (outputBuffer != null) {
                                outputBuffer.position(bufferInfo.offset)
                                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                                val pcmBytes = ByteArray(bufferInfo.size)
                                outputBuffer.get(pcmBytes)

                                // 立体声转单声道
                                val monoBytes = convertToMono(pcmBytes)
                                outputStream.write(monoBytes)
                            }
                        }

                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                    outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {}
                }
            }
        } finally {
            outputStream.close()
            decoder.stop()
            decoder.release()
            extractor.release()
        }

        return pcmFile
    }

    private fun findAudioTrack(extractor: MediaExtractor): Int {
        for (i in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith("audio/")) return i
        }
        error("No audio track found")
    }

    private fun convertToMono(stereoBytes: ByteArray): ByteArray {
        // 16-bit PCM, interleaved stereo: L R L R ...
        val monoBytes = ByteArray(stereoBytes.size / 2)
        var monoIdx = 0
        var stereoIdx = 0
        while (stereoIdx < stereoBytes.size - 1) {
            monoBytes[monoIdx++] = stereoBytes[stereoIdx++]
            monoBytes[monoIdx++] = stereoBytes[stereoIdx++]
            stereoIdx += 2  // 跳过右声道
        }
        return monoBytes
    }

    /**
     * 获取音频时长（毫秒）
     */
    private fun getAudioDuration(audioPath: String): Long {
        var extractor: MediaExtractor? = null
        try {
            extractor = MediaExtractor().apply { setDataSource(audioPath) }
            val trackIndex = findAudioTrack(extractor)
            val format = extractor.getTrackFormat(trackIndex)
            return format.getLong(MediaFormat.KEY_DURATION) / 1000
        } finally {
            extractor?.release()
        }
    }

    // =========================================================================
    // 图片预加载
    // =========================================================================

    private fun preloadSlideBitmaps(slides: List<SlideRecord>): List<Bitmap?> {
        return slides.map { slide ->
            try {
                val options = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.RGB_565
                    // 缩放到视频尺寸以内
                    inSampleSize = calculateInSampleSize(
                        slide.imagePath, VIDEO_WIDTH, VIDEO_HEIGHT
                    )
                }
                BitmapFactory.decodeFile(slide.imagePath, options)
            } catch (e: Exception) {
                android.util.Log.w(TAG, "Failed to load slide: ${slide.imagePath}")
                null
            }
        }
    }

    private fun calculateInSampleSize(imagePath: String, reqWidth: Int, reqHeight: Int): Int {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(imagePath, options)

        val height = options.outHeight
        val width = options.outWidth
        var inSampleSize = 1

        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    // =========================================================================
    // 编码器输出拉取
    // =========================================================================

    private fun drainVideoEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        trackIndex: Int,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        var outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
        while (outputIndex >= 0) {
            val outputBuffer = encoder.getOutputBuffer(outputIndex)
            if (outputBuffer != null && bufferInfo.size > 0) {
                outputBuffer.position(bufferInfo.offset)
                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                muxer.writeSampleData(trackIndex, outputBuffer, bufferInfo)
            }
            encoder.releaseOutputBuffer(outputIndex, false)
            outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
        }
    }

    private fun drainAudioEncoder(
        encoder: MediaCodec,
        muxer: MediaMuxer,
        trackIndex: Int,
        bufferInfo: MediaCodec.BufferInfo
    ) {
        var outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
        while (outputIndex >= 0) {
            val outputBuffer = encoder.getOutputBuffer(outputIndex)
            if (outputBuffer != null && bufferInfo.size > 0) {
                // 跳过 CODEC_CONFIG 数据（Muxer 自动处理）
                if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    encoder.releaseOutputBuffer(outputIndex, false)
                    outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
                    continue
                }
                outputBuffer.position(bufferInfo.offset)
                outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                muxer.writeSampleData(trackIndex, outputBuffer, bufferInfo)
            }
            encoder.releaseOutputBuffer(outputIndex, false)
            outputIndex = encoder.dequeueOutputBuffer(bufferInfo, 0)
        }
    }
}
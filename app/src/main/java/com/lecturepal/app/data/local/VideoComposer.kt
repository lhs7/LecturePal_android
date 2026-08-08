package com.lecturepal.app.data.local

import android.content.ContentValues
import android.content.Context
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import com.lecturepal.app.core.Result
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File

@RequiresApi(Build.VERSION_CODES.Q)
@UnstableApi
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class VideoComposer {

    private val TAG = "LecturePal_VideoComposer"

    suspend fun composeVideo(
        context: Context,
        videoUris: List<Uri>,
        imageUris: List<Uri>,
        imageDurationMs: Long = 3000,
        bgMusicUri: Uri?,
        outputFileName: String
    ): Result<Uri> {
        return withContext(Dispatchers.IO) {
            android.util.Log.d(TAG, "Starting video composition")

            val outputDir = File(context.filesDir, "composed_videos")
            if (!outputDir.exists()) {
                outputDir.mkdirs()
            }

            val videoFiles = mutableListOf<File>()

            for (imageUri in imageUris) {
                val imageVideoFile = File(outputDir, "temp_image_${videoFiles.size}.mp4")
                if (createImageVideo(context, imageUri, imageVideoFile, imageDurationMs)) {
                    videoFiles.add(imageVideoFile)
                }
            }

            for (videoUri in videoUris) {
                val videoFile = uriToFile(context, videoUri)
                if (videoFile != null && videoFile.exists()) {
                    videoFiles.add(videoFile)
                }
            }

            if (videoFiles.isEmpty()) {
                return@withContext Result.failure(400, "没有可合成的视频素材")
            }

            val outputFile = File(outputDir, "${outputFileName}_${System.currentTimeMillis()}.mp4")
            val outputPath = outputFile.absolutePath

            val sequences = mutableListOf<EditedMediaItemSequence>()

            val videoEditedItems = videoFiles.map { file ->
                val mediaItem = MediaItem.fromUri(Uri.fromFile(file))
                EditedMediaItem.Builder(mediaItem).build()
            }
            val videoSequence = EditedMediaItemSequence(ImmutableList.copyOf(videoEditedItems))
            sequences.add(videoSequence)

            if (bgMusicUri != null) {
                val audioItem = MediaItem.fromUri(bgMusicUri)
                val editedAudioItem = EditedMediaItem.Builder(audioItem).build()
                val audioSequence = EditedMediaItemSequence(ImmutableList.of(editedAudioItem))
                sequences.add(audioSequence)
            }

            val composition = Composition.Builder(ImmutableList.copyOf(sequences)).build()

            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .build()

                val listener = object : Transformer.Listener {
                    override fun onCompleted(p0: Composition, p1: ExportResult) {
                        android.util.Log.d(TAG, "Video composition completed: ${outputFile.absolutePath}")

                        videoFiles.filter { it.name.startsWith("temp_image") }.forEach { it.delete() }

                        val publicUri = saveToMediaStore(context, outputFile, outputFileName)
                        continuation.resume(Result.success(publicUri), null)
                    }

                    override fun onError(p0: Composition, p1: ExportResult, p2: ExportException) {
                        android.util.Log.e(TAG, "Video composition failed: ${p2.message}", p2)

                        videoFiles.filter { it.name.startsWith("temp_image") }.forEach { it.delete() }
                        outputFile.delete()

                        continuation.resume(Result.failure(500, p2.message ?: "视频合成失败"), null)
                    }
                }

                transformer.addListener(listener)
                transformer.start(composition, outputPath)

                continuation.invokeOnCancellation {
                    transformer.cancel()
                }
            }
        }
    }

    private fun createImageVideo(context: Context, imageUri: Uri, outputFile: File, durationMs: Long): Boolean {
        return try {
            val bitmap = uriToBitmap(context, imageUri) ?: return false

            val frameWidth = bitmap.width
            val frameHeight = bitmap.height

            val videoFormat = MediaFormat.createVideoFormat(MimeTypes.VIDEO_H264, frameWidth, frameHeight).apply {
                setInteger(MediaFormat.KEY_BIT_RATE, 1000000)
                setInteger(MediaFormat.KEY_FRAME_RATE, 1)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                setInteger(MediaFormat.KEY_COLOR_FORMAT, android.media.MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            }

            val codec = android.media.MediaCodec.createEncoderByType(MimeTypes.VIDEO_H264)
            codec.configure(videoFormat, null, null, android.media.MediaCodec.CONFIGURE_FLAG_ENCODE)
            val surface = codec.createInputSurface()
            codec.start()

            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val videoTrackIndex = muxer.addTrack(videoFormat)
            muxer.start()

            val bufferInfo = android.media.MediaCodec.BufferInfo()
            val frameCount = (durationMs / 1000).toInt().coerceAtLeast(1)

            for (i in 0 until frameCount) {
                surface.lockCanvas(null)?.let { canvas ->
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                    surface.unlockCanvasAndPost(canvas)
                }

                bufferInfo.presentationTimeUs = i * 1000000L

                var outputBufferId = codec.dequeueOutputBuffer(bufferInfo, 10000)
                while (outputBufferId >= 0) {
                    val outputBuffer = codec.getOutputBuffer(outputBufferId)
                    outputBuffer?.let {
                        muxer.writeSampleData(videoTrackIndex, it, bufferInfo)
                    }
                    codec.releaseOutputBuffer(outputBufferId, false)
                    outputBufferId = codec.dequeueOutputBuffer(bufferInfo, 10000)
                }
            }

            surface.release()

            codec.signalEndOfInputStream()
            var outputBufferId = codec.dequeueOutputBuffer(bufferInfo, 10000)
            while (outputBufferId >= 0) {
                val outputBuffer = codec.getOutputBuffer(outputBufferId)
                outputBuffer?.let {
                    muxer.writeSampleData(videoTrackIndex, it, bufferInfo)
                }
                codec.releaseOutputBuffer(outputBufferId, false)
                outputBufferId = codec.dequeueOutputBuffer(bufferInfo, 10000)
            }

            codec.stop()
            codec.release()
            muxer.stop()
            muxer.release()
            bitmap.recycle()

            android.util.Log.d(TAG, "Image video created: ${outputFile.absolutePath}")
            true

        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to create image video: ${e.message}", e)
            outputFile.delete()
            false
        }
    }

    private fun uriToBitmap(context: Context, uri: Uri): android.graphics.Bitmap? {
        return try {
            val options = android.graphics.BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                android.graphics.BitmapFactory.decodeStream(inputStream, null, options)
            }

            val maxDimension = 1920
            var inSampleSize = 1
            if (options.outWidth > maxDimension || options.outHeight > maxDimension) {
                val widthRatio = options.outWidth.toFloat() / maxDimension.toFloat()
                val heightRatio = options.outHeight.toFloat() / maxDimension.toFloat()
                inSampleSize = kotlin.math.ceil(kotlin.math.max(widthRatio, heightRatio)).toInt()
            }

            val decodeOptions = android.graphics.BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
            }

            context.contentResolver.openInputStream(uri)?.use { inputStream ->
                android.graphics.BitmapFactory.decodeStream(inputStream, null, decodeOptions)
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to decode bitmap: ${e.message}", e)
            null
        }
    }

    private fun uriToFile(context: Context, uri: Uri): File? {
        return try {
            val path = uri.path ?: return null
            File(path)
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to convert uri to file: ${e.message}", e)
            null
        }
    }

    private fun getVideoDurationUs(context: Context, uri: Uri): Long {
        return try {
            val extractor = android.media.MediaExtractor().apply {
                setDataSource(context, uri, null)
            }

            var durationUs = 0L
            for (i in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(i)
                val mime = format.getString(MediaFormat.KEY_MIME)
                if (mime?.startsWith("video/") == true) {
                    durationUs = format.getLong(MediaFormat.KEY_DURATION)
                    break
                }
            }
            extractor.release()
            durationUs
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to get video duration: ${e.message}", e)
            3000000L
        }
    }

    private fun saveToMediaStore(context: Context, file: File, displayName: String): Uri {
        return try {
            val contentValues = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "$displayName.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/LecturePal")
            }

            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, contentValues)

            if (uri != null) {
                resolver.openOutputStream(uri)?.use { outputStream ->
                    file.inputStream().use { inputStream ->
                        inputStream.copyTo(outputStream)
                    }
                }
                uri
            } else {
                Uri.fromFile(file)
            }
        } catch (e: Exception) {
            android.util.Log.e(TAG, "Failed to save to MediaStore: ${e.message}", e)
            Uri.fromFile(file)
        }
    }
}

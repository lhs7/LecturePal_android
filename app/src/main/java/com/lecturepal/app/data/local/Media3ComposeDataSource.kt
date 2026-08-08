package com.lecturepal.app.data.local

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.RequiresApi
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.google.common.collect.ImmutableList
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

@RequiresApi(29)
@UnstableApi
class Media3ComposeDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scopedStorageDataSource: ScopedStorageDataSource
) {

    private val TAG = "LecturePal_Video"

    private val _progressFlow = MutableStateFlow(0)
    private val _stageFlow = MutableStateFlow("")
    private val isComposing = AtomicBoolean(false)
    private val isCancelled = AtomicBoolean(false)
    private var transformer: Transformer? = null
    private var progressJob: Job? = null

    fun getComposeProgress(): StateFlow<Int> = _progressFlow.asStateFlow()
    fun getComposeStage(): StateFlow<String> = _stageFlow.asStateFlow()
    fun isComposing(): Boolean = isComposing.get()

    suspend fun cancelCompose() {
        isCancelled.set(true)
        withContext(Dispatchers.Main) {
            progressJob?.cancel()
            transformer?.cancel()
        }
    }

    suspend fun composeVideo(
        lectureId: String,
        mediaInputs: List<MediaInput>,
        backgroundMusicUri: Uri? = null
    ): String {
        android.util.Log.d(TAG, "=== composeVideo START (new API) ===")
        android.util.Log.d(TAG, "lectureId: $lectureId")
        android.util.Log.d(TAG, "mediaInputs count: ${mediaInputs.size}")
        android.util.Log.d(TAG, "backgroundMusicUri: $backgroundMusicUri")

        return withContext(Dispatchers.Default) {
            isComposing.set(true)
            isCancelled.set(false)
            _progressFlow.value = 0
            _stageFlow.value = "初始化合成"

            var outputPath = ""

            try {
                android.util.Log.d(TAG, "Step 1: Creating video file")
                outputPath = scopedStorageDataSource.createVideoFile(lectureId)
                android.util.Log.d(TAG, "Created output file: $outputPath")

                android.util.Log.d(TAG, "Step 2: Verifying input media")
                verifyInputMedia(mediaInputs, backgroundMusicUri)

                android.util.Log.d(TAG, "Step 3: Building composition")
                val composition = buildComposition(mediaInputs, backgroundMusicUri)
                android.util.Log.d(TAG, "Composition built successfully")

                android.util.Log.d(TAG, "Step 4: Starting transformation with timeout")
                withTimeout(300000L) {
                    composeWithTransformer(composition, outputPath)
                }

                android.util.Log.d(TAG, "Step 5: Verifying output video")
                if (!isCancelled.get() && verifyVideo(outputPath)) {
                    android.util.Log.d(TAG, "Video composition completed successfully")
                    _stageFlow.value = "完成"
                    _progressFlow.value = 100
                    outputPath
                } else {
                    android.util.Log.e(TAG, "Video verification failed or cancelled")
                    File(outputPath).delete()
                    throw Exception("Video verification failed or composition was cancelled")
                }
            } catch (e: CancellationException) {
                android.util.Log.d(TAG, "Composition cancelled: ${e.message}")
                if (outputPath.isNotEmpty()) {
                    File(outputPath).delete()
                }
                throw e
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Video composition failed at step: ${e.message}", e)
                if (outputPath.isNotEmpty()) {
                    File(outputPath).delete()
                }
                throw e
            } finally {
                android.util.Log.d(TAG, "=== composeVideo FINALLY ===")
                isComposing.set(false)
                withContext(Dispatchers.Main) {
                    progressJob?.cancel()
                    progressJob = null
                    transformer = null
                }
            }
        }
    }

    suspend fun composeVideo(
        lectureId: String,
        audioPath: String,
        imagePaths: List<String>,
        imageTimestamps: List<Long>,
        subtitleList: List<Pair<String, LongRange>>
    ): String {
        android.util.Log.d(TAG, "=== composeVideo START (legacy API) ===")
        android.util.Log.d(TAG, "lectureId: $lectureId")
        android.util.Log.d(TAG, "audioPath: $audioPath")
        android.util.Log.d(TAG, "imagePaths count: ${imagePaths.size}")

        return withContext(Dispatchers.Default) {
            isComposing.set(true)
            isCancelled.set(false)
            _progressFlow.value = 0
            _stageFlow.value = "初始化合成"

            var outputPath = ""

            try {
                android.util.Log.d(TAG, "Step 1: Creating video file")
                outputPath = scopedStorageDataSource.createVideoFile(lectureId)
                android.util.Log.d(TAG, "Created output file: $outputPath")

                android.util.Log.d(TAG, "Step 2: Verifying input files")
                verifyInputFiles(audioPath, imagePaths)

                android.util.Log.d(TAG, "Step 3: Building composition (legacy)")
                val composition = buildLegacyComposition(audioPath, imagePaths, imageTimestamps)
                android.util.Log.d(TAG, "Composition built successfully")

                android.util.Log.d(TAG, "Step 4: Starting transformation with timeout")
                withTimeout(300000L) {
                    composeWithTransformer(composition, outputPath)
                }

                android.util.Log.d(TAG, "Step 5: Verifying output video")
                if (!isCancelled.get() && verifyVideo(outputPath)) {
                    android.util.Log.d(TAG, "Video composition completed successfully")
                    _stageFlow.value = "完成"
                    _progressFlow.value = 100
                    outputPath
                } else {
                    android.util.Log.e(TAG, "Video verification failed or cancelled")
                    File(outputPath).delete()
                    throw Exception("Video verification failed or composition was cancelled")
                }
            } catch (e: CancellationException) {
                android.util.Log.d(TAG, "Composition cancelled: ${e.message}")
                if (outputPath.isNotEmpty()) {
                    File(outputPath).delete()
                }
                throw e
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Video composition failed at step: ${e.message}", e)
                if (outputPath.isNotEmpty()) {
                    File(outputPath).delete()
                }
                throw e
            } finally {
                android.util.Log.d(TAG, "=== composeVideo FINALLY ===")
                isComposing.set(false)
                withContext(Dispatchers.Main) {
                    progressJob?.cancel()
                    progressJob = null
                    transformer = null
                }
            }
        }
    }

    private fun verifyInputMedia(mediaInputs: List<MediaInput>, backgroundMusicUri: Uri?) {
        if (mediaInputs.isEmpty()) {
            throw Exception("No media inputs provided")
        }

        mediaInputs.forEachIndexed { index, input ->
            when (input) {
                is MediaInput.Image -> {
                    val file = File(input.uri.path ?: "")
                    if (!file.exists()) {
                        throw Exception("Image file not found at index $index: ${input.uri}")
                    }
                    android.util.Log.d(TAG, "Image $index: ${file.name}, duration: ${input.durationUs / 1000000.0}s")
                }
                is MediaInput.VideoClip -> {
                    val file = File(input.uri.path ?: "")
                    if (!file.exists()) {
                        throw Exception("Video file not found at index $index: ${input.uri}")
                    }
                    android.util.Log.d(TAG, "VideoClip $index: ${file.name}")
                }
            }
        }

        if (backgroundMusicUri != null) {
            val file = File(backgroundMusicUri.path ?: "")
            if (!file.exists()) {
                throw Exception("Background music file not found: $backgroundMusicUri")
            }
            android.util.Log.d(TAG, "Background music: ${file.name}")
        }
    }

    private fun verifyInputFiles(audioPath: String, imagePaths: List<String>) {
        val audioFile = File(audioPath)
        if (!audioFile.exists()) {
            throw Exception("Audio file not found: $audioPath")
        }
        if (audioFile.length() < 100) {
            throw Exception("Audio file too small: ${audioFile.length()} bytes")
        }
        android.util.Log.d(TAG, "Audio file verified: ${audioFile.length()} bytes")

        val validImages = imagePaths.filter { File(it).exists() }
        if (validImages.isEmpty()) {
            throw Exception("No valid images found")
        }
        android.util.Log.d(TAG, "Valid images: ${validImages.size}/${imagePaths.size}")

        validImages.forEachIndexed { index, path ->
            val file = File(path)
            android.util.Log.d(TAG, "Image $index: ${file.name}, ${file.length()} bytes")
        }
    }

    private fun buildComposition(mediaInputs: List<MediaInput>, backgroundMusicUri: Uri?): Composition {
        android.util.Log.d(TAG, "Building composition with ${mediaInputs.size} media items")

        val videoEditedItems = mutableListOf<EditedMediaItem>()

        for (i in mediaInputs.indices) {
            val input = mediaInputs[i]
            when (input) {
                is MediaInput.Image -> {
                    val imagePath = input.uri.path ?: input.uri.toString()
                    val imageMimeType = getImageMimeType(imagePath)
                    val imageItem = MediaItem.Builder()
                        .setUri(input.uri)
                        .setMimeType(imageMimeType)
                        .build()
                    val editedImageItem = EditedMediaItem.Builder(imageItem)
                        .setDurationUs(input.durationUs)
                        .build()
                    videoEditedItems.add(editedImageItem)
                    android.util.Log.d(TAG, "Added image: ${input.uri}, duration: ${input.durationUs / 1000000.0}s")
                }
                is MediaInput.VideoClip -> {
                    val videoItem = MediaItem.fromUri(input.uri)
                    val editedVideoItem = EditedMediaItem.Builder(videoItem).build()
                    videoEditedItems.add(editedVideoItem)
                    android.util.Log.d(TAG, "Added video clip: ${input.uri}")
                }
            }
        }

        if (videoEditedItems.isEmpty()) {
            throw Exception("No video items created from media inputs")
        }

        val videoSequence = EditedMediaItemSequence(ImmutableList.copyOf(videoEditedItems))
        val sequencesBuilder = ImmutableList.builder<EditedMediaItemSequence>()
        sequencesBuilder.add(videoSequence)

        if (backgroundMusicUri != null) {
            val audioItem = MediaItem.fromUri(backgroundMusicUri)
            val editedAudioItem = EditedMediaItem.Builder(audioItem).build()
            val audioSequence = EditedMediaItemSequence(ImmutableList.of(editedAudioItem))
            sequencesBuilder.add(audioSequence)
            android.util.Log.d(TAG, "Added background music sequence")
        }

        return Composition.Builder(sequencesBuilder.build()).build()
    }

    private fun buildLegacyComposition(
        audioPath: String,
        imagePaths: List<String>,
        imageTimestamps: List<Long>
    ): Composition {
        val sortedImages = imagePaths.zip(imageTimestamps)
            .filter { File(it.first).exists() }
            .sortedBy { it.second }

        if (sortedImages.isEmpty()) {
            throw Exception("No valid images found for composition")
        }

        android.util.Log.d(TAG, "Building composition with ${sortedImages.size} images")

        val audioItem = MediaItem.fromUri(Uri.fromFile(File(audioPath)))
        val audioEditedItem = EditedMediaItem.Builder(audioItem).build()
        val audioSequence = EditedMediaItemSequence(ImmutableList.of(audioEditedItem))

        val videoEditedItems = mutableListOf<EditedMediaItem>()
        var previousTimestampUs = 0L

        for (i in sortedImages.indices) {
            val (imagePath, timestampUs) = sortedImages[i]
            val nextTimestampUs = if (i < sortedImages.size - 1) {
                sortedImages[i + 1].second
            } else {
                timestampUs + 5000000L
            }

            val durationUs = nextTimestampUs - previousTimestampUs
            previousTimestampUs = timestampUs

            if (durationUs > 0) {
                val imageUri = Uri.fromFile(File(imagePath))
                val imageMimeType = getImageMimeType(imagePath)
                val imageItem = MediaItem.Builder()
                    .setUri(imageUri)
                    .setMimeType(imageMimeType)
                    .build()
                val editedImageItem = EditedMediaItem.Builder(imageItem)
                    .setDurationUs(durationUs)
                    .build()
                videoEditedItems.add(editedImageItem)
                android.util.Log.d(TAG, "Added image: $imagePath, duration: ${durationUs / 1000000.0}s")
            } else {
                android.util.Log.w(TAG, "Skipping image $imagePath, invalid duration: $durationUs")
            }
        }

        if (videoEditedItems.isEmpty()) {
            throw Exception("No video items created after filtering")
        }

        val videoSequence = EditedMediaItemSequence(ImmutableList.copyOf(videoEditedItems))

        return Composition.Builder(ImmutableList.of(audioSequence, videoSequence)).build()
    }

    private fun getImageMimeType(imagePath: String): String {
        val lowerPath = imagePath.lowercase()
        return when {
            lowerPath.endsWith(".png") -> MimeTypes.IMAGE_PNG
            lowerPath.endsWith(".jpg") || lowerPath.endsWith(".jpeg") -> MimeTypes.IMAGE_JPEG
            lowerPath.endsWith(".webp") -> MimeTypes.IMAGE_WEBP
            else -> MimeTypes.IMAGE_JPEG
        }
    }

    private suspend fun composeWithTransformer(
        composition: Composition,
        outputPath: String
    ) {
        return withContext(Dispatchers.Main) {
            kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
                android.util.Log.d(TAG, "Creating Transformer instance")
                transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .build()
                android.util.Log.d(TAG, "Transformer created successfully")

                startProgressPolling()

                val listener = object : Transformer.Listener {
                    override fun onCompleted(p0: Composition, p1: ExportResult) {
                        android.util.Log.d(TAG, "Transformation completed - ExportResult: $p1")
                        progressJob?.cancel()
                        _progressFlow.value = 100
                        continuation.resumeWith(kotlin.Result.success(Unit))
                    }

                    override fun onError(p0: Composition, p1: ExportResult, p2: ExportException) {
                        android.util.Log.e(TAG, "Transformation error - ExportResult: $p1, Exception: ${p2.message}", p2)
                        progressJob?.cancel()
                        continuation.resumeWith(kotlin.Result.failure(p2))
                    }
                }

                transformer?.addListener(listener)
                android.util.Log.d(TAG, "Starting transformation: $outputPath")
                transformer?.start(composition, outputPath)

                continuation.invokeOnCancellation {
                    android.util.Log.d(TAG, "Composition cancelled via coroutine")
                    progressJob?.cancel()
                    transformer?.cancel()
                }
            }
        }
    }

    private fun startProgressPolling() {
        progressJob = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
            val progressHolder = ProgressHolder()
            android.util.Log.d(TAG, "Progress polling started")
            try {
                while (!isCancelled.get()) {
                    try {
                        transformer?.getProgress(progressHolder)
                        val progress = (progressHolder.progress * 100).toInt()
                        _progressFlow.value = progress
                        android.util.Log.d(TAG, "Transformation progress: $progress%")
                    } catch (e: Exception) {
                        android.util.Log.e(TAG, "Error getting progress: ${e.message}")
                    }
                    delay(500)
                }
            } catch (e: CancellationException) {
                android.util.Log.d(TAG, "Progress polling cancelled")
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Progress polling error: ${e.message}", e)
            }
        }
    }

    private suspend fun verifyVideo(videoPath: String): Boolean {
        return withContext(Dispatchers.IO) {
            val file = File(videoPath)
            if (!file.exists() || file.length() < 1000) {
                android.util.Log.e(TAG, "Video file invalid: ${file.length()} bytes")
                return@withContext false
            }

            var extractor: MediaExtractor? = null
            try {
                extractor = MediaExtractor().apply {
                    setDataSource(videoPath)
                }

                val trackCount = extractor.trackCount
                var hasVideo = false
                var hasAudio = false

                for (i in 0 until trackCount) {
                    val format = extractor.getTrackFormat(i)
                    val mime = format.getString(MediaFormat.KEY_MIME)
                    if (mime?.startsWith("video/") == true) {
                        hasVideo = true
                    } else if (mime?.startsWith("audio/") == true) {
                        hasAudio = true
                    }
                }

                if (!hasVideo || !hasAudio) {
                    android.util.Log.e(TAG, "Video verification failed: hasVideo=$hasVideo, hasAudio=$hasAudio")
                    return@withContext false
                }

                android.util.Log.d(TAG, "Video file verified: ${file.length()} bytes, tracks: $trackCount")
                return@withContext true
            } catch (e: Exception) {
                android.util.Log.e(TAG, "Video verification failed: ${e.message}", e)
                return@withContext false
            } finally {
                extractor?.release()
            }
        }
    }

    suspend fun copyToPublicAlbum(videoPath: String, title: String): Boolean {
        return scopedStorageDataSource.copyVideoToPublicAlbum(videoPath, title)
    }
}

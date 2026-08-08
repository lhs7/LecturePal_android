package com.lecturepal.app.data.repository

import com.lecturepal.app.data.local.AudioSliceDataSource
import com.lecturepal.app.data.local.LectureDatabase
import com.lecturepal.app.data.local.entity.AudioSliceEntity
import com.lecturepal.app.domain.model.AudioSlice
import com.lecturepal.app.domain.repository.IAudioSliceRepo
import java.util.UUID
import javax.inject.Inject

class AudioSliceRepoImpl @Inject constructor(
    private val audioSliceDataSource: AudioSliceDataSource,
    private val database: LectureDatabase
) : IAudioSliceRepo {

    override suspend fun sliceAudio(inputAudioPath: String, lectureId: String, startTimeMs: Long, endTimeMs: Long): AudioSlice {
        val startTimeUs = startTimeMs * 1000L
        val endTimeUs = endTimeMs * 1000L
        
        val slicePath = audioSliceDataSource.sliceAudio(inputAudioPath, lectureId, startTimeUs, endTimeUs)
        
        val slice = AudioSlice(
            sliceId = UUID.randomUUID().toString(),
            lectureId = lectureId,
            slicePath = slicePath,
            startTimeUs = startTimeUs,
            endTimeUs = endTimeUs,
            durationUs = endTimeUs - startTimeUs,
            isProcessed = false,
            createTime = System.currentTimeMillis()
        )
        
        database.audioSliceDao().upsertSlice(slice.toEntity())
        return slice
    }

    override suspend fun sliceAudioIntoSegments(inputAudioPath: String, lectureId: String, segmentDurationMs: Long): List<AudioSlice> {
        val segmentPaths = audioSliceDataSource.sliceAudioIntoSegments(inputAudioPath, lectureId, segmentDurationMs)
        val slices = mutableListOf<AudioSlice>()
        var currentStartMs = 0L
        
        segmentPaths.forEachIndexed { index, path ->
            val startTimeUs = currentStartMs * 1000L
            val endTimeUs = (currentStartMs + segmentDurationMs) * 1000L
            
            val slice = AudioSlice(
                sliceId = UUID.randomUUID().toString(),
                lectureId = lectureId,
                slicePath = path,
                startTimeUs = startTimeUs,
                endTimeUs = endTimeUs,
                durationUs = endTimeUs - startTimeUs,
                isProcessed = false,
                createTime = System.currentTimeMillis()
            )
            
            slices.add(slice)
            currentStartMs += segmentDurationMs
        }
        
        database.audioSliceDao().upsertSlices(slices.map { it.toEntity() })
        return slices
    }

    override suspend fun getSlicesByLectureId(lectureId: String): List<AudioSlice> {
        return database.audioSliceDao().getSlicesByLectureId(lectureId).map { it.toDomain() }
    }

    override suspend fun getSliceById(id: String): AudioSlice? {
        return database.audioSliceDao().getSliceById(id)?.toDomain()
    }

    override suspend fun saveSlice(slice: AudioSlice) {
        database.audioSliceDao().upsertSlice(slice.toEntity())
    }

    override suspend fun deleteSlice(id: String) {
        database.audioSliceDao().deleteSliceById(id)
    }

    override suspend fun deleteSlicesByLectureId(lectureId: String) {
        database.audioSliceDao().deleteSlicesByLectureId(lectureId)
    }

    override suspend fun updateProcessedStatus(id: String, processed: Boolean) {
        database.audioSliceDao().updateProcessedStatus(id, processed)
    }

    override suspend fun countSlicesByLectureId(lectureId: String): Int {
        return database.audioSliceDao().countSlicesByLectureId(lectureId)
    }

    private fun AudioSliceEntity.toDomain(): AudioSlice {
        return AudioSlice(
            sliceId = sliceId,
            lectureId = lectureId,
            slicePath = slicePath,
            startTimeUs = startTimeUs,
            endTimeUs = endTimeUs,
            durationUs = durationUs,
            isProcessed = isProcessed,
            createTime = createTime
        )
    }

    private fun AudioSlice.toEntity(): AudioSliceEntity {
        return AudioSliceEntity(
            sliceId = sliceId,
            lectureId = lectureId,
            slicePath = slicePath,
            startTimeUs = startTimeUs,
            endTimeUs = endTimeUs,
            durationUs = durationUs,
            isProcessed = isProcessed,
            createTime = createTime
        )
    }
}
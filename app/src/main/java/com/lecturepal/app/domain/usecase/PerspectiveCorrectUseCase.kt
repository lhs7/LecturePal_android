package com.lecturepal.app.domain.usecase

import android.graphics.Bitmap
import com.lecturepal.app.data.repository.LectureRepository

class PerspectiveCorrectUseCase(private val repository: LectureRepository) {

    operator fun invoke(bitmap: Bitmap): Bitmap {
        return repository.correctPerspective(bitmap)
    }
}
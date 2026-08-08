package com.lecturepal.app.core

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaCodecInfo.VideoCapabilities
import android.os.Build
import androidx.annotation.RequiresApi

@RequiresApi(Build.VERSION_CODES.Q)
class CodecCompatUtil {

    data class CodecInfo(
        val name: String,
        val isHardware: Boolean,
        val supportedResolutions: List<Pair<Int, Int>>,
        val maxBitRate: Int,
        val colorFormats: List<Int>
    )

    fun getAvailableH264Encoders(): List<CodecInfo> {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)
        val results = mutableListOf<CodecInfo>()

        for (i in codecList.codecInfos.indices) {
            val info = codecList.codecInfos[i]
            if (!info.isEncoder) continue

            for (j in info.supportedTypes.indices) {
                val type = info.supportedTypes[j]
                if (type.equals("video/avc", ignoreCase = true)) {
                    val isHardware = !info.name.startsWith("OMX.google")
                    val capabilities = info.getCapabilitiesForType(type)

                    val supportedResolutions = mutableListOf<Pair<Int, Int>>()
                    val videoCapabilities = capabilities.videoCapabilities
                    videoCapabilities?.let {
                        val sizeList = getSupportedSizesCompat(it)
                        sizeList.forEach { size ->
                            supportedResolutions.add(Pair(size.first, size.second))
                        }
                    }

                    val maxBitRate = capabilities.videoCapabilities?.bitrateRange?.upper ?: 2000000
                    val colorFormats = capabilities.colorFormats.toList()

                    results.add(
                        CodecInfo(
                            name = info.name,
                            isHardware = isHardware,
                            supportedResolutions = supportedResolutions,
                            maxBitRate = maxBitRate,
                            colorFormats = colorFormats
                        )
                    )
                }
            }
        }

        return results.sortedByDescending { it.isHardware }
    }

    private fun getSupportedSizesCompat(videoCapabilities: VideoCapabilities): List<Pair<Int, Int>> {
        val result = mutableListOf<Pair<Int, Int>>()
        try {
            val supportedSizesMethod = VideoCapabilities::class.java.getMethod("getSupportedSizes")
            val sizes = supportedSizesMethod.invoke(videoCapabilities) as Array<*>
            sizes.forEach { size ->
                val width = size?.javaClass?.getMethod("getWidth")?.invoke(size) as Int
                val height = size?.javaClass?.getMethod("getHeight")?.invoke(size) as Int
                result.add(Pair(width, height))
            }
        } catch (e: Exception) {
            result.add(Pair(1920, 1080))
            result.add(Pair(1280, 720))
            result.add(Pair(640, 480))
        }
        return result
    }

    fun getBestH264Encoder(width: Int, height: Int): CodecInfo? {
        val encoders = getAvailableH264Encoders()

        for (encoder in encoders) {
            val hasResolution = encoder.supportedResolutions.any {
                it.first >= width && it.second >= height
            }

            if (hasResolution) {
                return encoder
            }
        }

        return encoders.firstOrNull()
    }

    fun getBestAudioEncoder(): String {
        val codecList = MediaCodecList(MediaCodecList.REGULAR_CODECS)

        for (i in codecList.codecInfos.indices) {
            val info = codecList.codecInfos[i]
            if (!info.isEncoder) continue

            for (j in info.supportedTypes.indices) {
                val type = info.supportedTypes[j]
                if (type.equals("audio/mp4a-latm", ignoreCase = true) &&
                    !info.name.startsWith("OMX.google")
                ) {
                    return info.name
                }
            }
        }

        return "OMX.google.aac.encoder"
    }

    fun isHardwareEncodingSupported(width: Int, height: Int): Boolean {
        return getAvailableH264Encoders().any {
            it.isHardware &&
                    it.supportedResolutions.any { res -> res.first >= width && res.second >= height }
        }
    }
}
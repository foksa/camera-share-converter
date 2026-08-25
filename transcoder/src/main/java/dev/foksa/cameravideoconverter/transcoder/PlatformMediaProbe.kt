package dev.foksa.cameravideoconverter.transcoder

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class PlatformMediaProbe(private val context: Context) {
    suspend fun probe(uri: Uri): Result<MediaProbe> = withContext(Dispatchers.IO) {
        runCatching {
            val extractor = MediaExtractor()
            try {
                extractor.setDataSource(context, uri, emptyMap())
                var video: MediaFormat? = null
                var audio: MediaFormat? = null
                var videoTrack = -1
                var audioTrack = -1
                for (index in 0 until extractor.trackCount) {
                    val format = extractor.getTrackFormat(index)
                    when {
                        format.string(MediaFormat.KEY_MIME)?.startsWith("video/") == true && video == null -> {
                            video = format
                            videoTrack = index
                        }
                        format.string(MediaFormat.KEY_MIME)?.startsWith("audio/") == true && audio == null -> {
                            audio = format
                            audioTrack = index
                        }
                    }
                }
                val videoFormat = requireNotNull(video) { "The selected file does not contain a video track." }
                val mime = videoFormat.string(MediaFormat.KEY_MIME).orEmpty()
                val profile = videoFormat.integer(MediaFormat.KEY_PROFILE)
                val transfer = transfer(videoFormat, mime, profile)
                val bitDepth = bitDepth(mime, profile)
                MediaProbe(
                    codec = when (mime) {
                        MediaFormat.MIMETYPE_VIDEO_AVC -> VideoCodec.H264
                        MediaFormat.MIMETYPE_VIDEO_HEVC -> VideoCodec.HEVC
                        else -> VideoCodec.OTHER
                    },
                    codecLabel = when (mime) {
                        MediaFormat.MIMETYPE_VIDEO_AVC -> "H.264 / AVC"
                        MediaFormat.MIMETYPE_VIDEO_HEVC -> "H.265 / HEVC"
                        else -> mime.ifBlank { "Unknown" }
                    },
                    profileLabel = profileLabel(mime, profile),
                    width = videoFormat.integer(MediaFormat.KEY_WIDTH) ?: 0,
                    height = videoFormat.integer(MediaFormat.KEY_HEIGHT) ?: 0,
                    rotationDegrees = videoFormat.integer(MediaFormat.KEY_ROTATION) ?: 0,
                    frameRate = videoFormat.number(MediaFormat.KEY_FRAME_RATE)?.toDouble() ?: 0.0,
                    durationMs = (videoFormat.long(MediaFormat.KEY_DURATION) ?: 0L) / 1_000L,
                    bitDepth = bitDepth,
                    chromaSampling = chromaSampling(mime, profile),
                    transfer = transfer,
                    encrypted = isEncrypted(extractor, videoTrack, audioTrack),
                    audioCodec = audio?.string(MediaFormat.KEY_MIME),
                    audioChannels = audio?.integer(MediaFormat.KEY_CHANNEL_COUNT),
                    audioSampleRate = audio?.integer(MediaFormat.KEY_SAMPLE_RATE),
                    creationTimeEpochMs = null,
                    sourceBitrate = videoFormat.integer(MediaFormat.KEY_BIT_RATE)?.toLong(),
                )
            } finally {
                extractor.release()
            }
        }
    }

    private fun transfer(format: MediaFormat, mime: String, profile: Int?): TransferCharacteristic {
        val transfer = when (format.integer(MediaFormat.KEY_COLOR_TRANSFER)) {
            MediaFormat.COLOR_TRANSFER_HLG -> TransferCharacteristic.HLG
            MediaFormat.COLOR_TRANSFER_ST2084 -> TransferCharacteristic.PQ
            MediaFormat.COLOR_TRANSFER_SDR_VIDEO -> TransferCharacteristic.BT709
            MediaFormat.COLOR_TRANSFER_LINEAR -> TransferCharacteristic.UNKNOWN
            else -> if (mime == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION) {
                TransferCharacteristic.DOLBY_VISION
            } else if (profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus
            ) {
                TransferCharacteristic.PQ
            } else {
                TransferCharacteristic.UNKNOWN
            }
        }
        return if (transfer == TransferCharacteristic.BT709 &&
            format.integer(MediaFormat.KEY_COLOR_STANDARD) == MediaFormat.COLOR_STANDARD_BT2020
        ) {
            TransferCharacteristic.BT2020_SDR
        } else {
            transfer
        }
    }

    private fun isEncrypted(extractor: MediaExtractor, vararg tracks: Int): Boolean = tracks
        .filter { it >= 0 }
        .any { track ->
            extractor.selectTrack(track)
            try {
                val sampleFlags = extractor.sampleFlags
                sampleFlags >= 0 && sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0
            } finally {
                extractor.unselectTrack(track)
            }
        }

    private fun bitDepth(mime: String, profile: Int?): Int? = when {
        mime == MediaFormat.MIMETYPE_VIDEO_HEVC && profile in setOf(
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus,
        ) -> 10
        mime == MediaFormat.MIMETYPE_VIDEO_AVC && profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 -> 10
        profile != null -> 8
        else -> null
    }

    private fun chromaSampling(mime: String, profile: Int?): ChromaSampling = when {
        mime == MediaFormat.MIMETYPE_VIDEO_AVC && profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422 -> ChromaSampling.YUV422
        mime == MediaFormat.MIMETYPE_VIDEO_AVC && profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444 -> ChromaSampling.YUV444
        mime == MediaFormat.MIMETYPE_VIDEO_AVC && profile != null -> ChromaSampling.YUV420
        mime == MediaFormat.MIMETYPE_VIDEO_HEVC && profile in setOf(
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10,
            MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus,
        ) -> ChromaSampling.YUV420
        else -> ChromaSampling.UNKNOWN
    }

    private fun profileLabel(mime: String, profile: Int?): String {
        if (profile == null) return "Unknown"
        return when (mime) {
            MediaFormat.MIMETYPE_VIDEO_AVC -> when (profile) {
                MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline -> "Baseline"
                MediaCodecInfo.CodecProfileLevel.AVCProfileMain -> "Main"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh -> "High"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh10 -> "High 10"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh422 -> "High 4:2:2"
                MediaCodecInfo.CodecProfileLevel.AVCProfileHigh444 -> "High 4:4:4"
                else -> "Profile $profile"
            }
            MediaFormat.MIMETYPE_VIDEO_HEVC -> when (profile) {
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain -> "Main"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 -> "Main 10"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 -> "Main 10 HDR10"
                MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus -> "Main 10 HDR10+"
                else -> "Profile $profile"
            }
            else -> "Profile $profile"
        }
    }

    private fun MediaFormat.string(key: String): String? = if (containsKey(key)) getString(key) else null
    private fun MediaFormat.integer(key: String): Int? = if (containsKey(key)) getInteger(key) else null
    private fun MediaFormat.long(key: String): Long? = if (containsKey(key)) getLong(key) else null
    private fun MediaFormat.number(key: String): Number? = if (containsKey(key)) getNumber(key) else null
}

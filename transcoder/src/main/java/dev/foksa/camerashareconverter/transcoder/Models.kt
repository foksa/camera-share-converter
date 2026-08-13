package dev.foksa.camerashareconverter.transcoder

import android.net.Uri
import java.io.File

enum class VideoCodec { H264, HEVC, OTHER }

enum class ChromaSampling(val label: String) {
    YUV420("4:2:0"),
    YUV422("4:2:2"),
    YUV444("4:4:4"),
    UNKNOWN("Unknown"),
}

enum class TransferCharacteristic {
    BT709,
    HLG,
    PQ,
    DOLBY_VISION,
    LOG,
    UNKNOWN,
}

data class MediaProbe(
    val codec: VideoCodec,
    val codecLabel: String,
    val profileLabel: String,
    val width: Int,
    val height: Int,
    val rotationDegrees: Int,
    val frameRate: Double,
    val durationMs: Long,
    val bitDepth: Int?,
    val chromaSampling: ChromaSampling,
    val transfer: TransferCharacteristic,
    val encrypted: Boolean,
    val audioCodec: String?,
    val audioChannels: Int?,
    val audioSampleRate: Int?,
    val creationTimeEpochMs: Long?,
    val sourceBitrate: Long?,
    val interlaced: Boolean = false,
) {
    val displayWidth: Int get() = if (rotationDegrees % 180 == 0) width else height
    val displayHeight: Int get() = if (rotationDegrees % 180 == 0) height else width

    val rejectionReason: String?
        get() = when {
            encrypted -> "Encrypted video is not supported."
            codec == VideoCodec.OTHER -> "Only H.264 and H.265 video is supported."
            transfer == TransferCharacteristic.HLG -> "HLG HDR needs tone mapping, which is not available in this version."
            transfer == TransferCharacteristic.PQ -> "HDR10/PQ needs tone mapping, which is not available in this version."
            transfer == TransferCharacteristic.DOLBY_VISION -> "Dolby Vision is not supported."
            transfer == TransferCharacteristic.LOG -> "Log footage needs a camera-specific color transform, which is not available in this version."
            else -> null
        }
}

data class ExportSpec(
    val width: Int,
    val height: Int,
    val frameRate: Double,
    val videoBitrate: Int,
    val audioBitrate: Int = 192_000,
    val audioSampleRate: Int = 48_000,
    val audioChannels: Int = 2,
    val videoMimeType: String = "video/avc",
    val audioMimeType: String = "audio/mp4a-latm",
) {
    companion object {
        fun forProbe(probe: MediaProbe): ExportSpec {
            val sourceWidth = probe.displayWidth.coerceAtLeast(2)
            val sourceHeight = probe.displayHeight.coerceAtLeast(2)
            val scale = minOf(1.0, 1920.0 / sourceWidth, 1080.0 / sourceHeight)
            val width = even((sourceWidth * scale).toInt()).coerceAtLeast(2)
            val height = even((sourceHeight * scale).toInt()).coerceAtLeast(2)
            val outputFrameRate = when {
                probe.frameRate > 110.0 -> probe.frameRate / 2.0
                probe.frameRate > 60.0 -> probe.frameRate / 2.0
                probe.frameRate > 0.0 -> probe.frameRate
                else -> 30.0
            }.coerceAtMost(60.0)
            return ExportSpec(
                width = width,
                height = height,
                frameRate = outputFrameRate,
                videoBitrate = if (outputFrameRate > 30.001) 15_000_000 else 10_000_000,
            )
        }

        private fun even(value: Int): Int = value and 1.inv()
    }
}

enum class JobState {
    ANALYZING,
    QUEUED,
    ALREADY_COMPATIBLE,
    CONVERTING,
    COMPLETED,
    FAILED,
    CANCELED,
    INTERRUPTED,
}

data class ConversionJob(
    val id: String,
    val sourceUri: Uri,
    val displayName: String,
    val state: JobState,
    val probe: MediaProbe? = null,
    val progress: Int = 0,
    val outputUri: Uri? = null,
    val error: TranscodeFailure? = null,
)

data class TranscodeProgress(
    val percent: Int,
    val processedTimeMs: Long? = null,
)

enum class FailureCode {
    UNSUPPORTED_INPUT,
    HDR_OR_LOG,
    DECODER_UNAVAILABLE,
    ENCODER_UNAVAILABLE,
    INPUT_NOT_SEEKABLE,
    INSUFFICIENT_STORAGE,
    IO,
    CANCELED,
    ENGINE_ERROR,
}

data class TranscodeFailure(
    val code: FailureCode,
    val message: String,
    val technicalDetail: String? = null,
)

data class TranscodeRequest(
    val inputUri: Uri,
    val outputFile: File,
    val probe: MediaProbe,
    val spec: ExportSpec,
)

data class TranscodeResult(
    val engineName: String,
    val outputFile: File,
)

sealed interface TranscodeOutcome {
    data class Success(val result: TranscodeResult) : TranscodeOutcome
    data class Failure(val failure: TranscodeFailure) : TranscodeOutcome
}

interface TranscodeEngine {
    val name: String
    fun canHandle(probe: MediaProbe): Boolean
    suspend fun transcode(
        request: TranscodeRequest,
        onProgress: suspend (TranscodeProgress) -> Unit,
    ): TranscodeOutcome
    fun cancel()
}

interface NativeMediaBridge : TranscodeEngine {
    val isAvailable: Boolean
    suspend fun probe(uri: Uri): MediaProbe?
}

fun MediaProbe.isAlreadyCompatible(): Boolean =
    codec == VideoCodec.H264 &&
        bitDepth == 8 &&
        chromaSampling == ChromaSampling.YUV420 &&
        displayWidth <= 1920 &&
        displayHeight <= 1080 &&
        frameRate > 0.0 &&
        frameRate <= 60.01 &&
        transfer != TransferCharacteristic.HLG &&
        transfer != TransferCharacteristic.PQ &&
        transfer != TransferCharacteristic.DOLBY_VISION &&
        transfer != TransferCharacteristic.LOG &&
        !encrypted &&
        (audioCodec == null || (
            audioCodec.contains("aac", ignoreCase = true) &&
                (audioChannels ?: 0) in 1..2 &&
                audioSampleRate == 48_000
            ))

fun MediaProbe.estimatedOutputBytes(spec: ExportSpec = ExportSpec.forProbe(this)): Long {
    if (durationMs <= 0) return 0
    val bitsPerSecond = spec.videoBitrate.toLong() + spec.audioBitrate
    return ((durationMs / 1000.0) * bitsPerSecond / 8.0 * 1.08).toLong()
}

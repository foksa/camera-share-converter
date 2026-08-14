package dev.foksa.camerashareconverter.ffmpeg

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.provider.OpenableColumns
import android.system.Os
import android.system.OsConstants
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFmpegKitConfig
import com.arthenica.ffmpegkit.FFmpegSession
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.MediaInformation
import com.arthenica.ffmpegkit.ReturnCode
import com.arthenica.ffmpegkit.StreamInformation
import dev.foksa.camerashareconverter.transcoder.ChromaSampling
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.NativeMediaBridge
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TranscodeOutcome
import dev.foksa.camerashareconverter.transcoder.TranscodeProgress
import dev.foksa.camerashareconverter.transcoder.TranscodeRequest
import dev.foksa.camerashareconverter.transcoder.TranscodeResult
import dev.foksa.camerashareconverter.transcoder.TransferCharacteristic
import dev.foksa.camerashareconverter.transcoder.ThumbnailGenerator
import dev.foksa.camerashareconverter.transcoder.ThumbnailRequest
import dev.foksa.camerashareconverter.transcoder.VideoCodec
import dev.foksa.camerashareconverter.transcoder.estimatedOutputBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * FFmpegKitNext-backed software-decoding fallback.
 *
 * FFmpegKitNext owns the native demux/decode/filter/encode/mux lifecycle. This class is deliberately
 * limited to Android URI preparation, our export policy, progress translation and error mapping.
 */
class FfmpegNativeBridge(private val context: Context) : NativeMediaBridge, ThumbnailGenerator {
    override val name: String = "FFmpegKitNext software decoder"

    private val activeSession = AtomicReference<FFmpegSession?>()
    private val canceled = AtomicBoolean(false)
    private val transcoding = AtomicBoolean(false)
    private val available by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        runCatching {
            FFmpegKitConfig.setSessionHistorySize(2)
            FFmpegKitConfig.getFFmpegVersion().removePrefix("n") == EXPECTED_FFMPEG_VERSION
        }
            .getOrDefault(false)
    }

    override val isAvailable: Boolean
        get() = available

    override fun canHandle(probe: MediaProbe): Boolean =
        isAvailable && probe.rejectionReason == null && probe.codec in setOf(VideoCodec.H264, VideoCodec.HEVC)

    override suspend fun probe(uri: Uri): MediaProbe? = withContext(Dispatchers.IO) {
        if (!isAvailable) return@withContext null
        prepareInput(uri, additionalBytes = 0L).getOrNull()?.use { input ->
            val session = FFprobeKit.getMediaInformation(input.ffmpegPath)
            if (ReturnCode.isSuccess(session.getReturnCode())) {
                session.getMediaInformation()?.let(::parseProbe)
            } else {
                null
            }
        }
    }

    override suspend fun generateThumbnail(request: ThumbnailRequest): Result<File> = withContext(Dispatchers.IO) {
        if (!isAvailable) {
            return@withContext Result.failure(IllegalStateException("The FFmpegKitNext decoder pack is unavailable."))
        }

        request.outputFile.parentFile?.mkdirs()
        request.outputFile.delete()
        val input = prepareInput(request.inputUri, THUMBNAIL_RESERVE_BYTES).getOrElse { error ->
            return@withContext Result.failure(error)
        }

        input.use { prepared ->
            val arguments = FfmpegCommandFactory.buildThumbnail(
                input = prepared.ffmpegPath,
                output = request.outputFile.absolutePath,
                probe = request.probe,
                positionMs = request.positionMs,
            )
            val session = executeUntracked(arguments)
            if (ReturnCode.isSuccess(session.getReturnCode()) && request.outputFile.length() > 0L) {
                Result.success(request.outputFile)
            } else {
                request.outputFile.delete()
                Result.failure(
                    IllegalStateException(
                        session.getAllLogsAsString().ifBlank {
                            session.getFailStackTrace().orEmpty().ifBlank { "FFmpegKitNext could not extract a thumbnail." }
                        }.takeLast(MAX_ERROR_DETAIL_LENGTH),
                    ),
                )
            }
        }
    }

    override suspend fun transcode(
        request: TranscodeRequest,
        onProgress: suspend (TranscodeProgress) -> Unit,
    ): TranscodeOutcome = withContext(Dispatchers.IO) {
        if (!isAvailable) {
            return@withContext TranscodeOutcome.Failure(
                TranscodeFailure(FailureCode.DECODER_UNAVAILABLE, "The FFmpegKitNext decoder pack is unavailable."),
            )
        }

        transcoding.set(true)
        canceled.set(false)
        try {
            request.outputFile.parentFile?.mkdirs()
            request.outputFile.delete()
            val expectedOutputBytes = request.probe.estimatedOutputBytes(request.spec)
            val input = prepareInput(Uri.parse(request.inputUri), expectedOutputBytes).getOrElse { error ->
                val failure = (error as? SeekableInputException)?.failure ?: TranscodeFailure(
                    FailureCode.IO,
                    "The selected video could not be opened.",
                    error.message,
                )
                return@withContext TranscodeOutcome.Failure(failure)
            }

            input.use { prepared ->
                val attemptDetails = mutableListOf<String>()
                for ((attempt, profile) in H264_PROFILES.withIndex()) {
                    coroutineContext.ensureActive()
                    if (canceled.get()) return@use canceledOutcome()
                    request.outputFile.delete()
                    if (attempt > 0) onProgress(TranscodeProgress(0))

                    val command = FfmpegCommandFactory.build(
                        input = prepared.ffmpegPath,
                        output = request.outputFile.absolutePath,
                        probe = request.probe,
                        spec = request.spec,
                        profile = profile,
                    )
                    val lastPercent = AtomicInteger(-1)
                    val session = execute(command) { processedTimeMs ->
                        val percent = if (request.probe.durationMs > 0L) {
                            ((processedTimeMs * 100L) / request.probe.durationMs).toInt().coerceIn(0, 99)
                        } else {
                            0
                        }
                        if (lastPercent.getAndSet(percent) != percent) {
                            onProgress(TranscodeProgress(percent, processedTimeMs))
                        }
                    }

                    if (ReturnCode.isSuccess(session.getReturnCode()) && request.outputFile.length() > 0L) {
                        return@use TranscodeOutcome.Success(TranscodeResult(name, request.outputFile))
                    }
                    if (canceled.get() || ReturnCode.isCancel(session.getReturnCode())) {
                        request.outputFile.delete()
                        return@use canceledOutcome()
                    }
                    val detail = session.getAllLogsAsString().ifBlank {
                        session.getFailStackTrace().orEmpty().ifBlank {
                            "FFmpegKitNext returned ${session.getReturnCode()?.value ?: "no return code"}."
                        }
                    }.takeLast(MAX_ERROR_DETAIL_LENGTH)
                    attemptDetails += "Profile $profile:\n$detail"
                    if (detail.indicatesEncoderUnavailable()) break
                }

                request.outputFile.delete()
                val combinedDetail = attemptDetails.joinToString("\n\n").ifBlank {
                    "FFmpegKitNext did not start."
                }.takeLast(MAX_ERROR_DETAIL_LENGTH)
                val encoderUnavailable = combinedDetail.indicatesEncoderUnavailable()
                TranscodeOutcome.Failure(
                    TranscodeFailure(
                        if (encoderUnavailable) FailureCode.ENCODER_UNAVAILABLE else FailureCode.ENGINE_ERROR,
                        if (encoderUnavailable) {
                            "This device cannot hardware-encode the required H.264 output."
                        } else {
                            "FFmpegKitNext could not convert this video."
                        },
                        combinedDetail,
                    ),
                )
            }
        } catch (cancellation: CancellationException) {
            request.outputFile.delete()
            throw cancellation
        } catch (error: Throwable) {
            request.outputFile.delete()
            TranscodeOutcome.Failure(
                TranscodeFailure(
                    FailureCode.ENGINE_ERROR,
                    "FFmpegKitNext could not update or complete this conversion.",
                    "${error::class.java.simpleName}: ${error.message.orEmpty()}".takeLast(MAX_ERROR_DETAIL_LENGTH),
                ),
            )
        } finally {
            activeSession.getAndSet(null)?.cancel()
            canceled.set(false)
            transcoding.set(false)
        }
    }

    override fun cancel() {
        if (transcoding.get()) {
            canceled.set(true)
            activeSession.get()?.cancel()
        }
    }

    fun cleanupTemporaryFiles() {
        File(context.cacheDir, "staging").listFiles()?.forEach(File::delete)
    }

    private suspend fun execute(
        arguments: Array<String>,
        onProgress: suspend (Long) -> Unit,
    ): FFmpegSession = coroutineScope {
        val progress = Channel<Long>(Channel.CONFLATED)
        val collector = launch {
            for (timeMs in progress) onProgress(timeMs)
        }
        try {
            executeSession(arguments) { progress.trySend(it) }
        } finally {
            progress.close()
            collector.join()
        }
    }

    private suspend fun executeUntracked(arguments: Array<String>): FFmpegSession =
        suspendCancellableCoroutine { continuation ->
            val session = FFmpegKit.executeWithArgumentsAsync(
                arguments,
                { completed ->
                    if (continuation.isActive) continuation.resume(completed)
                },
                null,
                null,
            )
            continuation.invokeOnCancellation { session.cancel() }
        }

    private suspend fun executeSession(
        arguments: Array<String>,
        onProgress: (Long) -> Unit,
    ): FFmpegSession = suspendCancellableCoroutine { continuation ->
        val completedBeforeRegistration = AtomicBoolean(false)
        val session = FFmpegKit.executeWithArgumentsAsync(
            arguments,
            { completed ->
                completedBeforeRegistration.set(true)
                activeSession.compareAndSet(completed, null)
                if (continuation.isActive) continuation.resume(completed)
            },
            null,
            { statistics ->
                val timeMs = statistics.time.roundToLong().coerceAtLeast(0L)
                onProgress(timeMs)
            },
        )
        activeSession.set(session)
        if (completedBeforeRegistration.get()) activeSession.compareAndSet(session, null)
        continuation.invokeOnCancellation { session.cancel() }
    }

    private fun parseProbe(media: MediaInformation): MediaProbe? {
        val streams = media.getStreams()
        val video = streams.firstOrNull { it.getType() == "video" } ?: return null
        val audio = streams.firstOrNull { it.getType() == "audio" }
        val videoProperties = video.getAllProperties() ?: JSONObject()
        val logMetadata = logMetadata(media.getTags(), video.getTags())
        val pixelFormat = video.getFormat().orEmpty().lowercase()
        val codecName = video.getCodec().orEmpty().lowercase()
        val codecTag = video.getStringProperty("codec_tag_string").orEmpty().lowercase()
        val profile = video.getStringProperty("profile").orEmpty()
        val codec = videoCodec(codecName, codecTag, profile)
        val rotation = rotationDegrees(videoProperties)
        val transfer = transferCharacteristic(videoProperties, codecTag, logMetadata)

        return MediaProbe(
            codec = codec,
            codecLabel = codecLabel(codec, codecName, video.getCodecLong()),
            profileLabel = profileLabel(codec, profile),
            width = video.getWidth()?.toInt() ?: 0,
            height = video.getHeight()?.toInt() ?: 0,
            rotationDegrees = rotation,
            frameRate = parseRate(video.getAverageFrameRate()).takeIf { it > 0.0 }
                ?: parseRate(video.getRealFrameRate()),
            durationMs = parseSeconds(media.getDuration()).takeIf { it > 0L }
                ?: parseSeconds(video.getStringProperty("duration")),
            bitDepth = bitDepth(videoProperties, pixelFormat),
            chromaSampling = chromaSampling(pixelFormat),
            transfer = transfer,
            encrypted = streams.any(::isEncrypted),
            audioCodec = audio?.getCodec(),
            audioChannels = audio?.getNumberProperty("channels")?.toInt()?.takeIf { it > 0 },
            audioSampleRate = audio?.getSampleRate()?.toIntOrNull()?.takeIf { it > 0 },
            creationTimeEpochMs = creationTimeEpochMs(media.getTags())
                ?: creationTimeEpochMs(video.getTags()),
            sourceBitrate = video.getBitrate()?.toLongOrNull()?.takeIf { it > 0L },
            interlaced = video.getStringProperty("field_order")
                ?.lowercase()
                ?.let { it !in setOf("progressive", "unknown") }
                ?: false,
        )
    }

    private fun prepareInput(uri: Uri, additionalBytes: Long): Result<PreparedInput> = runCatching {
        val direct = context.contentResolver.openFileDescriptor(uri, "r")
            ?: throw SeekableInputException(
                TranscodeFailure(FailureCode.IO, "The selected video could not be opened."),
            )
        val seekableAndSize = direct.use { descriptor ->
            isSeekable(descriptor) to (descriptor.statSize.takeIf { it >= 0L } ?: querySize(uri))
        }
        if (seekableAndSize.first) {
            return@runCatching PreparedInput.Saf(
                FFmpegKitConfig.getSafParameterForRead(context, uri, true),
            )
        }

        val knownSize = seekableAndSize.second
        if (knownSize == null) {
            throw SeekableInputException(
                TranscodeFailure(
                    FailureCode.INPUT_NOT_SEEKABLE,
                    "This document provider supplies a non-seekable video without its size, so it cannot be staged safely.",
                ),
            )
        }
        val required = knownSize + additionalBytes + STAGING_RESERVE_BYTES
        val available = StatFs(context.cacheDir.absolutePath).availableBytes
        if (available < required) {
            throw SeekableInputException(
                TranscodeFailure(
                    FailureCode.INSUFFICIENT_STORAGE,
                    "Not enough free storage to stage this provider's video for conversion.",
                    "Required ${formatBytes(required)}; available ${formatBytes(available)}.",
                ),
            )
        }

        val directory = File(context.cacheDir, "staging").apply { mkdirs() }
        val staged = File(directory, "${UUID.randomUUID()}.media")
        try {
            context.contentResolver.openInputStream(uri)?.buffered()?.use { source ->
                staged.outputStream().buffered().use { target -> source.copyTo(target) }
            } ?: error("The document provider could not open the selected video.")
            PreparedInput.Staged(staged)
        } catch (error: Throwable) {
            staged.delete()
            throw error
        }
    }

    private fun isSeekable(descriptor: ParcelFileDescriptor): Boolean = runCatching {
        Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_CUR)
        true
    }.getOrDefault(false)

    private fun querySize(uri: Uri): Long? = context.contentResolver.query(
        uri,
        arrayOf(OpenableColumns.SIZE),
        null,
        null,
        null,
    )?.use { cursor ->
        val index = cursor.getColumnIndex(OpenableColumns.SIZE)
        if (index >= 0 && cursor.moveToFirst() && !cursor.isNull(index)) cursor.getLong(index) else null
    }

    private fun rotationDegrees(properties: JSONObject): Int {
        properties.optJSONObject("tags")?.optString("rotate")?.toDoubleOrNull()?.let {
            return normalizeRotation(it.roundToInt())
        }
        val sideData = properties.optJSONArray("side_data_list") ?: JSONArray()
        for (index in 0 until sideData.length()) {
            val rotation = sideData.optJSONObject(index)?.optDouble("rotation", Double.NaN)
            if (rotation != null && !rotation.isNaN()) return normalizeRotation(rotation.roundToInt())
        }
        return 0
    }

    private fun normalizeRotation(value: Int): Int = ((value % 360) + 360) % 360

    private fun transferCharacteristic(
        properties: JSONObject,
        codecTag: String,
        logMetadata: String,
    ): TransferCharacteristic {
        val sideData = properties.optJSONArray("side_data_list")?.toString().orEmpty().lowercase()
        if (codecTag in setOf("dvhe", "dvh1") || "dolby vision" in sideData || "dovi" in sideData) {
            return TransferCharacteristic.DOLBY_VISION
        }
        val transfer = properties.optString("color_transfer").lowercase()
        if (transfer in setOf("arib-std-b67", "arib_std_b67", "hlg")) return TransferCharacteristic.HLG
        if (transfer in setOf("smpte2084", "smpte-2084", "pq")) return TransferCharacteristic.PQ
        if (transfer in setOf("log100", "log316", "smpte428", "v-log", "vlog")) {
            return TransferCharacteristic.LOG
        }
        if (LOG_MARKERS.any(logMetadata::contains)) return TransferCharacteristic.LOG
        if (transfer in BT2020_TRANSFER_NAMES || properties.optString("color_primaries").lowercase() == "bt2020") {
            return TransferCharacteristic.BT2020_SDR
        }
        if (transfer in SDR_TRANSFER_NAMES) return TransferCharacteristic.BT709
        return TransferCharacteristic.UNKNOWN
    }

    private fun isEncrypted(stream: StreamInformation): Boolean {
        val properties = stream.getAllProperties() ?: JSONObject()
        val codecTag = stream.getStringProperty("codec_tag_string").orEmpty().lowercase()
        val scheme = properties.optString("encryption_scheme").lowercase()
        return codecTag in setOf("encv", "enca") ||
            properties.optBoolean("encrypted") ||
            (scheme.isNotBlank() && scheme != "none")
    }

    private fun logMetadata(vararg tags: JSONObject?): String = buildList {
        tags.filterNotNull().forEach { values ->
            values.keys().forEach { key ->
                val normalizedKey = key.lowercase()
                if (LOG_METADATA_KEYS.any(normalizedKey::contains)) {
                    add(values.optString(key).lowercase())
                }
            }
        }
    }.joinToString(" ")

    private fun bitDepth(properties: JSONObject, pixelFormat: String): Int? {
        properties.optInt("bits_per_raw_sample").takeIf { it > 0 }?.let { return it }
        properties.optInt("bits_per_sample").takeIf { it > 0 }?.let { return it }
        if (pixelFormat.startsWith("p010")) return 10
        PIXEL_DEPTH.find(pixelFormat)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
        return if (pixelFormat.isNotBlank()) 8 else null
    }

    private fun videoCodec(codecName: String, codecTag: String, profile: String): VideoCodec = when {
        codecName == "h264" -> VideoCodec.H264
        codecName in setOf("hevc", "h265") -> VideoCodec.HEVC
        codecTag in H264_CODEC_TAGS || profile.toIntOrNull() in H264_PROFILE_IDS -> VideoCodec.H264
        codecTag in HEVC_CODEC_TAGS -> VideoCodec.HEVC
        else -> VideoCodec.OTHER
    }

    private fun codecLabel(codec: VideoCodec, codecName: String, codecLong: String?): String = when (codec) {
        VideoCodec.H264 -> "H.264 / AVC"
        VideoCodec.HEVC -> "H.265 / HEVC"
        VideoCodec.OTHER -> codecLong.orEmpty()
            .takeUnless { it.equals("unknown", ignoreCase = true) }
            ?: codecName.ifBlank { "Unknown" }
    }

    private fun profileLabel(codec: VideoCodec, profile: String): String {
        if (profile.isBlank()) return "Unknown"
        val profileId = profile.toIntOrNull() ?: return profile
        return when (codec) {
            VideoCodec.H264 -> when (profileId) {
                66 -> "Baseline"
                77 -> "Main"
                88 -> "Extended"
                100 -> "High"
                110 -> "High 10"
                122 -> "High 4:2:2"
                144, 244 -> "High 4:4:4"
                else -> "Profile $profileId"
            }
            VideoCodec.HEVC -> "Profile $profileId"
            VideoCodec.OTHER -> "Profile $profileId"
        }
    }

    private fun chromaSampling(pixelFormat: String): ChromaSampling = when {
        "420" in pixelFormat || pixelFormat in setOf("nv12", "nv21", "p010le", "p010be") -> ChromaSampling.YUV420
        "422" in pixelFormat -> ChromaSampling.YUV422
        "444" in pixelFormat || pixelFormat.startsWith("gbr") -> ChromaSampling.YUV444
        else -> ChromaSampling.UNKNOWN
    }

    private fun parseRate(value: String?): Double {
        val parts = value.orEmpty().split('/', limit = 2)
        return if (parts.size == 2) {
            val denominator = parts[1].toDoubleOrNull() ?: return 0.0
            if (denominator == 0.0) 0.0 else (parts[0].toDoubleOrNull() ?: 0.0) / denominator
        } else {
            value?.toDoubleOrNull() ?: 0.0
        }
    }

    private fun parseSeconds(value: String?): Long =
        ((value?.toDoubleOrNull() ?: 0.0) * 1000.0).roundToLong().coerceAtLeast(0L)

    private fun creationTimeEpochMs(tags: JSONObject?): Long? {
        val value = tags?.optString("creation_time").orEmpty()
        if (value.isBlank()) return null
        return runCatching { Instant.parse(value).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(value).toInstant().toEpochMilli() }
            .getOrNull()
    }

    private fun String.indicatesEncoderUnavailable(): Boolean {
        val detail = lowercase()
        return ENCODER_ERROR_MARKERS.any(detail::contains)
    }

    private fun canceledOutcome() = TranscodeOutcome.Failure(
        TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."),
    )

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
        else -> "%.0f MB".format(bytes / (1024.0 * 1024.0))
    }

    private sealed interface PreparedInput : Closeable {
        val ffmpegPath: String

        data class Saf(override val ffmpegPath: String) : PreparedInput {
            override fun close() = FFmpegKitConfig.unregisterSafProtocolUrl(ffmpegPath)
        }

        data class Staged(private val file: File) : PreparedInput {
            override val ffmpegPath: String = file.absolutePath
            override fun close() {
                file.delete()
            }
        }
    }

    private class SeekableInputException(val failure: TranscodeFailure) : Exception(failure.message)

    private companion object {
        const val EXPECTED_FFMPEG_VERSION = "8.1.2"
        const val STAGING_RESERVE_BYTES = 32L * 1024L * 1024L
        const val THUMBNAIL_RESERVE_BYTES = 2L * 1024L * 1024L
        const val MAX_ERROR_DETAIL_LENGTH = 8_000
        val H264_PROFILES = listOf("high", "main", "baseline")
        val H264_CODEC_TAGS = setOf("avc1", "avc3", "xavc")
        val HEVC_CODEC_TAGS = setOf("hvc1", "hev1")
        val H264_PROFILE_IDS = setOf(66, 77, 88, 100, 110, 122, 144, 244)
        val PIXEL_DEPTH = Regex("(?:p|le|be)(10|12|14|16)(?:le|be)?$")
        val SDR_TRANSFER_NAMES = setOf(
            "bt709",
            "gamma22",
            "gamma28",
            "smpte170m",
            "smpte240m",
            "iec61966-2-1",
        )
        val BT2020_TRANSFER_NAMES = setOf("bt2020-10", "bt2020-12")
        val LOG_MARKERS = listOf("s-log", "slog2", "slog3", "v-log", "vlog", "c-log", "logc")
        val LOG_METADATA_KEYS = listOf("encoder", "gamma", "transfer", "color", "sony", "picture_profile")
        val ENCODER_ERROR_MARKERS = listOf(
            "unknown encoder 'h264_mediacodec'",
            "encoder not found",
            "failed to create mediacodec",
            "could not create encoder",
            "error initializing output stream",
            "media codec h.264 encoder",
        )
    }
}

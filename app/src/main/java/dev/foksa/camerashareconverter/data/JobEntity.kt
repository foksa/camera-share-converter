package dev.foksa.camerashareconverter.data

import androidx.core.net.toUri
import androidx.room.Entity
import androidx.room.PrimaryKey
import dev.foksa.camerashareconverter.transcoder.ChromaSampling
import dev.foksa.camerashareconverter.transcoder.ConversionJob
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.JobState
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TransferCharacteristic
import dev.foksa.camerashareconverter.transcoder.VideoCodec

@Entity(tableName = "conversion_jobs")
data class JobEntity(
    @PrimaryKey val id: String,
    val sourceUri: String,
    val displayName: String,
    val state: String,
    val progress: Int,
    val outputUri: String?,
    val errorCode: String?,
    val errorMessage: String?,
    val errorDetail: String?,
    val codec: String?,
    val codecLabel: String?,
    val profileLabel: String?,
    val width: Int?,
    val height: Int?,
    val rotationDegrees: Int?,
    val frameRate: Double?,
    val durationMs: Long?,
    val bitDepth: Int?,
    val chromaSampling: String?,
    val transfer: String?,
    val encrypted: Boolean?,
    val audioCodec: String?,
    val audioChannels: Int?,
    val audioSampleRate: Int?,
    val creationTimeEpochMs: Long?,
    val sourceBitrate: Long?,
    val interlaced: Boolean?,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
)

fun JobEntity.toDomain(): ConversionJob = ConversionJob(
    id = id,
    sourceUri = sourceUri.toUri(),
    displayName = displayName,
    state = enumOrDefault(state, JobState.FAILED),
    progress = progress,
    outputUri = outputUri?.toUri(),
    error = errorCode?.let { code ->
        TranscodeFailure(
            enumOrDefault(code, FailureCode.ENGINE_ERROR),
            errorMessage ?: "Conversion failed.",
            errorDetail,
        )
    },
    probe = if (codec != null || width != null || transfer != null) {
        MediaProbe(
            codec = codec?.let { enumOrDefault(it, VideoCodec.OTHER) } ?: VideoCodec.OTHER,
            codecLabel = codecLabel ?: "Unknown",
            profileLabel = profileLabel ?: "Unknown",
            width = width ?: 0,
            height = height ?: 0,
            rotationDegrees = rotationDegrees ?: 0,
            frameRate = frameRate ?: 0.0,
            durationMs = durationMs ?: 0L,
            bitDepth = bitDepth,
            chromaSampling = chromaSampling?.let { value -> enumOrDefault(value, ChromaSampling.UNKNOWN) }
                ?: ChromaSampling.UNKNOWN,
            transfer = transfer?.let { value -> enumOrDefault(value, TransferCharacteristic.UNKNOWN) }
                ?: TransferCharacteristic.UNKNOWN,
            encrypted = encrypted ?: false,
            audioCodec = audioCodec,
            audioChannels = audioChannels,
            audioSampleRate = audioSampleRate,
            creationTimeEpochMs = creationTimeEpochMs,
            sourceBitrate = sourceBitrate,
            interlaced = interlaced ?: false,
        )
    } else {
        null
    },
)

fun JobEntity.withProbe(probe: MediaProbe, newState: JobState): JobEntity = copy(
    state = newState.name,
    progress = 0,
    outputUri = null,
    errorCode = null,
    errorMessage = null,
    errorDetail = null,
    codec = probe.codec.name,
    codecLabel = probe.codecLabel,
    profileLabel = probe.profileLabel,
    width = probe.width,
    height = probe.height,
    rotationDegrees = probe.rotationDegrees,
    frameRate = probe.frameRate,
    durationMs = probe.durationMs,
    bitDepth = probe.bitDepth,
    chromaSampling = probe.chromaSampling.name,
    transfer = probe.transfer.name,
    encrypted = probe.encrypted,
    audioCodec = probe.audioCodec,
    audioChannels = probe.audioChannels,
    audioSampleRate = probe.audioSampleRate,
    creationTimeEpochMs = probe.creationTimeEpochMs,
    sourceBitrate = probe.sourceBitrate,
    interlaced = probe.interlaced,
    updatedAtEpochMs = System.currentTimeMillis(),
)

private inline fun <reified T : Enum<T>> enumOrDefault(value: String, default: T): T =
    enumValues<T>().firstOrNull { it.name == value } ?: default

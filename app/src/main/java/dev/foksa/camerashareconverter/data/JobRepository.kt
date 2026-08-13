package dev.foksa.camerashareconverter.data

import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.JobState
import dev.foksa.camerashareconverter.transcoder.MediaAnalyzer
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TransferCharacteristic
import dev.foksa.camerashareconverter.transcoder.isAlreadyCompatible
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.UUID

class JobRepository(
    private val context: Context,
    private val dao: JobDao,
    private val analyzer: MediaAnalyzer,
) {
    val jobs: Flow<List<dev.foksa.camerashareconverter.transcoder.ConversionJob>> =
        dao.observeAll().map { entities -> entities.map(JobEntity::toDomain) }

    suspend fun recoverInterruptedJobs() {
        dao.markInterrupted(System.currentTimeMillis())
    }

    suspend fun addAndAnalyze(uris: List<Uri>) {
        uris.forEach { uri ->
            persistReadPermission(uri)
            val now = System.currentTimeMillis()
            val entity = JobEntity(
                id = UUID.randomUUID().toString(),
                sourceUri = uri.toString(),
                displayName = displayName(uri),
                state = JobState.ANALYZING.name,
                progress = 0,
                outputUri = null,
                errorCode = null,
                errorMessage = null,
                errorDetail = null,
                codec = null,
                codecLabel = null,
                profileLabel = null,
                width = null,
                height = null,
                rotationDegrees = null,
                frameRate = null,
                durationMs = null,
                bitDepth = null,
                chromaSampling = null,
                transfer = null,
                encrypted = null,
                audioCodec = null,
                audioChannels = null,
                audioSampleRate = null,
                creationTimeEpochMs = null,
                sourceBitrate = null,
                interlaced = null,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            )
            dao.insert(entity)
            val analysis = analyzer.analyze(uri)
            analysis.fold(
                onSuccess = { probe ->
                    val state = when {
                        probe.rejectionReason != null -> JobState.FAILED
                        probe.isAlreadyCompatible() -> JobState.ALREADY_COMPATIBLE
                        else -> JobState.QUEUED
                    }
                    val updated = entity.withProbe(probe, state).let { probed ->
                        if (probe.rejectionReason != null) {
                            probed.copy(
                                errorCode = rejectionCode(probe).name,
                                errorMessage = probe.rejectionReason,
                            )
                        } else {
                            probed
                        }
                    }
                    dao.update(updated)
                },
                onFailure = { error ->
                    dao.update(
                        entity.copy(
                            state = JobState.FAILED.name,
                            errorCode = FailureCode.UNSUPPORTED_INPUT.name,
                            errorMessage = error.message ?: "This file could not be analyzed.",
                            errorDetail = error.stackTraceToString(),
                            updatedAtEpochMs = System.currentTimeMillis(),
                        ),
                    )
                },
            )
        }
    }

    suspend fun nextQueued(): JobEntity? = dao.nextQueued()

    suspend fun markConverting(id: String) = updateState(id, JobState.CONVERTING, progress = 0)

    suspend fun updateProgress(id: String, progress: Int) {
        dao.get(id)?.let { entity ->
            if (entity.state == JobState.CONVERTING.name) {
                dao.update(
                    entity.copy(
                        progress = progress.coerceIn(0, 99),
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    suspend fun markCompleted(id: String, outputUri: Uri) {
        dao.get(id)?.let {
            dao.update(
                it.copy(
                    state = JobState.COMPLETED.name,
                    progress = 100,
                    outputUri = outputUri.toString(),
                    errorCode = null,
                    errorMessage = null,
                    errorDetail = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun markFailure(id: String, failure: TranscodeFailure) {
        dao.get(id)?.let {
            dao.update(
                it.copy(
                    state = if (failure.code == FailureCode.CANCELED) JobState.CANCELED.name else JobState.FAILED.name,
                    progress = 0,
                    errorCode = failure.code.name,
                    errorMessage = failure.message,
                    errorDetail = failure.technicalDetail,
                    updatedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    suspend fun retry(id: String) {
        dao.get(id)?.let { entity ->
            if (entity.codec != null) {
                dao.update(
                    entity.copy(
                        state = JobState.QUEUED.name,
                        progress = 0,
                        outputUri = null,
                        errorCode = null,
                        errorMessage = null,
                        errorDetail = null,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            } else {
                val analyzing = entity.copy(
                    state = JobState.ANALYZING.name,
                    progress = 0,
                    errorCode = null,
                    errorMessage = null,
                    errorDetail = null,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                dao.update(analyzing)
                analyzer.analyze(entity.sourceUri.toUri()).fold(
                    onSuccess = { probe ->
                        val state = when {
                            probe.rejectionReason != null -> JobState.FAILED
                            probe.isAlreadyCompatible() -> JobState.ALREADY_COMPATIBLE
                            else -> JobState.QUEUED
                        }
                        dao.update(
                            analyzing.withProbe(probe, state).let { probed ->
                                if (probe.rejectionReason == null) probed else probed.copy(
                                    errorCode = rejectionCode(probe).name,
                                    errorMessage = probe.rejectionReason,
                                )
                            },
                        )
                    },
                    onFailure = { error ->
                        dao.update(
                            analyzing.copy(
                                state = JobState.FAILED.name,
                                errorCode = FailureCode.UNSUPPORTED_INPUT.name,
                                errorMessage = error.message ?: "This file could not be analyzed.",
                                errorDetail = error.stackTraceToString(),
                                updatedAtEpochMs = System.currentTimeMillis(),
                            ),
                        )
                    },
                )
            }
        }
    }

    suspend fun remove(id: String): Uri? {
        val outputUri = dao.get(id)?.outputUri?.toUri()
        dao.delete(id)
        return outputUri
    }
    suspend fun clearFinished() = dao.clearFinished()

    private suspend fun updateState(id: String, state: JobState, progress: Int) {
        dao.get(id)?.let {
            dao.update(
                it.copy(
                    state = state.name,
                    progress = progress,
                    updatedAtEpochMs = System.currentTimeMillis(),
                ),
            )
        }
    }

    private fun persistReadPermission(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun displayName(uri: Uri): String {
        if (uri.scheme == ContentResolver.SCHEME_CONTENT) {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor: Cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) return cursor.getString(index)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "video.mp4"
    }

    private fun rejectionCode(probe: dev.foksa.camerashareconverter.transcoder.MediaProbe): FailureCode =
        if (probe.transfer in setOf(
                TransferCharacteristic.HLG,
                TransferCharacteristic.PQ,
                TransferCharacteristic.DOLBY_VISION,
                TransferCharacteristic.LOG,
            )
        ) FailureCode.HDR_OR_LOG else FailureCode.UNSUPPORTED_INPUT
}

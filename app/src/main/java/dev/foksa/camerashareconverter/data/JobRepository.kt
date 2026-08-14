package dev.foksa.camerashareconverter.data

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.net.toUri
import dev.foksa.camerashareconverter.transcoder.ConversionJob
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.JobState
import dev.foksa.camerashareconverter.transcoder.MediaAnalyzer
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TransferCharacteristic
import dev.foksa.camerashareconverter.transcoder.isAlreadyCompatible
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.UUID

class JobRepository(
    private val context: Context,
    private val dao: JobDao,
    private val analyzer: MediaAnalyzer,
    private val thumbnails: ThumbnailStore,
    private val backgroundScope: CoroutineScope,
) {
    val jobs: Flow<List<ConversionJob>> =
        dao.observeAll().map { entities -> entities.map(JobEntity::toDomain) }

    suspend fun recoverInterruptedJobs() {
        dao.markInterrupted(System.currentTimeMillis())
    }

    suspend fun cleanupOrphanedThumbnails() {
        thumbnails.cleanupOrphans { dao.allIds().toSet() }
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
            applyAnalysis(entity, uri)
        }
    }

    suspend fun nextQueued(): JobEntity? = dao.nextQueued()

    suspend fun markConverting(id: String) =
        dao.markConverting(id, JobState.CONVERTING.name, System.currentTimeMillis())

    suspend fun updateProgress(id: String, progress: Int) {
        dao.updateProgress(
            id,
            progress.coerceIn(0, 99),
            System.currentTimeMillis(),
            JobState.CONVERTING.name,
        )
    }

    suspend fun markCompleted(id: String, outputUri: Uri) {
        dao.markCompleted(id, JobState.COMPLETED.name, outputUri.toString(), System.currentTimeMillis())
    }

    suspend fun markFailure(id: String, failure: TranscodeFailure) {
        dao.markFailure(
            id = id,
            state = if (failure.code == FailureCode.CANCELED) JobState.CANCELED.name else JobState.FAILED.name,
            errorCode = failure.code.name,
            errorMessage = failure.message,
            errorDetail = failure.technicalDetail,
            now = System.currentTimeMillis(),
        )
    }

    suspend fun retry(id: String) {
        dao.get(id)?.let { entity ->
            val existingProbe = entity.toDomain().probe
            if (existingProbe != null) {
                dao.update(analyzedEntity(entity, existingProbe))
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
                applyAnalysis(analyzing, entity.sourceUri.toUri())
            }
        }
    }

    suspend fun remove(id: String): Uri? {
        val outputUri = dao.get(id)?.outputUri?.toUri()
        dao.delete(id)
        thumbnails.delete(id)
        return outputUri
    }

    suspend fun clearFinished() {
        val ids = dao.finishedIds()
        dao.clearFinished()
        thumbnails.delete(ids)
    }

    private suspend fun applyAnalysis(entity: JobEntity, uri: Uri) {
        analyzer.analyze(uri).fold(
            onSuccess = { probe ->
                dao.update(analyzedEntity(entity, probe))
                backgroundScope.launch { thumbnails.generate(entity.id, uri, probe) }
            },
            onFailure = { error ->
                Log.w(TAG, "Could not analyze ${entity.id}", error)
                dao.update(
                    entity.copy(
                        state = JobState.FAILED.name,
                        errorCode = FailureCode.UNSUPPORTED_INPUT.name,
                        errorMessage = error.message ?: "This file could not be analyzed.",
                        errorDetail = error::class.java.simpleName,
                        updatedAtEpochMs = System.currentTimeMillis(),
                    ),
                )
            },
        )
    }

    private fun analyzedEntity(entity: JobEntity, probe: MediaProbe): JobEntity {
        val state = when {
            probe.rejectionReason != null -> JobState.FAILED
            probe.isAlreadyCompatible() -> JobState.ALREADY_COMPATIBLE
            else -> JobState.QUEUED
        }
        return entity.withProbe(probe, state).let { probed ->
            if (probe.rejectionReason == null) probed else probed.copy(
                errorCode = rejectionCode(probe).name,
                errorMessage = probe.rejectionReason,
            )
        }
    }

    private fun persistReadPermission(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }.onFailure { Log.w(TAG, "Could not persist read permission for $uri", it) }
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

    private fun rejectionCode(probe: MediaProbe): FailureCode =
        if (probe.transfer in setOf(
                TransferCharacteristic.HLG,
                TransferCharacteristic.PQ,
                TransferCharacteristic.DOLBY_VISION,
                TransferCharacteristic.LOG,
            )
        ) FailureCode.HDR_OR_LOG else FailureCode.UNSUPPORTED_INPUT

    private companion object {
        const val TAG = "JobRepository"
    }
}

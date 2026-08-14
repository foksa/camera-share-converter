package dev.foksa.camerashareconverter.data

import android.content.Context
import android.net.Uri
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.ThumbnailGenerator
import dev.foksa.camerashareconverter.transcoder.ThumbnailRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID

class ThumbnailStore(
    context: Context,
    private val generator: ThumbnailGenerator,
) {
    private val directory = File(context.cacheDir, "thumbnails")
    private val mutex = Mutex()
    private val _versions = MutableStateFlow<Map<String, Long>>(emptyMap())

    val versions: StateFlow<Map<String, Long>> = _versions.asStateFlow()

    fun fileFor(jobId: String): File = File(directory, "$jobId.jpg")

    suspend fun generate(jobId: String, inputUri: Uri, probe: MediaProbe) {
        if (!generator.isAvailable || probe.rejectionReason != null) return

        mutex.withLock {
            directory.mkdirs()
            val output = fileFor(jobId)
            val pending = File(directory, "$jobId-${UUID.randomUUID()}.pending")

            val request = ThumbnailRequest(
                inputUri = inputUri,
                outputFile = pending,
                probe = probe,
                positionMs = thumbnailPosition(probe.durationMs),
            )
            val result = runCatching { generator.generateThumbnail(request) }
                .getOrElse { Result.failure(it) }
            val installed = if (result.isSuccess && pending.length() > 0L) {
                output.delete()
                if (!pending.renameTo(output)) {
                    val copied = runCatching { pending.copyTo(output, overwrite = true) }.isSuccess
                    pending.delete()
                    copied
                } else {
                    true
                }
            } else {
                pending.delete()
                false
            }
            if (installed && output.length() > 0L) {
                _versions.update { versions ->
                    versions + (jobId to ((versions[jobId] ?: 0L) + 1L))
                }
            }
        }
    }

    suspend fun delete(jobId: String) = mutex.withLock {
        deleteFiles(jobId)
        _versions.update { it - jobId }
    }

    suspend fun delete(jobIds: Collection<String>) = mutex.withLock {
        jobIds.forEach(::deleteFiles)
        _versions.update { it - jobIds.toSet() }
    }

    suspend fun cleanupOrphans(validJobIds: suspend () -> Set<String>) = mutex.withLock {
        val validIds = validJobIds()
        directory.listFiles()?.forEach { file ->
            val jobId = file.name.removeSuffix(".jpg")
            if (file.extension != "jpg" || jobId !in validIds) file.delete()
        }
        _versions.update { versions -> versions.filterKeys(validIds::contains) }
    }

    private fun deleteFiles(jobId: String) {
        fileFor(jobId).delete()
        directory.listFiles { file -> file.name.startsWith("$jobId-") }?.forEach(File::delete)
    }

    private fun thumbnailPosition(durationMs: Long): Long = when {
        durationMs <= 0L -> 0L
        durationMs < 2_000L -> durationMs / 2L
        else -> (durationMs / 10L)
            .coerceIn(500L, 5_000L)
            .coerceAtMost(durationMs - 250L)
    }
}

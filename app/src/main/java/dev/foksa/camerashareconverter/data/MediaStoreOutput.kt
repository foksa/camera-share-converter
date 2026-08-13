package dev.foksa.camerashareconverter.data

import android.content.ContentValues
import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.MediaProbe
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.estimatedOutputBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class MediaStoreOutput(private val context: Context) {
    data class Pending(val uri: Uri, val displayName: String)

    suspend fun createPending(sourceName: String, probe: MediaProbe): Result<Pending> = withContext(Dispatchers.IO) {
        runCatching {
            requireSpace(probe)
            val displayName = uniqueName(sourceName)
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, RELATIVE_PATH)
                put(MediaStore.Video.Media.IS_PENDING, 1)
                probe.creationTimeEpochMs?.let { put(MediaStore.Video.Media.DATE_TAKEN, it) }
            }
            val uri = requireNotNull(
                context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values),
            ) { "Android could not create the output video." }
            Pending(uri, displayName)
        }
    }

    suspend fun publish(pending: Pending, sourceFile: File): Result<Uri> = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.openOutputStream(pending.uri, "w")?.use { output ->
                sourceFile.inputStream().buffered().use { input -> input.copyTo(output) }
            } ?: error("Android could not open the output video.")
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.IS_PENDING, 0)
                put(MediaStore.Video.Media.DATE_MODIFIED, System.currentTimeMillis() / 1000L)
            }
            context.contentResolver.update(pending.uri, values, null, null)
            pending.uri
        }.onFailure { delete(pending.uri) }
    }

    fun delete(uri: Uri?) {
        if (uri != null) runCatching { context.contentResolver.delete(uri, null, null) }
    }

    fun temporaryFile(jobId: String): File {
        val directory = File(context.cacheDir, "conversion").apply { mkdirs() }
        return File(directory, "$jobId.mp4")
    }

    fun cleanupTemporaryFiles() {
        File(context.cacheDir, "conversion").listFiles()?.forEach(File::delete)
        File(context.cacheDir, "staging").listFiles()?.forEach(File::delete)
    }

    fun cleanupPendingOutputs() {
        val resolver = context.contentResolver
        val pendingUris = mutableListOf<Uri>()
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 1",
            arrayOf(RELATIVE_PATH),
            null,
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            while (cursor.moveToNext()) {
                pendingUris += ContentUris.withAppendedId(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    cursor.getLong(idColumn),
                )
            }
        }
        pendingUris.forEach(::delete)
    }

    private fun requireSpace(probe: MediaProbe) {
        val required = probe.estimatedOutputBytes().coerceAtLeast(32L * 1024L * 1024L)
        val stats = StatFs(Environment.getExternalStorageDirectory().absolutePath)
        if (stats.availableBytes < required) {
            throw OutputException(
                TranscodeFailure(
                    FailureCode.INSUFFICIENT_STORAGE,
                    "Not enough free storage. Free at least ${formatBytes(required)} and try again.",
                ),
            )
        }
    }

    private fun uniqueName(sourceName: String): String {
        val safeBase = sourceName.substringBeforeLast('.').replace(Regex("[^A-Za-z0-9._ -]"), "_")
            .ifBlank { "video" }
        val stem = "${safeBase}_share_1080p"
        var candidate = "$stem.mp4"
        var suffix = 2
        while (nameExists(candidate)) {
            candidate = "${stem}_${suffix++}.mp4"
        }
        return candidate
    }

    private fun nameExists(displayName: String): Boolean = context.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Video.Media._ID),
            "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.DISPLAY_NAME} = ?",
            arrayOf(RELATIVE_PATH, displayName),
            null,
        )?.use { it.moveToFirst() } ?: false

    class OutputException(val failure: TranscodeFailure) : Exception(failure.message)

    private fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> "%.1f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
        else -> "%.0f MB".format(bytes / (1024.0 * 1024.0))
    }

    private companion object {
        val RELATIVE_PATH = "${Environment.DIRECTORY_MOVIES}/Camera Share Converter/"
    }
}

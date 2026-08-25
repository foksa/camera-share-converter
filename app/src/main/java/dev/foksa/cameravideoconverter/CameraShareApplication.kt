package dev.foksa.cameravideoconverter

import android.app.Application
import android.util.Log
import androidx.room.Room
import dev.foksa.cameravideoconverter.data.AppDatabase
import dev.foksa.cameravideoconverter.data.JobRepository
import dev.foksa.cameravideoconverter.data.MediaStoreOutput
import dev.foksa.cameravideoconverter.data.ThumbnailStore
import dev.foksa.cameravideoconverter.ffmpeg.FfmpegNativeBridge
import dev.foksa.cameravideoconverter.transcoder.HybridTranscoder
import dev.foksa.cameravideoconverter.transcoder.Media3TranscodeEngine
import dev.foksa.cameravideoconverter.transcoder.MediaAnalyzer
import dev.foksa.cameravideoconverter.transcoder.PlatformMediaProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async

class CameraShareApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        container = AppContainer(this, applicationScope)
    }
}

class AppContainer(
    application: Application,
    applicationScope: CoroutineScope,
) {
    private val database = Room.databaseBuilder(
        application,
        AppDatabase::class.java,
        "camera_video_converter.db",
    )
        // The queue contains transient URI grants, so retaining it without a migration is harmful.
        .fallbackToDestructiveMigration(dropAllTables = true)
        .build()

    val nativeBridge = FfmpegNativeBridge(application)
    val analyzer = MediaAnalyzer(PlatformMediaProbe(application), nativeBridge)
    val thumbnails = ThumbnailStore(application, nativeBridge)
    val repository = JobRepository(application, database.jobs(), analyzer, thumbnails, applicationScope)
    val outputs = MediaStoreOutput(application)
    val transcoder = HybridTranscoder(Media3TranscodeEngine(application), nativeBridge)

    private val initialized = applicationScope.async {
        runCatching {
            outputs.cleanupPendingOutputs()
            repository.recoverInterruptedJobs()
            repository.cleanupOrphanedThumbnails()
            outputs.cleanupTemporaryFiles()
            nativeBridge.cleanupTemporaryFiles()
        }.onFailure { Log.w(TAG, "Startup cleanup did not complete.", it) }
    }

    suspend fun awaitInitialized() {
        initialized.await()
    }

    private companion object {
        const val TAG = "AppContainer"
    }
}

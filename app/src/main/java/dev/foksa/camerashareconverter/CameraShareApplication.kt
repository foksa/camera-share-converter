package dev.foksa.camerashareconverter

import android.app.Application
import androidx.room.Room
import dev.foksa.camerashareconverter.data.AppDatabase
import dev.foksa.camerashareconverter.data.JobRepository
import dev.foksa.camerashareconverter.data.MediaStoreOutput
import dev.foksa.camerashareconverter.ffmpeg.FfmpegNativeBridge
import dev.foksa.camerashareconverter.transcoder.HybridTranscoder
import dev.foksa.camerashareconverter.transcoder.Media3TranscodeEngine
import dev.foksa.camerashareconverter.transcoder.MediaAnalyzer
import dev.foksa.camerashareconverter.transcoder.PlatformMediaProbe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class CameraShareApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            container.outputs.cleanupPendingOutputs()
            container.repository.recoverInterruptedJobs()
            container.outputs.cleanupTemporaryFiles()
        }
    }
}

class AppContainer(application: Application) {
    private val database = Room.databaseBuilder(
        application,
        AppDatabase::class.java,
        "camera_share.db",
    ).build()

    val nativeBridge = FfmpegNativeBridge(application)
    val analyzer = MediaAnalyzer(PlatformMediaProbe(application), nativeBridge)
    val repository = JobRepository(application, database.jobs(), analyzer)
    val outputs = MediaStoreOutput(application)
    val transcoder = HybridTranscoder(Media3TranscodeEngine(application), nativeBridge)
}

package dev.foksa.cameravideoconverter

import android.Manifest
import android.app.NotificationManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.foksa.cameravideoconverter.service.ConversionService
import dev.foksa.cameravideoconverter.service.cancelAllCompletedNotifications
import dev.foksa.cameravideoconverter.service.cancelCompletedNotification
import dev.foksa.cameravideoconverter.ui.CameraShareApp
import dev.foksa.cameravideoconverter.ui.CameraShareTheme
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: CameraShareViewModel by viewModels()

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { startConversionService() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            CameraShareTheme {
                CameraShareApp(
                    viewModel = viewModel,
                    onStartConversions = ::requestNotificationAndStart,
                    onCancelConversion = ::cancelConversion,
                    onShare = ::shareVideo,
                    onOpen = ::openVideo,
                )
            }
        }
    }

    private fun requestNotificationAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startConversionService()
        } else {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    private fun startConversionService() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, ConversionService::class.java).setAction(ConversionService.ACTION_START),
        )
    }

    private fun cancelConversion() {
        startService(Intent(this, ConversionService::class.java).setAction(ConversionService.ACTION_CANCEL))
    }

    private fun shareVideo(uri: Uri) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "video/mp4"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Share video"))
    }

    private fun openVideo(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
    }
}

class CameraShareViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as CameraShareApplication).container
    private val repository = container.repository
    private val notifications = application.getSystemService(NotificationManager::class.java)

    init {
        // Reconcile notifications left behind when finished rows were cleared by
        // an older build. The active foreground-conversion notification is exempt.
        notifications.cancelAllCompletedNotifications()
    }

    val jobs = repository.jobs.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList(),
    )

    val nativeDecoderAvailable: Boolean get() = container.nativeBridge.isAvailable

    val thumbnailVersions = container.thumbnails.versions

    fun thumbnailPath(jobId: String): String = container.thumbnails.fileFor(jobId).absolutePath

    fun addVideos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            container.awaitInitialized()
            repository.addAndAnalyze(uris)
        }
    }

    fun retry(id: String, start: () -> Unit) {
        viewModelScope.launch {
            container.awaitInitialized()
            repository.retry(id)
            start()
        }
    }

    fun remove(id: String) {
        viewModelScope.launch {
            container.awaitInitialized()
            repository.remove(id)?.let(notifications::cancelCompletedNotification)
        }
    }

    fun clearFinished() {
        viewModelScope.launch {
            container.awaitInitialized()
            repository.clearFinished()
            notifications.cancelAllCompletedNotifications()
        }
    }
}

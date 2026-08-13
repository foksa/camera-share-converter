package dev.foksa.camerashareconverter.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.ClipData
import android.content.pm.ServiceInfo
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.foksa.camerashareconverter.CameraShareApplication
import dev.foksa.camerashareconverter.MainActivity
import dev.foksa.camerashareconverter.R
import dev.foksa.camerashareconverter.data.MediaStoreOutput
import dev.foksa.camerashareconverter.data.toDomain
import dev.foksa.camerashareconverter.transcoder.ExportSpec
import dev.foksa.camerashareconverter.transcoder.FailureCode
import dev.foksa.camerashareconverter.transcoder.TranscodeFailure
import dev.foksa.camerashareconverter.transcoder.TranscodeOutcome
import dev.foksa.camerashareconverter.transcoder.TranscodeRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class ConversionService : LifecycleService() {
    private val container get() = (application as CameraShareApplication).container
    private var worker: Job? = null
    private var currentJobId: String? = null
    private var currentPending: MediaStoreOutput.Pending? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            cancelCurrent()
            return Service.START_NOT_STICKY
        }
        startAsForeground("Preparing conversion…", 0, true)
        if (worker?.isActive != true) {
            worker = lifecycleScope.launch { processQueue() }
        }
        return Service.START_NOT_STICKY
    }

    private suspend fun processQueue() {
        try {
            while (true) {
                val entity = container.repository.nextQueued() ?: break
                val job = entity.toDomain()
                val probe = job.probe ?: run {
                    container.repository.markFailure(
                        job.id,
                        TranscodeFailure(FailureCode.UNSUPPORTED_INPUT, "This video has not been analyzed."),
                    )
                    continue
                }
                currentJobId = job.id
                container.repository.markConverting(job.id)
                startAsForeground("Converting ${job.displayName}", 0, false)

                val pending = container.outputs.createPending(job.displayName, probe).getOrElse { error ->
                    val failure = (error as? MediaStoreOutput.OutputException)?.failure
                        ?: TranscodeFailure(FailureCode.IO, error.message ?: "Could not create output video.")
                    container.repository.markFailure(job.id, failure)
                    currentJobId = null
                    continue
                }
                currentPending = pending
                val temporary = container.outputs.temporaryFile(job.id)
                val request = TranscodeRequest(job.sourceUri, temporary, probe, ExportSpec.forProbe(probe))
                val outcome = try {
                    container.transcoder.transcode(request) { progress ->
                        container.repository.updateProgress(job.id, progress.percent)
                        startAsForeground("Converting ${job.displayName}", progress.percent, false)
                    }
                } catch (_: CancellationException) {
                    TranscodeOutcome.Failure(
                        TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."),
                    )
                }
                when (outcome) {
                    is TranscodeOutcome.Success -> {
                        container.outputs.publish(pending, temporary).fold(
                            onSuccess = { outputUri ->
                                container.repository.markCompleted(job.id, outputUri)
                                showCompleted(job.displayName, outputUri)
                            },
                            onFailure = { error ->
                                container.repository.markFailure(
                                    job.id,
                                    TranscodeFailure(FailureCode.IO, "Could not save the converted video.", error.message),
                                )
                            },
                        )
                    }
                    is TranscodeOutcome.Failure -> {
                        container.outputs.delete(pending.uri)
                        container.repository.markFailure(job.id, outcome.failure)
                    }
                }
                temporary.delete()
                currentPending = null
                currentJobId = null
            }
        } finally {
            currentPending?.let { container.outputs.delete(it.uri) }
            currentPending = null
            currentJobId = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun cancelCurrent() {
        container.transcoder.cancel()
        worker?.cancel()
        worker = null
        lifecycleScope.launch {
            currentJobId?.let {
                container.repository.markFailure(
                    it,
                    TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."),
                )
            }
            currentPending?.let { container.outputs.delete(it.uri) }
            currentJobId = null
            currentPending = null
            ServiceCompat.stopForeground(this@ConversionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        currentJobId?.let { id ->
            lifecycleScope.launch {
                container.repository.markFailure(
                    id,
                    TranscodeFailure(
                        FailureCode.ENGINE_ERROR,
                        "Android's daily media-processing time limit was reached. Try again later.",
                    ),
                )
            }
        }
        cancelCurrent()
    }

    private fun startAsForeground(label: String, progress: Int, indeterminate: Boolean) {
        val notification = conversionNotification(label, progress, indeterminate)
        // AndroidX Core 1.18 masks out the API 35 mediaProcessing bit. Asking the
        // framework to use the manifest-declared type avoids silently passing TYPE_NONE.
        startForeground(
            FOREGROUND_NOTIFICATION_ID,
            notification,
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST,
        )
    }

    private fun conversionNotification(label: String, progress: Int, indeterminate: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ConversionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Camera Share Converter")
            .setContentText(label)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .setProgress(100, progress, indeterminate)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun showCompleted(name: String, outputUri: android.net.Uri) {
        val manager = getSystemService(NotificationManager::class.java)
        val open = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(outputUri, "video/mp4")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val share = Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, outputUri)
                clipData = ClipData.newUri(contentResolver, name, outputUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Share video",
        )
        val openPending = PendingIntent.getActivity(
            this,
            completedNotificationId(outputUri),
            open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val sharePending = PendingIntent.getActivity(
            this,
            completedNotificationId(outputUri) xor 0x51A2,
            share,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        manager.notify(
            completedNotificationId(outputUri),
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("Conversion complete")
                .setContentText(name)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .addAction(0, "Open", openPending)
                .addAction(0, "Share", sharePending)
                .build(),
        )
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                "Video conversions",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "Progress for video conversions" },
        )
    }

    companion object {
        const val ACTION_START = "dev.foksa.camerashareconverter.START"
        const val ACTION_CANCEL = "dev.foksa.camerashareconverter.CANCEL"
        private const val CHANNEL_ID = "video_conversions"
    }
}

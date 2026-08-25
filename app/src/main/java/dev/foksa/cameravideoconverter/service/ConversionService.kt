package dev.foksa.cameravideoconverter.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.ClipData
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import dev.foksa.cameravideoconverter.CameraShareApplication
import dev.foksa.cameravideoconverter.MainActivity
import dev.foksa.cameravideoconverter.R
import dev.foksa.cameravideoconverter.data.MediaStoreOutput
import dev.foksa.cameravideoconverter.data.toDomain
import dev.foksa.cameravideoconverter.transcoder.ExportSpec
import dev.foksa.cameravideoconverter.transcoder.FailureCode
import dev.foksa.cameravideoconverter.transcoder.TranscodeFailure
import dev.foksa.cameravideoconverter.transcoder.TranscodeOutcome
import dev.foksa.cameravideoconverter.transcoder.TranscodeRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ConversionService : LifecycleService() {
    private val container get() = (application as CameraShareApplication).container
    private var worker: Job? = null
    private var currentJobId: String? = null
    private var currentPending: MediaStoreOutput.Pending? = null
    private var currentTemporary: File? = null
    private val runCoordinator = ServiceRunCoordinator()
    private var terminalFailure: TranscodeFailure? = null
    private var wakeLock: PowerManager.WakeLock? = null

    private val openAppIntent by lazy {
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
    private val cancelIntent by lazy {
        PendingIntent.getService(
            this,
            1,
            Intent(this, ConversionService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_CANCEL) {
            runCoordinator.onCancel(startId)
            cancelCurrent(TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."))
            return Service.START_NOT_STICKY
        }
        if (runCoordinator.onStart(startId, hasWorker = worker != null)) {
            terminalFailure = null
            startAsForeground("Preparing conversion…", 0, true)
            acquireWakeLock()
            launchWorker(startId)
        }
        return Service.START_NOT_STICKY
    }

    private suspend fun processQueue(processedStartId: Int) {
        val owner = currentCoroutineContext().job
        try {
            container.awaitInitialized()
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
                currentTemporary = temporary
                val request = TranscodeRequest(job.sourceUri.toString(), temporary, probe, ExportSpec.forProbe(probe))
                val outcome = container.transcoder.transcode(request) { progress ->
                    container.repository.updateProgress(job.id, progress.percent)
                    updateForegroundNotification("Converting ${job.displayName}", progress.percent)
                }
                when (outcome) {
                    is TranscodeOutcome.Success -> {
                        container.outputs.publish(pending, temporary).fold(
                            onSuccess = { outputUri ->
                                currentPending = null
                                withContext(NonCancellable) {
                                    container.repository.markCompleted(job.id, outputUri)
                                    currentJobId = null
                                }
                                showCompleted(job.displayName, outputUri)
                            },
                            onFailure = { error ->
                                currentPending = null
                                withContext(NonCancellable) {
                                    container.repository.markFailure(
                                        job.id,
                                        TranscodeFailure(FailureCode.IO, "Could not save the converted video.", error.message),
                                    )
                                    currentJobId = null
                                }
                            },
                        )
                    }
                    is TranscodeOutcome.Failure -> {
                        container.outputs.delete(pending.uri)
                        currentPending = null
                        withContext(NonCancellable) {
                            container.repository.markFailure(job.id, outcome.failure)
                            currentJobId = null
                        }
                    }
                }
                temporary.delete()
                currentTemporary = null
                currentPending = null
                currentJobId = null
            }
        } catch (cancellation: CancellationException) {
            withContext(NonCancellable) {
                currentJobId?.let { id ->
                    container.repository.markFailure(
                        id,
                        terminalFailure ?: TranscodeFailure(FailureCode.CANCELED, "Conversion canceled."),
                    )
                }
            }
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                currentJobId?.let { id ->
                    container.repository.markFailure(
                        id,
                        TranscodeFailure(
                            FailureCode.ENGINE_ERROR,
                            "The conversion service stopped unexpectedly.",
                            error::class.java.simpleName + ": " + error.message.orEmpty(),
                        ),
                    )
                }
            }
        } finally {
            withContext(NonCancellable) {
                currentPending?.let { container.outputs.delete(it.uri) }
                currentTemporary?.delete()
                currentPending = null
                currentTemporary = null
                currentJobId = null
            }
            if (worker === owner) {
                worker = null
                val restartStartId = runCoordinator.takeRestart(processedStartId)
                if (restartStartId != null) {
                    terminalFailure = null
                    startAsForeground("Preparing conversion…", 0, true)
                    acquireWakeLock()
                    launchWorker(restartStartId)
                } else {
                    releaseWakeLock()
                    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    stopSelfResult(runCoordinator.lastStartId)
                    terminalFailure = null
                }
            }
        }
    }

    private fun launchWorker(startId: Int) {
        val launched = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            processQueue(startId)
        }
        worker = launched
        launched.start()
    }

    private fun cancelCurrent(failure: TranscodeFailure) {
        terminalFailure = failure
        container.transcoder.cancel()
        val activeWorker = worker
        if (activeWorker != null) {
            activeWorker.cancel()
        } else {
            currentPending?.let { container.outputs.delete(it.uri) }
            currentTemporary?.delete()
            currentPending = null
            currentTemporary = null
            currentJobId = null
            releaseWakeLock()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelfResult(runCoordinator.lastStartId)
            terminalFailure = null
        }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        cancelCurrent(
            TranscodeFailure(
                FailureCode.ENGINE_ERROR,
                "Android's daily media-processing time limit was reached. Try again later.",
            ),
        )
    }

    private fun startAsForeground(label: String, progress: Int, indeterminate: Boolean) {
        val notification = conversionNotification(label, progress, indeterminate)
        val foregroundType = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        startForeground(
            FOREGROUND_NOTIFICATION_ID,
            notification,
            foregroundType,
        )
    }

    private fun updateForegroundNotification(label: String, progress: Int) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            startAsForeground(label, progress, false)
        } else {
            getSystemService(NotificationManager::class.java).notify(
                FOREGROUND_NOTIFICATION_ID,
                conversionNotification(label, progress, false),
            )
        }
    }

    private fun conversionNotification(label: String, progress: Int, indeterminate: Boolean): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Camera Video Converter")
            .setContentText(label)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(openAppIntent)
            .setProgress(100, progress, indeterminate)
            .addAction(0, "Cancel", cancelIntent)
            .build()
    }

    private fun acquireWakeLock() {
        val lock = wakeLock ?: getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:conversion")
            .apply { setReferenceCounted(false) }
            .also { wakeLock = it }
        if (!lock.isHeld) lock.acquire(WAKE_LOCK_TIMEOUT_MS)
    }

    private fun releaseWakeLock() {
        wakeLock?.takeIf { it.isHeld }?.release()
    }

    override fun onDestroy() {
        releaseWakeLock()
        super.onDestroy()
    }

    private fun showCompleted(name: String, outputUri: Uri) {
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
        const val ACTION_START = "dev.foksa.cameravideoconverter.START"
        const val ACTION_CANCEL = "dev.foksa.cameravideoconverter.CANCEL"
        private const val CHANNEL_ID = "video_conversions"
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1_000L
    }
}

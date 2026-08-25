package dev.foksa.cameravideoconverter.service

import android.app.NotificationManager
import android.net.Uri

internal const val FOREGROUND_NOTIFICATION_ID = 1001

internal fun completedNotificationId(outputUri: Uri): Int = outputUri.hashCode()

internal fun NotificationManager.cancelCompletedNotification(outputUri: Uri) {
    cancel(completedNotificationId(outputUri))
}

internal fun NotificationManager.cancelAllCompletedNotifications() {
    activeNotifications
        .filterNot { it.id == FOREGROUND_NOTIFICATION_ID }
        .forEach { cancel(it.tag, it.id) }
}

package dev.foksa.cameravideoconverter.service

internal class ServiceRunCoordinator {
    var lastStartId: Int = 0
        private set

    private var pendingRestartStartId: Int? = null

    fun onStart(startId: Int, hasWorker: Boolean): Boolean {
        lastStartId = startId
        return if (hasWorker) {
            pendingRestartStartId = startId
            false
        } else {
            true
        }
    }

    fun onCancel(startId: Int) {
        lastStartId = startId
        pendingRestartStartId = null
    }

    fun takeRestart(processedStartId: Int): Int? {
        val restart = pendingRestartStartId?.takeIf { it != processedStartId }
        pendingRestartStartId = null
        return restart
    }
}

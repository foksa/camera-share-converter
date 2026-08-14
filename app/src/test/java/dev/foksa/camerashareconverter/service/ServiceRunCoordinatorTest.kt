package dev.foksa.camerashareconverter.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceRunCoordinatorTest {
    @Test
    fun `start after cancel is relaunched by the cleaning worker`() {
        val coordinator = ServiceRunCoordinator()

        assertTrue(coordinator.onStart(startId = 1, hasWorker = false))
        coordinator.onCancel(startId = 2)
        assertFalse(coordinator.onStart(startId = 3, hasWorker = true))

        assertEquals(3, coordinator.takeRestart(processedStartId = 1))
    }

    @Test
    fun `cancel clears an older pending restart`() {
        val coordinator = ServiceRunCoordinator()

        assertTrue(coordinator.onStart(startId = 1, hasWorker = false))
        assertFalse(coordinator.onStart(startId = 2, hasWorker = true))
        coordinator.onCancel(startId = 3)

        assertNull(coordinator.takeRestart(processedStartId = 1))
    }
}

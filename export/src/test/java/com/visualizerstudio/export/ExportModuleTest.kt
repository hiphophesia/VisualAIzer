package com.visualizerstudio.export

import com.visualizerstudio.model.ExportConfig
import com.visualizerstudio.model.ExportResolution
import com.visualizerstudio.model.ExportSizes
import com.visualizerstudio.model.FormatConfig
import com.visualizerstudio.model.VideoCodecType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ExportModuleTest {

    @Test
    fun exportSizesCoverAllAspectRatiosAt4K() {
        val f169 = FormatConfig(com.visualizerstudio.model.AspectPreset.R16_9)
        val f916 = FormatConfig(com.visualizerstudio.model.AspectPreset.R9_16)
        val f11 = FormatConfig(com.visualizerstudio.model.AspectPreset.R1_1)
        val f45 = FormatConfig(com.visualizerstudio.model.AspectPreset.R4_5)

        assertEquals(3840 to 2160, ExportSizes.sizeFor(f169, ExportResolution.P2160))
        assertEquals(2160 to 3840, ExportSizes.sizeFor(f916, ExportResolution.P2160))
        assertEquals(2160 to 2160, ExportSizes.sizeFor(f11, ExportResolution.P2160))
        val (w45, h45) = ExportSizes.sizeFor(f45, ExportResolution.P2160)
        assertEquals(2160, w45)
        assertTrue(h45 in 2688..2720)
    }

    @Test
    fun bitrateScalesWithResolutionFpsAndCodec() {
        val br1080 = ExportSizes.bitrateFor(1920, 1080, 30, VideoCodecType.H264, 1f)
        val br4k60 = ExportSizes.bitrateFor(3840, 2160, 60, VideoCodecType.H264, 1f)
        val brHevc = ExportSizes.bitrateFor(3840, 2160, 60, VideoCodecType.HEVC, 1f)
        assertTrue(br4k60 > br1080 * 2)
        assertTrue(brHevc < br4k60)
    }

    // ---- T50/A2: límite de muestras pendientes del muxer -----------------

    @Test
    fun pendingBufferAcceptsSamplesUpToLimit() {
        val buf = PendingSampleBuffer(maxSamples = 3, maxBytes = 1_000L)
        buf.checkAndAdd(400)
        buf.checkAndAdd(400)
        buf.checkAndAdd(200)
        assertEquals(3, buf.sampleCount)
        assertEquals(1_000L, buf.totalBytes)
    }

    @Test
    fun pendingBufferFailsOnSampleCountOverflow() {
        val buf = PendingSampleBuffer(maxSamples = 2, maxBytes = 1_000_000L)
        buf.checkAndAdd(100)
        buf.checkAndAdd(100)
        try {
            buf.checkAndAdd(100)
            fail("Debería fallar al superar el número máximo de muestras pendientes")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("límite 2"))
            assertEquals(2, buf.sampleCount) // el intento fallido no suma
        }
    }

    @Test
    fun pendingBufferFailsOnByteOverflow() {
        val buf = PendingSampleBuffer(maxSamples = 1_000, maxBytes = 500L)
        buf.checkAndAdd(400)
        try {
            buf.checkAndAdd(200)
            fail("Debería fallar al superar el máximo de bytes pendientes")
        } catch (e: IllegalStateException) {
            assertEquals(1, buf.sampleCount)
            assertEquals(400L, buf.totalBytes)
        }
    }

    @Test
    fun pendingBufferClearResetsCounts() {
        val buf = PendingSampleBuffer(maxSamples = 1, maxBytes = 100L)
        buf.checkAndAdd(100)
        buf.clear()
        assertEquals(0, buf.sampleCount)
        assertEquals(0L, buf.totalBytes)
        buf.checkAndAdd(100) // tras limpiar vuelve a admitir
    }

    @Test
    fun pendingLimitsAreBoundedAndDocumented() {
        // 256 muestras (~8,5 s de vídeo a 30 fps) y 32 MiB: acotado, no infinito.
        assertEquals(256, MAX_PENDING_SAMPLES)
        assertEquals(32L * 1024L * 1024L, MAX_PENDING_BYTES)
        assertTrue(MAX_PENDING_SAMPLES > 0)
        assertTrue(MAX_PENDING_BYTES > 0)
    }

    // ---- T51/A3: plazo wall-clock del drenaje EOS ------------------------

    @Test
    fun drainDeadlineExpiresOnWallClockNotRetryCount() {
        var now = 1_000L
        val deadline = DrainDeadline(timeoutMs = 15_000L, nowMs = { now })
        assertFalse(deadline.isExpired())
        assertEquals(15_000L, deadline.remainingMs())
        now = 15_999L // 14 999 ms después: aún no caduca
        assertFalse(deadline.isExpired())
        assertEquals(1L, deadline.remainingMs())
        now = 16_000L // justo 15 000 ms después: caduca
        assertTrue(deadline.isExpired())
        assertEquals(0L, deadline.remainingMs())
        now = 100_000L // muy pasado: sigue caducado y el resto no es negativo
        assertTrue(deadline.isExpired())
        assertEquals(0L, deadline.remainingMs())
    }

    @Test
    fun eosDrainTimeoutIsWithinRequiredRange() {
        // T51 pide 10-15 s máximo.
        assertTrue(EOS_DRAIN_TIMEOUT_MS in 10_000L..15_000L)
    }

    // ---- T52/C1: un solo trabajo de exportación a la vez ----------------

    @Test
    fun secondJobIsRejectedWhileFirstIsActive() {
        val first = "test-job-1"
        val second = "test-job-2"
        assertTrue(ExportBus.tryStartJob(first))
        try {
            assertTrue(ExportBus.isBusy)
            assertEquals(first, ExportBus.currentJobId)
            assertFalse(ExportBus.tryStartJob(second))
            assertEquals(first, ExportBus.currentJobId)
        } finally {
            ExportBus.finishJob(first)
        }
        assertFalse(ExportBus.isBusy)
        assertEquals(null, ExportBus.currentJobId)
    }

    @Test
    fun finishJobOnlyReleasesItsOwnJob() {
        val job = "test-job-owner"
        assertTrue(ExportBus.tryStartJob(job))
        try {
            ExportBus.finishJob("test-job-ajeno")
            assertTrue(ExportBus.isBusy) // el turno ajeno no libera
            assertFalse(ExportBus.tryStartJob("test-job-otro"))
        } finally {
            ExportBus.finishJob(job)
        }
        assertFalse(ExportBus.isBusy)
        // Tras liberar, un trabajo nuevo sí puede reclamar el turno.
        assertTrue(ExportBus.tryStartJob("test-job-next"))
        ExportBus.finishJob("test-job-next")
    }

    @Test
    fun cancelOnlyAffectsTheActiveJob() {
        val job = "test-job-cancel"
        assertTrue(ExportBus.tryStartJob(job))
        try {
            ExportBus.requestCancel("test-job-ajeno")
            assertFalse(ExportBus.cancelled.get())
            ExportBus.requestCancel(job)
            assertTrue(ExportBus.cancelled.get())
        } finally {
            ExportBus.finishJob(job)
        }
        // Reclamar un trabajo nuevo resetea el flag de cancelación.
        assertTrue(ExportBus.tryStartJob("test-job-after-cancel"))
        try {
            assertFalse(ExportBus.cancelled.get())
        } finally {
            ExportBus.finishJob("test-job-after-cancel")
        }
    }

    @Test
    fun cancelWithoutIdCancelsTheActiveJob() {
        val job = "test-job-cancel-ui"
        assertTrue(ExportBus.tryStartJob(job))
        try {
            ExportBus.requestCancel()
            assertTrue(ExportBus.cancelled.get())
        } finally {
            ExportBus.finishJob(job)
        }
    }

    @Test
    fun notificationIdsAreStablePerJobAndDistinctAcrossJobs() {
        assertEquals(1698, ExportService.notificationIdFor("job-a"))
        assertEquals(1699, ExportService.notificationIdFor("job-b"))
        assertEquals(
            ExportService.notificationIdFor("job-a"),
            ExportService.notificationIdFor("job-a"),
        )
        assertTrue(ExportService.notificationIdFor("job-a") in 1001..1900)
        assertTrue(ExportService.doneNotificationIdFor("job-a") in 10000..10899)
        assertTrue(
            ExportService.doneNotificationIdFor("job-a") !=
                ExportService.notificationIdFor("job-a")
        )
    }
}

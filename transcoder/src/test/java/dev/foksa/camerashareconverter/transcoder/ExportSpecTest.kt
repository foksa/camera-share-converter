package dev.foksa.camerashareconverter.transcoder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportSpecTest {
    @Test
    fun `four k landscape is reduced to 1080p`() {
        val spec = ExportSpec.forProbe(probe(width = 3840, height = 2160))

        assertEquals(1920, spec.width)
        assertEquals(1080, spec.height)
    }

    @Test
    fun `smaller sources are never enlarged`() {
        val spec = ExportSpec.forProbe(probe(width = 1280, height = 720))

        assertEquals(1280, spec.width)
        assertEquals(720, spec.height)
    }

    @Test
    fun `portrait dimensions remain portrait and even`() {
        val spec = ExportSpec.forProbe(probe(width = 2160, height = 3840))

        assertEquals(608, spec.width)
        assertEquals(1080, spec.height)
        assertEquals(0, spec.width % 2)
        assertEquals(0, spec.height % 2)
    }

    @Test
    fun `high frame rates are halved without changing duration`() {
        assertEquals(50.0, ExportSpec.forProbe(probe(frameRate = 100.0)).frameRate, 0.001)
        assertEquals(60.0, ExportSpec.forProbe(probe(frameRate = 120.0)).frameRate, 0.001)
        assertEquals(59.94, ExportSpec.forProbe(probe(frameRate = 119.88)).frameRate, 0.001)
    }

    @Test
    fun `bitrate switches immediately above thirty fps`() {
        assertEquals(10_000_000, ExportSpec.forProbe(probe(frameRate = 30.0)).videoBitrate)
        assertEquals(15_000_000, ExportSpec.forProbe(probe(frameRate = 30.01)).videoBitrate)
    }

    @Test
    fun `compatible shortcut requires verified eight bit 420 and shareable audio`() {
        assertTrue(probe().isAlreadyCompatible())
        assertFalse(probe(bitDepth = null).isAlreadyCompatible())
        assertFalse(probe(chroma = ChromaSampling.UNKNOWN).isAlreadyCompatible())
        assertFalse(probe(transfer = TransferCharacteristic.UNKNOWN).isAlreadyCompatible())
        assertFalse(probe(audioCodec = "pcm_s24le").isAlreadyCompatible())
        assertFalse(probe(audioSampleRate = 44_100).isAlreadyCompatible())
    }

    @Test
    fun `hdr log encryption and other codecs are rejected`() {
        assertTrue(probe(transfer = TransferCharacteristic.HLG).rejectionReason!!.contains("HLG"))
        assertTrue(probe(transfer = TransferCharacteristic.PQ).rejectionReason!!.contains("HDR10"))
        assertTrue(probe(transfer = TransferCharacteristic.LOG).rejectionReason!!.contains("Log"))
        assertTrue(probe(transfer = TransferCharacteristic.BT2020_SDR).rejectionReason!!.contains("BT.2020"))
        assertTrue(probe(transfer = TransferCharacteristic.UNVERIFIED).rejectionReason!!.contains("verify"))
        assertTrue(probe(encrypted = true).rejectionReason!!.contains("Encrypted"))
        assertTrue(probe(codec = VideoCodec.OTHER).rejectionReason!!.contains("H.264"))
    }

    @Test
    fun `estimate includes fixed video and audio rates plus muxing margin`() {
        val source = probe(durationMs = 10_000)
        val expected = (((10_000_000L + 192_000L) * 10L / 8L) * 1.08).toLong()

        assertEquals(expected, source.estimatedOutputBytes())
    }

    private fun probe(
        width: Int = 1920,
        height: Int = 1080,
        frameRate: Double = 30.0,
        durationMs: Long = 10_000,
        bitDepth: Int? = 8,
        chroma: ChromaSampling = ChromaSampling.YUV420,
        transfer: TransferCharacteristic = TransferCharacteristic.BT709,
        encrypted: Boolean = false,
        codec: VideoCodec = VideoCodec.H264,
        audioCodec: String? = "aac",
        audioSampleRate: Int? = 48_000,
    ) = MediaProbe(
        codec = codec,
        codecLabel = codec.name,
        profileLabel = "test",
        width = width,
        height = height,
        rotationDegrees = 0,
        frameRate = frameRate,
        durationMs = durationMs,
        bitDepth = bitDepth,
        chromaSampling = chroma,
        transfer = transfer,
        encrypted = encrypted,
        audioCodec = audioCodec,
        audioChannels = if (audioCodec == null) null else 2,
        audioSampleRate = audioSampleRate,
        creationTimeEpochMs = null,
        sourceBitrate = null,
    )
}

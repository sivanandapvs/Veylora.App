package com.tmplayer.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.tmplayer.data.StartFailures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Verifies Stage D/E player safeguards: all [NightModeLevel] presets in [VolumeBoostProcessor]
 * (gain staging, dynamic range squeeze, noise-floor fade, and soft [VolumeBoostProcessor.PEAK_CEILING]
 * limiting), legacy boolean sync, TDLib [StartFailures] classification, and [FileDatacenter] decoding.
 */
class NightModeLevelsAndRouterTest {

    @Test
    fun `night mode level presets scale gain, compression ratio, and noise floor cleanly`() {
        assertEquals(1.0f, VolumeBoostProcessor.targetGain(boost = false, level = NightModeLevel.Off), 1e-4f)
        assertTrue(
            VolumeBoostProcessor.targetGain(boost = false, level = NightModeLevel.Light) <
                VolumeBoostProcessor.targetGain(boost = false, level = NightModeLevel.Medium),
        )
        assertTrue(
            VolumeBoostProcessor.targetGain(boost = false, level = NightModeLevel.Medium) <
                VolumeBoostProcessor.targetGain(boost = false, level = NightModeLevel.Strong),
        )

        // Quiet dialogue (~ -30 dBFS = 0.0316f) gets progressively lifted across Light -> Medium -> Strong.
        val quietDialogue = 0.0316f
        val offOut = VolumeBoostProcessor.settledOutput(quietDialogue, boost = false, level = NightModeLevel.Off)
        val lightOut = VolumeBoostProcessor.settledOutput(quietDialogue, boost = false, level = NightModeLevel.Light)
        val medOut = VolumeBoostProcessor.settledOutput(quietDialogue, boost = false, level = NightModeLevel.Medium)
        val strongOut = VolumeBoostProcessor.settledOutput(quietDialogue, boost = false, level = NightModeLevel.Strong)
        assertEquals(quietDialogue, offOut, 1e-4f)
        assertTrue("Light should lift dialogue above Off", lightOut > offOut)
        assertTrue("Medium should lift dialogue above Light", medOut > lightOut)
        assertTrue("Strong should lift dialogue above Medium", strongOut > medOut)

        // Very quiet noise floor (~ -66 dBFS = 0.0005f) must not be amplified into hiss.
        val nearSilence = 0.0005f
        assertEquals(
            nearSilence,
            VolumeBoostProcessor.settledOutput(nearSilence, boost = false, level = NightModeLevel.Strong),
            1e-5f,
        )

        // Full-scale peak stays bounded at or below PEAK_CEILING even with Boost + Strong Night Mode.
        val clampedPeak = VolumeBoostProcessor.settledOutput(1.0f, boost = true, level = NightModeLevel.Strong)
        assertTrue("Peak output $clampedPeak must stay <= PEAK_CEILING", clampedPeak <= VolumeBoostProcessor.PEAK_CEILING + 1e-4f)
    }

    @Test
    fun `volume boost processor processes PCM frames across all night mode levels without clipping`() {
        val processor = VolumeBoostProcessor().apply {
            level = false
            nightLevel = NightModeLevel.Strong
            configure(AudioProcessor.AudioFormat(48_000, 1, C.ENCODING_PCM_16BIT))
            flush()
        }

        // Feed ~120 ms of full-scale square/sine frames so ramp settles, checking no sample overflows 32767.
        val frames = 6_000
        val input = ByteBuffer.allocateDirect(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sample = if (i % 40 < 20) 32_767 else -32_767
            input.putShort(sample.toShort())
        }
        input.flip()

        processor.queueInput(input)
        val output = processor.getOutput().order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(frames * 2, output.remaining())

        val tailStart = (frames - 256) * 2
        var maxTailSample = 0
        for (i in 0 until frames) {
            val s = abs(output.getShort(i * 2).toInt())
            assertTrue("Sample $s must never wrap or clip past Short.MAX_VALUE", s <= 32_767)
            if (i * 2 >= tailStart) maxTailSample = maxOf(maxTailSample, s)
        }
        val expectedMax = (VolumeBoostProcessor.PEAK_CEILING * 32_768f).roundToInt() + 128
        assertTrue("Settled Strong Night peak $maxTailSample should be compressed below $expectedMax", maxTailSample <= expectedMax)
    }

    @Test
    fun `legacy night boolean and stored settings parse consistently`() {
        val processor = VolumeBoostProcessor()
        assertFalse(processor.night)
        processor.night = true
        assertEquals(NightModeLevel.Medium, processor.nightLevel)
        assertTrue(processor.night)
        processor.night = false
        assertEquals(NightModeLevel.Off, processor.nightLevel)

        assertEquals(NightModeLevel.Strong, NightModeLevel.parse("strong", legacyEnabled = false))
        assertEquals(NightModeLevel.Medium, NightModeLevel.parse(null, legacyEnabled = true))
        assertEquals(NightModeLevel.Off, NightModeLevel.parse(null, legacyEnabled = false))
    }

    @Test
    fun `TDLib start failure classifier and file datacenter decoder handle edge cases`() {
        assertEquals(
            StartFailures.Kind.Blocked,
            StartFailures.kind("Blocked by Windows Smart App Control (0x800711c7)"),
        )
        assertEquals(
            StartFailures.Kind.SystemTooOld,
            StartFailures.kind("version `GLIBC_2.34' not found"),
        )
        val folderMsg = "Can't init database directory \"D:\\Veylora\\tdlib\""
        assertEquals(StartFailures.Kind.FolderUnusable, StartFailures.kind(folderMsg))
        assertEquals("D:\\Veylora\\tdlib", StartFailures.folder(folderMsg))
        assertEquals(StartFailures.Kind.Other, StartFailures.kind("Unexpected network timeout"))

        // Malformed or blank remote IDs return null rather than throwing.
        assertNull(FileDatacenter.of(null))
        assertNull(FileDatacenter.of(""))
        assertNull(FileDatacenter.of("short"))
        assertNull(FileDatacenter.of("not!valid!base64url!"))
    }
}

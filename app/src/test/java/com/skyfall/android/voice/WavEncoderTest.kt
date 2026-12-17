package com.skyfall.android.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class WavEncoderTest {

    @Test
    fun encodesValid44ByteRiffWaveHeaderAndPcmPayload() {
        val pcm = byteArrayOf(0x01, 0x00, 0xFF.toByte(), 0x7F, 0x00, 0x80.toByte())
        val wav = WavEncoder.pcm16ToWav(pcm, sampleRate = 16_000, channels = 1)

        assertEquals(WavEncoder.HEADER_SIZE_BYTES + pcm.size, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), StandardCharsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), StandardCharsets.US_ASCII))
        assertEquals("fmt ", String(wav.copyOfRange(12, 16), StandardCharsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), StandardCharsets.US_ASCII))
        assertEquals(pcm.toList(), wav.copyOfRange(44, wav.size).toList())
    }

    @Test
    fun computesRmsLevelForSilenceAndLoudSignal() {
        val silence = ByteArray(160)
        assertEquals(0.0, WavEncoder.rmsLevel(silence), 1e-6)

        // Constant half-scale sample (16384 = 0x4000 little endian) -> RMS ~ 0.5
        val loud = ByteArray(160)
        var i = 0
        while (i < loud.size) {
            loud[i] = 0x00
            loud[i + 1] = 0x40
            i += 2
        }
        val rms = WavEncoder.rmsLevel(loud)
        assertTrue("Expected RMS > 0.45 but got $rms", rms > 0.45)
    }
}

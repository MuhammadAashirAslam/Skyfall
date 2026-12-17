package com.skyfall.android.voice

import kotlin.math.sqrt

/**
 * Pure-JVM PCM16LE <-> RIFF/WAVE encoding and normalized RMS amplitude helpers.
 */
object WavEncoder {

    const val HEADER_SIZE_BYTES = 44

    fun pcm16ToWav(
        pcmBytes: ByteArray,
        sampleRate: Int = 16_000,
        channels: Int = 1,
    ): ByteArray {
        val bitsPerSample = 16
        val byteRate = sampleRate * channels * (bitsPerSample / 8)
        val blockAlign = channels * (bitsPerSample / 8)
        val dataSize = pcmBytes.size
        val riffChunkSize = 36 + dataSize

        val out = ByteArray(HEADER_SIZE_BYTES + dataSize)
        // "RIFF"
        out[0] = 'R'.code.toByte()
        out[1] = 'I'.code.toByte()
        out[2] = 'F'.code.toByte()
        out[3] = 'F'.code.toByte()
        writeIntLE(out, 4, riffChunkSize)
        // "WAVE"
        out[8] = 'W'.code.toByte()
        out[9] = 'A'.code.toByte()
        out[10] = 'V'.code.toByte()
        out[11] = 'E'.code.toByte()
        // "fmt "
        out[12] = 'f'.code.toByte()
        out[13] = 'm'.code.toByte()
        out[14] = 't'.code.toByte()
        out[15] = ' '.code.toByte()
        writeIntLE(out, 16, 16) // PCM subchunk size
        writeShortLE(out, 20, 1) // AudioFormat = 1 (PCM)
        writeShortLE(out, 22, channels)
        writeIntLE(out, 24, sampleRate)
        writeIntLE(out, 28, byteRate)
        writeShortLE(out, 32, blockAlign)
        writeShortLE(out, 34, bitsPerSample)
        // "data"
        out[36] = 'd'.code.toByte()
        out[37] = 'a'.code.toByte()
        out[38] = 't'.code.toByte()
        out[39] = 'a'.code.toByte()
        writeIntLE(out, 40, dataSize)

        if (dataSize > 0) {
            pcmBytes.copyInto(out, destinationOffset = HEADER_SIZE_BYTES)
        }
        return out
    }

    fun rmsLevel(pcmBytes: ByteArray, length: Int = pcmBytes.size): Double {
        val usable = length.coerceIn(0, pcmBytes.size)
        val sampleCount = usable / 2
        if (sampleCount <= 0) return 0.0
        var sumSq = 0.0
        var i = 0
        while (i + 1 < usable) {
            val lo = pcmBytes[i].toInt() and 0xFF
            val hi = pcmBytes[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val norm = sample / 32768.0
            sumSq += norm * norm
            i += 2
        }
        return sqrt(sumSq / sampleCount).coerceIn(0.0, 1.0)
    }

    private fun writeIntLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        dst[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        dst[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun writeShortLE(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xFF).toByte()
        dst[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }
}

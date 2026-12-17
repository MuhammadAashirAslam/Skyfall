package com.skyfall.android.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Direct 16 kHz mono PCM16LE recorder with adaptive noise-floor VAD and WAV Base64 encoding,
 * bypassing Android SpeechRecognizer when Gemini Native Audio mode is active.
 */
class NativeAudioRecorder(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val recordingFlag = AtomicBoolean(false)
    private val finishEarlyFlag = AtomicBoolean(false)
    private val cancelFlag = AtomicBoolean(false)

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeRecord: AudioRecord? = null

    val isRecording: Boolean
        get() = recordingFlag.get()

    fun start(
        onSpeechDetected: () -> Unit,
        onAudioCaptured: (String) -> Unit,
        onCancelled: () -> Unit,
    ) {
        stopAndReset()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            onCancelled()
            return
        }

        finishEarlyFlag.set(false)
        cancelFlag.set(false)
        recordingFlag.set(true)

        activeJob = scope.launch {
            var audioRecord: AudioRecord? = null
            var capturedWavB64: String? = null
            try {
                audioRecord = createAudioRecord()
                activeRecord = audioRecord
                audioRecord.startRecording()
                if (audioRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                    throw IllegalStateException("AudioRecord failed to start recording")
                }

                val chunkBuf = ByteArray(CHUNK_BYTES)
                val preRoll = ArrayDeque<ByteArray>(PRE_ROLL_CHUNKS + 1)
                val pcmOut = ByteArrayOutputStream(SAMPLE_RATE * 2 * 4)

                val startMs = System.currentTimeMillis()
                var speechStarted = false
                var speechStartMs = 0L
                var lastSpeechMs = 0L
                var noiseSum = 0.0
                var noiseSamples = 0
                var noiseFloor = DEFAULT_NOISE_FLOOR

                while (isActive && !cancelFlag.get()) {
                    val read = audioRecord.read(chunkBuf, 0, chunkBuf.size, AudioRecord.READ_BLOCKING)
                    if (read < 0) break
                    if (read == 0) continue

                    val now = System.currentTimeMillis()
                    val frame = chunkBuf.copyOf(read)
                    val rms = WavEncoder.rmsLevel(frame, read)

                    if (!speechStarted) {
                        if (now - startMs <= NOISE_CAL_MS) {
                            noiseSum += rms
                            noiseSamples++
                            noiseFloor = (noiseSum / noiseSamples).coerceIn(MIN_NOISE_FLOOR, MAX_NOISE_FLOOR)
                        }
                        if (preRoll.size >= PRE_ROLL_CHUNKS) {
                            preRoll.removeFirst()
                        }
                        preRoll.addLast(frame)

                        val threshold = maxOf(noiseFloor * SPEECH_MULTIPLIER, MIN_SPEECH_RMS)
                        if (rms >= threshold && now - startMs >= WARMUP_MS) {
                            speechStarted = true
                            speechStartMs = now
                            lastSpeechMs = now
                            for (buffered in preRoll) {
                                pcmOut.write(buffered)
                            }
                            preRoll.clear()
                            onSpeechDetected()
                        } else if (finishEarlyFlag.get() || now - startMs >= NO_SPEECH_TIMEOUT_MS) {
                            break
                        }
                    } else {
                        pcmOut.write(frame)
                        val holdThreshold = maxOf(noiseFloor * 1.8, MIN_SPEECH_RMS * 0.85)
                        if (rms >= holdThreshold) {
                            lastSpeechMs = now
                        }
                        val silentMs = now - lastSpeechMs
                        val activeMs = now - speechStartMs
                        if (finishEarlyFlag.get() ||
                            silentMs >= SILENCE_STOP_MS ||
                            activeMs >= MAX_CAPTURE_MS
                        ) {
                            break
                        }
                    }
                }

                if (!cancelFlag.get() && speechStarted && pcmOut.size() >= MIN_AUDIO_BYTES) {
                    val wavBytes = WavEncoder.pcm16ToWav(
                        pcmBytes = pcmOut.toByteArray(),
                        sampleRate = SAMPLE_RATE,
                        channels = 1,
                    )
                    capturedWavB64 = Base64.getEncoder().encodeToString(wavBytes)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "Native audio capture failed", e)
            } finally {
                recordingFlag.set(false)
                activeRecord = null
                try {
                    audioRecord?.stop()
                } catch (_: Exception) {
                }
                try {
                    audioRecord?.release()
                } catch (_: Exception) {
                }
            }

            if (capturedWavB64 != null && !cancelFlag.get()) {
                onAudioCaptured(capturedWavB64)
            } else if (!cancelFlag.get()) {
                onCancelled()
            }
        }
    }

    fun finishEarly() {
        if (recordingFlag.get()) {
            finishEarlyFlag.set(true)
        }
    }

    fun cancel() {
        stopAndReset()
    }

    private fun stopAndReset() {
        recordingFlag.set(false)
        cancelFlag.set(true)
        finishEarlyFlag.set(false)
        try {
            activeRecord?.stop()
        } catch (_: Exception) {
        }
        activeJob?.cancel()
        activeJob = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val safeMin = if (minBuf > 0) minBuf else CHUNK_BYTES * 4
        val bufferSize = maxOf(safeMin * 2, CHUNK_BYTES * 4)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("Unable to initialize AudioRecord")
        }
        return record
    }

    companion object {
        private const val TAG = "SkyfallNativeAudio"
        const val SAMPLE_RATE = 16_000
        private const val CHUNK_BYTES = 1_600 // 50 ms of 16 kHz mono PCM16LE
        private const val PRE_ROLL_CHUNKS = 8 // 400 ms pre-roll so initial syllables are preserved
        private const val NOISE_CAL_MS = 180L
        private const val WARMUP_MS = 80L
        private const val NO_SPEECH_TIMEOUT_MS = 4_500L
        private const val SILENCE_STOP_MS = 750L
        private const val MAX_CAPTURE_MS = 15_000L
        private const val MIN_AUDIO_BYTES = (SAMPLE_RATE * 2 * 250) / 1_000 // 250 ms
        private const val DEFAULT_NOISE_FLOOR = 0.015
        private const val MIN_NOISE_FLOOR = 0.012
        private const val MAX_NOISE_FLOOR = 0.06
        private const val SPEECH_MULTIPLIER = 2.4
        private const val MIN_SPEECH_RMS = 0.022
    }
}

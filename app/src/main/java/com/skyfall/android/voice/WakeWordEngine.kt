package com.skyfall.android.voice

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.AgentUiState
import com.skyfall.android.core.ServiceBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale

/**
 * Silent, battery-friendly wake-word detector for "Hey Skyfall":
 * 1) Runs ONLY while the screen is interactive (zero drain when screen is off).
 * 2) Automatically backs off whenever media/video/calls are active (zero audio corruption).
 * 3) Pauses whenever Skyfall is not IDLE (zero mic contention).
 * 4) Keeps a 1.0 s circular PCM16LE pre-roll buffer behind a local RMS energy gate and streams
 *    buffered + live audio into an API 33+ on-device SpeechRecognizer via EXTRA_AUDIO_SOURCE pipe
 *    so Android never plays start/stop chimes or steals audio focus.
 */
class WakeWordEngine(
    private val context: Context,
    private val uiState: StateFlow<AgentUiState>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    @Volatile
    private var enabled: Boolean = false

    @Volatile
    private var screenInteractive: Boolean = powerManager?.isInteractive ?: true

    @Volatile
    private var currentPhase: AgentPhase = uiState.value.phase

    private var receiverRegistered = false
    private var watchJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    screenInteractive = true
                    reevaluate()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    screenInteractive = false
                    reevaluate()
                }
            }
        }
    }

    init {
        registerScreenReceiver()
        scope.launch {
            uiState.map { it.phase }
                .distinctUntilChanged()
                .collect { phase ->
                    currentPhase = phase
                    reevaluate()
                }
        }
    }

    fun setEnabled(enable: Boolean) {
        if (enabled == enable) return
        enabled = enable
        Log.i(TAG, "WakeWord enabled=$enable")
        reevaluate()
    }

    fun refresh() {
        screenInteractive = powerManager?.isInteractive ?: true
        reevaluate()
    }

    fun destroy() {
        enabled = false
        watchJob?.cancel()
        watchJob = null
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(screenReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
    }

    private fun registerScreenReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
        }
        try {
            context.registerReceiver(screenReceiver, filter)
            receiverRegistered = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register screen receiver", e)
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    private fun isOnDevicePipeSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    private fun isAudioBusy(): Boolean {
        val am = audioManager ?: return false
        return am.isMusicActive || am.mode != AudioManager.MODE_NORMAL
    }

    @Synchronized
    private fun reevaluate() {
        val shouldRun = enabled &&
            screenInteractive &&
            currentPhase == AgentPhase.IDLE &&
            hasMicPermission() &&
            isOnDevicePipeSupported()

        if (!shouldRun) {
            if (enabled &&
                screenInteractive &&
                currentPhase == AgentPhase.IDLE &&
                hasMicPermission() &&
                !isOnDevicePipeSupported()
            ) {
                Log.w(TAG, "On-device pipe SpeechRecognizer unavailable (SDK=${Build.VERSION.SDK_INT}); wake word dormant")
            }
            watchJob?.cancel()
            watchJob = null
            return
        }

        if (watchJob?.isActive == true) return
        watchJob = scope.launch {
            delay(RESUME_SETTLE_MS)
            runWatchLoop()
        }
    }

    @SuppressLint("NewApi")
    private suspend fun runWatchLoop() {
        while (currentCoroutineContext().isActive &&
            enabled &&
            screenInteractive &&
            currentPhase == AgentPhase.IDLE &&
            hasMicPermission()
        ) {
            if (isAudioBusy()) {
                delay(MEDIA_BACKOFF_MS)
                continue
            }

            when (val result = runVadAndPipeCycle()) {
                is CycleResult.Matched -> {
                    Log.i(TAG, "Wake matched; trailing='${result.trailingCommand}'")
                    // Brief pause so OPPO's audio HAL finishes releasing AudioRecord before VoiceController opens mic.
                    delay(120L)
                    if (result.trailingCommand.isNotBlank()) {
                        ServiceBridge.onSubmitVoiceOrText?.invoke(result.trailingCommand)
                    } else {
                        ServiceBridge.onStartListeningRequest?.invoke()
                    }
                    delay(1200L)
                }
                is CycleResult.NoWake -> {
                    delay(POST_NO_WAKE_COOLDOWN_MS)
                }
                is CycleResult.PausedForMedia -> {
                    delay(MEDIA_BACKOFF_MS)
                }
                is CycleResult.Error -> {
                    delay(ERROR_COOLDOWN_MS)
                }
            }
        }
    }

    private sealed interface CycleResult {
        data class Matched(val trailingCommand: String) : CycleResult
        data object NoWake : CycleResult
        data object PausedForMedia : CycleResult
        data object Error : CycleResult
    }

    @SuppressLint("MissingPermission")
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun runVadAndPipeCycle(): CycleResult = withContext(Dispatchers.IO) {
        if (!hasMicPermission() || isAudioBusy()) return@withContext CycleResult.PausedForMedia

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(FRAME_BYTES * 4)

        var record: AudioRecord? = null
        var readFd: ParcelFileDescriptor? = null
        var writeFd: ParcelFileDescriptor? = null
        var recognizer: SpeechRecognizer? = null

        try {
            record = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                minBuf,
            )
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                Log.w(TAG, "AudioRecord failed to initialize")
                return@withContext CycleResult.Error
            }
            record.startRecording()

            val preRoll = PreRollRingBuffer(PRE_ROLL_BYTES)
            val shortBuf = ShortArray(FRAME_SAMPLES)
            val byteBuf = ByteArray(FRAME_BYTES)
            var consecutiveHits = 0
            var triggered = false

            while (currentCoroutineContext().isActive &&
                enabled &&
                screenInteractive &&
                currentPhase == AgentPhase.IDLE
            ) {
                if (isAudioBusy()) {
                    return@withContext CycleResult.PausedForMedia
                }
                val read = record.read(shortBuf, 0, shortBuf.size)
                if (read < 0) {
                    return@withContext CycleResult.Error
                }
                if (read == 0) continue

                shortsToLittleEndianBytes(shortBuf, read, byteBuf)
                preRoll.write(byteBuf, 0, read * 2)

                val rms = WakeWordMatcher.computeRms(shortBuf, read)
                if (rms >= SPEECH_RMS_THRESHOLD) {
                    consecutiveHits++
                    if (consecutiveHits >= REQUIRED_CONSECUTIVE_FRAMES) {
                        Log.i(TAG, "VAD triggered (rms=${rms.toInt()}); opening silent on-device pipe")
                        triggered = true
                        break
                    }
                } else {
                    consecutiveHits = 0
                }
            }

            if (!triggered) {
                return@withContext CycleResult.NoWake
            }

            val pipe = ParcelFileDescriptor.createPipe()
            readFd = pipe[0]
            writeFd = pipe[1]

            val recognitionDeferred = CompletableDeferred<CycleResult>()
            var wakeMatchedInPartial = false
            var bestPartialTrailing = ""

            withContext(Dispatchers.Main) {
                val sr = try {
                    SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                } catch (e: Exception) {
                    Log.w(TAG, "createOnDeviceSpeechRecognizer failed", e)
                    recognitionDeferred.complete(CycleResult.Error)
                    return@withContext
                }
                recognizer = sr

                sr.setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) = Unit
                    override fun onBeginningOfSpeech() = Unit
                    override fun onRmsChanged(rmsdB: Float) = Unit
                    override fun onBufferReceived(buffer: ByteArray?) = Unit
                    override fun onEndOfSpeech() = Unit

                    override fun onPartialResults(partialResults: Bundle?) {
                        val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        for (candidate in matches) {
                            val hit = WakeWordMatcher.match(candidate)
                            if (hit != null) {
                                Log.i(TAG, "Partial wake hit: '$candidate'")
                                wakeMatchedInPartial = true
                                bestPartialTrailing = hit.trailingCommand
                                // Wait for final onResults or trailing silence before handing off, and
                                // DO NOT flip AgentPhase to LISTENING yet or reevaluate() cancels watchJob!
                                return
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                        Log.i(TAG, "Final wake candidates=${matches.take(2)}")
                        for (candidate in matches) {
                            val hit = WakeWordMatcher.match(candidate)
                            if (hit != null) {
                                recognitionDeferred.complete(CycleResult.Matched(hit.trailingCommand))
                                return
                            }
                        }
                        if (wakeMatchedInPartial) {
                            recognitionDeferred.complete(CycleResult.Matched(bestPartialTrailing))
                        } else {
                            recognitionDeferred.complete(CycleResult.NoWake)
                        }
                    }

                    override fun onError(error: Int) {
                        Log.i(TAG, "On-device pipe error=$error")
                        if (wakeMatchedInPartial) {
                            recognitionDeferred.complete(CycleResult.Matched(bestPartialTrailing))
                            return
                        }
                        val res = when (error) {
                            SpeechRecognizer.ERROR_NO_MATCH,
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> CycleResult.NoWake
                            else -> CycleResult.Error
                        }
                        recognitionDeferred.complete(res)
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) = Unit
                })

                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(
                        RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                        RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                    )
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                }

                try {
                    sr.startListening(intent)
                } catch (e: Exception) {
                    Log.w(TAG, "On-device startListening failed", e)
                    recognitionDeferred.complete(CycleResult.Error)
                }
            }

            // Stream 1.0 s pre-roll + live frames into writeFd until wake hits, silence, media, or timeout.
            ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                writeFd = null // owned by AutoCloseOutputStream now
                val snapshot = preRoll.snapshot()
                if (snapshot.isNotEmpty()) {
                    out.write(snapshot)
                }

                val burstStart = System.currentTimeMillis()
                var lastVoiceMs = burstStart
                while (currentCoroutineContext().isActive &&
                    enabled &&
                    screenInteractive &&
                    currentPhase == AgentPhase.IDLE &&
                    !recognitionDeferred.isCompleted
                ) {
                    if (isAudioBusy()) {
                        return@withContext CycleResult.PausedForMedia
                    }
                    val now = System.currentTimeMillis()
                    if (now - burstStart >= MAX_PIPE_STREAM_MS) break
                    if (now - lastVoiceMs >= POST_SPEECH_SILENCE_MS) break

                    val read = record.read(shortBuf, 0, shortBuf.size)
                    if (read < 0) break
                    if (read == 0) continue

                    val rms = WakeWordMatcher.computeRms(shortBuf, read)
                    if (rms >= SPEECH_RMS_THRESHOLD) {
                        lastVoiceMs = now
                    }
                    shortsToLittleEndianBytes(shortBuf, read, byteBuf)
                    out.write(byteBuf, 0, read * 2)
                }
                out.flush()
            }

            val outcome = withTimeoutOrNull(RECOGNIZER_FINALIZE_TIMEOUT_MS) {
                recognitionDeferred.await()
            }
            if (outcome == null && wakeMatchedInPartial) {
                CycleResult.Matched(bestPartialTrailing)
            } else {
                outcome ?: CycleResult.NoWake
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IOException) {
            Log.w(TAG, "Pipe stream IO exception", e)
            CycleResult.NoWake
        } catch (e: Exception) {
            Log.w(TAG, "Wake cycle failed", e)
            CycleResult.Error
        } finally {
            try {
                record?.stop()
            } catch (_: Exception) {
            }
            try {
                record?.release()
            } catch (_: Exception) {
            }
            try {
                writeFd?.close()
            } catch (_: Exception) {
            }
            try {
                readFd?.close()
            } catch (_: Exception) {
            }
            val srToDestroy = recognizer
            if (srToDestroy != null) {
                withContext(NonCancellable + Dispatchers.Main) {
                    try {
                        srToDestroy.cancel()
                    } catch (_: Exception) {
                    }
                    try {
                        srToDestroy.destroy()
                    } catch (_: Exception) {
                    }
                }
            }
        }
    }

    private fun shortsToLittleEndianBytes(src: ShortArray, count: Int, dst: ByteArray) {
        for (i in 0 until count) {
            val s = src[i].toInt()
            dst[i * 2] = (s and 0xFF).toByte()
            dst[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
        }
    }

    private class PreRollRingBuffer(private val capacity: Int) {
        private val data = ByteArray(capacity)
        private var writePos = 0
        private var filled = 0

        fun write(src: ByteArray, offset: Int, len: Int) {
            if (len <= 0) return
            if (len >= capacity) {
                System.arraycopy(src, offset + len - capacity, data, 0, capacity)
                writePos = 0
                filled = capacity
                return
            }
            val firstPart = minOf(len, capacity - writePos)
            System.arraycopy(src, offset, data, writePos, firstPart)
            val secondPart = len - firstPart
            if (secondPart > 0) {
                System.arraycopy(src, offset + firstPart, data, 0, secondPart)
            }
            writePos = (writePos + len) % capacity
            filled = minOf(capacity, filled + len)
        }

        fun snapshot(): ByteArray {
            if (filled == 0) return ByteArray(0)
            val out = ByteArray(filled)
            if (filled < capacity) {
                System.arraycopy(data, 0, out, 0, filled)
            } else {
                val tail = capacity - writePos
                System.arraycopy(data, writePos, out, 0, tail)
                if (writePos > 0) {
                    System.arraycopy(data, 0, out, tail, writePos)
                }
            }
            return out
        }
    }

    private companion object {
        const val TAG = "SkyfallWakeWord"
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = 1024 // 64 ms per frame
        const val FRAME_BYTES = FRAME_SAMPLES * 2
        const val PRE_ROLL_BYTES = SAMPLE_RATE * 2 // 1.0 s = 32,000 bytes
        const val SPEECH_RMS_THRESHOLD = 550.0
        const val REQUIRED_CONSECUTIVE_FRAMES = 2
        const val RESUME_SETTLE_MS = 1_200L
        const val POST_NO_WAKE_COOLDOWN_MS = 350L
        const val MEDIA_BACKOFF_MS = 1_500L
        const val ERROR_COOLDOWN_MS = 2_000L
        const val MAX_PIPE_STREAM_MS = 4_000L
        const val POST_SPEECH_SILENCE_MS = 850L
        const val RECOGNIZER_FINALIZE_TIMEOUT_MS = 1_500L
    }
}

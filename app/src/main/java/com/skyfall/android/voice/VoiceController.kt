package com.skyfall.android.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import androidx.core.content.ContextCompat
import com.skyfall.android.brain.AgentCoordinator
import com.skyfall.android.brain.GeminiTtsClient
import com.skyfall.android.brain.GeminiTtsProtocol
import com.skyfall.android.core.ServiceBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.Locale

data class VoiceRuntimeConfig(
    val directGeminiAudio: Boolean = false,
    val geminiApiKey: String = "",
    val voiceName: String = "Zephyr",
    val isConfirming: Boolean = false,
)

/**
 * Coordinates voice input (Direct Gemini Native Audio VAD or fallback Android SpeechRecognizer)
 * and voice output (Gemini Native 24 kHz TTS with Google Neural Android TTS fallback).
 */
class VoiceController(
    private val context: Context,
    httpClient: OkHttpClient = AgentCoordinator.defaultHttpClient(),
    private val runtimeConfigProvider: () -> VoiceRuntimeConfig = { VoiceRuntimeConfig() },
) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val voiceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nativeRecorder = NativeAudioRecorder(context)
    private val ttsClient = GeminiTtsClient(httpClient)

    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingUtterance: String? = null

    @Volatile
    private var ttsJob: Job? = null

    @Volatile
    private var activeTtsTrack: AudioTrack? = null

    @Volatile
    private var isListening = false

    private val timeoutRunnable = Runnable {
        if (isListening) {
            Log.w(TAG, "Listening safety timeout reached; cancelling")
            cancelListening()
        }
    }

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

    fun startListening() {
        runOnMain {
            if (!hasMicPermission()) {
                Log.w(TAG, "RECORD_AUDIO permission not granted")
                isListening = false
                ServiceBridge.onListeningStateChanged?.invoke(false)
                return@runOnMain
            }

            // Stop any active reply audio so the mic never records Skyfall's own speech.
            stopSpeakingInternal()

            val cfg = runtimeConfigProvider()
            if (cfg.directGeminiAudio && cfg.geminiApiKey.isNotBlank() && !cfg.isConfirming) {
                if (nativeRecorder.isRecording) {
                    nativeRecorder.finishEarly()
                    return@runOnMain
                }
                if (isListening) {
                    try {
                        recognizer?.cancel()
                    } catch (_: RuntimeException) {
                    }
                }
                isListening = true
                mainHandler.removeCallbacks(timeoutRunnable)
                mainHandler.postDelayed(timeoutRunnable, LISTEN_TIMEOUT_MS + 1_500L)
                ServiceBridge.onListeningStateChanged?.invoke(true)

                nativeRecorder.start(
                    onSpeechDetected = {
                        runOnMain {
                            if (isListening) {
                                ServiceBridge.onPartialVoice?.invoke("Hearing you…")
                            }
                        }
                    },
                    onAudioCaptured = { wavBase64 ->
                        runOnMain {
                            if (!isListening) {
                                ServiceBridge.onListeningStateChanged?.invoke(false)
                                return@runOnMain
                            }
                            isListening = false
                            mainHandler.removeCallbacks(timeoutRunnable)
                            ServiceBridge.onSubmitAudioCommand?.invoke(wavBase64)
                        }
                    },
                    onCancelled = {
                        runOnMain {
                            if (isListening) {
                                isListening = false
                                mainHandler.removeCallbacks(timeoutRunnable)
                                ServiceBridge.onListeningStateChanged?.invoke(false)
                            }
                        }
                    },
                )
                return@runOnMain
            }

            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                Log.w(TAG, "SpeechRecognizer unavailable on device")
                isListening = false
                ServiceBridge.onListeningStateChanged?.invoke(false)
                return@runOnMain
            }

            if (isListening) {
                try {
                    recognizer?.cancel()
                } catch (_: RuntimeException) {
                }
            }

            val sr = ensureRecognizer()
            if (sr == null) {
                isListening = false
                ServiceBridge.onListeningStateChanged?.invoke(false)
                return@runOnMain
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
                )
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 650L)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS,
                    600L,
                )
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            }

            isListening = true
            mainHandler.removeCallbacks(timeoutRunnable)
            mainHandler.postDelayed(timeoutRunnable, LISTEN_TIMEOUT_MS)
            ServiceBridge.onListeningStateChanged?.invoke(true)
            runCatching {
                sr.startListening(intent)
            }.onFailure { err ->
                Log.w(TAG, "startListening failed", err)
                isListening = false
                mainHandler.removeCallbacks(timeoutRunnable)
                ServiceBridge.onListeningStateChanged?.invoke(false)
            }
        }
    }

    fun cancelListening() {
        runOnMain {
            isListening = false
            mainHandler.removeCallbacks(timeoutRunnable)
            nativeRecorder.cancel()
            try {
                recognizer?.cancel()
            } catch (_: RuntimeException) {
            }
            ServiceBridge.onListeningStateChanged?.invoke(false)
        }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return

        stopSpeakingInternal()
        val cfg = runtimeConfigProvider()
        if (cfg.geminiApiKey.isNotBlank()) {
            ttsJob = voiceScope.launch {
                val pcm = ttsClient.synthesizePcm24k(
                    apiKey = cfg.geminiApiKey,
                    text = clean,
                    voiceName = cfg.voiceName,
                )
                if (pcm != null && pcm.isNotEmpty()) {
                    if (!playPcm24k(pcm)) {
                        speakWithAndroidTts(clean)
                    }
                } else {
                    speakWithAndroidTts(clean)
                }
            }
        } else {
            speakWithAndroidTts(clean)
        }
    }

    fun stopSpeaking() {
        stopSpeakingInternal()
    }

    fun destroy() {
        nativeRecorder.cancel()
        stopSpeakingInternal()
        voiceScope.cancel()
        runOnMain {
            isListening = false
            mainHandler.removeCallbacks(timeoutRunnable)
            try {
                recognizer?.cancel()
            } catch (_: RuntimeException) {
            }
            try {
                recognizer?.destroy()
            } catch (_: RuntimeException) {
            }
            recognizer = null
            try {
                tts?.shutdown()
            } catch (_: RuntimeException) {
            }
            tts = null
            ttsReady = false
            pendingUtterance = null
        }
    }

    private fun speakWithAndroidTts(clean: String) {
        runOnMain {
            if (tts == null) {
                pendingUtterance = clean
                tts = TextToSpeech(context.applicationContext) { status ->
                    runOnMain {
                        if (status == TextToSpeech.SUCCESS) {
                            ttsReady = true
                            val engine = tts
                            if (engine != null) {
                                configureBestAndroidVoice(engine)
                            }
                            val queued = pendingUtterance
                            pendingUtterance = null
                            if (!queued.isNullOrBlank()) {
                                tts?.speak(queued, TextToSpeech.QUEUE_FLUSH, null, "skyfall_reply")
                            }
                        } else {
                            Log.w(TAG, "TextToSpeech init failed: $status")
                            ttsReady = false
                            pendingUtterance = null
                        }
                    }
                }
                return@runOnMain
            }
            if (ttsReady) {
                tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "skyfall_reply")
            } else {
                pendingUtterance = clean
            }
        }
    }

    private fun configureBestAndroidVoice(engine: TextToSpeech) {
        val defaultLocale = Locale.getDefault()
        engine.language = defaultLocale
        engine.setSpeechRate(1.05f)

        val candidates = runCatching { engine.voices }.getOrNull().orEmpty()
        val matchingLang = candidates.filter { v ->
            v.locale?.language.equals(defaultLocale.language, ignoreCase = true)
        }.ifEmpty { candidates.toList() }

        val best = matchingLang
            .filter { v -> "notInstalled" !in v.features }
            .maxByOrNull { v ->
                var score = v.quality
                if (v.locale == defaultLocale) score += 200
                if (!v.isNetworkConnectionRequired) score += 300
                val lowerName = v.name.lowercase()
                if ("neural" in lowerName || "wavenet" in lowerName || "sfg" in lowerName || "tpc" in lowerName) {
                    score += 60
                }
                if ("google" in lowerName) score += 25
                if (v.latency <= Voice.LATENCY_NORMAL) score += 20
                score
            }
        if (best != null) {
            try {
                engine.voice = best
            } catch (_: Exception) {
            }
        }
    }

    private suspend fun playPcm24k(pcm: ByteArray): Boolean {
        val sampleRate = GeminiTtsProtocol.OUTPUT_SAMPLE_RATE
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val safeMin = if (minBuf > 0) minBuf else sampleRate * 2 / 5
        val bufferSize = maxOf(safeMin * 2, sampleRate * 2 / 5)

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()

        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                return false
            }
            activeTtsTrack = track
            track.play()

            var offset = 0
            while (offset < pcm.size && currentCoroutineContext().isActive) {
                val written = track.write(
                    pcm,
                    offset,
                    pcm.size - offset,
                    AudioTrack.WRITE_BLOCKING,
                )
                if (written <= 0) break
                offset += written
            }
            if (currentCoroutineContext().isActive) {
                try {
                    track.stop()
                } catch (_: Exception) {
                }
            }
            return true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "Gemini TTS playback failed", e)
            return false
        } finally {
            if (activeTtsTrack === track) {
                activeTtsTrack = null
            }
            try {
                track?.pause()
                track?.flush()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun stopSpeakingInternal() {
        ttsJob?.cancel()
        ttsJob = null
        val track = activeTtsTrack
        activeTtsTrack = null
        if (track != null) {
            try {
                track.pause()
                track.flush()
            } catch (_: Exception) {
            }
        }
        runOnMain {
            pendingUtterance = null
            if (ttsReady) {
                try {
                    tts?.stop()
                } catch (_: RuntimeException) {
                }
            }
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        return runCatching {
            SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(listener)
            }
        }.onFailure { err ->
            Log.e(TAG, "createSpeechRecognizer failed", err)
        }.getOrNull()?.also { recognizer = it }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            if (!isListening) return
            isListening = false
            mainHandler.removeCallbacks(timeoutRunnable)
            ServiceBridge.onListeningStateChanged?.invoke(false)
            val msg = when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Mic permission required"
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Voice network error"
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
                SpeechRecognizer.ERROR_CLIENT -> null
                else -> "Voice error ($error)"
            }
            if (msg != null) {
                Log.w(TAG, "SpeechRecognizer error=$error ($msg)")
            }
        }

        override fun onResults(results: Bundle?) {
            val wasListening = isListening
            isListening = false
            mainHandler.removeCallbacks(timeoutRunnable)
            if (!wasListening) {
                ServiceBridge.onListeningStateChanged?.invoke(false)
                return
            }

            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val finalText = matches?.firstOrNull()?.trim().orEmpty()
            if (finalText.isNotEmpty()) {
                // Transition directly from LISTENING -> THINKING/ACTING without flashing IDLE.
                ServiceBridge.onSubmitVoiceOrText?.invoke(finalText)
            } else {
                ServiceBridge.onListeningStateChanged?.invoke(false)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (!isListening) return
            mainHandler.removeCallbacks(timeoutRunnable)
            mainHandler.postDelayed(timeoutRunnable, LISTEN_TIMEOUT_MS)
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val partial = matches?.firstOrNull()?.trim().orEmpty()
            if (partial.isNotEmpty()) {
                ServiceBridge.onPartialVoice?.invoke(partial)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private companion object {
        const val TAG = "SkyfallVoice"
        const val LISTEN_TIMEOUT_MS = 15_000L
    }
}

package com.skyfall.android.brain

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.skyfall.android.core.ActionResult
import com.skyfall.android.core.DeviceControlBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates a full-duplex Gemini Live audio + 1 fps change-gated screen session.
 */
class LiveSessionController(
    private val context: Context,
    private val httpClient: OkHttpClient,
    private val apiKey: String,
    private val model: String,
    private val systemPrompt: String,
    private val backend: DeviceControlBackend,
    private val idleTimeoutSec: Int = 45,
    private val voiceName: String = "Zephyr",
    private val baseUrl: String = GeminiLiveProtocol.DEFAULT_BASE_URL,
    private val onToolCall: suspend (LiveToolCall) -> Pair<ActionResult, String>,
    private val onInputTranscript: (String) -> Unit = {},
    private val onOutputTranscript: (String) -> Unit = {},
    private val onTurnComplete: () -> Unit = {},
    private val onInterrupted: () -> Unit = {},
    private val onUsage: (LiveServerEvent.Usage) -> Unit = {},
    private val onElapsedTick: (Int) -> Unit = {},
    private val onIdleTimeout: () -> Unit = {},
    private val onModelFallback: (fromModel: String, toModel: String, reason: String) -> Unit = { _, _, _ -> },
    private val onError: (String) -> Unit = {},
) {

    suspend fun run() = withContext(Dispatchers.IO) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Microphone permission (RECORD_AUDIO) is required for Live mode")
        }

        var activeClient: GeminiLiveClient? = null
        var audioRecord: AudioRecord? = null
        var audioTrack: AudioTrack? = null

        try {
            audioRecord = createAudioRecord()
            audioTrack = createAudioTrack()
            audioTrack.play()

            val client = connectWithFallback()
            activeClient = client

            val startedAtMs = System.currentTimeMillis()
            val lastActivityMs = AtomicLong(startedAtMs)
            val lastFrameSentMs = AtomicLong(0L)
            val disconnectRequested = AtomicBoolean(false)

            val audioOutChannel = Channel<ByteArray>(Channel.UNLIMITED)
            val toolCallChannel = Channel<LiveToolCall>(Channel.UNLIMITED)

            coroutineScope {
                val sessionJobs = mutableListOf<Job>()

                // 1) Collect server events (audio, transcripts, tool calls, barge-in, usage).
                sessionJobs += launch {
                    client.events.collect { event ->
                        when (event) {
                            is LiveServerEvent.SetupComplete -> {
                                lastActivityMs.set(System.currentTimeMillis())
                            }
                            is LiveServerEvent.AudioDelta -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                audioOutChannel.trySend(event.pcmBytes)
                            }
                            is LiveServerEvent.InputTranscript -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                onInputTranscript(event.text)
                            }
                            is LiveServerEvent.OutputTranscript -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                onOutputTranscript(event.text)
                            }
                            is LiveServerEvent.ToolCalls -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                for (call in event.calls) {
                                    toolCallChannel.trySend(call)
                                }
                            }
                            is LiveServerEvent.Interrupted -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                while (audioOutChannel.tryReceive().isSuccess) {
                                    // Drain queued audio chunks immediately on barge-in.
                                }
                                try {
                                    audioTrack.pause()
                                    audioTrack.flush()
                                    audioTrack.play()
                                } catch (_: Exception) {
                                }
                                onInterrupted()
                            }
                            is LiveServerEvent.TurnComplete -> {
                                lastActivityMs.set(System.currentTimeMillis())
                                onTurnComplete()
                            }
                            is LiveServerEvent.Usage -> {
                                onUsage(event)
                            }
                            is LiveServerEvent.Error -> {
                                onError(event.message)
                                if (!client.isOpen()) {
                                    disconnectRequested.set(true)
                                }
                            }
                        }
                    }
                }

                // 2) AudioTrack playback loop (24 kHz mono PCM16LE).
                sessionJobs += launch {
                    for (pcm in audioOutChannel) {
                        if (!isActive) break
                        if (pcm.isEmpty()) continue
                        var offset = 0
                        while (offset < pcm.size && isActive) {
                            val written = audioTrack.write(
                                pcm,
                                offset,
                                pcm.size - offset,
                                AudioTrack.WRITE_BLOCKING,
                            )
                            if (written <= 0) break
                            offset += written
                        }
                    }
                }

                // 3) Sequential tool execution loop (through SafetyGate + DeviceControlBackend).
                sessionJobs += launch {
                    for (call in toolCallChannel) {
                        if (!isActive) break
                        val (result, screenText) = try {
                            onToolCall(call)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            ActionResult(ok = false, message = e.message ?: "Tool execution failed") to ""
                        }
                        lastActivityMs.set(System.currentTimeMillis())
                        if (System.currentTimeMillis() - lastFrameSentMs.get() >= FRAME_INTERVAL_MS) {
                            val freshObs = try {
                                backend.readScreen(includeScreenshot = true)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                null
                            }
                            val jpeg = freshObs?.screenshotJpegBase64
                            if (!jpeg.isNullOrBlank()) {
                                client.sendFrame(jpeg)
                                lastFrameSentMs.set(System.currentTimeMillis())
                            }
                        }
                        client.sendToolResponse(
                            callId = call.id,
                            name = call.name,
                            ok = result.ok,
                            message = result.message,
                            screenText = screenText,
                        )
                    }
                }

                // 4) Microphone capture loop (16 kHz mono PCM16LE, VOICE_COMMUNICATION).
                sessionJobs += launch {
                    audioRecord.startRecording()
                    val buf = ByteArray(INPUT_CHUNK_BYTES)
                    while (isActive) {
                        val read = audioRecord.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                        if (read > 0) {
                            val chunk = if (read == buf.size) buf.copyOf() else buf.copyOf(read)
                            client.sendAudio(chunk, INPUT_SAMPLE_RATE)
                        } else if (read < 0) {
                            break
                        }
                    }
                }

                // 5) Change-gated 1.0s screen frame loop.
                sessionJobs += launch {
                    var lastHash: Int? = null
                    while (isActive) {
                        val hash = try {
                            backend.readScreenHash()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            null
                        }
                        if (hash != null && (lastHash == null || hash != lastHash)) {
                            lastHash = hash
                            val obs = try {
                                backend.readScreen(includeScreenshot = true)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                null
                            }
                            val jpeg = obs?.screenshotJpegBase64
                            if (!jpeg.isNullOrBlank()) {
                                client.sendFrame(jpeg)
                                lastFrameSentMs.set(System.currentTimeMillis())
                            }
                        }
                        delay(FRAME_INTERVAL_MS)
                    }
                }

                // 6) 1.0s elapsed ticker & idle watchdog.
                try {
                    while (isActive) {
                        delay(TICK_INTERVAL_MS)
                        val now = System.currentTimeMillis()
                        val elapsedSec = ((now - startedAtMs) / 1_000L).toInt()
                        onElapsedTick(elapsedSec)
                        if (disconnectRequested.get()) break
                        if (idleTimeoutSec > 0 && (now - lastActivityMs.get()) >= idleTimeoutSec * 1_000L) {
                            onIdleTimeout()
                            break
                        }
                    }
                } finally {
                    // Stop blocking JNI audio calls before cancelling & joining child coroutines.
                    try {
                        audioRecord.stop()
                    } catch (_: Exception) {
                    }
                    try {
                        audioTrack.pause()
                        audioTrack.flush()
                    } catch (_: Exception) {
                    }
                    audioOutChannel.close()
                    toolCallChannel.close()
                    sessionJobs.forEach { it.cancel() }
                }
            }
        } finally {
            try {
                audioRecord?.stop()
            } catch (_: Exception) {
            }
            try {
                audioRecord?.release()
            } catch (_: Exception) {
            }
            try {
                audioTrack?.pause()
                audioTrack?.flush()
                audioTrack?.stop()
                audioTrack?.release()
            } catch (_: Exception) {
            }
            activeClient?.close()
        }
    }

    private suspend fun connectWithFallback(): GeminiLiveClient {
        val candidates = (listOf(model) + FALLBACK_LIVE_MODELS)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

        var lastError: LlmStreamException? = null
        for (i in candidates.indices) {
            val candidate = candidates[i]
            val primaryClient = GeminiLiveClient(
                httpClient = httpClient,
                apiKey = apiKey,
                model = candidate,
                baseUrl = baseUrl,
            )
            try {
                primaryClient.connect(
                    systemPrompt = systemPrompt,
                    silenceDurationMs = DEFAULT_SILENCE_MS,
                    nonBlockingTools = true,
                    voiceName = voiceName,
                )
                return primaryClient
            } catch (ce: CancellationException) {
                primaryClient.close()
                throw ce
            } catch (e: LlmStreamException) {
                primaryClient.close()
                lastError = e
                val msgLower = e.message.orEmpty().lowercase()
                val shouldRetryBlocking = "behavior" in msgLower ||
                    "non_blocking" in msgLower ||
                    "1007" in msgLower ||
                    "invalid" in msgLower
                if (shouldRetryBlocking) {
                    val blockingClient = GeminiLiveClient(
                        httpClient = httpClient,
                        apiKey = apiKey,
                        model = candidate,
                        baseUrl = baseUrl,
                    )
                    try {
                        blockingClient.connect(
                            systemPrompt = systemPrompt,
                            silenceDurationMs = DEFAULT_SILENCE_MS,
                            nonBlockingTools = false,
                            voiceName = null,
                        )
                        return blockingClient
                    } catch (ce2: CancellationException) {
                        blockingClient.close()
                        throw ce2
                    } catch (e2: LlmStreamException) {
                        blockingClient.close()
                        lastError = e2
                    }
                }
                if (i + 1 < candidates.size) {
                    onModelFallback(
                        candidate,
                        candidates[i + 1],
                        lastError.message ?: "unavailable",
                    )
                }
            }
        }
        throw lastError ?: LlmStreamException("Unable to connect to Gemini Live")
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val safeMin = if (minBuf > 0) minBuf else INPUT_CHUNK_BYTES * 2
        val bufferSize = maxOf(safeMin * 2, INPUT_CHUNK_BYTES * 2)
        val record = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            INPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferSize,
        )
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            throw IllegalStateException("Unable to initialize microphone AudioRecord")
        }
        return record
    }

    private fun createAudioTrack(): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            OUTPUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        val safeMin = if (minBuf > 0) minBuf else OUTPUT_SAMPLE_RATE * 2 / 5
        val bufferSize = maxOf(safeMin * 2, OUTPUT_SAMPLE_RATE * 2 / 5)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(OUTPUT_SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IllegalStateException("Unable to initialize speaker AudioTrack")
        }
        return track
    }

    companion object {
        const val INPUT_SAMPLE_RATE = 16_000
        const val OUTPUT_SAMPLE_RATE = 24_000
        private const val INPUT_CHUNK_BYTES = 3_200 // 100 ms of 16 kHz mono PCM16LE
        private const val FRAME_INTERVAL_MS = 1_000L
        private const val TICK_INTERVAL_MS = 1_000L
        private const val DEFAULT_SILENCE_MS = 200
        private val FALLBACK_LIVE_MODELS = listOf(
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-2.5-flash-native-audio-preview-09-2025",
            "gemini-2.0-flash-live-001",
        )
    }
}

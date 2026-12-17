package com.skyfall.android.brain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URI
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

data class LiveToolCall(
    val id: String,
    val name: String,
    val args: Map<String, String>,
)

sealed class LiveServerEvent {
    data object SetupComplete : LiveServerEvent()

    data class AudioDelta(val pcmBytes: ByteArray) : LiveServerEvent() {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is AudioDelta) return false
            return pcmBytes.contentEquals(other.pcmBytes)
        }

        override fun hashCode(): Int = pcmBytes.contentHashCode()
    }

    data class InputTranscript(val text: String) : LiveServerEvent()
    data class OutputTranscript(val text: String) : LiveServerEvent()
    data class ToolCalls(val calls: List<LiveToolCall>) : LiveServerEvent()
    data object Interrupted : LiveServerEvent()
    data object TurnComplete : LiveServerEvent()

    data class Usage(
        val inAudio: Long,
        val inImage: Long,
        val inText: Long,
        val outAudio: Long,
        val outText: Long,
    ) : LiveServerEvent()

    data class Error(val message: String) : LiveServerEvent()
}

/**
 * Pure-JVM Gemini Live (`BidiGenerateContent`) WebSocket JSON protocol serializer and parser.
 */
object GeminiLiveProtocol {

    const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildWsUrl(baseUrl: String = DEFAULT_BASE_URL): String {
        val raw = baseUrl.trim().ifEmpty { DEFAULT_BASE_URL }
        val uri = URI(raw)
        val rawScheme = uri.scheme?.lowercase().orEmpty()
        val rawPath = uri.path.orEmpty()
        if ((rawScheme == "ws" || rawScheme == "wss") && rawPath.contains("BidiGenerateContent")) {
            return raw
        }
        val wsScheme = if (rawScheme == "http" || rawScheme == "ws") "ws" else "wss"
        val host = uri.authority?.takeIf { it.isNotBlank() } ?: "generativelanguage.googleapis.com"
        val segments = rawPath.split('/').filter { it.isNotBlank() }
        val version = segments.firstOrNull()?.takeIf { it.startsWith("v") } ?: "v1beta"
        return "$wsScheme://$host/ws/google.ai.generativelanguage.$version.GenerativeService.BidiGenerateContent"
    }

    fun buildSetupJson(
        model: String,
        systemPrompt: String,
        silenceDurationMs: Int = 200,
        nonBlockingTools: Boolean = true,
        voiceName: String? = "Zephyr",
    ): String {
        val cleanModel = model.trim().ifEmpty { "gemini-4-live" }
        val modelResource = if (cleanModel.startsWith("models/")) cleanModel else "models/$cleanModel"

        val payload = buildJsonObject {
            put(
                "setup",
                buildJsonObject {
                    put("model", modelResource)
                    put(
                        "generationConfig",
                        buildJsonObject {
                            put(
                                "responseModalities",
                                buildJsonArray { add(JsonPrimitive("AUDIO")) },
                            )
                            put("mediaResolution", "MEDIA_RESOLUTION_LOW")
                            if (!voiceName.isNullOrBlank()) {
                                put(
                                    "speechConfig",
                                    buildJsonObject {
                                        put(
                                            "voiceConfig",
                                            buildJsonObject {
                                                put(
                                                    "prebuiltVoiceConfig",
                                                    buildJsonObject {
                                                        put("voiceName", voiceName.trim())
                                                    },
                                                )
                                            },
                                        )
                                    },
                                )
                            }
                        },
                    )
                    if (systemPrompt.isNotBlank()) {
                        put(
                            "systemInstruction",
                            buildJsonObject {
                                put(
                                    "parts",
                                    buildJsonArray {
                                        add(buildJsonObject { put("text", systemPrompt) })
                                    },
                                )
                            },
                        )
                    }
                    put("outputAudioTranscription", buildJsonObject {})
                    put("inputAudioTranscription", buildJsonObject {})
                    put(
                        "realtimeInputConfig",
                        buildJsonObject {
                            put("activityHandling", "START_OF_ACTIVITY_INTERRUPTS")
                            put(
                                "automaticActivityDetection",
                                buildJsonObject {
                                    put("silenceDurationMs", silenceDurationMs.coerceAtLeast(100))
                                },
                            )
                        },
                    )
                    put(
                        "contextWindowCompression",
                        buildJsonObject {
                            put("slidingWindow", buildJsonObject {})
                        },
                    )
                    put(
                        "tools",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put(
                                        "functionDeclarations",
                                        buildJsonArray {
                                            add(
                                                functionDecl(
                                                    name = "act",
                                                    description = "Execute one or more newline-separated Skyfall device commands such as tap #3, type #3 \"hi\", scroll down, enter, back.",
                                                    properties = mapOf(
                                                        "commands" to ("STRING" to "Newline-separated Skyfall commands like tap #3, type #3 \"hi\", scroll down, enter, back."),
                                                    ),
                                                    required = listOf("commands"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                            add(
                                                functionDecl(
                                                    name = "open_app",
                                                    description = "Launch an Android app by name.",
                                                    properties = mapOf(
                                                        "name" to ("STRING" to "Display name of the Android app to open."),
                                                    ),
                                                    required = listOf("name"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                            add(
                                                functionDecl(
                                                    name = "open_url",
                                                    description = "Open a web URL in the browser.",
                                                    properties = mapOf(
                                                        "url" to ("STRING" to "Web URL to open."),
                                                    ),
                                                    required = listOf("url"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                            add(
                                                functionDecl(
                                                    name = "compose_email",
                                                    description = "Open an email draft with recipient, subject, and body.",
                                                    properties = mapOf(
                                                        "to" to ("STRING" to "Recipient email address."),
                                                        "subject" to ("STRING" to "Email subject line."),
                                                        "body" to ("STRING" to "Email body text."),
                                                    ),
                                                    required = listOf("to", "subject", "body"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                            add(
                                                functionDecl(
                                                    name = "guide_highlight",
                                                    description = "Highlight UI element #N on screen with a visual ring and short instruction label without tapping it.",
                                                    properties = mapOf(
                                                        "index" to ("INTEGER" to "Element index #N from the screen."),
                                                        "label" to ("STRING" to "Short 2-5 word label to show beside the ring."),
                                                    ),
                                                    required = listOf("index", "label"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                            add(
                                                functionDecl(
                                                    name = "done",
                                                    description = "Mark the requested task complete and report a concise summary.",
                                                    properties = mapOf(
                                                        "summary" to ("STRING" to "Short summary of what was completed."),
                                                    ),
                                                    required = listOf("summary"),
                                                    nonBlocking = nonBlockingTools,
                                                ),
                                            )
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
        return payload.toString()
    }

    fun buildAudioChunkJson(pcm16Bytes: ByteArray, sampleRate: Int = 16000): String {
        val encoded = Base64.getEncoder().encodeToString(pcm16Bytes)
        return buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "audio",
                        buildJsonObject {
                            put("mimeType", "audio/pcm;rate=$sampleRate")
                            put("data", encoded)
                        },
                    )
                },
            )
        }.toString()
    }

    fun buildVideoFrameJson(jpegBase64: String): String {
        return buildJsonObject {
            put(
                "realtimeInput",
                buildJsonObject {
                    put(
                        "video",
                        buildJsonObject {
                            put("mimeType", "image/jpeg")
                            put("data", jpegBase64)
                        },
                    )
                },
            )
        }.toString()
    }

    fun buildToolResponseJson(
        callId: String,
        name: String,
        ok: Boolean,
        message: String,
        screenText: String,
    ): String {
        return buildJsonObject {
            put(
                "toolResponse",
                buildJsonObject {
                    put(
                        "functionResponses",
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("id", callId)
                                    put("name", name)
                                    put(
                                        "response",
                                        buildJsonObject {
                                            put("ok", ok)
                                            put("message", message)
                                            put("screenText", screenText)
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }.toString()
    }

    fun parseServerMessage(rawJson: String): List<LiveServerEvent> {
        if (rawJson.isBlank()) return emptyList()
        val obj = try {
            json.parseToJsonElement(rawJson) as? JsonObject
        } catch (_: Exception) {
            return listOf(LiveServerEvent.Error("Malformed server JSON"))
        } ?: return listOf(LiveServerEvent.Error("Unexpected non-object server payload"))

        val events = mutableListOf<LiveServerEvent>()

        val errObj = obj["error"] as? JsonObject
        if (errObj != null) {
            val msg = (errObj["message"] as? JsonPrimitive)?.contentOrNull
                ?: (errObj["status"] as? JsonPrimitive)?.contentOrNull
                ?: (errObj["code"] as? JsonPrimitive)?.contentOrNull
                ?: "Gemini Live error"
            events.add(LiveServerEvent.Error(msg))
        }

        if ("setupComplete" in obj || "setup_complete" in obj) {
            events.add(LiveServerEvent.SetupComplete)
        }

        val toolCallObj = (obj["toolCall"] ?: obj["tool_call"]) as? JsonObject
        if (toolCallObj != null) {
            val fnCalls = (toolCallObj["functionCalls"] ?: toolCallObj["function_calls"]) as? JsonArray
            if (fnCalls != null) {
                val parsedCalls = fnCalls.mapNotNull { el ->
                    val fc = el as? JsonObject ?: return@mapNotNull null
                    val id = (fc["id"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    val name = (fc["name"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                    if (name.isBlank()) return@mapNotNull null
                    val argsObj = fc["args"] as? JsonObject
                    val argsMap = buildMap<String, String> {
                        if (argsObj != null) {
                            for ((k, v) in argsObj) {
                                put(
                                    k,
                                    when (v) {
                                        is JsonPrimitive -> v.contentOrNull ?: v.toString()
                                        else -> v.toString()
                                    },
                                )
                            }
                        }
                    }
                    LiveToolCall(id = id, name = name, args = argsMap)
                }
                if (parsedCalls.isNotEmpty()) {
                    events.add(LiveServerEvent.ToolCalls(parsedCalls))
                }
            }
        }

        val sc = (obj["serverContent"] ?: obj["server_content"]) as? JsonObject
        if (sc != null) {
            val inTx = (sc["inputTranscription"] ?: sc["input_transcription"]) as? JsonObject
            val inText = (inTx?.get("text") as? JsonPrimitive)?.contentOrNull
            if (!inText.isNullOrEmpty()) {
                events.add(LiveServerEvent.InputTranscript(inText))
            }

            val interrupted = (sc["interrupted"] as? JsonPrimitive)?.booleanOrNull == true
            if (interrupted) {
                events.add(LiveServerEvent.Interrupted)
            }

            val modelTurn = (sc["modelTurn"] ?: sc["model_turn"]) as? JsonObject
            val parts = modelTurn?.get("parts") as? JsonArray
            if (parts != null) {
                for (partEl in parts) {
                    val part = partEl as? JsonObject ?: continue
                    val isThought = (part["thought"] as? JsonPrimitive)?.booleanOrNull == true
                    if (isThought) continue

                    if (!interrupted) {
                        val inlineData = (part["inlineData"] ?: part["inline_data"]) as? JsonObject
                        val b64 = (inlineData?.get("data") as? JsonPrimitive)?.contentOrNull
                        if (!b64.isNullOrEmpty()) {
                            runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
                                ?.takeIf { it.isNotEmpty() }
                                ?.let { events.add(LiveServerEvent.AudioDelta(it)) }
                        }

                        val partText = (part["text"] as? JsonPrimitive)?.contentOrNull
                        if (!partText.isNullOrEmpty()) {
                            events.add(LiveServerEvent.OutputTranscript(partText))
                        }
                    }
                }
            }

            if (!interrupted) {
                val outTx = (sc["outputTranscription"] ?: sc["output_transcription"]) as? JsonObject
                val outText = (outTx?.get("text") as? JsonPrimitive)?.contentOrNull
                if (!outText.isNullOrEmpty()) {
                    events.add(LiveServerEvent.OutputTranscript(outText))
                }
            }

            val turnComplete = (sc["turnComplete"] ?: sc["turn_complete"])
                ?.let { (it as? JsonPrimitive)?.booleanOrNull } == true
            val interactionStatus = (sc["interactionStatus"] ?: sc["interaction_status"])
                ?.let { (it as? JsonPrimitive)?.contentOrNull }
            if (turnComplete && interactionStatus != "IN_PROGRESS") {
                events.add(LiveServerEvent.TurnComplete)
            }
        }

        val usageObj = (obj["usageMetadata"] ?: obj["usage_metadata"]) as? JsonObject
        if (usageObj != null) {
            events.add(parseUsage(usageObj))
        }

        return events
    }

    private fun parseUsage(meta: JsonObject): LiveServerEvent.Usage {
        var inAudio = 0L
        var inImage = 0L
        var inText = 0L
        var outAudio = 0L
        var outText = 0L

        val promptDetails = (meta["promptTokensDetails"] ?: meta["prompt_tokens_details"]) as? JsonArray
        if (promptDetails != null && promptDetails.isNotEmpty()) {
            for (el in promptDetails) {
                val item = el as? JsonObject ?: continue
                val count = (item["tokenCount"] ?: item["token_count"])
                    ?.let { (it as? JsonPrimitive)?.longOrNull } ?: 0L
                val modality = (item["modality"] as? JsonPrimitive)?.contentOrNull?.uppercase().orEmpty()
                when (modality) {
                    "AUDIO" -> inAudio += count
                    "IMAGE", "VIDEO" -> inImage += count
                    else -> inText += count
                }
            }
        } else {
            inText += (meta["promptTokenCount"] ?: meta["prompt_token_count"])
                ?.let { (it as? JsonPrimitive)?.longOrNull } ?: 0L
        }

        val respDetails = (meta["responseTokensDetails"] ?: meta["response_tokens_details"]) as? JsonArray
        if (respDetails != null && respDetails.isNotEmpty()) {
            for (el in respDetails) {
                val item = el as? JsonObject ?: continue
                val count = (item["tokenCount"] ?: item["token_count"])
                    ?.let { (it as? JsonPrimitive)?.longOrNull } ?: 0L
                val modality = (item["modality"] as? JsonPrimitive)?.contentOrNull?.uppercase().orEmpty()
                when (modality) {
                    "AUDIO" -> outAudio += count
                    else -> outText += count
                }
            }
        } else {
            outText += (meta["responseTokenCount"] ?: meta["response_token_count"])
                ?.let { (it as? JsonPrimitive)?.longOrNull } ?: 0L
        }

        outText += (meta["thoughtsTokenCount"] ?: meta["thoughts_token_count"])
            ?.let { (it as? JsonPrimitive)?.longOrNull } ?: 0L

        return LiveServerEvent.Usage(
            inAudio = inAudio,
            inImage = inImage,
            inText = inText,
            outAudio = outAudio,
            outText = outText,
        )
    }

    private fun functionDecl(
        name: String,
        description: String,
        properties: Map<String, Pair<String, String>>,
        required: List<String>,
        nonBlocking: Boolean = true,
    ): JsonObject = buildJsonObject {
        put("name", name)
        put("description", description)
        if (nonBlocking) {
            put("behavior", "NON_BLOCKING")
        }
        put(
            "parameters",
            buildJsonObject {
                put("type", "OBJECT")
                put(
                    "properties",
                    buildJsonObject {
                        for ((propName, typeAndDesc) in properties) {
                            put(
                                propName,
                                buildJsonObject {
                                    put("type", typeAndDesc.first)
                                    put("description", typeAndDesc.second)
                                },
                            )
                        }
                    },
                )
                put(
                    "required",
                    buildJsonArray {
                        for (req in required) {
                            add(JsonPrimitive(req))
                        }
                    },
                )
            },
        )
    }
}

/**
 * Bidirectional OkHttp WebSocket client for Gemini Live (`BidiGenerateContent`).
 */
class GeminiLiveClient(
    private val httpClient: OkHttpClient,
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = GeminiLiveProtocol.DEFAULT_BASE_URL,
) {

    private val _events = MutableSharedFlow<LiveServerEvent>(
        replay = 0,
        extraBufferCapacity = 512,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<LiveServerEvent> = _events.asSharedFlow()

    private val closed = AtomicBoolean(false)
    private val connected = AtomicBoolean(false)

    @Volatile
    private var webSocket: WebSocket? = null

    fun isOpen(): Boolean = connected.get() && !closed.get()

    suspend fun connect(
        systemPrompt: String,
        silenceDurationMs: Int = 200,
        nonBlockingTools: Boolean = true,
        voiceName: String? = "Zephyr",
    ) {
        if (apiKey.isBlank()) {
            throw LlmStreamException("Gemini API key is missing")
        }
        closed.set(false)
        val setupDeferred = CompletableDeferred<Unit>()
        val wsUrl = GeminiLiveProtocol.buildWsUrl(baseUrl)
        val request = Request.Builder()
            .url(wsUrl)
            .header("x-goog-api-key", apiKey)
            .build()

        val ws = httpClient.newWebSocket(
            request,
            object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val setupJson = GeminiLiveProtocol.buildSetupJson(
                        model = model,
                        systemPrompt = systemPrompt,
                        silenceDurationMs = silenceDurationMs,
                        nonBlockingTools = nonBlockingTools,
                        voiceName = voiceName,
                    )
                    if (!webSocket.send(setupJson) && !setupDeferred.isCompleted) {
                        setupDeferred.completeExceptionally(
                            LlmStreamException("Failed to send Gemini Live setup message"),
                        )
                    }
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleRawServerMessage(text, setupDeferred)
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    handleRawServerMessage(bytes.utf8(), setupDeferred)
                }

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    connected.set(false)
                    webSocket.close(1000, null)
                    if (!setupDeferred.isCompleted) {
                        setupDeferred.completeExceptionally(
                            LlmStreamException("Gemini Live closed during setup ($code: $reason)"),
                        )
                    } else if (!closed.get()) {
                        _events.tryEmit(
                            LiveServerEvent.Error("Gemini Live connection closed ($code${if (reason.isNotBlank()) ": $reason" else ""})"),
                        )
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    connected.set(false)
                    if (!setupDeferred.isCompleted) {
                        setupDeferred.completeExceptionally(
                            LlmStreamException("Gemini Live closed before setup completed ($code: $reason)"),
                        )
                    } else if (!closed.get()) {
                        _events.tryEmit(
                            LiveServerEvent.Error("Gemini Live connection closed ($code${if (reason.isNotBlank()) ": $reason" else ""})"),
                        )
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    connected.set(false)
                    val codePart = response?.code?.let { "HTTP $it: " }.orEmpty()
                    val msg = "$codePart${t.message ?: t::class.simpleName ?: "WebSocket failure"}"
                    if (!setupDeferred.isCompleted) {
                        setupDeferred.completeExceptionally(LlmStreamException("Gemini Live connection failed: $msg", response?.code))
                    } else if (!closed.get()) {
                        _events.tryEmit(LiveServerEvent.Error(msg))
                    }
                }
            },
        )
        webSocket = ws

        try {
            withTimeout(SETUP_TIMEOUT_MS) {
                setupDeferred.await()
            }
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    private fun handleRawServerMessage(raw: String, setupDeferred: CompletableDeferred<Unit>) {
        val parsed = GeminiLiveProtocol.parseServerMessage(raw)
        for (event in parsed) {
            if (event is LiveServerEvent.SetupComplete && !setupDeferred.isCompleted) {
                connected.set(true)
                setupDeferred.complete(Unit)
            } else if (event is LiveServerEvent.Error && !setupDeferred.isCompleted) {
                connected.set(false)
                setupDeferred.completeExceptionally(LlmStreamException(event.message))
            }
            _events.tryEmit(event)
        }
    }

    fun sendAudio(pcm16Bytes: ByteArray, sampleRate: Int = 16000) {
        if (closed.get() || pcm16Bytes.isEmpty()) return
        webSocket?.send(GeminiLiveProtocol.buildAudioChunkJson(pcm16Bytes, sampleRate))
    }

    fun sendFrame(jpegBase64: String) {
        if (closed.get() || jpegBase64.isBlank()) return
        webSocket?.send(GeminiLiveProtocol.buildVideoFrameJson(jpegBase64))
    }

    fun sendToolResponse(
        callId: String,
        name: String,
        ok: Boolean,
        message: String,
        screenText: String,
    ) {
        if (closed.get()) return
        webSocket?.send(
            GeminiLiveProtocol.buildToolResponseJson(
                callId = callId,
                name = name,
                ok = ok,
                message = message,
                screenText = screenText,
            ),
        )
    }

    fun close() {
        connected.set(false)
        if (closed.compareAndSet(false, true)) {
            try {
                webSocket?.close(1000, "Session ended")
            } catch (_: Exception) {
            }
            webSocket = null
        }
    }

    companion object {
        private const val SETUP_TIMEOUT_MS = 15_000L
    }
}

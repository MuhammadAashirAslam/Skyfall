package com.skyfall.android.brain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSource
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TurnMessage(
    val role: String,
    val content: String,
)

data class TurnUsage(
    val inputTokens: Long = 0L,
    val outputTokens: Long = 0L,
)

class LlmStreamException(
    message: String,
    val httpStatus: Int? = null,
) : RuntimeException(message)

interface LlmStreamClient {
    suspend fun streamTurn(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        audioWavBase64: String? = null,
        onLine: suspend (String) -> Unit,
    ): TurnUsage
}

internal val sseJsonParser = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
private val RETRYABLE_HTTP_CODES = setOf(429, 500, 502, 503, 504)
private class RetryLoopException : RuntimeException()

internal suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isActive) cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            if (cont.isActive) {
                cont.resume(response)
            } else {
                response.close()
            }
        }
    })
}

internal suspend fun streamSseEvents(
    source: BufferedSource,
    onEvent: suspend (JsonObject) -> Unit,
) {
    val pending = StringBuilder()
    while (true) {
        currentCoroutineContext().ensureActive()
        val rawLine = source.readUtf8Line() ?: break
        val line = rawLine.trimEnd('\r')
        if (line.isEmpty()) {
            if (pending.isNotEmpty()) {
                val payload = pending.toString()
                pending.clear()
                parseJsonObjectOrNull(payload)?.let { onEvent(it) }
            }
            continue
        }
        if (!line.startsWith("data:")) continue
        val data = line.substring(5).trim()
        if (data.isEmpty()) continue
        if (data == "[DONE]") break

        if (pending.isNotEmpty()) {
            pending.append('\n').append(data)
            parseJsonObjectOrNull(pending.toString())?.let { obj ->
                pending.clear()
                onEvent(obj)
            }
        } else {
            val parsed = parseJsonObjectOrNull(data)
            if (parsed != null) {
                onEvent(parsed)
            } else {
                pending.append(data)
            }
        }
    }
    if (pending.isNotEmpty()) {
        parseJsonObjectOrNull(pending.toString())?.let { onEvent(it) }
    }
}

private fun parseJsonObjectOrNull(raw: String): JsonObject? {
    return try {
        sseJsonParser.parseToJsonElement(raw) as? JsonObject
    } catch (_: Exception) {
        null
    }
}

internal suspend fun emitBufferedLines(
    lineBuffer: StringBuilder,
    chunk: String,
    onLine: suspend (String) -> Unit,
) {
    lineBuffer.append(chunk)
    while (true) {
        val nlIdx = lineBuffer.indexOf('\n')
        if (nlIdx < 0) break
        val line = lineBuffer.substring(0, nlIdx).trimEnd('\r')
        lineBuffer.delete(0, nlIdx + 1)
        if (line.isNotBlank()) {
            onLine(line)
        }
    }
}

internal suspend fun flushLineBuffer(
    lineBuffer: StringBuilder,
    onLine: suspend (String) -> Unit,
) {
    val tail = lineBuffer.toString().trim()
    lineBuffer.clear()
    if (tail.isNotEmpty()) {
        onLine(tail)
    }
}

class GeminiSseClient(
    private val httpClient: OkHttpClient,
    private val apiKey: String,
    model: String,
    baseUrl: String = DEFAULT_BASE_URL,
    private val retryDelayMs: Long = 650L,
) : LlmStreamClient {

    private val cleanModel = model.trim().removePrefix("models/")
    private val base = baseUrl.trim().trimEnd('/')
    private var thinkingConfig: Map<String, Any>? = defaultThinkingConfig(cleanModel)

    private val candidateModels: List<String> = buildList {
        add(cleanModel)
        FALLBACK_MODELS.filter { !it.equals(cleanModel, ignoreCase = true) }
            .take(2)
            .forEach { add(it) }
    }

    override suspend fun streamTurn(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        audioWavBase64: String?,
        onLine: suspend (String) -> Unit,
    ): TurnUsage = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw LlmStreamException("Gemini API key is missing. Add it in Settings or switch to Demo mode.")
        }

        var modelIdx = 0
        var activeModel = candidateModels[modelIdx]
        var currentThinking: Map<String, Any>? = if (modelIdx == 0) thinkingConfig else defaultThinkingConfig(activeModel)
        var retriedWithoutThinking = false
        var retriedTransientOnModel = false

        while (true) {
            currentCoroutineContext().ensureActive()
            val url = "$base/models/$activeModel:streamGenerateContent?alt=sse"
            var yieldedAnyText = false
            val lineBuffer = StringBuilder()
            var inputTokens = 0L
            var outputTokens = 0L

            val payloadJson = buildPayload(
                systemPrompt = systemPrompt,
                messages = messages,
                imageJpegBase64 = imageJpegBase64,
                audioWavBase64 = audioWavBase64,
                thinking = currentThinking,
            ).toString()
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", apiKey)
                .header("content-type", "application/json")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            try {
                val response = httpClient.newCall(request).awaitResponse()
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body.string()
                        val errMsg = extractErrorMessage(errBody, "HTTP ${resp.code}")
                        if (resp.code == 400 && currentThinking != null && !retriedWithoutThinking) {
                            currentThinking = null
                            retriedWithoutThinking = true
                            throw RetryLoopException()
                        }
                        if (resp.code in RETRYABLE_HTTP_CODES && !retriedTransientOnModel) {
                            retriedTransientOnModel = true
                            if (retryDelayMs > 0L) delay(retryDelayMs)
                            throw RetryLoopException()
                        }
                        if ((resp.code in RETRYABLE_HTTP_CODES || (resp.code == 404 && modelIdx > 0)) &&
                            modelIdx + 1 < candidateModels.size
                        ) {
                            modelIdx++
                            activeModel = candidateModels[modelIdx]
                            currentThinking = defaultThinkingConfig(activeModel)
                            retriedWithoutThinking = false
                            retriedTransientOnModel = false
                            throw RetryLoopException()
                        }
                        throw LlmStreamException("Gemini HTTP ${resp.code}: $errMsg", resp.code)
                    }

                    val source = resp.body.source()

                    streamSseEvents(source) { event ->
                        val errorObj = event["error"] as? JsonObject
                        if (errorObj != null) {
                            val code = errorObj["code"]?.jsonPrimitive?.intOrNull
                            val msg = errorObj["message"]?.jsonPrimitive?.contentOrNull ?: "Gemini stream error"
                            if (!yieldedAnyText && code in RETRYABLE_HTTP_CODES) {
                                if (!retriedTransientOnModel) {
                                    retriedTransientOnModel = true
                                    if (retryDelayMs > 0L) delay(retryDelayMs)
                                    throw RetryLoopException()
                                }
                                if (modelIdx + 1 < candidateModels.size) {
                                    modelIdx++
                                    activeModel = candidateModels[modelIdx]
                                    currentThinking = defaultThinkingConfig(activeModel)
                                    retriedWithoutThinking = false
                                    retriedTransientOnModel = false
                                    throw RetryLoopException()
                                }
                            }
                            throw LlmStreamException(msg, code)
                        }

                        val candidates = event["candidates"] as? JsonArray
                        if (candidates != null) {
                            for (candEl in candidates) {
                                val parts = (candEl as? JsonObject)
                                    ?.get("content")?.let { it as? JsonObject }
                                    ?.get("parts")?.let { it as? JsonArray }
                                    ?: continue
                                for (partEl in parts) {
                                    val part = partEl as? JsonObject ?: continue
                                    val isThought = part["thought"]?.jsonPrimitive?.booleanOrNull == true
                                    if (isThought) continue
                                    val text = part["text"]?.jsonPrimitive?.contentOrNull ?: continue
                                    if (text.isNotEmpty()) {
                                        if (!yieldedAnyText && (!retriedWithoutThinking || text.isNotBlank())) {
                                            yieldedAnyText = true
                                        }
                                        emitBufferedLines(lineBuffer, text, onLine)
                                    }
                                }
                            }
                        }

                        val usage = event["usageMetadata"] as? JsonObject
                        if (usage != null) {
                            usage["promptTokenCount"]?.jsonPrimitive?.longOrNull?.let { inputTokens = it }
                            usage["candidatesTokenCount"]?.jsonPrimitive?.longOrNull?.let { outputTokens = it }
                        }
                    }
                    flushLineBuffer(lineBuffer, onLine)
                }

                if (modelIdx == 0 && retriedWithoutThinking && yieldedAnyText) {
                    thinkingConfig = null
                }
                return@withContext TurnUsage(inputTokens = inputTokens, outputTokens = outputTokens)
            } catch (_: RetryLoopException) {
                continue
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: LlmStreamException) {
                throw e
            } catch (e: Exception) {
                throw LlmStreamException("Gemini request failed: ${e.message ?: e::class.simpleName}")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        TurnUsage()
    }

    private fun buildPayload(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        audioWavBase64: String?,
        thinking: Map<String, Any>?,
    ): JsonObject {
        val nonSystem = messages.filter { it.role != "system" }
        val contents = buildJsonArray {
            nonSystem.forEachIndexed { idx, msg ->
                val geminiRole = if (msg.role == "assistant" || msg.role == "model") "model" else "user"
                val attachMediaHere = idx == nonSystem.lastIndex && geminiRole == "user"
                add(
                    buildJsonObject {
                        put("role", geminiRole)
                        put(
                            "parts",
                            buildJsonArray {
                                if (attachMediaHere && imageJpegBase64 != null) {
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inline_data",
                                                buildJsonObject {
                                                    put("mime_type", "image/jpeg")
                                                    put("data", imageJpegBase64)
                                                },
                                            )
                                        },
                                    )
                                }
                                if (attachMediaHere && !audioWavBase64.isNullOrBlank()) {
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inline_data",
                                                buildJsonObject {
                                                    put("mime_type", "audio/wav")
                                                    put("data", audioWavBase64)
                                                },
                                            )
                                        },
                                    )
                                }
                                add(
                                    buildJsonObject {
                                        put("text", msg.content)
                                    },
                                )
                            },
                        )
                    },
                )
            }
            if ((imageJpegBase64 != null || !audioWavBase64.isNullOrBlank()) &&
                (nonSystem.isEmpty() || nonSystem.last().role == "assistant")
            ) {
                add(
                    buildJsonObject {
                        put("role", "user")
                        put(
                            "parts",
                            buildJsonArray {
                                if (imageJpegBase64 != null) {
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inline_data",
                                                buildJsonObject {
                                                    put("mime_type", "image/jpeg")
                                                    put("data", imageJpegBase64)
                                                },
                                            )
                                        },
                                    )
                                }
                                if (!audioWavBase64.isNullOrBlank()) {
                                    add(
                                        buildJsonObject {
                                            put(
                                                "inline_data",
                                                buildJsonObject {
                                                    put("mime_type", "audio/wav")
                                                    put("data", audioWavBase64)
                                                },
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    },
                )
            }
        }

        return buildJsonObject {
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
            put("contents", contents)
            put(
                "generationConfig",
                buildJsonObject {
                    put("maxOutputTokens", 800)
                    put("temperature", 0.2)
                    if (thinking != null) {
                        put(
                            "thinkingConfig",
                            buildJsonObject {
                                for ((k, v) in thinking) {
                                    when (v) {
                                        is Int -> put(k, v)
                                        is String -> put(k, v)
                                    }
                                }
                            },
                        )
                    }
                },
            )
        }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
        private val FALLBACK_MODELS = listOf(
            "gemini-2.5-flash-lite",
            "gemini-2.5-flash",
            "gemini-3.1-flash-lite",
            "gemini-2.0-flash",
        )
        private val VERSION_REGEX = Regex("""gemini-(\d+)(?:\.(\d+))?""", RegexOption.IGNORE_CASE)

        fun defaultThinkingConfig(model: String): Map<String, Any>? {
            val lower = model.lowercase()
            val match = VERSION_REGEX.find(lower)
            val major = match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 2
            val minor = match?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

            if (major >= 4) {
                val nonThinkingTags = listOf("live", "image", "tts", "embedding", "decision")
                if (nonThinkingTags.any { it in lower }) return null
                return mapOf("thinkingLevel" to "low")
            }
            if ("flash" !in lower) return null
            if (major < 3) return mapOf("thinkingBudget" to 0)
            if (major == 3 && minor >= 8) return mapOf("thinkingLevel" to "low")
            return mapOf("thinkingLevel" to "minimal")
        }
    }
}

class OpenAiCompatSseClient(
    private val httpClient: OkHttpClient,
    private val apiKey: String,
    baseUrl: String,
    private val model: String,
    private val retryDelayMs: Long = 650L,
) : LlmStreamClient {

    private val base = baseUrl.trim().trimEnd('/')

    @Volatile
    private var supportsVision = true

    @Volatile
    private var supportsStreamOptions = true

    @Volatile
    private var supportsReasoningEffort = defaultDisableReasoning(model)

    override suspend fun streamTurn(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        audioWavBase64: String?,
        onLine: suspend (String) -> Unit,
    ): TurnUsage = withContext(Dispatchers.IO) {
        if (base.isBlank()) {
            throw LlmStreamException("Base URL is required for OpenAI-compatible provider.")
        }
        val url = "$base/chat/completions"
        var retriedWithoutImage = false
        var retriedWithoutStreamOptions = false
        var retriedWithoutReasoningEffort = false
        var retriedTransient = false

        while (true) {
            currentCoroutineContext().ensureActive()
            val effectiveImage = if (supportsVision) imageJpegBase64 else null
            val includeStreamOpts = supportsStreamOptions
            val includeReasoningEffortNone = supportsReasoningEffort
            val payloadJson = buildPayload(
                systemPrompt = systemPrompt,
                messages = messages,
                imageJpegBase64 = effectiveImage,
                includeStreamOptions = includeStreamOpts,
                includeReasoningEffortNone = includeReasoningEffortNone,
            ).toString()

            val reqBuilder = Request.Builder()
                .url(url)
                .header("content-type", "application/json")
                .post(payloadJson.toRequestBody(JSON_MEDIA_TYPE))
            if (apiKey.isNotBlank()) {
                reqBuilder.header("authorization", "Bearer $apiKey")
            }

            try {
                val lineBuffer = StringBuilder()
                var inputTokens = 0L
                var outputTokens = 0L

                val response = httpClient.newCall(reqBuilder.build()).awaitResponse()
                response.use { resp ->
                    if (!resp.isSuccessful) {
                        val errBody = resp.body.string()
                        val errMsg = extractErrorMessage(errBody, "HTTP ${resp.code}")
                        if (resp.code == 400 || resp.code == 422) {
                            if (includeReasoningEffortNone &&
                                !retriedWithoutReasoningEffort &&
                                ("reasoning" in errMsg.lowercase() || effectiveImage == null)
                            ) {
                                supportsReasoningEffort = false
                                retriedWithoutReasoningEffort = true
                                throw RetryLoopException()
                            }
                            if (effectiveImage != null && !retriedWithoutImage) {
                                supportsVision = false
                                retriedWithoutImage = true
                                throw RetryLoopException()
                            }
                            if (includeReasoningEffortNone && !retriedWithoutReasoningEffort) {
                                supportsReasoningEffort = false
                                retriedWithoutReasoningEffort = true
                                throw RetryLoopException()
                            }
                            if (includeStreamOpts && !retriedWithoutStreamOptions) {
                                supportsStreamOptions = false
                                retriedWithoutStreamOptions = true
                                throw RetryLoopException()
                            }
                        }
                        if (resp.code in RETRYABLE_HTTP_CODES && !retriedTransient) {
                            retriedTransient = true
                            if (retryDelayMs > 0L) delay(retryDelayMs)
                            throw RetryLoopException()
                        }
                        throw LlmStreamException("OpenAI-compat HTTP ${resp.code}: $errMsg", resp.code)
                    }

                    val source = resp.body.source()

                    streamSseEvents(source) { event ->
                        val errEl = event["error"]
                        if (errEl != null && errEl !is JsonPrimitive) {
                            val msg = (errEl as? JsonObject)?.get("message")?.jsonPrimitive?.contentOrNull
                                ?: errEl.toString()
                            throw LlmStreamException(msg)
                        }

                        val choices = event["choices"] as? JsonArray
                        if (choices != null) {
                            for (choiceEl in choices) {
                                val delta = (choiceEl as? JsonObject)?.get("delta") as? JsonObject ?: continue
                                val text = delta["content"]?.jsonPrimitive?.contentOrNull ?: continue
                                if (text.isNotEmpty()) {
                                    emitBufferedLines(lineBuffer, text, onLine)
                                }
                            }
                        }

                        val usage = event["usage"] as? JsonObject
                        if (usage != null) {
                            usage["prompt_tokens"]?.jsonPrimitive?.longOrNull?.let { inputTokens = it }
                            usage["completion_tokens"]?.jsonPrimitive?.longOrNull?.let { outputTokens = it }
                        }
                    }
                    flushLineBuffer(lineBuffer, onLine)
                }
                return@withContext TurnUsage(inputTokens = inputTokens, outputTokens = outputTokens)
            } catch (_: RetryLoopException) {
                continue
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: LlmStreamException) {
                throw e
            } catch (e: Exception) {
                throw LlmStreamException("OpenAI-compat request failed: ${e.message ?: e::class.simpleName}")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        TurnUsage()
    }

    private fun buildPayload(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        includeStreamOptions: Boolean,
        includeReasoningEffortNone: Boolean,
    ): JsonObject {
        val allMsgs = buildList {
            if (systemPrompt.isNotBlank()) {
                add(TurnMessage("system", systemPrompt))
            }
            addAll(messages.filter { it.role != "system" })
        }

        val lastUserIdx = allMsgs.indexOfLast { it.role == "user" }

        val jsonMessages = buildJsonArray {
            allMsgs.forEachIndexed { idx, msg ->
                val attachImage = imageJpegBase64 != null && idx == lastUserIdx
                if (attachImage) {
                    add(
                        buildJsonObject {
                            put("role", msg.role)
                            put(
                                "content",
                                buildJsonArray {
                                    add(
                                        buildJsonObject {
                                            put("type", "image_url")
                                            put(
                                                "image_url",
                                                buildJsonObject {
                                                    put("url", "data:image/jpeg;base64,$imageJpegBase64")
                                                },
                                            )
                                        },
                                    )
                                    if (msg.content.isNotBlank()) {
                                        add(
                                            buildJsonObject {
                                                put("type", "text")
                                                put("text", msg.content)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                } else {
                    add(
                        buildJsonObject {
                            put("role", msg.role)
                            put("content", msg.content)
                        },
                    )
                }
            }
        }

        return buildJsonObject {
            put("model", model)
            put("messages", jsonMessages)
            put("stream", true)
            put("max_tokens", 1600)
            put("temperature", 0.2)
            if (includeReasoningEffortNone) {
                put("reasoning_effort", "none")
            }
            if (includeStreamOptions) {
                put(
                    "stream_options",
                    buildJsonObject {
                        put("include_usage", true)
                    },
                )
            }
        }
    }

    private companion object {
        fun defaultDisableReasoning(model: String): Boolean {
            val lower = model.lowercase()
            return "deepseek-v4.1" in lower || "kimi-k3" in lower
        }
    }
}

class DemoLlmClient(
    private val guideMode: Boolean = false,
) : LlmStreamClient {

    override suspend fun streamTurn(
        systemPrompt: String,
        messages: List<TurnMessage>,
        imageJpegBase64: String?,
        audioWavBase64: String?,
        onLine: suspend (String) -> Unit,
    ): TurnUsage {
        val lastUser = messages.lastOrNull { it.role == "user" }?.content.orEmpty().lowercase()
        val goalLine = lastUser.lineSequence().firstOrNull { it.startsWith("user goal:") }.orEmpty()

        val scriptedLines = when {
            guideMode || "guide" in goalLine -> listOf(
                """say "Here is where to tap next"""",
                findElementOrCoord(lastUser, preferredIndex = 1, x = 500, y = 260, label = "Tap here"),
                """done "Highlighted next step"""",
            )
            "email" in goalLine || "gmail" in goalLine -> {
                val sendIdx = findElementIndexByWord(lastUser, "send")
                if (sendIdx != null) {
                    listOf(
                        """say "Ready to send your email"""",
                        "tap #$sendIdx",
                        """done "Email sent"""",
                    )
                } else {
                    listOf(
                        """compose_email "alex@example.com" "Meeting tonight" "Are you coming to the meeting tonight?"""",
                        """done "Opened email draft"""",
                    )
                }
            }
            "youtube" in goalLine -> listOf(
                """open_url "https://www.youtube.com/results?search_query=lo-fi+beats"""",
                """done "Opened YouTube search"""",
            )
            "settings" in goalLine || "wifi" in goalLine || "wi-fi" in goalLine -> listOf(
                """open_app "Settings"""",
                """wait 400""",
                """done "Opened Settings"""",
            )
            else -> listOf(
                """say "Demo mode ready — add a Gemini API key in Settings for live screen reasoning"""",
                """done "Demo step complete"""",
            )
        }

        for (line in scriptedLines) {
            currentCoroutineContext().ensureActive()
            delay(180L)
            onLine(line)
        }
        return TurnUsage(inputTokens = 120L, outputTokens = 32L)
    }

    private fun findElementIndexByWord(promptText: String, word: String): Int? {
        val regex = Regex("""(?:\[(\d+)\]|#(\d+))\b[^\n]*\b${Regex.escape(word)}\b""", RegexOption.IGNORE_CASE)
        val match = regex.find(promptText) ?: return null
        return (match.groupValues[1].ifEmpty { match.groupValues[2] }).toIntOrNull()
    }

    private fun findElementOrCoord(
        promptText: String,
        preferredIndex: Int,
        x: Int,
        y: Int,
        label: String,
    ): String {
        val match = Regex("""(?:\[(\d+)\]|#(\d+))\b""").find(promptText)
        val firstIdx = match?.let { (it.groupValues[1].ifEmpty { it.groupValues[2] }).toIntOrNull() }
        return if (firstIdx != null) {
            """guide #$firstIdx "$label""""
        } else {
            """guide $x $y "$label""""
        }
    }
}

private fun extractErrorMessage(body: String, fallback: String): String {
    if (body.isBlank()) return fallback
    return try {
        val el: JsonElement = sseJsonParser.parseToJsonElement(body)
        val obj = el as? JsonObject
        val err = obj?.get("error") as? JsonObject
        val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
            ?: obj?.get("message")?.jsonPrimitive?.contentOrNull
        (msg ?: body).take(200)
    } catch (_: Exception) {
        body.take(200)
    }
}

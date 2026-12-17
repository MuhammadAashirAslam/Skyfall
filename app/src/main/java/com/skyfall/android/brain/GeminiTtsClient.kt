package com.skyfall.android.brain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Base64

/**
 * Pure-JVM Gemini Native TTS (`gemini-2.5-flash-preview-tts`) JSON builder and parser.
 */
object GeminiTtsProtocol {

    const val DEFAULT_TTS_MODEL = "gemini-2.5-flash-preview-tts"
    const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta"
    const val OUTPUT_SAMPLE_RATE = 24_000

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun buildRequestJson(text: String, voiceName: String = "Zephyr"): String {
        val safeVoice = voiceName.trim().ifEmpty { "Zephyr" }
        val payload = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put(
                                "parts",
                                buildJsonArray {
                                    add(buildJsonObject { put("text", text) })
                                },
                            )
                        },
                    )
                },
            )
            put(
                "generationConfig",
                buildJsonObject {
                    put(
                        "responseModalities",
                        buildJsonArray { add(JsonPrimitive("AUDIO")) },
                    )
                    put(
                        "speechConfig",
                        buildJsonObject {
                            put(
                                "voiceConfig",
                                buildJsonObject {
                                    put(
                                        "prebuiltVoiceConfig",
                                        buildJsonObject {
                                            put("voiceName", safeVoice)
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

    fun parseAudioPcm(responseJson: String): ByteArray? {
        if (responseJson.isBlank()) return null
        val obj = try {
            json.parseToJsonElement(responseJson) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null

        val candidates = obj["candidates"] as? JsonArray ?: return null
        for (candEl in candidates) {
            val parts = (candEl as? JsonObject)
                ?.get("content")?.let { it as? JsonObject }
                ?.get("parts")?.let { it as? JsonArray }
                ?: continue
            for (partEl in parts) {
                val part = partEl as? JsonObject ?: continue
                val inlineData = (part["inlineData"] ?: part["inline_data"]) as? JsonObject ?: continue
                val b64 = (inlineData["data"] as? JsonPrimitive)?.contentOrNull ?: continue
                if (b64.isNotBlank()) {
                    val decoded = try {
                        Base64.getDecoder().decode(b64)
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                    if (decoded != null && decoded.isNotEmpty()) {
                        return decoded
                    }
                }
            }
        }
        return null
    }
}

/**
 * Synthesizes crisp natural voice replies (24 kHz mono PCM16LE) via Gemini Native TTS.
 * Returns `null` on failure so callers can seamlessly fall back to Android neural TTS.
 */
class GeminiTtsClient(
    private val httpClient: OkHttpClient,
    private val baseUrl: String = GeminiTtsProtocol.DEFAULT_BASE_URL,
) {

    private val cleanBase = baseUrl.trim().trimEnd('/')

    suspend fun synthesizePcm24k(
        apiKey: String,
        text: String,
        voiceName: String = "Zephyr",
    ): ByteArray? = withContext(Dispatchers.IO) {
        val cleanText = text.trim()
        if (apiKey.isBlank() || cleanText.isEmpty()) return@withContext null

        val url = "$cleanBase/models/${GeminiTtsProtocol.DEFAULT_TTS_MODEL}:generateContent"
        val bodyJson = GeminiTtsProtocol.buildRequestJson(text = cleanText, voiceName = voiceName)
        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", apiKey)
            .header("content-type", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        try {
            val response = httpClient.newCall(request).awaitResponse()
            response.use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val raw = resp.body.string()
                GeminiTtsProtocol.parseAudioPcm(raw)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }
}

package com.skyfall.android.brain

import com.skyfall.android.data.SkyfallSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

data class ProviderPreset(
    val id: String,
    val name: String,
    val subtitle: String,
    val providerType: String,
    val baseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val requiresKey: Boolean = true,
    val keyHint: String = "sk-...",
)

data class FetchModelsResult(
    val ok: Boolean,
    val models: List<String> = emptyList(),
    val latencyMs: Long = 0L,
    val message: String = "",
)

object ProviderCatalog {

    val PRESETS: List<ProviderPreset> = listOf(
        ProviderPreset(
            id = "openrouter",
            name = "OpenRouter",
            subtitle = "Any frontier model via 1 key",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "google/gemini-2.5-flash",
            suggestedModels = listOf(
                "google/gemini-2.5-flash",
                "anthropic/claude-sonnet-4",
                "openai/gpt-4.1-mini",
                "deepseek/deepseek-chat-v3-0324",
            ),
            keyHint = "sk-or-...",
        ),
        ProviderPreset(
            id = "wally",
            name = "Wally",
            subtitle = "RunAnywhere fast inference",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = SkyfallSettings.WALLY_BASE_URL,
            defaultModel = "deepseek-v4.1-flash-fast",
            suggestedModels = listOf(
                "deepseek-v4.1-flash-fast",
                "deepseek-v4.1-flash",
                "kimi-k3",
                "glm-5.3-flash",
                "deepseek-v4-flash-0731",
            ),
            keyHint = "sk-runa-...",
        ),
        ProviderPreset(
            id = "gemini",
            name = "Google Gemini",
            subtitle = "Audio + vision + Live",
            providerType = SkyfallSettings.PROVIDER_GEMINI,
            baseUrl = "",
            defaultModel = SkyfallSettings.DEFAULT_MODEL,
            suggestedModels = SkyfallSettings.PRESET_MODELS,
            keyHint = "AIza...",
        ),
        ProviderPreset(
            id = "openai",
            name = "OpenAI",
            subtitle = "GPT-4.1 / GPT-4o API",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4.1-mini",
            suggestedModels = listOf("gpt-4.1-mini", "gpt-4o-mini", "gpt-4.1"),
            keyHint = "sk-...",
        ),
        ProviderPreset(
            id = "groq",
            name = "Groq",
            subtitle = "Ultra-low latency LPU",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "https://api.groq.com/openai/v1",
            defaultModel = "meta-llama/llama-4-scout-17b-16e-instruct",
            suggestedModels = listOf(
                "meta-llama/llama-4-scout-17b-16e-instruct",
                "llama-3.3-70b-versatile",
            ),
            keyHint = "gsk_...",
        ),
        ProviderPreset(
            id = "fireworks",
            name = "Fireworks AI",
            subtitle = "Fast serverless open weights",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "https://api.fireworks.ai/inference/v1",
            defaultModel = "accounts/fireworks/models/deepseek-v3p1",
            suggestedModels = listOf(
                "accounts/fireworks/models/deepseek-v3p1",
                "accounts/fireworks/models/qwen3-235b-a22b",
            ),
            keyHint = "fw_...",
        ),
        ProviderPreset(
            id = "together",
            name = "Together AI",
            subtitle = "Open vision & chat models",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "https://api.together.xyz/v1",
            defaultModel = "meta-llama/Llama-4-Scout-17B-16E-Instruct",
            suggestedModels = listOf(
                "meta-llama/Llama-4-Scout-17B-16E-Instruct",
                "deepseek-ai/DeepSeek-V3",
            ),
            keyHint = "...",
        ),
        ProviderPreset(
            id = "ollama",
            name = "Ollama / Local",
            subtitle = "Self-hosted on LAN / phone",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "http://192.168.1.100:11434/v1",
            defaultModel = "qwen2.5vl:7b",
            suggestedModels = listOf("qwen2.5vl:7b", "llama3.2:latest", "gemma3:4b"),
            requiresKey = false,
            keyHint = "Optional",
        ),
        ProviderPreset(
            id = "custom",
            name = "Custom OpenAI",
            subtitle = "Any /v1/chat/completions",
            providerType = SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            baseUrl = "",
            defaultModel = "",
            suggestedModels = emptyList(),
            requiresKey = false,
            keyHint = "Optional API token",
        ),
        ProviderPreset(
            id = "demo",
            name = "Offline Demo",
            subtitle = "Local scripted testing",
            providerType = SkyfallSettings.PROVIDER_DEMO,
            baseUrl = "",
            defaultModel = "demo",
            suggestedModels = emptyList(),
            requiresKey = false,
            keyHint = "",
        ),
    )

    fun byId(id: String): ProviderPreset? = PRESETS.firstOrNull { it.id == id }

    fun findPreset(presetId: String, providerType: String, baseUrl: String): ProviderPreset {
        val exact = byId(presetId)
        if (exact != null && exact.providerType == providerType) {
            return exact
        }
        return when (providerType) {
            SkyfallSettings.PROVIDER_DEMO -> byId("demo")!!
            SkyfallSettings.PROVIDER_GEMINI -> byId("gemini")!!
            else -> {
                val normBase = baseUrl.trim().trimEnd('/').lowercase()
                PRESETS.firstOrNull {
                    it.providerType == SkyfallSettings.PROVIDER_OPENAI_COMPAT &&
                        it.baseUrl.isNotEmpty() &&
                        normBase.startsWith(it.baseUrl.lowercase())
                } ?: if ("runanywhere.ai" in normBase) byId("wally")!! else byId("custom")!!
            }
        }
    }
}

object ProviderModelFetcher {

    suspend fun fetchModels(
        httpClient: OkHttpClient,
        providerType: String,
        baseUrl: String,
        apiKey: String,
        geminiBaseUrl: String = GeminiSseClient.DEFAULT_BASE_URL,
    ): FetchModelsResult = withContext(Dispatchers.IO) {
        if (providerType == SkyfallSettings.PROVIDER_DEMO) {
            return@withContext FetchModelsResult(ok = true, message = "Offline Demo mode active")
        }

        val startMs = System.currentTimeMillis()
        val request = if (providerType == SkyfallSettings.PROVIDER_GEMINI) {
            if (apiKey.isBlank()) {
                return@withContext FetchModelsResult(ok = false, message = "Add a Gemini API key first")
            }
            val cleanBase = geminiBaseUrl.trim().trimEnd('/')
            Request.Builder()
                .url("$cleanBase/models")
                .header("x-goog-api-key", apiKey.trim())
                .get()
                .build()
        } else {
            val cleanBase = baseUrl.trim().trimEnd('/')
            if (cleanBase.isBlank()) {
                return@withContext FetchModelsResult(ok = false, message = "Enter a Base URL first")
            }
            val builder = Request.Builder()
                .url("$cleanBase/models")
                .get()
            if (apiKey.isNotBlank()) {
                builder.header("authorization", "Bearer ${apiKey.trim()}")
            }
            builder.build()
        }

        try {
            val response = httpClient.newCall(request).awaitResponse()
            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            response.use { resp ->
                val raw = resp.body.string()
                if (!resp.isSuccessful) {
                    val errMsg = extractJsonError(raw, "HTTP ${resp.code}")
                    return@withContext FetchModelsResult(
                        ok = false,
                        latencyMs = elapsedMs,
                        message = "HTTP ${resp.code}: $errMsg",
                    )
                }
                val parsed = parseModelsList(raw, isGemini = providerType == SkyfallSettings.PROVIDER_GEMINI)
                return@withContext FetchModelsResult(
                    ok = true,
                    models = parsed,
                    latencyMs = elapsedMs,
                    message = if (parsed.isEmpty()) {
                        "Connected ($elapsedMs ms)"
                    } else {
                        "Connected · ${parsed.size} models ($elapsedMs ms)"
                    },
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(1L)
            return@withContext FetchModelsResult(
                ok = false,
                latencyMs = elapsedMs,
                message = e.message?.ifBlank { null } ?: e::class.simpleName ?: "Connection failed",
            )
        }
    }

    private fun parseModelsList(raw: String, isGemini: Boolean): List<String> {
        val root = try {
            sseJsonParser.parseToJsonElement(raw) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        if (isGemini) {
            val models = root["models"] as? JsonArray ?: return emptyList()
            return models.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                val name = obj["name"]?.jsonPrimitive?.contentOrNull?.removePrefix("models/")?.trim()
                    ?: return@mapNotNull null
                name.takeIf { "gemini" in it.lowercase() }
            }.distinct().sorted()
        }

        val data = (root["data"] as? JsonArray) ?: (root["models"] as? JsonArray) ?: return emptyList()
        return data.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            (obj["id"] ?: obj["name"])?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct().sorted()
    }

    private fun extractJsonError(body: String, fallback: String): String {
        if (body.isBlank()) return fallback
        return try {
            val obj = sseJsonParser.parseToJsonElement(body) as? JsonObject
            val err = obj?.get("error") as? JsonObject
            val msg = err?.get("message")?.jsonPrimitive?.contentOrNull
                ?: obj?.get("message")?.jsonPrimitive?.contentOrNull
            (msg ?: body).take(140)
        } catch (_: Exception) {
            body.take(140)
        }
    }
}

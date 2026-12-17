package com.skyfall.android.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.skyfallSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "skyfall_settings",
)

data class SkyfallSettings(
    val presetId: String = "gemini",
    val provider: String = PROVIDER_GEMINI,
    val apiKey: String = "",
    val baseUrl: String = "",
    val model: String = DEFAULT_MODEL,
    val liveModel: String = DEFAULT_LIVE_MODEL,
    val liveIdleTimeoutSec: Int = DEFAULT_LIVE_IDLE_TIMEOUT_SEC,
    val guideMode: Boolean = false,
    val autoConfirmSend: Boolean = false,
    val speakReplies: Boolean = true,
    val voiceName: String = DEFAULT_VOICE_NAME,
    val directGeminiAudio: Boolean = true,
    val dynamicPillEnabled: Boolean = true,
    val wakeWordEnabled: Boolean = false,
    val themeMode: String = THEME_SYSTEM,
    val accentKey: String = ACCENT_MONOCHROME,
    val customSystemPrompt: String = "",
    val maxTurns: Int = DEFAULT_MAX_TURNS,
    val visionEnabled: Boolean = true,
    val customShortcuts: List<String> = DEFAULT_SHORTCUTS,
    val budgetUsd: Double = 15.0,
    val estimatedSpentUsd: Double = 0.0,
    val totalInputTokens: Long = 0L,
    val totalOutputTokens: Long = 0L,
) {
    companion object {
        const val PROVIDER_GEMINI = "gemini"
        const val PROVIDER_OPENAI_COMPAT = "openai_compat"
        const val PROVIDER_DEMO = "demo"

        const val DEFAULT_MODEL = "gemini-2.5-flash"
        const val DEFAULT_LIVE_MODEL = "gemini-2.5-flash-native-audio-preview-12-2025"
        const val DEFAULT_LIVE_IDLE_TIMEOUT_SEC = 45

        val PRESET_MODELS: List<String> = listOf(
            "gemini-2.5-flash",
            "gemini-2.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.7-flash",
            "gemini-4-flash",
        )

        val PRESET_LIVE_MODELS: List<String> = listOf(
            "gemini-2.5-flash-native-audio-preview-12-2025",
            "gemini-4-live",
        )

        const val DEFAULT_VOICE_NAME = "Zephyr"
        val PRESET_VOICES: List<String> = listOf("Zephyr", "Puck", "Kore", "Aoede", "Fenrir")

        const val WALLY_BASE_URL = "https://inference-prod.runanywhere.ai/v1"
        val PRESET_OPENAI_COMPAT_MODELS: List<String> = listOf(
            "deepseek-v4.1-flash-fast",
            "deepseek-v4.1-flash",
            "kimi-k3",
            "glm-5.3-flash",
            "deepseek-v4-flash-0731",
        )

        const val THEME_SYSTEM = "system"
        const val THEME_DARK = "dark"
        const val THEME_LIGHT = "light"

        const val ACCENT_MONOCHROME = "monochrome"
        const val ACCENT_AMBER = "amber"
        const val ACCENT_TERRACOTTA = "terracotta"
        const val ACCENT_SAGE = "sage"
        const val ACCENT_COBALT = "cobalt"

        const val DEFAULT_MAX_TURNS = 10

        val DEFAULT_SHORTCUTS: List<String> = listOf(
            "Open YouTube and search lo-fi beats",
            "Open Settings",
            "Go to github.com",
            "Scroll down",
        )

        fun estimateCostUsd(model: String, inputTokens: Long, outputTokens: Long): Double {
            val lower = model.lowercase()
            val (inPerMillion, outPerMillion) = when {
                "flash-lite" in lower -> 0.075 to 0.30
                "flash" in lower -> 0.15 to 0.60
                "pro" in lower -> 1.25 to 5.00
                "deepseek" in lower || "glm" in lower || "qwen" in lower -> 0.20 to 0.90
                else -> 0.25 to 1.00
            }
            return (inputTokens.coerceAtLeast(0L) / 1_000_000.0) * inPerMillion +
                (outputTokens.coerceAtLeast(0L) / 1_000_000.0) * outPerMillion
        }

        fun estimateLiveCostUsd(
            inAudioTokens: Long,
            inImageTokens: Long,
            inTextTokens: Long,
            outAudioTokens: Long,
            outTextTokens: Long,
        ): Double {
            return (inAudioTokens.coerceAtLeast(0L) / 1_000_000.0) * 3.00 +
                (inImageTokens.coerceAtLeast(0L) / 1_000_000.0) * 1.00 +
                (inTextTokens.coerceAtLeast(0L) / 1_000_000.0) * 0.75 +
                (outAudioTokens.coerceAtLeast(0L) / 1_000_000.0) * 12.00 +
                (outTextTokens.coerceAtLeast(0L) / 1_000_000.0) * 4.50
        }
    }
}

class SettingsStore(private val context: Context) {

    internal val appContext: Context
        get() = context.applicationContext ?: context

    private object Keys {
        val PRESET_ID = stringPreferencesKey("preset_id")
        val PROVIDER = stringPreferencesKey("provider")
        val API_KEY = stringPreferencesKey("api_key")
        val BASE_URL = stringPreferencesKey("base_url")
        val MODEL = stringPreferencesKey("model")
        val LIVE_MODEL = stringPreferencesKey("live_model")
        val LIVE_IDLE_TIMEOUT_SEC = intPreferencesKey("live_idle_timeout_sec")
        val GUIDE_MODE = booleanPreferencesKey("guide_mode")
        val AUTO_CONFIRM_SEND = booleanPreferencesKey("auto_confirm_send")
        val SPEAK_REPLIES = booleanPreferencesKey("speak_replies")
        val VOICE_NAME = stringPreferencesKey("voice_name")
        val DIRECT_GEMINI_AUDIO = booleanPreferencesKey("direct_gemini_audio")
        val DYNAMIC_PILL_ENABLED = booleanPreferencesKey("dynamic_pill_enabled")
        val WAKE_WORD_ENABLED = booleanPreferencesKey("wake_word_enabled")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT_KEY = stringPreferencesKey("accent_key")
        val CUSTOM_SYSTEM_PROMPT = stringPreferencesKey("custom_system_prompt")
        val MAX_TURNS = intPreferencesKey("max_turns")
        val VISION_ENABLED = booleanPreferencesKey("vision_enabled")
        val CUSTOM_SHORTCUTS = stringPreferencesKey("custom_shortcuts")
        val BUDGET_USD = doublePreferencesKey("budget_usd")
        val ESTIMATED_SPENT_USD = doublePreferencesKey("estimated_spent_usd")
        val TOTAL_INPUT_TOKENS = longPreferencesKey("total_input_tokens")
        val TOTAL_OUTPUT_TOKENS = longPreferencesKey("total_output_tokens")
    }

    val settingsFlow: Flow<SkyfallSettings> = context.skyfallSettingsDataStore.data.map { prefs ->
        val rawShortcuts = prefs[Keys.CUSTOM_SHORTCUTS]
        val parsedShortcuts = if (rawShortcuts == null) {
            SkyfallSettings.DEFAULT_SHORTCUTS
        } else {
            rawShortcuts.lines().map { it.trim() }.filter { it.isNotEmpty() }
        }
        SkyfallSettings(
            presetId = prefs[Keys.PRESET_ID] ?: (prefs[Keys.PROVIDER] ?: "gemini"),
            provider = prefs[Keys.PROVIDER] ?: SkyfallSettings.PROVIDER_GEMINI,
            apiKey = SecretVault.decrypt(prefs[Keys.API_KEY] ?: ""),
            baseUrl = prefs[Keys.BASE_URL] ?: "",
            model = prefs[Keys.MODEL] ?: SkyfallSettings.DEFAULT_MODEL,
            liveModel = prefs[Keys.LIVE_MODEL] ?: SkyfallSettings.DEFAULT_LIVE_MODEL,
            liveIdleTimeoutSec = prefs[Keys.LIVE_IDLE_TIMEOUT_SEC]
                ?: SkyfallSettings.DEFAULT_LIVE_IDLE_TIMEOUT_SEC,
            guideMode = prefs[Keys.GUIDE_MODE] ?: false,
            autoConfirmSend = prefs[Keys.AUTO_CONFIRM_SEND] ?: false,
            speakReplies = prefs[Keys.SPEAK_REPLIES] ?: true,
            voiceName = prefs[Keys.VOICE_NAME]?.takeIf { it.isNotBlank() } ?: SkyfallSettings.DEFAULT_VOICE_NAME,
            directGeminiAudio = prefs[Keys.DIRECT_GEMINI_AUDIO] ?: true,
            dynamicPillEnabled = prefs[Keys.DYNAMIC_PILL_ENABLED] ?: true,
            wakeWordEnabled = prefs[Keys.WAKE_WORD_ENABLED] ?: false,
            themeMode = prefs[Keys.THEME_MODE] ?: SkyfallSettings.THEME_SYSTEM,
            accentKey = prefs[Keys.ACCENT_KEY] ?: SkyfallSettings.ACCENT_MONOCHROME,
            customSystemPrompt = prefs[Keys.CUSTOM_SYSTEM_PROMPT] ?: "",
            maxTurns = (prefs[Keys.MAX_TURNS] ?: SkyfallSettings.DEFAULT_MAX_TURNS).coerceIn(1, 25),
            visionEnabled = prefs[Keys.VISION_ENABLED] ?: true,
            customShortcuts = parsedShortcuts,
            budgetUsd = prefs[Keys.BUDGET_USD] ?: 15.0,
            estimatedSpentUsd = prefs[Keys.ESTIMATED_SPENT_USD] ?: 0.0,
            totalInputTokens = prefs[Keys.TOTAL_INPUT_TOKENS] ?: 0L,
            totalOutputTokens = prefs[Keys.TOTAL_OUTPUT_TOKENS] ?: 0L,
        )
    }

    suspend fun setProvider(provider: String) {
        val normalized = when (provider) {
            SkyfallSettings.PROVIDER_GEMINI,
            SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            SkyfallSettings.PROVIDER_DEMO,
            -> provider
            else -> SkyfallSettings.PROVIDER_GEMINI
        }
        context.skyfallSettingsDataStore.edit { it[Keys.PROVIDER] = normalized }
    }

    suspend fun setPresetId(presetId: String) {
        context.skyfallSettingsDataStore.edit { it[Keys.PRESET_ID] = presetId.trim() }
    }

    suspend fun applyProviderPreset(
        presetId: String,
        provider: String,
        baseUrl: String,
        defaultModel: String,
    ) {
        val normalizedProvider = when (provider) {
            SkyfallSettings.PROVIDER_GEMINI,
            SkyfallSettings.PROVIDER_OPENAI_COMPAT,
            SkyfallSettings.PROVIDER_DEMO,
            -> provider
            else -> SkyfallSettings.PROVIDER_OPENAI_COMPAT
        }
        context.skyfallSettingsDataStore.edit { prefs ->
            prefs[Keys.PRESET_ID] = presetId.trim()
            prefs[Keys.PROVIDER] = normalizedProvider
            if (normalizedProvider == SkyfallSettings.PROVIDER_OPENAI_COMPAT) {
                if (baseUrl.isNotBlank() || presetId == "custom") {
                    prefs[Keys.BASE_URL] = baseUrl.trim().trimEnd('/')
                }
            }
            if (defaultModel.isNotBlank()) {
                prefs[Keys.MODEL] = defaultModel.trim()
            }
        }
    }

    suspend fun setThemeMode(mode: String) {
        val normalized = when (mode) {
            SkyfallSettings.THEME_DARK,
            SkyfallSettings.THEME_LIGHT,
            -> mode
            else -> SkyfallSettings.THEME_SYSTEM
        }
        context.skyfallSettingsDataStore.edit { it[Keys.THEME_MODE] = normalized }
    }

    suspend fun setAccentKey(key: String) {
        val normalized = when (key) {
            SkyfallSettings.ACCENT_AMBER,
            SkyfallSettings.ACCENT_TERRACOTTA,
            SkyfallSettings.ACCENT_SAGE,
            SkyfallSettings.ACCENT_COBALT,
            -> key
            else -> SkyfallSettings.ACCENT_MONOCHROME
        }
        context.skyfallSettingsDataStore.edit { it[Keys.ACCENT_KEY] = normalized }
    }

    suspend fun setCustomSystemPrompt(prompt: String) {
        context.skyfallSettingsDataStore.edit { it[Keys.CUSTOM_SYSTEM_PROMPT] = prompt }
    }

    suspend fun setMaxTurns(turns: Int) {
        context.skyfallSettingsDataStore.edit { it[Keys.MAX_TURNS] = turns.coerceIn(1, 25) }
    }

    suspend fun setVisionEnabled(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.VISION_ENABLED] = enabled }
    }

    suspend fun setCustomShortcuts(shortcuts: List<String>) {
        val cleaned = shortcuts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        context.skyfallSettingsDataStore.edit {
            it[Keys.CUSTOM_SHORTCUTS] = cleaned.joinToString("\n")
        }
    }

    suspend fun setApiKey(apiKey: String) {
        val trimmed = apiKey.trim()
        val stored = if (trimmed.isEmpty()) "" else SecretVault.encrypt(trimmed)
        context.skyfallSettingsDataStore.edit { it[Keys.API_KEY] = stored }
    }

    suspend fun setBaseUrl(baseUrl: String) {
        context.skyfallSettingsDataStore.edit { it[Keys.BASE_URL] = baseUrl.trim().trimEnd('/') }
    }

    suspend fun setModel(model: String) {
        val trimmed = model.trim()
        if (trimmed.isNotEmpty()) {
            context.skyfallSettingsDataStore.edit { it[Keys.MODEL] = trimmed }
        }
    }

    suspend fun setLiveModel(model: String) {
        val trimmed = model.trim()
        if (trimmed.isNotEmpty()) {
            context.skyfallSettingsDataStore.edit { it[Keys.LIVE_MODEL] = trimmed }
        }
    }

    suspend fun setLiveIdleTimeoutSec(seconds: Int) {
        context.skyfallSettingsDataStore.edit {
            it[Keys.LIVE_IDLE_TIMEOUT_SEC] = seconds.coerceIn(5, 600)
        }
    }

    suspend fun setGuideMode(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.GUIDE_MODE] = enabled }
    }

    suspend fun setAutoConfirmSend(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.AUTO_CONFIRM_SEND] = enabled }
    }

    suspend fun setSpeakReplies(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.SPEAK_REPLIES] = enabled }
    }

    suspend fun setVoiceName(voice: String) {
        val trimmed = voice.trim()
        if (trimmed.isNotEmpty()) {
            context.skyfallSettingsDataStore.edit { it[Keys.VOICE_NAME] = trimmed }
        }
    }

    suspend fun setDirectGeminiAudio(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.DIRECT_GEMINI_AUDIO] = enabled }
    }

    suspend fun setDynamicPillEnabled(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.DYNAMIC_PILL_ENABLED] = enabled }
    }

    suspend fun setWakeWordEnabled(enabled: Boolean) {
        context.skyfallSettingsDataStore.edit { it[Keys.WAKE_WORD_ENABLED] = enabled }
    }

    suspend fun setBudgetUsd(budgetUsd: Double) {
        context.skyfallSettingsDataStore.edit { it[Keys.BUDGET_USD] = budgetUsd.coerceAtLeast(0.0) }
    }

    suspend fun resetUsage() {
        context.skyfallSettingsDataStore.edit {
            it[Keys.ESTIMATED_SPENT_USD] = 0.0
            it[Keys.TOTAL_INPUT_TOKENS] = 0L
            it[Keys.TOTAL_OUTPUT_TOKENS] = 0L
        }
    }

    suspend fun recordTokenUsage(model: String, inputTokens: Long, outputTokens: Long) {
        val safeIn = inputTokens.coerceAtLeast(0L)
        val safeOut = outputTokens.coerceAtLeast(0L)
        if (safeIn == 0L && safeOut == 0L) return
        val deltaUsd = SkyfallSettings.estimateCostUsd(model, safeIn, safeOut)
        context.skyfallSettingsDataStore.edit { prefs ->
            prefs[Keys.TOTAL_INPUT_TOKENS] = (prefs[Keys.TOTAL_INPUT_TOKENS] ?: 0L) + safeIn
            prefs[Keys.TOTAL_OUTPUT_TOKENS] = (prefs[Keys.TOTAL_OUTPUT_TOKENS] ?: 0L) + safeOut
            prefs[Keys.ESTIMATED_SPENT_USD] = (prefs[Keys.ESTIMATED_SPENT_USD] ?: 0.0) + deltaUsd
        }
    }

    suspend fun recordLiveUsage(
        inAudioTokens: Long,
        inImageTokens: Long,
        inTextTokens: Long,
        outAudioTokens: Long,
        outTextTokens: Long,
    ) {
        val safeInAudio = inAudioTokens.coerceAtLeast(0L)
        val safeInImage = inImageTokens.coerceAtLeast(0L)
        val safeInText = inTextTokens.coerceAtLeast(0L)
        val safeOutAudio = outAudioTokens.coerceAtLeast(0L)
        val safeOutText = outTextTokens.coerceAtLeast(0L)
        val totalIn = safeInAudio + safeInImage + safeInText
        val totalOut = safeOutAudio + safeOutText
        if (totalIn == 0L && totalOut == 0L) return
        val deltaUsd = SkyfallSettings.estimateLiveCostUsd(
            inAudioTokens = safeInAudio,
            inImageTokens = safeInImage,
            inTextTokens = safeInText,
            outAudioTokens = safeOutAudio,
            outTextTokens = safeOutText,
        )
        context.skyfallSettingsDataStore.edit { prefs ->
            prefs[Keys.TOTAL_INPUT_TOKENS] = (prefs[Keys.TOTAL_INPUT_TOKENS] ?: 0L) + totalIn
            prefs[Keys.TOTAL_OUTPUT_TOKENS] = (prefs[Keys.TOTAL_OUTPUT_TOKENS] ?: 0L) + totalOut
            prefs[Keys.ESTIMATED_SPENT_USD] = (prefs[Keys.ESTIMATED_SPENT_USD] ?: 0.0) + deltaUsd
        }
    }
}

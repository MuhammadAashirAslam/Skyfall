package com.skyfall.android

import android.app.Application
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.skyfall.android.accessibility.SkyfallAccessibilityService
import com.skyfall.android.brain.AgentCoordinator
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.data.SettingsStore
import com.skyfall.android.data.SkyfallSettings
import com.skyfall.android.overlay.DynamicIslandOverlay
import com.skyfall.android.ui.MainActivity
import com.skyfall.android.voice.VoiceController
import com.skyfall.android.voice.VoiceRuntimeConfig
import com.skyfall.android.voice.WakeWordEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class SkyfallApp : Application() {

    lateinit var settingsStore: SettingsStore
        private set

    lateinit var coordinator: AgentCoordinator
        private set

    lateinit var voiceController: VoiceController
        private set

    lateinit var wakeWordEngine: WakeWordEngine
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var dynamicPillEnabled: Boolean = true

    @Volatile
    private var latestSettings: SkyfallSettings = SkyfallSettings()
    private var overlay: DynamicIslandOverlay? = null

    override fun onCreate() {
        super.onCreate()
        settingsStore = SettingsStore(this)
        coordinator = AgentCoordinator(settingsStore = settingsStore)
        voiceController = VoiceController(
            context = this,
            runtimeConfigProvider = {
                val s = latestSettings
                val isGemini = s.provider == SkyfallSettings.PROVIDER_GEMINI && s.apiKey.isNotBlank()
                VoiceRuntimeConfig(
                    directGeminiAudio = isGemini && s.directGeminiAudio,
                    geminiApiKey = if (isGemini) s.apiKey else "",
                    voiceName = s.voiceName,
                    isConfirming = coordinator.uiState.value.phase == AgentPhase.CONFIRMING,
                )
            },
        )
        wakeWordEngine = WakeWordEngine(this, coordinator.uiState)

        coordinator.attachBridgeHooks()
        ServiceBridge.onStartListeningRequest = { voiceController.startListening() }
        ServiceBridge.onCancelListeningRequest = { voiceController.cancelListening() }
        ServiceBridge.onSpeakReply = { text -> voiceController.speak(text) }
        ServiceBridge.onOpenMainApp = {
            val intent = Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }

        SkyfallAccessibilityService.onServiceOverlayAttach = { service ->
            runOnMain { attachOverlayIfEnabled(service) }
        }
        SkyfallAccessibilityService.onServiceOverlayDetach = {
            runOnMain { detachOverlay() }
        }

        appScope.launch {
            settingsStore.settingsFlow.collect { settings ->
                latestSettings = settings
            }
        }

        appScope.launch {
            settingsStore.settingsFlow
                .map { it.dynamicPillEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    dynamicPillEnabled = enabled
                    if (enabled) {
                        SkyfallAccessibilityService.instance?.let { attachOverlayIfEnabled(it) }
                    } else {
                        detachOverlay()
                    }
                }
        }

        appScope.launch {
            settingsStore.settingsFlow
                .map { it.wakeWordEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    wakeWordEngine.setEnabled(enabled)
                }
        }

        // Handle case where service connected before Application callback finished registering.
        SkyfallAccessibilityService.instance?.let { service ->
            runOnMain { attachOverlayIfEnabled(service) }
        }
    }

    private fun attachOverlayIfEnabled(service: SkyfallAccessibilityService) {
        if (!dynamicPillEnabled) {
            detachOverlay()
            return
        }
        if (overlay == null) {
            overlay = DynamicIslandOverlay(
                context = service,
                uiState = coordinator.uiState,
            )
        }
        ServiceBridge.overlayHooks = overlay
        overlay?.show()
    }

    private fun detachOverlay() {
        val current = overlay
        overlay = null
        if (ServiceBridge.overlayHooks === current) {
            ServiceBridge.overlayHooks = null
        }
        current?.destroy()
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }
}

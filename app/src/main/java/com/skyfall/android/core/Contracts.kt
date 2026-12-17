package com.skyfall.android.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ScreenBounds(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val isEmpty: Boolean get() = width <= 0 || height <= 0

    fun clippedTo(maxW: Int, maxH: Int): ScreenBounds = ScreenBounds(
        left = left.coerceIn(0, maxW),
        top = top.coerceIn(0, maxH),
        right = right.coerceIn(0, maxW),
        bottom = bottom.coerceIn(0, maxH),
    )
}

data class ActionResult(
    val ok: Boolean,
    val message: String = "",
    val targetBounds: ScreenBounds? = null,
    val stoppedReason: String? = null,
)

enum class AgentPhase {
    IDLE,
    LISTENING,
    THINKING,
    ACTING,
    CONFIRMING,
    GUIDING,
    LIVE,
    DONE,
    ERROR,
}

data class ActionLogEntry(
    val id: Long,
    val timestampMs: Long,
    val source: String, // "LOCAL", "GEMINI", "OPENAI", "SAFETY", "GUIDE", "VOICE"
    val label: String,
    val detail: String = "",
    val latencyMs: Long? = null,
    val isError: Boolean = false,
)

data class AgentUiState(
    val phase: AgentPhase = AgentPhase.IDLE,
    val statusText: String = "Ready",
    val partialTranscript: String = "",
    val stepLabel: String = "",
    val targetLabel: String = "",
    val targetBounds: ScreenBounds? = null,
    val elapsedMs: Long = 0L,
    val confirmReason: String = "",
    val isGuideMode: Boolean = false,
    val isLiveSession: Boolean = false,
    val liveSecondsElapsed: Int = 0,
    val lastLatencyLabel: String = "—",
    val logs: List<ActionLogEntry> = emptyList(),
)

/**
 * Abstracted compressed screen snapshot passed from the accessibility layer to the brain.
 */
data class ScreenObservation(
    val text: String,
    val packageName: String?,
    val displayWidth: Int,
    val displayHeight: Int,
    val elementCount: Int,
    val elementsByIndex: Map<Int, ElementSummary>,
    val screenshotJpegBase64: String? = null,
    val captureBlocked: Boolean = false,
)

data class ElementSummary(
    val index: Int,
    val label: String,
    val fullLabel: String,
    val className: String,
    val bounds: ScreenBounds,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val password: Boolean,
    val viewId: String? = null,
)

interface DeviceControlBackend {
    suspend fun readScreen(includeScreenshot: Boolean = false): ScreenObservation
    suspend fun readScreenHash(): Int
    suspend fun waitForSettle(waitForChange: Boolean = true, timeoutMs: Long = 1500L)
    suspend fun tapIndex(index: Int, observation: ScreenObservation): ActionResult
    suspend fun tapPoint(x: Int, y: Int): ActionResult
    suspend fun typeText(index: Int?, text: String, observation: ScreenObservation): ActionResult
    suspend fun pressEnter(): ActionResult
    suspend fun scroll(direction: String): ActionResult
    suspend fun globalAction(action: String): ActionResult
    suspend fun openApp(name: String): ActionResult
    suspend fun openUrl(url: String): ActionResult
    suspend fun composeEmail(to: String, subject: String, body: String): ActionResult
    suspend fun findAndSearchInApp(query: String): ActionResult
}

interface OverlayHooks {
    fun setCaptureHidden(hidden: Boolean)
}

/**
 * Central process-wide bridge connecting the AccessibilityService, Coordinator, Voice, and Overlay.
 */
object ServiceBridge {
    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    @Volatile
    var deviceBackend: DeviceControlBackend? = null

    @Volatile
    var overlayHooks: OverlayHooks? = null

    @Volatile
    var onSubmitVoiceOrText: ((String) -> Unit)? = null

    @Volatile
    var onSubmitAudioCommand: ((String) -> Unit)? = null

    @Volatile
    var onPartialVoice: ((String) -> Unit)? = null

    @Volatile
    var onListeningStateChanged: ((Boolean) -> Unit)? = null

    @Volatile
    var onStartListeningRequest: (() -> Unit)? = null

    @Volatile
    var onCancelListeningRequest: (() -> Unit)? = null

    @Volatile
    var onStopAllRequest: (() -> Unit)? = null

    @Volatile
    var onConfirmDecision: ((Boolean) -> Unit)? = null

    @Volatile
    var onSpeakReply: ((String) -> Unit)? = null

    @Volatile
    var onOpenMainApp: (() -> Unit)? = null

    @Volatile
    var onToggleLiveModeRequest: (() -> Unit)? = null

    @Volatile
    var onStopLiveModeRequest: (() -> Unit)? = null

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }
}

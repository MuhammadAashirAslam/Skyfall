package com.skyfall.android.brain

import com.skyfall.android.core.ActionResult
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.DeviceControlBackend
import com.skyfall.android.core.ElementSummary
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.data.SkyfallSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCoordinatorTest {

    private class FakeBackend : DeviceControlBackend {
        val actions = mutableListOf<String>()
        var observation = ScreenObservation(
            text = "app: com.google.android.gm | screen 1080x2400\n[1] Button \"Send\" clickable (950,150)",
            packageName = "com.google.android.gm",
            displayWidth = 1080,
            displayHeight = 2400,
            elementCount = 1,
            elementsByIndex = mapOf(
                1 to ElementSummary(
                    index = 1,
                    label = "Send",
                    fullLabel = "Send",
                    className = "Button",
                    bounds = ScreenBounds(900, 100, 1000, 200),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    password = false,
                ),
            ),
        )

        override suspend fun readScreen(includeScreenshot: Boolean): ScreenObservation = observation
        override suspend fun readScreenHash(): Int = observation.text.hashCode()
        override suspend fun waitForSettle(waitForChange: Boolean, timeoutMs: Long) {}

        override suspend fun tapIndex(index: Int, observation: ScreenObservation): ActionResult {
            actions += "tapIndex:$index"
            return ActionResult(ok = true, message = "Tapped #$index", targetBounds = observation.elementsByIndex[index]?.bounds)
        }

        override suspend fun tapPoint(x: Int, y: Int): ActionResult {
            actions += "tapPoint:$x,$y"
            return ActionResult(ok = true, message = "Tapped ($x,$y)")
        }

        override suspend fun typeText(index: Int?, text: String, observation: ScreenObservation): ActionResult {
            actions += "typeText:$index:$text"
            return ActionResult(ok = true, message = "Typed")
        }

        override suspend fun pressEnter(): ActionResult {
            actions += "pressEnter"
            return ActionResult(ok = true, message = "Enter")
        }

        override suspend fun scroll(direction: String): ActionResult {
            actions += "scroll:$direction"
            return ActionResult(ok = true, message = "Scrolled $direction")
        }

        override suspend fun globalAction(action: String): ActionResult {
            actions += "global:$action"
            return ActionResult(ok = true, message = "Global $action")
        }

        override suspend fun openApp(name: String): ActionResult {
            actions += "openApp:$name"
            return ActionResult(ok = true, message = "Opened $name")
        }

        override suspend fun openUrl(url: String): ActionResult {
            actions += "openUrl:$url"
            return ActionResult(ok = true, message = "Opened $url")
        }

        override suspend fun composeEmail(to: String, subject: String, body: String): ActionResult {
            actions += "composeEmail:$to|$subject|$body"
            return ActionResult(ok = true, message = "Draft ready")
        }

        override suspend fun findAndSearchInApp(query: String): ActionResult {
            actions += "searchInApp:$query"
            return ActionResult(ok = true, message = "Searched $query")
        }
    }

    @After
    fun tearDown() {
        ServiceBridge.deviceBackend = null
    }

    private suspend fun waitUntil(predicate: () -> Boolean) {
        withTimeout(3_000L) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    @Test
    fun smoke1_youtubeSearchRunsTier0WithZeroLlmCalls() = runBlocking {
        val backend = FakeBackend()
        ServiceBridge.deviceBackend = backend
        var llmCalls = 0
        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(SkyfallSettings(provider = SkyfallSettings.PROVIDER_DEMO)),
            recordTokenUsage = { _, _, _ -> },
            clientFactory = {
                object : LlmStreamClient {
                    override suspend fun streamTurn(
                        systemPrompt: String,
                        messages: List<TurnMessage>,
                        imageJpegBase64: String?,
                        audioWavBase64: String?,
                        onLine: suspend (String) -> Unit,
                    ): TurnUsage {
                        llmCalls++
                        return TurnUsage()
                    }
                }
            },
        )

        coord.submitCommand("Go to youtube.com and search lo-fi hip hop")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }

        assertEquals(0, llmCalls)
        assertEquals(listOf("openUrl:https://www.youtube.com/results?search_query=lo-fi+hip+hop"), backend.actions)
        coord.stopAll()
    }

    @Test
    fun smoke2And3_gmailSearchAndScrollBackRunTier0() = runBlocking {
        val backend = FakeBackend()
        ServiceBridge.deviceBackend = backend
        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(SkyfallSettings(provider = SkyfallSettings.PROVIDER_DEMO)),
            recordTokenUsage = { _, _, _ -> },
        )

        coord.submitCommand("Open Gmail and search for receipt")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertEquals(listOf("openApp:Gmail", "searchInApp:receipt"), backend.actions)

        backend.actions.clear()
        coord.submitCommand("Scroll down")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        coord.submitCommand("Go back")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }

        assertEquals(listOf("scroll:down", "global:back"), backend.actions)
        coord.stopAll()
    }

    @Test
    fun smoke4_emailAndClickSendPausesAtSafetyGateAndRespectsConfirm() = runBlocking {
        val backend = FakeBackend()
        ServiceBridge.deviceBackend = backend
        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(
                SkyfallSettings(provider = SkyfallSettings.PROVIDER_GEMINI, apiKey = "k", autoConfirmSend = false),
            ),
            recordTokenUsage = { _, _, _ -> },
            clientFactory = {
                object : LlmStreamClient {
                    override suspend fun streamTurn(
                        systemPrompt: String,
                        messages: List<TurnMessage>,
                        imageJpegBase64: String?,
                        audioWavBase64: String?,
                        onLine: suspend (String) -> Unit,
                    ): TurnUsage {
                        onLine("tap #1")
                        onLine("done \"Email sent\"")
                        return TurnUsage(10, 5)
                    }
                }
            },
        )

        coord.submitCommand("Open Gmail, write an email to test@example.com saying hi, and click send")
        waitUntil { coord.uiState.value.phase == AgentPhase.CONFIRMING }

        // Must NOT have tapped Send while awaiting user confirmation
        assertTrue(backend.actions.none { it.startsWith("tapIndex") })
        assertTrue(backend.actions.first().startsWith("composeEmail:test@example.com|"))

        // Approve -> taps #1 and finishes
        ServiceBridge.onConfirmDecision?.invoke(true)
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertTrue("tapIndex:1" in backend.actions)

        // Deny on second run -> never taps #1
        backend.actions.clear()
        coord.submitCommand("Open Gmail, write an email to test@example.com saying hi, and click send")
        waitUntil { coord.uiState.value.phase == AgentPhase.CONFIRMING }
        ServiceBridge.onConfirmDecision?.invoke(false)
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertTrue(backend.actions.none { it.startsWith("tapIndex") })
        coord.stopAll()
    }

    @Test
    fun smoke5_guideModeDrawsHighlightAndNeverExecutesMutatingTap() = runBlocking {
        val backend = FakeBackend()
        backend.observation = ScreenObservation(
            text = "app: com.android.settings | screen 1080x2400\n[1] Switch \"Dark mode\" clickable (900,600)",
            packageName = "com.android.settings",
            displayWidth = 1080,
            displayHeight = 2400,
            elementCount = 1,
            elementsByIndex = mapOf(
                1 to ElementSummary(
                    index = 1,
                    label = "Dark mode",
                    fullLabel = "Dark mode",
                    className = "Switch",
                    bounds = ScreenBounds(800, 550, 1000, 650),
                    clickable = true,
                    editable = false,
                    scrollable = false,
                    password = false,
                ),
            ),
        )
        ServiceBridge.deviceBackend = backend

        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(
                SkyfallSettings(provider = SkyfallSettings.PROVIDER_GEMINI, apiKey = "k", guideMode = true),
            ),
            recordTokenUsage = { _, _, _ -> },
            clientFactory = {
                object : LlmStreamClient {
                    override suspend fun streamTurn(
                        systemPrompt: String,
                        messages: List<TurnMessage>,
                        imageJpegBase64: String?,
                        audioWavBase64: String?,
                        onLine: suspend (String) -> Unit,
                    ): TurnUsage {
                        // Even if model emits a tap, Guide Mode must block it and only show highlight
                        onLine("guide #1 \"Tap Dark Mode\"")
                        onLine("tap #1")
                        onLine("done \"Highlighted Dark Mode\"")
                        return TurnUsage(10, 8)
                    }
                }
            },
        )

        coord.submitCommand("How do I turn on dark mode?")
        waitUntil { coord.uiState.value.phase == AgentPhase.GUIDING || coord.uiState.value.phase == AgentPhase.DONE }
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }

        assertTrue(backend.actions.isEmpty())
        assertEquals(ScreenBounds(800, 550, 1000, 650), coord.uiState.value.targetBounds)
        coord.stopAll()
    }

    @Test
    fun smoke6_speculativeLaunchOpensMidSentenceAndDeduplicates() = runBlocking {
        val backend = FakeBackend()
        ServiceBridge.deviceBackend = backend
        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(SkyfallSettings(provider = SkyfallSettings.PROVIDER_DEMO)),
            recordTokenUsage = { _, _, _ -> },
        )

        // 1. Mid-sentence partial opens WhatsApp while still staying in LISTENING phase
        coord.onListeningStateChanged(true)
        coord.onPartialVoice("open whatsapp")
        waitUntil { backend.actions == listOf("openApp:WhatsApp") }
        assertEquals(AgentPhase.LISTENING, coord.uiState.value.phase)

        // 2. Final utterance completes; WhatsApp is NOT opened a second time, only SearchInApp runs
        coord.submitCommand("Open WhatsApp and search Sarah")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertEquals(listOf("openApp:WhatsApp", "searchInApp:Sarah"), backend.actions)

        // 3. Single-clause final utterance deduplicates completely too
        backend.actions.clear()
        coord.onListeningStateChanged(true)
        coord.onPartialVoice("open linkedin")
        waitUntil { backend.actions == listOf("openApp:LinkedIn") }
        assertEquals(AgentPhase.LISTENING, coord.uiState.value.phase)

        coord.submitCommand("Open LinkedIn")
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertEquals(listOf("openApp:LinkedIn"), backend.actions)
        coord.stopAll()
    }

    @Test
    fun smoke7_directAudioCommandParsesHeardAndExecutes() = runBlocking {
        val backend = FakeBackend()
        ServiceBridge.deviceBackend = backend
        var receivedAudio: String? = null
        val coord = AgentCoordinator(
            settingsFlow = MutableStateFlow(
                SkyfallSettings(provider = SkyfallSettings.PROVIDER_GEMINI, apiKey = "k", autoConfirmSend = false),
            ),
            recordTokenUsage = { _, _, _ -> },
            clientFactory = {
                object : LlmStreamClient {
                    override suspend fun streamTurn(
                        systemPrompt: String,
                        messages: List<TurnMessage>,
                        imageJpegBase64: String?,
                        audioWavBase64: String?,
                        onLine: suspend (String) -> Unit,
                    ): TurnUsage {
                        receivedAudio = audioWavBase64
                        onLine("""heard "Tap send"""")
                        onLine("tap #1")
                        onLine("""done "Sent"""")
                        return TurnUsage(25, 10)
                    }
                }
            },
        )

        coord.submitAudioCommand("UklGRg==")
        waitUntil { coord.uiState.value.phase == AgentPhase.CONFIRMING }

        assertEquals("UklGRg==", receivedAudio)
        assertTrue(coord.uiState.value.logs.any { it.label == "Heard" && it.detail == "Tap send" })
        ServiceBridge.onConfirmDecision?.invoke(true)
        waitUntil { coord.uiState.value.phase == AgentPhase.DONE }
        assertEquals(listOf("tapIndex:1"), backend.actions)
        coord.stopAll()
    }
}

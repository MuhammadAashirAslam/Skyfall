package com.skyfall.android.brain

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.skyfall.android.core.ActionLogEntry
import com.skyfall.android.core.ActionResult
import com.skyfall.android.core.AgentPhase
import com.skyfall.android.core.AgentUiState
import com.skyfall.android.core.DeviceControlBackend
import com.skyfall.android.core.ScreenBounds
import com.skyfall.android.core.ScreenObservation
import com.skyfall.android.core.ServiceBridge
import com.skyfall.android.data.SettingsStore
import com.skyfall.android.data.SkyfallSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class AgentCoordinator(
    private val settingsFlow: Flow<SkyfallSettings>,
    private val recordTokenUsage: suspend (model: String, inputTokens: Long, outputTokens: Long) -> Unit,
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val clientFactory: ((SkyfallSettings) -> LlmStreamClient)? = null,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val appContext: Context? = null,
    private val recordLiveTokenUsage: (suspend (Long, Long, Long, Long, Long) -> Unit)? = null,
) {

    constructor(
        settingsStore: SettingsStore,
        httpClient: OkHttpClient = defaultHttpClient(),
    ) : this(
        settingsFlow = settingsStore.settingsFlow,
        recordTokenUsage = { model, inTok, outTok ->
            settingsStore.recordTokenUsage(model, inTok, outTok)
        },
        httpClient = httpClient,
        appContext = settingsStore.appContext,
        recordLiveTokenUsage = { inAudio, inImage, inText, outAudio, outText ->
            settingsStore.recordLiveUsage(inAudio, inImage, inText, outAudio, outText)
        },
    )

    private val scope = CoroutineScope(SupervisorJob() + defaultDispatcher)
    private val _uiState = MutableStateFlow(AgentUiState())
    val uiState: StateFlow<AgentUiState> = _uiState.asStateFlow()

    private val logIdSeq = AtomicLong(1L)
    private val journal = ScreenJournal(maxEntries = 3)

    private var activeJob: Job? = null
    private var liveJob: Job? = null
    private var resetJob: Job? = null

    private data class SpeculativeLaunch(
        val action: EarlyAction,
        val job: Job,
        val completedOk: CompletableDeferred<Boolean>,
    )

    private val speculativeLaunchRef = AtomicReference<SpeculativeLaunch?>(null)

    @Volatile
    private var pendingConfirm: CompletableDeferred<Boolean>? = null

    @Volatile
    private var liveUserTranscriptBuffer: String = ""

    @Volatile
    private var lastLiveUserUtterance: String = ""

    @Volatile
    private var liveAgentTranscriptBuffer: String = ""

    init {
        attachBridgeHooks()
    }

    fun attachBridgeHooks() {
        ServiceBridge.onSubmitVoiceOrText = { submitCommand(it) }
        ServiceBridge.onSubmitAudioCommand = { submitAudioCommand(it) }
        ServiceBridge.onPartialVoice = { onPartialVoice(it) }
        ServiceBridge.onListeningStateChanged = { onListeningStateChanged(it) }
        ServiceBridge.onStopAllRequest = { stopAll() }
        ServiceBridge.onConfirmDecision = { confirmDecision(it) }
        ServiceBridge.onToggleLiveModeRequest = { toggleLiveSession() }
        ServiceBridge.onStopLiveModeRequest = { stopLiveSession() }
    }

    private fun clearSpeculativeLaunch(cancelJob: Boolean) {
        val prev = speculativeLaunchRef.getAndSet(null)
        if (cancelJob && prev != null) {
            prev.job.cancel()
            prev.completedOk.complete(false)
        }
    }

    fun onPartialVoice(partial: String) {
        _uiState.update { state ->
            state.copy(
                phase = if (state.phase == AgentPhase.IDLE || state.phase == AgentPhase.LISTENING) {
                    AgentPhase.LISTENING
                } else {
                    state.phase
                },
                partialTranscript = partial,
            )
        }
        val state = _uiState.value
        if (state.phase == AgentPhase.LISTENING && !state.isGuideMode && speculativeLaunchRef.get() == null) {
            val early = EarlyActionMatcher.match(partial) ?: return
            val doneDeferred = CompletableDeferred<Boolean>()
            val launchJob = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val settings = settingsFlow.first()
                    val backend = ServiceBridge.deviceBackend
                    if (settings.guideMode || backend == null) {
                        doneDeferred.complete(false)
                        return@launch
                    }
                    appendLog(
                        source = "EARLY",
                        label = "Early ${early.displayLabel}",
                        detail = "Launched mid-sentence",
                    )
                    _uiState.update { cur ->
                        if (cur.phase == AgentPhase.LISTENING) {
                            cur.copy(statusText = "Opening ${early.displayLabel}…")
                        } else {
                            cur
                        }
                    }
                    val res = when (val cmd = early.command) {
                        is SkyfallCommand.OpenApp -> backend.openApp(cmd.name)
                        is SkyfallCommand.OpenUrl -> backend.openUrl(cmd.url)
                        else -> ActionResult(ok = false)
                    }
                    doneDeferred.complete(res.ok)
                } catch (ce: CancellationException) {
                    doneDeferred.complete(false)
                    throw ce
                } catch (_: Exception) {
                    doneDeferred.complete(false)
                } finally {
                    if (!doneDeferred.isCompleted) {
                        doneDeferred.complete(false)
                    }
                }
            }
            val holder = SpeculativeLaunch(early, launchJob, doneDeferred)
            if (speculativeLaunchRef.compareAndSet(null, holder)) {
                launchJob.start()
            } else {
                launchJob.cancel()
            }
        }
    }

    fun onListeningStateChanged(listening: Boolean) {
        if (listening) {
            resetJob?.cancel()
            clearSpeculativeLaunch(cancelJob = true)
            _uiState.update { state ->
                if (state.phase == AgentPhase.IDLE || state.phase == AgentPhase.DONE || state.phase == AgentPhase.ERROR) {
                    state.copy(
                        phase = AgentPhase.LISTENING,
                        statusText = "Listening...",
                        partialTranscript = "",
                    )
                } else {
                    state
                }
            }
        } else {
            clearSpeculativeLaunch(cancelJob = true)
            _uiState.update { state ->
                if (state.phase == AgentPhase.LISTENING) {
                    state.copy(phase = AgentPhase.IDLE, statusText = "Ready", partialTranscript = "")
                } else {
                    state
                }
            }
        }
    }

    fun confirmDecision(allow: Boolean) {
        pendingConfirm?.complete(allow)
    }

    fun clearLogs() {
        _uiState.update { it.copy(logs = emptyList()) }
    }

    fun stopAll() {
        resetJob?.cancel()
        clearSpeculativeLaunch(cancelJob = true)
        pendingConfirm?.complete(false)
        pendingConfirm = null
        activeJob?.cancel()
        activeJob = null
        stopLiveSessionInternal(resetUi = false, logStop = false)
        appendLog(
            source = "LOCAL",
            label = "Stopped",
            detail = "Cancelled by user",
        )
        _uiState.update {
            it.copy(
                phase = AgentPhase.IDLE,
                statusText = "Ready",
                partialTranscript = "",
                stepLabel = "",
                targetLabel = "",
                targetBounds = null,
                confirmReason = "",
                isLiveSession = false,
                liveSecondsElapsed = 0,
            )
        }
    }

    fun toggleLiveSession() {
        if (liveJob?.isActive == true || _uiState.value.isLiveSession) {
            stopLiveSession()
        } else {
            startLiveSession()
        }
    }

    fun stopLiveSession() {
        stopLiveSessionInternal(resetUi = true, logStop = true)
    }

    private fun stopLiveSessionInternal(resetUi: Boolean, logStop: Boolean) {
        val wasLive = liveJob?.isActive == true || _uiState.value.isLiveSession
        liveJob?.cancel()
        liveJob = null
        liveUserTranscriptBuffer = ""
        liveAgentTranscriptBuffer = ""
        lastLiveUserUtterance = ""
        if (wasLive) {
            pendingConfirm?.complete(false)
            pendingConfirm = null
            if (logStop) {
                appendLog(source = "GEMINI", label = "Live Ended", detail = "Stopped by user")
            }
        }
        if (resetUi) {
            _uiState.update {
                it.copy(
                    phase = AgentPhase.IDLE,
                    statusText = "Ready",
                    partialTranscript = "",
                    stepLabel = "",
                    targetLabel = "",
                    targetBounds = null,
                    confirmReason = "",
                    isLiveSession = false,
                    liveSecondsElapsed = 0,
                )
            }
        } else if (wasLive) {
            _uiState.update {
                it.copy(
                    isLiveSession = false,
                    liveSecondsElapsed = 0,
                )
            }
        }
    }

    fun startLiveSession() {
        if (liveJob?.isActive == true) return
        resetJob?.cancel()
        clearSpeculativeLaunch(cancelJob = true)
        pendingConfirm?.complete(false)
        pendingConfirm = null
        activeJob?.cancel()
        activeJob = null
        liveUserTranscriptBuffer = ""
        liveAgentTranscriptBuffer = ""
        lastLiveUserUtterance = ""

        liveJob = scope.launch {
            val settings = settingsFlow.first()
            val backend = ServiceBridge.deviceBackend
            if (backend == null) {
                failLiveStart("LOCAL", "Accessibility Off", "Enable Skyfall Accessibility in Settings to use Live mode", settings.guideMode)
                return@launch
            }
            if (settings.apiKey.isBlank()) {
                failLiveStart("GEMINI", "API Key Required", "Add your Gemini API key in Settings to use Live mode", settings.guideMode)
                return@launch
            }
            if (settings.budgetUsd > 0.0 && settings.estimatedSpentUsd >= settings.budgetUsd) {
                failLiveStart(
                    "GEMINI",
                    "Budget Limit",
                    "Monthly budget limit (\$${"%.2f".format(settings.budgetUsd)}) reached",
                    settings.guideMode,
                )
                return@launch
            }
            val ctx = appContext
            if (ctx == null ||
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                failLiveStart("LOCAL", "Mic Permission Required", "Grant Microphone permission to use Live mode", settings.guideMode)
                return@launch
            }

            val liveModel = settings.liveModel.ifBlank { SkyfallSettings.DEFAULT_LIVE_MODEL }
            val startedAtMs = System.currentTimeMillis()
            appendLog(source = "GEMINI", label = "Live Started", detail = liveModel)
            _uiState.update {
                it.copy(
                    phase = AgentPhase.LIVE,
                    statusText = if (settings.guideMode) "Live Guide active" else "Live active",
                    partialTranscript = "",
                    stepLabel = if (settings.guideMode) "Live Guide ready" else "Listening & watching…",
                    targetLabel = "",
                    targetBounds = null,
                    confirmReason = "",
                    isGuideMode = settings.guideMode,
                    isLiveSession = true,
                    liveSecondsElapsed = 0,
                    elapsedMs = 0L,
                )
            }

            val controller = LiveSessionController(
                context = ctx,
                httpClient = httpClient,
                apiKey = settings.apiKey,
                model = liveModel,
                systemPrompt = AgentPrompt.liveSystemPrompt(settings.guideMode, settings.customSystemPrompt),
                backend = backend,
                idleTimeoutSec = settings.liveIdleTimeoutSec,
                voiceName = settings.voiceName,
                onToolCall = { call ->
                    executeLiveToolCall(call, backend, settings, startedAtMs)
                },
                onInputTranscript = { chunk ->
                    liveAgentTranscriptBuffer = ""
                    liveUserTranscriptBuffer = (liveUserTranscriptBuffer + chunk).takeLast(180)
                    val clean = liveUserTranscriptBuffer.trim()
                    if (clean.isNotEmpty()) {
                        lastLiveUserUtterance = clean
                    }
                    _uiState.update { state ->
                        if (state.isLiveSession) state.copy(partialTranscript = clean) else state
                    }
                },
                onOutputTranscript = { chunk ->
                    liveUserTranscriptBuffer = ""
                    liveAgentTranscriptBuffer = (liveAgentTranscriptBuffer + chunk).takeLast(180)
                    val clean = liveAgentTranscriptBuffer.trim()
                    _uiState.update { state ->
                        if (state.isLiveSession) {
                            state.copy(partialTranscript = "", stepLabel = clean)
                        } else {
                            state
                        }
                    }
                },
                onTurnComplete = {
                    liveUserTranscriptBuffer = ""
                    liveAgentTranscriptBuffer = ""
                    _uiState.update { state ->
                        if (state.isLiveSession && state.phase == AgentPhase.LIVE) {
                            state.copy(partialTranscript = "")
                        } else {
                            state
                        }
                    }
                },
                onInterrupted = {
                    liveAgentTranscriptBuffer = ""
                    _uiState.update { state ->
                        if (state.isLiveSession) state.copy(stepLabel = "Listening…") else state
                    }
                },
                onUsage = { usage ->
                    scope.launch { recordLiveUsage(liveModel, usage) }
                },
                onElapsedTick = { seconds ->
                    _uiState.update { state ->
                        if (state.isLiveSession) {
                            state.copy(liveSecondsElapsed = seconds, elapsedMs = seconds * 1_000L)
                        } else {
                            state
                        }
                    }
                },
                onIdleTimeout = {
                    appendLog(
                        source = "GEMINI",
                        label = "Live Idle Timeout",
                        detail = "Auto-stopped after ${settings.liveIdleTimeoutSec}s idle",
                    )
                },
                onModelFallback = { from, to, reason ->
                    appendLog(
                        source = "GEMINI",
                        label = "Live Fallback",
                        detail = "$from -> $to ($reason)",
                    )
                },
                onError = { msg ->
                    appendLog(source = "GEMINI", label = "Live Error", detail = msg, isError = true)
                },
            )

            try {
                controller.run()
                if (_uiState.value.isLiveSession) {
                    _uiState.update {
                        it.copy(
                            phase = AgentPhase.IDLE,
                            statusText = "Ready",
                            partialTranscript = "",
                            stepLabel = "",
                            targetLabel = "",
                            targetBounds = null,
                            confirmReason = "",
                            isLiveSession = false,
                            liveSecondsElapsed = 0,
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val msg = e.message?.ifBlank { null } ?: "Live session error"
                appendLog(source = "GEMINI", label = "Live Error", detail = msg, isError = true)
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusText = msg,
                        partialTranscript = "",
                        stepLabel = "",
                        targetLabel = "",
                        targetBounds = null,
                        confirmReason = "",
                        isLiveSession = false,
                        liveSecondsElapsed = 0,
                    )
                }
                scheduleAutoReset()
            } finally {
                liveJob = null
            }
        }
    }

    private fun failLiveStart(source: String, label: String, message: String, guideMode: Boolean) {
        appendLog(source = source, label = label, detail = message, isError = true)
        _uiState.update {
            it.copy(
                phase = AgentPhase.ERROR,
                statusText = message,
                isGuideMode = guideMode,
                isLiveSession = false,
                liveSecondsElapsed = 0,
                partialTranscript = "",
                targetBounds = null,
                confirmReason = "",
            )
        }
        scheduleAutoReset()
    }

    private suspend fun recordLiveUsage(model: String, usage: LiveServerEvent.Usage) {
        val recorder = recordLiveTokenUsage
        if (recorder != null) {
            recorder(usage.inAudio, usage.inImage, usage.inText, usage.outAudio, usage.outText)
        } else {
            recordTokenUsage(
                model,
                usage.inAudio + usage.inImage + usage.inText,
                usage.outAudio + usage.outText,
            )
        }
    }

    private suspend fun executeLiveToolCall(
        call: LiveToolCall,
        backend: DeviceControlBackend,
        settings: SkyfallSettings,
        startedAtMs: Long,
    ): Pair<ActionResult, String> {
        var obs = backend.readScreen(includeScreenshot = false)
        val userContext = lastLiveUserUtterance

        when (call.name) {
            "act" -> {
                val rawCommands = call.args["commands"].orEmpty()
                val cmds = LineParser.parseAll(rawCommands)
                if (cmds.isEmpty()) {
                    return ActionResult(ok = false, message = "No valid Skyfall commands found") to obs.text
                }
                if (settings.guideMode && cmds.any { !isAllowedInGuideMode(it) }) {
                    appendLog(source = "GUIDE", label = "Blocked mutation", detail = rawCommands)
                    return ActionResult(ok = false, message = "Blocked: Guide Mode never touches or modifies the phone") to obs.text
                }

                var executedMutating = false
                var lastResult = ActionResult(ok = true, message = "Executed")
                var clearBoundsAfter = false
                for (cmd in cmds) {
                    currentCoroutineContext().ensureActive()
                    if (cmd is SkyfallCommand.Done) {
                        val summary = cmd.summary.ifBlank { "Done" }
                        appendLog(source = "GEMINI", label = "Done", detail = summary)
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.LIVE,
                                statusText = summary,
                                stepLabel = summary,
                                targetBounds = null,
                            )
                        }
                        return ActionResult(ok = true, message = summary) to obs.text
                    }
                    val stepResult = executeWithSafety(
                        cmd = cmd,
                        backend = backend,
                        observation = obs,
                        userPrompt = userContext,
                        settings = settings,
                        sourceTag = "GEMINI",
                        startedAtMs = startedAtMs,
                        liveMode = true,
                    )
                    when (stepResult.outcome) {
                        ExecutionOutcome.STOPPED_FOR_USER -> {
                            return ActionResult(
                                ok = false,
                                message = "Password or sensitive field requires manual user input",
                                stoppedReason = "hand_to_user",
                            ) to obs.text
                        }
                        ExecutionOutcome.DENIED -> {
                            return ActionResult(
                                ok = false,
                                message = "User declined the requested action",
                                stoppedReason = "denied",
                            ) to obs.text
                        }
                        ExecutionOutcome.EXECUTED -> {
                            lastResult = stepResult.actionResult
                            if (isMutatingCommand(cmd)) {
                                executedMutating = true
                                clearBoundsAfter = true
                            }
                            if (!lastResult.ok) break
                        }
                    }
                }
                backend.waitForSettle(waitForChange = executedMutating, timeoutMs = 800L)
                obs = backend.readScreen(includeScreenshot = false)
                if (clearBoundsAfter) {
                    _uiState.update {
                        if (it.isLiveSession && it.phase == AgentPhase.LIVE) it.copy(targetBounds = null) else it
                    }
                }
                return lastResult to obs.text
            }

            "open_app" -> {
                val appName = call.args["name"]?.trim().orEmpty()
                if (appName.isEmpty()) {
                    return ActionResult(ok = false, message = "App name is required") to obs.text
                }
                if (settings.guideMode) {
                    appendLog(source = "GUIDE", label = "Blocked open_app", detail = appName)
                    return ActionResult(ok = false, message = "Blocked: Guide Mode never opens apps") to obs.text
                }
                val stepResult = executeWithSafety(
                    cmd = SkyfallCommand.OpenApp(appName),
                    backend = backend,
                    observation = obs,
                    userPrompt = userContext,
                    settings = settings,
                    sourceTag = "GEMINI",
                    startedAtMs = startedAtMs,
                    liveMode = true,
                )
                if (stepResult.outcome != ExecutionOutcome.EXECUTED) {
                    return ActionResult(ok = false, message = "Action was not executed") to obs.text
                }
                backend.waitForSettle(waitForChange = true, timeoutMs = 1200L)
                obs = backend.readScreen(includeScreenshot = false)
                return stepResult.actionResult to obs.text
            }

            "open_url" -> {
                val rawUrl = call.args["url"]?.trim().orEmpty()
                if (rawUrl.isEmpty()) {
                    return ActionResult(ok = false, message = "URL is required") to obs.text
                }
                if (settings.guideMode) {
                    appendLog(source = "GUIDE", label = "Blocked open_url", detail = rawUrl)
                    return ActionResult(ok = false, message = "Blocked: Guide Mode never opens URLs") to obs.text
                }
                val url = if (rawUrl.startsWith("http://", ignoreCase = true) ||
                    rawUrl.startsWith("https://", ignoreCase = true)
                ) {
                    rawUrl
                } else {
                    "https://$rawUrl"
                }
                val stepResult = executeWithSafety(
                    cmd = SkyfallCommand.OpenUrl(url),
                    backend = backend,
                    observation = obs,
                    userPrompt = userContext,
                    settings = settings,
                    sourceTag = "GEMINI",
                    startedAtMs = startedAtMs,
                    liveMode = true,
                )
                if (stepResult.outcome != ExecutionOutcome.EXECUTED) {
                    return ActionResult(ok = false, message = "Action was not executed") to obs.text
                }
                backend.waitForSettle(waitForChange = true, timeoutMs = 1200L)
                obs = backend.readScreen(includeScreenshot = false)
                return stepResult.actionResult to obs.text
            }

            "compose_email" -> {
                val to = call.args["to"]?.trim().orEmpty()
                val subject = call.args["subject"].orEmpty()
                val body = call.args["body"].orEmpty()
                if (to.isEmpty()) {
                    return ActionResult(ok = false, message = "Recipient email is required") to obs.text
                }
                if (settings.guideMode) {
                    appendLog(source = "GUIDE", label = "Blocked compose_email", detail = to)
                    return ActionResult(ok = false, message = "Blocked: Guide Mode never composes emails") to obs.text
                }
                val stepResult = executeWithSafety(
                    cmd = SkyfallCommand.ComposeEmail(to, subject, body),
                    backend = backend,
                    observation = obs,
                    userPrompt = userContext,
                    settings = settings,
                    sourceTag = "GEMINI",
                    startedAtMs = startedAtMs,
                    liveMode = true,
                )
                if (stepResult.outcome != ExecutionOutcome.EXECUTED) {
                    return ActionResult(ok = false, message = "Action was not executed") to obs.text
                }
                backend.waitForSettle(waitForChange = true, timeoutMs = 1000L)
                obs = backend.readScreen(includeScreenshot = false)
                return stepResult.actionResult to obs.text
            }

            "guide_highlight" -> {
                val index = call.args["index"]?.trim()?.toIntOrNull()
                val label = call.args["label"]?.trim().orEmpty().ifBlank { "Tap here" }
                val stepResult = executeWithSafety(
                    cmd = SkyfallCommand.GuideHighlight(index = index, x = null, y = null, label = label),
                    backend = backend,
                    observation = obs,
                    userPrompt = userContext,
                    settings = settings,
                    sourceTag = "GUIDE",
                    startedAtMs = startedAtMs,
                    liveMode = true,
                )
                return stepResult.actionResult to obs.text
            }

            "done" -> {
                val summary = call.args["summary"]?.trim().orEmpty().ifBlank { "Done" }
                val stepResult = executeWithSafety(
                    cmd = SkyfallCommand.Done(summary),
                    backend = backend,
                    observation = obs,
                    userPrompt = userContext,
                    settings = settings,
                    sourceTag = "GEMINI",
                    startedAtMs = startedAtMs,
                    liveMode = true,
                )
                _uiState.update {
                    if (it.isLiveSession && it.phase == AgentPhase.LIVE) {
                        it.copy(targetBounds = null, stepLabel = summary, statusText = summary)
                    } else {
                        it
                    }
                }
                return stepResult.actionResult to obs.text
            }

            else -> {
                return ActionResult(ok = false, message = "Unknown tool: ${call.name}") to obs.text
            }
        }
    }

    fun submitAudioCommand(wavBase64: String) {
        if (wavBase64.isBlank()) return
        launchCommandJob(
            prompt = "Voice command",
            earlyLaunch = null,
            audioWavBase64 = wavBase64,
        )
    }

    fun submitCommand(rawText: String) {
        val prompt = rawText.trim()
        if (prompt.isEmpty()) return

        // If waiting for confirmation, allow voice/text "yes"/"no" to answer it.
        val waitingConfirm = pendingConfirm
        if (waitingConfirm != null && waitingConfirm.isActive) {
            val answer = parseVoiceConfirmation(prompt)
            if (answer != null) {
                appendLog(source = "VOICE", label = if (answer) "Confirmed" else "Declined", detail = prompt)
                waitingConfirm.complete(answer)
                return
            }
        }

        val earlyLaunch = speculativeLaunchRef.getAndSet(null)
        launchCommandJob(
            prompt = prompt,
            earlyLaunch = earlyLaunch,
            audioWavBase64 = null,
        )
    }

    private fun launchCommandJob(
        prompt: String,
        earlyLaunch: SpeculativeLaunch?,
        audioWavBase64: String?,
    ) {
        resetJob?.cancel()
        pendingConfirm?.complete(false)
        pendingConfirm = null
        activeJob?.cancel()
        stopLiveSessionInternal(resetUi = false, logStop = false)

        val startedAtMs = System.currentTimeMillis()
        activeJob = scope.launch {
            try {
                runCommandLoop(
                    prompt = prompt,
                    startedAtMs = startedAtMs,
                    earlyLaunch = earlyLaunch,
                    audioWavBase64 = audioWavBase64,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val elapsed = System.currentTimeMillis() - startedAtMs
                val msg = e.message?.ifBlank { null } ?: "Unexpected error"
                appendLog(source = "LOCAL", label = "Error", detail = msg, latencyMs = elapsed, isError = true)
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ERROR,
                        statusText = msg,
                        elapsedMs = elapsed,
                        targetBounds = null,
                        confirmReason = "",
                    )
                }
                scheduleAutoReset()
            }
        }
    }

    private suspend fun runCommandLoop(
        prompt: String,
        startedAtMs: Long,
        earlyLaunch: SpeculativeLaunch? = null,
        audioWavBase64: String? = null,
    ) {
        val settings = settingsFlow.first()
        val backend = ServiceBridge.deviceBackend
        if (backend == null) {
            val msg = "Enable Skyfall Accessibility in Settings to control the device"
            appendLog(source = "LOCAL", label = "Accessibility Off", detail = msg, isError = true)
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusText = msg,
                    isGuideMode = settings.guideMode,
                    partialTranscript = "",
                )
            }
            scheduleAutoReset()
            return
        }

        var effectivePrompt = prompt
        var pendingAudio = audioWavBase64
        if (pendingAudio != null) {
            appendLog(source = "VOICE", label = "Audio", detail = "Direct Gemini native audio")
        } else {
            appendLog(source = "VOICE", label = "Command", detail = prompt)
        }
        _uiState.update {
            it.copy(
                phase = if (settings.guideMode) AgentPhase.GUIDING else AgentPhase.THINKING,
                statusText = if (settings.guideMode) "Inspecting screen..." else "Thinking...",
                partialTranscript = "",
                stepLabel = if (pendingAudio != null) "Listening to audio…" else prompt,
                targetLabel = "",
                targetBounds = null,
                confirmReason = "",
                isGuideMode = settings.guideMode,
                isLiveSession = false,
                liveSecondsElapsed = 0,
                elapsedMs = 0L,
            )
        }

        val earlyOk = if (earlyLaunch != null) {
            withTimeoutOrNull(1_500L) { earlyLaunch.completedOk.await() } == true
        } else {
            false
        }
        val preLaunchedAction = if (earlyOk) earlyLaunch?.action else null

        var currentScreen = backend.readScreen(includeScreenshot = false)
        journal.clear()
        journal.record(currentScreen)

        var shouldRunLlm = true

        // Step 1: Tier 0 Instant Router (only when text transcript is known and not in Guide Mode)
        if (!settings.guideMode && pendingAudio == null) {
            val routeStart = System.currentTimeMillis()
            val plan = InstantRouter.route(prompt, currentScreen)
            if (plan != null) {
                val routeElapsed = (System.currentTimeMillis() - routeStart).coerceAtLeast(1L)
                val latencyLabel = "$routeElapsed ms · Local"

                val remainingCommands = if (preLaunchedAction != null &&
                    plan.commands.isNotEmpty() &&
                    EarlyActionMatcher.targetKeyFor(plan.commands.first()) == preLaunchedAction.targetKey
                ) {
                    plan.commands.drop(1)
                } else {
                    plan.commands
                }

                if (remainingCommands.isEmpty() && !plan.continueWithLlm) {
                    backend.waitForSettle(waitForChange = false, timeoutMs = 400L)
                    appendLog(
                        source = "LOCAL",
                        label = "Instant Route",
                        detail = "${plan.description} (pre-launched)",
                        latencyMs = routeElapsed,
                    )
                    val totalMs = System.currentTimeMillis() - startedAtMs
                    finishDone(plan.description, totalMs, "$routeElapsed ms · Instant", settings)
                    return
                }

                appendLog(
                    source = "LOCAL",
                    label = "Instant Route",
                    detail = plan.description,
                    latencyMs = routeElapsed,
                )
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.ACTING,
                        statusText = plan.description,
                        lastLatencyLabel = latencyLabel,
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                    )
                }

                if (remainingCommands.size < plan.commands.size) {
                    backend.waitForSettle(waitForChange = false, timeoutMs = 500L)
                }

                var failedMessage: String? = null
                for (cmd in remainingCommands) {
                    currentCoroutineContext().ensureActive()
                    val stepResult = executeWithSafety(
                        cmd = cmd,
                        backend = backend,
                        observation = currentScreen,
                        userPrompt = prompt,
                        settings = settings,
                        sourceTag = "LOCAL",
                        startedAtMs = startedAtMs,
                    )
                    if (stepResult.outcome == ExecutionOutcome.STOPPED_FOR_USER) {
                        scheduleAutoReset()
                        return
                    }
                    if (stepResult.outcome == ExecutionOutcome.DENIED) {
                        finishCancelled("Action cancelled", startedAtMs)
                        return
                    }
                    if (!stepResult.actionResult.ok) {
                        failedMessage = stepResult.actionResult.message.ifBlank { "Local action could not complete" }
                        break
                    }
                }

                if (failedMessage != null) {
                    if (settings.provider != SkyfallSettings.PROVIDER_DEMO) {
                        appendLog(
                            source = "LOCAL",
                            label = "Escalating to AI",
                            detail = failedMessage,
                        )
                        backend.waitForSettle(waitForChange = true, timeoutMs = 1000L)
                        shouldRunLlm = true
                    } else {
                        val totalMs = System.currentTimeMillis() - startedAtMs
                        appendLog(source = "LOCAL", label = "Instant Step Failed", detail = failedMessage, isError = true)
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.ERROR,
                                statusText = failedMessage,
                                elapsedMs = totalMs,
                                targetBounds = null,
                            )
                        }
                        scheduleAutoReset()
                        return
                    }
                } else {
                    if (!plan.continueWithLlm) {
                        backend.waitForSettle(waitForChange = true, timeoutMs = 800L)
                        val totalMs = System.currentTimeMillis() - startedAtMs
                        finishDone(plan.description, totalMs, latencyLabel, settings)
                        return
                    }

                    // Wait for Compose/target screen to settle before Tier 1 LLM takes over.
                    backend.waitForSettle(waitForChange = true, timeoutMs = 1500L)
                    shouldRunLlm = true
                }
            }
        }

        if (!shouldRunLlm) return

        // Validate provider configuration before entering Tier 1 loop
        val configError = validateProviderSettings(settings)
        if (configError != null) {
            appendLog(source = providerSourceTag(settings.provider), label = "Config Required", detail = configError, isError = true)
            _uiState.update {
                it.copy(
                    phase = AgentPhase.ERROR,
                    statusText = configError,
                    elapsedMs = System.currentTimeMillis() - startedAtMs,
                )
            }
            scheduleAutoReset()
            return
        }

        val llmClient = createClient(settings)
        val sourceTag = providerSourceTag(settings.provider)
        val systemPrompt = AgentPrompt.systemPrompt(settings.guideMode, settings.customSystemPrompt)
        val history = mutableListOf<TurnMessage>()

        if (preLaunchedAction != null && !settings.guideMode) {
            backend.waitForSettle(waitForChange = false, timeoutMs = 900L)
            val probe = backend.readScreen(includeScreenshot = false)
            if (probe.packageName == "com.skyfall.android" || probe.elementCount < 3) {
                delay(450L)
            }
        }

        val maxSteps = settings.maxTurns.coerceIn(1, 25)
        for (turn in 1..maxSteps) {
            currentCoroutineContext().ensureActive()

            val needScreenshot = settings.visionEnabled && settings.provider != SkyfallSettings.PROVIDER_DEMO
            currentScreen = backend.readScreen(includeScreenshot = needScreenshot)
            journal.record(currentScreen)

            // Compact earlier user screen dumps in history so multi-turn context stays fast and cheap.
            if (history.size >= 2) {
                for (i in 0 until history.size - 1) {
                    val prev = history[i]
                    if (prev.role == "user" && prev.content.length > 260) {
                        val header = prev.content.lineSequence().take(4).joinToString("\n")
                        history[i] = TurnMessage("user", "$header\n(earlier screen omitted)")
                    }
                }
            }

            val preLaunchedNote = if (turn == 1 && preLaunchedAction != null && !settings.guideMode) {
                "Already opened ${preLaunchedAction.displayLabel} while user was speaking; do not call open_app/open_url for it again unless it is not on screen."
            } else {
                null
            }

            val turnMessage = AgentPrompt.buildTurnMessage(
                userPrompt = effectivePrompt,
                obs = currentScreen,
                journal = journal,
                turnIndex = turn,
                guideMode = settings.guideMode,
                preLaunchedNote = preLaunchedNote,
                hasAudioClip = pendingAudio != null,
            )
            history.add(TurnMessage("user", turnMessage))

            _uiState.update {
                it.copy(
                    phase = if (settings.guideMode) AgentPhase.GUIDING else AgentPhase.THINKING,
                    statusText = if (settings.guideMode) "Finding guidance (turn $turn)..." else "Thinking (turn $turn)...",
                    elapsedMs = System.currentTimeMillis() - startedAtMs,
                )
            }

            val turnStartMs = System.currentTimeMillis()
            val emittedLines = mutableListOf<String>()
            var doneSummary: String? = null
            var handoffToUser = false
            var userDenied = false
            var executedMutating = false
            var openedAppThisTurn = false

            val usage = llmClient.streamTurn(
                systemPrompt = systemPrompt,
                messages = history,
                imageJpegBase64 = if (needScreenshot) currentScreen.screenshotJpegBase64 else null,
                audioWavBase64 = pendingAudio,
            ) { rawLine ->
                currentCoroutineContext().ensureActive()
                emittedLines.add(rawLine)
                val cmd = LineParser.parseLine(rawLine) ?: return@streamTurn

                if (cmd is SkyfallCommand.Heard) {
                    effectivePrompt = cmd.text
                    appendLog(source = "VOICE", label = "Heard", detail = cmd.text)
                    _uiState.update { it.copy(stepLabel = cmd.text) }
                    return@streamTurn
                }

                if (settings.guideMode && !isAllowedInGuideMode(cmd)) {
                    appendLog(
                        source = "GUIDE",
                        label = "Blocked mutation",
                        detail = "Guide mode blocked: $rawLine",
                    )
                    return@streamTurn
                }

                if (cmd is SkyfallCommand.Done) {
                    doneSummary = cmd.summary.ifBlank { "Done" }
                    return@streamTurn
                }

                val streamLatency = System.currentTimeMillis() - turnStartMs
                _uiState.update {
                    it.copy(
                        lastLatencyLabel = "$streamLatency ms · ${providerShortName(settings.provider)}",
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                    )
                }

                val stepResult = executeWithSafety(
                    cmd = cmd,
                    backend = backend,
                    observation = currentScreen,
                    userPrompt = effectivePrompt,
                    settings = settings,
                    sourceTag = sourceTag,
                    startedAtMs = startedAtMs,
                )
                when (stepResult.outcome) {
                    ExecutionOutcome.EXECUTED -> {
                        if (isMutatingCommand(cmd)) executedMutating = true
                        if (cmd is SkyfallCommand.OpenApp || cmd is SkyfallCommand.OpenUrl) {
                            openedAppThisTurn = true
                        }
                    }
                    ExecutionOutcome.STOPPED_FOR_USER -> handoffToUser = true
                    ExecutionOutcome.DENIED -> userDenied = true
                }
            }

            if (pendingAudio != null) {
                pendingAudio = null
                if (history.isNotEmpty() && history[0].role == "user") {
                    val lines = history[0].content.lines()
                    val updated = buildList {
                        add("User goal: $effectivePrompt")
                        addAll(lines.drop(1))
                    }.joinToString("\n")
                    history[0] = TurnMessage("user", updated)
                }
            }

            val turnLatencyMs = System.currentTimeMillis() - turnStartMs
            if (settings.provider != SkyfallSettings.PROVIDER_DEMO) {
                recordTokenUsage(settings.model, usage.inputTokens, usage.outputTokens)
            }
            history.add(TurnMessage("assistant", emittedLines.joinToString("\n")))

            val latencyLabel = "$turnLatencyMs ms · ${providerShortName(settings.provider)}"
            if (handoffToUser) {
                scheduleAutoReset()
                return
            }
            if (userDenied) {
                finishCancelled("Action cancelled", startedAtMs)
                return
            }
            val finalDone = doneSummary
            if (finalDone != null) {
                val totalMs = System.currentTimeMillis() - startedAtMs
                finishDone(finalDone, totalMs, latencyLabel, settings)
                return
            }
            if (settings.guideMode) {
                val totalMs = System.currentTimeMillis() - startedAtMs
                finishDone("Highlighted steps on screen", totalMs, latencyLabel, settings)
                return
            }

            backend.waitForSettle(
                waitForChange = executedMutating,
                timeoutMs = if (openedAppThisTurn) 1300L else 750L,
            )
            if (openedAppThisTurn) {
                val probe = backend.readScreen(includeScreenshot = false)
                if (probe.packageName == "com.skyfall.android" || probe.elementCount < 3) {
                    delay(300L)
                }
            }
        }

        val totalMs = System.currentTimeMillis() - startedAtMs
        finishDone("Completed max steps", totalMs, _uiState.value.lastLatencyLabel, settings)
    }

    private enum class ExecutionOutcome {
        EXECUTED,
        DENIED,
        STOPPED_FOR_USER,
    }

    private data class StepExecutionResult(
        val outcome: ExecutionOutcome,
        val actionResult: ActionResult = ActionResult(ok = false),
    )

    private suspend fun executeWithSafety(
        cmd: SkyfallCommand,
        backend: DeviceControlBackend,
        observation: ScreenObservation,
        userPrompt: String,
        settings: SkyfallSettings,
        sourceTag: String,
        startedAtMs: Long,
        liveMode: Boolean = false,
    ): StepExecutionResult {
        var waitedForConfirm = false
        when (val decision = SafetyGate.evaluate(cmd, observation, userPrompt, settings.autoConfirmSend)) {
            is SafetyGate.SafetyDecision.Allow -> Unit
            is SafetyGate.SafetyDecision.HandToUser -> {
                appendLog(
                    source = "SAFETY",
                    label = "Handed to user",
                    detail = decision.reason,
                )
                _uiState.update {
                    it.copy(
                        phase = if (liveMode) AgentPhase.LIVE else AgentPhase.DONE,
                        statusText = decision.reason,
                        stepLabel = if (liveMode) decision.reason else it.stepLabel,
                        targetLabel = "Manual input",
                        targetBounds = decision.targetBounds,
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                    )
                }
                if (settings.speakReplies && !liveMode) {
                    ServiceBridge.onSpeakReply?.invoke(decision.reason)
                }
                return StepExecutionResult(ExecutionOutcome.STOPPED_FOR_USER)
            }
            is SafetyGate.SafetyDecision.Confirm -> {
                appendLog(
                    source = "SAFETY",
                    label = "Confirm required",
                    detail = decision.reason,
                )
                val deferred = CompletableDeferred<Boolean>()
                pendingConfirm = deferred
                _uiState.update {
                    it.copy(
                        phase = AgentPhase.CONFIRMING,
                        statusText = decision.reason,
                        targetLabel = decision.targetLabel,
                        targetBounds = decision.targetBounds,
                        confirmReason = decision.reason,
                        elapsedMs = System.currentTimeMillis() - startedAtMs,
                    )
                }
                if (settings.speakReplies && !liveMode) {
                    ServiceBridge.onSpeakReply?.invoke(decision.reason)
                }
                val allowed = try {
                    deferred.await()
                } finally {
                    if (pendingConfirm === deferred) pendingConfirm = null
                }
                if (!allowed) {
                    appendLog(source = "SAFETY", label = "Cancelled", detail = decision.targetLabel)
                    if (liveMode) {
                        _uiState.update {
                            it.copy(
                                phase = AgentPhase.LIVE,
                                statusText = "Cancelled ${decision.targetLabel}",
                                stepLabel = "Cancelled",
                                targetBounds = null,
                                confirmReason = "",
                            )
                        }
                    }
                    return StepExecutionResult(ExecutionOutcome.DENIED)
                }
                appendLog(source = "SAFETY", label = "Allowed", detail = decision.targetLabel)
                waitedForConfirm = true
            }
        }

        val resolvedBounds = resolveTargetBounds(cmd, observation)
        val stepDesc = describeCommand(cmd, observation)

        _uiState.update {
            it.copy(
                phase = when {
                    liveMode -> AgentPhase.LIVE
                    cmd is SkyfallCommand.GuideHighlight -> AgentPhase.GUIDING
                    else -> AgentPhase.ACTING
                },
                statusText = stepDesc,
                stepLabel = stepDesc,
                targetLabel = if (cmd is SkyfallCommand.GuideHighlight) cmd.label else stepDesc,
                targetBounds = resolvedBounds,
                confirmReason = "",
                elapsedMs = System.currentTimeMillis() - startedAtMs,
            )
        }

        if (waitedForConfirm) {
            // Allow user's finger lift + Dynamic Island collapse to complete so InputDispatcher does not cancel tap.
            delay(280L)
        }

        val result = executeSingleCommand(cmd, backend, observation, settings, liveMode = liveMode)
        val finalBounds = result.targetBounds ?: resolvedBounds
        if (finalBounds != null) {
            _uiState.update { it.copy(targetBounds = finalBounds) }
        }
        appendLog(
            source = if (cmd is SkyfallCommand.GuideHighlight) "GUIDE" else sourceTag,
            label = stepDesc,
            detail = result.message,
            isError = !result.ok,
        )
        return StepExecutionResult(ExecutionOutcome.EXECUTED, result)
    }

    private suspend fun executeSingleCommand(
        cmd: SkyfallCommand,
        backend: DeviceControlBackend,
        observation: ScreenObservation,
        settings: SkyfallSettings,
        liveMode: Boolean = false,
    ): ActionResult {
        return when (cmd) {
            is SkyfallCommand.TapIndex -> backend.tapIndex(cmd.index, observation)
            is SkyfallCommand.TapCoord -> {
                val px = normToPx(cmd.x, observation.displayWidth)
                val py = normToPx(cmd.y, observation.displayHeight)
                backend.tapPoint(px, py)
            }
            is SkyfallCommand.TypeText -> backend.typeText(cmd.index, cmd.text, observation)
            is SkyfallCommand.PressEnter -> backend.pressEnter()
            is SkyfallCommand.Scroll -> backend.scroll(cmd.direction)
            is SkyfallCommand.GlobalNav -> backend.globalAction(cmd.action)
            is SkyfallCommand.OpenApp -> backend.openApp(cmd.name)
            is SkyfallCommand.OpenUrl -> backend.openUrl(cmd.url)
            is SkyfallCommand.ComposeEmail -> backend.composeEmail(cmd.to, cmd.subject, cmd.body)
            is SkyfallCommand.SearchInApp -> backend.findAndSearchInApp(cmd.query)
            is SkyfallCommand.GuideHighlight -> {
                val bounds = resolveTargetBounds(cmd, observation)
                ActionResult(ok = true, message = cmd.label, targetBounds = bounds)
            }
            is SkyfallCommand.Heard -> ActionResult(ok = true, message = cmd.text)
            is SkyfallCommand.Say -> {
                if (settings.speakReplies && !liveMode) {
                    ServiceBridge.onSpeakReply?.invoke(cmd.text)
                }
                ActionResult(ok = true, message = cmd.text)
            }
            is SkyfallCommand.WaitMs -> {
                delay(cmd.ms.coerceIn(0L, 10_000L))
                ActionResult(ok = true, message = "Waited ${cmd.ms} ms")
            }
            is SkyfallCommand.Done -> ActionResult(ok = true, message = cmd.summary)
        }
    }

    private fun resolveTargetBounds(cmd: SkyfallCommand, obs: ScreenObservation): ScreenBounds? {
        return when (cmd) {
            is SkyfallCommand.TapIndex -> obs.elementsByIndex[cmd.index]?.bounds
            is SkyfallCommand.TypeText -> cmd.index?.let { obs.elementsByIndex[it]?.bounds }
            is SkyfallCommand.TapCoord -> boundsFromNormalized(cmd.x, cmd.y, obs)
            is SkyfallCommand.GuideHighlight -> {
                if (cmd.index != null) {
                    obs.elementsByIndex[cmd.index]?.bounds
                } else if (cmd.x != null && cmd.y != null) {
                    boundsFromNormalized(cmd.x, cmd.y, obs)
                } else {
                    null
                }
            }
            else -> null
        }
    }

    private fun boundsFromNormalized(normX: Int, normY: Int, obs: ScreenObservation): ScreenBounds? {
        if (obs.displayWidth <= 0 || obs.displayHeight <= 0) return null
        val px = normToPx(normX, obs.displayWidth)
        val py = normToPx(normY, obs.displayHeight)
        val half = 44
        return ScreenBounds(
            left = (px - half).coerceAtLeast(0),
            top = (py - half).coerceAtLeast(0),
            right = (px + half).coerceAtMost(obs.displayWidth),
            bottom = (py + half).coerceAtMost(obs.displayHeight),
        )
    }

    private fun normToPx(value: Int, size: Int): Int {
        if (size <= 0) return value
        val clamped = value.coerceIn(0, 1000)
        return ((clamped / 1000.0) * size).toInt().coerceIn(0, size - 1)
    }

    private fun finishDone(
        summary: String,
        totalMs: Long,
        latencyLabel: String,
        settings: SkyfallSettings,
    ) {
        appendLog(source = "LOCAL", label = "Done", detail = summary, latencyMs = totalMs)
        _uiState.update {
            it.copy(
                phase = AgentPhase.DONE,
                statusText = summary,
                elapsedMs = totalMs,
                lastLatencyLabel = latencyLabel,
                confirmReason = "",
            )
        }
        if (settings.speakReplies && summary.isNotBlank()) {
            ServiceBridge.onSpeakReply?.invoke(summary)
        }
        scheduleAutoReset()
    }

    private fun finishCancelled(reason: String, startedAtMs: Long) {
        val elapsed = System.currentTimeMillis() - startedAtMs
        _uiState.update {
            it.copy(
                phase = AgentPhase.DONE,
                statusText = reason,
                elapsedMs = elapsed,
                targetBounds = null,
                confirmReason = "",
            )
        }
        scheduleAutoReset()
    }

    private fun scheduleAutoReset() {
        resetJob?.cancel()
        resetJob = scope.launch {
            delay(AUTO_RESET_DELAY_MS)
            _uiState.update { state ->
                if (state.phase == AgentPhase.DONE || state.phase == AgentPhase.ERROR) {
                    state.copy(
                        phase = AgentPhase.IDLE,
                        statusText = "Ready",
                        stepLabel = "",
                        targetLabel = "",
                        targetBounds = null,
                        confirmReason = "",
                    )
                } else {
                    state
                }
            }
        }
    }

    private fun createClient(settings: SkyfallSettings): LlmStreamClient {
        clientFactory?.let { return it(settings) }
        return when (settings.provider) {
            SkyfallSettings.PROVIDER_DEMO -> DemoLlmClient(guideMode = settings.guideMode)
            SkyfallSettings.PROVIDER_OPENAI_COMPAT -> OpenAiCompatSseClient(
                httpClient = httpClient,
                apiKey = settings.apiKey,
                baseUrl = settings.baseUrl,
                model = settings.model,
            )
            else -> GeminiSseClient(
                httpClient = httpClient,
                apiKey = settings.apiKey,
                model = settings.model,
            )
        }
    }

    private fun validateProviderSettings(settings: SkyfallSettings): String? {
        if (settings.provider == SkyfallSettings.PROVIDER_DEMO) return null
        if (settings.budgetUsd > 0.0 && settings.estimatedSpentUsd >= settings.budgetUsd) {
            return "Monthly budget limit (\$${"%.2f".format(settings.budgetUsd)}) reached"
        }
        if (settings.provider == SkyfallSettings.PROVIDER_GEMINI && settings.apiKey.isBlank()) {
            return "Add your Gemini API key in Settings or switch to Demo mode"
        }
        if (settings.provider == SkyfallSettings.PROVIDER_OPENAI_COMPAT && settings.baseUrl.isBlank()) {
            return "Add a Base URL in Settings for OpenAI-compatible mode"
        }
        return null
    }

    private fun isAllowedInGuideMode(cmd: SkyfallCommand): Boolean =
        cmd is SkyfallCommand.GuideHighlight ||
            cmd is SkyfallCommand.Heard ||
            cmd is SkyfallCommand.Say ||
            cmd is SkyfallCommand.WaitMs ||
            cmd is SkyfallCommand.Done

    private fun isMutatingCommand(cmd: SkyfallCommand): Boolean = when (cmd) {
        is SkyfallCommand.Heard,
        is SkyfallCommand.Say,
        is SkyfallCommand.WaitMs,
        is SkyfallCommand.Done,
        is SkyfallCommand.GuideHighlight,
        -> false
        else -> true
    }

    private fun describeCommand(cmd: SkyfallCommand, obs: ScreenObservation): String {
        return when (cmd) {
            is SkyfallCommand.TapIndex -> {
                val label = obs.elementsByIndex[cmd.index]?.label?.takeIf { it.isNotBlank() }
                if (label != null) "Tap \"$label\"" else "Tap #${cmd.index}"
            }
            is SkyfallCommand.TapCoord -> "Tap (${cmd.x}, ${cmd.y})"
            is SkyfallCommand.TypeText -> "Type \"${cmd.text.take(28)}\""
            is SkyfallCommand.PressEnter -> "Press Enter"
            is SkyfallCommand.Scroll -> "Scroll ${cmd.direction}"
            is SkyfallCommand.GlobalNav -> cmd.action.replaceFirstChar { it.uppercase() }
            is SkyfallCommand.OpenApp -> "Open ${cmd.name}"
            is SkyfallCommand.OpenUrl -> "Open ${cmd.url.removePrefix("https://").take(36)}"
            is SkyfallCommand.ComposeEmail -> "Compose email to ${cmd.to}"
            is SkyfallCommand.SearchInApp -> "Search \"${cmd.query}\""
            is SkyfallCommand.GuideHighlight -> cmd.label.ifBlank { "Highlight target" }
            is SkyfallCommand.Heard -> cmd.text
            is SkyfallCommand.Say -> cmd.text
            is SkyfallCommand.WaitMs -> "Wait ${cmd.ms} ms"
            is SkyfallCommand.Done -> cmd.summary.ifBlank { "Done" }
        }
    }

    private fun parseVoiceConfirmation(prompt: String): Boolean? {
        return when (prompt.lowercase().trim().trimEnd('.', '!')) {
            "yes", "allow", "confirm", "ok", "okay", "send", "send it", "go ahead", "do it", "proceed" -> true
            "no", "cancel", "deny", "stop", "don't", "do not", "abort", "never mind" -> false
            else -> null
        }
    }

    private fun providerSourceTag(provider: String): String = when (provider) {
        SkyfallSettings.PROVIDER_OPENAI_COMPAT -> "OPENAI"
        SkyfallSettings.PROVIDER_DEMO -> "LOCAL"
        else -> "GEMINI"
    }

    private fun providerShortName(provider: String): String = when (provider) {
        SkyfallSettings.PROVIDER_OPENAI_COMPAT -> "OpenAI"
        SkyfallSettings.PROVIDER_DEMO -> "Demo"
        else -> "Gemini"
    }

    private fun appendLog(
        source: String,
        label: String,
        detail: String = "",
        latencyMs: Long? = null,
        isError: Boolean = false,
    ) {
        val entry = ActionLogEntry(
            id = logIdSeq.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            source = source,
            label = label,
            detail = detail,
            latencyMs = latencyMs,
            isError = isError,
        )
        _uiState.update { state ->
            val updated = (state.logs + entry).takeLast(MAX_LOG_ENTRIES)
            state.copy(logs = updated)
        }
    }

    companion object {
        private const val MAX_LOG_ENTRIES = 60
        private const val AUTO_RESET_DELAY_MS = 3_000L

        @Volatile
        private var instance: AgentCoordinator? = null

        fun getInstance(context: Context): AgentCoordinator {
            val appCtx = context.applicationContext ?: context
            return instance ?: synchronized(this) {
                instance ?: AgentCoordinator(
                    settingsStore = SettingsStore(appCtx),
                ).also { instance = it }
            }
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
